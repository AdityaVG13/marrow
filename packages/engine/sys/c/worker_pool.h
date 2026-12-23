/* Bounded, cross-platform C11 OS worker pool (msys_wp_*).
 *
 * Uses Windows SRWLOCK, CONDITION_VARIABLE, and _beginthreadex on Win32, and
 * POSIX pthread_mutex_t, pthread_cond_t, and pthread_create on macOS and Linux.
 * All worker shutdowns are cooperative (no TerminateThread or pthread_cancel).
 */

#ifndef MARROW_SYS_WORKER_POOL_H
#define MARROW_SYS_WORKER_POOL_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Inclusive bounds enforced by msys_wp_create. */
#define MSYS_WP_MIN_THREADS 1u
#define MSYS_WP_MAX_THREADS 64u
#define MSYS_WP_MIN_QUEUE_CAP 1u
#define MSYS_WP_MAX_QUEUE_CAP 65536u

/* Status codes returned by msys_wp_submit and msys_wp_drain. */
#define MSYS_WP_OK 0
#define MSYS_WP_ERR_INVALID (-1)
#define MSYS_WP_ERR_FULL (-2)

/* Reserved task_fn sentinel resolved lazily to the current image's exported
 * mrt_vtp_mesh_worker(void *) callback (fails closed with -1 if absent). */
#define MSYS_WP_FN_VTP_MESH_WORKER ((uintptr_t)1u)

// Opaque, generation-tagged handle to a worker pool instance.
// NULL indicates an invalid handle. Handles are never dereferenced by callers
// and are validated against an internal registry lock so stale handles racing
// with msys_wp_destroy fail closed (-1 or 0) without touching freed memory.
// On 64-bit targets this matches pointer width (u64 across the Blood FFI ABI).
typedef struct MsysWp *MsysWpHandle;

/* Creates a worker pool with a bounded FIFO task ring.
 *
 * - When thread_count is 0, picks (cpu_count <= 2 ? 1 : cpu_count - 2), then
 *   clamps to [MSYS_WP_MIN_THREADS, MSYS_WP_MAX_THREADS] (1..64).
 * - Clamps queue_cap to [MSYS_WP_MIN_QUEUE_CAP, MSYS_WP_MAX_QUEUE_CAP]
 *   (1..65536).
 * - Returns NULL if allocation, synchronization init, or thread creation fails
 *   (any threads already started are stopped and joined before returning).
 */
MsysWpHandle msys_wp_create(uint32_t thread_count, uint32_t queue_cap);

/* Enqueues a task without blocking and without dropping silently.
 *
 * Returns:
 * -  0 (MSYS_WP_OK) if the task was queued.
 * - -1 (MSYS_WP_ERR_INVALID) if h is NULL, fn is NULL, or the pool is stopping.
 * - -2 (MSYS_WP_ERR_FULL) if the bounded queue is currently full.
 */
int32_t msys_wp_submit(MsysWpHandle h, void (*fn)(void *), void *arg);

/* Blocks until all queued and in-flight tasks complete.
 *
 * Returns:
 * -  0 (MSYS_WP_OK) once the pool has no queued or in-flight tasks.
 * - -1 (MSYS_WP_ERR_INVALID) if h is NULL, if called from a worker thread
 *      belonging to h (preventing self-deadlock), or if shutdown discarded
 *      unstarted tasks (drain_first == 0).
 */
int32_t msys_wp_drain(MsysWpHandle h);

/* Returns the count of currently queued plus in-flight tasks, or 0 if h is NULL. */
uint32_t msys_wp_pending(MsysWpHandle h);

/* Returns the number of worker threads owned by h, or 0 if h is NULL. */
uint32_t msys_wp_worker_count(MsysWpHandle h);

/* Stops the pool, joins every worker thread cleanly, and frees its memory.
 *
 * - Immediately rejects subsequent msys_wp_submit calls with -1.
 * - When drain_first != 0, workers finish all already-queued tasks before exit.
 * - When drain_first == 0, queued tasks not yet started are discarded while
 *   currently running tasks finish normally.
 * - Safe no-op if h is NULL. Must not be called from a worker thread of h
 *   (returns without joining or freeing if called from one to avoid deadlock).
 * - Consumes h; callers must not invoke pool functions on h after destroy.
 */
void msys_wp_destroy(MsysWpHandle h, int32_t drain_first);

/* Registers an optional process-wide callback invoked once on each worker thread
 * just before it exits (outside all pool locks). Pass NULL to clear. */
void msys_wp_set_thread_exit_fn(void (*fn)(void));

/* Explicitly registers the callback invoked for MSYS_WP_FN_VTP_MESH_WORKER
 * (used by statically linked test binaries that do not export symbols for
 * GetProcAddress/dlsym). Pass NULL to clear and re-enable lazy self-lookup. */
void msys_wp_set_vtp_worker_fn(void (*fn)(void *));

#ifdef __cplusplus
}
#endif

#endif /* MARROW_SYS_WORKER_POOL_H */
