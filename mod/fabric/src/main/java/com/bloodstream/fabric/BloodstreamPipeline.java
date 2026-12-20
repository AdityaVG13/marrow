package com.bloodstream.fabric;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.core.PackEntry;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.Camera;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Standalone, Iris-free Bloodstream GL 4.1 Core renderer.
 *
 * <p>Pipeline:
 * <ul>
 *   <li>Slot 0 idle (vanilla pack, no transition, no split, no peek): exact zero-GL-cost bypass.</li>
 *   <li>Profile 0 (flash): one forward pass ({@code flash_final.fsh}) straight to the main target.</li>
 *   <li>Profiles 1..4 (pulse, artery, crimson, overdrive): 3-pass HDR pipeline
 *       ({@code composite.fsh} -&gt; R11F_G11F_B10F bloom down/up -&gt; {@code final.fsh}).</li>
 * </ul>
 * Every entry point saves and restores the full GL state it touches.
 */
public final class BloodstreamPipeline {
    private static final System.Logger LOG = System.getLogger("bloodstream");
    private static final String SHADER_ROOT = "/assets/bloodstream/shaders/";
    private static final int TAU_UNITS = 8;

    private final BloodState state;
    private boolean glReady = false;
    private boolean broken = false;
    private boolean loggedError = false;
    private boolean pendingReload = false;
    private CloudStatus savedCloudStatus = null;
    private boolean cloudHidden = false;

    private int vao = 0;

    // Programs (GLSL 4.10 core)
    private Program compositeProg;
    private Program bloomDownProg;
    private Program bloomUpProg;
    private Program finalProg;
    private Program flashProg;

    // Textures
    private int noiseTex = 0;
    private int gradeTex = 0;
    private int todTex = 0;
    private int blackTex = 0;

    // Capture FBOs (main scene color + hardware depth)
    private int sceneFbo = 0, sceneColorTex = 0, sceneDepthTex = 0, sceneW = 0, sceneH = 0;
    private int opaqueFbo = 0, opaqueColorTex = 0, opaqueDepthTex = 0, opaqueW = 0, opaqueH = 0;
    private boolean hasOpaque = false;

    // HDR composite + bloom FBOs
    private int hdrFbo = 0, hdrTex = 0, hdrW = 0, hdrH = 0;
    private boolean hdrFloat16 = true;
    private int bloomDownFbo = 0, bloomDownTex = 0, bloomUpFbo = 0, bloomUpTex = 0, bloomW = 0, bloomH = 0;
    private int bloomEighthFbo = 0, bloomEighthTex = 0, bloomEighthW = 0, bloomEighthH = 0;
    private int flashOutFbo = 0, flashOutTex = 0, flashOutW = 0, flashOutH = 0;

    // Per-frame scratch (zero allocation in steady state)
    private final float[] frame = new float[64];
    private final float[] prevFrame = new float[64];
    private final float[] style = new float[16];
    private final float[] prevStyle = new float[16];
    private final float[] matProj = new float[16];
    private final float[] matInvProj = new float[16];
    private final float[] matView = new float[16];
    private final float[] matInvView = new float[16];
    private final float[] vScreen = new float[4];
    private final float[] vCamera = new float[4];
    private final float[] vWorld = new float[4];
    private final float[] vSunDir = new float[4];
    private final float[] vSunScreen = new float[4];
    private final float[] vClip = new float[4];
    private final float[] vCtrl = new float[4];
    private final float[] vSplit = new float[4];
    private final float[] vTrans = new float[4];
    private final float[] vTransRim = new float[4];
    private final float[] vFx = new float[4];
    private final float[] vBloomParams = new float[4];
    private final Matrix4f tmpMat = new Matrix4f();
    private final Quaternionf tmpQuat = new Quaternionf();
    private final long startNs = System.nanoTime();

    private static float srgbToLinear(float c) {
        if (!(c > 0f)) return 0f;
        if (c >= 1f) return 1f;
        return c <= 0.04045f ? (c / 12.92f) : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
    }

    /** Converts the 14 sRGB palette color rows (0..13) to linear once per frame on the CPU. */
    private static void linearizePalette(float[] f) {
        for (int row = 0; row < 14; row++) {
            int i = row * 4;
            f[i] = srgbToLinear(f[i]);
            f[i + 1] = srgbToLinear(f[i + 1]);
            f[i + 2] = srgbToLinear(f[i + 2]);
        }
    }

    public BloodstreamPipeline(BloodState state) {
        this.state = state;
    }

    /** True when the pipeline must draw (anything other than exact vanilla passthrough). */
    public boolean needsRender() {
        if (broken) return false;
        if (state.vanillaPeek()) return false;
        int active = state.activePackIndex();
        boolean transitioning = state.transitionProgress() < 0.999f;
        boolean split = state.splitScreen();
        if (active == 0 && !transitioning && !split) return false;
        return true;
    }

    public int activeProfile() {
        return state.profile();
    }

    public boolean isBroken() {
        return broken;
    }

    /** Hides vanilla flat clouds while Bloodstream renders procedural clouds; restores immediately otherwise. */
    public void syncCloudStatus(Minecraft mc) {
        if (mc == null || mc.options == null) return;
        boolean wantOff = !broken && state != null && state.isInitialized()
                && !state.vanillaPeek()
                && state.activePackIndex() > 0
                && state.cloudStyle() > 0;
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

    /** Schedules a full GL resource drop; recreated lazily on the next rendered frame (R hotkey). */
    public void requestReload() {
        pendingReload = true;
    }

    // =========================================================================
    // Capture hooks
    // =========================================================================

    /** AFTER_ENTITIES: blit opaque color + depth of the main target into the opaque capture FBO. */
    public void captureOpaque(WorldRenderContext ctx) {
        try {
            if (!needsRender()) return;
            if (state.profile() < 2) { hasOpaque = false; return; } // pulse & flash: zero mid-frame blit
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;
            if (!ensureGl()) return;
            int[] dims = mainTargetDims(mc);
            int w = dims[0], h = dims[1];
            if (w <= 0 || h <= 0) return;
            int mainFbo = mainTargetFbo(mc);
            GlState s = GlState.save();
            try {
                if (!ensureCapture(true, w, h)) {
                    hasOpaque = false;
                    return;
                }
                if (!blitMain(mainFbo, opaqueFbo, w, h)) {
                    hasOpaque = false;
                    return;
                }
                hasOpaque = true;
            } finally {
                s.restore();
            }
        } catch (Throwable t) {
            logErrorOnce("captureOpaque", t);
        }
    }

    /** WorldRenderEvents.END: run the standalone post pipeline into the current main framebuffer. */
    public void renderPost(WorldRenderContext ctx) {
        try {
            Minecraft mc = Minecraft.getInstance();
            syncCloudStatus(mc);
            if (!needsRender()) return;
            ClientLevel level = mc.level;
            if (level == null) return;
            if (!ensureGl()) return;

            RenderTarget main = mc.getMainRenderTarget();
            if (main == null) return;
            int w = main.width, h = main.height;
            if (w <= 0 || h <= 0) return;
            int mainFbo = main.frameBufferId;
            int mainColorTex = main.getColorTextureId();
            int mainDepthTex = main.getDepthTextureId();
            if (mainColorTex <= 0 || mainDepthTex <= 0) return;

            // Fresh evaluated frame (cheap: ~1 us native / pure CPU fallback).
            long dayTime = level.getDayTime();
            float worldTime01 = (float) (Math.floorMod(dayTime, 24000L) / 24000.0);
            float rain = level.getRainLevel(1.0f);
            int dimId = dimensionId(level);
            state.updateFrame(worldTime01, rain, dimId);

            state.copyFrame(frame, style);
            linearizePalette(frame);
            if (state.transitionProgress() < 0.999f || state.splitScreen()) {
                state.copyPrevFrame(prevFrame, prevStyle);
                linearizePalette(prevFrame);
            }

            int profile = state.profile();
            boolean flash = profile <= 0;
            if (profile < 2) hasOpaque = false; // pulse & flash: zero mid-frame depth/color blit
            if (!flash && !ensureHdr(w, h)) return;

            fillFrameUniforms(ctx, mc, level, w, h, worldTime01, rain, dimId);

            // Fullscreen triangle only: depth/blend/cull/scissor/sRGB off.
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
            GL11.glColorMask(true, true, true, true);
            GL11.glDepthMask(false);
            GL30.glBindVertexArray(vao);

            try {
                if (flash) {
                    // ---- Profile 0: main color + depth -> flashOutFbo (RGBA8) -> same-format blit ----
                    if (!ensureFlashOut(w, h)) return;
                    bindPassTextures(mainColorTex, mainDepthTex,
                            hasOpaque ? opaqueColorTex : mainColorTex,
                            hasOpaque ? opaqueDepthTex : mainDepthTex,
                            blackTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, flashOutFbo);
                    GL11.glViewport(0, 0, w, h);
                    drawProgram(flashProg, null);
                    GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, flashOutFbo);
                    GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainFbo);
                    GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
                    GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
                } else {
                    // ---- Profiles 1..4: zero-copy composite -> 3 tiny R11F bloom passes -> final ----
                    int qw = Math.max(1, w / 4), qh = Math.max(1, h / 4);
                    int ew = Math.max(1, w / 8), eh = Math.max(1, h / 8);
                    if (!ensureBloom(qw, qh) || !ensureBloomEighth(ew, eh)) return;

                    // composite reads Minecraft's main color + main depth directly -> hdrFbo (RGBA16F)
                    bindPassTextures(mainColorTex, mainDepthTex,
                            hasOpaque ? opaqueColorTex : mainColorTex,
                            hasOpaque ? opaqueDepthTex : mainDepthTex,
                            blackTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrFbo);
                    GL11.glViewport(0, 0, w, h);
                    drawProgram(compositeProg, null);

                    float bloomThresh = Math.max(0f, frame[57]);
                    // hdr -> quarter (bright pass + Karis downsample)
                    bindPassTextures(hdrTex, 0, hdrTex, 0, blackTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomDownFbo);
                    GL11.glViewport(0, 0, qw, qh);
                    vBloomParams[0] = 1.0f / w;
                    vBloomParams[1] = 1.0f / h;
                    vBloomParams[2] = bloomThresh;
                    vBloomParams[3] = 1.0f;
                    drawProgram(bloomDownProg, vBloomParams);

                    // quarter -> eighth
                    bindPassTextures(bloomDownTex, 0, bloomDownTex, 0, blackTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomEighthFbo);
                    GL11.glViewport(0, 0, ew, eh);
                    vBloomParams[0] = 1.0f / qw;
                    vBloomParams[1] = 1.0f / qh;
                    vBloomParams[2] = bloomThresh;
                    vBloomParams[3] = 0.0f;
                    drawProgram(bloomDownProg, vBloomParams);

                    // eighth -> quarter bloom up (landing in bloomUpTex)
                    bindPassTextures(hdrTex, 0, hdrTex, 0, bloomEighthTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomUpFbo);
                    GL11.glViewport(0, 0, qw, qh);
                    vBloomParams[0] = 1.0f / ew;
                    vBloomParams[1] = 1.0f / eh;
                    vBloomParams[2] = 0.0f;
                    vBloomParams[3] = 0.0f;
                    drawProgram(bloomUpProg, vBloomParams);

                    // final reads hdrTex (unit 0, alpha = rawDepth) + bloomUpTex (unit 4) -> mainFbo.
                    // NEVER bind mainDepthTex or mainColorTex while mainFbo is bound (feedback loop);
                    // vanilla sides ride inside hdrTex as exact raw pixels from composite.fsh.
                    bindPassTextures(hdrTex, 0,
                            0,
                            0,
                            bloomUpTex);
                    GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
                    GL11.glViewport(0, 0, w, h);
                    drawProgram(finalProg, null);
                }
                GL30.glBindVertexArray(0);
            } finally {
                restoreMcState(main);
            }
        } catch (Throwable t) {
            logErrorOnce("renderPost", t);
        }
    }

    // =========================================================================
    // Uniform assembly
    // =========================================================================

    private void fillFrameUniforms(WorldRenderContext ctx, Minecraft mc, ClientLevel level,
                                   int w, int h, float worldTime01, float rain, int dimId) {
        BloodKnobs k = state.knobs();
        Camera cam = ctx.camera();
        Vec3 camPos = cam != null ? cam.getPosition() : Vec3.ZERO;
        float timeSec = (System.nanoTime() - startNs) / 1_000_000_000.0f;

        vScreen[0] = w;
        vScreen[1] = h;
        vScreen[2] = 1.0f / w;
        vScreen[3] = 1.0f / h;

        vCamera[0] = (float) camPos.x;
        vCamera[1] = (float) camPos.y;
        vCamera[2] = (float) camPos.z;
        vCamera[3] = timeSec;

        // Sun direction: noon (t=0.25) +Y, sunrise (t=0) +X, sunset (t=0.5) -X.
        float sunAngle = (worldTime01 - 0.25f) * (float) (Math.PI * 2.0);
        float sx = -(float) Math.sin(sunAngle);
        float sy = (float) Math.cos(sunAngle);
        float sz = 0.16f;
        float sl = (float) Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sl > 1e-5f) {
            sx /= sl;
            sy /= sl;
            sz /= sl;
        }

        MediaInfo media = mediaInfo(level, mc, rain);
        vWorld[0] = worldTime01;
        vWorld[1] = sunAngle;
        vWorld[2] = media.rain;
        vWorld[3] = dimId;

        boolean eyeWater = mc.player != null && mc.player.isUnderWater();
        vSunDir[0] = sx;
        vSunDir[1] = sy;
        vSunDir[2] = sz;
        vSunDir[3] = eyeWater ? 1.0f : 0.0f;

        // Projection + rotation-only view matrices.
        Matrix4f proj = null;
        try {
            proj = ctx.projectionMatrix();
        } catch (Throwable ignored) {
            proj = null;
        }
        if (proj == null) {
            float far = farPlane(mc);
            proj = new Matrix4f().setPerspective((float) Math.toRadians(70.0), (float) w / (float) h, 0.05f, far);
        }
        proj.get(matProj);
        tmpMat.set(proj).invert().get(matInvProj);

        Quaternionf q = new Quaternionf(cam != null ? cam.rotation() : new Quaternionf());
        new Matrix4f().rotation(q.conjugate(tmpQuat)).get(matView);
        new Matrix4f().rotation(q).get(matInvView);

        // Sun screen UV via rotation-only view then projection.
        float vx = matView[0] * sx + matView[4] * sy + matView[8] * sz;
        float vy = matView[1] * sx + matView[5] * sy + matView[9] * sz;
        float vz = matView[2] * sx + matView[6] * sy + matView[10] * sz;
        float px = vx * 100.0f, py = vy * 100.0f, pz = vz * 100.0f;
        float cx = matProj[0] * px + matProj[4] * py + matProj[8] * pz + matProj[12];
        float cy = matProj[1] * px + matProj[5] * py + matProj[9] * pz + matProj[13];
        float cw = matProj[3] * px + matProj[7] * py + matProj[11] * pz + matProj[15];
        float sunU = 0.5f, sunV = 0.5f, sunVis = 0.0f;
        if (cw > 1e-4f) {
            sunU = cx / cw * 0.5f + 0.5f;
            sunV = cy / cw * 0.5f + 0.5f;
            if (sunU >= 0f && sunU <= 1f && sunV >= 0f && sunV <= 1f && sy > -0.08f) sunVis = 1.0f;
        }
        vSunScreen[0] = sunU;
        vSunScreen[1] = sunV;
        vSunScreen[2] = sunVis;
        vSunScreen[3] = 0.05f;

        float near = 0.05f;
        float far = farPlane(mc);
        float nightVision = mc.player != null && mc.player.hasEffect(net.minecraft.world.effect.MobEffects.NIGHT_VISION) ? 1.0f : 0.0f;
        vClip[0] = near;
        vClip[1] = far;
        vClip[2] = media.thunder;
        vClip[3] = nightVision;

        int activeSlot = PackEntry.clampRank(state.activePackIndex());
        int prevSlot = state.splitScreen() ? PackEntry.clampRank(state.splitPackIndex()) : PackEntry.clampRank(state.prevPackIndex());
        int profile = state.profile();
        vCtrl[0] = activeSlot;
        vCtrl[1] = prevSlot;
        vCtrl[2] = profile;
        vCtrl[3] = PackEntry.SLOTS;

        float splitX = state.splitScreen() ? state.splitX() : -1.0f;
        vSplit[0] = splitX;
        vSplit[1] = PackEntry.clampRank(state.splitPackIndex());
        vSplit[2] = hasOpaque ? 1.0f : 0.0f;
        vSplit[3] = 0.0f;

        vTrans[0] = Math.max(0.0f, Math.min(1.0f, state.transitionProgress()));
        vTrans[1] = Math.max(0, Math.min(5, k.transitionMode));
        vTrans[2] = Math.max(8.0f, k.waveRadius);
        vTrans[3] = 0.045f;

        float[] rim = k.rimRgb();
        vTransRim[0] = rim[0];
        vTransRim[1] = rim[1];
        vTransRim[2] = rim[2];
        vTransRim[3] = Math.max(0f, k.rimGlow);

        vFx[0] = Math.max(0f, Math.min(1f, k.chromaticRipple));
        vFx[1] = k.celOverride > 0.0f ? Math.min(8f, k.celOverride) : -1.0f;
        vFx[2] = k.tiltOverride > 0.0f ? Math.min(1f, k.tiltOverride) : -1.0f;
        // tonemapOverride: 0 = Pack (sample 16^3 LUT in uGradeAtlas), 1..6 = analytic mode 0..5.
        vFx[3] = k.tonemapOverride <= 0 ? -1.0f : (float) k.tonemapModeOverride();
    }

    private static final class MediaInfo {
        float rain;
        float thunder;
    }

    private static MediaInfo mediaInfo(ClientLevel level, Minecraft mc, float rainIn) {
        MediaInfo m = new MediaInfo();
        float r = rainIn;
        float th = 0f;
        try {
            r = level.getRainLevel(1.0f);
            th = level.getThunderLevel(1.0f);
        } catch (Throwable ignored) {
            // keep values
        }
        if (!Float.isFinite(r)) r = 0f;
        if (!Float.isFinite(th)) th = 0f;
        m.rain = Math.max(0f, Math.min(1f, Math.max(r, rainIn)));
        m.thunder = Math.max(0f, Math.min(1f, th));
        return m;
    }

    private static int dimensionId(ClientLevel level) {
        try {
            if (level.dimension() == Level.NETHER) return -1;
            if (level.dimension() == Level.END) return 1;
        } catch (Throwable ignored) {
            // overworld
        }
        return 0;
    }

    private static float farPlane(Minecraft mc) {
        try {
            int rd = mc.options.getEffectiveRenderDistance();
            return Math.max(64f, rd * 16f * 4f);
        } catch (Throwable ignored) {
            return 512f;
        }
    }

    private static int[] mainTargetDims(Minecraft mc) {
        try {
            com.mojang.blaze3d.pipeline.RenderTarget rt = mc.getMainRenderTarget();
            if (rt != null && rt.width > 0 && rt.height > 0) return new int[]{rt.width, rt.height};
        } catch (Throwable ignored) {
            // fall through
        }
        return new int[]{mc.getWindow().getWidth(), mc.getWindow().getHeight()};
    }

    private static int mainTargetFbo(Minecraft mc) {
        try {
            com.mojang.blaze3d.pipeline.RenderTarget rt = mc.getMainRenderTarget();
            if (rt != null) return rt.frameBufferId;
        } catch (Throwable ignored) {
            // fall through
        }
        return 0;
    }

    // =========================================================================
    // Pass helpers
    // =========================================================================

    private void bindPassTextures(int color, int depth, int opaqueColor, int opaqueDepth, int bloom) {
        int[] tex = {color, depth, opaqueColor, opaqueDepth, bloom, noiseTex, gradeTex, todTex};
        for (int i = 0; i < TAU_UNITS; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex[i]);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    private void drawProgram(Program prog, float[] bloomParams) {
        if (prog == null || prog.id == 0) return;
        GL20.glUseProgram(prog.id);
        applyCommonUniforms(prog);
        if (bloomParams != null) GL20.glUniform4fv(prog.loc("uBloomParams"), bloomParams);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
    }

    private void applyCommonUniforms(Program p) {
        GL20.glUniformMatrix4fv(p.loc("uInvProj"), false, matInvProj);
        GL20.glUniformMatrix4fv(p.loc("uInvView"), false, matInvView);
        GL20.glUniformMatrix4fv(p.loc("uProj"), false, matProj);
        GL20.glUniformMatrix4fv(p.loc("uView"), false, matView);
        GL20.glUniform4fv(p.loc("uScreen"), vScreen);
        GL20.glUniform4fv(p.loc("uCamera"), vCamera);
        GL20.glUniform4fv(p.loc("uWorld"), vWorld);
        GL20.glUniform4fv(p.loc("uSunDir"), vSunDir);
        GL20.glUniform4fv(p.loc("uSunScreen"), vSunScreen);
        GL20.glUniform4fv(p.loc("uClip"), vClip);
        GL20.glUniform4fv(p.loc("uCtrl"), vCtrl);
        GL20.glUniform4fv(p.loc("uSplit"), vSplit);
        GL20.glUniform4fv(p.loc("uTrans"), vTrans);
        GL20.glUniform4fv(p.loc("uTransRim"), vTransRim);
        GL20.glUniform4fv(p.loc("uFx"), vFx);
        GL20.glUniform4fv(p.loc("uFrame"), frame);
        GL20.glUniform4fv(p.loc("uPrevFrame"), prevFrame);
        GL20.glUniform4fv(p.loc("uStyle"), style);
        GL20.glUniform4fv(p.loc("uPrevStyle"), prevStyle);
    }

    // =========================================================================
    // GL resource management
    // =========================================================================

    private boolean ensureGl() {
        if (pendingReload) {
            deleteAllGl();
            glReady = false;
            broken = false;
            loggedError = false;
            pendingReload = false;
        }
        if (glReady && !broken) return true;
        if (broken) return false;
        try {
            // Verify GL 4.1 capability (macOS Apple Silicon supports 4.1 Core).
            int major = GL11.glGetInteger(GL30.GL_MAJOR_VERSION);
            int minor = GL11.glGetInteger(GL30.GL_MINOR_VERSION);
            if (major < 4 || (major == 4 && minor < 1)) {
                fail("OpenGL 4.1 Core required, found " + major + "." + minor);
                return false;
            }
            vao = GL30.glGenVertexArrays();
            GL30.glBindVertexArray(vao);
            GL30.glBindVertexArray(0);

            compositeProg = buildProgram("composite.fsh", FALLBACK_COMPOSITE_FRAG);
            bloomDownProg = buildProgram("bloom_down.fsh", FALLBACK_BLOOM_DOWN_FRAG);
            bloomUpProg = buildProgram("bloom_up.fsh", FALLBACK_BLOOM_UP_FRAG);
            finalProg = buildProgram("final.fsh", FALLBACK_FINAL_FRAG);
            flashProg = buildProgram("flash_final.fsh", FALLBACK_FLASH_FRAG);
            if (compositeProg == null || bloomDownProg == null || bloomUpProg == null
                    || finalProg == null || flashProg == null) {
                fail("Shader program compilation failed (see log above)");
                return false;
            }
            String vs = loadShaderSource("fullscreen.vsh", FALLBACK_VERT);
            // Programs were built with the vertex source already; reload is not needed.

            noiseTex = loadOrSynthTexture("blood_noise.png", true, true, synthNoise());
            gradeTex = loadOrSynthTexture("blood_grade_atlas.png", false, true, synthGrade());
            todTex = loadOrSynthTexture("blood_tod_atlas.png", false, true, synthTod());
            blackTex = makeSolidTexture(0, 0, 0, 255);

            glReady = true;
            LOG.log(System.Logger.Level.INFO, "Bloodstream GL pipeline initialized (GL " + major + "." + minor + ", VAO=" + vao + ")");
            return true;
        } catch (Throwable t) {
            fail("ensureGl failed: " + t);
            return false;
        }
    }

    private void fail(String msg) {
        if (!loggedError) {
            loggedError = true;
            LOG.log(System.Logger.Level.ERROR, "Bloodstream pipeline disabled: " + msg);
        }
        broken = true;
    }

    private void logErrorOnce(String where, Throwable t) {
        if (!loggedError) {
            loggedError = true;
            LOG.log(System.Logger.Level.ERROR, "Bloodstream pipeline error in " + where + ": " + t);
        }
    }

    private Program buildProgram(String fragFile, String fallbackFrag) {
        String vsSrc = loadShaderSource("fullscreen.vsh", FALLBACK_VERT);
        String fsSrc = loadShaderSource(fragFile, fallbackFrag);
        int vs = compileShader(GL20.GL_VERTEX_SHADER, vsSrc, "fullscreen.vsh");
        int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fsSrc, fragFile);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GL20.glDeleteShader(vs);
            if (fs != 0) GL20.glDeleteShader(fs);
            return null;
        }
        int pid = GL20.glCreateProgram();
        GL20.glAttachShader(pid, vs);
        GL20.glAttachShader(pid, fs);
        GL20.glLinkProgram(pid);
        GL20.glDeleteShader(vs);
        GL20.glDeleteShader(fs);
        if (GL20.glGetProgrami(pid, GL20.GL_LINK_STATUS) == 0) {
            String log = GL20.glGetProgramInfoLog(pid);
            LOG.log(System.Logger.Level.ERROR, "Bloodstream link failed for " + fragFile + ": " + log);
            GL20.glDeleteProgram(pid);
            return null;
        }
        Program p = new Program(pid);
        p.uniforms.put("uColor", GL20.glGetUniformLocation(pid, "uColor"));
        p.uniforms.put("uDepth", GL20.glGetUniformLocation(pid, "uDepth"));
        p.uniforms.put("uOpaqueColor", GL20.glGetUniformLocation(pid, "uOpaqueColor"));
        p.uniforms.put("uOpaqueDepth", GL20.glGetUniformLocation(pid, "uOpaqueDepth"));
        p.uniforms.put("uBloom", GL20.glGetUniformLocation(pid, "uBloom"));
        p.uniforms.put("uNoise", GL20.glGetUniformLocation(pid, "uNoise"));
        p.uniforms.put("uGradeAtlas", GL20.glGetUniformLocation(pid, "uGradeAtlas"));
        p.uniforms.put("uTodAtlas", GL20.glGetUniformLocation(pid, "uTodAtlas"));
        GL20.glUseProgram(pid);
        GL20.glUniform1i(p.uniforms.get("uColor"), 0);
        GL20.glUniform1i(p.uniforms.get("uDepth"), 1);
        GL20.glUniform1i(p.uniforms.get("uOpaqueColor"), 2);
        GL20.glUniform1i(p.uniforms.get("uOpaqueDepth"), 3);
        GL20.glUniform1i(p.uniforms.get("uBloom"), 4);
        GL20.glUniform1i(p.uniforms.get("uNoise"), 5);
        GL20.glUniform1i(p.uniforms.get("uGradeAtlas"), 6);
        GL20.glUniform1i(p.uniforms.get("uTodAtlas"), 7);
        GL20.glUseProgram(0);
        return p;
    }

    private static int compileShader(int type, String src, String label) {
        int id = GL20.glCreateShader(type);
        GL20.glShaderSource(id, src);
        GL20.glCompileShader(id);
        if (GL20.glGetShaderi(id, GL20.GL_COMPILE_STATUS) == 0) {
            String log = GL20.glGetShaderInfoLog(id);
            LOG.log(System.Logger.Level.ERROR, "Bloodstream shader compile failed (" + label + "): " + log);
            GL20.glDeleteShader(id);
            return 0;
        }
        return id;
    }

    private static String loadShaderSource(String file, String fallback) {
        try (InputStream in = BloodstreamPipeline.class.getResourceAsStream(SHADER_ROOT + file)) {
            if (in != null) {
                return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // use fallback
        }
        return fallback;
    }

    private boolean ensureCapture(boolean opaque, int w, int h) {
        if (opaque) {
            if (opaqueFbo != 0 && opaqueW == w && opaqueH == h) return true;
            deleteFboWithTextures(true);
            int[] ids = createColorDepthFbo(w, h);
            if (ids == null) return false;
            opaqueFbo = ids[0];
            opaqueColorTex = ids[1];
            opaqueDepthTex = ids[2];
            opaqueW = w;
            opaqueH = h;
            return true;
        } else {
            if (sceneFbo != 0 && sceneW == w && sceneH == h) return true;
            deleteFboWithTextures(false);
            int[] ids = createColorDepthFbo(w, h);
            if (ids == null) return false;
            sceneFbo = ids[0];
            sceneColorTex = ids[1];
            sceneDepthTex = ids[2];
            sceneW = w;
            sceneH = h;
            return true;
        }
    }

    private int[] createColorDepthFbo(int w, int h) {
        int fbo = GL30.glGenFramebuffers();
        int colorTex = GL11.glGenTextures();
        int depthTex = GL11.glGenTextures();
        setupTexParams(colorTex, false, true);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colorTex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        setupTexParams(depthTex, false, false);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex);
        // Unsized GL_DEPTH_COMPONENT + GL_FLOAT matches Minecraft's own RenderTarget depth texture
        // so glBlitFramebuffer depth copies succeed with identical internal formats.
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_DEPTH_COMPONENT, w, h, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);

        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        while (GL11.glGetError() != GL11.GL_NO_ERROR) { /* drain */ }
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(colorTex);
            GL11.glDeleteTextures(depthTex);
            LOG.log(System.Logger.Level.ERROR, "Bloodstream capture FBO incomplete: 0x" + Integer.toHexString(status));
            return null;
        }
        return new int[]{fbo, colorTex, depthTex};
    }

    private boolean ensureHdr(int w, int h) {
        if (hdrFbo != 0 && hdrW == w && hdrH == h) return true;
        deleteHdr();
        int fbo = GL30.glGenFramebuffers();
        int tex = GL11.glGenTextures();
        setupTexParams(tex, false, true);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        // RGBA16F: .a carries rawDepth for final-pass transitions (zero feedback loop).
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA16F, w, h, 0, GL11.GL_RGBA, GL30.GL_HALF_FLOAT, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(tex);
            LOG.log(System.Logger.Level.ERROR, "Bloodstream HDR FBO incomplete: 0x" + Integer.toHexString(status));
            return false;
        }
        hdrFbo = fbo;
        hdrTex = tex;
        hdrW = w;
        hdrH = h;
        hdrFloat16 = true;
        return true;
    }

    private boolean ensureBloom(int w, int h) {
        if (bloomDownFbo != 0 && bloomUpFbo != 0 && bloomW == w && bloomH == h) return true;
        deleteBloom();
        int[] down = createHdrColorFbo(w, h);
        int[] up = createHdrColorFbo(w, h);
        if (down == null || up == null) {
            if (down != null) {
                GL30.glDeleteFramebuffers(down[0]);
                GL11.glDeleteTextures(down[1]);
            }
            if (up != null) {
                GL30.glDeleteFramebuffers(up[0]);
                GL11.glDeleteTextures(up[1]);
            }
            return false;
        }
        bloomDownFbo = down[0];
        bloomDownTex = down[1];
        bloomUpFbo = up[0];
        bloomUpTex = up[1];
        bloomW = w;
        bloomH = h;
        return true;
    }

    private boolean ensureBloomEighth(int w, int h) {
        if (bloomEighthFbo != 0 && bloomEighthW == w && bloomEighthH == h) return true;
        deleteBloomEighth();
        int[] t = createHdrColorFbo(w, h);
        if (t == null) return false;
        bloomEighthFbo = t[0];
        bloomEighthTex = t[1];
        bloomEighthW = w;
        bloomEighthH = h;
        return true;
    }

    private boolean ensureFlashOut(int w, int h) {
        if (flashOutFbo != 0 && flashOutW == w && flashOutH == h) return true;
        deleteFlashOut();
        int fbo = GL30.glGenFramebuffers();
        int tex = GL11.glGenTextures();
        setupTexParams(tex, false, true);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(tex);
            return false;
        }
        flashOutFbo = fbo;
        flashOutTex = tex;
        flashOutW = w;
        flashOutH = h;
        return true;
    }

    private void deleteBloomEighth() {
        if (bloomEighthFbo != 0) GL30.glDeleteFramebuffers(bloomEighthFbo);
        if (bloomEighthTex != 0) GL11.glDeleteTextures(bloomEighthTex);
        bloomEighthFbo = bloomEighthTex = 0;
        bloomEighthW = bloomEighthH = 0;
    }

    private void deleteFlashOut() {
        if (flashOutFbo != 0) GL30.glDeleteFramebuffers(flashOutFbo);
        if (flashOutTex != 0) GL11.glDeleteTextures(flashOutTex);
        flashOutFbo = flashOutTex = 0;
        flashOutW = flashOutH = 0;
    }

    /** Restores known-good GL state and syncs GlStateManager/RenderSystem caches with zero queries. */
    private static void restoreMcState(RenderTarget main) {
        main.bindWrite(true);
        GL20.glUseProgram(0);
        GL30.glBindVertexArray(0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
        for (int i = 0; i < 8; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GlStateManager._activeTexture(GL13.GL_TEXTURE0 + i);
            GlStateManager._bindTexture(0);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.disableScissor();
        RenderSystem.colorMask(true, true, true, true);
    }

    private int[] createHdrColorFbo(int w, int h) {
        int fbo = GL30.glGenFramebuffers();
        int tex = GL11.glGenTextures();
        setupTexParams(tex, false, true);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_R11F_G11F_B10F, w, h, 0, GL11.GL_RGB, GL11.GL_FLOAT, (ByteBuffer) null);
        int err = GL11.glGetError();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        if (err != GL11.GL_NO_ERROR) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(tex);
            return null;
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, tex, 0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        drainErrors();
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            GL30.glDeleteFramebuffers(fbo);
            GL11.glDeleteTextures(tex);
            return null;
        }
        return new int[]{fbo, tex};
    }

    private static void setupTexParams(int tex, boolean repeat, boolean linear) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        int filter = linear ? GL11.GL_LINEAR : GL11.GL_NEAREST;
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        int wrap = repeat ? GL11.GL_REPEAT : GL12.GL_CLAMP_TO_EDGE;
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrap);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrap);
    }

    private static int drainErrors() {
        int e = GL11.GL_NO_ERROR;
        for (int i = 0; i < 16; i++) {
            int x = GL11.glGetError();
            if (x == GL11.GL_NO_ERROR) break;
            if (e == GL11.GL_NO_ERROR) e = x;
        }
        return e;
    }

    /** Blit color + depth from {@code srcFbo} to {@code dstFbo} (both w x h). Returns false on GL error. */
    private static boolean blitMain(int srcFbo, int dstFbo, int w, int h) {
        drainErrors();
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, srcFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, dstFbo);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h,
                GL30.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
        int err = GL11.glGetError();
        return err == GL11.GL_NO_ERROR;
    }

    private void deleteFboWithTextures(boolean opaque) {
        if (opaque) {
            if (opaqueFbo != 0) GL30.glDeleteFramebuffers(opaqueFbo);
            if (opaqueColorTex != 0) GL11.glDeleteTextures(opaqueColorTex);
            if (opaqueDepthTex != 0) GL11.glDeleteTextures(opaqueDepthTex);
            opaqueFbo = opaqueColorTex = opaqueDepthTex = 0;
            opaqueW = opaqueH = 0;
        } else {
            if (sceneFbo != 0) GL30.glDeleteFramebuffers(sceneFbo);
            if (sceneColorTex != 0) GL11.glDeleteTextures(sceneColorTex);
            if (sceneDepthTex != 0) GL11.glDeleteTextures(sceneDepthTex);
            sceneFbo = sceneColorTex = sceneDepthTex = 0;
            sceneW = sceneH = 0;
        }
    }

    private void deleteHdr() {
        if (hdrFbo != 0) GL30.glDeleteFramebuffers(hdrFbo);
        if (hdrTex != 0) GL11.glDeleteTextures(hdrTex);
        hdrFbo = hdrTex = 0;
        hdrW = hdrH = 0;
    }

    private void deleteBloom() {
        if (bloomDownFbo != 0) GL30.glDeleteFramebuffers(bloomDownFbo);
        if (bloomDownTex != 0) GL11.glDeleteTextures(bloomDownTex);
        if (bloomUpFbo != 0) GL30.glDeleteFramebuffers(bloomUpFbo);
        if (bloomUpTex != 0) GL11.glDeleteTextures(bloomUpTex);
        bloomDownFbo = bloomDownTex = bloomUpFbo = bloomUpTex = 0;
        bloomW = bloomH = 0;
    }

    private void deleteAllGl() {
        deleteFboWithTextures(true);
        deleteFboWithTextures(false);
        deleteHdr();
        deleteBloom();
        deleteBloomEighth();
        deleteFlashOut();
        hasOpaque = false;
        if (compositeProg != null) compositeProg.delete();
        if (bloomDownProg != null) bloomDownProg.delete();
        if (bloomUpProg != null) bloomUpProg.delete();
        if (finalProg != null) finalProg.delete();
        if (flashProg != null) flashProg.delete();
        compositeProg = bloomDownProg = bloomUpProg = finalProg = flashProg = null;
        if (noiseTex != 0) GL11.glDeleteTextures(noiseTex);
        if (gradeTex != 0) GL11.glDeleteTextures(gradeTex);
        if (todTex != 0) GL11.glDeleteTextures(todTex);
        if (blackTex != 0) GL11.glDeleteTextures(blackTex);
        noiseTex = gradeTex = todTex = blackTex = 0;
        if (vao != 0) GL30.glDeleteVertexArrays(vao);
        vao = 0;
        drainErrors();
    }

    // =========================================================================
    // PNG texture loading (STBImage) with deterministic procedural fallbacks
    // =========================================================================

    private int loadOrSynthTexture(String name, boolean repeat, boolean linear, ByteBuffer fallbackRgba) {
        int w = 256, h = 256;
        if (name.contains("atlas")) h = 512;
        int tex = 0;
        try {
            // 1) Disk locations (hot-compiled atlas output first).
            Path found = findTextureOnDisk(name);
            if (found != null) {
                tex = loadPngTexture(Files.readAllBytes(found), repeat, linear, name);
            }
            // 2) Classpath resources (optional bundled atlas).
            if (tex == 0) {
                byte[] res = readResourceBytes("/assets/bloodstream/atlas/textures/" + name);
                if (res == null) res = readResourceBytes("/assets/bloodstream/textures/" + name);
                if (res != null) tex = loadPngTexture(res, repeat, linear, name);
            }
            // 3) Procedural fallback so shaders never sample an unbound/black LUT.
            if (tex == 0) {
                tex = GL11.glGenTextures();
                setupTexParams(tex, repeat, linear);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, fallbackRgba);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            }
            return tex;
        } catch (Throwable t) {
            LOG.log(System.Logger.Level.WARNING, "Bloodstream texture load failed for " + name + ": " + t + " (using fallback)");
            int fb = GL11.glGenTextures();
            setupTexParams(fb, repeat, linear);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, fb);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, fallbackRgba);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            if (tex != 0) GL11.glDeleteTextures(tex);
            return fb;
        }
    }

    private static Path findTextureOnDisk(String name) {
        try {
            Path gameDir = Minecraft.getInstance().gameDirectory.toPath();
            Path[] candidates = {
                    gameDir.resolve("bloodshaders/out/textures").resolve(name),
                    gameDir.resolve("bloodshaders/textures").resolve(name),
                    gameDir.resolve("config/bloodstream/textures").resolve(name)
            };
            for (Path p : candidates) {
                if (p != null && Files.isRegularFile(p)) return p;
            }
        } catch (Throwable ignored) {
            // not available
        }
        return null;
    }

    private static byte[] readResourceBytes(String path) {
        try (InputStream in = BloodstreamPipeline.class.getResourceAsStream(path)) {
            if (in == null) return null;
            return in.readAllBytes();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int loadPngTexture(byte[] png, boolean repeat, boolean linear, String name) {
        if (png == null || png.length == 0) return 0;
        ByteBuffer raw = BufferUtils.createByteBuffer(png.length);
        raw.put(png).flip();
        ByteBuffer img = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer w = stack.mallocInt(1);
            IntBuffer h = stack.mallocInt(1);
            IntBuffer comp = stack.mallocInt(1);
            STBImage.stbi_set_flip_vertically_on_load(false);
            STBImage.stbi_set_flip_vertically_on_load_thread(0);
            img = STBImage.stbi_load_from_memory(raw, w, h, comp, 4);
            if (img == null) return 0;
            int tw = w.get(0), th = h.get(0);
            if (tw <= 0 || th <= 0) return 0;
            int tex = GL11.glGenTextures();
            setupTexParams(tex, repeat, linear);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            int prevAlign = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            boolean flipRows = name != null && name.contains("grade") && (img.get(1) & 0xFF) > 128;
            if (!flipRows) {
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, tw, th, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, img);
            } else {
                byte[] in = new byte[tw * th * 4];
                img.get(0, in);
                int rowBytes = tw * 4;
                byte[] out = new byte[in.length];
                for (int y = 0; y < th; y++) {
                    System.arraycopy(in, (th - 1 - y) * rowBytes, out, y * rowBytes, rowBytes);
                }
                ByteBuffer ub = BufferUtils.createByteBuffer(out.length);
                ub.put(out).flip();
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, tw, th, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, ub);
            }
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlign);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            return tex;
        } finally {
            if (img != null) STBImage.stbi_image_free(img);
        }
    }

    private static int makeSolidTexture(int r, int g, int b, int a) {
        int tex = GL11.glGenTextures();
        setupTexParams(tex, false, false);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        ByteBuffer px = BufferUtils.createByteBuffer(4);
        px.put((byte) r).put((byte) g).put((byte) b).put((byte) a).flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return tex;
    }

    /** Tileable 4-channel procedural noise fallback (R value, G fBM-like, B cell, A dither). */
    private static ByteBuffer synthNoise() {
        int n = 256;
        ByteBuffer buf = BufferUtils.createByteBuffer(n * n * 4);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int r = hash2(x, y, 17);
                int g = (hash2(x >> 1, y >> 1, 31) + hash2(x >> 2, y >> 2, 47) + hash2(x >> 3, y >> 3, 59)) / 3;
                int b = hash2((x >> 2) * 7, (y >> 2) * 13, 73);
                int a = hash2(x, y, 97);
                buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
            }
        }
        buf.flip();
        return buf;
    }

    private static int hash2(int x, int y, int seed) {
        int h = x * 374761393 + y * 668265263 + seed * 1274126177;
        h = (h ^ (h >>> 13)) * 1274126177;
        h = h ^ (h >>> 16);
        return h & 0xff;
    }

    /** 16x16x16 identity grade LUT stacked 32 packs x 16 rows (256 x 512 RGBA8). */
    private static ByteBuffer synthGrade() {
        int w = 256, h = 512;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int y = 0; y < h; y++) {
            int g = y & 15;
            for (int x = 0; x < w; x++) {
                int r = x & 15;
                int b = (x >> 4) & 15;
                buf.put((byte) (r * 17)).put((byte) (g * 17)).put((byte) (b * 17)).put((byte) 255);
            }
        }
        buf.flip();
        return buf;
    }

    /** Time-of-day LUT atlas fallback: 32 packs x 16 rows x 256 columns (256 x 512 RGBA8). */
    private static ByteBuffer synthTod() {
        int w = 256, h = 512;
        ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
        for (int y = 0; y < h; y++) {
            int row = y & 15;
            for (int x = 0; x < w; x++) {
                float t = x / 255.0f;
                float day = 0.5f + 0.5f * (float) Math.cos((t - 0.25) * Math.PI * 2.0);
                int r, g, b;
                switch (row) {
                    case 0 -> { r = 255; g = 200 + (int) (45 * day); b = 150 + (int) (80 * day); } // sun
                    case 1 -> { r = 110; g = 140; b = 210; } // moon
                    case 2 -> { r = 90 + (int) (80 * day); g = 110 + (int) (80 * day); b = 150 + (int) (70 * day); } // ambient sky
                    case 3 -> { r = 80; g = 76; b = 70; } // ambient ground
                    case 4 -> { r = 20 + (int) (60 * day); g = 35 + (int) (75 * day); b = 70 + (int) (100 * day); } // zenith
                    case 5 -> { r = 40 + (int) (150 * day); g = 60 + (int) (135 * day); b = 95 + (int) (110 * day); } // horizon
                    case 6 -> { r = 35 + (int) (170 * day); g = 50 + (int) (150 * day); b = 80 + (int) (120 * day); } // fog
                    case 7 -> { r = 200 + (int) (50 * day); g = 200 + (int) (45 * day); b = 205 + (int) (40 * day); } // cloud lit
                    case 8 -> { r = 50 + (int) (90 * day); g = 60 + (int) (100 * day); b = 85 + (int) (110 * day); } // cloud shadow
                    case 9 -> { r = 45; g = 150; b = 155; } // water shallow
                    case 10 -> { r = 18; g = 70; b = 100; } // water deep
                    case 11 -> { r = 235; g = 180; b = 120; } // torch
                    case 12 -> { r = 80; g = 100; b = 135; } // shadow tint
                    case 13 -> { r = 85; g = 35; b = 28; } // nether fog
                    case 14 -> { r = 25; g = 20; b = 40; } // end sky
                    default -> { r = 60; g = 90; b = 140; } // params
                }
                buf.put((byte) clampByte(r)).put((byte) clampByte(g)).put((byte) clampByte(b)).put((byte) 255);
            }
        }
        buf.flip();
        return buf;
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }

    // =========================================================================
    // Program + GL state helpers
    // =========================================================================

    private static final class Program {
        final int id;
        final Map<String, Integer> uniforms = new HashMap<>();

        Program(int id) {
            this.id = id;
        }

        int loc(String name) {
            Integer v = uniforms.get(name);
            if (v == null) {
                v = GL20.glGetUniformLocation(id, name);
                uniforms.put(name, v);
            }
            return v;
        }

        void delete() {
            if (id != 0) GL20.glDeleteProgram(id);
        }
    }

    /** Full save/restore of every piece of GL state touched by the pipeline. */
    private static final class GlState {
        int drawFbo;
        int readFbo;
        int viewportX, viewportY, viewportW, viewportH;
        int program;
        int vao;
        int activeTexture;
        int unpackAlign;
        final int[] tex = new int[TAU_UNITS];
        boolean depthTest, blend, cullFace, scissorTest, srgb;

        static GlState save() {
            GlState s = new GlState();
            s.drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            s.readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer vp = stack.mallocInt(4);
                GL11.glGetIntegerv(GL11.GL_VIEWPORT, vp);
                s.viewportX = vp.get(0);
                s.viewportY = vp.get(1);
                s.viewportW = vp.get(2);
                s.viewportH = vp.get(3);
            }
            s.program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            s.vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
            s.activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            s.unpackAlign = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT);
            for (int i = 0; i < TAU_UNITS; i++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                s.tex[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            }
            GL13.glActiveTexture(s.activeTexture);
            s.depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            s.blend = GL11.glIsEnabled(GL11.GL_BLEND);
            s.cullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
            s.scissorTest = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
            s.srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
            return s;
        }

        void restore() {
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL11.glViewport(viewportX, viewportY, viewportW, viewportH);
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            for (int i = 0; i < TAU_UNITS; i++) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex[i]);
            }
            GL13.glActiveTexture(activeTexture);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, unpackAlign);
            enable(GL11.GL_DEPTH_TEST, depthTest);
            enable(GL11.GL_BLEND, blend);
            enable(GL11.GL_CULL_FACE, cullFace);
            enable(GL11.GL_SCISSOR_TEST, scissorTest);
            enable(GL30.GL_FRAMEBUFFER_SRGB, srgb);
        }

        private static void enable(int cap, boolean on) {
            if (on) GL11.glEnable(cap);
            else GL11.glDisable(cap);
        }
    }

    // =========================================================================
    // Fallback GLSL 410 core shaders (used only if assets are missing)
    // =========================================================================

    private static final String FALLBACK_VERT = """
            #version 410 core
            out vec2 vUv;
            void main() {
                vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                vUv = p;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    private static final String FALLBACK_COMPOSITE_FRAG = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uColor;
            uniform vec4 uCtrl;
            uniform vec4 uSplit;
            uniform vec4 uTrans;
            void main() {
                vec4 c = textureLod(uColor, vUv, 0.0);
                if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) { fragColor = c; return; }
                fragColor = vec4(c.rgb * 1.06, 1.0);
            }
            """;

    private static final String FALLBACK_BLOOM_DOWN_FRAG = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uColor;
            uniform vec4 uBloomParams;
            void main() {
                vec3 c = textureLod(uColor, vUv, 0.0).rgb;
                float br = max(c.r, max(c.g, c.b));
                float k = max(br - uBloomParams.z, 0.0) / max(br, 1e-4);
                fragColor = vec4(c * k, 1.0);
            }
            """;

    private static final String FALLBACK_BLOOM_UP_FRAG = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uBloom;
            uniform vec4 uBloomParams;
            void main() {
                vec2 tx = max(uBloomParams.xy, vec2(0.0));
                vec3 c = textureLod(uBloom, vUv, 0.0).rgb;
                if (tx.x > 0.0 && tx.y > 0.0) {
                    c = 0.25 * (textureLod(uBloom, vUv + vec2( 1.0,  0.5) * tx, 0.0).rgb
                              + textureLod(uBloom, vUv + vec2(-1.0,  0.5) * tx, 0.0).rgb
                              + textureLod(uBloom, vUv + vec2( 1.0, -0.5) * tx, 0.0).rgb
                              + textureLod(uBloom, vUv + vec2(-1.0, -0.5) * tx, 0.0).rgb);
                }
                fragColor = vec4(c, 1.0);
            }
            """;

    private static final String FALLBACK_FINAL_FRAG = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uColor;
            uniform sampler2D uBloom;
            uniform vec4 uCtrl;
            uniform vec4 uSplit;
            uniform vec4 uTrans;
            uniform vec4 uFx;
            uniform vec4 uFrame[16];
            void main() {
                vec3 c = textureLod(uColor, clamp(vUv, vec2(0.0), vec2(1.0)), 0.0).rgb;
                if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) { fragColor = vec4(c, 1.0); return; }
                c += textureLod(uBloom, clamp(vUv, vec2(0.0), vec2(1.0)), 0.0).rgb * uFrame[14].z;
                c *= max(uFrame[14].x, 0.0);
                c = c / (c + vec3(1.0));
                fragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
            """;

    private static final String FALLBACK_FLASH_FRAG = """
            #version 410 core
            in vec2 vUv;
            layout(location = 0) out vec4 fragColor;
            uniform sampler2D uColor;
            uniform vec4 uCtrl;
            uniform vec4 uSplit;
            uniform vec4 uTrans;
            uniform vec4 uFrame[16];
            void main() {
                vec3 c = textureLod(uColor, clamp(vUv, vec2(0.0), vec2(1.0)), 0.0).rgb;
                if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) { fragColor = vec4(c, 1.0); return; }
                c *= max(uFrame[14].x, 0.0);
                c = c / (c + vec3(1.0));
                fragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
            }
            """;
}
