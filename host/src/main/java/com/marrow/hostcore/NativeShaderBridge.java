package com.marrow.hostcore;

import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Objects;

/**
 * Bidirectional shader synchronization bridge between Java host render state
 * ({@link ShaderGbufferBridge}, {@link HostCoreRuntime}) and the native Marrow runtime
 * ({@link NativeBackend}).
 *
 * <p>Handles two complementary transfers with reusable scratch buffers (zero per-frame heap
 * allocation in steady state):
 * <ol>
 *   <li><b>Host -> Native ({@code MSFU}):</b> serializes
 *       {@link ShaderGbufferBridge#getUniforms()} via
 *       {@link ShaderFrameUniforms#serializeToLittleEndian(byte[], int)} ({@value #MSFU_BYTES} B)
 *       into reusable {@code byte[992]}, direct {@link ByteBuffer}, and aligned
 *       {@link OffHeapRegion} storage, deduplicating identical frames and forwarding changes
 *       only when {@link ShaderGbufferBridge#isEnabled()} is {@code true} (either through an
 *       optional zero-copy {@link MsfuSink} or via lowercase hex on
 *       {@link NativeBackend#setConfig(long, String, String)} with key
 *       {@value #CFG_SHADER_MSFU_HEX}).</li>
 *   <li><b>Native -> Host ({@code QUERY_SHADER_STATE}):</b> queries and parses the fixed
 *       {@value #SHADER_STATE_BYTES}-byte little-endian binary state record
 *       ({@code enabled: u8, flags: u8, shadow_res: u16, gbuffer_fbo: i32, shadow_fbo: i32,
 *       depthtex1: i32, stage_programs[27]: i32}) and calls
 *       {@link HostCoreRuntime#setGbufferShaderPrograms} only when active state, flags, FBO
 *       handles, shadow resolution, or stage program bindings change. Cleanly disables on
 *       {@code Off} or empty/unavailable queries.</li>
 * </ol>
 */
public final class NativeShaderBridge {

    // -----------------------------------------------------------------------
    // Wire constants
    // -----------------------------------------------------------------------

    /** Byte size of the serialized {@code "MSFU"} uniform snapshot (992 B). */
    public static final int MSFU_BYTES = ShaderFrameUniforms.SERIALIZED_BYTES;

    /** Lowercase hexadecimal character length representing one {@code MSFU} snapshot (1984 chars). */
    public static final int MSFU_HEX_CHARS = MSFU_BYTES * 2;

    /** Default {@code marrow_set_config} key used to stream hex-encoded {@code MSFU} snapshots. */
    public static final String CFG_SHADER_MSFU_HEX = "shader.msfu_hex";

    /**
     * Default {@code marrow_query} kind reading the 124-byte native shader state snapshot
     * (immediately following {@link HostCoreRuntime#QUERY_ABI_SCHEMA_HASH} = {@code 13}).
     */
    public static final long QUERY_SHADER_STATE = HostAbi.QUERY_SHADER_STATE;

    /** Number of {@code i32} stage program slots in {@link #QUERY_SHADER_STATE} (27). */
    public static final int SHADER_STATE_STAGE_COUNT = HostAbi.SHADER_STATE_STAGE_COUNT;

    /** Byte size of the {@link #QUERY_SHADER_STATE} header before {@code stage_programs[27]} (16 B). */
    public static final int SHADER_STATE_HEADER_BYTES = HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS;

    /** Total byte size of a valid {@link #QUERY_SHADER_STATE} payload (16 + 27 * 4 = 124 B). */
    public static final int SHADER_STATE_BYTES = HostAbi.SHADER_STATE_WIRE_BYTES;

    /** Byte offset of {@code enabled: u8} ({@code 0} = off, non-zero = enabled). */
    public static final int OFF_ENABLED = HostAbi.SHADER_STATE_OFF_ENABLED;

    /** Byte offset of {@code flags: u8} (semantic {@link HostAbi} {@code SHADER_STATE_FLAG_*} bitmask). */
    public static final int OFF_FLAGS = HostAbi.SHADER_STATE_OFF_FLAGS;

    /** Alias for {@link #OFF_FLAGS} retained for existing callers. */
    public static final int OFF_PAD = HostAbi.SHADER_STATE_OFF_FLAGS;

    /** Byte offset of {@code shadow_res: u16} (little-endian unsigned texel dimension). */
    public static final int OFF_SHADOW_RES = HostAbi.SHADER_STATE_OFF_SHADOW_RES;

    /** Byte offset of {@code gbuffer_fbo: i32} (little-endian OpenGL FBO name). */
    public static final int OFF_GBUFFER_FBO = HostAbi.SHADER_STATE_OFF_GBUFFER_FBO;

    /** Byte offset of {@code shadow_fbo: i32} (little-endian OpenGL FBO name). */
    public static final int OFF_SHADOW_FBO = HostAbi.SHADER_STATE_OFF_SHADOW_FBO;

    /** Byte offset of {@code depthtex1: i32} (little-endian OpenGL texture name). */
    public static final int OFF_DEPTHTEX1 = HostAbi.SHADER_STATE_OFF_DEPTHTEX1;

    /** Byte offset of {@code stage_programs[27]: i32} (little-endian OpenGL program names). */
    public static final int OFF_STAGE_PROGRAMS = HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS;

    /**
     * {@code ShaderStateWire.flags} bit 0: shadow pass is active (matches
     * {@code SHADER_STATE_FLAG_SHADOW = 1} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_SHADOW = HostAbi.SHADER_STATE_FLAG_SHADOW;

    /**
     * {@code ShaderStateWire.flags} bit 1: gbuffers passes are active (matches
     * {@code SHADER_STATE_FLAG_GBUFFERS = 2} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_GBUFFERS = HostAbi.SHADER_STATE_FLAG_GBUFFERS;

    /**
     * {@code ShaderStateWire.flags} bit 2: {@code depthtex0 -> depthtex1} snapshot requested
     * (matches {@code SHADER_STATE_FLAG_DEPTH_SNAPSHOT = 4} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_DEPTHTEX1 = HostAbi.SHADER_STATE_FLAG_DEPTH_SNAPSHOT;

    /** Alias for {@link #FLAG_DEPTHTEX1} matching {@link HostAbi#SHADER_STATE_FLAG_DEPTH_SNAPSHOT}. */
    public static final int FLAG_DEPTH_SNAPSHOT = HostAbi.SHADER_STATE_FLAG_DEPTH_SNAPSHOT;

    /**
     * {@code ShaderStateWire.flags} bit 3: active shaderpack suppresses vanilla clouds (matches
     * {@code SHADER_STATE_FLAG_SUPPRESS_CLOUDS = 8} in {@code packages/core/wire/lib.blood}).
     */
    public static final int FLAG_SUPPRESS_CLOUDS = HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS;

    private static final char[] HEX_LOWER = new char[] {
        '0', '1', '2', '3', '4', '5', '6', '7',
        '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
    };

    // -----------------------------------------------------------------------
    // Callback interfaces
    // -----------------------------------------------------------------------

    /**
     * Optional zero-copy destination for serialized 992-byte {@code MSFU} uniform snapshots.
     * When installed via {@link #setMsfuSink(MsfuSink)}, bypasses hex encoding and
     * {@link NativeBackend#setConfig(long, String, String)}.
     */
    @FunctionalInterface
    public interface MsfuSink {
        /**
         * Receives a 992-byte {@code MSFU} packet. {@code directView} is flipped to
         * {@code [0, length)} over the reusable direct buffer; {@code offHeapAddr} is the native
         * address of the aligned off-heap mirror or {@code 0L} when unavailable.
         *
         * @return {@code true} if the snapshot was accepted (updates deduplication state).
         */
        boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long offHeapAddr);
    }

    /** Receiver mirroring {@link HostCoreRuntime#setGbufferShaderPrograms}. */
    @FunctionalInterface
    public interface StateTarget {
        void apply(
                boolean enabled,
                int[] stagePrograms,
                int gbufferFbo,
                int shadowFbo,
                int shadowRes,
                int mainColorTex,
                int mainDepthTex,
                int depthTex1);
    }

    // -----------------------------------------------------------------------
    // Decoded QUERY_SHADER_STATE record (124 B)
    // -----------------------------------------------------------------------

    /**
     * Mutable container representing one decoded 124-byte {@link #QUERY_SHADER_STATE} payload.
     */
    public static final class ShaderState {
        private boolean enabled;
        private int flags;
        private int shadowRes;
        private int gbufferFbo;
        private int shadowFbo;
        private int depthTex1;
        private final int[] stagePrograms = new int[SHADER_STATE_STAGE_COUNT];

        /** Creates a zeroed (disabled) shader state container. */
        public ShaderState() {
        }

        public boolean enabled() {
            return enabled;
        }

        /** Returns the unsigned {@code ShaderStateWire.flags} byte ({@code 0..255}). */
        public int flags() {
            return flags;
        }

        /** Alias for {@link #flags()} retained for existing callers. */
        public int pad() {
            return flags;
        }

        public int shadowRes() {
            return shadowRes;
        }

        public int gbufferFbo() {
            return gbufferFbo;
        }

        public int shadowFbo() {
            return shadowFbo;
        }

        public int depthTex1() {
            return depthTex1;
        }

        /** Returns the program ID for {@code stage} ({@code 0..26}). */
        public int stageProgram(int stage) {
            if (stage < 0 || stage >= SHADER_STATE_STAGE_COUNT) {
                throw new IndexOutOfBoundsException("stage out of range: " + stage);
            }
            return stagePrograms[stage];
        }

        /** Returns a defensive copy of {@code stage_programs[27]}. */
        public int[] stageProgramsCopy() {
            return stagePrograms.clone();
        }

        /** Copies all 27 stage program IDs into {@code dst} (length {@code >= 27}). */
        public void copyStagePrograms(int[] dst) {
            if (dst == null || dst.length < SHADER_STATE_STAGE_COUNT) {
                throw new IllegalArgumentException("dst must have length >= " + SHADER_STATE_STAGE_COUNT);
            }
            System.arraycopy(stagePrograms, 0, dst, 0, SHADER_STATE_STAGE_COUNT);
        }

        /** Resets all fields to disabled/zero. */
        public void clear() {
            this.enabled = false;
            this.flags = 0;
            this.shadowRes = 0;
            this.gbufferFbo = 0;
            this.shadowFbo = 0;
            this.depthTex1 = 0;
            Arrays.fill(this.stagePrograms, 0);
        }

        /** Copies every field from {@code other} into this instance. */
        public void copyFrom(ShaderState other) {
            Objects.requireNonNull(other, "other");
            this.enabled = other.enabled;
            this.flags = other.flags;
            this.shadowRes = other.shadowRes;
            this.gbufferFbo = other.gbufferFbo;
            this.shadowFbo = other.shadowFbo;
            this.depthTex1 = other.depthTex1;
            System.arraycopy(other.stagePrograms, 0, this.stagePrograms, 0, SHADER_STATE_STAGE_COUNT);
        }

        /**
         * Returns {@code true} when semantic shader state matches {@code other}, including
         * {@code flags}.
         */
        public boolean sameAs(ShaderState other) {
            if (other == null) {
                return false;
            }
            if (this.enabled != other.enabled
                    || this.flags != other.flags
                    || this.shadowRes != other.shadowRes
                    || this.gbufferFbo != other.gbufferFbo
                    || this.shadowFbo != other.shadowFbo
                    || this.depthTex1 != other.depthTex1) {
                return false;
            }
            return Arrays.equals(this.stagePrograms, other.stagePrograms);
        }

        /** Parses a 124-byte {@link #QUERY_SHADER_STATE} buffer starting at offset 0. */
        public static ShaderState parse(byte[] raw) {
            return parse(raw, 0);
        }

        /** Parses a 124-byte {@link #QUERY_SHADER_STATE} buffer starting at {@code offset}. */
        public static ShaderState parse(byte[] raw, int offset) {
            if (raw == null) {
                throw new IllegalArgumentException("raw must not be null");
            }
            ShaderState out = new ShaderState();
            if (!parseInto(raw, offset, raw.length - offset, out)) {
                throw new IllegalArgumentException(
                        "Invalid QUERY_SHADER_STATE slice: offset=" + offset
                                + ", available=" + (raw.length - offset)
                                + ", required=" + SHADER_STATE_BYTES);
            }
            return out;
        }

        /**
         * Decodes {@code raw[offset .. offset + SHADER_STATE_BYTES)} into {@code dst} via
         * {@link HostAbi#unpackShaderState(byte[], int, int)}. Negative FBO/texture/program
         * handles are clamped to {@code 0}.
         *
         * @return {@code true} if the slice is valid and {@code dst} was populated.
         */
        public static boolean parseInto(byte[] raw, int offset, int length, ShaderState dst) {
            if (raw == null || dst == null || offset < 0 || length < HostAbi.SHADER_STATE_WIRE_BYTES
                    || offset > raw.length - HostAbi.SHADER_STATE_WIRE_BYTES
                    || length > raw.length - offset) {
                return false;
            }
            HostAbi.ShaderStateWire wire = HostAbi.unpackShaderState(
                    raw, offset, HostAbi.SHADER_STATE_WIRE_BYTES);
            if (wire == null) {
                return false;
            }
            dst.enabled = wire.isEnabled();
            dst.flags = wire.flags;
            dst.shadowRes = wire.shadowRes;
            dst.gbufferFbo = Math.max(0, wire.gbufferFbo);
            dst.shadowFbo = Math.max(0, wire.shadowFbo);
            dst.depthTex1 = Math.max(0, wire.depthtex1);
            for (int i = 0; i < HostAbi.SHADER_STATE_STAGE_COUNT; i++) {
                dst.stagePrograms[i] = Math.max(0, wire.stagePrograms[i]);
            }
            return true;
        }

        /**
         * Encodes a shader state record into a freshly allocated 124-byte array, inferring
         * {@link #FLAG_SHADOW}, {@link #FLAG_GBUFFERS}, and {@link #FLAG_DEPTHTEX1} from non-zero
         * handles when {@code enabled} is {@code true}. Use the 9-argument overload to encode an
         * explicit {@code flags} byte (for example composite-only mode with {@code flags == 8}).
         */
        public static byte[] encode(
                boolean enabled,
                int shadowRes,
                int gbufferFbo,
                int shadowFbo,
                int depthTex1,
                int[] stagePrograms) {
            int flags = 0;
            if (enabled) {
                if (shadowFbo > 0) {
                    flags |= FLAG_SHADOW;
                }
                if (gbufferFbo > 0) {
                    flags |= FLAG_GBUFFERS;
                }
                if (depthTex1 > 0) {
                    flags |= FLAG_DEPTHTEX1;
                }
            }
            byte[] out = new byte[SHADER_STATE_BYTES];
            encode(enabled, flags, shadowRes, gbufferFbo, shadowFbo, depthTex1, stagePrograms, out, 0);
            return out;
        }

        /**
         * Encodes a shader state record into {@code dst[offset .. offset + 124)} and returns
         * {@value #SHADER_STATE_BYTES}.
         */
        public static int encode(
                boolean enabled,
                int flags,
                int shadowRes,
                int gbufferFbo,
                int shadowFbo,
                int depthTex1,
                int[] stagePrograms,
                byte[] dst,
                int offset) {
            if (dst == null || offset < 0 || dst.length - offset < SHADER_STATE_BYTES) {
                throw new IllegalArgumentException(
                        "dst must have at least " + SHADER_STATE_BYTES + " bytes from offset " + offset);
            }
            if (shadowRes < 0 || shadowRes > 0xFFFF) {
                throw new IllegalArgumentException("shadowRes must fit in u16 [0, 65535]: " + shadowRes);
            }
            int[] stages = stagePrograms;
            if (stages != null && stages.length != HostAbi.SHADER_STATE_STAGE_COUNT) {
                stages = new int[HostAbi.SHADER_STATE_STAGE_COUNT];
                System.arraycopy(stagePrograms, 0, stages, 0,
                        Math.min(stagePrograms.length, HostAbi.SHADER_STATE_STAGE_COUNT));
            }
            int written = HostAbi.packShaderState(
                    enabled, flags, shadowRes, gbufferFbo, shadowFbo, depthTex1, stages, dst, offset);
            if (written != HostAbi.SHADER_STATE_WIRE_BYTES) {
                throw new IllegalStateException("Failed to pack QUERY_SHADER_STATE payload");
            }
            return written;
        }
    }

    // -----------------------------------------------------------------------
    // Instance state (reusable zero-alloc scratch buffers)
    // -----------------------------------------------------------------------

    private final HostDiagRing diag;

    private final byte[] scratchMsfu = new byte[MSFU_BYTES];
    private final byte[] lastSentMsfu = new byte[MSFU_BYTES];
    private final ByteBuffer directMsfu = ByteBuffer.allocateDirect(MSFU_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    private final char[] hexChars = new char[MSFU_HEX_CHARS];
    private final byte[] scratchQuery = new byte[SHADER_STATE_BYTES];

    private final ShaderState parsedState = new ShaderState();
    private final ShaderState appliedState = new ShaderState();
    private HostCoreRuntime activeRuntimeTarget;
    private int activeDepthSnapshotFbo;
    private boolean activeDepthSnapshotEnabled;
    private int appliedFlags;
    private int appliedDepthSnapshotFbo;
    private volatile boolean suppressVanillaClouds;
    private boolean appliedPipelineActive;
    private final StateTarget reusableRuntimeTarget = new StateTarget() {
        @Override public void apply(
                boolean enabled, int[] stagePrograms, int gbufferFbo, int shadowFbo,
                int shadowRes, int mc, int md, int depthTex1) {
            HostCoreRuntime rt = activeRuntimeTarget;
            if (rt != null) {
                rt.setGbufferShaderPrograms(
                        enabled, stagePrograms, gbufferFbo, shadowFbo, shadowRes,
                        mc, md, depthTex1,
                        (enabled && activeDepthSnapshotEnabled) ? activeDepthSnapshotFbo : 0);
            }
        }
    };

    private NativeBackend offHeapBackend;
    private OffHeapRegion offHeapMsfu;
    private OffHeapRegion offHeapQuery;

    private String configKey = CFG_SHADER_MSFU_HEX;
    private long queryKind = QUERY_SHADER_STATE;
    private boolean deduplicateUniforms = true;
    private MsfuSink msfuSink;

    private boolean hasLastSentMsfu;
    private boolean hasAppliedState;
    private long uniformPushCount;
    private long uniformSkipCount;
    private long uniformFailCount;
    private long stateQueryCount;
    private long stateApplyCount;

    /** Creates a bridge without a diagnostic ring. */
    public NativeShaderBridge() {
        this(null);
    }

    /** Creates a bridge recording transfer and framing warnings to {@code diag}. */
    public NativeShaderBridge(HostDiagRing diag) {
        this.diag = diag;
    }

    /** Sets the {@code setConfig} key used when sending hex-encoded {@code MSFU} packets. */
    public void setConfigKey(String configKey) {
        if (configKey == null || configKey.isEmpty()) {
            throw new IllegalArgumentException("configKey must not be null or empty");
        }
        this.configKey = configKey;
    }

    public String configKey() {
        return configKey;
    }

    /** Sets the {@code marrow_query} kind used to fetch shader state (default {@value #QUERY_SHADER_STATE}). */
    public void setQueryKind(long queryKind) {
        if (queryKind <= 0L) {
            throw new IllegalArgumentException("queryKind must be positive: " + queryKind);
        }
        this.queryKind = queryKind;
    }

    public long queryKind() {
        return queryKind;
    }

    /** Controls whether identical consecutive 992-byte {@code MSFU} snapshots are skipped (default {@code true}). */
    public void setDeduplicateUniforms(boolean deduplicateUniforms) {
        this.deduplicateUniforms = deduplicateUniforms;
    }

    public boolean isDeduplicateUniforms() {
        return deduplicateUniforms;
    }

    /** Installs an optional zero-copy {@link MsfuSink}, or {@code null} to use {@code setConfig} hex. */
    public void setMsfuSink(MsfuSink msfuSink) {
        this.msfuSink = msfuSink;
    }

    /** Forces the next enabled {@link #pushUniforms} call to transmit even if bytes are unchanged. */
    public void invalidateUniformCache() {
        this.hasLastSentMsfu = false;
    }

    /** Clears the cached shader state so the next {@link #syncShaderState} re-evaluates cleanly. */
    public void invalidateStateCache() {
        this.hasAppliedState = false;
        this.appliedState.clear();
        this.appliedFlags = 0;
        this.appliedDepthSnapshotFbo = 0;
        this.suppressVanillaClouds = false;
        this.appliedPipelineActive = false;
    }

    /** Resets cached state, cached uniform snapshot, and off-heap scratch bindings (preserves config). */
    public void reset() {
        invalidateUniformCache();
        invalidateStateCache();
        this.offHeapBackend = null;
        this.offHeapMsfu = null;
        this.offHeapQuery = null;
    }

    /**
     * Synchronizes native shader state into {@code runtime} and, if shaders remain enabled,
     * uploads the latest 992-byte {@code MSFU} uniform snapshot.
     *
     * @return {@code true} if shader state changed or uniforms were transmitted.
     */
    public boolean syncFrame(HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        boolean stateChanged = syncShaderState(runtime);
        boolean pushed = pushUniforms(runtime);
        return stateChanged || pushed;
    }

    /**
     * Packs {@code runtime.gbufferBridge().getUniforms()} into the reusable 992-byte {@code MSFU}
     * buffers and transfers it to {@code runtime.backend()} only when enabled.
     */
    public boolean pushUniforms(HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        return pushUniforms(runtime.gbufferBridge(), runtime.backend());
    }

    /**
     * Packs {@code bridge.getUniforms()} into the reusable 992-byte {@code MSFU} buffers and
     * transfers it to {@link #setMsfuSink} (if configured) or {@code backend.setConfig} (hex).
     *
     * <p>Immediately returns {@code false} without serializing when {@code bridge == null} or
     * {@code !bridge.isEnabled()}. When {@link #isDeduplicateUniforms()} is {@code true} and the
     * packed bytes match the previous successfully transmitted packet, skips transmission with
     * zero heap allocation and returns {@code false}.
     *
     * @return {@code true} when a packet was transmitted and accepted.
     */
    public boolean pushUniforms(ShaderGbufferBridge bridge, NativeBackend backend) {
        if (bridge == null || !bridge.isEnabled() || (hasAppliedState && !appliedPipelineActive)) {
            return false;
        }
        MsfuSink sink = this.msfuSink;
        if (sink == null && (backend == null || !backend.isBound())) {
            return false;
        }

        bridge.getUniforms().serializeToLittleEndian(scratchMsfu, 0);
        if (deduplicateUniforms && hasLastSentMsfu && Arrays.equals(scratchMsfu, lastSentMsfu)) {
            uniformSkipCount++;
            return false;
        }

        directMsfu.clear();
        directMsfu.put(scratchMsfu, 0, MSFU_BYTES);
        directMsfu.flip();

        long offHeapAddr = 0L;
        if (backend != null && backend.isBound()) {
            ensureOffHeapBuffers(backend);
            if (offHeapMsfu != null && offHeapMsfu.address() != 0L && offHeapMsfu.byteSize() >= MSFU_BYTES) {
                offHeapMsfu.putBytes(0L, scratchMsfu, 0, MSFU_BYTES);
                backend.releaseFence();
                offHeapAddr = offHeapMsfu.address();
            }
        }

        boolean accepted;
        if (sink != null) {
            try {
                accepted = sink.writeMsfu(scratchMsfu, 0, MSFU_BYTES, directMsfu, offHeapAddr);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                uniformFailCount++;
                logWarn(diag, "SHADER_MSFU_SINK_FAILED", "MSFU sink write failed: " + t);
                return false;
            }
        } else {
            encodeHex(scratchMsfu, 0, MSFU_BYTES, hexChars, 0);
            int rc = backend.setConfig(0L, configKey, new String(hexChars));
            accepted = rc >= 0;
            if (!accepted) {
                uniformFailCount++;
                logWarn(diag, "SHADER_MSFU_SEND_FAILED",
                        "setConfig('" + configKey + "') rejected MSFU packet rc=" + rc);
                return false;
            }
        }

        if (accepted) {
            System.arraycopy(scratchMsfu, 0, lastSentMsfu, 0, MSFU_BYTES);
            hasLastSentMsfu = true;
            uniformPushCount++;
        } else {
            uniformFailCount++;
        }
        return accepted;
    }

    /**
     * Queries {@link #queryKind()} from {@code runtime.backend()} and synchronizes
     * {@link HostCoreRuntime#setGbufferShaderPrograms} when shader state changes.
     *
     * @return {@code true} if {@code setGbufferShaderPrograms} was invoked.
     */
    public boolean syncShaderState(final HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        int mainColorTex = 0;
        int mainDepthTex = 0;
        OffHeapRegion hf = runtime.hostFrame();
        if (hf != null && hf.address() != 0L) {
            mainColorTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_COLOR_TEX));
            mainDepthTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_DEPTH_TEX));
        }
        int depthSnapshotFbo = readDepthSnapshotFbo(hf);
        boolean fallbackEnabled = runtime.gbufferBridge().isEnabled();
        activeRuntimeTarget = runtime;
        activeDepthSnapshotFbo = depthSnapshotFbo;
        try {
            return syncFromBackend(
                    runtime.backend(), runtime, reusableRuntimeTarget,
                    mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled);
        } finally {
            activeRuntimeTarget = null;
            activeDepthSnapshotFbo = 0;
            activeDepthSnapshotEnabled = false;
        }
    }

    /**
     * Queries {@link #queryKind()} from {@code backend} using the reusable aligned off-heap buffer
     * and invokes {@code target} only when state changes.
     *
     * @return {@code true} if {@code target.apply} was invoked.
     */
    public boolean syncShaderState(
            NativeBackend backend, StateTarget target, int mainColorTex, int mainDepthTex) {
        Objects.requireNonNull(target, "target");
        return syncFromBackend(backend, null, target, mainColorTex, mainDepthTex, 0, false);
    }

    /**
     * Parses a pre-fetched {@link #QUERY_SHADER_STATE} byte array and applies changes to
     * {@code runtime.setGbufferShaderPrograms}. A {@code null} or empty array disables cleanly.
     */
    public boolean syncShaderState(byte[] rawResponse, final HostCoreRuntime runtime) {
        if (runtime == null) {
            return false;
        }
        int mainColorTex = 0;
        int mainDepthTex = 0;
        OffHeapRegion hf = runtime.hostFrame();
        if (hf != null && hf.address() != 0L) {
            mainColorTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_COLOR_TEX));
            mainDepthTex = Math.max(0, hf.getInt(HostAbi.HF_MAIN_DEPTH_TEX));
        }
        int depthSnapshotFbo = readDepthSnapshotFbo(hf);
        boolean fallbackEnabled = runtime.gbufferBridge().isEnabled();
        activeRuntimeTarget = runtime;
        activeDepthSnapshotFbo = depthSnapshotFbo;
        try {
            return applyRawBytes(rawResponse, rawResponse != null ? rawResponse.length : 0,
                    reusableRuntimeTarget, mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled);
        } finally {
            activeRuntimeTarget = null;
            activeDepthSnapshotFbo = 0;
            activeDepthSnapshotEnabled = false;
        }
    }

    /**
     * Parses a pre-fetched {@link #QUERY_SHADER_STATE} byte array and applies changes to
     * {@code target}. A {@code null} or empty array disables cleanly.
     */
    public boolean syncShaderState(
            byte[] rawResponse, StateTarget target, int mainColorTex, int mainDepthTex) {
        Objects.requireNonNull(target, "target");
        return applyRawBytes(rawResponse, rawResponse != null ? rawResponse.length : 0,
                target, mainColorTex, mainDepthTex, 0, false);
    }

    private static int readDepthSnapshotFbo(OffHeapRegion hf) {
        if (hf != null && hf.address() != 0L && hf.byteSize() >= HostAbi.HF_DEPTHTEX1_FBO + 4L) {
            return Math.max(0, hf.getInt(HostAbi.HF_DEPTHTEX1_FBO));
        }
        return 0;
    }

    private boolean syncFromBackend(
            NativeBackend backend,
            HostCoreRuntime runtimeFallback,
            StateTarget target,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled) {
        if (backend == null || !backend.isBound()) {
            return applyDisabled(target, fallbackEnabled);
        }
        ensureOffHeapBuffers(backend);
        if (offHeapQuery != null && offHeapQuery.address() != 0L
                && offHeapQuery.byteSize() >= HostAbi.SHADER_STATE_WIRE_BYTES) {
            stateQueryCount++;
            long got = backend.query(queryKind, 0L, offHeapQuery.address(), HostAbi.SHADER_STATE_WIRE_BYTES);
            if (got <= 0L) {
                return applyDisabled(target, fallbackEnabled);
            }
            if (got != HostAbi.SHADER_STATE_WIRE_BYTES) {
                logWarn(diag, "SHADER_STATE_BAD_LENGTH",
                        "QUERY_SHADER_STATE returned " + got + " bytes (expected "
                                + HostAbi.SHADER_STATE_WIRE_BYTES + ")");
                return applyDisabled(target, fallbackEnabled);
            }
            backend.acquireFence();
            offHeapQuery.getBytes(0L, scratchQuery, 0, HostAbi.SHADER_STATE_WIRE_BYTES);
            return applyParsedSlice(scratchQuery, 0, HostAbi.SHADER_STATE_WIRE_BYTES,
                    target, mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled);
        }
        if (runtimeFallback != null) {
            stateQueryCount++;
            byte[] raw = runtimeFallback.queryBytes(queryKind, 0L);
            return applyRawBytes(raw, raw != null ? raw.length : 0,
                    target, mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled);
        }
        return applyDisabled(target, fallbackEnabled);
    }

    private boolean applyRawBytes(
            byte[] raw,
            int length,
            StateTarget target,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled) {
        if (raw == null || length <= 0) {
            return applyDisabled(target, fallbackEnabled);
        }
        if (length != HostAbi.SHADER_STATE_WIRE_BYTES) {
            logWarn(diag, "SHADER_STATE_BAD_LENGTH",
                    "QUERY_SHADER_STATE payload length " + length + " (expected "
                            + HostAbi.SHADER_STATE_WIRE_BYTES + ")");
            return applyDisabled(target, fallbackEnabled);
        }
        return applyParsedSlice(
                raw, 0, length, target, mainColorTex, mainDepthTex, depthSnapshotFbo, fallbackEnabled);
    }

    private boolean applyParsedSlice(
            byte[] raw,
            int offset,
            int length,
            StateTarget target,
            int mainColorTex,
            int mainDepthTex,
            int depthSnapshotFbo,
            boolean fallbackEnabled) {
        if (!ShaderState.parseInto(raw, offset, length, parsedState)) {
            return applyDisabled(target, fallbackEnabled);
        }
        if (!parsedState.enabled) {
            return applyDisabled(target, fallbackEnabled);
        }
        int rawFlags = parsedState.flags & 0xFF;
        boolean nextSuppressClouds = (rawFlags & FLAG_SUPPRESS_CLOUDS) != 0;
        boolean wantShadow = (rawFlags & FLAG_SHADOW) != 0 && parsedState.shadowFbo > 0;
        boolean wantGbuffers = (rawFlags & FLAG_GBUFFERS) != 0 && parsedState.gbufferFbo > 0;
        boolean wantDepthSnapshot = (rawFlags & FLAG_DEPTH_SNAPSHOT) != 0;
        if (!wantShadow && !wantGbuffers) {
            // Composite-only or unallocated geometry pipeline: retain suppressVanillaClouds and
            // appliedFlags while disabling ShaderGbufferBridge overrides and MSFU geometry uploads.
            boolean wasPipeline = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
            appliedState.copyFrom(parsedState);
            appliedFlags = rawFlags;
            suppressVanillaClouds = nextSuppressClouds;
            appliedPipelineActive = false;
            appliedDepthSnapshotFbo = 0;
            activeDepthSnapshotEnabled = false;
            hasAppliedState = true;
            if (!wasPipeline) {
                return false;
            }
            hasLastSentMsfu = false;
            stateApplyCount++;
            target.apply(false, null, 0, 0, 0, 0, 0, 0);
            return true;
        }
        int resolvedDepthSnapshotFbo = wantDepthSnapshot ? Math.max(0, depthSnapshotFbo) : 0;
        if (hasAppliedState && appliedPipelineActive && appliedState.enabled
                && appliedState.sameAs(parsedState)
                && appliedDepthSnapshotFbo == resolvedDepthSnapshotFbo) {
            return false;
        }
        boolean wasPipeline = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
        if (!wasPipeline) {
            // Re-enabling shaders must re-upload the MSFU packet even if uniforms match an earlier run.
            hasLastSentMsfu = false;
        }
        appliedState.copyFrom(parsedState);
        appliedFlags = rawFlags;
        suppressVanillaClouds = nextSuppressClouds;
        appliedPipelineActive = true;
        appliedDepthSnapshotFbo = resolvedDepthSnapshotFbo;
        activeDepthSnapshotEnabled = wantDepthSnapshot;
        hasAppliedState = true;
        stateApplyCount++;
        target.apply(
                true,
                filterStagePrograms(appliedState, wantShadow, wantGbuffers),
                wantGbuffers ? appliedState.gbufferFbo : 0,
                wantShadow ? appliedState.shadowFbo : 0,
                appliedState.shadowRes,
                Math.max(0, mainColorTex),
                Math.max(0, mainDepthTex),
                wantDepthSnapshot ? appliedState.depthTex1 : 0);
        return true;
    }

    private static int[] filterStagePrograms(ShaderState state, boolean wantShadow, boolean wantGbuffers) {
        int[] filtered = new int[SHADER_STATE_STAGE_COUNT];
        for (int i = 0; i < SHADER_STATE_STAGE_COUNT; i++) {
            int prog = state.stagePrograms[i];
            if (prog <= 0) {
                continue;
            }
            if ((wantShadow && ShaderGbufferBridge.isShadowStage(i))
                    || (wantGbuffers && ShaderGbufferBridge.isGbufferStage(i))) {
                filtered[i] = prog;
            }
        }
        return filtered;
    }

    private boolean applyDisabled(StateTarget target, boolean fallbackEnabled) {
        boolean currentlyEnabled = (hasAppliedState && appliedPipelineActive) || fallbackEnabled;
        appliedState.clear();
        appliedFlags = 0;
        appliedDepthSnapshotFbo = 0;
        activeDepthSnapshotEnabled = false;
        suppressVanillaClouds = false;
        appliedPipelineActive = false;
        hasAppliedState = true;
        if (!currentlyEnabled) {
            return false;
        }
        hasLastSentMsfu = false;
        stateApplyCount++;
        target.apply(false, null, 0, 0, 0, 0, 0, 0);
        return true;
    }

    private void ensureOffHeapBuffers(NativeBackend backend) {
        if (offHeapBackend == backend) {
            return;
        }
        offHeapBackend = backend;
        offHeapMsfu = null;
        offHeapQuery = null;
        try {
            offHeapMsfu = backend.allocAligned(MSFU_BYTES, HostAbi.ALIGNMENT);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "SHADER_MSFU_ALLOC_FAILED", "Off-heap MSFU buffer allocation failed: " + t);
        }
        try {
            offHeapQuery = backend.allocAligned(SHADER_STATE_BYTES, HostAbi.ALIGNMENT);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logWarn(diag, "SHADER_STATE_ALLOC_FAILED", "Off-heap query buffer allocation failed: " + t);
        }
    }

    // -----------------------------------------------------------------------
    // Inspection & counters
    // -----------------------------------------------------------------------

    public long uniformPushCount() {
        return uniformPushCount;
    }

    public long uniformSkipCount() {
        return uniformSkipCount;
    }

    public long uniformFailCount() {
        return uniformFailCount;
    }

    public long stateQueryCount() {
        return stateQueryCount;
    }

    public long stateApplyCount() {
        return stateApplyCount;
    }

    public boolean hasAppliedState() {
        return hasAppliedState;
    }

    public boolean isShaderEnabled() {
        return hasAppliedState && appliedState.enabled;
    }

    /** Returns the applied {@code ShaderStateWire.flags} byte, or {@code 0} when disabled or invalid. */
    public int appliedFlags() {
        return isShaderEnabled() ? appliedFlags : 0;
    }

    /**
     * Returns {@code true} when shaders are enabled and {@link #FLAG_SUPPRESS_CLOUDS} is set,
     * including in composite-only mode when neither shadow nor gbuffers is active.
     */
    public boolean isSuppressVanillaClouds() {
        return suppressVanillaClouds;
    }

    /** Alias for {@link #isSuppressVanillaClouds()}. */
    public boolean shouldSuppressVanillaClouds() {
        return suppressVanillaClouds;
    }

    /** Returns {@code true} when shaders are enabled, {@link #FLAG_SHADOW} is set, and {@code shadowFbo > 0}. */
    public boolean isShadowPassActive() {
        return appliedPipelineActive
                && (appliedFlags & FLAG_SHADOW) != 0
                && appliedState.shadowFbo > 0;
    }

    /** Alias for {@link #isShadowPassActive()}. */
    public boolean isShadowActive() {
        return isShadowPassActive();
    }

    /** Returns {@code true} when shaders are enabled, {@link #FLAG_GBUFFERS} is set, and {@code gbufferFbo > 0}. */
    public boolean isGbuffersActive() {
        return appliedPipelineActive
                && (appliedFlags & FLAG_GBUFFERS) != 0
                && appliedState.gbufferFbo > 0;
    }

    /** Alias for {@link #isGbuffersActive()}. */
    public boolean isGbufferActive() {
        return isGbuffersActive();
    }

    /** Copies the last applied shader state into {@code dst}; returns {@code false} if none yet. */
    public boolean lastState(ShaderState dst) {
        Objects.requireNonNull(dst, "dst");
        if (!hasAppliedState) {
            dst.clear();
            return false;
        }
        dst.copyFrom(appliedState);
        return true;
    }

    /** Returns a read-only view of the reusable 992-byte direct {@code MSFU} buffer. */
    public ByteBuffer directMsfuBuffer() {
        return directMsfu.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Copies the most recently accepted 992-byte {@code MSFU} packet into {@code dst}. */
    public boolean copyLastMsfu(byte[] dst, int offset) {
        if (dst == null || offset < 0 || dst.length - offset < MSFU_BYTES) {
            throw new IllegalArgumentException(
                    "dst must have at least " + MSFU_BYTES + " bytes from offset " + offset);
        }
        if (!hasLastSentMsfu) {
            return false;
        }
        System.arraycopy(lastSentMsfu, 0, dst, offset, MSFU_BYTES);
        return true;
    }

    // -----------------------------------------------------------------------
    // Hex helpers
    // -----------------------------------------------------------------------

    /** Encodes {@code src[srcOff .. srcOff + len)} as lowercase ASCII hex into {@code dst}. */
    public static void encodeHex(byte[] src, int srcOff, int len, char[] dst, int dstOff) {
        if (src == null || dst == null || srcOff < 0 || dstOff < 0 || len < 0
                || srcOff > src.length - len || dstOff > dst.length - len * 2) {
            throw new IllegalArgumentException("Hex encode slice out of bounds");
        }
        for (int i = 0; i < len; i++) {
            int b = src[srcOff + i] & 0xFF;
            dst[dstOff + i * 2] = HEX_LOWER[b >>> 4];
            dst[dstOff + i * 2 + 1] = HEX_LOWER[b & 0x0F];
        }
    }

    /** Encodes {@code src[srcOff .. srcOff + len)} as a lowercase hexadecimal {@link String}. */
    public static String toHex(byte[] src, int srcOff, int len) {
        char[] out = new char[len * 2];
        encodeHex(src, srcOff, len, out, 0);
        return new String(out);
    }

    /** Strictly decodes an even-length ASCII hexadecimal string into raw bytes. */
    public static byte[] decodeHex(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Hex string must be non-null with even length");
        }
        int n = hex.length() >>> 1;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            int hi = hexNibble(hex.charAt(i * 2));
            int lo = hexNibble(hex.charAt(i * 2 + 1));
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("Invalid hex digit at index " + (i * 2));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static int hexNibble(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return 10 + (c - 'a');
        }
        if (c >= 'A' && c <= 'F') {
            return 10 + (c - 'A');
        }
        return -1;
    }

    private static void logWarn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}
