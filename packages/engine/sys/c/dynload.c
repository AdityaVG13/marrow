/* 256-slot hot-reload dynamic library table with shadow copies.
 * HARD RULE: Never call FreeLibrary on Windows (FlsAlloc TLS teardown crash). */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#ifdef _WIN32
#include <wchar.h>
#include <windows.h>
typedef HMODULE msys_lib_t;
#define MSYS_LIB_EXT "dll"
#else
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
typedef void *msys_lib_t;
#ifdef __APPLE__
#define MSYS_LIB_EXT "dylib"
#else
#define MSYS_LIB_EXT "so"
#endif
#endif

#define MSYS_DYN_MAX_SLOTS 256
#define MSYS_DYN_RETIRED_CAP 1024
#define MSYS_DYN_PATH_CAP 1024
#define BMOD_OP_SHUTDOWN 2ULL

typedef int64_t (*bmod_entry_fn)(uint64_t op, uint64_t a0, uint64_t a1);
typedef int32_t (*bmod_thread_enter_fn)(void);
typedef void (*bmod_thread_leave_fn)(void);
typedef int32_t (*bmod_last_trap_fn)(void);
typedef const char *(*bmod_last_trap_msg_fn)(void);

typedef struct MsysDynSlot {
    int loaded;
    uint32_t gen;
    uint32_t token;
    msys_lib_t handle;
    bmod_entry_fn entry;
    bmod_thread_enter_fn thread_enter;
    bmod_thread_leave_fn thread_leave;
    bmod_last_trap_fn last_trap;
    bmod_last_trap_msg_fn last_trap_msg;
} MsysDynSlot;

static MsysDynSlot g_slots[MSYS_DYN_MAX_SLOTS];
static msys_lib_t g_retired[MSYS_DYN_RETIRED_CAP];
static uint32_t g_retired_head = 0;
static uint32_t g_next_token = 1;
static _Thread_local uint32_t g_tls_entered[MSYS_DYN_MAX_SLOTS];

static int msys_slice_to_path(char *dst, size_t cap, const uint8_t *src, size_t len) {
    if (!dst || cap == 0 || !src || len == 0 || len >= cap) return 0;
    for (size_t i = 0; i < len; i++) {
        if (src[i] == 0) return 0;
        dst[i] = (char)src[i];
    }
    dst[len] = '\0';
    return 1;
}

static void msys_park_handle(msys_lib_t h) {
    if (!h) return;
    g_retired[g_retired_head % MSYS_DYN_RETIRED_CAP] = h;
    g_retired_head++;
}

static void msys_write_trap(uint8_t *out, size_t out_len, const char *msg) {
    if (!out || out_len == 0) return;
    if (!msg || msg[0] == '\0') msg = "trap";
    size_t n = strlen(msg);
    if (n >= out_len) n = out_len - 1;
    memcpy(out, msg, n);
    out[n] = 0;
}

#ifdef _WIN32
static int msys_utf8_to_wide(const char *src, wchar_t *dst, int dst_cap) {
    int n = MultiByteToWideChar(CP_UTF8, 0, src, -1, dst, dst_cap);
    return n > 0 ? 1 : 0;
}
#else
static int msys_copy_file_posix(const char *src, const char *dst) {
    int in_fd = open(src, O_RDONLY);
    if (in_fd < 0) return 0;
    int out_fd = open(dst, O_WRONLY | O_CREAT | O_TRUNC, 0755);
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
    return ok;
}

static int msys_is_stale_shadow_name(const char *name) {
    size_t len = strlen(name);
    const char *ext = "." MSYS_LIB_EXT;
    size_t ext_len = strlen(ext);
    if (len <= 8 + ext_len) return 0;
    if (strncmp(name, "bmod_s", 6) != 0) return 0;
    if (strstr(name + 6, "_g") == NULL) return 0;
    if (strcmp(name + len - ext_len, ext) != 0) return 0;
    return 1;
}
#endif

void msys_dyn_sweep_stale(const uint8_t *shadow_dir, size_t dir_len) {
    char dir[MSYS_DYN_PATH_CAP];
    if (!msys_slice_to_path(dir, sizeof(dir), shadow_dir, dir_len)) return;
#ifdef _WIN32
    char pattern[MSYS_DYN_PATH_CAP + 32];
    int pn = snprintf(pattern, sizeof(pattern), "%s\\bmod_s*_g*." MSYS_LIB_EXT, dir);
    if (pn <= 0 || (size_t)pn >= sizeof(pattern)) return;
    wchar_t pat_w[MSYS_DYN_PATH_CAP + 32];
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    if (!msys_utf8_to_wide(pattern, pat_w, (int)(sizeof(pat_w) / sizeof(pat_w[0])))) return;
    if (!msys_utf8_to_wide(dir, dir_w, (int)(sizeof(dir_w) / sizeof(dir_w[0])))) return;

    WIN32_FIND_DATAW fd;
    HANDLE hf = FindFirstFileW(pat_w, &fd);
    if (hf == INVALID_HANDLE_VALUE) return;
    do {
        if ((fd.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) continue;
        wchar_t full[MSYS_DYN_PATH_CAP + 280];
        int fn = swprintf(full, sizeof(full) / sizeof(full[0]), L"%ls\\%ls", dir_w, fd.cFileName);
        if (fn > 0 && (size_t)fn < sizeof(full) / sizeof(full[0])) {
            full[sizeof(full) / sizeof(full[0]) - 1] = L'\0';
            DeleteFileW(full);
        }
    } while (FindNextFileW(hf, &fd));
    FindClose(hf);
#else
    DIR *d = opendir(dir);
    if (!d) return;
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (!msys_is_stale_shadow_name(ent->d_name)) continue;
        char full[MSYS_DYN_PATH_CAP + 280];
        int fn = snprintf(full, sizeof(full), "%s/%s", dir, ent->d_name);
        if (fn > 0 && (size_t)fn < sizeof(full)) {
            unlink(full);
        }
    }
    closedir(d);
#endif
}

void msys_dyn_retire_slot(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return;
    MsysDynSlot *s = &g_slots[slot];
    if (!s->loaded) return;
    if (s->entry) {
        if (s->thread_enter && g_tls_entered[slot] != s->token) {
            s->thread_enter();
            g_tls_entered[slot] = s->token;
        }
        s->entry(BMOD_OP_SHUTDOWN, 0, 0);
    }
    if (s->thread_leave && g_tls_entered[slot] == s->token) {
        s->thread_leave();
    }
    g_tls_entered[slot] = 0;
    msys_park_handle(s->handle);
    s->loaded = 0;
    s->token = 0;
    s->handle = NULL;
    s->entry = NULL;
    s->thread_enter = NULL;
    s->thread_leave = NULL;
    s->last_trap = NULL;
    s->last_trap_msg = NULL;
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

    uint32_t next_gen = g_slots[slot].gen + 1u;
    if (next_gen == 0) next_gen = 1u;
    char dst[MSYS_DYN_PATH_CAP + 64];
    msys_lib_t handle = NULL;

#ifdef _WIN32
    int dn = snprintf(dst, sizeof(dst), "%s\\bmod_s%u_g%u." MSYS_LIB_EXT, dir, slot, next_gen);
    if (dn <= 0 || (size_t)dn >= sizeof(dst)) return -1;
    wchar_t src_w[MSYS_DYN_PATH_CAP];
    wchar_t dir_w[MSYS_DYN_PATH_CAP];
    wchar_t dst_w[MSYS_DYN_PATH_CAP + 64];
    if (!msys_utf8_to_wide(src, src_w, MSYS_DYN_PATH_CAP) ||
        !msys_utf8_to_wide(dir, dir_w, MSYS_DYN_PATH_CAP) ||
        !msys_utf8_to_wide(dst, dst_w, MSYS_DYN_PATH_CAP + 64)) {
        return -1;
    }
    CreateDirectoryW(dir_w, NULL);
    if (!CopyFileW(src_w, dst_w, FALSE)) return -2;
    handle = LoadLibraryW(dst_w);
    if (!handle) return -3;
#define DYN_SYM(field, sym_name) do { \
    void *_p = (void *)GetProcAddress(handle, sym_name); \
    memcpy(&ns.field, &_p, sizeof(ns.field)); \
} while (0)
#else
    int dn = snprintf(dst, sizeof(dst), "%s/bmod_s%u_g%u." MSYS_LIB_EXT, dir, slot, next_gen);
    if (dn <= 0 || (size_t)dn >= sizeof(dst)) return -1;
    mkdir(dir, 0755);
    if (!msys_copy_file_posix(src, dst)) return -2;
    handle = dlopen(dst, RTLD_NOW | RTLD_LOCAL);
    if (!handle) return -3;
#define DYN_SYM(field, sym_name) do { \
    void *_p = dlsym(handle, sym_name); \
    memcpy(&ns.field, &_p, sizeof(ns.field)); \
} while (0)
#endif

    MsysDynSlot ns;
    memset(&ns, 0, sizeof(ns));
    ns.handle = handle;
    ns.gen = next_gen;
    DYN_SYM(entry, "bmod_entry");
    DYN_SYM(thread_enter, "bmod_thread_enter");
    DYN_SYM(thread_leave, "bmod_thread_leave");
    DYN_SYM(last_trap, "bmod_cdylib_last_trap");
    DYN_SYM(last_trap_msg, "bmod_last_trap_msg");
#undef DYN_SYM

    if (!ns.entry) {
        g_slots[slot].gen = next_gen;
        msys_park_handle(handle);
        return -4;
    }

    msys_dyn_retire_slot(slot);
    uint32_t tok = g_next_token++;
    if (tok == 0) tok = g_next_token++;
    ns.token = tok;
    ns.loaded = 1;
    g_slots[slot] = ns;
    return 0;
}

int64_t msys_dyn_call(
    uint32_t slot, uint64_t op, uint64_t a0, uint64_t a1,
    uint8_t *trap_out, size_t trap_len
) {
    if (trap_out && trap_len > 0) trap_out[0] = 0;
    if (slot >= MSYS_DYN_MAX_SLOTS) return -1;
    MsysDynSlot *s = &g_slots[slot];
    if (!s->loaded || !s->entry) return -1;

    if (s->thread_enter && g_tls_entered[slot] != s->token) {
        s->thread_enter();
        g_tls_entered[slot] = s->token;
    }
    int64_t res = s->entry(op, a0, a1);
    if (s->last_trap && s->last_trap() != 0) {
        const char *msg = s->last_trap_msg ? s->last_trap_msg() : NULL;
        msys_write_trap(trap_out, trap_len, msg);
    }
    return res;
}

int32_t msys_dyn_is_loaded(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0;
    return g_slots[slot].loaded ? 1 : 0;
}

uint32_t msys_dyn_gen(uint32_t slot) {
    if (slot >= MSYS_DYN_MAX_SLOTS) return 0;
    return g_slots[slot].gen;
}
