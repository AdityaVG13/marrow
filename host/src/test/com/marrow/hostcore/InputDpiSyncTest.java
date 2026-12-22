package com.marrow.hostcore;

import com.marrow.hostcore.InputDpiNormalizer.MousePos;
import com.marrow.hostcore.InputDpiNormalizer.Viewport;
import com.marrow.hostcore.RenderFrameSync.CameraOverride;
import com.marrow.hostcore.RenderFrameSync.Snapshot;
import com.marrow.hostcore.SoundCommandQueue.DispatchResult;
import com.marrow.hostcore.SoundCommandQueue.LwjglOpenAlBackend;
import com.marrow.hostcore.SoundCommandQueue.MinecraftSoundDispatcher;
import com.marrow.hostcore.SoundCommandQueue.OpenAlBackend;
import com.marrow.hostcore.SoundCommandQueue.OpenAlSourcePool;
import com.marrow.hostcore.SoundCommandQueue.PcmAudio;
import com.marrow.hostcore.SoundCommandQueue.SoundCommand;
import com.marrow.hostcore.SoundCommandQueue.SoundDispatcher;
import com.marrow.hostcore.SoundCommandQueue.SoundPlayer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
        testRejectedHostFrameClearsStaleCameraOverride();
        testSoundCommandQueueClampAndDispatch();
        testSoundCommandQueueBoundsErrorsAndConcurrency();
        testSoundDispatcherMockAndCounters();
        testOpenAlSourcePoolCapLruNoContextAndShutdown();
        testMinecraftSoundDispatcherSymbolTableBinding();
        testNonFiniteDpiAndSoundQueueHardening();
        testAuditOpenAlUpdateAndVoiceCleanup();
        testAuditReentrantEvictionAndExplicitStop();
        testAuditReentrantAndConcurrentStopCoalescing();
        testAuditFailedStopDisplacedHandleRetention();
        testAuditRetryCapacityReservationOnInFlightStop();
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

        eq(RenderFrameSync.HF_RENDER_DISTANCE, 0x1F8, "HF_RENDER_DISTANCE offset == 0x1F8");
        eq(RenderFrameSync.HF_RENDER_DISTANCE, (int) HostAbi.HF_RENDER_DISTANCE,
                "HF_RENDER_DISTANCE matches HostAbi");
        eqf(sync.getRenderDistanceBlocks(), 0.0f, "renderDistanceBlocks default == 0");
        sync.setRenderDistanceBlocks(192.0f);
        eqf(sync.getRenderDistanceBlocks(), 192.0f, "renderDistanceBlocks positive value");
        float[] badRenderDistances = new float[] {
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.0f, -0.0f, -16.0f
        };
        for (int i = 0; i < badRenderDistances.length; i++) {
            sync.setRenderDistanceBlocks(192.0f);
            sync.setRenderDistanceBlocks(badRenderDistances[i]);
            eq(Float.floatToRawIntBits(sync.getRenderDistanceBlocks()), 0,
                    "renderDistanceBlocks sanitized to +0.0f for index " + i);
        }
        sync.setRenderDistanceBlocks(192.0f);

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
        eqf(snap.renderDistanceBlocks, 192.0f, "Snapshot preserves renderDistanceBlocks");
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
        eqf(frame.getFloat(RenderFrameSync.HF_RENDER_DISTANCE), 192.0f, "HF_RENDER_DISTANCE");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_MV), 1.0f, "HF_GBUFFER_MV[0]");
        eqf(frame.getFloat(RenderFrameSync.HF_GBUFFER_PROJ + 60), 32.0f, "HF_GBUFFER_PROJ[15]");
        eqf(frame.getFloat(RenderFrameSync.UBO_CAM_POS), 11.5f, "UBO_CAM_POS.x");
        eqf(frame.getFloat(RenderFrameSync.UBO_NEAR_PLANE), 0.05f, "UBO_NEAR_PLANE");
        eqf(frame.getFloat(RenderFrameSync.UBO_FAR_PLANE), 768.0f, "UBO_FAR_PLANE");

        sync.setRenderDistanceBlocks(Float.NaN);
        sync.writeToHostFrame(frame, 0);
        eq(frame.getInt(RenderFrameSync.HF_RENDER_DISTANCE), 0, "HF_RENDER_DISTANCE sanitized NaN -> +0.0f");
        sync.setRenderDistanceBlocks(256.0f);
        sync.reset();
        eqf(sync.getRenderDistanceBlocks(), 0.0f, "reset clears renderDistanceBlocks");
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

        // Unchanged active HostFrame override reuses the existing immutable CameraOverride instance.
        CameraOverride beforeReuse = sync.getActiveOverride();
        check(sync.applyOverridesFromHostFrame(frame, 0), "repeated HostFrame override succeeds");
        check(sync.getActiveOverride() == beforeReuse, "unchanged HostFrame override reuses instance");

        // Already-clamped CameraOverride instance is reused directly by applyCameraOverride.
        CameraOverride clamped = new CameraOverride(true, 1.0, 2.0, 3.0, 4.0f, 5.0f, 1.5f);
        check(sync.applyCameraOverride(clamped), "clamped override applied");
        check(sync.getActiveOverride() == clamped, "already-clamped override reused directly");

        // Deactivating clears override back to CameraOverride.INACTIVE.
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "inactive HostFrame override returns false");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "inactive override returns INACTIVE singleton");
        check(!sync.isCameraOverrideActive(), "cameraOverrideActive cleared");

        // Overflow-safe bounds checks on HostFrame read/write.
        ByteBuffer tinyRead = ByteBuffer.allocate(RenderFrameSync.MIN_HOST_FRAME_READ_BYTES - 1);
        ByteBuffer tinyWrite = ByteBuffer.allocate(RenderFrameSync.MIN_HOST_FRAME_WRITE_BYTES - 1);
        boolean threw = false;
        try { sync.applyOverridesFromHostFrame(tinyRead, 0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "tiny read buffer rejected");
        threw = false;
        try { sync.applyOverridesFromHostFrame(frame, -1); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "negative read offset rejected");
        threw = false;
        try { sync.applyOverridesFromHostFrame(frame, Integer.MAX_VALUE); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "Integer.MAX_VALUE read offset rejected");
        threw = false;
        try { sync.writeToHostFrame(tinyWrite, 0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "tiny write buffer rejected");
        threw = false;
        try { sync.writeToHostFrame(frame, Integer.MAX_VALUE); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "Integer.MAX_VALUE write offset rejected");
    }

    private static void testRejectedHostFrameClearsStaleCameraOverride() {
        RenderFrameSync sync = new RenderFrameSync();
        sync.setFovDeg(80.0f);
        ByteBuffer frame = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);

        // Apply a valid active freecam frame.
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, RenderFrameSync.OUT_CAMERA_OVERRIDE);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 1);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 10.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 8, 20.0);
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS + 16, 30.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, 15.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH + 4, -10.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.5f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "valid active freecam frame applied");
        check(sync.isCameraOverrideActive(), "override active after valid frame");
        eqf(sync.getFovScale(), 0.5f, "fovScale set to 0.5");

        // Active frame with NaN yaw and a different valid FOV scale is rejected, keeps prior FOV scale, and clears override.
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, Float.NaN);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 2.0f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "NaN yaw active frame rejected");
        eqf(sync.getFovScale(), 0.5f, "rejected active frame leaves fovScale unchanged");
        eqd(sync.getCamX(), 10.0, "rejected active frame leaves camX unchanged");
        eqf(sync.getYaw(), 15.0f, "rejected active frame leaves yaw unchanged");
        eqf(sync.getPitch(), -10.0f, "rejected active frame leaves pitch unchanged");
        check(!sync.isCameraOverrideActive(), "rejected active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "rejected active frame clears activeOverride");

        // Re-activate, then reject on invalid position with a different valid FOV scale.
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, 25.0f);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.75f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated valid freecam frame");
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, Double.POSITIVE_INFINITY);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 1.5f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "infinite X active frame rejected");
        eqf(sync.getFovScale(), 0.75f, "infinite X active frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "infinite X active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "infinite X active frame clears activeOverride");

        // Re-activate, then reject on non-positive FOV scale with valid pose.
        frame.putDouble(RenderFrameSync.HF_OUT_FREECAM_POS, 12.0);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.8f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated valid freecam frame before bad FOV");
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.0f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "zero FOV active frame rejected");
        eqf(sync.getFovScale(), 0.8f, "zero FOV active frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "zero FOV active frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "zero FOV active frame clears activeOverride");

        // FOV-only frame still applies valid scale even if unused freecam pose holds NaN, and clears active override.
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 0.9f);
        check(sync.applyOverridesFromHostFrame(frame, 0), "re-activated before FOV-only frame");
        frame.putInt(RenderFrameSync.HF_OUT_FLAGS, 0);
        frame.putInt(RenderFrameSync.HF_OUT_FREECAM_ACTIVE, 0);
        frame.putFloat(RenderFrameSync.HF_OUT_FREECAM_YAW_PITCH, Float.NaN);
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, 1.25f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "FOV-only frame returns false");
        eqf(sync.getFovScale(), 1.25f, "FOV-only frame updates fovScale despite NaN unused pose");
        check(!sync.isCameraOverrideActive(), "FOV-only frame clears cameraOverrideActive");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "FOV-only frame clears activeOverride");

        // FOV-only frame with invalid scale leaves prior scale unchanged and keeps override cleared.
        frame.putFloat(RenderFrameSync.HF_OUT_FOV_SCALE, -0.5f);
        check(!sync.applyOverridesFromHostFrame(frame, 0), "invalid FOV-only frame returns false");
        eqf(sync.getFovScale(), 1.25f, "invalid FOV-only frame leaves fovScale unchanged");
        check(!sync.isCameraOverrideActive(), "invalid FOV-only frame leaves cameraOverrideActive false");
        check(sync.getActiveOverride() == CameraOverride.INACTIVE, "invalid FOV-only frame leaves activeOverride INACTIVE");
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

    private static void testSoundDispatcherMockAndCounters() {
        HostDiagRing diag = new HostDiagRing(64, 0L);
        SoundCommandQueue q = new SoundCommandQueue(diag);
        check(q.getDiagRing() == diag, "getDiagRing matches constructor");

        // Bad-length and out-of-bounds payloads rejected and counted.
        byte[] valid = new byte[32];
        SoundCommandQueue.encodePayload(101L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, valid, 0);
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, null), "null payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, new byte[0]), "0-byte payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, new byte[1]), "1-byte payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, new byte[31]), "31-byte payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, new byte[16]), "16-byte ogg payload rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid, -1, 32), "negative offset rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid, 0, -1), "negative length rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid, 1, 32), "offset+length overflow rejected");
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid, Integer.MAX_VALUE, 32), "max offset rejected");
        check(!q.enqueue(999, 0, valid), "unknown opcode rejected");
        eq(q.getRejectedCount(), 10L, "rejectedCount == 10 for bad-length/opcode");

        // NaN / +Inf / -Inf rejected on every axis for non-stop commands.
        float[] badFloats = new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY };
        byte[] badPos = new byte[32];
        for (int i = 0; i < badFloats.length; i++) {
            SoundCommandQueue.encodePayload(1L, 0L, badFloats[i], 0.0f, 0.0f, 1.0f, 1.0f, badPos, 0);
            check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, badPos), "non-finite x rejected #" + i);
            SoundCommandQueue.encodePayload(1L, 0L, 0.0f, badFloats[i], 0.0f, 1.0f, 1.0f, badPos, 0);
            check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, badPos), "non-finite y rejected #" + i);
            SoundCommandQueue.encodePayload(1L, 0L, 0.0f, 0.0f, badFloats[i], 1.0f, 1.0f, badPos, 0);
            check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, badPos), "non-finite z rejected #" + i);
        }
        eq(q.getRejectedCount(), 19L, "rejectedCount == 19 after NaN/Inf coords");

        // Enqueue 6 commands: positioned, UI, no-context, failed, throwing, after-throw.
        byte[] p = new byte[32];
        SoundCommandQueue.encodePayload(10L, 1L, 12.5f, 65.0f, -8.0f, 10.0f, 0.05f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(false, false, false, false, SoundCommandQueue.CATEGORY_BLOCKS), p),
                "enqueue positioned");

        SoundCommandQueue.encodePayload(20L, 0L, 0.0f, 0.0f, 0.0f, -5.0f, 99.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(false, false, false, true, SoundCommandQueue.CATEGORY_MASTER), p),
                "enqueue UI");

        SoundCommandQueue.encodePayload(30L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue no-context");

        SoundCommandQueue.encodePayload(40L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue failed");

        SoundCommandQueue.encodePayload(50L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue throwing");

        SoundCommandQueue.encodePayload(60L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue after-throw");

        final List<SoundCommand> seen = new ArrayList<SoundCommand>();
        final AtomicInteger shutdownCalls = new AtomicInteger();
        SoundDispatcher mock = new SoundDispatcher() {
            @Override
            public DispatchResult dispatch(SoundCommand cmd) {
                seen.add(cmd);
                if (cmd.soundHash == 30L) {
                    return DispatchResult.DROPPED_NO_CONTEXT;
                }
                if (cmd.soundHash == 40L) {
                    return DispatchResult.FAILED;
                }
                if (cmd.soundHash == 50L) {
                    throw new IllegalStateException("mock boom");
                }
                return DispatchResult.DISPATCHED;
            }

            @Override
            public void shutdown() {
                shutdownCalls.incrementAndGet();
            }
        };

        // Pass SoundDispatcher through SoundPlayer drain() (as HostCoreRuntime does).
        SoundPlayer asPlayer = mock;
        int okCount = q.drain(asPlayer);
        eq(okCount, 3, "drain(SoundDispatcher) returns 3 DISPATCHED");
        eq(seen.size(), 6, "all 6 commands visited even after throw");
        check(q.isEmpty(), "queue empty after dispatch");
        eq(q.getDispatchedCount(), 3L, "dispatchedCount == 3");
        eq(q.getDroppedNoContextCount(), 1L, "droppedNoContextCount == 1");
        eq(q.getFailedCount(), 2L, "failedCount == 2 (FAILED + throw)");

        // Verify positioned vs UI flags and volume/pitch clamping.
        SoundCommand positioned = seen.get(0);
        check(!positioned.relative, "first command is positioned");
        eq(positioned.category, SoundCommandQueue.CATEGORY_BLOCKS, "positioned category BLOCKS");
        eqf(positioned.x, 12.5f, "positioned x");
        eqf(positioned.y, 65.0f, "positioned y");
        eqf(positioned.z, -8.0f, "positioned z");
        eqf(positioned.volume, 4.0f, "volume clamped to MAX_VOLUME 4.0");
        eqf(positioned.pitch, 0.25f, "pitch clamped to MIN_PITCH 0.25");

        SoundCommand ui = seen.get(1);
        check(ui.relative, "second command is UI/relative");
        eqf(ui.volume, 0.0f, "negative volume clamped to 0.0");
        eqf(ui.pitch, 4.0f, "high pitch clamped to 4.0");

        // Verify HostDiagRing logged throw error and failure/no-context entries.
        check(hasDiagCode(diag, "SOUND_DISPATCH_ERROR"), "HostDiagRing recorded SOUND_DISPATCH_ERROR");
        check(hasDiagCode(diag, "SOUND_DISPATCH_FAILED"), "HostDiagRing recorded SOUND_DISPATCH_FAILED");
        check(hasDiagCode(diag, "SOUND_NO_CONTEXT"), "HostDiagRing recorded SOUND_NO_CONTEXT");

        // Installed default dispatcher + 0-arg drain() + shutdown().
        q.setDispatcher(mock);
        check(q.getDispatcher() == mock, "getDispatcher matches");
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid), "enqueue for default drain");
        eq(q.drain(), 1, "0-arg drain() dispatches 1");
        eq(q.getDispatchedCount(), 4L, "dispatchedCount == 4");

        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, valid), "enqueue pending before shutdown");
        q.shutdown();
        check(q.isEmpty(), "shutdown clears pending queue");
        eq(shutdownCalls.get(), 1, "shutdown invokes dispatcher.shutdown()");

        // Null dispatcher rejected.
        boolean nullDispatcherThrew = false;
        try {
            q.dispatch(null);
        } catch (IllegalArgumentException expected) {
            nullDispatcherThrew = true;
        }
        check(nullDispatcherThrew, "dispatch(null) throws IllegalArgumentException");

        // Directly constructed non-finite SoundCommand rejected by MinecraftSoundDispatcher.
        HostDiagRing directDiag = new HostDiagRing(32, 0L);
        MockOpenAlBackend al = new MockOpenAlBackend();
        MinecraftSoundDispatcher direct = MinecraftSoundDispatcher.forOpenAl(al, directDiag);
        SoundCommand[] nonFinite = new SoundCommand[] {
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 1L, 0L, 0, Float.NaN, 0f, 0f, 1f, 1f, false, false, false, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 1L, 0L, 0, 0f, 0f, 0f, Float.NaN, 1f, false, false, false, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 1L, 0L, 0, 0f, 0f, 0f, 1f, Float.POSITIVE_INFINITY, false, false, false, false),
            new SoundCommand(SoundCommandQueue.CMD_SOUND, 0, 1L, 0L, 0, 0f, Float.NEGATIVE_INFINITY, 0f, 1f, 1f, false, false, false, false)
        };
        for (int i = 0; i < nonFinite.length; i++) {
            check(direct.dispatch(nonFinite[i]) == DispatchResult.FAILED, "direct non-finite #" + i + " fails");
        }
        check(direct.dispatch(null) == DispatchResult.FAILED, "direct null command fails");
        eq(direct.getFailedCount(), 5L, "direct failedCount == 5");
        check(hasDiagCode(directDiag, "SOUND_CMD_NON_FINITE"), "directDiag logged SOUND_CMD_NON_FINITE");
        direct.shutdown();
    }

    private static void testOpenAlSourcePoolCapLruNoContextAndShutdown() {
        eq(SoundCommandQueue.MAX_CONCURRENT_SOURCES, 16, "MAX_CONCURRENT_SOURCES == 16");

        // Binding LWJGL OpenAL on a headless JVM without LWJGL must return null cleanly.
        HostDiagRing bindDiag = new HostDiagRing(16, 0L);
        LwjglOpenAlBackend unbound = LwjglOpenAlBackend.bind(InputDpiSyncTest.class.getClassLoader(), bindDiag);
        check(unbound == null, "LwjglOpenAlBackend.bind returns null without LWJGL on classpath");

        // No-context graceful skip (never invokes AL10).
        HostDiagRing diag = new HostDiagRing(128, 0L);
        MockOpenAlBackend al = new MockOpenAlBackend();
        al.hasContext = false;
        MinecraftSoundDispatcher dispatcher = MinecraftSoundDispatcher.forOpenAl(al, diag);
        PcmAudio pcm1 = PcmAudio.ofPcm16(1, 44100, new byte[64]);
        dispatcher.registerPcmAsset(100L, pcm1);
        check(!dispatcher.isContextAvailable(), "isContextAvailable false without ALC context");

        SoundCommandQueue q = new SoundCommandQueue(diag);
        byte[] payload = new byte[32];
        SoundCommandQueue.encodePayload(100L, 1L, 3.0f, 4.0f, 5.0f, 1.0f, 1.0f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, payload), "enqueue ogg without context");
        eq(q.dispatch(dispatcher), 0, "0 dispatched without ALC context");
        eq(q.getDroppedNoContextCount(), 1L, "queue droppedNoContextCount == 1");
        eq(dispatcher.getDroppedNoContextCount(), 1L, "dispatcher droppedNoContextCount == 1");
        eq(al.genSourceCalls, 0, "no alGenSources called without context");
        eq(al.genBufferCalls, 0, "no alGenBuffers called without context");
        eq(al.sourcePlayCalls, 0, "no alSourcePlay called without context");

        // Stop without context also skips gracefully without calling AL10.
        SoundCommandQueue.encodePayload(0L, 0L, 0f, 0f, 0f, 1f, 1f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_STOP, payload),
                "enqueue stop without context");
        eq(q.dispatch(dispatcher), 0, "stop dropped without context");
        eq(q.getDroppedNoContextCount(), 2L, "droppedNoContextCount == 2");
        eq(al.sourceStopCalls, 0, "no alSourceStop called without context");

        // Activate OpenAL context and test positioned vs UI parameters + clamping.
        al.hasContext = true;
        check(dispatcher.isContextAvailable(), "isContextAvailable true with ALC context");

        SoundCommand rawPos = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 100L, 1L, SoundCommandQueue.CATEGORY_BLOCKS,
                10.0f, 64.0f, -20.0f, 9.0f, 0.1f, false, true, false, false);
        check(dispatcher.dispatch(rawPos) == DispatchResult.DISPATCHED, "play positioned ogg");
        int src1 = al.lastPlayedSource;
        check(al.lastBufferWasDirect, "alBufferData received direct ByteBuffer");
        eq(al.intParam(src1, SoundCommandQueue.AL_SOURCE_RELATIVE), SoundCommandQueue.AL_FALSE, "pos relative=FALSE");
        eqf(al.posX(src1), 10.0f, "pos X");
        eqf(al.posY(src1), 64.0f, "pos Y");
        eqf(al.posZ(src1), -20.0f, "pos Z");
        eqf(al.floatParam(src1, SoundCommandQueue.AL_GAIN), 4.0f, "AL_GAIN clamped to 4.0");
        eqf(al.floatParam(src1, SoundCommandQueue.AL_PITCH), 0.25f, "AL_PITCH clamped to 0.25");
        eq(al.intParam(src1, SoundCommandQueue.AL_LOOPING), SoundCommandQueue.AL_TRUE, "AL_LOOPING=TRUE");
        eqf(al.floatParam(src1, SoundCommandQueue.AL_ROLLOFF_FACTOR), 1.0f, "positioned rolloff=1.0");

        SoundCommand rawUi = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_UI_2D, 100L, 2L,
                SoundCommandQueue.CATEGORY_MASTER, 99.0f, 99.0f, 99.0f, 0.5f, 8.0f, true, false, false, false);
        check(dispatcher.dispatch(rawUi) == DispatchResult.DISPATCHED, "play UI ogg");
        int src2 = al.lastPlayedSource;
        eq(al.intParam(src2, SoundCommandQueue.AL_SOURCE_RELATIVE), SoundCommandQueue.AL_TRUE, "UI relative=TRUE");
        eqf(al.posX(src2), 0.0f, "UI pos X zeroed");
        eqf(al.posY(src2), 0.0f, "UI pos Y zeroed");
        eqf(al.posZ(src2), 0.0f, "UI pos Z zeroed");
        eqf(al.floatParam(src2, SoundCommandQueue.AL_ROLLOFF_FACTOR), 0.0f, "UI rolloff=0.0");
        eqf(al.floatParam(src2, SoundCommandQueue.AL_PITCH), 4.0f, "UI AL_PITCH clamped to 4.0");
        eq(al.genBufferCalls, 1, "same assetHash reuses single cached AL buffer");

        // Fill remaining 14 sources (voices 3..16) -> total 16, 0 evictions.
        for (int v = 3; v <= 16; v++) {
            SoundCommandQueue.encodePayload(100L, (long) v, (float) v, 0f, 0f, 1f, 1f, payload, 0);
            check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_LOOP, payload),
                    "enqueue voice " + v);
        }
        eq(q.dispatch(dispatcher), 14, "dispatched 14 more voices");
        eq(dispatcher.getAllocatedSourceCount(), 16, "allocated capped at 16");
        eq(dispatcher.getActiveSourceCount(), 16, "active == 16");
        eq(dispatcher.getEvictedSourceCount(), 0L, "0 evictions at exactly 16");
        eq(al.genSourceCalls, 16, "16 alGenSources calls");

        // Touch voice 1 with SOUND_UPDATE so voice 2 becomes the LRU candidate.
        int playsBeforeUpdate = al.sourcePlayCalls;
        SoundCommandQueue.encodePayload(100L, 1L, 1.0f, 2.0f, 3.0f, 0.75f, 1.5f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG,
                SoundCommandQueue.SOUND_UPDATE | SoundCommandQueue.SOUND_LOOP, payload), "enqueue update voice 1");
        eq(q.dispatch(dispatcher), 1, "update voice 1 dispatched");
        eq(al.sourcePlayCalls, playsBeforeUpdate, "SOUND_UPDATE modulates in place without restarting sourcePlay");
        eqf(al.floatParam(src1, SoundCommandQueue.AL_PITCH), 1.5f, "voice 1 pitch updated to 1.5");

        // Play voices 17..20 -> must evict voices 2, 3, 4, 5 (keeping touched voice 1!).
        for (int v = 17; v <= 20; v++) {
            SoundCommandQueue.encodePayload(100L, (long) v, (float) v, 0f, 0f, 1f, 1f, payload, 0);
            check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_LOOP, payload),
                    "enqueue overflow voice " + v);
        }
        eq(q.dispatch(dispatcher), 4, "dispatched 4 overflow voices");
        eq(dispatcher.getAllocatedSourceCount(), 16, "allocated still capped at 16");
        eq(dispatcher.getActiveSourceCount(), 16, "active still 16");
        eq(al.genSourceCalls, 16, "no extra alGenSources beyond 16");
        eq(dispatcher.getEvictedSourceCount(), 4L, "4 LRU evictions");
        check(dispatcher.getOpenAlPool().hasActiveVoice(1L), "recently updated voice 1 survived LRU eviction");
        check(!dispatcher.getOpenAlPool().hasActiveVoice(2L), "LRU voice 2 evicted");
        check(!dispatcher.getOpenAlPool().hasActiveVoice(5L), "LRU voice 5 evicted");
        check(dispatcher.getOpenAlPool().hasActiveVoice(20L), "newest voice 20 active");

        // Mark 3 sources as AL_STOPPED; next 3 plays must reclaim them instead of evicting.
        al.markStopped(src1);
        al.markStopped(src2);
        int anyThird = -1;
        for (Integer sid : al.liveSources) {
            if (sid.intValue() != src1 && sid.intValue() != src2) {
                anyThird = sid.intValue();
                break;
            }
        }
        al.markStopped(anyThird);
        for (int v = 21; v <= 23; v++) {
            SoundCommandQueue.encodePayload(100L, (long) v, 0f, 0f, 0f, 1f, 1f, payload, 0);
            check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_LOOP, payload),
                    "enqueue after stop " + v);
        }
        eq(q.dispatch(dispatcher), 3, "dispatched 3 into reclaimed slots");
        eq(dispatcher.getReclaimedSourceCount(), 3L, "3 stopped sources reclaimed");
        eq(dispatcher.getEvictedSourceCount(), 4L, "no new evictions when stopped slots existed");
        eq(al.genSourceCalls, 16, "still 16 total generated sources");

        // Stop single voice, then stop all.
        SoundCommandQueue.encodePayload(0L, 21L, 0f, 0f, 0f, 1f, 1f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_STOP, payload), "stop voice 21");
        eq(q.dispatch(dispatcher), 1, "stop voice 21 dispatched");
        check(!dispatcher.getOpenAlPool().hasActiveVoice(21L), "voice 21 stopped");
        eq(dispatcher.getActiveSourceCount(), 15, "15 active after stopping voice 21");

        SoundCommandQueue.encodePayload(0L, 0L, 0f, 0f, 0f, 1f, 1f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_STOP, payload), "stop all");
        eq(q.dispatch(dispatcher), 1, "stop all dispatched");
        eq(dispatcher.getActiveSourceCount(), 0, "0 active after stop all");

        // Simulated AL error on play records SOUND_AL_ERROR and returns FAILED.
        al.nextError = 0xA003;
        SoundCommandQueue.encodePayload(100L, 30L, 0f, 0f, 0f, 1f, 1f, payload, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, payload), "enqueue error play");
        eq(q.dispatch(dispatcher), 0, "error play returns 0 dispatched");
        eq(dispatcher.getFailedCount(), 1L, "failedCount == 1 after AL error");
        check(hasDiagCode(diag, "SOUND_AL_ERROR"), "HostDiagRing recorded SOUND_AL_ERROR");

        // Shutdown deletes every generated source and buffer (and is idempotent).
        dispatcher.shutdown();
        check(dispatcher.isShutdown(), "dispatcher marked shutdown");
        eq(dispatcher.getAllocatedSourceCount(), 0, "0 allocated sources after shutdown");
        eq(dispatcher.getCachedBufferCount(), 0, "0 cached buffers after shutdown");
        eq(al.liveSources.size(), 0, "all AL sources deleted on shutdown");
        eq(al.liveBuffers.size(), 0, "all AL buffers deleted on shutdown");
        eq(al.deletedSources.size(), 16, "16 sources deleted");
        eq(al.deletedBuffers.size(), 1, "1 buffer deleted");

        int delSrcAfterFirst = al.deleteSourceCalls;
        dispatcher.shutdown();
        eq(al.deleteSourceCalls, delSrcAfterFirst, "second shutdown is idempotent");

        check(dispatcher.dispatch(rawUi) == DispatchResult.FAILED, "dispatch after shutdown returns FAILED");

        // Buffer cache deferred delete when evicted buffer is still attached to a playing source.
        HostDiagRing bufDiag = new HostDiagRing(32, 0L);
        MockOpenAlBackend alBuf = new MockOpenAlBackend();
        OpenAlSourcePool smallPool = new OpenAlSourcePool(alBuf, 4, 1, bufDiag);
        PcmAudio pcmA = PcmAudio.ofPcm16(2, 48000, new byte[128]);
        PcmAudio pcmB = PcmAudio.ofPcm8(1, 22050, new byte[32]);
        SoundCommand playA = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_LOOP, 1L, 10L, 0,
                0f, 0f, 0f, 1f, 1f, true, true, false, false);
        SoundCommand playB = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, SoundCommandQueue.SOUND_LOOP, 2L, 11L, 0,
                0f, 0f, 0f, 1f, 1f, true, true, false, false);
        check(smallPool.play(playA, pcmA) == DispatchResult.DISPATCHED, "playA uploaded buffer 1");
        check(smallPool.play(playB, pcmB) == DispatchResult.DISPATCHED, "playB evicted buffer 1 while attached");
        eq(smallPool.cachedBufferCount(), 1, "buffer cache capped at 1");
        eq(smallPool.pendingDeleteBufferCount(), 1, "attached evicted buffer deferred");
        eq(alBuf.deleteBufferCalls, 0, "attached buffer not deleted while playing");
        check(smallPool.stop(10L) == DispatchResult.DISPATCHED, "stop playA detaches buffer 1");
        eq(smallPool.pendingDeleteBufferCount(), 0, "deferred buffer deleted after detach");
        eq(alBuf.deleteBufferCalls, 1, "1 deferred buffer deleted");

        // Shutdown after context loss logs warning and avoids calling AL10 delete.
        alBuf.hasContext = false;
        int delBeforeLost = alBuf.deleteSourceCalls + alBuf.deleteBufferCalls;
        smallPool.shutdown();
        eq(alBuf.deleteSourceCalls + alBuf.deleteBufferCalls, delBeforeLost, "no AL delete when context lost");
        check(hasDiagCode(bufDiag, "SOUND_AL_SHUTDOWN_NO_CONTEXT"), "logged SOUND_AL_SHUTDOWN_NO_CONTEXT");
    }

    private static void testMinecraftSoundDispatcherSymbolTableBinding() throws Exception {
        ClassLoader cl = InputDpiSyncTest.class.getClassLoader();
        MethodHandles.Lookup pub = MethodHandles.publicLookup();
        HostDiagRing diag = new HostDiagRing(128, 0L);

        // 1. Modern 1.21.1 SymbolTable binding (ResourceLocation + void SoundManager.play).
        FakeMc21.reset();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        AtomicReference<Object> mcRef = new AtomicReference<Object>(null);
        VirtualPackV2 vpack = new VirtualPackV2(HostAbi.MC_1_21_1);
        byte[] fakeOgg = new byte[] { 'O', 'g', 'g', 'S', 0, 1, 2, 3 };
        byte[] soundsJson = "{\"machine.hum\":{\"sounds\":[\"testmod:hum\"]}}".getBytes(StandardCharsets.UTF_8);
        mountVfs(vpack, 0,
                new String[] { "assets/testmod/sounds/hum.ogg", "assets/testmod/sounds.json" },
                new byte[][] { fakeOgg, soundsJson });
        MockOpenAlBackend al = new MockOpenAlBackend();

        MinecraftSoundDispatcher d21 = MinecraftSoundDispatcher.bind(
                sym21, cl, pub, mcRef::get, vpack, al, diag);
        check(d21.isMinecraftBound(), "1.21.1 Minecraft backend bound");
        check(d21.isOpenAlBound(), "OpenAL backend bound");

        // Null Minecraft instance -> DROPPED_NO_CONTEXT (no crash).
        SoundCommandQueue q = new SoundCommandQueue(diag);
        byte[] p = new byte[32];
        SoundCommandQueue.encodePayload(Xxh64.hash("minecraft:ui.button.click"), 0L, 0f, 0f, 0f, 1.0f, 1.25f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(false, false, false, true, SoundCommandQueue.CATEGORY_MASTER), p),
                "enqueue UI click before MC ready");
        eq(q.dispatch(d21), 0, "dropped while MC instance is null");
        eq(d21.getDroppedNoContextCount(), 1L, "droppedNoContextCount == 1");

        // Attach Minecraft instance and dispatch UI sound (verifies pitch-first forUI order!).
        FakeMc21 fakeMc = new FakeMc21();
        mcRef.set(fakeMc);
        d21.registerSoundId("minecraft:ui.button.click");
        SoundCommandQueue.encodePayload(Xxh64.hash("minecraft:ui.button.click"), 0L, 0f, 0f, 0f, 2.0f, 1.5f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(false, false, false, true, SoundCommandQueue.CATEGORY_MASTER), p),
                "enqueue UI click");
        eq(q.dispatch(d21), 1, "UI click dispatched");
        eq(FakeMc21.played.size(), 1, "1 sound played on SoundManager");
        FakeMc21.FakeSoundInst uiInst = FakeMc21.played.get(0);
        check("forUI".equals(uiInst.mode), "UI master sound uses SimpleSoundInstance.forUI");
        check("minecraft:ui.button.click".equals(uiInst.id), "UI sound id matches");
        eqf(uiInst.pitch, 1.5f, "forUI pitch passed as first float arg");
        eqf(uiInst.volume, 2.0f, "forUI volume passed as second float arg");

        // Positioned 3D sound resolved lazily from SoundManager.getAvailableSounds().
        SoundCommandQueue.encodePayload(
                Xxh64.hash("minecraft:block.anvil.land"), 77L, 10.0f, 64.0f, -5.0f, 0.75f, 1.25f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(false, false, false, false, SoundCommandQueue.CATEGORY_BLOCKS), p),
                "enqueue anvil sound");
        eq(q.dispatch(d21), 1, "anvil sound dispatched via getAvailableSounds index");
        FakeMc21.FakeSoundInst posInst = FakeMc21.played.get(1);
        check("pos".equals(posInst.mode), "positioned sound uses 8-arg SimpleSoundInstance ctor");
        check("minecraft:block.anvil.land".equals(posInst.id), "anvil id matches");
        check(posInst.source == FakeMc21.FakeSoundSource.BLOCKS, "SoundSource.BLOCKS passed");
        eqf(posInst.volume, 0.75f, "pos volume 0.75");
        eqf(posInst.pitch, 1.25f, "pos pitch 1.25");
        eqd(posInst.x, 10.0, "pos x");
        eqd(posInst.y, 64.0, "pos y");
        eqd(posInst.z, -5.0, "pos z");
        eq(d21.getTrackedMinecraftVoiceCount(), 1, "voice 77 tracked");

        // UI sound with non-master category + loop uses 12-arg ctor with Attenuation.NONE.
        SoundCommandQueue.encodePayload(Xxh64.hash("testmod:machine.hum"), 88L, 0f, 0f, 0f, 0.5f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND,
                SoundCommandQueue.packFlags(true, false, false, true, SoundCommandQueue.CATEGORY_BLOCKS), p),
                "enqueue sounds.json event");
        eq(q.dispatch(d21), 1, "sounds.json event dispatched");
        FakeMc21.FakeSoundInst loopInst = FakeMc21.played.get(2);
        check("full".equals(loopInst.mode), "looping UI non-master uses 12-arg ctor");
        check("testmod:machine.hum".equals(loopInst.id), "sounds.json key indexed as testmod:machine.hum");
        check(loopInst.looping && loopInst.relative, "looping & relative flags set");
        check(loopInst.attenuation == FakeMc21.FakeAttenuation.NONE, "Attenuation.NONE set");

        // Unknown hash fails and logs SOUND_UNKNOWN_ID.
        SoundCommandQueue.encodePayload(0xDEADBEEFCAFEBABEL, 0L, 0f, 0f, 0f, 1f, 1f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue unknown hash");
        eq(q.dispatch(d21), 0, "unknown hash fails");
        check(hasDiagCode(diag, "SOUND_UNKNOWN_ID"), "SOUND_UNKNOWN_ID recorded");

        // CMD_PLAY_SOUND_OGG reads bytes from VirtualPackV2, decodes via OggDecoder, plays in OpenAL.
        final AtomicReference<byte[]> decodedInput = new AtomicReference<byte[]>();
        d21.setOggDecoder(bytes -> {
            decodedInput.set(bytes);
            return PcmAudio.ofPcm16(1, 44100, new byte[32]);
        });
        SoundCommandQueue.encodePayload(Xxh64.hash("testmod:sounds/hum.ogg"), 99L, 4f, 5f, 6f, 0.5f, 1.0f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, p), "enqueue VFS ogg");
        eq(q.dispatch(d21), 1, "VFS ogg dispatched to OpenAL");
        check(Arrays.equals(fakeOgg, decodedInput.get()), "OggDecoder received exact VirtualPackV2 bytes");
        eq(d21.getActiveSourceCount(), 1, "1 active OpenAL source");

        // Stop voice 77 stops exact instance; shutdown stops remaining voice 88 and cleans OpenAL.
        SoundCommandQueue.encodePayload(0L, 77L, 0f, 0f, 0f, 1f, 1f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, SoundCommandQueue.SOUND_STOP, p), "stop voice 77");
        eq(q.dispatch(d21), 1, "stop voice 77 dispatched");
        eq(FakeMc21.stopped.size(), 1, "1 instance stopped");
        check(FakeMc21.stopped.get(0) == posInst, "stopped instance is voice 77");

        d21.shutdown();
        eq(FakeMc21.stopped.size(), 2, "shutdown stopped remaining tracked MC voice 88");
        check(FakeMc21.stopped.get(1) == loopInst, "stopped remaining instance is voice 88");
        eq(al.liveSources.size(), 0, "OpenAL sources deleted on dispatcher shutdown");
        eq(al.liveBuffers.size(), 0, "OpenAL buffers deleted on dispatcher shutdown");

        // 2. Modern 26.1.2 SymbolTable binding (Identifier + PlayResult-returning SoundManager.play).
        FakeMc21.reset();
        SymbolTable sym26 = buildModernSoundMvmap(HostAbi.MC_26_1_2, true);
        MinecraftSoundDispatcher d26 = MinecraftSoundDispatcher.bind(
                sym26, cl, pub, () -> fakeMc, null, new MockOpenAlBackend(), diag);
        check(d26.isMinecraftBound(), "26.1.2 Minecraft backend bound");
        d26.registerSoundId("minecraft:entity.experience_orb.pickup");
        SoundCommandQueue.encodePayload(
                Xxh64.hash("minecraft:entity.experience_orb.pickup"), 0L, 1f, 2f, 3f, 1f, 1f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue 26.1.2 sound");
        eq(q.dispatch(d26), 1, "26.1.2 PlayResult SoundManager.play dispatched");
        eq(FakeMc21.played.size(), 1, "26.1.2 played 1 sound");
        d26.shutdown();

        // 3. Legacy 1.7.10 SymbolTable binding (SoundHandler + PositionedSoundRecord).
        FakeMc17.reset();
        SymbolTable sym17 = buildLegacy17SoundMvmap();
        MinecraftSoundDispatcher d17 = MinecraftSoundDispatcher.bind(
                sym17, cl, pub, null, null, new MockOpenAlBackend(), diag);
        check(d17.isMinecraftBound(), "1.7.10 Minecraft backend bound");
        d17.registerSoundId("gui.button.press");
        d17.registerSoundId("dig.stone");
        SoundCommandQueue.encodePayload(Xxh64.hash("gui.button.press"), 0L, 0f, 0f, 0f, 1.0f, 1.25f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, SoundCommandQueue.SOUND_UI_2D, p), "enqueue 1.7.10 UI");
        SoundCommandQueue.encodePayload(Xxh64.hash("dig.stone"), 5L, 7f, 65f, -3f, 0.5f, 0.75f, p, 0);
        check(q.enqueue(SoundCommandQueue.CMD_SOUND, 0, p), "enqueue 1.7.10 positioned");
        eq(q.dispatch(d17), 2, "1.7.10 dispatched 2 sounds");
        eq(FakeMc17.played.size(), 2, "1.7.10 SoundHandler received 2 sounds");
        check(FakeMc17.played.get(0).ui && "gui.button.press".equals(FakeMc17.played.get(0).id), "1.7.10 UI sound");
        eqf(FakeMc17.played.get(0).pitch, 1.25f, "1.7.10 UI pitch");
        check(!FakeMc17.played.get(1).ui && "dig.stone".equals(FakeMc17.played.get(1).id), "1.7.10 pos sound");
        eqf(FakeMc17.played.get(1).volume, 0.5f, "1.7.10 pos volume");
        eqf(FakeMc17.played.get(1).x, 7.0f, "1.7.10 pos x");
        d17.shutdown();
        eq(FakeMc17.stopped.size(), 1, "1.7.10 shutdown stopped tracked voice 5");

        // 4. Empty 1.21.1 SymbolTable degrades cleanly without throwing.
        HostDiagRing emptyDiag = new HostDiagRing(16, 0L);
        SymbolTable emptySym = SymbolTable.parse(buildMvmap(HostAbi.MC_1_21_1, Collections.<MvEntry>emptyList()));
        MinecraftSoundDispatcher unmapped = MinecraftSoundDispatcher.bind(emptySym, cl, emptyDiag);
        check(!unmapped.isMinecraftBound(), "empty 1.21.1 symbol table is unbound");
        check(hasDiagCode(emptyDiag, "SOUND_MC_BIND_FAILED"), "empty 1.21.1 logs SOUND_MC_BIND_FAILED");
        SoundCommand cmd = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, 1L, 0L, 0, 0f, 0f, 0f, 1f, 1f, false, false, false, false);
        check(unmapped.dispatch(cmd) == DispatchResult.DROPPED_NO_CONTEXT, "unbound dispatcher drops cleanly");
        unmapped.shutdown();
    }

    private static boolean hasDiagCode(HostDiagRing diag, String code) {
        List<HostDiagRing.Entry> entries = diag.snapshot();
        for (int i = 0; i < entries.size(); i++) {
            if (code.equals(entries.get(i).code())) {
                return true;
            }
        }
        return false;
    }

    private static final class MockOpenAlBackend implements OpenAlBackend {
        boolean hasContext = true;
        boolean throwOnSourcef;
        boolean dropContextOnSourcef;
        int nextSourceId = 1;
        int nextBufferId = 1;
        int nextError = SoundCommandQueue.AL_NO_ERROR;
        int genSourceCalls;
        int deleteSourceCalls;
        int genBufferCalls;
        int deleteBufferCalls;
        int sourcePlayCalls;
        int sourceStopCalls;
        int lastPlayedSource;
        boolean lastBufferWasDirect;
        final Set<Integer> liveSources = new LinkedHashSet<Integer>();
        final Set<Integer> deletedSources = new LinkedHashSet<Integer>();
        final Set<Integer> liveBuffers = new LinkedHashSet<Integer>();
        final Set<Integer> deletedBuffers = new LinkedHashSet<Integer>();
        final Map<Integer, Map<Integer, Integer>> intParams = new HashMap<Integer, Map<Integer, Integer>>();
        final Map<Integer, Map<Integer, Float>> floatParams = new HashMap<Integer, Map<Integer, Float>>();
        final Map<Integer, float[]> posParams = new HashMap<Integer, float[]>();

        @Override
        public boolean hasCurrentContext() {
            return hasContext;
        }

        private void requireCtx() {
            if (!hasContext) {
                throw new AssertionError("AL10 invoked without active ALC context");
            }
        }

        @Override
        public int genSource() {
            requireCtx();
            genSourceCalls++;
            int id = nextSourceId++;
            liveSources.add(Integer.valueOf(id));
            intParams.put(Integer.valueOf(id), new HashMap<Integer, Integer>());
            floatParams.put(Integer.valueOf(id), new HashMap<Integer, Float>());
            intParams.get(Integer.valueOf(id)).put(
                    Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                    Integer.valueOf(SoundCommandQueue.AL_INITIAL));
            return id;
        }

        @Override
        public void deleteSource(int source) {
            requireCtx();
            deleteSourceCalls++;
            liveSources.remove(Integer.valueOf(source));
            deletedSources.add(Integer.valueOf(source));
        }

        @Override
        public int genBuffer() {
            requireCtx();
            genBufferCalls++;
            int id = nextBufferId++;
            liveBuffers.add(Integer.valueOf(id));
            return id;
        }

        @Override
        public void deleteBuffer(int buffer) {
            requireCtx();
            deleteBufferCalls++;
            liveBuffers.remove(Integer.valueOf(buffer));
            deletedBuffers.add(Integer.valueOf(buffer));
        }

        @Override
        public void bufferData(int buffer, int format, ByteBuffer pcm, int sampleRate) {
            requireCtx();
            lastBufferWasDirect = pcm != null && pcm.isDirect();
        }

        @Override
        public void sourcei(int source, int param, int value) {
            requireCtx();
            intParams.get(Integer.valueOf(source)).put(Integer.valueOf(param), Integer.valueOf(value));
        }

        @Override
        public void sourcef(int source, int param, float value) {
            requireCtx();
            if (dropContextOnSourcef) {
                hasContext = false;
            }
            if (throwOnSourcef) {
                throw new IllegalStateException("injected sourcef failure");
            }
            floatParams.get(Integer.valueOf(source)).put(Integer.valueOf(param), Float.valueOf(value));
        }

        @Override
        public void source3f(int source, int param, float v1, float v2, float v3) {
            requireCtx();
            if (param == SoundCommandQueue.AL_POSITION) {
                posParams.put(Integer.valueOf(source), new float[] { v1, v2, v3 });
            }
        }

        @Override
        public void sourcePlay(int source) {
            requireCtx();
            sourcePlayCalls++;
            lastPlayedSource = source;
            intParams.get(Integer.valueOf(source)).put(
                    Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                    Integer.valueOf(SoundCommandQueue.AL_PLAYING));
        }

        @Override
        public void sourceStop(int source) {
            requireCtx();
            sourceStopCalls++;
            intParams.get(Integer.valueOf(source)).put(
                    Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                    Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        }

        @Override
        public int getSourcei(int source, int param) {
            requireCtx();
            Integer v = intParams.get(Integer.valueOf(source)).get(Integer.valueOf(param));
            return v != null ? v.intValue() : 0;
        }

        @Override
        public int getError() {
            requireCtx();
            int err = nextError;
            nextError = SoundCommandQueue.AL_NO_ERROR;
            return err;
        }

        void markStopped(int source) {
            intParams.get(Integer.valueOf(source)).put(
                    Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                    Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        }

        int intParam(int source, int param) {
            return intParams.get(Integer.valueOf(source)).get(Integer.valueOf(param)).intValue();
        }

        float floatParam(int source, int param) {
            return floatParams.get(Integer.valueOf(source)).get(Integer.valueOf(param)).floatValue();
        }

        float posX(int source) {
            return posParams.get(Integer.valueOf(source))[0];
        }

        float posY(int source) {
            return posParams.get(Integer.valueOf(source))[1];
        }

        float posZ(int source) {
            return posParams.get(Integer.valueOf(source))[2];
        }
    }

    /** Public stub classes used to test SymbolTable MethodHandle binding for 1.21.1 and 26.1.2. */
    public static final class FakeMc21 {
        static final List<FakeSoundInst> played =
                Collections.synchronizedList(new ArrayList<FakeSoundInst>());
        static final List<FakeSoundInst> stopped =
                Collections.synchronizedList(new ArrayList<FakeSoundInst>());
        static volatile boolean stopAllCalled;
        final FakeSoundManager21 sm21 = new FakeSoundManager21();
        final FakeSoundManager26 sm26 = new FakeSoundManager26();

        static volatile boolean throwOnStop;
        static volatile Runnable onStop;
        static volatile Runnable onStopAll;

        static void reset() {
            played.clear();
            stopped.clear();
            stopAllCalled = false;
            throwOnStop = false;
            onStop = null;
            onStopAll = null;
        }

        public FakeSoundManager21 getSm21() {
            return sm21;
        }

        public FakeSoundManager26 getSm26() {
            return sm26;
        }

        public static final class FakeId {
            final String value;

            FakeId(String value) {
                this.value = value;
            }

            public static FakeId tryParse(String s) {
                return s == null || s.isEmpty() ? null : new FakeId(s);
            }

            @Override
            public String toString() {
                return value;
            }
        }

        public static final class FakeSoundEvent {
            final FakeId id;

            FakeSoundEvent(FakeId id) {
                this.id = id;
            }

            public static FakeSoundEvent createVariableRangeEvent(FakeId id) {
                return new FakeSoundEvent(id);
            }
        }

        public enum FakeSoundSource {
            MASTER, MUSIC, RECORDS, WEATHER, BLOCKS, HOSTILE, NEUTRAL, PLAYERS, AMBIENT, VOICE
        }

        public enum FakeAttenuation {
            NONE, LINEAR
        }

        public static final class FakeRandom {
            public static FakeRandom create() {
                return new FakeRandom();
            }
        }

        public enum FakePlayResult {
            STARTED, STARTED_SILENTLY, NOT_STARTED
        }

        public interface FakeSoundIfc {
        }

        public static final class FakeSoundInst implements FakeSoundIfc {
            final String mode;
            final String id;
            final FakeSoundSource source;
            final float volume;
            final float pitch;
            final boolean looping;
            final FakeAttenuation attenuation;
            final double x;
            final double y;
            final double z;
            final boolean relative;

            public FakeSoundInst(
                    FakeSoundEvent ev, FakeSoundSource src, float vol, float pitch,
                    FakeRandom rng, double x, double y, double z) {
                this.mode = "pos";
                this.id = ev.id.value;
                this.source = src;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = false;
                this.attenuation = FakeAttenuation.LINEAR;
                this.x = x;
                this.y = y;
                this.z = z;
                this.relative = false;
            }

            public FakeSoundInst(
                    FakeId id, FakeSoundSource src, float vol, float pitch,
                    FakeRandom rng, boolean looping, int delay, FakeAttenuation att,
                    double x, double y, double z, boolean relative) {
                this.mode = "full";
                this.id = id.value;
                this.source = src;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = looping;
                this.attenuation = att;
                this.x = x;
                this.y = y;
                this.z = z;
                this.relative = relative;
            }

            private FakeSoundInst(FakeSoundEvent ev, float pitch, float vol) {
                this.mode = "forUI";
                this.id = ev.id.value;
                this.source = FakeSoundSource.MASTER;
                this.volume = vol;
                this.pitch = pitch;
                this.looping = false;
                this.attenuation = FakeAttenuation.NONE;
                this.x = 0.0;
                this.y = 0.0;
                this.z = 0.0;
                this.relative = true;
            }

            public static FakeSoundInst forUI(FakeSoundEvent ev, float pitch, float vol) {
                return new FakeSoundInst(ev, pitch, vol);
            }
        }

        public static final class FakeSoundManager21 {
            public void play(FakeSoundIfc inst) {
                played.add((FakeSoundInst) inst);
            }

            public void stop(FakeSoundIfc inst) {
                if (throwOnStop) {
                    throw new IllegalStateException("injected stop failure");
                }
                Runnable hook = onStop;
                if (hook != null) {
                    hook.run();
                }
                stopped.add((FakeSoundInst) inst);
            }

            public void stop() {
                stopAllCalled = true;
                Runnable hook = onStopAll;
                if (hook != null) {
                    hook.run();
                }
            }

            public Collection<FakeId> getAvailableSounds() {
                return Collections.singletonList(new FakeId("minecraft:block.anvil.land"));
            }
        }

        public static final class FakeSoundManager26 {
            public FakePlayResult play(FakeSoundIfc inst) {
                played.add((FakeSoundInst) inst);
                return FakePlayResult.STARTED;
            }

            public void stop(FakeSoundIfc inst) {
                stopped.add((FakeSoundInst) inst);
            }

            public void stop() {
                stopAllCalled = true;
            }
        }
    }

    /** Public stub classes used to test SymbolTable MethodHandle binding for 1.7.10. */
    public static final class FakeMc17 {
        static final FakeMc17 INSTANCE = new FakeMc17();
        static final List<FakePsr> played = new ArrayList<FakePsr>();
        static final List<FakePsr> stopped = new ArrayList<FakePsr>();
        final FakeSoundHandler handler = new FakeSoundHandler();

        static void reset() {
            played.clear();
            stopped.clear();
        }

        public static FakeMc17 getMinecraft() {
            return INSTANCE;
        }

        public FakeSoundHandler getSoundHandler() {
            return handler;
        }

        public static final class FakeRl {
            final String id;

            public FakeRl(String id) {
                this.id = id;
            }
        }

        public interface FakeISound {
        }

        public static final class FakePsr implements FakeISound {
            final String id;
            final boolean ui;
            final float volume;
            final float pitch;
            final float x;
            final float y;
            final float z;

            public FakePsr(FakeRl rl, float vol, float pitch, float x, float y, float z) {
                this.id = rl.id;
                this.ui = false;
                this.volume = vol;
                this.pitch = pitch;
                this.x = x;
                this.y = y;
                this.z = z;
            }

            private FakePsr(FakeRl rl, float pitch) {
                this.id = rl.id;
                this.ui = true;
                this.volume = 0.25f;
                this.pitch = pitch;
                this.x = 0f;
                this.y = 0f;
                this.z = 0f;
            }

            public static FakePsr func_147674_a(FakeRl rl, float pitch) {
                return new FakePsr(rl, pitch);
            }
        }

        public static final class FakeSoundHandler {
            public void playSound(FakeISound s) {
                played.add((FakePsr) s);
            }

            public void stopSound(FakeISound s) {
                stopped.add((FakePsr) s);
            }

            public void stopSounds() {
                stopped.clear();
            }
        }
    }

    private static SymbolTable buildModernSoundMvmap(int mcCode, boolean is26) throws IOException {
        String idKey = is26 ? "net/minecraft/resources/Identifier" : "net/minecraft/resources/ResourceLocation";
        String cMc = internalName(FakeMc21.class);
        String cSm = internalName(is26 ? FakeMc21.FakeSoundManager26.class : FakeMc21.FakeSoundManager21.class);
        String cSi = internalName(FakeMc21.FakeSoundIfc.class);
        String cSsi = internalName(FakeMc21.FakeSoundInst.class);
        String cSe = internalName(FakeMc21.FakeSoundEvent.class);
        String cSs = internalName(FakeMc21.FakeSoundSource.class);
        String cAtt = internalName(FakeMc21.FakeAttenuation.class);
        String cRng = internalName(FakeMc21.FakeRandom.class);
        String cId = internalName(FakeMc21.FakeId.class);
        String cPr = internalName(FakeMc21.FakePlayResult.class);

        List<MvEntry> e = new ArrayList<MvEntry>();
        addClass(e, "net/minecraft/client/Minecraft", cMc);
        addClass(e, "net/minecraft/client/sounds/SoundManager", cSm);
        addClass(e, "net/minecraft/client/sounds/SoundEngine$PlayResult", cPr);
        addClass(e, "net/minecraft/client/resources/sounds/SoundInstance", cSi);
        addClass(e, "net/minecraft/client/resources/sounds/SoundInstance$Attenuation", cAtt);
        addClass(e, "net/minecraft/client/resources/sounds/SimpleSoundInstance", cSsi);
        addClass(e, "net/minecraft/sounds/SoundEvent", cSe);
        addClass(e, "net/minecraft/sounds/SoundSource", cSs);
        addClass(e, "net/minecraft/util/RandomSource", cRng);
        addClass(e, idKey, cId);

        addMethod(e, "net/minecraft/client/Minecraft", "getSoundManager",
                "()Lnet/minecraft/client/sounds/SoundManager;", is26 ? "getSm26" : "getSm21", "()L" + cSm + ";");
        addMethod(e, "net/minecraft/client/sounds/SoundManager", "play",
                is26
                        ? "(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;"
                        : "(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
                "play",
                is26 ? "(L" + cSi + ";)L" + cPr + ";" : "(L" + cSi + ";)V");
        addMethod(e, "net/minecraft/client/sounds/SoundManager", "stop",
                "(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
                "stop", "(L" + cSi + ";)V");
        addMethod(e, "net/minecraft/client/sounds/SoundManager", "stop", "()V", "stop", "()V");
        if (!is26) {
            addMethod(e, "net/minecraft/client/sounds/SoundManager", "getAvailableSounds",
                    "()Ljava/util/Collection;", "getAvailableSounds", "()Ljava/util/Collection;");
        }
        addMethod(e, idKey, "tryParse", "(Ljava/lang/String;)L" + idKey + ";",
                "tryParse", "(Ljava/lang/String;)L" + cId + ";");
        addMethod(e, "net/minecraft/sounds/SoundEvent", "createVariableRangeEvent",
                "(L" + idKey + ";)Lnet/minecraft/sounds/SoundEvent;",
                "createVariableRangeEvent", "(L" + cId + ";)L" + cSe + ";");
        addMethod(e, "net/minecraft/util/RandomSource", "create",
                "()Lnet/minecraft/util/RandomSource;", "create", "()L" + cRng + ";");
        addMethod(e, "net/minecraft/client/resources/sounds/SimpleSoundInstance", "forUI",
                "(Lnet/minecraft/sounds/SoundEvent;FF)Lnet/minecraft/client/resources/sounds/SimpleSoundInstance;",
                "forUI", "(L" + cSe + ";FF)L" + cSsi + ";");
        // Omit explicit <init> entries on 1.21.1 to exercise descriptor remapping for constructors;
        // on 26.1.2 (identityMode), include the 8-arg entry so it targets the FakeMc21 stubs.
        if (is26) {
            addMethod(e, "net/minecraft/client/resources/sounds/SimpleSoundInstance", "<init>",
                    "(Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/sounds/SoundSource;FFLnet/minecraft/util/RandomSource;DDD)V",
                    "<init>", "(L" + cSe + ";L" + cSs + ";FFL" + cRng + ";DDD)V");
        }
        return SymbolTable.parse(buildMvmap(mcCode, e));
    }

    private static SymbolTable buildLegacy17SoundMvmap() throws IOException {
        String cMc = internalName(FakeMc17.class);
        String cSh = internalName(FakeMc17.FakeSoundHandler.class);
        String cIs = internalName(FakeMc17.FakeISound.class);
        String cPsr = internalName(FakeMc17.FakePsr.class);
        String cRl = internalName(FakeMc17.FakeRl.class);

        List<MvEntry> e = new ArrayList<MvEntry>();
        addClass(e, "net/minecraft/client/Minecraft", cMc);
        addClass(e, "net/minecraft/client/audio/SoundHandler", cSh);
        addClass(e, "net/minecraft/client/audio/ISound", cIs);
        addClass(e, "net/minecraft/client/audio/PositionedSoundRecord", cPsr);
        addClass(e, "net/minecraft/util/ResourceLocation", cRl);

        addMethod(e, "net/minecraft/client/Minecraft", "getMinecraft",
                "()Lnet/minecraft/client/Minecraft;", "getMinecraft", "()L" + cMc + ";");
        addMethod(e, "net/minecraft/client/Minecraft", "getSoundHandler",
                "()Lnet/minecraft/client/audio/SoundHandler;", "getSoundHandler", "()L" + cSh + ";");
        addMethod(e, "net/minecraft/client/audio/SoundHandler", "playSound",
                "(Lnet/minecraft/client/audio/ISound;)V", "playSound", "(L" + cIs + ";)V");
        addMethod(e, "net/minecraft/client/audio/SoundHandler", "stopSound",
                "(Lnet/minecraft/client/audio/ISound;)V", "stopSound", "(L" + cIs + ";)V");
        addMethod(e, "net/minecraft/client/audio/SoundHandler", "stopSounds", "()V", "stopSounds", "()V");
        addMethod(e, "net/minecraft/client/audio/PositionedSoundRecord", "func_147674_a",
                "(Lnet/minecraft/util/ResourceLocation;F)Lnet/minecraft/client/audio/PositionedSoundRecord;",
                "func_147674_a", "(L" + cRl + ";F)L" + cPsr + ";");
        return SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, e));
    }

    private static String internalName(Class<?> cls) {
        return cls.getName().replace('.', '/');
    }

    private static void addClass(List<MvEntry> list, String mojang, String obf) {
        list.add(new MvEntry("C\t" + mojang, obf, "", SymbolTable.KIND_CLASS));
    }

    private static void addMethod(
            List<MvEntry> list, String owner, String name, String desc, String obfName, String obfDesc) {
        list.add(new MvEntry("M\t" + owner + "\t" + name + "\t" + desc, obfName, obfDesc, SymbolTable.KIND_METHOD));
    }

    private static final class MvEntry {
        final long hash;
        final String key;
        final String obfName;
        final String obfDesc;
        final int flags;

        MvEntry(String key, String obfName, String obfDesc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.obfName = obfName;
            this.obfDesc = obfDesc;
            this.flags = flags;
        }
    }

    private static byte[] buildMvmap(int mcCode, List<MvEntry> input) throws IOException {
        List<MvEntry> list = new ArrayList<MvEntry>(input);
        Collections.sort(list, new Comparator<MvEntry>() {
            @Override
            public int compare(MvEntry a, MvEntry b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n];
        int[] kl = new int[n];
        int[] no = new int[n];
        int[] nl = new int[n];
        int[] doff = new int[n];
        int[] dl = new int[n];
        int cc = 0;
        int fc = 0;
        int mc = 0;
        for (int i = 0; i < n; i++) {
            MvEntry e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.obfName.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.obfDesc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size();
            kl[i] = kb.length;
            pool.write(kb);
            no[i] = pool.size();
            nl[i] = nb.length;
            pool.write(nb);
            if (db.length > 0) {
                doff[i] = pool.size();
                dl[i] = db.length;
                pool.write(db);
            }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) {
                cc++;
            } else if (kind == SymbolTable.KIND_FIELD) {
                fc++;
            } else {
                mc++;
            }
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
            MvEntry e = list.get(i);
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

    private static void mountVfs(VirtualPackV2 vp, int slot, String[] paths, byte[][] payloads) {
        int n = paths.length;
        Integer[] order = new Integer[n];
        final long[] hashes = new long[n];
        byte[][] pathBytes = new byte[n][];
        for (int i = 0; i < n; i++) {
            order[i] = Integer.valueOf(i);
            pathBytes[i] = paths[i].getBytes(StandardCharsets.UTF_8);
            hashes[i] = Xxh64.hash(pathBytes[i], 0, pathBytes[i].length, 0L);
        }
        Arrays.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
            }
        });
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int[] pOff = new int[n];
        long[] dOff = new long[n];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            pOff[i] = arenaOut.size();
            arenaOut.write(pathBytes[idx], 0, pathBytes[idx].length);
            dOff[i] = arenaOut.size();
            arenaOut.write(payloads[idx], 0, payloads[idx].length);
        }
        while ((arenaOut.size() & 63) != 0) {
            arenaOut.write(0);
        }
        byte[] arena = arenaOut.toByteArray();
        byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
        for (int i = 0; i < n; i++) {
            int idx = order[i].intValue();
            HostCoreRuntime.putLe64(vfs, i * 8, hashes[idx]);
            Xxh64.putLe32(vfs, 8 * n + i * 4, pOff[i]);
            Xxh64.putLe32(vfs, 12 * n + i * 4, pathBytes[idx].length);
            HostCoreRuntime.putLe64(vfs, 16 * n + i * 8, dOff[i]);
            Xxh64.putLe32(vfs, 24 * n + i * 4, payloads[idx].length);
            Xxh64.putLe32(vfs, 28 * n + i * 4, 0);
        }
        vp.mountSlot(slot, vfs, arena);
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

    private static void testNonFiniteDpiAndSoundQueueHardening() {
        float[] badScales = new float[] {
            Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.0f, -2.5f
        };
        for (int i = 0; i < badScales.length; i++) {
            Viewport vp = InputDpiNormalizer.normalizeLwjgl2Viewport(1280, 720, badScales[i], 0);
            check(Float.isFinite(vp.dpiScaleX) && vp.dpiScaleX > 0.0f, "finite dpiScaleX for badScale " + badScales[i]);
            check(Float.isFinite(vp.dpiScaleY) && vp.dpiScaleY > 0.0f, "finite dpiScaleY for badScale " + badScales[i]);
            eq(vp.fbWidth, 1280, "badScale fallback fbWidth");
            eq(vp.fbHeight, 720, "badScale fallback fbHeight");
        }
        Viewport tiny = InputDpiNormalizer.normalizeLwjgl2Viewport(1280, 720, Float.MIN_VALUE, 0);
        check(tiny.fbWidth == 1 && tiny.fbHeight == 1 && Float.isFinite(tiny.dpiScaleX), "subnormal pixelScale safe");

        Viewport zeroVp = InputDpiNormalizer.normalizeGlfwViewport(0, -10, 0, -5, -1);
        check(zeroVp.fbWidth == 1 && zeroVp.fbHeight == 1 && zeroVp.intGuiScale == 1, "zero/neg viewport clamped");
        MousePos badMouse = InputDpiNormalizer.normalizeGlfwMouse(Double.NaN, Double.POSITIVE_INFINITY, 1920, 1080, 0, -1);
        eqf(badMouse.x, 0.0f, "NaN mouseX -> 0");
        eqf(badMouse.y, 0.0f, "Inf mouseY -> 0");
        MousePos logical = badMouse.toLogical(-3);
        check(Float.isFinite(logical.x) && Float.isFinite(logical.y), "toLogical with negative scale finite");

        SoundCommandQueue q = new SoundCommandQueue();
        byte[] payload = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
        SoundCommandQueue.encodePayload(123L, 0L, 1.0f, 2.0f, 3.0f, 1.0f, 1.0f, payload, 0);
        int accepted = 0;
        for (int i = 0; i < 300; i++) {
            if (q.enqueue(SoundCommandQueue.CMD_SOUND, 0, payload)) {
                accepted++;
            }
        }
        eq(accepted, SoundCommandQueue.CAPACITY, "SoundCommandQueue caps at 256");
        eq(q.getDroppedCount(), 44L, "SoundCommandQueue drops excess 44");

        // NaN coords in non-stop command rejected at decode/enqueue.
        SoundCommandQueue.encodePayload(123L, 0L, Float.NaN, 0.0f, 0.0f, 1.0f, 1.0f, payload, 0);
        check(!q.enqueue(SoundCommandQueue.CMD_SOUND, 0, payload), "NaN coord sound rejected");
    }

    private static void testAuditOpenAlUpdateAndVoiceCleanup() throws Exception {
        HostDiagRing diag = new HostDiagRing(128, 0L);
        MockOpenAlBackend al = new MockOpenAlBackend();
        OpenAlSourcePool pool = new OpenAlSourcePool(al, 4, 4, diag);
        PcmAudio pcm = PcmAudio.ofPcm16(1, 22050, new byte[8]);

        // Direct play() must reject stop=true with non-finite coords (no stop bypass on play).
        SoundCommand badStopPlay = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 10L, 1L, 0,
                Float.NaN, 0f, 0f, 1f, 1f, false, false, false, true);
        check(pool.play(badStopPlay, pcm) == DispatchResult.FAILED,
                "pool.play rejects stop=true command with NaN position");
        eq(al.sourcePlayCalls, 0, "no sourcePlay on rejected stop=true NaN play");

        // Negative zero volume normalizes to +0.0f; negative pitch clamps to MIN_PITCH.
        SoundCommand negZero = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0,
                1f, 2f, 3f, -0.0f, -1.0f, false, true, false, false);
        check(pool.play(negZero, pcm) == DispatchResult.DISPATCHED, "play valid looping voice");
        int src = al.lastPlayedSource;
        float gain = al.floatParams.get(Integer.valueOf(src)).get(Integer.valueOf(SoundCommandQueue.AL_GAIN)).floatValue();
        float pitch = al.floatParams.get(Integer.valueOf(src)).get(Integer.valueOf(SoundCommandQueue.AL_PITCH)).floatValue();
        eq(Float.floatToRawIntBits(gain), 0, "-0.0f volume normalized to +0.0f");
        eqf(pitch, SoundCommandQueue.MIN_PITCH, "negative pitch clamped to MIN_PITCH");

        // pool.update() must reject non-finite coords/volume/pitch without mutating OpenAL state.
        SoundCommand[] badUpdates = new SoundCommand[] {
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, Float.NaN, 2f, 3f, 1f, 1f, false, true, true, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, 1f, Float.POSITIVE_INFINITY, 3f, 1f, 1f, false, true, true, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, 1f, 2f, Float.NEGATIVE_INFINITY, 1f, 1f, false, true, true, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, 1f, 2f, 3f, Float.NaN, 1f, false, true, true, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, 1f, 2f, 3f, 1f, Float.POSITIVE_INFINITY, false, true, true, false),
            new SoundCommand(SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0, Float.NaN, 0f, 0f, 1f, 1f, false, true, true, true)
        };
        for (int i = 0; i < badUpdates.length; i++) {
            check(!pool.update(badUpdates[i]), "pool.update rejects non-finite sample " + i);
        }
        float[] posAfter = al.posParams.get(Integer.valueOf(src));
        eqf(posAfter[0], 1f, "position X unchanged after rejected update");
        eqf(posAfter[1], 2f, "position Y unchanged after rejected update");
        eqf(posAfter[2], 3f, "position Z unchanged after rejected update");

        // pool.update() catches backend exceptions, logs SOUND_AL_UPDATE_FAILED, and returns false.
        al.throwOnSourcef = true;
        SoundCommand okUpdate = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 11L, 42L, 0,
                4f, 5f, 6f, 0.5f, 1.0f, false, true, true, false);
        check(!pool.update(okUpdate), "pool.update returns false when backend throws");
        check(hasDiagCode(diag, "SOUND_AL_UPDATE_FAILED"), "pool.update logs SOUND_AL_UPDATE_FAILED");
        al.throwOnSourcef = false;
        pool.shutdown();

        // pool.update() flushes newly reclaimed pending-delete buffers even if sourcef throws,
        // provided a current OpenAL context still exists.
        MockOpenAlBackend alFlush = new MockOpenAlBackend();
        OpenAlSourcePool poolFlush = new OpenAlSourcePool(alFlush, 2, 1, diag);
        SoundCommand playA = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 101L, 1L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, false);
        SoundCommand playB = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 102L, 2L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        check(poolFlush.play(playA, pcm) == DispatchResult.DISPATCHED, "play A populates cache");
        int srcA = alFlush.lastPlayedSource;
        check(poolFlush.play(playB, pcm) == DispatchResult.DISPATCHED, "play B evicts A while attached");
        eq(alFlush.deletedBuffers.size(), 0, "buffer A deferred while attached to active source");
        eq(alFlush.liveBuffers.size(), 2, "buffers A and B both live before A stops");
        alFlush.intParams.get(Integer.valueOf(srcA)).put(
                Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        alFlush.throwOnSourcef = true;
        SoundCommand updateB = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 102L, 2L, 0,
                1f, 2f, 3f, 0.75f, 1.0f, false, true, true, false);
        check(!poolFlush.update(updateB), "update B returns false when sourcef throws");
        check(alFlush.deletedBuffers.contains(Integer.valueOf(1)), "buffer A deleted in finally despite sourcef throw");
        eq(alFlush.liveBuffers.size(), 1, "only buffer B remains live after failed update flush");
        alFlush.throwOnSourcef = false;

        // If the context is lost during sourcef, finally skips deleting pending buffers until context returns.
        SoundCommand playC = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 103L, 3L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        check(poolFlush.play(playC, pcm) == DispatchResult.DISPATCHED, "play C evicts B while attached");
        int srcB = srcA == 1 ? 2 : 1;
        alFlush.intParams.get(Integer.valueOf(srcB)).put(
                Integer.valueOf(SoundCommandQueue.AL_SOURCE_STATE),
                Integer.valueOf(SoundCommandQueue.AL_STOPPED));
        alFlush.dropContextOnSourcef = true;
        alFlush.throwOnSourcef = true;
        SoundCommand updateC = new SoundCommand(
                SoundCommandQueue.CMD_PLAY_SOUND_OGG, 0, 103L, 3L, 0,
                2f, 3f, 4f, 0.5f, 1.0f, false, true, true, false);
        check(!poolFlush.update(updateC), "update C returns false when context drops and sourcef throws");
        check(!alFlush.deletedBuffers.contains(Integer.valueOf(2)), "buffer B not deleted without current context");
        alFlush.dropContextOnSourcef = false;
        alFlush.throwOnSourcef = false;
        alFlush.hasContext = true;
        poolFlush.reclaimStopped();
        check(alFlush.deletedBuffers.contains(Integer.valueOf(2)), "buffer B deleted once context returns");
        poolFlush.shutdown();

        // MinecraftSoundDispatcher must retain the playing voice (and skip unplayed replacement)
        // when stopInstance throws, so a later stop or shutdown can still reach it.
        FakeMc21.reset();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        final FakeMc21 fakeMc = new FakeMc21();
        MinecraftSoundDispatcher d21 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeMc, null, new MockOpenAlBackend(), diag);
        d21.registerSoundId("minecraft:block.anvil.land");
        long anvilHash = Xxh64.hash("minecraft:block.anvil.land");
        SoundCommand first = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 99L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        check(d21.dispatch(first) == DispatchResult.DISPATCHED, "first looping voice dispatched");
        Object firstHandle = FakeMc21.played.get(0);
        eq(d21.getTrackedMinecraftVoiceCount(), 1, "1 tracked MC voice");
        FakeMc21.throwOnStop = true;
        SoundCommand replacement = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 99L, 0,
                1f, 1f, 1f, 1f, 1f, false, true, false, false);
        check(d21.dispatch(replacement) == DispatchResult.FAILED, "replacement fails when stopInstance throws");
        eq(FakeMc21.played.size(), 1, "replacement voice not played after stopInstance failure");
        eq(d21.getTrackedMinecraftVoiceCount(), 1, "original voice stays tracked on stopInstance failure");
        FakeMc21.throwOnStop = false;
        SoundCommand stopFirst = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 99L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d21.dispatch(stopFirst) == DispatchResult.DISPATCHED, "subsequent stop succeeds for retained voice");
        eq(FakeMc21.stopped.size(), 1, "original voice stopped by ID after earlier stopInstance failure");
        check(FakeMc21.stopped.get(0) == firstHandle, "stop targeted original playing handle");
        eq(d21.getTrackedMinecraftVoiceCount(), 0, "tracked count returns to 0 after stop");

        // Eviction stopInstance failure must also keep the evicted voice tracked and reachable.
        FakeMc21.reset();
        for (int i = 1; i <= SoundCommandQueue.MAX_TRACKED_MC_VOICES; i++) {
            SoundCommand cmd = new SoundCommand(
                    SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) i, 0,
                    0f, 0f, 0f, 1f, 1f, false, true, false, false);
            check(d21.dispatch(cmd) == DispatchResult.DISPATCHED, "fill voice " + i);
        }
        Object eldestHandle = FakeMc21.played.get(0);
        eq(d21.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES, "tracked map full");
        FakeMc21.throwOnStop = true;
        SoundCommand overflow = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) (SoundCommandQueue.MAX_TRACKED_MC_VOICES + 1), 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        check(d21.dispatch(overflow) == DispatchResult.FAILED, "eviction fails when stopInstance throws");
        eq(FakeMc21.played.size(), SoundCommandQueue.MAX_TRACKED_MC_VOICES, "overflow voice not played when eviction throws");
        eq(d21.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "evicted voice stays tracked when stopInstance throws");
        FakeMc21.throwOnStop = false;
        SoundCommand stopEldest = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 1L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d21.dispatch(stopEldest) == DispatchResult.DISPATCHED, "subsequent stop succeeds for evicted voice");
        eq(FakeMc21.stopped.size(), 1, "eldest voice stopped after earlier eviction stop failure");
        check(FakeMc21.stopped.get(0) == eldestHandle, "stop targeted eldest evicted handle");
        eq(d21.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES - 1,
                "tracked count drops by 1 after stopping eldest");
        check(d21.dispatch(overflow) == DispatchResult.DISPATCHED, "new voice succeeds once slot is freed");
        d21.shutdown();
        eq(FakeMc21.stopped.size(), SoundCommandQueue.MAX_TRACKED_MC_VOICES + 1, "shutdown stops all remaining voices");
    }

    private static void testAuditReentrantEvictionAndExplicitStop() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        long anvilHash = Xxh64.hash("minecraft:block.anvil.land");

        // Reentrant dispatch during eviction stopInstance must not exceed MAX_TRACKED_MC_VOICES.
        FakeMc21.reset();
        final FakeMc21 fakeMc = new FakeMc21();
        final MinecraftSoundDispatcher d21 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeMc, null, new MockOpenAlBackend(), diag);
        d21.registerSoundId("minecraft:block.anvil.land");
        for (int i = 1; i <= SoundCommandQueue.MAX_TRACKED_MC_VOICES; i++) {
            SoundCommand fill = new SoundCommand(
                    SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) i, 0,
                    0f, 0f, 0f, 1f, 1f, false, true, false, false);
            check(d21.dispatch(fill) == DispatchResult.DISPATCHED, "reentrant fill voice " + i);
        }
        eq(d21.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES, "64 voices tracked before eviction");

        final SoundCommand voice65 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) (SoundCommandQueue.MAX_TRACKED_MC_VOICES + 1), 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand voice66 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) (SoundCommandQueue.MAX_TRACKED_MC_VOICES + 2), 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final AtomicReference<DispatchResult> reentrantResult = new AtomicReference<DispatchResult>();
        final AtomicInteger stopHooks = new AtomicInteger();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                if (stopHooks.getAndIncrement() == 0) {
                    FakeMc21.onStop = null;
                    reentrantResult.set(d21.dispatch(voice66));
                }
            }
        };
        DispatchResult outerResult;
        try {
            outerResult = d21.dispatch(voice65);
        } finally {
            FakeMc21.onStop = null;
        }
        eq(stopHooks.get(), 1, "reentrant stop hook ran once");
        check(reentrantResult.get() == DispatchResult.FAILED,
                "reentrant voice 66 rejected while evicted stop is in flight with no retry reservation");
        check(outerResult == DispatchResult.DISPATCHED,
                "outer voice 65 claims freed slot once evicted stop completes");
        check(d21.getTrackedMinecraftVoiceCount() <= SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "tracked voice count never exceeds MAX_TRACKED_MC_VOICES");
        eq(d21.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "tracked voice count stays at MAX_TRACKED_MC_VOICES");
        eq(FakeMc21.played.size(), SoundCommandQueue.MAX_TRACKED_MC_VOICES + 1,
                "reentrant voice 66 was not played when rejected");
        Object voice65Handle = FakeMc21.played.get(SoundCommandQueue.MAX_TRACKED_MC_VOICES);
        int stoppedBeforeShutdown = FakeMc21.stopped.size();
        eq(stoppedBeforeShutdown, 1, "evicted voice 1 handle stopped only once during reentrant eviction");
        d21.shutdown();
        eq(FakeMc21.stopped.size() - stoppedBeforeShutdown, SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "shutdown stops all 64 remaining voices");
        check(FakeMc21.stopped.contains(voice65Handle), "outer voice 65 was tracked and stopped on shutdown");

        // Explicit STOP must retain the tracked handle when stopInstance throws so retry STOP succeeds.
        FakeMc21.reset();
        final FakeMc21 fakeMcStop = new FakeMc21();
        final MinecraftSoundDispatcher d21Stop = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeMcStop, null, new MockOpenAlBackend(), diag);
        d21Stop.registerSoundId("minecraft:block.anvil.land");
        SoundCommand play99 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 99L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand stop99 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 99L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d21Stop.dispatch(play99) == DispatchResult.DISPATCHED, "play voice 99");
        Object handle99 = FakeMc21.played.get(0);
        eq(d21Stop.getTrackedMinecraftVoiceCount(), 1, "voice 99 tracked");

        FakeMc21.throwOnStop = true;
        check(d21Stop.dispatch(stop99) == DispatchResult.FAILED, "STOP 99 fails when stopInstance throws");
        eq(FakeMc21.stopped.size(), 0, "handle 99 not stopped while fault active");
        eq(d21Stop.getTrackedMinecraftVoiceCount(), 1, "voice 99 remains tracked after STOP failure");

        FakeMc21.throwOnStop = false;
        check(d21Stop.dispatch(stop99) == DispatchResult.DISPATCHED, "retry STOP 99 succeeds after fault cleared");
        eq(FakeMc21.stopped.size(), 1, "retry STOP 99 invoked stopInstance");
        check(FakeMc21.stopped.get(0) == handle99, "retry STOP 99 stopped the original handle");
        eq(d21Stop.getTrackedMinecraftVoiceCount(), 0, "voice 99 removed after successful STOP");

        // Explicit STOP must also only remove the matching handle if replaced concurrently during stopInstance.
        FakeMc21.reset();
        final SoundCommand play100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand stop100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d21Stop.dispatch(play100) == DispatchResult.DISPATCHED, "play voice 100 original");
        Object handle100Original = FakeMc21.played.get(0);
        final AtomicReference<DispatchResult> replaceResult = new AtomicReference<DispatchResult>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                replaceResult.set(d21Stop.dispatch(play100));
            }
        };
        try {
            check(d21Stop.dispatch(stop100) == DispatchResult.DISPATCHED, "outer STOP 100 succeeds");
        } finally {
            FakeMc21.onStop = null;
        }
        check(replaceResult.get() == DispatchResult.DISPATCHED, "reentrant replacement of voice 100 succeeded");
        eq(FakeMc21.stopped.size(), 1, "original voice 100 handle stopped only once on reentrant replacement");
        check(FakeMc21.stopped.get(0) == handle100Original, "single stop targeted original voice 100 handle");
        Object handle100Replacement = FakeMc21.played.get(1);
        eq(d21Stop.getTrackedMinecraftVoiceCount(), 1, "replacement voice 100 handle preserved");
        check(d21Stop.dispatch(stop100) == DispatchResult.DISPATCHED, "STOP 100 stops replacement handle");
        eq(FakeMc21.stopped.size(), 2, "original and replacement voice 100 handles stopped once each");
        check(FakeMc21.stopped.get(1) == handle100Replacement,
                "second STOP 100 targeted replacement handle");
        eq(d21Stop.getTrackedMinecraftVoiceCount(), 0, "voice 100 count returns to 0");
        d21Stop.shutdown();
    }

    private static void testAuditReentrantAndConcurrentStopCoalescing() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        long anvilHash = Xxh64.hash("minecraft:block.anvil.land");

        // 1. Persistent reentrant STOP on the same voice coalesces without recursion or double-stop.
        FakeMc21.reset();
        final FakeMc21 fakeMc = new FakeMc21();
        final MinecraftSoundDispatcher d = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeMc, null, new MockOpenAlBackend(), diag);
        d.registerSoundId("minecraft:block.anvil.land");

        final SoundCommand play100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play100) == DispatchResult.DISPATCHED, "play voice 100 for persistent STOP");
        Object handle100 = FakeMc21.played.get(0);
        final AtomicInteger persistentHooks = new AtomicInteger();
        final AtomicReference<DispatchResult> nestedStopRes = new AtomicReference<DispatchResult>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                int count = persistentHooks.incrementAndGet();
                if (count > 8) {
                    throw new AssertionError("reentrant STOP recursed past guard");
                }
                // Intentionally leave FakeMc21.onStop installed to catch unbounded recursion.
                nestedStopRes.set(d.dispatch(stop100));
            }
        };
        try {
            check(d.dispatch(stop100) == DispatchResult.DISPATCHED, "outer persistent STOP 100 succeeds");
        } finally {
            FakeMc21.onStop = null;
        }
        eq(persistentHooks.get(), 1, "persistent reentrant STOP invoked backend once");
        check(nestedStopRes.get() == DispatchResult.DISPATCHED, "nested STOP 100 coalesced cleanly");
        eq(FakeMc21.stopped.size(), 1, "handle 100 recorded stopped once");
        check(FakeMc21.stopped.get(0) == handle100, "stopped handle matches voice 100");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "voice 100 removed after STOP");

        // 2. Failed stop clears the in-flight marker in finally and retains the handle for retry.
        FakeMc21.reset();
        final SoundCommand play101 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 101L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop101 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 101L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play101) == DispatchResult.DISPATCHED, "play voice 101 for faulted reentrant STOP");
        Object handle101 = FakeMc21.played.get(0);
        final AtomicInteger stop101Attempts = new AtomicInteger();
        final AtomicReference<DispatchResult> nested101Res = new AtomicReference<DispatchResult>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                int attempt = stop101Attempts.incrementAndGet();
                if (attempt > 8) {
                    throw new AssertionError("reentrant STOP 101 recursed past guard");
                }
                nested101Res.set(d.dispatch(stop101));
                if (attempt == 1) {
                    throw new IllegalStateException("transient stop failure");
                }
            }
        };
        try {
            check(d.dispatch(stop101) == DispatchResult.FAILED, "first STOP 101 fails when hook throws");
            eq(stop101Attempts.get(), 1, "first STOP 101 called backend once despite nested STOP");
            check(nested101Res.get() == DispatchResult.DISPATCHED, "nested STOP 101 coalesced before failure");
            eq(FakeMc21.stopped.size(), 0, "handle 101 not stopped on first failure");
            eq(d.getTrackedMinecraftVoiceCount(), 1, "handle 101 retained for retry after failure");

            check(d.dispatch(stop101) == DispatchResult.DISPATCHED, "retry STOP 101 succeeds once marker cleared");
        } finally {
            FakeMc21.onStop = null;
        }
        eq(stop101Attempts.get(), 2, "retry STOP 101 invoked backend once");
        eq(FakeMc21.stopped.size(), 1, "handle 101 stopped once after retry");
        check(FakeMc21.stopped.get(0) == handle101, "retry stopped original handle 101");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "voice 101 removed after retry STOP");

        // 3. Persistent reentrant STOP during replacement PLAY stops the prior handle once, and
        //    failed replacement clears the marker and retains the active handle for retry.
        FakeMc21.reset();
        final SoundCommand play102 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 102L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop102 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 102L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play102) == DispatchResult.DISPATCHED, "play voice 102 v1");
        Object handle102v1 = FakeMc21.played.get(0);
        final AtomicInteger replHooks = new AtomicInteger();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                if (replHooks.incrementAndGet() > 8) {
                    throw new AssertionError("replacement STOP 102 recursed past guard");
                }
                d.dispatch(stop102);
            }
        };
        try {
            check(d.dispatch(play102) == DispatchResult.DISPATCHED, "replacement PLAY 102 v2 succeeds");
        } finally {
            FakeMc21.onStop = null;
        }
        eq(replHooks.get(), 1, "replacement prior handle stopped once with persistent reentrant STOP");
        eq(FakeMc21.stopped.size(), 1, "only v1 stopped once");
        check(FakeMc21.stopped.get(0) == handle102v1, "stopped handle is v1");
        Object handle102v2 = FakeMc21.played.get(1);
        eq(d.getTrackedMinecraftVoiceCount(), 1, "v2 tracked after replacement");

        FakeMc21.throwOnStop = true;
        check(d.dispatch(play102) == DispatchResult.FAILED, "replacement v3 fails when stop throws");
        FakeMc21.throwOnStop = false;
        check(d.dispatch(stop102) == DispatchResult.DISPATCHED, "STOP 102 succeeds after failed replacement");
        eq(FakeMc21.stopped.size(), 2, "v2 stopped once after failed replacement");
        check(FakeMc21.stopped.get(1) == handle102v2, "STOP 102 targeted retained v2 handle");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "voice 102 cleared");

        // 4. Concurrent STOP on the same voice from a second thread coalesces without blocking.
        FakeMc21.reset();
        final SoundCommand play103 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 103L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop103 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 103L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play103) == DispatchResult.DISPATCHED, "play voice 103 for concurrent STOP");
        final CountDownLatch enteredStop = new CountDownLatch(1);
        final CountDownLatch releaseStop = new CountDownLatch(1);
        final AtomicInteger concurrentStopCalls = new AtomicInteger();
        final AtomicReference<Throwable> hookErr = new AtomicReference<Throwable>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                concurrentStopCalls.incrementAndGet();
                enteredStop.countDown();
                try {
                    if (!releaseStop.await(5L, TimeUnit.SECONDS)) {
                        hookErr.compareAndSet(null, new AssertionError("releaseStop timed out"));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    hookErr.compareAndSet(null, e);
                }
            }
        };
        final AtomicReference<DispatchResult> resA = new AtomicReference<DispatchResult>();
        final AtomicReference<Throwable> errA = new AtomicReference<Throwable>();
        Thread threadA = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    resA.set(d.dispatch(stop103));
                } catch (Throwable t) {
                    errA.compareAndSet(null, t);
                }
            }
        }, "sound-stop-a");
        threadA.setDaemon(true);
        threadA.start();
        try {
            check(enteredStop.await(5L, TimeUnit.SECONDS), "threadA entered stopInstance");
            final AtomicReference<DispatchResult> resB = new AtomicReference<DispatchResult>();
            final AtomicReference<Throwable> errB = new AtomicReference<Throwable>();
            Thread threadB = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        resB.set(d.dispatch(stop103));
                    } catch (Throwable t) {
                        errB.compareAndSet(null, t);
                    }
                }
            }, "sound-stop-b");
            threadB.setDaemon(true);
            threadB.start();
            threadB.join(5_000L);
            check(!threadB.isAlive(), "concurrent STOP threadB coalesced without blocking");
            check(errB.get() == null, "threadB threw no error: " + errB.get());
            check(resB.get() == DispatchResult.DISPATCHED, "threadB STOP 103 coalesced as DISPATCHED");
            eq(concurrentStopCalls.get(), 1, "only threadA invoked stopInstance");
        } finally {
            releaseStop.countDown();
            threadA.join(5_000L);
            FakeMc21.onStop = null;
        }
        check(!threadA.isAlive(), "threadA finished");
        check(errA.get() == null, "threadA threw no error: " + errA.get());
        check(hookErr.get() == null, "stop hook had no error: " + hookErr.get());
        check(resA.get() == DispatchResult.DISPATCHED, "threadA STOP 103 succeeded");
        eq(concurrentStopCalls.get(), 1, "stopInstance called exactly once across both threads");
        eq(FakeMc21.stopped.size(), 1, "handle 103 stopped once");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "voice 103 cleared after concurrent STOP");

        // 5. Reentrant STOP 0 (stop all) and shutdown() skip handles already marked stopping.
        FakeMc21.reset();
        SoundCommand play104 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 104L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand play105 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 105L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand stop104 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 104L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        final SoundCommand stopAll = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 0L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play104) == DispatchResult.DISPATCHED, "play voice 104");
        check(d.dispatch(play105) == DispatchResult.DISPATCHED, "play voice 105");
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                d.dispatch(stopAll);
            }
        };
        try {
            check(d.dispatch(stop104) == DispatchResult.DISPATCHED, "STOP 104 with reentrant STOP 0 succeeds");
        } finally {
            FakeMc21.onStop = null;
        }
        eq(FakeMc21.stopped.size(), 2, "STOP 0 skipped in-flight voice 104 handle and stopped 105 once");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "all voices cleared after STOP 0");

        FakeMc21.reset();
        SoundCommand play106 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 106L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand play107 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 107L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        SoundCommand stop106 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 106L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play106) == DispatchResult.DISPATCHED, "play voice 106");
        check(d.dispatch(play107) == DispatchResult.DISPATCHED, "play voice 107");
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                d.shutdown();
            }
        };
        try {
            check(d.dispatch(stop106) == DispatchResult.DISPATCHED, "STOP 106 with reentrant shutdown succeeds");
        } finally {
            FakeMc21.onStop = null;
        }
        eq(FakeMc21.stopped.size(), 2, "shutdown skipped in-flight voice 106 handle and stopped 107 once");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "all voices cleared after reentrant shutdown");
    }

    private static void testAuditFailedStopDisplacedHandleRetention() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        long anvilHash = Xxh64.hash("minecraft:block.anvil.land");

        // 1. Reentrant replacement PLAY 100 while STOP 100 fails: retry STOP 100 stops both handles.
        FakeMc21.reset();
        final FakeMc21 fakeMc = new FakeMc21();
        final MinecraftSoundDispatcher d = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeMc, null, new MockOpenAlBackend(), diag);
        d.registerSoundId("minecraft:block.anvil.land");
        final SoundCommand play100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop100 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 100L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play100) == DispatchResult.DISPATCHED, "play voice 100 v1");
        Object handle100v1 = FakeMc21.played.get(0);
        final AtomicReference<DispatchResult> replRes = new AtomicReference<DispatchResult>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                replRes.set(d.dispatch(play100));
                throw new IllegalStateException("stop failed after nested replacement");
            }
        };
        try {
            check(d.dispatch(stop100) == DispatchResult.FAILED, "outer STOP 100 fails after hook throws");
        } finally {
            FakeMc21.onStop = null;
        }
        check(replRes.get() == DispatchResult.DISPATCHED, "nested replacement PLAY 100 succeeded");
        Object handle100v2 = FakeMc21.played.get(1);
        eq(FakeMc21.stopped.size(), 0, "original voice 100 was not stopped when hook threw");
        check(d.dispatch(stop100) == DispatchResult.DISPATCHED, "retry STOP 100 succeeds");
        eq(FakeMc21.stopped.size(), 2, "retry STOP 100 stopped both displaced original and replacement");
        check(FakeMc21.stopped.contains(handle100v1), "retry STOP 100 stopped displaced original handle");
        check(FakeMc21.stopped.contains(handle100v2), "retry STOP 100 stopped replacement handle");
        eq(d.getTrackedMinecraftVoiceCount(), 0, "voice 100 count returns to 0 after retry");

        // 2. Non-cached Long voiceId (> 127) and shutdown cleanup of displaced failed-stop handle.
        FakeMc21.reset();
        final SoundCommand play500 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 500L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stop500 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 500L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        check(d.dispatch(play500) == DispatchResult.DISPATCHED, "play voice 500 v1");
        Object handle500v1 = FakeMc21.played.get(0);
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                d.dispatch(play500);
                throw new IllegalStateException("stop failed for voice 500");
            }
        };
        try {
            check(d.dispatch(stop500) == DispatchResult.FAILED, "STOP 500 fails after hook throws");
        } finally {
            FakeMc21.onStop = null;
        }
        Object handle500v2 = FakeMc21.played.get(1);
        d.shutdown();
        eq(FakeMc21.stopped.size(), 2, "shutdown stopped displaced voice 500 v1 and active v2");
        check(FakeMc21.stopped.contains(handle500v1), "shutdown stopped displaced voice 500 v1");
        check(FakeMc21.stopped.contains(handle500v2), "shutdown stopped active voice 500 v2");

        // 3. Reentrant eviction while evicted voice's stopInstance throws: displaced handle stays reachable.
        FakeMc21.reset();
        final FakeMc21 fakeEvict = new FakeMc21();
        final MinecraftSoundDispatcher dEvict = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fakeEvict, null, new MockOpenAlBackend(), diag);
        dEvict.registerSoundId("minecraft:block.anvil.land");
        for (int i = 1; i <= SoundCommandQueue.MAX_TRACKED_MC_VOICES; i++) {
            SoundCommand fill = new SoundCommand(
                    SoundCommandQueue.CMD_SOUND, 0, anvilHash, (long) (1000 + i), 0,
                    0f, 0f, 0f, 1f, 1f, false, true, false, false);
            check(dEvict.dispatch(fill) == DispatchResult.DISPATCHED, "evict-fail fill " + i);
        }
        Object eldestHandle = FakeMc21.played.get(0);
        final SoundCommand voice65 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 2065L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand voice66 = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 2066L, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
        final SoundCommand stopEldest = new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, anvilHash, 1001L, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
        final AtomicReference<DispatchResult> nestedEvictRes = new AtomicReference<DispatchResult>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                FakeMc21.onStop = null;
                nestedEvictRes.set(dEvict.dispatch(voice66));
                throw new IllegalStateException("evicted stop failed after nested play");
            }
        };
        try {
            check(dEvict.dispatch(voice65) == DispatchResult.FAILED, "outer eviction PLAY 2065 fails when stop throws");
        } finally {
            FakeMc21.onStop = null;
        }
        check(nestedEvictRes.get() == DispatchResult.FAILED,
                "nested PLAY 2066 rejected before displacing in-flight evicted handle with no reservation");
        eq(dEvict.getTrackedMinecraftVoiceCount(), SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "eldest handle stays tracked at capacity without displacement");
        eq(FakeMc21.played.size(), SoundCommandQueue.MAX_TRACKED_MC_VOICES,
                "rejected nested PLAY 2066 did not play");
        eq(FakeMc21.stopped.size(), 0, "eldest handle not stopped when hook threw");
        check(dEvict.dispatch(stopEldest) == DispatchResult.DISPATCHED, "retry STOP 1001 succeeds for retained evicted handle");
        eq(FakeMc21.stopped.size(), 1, "retry STOP 1001 stopped retained evicted handle");
        check(FakeMc21.stopped.get(0) == eldestHandle, "retry STOP 1001 targeted original eldest handle");
        dEvict.shutdown();
        eq(FakeMc21.stopped.size(), SoundCommandQueue.MAX_TRACKED_MC_VOICES, "shutdown stopped all remaining 63 voices");
    }

    private static int countDistinctIdentities(List<?> items) {
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<Object, Boolean>(items.size() * 2 + 1);
        synchronized (items) {
            for (int i = 0; i < items.size(); i++) {
                seen.put(items.get(i), Boolean.TRUE);
            }
        }
        return seen.size();
    }

    private static SoundCommand mcPlay(long soundHash, long voiceId) {
        return new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, soundHash, voiceId, 0,
                0f, 0f, 0f, 1f, 1f, false, true, false, false);
    }

    private static SoundCommand mcStop(long soundHash, long voiceId) {
        return new SoundCommand(
                SoundCommandQueue.CMD_SOUND, 0, soundHash, voiceId, 0,
                0f, 0f, 0f, 1f, 1f, false, false, false, true);
    }

    private static void awaitLatch(CountDownLatch latch, AtomicReference<Throwable> err, String label) {
        try {
            if (!latch.await(5L, TimeUnit.SECONDS)) {
                err.compareAndSet(null, new AssertionError(label + " timed out"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            err.compareAndSet(null, e);
        }
    }

    private static void testAuditRetryCapacityReservationOnInFlightStop() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym21 = buildModernSoundMvmap(HostAbi.MC_1_21_1, false);
        final long anvilHash = Xxh64.hash("minecraft:block.anvil.land");
        final int cap = SoundCommandQueue.MAX_TRACKED_MC_VOICES;
        final SoundCommand stopAll = mcStop(anvilHash, 0L);

        // 1. Overlapping STOP 0 batches of 64: while first STOP 0 is blocked in backend after clearing
        //    trackedMcVoices, all new PLAYs are rejected so failedStopMcVoices stays bounded at 64.
        FakeMc21.reset();
        final FakeMc21 fake1 = new FakeMc21();
        final MinecraftSoundDispatcher d1 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fake1, null, new MockOpenAlBackend(), diag);
        d1.registerSoundId("minecraft:block.anvil.land");
        for (int i = 1; i <= cap; i++) {
            check(d1.dispatch(mcPlay(anvilHash, (long) (1000 + i))) == DispatchResult.DISPATCHED,
                    "overlap64 fill " + i);
        }
        final CountDownLatch stopAll1Entered = new CountDownLatch(1);
        final CountDownLatch stopAll2Entered = new CountDownLatch(1);
        final CountDownLatch releaseStopAlls = new CountDownLatch(1);
        final AtomicInteger stopAllSeq = new AtomicInteger();
        final AtomicReference<Throwable> err1 = new AtomicReference<Throwable>();
        FakeMc21.onStopAll = new Runnable() {
            @Override
            public void run() {
                int seq = stopAllSeq.incrementAndGet();
                if (seq == 1) {
                    stopAll1Entered.countDown();
                } else {
                    stopAll2Entered.countDown();
                }
                awaitLatch(releaseStopAlls, err1, "overlap64 releaseStopAlls");
                throw new IllegalStateException("stopAll failure #" + seq);
            }
        };
        final AtomicReference<DispatchResult> resStop1 = new AtomicReference<DispatchResult>();
        final AtomicReference<DispatchResult> resStop2 = new AtomicReference<DispatchResult>();
        Thread tStop1 = new Thread(() -> resStop1.set(d1.dispatch(stopAll)), "sound-stopall-1");
        Thread tStop2 = new Thread(() -> resStop2.set(d1.dispatch(stopAll)), "sound-stopall-2");
        tStop1.setDaemon(true);
        tStop2.setDaemon(true);
        try {
            tStop1.start();
            check(stopAll1Entered.await(5L, TimeUnit.SECONDS), "overlap64 STOP 0 #1 entered backend");
            eq(d1.getTrackedMinecraftVoiceCount(), 0, "overlap64 tracked cleared before stopAll");
            for (int i = 1; i <= cap; i++) {
                check(d1.dispatch(mcPlay(anvilHash, (long) (2000 + i))) == DispatchResult.FAILED,
                        "overlap64 batch2 PLAY rejected while 64 reservations held: " + i);
            }
            eq(FakeMc21.played.size(), cap, "overlap64 rejected batch2 did not invoke playInstance");
            tStop2.start();
            check(stopAll2Entered.await(5L, TimeUnit.SECONDS), "overlap64 STOP 0 #2 entered backend");
        } finally {
            releaseStopAlls.countDown();
            tStop1.join(5_000L);
            tStop2.join(5_000L);
            FakeMc21.onStopAll = null;
        }
        check(err1.get() == null, "overlap64 hook error: " + err1.get());
        check(resStop1.get() == DispatchResult.FAILED, "overlap64 STOP 0 #1 failed");
        check(resStop2.get() == DispatchResult.FAILED, "overlap64 STOP 0 #2 failed");
        eq(d1.getTrackedMinecraftVoiceCount(), 0, "overlap64 tracked remains 0 after failed STOP 0");
        eq(FakeMc21.stopped.size(), 0, "overlap64 no stopInstance ran when stopAll threw");
        check(d1.dispatch(stopAll) == DispatchResult.DISPATCHED, "overlap64 recovery STOP 0 succeeds");
        eq(FakeMc21.stopped.size(), cap, "overlap64 recovery STOP 0 stopped exactly 64 handles");
        eq(countDistinctIdentities(FakeMc21.stopped), cap, "overlap64 exactly 64 distinct handles retained");
        check(d1.dispatch(mcPlay(anvilHash, 3001L)) == DispatchResult.DISPATCHED,
                "overlap64 PLAY succeeds after recovery clears failed stops");
        d1.shutdown();

        // 2. Partial overlapping STOP 0 batches (32 + 32 + overflow): total retained stays at 64.
        FakeMc21.reset();
        final FakeMc21 fake2 = new FakeMc21();
        final MinecraftSoundDispatcher d2 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fake2, null, new MockOpenAlBackend(), diag);
        d2.registerSoundId("minecraft:block.anvil.land");
        int half = cap / 2;
        for (int i = 1; i <= half; i++) {
            check(d2.dispatch(mcPlay(anvilHash, (long) (4000 + i))) == DispatchResult.DISPATCHED,
                    "partial32 batch1 " + i);
        }
        final CountDownLatch p1Entered = new CountDownLatch(1);
        final CountDownLatch p2Entered = new CountDownLatch(1);
        final CountDownLatch pRelease = new CountDownLatch(1);
        final AtomicInteger pSeq = new AtomicInteger();
        final AtomicReference<Throwable> err2 = new AtomicReference<Throwable>();
        FakeMc21.onStopAll = new Runnable() {
            @Override
            public void run() {
                int seq = pSeq.incrementAndGet();
                if (seq == 1) {
                    p1Entered.countDown();
                } else {
                    p2Entered.countDown();
                }
                awaitLatch(pRelease, err2, "partial32 pRelease");
                throw new IllegalStateException("partial stopAll failure #" + seq);
            }
        };
        Thread tp1 = new Thread(() -> d2.dispatch(stopAll), "sound-partial-1");
        Thread tp2 = new Thread(() -> d2.dispatch(stopAll), "sound-partial-2");
        tp1.setDaemon(true);
        tp2.setDaemon(true);
        try {
            tp1.start();
            check(p1Entered.await(5L, TimeUnit.SECONDS), "partial32 STOP 0 #1 entered backend");
            for (int i = 1; i <= half; i++) {
                check(d2.dispatch(mcPlay(anvilHash, (long) (5000 + i))) == DispatchResult.DISPATCHED,
                        "partial32 batch2 allowed up to remaining 32: " + i);
            }
            eq(d2.getTrackedMinecraftVoiceCount(), half, "partial32 tracked == 32 alongside 32 reserved");
            check(d2.dispatch(mcPlay(anvilHash, 5999L)) == DispatchResult.FAILED,
                    "partial32 33rd PLAY rejected at 32 tracked + 32 reserved");
            tp2.start();
            check(p2Entered.await(5L, TimeUnit.SECONDS), "partial32 STOP 0 #2 entered backend");
            check(d2.dispatch(mcPlay(anvilHash, 6000L)) == DispatchResult.FAILED,
                    "partial32 PLAY rejected at 64 reserved across two STOP 0 batches");
        } finally {
            pRelease.countDown();
            tp1.join(5_000L);
            tp2.join(5_000L);
            FakeMc21.onStopAll = null;
        }
        check(err2.get() == null, "partial32 hook error: " + err2.get());
        check(d2.dispatch(stopAll) == DispatchResult.DISPATCHED, "partial32 recovery STOP 0 succeeds");
        eq(FakeMc21.stopped.size(), cap, "partial32 recovery stopped exactly 64 handles");
        eq(countDistinctIdentities(FakeMc21.stopped), cap, "partial32 64 distinct handles retained");
        d2.shutdown();

        // 3. Reservations release on successful STOP 0 so subsequent PLAY succeeds immediately.
        FakeMc21.reset();
        final FakeMc21 fake3 = new FakeMc21();
        final MinecraftSoundDispatcher d3 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fake3, null, new MockOpenAlBackend(), diag);
        d3.registerSoundId("minecraft:block.anvil.land");
        for (int i = 1; i <= cap; i++) {
            check(d3.dispatch(mcPlay(anvilHash, (long) (7000 + i))) == DispatchResult.DISPATCHED,
                    "release fill " + i);
        }
        final CountDownLatch relEntered = new CountDownLatch(1);
        final CountDownLatch relGo = new CountDownLatch(1);
        final AtomicReference<Throwable> err3 = new AtomicReference<Throwable>();
        FakeMc21.onStopAll = new Runnable() {
            @Override
            public void run() {
                relEntered.countDown();
                awaitLatch(relGo, err3, "release relGo");
            }
        };
        final AtomicReference<DispatchResult> relRes = new AtomicReference<DispatchResult>();
        Thread tRel = new Thread(() -> relRes.set(d3.dispatch(stopAll)), "sound-release");
        tRel.setDaemon(true);
        try {
            tRel.start();
            check(relEntered.await(5L, TimeUnit.SECONDS), "release STOP 0 entered backend");
            check(d3.dispatch(mcPlay(anvilHash, 7999L)) == DispatchResult.FAILED,
                    "release PLAY rejected while STOP 0 holds 64 reservations");
        } finally {
            relGo.countDown();
            tRel.join(5_000L);
            FakeMc21.onStopAll = null;
        }
        check(err3.get() == null, "release hook error: " + err3.get());
        check(relRes.get() == DispatchResult.DISPATCHED, "release STOP 0 succeeded");
        eq(FakeMc21.stopped.size(), cap, "release STOP 0 stopped all 64 handles");
        for (int i = 1; i <= cap; i++) {
            check(d3.dispatch(mcPlay(anvilHash, (long) (8000 + i))) == DispatchResult.DISPATCHED,
                    "release PLAY succeeds after all 64 reservations freed: " + i);
        }
        d3.shutdown();

        // 4. Handle already stopping in STOP id when STOP 0 clears trackedMcVoices is reserved once
        //    and transferred on failure when both stops throw.
        FakeMc21.reset();
        final FakeMc21 fake4 = new FakeMc21();
        final MinecraftSoundDispatcher d4 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fake4, null, new MockOpenAlBackend(), diag);
        d4.registerSoundId("minecraft:block.anvil.land");
        for (int i = 1; i <= cap; i++) {
            check(d4.dispatch(mcPlay(anvilHash, (long) (9000 + i))) == DispatchResult.DISPATCHED,
                    "shared fill " + i);
        }
        final CountDownLatch singleEntered = new CountDownLatch(1);
        final CountDownLatch singleGo = new CountDownLatch(1);
        final CountDownLatch allEntered = new CountDownLatch(1);
        final CountDownLatch allGo = new CountDownLatch(1);
        final AtomicReference<Throwable> err4 = new AtomicReference<Throwable>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                singleEntered.countDown();
                awaitLatch(singleGo, err4, "shared singleGo");
                throw new IllegalStateException("single stop failed");
            }
        };
        FakeMc21.onStopAll = new Runnable() {
            @Override
            public void run() {
                allEntered.countDown();
                awaitLatch(allGo, err4, "shared allGo");
                throw new IllegalStateException("stopAll failed");
            }
        };
        Thread tSingle = new Thread(() -> d4.dispatch(mcStop(anvilHash, 9001L)), "sound-shared-single");
        Thread tAll = new Thread(() -> d4.dispatch(stopAll), "sound-shared-all");
        tSingle.setDaemon(true);
        tAll.setDaemon(true);
        try {
            tSingle.start();
            check(singleEntered.await(5L, TimeUnit.SECONDS), "shared STOP 9001 entered backend");
            tAll.start();
            check(allEntered.await(5L, TimeUnit.SECONDS), "shared STOP 0 entered backend");
            eq(d4.getTrackedMinecraftVoiceCount(), 0, "shared tracked cleared by STOP 0");
            check(d4.dispatch(mcPlay(anvilHash, 9999L)) == DispatchResult.FAILED,
                    "shared PLAY rejected while 1 single + 63 stopAll handles are reserved");
        } finally {
            allGo.countDown();
            singleGo.countDown();
            tAll.join(5_000L);
            tSingle.join(5_000L);
            FakeMc21.onStop = null;
            FakeMc21.onStopAll = null;
        }
        check(err4.get() == null, "shared hook error: " + err4.get());
        check(d4.dispatch(stopAll) == DispatchResult.DISPATCHED, "shared recovery STOP 0 succeeds");
        eq(FakeMc21.stopped.size(), cap, "shared recovery stopped all 64 handles (including 9001)");
        eq(countDistinctIdentities(FakeMc21.stopped), cap, "shared 64 distinct handles retained");
        d4.shutdown();

        // 5. Replacement displacement consumes 1 reservation, transfers it on failure, rejects new PLAY
        //    at 63 tracked + 1 reserved, and rejects replacement before displacement at 64 tracked.
        FakeMc21.reset();
        final FakeMc21 fake5 = new FakeMc21();
        final MinecraftSoundDispatcher d5 = MinecraftSoundDispatcher.bind(
                sym21, InputDpiSyncTest.class.getClassLoader(), MethodHandles.publicLookup(),
                () -> fake5, null, new MockOpenAlBackend(), diag);
        d5.registerSoundId("minecraft:block.anvil.land");
        check(d5.dispatch(mcPlay(anvilHash, 10001L)) == DispatchResult.DISPATCHED, "replCap play v1");
        final Object replV1 = FakeMc21.played.get(0);
        final CountDownLatch replEntered = new CountDownLatch(1);
        final CountDownLatch replGo = new CountDownLatch(1);
        final AtomicReference<Throwable> err5 = new AtomicReference<Throwable>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                replEntered.countDown();
                awaitLatch(replGo, err5, "replCap replGo");
                throw new IllegalStateException("replCap STOP 10001 failed");
            }
        };
        Thread tRepl = new Thread(() -> d5.dispatch(mcStop(anvilHash, 10001L)), "sound-repl-cap");
        tRepl.setDaemon(true);
        try {
            tRepl.start();
            check(replEntered.await(5L, TimeUnit.SECONDS), "replCap STOP 10001 entered backend");
            check(d5.dispatch(mcPlay(anvilHash, 10001L)) == DispatchResult.DISPATCHED,
                    "replCap replacement PLAY 10001 v2 succeeds with spare reservation");
            for (int i = 2; i <= cap - 1; i++) {
                check(d5.dispatch(mcPlay(anvilHash, (long) (10000 + i))) == DispatchResult.DISPATCHED,
                        "replCap fill " + i);
            }
            eq(d5.getTrackedMinecraftVoiceCount(), cap - 1, "replCap 63 tracked + 1 reserved");
            check(d5.dispatch(mcPlay(anvilHash, 10064L)) == DispatchResult.FAILED,
                    "replCap 64th PLAY rejected while displaced v1 holds reservation");
        } finally {
            replGo.countDown();
            tRepl.join(5_000L);
            FakeMc21.onStop = null;
        }
        check(err5.get() == null, "replCap hook error: " + err5.get());
        // 6. Now v1 sits in failedStopMcVoices. While a concurrent retry STOP 10001 is in flight on v1,
        //    a new PLAY 10064 must still be rejected instead of bypassing the cap.
        final CountDownLatch retryEntered = new CountDownLatch(1);
        final CountDownLatch retryGo = new CountDownLatch(1);
        final AtomicReference<Throwable> err6 = new AtomicReference<Throwable>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                retryEntered.countDown();
                awaitLatch(retryGo, err6, "replCap retryGo");
            }
        };
        Thread tRetry = new Thread(() -> d5.dispatch(mcStop(anvilHash, 10001L)), "sound-retry-inflight");
        tRetry.setDaemon(true);
        try {
            tRetry.start();
            check(retryEntered.await(5L, TimeUnit.SECONDS), "retryInFlight entered backend");
            check(d5.dispatch(mcPlay(anvilHash, 10064L)) == DispatchResult.FAILED,
                    "retryInFlight PLAY 10064 rejected while 63 tracked + 1 retrying failed handle");
        } finally {
            retryGo.countDown();
            tRetry.join(5_000L);
            FakeMc21.onStop = null;
        }
        check(err6.get() == null, "retryInFlight hook error: " + err6.get());
        check(FakeMc21.stopped.contains(replV1), "retryInFlight stopped displaced v1");
        // Refill back to 64 tracked, then verify replacement PLAY is rejected before displacing at 64/64.
        check(d5.dispatch(mcPlay(anvilHash, 10001L)) == DispatchResult.DISPATCHED, "fullRepl refill 10001");
        check(d5.dispatch(mcPlay(anvilHash, 10064L)) == DispatchResult.DISPATCHED, "fullRepl refill 10064");
        eq(d5.getTrackedMinecraftVoiceCount(), cap, "fullRepl at 64 tracked");
        int playedBeforeFullRepl = FakeMc21.played.size();
        final CountDownLatch fullEntered = new CountDownLatch(1);
        final CountDownLatch fullGo = new CountDownLatch(1);
        final AtomicReference<Throwable> err7 = new AtomicReference<Throwable>();
        FakeMc21.onStop = new Runnable() {
            @Override
            public void run() {
                fullEntered.countDown();
                awaitLatch(fullGo, err7, "fullRepl fullGo");
                throw new IllegalStateException("fullRepl STOP 10001 failed");
            }
        };
        Thread tFull = new Thread(() -> d5.dispatch(mcStop(anvilHash, 10001L)), "sound-full-repl");
        tFull.setDaemon(true);
        try {
            tFull.start();
            check(fullEntered.await(5L, TimeUnit.SECONDS), "fullRepl STOP 10001 entered backend");
            check(d5.dispatch(mcPlay(anvilHash, 10001L)) == DispatchResult.FAILED,
                    "fullRepl replacement rejected before displacement when 0 reservations remain");
            eq(d5.getTrackedMinecraftVoiceCount(), cap, "fullRepl tracked voice was not displaced");
            eq(FakeMc21.played.size(), playedBeforeFullRepl, "fullRepl rejected replacement did not play");
        } finally {
            fullGo.countDown();
            tFull.join(5_000L);
            FakeMc21.onStop = null;
        }
        check(err7.get() == null, "fullRepl hook error: " + err7.get());
        eq(d5.getTrackedMinecraftVoiceCount(), cap, "fullRepl tracked voice still present after failed STOP");
        d5.shutdown();
        eq(FakeMc21.stopped.size(), cap + 2, "shutdown stopped all 64 remaining voices (plus prior v1 and v2)");
    }

    private static void eqd(double actual, double expected, String msg) {
        if (Double.doubleToLongBits(actual) != Double.doubleToLongBits(expected)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
        passed++;
    }
}
