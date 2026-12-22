package com.bloodstream.v2;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.PackEntry;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.caffeinemc.mods.sodium.client.gl.device.RenderDevice;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Bloodstream v2 full-pipeline renderer (real shadow map, MRT G-buffer deferred PBR,
 * refracted water, volumetric composite, bloom, final grading). One 1,792-byte std140
 * BloodUbo is filled once per frame and shared by all v2 shaders via uniform block binding 0.
 */
public final class BloodstreamV2Pipeline {
    private static final Logger LOG = LogUtils.getLogger();
    private static volatile BloodstreamV2Pipeline INSTANCE;

    public static final int UBO_BYTES = 1792;
    private static final String VERTEX_SHADER = "fullscreen.vsh";

    private static final int GL_TEXTURE_BORDER_COLOR = 0x1004;
    private static final int GL_TEXTURE_COMPARE_MODE = 0x884C;
    private static final int GL_TEXTURE_COMPARE_FUNC = 0x884D;
    private static final int GL_COMPARE_REF_TO_TEXTURE = 0x884E;
    private static final int GL_CLAMP_TO_BORDER = 0x812D;
    private static final int GL_DEPTH_COMPONENT24 = 0x81A6;
    private static final int GL_HALF_FLOAT = 0x140B;
    private static final int PACK_NOISE_MAX_BYTES = 16 * 1024 * 1024;
    // Fixed v3/v4 fullscreen sampler bindings (uBloom remains on unit 4 to match shaders-v3 & bloom_up.fsh).
    private static final String[] V3_FULLSCREEN_SAMPLERS = {
            "uHdr", "uBloom", "uNoise", "uSkyClouds", "uOpaqueHdr", "uOpaqueDepth", "uPackNoise", "uPackAux"
    };
    private static final int[] V3_FULLSCREEN_UNITS = {0, 4, 7, 8, 9, 10, 11, 12};

    private static final float[] CLEAR0 = {0f, 0f, 0f, 0f};
    private static final float[] CLEAR1 = {0.5f, 1.0f, 0.5f, 0f};
    private static final float[] CLEAR2 = {0f, 1.0f, 1.0f, 0f};
    private static final float[] CLEAR_HDR = {0f, 0f, 0f, 1f};
    private static final float[][] CLEARS = {CLEAR0, CLEAR1, CLEAR2};

    private final Minecraft mc;
    private final Path gameDir;
    private final Path atlasDir;
    private final Path shadersV2Dir;
    private final Path shadersFwdDir;
    private final Path shadersV3Dir;
    private final Path shadersPacksDir;
    private final Path packNoiseDir;
    private final Path texturesDir;

    private boolean disposed = false;
    private volatile boolean healthy = true;
    private boolean glInitTried = false;
    private boolean glReady = false;
    private boolean failedLogged = false;

    // Shared UBO
    private int uboId = 0;
    private final ByteBuffer uboBuf = MemoryUtil.memAlloc(UBO_BYTES).order(ByteOrder.nativeOrder());

    // Fullscreen
    private int vao = 0;
    private int progDeferred = 0, progComposite = 0, progBloomDown = 0, progBloomUp = 0, progFinal = 0, progFlashFinal = 0;
    private int progSkyTrans = 0;
    private int progSkyFast = 0;
    private int locBloomParamsDown = -1, locBloomParamsUp = -1;
    private int progV3CloudsHalf = 0, progV3SkyFull = 0, progV3BloomDown = 0, progV3BloomUp = 0, progV3Final = 0, progV3FinalFast = 0;
    private int locV3BloomParamsDown = -1, locV3BloomParamsUp = -1;
    private volatile int progV4Transition = 0;
    private int locV4TransReproj = -1;
    // v4 per-pack compiled fullscreen program cache (key: "<slug>/<fsh>", value 0 = no override / failed).
    private final Map<String, Integer> v4PackProgs = new HashMap<>();
    private String lastPackProgSlug = null;
    private int curPackClouds = 0, curPackSky = 0, curPackFinal = 0, curPackFinalFast = 0;

    // LUT + black + per-pack external noise textures (value 0 = fallback to noiseTex)
    private int noiseTex = 0, todAtlasTex = 0, gradeAtlasTex = 0, blackTex = 0;
    private int noiseTexSize = 256, lastUploadedWidth = 256;
    private final Map<String, Integer> packNoiseCache = new HashMap<>();
    private final Map<String, Integer> packNoiseSizeCache = new HashMap<>();
    private final Map<String, Integer> packAuxCache = new HashMap<>();
    private String lastNoiseSlug = null;
    private int activePackNoiseTex = 0, activePackNoiseSize = 256;
    private int activePackAuxTex = 0;

    // Targets (w x h)
    private int width = 0, height = 0, rw = 0, rh = 0, sceneDepthTex = 0;
    private boolean targetsReady = false;
    private int gbufferFbo = 0, colortex0 = 0, colortex1 = 0, colortex2 = 0;
    private int depth1Fbo = 0, depth1Tex = 0;
    private int hdrTex = 0, hdrFbo = 0, hdrDepthFbo = 0;
    private int hdrCopyTex = 0, hdrCopyFbo = 0;
    private int bloomQuarterFbo = 0, bloomQuarterTex = 0, bloomQuarterW = 1, bloomQuarterH = 1;
    private int bloomEighthFbo = 0, bloomEighthTex = 0, bloomEighthW = 1, bloomEighthH = 1;
    private int flashOutFbo = 0, flashOutTex = 0;

    // Lazy v3 HDR Forward+ targets (never owns/deletes main.getDepthTextureId())
    private int v3Width = 0, v3Height = 0, v3AttachedDepthTex = 0;
    private boolean v3TargetsReady = false;
    private int v3HdrTex = 0, v3HdrDepthFbo = 0;
    private int v3ReflTex = 0, v3ReflFbo = 0;
    private int v3OpaqueDepthTex = 0, v3OpaqueDepthFbo = 0, v3OpaqueDepthFmt = 0;
    private boolean v3SnapshotReady = false, v3SnapshotChecked = false, v3SnapshotErrorLogged = false;
    private int skyHalfTex = 0, skyHalfFbo = 0, skyHalfW = 1, skyHalfH = 1;
    private int bloom1Tex = 0, bloom1Fbo = 0, bloom1W = 1, bloom1H = 1;
    private int bloom2Tex = 0, bloom2Fbo = 0, bloom2W = 1, bloom2H = 1;
    private int bloom3Tex = 0, bloom3Fbo = 0, bloom3W = 1, bloom3H = 1;
    private int bloom4Tex = 0, bloom4Fbo = 0, bloom4W = 1, bloom4H = 1;
    private int bloom5Tex = 0, bloom5Fbo = 0, bloom5W = 1, bloom5H = 1;
    private int bloom6Tex = 0, bloom6Fbo = 0, bloom6W = 1, bloom6H = 1;

    // Seamless v4 post-tonemap transition snapshots (RGBA8, GL_LINEAR, CLAMP_TO_EDGE)
    private static final boolean V4_TRANS_ENABLED = !"false".equalsIgnoreCase(
            System.getProperty("bloodstream.v4trans", "true").trim());
    private int v4PrevFrameTex = 0, v4PrevFrameFbo = 0;
    private int v4CurFrameTex = 0, v4CurFrameFbo = 0;
    private int v4TransW = 0, v4TransH = 0;
    private boolean v4TransTargetsReady = false;
    private int v4LastRenderedPack = -1;
    private volatile boolean v4PrevValid = false;
    private final Matrix4f v4PrevMv = new Matrix4f();
    private final Matrix4f v4PrevProj = new Matrix4f();
    private final Matrix4f v4TmpView = new Matrix4f();
    private final Matrix4f v4TmpProj = new Matrix4f();
    private final Matrix4f v4TmpReproj = new Matrix4f();
    private final float[] v4TmpReprojArr = new float[16];
    private volatile boolean v4TransActive = false;
    private volatile boolean v4TransVanilla = false;
    private int v4TransTargetPack = -1;
    private boolean v4LastCompValid = false;
    private final Matrix4f v4LastCompMv = new Matrix4f();
    private final Matrix4f v4LastCompProj = new Matrix4f();
    private boolean v4UboSuppressedTrans = false;

    private void resetV4TransState() {
        v4TransActive = false;
        v4TransVanilla = false;
        v4TransTargetPack = -1;
        v4LastCompValid = false;
    }

    /** Promotes the previous frame's composited transition image into v4PrevFrameTex for seamless mid-sweep retargeting. */
    private void retargetV4Transition(int newPack) {
        if (v4LastCompValid && v4TransTargetsReady) {
            int tmpTex = v4PrevFrameTex; v4PrevFrameTex = v4CurFrameTex; v4CurFrameTex = tmpTex;
            int tmpFbo = v4PrevFrameFbo; v4PrevFrameFbo = v4CurFrameFbo; v4CurFrameFbo = tmpFbo;
            v4PrevMv.set(v4LastCompMv);
            v4PrevProj.set(v4LastCompProj);
            v4PrevValid = true;
            v4LastCompValid = false;
        }
        v4TransTargetPack = newPack;
    }
    private volatile WeakReference<ClientLevel> v4LastLevel = new WeakReference<>(null);
    private volatile int v4LastDim = -9;

    // Shadow map + dirty-driven cache
    private int shadowFbo = 0, shadowTex = 0, shadowAllocRes = 0;
    private boolean shadowValid = false;
    private int cachedShadowRes = 0, cachedShadowDim = -9;
    private float cachedShadowDist = -1f;
    private float cachedShadowDistortion = Float.NaN;
    private double cachedCamX = 0, cachedCamY = 0, cachedCamZ = 0;
    private float cachedSunAngle = 0f;
    private float cachedSunPathRot = Float.NaN;
    private final float[] cachedShadowMV = new float[16];
    private final float[] cachedShadowProj = new float[16];
    private final float[] cachedShadowMatrix = new float[16];
    private final float[] cachedShadowMatrixInv = new float[16];
    private final float[] frameShadowMV = new float[16];
    private final float[] frameShadowProj = new float[16];
    private final float[] frameShadowMatrix = new float[16];
    private final float[] frameShadowMatrixInv = new float[16];
    private boolean shadowRefreshThisFrame = false;
    private long frameCounter = 0L;
    private long shadowLastFrame = -100L;
    private int lastProfile = -1, lastDim = -9, lastPack = -1;

    // Per-frame state
    private final long startNs = System.nanoTime();
    private boolean activeThisFrame = false;
    private boolean forwardThisFrame = false;
    private boolean v3ThisFrame = false;
    private boolean v3HasBloom = false;
    private float v3SunPathRotDeg = -30.0f;
    private float v3CloudStyleCur = 0f, v3CloudStylePrev = 0f;
    private final float[] v3Now = PackEntry.defaultV3();
    private final float[] v3Prev = PackEntry.defaultV3();
    private BloodstreamV2State.FrameCtx frameCtx;
    private double camX, camY, camZ;
    private double prevCamX, prevCamY, prevCamZ;
    private long prevFrameNs = 0L;
    public static volatile float demoFixedTimeSec = Float.NaN;
    private float timeSec = 0f, frameTimeSec = 0f;
    private int w = 0, h = 0;
    private final float[] frameNow = new float[64];
    private final float[] framePrev = new float[64];
    private final float[] styleNow = new float[16];
    private final float[] stylePrev = new float[16];
    private final int[] planWords = new int[16];
    private final float[] shadowOut = new float[64];
    private final Plan plan = new Plan();
    private final Vector3f sunDir = new Vector3f(0f, 1f, 0f);
    private final Vector3f lightDir = new Vector3f(0f, 1f, 0f);
    private final float[] tmpView = new float[16];
    private final float[] tmpViewInv = new float[16];
    private final float[] tmpProj = new float[16];
    private final float[] tmpProjInv = new float[16];
    private float sunAngle = 0f, isDay = 1f, sunU = 0.5f, sunV = 0.5f, sunVis = 0f;
    private float worldTime01 = 0f, rain = 0f, thunder = 0f, wetness = 0f;
    private int activePack = 0, prevPack = 0, splitPack = 0, profile = 1, dim = 0;
    private float splitX = -1f, transProgress = 1f, transMode = 1f, waveRadius = 220f, rimWidth = 0.06f;
    private float rimR = 1f, rimG = 1f, rimB = 1f, rimGlow = 1f;
    private float fxC = 0f, fxCel = -1f, fxTilt = -1f, fxTonemap = -1f;
    private float eyeWater = 0f, nightVision = 0f, heldLight = 0f;
    private float eyeBlockLight = 0f, eyeSkyLight = 0f;
    private float worldTimeTicks = 0f, worldDay = 0f, irisSunAngle = 0f, irisShadowAngle = 0f;
    private float eyeBrightBlock240 = 0f, eyeBrightSky240 = 0f, eyeBrightBlockSmooth = 0f, eyeBrightSkySmooth = 0f;
    private boolean eyeBrightInit = false;
    private float fogR = 0f, fogG = 0f, fogB = 0f, centerDepthSmooth = 1f;
    private float skyR = 0f, skyG = 0f, skyB = 0f;
    private int moonPhase = 0;
    private final Vector3f tmpVec = new Vector3f();
    private float aspect = 1f, nearPlane = 0.05f, farPlane = 256f;
    private final BloodstreamProfiler profiler = BloodstreamProfiler.get();

    // ---- Opt-in synchronous GPU profiler (-Dbloodstream.profileSync=true) ----
    // When enabled, inserts GL11.glFinish() around each GPU phase and logs an EMA
    // every 30 frames as [BloodstreamProfSync]. NEVER calls glFinish() when false.
    private static final boolean PROFILE_SYNC = Boolean.getBoolean("bloodstream.profileSync");
    private static final double SCALE_OVERRIDE = parseScaleOverride();
    private static final float FIXED_TIME_COUNTER = parseFixedTimeCounter();

    private static double parseScaleOverride() {
        try {
            return Double.parseDouble(System.getProperty("bloodstream.scale", "0"));
        } catch (Throwable t) {
            return 0.0;
        }
    }

    private static float parseFixedTimeCounter() {
        String raw = System.getProperty("bloodstream.bench.fixedTimeCounter");
        if (raw == null || raw.isBlank()) return Float.NaN;
        try {
            float v = Float.parseFloat(raw.trim());
            return Float.isFinite(v) ? v : Float.NaN;
        } catch (Throwable t) {
            return Float.NaN;
        }
    }
    private static final int SYNC_SHADOW = 0, SYNC_GBUF = 1, SYNC_DEPTHCOPY = 2, SYNC_DEFERRED = 3,
            SYNC_HDRCOPY = 4, SYNC_WATER = 5, SYNC_COMPOSITE = 6, SYNC_BLOOM = 7, SYNC_FINAL = 8, SYNC_CLOUDS = 9;
    private static final int SYNC_COUNT = 10;
    private final long[] syncStartNs = new long[SYNC_COUNT];
    private final float[] syncAccumMs = new float[SYNC_COUNT];
    private final boolean[] syncTouched = new boolean[SYNC_COUNT];
    private final float[] syncEmaMs = new float[SYNC_COUNT];
    private float syncTotalEmaMs = 0f;
    private long syncWaterStartNs = 0L;
    private long syncFrameStartNs = 0L;
    private long syncFrames = 0L;

    private void syncBegin(int idx) {
        if (!PROFILE_SYNC) return;
        GL11.glFinish();
        syncStartNs[idx] = System.nanoTime();
    }

    private void syncEnd(int idx) {
        if (!PROFILE_SYNC) return;
        GL11.glFinish();
        long now = System.nanoTime();
        if (syncStartNs[idx] > 0L) {
            syncAccumMs[idx] += (now - syncStartNs[idx]) / 1_000_000f;
            syncTouched[idx] = true;
        }
        syncStartNs[idx] = 0L;
    }

    private void syncFlushFrame() {
        if (!PROFILE_SYNC) return;
        GL11.glFinish();
        long now = System.nanoTime();
        for (int i = 0; i < SYNC_COUNT; i++) {
            float ms = syncTouched[i] ? syncAccumMs[i] : 0f;
            syncEmaMs[i] = (syncTouched[i] && syncEmaMs[i] > 0f) ? syncEmaMs[i] * 0.85f + ms * 0.15f : ms;
            syncAccumMs[i] = 0f;
            syncTouched[i] = false;
        }
        float total = (now - syncFrameStartNs) / 1_000_000f;
        syncTotalEmaMs = syncTotalEmaMs <= 0f ? total : syncTotalEmaMs * 0.85f + total * 0.15f;
        syncFrames++;
        if (syncFrames % 30L == 0L) {
            LOG.info(String.format(java.util.Locale.ROOT,
                    "[BloodstreamProfSync] shadow=%.2f clouds=%.2f gbuf=%.2f depthCopy=%.2f deferred=%.2f hdrCopy=%.2f water=%.2f composite=%.2f bloom=%.2f final=%.2f total=%.2f",
                    syncEmaMs[SYNC_SHADOW], syncEmaMs[SYNC_CLOUDS], syncEmaMs[SYNC_GBUF], syncEmaMs[SYNC_DEPTHCOPY], syncEmaMs[SYNC_DEFERRED],
                    syncEmaMs[SYNC_HDRCOPY], syncEmaMs[SYNC_WATER], syncEmaMs[SYNC_COMPOSITE], syncEmaMs[SYNC_BLOOM],
                    syncEmaMs[SYNC_FINAL], syncTotalEmaMs));
        }
    }

    private static final class Plan {
        int profile, shadowRes, shadowEnabled, shadowEntities, shadowPcfTaps, gbufferScalePct;
        int bloomLevels, ssaoTaps, godraySteps, ssrSteps, wavingEnabled, sssEnabled, fxaaEnabled;
        float shadowDist, shadowDistortion, normalBias;

        void parse(int[] words) {
            profile = words[0];
            shadowRes = words[1];
            shadowDist = Float.intBitsToFloat(words[2]);
            shadowEnabled = words[3];
            shadowEntities = words[4];
            shadowPcfTaps = words[5];
            shadowDistortion = Float.intBitsToFloat(words[6]);
            normalBias = Float.intBitsToFloat(words[7]);
            gbufferScalePct = words[8];
            bloomLevels = words[9];
            ssaoTaps = words[10];
            godraySteps = words[11];
            ssrSteps = words[12];
            wavingEnabled = words[13];
            sssEnabled = words[14];
            fxaaEnabled = words[15];
        }
    }

    public BloodstreamV2Pipeline(Minecraft mc, Path gameDir) {
        this.mc = mc;
        this.gameDir = gameDir;
        this.atlasDir = gameDir.resolve("bloodstream-atlas");
        this.shadersV2Dir = atlasDir.resolve("shaders-v2");
        this.shadersFwdDir = atlasDir.resolve("shaders-fwd");
        this.shadersV3Dir = atlasDir.resolve("shaders-v3");
        this.shadersPacksDir = atlasDir.resolve("shaders-packs");
        this.packNoiseDir = atlasDir.resolve("pack-noise");
        this.texturesDir = atlasDir.resolve("textures");
        INSTANCE = this;
        NeoForge.EVENT_BUS.addListener(this::onRenderLevelStage);
    }

    public static BloodstreamV2Pipeline get() { return INSTANCE; }

    public static boolean isActive() {
        BloodstreamV2Pipeline p = INSTANCE;
        if (p == null || !p.healthy || p.disposed || !BloodstreamV2State.isActive()) return false;
        return !p.isV4VanillaTransition(BloodState.get());
    }

    public boolean isFrameActive() { return activeThisFrame; }
    public boolean isHealthy() {
        if (!healthy) return false;
        BloodState s = BloodState.get();
        return !s.isInitialized() || !isV4VanillaTransition(s);
    }

    public int depth1Tex() { return depth1Tex; }
    public int hdrCopyTex() { return hdrCopyTex; }
    public int shadowTex() { return shadowTex; }
    public int noiseTex() { return noiseTex; }
    public int todAtlasTex() { return todAtlasTex; }
    public int gradeAtlasTex() { return gradeAtlasTex; }
    public int skyHalfTex() { return skyHalfTex != 0 ? skyHalfTex : blackTex; }
    public int v3ReflTex() { return v3ReflTex != 0 ? v3ReflTex : blackTex; }
    public int v3OpaqueDepthTex() { return v3OpaqueDepthTex; }
    public int activePackNoiseTex() { return activePackNoiseTex != 0 ? activePackNoiseTex : noiseTex; }
    public int activePackAuxTex() { return activePackAuxTex != 0 ? activePackAuxTex : noiseTex; }

    /** Drops cached v4 per-pack fullscreen programs, Sodium chunk overrides, and pack noise textures. */
    public void reloadShaders() {
        if (disposed) return;
        clearV4PackCaches();
        BloodstreamV2State.shaderReloadEpoch++;
        LOG.info("[Bloodstream v4] Cleared per-pack shader and noise caches (epoch={})",
                BloodstreamV2State.shaderReloadEpoch);
    }

    private void clearV4PackCaches() {
        for (int prog : new HashSet<>(v4PackProgs.values())) {
            if (prog != 0) GL20.glDeleteProgram(prog);
        }
        v4PackProgs.clear();
        lastPackProgSlug = null;
        curPackClouds = curPackSky = curPackFinal = curPackFinalFast = 0;

        for (int tex : packNoiseCache.values()) {
            if (tex != 0) GlStateManager._deleteTexture(tex);
        }
        packNoiseCache.clear();
        packNoiseSizeCache.clear();
        for (int tex : packAuxCache.values()) {
            if (tex != 0) GlStateManager._deleteTexture(tex);
        }
        packAuxCache.clear();
        lastNoiseSlug = null;
        activePackNoiseTex = 0;
        activePackNoiseSize = noiseTexSize;
        activePackAuxTex = 0;
        bindTex(12, 0);
    }

    // ------------------------------------------------------------------
    // GL init
    // ------------------------------------------------------------------

    private boolean ensureGl() {
        if (disposed) return false;
        if (glReady) return true;
        if (glInitTried) return false;
        glInitTried = true;
        try {
            boolean ok = initGl();
            glReady = ok;
            if (!ok) healthy = false;
            return ok;
        } catch (Throwable t) {
            fail("initGl", t);
            return false;
        }
    }

    private boolean initGl() {
        long t0 = System.nanoTime();
        loadTextures();
        boolean ok = compilePrograms();
        if (!ok) {
            LOG.error("[Bloodstream v2] Fullscreen program compilation failed; v2 pipeline disabled");
            return false;
        }
        vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(0);

        uboId = GL15.glGenBuffers();
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
        GL15.glBufferData(GL31.GL_UNIFORM_BUFFER, (long) UBO_BYTES, GL15.GL_DYNAMIC_DRAW);
        GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);

        blackTex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(blackTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        ByteBuffer zero = BufferUtils.createByteBuffer(4);
        zero.put((byte) 0).put((byte) 0).put((byte) 0).put((byte) 0).flip();
        safeTexImage2DRgba8(1, 1, zero);
        GlStateManager._bindTexture(0);

        if (BloodstreamV2State.isV4PacksEnabled() && isPrewarmV4Enabled()) {
            long pw0 = System.nanoTime();
            for (String slug : V4_PREWARM_SLUGS) {
                ensurePackPrograms(slug);
                loadPackNoise(slug);
                loadPackAux(slug);
            }
            lastPackProgSlug = null;
            curPackClouds = curPackSky = curPackFinal = curPackFinalFast = 0;
            LOG.info("[Bloodstream v4] Pre-warmed {} hero pack shaders + noise textures in {} ms (0 ms first swap)",
                    V4_PREWARM_SLUGS.length, String.format(java.util.Locale.ROOT, "%.1f", (System.nanoTime() - pw0) / 1_000_000f));
        }

        float ms = (System.nanoTime() - t0) / 1_000_000f;
        LOG.info("[Bloodstream v2] Pipeline GL init ok in {} ms (6 programs, 1792B UBO, LUTs)", String.format(java.util.Locale.ROOT, "%.1f", ms));
        return true;
    }

    public static final String[] V4_PREWARM_SLUGS = {"comp-reimagined", "comp-unbound", "bsl", "makeup"};

    public static boolean isPrewarmV4Enabled() {
        return !"false".equalsIgnoreCase(System.getProperty("bloodstream.prewarmV4", "true").trim());
    }

    /** Eagerly compiles the GLSL pipeline & v4 pack programs on the render thread (e.g. during startup). */
    public void prewarm() {
        ensureGl();
    }

    // ------------------------------------------------------------------
    // Shaders
    // ------------------------------------------------------------------

    private String readShader(String name) {
        try {
            Path p = shadersV2Dir.resolve(name);
            if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // fall through to classpath
        }
        try (InputStream in = BloodstreamV2Pipeline.class.getResourceAsStream("/assets/bloodstream/shaders-v2/" + name)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    private String readForwardShader(String name, int kind) {
        try {
            Path p = shadersFwdDir.resolve(name);
            if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // fall through
        }
        try {
            String emitted = NativeBloodV2.get().emitForwardShader(kind);
            if (emitted != null && !emitted.isEmpty()) return emitted;
        } catch (Throwable ignored) {
            // fall through
        }
        try (InputStream in = BloodstreamV2Pipeline.class.getResourceAsStream("/assets/bloodstream/shaders-fwd/" + name)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    /**
     * Reads a per-pack shader override from disk ({@code bloodstream-atlas/shaders-packs/<slug>/<file>})
     * or the mod JAR ({@code /assets/bloodstream/shaders-packs/<slug>/<file>}). Returns null if absent.
     */
    public static String readPackShaderOverride(String slug, String file) {
        if (slug == null || slug.isEmpty() || file == null || file.isEmpty()) return null;
        if (!BloodstreamV2State.isV4PacksEnabled()) return null;
        try {
            BloodstreamV2Pipeline inst = INSTANCE;
            Path packsDir = inst != null ? inst.shadersPacksDir : null;
            if (packsDir == null) {
                Minecraft m = Minecraft.getInstance();
                if (m != null && m.gameDirectory != null) {
                    packsDir = m.gameDirectory.toPath().resolve("bloodstream-atlas").resolve("shaders-packs");
                }
            }
            if (packsDir != null) {
                Path p = packsDir.resolve(slug).resolve(file);
                if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // fall through to classpath
        }
        try (InputStream in = BloodstreamV2Pipeline.class.getResourceAsStream("/assets/bloodstream/shaders-packs/" + slug + "/" + file)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    private String readV3Shader(String name) {
        try {
            Path p = shadersV3Dir.resolve(name);
            if (Files.isRegularFile(p)) return Files.readString(p, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // fall through to classpath
        }
        try (InputStream in = BloodstreamV2Pipeline.class.getResourceAsStream("/assets/bloodstream/shaders-v3/" + name)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    private int getOrCompileV3PackProgram(String slug, String vshFile, String fshFile) {
        String key = slug + "/" + fshFile;
        Integer cached = v4PackProgs.get(key);
        if (cached != null) return cached;
        String fshOverride = readPackShaderOverride(slug, fshFile);
        if (fshOverride == null) {
            v4PackProgs.put(key, 0);
            return 0;
        }
        String vshSrc = readPackShaderOverride(slug, vshFile);
        if (vshSrc == null) vshSrc = readV3Shader(vshFile);
        if (vshSrc == null) {
            LOG.warn("[Bloodstream v4] Missing vertex shader '{}' for {}/{}; falling back to shaders-v3", vshFile, slug, fshFile);
            v4PackProgs.put(key, 0);
            return 0;
        }
        int prog = linkSourceProgram(vshSrc, fshOverride, "v4_" + slug + "_" + fshFile,
                V3_FULLSCREEN_SAMPLERS, V3_FULLSCREEN_UNITS);
        if (prog == 0) {
            LOG.warn("[Bloodstream v4] Fullscreen override {}/{} failed to compile/link; falling back to shaders-v3", slug, fshFile);
        } else {
            LOG.info("[Bloodstream v4] Compiled fullscreen override {}/{} (prog={})", slug, fshFile, prog);
        }
        v4PackProgs.put(key, prog);
        return prog;
    }

    private void ensurePackPrograms(String slug) {
        if (slug == null) {
            lastPackProgSlug = null;
            curPackClouds = curPackSky = curPackFinal = curPackFinalFast = 0;
            return;
        }
        if (slug.equals(lastPackProgSlug)) return;
        curPackClouds = getOrCompileV3PackProgram(slug, "fullscreen.vsh", "clouds_half.fsh");
        curPackSky = getOrCompileV3PackProgram(slug, "sky_full.vsh", "sky_full.fsh");
        curPackFinal = getOrCompileV3PackProgram(slug, "fullscreen.vsh", "final_hdr.fsh");
        String fastKey = slug + "/final_hdr_fast.fsh";
        Integer cachedFast = v4PackProgs.get(fastKey);
        if (cachedFast != null) {
            curPackFinalFast = cachedFast;
        } else {
            String fullFsh = readPackShaderOverride(slug, "final_hdr.fsh");
            String fastFsh = readPackShaderOverride(slug, "final_hdr_fast.fsh");
            if (fullFsh != null && fullFsh.equals(fastFsh)) {
                v4PackProgs.put(fastKey, curPackFinal);
                curPackFinalFast = curPackFinal;
                if (curPackFinal != 0) {
                    LOG.info("[Bloodstream v4] Sharing compiled fullscreen override {}/final_hdr_fast.fsh with final_hdr.fsh (prog={}, identical source)",
                            slug, curPackFinal);
                }
            } else {
                curPackFinalFast = getOrCompileV3PackProgram(slug, "fullscreen.vsh", "final_hdr_fast.fsh");
            }
        }
        lastPackProgSlug = slug;
    }

    private int linkSourceProgram(String vshSrc, String fshSrc, String label, String[] samplers, int[] units) {
        int vsh = compileShader(GL20.GL_VERTEX_SHADER, vshSrc, label + ".vsh");
        if (vsh == 0) return 0;
        int fsh = compileShader(GL20.GL_FRAGMENT_SHADER, fshSrc, label + ".fsh");
        if (fsh == 0) {
            GL20.glDeleteShader(vsh);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vsh);
        GL20.glAttachShader(prog, fsh);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vsh);
        GL20.glDeleteShader(fsh);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOG.error("[Bloodstream v2] GLSL link error in {}: {}", label, GL20.glGetProgramInfoLog(prog, 4096));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        int blockIdx = GL31.glGetUniformBlockIndex(prog, "BloodUbo");
        if (blockIdx != GL31.GL_INVALID_INDEX) GL31.glUniformBlockBinding(prog, blockIdx, 0);
        GL20.glUseProgram(prog);
        for (int i = 0; i < samplers.length; i++) {
            int loc = GL20.glGetUniformLocation(prog, samplers[i]);
            if (loc >= 0) GL20.glUniform1i(loc, units[i]);
        }
        GL20.glUseProgram(0);
        return prog;
    }

    private static int compileShader(int type, String src, String label) {
        int sh = GL20.glCreateShader(type);
        GL20.glShaderSource(sh, src);
        GL20.glCompileShader(sh);
        if (GL20.glGetShaderi(sh, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(sh, 4096);
            LOG.error("[Bloodstream v2] GLSL compile error in {}: {}", label, log);
            GL20.glDeleteShader(sh);
            return 0;
        }
        return sh;
    }

    private int linkProgram(int vs, String fshName, String[] samplers, int[] units) {
        String fshSrc = readShader(fshName);
        if (fshSrc == null) {
            LOG.error("[Bloodstream v2] Missing fragment shader {}", fshName);
            return 0;
        }
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fshSrc, fshName);
        if (fs == 0) return 0;
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vs);
        GL20.glAttachShader(prog, fs);
        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOG.error("[Bloodstream v2] GLSL link error in {}: {}", fshName, GL20.glGetProgramInfoLog(prog, 4096));
            GL20.glDeleteProgram(prog);
            return 0;
        }
        int blockIdx = GL31.glGetUniformBlockIndex(prog, "BloodUbo");
        if (blockIdx != GL31.GL_INVALID_INDEX) {
            GL31.glUniformBlockBinding(prog, blockIdx, 0);
        }
        GL20.glUseProgram(prog);
        for (int i = 0; i < samplers.length; i++) {
            int loc = GL20.glGetUniformLocation(prog, samplers[i]);
            if (loc >= 0) GL20.glUniform1i(loc, units[i]);
        }
        GL20.glUseProgram(0);
        return prog;
    }

    private boolean compilePrograms() {
        String vsSrc = readShader(VERTEX_SHADER);
        if (vsSrc == null) {
            LOG.error("[Bloodstream v2] Missing vertex shader {}", VERTEX_SHADER);
            return false;
        }
        int vs = compileShader(GL20.GL_VERTEX_SHADER, vsSrc, VERTEX_SHADER);
        if (vs == 0) return false;
        try {
            progDeferred = linkProgram(vs, "deferred.fsh",
                    new String[]{"uColortex0", "uColortex1", "uColortex2", "uDepth0", "uShadowTex", "uNoise", "uTodAtlas"},
                    new int[]{0, 1, 2, 3, 6, 7, 8});
            progComposite = linkProgram(vs, "composite.fsh",
                    new String[]{"uHdr", "uDepth0", "uShadowTex", "uNoise"},
                    new int[]{0, 3, 6, 7});
            progBloomDown = linkProgram(vs, "bloom_down.fsh", new String[]{"uHdr"}, new int[]{0});
            progBloomUp = linkProgram(vs, "bloom_up.fsh", new String[]{"uBloom"}, new int[]{4});
            progFinal = linkProgram(vs, "final.fsh",
                    new String[]{"uHdr", "uBloom", "uNoise", "uGradeAtlas", "uDepth1"},
                    new int[]{0, 4, 7, 9, 3});
            progFlashFinal = linkProgram(vs, "flash_final.fsh",
                    new String[]{"uColor", "uDepth0", "uNoise"},
                    new int[]{0, 3, 7});
            if (progBloomDown != 0) locBloomParamsDown = GL20.glGetUniformLocation(progBloomDown, "uBloomParams");
            if (progBloomUp != 0) locBloomParamsUp = GL20.glGetUniformLocation(progBloomUp, "uBloomParams");
            String skyTransVsh = readForwardShader("sky_dome.vsh", 4);
            String skyTransFsh = readForwardShader("sky_dome.fsh", 5);
            if (skyTransVsh != null && skyTransFsh != null) {
                progSkyTrans = linkSourceProgram(skyTransVsh, skyTransFsh, "sky_dome_trans",
                        new String[]{"u_Noise"}, new int[]{7});
            }
            String skyFastVsh = readForwardShader("sky_fast.vsh", 10);
            String skyFastFsh = readForwardShader("sky_fast.fsh", 11);
            if (skyFastVsh != null && skyFastFsh != null) {
                progSkyFast = linkSourceProgram(skyFastVsh, skyFastFsh, "sky_dome_fast",
                        new String[]{"u_Noise"}, new int[]{7});
            }
            if (progSkyTrans == 0) {
                LOG.error("[Bloodstream v2] sky_dome (trans) program unavailable; forward mode requires it");
            }
            if (progSkyFast == 0) {
                LOG.warn("[Bloodstream v2] sky_fast program unavailable; falling back to sky_dome (trans)");
                progSkyFast = progSkyTrans;
            }
            String v3FsVsh = readV3Shader("fullscreen.vsh");
            String v3SkyVsh = readV3Shader("sky_full.vsh");
            String v3CloudsFsh = readV3Shader("clouds_half.fsh");
            String v3SkyFsh = readV3Shader("sky_full.fsh");
            String v3BloomDownFsh = readV3Shader("bloom_down.fsh");
            String v3BloomUpFsh = readV3Shader("bloom_up.fsh");
            String v3FinalFsh = readV3Shader("final_hdr.fsh");
            String v3FinalFastFsh = readV3Shader("final_hdr_fast.fsh");
            if (v3FsVsh != null && v3CloudsFsh != null) {
                progV3CloudsHalf = linkSourceProgram(v3FsVsh, v3CloudsFsh, "v3_clouds_half",
                        V3_FULLSCREEN_SAMPLERS, V3_FULLSCREEN_UNITS);
            }
            if (v3SkyVsh != null && v3SkyFsh != null) {
                progV3SkyFull = linkSourceProgram(v3SkyVsh, v3SkyFsh, "v3_sky_full",
                        V3_FULLSCREEN_SAMPLERS, V3_FULLSCREEN_UNITS);
            }
            if (v3FsVsh != null && v3BloomDownFsh != null) {
                progV3BloomDown = linkSourceProgram(v3FsVsh, v3BloomDownFsh, "v3_bloom_down",
                        new String[]{"uHdr"}, new int[]{0});
                if (progV3BloomDown != 0) locV3BloomParamsDown = GL20.glGetUniformLocation(progV3BloomDown, "uBloomParams");
            }
            if (v3FsVsh != null && v3BloomUpFsh != null) {
                progV3BloomUp = linkSourceProgram(v3FsVsh, v3BloomUpFsh, "v3_bloom_up",
                        new String[]{"uBloom"}, new int[]{4});
                if (progV3BloomUp != 0) locV3BloomParamsUp = GL20.glGetUniformLocation(progV3BloomUp, "uBloomParams");
            }
            if (v3FsVsh != null && v3FinalFsh != null) {
                progV3Final = linkSourceProgram(v3FsVsh, v3FinalFsh, "v3_final_hdr",
                        V3_FULLSCREEN_SAMPLERS, V3_FULLSCREEN_UNITS);
            }
            if (v3FsVsh != null && v3FinalFastFsh != null) {
                progV3FinalFast = linkSourceProgram(v3FsVsh, v3FinalFastFsh, "v3_final_hdr_fast",
                        V3_FULLSCREEN_SAMPLERS, V3_FULLSCREEN_UNITS);
            }
            if (progV3FinalFast == 0 && progV3Final != 0) {
                LOG.warn("[Bloodstream v3] final_hdr_fast unavailable; falling back to final_hdr");
                progV3FinalFast = progV3Final;
            }
            String v4TransFsh = readV3Shader("v4_transition.fsh");
            if (v3FsVsh != null && v4TransFsh != null) {
                progV4Transition = linkSourceProgram(v3FsVsh, v4TransFsh, "v4_transition",
                        new String[]{"uPrevFrame", "uCurFrame", "uNoise"}, new int[]{0, 1, 7});
                if (progV4Transition != 0) {
                    locV4TransReproj = GL20.glGetUniformLocation(progV4Transition, "uReproj");
                } else {
                    LOG.warn("[Bloodstream v4] v4_transition.fsh failed to compile/link; v4 transition overlay disabled");
                }
            }
        } finally {
            GL20.glDeleteShader(vs);
        }
        boolean baseOk = progDeferred != 0 && progComposite != 0 && progBloomDown != 0 && progBloomUp != 0 && progFinal != 0;
        boolean v3Ok = progV3CloudsHalf != 0 && progV3SkyFull != 0 && progV3BloomDown != 0 && progV3BloomUp != 0 && progV3Final != 0;
        boolean fwdOk = progSkyTrans != 0 && progSkyFast != 0;
        if (BloodstreamV2State.isV3HdrMode() && !v3Ok) {
            LOG.error("[Bloodstream v3] One or more v3 HDR fullscreen programs failed to compile");
            return false;
        }
        if (BloodstreamV2State.isForwardMode() && !BloodstreamV2State.isV3HdrMode() && !fwdOk) {
            return false;
        }
        return baseOk;
    }

    // ------------------------------------------------------------------
    // LUT textures (STBImage)
    // ------------------------------------------------------------------

    private static ByteBuffer loadImageBytes(String filename, Path file) {
        if (file != null && Files.isRegularFile(file)) {
            try {
                byte[] bytes = Files.readAllBytes(file);
                ByteBuffer direct = MemoryUtil.memAlloc(bytes.length);
                direct.put(bytes).flip();
                return direct;
            } catch (Throwable ignored) {
                // fall through
            }
        }
        try (InputStream in = BloodstreamV2Pipeline.class.getResourceAsStream("/assets/bloodstream/atlas/textures/" + filename)) {
            if (in != null) {
                byte[] bytes = in.readAllBytes();
                ByteBuffer direct = MemoryUtil.memAlloc(bytes.length);
                direct.put(bytes).flip();
                return direct;
            }
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    private int uploadPng(String filename, int fallbackW, int fallbackH, int wrap) {
        int tex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);

        ByteBuffer fileBytes = loadImageBytes(filename, texturesDir.resolve(filename));
        boolean ok = false;
        if (fileBytes != null) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer wb = stack.mallocInt(1), hb = stack.mallocInt(1), cb = stack.mallocInt(1);
                STBImage.stbi_set_flip_vertically_on_load(false);
                STBImage.stbi_set_flip_vertically_on_load_thread(0);
                ByteBuffer pixels = STBImage.stbi_load_from_memory(fileBytes, wb, hb, cb, 4);
                if (pixels != null) {
                    int iw = wb.get(0), ih = hb.get(0);
                    safeTexImage2DRgba8(iw, ih, pixels);
                    STBImage.stbi_image_free(pixels);
                    lastUploadedWidth = iw;
                    ok = true;
                }
            } catch (Throwable t) {
                LOG.warn("[Bloodstream v2] STBImage failed for {}: {}", filename, t.toString());
            } finally {
                MemoryUtil.memFree(fileBytes);
            }
        }
        if (!ok) {
            int fw = Math.max(1, fallbackW), fh = Math.max(1, fallbackH);
            byte[] white = new byte[fw * fh * 4];
            java.util.Arrays.fill(white, (byte) 0xFF);
            ByteBuffer fb = BufferUtils.createByteBuffer(white.length);
            fb.put(white).flip();
            safeTexImage2DRgba8(fw, fh, fb);
            lastUploadedWidth = fw;
        }
        GlStateManager._bindTexture(0);
        return tex;
    }

    /** Uploads tightly-packed RGBA8 bytes after clearing any dirty UNPACK pixel-store / PBO state (prevents NVIDIA OOB reads). */
    private static void safeTexImage2DRgba8(int w, int h, ByteBuffer data) {
        int prevPbo = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int prevAlign = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
        int prevRowLen = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH);
        int prevSkipRows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS);
        int prevSkipPixels = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        if (prevPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        try {
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, data);
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlign);
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRowLen);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            if (prevPbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
        }
    }

    private void loadTextures() {
        noiseTex = uploadPng("blood_noise.png", 256, 256, GL11.GL_REPEAT);
        noiseTexSize = lastUploadedWidth > 0 ? lastUploadedWidth : 256;
        activePackNoiseSize = noiseTexSize;
        todAtlasTex = uploadPng("blood_tod_atlas.png", 256, 512, GL12.GL_CLAMP_TO_EDGE);
        gradeAtlasTex = uploadPng("blood_grade_atlas.png", 256, 512, GL12.GL_CLAMP_TO_EDGE);
    }

    /**
     * Loads and caches an optional per-pack external noise PNG from
     * {@code bloodstream-atlas/pack-noise/<slug>.png} or a matching zip in {@code shaderpacks/}.
     * Falls back cleanly to {@link #noiseTex} when absent.
     */
    private int loadPackNoise(String slug) {
        if (slug == null || slug.isEmpty()) return noiseTex;
        Integer cached = packNoiseCache.get(slug);
        if (cached != null) return cached != 0 ? cached : noiseTex;

        byte[] pngBytes = null;
        String sourceDesc = null;
        try {
            Path direct = packNoiseDir.resolve(slug + ".png");
            if (Files.isRegularFile(direct) && Files.size(direct) <= PACK_NOISE_MAX_BYTES) {
                pngBytes = Files.readAllBytes(direct);
                sourceDesc = direct.toString();
            }
        } catch (Throwable ignored) {
            // fall through to shaderpacks
        }
        if (pngBytes == null) {
            Path spDir = gameDir.resolve("shaderpacks");
            if (Files.isDirectory(spDir)) {
                List<Path> zips = findMatchingPackZips(spDir, slug);
                String[] candidates = packNoiseCandidates(slug);
                for (Path zipPath : zips) {
                    try (ZipFile zf = new ZipFile(zipPath.toFile())) {
                        ZipEntry entry = pickNoiseEntry(zf, candidates);
                        if (entry != null) {
                            byte[] bytes = readZipEntryBounded(zf, entry, PACK_NOISE_MAX_BYTES);
                            if (bytes != null) {
                                pngBytes = bytes;
                                sourceDesc = zipPath.getFileName() + "!" + entry.getName();
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                        // try next zip
                    }
                }
            }
        }

        if (pngBytes != null && pngBytes.length > 0) {
            int[] dims = new int[2];
            int tex = decodeAndUploadPackTex(pngBytes, GL11.GL_LINEAR, "pack noise", slug, sourceDesc, dims);
            if (tex != 0) {
                packNoiseCache.put(slug, tex);
                packNoiseSizeCache.put(slug, dims[0]);
                return tex;
            }
        }
        packNoiseCache.put(slug, 0);
        packNoiseSizeCache.put(slug, noiseTexSize);
        return noiseTex;
    }

    /**
     * Loads and caches an optional secondary per-pack texture (unit 12, {@code uPackAux}):
     * {@code pack-noise/comp-cloud-water.png} (GL_LINEAR) for Complementary packs, or
     * {@code pack-noise/makeup-clouds.png} then {@code pack-noise/makeup-blue.png} (GL_LINEAR,
     * for smooth 512x512 cloud noise) for MakeUp, with zip fallback and fallback to
     * {@link #noiseTex} when absent.
     */
    private int loadPackAux(String slug) {
        if (slug == null || slug.isEmpty()) return noiseTex;
        Integer cached = packAuxCache.get(slug);
        if (cached != null) return cached != 0 ? cached : noiseTex;

        String[] directNames = switch (slug) {
            case "comp-reimagined", "comp-unbound" -> new String[]{"comp-cloud-water.png"};
            case "makeup" -> new String[]{"makeup-clouds.png", "makeup-blue.png"};
            default -> new String[0];
        };
        String[] candidates = switch (slug) {
            case "comp-reimagined", "comp-unbound" -> new String[]{
                    "shaders/lib/textures/cloud-water.png", "lib/textures/cloud-water.png"
            };
            case "makeup" -> new String[]{
                    "shaders/textures/clouds_natural_512_R_8bit.png", "textures/clouds_natural_512_R_8bit.png",
                    "shaders/textures/bluenoise_RG_64.png", "textures/bluenoise_RG_64.png"
            };
            default -> new String[0];
        };
        int filter = GL11.GL_LINEAR;

        byte[] pngBytes = null;
        String sourceDesc = null;
        for (String directName : directNames) {
            try {
                Path direct = packNoiseDir.resolve(directName);
                if (Files.isRegularFile(direct) && Files.size(direct) <= PACK_NOISE_MAX_BYTES) {
                    pngBytes = Files.readAllBytes(direct);
                    sourceDesc = direct.toString();
                    break;
                }
            } catch (Throwable ignored) {
                // fall through to next file / shaderpacks
            }
        }
        if (pngBytes == null && candidates.length > 0) {
            Path spDir = gameDir.resolve("shaderpacks");
            if (Files.isDirectory(spDir)) {
                for (Path zipPath : findMatchingPackZips(spDir, slug)) {
                    try (ZipFile zf = new ZipFile(zipPath.toFile())) {
                        ZipEntry entry = pickExactZipEntry(zf, candidates);
                        if (entry != null) {
                            byte[] bytes = readZipEntryBounded(zf, entry, PACK_NOISE_MAX_BYTES);
                            if (bytes != null) {
                                pngBytes = bytes;
                                sourceDesc = zipPath.getFileName() + "!" + entry.getName();
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                        // try next zip
                    }
                }
            }
        }
        if (pngBytes != null && pngBytes.length > 0) {
            int tex = decodeAndUploadPackTex(pngBytes, filter, "pack aux", slug, sourceDesc, null);
            if (tex != 0) {
                packAuxCache.put(slug, tex);
                return tex;
            }
        }
        packAuxCache.put(slug, 0);
        return noiseTex;
    }

    private static int decodeAndUploadPackTex(byte[] pngBytes, int filter, String kind, String slug,
                                              String sourceDesc, int[] outDims) {
        ByteBuffer direct = MemoryUtil.memAlloc(pngBytes.length);
        try {
            direct.put(pngBytes).flip();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer wb = stack.mallocInt(1), hb = stack.mallocInt(1), cb = stack.mallocInt(1);
                STBImage.stbi_set_flip_vertically_on_load(false);
                STBImage.stbi_set_flip_vertically_on_load_thread(0);
                ByteBuffer pixels = STBImage.stbi_load_from_memory(direct, wb, hb, cb, 4);
                if (pixels != null) {
                    int iw = wb.get(0), ih = hb.get(0);
                    int tex = GL11.glGenTextures();
                    GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                    GlStateManager._bindTexture(tex);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
                    GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
                    safeTexImage2DRgba8(iw, ih, pixels);
                    GlStateManager._bindTexture(0);
                    STBImage.stbi_image_free(pixels);
                    if (outDims != null && outDims.length >= 2) {
                        outDims[0] = iw;
                        outDims[1] = ih;
                    }
                    LOG.info("[Bloodstream v4] Loaded {} for '{}' from {} ({}x{})", kind, slug, sourceDesc, iw, ih);
                    return tex;
                }
            }
        } catch (Throwable t) {
            LOG.warn("[Bloodstream v4] Failed decoding {} for '{}' from {}: {}", kind, slug, sourceDesc, t.toString());
        } finally {
            MemoryUtil.memFree(direct);
        }
        return 0;
    }

    private static ZipEntry pickExactZipEntry(ZipFile zf, String[] candidates) {
        ZipEntry best = null;
        int bestRank = Integer.MAX_VALUE;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String raw = e.getName();
            if (raw == null || raw.contains("..")) continue;
            String norm = raw.replace('\\', '/');
            while (norm.startsWith("/")) norm = norm.substring(1);
            String lower = norm.toLowerCase(Locale.ROOT);
            for (int i = 0; i < candidates.length; i++) {
                String c = candidates[i].toLowerCase(Locale.ROOT);
                if (lower.equals(c) || lower.endsWith("/" + c)) {
                    if (i < bestRank) {
                        bestRank = i;
                        best = e;
                    }
                    break;
                }
            }
            if (bestRank == 0) break;
        }
        return best;
    }

    private static List<Path> findMatchingPackZips(Path spDir, String slug) {
        List<Path> matched = new ArrayList<>();
        try (Stream<Path> stream = Files.list(spDir)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.endsWith(".zip") && scoreZipForSlug(name, slug) > 0) {
                    matched.add(p);
                }
            });
        } catch (Throwable ignored) {
            return matched;
        }
        matched.sort(Comparator
                .comparingInt((Path p) -> scoreZipForSlug(p.getFileName().toString().toLowerCase(Locale.ROOT), slug)).reversed()
                .thenComparing(p -> p.getFileName().toString(), Comparator.reverseOrder()));
        return matched;
    }

    private static int scoreZipForSlug(String lowerName, String slug) {
        return switch (slug) {
            case "bsl" -> lowerName.contains("bsl") ? (lowerName.contains("classic") ? 1 : 2) : 0;
            case "comp-reimagined" -> lowerName.contains("complementary")
                    ? (lowerName.contains("reimagined") ? 2 : 1) : 0;
            case "comp-unbound" -> lowerName.contains("complementary")
                    ? (lowerName.contains("unbound") ? 2 : 1) : 0;
            case "makeup" -> lowerName.contains("makeup") ? 2 : 0;
            case "bliss" -> lowerName.contains("bliss") ? 2 : 0;
            case "mellow" -> lowerName.contains("mellow") ? 2 : 0;
            default -> 0;
        };
    }

    private static String[] packNoiseCandidates(String slug) {
        return switch (slug) {
            case "bsl" -> new String[]{"shaders/tex/noise.png", "tex/noise.png"};
            case "comp-reimagined", "comp-unbound" -> new String[]{
                    "shaders/lib/textures/noise.png", "shaders/noisetex.png", "shaders/textures/noise.png",
                    "lib/textures/noise.png", "noisetex.png", "textures/noise.png"
            };
            case "makeup" -> new String[]{"shaders/textures/water_256_RG_8bit.png", "textures/water_256_RG_8bit.png"};
            default -> new String[]{
                    "shaders/tex/noise.png", "shaders/textures/noise.png", "shaders/lib/textures/noise.png",
                    "shaders/noisetex.png", "tex/noise.png", "textures/noise.png"
            };
        };
    }

    private static ZipEntry pickNoiseEntry(ZipFile zf, String[] candidates) {
        ZipEntry best = null;
        int bestRank = Integer.MAX_VALUE;
        Enumeration<? extends ZipEntry> en = zf.entries();
        while (en.hasMoreElements()) {
            ZipEntry e = en.nextElement();
            if (e.isDirectory()) continue;
            String raw = e.getName();
            if (raw == null || raw.contains("..")) continue;
            String norm = raw.replace('\\', '/');
            while (norm.startsWith("/")) norm = norm.substring(1);
            String lower = norm.toLowerCase(Locale.ROOT);
            if (!lower.endsWith(".png")) continue;
            int rank = Integer.MAX_VALUE;
            for (int i = 0; i < candidates.length; i++) {
                String c = candidates[i].toLowerCase(Locale.ROOT);
                if (lower.equals(c) || lower.endsWith("/" + c)) {
                    rank = i;
                    break;
                }
            }
            if (rank == Integer.MAX_VALUE) {
                int slash = lower.lastIndexOf('/');
                String base = slash >= 0 ? lower.substring(slash + 1) : lower;
                if (base.equals("noise.png") || base.equals("noisetex.png")) {
                    rank = candidates.length + 1;
                } else if (base.contains("noise") && !base.contains("blue")) {
                    rank = candidates.length + 2;
                } else if (base.contains("noise")) {
                    rank = candidates.length + 3;
                }
            }
            if (rank < bestRank) {
                bestRank = rank;
                best = e;
                if (bestRank == 0) break;
            }
        }
        return best;
    }

    private static byte[] readZipEntryBounded(ZipFile zf, ZipEntry entry, int maxBytes) {
        long declared = entry.getSize();
        if (declared > maxBytes) return null;
        try (InputStream in = zf.getInputStream(entry)) {
            byte[] buf = in.readNBytes(maxBytes + 1);
            return buf.length <= maxBytes ? buf : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Render target creation
    // ------------------------------------------------------------------

    private static int createColorTex(int cw, int ch, int internalFormat) {
        int tex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        int format = GL11.GL_RGB;
        int type = GL11.GL_FLOAT;
        if (internalFormat == GL30.GL_RGBA16F) {
            format = GL11.GL_RGBA;
            type = GL_HALF_FLOAT;
        } else if (internalFormat == GL11.GL_RGBA8) {
            format = GL11.GL_RGBA;
            type = GL11.GL_UNSIGNED_BYTE;
        }
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, cw, ch, 0, format, type, (ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return tex;
    }

    private static int queryDepthFormat(int depthTexId) {
        if (depthTexId <= 0) return GL_DEPTH_COMPONENT24;
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(depthTexId);
        int f = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        GlStateManager._bindTexture(prev);
        return f;
    }

    private static int createDepthTex(int cw, int ch, int matchInternalFormat) {
        int internal = GL_DEPTH_COMPONENT24;
        int format = GL11.GL_DEPTH_COMPONENT;
        int type = GL11.GL_UNSIGNED_INT;
        if (matchInternalFormat == GL30.GL_DEPTH24_STENCIL8) {
            internal = GL30.GL_DEPTH24_STENCIL8; format = GL30.GL_DEPTH_STENCIL; type = GL30.GL_UNSIGNED_INT_24_8;
        } else if (matchInternalFormat == GL30.GL_DEPTH32F_STENCIL8) {
            internal = GL30.GL_DEPTH32F_STENCIL8; format = GL30.GL_DEPTH_STENCIL; type = GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV;
        } else if (matchInternalFormat == GL30.GL_DEPTH_COMPONENT32F) {
            internal = GL30.GL_DEPTH_COMPONENT32F; format = GL11.GL_DEPTH_COMPONENT; type = GL11.GL_FLOAT;
        } else if (matchInternalFormat == GL11.GL_DEPTH_COMPONENT) {
            internal = GL11.GL_DEPTH_COMPONENT; format = GL11.GL_DEPTH_COMPONENT; type = GL11.GL_FLOAT;
        }
        int tex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, cw, ch, 0, format, type, (ByteBuffer) null);
        GlStateManager._bindTexture(0);
        return tex;
    }

    private static int createFbo(int colorTex, int depthTexId, String label) {
        int fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0);
        if (depthTexId != 0) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTexId, 0);
        }
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOG.error("[Bloodstream v2] FBO '{}' incomplete: 0x{}", label, Integer.toHexString(status));
        }
        return fbo;
    }

    private static int depthAttachmentPointForFormat(int fmt) {
        return (fmt == GL30.GL_DEPTH24_STENCIL8 || fmt == GL30.GL_DEPTH32F_STENCIL8)
                ? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
    }

    private void ensureV3Targets(int cw, int ch, int mainDepthTex, int mainFbo) {
        if (cw <= 0 || ch <= 0 || mainDepthTex <= 0) return;
        if (v3TargetsReady && v3Width == cw && v3Height == ch) {
            ensureV4TransTargets(cw, ch, mainFbo);
            if (v3AttachedDepthTex == mainDepthTex) return;
            int curDepthFmt = queryDepthFormat(mainDepthTex);
            if (curDepthFmt == v3OpaqueDepthFmt && v3HdrDepthFbo != 0) {
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL11.GL_TEXTURE_2D, 0, 0);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, depthAttachmentPointForFormat(curDepthFmt), GL11.GL_TEXTURE_2D, mainDepthTex, 0);
                int st = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
                if (st != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    LOG.error("[Bloodstream v3] hdrDepthFbo incomplete after depth re-attach: 0x{}", Integer.toHexString(st));
                    v3TargetsReady = false;
                } else {
                    v3AttachedDepthTex = mainDepthTex;
                    v3SnapshotChecked = false;
                    v3SnapshotErrorLogged = false;
                }
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
                return;
            }
        }
        disposeTargets();
        disposeV3CoreTargets();
        v3Width = cw;
        v3Height = ch;
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);

        int mainDepthFmt = queryDepthFormat(mainDepthTex);
        int depthAttach = depthAttachmentPointForFormat(mainDepthFmt);
        v3HdrTex = createColorTex(cw, ch, GL30.GL_R11F_G11F_B10F);
        v3HdrDepthFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, v3HdrTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, depthAttach, GL11.GL_TEXTURE_2D, mainDepthTex, 0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        int hdrStatus = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (hdrStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOG.error("[Bloodstream v3] hdrDepthFbo incomplete: 0x{} (depthTex={}, attach=0x{})",
                    Integer.toHexString(hdrStatus), mainDepthTex, Integer.toHexString(depthAttach));
        }

        // Opaque HDR + depth snapshot targets (exact depth internal format match for MetalGL blit).
        v3ReflTex = createColorTex(cw, ch, GL30.GL_R11F_G11F_B10F);
        v3ReflFbo = createFbo(v3ReflTex, 0, "v3Refl");
        int reflStatus = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);

        v3OpaqueDepthTex = createDepthTex(cw, ch, mainDepthFmt);
        v3OpaqueDepthFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3OpaqueDepthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, depthAttach, GL11.GL_TEXTURE_2D, v3OpaqueDepthTex, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        int opaqueDepthStatus = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (opaqueDepthStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOG.error("[Bloodstream v3] v3OpaqueDepthFbo incomplete: 0x{} (fmt=0x{}, attach=0x{})",
                    Integer.toHexString(opaqueDepthStatus), Integer.toHexString(mainDepthFmt), Integer.toHexString(depthAttach));
        }
        v3OpaqueDepthFmt = mainDepthFmt;
        v3SnapshotReady = (reflStatus == GL30.GL_FRAMEBUFFER_COMPLETE && opaqueDepthStatus == GL30.GL_FRAMEBUFFER_COMPLETE);
        v3SnapshotChecked = false;
        v3SnapshotErrorLogged = false;
        GlStateManager._disableScissorTest();
        GlStateManager._colorMask(true, true, true, true);
        if (v3SnapshotReady) {
            GlStateManager._depthMask(true);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3ReflFbo);
            GL30.glClearBufferfv(GL11.GL_COLOR, 0, CLEAR_HDR);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3OpaqueDepthFbo);
            GL11.glClearDepth(1.0);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        } else {
            if (v3ReflFbo != 0) { GL30.glDeleteFramebuffers(v3ReflFbo); v3ReflFbo = 0; }
            if (v3OpaqueDepthFbo != 0) { GL30.glDeleteFramebuffers(v3OpaqueDepthFbo); v3OpaqueDepthFbo = 0; }
            if (v3ReflTex != 0) { GlStateManager._deleteTexture(v3ReflTex); v3ReflTex = 0; }
            if (v3OpaqueDepthTex != 0) { GlStateManager._deleteTexture(v3OpaqueDepthTex); v3OpaqueDepthTex = 0; }
        }

        skyHalfW = Math.max(1, cw / 2);
        skyHalfH = Math.max(1, ch / 2);
        skyHalfTex = createColorTex(skyHalfW, skyHalfH, GL30.GL_RGBA16F);
        skyHalfFbo = createFbo(skyHalfTex, 0, "v3SkyHalf");
        GL30.glClearBufferfv(GL11.GL_COLOR, 0, CLEAR_HDR);

        bloom1W = Math.max(1, cw / 4);   bloom1H = Math.max(1, ch / 4);
        bloom2W = Math.max(1, cw / 8);   bloom2H = Math.max(1, ch / 8);
        bloom3W = Math.max(1, cw / 16);  bloom3H = Math.max(1, ch / 16);
        bloom4W = Math.max(1, cw / 32);  bloom4H = Math.max(1, ch / 32);
        bloom5W = Math.max(1, cw / 64);  bloom5H = Math.max(1, ch / 64);
        bloom6W = Math.max(1, cw / 128); bloom6H = Math.max(1, ch / 128);
        bloom1Tex = createColorTex(bloom1W, bloom1H, GL30.GL_R11F_G11F_B10F);
        bloom2Tex = createColorTex(bloom2W, bloom2H, GL30.GL_R11F_G11F_B10F);
        bloom3Tex = createColorTex(bloom3W, bloom3H, GL30.GL_R11F_G11F_B10F);
        bloom4Tex = createColorTex(bloom4W, bloom4H, GL30.GL_R11F_G11F_B10F);
        bloom5Tex = createColorTex(bloom5W, bloom5H, GL30.GL_R11F_G11F_B10F);
        bloom6Tex = createColorTex(bloom6W, bloom6H, GL30.GL_R11F_G11F_B10F);
        bloom1Fbo = createFbo(bloom1Tex, 0, "v3Bloom1");
        bloom2Fbo = createFbo(bloom2Tex, 0, "v3Bloom2");
        bloom3Fbo = createFbo(bloom3Tex, 0, "v3Bloom3");
        bloom4Fbo = createFbo(bloom4Tex, 0, "v3Bloom4");
        bloom5Fbo = createFbo(bloom5Tex, 0, "v3Bloom5");
        bloom6Fbo = createFbo(bloom6Tex, 0, "v3Bloom6");

        ensureV4TransTargets(cw, ch, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        v3AttachedDepthTex = mainDepthTex;
        v3TargetsReady = (hdrStatus == GL30.GL_FRAMEBUFFER_COMPLETE);
        if (v3TargetsReady) {
            LOG.info("[Bloodstream v3] Targets {}x{} (R11F HDR + main depth {} fmt=0x{} attach=0x{}, snapshot={}, skyHalf {}x{}, bloom 6-level {}x{}..{}x{}, v4Trans={})",
                    cw, ch, mainDepthTex, Integer.toHexString(mainDepthFmt), Integer.toHexString(depthAttach), v3SnapshotReady, skyHalfW, skyHalfH, bloom1W, bloom1H, bloom6W, bloom6H, v4TransTargetsReady);
        }
    }

    /** Allocates (or reuses at matching dimensions) the v4 transition prev/cur RGBA8 FBOs. */
    private void ensureV4TransTargets(int cw, int ch, int restoreFbo) {
        if (!V4_TRANS_ENABLED || cw <= 0 || ch <= 0) return;
        if (v4TransTargetsReady && v4TransW == cw && v4TransH == ch) return;
        disposeV4TransTargets();
        v4PrevFrameTex = createColorTex(cw, ch, GL11.GL_RGBA8);
        v4PrevFrameFbo = createFbo(v4PrevFrameTex, 0, "v4PrevFrame");
        int stPrev = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        v4CurFrameTex = createColorTex(cw, ch, GL11.GL_RGBA8);
        v4CurFrameFbo = createFbo(v4CurFrameTex, 0, "v4CurFrame");
        int stCur = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, restoreFbo);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, restoreFbo);
        if (stPrev == GL30.GL_FRAMEBUFFER_COMPLETE && stCur == GL30.GL_FRAMEBUFFER_COMPLETE) {
            v4TransW = cw;
            v4TransH = ch;
            v4TransTargetsReady = true;
        } else {
            disposeV4TransTargets();
        }
    }

    private void disposeV4TransTargets() {
        if (v4PrevFrameFbo != 0) { GL30.glDeleteFramebuffers(v4PrevFrameFbo); v4PrevFrameFbo = 0; }
        if (v4CurFrameFbo != 0) { GL30.glDeleteFramebuffers(v4CurFrameFbo); v4CurFrameFbo = 0; }
        if (v4PrevFrameTex != 0) { GlStateManager._deleteTexture(v4PrevFrameTex); v4PrevFrameTex = 0; }
        if (v4CurFrameTex != 0) { GlStateManager._deleteTexture(v4CurFrameTex); v4CurFrameTex = 0; }
        v4TransW = 0;
        v4TransH = 0;
        v4TransTargetsReady = false;
        v4PrevValid = false;
        resetV4TransState();
    }

    private void disposeV3CoreTargets() {
        int[] fbos = {v3HdrDepthFbo, v3ReflFbo, v3OpaqueDepthFbo, skyHalfFbo,
                bloom1Fbo, bloom2Fbo, bloom3Fbo, bloom4Fbo, bloom5Fbo, bloom6Fbo};
        for (int f : fbos) if (f != 0) GL30.glDeleteFramebuffers(f);
        int[] texs = {v3HdrTex, v3ReflTex, v3OpaqueDepthTex, skyHalfTex,
                bloom1Tex, bloom2Tex, bloom3Tex, bloom4Tex, bloom5Tex, bloom6Tex};
        for (int t : texs) if (t != 0) GlStateManager._deleteTexture(t);
        v3HdrDepthFbo = v3ReflFbo = v3OpaqueDepthFbo = skyHalfFbo = 0;
        bloom1Fbo = bloom2Fbo = bloom3Fbo = bloom4Fbo = bloom5Fbo = bloom6Fbo = 0;
        v3HdrTex = v3ReflTex = v3OpaqueDepthTex = skyHalfTex = 0;
        bloom1Tex = bloom2Tex = bloom3Tex = bloom4Tex = bloom5Tex = bloom6Tex = 0;
        v3AttachedDepthTex = 0;
        v3OpaqueDepthFmt = 0;
        v3SnapshotReady = false;
        v3SnapshotChecked = false;
        v3SnapshotErrorLogged = false;
        v3TargetsReady = false;
        v3Width = 0;
        v3Height = 0;
    }

    private void disposeV3Targets() {
        disposeV3CoreTargets();
        disposeV4TransTargets();
    }

    private void ensureDeferredTargets(int cw, int ch) {
        if (targetsReady && width == cw && height == ch) return;
        disposeV3Targets();
        disposeTargets();
        if (cw <= 0 || ch <= 0) return;
        width = cw; height = ch;
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);

        colortex0 = createColorTex(cw, ch, GL11.GL_RGBA8);
        colortex1 = createColorTex(cw, ch, GL11.GL_RGBA8);
        colortex2 = createColorTex(cw, ch, GL11.GL_RGBA8);

        // Private scene depth at render resolution (never samples/attaches MC main depth).
        sceneDepthTex = createDepthTex(cw, ch, GL_DEPTH_COMPONENT24);

        gbufferFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, gbufferFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colortex0, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT1, GL11.GL_TEXTURE_2D, colortex1, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT2, GL11.GL_TEXTURE_2D, colortex2, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, sceneDepthTex, 0);
        GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1, GL30.GL_COLOR_ATTACHMENT2});
        int st = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (st != GL30.GL_FRAMEBUFFER_COMPLETE) LOG.error("[Bloodstream v2] gbufferFbo incomplete: 0x{}", Integer.toHexString(st));

        depth1Tex = createDepthTex(cw, ch, GL_DEPTH_COMPONENT24);
        depth1Fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, depth1Fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depth1Tex, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        st = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (st != GL30.GL_FRAMEBUFFER_COMPLETE) LOG.error("[Bloodstream v2] depth1Fbo incomplete: 0x{}", Integer.toHexString(st));

        // R11F_G11F_B10F: 4 B/px HDR (half the memory bandwidth of RGBA16F on Apple M4).
        hdrTex = createColorTex(cw, ch, GL30.GL_R11F_G11F_B10F);
        hdrFbo = createFbo(hdrTex, 0, "hdr");
        hdrDepthFbo = createFbo(hdrTex, sceneDepthTex, "hdrDepth");

        hdrCopyTex = createColorTex(cw, ch, GL30.GL_R11F_G11F_B10F);
        hdrCopyFbo = createFbo(hdrCopyTex, 0, "hdrCopy");

        bloomQuarterW = Math.max(1, cw / 4);
        bloomQuarterH = Math.max(1, ch / 4);
        bloomQuarterTex = createColorTex(bloomQuarterW, bloomQuarterH, GL30.GL_R11F_G11F_B10F);
        bloomQuarterFbo = createFbo(bloomQuarterTex, 0, "bloomQuarter");

        bloomEighthW = Math.max(1, cw / 8);
        bloomEighthH = Math.max(1, ch / 8);
        bloomEighthTex = createColorTex(bloomEighthW, bloomEighthH, GL30.GL_R11F_G11F_B10F);
        bloomEighthFbo = createFbo(bloomEighthTex, 0, "bloomEighth");

        flashOutTex = createColorTex(cw, ch, GL11.GL_RGBA8);
        flashOutFbo = createFbo(flashOutTex, 0, "flashOut");

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        targetsReady = true;
        LOG.info("[Bloodstream v2] Targets {}x{} (3x RGBA8 MRT + scene depth + R11F HDR + R11F bloom {}x{}/{}x{})",
                cw, ch, bloomQuarterW, bloomQuarterH, bloomEighthW, bloomEighthH);
    }

    private void ensureShadowTarget(int res) {
        if (shadowFbo != 0 && shadowTex != 0 && shadowAllocRes == res) return;
        if (shadowFbo != 0) { GL30.glDeleteFramebuffers(shadowFbo); shadowFbo = 0; }
        if (shadowTex != 0) { GL11.glDeleteTextures(shadowTex); shadowTex = 0; }
        shadowAllocRes = res;
        shadowTex = GL11.glGenTextures();
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GlStateManager._bindTexture(shadowTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_WRAP_T, GL_CLAMP_TO_BORDER);
        GL11.glTexParameterfv(GL11.GL_TEXTURE_2D, GL_TEXTURE_BORDER_COLOR, new float[]{1f, 1f, 1f, 1f});
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_COMPARE_REF_TO_TEXTURE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL_TEXTURE_COMPARE_FUNC, GL11.GL_LEQUAL);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, res, res, 0,
                GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT, (ByteBuffer) null);
        GlStateManager._bindTexture(0);
        shadowFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, shadowFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, shadowTex, 0);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        int st = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (st != GL30.GL_FRAMEBUFFER_COMPLETE) LOG.error("[Bloodstream v2] shadowFbo incomplete: 0x{}", Integer.toHexString(st));
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void disposeTargets() {
        if (!targetsReady && width == 0) {
            // still fall through to clean any partial handles
        }
        int[] fbos = {gbufferFbo, depth1Fbo, hdrFbo, hdrDepthFbo, hdrCopyFbo, bloomQuarterFbo, bloomEighthFbo, flashOutFbo};
        for (int f : fbos) if (f != 0) GL30.glDeleteFramebuffers(f);
        int[] texs = {colortex0, colortex1, colortex2, sceneDepthTex, depth1Tex, hdrTex, hdrCopyTex, bloomQuarterTex, bloomEighthTex, flashOutTex};
        for (int t : texs) if (t != 0) GL11.glDeleteTextures(t);
        gbufferFbo = depth1Fbo = hdrFbo = hdrDepthFbo = hdrCopyFbo = bloomQuarterFbo = bloomEighthFbo = flashOutFbo = 0;
        colortex0 = colortex1 = colortex2 = sceneDepthTex = depth1Tex = hdrTex = hdrCopyTex = bloomQuarterTex = bloomEighthTex = flashOutTex = 0;
        targetsReady = false;
        width = 0; height = 0; rw = 0; rh = 0;
    }

    // ------------------------------------------------------------------
    // Lifecycle entry points (called from MixinLevelRenderer)
    // ------------------------------------------------------------------

    public void beginLevel(LevelRenderer self, BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                           Matrix4f modelView, Matrix4f projection) {
        activeThisFrame = false;
        if (disposed || !BloodstreamV2State.isActive()) return;
        if (!ensureGl()) return;
        try {
            this.frameCtx = ctx;
            this.camX = x; this.camY = y; this.camZ = z;
            beginFrame(ctx, x, y, z, modelView, projection);
            if (healthy && w > 0 && h > 0 && (v3ThisFrame ? v3TargetsReady : (forwardThisFrame || targetsReady))) {
                activeThisFrame = true;
                runShadowPassIfNeeded(self, x, y, z);
            }
        } catch (Throwable t) {
            fail("beginLevel", t);
        }
    }

    public void beginOpaqueGbuffer(LevelRenderer self, BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                                   Matrix4f modelView, Matrix4f projection) {
        if (!activeThisFrame) return;
        if (v3ThisFrame) {
            try {
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                String activeSlug = BloodstreamV2State.activePackSlug;
                ensurePackPrograms(activeSlug);
                boolean hasPackClouds = (activeSlug != null && curPackClouds != 0);
                boolean needClouds = (dim == 0) && (v3CloudStyleCur > 0.5f
                        || ((splitX >= 0f || (!v4TransActive && transProgress < 0.999f)) && v3CloudStylePrev > 0.5f)
                        || hasPackClouds);
                if (needClouds) {
                    syncBegin(SYNC_CLOUDS);
                    GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, skyHalfFbo);
                    GlStateManager._viewport(0, 0, skyHalfW, skyHalfH);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GlStateManager._disableDepthTest();
                    GlStateManager._depthMask(false);
                    GlStateManager._disableBlend();
                    GlStateManager._disableCull();
                    GlStateManager._disableScissorTest();
                    GlStateManager._colorMask(true, true, true, true);
                    bindTex(7, noiseTex);
                    bindTex(11, activePackNoiseTex());
                    bindTex(12, activePackAuxTex());
                    drawFullscreen(hasPackClouds ? curPackClouds : progV3CloudsHalf);
                    syncEnd(SYNC_CLOUDS);
                    GL20.glUseProgram(0);
                    GL30.glBindVertexArray(0);
                    GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                }
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                GlStateManager._viewport(0, 0, w, h);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL30.glClearBufferfv(GL11.GL_COLOR, 0, CLEAR_HDR);
                GlStateManager._disableBlend();
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._depthMask(true);
                GlStateManager._enableCull();
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                bindTex(11, activePackNoiseTex());
                bindTex(12, activePackAuxTex());
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.V3_OPAQUE;
                syncBegin(SYNC_GBUF);
                profiler.beginPhase(BloodstreamProfiler.GBUFFER);
            } catch (Throwable t) {
                fail("beginOpaqueGbuffer.v3", t);
            }
            return;
        }
        if (forwardThisFrame) {
            try {
                RenderTarget main = mc.getMainRenderTarget();
                if (main != null) {
                    GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, main.frameBufferId);
                    GlStateManager._viewport(0, 0, w, h);
                }
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                GlStateManager._disableBlend();
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._depthMask(true);
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.FORWARD_OPAQUE;
                syncBegin(SYNC_GBUF);
                profiler.beginPhase(BloodstreamProfiler.GBUFFER);
            } catch (Throwable t) {
                fail("beginOpaqueGbuffer", t);
            }
            return;
        }
        try {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, gbufferFbo);
            GlStateManager._viewport(0, 0, rw, rh);
            GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0, GL30.GL_COLOR_ATTACHMENT1, GL30.GL_COLOR_ATTACHMENT2});
            GlStateManager._disableBlend();
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);
            GlStateManager._disableScissorTest();
            GlStateManager._colorMask(true, true, true, true);
            // Clear only the three MRT color attachments; main depth (shared) is cleared by MC.
            for (int i = 0; i < 3; i++) {
                float[] c = CLEARS[i];
                GL30.glClearBufferfv(GL11.GL_COLOR, i, c);
            }
            BloodstreamV2State.phase = BloodstreamV2State.Phase.GBUFFER;
            syncBegin(SYNC_GBUF);
            profiler.beginPhase(BloodstreamProfiler.GBUFFER);
        } catch (Throwable t) {
            fail("beginOpaqueGbuffer", t);
        }
    }

    /** Called after cutout terrain: restrict entities/block entities to colortex0 only. */
    public void afterCutout() {
        if (!activeThisFrame) return;
        try {
            profiler.endPhase(BloodstreamProfiler.GBUFFER);
            if (v3ThisFrame) {
                syncEnd(SYNC_GBUF);
                // Keep hdrDepthFbo bound: entities and block entities draw straight into it.
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
                return;
            }
            if (forwardThisFrame) {
                syncEnd(SYNC_GBUF);
                // Keep mainFbo bound: entities and block entities draw straight into it.
                return;
            }
            GL20.glDrawBuffers(new int[]{GL30.GL_COLOR_ATTACHMENT0});
        } catch (Throwable ignored) {
            // best effort
        }
    }

    public void endOpaqueAndRunDeferred(LevelRenderer self, BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                                        Matrix4f modelView, Matrix4f projection) {
        if (!activeThisFrame) return;
        try {
            RenderTarget main = mc.getMainRenderTarget();
            if (main == null) return;
            if (v3ThisFrame) {
                syncEnd(SYNC_GBUF);
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                GlStateManager._viewport(0, 0, w, h);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._depthMask(false);
                GlStateManager._disableBlend();
                GlStateManager._disableCull();
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                String activeSlug = BloodstreamV2State.activePackSlug;
                ensurePackPrograms(activeSlug);
                bindTex(7, noiseTex);
                bindTex(8, skyHalfTex());
                bindTex(11, activePackNoiseTex());
                bindTex(12, activePackAuxTex());
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                profiler.beginPhase(BloodstreamProfiler.DEFERRED);
                syncBegin(SYNC_DEFERRED);
                drawFullscreen((activeSlug != null && curPackSky != 0) ? curPackSky : progV3SkyFull);
                syncEnd(SYNC_DEFERRED);
                profiler.endPhase(BloodstreamProfiler.DEFERRED);
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);

                // Snapshot opaque HDR (terrain + sky/clouds) and depth before V3_WATER for SSR/refraction/Beer-Lambert.
                if (v3SnapshotReady && profile >= 1 && activeSlug != null) {
                    boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
                    if (scissorEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
                    if (!v3SnapshotChecked) {
                        while (GL11.glGetError() != GL11.GL_NO_ERROR) {
                            // drain prior errors so we only attribute blit failures here
                        }
                    }
                    syncBegin(SYNC_HDRCOPY);
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, v3HdrDepthFbo);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, v3ReflFbo);
                    GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, v3OpaqueDepthFbo);
                    GL11.glReadBuffer(GL11.GL_NONE);
                    GL11.glDrawBuffer(GL11.GL_NONE);
                    GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
                    if (!v3SnapshotChecked) {
                        v3SnapshotChecked = true;
                        int err = GL11.glGetError();
                        if (err != GL11.GL_NO_ERROR && !v3SnapshotErrorLogged) {
                            v3SnapshotErrorLogged = true;
                            LOG.error("[Bloodstream v3] Opaque HDR/depth snapshot blit GL error: 0x{} (depthFmt=0x{})",
                                    Integer.toHexString(err), Integer.toHexString(v3OpaqueDepthFmt));
                        }
                    }
                    GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    syncEnd(SYNC_HDRCOPY);
                    if (scissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST);
                }

                GlStateManager._depthMask(true);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._enableCull();
                GlStateManager._enableBlend();
                GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                        GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
                bindTex(8, skyHalfTex());
                bindTex(9, v3ReflTex());
                bindTex(10, v3OpaqueDepthTex());
                bindTex(11, activePackNoiseTex());
                bindTex(12, activePackAuxTex());
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.V3_WATER;
                BloodstreamV2State.translucentRenderedThisFrame = true;
                if (PROFILE_SYNC) {
                    GL11.glFinish();
                    syncWaterStartNs = System.nanoTime();
                }
                return;
            }
            if (forwardThisFrame) {
                syncEnd(SYNC_GBUF);
                // Single-Pass Forward+: early-Z-rejected sky dome straight into mainFbo.
                // No depth copy, no deferred, no hdr copy.
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, main.frameBufferId);
                GlStateManager._viewport(0, 0, w, h);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._depthMask(false);
                GlStateManager._disableBlend();
                GlStateManager._disableCull();
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                bindTex(6, shadowTex);
                bindTex(7, noiseTex);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                profiler.beginPhase(BloodstreamProfiler.DEFERRED);
                drawFullscreen(BloodstreamV2State.isTransitionOrSplit() ? progSkyTrans : progSkyFast);
                profiler.endPhase(BloodstreamProfiler.DEFERRED);
                // Phase 5: translucent water alpha-blends straight over mainFbo.
                GlStateManager._depthMask(true);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._enableBlend();
                GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                        GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GlStateManager._enableCull();
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.FORWARD_WATER;
                BloodstreamV2State.translucentRenderedThisFrame = true;
                if (PROFILE_SYNC) {
                    GL11.glFinish();
                    syncWaterStartNs = System.nanoTime();
                }
                return;
            }
            syncEnd(SYNC_GBUF);

            // Phase 3: opaque scene depth -> depthtex1 (for water refraction probes)
            profiler.beginPhase(BloodstreamProfiler.DEPTH_COPY);
            syncBegin(SYNC_DEPTHCOPY);
            blitDepth(gbufferFbo, depth1Fbo, 0, 0, rw, rh);
            syncEnd(SYNC_DEPTHCOPY);
            profiler.endPhase(BloodstreamProfiler.DEPTH_COPY);

            // Phase 4: deferred.fsh -> hdrFbo
            profiler.beginPhase(BloodstreamProfiler.DEFERRED);
            syncBegin(SYNC_DEFERRED);
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrFbo);
            GlStateManager._viewport(0, 0, rw, rh);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GlStateManager._disableDepthTest();
            GlStateManager._depthMask(false);
            GlStateManager._disableBlend();
            GlStateManager._disableCull();
            GlStateManager._disableScissorTest();
            GlStateManager._colorMask(true, true, true, true);
            bindTex(0, colortex0);
            bindTex(1, colortex1);
            bindTex(2, colortex2);
            bindTex(3, depth1Tex);
            bindTex(4, 0);
            bindTex(5, 0);
            bindTex(6, shadowTex);
            bindTex(7, noiseTex);
            bindTex(8, todAtlasTex);
            bindTex(9, 0);
            drawFullscreen(progDeferred);
            syncEnd(SYNC_DEFERRED);
            profiler.endPhase(BloodstreamProfiler.DEFERRED);

            // Copy lit opaque HDR scene -> hdrCopyTex for refraction/SSR with zero feedback loop
            profiler.beginPhase(BloodstreamProfiler.DEPTH_COPY);
            syncBegin(SYNC_HDRCOPY);
            blitColor(hdrFbo, hdrCopyFbo, 0, 0, rw, rh);
            syncEnd(SYNC_HDRCOPY);
            profiler.endPhase(BloodstreamProfiler.DEPTH_COPY);

            // Phase 5: water pass binds hdrDepthFbo (hdrTex + main depth)
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrDepthFbo);
            GlStateManager._viewport(0, 0, rw, rh);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);
            GlStateManager._disableBlend();
            GlStateManager._disableCull();
            GlStateManager._disableScissorTest();
            GlStateManager._colorMask(true, true, true, true);
            BloodstreamV2State.phase = BloodstreamV2State.Phase.WATER;
            BloodstreamV2State.translucentRenderedThisFrame = true;
            if (PROFILE_SYNC) {
                GL11.glFinish();
                syncWaterStartNs = System.nanoTime();
            }
        } catch (Throwable t) {
            fail("endOpaqueAndRunDeferred", t);
        }
    }

    public void endTranslucent(LevelRenderer self, BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                               Matrix4f modelView, Matrix4f projection) {
        if (!activeThisFrame) return;
        if (v3ThisFrame) {
            try {
                // Keep hdrDepthFbo bound for particles & weather.
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                GlStateManager._viewport(0, 0, w, h);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
                GlStateManager._depthMask(true);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._disableBlend();
                GlStateManager._enableCull();
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            } catch (Throwable t) {
                fail("endTranslucent.v3", t);
            }
            return;
        }
        if (forwardThisFrame) {
            try {
                BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
                GlStateManager._depthMask(true);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._disableBlend();
                GlStateManager._enableCull();
                GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            } catch (Throwable t) {
                fail("endTranslucent", t);
            }
            return;
        }
        try {
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrDepthFbo);
            GlStateManager._viewport(0, 0, rw, rh);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);
            GlStateManager._enableBlend();
            GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE);
            GlStateManager._disableCull();
            BloodstreamV2State.phase = BloodstreamV2State.Phase.FULLSCREEN;
        } catch (Throwable t) {
            fail("endTranslucent", t);
        }
    }

    public void finishLevel(LevelRenderer self, BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                            Matrix4f modelView, Matrix4f projection) {
        if (!activeThisFrame) {
            BloodstreamV2State.clearFrame();
            return;
        }
        try {
            RenderTarget main = mc.getMainRenderTarget();
            if (main == null) return;
            int mainFbo = main.frameBufferId;
            if (PROFILE_SYNC) {
                GL11.glFinish();
                long now = System.nanoTime();
                if (syncWaterStartNs > 0L) {
                    syncAccumMs[SYNC_WATER] += (now - syncWaterStartNs) / 1_000_000f;
                    syncTouched[SYNC_WATER] = true;
                    syncWaterStartNs = 0L;
                }
            }

            if (v3ThisFrame) {
                GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
                GlStateManager._disableDepthTest();
                GlStateManager._depthMask(false);
                GlStateManager._disableBlend();
                GlStateManager._disableCull();
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);

                int v3BloomTex = blackTex;
                if (v3HasBloom) {
                    profiler.beginPhase(BloodstreamProfiler.BLOOM);
                    syncBegin(SYNC_BLOOM);
                    float rawThr = Float.isFinite(frameNow[57]) ? frameNow[57] : 0.85f;
                    float bloomThresh = Math.max(rawThr * 1.85f, 1.45f);
                    GL20.glUseProgram(progV3BloomDown);
                    GL30.glBindVertexArray(vao);

                    v3BloomPass(bloom1Fbo, bloom1W, bloom1H, 0, v3HdrTex, locV3BloomParamsDown, 1f / w, 1f / h, bloomThresh, 1f);
                    v3BloomPass(bloom2Fbo, bloom2W, bloom2H, 0, bloom1Tex, locV3BloomParamsDown, 1f / bloom1W, 1f / bloom1H, 0f, 0f);
                    v3BloomPass(bloom3Fbo, bloom3W, bloom3H, 0, bloom2Tex, locV3BloomParamsDown, 1f / bloom2W, 1f / bloom2H, 0f, 0f);
                    v3BloomPass(bloom4Fbo, bloom4W, bloom4H, 0, bloom3Tex, locV3BloomParamsDown, 1f / bloom3W, 1f / bloom3H, 0f, 0f);
                    v3BloomPass(bloom5Fbo, bloom5W, bloom5H, 0, bloom4Tex, locV3BloomParamsDown, 1f / bloom4W, 1f / bloom4H, 0f, 0f);
                    v3BloomPass(bloom6Fbo, bloom6W, bloom6H, 0, bloom5Tex, locV3BloomParamsDown, 1f / bloom5W, 1f / bloom5H, 0f, 0f);
                    bindTex(0, 0);

                    GlStateManager._enableBlend();
                    GlStateManager._blendFunc(GL11.GL_ONE, GL11.GL_ONE);
                    GL20.glUseProgram(progV3BloomUp);
                    GL30.glBindVertexArray(vao);

                    v3BloomPass(bloom5Fbo, bloom5W, bloom5H, 4, bloom6Tex, locV3BloomParamsUp, 1f / bloom6W, 1f / bloom6H, 0f, 0.85f);
                    v3BloomPass(bloom4Fbo, bloom4W, bloom4H, 4, bloom5Tex, locV3BloomParamsUp, 1f / bloom5W, 1f / bloom5H, 0f, 0.85f);
                    v3BloomPass(bloom3Fbo, bloom3W, bloom3H, 4, bloom4Tex, locV3BloomParamsUp, 1f / bloom4W, 1f / bloom4H, 0f, 0.85f);
                    v3BloomPass(bloom2Fbo, bloom2W, bloom2H, 4, bloom3Tex, locV3BloomParamsUp, 1f / bloom3W, 1f / bloom3H, 0f, 0.85f);
                    v3BloomPass(bloom1Fbo, bloom1W, bloom1H, 4, bloom2Tex, locV3BloomParamsUp, 1f / bloom2W, 1f / bloom2H, 0f, 0.85f);
                    GlStateManager._disableBlend();
                    v3BloomTex = bloom1Tex;
                    syncEnd(SYNC_BLOOM);
                    profiler.endPhase(BloodstreamProfiler.BLOOM);
                }

                profiler.beginPhase(BloodstreamProfiler.FINAL);
                syncBegin(SYNC_FINAL);
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
                GlStateManager._viewport(0, 0, w, h);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                bindTex(0, v3HdrTex);
                bindTex(4, v3BloomTex);
                bindTex(7, noiseTex);
                bindTex(8, skyHalfTex());
                bindTex(9, v3ReflTex());
                bindTex(10, v3OpaqueDepthTex());
                bindTex(11, activePackNoiseTex());
                bindTex(12, activePackAuxTex());
                String activeSlug = BloodstreamV2State.activePackSlug;
                ensurePackPrograms(activeSlug);
                boolean useTrans = BloodstreamV2State.isTransitionOrSplit() && !v4TransActive;
                int finalProg = useTrans
                        ? progV3Final
                        : (progV3FinalFast != 0 ? progV3FinalFast : progV3Final);
                if (activeSlug != null) {
                    if (useTrans) {
                        if (curPackFinal != 0) finalProg = curPackFinal;
                    } else if (curPackFinalFast != 0) {
                        finalProg = curPackFinalFast;
                    } else if (curPackFinal != 0) {
                        finalProg = curPackFinal;
                    }
                }
                {
                    BloodState stK = BloodState.get();
                    com.bloodstream.core.BloodKnobs kb = stK != null ? stK.knobs() : null;
                    GL20.glUseProgram(finalProg);
                    int kLoc = GL20.glGetUniformLocation(finalProg, "uV4Knobs");
                    if (kLoc >= 0) {
                        if (kb != null) GL20.glUniform4f(kLoc, kb.exposureMul, kb.contrastMul, kb.saturationMul, kb.temperature);
                        else GL20.glUniform4f(kLoc, 1.0f, 1.0f, 1.0f, 0.0f);
                    }
                    int kLoc2 = GL20.glGetUniformLocation(finalProg, "uV4Knobs2");
                    if (kLoc2 >= 0) {
                        if (kb != null) {
                            // Keep bloom/fog >= 0.002f when explicitly dragged to 0 so the > 0.001 un-uploaded uniform guard stays intact.
                            GL20.glUniform4f(kLoc2, Math.max(kb.bloomMul, 0.002f), Math.max(kb.fogMul, 0.002f),
                                    kb.emissiveGlowMul, kb.sunIntensityMul);
                        } else {
                            GL20.glUniform4f(kLoc2, 1.0f, 1.0f, 1.0f, 1.0f);
                        }
                    }
                }
                drawFullscreen(finalProg);
                if (v4TransActive) {
                    runV4TransitionOverlay(main, modelView, projection, BloodState.get(), false);
                } else if (V4_TRANS_ENABLED && transProgress >= 0.999f && splitX < 0f && !BloodState.get().vanillaPeek()) {
                    captureV4PrevFrame(main, modelView, projection, activePack);
                }
                syncEnd(SYNC_FINAL);
                profiler.endPhase(BloodstreamProfiler.FINAL);
                syncFlushFrame();
                if (frameCounter <= 3L || frameCounter == 30L) {
                    int err;
                    while ((err = GL11.glGetError()) != GL11.GL_NO_ERROR) {
                        LOG.warn("[Bloodstream v3] GL error 0x{} at finishLevel (frame={}, pack={})",
                                Integer.toHexString(err), frameCounter, activePack);
                    }
                }
                return;
            }
            if (forwardThisFrame) {
                // Single-Pass Forward+: nothing left to composite/blit/grade.
                if (PROFILE_SYNC) syncFlushFrame();
                return;
            }

            // No second depth blit: composite samples the main depth texture directly
            // (hdrCopyFbo has no depth attachment, so there is zero feedback loop).
            boolean flashSkip = (profile == 0);

            // Phase 6a: composite -> hdrCopyFbo (reads hdrTex, writes hdrCopyTex: zero feedback).
            // FLASH skips composite + bloom entirely and runs final straight on hdrTex.
            if (!flashSkip) {
                profiler.beginPhase(BloodstreamProfiler.COMPOSITE);
                syncBegin(SYNC_COMPOSITE);
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrCopyFbo);
                GlStateManager._viewport(0, 0, rw, rh);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                GlStateManager._disableDepthTest();
                GlStateManager._depthMask(false);
                GlStateManager._disableBlend();
                GlStateManager._disableCull();
                GlStateManager._disableScissorTest();
                GlStateManager._colorMask(true, true, true, true);
                bindTex(0, hdrTex);
                bindTex(1, 0);
                bindTex(2, 0);
                bindTex(3, sceneDepthTex);
                bindTex(4, 0);
                bindTex(5, 0);
                bindTex(6, shadowTex);
                bindTex(7, noiseTex);
                bindTex(8, 0);
                bindTex(9, 0);
                drawFullscreen(progComposite);
                syncEnd(SYNC_COMPOSITE);
                profiler.endPhase(BloodstreamProfiler.COMPOSITE);
            }

            // Phase 6b: bloom chain
            int bloomTexForFinal = blackTex;
            boolean bloomActive = !flashSkip && plan.bloomLevels > 0;
            if (bloomActive) {
                profiler.beginPhase(BloodstreamProfiler.BLOOM);
                syncBegin(SYNC_BLOOM);
                float bloomThresh = frameNow[57]; // frame[14].y
                if (!Float.isFinite(bloomThresh)) bloomThresh = 0.6f;
                // Effective HDR threshold: bloom only sun, torches, lava, brightest cloud rims.
                bloomThresh = Math.max(bloomThresh * 2.0f, 1.8f);

                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GlStateManager._viewport(0, 0, bloomQuarterW, bloomQuarterH);
                GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                bindTex(0, hdrCopyTex);
                GL20.glUseProgram(progBloomDown);
                GL30.glBindVertexArray(vao);
                if (locBloomParamsDown >= 0) GL20.glUniform4f(locBloomParamsDown, 1f / w, 1f / h, bloomThresh, 1f);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                bloomTexForFinal = bloomQuarterTex;

                if (plan.bloomLevels >= 2) {
                    GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomEighthFbo);
                    GlStateManager._viewport(0, 0, bloomEighthW, bloomEighthH);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    bindTex(0, bloomQuarterTex);
                    if (locBloomParamsDown >= 0) GL20.glUniform4f(locBloomParamsDown, 1f / bloomQuarterW, 1f / bloomQuarterH, 0f, 0f);
                    GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                    GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                    GlStateManager._viewport(0, 0, bloomQuarterW, bloomQuarterH);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    bindTex(4, bloomEighthTex);
                    GL20.glUseProgram(progBloomUp);
                    GL30.glBindVertexArray(vao);
                    if (locBloomParamsUp >= 0) GL20.glUniform4f(locBloomParamsUp, 1f / bloomEighthW, 1f / bloomEighthH, 0f, 0f);
                    GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                    bloomTexForFinal = bloomQuarterTex;
                }
                syncEnd(SYNC_BLOOM);
                profiler.endPhase(BloodstreamProfiler.BLOOM);
            }

            // Phase 7: final -> mainFbo (never samples main depth/color)
            profiler.beginPhase(BloodstreamProfiler.FINAL);
            syncBegin(SYNC_FINAL);
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
            GlStateManager._viewport(0, 0, w, h);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GlStateManager._disableDepthTest();
            GlStateManager._depthMask(false);
            GlStateManager._disableBlend();
            GlStateManager._disableCull();
            GlStateManager._disableScissorTest();
            GlStateManager._colorMask(true, true, true, true);
            bindTex(0, flashSkip ? hdrTex : hdrCopyTex);
            bindTex(1, 0);
            bindTex(2, 0);
            bindTex(3, depth1Tex);
            bindTex(4, bloomTexForFinal);
            bindTex(5, 0);
            bindTex(6, 0);
            bindTex(7, noiseTex);
            bindTex(8, 0);
            bindTex(9, gradeAtlasTex);
            drawFullscreen(progFinal);
            syncEnd(SYNC_FINAL);
            profiler.endPhase(BloodstreamProfiler.FINAL);
            syncFlushFrame();
        } catch (Throwable t) {
            fail("finishLevel", t);
        } finally {
            restoreMainState();
            activeThisFrame = false;
            BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
        }
    }

    // ------------------------------------------------------------------
    // Phase 0: frame setup (plan, UBO, shadow cache decision, FBOs)
    // ------------------------------------------------------------------

    private void beginFrame(BloodstreamV2State.FrameCtx ctx, double x, double y, double z,
                            Matrix4f modelView, Matrix4f projection) {
        v3ThisFrame = BloodstreamV2State.isV3HdrMode();
        forwardThisFrame = !v3ThisFrame && BloodstreamV2State.isForwardMode();
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) { healthy = false; return; }
        if (v3ThisFrame && (progV3CloudsHalf == 0 || progV3SkyFull == 0 || progV3BloomDown == 0
                || progV3BloomUp == 0 || progV3Final == 0)) {
            healthy = false;
            return;
        }
        if (PROFILE_SYNC) syncFrameStartNs = System.nanoTime();
        w = main.width;
        h = main.height;
        if (w <= 0 || h <= 0) return;
        ClientLevel level = mc.level;
        if (level == null) return;
        BloodState state = BloodState.get();
        if (state.isAtlasDirty() && state.reloadAtlasIfDirty()) {
            reloadShaders();
        }
        BloodKnobs knobs = state.knobs();

        long nowNs = System.nanoTime();
        timeSec = (nowNs - startNs) / 1e9f;
        frameTimeSec = prevFrameNs == 0L ? 0f : (nowNs - prevFrameNs) / 1e9f;
        prevFrameNs = nowNs;
        if (frameCounter == 0L) { prevCamX = x; prevCamY = y; prevCamZ = z; }
        float prevCamXf = (float) prevCamX, prevCamYf = (float) prevCamY, prevCamZf = (float) prevCamZ;

        activePack = state.activePackIndex();
        splitPack = state.splitPackIndex();
        boolean splitActive = state.splitScreen() && state.splitX() >= 0f;
        boolean transActive = state.transitionProgress() < 0.999f;
        prevPack = splitActive ? splitPack : (transActive ? state.prevPackIndex() : activePack);

        PackEntry activeEntry = state.getEntry(activePack);
        PackEntry prevEntry = (transActive || splitActive) ? state.getEntry(prevPack) : activeEntry;
        int curDim = dimensionOf(level);
        if (!v3ThisFrame || !isSameV4World(level, curDim)) {
            v4PrevValid = false;
            v4TransActive = false;
            v4TransVanilla = false;
        }
        // v4 dedicated pack shaders are Overworld-only (world0); fall back to shaders-v3 in Nether (-1) and End (+1).
        boolean v4DimAllowed = (curDim == 0);
        String curSlug = (v3ThisFrame && v4DimAllowed && BloodstreamV2State.isV4PacksEnabled() && activePack > 0 && !state.vanillaPeek())
                ? BloodstreamV2State.packSlugFor(activePack, activeEntry != null ? activeEntry.id : null)
                : null;
        String otherSlug = (v3ThisFrame && v4DimAllowed && BloodstreamV2State.isV4PacksEnabled() && prevPack > 0 && !state.vanillaPeek())
                ? BloodstreamV2State.packSlugFor(prevPack, prevEntry != null ? prevEntry.id : null)
                : null;
        boolean v4Endpoints = (activePack != prevPack);
        if (!V4_TRANS_ENABLED || !v3ThisFrame || splitActive || state.vanillaPeek() || !transActive || progV4Transition == 0) {
            if (v4TransActive || v4LastCompValid) resetV4TransState();
        } else if (!v4TransActive && v4PrevValid && v4Endpoints
                && (activePack != v4LastRenderedPack || (curSlug != null && curSlug.equals(otherSlug)))) {
            // Freeze v4PrevFrameTex + v4PrevMv as pack A for the entire transition.
            v4TransActive = true;
            v4TransTargetPack = activePack;
            v4LastCompValid = false;
        } else if (v4TransActive && activePack != v4TransTargetPack) {
            retargetV4Transition(activePack);
        }
        v4TransVanilla = false;

        String resolvedSlug = null;
        if (curSlug != null) {
            if (!transActive && !splitActive) {
                resolvedSlug = curSlug;
            } else if (!splitActive && V4_TRANS_ENABLED && (v4TransActive || otherSlug != null || prevPack == 0 || curSlug.equals(otherSlug))) {
                resolvedSlug = curSlug;
            } else if (curSlug.equals(otherSlug)) {
                resolvedSlug = curSlug;
            }
        }
        BloodstreamV2State.activePackSlug = resolvedSlug;
        if (resolvedSlug == null) {
            lastNoiseSlug = null;
            activePackNoiseTex = noiseTex;
            activePackNoiseSize = noiseTexSize;
            activePackAuxTex = noiseTex;
        } else if (!resolvedSlug.equals(lastNoiseSlug)) {
            lastNoiseSlug = resolvedSlug;
            activePackNoiseTex = loadPackNoise(resolvedSlug);
            activePackNoiseSize = packNoiseSizeCache.getOrDefault(resolvedSlug, noiseTexSize);
            activePackAuxTex = loadPackAux(resolvedSlug);
        }

        copyV3(activeEntry, v3Now);
        copyV3(prevEntry, v3Prev);
        v3SunPathRotDeg = v3Now[PackEntry.V3_SUN_PATH_ROT];
        if (resolvedSlug != null && BloodstreamV2State.isV4PacksEnabled()) {
            switch (resolvedSlug) {
                case "bsl", "comp-unbound" -> v3SunPathRotDeg = -40.0f;
                case "comp-reimagined" -> v3SunPathRotDeg = 0.0f;
                case "makeup" -> v3SunPathRotDeg = -25.0f;
                default -> {}
            }
            v3Now[PackEntry.V3_SUN_PATH_ROT] = v3SunPathRotDeg;
        }
        v3CloudStyleCur = v3Now[PackEntry.V3_CLOUD_V3_STYLE];
        v3CloudStylePrev = v3Prev[PackEntry.V3_CLOUD_V3_STYLE];

        float pt = ctx.delta != null ? ctx.delta.getGameTimeDeltaPartialTick(false) : 0f;
        float skyAngle = level.getTimeOfDay(pt);
        irisSunAngle = skyAngle < 0.75f ? skyAngle + 0.25f : skyAngle - 0.75f;
        irisShadowAngle = irisSunAngle < 0.5f ? irisSunAngle : irisSunAngle - 0.5f;
        float a = level.getSunAngle(pt);
        sunAngle = a;
        float bx = -(float) Math.sin(a);
        float by = (float) Math.cos(a);
        float rotRad = (float) Math.toRadians(v3SunPathRotDeg);
        float sy = by * (float) Math.cos(rotRad);
        float sz = -by * (float) Math.sin(rotRad);
        sunDir.set(bx, sy, sz);
        if (sunDir.lengthSquared() < 1e-8f) sunDir.set(0f, 1f, 0f);
        sunDir.normalize();
        if (sunDir.y >= -0.05f) lightDir.set(sunDir);
        else lightDir.set(-sunDir.x, -sunDir.y, -sunDir.z);
        isDay = clamp01((sunDir.y + 0.08f) / 0.16f);

        long dayTime = level.getDayTime();
        worldTimeTicks = (float) Math.floorMod(dayTime, 24000L);
        worldDay = (float) Math.floorDiv(dayTime, 24000L);
        worldTime01 = worldTimeTicks / 24000f;
        moonPhase = level.getMoonPhase();
        rain = level.getRainLevel(pt);
        thunder = level.getThunderLevel(pt);
        wetness = clamp01(rain);
        dim = (level.dimension() == Level.NETHER) ? -1 : (level.dimension() == Level.END ? 1 : 0);
        profile = Math.max(0, Math.min(4, state.profile()));
        double scale = 1.0;
        if (!v3ThisFrame && SCALE_OVERRIDE > 0.1 && SCALE_OVERRIDE <= 1.0) scale = SCALE_OVERRIDE;
        else if (!v3ThisFrame && !forwardThisFrame && (profile == 0 || profile == 1) && w > 1920) scale = 0.75;
        rw = v3ThisFrame ? w : Math.max(1, (int) Math.round(w * scale));
        rh = v3ThisFrame ? h : Math.max(1, (int) Math.round(h * scale));
        splitX = splitActive ? state.splitX() : -1f;
        transProgress = transActive ? clamp01(state.transitionProgress()) : 1f;
        transMode = knobs.transitionMode;
        waveRadius = knobs.waveRadius;
        rimWidth = 0.06f;
        float[] rim = knobs.rimRgb();
        rimR = rim[0]; rimG = rim[1]; rimB = rim[2];
        rimGlow = knobs.rimGlow;
        fxC = knobs.chromaticRipple;
        fxCel = knobs.celOverride > 0f ? knobs.celOverride : -1f;
        fxTilt = knobs.tiltOverride > 0f ? knobs.tiltOverride : -1f;
        fxTonemap = knobs.tonemapOverride > 0 ? (knobs.tonemapOverride - 1) : -1f;

        LocalPlayer player = mc.player;
        eyeWater = (player != null && player.isEyeInFluid(FluidTags.WATER)) ? 1f : 0f;
        nightVision = (player != null && player.hasEffect(MobEffects.NIGHT_VISION)) ? 1f : 0f;
        heldLight = computeHeldLight(player);
        eyeBlockLight = 0f;
        eyeSkyLight = 0f;
        eyeBrightBlock240 = 0f;
        eyeBrightSky240 = 0f;
        if (player != null) {
            try {
                BlockPos bb = player.blockPosition();
                int blk = level.getBrightness(LightLayer.BLOCK, bb);
                int sky = level.getBrightness(LightLayer.SKY, bb);
                eyeBlockLight = blk / 15f;
                eyeSkyLight = sky / 15f;
                eyeBrightBlock240 = blk * 16f;
                eyeBrightSky240 = sky * 16f;
            } catch (Throwable ignored) {
                // keep zeros
            }
        }
        if (!eyeBrightInit) {
            eyeBrightBlockSmooth = eyeBrightBlock240;
            eyeBrightSkySmooth = eyeBrightSky240;
            eyeBrightInit = true;
        } else {
            float dt = Math.max(0f, Math.min(0.25f, frameTimeSec > 0f ? frameTimeSec : (1f / 60f)));
            float alpha = 1f - (float) Math.exp(-dt * 3.0f);
            eyeBrightBlockSmooth += (eyeBrightBlock240 - eyeBrightBlockSmooth) * alpha;
            eyeBrightSkySmooth += (eyeBrightSky240 - eyeBrightSkySmooth) * alpha;
        }
        float[] fog = RenderSystem.getShaderFogColor();
        if (fog != null && fog.length >= 3) {
            fogR = finite(fog[0]);
            fogG = finite(fog[1]);
            fogB = finite(fog[2]);
        } else {
            fogR = fogG = fogB = 0f;
        }
        try {
            Vec3 camPos = ctx.camera != null ? ctx.camera.getPosition() : new Vec3(x, y, z);
            Vec3 skyCol = level.getSkyColor(camPos, pt);
            skyR = finite((float) skyCol.x);
            skyG = finite((float) skyCol.y);
            skyB = finite((float) skyCol.z);
        } catch (Throwable ignored) {
            skyR = skyG = skyB = 0f;
        }
        nearPlane = 0.05f;
        farPlane = Math.max(1f, mc.gameRenderer.getDepthFar());
        aspect = w / (float) h;

        // Sun screen-space position for composite godray falloff.
        try {
            Matrix4f viewRot = new Matrix4f(modelView);
            viewRot.m30(0f).m31(0f).m32(0f);
            Vector4f sv = viewRot.transform(new Vector4f(sunDir.x * 100f, sunDir.y * 100f, sunDir.z * 100f, 1f), new Vector4f());
            Vector4f sc = new Matrix4f(projection).transform(sv, new Vector4f());
            sunU = 0.5f; sunV = 0.5f; sunVis = 0f;
            if (sc.w > 1e-4f) {
                float nx = sc.x / sc.w;
                float ny = sc.y / sc.w;
                sunU = nx * 0.5f + 0.5f;
                sunV = ny * 0.5f + 0.5f;
                float edge = Math.max(Math.abs(nx), Math.abs(ny));
                sunVis = edge <= 1f ? 1f : Math.max(0f, 1f - (edge - 1f) / 0.35f);
            }
        } catch (Throwable ignored) {
            sunU = 0.5f; sunV = 0.5f; sunVis = 0f;
        }

        // Pack frame + style vectors: raw sRGB colors [0,1] from bshader_eval_frame / CPU evaluator.
        state.copyFrame(frameNow, styleNow);
        if (transActive || splitActive) {
            state.copyPrevFrame(framePrev, stylePrev);
        } else {
            System.arraycopy(frameNow, 0, framePrev, 0, 64);
            System.arraycopy(styleNow, 0, stylePrev, 0, 16);
        }

        // Frame plan (native or exact scheduler table fallback)
        float shadowStrength = frameNow[15]; // frame[3].w
        NativeBloodV2.get().planFrame(profile, w, h, dim, shadowStrength, false, planWords);
        plan.parse(planWords);
        if (!Float.isFinite(plan.shadowDist) || plan.shadowDist <= 0f) plan.shadowDist = 96f;
        plan.shadowDist *= Math.max(0.1f, Math.min(4f, knobs.shadowDistScale));
        if (!Float.isFinite(plan.shadowDistortion)) plan.shadowDistortion = 0.85f;
        if (!Float.isFinite(plan.normalBias)) plan.normalBias = 0.05f;
        if (plan.shadowRes <= 0) plan.shadowRes = 1024;
        if (plan.shadowRes > 4096) plan.shadowRes = 4096;
        if (profile == 0) {
            plan.shadowEnabled = 0;
            plan.bloomLevels = 0;
            plan.ssaoTaps = 0;
            plan.godraySteps = 0;
            plan.ssrSteps = 0;
        }
        if (v3ThisFrame) {
            if (profile >= 1) {
                plan.shadowEnabled = (dim == 0) ? 1 : 0;
                plan.shadowRes = (profile >= 4) ? 4096 : 2048;
                plan.shadowPcfTaps = (profile == 1) ? 4 : (profile == 2) ? 8 : (profile == 3) ? 12 : 16;
                float baseDist = (profile == 1) ? 128f : (profile == 2) ? 144f : (profile == 3) ? 176f : 256f;
                plan.shadowDist = Math.max(96f, baseDist * Math.max(0.1f, Math.min(4f, knobs.shadowDistScale)));
                plan.shadowDistortion = 0.82f;
                plan.bloomLevels = 6;
                if (resolvedSlug != null && BloodstreamV2State.isV4PacksEnabled()) {
                    switch (resolvedSlug) {
                        case "bsl" -> {
                            plan.shadowDist = 256.0f;
                            plan.shadowDistortion = 0.9f;
                            plan.shadowRes = 2048;
                        }
                        case "comp-reimagined", "comp-unbound" -> {
                            plan.shadowDist = 192.0f;
                            plan.shadowDistortion = 13.0f / 15.0f;
                            plan.shadowRes = 2048;
                        }
                        case "makeup" -> {
                            plan.shadowDist = 105.0f;
                            plan.shadowDistortion = 0.83f;
                            plan.shadowRes = 840;
                        }
                        default -> {}
                    }
                }
            } else {
                plan.shadowEnabled = 0;
                plan.bloomLevels = 0;
            }
        } else if (profile == 1) {
            plan.shadowDistortion = 0.82f;
            plan.shadowPcfTaps = 4;
            plan.ssaoTaps = 0;
            plan.godraySteps = Math.min(plan.godraySteps, 4);
            plan.ssrSteps = 0;
            plan.bloomLevels = Math.min(Math.max(plan.bloomLevels, 1), 2);
        }
        BloodstreamV2State.setShadowFocus(x, z, plan.shadowDist + 16f);
        if (dim != 0) plan.shadowEnabled = 0;
        plan.wavingEnabled = (plan.wavingEnabled != 0 && knobs.wavingEnabled) ? 1 : 0;
        v3HasBloom = v3ThisFrame && plan.bloomLevels > 0
                && (resolvedSlug != null || frameNow[58] > 0.005f || ((transActive || splitActive) && framePrev[58] > 0.005f));

        // Mark shadow dirty on profile / dimension / pack / shadow distance / distortion / sunPathRotation change.
        if (profile != lastProfile || dim != lastDim || activePack != lastPack) {
            if (lastProfile != -1) { BloodstreamV2State.markShadowDirty(); shadowLastFrame = frameCounter - 1000L; }
            lastProfile = profile;
            lastDim = dim;
            lastPack = activePack;
        }
        if (plan.shadowEnabled != 0 && (Math.abs(plan.shadowDist - cachedShadowDist) > 0.01f
                || Float.isNaN(cachedShadowDistortion) || Math.abs(plan.shadowDistortion - cachedShadowDistortion) > 1e-4f
                || Float.isNaN(cachedSunPathRot) || Math.abs(v3SunPathRotDeg - cachedSunPathRot) > 0.5f)) {
            BloodstreamV2State.markShadowDirty();
            shadowLastFrame = frameCounter - 1000L;
        }

        // Dirty-driven texel-snapped shadow map cache decision.
        boolean refresh = false;
        if (plan.shadowEnabled != 0) {
            refresh = shouldRenderShadow(x, y, z, sunAngle, plan);
            if (refresh) ensureShadowTarget(plan.shadowRes);
            if (shadowFbo == 0 || shadowTex == 0) {
                plan.shadowEnabled = 0;
                refresh = false;
            }
        } else {
            profiler.shadowCacheSkip();
        }
        shadowRefreshThisFrame = refresh;
        if (refresh) {
            NativeBloodV2.get().evalShadowMats(lightDir.x, lightDir.y, lightDir.z, 0f, plan.shadowDist, plan.shadowRes, x, y, z, shadowOut);
            System.arraycopy(shadowOut, 0, cachedShadowMV, 0, 16);
            System.arraycopy(shadowOut, 16, cachedShadowProj, 0, 16);
            System.arraycopy(shadowOut, 32, cachedShadowMatrix, 0, 16);
            System.arraycopy(shadowOut, 48, cachedShadowMatrixInv, 0, 16);
            cachedCamX = x; cachedCamY = y; cachedCamZ = z;
            cachedSunAngle = sunAngle;
            cachedSunPathRot = v3SunPathRotDeg;
            cachedShadowRes = plan.shadowRes;
            cachedShadowDist = plan.shadowDist;
            cachedShadowDistortion = plan.shadowDistortion;
            cachedShadowDim = dim;
            shadowValid = true;
            shadowLastFrame = frameCounter;
            BloodstreamV2State.shadowChunkDirty = false;
            System.arraycopy(cachedShadowMV, 0, frameShadowMV, 0, 16);
            System.arraycopy(cachedShadowProj, 0, frameShadowProj, 0, 16);
            System.arraycopy(cachedShadowMatrix, 0, frameShadowMatrix, 0, 16);
            System.arraycopy(cachedShadowMatrixInv, 0, frameShadowMatrixInv, 0, 16);
        } else if (shadowValid) {
            // World-locked cache reuse: M_frame = M_cached * T(cam - cachedCam) so shadows
            // stay glued to the world with zero sliding while walking between refreshes.
            float tx = (float) (x - cachedCamX);
            float ty = (float) (y - cachedCamY);
            float tz = (float) (z - cachedCamZ);
            NativeBloodV2 nativeV2 = NativeBloodV2.get();
            nativeV2.evalWorldLockedShadow(cachedShadowMV, tx, ty, tz, frameShadowMV);
            System.arraycopy(cachedShadowProj, 0, frameShadowProj, 0, 16);
            nativeV2.evalWorldLockedShadow(cachedShadowMatrix, tx, ty, tz, frameShadowMatrix);
            invert4(frameShadowMatrix, frameShadowMatrixInv);
        } else {
            plan.shadowEnabled = 0;
            setIdentity(frameShadowMV);
            setIdentity(frameShadowProj);
            setIdentity(frameShadowMatrix);
            setIdentity(frameShadowMatrixInv);
        }
        if (!shadowValid) plan.shadowEnabled = 0;

        if (v3ThisFrame) {
            ensureV3Targets(w, h, main.getDepthTextureId(), main.frameBufferId);
            if (!v3TargetsReady) {
                healthy = false;
                return;
            }
        } else if (!forwardThisFrame) {
            ensureDeferredTargets(rw, rh);
            if (!targetsReady) {
                healthy = false;
                return;
            }
        }

        if (frameCounter == 25L && LOG.isInfoEnabled()) {
            StringBuilder sb = new StringBuilder("[BloodstreamFrameDump] pack=").append(activePack).append(" prof=").append(profile);
            for (int i = 0; i < 16; i++) sb.append(" f").append(i).append("=(").append(fmt3(frameNow[i*4])).append(',').append(fmt3(frameNow[i*4+1])).append(',').append(fmt3(frameNow[i*4+2])).append(',').append(fmt3(frameNow[i*4+3])).append(')');
            for (int i = 0; i < 4; i++) sb.append(" s").append(i).append("=(").append(fmt3(styleNow[i*4])).append(',').append(fmt3(styleNow[i*4+1])).append(',').append(fmt3(styleNow[i*4+2])).append(',').append(fmt3(styleNow[i*4+3])).append(')');
            sb.append(" sunAngle=").append(fmt3(sunAngle)).append(" sunY=").append(fmt3(sunDir.y)).append(" far=").append(fmt3(farPlane));
            LOG.info(sb.toString());
        }

        // Fill + upload the single 1,792-byte std140 BloodUbo.
        profiler.beginPhase(BloodstreamProfiler.UBO);
        fillUbo(modelView, projection, x, y, z, prevCamXf, prevCamYf, prevCamZf, state);
        uploadUbo();
        profiler.endPhase(BloodstreamProfiler.UBO);

        prevCamX = x; prevCamY = y; prevCamZ = z;
        frameCounter++;
    }

    private boolean shouldRenderShadow(double x, double y, double z, float currentSunAngle, Plan p) {
        if (dim != 0 || p.shadowRes <= 0) {
            profiler.shadowCacheSkip();
            return false;
        }
        // Map UI shadow-cache modes to Blood's should_refresh_shadow policy:
        // 0 Off (every frame) -> 1 realtime; 1 4-Frame -> 4; 2 Smart Dirty -> 0 static cache.
        int uiMode = BloodState.get().knobs().shadowCacheMode;
        int nativeMode = uiMode <= 0 ? 1 : (uiMode == 1 ? 4 : 0);
        int eyeSky15 = Math.max(0, Math.min(15, Math.round(eyeSkyLight * 15f)));
        boolean sunChanged = Math.abs(currentSunAngle - cachedSunAngle) > 0.002f;
        boolean resChanged = p.shadowRes != cachedShadowRes;
        boolean dirtyChunk = BloodstreamV2State.shadowChunkDirty;
        // Throttle background chunk-meshing refreshes to at most once per 24 frames in Smart Dirty mode
        // so streaming chunks while flying at rd=24 never spike frame times every 5 frames.
        if (nativeMode == 0 && shadowValid && !sunChanged && !resChanged && dirtyChunk
                && (frameCounter - shadowLastFrame) < 24L) {
            dirtyChunk = false;
        }
        int decision = NativeBloodV2.get().shouldRefreshShadow(
                nativeMode, shadowValid ? 1 : 0, dirtyChunk ? 1 : 0,
                (int) (frameCounter & 0x7FFFFFFFL), (int) (shadowLastFrame & 0x7FFFFFFFL),
                dim, eyeSky15, y, p.shadowRes, cachedShadowRes,
                (x - cachedCamX) * 0.333333, (y - cachedCamY) * 0.333333, (z - cachedCamZ) * 0.333333,
                currentSunAngle - cachedSunAngle);
        if (decision == 2) {
            profiler.shadowCacheSkip();
            return false;
        }
        if (decision == 1) {
            profiler.shadowCacheMiss();
            return true;
        }
        profiler.shadowCacheHit();
        return false;
    }

    private void runShadowPassIfNeeded(LevelRenderer self, double x, double y, double z) {
        if (!activeThisFrame || !shadowRefreshThisFrame || !shadowValid || plan.shadowEnabled == 0 || shadowFbo == 0) return;
        try {
            profiler.beginPhase(BloodstreamProfiler.SHADOW);
            syncBegin(SYNC_SHADOW);
            GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, shadowFbo);
            GlStateManager._viewport(0, 0, plan.shadowRes, plan.shadowRes);
            GlStateManager._enableDepthTest();
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);
            GlStateManager._disableBlend();
            GlStateManager._disableScissorTest();
            GL11.glColorMask(false, false, false, false);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glClearDepth(1.0);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            BloodstreamV2State.phase = BloodstreamV2State.Phase.SHADOW;
            try {
                SodiumWorldRenderer renderer = SodiumWorldRenderer.instanceNullable();
                if (renderer != null) {
                    RenderDevice.enterManagedCode();
                    try {
                        renderer.drawChunkLayer(RenderType.solid(),
                                new ChunkRenderMatrices(new Matrix4f().set(frameShadowProj), new Matrix4f().set(frameShadowMV)),
                                x, y, z);
                    } finally {
                        RenderDevice.exitManagedCode();
                    }
                }
            } finally {
                BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
            }
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GlStateManager._enableCull();
            syncEnd(SYNC_SHADOW);
            profiler.endPhase(BloodstreamProfiler.SHADOW);
        } catch (Throwable t) {
            fail("shadowPass", t);
        }
    }

    // ------------------------------------------------------------------
    // UBO assembly (exact 1,792-byte std140 BloodUbo layout)
    // ------------------------------------------------------------------

    private void fillUbo(Matrix4f modelView, Matrix4f projection, double x, double y, double z,
                         float prevX, float prevY, float prevZ, BloodState state) {
        Matrix4f viewRot = new Matrix4f(modelView);
        viewRot.m30(0f).m31(0f).m32(0f);
        Matrix4f proj = new Matrix4f(projection);
        viewRot.get(tmpView);
        new Matrix4f(viewRot).invert().get(tmpViewInv);
        proj.get(tmpProj);
        new Matrix4f(proj).invert().get(tmpProjInv);

        putMat(0, tmpView);
        putMat(64, tmpViewInv);
        putMat(128, tmpProj);
        putMat(192, tmpProjInv);
        putMat(256, frameShadowMV);
        putMat(320, frameShadowProj);
        putMat(384, frameShadowMatrix);
        putMat(448, frameShadowMatrixInv);

        put4(512, (float) x, (float) y, (float) z, timeSec);                            // cameraPos
        put4(528, prevX, prevY, prevZ, frameTimeSec);                                     // prevCameraPos
        put4(544, w, h, 1f / w, 1f / h);                                                  // screenSize
        put4(560, nearPlane, farPlane, aspect, (float) frameCounter);                     // clipPlanes
        put4(576, sunDir.x, sunDir.y, sunDir.z, sunDir.y);                                // sunDirWorld
        put4(592, lightDir.x, lightDir.y, lightDir.z, isDay);                             // shadowLightDirWorld
        put4(608, sunU, sunV, sunVis, sunAngle);                                          // sunScreen
        put4(624, worldTime01, rain, wetness, (float) dim);                               // worldState
        put4(640, eyeWater, nightVision, thunder, heldLight);                             // playerState
        put4(656, plan.shadowRes, plan.shadowDist, plan.shadowPcfTaps, plan.shadowEnabled != 0 ? 1f : 0f); // shadowParams
        put4(672, plan.shadowDistortion, plan.normalBias, plan.godraySteps, plan.ssaoTaps); // shadowParams2
        put4(688, activePack, prevPack, profile, 1f);                                     // ctrl (bloodMode=1)
        put4(704, splitX, splitPack, plan.ssrSteps, plan.wavingEnabled != 0 ? 1f : 0f);   // split
        // When the post-tonemap v4 transition overlay is active, render pack B at 1.0 so
        // any fallback shaders-v3 stage never double-applies the transition rim/blend.
        v4UboSuppressedTrans = v4TransActive;
        put4(720, v4TransActive ? 1.0f : transProgress, transMode, waveRadius, rimWidth); // trans
        put4(736, rimR, rimG, rimB, rimGlow);                                             // transRim
        put4(752, fxC, fxCel, fxTilt, fxTonemap);                                         // fx

        for (int i = 0; i < 64; i++) uboBuf.putFloat(768 + i * 4, finite(frameNow[i]));
        for (int i = 0; i < 64; i++) uboBuf.putFloat(1024 + i * 4, finite(framePrev[i]));
        for (int i = 0; i < 16; i++) uboBuf.putFloat(1280 + i * 4, finite(styleNow[i]));
        for (int i = 0; i < 16; i++) uboBuf.putFloat(1344 + i * 4, finite(stylePrev[i]));

        // extra[24] at offset 1408 (96 floats) - zero then fill extra[0..5]
        for (int i = 0; i < 96; i++) uboBuf.putFloat(1408 + i * 4, 0f);
        try {
            PackEntry entry = state.getActiveEntry();
            if (entry != null && entry.palette != null && entry.palette.length >= 102) {
                float[] p = entry.palette;
                // extra[0] = netherFog.rgb, netherAmbient.r
                put4(1408, finite(p[27 * 3]), finite(p[27 * 3 + 1]), finite(p[27 * 3 + 2]), finite(p[28 * 3]));
                // extra[1] = endSky.rgb, endGlow.r
                put4(1424, finite(p[29 * 3]), finite(p[29 * 3 + 1]), finite(p[29 * 3 + 2]), finite(p[31 * 3]));
                // extra[2] = endFog.rgb, endGlow.g
                put4(1440, finite(p[30 * 3]), finite(p[30 * 3 + 1]), finite(p[30 * 3 + 2]), finite(p[31 * 3 + 1]));
                // extra[3] = auroraB.rgb, endGlow.b
                put4(1456, finite(p[33 * 3]), finite(p[33 * 3 + 1]), finite(p[33 * 3 + 2]), finite(p[31 * 3 + 2]));
                // extra[5] = fogRain.rgb, rainStrength
                put4(1488, finite(p[18 * 3]), finite(p[18 * 3 + 1]), finite(p[18 * 3 + 2]), rain);
            }
        } catch (Throwable ignored) {
            // extras keep zero fallbacks
        }
        // extra[4] = eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled
        put4(1472, eyeBlockLight, eyeSkyLight, plan.sssEnabled != 0 ? 1f : 0f, plan.fxaaEnabled != 0 ? 1f : 0f);

        // extra[6..10]: active pack v3 scalars (extra[6].x = sun_path_rot in radians)
        put4(1504, (float) Math.toRadians(v3Now[0]), v3Now[1], v3Now[2], v3Now[3]);
        put4(1520, v3Now[4], v3Now[5], v3Now[6], v3Now[7]);
        put4(1536, v3Now[8], v3Now[9], v3Now[10], v3Now[11]);
        put4(1552, v3Now[12], v3Now[13], v3Now[14], v3Now[15]);
        put4(1568, v3Now[16], v3Now[17], v3Now[18], v3Now[19]);
        // extra[11..15]: previous/split pack v3 scalars
        put4(1584, (float) Math.toRadians(v3Prev[0]), v3Prev[1], v3Prev[2], v3Prev[3]);
        put4(1600, v3Prev[4], v3Prev[5], v3Prev[6], v3Prev[7]);
        put4(1616, v3Prev[8], v3Prev[9], v3Prev[10], v3Prev[11]);
        put4(1632, v3Prev[12], v3Prev[13], v3Prev[14], v3Prev[15]);
        put4(1648, v3Prev[16], v3Prev[17], v3Prev[18], v3Prev[19]);
        // extra[16]: (renderDistBlocks, isHdrPass, hasBloom, sunPathRotDeg)
        float rdBlocks = Math.max(2, mc.options.getEffectiveRenderDistance()) * 16.0f;
        put4(1664, rdBlocks, v3ThisFrame ? 1f : 0f, v3HasBloom ? 1f : 0f, v3SunPathRotDeg);
        // extra[17]: (worldTime % 24000, worldDay, irisSunAngle, irisShadowAngle)
        put4(1680, finite(worldTimeTicks), finite(worldDay), finite(irisSunAngle), finite(irisShadowAngle));
        // extra[18]: (eyeBrightBlock, eyeBrightSky, eyeBrightBlockSmooth, eyeBrightSkySmooth) in 0..240
        put4(1696, finite(eyeBrightBlock240), finite(eyeBrightSky240), finite(eyeBrightBlockSmooth), finite(eyeBrightSkySmooth));
        // extra[19]: (fogColorR, fogColorG, fogColorB, centerDepthSmooth)
        put4(1712, finite(fogR), finite(fogG), finite(fogB), finite(centerDepthSmooth));
        // extra[20]: (skyColorR, skyColorG, skyColorB, shadowDist)
        put4(1728, finite(skyR), finite(skyG), finite(skyB), finite(plan.shadowDist));
        // extra[21]: (upPosition.xyz, frameTimeCounter)
        tmpVec.set(0f, 1f, 0f);
        viewRot.transformDirection(tmpVec);
        if (tmpVec.lengthSquared() > 1e-12f) tmpVec.normalize();
        else tmpVec.set(0f, 1f, 0f);
        tmpVec.mul(100f);
        float frameTimeCounter = Float.isFinite(demoFixedTimeSec) ? demoFixedTimeSec : (Float.isFinite(FIXED_TIME_COUNTER) ? FIXED_TIME_COUNTER : timeSec);
        put4(1744, finite(tmpVec.x), finite(tmpVec.y), finite(tmpVec.z), finite(frameTimeCounter));
        // extra[22]: (sunPosition.xyz, packNoiseSize)
        tmpVec.set(sunDir).mul(100f);
        viewRot.transformDirection(tmpVec);
        put4(1760, finite(tmpVec.x), finite(tmpVec.y), finite(tmpVec.z), (float) activePackNoiseSize);
        // extra[23]: (shadowLightPosition.xyz, moonPhase)
        tmpVec.set(lightDir).mul(100f);
        viewRot.transformDirection(tmpVec);
        put4(1776, finite(tmpVec.x), finite(tmpVec.y), finite(tmpVec.z), (float) moonPhase);
    }

    private static void copyV3(PackEntry entry, float[] dst) {
        if (entry != null && entry.v3 != null && entry.v3.length >= PackEntry.V3_FLOATS) {
            for (int i = 0; i < PackEntry.V3_FLOATS; i++) dst[i] = finite(entry.v3[i]);
        } else {
            float[] def = PackEntry.defaultV3();
            System.arraycopy(def, 0, dst, 0, PackEntry.V3_FLOATS);
        }
    }

    private static void v3BloomPass(int dstFbo, int dstW, int dstH, int srcUnit, int srcTex,
                                    int locParams, float tx, float ty, float z, float w) {
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, dstFbo);
        GlStateManager._viewport(0, 0, dstW, dstH);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        bindTex(srcUnit, srcTex);
        if (locParams >= 0) GL20.glUniform4f(locParams, tx, ty, z, w);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void putMat(int off, float[] m) {
        for (int i = 0; i < 16; i++) uboBuf.putFloat(off + i * 4, finite(m[i]));
    }

    private void put4(int off, float a, float b, float c, float d) {
        uboBuf.putFloat(off, a);
        uboBuf.putFloat(off + 4, b);
        uboBuf.putFloat(off + 8, c);
        uboBuf.putFloat(off + 12, d);
    }

    private void uploadUbo() {
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uboId);
        GL15.glBufferSubData(GL31.GL_UNIFORM_BUFFER, 0L, uboBuf);
        GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
    }

    // ------------------------------------------------------------------
    // Draw helpers + GL state restore
    // ------------------------------------------------------------------

    private void blitDepth(int srcFbo, int dstFbo, int sx, int sy, int sw, int sh) {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dstFbo);
        GL11.glDrawBuffer(GL11.GL_NONE);
        GL11.glReadBuffer(GL11.GL_NONE);
        GL30.glBlitFramebuffer(sx, sy, sx + sw, sy + sh, sx, sy, sx + sw, sy + sh, GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private void blitColor(int srcFbo, int dstFbo, int sx, int sy, int sw, int sh) {
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dstFbo);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL30.glBlitFramebuffer(sx, sy, sx + sw, sy + sh, sx, sy, sx + sw, sy + sh, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
    }

    private static void bindTex(int unit, int tex) {
        if (unit >= GlStateManager.TEXTURE_COUNT) {
            int prev = GlStateManager._getActiveTexture();
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL13.glActiveTexture(prev);
            return;
        }
        GlStateManager._activeTexture(GL13.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(tex);
    }

    private void drawFullscreen(int prog) {
        GL20.glUseProgram(prog);
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void restoreMainState() {
        try {
            RenderTarget main = mc != null ? mc.getMainRenderTarget() : null;
            if (main != null) {
                main.bindWrite(true);
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, main.frameBufferId);
            } else {
                GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
            }
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL20.glUseProgram(0);
            GL30.glBindVertexArray(0);
            GlStateManager._enableDepthTest();
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GlStateManager._depthFunc(GL11.GL_LEQUAL);
            GlStateManager._depthMask(true);
            GlStateManager._disableBlend();
            GlStateManager._enableCull();
            GlStateManager._disableScissorTest();
            GlStateManager._colorMask(true, true, true, true);
            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            for (int i = 0; i < 12; i++) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE0 + i);
                GlStateManager._bindTexture(0);
            }
            bindTex(12, 0);
            GlStateManager._activeTexture(GL13.GL_TEXTURE0);
            GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.disableBlend();
            RenderSystem.enableCull();
            RenderSystem.disableScissor();
            RenderSystem.colorMask(true, true, true, true);
        } catch (Throwable ignored) {
            // restore is best-effort
        }
    }

    private void fail(String where, Throwable t) {
        if (!failedLogged) {
            failedLogged = true;
            LOG.error("[Bloodstream v2] Pipeline error in {} (falling back to vanilla Sodium)", where, t);
        }
        healthy = false;
        activeThisFrame = false;
        v4PrevValid = false;
        v4TransActive = false;
        v4TransVanilla = false;
        BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
        BloodstreamV2State.clearFrame();
        restoreMainState();
    }

    // ------------------------------------------------------------------
    // Seamless v4 post-tonemap transitions (including Vanilla 0 <-> v4)
    // ------------------------------------------------------------------

    private static int dimensionOf(Level level) {
        if (level == null) return -9;
        if (level.dimension() == Level.NETHER) return -1;
        if (level.dimension() == Level.END) return 1;
        return 0;
    }

    private boolean isSameV4World(ClientLevel level, int dimId) {
        return level != null && v4LastLevel.get() == level && v4LastDim == dimId;
    }

    private boolean isV4VanillaTransition(BloodState s) {
        if (!V4_TRANS_ENABLED || !v4PrevValid || progV4Transition == 0) return false;
        if (!BloodstreamV2State.isV3HdrMode() || !BloodstreamV2State.isV4PacksEnabled()) return false;
        if (s == null || s.activePackIndex() != 0 || s.transitionProgress() >= 0.999f
                || s.splitScreen() || s.vanillaPeek()) {
            return false;
        }
        ClientLevel level = mc != null ? mc.level : null;
        if (!isSameV4World(level, dimensionOf(level))) return false;
        if (v4TransActive && v4TransVanilla) return true;
        int prev = s.prevPackIndex();
        return prev > 0 && v4PrevValid && progV4Transition != 0;
    }

    /**
     * End-of-level hook for Vanilla (pack 0) frames where MixinLevelRenderer skips the v2 pipeline:
     * runs the v4 transition overlay when transitioning from a v4 pack into Vanilla (before
     * RenderGuiEvent/Screen so the B drawer sits cleanly on top), and captures the steady-state
     * Vanilla frame so an upcoming Vanilla -> v4 transition has an exact zero-flash snapshot.
     */
    private void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        if (disposed || !healthy || activeThisFrame) return;
        if (!BloodstreamV2State.v2Installed || BloodstreamV2State.bypassed) return;
        if (mc == null || mc.level == null) return;
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null || main.width <= 0 || main.height <= 0) return;
        try {
            runV4TransitionOverlayIfActive(main, event.getModelViewMatrix(), event.getProjectionMatrix());
        } catch (Throwable t) {
            LOG.warn("[Bloodstream v4] Vanilla transition hook error: {}", t.toString());
            v4TransActive = false;
            v4TransVanilla = false;
        }
    }

    private void runV4TransitionOverlayIfActive(RenderTarget main, Matrix4f modelView, Matrix4f projection) {
        BloodState state = BloodState.get();
        if (!state.isInitialized() || state.vanillaPeek() || state.splitScreen()) {
            v4TransActive = false;
            v4TransVanilla = false;
            return;
        }
        if (!V4_TRANS_ENABLED || !BloodstreamV2State.isV3HdrMode() || !BloodstreamV2State.isV4PacksEnabled()) {
            v4TransActive = false;
            v4TransVanilla = false;
            return;
        }
        if (state.activePackIndex() != 0) return;
        if (state.transitionProgress() < 0.999f) {
            if (isV4VanillaTransition(state)) {
                if (!v4TransActive) {
                    v4TransActive = true;
                    v4TransVanilla = true;
                    v4TransTargetPack = 0;
                    v4LastCompValid = false;
                } else if (v4TransTargetPack != 0) {
                    v4TransVanilla = true;
                    retargetV4Transition(0);
                }
                runV4TransitionOverlay(main, modelView, projection, state, true);
            }
        } else {
            resetV4TransState();
            captureV4PrevFrame(main, modelView, projection, 0);
        }
    }

    private void captureV4PrevFrame(RenderTarget main, Matrix4f modelView, Matrix4f projection, int renderedPack) {
        if (!V4_TRANS_ENABLED || main == null || main.width <= 0 || main.height <= 0) return;
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null) return;
        int cw = main.width, ch = main.height;
        int mainFbo = main.frameBufferId;
        ensureV4TransTargets(cw, ch, mainFbo);
        if (!v4TransTargetsReady) return;
        int mainBuf = mainFbo > 0 ? GL30.GL_COLOR_ATTACHMENT0 : GL11.GL_BACK;
        boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean srgbEnabled = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        if (scissorEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
        if (srgbEnabled) GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, v4PrevFrameFbo);
        GL11.glReadBuffer(mainBuf);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL30.glBlitFramebuffer(0, 0, cw, ch, 0, 0, cw, ch, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainFbo);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        GL11.glReadBuffer(mainBuf);
        GL11.glDrawBuffer(mainBuf);
        if (srgbEnabled) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
        if (scissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST);
        copyRotationOnly(modelView, v4PrevMv);
        if (projection != null) v4PrevProj.set(projection);
        else v4PrevProj.identity();
        if (v4LastLevel.get() != level) v4LastLevel = new WeakReference<>(level);
        v4LastDim = dimensionOf(level);
        v4LastRenderedPack = renderedPack;
        v4PrevValid = true;
    }

    private void runV4TransitionOverlay(RenderTarget main, Matrix4f modelView, Matrix4f projection,
                                        BloodState state, boolean fromVanillaHook) {
        if (!V4_TRANS_ENABLED || !v4PrevValid || !v4TransTargetsReady
                || progV4Transition == 0 || vao == 0 || uboId == 0 || main == null) {
            return;
        }
        int cw = main.width, ch = main.height;
        if (cw != v4TransW || ch != v4TransH) return;
        int mainFbo = main.frameBufferId;
        int mainBuf = mainFbo > 0 ? GL30.GL_COLOR_ATTACHMENT0 : GL11.GL_BACK;

        boolean scissorEnabled = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        boolean srgbEnabled = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
        boolean depthEnabled = fromVanillaHook && GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = fromVanillaHook && GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean blendEnabled = fromVanillaHook && GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cullEnabled = fromVanillaHook && GL11.glIsEnabled(GL11.GL_CULL_FACE);

        if (scissorEnabled) GL11.glDisable(GL11.GL_SCISSOR_TEST);
        if (srgbEnabled) GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);

        // Copy pack B's completed frame out of mainFbo so sampling uCurFrame has zero feedback loop.
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, v4CurFrameFbo);
        GL11.glReadBuffer(mainBuf);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL30.glBlitFramebuffer(0, 0, cw, ch, 0, 0, cw, ch, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);

        if (fromVanillaHook) {
            uploadV4TransitionUbo(cw, ch, state);
        } else if (v4UboSuppressedTrans) {
            v4UboSuppressedTrans = false;
            put4(720, clamp01(transProgress), transMode, waveRadius, rimWidth);
            uploadUbo();
        } else {
            GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
        }

        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainFbo);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        GlStateManager._viewport(0, 0, cw, ch);
        GL11.glDrawBuffer(mainBuf);
        if (fromVanillaHook) {
            if (depthEnabled) GL11.glDisable(GL11.GL_DEPTH_TEST);
            if (depthMask) GL11.glDepthMask(false);
            if (blendEnabled) GL11.glDisable(GL11.GL_BLEND);
            if (cullEnabled) GL11.glDisable(GL11.GL_CULL_FACE);
            GlStateManager._colorMask(true, true, true, true);
        } else {
            GlStateManager._disableDepthTest();
            GlStateManager._depthMask(false);
            GlStateManager._disableBlend();
            GlStateManager._disableCull();
            GlStateManager._colorMask(true, true, true, true);
        }

        bindTex(0, v4PrevFrameTex);
        bindTex(1, v4CurFrameTex);
        bindTex(7, noiseTex != 0 ? noiseTex : blackTex);

        copyRotationOnly(modelView, v4TmpView);
        if (projection != null) v4TmpProj.set(projection);
        else v4TmpProj.identity();
        if (Math.abs(v4TmpView.determinant()) > 1e-10f && Math.abs(v4TmpProj.determinant()) > 1e-10f) {
            v4TmpView.invert();
            v4TmpProj.invert();
            v4TmpReproj.set(v4PrevProj).mul(v4PrevMv).mul(v4TmpView).mul(v4TmpProj);
        } else {
            v4TmpReproj.identity();
        }
        v4TmpReproj.get(v4TmpReprojArr);

        GL20.glUseProgram(progV4Transition);
        if (locV4TransReproj >= 0) {
            GL20.glUniformMatrix4fv(locV4TransReproj, false, v4TmpReprojArr);
        }
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

        GL20.glUseProgram(0);
        // Save the just-composited frame into v4CurFrameFbo (free for the rest of this frame)
        // so rapid mid-sweep hover changes can retarget cleanly via a single handle swap.
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, v4CurFrameFbo);
        GL11.glReadBuffer(mainBuf);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL30.glBlitFramebuffer(0, 0, cw, ch, 0, 0, cw, ch, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainFbo);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        copyRotationOnly(modelView, v4LastCompMv);
        if (projection != null) v4LastCompProj.set(projection);
        else v4LastCompProj.identity();
        v4LastCompValid = true;
        GL30.glBindVertexArray(0);
        bindTex(0, 0);
        bindTex(1, 0);
        bindTex(7, 0);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, 0);
        GL11.glReadBuffer(mainBuf);
        GL11.glDrawBuffer(mainBuf);

        if (fromVanillaHook) {
            if (depthMask) GL11.glDepthMask(true);
            if (depthEnabled) GL11.glEnable(GL11.GL_DEPTH_TEST);
            if (blendEnabled) GL11.glEnable(GL11.GL_BLEND);
            if (cullEnabled) GL11.glEnable(GL11.GL_CULL_FACE);
        }
        if (srgbEnabled) GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
        if (scissorEnabled) GL11.glEnable(GL11.GL_SCISSOR_TEST);
    }

    private void uploadV4TransitionUbo(int cw, int ch, BloodState state) {
        BloodKnobs knobs = state.knobs();
        float tSec = (System.nanoTime() - startNs) / 1e9f;
        float asp = cw / (float) Math.max(1, ch);
        float near = 0.05f;
        float far = (mc != null && mc.gameRenderer != null) ? Math.max(1f, mc.gameRenderer.getDepthFar()) : 256f;
        float[] rim = knobs.rimRgb();
        put4(512, (float) camX, (float) camY, (float) camZ, tSec);
        put4(544, cw, ch, 1f / cw, 1f / ch);
        put4(560, near, far, asp, (float) frameCounter);
        put4(720, clamp01(state.transitionProgress()), knobs.transitionMode, knobs.waveRadius, 0.06f);
        put4(736, rim[0], rim[1], rim[2], knobs.rimGlow);
        put4(752, knobs.chromaticRipple, -1f, -1f, -1f);
        uploadUbo();
    }

    private static void copyRotationOnly(Matrix4f src, Matrix4f dst) {
        if (src == null) {
            dst.identity();
            return;
        }
        dst.set(src).m30(0f).m31(0f).m32(0f).m03(0f).m13(0f).m23(0f).m33(1f);
    }

    // ------------------------------------------------------------------
    // Math + utilities
    // ------------------------------------------------------------------

    private static float finite(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static String fmt3(float v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static void setIdentity(float[] m) {
        java.util.Arrays.fill(m, 0f);
        m[0] = m[5] = m[10] = m[15] = 1f;
    }

    /** out = m * T(t) for column-major matrices (world-locked shadow cache translation). */
    private static void mulTranslate(float[] m, float tx, float ty, float tz, float[] out) {
        System.arraycopy(m, 0, out, 0, 12);
        for (int r = 0; r < 4; r++) {
            out[12 + r] = m[r] * tx + m[4 + r] * ty + m[8 + r] * tz + m[12 + r];
        }
    }

    private static void invert4(float[] m, float[] out) {
        try {
            Matrix4f mat = new Matrix4f().set(m);
            mat.invert();
            mat.get(out);
        } catch (Throwable t) {
            System.arraycopy(m, 0, out, 0, 16);
        }
    }

    private static float computeHeldLight(LocalPlayer player) {
        if (player == null) return 0f;
        try {
            if (isLightItem(player.getMainHandItem()) || isLightItem(player.getOffhandItem())) return 1f;
        } catch (Throwable ignored) {
            // no player inventory yet
        }
        return 0f;
    }

    private static boolean isLightItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
            String path = key == null ? "" : key.getPath();
            return path.contains("torch") || path.contains("lantern") || path.contains("campfire")
                    || path.contains("candle") || path.contains("glowstone") || path.contains("shroomlight")
                    || path.contains("lava_bucket") || path.contains("froglight");
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ------------------------------------------------------------------
    // Cleanup
    // ------------------------------------------------------------------

    public void dispose() {
        if (disposed) return;
        disposed = true;
        healthy = false;
        activeThisFrame = false;
        v4PrevValid = false;
        v4TransActive = false;
        v4TransVanilla = false;
        BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
        BloodstreamV2State.activePackSlug = null;
        try {
            clearV4PackCaches();
            disposeTargets();
            disposeV3Targets();
            if (shadowFbo != 0) { GL30.glDeleteFramebuffers(shadowFbo); shadowFbo = 0; }
            if (shadowTex != 0) { GL11.glDeleteTextures(shadowTex); shadowTex = 0; }
            if (progSkyFast != 0 && progSkyFast != progSkyTrans) GL20.glDeleteProgram(progSkyFast);
            if (progV3FinalFast != 0 && progV3FinalFast != progV3Final) GL20.glDeleteProgram(progV3FinalFast);
            int[] progs = {progDeferred, progComposite, progBloomDown, progBloomUp, progFinal, progFlashFinal,
                    progSkyTrans, progV3CloudsHalf, progV3SkyFull, progV3BloomDown, progV3BloomUp, progV3Final, progV4Transition};
            for (int p : progs) if (p != 0) GL20.glDeleteProgram(p);
            progDeferred = progComposite = progBloomDown = progBloomUp = progFinal = progFlashFinal = 0;
            progSkyTrans = progSkyFast = progV3CloudsHalf = progV3SkyFull = progV3BloomDown = progV3BloomUp = progV3Final = progV3FinalFast = progV4Transition = 0;
            locV4TransReproj = -1;
            int[] texs = {noiseTex, todAtlasTex, gradeAtlasTex, blackTex};
            for (int t : texs) if (t != 0) GL11.glDeleteTextures(t);
            noiseTex = todAtlasTex = gradeAtlasTex = blackTex = 0;
            if (vao != 0) { GL30.glDeleteVertexArrays(vao); vao = 0; }
            if (uboId != 0) { GL15.glDeleteBuffers(uboId); uboId = 0; }
        } catch (Throwable ignored) {
            // shutdown best effort
        }
    }
}
