/* Zero-JDK-header JNI bridge helpers for com.marrow.bridge.MarrowNative.
 * Exported as plain C msys_jni_* entrypoints and re-exported under the exact
 * Java_com_marrow_bridge_MarrowNative_* ABI by Blood @export shims in
 * packages/runtime/jni_exports.blood so linkers using -exported_symbols_list
 * and -dead_strip (such as macOS arm64) keep all 15 symbols with no duplicate
 * symbol collisions across PE, ELF, and Mach-O.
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
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#define MSYS_JNICALL __stdcall
#else
#include <dlfcn.h>
#include <pthread.h>
#define MSYS_JNICALL
#endif

// Matches standard C jni.h / jni_md.h without requiring JDK headers.
// Native methods receive JNIEnv *env in register 0 (passed as uint64_t from
// Blood @export forwarding shims across all 64-bit ABIs).
struct JNINativeInterface_;
typedef const struct JNINativeInterface_ *JNIEnv;
struct _jobject;
typedef struct _jobject *jobject;
typedef jobject jarray;
typedef jarray jbyteArray;
#ifdef _WIN32
typedef long jint;
#else
typedef int jint;
#endif
typedef jint jsize;
typedef signed char jbyte;
typedef unsigned char jboolean;

/* Standard JNI version constants and JNINativeInterface_ function-table slot
 * indices. Slot 4 is GetVersion (JNI 1.1+); slot 16 is ExceptionDescribe and
 * slot 17 is ExceptionClear; slot 228 is ExceptionCheck (JNI 1.2+); slot 229
 * is NewDirectByteBuffer and slot 230 is GetDirectBufferAddress (JNI 1.4+). */
#define MSYS_JNI_VERSION_1_2 0x00010002
#define MSYS_JNI_VERSION_1_4 0x00010004
#define MSYS_JNI_IDX_GET_VERSION 4u
#define MSYS_JNI_IDX_EXCEPTION_CLEAR 17u
#define MSYS_JNI_IDX_GET_ARRAY_LENGTH 171u
#define MSYS_JNI_IDX_GET_BYTE_ARRAY_REGION 200u
#define MSYS_JNI_IDX_EXCEPTION_CHECK 228u
#define MSYS_JNI_IDX_GET_DIRECT_BUFFER_ADDRESS 230u

#define MSYS_JNI_STACK_BUF_BYTES 4096u
#define MSYS_JNI_MAX_PATH_BYTES 4096u
#define MSYS_JNI_MAX_KEY_BYTES 4096u
#define MSYS_JNI_MAX_VAL_BYTES (5u * 1024u * 1024u)

typedef jint (MSYS_JNICALL *msys_jni_env_get_version_fn)(JNIEnv *env);
typedef void (MSYS_JNICALL *msys_jni_env_exception_clear_fn)(JNIEnv *env);
typedef jsize (MSYS_JNICALL *msys_jni_env_get_array_len_fn)(JNIEnv *env, jarray arr);
typedef void (MSYS_JNICALL *msys_jni_env_get_byte_region_fn)(
    JNIEnv *env, jbyteArray arr, jsize start, jsize len, jbyte *buf
);
typedef jboolean (MSYS_JNICALL *msys_jni_env_exception_check_fn)(JNIEnv *env);
typedef void *(MSYS_JNICALL *msys_jni_env_get_direct_addr_fn)(JNIEnv *env, jobject buf);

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

typedef int64_t (*msys_jni_mmap_clot_fn)(uint64_t slot, uint64_t path_ptr, uint64_t path_len);
typedef int32_t (*msys_jni_reload_mod_fn)(
    uint64_t slot, uint64_t dll_ptr, uint64_t dll_len, uint64_t shadow_ptr, uint64_t shadow_len
);
typedef int32_t (*msys_jni_set_config_fn)(
    uint64_t flags, uint64_t key_ptr, uint64_t key_len, uint64_t val_ptr, uint64_t val_len
);

_Static_assert(sizeof(void (*)(void)) == sizeof(uintptr_t), "function pointer size mismatch");
_Static_assert(sizeof(void *) == sizeof(uintptr_t), "object pointer size mismatch");
_Static_assert(sizeof(uintptr_t) <= sizeof(uint64_t), "pointer wider than uint64_t");
_Static_assert(sizeof(jint) == 4, "jint size mismatch");
_Static_assert(sizeof(jbyte) == 1, "jbyte size mismatch");
_Static_assert(sizeof(jboolean) == 1, "jboolean size mismatch");
_Static_assert(sizeof(JNIEnv *) == sizeof(uintptr_t), "JNIEnv pointer size mismatch");
_Static_assert(sizeof(jobject) == sizeof(uintptr_t), "jobject pointer size mismatch");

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

typedef struct MsysJniExtCbs {
    msys_jni_mmap_clot_fn mmap_clot;
    msys_jni_reload_mod_fn reload_mod;
    msys_jni_set_config_fn set_config;
} MsysJniExtCbs;

#ifdef _WIN32
static SRWLOCK g_jni_lock = SRWLOCK_INIT;
#else
static pthread_rwlock_t g_jni_lock = PTHREAD_RWLOCK_INITIALIZER;
#endif

static MsysJniCbs g_jni_cbs;
static int g_jni_ready = 0;

static MsysJniExtCbs g_jni_ext_cbs;
static int g_jni_ext_ready = 0;

/* Incremented on every explicit callback registration so stale thread-local
 * traps captured under an older callback table are ignored on all threads. */
static uint64_t g_jni_cb_gen = 1u;

/* Captures blood_cdylib_last_trap() right after each forwarded marrow_* call,
 * before the outer Blood @export JNI wrapper clears Blood's thread-local trap
 * flag on clean exit. Read-and-cleared by msys_jni_last_trap() and reset on
 * entry to every forwarded runtime entrypoint (not directBufferAddress). */
static _Thread_local int32_t g_jni_last_trap = 0;
static _Thread_local uint64_t g_jni_last_trap_gen = 0u;
static _Thread_local int g_jni_trap_captured = 0;

static void msys_jni_rdlock(void) {
#ifdef _WIN32
    AcquireSRWLockShared(&g_jni_lock);
#else
    (void)pthread_rwlock_rdlock(&g_jni_lock);
#endif
}

static void msys_jni_rdunlock(void) {
#ifdef _WIN32
    ReleaseSRWLockShared(&g_jni_lock);
#else
    (void)pthread_rwlock_unlock(&g_jni_lock);
#endif
}

static void msys_jni_wrlock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_jni_lock);
#else
    (void)pthread_rwlock_wrlock(&g_jni_lock);
#endif
}

static void msys_jni_wrunlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_jni_lock);
#else
    (void)pthread_rwlock_unlock(&g_jni_lock);
#endif
}

static uint64_t msys_jni_current_gen(void) {
    msys_jni_rdlock();
    uint64_t gen = g_jni_cb_gen;
    msys_jni_rdunlock();
    return gen;
}

static void msys_jni_clear_trap(void) {
    g_jni_last_trap = 0;
    g_jni_trap_captured = 0;
}

static void *msys_jni_ptr(uint64_t addr) {
    if (addr == 0u || (uint64_t)(uintptr_t)addr != addr) return NULL;
    return (void *)(uintptr_t)addr;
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

    msys_jni_wrlock();
    g_jni_cbs = next;
    g_jni_ready = 1;
    g_jni_cb_gen++;
    if (g_jni_cb_gen == 0u) g_jni_cb_gen = 1u;
    msys_jni_wrunlock();
    msys_jni_clear_trap();
}

void msys_jni_register_ext(
    uint64_t mmap_clot,
    uint64_t reload_mod,
    uint64_t set_config
) {
    MsysJniExtCbs next;
    memset(&next, 0, sizeof(next));
    msys_assign_fn(&next.mmap_clot, mmap_clot);
    msys_assign_fn(&next.reload_mod, reload_mod);
    msys_assign_fn(&next.set_config, set_config);

    msys_jni_wrlock();
    g_jni_ext_cbs = next;
    g_jni_ext_ready = 1;
    g_jni_cb_gen++;
    if (g_jni_cb_gen == 0u) g_jni_cb_gen = 1u;
    msys_jni_wrunlock();
    msys_jni_clear_trap();
}

static void msys_resolve_self_sym(const char *name, void *dst, size_t dst_size) {
    if (!name || !dst) return;
#ifdef _WIN32
    if (dst_size != sizeof(FARPROC)) return;
    HMODULE hm = NULL;
    if (!GetModuleHandleExA(
        GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS | GET_MODULE_HANDLE_EX_FLAG_UNCHANGED_REFCOUNT,
        (LPCSTR)(uintptr_t)&msys_register_jni_cbs,
        &hm
    ) || !hm) {
        return;
    }
    FARPROC fp = GetProcAddress(hm, name);
    if (fp) memcpy(dst, &fp, sizeof(fp));
#else
    if (dst_size != sizeof(void *)) return;
    void *sym_ptr = NULL;
    Dl_info info;
    if (dladdr((const void *)(uintptr_t)&msys_register_jni_cbs, &info) != 0 && info.dli_fname) {
        void *self = dlopen(info.dli_fname, RTLD_LAZY | RTLD_NOLOAD);
        if (self) {
            sym_ptr = dlsym(self, name);
            (void)dlclose(self);
        }
    }
    if (!sym_ptr) {
        sym_ptr = dlsym(RTLD_DEFAULT, name);
    }
    if (sym_ptr) memcpy(dst, &sym_ptr, sizeof(sym_ptr));
#endif
}

typedef struct MsysJniExcOps {
    msys_jni_env_exception_check_fn check;
    msys_jni_env_exception_clear_fn clear;
} MsysJniExcOps;

static void msys_jni_snapshot(MsysJniCbs *cbs_out, MsysJniExtCbs *ext_out, uint64_t *gen_out) {
    int need_ext = (ext_out != NULL);
    msys_jni_rdlock();
    int have_core = g_jni_ready;
    int have_ext = g_jni_ext_ready;
    if (have_core && (!need_ext || have_ext)) {
        if (cbs_out) *cbs_out = g_jni_cbs;
        if (ext_out) *ext_out = g_jni_ext_cbs;
        if (gen_out) *gen_out = g_jni_cb_gen;
        msys_jni_rdunlock();
        return;
    }
    msys_jni_rdunlock();

    MsysJniCbs resolved_core;
    memset(&resolved_core, 0, sizeof(resolved_core));
    if (!have_core) {
#define RESOLVE(field, sym) msys_resolve_self_sym((sym), &resolved_core.field, sizeof(resolved_core.field))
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
    }

    MsysJniExtCbs resolved_ext;
    memset(&resolved_ext, 0, sizeof(resolved_ext));
    if (need_ext && !have_ext) {
#define RESOLVE_EXT(field, sym) msys_resolve_self_sym((sym), &resolved_ext.field, sizeof(resolved_ext.field))
        RESOLVE_EXT(mmap_clot, "marrow_mmap_clot");
        RESOLVE_EXT(reload_mod, "marrow_reload_mod");
        RESOLVE_EXT(set_config, "marrow_set_config");
#undef RESOLVE_EXT
    }

    msys_jni_wrlock();
    if (!g_jni_ready && !have_core) {
        g_jni_cbs = resolved_core;
        g_jni_ready = 1;
    }
    if (need_ext && !g_jni_ext_ready && !have_ext) {
        g_jni_ext_cbs = resolved_ext;
        g_jni_ext_ready = 1;
    }
    if (cbs_out) *cbs_out = g_jni_cbs;
    if (ext_out) *ext_out = g_jni_ext_cbs;
    if (gen_out) *gen_out = g_jni_cb_gen;
    msys_jni_wrunlock();
}

static int msys_jni_load_fn(JNIEnv *env, size_t idx, void *dst, size_t dst_size) {
    typedef void (*msys_generic_fn)(void);
    if (!env || !dst || dst_size != sizeof(msys_generic_fn)) return 0;
    if (idx > SIZE_MAX / sizeof(msys_generic_fn)) return 0;
    const unsigned char *vtable_bytes = NULL;
    memcpy(&vtable_bytes, env, sizeof(vtable_bytes));
    if (!vtable_bytes) return 0;
    msys_generic_fn fn = NULL;
    memcpy(&fn, vtable_bytes + idx * sizeof(fn), sizeof(fn));
    if (!fn) return 0;
    memcpy(dst, &fn, sizeof(fn));
    return 1;
}

static jint msys_jni_get_version(JNIEnv *env) {
    msys_jni_env_get_version_fn get_ver = NULL;
    if (!msys_jni_load_fn(env, MSYS_JNI_IDX_GET_VERSION, &get_ver, sizeof(get_ver))) {
        return 0;
    }
    return get_ver(env);
}

/* Validates JNI version >= min_version and preloads ExceptionCheck/ExceptionClear
 * before any potentially throwing JNI call, because GetVersion is not permitted
 * while a JNI exception is pending. Returns 1 on success, 0 on failure. */
static int msys_jni_prepare_exc(JNIEnv *env, jint min_version, MsysJniExcOps *ops) {
    if (!env || !ops) return 0;
    memset(ops, 0, sizeof(*ops));
    if (min_version < MSYS_JNI_VERSION_1_2) min_version = MSYS_JNI_VERSION_1_2;
    if (msys_jni_get_version(env) < min_version) return 0;
    if (!msys_jni_load_fn(env, MSYS_JNI_IDX_EXCEPTION_CHECK, &ops->check, sizeof(ops->check))) {
        return 0;
    }
    (void)msys_jni_load_fn(env, MSYS_JNI_IDX_EXCEPTION_CLEAR, &ops->clear, sizeof(ops->clear));
    return 1;
}

/* Checks and clears any pending JNI exception using preloaded JNI 1.2+ hooks
 * only (never calls GetVersion). Returns 1 if an exception was pending or if
 * ops is invalid (fail closed), 0 if clear. */
static int msys_jni_clear_exception(JNIEnv *env, const MsysJniExcOps *ops) {
    if (!env || !ops || !ops->check) return 1;
    if (!ops->check(env)) return 0;
    if (ops->clear) {
        ops->clear(env);
    }
    return 1;
}

/* Copies a Java byte[] into stack_buf (or heap when len > stack_cap).
 * Avoids pinning JVM heap arrays across runtime calls. When arr is NULL
 * or empty and allow_empty is non-zero, writes (0, 0) and returns 0.
 * Caller must pass *out_heap to free() after use. */
static int msys_jni_copy_bytes(
    JNIEnv *env,
    const MsysJniExcOps *exc_ops,
    jbyteArray arr,
    size_t max_len,
    int allow_empty,
    uint8_t *stack_buf,
    size_t stack_cap,
    uint8_t **out_heap,
    uint64_t *out_ptr,
    uint64_t *out_len
) {
    *out_heap = NULL;
    *out_ptr = 0u;
    *out_len = 0u;
    if (!arr) return allow_empty ? 0 : -1;
    if (msys_jni_clear_exception(env, exc_ops)) return -1;

    msys_jni_env_get_array_len_fn get_len = NULL;
    if (!msys_jni_load_fn(env, MSYS_JNI_IDX_GET_ARRAY_LENGTH, &get_len, sizeof(get_len))) {
        return -1;
    }
    jsize raw_len = get_len(env, arr);
    if (msys_jni_clear_exception(env, exc_ops)) return -1;
    if (raw_len < 0) return -1;
    if (raw_len == 0) return allow_empty ? 0 : -1;

    size_t len = (size_t)raw_len;
    if (len > max_len) return -1;

    msys_jni_env_get_byte_region_fn get_region = NULL;
    if (!msys_jni_load_fn(env, MSYS_JNI_IDX_GET_BYTE_ARRAY_REGION, &get_region, sizeof(get_region))) {
        return -1;
    }

    uint8_t *dst = stack_buf;
    if (len > stack_cap) {
        dst = (uint8_t *)malloc(len);
        if (!dst) return -1;
        *out_heap = dst;
    }

    get_region(env, arr, 0, raw_len, (jbyte *)dst);
    if (msys_jni_clear_exception(env, exc_ops)) {
        free(*out_heap);
        *out_heap = NULL;
        return -1;
    }

    *out_ptr = (uint64_t)(uintptr_t)dst;
    *out_len = (uint64_t)len;
    return 0;
}

/* Reads and drains the trap state from the same callback generation that was
 * invoked. Never tags an old trap with a newer generation and never overwrites
 * a trap recorded under a different generation (for example after reentrant
 * callback re-registration). */
static void msys_jni_capture_trap(msys_jni_last_trap_fn last_trap_fn, uint64_t snap_gen) {
    int32_t trap = last_trap_fn ? last_trap_fn() : 0;
    if (msys_jni_current_gen() != snap_gen) {
        return;
    }
    g_jni_last_trap = trap;
    g_jni_last_trap_gen = snap_gen;
    g_jni_trap_captured = 1;
}

int32_t msys_jni_abi_version(uint64_t env_raw, uint64_t cls_raw) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.abi_version) return 0;
    int32_t rc = cbs.abi_version();
    msys_jni_capture_trap(cbs.last_trap, gen);
    return rc;
}

int32_t msys_jni_init(uint64_t env_raw, uint64_t cls_raw, int64_t frame_addr, int64_t gl_loader) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.init) return -1;
    int32_t rc = cbs.init((uint64_t)frame_addr, (uint64_t)gl_loader);
    msys_jni_capture_trap(cbs.last_trap, gen);
    return rc;
}

void msys_jni_shutdown(uint64_t env_raw, uint64_t cls_raw) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.shutdown) return;
    cbs.shutdown();
    msys_jni_capture_trap(cbs.last_trap, gen);
}

int32_t msys_jni_dispatch(uint64_t env_raw, uint64_t cls_raw, int64_t frame_addr, int64_t hook_bit) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.dispatch) return 0;
    int32_t rc = (int32_t)cbs.dispatch((uint64_t)frame_addr, (uint64_t)hook_bit);
    msys_jni_capture_trap(cbs.last_trap, gen);
    return rc;
}

void msys_jni_on_resize(uint64_t env_raw, uint64_t cls_raw, int64_t frame_addr, int32_t w, int32_t h) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    if (w < 0 || h < 0) return;
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.on_resize) return;
    cbs.on_resize((uint64_t)frame_addr, w, h);
    msys_jni_capture_trap(cbs.last_trap, gen);
}

int32_t msys_jni_poll_control(uint64_t env_raw, uint64_t cls_raw, int64_t frame_addr) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.poll_control) return -1;
    int32_t rc = cbs.poll_control((uint64_t)frame_addr);
    msys_jni_capture_trap(cbs.last_trap, gen);
    return rc;
}

int64_t msys_jni_query(
    uint64_t env_raw, uint64_t cls_raw, int64_t kind, int64_t arg, int64_t out_addr, int64_t out_cap
) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    if (out_cap < 0) return -1;
    uint64_t uaddr = (uint64_t)out_addr;
    uint64_t ucap = (uint64_t)out_cap;
    if (uaddr == 0u && ucap > 0u) return -1;
    if ((uaddr != 0u && (uint64_t)(uintptr_t)uaddr != uaddr) || ucap > (uint64_t)SIZE_MAX) return -1;
    MsysJniCbs cbs;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, NULL, &gen);
    if (!cbs.query) return -1;
    int64_t rc = cbs.query((uint64_t)kind, (uint64_t)arg, uaddr, ucap);
    msys_jni_capture_trap(cbs.last_trap, gen);
    return rc;
}

int32_t msys_jni_thread_enter(uint64_t env_raw, uint64_t cls_raw) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    msys_jni_snapshot(&cbs, NULL, NULL);
    return cbs.thread_enter ? cbs.thread_enter() : 0;
}

void msys_jni_thread_leave(uint64_t env_raw, uint64_t cls_raw) {
    (void)env_raw; (void)cls_raw;
    msys_jni_clear_trap();
    MsysJniCbs cbs;
    msys_jni_snapshot(&cbs, NULL, NULL);
    if (cbs.thread_leave) cbs.thread_leave();
}

int32_t msys_jni_last_trap(uint64_t env_raw, uint64_t cls_raw) {
    (void)env_raw; (void)cls_raw;
    uint64_t gen = msys_jni_current_gen();
    if (!g_jni_trap_captured || g_jni_last_trap_gen != gen) {
        g_jni_last_trap = 0;
        g_jni_trap_captured = 0;
        g_jni_last_trap_gen = gen;
        return 0;
    }
    int32_t trap = g_jni_last_trap;
    g_jni_last_trap = 0;
    g_jni_trap_captured = 0;
    return trap;
}

/* Pure JVM helper: intentionally does not clear g_jni_last_trap so a caller
 * reading a direct buffer address before calling lastTrap() still observes
 * the trap from the preceding runtime call. */
int64_t msys_jni_direct_buffer_address(uint64_t env_raw, uint64_t cls_raw, uint64_t buf_raw) {
    (void)cls_raw;
    JNIEnv *env = (JNIEnv *)msys_jni_ptr(env_raw);
    jobject buf = (jobject)msys_jni_ptr(buf_raw);
    if (!env || !buf) return 0;
    MsysJniExcOps exc_ops;
    if (!msys_jni_prepare_exc(env, MSYS_JNI_VERSION_1_4, &exc_ops)) return 0;
    if (msys_jni_clear_exception(env, &exc_ops)) return 0;
    msys_jni_env_get_direct_addr_fn get_addr = NULL;
    if (!msys_jni_load_fn(env, MSYS_JNI_IDX_GET_DIRECT_BUFFER_ADDRESS, &get_addr, sizeof(get_addr))) {
        return 0;
    }
    void *addr = get_addr(env, buf);
    if (msys_jni_clear_exception(env, &exc_ops)) return 0;
    return (int64_t)(uintptr_t)addr;
}

int32_t msys_jni_mmap_clot(uint64_t env_raw, uint64_t cls_raw, int32_t slot, uint64_t path_utf8_raw) {
    (void)cls_raw;
    msys_jni_clear_trap();
    JNIEnv *env = (JNIEnv *)msys_jni_ptr(env_raw);
    jbyteArray path_utf8 = (jbyteArray)msys_jni_ptr(path_utf8_raw);
    if (!env || slot < 0 || !path_utf8) return -1;
    MsysJniCbs cbs;
    MsysJniExtCbs ext;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, &ext, &gen);
    if (!ext.mmap_clot) return -1;

    MsysJniExcOps exc_ops;
    if (!msys_jni_prepare_exc(env, MSYS_JNI_VERSION_1_2, &exc_ops)) return -1;

    uint8_t path_buf[MSYS_JNI_STACK_BUF_BYTES];
    uint8_t *path_heap = NULL;
    uint64_t path_ptr = 0u;
    uint64_t path_len = 0u;
    if (msys_jni_copy_bytes(
        env, &exc_ops, path_utf8, MSYS_JNI_MAX_PATH_BYTES, 0,
        path_buf, sizeof(path_buf), &path_heap, &path_ptr, &path_len
    ) != 0) {
        return -1;
    }

    int64_t rc = ext.mmap_clot((uint64_t)slot, path_ptr, path_len);
    msys_jni_capture_trap(cbs.last_trap, gen);
    free(path_heap);
    if (rc < (int64_t)INT32_MIN) return -1;
    if (rc > (int64_t)INT32_MAX) return INT32_MAX;
    return (int32_t)rc;
}

int32_t msys_jni_reload_mod(
    uint64_t env_raw, uint64_t cls_raw, int32_t slot, uint64_t dll_utf8_raw, uint64_t shadow_utf8_raw
) {
    (void)cls_raw;
    msys_jni_clear_trap();
    JNIEnv *env = (JNIEnv *)msys_jni_ptr(env_raw);
    jbyteArray dll_utf8 = (jbyteArray)msys_jni_ptr(dll_utf8_raw);
    jbyteArray shadow_utf8 = (jbyteArray)msys_jni_ptr(shadow_utf8_raw);
    if (!env || slot < 0 || !dll_utf8 || (shadow_utf8_raw != 0u && !shadow_utf8)) return -1;
    MsysJniCbs cbs;
    MsysJniExtCbs ext;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, &ext, &gen);
    if (!ext.reload_mod) return -1;

    MsysJniExcOps exc_ops;
    if (!msys_jni_prepare_exc(env, MSYS_JNI_VERSION_1_2, &exc_ops)) return -1;

    uint8_t dll_buf[MSYS_JNI_STACK_BUF_BYTES];
    uint8_t shadow_buf[MSYS_JNI_STACK_BUF_BYTES];
    uint8_t *dll_heap = NULL;
    uint8_t *shadow_heap = NULL;
    uint64_t dll_ptr = 0u;
    uint64_t dll_len = 0u;
    uint64_t shadow_ptr = 0u;
    uint64_t shadow_len = 0u;
    if (msys_jni_copy_bytes(
        env, &exc_ops, dll_utf8, MSYS_JNI_MAX_PATH_BYTES, 0,
        dll_buf, sizeof(dll_buf), &dll_heap, &dll_ptr, &dll_len
    ) != 0) {
        return -1;
    }
    if (msys_jni_copy_bytes(
        env, &exc_ops, shadow_utf8, MSYS_JNI_MAX_PATH_BYTES, 1,
        shadow_buf, sizeof(shadow_buf), &shadow_heap, &shadow_ptr, &shadow_len
    ) != 0) {
        free(dll_heap);
        return -1;
    }

    int32_t rc = ext.reload_mod((uint64_t)slot, dll_ptr, dll_len, shadow_ptr, shadow_len);
    msys_jni_capture_trap(cbs.last_trap, gen);
    free(shadow_heap);
    free(dll_heap);
    return rc;
}

int32_t msys_jni_set_config_flags(
    uint64_t env_raw, uint64_t cls_raw, int64_t flags, uint64_t key_utf8_raw, uint64_t val_utf8_raw
) {
    (void)cls_raw;
    msys_jni_clear_trap();
    JNIEnv *env = (JNIEnv *)msys_jni_ptr(env_raw);
    jbyteArray key_utf8 = (jbyteArray)msys_jni_ptr(key_utf8_raw);
    jbyteArray val_utf8 = (jbyteArray)msys_jni_ptr(val_utf8_raw);
    if (!env || !key_utf8 || (val_utf8_raw != 0u && !val_utf8)) return -1;
    MsysJniCbs cbs;
    MsysJniExtCbs ext;
    uint64_t gen = 0u;
    msys_jni_snapshot(&cbs, &ext, &gen);
    if (!ext.set_config) return -1;

    MsysJniExcOps exc_ops;
    if (!msys_jni_prepare_exc(env, MSYS_JNI_VERSION_1_2, &exc_ops)) return -1;

    uint8_t key_buf[MSYS_JNI_STACK_BUF_BYTES];
    uint8_t val_buf[MSYS_JNI_STACK_BUF_BYTES];
    uint8_t *key_heap = NULL;
    uint8_t *val_heap = NULL;
    uint64_t key_ptr = 0u;
    uint64_t key_len = 0u;
    uint64_t val_ptr = 0u;
    uint64_t val_len = 0u;
    if (msys_jni_copy_bytes(
        env, &exc_ops, key_utf8, MSYS_JNI_MAX_KEY_BYTES, 0,
        key_buf, sizeof(key_buf), &key_heap, &key_ptr, &key_len
    ) != 0) {
        return -1;
    }
    if (msys_jni_copy_bytes(
        env, &exc_ops, val_utf8, MSYS_JNI_MAX_VAL_BYTES, 1,
        val_buf, sizeof(val_buf), &val_heap, &val_ptr, &val_len
    ) != 0) {
        free(key_heap);
        return -1;
    }

    int32_t rc = ext.set_config((uint64_t)flags, key_ptr, key_len, val_ptr, val_len);
    msys_jni_capture_trap(cbs.last_trap, gen);
    free(val_heap);
    free(key_heap);
    return rc;
}

/* Kept strictly ABI-compatible with legacy MarrowNative.setConfig(byte[], byte[])
 * callers (4 arguments, implicit flags=0). New callers use
 * MarrowNative.setConfigFlags(long, byte[], byte[]), which calls
 * msys_jni_set_config_flags() directly with the explicit flags bitmask. */
int32_t msys_jni_set_config(
    uint64_t env_raw, uint64_t cls_raw, uint64_t key_utf8_raw, uint64_t val_utf8_raw
) {
    return msys_jni_set_config_flags(env_raw, cls_raw, 0, key_utf8_raw, val_utf8_raw);
}
