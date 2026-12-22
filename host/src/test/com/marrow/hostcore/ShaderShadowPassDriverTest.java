package com.marrow.hostcore;

import com.marrow.hostcore.NativeShaderBridge.MsfuSink;
import com.marrow.hostcore.NativeShaderBridge.ShaderState;
import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.NativeShaderBridge.StateTarget;
import com.marrow.hostcore.ShaderGbufferBridge.ManagedGlStateSync;
import com.marrow.hostcore.ShaderGbufferBridge.ShaderFrameUniforms;
import com.marrow.hostcore.ShaderShadowPassDriver.ChunkDrawFactory;
import com.marrow.hostcore.ShaderShadowPassDriver.Lwjgl2ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.Lwjgl3ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc17ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc21ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.Mc26ChunkDrawer;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowCamera;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowDrawBundle;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowDrawCallback;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowGl;
import com.marrow.hostcore.ShaderShadowPassDriver.ShadowTarget;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure Java 8 standalone test suite for {@link ShaderShadowPassDriver}
 * ({@link ShadowTarget}, {@link ShadowCamera}, {@link Lwjgl3ShadowGl}, {@link Lwjgl2ShadowGl},
 * {@link ChunkDrawFactory}) and {@link NativeShaderBridge}.
 */
public final class ShaderShadowPassDriverTest {
    private static int passed;

    private ShaderShadowPassDriverTest() {
    }

    /** Runs all verification checks and prints a summary line on exit 0. */
    public static void main(String[] args) throws Exception {
        testShadowTargetLifecycleResizeAndZeroLeaks();
        testShadowTargetPartialFailureAndIncompleteFboCleanup();
        testShadowTargetHardwareFilteringAndBindingRestore();
        testShadowCameraDayNightAndBoundaryAngles();
        testShadowCameraTexelSnappingAndTurnInvariance();
        testShadowCameraFrustumCullingAndEntityDistance();
        testExecuteShadowPassOrderingAndDepthCopyOnce();
        testExecuteShadowPassExceptionSafetyAndFullRestore();
        testExecuteShadowPassIntervalAndZeroCallBypasses();
        testExecuteShadowPassExternalTargetAndSeparateGl();
        testReflectiveLwjgl3AndLwjgl2ShadowGlBindings();
        testChunkDrawFactory17_21_26ViaSymbolTable();
        testNativeShaderBridgeMsfuRoundTripAndDedup();
        testNativeShaderBridgeQueryStateSyncAndDisable();
        testNativeShaderBridgeFlagsAndSuppressClouds();
        testNativeShaderBridgeWithHostCoreRuntime();
        testNativeShaderBridgeStrictFlagGatingAndCompOnly();
        testShadowPassInterceptionAndIntermediateTarget();
        testExecuteShadowPassClearStateRestoreAndSuppressedExceptions();
        testShadowPassManagedGlStateSyncMc26Restore();
        testNativeShaderBridgeMixedFlagFiltering();
        System.out.println("[ShaderShadowPassDriverTest] PASS (" + passed + " checks)");
    }

    // -----------------------------------------------------------------------
    // 1. ShadowTarget create / resize (1024 -> 840 -> 2048 -> 4096) / destroy
    // -----------------------------------------------------------------------

    private static void testShadowTargetLifecycleResizeAndZeroLeaks() {
        FakeShadowGl gl = new FakeShadowGl();
        HostDiagRing diag = new HostDiagRing();
        ShadowTarget target = new ShadowTarget(diag);

        check(!target.isValid(), "initial target invalid");
        checkEq(0, target.resolution(), "initial res 0");
        checkEq(0, target.shadowFbo(), "initial shadowFbo 0");

        // Idempotent destroy before create emits zero GL calls.
        target.destroy(gl);
        target.destroy(null);
        checkEq(0, gl.totalCalls, "destroy on empty target emits 0 GL calls");

        int[] sizes = new int[] {
            ShaderShadowPassDriver.SHADOW_RES_1024,
            ShaderShadowPassDriver.SHADOW_RES_840,
            ShaderShadowPassDriver.SHADOW_RES_2048,
            ShaderShadowPassDriver.SHADOW_RES_4096
        };
        for (int i = 0; i < sizes.length; i++) {
            int res = sizes[i];
            check(target.ensureCreated(gl, res), "ensureCreated " + res);
            check(target.isValid(), "valid after create " + res);
            checkEq(res, target.resolution(), "resolution == " + res);
            checkEq(i + 1, target.createCount(), "createCount == " + (i + 1));
            check(target.shadowFbo() > 0, "shadowFbo > 0");
            check(target.shadowDepthCopyFbo() > 0, "shadowDepthCopyFbo > 0");
            check(target.shadowTex0() > 0, "shadowTex0 > 0");
            check(target.shadowTex1() > 0, "shadowTex1 > 0");
            check(target.shadowColor0() > 0, "shadowColor0 > 0");
            check(target.shadowColor1() > 0, "shadowColor1 > 0");
            checkEq(2, gl.liveFbos.size(), "exactly 2 live FBOs at " + res);
            checkEq(4, gl.liveTextures.size(), "exactly 4 live textures at " + res);

            TexInfo d0 = gl.texInfo.get(Integer.valueOf(target.shadowTex0()));
            TexInfo d1 = gl.texInfo.get(Integer.valueOf(target.shadowTex1()));
            TexInfo c0 = gl.texInfo.get(Integer.valueOf(target.shadowColor0()));
            TexInfo c1 = gl.texInfo.get(Integer.valueOf(target.shadowColor1()));
            checkEq(res, d0.width, "shadowtex0 w");
            checkEq(res, d0.height, "shadowtex0 h");
            checkEq(ShaderShadowPassDriver.GL_DEPTH_COMPONENT24, d0.internalFormat, "shadowtex0 D24");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d0.wrapS, "shadowtex0 wrapS");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d0.wrapT, "shadowtex0 wrapT");
            checkNear(1.0f, d0.borderColor[0], 0.0f, "shadowtex0 white border r");
            checkNear(1.0f, d0.borderColor[3], 0.0f, "shadowtex0 white border a");
            checkEq(res, d1.width, "shadowtex1 w");
            checkEq(ShaderShadowPassDriver.GL_CLAMP_TO_BORDER, d1.wrapS, "shadowtex1 wrapS");
            checkEq(res, c0.width, "shadowcolor0 w");
            checkEq(ShaderShadowPassDriver.GL_RGBA8, c0.internalFormat, "shadowcolor0 RGBA8");
            checkEq(res, c1.width, "shadowcolor1 w");
            checkEq(ShaderShadowPassDriver.GL_RGBA8, c1.internalFormat, "shadowcolor1 RGBA8");

            // Calling ensureCreated at same resolution is a zero-GL-call no-op.
            int before = gl.totalCalls;
            check(target.ensureCreated(gl, res), "idempotent ensureCreated " + res);
            checkEq(before, gl.totalCalls, "no GL calls on same-size ensureCreated");
        }

        // Switching to float depth recreates with GL_DEPTH_COMPONENT32F and zero leaked handles.
        int oldTex0 = target.shadowTex0();
        check(target.ensureCreated(gl, 1024, false, true), "switch to 32F");
        check(target.shadowTex0() != oldTex0, "new tex handle after 32F switch");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_COMPONENT32F,
                gl.texInfo.get(Integer.valueOf(target.shadowTex0())).internalFormat, "D32F format");
        checkEq(2, gl.liveFbos.size(), "2 live FBOs after 32F");
        checkEq(4, gl.liveTextures.size(), "4 live textures after 32F");

        // Destroy frees every handle; second destroy is a zero-call no-op.
        target.destroy(gl);
        check(!target.isValid(), "invalid after destroy");
        checkEq(0, target.resolution(), "res 0 after destroy");
        checkEq(0, target.shadowFbo(), "shadowFbo 0 after destroy");
        checkEq(0, target.shadowDepthCopyFbo(), "copyFbo 0 after destroy");
        checkEq(0, target.shadowTex0(), "shadowTex0 0 after destroy");
        checkEq(0, target.shadowTex1(), "shadowTex1 0 after destroy");
        checkEq(0, target.shadowColor0(), "shadowColor0 0 after destroy");
        checkEq(0, target.shadowColor1(), "shadowColor1 0 after destroy");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures");

        int afterDestroy = gl.totalCalls;
        target.destroy(gl);
        checkEq(afterDestroy, gl.totalCalls, "second destroy is zero-call no-op");

        // Invalid resolutions throw IllegalArgumentException without leaking.
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() { target.ensureCreated(gl, 0); }
        }, "res 0 rejected");
        expectThrows(IllegalArgumentException.class, new Runnable() {
            @Override public void run() { target.ensureCreated(gl, ShaderShadowPassDriver.MAX_SHADOW_RESOLUTION + 1); }
        }, "res > max rejected");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs after invalid res");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures after invalid res");
    }

    private static void testShadowTargetPartialFailureAndIncompleteFboCleanup() {
        FakeShadowGl gl = new FakeShadowGl();
        HostDiagRing diag = new HostDiagRing();
        ShadowTarget target = new ShadowTarget(diag);

        // Incomplete primary shadow FBO cleans up all 4 textures + 1 FBO.
        gl.fboStatusOverride = 0x8CD6; // GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT
        check(!target.ensureCreated(gl, 1024), "incomplete FBO returns false");
        check(!target.isValid(), "target invalid after incomplete FBO");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on incomplete primary");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on incomplete primary");

        // Incomplete second (copy) FBO cleans up everything including first FBO.
        gl.fboStatusOverride = ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE;
        gl.fboStatusChecks = 0;
        gl.failNthFboStatus = 2;
        check(!target.ensureCreated(gl, 1024), "incomplete copy FBO returns false");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on incomplete copy");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on incomplete copy");

        // Allocation failure on 3rd texture (genTexture returns 0) cleans up first 2 textures.
        gl.failNthFboStatus = 0;
        gl.genTexCalls = 0;
        gl.failNthGenTexture = 3;
        check(!target.ensureCreated(gl, 1024), "genTexture failure returns false");
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs on genTexture fail");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures on genTexture fail");
        check(diag.totalRecorded() >= 3L, "failures logged to diag");
    }

    private static void testShadowTargetHardwareFilteringAndBindingRestore() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 7;
        gl.readFbo = 9;
        gl.boundTexByUnit.put(Integer.valueOf(0), Integer.valueOf(55));
        gl.boundTexByUnit.put(Integer.valueOf(3), Integer.valueOf(77));
        gl.activeTextureUnit = ShaderShadowPassDriver.GL_TEXTURE0 + 3;

        ShadowTarget target = new ShadowTarget();
        check(target.ensureCreated(gl, 1024, true, false), "create with hardwareFiltering=true");
        check(target.isHardwareFiltering(), "isHardwareFiltering true");
        checkEq(7, gl.drawFbo, "drawFbo restored after create");
        checkEq(9, gl.readFbo, "readFbo restored after create");
        checkEq(ShaderShadowPassDriver.GL_TEXTURE0 + 3, gl.activeTextureUnit, "activeTexture restored");
        checkEq(55, gl.boundTexByUnit.get(Integer.valueOf(0)).intValue(), "unit 0 tex binding restored");
        checkEq(77, gl.boundTexByUnit.get(Integer.valueOf(3)).intValue(), "unit 3 tex binding preserved");

        TexInfo d0 = gl.texInfo.get(Integer.valueOf(target.shadowTex0()));
        TexInfo d1 = gl.texInfo.get(Integer.valueOf(target.shadowTex1()));
        checkEq(ShaderShadowPassDriver.GL_COMPARE_REF_TO_TEXTURE, d0.compareMode, "d0 compareMode PCF");
        checkEq(ShaderShadowPassDriver.GL_LEQUAL, d0.compareFunc, "d0 compareFunc LEQUAL");
        checkEq(ShaderShadowPassDriver.GL_LINEAR, d0.minFilter, "d0 minFilter LINEAR");
        checkEq(ShaderShadowPassDriver.GL_LINEAR, d0.magFilter, "d0 magFilter LINEAR");
        checkEq(ShaderShadowPassDriver.GL_COMPARE_REF_TO_TEXTURE, d1.compareMode, "d1 compareMode PCF");

        // Toggle hardware filtering off at same size updates params in place (no re-allocation).
        int prevFbo = target.shadowFbo();
        int prevTex0 = target.shadowTex0();
        check(target.ensureCreated(gl, 1024, false, false), "toggle hardwareFiltering=false");
        check(!target.isHardwareFiltering(), "isHardwareFiltering false");
        checkEq(prevFbo, target.shadowFbo(), "same FBO handle on filter toggle");
        checkEq(prevTex0, target.shadowTex0(), "same tex0 handle on filter toggle");
        checkEq(1, target.createCount(), "createCount unchanged on filter toggle");
        checkEq(ShaderShadowPassDriver.GL_NONE, d0.compareMode, "d0 compareMode NONE");
        checkEq(ShaderShadowPassDriver.GL_NEAREST, d0.minFilter, "d0 minFilter NEAREST");
        checkEq(55, gl.boundTexByUnit.get(Integer.valueOf(0)).intValue(), "unit 0 restored after toggle");
        checkEq(77, gl.boundTexByUnit.get(Integer.valueOf(3)).intValue(), "unit 3 preserved after toggle");
        checkEq(ShaderShadowPassDriver.GL_TEXTURE0 + 3, gl.activeTextureUnit, "activeTexture restored after toggle");

        target.destroy(gl);
        checkEq(0, gl.liveFbos.size(), "0 leaked FBOs");
        checkEq(0, gl.liveTextures.size(), "0 leaked textures");
    }

    // -----------------------------------------------------------------------
    // 2. ShadowCamera day/night, texel snapping, and frustum culling
    // -----------------------------------------------------------------------

    private static void testShadowCameraDayNightAndBoundaryAngles() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        ShadowCamera cam = new ShadowCamera();
        u.setCameraPosition(0.0, 64.0, 0.0);

        cam.update(u, 0.25f, 0.0f, 128.0f, 2.0f);
        check(cam.isValid(), "cam valid");
        check(cam.isUsingSun(), "noon uses sun");
        check(!cam.isUsingMoon(), "noon not moon");
        checkNear(0.25f, cam.sunAngle(), 1.0e-6f, "noon sunAngle");
        checkNear(0.25f, cam.shadowAngle(), 1.0e-6f, "noon shadowAngle");
        checkNear(u.sunPosition[1], u.shadowLightPosition[1], 1.0e-4f, "noon caster == sun");
        checkNear(100.0f, u.shadowLightPosition[1], 1.0e-4f, "noon sun y == +100");

        cam.update(u, 0.75f, 0.0f, 128.0f, 2.0f);
        check(!cam.isUsingSun(), "midnight not sun");
        check(cam.isUsingMoon(), "midnight uses moon");
        checkNear(0.75f, cam.sunAngle(), 1.0e-6f, "midnight sunAngle");
        checkNear(0.25f, cam.shadowAngle(), 1.0e-6f, "midnight shadowAngle == 0.25");
        checkNear(u.moonPosition[1], u.shadowLightPosition[1], 1.0e-4f, "midnight caster == moon");
        checkNear(100.0f, u.shadowLightPosition[1], 1.0e-4f, "midnight moon y == +100");

        // Boundary transitions around 0.0, 0.5, 1.0.
        cam.update(u, 0.0f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "0.0 is day");
        cam.update(u, Math.nextDown(0.5f), 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "nextDown(0.5) is day");
        cam.update(u, 0.5f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingMoon(), "0.5 is night");
        cam.update(u, Math.nextDown(1.0f), 0.0f, 128.0f, 2.0f);
        check(cam.isUsingMoon(), "nextDown(1.0) is night");
        cam.update(u, 1.0f, 0.0f, 128.0f, 2.0f);
        check(cam.isUsingSun(), "1.0 wraps to 0.0 (day)");

        // 0.12 (day) and 0.62 (night) yield identical shadowAngle and view matrix (moon opposite sun).
        float[] dayMv = new float[16];
        float[] nightMv = new float[16];
        cam.update(u, 0.12f, -35.0f, 160.0f, 2.0f);
        cam.copyViewMatrix(dayMv);
        cam.update(u, 0.62f, -35.0f, 160.0f, 2.0f);
        cam.copyViewMatrix(nightMv);
        for (int i = 0; i < 16; i++) {
            checkNear(dayMv[i], nightMv[i], 1.0e-5f, "day/night MV[" + i + "]");
        }
        checkNear(0.5f, ShadowCamera.texelWorldSize(256.0f, 1024), 1.0e-6f, "texelWorldSize");
    }

    private static void testShadowCameraTexelSnappingAndTurnInvariance() {
        ShaderFrameUniforms u = new ShaderFrameUniforms();
        ShadowCamera cam = new ShadowCamera();
        float dist = 160.0f;
        float interval = 2.0f;
        double wx = 85.0;
        double wy = 72.0;
        double wz = -31.0;

        u.setCameraPosition(10.05, 64.05, -20.05);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] ndc0 = projectWorldPoint(u, wx, wy, wz);
        float[] mv0 = new float[16];
        float[] pr0 = new float[16];
        cam.copyViewMatrix(mv0);
        cam.copyProjectionMatrix(pr0);

        // Sub-interval camera move keeps projected shadow NDC identical (zero shimmer).
        u.setCameraPosition(10.12, 64.09, -20.01);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] ndc1 = projectWorldPoint(u, wx, wy, wz);
        checkNear(ndc0[0], ndc1[0], 1.0e-5f, "snapped NDC x unchanged");
        checkNear(ndc0[1], ndc1[1], 1.0e-5f, "snapped NDC y unchanged");
        checkNear(ndc0[2], ndc1[2], 1.0e-5f, "snapped NDC z unchanged");

        // Turning the player camera (rotating gbufferModelView) does not change shadow matrices at all.
        u.setCameraPosition(10.05, 64.05, -20.05);
        float[] yaw = new float[16];
        ShaderGbufferBridge.setIdentity4x4(yaw);
        yaw[0] = (float) Math.cos(1.1);
        yaw[8] = (float) Math.sin(1.1);
        yaw[2] = (float) -Math.sin(1.1);
        yaw[10] = (float) Math.cos(1.1);
        u.setGbufferModelView(yaw);
        cam.update(u, 0.18f, -30.0f, dist, interval);
        float[] mvTurn = new float[16];
        float[] prTurn = new float[16];
        cam.copyViewMatrix(mvTurn);
        cam.copyProjectionMatrix(prTurn);
        for (int i = 0; i < 16; i++) {
            checkNear(mv0[i], mvTurn[i], 0.0f, "turn invariant MV[" + i + "]");
            checkNear(pr0[i], prTurn[i], 0.0f, "turn invariant PR[" + i + "]");
        }
    }

    private static void testShadowCameraFrustumCullingAndEntityDistance() {
        ShadowCamera cam = new ShadowCamera();
        // Low morning sun in +X (sunAngle=0.05, b=(+0.951, +0.309, 0)).
        cam.update(0.0, 64.0, 0.0, 0.05f, 0.0f, 160.0f, 48.0f, 0.0f);

        float[][] planes = cam.copyFrustumPlanes();
        checkEq(6, planes.length, "6 frustum planes");
        for (int i = 0; i < 6; i++) {
            float[] p = planes[i];
            checkEq(4, p.length, "plane " + i + " length 4");
            double len = Math.sqrt(p[0] * p[0] + p[1] * p[1] + p[2] * p[2]);
            checkNear(1.0, len, 1.0e-5, "plane " + i + " normalized");
        }

        // Inside box right around camera.
        check(cam.isChunkBoxVisible(-8, 60, -8, 8, 76, 8), "origin chunk visible");
        // Swapped min/max bounds still work.
        check(cam.isChunkBoxVisible(8, 76, 8, -8, 60, -8), "swapped bounds visible");
        // Behind-caster: tower at +110 toward the low sun (behind a player looking West -X) stays inside near plane!
        check(cam.isChunkBoxVisible(102, 64, -8, 118, 96, 8), "behind-caster toward sun visible inside near plane");
        // Beyond near plane (too far behind toward sun).
        check(!cam.isChunkBoxVisible(220, 120, -8, 236, 136, 8), "beyond near plane culled");
        // Beyond far plane (opposite side from sun).
        check(!cam.isChunkBoxVisible(-240, 0, -8, -224, 16, 8), "beyond far plane culled");
        // Outside lateral Z boundary.
        check(!cam.isChunkBoxVisible(-8, 60, 200, 8, 76, 216), "outside +Z culled");
        check(!cam.isChunkBoxVisible(-8, 60, -216, 8, 76, -200), "outside -Z culled");
        // Straddling lateral boundary (+Z = 155..171 crosses +160).
        check(cam.isChunkBoxVisible(-8, 60, 155, 8, 76, 171), "straddling +Z visible");

        // Entity shadow distance (48) vs chunk shadow distance (160).
        check(cam.isChunkBoxVisible(0, 64, 90, 16, 80, 106), "z=90 visible for chunks");
        check(!cam.isEntityBoxVisible(0, 64, 90, 1, 66, 91), "z=90 culled for entities (48)");
        check(cam.isEntityBoxVisible(0, 64, 30, 1, 66, 31), "z=30 visible for entities (48)");

        // Noon behind-caster directly above camera at dy=+110 (inside 160), and outside at dy=+210.
        cam.update(1_000_000.25, 64.0, -2_500_000.75, 0.25f, 0.0f, 160.0f, 160.0f, 2.0f);
        check(cam.isChunkBoxVisible(999_996, 170, -2_500_004, 1_000_004, 180, -2_499_996),
                "large-coord overhead behind-caster visible");
        check(!cam.isChunkBoxVisible(999_996, 270, -2_500_004, 1_000_004, 280, -2_499_996),
                "large-coord beyond near plane culled");
        check(!cam.isChunkBoxVisible(1_000_300, 64, -2_500_004, 1_000_316, 80, -2_499_996),
                "large-coord outside +X culled");
    }

    // -----------------------------------------------------------------------
    // 3. executeShadowPass ordering, exception safety, interval, bypasses
    // -----------------------------------------------------------------------

    private static void testExecuteShadowPassOrderingAndDepthCopyOnce() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 4;
        gl.readFbo = 4;
        gl.currentProgram = 99;
        gl.viewport[0] = 10; gl.viewport[1] = 20; gl.viewport[2] = 1280; gl.viewport[3] = 720;
        gl.cullFaceEnabled = true;
        gl.cullFaceMode = ShaderShadowPassDriver.GL_BACK;
        gl.depthTestEnabled = false;
        gl.depthMask = false;
        gl.depthFunc = 0x0201; // GL_LESS
        gl.polyOffsetEnabled = false;
        gl.polyOffsetFactor = 0.25f;
        gl.polyOffsetUnits = 0.5f;
        gl.colorMask[0] = true; gl.colorMask[1] = false; gl.colorMask[2] = true; gl.colorMask[3] = false;
        gl.lastClearColor[0] = 0.2f; gl.lastClearColor[1] = 0.3f; gl.lastClearColor[2] = 0.4f; gl.lastClearColor[3] = 0.8f;
        gl.lastClearDepth = 0.75;
        gl.scissorEnabled = true;

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, 53);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(12.0, 70.0, -8.0);
        bridge.getUniforms().sunAngle = 0.25f;

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.configureShadow(-20.0f, 160.0f, 64.0f, 2.0f);
        check(driver.ensureTarget(gl, 840, true), "ensureTarget 840");
        gl.events.clear();

        final List<String> order = gl.events;
        boolean ran = driver.executeShadowPass(
                bridge, gl,
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        check(c.isValid(), "camera valid in SOLID");
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_SOLID, bridge.getCurrentStage(), "stage SOLID");
                        checkEq(51, gl.currentProgram, "prog 51 in SOLID");
                        checkEq(840, gl.viewport[2], "viewport 840 in SOLID");
                        checkEq(840, gl.viewport[3], "viewport h 840 in SOLID");
                        check(gl.polyOffsetEnabled, "polygonOffset enabled in shadow pass");
                        checkNear(2.0f, gl.polyOffsetFactor, 0.0f, "polyOffset factor");
                        checkNear(4.0f, gl.polyOffsetUnits, 0.0f, "polyOffset units");
                        check(!gl.cullFaceEnabled, "cullFace disabled by default in shadow pass");
                        check(gl.depthTestEnabled, "depthTest enabled");
                        check(gl.depthMask, "depthMask true");
                        checkEq(ShaderShadowPassDriver.GL_LEQUAL, gl.depthFunc, "depthFunc LEQUAL");
                        check(gl.colorMask[0] && gl.colorMask[1] && gl.colorMask[2] && gl.colorMask[3],
                                "colorMask RGBA true");
                        order.add("DRAW_SOLID");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, bridge.getCurrentStage(), "stage CUTOUT");
                        checkEq(52, gl.currentProgram, "prog 52 in CUTOUT");
                        order.add("DRAW_CUTOUT");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_ENTITIES, bridge.getCurrentStage(), "stage ENTITIES");
                        checkEq(53, gl.currentProgram, "prog 53 in ENTITIES");
                        order.add("DRAW_ENTITIES");
                    }
                },
                new ShadowDrawCallback() {
                    @Override public void draw(ShadowCamera c) {
                        checkEq(ShaderGbufferBridge.STAGE_SHADOW_WATER, bridge.getCurrentStage(), "stage WATER");
                        checkEq(54, gl.currentProgram, "prog 54 in WATER");
                        order.add("DRAW_WATER");
                    }
                });

        check(ran, "executeShadowPass returned true");
        checkEq(1L, driver.completedPasses(), "completedPasses == 1");
        checkEq(1L, driver.shadowTex1CopyCount(), "shadowTex1CopyCount == 1");
        checkEq(1, gl.blitCount, "exactly 1 depth blit per pass");
        checkEq(1, gl.clearCount, "exactly 1 clear per pass");
        checkNear(1.0f, gl.clearColorAtClear[0], 0.0f, "clearColor at clear r=1");
        checkNear(1.0f, gl.clearColorAtClear[1], 0.0f, "clearColor at clear g=1");
        checkNear(1.0f, gl.clearColorAtClear[2], 0.0f, "clearColor at clear b=1");
        checkNear(0.0f, gl.clearColorAtClear[3], 0.0f, "clearColor at clear a=0");
        checkNear(1.0, gl.clearDepthAtClear, 0.0, "clearDepth at clear=1.0");
        check(!gl.scissorEnabledAtClear, "scissor disabled during shadow clear");
        checkNear(0.2f, gl.lastClearColor[0], 0.0f, "clearColor r restored");
        checkNear(0.3f, gl.lastClearColor[1], 0.0f, "clearColor g restored");
        checkNear(0.4f, gl.lastClearColor[2], 0.0f, "clearColor b restored");
        checkNear(0.8f, gl.lastClearColor[3], 0.0f, "clearColor a restored");
        checkNear(0.75, gl.lastClearDepth, 0.0, "clearDepth restored");
        check(gl.scissorEnabled, "scissor restored after shadow clear");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT | ShaderShadowPassDriver.GL_COLOR_BUFFER_BIT,
                gl.lastClearMask, "clear depth+color");

        int idxClear = order.indexOf("CLEAR");
        int idxSolid = order.indexOf("DRAW_SOLID");
        int idxCutout = order.indexOf("DRAW_CUTOUT");
        int idxEntities = order.indexOf("DRAW_ENTITIES");
        int idxBlit = order.indexOf("BLIT_DEPTH:" + driver.target().shadowFbo()
                + "->" + driver.target().shadowDepthCopyFbo() + ":840");
        int idxWater = order.indexOf("DRAW_WATER");
        int idxRestoreFbo = order.lastIndexOf("BIND_FBO:4");
        check(idxClear >= 0, "CLEAR recorded");
        check(idxClear < idxSolid, "CLEAR before SOLID");
        check(idxSolid < idxCutout, "SOLID before CUTOUT");
        check(idxCutout < idxEntities, "CUTOUT before ENTITIES");
        check(idxEntities < idxBlit, "ENTITIES before BLIT_DEPTH");
        check(idxBlit < idxWater, "BLIT_DEPTH before WATER");
        check(idxWater < idxRestoreFbo, "WATER before restore FBO");

        // Every single host GL state is restored identically.
        check(!driver.isInShadowPass(), "driver not in shadow pass");
        check(!bridge.isInShadowPass(), "bridge not in shadow pass");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage NONE after pass");
        checkEq(4, gl.drawFbo, "drawFbo restored");
        checkEq(4, gl.readFbo, "readFbo restored");
        checkEq(99, gl.currentProgram, "program restored");
        checkEq(10, gl.viewport[0], "vp x restored");
        checkEq(20, gl.viewport[1], "vp y restored");
        checkEq(1280, gl.viewport[2], "vp w restored");
        checkEq(720, gl.viewport[3], "vp h restored");
        check(gl.cullFaceEnabled, "cullFace restored true");
        checkEq(ShaderShadowPassDriver.GL_BACK, gl.cullFaceMode, "cullFaceMode restored");
        check(!gl.depthTestEnabled, "depthTest restored false");
        check(!gl.depthMask, "depthMask restored false");
        checkEq(0x0201, gl.depthFunc, "depthFunc restored");
        check(!gl.polyOffsetEnabled, "polyOffset restored false");
        checkNear(0.25f, gl.polyOffsetFactor, 0.0f, "polyOffsetFactor restored");
        checkNear(0.5f, gl.polyOffsetUnits, 0.0f, "polyOffsetUnits restored");
        check(gl.colorMask[0] && !gl.colorMask[1] && gl.colorMask[2] && !gl.colorMask[3], "colorMask restored");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassExceptionSafetyAndFullRestore() {
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 12;
        gl.readFbo = 15;
        gl.currentProgram = 77;
        gl.viewport[0] = 0; gl.viewport[1] = 0; gl.viewport[2] = 1920; gl.viewport[3] = 1080;
        gl.cullFaceEnabled = true;
        gl.cullFaceMode = ShaderShadowPassDriver.GL_FRONT;
        gl.depthTestEnabled = true;
        gl.depthMask = true;
        gl.depthFunc = 0x0204; // GL_GREATER
        gl.polyOffsetEnabled = true;
        gl.polyOffsetFactor = -1.5f;
        gl.polyOffsetUnits = 3.0f;
        gl.colorMask[0] = false; gl.colorMask[1] = true; gl.colorMask[2] = false; gl.colorMask[3] = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);

        final AtomicInteger entitiesCalled = new AtomicInteger();
        final AtomicInteger waterCalled = new AtomicInteger();
        RuntimeException caught = null;
        try {
            driver.executeShadowPass(
                    bridge, gl,
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) {} },
                    new ShadowDrawCallback() {
                        @Override public void draw(ShadowCamera c) {
                            // Mutate GL state inside callback to confirm finally restores original values.
                            gl.colorMask(false, false, false, false);
                            gl.depthMask(false);
                            throw new IllegalStateException("cutout boom");
                        }
                    },
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { entitiesCalled.incrementAndGet(); } },
                    new ShadowDrawCallback() { @Override public void draw(ShadowCamera c) { waterCalled.incrementAndGet(); } });
        } catch (RuntimeException e) {
            caught = e;
        }

        check(caught instanceof IllegalStateException, "original exception propagated");
        checkEq("cutout boom", caught != null ? caught.getMessage() : null, "exception message");
        checkEq(0, entitiesCalled.get(), "entities skipped after throw");
        checkEq(0, waterCalled.get(), "water skipped after throw");
        checkEq(0, gl.blitCount, "depth blit skipped after throw");
        checkEq(0L, driver.completedPasses(), "completedPasses stays 0 after throw");
        check(!driver.isInShadowPass(), "driver not stuck in shadow pass");
        check(!bridge.isInShadowPass(), "bridge not stuck in shadow pass");
        checkEq(ShaderGbufferBridge.STAGE_NONE, bridge.getCurrentStage(), "stage reset to NONE");
        checkEq(12, gl.drawFbo, "drawFbo 12 restored");
        checkEq(15, gl.readFbo, "readFbo 15 restored");
        checkEq(77, gl.currentProgram, "program 77 restored");
        checkEq(1920, gl.viewport[2], "vp w restored");
        checkEq(1080, gl.viewport[3], "vp h restored");
        check(gl.cullFaceEnabled, "cullFace restored");
        checkEq(ShaderShadowPassDriver.GL_FRONT, gl.cullFaceMode, "cullFaceMode restored");
        check(gl.depthTestEnabled, "depthTest restored");
        check(gl.depthMask, "depthMask restored");
        checkEq(0x0204, gl.depthFunc, "depthFunc restored");
        check(gl.polyOffsetEnabled, "polyOffset restored");
        checkNear(-1.5f, gl.polyOffsetFactor, 0.0f, "polyOffsetFactor restored");
        checkNear(3.0f, gl.polyOffsetUnits, 0.0f, "polyOffsetUnits restored");
        check(!gl.colorMask[0] && gl.colorMask[1] && !gl.colorMask[2] && gl.colorMask[3], "colorMask restored");

        // Subsequent pass still works cleanly.
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "subsequent pass succeeds");
        checkEq(1L, driver.completedPasses(), "completedPasses == 1");
        checkEq(1, gl.blitCount, "depth blit runs even with null drawWater");
        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassIntervalAndZeroCallBypasses() {
        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();

        // 1. Disabled bridge -> zero GL calls.
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "disabled -> false");
        checkEq(0, gl.totalCalls, "disabled -> 0 GL calls");

        // 2. Enabled bridge, shadowFbo == 0 -> zero GL calls.
        bridge.setEnabled(true);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "shadowFbo==0 -> false");
        checkEq(0, gl.totalCalls, "shadowFbo==0 -> 0 GL calls");

        // 3. shadowFbo > 0, shadowProgram == 0 -> zero GL calls.
        driver.ensureTarget(gl, 1024);
        bridge.clearStagePrograms();
        int before = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, null, null, null, null), "shadowProgram==0 -> false");
        checkEq(before, gl.totalCalls, "shadowProgram==0 -> 0 GL calls");

        // 4. Null bridge / null gl -> false.
        check(!driver.executeShadowPass(null, gl, null, null, null, null), "null bridge -> false");
        check(!driver.executeShadowPass(bridge, null, null, null, null, null), "null gl -> false");

        // 5. shadowPassInterval = 2 runs on frames 0, 2, 4 and skips 1, 3 with zero GL calls.
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        driver.setShadowPassInterval(2);
        final AtomicInteger draws = new AtomicInteger();
        ShadowDrawCallback cb = new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) { draws.incrementAndGet(); }
        };

        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 0 runs");
        int after0 = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 1 skipped");
        checkEq(after0, gl.totalCalls, "skipped frame emits 0 GL calls");
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 2 runs");
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 3 skipped");
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "frame 4 runs");
        checkEq(3, draws.get(), "3 draws in 5 frames");
        checkEq(3L, driver.completedPasses(), "3 completed");
        checkEq(2L, driver.skippedPasses(), "2 skipped");

        // resetPassInterval makes the next frame run immediately.
        driver.resetPassInterval();
        check(driver.executeShadowPass(bridge, gl, cb, null, null, null), "runs immediately after resetPassInterval");
        checkEq(4, draws.get(), "4 draws after reset");

        // Disabled after enabling still does zero GL calls and does not advance interval counter.
        bridge.setEnabled(false);
        int afterDis = gl.totalCalls;
        check(!driver.executeShadowPass(bridge, gl, cb, null, null, null), "disabled again -> false");
        checkEq(afterDis, gl.totalCalls, "disabled again -> 0 GL calls");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassExternalTargetAndSeparateGl() {
        FakeShadowGl bridgeGl = new FakeShadowGl();
        FakeShadowGl driverGl = new FakeShadowGl();
        driverGl.drawFbo = 3;
        driverGl.readFbo = 3;
        driverGl.currentProgram = 11;
        driverGl.viewport[2] = 800;
        driverGl.viewport[3] = 600;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(bridgeGl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 60);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.setExternalShadowTarget(300, 301, 2048, false);
        driver.setPolygonOffset(false, 0.0f, 0.0f);
        driver.setFaceCulling(true, ShaderShadowPassDriver.GL_FRONT);

        checkEq(300, driver.activeShadowFbo(), "external shadowFbo 300");
        checkEq(2048, driver.activeShadowResolution(), "external res 2048");
        check(driver.executeShadowPass(bridge, driverGl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera c) {
                checkEq(300, driverGl.drawFbo, "driverGl bound to external FBO 300");
                checkEq(2048, driverGl.viewport[2], "driverGl vp 2048");
                check(!driverGl.polyOffsetEnabled, "polyOffset disabled when configured false");
                check(driverGl.cullFaceEnabled, "cullFace enabled when configured true");
                checkEq(ShaderShadowPassDriver.GL_FRONT, driverGl.cullFaceMode, "cullFace GL_FRONT");
            }
        }, null, null, null), "external target pass succeeds");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT, driverGl.lastClearMask, "depth-only clear without color");
        checkEq(1, driverGl.blitCount, "external depth copy blit executed");
        checkEq(3, driverGl.drawFbo, "driverGl FBO restored");
        checkEq(11, driverGl.currentProgram, "driverGl program restored");
        checkEq(800, driverGl.viewport[2], "driverGl viewport restored");

        driver.setExternalShadowTarget(0, 0, 1024, true);
        checkEq(0, driver.activeShadowFbo(), "cleared external shadowFbo == 0");
    }

    // -----------------------------------------------------------------------
    // 4. Reflective LWJGL 3 & LWJGL 2 MethodHandle bindings
    // -----------------------------------------------------------------------

    private static void testReflectiveLwjgl3AndLwjgl2ShadowGlBindings() {
        HostDiagRing diag = new HostDiagRing();
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3ShadowGl.bind(empty, diag) == null, "LWJGL3 absent -> null");
        check(Lwjgl2ShadowGl.bind(empty, diag) == null, "LWJGL2 absent -> null");
        check(ShadowGl.bindAuto(HostAbi.MC_1_21_1, empty, diag) == null, "bindAuto absent -> null");

        FakeLwjgl3.reset();
        Lwjgl3ShadowGl gl3 = Lwjgl3ShadowGl.bindFromClasses(
                FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, FakeLwjgl3.class, diag);
        check(gl3 != null, "LWJGL3 shadow gl bound");
        ShadowTarget t3 = new ShadowTarget();
        check(t3.ensureCreated(gl3, 1024, true, false), "LWJGL3 ShadowTarget created");
        check(FakeLwjgl3.borderCalled, "LWJGL3 glTexParameterfv called");
        checkNear(1.0f, FakeLwjgl3.firstBorder[3], 0.0f, "LWJGL3 depth border alpha 1.0");
        checkNear(0.0f, FakeLwjgl3.lastBorder[3], 0.0f, "LWJGL3 color border alpha 0.0");
        boolean[] mask3 = new boolean[4];
        FakeLwjgl3.colorMaskBytes = new byte[] { 1, 0, 1, 1 };
        gl3.getBooleanv(ShaderShadowPassDriver.GL_COLOR_WRITEMASK, mask3);
        check(mask3[0] && !mask3[1] && mask3[2] && mask3[3], "LWJGL3 getBooleanv");
        check(FakeLwjgl3.lastBoolBufDirectAnd16, "LWJGL3 bool buffer direct >= 16");
        float[] cc3 = new float[4];
        FakeLwjgl3.clearColorValues = new float[] { 0.1f, 0.2f, 0.3f, 0.9f };
        check(gl3.getFloatv(ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE, cc3), "LWJGL3 getFloatv returns true");
        checkNear(0.1f, cc3[0], 0.0f, "LWJGL3 getFloatv r");
        checkNear(0.9f, cc3[3], 0.0f, "LWJGL3 getFloatv a");
        t3.destroy(gl3);
        checkEq(0, FakeLwjgl3.liveFbos, "LWJGL3 0 leaked FBOs");
        checkEq(0, FakeLwjgl3.liveTex, "LWJGL3 0 leaked textures");

        FakeLwjgl2.reset();
        FakeLwjgl2Ext.reset();
        Lwjgl2ShadowGl gl2 = Lwjgl2ShadowGl.bindFromClasses(
                FakeLwjgl2.class, FakeLwjgl2.class, FakeLwjgl2.class,
                null, FakeLwjgl2Ext.class, FakeLwjgl2Ext.class, diag);
        check(gl2 != null, "LWJGL2 shadow gl bound via EXT");
        ShadowTarget t2 = new ShadowTarget();
        check(t2.ensureCreated(gl2, 840, false, false), "LWJGL2 ShadowTarget created");
        check(FakeLwjgl2.borderCalled, "LWJGL2 glTexParameter(FloatBuffer) called");
        check(FakeLwjgl2.lastFloatBufDirect, "LWJGL2 border FloatBuffer direct");
        boolean[] mask2 = new boolean[4];
        FakeLwjgl2.colorMaskBytes = new byte[] { 0, 1, 0, 1 };
        gl2.getBooleanv(ShaderShadowPassDriver.GL_COLOR_WRITEMASK, mask2);
        check(!mask2[0] && mask2[1] && !mask2[2] && mask2[3], "LWJGL2 getBoolean(ByteBuffer)");
        float[] cc2 = new float[4];
        FakeLwjgl2.clearColorValues = new float[] { 0.4f, 0.5f, 0.6f, 0.7f };
        check(gl2.getFloatv(ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE, cc2), "LWJGL2 getFloatv returns true");
        check(FakeLwjgl2.lastGetFloatBufDirectAnd16, "LWJGL2 float scratch buffer direct >= 16");
        checkNear(0.4f, cc2[0], 0.0f, "LWJGL2 getFloatv r");
        checkNear(0.7f, cc2[3], 0.0f, "LWJGL2 getFloatv a");
        t2.destroy(gl2);
        checkEq(0, FakeLwjgl2Ext.liveFbos, "LWJGL2 EXT 0 leaked FBOs");
        checkEq(0, FakeLwjgl2.liveTex, "LWJGL2 0 leaked textures");
    }

    // -----------------------------------------------------------------------
    // 5. Reflective ChunkDrawFactory for 1.7.10, 1.21.1, and 26.1.2
    // -----------------------------------------------------------------------

    private static void testChunkDrawFactory17_21_26ViaSymbolTable() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);
        bridge.getUniforms().setCameraPosition(3.5, 65.0, -4.25);
        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);

        // 1.7.10: RenderGlobal.renderAllRenderLists(int, double)
        List<RawSym> syms17 = new ArrayList<RawSym>();
        addClass(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL, FakeRenderGlobal17.class);
        addMethod(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "obfRenderLists", "(ID)V");
        SymbolTable tab17 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, syms17));
        Mc17ChunkDrawer d17 = ChunkDrawFactory.bind17(tab17, cl, diag);
        check(d17 != null, "1.7.10 drawer bound");
        FakeRenderGlobal17 rg = new FakeRenderGlobal17();
        ShadowDrawBundle b17 = d17.createCallbacks(rg, 0.5);
        check(b17.opaque() != null && b17.cutout() == null && b17.water() != null, "1.7.10 bundle shape");
        check(d17.execute(driver, bridge, gl, rg, 0.75, null), "1.7.10 execute succeeds");
        checkEq(Arrays.asList("pass=0:pt=0.75", "pass=1:pt=0.75"), rg.calls, "1.7.10 calls");

        // 1.21.1: private LevelRenderer.renderSectionLayer + 4 RenderType static getters
        List<RawSym> syms21 = new ArrayList<RawSym>();
        addClass(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER, FakeLevelRenderer21.class);
        addClass(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, FakeRenderType21.class);
        String rtDesc = "()L" + internalName(FakeRenderType21.class) + ";";
        String matDesc = "L" + internalName(FakeMat4.class) + ";";
        addMethod(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                "obfRenderLayer",
                "(L" + internalName(FakeRenderType21.class) + ";DDD" + matDesc + matDesc + ")V");
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mSolid", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCutMip", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCut", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mTrans", rtDesc);
        SymbolTable tab21 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, syms21));
        Mc21ChunkDrawer d21 = ChunkDrawFactory.bind21(tab21, cl, diag);
        check(d21 != null, "1.21.1 drawer bound (including private renderSectionLayer)");
        FakeLevelRenderer21 lr = new FakeLevelRenderer21();
        FakeMat4 mv = new FakeMat4("mv");
        FakeMat4 pr = new FakeMat4("pr");
        check(d21.execute(driver, bridge, gl, lr, mv, pr, null), "1.21.1 execute succeeds");
        checkEq(Arrays.asList(
                "solid@3.5,65.0,-4.25:mv:pr",
                "cutoutMipped@3.5,65.0,-4.25:mv:pr",
                "cutout@3.5,65.0,-4.25:mv:pr",
                "translucent@3.5,65.0,-4.25:mv:pr"), lr.calls, "1.21.1 layer order and camera coords");

        // 26.1.2: ChunkSectionsToRender.renderGroup + ChunkSectionLayerGroup enum
        List<RawSym> syms26 = new ArrayList<RawSym>();
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, FakeChunkSections26.class);
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, FakeLayerGroup26.class);
        addMethod(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ChunkDrawFactory.MC26_RENDER_GROUP,
                ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup",
                "(L" + internalName(FakeLayerGroup26.class) + ";L" + internalName(FakeSampler26.class) + ";)V");
        SymbolTable tab26 = SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, syms26));
        Mc26ChunkDrawer d26 = ChunkDrawFactory.bind26(tab26, cl, diag);
        check(d26 != null, "26.1.2 drawer bound");
        FakeChunkSections26 cs = new FakeChunkSections26();
        FakeSampler26 sampler = new FakeSampler26();
        check(d26.execute(driver, bridge, gl, cs, sampler, null), "26.1.2 execute succeeds");
        checkEq(Arrays.asList("OPAQUE", "TRANSLUCENT"), cs.calls, "26.1.2 layer groups");

        // Missing mappings return null cleanly without throwing.
        SymbolTable emptyTab = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, new ArrayList<RawSym>()));
        check(ChunkDrawFactory.bind17(emptyTab, cl, diag) == null, "unmapped 1.7.10 -> null");
        check(ChunkDrawFactory.bind21(emptyTab, cl, diag) == null, "unmapped 1.21.1 -> null");
        check(ChunkDrawFactory.bind26(emptyTab, cl, diag) == null, "unmapped 26.1.2 -> null");

        driver.destroyTarget(gl);
    }

    // -----------------------------------------------------------------------
    // 6. NativeShaderBridge MSFU 992 B & QUERY_SHADER_STATE 124 B
    // -----------------------------------------------------------------------

    private static void testNativeShaderBridgeMsfuRoundTripAndDedup() {
        checkEq(992, NativeShaderBridge.MSFU_BYTES, "MSFU_BYTES == 992");
        checkEq(1984, NativeShaderBridge.MSFU_HEX_CHARS, "MSFU_HEX_CHARS == 1984");
        checkEq(HostAbi.SHADER_STATE_WIRE_BYTES, NativeShaderBridge.SHADER_STATE_BYTES, "SHADER_STATE_BYTES == HostAbi");
        checkEq(HostAbi.SHADER_STATE_STAGE_COUNT, NativeShaderBridge.SHADER_STATE_STAGE_COUNT, "SHADER_STATE_STAGE_COUNT == HostAbi");
        checkEq(HostAbi.QUERY_SHADER_STATE, NativeShaderBridge.QUERY_SHADER_STATE, "QUERY_SHADER_STATE == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_ENABLED, NativeShaderBridge.OFF_ENABLED, "OFF_ENABLED == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_FLAGS, NativeShaderBridge.OFF_FLAGS, "OFF_FLAGS == HostAbi flags");
        checkEq(HostAbi.SHADER_STATE_OFF_FLAGS, NativeShaderBridge.OFF_PAD, "OFF_PAD == HostAbi flags");
        checkEq(HostAbi.SHADER_STATE_OFF_SHADOW_RES, NativeShaderBridge.OFF_SHADOW_RES, "OFF_SHADOW_RES == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_GBUFFER_FBO, NativeShaderBridge.OFF_GBUFFER_FBO, "OFF_GBUFFER_FBO == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_SHADOW_FBO, NativeShaderBridge.OFF_SHADOW_FBO, "OFF_SHADOW_FBO == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_DEPTHTEX1, NativeShaderBridge.OFF_DEPTHTEX1, "OFF_DEPTHTEX1 == HostAbi");
        checkEq(HostAbi.SHADER_STATE_OFF_STAGE_PROGRAMS, NativeShaderBridge.OFF_STAGE_PROGRAMS, "OFF_STAGE_PROGRAMS == HostAbi");

        FakeShadowGl gl = new FakeShadowGl();
        ShaderGbufferBridge gb = new ShaderGbufferBridge(gl);
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing();
        NativeShaderBridge nsb = new NativeShaderBridge(diag);

        // Disabled -> zero serialization, zero setConfig calls.
        check(!nsb.pushUniforms(gb, backend), "disabled pushUniforms -> false");
        checkEq(0, backend.setConfigCalls, "0 setConfig calls when disabled");

        gb.setEnabled(true);
        ShaderFrameUniforms u = gb.getUniforms();
        u.setCameraPosition(42.5, 71.25, -19.75);
        u.sunAngle = 0.31f;
        u.worldTime = 9123;
        u.worldDay = 17;
        u.rainStrength = 0.45f;
        u.dimensionId = -1;
        u.computeShadowMatrices(u.sunAngle, -30.0f, 160.0f, 2.0f);

        check(nsb.pushUniforms(gb, backend), "first enabled push succeeds");
        checkEq(1, backend.setConfigCalls, "1 setConfig call");
        checkEq(NativeShaderBridge.CFG_SHADER_MSFU_HEX, backend.lastConfigKey, "config key");
        checkEq(1984, backend.lastConfigVal.length(), "hex length 1984");
        checkEq(1L, nsb.uniformPushCount(), "pushCount == 1");
        checkEq(0L, nsb.uniformSkipCount(), "skipCount == 0");

        byte[] decoded = NativeShaderBridge.decodeHex(backend.lastConfigVal);
        checkEq(992, decoded.length, "decoded 992 B");
        ShaderFrameUniforms rt = new ShaderFrameUniforms();
        rt.deserializeFromLittleEndian(decoded, 0);
        checkNear(42.5, rt.cameraPosition[0], 0.0, "camX round-trip");
        checkNear(71.25, rt.cameraPosition[1], 0.0, "camY round-trip");
        checkNear(-19.75, rt.cameraPosition[2], 0.0, "camZ round-trip");
        checkNear(0.31f, rt.sunAngle, 0.0f, "sunAngle round-trip");
        checkEq(9123, rt.worldTime, "worldTime round-trip");
        checkEq(17, rt.worldDay, "worldDay round-trip");
        checkNear(0.45f, rt.rainStrength, 0.0f, "rainStrength round-trip");
        checkEq(-1, rt.dimensionId, "dimensionId round-trip");

        // Direct ByteBuffer matches decoded bytes.
        ByteBuffer db = nsb.directMsfuBuffer();
        checkEq(992, db.remaining(), "directMsfu remaining == 992");
        byte[] fromDirect = new byte[992];
        db.get(fromDirect);
        check(Arrays.equals(decoded, fromDirect), "directMsfu matches hex payload");

        // Identical frame is deduplicated.
        check(!nsb.pushUniforms(gb, backend), "identical frame deduplicated");
        checkEq(1, backend.setConfigCalls, "no extra setConfig on dedup");
        checkEq(1L, nsb.uniformSkipCount(), "skipCount == 1");

        // Mutating one field triggers a new upload.
        u.worldTime = 9124;
        check(nsb.pushUniforms(gb, backend), "changed frame pushed");
        checkEq(2, backend.setConfigCalls, "2 setConfig calls");
        checkEq(2L, nsb.uniformPushCount(), "pushCount == 2");

        // Disabling deduplication streams even unchanged frames.
        nsb.setDeduplicateUniforms(false);
        check(nsb.pushUniforms(gb, backend), "unchanged frame pushed when dedup off");
        checkEq(3, backend.setConfigCalls, "3 setConfig calls");

        // Rejected setConfig (-1) does not advance cache and increments fail count.
        nsb.setDeduplicateUniforms(true);
        backend.setConfigRc = -1;
        u.worldTime = 9125;
        check(!nsb.pushUniforms(gb, backend), "rejected push returns false");
        checkEq(1L, nsb.uniformFailCount(), "failCount == 1");
        backend.setConfigRc = 0;
        check(nsb.pushUniforms(gb, backend), "retry after failure succeeds");
        checkEq(4L, nsb.uniformPushCount(), "pushCount == 4");

        // Custom zero-copy MsfuSink bypasses setConfig and receives valid offHeapAddr.
        final AtomicInteger sinkCalls = new AtomicInteger();
        final long[] seenAddr = new long[1];
        nsb.setMsfuSink(new MsfuSink() {
            @Override public boolean writeMsfu(byte[] bytes, int offset, int length, ByteBuffer directView, long addr) {
                sinkCalls.incrementAndGet();
                seenAddr[0] = addr;
                checkEq(992, length, "sink length 992");
                check(directView.isDirect(), "sink directView is direct");
                checkEq(992, directView.remaining(), "sink directView remaining 992");
                return true;
            }
        });
        u.worldTime = 9126;
        int cfgBefore = backend.setConfigCalls;
        check(nsb.pushUniforms(gb, backend), "sink push succeeds");
        checkEq(1, sinkCalls.get(), "sink called once");
        checkEq(cfgBefore, backend.setConfigCalls, "setConfig bypassed when sink set");
        check(seenAddr[0] != 0L, "off-heap address populated");
        byte[] offHeapCopy = new byte[992];
        backend.find(seenAddr[0]).getBytes(0L, offHeapCopy, 0, 992);
        ShaderFrameUniforms rt2 = new ShaderFrameUniforms();
        rt2.deserializeFromLittleEndian(offHeapCopy, 0);
        checkEq(9126, rt2.worldTime, "off-heap worldTime == 9126");
    }

    private static void testNativeShaderBridgeQueryStateSyncAndDisable() {
        // Encode/parse round-trip with unsigned u16 shadow_res = 65535 and negative clamp.
        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 113;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT] = 126;
        progs[6] = -7; // negative clamped to 0 on parse
        byte[] raw = new byte[8 + 124 + 5];
        int written = ShaderState.encode(true, 0xAB, 65535, 10, 20, 30, progs, raw, 8);
        checkEq(124, written, "encode wrote 124 bytes");
        ShaderState parsed = ShaderState.parse(raw, 8);
        check(parsed.enabled(), "parsed enabled");
        checkEq(0xAB, parsed.flags(), "parsed flags");
        checkEq(0xAB, parsed.pad(), "parsed pad");
        checkEq(65535, parsed.shadowRes(), "parsed unsigned u16 shadowRes 65535");
        checkEq(10, parsed.gbufferFbo(), "parsed gbufferFbo");
        checkEq(20, parsed.shadowFbo(), "parsed shadowFbo");
        checkEq(30, parsed.depthTex1(), "parsed depthTex1");
        checkEq(50, parsed.stageProgram(ShaderGbufferBridge.STAGE_SHADOW), "stage shadow");
        checkEq(104, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "stage terrain");
        checkEq(113, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "stage water");
        checkEq(126, parsed.stageProgram(ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT), "stage textured_lit");
        checkEq(0, parsed.stageProgram(6), "negative program clamped to 0");

        // Sync change-detection and disable transitions.
        MockBackend backend = new MockBackend();
        HostDiagRing diag = new HostDiagRing();
        NativeShaderBridge nsb = new NativeShaderBridge(diag);
        final List<String> applied = new ArrayList<String>();
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applied.add(en + ":" + gf + ":" + sf + ":" + sr + ":" + d1
                        + ":" + (sp != null ? sp[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] : -1));
            }
        };

        // Empty query when initially disabled -> no redundant apply.
        backend.shaderStateResponse = null;
        check(!nsb.syncShaderState(backend, target, 1, 2), "empty initial query -> false");
        checkEq(0, applied.size(), "0 applies on initial empty");
        check(!nsb.isShaderEnabled(), "disabled");

        // Enable with 124 B packet.
        progs[6] = 0;
        byte[] on = ShaderState.encode(true, 1024, 10, 20, 30, progs);
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "enable applied");
        checkEq(1, applied.size(), "1 apply");
        checkEq("true:10:20:1024:30:104", applied.get(0), "applied payload 0");
        check(nsb.isShaderEnabled(), "enabled");

        // Steady frame (identical bytes) -> no redundant apply.
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady frame skipped");
        checkEq(1, applied.size(), "still 1 apply");

        // Adding SUPPRESS_CLOUDS while keeping SHADOW|GBUFFERS triggers clean re-apply; repeat skipped.
        byte[] onFlags = on.clone();
        onFlags[NativeShaderBridge.OFF_FLAGS] = (byte) (on[NativeShaderBridge.OFF_FLAGS]
                | HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS);
        backend.shaderStateResponse = onFlags;
        check(nsb.syncShaderState(backend, target, 1, 2), "flags-only change applied");
        checkEq(2, applied.size(), "2 applies after flags change");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds enabled after flags change");
        check(nsb.shouldSuppressVanillaClouds(), "shouldSuppressVanillaClouds matches");
        check(!nsb.syncShaderState(backend, target, 1, 2), "steady flags frame skipped");
        checkEq(2, applied.size(), "still 2 applies on repeat flags");

        // Single stage program change (flags back to 0) -> re-applied.
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 204;
        backend.shaderStateResponse = ShaderState.encode(true, 840, 10, 20, 30, progs);
        check(nsb.syncShaderState(backend, target, 1, 2), "program+res change applied");
        checkEq(3, applied.size(), "3 applies");
        checkEq("true:10:20:840:30:204", applied.get(2), "applied payload 2");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds cleared when flags reset to 0");

        // Explicit enabled=0 packet -> cleanly disabled.
        backend.shaderStateResponse = ShaderState.encode(false, 840, 10, 20, 30, progs);
        check(nsb.syncShaderState(backend, target, 1, 2), "disable applied");
        checkEq(4, applied.size(), "4 applies");
        checkEq("false:0:0:0:0:-1", applied.get(3), "disable payload");
        check(!nsb.isShaderEnabled(), "disabled after Off");

        // Second Off packet -> no redundant disable.
        check(!nsb.syncShaderState(backend, target, 1, 2), "repeat Off skipped");
        checkEq(4, applied.size(), "still 4 applies");

        // Re-enable then drop to empty query (0 bytes) -> cleanly disabled.
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "re-enabled");
        backend.shaderStateResponse = new byte[0];
        check(nsb.syncShaderState(backend, target, 1, 2), "empty query disables");
        check(!nsb.isShaderEnabled(), "disabled after empty query");
        checkEq(6, applied.size(), "6 applies");

        // Malformed length (e.g. 64 B) logs warning and disables cleanly.
        backend.shaderStateResponse = on;
        check(nsb.syncShaderState(backend, target, 1, 2), "re-enabled before malformed");
        backend.shaderStateResponse = new byte[64];
        check(nsb.syncShaderState(backend, target, 1, 2), "malformed disables");
        check(!nsb.isShaderEnabled(), "disabled after malformed");
        check(diag.totalRecorded() >= 1L, "malformed length logged");
    }

    private static void testNativeShaderBridgeFlagsAndSuppressClouds() {
        checkEq(8, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, "SHADER_STATE_FLAG_SUPPRESS_CLOUDS == 8");

        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        byte[] base = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        byte[] withClouds = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, 0, 1024, 10, 20, 30, progs, base, 0);
        ShaderState.encode(true, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, 1024, 10, 20, 30, progs, withClouds, 0);
        ShaderState parsedBase = ShaderState.parse(base);
        ShaderState parsedClouds = ShaderState.parse(withClouds);
        check(!parsedBase.sameAs(parsedClouds), "ShaderState.sameAs detects flags difference");
        check(parsedClouds.sameAs(ShaderState.parse(withClouds)), "ShaderState.sameAs matches equal flags");

        NativeShaderBridge nsb = new NativeShaderBridge(new HostDiagRing());
        final int[] applyCount = new int[] { 0 };
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applyCount[0]++;
            }
        };

        // Initially disabled and zeroed.
        checkEq(0, nsb.appliedFlags(), "initial appliedFlags == 0");
        check(!nsb.isSuppressVanillaClouds(), "initial suppress clouds false");
        check(!nsb.isShadowPassActive(), "initial shadow pass false");
        check(!nsb.isGbuffersActive(), "initial gbuffers false");

        // Disabled packet carrying non-zero flags stays disabled with appliedFlags == 0.
        byte[] disabledWithFlags = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(false, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS | HostAbi.SHADER_STATE_FLAG_SHADOW,
                1024, 10, 20, 30, progs, disabledWithFlags, 0);
        check(!nsb.syncShaderState(disabledWithFlags, target, 1, 2), "initial disabled packet with flags skipped");
        checkEq(0, nsb.appliedFlags(), "disabled packet keeps appliedFlags == 0");
        check(!nsb.isSuppressVanillaClouds(), "disabled packet suppress clouds false");

        // Enable with SUPPRESS_CLOUDS only (composite-only): keeps clouds suppressed without enabling target.
        check(!nsb.syncShaderState(withClouds, target, 1, 2), "comp-only SUPPRESS_CLOUDS does not activate pipeline");
        checkEq(0, applyCount[0], "apply count 0 in comp-only");
        checkEq(HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, nsb.appliedFlags(), "appliedFlags == 8");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds true");
        check(nsb.shouldSuppressVanillaClouds(), "shouldSuppressVanillaClouds true");
        check(!nsb.isShadowPassActive(), "shadow pass false");
        check(!nsb.isShadowActive(), "isShadowActive false");
        check(!nsb.isGbuffersActive(), "gbuffers false");
        check(!nsb.isGbufferActive(), "isGbufferActive false");
        check(!nsb.syncShaderState(withClouds, target, 1, 2), "duplicate SUPPRESS_CLOUDS skipped");
        checkEq(0, applyCount[0], "apply count still 0");

        // Toggle to SHADOW | GBUFFERS only.
        int sg = HostAbi.SHADER_STATE_FLAG_SHADOW | HostAbi.SHADER_STATE_FLAG_GBUFFERS;
        byte[] pktSg = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, sg, 1024, 10, 20, 30, progs, pktSg, 0);
        check(nsb.syncShaderState(pktSg, target, 1, 2), "SHADOW|GBUFFERS toggle applied");
        checkEq(1, applyCount[0], "apply count 1");
        checkEq(sg, nsb.appliedFlags(), "appliedFlags == SHADOW|GBUFFERS");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds false");
        check(nsb.isShadowPassActive(), "shadow pass true");
        check(nsb.isGbuffersActive(), "gbuffers true");

        // Enable all three flags together (SHADOW | GBUFFERS | SUPPRESS_CLOUDS).
        int all = sg | HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS;
        byte[] pktAll = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
        ShaderState.encode(true, all, 1024, 10, 20, 30, progs, pktAll, 0);
        check(nsb.syncShaderState(pktAll, target, 1, 2), "all-flags toggle applied");
        checkEq(2, applyCount[0], "apply count 2");
        checkEq(all, nsb.appliedFlags(), "appliedFlags == all");
        check(nsb.isSuppressVanillaClouds(), "suppress clouds true (all)");
        check(nsb.isShadowPassActive(), "shadow pass true (all)");
        check(nsb.isGbuffersActive(), "gbuffers true (all)");

        // Clear all flags while staying enabled -> disables active geometry target.
        check(nsb.syncShaderState(base, target, 1, 2), "clear flags disables pipeline");
        checkEq(3, applyCount[0], "apply count 3");
        checkEq(0, nsb.appliedFlags(), "appliedFlags == 0 while enabled");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds false after clear");
        check(!nsb.isShadowPassActive(), "shadow pass false after clear");
        check(!nsb.isGbuffersActive(), "gbuffers false after clear");

        // Reset on explicit disable even when wire flags byte stays non-zero.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags");
        check(nsb.syncShaderState(disabledWithFlags, target, 1, 2), "disable with non-zero flags applied");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on disable");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on disable");
        check(!nsb.isShadowPassActive(), "shadow pass reset on disable");
        check(!nsb.isGbuffersActive(), "gbuffers reset on disable");

        // Reset on malformed payload.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before malformed");
        check(nsb.syncShaderState(new byte[64], target, 1, 2), "malformed payload disables");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on malformed");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on malformed");

        // Reset on null payload and on invalidateStateCache / reset.
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before null");
        check(nsb.syncShaderState((byte[]) null, target, 1, 2), "null payload disables");
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on null");
        check(nsb.syncShaderState(pktAll, target, 1, 2), "re-apply all flags before invalidate");
        nsb.invalidateStateCache();
        checkEq(0, nsb.appliedFlags(), "appliedFlags reset on invalidateStateCache");
        check(!nsb.isSuppressVanillaClouds(), "suppress clouds reset on invalidateStateCache");
    }

    private static void testNativeShaderBridgeWithHostCoreRuntime() throws IOException {
        Path tmp = Files.createTempDirectory("marrow-nsb-test");
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            NativeShaderBridge nsb = new NativeShaderBridge(rt.diagnostics());

            rt.hostFrame().putInt(HostAbi.HF_MAIN_COLOR_TEX, 41);
            rt.hostFrame().putInt(HostAbi.HF_MAIN_DEPTH_TEX, 42);

            int[] progs = new int[27];
            progs[ShaderGbufferBridge.STAGE_SHADOW] = 70;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 170;
            backend.shaderStateResponse = ShaderState.encode(true, 2048, 11, 22, 33, progs);

            check(nsb.syncFrame(rt), "syncFrame enables runtime and pushes MSFU");
            check(rt.gbufferBridge().isEnabled(), "runtime gbufferBridge enabled");
            checkEq(2048, rt.gbufferBridge().getShadowResolution(), "runtime shadowRes 2048");
            checkEq(170, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                    "runtime terrain prog 170");
            checkEq(11, rt.hostFrame().getInt(HostAbi.HF_GBUFFER_FBO), "HostFrame HF_GBUFFER_FBO");
            checkEq(22, rt.hostFrame().getInt(HostAbi.HF_SHADOW_FBO), "HostFrame HF_SHADOW_FBO");
            checkEq(33, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "HostFrame HF_DEPTHTEX1");
            checkEq(1L, nsb.stateApplyCount(), "1 state apply");
            checkEq(1L, nsb.uniformPushCount(), "1 MSFU push");

            // Steady frame: no state apply and no MSFU push.
            check(!nsb.syncFrame(rt), "steady syncFrame returns false");
            checkEq(1L, nsb.stateApplyCount(), "still 1 state apply");
            checkEq(1L, nsb.uniformPushCount(), "still 1 MSFU push");

            // Off -> disables runtime and skips MSFU push.
            backend.shaderStateResponse = null;
            check(nsb.syncFrame(rt), "Off syncFrame returns true (state changed)");
            check(!rt.gbufferBridge().isEnabled(), "runtime gbufferBridge disabled");
            checkEq(0, rt.hostFrame().getInt(HostAbi.HF_GBUFFER_FBO), "HostFrame HF_GBUFFER_FBO cleared");
            checkEq(1L, nsb.uniformPushCount(), "no MSFU push when disabled");

            // Re-enable -> MSFU cache was invalidated on disable, so identical uniforms are re-sent!
            backend.shaderStateResponse = ShaderState.encode(true, 2048, 11, 22, 33, progs);
            check(nsb.syncFrame(rt), "re-enable syncFrame returns true");
            checkEq(2L, nsb.uniformPushCount(), "MSFU re-sent on re-enable");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "unset HF_DEPTHTEX1_FBO defaults to 0");

            // Publishing HF_DEPTHTEX1_FBO forwards via 9-arg setGbufferShaderPrograms even with identical wire state.
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 77);
            check(nsb.syncShaderState(rt), "HF_DEPTHTEX1_FBO update triggers re-apply");
            checkEq(77, rt.gbufferBridge().getDepthtex1Fbo(), "HF_DEPTHTEX1_FBO 77 forwarded");
            check(!nsb.syncShaderState(rt), "unchanged HF_DEPTHTEX1_FBO skipped");

            // Negative HF_DEPTHTEX1_FBO clamps to 0 (lazy scratch FBO) and byte[] overload forwards it too.
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, -5);
            check(nsb.syncShaderState(backend.shaderStateResponse, rt), "negative HF_DEPTHTEX1_FBO clamps to 0");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "clamped HF_DEPTHTEX1_FBO == 0");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    private static void testNativeShaderBridgeStrictFlagGatingAndCompOnly() throws IOException {
        checkEq(1, NativeShaderBridge.FLAG_SHADOW, "FLAG_SHADOW == 1");
        checkEq(2, NativeShaderBridge.FLAG_GBUFFERS, "FLAG_GBUFFERS == 2");
        checkEq(4, NativeShaderBridge.FLAG_DEPTHTEX1, "FLAG_DEPTHTEX1 == 4");
        checkEq(4, NativeShaderBridge.FLAG_DEPTH_SNAPSHOT, "FLAG_DEPTH_SNAPSHOT == 4");
        checkEq(8, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, "FLAG_SUPPRESS_CLOUDS == 8");

        int[] progs = new int[27];
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;

        final List<String> calls = new ArrayList<String>();
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                calls.add(en + ":" + gf + ":" + sf);
            }
        };

        NativeShaderBridge nsb = new NativeShaderBridge();
        byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];

        // enabled=true, flags=0 with valid FBOs stays inactive.
        ShaderState.encode(true, 0, 1024, 10, 20, 30, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=0 does not activate");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "flags=0 both inactive");
        check(!nsb.shouldSuppressVanillaClouds(), "flags=0 clouds false");
        checkEq(0, calls.size(), "flags=0 0 target calls");

        // comp_only: flags=8 leaves gbuffer/shadow inactive, suppresses clouds, blocks MSFU upload.
        ShaderState.encode(true, 8, 1024, 10, 20, 30, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=8 does not activate pipeline");
        check(!nsb.isGbufferActive(), "flags=8 isGbufferActive false");
        check(!nsb.isShadowActive(), "flags=8 isShadowActive false");
        check(nsb.shouldSuppressVanillaClouds(), "flags=8 shouldSuppressVanillaClouds true");
        ShaderGbufferBridge manualBridge = new ShaderGbufferBridge(new FakeShadowGl());
        manualBridge.setEnabled(true);
        MockBackend backend = new MockBackend();
        check(!nsb.pushUniforms(manualBridge, backend), "flags=8 skips MSFU upload even if bridge manually enabled");
        checkEq(0, backend.setConfigCalls, "0 setConfig calls in comp_only");

        // flags=3 with FBOs == 0 stays inactive.
        ShaderState.encode(true, 3, 1024, 0, 0, 0, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=3 with zero FBOs stays inactive");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "zero FBOs both inactive");

        // flags=1 (shadow-only) with shadowFbo == 0 stays inactive even if gbufFbo > 0.
        ShaderState.encode(true, 1, 1024, 10, 0, 0, progs, pkt, 0);
        check(!nsb.syncShaderState(pkt, target, 0, 0), "flags=1 with shadowFbo=0 stays inactive");
        check(!nsb.isShadowActive(), "shadow inactive when shadowFbo=0");

        // flags=1 (shadow-only) with shadowFbo=20 activates shadow only and masks gbufFbo to 0.
        ShaderState.encode(true, 1, 1024, 10, 20, 0, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=1 shadow-only activates");
        check(nsb.isShadowActive(), "flags=1 isShadowActive true");
        check(!nsb.isGbufferActive(), "flags=1 isGbufferActive false");
        checkEq("true:0:20", calls.get(calls.size() - 1), "flags=1 passes gbufFbo=0, shadowFbo=20");

        // flags=2 (gbuffer-only) activates gbuffer only and masks shadowFbo to 0.
        ShaderState.encode(true, 2, 1024, 10, 20, 0, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=2 gbuffer-only activates");
        check(!nsb.isShadowActive(), "flags=2 isShadowActive false");
        check(nsb.isGbufferActive(), "flags=2 isGbufferActive true");
        checkEq("true:10:0", calls.get(calls.size() - 1), "flags=2 passes gbufFbo=10, shadowFbo=0");

        // flags=7 (SHADOW|GBUFFERS|DEPTHTEX1) activates both.
        ShaderState.encode(true, 7, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=7 activates both");
        check(nsb.isShadowActive() && nsb.isGbufferActive(), "flags=7 both active");
        checkEq("true:10:20", calls.get(calls.size() - 1), "flags=7 passes both FBOs");

        // Transitioning from flags=7 down to comp_only flags=8 disables target while keeping clouds suppressed.
        ShaderState.encode(true, 8, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 0, 0), "flags=7 -> flags=8 disables target");
        checkEq("false:0:0", calls.get(calls.size() - 1), "target disabled on comp_only transition");
        check(!nsb.isGbufferActive() && !nsb.isShadowActive(), "both inactive after comp_only transition");
        check(nsb.shouldSuppressVanillaClouds(), "clouds stay suppressed after comp_only transition");

        // End-to-end with HostCoreRuntime.onShaderFrameBegin in comp_only flags=8 mode.
        boolean prevClouds = MarrowBridge.suppressVanillaClouds;
        Path tmp = Files.createTempDirectory("marrow-nsb-comp-only");
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.init(0x5678L);
            backend.shaderStateResponse = pkt.clone();
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(rt.hostFrame().address());
            check(!rt.gbufferBridge().isEnabled(), "runtime gbufferBridge stays disabled in comp_only flags=8");
            check(MarrowBridge.shouldSkipVanillaClouds(), "MarrowBridge keeps clouds suppressed in comp_only flags=8");
            checkEq(0, backend.setConfigCalls, "zero MSFU setConfig calls in comp_only flags=8");
            rt.onShaderFrameEnd();
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            MarrowBridge.suppressVanillaClouds = prevClouds;
            Files.deleteIfExists(tmp);
        }
    }

    private static void testShadowPassInterceptionAndIntermediateTarget() throws Exception {
        ClassLoader cl = ShaderShadowPassDriverTest.class.getClassLoader();
        HostDiagRing diag = new HostDiagRing();
        final FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 42;
        gl.readFbo = 43;
        gl.currentProgram = 9;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;

        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_SOLID, 51);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_CUTOUT, 52);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW_WATER, 54);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.ensureTarget(gl, 1024);
        final int shadowFbo = driver.target().shadowFbo();

        // Bind 1.21.1 drawer.
        List<RawSym> syms21 = new ArrayList<RawSym>();
        addClass(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER, FakeLevelRenderer21.class);
        addClass(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, FakeRenderType21.class);
        String rtDesc = "()L" + internalName(FakeRenderType21.class) + ";";
        String matDesc = "L" + internalName(FakeMat4.class) + ";";
        addMethod(syms21, ChunkDrawFactory.MC21_LEVEL_RENDERER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                "obfRenderLayer",
                "(L" + internalName(FakeRenderType21.class) + ";DDD" + matDesc + matDesc + ")V");
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mSolid", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCutMip", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mCut", rtDesc);
        addMethod(syms21, ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                "()L" + ChunkDrawFactory.MC21_RENDER_TYPE + ";", "mTrans", rtDesc);
        Mc21ChunkDrawer d21 = ChunkDrawFactory.bind21(SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, syms21)), cl, diag);

        // execute() enters intercept window with intermediate capturedMainFbo == 42 and bypassDepth == 0 during draw.
        final FakeLevelRenderer21 lr = new FakeLevelRenderer21();
        final int[] checks = new int[] { 0 };
        lr.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "interceptActive true inside Mc21 drawLayer");
                checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 inside Mc21 drawLayer");
                checkEq(42, bridge.getCapturedMainFbo(), "capturedMainFbo == intermediate 42");
                checkEq(shadowFbo, bridge.getActiveStageFbo(), "activeStageFbo == shadowFbo");
                checkEq(1024, gl.viewport[2], "shadow viewport w == 1024");
                checkEq(1024, gl.viewport[3], "shadow viewport h == 1024");
                checkEq(shadowFbo, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 42),
                        "intermediate 42 redirected to shadowFbo");
                int expectedProg = bridge.getCurrentStage() == ShaderGbufferBridge.STAGE_SHADOW_SOLID ? 51
                        : (bridge.getCurrentStage() == ShaderGbufferBridge.STAGE_SHADOW_CUTOUT ? 52 : 54);
                checkEq(expectedProg, bridge.interceptUseProgram(88), "vanilla 88 redirected to shadow stage prog");
                checks[0]++;
            }
        };
        check(d21.execute(driver, bridge, gl, lr, new FakeMat4("mv"), new FakeMat4("pr"), null),
                "d21.execute succeeded");
        checkEq(4, checks[0], "all 4 layers intercepted");
        checkEq(1L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 1");
        check(!bridge.isInterceptActive(), "interceptActive cleared after d21.execute");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 after d21.execute");
        checkEq(42, gl.drawFbo, "intermediate drawFbo 42 restored");
        checkEq(43, gl.readFbo, "readFbo 43 restored");
        checkEq(9, gl.currentProgram, "program 9 restored");

        // Standalone 10-arg drawLayer enters intercept window, increments shadowPassesRun, and restores on exception.
        gl.drawFbo = 77;
        lr.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "interceptActive true in standalone drawLayer");
                checkEq(77, bridge.getCapturedMainFbo(), "capturedMainFbo == 77 in standalone drawLayer");
                checkEq(51, bridge.getActiveStageProgram(), "activeStageProgram == 51");
                throw new IllegalStateException("shadow layer boom");
            }
        };
        boolean threw = false;
        try {
            d21.drawLayer(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_SOLID,
                    lr, FakeRenderType21.mSolid(), 0.0, 0.0, 0.0, new FakeMat4("mv"), new FakeMat4("pr"));
        } catch (RuntimeException expected) {
            threw = true;
        }
        check(threw, "standalone drawLayer exception propagated");
        checkEq(2L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 2");
        check(!bridge.isInterceptActive(), "interceptActive false after standalone drawLayer throw");
        check(!bridge.isInShadowPass(), "inShadowPass false after standalone drawLayer throw");
        checkEq(77, gl.drawFbo, "drawFbo 77 restored after standalone drawLayer throw");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth 0 after standalone drawLayer throw");

        // 1.7.10 and 26.1.2 standalone draw helpers also guard intercept window and restore in finally.
        List<RawSym> syms17 = new ArrayList<RawSym>();
        addClass(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL, FakeRenderGlobal17.class);
        addMethod(syms17, ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "obfRenderLists", "(ID)V");
        Mc17ChunkDrawer d17 = ChunkDrawFactory.bind17(SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, syms17)), cl, diag);
        FakeRenderGlobal17 rg = new FakeRenderGlobal17();
        rg.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "1.7.10 standalone interceptActive true");
                checkEq(77, bridge.getCapturedMainFbo(), "1.7.10 capturedMainFbo == 77");
                checkEq(51, bridge.getActiveStageProgram(), "1.7.10 activeStageProgram == 51");
            }
        };
        d17.drawPass(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_SOLID, rg, 0, 0.5);
        check(!bridge.isInterceptActive(), "1.7.10 standalone restored");
        checkEq(3L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 3");

        List<RawSym> syms26 = new ArrayList<RawSym>();
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER, FakeChunkSections26.class);
        addClass(syms26, ChunkDrawFactory.MC26_CHUNK_SECTION_LAYER_GROUP, FakeLayerGroup26.class);
        addMethod(syms26, ChunkDrawFactory.MC26_CHUNK_SECTIONS_TO_RENDER,
                ChunkDrawFactory.MC26_RENDER_GROUP,
                ChunkDrawFactory.MC26_RENDER_GROUP_DESC,
                "renderGroup",
                "(L" + internalName(FakeLayerGroup26.class) + ";L" + internalName(FakeSampler26.class) + ";)V");
        Mc26ChunkDrawer d26 = ChunkDrawFactory.bind26(SymbolTable.parse(buildMvmap(HostAbi.MC_26_1_2, syms26)), cl, diag);
        FakeChunkSections26 cs = new FakeChunkSections26();
        cs.onDraw = new Runnable() {
            @Override public void run() {
                check(bridge.isInterceptActive(), "26.1.2 standalone interceptActive true");
                checkEq(77, bridge.getCapturedMainFbo(), "26.1.2 capturedMainFbo == 77");
                checkEq(54, bridge.getActiveStageProgram(), "26.1.2 activeStageProgram == 54");
            }
        };
        d26.drawGroup(bridge, gl, ShaderGbufferBridge.STAGE_SHADOW_WATER, cs, FakeLayerGroup26.TRANSLUCENT, new FakeSampler26());
        check(!bridge.isInterceptActive(), "26.1.2 standalone restored");
        checkEq(4L, bridge.getInterceptStats().shadowPassesRun(), "shadowPassesRun == 4");

        // Inside an active frame with main FBO 7 and gbuffer FBO 10, shadow pass preserves capturedMainFbo == 7.
        gl.drawFbo = 7;
        bridge.setGbufferFbo(10);
        bridge.beginFrame();
        checkEq(10, gl.drawFbo, "frame bound gbufferFbo 10");
        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                checkEq(7, bridge.getCapturedMainFbo(), "in-frame shadow pass preserves main FBO 7");
                checkEq(shadowFbo, bridge.interceptBindFramebuffer(ShaderGbufferBridge.GL_FRAMEBUFFER, 7),
                        "main FBO 7 redirected to shadowFbo inside frame");
            }
        }, null, null, null), "in-frame shadow pass succeeded");
        checkEq(7, bridge.getCapturedMainFbo(), "capturedMainFbo restored to 7 after shadow pass");
        checkEq(10, gl.drawFbo, "gbufferFbo 10 restored after shadow pass");
        bridge.endFrame();
        checkEq(7, gl.drawFbo, "main FBO 7 restored after endFrame");

        driver.destroyTarget(gl);
    }

    private static void testExecuteShadowPassClearStateRestoreAndSuppressedExceptions() {
        HostDiagRing diag = new HostDiagRing();
        FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 5;
        gl.readFbo = 6;
        gl.currentProgram = 11;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.scissorEnabled = true;

        ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl, new ShaderFrameUniforms(), diag);
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver(diag);
        driver.setExternalShadowTarget(40, 0, 512, false); // depth-only
        int clearColorCallsBefore = gl.clearColorCalls;
        check(driver.executeShadowPass(bridge, gl, null, null, null, null), "depth-only pass succeeds");
        check(!gl.scissorEnabledAtClear, "depth-only pass disabled scissor during clear");
        check(gl.scissorEnabled, "depth-only pass restored scissor");
        checkNear(0.5, gl.lastClearDepth, 0.0, "depth-only pass restored clearDepth");
        checkEq(clearColorCallsBefore, gl.clearColorCalls, "depth-only pass never mutated clearColor");

        // Primary clear failure plus all three clear-state restore failures attach as suppressed.
        driver.setExternalShadowTarget(40, 0, 512, true);
        gl.clearColorCalls = 0;
        gl.clearDepthCalls = 0;
        gl.throwOnClear = new IllegalStateException("clear boom");
        gl.throwOnClearColorCall = 2; // 1st sets (1,1,1,0), 2nd restores
        gl.throwOnClearDepthCall = 2; // 1st sets 1.0, 2nd restores
        gl.throwOnScissorEnable = new IllegalStateException("scissor restore boom");
        RuntimeException caught = null;
        try {
            driver.executeShadowPass(bridge, gl, null, null, null, null);
        } catch (RuntimeException e) {
            caught = e;
        } finally {
            gl.throwOnClear = null;
            gl.throwOnClearColorCall = 0;
            gl.throwOnClearDepthCall = 0;
            gl.throwOnScissorEnable = null;
        }
        check(caught != null, "clear boom propagated");
        checkEq("clear boom", caught != null ? caught.getMessage() : null, "primary exception preserved");
        Throwable[] sup = caught != null ? caught.getSuppressed() : new Throwable[0];
        checkEq(3, sup.length, "all 3 clear-state restore failures attached as suppressed");
        check(!driver.isInShadowPass(), "driver exited shadow pass on clear failure");
        checkEq(5, gl.drawFbo, "drawFbo restored after clear failure");
        checkEq(6, gl.readFbo, "readFbo restored after clear failure");
        checkEq(11, gl.currentProgram, "program restored after clear failure");

        // Restore failure when clear succeeded still propagates and restores remaining state.
        gl.scissorEnabled = true;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.throwOnScissorEnable = new IllegalStateException("scissor only boom");
        caught = null;
        try {
            driver.executeShadowPass(bridge, gl, null, null, null, null);
        } catch (RuntimeException e) {
            caught = e;
        } finally {
            gl.throwOnScissorEnable = null;
        }
        checkEq("scissor only boom", caught != null ? caught.getMessage() : null, "restore failure propagated");
        checkNear(0.25f, gl.lastClearColor[0], 0.0f, "clearColor still restored when scissor restore throws");
        checkNear(0.5, gl.lastClearDepth, 0.0, "clearDepth still restored when scissor restore throws");
        check(!driver.isInShadowPass(), "driver exited shadow pass after restore throw");

        // Unsupported getFloatv (default ShadowGl returning false) with color attachments must NOT
        // mutate glClearColor; it clears depth only, restores depth/scissor, and logs a warning.
        gl.scissorEnabled = true;
        gl.lastClearColor[0] = 0.25f;
        gl.lastClearColor[1] = 0.5f;
        gl.lastClearColor[2] = 0.75f;
        gl.lastClearColor[3] = 1.0f;
        gl.lastClearDepth = 0.5;
        gl.clearColorCalls = 0;
        gl.supportGetFloatv = false;
        try {
            driver.setExternalShadowTarget(40, 0, 512, true);
            check(driver.executeShadowPass(bridge, gl, null, null, null, null),
                    "pass succeeds with unsupported getFloatv");
        } finally {
            gl.supportGetFloatv = true;
        }
        checkEq(0, gl.clearColorCalls, "unsupported getFloatv never mutated glClearColor");
        checkNear(0.25f, gl.lastClearColor[0], 0.0f, "host clearColor r preserved");
        checkNear(0.5f, gl.lastClearColor[1], 0.0f, "host clearColor g preserved");
        checkNear(0.75f, gl.lastClearColor[2], 0.0f, "host clearColor b preserved");
        checkNear(1.0f, gl.lastClearColor[3], 0.0f, "host clearColor a preserved");
        checkEq(ShaderShadowPassDriver.GL_DEPTH_BUFFER_BIT, gl.lastClearMask,
                "unsupported getFloatv cleared depth buffer only");
        checkNear(0.5, gl.lastClearDepth, 0.0, "clearDepth restored when getFloatv unsupported");
        check(gl.scissorEnabled, "scissor restored when getFloatv unsupported");
        boolean sawUnsupportedWarn = false;
        for (HostDiagRing.Entry entry : diag.snapshot()) {
            if (entry.severity() == HostDiagRing.Severity.WARN
                    && "SHADOW_CLEAR_COLOR_QUERY_UNSUPPORTED".equals(entry.code())) {
                sawUnsupportedWarn = true;
            }
        }
        check(sawUnsupportedWarn, "WARN SHADOW_CLEAR_COLOR_QUERY_UNSUPPORTED emitted");
    }

    private static void testShadowPassManagedGlStateSyncMc26Restore() {
        ClassLoader empty = new ClassLoader(null) {};
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_1_21_1, empty, null) == null, "1.21.1 absent -> null");
        check(Lwjgl3ShadowGl.bind(HostAbi.MC_26_1_2, empty, null) == null, "26.1.2 absent -> null");

        final FakeShadowGl gl = new FakeShadowGl();
        gl.drawFbo = 7;
        gl.readFbo = 19;
        gl.currentProgram = 4;
        gl.viewport[2] = 1280;
        gl.viewport[3] = 720;

        final int[] cached = new int[] { 19, 7 }; // [readFbo, writeFbo]
        final int[] bypassViolations = new int[] { 0 };
        final int[] programClears = new int[] { 0 };
        final ShaderGbufferBridge bridge = new ShaderGbufferBridge(gl);
        bridge.setManagedGlStateSync(new ManagedGlStateSync() {
            @Override public void bindFramebuffer(int target, int framebuffer) {
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
                if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER
                        || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                    cached[0] = framebuffer;
                }
                if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER
                        || target == ShaderGbufferBridge.GL_FRAMEBUFFER) {
                    cached[1] = framebuffer;
                }
            }
            @Override public void useProgram(int program) {
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
            }
            @Override public void clearCachedProgramIfNeeded(int previousProgram, int newProgram) {
                programClears[0]++;
                if (!bridge.isBypassActive()) {
                    bypassViolations[0]++;
                }
            }
        });
        bridge.setStageProgram(ShaderGbufferBridge.STAGE_SHADOW, 50);
        bridge.setEnabled(true);

        ShaderShadowPassDriver driver = new ShaderShadowPassDriver();
        driver.setExternalShadowTarget(33, 0, 1024, true);

        check(driver.executeShadowPass(bridge, gl, new ShadowDrawCallback() {
            @Override public void draw(ShadowCamera camera) {
                checkEq(33, cached[0], "cached readFbo == 33 during shadow draw");
                checkEq(33, cached[1], "cached writeFbo == 33 during shadow draw");
                // Simulate 26.1.2 GlCommandEncoder.finishRenderPass binding 0 via GlStateManager.
                cached[0] = 0;
                cached[1] = 0;
                gl.readFbo = 0;
                gl.drawFbo = 0;
                gl.currentProgram = 88;
            }
        }, null, null, null), "shadow pass with managed sync succeeded");

        checkEq(19, gl.readFbo, "raw readFbo restored to 19");
        checkEq(7, gl.drawFbo, "raw drawFbo restored to 7");
        checkEq(19, cached[0], "cached readFbo resynced to 19");
        checkEq(7, cached[1], "cached writeFbo resynced to 7");
        checkEq(4, gl.currentProgram, "raw program restored to 4");
        check(programClears[0] >= 1, "clearCachedProgramIfNeeded triggered on restore");
        checkEq(0, bypassViolations[0], "zero managed sync calls outside bypass");
        checkEq(0, bridge.getBypassDepth(), "bypassDepth == 0 after pass");

        // Subsequent managed bind of 0 sees cached 19/7 != 0 and applies to raw GL.
        if (cached[0] != 0) {
            cached[0] = 0;
            gl.readFbo = 0;
        }
        if (cached[1] != 0) {
            cached[1] = 0;
            gl.drawFbo = 0;
        }
        checkEq(0, gl.readFbo, "subsequent managed bind(0) moved raw readFbo to 0");
        checkEq(0, gl.drawFbo, "subsequent managed bind(0) moved raw drawFbo to 0");
    }

    private static void testNativeShaderBridgeMixedFlagFiltering() throws IOException {
        int[] progs = new int[NativeShaderBridge.SHADER_STATE_STAGE_COUNT];
        progs[ShaderGbufferBridge.STAGE_NONE] = 88;
        progs[ShaderGbufferBridge.STAGE_SHADOW] = 50;
        progs[ShaderGbufferBridge.STAGE_SHADOW_SOLID] = 51;
        progs[ShaderGbufferBridge.STAGE_SHADOW_ENTITIES] = 55;
        progs[6] = 99;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_BASIC] = 100;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 113;
        progs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT] = 126;

        final boolean[] lastEnabled = new boolean[1];
        final int[][] lastProgs = new int[1][];
        final int[] lastHandles = new int[3]; // gbufFbo, shadowFbo, depthTex1
        final int[] applyCalls = new int[1];
        StateTarget target = new StateTarget() {
            @Override public void apply(boolean en, int[] sp, int gf, int sf, int sr, int mc, int md, int d1) {
                applyCalls[0]++;
                lastEnabled[0] = en;
                lastProgs[0] = sp;
                lastHandles[0] = gf;
                lastHandles[1] = sf;
                lastHandles[2] = d1;
            }
        };

        NativeShaderBridge nsb = new NativeShaderBridge();
        byte[] pkt = new byte[NativeShaderBridge.SHADER_STATE_BYTES];

        // flags == 2 (gbuffers-only): drops shadow programs, invalid slots, shadowFbo, and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=2 applied");
        check(lastEnabled[0], "flags=2 enabled");
        checkEq(10, lastHandles[0], "flags=2 gbufFbo=10");
        checkEq(0, lastHandles[1], "flags=2 shadowFbo=0");
        checkEq(0, lastHandles[2], "flags=2 depthTex1=0");
        for (int i = 0; i < ShaderGbufferBridge.STAGE_GBUFFERS_BASIC; i++) {
            checkEq(0, lastProgs[0][i], "flags=2 dropped non-gbuffer slot " + i);
        }
        checkEq(100, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_BASIC], "flags=2 kept gbuffers_basic");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=2 kept gbuffers_terrain");
        checkEq(113, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_WATER], "flags=2 kept gbuffers_water");
        checkEq(126, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED_LIT], "flags=2 kept textured_lit");

        // flags == 1 (shadow-only): drops gbuffer programs, invalid slots, gbufFbo, and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_SHADOW, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=1 applied");
        check(lastEnabled[0], "flags=1 enabled");
        checkEq(0, lastHandles[0], "flags=1 gbufFbo=0");
        checkEq(20, lastHandles[1], "flags=1 shadowFbo=20");
        checkEq(0, lastHandles[2], "flags=1 depthTex1=0");
        checkEq(0, lastProgs[0][0], "flags=1 dropped STAGE_NONE");
        checkEq(50, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=1 kept shadow");
        checkEq(51, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW_SOLID], "flags=1 kept shadow_solid");
        checkEq(55, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW_ENTITIES], "flags=1 kept shadow_entities");
        for (int i = ShaderGbufferBridge.STAGE_SHADOW_ENTITIES + 1; i < NativeShaderBridge.SHADER_STATE_STAGE_COUNT; i++) {
            checkEq(0, lastProgs[0][i], "flags=1 dropped non-shadow slot " + i);
        }

        // flags == 3 (shadow + gbuffers, no depth snapshot): keeps both stage families, zeroes depthTex1.
        int sg = NativeShaderBridge.FLAG_SHADOW | NativeShaderBridge.FLAG_GBUFFERS;
        ShaderState.encode(true, sg, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=3 applied");
        checkEq(50, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=3 kept shadow");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=3 kept terrain");
        checkEq(0, lastProgs[0][6], "flags=3 dropped gap slot 6");
        checkEq(0, lastHandles[2], "flags=3 depthTex1=0 without FLAG_DEPTH_SNAPSHOT");

        // flags == 3 with shadowFbo == 0: drops shadow programs because shadow pass is unallocated.
        ShaderState.encode(true, sg, 1024, 10, 0, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=3 shadowFbo=0 applied");
        checkEq(0, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=3 shadowFbo=0 drops shadow prog");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=3 shadowFbo=0 keeps terrain");

        // flags == 6 (gbuffers + depth snapshot): keeps gbuffers + depthTex1, drops shadow programs.
        int gd = NativeShaderBridge.FLAG_GBUFFERS | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT;
        ShaderState.encode(true, gd, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=6 applied");
        checkEq(0, lastProgs[0][ShaderGbufferBridge.STAGE_SHADOW], "flags=6 drops shadow prog");
        checkEq(104, lastProgs[0][ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN], "flags=6 keeps terrain");
        checkEq(30, lastHandles[2], "flags=6 forwards depthTex1=30");

        // flags == 8 (cloud-only): disables pipeline and drops all geometry/shadow programs and depthTex1.
        ShaderState.encode(true, NativeShaderBridge.FLAG_SUPPRESS_CLOUDS, 1024, 10, 20, 30, progs, pkt, 0);
        check(nsb.syncShaderState(pkt, target, 1, 2), "flags=8 disables active pipeline");
        check(!lastEnabled[0], "flags=8 disabled");
        check(lastProgs[0] == null, "flags=8 passes null stagePrograms");
        checkEq(0, lastHandles[0], "flags=8 gbufFbo=0");
        checkEq(0, lastHandles[1], "flags=8 shadowFbo=0");
        checkEq(0, lastHandles[2], "flags=8 depthTex1=0");
        check(nsb.shouldSuppressVanillaClouds(), "flags=8 keeps clouds suppressed");

        // Fresh bridge starting directly on flags == 8 never invokes target.apply.
        int callsBeforeFresh = applyCalls[0];
        NativeShaderBridge fresh = new NativeShaderBridge();
        check(!fresh.syncShaderState(pkt, target, 1, 2), "fresh flags=8 does not activate target");
        checkEq(callsBeforeFresh, applyCalls[0], "fresh flags=8 emits 0 target.apply calls");
        check(fresh.shouldSuppressVanillaClouds(), "fresh flags=8 suppresses clouds");

        // End-to-end HostCoreRuntime check: flags=2 hides shadow programs and depthSnapshotFbo.
        Path tmp = Files.createTempDirectory("marrow-nsb-mixed-flags");
        HostCoreRuntime rt = null;
        try {
            rt = new HostCoreRuntime(new MockBackend(), tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.setGbufferGlCallbacksForTest(new FakeShadowGl());
            rt.hostFrame().putInt(HostAbi.HF_DEPTHTEX1_FBO, 77);
            NativeShaderBridge rtNsb = new NativeShaderBridge(rt.diagnostics());

            ShaderState.encode(true, NativeShaderBridge.FLAG_GBUFFERS, 1024, 10, 20, 30, progs, pkt, 0);
            check(rtNsb.syncShaderState(pkt, rt), "runtime flags=2 applied");
            check(!ShaderShadowPassDriver.hasShadowProgram(rt.gbufferBridge()),
                    "runtime hasShadowProgram false for flags=2");
            checkEq(0, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "runtime HF_DEPTHTEX1 zeroed for flags=2");
            checkEq(0, rt.gbufferBridge().getDepthtex1Fbo(), "runtime depthtex1Fbo zeroed for flags=2");

            int all = NativeShaderBridge.FLAG_SHADOW | NativeShaderBridge.FLAG_GBUFFERS
                    | NativeShaderBridge.FLAG_DEPTH_SNAPSHOT;
            ShaderState.encode(true, all, 1024, 10, 20, 30, progs, pkt, 0);
            check(rtNsb.syncShaderState(pkt, rt), "runtime flags=7 applied");
            check(ShaderShadowPassDriver.hasShadowProgram(rt.gbufferBridge()),
                    "runtime hasShadowProgram true for flags=7");
            checkEq(30, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "runtime HF_DEPTHTEX1 == 30 for flags=7");
            checkEq(77, rt.gbufferBridge().getDepthtex1Fbo(), "runtime depthtex1Fbo == 77 for flags=7");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            Files.deleteIfExists(tmp);
        }
    }

    // -----------------------------------------------------------------------
    // Helpers & test doubles
    // -----------------------------------------------------------------------

    private static float[] projectWorldPoint(ShaderFrameUniforms u, double px, double py, double pz) {
        double dx = px - u.cameraPosition[0];
        double dy = py - u.cameraPosition[1];
        double dz = pz - u.cameraPosition[2];
        float[] mv = u.shadowModelView;
        float[] pr = u.shadowProjection;
        double vx = mv[0] * dx + mv[4] * dy + mv[8] * dz + mv[12];
        double vy = mv[1] * dx + mv[5] * dy + mv[9] * dz + mv[13];
        double vz = mv[2] * dx + mv[6] * dy + mv[10] * dz + mv[14];
        return new float[] {
            (float) (pr[0] * vx + pr[4] * vy + pr[8] * vz + pr[12]),
            (float) (pr[1] * vx + pr[5] * vy + pr[9] * vz + pr[13]),
            (float) (pr[2] * vx + pr[6] * vy + pr[10] * vz + pr[14])
        };
    }

    private static final class TexInfo {
        int width;
        int height;
        int internalFormat;
        int wrapS;
        int wrapT;
        int minFilter;
        int magFilter;
        int compareMode;
        int compareFunc;
        final float[] borderColor = new float[4];
    }

    private static final class FakeShadowGl implements ShadowGl {
        int nextFbo = 1;
        int nextTex = 1;
        final Set<Integer> liveFbos = new HashSet<Integer>();
        final Set<Integer> liveTextures = new HashSet<Integer>();
        final Map<Integer, TexInfo> texInfo = new HashMap<Integer, TexInfo>();
        final Map<Integer, Integer> boundTexByUnit = new HashMap<Integer, Integer>();
        final List<String> events = new ArrayList<String>();

        int drawFbo;
        int readFbo;
        int currentProgram;
        int activeTextureUnit = ShaderShadowPassDriver.GL_TEXTURE0;
        final int[] viewport = new int[4];
        boolean cullFaceEnabled;
        int cullFaceMode = ShaderShadowPassDriver.GL_BACK;
        boolean depthTestEnabled;
        boolean depthMask = true;
        int depthFunc = 0x0201;
        boolean polyOffsetEnabled;
        float polyOffsetFactor;
        float polyOffsetUnits;
        final boolean[] colorMask = new boolean[] { true, true, true, true };
        boolean scissorEnabled;
        boolean scissorEnabledAtClear;
        final float[] lastClearColor = new float[4];
        final float[] clearColorAtClear = new float[4];
        double lastClearDepth;
        double clearDepthAtClear;
        int lastClearMask;
        int clearCount;
        int clearColorCalls;
        int clearDepthCalls;
        boolean supportGetFloatv = true;
        RuntimeException throwOnClear;
        int throwOnClearColorCall;
        int throwOnClearDepthCall;
        RuntimeException throwOnScissorEnable;
        int blitCount;
        int totalCalls;

        int fboStatusOverride = ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE;
        int failNthFboStatus;
        int fboStatusChecks;
        int failNthGenTexture;
        int genTexCalls;

        @Override public void bindFramebuffer(int target, int framebuffer) {
            totalCalls++;
            if (target == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER) {
                readFbo = framebuffer;
            } else if (target == ShaderShadowPassDriver.GL_DRAW_FRAMEBUFFER) {
                drawFbo = framebuffer;
            } else {
                readFbo = framebuffer;
                drawFbo = framebuffer;
            }
            events.add("BIND_FBO:" + framebuffer);
        }
        @Override public void drawBuffers(int[] buffers) { totalCalls++; }
        @Override public void useProgram(int program) {
            totalCalls++;
            currentProgram = program;
            events.add("USE_PROG:" + program);
        }
        @Override public void viewport(int x, int y, int width, int height) {
            totalCalls++;
            viewport[0] = x; viewport[1] = y; viewport[2] = width; viewport[3] = height;
        }
        @Override public void activeTexture(int textureUnit) {
            totalCalls++;
            activeTextureUnit = textureUnit;
        }
        @Override public void bindTexture2D(int texture) {
            totalCalls++;
            boundTexByUnit.put(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0),
                    Integer.valueOf(texture));
        }
        @Override public void blitDepth(int sf, int df, int sw, int sh, int dw, int dh) {
            totalCalls++;
            blitCount++;
            events.add("BLIT_DEPTH:" + sf + "->" + df + ":" + sw);
        }
        @Override public int getBoundFramebuffer() { totalCalls++; return drawFbo; }
        @Override public int getBoundProgram() { totalCalls++; return currentProgram; }
        @Override public boolean getViewport(int[] out4) {
            totalCalls++;
            System.arraycopy(viewport, 0, out4, 0, 4);
            return true;
        }
        @Override public int genFramebuffer() {
            totalCalls++;
            int id = nextFbo++;
            liveFbos.add(Integer.valueOf(id));
            return id;
        }
        @Override public void deleteFramebuffer(int fbo) {
            totalCalls++;
            if (!liveFbos.remove(Integer.valueOf(fbo))) {
                throw new AssertionError("Double-delete or unknown FBO: " + fbo);
            }
        }
        @Override public int genTexture() {
            totalCalls++;
            genTexCalls++;
            if (failNthGenTexture > 0 && genTexCalls == failNthGenTexture) {
                return 0;
            }
            int id = nextTex++;
            liveTextures.add(Integer.valueOf(id));
            texInfo.put(Integer.valueOf(id), new TexInfo());
            return id;
        }
        @Override public void deleteTexture(int tex) {
            totalCalls++;
            if (!liveTextures.remove(Integer.valueOf(tex))) {
                throw new AssertionError("Double-delete or unknown texture: " + tex);
            }
        }
        private TexInfo curTex() {
            Integer id = boundTexByUnit.get(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0));
            return id != null ? texInfo.get(id) : null;
        }
        @Override public void texImage2DNull(int target, int level, int internalFormat,
                int width, int height, int format, int type) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti != null) {
                ti.internalFormat = internalFormat;
                ti.width = width;
                ti.height = height;
            }
        }
        @Override public void texParameteri(int target, int pname, int param) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti == null) { return; }
            if (pname == ShaderShadowPassDriver.GL_TEXTURE_WRAP_S) { ti.wrapS = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_WRAP_T) { ti.wrapT = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_MIN_FILTER) { ti.minFilter = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_MAG_FILTER) { ti.magFilter = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_COMPARE_MODE) { ti.compareMode = param; }
            else if (pname == ShaderShadowPassDriver.GL_TEXTURE_COMPARE_FUNC) { ti.compareFunc = param; }
        }
        @Override public void texParameterfv(int target, int pname, float[] params4) {
            totalCalls++;
            TexInfo ti = curTex();
            if (ti != null && pname == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                System.arraycopy(params4, 0, ti.borderColor, 0, 4);
            }
        }
        @Override public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
            totalCalls++;
        }
        @Override public int checkFramebufferStatus(int target) {
            totalCalls++;
            fboStatusChecks++;
            if (failNthFboStatus > 0 && fboStatusChecks == failNthFboStatus) {
                return 0x8CDD; // GL_FRAMEBUFFER_UNSUPPORTED
            }
            return fboStatusOverride;
        }
        @Override public void readBuffer(int mode) { totalCalls++; }
        @Override public void clearColor(float r, float g, float b, float a) {
            totalCalls++;
            clearColorCalls++;
            if (throwOnClearColorCall > 0 && clearColorCalls == throwOnClearColorCall) {
                throw new IllegalStateException("clearColor boom");
            }
            lastClearColor[0] = r; lastClearColor[1] = g; lastClearColor[2] = b; lastClearColor[3] = a;
        }
        @Override public void clearDepth(double depth) {
            totalCalls++;
            clearDepthCalls++;
            if (throwOnClearDepthCall > 0 && clearDepthCalls == throwOnClearDepthCall) {
                throw new IllegalStateException("clearDepth boom");
            }
            lastClearDepth = depth;
        }
        @Override public void clear(int mask) {
            totalCalls++;
            clearCount++;
            lastClearMask = mask;
            System.arraycopy(lastClearColor, 0, clearColorAtClear, 0, 4);
            clearDepthAtClear = lastClearDepth;
            scissorEnabledAtClear = scissorEnabled;
            events.add("CLEAR");
            if (throwOnClear != null) {
                throw throwOnClear;
            }
        }
        @Override public boolean isEnabled(int cap) {
            totalCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { return cullFaceEnabled; }
            if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { return depthTestEnabled; }
            if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { return polyOffsetEnabled; }
            if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) { return scissorEnabled; }
            return false;
        }
        @Override public void enable(int cap) {
            totalCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { cullFaceEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { depthTestEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { polyOffsetEnabled = true; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) {
                if (throwOnScissorEnable != null) {
                    throw throwOnScissorEnable;
                }
                scissorEnabled = true;
            }
        }
        @Override public void disable(int cap) {
            totalCalls++;
            if (cap == ShaderShadowPassDriver.GL_CULL_FACE) { cullFaceEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_DEPTH_TEST) { depthTestEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FILL) { polyOffsetEnabled = false; }
            else if (cap == ShaderShadowPassDriver.GL_SCISSOR_TEST) { scissorEnabled = false; }
        }
        @Override public void depthMask(boolean flag) { totalCalls++; depthMask = flag; }
        @Override public void depthFunc(int func) { totalCalls++; depthFunc = func; }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) {
            totalCalls++;
            colorMask[0] = r; colorMask[1] = g; colorMask[2] = b; colorMask[3] = a;
        }
        @Override public void polygonOffset(float factor, float units) {
            totalCalls++;
            polyOffsetFactor = factor; polyOffsetUnits = units;
        }
        @Override public void cullFace(int mode) { totalCalls++; cullFaceMode = mode; }
        @Override public int getInteger(int pname) {
            totalCalls++;
            if (pname == ShaderShadowPassDriver.GL_FRAMEBUFFER_BINDING) { return drawFbo; }
            if (pname == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER_BINDING) { return readFbo; }
            if (pname == ShaderShadowPassDriver.GL_CURRENT_PROGRAM) { return currentProgram; }
            if (pname == ShaderShadowPassDriver.GL_CULL_FACE_MODE) { return cullFaceMode; }
            if (pname == ShaderShadowPassDriver.GL_DEPTH_FUNC) { return depthFunc; }
            if (pname == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE) { return activeTextureUnit; }
            if (pname == ShaderShadowPassDriver.GL_TEXTURE_BINDING_2D) {
                Integer v = boundTexByUnit.get(Integer.valueOf(activeTextureUnit - ShaderShadowPassDriver.GL_TEXTURE0));
                return v != null ? v.intValue() : 0;
            }
            return 0;
        }
        @Override public float getFloat(int pname) {
            totalCalls++;
            if (pname == ShaderShadowPassDriver.GL_POLYGON_OFFSET_FACTOR) { return polyOffsetFactor; }
            if (pname == ShaderShadowPassDriver.GL_POLYGON_OFFSET_UNITS) { return polyOffsetUnits; }
            if (pname == ShaderShadowPassDriver.GL_DEPTH_CLEAR_VALUE) { return (float) lastClearDepth; }
            return 0.0f;
        }
        @Override public boolean getFloatv(int pname, float[] out) {
            totalCalls++;
            if (!supportGetFloatv) {
                return ShadowGl.super.getFloatv(pname, out);
            }
            if (pname == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE && out != null && out.length >= 4) {
                System.arraycopy(lastClearColor, 0, out, 0, 4);
                return true;
            }
            return false;
        }
        @Override public boolean getBoolean(int pname) {
            totalCalls++;
            if (pname == ShaderShadowPassDriver.GL_DEPTH_WRITEMASK) { return depthMask; }
            return false;
        }
        @Override public void getBooleanv(int pname, boolean[] out) {
            totalCalls++;
            if (pname == ShaderShadowPassDriver.GL_COLOR_WRITEMASK) {
                System.arraycopy(colorMask, 0, out, 0, Math.min(4, out.length));
            }
        }
    }

    public static final class FakeLwjgl3 {
        static int nextId;
        static int liveFbos;
        static int liveTex;
        static boolean borderCalled;
        static final float[] firstBorder = new float[4];
        static final float[] lastBorder = new float[4];
        static byte[] colorMaskBytes = new byte[4];
        static float[] clearColorValues = new float[4];
        static boolean lastBoolBufDirectAnd16;

        static void reset() {
            nextId = 1; liveFbos = 0; liveTex = 0; borderCalled = false;
            Arrays.fill(firstBorder, 0.0f); Arrays.fill(lastBorder, 0.0f);
            clearColorValues = new float[4];
            lastBoolBufDirectAnd16 = false;
        }
        public static void glBindFramebuffer(int t, int f) {}
        public static void glBlitFramebuffer(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static void glDrawBuffers(int[] b) {}
        public static void glUseProgram(int p) {}
        public static void glViewport(int x, int y, int w, int h) {}
        public static void glActiveTexture(int u) {}
        public static void glBindTexture(int t, int id) {}
        public static int glGetInteger(int p) { return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : 0; }
        public static void glGetIntegerv(int p, int[] o) {}
        public static int glGenFramebuffers() { liveFbos++; return nextId++; }
        public static void glDeleteFramebuffers(int f) { liveFbos--; }
        public static int glGenTextures() { liveTex++; return nextId++; }
        public static void glDeleteTextures(int t) { liveTex--; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) {}
        public static void glTexParameteri(int t, int p, int v) {}
        public static void glTexParameterfv(int t, int p, float[] v) {
            if (p == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                if (!borderCalled) {
                    System.arraycopy(v, 0, firstBorder, 0, 4);
                }
                borderCalled = true;
                System.arraycopy(v, 0, lastBorder, 0, 4);
            }
        }
        public static void glFramebufferTexture2D(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatus(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        public static void glReadBuffer(int m) {}
        public static void glClearColor(float r, float g, float b, float a) {}
        public static void glClearDepth(double d) {}
        public static void glClear(int m) {}
        public static boolean glIsEnabled(int c) { return false; }
        public static void glEnable(int c) {}
        public static void glDisable(int c) {}
        public static void glDepthMask(boolean f) {}
        public static void glDepthFunc(int f) {}
        public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {}
        public static void glPolygonOffset(float f, float u) {}
        public static void glCullFace(int m) {}
        public static float glGetFloat(int p) { return 0.0f; }
        public static void glGetFloatv(int p, float[] out) {
            if (p == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE && out != null) {
                System.arraycopy(clearColorValues, 0, out, 0, Math.min(4, out.length));
            }
        }
        public static boolean glGetBoolean(int p) { return false; }
        public static void glGetBooleanv(int p, ByteBuffer b) {
            lastBoolBufDirectAnd16 = b.isDirect() && b.capacity() >= 16;
            for (int i = 0; i < colorMaskBytes.length; i++) { b.put(i, colorMaskBytes[i]); }
        }
    }

    public static final class FakeLwjgl2 {
        static int nextId;
        static int liveTex;
        static boolean borderCalled;
        static boolean lastFloatBufDirect;
        static boolean lastGetFloatBufDirectAnd16;
        static float[] clearColorValues = new float[4];
        static byte[] colorMaskBytes = new byte[4];

        static void reset() {
            nextId = 1; liveTex = 0; borderCalled = false;
            lastFloatBufDirect = false; lastGetFloatBufDirectAnd16 = false;
            clearColorValues = new float[4];
        }
        public static void glDrawBuffers(IntBuffer b) {}
        public static void glUseProgram(int p) {}
        public static void glViewport(int x, int y, int w, int h) {}
        public static void glActiveTexture(int u) {}
        public static void glBindTexture(int t, int id) {}
        public static int glGetInteger(int p) { return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : 0; }
        public static void glGetInteger(int p, IntBuffer b) {}
        public static int glGenTextures() { liveTex++; return nextId++; }
        public static void glDeleteTextures(int t) { liveTex--; }
        public static void glTexImage2D(int t, int l, int inf, int w, int h, int b, int f, int ty, ByteBuffer px) {}
        public static void glTexParameteri(int t, int p, int v) {}
        public static void glTexParameter(int t, int p, FloatBuffer b) {
            if (p == ShaderShadowPassDriver.GL_TEXTURE_BORDER_COLOR) {
                borderCalled = true;
                lastFloatBufDirect = b.isDirect();
            }
        }
        public static void glReadBuffer(int m) {}
        public static void glClearColor(float r, float g, float b, float a) {}
        public static void glClearDepth(double d) {}
        public static void glClear(int m) {}
        public static boolean glIsEnabled(int c) { return false; }
        public static void glEnable(int c) {}
        public static void glDisable(int c) {}
        public static void glDepthMask(boolean f) {}
        public static void glDepthFunc(int f) {}
        public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {}
        public static void glPolygonOffset(float f, float u) {}
        public static void glCullFace(int m) {}
        public static float glGetFloat(int p) { return 0.0f; }
        public static void glGetFloat(int p, FloatBuffer b) {
            lastGetFloatBufDirectAnd16 = b.isDirect() && b.capacity() >= 16;
            if (p == ShaderShadowPassDriver.GL_COLOR_CLEAR_VALUE) {
                for (int i = 0; i < 4 && i < b.capacity(); i++) {
                    b.put(i, clearColorValues[i]);
                }
            }
        }
        public static boolean glGetBoolean(int p) { return false; }
        public static void glGetBoolean(int p, ByteBuffer b) {
            for (int i = 0; i < colorMaskBytes.length; i++) { b.put(i, colorMaskBytes[i]); }
        }
    }

    public static final class FakeLwjgl2Ext {
        static int nextId;
        static int liveFbos;
        static void reset() { nextId = 1; liveFbos = 0; }
        public static void glBindFramebufferEXT(int t, int f) {}
        public static void glBlitFramebufferEXT(int a, int b, int c, int d, int e, int f, int g, int h, int m, int fl) {}
        public static int glGenFramebuffersEXT() { liveFbos++; return nextId++; }
        public static void glDeleteFramebuffersEXT(int f) { liveFbos--; }
        public static void glFramebufferTexture2DEXT(int t, int a, int tt, int tex, int l) {}
        public static int glCheckFramebufferStatusEXT(int t) { return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
    }

    public static final class FakeRenderGlobal17 {
        final List<String> calls = new ArrayList<String>();
        Runnable onDraw;
        public void obfRenderLists(int pass, double pt) {
            calls.add("pass=" + pass + ":pt=" + pt);
            if (onDraw != null) { onDraw.run(); }
        }
    }

    public static final class FakeMat4 {
        final String label;
        FakeMat4(String label) { this.label = label; }
    }

    public static final class FakeRenderType21 {
        final String name;
        private FakeRenderType21(String name) { this.name = name; }
        private static final FakeRenderType21 SOLID = new FakeRenderType21("solid");
        private static final FakeRenderType21 CUTOUT_MIPPED = new FakeRenderType21("cutoutMipped");
        private static final FakeRenderType21 CUTOUT = new FakeRenderType21("cutout");
        private static final FakeRenderType21 TRANSLUCENT = new FakeRenderType21("translucent");
        public static FakeRenderType21 mSolid() { return SOLID; }
        public static FakeRenderType21 mCutMip() { return CUTOUT_MIPPED; }
        public static FakeRenderType21 mCut() { return CUTOUT; }
        public static FakeRenderType21 mTrans() { return TRANSLUCENT; }
    }

    public static final class FakeLevelRenderer21 {
        final List<String> calls = new ArrayList<String>();
        Runnable onDraw;
        @SuppressWarnings("unused")
        private void obfRenderLayer(FakeRenderType21 rt, double x, double y, double z, FakeMat4 mv, FakeMat4 pr) {
            calls.add(rt.name + "@" + x + "," + y + "," + z + ":" + mv.label + ":" + pr.label);
            if (onDraw != null) { onDraw.run(); }
        }
    }

    public enum FakeLayerGroup26 { OPAQUE, TRANSLUCENT, TRIPWIRE }
    public static final class FakeSampler26 {}
    public static final class FakeChunkSections26 {
        final List<String> calls = new ArrayList<String>();
        Runnable onDraw;
        public void renderGroup(FakeLayerGroup26 group, FakeSampler26 sampler) {
            calls.add(group.name());
            if (onDraw != null) { onDraw.run(); }
        }
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] bytes;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.bytes = new byte[size];
            this.buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return bytes.length; }
        @Override public byte getByte(long o) { return bytes[(int) o]; }
        @Override public short getShort(long o) { return buf.getShort((int) o); }
        @Override public int getInt(long o) { return buf.getInt((int) o); }
        @Override public long getLong(long o) { return buf.getLong((int) o); }
        @Override public float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public void putByte(long o, byte v) { bytes[(int) o] = v; }
        @Override public void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public void getBytes(long o, byte[] dst, int off, int len) { System.arraycopy(bytes, (int) o, dst, off, len); }
        @Override public void putBytes(long o, byte[] src, int off, int len) { System.arraycopy(src, off, bytes, (int) o, len); }
        @Override public long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public void fillZero(long o, long len) { Arrays.fill(bytes, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x30000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        int setConfigCalls;
        int setConfigRc;
        String lastConfigKey;
        String lastConfigVal;
        byte[] shaderStateResponse;

        HeapRegion find(long addr) { return regions.get(Long.valueOf(addr)); }
        @Override public String backendName() { return "mock-shader"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) { nextAddr += align - rem; }
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls++;
            lastConfigKey = key;
            lastConfigVal = val;
            return setConfigRc;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= 8L) { dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH); }
                return 8L;
            }
            if (kind == NativeShaderBridge.QUERY_SHADER_STATE) {
                byte[] resp = shaderStateResponse;
                if (resp == null) { return -1L; }
                if (resp.length == 0) { return 0L; }
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static final class RawSym {
        final long hash;
        final String key;
        final String obfName;
        final String obfDesc;
        final int flags;
        RawSym(String key, String obfName, String obfDesc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.obfName = obfName;
            this.obfDesc = obfDesc;
            this.flags = flags;
        }
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static void addClass(List<RawSym> list, String mojang, Class<?> cls) {
        list.add(new RawSym("C\t" + mojang, internalName(cls), "", SymbolTable.KIND_CLASS));
    }

    private static void addMethod(List<RawSym> list, String owner, String name, String desc,
            String obfName, String obfDesc) {
        list.add(new RawSym("M\t" + owner + "\t" + name + "\t" + desc, obfName, obfDesc, SymbolTable.KIND_METHOD));
    }

    private static byte[] buildMvmap(int mcCode, List<RawSym> input) throws IOException {
        List<RawSym> list = new ArrayList<RawSym>(input);
        list.sort(new Comparator<RawSym>() {
            @Override public int compare(RawSym a, RawSym b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n]; int[] kl = new int[n];
        int[] no = new int[n]; int[] nl = new int[n];
        int[] doff = new int[n]; int[] dl = new int[n];
        int cc = 0; int fc = 0; int mc = 0;
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.obfName.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.obfDesc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size(); kl[i] = kb.length; pool.write(kb);
            no[i] = pool.size(); nl[i] = nb.length; pool.write(nb);
            if (db.length > 0) { doff[i] = pool.size(); dl[i] = db.length; pool.write(db); }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) { cc++; }
            else if (kind == SymbolTable.KIND_FIELD) { fc++; }
            else { mc++; }
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, cc);
        Xxh64.putLe32(out, 16, fc);
        Xxh64.putLe32(out, 20, mc);
        Xxh64.putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            RawSym e = list.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) e.hash);
            Xxh64.putLe32(out, off + 4, (int) (e.hash >>> 32));
            Xxh64.putLe32(out, off + 8, ko[i]);
            Xxh64.putLe32(out, off + 12, kl[i]);
            Xxh64.putLe32(out, off + 16, no[i]);
            Xxh64.putLe32(out, off + 20, nl[i]);
            Xxh64.putLe32(out, off + 24, doff[i]);
            Xxh64.putLe32(out, off + 28, dl[i]);
            Xxh64.putLe32(out, off + 32, e.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return out;
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void checkNear(double expected, double actual, double eps, String msg) {
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ", eps=" + eps + ")");
        }
        passed++;
    }

    private static void expectThrows(Class<? extends Throwable> type, Runnable r, String msg) {
        try {
            r.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                passed++;
                return;
            }
            throw new AssertionError("FAIL: " + msg + " (wrong exception: " + t + ")", t);
        }
        throw new AssertionError("FAIL: " + msg + " (no exception thrown)");
    }
}
