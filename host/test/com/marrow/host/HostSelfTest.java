package com.marrow.host;

import com.marrow.bridge.MarrowBridge;
import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import static com.marrow.host.HostAbi.*;
import static java.lang.constant.ConstantDescs.*;
import static java.lang.foreign.ValueLayout.*;

public final class HostSelfTest {
    private static int passed;

    public static final List<String> TRACE = new ArrayList<>();

    public static void main(String[] args) throws Throwable {
        if (args.length == 1 && "--agent-smoke".equals(args[0])) {
            check(MarrowBridge.class.getClassLoader() == null, "MarrowBridge must live on bootstrap classloader");
            check(MarrowBridge.frameAddr != 0L && (MarrowBridge.frameAddr & 127L) == 0L, "frameAddr aligned");
            System.out.println("[HostSelfTest] agent smoke OK (bootstrap loader verified)");
            return;
        }
        Path buildDir = Path.of(args.length > 0 ? args[0] : "marrow/host/build").toAbsolutePath();
        Path tmp = Files.createTempDirectory("marrow-host-test-");
        try {
            testBridgeJarConstraints(buildDir.resolve("marrow-bridge.jar"));
            testAgentJarManifest(buildDir.resolve("marrow-agent.jar"));
            testHostFrameOffsets();
            testWave5AbiAndWireParity(buildDir);
            testXxh64();
            testNativeRuntimeNoDllAndRings(tmp);
            testClotContentReader();
            testVirtualPack();
            testContentBridgeCommandsAndEvents(tmp);
            testFastGate();
            testBytecodeTransformsAndCache(tmp);
            testGeneratedProxiesAndNewHooks();
            testRealDllFfmCriticalFalse();
            System.out.println("[HostSelfTest] ALL " + passed + " CHECKS PASSED");
        } finally {
            try (var s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
            }
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void eq(long actual, long expected, String msg) {
        if (actual != expected) throw new AssertionError("FAIL: " + msg + " expected=0x" + Long.toHexString(expected) + " actual=0x" + Long.toHexString(actual));
        passed++;
    }

    private static void testBridgeJarConstraints(Path jarPath) throws Exception {
        check(Files.isRegularFile(jarPath), "marrow-bridge.jar exists");
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            int clsCount = 0;
            var entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry je = entries.nextElement();
                if (!je.getName().endsWith(".class")) continue;
                clsCount++;
                byte[] bytes = jf.getInputStream(je).readAllBytes();
                ClassModel cm = ClassFile.of().parse(bytes);
                eq(cm.majorVersion(), 52, je.getName() + " must be Java 8 (--release 8, major 52)");
                for (var entry : cm.constantPool()) {
                    if (entry instanceof ClassEntry ce) {
                        String n = ce.asInternalName();
                        if (n.startsWith("[")) continue;
                        boolean ok = n.startsWith("java/lang/") || n.startsWith("java/nio/") || n.equals("java/io/PrintStream") || n.startsWith("com/marrow/bridge/");
                        check(ok && !n.startsWith("java/lang/foreign/"), je.getName() + " forbidden ref: " + n);
                    }
                }
            }
            check(clsCount >= 1, "bridge jar has MarrowBridge");
            check(jf.getJarEntry("com/marrow/bridge/MarrowNative.class") == null, "MarrowNative JNI fallback removed");
        }
    }

    private static void testAgentJarManifest(Path jarPath) throws Exception {
        check(Files.isRegularFile(jarPath), "marrow-agent.jar exists");
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            java.util.jar.Attributes a = jf.getManifest().getMainAttributes();
            check("com.marrow.host.MarrowAgent".equals(a.getValue("Premain-Class")), "Premain-Class set");
            check("true".equals(a.getValue("Can-Retransform-Classes")), "Can-Retransform-Classes true");
            check("true".equals(a.getValue("Can-Redefine-Classes")), "Can-Redefine-Classes true");
            check(jf.getJarEntry("META-INF/marrow-bridge.jar") != null, "embedded META-INF/marrow-bridge.jar");
            check(jf.getJarEntry("com/marrow/bridge/MarrowBridge.class") == null, "MarrowBridge not duplicated at agent jar root");
        }
    }

    private static void testHostFrameOffsets() {
        eq(MAGIC, 0x4D525731, "MAGIC");
        eq(ABI_VERSION, 1, "ABI_VERSION");
        eq(ALIGNMENT, 128, "ALIGNMENT");
        eq(HOST_FRAME_BYTES, 4096, "HOST_FRAME_BYTES");
        eq(EVENT_RING_BYTES, 65536, "EVENT_RING_BYTES");
        eq(CMD_RING_BYTES, 65536, "CMD_RING_BYTES");
        eq(PACKET_ARENA_BYTES, 262144, "PACKET_ARENA_BYTES");
        eq(OFF_MAGIC, 0x000, "OFF_MAGIC");
        eq(OFF_ABI_VERSION, 0x004, "OFF_ABI_VERSION");
        eq(OFF_MC_VERSION_ID, 0x008, "OFF_MC_VERSION_ID");
        eq(OFF_HOST_FLAGS, 0x00C, "OFF_HOST_FLAGS");
        eq(OFF_ACTIVE_HOOKS_MASK, 0x010, "OFF_ACTIVE_HOOKS_MASK");
        eq(OFF_OUT_FLAGS, 0x018, "OFF_OUT_FLAGS");
        eq(OFF_TRAP_COUNT, 0x01C, "OFF_TRAP_COUNT");
        eq(OFF_FRAME_INDEX, 0x020, "OFF_FRAME_INDEX");
        eq(OFF_SERVER_TICK, 0x028, "OFF_SERVER_TICK");
        eq(OFF_WALL_TIME_NS, 0x030, "OFF_WALL_TIME_NS");
        eq(OFF_DT_SEC, 0x038, "OFF_DT_SEC");
        eq(OFF_PARTIAL_TICK, 0x03C, "OFF_PARTIAL_TICK");
        eq(OFF_FB_WIDTH, 0x040, "OFF_FB_WIDTH");
        eq(OFF_FB_HEIGHT, 0x044, "OFF_FB_HEIGHT");
        eq(OFF_WIN_WIDTH, 0x048, "OFF_WIN_WIDTH");
        eq(OFF_WIN_HEIGHT, 0x04C, "OFF_WIN_HEIGHT");
        eq(OFF_GUI_SCALE, 0x050, "OFF_GUI_SCALE");
        eq(OFF_FOV_DEG, 0x054, "OFF_FOV_DEG");
        eq(OFF_MAIN_FBO_ID, 0x058, "OFF_MAIN_FBO_ID");
        eq(OFF_MAIN_COLOR_TEX, 0x05C, "OFF_MAIN_COLOR_TEX");
        eq(OFF_MAIN_DEPTH_TEX, 0x060, "OFF_MAIN_DEPTH_TEX");
        eq(OFF_DEPTH_IS_RBO, 0x064, "OFF_DEPTH_IS_RBO");
        eq(OFF_EVENT_RING_ADDR, 0x068, "OFF_EVENT_RING_ADDR");
        eq(OFF_CMD_RING_ADDR, 0x070, "OFF_CMD_RING_ADDR");
        eq(OFF_PACKET_ARENA_ADDR, 0x078, "OFF_PACKET_ARENA_ADDR");
        eq(OFF_ACTIVE_PACK_IDX, 0x0A0, "OFF_ACTIVE_PACK_IDX");
        eq(OFF_DRAWER_OPEN, 0x0A4, "OFF_DRAWER_OPEN");
        eq(OFF_CAM_POS, 0x100, "OFF_CAM_POS");
        eq(OFF_PREV_CAM_POS, 0x118, "OFF_PREV_CAM_POS");
        eq(OFF_CAM_YAW, 0x130, "OFF_CAM_YAW");
        eq(OFF_CAM_PITCH, 0x134, "OFF_CAM_PITCH");
        eq(OFF_CAM_ROLL, 0x138, "OFF_CAM_ROLL");
        eq(OFF_SUN_ANGLE_RAD, 0x13C, "OFF_SUN_ANGLE_RAD");
        eq(OFF_WORLD_TIME_TICKS, 0x140, "OFF_WORLD_TIME_TICKS");
        eq(OFF_RAIN_STRENGTH, 0x148, "OFF_RAIN_STRENGTH");
        eq(OFF_THUNDER_STRENGTH, 0x14C, "OFF_THUNDER_STRENGTH");
        eq(OFF_DIMENSION_ID, 0x150, "OFF_DIMENSION_ID");
        eq(OFF_MOUSE_X, 0x170, "OFF_MOUSE_X");
        eq(OFF_MOUSE_Y, 0x174, "OFF_MOUSE_Y");
        eq(OFF_SCROLL_DY, 0x17C, "OFF_SCROLL_DY");
        eq(OFF_MOUSE_BUTTONS, 0x180, "OFF_MOUSE_BUTTONS");
        eq(OFF_CURSOR_GRABBED, 0x184, "OFF_CURSOR_GRABBED");
        eq(OFF_MC_SCREEN_OPEN, 0x188, "OFF_MC_SCREEN_OPEN");
        eq(OFF_KEY_BITMAP, 0x190, "OFF_KEY_BITMAP");
        eq(OFF_GBUFFER_MV, 0x200, "OFF_GBUFFER_MV");
        eq(OFF_GBUFFER_PROJ, 0x240, "OFF_GBUFFER_PROJ");
        eq(OFF_OUT_FOV_SCALE, 0x360, "OFF_OUT_FOV_SCALE");
        eq(OFF_BOOT_US, 0x400, "OFF_BOOT_US");
        eq(OFF_CLOT_MMAP_US, 0x408, "OFF_CLOT_MMAP_US");
        eq(OFF_DISPATCH_NS, 0x410, "OFF_DISPATCH_NS");
        eq(OFF_GPU_PASS_NS, 0x418, "OFF_GPU_PASS_NS");
        eq(OFF_MOD_COUNT, 0x420, "OFF_MOD_COUNT");
        eq(OFF_QUARANTINED_COUNT, 0x424, "OFF_QUARANTINED_COUNT");
        eq(OFF_CONTROL_PORT, 0x438, "OFF_CONTROL_PORT");
        eq(OFF_FPS_EWMA, 0x43C, "OFF_FPS_EWMA");
        eq(OFF_BLOOD_UBO, 0x600, "OFF_BLOOD_UBO");
        eq(BLOOD_UBO_BYTES, 1792, "BLOOD_UBO_BYTES");
        eq(OFF_STATUS_LEN, 0xD00, "OFF_STATUS_LEN");
        eq(OFF_STATUS_BUF, 0xD04, "OFF_STATUS_BUF");
        eq(EVENT_CAP * EVENT_STRIDE + RING_DATA_OFF, EVENT_RING_BYTES, "EventRing total");
        eq(CMD_DATA_BYTES + RING_DATA_OFF, CMD_RING_BYTES, "CmdRing total");
        eq(MC_1_21_1, 12101, "MC_1_21_1");
        eq(MC_26_1_2, 260102, "MC_26_1_2");
        eq(HOST_FLAG_SPLASH_DONE, 4, "HOST_FLAG_SPLASH_DONE");
        eq(HOOK_INIT, 1L, "HOOK_INIT");
        eq(HOOK_HUD_2D, 1L << 6, "HOOK_HUD_2D");
        eq(HOOK_NET_S2C, 1L << 14, "HOOK_NET_S2C");
    }

    private static void testXxh64() {
        eq(xxh64(""), 0xEF46DB3751D8E999L, "xxh64 empty");
        eq(xxh64("a"), 0xD24EC4F1A98C6E5BL, "xxh64 'a'");
        eq(xxh64("net/minecraft/client/Minecraft"), xxh64("net/minecraft/client/Minecraft"), "xxh64 deterministic");
        check(xxh64("net/minecraft/client/Minecraft") != xxh64("net/minecraft/client/renderer/GameRenderer"), "xxh64 distinct");
    }

    private static void testNativeRuntimeNoDllAndRings(Path tmp) {
        NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
        check(!rt.isBound(), "no-dll mode is unbound");
        check((rt.frame.address() & 127L) == 0L, "HostFrame 128B aligned");
        check((rt.eventRing.address() & 127L) == 0L, "EventRing 128B aligned");
        check((rt.cmdRing.address() & 127L) == 0L, "CmdRing 128B aligned");
        check((rt.packetArena.address() & 127L) == 0L, "PacketArena 128B aligned");
        eq(rt.frame.get(INT_LE, OFF_MAGIC), MAGIC, "frame magic written");
        eq(rt.frame.get(INT_LE, OFF_ABI_VERSION), ABI_VERSION, "frame abi_version written");
        eq(rt.frame.get(LONG_LE, OFF_EVENT_RING_ADDR), rt.eventRing.address(), "event_ring_addr written");
        eq(rt.frame.get(LONG_LE, OFF_CMD_RING_ADDR), rt.cmdRing.address(), "cmd_ring_addr written");
        eq(rt.frame.get(LONG_LE, OFF_PACKET_ARENA_ADDR), rt.packetArena.address(), "packet_arena_addr written");
        check(rt.frame.get(FLOAT_LE, OFF_OUT_FOV_SCALE) == 1.0f, "out_fov_scale defaults to 1.0f");

        check(rt.pushEvent(EV_KEY, 2, 66, 1, 0), "pushEvent succeeds");
        eq(rt.eventRing.get(LONG_LE, RING_WRITE_OFF), 1L, "event write_seq == 1");
        eq(rt.eventRing.get(SHORT_LE, RING_DATA_OFF), EV_KEY, "event kind == EV_KEY");
        eq(rt.eventRing.get(INT_LE, RING_DATA_OFF + 4), 66, "event a == 66");

        long wrapAt = CMD_DATA_BYTES - 8L;
        rt.cmdRing.set(LONG_LE, RING_READ_OFF, wrapAt);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + wrapAt, (short) CMD_WRAP);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF, (short) CMD_CURSOR);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + 2, (short) 1);
        rt.cmdRing.set(INT_LE, RING_DATA_OFF + 4, 0);
        rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, 8L);
        int[] got = { 0, 0 };
        rt.drainCommands((op, fl, p) -> { got[0] = op; got[1] = fl; });
        eq(got[0], CMD_CURSOR, "drained CMD_CURSOR across wrap");
        eq(got[1], 1, "CMD_CURSOR flags == 1");
        eq(rt.cmdRing.get(LONG_LE, RING_READ_OFF), 8L, "cmd read_off advanced");
    }

    private static void testFastGate() {
        int[] calls = { 0 };
        MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
            @Override public int onHook(long b) { calls[0]++; return 7; }
            @Override public void onInit(Object mc, int t) {}
            @Override public void onTick(Object mc, int t) {}
            @Override public void onShutdown(Object mc) {}
            @Override public void onResize(Object t, int w, int h) {}
            @Override public void onFrameBegin(Object mc) { TRACE.add("frameBegin"); }
            @Override public void onFrameEnd(Object mc) { TRACE.add("frameEnd"); }
            @Override public void onWorldPost(Object t, Object mv, Object p, int tag) { TRACE.add("worldPost:" + tag); }
            @Override public void onHud(Object t, float pt, int tag) { TRACE.add("hud:" + tag); }
            @Override public void onServerTick(Object s) {}
            @Override public void onPlayerJoin(Object p) {}
            @Override public void onPlayerLeave(Object p) {}
            @Override public void onNetC2S(Object p) {}
        };
        MarrowBridge.activeHooksMask = 0L;
        eq(MarrowBridge.onHook(HOOK_WORLD_POST), 0, "fast gate skips when bit 0");
        eq(calls[0], 0, "dispatcher not called");
        MarrowBridge.activeHooksMask = HOOK_WORLD_POST | HOOK_HUD_2D;
        eq(MarrowBridge.onHook(HOOK_WORLD_POST), 7, "fast gate invokes when bit 1");
        eq(calls[0], 1, "dispatcher called once");
    }

    public static void mark(String s) { TRACE.add(s); }

    private static void testBytecodeTransformsAndCache(Path tmp) throws Exception {
        Path cacheDir = tmp.resolve("class-cache");
        MarrowAgent.Transformer tr = new MarrowAgent.Transformer(null, null, cacheDir, true);
        ClassFile cf = ClassFile.of();
        ClassDesc cdSelf = ClassDesc.of(HostSelfTest.class.getName());
        MethodTypeDesc mtdMark = MethodTypeDesc.of(CD_void, CD_String);

        // 1. Synthetic vanilla 1.21.1 fgo: c(Z)V invokes fam.f()V, verifies execution order & cache hit
        ClassDesc cdFam = ClassDesc.ofInternalName("fam");
        byte[] famStub = cf.build(cdFam, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MTD_void, ClassFile.ACC_PUBLIC, b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
            cb.withMethodBody("f", MTD_void, ClassFile.ACC_PUBLIC, b -> b.ldc("swap121").invokestatic(cdSelf, "mark", mtdMark).return_());
        });
        byte[] fgoOrig = cf.build(ClassDesc.ofInternalName("fgo"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MTD_void, ClassFile.ACC_PUBLIC, b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
            cb.withMethodBody("t", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("close", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("c", MethodTypeDesc.of(CD_void, CD_boolean), ClassFile.ACC_PUBLIC, b -> {
                b.ldc("blit121").invokestatic(cdSelf, "mark", mtdMark);
                b.new_(cdFam).dup().invokespecial(cdFam, "<init>", MTD_void).invokevirtual(cdFam, "f", MTD_void);
                b.return_();
            });
        });
        byte[] fgoOut1 = tr.transform(null, HostSelfTest.class.getClassLoader(), "fgo", null, null, fgoOrig);
        check(fgoOut1 != null && verifyWithDummyHierarchy(fgoOut1), "fgo transformed & verified");
        eq(tr.transformCount.get(), 1, "transformCount == 1 after miss");
        byte[] fgoOut2 = tr.transform(null, HostSelfTest.class.getClassLoader(), "fgo", null, null, fgoOrig);
        check(Arrays.equals(fgoOut1, fgoOut2), "cache hit returns identical bytes");
        eq(tr.transformCount.get(), 1, "transformCount unchanged on cache hit");
        check(Files.isRegularFile(cacheDir.resolve(String.format("%016x_%d.class", xxh64("fgo"), fgoOrig.length))), "cache file created");

        TRACE.clear();
        MarrowBridge.activeHooksMask = HOOK_FRAME_BEGIN | HOOK_HUD_2D | HOOK_FRAME_END;
        var cl = new ClassLoader(HostSelfTest.class.getClassLoader()) {
            Class<?> def(String n, byte[] b) { return defineClass(n, b, 0, b.length); }
        };
        cl.def("fam", famStub);
        Class<?> fgoCls = cl.def("fgo", fgoOut1);
        fgoCls.getMethod("c", boolean.class).invoke(fgoCls.getConstructor().newInstance(), true);
        check(TRACE.equals(List.of("frameBegin", "blit121", "hud:12101", "swap121", "frameEnd")), "fgo.c order: " + TRACE);

        // 2. Synthetic vanilla 26.1.2 Minecraft: <init>, tick, close, runTick, renderFrame
        ClassDesc cdGc = ClassDesc.ofInternalName("net/minecraft/client/main/GameConfig");
        ClassDesc cdRs = ClassDesc.ofInternalName("com/mojang/blaze3d/systems/RenderSystem");
        ClassDesc cdTfc = ClassDesc.ofInternalName("com/mojang/blaze3d/TracyFrameCapture");
        byte[] mcOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/client/Minecraft"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MethodTypeDesc.of(CD_void, cdGc), ClassFile.ACC_PUBLIC,
                b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
            cb.withMethodBody("tick", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("close", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("runTick", MethodTypeDesc.of(CD_void, CD_boolean), ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("renderFrame", MethodTypeDesc.of(CD_void, CD_boolean), ClassFile.ACC_PUBLIC, b -> {
                b.aconst_null().invokestatic(cdRs, "flipFrame", MethodTypeDesc.of(CD_void, cdTfc)).return_();
            });
        });
        byte[] mcOut = tr.transform(null, null, "net/minecraft/client/Minecraft", null, null, mcOrig);
        check(mcOut != null && verifyWithDummyHierarchy(mcOut), "Minecraft 26.1.2 transformed & verified");
        check(indexOfInvoke(mcOut, "<init>", "com/marrow/bridge/MarrowBridge", "onInit") >= 0, "Minecraft.<init> hooked");
        check(indexOfInvoke(mcOut, "tick", "com/marrow/bridge/MarrowBridge", "onTick") >= 0, "Minecraft.tick hooked");
        check(indexOfInvoke(mcOut, "close", "com/marrow/bridge/MarrowBridge", "onShutdown") == 0, "Minecraft.close hooked at @HEAD");
        check(indexOfInvoke(mcOut, "renderFrame", "com/marrow/bridge/MarrowBridge", "onHud")
            < indexOfInvoke(mcOut, "renderFrame", "com/mojang/blaze3d/systems/RenderSystem", "flipFrame"),
            "Minecraft.onHud injected before RenderSystem.flipFrame");

        // 3. Synthetic 26.1.2 GameRenderer & RenderTarget
        ClassDesc cdLr = ClassDesc.ofInternalName("net/minecraft/client/renderer/LevelRenderer");
        ClassDesc cdDt = ClassDesc.ofInternalName("net/minecraft/client/DeltaTracker");
        byte[] grOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/client/renderer/GameRenderer"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("resize", MethodTypeDesc.of(CD_void, CD_int, CD_int), ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("renderLevel", MethodTypeDesc.of(CD_void, cdDt), ClassFile.ACC_PUBLIC, b -> {
                b.aconst_null().invokevirtual(cdLr, "renderLevel", MTD_void);
                b.ldc("clearDepth26").invokestatic(cdSelf, "mark", mtdMark).return_();
            });
        });
        byte[] grOut = tr.transform(null, null, "net/minecraft/client/renderer/GameRenderer", null, null, grOrig);
        check(grOut != null && verifyWithDummyHierarchy(grOut), "GameRenderer transformed & verified");
        check(indexOfInvoke(grOut, "renderLevel", "com/marrow/bridge/MarrowBridge", "onWorldRenderInstanced")
            < indexOfInvoke(grOut, "renderLevel", "com/marrow/bridge/MarrowBridge", "onWorldPost"),
            "GameRenderer.onWorldRenderInstanced injected before onWorldPost");
        check(indexOfInvoke(grOut, "renderLevel", "com/marrow/bridge/MarrowBridge", "onWorldPost")
            < indexOfInvoke(grOut, "renderLevel", HostSelfTest.class.getName().replace('.', '/'), "mark"),
            "GameRenderer.onWorldPost injected before clearDepth");
        check(indexOfInvoke(grOut, "resize", "com/marrow/bridge/MarrowBridge", "onResize") >= 0, "GameRenderer.resize hooked");

        // 4. Synthetic vanilla 1.21.1 gex (LevelRenderer)
        ClassDesc cdMat = ClassDesc.ofInternalName("org/joml/Matrix4f");
        MethodTypeDesc mtdGex = MethodTypeDesc.of(CD_void, ClassDesc.ofInternalName("fgf"), CD_boolean,
            ClassDesc.ofInternalName("ffy"), ClassDesc.ofInternalName("ges"), ClassDesc.ofInternalName("gey"), cdMat, cdMat);
        byte[] gexOrig = cf.build(ClassDesc.ofInternalName("gex"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("a", mtdGex, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
        });
        byte[] gexOut = tr.transform(null, null, "gex", null, null, gexOrig);
        check(gexOut != null && verifyWithDummyHierarchy(gexOut), "gex transformed & verified");
        check(indexOfInvoke(gexOut, "a", "com/marrow/bridge/MarrowBridge", "onWorldRenderInstanced")
            < indexOfInvoke(gexOut, "a", "com/marrow/bridge/MarrowBridge", "onWorldPost"),
            "gex.a onWorldRenderInstanced before onWorldPost");

        // 5. Synthetic Window headless GLFW_VISIBLE injection
        ClassDesc cdGlfw = ClassDesc.of("org.lwjgl.glfw.GLFW");
        MethodTypeDesc mtdCreate = MethodTypeDesc.of(CD_long, CD_int, CD_int, ClassDesc.of("java.lang.CharSequence"), CD_long, CD_long);
        byte[] winOrig = cf.build(ClassDesc.ofInternalName("com/mojang/blaze3d/platform/Window"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("createGlfwWindow", MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, b -> {
                b.iconst_1().iconst_1().ldc("mc").lconst_0().lconst_0().invokestatic(cdGlfw, "glfwCreateWindow", mtdCreate).pop2().return_();
            });
        });
        byte[] winOut = tr.transform(null, null, "com/mojang/blaze3d/platform/Window", null, null, winOrig);
        check(winOut != null && verifyWithDummyHierarchy(winOut), "Window headless transformed & verified");
        check(indexOfInvoke(winOut, "createGlfwWindow", "org/lwjgl/glfw/GLFW", "glfwWindowHint")
            < indexOfInvoke(winOut, "createGlfwWindow", "org/lwjgl/glfw/GLFW", "glfwCreateWindow"),
            "glfwWindowHint injected before glfwCreateWindow");
        MarrowAgent.Transformer trWindowed = new MarrowAgent.Transformer(null, null, cacheDir, false);
        check(trWindowed.transform(null, null, "com/mojang/blaze3d/platform/Window", null, null, winOrig) == null,
            "Window untouched when headless=false");

        // 6. Removed third-party/legacy targets are untouched
        check(tr.transform(null, null, "net/minecraft/client/renderer/EntityRenderer", null, null, new byte[4]) == null, "EntityRenderer untouched");
        check(tr.transform(null, null, "net/minecraft/client/renderer/LevelRenderer", null, null, new byte[4]) == null, "LevelRenderer untouched");
        check(tr.transform(null, null, "ges", null, null, new byte[4]) == null, "ges untouched");
    }

    private static boolean verifyWithDummyHierarchy(byte[] bytes) {
        ClassHierarchyResolver chr = ClassHierarchyResolver.ofClassLoading(HostSelfTest.class.getClassLoader())
            .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(CD_Object));
        var errs = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr)).verify(bytes);
        if (!errs.isEmpty()) System.err.println("Verify errors: " + errs);
        return errs.isEmpty();
    }

    private static int indexOfInvoke(byte[] bytes, String method, String owner, String name) {
        ClassModel cm = ClassFile.of().parse(bytes);
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().stringValue().equals(method)) continue;
            int idx = 0;
            for (CodeElement e : mm.code().orElseThrow()) {
                if (e instanceof InvokeInstruction inv) {
                    if (owner.equals(inv.owner().asInternalName()) && name.equals(inv.name().stringValue())) return idx;
                    idx++;
                }
            }
        }
        return -1;
    }

    private static void testWave5AbiAndWireParity(Path buildDir) throws Exception {
        // Host flags, out flags, sections, hooks, events, cmds, queries
        eq(CHUNK_BUF_MAGIC, 0x4D43484B, "CHUNK_BUF_MAGIC");
        eq(HOST_FLAG_HEADLESS, 1, "HOST_FLAG_HEADLESS");
        eq(HOST_FLAG_AGENT, 2, "HOST_FLAG_AGENT");
        eq(HOST_FLAG_SPLASH_DONE, 4, "HOST_FLAG_SPLASH_DONE");
        eq(HOST_FLAG_SERVER, 8, "HOST_FLAG_SERVER");
        eq(HOST_FLAG_MACOS, 16, "HOST_FLAG_MACOS");
        eq(HOST_FLAG_CORE_GL, 32, "HOST_FLAG_CORE_GL");
        eq(HOST_FLAG_REDUCED_MOTION, 64, "HOST_FLAG_REDUCED_MOTION");
        eq(HOST_FLAG_HIGH_CONTRAST, 128, "HOST_FLAG_HIGH_CONTRAST");
        eq(OUT_BAKE_ICONS, 1 << 7, "OUT_BAKE_ICONS");
        eq(OUT_MOVEMENT_OVERRIDE, 1 << 8, "OUT_MOVEMENT_OVERRIDE");
        eq(OUT_BREAK_SPEED_OVERRIDE, 1 << 9, "OUT_BREAK_SPEED_OVERRIDE");
        eq(SECT_CONTENT_DEFS, 10, "SECT_CONTENT_DEFS");
        eq(SECT_WORLDGEN_DIMS, 15, "SECT_WORLDGEN_DIMS");
        eq(HOOK_WORLD_SHADOW, 1L << 15, "HOOK_WORLD_SHADOW");
        eq(HOOK_WORLD_TRANSLUCENT, 1L << 18, "HOOK_WORLD_TRANSLUCENT");
        eq(HOOK_REGISTER_CONTENT, 1L << 19, "HOOK_REGISTER_CONTENT");
        eq(HOOK_BLOCK_PLACE, 1L << 20, "HOOK_BLOCK_PLACE");
        eq(HOOK_BLOCK_BREAK, 1L << 21, "HOOK_BLOCK_BREAK");
        eq(HOOK_BLOCK_INTERACT, 1L << 22, "HOOK_BLOCK_INTERACT");
        eq(HOOK_CHUNK_LOAD, 1L << 23, "HOOK_CHUNK_LOAD");
        eq(HOOK_CHUNK_UNLOAD, 1L << 24, "HOOK_CHUNK_UNLOAD");
        eq(HOOK_WORLD_LOAD, 1L << 25, "HOOK_WORLD_LOAD");
        eq(HOOK_WORLD_SAVE, 1L << 26, "HOOK_WORLD_SAVE");
        eq(HOOK_WORLD_RENDER_INSTANCED, 1L << 27, "HOOK_WORLD_RENDER_INSTANCED");
        eq(HOOK_COMMAND_EXEC, 1L << 39, "HOOK_COMMAND_EXEC");
        eq(EV_CHUNK_UNLOAD, 10, "EV_CHUNK_UNLOAD");
        eq(EV_BLOCK_INTERACT, 11, "EV_BLOCK_INTERACT");
        eq(EV_LOOT_ROLL, 23, "EV_LOOT_ROLL");
        eq(CMD_BLOCK_BATCH, 8, "CMD_BLOCK_BATCH");
        eq(CMD_DIRTY_CHUNK, 13, "CMD_DIRTY_CHUNK");
        eq(CMD_BAKE_ICON, 14, "CMD_BAKE_ICON");
        eq(CMD_ADD_STAT, 23, "CMD_ADD_STAT");
        eq(QUERY_CLOT_SECTION, 7, "QUERY_CLOT_SECTION");
        eq(QUERY_ASSET_LIST, 9, "QUERY_ASSET_LIST");
        eq(QUERY_CMD_TREE, 12, "QUERY_CMD_TREE");
        eq(HF_ITEM_SHEET_TEX, 0x0A8, "HF_ITEM_SHEET_TEX");
        eq(HF_ITEM_SHEET_GEN, 0x0AC, "HF_ITEM_SHEET_GEN");
        eq(HF_LIGHTMAP_TEX_ID, 0x0B0, "HF_LIGHTMAP_TEX_ID");
        eq(HF_TERRAIN_ATLAS_TEX, 0x0B4, "HF_TERRAIN_ATLAS_TEX");
        eq(HF_MC_CONTAINER_RECT, 0x0B8, "HF_MC_CONTAINER_RECT");
        eq(HF_MAIN_CHUNK_BUF_ADDR, 0x0C8, "HF_MAIN_CHUNK_BUF_ADDR");
        eq(HF_BAKE_ICON_COUNT, 0x0D0, "HF_BAKE_ICON_COUNT");
        eq(HF_BAKE_ICON_CAP, 0x0D2, "HF_BAKE_ICON_CAP");
        eq(HF_CFG_GENERATION, 0x0D4, "HF_CFG_GENERATION");
        eq(HF_LOCAL_PLAYER_ENTITY, 0x1E0, "HF_LOCAL_PLAYER_ENTITY");
        eq(HF_TARGET_ENTITY_ID, 0x1E8, "HF_TARGET_ENTITY_ID");
        eq(HF_TARGET_BLOCK_FACE, 0x1F0, "HF_TARGET_BLOCK_FACE");
        eq(HF_KEY_MODS_MASK, 0x1F1, "HF_KEY_MODS_MASK");
        eq(HF_PERM_LEVEL, 0x1F2, "HF_PERM_LEVEL");
        eq(HF_OUT_MOVE_BLOCK, 0x388, "HF_OUT_MOVE_BLOCK");
        eq(HF_OUT_MOVE_GRAV_MULT, 0x3A4, "HF_OUT_MOVE_GRAV_MULT");
        eq(HF_OUT_BREAK_SPEED, 0x3B0, "HF_OUT_BREAK_SPEED");
        eq(HF_HELD_SLOT_FLAGS, 0x3B4, "HF_HELD_SLOT_FLAGS");
        eq(HF_HELD_STACK, 0x3B8, "HF_HELD_STACK");
        eq(HF_COMBAT_LOOT_MAILBOX, 0x540, "HF_COMBAT_LOOT_MAILBOX");
        eq(HF_COMBAT_LOOT_DROPS, 0x570, "HF_COMBAT_LOOT_DROPS");

        // Zero overlapping byte ranges across all new/core HostFrame slots
        long[][] ranges = {
            {0x000, 4}, {0x004, 4}, {0x008, 4}, {0x00C, 4}, {0x010, 8}, {0x018, 4}, {0x01C, 4},
            {0x020, 8}, {0x028, 8}, {0x030, 8}, {0x038, 4}, {0x03C, 4}, {0x040, 16}, {0x050, 8},
            {0x058, 16}, {0x068, 8}, {0x070, 8}, {0x078, 8},
            {0x080, 32}, {0x0A0, 4}, {0x0A4, 4}, {HF_ITEM_SHEET_TEX, 4}, {HF_ITEM_SHEET_GEN, 4},
            {HF_LIGHTMAP_TEX_ID, 4}, {HF_TERRAIN_ATLAS_TEX, 4}, {HF_MC_CONTAINER_RECT, 16},
            {HF_MAIN_CHUNK_BUF_ADDR, 8}, {HF_BAKE_ICON_COUNT, 2}, {HF_BAKE_ICON_CAP, 2}, {HF_CFG_GENERATION, 4},
            {0x100, 224}, {HF_LOCAL_PLAYER_ENTITY, 8}, {HF_TARGET_ENTITY_ID, 8},
            {HF_TARGET_BLOCK_FACE, 1}, {HF_KEY_MODS_MASK, 1}, {HF_PERM_LEVEL, 1},
            {0x200, 352}, {0x360, 40}, {HF_OUT_MOVE_BLOCK, 40}, {HF_OUT_BREAK_SPEED, 4},
            {HF_HELD_SLOT_FLAGS, 4}, {HF_HELD_STACK, 16},
            {0x400, 320}, {HF_COMBAT_LOOT_MAILBOX, 192}, {0x600, 1792}, {0xD00, 768}
        };
        boolean[] used = new boolean[(int) HOST_FRAME_BYTES];
        for (long[] r : ranges) {
            check(r[0] >= 0 && r[0] + r[1] <= HOST_FRAME_BYTES, "range in bounds: " + r[0]);
            for (int i = (int) r[0]; i < r[0] + r[1]; i++) {
                check(!used[i], "HostFrame overlap at 0x" + Integer.toHexString(i));
                used[i] = true;
            }
        }
        // Check BlockPos round-trip & dim encoding
        long bp = packBlockPos(-12345, -64, 987654);
        eq(unpackX(bp), -12345, "unpackX"); eq(unpackY(bp), -64, "unpackY"); eq(unpackZ(bp), 987654, "unpackZ");
        eq(encodeDimId("minecraft:overworld"), 0, "dim overworld");
        eq(encodeDimId("minecraft:the_nether"), -1, "dim nether");
        eq(encodeDimId("minecraft:the_end"), 1, "dim end");

        // Zero legacy loader names in HostAbi fields
        for (var f : HostAbi.class.getFields()) {
            String n = f.getName();
            check(!n.contains("SODIUM") && !n.contains("IRIS") && !n.contains("FORGE") && !n.contains("FABRIC"), "no legacy field: " + n);
        }

        // Cross-check against marrow/wire/lib.blood if present
        Path wire = buildDir.getParent().getParent().resolve("wire").resolve("lib.blood");
        if (Files.isRegularFile(wire)) {
            Map<String, Long> wireVals = new HashMap<>();
            for (String line : Files.readAllLines(wire)) {
                if (!line.startsWith("pub const ")) continue;
                int eqIdx = line.indexOf('=');
                if (eqIdx < 0) continue;
                String name = line.substring(10, line.indexOf(':')).trim();
                String rhs = line.substring(eqIdx + 1).trim();
                Long v = parseBloodConst(rhs);
                if (v != null) wireVals.put(name, v);
            }
            int matched = 0;
            for (var f : HostAbi.class.getFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                Long wv = wireVals.get(f.getName());
                if (wv == null) continue;
                if (f.getType() == int.class) { eq(Integer.toUnsignedLong(f.getInt(null)), wv, "wire parity " + f.getName()); matched++; }
                else if (f.getType() == long.class) { eq(f.getLong(null), wv, "wire parity " + f.getName()); matched++; }
            }
            check(matched >= 140, "wire parity checked >= 140 constants (got " + matched + ")");
        }
    }

    private static Long parseBloodConst(String s) {
        s = s.replaceAll("u(8|16|32|64)|i(8|16|32|64)", "").replace("_", "").trim();
        try {
            if (s.contains("<<")) {
                String[] p = s.split("<<");
                return Long.decode(p[0].trim()) << Long.decode(p[1].trim());
            }
            return Long.decode(s);
        } catch (NumberFormatException ignored) { return null; }
    }

    private static void testClotContentReader() {
        check(ClotContentReader.parse(null).isEmpty(), "null MCNT -> EMPTY");
        check(ClotContentReader.parse(new byte[0]).isEmpty(), "empty MCNT -> EMPTY");
        byte[] blob = buildSyntheticMcnt();
        var pack = ClotContentReader.parse(blob);
        eq(pack.blocks().length, 2, "MCNT 2 blocks");
        eq(pack.items().length, 2, "MCNT 2 items");
        eq(pack.entities().length, 1, "MCNT 1 entity");
        check("mekanism:enrichment_chamber".equals(pack.blocks()[0].id()), "block 0 id");
        check(Math.abs(pack.blocks()[0].hardness() - 3.5f) < 1e-5f, "block 0 hardness");
        eq(pack.blocks()[0].lightLevel(), 12, "block 0 light");
        check("mekanism:osmium_ore".equals(pack.blocks()[1].id()), "block 1 id");
        check("mekanism:enrichment_chamber".equals(pack.items()[0].id()), "item 0 deduplicated pool id");
        eq(pack.items()[0].category(), ClotContentReader.ITEM_CAT_BLOCK, "item 0 block item");
        check("enderio:conduit_probe".equals(pack.items()[1].id()), "item 1 id");
        eq(pack.items()[1].maxStack(), 1, "item 1 maxStack");
        check("mekanism:robit".equals(pack.entities()[0].id()), "entity 0 id");
        check(Math.abs(pack.entities()[0].maxHp() - 20.0f) < 1e-5f, "entity 0 maxHp");
        check(pack.namespaces().equals(Set.of("mekanism", "enderio")), "namespaces: " + pack.namespaces());

        expectBadMcnt(Arrays.copyOf(blob, 3), "truncated 3B");
        expectBadMcnt(Arrays.copyOf(blob, 100), "truncated 100B");
        byte[] badMagic = blob.clone(); badMagic[0] ^= 1; expectBadMcnt(badMagic, "bad magic");
        byte[] badVer = blob.clone(); badVer[4] = 2; expectBadMcnt(badVer, "bad version");
        byte[] badTbl = blob.clone(); badTbl[12] = 15; expectBadMcnt(badTbl, "bad table count");
        byte[] badStride = blob.clone(); badStride[64 + 8] = 99; expectBadMcnt(badStride, "bad stride");
        byte[] badPool = blob.clone(); badPool[28] = (byte) 0xFF; badPool[29] = (byte) 0xFF; expectBadMcnt(badPool, "pool oob");
    }

    private static void expectBadMcnt(byte[] b, String label) {
        try { ClotContentReader.parse(b); throw new AssertionError("expected rejection: " + label); }
        catch (IllegalArgumentException ok) { passed++; }
    }

    private static byte[] buildSyntheticMcnt() {
        String[] strs = { "enderio:conduit_probe", "mekanism:enrichment_chamber", "mekanism:osmium_ore", "mekanism:robit" };
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sOff = new int[strs.length], sLen = new int[strs.length];
        for (int i = 0; i < strs.length; i++) {
            sOff[i] = pool.size();
            byte[] u = strs[i].getBytes(java.nio.charset.StandardCharsets.UTF_8);
            pool.writeBytes(u); sLen[i] = u.length;
        }
        int blkOff = 320, itmOff = blkOff + 2 * 48, entOff = itmOff + 2 * 88, poolOff = entOff + 56;
        int total = poolOff + pool.size();
        var bb = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ClotContentReader.MAGIC).putInt(4, 1).putInt(8, 1).putInt(12, 16)
          .putLong(16, total).putInt(24, poolOff).putInt(28, pool.size());
        for (int t = 0; t < 16; t++) {
            int d = 64 + t * 16;
            bb.putInt(d + 8, ClotContentReader.EXPECTED_STRIDES[t]);
        }
        bb.putInt(64, blkOff).putInt(68, 2);
        bb.putInt(64 + 16, itmOff).putInt(64 + 20, 2);
        bb.putInt(64 + 64, entOff).putInt(64 + 68, 1);
        bb.putLong(blkOff, xxh64(strs[1])).putInt(blkOff + 8, sOff[1]).putInt(blkOff + 12, sLen[1])
          .putFloat(blkOff + 16, 3.5f).putFloat(blkOff + 20, 6.0f).put(blkOff + 24, (byte) 12)
          .putInt(blkOff + 32, ClotContentReader.BLK_OPAQUE | ClotContentReader.BLK_REQUIRES_TOOL);
        bb.putLong(blkOff + 48, xxh64(strs[2])).putInt(blkOff + 56, sOff[2]).putInt(blkOff + 60, sLen[2])
          .putFloat(blkOff + 64, 3.0f).putFloat(blkOff + 68, 3.0f);
        bb.putLong(itmOff, xxh64(strs[1])).putInt(itmOff + 8, sOff[1]).putInt(itmOff + 12, sLen[1])
          .putShort(itmOff + 16, (short) 64).put(itmOff + 25, (byte) ClotContentReader.ITEM_CAT_BLOCK);
        bb.putLong(itmOff + 88, xxh64(strs[0])).putInt(itmOff + 96, sOff[0]).putInt(itmOff + 100, sLen[0])
          .putShort(itmOff + 104, (short) 1).putInt(itmOff + 148, ClotContentReader.ITEM_FIREPROOF);
        bb.putLong(entOff, xxh64(strs[3])).putInt(entOff + 8, sOff[3]).putInt(entOff + 12, sLen[3])
          .putFloat(entOff + 16, 0.5f).putFloat(entOff + 20, 0.5f).putFloat(entOff + 28, 20.0f);
        System.arraycopy(pool.toByteArray(), 0, bb.array(), poolOff, pool.size());
        return bb.array();
    }

    private static void testVirtualPack() {
        Map<Long, byte[]> store = new HashMap<>();
        byte[] tex = { 1, 2, 3, 4 }, rec = "{}".getBytes(), leg = { 9, 8 };
        store.put(xxh64("assets/mek/textures/a.png"), tex);
        store.put(xxh64("data/mek/recipes/b.json"), rec);
        store.put(xxh64("eio:textures/c.png"), leg);
        byte[] idx = "assets/mek/textures/a.png\0data/mek/recipes/b.json\0eio:textures/c.png".getBytes();
        VirtualPack vp = new VirtualPack(store::get, () -> idx, () -> Set.of("rs"));
        check(Arrays.equals(vp.getAssetBytes(false, "mek", "textures/a.png"), tex), "vp client asset");
        check(Arrays.equals(vp.getAssetBytes(true, "mek", "recipes/b.json"), rec), "vp server data");
        check(Arrays.equals(vp.getAssetBytes(false, "eio", "textures/c.png"), leg), "vp ns:path fallback");
        check(vp.getAssetBytes(false, "mek", "missing.png") == null, "vp missing");
        check(vp.getRootBytes(new String[] { "pack.mcmeta" }) != null, "vp synthesized pack.mcmeta");
        check(vp.namespaces(false).containsAll(Set.of("mek", "eio", "rs")), "vp client namespaces");
        check(vp.namespaces(true).containsAll(Set.of("mek", "rs")), "vp server namespaces");
        check(vp.listPaths(false, "mek", "textures").equals(List.of("textures/a.png")), "vp listPaths");
        check(vp.listPaths(false, "eio", "textures").equals(List.of("textures/c.png")), "vp listPaths ns:path");
    }

    private static void testContentBridgeCommandsAndEvents(Path tmp) {
        NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
        eq(Short.toUnsignedInt(rt.frame.get(SHORT_LE, HF_BAKE_ICON_CAP)), BAKE_ICON_CAP, "HF_BAKE_ICON_CAP == 256");
        ContentBridge cb = new ContentBridge(rt);
        cb.handleCommand(CMD_EXEC, 0, "/time set day".getBytes(), null, null, false, 0L);
        check("time set day".equals(cb.lastExecCmd), "CMD_EXEC strips slash");
        cb.handleCommand(CMD_CHAT, 0, "hello".getBytes(), null, null, false, 0L);
        check("hello".equals(cb.lastChatMsg), "CMD_CHAT recorded");
        byte[] dirty = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(32).putInt(64).putInt(-16).array();
        cb.handleCommand(CMD_DIRTY_CHUNK, 0, dirty, null, null, false, 0L);
        eq(cb.dirtyChunkCount, 1, "CMD_DIRTY_CHUNK");
        byte[] tp = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN).putDouble(10.5).putDouble(64.0).putDouble(-20.25).array();
        cb.handleCommand(CMD_TELEPORT, 0, tp, null, null, false, 0L);
        check(cb.lastTpX == 10.5 && cb.lastTpZ == -20.25, "CMD_TELEPORT");
        byte[] snd = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(xxh64("mek:hum")).putLong(77L).putFloat(1).putFloat(2).putFloat(3).putShort((short) 256).putShort((short) 256).array();
        cb.handleCommand(CMD_SOUND, SOUND_LOOP, snd, null, null, false, 0L);
        eq(cb.activeVoiceCount(), 1, "CMD_SOUND loop tracked");
        cb.handleCommand(CMD_SOUND, SOUND_STOP, snd, null, null, false, 0L);
        eq(cb.activeVoiceCount(), 0, "CMD_SOUND stop removes voice");
        for (int i = 1; i <= 70; i++) {
            java.nio.ByteBuffer.wrap(snd).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(8, i);
            cb.handleCommand(CMD_SOUND, SOUND_LOOP, snd, null, null, false, 0L);
        }
        eq(cb.activeVoiceCount(), 64, "CMD_SOUND bounded to 64 voices");
        cb.stopAllVoices();
        eq(cb.activeVoiceCount(), 0, "stopAllVoices clears");
        check(!cb.enqueueBakeIcon(new byte[4]), "short bake rejected");
        byte[] badCell = new byte[8]; badCell[1] = 1; // 256
        check(!cb.enqueueBakeIcon(badCell), "cell >= 256 rejected");
        byte[] bake = java.nio.ByteBuffer.allocate(8 + 14).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort((short) 3).put((byte) 0).put((byte) 0).putInt(0).put("minecraft:iron".getBytes()).array();
        rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_BAKE_ICONS);
        cb.handleCommand(CMD_BAKE_ICON, 0, bake, null, null, false, 0L);
        eq(cb.pendingBakeCount(), 1, "bake queued");
        eq(cb.flushIconBakes(null, null, false), 1, "flushIconBakes ran");
        eq(Short.toUnsignedInt(rt.frame.get(SHORT_LE, HF_BAKE_ICON_COUNT)), 1, "HF_BAKE_ICON_COUNT == 1");
        eq(rt.frame.get(INT_LE, HF_ITEM_SHEET_GEN), 1, "HF_ITEM_SHEET_GEN == 1");
        eq(rt.frame.get(INT_LE, OFF_OUT_FLAGS) & OUT_BAKE_ICONS, 0, "OUT_BAKE_ICONS cleared");

        // AdapterRegistry block/chunk/command event encoding + 1.21.1 BLK-013 camera extraction
        AdapterRegistry ar = new AdapterRegistry(rt);
        ar.onChunkEvent(EV_CHUNK_LOAD, null, new Object() { public int x() { return -3; } public int z() { return 7; } }, MC_26_1_2);
        eq(rt.eventRing.get(SHORT_LE, RING_DATA_OFF), EV_CHUNK_LOAD, "EV_CHUNK_LOAD encoded");
        eq(rt.eventRing.get(INT_LE, RING_DATA_OFF + 4), -3, "chunk x");
        eq(rt.eventRing.get(INT_LE, RING_DATA_OFF + 8), 7, "chunk z");
        ar.onCommandExec(null, "seed", MC_26_1_2);
        eq(rt.frame.get(INT_LE, OFF_STATUS_LEN), 4, "command copied to status scratch");

        // BLK-013: 1.21.1 camera extraction (ges.l -> ffy.b -> exc.{c,d,e}, ffy.e=yaw, ffy.d=pitch)
        ar.onInit(new FakeMc121(), MC_1_21_1);
        ar.onFrameBegin(null);
        // Set initialized reflectively to exercise onWorldPost camera read without a DLL
        try {
            var f = NativeRuntime.class.getDeclaredField("initialized"); f.setAccessible(true); f.setBoolean(rt, true);
        } catch (Throwable ignored) {}
        ar.onWorldPost(null, null, null, MC_1_21_1);
        check(rt.frame.get(DOUBLE_LE, OFF_CAM_POS) == 123.5, "1.21.1 cam x");
        check(rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 8) == 71.25, "1.21.1 cam y");
        check(rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 16) == -45.75, "1.21.1 cam z");
        check(rt.frame.get(FLOAT_LE, OFF_CAM_YAW) == -90.5f, "1.21.1 cam yaw (ffy.e)");
        check(rt.frame.get(FLOAT_LE, OFF_CAM_PITCH) == 15.25f, "1.21.1 cam pitch (ffy.d)");
        eq(rt.frame.get(INT_LE, OFF_PLAYER_BLOCK_POS), 123, "1.21.1 player block x");
        eq(rt.frame.get(INT_LE, OFF_PLAYER_BLOCK_POS + 4), 71, "1.21.1 player block y");
        eq(rt.frame.get(INT_LE, OFF_PLAYER_BLOCK_POS + 8), -46, "1.21.1 player block z");
    }

    public static final class FakeVec3 { public final double c = 123.5, d = 71.25, e = -45.75; }
    public static final class FakeCam { public FakeVec3 b() { return new FakeVec3(); } public float d() { return 15.25f; } public float e() { return -90.5f; } }
    public static final class FakeGr { public FakeCam l() { return new FakeCam(); } }
    public static final class FakeMc121 { public final Object r = new Object(); public final FakeGr j = new FakeGr(); }

    private static void testGeneratedProxiesAndNewHooks() throws Exception {
        for (boolean is121 : new boolean[] { false, true }) {
            check(verifyWithDummyHierarchy(ContentBridge.generateProxyBlock(is121)), "MarrowProxyBlock verified " + is121);
            check(verifyWithDummyHierarchy(ContentBridge.generateProxyItem(is121)), "MarrowProxyItem verified " + is121);
            check(verifyWithDummyHierarchy(ContentBridge.generateProxyBlockItem(is121)), "MarrowProxyBlockItem verified " + is121);
            byte[] cs = AdapterRegistry.generateCursorScreen(is121);
            check(verifyWithDummyHierarchy(cs), "MarrowCursorScreen verified " + is121);
            ClassModel cm = ClassFile.of().parse(cs);
            String bgName = is121 ? "b" : "extractBackground", blurName = is121 ? "a" : "extractBlurredBackground";
            check(cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals(bgName)), "CursorScreen has " + bgName);
            check(cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals(blurName)), "CursorScreen has " + blurName);
        }

        // New fast gates on MarrowBridge
        int[] hits = { 0 };
        MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
            @Override public int onHook(long b) { return 0; }
            @Override public void onInit(Object mc, int t) {}
            @Override public void onTick(Object mc, int t) {}
            @Override public void onShutdown(Object mc) {}
            @Override public void onResize(Object t, int w, int h) {}
            @Override public void onFrameBegin(Object mc) {}
            @Override public void onFrameEnd(Object mc) {}
            @Override public void onWorldPost(Object t, Object mv, Object p, int tag) {}
            @Override public void onHud(Object t, float pt, int tag) {}
            @Override public void onServerTick(Object s) {}
            @Override public void onPlayerJoin(Object p) {}
            @Override public void onPlayerLeave(Object p) {}
            @Override public void onNetC2S(Object p) {}
            @Override public int onBlockEvent(int k, Object a, Object b, Object c, Object d, int t) { hits[0]++; return OUT_CANCEL_EVENT; }
            @Override public void onChunkEvent(int k, Object l, Object cp, int t) { hits[0]++; }
            @Override public void onWorldEvent(int k, Object s, int t) { hits[0]++; }
            @Override public void onWorldRenderInstanced(Object t, Object mv, Object p, int tag) { hits[0]++; }
            @Override public void onScreenOverlay(Object s, Object g, int x, int y, float pt, int t) { hits[0]++; }
            @Override public void onCommandExec(Object s, String c, int t) { hits[0]++; }
            @Override public void onRegisterContent(int t) { hits[0]++; }
            @Override public Object[] wrapPackSources(Object[] src, int t) {
                Object[] o = (Object[]) java.lang.reflect.Array.newInstance(src.getClass().getComponentType(), src.length + 1);
                System.arraycopy(src, 0, o, 0, src.length); return o;
            }
        };
        MarrowBridge.activeHooksMask = 0L;
        eq(MarrowBridge.onBlockEvent(EV_BLOCK_BREAK, null, null, null, null, MC_26_1_2), 0, "block break gated");
        MarrowBridge.onChunkEvent(EV_CHUNK_LOAD, null, null, MC_26_1_2);
        MarrowBridge.onWorldEvent(25, null, MC_26_1_2);
        MarrowBridge.onWorldRenderInstanced(null, null, null, MC_26_1_2);
        MarrowBridge.onScreenOverlay(null, null, 0, 0, 0f, MC_26_1_2);
        MarrowBridge.onCommandExec(null, "hi", MC_26_1_2);
        eq(hits[0], 0, "all new gated hooks skipped at mask=0");
        MarrowBridge.onRegisterContent(MC_26_1_2);
        eq(hits[0], 1, "onRegisterContent runs even at mask=0");
        MarrowBridge.activeHooksMask = HOOK_BLOCK_BREAK | HOOK_CHUNK_UNLOAD | HOOK_WORLD_SAVE | HOOK_WORLD_RENDER_INSTANCED | HOOK_HUD_2D | HOOK_COMMAND_EXEC;
        eq(MarrowBridge.onBlockEvent(EV_BLOCK_BREAK, null, null, null, null, MC_26_1_2), OUT_CANCEL_EVENT, "block break fires");
        MarrowBridge.onChunkEvent(EV_CHUNK_UNLOAD, null, null, MC_26_1_2);
        MarrowBridge.onWorldEvent(26, null, MC_26_1_2);
        MarrowBridge.onWorldRenderInstanced(null, null, null, MC_26_1_2);
        MarrowBridge.onScreenOverlay(null, null, 0, 0, 0f, MC_26_1_2);
        MarrowBridge.onCommandExec(null, "hi", MC_26_1_2);
        eq(hits[0], 7, "all enabled new hooks fired");

        // Synthetic PackRepository.<init> wrapPackSources execution
        MarrowAgent.Transformer tr = new MarrowAgent.Transformer(null, null, null, false);
        ClassFile cf = ClassFile.of();
        ClassDesc cdSrc = ClassDesc.ofInternalName("net/minecraft/server/packs/repository/RepositorySource");
        ClassDesc cdRepo = ClassDesc.ofInternalName("net/minecraft/server/packs/repository/PackRepository");
        byte[] srcIf = cf.build(cdSrc, cb -> cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT));
        byte[] repoOrig = cf.build(cdRepo, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withField("n", CD_int, ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MethodTypeDesc.of(CD_void, cdSrc.arrayType()), ClassFile.ACC_PUBLIC, b ->
                b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).aload(0).aload(1).arraylength().putfield(cdRepo, "n", CD_int).return_());
        });
        byte[] repoOut = tr.transform(null, null, "net/minecraft/server/packs/repository/PackRepository", null, null, repoOrig);
        check(repoOut != null && verifyWithDummyHierarchy(repoOut), "PackRepository transformed & verified");
        var cl = new ClassLoader(HostSelfTest.class.getClassLoader()) { Class<?> def(String n, byte[] b) { return defineClass(n, b, 0, b.length); } };
        Class<?> cSrc = cl.def("net.minecraft.server.packs.repository.RepositorySource", srcIf);
        Class<?> cRepo = cl.def("net.minecraft.server.packs.repository.PackRepository", repoOut);
        Object arr = java.lang.reflect.Array.newInstance(cSrc, 1);
        Object inst = cRepo.getConstructor(arr.getClass()).newInstance(arr);
        eq(cRepo.getField("n").getInt(inst), 2, "PackRepository received wrapped source array");

        // Synthetic BuiltInRegistries.freeze & lt.c & destroyBlock veto
        byte[] birOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/core/registries/BuiltInRegistries"), cb ->
            cb.withMethodBody("freeze", MTD_void, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, CodeBuilder::return_));
        byte[] birOut = tr.transform(null, null, "net/minecraft/core/registries/BuiltInRegistries", null, null, birOrig);
        check(birOut != null && indexOfInvoke(birOut, "freeze", "com/marrow/bridge/MarrowBridge", "onRegisterContent") == 0, "BuiltInRegistries.freeze hooked");
        byte[] ltOrig = cf.build(ClassDesc.ofInternalName("lt"), cb ->
            cb.withMethodBody("c", MTD_void, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, CodeBuilder::return_));
        byte[] ltOut = tr.transform(null, null, "lt", null, null, ltOrig);
        check(ltOut != null && indexOfInvoke(ltOut, "c", "com/marrow/bridge/MarrowBridge", "onRegisterContent") == 0, "lt.c hooked");
        ClassDesc cdBp = ClassDesc.ofInternalName("net/minecraft/core/BlockPos");
        byte[] gmOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/server/level/ServerPlayerGameMode"), cb ->
            cb.withMethodBody("destroyBlock", MethodTypeDesc.of(CD_boolean, cdBp), ClassFile.ACC_PUBLIC, b -> b.iconst_1().ireturn()));
        byte[] gmOut = tr.transform(null, null, "net/minecraft/server/level/ServerPlayerGameMode", null, null, gmOrig);
        check(gmOut != null && verifyWithDummyHierarchy(gmOut) && indexOfInvoke(gmOut, "destroyBlock", "com/marrow/bridge/MarrowBridge", "onBlockEvent") == 0, "destroyBlock veto verified");

        // Real PrismLauncher JAR read-only verification if installed
        MarrowAgent.Transformer trHeadless = new MarrowAgent.Transformer(null, null, null, true);
        verifyRealJar(trHeadless, Path.of("C:\\Users\\Lukem\\AppData\\Roaming\\PrismLauncher\\libraries\\com\\mojang\\minecraft\\26.1.2\\minecraft-26.1.2-client.jar"),
            new String[] { "com/mojang/blaze3d/platform/Window", "net/minecraft/client/Minecraft", "net/minecraft/client/renderer/GameRenderer", "com/mojang/blaze3d/pipeline/RenderTarget",
                "net/minecraft/core/registries/BuiltInRegistries", "net/minecraft/server/packs/repository/PackRepository",
                "net/minecraft/server/MinecraftServer", "net/minecraft/server/level/ServerLevel", "net/minecraft/client/multiplayer/ClientLevel",
                "net/minecraft/server/level/ServerPlayerGameMode", "net/minecraft/world/item/BlockItem", "net/minecraft/commands/Commands",
                "net/minecraft/client/gui/screens/Screen", "net/minecraft/server/players/PlayerList", "net/minecraft/server/network/ServerCommonPacketListenerImpl" });
        verifyRealJar(trHeadless, Path.of("C:\\Users\\Lukem\\AppData\\Roaming\\PrismLauncher\\libraries\\com\\mojang\\minecraft\\1.21.1\\minecraft-1.21.1-client.jar"),
            new String[] { "fam", "fgo", "ezv", "gex", "lt", "atp", "aqu", "fzf", "aqw", "cso", "eu", "fod", "net/minecraft/server/MinecraftServer" });
    }

    private static void verifyRealJar(MarrowAgent.Transformer tr, Path jar, String[] targets) throws Exception {
        if (!Files.isRegularFile(jar)) return;
        try (JarFile jf = new JarFile(jar.toFile())) {
            for (String t : targets) {
                JarEntry je = jf.getJarEntry(t + ".class");
                check(je != null, jar.getFileName() + " contains " + t);
                byte[] orig = jf.getInputStream(je).readAllBytes();
                byte[] out = tr.transform(null, null, t, null, null, orig);
                check(out != null, jar.getFileName() + " transformed " + t);
                check(ClassFile.of().parse(out) != null, jar.getFileName() + " parsed " + t);
            }
        }
    }
    private static void testRealDllFfmCriticalFalse() throws Throwable {
        String os = System.getProperty("os.name", "").toLowerCase();
        String lib = os.contains("win") ? "kernel32.dll" : os.contains("mac") ? "/usr/lib/libSystem.B.dylib" : "libc.so.6";
        String sym = os.contains("win") ? "GetCurrentProcessId" : "getpid";
        SymbolLookup lookup = SymbolLookup.libraryLookup(lib, Arena.global());
        MethodHandle fn = Linker.nativeLinker().downcallHandle(
            lookup.findOrThrow(sym), FunctionDescriptor.of(JAVA_INT), Linker.Option.critical(false));
        int pid = (int) fn.invokeExact();
        eq(pid, ProcessHandle.current().pid(), lib + "!" + sym + " via critical(false)");
    }
}
