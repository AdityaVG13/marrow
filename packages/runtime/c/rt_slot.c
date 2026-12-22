/* Minimal cross-platform C11 handle table, mutex, and serialization scratch buffer
 * for marrow/runtime. Statically initialized so no DllMain teardown runs on exit. */

#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
static SRWLOCK g_mrt_lock = SRWLOCK_INIT;
#else
#include <pthread.h>
static pthread_mutex_t g_mrt_lock = PTHREAD_MUTEX_INITIALIZER;
#endif

#define MRT_SLOT_COUNT 8
#define MRT_SCRATCH_CAP 65536

static uint64_t g_mrt_slots[MRT_SLOT_COUNT];
static uint8_t g_mrt_scratch[MRT_SCRATCH_CAP];

void mrt_lock(void) {
#ifdef _WIN32
    AcquireSRWLockExclusive(&g_mrt_lock);
#else
    pthread_mutex_lock(&g_mrt_lock);
#endif
}

void mrt_unlock(void) {
#ifdef _WIN32
    ReleaseSRWLockExclusive(&g_mrt_lock);
#else
    pthread_mutex_unlock(&g_mrt_lock);
#endif
}

uint64_t mrt_slot_get(uint32_t idx) {
    if (idx >= MRT_SLOT_COUNT) return 0;
    return g_mrt_slots[idx];
}

void mrt_slot_set(uint32_t idx, uint64_t val) {
    if (idx >= MRT_SLOT_COUNT) return;
    g_mrt_slots[idx] = val;
}

uint64_t mrt_scratch_addr(void) {
    return (uint64_t)(uintptr_t)g_mrt_scratch;
}

uint64_t mrt_scratch_cap(void) {
    return (uint64_t)MRT_SCRATCH_CAP;
}

uint64_t mrt_alloc_zero(uint64_t bytes) {
    if (bytes == 0) return 0;
#if UINT64_MAX > SIZE_MAX
    if (bytes > (uint64_t)SIZE_MAX) return 0;
#endif
    void *p = calloc(1, (size_t)bytes);
    return (uint64_t)(uintptr_t)p;
}

void mrt_free(uint64_t addr) {
    if (addr != 0) free((void *)(uintptr_t)addr);
}

void mrt_mem_copy_raw(uint64_t dst_addr, uint64_t src_addr, uint64_t len) {
    if (dst_addr == 0 || src_addr == 0 || len == 0 || dst_addr == src_addr) return;
#if UINT64_MAX > SIZE_MAX
    if (len > (uint64_t)SIZE_MAX) return;
#endif
    memmove((void *)(uintptr_t)dst_addr, (const void *)(uintptr_t)src_addr, (size_t)len);
}