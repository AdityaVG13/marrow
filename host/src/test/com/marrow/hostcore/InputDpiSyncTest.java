package com.marrow.hostcore;

import com.marrow.hostcore.InputDpiNormalizer.MousePos;
import com.marrow.hostcore.InputDpiNormalizer.Viewport;
import com.marrow.hostcore.RenderFrameSync.CameraOverride;
import com.marrow.hostcore.RenderFrameSync.Snapshot;
import com.marrow.hostcore.SoundCommandQueue.SoundCommand;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure Java 8 standalone test suite for {@link InputDpiNormalizer},
 * {@link RenderFrameSync}, and {@link SoundCommandQueue}.
 */
public final class InputDpiSyncTest {
    private static int passed;

    private InputDpiSyncTest() {
    }

    /** Runs all verification checks and exits with status 0 on success. */
    public static void main(String[] args) throws Exception {
        testRetinaViewportAndMouse();
        testLwjgl2ViewportAndNoDoubleDivision();
        testAutoAndExplicitGuiScale();
        testLwjgl2WheelAndScrollEncoding();
        testCharAndKeyEventEncoding();
        testEscapeSinglePressConsume();
        testInputHostFrameWrite();
        testRenderFrameSyncStateAndHostFrame();
        testCameraOverrideAndFiniteGuards();
        testSoundCommandQueueClampAndDispatch();
        testSoundCommandQueueBoundsErrorsAndConcurrency();
        System.out.println("[InputDpiSyncTest] ALL " + passed + " CHECKS PASSED");
    }

    private static void testRetinaViewportAndMouse() {
        Viewport vp4 = InputDpiNormalizer.normalizeGlfwViewport(2560, 1600, 1280, 800, 4);
        eq(vp4.fbWidth, 2560, "Retina fbWidth");
        eq(vp4.fbHeight, 1600, "Retina fbHeight");
        eq(vp4.winWidth, 2560, "Retina winWidth must equal physical fbWidth");
        eq(vp4.winHeight, 1600, "Retina winHeight must equal physical fbHeight");
        eq(vp4.rawWindowWidth, 1280, "Retina rawWindowWidth");
        eq(vp4.rawWindowHeight, 800, "Retina rawWindowHeight");
        eq(vp4.intGuiScale, 4, "Retina explicit scale 4");
        eqf(vp4.guiScale, 4.0f, "Retina guiScale float");
        eq(vp4.logicalWidth, 640, "Retina logicalWidth 2560/4");
        eq(vp4.logicalHeight, 400, "Retina logicalHeight 1600/4");
        eqf(vp4.dpiScaleX, 2.0f, "Retina dpiScaleX");
        eqf(vp4.dpiScaleY, 2.0f, "Retina dpiScaleY");

        Viewport vpAuto = InputDpiNormalizer.normalizeGlfwViewport(2560, 1600, 1280, 800, 0);
        eq(vpAuto.intGuiScale, 6, "Retina Auto scale 6 (2560/6=426, 1600/6=266)");
        eq(vpAuto.logicalWidth, 427, "Retina Auto logicalWidth ceil(2560/6)");
        eq(vpAuto.logicalHeight, 267, "Retina Auto logicalHeight ceil(1600/6)");

        MousePos center = InputDpiNormalizer.normalizeGlfwMouse(640.0, 400.0, vp4);
        eqf(center.x, 1280.0f, "Retina mouse center X scaled 2x");
        eqf(center.y, 800.0f, "Retina mouse center Y scaled 2x");

        MousePos logicalCenter = center.toLogical(vp4.intGuiScale);
        eqf(logicalCenter.x, 320.0f, "Retina logical center X = 1280/4");
        eqf(logicalCenter.y, 200.0f, "Retina logical center Y = 800/4");

        MousePos edge = InputDpiNormalizer.normalizeGlfwMouse(1280.0, 800.0, 2560, 1600, 1280, 800);
        eqf(edge.x, 2559.0f, "Retina mouse X clamped to fbW - 1");
        eqf(edge.y, 1599.0f, "Retina mouse Y clamped to fbH - 1");

        MousePos neg = InputDpiNormalizer.normalizeGlfwMouse(-12.5, -0.1, vp4);
        eqf(neg.x, 0.0f, "Retina mouse negative X clamped to 0");
        eqf(neg.y, 0.0f, "Retina mouse negative Y clamped to 0");

        MousePos bad = InputDpiNormalizer.normalizeGlfwMouse(Double.NaN, Double.POSITIVE_INFINITY, vp4);
        eqf(bad.x, 0.0f, "NaN mouse X fails closed to 0");
        eqf(bad.y, 0.0f, "Inf mouse Y fails closed to 0");

        MousePos tiny = InputDpiNormalizer.normalizeGlfwMouse(5.0, 5.0, 1, 1, 1, 1);
        eqf(tiny.x, 0.0f, "1x1 fb mouse X clamped to 0");
        eqf(tiny.y, 0.0f, "1x1 fb mouse Y clamped to 0");
    }

    private static void testLwjgl2ViewportAndNoDoubleDivision() {
        Viewport vp = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, 1.0f, 4);
        eq(vp.fbWidth, 1920, "1.7.10 physical fbWidth");
        eq(vp.fbHeight, 1080, "1.7.10 physical fbHeight");
        eq(vp.winWidth, 1920, "1.7.10 winWidth must remain physical 1920");
        eq(vp.winHeight, 1080, "1.7.10 winHeight must remain physical 1080");
        eq(vp.intGuiScale, 4, "1.7.10 intGuiScale");
        eq(vp.logicalWidth, 480, "1.7.10 logicalWidth must be 480 (never 120)");
        eq(vp.logicalHeight, 270, "1.7.10 logicalHeight must be 270");
        check(vp.logicalWidth != 120, "1.7.10 logicalWidth must never be double-divided to 120");

        // Simulate runtime dividing HF_WIN_WIDTH once by HF_GUI_SCALE.
        int runtimeLogicalW = (int) (vp.winWidth / vp.guiScale);
        int runtimeLogicalH = (int) (vp.winHeight / vp.guiScale);
        eq(runtimeLogicalW, 480, "Runtime single division of HF_WIN_WIDTH gives 480");
        eq(runtimeLogicalH, 270, "Runtime single division of HF_WIN_HEIGHT gives 270");

        // LWJGL 2 bottom-up Y inversion with exact [0, fbH - 1] bounds.
        MousePos bottomLeft = InputDpiNormalizer.normalizeLwjgl2Mouse(0, 0, 1920, 1080);
        eqf(bottomLeft.x, 0.0f, "LWJGL2 bottom-left X");
        eqf(bottomLeft.y, 1079.0f, "LWJGL2 bottom-left Y flips to fbH - 1");

        MousePos topRight = InputDpiNormalizer.normalizeLwjgl2Mouse(1919, 1079, 1920, 1080);
        eqf(topRight.x, 1919.0f, "LWJGL2 top-right X");
        eqf(topRight.y, 0.0f, "LWJGL2 top-right Y flips to 0");

        // Scaled LWJGL 2 display (e.g. macOS pixelScale = 2.0f).
        Viewport retina17 = InputDpiNormalizer.normalizeLwjgl2Viewport(1280, 800, 2.0f, 4);
        eq(retina17.fbWidth, 2560, "LWJGL2 pixelScale 2x fbWidth");
        eq(retina17.fbHeight, 1600, "LWJGL2 pixelScale 2x fbHeight");
        MousePos topLeft17 = InputDpiNormalizer.normalizeLwjgl2Mouse(0, 799, retina17);
        eqf(topLeft17.x, 0.0f, "LWJGL2 2x top-left X");
        eqf(topLeft17.y, 0.0f, "LWJGL2 2x top-left Y");

        // Invalid pixelScale falls back safely to 1.0f.
        Viewport badScale = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, Float.NaN, 2);
        eq(badScale.fbWidth, 1920, "LWJGL2 NaN pixelScale falls back to 1.0f");
        Viewport zeroScale = InputDpiNormalizer.normalizeLwjgl2Viewport(1920, 1080, 0.0f, 2);
        eq(zeroScale.fbHeight, 1080, "LWJGL2 zero pixelScale falls back to 1.0f");
    }

    private static void testAutoAndExplicitGuiScale() {
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 0), 4, "Auto 1920x1080 -> 4");
        eq(InputDpiNormalizer.computeIntGuiScale(1280, 720, 0), 3, "Auto 1280x720 -> 3");
        eq(InputDpiNormalizer.computeIntGuiScale(854, 480, 0), 2, "Auto 854x480 -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(640, 480, 0), 2, "Auto 640x480 -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(320, 240, 0), 1, "Auto 320x240 -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(160, 120, 0), 1, "Auto 160x120 -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(0, -10, 0), 1, "Auto degenerate -> 1");
        eq(InputDpiNormalizer.computeIntGuiScale(2560, 1600, 0), 6, "Auto 2560x1600 -> 6");
        eq(InputDpiNormalizer.computeIntGuiScale(3840, 2160, 0), 6, "Auto 3840x2160 capped at 6");
        eq(InputDpiNormalizer.computeIntGuiScale(1280, 720, 0, true), 2, "Auto 720p forceUnicode even -> 2");
        eq(InputDpiNormalizer.computeIntGuiScale(320, 240, 0, true), 1, "Auto 320x240 forceUnicode stays 1");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 1), 1, "Explicit scale 1");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 2), 2, "Explicit scale 2");
        eq(InputDpiNormalizer.computeIntGuiScale(1920, 1080, 3), 3, "Explicit scale 3");
        eq(InputDpiNormalizer.computeIntGuiScale(640, 480, 6), 2, "Explicit scale 6 clamped to fit 640x480");
        eq(InputDpiNormalizer.computeIntGuiScale(3840, 2160, 99), 6, "Explicit scale 99 clamped to MAX_GUI_SCALE 6");
    }

    private static void testLwjgl2WheelAndScrollEncoding() {
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(120), 1.0f, "LWJGL2 dwheel 120 -> +1.0f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(-240), -2.0f, "LWJGL2 dwheel -240 -> -2.0f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(60), 0.5f, "LWJGL2 dwheel 60 -> +0.5f");
        eqf(InputDpiNormalizer.normalizeLwjgl2Wheel(0), 0.0f, "LWJGL2 dwheel 0 -> 0.0f");

        InputDpiNormalizer norm = new InputDpiNormalizer();
        AtomicInteger calls = new AtomicInteger();
        norm.beginFrame();
        float first = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return 120;
        });
        float second = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return 120;
        });
        eqf(first, 1.0f, "First wheel sample in frame returns +1.0f");
        eqf(second, 0.0f, "Second wheel sample in same frame returns 0.0f");
        eq(calls.get(), 1, "Mouse.getDWheel supplier called strictly once per frame");
        check(norm.isWheelSampledThisFrame(), "wheelSampledThisFrame latched");

        norm.beginFrame();
        float nextFrame = norm.sampleLwjgl2WheelOnce(() -> {
            calls.incrementAndGet();
            return -240;
        });
        eqf(nextFrame, -2.0f, "Next frame sample returns -2.0f");
        eq(calls.get(), 2, "Supplier called again after beginFrame()");

        int mods = InputDpiNormalizer.MOD_SHIFT | InputDpiNormalizer.MOD_CTRL | 0x80;
        byte[] ev = InputDpiNormalizer.encodeScrollEvent(0.25f, first, mods);
        check(ev != null && ev.length == 16, "EV_SCROLL payload is 16 bytes");
        eq(readU16Le(ev, 0), InputDpiNormalizer.EV_SCROLL, "EV_SCROLL kind");
        eq(readU16Le(ev, 2), InputDpiNormalizer.MOD_SHIFT | InputDpiNormalizer.MOD_CTRL, "EV_SCROLL mods masked");
        eqf(Float.intBitsToFloat(readI32Le(ev, 4)), 0.25f, "EV_SCROLL dx_f32 bits");
        eqf(Float.intBitsToFloat(readI32Le(ev, 8)), 1.0f, "EV_SCROLL dy_f32 bits (never +121)");
        eq(readI32Le(ev, 12), 0, "EV_SCROLL c == 0");

        check(InputDpiNormalizer.encodeScrollEvent(0.0f, 0.0f, 0) == null, "Zero scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(-0.0f, -0.0f, 0) == null, "Negative zero scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(Float.NaN, 1.0f, 0) == null, "NaN dx scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(0.0f, Float.POSITIVE_INFINITY, 0) == null, "Inf dy scroll rejected");
        check(InputDpiNormalizer.encodeScrollEvent(0.0f, Float.NEGATIVE_INFINITY, 0) == null, "-Inf dy scroll rejected");

        byte[] canonNegZero = InputDpiNormalizer.encodeScrollEvent(-0.0f, 1.0f, 0);
        check(canonNegZero != null, "Non-zero dy with -0.0f dx accepted");
        eq(readI32Le(canonNegZero, 4), 0, "-0.0f dx canonicalized to +0.0f bits");
    }

    private static void testCharAndKeyEventEncoding() {
        int[] valid = { 0x20, 'A', 'z', 0x7E, 0x00E9, 0x4E2D, 0x1F600, 0x10FFFF };
        int allMods = InputDpiNormalizer.packKeyMods(true, true, true, true);
        eq(allMods, 0x0F, "All 4 modifier bits packed");
        for (int cp : valid) {
            check(InputDpiNormalizer.isValidCharCodepoint(cp), "Valid codepoint 0x" + Integer.toHexString(cp));
            byte[] ev = InputDpiNormalizer.encodeCharEvent(cp, allMods | 0xF0);
            check(ev != null && ev.length == 16, "EV_CHAR encoded to 16 bytes");
            eq(readU16Le(ev, 0), InputDpiNormalizer.EV_CHAR, "EV_CHAR kind");
            eq(readU16Le(ev, 2), 0x0F, "EV_CHAR mods masked to 0x0F");
            eq(readI32Le(ev, 4), cp, "EV_CHAR codepoint");
            eq(readI32Le(ev, 8), 0, "EV_CHAR b == 0");
            eq(readI32Le(ev, 12), 0, "EV_CHAR c == 0");
        }

        int[] invalid = {
            Integer.MIN_VALUE, -1, 0x00, 0x09, 0x0A, 0x0D, 0x1B, 0x1F,
            0x7F, 0xD800, 0xDBFF, 0xDC00, 0xDFFF, 0x110000, Integer.MAX_VALUE
        };
        byte[] sentinel = new byte[16];
        Arrays.fill(sentinel, (byte) 0x5A);
        for (int cp : invalid) {
            check(!InputDpiNormalizer.isValidCharCodepoint(cp), "Invalid codepoint 0x" + Integer.toHexString(cp));
            byte[] buf = Arrays.copyOf(sentinel, sentinel.length);
            check(!InputDpiNormalizer.encodeCharEvent(cp, 0, buf, 0), "Rejected EV_CHAR returns false");
            check(Arrays.equals(buf, sentinel), "Rejected EV_CHAR leaves buffer untouched");
        }

        byte[] keyBuf = new byte[16];
        check(InputDpiNormalizer.encodeKeyEvent(
                InputDpiNormalizer.KEY_ESCAPE,
                InputDpiNormalizer.KEY_ACTION_PRESS,
                1,
                InputDpiNormalizer.MOD_ALT,
                keyBuf,
                0), "EV_KEY press encoded");
        eq(readU16Le(keyBuf, 0), InputDpiNormalizer.EV_KEY, "EV_KEY kind");
        eq(readU16Le(keyBuf, 2), InputDpiNormalizer.MOD_ALT, "EV_KEY mods");
        eq(readI32Le(keyBuf, 4), 256, "EV_KEY KEY_ESCAPE");
        eq(readI32Le(keyBuf, 8), 1, "EV_KEY action press");
        eq(readI32Le(keyBuf, 12), 1, "EV_KEY scancode");
        check(!InputDpiNormalizer.encodeKeyEvent(65, 3, 0, 0, keyBuf, 0), "EV_KEY rejects action 3");

        byte[] btnBuf = new byte[16];
        check(InputDpiNormalizer.encodeMouseButtonEvent(0, 1, InputDpiNormalizer.MOD_SUPER, btnBuf, 0), "EV_MOUSE_BTN encoded");
        eq(readU16Le(btnBuf, 0), InputDpiNormalizer.EV_MOUSE_BTN, "EV_MOUSE_BTN kind");
        eq(readU16Le(btnBuf, 2), InputDpiNormalizer.MOD_SUPER, "EV_MOUSE_BTN mods");
        check(!InputDpiNormalizer.encodeMouseButtonEvent(-1, 1, 0, btnBuf, 0), "EV_MOUSE_BTN rejects negative button");
    }

    private static void testEscapeSinglePressConsume() {
        InputDpiNormalizer norm = new InputDpiNormalizer();
        check(!norm.isEscapeConsumedThisPress(), "ESC initially not consumed");
        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_REPEAT), "Stray ESC repeat ignored");
        check(!norm.isEscapeConsumedThisPress(), "Stray ESC repeat does not set latch");

        check(norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "First ESC press consumed");
        check(norm.isEscapeConsumedThisPress(), "ESC latch set after first press");
        check(norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_PRESS), "Suppress vanilla press");
        check(norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_REPEAT), "Suppress vanilla repeat");
        check(!norm.shouldSuppressVanillaEscape(InputDpiNormalizer.KEY_ACTION_RELEASE), "Do not suppress release");

        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "Duplicate ESC press rejected");
        check(!norm.tryConsumeEscapePress(), "Direct duplicate consume rejected");
        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_REPEAT), "ESC repeat while held rejected");

        // beginFrame must not clear ESC latch before release.
        norm.beginFrame();
        check(norm.isEscapeConsumedThisPress(), "beginFrame preserves ESC latch");

        check(!norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_RELEASE), "ESC release does not trigger close");
        check(!norm.isEscapeConsumedThisPress(), "ESC release clears latch");

        check(norm.onEscapeKeyEvent(InputDpiNormalizer.KEY_ACTION_PRESS), "Second ESC press after release consumed");
        norm.resetEscapeState();
        check(!norm.isEscapeConsumedThisPress(), "resetEscapeState clears latch");
    }

    private static void testInputHostFrameWrite() {
        InputDpiNormalizer norm = new InputDpiNormalizer();
        norm.updateGlfwViewport(2560, 1600, 1280, 800, 4);
        norm.updateGlfwMouse(100.0, 200.0);
        norm.setKeyMods(true, false, true, false);
        norm.updateModifierKey(InputDpiNormalizer.MOD_SUPER, true);
        norm.updateModifierKey(InputDpiNormalizer.MOD_SHIFT, false);
        eq(norm.getKeyModsMask(), InputDpiNormalizer.MOD_ALT | InputDpiNormalizer.MOD_SUPER, "Modifier update");

        // Use BIG_ENDIAN with non-zero position to ensure explicit LE writes never mutate buffer state.
        ByteBuffer buf = ByteBuffer.allocate(4096).order(ByteOrder.BIG_ENDIAN);
        buf.position(7);
        buf.limit(1024);
        // Pre-fill stale scroll deltas to prove writeToHostFrame clears them to 0.
        buf.putFloat(InputDpiNormalizer.HF_SCROLL_DY, 120.0f);
        norm.writeToHostFrame(buf, 0);
        eq(buf.position(), 7, "Buffer position preserved");
        eq(buf.limit(), 1024, "Buffer limit preserved");
        check(buf.order() == ByteOrder.BIG_ENDIAN, "Buffer order preserved");

        ByteBuffer tooSmall = ByteBuffer.allocate(4096);
        tooSmall.limit(100);
        boolean smallThrew = false;
        try {
            norm.writeToHostFrame(tooSmall, 0);
        } catch (IllegalArgumentException expected) {
            smallThrew = true;
        }
        check(smallThrew, "Buffer limit below MIN_HOST_FRAME_BYTES throws IllegalArgumentException");

        ByteBuffer le = buf.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        le.clear();
        eq(le.getInt(InputDpiNormalizer.HF_FB_WIDTH), 2560, "HF_FB_WIDTH");
        eq(le.getInt(InputDpiNormalizer.HF_FB_HEIGHT), 1600, "HF_FB_HEIGHT");
        eq(le.getInt(InputDpiNormalizer.HF_WIN_WIDTH), 2560, "HF_WIN_WIDTH");
        eq(le.getInt(InputDpiNormalizer.HF_WIN_HEIGHT), 1600, "HF_WIN_HEIGHT");
        eqf(le.getFloat(InputDpiNormalizer.HF_GUI_SCALE), 4.0f, "HF_GUI_SCALE");
        eqf(le.getFloat(InputDpiNormalizer.HF_MOUSE_X), 200.0f, "HF_MOUSE_X");
        eqf(le.getFloat(InputDpiNormalizer.HF_MOUSE_Y), 400.0f, "HF_MOUSE_Y");
        eqf(le.getFloat(InputDpiNormalizer.HF_SCROLL_DX), 0.0f, "HF_SCROLL_DX cleared");
        eqf(le.getFloat(InputDpiNormalizer.HF_SCROLL_DY), 0.0f, "HF_SCROLL_DY cleared");
        eq(le.get(InputDpiNormalizer.HF_KEY_MODS_MASK) & 0xFF, 0x0C, "HF_KEY_MODS_MASK");
    }

    private static void testRenderFrameSyncStateAndHostFrame() {
        RenderFrameSync sync = new RenderFrameSync();
        check(!sync.hasValidTextures(), "Initially textures are 0");
        sync.setTargets(3, 17, 29);
        check(sync.hasValidTextures(), "Valid texture handles detected");
        eq(sync.getMainFboId(), 3, "mainFboId");
        eq(sync.getTerrainAtlasTexId(), 17, "terrainAtlasTexId");
        eq(sync.getLightmapTexId(), 29, "lightmapTexId");

        eqf(RenderFrameSync.computeDepthFarFromRenderDistance(12), 768.0f, "depthFar 12 chunks = 768");
        eqf(RenderFrameSync.computeDepthFarFromRenderDistance(0), 64.0f, "depthFar min 1 chunk = 64");
        check(sync.setDepthRange(0.05f, 768.0f), "Valid depth range");
        check(!sync.setDepthRange(0.0f, 100.0f), "Reject zero depthNear");
        check(!sync.setDepthRange(10.0f, 10.0f), "Reject depthFar == depthNear");
        check(!sync.setDepthRange(0.05f, Float.NaN), "Reject NaN depthFar");
        eqf(sync.getDepthFar(), 768.0f, "depthFar unchanged after invalid call");

        sync.setEyeInWater(RenderFrameSync.EYE_IN_WATER);
        check(sync.isEyeInWater(), "eyeInWater nonzero");
        eq(sync.getEyeInWater(), 1, "eyeInWater == 1");
        sync.setEyeInWater(-5);
        eq(sync.getEyeInWater(), 0, "negative eyeInWater clamped to 0");
        sync.setEyeInWater(RenderFrameSync.EYE_IN_LAVA);

        check(sync.setCamera(10.5, 64.0, -20.25, 90.0f, -15.0f), "Initial camera");
        eqd(sync.getPrevCamX(), 10.5, "Initial prevCam equals initial cam");
        check(sync.setCamera(11.5, 65.0, -21.25, 95.0f, 120.0f), "Second camera");
        eqd(sync.getPrevCamX(), 10.5, "prevCam tracks prior frame cam");
        eqf(sync.getPitch(), 90.0f, "Pitch clamped to +90");
        check(!sync.setCamera(Double.NaN, 0.0, 0.0, 0.0f, 0.0f), "NaN camX rejected");
        eqd(sync.getCamX(), 11.5, "camX preserved after NaN reject");

        check(sync.setFovDeg(80.0f), "Base FOV 80");
        check(sync.setPartialTick(1.5f), "partialTick clamped");
        eqf(sync.getPartialTick(), 1.0f, "partialTick <= 1.0");
        check(!sync.setPartialTick(Float.NaN), "NaN partialTick rejected");

        float[] mv = new float[16];
        float[] proj = new float[16];
        float[] vp = new float[16];
        for (int i = 0; i < 16; i++) {
            mv[i] = i + 1.0f;
            proj[i] = (i + 1) * 2.0f;
            vp[i] = (i + 1) * 3.0f;
        }
        check(sync.setModelView(mv), "Valid modelView");
        check(sync.setProjection(proj), "Valid projection");
        check(sync.setViewProj(vp), "Valid viewProj");
        mv[0] = 999.0f;
        eqf(sync.getModelViewCopy()[0], 1.0f, "Defensive copy on setModelView");

        float[] badMat = Arrays.copyOf(proj, 16);
        badMat[15] = Float.POSITIVE_INFINITY;
        check(!sync.setProjection(badMat), "Non-finite matrix rejected");
        eqf(sync.getProjectionCopy()[15], 32.0f, "Projection unchanged after rejection");

        Snapshot snap = sync.toImmutableSnapshot();
        sync.setTargets(99, 99, 99);
        eq(snap.terrainAtlasTexId, 17, "Snapshot is immutable");
        eqf(snap.getViewProjCopy()[15], 48.0f, "Snapshot preserves viewProj");

        sync.setTargets(3, 17, 29);
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        sync.writeToHostFrame(frame, 0);
        eqf(frame.getFloat(RenderFrameSync.HF_PARTIAL_TICK), 1.0f, "HF_PARTIAL_TICK");
        eqf(frame.getFloat(RenderFrameSync.HF_FOV_DEG), 80.0f, "HF_FOV_DEG");
        eq(frame.getInt(RenderFrameSync.HF_MAIN_FBO_ID), 3, "HF_MAIN_FBO_ID");
        eq(frame.getInt(RenderFrameSync.HF_LIGHTMAP_TEX_ID), 29, "HF_LIGHTMAP_TEX_ID");
        eq(frame.getInt(RenderFrameSync.HF_TERRAIN_ATLAS_TEX), 17, "HF_TERRAIN_ATLAS_TEX");
        eqd(frame.getDouble(RenderFrameSync.HF_CAM_POS), 11.5, "HF_CAM_POS.x");
        eqd(frame.getDouble(RenderFrameSync.HF_PREV_CAM_POS), 10.5, "HF_PREV_CAM_POS.x");
        eqf(frame.getFloat(RenderFrameSync.HF_CAM_YAW), 95.0f, "HF_CAM_YAW");
        eqf(frame.getFloat(RenderFrameSync.HF_CAM_PITCH), 90.0f, "HF_CAM_PITCH");
        eq(frame.getInt(RenderFrameSync.HF_EYE_IN_WATER), RenderFrameSync.EYE_IN_LAVA, "HF_EYE_IN_WATER");
        eqf(frame.getFloat(RenderFrameSync.HF_DEPTH_FAR), 768.0f, "HF_DEPTH_FAR");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_MV), 1.0f, "HF_GBUFFER_MV[0]");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_PROJ + 60), 32.0f, "HF_GBUFFER_PROJ[15]");
        eqf(frame.getFloat(RenderFrameSync.UBO_CAM_POS), 11.5f, "UBO_CAM_POS.x");
        eqf(frame.getFloat(RenderFrameSync.UBO_NEAR_PLANE), 0.05f, "UBO_NEAR_PLANE");
        eqf(frame.getFloat(RenderFrameSync.UBO_FAR_PLANE), 768.0f, "UBO_FAR_PLANE");

        sync.reset();
        eq(sync.getTerrainAtlasTexId(), 0, "reset clears terrainAtlasTexId");
        eqf(sync.getModelViewCopy()[0], 1.0f, "reset restores identity");
    }

    private static void testCameraOverrideAndFiniteGuards() {
        RenderFrameSync sync = new RenderFrameSync();
        sync.setCamera(1.0, 2.0, 3.0, 10.0f, 20.0f);
        sync.setFovDeg(80.0f);

        // Inactive override leaves camera untouched.
        check(!sync.applyCameraOverride(new CameraOverride(false, 50.0, 60.0, 70.0, 0.0f, 0.0f, 0.5f)),
                "Inactive override not applied");
        eqd(sync.getCamX(), 1.0, "camX unchanged for inactive override");

        // Every NaN/Inf/non-positive FOV field must fail closed without touching state.
        CameraOverride[] invalid = {
            new CameraOverride(true, Double.NaN, 2.0, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, Double.POSITIVE_INFINITY, 2.0, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, Double.NEGATIVE_INFINITY, 3.0, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, Double.NaN, 0.0f, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, Float.NaN, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, Float.POSITIVE_INFINITY, 0.0f, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, Float.NEGATIVE_INFINITY, 1.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, Float.NaN),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, Float.POSITIVE_INFINITY),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, 0.0f),
            new CameraOverride(true, 1.0, 2.0, 3.0, 0.0f, 0.0f, -1.0f)
        };
        for (int i = 0; i < invalid.length; i++) {
            check(!invalid[i].isValid(), "Invalid override #" + i);
            check(!sync.applyCameraOverride(invalid[i]), "Override #" + i + " rejected");
            eqd(sync.getCamX(), 1.0, "camX untouched after invalid #" + i);
            eqd(sync.getCamY(), 2.0, "camY untouched after invalid #" + i);
            eqd(sync.getCamZ(), 3.0, "camZ untouched after invalid #" + i);
            eqf(sync.getYaw(), 10.0f, "yaw untouched after invalid #" + i);
            eqf(sync.getPitch(), 20.0f, "pitch untouched after invalid #" + i);
            eqf(sync.getFovScale(), 1.0f, "fovScale untouched after invalid #" + i);
            check(!sync.isCameraOverrideActive(), "override remains inactive after invalid #" + i);
        }

        // Valid override updates camera and clamps pitch and FOV scale.
        CameraOverride valid = new CameraOverride(true, 100.0, 75.5, -42.0, 180.0f, -140.0f, 0.25f);
        check(sync.applyCameraOverride(valid), "Valid override applied");
        check(sync.isCameraOverrideActive(), "override active");
        eqd(sync.getCamX(), 100.0, "override camX");
        eqd(sync.getCamY(), 75.5, "override camY");
        eqd(sync.getCamZ(), -42.0, "override camZ");
        eqf(sync.getYaw(), 180.0f, "override yaw");
        eqf(sync.getPitch(), -90.0f, "override pitch clamped to -90");
        eqf(sync.getFovScale(), 0.25f, "override fovScale");
        eqf(sync.getEffectiveFovDeg(), 20.0f, "effective FOV = 80 * 0.25 = 20");

        // HostFrame override read/apply (both FOV-only and full OUT_CAMERA_OVERRIDE).
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, 0);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.5f);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "FOV-only frame leaves freecam inactive");
        eqf(sync.getFovScale(), 0.5f, "FOV-only scale applied");
        eqf(sync.getEffectiveFovDeg(), 40.0f, "effective FOV = 80 * 0.5");

        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, RenderFrameSync.OUT_CAMERA_OVERRIDE);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 1);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 7.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 8, 8.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 16, 9.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, -45.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH + 4, 30.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 10.0f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "HostFrame OUT_CAMERA_OVERRIDE applied");
        eqd(sync.getCamX(), 7.0, "HostFrame freecam X");
        eqf(sync.getYaw(), -45.0f, "HostFrame freecam yaw");
        eqf(sync.getPitch(), 30.0f, "HostFrame freecam pitch");
        eqf(sync.getFovScale(), 4.0f, "HostFrame fovScale clamped to MAX_FOV_SCALE 4.0");
        eqf(sync.getEffectiveFovDeg(), 179.0f, "effective FOV clamped to 179");
    }

    private static void testSoundCommandQueueClampAndDispatch() {
        SoundCommandQueue q = new SoundCommandQueue();
        eq(q.capacity(), 256, "SoundCommandQueue capacity 256");
        check(q.isEmpty(), "Queue starts empty");

        byte[] p1 = new byte[32];
        SoundCommandQueue.encodePayload(
                0x1122334455667788L,
                42L,
                1.5f,
                64.0f,
                -3.25f,
                99.0f,
                0.01f,
                p1,
                0);
        int flags1 = SoundCommandQueue.packFlags(true, false, false, true, SoundCommandQueue.CATEGORY_BLOCKS);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, flags1, p1), "Enqueue CMD_SOUND");

        byte[] p2 = new byte[32];
        SoundCommandQueue.encodePayload(
                0xCAFEBABEDEADBEEFL,
                0L,
                0.0f,
                0.0f,
                0.0f,
                -2.0f,
                50.0f,
                p2,
                0);
        // Raw flags with category nibble 15 (should clamp to 9 = voice).
        int flags2 = 15 << SoundCommandQueue.SOUND_CATEGORY_SHIFT;
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, flags2, p2), "Enqueue CMD_PLAY_SOUND_OGG");

        byte[] p3 = new byte[32];
        SoundCommandQueue.encodePayload(
                0L,
                0L,
                Float.NaN,
                Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY,
                1.0f,
                1.0f,
                p3,
                0);
        int flags3 = SoundCommandQueue.SOUND_STOP;
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, flags3, p3), "STOP accepts/sanitizes non-finite pos");

        List<SoundCommand> out = new ArrayList<>();
        eq(q.drain(out::add), 3, "Drained 3 commands in FIFO order");
        eq(out.size(), 3, "Received 3 commands");
        check(q.isEmpty(), "Queue empty after drain");
        eq(q.getDispatchedCount(), 3L, "dispatchedCount == 3");

        SoundCommand c1 = out.get(0);
        eq(c1.opcode, SoundCommandQueue.CMD_SOUND, "c1 opcode");
        eq(c1.soundHash, 0x1122334455667788L, "c1 soundHash");
        eq(c1.voiceId, 42L, "c1 voiceId");
        eq(c1.category, SoundCommandQueue.CATEGORY_BLOCKS, "c1 category BLOCKS");
        eqf(c1.x, 1.5f, "c1 x");
        eqf(c1.y, 64.0f, "c1 y");
        eqf(c1.z, -3.25f, "c1 z");
        eqf(c1.volume, 4.0f, "c1 volume clamped to 4.0");
        eqf(c1.pitch, 0.25f, "c1 pitch clamped to 0.25");
        check(c1.relative && c1.loop && !c1.update && !c1.stop && !c1.oggAsset, "c1 flags");

        SoundCommand c2 = out.get(1);
        eq(c2.opcode, SoundCommandQueue.CMD_PLAY_SOUND_OGG, "c2 opcode OGG");
        check(c2.oggAsset && c2.isOneShot(), "c2 ogg one-shot");
        eq(c2.category, 9, "c2 category clamped 15 -> 9");
        eqf(c2.volume, 0.0f, "c2 volume clamped to 0.0");
        eqf(c2.pitch, 4.0f, "c2 pitch clamped to 4.0");

        SoundCommand c3 = out.get(2);
        check(c3.stop && c3.isStopAll(), "c3 stop all");
        eqf(c3.x, 0.0f, "c3 NaN x sanitized to 0");
        eqf(c3.y, 0.0f, "c3 Inf y sanitized to 0");
        eqf(c3.z, 0.0f, "c3 -Inf z sanitized to 0");

        // Reject invalid payloads and non-finite coordinates on play/update.
        check(!q.enqueue(99, 0, p1), "Unknown opcode rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, new byte[31]), "Short payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, null), "Null payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p3), "Play with NaN pos rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_UPDATE, p3),
                "Update with NaN pos rejected");
        eq(q.getRejectedCount(), 5L, "rejectedCount == 5");
        eq(q.size(), 0, "Rejected commands not queued");

        for (int cat = 0; cat <= 9; cat++) {
            check(!SoundCommandQueue.categoryName(cat).isEmpty(), "categoryName non-empty for " + cat);
        }
    }

    private static void testSoundCommandQueueBoundsErrorsAndConcurrency() throws Exception {
        SoundCommandQueue q = new SoundCommandQueue();
        byte[] payload = new byte[32];
        for (int i = 0; i < 256; i++) {
            SoundCommandQueue.encodePayload((long) i, 0L, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, payload, 0);
            check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, payload), "Enqueue #" + i + " within 256 cap");
        }
        check(q.isFull(), "Queue is full at 256");
        SoundCommandQueue.encodePayload(999L, 0L, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, payload, 0);
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, payload), "257th enqueue dropped");
        eq(q.getDroppedCount(), 1L, "droppedCount == 1");

        // Partial drain preserves strict FIFO order.
        List<Long> seen = new ArrayList<>();
        eq(q.drain(cmd -> seen.add(Long.valueOf(cmd.soundHash)), 10), 10, "Partial drain 10");
        for (int i = 0; i < 10; i++) {
            eq(seen.get(i).longValue(), (long) i, "FIFO index " + i);
        }
        eq(q.size(), 246, "246 remaining after partial drain");

        // Callback exception propagates without discarding remaining entries.
        boolean threw = false;
        try {
            q.drain(cmd -> {
                if (cmd.soundHash == 10L) {
                    throw new IllegalStateException("boom");
                }
            }, 5);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "Callback exception propagated");
        eq(q.size(), 245, "Remaining 245 entries intact after callback exception");

        // Drain rest and verify 11..255 (never 999).
        List<Long> rest = new ArrayList<>();
        eq(q.drain(cmd -> rest.add(Long.valueOf(cmd.soundHash))), 245, "Drain remaining 245");
        eq(rest.get(0).longValue(), 11L, "First remaining is 11");
        eq(rest.get(244).longValue(), 255L, "Last remaining is 255");

        boolean nullThrew = false;
        try {
            q.drain(null);
        } catch (IllegalArgumentException expected) {
            nullThrew = true;
        }
        check(nullThrew, "Null player throws IllegalArgumentException");

        // Wrap-around + clear.
        for (int i = 0; i < 20; i++) {
            SoundCommandQueue.encodePayload((long) i, 0L, 0.0f, 0.0f, 0.0f, 1.0f, 1.0f, payload, 0);
            check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, payload), "Wrap-around enqueue #" + i);
        }
        q.clear();
        check(q.isEmpty(), "Queue empty after clear");

        // Multi-thread producer enqueue sanity check.
        int threads = 4;
        int perThread = 50;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger accepted = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            Thread worker = new Thread(() -> {
                byte[] local = new byte[32];
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        SoundCommandQueue.encodePayload(
                                (long) (tid * 1000 + i), 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, local, 0);
                        if (q.enqueue(SoundCommandQueue.CMD_SOUND, 0, local)) {
                            accepted.incrementAndGet();
                        }
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
            worker.start();
        }
        start.countDown();
        done.await();
        eq(accepted.get(), 200, "All 200 concurrent enqueues accepted within 256 cap");
        AtomicInteger drained = new AtomicInteger();
        eq(q.drain(cmd -> drained.incrementAndGet()), 200, "All 200 drained");
        eq(drained.get(), 200, "Callback count matches drained count");
    }

    private static int readU16Le(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static int readI32Le(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void eq(long actual, long expected, String msg) {
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void eqf(float actual, float expected, String msg) {
        if (Float.floatToIntBits(actual) != Float.floatToIntBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }

    private static void eqd(double actual, double expected, String msg) {
        if (Double.doubleToLongBits(actual) != Double.doubleToLongBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }
}
