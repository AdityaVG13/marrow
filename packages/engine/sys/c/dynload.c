/* 256-slot hot-reload dynamic library table with shadow copies.
 * HARD RULE (BLD-001): Never unload Windows Blood cdylibs (FlsAlloc TLS teardown crash).
 * POSIX platforms unload retired handles via dlclose once all active calls drain. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <wchar.h>
#include <windows.h>
typedef HMODULE msys_lib_t;
#define MSYS_LIB_EXT "dll"
#define MSYS_DYN_RETIRED_CAP 1024u
#else
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <sys/stat.h>
#include <unistd.h>
typedef void *msys_lib_t;
#ifdef __APPLE__
#define MSYS_LIB_EXT "dylib"
#else
#define MSYS_LIB_EXT "so"
#endif
#endif

#define MSYS_DYN_MAX_SLOTS 256u
#define MSYS_DYN_PATH_CAP 1024u
#define MSYS_DYN_SHADOW_CAP (MSYS_DYN_PATH_CAP + 64u)
#define BMOD_OP_SHUTDOWN 2ULL

_Static_assert(MSYS_DYN_MAX_SLOTS > 0u, "MSYS_DYN_MAX_SLOTS must be non-zero");

typedef int64_t (*bmod_entry_fn)(uint64_t op, uint64_t a0, uint64_t a1);
typedef int32_t (*bmod_thread_enter_fn)(void);
typedef void (*bmod_thread_leave_fn)(void);
typedef int32_t (*bmod_last_trap_fn)(void);
typedef const char *(*bmod_last_trap_msg_fn)(void);

#ifdef _WIN32
_Static_assert(
    MSYS_DYN_RETIRED_CAP > 0u && (MSYS_DYN_RETIRED_CAP & (MSYS_DYN_RETIRED_CAP - 1u)) == 0u,
    "MSYS_DYN_RETIRED_CAP must be a non-zero power of two"
);
_Static_assert(sizeof(FARPROC) == sizeof(bmod_entry_fn), "function pointer size mismatch");
#else
_Static_assert(sizeof(void *) == sizeof(bmod_entry_fn), "function pointer size mismatch");
#endif

typedef struct MsysDynModule {
    uint32_t refcount;
    uint32_t gen;
    uint32_t shadow_gen;
    uint32_t token;
    int retired;
    msys_lib_t handle;
    bmod_entry_fn entry;
    bmod_thread_enter_fn thread_enter;
    bmod_thread_leave_fn thread_leave;
    bmod_last_trap_fn last_trap;
    bmod_last_trap_msg_fn last_trap_msg;
#ifndef _WIN32
    char shadow_path[MSYS_DYN_SHADOW_CAP];
#endif
} MsysDynModule;

typedef struct MsysDynSlot {
    MsysDynModule *mod;
    uint32_t gen;
    uint32_t shadow_gen;
    uint32_t loading;
} MsysDynSlot;

typedef struct MsysDynFrame {
    const MsysDynModule *mod;
    struct MsysDynFrame *prev;
} MsysDynFrame;

#ifdef _WIN32
static SRWLOCK g_dyn_lock = SRWLOCK_INIT;
static CONDITION_VARIABLE g_dyn_cv = CONDITION_VARIABLE_INIT;
static msys_lib_t g_retired[MSYS_DYN_RETIRED_CAP];
static uint32_t g_retired_head = 0u;
#else
static pthread_mutex_t g_dyn_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_dyn_cv = PTHREAD_COND_INITIALIZER;
#endif

static MsysDynSlot g_slots[MSYS_DYN_MAX_SLOTS];
static uint32_t g_next_token = 0u;
static _Thread_local uint32_t g_tls_entered[MSYS_DYN_MAX_SLOTS];
static _Thread_local MsysDynFrame *g_tls_frames = NULL;

static void msys_dyn_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_dyn_lock);
#else
    (void)pthread_mutex_lock(&g_dyn_lock);
#endif
}

static void msys_dyn_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_dyn_lock);
#else
    (void)pthread_mutex_unlock(&g_dyn_lock);
#endif
}

static void msys_dyn_cv_wait(void) {
#ifdef _WIN32
    (void)SleepConditionVariableSRW(&g_dyn_cv, &g_dyn_lock, INFINITE, 0u);
#else
    (void)pthread_cond_wait(&g_dyn_cv, &g_dyn_lock);
#endif
}

static void msys_dyn_cv_wake_all(void) {
#ifdef _WIN32
    WakeAllConditionVariable(&g_dyn_cv);
#else
    (void)pthread_cond_broadcast(&g_dyn_cv);
#endif
}

static uint32_t msys_tls_count_refs(const MsysDynModule *mod) {
    uint32_t count = 0u;
    for (const MsysDynFrame *f = g_tls_frames; f != NULL; f = f->prev) {
        if (f->mod == mod) count++;
    }
    return count;
}

static uint32_t msys_next_nonzero_u32(uint32_t *counter) {
    uint32_t next = *counter + 1u;
    if (next == 0u) next = 1u;
    *counter = next;
    return next;
}

static int msys_slice_to_path(char *dst, size_t cap, const uint8_t *src, size_t len) {
    if (!dst || cap == 0u || !src || len == 0u || len >= cap) return 0;
    for (size_t i = 0u; i < len; i++) {
        if (src[i] == 0u) return 0;
        dst[i] = (char)src[i];
    }
    dst[len] = '\0';
    return 1;
}

#ifdef _WIN32
static void msys_park_handle_locked(msys_lib_t h) {
    if (!h) return;
    /* Keep the ring cursor strictly inside [0, MSYS_DYN_RETIRED_CAP) without
     * relying on uint32_t wrap divisibility. BLD-001 forbids unloading Windows
     * Blood cdylibs, so retired handles stay parked in the OS loader table. */
    uint32_t idx = g_retired_head;
    if (idx >= MSYS_DYN_RETIRED_CAP) idx = 0u;
    g_retired[idx] = h;
    g_retired_head = (idx + 1u) % MSYS_DYN_RETIRED_CAP;
}
#endif

static void msys_release_handle(msys_lib_t h) {
    if (!h) return;
#ifdef _WIN32
    msys_dyn_lock();
    msys_park_handle_locked(h);
    msys_dyn_unlock();
#else
    (void)dlclose(h);
#endif
}

static size_t msys_trim_trailing_sep(char *path) {
    size_t len = strlen(path);
#ifdef _WIN32
    while (len > 1u && (path[len - 1u] == '\\' || path[len - 1u] == '/')) {
        if (len == 3u && path[1] == ':') break;
        path[--len] = '\0';
    }
#else
    while (len > 1u && path[len - 1u] == '/') {
        path[--len] = '\0';
    }
#endif
    return len;
}

static void msys_write_trap(uint8_t *out, size_t out_len, const char *msg) {
    if (!out || out_len == 0u) return;
    if (!msg || msg[0] == '\0') msg = "trap";
    size_t n = strlen(msg);
    if (n >= out_len) n = out_len - 1u;
    memcpy(out, msg, n);
    out[n] = 0u;
}

static int msys_dyn_is_shadow_pinned(uint32_t slot, uint32_t sgen) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0;
    msys_dyn_lock();
    const MsysDynSlot *s = &g_slots[slot];
    int pinned = (s->loading > 0u) || (s->mod != NULL && s->mod->shadow_gen == sgen);
    msys_dyn_unlock();
    return pinned;
}

#ifdef _WIN32
static int msys_utf8_to_wide(const char *src, wchar_t *dst, int dst_cap) {
    if (!src || !dst || dst_cap <= 0) return 0;
    int n = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, src, -1, dst, dst_cap);
    return n > 0 ? 1 : 0;
}

static int msys_parse_shadow_name_w(const wchar_t *name, uint32_t *out_slot, uint32_t *out_gen) {
    if (!name || !out_slot || !out_gen) return 0;
    const wchar_t *p = name;
    if (wcsncmp(p, L"bmod_s", 6u) != 0) return 0;
    p += 6u;
    if (*p < L'0' || *p > L'9') return 0;
    uint32_t sv = 0u;
    while (*p >= L'0' && *p <= L'9') {
        uint32_t d = (uint32_t)(*p - L'0');
        if (sv > (UINT32_MAX - d) / 10u) return 0;
        sv = sv * 10u + d;
        p++;
    }
    if (p[0] != L'_' || p[1] != L'g') return 0;
    p += 2u;
    if (*p < L'0' || *p > L'9') return 0;
    uint32_t gv = 0u;
    while (*p >= L'0' && *p <= L'9') {
        uint32_t d = (uint32_t)(*p - L'0');
        if (gv > (UINT32_MAX - d) / 10u) return 0;
        gv = gv * 10u + d;
        p++;
    }
    if (_wcsicmp(p, L"." MSYS_LIB_EXT) != 0) return 0;
    *out_slot = sv;
    *out_gen = gv;
    return 1;
}
#else
static int msys_copy_file_posix(const char *src, const char *dst) {
    int in_fd = open(src, O_RDONLY | O_CLOEXEC);
    if (in_fd < 0) return 0;
    int out_fd = open(dst, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, (mode_t)0755);
    if (out_fd < 0) {
        close(in_fd);
        return 0;
    }
    uint8_t buf[16384];
    int ok = 1;
    for (;;) {
        ssize_t r = read(in_fd, buf, sizeof(buf));
        if (r == 0) break;
        if (r < 0) {
            if (errno == EINTR) continue;
            ok = 0;
            break;
        }
        ssize_t off = 0;
        while (off < r) {
            ssize_t w = write(out_fd, buf + off, (size_t)(r - off));
            if (w <= 0) {
                if (w < 0 && errno == EINTR) continue;
                ok = 0;
                break;
            }
            off += w;
        }
        if (!ok) break;
    }
    close(in_fd);
    if (close(out_fd) != 0) ok = 0;
    if (!ok) (void)unlink(dst);
    return ok;
}

static int msys_parse_shadow_name(const char *name, uint32_t *out_slot, uint32_t *out_gen) {
    if (!name || !out_slot || !out_gen) return 0;
    const char *p = name;
    if (strncmp(p, "bmod_s", 6u) != 0) return 0;
    p += 6u;
    if (*p < '0' || *p > '9') return 0;
    uint32_t sv = 0u;
    while (*p >= '0' && *p <= '9') {
        uint32_t d = (uint32_t)(*p - '0');
        if (sv > (UINT32_MAX - d) / 10u) return 0;
        sv = sv * 10u + d;
        p++;
    }
    if (p[0] != '_' || p[1] != 'g') return 0;
    p += 2u;
    if (*p < '0' || *p > '9') return 0;
    uint32_t gv = 0u;
    while (*p >= '0' && *p <= '9') {
        uint32_t d = (uint32_t)(*p - '0');
        if (gv > (UINT32_MAX - d) / 10u) return 0;
        gv = gv * 10u + d;
        p++;
    }
    if (strcmp(p, "." MSYS_LIB_EXT) != 0) return 0;
    *out_slot = sv;
    *out_gen = gv;
    return 1;
}
#endif

static void msys_dyn_finalize_module(uint32_t slot, MsysDynModule *mod) {
    if (!mod) return;
    if (mod->entry) {
        if (mod->thread_enter && g_tls_entered[slot] != mod->token) {
            (void)mod->thread_enter();
            g_tls_entered[slot] = mod->token;
        }
        (void)mod->entry(BMOD_OP_SHUTDOWN, 0u, 0u);
    }
    if (mod->thread_leave && g_tls_entered[slot] == mod->token) {
        mod->thread_leave();
    }
    if (g_tls_entered[slot] == mod->token) {
        g_tls_entered[slot] = 0u;
    }
    msys_release_handle(mod->handle);
#ifndef _WIN32
    if (mod->shadow_path[0] != '\0') {
        (void)unlink(mod->shadow_path);
    }
#endif
    free(mod);
}

/* Caller must hold g_dyn_lock, own the slot's 1 reference to old, and have
 * already detached old from g_slots[slot].mod with old->retired = 1.
 * Always releases g_dyn_lock before returning. */
static void msys_dyn_drain_and_finalize_locked(uint32_t slot, MsysDynModule *old) {
    uint32_t local_refs = msys_tls_count_refs(old);
    if (local_refs == 0u) {
        while (old->refcount > 1u) {
            msys_dyn_cv_wait();
        }
    }
    old->refcount--;
    int do_finalize = (old->refcount == 0u);
    msys_dyn_unlock();
    if (do_finalize) {
        msys_dyn_finalize_module(slot, old);
    }
}

void msys_dyn_sweep_stale(const uint8_t *shadow_dir, size_t dir_len) {
    char dir[MSYS_DYN_PATH_CAP];
    if (!msys_slice_to_path(dir, sizeof(dir), shadow_dir, dir_len)) return;
    size_t dlen = msys_trim_trailing_sep(dir);
    if (dlen == 0u) return;
#ifdef _WIN32
    const char *sep = (dir[dlen - 1u] == '\\' || dir[dlen - 1u] == '/') ? "" : "\\";
    char pattern[MSYS_DYN_PATH_CAP + 32u];
    int pn = snprintf(pattern, sizeof(pattern), "%s%sbmod_s*_g*." MSYS_LIB_EXT, dir, sep);
    if (pn <= 0 || (size_t)pn >= sizeof(pattern)) return;
    wchar_t pat_w[MSYS_DYN_PATH_CAP + 32u];
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    if (!msys_utf8_to_wide(pattern, pat_w, (int)(sizeof(pat_w) / sizeof(pat_w[0])))) return;
    if (!msys_utf8_to_wide(dir, dir_w, (int)(sizeof(dir_w) / sizeof(dir_w[0])))) return;
    const wchar_t *sep_w = (sep[0] == '\0') ? L"" : L"\\";

    WIN32_FIND_DATAW fd;
    HANDLE hf = FindFirstFileW(pat_w, &fd);
    if (hf == INVALID_HANDLE_VALUE) return;
    do {
        uint32_t pslot = 0u;
        uint32_t pgen = 0u;
        if ((fd.dwFileAttributes & (FILE_ATTRIBUTE_DIRECTORY | FILE_ATTRIBUTE_REPARSE_POINT)) != 0u) continue;
        if (!msys_parse_shadow_name_w(fd.cFileName, &pslot, &pgen)) continue;
        if (msys_dyn_is_shadow_pinned(pslot, pgen)) continue;
        wchar_t full[MSYS_DYN_PATH_CAP + 280u];
        int fn = swprintf(full, sizeof(full) / sizeof(full[0]), L"%ls%ls%ls", dir_w, sep_w, fd.cFileName);
        if (fn > 0 && (size_t)fn < sizeof(full) / sizeof(full[0])) {
            full[sizeof(full) / sizeof(full[0]) - 1u] = L'\0';
            (void)DeleteFileW(full);
        }
    } while (FindNextFileW(hf, &fd));
    (void)FindClose(hf);
#else
    const char *sep = (dir[dlen - 1u] == '/') ? "" : "/";
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        uint32_t pslot = 0u;
        uint32_t pgen = 0u;
        if (!msys_parse_shadow_name(ent->d_name, &pslot, &pgen)) continue;
        if (msys_dyn_is_shadow_pinned(pslot, pgen)) continue;
        char full[MSYS_DYN_PATH_CAP + 280u];
        int fn = snprintf(full, sizeof(full), "%s%s%s", dir, sep, ent->d_name);
        if (fn > 0 && (size_t)fn < sizeof(full)) {
            struct stat st;
            if (lstat(full, &st) == 0 && S_ISREG(st.st_mode)) {
                (void)unlink(full);
            }
        }
    }
    (void)closedir(d);
#endif
}

void msys_dyn_retire_slot(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return;
    msys_dyn_lock();
    MsysDynModule *old = g_slots[slot].mod;
    if (!old) {
        msys_dyn_unlock();
        return;
    }
    g_slots[slot].mod = NULL;
    old->retired = 1;
    msys_dyn_drain_and_finalize_locked(slot, old);
}

int32_t msys_dyn_load_slot(
    uint32_t slot,
    const uint8_t *dll_path, size_t dll_len,
    const uint8_t *shadow_dir, size_t dir_len
) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return -1;
    char src[MSYS_DYN_PATH_CAP];
    char dir[MSYS_DYN_PATH_CAP];
    if (!msys_slice_to_path(src, sizeof(src), dll_path, dll_len)) return -1;
    if (!msys_slice_to_path(dir, sizeof(dir), shadow_dir, dir_len)) return -1;
    size_t dlen = msys_trim_trailing_sep(dir);
    if (dlen == 0u) return -1;

    msys_dyn_lock();
    g_slots[slot].loading++;
    uint32_t next_shadow = msys_next_nonzero_u32(&g_slots[slot].shadow_gen);
    msys_dyn_unlock();

    char dst[MSYS_DYN_SHADOW_CAP];
    msys_lib_t handle = NULL;

#ifdef _WIN32
    const char *sep = (dir[dlen - 1u] == '\\' || dir[dlen - 1u] == '/') ? "" : "\\";
    int dn = snprintf(dst, sizeof(dst), "%s%sbmod_s%u_g%u." MSYS_LIB_EXT, dir, sep, slot, next_shadow);
    if (dn <= 0 || (size_t)dn >= sizeof(dst)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -1;
    }
    wchar_t src_w[MSYS_DYN_PATH_CAP];
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    wchar_t dst_w[MSYS_DYN_SHADOW_CAP];
    if (!msys_utf8_to_wide(src, src_w, (int)MSYS_DYN_PATH_CAP) ||
        !msys_utf8_to_wide(dir, dir_w, (int)MSYS_DYN_PATH_CAP) ||
        !msys_utf8_to_wide(dst, dst_w, (int)MSYS_DYN_SHADOW_CAP)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -1;
    }
    (void)CreateDirectoryW(dir_w, NULL);
    if (!CopyFileW(src_w, dst_w, FALSE)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    handle = LoadLibraryW(dst_w);
    if (!handle) {
        (void)DeleteFileW(dst_w);
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -3;
    }
#define DYN_SYM(field, sym_name) do { \
    FARPROC sym_ptr = GetProcAddress(handle, sym_name); \
    memcpy(&ns.field, &sym_ptr, sizeof(ns.field)); \
} while (0)
#else
    const char *sep = (dir[dlen - 1u] == '/') ? "" : "/";
    int dn = snprintf(dst, sizeof(dst), "%s%sbmod_s%u_g%u." MSYS_LIB_EXT, dir, sep, slot, next_shadow);
    if (dn <= 0 || (size_t)dn >= sizeof(dst)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -1;
    }
    (void)mkdir(dir, (mode_t)0755);
    if (!msys_copy_file_posix(src, dst)) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -2;
    }
    handle = dlopen(dst, RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        (void)unlink(dst);
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        return -3;
    }
#define DYN_SYM(field, sym_name) do { \
    void *sym_ptr = dlsym(handle, sym_name); \
    memcpy(&ns.field, &sym_ptr, sizeof(ns.field)); \
} while (0)
#endif

    MsysDynModule ns;
    memset(&ns, 0, sizeof(ns));
    ns.handle = handle;
    ns.shadow_gen = next_shadow;
    DYN_SYM(entry, "bmod_entry");
    DYN_SYM(thread_enter, "bmod_thread_enter");
    DYN_SYM(thread_leave, "bmod_thread_leave");
    DYN_SYM(last_trap, "bmod_cdylib_last_trap");
    DYN_SYM(last_trap_msg, "bmod_last_trap_msg");
#undef DYN_SYM

    if (!ns.entry) {
        msys_dyn_lock();
        (void)msys_next_nonzero_u32(&g_slots[slot].gen);
        g_slots[slot].loading--;
        msys_dyn_unlock();
        msys_release_handle(handle);
#ifndef _WIN32
        (void)unlink(dst);
#endif
        return -4;
    }

    MsysDynModule *mod = (MsysDynModule *)calloc(1u, sizeof(*mod));
    if (!mod) {
        msys_dyn_lock();
        g_slots[slot].loading--;
        msys_dyn_unlock();
        msys_release_handle(handle);
#ifndef _WIN32
        (void)unlink(dst);
#endif
        return -5;
    }
    *mod = ns;
    mod->refcount = 1u;
#ifndef _WIN32
    memcpy(mod->shadow_path, dst, (size_t)dn + 1u);
#endif

    for (;;) {
        msys_dyn_lock();
        MsysDynModule *old = g_slots[slot].mod;
        if (!old) {
            mod->token = msys_next_nonzero_u32(&g_next_token);
            mod->gen = msys_next_nonzero_u32(&g_slots[slot].gen);
            g_slots[slot].mod = mod;
            g_slots[slot].loading--;
            msys_dyn_unlock();
            return 0;
        }
        g_slots[slot].mod = NULL;
        old->retired = 1;
        msys_dyn_drain_and_finalize_locked(slot, old);
    }
}

int64_t msys_dyn_call(
    uint32_t slot, uint64_t op, uint64_t a0, uint64_t a1,
    uint8_t *trap_out, size_t trap_len
) {
    if (trap_out && trap_len > 0u) trap_out[0] = 0u;
    if (slot >= MSYS_DYN_MAX_SLOTS) return -1;

    msys_dyn_lock();
    MsysDynModule *mod = g_slots[slot].mod;
    if (!mod || !mod->entry || mod->retired) {
        msys_dyn_unlock();
        return -1;
    }
    mod->refcount++;
    msys_dyn_unlock();

    MsysDynFrame frame;
    frame.mod = mod;
    frame.prev = g_tls_frames;
    g_tls_frames = &frame;

    if (mod->thread_enter && g_tls_entered[slot] != mod->token) {
        (void)mod->thread_enter();
        g_tls_entered[slot] = mod->token;
    }
    int64_t res = mod->entry(op, a0, a1);
    if (mod->last_trap && mod->last_trap() != 0) {
        const char *msg = mod->last_trap_msg ? mod->last_trap_msg() : NULL;
        msys_write_trap(trap_out, trap_len, msg);
    }

    g_tls_frames = frame.prev;

    msys_dyn_lock();
    if (mod->retired && mod->refcount > 1u && msys_tls_count_refs(mod) == 0u &&
        mod->thread_leave && g_tls_entered[slot] == mod->token) {
        msys_dyn_unlock();
        mod->thread_leave();
        g_tls_entered[slot] = 0u;
        msys_dyn_lock();
    }
    mod->refcount--;
    uint32_t rem = mod->refcount;
    if (rem > 0u && mod->retired) {
        msys_dyn_cv_wake_all();
    }
    int do_finalize = (rem == 0u);
    msys_dyn_unlock();

    if (do_finalize) {
        msys_dyn_finalize_module(slot, mod);
    }
    return res;
}

int32_t msys_dyn_is_loaded(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0;
    msys_dyn_lock();
    int32_t loaded = (g_slots[slot].mod != NULL && !g_slots[slot].mod->retired) ? 1 : 0;
    msys_dyn_unlock();
    return loaded;
}

uint32_t msys_dyn_gen(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0u;
    msys_dyn_lock();
    uint32_t gen = g_slots[slot].gen;
    msys_dyn_unlock();
    return gen;
}
