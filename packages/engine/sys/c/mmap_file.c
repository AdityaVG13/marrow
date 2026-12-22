/* 16-slot read-only mmap table plus null-checked raw memory copy helpers. */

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
#else
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

#define MSYS_MMAP_MAX_SLOTS 16u
#define MSYS_MMAP_PATH_CAP 1024u
#define MSYS_MMAP_MAX_BYTES ((uint64_t)128u * 1024u * 1024u)

typedef struct MsysMmapSlot {
    void *addr;
    uint64_t len;
#ifdef _WIN32
    HANDLE file_handle;
    HANDLE map_handle;
#endif
} MsysMmapSlot;

static MsysMmapSlot g_maps[MSYS_MMAP_MAX_SLOTS];

void msys_mmap_close(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return;
    MsysMmapSlot *m = &g_maps[slot];
#ifdef _WIN32
    if (m->addr) UnmapViewOfFile(m->addr);
    if (m->map_handle && m->map_handle != INVALID_HANDLE_VALUE) CloseHandle(m->map_handle);
    if (m->file_handle && m->file_handle != INVALID_HANDLE_VALUE) CloseHandle(m->file_handle);
    m->file_handle = NULL;
    m->map_handle = NULL;
#else
    if (m->addr && m->addr != MAP_FAILED && m->len > 0) munmap(m->addr, (size_t)m->len);
#endif
    m->addr = NULL;
    m->len = 0;
}

int64_t msys_mmap_open(uint32_t slot, const uint8_t *path, size_t path_len) {
    if (slot >= MSYS_MMAP_MAX_SLOTS || !path || path_len == 0 || path_len >= MSYS_MMAP_PATH_CAP) {
        return -1;
    }
    char cpath[MSYS_MMAP_PATH_CAP];
    for (size_t i = 0; i < path_len; i++) {
        if (path[i] == 0) return -1;
        cpath[i] = (char)path[i];
    }
    cpath[path_len] = '\0';

#ifdef _WIN32
    wchar_t wpath[MSYS_MMAP_PATH_CAP];
    if (MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, cpath, -1, wpath, (int)MSYS_MMAP_PATH_CAP) <= 0) {
        return -1;
    }
    msys_mmap_close(slot);
    MsysMmapSlot *m = &g_maps[slot];
    HANDLE fh = CreateFileW(
        wpath, GENERIC_READ,
        FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
        NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL
    );
    if (fh == INVALID_HANDLE_VALUE) return -2;
    if (GetFileType(fh) != FILE_TYPE_DISK) {
        CloseHandle(fh);
        return -3;
    }
    LARGE_INTEGER sz;
    if (!GetFileSizeEx(fh, &sz) || sz.QuadPart < 0) {
        CloseHandle(fh);
        return -3;
    }
    uint64_t file_len = (uint64_t)sz.QuadPart;
    if (file_len == 0u) {
        CloseHandle(fh);
        return 0;
    }
    if (file_len > MSYS_MMAP_MAX_BYTES) {
        CloseHandle(fh);
        return -6;
    }
    DWORD hi = (DWORD)(file_len >> 32);
    DWORD lo = (DWORD)(file_len & 0xFFFFFFFFu);
    HANDLE mh = CreateFileMappingW(fh, NULL, PAGE_READONLY, hi, lo, NULL);
    if (!mh) {
        CloseHandle(fh);
        return -4;
    }
    void *view = MapViewOfFile(mh, FILE_MAP_READ, 0, 0, (SIZE_T)file_len);
    if (!view) {
        CloseHandle(mh);
        CloseHandle(fh);
        return -5;
    }
    m->file_handle = fh;
    m->map_handle = mh;
    m->addr = view;
    m->len = file_len;
    return (int64_t)m->len;
#else
    msys_mmap_close(slot);
    MsysMmapSlot *m = &g_maps[slot];
    int fd = open(cpath, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -2;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size < 0) {
        close(fd);
        return -3;
    }
    uint64_t file_len = (uint64_t)st.st_size;
    if (file_len == 0u) {
        close(fd);
        return 0;
    }
    if (file_len > MSYS_MMAP_MAX_BYTES) {
        close(fd);
        return -6;
    }
    void *view = mmap(NULL, (size_t)file_len, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (view == MAP_FAILED) return -5;
    m->addr = view;
    m->len = file_len;
    return (int64_t)m->len;
#endif
}

uint64_t msys_mmap_addr(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS || !g_maps[slot].addr) return 0;
    return (uint64_t)(uintptr_t)g_maps[slot].addr;
}

uint64_t msys_mmap_len(uint32_t slot) {
    if (slot >= MSYS_MMAP_MAX_SLOTS) return 0;
    return g_maps[slot].len;
}

void msys_mem_copy(uint64_t src_addr, uint8_t *dst, size_t dst_len) {
    if (src_addr == 0 || (uint64_t)(uintptr_t)src_addr != src_addr || !dst || dst_len == 0) return;
    memmove(dst, (const void *)(uintptr_t)src_addr, dst_len);
}

void msys_mem_write(uint64_t dst_addr, const uint8_t *src, size_t src_len) {
    if (dst_addr == 0 || (uint64_t)(uintptr_t)dst_addr != dst_addr || !src || src_len == 0) return;
    memmove((void *)(uintptr_t)dst_addr, src, src_len);
}
