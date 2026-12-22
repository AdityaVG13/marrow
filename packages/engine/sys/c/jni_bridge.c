/* Zero-JDK-header JNI forwarders for com.marrow.bridge.MarrowNative.
 * Resolves marrow_* / blood_* via explicit callback registration or lazy
 * self-module symbol lookup so marrow/sys links standalone with no unresolved symbols. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <stddef.h>
#include <stdint.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#define MSYS_JNIEXPORT __declspec(dllexport)
#define MSYS_JNICALL __stdcall
#else
#include <dlfcn.h>
#include <sched.h>
#define MSYS_JNIEXPORT __attribute__((visibility("default")))
#define MSYS_JNICALL
#endif

typedef void *JNIEnv;
typedef void *jclass;
typedef int64_t jlong;
typedef int32_t jint;

typedef int32_t (*msys_jni_abi_version_fn)(void);
typedef int32_t (*msys_jni_init_fn)(uint64_t frame_addr, uint64_t gl_loader);
typedef void (*msys_jni_shutdown_fn)(void);
typedef uint32_t (*msys_jni_dispatch_fn)(uint64_t frame_addr, uint64_t hook_bit);
typedef void (*msys_jni_on_resize_fn)(uint64_t frame_addr, int32_t w, int32_t h);
typedef int32_t (*msys_jni_poll_control_fn)(uint64_t frame_addr);
typedef int64_t (*msys_jni_query_fn)(uint64_t kind, uint64_t arg, uint64_t out_ptr, uint64_t out_len);
typedef int32_t (*msys_jni_thread_enter_fn)(void);
typedef void (*msys_jni_thread_leave_fn)(void);
typedef int32_t (*msys_jni_last_trap_fn)(void);

_Static_assert(sizeof(void (*)(void)) == sizeof(uintptr_t), "function pointer size mismatch");
_Static_assert(sizeof(void *) == sizeof(uintptr_t), "object pointer size mismatch");

typedef struct MsysJniCbs {
    msys_jni_abi_version_fn abi_version;
    msys_jni_init_fn init;
    msys_jni_shutdown_fn shutdown;
    msys_jni_dispatch_fn dispatch;
    msys_jni_on_resize_fn on_resize;
    msys_jni_poll_control_fn poll_control;
    msys_jni_query_fn query;
    msys_jni_thread_enter_fn thread_enter;
    msys_jni_thread_leave_fn thread_leave;
    msys_jni_last_trap_fn last_trap;
} MsysJniCbs;

static MsysJniCbs g_jni_cbs;
/* 0 = unprobed, 1 = updating/probing, 2 = ready. */
#ifdef _WIN32
static volatile LONG g_jni_state = 0;
#else
static int g_jni_state = 0;
#endif

static void msys_jni_yield(void) {
#ifdef _WIN32
    SwitchToThread();
#else
    sched_yield();
#endif
}

static int msys_jni_state_load(void) {
#ifdef _WIN32
    return (int)InterlockedCompareExchange(&g_jni_state, 0, 0);
#else
    return __atomic_load_n(&g_jni_state, __ATOMIC_ACQUIRE);
#endif
}

static int msys_jni_state_cas(int expected, int desired) {
#ifdef _WIN32
    return InterlockedCompareExchange(&g_jni_state, (LONG)desired, (LONG)expected) == (LONG)expected;
#else
    return __atomic_compare_exchange_n(
        &g_jni_state, &expected, desired, 0, __ATOMIC_ACQ_REL, __ATOMIC_ACQUIRE
    );
#endif
}

static void msys_jni_state_release_ready(void) {
#ifdef _WIN32
    InterlockedExchange(&g_jni_state, 2);
#else
    __atomic_store_n(&g_jni_state, 2, __ATOMIC_RELEASE);
#endif
}

static void msys_assign_fn(void *dst, uint64_t addr) {
    uintptr_t p = (addr != 0u && (uint64_t)(uintptr_t)addr == addr) ? (uintptr_t)addr : 0u;
    memcpy(dst, &p, sizeof(p));
}

void msys_register_jni_cbs(
    uint64_t abi_version,
    uint64_t init,
    uint64_t shutdown,
    uint64_t dispatch,
    uint64_t on_resize,
    uint64_t poll_control,
    uint64_t query,
    uint64_t thread_enter,
    uint64_t thread_leave,
    uint64_t last_trap
) {
    MsysJniCbs next;
    memset(&next, 0, sizeof(next));
    msys_assign_fn(&next.abi_version, abi_version);
    msys_assign_fn(&next.init, init);
    msys_assign_fn(&next.shutdown, shutdown);
    msys_assign_fn(&next.dispatch, dispatch);
    msys_assign_fn(&next.on_resize, on_resize);
    msys_assign_fn(&next.poll_control, poll_control);
    msys_assign_fn(&next.query, query);
    msys_assign_fn(&next.thread_enter, thread_enter);
    msys_assign_fn(&next.thread_leave, thread_leave);
    msys_assign_fn(&next.last_trap, last_trap);

    for (;;) {
        int cur = msys_jni_state_load();
        if (cur != 1 && msys_jni_state_cas(cur, 1)) break;
        msys_jni_yield();
    }
    g_jni_cbs = next;
    msys_jni_state_release_ready();
}

static void *msys_self_sym(const char *name) {
#ifdef _WIN32
    HMODULE hm = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)(uintptr_t)&msys_register_jni_cbs,
        &hm
    ) || !hm) {
        return NULL;
    }
    return (void *)GetProcAddress(hm, name);
#else
    Dl_info info;
    if (dladdr((const void *)(uintptr_t)&msys_register_jni_cbs, &info) != 0 && info.dli_fname) {
        void *self = dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD);
        if (self) {
            void *p = dlsym(self, name);
            dlclose(self);
            if (p) return p;
        }
    }
    return dlsym(RTLD_DEFAULT, name);
#endif
}

static void msys_jni_ensure(void) {
    for (;;) {
        int cur = msys_jni_state_load();
        if (cur == 2) return;
        if (cur == 0 && msys_jni_state_cas(0, 1)) break;
        msys_jni_yield();
    }
    MsysJniCbs resolved;
    memset(&resolved, 0, sizeof(resolved));
#define RESOLVE(field, sym) do { \
    void *sym_ptr = msys_self_sym(sym); \
    if (sym_ptr) memcpy(&resolved.field, &sym_ptr, sizeof(resolved.field)); \
} while (0)
    RESOLVE(abi_version, "marrow_abi_version");
    RESOLVE(init, "marrow_init");
    RESOLVE(shutdown, "marrow_shutdown");
    RESOLVE(dispatch, "marrow_dispatch");
    RESOLVE(on_resize, "marrow_on_resize");
    RESOLVE(poll_control, "marrow_poll_control");
    RESOLVE(query, "marrow_query");
    RESOLVE(thread_enter, "blood_thread_enter");
    RESOLVE(thread_leave, "blood_thread_leave");
    RESOLVE(last_trap, "blood_cdylib_last_trap");
#undef RESOLVE
    g_jni_cbs = resolved;
    msys_jni_state_release_ready();
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_abiVersion(JNIEnv env, jclass cls) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_abi_version_fn fn = g_jni_cbs.abi_version;
    return fn ? fn() : 0;
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_init(
    JNIEnv env, jclass cls, jlong frame_addr, jlong gl_loader
) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_init_fn fn = g_jni_cbs.init;
    return fn ? fn((uint64_t)frame_addr, (uint64_t)gl_loader) : -1;
}

MSYS_JNIEXPORT void MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_shutdown(JNIEnv env, jclass cls) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_shutdown_fn fn = g_jni_cbs.shutdown;
    if (fn) fn();
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_dispatch(
    JNIEnv env, jclass cls, jlong frame_addr, jlong hook_bit
) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_dispatch_fn fn = g_jni_cbs.dispatch;
    return fn ? (jint)fn((uint64_t)frame_addr, (uint64_t)hook_bit) : 0;
}

MSYS_JNIEXPORT void MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_onResize(
    JNIEnv env, jclass cls, jlong frame_addr, jint w, jint h
) {
    (void)env; (void)cls;
    if (w < 0 || h < 0) return;
    msys_jni_ensure();
    msys_jni_on_resize_fn fn = g_jni_cbs.on_resize;
    if (fn) fn((uint64_t)frame_addr, w, h);
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_pollControl(
    JNIEnv env, jclass cls, jlong frame_addr
) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_poll_control_fn fn = g_jni_cbs.poll_control;
    return fn ? fn((uint64_t)frame_addr) : -1;
}

MSYS_JNIEXPORT jlong MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_query(
    JNIEnv env, jclass cls, jlong kind, jlong arg, jlong out_addr, jlong out_cap
) {
    (void)env; (void)cls;
    if (out_cap < 0) return -1;
    uint64_t uaddr = (uint64_t)out_addr;
    uint64_t ucap = (uint64_t)out_cap;
    if (uaddr == 0u && ucap > 0u) return -1;
    if ((uaddr != 0u && (uint64_t)(uintptr_t)uaddr != uaddr) || ucap > (uint64_t)SIZE_MAX) return -1;
    msys_jni_ensure();
    msys_jni_query_fn fn = g_jni_cbs.query;
    if (!fn) return -1;
    return (jlong)fn((uint64_t)kind, (uint64_t)arg, uaddr, ucap);
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_threadEnter(JNIEnv env, jclass cls) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_thread_enter_fn fn = g_jni_cbs.thread_enter;
    return fn ? fn() : 0;
}

MSYS_JNIEXPORT void MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_threadLeave(JNIEnv env, jclass cls) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_thread_leave_fn fn = g_jni_cbs.thread_leave;
    if (fn) fn();
}

MSYS_JNIEXPORT jint MSYS_JNICALL Java_com_marrow_bridge_MarrowNative_lastTrap(JNIEnv env, jclass cls) {
    (void)env; (void)cls;
    msys_jni_ensure();
    msys_jni_last_trap_fn fn = g_jni_cbs.last_trap;
    return fn ? fn() : 0;
}
