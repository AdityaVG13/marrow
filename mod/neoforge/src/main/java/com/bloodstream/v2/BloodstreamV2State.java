package com.bloodstream.v2;

import com.bloodstream.core.BloodState;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import org.joml.Matrix4f;

/**
 * Shared render-thread v2 pipeline state: current phase, installed/bypass flags and
 * the active predicate that makes the whole v2 path a 0-cost no-op when OFF/vanilla-peek.
 */
public final class BloodstreamV2State {
    public enum Phase { IDLE, SHADOW, GBUFFER, WATER, FULLSCREEN, FORWARD_OPAQUE, FORWARD_WATER, V3_OPAQUE, V3_WATER }

    public static volatile Phase phase = Phase.IDLE;
    public static volatile boolean v2Installed = false;
    public static volatile boolean shadowChunkDirty = true;
    public static volatile double shadowFocusX = 0.0, shadowFocusZ = 0.0;
    public static volatile float shadowFocusRadius = 112f;
    public static volatile boolean bypassed = false;
    public static volatile boolean translucentRenderedThisFrame = false;
    /** Active v4 per-pack shader slug (e.g. "bsl", "comp-reimagined"), or null to use generic shaders-v3. */
    public static volatile String activePackSlug = null;
    /** Monotonic epoch incremented on shader reload so MixinShaderChunkRenderer drops cached per-slug programs. */
    public static volatile int shaderReloadEpoch = 0;

    private static final String SODIUM_PROBE = "net/caffeinemc/mods/sodium/client/render/SodiumWorldRenderer.class";
    private static final String IRIS_PROBE = "net/irisshaders/iris/Iris.class";
    private static final String RENDERER_MODE = System.getProperty("bloodstream.renderer", "auto");
    private static final boolean V4_PACKS_ENABLED = !"false".equalsIgnoreCase(
            System.getProperty("bloodstream.v4packs", "true").trim());

    private BloodstreamV2State() {}

    /** Classloader-resource probe: Sodium present AND Iris absent. Never calls Class.forName. */
    public static boolean probeMixinsEnabled() {
        try {
            ClassLoader cl = BloodstreamV2State.class.getClassLoader();
            if (cl == null) cl = Thread.currentThread().getContextClassLoader();
            if (cl == null) return false;
            boolean sodium = cl.getResource(SODIUM_PROBE) != null;
            boolean iris = cl.getResource(IRIS_PROBE) != null;
            return sodium && !iris;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * True iff the v2 full-pipeline path must run this frame. Returns false when the mod is
     * disabled, vanilla-peek is on, forceV1 is set, or the pipeline is idle (pack slot 0 with
     * no transition and no split-screen), so Sodium's vanilla shader path is untouched.
     */
    public static boolean isActive() {
        BloodState s = BloodState.get();
        return v2Installed
                && !bypassed
                && s.isInitialized()
                && !s.knobs().forceV1
                && !s.vanillaPeek()
                && (s.activePackIndex() > 0 || s.transitionProgress() < 0.999f || s.splitScreen());
    }

    public static boolean isShadowPass() {
        return phase == Phase.SHADOW;
    }

    /** True when the next frame needs the full transition/split/vanilla-bypass shader programs. */
    public static boolean isTransitionOrSplit() {
        BloodState s = BloodState.get();
        return s.transitionProgress() < 0.999f || s.splitScreen() || s.vanillaPeek() || s.activePackIndex() == 0;
    }

    private static String rendererMode() {
        return RENDERER_MODE == null ? "auto" : RENDERER_MODE.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Forward+ renderer selection via -Dbloodstream.renderer=v3|forward|deferred|auto.
     * Default "auto" uses forward for flash (0) and v3 HDR Forward+ for pulse..overdrive (1..4).
     */
    public static boolean isForwardMode() {
        String m = rendererMode();
        if (m.equals("deferred")) return false;
        if (m.equals("forward") || m.equals("v3")) return true;
        return true;
    }

    /**
     * Bloodstream v3 HDR Forward+ (4-level bloom, 0.5x 3D clouds, 2048/4096 cached shadows).
     * True when forward mode is active and profile >= 1 (or -Dbloodstream.renderer=v3 is explicit).
     */
    public static boolean isV3HdrMode() {
        String m = rendererMode();
        if (m.equals("deferred") || m.equals("forward")) return false;
        if (m.equals("v3")) return true;
        return isForwardMode() && BloodState.get().profile() >= 1;
    }

    /** True when v4 per-pack dedicated shader overrides (-Dbloodstream.v4packs, default true) are enabled. */
    public static boolean isV4PacksEnabled() {
        return V4_PACKS_ENABLED;
    }

    /** Maps a pack rank (and optional canonical id) to its shaders-packs/<slug>/ directory name, or null. */
    public static String packSlugFor(int rank, String id) {
        if (!V4_PACKS_ENABLED) return null;
        if (id != null && !id.isEmpty()) {
            String lower = id.trim().toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("complementary-reimagined") || lower.equals("01_complementary-reimagined")) {
                return "comp-reimagined";
            }
            if (lower.equals("complementary-unbound") || lower.equals("02_complementary-unbound")) {
                return "comp-unbound";
            }
            if (lower.equals("bsl-shaders") || lower.equals("03_bsl-shaders")) {
                return "bsl";
            }
            if (lower.equals("bliss-shader") || lower.equals("06_bliss-shader")) {
                return "bliss";
            }
            if (lower.equals("makeup-ultra-fast-shaders") || lower.equals("07_makeup-ultra-fast-shaders")) {
                return "makeup";
            }
            if (lower.equals("mellow") || lower.equals("09_mellow")) {
                return "mellow";
            }
            if (!lower.startsWith("slot-")) return null;
        }
        return switch (rank) {
            case 1 -> "comp-reimagined";
            case 2 -> "comp-unbound";
            case 3 -> "bsl";
            case 6 -> "bliss";
            case 7 -> "makeup";
            case 9 -> "mellow";
            default -> null;
        };
    }

    public static String packSlugFor(int rank) {
        return packSlugFor(rank, null);
    }

    public static void markShadowDirty() {
        shadowChunkDirty = true;
    }

    /** Focus region for shadow-cache invalidation (camera x/z + shadowDist + margin). */
    public static void setShadowFocus(double x, double z, float radius) {
        shadowFocusX = x;
        shadowFocusZ = z;
        shadowFocusRadius = radius;
    }

    /** Only invalidate the shadow cache when the rebuilt block is within shadow reach. */
    public static void markShadowDirtyNear(int blockX, int blockZ) {
        double dx = blockX - shadowFocusX;
        double dz = blockZ - shadowFocusZ;
        double r = Math.min(shadowFocusRadius, 96.0);
        if (dx * dx + dz * dz <= r * r) shadowChunkDirty = true;
    }

    public static void setBypassed(boolean b) {
        bypassed = b;
    }

    public static void clearFrame() {
        phase = Phase.IDLE;
        translucentRenderedThisFrame = false;
    }

    /** Per-frame render context captured at the head of LevelRenderer.renderLevel. */
    public static final class FrameCtx {
        public final DeltaTracker delta;
        public final Camera camera;
        public final Matrix4f modelMatrix;
        public final Matrix4f projectionMatrix;

        public FrameCtx(DeltaTracker delta, Camera camera, Matrix4f modelMatrix, Matrix4f projectionMatrix) {
            this.delta = delta;
            this.camera = camera;
            this.modelMatrix = modelMatrix;
            this.projectionMatrix = projectionMatrix;
        }
    }
}
