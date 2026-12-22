/* Bounded, cross-platform C11 OS worker pool (msys_wp_*).
 * Uses _beginthreadex + SRWLOCK + CONDITION_VARIABLE on Windows, and
 * pthread_create + pthread_mutex_t + pthread_cond_t on macOS and Linux. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif

#include "worker_pool.h"

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>

#ifdef _WIN32
#include <process.h>
#include <windows.h>
typedef SRWLOCK msys_wp_mutex_t;
typedef CONDITION_VARIABLE msys_wp_cond_t;
typedef HANDLE msys_wp_thread_t;
#else
#include <pthread.h>
#include <unistd.h>
typedef pthread_mutex_t msys_wp_mutex_t;
typedef pthread_cond_t msys_wp_cond_t;
typedef pthread_t msys_wp_thread_t;
#endif

_Static_assert(
    MSYS_WP_MIN_THREADS >= 1u && MSYS_WP_MIN_THREADS <= MSYS_WP_MAX_THREADS,
    "invalid worker thread bounds"
);
_Static_assert(
    MSYS_WP_MIN_QUEUE_CAP >= 1u && MSYS_WP_MIN_QUEUE_CAP <= MSYS_WP_MAX_QUEUE_CAP,
    "invalid worker queue capacity bounds"
);
_Static_assert(
    MSYS_WP_MAX_QUEUE_CAP <= UINT32_MAX - MSYS_WP_MAX_THREADS,
    "queued + active must fit in uint32_t"
);
_Static_assert(
    sizeof(MsysWpHandle) == sizeof(uintptr_t) && sizeof(uintptr_t) <= sizeof(uint64_t),
    "MsysWpHandle must fit in a 64-bit FFI register"
);

typedef struct MsysWpTask {
    void (*fn)(void *);
    void *arg;
} MsysWpTask;

struct MsysWp {
    msys_wp_mutex_t lock;
    msys_wp_cond_t cv_work;
    msys_wp_cond_t cv_idle;
    MsysWpTask *queue;
    uint32_t queue_cap;
    uint32_t head;
    uint32_t tail;
    uint32_t queued;
    uint32_t active;
    uint32_t idle_workers;
    uint32_t drain_waiters;
    uint32_t worker_count;
    int stopping;
    int discarding;
    msys_wp_thread_t workers[MSYS_WP_MAX_THREADS];
};

static _Thread_local const struct MsysWp *g_tls_current_pool = NULL;

static int msys_wp_sync_init(struct MsysWp *p) {
#ifdef _WIN32
    InitializeSRWLock(&p->lock);
    InitializeConditionVariable(&p->cv_work);
    InitializeConditionVariable(&p->cv_idle);
    return 1;
#else
    if (pthread_mutex_init(&p->lock, NULL) != 0) {
        return 0;
    }
    if (pthread_cond_init(&p->cv_work, NULL) != 0) {
        (void)pthread_mutex_destroy(&p->lock);
        return 0;
    }
    if (pthread_cond_init(&p->cv_idle, NULL) != 0) {
        (void)pthread_cond_destroy(&p->cv_work);
        (void)pthread_mutex_destroy(&p->lock);
        return 0;
    }
    return 1;
#endif
}

static void msys_wp_sync_destroy(struct MsysWp *p) {
#ifdef _WIN32
    (void)p;
#else
    (void)pthread_cond_destroy(&p->cv_idle);
    (void)pthread_cond_destroy(&p->cv_work);
    (void)pthread_mutex_destroy(&p->lock);
#endif
}

static void msys_wp_lock(msys_wp_mutex_t *m) {
#ifdef _WIN32
    AcquireSRWLockExclusive(m);
#else
    (void)pthread_mutex_lock(m);
#endif
}

static void msys_wp_unlock(msys_wp_mutex_t *m) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(m);
#else
    (void)pthread_mutex_unlock(m);
#endif
}

static void msys_wp_cv_wait(msys_wp_cond_t *cv, msys_wp_mutex_t *m) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(cv, m, INFINITE, 0u);
#else
    (void)pthread_cond_wait(cv, m);
#endif
}

static void msys_wp_cv_wake_one(msys_wp_cond_t *cv) {
#ifdef _WIN32
    WakeConditionVariable(cv);
#else
    (void)pthread_cond_signal(cv);
#endif
}

static void msys_wp_cv_wake_all(msys_wp_cond_t *cv) {
#ifdef _WIN32
    WakeAllConditionVariable(cv);
#else
    (void)pthread_cond_broadcast(cv);
#endif
}

static uint32_t msys_wp_cpu_count(void) {
#ifdef _WIN32
#if defined(ALL_PROCESSOR_GROUPS) && defined(_WIN32_WINNT) && (_WIN32_WINNT >= 0x0601)
    DWORD active_cpus = GetActiveProcessorCount(ALL_PROCESSOR_GROUPS);
    if (active_cpus > 0u) {
        return (uint32_t)active_cpus;
    }
#endif
    SYSTEM_INFO si;
    GetSystemInfo(&si);
    return si.dwNumberOfProcessors > 0u ? (uint32_t)si.dwNumberOfProcessors : 1u;
#else
    long n = sysconf(_SC_NPROCESSORS_ONLN);
    if (n <= 0L) {
        return 1u;
    }
    unsigned long un = (unsigned long)n;
    if (un > (unsigned long)UINT32_MAX) {
        return UINT32_MAX;
    }
    return (uint32_t)un;
#endif
}

static uint32_t msys_wp_clamp_u32(uint32_t value, uint32_t lo, uint32_t hi) {
    if (value < lo) {
        return lo;
    }
    if (value > hi) {
        return hi;
    }
    return value;
}

static void msys_wp_run_worker(struct MsysWp *p) {
    g_tls_current_pool = p;
    msys_wp_lock(&p->lock);
    for (;;) {
        while (p->queued == 0u && !p->stopping) {
            p->idle_workers++;
            msys_wp_cv_wait(&p->cv_work, &p->lock);
            p->idle_workers--;
        }
        if (p->queued == 0u) {
            break;
        }
        MsysWpTask task = p->queue[p->head];
        p->queue[p->head].fn = NULL;
        p->queue[p->head].arg = NULL;
        p->head++;
        if (p->head == p->queue_cap) {
            p->head = 0u;
        }
        p->queued--;
        p->active++;
        msys_wp_unlock(&p->lock);

        task.fn(task.arg);

        msys_wp_lock(&p->lock);
        p->active--;
        if (p->active == 0u && p->queued == 0u && p->drain_waiters > 0u) {
            msys_wp_cv_wake_all(&p->cv_idle);
        }
    }
    msys_wp_unlock(&p->lock);
    g_tls_current_pool = NULL;
}

#ifdef _WIN32
static unsigned __stdcall msys_wp_thread_entry(void *arg) {
    msys_wp_run_worker((struct MsysWp *)arg);
    return 0u;
}
#else
static void *msys_wp_thread_entry(void *arg) {
    msys_wp_run_worker((struct MsysWp *)arg);
    return NULL;
}
#endif

static void msys_wp_join_range(struct MsysWp *p, uint32_t count) {
    for (uint32_t i = 0u; i < count; i++) {
#ifdef _WIN32
        (void)WaitForSingleObject(p->workers[i], INFINITE);
        (void)CloseHandle(p->workers[i]);
        p->workers[i] = NULL;
#else
        (void)pthread_join(p->workers[i], NULL);
#endif
    }
}

MsysWpHandle msys_wp_create(uint32_t thread_count, uint32_t queue_cap) {
    uint32_t n_threads = thread_count == 0u ? (msys_wp_cpu_count() / 2u) : thread_count;
    n_threads = msys_wp_clamp_u32(n_threads, MSYS_WP_MIN_THREADS, MSYS_WP_MAX_THREADS);
    uint32_t cap = msys_wp_clamp_u32(queue_cap, MSYS_WP_MIN_QUEUE_CAP, MSYS_WP_MAX_QUEUE_CAP);

    struct MsysWp *p = (struct MsysWp *)calloc(1u, sizeof(*p));
    if (!p) {
        return NULL;
    }
    p->queue = (MsysWpTask *)calloc((size_t)cap, sizeof(*p->queue));
    if (!p->queue) {
        free(p);
        return NULL;
    }
    if (!msys_wp_sync_init(p)) {
        free(p->queue);
        free(p);
        return NULL;
    }

    p->queue_cap = cap;
    p->worker_count = n_threads;

    uint32_t spawned = 0u;
    for (; spawned < n_threads; spawned++) {
#ifdef _WIN32
        uintptr_t raw = _beginthreadex(NULL, 0u, msys_wp_thread_entry, p, 0u, NULL);
        if (raw == (uintptr_t)0u) {
            break;
        }
        p->workers[spawned] = (HANDLE)raw;
#else
        if (pthread_create(&p->workers[spawned], NULL, msys_wp_thread_entry, p) != 0) {
            break;
        }
#endif
    }

    if (spawned < n_threads) {
        msys_wp_lock(&p->lock);
        p->stopping = 1;
        p->discarding = 1;
        msys_wp_cv_wake_all(&p->cv_work);
        msys_wp_unlock(&p->lock);

        msys_wp_join_range(p, spawned);
        msys_wp_sync_destroy(p);
        free(p->queue);
        free(p);
        return NULL;
    }

    return p;
}

int32_t msys_wp_submit(MsysWpHandle h, void (*fn)(void *), void *arg) {
    if (!h || !fn) {
        return MSYS_WP_ERR_INVALID;
    }
    struct MsysWp *p = h;
    msys_wp_lock(&p->lock);
    if (p->stopping) {
        msys_wp_unlock(&p->lock);
        return MSYS_WP_ERR_INVALID;
    }
    if (p->queued >= p->queue_cap) {
        msys_wp_unlock(&p->lock);
        return MSYS_WP_ERR_FULL;
    }
    p->queue[p->tail].fn = fn;
    p->queue[p->tail].arg = arg;
    p->tail++;
    if (p->tail == p->queue_cap) {
        p->tail = 0u;
    }
    p->queued++;
    if (p->idle_workers > 0u) {
        msys_wp_cv_wake_one(&p->cv_work);
    }
    msys_wp_unlock(&p->lock);
    return MSYS_WP_OK;
}

int32_t msys_wp_drain(MsysWpHandle h) {
    if (!h || g_tls_current_pool == h) {
        return MSYS_WP_ERR_INVALID;
    }
    struct MsysWp *p = h;
    msys_wp_lock(&p->lock);
    if (p->queued > 0u || p->active > 0u) {
        p->drain_waiters++;
        while (p->queued > 0u || p->active > 0u) {
            msys_wp_cv_wait(&p->cv_idle, &p->lock);
        }
        p->drain_waiters--;
        if (p->drain_waiters == 0u && p->stopping) {
            msys_wp_cv_wake_all(&p->cv_idle);
        }
    }
    int32_t rc = p->discarding ? MSYS_WP_ERR_INVALID : MSYS_WP_OK;
    msys_wp_unlock(&p->lock);
    return rc;
}

uint32_t msys_wp_pending(MsysWpHandle h) {
    if (!h) {
        return 0u;
    }
    struct MsysWp *p = h;
    msys_wp_lock(&p->lock);
    uint32_t pending = p->queued + p->active;
    msys_wp_unlock(&p->lock);
    return pending;
}

uint32_t msys_wp_worker_count(MsysWpHandle h) {
    if (!h) {
        return 0u;
    }
    return h->worker_count;
}

void msys_wp_destroy(MsysWpHandle h, int32_t drain_first) {
    if (!h || g_tls_current_pool == h) {
        return;
    }
    struct MsysWp *p = h;
    msys_wp_lock(&p->lock);
    p->stopping = 1;
    if (drain_first == 0) {
        p->discarding = 1;
        p->head = 0u;
        p->tail = 0u;
        p->queued = 0u;
        if (p->active == 0u && p->drain_waiters > 0u) {
            msys_wp_cv_wake_all(&p->cv_idle);
        }
    }
    msys_wp_cv_wake_all(&p->cv_work);
    msys_wp_unlock(&p->lock);

    msys_wp_join_range(p, p->worker_count);

    msys_wp_lock(&p->lock);
    while (p->drain_waiters > 0u) {
        msys_wp_cv_wait(&p->cv_idle, &p->lock);
    }
    msys_wp_unlock(&p->lock);

    msys_wp_sync_destroy(p);
    free(p->queue);
    free(p);
}
