package com.marrow.hostcore;

import com.marrow.hostcore.ShaderGbufferBridge.GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.Lwjgl2GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.Lwjgl3GlCallbacks;
import com.marrow.hostcore.ShaderGbufferBridge.ManagedGlStateSync;
import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.WrongMethodTypeException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Objects;

/**
 * Standalone real-time sun/moon shadow map pass orchestrator built directly on top of
 * {@link ShaderGbufferBridge} with zero dependency on external shader or mod loaders.
 *
 * <p>Provides four cohesive primitives:
 * <ul>
 *   <li>{@link ShadowTarget}: manages square {@code shadowtex0}, pre-translucent
 *       {@code shadowtex1}, {@code shadowcolor0}, {@code shadowcolor1}, hardware PCF compare
 *       parameters, white border clamp, safe recreation on resolution change (including custom
 *       sizes such as {@code 840}), and idempotent {@link ShadowTarget#destroy(ShadowGl)}.</li>
 *   <li>{@link ShadowCamera}: computes sun-space (day, {@code sunAngle} in {@code [0.0, 0.5)}) or
 *       moon-space (night, {@code sunAngle} in {@code [0.5, 1.0)}) orthographic matrices with
 *       {@code shadowIntervalSize} texel snapping via
 *       {@link ShaderFrameUniforms#computeShadowMatrices}, extracts normalized 6-plane
 *       orthographic frustums ({@code [6][4]}), and performs fast world-space AABB culling for
 *       chunks ({@code shadowDistance}) and entities ({@code shadowEntityRenderDistance}).</li>
 *   <li>{@link #executeShadowPass}: exception-safe shadow pass execution with immediate
 *       zero-allocation bypass when disabled or unconfigured, full GL state save/restore inside
 *       {@code finally}, ordered {@code SOLID -> CUTOUT -> ENTITIES -> copy(shadowtex0->shadowtex1)
 *       -> WATER} transitions, polygon-offset acne bias, and configurable frame interval.</li>
 *   <li>{@link ChunkDrawFactory}: reflective {@link MethodHandle} chunk-draw bindings resolved
 *       exclusively through {@link SymbolTable} for Minecraft {@code 1.7.10}, {@code 1.21.1},
 *       and {@code 26.1.2} (zero hardcoded obfuscated names, zero compile-time LWJGL or JOML
 *       imports).</li>
 * </ul>
 *
 * <p>All instance methods are single-threaded and must be called on the active OpenGL context
 * thread.
 */
public final class ShaderShadowPassDriver {

    // -----------------------------------------------------------------------
    // OpenGL constants (zero compile-time org.lwjgl.* dependency)
    // -----------------------------------------------------------------------

    public static final int GL_NONE = ShaderGbufferBridge.GL_NONE;
    public static final int GL_FALSE = 0;
    public static final int GL_TRUE = 1;
    public static final int GL_DEPTH_BUFFER_BIT = ShaderGbufferBridge.GL_DEPTH_BUFFER_BIT;
    public static final int GL_COLOR_BUFFER_BIT = 0x4000;
    public static final int GL_LEQUAL = 0x0203;
    public static final int GL_FRONT = 0x0404;
    public static final int GL_BACK = 0x0405;
    public static final int GL_CULL_FACE = 0x0B44;
    public static final int GL_CULL_FACE_MODE = 0x0B45;
    public static final int GL_DEPTH_TEST = 0x0B71;
    public static final int GL_DEPTH_WRITEMASK = 0x0B72;
    public static final int GL_DEPTH_CLEAR_VALUE = 0x0B73;
    public static final int GL_DEPTH_FUNC = 0x0B74;
    public static final int GL_VIEWPORT = ShaderGbufferBridge.GL_VIEWPORT;
    public static final int GL_BLEND = 0x0BE2;
    public static final int GL_SCISSOR_TEST = 0x0C11;
    public static final int GL_COLOR_CLEAR_VALUE = 0x0C22;
    public static final int GL_COLOR_WRITEMASK = 0x0C23;
    public static final int GL_TEXTURE_2D = ShaderGbufferBridge.GL_TEXTURE_2D;
    public static final int GL_TEXTURE_BORDER_COLOR = 0x1004;
    public static final int GL_UNSIGNED_BYTE = 0x1401;
    public static final int GL_UNSIGNED_INT = 0x1405;
    public static final int GL_FLOAT = 0x1406;
    public static final int GL_DEPTH_COMPONENT = 0x1902;
    public static final int GL_RGBA = 0x1908;
    public static final int GL_NEAREST = ShaderGbufferBridge.GL_NEAREST;
    public static final int GL_LINEAR = 0x2601;
    public static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    public static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    public static final int GL_TEXTURE_WRAP_S = 0x2802;
    public static final int GL_TEXTURE_WRAP_T = 0x2803;
    public static final int GL_POLYGON_OFFSET_UNITS = 0x2A00;
    public static final int GL_POLYGON_OFFSET_FILL = 0x8037;
    public static final int GL_POLYGON_OFFSET_FACTOR = 0x8038;
    public static final int GL_RGBA8 = 0x8058;
    public static final int GL_TEXTURE_BINDING_2D = 0x8069;
    public static final int GL_CLAMP_TO_BORDER = 0x812D;
    public static final int GL_DEPTH_COMPONENT24 = 0x81A6;
    public static final int GL_MAX_VIEWPORTS = 0x825B;
    public static final int GL_TEXTURE0 = ShaderGbufferBridge.GL_TEXTURE0;
    public static final int GL_ACTIVE_TEXTURE = 0x84E0;
    public static final int GL_MAX_DRAW_BUFFERS = ShaderGbufferBridge.GL_MAX_DRAW_BUFFERS;
    public static final int GL_TEXTURE_COMPARE_MODE = 0x884C;
    public static final int GL_TEXTURE_COMPARE_FUNC = 0x884D;
    public static final int GL_COMPARE_REF_TO_TEXTURE = 0x884E;
    public static final int GL_CURRENT_PROGRAM = ShaderGbufferBridge.GL_CURRENT_PROGRAM;
    public static final int GL_FRAMEBUFFER_BINDING = ShaderGbufferBridge.GL_FRAMEBUFFER_BINDING;
    public static final int GL_DRAW_FRAMEBUFFER_BINDING = ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER_BINDING;
    public static final int GL_READ_FRAMEBUFFER = ShaderGbufferBridge.GL_READ_FRAMEBUFFER;
    public static final int GL_DRAW_FRAMEBUFFER = ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER;
    public static final int GL_READ_FRAMEBUFFER_BINDING = ShaderGbufferBridge.GL_READ_FRAMEBUFFER_BINDING;
    public static final int GL_DEPTH_COMPONENT32F = 0x8CAC;
    public static final int GL_FRAMEBUFFER_COMPLETE = 0x8CD5;
    public static final int GL_COLOR_ATTACHMENT0 = ShaderGbufferBridge.GL_COLOR_ATTACHMENT0;
    public static final int GL_COLOR_ATTACHMENT1 = ShaderGbufferBridge.GL_COLOR_ATTACHMENT0 + 1;
    public static final int GL_DEPTH_ATTACHMENT = 0x8D00;
    public static final int GL_FRAMEBUFFER = ShaderGbufferBridge.GL_FRAMEBUFFER;

    // -----------------------------------------------------------------------
    // Shadow pass defaults
    // -----------------------------------------------------------------------

    /** Custom shadow map resolution commonly requested by lightweight shader packs (for example 840x840). */
    public static final int SHADOW_RES_840 = 840;
    /** Standard 1024x1024 shadow map resolution. */
    public static final int SHADOW_RES_1024 = ShaderGbufferBridge.SHADOW_RES_1024;
    /** Standard 2048x2048 shadow map resolution. */
    public static final int SHADOW_RES_2048 = ShaderGbufferBridge.SHADOW_RES_2048;
    /** High 4096x4096 shadow map resolution. */
    public static final int SHADOW_RES_4096 = ShaderGbufferBridge.SHADOW_RES_4096;
    /** Minimum valid square shadow map dimension in texels. */
    public static final int MIN_SHADOW_RESOLUTION = 1;
    /** Maximum valid square shadow map dimension in texels. */
    public static final int MAX_SHADOW_RESOLUTION = ShaderGbufferBridge.MAX_SHADOW_RESOLUTION;
    /** Default {@code glPolygonOffset} slope-scale factor to reduce shadow acne. */
    public static final float DEFAULT_POLYGON_OFFSET_FACTOR = 2.0f;
    /** Default {@code glPolygonOffset} constant depth units to reduce shadow acne. */
    public static final float DEFAULT_POLYGON_OFFSET_UNITS = 4.0f;
    /** Default shadow update cadence ({@code 1} = every frame). */
    public static final int DEFAULT_SHADOW_PASS_INTERVAL = 1;
    /** Upper bound accepted by {@link #setShadowPassInterval(int)}. */
    public static final int MAX_SHADOW_PASS_INTERVAL = 60;
    /** Number of shadow color attachments ({@code shadowcolor0}, {@code shadowcolor1}). */
    public static final int SHADOW_COLOR_COUNT = 2;

    private static final float[] DEPTH_BORDER_WHITE = new float[] { 1.0f, 1.0f, 1.0f, 1.0f };
    private static final float[] COLOR_BORDER_CLEAR = new float[] { 1.0f, 1.0f, 1.0f, 0.0f };
    private static final int[] SHADOW_COLOR_DRAW_BUFFERS = new int[] {
        GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1
    };
    private static final int[] NONE_DRAW_BUFFERS = new int[] { GL_NONE };
    private static final int MAX_INDEXED_BLEND_BUFFERS = 64;
    private static final int INITIAL_INDEXED_VIEWPORTS = 16;
    private static final int MAX_INDEXED_VIEWPORTS = 64;

    // -----------------------------------------------------------------------
    // Driver instance state
    // -----------------------------------------------------------------------

    private final HostDiagRing diag;
    private final ShadowTarget target;
    private final ShadowCamera camera;

    private int externalShadowFbo;
    private int externalDepthCopyFbo;
    private int externalResolution;
    private boolean useExternalTarget;
    private boolean hasColorAttachments = true;

    private float sunPathRotationDeg;
    private float shadowDistance = ShaderGbufferBridge.DEFAULT_SHADOW_DISTANCE;
    private float shadowEntityRenderDistance = ShaderGbufferBridge.DEFAULT_SHADOW_DISTANCE;
    private float shadowIntervalSize = ShaderGbufferBridge.DEFAULT_SHADOW_INTERVAL_SIZE;
    private boolean shadowConfigExplicit;

    private float polygonOffsetFactor = DEFAULT_POLYGON_OFFSET_FACTOR;
    private float polygonOffsetUnits = DEFAULT_POLYGON_OFFSET_UNITS;
    private boolean polygonOffsetEnabled = true;
    private boolean cullingEnabled;
    private int cullFaceMode = GL_BACK;

    private int shadowPassInterval = DEFAULT_SHADOW_PASS_INTERVAL;
    private long intervalCounter;
    private long completedPasses;
    private long skippedPasses;
    private long shadowTex1CopyCount;
    private boolean inShadowPass;
    private boolean fastHostStateRestore;
    private ShadowGl cachedLimitsGl;
    private int cachedMaxViewports = -1;
    private int cachedMaxDrawBuffers = -1;

    // Reusable per-pass saved GL state scratch (zero per-frame heap allocation).
    private final int[] savedViewport = new int[4];
    private final boolean[] savedColorMask = new boolean[4];
    private final float[] savedClearColor = new float[4];
    private boolean[] savedIndexedBlend = new boolean[ShaderGbufferBridge.MAX_DRAW_BUFFERS];
    private boolean[] savedIndexedScissor = new boolean[INITIAL_INDEXED_VIEWPORTS];

    /** Creates a shadow pass driver without a diagnostic ring. */
    public ShaderShadowPassDriver() {
        this(null);
    }

    /** Creates a shadow pass driver that records warnings and binding notices to {@code diag}. */
    public ShaderShadowPassDriver(HostDiagRing diag) {
        this.diag = diag;
        this.target = new ShadowTarget(diag);
        this.camera = new ShadowCamera();
    }

    /** Returns the managed {@link ShadowTarget} owned by this driver. */
    public ShadowTarget target() {
        return target;
    }

    /** Returns the reusable {@link ShadowCamera} owned by this driver. */
    public ShadowCamera camera() {
        return camera;
    }

    /**
     * Ensures the managed {@link ShadowTarget} is allocated at {@code resolution} using the
     * current hardware-filtering and depth-precision flags. Switches away from any external
     * target binding.
     */
    public boolean ensureTarget(ShadowGl gl, int resolution) {
        return ensureTarget(gl, resolution, target.isHardwareFiltering(), target.isFloatDepth());
    }

    /**
     * Ensures the managed {@link ShadowTarget} is allocated at {@code resolution} with the
     * requested {@code shadowHardwareFiltering} mode.
     */
    public boolean ensureTarget(ShadowGl gl, int resolution, boolean hardwareFiltering) {
        return ensureTarget(gl, resolution, hardwareFiltering, target.isFloatDepth());
    }

    /**
     * Ensures the managed {@link ShadowTarget} is allocated at {@code resolution} with the
     * requested {@code shadowHardwareFiltering} and 32-bit float depth flags.
     */
    public boolean ensureTarget(ShadowGl gl, int resolution, boolean hardwareFiltering, boolean floatDepth) {
        useExternalTarget = false;
        externalShadowFbo = 0;
        externalDepthCopyFbo = 0;
        externalResolution = 0;
        hasColorAttachments = true;
        return target.ensureCreated(gl, resolution, hardwareFiltering, floatDepth);
    }

    /** Destroys the managed {@link ShadowTarget} resources (idempotent). */
    public void destroyTarget(ShadowGl gl) {
        target.destroy(gl);
    }

    /**
     * Attaches an externally owned shadow FBO (for example allocated by native {@code marrow.dll}).
     * Passing {@code shadowFbo <= 0} disables the external binding and leaves the active shadow
     * FBO at {@code 0} until reconfigured.
     */
    public void setExternalShadowTarget(
            int shadowFbo, int shadowDepthCopyFbo, int resolution, boolean hasColorAttachments) {
        if (shadowFbo <= 0) {
            clearExternalShadowTarget();
            return;
        }
        validateResolution(resolution);
        this.externalShadowFbo = shadowFbo;
        this.externalDepthCopyFbo = Math.max(0, shadowDepthCopyFbo);
        this.externalResolution = resolution;
        this.hasColorAttachments = hasColorAttachments;
        this.useExternalTarget = true;
    }

    /** Clears any external shadow target binding so the managed {@link ShadowTarget} is used. */
    public void clearExternalShadowTarget() {
        this.useExternalTarget = false;
        this.externalShadowFbo = 0;
        this.externalDepthCopyFbo = 0;
        this.externalResolution = 0;
        this.hasColorAttachments = true;
    }

    /** Returns the currently active shadow FBO handle, or {@code 0} when unavailable. */
    public int activeShadowFbo() {
        if (useExternalTarget) {
            return externalShadowFbo;
        }
        return target.isValid() ? target.shadowFbo() : 0;
    }

    /** Returns the active square shadow resolution in texels, or {@code 0} when unconfigured. */
    public int activeShadowResolution() {
        if (useExternalTarget) {
            return externalResolution;
        }
        return target.isValid() ? target.resolution() : 0;
    }

    /** Configures sun path tilt, chunk shadow distance, entity shadow distance, and snap interval. */
    public void configureShadow(
            float sunPathRotationDeg,
            float shadowDistance,
            float shadowEntityRenderDistance,
            float shadowIntervalSize) {
        this.sunPathRotationDeg = Float.isFinite(sunPathRotationDeg) ? sunPathRotationDeg : 0.0f;
        this.shadowDistance = sanitizeShadowDistance(shadowDistance);
        this.shadowEntityRenderDistance = sanitizeEntityDistance(shadowEntityRenderDistance, this.shadowDistance);
        this.shadowIntervalSize = (Float.isFinite(shadowIntervalSize) && shadowIntervalSize >= 0.0f)
                ? shadowIntervalSize
                : ShaderGbufferBridge.DEFAULT_SHADOW_INTERVAL_SIZE;
        this.shadowConfigExplicit = true;
    }

    /** Configures {@code glPolygonOffset} slope-scale factor and constant units for shadow acne bias. */
    public void setPolygonOffset(boolean enabled, float factor, float units) {
        this.polygonOffsetEnabled = enabled;
        this.polygonOffsetFactor = Float.isFinite(factor) ? factor : 0.0f;
        this.polygonOffsetUnits = Float.isFinite(units) ? units : 0.0f;
    }

    /** Configures face culling inside the shadow pass (disabled by default to prevent light leaks). */
    public void setFaceCulling(boolean enabled, int mode) {
        this.cullingEnabled = enabled;
        this.cullFaceMode = (mode == GL_FRONT || mode == GL_BACK) ? mode : GL_BACK;
    }

    public boolean isFaceCullingEnabled() {
        return this.cullingEnabled;
    }

    /**
     * Enables or disables fast single-viewport host state save/restore for live Minecraft
     * adapters, skipping per-frame {@code glGet*} and indexed {@code glIsEnabledi} loops by
     * reusing tracked bridge bindings and restoring known vanilla pre-terrain scalar state.
     * Defaults to {@code false} (strict query save/restore).
     */
    public void setFastHostStateRestore(boolean enabled) {
        this.fastHostStateRestore = enabled;
    }

    /** Returns whether fast single-viewport host state save/restore is enabled. */
    public boolean isFastHostStateRestore() {
        return this.fastHostStateRestore;
    }

    /** Clears cached context-invariant GL limits ({@code GL_MAX_VIEWPORTS}, {@code GL_MAX_DRAW_BUFFERS}). */
    public void invalidateCachedGlLimits() {
        this.cachedLimitsGl = null;
        this.cachedMaxViewports = -1;
        this.cachedMaxDrawBuffers = -1;
    }

    private int queryMaxViewportsCached(ShadowGl gl) {
        if (this.cachedLimitsGl == gl && this.cachedMaxViewports >= 0) {
            return this.cachedMaxViewports;
        }
        int val = gl.getInteger(GL_MAX_VIEWPORTS);
        if (this.cachedLimitsGl != gl) {
            this.cachedLimitsGl = gl;
            this.cachedMaxDrawBuffers = -1;
        }
        this.cachedMaxViewports = Math.max(0, val);
        return val;
    }

    private int queryMaxDrawBuffersCached(ShadowGl gl) {
        if (this.cachedLimitsGl == gl && this.cachedMaxDrawBuffers >= 0) {
            return this.cachedMaxDrawBuffers;
        }
        int val = gl.getInteger(GL_MAX_DRAW_BUFFERS);
        if (this.cachedLimitsGl != gl) {
            this.cachedLimitsGl = gl;
            this.cachedMaxViewports = -1;
        }
        this.cachedMaxDrawBuffers = Math.max(0, val);
        return val;
    }

    /**
     * Sets how often the shadow pass runs ({@code 1} = every frame, {@code 2} = every second frame).
     */
    public void setShadowPassInterval(int interval) {
        if (interval < 1 || interval > MAX_SHADOW_PASS_INTERVAL) {
            throw new IllegalArgumentException(
                    "shadowPassInterval must be in [1, " + MAX_SHADOW_PASS_INTERVAL + "]: " + interval);
        }
        if (this.shadowPassInterval != interval) {
            this.shadowPassInterval = interval;
            this.intervalCounter = 0L;
        }
    }

    /** Returns the configured shadow pass interval ({@code >= 1}). */
    public int shadowPassInterval() {
        return shadowPassInterval;
    }

    /** Resets the interval phase so the next enabled shadow pass executes immediately. */
    public void resetPassInterval() {
        this.intervalCounter = 0L;
    }

    /** Returns whether a shadow pass is currently executing on this driver. */
    public boolean isInShadowPass() {
        return inShadowPass;
    }

    /** Returns the total number of completed shadow passes. */
    public long completedPasses() {
        return completedPasses;
    }

    /** Returns the total number of shadow passes skipped due to {@link #shadowPassInterval()}. */
    public long skippedPasses() {
        return skippedPasses;
    }

    /** Returns the total number of {@code shadowtex0 -> shadowtex1} depth copies performed. */
    public long shadowTex1CopyCount() {
        return shadowTex1CopyCount;
    }

    /**
     * Returns {@code true} when at least one shadow stage on {@code bridge} resolves to a live
     * OpenGL shader program ({@code > 0}).
     */
    public static boolean hasShadowProgram(ShaderGbufferBridge bridge) {
        if (bridge == null) {
            return false;
        }
        return bridge.getResolvedProgramId(ShaderGbufferBridge.STAGE_SHADOW) > 0
                || bridge.getResolvedProgramId(ShaderGbufferBridge.STAGE_SHADOW_SOLID) > 0
                || bridge.getResolvedProgramId(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT) > 0
                || bridge.getResolvedProgramId(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES) > 0
                || bridge.getResolvedProgramId(ShaderGbufferBridge.STAGE_SHADOW_WATER) > 0;
    }

    /**
     * Executes one full real-time shadow pass with strict exception safety.
     *
     * <p>Returns {@code false} immediately with zero OpenGL calls when {@code bridge} or {@code gl}
     * is {@code null}, {@code !bridge.isEnabled()}, no active shadow FBO is configured
     * ({@code shadowFbo == 0}), no shadow stage program is bound ({@code shadowProgram == 0}), a
     * pass is already executing re-entrantly on this driver or {@code bridge}, or the current frame
     * is skipped by
     * {@link #shadowPassInterval()}.
     *
     * <p>Every saved host GL binding (read/draw FBO, active program, viewport, scissor test enable
     * (per viewport up to {@link #GL_MAX_VIEWPORTS} when indexed scissor is supported, with stage
     * toggles scoped to viewport 0), cull face and mode, depth test/mask/func,
     * blend enable (per draw buffer when indexed capabilities are supported), polygon offset
     * enable/factor/units, and color write mask)
     * is restored inside {@code finally} even when a draw callback throws.
     *
     * @return {@code true} when the shadow pass executed and completed; {@code false} when bypassed.
     */
    public boolean executeShadowPass(
            ShaderGbufferBridge bridge,
            ShadowGl gl,
            ShadowDrawCallback drawOpaque,
            ShadowDrawCallback drawCutout,
            ShadowDrawCallback drawEntities,
            ShadowDrawCallback drawWater) {
        if (bridge == null || gl == null || !bridge.isEnabled()) {
            return false;
        }
        int shadowFbo = activeShadowFbo();
        int resolution = activeShadowResolution();
        int depthCopyFbo = useExternalTarget ? externalDepthCopyFbo : (target.isValid() ? target.shadowDepthCopyFbo() : 0);
        if (shadowFbo <= 0 || resolution <= 0 || !hasShadowProgram(bridge)) {
            return false;
        }
        if (inShadowPass || bridge.isInShadowPass()) {
            logWarn(diag, "SHADOW_PASS_REENTRANT", "executeShadowPass ignored re-entrant invocation");
            return false;
        }
        if (shadowPassInterval > 1 && (intervalCounter % shadowPassInterval) != 0L) {
            intervalCounter++;
            skippedPasses++;
            return false;
        }

        final boolean fast = this.fastHostStateRestore;
        final boolean mutateCullMode = this.cullingEnabled;
        final boolean mutatePolyOffsetParams = this.polygonOffsetEnabled;

        // Save host GL state before mutating any pipeline binding (capture GL_DRAW_FRAMEBUFFER_BINDING
        // so capturedMainFbo matches intermediate render targets as well as the main target).
        final int savedDrawFbo;
        final int savedReadFbo;
        final int savedProgram;
        final boolean savedHasViewport;
        int savedIndexedScissorCount = 0;
        final boolean useIndexedScissor;
        final boolean savedScissorEnabled;
        final boolean savedCullEnabled;
        final int savedCullMode;
        final boolean savedDepthTestEnabled;
        final boolean savedDepthMask;
        final int savedDepthFunc;
        final boolean savedBlendEnabled;
        int rawMaxDrawBuffers = 0;
        int savedIndexedBlendCount = 0;
        final boolean savedPolyOffsetEnabled;
        final float savedPolyOffsetFactor;
        final float savedPolyOffsetUnits;
        savedColorMask[0] = true;
        savedColorMask[1] = true;
        savedColorMask[2] = true;
        savedColorMask[3] = true;
        if (fast) {
            boolean lockedOnGbuf = bridge.isRenderLevelFboLocked()
                    && bridge.isStageFboBound()
                    && bridge.getGbufferFbo() > 0;
            if (lockedOnGbuf) {
                savedDrawFbo = bridge.getGbufferFbo();
                savedReadFbo = savedDrawFbo;
            } else if (bridge.hasTrackedBoundFbo()) {
                savedDrawFbo = bridge.getTrackedDrawFbo();
                savedReadFbo = bridge.getTrackedReadFbo();
            } else {
                savedDrawFbo = gl.getInteger(GL_DRAW_FRAMEBUFFER_BINDING);
                savedReadFbo = savedDrawFbo;
            }
            savedProgram = (bridge.isInFrame() || bridge.isRenderLevelFboLocked())
                    ? bridge.getTrackedCurrentProgram()
                    : gl.getInteger(GL_CURRENT_PROGRAM);
            int vw = bridge.getTrackedViewportWidth();
            int vh = bridge.getTrackedViewportHeight();
            if (vw > 0 && vh > 0) {
                savedViewport[0] = 0;
                savedViewport[1] = 0;
                savedViewport[2] = vw;
                savedViewport[3] = vh;
                savedHasViewport = true;
            } else {
                savedHasViewport = gl.getViewport(savedViewport);
            }
            useIndexedScissor = false;
            savedScissorEnabled = false;
            savedCullEnabled = true;
            savedCullMode = GL_BACK;
            savedDepthTestEnabled = true;
            savedDepthMask = true;
            savedDepthFunc = GL_LEQUAL;
            savedBlendEnabled = false;
            savedPolyOffsetEnabled = false;
            savedPolyOffsetFactor = 0.0f;
            savedPolyOffsetUnits = 0.0f;
        } else {
            savedDrawFbo = gl.getInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            savedReadFbo = gl.getInteger(GL_READ_FRAMEBUFFER_BINDING);
            savedProgram = gl.getInteger(GL_CURRENT_PROGRAM);
            savedHasViewport = gl.getViewport(savedViewport);
            final boolean indexedEnableSupported = gl.supportsIndexedEnable();
            if (indexedEnableSupported && gl.supportsIndexedScissor()) {
                int rawMaxViewports = queryMaxViewportsCached(gl);
                if (rawMaxViewports > 0) {
                    int count = Math.min(rawMaxViewports, MAX_INDEXED_VIEWPORTS);
                    boolean[] slots = savedIndexedScissor;
                    if (slots.length < count) {
                        slots = new boolean[count];
                        savedIndexedScissor = slots;
                    }
                    for (int i = 0; i < count; i++) {
                        slots[i] = gl.isEnabledi(GL_SCISSOR_TEST, i);
                    }
                    savedIndexedScissorCount = count;
                }
            }
            useIndexedScissor = savedIndexedScissorCount > 0;
            savedScissorEnabled = !useIndexedScissor && gl.isEnabled(GL_SCISSOR_TEST);
            savedCullEnabled = gl.isEnabled(GL_CULL_FACE);
            savedCullMode = mutateCullMode ? gl.getInteger(GL_CULL_FACE_MODE) : GL_BACK;
            savedDepthTestEnabled = gl.isEnabled(GL_DEPTH_TEST);
            savedDepthMask = gl.getBoolean(GL_DEPTH_WRITEMASK);
            savedDepthFunc = gl.getInteger(GL_DEPTH_FUNC);
            if (indexedEnableSupported) {
                rawMaxDrawBuffers = queryMaxDrawBuffersCached(gl);
                if (rawMaxDrawBuffers > 0) {
                    int count = Math.min(rawMaxDrawBuffers, MAX_INDEXED_BLEND_BUFFERS);
                    boolean[] slots = savedIndexedBlend;
                    if (slots.length < count) {
                        slots = new boolean[count];
                        savedIndexedBlend = slots;
                    }
                    for (int i = 0; i < count; i++) {
                        slots[i] = gl.isEnabledi(GL_BLEND, i);
                    }
                    savedIndexedBlendCount = count;
                }
            }
            savedBlendEnabled = savedIndexedBlendCount == 0 && gl.isEnabled(GL_BLEND);
            savedPolyOffsetEnabled = gl.isEnabled(GL_POLYGON_OFFSET_FILL);
            savedPolyOffsetFactor = mutatePolyOffsetParams ? gl.getFloat(GL_POLYGON_OFFSET_FACTOR) : 0.0f;
            savedPolyOffsetUnits = mutatePolyOffsetParams ? gl.getFloat(GL_POLYGON_OFFSET_UNITS) : 0.0f;
            gl.getBooleanv(GL_COLOR_WRITEMASK, savedColorMask);
        }

        boolean enteredBridge = false;
        Throwable primaryFailure = null;
        inShadowPass = true;
        try {
            bridge.beginBypass();
            try {
                bridge.setShadowFbo(shadowFbo);
                bridge.setShadowResolution(resolution);
                float effSunRot = shadowConfigExplicit ? sunPathRotationDeg : bridge.getSunPathRotationDeg();
                float effShadowDist = shadowConfigExplicit ? shadowDistance : bridge.getShadowDistance();
                float effInterval = shadowConfigExplicit ? shadowIntervalSize : bridge.getShadowIntervalSize();
                if (shadowConfigExplicit) {
                    bridge.configureShadow(sunPathRotationDeg, shadowDistance, shadowIntervalSize);
                }
                ShaderFrameUniforms uniforms = bridge.getUniforms();
                uniforms.computeCelestialPositions(uniforms.sunAngle, effSunRot);

                enteredBridge = bridge.beginShadowPass(
                        savedDrawFbo, savedReadFbo, savedProgram, savedHasViewport, savedViewport);
                if (!enteredBridge) {
                    return false;
                }
                camera.extractFromUniforms(
                        uniforms, effSunRot, effShadowDist, shadowEntityRenderDistance, effInterval);

                boolean sharedShadowGl = bridge.sharesGl(gl);
                if (!sharedShadowGl) {
                    bindShadowFramebuffer(bridge, gl, GL_FRAMEBUFFER, shadowFbo);
                }
                if (!sharedShadowGl || bridge.getShadowResolution() != resolution) {
                    gl.viewport(0, 0, resolution, resolution);
                }
                setScissorTest(gl, useIndexedScissor, false);
                gl.drawBuffers(hasColorAttachments ? SHADOW_COLOR_DRAW_BUFFERS : NONE_DRAW_BUFFERS);
                gl.colorMask(true, true, true, true);
                gl.depthMask(true);
                gl.enable(GL_DEPTH_TEST);
                gl.depthFunc(GL_LEQUAL);
                if (savedIndexedBlendCount > 0 && savedIndexedBlendCount < rawMaxDrawBuffers) {
                    for (int i = 0; i < savedIndexedBlendCount; i++) {
                        gl.disablei(GL_BLEND, i);
                    }
                } else {
                    gl.disable(GL_BLEND);
                }
                if (cullingEnabled) {
                    gl.enable(GL_CULL_FACE);
                    gl.cullFace(cullFaceMode);
                } else {
                    gl.disable(GL_CULL_FACE);
                }

                clearShadowTarget(gl, hasColorAttachments, fast, uniforms.fogColor, savedClearColor, diag);

                if (polygonOffsetEnabled) {
                    gl.enable(GL_POLYGON_OFFSET_FILL);
                    gl.polygonOffset(polygonOffsetFactor, polygonOffsetUnits);
                } else {
                    gl.disable(GL_POLYGON_OFFSET_FILL);
                }
            } finally {
                bridge.endBypass();
            }

            runStage(bridge, ShaderGbufferBridge.STAGE_SHADOW_SOLID, drawOpaque);
            runStageWithScissorDisabled(
                    bridge, gl, useIndexedScissor, ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, drawCutout);
            runStageWithScissorDisabled(
                    bridge, gl, useIndexedScissor, ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, drawEntities);

            if (depthCopyFbo > 0 && depthCopyFbo != shadowFbo) {
                bridge.beginBypass();
                try {
                    setScissorTest(gl, useIndexedScissor, false);
                    ShaderGbufferBridge.blitDepthWithRestoreHint(
                            gl, shadowFbo, depthCopyFbo, resolution, resolution, resolution, resolution,
                            fast ? shadowFbo : -1, fast ? shadowFbo : -1);
                    shadowTex1CopyCount++;
                    if (drawWater != null) {
                        bindShadowFramebuffer(bridge, gl, GL_FRAMEBUFFER, shadowFbo);
                    }
                } finally {
                    bridge.endBypass();
                }
            }

            runStageWithScissorDisabled(
                    bridge, gl, useIndexedScissor, ShaderGbufferBridge.STAGE_SHADOW_WATER, drawWater);

            completedPasses++;
            intervalCounter++;
            return true;
        } catch (Throwable t) {
            primaryFailure = t;
            throw rethrowUnchecked(t);
        } finally {
            Throwable restoreFailure = null;
            bridge.beginBypass();
            try {
                boolean endShadowOk = false;
                if (enteredBridge) {
                    try {
                        bridge.endShadowPass();
                        endShadowOk = true;
                    } catch (Throwable t) {
                        restoreFailure = recordRestoreFailure(
                                diag, "executeShadowPass.endShadowPass", primaryFailure, restoreFailure, t);
                    }
                }
                try {
                    if (mutatePolyOffsetParams) {
                        gl.polygonOffset(savedPolyOffsetFactor, savedPolyOffsetUnits);
                    }
                    setCap(gl, GL_POLYGON_OFFSET_FILL, savedPolyOffsetEnabled);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.polygonOffset", primaryFailure, restoreFailure, t);
                }
                try {
                    gl.colorMask(savedColorMask[0], savedColorMask[1], savedColorMask[2], savedColorMask[3]);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.colorMask", primaryFailure, restoreFailure, t);
                }
                try {
                    gl.depthFunc(savedDepthFunc);
                    gl.depthMask(savedDepthMask);
                    setCap(gl, GL_DEPTH_TEST, savedDepthTestEnabled);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.depthState", primaryFailure, restoreFailure, t);
                }
                try {
                    if (mutateCullMode) {
                        gl.cullFace(savedCullMode);
                    }
                    setCap(gl, GL_CULL_FACE, savedCullEnabled);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.cullState", primaryFailure, restoreFailure, t);
                }
                if (savedIndexedBlendCount > 0) {
                    boolean[] slots = savedIndexedBlend;
                    for (int i = 0; i < savedIndexedBlendCount; i++) {
                        try {
                            setCapIndexed(gl, GL_BLEND, i, slots[i]);
                        } catch (Throwable t) {
                            restoreFailure = recordRestoreFailure(
                                    diag, "executeShadowPass.blendState[" + i + "]",
                                    primaryFailure, restoreFailure, t);
                        }
                    }
                } else {
                    try {
                        setCap(gl, GL_BLEND, savedBlendEnabled);
                    } catch (Throwable t) {
                        restoreFailure = recordRestoreFailure(
                                diag, "executeShadowPass.blendState", primaryFailure, restoreFailure, t);
                    }
                }
                if (savedIndexedScissorCount > 0) {
                    boolean[] slots = savedIndexedScissor;
                    for (int i = 0; i < savedIndexedScissorCount; i++) {
                        try {
                            setCapIndexed(gl, GL_SCISSOR_TEST, i, slots[i]);
                        } catch (Throwable t) {
                            restoreFailure = recordRestoreFailure(
                                    diag, "executeShadowPass.scissorTest[" + i + "]",
                                    primaryFailure, restoreFailure, t);
                        }
                    }
                } else {
                    try {
                        setCap(gl, GL_SCISSOR_TEST, savedScissorEnabled);
                    } catch (Throwable t) {
                        restoreFailure = recordRestoreFailure(
                                diag, "executeShadowPass.scissorTest", primaryFailure, restoreFailure, t);
                    }
                }
                boolean sharedGl = bridge.sharesGl(gl);
                if (savedHasViewport && !(endShadowOk && sharedGl)) {
                    try {
                        gl.viewport(savedViewport[0], savedViewport[1], savedViewport[2], savedViewport[3]);
                    } catch (Throwable t) {
                        restoreFailure = recordRestoreFailure(
                                diag, "executeShadowPass.viewport", primaryFailure, restoreFailure, t);
                    }
                }
                try {
                    if (!(endShadowOk && sharedGl && !bridge.isEffectiveDrawScopedSwap())) {
                        if (fast) {
                            if (!endShadowOk || !sharedGl || bridge.getTrackedCurrentProgram() != savedProgram) {
                                useShadowProgram(bridge, gl, -1, savedProgram);
                            }
                        } else {
                            int currentProg = gl.getBoundProgram();
                            if (currentProg != savedProgram) {
                                useShadowProgram(bridge, gl, currentProg, savedProgram);
                            }
                        }
                    }
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.useProgram", primaryFailure, restoreFailure, t);
                }
                try {
                    if (!(endShadowOk && sharedGl)) {
                        restoreReadDrawFbos(bridge, gl, savedReadFbo, savedDrawFbo, diag);
                    }
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.bindFramebuffer", primaryFailure, restoreFailure, t);
                }
            } finally {
                inShadowPass = false;
                bridge.endBypass();
            }
            if (primaryFailure == null && restoreFailure != null) {
                throw rethrowUnchecked(restoreFailure);
            }
        }
    }

    /**
     * Executes a Minecraft 1.21.1 shadow pass using {@code drawer} and column-major 4x4
     * {@code shadowModelView} and {@code shadowProjection} arrays written into two reused
     * {@code org.joml.Matrix4f} instances with zero per-frame allocations. Returns {@code false}
     * when {@code drawer} is {@code null}, matrix setters are unavailable, or the pass is bypassed.
     */
    public boolean execute21(
            ShaderGbufferBridge bridge,
            ShadowGl gl,
            Mc21ChunkDrawer drawer,
            Object levelRenderer,
            double camX, double camY, double camZ,
            float[] shadowModelView,
            float[] shadowProjection,
            ShadowDrawCallback drawEntities) {
        if (drawer == null) {
            return false;
        }
        return drawer.execute21(this, bridge, gl, levelRenderer, camX, camY, camZ,
                shadowModelView, shadowProjection, drawEntities, true);
    }

    /**
     * Executes a Minecraft 1.21.1 shadow pass using {@code drawer}, optionally omitting the
     * {@code translucent} ({@link ShaderGbufferBridge#STAGE_SHADOW_WATER}) layer when
     * {@code includeTranslucent} is {@code false}.
     */
    public boolean execute21(
            ShaderGbufferBridge bridge,
            ShadowGl gl,
            Mc21ChunkDrawer drawer,
            Object levelRenderer,
            double camX, double camY, double camZ,
            float[] shadowModelView,
            float[] shadowProjection,
            ShadowDrawCallback drawEntities,
            boolean includeTranslucent) {
        if (drawer == null) {
            return false;
        }
        return drawer.execute21(this, bridge, gl, levelRenderer, camX, camY, camZ,
                shadowModelView, shadowProjection, drawEntities, includeTranslucent);
    }

    private void runStageWithScissorDisabled(
            ShaderGbufferBridge bridge,
            ShadowGl gl,
            boolean useIndexedScissor,
            int stage,
            ShadowDrawCallback callback) {
        if (callback == null) {
            return;
        }
        bridge.beginBypass();
        try {
            setScissorTest(gl, useIndexedScissor, false);
        } finally {
            bridge.endBypass();
        }
        runStage(bridge, stage, callback);
    }

    private void runStage(ShaderGbufferBridge bridge, int stage, ShadowDrawCallback callback) {
        if (callback == null) {
            return;
        }
        bridge.beginStage(stage);
        try {
            callback.draw(camera);
        } finally {
            bridge.endStage();
        }
    }

    // -----------------------------------------------------------------------
    // ShadowDrawCallback & ShadowDrawBundle
    // -----------------------------------------------------------------------

    /** Draw callback invoked for one shadow sub-stage with the active {@link ShadowCamera}. */
    @FunctionalInterface
    public interface ShadowDrawCallback {
        /** Submits geometry for the active shadow sub-stage. */
        void draw(ShadowCamera camera);
    }

    /** Immutable triple of terrain chunk callbacks (opaque, cutout, translucent water). */
    public static final class ShadowDrawBundle {
        private final ShadowDrawCallback opaque;
        private final ShadowDrawCallback cutout;
        private final ShadowDrawCallback water;

        /** Creates a draw bundle; any slot may be {@code null} when unused by the version. */
        public ShadowDrawBundle(
                ShadowDrawCallback opaque, ShadowDrawCallback cutout, ShadowDrawCallback water) {
            this.opaque = opaque;
            this.cutout = cutout;
            this.water = water;
        }

        /** Callback bound during {@link ShaderGbufferBridge#STAGE_SHADOW_SOLID}, or {@code null}. */
        public ShadowDrawCallback opaque() {
            return opaque;
        }

        /** Callback bound during {@link ShaderGbufferBridge#STAGE_SHADOW_CUTOUT}, or {@code null}. */
        public ShadowDrawCallback cutout() {
            return cutout;
        }

        /** Callback bound during {@link ShaderGbufferBridge#STAGE_SHADOW_WATER}, or {@code null}. */
        public ShadowDrawCallback water() {
            return water;
        }
    }

    // -----------------------------------------------------------------------
    // ShadowTarget (FBO + shadowtex0/1 + shadowcolor0/1 lifecycle)
    // -----------------------------------------------------------------------

    /**
     * Owns the OpenGL framebuffer objects and square textures for the shadow pass:
     * {@code shadowtex0} (all casters), {@code shadowtex1} (pre-translucent depth snapshot via a
     * dedicated depth-copy FBO), and {@code shadowcolor0..1} (translucent tinted shadows).
     */
    public static final class ShadowTarget {
        private final HostDiagRing diag;

        private int resolution;
        private boolean hardwareFiltering;
        private boolean floatDepth;
        private int shadowFbo;
        private int shadowDepthCopyFbo;
        private int shadowTex0;
        private int shadowTex1;
        private int shadowColor0;
        private int shadowColor1;
        private boolean valid;
        private int createCount;

        /** Creates an unallocated shadow target without a diagnostic ring. */
        public ShadowTarget() {
            this(null);
        }

        /** Creates an unallocated shadow target reporting failures to {@code diag}. */
        public ShadowTarget(HostDiagRing diag) {
            this.diag = diag;
        }

        /** Returns {@code true} when all textures and framebuffers are allocated and complete. */
        public boolean isValid() {
            return valid;
        }

        /** Returns the allocated square resolution in texels, or {@code 0} when destroyed. */
        public int resolution() {
            return resolution;
        }

        /** Returns whether hardware PCF depth comparison ({@code GL_COMPARE_REF_TO_TEXTURE}) is enabled. */
        public boolean isHardwareFiltering() {
            return hardwareFiltering;
        }

        /** Returns whether {@code GL_DEPTH_COMPONENT32F} is used instead of {@code GL_DEPTH_COMPONENT24}. */
        public boolean isFloatDepth() {
            return floatDepth;
        }

        /** Returns the primary shadow framebuffer handle, or {@code 0}. */
        public int shadowFbo() {
            return shadowFbo;
        }

        /** Returns the auxiliary framebuffer attaching {@code shadowtex1} as depth target, or {@code 0}. */
        public int shadowDepthCopyFbo() {
            return shadowDepthCopyFbo;
        }

        /** Returns the {@code shadowtex0} texture handle (all shadow casters), or {@code 0}. */
        public int shadowTex0() {
            return shadowTex0;
        }

        /** Returns the {@code shadowtex1} texture handle (opaque-only snapshot), or {@code 0}. */
        public int shadowTex1() {
            return shadowTex1;
        }

        /** Returns the {@code shadowcolor0} texture handle, or {@code 0}. */
        public int shadowColor0() {
            return shadowColor0;
        }

        /** Returns the {@code shadowcolor1} texture handle, or {@code 0}. */
        public int shadowColor1() {
            return shadowColor1;
        }

        /** Returns how many full allocations have succeeded on this target. */
        public int createCount() {
            return createCount;
        }

        /** Allocates or resizes the target using current filtering and depth-precision flags. */
        public boolean ensureCreated(ShadowGl gl, int resolution) {
            return ensureCreated(gl, resolution, this.hardwareFiltering, this.floatDepth);
        }

        /** Allocates or resizes the target with explicit {@code shadowHardwareFiltering}. */
        public boolean ensureCreated(ShadowGl gl, int resolution, boolean hardwareFiltering) {
            return ensureCreated(gl, resolution, hardwareFiltering, this.floatDepth);
        }

        /**
         * Allocates or recreates all shadow attachments when absent, resized, or when depth
         * precision changes. Toggling {@code hardwareFiltering} at the same resolution and format
         * updates texture compare parameters in place without reallocating handles.
         *
         * <p>If creation fails partway through (or a framebuffer reports incomplete status), every
         * newly allocated handle is deleted before returning {@code false}.
         */
        public boolean ensureCreated(
                ShadowGl gl, int resolution, boolean hardwareFiltering, boolean floatDepth) {
            Objects.requireNonNull(gl, "gl");
            validateResolution(resolution);

            if (valid && this.resolution == resolution && this.floatDepth == floatDepth) {
                if (this.hardwareFiltering == hardwareFiltering) {
                    return true;
                }
                int prevActiveTex = gl.getInteger(GL_ACTIVE_TEXTURE);
                gl.activeTexture(GL_TEXTURE0);
                int prevTex2D = gl.getInteger(GL_TEXTURE_BINDING_2D);
                try {
                    gl.bindTexture2D(shadowTex0);
                    applyDepthFiltering(gl, hardwareFiltering);
                    gl.bindTexture2D(shadowTex1);
                    applyDepthFiltering(gl, hardwareFiltering);
                    this.hardwareFiltering = hardwareFiltering;
                    return true;
                } finally {
                    gl.bindTexture2D(prevTex2D);
                    gl.activeTexture(prevActiveTex);
                }
            }

            destroy(gl);

            int prevDrawFbo = gl.getInteger(GL_FRAMEBUFFER_BINDING);
            int prevReadFbo = gl.getInteger(GL_READ_FRAMEBUFFER_BINDING);
            int prevActiveTex = gl.getInteger(GL_ACTIVE_TEXTURE);
            gl.activeTexture(GL_TEXTURE0);
            int prevTex2D = gl.getInteger(GL_TEXTURE_BINDING_2D);

            boolean ok = false;
            try {
                this.shadowTex0 = createDepthTexture(gl, resolution, hardwareFiltering, floatDepth);
                if (this.shadowTex0 <= 0) {
                    logWarn(diag, "SHADOW_TEX_ALLOC_FAIL", "Failed to allocate shadowtex0 at " + resolution);
                    return false;
                }
                this.shadowTex1 = createDepthTexture(gl, resolution, hardwareFiltering, floatDepth);
                if (this.shadowTex1 <= 0) {
                    logWarn(diag, "SHADOW_TEX_ALLOC_FAIL", "Failed to allocate shadowtex1 at " + resolution);
                    return false;
                }
                this.shadowColor0 = createColorTexture(gl, resolution);
                if (this.shadowColor0 <= 0) {
                    logWarn(diag, "SHADOW_TEX_ALLOC_FAIL", "Failed to allocate shadowcolor0 at " + resolution);
                    return false;
                }
                this.shadowColor1 = createColorTexture(gl, resolution);
                if (this.shadowColor1 <= 0) {
                    logWarn(diag, "SHADOW_TEX_ALLOC_FAIL", "Failed to allocate shadowcolor1 at " + resolution);
                    return false;
                }

                this.shadowFbo = gl.genFramebuffer();
                if (this.shadowFbo <= 0) {
                    logWarn(diag, "SHADOW_FBO_ALLOC_FAIL", "Failed to allocate shadowFbo");
                    return false;
                }
                gl.bindFramebuffer(GL_FRAMEBUFFER, this.shadowFbo);
                gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, this.shadowTex0, 0);
                gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, this.shadowColor0, 0);
                gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT1, GL_TEXTURE_2D, this.shadowColor1, 0);
                gl.drawBuffers(SHADOW_COLOR_DRAW_BUFFERS);
                gl.readBuffer(GL_NONE);
                int status = gl.checkFramebufferStatus(GL_FRAMEBUFFER);
                if (status != GL_FRAMEBUFFER_COMPLETE) {
                    logWarn(diag, "SHADOW_FBO_INCOMPLETE",
                            "shadowFbo incomplete status=0x" + Integer.toHexString(status));
                    return false;
                }

                this.shadowDepthCopyFbo = gl.genFramebuffer();
                if (this.shadowDepthCopyFbo <= 0) {
                    logWarn(diag, "SHADOW_FBO_ALLOC_FAIL", "Failed to allocate shadowDepthCopyFbo");
                    return false;
                }
                gl.bindFramebuffer(GL_FRAMEBUFFER, this.shadowDepthCopyFbo);
                gl.framebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, this.shadowTex1, 0);
                gl.drawBuffers(NONE_DRAW_BUFFERS);
                gl.readBuffer(GL_NONE);
                int copyStatus = gl.checkFramebufferStatus(GL_FRAMEBUFFER);
                if (copyStatus != GL_FRAMEBUFFER_COMPLETE) {
                    logWarn(diag, "SHADOW_FBO_INCOMPLETE",
                            "shadowDepthCopyFbo incomplete status=0x" + Integer.toHexString(copyStatus));
                    return false;
                }

                this.resolution = resolution;
                this.hardwareFiltering = hardwareFiltering;
                this.floatDepth = floatDepth;
                this.valid = true;
                this.createCount++;
                ok = true;
                return true;
            } finally {
                if (!ok) {
                    try {
                        destroy(gl);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "SHADOW_CLEANUP_FAIL", "Partial shadow target cleanup failed: " + t);
                    }
                }
                try {
                    gl.activeTexture(GL_TEXTURE0);
                    gl.bindTexture2D(prevTex2D);
                    gl.activeTexture(prevActiveTex);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logWarn(diag, "SHADOW_RESTORE_TEX_FAIL", "Failed to restore texture binding: " + t);
                }
                try {
                    restoreReadDrawFbos(gl, prevReadFbo, prevDrawFbo, diag);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logWarn(diag, "SHADOW_RESTORE_FBO_FAIL", "Failed to restore FBO binding: " + t);
                }
            }
        }

        /** Copies {@code shadowtex0 -> shadowtex1} at full resolution via depth blit. */
        public boolean copyDepthToShadowTex1(ShadowGl gl) {
            Objects.requireNonNull(gl, "gl");
            if (!valid || shadowFbo <= 0 || shadowDepthCopyFbo <= 0 || resolution <= 0) {
                return false;
            }
            gl.blitDepth(shadowFbo, shadowDepthCopyFbo, resolution, resolution, resolution, resolution);
            return true;
        }

        /**
         * Deletes every allocated framebuffer and texture handle and clears all fields to
         * {@code 0}. Safe to call repeatedly; performs zero GL calls once destroyed.
         */
        public void destroy(ShadowGl gl) {
            int fboCopy = this.shadowDepthCopyFbo;
            int fboMain = this.shadowFbo;
            int c1 = this.shadowColor1;
            int c0 = this.shadowColor0;
            int d1 = this.shadowTex1;
            int d0 = this.shadowTex0;
            this.shadowDepthCopyFbo = 0;
            this.shadowFbo = 0;
            this.shadowColor1 = 0;
            this.shadowColor0 = 0;
            this.shadowTex1 = 0;
            this.shadowTex0 = 0;
            this.resolution = 0;
            this.valid = false;

            if (fboCopy == 0 && fboMain == 0 && c1 == 0 && c0 == 0 && d1 == 0 && d0 == 0) {
                return;
            }
            Objects.requireNonNull(gl, "gl");

            Throwable first = null;
            first = deleteFboSafe(gl, fboCopy, first, diag);
            first = deleteFboSafe(gl, fboMain, first, diag);
            first = deleteTexSafe(gl, c1, first, diag);
            first = deleteTexSafe(gl, c0, first, diag);
            first = deleteTexSafe(gl, d1, first, diag);
            first = deleteTexSafe(gl, d0, first, diag);
            if (first != null) {
                throw rethrowUnchecked(first);
            }
        }

        private static int createDepthTexture(
                ShadowGl gl, int resolution, boolean hardwareFiltering, boolean floatDepth) {
            int tex = gl.genTexture();
            if (tex <= 0) {
                return 0;
            }
            int internalFmt = floatDepth ? GL_DEPTH_COMPONENT32F : GL_DEPTH_COMPONENT24;
            int pixelType = floatDepth ? GL_FLOAT : GL_UNSIGNED_INT;
            gl.bindTexture2D(tex);
            gl.texImage2DNull(GL_TEXTURE_2D, 0, internalFmt, resolution, resolution, GL_DEPTH_COMPONENT, pixelType);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_BORDER);
            gl.texParameterfv(GL_TEXTURE_2D, GL_TEXTURE_BORDER_COLOR, DEPTH_BORDER_WHITE);
            applyDepthFiltering(gl, hardwareFiltering);
            return tex;
        }

        private static void applyDepthFiltering(ShadowGl gl, boolean hardwareFiltering) {
            if (hardwareFiltering) {
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL_LEQUAL);
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            } else {
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
                gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            }
        }

        private static int createColorTexture(ShadowGl gl, int resolution) {
            int tex = gl.genTexture();
            if (tex <= 0) {
                return 0;
            }
            gl.bindTexture2D(tex);
            gl.texImage2DNull(GL_TEXTURE_2D, 0, GL_RGBA8, resolution, resolution, GL_RGBA, GL_UNSIGNED_BYTE);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_BORDER);
            gl.texParameterfv(GL_TEXTURE_2D, GL_TEXTURE_BORDER_COLOR, COLOR_BORDER_CLEAR);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            gl.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            return tex;
        }

        private static Throwable deleteFboSafe(ShadowGl gl, int fbo, Throwable first, HostDiagRing diag) {
            if (fbo <= 0) {
                return first;
            }
            try {
                gl.deleteFramebuffer(fbo);
                return first;
            } catch (Throwable t) {
                return recordRestoreFailure(diag, "ShadowTarget.deleteFramebuffer", null, first, t);
            }
        }

        private static Throwable deleteTexSafe(ShadowGl gl, int tex, Throwable first, HostDiagRing diag) {
            if (tex <= 0) {
                return first;
            }
            try {
                gl.deleteTexture(tex);
                return first;
            } catch (Throwable t) {
                return recordRestoreFailure(diag, "ShadowTarget.deleteTexture", null, first, t);
            }
        }
    }

    // -----------------------------------------------------------------------
    // ShadowCamera (sun/moon ortho + texel snap + 6-plane frustum culling)
    // -----------------------------------------------------------------------

    /**
     * Sun/moon orthographic shadow camera backed by
     * {@link ShaderFrameUniforms#computeShadowMatrices}.
     *
     * <p>Frustum planes are stored in camera-relative coordinates as {@code [6][4]} normalized
     * inward-facing equations {@code (nx, ny, nz, d)} where {@code nx*x + ny*y + nz*z + d >= 0}
     * denotes the interior of the symmetric orthographic volume {@code [-shadowDistance, +shadowDistance]}.
     * Because the volume is centered on the snapped camera origin, shadow casters positioned up to
     * {@code +shadowDistance} toward the sun or moon behind the player camera remain inside the
     * near plane. Subtracting the {@code double}-precision camera position per AABB preserves
     * culling accuracy at large world coordinates.
     */
    public static final class ShadowCamera {
        public static final int PLANE_LEFT = 0;
        public static final int PLANE_RIGHT = 1;
        public static final int PLANE_BOTTOM = 2;
        public static final int PLANE_TOP = 3;
        public static final int PLANE_NEAR = 4;
        public static final int PLANE_FAR = 5;
        public static final int PLANE_COUNT = 6;

        private final ShaderFrameUniforms standaloneUniforms = new ShaderFrameUniforms();
        private final float[] viewMatrix = new float[16];
        private final float[] projectionMatrix = new float[16];
        private final float[] viewProjectionMatrix = new float[16];
        private final float[] entityProjScratch = new float[16];
        private final float[] entityVpScratch = new float[16];
        private final float[][] frustumPlanes = new float[PLANE_COUNT][4];
        private final float[][] entityPlanes = new float[PLANE_COUNT][4];

        private double cameraX;
        private double cameraY;
        private double cameraZ;
        private float sunAngle = 0.25f;
        private float shadowAngle = 0.25f;
        private boolean usingMoon;
        private float sunPathRotationDeg;
        private float shadowDistance = ShaderGbufferBridge.DEFAULT_SHADOW_DISTANCE;
        private float shadowEntityRenderDistance = ShaderGbufferBridge.DEFAULT_SHADOW_DISTANCE;
        private float shadowIntervalSize = ShaderGbufferBridge.DEFAULT_SHADOW_INTERVAL_SIZE;
        private boolean valid;

        /** Creates a shadow camera initialized to identity matrices. */
        public ShadowCamera() {
            ShaderGbufferBridge.setIdentity4x4(viewMatrix);
            ShaderGbufferBridge.setIdentity4x4(projectionMatrix);
            ShaderGbufferBridge.setIdentity4x4(viewProjectionMatrix);
        }

        /** Computes the world-space width of a single square shadow map texel. */
        public static float texelWorldSize(float shadowDistance, int resolution) {
            validateResolution(resolution);
            float d = sanitizeShadowDistance(shadowDistance);
            return (2.0f * d) / (float) resolution;
        }

        /**
         * Updates celestial vectors, shadow matrices on {@code uniforms}, and the 6 normalized
         * frustum planes using {@code shadowDistance} for both chunks and entities.
         */
        public void update(
                ShaderFrameUniforms uniforms,
                float sunAngle,
                float sunPathRotationDeg,
                float shadowDistance,
                float shadowIntervalSize) {
            update(uniforms, sunAngle, sunPathRotationDeg, shadowDistance, shadowDistance, shadowIntervalSize);
        }

        /**
         * Updates celestial vectors, shadow matrices on {@code uniforms}, and the 6 normalized
         * frustum planes for both chunks ({@code shadowDistance}) and entities
         * ({@code shadowEntityRenderDistance}). Performs zero heap allocations.
         */
        public void update(
                ShaderFrameUniforms uniforms,
                float sunAngle,
                float sunPathRotationDeg,
                float shadowDistance,
                float shadowEntityRenderDistance,
                float shadowIntervalSize) {
            Objects.requireNonNull(uniforms, "uniforms");
            float rot = Float.isFinite(sunPathRotationDeg) ? sunPathRotationDeg : 0.0f;
            float dist = sanitizeShadowDistance(shadowDistance);
            float entDist = sanitizeEntityDistance(shadowEntityRenderDistance, dist);
            float interval = (Float.isFinite(shadowIntervalSize) && shadowIntervalSize >= 0.0f)
                    ? shadowIntervalSize
                    : 0.0f;

            uniforms.computeCelestialPositions(sunAngle, rot);
            uniforms.computeShadowMatrices(sunAngle, rot, dist, interval);
            extractFromUniforms(uniforms, rot, dist, entDist, interval);
        }

        /**
         * Standalone update using an explicit world-space camera position without modifying an
         * external {@link ShaderFrameUniforms}. Performs zero heap allocations.
         */
        public void update(
                double camX,
                double camY,
                double camZ,
                float sunAngle,
                float sunPathRotationDeg,
                float shadowDistance,
                float shadowEntityRenderDistance,
                float shadowIntervalSize) {
            standaloneUniforms.setCameraPosition(camX, camY, camZ);
            update(standaloneUniforms, sunAngle, sunPathRotationDeg, shadowDistance,
                    shadowEntityRenderDistance, shadowIntervalSize);
        }

        /**
         * Extracts cached matrices and 6 normalized frustum planes directly from {@code uniforms}
         * without recomputing {@code shadowModelView} or {@code shadowProjection}.
         */
        public void extractFromUniforms(
                ShaderFrameUniforms uniforms,
                float sunPathRotationDeg,
                float shadowDistance,
                float shadowEntityRenderDistance,
                float shadowIntervalSize) {
            Objects.requireNonNull(uniforms, "uniforms");
            float dist = sanitizeShadowDistance(shadowDistance);
            float entDist = sanitizeEntityDistance(shadowEntityRenderDistance, dist);

            this.cameraX = Double.isFinite(uniforms.cameraPosition[0]) ? uniforms.cameraPosition[0] : 0.0;
            this.cameraY = Double.isFinite(uniforms.cameraPosition[1]) ? uniforms.cameraPosition[1] : 0.0;
            this.cameraZ = Double.isFinite(uniforms.cameraPosition[2]) ? uniforms.cameraPosition[2] : 0.0;
            this.sunAngle = uniforms.sunAngle;
            this.shadowAngle = uniforms.shadowAngle;
            this.usingMoon = this.sunAngle >= 0.5f;
            this.sunPathRotationDeg = Float.isFinite(sunPathRotationDeg) ? sunPathRotationDeg : 0.0f;
            this.shadowDistance = dist;
            this.shadowEntityRenderDistance = entDist;
            this.shadowIntervalSize = (Float.isFinite(shadowIntervalSize) && shadowIntervalSize >= 0.0f)
                    ? shadowIntervalSize
                    : 0.0f;

            System.arraycopy(uniforms.shadowModelView, 0, this.viewMatrix, 0, 16);
            System.arraycopy(uniforms.shadowProjection, 0, this.projectionMatrix, 0, 16);
            ShaderGbufferBridge.multiply4x4(this.projectionMatrix, this.viewMatrix, this.viewProjectionMatrix);
            extractNormalizedPlanes(this.viewProjectionMatrix, this.frustumPlanes);

            if (entDist < dist) {
                float invE = (float) (1.0 / (double) entDist);
                for (int i = 0; i < 16; i++) {
                    entityProjScratch[i] = 0.0f;
                }
                entityProjScratch[0] = invE;
                entityProjScratch[5] = invE;
                entityProjScratch[10] = -invE;
                entityProjScratch[15] = 1.0f;
                ShaderGbufferBridge.multiply4x4(entityProjScratch, this.viewMatrix, entityVpScratch);
                extractNormalizedPlanes(entityVpScratch, this.entityPlanes);
            } else {
                for (int i = 0; i < PLANE_COUNT; i++) {
                    System.arraycopy(this.frustumPlanes[i], 0, this.entityPlanes[i], 0, 4);
                }
            }
            this.valid = true;
        }

        /**
         * Returns {@code true} if the world-space axis-aligned box intersects or lies inside the
         * 6-plane orthographic chunk shadow frustum ({@code shadowDistance}).
         */
        public boolean isChunkBoxVisible(
                double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return valid && isBoxVisibleAgainst(frustumPlanes, minX, minY, minZ, maxX, maxY, maxZ);
        }

        /**
         * Returns {@code true} if the world-space axis-aligned box intersects or lies inside the
         * 6-plane orthographic entity shadow frustum ({@code shadowEntityRenderDistance}).
         */
        public boolean isEntityBoxVisible(
                double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return valid && isBoxVisibleAgainst(entityPlanes, minX, minY, minZ, maxX, maxY, maxZ);
        }

        private boolean isBoxVisibleAgainst(
                float[][] planes,
                double minX, double minY, double minZ,
                double maxX, double maxY, double maxZ) {
            double rx0 = (minX <= maxX ? minX : maxX) - cameraX;
            double ry0 = (minY <= maxY ? minY : maxY) - cameraY;
            double rz0 = (minZ <= maxZ ? minZ : maxZ) - cameraZ;
            double rx1 = (minX <= maxX ? maxX : minX) - cameraX;
            double ry1 = (minY <= maxY ? maxY : minY) - cameraY;
            double rz1 = (minZ <= maxZ ? maxZ : minZ) - cameraZ;
            for (int i = 0; i < PLANE_COUNT; i++) {
                float[] p = planes[i];
                double nx = p[0];
                double ny = p[1];
                double nz = p[2];
                double px = nx >= 0.0 ? rx1 : rx0;
                double py = ny >= 0.0 ? ry1 : ry0;
                double pz = nz >= 0.0 ? rz1 : rz0;
                if (nx * px + ny * py + nz * pz + (double) p[3] < 0.0) {
                    return false;
                }
            }
            return true;
        }

        /** Copies all 6 normalized frustum planes into {@code dst[6][4]} (zero allocations). */
        public void copyFrustumPlanes(float[][] dst) {
            if (dst == null || dst.length < PLANE_COUNT) {
                throw new IllegalArgumentException("dst must have length >= " + PLANE_COUNT);
            }
            for (int i = 0; i < PLANE_COUNT; i++) {
                if (dst[i] == null || dst[i].length < 4) {
                    throw new IllegalArgumentException("dst[" + i + "] must have length >= 4");
                }
                System.arraycopy(frustumPlanes[i], 0, dst[i], 0, 4);
            }
        }

        /** Returns a defensive {@code float[6][4]} copy of the normalized chunk frustum planes. */
        public float[][] copyFrustumPlanes() {
            float[][] out = new float[PLANE_COUNT][4];
            copyFrustumPlanes(out);
            return out;
        }

        /** Copies plane {@code index} ({@code 0..5}) into {@code dst4} and returns {@code dst4}. */
        public float[] getPlane(int index, float[] dst4) {
            if (index < 0 || index >= PLANE_COUNT) {
                throw new IllegalArgumentException("plane index out of range: " + index);
            }
            if (dst4 == null || dst4.length < 4) {
                throw new IllegalArgumentException("dst4 must have length >= 4");
            }
            System.arraycopy(frustumPlanes[index], 0, dst4, 0, 4);
            return dst4;
        }

        /** Copies the 4x4 column-major shadow view matrix into {@code dst16}. */
        public void copyViewMatrix(float[] dst16) {
            copyMat4(viewMatrix, dst16, "dst16");
        }

        /** Copies the 4x4 column-major shadow projection matrix into {@code dst16}. */
        public void copyProjectionMatrix(float[] dst16) {
            copyMat4(projectionMatrix, dst16, "dst16");
        }

        /** Copies the 4x4 column-major combined {@code projection * view} matrix into {@code dst16}. */
        public void copyViewProjectionMatrix(float[] dst16) {
            copyMat4(viewProjectionMatrix, dst16, "dst16");
        }

        public boolean isValid() {
            return valid;
        }

        /** Returns {@code true} when {@code sunAngle} is in {@code [0.5, 1.0)} (moon casts shadows). */
        public boolean isUsingMoon() {
            return usingMoon;
        }

        /** Returns {@code true} when {@code sunAngle} is in {@code [0.0, 0.5)} (sun casts shadows). */
        public boolean isUsingSun() {
            return !usingMoon;
        }

        public float sunAngle() {
            return sunAngle;
        }

        public float shadowAngle() {
            return shadowAngle;
        }

        public float sunPathRotationDeg() {
            return sunPathRotationDeg;
        }

        public float shadowDistance() {
            return shadowDistance;
        }

        public float shadowEntityRenderDistance() {
            return shadowEntityRenderDistance;
        }

        public float shadowIntervalSize() {
            return shadowIntervalSize;
        }

        public double cameraX() {
            return cameraX;
        }

        public double cameraY() {
            return cameraY;
        }

        public double cameraZ() {
            return cameraZ;
        }

        private static void extractNormalizedPlanes(float[] m, float[][] out) {
            // Gribb-Hartmann extraction for column-major OpenGL clip matrix m = P * V.
            // Row r = (m[r], m[4 + r], m[8 + r], m[12 + r]).
            setNormalizedPlane(out[PLANE_LEFT],
                    (double) m[3] + m[0], (double) m[7] + m[4], (double) m[11] + m[8], (double) m[15] + m[12]);
            setNormalizedPlane(out[PLANE_RIGHT],
                    (double) m[3] - m[0], (double) m[7] - m[4], (double) m[11] - m[8], (double) m[15] - m[12]);
            setNormalizedPlane(out[PLANE_BOTTOM],
                    (double) m[3] + m[1], (double) m[7] + m[5], (double) m[11] + m[9], (double) m[15] + m[13]);
            setNormalizedPlane(out[PLANE_TOP],
                    (double) m[3] - m[1], (double) m[7] - m[5], (double) m[11] - m[9], (double) m[15] - m[13]);
            setNormalizedPlane(out[PLANE_NEAR],
                    (double) m[3] + m[2], (double) m[7] + m[6], (double) m[11] + m[10], (double) m[15] + m[14]);
            setNormalizedPlane(out[PLANE_FAR],
                    (double) m[3] - m[2], (double) m[7] - m[6], (double) m[11] - m[10], (double) m[15] - m[14]);
        }

        private static void setNormalizedPlane(float[] dst, double a, double b, double c, double d) {
            double len = Math.sqrt(a * a + b * b + c * c);
            if (len > 1.0e-12 && Double.isFinite(len)) {
                double inv = 1.0 / len;
                dst[0] = (float) (a * inv);
                dst[1] = (float) (b * inv);
                dst[2] = (float) (c * inv);
                dst[3] = (float) (d * inv);
            } else {
                dst[0] = 0.0f;
                dst[1] = 0.0f;
                dst[2] = 0.0f;
                dst[3] = 0.0f;
            }
        }
    }

    // -----------------------------------------------------------------------
    // ShadowGl interface + reflective LWJGL 3 & LWJGL 2 MethodHandle bindings
    // -----------------------------------------------------------------------

    /**
     * Minimal OpenGL callback surface extending {@link GlCallbacks} with FBO/texture allocation
     * and shadow-pass pipeline state operations. Zero compile-time {@code org.lwjgl.*} imports.
     */
    public interface ShadowGl extends GlCallbacks {
        int genFramebuffer();
        void deleteFramebuffer(int framebuffer);
        int genTexture();
        void deleteTexture(int texture);
        void texImage2DNull(
                int target, int level, int internalFormat, int width, int height, int format, int type);
        void texParameteri(int target, int pname, int param);
        void texParameterfv(int target, int pname, float[] params4);
        void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level);
        int checkFramebufferStatus(int target);
        void readBuffer(int mode);
        void clearColor(float r, float g, float b, float a);
        void clearDepth(double depth);
        void clear(int mask);
        boolean isEnabled(int cap);
        void enable(int cap);
        void disable(int cap);
        /**
         * Returns {@code true} when indexed capability queries and toggles ({@link #isEnabledi},
         * {@link #enablei}, {@link #disablei}) are supported by this binding and active context.
         * Defaults to {@code false} so callers fall back to scalar capability operations.
         */
        default boolean supportsIndexedEnable() {
            return false;
        }
        /**
         * Returns {@code true} when indexed {@link #GL_SCISSOR_TEST} queries and toggles
         * ({@link #isEnabledi}, {@link #enablei}, {@link #disablei}) are supported by this binding
         * and active context (OpenGL 4.1 or {@code GL_ARB_viewport_array}). Defaults to
         * {@code false} so callers use scalar scissor operations on single-viewport contexts.
         */
        default boolean supportsIndexedScissor() {
            return false;
        }
        /**
         * Queries an indexed boolean capability ({@code glIsEnabledi} or
         * {@code GL_EXT_draw_buffers2}). Callers must check {@link #supportsIndexedEnable()} first
         * (and {@link #supportsIndexedScissor()} when {@code cap} is {@link #GL_SCISSOR_TEST}).
         */
        default boolean isEnabledi(int cap, int index) {
            throw new UnsupportedOperationException("Indexed capability queries are unsupported");
        }
        /**
         * Enables an indexed boolean capability ({@code glEnablei} or
         * {@code GL_EXT_draw_buffers2}). Callers must check {@link #supportsIndexedEnable()} first.
         */
        default void enablei(int cap, int index) {
            throw new UnsupportedOperationException("Indexed capability toggles are unsupported");
        }
        /**
         * Disables an indexed boolean capability ({@code glDisablei} or
         * {@code GL_EXT_draw_buffers2}). Callers must check {@link #supportsIndexedEnable()} first.
         */
        default void disablei(int cap, int index) {
            throw new UnsupportedOperationException("Indexed capability toggles are unsupported");
        }
        void depthMask(boolean flag);
        void depthFunc(int func);
        void colorMask(boolean r, boolean g, boolean b, boolean a);
        void polygonOffset(float factor, float units);
        void cullFace(int mode);
        int getInteger(int pname);
        float getFloat(int pname);
        /**
         * Reads a float-vector state parameter (such as {@link #GL_COLOR_CLEAR_VALUE}) into
         * {@code out}. Returns {@code true} when supported and populated. When {@code false} is
         * returned for {@link #GL_COLOR_CLEAR_VALUE}, shadow color attachment clears are skipped
         * (depth-only clear) so the host clear color is never overwritten without restoration.
         */
        default boolean getFloatv(int pname, float[] out) {
            return false;
        }
        boolean getBoolean(int pname);
        void getBooleanv(int pname, boolean[] out);

        /**
         * Resolves LWJGL 3 (first) or LWJGL 2 (fallback) OpenGL entry points from {@code loader},
         * or returns {@code null} when neither binding is available.
         */
        static ShadowGl bindAuto(int mcVersion, ClassLoader loader, HostDiagRing diag) {
            if (mcVersion == HostAbi.MC_1_7_10) {
                ShadowGl gl2 = Lwjgl2ShadowGl.bind(loader, diag);
                return gl2 != null ? gl2 : Lwjgl3ShadowGl.bind(mcVersion, loader, diag);
            }
            ShadowGl gl3 = Lwjgl3ShadowGl.bind(mcVersion, loader, diag);
            return gl3 != null ? gl3 : Lwjgl2ShadowGl.bind(loader, diag);
        }
    }

    /**
     * Reflective LWJGL 3 implementation of {@link ShadowGl} (Minecraft 1.21.1 and 26.1.2) resolved
     * once via {@link MethodHandle}. Uses a reusable 16-byte direct buffer for
     * {@code glGetBooleanv} so steady-state calls allocate zero heap memory.
     */
    public static final class Lwjgl3ShadowGl implements ShadowGl {
        private static final int BOOL_SCRATCH_BYTES = 16;

        private final GlCallbacks base;
        private final MethodHandle glGenFramebuffers;
        private final MethodHandle glDeleteFramebuffers;
        private final MethodHandle glGenTextures;
        private final MethodHandle glDeleteTextures;
        private final MethodHandle glTexImage2D;
        private final MethodHandle glTexParameteri;
        private final MethodHandle glTexParameterfv;
        private final MethodHandle glFramebufferTexture2D;
        private final MethodHandle glCheckFramebufferStatus;
        private final MethodHandle glReadBuffer;
        private final MethodHandle glClearColor;
        private final MethodHandle glClearDepth;
        private final MethodHandle glClear;
        private final MethodHandle glIsEnabled;
        private final MethodHandle glEnable;
        private final MethodHandle glDisable;
        private final MethodHandle glDepthMask;
        private final MethodHandle glDepthFunc;
        private final MethodHandle glColorMask;
        private final MethodHandle glPolygonOffset;
        private final MethodHandle glCullFace;
        private final MethodHandle glGetInteger;
        private final MethodHandle glGetFloat;
        private final MethodHandle glGetFloatv;
        private final MethodHandle glGetBoolean;
        private final MethodHandle glGetBooleanv;
        private final IndexedEnableHandles indexedEnable;
        private final ByteBuffer boolScratch;
        private final HostDiagRing diag;

        private Lwjgl3ShadowGl(
                GlCallbacks base,
                MethodHandle glGenFramebuffers,
                MethodHandle glDeleteFramebuffers,
                MethodHandle glGenTextures,
                MethodHandle glDeleteTextures,
                MethodHandle glTexImage2D,
                MethodHandle glTexParameteri,
                MethodHandle glTexParameterfv,
                MethodHandle glFramebufferTexture2D,
                MethodHandle glCheckFramebufferStatus,
                MethodHandle glReadBuffer,
                MethodHandle glClearColor,
                MethodHandle glClearDepth,
                MethodHandle glClear,
                MethodHandle glIsEnabled,
                MethodHandle glEnable,
                MethodHandle glDisable,
                MethodHandle glDepthMask,
                MethodHandle glDepthFunc,
                MethodHandle glColorMask,
                MethodHandle glPolygonOffset,
                MethodHandle glCullFace,
                MethodHandle glGetInteger,
                MethodHandle glGetFloat,
                MethodHandle glGetFloatv,
                MethodHandle glGetBoolean,
                MethodHandle glGetBooleanv,
                IndexedEnableHandles indexedEnable,
                HostDiagRing diag) {
            this.base = base;
            this.glGenFramebuffers = glGenFramebuffers;
            this.glDeleteFramebuffers = glDeleteFramebuffers;
            this.glGenTextures = glGenTextures;
            this.glDeleteTextures = glDeleteTextures;
            this.glTexImage2D = glTexImage2D;
            this.glTexParameteri = glTexParameteri;
            this.glTexParameterfv = glTexParameterfv;
            this.glFramebufferTexture2D = glFramebufferTexture2D;
            this.glCheckFramebufferStatus = glCheckFramebufferStatus;
            this.glReadBuffer = glReadBuffer;
            this.glClearColor = glClearColor;
            this.glClearDepth = glClearDepth;
            this.glClear = glClear;
            this.glIsEnabled = glIsEnabled;
            this.glEnable = glEnable;
            this.glDisable = glDisable;
            this.glDepthMask = glDepthMask;
            this.glDepthFunc = glDepthFunc;
            this.glColorMask = glColorMask;
            this.glPolygonOffset = glPolygonOffset;
            this.glCullFace = glCullFace;
            this.glGetInteger = glGetInteger;
            this.glGetFloat = glGetFloat;
            this.glGetFloatv = glGetFloatv;
            this.glGetBoolean = glGetBoolean;
            this.glGetBooleanv = glGetBooleanv;
            this.indexedEnable = indexedEnable;
            this.boolScratch = ByteBuffer.allocateDirect(BOOL_SCRATCH_BYTES).order(ByteOrder.nativeOrder());
            this.diag = diag;
        }

        /**
         * Binds LWJGL 3 entry points from {@code loader}, attaching optional Minecraft 26.1.2
         * {@link ManagedGlStateSync} when {@code com.mojang.blaze3d.opengl.GlStateManager} is
         * present, or returns {@code null} if unavailable.
         */
        public static Lwjgl3ShadowGl bind(ClassLoader loader, HostDiagRing diag) {
            return bind(HostAbi.MC_26_1_2, loader, diag);
        }

        /**
         * Binds LWJGL 3 core-profile entry points ({@code org.lwjgl.opengl.GL11C} through
         * {@code GL30C}, falling back to {@code GL11} through {@code GL30}) from {@code loader}
         * for both {@link HostAbi#MC_1_21_1} and {@link HostAbi#MC_26_1_2}, attaching optional
         * {@link ManagedGlStateSync} only when {@code mcVersion >= HostAbi.MC_26_1_2}.
         */
        public static Lwjgl3ShadowGl bind(int mcVersion, ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : ShaderShadowPassDriver.class.getClassLoader();
            Class<?> gl11 = loadClassPair("org.lwjgl.opengl.GL11C", "org.lwjgl.opengl.GL11", cl);
            Class<?> gl13 = loadClassPair("org.lwjgl.opengl.GL13C", "org.lwjgl.opengl.GL13", cl);
            Class<?> gl20 = loadClassPair("org.lwjgl.opengl.GL20C", "org.lwjgl.opengl.GL20", cl);
            Class<?> gl30 = loadClassPair("org.lwjgl.opengl.GL30C", "org.lwjgl.opengl.GL30", cl);
            if (gl11 == null || gl13 == null || gl20 == null || gl30 == null) {
                logInfo(diag, "SHADOW_LWJGL3_UNAVAILABLE",
                        "LWJGL 3 OpenGL classes unavailable (mcVersion=" + mcVersion + ")");
                return null;
            }
            Class<?> glClass = loadClassOptional("org.lwjgl.opengl.GL", cl);
            ManagedGlStateSync sync = ShaderGbufferBridge.bindManagedGlStateSync(mcVersion, cl, diag);
            return bindFromClasses(gl11, gl13, gl20, gl30, glClass, sync, diag);
        }

        static Lwjgl3ShadowGl bindFromClasses(
                Class<?> gl11, Class<?> gl13, Class<?> gl20, Class<?> gl30, HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, gl20, gl30, null, null, diag);
        }

        static Lwjgl3ShadowGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                ManagedGlStateSync managedSync,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, gl20, gl30, null, managedSync, diag);
        }

        static Lwjgl3ShadowGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> glCapsOwner,
                ManagedGlStateSync managedSync,
                HostDiagRing diag) {
            GlCallbacks base = Lwjgl3GlCallbacks.bindFromClasses(gl11, gl13, gl20, gl30, managedSync, diag);
            if (base == null) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            try {
                MethodHandle genFbo = pub.findStatic(gl30, "glGenFramebuffers", MethodType.methodType(int.class));
                MethodHandle delFbo = pub.findStatic(
                        gl30, "glDeleteFramebuffers", MethodType.methodType(void.class, int.class));
                MethodHandle genTex = pub.findStatic(gl11, "glGenTextures", MethodType.methodType(int.class));
                MethodHandle delTex = pub.findStatic(
                        gl11, "glDeleteTextures", MethodType.methodType(void.class, int.class));
                MethodHandle texImg = pub.findStatic(
                        gl11,
                        "glTexImage2D",
                        MethodType.methodType(
                                void.class,
                                int.class, int.class, int.class, int.class,
                                int.class, int.class, int.class, int.class, ByteBuffer.class));
                MethodHandle texParami = pub.findStatic(
                        gl11, "glTexParameteri", MethodType.methodType(void.class, int.class, int.class, int.class));
                MethodHandle texParamfv = pub.findStatic(
                        gl11, "glTexParameterfv",
                        MethodType.methodType(void.class, int.class, int.class, float[].class));
                MethodHandle fbTex2D = pub.findStatic(
                        gl30,
                        "glFramebufferTexture2D",
                        MethodType.methodType(
                                void.class, int.class, int.class, int.class, int.class, int.class));
                MethodHandle checkFb = pub.findStatic(
                        gl30, "glCheckFramebufferStatus", MethodType.methodType(int.class, int.class));
                MethodHandle readBuf = pub.findStatic(
                        gl11, "glReadBuffer", MethodType.methodType(void.class, int.class));
                MethodHandle clearCol = pub.findStatic(
                        gl11, "glClearColor",
                        MethodType.methodType(void.class, float.class, float.class, float.class, float.class));
                MethodHandle clearDep = pub.findStatic(
                        gl11, "glClearDepth", MethodType.methodType(void.class, double.class));
                MethodHandle clear = pub.findStatic(gl11, "glClear", MethodType.methodType(void.class, int.class));
                MethodHandle isEn = pub.findStatic(
                        gl11, "glIsEnabled", MethodType.methodType(boolean.class, int.class));
                MethodHandle en = pub.findStatic(gl11, "glEnable", MethodType.methodType(void.class, int.class));
                MethodHandle dis = pub.findStatic(gl11, "glDisable", MethodType.methodType(void.class, int.class));
                MethodHandle dMask = pub.findStatic(
                        gl11, "glDepthMask", MethodType.methodType(void.class, boolean.class));
                MethodHandle dFunc = pub.findStatic(
                        gl11, "glDepthFunc", MethodType.methodType(void.class, int.class));
                MethodHandle cMask = pub.findStatic(
                        gl11, "glColorMask",
                        MethodType.methodType(void.class, boolean.class, boolean.class, boolean.class, boolean.class));
                MethodHandle polyOff = pub.findStatic(
                        gl11, "glPolygonOffset", MethodType.methodType(void.class, float.class, float.class));
                MethodHandle cull = pub.findStatic(gl11, "glCullFace", MethodType.methodType(void.class, int.class));
                MethodHandle getInt = pub.findStatic(
                        gl11, "glGetInteger", MethodType.methodType(int.class, int.class));
                MethodHandle getFlt = pub.findStatic(
                        gl11, "glGetFloat", MethodType.methodType(float.class, int.class));
                MethodHandle getFltv = pub.findStatic(
                        gl11, "glGetFloatv", MethodType.methodType(void.class, int.class, float[].class));
                MethodHandle getBool = pub.findStatic(
                        gl11, "glGetBoolean", MethodType.methodType(boolean.class, int.class));
                MethodHandle getBoolv = pub.findStatic(
                        gl11, "glGetBooleanv", MethodType.methodType(void.class, int.class, ByteBuffer.class));
                IndexedEnableHandles indexed = IndexedEnableHandles.bind(
                        pub, gl30, null, glCapsOwner,
                        "OpenGL30", null, "OpenGL41", "GL_ARB_viewport_array",
                        "LWJGL3", diag);
                return new Lwjgl3ShadowGl(
                        base, genFbo, delFbo, genTex, delTex, texImg, texParami, texParamfv,
                        fbTex2D, checkFb, readBuf, clearCol, clearDep, clear, isEn, en, dis,
                        dMask, dFunc, cMask, polyOff, cull, getInt, getFlt, getFltv, getBool, getBoolv,
                        indexed, diag);
            } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
                logInfo(diag, "SHADOW_LWJGL3_BIND_FAILED", "LWJGL 3 shadow method binding failed: " + e);
                return null;
            }
        }

        @Override public void bindFramebuffer(int target, int framebuffer) { base.bindFramebuffer(target, framebuffer); }
        @Override public void drawBuffers(int[] buffers) { base.drawBuffers(buffers); }
        @Override public void useProgram(int program) { base.useProgram(program); }
        @Override public void viewport(int x, int y, int width, int height) { base.viewport(x, y, width, height); }
        @Override public void activeTexture(int textureUnit) { base.activeTexture(textureUnit); }
        @Override public void bindTexture2D(int texture) { base.bindTexture2D(texture); }
        @Override public void blitDepth(int sf, int df, int sw, int sh, int dw, int dh) {
            base.blitDepth(sf, df, sw, sh, dw, dh);
        }
        @Override public int getBoundFramebuffer() { return base.getBoundFramebuffer(); }
        @Override public int getBoundProgram() { return base.getBoundProgram(); }
        @Override public boolean getViewport(int[] out4) { return base.getViewport(out4); }

        @Override public int genFramebuffer() {
            try { return (int) glGenFramebuffers.invokeExact(); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glGenFramebuffers", t); }
        }
        @Override public void deleteFramebuffer(int framebuffer) {
            try { glDeleteFramebuffers.invokeExact(framebuffer); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glDeleteFramebuffers", t); }
        }
        @Override public int genTexture() {
            try { return (int) glGenTextures.invokeExact(); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glGenTextures", t); }
        }
        @Override public void deleteTexture(int texture) {
            try { glDeleteTextures.invokeExact(texture); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glDeleteTextures", t); }
        }
        @Override public void texImage2DNull(
                int target, int level, int internalFormat, int width, int height, int format, int type) {
            try { glTexImage2D.invokeExact(target, level, internalFormat, width, height, 0, format, type, (ByteBuffer) null); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glTexImage2D", t); }
        }
        @Override public void texParameteri(int target, int pname, int param) {
            try { glTexParameteri.invokeExact(target, pname, param); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glTexParameteri", t); }
        }
        @Override public void texParameterfv(int target, int pname, float[] params4) {
            try { glTexParameterfv.invokeExact(target, pname, params4); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glTexParameterfv", t); }
        }
        @Override public void framebufferTexture2D(
                int target, int attachment, int textarget, int texture, int level) {
            try { glFramebufferTexture2D.invokeExact(target, attachment, textarget, texture, level); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glFramebufferTexture2D", t); }
        }
        @Override public int checkFramebufferStatus(int target) {
            try { return (int) glCheckFramebufferStatus.invokeExact(target); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glCheckFramebufferStatus", t); }
        }
        @Override public void readBuffer(int mode) {
            try { glReadBuffer.invokeExact(mode); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glReadBuffer", t); }
        }
        @Override public void clearColor(float r, float g, float b, float a) {
            try { glClearColor.invokeExact(r, g, b, a); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glClearColor", t); }
        }
        @Override public void clearDepth(double depth) {
            try { glClearDepth.invokeExact(depth); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glClearDepth", t); }
        }
        @Override public void clear(int mask) {
            try { glClear.invokeExact(mask); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glClear", t); }
        }
        @Override public boolean isEnabled(int cap) {
            try { return (boolean) glIsEnabled.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glIsEnabled", t); }
        }
        @Override public void enable(int cap) {
            try { glEnable.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glEnable", t); }
        }
        @Override public void disable(int cap) {
            try { glDisable.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glDisable", t); }
        }
        @Override public boolean supportsIndexedEnable() {
            return indexedEnable != null && indexedEnable.isSupported();
        }
        @Override public boolean supportsIndexedScissor() {
            return indexedEnable != null && indexedEnable.isScissorSupported();
        }
        @Override public boolean isEnabledi(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL3 indexed capability queries are unsupported");
            }
            return indexedEnable.isEnabledi(cap, index);
        }
        @Override public void enablei(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL3 indexed capability toggles are unsupported");
            }
            indexedEnable.enablei(cap, index);
        }
        @Override public void disablei(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL3 indexed capability toggles are unsupported");
            }
            indexedEnable.disablei(cap, index);
        }
        @Override public void depthMask(boolean flag) {
            try { glDepthMask.invokeExact(flag); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glDepthMask", t); }
        }
        @Override public void depthFunc(int func) {
            try { glDepthFunc.invokeExact(func); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glDepthFunc", t); }
        }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            try { glColorMask.invokeExact(r, g, b, a); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glColorMask", t); }
        }
        @Override public void polygonOffset(float factor, float units) {
            try { glPolygonOffset.invokeExact(factor, units); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glPolygonOffset", t); }
        }
        @Override public void cullFace(int mode) {
            try { glCullFace.invokeExact(mode); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glCullFace", t); }
        }
        @Override public int getInteger(int pname) {
            try { return (int) glGetInteger.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glGetInteger", t); }
        }
        @Override public float getFloat(int pname) {
            try { return (float) glGetFloat.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glGetFloat", t); }
        }
        @Override public boolean getFloatv(int pname, float[] out) {
            if (out == null || out.length == 0) {
                return false;
            }
            try {
                glGetFloatv.invokeExact(pname, out);
                return true;
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL3.glGetFloatv", t);
            }
        }
        @Override public boolean getBoolean(int pname) {
            try { return (boolean) glGetBoolean.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL3.glGetBoolean", t); }
        }
        @Override public void getBooleanv(int pname, boolean[] out) {
            readBooleans(glGetBooleanv, boolScratch, pname, out, diag, "LWJGL3.glGetBooleanv");
        }
    }

    /**
     * Reflective LWJGL 2 implementation of {@link ShadowGl} (Minecraft 1.7.10) resolved once via
     * {@link MethodHandle}, falling back from {@code GL30} to {@code EXTFramebufferObject} and
     * {@code EXTFramebufferBlit}. Uses reusable direct NIO buffers for zero steady-state heap
     * allocation.
     */
    public static final class Lwjgl2ShadowGl implements ShadowGl {
        private static final int FLOAT_SCRATCH_FLOATS = 16;
        private static final int BOOL_SCRATCH_BYTES = 16;

        private final GlCallbacks base;
        private final MethodHandle glGenFramebuffers;
        private final MethodHandle glDeleteFramebuffers;
        private final MethodHandle glGenTextures;
        private final MethodHandle glDeleteTextures;
        private final MethodHandle glTexImage2D;
        private final MethodHandle glTexParameteri;
        private final MethodHandle glTexParameterFloatBuf;
        private final MethodHandle glFramebufferTexture2D;
        private final MethodHandle glCheckFramebufferStatus;
        private final MethodHandle glReadBuffer;
        private final MethodHandle glClearColor;
        private final MethodHandle glClearDepth;
        private final MethodHandle glClear;
        private final MethodHandle glIsEnabled;
        private final MethodHandle glEnable;
        private final MethodHandle glDisable;
        private final MethodHandle glDepthMask;
        private final MethodHandle glDepthFunc;
        private final MethodHandle glColorMask;
        private final MethodHandle glPolygonOffset;
        private final MethodHandle glCullFace;
        private final MethodHandle glGetInteger;
        private final MethodHandle glGetFloat;
        private final MethodHandle glGetFloatBuf;
        private final MethodHandle glGetBoolean;
        private final MethodHandle glGetBooleanBuf;
        private final IndexedEnableHandles indexedEnable;
        private final FloatBuffer floatScratch;
        private final ByteBuffer boolScratch;
        private final HostDiagRing diag;

        private Lwjgl2ShadowGl(
                GlCallbacks base,
                MethodHandle glGenFramebuffers,
                MethodHandle glDeleteFramebuffers,
                MethodHandle glGenTextures,
                MethodHandle glDeleteTextures,
                MethodHandle glTexImage2D,
                MethodHandle glTexParameteri,
                MethodHandle glTexParameterFloatBuf,
                MethodHandle glFramebufferTexture2D,
                MethodHandle glCheckFramebufferStatus,
                MethodHandle glReadBuffer,
                MethodHandle glClearColor,
                MethodHandle glClearDepth,
                MethodHandle glClear,
                MethodHandle glIsEnabled,
                MethodHandle glEnable,
                MethodHandle glDisable,
                MethodHandle glDepthMask,
                MethodHandle glDepthFunc,
                MethodHandle glColorMask,
                MethodHandle glPolygonOffset,
                MethodHandle glCullFace,
                MethodHandle glGetInteger,
                MethodHandle glGetFloat,
                MethodHandle glGetFloatBuf,
                MethodHandle glGetBoolean,
                MethodHandle glGetBooleanBuf,
                IndexedEnableHandles indexedEnable,
                HostDiagRing diag) {
            this.base = base;
            this.glGenFramebuffers = glGenFramebuffers;
            this.glDeleteFramebuffers = glDeleteFramebuffers;
            this.glGenTextures = glGenTextures;
            this.glDeleteTextures = glDeleteTextures;
            this.glTexImage2D = glTexImage2D;
            this.glTexParameteri = glTexParameteri;
            this.glTexParameterFloatBuf = glTexParameterFloatBuf;
            this.glFramebufferTexture2D = glFramebufferTexture2D;
            this.glCheckFramebufferStatus = glCheckFramebufferStatus;
            this.glReadBuffer = glReadBuffer;
            this.glClearColor = glClearColor;
            this.glClearDepth = glClearDepth;
            this.glClear = glClear;
            this.glIsEnabled = glIsEnabled;
            this.glEnable = glEnable;
            this.glDisable = glDisable;
            this.glDepthMask = glDepthMask;
            this.glDepthFunc = glDepthFunc;
            this.glColorMask = glColorMask;
            this.glPolygonOffset = glPolygonOffset;
            this.glCullFace = glCullFace;
            this.glGetInteger = glGetInteger;
            this.glGetFloat = glGetFloat;
            this.glGetFloatBuf = glGetFloatBuf;
            this.glGetBoolean = glGetBoolean;
            this.glGetBooleanBuf = glGetBooleanBuf;
            this.indexedEnable = indexedEnable;
            this.floatScratch = ByteBuffer.allocateDirect(FLOAT_SCRATCH_FLOATS * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
            this.boolScratch = ByteBuffer.allocateDirect(BOOL_SCRATCH_BYTES).order(ByteOrder.nativeOrder());
            this.diag = diag;
        }

        /** Binds LWJGL 2 entry points from {@code loader}, or returns {@code null} if unavailable. */
        public static Lwjgl2ShadowGl bind(ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : ShaderShadowPassDriver.class.getClassLoader();
            try {
                Class<?> gl11 = Class.forName("org.lwjgl.opengl.GL11", false, cl);
                Class<?> gl13 = Class.forName("org.lwjgl.opengl.GL13", false, cl);
                Class<?> gl20 = Class.forName("org.lwjgl.opengl.GL20", false, cl);
                Class<?> gl30 = loadClassOptional("org.lwjgl.opengl.GL30", cl);
                Class<?> extFbo = gl30 == null ? loadClassOptional("org.lwjgl.opengl.EXTFramebufferObject", cl) : null;
                Class<?> extBlit = gl30 == null ? loadClassOptional("org.lwjgl.opengl.EXTFramebufferBlit", cl) : null;
                Class<?> extDrawBuffers2 = loadClassOptional("org.lwjgl.opengl.EXTDrawBuffers2", cl);
                Class<?> glContext = loadClassOptional("org.lwjgl.opengl.GLContext", cl);
                return bindFromClasses(gl11, gl13, gl20, gl30, extFbo, extBlit, extDrawBuffers2, glContext, diag);
            } catch (ClassNotFoundException | LinkageError e) {
                logInfo(diag, "SHADOW_LWJGL2_UNAVAILABLE", "LWJGL 2 OpenGL classes unavailable: " + e);
                return null;
            }
        }

        static Lwjgl2ShadowGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> extFbo,
                Class<?> extBlit,
                HostDiagRing diag) {
            return bindFromClasses(gl11, gl13, gl20, gl30, extFbo, extBlit, null, null, diag);
        }

        static Lwjgl2ShadowGl bindFromClasses(
                Class<?> gl11,
                Class<?> gl13,
                Class<?> gl20,
                Class<?> gl30,
                Class<?> extFbo,
                Class<?> extBlit,
                Class<?> extDrawBuffers2,
                Class<?> glContext,
                HostDiagRing diag) {
            GlCallbacks base = Lwjgl2GlCallbacks.bindFromClasses(gl11, gl13, gl20, gl30, extFbo, extBlit, diag);
            if (base == null) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            MethodHandle genFbo = findStaticPair(
                    pub, gl30, "glGenFramebuffers", extFbo, "glGenFramebuffersEXT",
                    MethodType.methodType(int.class));
            MethodHandle delFbo = findStaticPair(
                    pub, gl30, "glDeleteFramebuffers", extFbo, "glDeleteFramebuffersEXT",
                    MethodType.methodType(void.class, int.class));
            MethodHandle fbTex2D = findStaticPair(
                    pub, gl30, "glFramebufferTexture2D", extFbo, "glFramebufferTexture2DEXT",
                    MethodType.methodType(void.class, int.class, int.class, int.class, int.class, int.class));
            MethodHandle checkFb = findStaticPair(
                    pub, gl30, "glCheckFramebufferStatus", extFbo, "glCheckFramebufferStatusEXT",
                    MethodType.methodType(int.class, int.class));
            if (genFbo == null || delFbo == null || fbTex2D == null || checkFb == null) {
                logInfo(diag, "SHADOW_LWJGL2_NO_FBO", "LWJGL 2 shadow FBO methods not found");
                return null;
            }
            try {
                MethodHandle genTex = pub.findStatic(gl11, "glGenTextures", MethodType.methodType(int.class));
                MethodHandle delTex = pub.findStatic(
                        gl11, "glDeleteTextures", MethodType.methodType(void.class, int.class));
                MethodHandle texImg = pub.findStatic(
                        gl11,
                        "glTexImage2D",
                        MethodType.methodType(
                                void.class,
                                int.class, int.class, int.class, int.class,
                                int.class, int.class, int.class, int.class, ByteBuffer.class));
                MethodHandle texParami = pub.findStatic(
                        gl11, "glTexParameteri", MethodType.methodType(void.class, int.class, int.class, int.class));
                MethodHandle texParamBuf = pub.findStatic(
                        gl11, "glTexParameter",
                        MethodType.methodType(void.class, int.class, int.class, FloatBuffer.class));
                MethodHandle readBuf = pub.findStatic(
                        gl11, "glReadBuffer", MethodType.methodType(void.class, int.class));
                MethodHandle clearCol = pub.findStatic(
                        gl11, "glClearColor",
                        MethodType.methodType(void.class, float.class, float.class, float.class, float.class));
                MethodHandle clearDep = pub.findStatic(
                        gl11, "glClearDepth", MethodType.methodType(void.class, double.class));
                MethodHandle clear = pub.findStatic(gl11, "glClear", MethodType.methodType(void.class, int.class));
                MethodHandle isEn = pub.findStatic(
                        gl11, "glIsEnabled", MethodType.methodType(boolean.class, int.class));
                MethodHandle en = pub.findStatic(gl11, "glEnable", MethodType.methodType(void.class, int.class));
                MethodHandle dis = pub.findStatic(gl11, "glDisable", MethodType.methodType(void.class, int.class));
                MethodHandle dMask = pub.findStatic(
                        gl11, "glDepthMask", MethodType.methodType(void.class, boolean.class));
                MethodHandle dFunc = pub.findStatic(
                        gl11, "glDepthFunc", MethodType.methodType(void.class, int.class));
                MethodHandle cMask = pub.findStatic(
                        gl11, "glColorMask",
                        MethodType.methodType(void.class, boolean.class, boolean.class, boolean.class, boolean.class));
                MethodHandle polyOff = pub.findStatic(
                        gl11, "glPolygonOffset", MethodType.methodType(void.class, float.class, float.class));
                MethodHandle cull = pub.findStatic(gl11, "glCullFace", MethodType.methodType(void.class, int.class));
                MethodHandle getInt = pub.findStatic(
                        gl11, "glGetInteger", MethodType.methodType(int.class, int.class));
                MethodHandle getFlt = pub.findStatic(
                        gl11, "glGetFloat", MethodType.methodType(float.class, int.class));
                MethodHandle getFltBuf = pub.findStatic(
                        gl11, "glGetFloat", MethodType.methodType(void.class, int.class, FloatBuffer.class));
                MethodHandle getBool = pub.findStatic(
                        gl11, "glGetBoolean", MethodType.methodType(boolean.class, int.class));
                MethodHandle getBoolBuf = pub.findStatic(
                        gl11, "glGetBoolean", MethodType.methodType(void.class, int.class, ByteBuffer.class));
                IndexedEnableHandles indexed = IndexedEnableHandles.bind(
                        pub, gl30, extDrawBuffers2, glContext,
                        "OpenGL30", "GL_EXT_draw_buffers2", "OpenGL41", "GL_ARB_viewport_array",
                        "LWJGL2", diag);
                return new Lwjgl2ShadowGl(
                        base, genFbo, delFbo, genTex, delTex, texImg, texParami, texParamBuf,
                        fbTex2D, checkFb, readBuf, clearCol, clearDep, clear, isEn, en, dis,
                        dMask, dFunc, cMask, polyOff, cull, getInt, getFlt, getFltBuf, getBool, getBoolBuf,
                        indexed, diag);
            } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
                logInfo(diag, "SHADOW_LWJGL2_BIND_FAILED", "LWJGL 2 shadow method binding failed: " + e);
                return null;
            }
        }

        @Override public void bindFramebuffer(int target, int framebuffer) { base.bindFramebuffer(target, framebuffer); }
        @Override public void drawBuffers(int[] buffers) { base.drawBuffers(buffers); }
        @Override public void useProgram(int program) { base.useProgram(program); }
        @Override public void viewport(int x, int y, int width, int height) { base.viewport(x, y, width, height); }
        @Override public void activeTexture(int textureUnit) { base.activeTexture(textureUnit); }
        @Override public void bindTexture2D(int texture) { base.bindTexture2D(texture); }
        @Override public void blitDepth(int sf, int df, int sw, int sh, int dw, int dh) {
            base.blitDepth(sf, df, sw, sh, dw, dh);
        }
        @Override public int getBoundFramebuffer() { return base.getBoundFramebuffer(); }
        @Override public int getBoundProgram() { return base.getBoundProgram(); }
        @Override public boolean getViewport(int[] out4) { return base.getViewport(out4); }

        @Override public int genFramebuffer() {
            try { return (int) glGenFramebuffers.invokeExact(); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glGenFramebuffers", t); }
        }
        @Override public void deleteFramebuffer(int framebuffer) {
            try { glDeleteFramebuffers.invokeExact(framebuffer); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glDeleteFramebuffers", t); }
        }
        @Override public int genTexture() {
            try { return (int) glGenTextures.invokeExact(); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glGenTextures", t); }
        }
        @Override public void deleteTexture(int texture) {
            try { glDeleteTextures.invokeExact(texture); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glDeleteTextures", t); }
        }
        @Override public void texImage2DNull(
                int target, int level, int internalFormat, int width, int height, int format, int type) {
            try { glTexImage2D.invokeExact(target, level, internalFormat, width, height, 0, format, type, (ByteBuffer) null); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glTexImage2D", t); }
        }
        @Override public void texParameteri(int target, int pname, int param) {
            try { glTexParameteri.invokeExact(target, pname, param); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glTexParameteri", t); }
        }
        @Override public void texParameterfv(int target, int pname, float[] params4) {
            if (params4 == null || params4.length < 4) {
                throw new IllegalArgumentException("params4 must have length >= 4");
            }
            floatScratch.clear();
            floatScratch.put(params4, 0, 4);
            floatScratch.flip();
            try { glTexParameterFloatBuf.invokeExact(target, pname, floatScratch); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glTexParameter", t); }
        }
        @Override public void framebufferTexture2D(
                int target, int attachment, int textarget, int texture, int level) {
            try { glFramebufferTexture2D.invokeExact(target, attachment, textarget, texture, level); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glFramebufferTexture2D", t); }
        }
        @Override public int checkFramebufferStatus(int target) {
            try { return (int) glCheckFramebufferStatus.invokeExact(target); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glCheckFramebufferStatus", t); }
        }
        @Override public void readBuffer(int mode) {
            try { glReadBuffer.invokeExact(mode); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glReadBuffer", t); }
        }
        @Override public void clearColor(float r, float g, float b, float a) {
            try { glClearColor.invokeExact(r, g, b, a); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glClearColor", t); }
        }
        @Override public void clearDepth(double depth) {
            try { glClearDepth.invokeExact(depth); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glClearDepth", t); }
        }
        @Override public void clear(int mask) {
            try { glClear.invokeExact(mask); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glClear", t); }
        }
        @Override public boolean isEnabled(int cap) {
            try { return (boolean) glIsEnabled.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glIsEnabled", t); }
        }
        @Override public void enable(int cap) {
            try { glEnable.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glEnable", t); }
        }
        @Override public void disable(int cap) {
            try { glDisable.invokeExact(cap); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glDisable", t); }
        }
        @Override public boolean supportsIndexedEnable() {
            return indexedEnable != null && indexedEnable.isSupported();
        }
        @Override public boolean supportsIndexedScissor() {
            return indexedEnable != null && indexedEnable.isScissorSupported();
        }
        @Override public boolean isEnabledi(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL2 indexed capability queries are unsupported");
            }
            return indexedEnable.isEnabledi(cap, index);
        }
        @Override public void enablei(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL2 indexed capability toggles are unsupported");
            }
            indexedEnable.enablei(cap, index);
        }
        @Override public void disablei(int cap, int index) {
            if (indexedEnable == null) {
                throw new UnsupportedOperationException("LWJGL2 indexed capability toggles are unsupported");
            }
            indexedEnable.disablei(cap, index);
        }
        @Override public void depthMask(boolean flag) {
            try { glDepthMask.invokeExact(flag); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glDepthMask", t); }
        }
        @Override public void depthFunc(int func) {
            try { glDepthFunc.invokeExact(func); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glDepthFunc", t); }
        }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            try { glColorMask.invokeExact(r, g, b, a); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glColorMask", t); }
        }
        @Override public void polygonOffset(float factor, float units) {
            try { glPolygonOffset.invokeExact(factor, units); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glPolygonOffset", t); }
        }
        @Override public void cullFace(int mode) {
            try { glCullFace.invokeExact(mode); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glCullFace", t); }
        }
        @Override public int getInteger(int pname) {
            try { return (int) glGetInteger.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glGetInteger", t); }
        }
        @Override public float getFloat(int pname) {
            try { return (float) glGetFloat.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glGetFloat", t); }
        }
        @Override public boolean getFloatv(int pname, float[] out) {
            if (out == null || out.length == 0) {
                return false;
            }
            int count = Math.min(out.length, floatScratch.capacity());
            floatScratch.clear();
            for (int i = 0; i < count; i++) {
                floatScratch.put(i, 0.0f);
            }
            try {
                glGetFloatBuf.invokeExact(pname, floatScratch);
            } catch (Throwable t) {
                throw wrapGlFailure(diag, "LWJGL2.glGetFloat(FloatBuffer)", t);
            }
            for (int i = 0; i < count; i++) {
                out[i] = floatScratch.get(i);
            }
            return true;
        }
        @Override public boolean getBoolean(int pname) {
            try { return (boolean) glGetBoolean.invokeExact(pname); }
            catch (Throwable t) { throw wrapGlFailure(diag, "LWJGL2.glGetBoolean", t); }
        }
        @Override public void getBooleanv(int pname, boolean[] out) {
            readBooleans(glGetBooleanBuf, boolScratch, pname, out, diag, "LWJGL2.glGetBoolean");
        }
    }

    // -----------------------------------------------------------------------
    // Reflective chunk-draw callback factory (1.7.10, 1.21.1, 26.1.2)
    // -----------------------------------------------------------------------

    /**
     * Reflective {@link MethodHandle} factory producing shadow chunk-draw bindings for Minecraft
     * {@code 1.7.10}, {@code 1.21.1}, and {@code 26.1.2} via {@link SymbolTable}. All class and
     * method identifiers are canonical Mojang/MCP names; zero obfuscated literals appear here.
     */
    public static final class ChunkDrawFactory {
        public static final String MC17_RENDER_GLOBAL = "net/minecraft/client/renderer/RenderGlobal";
        public static final String MC17_RENDER_ALL_RENDER_LISTS = "renderAllRenderLists";
        public static final String MC17_RENDER_ALL_RENDER_LISTS_DESC = "(ID)V";

        public static final String MC21_LEVEL_RENDERER = "net/minecraft/client/renderer/LevelRenderer";
        public static final String MC21_RENDER_TYPE = "net/minecraft/client/renderer/RenderType";
        public static final String MC21_RENDER_SECTION_LAYER = "renderSectionLayer";
        public static final String MC21_RENDER_SECTION_LAYER_DESC =
                "(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V";
        public static final String JOML_MATRIX4F = "org.joml.Matrix4f";

        public static final String MC26_CHUNK_SECTIONS_TO_RENDER =
                "net/minecraft/client/renderer/chunk/ChunkSectionsToRender";
        public static final String MC26_CHUNK_SECTION_LAYER_GROUP =
                "net/minecraft/client/renderer/chunk/ChunkSectionLayerGroup";
        public static final String MC26_RENDER_GROUP = "renderGroup";
        public static final String MC26_RENDER_GROUP_DESC =
                "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;"
                        + "Lcom/mojang/blaze3d/textures/GpuSampler;)V";

        private ChunkDrawFactory() {
        }

        /** Binds Minecraft 1.7.10 {@code RenderGlobal.renderAllRenderLists(int, double)}. */
        public static Mc17ChunkDrawer bind17(SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
            if (symbols == null || loader == null) {
                return null;
            }
            MethodHandle raw = bindAccessibleMethod(
                    symbols, loader, MC17_RENDER_GLOBAL,
                    MC17_RENDER_ALL_RENDER_LISTS, MC17_RENDER_ALL_RENDER_LISTS_DESC, false, diag);
            if (raw == null) {
                return null;
            }
            MethodHandle adapted = adaptHandle(
                    raw, MethodType.methodType(void.class, Object.class, int.class, double.class),
                    MC17_RENDER_GLOBAL + "." + MC17_RENDER_ALL_RENDER_LISTS, diag);
            if (adapted == null) {
                return null;
            }
            return new Mc17ChunkDrawer(adapted, diag);
        }

        /**
         * Binds Minecraft 1.21.1 {@code LevelRenderer.renderSectionLayer} (private instance method
         * taking {@code (RenderType, double, double, double, Matrix4f, Matrix4f)V}), the static
         * {@code RenderType} getters {@code solid}, {@code cutoutMipped}, {@code cutout}, and
         * {@code translucent}, and optional cached {@code org.joml.Matrix4f} constructor,
         * {@code set(float[])}, and {@code get(float[])} {@link MethodHandle}s for zero-allocation
         * shadow matrix submission via {@link Mc21ChunkDrawer#execute21}.
         */
        public static Mc21ChunkDrawer bind21(SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
            if (symbols == null || loader == null) {
                return null;
            }
            MethodHandle raw = bindAccessibleMethod(
                    symbols, loader, MC21_LEVEL_RENDERER,
                    MC21_RENDER_SECTION_LAYER, MC21_RENDER_SECTION_LAYER_DESC, false, diag);
            if (raw == null) {
                return null;
            }
            MethodHandle adapted = adaptHandle(
                    raw,
                    MethodType.methodType(
                            void.class,
                            Object.class, Object.class,
                            double.class, double.class, double.class,
                            Object.class, Object.class),
                    MC21_LEVEL_RENDERER + "." + MC21_RENDER_SECTION_LAYER,
                    diag);
            if (adapted == null) {
                return null;
            }
            String rtGetterDesc = "()L" + MC21_RENDER_TYPE + ";";
            MethodHandle solid = adaptSupplier(
                    bindAccessibleMethod(symbols, loader, MC21_RENDER_TYPE, "solid", rtGetterDesc, true, diag));
            MethodHandle cutoutMipped = adaptSupplier(
                    bindAccessibleMethod(symbols, loader, MC21_RENDER_TYPE, "cutoutMipped", rtGetterDesc, true, diag));
            MethodHandle cutout = adaptSupplier(
                    bindAccessibleMethod(symbols, loader, MC21_RENDER_TYPE, "cutout", rtGetterDesc, true, diag));
            MethodHandle translucent = adaptSupplier(
                    bindAccessibleMethod(symbols, loader, MC21_RENDER_TYPE, "translucent", rtGetterDesc, true, diag));
            if (solid == null && cutoutMipped == null && cutout == null && translucent == null) {
                logWarn(diag, "SHADOW_MC21_NO_RENDERTYPES",
                        "LevelRenderer.renderSectionLayer bound but no RenderType getters resolved");
                return null;
            }
            Class<?> p5 = raw.type().parameterType(5);
            Class<?> p6 = raw.type().parameterType(6);
            Class<?> matrixType = null;
            if (p5 == p6 && p5 != Object.class
                    && !p5.isInterface() && !Modifier.isAbstract(p5.getModifiers())) {
                matrixType = p5;
            } else if (p5 == Object.class && p6 == Object.class) {
                matrixType = loadClassOptional(JOML_MATRIX4F, loader);
            }
            MethodHandle matrixCtor = null;
            MethodHandle matrixSetter = null;
            MethodHandle matrixGetter = null;
            if (matrixType != null) {
                MethodHandles.Lookup pub = MethodHandles.publicLookup();
                MethodHandle rawCtor = findConstructorOptional(pub, matrixType, MethodType.methodType(void.class));
                MethodHandle rawSet = findVirtualOptional(
                        pub, matrixType, "set", MethodType.methodType(matrixType, float[].class));
                if (rawSet == null) {
                    rawSet = findVirtualOptional(
                            pub, matrixType, "set", MethodType.methodType(void.class, float[].class));
                }
                if (rawCtor != null && rawSet != null) {
                    matrixCtor = rawCtor.asType(MethodType.methodType(Object.class));
                    matrixSetter = rawSet.asType(MethodType.methodType(void.class, Object.class, float[].class));
                    MethodHandle rawGet = findVirtualOptional(
                            pub, matrixType, "get", MethodType.methodType(float[].class, float[].class));
                    if (rawGet != null) {
                        matrixGetter = rawGet.asType(
                                MethodType.methodType(float[].class, Object.class, float[].class));
                    }
                } else {
                    if (JOML_MATRIX4F.equals(matrixType.getName())) {
                        logInfo(diag, "SHADOW_MC21_MATRIX_UNAVAILABLE",
                                "org.joml.Matrix4f default constructor or set(float[]) unavailable");
                    }
                    matrixType = null;
                }
            }
            return new Mc21ChunkDrawer(
                    adapted,
                    solid,
                    cutoutMipped,
                    cutout,
                    translucent,
                    matrixType,
                    matrixCtor,
                    matrixSetter,
                    matrixGetter,
                    diag);
        }

        /**
         * Binds Minecraft 26.1.2 {@code ChunkSectionsToRender.renderGroup} (which opens a Blaze3D
         * {@code RenderPass} against {@code group.outputTarget()} and submits
         * {@code drawMultipleIndexed} using {@code DynamicUniforms$ChunkSectionInfo} baked by
         * {@code LevelRenderer.prepareChunkRenders(Matrix4fc)}) and resolves the
         * {@code ChunkSectionLayerGroup} enum constants ({@code OPAQUE}, {@code TRANSLUCENT},
         * optional {@code CUTOUT}, optional {@code TRIPWIRE}). On vanilla 26.1.2,
         * {@code ChunkSectionLayerGroup} defines {@code OPAQUE} ({@code SOLID} + {@code CUTOUT})
         * and {@code TRANSLUCENT} ({@code TRANSLUCENT}).
         */
        public static Mc26ChunkDrawer bind26(SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
            if (symbols == null || loader == null) {
                return null;
            }
            MethodHandle raw = bindAccessibleMethod(
                    symbols, loader, MC26_CHUNK_SECTIONS_TO_RENDER,
                    MC26_RENDER_GROUP, MC26_RENDER_GROUP_DESC, false, diag);
            if (raw == null) {
                return null;
            }
            String groupClassName = symbols.findClass(MC26_CHUNK_SECTION_LAYER_GROUP);
            if (groupClassName == null) {
                logInfo(diag, "SHADOW_MC26_NO_GROUP", "Missing mapping for " + MC26_CHUNK_SECTION_LAYER_GROUP);
                return null;
            }
            Class<?> groupClass;
            try {
                groupClass = Class.forName(groupClassName.replace('/', '.'), false, loader);
            } catch (ClassNotFoundException | LinkageError e) {
                logInfo(diag, "SHADOW_MC26_GROUP_LOAD_FAIL",
                        "Failed to load " + groupClassName + ": " + e);
                return null;
            }
            Object[] constants = groupClass.getEnumConstants();
            Object opaque = findEnumByName(constants, "OPAQUE");
            Object cutout = findEnumByName(constants, "CUTOUT");
            Object translucent = findEnumByName(constants, "TRANSLUCENT");
            Object tripwire = findEnumByName(constants, "TRIPWIRE");
            if (opaque == null && cutout == null && translucent == null) {
                logWarn(diag, "SHADOW_MC26_NO_GROUP_CONSTANTS",
                        "ChunkSectionLayerGroup enum constants OPAQUE/CUTOUT/TRANSLUCENT not found");
                return null;
            }
            MethodHandle adapted = adaptHandle(
                    raw, MethodType.methodType(void.class, Object.class, Object.class, Object.class),
                    MC26_CHUNK_SECTIONS_TO_RENDER + "." + MC26_RENDER_GROUP, diag);
            if (adapted == null) {
                return null;
            }
            return new Mc26ChunkDrawer(adapted, opaque, cutout, translucent, tripwire, diag);
        }

        private static MethodHandle adaptSupplier(MethodHandle mh) {
            if (mh == null) {
                return null;
            }
            try {
                return mh.asType(MethodType.methodType(Object.class));
            } catch (WrongMethodTypeException e) {
                return null;
            }
        }

        private static MethodHandle adaptHandle(
                MethodHandle raw, MethodType target, String label, HostDiagRing diag) {
            try {
                return raw.asType(target);
            } catch (WrongMethodTypeException e) {
                logInfo(diag, "SHADOW_METHOD_BIND_FAIL",
                        "Incompatible descriptor adapting " + label + " (" + raw.type() + " -> " + target + "): " + e);
                return null;
            }
        }

        private static Object findEnumByName(Object[] constants, String name) {
            if (constants == null) {
                return null;
            }
            for (int i = 0; i < constants.length; i++) {
                Object c = constants[i];
                if (c instanceof Enum<?> && name.equals(((Enum<?>) c).name())) {
                    return c;
                }
            }
            return null;
        }

        private static MethodHandle bindAccessibleMethod(
                SymbolTable symbols,
                ClassLoader loader,
                String owner,
                String name,
                String desc,
                boolean isStatic,
                HostDiagRing diag) {
            try {
                return symbols.bindMethod(loader, MethodHandles.publicLookup(), owner, name, desc, isStatic);
            } catch (IllegalStateException firstErr) {
                // Fall back to declared method lookup with setAccessible(true) for non-public
                // methods such as LevelRenderer.renderSectionLayer on Minecraft 1.21.1.
                String obfOwner = symbols.findClass(owner);
                SymbolTable.Entry entry = symbols.findMethod(owner, name, desc);
                if (obfOwner == null || entry == null) {
                    logInfo(diag, "SHADOW_SYM_MISSING",
                            "Unmapped shadow method " + owner + "." + name + desc);
                    return null;
                }
                String obfName = entry.name();
                String obfDesc = entry.desc().isEmpty() ? desc : entry.desc();
                try {
                    Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
                    MethodType expectedType = MethodType.fromMethodDescriptorString(obfDesc, loader);
                    Class<?>[] params = expectedType.parameterArray();
                    Method m = findDeclaredMethodHierarchy(cls, obfName, params);
                    if (m == null
                            || Modifier.isStatic(m.getModifiers()) != isStatic
                            || m.getReturnType() != expectedType.returnType()) {
                        logInfo(diag, "SHADOW_METHOD_MISSING",
                                "Shadow method not found or mismatched " + obfOwner + "." + obfName + obfDesc
                                        + ": " + firstErr);
                        return null;
                    }
                    m.setAccessible(true);
                    return MethodHandles.lookup().unreflect(m);
                } catch (ReflectiveOperationException | SecurityException | TypeNotPresentException
                        | IllegalArgumentException | LinkageError e) {
                    logInfo(diag, "SHADOW_METHOD_BIND_FAIL",
                            "Failed to bind " + owner + "." + name + desc + ": " + e);
                    return null;
                }
            }
        }

        private static Method findDeclaredMethodHierarchy(Class<?> start, String name, Class<?>[] params) {
            for (Class<?> cur = start; cur != null; cur = cur.getSuperclass()) {
                try {
                    return cur.getDeclaredMethod(name, params);
                } catch (NoSuchMethodException e) {
                    // Continue walking superclasses.
                }
            }
            return null;
        }
    }

    private static final int SCOPE_SKIP_DRAW = 1;
    private static final int SCOPE_ENTERED_PASS = 2;
    private static final int SCOPE_ENTERED_STAGE = 4;
    private static final int SCOPE_RESTORE_WINDOW = 8;
    private static final int SCOPE_PREV_INTERCEPT = 16;

    private static void enterShadowDrawWindow(
            ShaderGbufferBridge bridge,
            ShadowGl gl,
            int shadowStage,
            int shadowFbo,
            int shadowRes,
            int[] scope,
            HostDiagRing diag) {
        scope[0] = 0;
        if (bridge == null || !bridge.isEnabled()) {
            return;
        }
        int stage = ShaderGbufferBridge.isShadowStage(shadowStage)
                ? shadowStage
                : ShaderGbufferBridge.STAGE_SHADOW;
        int res = shadowRes > 0 ? shadowRes : bridge.getShadowResolution();
        if (!bridge.isInShadowPass()) {
            boolean enteredShadow;
            if (bridge.isFastHostStateRestore() && bridge.hasTrackedBoundFbo()) {
                enteredShadow = bridge.beginShadowPassFromTracked();
            } else {
                int observedDraw = gl != null ? gl.getInteger(GL_DRAW_FRAMEBUFFER_BINDING) : -1;
                enteredShadow = bridge.beginShadowPass(observedDraw);
            }
            if (!enteredShadow) {
                scope[0] = SCOPE_SKIP_DRAW;
                return;
            }
            int flags = SCOPE_ENTERED_PASS;
            try {
                if (stage != ShaderGbufferBridge.STAGE_SHADOW) {
                    bridge.beginStage(stage);
                    flags |= SCOPE_ENTERED_STAGE;
                }
                if (gl != null && res > 0) {
                    bridge.beginBypass();
                    try {
                        gl.viewport(0, 0, res, res);
                    } finally {
                        bridge.endBypass();
                    }
                }
            } catch (Throwable t) {
                try {
                    if ((flags & SCOPE_ENTERED_STAGE) != 0) {
                        bridge.endStage();
                    }
                } catch (Throwable se) {
                    recordRestoreFailure(diag, "enterShadowDrawWindow.endStage", t, null, se);
                }
                try {
                    bridge.endShadowPass();
                } catch (Throwable pe) {
                    recordRestoreFailure(diag, "enterShadowDrawWindow.endShadowPass", t, null, pe);
                }
                scope[0] = 0;
                throw rethrowUnchecked(t);
            }
            scope[0] = flags;
            return;
        }

        int flags = SCOPE_RESTORE_WINDOW | (bridge.isInterceptActive() ? SCOPE_PREV_INTERCEPT : 0);
        scope[1] = bridge.getActiveStageFbo();
        scope[2] = bridge.getActiveStageProgram();
        scope[3] = bridge.getActiveStageResolved();
        try {
            if (bridge.getCurrentStage() != stage) {
                bridge.beginStage(stage);
                flags |= SCOPE_ENTERED_STAGE;
            }
            int fbo = shadowFbo > 0 ? shadowFbo : bridge.getShadowFbo();
            bridge.ensureShadowInterceptWindow(fbo, stage);
            if (gl != null && res > 0) {
                bridge.beginBypass();
                try {
                    gl.viewport(0, 0, res, res);
                } finally {
                    bridge.endBypass();
                }
            }
        } catch (Throwable t) {
            if ((flags & SCOPE_ENTERED_STAGE) != 0) {
                try {
                    bridge.endStage();
                } catch (Throwable se) {
                    recordRestoreFailure(diag, "enterShadowDrawWindow.endStage", t, null, se);
                }
            }
            bridge.restoreInterceptWindow(
                    scope[1], scope[2], scope[3], (flags & SCOPE_PREV_INTERCEPT) != 0);
            scope[0] = 0;
            throw rethrowUnchecked(t);
        }
        scope[0] = flags;
    }

    private static void exitShadowDrawWindow(
            ShaderGbufferBridge bridge, int[] scope, HostDiagRing diag) {
        int flags = scope[0];
        scope[0] = 0;
        if (bridge == null || flags == 0 || (flags & SCOPE_SKIP_DRAW) != 0) {
            return;
        }
        Throwable first = null;
        if ((flags & SCOPE_ENTERED_STAGE) != 0) {
            try {
                bridge.endStage();
            } catch (Throwable t) {
                first = recordRestoreFailure(diag, "exitShadowDrawWindow.endStage", null, first, t);
            }
        }
        if ((flags & SCOPE_ENTERED_PASS) != 0) {
            try {
                bridge.endShadowPass();
            } catch (Throwable t) {
                first = recordRestoreFailure(diag, "exitShadowDrawWindow.endShadowPass", null, first, t);
            }
        } else if ((flags & SCOPE_RESTORE_WINDOW) != 0) {
            bridge.restoreInterceptWindow(
                    scope[1], scope[2], scope[3], (flags & SCOPE_PREV_INTERCEPT) != 0);
        }
        if (first != null) {
            throw rethrowUnchecked(first);
        }
    }

    /** Bound Minecraft 1.7.10 chunk drawer wrapping {@code RenderGlobal.renderAllRenderLists}. */
    public static final class Mc17ChunkDrawer {
        private final MethodHandle renderAllRenderLists;
        private final HostDiagRing diag;
        private final int[] interceptScope = new int[4];
        private Object activeRenderGlobal;
        private double activePartialTick;
        private ShaderGbufferBridge activeBridge;
        private ShadowGl activeGl;
        private int activeShadowFbo;
        private int activeShadowRes;
        private int activeStage = ShaderGbufferBridge.STAGE_SHADOW;
        private final ShadowDrawCallback reusableOpaque = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_SOLID;
                drawPass(activeRenderGlobal, 0, activePartialTick);
            }
        };
        private final ShadowDrawCallback reusableWater = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_WATER;
                drawPass(activeRenderGlobal, 1, activePartialTick);
            }
        };

        Mc17ChunkDrawer(MethodHandle renderAllRenderLists, HostDiagRing diag) {
            this.renderAllRenderLists = renderAllRenderLists;
            this.diag = diag;
        }

        /** Invokes {@code RenderGlobal.renderAllRenderLists(pass, partialTick)}. */
        public void drawPass(Object renderGlobal, int pass, double partialTick) {
            drawPassInternal(activeBridge, activeGl, activeStage, activeShadowFbo, activeShadowRes,
                    renderGlobal, pass, partialTick);
        }

        /**
         * Enters the shadow-stage intercept window on {@code bridge} (capturing
         * {@code GL_DRAW_FRAMEBUFFER_BINDING} when not already in a shadow pass), invokes
         * {@code RenderGlobal.renderAllRenderLists(pass, partialTick)}, and restores in {@code finally}.
         */
        public void drawPass(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                Object renderGlobal,
                int pass,
                double partialTick) {
            int fbo = bridge != null ? bridge.getShadowFbo() : 0;
            int res = bridge != null ? bridge.getShadowResolution() : 0;
            drawPassInternal(bridge, gl, shadowStage, fbo, res, renderGlobal, pass, partialTick);
        }

        private void drawPassInternal(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                int shadowFbo,
                int shadowRes,
                Object renderGlobal,
                int pass,
                double partialTick) {
            if (renderGlobal == null) {
                return;
            }
            enterShadowDrawWindow(bridge, gl, shadowStage, shadowFbo, shadowRes, interceptScope, diag);
            if ((interceptScope[0] & SCOPE_SKIP_DRAW) != 0) {
                interceptScope[0] = 0;
                return;
            }
            Throwable primary = null;
            try {
                renderAllRenderLists.invokeExact(renderGlobal, pass, partialTick);
            } catch (Throwable t) {
                primary = t;
                primary = wrapInvokeFailure(diag, "MC17.renderAllRenderLists", t);
                throw rethrowUnchecked(primary);
            } finally {
                try {
                    exitShadowDrawWindow(bridge, interceptScope, diag);
                } catch (Throwable re) {
                    if (primary == null) {
                        throw rethrowUnchecked(re);
                    }
                    recordRestoreFailure(diag, "MC17.drawPass.restore", primary, null, re);
                }
            }
        }

        /** Creates a {@link ShadowDrawBundle} bound to {@code renderGlobal} and {@code partialTick}. */
        public ShadowDrawBundle createCallbacks(final Object renderGlobal, final double partialTick) {
            if (renderGlobal == null) {
                return new ShadowDrawBundle(null, null, null);
            }
            ShadowDrawCallback opaque = new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawPass(renderGlobal, 0, partialTick);
                }
            };
            ShadowDrawCallback water = new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawPass(renderGlobal, 1, partialTick);
                }
            };
            return new ShadowDrawBundle(opaque, null, water);
        }

        /** Executes a shadow pass using reusable callbacks (zero per-frame callback allocation). */
        public boolean execute(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object renderGlobal,
                double partialTick,
                ShadowDrawCallback drawEntities) {
            if (driver == null || renderGlobal == null) {
                return false;
            }
            if (driver.isInShadowPass() || this.activeRenderGlobal != null) {
                logWarn(diag, "SHADOW_PASS_REENTRANT", "Mc17ChunkDrawer.execute ignored re-entrant invocation");
                return false;
            }
            this.activeRenderGlobal = renderGlobal;
            this.activePartialTick = partialTick;
            this.activeBridge = bridge;
            this.activeGl = gl;
            this.activeShadowFbo = driver.activeShadowFbo();
            this.activeShadowRes = driver.activeShadowResolution();
            this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            try {
                return driver.executeShadowPass(bridge, gl, reusableOpaque, null, drawEntities, reusableWater);
            } finally {
                this.activeRenderGlobal = null;
                this.activePartialTick = 0.0;
                this.activeBridge = null;
                this.activeGl = null;
                this.activeShadowFbo = 0;
                this.activeShadowRes = 0;
                this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            }
        }
    }

    /** Bound Minecraft 1.21.1 chunk drawer wrapping {@code LevelRenderer.renderSectionLayer}. */
    public static final class Mc21ChunkDrawer {
        private final MethodHandle renderSectionLayer;
        private final MethodHandle solidGetter;
        private final MethodHandle cutoutMippedGetter;
        private final MethodHandle cutoutGetter;
        private final MethodHandle translucentGetter;
        private final Class<?> matrixType;
        private final MethodHandle matrixCtor;
        private final MethodHandle matrixSetter;
        private final MethodHandle matrixGetter;
        private final HostDiagRing diag;
        private final int[] interceptScope = new int[4];
        private final float[] shadowMvScratch = new float[16];
        private final float[] shadowProjScratch = new float[16];
        private final float[] probeMvScratch = new float[16];
        private final float[] probeProjScratch = new float[16];

        private Object solidLayer;
        private Object cutoutMippedLayer;
        private Object cutoutLayer;
        private Object translucentLayer;
        private boolean layersResolved;

        // Reused org.joml.Matrix4f instances (allocated at most once per drawer for zero per-frame allocation).
        private Object reusableModelViewMatrix;
        private Object reusableProjectionMatrix;

        private Object activeLevelRenderer;
        private Object activeFrustumMatrix;
        private Object activeProjectionMatrix;
        private Object resolvedFrustumMatrix;
        private Object resolvedProjectionMatrix;
        private double activeCamX;
        private double activeCamY;
        private double activeCamZ;
        private boolean activeUseExplicitCam;
        private boolean activeUseShadowArrays;
        private boolean activeHasExplicitMvArray;
        private boolean activeHasExplicitProjArray;
        private ShaderGbufferBridge activeBridge;
        private ShadowGl activeGl;
        private int activeShadowFbo;
        private int activeShadowRes;
        private int activeStage = ShaderGbufferBridge.STAGE_SHADOW;

        private final ShadowDrawCallback reusableOpaque = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_SOLID;
                ensureLayersResolved();
                if (solidLayer == null) {
                    return;
                }
                resolveLayerMatrices(camera);
                double cx = activeUseExplicitCam ? activeCamX : camera.cameraX();
                double cy = activeUseExplicitCam ? activeCamY : camera.cameraY();
                double cz = activeUseExplicitCam ? activeCamZ : camera.cameraZ();
                drawLayer(activeLevelRenderer, solidLayer, cx, cy, cz,
                        resolvedFrustumMatrix, resolvedProjectionMatrix);
            }
        };
        private final ShadowDrawCallback reusableCutout = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_CUTOUT;
                ensureLayersResolved();
                double cx = activeUseExplicitCam ? activeCamX : camera.cameraX();
                double cy = activeUseExplicitCam ? activeCamY : camera.cameraY();
                double cz = activeUseExplicitCam ? activeCamZ : camera.cameraZ();
                if (cutoutMippedLayer != null) {
                    resolveLayerMatrices(camera);
                    drawLayer(activeLevelRenderer, cutoutMippedLayer, cx, cy, cz,
                            resolvedFrustumMatrix, resolvedProjectionMatrix);
                }
                if (cutoutLayer != null) {
                    resolveLayerMatrices(camera);
                    drawLayer(activeLevelRenderer, cutoutLayer, cx, cy, cz,
                            resolvedFrustumMatrix, resolvedProjectionMatrix);
                }
            }
        };
        private final ShadowDrawCallback reusableWater = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_WATER;
                ensureLayersResolved();
                if (translucentLayer == null) {
                    return;
                }
                resolveLayerMatrices(camera);
                double cx = activeUseExplicitCam ? activeCamX : camera.cameraX();
                double cy = activeUseExplicitCam ? activeCamY : camera.cameraY();
                double cz = activeUseExplicitCam ? activeCamZ : camera.cameraZ();
                drawLayer(activeLevelRenderer, translucentLayer, cx, cy, cz,
                        resolvedFrustumMatrix, resolvedProjectionMatrix);
            }
        };

        Mc21ChunkDrawer(
                MethodHandle renderSectionLayer,
                MethodHandle solidGetter,
                MethodHandle cutoutMippedGetter,
                MethodHandle cutoutGetter,
                MethodHandle translucentGetter,
                HostDiagRing diag) {
            this(renderSectionLayer, solidGetter, cutoutMippedGetter, cutoutGetter, translucentGetter,
                    null, null, null, null, diag);
        }

        Mc21ChunkDrawer(
                MethodHandle renderSectionLayer,
                MethodHandle solidGetter,
                MethodHandle cutoutMippedGetter,
                MethodHandle cutoutGetter,
                MethodHandle translucentGetter,
                Class<?> matrixType,
                MethodHandle matrixCtor,
                MethodHandle matrixSetter,
                MethodHandle matrixGetter,
                HostDiagRing diag) {
            this.renderSectionLayer = renderSectionLayer;
            this.solidGetter = solidGetter;
            this.cutoutMippedGetter = cutoutMippedGetter;
            this.cutoutGetter = cutoutGetter;
            this.translucentGetter = translucentGetter;
            this.matrixType = matrixType;
            this.matrixCtor = matrixCtor;
            this.matrixSetter = matrixSetter;
            this.matrixGetter = matrixGetter;
            this.diag = diag;
        }

        /**
         * Returns {@code true} when cached {@code Matrix4f} constructor and {@code set(float[])}
         * handles are available for {@link #execute21} and zero-allocation shadow matrix updates.
         */
        public boolean hasMatrixSetter() {
            return matrixCtor != null && matrixSetter != null;
        }

        private void ensureLayersResolved() {
            if (layersResolved) {
                return;
            }
            solidLayer = invokeGetter(solidGetter, "RenderType.solid");
            cutoutMippedLayer = invokeGetter(cutoutMippedGetter, "RenderType.cutoutMipped");
            cutoutLayer = invokeGetter(cutoutGetter, "RenderType.cutout");
            translucentLayer = invokeGetter(translucentGetter, "RenderType.translucent");
            layersResolved = true;
        }

        private void ensureReusableMatrices() {
            if (reusableModelViewMatrix != null && reusableProjectionMatrix != null) {
                return;
            }
            try {
                Object mv = matrixCtor.invokeExact();
                Object pr = matrixCtor.invokeExact();
                this.reusableModelViewMatrix = mv;
                this.reusableProjectionMatrix = pr;
            } catch (Throwable t) {
                throw wrapInvokeFailure(diag, "MC21.Matrix4f.<init>", t);
            }
        }

        private void populateReusableMatrix(Object target, float[] values, String label) {
            try {
                matrixSetter.invokeExact(target, values);
            } catch (Throwable t) {
                throw wrapInvokeFailure(diag, label, t);
            }
        }

        private boolean matchesMatrix(Object mat, float[] scratch, float[] expected) {
            if (matrixGetter == null || mat == null || expected == null || expected.length < 16) {
                return false;
            }
            try {
                float[] out = (float[]) matrixGetter.invokeExact(mat, scratch);
                if (out == null) {
                    return false;
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SHADOW_MC21_MATRIX_READ_FAIL", "Matrix4f.get(float[]) failed: " + t);
                return false;
            }
            for (int i = 0; i < 16; i++) {
                if (!(Math.abs(scratch[i] - expected[i]) <= 1.0e-6f)) {
                    return false;
                }
            }
            return true;
        }

        private void resolveLayerMatrices(ShadowCamera camera) {
            if (activeUseShadowArrays) {
                ensureReusableMatrices();
                if (!activeHasExplicitMvArray && camera != null) {
                    camera.copyViewMatrix(shadowMvScratch);
                }
                if (!activeHasExplicitProjArray && camera != null) {
                    camera.copyProjectionMatrix(shadowProjScratch);
                }
                populateReusableMatrix(reusableModelViewMatrix, shadowMvScratch, "MC21.Matrix4f.setModelView");
                populateReusableMatrix(reusableProjectionMatrix, shadowProjScratch, "MC21.Matrix4f.setProjection");
                resolvedFrustumMatrix = reusableModelViewMatrix;
                resolvedProjectionMatrix = reusableProjectionMatrix;
                return;
            }
            Object mv = activeFrustumMatrix;
            Object pr = activeProjectionMatrix;
            if (hasMatrixSetter() && camera != null && camera.isValid()) {
                boolean replaceBoth = false;
                if (mv != null && pr != null && matrixGetter != null && activeBridge != null
                        && matrixType != null && matrixType.isInstance(mv) && matrixType.isInstance(pr)) {
                    ShaderFrameUniforms u = activeBridge.getUniforms();
                    replaceBoth = u != null && u.hasPopulatedMatrices()
                            && matchesMatrix(mv, probeMvScratch, u.gbufferModelView)
                            && matchesMatrix(pr, probeProjScratch, u.gbufferProjection);
                }
                if (replaceBoth || mv == null || pr == null) {
                    ensureReusableMatrices();
                    if (replaceBoth || mv == null) {
                        camera.copyViewMatrix(shadowMvScratch);
                        populateReusableMatrix(
                                reusableModelViewMatrix, shadowMvScratch, "MC21.Matrix4f.setModelView");
                        mv = reusableModelViewMatrix;
                    }
                    if (replaceBoth || pr == null) {
                        camera.copyProjectionMatrix(shadowProjScratch);
                        populateReusableMatrix(
                                reusableProjectionMatrix, shadowProjScratch, "MC21.Matrix4f.setProjection");
                        pr = reusableProjectionMatrix;
                    }
                }
            }
            resolvedFrustumMatrix = mv;
            resolvedProjectionMatrix = pr;
        }

        private Object invokeGetter(MethodHandle getter, String label) {
            if (getter == null) {
                return null;
            }
            try {
                return getter.invokeExact();
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SHADOW_MC21_LAYER_FAIL", label + " failed: " + t);
                return null;
            }
        }

        /** Invokes {@code LevelRenderer.renderSectionLayer} for a single {@code RenderType}. */
        public void drawLayer(
                Object levelRenderer,
                Object renderType,
                double camX, double camY, double camZ,
                Object frustumMatrix,
                Object projectionMatrix) {
            drawLayerInternal(activeBridge, activeGl, activeStage, activeShadowFbo, activeShadowRes,
                    levelRenderer, renderType, camX, camY, camZ, frustumMatrix, projectionMatrix);
        }

        /**
         * Enters the shadow-stage intercept window on {@code bridge} (capturing
         * {@code GL_DRAW_FRAMEBUFFER_BINDING} when not already in a shadow pass), invokes
         * {@code LevelRenderer.renderSectionLayer}, and restores in {@code finally}.
         */
        public void drawLayer(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                Object levelRenderer,
                Object renderType,
                double camX, double camY, double camZ,
                Object frustumMatrix,
                Object projectionMatrix) {
            int fbo = bridge != null ? bridge.getShadowFbo() : 0;
            int res = bridge != null ? bridge.getShadowResolution() : 0;
            drawLayerInternal(bridge, gl, shadowStage, fbo, res,
                    levelRenderer, renderType, camX, camY, camZ, frustumMatrix, projectionMatrix);
        }

        private void drawLayerInternal(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                int shadowFbo,
                int shadowRes,
                Object levelRenderer,
                Object renderType,
                double camX, double camY, double camZ,
                Object frustumMatrix,
                Object projectionMatrix) {
            if (levelRenderer == null || renderType == null) {
                return;
            }
            enterShadowDrawWindow(bridge, gl, shadowStage, shadowFbo, shadowRes, interceptScope, diag);
            if ((interceptScope[0] & SCOPE_SKIP_DRAW) != 0) {
                interceptScope[0] = 0;
                return;
            }
            Throwable primary = null;
            try {
                renderSectionLayer.invokeExact(
                        levelRenderer, renderType, camX, camY, camZ, frustumMatrix, projectionMatrix);
            } catch (Throwable t) {
                primary = t;
                primary = wrapInvokeFailure(diag, "MC21.renderSectionLayer", t);
                throw rethrowUnchecked(primary);
            } finally {
                try {
                    exitShadowDrawWindow(bridge, interceptScope, diag);
                } catch (Throwable re) {
                    if (primary == null) {
                        throw rethrowUnchecked(re);
                    }
                    recordRestoreFailure(diag, "MC21.drawLayer.restore", primary, null, re);
                }
            }
        }

        /** Draws the {@code solid} terrain section layer. */
        public void drawOpaque(
                Object levelRenderer, double camX, double camY, double camZ,
                Object frustumMatrix, Object projectionMatrix) {
            ensureLayersResolved();
            drawLayer(levelRenderer, solidLayer, camX, camY, camZ, frustumMatrix, projectionMatrix);
        }

        /** Draws {@code cutoutMipped} followed by {@code cutout}. */
        public void drawCutout(
                Object levelRenderer, double camX, double camY, double camZ,
                Object frustumMatrix, Object projectionMatrix) {
            ensureLayersResolved();
            drawLayer(levelRenderer, cutoutMippedLayer, camX, camY, camZ, frustumMatrix, projectionMatrix);
            drawLayer(levelRenderer, cutoutLayer, camX, camY, camZ, frustumMatrix, projectionMatrix);
        }

        /** Draws the {@code translucent} terrain section layer. */
        public void drawWater(
                Object levelRenderer, double camX, double camY, double camZ,
                Object frustumMatrix, Object projectionMatrix) {
            ensureLayersResolved();
            drawLayer(levelRenderer, translucentLayer, camX, camY, camZ, frustumMatrix, projectionMatrix);
        }

        /** Creates a {@link ShadowDrawBundle} reading camera coordinates from {@link ShadowCamera}. */
        public ShadowDrawBundle createCallbacks(
                final Object levelRenderer, final Object frustumMatrix, final Object projectionMatrix) {
            if (levelRenderer == null) {
                return new ShadowDrawBundle(null, null, null);
            }
            ShadowDrawCallback opaque = new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawOpaque(levelRenderer, camera.cameraX(), camera.cameraY(), camera.cameraZ(),
                            frustumMatrix, projectionMatrix);
                }
            };
            ShadowDrawCallback cutout = new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawCutout(levelRenderer, camera.cameraX(), camera.cameraY(), camera.cameraZ(),
                            frustumMatrix, projectionMatrix);
                }
            };
            ShadowDrawCallback water = new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawWater(levelRenderer, camera.cameraX(), camera.cameraY(), camera.cameraZ(),
                            frustumMatrix, projectionMatrix);
                }
            };
            return new ShadowDrawBundle(opaque, cutout, water);
        }

        /** Executes a shadow pass using reusable callbacks and the active {@link ShadowCamera} position. */
        public boolean execute(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object levelRenderer,
                Object frustumMatrix,
                Object projectionMatrix,
                ShadowDrawCallback drawEntities) {
            return executeInternal(driver, bridge, gl, levelRenderer, 0.0, 0.0, 0.0, false,
                    frustumMatrix, projectionMatrix, false, null, null, drawEntities, true);
        }

        /** Executes a shadow pass using reusable callbacks and explicit camera coordinates. */
        public boolean execute(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object levelRenderer,
                double camX, double camY, double camZ,
                Object frustumMatrix,
                Object projectionMatrix,
                ShadowDrawCallback drawEntities) {
            return executeInternal(driver, bridge, gl, levelRenderer, camX, camY, camZ, true,
                    frustumMatrix, projectionMatrix, false, null, null, drawEntities, true);
        }

        /**
         * Executes a 1.21.1 shadow pass ({@code solid}, {@code cutoutMipped}, {@code cutout},
         * optional entities, and {@code translucent} after the {@code shadowtex0 -> shadowtex1}
         * copy) using column-major 4x4 {@code shadowModelView} and {@code shadowProjection} arrays
         * written into two reused {@code org.joml.Matrix4f} instances via cached
         * {@link MethodHandle}s (zero per-frame allocations). Passing {@code null} for either
         * matrix reads the corresponding matrix computed on {@link ShadowCamera}. Returns
         * {@code false} without invoking GL when {@link #hasMatrixSetter()} is {@code false} or
         * the pass is bypassed.
         */
        public boolean execute21(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object levelRenderer,
                double camX, double camY, double camZ,
                float[] shadowModelView,
                float[] shadowProjection,
                ShadowDrawCallback drawEntities) {
            return execute21(driver, bridge, gl, levelRenderer, camX, camY, camZ,
                    shadowModelView, shadowProjection, drawEntities, true);
        }

        /**
         * Executes a 1.21.1 shadow pass using reused {@code org.joml.Matrix4f} instances populated
         * from {@code shadowModelView} and {@code shadowProjection}. When
         * {@code includeTranslucent} is {@code false}, only {@code solid}, {@code cutoutMipped},
         * and {@code cutout} (plus optional {@code drawEntities}) are submitted.
         */
        public boolean execute21(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object levelRenderer,
                double camX, double camY, double camZ,
                float[] shadowModelView,
                float[] shadowProjection,
                ShadowDrawCallback drawEntities,
                boolean includeTranslucent) {
            if (shadowModelView != null && shadowModelView.length < 16) {
                throw new IllegalArgumentException("shadowModelView must have length >= 16");
            }
            if (shadowProjection != null && shadowProjection.length < 16) {
                throw new IllegalArgumentException("shadowProjection must have length >= 16");
            }
            if (driver == null || levelRenderer == null) {
                return false;
            }
            if (!hasMatrixSetter()) {
                logWarn(diag, "SHADOW_MC21_MATRIX_UNAVAILABLE",
                        "execute21 skipped: cached Matrix4f constructor/set(float[]) unavailable");
                return false;
            }
            return executeInternal(driver, bridge, gl, levelRenderer, camX, camY, camZ, true,
                    null, null, true, shadowModelView, shadowProjection, drawEntities, includeTranslucent);
        }

        private boolean executeInternal(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object levelRenderer,
                double camX, double camY, double camZ,
                boolean useExplicitCam,
                Object frustumMatrix,
                Object projectionMatrix,
                boolean useShadowArrays,
                float[] shadowModelView,
                float[] shadowProjection,
                ShadowDrawCallback drawEntities,
                boolean includeTranslucent) {
            if (driver == null || levelRenderer == null) {
                return false;
            }
            if (driver.isInShadowPass() || this.activeLevelRenderer != null) {
                logWarn(diag, "SHADOW_PASS_REENTRANT", "Mc21ChunkDrawer.execute ignored re-entrant invocation");
                return false;
            }
            this.activeLevelRenderer = levelRenderer;
            this.activeCamX = camX;
            this.activeCamY = camY;
            this.activeCamZ = camZ;
            this.activeUseExplicitCam = useExplicitCam;
            this.activeFrustumMatrix = frustumMatrix;
            this.activeProjectionMatrix = projectionMatrix;
            this.resolvedFrustumMatrix = null;
            this.resolvedProjectionMatrix = null;
            this.activeUseShadowArrays = useShadowArrays;
            this.activeHasExplicitMvArray = false;
            this.activeHasExplicitProjArray = false;
            if (useShadowArrays) {
                if (shadowModelView != null) {
                    System.arraycopy(shadowModelView, 0, shadowMvScratch, 0, 16);
                    this.activeHasExplicitMvArray = true;
                }
                if (shadowProjection != null) {
                    System.arraycopy(shadowProjection, 0, shadowProjScratch, 0, 16);
                    this.activeHasExplicitProjArray = true;
                }
            }
            this.activeBridge = bridge;
            this.activeGl = gl;
            this.activeShadowFbo = driver.activeShadowFbo();
            this.activeShadowRes = driver.activeShadowResolution();
            this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            try {
                ShadowDrawCallback opaqueCb = solidGetter != null ? reusableOpaque : null;
                ShadowDrawCallback cutoutCb = (cutoutMippedGetter != null || cutoutGetter != null)
                        ? reusableCutout
                        : null;
                ShadowDrawCallback waterCb = (includeTranslucent && translucentGetter != null)
                        ? reusableWater
                        : null;
                return driver.executeShadowPass(bridge, gl, opaqueCb, cutoutCb, drawEntities, waterCb);
            } finally {
                this.activeLevelRenderer = null;
                this.activeFrustumMatrix = null;
                this.activeProjectionMatrix = null;
                this.resolvedFrustumMatrix = null;
                this.resolvedProjectionMatrix = null;
                this.activeUseExplicitCam = false;
                this.activeUseShadowArrays = false;
                this.activeHasExplicitMvArray = false;
                this.activeHasExplicitProjArray = false;
                this.activeBridge = null;
                this.activeGl = null;
                this.activeShadowFbo = 0;
                this.activeShadowRes = 0;
                this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            }
        }
    }

    /** Bound Minecraft 26.1.2 chunk drawer wrapping {@code ChunkSectionsToRender.renderGroup}. */
    public static final class Mc26ChunkDrawer {
        private final MethodHandle renderGroup;
        private final Object opaqueGroup;
        private final Object cutoutGroup;
        private final Object translucentGroup;
        private final Object tripwireGroup;
        private final HostDiagRing diag;
        private final int[] interceptScope = new int[4];

        private Object activeSections;
        private Object activeSampler;
        private ShaderGbufferBridge activeBridge;
        private ShadowGl activeGl;
        private int activeShadowFbo;
        private int activeShadowRes;
        private int activeStage = ShaderGbufferBridge.STAGE_SHADOW;

        private final ShadowDrawCallback reusableOpaque = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_SOLID;
                drawGroup(activeSections, opaqueGroup, activeSampler);
            }
        };
        private final ShadowDrawCallback reusableCutout = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_CUTOUT;
                drawGroup(activeSections, cutoutGroup, activeSampler);
            }
        };
        private final ShadowDrawCallback reusableWater = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                activeStage = ShaderGbufferBridge.STAGE_SHADOW_WATER;
                drawGroup(activeSections, translucentGroup, activeSampler);
            }
        };

        Mc26ChunkDrawer(
                MethodHandle renderGroup,
                Object opaqueGroup,
                Object cutoutGroup,
                Object translucentGroup,
                Object tripwireGroup,
                HostDiagRing diag) {
            this.renderGroup = renderGroup;
            this.opaqueGroup = opaqueGroup;
            this.cutoutGroup = cutoutGroup;
            this.translucentGroup = translucentGroup;
            this.tripwireGroup = tripwireGroup;
            this.diag = diag;
        }

        public Object opaqueGroup() {
            return opaqueGroup;
        }

        public Object cutoutGroup() {
            return cutoutGroup;
        }

        public Object translucentGroup() {
            return translucentGroup;
        }

        public Object tripwireGroup() {
            return tripwireGroup;
        }

        /** Invokes {@code ChunkSectionsToRender.renderGroup(group, sampler)}. */
        public void drawGroup(Object sectionsToRender, Object group, Object sampler) {
            drawGroupInternal(activeBridge, activeGl, activeStage, activeShadowFbo, activeShadowRes,
                    sectionsToRender, group, sampler);
        }

        /**
         * Enters the shadow-stage intercept window on {@code bridge} (capturing
         * {@code GL_DRAW_FRAMEBUFFER_BINDING} when not already in a shadow pass), invokes
         * {@code ChunkSectionsToRender.renderGroup(group, sampler)}, and restores in {@code finally}.
         */
        public void drawGroup(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                Object sectionsToRender,
                Object group,
                Object sampler) {
            int fbo = bridge != null ? bridge.getShadowFbo() : 0;
            int res = bridge != null ? bridge.getShadowResolution() : 0;
            drawGroupInternal(bridge, gl, shadowStage, fbo, res, sectionsToRender, group, sampler);
        }

        private void drawGroupInternal(
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                int shadowStage,
                int shadowFbo,
                int shadowRes,
                Object sectionsToRender,
                Object group,
                Object sampler) {
            if (sectionsToRender == null || group == null) {
                return;
            }
            enterShadowDrawWindow(bridge, gl, shadowStage, shadowFbo, shadowRes, interceptScope, diag);
            if ((interceptScope[0] & SCOPE_SKIP_DRAW) != 0) {
                interceptScope[0] = 0;
                return;
            }
            Throwable primary = null;
            try {
                renderGroup.invokeExact(sectionsToRender, group, sampler);
            } catch (Throwable t) {
                primary = t;
                primary = wrapInvokeFailure(diag, "MC26.renderGroup", t);
                throw rethrowUnchecked(primary);
            } finally {
                try {
                    exitShadowDrawWindow(bridge, interceptScope, diag);
                } catch (Throwable re) {
                    if (primary == null) {
                        throw rethrowUnchecked(re);
                    }
                    recordRestoreFailure(diag, "MC26.drawGroup.restore", primary, null, re);
                }
            }
        }

        /** Creates a {@link ShadowDrawBundle} bound to {@code sectionsToRender} and {@code sampler}. */
        public ShadowDrawBundle createCallbacks(final Object sectionsToRender, final Object sampler) {
            if (sectionsToRender == null) {
                return new ShadowDrawBundle(null, null, null);
            }
            ShadowDrawCallback opaque = opaqueGroup == null ? null : new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawGroup(sectionsToRender, opaqueGroup, sampler);
                }
            };
            ShadowDrawCallback cutout = cutoutGroup == null ? null : new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawGroup(sectionsToRender, cutoutGroup, sampler);
                }
            };
            ShadowDrawCallback water = translucentGroup == null ? null : new ShadowDrawCallback() {
                @Override public void draw(ShadowCamera camera) {
                    drawGroup(sectionsToRender, translucentGroup, sampler);
                }
            };
            return new ShadowDrawBundle(opaque, cutout, water);
        }

        /** Executes a shadow pass using reusable callbacks (zero per-frame callback allocation). */
        public boolean execute(
                ShaderShadowPassDriver driver,
                ShaderGbufferBridge bridge,
                ShadowGl gl,
                Object sectionsToRender,
                Object sampler,
                ShadowDrawCallback drawEntities) {
            if (driver == null || sectionsToRender == null) {
                return false;
            }
            if (driver.isInShadowPass() || this.activeSections != null) {
                logWarn(diag, "SHADOW_PASS_REENTRANT", "Mc26ChunkDrawer.execute ignored re-entrant invocation");
                return false;
            }
            this.activeSections = sectionsToRender;
            this.activeSampler = sampler;
            this.activeBridge = bridge;
            this.activeGl = gl;
            this.activeShadowFbo = driver.activeShadowFbo();
            this.activeShadowRes = driver.activeShadowResolution();
            this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            try {
                return driver.executeShadowPass(
                        bridge, gl,
                        opaqueGroup != null ? reusableOpaque : null,
                        cutoutGroup != null ? reusableCutout : null,
                        drawEntities,
                        translucentGroup != null ? reusableWater : null);
            } finally {
                this.activeSections = null;
                this.activeSampler = null;
                this.activeBridge = null;
                this.activeGl = null;
                this.activeShadowFbo = 0;
                this.activeShadowRes = 0;
                this.activeStage = ShaderGbufferBridge.STAGE_SHADOW;
            }
        }
    }

    // -----------------------------------------------------------------------
    // Internal helpers
    // -----------------------------------------------------------------------

    private static void validateResolution(int resolution) {
        if (resolution < MIN_SHADOW_RESOLUTION || resolution > MAX_SHADOW_RESOLUTION) {
            throw new IllegalArgumentException(
                    "shadow resolution must be in [" + MIN_SHADOW_RESOLUTION + ", "
                            + MAX_SHADOW_RESOLUTION + "]: " + resolution);
        }
    }

    private static float sanitizeShadowDistance(float shadowDistance) {
        if (Float.isFinite(shadowDistance) && shadowDistance > 1.0e-6f && shadowDistance < 1.0e12f) {
            return shadowDistance;
        }
        return ShaderGbufferBridge.DEFAULT_SHADOW_DISTANCE;
    }

    private static float sanitizeEntityDistance(float entityDistance, float chunkDistance) {
        if (Float.isFinite(entityDistance) && entityDistance > 1.0e-6f && entityDistance < 1.0e12f) {
            return Math.min(entityDistance, chunkDistance);
        }
        return chunkDistance;
    }

    private static void copyMat4(float[] src, float[] dst, String name) {
        if (dst == null || dst.length < 16) {
            throw new IllegalArgumentException(name + " must have length >= 16");
        }
        System.arraycopy(src, 0, dst, 0, 16);
    }

    private static void setCap(ShadowGl gl, int cap, boolean enabled) {
        if (enabled) {
            gl.enable(cap);
        } else {
            gl.disable(cap);
        }
    }

    private static void setCapIndexed(ShadowGl gl, int cap, int index, boolean enabled) {
        if (enabled) {
            gl.enablei(cap, index);
        } else {
            gl.disablei(cap, index);
        }
    }

    private static void setScissorTest(ShadowGl gl, boolean indexedViewport0, boolean enabled) {
        if (indexedViewport0) {
            setCapIndexed(gl, GL_SCISSOR_TEST, 0, enabled);
        } else {
            setCap(gl, GL_SCISSOR_TEST, enabled);
        }
    }

    private static final class IndexedEnableHandles {
        private static final int MODE_NONE = 0;
        private static final int MODE_CORE = 1;
        private static final int MODE_EXT = 2;

        private static final MethodType QUERY_TYPE = MethodType.methodType(boolean.class, int.class, int.class);
        private static final MethodType TOGGLE_TYPE = MethodType.methodType(void.class, int.class, int.class);

        private final MethodHandle coreIsEnabledi;
        private final MethodHandle coreEnablei;
        private final MethodHandle coreDisablei;
        private final MethodHandle extIsEnabledi;
        private final MethodHandle extEnablei;
        private final MethodHandle extDisablei;
        private final MethodHandle getCapabilities;
        private final MethodHandle hasCoreCap;
        private final MethodHandle hasExtCap;
        private final MethodHandle hasCoreViewportArrayCap;
        private final MethodHandle hasExtViewportArrayCap;
        private final String prefix;
        private final HostDiagRing diag;

        private IndexedEnableHandles(
                MethodHandle coreIsEnabledi,
                MethodHandle coreEnablei,
                MethodHandle coreDisablei,
                MethodHandle extIsEnabledi,
                MethodHandle extEnablei,
                MethodHandle extDisablei,
                MethodHandle getCapabilities,
                MethodHandle hasCoreCap,
                MethodHandle hasExtCap,
                MethodHandle hasCoreViewportArrayCap,
                MethodHandle hasExtViewportArrayCap,
                String prefix,
                HostDiagRing diag) {
            this.coreIsEnabledi = coreIsEnabledi;
            this.coreEnablei = coreEnablei;
            this.coreDisablei = coreDisablei;
            this.extIsEnabledi = extIsEnabledi;
            this.extEnablei = extEnablei;
            this.extDisablei = extDisablei;
            this.getCapabilities = getCapabilities;
            this.hasCoreCap = hasCoreCap;
            this.hasExtCap = hasExtCap;
            this.hasCoreViewportArrayCap = hasCoreViewportArrayCap;
            this.hasExtViewportArrayCap = hasExtViewportArrayCap;
            this.prefix = prefix;
            this.diag = diag;
        }

        static IndexedEnableHandles bind(
                MethodHandles.Lookup pub,
                Class<?> gl30,
                Class<?> extDrawBuffers2,
                Class<?> capsOwner,
                String coreCapField,
                String extCapField,
                String coreViewportArrayCapField,
                String extViewportArrayCapField,
                String prefix,
                HostDiagRing diag) {
            MethodHandle cIs = gl30 != null ? findStaticOptional(pub, gl30, "glIsEnabledi", QUERY_TYPE) : null;
            MethodHandle cEn = gl30 != null ? findStaticOptional(pub, gl30, "glEnablei", TOGGLE_TYPE) : null;
            MethodHandle cDis = gl30 != null ? findStaticOptional(pub, gl30, "glDisablei", TOGGLE_TYPE) : null;
            if (cIs == null || cEn == null || cDis == null) {
                cIs = null;
                cEn = null;
                cDis = null;
            }
            MethodHandle eIs = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glIsEnabledIndexedEXT", QUERY_TYPE) : null;
            MethodHandle eEn = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glEnableIndexedEXT", TOGGLE_TYPE) : null;
            MethodHandle eDis = extDrawBuffers2 != null
                    ? findStaticOptional(pub, extDrawBuffers2, "glDisableIndexedEXT", TOGGLE_TYPE) : null;
            if (eIs == null || eEn == null || eDis == null) {
                eIs = null;
                eEn = null;
                eDis = null;
            }
            if (cIs == null && eIs == null) {
                return null;
            }
            MethodHandle getCaps = null;
            MethodHandle coreCap = null;
            MethodHandle extCap = null;
            MethodHandle coreVpCap = null;
            MethodHandle extVpCap = null;
            if (capsOwner != null) {
                try {
                    Method m = capsOwner.getMethod("getCapabilities");
                    Class<?> capsClass = m.getReturnType();
                    if (!Modifier.isStatic(m.getModifiers()) || capsClass == void.class || capsClass.isPrimitive()) {
                        return null;
                    }
                    getCaps = pub.findStatic(capsOwner, "getCapabilities", MethodType.methodType(capsClass))
                            .asType(MethodType.methodType(Object.class));
                    if (cIs != null && coreCapField != null) {
                        coreCap = findBooleanGetterOptional(pub, capsClass, coreCapField);
                    }
                    if (eIs != null && extCapField != null) {
                        extCap = findBooleanGetterOptional(pub, capsClass, extCapField);
                    }
                    if (coreCap == null && extCap == null) {
                        return null;
                    }
                    if (coreCap != null) {
                        if (coreViewportArrayCapField != null) {
                            coreVpCap = findBooleanGetterOptional(pub, capsClass, coreViewportArrayCapField);
                        }
                        if (extViewportArrayCapField != null) {
                            extVpCap = findBooleanGetterOptional(pub, capsClass, extViewportArrayCapField);
                        }
                    }
                } catch (NoSuchMethodException | IllegalAccessException | WrongMethodTypeException | LinkageError e) {
                    return null;
                }
            }
            return new IndexedEnableHandles(
                    cIs, cEn, cDis, eIs, eEn, eDis, getCaps, coreCap, extCap, coreVpCap, extVpCap, prefix, diag);
        }

        private static MethodHandle findBooleanGetterOptional(
                MethodHandles.Lookup pub, Class<?> owner, String fieldName) {
            try {
                return pub.findGetter(owner, fieldName, boolean.class)
                        .asType(MethodType.methodType(boolean.class, Object.class));
            } catch (NoSuchFieldException | IllegalAccessException | WrongMethodTypeException | LinkageError e) {
                return null;
            }
        }

        private int selectMode() {
            if (getCapabilities == null) {
                return coreIsEnabledi != null ? MODE_CORE : MODE_EXT;
            }
            try {
                Object caps = getCapabilities.invokeExact();
                if (caps == null) {
                    return MODE_NONE;
                }
                if (coreIsEnabledi != null && hasCoreCap != null && (boolean) hasCoreCap.invokeExact(caps)) {
                    return MODE_CORE;
                }
                if (extIsEnabledi != null && hasExtCap != null && (boolean) hasExtCap.invokeExact(caps)) {
                    return MODE_EXT;
                }
                return MODE_NONE;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return MODE_NONE;
            }
        }

        boolean isSupported() {
            return selectMode() != MODE_NONE;
        }

        boolean isScissorSupported() {
            if (getCapabilities == null || coreIsEnabledi == null || hasCoreCap == null) {
                return false;
            }
            if (hasCoreViewportArrayCap == null && hasExtViewportArrayCap == null) {
                return false;
            }
            try {
                Object caps = getCapabilities.invokeExact();
                if (caps == null || !(boolean) hasCoreCap.invokeExact(caps)) {
                    return false;
                }
                return (hasCoreViewportArrayCap != null && (boolean) hasCoreViewportArrayCap.invokeExact(caps))
                        || (hasExtViewportArrayCap != null && (boolean) hasExtViewportArrayCap.invokeExact(caps));
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return false;
            }
        }

        boolean isEnabledi(int cap, int index) {
            int mode = selectMode();
            MethodHandle h = mode == MODE_CORE ? coreIsEnabledi : (mode == MODE_EXT ? extIsEnabledi : null);
            if (h == null) {
                throw new UnsupportedOperationException(prefix + " indexed capability queries are unsupported");
            }
            try {
                return (boolean) h.invokeExact(cap, index);
            } catch (Throwable t) {
                String name = mode == MODE_CORE ? ".glIsEnabledi" : ".glIsEnabledIndexedEXT";
                throw wrapGlFailure(diag, prefix + name, t);
            }
        }

        void enablei(int cap, int index) {
            int mode = selectMode();
            MethodHandle h = mode == MODE_CORE ? coreEnablei : (mode == MODE_EXT ? extEnablei : null);
            if (h == null) {
                throw new UnsupportedOperationException(prefix + " indexed capability toggles are unsupported");
            }
            try {
                h.invokeExact(cap, index);
            } catch (Throwable t) {
                String name = mode == MODE_CORE ? ".glEnablei" : ".glEnableIndexedEXT";
                throw wrapGlFailure(diag, prefix + name, t);
            }
        }

        void disablei(int cap, int index) {
            int mode = selectMode();
            MethodHandle h = mode == MODE_CORE ? coreDisablei : (mode == MODE_EXT ? extDisablei : null);
            if (h == null) {
                throw new UnsupportedOperationException(prefix + " indexed capability toggles are unsupported");
            }
            try {
                h.invokeExact(cap, index);
            } catch (Throwable t) {
                String name = mode == MODE_CORE ? ".glDisablei" : ".glDisableIndexedEXT";
                throw wrapGlFailure(diag, prefix + name, t);
            }
        }
    }

    private static void clearShadowTarget(
            ShadowGl gl,
            boolean hasColorAttachments,
            boolean fast,
            float[] fogColor,
            float[] savedClearColor,
            HostDiagRing diag) {
        boolean savedHasClearColor = false;
        float savedClearDepth = 1.0f;
        if (fast) {
            if (hasColorAttachments) {
                savedClearColor[0] = (fogColor != null && fogColor.length >= 3 && Float.isFinite(fogColor[0])) ? fogColor[0] : 0.0f;
                savedClearColor[1] = (fogColor != null && fogColor.length >= 3 && Float.isFinite(fogColor[1])) ? fogColor[1] : 0.0f;
                savedClearColor[2] = (fogColor != null && fogColor.length >= 3 && Float.isFinite(fogColor[2])) ? fogColor[2] : 0.0f;
                savedClearColor[3] = 0.0f;
                savedHasClearColor = true;
            }
        } else {
            if (hasColorAttachments) {
                savedClearColor[0] = 0.0f;
                savedClearColor[1] = 0.0f;
                savedClearColor[2] = 0.0f;
                savedClearColor[3] = 0.0f;
                savedHasClearColor = gl.getFloatv(GL_COLOR_CLEAR_VALUE, savedClearColor);
            }
            savedClearDepth = gl.getFloat(GL_DEPTH_CLEAR_VALUE);
        }
        boolean mutatedClearColor = false;
        boolean mutatedClearDepth = false;
        Throwable clearFailure = null;
        try {
            if (hasColorAttachments && savedHasClearColor) {
                mutatedClearColor = true;
                gl.clearColor(1.0f, 1.0f, 1.0f, 0.0f);
                mutatedClearDepth = !fast;
                gl.clearDepth(1.0);
                gl.clear(GL_DEPTH_BUFFER_BIT | GL_COLOR_BUFFER_BIT);
            } else {
                if (hasColorAttachments) {
                    logWarn(diag, "SHADOW_CLEAR_COLOR_QUERY_UNSUPPORTED",
                            "ShadowGl.getFloatv(GL_COLOR_CLEAR_VALUE) returned false; "
                                    + "skipping shadow color clear to preserve host clear color");
                }
                mutatedClearDepth = !fast;
                gl.clearDepth(1.0);
                gl.clear(GL_DEPTH_BUFFER_BIT);
            }
        } catch (Throwable t) {
            clearFailure = t;
            throw rethrowUnchecked(t);
        } finally {
            Throwable restoreFailure = null;
            if (mutatedClearColor) {
                try {
                    gl.clearColor(
                            savedClearColor[0], savedClearColor[1], savedClearColor[2], savedClearColor[3]);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.clearColor", clearFailure, restoreFailure, t);
                }
            }
            if (mutatedClearDepth) {
                try {
                    gl.clearDepth(savedClearDepth);
                } catch (Throwable t) {
                    restoreFailure = recordRestoreFailure(
                            diag, "executeShadowPass.clearDepth", clearFailure, restoreFailure, t);
                }
            }
            if (clearFailure == null && restoreFailure != null) {
                throw rethrowUnchecked(restoreFailure);
            }
        }
    }

    private static void bindShadowFramebuffer(
            ShaderGbufferBridge bridge, ShadowGl gl, int target, int framebuffer) {
        gl.bindFramebuffer(target, framebuffer);
        if (bridge != null) {
            bridge.noteTrackedFramebufferBind(target, framebuffer);
        }
        ManagedGlStateSync sync = bridge != null ? bridge.getManagedGlStateSync() : null;
        if (sync != null) {
            sync.bindFramebuffer(target, framebuffer);
        }
    }

    private static void useShadowProgram(
            ShaderGbufferBridge bridge, ShadowGl gl, int previousProgram, int newProgram) {
        gl.useProgram(newProgram);
        ManagedGlStateSync sync = bridge != null ? bridge.getManagedGlStateSync() : null;
        if (sync != null) {
            sync.useProgram(newProgram);
            ShaderGbufferBridge.clearCachedProgramIfNeeded(sync, previousProgram, newProgram);
        }
    }

    private static void restoreReadDrawFbos(ShadowGl gl, int savedReadFbo, int savedDrawFbo, HostDiagRing diag) {
        restoreReadDrawFbos(null, gl, savedReadFbo, savedDrawFbo, diag);
    }

    private static void restoreReadDrawFbos(
            ShaderGbufferBridge bridge, ShadowGl gl, int savedReadFbo, int savedDrawFbo, HostDiagRing diag) {
        ManagedGlStateSync sync = bridge != null ? bridge.getManagedGlStateSync() : null;
        if (savedReadFbo == savedDrawFbo) {
            bindShadowFramebuffer(bridge, gl, GL_FRAMEBUFFER, savedDrawFbo);
            return;
        }
        Throwable first = null;
        try {
            bindShadowFramebuffer(bridge, gl, GL_READ_FRAMEBUFFER, savedReadFbo);
        } catch (Throwable t) {
            first = recordRestoreFailure(diag, "restoreReadDrawFbos.read", null, first, t);
        }
        try {
            bindShadowFramebuffer(bridge, gl, GL_DRAW_FRAMEBUFFER, savedDrawFbo);
        } catch (Throwable t) {
            first = recordRestoreFailure(diag, "restoreReadDrawFbos.draw", null, first, t);
        }
        if (first != null) {
            throw rethrowUnchecked(first);
        }
    }

    private static void readBooleans(
            MethodHandle handle,
            ByteBuffer scratch,
            int pname,
            boolean[] out,
            HostDiagRing diag,
            String callName) {
        if (out == null || out.length == 0) {
            return;
        }
        int count = Math.min(out.length, scratch.capacity());
        scratch.clear();
        for (int i = 0; i < count; i++) {
            scratch.put(i, (byte) 0);
        }
        try {
            handle.invokeExact(pname, scratch);
        } catch (Throwable t) {
            throw wrapGlFailure(diag, callName, t);
        }
        for (int i = 0; i < count; i++) {
            out[i] = scratch.get(i) != 0;
        }
    }

    private static Class<?> loadClassOptional(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Class<?> loadClassPair(String primary, String fallback, ClassLoader loader) {
        Class<?> cls = loadClassOptional(primary, loader);
        return cls != null ? cls : loadClassOptional(fallback, loader);
    }

    private static MethodHandle findConstructorOptional(
            MethodHandles.Lookup lookup, Class<?> owner, MethodType type) {
        try {
            return lookup.findConstructor(owner, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
            return null;
        }
    }

    private static MethodHandle findVirtualOptional(
            MethodHandles.Lookup lookup, Class<?> owner, String name, MethodType type) {
        try {
            return lookup.findVirtual(owner, name, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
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
        if (fallback != null) {
            return findStaticOptional(lookup, fallback, fallbackName, type);
        }
        return null;
    }

    private static MethodHandle findStaticOptional(
            MethodHandles.Lookup lookup, Class<?> owner, String name, MethodType type) {
        try {
            return lookup.findStatic(owner, name, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
            return null;
        }
    }

    private static Throwable recordRestoreFailure(
            HostDiagRing diag, String site, Throwable primary, Throwable firstRestore, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        logWarn(diag, "SHADOW_RESTORE_FAILED", site + " failed: " + t);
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

    private static RuntimeException wrapGlFailure(HostDiagRing diag, String callName, Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        logWarn(diag, "SHADOW_GL_CALL_FAILED", callName + " failed: " + t);
        if (t instanceof RuntimeException) {
            return (RuntimeException) t;
        }
        return new IllegalStateException(callName + " failed", t);
    }

    private static RuntimeException wrapInvokeFailure(HostDiagRing diag, String callName, Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        logWarn(diag, "SHADOW_DRAW_FAILED", callName + " failed: " + t);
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
        return new IllegalStateException("Unexpected shadow pass failure", t);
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
