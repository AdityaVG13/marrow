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
#include <string.h>

#ifdef _WIN32
#include <process.h>
#include <windows.h>
typedef SRWLOCK msys_wp_mutex_t;
typedef CONDITION_VARIABLE msys_wp_cond_t;
typedef HANDLE msys_wp_thread_t;
#define MSYS_WP_MUTEX_INIT SRWLOCK_INIT
#define MSYS_WP_COND_INIT CONDITION_VARIABLE_INIT
#else
#include <dlfcn.h>
#include <pthread.h>
#include <unistd.h>
typedef pthread_mutex_t msys_wp_mutex_t;
typedef pthread_cond_t msys_wp_cond_t;
typedef pthread_t msys_wp_thread_t;
#define MSYS_WP_MUTEX_INIT PTHREAD_MUTEX_INITIALIZER
#define MSYS_WP_COND_INIT PTHREAD_COND_INITIALIZER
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

#define MSYS_WP_SLOT_BITS 10u
#define MSYS_WP_MAX_POOLS (1u << MSYS_WP_SLOT_BITS)
#define MSYS_WP_SLOT_MASK (MSYS_WP_MAX_POOLS - 1u)
#define MSYS_WP_ALIGN_BITS 3u
#define MSYS_WP_ALIGN_MASK (((uintptr_t)1u << MSYS_WP_ALIGN_BITS) - (uintptr_t)1u)
#define MSYS_WP_GEN_SHIFT (MSYS_WP_SLOT_BITS + MSYS_WP_ALIGN_BITS)
#define MSYS_WP_GEN_MASK ((uintptr_t)UINTPTR_MAX >> MSYS_WP_GEN_SHIFT)

_Static_assert(
    sizeof(uintptr_t) * 8u > MSYS_WP_GEN_SHIFT + 8u,
    "uintptr_t too narrow for generation-tagged worker pool handle"
);

typedef struct MsysWpTask {
    void (*fn)(void *);
    void *arg;
} MsysWpTask;

struct MsysWpPool {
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
    // Protected by g_wp_reg_lock: pins held by blocking operations (drain).
    uint64_t pins;
    int destroying;
    msys_wp_thread_t workers[MSYS_WP_MAX_THREADS];
};

typedef struct MsysWpSlot {
    struct MsysWpPool *pool;
    uintptr_t gen;
    int reserved;
} MsysWpSlot;

// Lock ordering: g_wp_reg_lock -> p->lock. Never hold g_wp_reg_lock across
// blocking waits (cv_wait or thread join) or task execution.
static msys_wp_mutex_t g_wp_reg_lock = MSYS_WP_MUTEX_INIT;
static msys_wp_cond_t g_wp_reg_cv = MSYS_WP_COND_INIT;
static MsysWpSlot g_wp_slots[MSYS_WP_MAX_POOLS];
static size_t g_wp_next_slot = 0u;
static int32_t (*g_wp_thread_enter_fn)(void) = NULL;
static void (*g_wp_thread_exit_fn)(void) = NULL;
static void (*g_wp_vtp_worker_fn)(void *) = NULL;
static int g_wp_vtp_worker_checked = 0;
static int g_wp_enter_fn_checked = 0;
static int g_wp_exit_fn_checked = 0;

static void msys_wp_resolve_self_sym(const char *name, void *dst, size_t dst_size) {
    if (!name || !dst) {
        return;
    }
#ifdef _WIN32
    if (dst_size != sizeof(FARPROC)) {
        return;
    }
    HMODULE hm = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)(uintptr_t)&msys_wp_resolve_self_sym,
        &hm
    ) || !hm) {
        return;
    }
    FARPROC fp = GetProcAddress(hm, name);
    if (fp) {
        memcpy(dst, &fp, sizeof(fp));
    }
#else
    if (dst_size != sizeof(void *)) {
        return;
    }
    void *sym_ptr = NULL;
    Dl_info info;
    if (dladdr((const void *)(uintptr_t)&msys_wp_resolve_self_sym, &info) != 0 && info.dli_fname) {
        void *self = dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD);
        if (self) {
            sym_ptr = dlsym(self, name);
            (void)dlclose(self);
        }
    }
    if (!sym_ptr) {
        sym_ptr = dlsym(RTLD_DEFAULT, name);
    }
    if (sym_ptr) {
        memcpy(dst, &sym_ptr, sizeof(sym_ptr));
    }
#endif
}

static _Thread_local const struct MsysWpPool *g_tls_current_pool = NULL;

static uintptr_t msys_wp_next_gen(uintptr_t gen) {
    uintptr_t next = (gen + (uintptr_t)1u) & MSYS_WP_GEN_MASK;
    return next == (uintptr_t)0u ? (uintptr_t)1u : next;
}

static MsysWpHandle msys_wp_encode_handle(size_t idx, uintptr_t gen) {
    uintptr_t raw = ((gen << MSYS_WP_SLOT_BITS) | (uintptr_t)idx) << MSYS_WP_ALIGN_BITS;
    return (MsysWpHandle)raw;
}

static int msys_wp_decode_handle(MsysWpHandle h, size_t *idx_out, uintptr_t *gen_out) {
    if (!h) {
        return 0;
    }
    uintptr_t raw = (uintptr_t)h;
    if ((raw & MSYS_WP_ALIGN_MASK) != (uintptr_t)0u) {
        return 0;
    }
    uintptr_t shifted = raw >> MSYS_WP_ALIGN_BITS;
    size_t idx = (size_t)(shifted & (uintptr_t)MSYS_WP_SLOT_MASK);
    uintptr_t gen = shifted >> MSYS_WP_SLOT_BITS;
    if (gen == (uintptr_t)0u) {
        return 0;
    }
    *idx_out = idx;
    *gen_out = gen;
    return 1;
}

static struct MsysWpPool *msys_wp_lookup_locked(size_t idx, uintptr_t gen) {
    if (g_wp_slots[idx].gen == gen) {
        return g_wp_slots[idx].pool;
    }
    return NULL;
}

static int msys_wp_sync_init(struct MsysWpPool *p) {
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

static void msys_wp_sync_destroy(struct MsysWpPool *p) {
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

static struct MsysWpPool *msys_wp_pin(MsysWpHandle h) {
    size_t idx = 0u;
    uintptr_t gen = 0u;
    if (!msys_wp_decode_handle(h, &idx, &gen)) {
        return NULL;
    }
    msys_wp_lock(&g_wp_reg_lock);
    struct MsysWpPool *p = msys_wp_lookup_locked(idx, gen);
    if (p) {
        if (p->pins < UINT64_MAX) {
            p->pins++;
        } else {
            p = NULL;
        }
    }
    msys_wp_unlock(&g_wp_reg_lock);
    return p;
}

static void msys_wp_unpin(struct MsysWpPool *p) {
    msys_wp_lock(&g_wp_reg_lock);
    p->pins--;
    if (p->pins == 0u && p->destroying) {
        msys_wp_cv_wake_all(&g_wp_reg_cv);
    }
    msys_wp_unlock(&g_wp_reg_lock);
}

static void msys_wp_run_worker(struct MsysWpPool *p) {
    g_tls_current_pool = p;
    msys_wp_lock(&g_wp_reg_lock);
    int32_t (*enter_fn)(void) = g_wp_thread_enter_fn;
    int need_enter_resolve = (enter_fn == NULL && !g_wp_enter_fn_checked);
    msys_wp_unlock(&g_wp_reg_lock);
    if (need_enter_resolve) {
        int32_t (*resolved_enter)(void) = NULL;
        msys_wp_resolve_self_sym("blood_thread_enter", &resolved_enter, sizeof(resolved_enter));
        msys_wp_lock(&g_wp_reg_lock);
        if (!g_wp_enter_fn_checked && g_wp_thread_enter_fn == NULL) {
            g_wp_thread_enter_fn = resolved_enter;
        }
        g_wp_enter_fn_checked = 1;
        enter_fn = g_wp_thread_enter_fn;
        msys_wp_unlock(&g_wp_reg_lock);
    }
    if (enter_fn) {
        (void)enter_fn();
    }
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

    msys_wp_lock(&g_wp_reg_lock);
    void (*exit_fn)(void) = g_wp_thread_exit_fn;
    int need_resolve = (exit_fn == NULL && !g_wp_exit_fn_checked);
    msys_wp_unlock(&g_wp_reg_lock);
    if (need_resolve) {
        void (*resolved)(void) = NULL;
        msys_wp_resolve_self_sym("blood_thread_leave", &resolved, sizeof(resolved));
        msys_wp_lock(&g_wp_reg_lock);
        if (!g_wp_exit_fn_checked && g_wp_thread_exit_fn == NULL) {
            g_wp_thread_exit_fn = resolved;
        }
        g_wp_exit_fn_checked = 1;
        exit_fn = g_wp_thread_exit_fn;
        msys_wp_unlock(&g_wp_reg_lock);
    }
    if (exit_fn) {
        exit_fn();
    }
}

#ifdef _WIN32
static unsigned __stdcall msys_wp_thread_entry(void *arg) {
    msys_wp_run_worker((struct MsysWpPool *)arg);
    return 0u;
}
#else
static void *msys_wp_thread_entry(void *arg) {
    msys_wp_run_worker((struct MsysWpPool *)arg);
    return NULL;
}
#endif

static void msys_wp_join_range(struct MsysWpPool *p, uint32_t count) {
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

void msys_wp_set_thread_exit_fn(void (*fn)(void)) {
    msys_wp_lock(&g_wp_reg_lock);
    g_wp_thread_exit_fn = fn;
    g_wp_exit_fn_checked = 1;
    msys_wp_unlock(&g_wp_reg_lock);
}

void msys_wp_set_vtp_worker_fn(void (*fn)(void *)) {
    msys_wp_lock(&g_wp_reg_lock);
    g_wp_vtp_worker_fn = fn;
    g_wp_vtp_worker_checked = (fn != NULL);
    msys_wp_unlock(&g_wp_reg_lock);
}

static void (*msys_wp_resolve_vtp_worker(void))(void *) {
    msys_wp_lock(&g_wp_reg_lock);
    void (*fn)(void *) = g_wp_vtp_worker_fn;
    int checked = g_wp_vtp_worker_checked;
    msys_wp_unlock(&g_wp_reg_lock);
    if (checked) {
        return fn;
    }
    void (*resolved)(void *) = NULL;
    msys_wp_resolve_self_sym("mrt_vtp_mesh_worker", &resolved, sizeof(resolved));
    msys_wp_lock(&g_wp_reg_lock);
    g_wp_vtp_worker_fn = resolved;
    g_wp_vtp_worker_checked = 1;
    fn = g_wp_vtp_worker_fn;
    msys_wp_unlock(&g_wp_reg_lock);
    return fn;
}

MsysWpHandle msys_wp_create(uint32_t thread_count, uint32_t queue_cap) {
    uint32_t n_threads = thread_count;
    if (n_threads == 0u) {
        uint32_t cpus = msys_wp_cpu_count();
        n_threads = cpus <= 2u ? 1u : (cpus - 2u);
    }
    n_threads = msys_wp_clamp_u32(n_threads, MSYS_WP_MIN_THREADS, MSYS_WP_MAX_THREADS);
    uint32_t cap = msys_wp_clamp_u32(queue_cap, MSYS_WP_MIN_QUEUE_CAP, MSYS_WP_MAX_QUEUE_CAP);

    size_t slot_idx = MSYS_WP_MAX_POOLS;
    msys_wp_lock(&g_wp_reg_lock);
    for (size_t probe = 0u; probe < MSYS_WP_MAX_POOLS; probe++) {
        size_t i = (g_wp_next_slot + probe) & (size_t)MSYS_WP_SLOT_MASK;
        if (!g_wp_slots[i].reserved && g_wp_slots[i].pool == NULL) {
            g_wp_slots[i].reserved = 1;
            g_wp_next_slot = (i + 1u) & (size_t)MSYS_WP_SLOT_MASK;
            slot_idx = i;
            break;
        }
    }
    msys_wp_unlock(&g_wp_reg_lock);
    if (slot_idx == MSYS_WP_MAX_POOLS) {
        return NULL;
    }

    struct MsysWpPool *p = (struct MsysWpPool *)calloc(1u, sizeof(*p));
    if (!p) {
        msys_wp_lock(&g_wp_reg_lock);
        g_wp_slots[slot_idx].reserved = 0;
        msys_wp_unlock(&g_wp_reg_lock);
        return NULL;
    }
    p->queue = (MsysWpTask *)calloc((size_t)cap, sizeof(*p->queue));
    if (!p->queue) {
        free(p);
        msys_wp_lock(&g_wp_reg_lock);
        g_wp_slots[slot_idx].reserved = 0;
        msys_wp_unlock(&g_wp_reg_lock);
        return NULL;
    }
    if (!msys_wp_sync_init(p)) {
        free(p->queue);
        free(p);
        msys_wp_lock(&g_wp_reg_lock);
        g_wp_slots[slot_idx].reserved = 0;
        msys_wp_unlock(&g_wp_reg_lock);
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
        msys_wp_lock(&g_wp_reg_lock);
        g_wp_slots[slot_idx].reserved = 0;
        msys_wp_unlock(&g_wp_reg_lock);
        return NULL;
    }

    msys_wp_lock(&g_wp_reg_lock);
    uintptr_t gen = g_wp_slots[slot_idx].gen;
    if (gen == (uintptr_t)0u) {
        gen = (uintptr_t)1u;
        g_wp_slots[slot_idx].gen = gen;
    }
    g_wp_slots[slot_idx].pool = p;
    msys_wp_unlock(&g_wp_reg_lock);
    return msys_wp_encode_handle(slot_idx, gen);
}

int32_t msys_wp_submit(MsysWpHandle h, void (*fn)(void *), void *arg) {
    uintptr_t fn_raw = 0u;
    memcpy(&fn_raw, &fn, sizeof(fn_raw));
    if (fn_raw == (uintptr_t)0u) {
        return MSYS_WP_ERR_INVALID;
    }
    if (fn_raw == MSYS_WP_FN_VTP_MESH_WORKER) {
        fn = msys_wp_resolve_vtp_worker();
        if (!fn) {
            return MSYS_WP_ERR_INVALID;
        }
    }
    size_t idx = 0u;
    uintptr_t gen = 0u;
    if (!msys_wp_decode_handle(h, &idx, &gen)) {
        return MSYS_WP_ERR_INVALID;
    }
    msys_wp_lock(&g_wp_reg_lock);
    struct MsysWpPool *p = msys_wp_lookup_locked(idx, gen);
    if (!p) {
        msys_wp_unlock(&g_wp_reg_lock);
        return MSYS_WP_ERR_INVALID;
    }
    msys_wp_lock(&p->lock);
    if (p->stopping) {
        msys_wp_unlock(&p->lock);
        msys_wp_unlock(&g_wp_reg_lock);
        return MSYS_WP_ERR_INVALID;
    }
    if (p->queued >= p->queue_cap) {
        msys_wp_unlock(&p->lock);
        msys_wp_unlock(&g_wp_reg_lock);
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
    msys_wp_unlock(&g_wp_reg_lock);
    return MSYS_WP_OK;
}

int32_t msys_wp_drain(MsysWpHandle h) {
    struct MsysWpPool *p = msys_wp_pin(h);
    if (!p) {
        return MSYS_WP_ERR_INVALID;
    }
    if (g_tls_current_pool == p) {
        msys_wp_unpin(p);
        return MSYS_WP_ERR_INVALID;
    }
    msys_wp_lock(&p->lock);
    if (p->queued > 0u || p->active > 0u) {
        p->drain_waiters++;
        while (p->queued > 0u || p->active > 0u) {
            msys_wp_cv_wait(&p->cv_idle, &p->lock);
        }
        p->drain_waiters--;
    }
    int32_t rc = p->discarding ? MSYS_WP_ERR_INVALID : MSYS_WP_OK;
    msys_wp_unlock(&p->lock);
    msys_wp_unpin(p);
    return rc;
}

uint32_t msys_wp_pending(MsysWpHandle h) {
    size_t idx = 0u;
    uintptr_t gen = 0u;
    if (!msys_wp_decode_handle(h, &idx, &gen)) {
        return 0u;
    }
    msys_wp_lock(&g_wp_reg_lock);
    struct MsysWpPool *p = msys_wp_lookup_locked(idx, gen);
    if (!p) {
        msys_wp_unlock(&g_wp_reg_lock);
        return 0u;
    }
    msys_wp_lock(&p->lock);
    uint32_t pending = p->queued + p->active;
    msys_wp_unlock(&p->lock);
    msys_wp_unlock(&g_wp_reg_lock);
    return pending;
}

uint32_t msys_wp_worker_count(MsysWpHandle h) {
    size_t idx = 0u;
    uintptr_t gen = 0u;
    if (!msys_wp_decode_handle(h, &idx, &gen)) {
        return 0u;
    }
    msys_wp_lock(&g_wp_reg_lock);
    struct MsysWpPool *p = msys_wp_lookup_locked(idx, gen);
    uint32_t count = p ? p->worker_count : 0u;
    msys_wp_unlock(&g_wp_reg_lock);
    return count;
}

void msys_wp_destroy(MsysWpHandle h, int32_t drain_first) {
    size_t idx = 0u;
    uintptr_t gen = 0u;
    if (!msys_wp_decode_handle(h, &idx, &gen)) {
        return;
    }
    struct MsysWpPool *p = NULL;
    msys_wp_lock(&g_wp_reg_lock);
    struct MsysWpPool *cand = msys_wp_lookup_locked(idx, gen);
    if (cand && g_tls_current_pool != cand) {
        p = cand;
        // Stop and discard under g_wp_reg_lock -> p->lock before unregistering
        // so no worker can dequeue a discarded task after h becomes invalid.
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
        p->destroying = 1;
        g_wp_slots[idx].pool = NULL;
        g_wp_slots[idx].reserved = 0;
        g_wp_slots[idx].gen = msys_wp_next_gen(gen);
    }
    msys_wp_unlock(&g_wp_reg_lock);
    if (!p) {
        return;
    }

    msys_wp_join_range(p, p->worker_count);

    // Wait for every pinned drain call to unlock p->lock and drop its pin.
    msys_wp_lock(&g_wp_reg_lock);
    while (p->pins > 0u) {
        msys_wp_cv_wait(&g_wp_reg_cv, &g_wp_reg_lock);
    }
    msys_wp_unlock(&g_wp_reg_lock);

    msys_wp_sync_destroy(p);
    free(p->queue);
    free(p);
}
