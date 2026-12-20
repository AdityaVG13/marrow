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
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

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

    // LUT + black texture
    private int noiseTex = 0, todAtlasTex = 0, gradeAtlasTex = 0, blackTex = 0;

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
    private int skyHalfTex = 0, skyHalfFbo = 0, skyHalfW = 1, skyHalfH = 1;
    private int bloom1Tex = 0, bloom1Fbo = 0, bloom1W = 1, bloom1H = 1;
    private int bloom2Tex = 0, bloom2Fbo = 0, bloom2W = 1, bloom2H = 1;
    private int bloom3Tex = 0, bloom3Fbo = 0, bloom3W = 1, bloom3H = 1;
    private int bloom4Tex = 0, bloom4Fbo = 0, bloom4W = 1, bloom4H = 1;

    // Shadow map + dirty-driven cache
    private int shadowFbo = 0, shadowTex = 0, shadowAllocRes = 0;
    private boolean shadowValid = false;
    private int cachedShadowRes = 0, cachedShadowDim = -9;
    private float cachedShadowDist = -1f;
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
    private float aspect = 1f, nearPlane = 0.05f, farPlane = 256f;
    private final BloodstreamProfiler profiler = BloodstreamProfiler.get();

    // ---- Opt-in synchronous GPU profiler (-Dbloodstream.profileSync=true) ----
    // When enabled, inserts GL11.glFinish() around each GPU phase and logs an EMA
    // every 30 frames as [BloodstreamProfSync]. NEVER calls glFinish() when false.
    private static final boolean PROFILE_SYNC = Boolean.getBoolean("bloodstream.profileSync");
    private static final double SCALE_OVERRIDE = parseScaleOverride();

    private static double parseScaleOverride() {
        try {
            return Double.parseDouble(System.getProperty("bloodstream.scale", "0"));
        } catch (Throwable t) {
            return 0.0;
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
        this.texturesDir = atlasDir.resolve("textures");
        INSTANCE = this;
    }

    public static BloodstreamV2Pipeline get() { return INSTANCE; }

    public static boolean isActive() {
        BloodstreamV2Pipeline p = INSTANCE;
        return p != null && p.healthy && !p.disposed && BloodstreamV2State.isActive();
    }

    public boolean isFrameActive() { return activeThisFrame; }
    public boolean isHealthy() { return healthy; }

    public int depth1Tex() { return depth1Tex; }
    public int hdrCopyTex() { return hdrCopyTex; }
    public int shadowTex() { return shadowTex; }
    public int noiseTex() { return noiseTex; }
    public int todAtlasTex() { return todAtlasTex; }
    public int gradeAtlasTex() { return gradeAtlasTex; }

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
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, zero);
        GlStateManager._bindTexture(0);

        float ms = (System.nanoTime() - t0) / 1_000_000f;
        LOG.info("[Bloodstream v2] Pipeline GL init ok in {} ms (6 programs, 1792B UBO, LUTs)", String.format(java.util.Locale.ROOT, "%.1f", ms));
        return true;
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
                        new String[]{"uNoise"}, new int[]{7});
            }
            if (v3SkyVsh != null && v3SkyFsh != null) {
                progV3SkyFull = linkSourceProgram(v3SkyVsh, v3SkyFsh, "v3_sky_full",
                        new String[]{"uNoise", "uSkyClouds"}, new int[]{7, 8});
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
                        new String[]{"uHdr", "uBloom", "uNoise"}, new int[]{0, 4, 7});
            }
            if (v3FsVsh != null && v3FinalFastFsh != null) {
                progV3FinalFast = linkSourceProgram(v3FsVsh, v3FinalFastFsh, "v3_final_hdr_fast",
                        new String[]{"uHdr", "uBloom"}, new int[]{0, 4});
            }
            if (progV3FinalFast == 0 && progV3Final != 0) {
                LOG.warn("[Bloodstream v3] final_hdr_fast unavailable; falling back to final_hdr");
                progV3FinalFast = progV3Final;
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
                    GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, iw, ih, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                    GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
                    STBImage.stbi_image_free(pixels);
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
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, fw, fh, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, fb);
        }
        GlStateManager._bindTexture(0);
        return tex;
    }

    private void loadTextures() {
        noiseTex = uploadPng("blood_noise.png", 256, 256, GL11.GL_REPEAT);
        todAtlasTex = uploadPng("blood_tod_atlas.png", 256, 512, GL12.GL_CLAMP_TO_EDGE);
        gradeAtlasTex = uploadPng("blood_grade_atlas.png", 256, 512, GL12.GL_CLAMP_TO_EDGE);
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

    private static int depthAttachmentPoint(int depthTexId) {
        int fmt = queryDepthFormat(depthTexId);
        return (fmt == GL30.GL_DEPTH24_STENCIL8 || fmt == GL30.GL_DEPTH32F_STENCIL8)
                ? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
    }

    private void ensureV3Targets(int cw, int ch, int mainDepthTex, int mainFbo) {
        if (cw <= 0 || ch <= 0 || mainDepthTex <= 0) return;
        if (v3TargetsReady && v3Width == cw && v3Height == ch) {
            if (v3AttachedDepthTex != mainDepthTex && v3HdrDepthFbo != 0) {
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL11.GL_TEXTURE_2D, 0, 0);
                GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, depthAttachmentPoint(mainDepthTex), GL11.GL_TEXTURE_2D, mainDepthTex, 0);
                int st = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
                if (st != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    LOG.error("[Bloodstream v3] hdrDepthFbo incomplete after depth re-attach: 0x{}", Integer.toHexString(st));
                    v3TargetsReady = false;
                } else {
                    v3AttachedDepthTex = mainDepthTex;
                }
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
            }
            return;
        }
        disposeTargets();
        disposeV3Targets();
        v3Width = cw;
        v3Height = ch;
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);

        v3HdrTex = createColorTex(cw, ch, GL30.GL_R11F_G11F_B10F);
        v3HdrDepthFbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, v3HdrDepthFbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, v3HdrTex, 0);
        int depthAttach = depthAttachmentPoint(mainDepthTex);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, depthAttach, GL11.GL_TEXTURE_2D, mainDepthTex, 0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        int hdrStatus = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (hdrStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOG.error("[Bloodstream v3] hdrDepthFbo incomplete: 0x{} (depthTex={}, attach=0x{})",
                    Integer.toHexString(hdrStatus), mainDepthTex, Integer.toHexString(depthAttach));
        }

        skyHalfW = Math.max(1, cw / 2);
        skyHalfH = Math.max(1, ch / 2);
        skyHalfTex = createColorTex(skyHalfW, skyHalfH, GL30.GL_RGBA16F);
        skyHalfFbo = createFbo(skyHalfTex, 0, "v3SkyHalf");

        bloom1W = Math.max(1, cw / 4);  bloom1H = Math.max(1, ch / 4);
        bloom2W = Math.max(1, cw / 8);  bloom2H = Math.max(1, ch / 8);
        bloom3W = Math.max(1, cw / 16); bloom3H = Math.max(1, ch / 16);
        bloom4W = Math.max(1, cw / 32); bloom4H = Math.max(1, ch / 32);
        bloom1Tex = createColorTex(bloom1W, bloom1H, GL30.GL_R11F_G11F_B10F);
        bloom2Tex = createColorTex(bloom2W, bloom2H, GL30.GL_R11F_G11F_B10F);
        bloom3Tex = createColorTex(bloom3W, bloom3H, GL30.GL_R11F_G11F_B10F);
        bloom4Tex = createColorTex(bloom4W, bloom4H, GL30.GL_R11F_G11F_B10F);
        bloom1Fbo = createFbo(bloom1Tex, 0, "v3Bloom1");
        bloom2Fbo = createFbo(bloom2Tex, 0, "v3Bloom2");
        bloom3Fbo = createFbo(bloom3Tex, 0, "v3Bloom3");
        bloom4Fbo = createFbo(bloom4Tex, 0, "v3Bloom4");

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        v3AttachedDepthTex = mainDepthTex;
        v3TargetsReady = (hdrStatus == GL30.GL_FRAMEBUFFER_COMPLETE);
        if (v3TargetsReady) {
            LOG.info("[Bloodstream v3] Targets {}x{} (R11F HDR + main depth {} fmt=0x{} attach=0x{}, skyHalf {}x{}, bloom 4-level {}x{}..{}x{})",
                    cw, ch, mainDepthTex, Integer.toHexString(queryDepthFormat(mainDepthTex)), Integer.toHexString(depthAttach), skyHalfW, skyHalfH, bloom1W, bloom1H, bloom4W, bloom4H);
        }
    }

    private void disposeV3Targets() {
        int[] fbos = {v3HdrDepthFbo, skyHalfFbo, bloom1Fbo, bloom2Fbo, bloom3Fbo, bloom4Fbo};
        for (int f : fbos) if (f != 0) GL30.glDeleteFramebuffers(f);
        int[] texs = {v3HdrTex, skyHalfTex, bloom1Tex, bloom2Tex, bloom3Tex, bloom4Tex};
        for (int t : texs) if (t != 0) GL11.glDeleteTextures(t);
        v3HdrDepthFbo = skyHalfFbo = bloom1Fbo = bloom2Fbo = bloom3Fbo = bloom4Fbo = 0;
        v3HdrTex = skyHalfTex = bloom1Tex = bloom2Tex = bloom3Tex = bloom4Tex = 0;
        v3AttachedDepthTex = 0;
        v3TargetsReady = false;
        v3Width = 0;
        v3Height = 0;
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
                boolean needClouds = (dim == 0) && (v3CloudStyleCur > 0.5f
                        || ((splitX >= 0f || transProgress < 0.999f) && v3CloudStylePrev > 0.5f));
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
                    drawFullscreen(progV3CloudsHalf);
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
                bindTex(7, noiseTex);
                bindTex(8, skyHalfTex);
                GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uboId);
                profiler.beginPhase(BloodstreamProfiler.DEFERRED);
                syncBegin(SYNC_DEFERRED);
                drawFullscreen(progV3SkyFull);
                syncEnd(SYNC_DEFERRED);
                profiler.endPhase(BloodstreamProfiler.DEFERRED);
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GlStateManager._depthMask(true);
                GlStateManager._enableDepthTest();
                GlStateManager._depthFunc(GL11.GL_LEQUAL);
                GlStateManager._enableCull();
                GlStateManager._enableBlend();
                GlStateManager._blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                        GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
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
                    bindTex(0, 0);

                    GlStateManager._enableBlend();
                    GlStateManager._blendFunc(GL11.GL_ONE, GL11.GL_ONE);
                    GL20.glUseProgram(progV3BloomUp);
                    GL30.glBindVertexArray(vao);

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
                int finalProg = BloodstreamV2State.isTransitionOrSplit()
                        ? progV3Final
                        : (progV3FinalFast != 0 ? progV3FinalFast : progV3Final);
                drawFullscreen(finalProg);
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
        copyV3(activeEntry, v3Now);
        copyV3(prevEntry, v3Prev);
        v3SunPathRotDeg = v3Now[PackEntry.V3_SUN_PATH_ROT];
        v3CloudStyleCur = v3Now[PackEntry.V3_CLOUD_V3_STYLE];
        v3CloudStylePrev = v3Prev[PackEntry.V3_CLOUD_V3_STYLE];

        float pt = ctx.delta != null ? ctx.delta.getGameTimeDeltaPartialTick(false) : 0f;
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

        worldTime01 = (float) (Math.floorMod(level.getDayTime(), 24000L)) / 24000f;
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
        if (player != null) {
            try {
                BlockPos bb = player.blockPosition();
                eyeBlockLight = level.getBrightness(LightLayer.BLOCK, bb) / 15f;
                eyeSkyLight = level.getBrightness(LightLayer.SKY, bb) / 15f;
            } catch (Throwable ignored) {
                // keep zeros
            }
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
                plan.bloomLevels = 4;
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
                && (frameNow[58] > 0.005f || ((transActive || splitActive) && framePrev[58] > 0.005f));

        // Mark shadow dirty on profile / dimension / pack / shadow distance / sunPathRotation change.
        if (profile != lastProfile || dim != lastDim || activePack != lastPack) {
            if (lastProfile != -1) BloodstreamV2State.markShadowDirty();
            lastProfile = profile;
            lastDim = dim;
            lastPack = activePack;
        }
        if (plan.shadowEnabled != 0 && (Math.abs(plan.shadowDist - cachedShadowDist) > 0.01f
                || Float.isNaN(cachedSunPathRot) || Math.abs(v3SunPathRotDeg - cachedSunPathRot) > 0.5f)) {
            BloodstreamV2State.markShadowDirty();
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
        int decision = NativeBloodV2.get().shouldRefreshShadow(
                nativeMode, shadowValid ? 1 : 0, BloodstreamV2State.shadowChunkDirty ? 1 : 0,
                (int) (frameCounter & 0x7FFFFFFFL), (int) (shadowLastFrame & 0x7FFFFFFFL),
                dim, eyeSky15, y, p.shadowRes, cachedShadowRes,
                x - cachedCamX, y - cachedCamY, z - cachedCamZ, currentSunAngle - cachedSunAngle);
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
        put4(720, transProgress, transMode, waveRadius, rimWidth);                        // trans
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
            for (int i = 0; i < 10; i++) {
                GlStateManager._activeTexture(GL13.GL_TEXTURE0 + i);
                GlStateManager._bindTexture(0);
            }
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
        BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
        BloodstreamV2State.clearFrame();
        restoreMainState();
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
        BloodstreamV2State.phase = BloodstreamV2State.Phase.IDLE;
        try {
            disposeTargets();
            disposeV3Targets();
            if (shadowFbo != 0) { GL30.glDeleteFramebuffers(shadowFbo); shadowFbo = 0; }
            if (shadowTex != 0) { GL11.glDeleteTextures(shadowTex); shadowTex = 0; }
            if (progSkyFast != 0 && progSkyFast != progSkyTrans) GL20.glDeleteProgram(progSkyFast);
            if (progV3FinalFast != 0 && progV3FinalFast != progV3Final) GL20.glDeleteProgram(progV3FinalFast);
            int[] progs = {progDeferred, progComposite, progBloomDown, progBloomUp, progFinal, progFlashFinal,
                    progSkyTrans, progV3CloudsHalf, progV3SkyFull, progV3BloomDown, progV3BloomUp, progV3Final};
            for (int p : progs) if (p != 0) GL20.glDeleteProgram(p);
            progDeferred = progComposite = progBloomDown = progBloomUp = progFinal = progFlashFinal = 0;
            progSkyTrans = progSkyFast = progV3CloudsHalf = progV3SkyFull = progV3BloomDown = progV3BloomUp = progV3Final = progV3FinalFast = 0;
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
