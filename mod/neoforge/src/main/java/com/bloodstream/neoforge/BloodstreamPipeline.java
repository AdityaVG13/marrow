package com.bloodstream.neoforge;

import com.bloodstream.core.BloodKnobs;
import com.bloodstream.core.BloodState;
import com.bloodstream.v2.BloodstreamV2State;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.Level;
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
import org.lwjgl.stb.STBImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 100% standalone OpenGL 4.1 Core post-processing renderer for Bloodstream.
 * Zero Iris dependency. Zero AWT dependency (STBImage for PNG LUT decoding).
 *
 * Fast-bypass path returns with ZERO GL calls when the active slot is vanilla idle,
 * when the user toggles OFF, when vanilla-peek is on, or when the driver marks us bypassed.
 *
 * Zero-copy architecture (Apple GL 4.1 / Metal friendly):
 *   composite : mainColor (sRGB RGBA8) + mainDepth -> hdrFbo (RGBA16F, .a = rawDepth)
 *   bloom     : tiny R11F_G11F_B10F chain (pulse: quarter -> eighth -> quarter)
 *   final     : hdrTex (unit 0) + bloom (unit 4) -> mainFbo (never samples mainDepth)
 *   flash     : mainColor + mainDepth -> flashOutFbo (RGBA8) -> same-format blit -> mainFbo
 *   opaque (>= artery only): RGBA8 color + matched depth via glBlitFramebuffer
 */
public final class BloodstreamPipeline {
    private static final Logger LOG = LogUtils.getLogger();

    public static final int PROGRAM_COUNT = 5;
    public static final int PROG_COMPOSITE = 0;
    public static final int PROG_BLOOM_DOWN = 1;
    public static final int PROG_BLOOM_UP = 2;
    public static final int PROG_FINAL = 3;
    public static final int PROG_FLASH = 4;
    private static final String[] PROG_NAMES = {"composite", "bloom_down", "bloom_up", "final", "flash_final"};
    private static final String VERTEX_SHADER = "fullscreen.vsh";

    private static final String[] TEXTURE_NAMES = {"blood_tod_atlas.png", "blood_grade_atlas.png", "blood_noise.png"};
    private static final int TEX_TOD = 0, TEX_GRADE = 1, TEX_NOISE = 2;

    private static final int GL_HALF_FLOAT = 0x140B;
    private static final int GL14_GL_TEXTURE_COMPARE_MODE = 0x884C;
    private static final int GL14_GL_DEPTH_COMPONENT24 = 0x81A6;

    private static final String[] ALL_UNIFORMS = {
            "uColor", "uDepth", "uOpaqueColor", "uOpaqueDepth", "uBloom", "uNoise", "uGradeAtlas", "uTodAtlas",
            "uBloomParams",
            "uInvProj", "uInvView", "uProj", "uView",
            "uScreen", "uCamera", "uWorld", "uSunDir", "uSunScreen", "uClip",
            "uCtrl", "uSplit", "uTrans", "uTransRim", "uFx",
            "uFrame[0]", "uPrevFrame[0]", "uStyle[0]", "uPrevStyle[0]"
    };

    private final Minecraft mc;
    private final Path gameDir;
    private final Path atlasDir;
    private final Path shadersDir;
    private final Path texturesDir;

    private final int[] programs = {-1, -1, -1, -1, -1};
    @SuppressWarnings("unchecked")
    private final Map<String, Integer>[] uniformLocs = new Map[PROGRAM_COUNT];

    private int vao = 0;
    private boolean compiled = false;
    private boolean disposed = false;
    private volatile boolean bypassed = false;
    private float lastCompileMs = 0f;
    private boolean glErrorChecked = false;
    private boolean opaqueErrorChecked = false;
    private CloudStatus savedCloudStatus = null;
    private boolean cloudHidden = false;
    private boolean opaqueBroken = false;
    private boolean loggedTextures = false;

    // LUT / noise textures
    private final int[] lutTex = {0, 0, 0};

    // Render targets
    private int width = 0, height = 0;
    private int hdrWidth = 0, hdrHeight = 0;
    private boolean targetsReady = false;
    private int hdrTex = 0, hdrFbo = 0;                                                       // RGBA16F (.a = rawDepth)
    private int bloomHalfTex = 0, bloomHalfFbo = 0, bloomHalfW = 1, bloomHalfH = 1;           // R11F_G11F_B10F
    private int bloomQuarterTex = 0, bloomQuarterFbo = 0, bloomQuarterW = 1, bloomQuarterH = 1;
    private int bloomEighthTex = 0, bloomEighthFbo = 0, bloomEighthW = 1, bloomEighthH = 1;
    private int flashOutTex = 0, flashOutFbo = 0, flashOutW = 0, flashOutH = 0;               // RGBA8
    private int opaqueColorTex = 0, opaqueDepthTex = 0, opaqueFbo = 0;                        // RGBA8 + matched depth
    private int opaqueW = 0, opaqueH = 0;
    private boolean opaqueTargetsReady = false;
    private boolean hasOpaque = false;

    // Reusable per-frame scratch (no per-frame allocation)
    private final float[] matProj = new float[16];
    private final float[] matProjInv = new float[16];
    private final float[] matView = new float[16];
    private final float[] matViewInv = new float[16];
    private final float[] frameNow = new float[64];
    private final float[] framePrev = new float[64];
    private final float[] styleNow = new float[16];
    private final float[] stylePrev = new float[16];
    private final long startNs = System.nanoTime();

    private static float srgbToLinear(float c) {
        if (!(c > 0f)) return 0f;
        if (c >= 1f) return 1f;
        return c <= 0.04045f ? (c / 12.92f) : (float) Math.pow((c + 0.055f) / 1.055f, 2.4f);
    }

    /** Converts the 14 sRGB palette color rows (0..13) to linear once per frame on the CPU. */
    private static void linearizePalette(float[] frame) {
        for (int row = 0; row < 14; row++) {
            int i = row * 4;
            frame[i] = srgbToLinear(frame[i]);
            frame[i + 1] = srgbToLinear(frame[i + 1]);
            frame[i + 2] = srgbToLinear(frame[i + 2]);
        }
    }

    public BloodstreamPipeline(Minecraft mc, Path gameDir) {
        this.mc = mc;
        this.gameDir = gameDir;
        this.atlasDir = gameDir.resolve("bloodstream-atlas");
        this.shadersDir = atlasDir.resolve("shaders");
        this.texturesDir = atlasDir.resolve("textures");
        for (int i = 0; i < PROGRAM_COUNT; i++) uniformLocs[i] = new HashMap<>();
        try {
            loadTextures();
            if (BloodstreamV2State.v2Installed) {
                LOG.info("[Bloodstream] v1 GLSL programs skipped at startup (v2 pipeline installed)");
            } else {
                compilePrograms();
            }
        } catch (Throwable t) {
            LOG.error("[Bloodstream] Pipeline init failed (post-processing disabled): {}", t.toString());
            compiled = false;
        }
    }

    public boolean isBypassed() { return bypassed; }
    public void setBypassed(boolean b) { this.bypassed = b; }
    public boolean isCompiled() { return compiled; }
    public synchronized void ensureCompiled() {
        if (!compiled && !disposed) {
            try { compilePrograms(); } catch (Throwable t) {
                LOG.error("[Bloodstream] v1 compile fallback failed: {}", t.toString());
                compiled = false;
            }
        }
    }
    public float lastCompileMs() { return lastCompileMs; }

    /**
     * Hides Minecraft's flat vanilla clouds while Bloodstream renders its own procedural clouds,
     * and restores the user's previous CloudStatus immediately when vanilla/OFF/peek/bypass resumes.
     */
    public void syncCloudStatus(Minecraft mcIn, BloodState state) {
        Minecraft m = mcIn != null ? mcIn : this.mc;
        if (m == null || m.options == null) return;
        boolean wantOff = !bypassed && !disposed && compiled && state != null && state.isInitialized()
                && !state.vanillaPeek()
                && state.activePackIndex() > 0
                && state.cloudStyle() > 0;
        if (wantOff) {
            if (!cloudHidden) {
                CloudStatus prev = m.options.cloudStatus().get();
                savedCloudStatus = prev != null ? prev : CloudStatus.FANCY;
                cloudHidden = true;
                m.options.cloudStatus().set(CloudStatus.OFF);
            }
        } else if (cloudHidden) {
            restoreCloudStatus(m);
        }
    }

    /** Restores the remembered vanilla CloudStatus (logout / dispose / bypass). */
    public void restoreCloudStatus() {
        restoreCloudStatus(this.mc);
    }

    private void restoreCloudStatus(Minecraft m) {
        if (!cloudHidden) return;
        if (m != null && m.options != null && savedCloudStatus != null) {
            try {
                m.options.cloudStatus().set(savedCloudStatus);
            } catch (Throwable ignored) {
                // options may be unavailable during shutdown
            }
        }
        cloudHidden = false;
        savedCloudStatus = null;
    }

    // ------------------------------------------------------------------
    // Shader source & compilation
    // ------------------------------------------------------------------

    private String readShader(String name) {
        try {
            Path p = shadersDir.resolve(name);
            if (Files.isRegularFile(p)) {
                return Files.readString(p, StandardCharsets.UTF_8);
            }
        } catch (Throwable ignored) {
            // fall through to classpath
        }
        try (InputStream in = BloodstreamPipeline.class.getResourceAsStream("/assets/bloodstream/shaders/" + name)) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            // missing
        }
        return null;
    }

    private static int compileShader(int type, String src, String label) {
        int sh = GL20.glCreateShader(type);
        GL20.glShaderSource(sh, src);
        GL20.glCompileShader(sh);
        int ok = GL20.glGetShaderi(sh, GL20.GL_COMPILE_STATUS);
        if (ok == GL11.GL_FALSE) {
            String log = GL20.glGetShaderInfoLog(sh, 4096);
            LOG.error("[Bloodstream] GLSL compile error in {}: {}", label, log);
            GL20.glDeleteShader(sh);
            return 0;
        }
        return sh;
    }

    private void compilePrograms() {
        long t0 = System.nanoTime();
        String vsSrc = readShader(VERTEX_SHADER);
        if (vsSrc == null) {
            LOG.error("[Bloodstream] Missing vertex shader {}", VERTEX_SHADER);
            compiled = false;
            return;
        }
        int vs = compileShader(GL20.GL_VERTEX_SHADER, vsSrc, VERTEX_SHADER);
        if (vs == 0) {
            compiled = false;
            return;
        }
        boolean allOk = true;
        for (int i = 0; i < PROGRAM_COUNT; i++) {
            String name = PROG_NAMES[i] + ".fsh";
            String fsSrc = readShader(name);
            if (fsSrc == null) {
                LOG.error("[Bloodstream] Missing fragment shader {}", name);
                allOk = false;
                continue;
            }
            int fs = compileShader(GL20.GL_FRAGMENT_SHADER, fsSrc, name);
            if (fs == 0) {
                allOk = false;
                continue;
            }
            int prog = GL20.glCreateProgram();
            GL20.glAttachShader(prog, vs);
            GL20.glAttachShader(prog, fs);
            GL20.glLinkProgram(prog);
            GL20.glDeleteShader(fs);
            if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
                String log = GL20.glGetProgramInfoLog(prog, 4096);
                LOG.error("[Bloodstream] GLSL link error in {}: {}", PROG_NAMES[i], log);
                GL20.glDeleteProgram(prog);
                allOk = false;
                continue;
            }
            programs[i] = prog;
            Map<String, Integer> locs = uniformLocs[i];
            locs.clear();
            for (String u : ALL_UNIFORMS) {
                locs.put(u, GL20.glGetUniformLocation(prog, u));
            }
            GL20.glUseProgram(prog);
            setSampler(locs, "uColor", 0);
            setSampler(locs, "uDepth", 1);
            setSampler(locs, "uOpaqueColor", 2);
            setSampler(locs, "uOpaqueDepth", 3);
            setSampler(locs, "uBloom", 4);
            setSampler(locs, "uNoise", 5);
            setSampler(locs, "uGradeAtlas", 6);
            setSampler(locs, "uTodAtlas", 7);
            GL20.glUseProgram(0);
        }
        GL20.glDeleteShader(vs);

        if (vao == 0) vao = GL30.glGenVertexArrays();
        lastCompileMs = (System.nanoTime() - t0) / 1_000_000f;
        compiled = allOk && programs[PROG_COMPOSITE] != 0 && programs[PROG_BLOOM_DOWN] != 0
                && programs[PROG_BLOOM_UP] != 0 && programs[PROG_FINAL] != 0 && programs[PROG_FLASH] != 0;
        LOG.info("[Bloodstream] Compiled {} GLSL 410 core programs in {} ms (ok={})", countCompiled(), lastCompileMs, compiled);
    }

    private int countCompiled() {
        int n = 0;
        for (int p : programs) if (p != 0 && p != -1) n++;
        return n;
    }

    private static void setSampler(Map<String, Integer> locs, String name, int unit) {
        Integer loc = locs.get(name);
        if (loc != null && loc >= 0) GL20.glUniform1i(loc, unit);
    }

    public void reloadShaders() {
        if (disposed) return;
        for (int i = 0; i < PROGRAM_COUNT; i++) {
            if (programs[i] > 0) GL20.glDeleteProgram(programs[i]);
            programs[i] = -1;
        }
        compilePrograms();
    }

    // ------------------------------------------------------------------
    // Texture LUT loading (STBImage, no AWT)
    // ------------------------------------------------------------------

    private static ByteBuffer loadImageBytes(String filename, Path file) {
        if (file != null && Files.isRegularFile(file)) {
            try {
                byte[] bytes = Files.readAllBytes(file);
                ByteBuffer direct = MemoryUtil.memAlloc(bytes.length);
                direct.put(bytes).flip();
                return direct;
            } catch (Throwable ignored) {
                // fall through to classpath
            }
        }
        try (InputStream in = BloodstreamPipeline.class.getResourceAsStream("/assets/bloodstream/atlas/textures/" + filename)) {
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
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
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
                // Always load LUT PNGs top-down (other mods may have enabled STB global vertical flip).
                STBImage.stbi_set_flip_vertically_on_load(false);
                STBImage.stbi_set_flip_vertically_on_load_thread(0);
                ByteBuffer pixels = STBImage.stbi_load_from_memory(fileBytes, wb, hb, cb, 4);
                if (pixels != null) {
                    int w = wb.get(0), h = hb.get(0);
                    // Deterministic orientation: PNG top-left pixel is black; the flipped bottom-left pixel is green.
                    // If STB's global flip flag raced with another loader thread, normalize rows ourselves.
                    boolean flipRows = false;
                    if (filename.contains("grade")) {
                        int gTop = pixels.get(1) & 0xFF; // green byte: top-left 0, bottom-left 255
                        flipRows = gTop > 128;
                    }
                    if (!flipRows) {
                        safeTexImage2DRgba8(w, h, pixels);
                    } else {
                        byte[] inBytes = new byte[w * h * 4];
                        pixels.get(0, inBytes);
                        int rowBytes = w * 4;
                        byte[] outBytes = new byte[inBytes.length];
                        for (int y = 0; y < h; y++) {
                            System.arraycopy(inBytes, (h - 1 - y) * rowBytes, outBytes, y * rowBytes, rowBytes);
                        }
                        ByteBuffer uploadBuf = BufferUtils.createByteBuffer(outBytes.length);
                        uploadBuf.put(outBytes).flip();
                        safeTexImage2DRgba8(w, h, uploadBuf);
                    }
                    STBImage.stbi_image_free(pixels);
                    ok = true;
                }
            } catch (Throwable t) {
                LOG.warn("[Bloodstream] STBImage failed for {}: {}", filename, t.toString());
            } finally {
                MemoryUtil.memFree(fileBytes);
            }
        }
        if (!ok) {
            int w = Math.max(1, fallbackW), h = Math.max(1, fallbackH);
            byte[] white = new byte[w * h * 4];
            java.util.Arrays.fill(white, (byte) 0xFF);
            ByteBuffer fb = BufferUtils.createByteBuffer(white.length);
            fb.put(white).flip();
            safeTexImage2DRgba8(w, h, fb);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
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
        deleteTextures();
        lutTex[TEX_TOD] = uploadPng(TEXTURE_NAMES[TEX_TOD], 1, 1, GL12.GL_CLAMP_TO_EDGE);
        lutTex[TEX_GRADE] = uploadPng(TEXTURE_NAMES[TEX_GRADE], 1, 1, GL12.GL_CLAMP_TO_EDGE);
        lutTex[TEX_NOISE] = uploadPng(TEXTURE_NAMES[TEX_NOISE], 1, 1, GL11.GL_REPEAT);
        if (!loggedTextures) {
            loggedTextures = true;
            LOG.info("[Bloodstream] Loaded LUT textures from {} (fallback white if missing)", texturesDir);
        }
    }

    private void deleteTextures() {
        for (int i = 0; i < 3; i++) {
            if (lutTex[i] != 0) {
                GL11.glDeleteTextures(lutTex[i]);
                lutTex[i] = 0;
            }
        }
    }

    // ------------------------------------------------------------------
    // Render target management
    // ------------------------------------------------------------------

    /** Creates a linearly-filtered, clamp-to-edge, single-level color texture with the given sized internal format. */
    private static int createColorTex(int w, int h, int internalFormat) {
        int tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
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
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, w, h, 0, format, type, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return tex;
    }

    private static int queryDepthFormat(int depthTex) {
        if (depthTex <= 0) return GL14_GL_DEPTH_COMPONENT24;
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTex);
        int f = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        return f;
    }

    /** Creates an opaque depth texture that matches the main target's hardware depth format (for glBlitFramebuffer). */
    private static int createDepthTex(int w, int h, int matchInternalFormat) {
        int internal = GL14_GL_DEPTH_COMPONENT24;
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
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14_GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internal, w, h, 0, format, type, (ByteBuffer) null);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return tex;
    }

    private static int createFbo(int colorTex, int depthTex, int w, int h, String label) {
        int fbo = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fbo);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTex, 0);
        if (depthTex != 0) {
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL11.GL_TEXTURE_2D, depthTex, 0);
        }
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
        if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
            LOG.error("[Bloodstream] FBO '{}' incomplete: 0x{}", label, Integer.toHexString(status));
        }
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, 0);
        return fbo;
    }

    private void disposeOpaqueTargets() {
        if (opaqueFbo != 0) { GL30.glDeleteFramebuffers(opaqueFbo); opaqueFbo = 0; }
        if (opaqueColorTex != 0) { GL11.glDeleteTextures(opaqueColorTex); opaqueColorTex = 0; }
        if (opaqueDepthTex != 0) { GL11.glDeleteTextures(opaqueDepthTex); opaqueDepthTex = 0; }
        opaqueTargetsReady = false;
        opaqueW = 0;
        opaqueH = 0;
        hasOpaque = false;
    }

    private void disposeTargets() {
        if (hdrFbo != 0) { GL30.glDeleteFramebuffers(hdrFbo); hdrFbo = 0; }
        if (hdrTex != 0) { GL11.glDeleteTextures(hdrTex); hdrTex = 0; }
        if (bloomHalfFbo != 0) { GL30.glDeleteFramebuffers(bloomHalfFbo); bloomHalfFbo = 0; }
        if (bloomHalfTex != 0) { GL11.glDeleteTextures(bloomHalfTex); bloomHalfTex = 0; }
        if (bloomQuarterFbo != 0) { GL30.glDeleteFramebuffers(bloomQuarterFbo); bloomQuarterFbo = 0; }
        if (bloomQuarterTex != 0) { GL11.glDeleteTextures(bloomQuarterTex); bloomQuarterTex = 0; }
        if (bloomEighthFbo != 0) { GL30.glDeleteFramebuffers(bloomEighthFbo); bloomEighthFbo = 0; }
        if (bloomEighthTex != 0) { GL11.glDeleteTextures(bloomEighthTex); bloomEighthTex = 0; }
        if (flashOutFbo != 0) { GL30.glDeleteFramebuffers(flashOutFbo); flashOutFbo = 0; }
        if (flashOutTex != 0) { GL11.glDeleteTextures(flashOutTex); flashOutTex = 0; }
        disposeOpaqueTargets();
        targetsReady = false;
    }

    /** Composite resolution scale: Retina pulse runs at 0.5x (4x fewer pixels), artery 0.75x. */
    private static float compositeScale(int profile, int w) {
        if (w <= 1920) return 1.0f;
        if (profile <= 1) return 0.5f;
        if (profile == 2) return 0.75f;
        return 1.0f;
    }

    private void ensureTargets(int w, int h, int cw, int ch) {
        if (w <= 0 || h <= 0 || cw <= 0 || ch <= 0) return;
        if (targetsReady && width == w && height == h && hdrWidth == cw && hdrHeight == ch) return;
        disposeTargets();
        width = w;
        height = h;
        hdrWidth = cw;
        hdrHeight = ch;
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);

        // HDR scene target: RGBA16F so .a carries rawDepth for final-pass transitions (zero feedback loop).
        hdrTex = createColorTex(cw, ch, GL30.GL_RGBA16F);
        hdrFbo = createFbo(hdrTex, 0, cw, ch, "hdr");

        // Bloom chain: R11F_G11F_B10F (zero RGBA8->R11F conversion stalls).
        bloomHalfW = Math.max(1, w / 2);
        bloomHalfH = Math.max(1, h / 2);
        bloomHalfTex = createColorTex(bloomHalfW, bloomHalfH, GL30.GL_R11F_G11F_B10F);
        bloomHalfFbo = createFbo(bloomHalfTex, 0, bloomHalfW, bloomHalfH, "bloomHalf");

        bloomQuarterW = Math.max(1, w / 4);
        bloomQuarterH = Math.max(1, h / 4);
        bloomQuarterTex = createColorTex(bloomQuarterW, bloomQuarterH, GL30.GL_R11F_G11F_B10F);
        bloomQuarterFbo = createFbo(bloomQuarterTex, 0, bloomQuarterW, bloomQuarterH, "bloomQuarter");

        bloomEighthW = Math.max(1, w / 8);
        bloomEighthH = Math.max(1, h / 8);
        bloomEighthTex = createColorTex(bloomEighthW, bloomEighthH, GL30.GL_R11F_G11F_B10F);
        bloomEighthFbo = createFbo(bloomEighthTex, 0, bloomEighthW, bloomEighthH, "bloomEighth");

        // Flash intermediate: RGBA8 like Minecraft's main target; 0.5x on Retina, upscaled in the hardware blit.
        flashOutW = w > 1920 ? Math.max(1, w / 2) : w;
        flashOutH = w > 1920 ? Math.max(1, h / 2) : h;
        flashOutTex = createColorTex(flashOutW, flashOutH, GL11.GL_RGBA8);
        flashOutFbo = createFbo(flashOutTex, 0, flashOutW, flashOutH, "flashOut");

        hasOpaque = false;
        targetsReady = true;
        LOG.info("[Bloodstream] Allocated FBOs at {}x{} (hdr {}x{} RGBA16F + flashOut {}x{} RGBA8 + bloom R11F {}x{}/{}x{}/{}x{})",
                w, h, cw, ch, flashOutW, flashOutH, bloomHalfW, bloomHalfH, bloomQuarterW, bloomQuarterH, bloomEighthW, bloomEighthH);
    }

    private void ensureOpaqueTargets(int w, int h) {
        if (opaqueTargetsReady && opaqueW == w && opaqueH == h) return;
        disposeOpaqueTargets();
        RenderTarget mainTarget = mc != null ? mc.getMainRenderTarget() : null;
        int depthFmt = queryDepthFormat(mainTarget != null ? mainTarget.getDepthTextureId() : 0);
        opaqueColorTex = createColorTex(w, h, GL11.GL_RGBA8);
        opaqueDepthTex = createDepthTex(w, h, depthFmt);
        opaqueFbo = createFbo(opaqueColorTex, opaqueDepthTex, w, h, "opaque");
        opaqueW = w;
        opaqueH = h;
        opaqueTargetsReady = true;
        hasOpaque = false;
    }

    // ------------------------------------------------------------------
    // Opaque pre-translucent capture (only profiles >= 2; same-format hardware blit)
    // ------------------------------------------------------------------

    public void captureOpaque(int w, int h, int mainFbo) {
        if (disposed || !compiled || bypassed || opaqueBroken) return;
        BloodState state = BloodState.get();
        if (!state.isInitialized()) return;
        // Pulse (1) and Flash (0) never capture opaque: zero mid-frame blit stall.
        if (state.profile() < 2) return;
        if (state.vanillaPeek()) return;
        if (state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen()) return;
        if (w <= 0 || h <= 0 || mainFbo <= 0) return;
        int cw = Math.max(1, Math.round(w * compositeScale(state.profile(), w)));
        int ch = Math.max(1, Math.round(h * compositeScale(state.profile(), w)));
        ensureTargets(w, h, cw, ch);
        if (!targetsReady) return;
        ensureOpaqueTargets(w, h);
        if (!opaqueTargetsReady) return;

        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, mainFbo);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, opaqueFbo);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        // Same-format RGBA8 hardware color blit + matched-format depth blit (no glCopyTexSubImage2D).
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);

        if (!opaqueErrorChecked) {
            opaqueErrorChecked = true;
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                LOG.warn("[Bloodstream] Opaque capture GL error 0x{} (disabling opaque depth capture)", Integer.toHexString(err));
                opaqueBroken = true;
            }
        }
        hasOpaque = !opaqueBroken;
        // Restore: main target is the active draw target during AFTER_BLOCK_ENTITIES.
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
        GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
        GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
    }

    // ------------------------------------------------------------------
    // Uniform helpers
    // ------------------------------------------------------------------

    private static void u1i(Map<String, Integer> l, String name, int v) {
        Integer loc = l.get(name);
        if (loc != null && loc >= 0) GL20.glUniform1i(loc, v);
    }

    private static void u4f(Map<String, Integer> l, String name, float x, float y, float z, float w) {
        Integer loc = l.get(name);
        if (loc != null && loc >= 0) GL20.glUniform4f(loc, x, y, z, w);
    }

    private static void uMat4(Map<String, Integer> l, String name, float[] m) {
        Integer loc = l.get(name);
        if (loc != null && loc >= 0) GL20.glUniformMatrix4fv(loc, false, m);
    }

    private static void u4fv(Map<String, Integer> l, String name, float[] v, int count) {
        Integer loc = l.get(name);
        if (loc != null && loc >= 0) GL20.glUniform4fv(loc, v);
    }

    private void bindTex(int unit, int tex) {
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
    }

    private void restoreMcState(RenderTarget main) {
        main.bindWrite(true); // binds mainFbo + viewport 0,0,w,h
        GL20.glUseProgram(0);
        GL30.glBindVertexArray(0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glColorMask(true, true, true, true);
        GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
        // Force texture units 0..7 actual binding to 0, then sync GlStateManager cache to 0.
        for (int i = 0; i < 8; i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GlStateManager._activeTexture(GL13.GL_TEXTURE0 + i);
            GlStateManager._bindTexture(0);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GlStateManager._activeTexture(GL13.GL_TEXTURE0);
        // Sync fixed-function caches to the known-good state already set above.
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.disableScissor();
        RenderSystem.colorMask(true, true, true, true);
    }

    private void uploadFrameUniforms(int progIdx, int w, int h, float invW, float invH,
                                     float camX, float camY, float camZ, float timeSec,
                                     float worldTime01, float sunAngle, float rain, int dim,
                                     Vector3f sunDir, float eyeWater, float sunU, float sunV, float sunVis, float sunNear,
                                     float nearClip, float farClip, float thunder, float nightVision,
                                     int activePack, int prevPack, int profile, float splitX, int splitPack,
                                     float hasOpaqueF, float transProgress, float transMode, float waveRadius, float rimWidth,
                                     float[] rim, float rimGlow, float fxC, float fxCel, float fxTilt, float fxTonemap) {
        Map<String, Integer> l = uniformLocs[progIdx];
        uMat4(l, "uInvProj", matProjInv);
        uMat4(l, "uInvView", matViewInv);
        uMat4(l, "uProj", matProj);
        uMat4(l, "uView", matView);
        u4f(l, "uScreen", w, h, invW, invH);
        u4f(l, "uCamera", camX, camY, camZ, timeSec);
        u4f(l, "uWorld", worldTime01, sunAngle, rain, dim);
        u4f(l, "uSunDir", sunDir.x, sunDir.y, sunDir.z, eyeWater);
        u4f(l, "uSunScreen", sunU, sunV, sunVis, sunNear);
        u4f(l, "uClip", nearClip, farClip, thunder, nightVision);
        u4f(l, "uCtrl", activePack, prevPack, profile, 32f);
        u4f(l, "uSplit", splitX, splitPack, hasOpaqueF, 0f);
        u4f(l, "uTrans", transProgress, transMode, waveRadius, rimWidth);
        u4f(l, "uTransRim", rim[0], rim[1], rim[2], rimGlow);
        u4f(l, "uFx", fxC, fxCel, fxTilt, fxTonemap);
        u4fv(l, "uFrame[0]", frameNow, 16);
        u4fv(l, "uPrevFrame[0]", framePrev, 16);
        u4fv(l, "uStyle[0]", styleNow, 4);
        u4fv(l, "uPrevStyle[0]", stylePrev, 4);
    }

    // ------------------------------------------------------------------
    // Main per-frame post render
    // ------------------------------------------------------------------

    public void renderPost(Minecraft mc, Matrix4f modelView, Matrix4f projection, float partialTick) {
        if (disposed || !compiled) return;
        BloodState state = BloodState.get();
        if (!state.isInitialized()) return;
        syncCloudStatus(mc, state);
        BloodKnobs knobs = state.knobs();

        // FAST BYPASS: zero GL calls.
        if (bypassed || state.vanillaPeek()) return;
        if (state.activePackIndex() == 0 && state.transitionProgress() >= 0.999f && !state.splitScreen()) {
            return;
        }

        RenderTarget main = mc.getMainRenderTarget();
        if (main == null) return;
        int w = main.width, h = main.height;
        if (w <= 0 || h <= 0) return;

        int profile = state.profile();
        float cScale = compositeScale(profile, w);
        int cw = Math.max(1, Math.round(w * cScale));
        int ch = Math.max(1, Math.round(h * cScale));
        ensureTargets(w, h, cw, ch);
        if (!targetsReady) return;

        if (state.isAtlasDirty()) {
            loadTextures();
            state.reloadAtlasIfDirty();
        }

        ClientLevel level = mc.level;
        if (level == null) return;
        int mainFbo = main.frameBufferId;
        int mainColorTex = main.getColorTextureId();
        int mainDepthTex = main.getDepthTextureId();

        // ---- Compute uniforms ----
        Matrix4f proj = new Matrix4f(projection);
        Matrix4f viewRot = new Matrix4f(modelView);
        // Rotation-only modelView: zero out translation to avoid float jitter at huge coords.
        viewRot.m30(0f).m31(0f).m32(0f);
        Matrix4f projInv = new Matrix4f(proj).invert();
        Matrix4f viewInv = new Matrix4f(viewRot).invert();
        proj.get(matProj);
        projInv.get(matProjInv);
        viewRot.get(matView);
        viewInv.get(matViewInv);

        long dayTime = level.getDayTime();
        float worldTime01 = (float) (Math.floorMod(dayTime, 24000L)) / 24000f;
        float sunAngle = level.getSunAngle(partialTick);
        // MC sunAngle: 0 at NOON (+Y), +PI/2 at sunset (-X), -PI/2 at sunrise (+X).
        Vector3f sunDir = new Vector3f(-(float) Math.sin(sunAngle), (float) Math.cos(sunAngle), 0.16f).normalize();
        float rain = level.getRainLevel(partialTick);
        float thunder = level.getThunderLevel(partialTick);
        int dim = 0;
        if (level.dimension() == Level.NETHER) dim = -1;
        else if (level.dimension() == Level.END) dim = 1;
        float eyeWater = (mc.player != null && mc.player.isEyeInFluid(FluidTags.WATER)) ? 1f : 0f;
        float nightVision = (mc.player != null && mc.player.hasEffect(MobEffects.NIGHT_VISION)) ? 1f : 0f;
        double camX, camY, camZ;
        if (mc.gameRenderer != null && mc.gameRenderer.getMainCamera() != null && mc.gameRenderer.getMainCamera().isInitialized()) {
            var cp = mc.gameRenderer.getMainCamera().getPosition();
            camX = cp.x; camY = cp.y; camZ = cp.z;
        } else if (mc.player != null) {
            var cp = mc.player.getEyePosition(partialTick);
            camX = cp.x; camY = cp.y; camZ = cp.z;
        } else {
            camX = camY = camZ = 0;
        }
        float timeSec = (System.nanoTime() - startNs) / 1e9f;
        float nearClip = 0.05f;
        float farClip = Math.max(1f, mc.gameRenderer.getDepthFar());

        // Project sun direction for godrays: point at cam + sunDir*100 (handles w > 0 visibility).
        Vector4f sunView = viewRot.transform(new Vector4f(sunDir.x * 100f, sunDir.y * 100f, sunDir.z * 100f, 1f), new Vector4f());
        Vector4f sunClip = proj.transform(sunView, new Vector4f());
        float sunU = 0.5f, sunV = 0.5f, sunVis = 0f, sunNear = 0f;
        if (sunClip.w > 1e-4f) {
            float nx = sunClip.x / sunClip.w;
            float ny = sunClip.y / sunClip.w;
            sunU = nx * 0.5f + 0.5f;
            sunV = ny * 0.5f + 0.5f;
            float edge = Math.max(Math.abs(nx), Math.abs(ny));
            sunVis = edge <= 1.0f ? 1f : Math.max(0f, 1f - (edge - 1f) / 0.35f);
            sunNear = 1f;
        }

        int activePack = state.activePackIndex();
        boolean split = state.splitScreen() && state.splitX() >= 0f;
        boolean transitionActive = state.transitionProgress() < 0.999f;
        int splitPack = state.splitPackIndex();
        int prevPack = split ? splitPack : state.prevPackIndex();
        float splitX = split ? state.splitX() : -1f;
        float hasOpaqueF = (hasOpaque && profile >= 2) ? 1f : 0f;

        float transProgress = transitionActive ? state.transitionProgress() : 1f;
        float transMode = knobs.transitionMode;
        float waveRadius = knobs.waveRadius;
        float rimWidth = 0.06f;
        float[] rim = knobs.rimRgb();
        float rimGlow = knobs.rimGlow;

        float fxC = knobs.chromaticRipple;
        float fxCel = knobs.celOverride > 0f ? knobs.celOverride : -1f;
        float fxTilt = knobs.tiltOverride > 0f ? knobs.tiltOverride : -1f;
        float fxTonemap = knobs.tonemapOverride > 0 ? (knobs.tonemapOverride - 1) : -1f;

        state.copyFrame(frameNow, styleNow);
        linearizePalette(frameNow);
        if (transitionActive || split) {
            state.copyPrevFrame(framePrev, stylePrev);
            linearizePalette(framePrev);
        }

        float invW = 1f / w, invH = 1f / h;

        // ---- GL state for fullscreen passes ----
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDepthMask(false);
        GL11.glColorMask(true, true, true, true);
        GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);

        if (profile == 0) {
            // ----- flash: main color + depth -> flashOutFbo (RGBA8) -> hardware blit -> mainFbo -----
            int prog = programs[PROG_FLASH];
            bindTex(0, mainColorTex);
            bindTex(1, mainDepthTex);
            bindTex(2, hasOpaqueF > 0.5f ? opaqueColorTex : mainColorTex);
            bindTex(3, hasOpaqueF > 0.5f ? opaqueDepthTex : mainDepthTex);
            bindTex(4, bloomQuarterTex);
            bindTex(5, lutTex[TEX_NOISE]);
            bindTex(6, lutTex[TEX_GRADE]);
            bindTex(7, lutTex[TEX_TOD]);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, flashOutFbo);
            GL11.glViewport(0, 0, flashOutW, flashOutH);
            GL20.glUseProgram(prog);
            GL30.glBindVertexArray(vao);
            uploadFrameUniforms(PROG_FLASH, flashOutW, flashOutH, 1f / flashOutW, 1f / flashOutH,
                    (float) camX, (float) camY, (float) camZ, timeSec,
                    worldTime01, sunAngle, rain, dim, sunDir, eyeWater, sunU, sunV, sunVis, sunNear,
                    nearClip, farClip, thunder, nightVision,
                    activePack, prevPack, profile, splitX, splitPack, hasOpaqueF,
                    transProgress, transMode, waveRadius, rimWidth, rim, rimGlow, fxC, fxCel, fxTilt, fxTonemap);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            // Same-format RGBA8 hardware blit: flashOutFbo -> full-res mainFbo (filtered when 0.5x Retina).
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, flashOutFbo);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, mainFbo);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL30.glBlitFramebuffer(0, 0, flashOutW, flashOutH, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);
        } else {
            // ----- composite: main color + main depth (+ opaque) -> hdrFbo (RGBA16F) -----
            int prog = programs[PROG_COMPOSITE];
            bindTex(0, mainColorTex);
            bindTex(1, mainDepthTex);
            bindTex(2, hasOpaqueF > 0.5f ? opaqueColorTex : mainColorTex);
            bindTex(3, hasOpaqueF > 0.5f ? opaqueDepthTex : mainDepthTex);
            bindTex(4, bloomQuarterTex);
            bindTex(5, lutTex[TEX_NOISE]);
            bindTex(6, lutTex[TEX_GRADE]);
            bindTex(7, lutTex[TEX_TOD]);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, hdrFbo);
            GL11.glViewport(0, 0, cw, ch);
            GL20.glUseProgram(prog);
            GL30.glBindVertexArray(vao);
            uploadFrameUniforms(PROG_COMPOSITE, cw, ch, 1f / cw, 1f / ch,
                    (float) camX, (float) camY, (float) camZ, timeSec,
                    worldTime01, sunAngle, rain, dim, sunDir, eyeWater, sunU, sunV, sunVis, sunNear,
                    nearClip, farClip, thunder, nightVision,
                    activePack, prevPack, profile, splitX, splitPack, hasOpaqueF,
                    transProgress, transMode, waveRadius, rimWidth, rim, rimGlow, fxC, fxCel, fxTilt, fxTonemap);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

            // ----- bloom -----
            float bloomThresh = frameNow[57]; // uFrame[14].y
            int bdProg = programs[PROG_BLOOM_DOWN];
            int buProg = programs[PROG_BLOOM_UP];
            Map<String, Integer> bd = uniformLocs[PROG_BLOOM_DOWN];
            Map<String, Integer> bu = uniformLocs[PROG_BLOOM_UP];
            int bloomTexForFinal = bloomQuarterTex;
            if (profile == 1) {
                // pulse: 3 tiny passes at 1/16 and 1/64 res (hdr -> quarter -> eighth -> quarter)
                bindTex(0, hdrTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GL11.glViewport(0, 0, bloomQuarterW, bloomQuarterH);
                GL20.glUseProgram(bdProg);
                GL30.glBindVertexArray(vao);
                u4f(bd, "uBloomParams", 1f / cw, 1f / ch, bloomThresh, 1f);
                u4f(bd, "uScreen", bloomQuarterW, bloomQuarterH, 1f / bloomQuarterW, 1f / bloomQuarterH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(0, bloomQuarterTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomEighthFbo);
                GL11.glViewport(0, 0, bloomEighthW, bloomEighthH);
                u4f(bd, "uBloomParams", 1f / bloomQuarterW, 1f / bloomQuarterH, bloomThresh, 0f);
                u4f(bd, "uScreen", bloomEighthW, bloomEighthH, 1f / bloomEighthW, 1f / bloomEighthH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(4, bloomEighthTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GL11.glViewport(0, 0, bloomQuarterW, bloomQuarterH);
                GL20.glUseProgram(buProg);
                GL30.glBindVertexArray(vao);
                u4f(bu, "uBloomParams", 1f / bloomEighthW, 1f / bloomEighthH, bloomThresh, 0f);
                u4f(bu, "uScreen", bloomQuarterW, bloomQuarterH, 1f / bloomQuarterW, 1f / bloomQuarterH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                bloomTexForFinal = bloomQuarterTex;
            } else {
                // artery+: hdr -> half -> quarter -> eighth -> quarter -> half -> quarter
                bindTex(0, hdrTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomHalfFbo);
                GL11.glViewport(0, 0, bloomHalfW, bloomHalfH);
                GL20.glUseProgram(bdProg);
                GL30.glBindVertexArray(vao);
                u4f(bd, "uBloomParams", 1f / cw, 1f / ch, bloomThresh, 1f);
                u4f(bd, "uScreen", bloomHalfW, bloomHalfH, 1f / bloomHalfW, 1f / bloomHalfH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(0, bloomHalfTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GL11.glViewport(0, 0, bloomQuarterW, bloomQuarterH);
                u4f(bd, "uBloomParams", 1f / bloomHalfW, 1f / bloomHalfH, bloomThresh, 0f);
                u4f(bd, "uScreen", bloomQuarterW, bloomQuarterH, 1f / bloomQuarterW, 1f / bloomQuarterH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(0, bloomQuarterTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomEighthFbo);
                GL11.glViewport(0, 0, bloomEighthW, bloomEighthH);
                u4f(bd, "uBloomParams", 1f / bloomQuarterW, 1f / bloomQuarterH, bloomThresh, 0f);
                u4f(bd, "uScreen", bloomEighthW, bloomEighthH, 1f / bloomEighthW, 1f / bloomEighthH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(4, bloomEighthTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GL11.glViewport(0, 0, bloomQuarterW, bloomQuarterH);
                GL20.glUseProgram(buProg);
                GL30.glBindVertexArray(vao);
                u4f(bu, "uBloomParams", 1f / bloomEighthW, 1f / bloomEighthH, bloomThresh, 0f);
                u4f(bu, "uScreen", bloomQuarterW, bloomQuarterH, 1f / bloomQuarterW, 1f / bloomQuarterH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(4, bloomQuarterTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomHalfFbo);
                GL11.glViewport(0, 0, bloomHalfW, bloomHalfH);
                u4f(bu, "uBloomParams", 1f / bloomQuarterW, 1f / bloomQuarterH, bloomThresh, 0f);
                u4f(bu, "uScreen", bloomHalfW, bloomHalfH, 1f / bloomHalfW, 1f / bloomHalfH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);

                bindTex(4, bloomHalfTex);
                GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, bloomQuarterFbo);
                GL11.glViewport(0, 0, bloomQuarterW, bloomQuarterH);
                u4f(bu, "uBloomParams", 1f / bloomHalfW, 1f / bloomHalfH, bloomThresh, 0f);
                u4f(bu, "uScreen", bloomQuarterW, bloomQuarterH, 1f / bloomQuarterW, 1f / bloomQuarterH);
                GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
                bloomTexForFinal = bloomQuarterTex;
            }

            // ----- final: hdrTex (unit 0) + bloom (unit 4) -> mainFbo -----
            int fProg = programs[PROG_FINAL];
            bindTex(0, hdrTex);
            bindTex(1, 0); // NEVER mainDepthTex: rawDepth rides in hdrTex.a
            bindTex(2, 0); // NEVER mainColorTex while mainFbo is bound (Apple GL feedback loop); vanilla sides ride in hdrTex
            bindTex(3, 0);
            bindTex(4, bloomTexForFinal);
            bindTex(5, lutTex[TEX_NOISE]);
            bindTex(6, lutTex[TEX_GRADE]);
            bindTex(7, lutTex[TEX_TOD]);
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, mainFbo);
            GL11.glViewport(0, 0, w, h);
            GL20.glUseProgram(fProg);
            GL30.glBindVertexArray(vao);
            uploadFrameUniforms(PROG_FINAL, w, h, invW, invH,
                    (float) camX, (float) camY, (float) camZ, timeSec,
                    worldTime01, sunAngle, rain, dim, sunDir, eyeWater, sunU, sunV, sunVis, sunNear,
                    nearClip, farClip, thunder, nightVision,
                    activePack, prevPack, profile, splitX, splitPack, hasOpaqueF,
                    transProgress, transMode, waveRadius, rimWidth, rim, rimGlow, fxC, fxCel, fxTilt, fxTonemap);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        }

        // ---- Restore GL state completely + sync Minecraft caches (zero queries) ----
        restoreMcState(main);
        if (!glErrorChecked) {
            glErrorChecked = true;
            int err = GL11.glGetError();
            if (err != GL11.GL_NO_ERROR) {
                LOG.warn("[Bloodstream] First post-process frame GL error 0x{} (state restored, continuing)", Integer.toHexString(err));
            }
        }
    }

    // ------------------------------------------------------------------
    // Cleanup
    // ------------------------------------------------------------------

    public void dispose() {
        if (disposed) return;
        disposed = true;
        restoreCloudStatus();
        try {
            disposeTargets();
            deleteTextures();
            for (int i = 0; i < PROGRAM_COUNT; i++) {
                if (programs[i] > 0) GL20.glDeleteProgram(programs[i]);
                programs[i] = -1;
            }
            if (vao != 0) {
                GL30.glDeleteVertexArrays(vao);
                vao = 0;
            }
        } catch (Throwable ignored) {
            // context may already be gone
        }
    }
}
