package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Standalone manager for auxiliary {@code u16} {@code mc_Entity} vertex attribute
 * sidecar VBOs bound to Minecraft {@code 1.21.1} vanilla {@code VertexBuffer} VAOs
 * at generic attribute location {@code 5}.
 *
 * <p>Each tracked VAO receives one packed 16-bit unsigned integer per vertex
 * ({@code GL_UNSIGNED_SHORT}, stride {@code 2}, offset {@code 0}, non-normalized)
 * so vertex shaders declaring {@code layout(location = 5) in vec4 mc_Entity}
 * receive {@code vec4(float(id), 0.0, 0.0, 1.0)} with unmapped default {@code 0.0}.
 *
 * <p>Pure Java 8 using standard reflection only, zero compile-time OpenGL or
 * Minecraft imports, and cleanly isolated from the G-buffer bridge. LUT lookup
 * and worker-thread accumulation methods are safe across chunk-builder threads; all
 * OpenGL-touching lifecycle methods ({@link #upload}, {@link #rebind},
 * {@link #release}, {@link #detach}, {@link #endUpload}, {@link #drainStaleOwners},
 * {@link #releaseAll}, and {@link #close}) must run on the active OpenGL thread.
 */
public final class VanillaChunkEntityAttrib21 implements AutoCloseable {

    /** Generic vertex attribute location for {@code mc_Entity}. */
    public static final int ATTR_LOC_MC_ENTITY = 5;

    /** Default {@code mc_Entity} ID for unmapped blocks ({@code 0 -> 0.0f}). */
    public static final int DEFAULT_MC_ENTITY = 0;

    /** Byte size of one unsigned 16-bit per-vertex {@code mc_Entity} element. */
    public static final int ELEMENT_BYTES = 2;

    /** {@code GL_UNSIGNED_SHORT}. */
    public static final int GL_UNSIGNED_SHORT = 0x1403;

    /** {@code GL_VERTEX_ARRAY_BINDING}. */
    public static final int GL_VERTEX_ARRAY_BINDING = 0x85B5;

    /** {@code GL_ARRAY_BUFFER}. */
    public static final int GL_ARRAY_BUFFER = 0x8892;

    /** {@code GL_ARRAY_BUFFER_BINDING}. */
    public static final int GL_ARRAY_BUFFER_BINDING = 0x8894;

    /** {@code GL_STATIC_DRAW}. */
    public static final int GL_STATIC_DRAW = 0x88E4;

    /** Canonical Mojang internal name of {@code VertexBuffer}. */
    public static final String MOJANG_VERTEX_BUFFER = "com/mojang/blaze3d/vertex/VertexBuffer";

    /** Canonical Mojang field name of {@code VertexBuffer.arrayObjectId}. */
    public static final String MOJANG_ARRAY_OBJECT_ID_FIELD = "arrayObjectId";

    /** Canonical Mojang internal name of {@code BufferBuilder}. */
    public static final String MOJANG_BUFFER_BUILDER = "com/mojang/blaze3d/vertex/BufferBuilder";

    /** Canonical Mojang field name of {@code BufferBuilder.vertices}. */
    public static final String MOJANG_VERTICES_FIELD = "vertices";

    private static final int MAX_VERTICES = Integer.MAX_VALUE / ELEMENT_BYTES;
    private static final int INITIAL_STAGING_BYTES = 4096;
    private static final int INITIAL_BUILDER_CAPACITY = 256;
    private static final short[] EMPTY_LUT = new short[0];
    private static final LutSnapshot EMPTY_SNAPSHOT = new LutSnapshot(0, EMPTY_LUT);
    private static final MethodHandles.Lookup CALLER_LOOKUP = MethodHandles.lookup();

    private final SidecarGl gl;
    private final int maxEntries;
    private final HostDiagRing diag;

    // Active VAO map plus intrusive doubly-linked LRU list (head = eldest, tail = newest)
    // so read-only queries (bufferIdForVao, vertexCountForVao) never mutate eviction order.
    private final Map<Integer, Entry> vaoToEntry = new HashMap<Integer, Entry>(64);
    private Entry lruHead;
    private Entry lruTail;
    // Weak identity map keyed by VertexBuffer instance (render-thread confined).
    private final WeakIdentityMap<Entry> ownerToEntry = new WeakIdentityMap<Entry>();
    private final List<Entry> staleOwnerScratch = new ArrayList<Entry>();

    // Cross-thread MeshData -> short[] staging (weak identity keys prevent leaks on cancel).
    private final Object pendingLock = new Object();
    private final WeakIdentityMap<short[]> pendingMeshes = new WeakIdentityMap<short[]>();

    // Per-worker-thread BufferBuilder -> accumulated u16 mc_Entity IDs.
    private final ThreadLocal<WeakIdentityMap<ShortBuilder>> threadBuilders =
            new ThreadLocal<WeakIdentityMap<ShortBuilder>>();

    private volatile LutSnapshot lutSnapshot = EMPTY_SNAPSHOT;
    private volatile boolean closed;

    // Render-thread-only state.
    private MethodHandle arrayObjectIdGetter;
    private ByteBuffer stagingBuf;
    private Object stagedUploadOwner;
    private short[] stagedUploadIds;
    private boolean hasStagedUpload;
    private long totalUploads;
    private long totalEvictions;

    /**
     * Creates an unbounded sidecar attribute manager backed by {@code gl}.
     *
     * @param gl OpenGL callback implementation (non-null)
     */
    public VanillaChunkEntityAttrib21(SidecarGl gl) {
        this(gl, Integer.MAX_VALUE, null);
    }

    /**
     * Creates an unbounded sidecar attribute manager with optional diagnostics.
     *
     * @param gl OpenGL callback implementation (non-null)
     * @param diag optional diagnostic ring for warnings and info messages
     */
    public VanillaChunkEntityAttrib21(SidecarGl gl, HostDiagRing diag) {
        this(gl, Integer.MAX_VALUE, diag);
    }

    /**
     * Creates a sidecar attribute manager with an explicit maximum tracked VAO count.
     *
     * <p>When an upload for a new VAO would exceed {@code maxEntries}, the
     * least-recently-used tracked VAO has attribute location {@code 5} disabled and
     * its sidecar VBO deleted before the new VBO is allocated.
     *
     * @param gl OpenGL callback implementation (non-null)
     * @param maxEntries maximum number of concurrently tracked VAOs (must be {@code >= 1})
     * @param diag optional diagnostic ring for warnings and info messages
     */
    public VanillaChunkEntityAttrib21(SidecarGl gl, int maxEntries, HostDiagRing diag) {
        this.gl = Objects.requireNonNull(gl, "gl");
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be >= 1, got " + maxEntries);
        }
        this.maxEntries = maxEntries;
        this.diag = diag;
    }

    // -----------------------------------------------------------------------
    // Block-state mc_Entity LUT and worker-thread accumulation
    // -----------------------------------------------------------------------

    /**
     * Clamps a signed block entity ID to the unsigned 16-bit range {@code 0..65535},
     * mapping negative values to {@link #DEFAULT_MC_ENTITY} ({@code 0}).
     */
    public static int clampEntityId(int entityId) {
        if (entityId <= 0) {
            return DEFAULT_MC_ENTITY;
        }
        return entityId > 0xFFFF ? 0xFFFF : entityId;
    }

    /**
     * Publishes a new block-state-ID to unsigned 16-bit {@code mc_Entity} lookup table.
     *
     * <p>Passing {@code null} or an empty array disables per-vertex accumulation until
     * a non-empty table is installed.
     *
     * @param epoch monotonic shaderpack block-map epoch
     * @param lut copied snapshot mapping block state ID to {@code u16} {@code mc_Entity}
     */
    public void setStateEntityLut(int epoch, short[] lut) {
        if (lut == null || lut.length == 0) {
            this.lutSnapshot = new LutSnapshot(epoch, EMPTY_LUT);
        } else {
            this.lutSnapshot = new LutSnapshot(epoch, lut.clone());
        }
    }

    /** Returns the epoch of the currently installed block-state lookup table. */
    public int lutEpoch() {
        return lutSnapshot.epoch;
    }

    /** Returns the number of block-state entries in the active lookup table. */
    public int lutLength() {
        return lutSnapshot.ids.length;
    }

    /** Returns {@code true} when a non-empty block-state lookup table is active. */
    public boolean hasActiveLut() {
        return lutSnapshot.ids.length > 0;
    }

    /**
     * Looks up the unsigned 16-bit {@code mc_Entity} ID for {@code stateId},
     * returning {@link #DEFAULT_MC_ENTITY} ({@code 0}) when unmapped or out of range.
     */
    public int lookupEntityId(int stateId) {
        short[] ids = lutSnapshot.ids;
        if (stateId < 0 || stateId >= ids.length) {
            return DEFAULT_MC_ENTITY;
        }
        return ids[stateId] & 0xFFFF;
    }

    /**
     * Appends {@code vertexCount} copies of the {@code mc_Entity} ID for {@code stateId}
     * to the calling thread's accumulator for {@code bufferBuilder}.
     *
     * <p>No-op when closed, when no LUT is active, when {@code bufferBuilder} is
     * {@code null}, or when {@code vertexCount <= 0}.
     */
    public void recordVertices(Object bufferBuilder, int stateId, int vertexCount) {
        if (closed || bufferBuilder == null || vertexCount <= 0) {
            return;
        }
        short[] ids = lutSnapshot.ids;
        if (ids.length == 0) {
            return;
        }
        short entityId = (stateId >= 0 && stateId < ids.length) ? ids[stateId] : (short) 0;
        ShortBuilder sb = getOrCreateBuilder(bufferBuilder);
        sb.appendFill(entityId, vertexCount);
    }

    /**
     * Records the vertex span {@code [startVertex, endVertex)} for {@code stateId}
     * into the calling thread's accumulator for {@code bufferBuilder}.
     *
     * <p>Any gap prior to {@code startVertex} (for example vertices emitted outside
     * hooked paths) is filled with {@link #DEFAULT_MC_ENTITY} ({@code 0}). If
     * {@code startVertex} is smaller than the current accumulated length (for example
     * when a builder is reused after an aborted compile), the accumulator is truncated
     * back to {@code startVertex} before writing.
     */
    public void recordVertexSpan(Object bufferBuilder, int stateId, int startVertex, int endVertex) {
        if (closed || bufferBuilder == null) {
            return;
        }
        int start = startVertex < 0 ? 0 : startVertex;
        int count = endVertex - start;
        if (count <= 0) {
            return;
        }
        short[] ids = lutSnapshot.ids;
        if (ids.length == 0) {
            return;
        }
        short entityId = (stateId >= 0 && stateId < ids.length) ? ids[stateId] : (short) 0;
        ShortBuilder sb = getOrCreateBuilder(bufferBuilder);
        if (start < sb.size) {
            sb.size = start;
        } else if (start > sb.size) {
            sb.appendFill((short) 0, start - sb.size);
        }
        sb.appendFill(entityId, count);
    }

    /**
     * Detaches the calling thread's accumulated {@code mc_Entity} stream for
     * {@code bufferBuilder} and stages it against {@code meshData}.
     *
     * @return number of staged vertices, or {@code 0} when nothing was staged
     */
    public int finishBuilder(Object bufferBuilder, Object meshData) {
        return finishBuilder(bufferBuilder, meshData, -1);
    }

    /**
     * Detaches the calling thread's accumulated {@code mc_Entity} stream for
     * {@code bufferBuilder}, optionally normalizing its length to
     * {@code expectedVertexCount} (zero-padding trailing unmapped vertices or
     * truncating excess vertices), and stages it against {@code meshData}.
     *
     * @param expectedVertexCount exact vertex count when {@code >= 0}, or negative to keep as-is
     * @return number of staged vertices, or {@code 0} when nothing was staged
     */
    public int finishBuilder(Object bufferBuilder, Object meshData, int expectedVertexCount) {
        if (bufferBuilder == null) {
            return 0;
        }
        WeakIdentityMap<ShortBuilder> map = threadBuilders.get();
        if (map == null) {
            return 0;
        }
        ShortBuilder sb = map.remove(bufferBuilder);
        if (sb == null || sb.size == 0 || meshData == null || closed || expectedVertexCount == 0) {
            return 0;
        }
        int len = expectedVertexCount > 0 ? expectedVertexCount : sb.size;
        short[] slice = new short[len];
        int copyLen = Math.min(sb.size, len);
        System.arraycopy(sb.data, 0, slice, 0, copyLen);
        synchronized (pendingLock) {
            if (closed) {
                return 0;
            }
            pendingMeshes.expungeStale(null);
            pendingMeshes.put(meshData, slice);
        }
        return len;
    }

    /** Discards any unfinalized vertices accumulated for {@code bufferBuilder} on this thread. */
    public void discardBuilder(Object bufferBuilder) {
        if (bufferBuilder == null) {
            return;
        }
        WeakIdentityMap<ShortBuilder> map = threadBuilders.get();
        if (map != null) {
            map.remove(bufferBuilder);
        }
    }

    /** Removes the calling thread's accumulator table. */
    public void clearThreadBuilders() {
        threadBuilders.remove();
    }

    /** Returns the number of currently staged {@code MeshData} slices after purging collected keys. */
    public int pendingMeshCount() {
        synchronized (pendingLock) {
            pendingMeshes.expungeStale(null);
            return pendingMeshes.size();
        }
    }

    // -----------------------------------------------------------------------
    // Render-thread VertexBuffer / VAO lifecycle
    // -----------------------------------------------------------------------

    /**
     * Installs the getter handle used by {@link #readVaoId(Object)} and the
     * owner-only {@link #upload}/{@link #endUpload} overloads.
     */
    public void setArrayObjectIdGetter(MethodHandle getter) {
        if (getter == null) {
            this.arrayObjectIdGetter = null;
            return;
        }
        this.arrayObjectIdGetter = getter.asType(MethodType.methodType(int.class, Object.class));
    }

    /**
     * Reads {@code VertexBuffer.arrayObjectId} via the installed getter, or returns
     * {@code 0} when {@code vertexBuffer} or the getter is {@code null}.
     */
    public int readVaoId(Object vertexBuffer) {
        MethodHandle getter = this.arrayObjectIdGetter;
        if (vertexBuffer == null || getter == null) {
            return 0;
        }
        try {
            return (int) getter.invokeExact(vertexBuffer);
        } catch (Throwable t) {
            throw wrapFailure(diag, "readArrayObjectId", t);
        }
    }

    /**
     * Consumes any staged {@code mc_Entity} slice for {@code meshData} and latches
     * it for the matching {@link #endUpload} call on {@code vertexBuffer}.
     *
     * <p>Invoke at {@code HEAD} of {@code VertexBuffer.upload(MeshData)} before
     * Minecraft closes {@code meshData}. When {@code meshData} has no staged slice,
     * a {@code null} latch is still recorded so a reused {@code vertexBuffer}
     * detaches any stale sidecar VBO in {@link #endUpload}.
     *
     * @return {@code true} when a non-empty per-vertex slice was staged for {@code meshData}
     */
    public boolean beginUpload(Object vertexBuffer, Object meshData) {
        short[] ids = null;
        if (meshData != null) {
            synchronized (pendingLock) {
                pendingMeshes.expungeStale(null);
                ids = pendingMeshes.remove(meshData);
            }
        }
        if (closed || vertexBuffer == null) {
            clearStagedUpload();
            return false;
        }
        this.stagedUploadOwner = vertexBuffer;
        this.stagedUploadIds = ids;
        this.hasStagedUpload = true;
        return ids != null && ids.length > 0;
    }

    /**
     * Completes a staged upload at {@code TAIL} of {@code VertexBuffer.upload(MeshData)},
     * reading the VAO ID via {@link #readVaoId(Object)}.
     */
    public boolean endUpload(Object vertexBuffer) {
        if (!hasStagedUpload || stagedUploadOwner != vertexBuffer) {
            return false;
        }
        short[] ids = stagedUploadIds;
        clearStagedUpload();
        if (closed) {
            return false;
        }
        int vaoId = readVaoId(vertexBuffer);
        return uploadInternal(vertexBuffer, vaoId, ids, 0, ids == null ? 0 : ids.length);
    }

    /**
     * Completes a staged upload at {@code TAIL} of {@code VertexBuffer.upload(MeshData)}
     * with an explicit {@code vaoId}.
     */
    public boolean endUpload(Object vertexBuffer, int vaoId) {
        if (!hasStagedUpload || stagedUploadOwner != vertexBuffer) {
            return false;
        }
        short[] ids = stagedUploadIds;
        clearStagedUpload();
        if (closed) {
            return false;
        }
        return uploadInternal(vertexBuffer, vaoId, ids, 0, ids == null ? 0 : ids.length);
    }

    /** Uploads {@code entityIds} for {@code vaoId} and binds location {@code 5}. */
    public boolean upload(int vaoId, short[] entityIds) {
        return upload(vaoId, entityIds, 0, entityIds == null ? 0 : entityIds.length);
    }

    /**
     * Uploads {@code entityIds[offset .. offset + vertexCount)} into a sidecar VBO
     * (reusing any existing sidecar VBO for {@code vaoId}) and binds it to generic
     * attribute location {@code 5} on {@code vaoId}.
     *
     * <p>Passing {@code null} or {@code vertexCount == 0} detaches any existing
     * sidecar VBO on {@code vaoId} and disables attribute location {@code 5}.
     *
     * @return {@code true} when a non-empty sidecar VBO is bound to {@code vaoId}
     */
    public boolean upload(int vaoId, short[] entityIds, int offset, int vertexCount) {
        ensureOpen();
        return uploadInternal(null, vaoId, entityIds, offset, vertexCount);
    }

    /**
     * Uploads a slice for {@code vertexBuffer}, resolving its VAO ID via
     * {@link #readVaoId(Object)}.
     */
    public boolean upload(Object vertexBuffer, short[] entityIds, int offset, int vertexCount) {
        ensureOpen();
        int vaoId = readVaoId(vertexBuffer);
        return uploadInternal(vertexBuffer, vaoId, entityIds, offset, vertexCount);
    }

    /**
     * Uploads a slice for {@code vertexBuffer} at explicit {@code vaoId}, tracking
     * owner identity so VAO recycling or late {@link #release(Object)} calls never
     * leak or delete another {@code VertexBuffer}'s sidecar VBO.
     */
    public boolean upload(
            Object vertexBuffer, int vaoId, short[] entityIds, int offset, int vertexCount) {
        ensureOpen();
        return uploadInternal(vertexBuffer, vaoId, entityIds, offset, vertexCount);
    }

    /**
     * Re-binds the tracked sidecar VBO of {@code vaoId} to attribute location {@code 5},
     * saving and restoring the caller's VAO and {@code GL_ARRAY_BUFFER} bindings.
     *
     * @return {@code true} if {@code vaoId} had a tracked sidecar VBO
     */
    public boolean rebind(int vaoId) {
        ensureOpen();
        drainStaleOwners();
        if (vaoId <= 0) {
            return false;
        }
        Entry entry = vaoToEntry.get(Integer.valueOf(vaoId));
        if (entry == null || !entry.active) {
            return false;
        }
        rebindEntry(entry);
        touchLru(entry);
        return true;
    }

    /**
     * Re-binds the tracked sidecar VBO owned by {@code vertexBuffer} to attribute
     * location {@code 5}.
     *
     * @return {@code true} if {@code vertexBuffer} had a tracked sidecar VBO
     */
    public boolean rebind(Object vertexBuffer) {
        ensureOpen();
        drainStaleOwners();
        if (vertexBuffer == null) {
            return false;
        }
        Entry entry = ownerToEntry.get(vertexBuffer);
        if (entry == null || !entry.active) {
            return false;
        }
        rebindEntry(entry);
        touchLru(entry);
        return true;
    }

    /**
     * Deletes the tracked sidecar VBO for {@code vaoId} without binding the VAO.
     *
     * <p>Safe to call from {@code VertexBuffer.close()} or after the VAO itself has
     * already been deleted, and safe to call after {@link #close()}.
     *
     * @return {@code true} if a sidecar VBO was deleted
     */
    public boolean release(int vaoId) {
        if (vaoId <= 0) {
            return false;
        }
        Entry entry = vaoToEntry.remove(Integer.valueOf(vaoId));
        if (entry == null || !entry.active) {
            return false;
        }
        removeLru(entry);
        unlinkOwner(entry);
        entry.active = false;
        deleteBufferSafe(entry.vboId);
        return true;
    }

    /**
     * Deletes the tracked sidecar VBO owned by {@code vertexBuffer} without binding
     * the VAO. A late call after the VAO was reassigned to a newer
     * {@code VertexBuffer} is a safe no-op.
     *
     * @return {@code true} if a sidecar VBO was deleted
     */
    public boolean release(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return false;
        }
        if (hasStagedUpload && stagedUploadOwner == vertexBuffer) {
            clearStagedUpload();
        }
        Entry entry = ownerToEntry.remove(vertexBuffer);
        if (entry == null || !entry.active) {
            return false;
        }
        removeEntryMappings(entry);
        deleteBufferSafe(entry.vboId);
        return true;
    }

    /**
     * Disables attribute location {@code 5} on the live {@code vaoId} (preserving
     * the caller's VAO binding) and deletes its tracked sidecar VBO.
     *
     * @return {@code true} if a sidecar VBO was detached and deleted
     */
    public boolean detach(int vaoId) {
        if (vaoId <= 0) {
            return false;
        }
        Entry entry = vaoToEntry.get(Integer.valueOf(vaoId));
        if (entry == null || !entry.active) {
            return false;
        }
        detachEntry(entry);
        return true;
    }

    /**
     * Disables attribute location {@code 5} on {@code vertexBuffer}'s live VAO
     * (preserving the caller's VAO binding) and deletes its tracked sidecar VBO.
     *
     * @return {@code true} if a sidecar VBO was detached and deleted
     */
    public boolean detach(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return false;
        }
        Entry entry = ownerToEntry.get(vertexBuffer);
        if (entry == null || !entry.active) {
            return false;
        }
        detachEntry(entry);
        return true;
    }

    /**
     * Deletes sidecar VBOs whose owning {@code VertexBuffer} objects have been
     * garbage-collected without an explicit {@link #release(Object)} call.
     *
     * @return number of orphaned sidecar VBOs deleted
     */
    public int drainStaleOwners() {
        if (ownerToEntry.isEmpty()) {
            return 0;
        }
        staleOwnerScratch.clear();
        ownerToEntry.expungeStale(staleOwnerScratch);
        if (staleOwnerScratch.isEmpty()) {
            return 0;
        }
        int freed = 0;
        Throwable firstError = null;
        try {
            for (int i = 0; i < staleOwnerScratch.size(); i++) {
                Entry entry = staleOwnerScratch.get(i);
                if (entry == null || !entry.active) {
                    continue;
                }
                removeEntryMappings(entry);
                try {
                    deleteBufferSafe(entry.vboId);
                    freed++;
                } catch (Throwable t) {
                    firstError = recordFailure(diag, "drainStaleOwners.deleteBuffers", null, firstError, t);
                }
            }
        } finally {
            staleOwnerScratch.clear();
        }
        if (firstError != null) {
            throw rethrowUnchecked(firstError);
        }
        return freed;
    }

    /** Clears all staged {@code MeshData} slices and any pending upload latch. */
    public void clearPending() {
        synchronized (pendingLock) {
            pendingMeshes.clear();
        }
        clearStagedUpload();
    }

    /**
     * Deletes all tracked sidecar VBOs and clears pending staged meshes while keeping
     * this manager open for subsequent uploads (for example across world reloads).
     *
     * <p>For each verified live, still-owned VAO, disables attribute location {@code 5}
     * and deletes its sidecar VBO while that VAO is bound so OpenGL clears the VAO's
     * buffer reference immediately, then restores the caller's VAO binding. Destroyed
     * or no-longer-owned VAOs have their sidecar VBOs deleted without binding.
     *
     * @return number of sidecar VBOs deleted
     */
    public int releaseAll() {
        clearPending();
        int count = vaoToEntry.size();
        if (count == 0) {
            ownerToEntry.clear();
            return 0;
        }
        int[] vaos = new int[count];
        int[] vbos = new int[count];
        boolean[] stillOwned = new boolean[count];
        int idx = 0;
        for (Entry entry : vaoToEntry.values()) {
            stillOwned[idx] = isEntryStillOwned(entry);
            vaos[idx] = entry.vaoId;
            vbos[idx] = entry.vboId;
            entry.active = false;
            entry.lruPrev = null;
            entry.lruNext = null;
            if (entry.ownerRef != null) {
                entry.ownerRef.clear();
            }
            idx++;
        }
        lruHead = null;
        lruTail = null;
        vaoToEntry.clear();
        ownerToEntry.clear();
        int deleted = 0;
        int savedVao = 0;
        int currentBoundVao = 0;
        boolean haveSavedVao = false;
        boolean savedVaoFailed = false;
        boolean vaoChanged = false;
        Throwable firstError = null;
        try {
            for (int i = 0; i < idx; i++) {
                int vaoId = vaos[i];
                if (stillOwned[i] && vaoId > 0) {
                    boolean live = false;
                    try {
                        live = gl.isVertexArray(vaoId);
                    } catch (Throwable t) {
                        firstError = recordFailure(diag, "releaseAll.isVertexArray", null, firstError, t);
                    }
                    if (live) {
                        if (!haveSavedVao && !savedVaoFailed) {
                            try {
                                savedVao = gl.getInteger(GL_VERTEX_ARRAY_BINDING);
                                currentBoundVao = savedVao;
                                haveSavedVao = true;
                            } catch (Throwable t) {
                                savedVaoFailed = true;
                                firstError = recordFailure(diag, "releaseAll.getVao", null, firstError, t);
                            }
                        }
                        if (haveSavedVao) {
                            boolean bound = (currentBoundVao == vaoId);
                            if (!bound) {
                                try {
                                    gl.bindVertexArray(vaoId);
                                    currentBoundVao = vaoId;
                                    vaoChanged = true;
                                    bound = true;
                                } catch (Throwable t) {
                                    firstError = recordFailure(diag, "releaseAll.bindVao", null, firstError, t);
                                }
                            }
                            if (bound) {
                                try {
                                    gl.disableVertexAttribArray(ATTR_LOC_MC_ENTITY);
                                } catch (Throwable t) {
                                    firstError = recordFailure(diag, "releaseAll.disableAttrib", null, firstError, t);
                                }
                            }
                        }
                    }
                }
                try {
                    if (vbos[i] > 0) {
                        gl.deleteBuffers(vbos[i]);
                        deleted++;
                    }
                } catch (Throwable t) {
                    firstError = recordFailure(diag, "releaseAll.deleteBuffers", null, firstError, t);
                }
            }
        } finally {
            if (haveSavedVao && vaoChanged && currentBoundVao != savedVao) {
                try {
                    gl.bindVertexArray(savedVao);
                } catch (Throwable t) {
                    firstError = recordFailure(diag, "releaseAll.restoreVao", null, firstError, t);
                }
            }
        }
        if (firstError != null) {
            throw rethrowUnchecked(firstError);
        }
        return deleted;
    }

    /**
     * Releases all tracked sidecar VBOs, clears staged meshes and buffers, and marks
     * this manager closed. Idempotent when called more than once.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        stagingBuf = null;
        threadBuilders.remove();
        releaseAll();
    }

    // -----------------------------------------------------------------------
    // Inspection helpers
    // -----------------------------------------------------------------------

    /** Returns {@code true} after {@link #close()} has been invoked. */
    public boolean isClosed() {
        return closed;
    }

    /** Returns the number of currently tracked VAOs with live sidecar VBOs. */
    public int trackedCount() {
        return vaoToEntry.size();
    }

    /** Returns the configured maximum number of tracked VAOs. */
    public int maxEntries() {
        return maxEntries;
    }

    /** Returns the sidecar VBO handle for {@code vaoId}, or {@code 0} if untracked. */
    public int bufferIdForVao(int vaoId) {
        if (vaoId <= 0) {
            return 0;
        }
        Entry entry = vaoToEntry.get(Integer.valueOf(vaoId));
        return (entry != null && entry.active) ? entry.vboId : 0;
    }

    /** Returns the uploaded vertex count for {@code vaoId}, or {@code 0} if untracked. */
    public int vertexCountForVao(int vaoId) {
        if (vaoId <= 0) {
            return 0;
        }
        Entry entry = vaoToEntry.get(Integer.valueOf(vaoId));
        return (entry != null && entry.active) ? entry.vertexCount : 0;
    }

    /** Returns the sidecar VBO handle owned by {@code vertexBuffer}, or {@code 0} if untracked. */
    public int bufferIdForOwner(Object vertexBuffer) {
        if (vertexBuffer == null) {
            return 0;
        }
        Entry entry = ownerToEntry.get(vertexBuffer);
        return (entry != null && entry.active) ? entry.vboId : 0;
    }

    /** Returns the total number of successful non-empty sidecar VBO uploads. */
    public long totalUploads() {
        return totalUploads;
    }

    /** Returns the total number of tracked VAOs evicted due to {@link #maxEntries()}. */
    public long totalEvictions() {
        return totalEvictions;
    }

    // -----------------------------------------------------------------------
    // SymbolTable reflection helpers (standard reflection, zero hardcoded obf names)
    // -----------------------------------------------------------------------

    /**
     * Resolves a {@link MethodHandle} of type {@code (Object)int} reading
     * {@code VertexBuffer.arrayObjectId} through {@code symbols}, or returns
     * {@code null} when unavailable.
     */
    public static MethodHandle bindArrayObjectIdGetter(
            SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
        return bindIntFieldGetter(
                symbols, loader, MOJANG_VERTEX_BUFFER, MOJANG_ARRAY_OBJECT_ID_FIELD, diag);
    }

    /**
     * Resolves a {@link MethodHandle} of type {@code (Object)int} reading
     * {@code BufferBuilder.vertices} through {@code symbols}, or returns
     * {@code null} when unavailable.
     */
    public static MethodHandle bindBufferBuilderVerticesGetter(
            SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
        return bindIntFieldGetter(
                symbols, loader, MOJANG_BUFFER_BUILDER, MOJANG_VERTICES_FIELD, diag);
    }

    static MethodHandle bindIntFieldGetter(
            SymbolTable symbols,
            ClassLoader loader,
            String ownerInternal,
            String fieldName,
            HostDiagRing diag) {
        if (symbols == null) {
            return null;
        }
        ClassLoader cl = loader != null ? loader : VanillaChunkEntityAttrib21.class.getClassLoader();
        MethodType objectToInt = MethodType.methodType(int.class, Object.class);
        try {
            MethodHandle direct = symbols.bindFieldGetter(
                    cl, MethodHandles.publicLookup(), ownerInternal, fieldName, int.class, false);
            return direct.asType(objectToInt);
        } catch (IllegalStateException firstErr) {
            String mappedOwner = symbols.findClass(ownerInternal);
            SymbolTable.Entry entry = symbols.findField(ownerInternal, fieldName);
            if (mappedOwner == null || entry == null) {
                logInfo(diag, "MC_ENTITY_FIELD_UNMAPPED",
                        "Missing mapping for " + ownerInternal + "." + fieldName);
                return null;
            }
            Class<?> ownerClass = loadClassOptional(mappedOwner.replace('/', '.'), cl);
            if (ownerClass == null) {
                logInfo(diag, "MC_ENTITY_CLASS_MISSING",
                        "Class not found for " + ownerInternal + " (" + mappedOwner + ")");
                return null;
            }
            Field field = findDeclaredInstanceField(ownerClass, entry.name());
            if (field == null || field.getType() != int.class) {
                logInfo(diag, "MC_ENTITY_FIELD_MISSING",
                        "int field absent for " + ownerInternal + "." + fieldName);
                return null;
            }
            try {
                field.setAccessible(true);
                return CALLER_LOOKUP.unreflectGetter(field).asType(objectToInt);
            } catch (IllegalAccessException | RuntimeException e) {
                logInfo(diag, "MC_ENTITY_FIELD_INACCESSIBLE",
                        "Cannot unreflect " + ownerInternal + "." + fieldName + ": " + e);
                return null;
            }
        }
    }

    private static Field findDeclaredInstanceField(Class<?> owner, String name) {
        Class<?> cur = owner;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                if (!Modifier.isStatic(f.getModifiers())) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass chain.
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    // -----------------------------------------------------------------------
    // Internal GL orchestration
    // -----------------------------------------------------------------------

    private boolean uploadInternal(
            Object owner, int vaoId, short[] entityIds, int offset, int vertexCount) {
        if (entityIds != null) {
            if (offset < 0 || vertexCount < 0 || offset > entityIds.length - vertexCount) {
                throw new IllegalArgumentException(
                        "Invalid slice: len=" + entityIds.length
                                + " offset=" + offset + " count=" + vertexCount);
            }
            if (vertexCount > MAX_VERTICES) {
                throw new IllegalArgumentException("vertexCount exceeds buffer limit: " + vertexCount);
            }
        } else if (vertexCount < 0) {
            throw new IllegalArgumentException("vertexCount must be >= 0, got " + vertexCount);
        }

        drainStaleOwners();

        if (owner != null) {
            Entry priorOwnerEntry = ownerToEntry.get(owner);
            if (priorOwnerEntry != null && priorOwnerEntry.active && priorOwnerEntry.vaoId != vaoId) {
                release(owner);
            }
        }

        if (vaoId <= 0) {
            return false;
        }
        if (entityIds == null || vertexCount == 0) {
            detach(vaoId);
            return false;
        }

        Integer vaoKey = Integer.valueOf(vaoId);
        Entry existing = vaoToEntry.get(vaoKey);
        if (existing == null) {
            while (vaoToEntry.size() >= maxEntries && lruHead != null) {
                Entry eldest = lruHead;
                detachEntry(eldest);
                totalEvictions++;
            }
        }

        ByteBuffer direct = stageShorts(entityIds, offset, vertexCount);

        int savedVao = gl.getInteger(GL_VERTEX_ARRAY_BINDING);
        int savedArrayBuf = gl.getInteger(GL_ARRAY_BUFFER_BINDING);
        boolean vaoChanged = false;
        boolean bufChanged = false;
        int newVbo = 0;
        int vboId = existing != null ? existing.vboId : 0;
        Throwable primary = null;
        Throwable restore = null;
        try {
            if (vboId <= 0) {
                newVbo = gl.genBuffers();
                if (newVbo <= 0) {
                    throw new IllegalStateException("glGenBuffers returned invalid handle: " + newVbo);
                }
                vboId = newVbo;
            }
            if (savedVao != vaoId) {
                gl.bindVertexArray(vaoId);
                vaoChanged = true;
            }
            gl.bindBuffer(GL_ARRAY_BUFFER, vboId);
            bufChanged = true;
            gl.bufferData(GL_ARRAY_BUFFER, direct, GL_STATIC_DRAW);
            bindMcEntityAttrib();

            commitEntry(vaoKey, vaoId, vboId, vertexCount, owner, existing);
            newVbo = 0;
            totalUploads++;
            return true;
        } catch (Throwable t) {
            primary = t;
            if (newVbo > 0) {
                try {
                    gl.deleteBuffers(newVbo);
                } catch (Throwable suppressed) {
                    t.addSuppressed(suppressed);
                }
            }
            throw rethrowUnchecked(t);
        } finally {
            if (bufChanged) {
                try {
                    gl.bindBuffer(GL_ARRAY_BUFFER, savedArrayBuf);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "upload.restoreArrayBuffer", primary, restore, t);
                }
            }
            if (vaoChanged) {
                try {
                    gl.bindVertexArray(savedVao);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "upload.restoreVao", primary, restore, t);
                }
            }
            if (primary == null && restore != null) {
                throw rethrowUnchecked(restore);
            }
        }
    }

    private void commitEntry(
            Integer vaoKey, int vaoId, int vboId, int vertexCount, Object owner, Entry existing) {
        if (existing != null) {
            Object existingOwner = existing.ownerRef != null ? existing.ownerRef.get() : null;
            boolean sameOwner = (owner == null && existing.ownerRef == null)
                    || (owner != null && existingOwner == owner);
            if (sameOwner) {
                existing.vertexCount = vertexCount;
                touchLru(existing);
                return;
            }
            // VAO was recycled by another VertexBuffer or switched between raw and owned tracking.
            removeLru(existing);
            unlinkOwner(existing);
            existing.active = false;
        }
        Entry fresh = new Entry(vaoId, vboId, vertexCount, owner);
        vaoToEntry.put(vaoKey, fresh);
        appendLru(fresh);
        if (owner != null) {
            ownerToEntry.put(owner, fresh);
        }
    }

    private void rebindEntry(Entry entry) {
        int savedVao = gl.getInteger(GL_VERTEX_ARRAY_BINDING);
        int savedArrayBuf = gl.getInteger(GL_ARRAY_BUFFER_BINDING);
        boolean vaoChanged = false;
        boolean bufChanged = false;
        Throwable primary = null;
        Throwable restore = null;
        try {
            if (savedVao != entry.vaoId) {
                gl.bindVertexArray(entry.vaoId);
                vaoChanged = true;
            }
            gl.bindBuffer(GL_ARRAY_BUFFER, entry.vboId);
            bufChanged = true;
            bindMcEntityAttrib();
        } catch (Throwable t) {
            primary = t;
            throw rethrowUnchecked(t);
        } finally {
            if (bufChanged) {
                try {
                    gl.bindBuffer(GL_ARRAY_BUFFER, savedArrayBuf);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "rebind.restoreArrayBuffer", primary, restore, t);
                }
            }
            if (vaoChanged) {
                try {
                    gl.bindVertexArray(savedVao);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "rebind.restoreVao", primary, restore, t);
                }
            }
            if (primary == null && restore != null) {
                throw rethrowUnchecked(restore);
            }
        }
    }

    private boolean isEntryStillOwned(Entry entry) {
        if (entry.ownerRef == null) {
            return true;
        }
        Object owner = entry.ownerRef.get();
        if (owner == null) {
            return false;
        }
        MethodHandle getter = this.arrayObjectIdGetter;
        if (getter == null) {
            return true;
        }
        try {
            return ((int) getter.invokeExact(owner)) == entry.vaoId;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "MC_ENTITY_GL_FAILED", "readArrayObjectId during detach failed: " + t);
            return false;
        }
    }

    private void detachEntry(Entry entry) {
        boolean stillOwned = isEntryStillOwned(entry);
        removeEntryMappings(entry);

        int savedVao = 0;
        boolean haveSavedVao = false;
        boolean vaoChanged = false;
        boolean deleteAttempted = false;
        Throwable primary = null;
        Throwable restore = null;
        try {
            if (stillOwned && entry.vaoId > 0 && gl.isVertexArray(entry.vaoId)) {
                savedVao = gl.getInteger(GL_VERTEX_ARRAY_BINDING);
                haveSavedVao = true;
                if (savedVao != entry.vaoId) {
                    gl.bindVertexArray(entry.vaoId);
                    vaoChanged = true;
                }
                gl.disableVertexAttribArray(ATTR_LOC_MC_ENTITY);
            }
            // Delete while the verified live VAO is still bound so OpenGL releases its buffer reference.
            deleteAttempted = true;
            deleteBufferSafe(entry.vboId);
        } catch (Throwable t) {
            primary = t;
            throw rethrowUnchecked(t);
        } finally {
            if (!deleteAttempted) {
                try {
                    deleteBufferSafe(entry.vboId);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "detach.deleteBuffers", primary, restore, t);
                }
            }
            if (haveSavedVao && vaoChanged) {
                try {
                    gl.bindVertexArray(savedVao);
                } catch (Throwable t) {
                    restore = recordFailure(diag, "detach.restoreVao", primary, restore, t);
                }
            }
            if (primary == null && restore != null) {
                throw rethrowUnchecked(restore);
            }
        }
    }

    private void bindMcEntityAttrib() {
        gl.enableVertexAttribArray(ATTR_LOC_MC_ENTITY);
        gl.vertexAttribPointer(
                ATTR_LOC_MC_ENTITY, 1, GL_UNSIGNED_SHORT, false, ELEMENT_BYTES, 0L);
        gl.vertexAttribDivisor(ATTR_LOC_MC_ENTITY, 0);
    }

    private void removeEntryMappings(Entry entry) {
        entry.active = false;
        Integer key = Integer.valueOf(entry.vaoId);
        if (vaoToEntry.get(key) == entry) {
            vaoToEntry.remove(key);
        }
        removeLru(entry);
        unlinkOwner(entry);
    }

    private void appendLru(Entry entry) {
        entry.lruPrev = lruTail;
        entry.lruNext = null;
        if (lruTail != null) {
            lruTail.lruNext = entry;
        } else {
            lruHead = entry;
        }
        lruTail = entry;
    }

    private void removeLru(Entry entry) {
        Entry prev = entry.lruPrev;
        Entry next = entry.lruNext;
        if (prev != null) {
            prev.lruNext = next;
        } else if (lruHead == entry) {
            lruHead = next;
        }
        if (next != null) {
            next.lruPrev = prev;
        } else if (lruTail == entry) {
            lruTail = prev;
        }
        entry.lruPrev = null;
        entry.lruNext = null;
    }

    private void touchLru(Entry entry) {
        if (lruTail == entry) {
            return;
        }
        removeLru(entry);
        appendLru(entry);
    }

    private void unlinkOwner(Entry entry) {
        if (entry.ownerRef == null) {
            return;
        }
        Object owner = entry.ownerRef.get();
        entry.ownerRef.clear();
        if (owner != null && ownerToEntry.get(owner) == entry) {
            ownerToEntry.remove(owner);
        }
    }

    private void deleteBufferSafe(int vboId) {
        if (vboId > 0) {
            gl.deleteBuffers(vboId);
        }
    }

    private ByteBuffer stageShorts(short[] entityIds, int offset, int vertexCount) {
        int byteLen = vertexCount * ELEMENT_BYTES;
        ByteBuffer buf = stagingBuf;
        if (buf == null || buf.capacity() < byteLen) {
            int cap = buf == null ? INITIAL_STAGING_BYTES : buf.capacity();
            while (cap < byteLen) {
                if (cap > Integer.MAX_VALUE / 2) {
                    cap = byteLen;
                    break;
                }
                cap <<= 1;
            }
            buf = ByteBuffer.allocateDirect(cap).order(ByteOrder.nativeOrder());
            stagingBuf = buf;
        }
        buf.clear();
        for (int i = 0; i < vertexCount; i++) {
            buf.putShort(entityIds[offset + i]);
        }
        buf.flip();
        return buf;
    }

    private ShortBuilder getOrCreateBuilder(Object bufferBuilder) {
        WeakIdentityMap<ShortBuilder> map = threadBuilders.get();
        if (map == null) {
            map = new WeakIdentityMap<ShortBuilder>();
            threadBuilders.set(map);
        }
        map.expungeStale(null);
        ShortBuilder sb = map.get(bufferBuilder);
        if (sb == null) {
            sb = new ShortBuilder();
            map.put(bufferBuilder, sb);
        }
        return sb;
    }

    private void clearStagedUpload() {
        stagedUploadOwner = null;
        stagedUploadIds = null;
        hasStagedUpload = false;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("VanillaChunkEntityAttrib21 is closed");
        }
    }

    // -----------------------------------------------------------------------
    // OpenGL callback interface and reflective LWJGL 3 implementation
    // -----------------------------------------------------------------------

    /**
     * Minimal mockable OpenGL callback interface for sidecar {@code u16} VBOs with
     * zero compile-time OpenGL binding imports.
     */
    public interface SidecarGl {
        /** Allocates one OpenGL buffer object name ({@code glGenBuffers}). */
        int genBuffers();

        /** Deletes one OpenGL buffer object ({@code glDeleteBuffers}). */
        void deleteBuffers(int buffer);

        /** Binds {@code buffer} to {@code target} ({@code glBindBuffer}). */
        void bindBuffer(int target, int buffer);

        /** Uploads direct buffer bytes to {@code target} ({@code glBufferData}). */
        void bufferData(int target, ByteBuffer data, int usage);

        /** Binds vertex array object {@code vao} ({@code glBindVertexArray}). */
        void bindVertexArray(int vao);

        /** Enables generic vertex attribute array {@code index} ({@code glEnableVertexAttribArray}). */
        void enableVertexAttribArray(int index);

        /** Disables generic vertex attribute array {@code index} ({@code glDisableVertexAttribArray}). */
        void disableVertexAttribArray(int index);

        /** Configures a floating-point or converted generic vertex attribute ({@code glVertexAttribPointer}). */
        void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset);

        /** Queries a single OpenGL integer state value ({@code glGetInteger}). */
        int getInteger(int pname);

        /**
         * Returns {@code true} when {@code vao} names a currently live vertex array object
         * ({@code glIsVertexArray}). Defaults to {@code vao > 0} for implementations that do not
         * track VAO deletion.
         */
        default boolean isVertexArray(int vao) {
            return vao > 0;
        }

        /**
         * Sets the instancing divisor for attribute {@code index} ({@code glVertexAttribDivisor}).
         * Defaults to a no-op when {@code GL33} / {@code ARB_instanced_arrays} is absent.
         */
        default void vertexAttribDivisor(int index, int divisor) {
        }
    }

    /**
     * Reflective LWJGL 3 implementation of {@link SidecarGl} bound once through
     * {@link MethodHandle} lookups (zero compile-time LWJGL imports).
     */
    public static final class Lwjgl3SidecarGl implements SidecarGl {
        private final MethodHandle glGenBuffers;
        private final MethodHandle glDeleteBuffers;
        private final MethodHandle glBindBuffer;
        private final MethodHandle glBufferData;
        private final MethodHandle glBindVertexArray;
        private final MethodHandle glIsVertexArray;
        private final MethodHandle glEnableVertexAttribArray;
        private final MethodHandle glDisableVertexAttribArray;
        private final MethodHandle glVertexAttribPointer;
        private final MethodHandle glGetInteger;
        private final MethodHandle glVertexAttribDivisorCore;
        private final MethodHandle glVertexAttribDivisorArb;
        private final MethodHandle getCapabilities;
        private final MethodHandle openGl33Getter;
        private final MethodHandle arbInstancedGetter;
        private final HostDiagRing diag;

        private Object lastCapabilities;
        private MethodHandle glVertexAttribDivisor;

        private Lwjgl3SidecarGl(
                MethodHandle glGenBuffers,
                MethodHandle glDeleteBuffers,
                MethodHandle glBindBuffer,
                MethodHandle glBufferData,
                MethodHandle glBindVertexArray,
                MethodHandle glIsVertexArray,
                MethodHandle glEnableVertexAttribArray,
                MethodHandle glDisableVertexAttribArray,
                MethodHandle glVertexAttribPointer,
                MethodHandle glGetInteger,
                MethodHandle glVertexAttribDivisorCore,
                MethodHandle glVertexAttribDivisorArb,
                MethodHandle getCapabilities,
                MethodHandle openGl33Getter,
                MethodHandle arbInstancedGetter,
                HostDiagRing diag) {
            this.glGenBuffers = glGenBuffers;
            this.glDeleteBuffers = glDeleteBuffers;
            this.glBindBuffer = glBindBuffer;
            this.glBufferData = glBufferData;
            this.glBindVertexArray = glBindVertexArray;
            this.glIsVertexArray = glIsVertexArray;
            this.glEnableVertexAttribArray = glEnableVertexAttribArray;
            this.glDisableVertexAttribArray = glDisableVertexAttribArray;
            this.glVertexAttribPointer = glVertexAttribPointer;
            this.glGetInteger = glGetInteger;
            this.glVertexAttribDivisorCore = glVertexAttribDivisorCore;
            this.glVertexAttribDivisorArb = glVertexAttribDivisorArb;
            this.getCapabilities = getCapabilities;
            this.openGl33Getter = openGl33Getter;
            this.arbInstancedGetter = arbInstancedGetter;
            this.diag = diag;
            resolveDivisorHandle();
        }

        /** Binds LWJGL 3 entry points from {@code loader}, or returns {@code null} when unavailable. */
        public static Lwjgl3SidecarGl bind(ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : VanillaChunkEntityAttrib21.class.getClassLoader();
            Class<?> gl11 = loadClassOptional("org.lwjgl.opengl.GL11", cl);
            Class<?> gl15 = loadClassOptional("org.lwjgl.opengl.GL15", cl);
            Class<?> gl20 = loadClassOptional("org.lwjgl.opengl.GL20", cl);
            Class<?> gl30 = loadClassOptional("org.lwjgl.opengl.GL30", cl);
            Class<?> arbVao = loadClassOptional("org.lwjgl.opengl.ARBVertexArrayObject", cl);
            Class<?> gl33 = loadClassOptional("org.lwjgl.opengl.GL33", cl);
            Class<?> arbInstanced = loadClassOptional("org.lwjgl.opengl.ARBInstancedArrays", cl);
            Class<?> glClass = loadClassOptional("org.lwjgl.opengl.GL", cl);
            if (gl11 == null || gl15 == null || gl20 == null || (gl30 == null && arbVao == null)) {
                logInfo(diag, "MC_ENTITY_LWJGL3_UNAVAILABLE", "LWJGL 3 OpenGL classes unavailable");
                return null;
            }
            return bindFromClasses(gl11, gl15, gl20, gl30, arbVao, gl33, arbInstanced, glClass, diag);
        }

        static Lwjgl3SidecarGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl15,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> arbVao,
                Class<?> gl33,
                Class<?> arbInstanced,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl15, gl20, gl30, arbVao, gl33, arbInstanced, null, diag);
        }

        static Lwjgl3SidecarGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl15,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> arbVao,
                Class<?> gl33,
                Class<?> arbInstanced,
                Class<?> glClass,
                HostDiagRing diag) {
            if (gl11 == null || gl15 == null || gl20 == null) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodType voidInt = MethodType.methodType(void.class, int.class);
            MethodType voidIntInt = MethodType.methodType(void.class, int.class, int.class);
            MethodHandle genBuf = findStaticOptional(
                    pub, gl15, "glGenBuffers", MethodType.methodType(int.class));
            MethodHandle delBuf = findStaticOptional(pub, gl15, "glDeleteBuffers", voidInt);
            MethodHandle bindBuf = findStaticOptional(pub, gl15, "glBindBuffer", voidIntInt);
            MethodHandle bufData = findStaticOptional(
                    pub, gl15, "glBufferData",
                    MethodType.methodType(void.class, int.class, ByteBuffer.class, int.class));
            MethodHandle bindVao = findStaticPair(
                    pub, gl30, "glBindVertexArray", arbVao, "glBindVertexArray", voidInt);
            MethodHandle isVao = findStaticPair(
                    pub, gl30, "glIsVertexArray", arbVao, "glIsVertexArray",
                    MethodType.methodType(boolean.class, int.class));
            MethodHandle enableAttr = findStaticOptional(
                    pub, gl20, "glEnableVertexAttribArray", voidInt);
            MethodHandle disableAttr = findStaticOptional(
                    pub, gl20, "glDisableVertexAttribArray", voidInt);
            MethodHandle attrPtr = findStaticOptional(
                    pub, gl20, "glVertexAttribPointer",
                    MethodType.methodType(
                            void.class, int.class, int.class, int.class, boolean.class, int.class, long.class));
            MethodHandle getInt = findStaticOptional(
                    pub, gl11, "glGetInteger", MethodType.methodType(int.class, int.class));
            if (genBuf == null || delBuf == null || bindBuf == null || bufData == null
                    || bindVao == null || enableAttr == null || disableAttr == null
                    || attrPtr == null || getInt == null) {
                logInfo(diag, "MC_ENTITY_LWJGL3_BIND_FAILED", "Required LWJGL 3 sidecar GL methods missing");
                return null;
            }
            MethodHandle coreDivisor = findStaticOptional(pub, gl33, "glVertexAttribDivisor", voidIntInt);
            MethodHandle arbDivisor = findStaticOptional(
                    pub, arbInstanced, "glVertexAttribDivisorARB", voidIntInt);
            MethodHandle getCaps = null;
            MethodHandle openGl33Get = null;
            MethodHandle arbInstancedGet = null;
            if (glClass != null && (coreDivisor != null || arbDivisor != null)) {
                try {
                    Method m = glClass.getMethod("getCapabilities");
                    Class<?> capsClass = m.getReturnType();
                    MethodHandle rawGetCaps = findStaticOptional(
                            pub, glClass, "getCapabilities", MethodType.methodType(capsClass));
                    if (rawGetCaps != null) {
                        getCaps = rawGetCaps.asType(MethodType.methodType(Object.class));
                        openGl33Get = findBooleanGetterOptional(pub, capsClass, "OpenGL33");
                        arbInstancedGet = findBooleanGetterOptional(pub, capsClass, "GL_ARB_instanced_arrays");
                    }
                } catch (NoSuchMethodException | LinkageError ignored) {
                    // Leave capability handles null so unsupported divisor calls are skipped.
                }
            }
            return new Lwjgl3SidecarGl(
                    genBuf, delBuf, bindBuf, bufData, bindVao, isVao,
                    enableAttr, disableAttr, attrPtr, getInt,
                    coreDivisor, arbDivisor, getCaps, openGl33Get, arbInstancedGet, diag);
        }

        /** Clears cached context capability selection (call after recreating an OpenGL context). */
        public void invalidateCapabilities() {
            this.lastCapabilities = null;
            this.glVertexAttribDivisor = null;
        }

        boolean hasVertexAttribDivisor() {
            return resolveDivisorHandle() != null;
        }

        private MethodHandle resolveDivisorHandle() {
            if (getCapabilities == null
                    || (glVertexAttribDivisorCore == null && glVertexAttribDivisorArb == null)) {
                return null;
            }
            Object caps;
            try {
                caps = getCapabilities.invokeExact();
            } catch (IllegalStateException e) {
                // No OpenGL context is current on this thread yet; retry on next call.
                return null;
            } catch (Throwable t) {
                if (t instanceof Error) {
                    throw (Error) t;
                }
                return null;
            }
            if (caps == null) {
                return null;
            }
            if (caps != lastCapabilities) {
                glVertexAttribDivisor = selectDivisorHandle(caps);
                lastCapabilities = caps;
            }
            return glVertexAttribDivisor;
        }

        private MethodHandle selectDivisorHandle(Object caps) {
            if (glVertexAttribDivisorCore != null && readCapability(openGl33Getter, caps)) {
                return glVertexAttribDivisorCore;
            }
            if (glVertexAttribDivisorArb != null && readCapability(arbInstancedGetter, caps)) {
                return glVertexAttribDivisorArb;
            }
            return null;
        }

        private static boolean readCapability(MethodHandle getter, Object caps) {
            if (getter == null || caps == null) {
                return false;
            }
            try {
                return (boolean) getter.invokeExact(caps);
            } catch (Throwable t) {
                if (t instanceof Error) {
                    throw (Error) t;
                }
                return false;
            }
        }

        private static MethodHandle findBooleanGetterOptional(
                MethodHandles.Lookup pub, Class<?> capsClass, String fieldName) {
            if (capsClass == null) {
                return null;
            }
            try {
                MethodHandle raw = pub.findGetter(capsClass, fieldName, boolean.class);
                return raw.asType(MethodType.methodType(boolean.class, Object.class));
            } catch (NoSuchFieldException | IllegalAccessException | LinkageError e) {
                return null;
            }
        }

        @Override public int genBuffers() {
            try { return (int) glGenBuffers.invokeExact(); }
            catch (Throwable t) { throw wrapFailure(diag, "glGenBuffers", t); }
        }

        @Override public void deleteBuffers(int buffer) {
            if (buffer <= 0) {
                return;
            }
            try { glDeleteBuffers.invokeExact(buffer); }
            catch (Throwable t) { throw wrapFailure(diag, "glDeleteBuffers", t); }
        }

        @Override public void bindBuffer(int target, int buffer) {
            try { glBindBuffer.invokeExact(target, buffer); }
            catch (Throwable t) { throw wrapFailure(diag, "glBindBuffer", t); }
        }

        @Override public void bufferData(int target, ByteBuffer data, int usage) {
            try { glBufferData.invokeExact(target, data, usage); }
            catch (Throwable t) { throw wrapFailure(diag, "glBufferData", t); }
        }

        @Override public void bindVertexArray(int vao) {
            try { glBindVertexArray.invokeExact(vao); }
            catch (Throwable t) { throw wrapFailure(diag, "glBindVertexArray", t); }
        }

        @Override public boolean isVertexArray(int vao) {
            if (vao <= 0 || glIsVertexArray == null) {
                return false;
            }
            try { return (boolean) glIsVertexArray.invokeExact(vao); }
            catch (Throwable t) { throw wrapFailure(diag, "glIsVertexArray", t); }
        }

        @Override public void enableVertexAttribArray(int index) {
            try { glEnableVertexAttribArray.invokeExact(index); }
            catch (Throwable t) { throw wrapFailure(diag, "glEnableVertexAttribArray", t); }
        }

        @Override public void disableVertexAttribArray(int index) {
            try { glDisableVertexAttribArray.invokeExact(index); }
            catch (Throwable t) { throw wrapFailure(diag, "glDisableVertexAttribArray", t); }
        }

        @Override public void vertexAttribPointer(
                int index, int size, int type, boolean normalized, int stride, long pointerOffset) {
            try { glVertexAttribPointer.invokeExact(index, size, type, normalized, stride, pointerOffset); }
            catch (Throwable t) { throw wrapFailure(diag, "glVertexAttribPointer", t); }
        }

        @Override public int getInteger(int pname) {
            try { return (int) glGetInteger.invokeExact(pname); }
            catch (Throwable t) { throw wrapFailure(diag, "glGetInteger", t); }
        }

        @Override public void vertexAttribDivisor(int index, int divisor) {
            MethodHandle handle = resolveDivisorHandle();
            if (handle == null) {
                return;
            }
            try { handle.invokeExact(index, divisor); }
            catch (Throwable t) { throw wrapFailure(diag, "glVertexAttribDivisor", t); }
        }
    }

    // -----------------------------------------------------------------------
    // Internal helper types and static utilities
    // -----------------------------------------------------------------------

    private static final class LutSnapshot {
        final int epoch;
        final short[] ids;

        LutSnapshot(int epoch, short[] ids) {
            this.epoch = epoch;
            this.ids = ids;
        }
    }

    private static final class Entry {
        final int vaoId;
        final int vboId;
        final WeakReference<Object> ownerRef;
        int vertexCount;
        boolean active = true;
        Entry lruPrev;
        Entry lruNext;

        Entry(int vaoId, int vboId, int vertexCount, Object owner) {
            this.vaoId = vaoId;
            this.vboId = vboId;
            this.vertexCount = vertexCount;
            this.ownerRef = owner != null ? new WeakReference<Object>(owner) : null;
        }
    }

    private static final class ShortBuilder {
        short[] data = new short[INITIAL_BUILDER_CAPACITY];
        int size;

        void appendFill(short value, int count) {
            if (count <= 0) {
                return;
            }
            if (count > MAX_VERTICES - size) {
                throw new IllegalStateException("mc_Entity accumulator overflow");
            }
            int needed = size + count;
            if (needed > data.length) {
                int cap = data.length;
                while (cap < needed) {
                    if (cap > Integer.MAX_VALUE / 2) {
                        cap = needed;
                        break;
                    }
                    cap <<= 1;
                }
                data = Arrays.copyOf(data, cap);
            }
            if (value == 0) {
                Arrays.fill(data, size, needed, (short) 0);
            } else {
                for (int i = size; i < needed; i++) {
                    data[i] = value;
                }
            }
            size = needed;
        }
    }

    /**
     * Minimal weak-keyed identity map backed by {@link System#identityHashCode}
     * and reference equality ({@code ==}) so external {@code equals}/{@code hashCode}
     * implementations are never invoked.
     */
    private static final class WeakIdentityMap<V> {
        private static final int INITIAL_CAPACITY = 16;
        private static final int MAX_CAPACITY = 1 << 30;

        private static final class Node<V> extends WeakReference<Object> {
            final int hash;
            V value;
            Node<V> next;

            Node(Object key, int hash, V value, ReferenceQueue<Object> queue, Node<V> next) {
                super(key, queue);
                this.hash = hash;
                this.value = value;
                this.next = next;
            }
        }

        private final ReferenceQueue<Object> queue = new ReferenceQueue<Object>();
        private Node<V>[] table = newTable(INITIAL_CAPACITY);
        private int size;

        @SuppressWarnings("unchecked")
        private static <V> Node<V>[] newTable(int capacity) {
            return (Node<V>[]) new Node<?>[capacity];
        }

        private static int spread(Object key) {
            int h = System.identityHashCode(key);
            return h ^ (h >>> 16);
        }

        V get(Object key) {
            int hash = spread(key);
            int idx = hash & (table.length - 1);
            for (Node<V> cur = table[idx]; cur != null; cur = cur.next) {
                if (cur.hash == hash && cur.get() == key) {
                    return cur.value;
                }
            }
            return null;
        }

        void put(Object key, V value) {
            int hash = spread(key);
            int idx = hash & (table.length - 1);
            for (Node<V> cur = table[idx]; cur != null; cur = cur.next) {
                if (cur.hash == hash && cur.get() == key) {
                    cur.value = value;
                    return;
                }
            }
            table[idx] = new Node<V>(key, hash, value, queue, table[idx]);
            size++;
            if (size > (table.length * 3) / 4 && table.length < MAX_CAPACITY) {
                resize();
            }
        }

        V remove(Object key) {
            int hash = spread(key);
            int idx = hash & (table.length - 1);
            Node<V> prev = null;
            Node<V> cur = table[idx];
            while (cur != null) {
                if (cur.hash == hash && cur.get() == key) {
                    if (prev == null) {
                        table[idx] = cur.next;
                    } else {
                        prev.next = cur.next;
                    }
                    V val = cur.value;
                    cur.value = null;
                    cur.next = null;
                    cur.clear();
                    size--;
                    return val;
                }
                prev = cur;
                cur = cur.next;
            }
            return null;
        }

        void expungeStale(List<V> evicted) {
            Reference<?> ref;
            while ((ref = queue.poll()) != null) {
                Node<?> dead = (Node<?>) ref;
                int idx = dead.hash & (table.length - 1);
                Node<V> prev = null;
                Node<V> cur = table[idx];
                while (cur != null) {
                    if (cur == dead) {
                        if (prev == null) {
                            table[idx] = cur.next;
                        } else {
                            prev.next = cur.next;
                        }
                        V val = cur.value;
                        cur.value = null;
                        cur.next = null;
                        size--;
                        if (evicted != null && val != null) {
                            evicted.add(val);
                        }
                        break;
                    }
                    prev = cur;
                    cur = cur.next;
                }
            }
        }

        void clear() {
            Arrays.fill(table, null);
            size = 0;
            while (queue.poll() != null) {
                // Drain already-enqueued references.
            }
        }

        int size() {
            return size;
        }

        boolean isEmpty() {
            return size == 0;
        }

        private void resize() {
            Node<V>[] old = table;
            int newCap = old.length << 1;
            Node<V>[] nextTable = newTable(newCap);
            int mask = newCap - 1;
            for (int i = 0; i < old.length; i++) {
                Node<V> cur = old[i];
                while (cur != null) {
                    Node<V> next = cur.next;
                    int idx = cur.hash & mask;
                    cur.next = nextTable[idx];
                    nextTable[idx] = cur;
                    cur = next;
                }
            }
            table = nextTable;
        }
    }

    private static Class<?> loadClassOptional(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static MethodHandle findStaticPair(
            MethodHandles.Lookup lookup,
            Class<?> primary,
            String primaryName,
            Class<?> fallback,
            String fallbackName,
            MethodType type) {
        if (primary != null) {
            MethodHandle mh = findStaticOptional(lookup, primary, primaryName, type);
            if (mh != null) {
                return mh;
            }
        }
        return fallback != null ? findStaticOptional(lookup, fallback, fallbackName, type) : null;
    }

    private static MethodHandle findStaticOptional(
            MethodHandles.Lookup lookup, Class<?> owner, String name, MethodType type) {
        if (owner == null) {
            return null;
        }
        try {
            return lookup.findStatic(owner, name, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
            return null;
        }
    }

    private static Throwable recordFailure(
            HostDiagRing diag, String site, Throwable primary, Throwable firstRestore, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        logWarn(diag, "MC_ENTITY_GL_FAILED", site + " failed: " + t);
        if (primary != null) {
            primary.addSuppressed(t);
            return firstRestore;
        }
        if (firstRestore != null) {
            firstRestore.addSuppressed(t);
            return firstRestore;
        }
        return t;
    }

    private static RuntimeException wrapFailure(HostDiagRing diag, String callName, Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        logWarn(diag, "MC_ENTITY_GL_FAILED", callName + " failed: " + t);
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        return new IllegalStateException(callName + " failed", t);
    }

    private static RuntimeException rethrowUnchecked(Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        return new IllegalStateException("Unexpected VanillaChunkEntityAttrib21 failure", t);
    }

    private static void logInfo(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.info(code, message);
        }
    }

    private static void logWarn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}
