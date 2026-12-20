package com.bloodstream.forge;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Standalone OpenGL 4.1 Core Bloodstream renderer for Forge. Uses no Iris types and no
 * Minecraft shader pipeline state: all passes draw a gl_VertexID fullscreen triangle into
 * private R11F_G11F_B10F framebuffers and restore every GL binding touched before returning.
 *
 * <p>Pass order per rendered frame (profiles 1..4): capture opaque scene (AFTER_BLOCK_ENTITIES)
 * -&gt; capture full scene (AFTER_LEVEL) -&gt; composite.fsh -&gt; 5-level bloom_down/bloom_up chain
 * -&gt; final.fsh into the main Minecraft target. Profile 0 (flash) skips composite/bloom and
 * runs flash_final.fsh directly against the captured scene.</p>
 */
public final class BloodstreamPipeline {
    private static final String RES_ROOT = "/assets/bloodstream/";
    private static final float TAU = 6.283185307179586f;
    private static final int BLOOM_LEVELS = 5;
    private static final int ACTIVE_TEX_UNITS = 8;
    private static final int GL_HALF_FLOAT = 0x140B;

    private static final String COPY_FSH = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uSrcColor;
            uniform sampler2D uSrcDepth;
            void main() {
                fragColor = vec4(textureLod(uSrcColor, vUv, 0.0).rgb, 1.0);
                gl_FragDepth = textureLod(uSrcDepth, vUv, 0.0).r;
            }
            """;

    private static final class Locs {
        int uInvProj, uInvView, uProj, uView;
        int uScreen, uCamera, uWorld, uSunDir, uSunScreen, uClip;
        int uCtrl, uSplit, uTrans, uTransRim, uFx;
        int uFrame, uPrevFrame, uStyle, uPrevStyle;
        int uBloomParams;
        int uColor, uDepth, uOpaqueColor, uOpaqueDepth, uBloom, uNoise, uGradeAtlas, uTodAtlas;
        int uSrcColor, uSrcDepth;

        void load(int prog) {
            uInvProj = GL20C.glGetUniformLocation(prog, "uInvProj");
            uInvView = GL20C.glGetUniformLocation(prog, "uInvView");
            uProj = GL20C.glGetUniformLocation(prog, "uProj");
            uView = GL20C.glGetUniformLocation(prog, "uView");
            uScreen = GL20C.glGetUniformLocation(prog, "uScreen");
            uCamera = GL20C.glGetUniformLocation(prog, "uCamera");
            uWorld = GL20C.glGetUniformLocation(prog, "uWorld");
            uSunDir = GL20C.glGetUniformLocation(prog, "uSunDir");
            uSunScreen = GL20C.glGetUniformLocation(prog, "uSunScreen");
            uClip = GL20C.glGetUniformLocation(prog, "uClip");
            uCtrl = GL20C.glGetUniformLocation(prog, "uCtrl");
            uSplit = GL20C.glGetUniformLocation(prog, "uSplit");
            uTrans = GL20C.glGetUniformLocation(prog, "uTrans");
            uTransRim = GL20C.glGetUniformLocation(prog, "uTransRim");
            uFx = GL20C.glGetUniformLocation(prog, "uFx");
            uFrame = GL20C.glGetUniformLocation(prog, "uFrame");
            uPrevFrame = GL20C.glGetUniformLocation(prog, "uPrevFrame");
            uStyle = GL20C.glGetUniformLocation(prog, "uStyle");
            uPrevStyle = GL20C.glGetUniformLocation(prog, "uPrevStyle");
            uBloomParams = GL20C.glGetUniformLocation(prog, "uBloomParams");
            uColor = GL20C.glGetUniformLocation(prog, "uColor");
            uDepth = GL20C.glGetUniformLocation(prog, "uDepth");
            uOpaqueColor = GL20C.glGetUniformLocation(prog, "uOpaqueColor");
            uOpaqueDepth = GL20C.glGetUniformLocation(prog, "uOpaqueDepth");
            uBloom = GL20C.glGetUniformLocation(prog, "uBloom");
            uNoise = GL20C.glGetUniformLocation(prog, "uNoise");
            uGradeAtlas = GL20C.glGetUniformLocation(prog, "uGradeAtlas");
            uTodAtlas = GL20C.glGetUniformLocation(prog, "uTodAtlas");
            uSrcColor = GL20C.glGetUniformLocation(prog, "uSrcColor");
            uSrcDepth = GL20C.glGetUniformLocation(prog, "uSrcDepth");
        }
    }

    private static final class Prog {
        final int id;
        final String label;
        final Locs loc = new Locs();

        Prog(int id, String label) {
            this.id = id;
            this.label = label;
        }
    }

    private static final class Target {
        int fbo;
        int colorTex;
        int depthTex;
        int width;
        int height;
        boolean hasDepth;
    }

    private static final class StateSnapshot {
        int fbo;
        int program;
        int vao;
        int activeTex;
        final int[] viewport = new int[4];
        final int[] tex2d = new int[ACTIVE_TEX_UNITS];
        boolean depthTest;
        boolean blend;
        boolean cull;
        boolean scissor;
    }

    private static final class FrameU {
        final Matrix4f proj = new Matrix4f();
        final Matrix4f invProj = new Matrix4f();
        final Matrix4f view = new Matrix4f();
        final Matrix4f invView = new Matrix4f();
        final float[] screen = new float[4];
        final float[] camera = new float[4];
        final float[] world = new float[4];
        final float[] sunDir = new float[4];
        final float[] sunScreen = new float[4];
        final float[] clip = new float[4];
        final float[] ctrl = new float[4];
        final float[] split = new float[4];
        final float[] trans = new float[4];
        final float[] transRim = new float[4];
        final float[] fx = new float[4];
        final float[] frame = new float[64];
        final float[] prevFrame = new float[64];
        final float[] style = new float[16];
        final float[] prevStyle = new float[16];
        final float[] matScratch = new float[16];
        final Vector4f vecScratch = new Vector4f();
    }

    private boolean initialized;
    private boolean failed;
    private CloudStatus savedCloudStatus = null;
    private boolean cloudHidden = false;
    private String lastError = "";
    private boolean usingFallbackTextures;

    private int targetW;
    private int targetH;
    private int emptyVao;
    private int bloomLevels = BLOOM_LEVELS;
    private float allocatedBloomScale = -1f;

    private Prog compositeProg;
    private Prog bloomDownProg;
    private Prog bloomUpProg;
    private Prog finalProg;
    private Prog flashProg;
    private Prog copyProg;

    private int noiseTex;
    private int gradeTex;
    private int todTex;

    private final Target sceneFbo = new Target();
    private final Target opaqueFbo = new Target();
    private final Target compFbo = new Target();
    private final Target flashOutFbo = new Target();
    private int opaqueTargetW;
    private int opaqueTargetH;
    private int opaqueDepthFormat;
    private final Target[] bloomFbos = new Target[BLOOM_LEVELS];

    private final FrameU frameU = new FrameU();
    private final long startNs = System.nanoTime();

    private static float srgbToLinear(float c) {
        if (!(c > 0f)) return 0f;
        if (c >= 1f) return 1f;
        return c <= 0.04045f ? (c / 12.92f) : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
    }

    private static void linearizePalette(float[] f) {
        for (int row = 0; row < 14; row++) {
            int i = row * 4;
            f[i] = srgbToLinear(f[i]);
            f[i + 1] = srgbToLinear(f[i + 1]);
            f[i + 2] = srgbToLinear(f[i + 2]);
        }
    }
    private boolean opaqueCaptured;

    public BloodstreamPipeline() {
        for (int i = 0; i < bloomFbos.length; i++) bloomFbos[i] = new Target();
    }

    public boolean isReady() {
        return initialized && !failed;
    }

    /** Hides vanilla flat clouds while Bloodstream renders procedural clouds; restores immediately otherwise. */
    public void syncCloudStatus(Minecraft mc, BloodState state) {
        if (mc == null || mc.options == null) return;
        boolean wantOff = !failed && state != null && state.isInitialized()
                && !state.vanillaPeek()
                && state.activePackIndex() > 0
                && state.cloudStyle() > 0
                && shouldRender(state);
        if (wantOff) {
            if (!cloudHidden) {
                CloudStatus prev = mc.options.cloudStatus().get();
                savedCloudStatus = prev != null ? prev : CloudStatus.FANCY;
                cloudHidden = true;
                mc.options.cloudStatus().set(CloudStatus.OFF);
            }
        } else if (cloudHidden) {
            restoreCloudStatus(mc);
        }
    }

    public void restoreCloudStatus(Minecraft mc) {
        if (!cloudHidden) return;
        if (mc != null && mc.options != null && savedCloudStatus != null) {
            try {
                mc.options.cloudStatus().set(savedCloudStatus);
            } catch (Throwable ignored) {
                // options unavailable during shutdown
            }
        }
        cloudHidden = false;
        savedCloudStatus = null;
    }

    public boolean isFailed() {
        return failed;
    }

    public String lastError() {
        return lastError == null ? "" : lastError;
    }

    public boolean usingFallbackTextures() {
        return usingFallbackTextures;
    }

    public boolean hasOpaqueCapture() {
        return opaqueCaptured;
    }

    /** True when the standalone pipeline should replace the vanilla level output this frame. */
    public static boolean shouldRender(BloodState state) {
        if (state == null) return false;
        if (state.vanillaPeek()) return false;
        if (state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && state.splitX() < 0.0f) return false;
        return true;
    }

    // ------------------------------------------------------------------
    // Frame stages
    // ------------------------------------------------------------------

    /**
     * Captures the pre-translucent scene (color + hardware depth) into private R11F_G11F_B10F /
     * DEPTH_COMPONENT24 textures at AFTER_BLOCK_ENTITIES for uOpaqueColor / uOpaqueDepth.
     */
    public void captureOpaque(Minecraft mc, BloodState state) {
        opaqueCaptured = false;
        if (mc == null || state == null || failed) return;
        if (!shouldRender(state)) return;
        if (state.profile() < 2) return; // pulse & flash: zero mid-frame capture/blit
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;
        int w = main.width;
        int h = main.height;
        if (w <= 0 || h <= 0) return;
        try {
            if (!ensureInit(w, h)) return;
            if (opaqueFbo.fbo == 0) return;
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, main.frameBufferId);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, opaqueFbo.fbo);
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            GL30C.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_NEAREST);
            GL30C.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
            opaqueCaptured = true;
        } catch (Throwable t) {
            markFailed("opaque capture", t);
        } finally {
            restoreMcState(main);
        }
    }

    /** Runs the full post chain at AFTER_LEVEL and writes the graded image into the main target. */
    public void render(RenderLevelStageEvent event, BloodState state) {
        if (event == null || state == null || failed) return;
        Minecraft mc = Minecraft.getInstance();
        syncCloudStatus(mc, state);
        if (!shouldRender(state)) {
            opaqueCaptured = false;
            return;
        }
        if (mc == null || mc.level == null) return;
        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;
        int w = main.width;
        int h = main.height;
        if (w <= 0 || h <= 0) return;
        try {
            if (!ensureInit(w, h)) return;
            int mainFbo = main.frameBufferId;
            int mainColorTex = main.getColorTextureId();
            int mainDepthTex = main.getDepthTextureId();
            if (mainColorTex <= 0 || mainDepthTex <= 0) return;
            updateFrameUniforms(event, state, main, w, h);
            int profile = Math.max(0, Math.min(4, state.profile()));
            if (profile < 2) opaqueCaptured = false;

            if (profile == 0) {
                // Profile 0 "flash": main color + depth -> flashOutFbo (RGBA8) -> same-format blit.
                if (flashOutFbo.fbo == 0) return;
                bindTarget(flashOutFbo, false);
                GlStateManager._glUseProgram(flashProg.id);
                bindCommonSamplers(mainColorTex, mainDepthTex, 0);
                uploadAll(flashProg.loc);
                drawTri();
                GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, flashOutFbo.fbo);
                GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, mainFbo);
                GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
                GL30C.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_NEAREST);
                return;
            }

            // Pass 1: composite reads main color + main depth directly -> compFbo (RGBA16F, .a = rawDepth)
            bindTarget(compFbo, false);
            GlStateManager._glUseProgram(compositeProg.id);
            bindCommonSamplers(mainColorTex, mainDepthTex, 0);
            uploadAll(compositeProg.loc);
            drawTri();

            // Pass 2: tiny R11F bloom chain (pulse: quarter -> eighth -> quarter additive)
            runBloom(profile, w, h);

            // Pass 3: final -> mainFbo (reads compFbo + bloom; NEVER binds mainDepthTex)
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, mainFbo);
            GlStateManager._viewport(0, 0, w, h);
            beginPassState(false);
            GlStateManager._glUseProgram(finalProg.id);
            bindTex(0, compFbo.colorTex);
            bindTex(1, 0);
            bindTex(2, 0); // NEVER mainColorTex while mainFbo is bound (feedback loop); vanilla sides ride in compFbo
            bindTex(3, opaqueCaptured ? opaqueFbo.depthTex : 0);
            bindTex(4, bloomFbos[0].colorTex);
            bindTex(5, noiseTex);
            bindTex(6, gradeTex);
            bindTex(7, todTex);
            uploadAll(finalProg.loc);
            drawTri();
        } catch (Throwable t) {
            markFailed("render", t);
        } finally {
            restoreMcState(main);
        }
    }

    private void runBloom(int profile, int w, int h) {
        float threshold = frameU.frame[14 * 4 + 1];
        if (!Float.isFinite(threshold) || threshold < 0f) threshold = 0f;
        float invW = 1f / Math.max(1, w);
        float invH = 1f / Math.max(1, h);
        int levels = profile <= 1 ? 2 : bloomLevels;

        for (int i = 0; i < levels; i++) {
            Target dst = bloomFbos[i];
            int srcTex;
            int srcW;
            int srcH;
            boolean first = (i == 0);
            if (first) {
                srcTex = compFbo.colorTex;
                srcW = compFbo.width;
                srcH = compFbo.height;
            } else {
                srcTex = bloomFbos[i - 1].colorTex;
                srcW = bloomFbos[i - 1].width;
                srcH = bloomFbos[i - 1].height;
            }
            bindTarget(dst, false);
            GlStateManager._glUseProgram(bloomDownProg.id);
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
            GlStateManager._bindTexture(srcTex);
            float span = first ? 2.0f : 1.0f;
            GL20C.glUniform4f(bloomDownProg.loc.uBloomParams, span / Math.max(1, srcW), span / Math.max(1, srcH), threshold, first ? 1f : 0f);
            GL20C.glUniform4f(bloomDownProg.loc.uScreen, w, h, invW, invH);
            drawTri();
        }

        // Additive tent upsample: each level absorbs the accumulated coarser level.
        for (int i = levels - 2; i >= 0; i--) {
            Target dst = bloomFbos[i];
            Target src = bloomFbos[i + 1];
            bindTarget(dst, true);
            GlStateManager._enableBlend();
            GlStateManager._blendFunc(GL11C.GL_ONE, GL11C.GL_ONE);
            GlStateManager._glUseProgram(bloomUpProg.id);
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + 4);
            GlStateManager._bindTexture(src.colorTex);
            GL20C.glUniform4f(bloomUpProg.loc.uBloomParams, 1f / Math.max(1, src.width), 1f / Math.max(1, src.height), 0f, 0f);
            GL20C.glUniform4f(bloomUpProg.loc.uScreen, w, h, invW, invH);
            drawTri();
            GlStateManager._disableBlend();
        }
    }

    private void updateFrameUniforms(RenderLevelStageEvent event, BloodState state, RenderTarget main, int w, int h) {
        FrameU u = frameU;
        u.proj.set(event.getProjectionMatrix());
        u.invProj.set(u.proj).invert();
        u.view.set(event.getPoseStack());
        u.invView.set(u.view).invert();

        u.screen[0] = w;
        u.screen[1] = h;
        u.screen[2] = 1f / w;
        u.screen[3] = 1f / h;

        Minecraft mc = Minecraft.getInstance();
        Camera camera = event.getCamera();
        float partial = event.getPartialTick();
        if (camera != null && camera.getPosition() != null) {
            u.camera[0] = (float) camera.getPosition().x;
            u.camera[1] = (float) camera.getPosition().y;
            u.camera[2] = (float) camera.getPosition().z;
        } else {
            u.camera[0] = 0f;
            u.camera[1] = 0f;
            u.camera[2] = 0f;
        }
        float elapsed = (System.nanoTime() - startNs) / 1_000_000_000f;
        u.camera[3] = elapsed % 3600f;

        ClientLevel level = mc.level;
        long dayTime = level != null ? level.getDayTime() : 6000L;
        float worldTime01 = (float) (Math.floorMod(dayTime, 24000L)) / 24000f;
        float sunAngle = worldTime01 * TAU;
        float rain = level != null ? clamp01(level.getRainLevel(partial)) : 0f;
        float thunder = level != null ? clamp01(level.getThunderLevel(partial)) : 0f;
        int dim = 0;
        if (level != null) {
            if (level.dimension().equals(Level.NETHER)) dim = -1;
            else if (level.dimension().equals(Level.END)) dim = 1;
        }

        u.world[0] = worldTime01;
        u.world[1] = sunAngle;
        u.world[2] = rain;
        u.world[3] = dim;

        // Sun arc: noon (t=0.25) at zenith, dawn (+X horizon), sunset (-X horizon).
        float phase = (worldTime01 - 0.25f) * TAU;
        float sx = -(float) Math.sin(phase);
        float sy = (float) Math.cos(phase);
        float sz = 0.16f;
        float sl = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sl < 1e-5f) sl = 1f;
        sx /= sl;
        sy /= sl;
        sz /= sl;

        u.sunDir[0] = sx;
        u.sunDir[1] = sy;
        u.sunDir[2] = sz;
        u.sunDir[3] = (camera != null && camera.getFluidInCamera() == FogType.WATER) ? 1f : 0f;

        // Project the sun direction into screen space for godrays.
        Vector4f v = u.vecScratch;
        v.set(sx, sy, sz, 0f);
        u.view.transform(v);
        u.proj.transform(v);
        float cw = v.w;
        float ndcX = Math.abs(cw) > 1e-6f ? v.x / cw : 0f;
        float ndcY = Math.abs(cw) > 1e-6f ? v.y / cw : 0f;
        float ndcZ = Math.abs(cw) > 1e-6f ? v.z / cw : 2f;
        boolean inView = cw > 1e-5f && ndcZ >= -1f && ndcZ <= 1f && Math.abs(ndcX) <= 1.15f && Math.abs(ndcY) <= 1.15f;
        u.sunScreen[0] = ndcX * 0.5f + 0.5f;
        u.sunScreen[1] = ndcY * 0.5f + 0.5f;
        u.sunScreen[2] = (inView && sy > 0f) ? 1f : 0f;
        u.sunScreen[3] = 0.05f;

        float far = Math.max(32f, mc.gameRenderer.getDepthFar());
        float nightVision = (mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)) ? 1f : 0f;
        u.clip[0] = 0.05f;
        u.clip[1] = far;
        u.clip[2] = thunder;
        u.clip[3] = nightVision;

        BloodKnobs knobs = state.knobs();
        float splitX = state.splitX();
        boolean splitOn = splitX >= 0f;
        int prevIdx = splitOn ? state.splitPackIndex() : state.prevPackIndex();
        u.ctrl[0] = state.activePackIndex();
        u.ctrl[1] = prevIdx;
        u.ctrl[2] = state.profile();
        u.ctrl[3] = 32f;

        u.split[0] = splitOn ? splitX : -1f;
        u.split[1] = state.splitPackIndex();
        u.split[2] = (opaqueCaptured && state.profile() >= 2) ? 1f : 0f;
        u.split[3] = 0f;

        u.trans[0] = state.transitionProgress();
        u.trans[1] = knobs.transitionMode;
        u.trans[2] = knobs.waveRadius;
        u.trans[3] = 0.09f;

        float[] rim = knobs.rimRgb();
        u.transRim[0] = rim[0];
        u.transRim[1] = rim[1];
        u.transRim[2] = rim[2];
        u.transRim[3] = knobs.rimGlow;

        u.fx[0] = knobs.chromaticRipple;
        u.fx[1] = -1f;
        u.fx[2] = -1f;
        u.fx[3] = knobs.tonemapOverride > 0 ? knobs.tonemapModeOverride() : -1f;

        state.copyFrame(u.frame, u.style);
        linearizePalette(u.frame);
        if (state.transitionProgress() < 0.999f || state.splitX() >= 0f) {
            state.copyPrevFrame(u.prevFrame, u.prevStyle);
            linearizePalette(u.prevFrame);
        }
    }

    // ------------------------------------------------------------------
    // GL initialization & resource management
    // ------------------------------------------------------------------

    private boolean ensureInit(int w, int h) {
        if (failed) return false;
        if (!initialized) {
            initializeGL();
            if (failed) return false;
        }
        float wantScale = currentBloomScale();
        if (w != targetW || h != targetH || wantScale != allocatedBloomScale) {
            resizeTargets(w, h);
        }
        return !failed;
    }

    private void initializeGL() {
        try {
            STBImage.stbi_set_flip_vertically_on_load(false);
            STBImage.stbi_set_flip_vertically_on_load_thread(0);
            String vsh = readResourceText("shaders/fullscreen.vsh");
            String composite = readResourceText("shaders/composite.fsh");
            String bloomDown = readResourceText("shaders/bloom_down.fsh");
            String bloomUp = readResourceText("shaders/bloom_up.fsh");
            String fin = readResourceText("shaders/final.fsh");
            String flash = readResourceText("shaders/flash_final.fsh");
            if (vsh == null || composite == null || bloomDown == null || bloomUp == null || fin == null || flash == null) {
                throw new IOException("Bundled Bloodstream GLSL shaders are missing from assets/bloodstream/shaders");
            }
            int vs = compileShader(GL20C.GL_VERTEX_SHADER, vsh, "fullscreen.vsh");
            compositeProg = buildProgram(vs, composite, "composite.fsh");
            bloomDownProg = buildProgram(vs, bloomDown, "bloom_down.fsh");
            bloomUpProg = buildProgram(vs, bloomUp, "bloom_up.fsh");
            finalProg = buildProgram(vs, fin, "final.fsh");
            flashProg = buildProgram(vs, flash, "flash_final.fsh");
            copyProg = buildProgram(vs, COPY_FSH, "copy.fsh");
            GL20C.glDeleteShader(vs);

            emptyVao = GL30C.glGenVertexArrays();
            loadAllTextures();
            initialized = true;
            lastError = "";
        } catch (Throwable t) {
            markFailed("init", t);
        }
    }

    private Prog buildProgram(int sharedVs, String fshSource, String label) {
        int fs = compileShader(GL20C.GL_FRAGMENT_SHADER, fshSource, label);
        int prog = GL20C.glCreateProgram();
        GL20C.glAttachShader(prog, sharedVs);
        GL20C.glAttachShader(prog, fs);
        GL20C.glLinkProgram(prog);
        int ok = GL20C.glGetProgrami(prog, GL20C.GL_LINK_STATUS);
        GL20C.glDeleteShader(fs);
        if (ok == 0) {
            String log = GL20C.glGetProgramInfoLog(prog, 8192);
            GL20C.glDeleteProgram(prog);
            throw new IllegalStateException(label + " link failed: " + log);
        }
        Prog p = new Prog(prog, label);
        p.loc.load(prog);
        // Bind sampler units immediately (program is current afterwards; caller restores state).
        GlStateManager._glUseProgram(prog);
        bindSamplerUnits(p);
        return p;
    }

    private static void bindSamplerUnits(Prog p) {
        int[] locs = {p.loc.uColor, p.loc.uDepth, p.loc.uOpaqueColor, p.loc.uOpaqueDepth, p.loc.uBloom, p.loc.uNoise, p.loc.uGradeAtlas, p.loc.uTodAtlas};
        for (int i = 0; i < locs.length; i++) {
            if (locs[i] >= 0) GL20C.glUniform1i(locs[i], i);
        }
        if (p.loc.uSrcColor >= 0) GL20C.glUniform1i(p.loc.uSrcColor, 0);
        if (p.loc.uSrcDepth >= 0) GL20C.glUniform1i(p.loc.uSrcDepth, 1);
    }

    private static int compileShader(int type, String src, String label) {
        int sh = GL20C.glCreateShader(type);
        GL20C.glShaderSource(sh, src);
        GL20C.glCompileShader(sh);
        if (GL20C.glGetShaderi(sh, GL20C.GL_COMPILE_STATUS) == 0) {
            String log = GL20C.glGetShaderInfoLog(sh, 8192);
            GL20C.glDeleteShader(sh);
            throw new IllegalStateException(label + " compile failed: " + log);
        }
        return sh;
    }

    private void markFailed(String where, Throwable t) {
        if (!failed) {
            failed = true;
            String msg = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage());
            lastError = where + ": " + msg;
            System.err.println("[Bloodstream] GL pipeline " + lastError);
            try {
                BloodState.get().setStatus("GL pipeline failed: " + lastError);
            } catch (Throwable ignored) {
                // best effort
            }
            try {
                close();
            } catch (Throwable ignored) {
                // best effort
            }
        }
    }

    /** Reloads the three lookup textures from bundled resources (no shader recompile). */
    public void reloadTextures() {
        if (!initialized || failed) return;
        StateSnapshot snap = snapshot();
        try {
            loadAllTextures();
        } catch (Throwable t) {
            markFailed("texture reload", t);
        } finally {
            restore(snap);
        }
    }

    /** Releases every GL object owned by the pipeline. Safe to call on shutdown. */
    public void close() {
        if (compositeProg != null) { GL20C.glDeleteProgram(compositeProg.id); compositeProg = null; }
        if (bloomDownProg != null) { GL20C.glDeleteProgram(bloomDownProg.id); bloomDownProg = null; }
        if (bloomUpProg != null) { GL20C.glDeleteProgram(bloomUpProg.id); bloomUpProg = null; }
        if (finalProg != null) { GL20C.glDeleteProgram(finalProg.id); finalProg = null; }
        if (flashProg != null) { GL20C.glDeleteProgram(flashProg.id); flashProg = null; }
        if (copyProg != null) { GL20C.glDeleteProgram(copyProg.id); copyProg = null; }
        if (noiseTex != 0) { GL11C.glDeleteTextures(noiseTex); noiseTex = 0; }
        if (gradeTex != 0) { GL11C.glDeleteTextures(gradeTex); gradeTex = 0; }
        if (todTex != 0) { GL11C.glDeleteTextures(todTex); todTex = 0; }
        destroyTarget(sceneFbo);
        destroyTarget(opaqueFbo);
        destroyTarget(compFbo);
        destroyTarget(flashOutFbo);
        for (Target t : bloomFbos) destroyTarget(t);
        opaqueTargetW = 0;
        opaqueTargetH = 0;
        opaqueDepthFormat = 0;
        if (emptyVao != 0) { GL30C.glDeleteVertexArrays(emptyVao); emptyVao = 0; }
        targetW = 0;
        targetH = 0;
        allocatedBloomScale = -1f;
        initialized = false;
    }

    // ------------------------------------------------------------------
    // Targets
    // ------------------------------------------------------------------

    private static float currentBloomScale() {
        BloodState state = BloodState.get();
        int profile = state != null ? state.profile() : 1;
        return profile >= 4 ? 0.5f : 0.25f;
    }

    private void resizeTargets(int w, int h) {
        destroyTarget(sceneFbo);
        createHdrTarget(compFbo, w, h);
        createRgba8Target(flashOutFbo, w, h);
        ensureOpaqueTarget(w, h);
        float scale = currentBloomScale();
        allocatedBloomScale = scale;
        int bw = Math.max(1, Math.round(w * scale));
        int bh = Math.max(1, Math.round(h * scale));
        for (int i = 0; i < bloomLevels; i++) {
            createTarget(bloomFbos[i], Math.max(1, bw >> i), Math.max(1, bh >> i), false);
        }
        targetW = w;
        targetH = h;
    }

    /** RGBA16F HDR target so .a carries rawDepth for final-pass transitions. */
    private void createHdrTarget(Target t, int w, int h) {
        destroyTarget(t);
        int fbo = GL30C.glGenFramebuffers();
        int color = GL11C.glGenTextures();
        GlStateManager._bindTexture(color);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_RGBA16F, w, h, 0, GL11C.GL_RGBA, GL_HALF_FLOAT, (ByteBuffer) null);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, color, 0);
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("HDR framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        t.fbo = fbo;
        t.colorTex = color;
        t.depthTex = 0;
        t.width = w;
        t.height = h;
        t.hasDepth = false;
    }

    /** RGBA8 target matching Minecraft's main target format (flash intermediate, hardware blit). */
    private void createRgba8Target(Target t, int w, int h) {
        destroyTarget(t);
        int fbo = GL30C.glGenFramebuffers();
        int color = GL11C.glGenTextures();
        GlStateManager._bindTexture(color);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, w, h, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, color, 0);
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("RGBA8 framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        t.fbo = fbo;
        t.colorTex = color;
        t.depthTex = 0;
        t.width = w;
        t.height = h;
        t.hasDepth = false;
    }

    private static int queryDepthFormat(int depthTex) {
        if (depthTex <= 0) return 0x81A6; // GL_DEPTH_COMPONENT24
        int prev = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, depthTex);
        int f = GL11C.glGetTexLevelParameteri(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_TEXTURE_INTERNAL_FORMAT);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, prev);
        return f;
    }

    private static int createDepthTex(int w, int h, int matchInternal) {
        int internal = 0x81A6;
        int format = GL11C.GL_DEPTH_COMPONENT;
        int type = GL11C.GL_UNSIGNED_INT;
        if (matchInternal == GL30C.GL_DEPTH24_STENCIL8) {
            internal = GL30C.GL_DEPTH24_STENCIL8; format = GL30C.GL_DEPTH_STENCIL; type = GL30C.GL_UNSIGNED_INT_24_8;
        } else if (matchInternal == GL30C.GL_DEPTH32F_STENCIL8) {
            internal = GL30C.GL_DEPTH32F_STENCIL8; format = GL30C.GL_DEPTH_STENCIL; type = GL30C.GL_FLOAT_32_UNSIGNED_INT_24_8_REV;
        } else if (matchInternal == GL30C.GL_DEPTH_COMPONENT32F) {
            internal = GL30C.GL_DEPTH_COMPONENT32F; format = GL11C.GL_DEPTH_COMPONENT; type = GL11C.GL_FLOAT;
        } else if (matchInternal == GL11C.GL_DEPTH_COMPONENT) {
            internal = GL11C.GL_DEPTH_COMPONENT; format = GL11C.GL_DEPTH_COMPONENT; type = GL11C.GL_FLOAT;
        }
        int tex = GL11C.glGenTextures();
        GlStateManager._bindTexture(tex);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, (ByteBuffer) null);
        return tex;
    }

    private void ensureOpaqueTarget(int w, int h) {
        Minecraft mc = Minecraft.getInstance();
        RenderTarget main = mc != null ? mc.getMainRenderTarget() : null;
        int dfmt = queryDepthFormat(main != null ? main.getDepthTextureId() : 0);
        if (opaqueFbo.fbo != 0 && opaqueTargetW == w && opaqueTargetH == h && opaqueDepthFormat == dfmt) return;
        destroyTarget(opaqueFbo);
        int fbo = GL30C.glGenFramebuffers();
        int color = GL11C.glGenTextures();
        GlStateManager._bindTexture(color);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, w, h, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        int depth = createDepthTex(w, h, dfmt);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, color, 0);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Opaque framebuffer incomplete: 0x" + Integer.toHexString(status));
        }
        opaqueFbo.fbo = fbo;
        opaqueFbo.colorTex = color;
        opaqueFbo.depthTex = depth;
        opaqueFbo.width = w;
        opaqueFbo.height = h;
        opaqueFbo.hasDepth = true;
        opaqueTargetW = w;
        opaqueTargetH = h;
        opaqueDepthFormat = dfmt;
    }

    private void createTarget(Target t, int w, int h, boolean withDepth) {
        destroyTarget(t);
        int fbo = GL30C.glGenFramebuffers();
        int color = GL11C.glGenTextures();
        GlStateManager._bindTexture(color);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL30C.GL_R11F_G11F_B10F, w, h, 0, GL11C.GL_RGB, GL11C.GL_FLOAT, (ByteBuffer) null);

        int depth = 0;
        if (withDepth) {
            depth = GL11C.glGenTextures();
            GlStateManager._bindTexture(depth);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL14C.GL_DEPTH_COMPONENT24, w, h, 0, GL11C.GL_DEPTH_COMPONENT, GL11C.GL_FLOAT, (ByteBuffer) null);
        }

        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, fbo);
        GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, color, 0);
        if (withDepth) {
            GL30C.glFramebufferTexture2D(GL30C.GL_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, depth, 0);
        }
        int status = GL30C.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
        if (status != GL30C.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("Framebuffer incomplete: 0x" + Integer.toHexString(status) + " (" + w + "x" + h + ")");
        }
        t.fbo = fbo;
        t.colorTex = color;
        t.depthTex = depth;
        t.width = w;
        t.height = h;
        t.hasDepth = withDepth;
    }

    private static void destroyTarget(Target t) {
        if (t.fbo != 0) {
            GL30C.glDeleteFramebuffers(t.fbo);
            t.fbo = 0;
        }
        if (t.colorTex != 0) {
            GL11C.glDeleteTextures(t.colorTex);
            t.colorTex = 0;
        }
        if (t.depthTex != 0) {
            GL11C.glDeleteTextures(t.depthTex);
            t.depthTex = 0;
        }
        t.width = 0;
        t.height = 0;
    }

    // ------------------------------------------------------------------
    // Lookup textures (STBImage from bundled resources, procedural fallbacks)
    // ------------------------------------------------------------------

    private void loadAllTextures() {
        int oldNoise = noiseTex;
        int oldGrade = gradeTex;
        int oldTod = todTex;
        boolean fallback = false;
        int[] out = new int[1];

        int n = loadTexture("textures/blood_noise.png", 256, 256, 0, true, out);
        if (n < 0) { fallback = true; }
        noiseTex = out[0];

        int g = loadTexture("textures/blood_grade_atlas.png", 256, 512, 1, false, out);
        if (g < 0) { fallback = true; }
        gradeTex = out[0];

        int t = loadTexture("textures/blood_tod_atlas.png", 256, 512, 2, false, out);
        if (t < 0) { fallback = true; }
        todTex = out[0];

        usingFallbackTextures = fallback;
        if (oldNoise != 0) GL11C.glDeleteTextures(oldNoise);
        if (oldGrade != 0) GL11C.glDeleteTextures(oldGrade);
        if (oldTod != 0) GL11C.glDeleteTextures(oldTod);
    }

    /**
     * Returns 0 when the bundled PNG loaded through STBImage, or -1 when the procedural
     * fallback texture was generated instead. The GL texture id is always written to out[0].
     */
    private int loadTexture(String resource, int fallbackW, int fallbackH, int kind, boolean repeat, int[] out) {
        ByteBuffer pixels = null;
        int w = 0;
        int h = 0;
        boolean stbLoaded = false;
        byte[] bytes = readResourceBytes(resource);
        if (bytes != null && bytes.length > 0) {
            ByteBuffer fileBuf = MemoryUtil.memAlloc(bytes.length);
            try {
                fileBuf.put(bytes);
                fileBuf.flip();
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    IntBuffer iw = stack.mallocInt(1);
                    IntBuffer ih = stack.mallocInt(1);
                    IntBuffer ic = stack.mallocInt(1);
                    pixels = STBImage.stbi_load_from_memory(fileBuf, iw, ih, ic, 4);
                    if (pixels != null) {
                        w = iw.get(0);
                        h = ih.get(0);
                        stbLoaded = w > 0 && h > 0;
                    }
                }
            } catch (Throwable ignored) {
                pixels = null;
                stbLoaded = false;
            } finally {
                MemoryUtil.memFree(fileBuf);
            }
        }
        if (!stbLoaded || pixels == null) {
            if (pixels != null) {
                STBImage.stbi_image_free(pixels);
            }
            w = fallbackW;
            h = fallbackH;
            pixels = generateFallback(kind, w, h);
            stbLoaded = false;
        }

        int tex = GL11C.glGenTextures();
        GlStateManager._bindTexture(tex);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, repeat ? GL11C.GL_REPEAT : GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, repeat ? GL11C.GL_REPEAT : GL12C.GL_CLAMP_TO_EDGE);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_LINEAR);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_LINEAR);
        boolean flipRows = kind == 1 && (pixels.get(1) & 0xFF) > 128;
        if (!flipRows) {
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, w, h, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, pixels);
        } else {
            byte[] in = new byte[w * h * 4];
            pixels.get(0, in);
            int rowBytes = w * 4;
            byte[] flipped = new byte[in.length];
            for (int y = 0; y < h; y++) {
                System.arraycopy(in, (h - 1 - y) * rowBytes, flipped, y * rowBytes, rowBytes);
            }
            ByteBuffer ub = BufferUtils.createByteBuffer(flipped.length);
            ub.put(flipped).flip();
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, w, h, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, ub);
        }
        if (stbLoaded) {
            STBImage.stbi_image_free(pixels);
        }
        out[0] = tex;
        return stbLoaded ? 0 : -1;
    }

    private static int hash3(int x, int y, int z) {
        int h = x * 374761393 + y * 668265263 + z * 1274126177;
        h = (h ^ (h >>> 13)) * 1274126177;
        return (h ^ (h >>> 16)) & 0x7fffffff;
    }

    private static float hash01(int x, int y, int z) {
        return (hash3(x, y, z) & 0xffff) / 65535f;
    }

    private ByteBuffer generateFallback(int kind, int w, int h) {
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        if (kind == 0) {
            // 256x256 tileable 4-channel noise: R value noise, G smooth fBM, B Voronoi ridges, A dither.
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    float u = x / (float) w;
                    float v = y / (float) h;
                    float r = hash01(x, y, 0);
                    float g = 0.5f * hash01(x, y, 1) + 0.25f * hash01((x / 2) & 127, (y / 2) & 127, 2)
                            + 0.15f * hash01((x / 4) & 63, (y / 4) & 63, 3) + 0.10f * hash01((x / 8) & 31, (y / 8) & 31, 4);
                    int cx = x / 32;
                    int cy = y / 32;
                    float best = 9f;
                    for (int oy = -1; oy <= 1; oy++) {
                        for (int ox = -1; ox <= 1; ox++) {
                            int gx = cx + ox;
                            int gy = cy + oy;
                            int wrapX = Math.floorMod(gx, w / 32);
                            int wrapY = Math.floorMod(gy, h / 32);
                            float px = (gx + hash01(wrapX, wrapY, 5)) * 32f / w;
                            float py = (gy + hash01(wrapX, wrapY, 6)) * 32f / h;
                            float dx = px - u;
                            float dy = py - v;
                            best = Math.min(best, dx * dx + dy * dy);
                        }
                    }
                    float b = 1f - clamp01((float) Math.sqrt(best) * 5.5f);
                    float a = hash01(x * 3 + 11, y * 5 + 7, 9);
                    putRGBA(buf, r, clamp01(g), b, a);
                }
            }
            return buf.flip();
        }
        if (kind == 1) {
            // 256x512: 32 stacked 16x16x16 identity grading LUTs (y = pack*16 + g, x = b*16 + r).
            for (int y = 0; y < h; y++) {
                int g = y & 15;
                for (int x = 0; x < w; x++) {
                    int b = x >> 4;
                    int r = x & 15;
                    putRGBA(buf, r / 15f, g / 15f, b / 15f, 1f);
                }
            }
            return buf.flip();
        }
        // kind == 2: 256x512 time-of-day atlas (32 stacked packs, 16 rows each, u = time of day).
        int rowsPerPack = 16;
        float[] c = new float[4];
        for (int y = 0; y < h; y++) {
            int row = y % rowsPerPack;
            for (int x = 0; x < w; x++) {
                float t = (x + 0.5f) / w;
                todFallback(row, t, c);
                putRGBA(buf, clamp01(c[0]), clamp01(c[1]), clamp01(c[2]), clamp01(c[3]));
            }
        }
        return buf.flip();
    }

    private static void putRGBA(ByteBuffer buf, float r, float g, float b, float a) {
        buf.put((byte) Math.round(clamp01(r) * 255f));
        buf.put((byte) Math.round(clamp01(g) * 255f));
        buf.put((byte) Math.round(clamp01(b) * 255f));
        buf.put((byte) Math.round(clamp01(a) * 255f));
    }

    private static void todFallback(int row, float t, float[] out) {
        float ang = (t - 2.5f) * TAU;
        float sunY = (float) Math.cos(ang);
        float day = smooth01(-0.12f, 26.0f, sunY);
        float horiz = clamp01(1f - Math.abs(sunY) * 1.6f);
        float night = 1f - day;
        out[3] = 1f;
        switch (row) {
            case 0 -> {
                mix3(1.0f, 0.62f, 0.36f, 1.0f, 0.96f, 0.88f, day, out);
                float k = 0.18f + 0.82f * day;
                out[0] *= k;
                out[1] *= k;
                out[2] *= k;
            }
            case 1 -> set3(out, 0.56f, 0.68f, 0.95f);
            case 2 -> mix3(0.06f, 0.09f, 0.17f, 0.55f, 0.68f, 0.90f, day, out);
            case 3 -> mix3(0.04f, 0.04f, 0.07f, 0.36f, 0.32f, 0.27f, day, out);
            case 4 -> mix3(0.02f, 0.04f, 0.11f, 0.16f, 0.43f, 0.84f, day, out);
            case 5 -> {
                mix3(0.07f, 0.10f, 0.20f, 0.64f, 0.81f, 0.98f, day, out);
                out[0] = lerp(out[0], 1.0f, horiz * 0.55f);
                out[1] = lerp(out[1], 0.58f, horiz * 0.55f);
                out[2] = lerp(out[2], 0.36f, horiz * 0.55f);
            }
            case 6 -> {
                mix3(0.07f, 0.10f, 0.19f, 0.66f, 0.80f, 0.95f, day, out);
                out[0] = lerp(out[0], 0.92f, horiz * 0.35f);
                out[2] = lerp(out[2], 0.62f, horiz * 0.35f);
            }
            case 7 -> {
                mix3(0.12f, 0.15f, 0.24f, 0.96f, 0.94f, 0.90f, day, out);
                out[0] = lerp(out[0], 1.0f, horiz * 0.45f);
                out[1] = lerp(out[1], 0.66f, horiz * 0.45f);
                out[2] = lerp(out[2], 0.44f, horiz * 0.45f);
            }
            case 8 -> mix3(0.04f, 0.06f, 0.11f, 0.50f, 0.58f, 0.72f, day, out);
            case 9 -> set3(out, 0.16f, 0.68f, 0.66f);
            case 10 -> set3(out, 0.04f, 0.28f, 0.42f);
            case 11 -> set3(out, 1.0f, 0.68f, 0.32f);
            case 12 -> set3(out, 0.22f, 0.32f, 0.50f);
            case 13 -> set3(out, 0.29f, 0.09f, 0.07f);
            case 14 -> set3(out, 0.05f, 0.03f, 0.10f);
            default -> {
                set3(out, 0.35f, 0.20f, night, 0.27f);
            }
        }
    }

    private static float smooth01(float e0, float e1, float x) {
        float t = clamp01((x - e0) / (e1 - e0));
        return t * t * (3f - 2f * t);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float[] mix3(float ar, float ag, float ab, float br, float bg, float bb, float t, float[] out) {
        out[0] = lerp(ar, br, t);
        out[1] = lerp(ag, bg, t);
        out[2] = lerp(ab, bb, t);
        return out;
    }

    private static float[] set3(float[] out, float r, float g, float b) {
        out[0] = r;
        out[1] = g;
        out[2] = b;
        return out;
    }

    private static float[] set3(float[] out, float r, float g, float b, float a) {
        out[0] = r;
        out[1] = g;
        out[2] = b;
        out[3] = a;
        return out;
    }

    // ------------------------------------------------------------------
    // Draw & uniform helpers
    // ------------------------------------------------------------------

    private void copyColorDepth(int srcColorTex, int srcDepthTex, Target dst) {
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, dst.fbo);
        GlStateManager._viewport(0, 0, dst.width, dst.height);
        GlStateManager._disableScissorTest();
        GlStateManager._disableBlend();
        GlStateManager._disableCull();
        GlStateManager._colorMask(true, true, true, true);
        GlStateManager._depthMask(true);
        GlStateManager._clearDepth(1.0);
        GlStateManager._clear(GL11C.GL_DEPTH_BUFFER_BIT, false);
        GlStateManager._enableDepthTest();
        GlStateManager._depthFunc(GL11C.GL_ALWAYS);
        GlStateManager._glUseProgram(copyProg.id);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        GlStateManager._bindTexture(srcColorTex);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + 1);
        GlStateManager._bindTexture(srcDepthTex);
        GlStateManager._glBindVertexArray(emptyVao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
    }

    private void bindTarget(Target t, boolean keepBlend) {
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, t.fbo);
        GlStateManager._viewport(0, 0, t.width, t.height);
        beginPassState(keepBlend);
    }

    private void beginPassState(boolean keepBlend) {
        GlStateManager._disableScissorTest();
        if (!keepBlend) GlStateManager._disableBlend();
        GlStateManager._disableCull();
        GlStateManager._disableDepthTest();
        GlStateManager._depthMask(false);
        GlStateManager._colorMask(true, true, true, true);
    }

    private void drawTri() {
        GlStateManager._glBindVertexArray(emptyVao);
        GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
    }

    private void bindCommonSamplers(int colorTex, int depthTex, int bloomTex) {
        int oc = opaqueCaptured ? opaqueFbo.colorTex : colorTex;
        int od = opaqueCaptured ? opaqueFbo.depthTex : depthTex;
        bindTex(0, colorTex);
        bindTex(1, depthTex);
        bindTex(2, oc);
        bindTex(3, od);
        bindTex(4, bloomTex);
        bindTex(5, noiseTex);
        bindTex(6, gradeTex);
        bindTex(7, todTex);
    }

    private static void bindTex(int unit, int tex) {
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + unit);
        GlStateManager._bindTexture(tex);
    }

    private void uploadAll(Locs L) {
        FrameU u = frameU;
        if (L.uProj >= 0) { u.proj.get(u.matScratch); GL20C.glUniformMatrix4fv(L.uProj, false, u.matScratch); }
        if (L.uInvProj >= 0) { u.invProj.get(u.matScratch); GL20C.glUniformMatrix4fv(L.uInvProj, false, u.matScratch); }
        if (L.uView >= 0) { u.view.get(u.matScratch); GL20C.glUniformMatrix4fv(L.uView, false, u.matScratch); }
        if (L.uInvView >= 0) { u.invView.get(u.matScratch); GL20C.glUniformMatrix4fv(L.uInvView, false, u.matScratch); }
        vec4(L.uScreen, u.screen);
        vec4(L.uCamera, u.camera);
        vec4(L.uWorld, u.world);
        vec4(L.uSunDir, u.sunDir);
        vec4(L.uSunScreen, u.sunScreen);
        vec4(L.uClip, u.clip);
        vec4(L.uCtrl, u.ctrl);
        vec4(L.uSplit, u.split);
        vec4(L.uTrans, u.trans);
        vec4(L.uTransRim, u.transRim);
        vec4(L.uFx, u.fx);
        if (L.uFrame >= 0) GL20C.glUniform4fv(L.uFrame, u.frame);
        if (L.uPrevFrame >= 0) GL20C.glUniform4fv(L.uPrevFrame, u.prevFrame);
        if (L.uStyle >= 0) GL20C.glUniform4fv(L.uStyle, u.style);
        if (L.uPrevStyle >= 0) GL20C.glUniform4fv(L.uPrevStyle, u.prevStyle);
    }

    private static void vec4(int loc, float[] v) {
        if (loc >= 0) GL20C.glUniform4f(loc, v[0], v[1], v[2], v[3]);
    }

    // ------------------------------------------------------------------
    // GL state save / restore
    // ------------------------------------------------------------------

    private static StateSnapshot snapshot() {
        StateSnapshot s = new StateSnapshot();
        s.fbo = GL11C.glGetInteger(GL30C.GL_FRAMEBUFFER_BINDING);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, s.viewport);
        s.program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        s.vao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        s.activeTex = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < ACTIVE_TEX_UNITS; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            s.tex2d[i] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        }
        GL13C.glActiveTexture(s.activeTex);
        s.depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        s.blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        s.cull = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        s.scissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        return s;
    }

    private static void restore(StateSnapshot s) {
        GlStateManager._disableScissorTest();
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, s.fbo);
        GlStateManager._viewport(s.viewport[0], s.viewport[1], s.viewport[2], s.viewport[3]);
        GlStateManager._glUseProgram(s.program);
        GlStateManager._glBindVertexArray(s.vao);
        for (int i = 0; i < ACTIVE_TEX_UNITS; i++) {
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + i);
            GlStateManager._bindTexture(s.tex2d[i]);
        }
        GlStateManager._activeTexture(s.activeTex);
        GlStateManager._colorMask(true, true, true, true);
        GlStateManager._depthMask(true);
        GlStateManager._depthFunc(GL11C.GL_LEQUAL);
        GlStateManager._blendFunc(GL11C.GL_SRC_ALPHA, GL11C.GL_ONE_MINUS_SRC_ALPHA);
        if (s.depthTest) GlStateManager._enableDepthTest(); else GlStateManager._disableDepthTest();
        if (s.blend) GlStateManager._enableBlend(); else GlStateManager._disableBlend();
        if (s.cull) GlStateManager._enableCull(); else GlStateManager._disableCull();
        if (s.scissor) GlStateManager._enableScissorTest(); else GlStateManager._disableScissorTest();
    }

    /** Restores known-good GL state and syncs GlStateManager/RenderSystem caches with zero queries. */
    private static void restoreMcState(RenderTarget main) {
        main.bindWrite(true);
        GL20C.glUseProgram(0);
        GL30C.glBindVertexArray(0);
        GL11C.glEnable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthMask(true);
        GL11C.glDisable(GL11C.GL_BLEND);
        GL11C.glEnable(GL11C.GL_CULL_FACE);
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        GL11C.glColorMask(true, true, true, true);
        GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        for (int i = 0; i < ACTIVE_TEX_UNITS; i++) {
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + i);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, 0);
            GlStateManager._activeTexture(GL13C.GL_TEXTURE0 + i);
            GlStateManager._bindTexture(0);
        }
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
        GlStateManager._activeTexture(GL13C.GL_TEXTURE0);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.disableScissor();
        RenderSystem.colorMask(true, true, true, true);
    }

    // ------------------------------------------------------------------
    // Resource helpers
    // ------------------------------------------------------------------

    private static byte[] readResourceBytes(String relative) {
        String path = RES_ROOT + relative;
        try (InputStream in = BloodstreamPipeline.class.getResourceAsStream(path)) {
            if (in == null) return null;
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private static String readResourceText(String relative) {
        byte[] bytes = readResourceBytes(relative);
        if (bytes == null) return null;
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public String debugSummary() {
        return String.format(Locale.ROOT, "pipeline[ready=%s failed=%s err=%s fallbackTex=%s %dx%d]",
                initialized && !failed, failed, lastError, usingFallbackTextures, targetW, targetH);
    }
}
