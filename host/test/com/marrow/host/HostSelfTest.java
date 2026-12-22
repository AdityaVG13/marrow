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
        Path buildDir = Path.of(args.length > 0 ? args[0] : "host/build").toAbsolutePath();
        Path tmp = Files.createTempDirectory("marrow-host-test-");
        try {
            testBridgeJarConstraints(buildDir.resolve("marrow-bridge.jar"));
            testAgentJarManifest(buildDir.resolve("marrow-agent.jar"));
            testHostFrameOffsets();
            testWave5AbiAndWireParity(buildDir);
            testXxh64();
            testNativeRuntimeNoDllAndRings(tmp);
            testSplitAndMountClots(tmp);
            testClotContentReader();
            testMshpAndFogHooks(tmp);
            testVirtualPack();
            testContentBridgeCommandsAndEvents(tmp);
            testStorageAndVirtualPackProxies(tmp);
            testWave8HostVerbsAndVirtualInput(tmp);
            testFastGate();
            testBytecodeTransformsAndCache(tmp);
            testGeneratedProxiesAndNewHooks();
            testRealDllFfmCriticalFalse();
            testHostBlockAudit(tmp);
            testMcAssetStreaming(tmp);
            testPlayableInvAndInteract(tmp);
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
        check(rt.playerInv.byteSize() == 1008L && rt.playerInv.address() != 0L && (rt.playerInv.address() & 127L) == 0L, "PlayerInv 1008B 128B aligned");
        eq(rt.frame.get(INT_LE, OFF_MAGIC), MAGIC, "frame magic written");
        eq(rt.frame.get(INT_LE, OFF_ABI_VERSION), ABI_VERSION, "frame abi_version written");
        eq(rt.frame.get(LONG_LE, OFF_EVENT_RING_ADDR), rt.eventRing.address(), "event_ring_addr written");
        eq(rt.frame.get(LONG_LE, OFF_CMD_RING_ADDR), rt.cmdRing.address(), "cmd_ring_addr written");
        eq(rt.frame.get(LONG_LE, OFF_PACKET_ARENA_ADDR), rt.packetArena.address(), "packet_arena_addr written");
        eq(rt.frame.get(LONG_LE, OFF_PLAYER_INV_ADDR), rt.playerInv.address(), "player_inv_addr written");
        eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 0, "player_inv_gen starts 0");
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
        eq(HF_OUT_FOG_RGBA, 0x3C8, "HF_OUT_FOG_RGBA");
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
            {HF_HELD_ITEM_HASH, 8}, {HF_HELD_ITEM_COUNT, 4}, {HF_CLICKED_FACE, 4}, {HF_PLAYER_INV_ADDR, 8}, {HF_PLAYER_INV_GEN, 4}, {HF_INTERACT_FLAGS, 4},
            {0x100, 224}, {HF_LOCAL_PLAYER_ENTITY, 8}, {HF_TARGET_ENTITY_ID, 8},
            {HF_TARGET_BLOCK_FACE, 1}, {HF_KEY_MODS_MASK, 1}, {HF_PERM_LEVEL, 1},
            {0x200, 352}, {0x360, 40}, {HF_OUT_MOVE_BLOCK, 40}, {HF_OUT_BREAK_SPEED, 4},
            {HF_HELD_SLOT_FLAGS, 4}, {HF_HELD_STACK, 16}, {HF_OUT_FOG_RGBA, 4},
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

        // Cross-check against packages/core/wire/lib.blood
        Path wire = buildDir.getParent().getParent().resolve("packages").resolve("core").resolve("wire").resolve("lib.blood");
        check(Files.isRegularFile(wire), "wire/lib.blood exists at " + wire);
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
            check(matched >= 158, "wire parity checked >= 158 constants (got " + matched + ")");
            Object[][] playable = {
                {"HF_HELD_ITEM_HASH", OFF_HELD_ITEM_HASH, 0x0D8L}, {"HF_HELD_ITEM_COUNT", OFF_HELD_ITEM_COUNT, 0x0E0L},
                {"HF_CLICKED_FACE", OFF_CLICKED_FACE, 0x0E4L}, {"HF_PLAYER_INV_ADDR", OFF_PLAYER_INV_ADDR, 0x0E8L},
                {"HF_PLAYER_INV_GEN", OFF_PLAYER_INV_GEN, 0x0F0L}, {"HF_INTERACT_FLAGS", OFF_INTERACT_FLAGS, 0x0F4L},
                {"OUT_CANCEL_INTERACT", (long) OUT_CANCEL_INTERACT, 1L << 11},
                {"CMD_SET_PLAYER_SLOT", (long) CMD_SET_PLAYER_SLOT, 26L}, {"CMD_SET_CARRIED", (long) CMD_SET_CARRIED, 27L},
                {"CMD_CONSUME_HELD", (long) CMD_CONSUME_HELD, 28L}, {"CMD_DROP_ITEM", (long) CMD_DROP_ITEM, 29L},
                {"CMD_SPAWN_WORLD_ITEM", (long) CMD_SPAWN_WORLD_ITEM, 30L}, {"CMD_MARK_SECTION_DIRTY", (long) CMD_MARK_SECTION_DIRTY, 31L},
                {"HOOK_VESSEL_TERRAIN_REBUILD", HOOK_VESSEL_TERRAIN_REBUILD, 1L << 40}, {"HOOK_VESSEL_TERRAIN_DRAW", HOOK_VESSEL_TERRAIN_DRAW, 1L << 41},
                {"HOOK_VESSEL_ENTITY_CULL", HOOK_VESSEL_ENTITY_CULL, 1L << 42}, {"HOOK_VESSEL_HUD_CACHE", HOOK_VESSEL_HUD_CACHE, 1L << 43},
                {"HOOK_VESSEL_STATE_DEDUP", HOOK_VESSEL_STATE_DEDUP, 1L << 44}
            };
            eq(playable.length, 18, "all 18 playable+Vessel constants listed");
            for (Object[] row : playable) {
                String nm = (String) row[0]; long hv = (Long) row[1], exp = (Long) row[2];
                eq(hv, exp, "HostAbi." + nm);
                Long wv = wireVals.get(nm); check(wv != null && wv == exp, "wire/lib.blood." + nm);
            }
            eq(PLAYER_INV_SLOTS, 42, "PLAYER_INV_SLOTS"); eq(PLAYER_INV_STRIDE, 24L, "PLAYER_INV_STRIDE"); eq(PLAYER_INV_BYTES, 1008L, "PLAYER_INV_BYTES");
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
        eq(pack.blocks()[0].renderLayer(), ClotContentReader.RENDER_CUTOUT, "block 0 renderLayer cutout");
        check("mekanism:osmium_ore".equals(pack.blocks()[1].id()), "block 1 id");
        eq(pack.blocks()[1].renderLayer(), ClotContentReader.RENDER_TRANSLUCENT, "block 1 renderLayer translucent");
        check("mekanism:enrichment_chamber".equals(pack.items()[0].id()), "item 0 deduplicated pool id");
        eq(pack.items()[0].category(), ClotContentReader.ITEM_CAT_BLOCK, "item 0 block item");
        check("enderio:conduit_probe".equals(pack.items()[1].id()), "item 1 id");
        eq(pack.items()[1].maxStack(), 1, "item 1 maxStack");
        eq(pack.items()[1].durability(), 256, "item 1 durability");
        eq(pack.items()[1].rarity(), ClotContentReader.RARITY_RARE, "item 1 rarity");
        eq(pack.items()[1].flags(), ClotContentReader.ITEM_FIREPROOF, "item 1 fireproof");
        eq(pack.items()[0].armorSlot(), ClotContentReader.ARMOR_NONE, "item 0 armorSlot none");
        eq(pack.items()[1].armorSlot(), ClotContentReader.ARMOR_NONE, "item 1 armorSlot none");
        eq(ClotContentReader.ITEM_CAT_ARMOR, 3, "ITEM_CAT_ARMOR");
        eq(ClotContentReader.ARMOR_NONE, 0, "ARMOR_NONE"); eq(ClotContentReader.ARMOR_HEAD, 1, "ARMOR_HEAD");
        eq(ClotContentReader.ARMOR_CHEST, 2, "ARMOR_CHEST"); eq(ClotContentReader.ARMOR_LEGS, 3, "ARMOR_LEGS"); eq(ClotContentReader.ARMOR_FEET, 4, "ARMOR_FEET");
        var armorPack = ClotContentReader.parse(buildContentMcnt(new String[0], new int[0], new int[0], new int[0], new int[0],
            new String[] { "ember:ember_helmet", "ember:ember_chestplate", "ember:ember_leggings", "ember:ember_boots" },
            new int[] { 1, 1, 1, 1 }, new int[] { 165, 240, 225, 195 }, new int[] { 0, 0, 0, 0 },
            new int[] { ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR },
            new int[] { 0, 0, 0, 0 },
            new int[] { ClotContentReader.ARMOR_HEAD, ClotContentReader.ARMOR_CHEST, ClotContentReader.ARMOR_LEGS, ClotContentReader.ARMOR_FEET }));
        for (int s = 0; s < 4; s++) eq(armorPack.items()[s].armorSlot(), s + 1, "armorSlot " + (s + 1));
        String[][] assetCases = {
            { "ember:ember_helmet", "ember" }, { "ember:ember_chestplate", "ember" }, { "ember:ember_leggings", "ember" }, { "ember:ember_boots", "ember" },
            { "enderio:dark_steel_chestplate", "dark_steel" }, { "mekanism:jetpack", "jetpack" }, { "ember:crown", "crown" },
            { "ember:helmet", "helmet" }, { "ember:_helmet", "_helmet" }, { "custom_boots", "custom" },
            { "ember:a_helmet_boots", "a_helmet" }, { "ember:", "" }, { "", "" }, { null, "" }
        };
        for (String[] ac : assetCases) check(ac[1].equals(ContentBridge.armorAssetName(ac[0])), "armorAssetName(" + ac[0] + ")=" + ContentBridge.armorAssetName(ac[0]));
        eq(STORAGE_FLAG_SIMULATE, 1, "STORAGE_FLAG_SIMULATE"); eq(STORAGE_FLAG_EXACT_META, 2, "STORAGE_FLAG_EXACT_META");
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

    private static byte[] withMshp(byte[] base, int[] blockIdxs, long[] packed) {
        int extOff = (base.length + 7) & ~7;
        int total = extOff + 16 + blockIdxs.length * 16;
        byte[] out = Arrays.copyOf(base, total);
        var bb = java.nio.ByteBuffer.wrap(out).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(8, bb.getInt(8) | ClotContentReader.CONTENT_FLAG_BLOCK_SHAPES);
        bb.putLong(16, total);
        bb.putInt(0x4C, extOff);
        bb.putInt(extOff, ClotContentReader.MSHP_MAGIC).putInt(extOff + 4, blockIdxs.length).putInt(extOff + 8, 16).putInt(extOff + 12, 0);
        for (int i = 0; i < blockIdxs.length; i++) {
            int e = extOff + 16 + i * 16;
            bb.putInt(e, blockIdxs[i]).putInt(e + 4, 0).putLong(e + 8, packed[i]);
        }
        return out;
    }

    private static void testMshpAndFogHooks(Path tmp) throws Throwable {
        // 1. Valid sparse MSHP: node 3..13, absent block -> null, explicit full cube 0, empty box 0x101010000000, slab + clamp/invert/high-bits
        byte[] base = buildBlocksMcnt(
            new String[] { "laserio:laser_node", "marrow:cube", "marrow:explicit_full", "marrow:no_col", "marrow:slab" },
            new int[5], new int[5]);
        long slab = 0x000800000000L; // [0,0,0, 16-16, 16-8, 16-16]
        byte[] shaped = withMshp(base, new int[] { 0, 2, 3, 4 }, new long[] { 0x030303030303L, 0L, 0x101010000000L, slab });
        var pk = ClotContentReader.parse(shaped);
        check(Arrays.equals(pk.blocks()[0].shapeBox(), new double[] { 3, 3, 3, 13, 13, 13 }), "MSHP sparse node 3..13");
        check(pk.blocks()[1].shapeBox() == null, "MSHP omitted block stays null");
        check(Arrays.equals(pk.blocks()[2].shapeBox(), new double[] { 0, 0, 0, 16, 16, 16 }), "MSHP explicit 0 -> full cube");
        check(Arrays.equals(pk.blocks()[3].shapeBox(), new double[] { 0, 0, 0, 0, 0, 0 }), "MSHP 0x101010000000 -> empty box");
        check(Arrays.equals(pk.blocks()[4].shapeBox(), new double[] { 0, 0, 0, 16, 8, 16 }), "MSHP slab 0..16,0..8,0..16");
        // Clamp >16, inverted axis ordering, ignored high 16 bits
        long messy = 0xFFFF_04_02_FF_02_0C_14L; // x: min(20,16)=16 vs 16-16=0 -> 0..16; y: 12 vs 14 -> 12..14; z: 2 vs 12 -> 2..12
        check(Arrays.equals(ClotContentReader.unpackShapeU48(messy), new double[] { 0, 12, 2, 16, 14, 12 }), "MSHP clamp/order/high16");
        // Empty MSHP table (scnt == 0) is valid
        var pkEmpty = ClotContentReader.parse(withMshp(base, new int[0], new long[0]));
        check(pkEmpty.blocks()[0].shapeBox() == null, "MSHP scnt=0 leaves null");
        // Cleared flag ignores trailing MSHP
        byte[] cleared = shaped.clone();
        java.nio.ByteBuffer.wrap(cleared).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(8, ClotContentReader.CONTENT_FLAG_BLAKE3);
        check(ClotContentReader.parse(cleared).blocks()[0].shapeBox() == null, "MSHP ignored when flag cleared");

        // 2. Corrupt MSHP rejection
        int extOff = java.nio.ByteBuffer.wrap(shaped).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0x4C);
        int poolOff = java.nio.ByteBuffer.wrap(shaped).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(24);
        byte[] bZeroExt = shaped.clone(); java.nio.ByteBuffer.wrap(bZeroExt).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x4C, 0);
        expectBadMcnt(bZeroExt, "MSHP ext_off=0");
        byte[] bOverlap = shaped.clone(); java.nio.ByteBuffer.wrap(bOverlap).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x4C, poolOff);
        expectBadMcnt(bOverlap, "MSHP overlaps pool");
        byte[] bOobExt = shaped.clone(); java.nio.ByteBuffer.wrap(bOobExt).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x4C, shaped.length - 8);
        expectBadMcnt(bOobExt, "MSHP header OOB");
        byte[] bMagic = shaped.clone(); bMagic[extOff] ^= (byte) 0xFF;
        expectBadMcnt(bMagic, "MSHP bad magic");
        byte[] bStride = shaped.clone(); java.nio.ByteBuffer.wrap(bStride).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(extOff + 8, 12);
        expectBadMcnt(bStride, "MSHP bad stride");
        byte[] bCnt = shaped.clone(); java.nio.ByteBuffer.wrap(bCnt).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(extOff + 4, 5);
        expectBadMcnt(bCnt, "MSHP body OOB with scnt==blocks");
        byte[] bCntHi = shaped.clone(); java.nio.ByteBuffer.wrap(bCntHi).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(extOff + 4, 6);
        expectBadMcnt(bCntHi, "MSHP scnt > blocks");
        expectBadMcnt(Arrays.copyOf(shaped, shaped.length - 1), "MSHP truncated");
        expectBadMcnt(withMshp(base, new int[] { 5 }, new long[] { 0x030303030303L }), "MSHP block_idx >= blocks");
        expectBadMcnt(withMshp(base, new int[] { 1, 1 }, new long[] { 1L, 2L }), "MSHP duplicate block_idx");
        expectBadMcnt(withMshp(base, new int[] { 2, 1 }, new long[] { 1L, 2L }), "MSHP unsorted block_idx");

        // 3. Fog override: HostFrame HF_OUT_FOG_RGBA sync + FogRenderer (26.1.2) & ger (1.21.1) bytecode execution
        MarrowBridge.setFogOverride(0);
        try {
            NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, false);
            AdapterRegistry ar = new AdapterRegistry(rt);
            rt.frame.set(INT_LE, HF_OUT_FOG_RGBA, 0x8F2D1AFF);
            ar.applyOut(0);
            eq(MarrowBridge.fogOverrideRgba, 0x8F2D1AFF, "applyOut syncs HF_OUT_FOG_RGBA rust-red");
            rt.frame.set(INT_LE, HF_OUT_FOG_RGBA, 0x4B1D52FF);
            ar.applyOut(0);
            eq(MarrowBridge.fogOverrideRgba, 0x4B1D52FF, "applyOut syncs HF_OUT_FOG_RGBA ash-violet");
            rt.frame.set(INT_LE, HF_OUT_FOG_RGBA, 0);
            ar.applyOut(0);
            eq(MarrowBridge.fogOverrideRgba, 0, "applyOut clears fog override");
            MarrowBridge.setFogOverride(0x8F2D1AFF);
            ar.applyOut(0);
            eq(MarrowBridge.fogOverrideRgba, 0x8F2D1AFF, "unchanged HF_OUT_FOG_RGBA preserves direct setFogOverride");
            MarrowBridge.setFogOverride(0);

            MarrowAgent.Transformer tr = new MarrowAgent.Transformer(null, null, null, false);
            Map<String, String> fs = new LinkedHashMap<>();
            fs.put("org/joml/Vector4f.java", "package org.joml; public class Vector4f { public float x, y, z, w; public Vector4f set(float a, float b, float c, float d) { x=a; y=b; z=c; w=d; return this; } }");
            fs.put("net/minecraft/client/Camera.java", "package net.minecraft.client; public class Camera {}");
            fs.put("net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; public class ClientLevel {}");
            fs.put("net/minecraft/client/renderer/fog/FogRenderer.java", "package net.minecraft.client.renderer.fog; import net.minecraft.client.Camera; import net.minecraft.client.multiplayer.ClientLevel; import org.joml.Vector4f; public class FogRenderer { private void computeFogColor(Camera c, float pt, ClientLevel l, int rd, float d, Vector4f out) { out.set(0.2f, 0.4f, 0.6f, 1.0f); } public void run(Vector4f out) { computeFogColor(null, 0f, null, 8, 0f, out); } }");
            fs.put("ffy.java", "public class ffy {}");
            fs.put("fzf.java", "public class fzf {}");
            fs.put("com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static float r, g, b, a; public static int calls; public static void clearColor(float x, float y, float z, float w) { r=x; g=y; b=z; a=w; calls++; } }");
            fs.put("ger.java", "import com.mojang.blaze3d.systems.RenderSystem; public class ger { private static float d, e, f; public static void a(ffy c, float pt, fzf l, int rd, float dk) { d=0.2f; e=0.4f; f=0.6f; RenderSystem.clearColor(d, e, f, 0f); } public static float[] rgb() { return new float[] { d, e, f }; } }");
            try (var baseCl = compileStubs(tmp.resolve("fog-stubs"), fs)) {
                byte[] frOrig = Files.readAllBytes(tmp.resolve("fog-stubs").resolve("net/minecraft/client/renderer/fog/FogRenderer.class"));
                byte[] gerOrig = Files.readAllBytes(tmp.resolve("fog-stubs").resolve("ger.class"));
                byte[] frOut = tr.transform(null, baseCl, "net/minecraft/client/renderer/fog/FogRenderer", null, null, frOrig);
                byte[] gerOut = tr.transform(null, baseCl, "ger", null, null, gerOrig);
                check(frOut != null && verifyWithDummyHierarchy(frOut), "FogRenderer 26.1.2 transformed & verified");
                check(gerOut != null && verifyWithDummyHierarchy(gerOut), "ger 1.21.1 transformed & verified");
                var tCl = new ClassLoader(baseCl) {
                    @Override protected Class<?> loadClass(String n, boolean r) throws ClassNotFoundException {
                        if ("net.minecraft.client.renderer.fog.FogRenderer".equals(n)) return defineClass(n, frOut, 0, frOut.length);
                        if ("ger".equals(n)) return defineClass(n, gerOut, 0, gerOut.length);
                        return super.loadClass(n, r);
                    }
                };
                Class<?> cV4 = baseCl.loadClass("org.joml.Vector4f"), cFr = tCl.loadClass("net.minecraft.client.renderer.fog.FogRenderer");
                Object fr = cFr.getConstructor().newInstance(), v4 = cV4.getConstructor().newInstance();
                var mRun = cFr.getMethod("run", cV4);
                mRun.invoke(fr, v4);
                check(Math.abs(cV4.getField("x").getFloat(v4) - 0.2f) < 1e-6f && cV4.getField("w").getFloat(v4) == 1.0f, "26 fog off keeps base");
                MarrowBridge.setFogOverride(0xFF000000);
                mRun.invoke(fr, v4);
                check(Math.abs(cV4.getField("x").getFloat(v4) - 0.2f) < 1e-6f, "26 fog alpha=0 keeps base");
                MarrowBridge.setFogOverride(0x8F2D1AFF);
                mRun.invoke(fr, v4);
                check(Math.abs(cV4.getField("x").getFloat(v4) - 0x8F / 255f) < 1e-6f && Math.abs(cV4.getField("y").getFloat(v4) - 0x2D / 255f) < 1e-6f && Math.abs(cV4.getField("z").getFloat(v4) - 0x1A / 255f) < 1e-6f && cV4.getField("w").getFloat(v4) == 1.0f, "26 fog rust-red full blend");
                MarrowBridge.setFogOverride(0xFF000080);
                mRun.invoke(fr, v4);
                float aHalf = 128f / 255f;
                check(Math.abs(cV4.getField("x").getFloat(v4) - (0.2f * (1f - aHalf) + aHalf)) < 1e-5f && Math.abs(cV4.getField("y").getFloat(v4) - 0.4f * (1f - aHalf)) < 1e-5f, "26 fog partial alpha blend");

                Class<?> cGer = tCl.loadClass("ger"), cRs = baseCl.loadClass("com.mojang.blaze3d.systems.RenderSystem");
                var mGerA = cGer.getMethod("a", baseCl.loadClass("ffy"), float.class, baseCl.loadClass("fzf"), int.class, float.class);
                var mGerRgb = cGer.getMethod("rgb");
                MarrowBridge.setFogOverride(0); cRs.getField("calls").setInt(null, 0);
                mGerA.invoke(null, null, 0f, null, 8, 0f);
                float[] rgb0 = (float[]) mGerRgb.invoke(null);
                check(Math.abs(rgb0[0] - 0.2f) < 1e-6f && cRs.getField("calls").getInt(null) == 1, "121 fog off keeps base and 1 clearColor");
                MarrowBridge.setFogOverride(0x4B1D52FF);
                mGerA.invoke(null, null, 0f, null, 8, 0f);
                float[] rgb1 = (float[]) mGerRgb.invoke(null);
                check(Math.abs(rgb1[0] - 0x4B / 255f) < 1e-6f && Math.abs(rgb1[1] - 0x1D / 255f) < 1e-6f && Math.abs(rgb1[2] - 0x52 / 255f) < 1e-6f && Math.abs(cRs.getField("r").getFloat(null) - 0x4B / 255f) < 1e-6f && cRs.getField("a").getFloat(null) == 0f, "121 fog ash-violet updates d/e/f and clearColor");
            }
        } finally {
            MarrowBridge.setFogOverride(0);
        }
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
          .putFloat(blkOff + 16, 3.5f).putFloat(blkOff + 20, 6.0f).put(blkOff + 24, (byte) 12).put(blkOff + 26, (byte) ClotContentReader.RENDER_CUTOUT)
          .putInt(blkOff + 32, ClotContentReader.BLK_OPAQUE | ClotContentReader.BLK_REQUIRES_TOOL);
        bb.putLong(blkOff + 48, xxh64(strs[2])).putInt(blkOff + 56, sOff[2]).putInt(blkOff + 60, sLen[2])
          .putFloat(blkOff + 64, 3.0f).putFloat(blkOff + 68, 3.0f).put(blkOff + 48 + 26, (byte) ClotContentReader.RENDER_TRANSLUCENT);
        bb.putLong(itmOff, xxh64(strs[1])).putInt(itmOff + 8, sOff[1]).putInt(itmOff + 12, sLen[1])
          .putShort(itmOff + 16, (short) 64).put(itmOff + 25, (byte) ClotContentReader.ITEM_CAT_BLOCK);
        bb.putLong(itmOff + 88, xxh64(strs[0])).putInt(itmOff + 96, sOff[0]).putInt(itmOff + 100, sLen[0])
          .putShort(itmOff + 104, (short) 1).putInt(itmOff + 88 + 20, 256).put(itmOff + 88 + 24, (byte) ClotContentReader.RARITY_RARE)
          .putInt(itmOff + 148, ClotContentReader.ITEM_FIREPROOF);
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
        // LaserIO asset serving checks
        byte[] lModel = "{\"parent\":\"minecraft:block/cube_all\"}".getBytes();
        byte[] lState = "{\"variants\":{\"\":{\"model\":\"laserio:block/laser_node\"}}}".getBytes();
        byte[] lTex = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };
        store.put(xxh64("assets/laserio/models/block/laser_node.json"), lModel);
        store.put(xxh64("assets/laserio/blockstates/laser_node.json"), lState);
        store.put(xxh64("assets/laserio/textures/block/laser_node.png"), lTex);
        byte[] idxL = ("assets/mek/textures/a.png\0data/mek/recipes/b.json\0eio:textures/c.png"
            + "\0assets/laserio/models/block/laser_node.json"
            + "\0assets/laserio/blockstates/laser_node.json"
            + "\0assets/laserio/textures/block/laser_node.png").getBytes();
        VirtualPack vpl = new VirtualPack(store::get, () -> idxL, () -> Set.of("rs"));
        byte[] meta = vpl.getRootBytes(new String[] { "pack.mcmeta" });
        check(meta != null && new String(meta).contains("\"pack_format\""), "vp laserio pack.mcmeta");
        check(Arrays.equals(vpl.getAssetBytes(false, "laserio", "models/block/laser_node.json"), lModel), "vp laserio block model");
        check(Arrays.equals(vpl.getAssetBytes(false, "laserio", "blockstates/laser_node.json"), lState), "vp laserio blockstate");
        check(Arrays.equals(vpl.getAssetBytes(false, "laserio", "textures/block/laser_node.png"), lTex), "vp laserio texture");
        check(vpl.namespaces(false).contains("laserio"), "vp laserio client namespace");
        check(vpl.listPaths(false, "laserio", "models").equals(List.of("models/block/laser_node.json")), "vp laserio list models");
        check(vpl.listPaths(false, "laserio", "blockstates").equals(List.of("blockstates/laser_node.json")), "vp laserio list blockstates");
        check(vpl.listPaths(false, "laserio", "textures").equals(List.of("textures/block/laser_node.png")), "vp laserio list textures");
    }

    private static java.net.URLClassLoader compileStubs(Path dir, Map<String, String> sources) throws Exception {
        var jc = javax.tools.ToolProvider.getSystemJavaCompiler();
        if (jc == null) throw new AssertionError("javac unavailable in test JVM");
        Files.createDirectories(dir);
        List<Path> paths = new ArrayList<>();
        for (var e : sources.entrySet()) {
            Path p = dir.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue());
            paths.add(p);
        }
        try (var fm = jc.getStandardFileManager(null, null, null)) {
            var sw = new StringWriter();
            var units = fm.getJavaFileObjectsFromPaths(paths);
            boolean ok = Boolean.TRUE.equals(jc.getTask(sw, fm, null, List.of("--release", "25", "-d", dir.toString()), null, units).call());
            if (!ok) throw new AssertionError("stub compile failed:\n" + sw);
        }
        return new java.net.URLClassLoader(new java.net.URL[] { dir.toUri().toURL() }, HostSelfTest.class.getClassLoader());
    }

    private static byte[] makeStorageCmd(int dim, int x, int y, int z, int face, int flags, long delta, String itemId) {
        byte[] idb = itemId != null ? itemId.getBytes(java.nio.charset.StandardCharsets.UTF_8) : new byte[0];
        var bb = java.nio.ByteBuffer.allocate(28 + idb.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, dim).putInt(4, x).putInt(8, y).putInt(12, z);
        bb.put(16, (byte) face).put(17, (byte) flags).putShort(18, (short) idb.length).putLong(20, delta);
        if (idb.length > 0) bb.position(28).put(idb);
        return bb.array();
    }

    private static void testStorageAndVirtualPackProxies(Path tmp) throws Exception {
        // 1. Vanilla 26.1.2 (Mojang-mapped) Container, WorldlyContainer, VirtualPack, and world render stubs
        Map<String, String> s26 = new LinkedHashMap<>();
        s26.put("net/minecraft/core/BlockPos.java", "package net.minecraft.core; public record BlockPos(int x, int y, int z) {}");
        s26.put("net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { DOWN, UP, NORTH, SOUTH, WEST, EAST; public static Direction from3DDataValue(int i) { return values()[Math.floorMod(i, 6)]; } }");
        s26.put("net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String ns, String path) { public static Identifier tryParse(String s) { int i = s.indexOf(':'); return i < 0 ? new Identifier(\"minecraft\", s) : (i == 0 || i == s.length()-1 ? null : new Identifier(s.substring(0,i), s.substring(i+1))); } public static Identifier fromNamespaceAndPath(String n, String p) { return new Identifier(n, p); } public String getNamespace() { return ns; } public String getPath() { return path; } @Override public String toString() { return ns + ':' + path; } }");
        s26.put("net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public record ResourceKey<T>(Identifier id) { public Identifier identifier() { return id; } }");
        s26.put("net/minecraft/core/Registry.java", "package net.minecraft.core; import net.minecraft.resources.Identifier; public interface Registry<T> { boolean containsKey(Identifier id); T getValue(Identifier id); Identifier getKey(T v); }");
        s26.put("net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}");
        s26.put("net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike { public final String id; public final int max; public Item(String id, int max) { this.id = id; this.max = max; } }");
        s26.put("net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; import net.minecraft.world.level.ItemLike; public class ItemStack { public static final ItemStack EMPTY = new ItemStack(new Item(\"minecraft:air\", 0), 0); public final Item item; public int count; public final String tag; public ItemStack(ItemLike i, int c) { this((Item) i, c, \"\"); } public ItemStack(Item i, int c, String t) { this.item = i; this.count = c; this.tag = t; } public boolean isEmpty() { return count <= 0 || item == null || \"minecraft:air\".equals(item.id); } public Item getItem() { return item; } public int getCount() { return isEmpty() ? 0 : count; } public void setCount(int c) { count = c; } public int getMaxStackSize() { return item.max; } public static boolean isSameItemSameComponents(ItemStack a, ItemStack b) { return a.item == b.item && a.tag.equals(b.tag); } }");
        s26.put("net/minecraft/core/registries/BuiltInRegistries.java", "package net.minecraft.core.registries; import java.util.*; import net.minecraft.core.*; import net.minecraft.resources.*; import net.minecraft.world.item.*; public class BuiltInRegistries { public static final Map<String, Item> ITEMS = new HashMap<>(); static { ITEMS.put(\"minecraft:air\", ItemStack.EMPTY.item); ITEMS.put(\"minecraft:iron_ingot\", new Item(\"minecraft:iron_ingot\", 64)); ITEMS.put(\"minecraft:ender_pearl\", new Item(\"minecraft:ender_pearl\", 16)); ITEMS.put(\"minecraft:diamond\", new Item(\"minecraft:diamond\", 64)); } public static final Registry<Item> ITEM = new Registry<>() { public boolean containsKey(Identifier id) { return ITEMS.containsKey(id.toString()); } public Item getValue(Identifier id) { return ITEMS.getOrDefault(id.toString(), ItemStack.EMPTY.item); } public Identifier getKey(Item v) { return Identifier.tryParse(v.id); } }; }");
        s26.put("net/minecraft/world/Container.java", "package net.minecraft.world; import net.minecraft.world.item.ItemStack; public interface Container { int getContainerSize(); ItemStack getItem(int s); ItemStack removeItem(int s, int n); void setItem(int s, ItemStack st); void setChanged(); default boolean canPlaceItem(int s, ItemStack st) { return true; } default int getMaxStackSize() { return 64; } default int getMaxStackSize(ItemStack st) { return Math.min(getMaxStackSize(), st.getMaxStackSize()); } }");
        s26.put("net/minecraft/world/WorldlyContainer.java", "package net.minecraft.world; import net.minecraft.core.Direction; import net.minecraft.world.item.ItemStack; public interface WorldlyContainer extends Container { int[] getSlotsForFace(Direction d); boolean canPlaceItemThroughFace(int s, ItemStack st, Direction d); boolean canTakeItemThroughFace(int s, ItemStack st, Direction d); }");
        s26.put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; import net.minecraft.core.BlockPos; import net.minecraft.resources.*; public class Level { public final String dim; public final java.util.Map<BlockPos, Object> bes = new java.util.HashMap<>(); public Level(String d) { dim = d; } public Object getBlockEntity(BlockPos p) { return bes.get(p); } public ResourceKey<Level> dimension() { return new ResourceKey<>(Identifier.tryParse(dim)); } }");
        s26.put("test/FakeChest.java", "package test; import net.minecraft.world.*; import net.minecraft.world.item.*; public class FakeChest implements Container { public final ItemStack[] slots; public int changed; public FakeChest(int n) { slots = new ItemStack[n]; java.util.Arrays.fill(slots, ItemStack.EMPTY); } public int getContainerSize() { return slots.length; } public ItemStack getItem(int s) { return slots[s]; } public ItemStack removeItem(int s, int n) { ItemStack c = slots[s]; if (c.isEmpty() || n <= 0) return ItemStack.EMPTY; int t = Math.min(n, c.getCount()); c.setCount(c.getCount() - t); if (c.isEmpty()) slots[s] = ItemStack.EMPTY; return new ItemStack(c.item, t, c.tag); } public void setItem(int s, ItemStack st) { slots[s] = st == null ? ItemStack.EMPTY : st; } public void setChanged() { changed++; } }");
        s26.put("test/FakeFurnace.java", "package test; import net.minecraft.core.Direction; import net.minecraft.world.*; import net.minecraft.world.item.*; public class FakeFurnace extends FakeChest implements WorldlyContainer { public FakeFurnace() { super(3); } public int[] getSlotsForFace(Direction d) { return d == Direction.UP ? new int[]{0} : d == Direction.DOWN ? new int[]{2} : new int[]{1}; } public boolean canPlaceItemThroughFace(int s, ItemStack st, Direction d) { return d == Direction.UP && s == 0; } public boolean canTakeItemThroughFace(int s, ItemStack st, Direction d) { return d == Direction.DOWN && s == 2; } }");
        s26.put("test/FakeServer.java", "package test; import java.util.*; import net.minecraft.world.level.Level; public class FakeServer { public final Level ow, nether; public FakeServer(Level o, Level n) { ow = o; nether = n; } public Level overworld() { return ow; } public Iterable<Level> getAllLevels() { return List.of(ow, nether); } }");
        s26.put("net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES(\"assets\"), SERVER_DATA(\"data\"); final String d; PackType(String d) { this.d = d; } public String getDirectory() { return d; } }");
        s26.put("net/minecraft/server/packs/resources/IoSupplier.java", "package net.minecraft.server.packs.resources; import java.io.IOException; public interface IoSupplier<T> { T get() throws IOException; }");
        s26.put("net/minecraft/server/packs/PackResources.java", "package net.minecraft.server.packs; import java.io.*; import java.util.*; import java.util.function.BiConsumer; import net.minecraft.resources.Identifier; import net.minecraft.server.packs.resources.IoSupplier; public interface PackResources extends AutoCloseable { interface ResourceOutput extends BiConsumer<Identifier, IoSupplier<InputStream>> {} IoSupplier<InputStream> getRootResource(String... n); IoSupplier<InputStream> getResource(PackType t, Identifier id); void listResources(PackType t, String ns, String pfx, ResourceOutput out); Set<String> getNamespaces(PackType t); Object location(); String packId(); Optional<?> knownPackInfo(); void close(); }");
        s26.put("com/mojang/blaze3d/systems/RenderSystem.java", "package com.mojang.blaze3d.systems; public class RenderSystem { public static final Object DEV = new Object() { public Object directStateAccess() { return new Object(); } }; public static Object tryGetDevice() { return DEV; } }");
        s26.put("org/lwjgl/opengl/GL11.java", "package org.lwjgl.opengl; public class GL11 { public static int drawFbo = 0, readFbo = 0; public static int glGetInteger(int p) { return p == 0x8CA6 ? drawFbo : readFbo; } }");
        s26.put("org/lwjgl/opengl/GL30.java", "package org.lwjgl.opengl; public class GL30 { public static int bindCalls; public static void glBindFramebuffer(int t, int id) { bindCalls++; if (t == 0x8D40) { GL11.drawFbo = id; GL11.readFbo = id; } else if (t == 0x8CA9) GL11.drawFbo = id; else if (t == 0x8CA8) GL11.readFbo = id; } }");
        s26.put("test/FakeMat4.java", "package test; public class FakeMat4 { public final float[] m; public FakeMat4() { m = new float[16]; } public FakeMat4(float[] a) { m = a.clone(); } public float[] get(float[] dst) { System.arraycopy(m, 0, dst, 0, 16); return dst; } public FakeMat4 invert(FakeMat4 dst) { for (int i = 0; i < 16; i++) dst.m[i] = -m[i]; return dst; } }");
        s26.put("test/FakeMc26.java", "package test; public class FakeMc26 { public static class Tex { final int id, fbo; Tex(int i, int f) { id = i; fbo = f; } public int glId() { return id; } public int getFbo(Object d, Object dep) { return fbo; } } public static class Rt { public int width = 1280, height = 720; public Tex getColorTexture() { return new Tex(11, 7); } public Tex getDepthTexture() { return new Tex(12, 0); } } public static class Vec3 { public final double x = 10.5, y = 64.25, z = -3.75; } public static class Cam { public Vec3 position() { return new Vec3(); } public float yRot() { return 45f; } public float xRot() { return -10f; } } public static class Crs { public FakeMat4 viewRotationMatrix; public FakeMat4 projectionMatrix; public float depthFar = 512f; } public static class Lrs { public final Crs cameraRenderState = new Crs(); } public static class Grs { public final Lrs levelRenderState = new Lrs(); } public static class Gr { public final Grs gs = new Grs(); public Grs getGameRenderState() { return gs; } public Cam getMainCamera() { return new Cam(); } } public final Object level = new Object(); public final Gr gameRenderer = new Gr(); public final Rt rt = new Rt(); public Rt getMainRenderTarget() { return rt; } }");

        try (var cl = compileStubs(tmp.resolve("stubs-26"), s26)) {
            Class<?> cPos = cl.loadClass("net.minecraft.core.BlockPos");
            Class<?> cLvl = cl.loadClass("net.minecraft.world.level.Level");
            Class<?> cChest = cl.loadClass("test.FakeChest");
            Class<?> cFurn = cl.loadClass("test.FakeFurnace");
            Class<?> cSrv = cl.loadClass("test.FakeServer");
            Object ow = cLvl.getConstructor(String.class).newInstance("minecraft:overworld");
            Object nether = cLvl.getConstructor(String.class).newInstance("minecraft:the_nether");
            Object chest = cChest.getConstructor(int.class).newInstance(2);
            Object furn = cFurn.getConstructor().newInstance();
            Object nChest = cChest.getConstructor(int.class).newInstance(1);
            @SuppressWarnings("unchecked") Map<Object, Object> owBes = (Map<Object, Object>) cLvl.getField("bes").get(ow);
            @SuppressWarnings("unchecked") Map<Object, Object> nBes = (Map<Object, Object>) cLvl.getField("bes").get(nether);
            owBes.put(cPos.getConstructor(int.class, int.class, int.class).newInstance(1, 64, 2), chest);
            owBes.put(cPos.getConstructor(int.class, int.class, int.class).newInstance(3, 64, 2), furn);
            nBes.put(cPos.getConstructor(int.class, int.class, int.class).newInstance(0, 70, 0), nChest);
            Object srv = cSrv.getConstructor(cLvl, cLvl).newInstance(ow, nether);

            NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
            ContentBridge cb = new ContentBridge(rt);
            // Simulate insert does not mutate or call setChanged
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", 40, true), 40, "26 sim insert 40");
            eq(cChest.getField("changed").getInt(chest), 0, "26 sim insert no setChanged");
            // Real insert 40
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "iron_ingot", 40, false), 40, "26 insert 40");
            eq(cChest.getField("changed").getInt(chest), 1, "26 insert setChanged=1");
            // Insert 100 into 2-slot chest (24 merges into slot 0, 64 fills slot 1 => 88 moved)
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", 100, false), 88, "26 insert overflow -> 88");
            eq(cChest.getField("changed").getInt(chest), 2, "26 insert setChanged=2");
            // Full chest insert returns 0 and does NOT call setChanged
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", 5, false), 0, "26 full chest -> 0");
            eq(cChest.getField("changed").getInt(chest), 2, "26 full chest no setChanged");
            // Unknown item & air return 0
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:air", 5, false), 0, "26 air -> 0");
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "laserio:nonexistent", 5, false), 0, "26 unknown -> 0");
            // Simulate extract & real extract
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", -30, true), -30, "26 sim extract -30");
            eq(cChest.getField("changed").getInt(chest), 2, "26 sim extract no setChanged");
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", -70, false), -70, "26 extract -70");
            eq(cChest.getField("changed").getInt(chest), 3, "26 extract setChanged=3");
            // Wildcard extract remainder (128 - 70 = 58)
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "", -999, false), -58, "26 wildcard extract -58");
            eq(cChest.getField("changed").getInt(chest), 4, "26 wildcard setChanged=4");
            // Empty chest extract -> 0, no setChanged
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "", -10, false), 0, "26 empty extract -> 0");
            eq(cChest.getField("changed").getInt(chest), 4, "26 empty no setChanged");

            // Mismatched component/tag stack is NOT merged on insert
            Class<?> cStk = cl.loadClass("net.minecraft.world.item.ItemStack");
            Class<?> cItem = cl.loadClass("net.minecraft.world.item.Item");
            @SuppressWarnings("unchecked") Map<String, Object> regMap = (Map<String, Object>) cl.loadClass("net.minecraft.core.registries.BuiltInRegistries").getField("ITEMS").get(null);
            Object iron = regMap.get("minecraft:iron_ingot");
            Object[] cSlots = (Object[]) cChest.getField("slots").get(chest);
            cSlots[0] = cStk.getConstructor(cItem, int.class, String.class).newInstance(iron, 1, "custom");
            cSlots[1] = cStk.getConstructor(cItem, int.class, String.class).newInstance(iron, 1, "custom");
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", 4, false), 0, "26 mismatched components not merged");

            // WorldlyContainer (furnace): UP (face=1) inserts into slot 0, SIDE (2) rejects insert, DOWN (0) extracts slot 2
            eq(cb.transferVanillaContainer(ow, 0, 3, 64, 2, 1, "minecraft:iron_ingot", 8, false), 8, "26 furnace UP insert 8");
            eq(cb.transferVanillaContainer(ow, 0, 3, 64, 2, 2, "minecraft:iron_ingot", 8, false), 0, "26 furnace NORTH insert rejected");
            eq(cb.transferVanillaContainer(ow, 0, 3, 64, 2, 1, "minecraft:iron_ingot", -8, false), 0, "26 furnace UP extract rejected");
            Object[] fSlots = (Object[]) cChest.getField("slots").get(furn);
            fSlots[2] = cStk.getConstructor(cItem, int.class, String.class).newInstance(regMap.get("minecraft:diamond"), 3, "");
            eq(cb.transferVanillaContainer(ow, 0, 3, 64, 2, 0, "minecraft:diamond", -5, false), -3, "26 furnace DOWN extract -3");

            // CMD_STORAGE_TRANSFER across nether dim (-1)
            cb.handleCommand(CMD_STORAGE_TRANSFER, 0, makeStorageCmd(-1, 0, 70, 0, 0, 0, 12, "minecraft:ender_pearl"), null, srv, false, 0L);
            eq(cb.lastStorageMoved, 12, "26 CMD_STORAGE_TRANSFER nether insert 12");
            cb.handleCommand(CMD_STORAGE_TRANSFER, 1, makeStorageCmd(-1, 0, 70, 0, 0, 0, -5, "minecraft:ender_pearl"), null, srv, false, 0L);
            eq(cb.lastStorageMoved, -5, "26 CMD_STORAGE_TRANSFER sim flag extract -5");
            eq(cb.transferVanillaContainer(nether, -1, 0, 70, 0, 0, "minecraft:ender_pearl", -99, false), -12, "26 nether still had 12 after sim");

            // CMD_STORAGE_TRANSFER exact_meta bit 1 (0x02) on 26.1.2: skips patched stacks, never triggers simulate
            Object diamond = regMap.get("minecraft:diamond");
            cSlots[0] = cStk.getConstructor(cItem, int.class, String.class).newInstance(iron, 3, "renamed");
            cSlots[1] = cStk.getConstructor(cItem, int.class, String.class).newInstance(iron, 5, "");
            int chBefore = cChest.getField("changed").getInt(chest);
            cb.handleCommand(CMD_STORAGE_TRANSFER, 0, makeStorageCmd(0, 1, 64, 2, 0, STORAGE_FLAG_SIMULATE | STORAGE_FLAG_EXACT_META, -10, "minecraft:iron_ingot"), null, srv, false, 0L);
            eq(cb.lastStorageMoved, -5, "26 exact_meta+sim extract skips tagged -> -5");
            eq(cChest.getField("changed").getInt(chest), chBefore, "26 exact_meta+sim no setChanged");
            cb.handleCommand(CMD_STORAGE_TRANSFER, 0, makeStorageCmd(0, 1, 64, 2, 0, STORAGE_FLAG_EXACT_META, -10, "minecraft:iron_ingot"), null, srv, false, 0L);
            eq(cb.lastStorageMoved, -5, "26 exact_meta extract skips tagged -> -5");
            eq(cChest.getField("changed").getInt(chest), chBefore + 1, "26 exact_meta bit 1 mutates (not sim)");
            check(!((boolean) cStk.getMethod("isEmpty").invoke(cSlots[0])) && ((boolean) cStk.getMethod("isEmpty").invoke(cSlots[1])), "26 exact_meta left tagged stack intact");
            // Wildcard extract with exact_meta skips tagged slot 0 and extracts plain diamond in slot 1
            cSlots[1] = cStk.getConstructor(cItem, int.class, String.class).newInstance(diamond, 4, "");
            cb.handleCommand(CMD_STORAGE_TRANSFER, STORAGE_FLAG_EXACT_META, makeStorageCmd(0, 1, 64, 2, 0, 0, -10, ""), null, srv, false, 0L);
            eq(cb.lastStorageMoved, -4, "26 exact_meta wildcard skips tagged iron -> -4 diamond");
            // exact_meta insert bit 1 mutates empty slot 1 and still refuses to merge into tagged slot 0
            cb.handleCommand(CMD_STORAGE_TRANSFER, 0, makeStorageCmd(0, 1, 64, 2, 0, STORAGE_FLAG_EXACT_META, 2, "minecraft:iron_ingot"), null, srv, false, 0L);
            eq(cb.lastStorageMoved, 2, "26 exact_meta insert 2");
            eq((int) cStk.getMethod("getCount").invoke(cSlots[0]), 3, "26 exact_meta insert did not merge into tagged");
            eq((int) cStk.getMethod("getCount").invoke(cSlots[1]), 2, "26 exact_meta insert mutated slot 1");
            // Legacy extract (exact_meta=false) extracts both tagged (3) and plain (2) = -5
            eq(cb.transferVanillaContainer(ow, 0, 1, 64, 2, 0, "minecraft:iron_ingot", -10, false), -5, "26 non-exact extract takes both tagged and plain");

            // VirtualPack live proxy on 26.1.2 PackResources
            Map<Long, byte[]> store = new HashMap<>();
            byte[] lModel = "{\"parent\":\"cube\"}".getBytes(), lState = "{\"variants\":{}}".getBytes(), lTex = { 1, 2, 3 };
            store.put(xxh64("assets/laserio/models/block/laser_node.json"), lModel);
            store.put(xxh64("assets/laserio/blockstates/laser_node.json"), lState);
            store.put(xxh64("assets/laserio/textures/block/laser_node.png"), lTex);
            byte[] idx = "assets/laserio/models/block/laser_node.json\0assets/laserio/blockstates/laser_node.json\0assets/laserio/textures/block/laser_node.png".getBytes();
            VirtualPack vp = new VirtualPack(store::get, () -> idx, Set::of);
            Object ptClient = cl.loadClass("net.minecraft.server.packs.PackType").getField("CLIENT_RESOURCES").get(null);
            Object pr = vp.buildPackResources(cl, false, "loc", "title", ptClient);
            Class<?> cPr = cl.loadClass("net.minecraft.server.packs.PackResources");
            Class<?> cId = cl.loadClass("net.minecraft.resources.Identifier");
            Class<?> cIo = cl.loadClass("net.minecraft.server.packs.resources.IoSupplier");
            Object rootIo = cPr.getMethod("getRootResource", String[].class).invoke(pr, (Object) new String[] { "pack.mcmeta" });
            check(rootIo != null && new String(((InputStream) cIo.getMethod("get").invoke(rootIo)).readAllBytes()).contains("pack_format"), "26 proxy pack.mcmeta");
            Object idMod = cId.getMethod("fromNamespaceAndPath", String.class, String.class).invoke(null, "laserio", "models/block/laser_node.json");
            Object modIo = cPr.getMethod("getResource", ptClient.getClass(), cId).invoke(pr, ptClient, idMod);
            check(Arrays.equals(((InputStream) cIo.getMethod("get").invoke(modIo)).readAllBytes(), lModel), "26 proxy laserio model");
            @SuppressWarnings("unchecked") Set<String> ns = (Set<String>) cPr.getMethod("getNamespaces", ptClient.getClass()).invoke(pr, ptClient);
            check(ns.contains("laserio"), "26 proxy namespaces");
            List<String> listed = new ArrayList<>();
            Class<?> cOut = cl.loadClass("net.minecraft.server.packs.PackResources$ResourceOutput");
            Object outProxy = java.lang.reflect.Proxy.newProxyInstance(cl, new Class<?>[] { cOut }, (p0, m0, a0) -> { if ("accept".equals(m0.getName())) listed.add(a0[0].toString()); return null; });
            cPr.getMethod("listResources", ptClient.getClass(), String.class, String.class, cOut).invoke(pr, ptClient, "laserio", "textures", outProxy);
            check(listed.equals(List.of("laserio:textures/block/laser_node.png")), "26 proxy listResources: " + listed);

            // AdapterRegistry 26.1.2 onWorldRenderInstanced: CameraRenderState fallback, BloodUbo layout, FBO bind/restore
            Class<?> cMc26 = cl.loadClass("test.FakeMc26");
            Class<?> cMat = cl.loadClass("test.FakeMat4");
            Object mc26 = cMc26.getConstructor().newInstance();
            float[] mvA = new float[16], prA = new float[16];
            for (int i = 0; i < 16; i++) { mvA[i] = i + 1f; prA[i] = (i + 1) * 0.5f; }
            Object crs = cMc26.getField("gameRenderer").get(mc26);
            Object gs = crs.getClass().getField("gs").get(crs);
            Object ls = gs.getClass().getField("levelRenderState").get(gs);
            Object cs = ls.getClass().getField("cameraRenderState").get(ls);
            cs.getClass().getField("viewRotationMatrix").set(cs, cMat.getConstructor(float[].class).newInstance((Object) mvA));
            cs.getClass().getField("projectionMatrix").set(cs, cMat.getConstructor(float[].class).newInstance((Object) prA));
            AdapterRegistry ar26 = new AdapterRegistry(rt);
            ar26.onInit(mc26, MC_26_1_2);
            ar26.onFrameBegin(mc26);
            var fInit = NativeRuntime.class.getDeclaredField("initialized"); fInit.setAccessible(true); fInit.setBoolean(rt, true);
            Class<?> cGl11 = cl.loadClass("org.lwjgl.opengl.GL11"), cGl30 = cl.loadClass("org.lwjgl.opengl.GL30");
            cGl11.getField("drawFbo").setInt(null, 0); cGl30.getField("bindCalls").setInt(null, 0);
            ar26.onWorldRenderInstanced(crs, null, null, MC_26_1_2);
            eq(rt.frame.get(INT_LE, OFF_MAIN_FBO_ID), 7, "26 mainFboId from GlTexture.getFbo");
            eq(rt.frame.get(INT_LE, OFF_FB_WIDTH), 1280, "26 fbW");
            eq(rt.frame.get(INT_LE, OFF_FB_HEIGHT), 720, "26 fbH");
            check(rt.frame.get(DOUBLE_LE, OFF_CAM_POS) == 10.5 && rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 8) == 64.25 && rt.frame.get(DOUBLE_LE, OFF_CAM_POS + 16) == -3.75, "26 camPos f64");
            check(rt.frame.get(FLOAT_LE, OFF_GBUFFER_MV) == 1f && rt.frame.get(FLOAT_LE, OFF_GBUFFER_MV + 60) == 16f, "26 OFF_GBUFFER_MV");
            check(rt.frame.get(FLOAT_LE, OFF_GBUFFER_PROJ) == 0.5f && rt.frame.get(FLOAT_LE, OFF_GBUFFER_PROJ + 60) == 8f, "26 OFF_GBUFFER_PROJ");
            check(rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO) == 1f && rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 64) == -1f, "26 BloodUbo MV + MV_INV");
            check(rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 128) == 0.5f && rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 192) == -0.5f, "26 BloodUbo PROJ + PROJ_INV");
            check(rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 544) == 1280f && rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 548) == 720f, "26 BloodUbo screenSize");
            check(Math.abs(rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 560) - 0.05f) < 1e-6f && rt.frame.get(FLOAT_LE, OFF_BLOOD_UBO + 564) == 512f, "26 BloodUbo clipPlanes");
            check(cGl30.getField("bindCalls").getInt(null) >= 2 && cGl11.getField("drawFbo").getInt(null) == 0, "26 world FBO bound and restored");
        }

        // 2. Vanilla 1.21.1 (obfuscated) Container/WorldlyContainer & VirtualPack proxy
        Map<String, String> s121 = new LinkedHashMap<>();
        s121.put("jd.java", "public record jd(int x, int y, int z) {}");
        s121.put("ji.java", "public enum ji { a, b, c, d, e, f; public static ji a(int i) { return values()[Math.floorMod(i, 6)]; } }");
        s121.put("akr.java", "public record akr(String ns, String path) { public static akr c(String s) { int i = s.indexOf(':'); return i < 0 ? new akr(\"minecraft\", s) : new akr(s.substring(0,i), s.substring(i+1)); } public static akr a(String n, String p) { return new akr(n, p); } public String b() { return ns; } public String a() { return path; } @Override public String toString() { return ns + ':' + path; } }");
        s121.put("jz.java", "public interface jz<T> { boolean d(akr id); T a(akr id); }");
        s121.put("dcv.java", "public interface dcv {}");
        s121.put("cul.java", "public class cul implements dcv { public final String id; public cul(String id) { this.id = id; } }");
        s121.put("cuq.java", "public class cuq { public static final cuq l = new cuq(new cul(\"minecraft:air\"), 0); public final cul item; public int cnt; public final String tag; public cuq(dcv i, int c) { this((cul) i, c, \"\"); } public cuq(cul i, int c, String t) { this.item = i; this.cnt = c; this.tag = t; } public boolean e() { return cnt <= 0 || \"minecraft:air\".equals(item.id); } public cul g() { return item; } public int H() { return e() ? 0 : cnt; } public void e(int c) { cnt = c; } public static boolean c(cuq a, cuq b) { return a.item == b.item && a.tag.equals(b.tag); } }");
        s121.put("lt.java", "import java.util.*; public class lt { public static final Map<String, cul> M = Map.of(\"minecraft:coal\", new cul(\"minecraft:coal\")); public static final jz<cul> g = new jz<>() { public boolean d(akr id) { return M.containsKey(id.toString()); } public cul a(akr id) { return M.get(id.toString()); } }; }");
        s121.put("bqk.java", "public interface bqk { int b(); cuq a(int s); cuq a(int s, int n); void a(int s, cuq st); void e(); default boolean b(int s, cuq st) { return true; } default int e_(cuq st) { return 64; } }");
        s121.put("brd.java", "public interface brd extends bqk { int[] a(ji d); boolean a(int s, cuq st, ji d); boolean b(int s, cuq st, ji d); }");
        s121.put("dcw.java", "public class dcw { public final Object be; public dcw(Object be) { this.be = be; } public Object c_(jd p) { return be; } }");
        s121.put("FakeCont121.java", "public class FakeCont121 implements brd { public cuq s0 = cuq.l; public int changed; public int b() { return 1; } public cuq a(int s) { return s0; } public cuq a(int s, int n) { int t = Math.min(n, s0.H()); s0.e(s0.H() - t); if (s0.e()) s0 = cuq.l; return new cuq(lt.M.get(\"minecraft:coal\"), t); } public void a(int s, cuq st) { s0 = st; } public void e() { changed++; } public int[] a(ji d) { return new int[]{0}; } public boolean a(int s, cuq st, ji d) { return d == ji.b; } public boolean b(int s, cuq st, ji d) { return d == ji.a; } }");
        s121.put("ass.java", "public enum ass { a(\"assets\"), b(\"data\"); final String d; ass(String d) { this.d = d; } public String a() { return d; } }");
        s121.put("atw.java", "public interface atw<T> { T get() throws java.io.IOException; }");
        s121.put("asq.java", "import java.io.*; import java.util.*; public interface asq extends AutoCloseable { interface a extends java.util.function.BiConsumer<akr, atw<InputStream>> {} atw<InputStream> a(String... n); atw<InputStream> a(ass t, akr id); void a(ass t, String ns, String pfx, asq.a out); Set<String> a(ass t); Object a(); String b(); Optional<?> c(); void close(); }");
        try (var cl = compileStubs(tmp.resolve("stubs-121"), s121)) {
            Object fc = cl.loadClass("FakeCont121").getConstructor().newInstance();
            Object lvl = cl.loadClass("dcw").getConstructor(Object.class).newInstance(fc);
            NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
            ContentBridge cb = new ContentBridge(rt);
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 1, "minecraft:coal", 16, false), 16, "1.21.1 insert UP 16");
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 0, "minecraft:coal", 4, false), 0, "1.21.1 insert DOWN rejected");
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 0, "minecraft:coal", -6, false), -6, "1.21.1 extract DOWN -6");
            eq(fc.getClass().getField("changed").getInt(fc), 2, "1.21.1 setChanged=2");
            // 1.21.1 exact_meta extract: plain succeeds, tagged skipped, non-exact takes tagged
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 0, "minecraft:coal", -4, false, true), -4, "1.21.1 exact_meta plain extract -4");
            Class<?> cCuq = cl.loadClass("cuq"), cCul = cl.loadClass("cul");
            Object coal = ((Map<?, ?>) cl.loadClass("lt").getField("M").get(null)).get("minecraft:coal");
            fc.getClass().getField("s0").set(fc, cCuq.getConstructor(cCul, int.class, String.class).newInstance(coal, 3, "ench"));
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 0, "minecraft:coal", -3, false, true), 0, "1.21.1 exact_meta skips tagged stack");
            eq(cb.transferVanillaContainer(lvl, 0, 0, 64, 0, 0, "minecraft:coal", -3, false, false), -3, "1.21.1 non-exact extracts tagged stack");
            Map<Long, byte[]> store = Map.of(xxh64("assets/laserio/blockstates/laser_node.json"), "{}".getBytes());
            VirtualPack vp = new VirtualPack(store::get, () -> "assets/laserio/blockstates/laser_node.json".getBytes(), Set::of);
            Object pt = cl.loadClass("ass").getField("a").get(null);
            Object pr = vp.buildPackResources(cl, true, "loc", "title", pt);
            Object id = cl.loadClass("akr").getMethod("a", String.class, String.class).invoke(null, "laserio", "blockstates/laser_node.json");
            Object io = cl.loadClass("asq").getMethod("a", pt.getClass(), id.getClass()).invoke(pr, pt, id);
            check("{}".equals(new String(((InputStream) cl.loadClass("atw").getMethod("get").invoke(io)).readAllBytes())), "1.21.1 proxy blockstate");
        }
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
            byte[] pb = ContentBridge.generateProxyBlock(is121);
            check(verifyWithDummyHierarchy(pb), "MarrowProxyBlock verified " + is121);
            ClassModel pbm = ClassFile.of().parse(pb);
            String csdName = is121 ? "a" : "createBlockStateDefinition";
            check(hasMethod(pbm, csdName, is121 ? "(Ldtd$a;)V" : "(Lnet/minecraft/world/level/block/state/StateDefinition$Builder;)V"), "MarrowProxyBlock has " + csdName);
            check(hasMethod(pbm, is121 ? "a" : "getShape", is121 ? "(Ldtc;Ldcc;Ljd;Lexh;)Lexv;" : "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"), "MarrowProxyBlock has getShape " + is121);
            check(hasMethod(pbm, is121 ? "b" : "getCollisionShape", is121 ? "(Ldtc;Ldcc;Ljd;Lexh;)Lexv;" : "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/phys/shapes/CollisionContext;)Lnet/minecraft/world/phys/shapes/VoxelShape;"), "MarrowProxyBlock has getCollisionShape " + is121);
            check(hasMethod(pbm, is121 ? "a" : "useWithoutItem", is121 ? "(Ldtc;Ldcw;Ljd;Lcmx;Lewy;)Lbqr;" : "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"), "MarrowProxyBlock has useWithoutItem " + is121);
            check(hasMethod(pbm, is121 ? "a" : "useItemOn", is121 ? "(Lcuq;Ldtc;Ldcw;Ljd;Lcmx;Lbqq;Lewy;)Lbqt;" : "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"), "MarrowProxyBlock has useItemOn " + is121);
            check(hasMethod(pbm, is121 ? "a" : "setPlacedBy", is121 ? "(Ldcw;Ljd;Ldtc;Lbtn;Lcuq;)V" : "(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/item/ItemStack;)V"), "MarrowProxyBlock has setPlacedBy " + is121);
            check(hasMethod(pbm, is121 ? "a" : "affectNeighborsAfterRemoval", is121 ? "(Ldtc;Ldcw;Ljd;Ldtc;Z)V" : "(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Z)V"), "MarrowProxyBlock has remove hook " + is121);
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
            @Override public int onBlockUse(int id, Object s, Object l, Object p, Object pl, Object h, int t) { hits[0]++; return OUT_CANCEL_EVENT; }
            @Override public int onBlockInteract(int id, Object k, Object s, Object l, Object p, Object pl, Object hn, Object h, int t) { hits[0]++; return OUT_CANCEL_INTERACT; }
            @Override public void onBlockPlace(int id, Object s, Object l, Object p, Object pl, Object st, int t) { hits[0]++; }
            @Override public void onBlockBreak(int id, Object s, Object l, Object p, boolean m, int t) { hits[0]++; }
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
        eq(MarrowBridge.onBlockUse(0, null, null, null, null, null, MC_26_1_2), 0, "onBlockUse gated");
        eq(MarrowBridge.onBlockInteract(0, null, null, null, null, null, null, null, MC_26_1_2), 0, "onBlockInteract gated");
        MarrowBridge.onBlockPlace(0, null, null, null, null, null, MC_26_1_2);
        MarrowBridge.onBlockBreak(0, null, null, null, false, MC_26_1_2);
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
        MarrowBridge.activeHooksMask = HOOK_BLOCK_PLACE | HOOK_BLOCK_BREAK | HOOK_BLOCK_INTERACT;
        eq(MarrowBridge.onBlockUse(1, null, null, null, null, null, MC_26_1_2), OUT_CANCEL_EVENT, "onBlockUse fires");
        MarrowBridge.onBlockPlace(1, null, null, null, null, null, MC_26_1_2);
        MarrowBridge.onBlockBreak(1, null, null, null, false, MC_26_1_2);
        eq(MarrowBridge.onBlockInteract(1, null, null, null, null, null, null, null, MC_26_1_2), OUT_CANCEL_INTERACT, "onBlockInteract fires");
        eq(hits[0], 11, "onBlockUse/Interact/Place/Break all fired");
        MarrowBridge.clearBlockShapes();
        check(Arrays.equals(MarrowBridge.getBlockShapeBox(99), new double[] { 0, 0, 0, 16, 16, 16 }), "default full cube shape box");
        MarrowBridge.registerBlockShape(99, 1, 2, 3, 13, 14, 15);
        check(Arrays.equals(MarrowBridge.getBlockShapeBox(99), new double[] { 1, 2, 3, 13, 14, 15 }), "registered shape box");
        MarrowBridge.clearBlockShapes();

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
        verifyRealJar(trHeadless, prismClientJar("26.1.2"),
            new String[] { "com/mojang/blaze3d/platform/Window", "net/minecraft/client/Minecraft", "net/minecraft/client/renderer/GameRenderer", "com/mojang/blaze3d/pipeline/RenderTarget",
                "net/minecraft/core/registries/BuiltInRegistries", "net/minecraft/server/packs/repository/PackRepository",
                "net/minecraft/server/MinecraftServer", "net/minecraft/server/level/ServerLevel", "net/minecraft/client/multiplayer/ClientLevel",
                "net/minecraft/server/level/ServerPlayerGameMode", "net/minecraft/world/item/BlockItem", "net/minecraft/commands/Commands",
                "net/minecraft/client/gui/screens/Screen", "net/minecraft/client/renderer/fog/FogRenderer", "net/minecraft/client/renderer/chunk/SectionCompiler",
                "net/minecraft/server/players/PlayerList", "net/minecraft/server/network/ServerCommonPacketListenerImpl" });
        verifyRealJar(trHeadless, prismClientJar("1.21.1"),
            new String[] { "fam", "fgo", "ezv", "ger", "gex", "lt", "atp", "aqu", "fzf", "aqw", "cso", "eu", "fod", "net/minecraft/server/MinecraftServer" });
    }

    private static Path prismRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.isBlank()) return Path.of(env);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) return Path.of(appData, "PrismLauncher");
        } else {
            String home = System.getenv("HOME");
            if (home == null || home.isBlank()) home = System.getProperty("user.home", "");
            if (!home.isBlank()) {
                return os.contains("mac")
                    ? Path.of(home, "Library", "Application Support", "PrismLauncher")
                    : Path.of(home, ".local", "share", "PrismLauncher");
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir", "."), "PrismLauncher");
    }

    private static Path prismClientJar(String version) {
        return prismRoot().resolve("libraries").resolve("com").resolve("mojang")
            .resolve("minecraft").resolve(version).resolve("minecraft-" + version + "-client.jar");
    }

    private static void verifyRealJar(MarrowAgent.Transformer tr, Path jar, String[] targets) throws Exception {
        if (!Files.isRegularFile(jar)) return;
        List<java.net.URL> urls = new ArrayList<>();
        urls.add(jar.toUri().toURL());
        Path libs = jar.getParent().getParent().getParent().getParent().getParent();
        if (libs != null && Files.isDirectory(libs)) {
            List<Path> extra = new ArrayList<>();
            try (var s = Files.walk(libs)) {
                s.filter(Files::isRegularFile).forEach(p -> {
                    String rel = libs.relativize(p).toString().replace('\\', '/');
                    if (rel.endsWith(".jar") && !rel.contains("-natives-") && !rel.startsWith("com/mojang/minecraft/")
                        && !rel.startsWith("net/minecraftforge/") && !rel.startsWith("net/fabricmc/") && !rel.startsWith("org/lwjgl/lwjgl/"))
                        extra.add(p);
                });
            }
            extra.sort(Comparator.reverseOrder());
            for (Path p : extra) urls.add(p.toUri().toURL());
        }
        try (JarFile jf = new JarFile(jar.toFile());
             var ucl = new java.net.URLClassLoader(urls.toArray(new java.net.URL[0]), HostSelfTest.class.getClassLoader())) {
            ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                .orElse(ClassHierarchyResolver.defaultResolver())
                .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(CD_Object));
            ClassFile verifier = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
            for (String t : targets) {
                JarEntry je = jf.getJarEntry(t + ".class");
                check(je != null, jar.getFileName() + " contains " + t);
                byte[] orig = jf.getInputStream(je).readAllBytes();
                byte[] out = tr.transform(null, ucl, t, null, null, orig);
                check(out != null, jar.getFileName() + " transformed " + t);
                var errs = verifier.verify(out);
                check(errs.isEmpty(), jar.getFileName() + " verified " + t + (errs.isEmpty() ? "" : ": " + errs.get(0)));
            }
            boolean is121 = jar.getFileName().toString().contains("1.21.1");
            byte[][] gens = { ContentBridge.generateProxyBlock(is121), ContentBridge.generateProxyItem(is121), ContentBridge.generateProxyBlockItem(is121), AdapterRegistry.generateCursorScreen(is121) };
            String[] gNames = { "MarrowProxyBlock", "MarrowProxyItem", "MarrowProxyBlockItem", "MarrowCursorScreen" };
            for (int i = 0; i < gens.length; i++) {
                var errs = verifier.verify(gens[i]);
                check(errs.isEmpty(), jar.getFileName() + " verified generated " + gNames[i] + (errs.isEmpty() ? "" : ": " + errs.get(0)));
            }
            ClassFile cf = ClassFile.of();
            if (is121) {
                checkJarField(jf, cf, "geu", "a", "Ljava/util/Map;");
                checkJarMethod(jf, cf, "gfh", "e", "()Lgfh;");
                checkJarMethod(jf, cf, "gfh", "f", "()Lgfh;");
                checkJarMethod(jf, cf, "dtb$d", "a", "(Ljava/util/function/ToIntFunction;)Ldtb$d;");
                checkJarMethod(jf, cf, "dtb$d", "c", "()Ldtb$d;");
                checkJarMethod(jf, cf, "dte", "c", "(Lduf;)Ljava/lang/Comparable;");
                checkJarField(jf, cf, "dts", "r", "Ldtt;");
                checkJarMethod(jf, cf, "cul$a", "a", "(I)Lcul$a;");
                checkJarMethod(jf, cf, "cul$a", "b", "(I)Lcul$a;");
                checkJarMethod(jf, cf, "cul$a", "a", "(Lcvo;)Lcul$a;");
                checkJarMethod(jf, cf, "cul$a", "a", "()Lcul$a;");
                for (String fn : new String[] { "a", "b", "c", "d" }) checkJarField(jf, cf, "cvo", fn, "Lcvo;");
                checkJarMethod(jf, cf, "cuq", "c", "(Lcuq;Lcuq;)Z");
                check(jf.getJarEntry("net/minecraft/world/item/equipment/Equippable.class") == null, "1.21.1 has no Equippable");
                checkJarField(jf, cf, "csf", "b", "Lcsf$a;");
                checkJarMethod(jf, cf, "dtb", "a", "(Lcuq;Ldtc;Ldcw;Ljd;Lcmx;Lbqq;Lewy;)Lbqt;");
                checkJarField(jf, cf, "bqt", "a", "Lbqt;"); checkJarField(jf, cf, "bqt", "d", "Lbqt;");
                checkJarField(jf, cf, "bqr", "a", "Lbqr;"); checkJarMethod(jf, cf, "ji", "d", "()I");
                checkJarMethod(jf, cf, "bsr", "bW", "()Z"); checkJarMethod(jf, cf, "btn", "eT", "()Lcuq;"); checkJarMethod(jf, cf, "btn", "eU", "()Lcuq;");
                checkJarMethod(jf, cf, "cmx", "fL", "()Z"); checkJarMethod(jf, cf, "cmx", "f", "()Z"); checkJarMethod(jf, cf, "cmx", "a", "(Lcuq;Z)Lcjh;");
                checkJarField(jf, cf, "cmx", "cc", "Lcqw;"); checkJarField(jf, cf, "cmx", "cd", "Lcpu;");
                checkJarMethod(jf, cf, "cpu", "g", "()Lcuq;"); checkJarMethod(jf, cf, "cpu", "b", "(Lcuq;)V"); checkJarMethod(jf, cf, "cpu", "d", "()V");
                checkJarField(jf, cf, "cuq", "l", "Lcuq;"); checkJarMethod(jf, cf, "cuq", "j", "()I"); checkJarMethod(jf, cf, "cuq", "h", "(I)V"); checkJarMethod(jf, cf, "cuq", "d", "()Lkn;");
                checkJarField(jf, cf, "kn", "a", "Lkn;"); checkJarMethod(jf, cf, "kn", "d", "()Z");
                checkJarMethod(jf, cf, "cjh", "<init>", "(Ldcw;DDDLcuq;)V"); checkJarMethod(jf, cf, "cjh", "b", "(I)V");
                checkJarMethod(jf, cf, "aqu", "b", "(Lbsr;)Z"); checkJarMethod(jf, cf, "gex", "b", "(III)V");
            } else {
                check(jf.getJarEntry("net/minecraft/client/renderer/ItemBlockRenderTypes.class") == null, "26.1.2 removed ItemBlockRenderTypes");
                byte[] scOut = tr.transform(null, ucl, "net/minecraft/client/renderer/chunk/SectionCompiler", null, null,
                    jf.getInputStream(jf.getJarEntry("net/minecraft/client/renderer/chunk/SectionCompiler.class")).readAllBytes());
                check(indexOfInvoke(scOut, "compile", "com/marrow/bridge/MarrowBridge", "setActiveRenderLayer") >= 0, "26 SectionCompiler.compile sets layer");
                check(indexOfInvoke(scOut, "compile", "com/marrow/bridge/MarrowBridge", "clearActiveRenderLayer") >= 0, "26 SectionCompiler.compile clears layer");
                check(indexOfInvoke(scOut, "lambda$compile$0", "com/marrow/bridge/MarrowBridge", "activeRenderLayer") >= 0, "26 SectionCompiler.lambda$compile$0 reads layer");
                for (String fn : new String[] { "SOLID", "CUTOUT", "TRANSLUCENT" })
                    checkJarField(jf, cf, "net/minecraft/client/renderer/chunk/ChunkSectionLayer", fn, "Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;");
                checkJarMethod(jf, cf, "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "lightLevel", "(Ljava/util/function/ToIntFunction;)Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/level/block/state/BlockBehaviour$Properties", "noOcclusion", "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/level/block/state/StateHolder", "getValue", "(Lnet/minecraft/world/level/block/state/properties/Property;)Ljava/lang/Comparable;");
                checkJarField(jf, cf, "net/minecraft/world/level/block/state/properties/BlockStateProperties", "LIT", "Lnet/minecraft/world/level/block/state/properties/BooleanProperty;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/Item$Properties", "stacksTo", "(I)Lnet/minecraft/world/item/Item$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/Item$Properties", "durability", "(I)Lnet/minecraft/world/item/Item$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/Item$Properties", "rarity", "(Lnet/minecraft/world/item/Rarity;)Lnet/minecraft/world/item/Item$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/Item$Properties", "fireResistant", "()Lnet/minecraft/world/item/Item$Properties;");
                for (String fn : new String[] { "COMMON", "UNCOMMON", "RARE", "EPIC" })
                    checkJarField(jf, cf, "net/minecraft/world/item/Rarity", fn, "Lnet/minecraft/world/item/Rarity;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/ItemStack", "isSameItemSameComponents", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z");
                check(jf.getJarEntry("net/minecraft/world/item/ArmorItem.class") == null, "26.1.2 removed ArmorItem");
                check(jf.getJarEntry("net/minecraft/core/component/DataComponentType.class") != null, "26.1.2 has DataComponentType");
                checkJarField(jf, cf, "net/minecraft/core/component/DataComponents", "EQUIPPABLE", "Lnet/minecraft/core/component/DataComponentType;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/Item$Properties", "component", "(Lnet/minecraft/core/component/DataComponentType;Ljava/lang/Object;)Lnet/minecraft/world/item/Item$Properties;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/equipment/Equippable", "builder", "(Lnet/minecraft/world/entity/EquipmentSlot;)Lnet/minecraft/world/item/equipment/Equippable$Builder;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/equipment/Equippable", "slot", "()Lnet/minecraft/world/entity/EquipmentSlot;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/equipment/Equippable", "assetId", "()Ljava/util/Optional;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/equipment/Equippable$Builder", "setAsset", "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/world/item/equipment/Equippable$Builder;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/equipment/Equippable$Builder", "build", "()Lnet/minecraft/world/item/equipment/Equippable;");
                checkJarField(jf, cf, "net/minecraft/world/item/equipment/EquipmentAssets", "ROOT_ID", "Lnet/minecraft/resources/ResourceKey;");
                for (String fn : new String[] { "HEAD", "CHEST", "LEGS", "FEET" })
                    checkJarField(jf, cf, "net/minecraft/world/entity/EquipmentSlot", fn, "Lnet/minecraft/world/entity/EquipmentSlot;");
                checkJarMethod(jf, cf, "net/minecraft/resources/Identifier", "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;");
                checkJarMethod(jf, cf, "net/minecraft/resources/ResourceKey", "create", "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;");
                checkJarMethod(jf, cf, "net/minecraft/world/level/block/state/BlockBehaviour", "useItemOn", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;");
                checkJarField(jf, cf, "net/minecraft/world/InteractionResult", "SUCCESS", "Lnet/minecraft/world/InteractionResult$Success;");
                checkJarField(jf, cf, "net/minecraft/world/InteractionResult", "TRY_WITH_EMPTY_HAND", "Lnet/minecraft/world/InteractionResult$TryEmptyHandInteraction;");
                checkJarMethod(jf, cf, "net/minecraft/core/Direction", "get3DDataValue", "()I");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/LivingEntity", "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/LivingEntity", "getOffhandItem", "()Lnet/minecraft/world/item/ItemStack;");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/player/Player", "hasInfiniteMaterials", "()Z");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/player/Player", "isCreative", "()Z");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/player/Player", "drop", "(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/entity/item/ItemEntity;");
                checkJarField(jf, cf, "net/minecraft/world/entity/player/Player", "inventoryMenu", "Lnet/minecraft/world/inventory/InventoryMenu;");
                checkJarField(jf, cf, "net/minecraft/world/entity/player/Player", "containerMenu", "Lnet/minecraft/world/inventory/AbstractContainerMenu;");
                checkJarMethod(jf, cf, "net/minecraft/world/inventory/AbstractContainerMenu", "getCarried", "()Lnet/minecraft/world/item/ItemStack;");
                checkJarMethod(jf, cf, "net/minecraft/world/inventory/AbstractContainerMenu", "setCarried", "(Lnet/minecraft/world/item/ItemStack;)V");
                checkJarMethod(jf, cf, "net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V");
                checkJarField(jf, cf, "net/minecraft/world/item/ItemStack", "EMPTY", "Lnet/minecraft/world/item/ItemStack;");
                checkJarMethod(jf, cf, "net/minecraft/world/item/ItemInstance", "getMaxStackSize", "()I");
                checkJarMethod(jf, cf, "net/minecraft/world/item/ItemStack", "shrink", "(I)V");
                checkJarMethod(jf, cf, "net/minecraft/world/item/ItemStack", "getComponentsPatch", "()Lnet/minecraft/core/component/DataComponentPatch;");
                checkJarField(jf, cf, "net/minecraft/core/component/DataComponentPatch", "EMPTY", "Lnet/minecraft/core/component/DataComponentPatch;");
                checkJarMethod(jf, cf, "net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/item/ItemEntity", "<init>", "(Lnet/minecraft/world/level/Level;DDDLnet/minecraft/world/item/ItemStack;)V");
                checkJarMethod(jf, cf, "net/minecraft/world/entity/item/ItemEntity", "setPickUpDelay", "(I)V");
                checkJarMethod(jf, cf, "net/minecraft/server/level/ServerLevel", "addFreshEntity", "(Lnet/minecraft/world/entity/Entity;)Z");
                checkJarMethod(jf, cf, "net/minecraft/client/renderer/LevelRenderer", "setSectionDirty", "(III)V");
            }
        }
    }
    private static void checkJarMethod(JarFile jf, ClassFile cf, String cls, String m, String d) throws IOException {
        JarEntry e = jf.getJarEntry(cls + ".class"); check(e != null, jf.getName() + " has " + cls);
        check(hasMethod(cf.parse(jf.getInputStream(e).readAllBytes()), m, d), cls + "." + m + d);
    }
    private static void checkJarField(JarFile jf, ClassFile cf, String cls, String f, String d) throws IOException {
        JarEntry e = jf.getJarEntry(cls + ".class"); check(e != null, jf.getName() + " has " + cls);
        boolean ok = cf.parse(jf.getInputStream(e).readAllBytes()).fields().stream().anyMatch(fm -> fm.fieldName().stringValue().equals(f) && fm.fieldType().stringValue().equals(d));
        check(ok, cls + "." + f + ":" + d);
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

    private static void pushCmd(NativeRuntime rt, int op, int flags, byte[] p) {
        long w = rt.cmdRing.get(LONG_LE, RING_WRITE_OFF);
        int len = p != null ? p.length : 0, aligned = (len + 7) & ~7;
        if (w + 8L + aligned > CMD_DATA_BYTES) {
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + w, (short) CMD_WRAP);
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + w + 2L, (short) 0);
            rt.cmdRing.set(INT_LE, RING_DATA_OFF + w + 4L, 0);
            w = 0L;
        }
        long off = RING_DATA_OFF + w;
        rt.cmdRing.set(SHORT_LE, off, (short) op);
        rt.cmdRing.set(SHORT_LE, off + 2L, (short) flags);
        rt.cmdRing.set(INT_LE, off + 4L, len);
        if (len > 0) MemorySegment.copy(p, 0, rt.cmdRing, JAVA_BYTE, off + 8L, len);
        rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, w + 8L + aligned);
    }

    private static boolean hasMethod(ClassModel cm, String name, String desc) {
        return cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals(name) && m.methodType().stringValue().equals(desc));
    }

    private static byte[] buildBlocksMcnt(String[] ids, int[] stateBits, int[] flags) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] sOff = new int[ids.length], sLen = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            sOff[i] = pool.size();
            byte[] b = ids[i].getBytes(java.nio.charset.StandardCharsets.UTF_8);
            pool.writeBytes(b); sLen[i] = b.length;
        }
        int blkOff = ClotContentReader.HEADER_AND_DIR_BYTES, poolOff = blkOff + ids.length * 48;
        byte[] pb = pool.toByteArray();
        int total = (poolOff + pb.length + 7) & ~7;
        var bb = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ClotContentReader.MAGIC).putInt(4, ClotContentReader.VERSION).putInt(12, ClotContentReader.TABLE_COUNT);
        bb.putLong(16, total).putInt(24, poolOff).putInt(28, pb.length);
        for (int t = 0; t < ClotContentReader.TABLE_COUNT; t++)
            bb.putInt(64 + t * 16 + 8, ClotContentReader.EXPECTED_STRIDES[t]);
        bb.putInt(64, blkOff).putInt(68, ids.length);
        for (int i = 0; i < ids.length; i++) {
            int a = blkOff + i * 48;
            bb.putLong(a, xxh64(ids[i])).putInt(a + 8, sOff[i]).putInt(a + 12, sLen[i]);
            bb.putFloat(a + 16, 2.0f).putFloat(a + 20, 6.0f).putShort(a + 30, (short) stateBits[i]);
            bb.putInt(a + 32, flags != null ? flags[i] : ClotContentReader.BLK_OPAQUE);
        }
        bb.position(poolOff); bb.put(pb);
        return bb.array();
    }

    private static byte[] buildContentMcnt(String[] bIds, int[] bState, int[] bFlags, int[] bLight, int[] bLayer, String[] iIds, int[] iStack, int[] iDur, int[] iRar, int[] iCat, int[] iFlags) {
        return buildContentMcnt(bIds, bState, bFlags, bLight, bLayer, iIds, iStack, iDur, iRar, iCat, iFlags, null);
    }
    private static byte[] buildContentMcnt(String[] bIds, int[] bState, int[] bFlags, int[] bLight, int[] bLayer, String[] iIds, int[] iStack, int[] iDur, int[] iRar, int[] iCat, int[] iFlags, int[] iArmor) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int nb = bIds.length, ni = iIds.length;
        int[] bo = new int[nb], bl = new int[nb], io = new int[ni], il = new int[ni];
        for (int i = 0; i < nb; i++) { bo[i] = pool.size(); byte[] u = bIds[i].getBytes(java.nio.charset.StandardCharsets.UTF_8); pool.writeBytes(u); bl[i] = u.length; }
        for (int i = 0; i < ni; i++) { io[i] = pool.size(); byte[] u = iIds[i].getBytes(java.nio.charset.StandardCharsets.UTF_8); pool.writeBytes(u); il[i] = u.length; }
        int blkOff = ClotContentReader.HEADER_AND_DIR_BYTES, itmOff = blkOff + nb * 48, poolOff = itmOff + ni * 88;
        byte[] pb = pool.toByteArray(); int total = (poolOff + pb.length + 7) & ~7;
        var bb = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, ClotContentReader.MAGIC).putInt(4, ClotContentReader.VERSION).putInt(12, ClotContentReader.TABLE_COUNT);
        bb.putLong(16, total).putInt(24, poolOff).putInt(28, pb.length);
        for (int t = 0; t < ClotContentReader.TABLE_COUNT; t++) bb.putInt(64 + t * 16 + 8, ClotContentReader.EXPECTED_STRIDES[t]);
        bb.putInt(64, blkOff).putInt(68, nb).putInt(64 + 16, itmOff).putInt(64 + 20, ni);
        for (int i = 0; i < nb; i++) {
            int a = blkOff + i * 48;
            bb.putLong(a, xxh64(bIds[i])).putInt(a + 8, bo[i]).putInt(a + 12, bl[i]).putFloat(a + 16, 2f).putFloat(a + 20, 6f);
            bb.put(a + 24, (byte) bLight[i]).put(a + 26, (byte) bLayer[i]).putShort(a + 30, (short) bState[i]).putInt(a + 32, bFlags[i]);
        }
        for (int i = 0; i < ni; i++) {
            int a = itmOff + i * 88;
            bb.putLong(a, xxh64(iIds[i])).putInt(a + 8, io[i]).putInt(a + 12, il[i]);
            bb.putShort(a + 16, (short) iStack[i]).putInt(a + 20, iDur[i]).put(a + 24, (byte) iRar[i]).put(a + 25, (byte) iCat[i]).put(a + 27, (byte) (iArmor != null ? iArmor[i] : 0)).putInt(a + 60, iFlags[i]);
        }
        bb.position(poolOff); bb.put(pb); return bb.array();
    }

    private static NativeRuntime mockClotRuntime(Path tmp, byte[] mcnt) throws Throwable {
        NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
        MethodHandle mh = java.lang.invoke.MethodHandles.lookup().findStatic(
            HostSelfTest.class, "mockQuery",
            java.lang.invoke.MethodType.methodType(long.class, byte[].class, long.class, long.class, MemorySegment.class, long.class)
        ).bindTo(mcnt);
        for (String fn : new String[] { "bound", "clotLoaded", "initialized" }) {
            var f = NativeRuntime.class.getDeclaredField(fn); f.setAccessible(true); f.setBoolean(rt, true);
        }
        var fq = NativeRuntime.class.getDeclaredField("fnQuery"); fq.setAccessible(true); fq.set(rt, mh);
        return rt;
    }

    private static long mockQuery(byte[] mcnt, long kind, long arg, MemorySegment out, long outLen) {
        if (kind != QUERY_CLOT_SECTION || arg != SECT_CONTENT_DEFS || mcnt == null) return 0L;
        if (outLen <= 0L) return mcnt.length;
        int n = (int) Math.min(mcnt.length, outLen);
        MemorySegment.copy(mcnt, 0, out, JAVA_BYTE, 0L, n);
        return n;
    }

    private static void testWave8HostVerbsAndVirtualInput(Path tmp) throws Throwable {
        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        long prevMask = MarrowBridge.activeHooksMask;
        try {
            runWave8Suite26(tmp);
            runWave8Suite121(tmp);
        } finally {
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.activeHooksMask = prevMask;
            MarrowBridge.clearBlockShapes();
            MarrowBridge.hasRenderLayers = false;
            MarrowBridge.clearActiveRenderLayer(1);
        }
    }

    private static void runWave8Suite26(Path tmp) throws Throwable {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("net/minecraft/core/BlockPos.java", "package net.minecraft.core; public record BlockPos(int x, int y, int z) { public long asLong() { return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL); } }");
        s.put("net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { DOWN, UP, NORTH, SOUTH, WEST, EAST; }");
        s.put("net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String ns, String path) { public static Identifier parse(String s) { return tryParse(s); } public static Identifier tryParse(String s) { int i = s.indexOf(':'); return i < 0 ? new Identifier(\"minecraft\", s) : new Identifier(s.substring(0,i), s.substring(i+1)); } public static Identifier fromNamespaceAndPath(String n, String p) { return new Identifier(n, p); } public String getNamespace() { return ns; } public String getPath() { return path; } @Override public String toString() { return ns + ':' + path; } }");
        s.put("net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public record ResourceKey<T>(Identifier reg, Identifier id) { public ResourceKey(Identifier id) { this(null, id); } public static <T> ResourceKey<T> create(ResourceKey<?> r, Identifier i) { return new ResourceKey<>(r != null ? r.id() : null, i); } public Identifier registry() { return reg; } public Identifier identifier() { return id; } }");
        s.put("net/minecraft/core/component/DataComponentType.java", "package net.minecraft.core.component; public interface DataComponentType<T> {}");
        s.put("net/minecraft/core/component/DataComponents.java", "package net.minecraft.core.component; import net.minecraft.world.item.equipment.Equippable; public class DataComponents { public static final DataComponentType<Equippable> EQUIPPABLE = new DataComponentType<>() {}; }");
        s.put("net/minecraft/world/entity/EquipmentSlot.java", "package net.minecraft.world.entity; public enum EquipmentSlot { MAINHAND, OFFHAND, FEET, LEGS, CHEST, HEAD, BODY, SADDLE }");
        s.put("net/minecraft/world/item/equipment/EquipmentAsset.java", "package net.minecraft.world.item.equipment; public class EquipmentAsset {}");
        s.put("net/minecraft/world/item/equipment/EquipmentAssets.java", "package net.minecraft.world.item.equipment; import net.minecraft.resources.*; public interface EquipmentAssets { ResourceKey<Object> ROOT_ID = new ResourceKey<>(Identifier.parse(\"minecraft:root\"), Identifier.parse(\"minecraft:equipment_asset\")); }");
        s.put("net/minecraft/world/item/equipment/Equippable.java", "package net.minecraft.world.item.equipment; import java.util.Optional; import net.minecraft.resources.ResourceKey; import net.minecraft.world.entity.EquipmentSlot; public record Equippable(EquipmentSlot slot, Optional<ResourceKey<EquipmentAsset>> assetId) { public static Builder builder(EquipmentSlot s) { return new Builder(s); } public static class Builder { private final EquipmentSlot slot; private Optional<ResourceKey<EquipmentAsset>> assetId = Optional.empty(); Builder(EquipmentSlot s) { this.slot = s; } public Builder setAsset(ResourceKey<EquipmentAsset> k) { this.assetId = Optional.of(k); return this; } public Equippable build() { return new Equippable(slot, assetId); } } }");
        s.put("net/minecraft/core/registries/Registries.java", "package net.minecraft.core.registries; import net.minecraft.resources.*; public class Registries { public static final ResourceKey<Object> BLOCK = new ResourceKey<>(Identifier.parse(\"minecraft:block\")); public static final ResourceKey<Object> ITEM = new ResourceKey<>(Identifier.parse(\"minecraft:item\")); }");
        s.put("net/minecraft/core/IdMap.java", "package net.minecraft.core; public interface IdMap<T> extends Iterable<T> { int getId(T v); T byId(int id); }");
        s.put("net/minecraft/core/IdMapper.java", "package net.minecraft.core; import java.util.*; public class IdMapper<T> { public final List<T> list = new ArrayList<>(); public int getId(T v) { return list.indexOf(v); } public void add(T v) { list.add(v); } }");
        s.put("net/minecraft/core/Registry.java", "package net.minecraft.core; import net.minecraft.resources.*; public interface Registry<T> extends IdMap<T> { boolean containsKey(Identifier id); T getValue(Identifier id); Identifier getKey(T v); void put(Identifier id, T v); static <V, T extends V> T register(Registry<V> r, ResourceKey<V> k, T v) { r.put(k.identifier(), v); return v; } }");
        s.put("net/minecraft/core/SimpleReg.java", "package net.minecraft.core; import java.util.*; import net.minecraft.resources.*; public class SimpleReg<T> implements Registry<T> { public final List<T> list = new ArrayList<>(); public final Map<String, T> map = new LinkedHashMap<>(); public final Map<T, Identifier> rev = new IdentityHashMap<>(); public void put(Identifier id, T v) { map.put(id.toString(), v); rev.put(v, id); if (!list.contains(v)) list.add(v); } public boolean containsKey(Identifier id) { return map.containsKey(id.toString()); } public T getValue(Identifier id) { return map.get(id.toString()); } public Identifier getKey(T v) { return rev.get(v); } public int getId(T v) { return list.indexOf(v); } public T byId(int i) { return (i >= 0 && i < list.size()) ? list.get(i) : null; } public Iterator<T> iterator() { return list.iterator(); } }");
        s.put("net/minecraft/world/level/block/state/properties/Property.java", "package net.minecraft.world.level.block.state.properties; import java.util.*; public class Property<T extends Comparable<T>> { public final String name; public final List<T> vals; public Property(String n, List<T> v) { name = n; vals = v; } }");
        s.put("net/minecraft/world/level/block/state/properties/BlockStateProperties.java", "package net.minecraft.world.level.block.state.properties; import java.util.*; import net.minecraft.core.Direction; public class BlockStateProperties { public static final Property<Direction> FACING = new Property<>(\"facing\", List.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST, Direction.UP, Direction.DOWN)); public static final Property<Direction> HORIZONTAL_FACING = new Property<>(\"facing\", List.of(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST)); public static final Property<Boolean> LIT = new Property<>(\"lit\", List.of(Boolean.TRUE, Boolean.FALSE)); public static final Property<Boolean> POWERED = new Property<>(\"powered\", List.of(Boolean.TRUE, Boolean.FALSE)); public static final Property<Boolean> WATERLOGGED = new Property<>(\"waterlogged\", List.of(Boolean.TRUE, Boolean.FALSE)); }");
        s.put("net/minecraft/world/level/block/state/StateDefinition.java", "package net.minecraft.world.level.block.state; import java.util.*; import net.minecraft.world.level.block.state.properties.Property; public class StateDefinition<O, S> { public final List<Property<?>> props; public final List<BlockState> states = new ArrayList<>(); public StateDefinition(O owner, List<Property<?>> ps) { props = ps; List<Map<Property<?>, Comparable<?>>> acc = new ArrayList<>(); acc.add(new LinkedHashMap<>()); for (Property<?> p : ps) { List<Map<Property<?>, Comparable<?>>> next = new ArrayList<>(); for (var m : acc) for (var v : p.vals) { var nm = new LinkedHashMap<>(m); nm.put(p, (Comparable<?>) v); next.add(nm); } acc = next; } for (var m : acc) states.add(new BlockState(owner, m)); } public List<BlockState> getPossibleStates() { return states; } public BlockState any() { return states.get(0); } public static class Builder<O, S> { public final List<Property<?>> added = new ArrayList<>(); private final Set<String> names = new HashSet<>(); public Builder<O, S> add(Property<?>... ps) { for (Property<?> p : ps) { if (!names.add(p.name)) throw new IllegalArgumentException(\"dup: \" + p.name); added.add(p); } return this; } } }");
        s.put("net/minecraft/world/phys/shapes/VoxelShape.java", "package net.minecraft.world.phys.shapes; public record VoxelShape(double x0, double y0, double z0, double x1, double y1, double z1) {}");
        s.put("net/minecraft/world/phys/shapes/CollisionContext.java", "package net.minecraft.world.phys.shapes; public interface CollisionContext {}");
        s.put("net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter {}");
        s.put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level {}");
        s.put("net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; public class LivingEntity { public int id = 3; public int getId() { return id; } }");
        s.put("net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; import net.minecraft.world.entity.LivingEntity; public class Player extends LivingEntity {}");
        s.put("net/minecraft/world/phys/BlockHitResult.java", "package net.minecraft.world.phys; import net.minecraft.core.*; public record BlockHitResult(BlockPos pos, Direction dir) { public BlockPos getBlockPos() { return pos; } public Direction getDirection() { return dir; } }");
        s.put("net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public interface InteractionResult { final class Success implements InteractionResult {} final class Fail implements InteractionResult {} final class Pass implements InteractionResult {} Success SUCCESS = new Success(); Success CONSUME = new Success(); Fail FAIL = new Fail(); Pass PASS = new Pass(); }");
        s.put("net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; import java.util.*; import net.minecraft.world.level.block.Block; import net.minecraft.world.level.block.state.properties.Property; import net.minecraft.world.phys.shapes.VoxelShape; public class BlockState { public final Object block; public final Map<Property<?>, Comparable<?>> vals; public int initCacheCount, light; public VoxelShape cachedShape; public BlockState(Object b, Map<Property<?>, Comparable<?>> v) { block = b; vals = v; } public Block getBlock() { return (Block) block; } public Comparable<?> getValue(Property<?> p) { Comparable<?> v = vals.get(p); if (v == null) throw new IllegalArgumentException(p.name); return v; } public BlockState setValue(Property<?> p, Comparable<?> v) { var m = new LinkedHashMap<>(vals); m.put(p, v); if (block instanceof Block b && b.getStateDefinition() != null) for (BlockState s : b.getStateDefinition().getPossibleStates()) if (s.vals.equals(m)) return s; return new BlockState(block, m); } public void initCache() { initCacheCount++; if (block instanceof Block b) cachedShape = b.probeShape(this); } }");
        s.put("net/minecraft/world/level/block/state/BlockBehaviour.java", "package net.minecraft.world.level.block.state; import java.util.function.ToIntFunction; import net.minecraft.resources.ResourceKey; public class BlockBehaviour { public static class Properties { public boolean noOcc; @SuppressWarnings(\"unchecked\") public ToIntFunction<Object> lightFn; public static Properties of() { return new Properties(); } public Properties strength(float a, float b) { return this; } @SuppressWarnings(\"unchecked\") public Properties lightLevel(ToIntFunction<?> f) { lightFn = (ToIntFunction<Object>) f; return this; } public Properties noOcclusion() { noOcc = true; return this; } public Properties requiresCorrectToolForDrops() { return this; } public Properties setId(ResourceKey<?> k) { return this; } } }");
        s.put("net/minecraft/world/WorldlyContainer.java", "package net.minecraft.world; public interface WorldlyContainer {}");
        s.put("net/minecraft/world/WorldlyContainerHolder.java", "package net.minecraft.world; import net.minecraft.core.BlockPos; import net.minecraft.world.level.LevelAccessor; import net.minecraft.world.level.block.state.BlockState; public interface WorldlyContainerHolder { WorldlyContainer getContainer(BlockState s, LevelAccessor l, BlockPos p); }");
        s.put("net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor {}");
        s.put("net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}");
        s.put("net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; import java.util.*; import net.minecraft.core.*; import net.minecraft.server.level.ServerLevel; import net.minecraft.world.InteractionResult; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.player.Player; import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.*; import net.minecraft.world.level.block.state.*; import net.minecraft.world.phys.BlockHitResult; import net.minecraft.world.phys.shapes.*; public class Block { public static final IdMapper<BlockState> BLOCK_STATE_REGISTRY = new IdMapper<>(); public static final Map<Integer, BlockState> STATES_BY_ID = new HashMap<>(); public static int boxCalls; protected final StateDefinition<Block, BlockState> stateDefinition; private BlockState defaultBlockState; public final String tag; public final boolean noOcc; public int superPlaced, superRemoved; public Block(BlockBehaviour.Properties p) { this(p, \"custom\"); } public Block(BlockBehaviour.Properties p, String t) { tag = t; noOcc = p.noOcc; var b = new StateDefinition.Builder<Block, BlockState>(); createBlockStateDefinition(b); stateDefinition = new StateDefinition<>(this, b.added); if (p.lightFn != null) for (BlockState st : stateDefinition.getPossibleStates()) st.light = p.lightFn.applyAsInt(st); defaultBlockState = stateDefinition.any(); } protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) {} public StateDefinition<Block, BlockState> getStateDefinition() { return stateDefinition; } protected final void registerDefaultState(BlockState s) { defaultBlockState = s; } public final BlockState defaultBlockState() { return defaultBlockState; } public static BlockState stateById(int id) { return STATES_BY_ID.get(id); } public static VoxelShape box(double a, double b, double c, double d, double e, double f) { boxCalls++; return new VoxelShape(a, b, c, d, e, f); } public VoxelShape probeShape(BlockState s) { return getShape(s, null, null, null); } public VoxelShape probeCollision(BlockState s) { return getCollisionShape(s, null, null, null); } public InteractionResult probeUse(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) { return useWithoutItem(s, l, p, pl, h); } public void probeRemove(BlockState s, ServerLevel l, BlockPos p, boolean m) { affectNeighborsAfterRemoval(s, l, p, m); } protected VoxelShape getShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext c) { return null; } protected VoxelShape getCollisionShape(BlockState s, BlockGetter l, BlockPos p, CollisionContext c) { return null; } protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) { return InteractionResult.PASS; } public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity e, ItemStack i) { superPlaced++; } protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) { superRemoved++; } }");
        s.put("net/minecraft/world/item/Rarity.java", "package net.minecraft.world.item; public enum Rarity { COMMON, UNCOMMON, RARE, EPIC }");
        s.put("net/minecraft/world/item/Item.java", "package net.minecraft.world.item; import java.util.*; import net.minecraft.core.component.DataComponentType; import net.minecraft.resources.ResourceKey; public class Item { public final Properties props; public Item(Properties p) { if (p.dur > 0 && p.max > 1) throw new IllegalStateException(\"damageable+stackable\"); this.props = p; } public static class Properties { public int max = 64, dur; public Rarity rar = Rarity.COMMON; public boolean fire; public final Map<Object, Object> comps = new LinkedHashMap<>(); public Properties() {} public Properties stacksTo(int n) { max = n; return this; } public Properties durability(int d) { dur = d; max = 1; return this; } public Properties rarity(Rarity r) { rar = r; return this; } public Properties fireResistant() { fire = true; return this; } public <T> Properties component(DataComponentType<T> t, T v) { comps.put(t, v); return this; } public Properties setId(ResourceKey<?> k) { return this; } public Properties useBlockDescriptionPrefix() { return this; } } }");
        s.put("net/minecraft/world/item/BlockItem.java", "package net.minecraft.world.item; import net.minecraft.world.level.block.Block; public class BlockItem extends Item { public BlockItem(Block b, Properties p) { super(p); } }");
        s.put("net/minecraft/core/particles/ParticleOptions.java", "package net.minecraft.core.particles; public interface ParticleOptions { String id(); }");
        s.put("net/minecraft/core/particles/SimpleParticleType.java", "package net.minecraft.core.particles; public record SimpleParticleType(String id) implements ParticleOptions {}");
        s.put("net/minecraft/core/registries/BuiltInRegistries.java", "package net.minecraft.core.registries; import net.minecraft.core.*; import net.minecraft.core.particles.*; import net.minecraft.resources.Identifier; import net.minecraft.world.item.Item; import net.minecraft.world.level.block.Block; import net.minecraft.world.level.block.state.BlockBehaviour; public class BuiltInRegistries { public static final SimpleReg<Block> BLOCK = new SimpleReg<>(); public static final SimpleReg<Item> ITEM = new SimpleReg<>(); public static final SimpleReg<ParticleOptions> PARTICLE_TYPE = new SimpleReg<>(); static { var air = new Block(BlockBehaviour.Properties.of(), \"minecraft:air\"); var stone = new Block(BlockBehaviour.Properties.of(), \"minecraft:stone\"); var node = new Block(BlockBehaviour.Properties.of(), \"laserio:laser_node\"); BLOCK.put(Identifier.parse(\"minecraft:air\"), air); BLOCK.put(Identifier.parse(\"minecraft:stone\"), stone); BLOCK.put(Identifier.parse(\"laserio:laser_node\"), node); Block.STATES_BY_ID.put(42, stone.defaultBlockState()); PARTICLE_TYPE.put(Identifier.parse(\"minecraft:flame\"), new SimpleParticleType(\"flame\")); PARTICLE_TYPE.put(Identifier.parse(\"minecraft:smoke\"), new SimpleParticleType(\"smoke\")); } }");
        s.put("net/minecraft/commands/CommandSourceStack.java", "package net.minecraft.commands; public class CommandSourceStack { public final boolean suppressed; public CommandSourceStack(boolean s) { suppressed = s; } public CommandSourceStack withSuppressedOutput() { return new CommandSourceStack(true); } }");
        s.put("net/minecraft/commands/Commands.java", "package net.minecraft.commands; import java.util.*; public class Commands { public final List<String> cmds = new ArrayList<>(); public final List<Boolean> sup = new ArrayList<>(); public void performPrefixedCommand(CommandSourceStack s, String c) { cmds.add(c); sup.add(s.suppressed); } }");
        s.put("net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; import java.util.*; import net.minecraft.core.BlockPos; import net.minecraft.core.particles.ParticleOptions; import net.minecraft.resources.*; import net.minecraft.world.level.Level; import net.minecraft.world.level.block.state.BlockState; public class ServerLevel extends Level { public final String dim; public final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>(); public final Map<BlockPos, Integer> flags = new LinkedHashMap<>(); public final List<BlockPos> removed = new ArrayList<>(); public final List<String> particles = new ArrayList<>(); public ServerLevel(String d) { dim = d; } public ResourceKey<ServerLevel> dimension() { return new ResourceKey<>(Identifier.parse(dim)); } public boolean setBlock(BlockPos p, BlockState s, int f) { blocks.put(p, s); flags.put(p, f); return true; } public boolean removeBlock(BlockPos p, boolean m) { blocks.remove(p); removed.add(p); return true; } public int sendParticles(ParticleOptions o, double x, double y, double z, int c, double dx, double dy, double dz, double spd) { particles.add(o.id() + \":\" + c + \"@\" + (int)x); return c; } }");
        s.put("net/minecraft/server/level/ServerPlayer.java", "package net.minecraft.server.level; import java.util.Set; public class ServerPlayer { public final int id; public ServerLevel lvl; public double x, y, z; public float yaw = 12f, pitch = -5f; public boolean lastResetCam; public ServerPlayer(int id, ServerLevel l) { this.id = id; lvl = l; } public int getId() { return id; } public ServerLevel level() { return lvl; } public float getYRot() { return yaw; } public float getXRot() { return pitch; } public boolean teleportTo(ServerLevel l, double x, double y, double z, Set<?> rel, float yw, float pt, boolean rc) { lvl = l; this.x = x; this.y = y; this.z = z; yaw = yw; pitch = pt; lastResetCam = rc; return true; } }");
        s.put("net/minecraft/server/players/PlayerList.java", "package net.minecraft.server.players; import java.util.*; import net.minecraft.server.level.ServerPlayer; public class PlayerList { public final List<ServerPlayer> list; public PlayerList(List<ServerPlayer> l) { list = l; } public List<ServerPlayer> getPlayers() { return list; } }");
        s.put("net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public record Component(String text) { public static Component empty() { return new Component(\"\"); } public static Component literal(String s) { return new Component(s); } }");
        s.put("net/minecraft/client/gui/GuiGraphicsExtractor.java", "package net.minecraft.client.gui; public class GuiGraphicsExtractor {}");
        s.put("net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.network.chat.Component; public class Screen { public Screen(Component c) {} public boolean isPauseScreen() { return true; } public void extractBackground(GuiGraphicsExtractor g, int a, int b, float c) { throw new AssertionError(\"bg\"); } protected void extractBlurredBackground(GuiGraphicsExtractor g) { throw new AssertionError(\"blur\"); } }");
        s.put("net/minecraft/client/KeyMapping.java", "package net.minecraft.client; public class KeyMapping { public boolean down; public void setDown(boolean d) { down = d; } }");
        s.put("net/minecraft/client/Options.java", "package net.minecraft.client; public class Options { public boolean pauseOnLostFocus = true; public final KeyMapping keyUp = new KeyMapping(), keyDown = new KeyMapping(), keyLeft = new KeyMapping(), keyRight = new KeyMapping(), keyJump = new KeyMapping(), keyShift = new KeyMapping(), keySprint = new KeyMapping(), keyAttack = new KeyMapping(), keyUse = new KeyMapping(); }");
        s.put("net/minecraft/world/entity/player/Inventory.java", "package net.minecraft.world.entity.player; public class Inventory { public int selected; public void setSelectedSlot(int s) { if (s < 0 || s >= 9) throw new IllegalArgumentException(); selected = s; } }");
        s.put("net/minecraft/world/entity/player/Abilities.java", "package net.minecraft.world.entity.player; public class Abilities { public boolean mayfly, flying; public float flySpeed = 0.05f; public void setFlyingSpeed(float f) { flySpeed = f; } }");
        s.put("net/minecraft/client/player/LocalPlayer.java", "package net.minecraft.client.player; import net.minecraft.world.entity.player.*; public class LocalPlayer { public final Inventory inv = new Inventory(); public final Abilities ab = new Abilities(); public float yaw, pitch, headYaw; public double vx, vy, vz; public Inventory getInventory() { return inv; } public Abilities getAbilities() { return ab; } public void setYRot(float y) { yaw = y; } public void setXRot(float x) { pitch = x; } public void setYHeadRot(float h) { headYaw = h; } public void setDeltaMovement(double x, double y, double z) { vx = x; vy = y; vz = z; } }");
        s.put("net/minecraft/client/multiplayer/ClientLevel.java", "package net.minecraft.client.multiplayer; import java.util.*; import net.minecraft.core.particles.ParticleOptions; public class ClientLevel { public final List<String> particles = new ArrayList<>(); public void addParticle(ParticleOptions o, double x, double y, double z, double vx, double vy, double vz) { particles.add(o.id() + \"@\" + (int)x); } }");
        s.put("net/minecraft/client/multiplayer/ClientPacketListener.java", "package net.minecraft.client.multiplayer; import java.util.*; public class ClientPacketListener { public final List<String> sent = new ArrayList<>(); public void sendCommand(String c) { sent.add(c); } }");
        s.put("net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES(\"assets\"), SERVER_DATA(\"data\"); final String d; PackType(String d) { this.d = d; } public String getDirectory() { return d; } }");
        s.put("net/minecraft/server/packs/resources/IoSupplier.java", "package net.minecraft.server.packs.resources; import java.io.IOException; public interface IoSupplier<T> { T get() throws IOException; }");
        s.put("net/minecraft/server/packs/PackResources.java", "package net.minecraft.server.packs; import java.io.*; import java.util.*; import java.util.function.BiConsumer; import net.minecraft.resources.Identifier; import net.minecraft.server.packs.resources.IoSupplier; public interface PackResources extends AutoCloseable { interface ResourceOutput extends BiConsumer<Identifier, IoSupplier<InputStream>> {} IoSupplier<InputStream> getRootResource(String... n); IoSupplier<InputStream> getResource(PackType t, Identifier id); void listResources(PackType t, String ns, String pfx, ResourceOutput out); Set<String> getNamespaces(PackType t); <T> T getMetadataSection(Object m); Object location(); String packId(); Optional<?> knownPackInfo(); void close(); }");
        s.put("net/minecraft/server/packs/repository/PackSource.java", "package net.minecraft.server.packs.repository; public enum PackSource { BUILT_IN }");
        s.put("net/minecraft/server/packs/PackLocationInfo.java", "package net.minecraft.server.packs; import java.util.Optional; import net.minecraft.network.chat.Component; import net.minecraft.server.packs.repository.PackSource; public record PackLocationInfo(String id, Component title, PackSource src, Optional<?> known) {}");
        s.put("net/minecraft/server/packs/PackSelectionConfig.java", "package net.minecraft.server.packs; import net.minecraft.server.packs.repository.Pack; public record PackSelectionConfig(boolean required, Pack.Position pos, boolean fixed) {}");
        s.put("net/minecraft/util/InclusiveRange.java", "package net.minecraft.util; public record InclusiveRange<T extends Comparable<T>>(T min, T max) {}");
        s.put("net/minecraft/server/packs/metadata/pack/PackMetadataSection.java", "package net.minecraft.server.packs.metadata.pack; import net.minecraft.network.chat.Component; import net.minecraft.util.InclusiveRange; public record PackMetadataSection(Component desc, InclusiveRange<Integer> fmt) { public static final Object CLIENT_TYPE = new Object(), SERVER_TYPE = new Object(), FALLBACK_TYPE = new Object(); }");
        s.put("net/minecraft/WorldVersion.java", "package net.minecraft; import net.minecraft.server.packs.PackType; public interface WorldVersion { Integer packVersion(PackType t); }");
        s.put("net/minecraft/SharedConstants.java", "package net.minecraft; import net.minecraft.server.packs.PackType; public class SharedConstants { public static WorldVersion getCurrentVersion() { return t -> t == PackType.SERVER_DATA ? 71 : 55; } }");
        s.put("net/minecraft/server/packs/repository/Pack.java", "package net.minecraft.server.packs.repository; import net.minecraft.server.packs.*; import net.minecraft.server.packs.metadata.pack.PackMetadataSection; public record Pack(PackLocationInfo loc, ResourcesSupplier sup, PackType pt, PackSelectionConfig sel) { public enum Position { TOP, BOTTOM } public interface ResourcesSupplier { PackResources openPrimary(PackLocationInfo l); } public static Pack readMetaAndCreate(PackLocationInfo l, ResourcesSupplier s, PackType pt, PackSelectionConfig sel) { PackResources pr = s.openPrimary(l); Object m = pr.getMetadataSection(pt == PackType.SERVER_DATA ? PackMetadataSection.SERVER_TYPE : PackMetadataSection.CLIENT_TYPE); return m != null ? new Pack(l, s, pt, sel) : null; } }");
        s.put("net/minecraft/server/packs/repository/RepositorySource.java", "package net.minecraft.server.packs.repository; import java.util.function.Consumer; public interface RepositorySource { void loadPacks(Consumer<Pack> out); }");
        s.put("test/BaseSrc.java", "package test; import java.util.function.Consumer; import net.minecraft.server.packs.PackType; import net.minecraft.server.packs.repository.*; public class BaseSrc implements RepositorySource { private final PackType packType; public BaseSrc(PackType pt) { packType = pt; } public void loadPacks(Consumer<Pack> out) {} }");
        s.put("test/SrvSrc.java", "package test; import net.minecraft.server.packs.PackType; public class SrvSrc extends BaseSrc { public SrvSrc() { super(PackType.SERVER_DATA); } }");
        s.put("test/FakeSrv26.java", "package test; import java.util.*; import java.util.concurrent.Executor; import net.minecraft.commands.*; import net.minecraft.server.level.*; import net.minecraft.server.players.PlayerList; public class FakeSrv26 implements Executor { public final ServerLevel ow = new ServerLevel(\"minecraft:overworld\"), nether = new ServerLevel(\"minecraft:the_nether\"); public final Commands cmds = new Commands(); public final ServerPlayer p1 = new ServerPlayer(1, ow), p2 = new ServerPlayer(7, ow); public final PlayerList plist = new PlayerList(List.of(p1, p2)); public final List<Runnable> queue = new ArrayList<>(); public boolean sameThread; public boolean isSameThread() { return sameThread; } public void execute(Runnable r) { queue.add(r); } public void drain() { var copy = new ArrayList<>(queue); queue.clear(); copy.forEach(Runnable::run); } public ServerLevel overworld() { return ow; } public Iterable<ServerLevel> getAllLevels() { return List.of(ow, nether); } public Commands getCommands() { return cmds; } public CommandSourceStack createCommandSourceStack() { return new CommandSourceStack(false); } public PlayerList getPlayerList() { return plist; } }");
        s.put("test/FakeMc26W8.java", "package test; import net.minecraft.client.Options; import net.minecraft.client.gui.screens.Screen; import net.minecraft.client.multiplayer.*; import net.minecraft.client.player.LocalPlayer; public class FakeMc26W8 { public final Options options = new Options(); public final LocalPlayer player = new LocalPlayer(); public final ClientLevel level = new ClientLevel(); public final ClientPacketListener conn = new ClientPacketListener(); public Screen screen; public FakeSrv26 spServer; public int attacks, uses; public FakeSrv26 getSingleplayerServer() { return spServer; } public ClientPacketListener getConnection() { return conn; } public void setScreen(Screen s) { screen = s; } private boolean startAttack() { attacks++; return true; } private void startUseItem() { uses++; } }");

        s.put("net/minecraft/core/SectionPos.java", "package net.minecraft.core; public class SectionPos {}");
        s.put("com/mojang/blaze3d/vertex/VertexSorting.java", "package com.mojang.blaze3d.vertex; public class VertexSorting {}");
        s.put("com/mojang/blaze3d/vertex/QuadInstance.java", "package com.mojang.blaze3d.vertex; public class QuadInstance {}");
        s.put("net/minecraft/client/renderer/SectionBufferBuilderPack.java", "package net.minecraft.client.renderer; public class SectionBufferBuilderPack {}");
        s.put("net/minecraft/client/renderer/chunk/ChunkSectionLayer.java", "package net.minecraft.client.renderer.chunk; public enum ChunkSectionLayer { SOLID, CUTOUT, TRANSLUCENT }");
        s.put("net/minecraft/client/resources/model/geometry/BakedQuad.java", "package net.minecraft.client.resources.model.geometry; import net.minecraft.client.renderer.chunk.ChunkSectionLayer; public class BakedQuad { public static class MaterialInfo { final ChunkSectionLayer l; public MaterialInfo(ChunkSectionLayer l) { this.l = l; } public ChunkSectionLayer layer() { return l; } } final MaterialInfo mi; public BakedQuad(ChunkSectionLayer l) { this.mi = new MaterialInfo(l); } public MaterialInfo materialInfo() { return mi; } }");
        s.put("net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter {}");
        s.put("net/minecraft/client/renderer/chunk/RenderSectionRegion.java", "package net.minecraft.client.renderer.chunk; import net.minecraft.world.level.BlockAndTintGetter; import net.minecraft.world.level.block.state.BlockState; public class RenderSectionRegion implements BlockAndTintGetter { public BlockState[] states; public boolean fail; public RenderSectionRegion(BlockState... s) { states = s; } }");
        s.put("net/minecraft/client/renderer/block/dispatch/BlockStateModel.java", "package net.minecraft.client.renderer.block.dispatch; public class BlockStateModel {}");
        s.put("net/minecraft/client/renderer/block/BlockQuadOutput.java", "package net.minecraft.client.renderer.block; import com.mojang.blaze3d.vertex.QuadInstance; import net.minecraft.client.resources.model.geometry.BakedQuad; public interface BlockQuadOutput { void put(float x, float y, float z, BakedQuad q, QuadInstance qi); }");
        s.put("net/minecraft/CrashReport.java", "package net.minecraft; public class CrashReport { public static CrashReport forThrowable(Throwable t, String s) { return new CrashReport(); } }");
        s.put("net/minecraft/client/renderer/block/ModelBlockRenderer.java", "package net.minecraft.client.renderer.block; import net.minecraft.client.renderer.block.dispatch.BlockStateModel; import net.minecraft.client.renderer.chunk.*; import net.minecraft.client.resources.model.geometry.BakedQuad; import net.minecraft.core.BlockPos; import net.minecraft.world.level.BlockAndTintGetter; import net.minecraft.world.level.block.state.BlockState; public class ModelBlockRenderer { public static boolean forceOpaque(boolean cl, BlockState s) { return false; } public void tesselateBlock(BlockQuadOutput out, float x, float y, float z, BlockAndTintGetter r, BlockPos p, BlockState s, BlockStateModel m, long seed) { if (((RenderSectionRegion) r).fail) throw new RuntimeException(\"boom\"); out.put(0, 0, 0, new BakedQuad(ChunkSectionLayer.SOLID), null); } }");
        s.put("net/minecraft/client/renderer/chunk/SectionCompiler.java", "package net.minecraft.client.renderer.chunk; import java.util.*; import com.mojang.blaze3d.vertex.*; import net.minecraft.CrashReport; import net.minecraft.client.renderer.SectionBufferBuilderPack; import net.minecraft.client.renderer.block.*; import net.minecraft.client.resources.model.geometry.BakedQuad; import net.minecraft.core.*; import net.minecraft.world.level.block.state.BlockState; public class SectionCompiler { public static class Results { public final List<ChunkSectionLayer> seen = new ArrayList<>(); } private Results cur; public Results compile(SectionPos sp, RenderSectionRegion r, VertexSorting vs, SectionBufferBuilderPack pk) { cur = new Results(); var mbr = new ModelBlockRenderer(); BlockQuadOutput out = (x, y, z, q, qi) -> lambda$compile$0(null, pk, x, y, z, q, qi); for (BlockState st : r.states) { try { ModelBlockRenderer.forceOpaque(true, st); mbr.tesselateBlock(out, 0, 0, 0, r, null, st, null, 0L); } catch (Throwable t) { CrashReport.forThrowable(t, \"t\"); throw new RuntimeException(t); } } return cur; } private void lambda$compile$0(Map<?, ?> m, SectionBufferBuilderPack pk, float x, float y, float z, BakedQuad q, QuadInstance qi) { cur.seen.add(q.materialInfo().layer()); } }");

        try (var cl = compileStubs(tmp.resolve("w8-26"), s)) {
            MarrowBridge.clearBlockShapes();
            MarrowBridge.hasRenderLayers = false;
            MarrowBridge.activeHooksMask = 0L;
            MarrowBridge.registerBlockShape(2, 4, 4, 4, 12, 12, 12);
            byte[] mcnt = withMshp(buildContentMcnt(
                new String[] { "ember:pedestal", "ember:forge", "ember:node", "ember:valve" },
                new int[] { 0, ClotContentReader.STATE_FACING | ClotContentReader.STATE_LIT,
                    ClotContentReader.STATE_FACING_6 | ClotContentReader.STATE_WATERLOGGED | ClotContentReader.STATE_POWERED,
                    ClotContentReader.STATE_FACING | ClotContentReader.STATE_FACING_6 },
                new int[] { ClotContentReader.BLK_OPAQUE, ClotContentReader.BLK_OPAQUE, ClotContentReader.BLK_OPAQUE,
                    ClotContentReader.BLK_WATERLOGGABLE | ClotContentReader.BLK_SUB_BOX_SHAPE },
                new int[] { 12, 13, 0, 20 },
                new int[] { ClotContentReader.RENDER_SOLID, ClotContentReader.RENDER_SOLID, ClotContentReader.RENDER_CUTOUT, ClotContentReader.RENDER_TRANSLUCENT },
                new String[] { "ember:blade", "ember:ingot", "ember:grinding_ball", "ember:big_stack", "ember:pedestal",
                    "ember:ember_helmet", "ember:ember_chestplate", "enderio:dark_steel_leggings", "ember:ember_boots",
                    "mekanism:jetpack", "custom_helmet", "ember:bad_armor_none", "ember:bad_armor_oob", "ember:plain_with_slot" },
                new int[] { 1, 16, 64, 200, 64, 1, 1, 1, 1, 1, 1, 1, 1, 16 },
                new int[] { 1561, 0, 250, 0, 0, 165, 240, 495, 195, 0, 100, 10, 10, 0 },
                new int[] { ClotContentReader.RARITY_RARE, ClotContentReader.RARITY_UNCOMMON, ClotContentReader.RARITY_EPIC, 9, ClotContentReader.RARITY_UNCOMMON,
                    0, ClotContentReader.RARITY_RARE, ClotContentReader.RARITY_UNCOMMON, 0, 0, 0, 0, 0, 0 },
                new int[] { 2, 0, 9, 0, ClotContentReader.ITEM_CAT_BLOCK,
                    ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR,
                    ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, ClotContentReader.ITEM_CAT_ARMOR, 0 },
                new int[] { ClotContentReader.ITEM_FIREPROOF, 0, 0, 0, 0, 0, ClotContentReader.ITEM_FIREPROOF, 0, 0, 0, 0, 0, 0, 0 },
                new int[] { 0, 0, 0, 0, 0,
                    ClotContentReader.ARMOR_HEAD, ClotContentReader.ARMOR_CHEST, ClotContentReader.ARMOR_LEGS, ClotContentReader.ARMOR_FEET,
                    ClotContentReader.ARMOR_CHEST, ClotContentReader.ARMOR_HEAD, ClotContentReader.ARMOR_NONE, 5, ClotContentReader.ARMOR_CHEST }),
                new int[] { 3 }, new long[] { 0x030303030303L });
            NativeRuntime rt = mockClotRuntime(tmp, mcnt);
            AdapterRegistry ar = new AdapterRegistry(rt);
            MarrowBridge.dispatcher = ar;
            Object mc = cl.loadClass("test.FakeMc26W8").getConstructor().newInstance();
            Object srv = cl.loadClass("test.FakeSrv26").getConstructor().newInstance();
            ar.onInit(mc, MC_26_1_2);
            // 1. registerContent + MarrowProxyBlock stateBits, initCache, cached VoxelShape, hook gating
            ar.onRegisterContent(MC_26_1_2);
            Class<?> cBlk = cl.loadClass("net.minecraft.world.level.block.Block");
            Class<?> cBir = cl.loadClass("net.minecraft.core.registries.BuiltInRegistries");
            Class<?> cId = cl.loadClass("net.minecraft.resources.Identifier");
            Class<?> cSt = cl.loadClass("net.minecraft.world.level.block.state.BlockState");
            Class<?> cBsp = cl.loadClass("net.minecraft.world.level.block.state.properties.BlockStateProperties");
            Object blkReg = cBir.getField("BLOCK").get(null);
            Object pedestal = blkReg.getClass().getMethod("getValue", cId).invoke(blkReg, cId.getMethod("parse", String.class).invoke(null, "ember:pedestal"));
            Object forge = blkReg.getClass().getMethod("getValue", cId).invoke(blkReg, cId.getMethod("parse", String.class).invoke(null, "ember:forge"));
            Object node = blkReg.getClass().getMethod("getValue", cId).invoke(blkReg, cId.getMethod("parse", String.class).invoke(null, "ember:node"));
            Object valve = blkReg.getClass().getMethod("getValue", cId).invoke(blkReg, cId.getMethod("parse", String.class).invoke(null, "ember:valve"));
            check(forge != null && pedestal != null && node != null && valve != null, "26 all 4 blocks registered");
            eq(((List<?>) cBlk.getMethod("getStateDefinition").invoke(pedestal).getClass().getMethod("getPossibleStates").invoke(cBlk.getMethod("getStateDefinition").invoke(pedestal))).size(), 1, "26 pedestal 1 state");
            eq(((List<?>) cBlk.getMethod("getStateDefinition").invoke(forge).getClass().getMethod("getPossibleStates").invoke(cBlk.getMethod("getStateDefinition").invoke(forge))).size(), 8, "26 forge 8 states (facing x lit)");
            List<?> nodeStates = (List<?>) cBlk.getMethod("getStateDefinition").invoke(node).getClass().getMethod("getPossibleStates").invoke(cBlk.getMethod("getStateDefinition").invoke(node));
            eq(nodeStates.size(), 24, "26 node 24 states (facing6 x powered x waterlogged)");
            eq(((List<?>) cBlk.getMethod("getStateDefinition").invoke(valve).getClass().getMethod("getPossibleStates").invoke(cBlk.getMethod("getStateDefinition").invoke(valve))).size(), 12, "26 valve 12 states (facing6 overrides facing + BLK_WATERLOGGABLE)");
            check(cBlk.getField("noOcc").getBoolean(valve), "26 BLK_SUB_BOX_SHAPE sets noOcclusion");
            check(!cBlk.getField("noOcc").getBoolean(pedestal), "26 solid opaque pedestal occludes");
            check(cBlk.getField("noOcc").getBoolean(node), "26 RENDER_CUTOUT sets noOcclusion even with BLK_OPAQUE");
            Object forgeDef = cBlk.getMethod("defaultBlockState").invoke(forge);
            Object pedDef0 = cBlk.getMethod("defaultBlockState").invoke(pedestal);
            eq(cSt.getField("light").getInt(pedDef0), 12, "26 pedestal static light=12");
            eq(cSt.getField("light").getInt(cBlk.getMethod("defaultBlockState").invoke(valve)), 15, "26 valve light clamped 20->15");
            eq(cSt.getField("light").getInt(forgeDef), 0, "26 forge unlit light=0");
            Object forgeLit = cSt.getMethod("setValue", cl.loadClass("net.minecraft.world.level.block.state.properties.Property"), Comparable.class).invoke(forgeDef, cBsp.getField("LIT").get(null), Boolean.TRUE);
            eq(cSt.getField("light").getInt(forgeLit), 13, "26 forge lit light=13");
            check(MarrowBridge.hasRenderLayers, "26 hasRenderLayers=true");
            eq(ar.content.blockRenderLayer(pedestal), 0, "26 pedestal layer SOLID");
            eq(ar.content.blockRenderLayer(node), 1, "26 node layer CUTOUT");
            eq(ar.content.blockRenderLayer(valve), 2, "26 valve layer TRANSLUCENT");
            // Execute transformed SectionCompiler stub on 26.1.2
            byte[] scRaw = Files.readAllBytes(tmp.resolve("w8-26/net/minecraft/client/renderer/chunk/SectionCompiler.class"));
            byte[] scTx = new MarrowAgent.Transformer(null, null, null, false).transform(null, cl, "net/minecraft/client/renderer/chunk/SectionCompiler", null, null, scRaw);
            check(scTx != null, "26 stub SectionCompiler transformed");
            var scLoader = new ClassLoader(cl) { @Override protected Class<?> loadClass(String n, boolean r) throws ClassNotFoundException { if ("net.minecraft.client.renderer.chunk.SectionCompiler".equals(n)) return defineClass(n, scTx, 0, scTx.length); return super.loadClass(n, r); } };
            Object sc = scLoader.loadClass("net.minecraft.client.renderer.chunk.SectionCompiler").getConstructor().newInstance();
            Class<?> cRsr = cl.loadClass("net.minecraft.client.renderer.chunk.RenderSectionRegion");
            Object stArr = java.lang.reflect.Array.newInstance(cSt, 3);
            java.lang.reflect.Array.set(stArr, 0, pedDef0); java.lang.reflect.Array.set(stArr, 1, cBlk.getMethod("defaultBlockState").invoke(node)); java.lang.reflect.Array.set(stArr, 2, cBlk.getMethod("defaultBlockState").invoke(valve));
            Object res = sc.getClass().getMethod("compile", cl.loadClass("net.minecraft.core.SectionPos"), cRsr, cl.loadClass("com.mojang.blaze3d.vertex.VertexSorting"), cl.loadClass("net.minecraft.client.renderer.SectionBufferBuilderPack"))
                .invoke(sc, null, cRsr.getConstructor(stArr.getClass()).newInstance(stArr), null, null);
            check("[SOLID, CUTOUT, TRANSLUCENT]".equals(String.valueOf(res.getClass().getField("seen").get(res))), "26 SectionCompiler routed layers: " + res.getClass().getField("seen").get(res));
            Object failArr = java.lang.reflect.Array.newInstance(cSt, 1); java.lang.reflect.Array.set(failArr, 0, cBlk.getMethod("defaultBlockState").invoke(valve));
            Object failReg = cRsr.getConstructor(stArr.getClass()).newInstance(failArr); cRsr.getField("fail").setBoolean(failReg, true);
            try { sc.getClass().getMethod("compile", cl.loadClass("net.minecraft.core.SectionPos"), cRsr, cl.loadClass("com.mojang.blaze3d.vertex.VertexSorting"), cl.loadClass("net.minecraft.client.renderer.SectionBufferBuilderPack")).invoke(sc, null, failReg, null, null); check(false, "expected boom"); } catch (java.lang.reflect.InvocationTargetException expected) { passed++; }
            eq(MarrowBridge.activeRenderLayer(), 0, "26 SectionCompiler exception clears activeRenderLayer");
            // Item properties on 26.1.2
            Object itmReg = cBir.getField("ITEM").get(null); var mGetItm = itmReg.getClass().getMethod("getValue", cId); var mParse = cId.getMethod("parse", String.class);
            Class<?> cItm = cl.loadClass("net.minecraft.world.item.Item");
            Object pBlade = cItm.getField("props").get(mGetItm.invoke(itmReg, mParse.invoke(null, "ember:blade")));
            eq(pBlade.getClass().getField("dur").getInt(pBlade), 1561, "26 blade durability=1561");
            eq(pBlade.getClass().getField("max").getInt(pBlade), 1, "26 blade maxStack=1");
            check("RARE".equals(String.valueOf(pBlade.getClass().getField("rar").get(pBlade))), "26 blade rarity=RARE");
            check(pBlade.getClass().getField("fire").getBoolean(pBlade), "26 blade fireResistant");
            Object pIngot = cItm.getField("props").get(mGetItm.invoke(itmReg, mParse.invoke(null, "ember:ingot")));
            eq(pIngot.getClass().getField("max").getInt(pIngot), 16, "26 ingot maxStack=16");
            eq(pIngot.getClass().getField("dur").getInt(pIngot), 0, "26 ingot dur=0");
            check("UNCOMMON".equals(String.valueOf(pIngot.getClass().getField("rar").get(pIngot))), "26 ingot rarity=UNCOMMON");
            check(!pIngot.getClass().getField("fire").getBoolean(pIngot), "26 ingot not fireResistant");
            Object pGb = cItm.getField("props").get(mGetItm.invoke(itmReg, mParse.invoke(null, "ember:grinding_ball")));
            eq(pGb.getClass().getField("dur").getInt(pGb), 250, "26 grinding_ball dur=250");
            eq(pGb.getClass().getField("max").getInt(pGb), 1, "26 grinding_ball dur overrides maxStack to 1");
            check("EPIC".equals(String.valueOf(pGb.getClass().getField("rar").get(pGb))), "26 grinding_ball rarity=EPIC");
            Object pBig = cItm.getField("props").get(mGetItm.invoke(itmReg, mParse.invoke(null, "ember:big_stack")));
            eq(pBig.getClass().getField("max").getInt(pBig), 99, "26 big_stack clamped to 99");
            check("COMMON".equals(String.valueOf(pBig.getClass().getField("rar").get(pBig))), "26 out-of-range rarity ignored");
            Object pedItm = mGetItm.invoke(itmReg, mParse.invoke(null, "ember:pedestal"));
            check(cl.loadClass("net.minecraft.world.item.BlockItem").isInstance(pedItm), "26 pedestal BlockItem registered");
            check("UNCOMMON".equals(String.valueOf(cItm.getField("props").get(pedItm).getClass().getField("rar").get(cItm.getField("props").get(pedItm)))), "26 pedestal BlockItem rarity=UNCOMMON");
            // Armor EQUIPPABLE component on 26.1.2
            Object dcEq = cl.loadClass("net.minecraft.core.component.DataComponents").getField("EQUIPPABLE").get(null);
            for (String plainId : new String[] { "ember:blade", "ember:ingot", "ember:grinding_ball", "ember:big_stack", "ember:pedestal", "ember:bad_armor_none", "ember:bad_armor_oob", "ember:plain_with_slot" }) {
                Object pi = cItm.getField("props").get(mGetItm.invoke(itmReg, mParse.invoke(null, plainId)));
                check(!((Map<?, ?>) pi.getClass().getField("comps").get(pi)).containsKey(dcEq), "26 " + plainId + " has no EQUIPPABLE");
            }
            String[][] expArmor = {
                { "ember:ember_helmet", "HEAD", "ember:ember" },
                { "ember:ember_chestplate", "CHEST", "ember:ember" },
                { "enderio:dark_steel_leggings", "LEGS", "enderio:dark_steel" },
                { "ember:ember_boots", "FEET", "ember:ember" },
                { "mekanism:jetpack", "CHEST", "mekanism:jetpack" },
                { "minecraft:custom_helmet", "HEAD", "minecraft:custom" }
            };
            for (String[] ea : expArmor) {
                Object ai = mGetItm.invoke(itmReg, mParse.invoke(null, ea[0]));
                check(ai != null, "26 armor registered: " + ea[0]);
                Object ap = cItm.getField("props").get(ai);
                Object eq = ((Map<?, ?>) ap.getClass().getField("comps").get(ap)).get(dcEq);
                check(eq != null, "26 " + ea[0] + " has EQUIPPABLE");
                check(ea[1].equals(String.valueOf(eq.getClass().getMethod("slot").invoke(eq))), "26 " + ea[0] + " slot=" + ea[1]);
                Optional<?> opt = (Optional<?>) eq.getClass().getMethod("assetId").invoke(eq);
                check(opt.isPresent(), "26 " + ea[0] + " assetId present");
                Object rk = opt.get();
                check("minecraft:equipment_asset".equals(String.valueOf(rk.getClass().getMethod("registry").invoke(rk))), "26 " + ea[0] + " registry=equipment_asset");
                check(ea[2].equals(String.valueOf(rk.getClass().getMethod("identifier").invoke(rk))), "26 " + ea[0] + " assetId=" + ea[2]);
            }
            @SuppressWarnings("unchecked") Map<Object, Object> dvals = (Map<Object, Object>) cSt.getField("vals").get(forgeDef);
            check("NORTH".equals(String.valueOf(dvals.get(cBsp.getField("HORIZONTAL_FACING").get(null)))), "26 forge default facing=NORTH");
            check(Boolean.FALSE.equals(dvals.get(cBsp.getField("LIT").get(null))), "26 forge default lit=false");
            Object nodeDef = cBlk.getMethod("defaultBlockState").invoke(node);
            @SuppressWarnings("unchecked") Map<Object, Object> nvals = (Map<Object, Object>) cSt.getField("vals").get(nodeDef);
            check("NORTH".equals(String.valueOf(nvals.get(cBsp.getField("FACING").get(null)))), "26 node default facing6=NORTH");
            check(Boolean.FALSE.equals(nvals.get(cBsp.getField("POWERED").get(null))), "26 node default powered=false");
            check(Boolean.FALSE.equals(nvals.get(cBsp.getField("WATERLOGGED").get(null))), "26 node default waterlogged=false");
            Object stReg = cBlk.getField("BLOCK_STATE_REGISTRY").get(null);
            List<?> allReg = (List<?>) stReg.getClass().getField("list").get(stReg);
            eq(allReg.size(), 45, "26 all 45 blockstates added to BLOCK_STATE_REGISTRY");
            for (Object rs : allReg) eq(cSt.getField("initCacheCount").getInt(rs), 1, "26 initCache called once per registered state");
            Object initShape = cSt.getField("cachedShape").get(nodeDef);
            check("VoxelShape[x0=4.0, y0=4.0, z0=4.0, x1=12.0, y1=12.0, z1=12.0]".equals(String.valueOf(initShape)), "26 initCache saw pre-registered non-cube shape: " + initShape);
            Object valveDef = cBlk.getMethod("defaultBlockState").invoke(valve);
            check("VoxelShape[x0=3.0, y0=3.0, z0=3.0, x1=13.0, y1=13.0, z1=13.0]".equals(String.valueOf(cSt.getField("cachedShape").get(valveDef))), "26 initCache saw MSHP shape before initCache");
            int boxesBefore = cBlk.getField("boxCalls").getInt(null);
            Object sh1 = cBlk.getMethod("probeShape", cSt).invoke(node, nodeDef);
            Object sh2 = cBlk.getMethod("probeShape", cSt).invoke(node, nodeDef);
            Object sh3 = cBlk.getMethod("probeCollision", cSt).invoke(node, nodeDef);
            check(sh1 == initShape && sh1 == sh2 && sh1 == sh3, "26 getShape/getCollisionShape return cached same ref");
            eq(cBlk.getField("boxCalls").getInt(null), boxesBefore, "26 zero Block.box allocs on repeat getShape");
            Object pedSh = cBlk.getMethod("probeShape", cSt).invoke(pedestal, cBlk.getMethod("defaultBlockState").invoke(pedestal));
            check("VoxelShape[x0=0.0, y0=0.0, z0=0.0, x1=16.0, y1=16.0, z1=16.0]".equals(String.valueOf(pedSh)), "26 default full cube shape");
            ar.content.registerBlockShape(2, 2, 0, 2, 14, 10, 14);
            Object sh4 = cBlk.getMethod("probeShape", cSt).invoke(node, nodeDef);
            Object sh5 = cBlk.getMethod("probeShape", cSt).invoke(node, nodeDef);
            check(sh4 != sh1 && sh4 == sh5 && "VoxelShape[x0=2.0, y0=0.0, z0=2.0, x1=14.0, y1=10.0, z1=14.0]".equals(String.valueOf(sh4)), "26 runtime registerBlockShape refreshes cached ref");
            for (Object ns : nodeStates) check(cSt.getField("initCacheCount").getInt(ns) == 2 && cSt.getField("cachedShape").get(ns) == sh4, "26 runtime registerBlockShape re-runs initCache");
            // Proxy block hook dispatch gating (useWithoutItem, setPlacedBy, affectNeighborsAfterRemoval)
            Class<?> cIr = cl.loadClass("net.minecraft.world.InteractionResult"), cBp = cl.loadClass("net.minecraft.core.BlockPos");
            Class<?> cLvl = cl.loadClass("net.minecraft.world.level.Level"), cSl = cl.loadClass("net.minecraft.server.level.ServerLevel");
            Class<?> cPl = cl.loadClass("net.minecraft.world.entity.player.Player"), cLe = cl.loadClass("net.minecraft.world.entity.LivingEntity");
            Class<?> cStk = cl.loadClass("net.minecraft.world.item.ItemStack"), cBhr = cl.loadClass("net.minecraft.world.phys.BlockHitResult");
            Class<?> cDir = cl.loadClass("net.minecraft.core.Direction");
            Object irPass = cIr.getField("PASS").get(null), irConsume = cIr.getField("CONSUME").get(null);
            Object bp = cBp.getConstructor(int.class, int.class, int.class).newInstance(3, 64, -5);
            Object owLvl = srv.getClass().getField("ow").get(srv);
            Object plObj = cPl.getConstructor().newInstance(), bhr = cBhr.getConstructor(cBp, cDir).newInstance(bp, cDir.getField("UP").get(null));
            int[] hookHits = new int[4];
            MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
                @Override public int onHook(long b) { return 0; }
                @Override public void onInit(Object m, int t) {} @Override public void onTick(Object m, int t) {} @Override public void onShutdown(Object m) {}
                @Override public void onResize(Object g, int w, int h) {} @Override public void onFrameBegin(Object m) {} @Override public void onFrameEnd(Object m) {}
                @Override public void onWorldPost(Object g, Object mv, Object p, int t) {} @Override public void onHud(Object g, float pt, int t) {}
                @Override public void onServerTick(Object sv) {} @Override public void onPlayerJoin(Object p) {} @Override public void onPlayerLeave(Object p) {} @Override public void onNetC2S(Object p) {}
                @Override public Object interactionResult(int code, int t) { return ar.interactionResult(code, t); }
                @Override public int onBlockUse(int id, Object st, Object lv, Object p, Object pl, Object h, int t) { hookHits[0]++; hookHits[3] = id; ar.onBlockUse(id, st, lv, p, pl, h, t); return OUT_CANCEL_EVENT; }
                @Override public void onBlockPlace(int id, Object st, Object lv, Object p, Object pl, Object sk, int t) { hookHits[1]++; hookHits[3] = id; }
                @Override public void onBlockBreak(int id, Object st, Object lv, Object p, boolean mv, int t) { hookHits[2]++; hookHits[3] = id; }
            };
            MarrowBridge.activeHooksMask = 0L;
            check(cBlk.getMethod("probeUse", cSt, cLvl, cBp, cPl, cBhr).invoke(node, nodeDef, owLvl, bp, plObj, bhr) == irPass, "26 useWithoutItem gated -> PASS");
            cBlk.getMethod("setPlacedBy", cLvl, cBp, cSt, cLe, cStk).invoke(node, owLvl, bp, nodeDef, plObj, cStk.getConstructor().newInstance());
            cBlk.getMethod("probeRemove", cSt, cSl, cBp, boolean.class).invoke(node, nodeDef, owLvl, bp, false);
            check(hookHits[0] == 0 && hookHits[1] == 0 && hookHits[2] == 0, "26 proxy hooks skipped when mask=0");
            MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
            long evBefore = rt.eventRing.get(LONG_LE, RING_WRITE_OFF);
            check(cBlk.getMethod("probeUse", cSt, cLvl, cBp, cPl, cBhr).invoke(node, nodeDef, owLvl, bp, plObj, bhr) == irConsume, "26 useWithoutItem fires -> CONSUME");
            check(hookHits[0] == 1 && hookHits[3] == 2 && rt.eventRing.get(LONG_LE, RING_WRITE_OFF) == evBefore + 1L, "26 onBlockUse defId=2 & event pushed");
            cBlk.getMethod("setPlacedBy", cLvl, cBp, cSt, cLe, cStk).invoke(node, owLvl, bp, nodeDef, plObj, cStk.getConstructor().newInstance());
            cBlk.getMethod("probeRemove", cSt, cSl, cBp, boolean.class).invoke(node, nodeDef, owLvl, bp, false);
            check(hookHits[1] == 0 && hookHits[2] == 0, "26 place/break stay gated when only interact enabled");
            MarrowBridge.activeHooksMask = HOOK_BLOCK_PLACE | HOOK_BLOCK_BREAK;
            cBlk.getMethod("setPlacedBy", cLvl, cBp, cSt, cLe, cStk).invoke(node, owLvl, bp, nodeDef, plObj, cStk.getConstructor().newInstance());
            cBlk.getMethod("probeRemove", cSt, cSl, cBp, boolean.class).invoke(node, nodeDef, owLvl, bp, true);
            check(hookHits[1] == 1 && hookHits[2] == 1 && cBlk.getField("superPlaced").getInt(node) == 3 && cBlk.getField("superRemoved").getInt(node) == 3, "26 setPlacedBy/affectNeighborsAfterRemoval fired + super called");
            MarrowBridge.dispatcher = ar; MarrowBridge.activeHooksMask = 0L; MarrowBridge.clearBlockShapes();

            // 2. CMD_EXEC server-thread routing + withSuppressedOutput + remote fallback
            ContentBridge cb = ar.content;
            cb.handleCommand(CMD_EXEC, 0, "/summon minecraft:zombie 0 64 3".getBytes(), mc, null, false, 0L);
            Object conn = mc.getClass().getField("conn").get(mc);
            check(List.of("summon minecraft:zombie 0 64 3").equals(conn.getClass().getField("sent").get(conn)), "26 CMD_EXEC MP fallback");
            mc.getClass().getField("spServer").set(mc, srv);
            cb.handleCommand(CMD_EXEC, 0, "/give @p minecraft:diamond 4\0".getBytes(), mc, null, false, 0L);
            eq(cb.serverQueuedCount, 1, "26 CMD_EXEC off-thread queued");
            eq(cb.serverExecCount, 0, "26 CMD_EXEC not executed off-thread");
            srv.getClass().getMethod("drain").invoke(srv);
            eq(cb.serverExecCount, 1, "26 CMD_EXEC ran on server drain");
            Object cmds = srv.getClass().getField("cmds").get(srv);
            check(List.of("give @p minecraft:diamond 4").equals(cmds.getClass().getField("cmds").get(cmds)), "26 CMD_EXEC command text");
            check(List.of(Boolean.TRUE).equals(cmds.getClass().getField("sup").get(cmds)), "26 CMD_EXEC withSuppressedOutput");
            srv.getClass().getField("sameThread").setBoolean(srv, true);
            cb.handleCommand(CMD_EXEC, 0, "time set 6000".getBytes(), mc, null, false, 0L);
            eq(cb.serverQueuedCount, 1, "26 CMD_EXEC same-thread no queue");
            eq(cb.serverExecCount, 2, "26 CMD_EXEC same-thread ran inline");

            // 3. CMD_SET_BLOCK & CMD_BLOCK_BATCH (numeric, string ID, air, unknown, cross-dim, queued batch)
            byte[] sbNum = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(64).putInt(-2).putInt(42).array();
            cb.handleCommand(CMD_SET_BLOCK, 0, sbNum, mc, null, false, 0L);
            byte[] sbStr = java.nio.ByteBuffer.allocate(16 + "ember:pedestal".length()).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(2).putInt(65).putInt(3).putInt(0).put("ember:pedestal".getBytes()).array();
            cb.handleCommand(CMD_SET_BLOCK, 0, sbStr, mc, null, false, 0L);
            byte[] sbNode = java.nio.ByteBuffer.allocate(16 + "laserio:laser_node".length()).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(70).putInt(0).putInt(0).put("laserio:laser_node".getBytes()).array();
            cb.handleCommand(CMD_SET_BLOCK, -1 & 0xFFFF, sbNode, mc, null, false, 0L);
            byte[] sbUnk = java.nio.ByteBuffer.allocate(16 + "ember:nope".length()).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(64).putInt(-2).putInt(0).put("ember:nope".getBytes()).array();
            cb.handleCommand(CMD_SET_BLOCK, 0, sbUnk, mc, null, false, 0L);
            Object ow = srv.getClass().getField("ow").get(srv), nether = srv.getClass().getField("nether").get(srv);
            @SuppressWarnings("unchecked") Map<Object, Object> owB = (Map<Object, Object>) ow.getClass().getField("blocks").get(ow);
            @SuppressWarnings("unchecked") Map<Object, Object> nB = (Map<Object, Object>) nether.getClass().getField("blocks").get(nether);
            eq(owB.size(), 2, "26 ow has 2 blocks (unknown did not remove)");
            eq(nB.size(), 1, "26 nether has laserio:laser_node");
            byte[] sbAir = java.nio.ByteBuffer.allocate(16 + 13).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(1).putInt(64).putInt(-2).putInt(99).put("minecraft:air".getBytes()).array();
            cb.handleCommand(CMD_SET_BLOCK, 0, sbAir, mc, null, false, 0L);
            eq(((List<?>) ow.getClass().getField("removed").get(ow)).size(), 1, "26 minecraft:air removed block");

            srv.getClass().getField("sameThread").setBoolean(srv, false);
            var batch = java.nio.ByteBuffer.allocate(8 + 3 * 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            batch.putInt(3).putInt(1); // vis=1 -> flag 2
            batch.putLong(packBlockPos(-12, -64, 340)).putInt(42).putShort((short) 0).putShort((short) 0);
            batch.putLong(packBlockPos(2, 65, 3)).putInt(0).putShort((short) 0).putShort((short) 0); // remove pedestal
            batch.putLong(packBlockPos(5, 80, -7)).putInt(1).putShort((short) 0).putShort((short) 0); // defId 1 = ember:forge
            cb.handleCommand(CMD_BLOCK_BATCH, 0, batch.array(), mc, null, false, 0L);
            eq(cb.serverQueuedCount, 2, "26 CMD_BLOCK_BATCH single queued task");
            srv.getClass().getMethod("drain").invoke(srv);
            eq(cb.lastBlockX, 5, "26 batch lastBlockX"); eq(cb.lastBlockY, 80, "26 batch lastBlockY"); eq(cb.lastBlockZ, -7, "26 batch lastBlockZ");
            eq(owB.size(), 2, "26 batch applied 2 sets + 1 remove");
            @SuppressWarnings("unchecked") Map<Object, Integer> owF = (Map<Object, Integer>) ow.getClass().getField("flags").get(ow);
            check(owF.values().contains(2), "26 batch vis flag == 2");
            // Negative batch count ignored safely
            cb.handleCommand(CMD_BLOCK_BATCH, 0, java.nio.ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(-5).putInt(0).array(), mc, null, false, 0L);
            eq(cb.serverQueuedCount, 2, "26 negative batch count ignored");

            // 4. CMD_TELEPORT 40-byte cross-dim + 24-byte legacy
            srv.getClass().getField("sameThread").setBoolean(srv, true);
            var tp40 = java.nio.ByteBuffer.allocate(40).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putDouble(10.5).putDouble(64.0).putDouble(-20.25).putInt(-1).putFloat(135.5f).putFloat(-120f).putInt(7);
            cb.handleCommand(CMD_TELEPORT, 0, tp40.array(), mc, null, false, 0L);
            Object p2 = srv.getClass().getField("p2").get(srv);
            check(p2.getClass().getField("lvl").get(p2) == nether, "26 CMD_TELEPORT cross-dim nether");
            check(p2.getClass().getField("yaw").getFloat(p2) == 135.5f && p2.getClass().getField("pitch").getFloat(p2) == -90f, "26 CMD_TELEPORT yaw/clamped pitch");
            var tp24 = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN).putDouble(1.0).putDouble(2.0).putDouble(3.0);
            cb.handleCommand(CMD_TELEPORT, 0, tp24.array(), mc, null, false, 0L);
            Object p1 = srv.getClass().getField("p1").get(srv);
            check(p1.getClass().getField("lvl").get(p1) == ow && p1.getClass().getField("yaw").getFloat(p1) == 12f, "26 CMD_TELEPORT 24B preserves dim/rot");

            // 5. CMD_PARTICLE_BATCH (hash burst + numeric multi + client-only)
            var pt1 = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt((int) xxh64("minecraft:flame")).putInt(5).putFloat(3f).putFloat(4f).putFloat(5f).putInt(0);
            cb.handleCommand(CMD_PARTICLE_BATCH, 0, pt1.array(), mc, null, false, 0L);
            var pt2 = java.nio.ByteBuffer.allocate(8 + 32).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(1).putInt(2).putFloat(7f).putFloat(0f).putFloat(0f).putInt(0).putFloat(9f).putFloat(0f).putFloat(0f).putInt(0);
            cb.handleCommand(CMD_PARTICLE_BATCH, 0, pt2.array(), mc, null, false, 0L);
            check(List.of("flame:5@3", "smoke:1@7", "smoke:1@9").equals(ow.getClass().getField("particles").get(ow)), "26 CMD_PARTICLE_BATCH server");

            // 6. CMD_SELECT_HOTBAR
            Object inv = mc.getClass().getField("player").get(mc);
            inv = inv.getClass().getField("inv").get(inv);
            cb.handleCommand(CMD_SELECT_HOTBAR, 0, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(5).array(), mc, null, false, 0L);
            eq(inv.getClass().getField("selected").getInt(inv), 5, "26 hotbar slot 5");
            cb.handleCommand(CMD_SELECT_HOTBAR, 8, new byte[0], mc, null, false, 0L);
            eq(inv.getClass().getField("selected").getInt(inv), 8, "26 hotbar slot 8 via flags");
            cb.handleCommand(CMD_SELECT_HOTBAR, 0, new byte[] { 9 }, mc, null, false, 0L);
            eq(inv.getClass().getField("selected").getInt(inv), 8, "26 hotbar invalid slot 9 ignored");

            // 7. CMD_OPEN_SCREEN open & close via AdapterRegistry.onTick
            var scrOpen = java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort((short) 1).putShort((short) 12).array();
            pushCmd(rt, CMD_OPEN_SCREEN, 1, scrOpen);
            ar.onTick(mc, MC_26_1_2);
            Object curScr = mc.getClass().getField("screen").get(mc);
            check(curScr != null && curScr.getClass().getName().equals("com.marrow.host.MarrowCursorScreen"), "26 CMD_OPEN_SCREEN opened MarrowCursorScreen");
            check(Boolean.FALSE.equals(curScr.getClass().getMethod("isPauseScreen").invoke(curScr)), "26 MarrowCursorScreen non-pausing");
            pushCmd(rt, CMD_OPEN_SCREEN, 0, java.nio.ByteBuffer.allocate(16).array());
            ar.onTick(mc, MC_26_1_2);
            check(mc.getClass().getField("screen").get(mc) == null, "26 CMD_OPEN_SCREEN closed MarrowCursorScreen");

            // 8. OUT_SET_ANGLES & OUT_MOVEMENT_OVERRIDE (flags + key-bitmap + hotbar + attack/use edge + release)
            Object pl = mc.getClass().getField("player").get(mc);
            Object ab = pl.getClass().getField("ab").get(pl);
            Object opt = mc.getClass().getField("options").get(mc);
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, 180.25f);
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH + 4L, 120f);
            rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_SET_ANGLES);
            ar.onTick(mc, MC_26_1_2);
            check(pl.getClass().getField("yaw").getFloat(pl) == 180.25f && pl.getClass().getField("pitch").getFloat(pl) == 90f && pl.getClass().getField("headYaw").getFloat(pl) == 180.25f, "26 OUT_SET_ANGLES clamped");
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, Float.NaN);
            ar.applyOut(OUT_SET_ANGLES);
            check(pl.getClass().getField("yaw").getFloat(pl) == 180.25f, "26 OUT_SET_ANGLES ignores NaN");

            rt.frame.set(INT_LE, HF_OUT_MOVE_FLAGS, MOVE_ALLOW_FLIGHT | MOVE_FLYING | MOVE_SET_THRUST | MOVE_FORWARD | MOVE_SPRINT | MOVE_ATTACK | MOVE_USE);
            rt.frame.set(FLOAT_LE, HF_OUT_MOVE_FLY_SPEED, 0.25f);
            rt.frame.set(FLOAT_LE, HF_OUT_MOVE_THRUST, 1.5f); rt.frame.set(FLOAT_LE, HF_OUT_MOVE_THRUST + 4L, 0.5f); rt.frame.set(FLOAT_LE, HF_OUT_MOVE_THRUST + 8L, -0.5f);
            rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_MOVEMENT_OVERRIDE);
            ar.onTick(mc, MC_26_1_2);
            check(ab.getClass().getField("mayfly").getBoolean(ab) && ab.getClass().getField("flying").getBoolean(ab) && ab.getClass().getField("flySpeed").getFloat(ab) == 0.25f, "26 abilities override");
            check(pl.getClass().getField("vx").getDouble(pl) == 1.5 && pl.getClass().getField("vy").getDouble(pl) == 0.5 && pl.getClass().getField("vz").getDouble(pl) == -0.5, "26 thrust override");
            check(keyDown(opt, "keyUp") && keyDown(opt, "keySprint") && keyDown(opt, "keyAttack") && keyDown(opt, "keyUse") && !keyDown(opt, "keyDown"), "26 MOVE_* keys down");
            eq(mc.getClass().getField("attacks").getInt(mc), 1, "26 startAttack rising edge");
            eq(mc.getClass().getField("uses").getInt(mc), 1, "26 startUseItem rising edge");
            // Still held next tick -> no repeat startAttack/startUseItem
            rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_MOVEMENT_OVERRIDE);
            ar.onTick(mc, MC_26_1_2);
            eq(mc.getClass().getField("attacks").getInt(mc), 1, "26 startAttack no repeat while held");
            // Key-bitmap + hotbar slot 2 (KEY_3=51) + mouse button 0
            rt.frame.set(INT_LE, HF_OUT_MOVE_FLAGS, 0);
            rt.frame.set(LONG_LE, OFF_KEY_BITMAP, (1L << 32) | (1L << 51));
            rt.frame.set(LONG_LE, OFF_KEY_BITMAP + 8L, 1L << (65 - 64));
            rt.frame.set(LONG_LE, OFF_KEY_BITMAP + (340 >>> 6) * 8L, 1L << (340 & 63));
            rt.frame.set(INT_LE, OFF_MOUSE_BUTTONS, 0);
            rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_MOVEMENT_OVERRIDE);
            ar.onTick(mc, MC_26_1_2);
            check(!keyDown(opt, "keyUp") && keyDown(opt, "keyLeft") && keyDown(opt, "keyJump") && keyDown(opt, "keyShift") && !keyDown(opt, "keyAttack"), "26 key-bitmap applied");
            eq(inv.getClass().getField("selected").getInt(inv), 2, "26 key-bitmap KEY_3 selects slot 2");
            // Release on next tick without OUT_MOVEMENT_OVERRIDE
            ar.onTick(mc, MC_26_1_2);
            check(!ar.isVirtualInputActive() && !keyDown(opt, "keyLeft") && !keyDown(opt, "keyJump") && !keyDown(opt, "keyShift"), "26 virtual input released");

            // 9. VirtualPack wrapSources for BOTH CLIENT_RESOURCES & SERVER_DATA + reload refresh
            Set<String> dynNs = new LinkedHashSet<>(Set.of("ember"));
            VirtualPack vp = new VirtualPack(h -> null, () -> "assets/ember/a.png\0data/ember/recipes/x.json".getBytes(), () -> dynNs);
            Class<?> cSrc = cl.loadClass("net.minecraft.server.packs.repository.RepositorySource");
            Object[] cliArr = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1);
            cliArr[0] = cl.loadClass("test.BaseSrc").getConstructor(cl.loadClass("net.minecraft.server.packs.PackType"))
                .newInstance(cl.loadClass("net.minecraft.server.packs.PackType").getField("CLIENT_RESOURCES").get(null));
            Object[] srvArr = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1);
            srvArr[0] = cl.loadClass("test.SrvSrc").getConstructor().newInstance();
            Object[] wCli = vp.wrapSources(cliArr, false), wSrv = vp.wrapSources(srvArr, false);
            List<Object> gotCli = new ArrayList<>(), gotSrv = new ArrayList<>();
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(wCli[1], (java.util.function.Consumer<Object>) gotCli::add);
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(wSrv[1], (java.util.function.Consumer<Object>) gotSrv::add);
            eq(gotCli.size(), 1, "26 VirtualPack emits CLIENT_RESOURCES pack");
            eq(gotSrv.size(), 1, "26 VirtualPack emits SERVER_DATA pack");
            check("CLIENT_RESOURCES".equals(String.valueOf(gotCli.get(0).getClass().getMethod("pt").invoke(gotCli.get(0)))), "26 pack type CLIENT_RESOURCES");
            check("SERVER_DATA".equals(String.valueOf(gotSrv.get(0).getClass().getMethod("pt").invoke(gotSrv.get(0)))), "26 pack type SERVER_DATA");
            dynNs.add("laserio");
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(wSrv[1], (java.util.function.Consumer<Object>) gotSrv::add);
            check(vp.namespaces(true).contains("laserio") && vp.namespaces(false).contains("laserio"), "26 VirtualPack reload refreshes namespaces");
        }
    }

    private static void runWave8Suite121(Path tmp) throws Throwable {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("jd.java", "public record jd(int x, int y, int z) { public long a() { return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL); } }");
        s.put("ji.java", "public enum ji { a, b, c, d, e, f; }");
        s.put("akr.java", "public record akr(String ns, String path) { public static akr a(String s) { return c(s); } public static akr c(String s) { int i = s.indexOf(':'); return i < 0 ? new akr(\"minecraft\", s) : new akr(s.substring(0,i), s.substring(i+1)); } public static akr a(String n, String p) { return new akr(n, p); } public String b() { return ns; } public String a() { return path; } @Override public String toString() { return ns + ':' + path; } }");
        s.put("akq.java", "public record akq(akr id) { public akr a() { return id; } }");
        s.put("jr.java", "public interface jr<T> extends Iterable<T> { T a(int id); }");
        s.put("js.java", "import java.util.*; public class js<T> { public final List<T> list = new ArrayList<>(); public int a(Object v) { return list.indexOf(v); } @SuppressWarnings(\"unchecked\") public void b(Object v) { list.add((T) v); } }");
        s.put("jz.java", "public interface jz<T> extends jr<T> { boolean d(akr id); T a(akr id); akr b(Object v); void put(akr id, T v); static <V, T extends V> T a(jz<V> r, akr k, T v) { r.put(k, v); return v; } }");
        s.put("SReg.java", "import java.util.*; public class SReg<T> implements jz<T> { public final List<T> list = new ArrayList<>(); public final Map<String, T> map = new LinkedHashMap<>(); public final Map<Object, akr> rev = new IdentityHashMap<>(); public void put(akr id, T v) { map.put(id.toString(), v); rev.put(v, id); if (!list.contains(v)) list.add(v); } public boolean d(akr id) { return map.containsKey(id.toString()); } public T a(akr id) { return map.get(id.toString()); } public akr b(Object v) { return rev.get(v); } public T a(int i) { return (i >= 0 && i < list.size()) ? list.get(i) : null; } public Iterator<T> iterator() { return list.iterator(); } }");
        s.put("duf.java", "import java.util.*; public class duf<T extends Comparable<T>> { public final String name; public final List<T> vals; public duf(String n, List<T> v) { name = n; vals = v; } }");
        s.put("dts.java", "import java.util.*; public class dts { public static final duf<ji> P = new duf<>(\"facing\", List.of(ji.c, ji.f, ji.d, ji.e, ji.b, ji.a)); public static final duf<ji> R = new duf<>(\"facing\", List.of(ji.c, ji.d, ji.e, ji.f)); public static final duf<Boolean> r = new duf<>(\"lit\", List.of(Boolean.TRUE, Boolean.FALSE)); public static final duf<Boolean> w = new duf<>(\"powered\", List.of(Boolean.TRUE, Boolean.FALSE)); public static final duf<Boolean> C = new duf<>(\"waterlogged\", List.of(Boolean.TRUE, Boolean.FALSE)); }");
        s.put("dtd.java", "import java.util.*; public class dtd<O, S> { public final List<dtc> states = new ArrayList<>(); public dtd(O o, List<duf<?>> ps) { List<Map<duf<?>, Comparable<?>>> acc = new ArrayList<>(); acc.add(new LinkedHashMap<>()); for (duf<?> p : ps) { List<Map<duf<?>, Comparable<?>>> nx = new ArrayList<>(); for (var m : acc) for (var v : p.vals) { var nm = new LinkedHashMap<>(m); nm.put(p, (Comparable<?>) v); nx.add(nm); } acc = nx; } for (var m : acc) states.add(new dtc(o, m)); } public List<dtc> a() { return states; } public static class a<O, S> { public final List<duf<?>> added = new ArrayList<>(); private final Set<String> names = new HashSet<>(); public a<O, S> a(duf<?>... ps) { for (duf<?> p : ps) { if (!names.add(p.name)) throw new IllegalArgumentException(\"dup: \" + p.name); added.add(p); } return this; } } }");
        s.put("exv.java", "public record exv(double x0, double y0, double z0, double x1, double y1, double z1) {}");
        s.put("exh.java", "public interface exh {}");
        s.put("dcc.java", "public interface dcc {}");
        s.put("dcw.java", "public class dcw {}");
        s.put("btn.java", "public class btn { public int an() { return 4; } }");
        s.put("cmx.java", "public class cmx extends btn {}");
        s.put("cuq.java", "public class cuq {}");
        s.put("ewy.java", "public record ewy(jd pos, ji dir) { public jd a() { return pos; } public ji b() { return dir; } }");
        s.put("bqr.java", "public enum bqr { a, b, c, d, e, f; }");
        s.put("dtc.java", "import java.util.*; public class dtc { public final Object blk; public final Map<duf<?>, Comparable<?>> vals; public int initCacheCount, light; public exv cachedShape; public dtc(Object b, Map<duf<?>, Comparable<?>> v) { blk = b; vals = v; } public Comparable<?> c(duf<?> p) { Comparable<?> v = vals.get(p); if (v == null) throw new IllegalArgumentException(p.name); return v; } public dtc a(duf<?> p, Comparable<?> v) { var m = new LinkedHashMap<>(vals); m.put(p, v); if (blk instanceof dfy b && b.l() != null) for (dtc s : b.l().a()) if (s.vals.equals(m)) return s; return new dtc(blk, m); } public void a() { initCacheCount++; if (blk instanceof dfy b) cachedShape = b.probeShape(this); } public dfy b() { return (dfy) blk; } }");
        s.put("dtb.java", "import java.util.function.ToIntFunction; public class dtb { public static class d { public boolean noOcc; @SuppressWarnings(\"unchecked\") public ToIntFunction<Object> lightFn; public static d a() { return new d(); } public d a(float a, float b) { return this; } @SuppressWarnings(\"unchecked\") public d a(ToIntFunction<?> f) { lightFn = (ToIntFunction<Object>) f; return this; } public d c() { noOcc = true; return this; } public d m() { return this; } } }");
        s.put("brd.java", "public interface brd {}");
        s.put("dcx.java", "public interface dcx {}");
        s.put("bre.java", "public interface bre { brd a(dtc s, dcx l, jd p); }");
        s.put("dfy.java", "import java.util.*; public class dfy { public static final js<dtc> q = new js<>(); public static final Map<Integer, dtc> BY = new HashMap<>(); public static int boxCalls; protected final dtd<dfy, dtc> E; private dtc d; public final boolean noOcc; public int superPlaced, superRemoved; public dfy(dtb.d p) { noOcc = p.noOcc; var b = new dtd.a<dfy, dtc>(); a(b); E = new dtd<>(this, b.added); if (p.lightFn != null) for (dtc st : E.a()) st.light = p.lightFn.applyAsInt(st); d = E.a().get(0); } protected void a(dtd.a<dfy, dtc> b) {} public dtd<dfy, dtc> l() { return E; } protected final void k(dtc s) { d = s; } public final dtc o() { return d; } public static dtc a(int id) { return BY.get(id); } public static exv a(double a, double b, double c, double d, double e, double f) { boxCalls++; return new exv(a, b, c, d, e, f); } public exv probeShape(dtc s) { return a(s, null, null, null); } public exv probeCollision(dtc s) { return b(s, null, null, null); } public bqr probeUse(dtc s, dcw l, jd p, cmx pl, ewy h) { return a(s, l, p, pl, h); } public void probeRemove(dtc s, dcw l, jd p, dtc ns, boolean m) { a(s, l, p, ns, m); } protected exv a(dtc s, dcc l, jd p, exh c) { return null; } protected exv b(dtc s, dcc l, jd p, exh c) { return null; } protected bqr a(dtc s, dcw l, jd p, cmx pl, ewy h) { return bqr.e; } public void a(dcw l, jd p, dtc s, btn e, cuq i) { superPlaced++; } protected void a(dtc s, dcw l, jd p, dtc ns, boolean m) { superRemoved++; } }");
        s.put("cvo.java", "public enum cvo { a, b, c, d }");
        s.put("gfh.java", "public class gfh { public final String name; public static final gfh SOLID = new gfh(\"solid\"), CUTOUT_MIP = new gfh(\"cutout_mipped\"), CUTOUT = new gfh(\"cutout\"), TRANS = new gfh(\"translucent\"); gfh(String n) { name = n; } public static gfh c() { return SOLID; } public static gfh d() { return CUTOUT_MIP; } public static gfh e() { return CUTOUT; } public static gfh f() { return TRANS; } }");
        s.put("geu.java", "import java.util.*; public class geu { private static final Map<dfy, gfh> a = new HashMap<>(); }");
        s.put("cul.java", "public class cul { public final a props; public cul(a p) { if (p.dur > 0 && p.max > 1) throw new IllegalStateException(\"damageable+stackable\"); this.props = p; } public static class a { public int max = 64, dur; public cvo rar = cvo.a; public boolean fire; public a() {} public a a(int n) { max = n; return this; } public a b(int d) { dur = d; max = 1; return this; } public a a(cvo r) { rar = r; return this; } public a a() { fire = true; return this; } } }");
        s.put("cso.java", "public class cso extends cul { public cso(dfy b, a p) { super(p); } }");
        s.put("lk.java", "public interface lk { String id(); }");
        s.put("lq.java", "public record lq(String id) implements lk {}");
        s.put("lt.java", "public class lt { public static final SReg<dfy> e = new SReg<>(); public static final SReg<cul> g = new SReg<>(); public static final SReg<lk> i = new SReg<>(); static { var st = new dfy(dtb.d.a()); e.put(akr.c(\"minecraft:air\"), new dfy(dtb.d.a())); e.put(akr.c(\"minecraft:stone\"), st); dfy.BY.put(7, st.o()); i.put(akr.c(\"minecraft:flame\"), new lq(\"flame\")); } }");
        s.put("et.java", "public class et { public final boolean sup; public et(boolean s) { sup = s; } public et a() { return new et(true); } }");
        s.put("eu.java", "import java.util.*; public class eu { public final List<String> cmds = new ArrayList<>(); public final List<Boolean> sup = new ArrayList<>(); public void a(et s, String c) { cmds.add(c); sup.add(s.sup); } }");
        s.put("aqu.java", "import java.util.*; public class aqu extends dcw { public final String dim; public final Map<jd, dtc> blocks = new LinkedHashMap<>(); public final List<String> parts = new ArrayList<>(); public aqu(String d) { dim = d; } public akq af() { return new akq(akr.c(dim)); } public boolean a(jd p, dtc s, int f) { blocks.put(p, s); return true; } public boolean a(jd p, boolean m) { blocks.remove(p); return true; } public int a(lk o, double x, double y, double z, int c, double dx, double dy, double dz, double spd) { parts.add(o.id() + \":\" + c); return c; } }");
        s.put("aqv.java", "public class aqv { public final int id; public aqu lvl; public double x, y, z; public float yaw, pitch; public aqv(int id, aqu l) { this.id = id; lvl = l; } public int an() { return id; } public aqu dO() { return lvl; } public float dE() { return yaw; } public float dG() { return pitch; } public void a(aqu l, double x, double y, double z, float yw, float pt) { lvl = l; this.x = x; this.y = y; this.z = z; yaw = yw; pitch = pt; } }");
        s.put("aur.java", "import java.util.*; public class aur { public final List<aqv> ps; public aur(List<aqv> l) { ps = l; } public List<aqv> t() { return ps; } }");
        s.put("wz.java", "public record wz(String s) { public static wz i() { return new wz(\"\"); } public static wz b(String s) { return new wz(s); } }");
        s.put("fhz.java", "public class fhz {}");
        s.put("fod.java", "public class fod { public fod(wz c) {} public boolean k() { return true; } public void b(fhz g, int a, int b, float c) {} protected void a(float f) {} }");
        s.put("fgm.java", "public class fgm { public boolean down; public void a(boolean d) { down = d; } }");
        s.put("fgs.java", "public class fgs { public boolean n = true; public final fgm w = new fgm(), x = new fgm(), y = new fgm(), z = new fgm(), A = new fgm(), B = new fgm(), C = new fgm(), G = new fgm(), H = new fgm(); }");
        s.put("cmw.java", "public class cmw { public int k; }");
        s.put("cmu.java", "public class cmu { public boolean b, c; public float f; public void a(float v) { f = v; } }");
        s.put("geb.java", "public class geb { public final cmw inv = new cmw(); public final cmu ab = new cmu(); public float yaw, pitch, head; public double vx, vy, vz; public cmw fY() { return inv; } public cmu fZ() { return ab; } public void t(float v) { yaw = v; } public void u(float v) { pitch = v; } public void o(float v) { head = v; } public void n(double x, double y, double z) { vx = x; vy = y; vz = z; } }");
        s.put("fzf.java", "import java.util.*; public class fzf { public final List<String> parts = new ArrayList<>(); public void a(lk o, double x, double y, double z, double vx, double vy, double vz) { parts.add(o.id()); } }");
        s.put("fzw.java", "import java.util.*; public class fzw { public final List<String> sent = new ArrayList<>(); public void c(String s) { sent.add(s); } }");
        s.put("ass.java", "public enum ass { a(\"assets\"), b(\"data\"); final String d; ass(String d) { this.d = d; } public String a() { return d; } }");
        s.put("atw.java", "import java.io.IOException; public interface atw<T> { T get() throws IOException; }");
        s.put("asq.java", "import java.io.*; import java.util.*; import java.util.function.BiConsumer; public interface asq extends AutoCloseable { interface a extends BiConsumer<akr, atw<InputStream>> {} atw<InputStream> a(String... n); atw<InputStream> a(ass t, akr id); void a(ass t, String ns, String pfx, asq.a out); Set<String> a(ass t); <T> T a(Object m); Object a(); String b(); Optional<?> c(); void close(); }");
        s.put("atq.java", "public enum atq { b, c }");
        s.put("asp.java", "import java.util.Optional; public record asp(String id, wz t, atq s, Optional<?> k) {}");
        s.put("atm.java", "import java.util.*; public record atm(asp l, c s, ass pt, asr sel) { public enum b { a, b } public interface c { asq a(asp l); } public static atm a(asp l, c s, ass pt, asr sel) { return s.a(l).a(atf.b) != null ? new atm(l, s, pt, sel) : null; } }");
        s.put("asr.java", "public record asr(boolean req, atm.b pos, boolean fix) {}");
        s.put("atf.java", "import java.util.Optional; public record atf(wz d, int fmt, Optional<?> sup) { public static final Object b = new Object(); }");
        s.put("ae.java", "public interface ae { int a(ass t); }");
        s.put("ab.java", "public class ab { public static ae b() { return t -> t == ass.b ? 48 : 34; } }");
        s.put("atr.java", "import java.util.function.Consumer; public interface atr { void loadPacks(Consumer<atm> out); }");
        s.put("Base121.java", "import java.util.function.Consumer; public class Base121 implements atr { private final ass d; public Base121(ass t) { d = t; } public void loadPacks(Consumer<atm> o) {} }");
        s.put("Srv121.java", "import java.util.*; import java.util.concurrent.Executor; public class Srv121 implements Executor { public final aqu ow = new aqu(\"minecraft:overworld\"), nether = new aqu(\"minecraft:the_nether\"); public final eu cmds = new eu(); public final aqv p1 = new aqv(1, ow), p2 = new aqv(9, ow); public final aur plist = new aur(List.of(p1, p2)); public final List<Runnable> q = new ArrayList<>(); public boolean same; public boolean bx() { return same; } public void execute(Runnable r) { q.add(r); } public void drain() { var c = new ArrayList<>(q); q.clear(); c.forEach(Runnable::run); } public aqu I() { return ow; } public Iterable<aqu> K() { return List.of(ow, nether); } public eu aH() { return cmds; } public et aI() { return new et(false); } public aur ah() { return plist; } }");
        s.put("Mc121W8.java", "public class Mc121W8 { public final fgs m = new fgs(); public final geb s = new geb(); public final fzf r = new fzf(); public final fzw conn = new fzw(); public fod y; public Srv121 sp; public int atk, use; public Srv121 V() { return sp; } public fzw L() { return conn; } public void a(fod scr) { y = scr; } private boolean bl() { atk++; return true; } private void bm() { use++; } }");

        try (var cl = compileStubs(tmp.resolve("w8-121"), s)) {
            MarrowBridge.clearBlockShapes();
            MarrowBridge.activeHooksMask = 0L;
            MarrowBridge.registerBlockShape(1, 4, 4, 4, 12, 12, 12);
            MarrowBridge.hasRenderLayers = false;
            byte[] mcnt = withMshp(buildContentMcnt(
                new String[] { "ember:forge", "ember:node", "ember:valve" },
                new int[] { ClotContentReader.STATE_FACING | ClotContentReader.STATE_LIT,
                    ClotContentReader.STATE_FACING_6 | ClotContentReader.STATE_WATERLOGGED | ClotContentReader.STATE_POWERED,
                    ClotContentReader.STATE_FACING | ClotContentReader.STATE_FACING_6 },
                new int[] { ClotContentReader.BLK_OPAQUE, ClotContentReader.BLK_OPAQUE, ClotContentReader.BLK_WATERLOGGABLE | ClotContentReader.BLK_SUB_BOX_SHAPE },
                new int[] { 13, 12, 0 },
                new int[] { ClotContentReader.RENDER_SOLID, ClotContentReader.RENDER_CUTOUT, ClotContentReader.RENDER_TRANSLUCENT },
                new String[] { "ember:blade", "ember:ingot", "ember:grinding_ball", "ember:big_stack", "ember:node", "ember:ember_chestplate" },
                new int[] { 1, 16, 64, 200, 64, 1 },
                new int[] { 1561, 0, 250, 0, 0, 240 },
                new int[] { ClotContentReader.RARITY_RARE, ClotContentReader.RARITY_UNCOMMON, ClotContentReader.RARITY_EPIC, 9, ClotContentReader.RARITY_UNCOMMON, ClotContentReader.RARITY_RARE },
                new int[] { 2, 0, 9, 0, ClotContentReader.ITEM_CAT_BLOCK, ClotContentReader.ITEM_CAT_ARMOR },
                new int[] { ClotContentReader.ITEM_FIREPROOF, 0, 0, 0, 0, ClotContentReader.ITEM_FIREPROOF },
                new int[] { 0, 0, 0, 0, 0, ClotContentReader.ARMOR_CHEST }),
                new int[] { 2 }, new long[] { 0x101010000000L });
            NativeRuntime rt = mockClotRuntime(tmp, mcnt);
            AdapterRegistry ar = new AdapterRegistry(rt);
            MarrowBridge.dispatcher = ar;
            Object mc = cl.loadClass("Mc121W8").getConstructor().newInstance();
            Object srv = cl.loadClass("Srv121").getConstructor().newInstance();
            ar.onInit(mc, MC_1_21_1);
            ar.onRegisterContent(MC_1_21_1);

            Class<?> cBlk = cl.loadClass("dfy"), cDtc = cl.loadClass("dtc"), cDts = cl.loadClass("dts"), cAkr = cl.loadClass("akr");
            Object reg = cl.loadClass("lt").getField("e").get(null);
            Object forge = reg.getClass().getMethod("a", cAkr).invoke(reg, cAkr.getMethod("c", String.class).invoke(null, "ember:forge"));
            Object node = reg.getClass().getMethod("a", cAkr).invoke(reg, cAkr.getMethod("c", String.class).invoke(null, "ember:node"));
            Object valve = reg.getClass().getMethod("a", cAkr).invoke(reg, cAkr.getMethod("c", String.class).invoke(null, "ember:valve"));
            Object sd = cBlk.getMethod("l").invoke(forge);
            eq(((List<?>) sd.getClass().getMethod("a").invoke(sd)).size(), 8, "121 ember:forge has 8 states");
            List<?> nodeStates = (List<?>) cBlk.getMethod("l").invoke(node).getClass().getMethod("a").invoke(cBlk.getMethod("l").invoke(node));
            eq(nodeStates.size(), 24, "121 ember:node has 24 states");
            eq(((List<?>) cBlk.getMethod("l").invoke(valve).getClass().getMethod("a").invoke(cBlk.getMethod("l").invoke(valve))).size(), 12, "121 ember:valve has 12 states");
            check(cBlk.getField("noOcc").getBoolean(valve), "121 BLK_SUB_BOX_SHAPE sets noOcclusion");
            check(!cBlk.getField("noOcc").getBoolean(forge), "121 solid opaque forge occludes");
            check(cBlk.getField("noOcc").getBoolean(node), "121 RENDER_CUTOUT sets noOcclusion even with BLK_OPAQUE");
            Object ds = cBlk.getMethod("o").invoke(forge);
            eq(cDtc.getField("light").getInt(ds), 0, "121 forge unlit light=0");
            Object forgeLit = cDtc.getMethod("a", cl.loadClass("duf"), Comparable.class).invoke(ds, cDts.getField("r").get(null), Boolean.TRUE);
            eq(cDtc.getField("light").getInt(forgeLit), 13, "121 forge lit light=13");
            eq(cDtc.getField("light").getInt(cBlk.getMethod("o").invoke(node)), 12, "121 node static light=12");
            check(!MarrowBridge.hasRenderLayers, "121 uses geu.a not SectionCompiler gate");
            var fGeuMap = cl.loadClass("geu").getDeclaredField("a"); fGeuMap.setAccessible(true);
            @SuppressWarnings("unchecked") Map<Object, Object> geuMap = (Map<Object, Object>) fGeuMap.get(null);
            Class<?> cGfh = cl.loadClass("gfh");
            check(!geuMap.containsKey(forge), "121 solid forge not added to geu.a");
            check(geuMap.get(node) == cGfh.getField("CUTOUT").get(null), "121 node cutout registered in geu.a");
            check(geuMap.get(valve) == cGfh.getField("TRANS").get(null), "121 valve translucent registered in geu.a");
            // Item properties on 1.21.1
            Object itmReg = cl.loadClass("lt").getField("g").get(null); var mGetI = itmReg.getClass().getMethod("a", cAkr); var mAkr = cAkr.getMethod("c", String.class);
            Class<?> cCul = cl.loadClass("cul");
            Object pBlade = cCul.getField("props").get(mGetI.invoke(itmReg, mAkr.invoke(null, "ember:blade")));
            eq(pBlade.getClass().getField("dur").getInt(pBlade), 1561, "121 blade dur=1561");
            eq(pBlade.getClass().getField("max").getInt(pBlade), 1, "121 blade max=1");
            check("c".equals(String.valueOf(pBlade.getClass().getField("rar").get(pBlade))), "121 blade rarity=cvo.c (RARE)");
            check(pBlade.getClass().getField("fire").getBoolean(pBlade), "121 blade fireResistant");
            Object pIngot = cCul.getField("props").get(mGetI.invoke(itmReg, mAkr.invoke(null, "ember:ingot")));
            eq(pIngot.getClass().getField("max").getInt(pIngot), 16, "121 ingot max=16");
            check("b".equals(String.valueOf(pIngot.getClass().getField("rar").get(pIngot))), "121 ingot rarity=cvo.b (UNCOMMON)");
            check(!pIngot.getClass().getField("fire").getBoolean(pIngot), "121 ingot not fireResistant");
            Object pGb = cCul.getField("props").get(mGetI.invoke(itmReg, mAkr.invoke(null, "ember:grinding_ball")));
            eq(pGb.getClass().getField("dur").getInt(pGb), 250, "121 grinding_ball dur=250");
            eq(pGb.getClass().getField("max").getInt(pGb), 1, "121 grinding_ball max=1");
            check("d".equals(String.valueOf(pGb.getClass().getField("rar").get(pGb))), "121 grinding_ball rarity=cvo.d (EPIC)");
            Object pBig = cCul.getField("props").get(mGetI.invoke(itmReg, mAkr.invoke(null, "ember:big_stack")));
            eq(pBig.getClass().getField("max").getInt(pBig), 99, "121 big_stack clamped 99");
            check("a".equals(String.valueOf(pBig.getClass().getField("rar").get(pBig))), "121 out-of-range rarity ignored");
            Object nodeItm = mGetI.invoke(itmReg, mAkr.invoke(null, "ember:node"));
            check(cl.loadClass("cso").isInstance(nodeItm), "121 node BlockItem registered");
            check("b".equals(String.valueOf(cCul.getField("props").get(nodeItm).getClass().getField("rar").get(cCul.getField("props").get(nodeItm)))), "121 node BlockItem rarity=UNCOMMON");
            Object chest121 = mGetI.invoke(itmReg, mAkr.invoke(null, "ember:ember_chestplate"));
            check(chest121 != null && !cl.loadClass("cso").isInstance(chest121), "121 armor item safely registered as MarrowProxyItem");
            Object pChest121 = cCul.getField("props").get(chest121);
            eq(pChest121.getClass().getField("dur").getInt(pChest121), 240, "121 armor dur=240");
            eq(pChest121.getClass().getField("max").getInt(pChest121), 1, "121 armor max=1");
            check(pChest121.getClass().getField("fire").getBoolean(pChest121), "121 armor fireResistant");
            @SuppressWarnings("unchecked") Map<Object, Object> vals = (Map<Object, Object>) cDtc.getField("vals").get(ds);
            check("c".equals(String.valueOf(vals.get(cDts.getField("R").get(null)))), "121 forge default facing=ji.c (NORTH)");
            check(Boolean.FALSE.equals(vals.get(cDts.getField("r").get(null))), "121 forge default lit=false");
            Object nodeDef = cBlk.getMethod("o").invoke(node);
            @SuppressWarnings("unchecked") Map<Object, Object> nvals = (Map<Object, Object>) cDtc.getField("vals").get(nodeDef);
            check("c".equals(String.valueOf(nvals.get(cDts.getField("P").get(null)))), "121 node default facing6=ji.c (NORTH)");
            check(Boolean.FALSE.equals(nvals.get(cDts.getField("w").get(null))), "121 node default powered=false");
            check(Boolean.FALSE.equals(nvals.get(cDts.getField("C").get(null))), "121 node default waterlogged=false");
            Object stReg = cBlk.getField("q").get(null);
            List<?> allReg = (List<?>) stReg.getClass().getField("list").get(stReg);
            eq(allReg.size(), 44, "121 all 44 states registered in dfy.q");
            for (Object rs : allReg) eq(cDtc.getField("initCacheCount").getInt(rs), 1, "121 dtc.a() initCache called once per state");
            Object initShape = cDtc.getField("cachedShape").get(nodeDef);
            check("exv[x0=4.0, y0=4.0, z0=4.0, x1=12.0, y1=12.0, z1=12.0]".equals(String.valueOf(initShape)), "121 initCache saw pre-registered non-cube shape: " + initShape);
            Object valveDef = cBlk.getMethod("o").invoke(valve);
            check("exv[x0=0.0, y0=0.0, z0=0.0, x1=0.0, y1=0.0, z1=0.0]".equals(String.valueOf(cDtc.getField("cachedShape").get(valveDef))), "121 initCache saw MSHP empty box before initCache");
            int boxesBefore = cBlk.getField("boxCalls").getInt(null);
            Object sh1 = cBlk.getMethod("probeShape", cDtc).invoke(node, nodeDef);
            Object sh2 = cBlk.getMethod("probeShape", cDtc).invoke(node, nodeDef);
            Object sh3 = cBlk.getMethod("probeCollision", cDtc).invoke(node, nodeDef);
            check(sh1 == initShape && sh1 == sh2 && sh1 == sh3, "121 getShape/getCollisionShape return cached same ref");
            eq(cBlk.getField("boxCalls").getInt(null), boxesBefore, "121 zero dfy.a(box) allocs on repeat call");
            ar.content.registerBlockShape(1, 2, 0, 2, 14, 10, 14);
            Object sh4 = cBlk.getMethod("probeShape", cDtc).invoke(node, nodeDef);
            check(sh4 != sh1 && sh4 == cBlk.getMethod("probeShape", cDtc).invoke(node, nodeDef) && "exv[x0=2.0, y0=0.0, z0=2.0, x1=14.0, y1=10.0, z1=14.0]".equals(String.valueOf(sh4)), "121 runtime registerBlockShape refreshes cached ref");
            for (Object ns : nodeStates) check(cDtc.getField("initCacheCount").getInt(ns) == 2 && cDtc.getField("cachedShape").get(ns) == sh4, "121 runtime registerBlockShape re-runs dtc.a()");
            Class<?> cBqr = cl.loadClass("bqr"), cJd = cl.loadClass("jd"), cDcw = cl.loadClass("dcw");
            Class<?> cCmx = cl.loadClass("cmx"), cBtn = cl.loadClass("btn"), cCuq = cl.loadClass("cuq"), cEwy = cl.loadClass("ewy"), cJi = cl.loadClass("ji");
            Object bqrPass = cBqr.getField("e").get(null), bqrConsume = cBqr.getField("c").get(null);
            Object jdPos = cJd.getConstructor(int.class, int.class, int.class).newInstance(1, 65, 2);
            Object owLvl = srv.getClass().getField("ow").get(srv);
            Object plObj = cCmx.getConstructor().newInstance(), hit = cEwy.getConstructor(cJd, cJi).newInstance(jdPos, cJi.getField("b").get(null));
            int[] hookHits = new int[4];
            MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
                @Override public int onHook(long b) { return 0; }
                @Override public void onInit(Object m, int t) {} @Override public void onTick(Object m, int t) {} @Override public void onShutdown(Object m) {}
                @Override public void onResize(Object g, int w, int h) {} @Override public void onFrameBegin(Object m) {} @Override public void onFrameEnd(Object m) {}
                @Override public void onWorldPost(Object g, Object mv, Object p, int t) {} @Override public void onHud(Object g, float pt, int t) {}
                @Override public void onServerTick(Object sv) {} @Override public void onPlayerJoin(Object p) {} @Override public void onPlayerLeave(Object p) {} @Override public void onNetC2S(Object p) {}
                @Override public Object interactionResult(int code, int t) { return ar.interactionResult(code, t); }
                @Override public int onBlockUse(int id, Object st, Object lv, Object p, Object pl, Object h, int t) { hookHits[0]++; hookHits[3] = id; ar.onBlockUse(id, st, lv, p, pl, h, t); return OUT_CANCEL_EVENT; }
                @Override public void onBlockPlace(int id, Object st, Object lv, Object p, Object pl, Object sk, int t) { hookHits[1]++; hookHits[3] = id; }
                @Override public void onBlockBreak(int id, Object st, Object lv, Object p, boolean mv, int t) { hookHits[2]++; hookHits[3] = id; }
            };
            MarrowBridge.activeHooksMask = 0L;
            check(cBlk.getMethod("probeUse", cDtc, cDcw, cJd, cCmx, cEwy).invoke(node, nodeDef, owLvl, jdPos, plObj, hit) == bqrPass, "121 useWithoutItem gated -> bqr.e");
            cBlk.getMethod("a", cDcw, cJd, cDtc, cBtn, cCuq).invoke(node, owLvl, jdPos, nodeDef, plObj, cCuq.getConstructor().newInstance());
            cBlk.getMethod("probeRemove", cDtc, cDcw, cJd, cDtc, boolean.class).invoke(node, nodeDef, owLvl, jdPos, ds, false);
            check(hookHits[0] == 0 && hookHits[1] == 0 && hookHits[2] == 0, "121 proxy hooks skipped when mask=0");
            MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
            check(cBlk.getMethod("probeUse", cDtc, cDcw, cJd, cCmx, cEwy).invoke(node, nodeDef, owLvl, jdPos, plObj, hit) == bqrConsume, "121 useWithoutItem fires -> bqr.c");
            check(hookHits[0] == 1 && hookHits[3] == 1, "121 onBlockUse defId=1");
            MarrowBridge.activeHooksMask = HOOK_BLOCK_PLACE | HOOK_BLOCK_BREAK;
            cBlk.getMethod("a", cDcw, cJd, cDtc, cBtn, cCuq).invoke(node, owLvl, jdPos, nodeDef, plObj, cCuq.getConstructor().newInstance());
            cBlk.getMethod("probeRemove", cDtc, cDcw, cJd, cDtc, boolean.class).invoke(node, nodeDef, owLvl, jdPos, nodeDef, false);
            check(hookHits[2] == 0, "121 onRemove skips onBlockBreak on same-block state change");
            cBlk.getMethod("probeRemove", cDtc, cDcw, cJd, cDtc, boolean.class).invoke(node, nodeDef, owLvl, jdPos, ds, false);
            check(hookHits[1] == 1 && hookHits[2] == 1 && cBlk.getField("superPlaced").getInt(node) == 2 && cBlk.getField("superRemoved").getInt(node) == 3, "121 setPlacedBy/onRemove fired + super called");
            MarrowBridge.dispatcher = ar; MarrowBridge.activeHooksMask = 0L; MarrowBridge.clearBlockShapes();

            ContentBridge cb = ar.content;
            // Client-only particle when no server
            var pt = java.nio.ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt((int) xxh64("minecraft:flame")).putInt(3).putFloat(1f).putFloat(2f).putFloat(3f).putInt(0);
            cb.handleCommand(CMD_PARTICLE_BATCH, 0, pt.array(), mc, null, true, 0L);
            check(List.of("flame").equals(mc.getClass().getField("r").get(mc).getClass().getField("parts").get(mc.getClass().getField("r").get(mc))), "121 client addParticle");
            // Remote MP CMD_EXEC
            cb.handleCommand(CMD_EXEC, 0, "/weather clear".getBytes(), mc, null, true, 0L);
            check(List.of("weather clear").equals(mc.getClass().getField("conn").get(mc).getClass().getField("sent").get(mc.getClass().getField("conn").get(mc))), "121 CMD_EXEC MP fallback");
            // Integrated server CMD_EXEC queued off-thread + suppressed
            mc.getClass().getField("sp").set(mc, srv);
            cb.handleCommand(CMD_EXEC, 0, "/save-all flush".getBytes(), mc, null, true, 0L);
            eq(cb.serverQueuedCount, 1, "121 CMD_EXEC queued off-thread");
            srv.getClass().getMethod("drain").invoke(srv);
            Object cmds = srv.getClass().getField("cmds").get(srv);
            check(List.of("save-all flush").equals(cmds.getClass().getField("cmds").get(cmds)) && List.of(Boolean.TRUE).equals(cmds.getClass().getField("sup").get(cmds)), "121 CMD_EXEC suppressed on server");
            srv.getClass().getField("same").setBoolean(srv, true);
            // CMD_SET_BLOCK + CMD_TELEPORT cross-dim + CMD_SELECT_HOTBAR
            byte[] sb = java.nio.ByteBuffer.allocate(16 + "ember:forge".length()).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(4).putInt(64).putInt(5).putInt(0).put("ember:forge".getBytes()).array();
            cb.handleCommand(CMD_SET_BLOCK, 0, sb, mc, null, true, 0L);
            eq(((Map<?, ?>) srv.getClass().getField("ow").get(srv).getClass().getField("blocks").get(srv.getClass().getField("ow").get(srv))).size(), 1, "121 CMD_SET_BLOCK ember:forge");
            var tp40 = java.nio.ByteBuffer.allocate(40).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putDouble(8.0).putDouble(70.0).putDouble(-4.0).putInt(-1).putFloat(-45f).putFloat(15f).putInt(9);
            cb.handleCommand(CMD_TELEPORT, 0, tp40.array(), mc, null, true, 0L);
            Object p2 = srv.getClass().getField("p2").get(srv);
            check(p2.getClass().getField("lvl").get(p2) == srv.getClass().getField("nether").get(srv) && p2.getClass().getField("yaw").getFloat(p2) == -45f, "121 CMD_TELEPORT cross-dim");
            cb.handleCommand(CMD_SELECT_HOTBAR, 0, new byte[] { 3 }, mc, null, true, 0L);
            Object pl = mc.getClass().getField("s").get(mc);
            eq(pl.getClass().getField("inv").get(pl).getClass().getField("k").getInt(pl.getClass().getField("inv").get(pl)), 3, "121 hotbar slot 3 (cmw.k)");
            // CMD_OPEN_SCREEN
            pushCmd(rt, CMD_OPEN_SCREEN, 1, java.nio.ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort((short) 0).putShort((short) 5).array());
            ar.onTick(mc, MC_1_21_1);
            check(mc.getClass().getField("y").get(mc) != null && Boolean.FALSE.equals(mc.getClass().getField("y").get(mc).getClass().getMethod("k").invoke(mc.getClass().getField("y").get(mc))), "121 MarrowCursorScreen opened");
            pushCmd(rt, CMD_OPEN_SCREEN, 0, java.nio.ByteBuffer.allocate(16).array());
            ar.onTick(mc, MC_1_21_1);
            check(mc.getClass().getField("y").get(mc) == null, "121 MarrowCursorScreen closed");
            // VirtualInput 1.21.1
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, 90f); rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH + 4L, -30f);
            rt.frame.set(INT_LE, HF_OUT_MOVE_FLAGS, MOVE_ALLOW_FLIGHT | MOVE_SET_THRUST | MOVE_BACK | MOVE_RIGHT | MOVE_ATTACK | MOVE_USE | MOVE_SET_ANGLES);
            rt.frame.set(FLOAT_LE, HF_OUT_MOVE_THRUST, 0.25f);
            rt.frame.set(INT_LE, OFF_OUT_FLAGS, OUT_MOVEMENT_OVERRIDE);
            ar.onTick(mc, MC_1_21_1);
            Object opt = mc.getClass().getField("m").get(mc), ab = pl.getClass().getField("ab").get(pl);
            check(pl.getClass().getField("yaw").getFloat(pl) == 90f && pl.getClass().getField("pitch").getFloat(pl) == -30f && pl.getClass().getField("head").getFloat(pl) == 90f, "121 angles applied");
            check(ab.getClass().getField("c").getBoolean(ab) && pl.getClass().getField("vx").getDouble(pl) == 0.25, "121 abilities + thrust");
            check(keyDown(opt, "y") && keyDown(opt, "z") && keyDown(opt, "H") && keyDown(opt, "G") && !keyDown(opt, "w"), "121 keys applied");
            eq(mc.getClass().getField("atk").getInt(mc), 1, "121 fgo.bl() called");
            eq(mc.getClass().getField("use").getInt(mc), 1, "121 fgo.bm() called");
            ar.onTick(mc, MC_1_21_1);
            check(!ar.isVirtualInputActive() && !keyDown(opt, "y"), "121 virtual input released");
            // VirtualPack wrapSources CLIENT_RESOURCES (ass.a) & SERVER_DATA (ass.b)
            VirtualPack vp = new VirtualPack(h -> null, () -> "data/ember/recipes/a.json".getBytes(), Set::of);
            Class<?> cSrc = cl.loadClass("atr"), cAss = cl.loadClass("ass");
            Object[] ca = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1), sa = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1);
            ca[0] = cl.loadClass("Base121").getConstructor(cAss).newInstance(cAss.getField("a").get(null));
            sa[0] = cl.loadClass("Base121").getConstructor(cAss).newInstance(cAss.getField("b").get(null));
            List<Object> gc = new ArrayList<>(), gs = new ArrayList<>();
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(vp.wrapSources(ca, true)[1], (java.util.function.Consumer<Object>) gc::add);
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(vp.wrapSources(sa, true)[1], (java.util.function.Consumer<Object>) gs::add);
            eq(gc.size(), 1, "121 VirtualPack CLIENT_RESOURCES");
            eq(gs.size(), 1, "121 VirtualPack SERVER_DATA");
            check("a".equals(String.valueOf(gc.get(0).getClass().getMethod("pt").invoke(gc.get(0)))), "121 pack type ass.a");
            check("b".equals(String.valueOf(gs.get(0).getClass().getMethod("pt").invoke(gs.get(0)))), "121 pack type ass.b");
            // Deferred 1.21.1 order: registerContent (freeze) runs before onInit (Minecraft.<init>), preserving vanilla geu.a entries
            geuMap.clear(); Object vanGlass = new Object(); geuMap.put(vanGlass, cGfh.getField("CUTOUT").get(null));
            byte[] mDef = buildContentMcnt(new String[] { "ember:glass_deferred" }, new int[] { 0 }, new int[] { ClotContentReader.BLK_OPAQUE }, new int[] { 0 }, new int[] { ClotContentReader.RENDER_TRANSLUCENT },
                new String[0], new int[0], new int[0], new int[0], new int[0], new int[0]);
            ContentBridge cbDef = new ContentBridge(mockClotRuntime(tmp, mDef));
            cbDef.registerContent(true, cl);
            check(geuMap.size() == 1 && geuMap.get(vanGlass) == cGfh.getField("CUTOUT").get(null), "121 geu.a untouched before client init");
            cbDef.applyClientRenderLayers(true, cl);
            Object glassDef = reg.getClass().getMethod("a", cAkr).invoke(reg, mAkr.invoke(null, "ember:glass_deferred"));
            check(geuMap.get(glassDef) == cGfh.getField("TRANS").get(null) && geuMap.get(vanGlass) == cGfh.getField("CUTOUT").get(null) && geuMap.size() == 2, "121 deferred applyClientRenderLayers preserves vanilla geu.a");
            // Dedicated server (no geu class): graceful no-op
            Map<String, String> srvOnly = new LinkedHashMap<>(s); srvOnly.remove("geu.java"); srvOnly.remove("gfh.java");
            try (var scl = compileStubs(tmp.resolve("w8-121-srv"), srvOnly)) {
                ContentBridge cbSrv = new ContentBridge(mockClotRuntime(tmp, mDef));
                cbSrv.registerContent(true, scl);
                cbSrv.applyClientRenderLayers(true, scl);
                check(cbSrv.blockRenderLayer(scl.loadClass("lt").getField("e").get(null).getClass().getMethod("a", scl.loadClass("akr")).invoke(scl.loadClass("lt").getField("e").get(null), scl.loadClass("akr").getMethod("c", String.class).invoke(null, "ember:glass_deferred"))) == 2, "121 dedicated server without geu does not throw");
            }
        }
    }

    private static long mockMmap(long[] last, long ret, long slot, MemorySegment p, long len) { last[0] = slot; last[1] = p.address(); last[2] = len; last[3]++; return ret; }
    private static int mock2Str(long[] last, int ret, long a0, MemorySegment p1, long l1, MemorySegment p2, long l2) { last[0] = a0; last[1] = p1.address(); last[2] = l1; last[3] = p2.address(); last[4] = l2; last[5]++; return ret; }

    private static void testHostBlockAudit(Path tmp) throws Throwable {
        // 1. VirtualPack: traversal, empty ns/path, invalid UTF-8, 26.1.2 equipment/, proxy equals/null, reload race
        Map<Long, byte[]> store = new HashMap<>();
        byte[] eqJson = "{\"layers\":{\"humanoid\":[{\"texture\":\"ember:ember\"}]}}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] eqPng = { (byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3, 4 }, dotOk = { 7 }, leg = { 9 }, sub = { 5 };
        store.put(xxh64("assets/ember/equipment/ember.json"), eqJson);
        store.put(xxh64("assets/ember/textures/entity/equipment/humanoid/ember.png"), eqPng);
        store.put(xxh64("assets/ember/equipment_extra/x.json"), new byte[] { 1 });
        store.put(xxh64("assets/ember/equipment"), new byte[] { 2 });
        store.put(xxh64("assets/ember/a..b/c.png"), dotOk);
        store.put(xxh64("assets/ember/empty.bin"), new byte[0]);
        store.put(xxh64("ember:empty.bin"), leg);
        store.put(xxh64("sub/ok.txt"), sub);
        store.put(xxh64("assets/secret/x.png"), new byte[] { 42 });
        ByteArrayOutputStream rawIdx = new ByteArrayOutputStream();
        String[] entries = {
            "assets/ember/equipment/ember.json", "assets/ember/textures/entity/equipment/humanoid/ember.png",
            "assets/ember/equipment_extra/x.json", "assets/ember/equipment", "assets/ember/a..b/c.png",
            "assets/../evil/x.png", "assets/ember/../../secret/x.png", "assets/ember/a\\b.png",
            "assets/ember//dup.png", "assets/ember/", "assets//nonamespace.png", ":x.png", "ember:",
            "ember:/lead.png", "assets/a:b/c.png", "pack.mcmeta"
        };
        for (String e : entries) { rawIdx.writeBytes(e.getBytes(java.nio.charset.StandardCharsets.UTF_8)); rawIdx.write(0); }
        rawIdx.writeBytes(new byte[] { 'a','s','s','e','t','s','/', (byte) 0xFF, '/', 'x', 0, 'a','s','s','e','t','s','/','e','m','b','e','r','/', (byte) 0xC2, 0, 'a','s','s','e','t','s','/','e','m','b','e','r','/', (byte) 0xC0, (byte) 0xAF, 0 });
        byte[] rawIdxBytes = rawIdx.toByteArray();
        VirtualPack vp = new VirtualPack(store::get, () -> rawIdxBytes, () -> Set.of("", ".", "..", "a/b", "a\\b", "a:b", "a\0b", "\uD800", "extra"));
        check(vp.namespaces(false).equals(Set.of("extra", "ember")), "vp bad utf8/traversal namespaces filtered: " + vp.namespaces(false));
        for (String badNs : new String[] { null, "", ".", "..", "a/b", "ember/equipment", "a\\b", "a:b", "a\0b", "\uD800" }) {
            check(vp.getAssetBytes(false, badNs, "equipment/ember.json") == null, "vp rejects bad ns");
            check(vp.listPaths(false, badNs, null).isEmpty(), "vp listPaths rejects bad ns");
        }
        for (String badP : new String[] { null, "", "/", "/equipment/ember.json", "equipment/", ".", "..", "../secret/x.png", "equipment/../secret/x.png", "equipment/..", "equipment/./ember.json", "equipment//ember.json", "equipment\\ember.json", "equipment/ember.json\0", "equipment/\uD800.json" })
            check(vp.getAssetBytes(false, "ember", badP) == null, "vp rejects bad path");
        for (String badPfx : new String[] { "/", "/equipment", "equipment//", ".", "..", "../secret", "equipment/../secret", "equipment\\a", "equipment\0", "equipment/\uD800" })
            check(vp.listPaths(false, "ember", badPfx).isEmpty(), "vp listPaths rejects bad prefix");
        check(vp.getRootBytes(null) == null && vp.getRootBytes(new String[0]) == null, "vp root null/empty");
        for (String badSeg : new String[] { null, "", ".", "..", "a/b", "a\\b", "/pack.mcmeta", "pack.mcmeta\0", "\uD800" })
            check(vp.getRootBytes(new String[] { badSeg }) == null && vp.getRootBytes(new String[] { "ok", badSeg }) == null, "vp root rejects bad segment");
        check(Arrays.equals(vp.getRootBytes(new String[] { "sub", "ok.txt" }), sub), "vp root multi-segment ok");
        check(Arrays.equals(vp.getAssetBytes(false, "ember", "equipment/ember.json"), eqJson), "vp ember equipment json");
        check(Arrays.equals(vp.getAssetBytes(false, "ember", "textures/entity/equipment/humanoid/ember.png"), eqPng), "vp ember armor png");
        check(Arrays.equals(vp.getAssetBytes(false, "ember", "a..b/c.png"), dotOk), "vp dot-dot inside filename ok");
        check(Arrays.equals(vp.getAssetBytes(false, "ember", "empty.bin"), leg), "vp 0-byte falls back to ns:path");
        check(vp.listPaths(false, "ember", "equipment").equals(List.of("equipment", "equipment/ember.json")), "vp listPaths equipment");
        check(vp.listPaths(false, "ember", "equipment/").equals(List.of("equipment/ember.json")), "vp listPaths equipment/ excludes exact file & sibling");

        // 26.1.2 PackResources proxy: equipment/ resolution, Object.equals safety, null args, concurrent reload
        Map<String, String> ps = new LinkedHashMap<>();
        ps.put("net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String ns, String p) { public static Identifier fromNamespaceAndPath(String n, String p) { return new Identifier(n, p); } public String getNamespace() { return ns; } public String getPath() { return p; } @Override public String toString() { return ns + ':' + p; } }");
        ps.put("net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES(\"assets\"), SERVER_DATA(\"data\"); final String d; PackType(String d) { this.d = d; } public String getDirectory() { return d; } }");
        ps.put("net/minecraft/server/packs/resources/IoSupplier.java", "package net.minecraft.server.packs.resources; public interface IoSupplier<T> { T get() throws java.io.IOException; }");
        ps.put("net/minecraft/server/packs/PackResources.java", "package net.minecraft.server.packs; import java.io.*; import java.util.*; import java.util.function.BiConsumer; import net.minecraft.resources.Identifier; import net.minecraft.server.packs.resources.IoSupplier; public interface PackResources extends AutoCloseable { interface ResourceOutput extends BiConsumer<Identifier, IoSupplier<InputStream>> {} IoSupplier<InputStream> getRootResource(String... n); IoSupplier<InputStream> getResource(PackType t, Identifier id); void listResources(PackType t, String ns, String pfx, ResourceOutput out); Set<String> getNamespaces(PackType t); Object location(); String packId(); Optional<?> knownPackInfo(); void close(); }");
        ps.put("net/minecraft/server/packs/repository/RepositorySource.java", "package net.minecraft.server.packs.repository; import java.util.function.Consumer; public interface RepositorySource { void loadPacks(Consumer<Object> out); }");
        ps.put("net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public record Component(String s) { public static Component literal(String s) { return new Component(s); } public static Component empty() { return new Component(\"\"); } }");
        ps.put("net/minecraft/server/packs/repository/PackSource.java", "package net.minecraft.server.packs.repository; public enum PackSource { BUILT_IN }");
        ps.put("net/minecraft/server/packs/PackLocationInfo.java", "package net.minecraft.server.packs; import java.util.Optional; import net.minecraft.network.chat.Component; import net.minecraft.server.packs.repository.PackSource; public record PackLocationInfo(String id, Component t, PackSource s, Optional<?> k) {}");
        ps.put("net/minecraft/server/packs/PackSelectionConfig.java", "package net.minecraft.server.packs; import net.minecraft.server.packs.repository.Pack; public record PackSelectionConfig(boolean r, Pack.Position p, boolean f) {}");
        ps.put("net/minecraft/server/packs/repository/Pack.java", "package net.minecraft.server.packs.repository; import net.minecraft.server.packs.*; public record Pack(ResourcesSupplier sup) { public enum Position { TOP } public interface ResourcesSupplier { PackResources openPrimary(PackLocationInfo l); } public static Pack readMetaAndCreate(PackLocationInfo l, ResourcesSupplier s, PackType pt, PackSelectionConfig sel) { return new Pack(s); } }");
        try (var cl = compileStubs(tmp.resolve("audit-vp"), ps)) {
            Class<?> cPr = cl.loadClass("net.minecraft.server.packs.PackResources"), cPt = cl.loadClass("net.minecraft.server.packs.PackType");
            Class<?> cId = cl.loadClass("net.minecraft.resources.Identifier"), cIo = cl.loadClass("net.minecraft.server.packs.resources.IoSupplier");
            Class<?> cOut = cl.loadClass("net.minecraft.server.packs.PackResources$ResourceOutput"), cSrc = cl.loadClass("net.minecraft.server.packs.repository.RepositorySource");
            Object ptC = cPt.getField("CLIENT_RESOURCES").get(null);
            Object pr = vp.buildPackResources(cl, false, "loc", "title", ptC);
            check(pr.equals(pr) && !pr.equals(new Object()), "vp PackResources proxy Object.equals");
            check(cPr.getMethod("getResource", cPt, cId).invoke(pr, null, null) == null, "vp proxy null getResource");
            check(((Set<?>) cPr.getMethod("getNamespaces", cPt).invoke(pr, (Object) null)).isEmpty(), "vp proxy null getNamespaces");
            Map<String, byte[]> gotEq = new LinkedHashMap<>();
            Object outP = java.lang.reflect.Proxy.newProxyInstance(cl, new Class<?>[] { cOut }, (p0, m0, a0) -> {
                if ("accept".equals(m0.getName())) try { gotEq.put(a0[0].toString(), ((InputStream) cIo.getMethod("get").invoke(a0[1])).readAllBytes()); } catch (Throwable t) { throw new RuntimeException(t); }
                return null;
            });
            cPr.getMethod("listResources", cPt, String.class, String.class, cOut).invoke(pr, null, "ember", "equipment", outP);
            cPr.getMethod("listResources", cPt, String.class, String.class, cOut).invoke(pr, ptC, "ember", "equipment", outP);
            check(Arrays.equals(gotEq.get("ember:equipment/ember.json"), eqJson), "26 proxy lists ember:equipment/ember.json");
            Object pngIo = cPr.getMethod("getResource", cPt, cId).invoke(pr, ptC, cId.getMethod("fromNamespaceAndPath", String.class, String.class).invoke(null, "ember", "textures/entity/equipment/humanoid/ember.png"));
            check(pngIo != null && Arrays.equals(((InputStream) cIo.getMethod("get").invoke(pngIo)).readAllBytes(), eqPng), "26 proxy serves ember armor png");
            // Concurrent reload race + ResourcesSupplier.equals
            var gen = new java.util.concurrent.atomic.AtomicInteger(0);
            VirtualPack rvp = new VirtualPack(h -> eqJson, () -> (gen.get() % 2 == 0 ? "assets/a/x.json" : "assets/b/y.json").getBytes(java.nio.charset.StandardCharsets.UTF_8), Set::of);
            Object[] wrapped = rvp.wrapSources((Object[]) java.lang.reflect.Array.newInstance(cSrc, 0), false);
            var mLoad = cSrc.getMethod("loadPacks", java.util.function.Consumer.class);
            List<Object> pks = new ArrayList<>();
            mLoad.invoke(wrapped[0], (java.util.function.Consumer<Object>) pks::add);
            Object sup = pks.get(0).getClass().getMethod("sup").invoke(pks.get(0));
            check(sup.equals(sup) && !sup.equals(new Object()), "vp ResourcesSupplier proxy Object.equals");
            var stop = new java.util.concurrent.atomic.AtomicBoolean(false);
            var err = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            Thread[] readers = new Thread[4];
            for (int t = 0; t < readers.length; t++) {
                readers[t] = new Thread(() -> {
                    try {
                        while (!stop.get()) {
                            Set<String> ns = rvp.namespaces(false);
                            if (ns.size() != 1) throw new AssertionError("torn ns: " + ns);
                            rvp.listPaths(false, "a", ""); rvp.listPaths(false, "b", "");
                        }
                    } catch (Throwable ex) { err.compareAndSet(null, ex); }
                });
                readers[t].start();
            }
            for (int i = 0; i < 600; i++) { gen.incrementAndGet(); mLoad.invoke(wrapped[0], (java.util.function.Consumer<Object>) o -> {}); }
            stop.set(true);
            for (Thread t : readers) t.join();
            check(err.get() == null, "vp concurrent reload race-free: " + err.get());
        }

        // 2. NativeRuntime: Arena.global(), CmdRing wrap/corruption, EventRing, slot 0..15 / 0..255, null/0-len slices
        NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, true);
        check(rt.frame.scope() == Arena.global().scope() && rt.eventRing.scope() == Arena.global().scope()
            && rt.cmdRing.scope() == Arena.global().scope() && rt.packetArena.scope() == Arena.global().scope(), "segments in Arena.global()");
        // Flush-at-tail without CMD_WRAP (r = data-8, w = 16 with follow-up at 0)
        long tail8 = CMD_DATA_BYTES - 8L, tail16 = CMD_DATA_BYTES - 16L;
        rt.cmdRing.fill((byte) 0);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + tail8, (short) CMD_CHAT); rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + tail8 + 2L, (short) 9);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF, (short) CMD_CURSOR); rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + 2L, (short) 1); rt.cmdRing.set(INT_LE, RING_DATA_OFF + 4L, 4);
        rt.cmdRing.set(LONG_LE, RING_READ_OFF, tail8); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, 16L);
        List<String> drained = new ArrayList<>();
        rt.drainCommands((op, fl, p) -> drained.add(op + ":" + fl + ":" + p.length));
        check(drained.equals(List.of(CMD_CHAT + ":9:0", CMD_CURSOR + ":1:4")) && rt.cmdRing.get(LONG_LE, RING_READ_OFF) == 16L, "flush-at-tail + follow-up");
        // Wrap at tail16 with flags=0, payload_len=0
        drained.clear(); rt.cmdRing.fill((byte) 0);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + tail16, (short) CMD_WRAP);
        rt.cmdRing.set(SHORT_LE, RING_DATA_OFF, (short) CMD_CHAT); rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + 2L, (short) 3); rt.cmdRing.set(INT_LE, RING_DATA_OFF + 4L, 10);
        rt.cmdRing.set(LONG_LE, RING_READ_OFF, tail16); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, 24L);
        rt.drainCommands((op, fl, p) -> drained.add(op + ":" + fl + ":" + p.length));
        check(drained.equals(List.of(CMD_CHAT + ":3:10")) && rt.cmdRing.get(LONG_LE, RING_READ_OFF) == 24L, "CMD_WRAP at tail16");
        // Corrupt CMD_WRAP cases (flags!=0, len!=0, r==0, unwrapped w>=r) & record crossing w & negative/huge len
        long[][] badWrap = { { tail16, 24L, 1, 0 }, { tail16, 24L, 0, 8 }, { 0L, 16L, 0, 0 }, { 16L, 32L, 0, 0 } };
        for (long[] bw : badWrap) {
            drained.clear(); rt.cmdRing.fill((byte) 0);
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF, (short) CMD_CHAT);
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + bw[0], (short) CMD_WRAP);
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF + bw[0] + 2L, (short) bw[2]);
            rt.cmdRing.set(INT_LE, RING_DATA_OFF + bw[0] + 4L, (int) bw[3]);
            rt.cmdRing.set(LONG_LE, RING_READ_OFF, bw[0]); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, bw[1]);
            rt.drainCommands((op, fl, p) -> drained.add("bad"));
            check(drained.isEmpty() && rt.cmdRing.get(LONG_LE, RING_READ_OFF) == bw[1], "corrupt CMD_WRAP rejected");
        }
        for (int badLen : new int[] { 16, -1, Integer.MAX_VALUE }) {
            drained.clear(); rt.cmdRing.fill((byte) 0);
            rt.cmdRing.set(SHORT_LE, RING_DATA_OFF, (short) CMD_CHAT); rt.cmdRing.set(INT_LE, RING_DATA_OFF + 4L, badLen);
            rt.cmdRing.set(LONG_LE, RING_READ_OFF, 0L); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, 8L);
            rt.drainCommands((op, fl, p) -> drained.add("bad"));
            check(drained.isEmpty() && rt.cmdRing.get(LONG_LE, RING_READ_OFF) == 8L, "corrupt cmd len rejected: " + badLen);
        }
        // Out-of-range / unaligned cursors leave RING_READ_OFF untouched; null handler leaves untouched
        long[][] badCur = { { 0L, CMD_DATA_BYTES }, { 0L, -8L }, { CMD_DATA_BYTES, 0L }, { 4L, 16L }, { 0L, 4L } };
        for (long[] bc : badCur) {
            drained.clear(); rt.cmdRing.set(LONG_LE, RING_READ_OFF, bc[0]); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, bc[1]);
            rt.drainCommands((op, fl, p) -> drained.add("bad"));
            check(drained.isEmpty() && rt.cmdRing.get(LONG_LE, RING_READ_OFF) == bc[0], "bad cursor untouched");
        }
        rt.cmdRing.set(LONG_LE, RING_READ_OFF, 0L); rt.cmdRing.set(LONG_LE, RING_WRITE_OFF, 8L);
        rt.drainCommands(null);
        eq(rt.cmdRing.get(LONG_LE, RING_READ_OFF), 0L, "null handler does not consume");
        // EventRing corrupt r > w and full ring
        rt.eventRing.set(LONG_LE, RING_WRITE_OFF, 5L); rt.eventRing.set(LONG_LE, RING_READ_OFF, 6L);
        check(!rt.pushEvent(EV_KEY, 0, 1, 1, 0), "pushEvent rejects r > w");
        rt.eventRing.set(LONG_LE, RING_WRITE_OFF, EVENT_CAP + 3L); rt.eventRing.set(LONG_LE, RING_READ_OFF, 3L);
        check(!rt.pushEvent(EV_KEY, 0, 1, 1, 0), "pushEvent rejects full ring");
        // Mock FFM handles for slot bounds & null/0-len slices
        NativeRuntime mrt = mockClotRuntime(tmp, new byte[] { 1, 2, 3 });
        var fClot = NativeRuntime.class.getDeclaredField("clotLoaded"); fClot.setAccessible(true); fClot.setBoolean(mrt, false);
        long[] mLast = new long[4], rLast = new long[6], cLast = new long[6];
        var lk = java.lang.invoke.MethodHandles.lookup();
        var fMmap = NativeRuntime.class.getDeclaredField("fnMmap"); fMmap.setAccessible(true);
        fMmap.set(mrt, java.lang.invoke.MethodHandles.insertArguments(lk.findStatic(HostSelfTest.class, "mockMmap", java.lang.invoke.MethodType.methodType(long.class, long[].class, long.class, long.class, MemorySegment.class, long.class)), 0, mLast, 128L));
        var fRel = NativeRuntime.class.getDeclaredField("fnReload"); fRel.setAccessible(true);
        fRel.set(mrt, java.lang.invoke.MethodHandles.insertArguments(lk.findStatic(HostSelfTest.class, "mock2Str", java.lang.invoke.MethodType.methodType(int.class, long[].class, int.class, long.class, MemorySegment.class, long.class, MemorySegment.class, long.class)), 0, rLast, 0));
        var fCfg = NativeRuntime.class.getDeclaredField("fnSetCfg"); fCfg.setAccessible(true);
        fCfg.set(mrt, java.lang.invoke.MethodHandles.insertArguments(lk.findStatic(HostSelfTest.class, "mock2Str", java.lang.invoke.MethodType.methodType(int.class, long[].class, int.class, long.class, MemorySegment.class, long.class, MemorySegment.class, long.class)), 0, cLast, 0));
        check(mrt.mmapClot(-1, "a") == -1L && mrt.mmapClot(16, "a") == -1L && mrt.mmapClot(Long.MIN_VALUE, "a") == -1L && mrt.mmapClot(Long.MAX_VALUE, "a") == -1L && mrt.mmapClot(0, null) == -1L && mrt.mmapClot(0, "") == -1L, "mmapClot rejects oob/null/empty");
        eq(mLast[3], 0L, "mmapClot did not invoke native on invalid args");
        check(mrt.mmapClot(0, "a.clot") == 128L && mrt.hasClot() && mrt.mmapClot(15, "b.clot") == 128L && mLast[0] == 15L && mLast[3] == 2L, "mmapClot accepts 0..15 and sets clotLoaded");
        check(mrt.reloadMod(-1, "m.dll", null) == -1 && mrt.reloadMod(256, "m.dll", null) == -1 && mrt.reloadMod(0, null, null) == -1 && mrt.reloadMod(0, "", "") == -1 && rLast[5] == 0L, "reloadMod rejects oob/null/empty dll");
        check(mrt.reloadMod(255, "m.dll", null) == 0 && rLast[0] == 255L && rLast[3] == 0L && rLast[4] == 0L, "reloadMod null shadowDir passes (NULL,0)");
        check(mrt.reloadMod(0, "m.dll", "") == 0 && rLast[3] == 0L && rLast[4] == 0L, "reloadMod empty shadowDir passes (NULL,0)");
        check(mrt.setConfig(0, null, "v") == -1 && mrt.setConfig(0, "", "v") == -1 && cLast[5] == 0L, "setConfig rejects null/empty key");
        check(mrt.setConfig(0, "k", null) == 0 && cLast[3] == 0L && cLast[4] == 0L && mrt.setConfig(0, "k", "") == 0 && cLast[3] == 0L && cLast[4] == 0L, "setConfig null/empty val passes (NULL,0)");
        check(mrt.queryBytes(QUERY_CLOT_SECTION, -1) == null && mrt.queryBytes(QUERY_CLOT_SECTION, 16) == null, "queryBytes rejects section oob");

        // 3. MarrowCursorScreen Escape/resize/null-mc, AdapterRegistry null-mc/null-level, fog finite/alpha, hotbar bounds
        Map<String, String> cs26 = new LinkedHashMap<>();
        cs26.put("net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; public record Component(String s) { public static Component empty() { return new Component(\"\"); } }");
        cs26.put("net/minecraft/client/gui/GuiGraphicsExtractor.java", "package net.minecraft.client.gui; public class GuiGraphicsExtractor {}");
        cs26.put("net/minecraft/client/Minecraft.java", "package net.minecraft.client; import net.minecraft.client.gui.screens.Screen; public class Minecraft { public Screen screen; public int setCalls; public Object level; public void setScreen(Screen s) { screen = s; setCalls++; } public String getLastInputType() { throw new AssertionError(\"should not touch\"); } }");
        cs26.put("net/minecraft/client/gui/screens/Screen.java", "package net.minecraft.client.gui.screens; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.network.chat.Component; public class Screen { public static Minecraft nextMc; protected final Minecraft minecraft = nextMc; public int width, height; public Screen(Component c) {} public boolean isPauseScreen() { return true; } public boolean shouldCloseOnEsc() { return true; } public void onClose() { minecraft.setScreen(null); } public boolean esc() { if (shouldCloseOnEsc()) { onClose(); return true; } return false; } protected void setInitialFocus() { minecraft.getLastInputType(); } protected void repositionElements() { setInitialFocus(); } public void init(int w, int h) { width = w; height = h; setInitialFocus(); } public void resize(int w, int h) { width = w; height = h; repositionElements(); } public void extractBackground(GuiGraphicsExtractor g, int a, int b, float c) {} protected void extractBlurredBackground(GuiGraphicsExtractor g) {} }");
        try (var cl = compileStubs(tmp.resolve("audit-cs26"), cs26)) {
            byte[] b26 = AdapterRegistry.generateCursorScreen(false);
            Class<?> cCur = new ClassLoader(cl) { Class<?> d() { return defineClass("com.marrow.host.MarrowCursorScreen", b26, 0, b26.length); } }.d();
            Class<?> cMc = cl.loadClass("net.minecraft.client.Minecraft"), cScr = cl.loadClass("net.minecraft.client.gui.screens.Screen"), cCmp = cl.loadClass("net.minecraft.network.chat.Component");
            cScr.getField("nextMc").set(null, null);
            Object sNull = cCur.getConstructor(cCmp).newInstance(cCmp.getMethod("empty").invoke(null));
            cScr.getMethod("init", int.class, int.class).invoke(sNull, 320, 240);
            cScr.getMethod("resize", int.class, int.class).invoke(sNull, 640, 480);
            check(cScr.getField("width").getInt(sNull) == 640 && cScr.getField("height").getInt(sNull) == 480, "26 CursorScreen resize updates dims safely");
            cScr.getMethod("esc").invoke(sNull); // must not NPE when minecraft == null
            Object mc = cMc.getConstructor().newInstance();
            cScr.getField("nextMc").set(null, mc);
            Object sLive = cCur.getConstructor(cCmp).newInstance(cCmp.getMethod("empty").invoke(null));
            cMc.getField("screen").set(mc, sLive);
            cScr.getMethod("esc").invoke(sLive);
            check(cMc.getField("screen").get(mc) == null && cMc.getField("setCalls").getInt(mc) == 1, "26 CursorScreen esc closes when minecraft != null");
            // AdapterRegistry cursor safety: null mc, null level, vanilla screen, both flags
            AdapterRegistry arNull = new AdapterRegistry(rt);
            arNull.applyOut(OUT_UNGRAB_CURSOR | OUT_SET_ANGLES); arNull.applyOut(OUT_GRAB_CURSOR);
            AdapterRegistry ar = new AdapterRegistry(rt); ar.onInit(mc, MC_26_1_2);
            ar.applyOut(OUT_UNGRAB_CURSOR);
            check(cMc.getField("screen").get(mc) == null, "OUT_UNGRAB_CURSOR skips cursorScreen when level == null");
            cMc.getField("level").set(mc, new Object());
            Object van = cScr.getConstructor(cCmp).newInstance(cCmp.getMethod("empty").invoke(null));
            cMc.getField("screen").set(mc, van);
            ar.applyOut(OUT_UNGRAB_CURSOR); ar.applyOut(OUT_GRAB_CURSOR);
            check(cMc.getField("screen").get(mc) == van, "cursor flags preserve vanilla screen");
            cMc.getField("screen").set(mc, null);
            ar.applyOut(OUT_UNGRAB_CURSOR | OUT_GRAB_CURSOR);
            check(cMc.getField("screen").get(mc) != null, "OUT_UNGRAB_CURSOR wins over OUT_GRAB_CURSOR");
            ar.applyOut(OUT_GRAB_CURSOR);
            check(cMc.getField("screen").get(mc) == null, "OUT_GRAB_CURSOR closes cursorScreen");
            // OUT_SET_ANGLES finite + clamp
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, 10f); rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH + 4L, -150f);
            ar.applyOut(OUT_SET_ANGLES);
            check(ar.lastBotYaw == 10f && ar.lastBotPitch == -90f, "OUT_SET_ANGLES clamps -150 to -90");
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, Float.POSITIVE_INFINITY);
            ar.applyOut(OUT_SET_ANGLES);
            rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH, 20f); rt.frame.set(FLOAT_LE, OFF_OUT_FREECAM_YAW_PITCH + 4L, Float.NEGATIVE_INFINITY);
            ar.applyOut(OUT_SET_ANGLES);
            check(ar.lastBotYaw == 10f && ar.lastBotPitch == -90f, "OUT_SET_ANGLES ignores +/-Inf");
        }
        Map<String, String> cs121 = new LinkedHashMap<>();
        cs121.put("wz.java", "public record wz(String s) { public static wz i() { return new wz(\"\"); } }");
        cs121.put("fhz.java", "public class fhz {}");
        cs121.put("fgo.java", "public class fgo { public fod y; public int calls; public void a(fod s) { y = s; calls++; } public String aU() { throw new AssertionError(\"should not touch\"); } }");
        cs121.put("fod.java", "public class fod { protected fgo l; public int m, n; public fod(wz c) {} public boolean k() { return true; } public boolean aJ_() { return true; } public void d() { l.a(null); } public boolean a(int key, int sc, int md) { if (key == 256 && aJ_()) { d(); return true; } return false; } protected void aI_() { l.aU(); } protected void c() { aI_(); } public void b(fgo mc, int w, int h) { l = mc; m = w; n = h; aI_(); } public void a(fgo mc, int w, int h) { m = w; n = h; c(); } public void b(fhz g, int a, int b, float c) {} protected void a(float f) {} }");
        try (var cl = compileStubs(tmp.resolve("audit-cs121"), cs121)) {
            byte[] b121 = AdapterRegistry.generateCursorScreen(true);
            Class<?> cCur = new ClassLoader(cl) { Class<?> d() { return defineClass("com.marrow.host.MarrowCursorScreen", b121, 0, b121.length); } }.d();
            Class<?> cFgo = cl.loadClass("fgo"), cFod = cl.loadClass("fod"), cWz = cl.loadClass("wz");
            Object scr = cCur.getConstructor(cWz).newInstance(cWz.getMethod("i").invoke(null));
            cFod.getMethod("a", cFgo, int.class, int.class).invoke(scr, null, 800, 600);
            cFod.getMethod("a", int.class, int.class, int.class).invoke(scr, 256, 0, 0); // null l safe
            check(cFod.getField("m").getInt(scr) == 800 && cFod.getField("n").getInt(scr) == 600, "121 CursorScreen resize safe with null l");
            Object fgo = cFgo.getConstructor().newInstance();
            cFod.getMethod("b", cFgo, int.class, int.class).invoke(scr, fgo, 800, 600);
            cFgo.getField("y").set(fgo, scr);
            cFod.getMethod("a", int.class, int.class, int.class).invoke(scr, 256, 0, 0);
            check(cFgo.getField("y").get(fgo) == null && cFgo.getField("calls").getInt(fgo) == 1, "121 CursorScreen esc closes when l != null");
        }
        // Fog finite/alpha
        for (float nf : new float[] { Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY }) {
            check(Math.abs(MarrowBridge.blendFog(nf, 0x8F2D1AFF, 24) - 0x8F / 255f) < 1e-6f, "blendFog full alpha overrides non-finite");
            check(Float.isFinite(MarrowBridge.blendFog(nf, 0xFF000080, 24)), "blendFog half alpha finite on non-finite");
            check(MarrowBridge.blendFog(nf, 0xFF000000, 24) == 0f, "blendFog zero alpha finite on non-finite");
        }
        check(Math.abs(MarrowBridge.blendFog(0.2f, 0xFF000000, 24) - 0.2f) < 1e-6f, "blendFog zero alpha preserves finite base");
        // CMD_SELECT_HOTBAR bounds + null payload
        ContentBridge hcb = new ContentBridge(rt);
        hcb.handleCommand(CMD_SELECT_HOTBAR, 4, null, null, null, false, 0L); eq(hcb.lastHotbarSlot, 4, "hotbar null payload uses flags");
        hcb.handleCommand(CMD_SELECT_HOTBAR, 0, new byte[0], null, null, false, 0L); eq(hcb.lastHotbarSlot, 0, "hotbar 0 ok");
        hcb.handleCommand(CMD_SELECT_HOTBAR, 8, new byte[0], null, null, false, 0L); eq(hcb.lastHotbarSlot, 8, "hotbar 8 ok");
        for (int bad : new int[] { -1, 9, Integer.MIN_VALUE, Integer.MAX_VALUE })
            hcb.handleCommand(CMD_SELECT_HOTBAR, 0, java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(bad).array(), null, null, false, 0L);
        hcb.handleCommand(CMD_SELECT_HOTBAR, 9, new byte[0], null, null, false, 0L);
        hcb.handleCommand(CMD_SELECT_HOTBAR, 0, new byte[] { (byte) 0xFF }, null, null, false, 0L);
        eq(hcb.lastHotbarSlot, 8, "hotbar out-of-range values ignored");
        check(!ContentBridge.selectHotbar(null, 0, false) && !ContentBridge.selectHotbar(new Object(), -1, false) && !ContentBridge.selectHotbar(new Object(), 9, true), "selectHotbar bounds/null");

        // 4. MarrowAgent: SectionCompiler non-MarrowProxyBlock zero overhead/regression + ClassFile.verify rejection
        Map<String, String> scs = new LinkedHashMap<>();
        scs.put("net/minecraft/core/SectionPos.java", "package net.minecraft.core; public class SectionPos {}");
        scs.put("net/minecraft/core/BlockPos.java", "package net.minecraft.core; public class BlockPos {}");
        scs.put("com/mojang/blaze3d/vertex/VertexSorting.java", "package com.mojang.blaze3d.vertex; public class VertexSorting {}");
        scs.put("com/mojang/blaze3d/vertex/QuadInstance.java", "package com.mojang.blaze3d.vertex; public class QuadInstance {}");
        scs.put("net/minecraft/client/renderer/SectionBufferBuilderPack.java", "package net.minecraft.client.renderer; public class SectionBufferBuilderPack {}");
        scs.put("net/minecraft/client/renderer/chunk/ChunkSectionLayer.java", "package net.minecraft.client.renderer.chunk; public enum ChunkSectionLayer { SOLID, CUTOUT, TRANSLUCENT }");
        scs.put("net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; import net.minecraft.client.renderer.chunk.ChunkSectionLayer; public class Block { public final ChunkSectionLayer q; public final boolean fail; public Block(ChunkSectionLayer q, boolean f) { this.q = q; this.fail = f; } }");
        scs.put("net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; import net.minecraft.world.level.block.Block; public class BlockState { public final Block b; public BlockState(Block b) { this.b = b; } public Block getBlock() { return b; } }");
        scs.put("net/minecraft/client/resources/model/geometry/BakedQuad.java", "package net.minecraft.client.resources.model.geometry; import net.minecraft.client.renderer.chunk.ChunkSectionLayer; public record BakedQuad(MaterialInfo materialInfo) { public record MaterialInfo(ChunkSectionLayer layer) {} }");
        scs.put("net/minecraft/world/level/BlockAndTintGetter.java", "package net.minecraft.world.level; public interface BlockAndTintGetter {}");
        scs.put("net/minecraft/client/renderer/chunk/RenderSectionRegion.java", "package net.minecraft.client.renderer.chunk; import net.minecraft.world.level.BlockAndTintGetter; import net.minecraft.world.level.block.state.BlockState; public record RenderSectionRegion(BlockState[] states) implements BlockAndTintGetter {}");
        scs.put("net/minecraft/client/renderer/block/dispatch/BlockStateModel.java", "package net.minecraft.client.renderer.block.dispatch; public class BlockStateModel {}");
        scs.put("net/minecraft/client/renderer/block/BlockQuadOutput.java", "package net.minecraft.client.renderer.block; import com.mojang.blaze3d.vertex.QuadInstance; import net.minecraft.client.resources.model.geometry.BakedQuad; public interface BlockQuadOutput { void put(float x, float y, float z, BakedQuad q, QuadInstance qi); }");
        scs.put("net/minecraft/CrashReport.java", "package net.minecraft; public class CrashReport { public static CrashReport forThrowable(Throwable t, String s) { return new CrashReport(); } }");
        scs.put("net/minecraft/client/renderer/block/ModelBlockRenderer.java", "package net.minecraft.client.renderer.block; import net.minecraft.client.renderer.block.dispatch.BlockStateModel; import net.minecraft.client.resources.model.geometry.BakedQuad; import net.minecraft.core.BlockPos; import net.minecraft.world.level.BlockAndTintGetter; import net.minecraft.world.level.block.state.BlockState; public class ModelBlockRenderer { public static boolean forceOpaque(boolean c, BlockState s) { return false; } public void tesselateBlock(BlockQuadOutput o, float x, float y, float z, BlockAndTintGetter r, BlockPos p, BlockState s, BlockStateModel m, long seed) { if (s.b.fail) throw new RuntimeException(\"boom\"); o.put(0,0,0,new BakedQuad(new BakedQuad.MaterialInfo(s.b.q)),null); } }");
        scs.put("net/minecraft/client/renderer/chunk/SectionCompiler.java", "package net.minecraft.client.renderer.chunk; import java.util.*; import com.mojang.blaze3d.vertex.*; import net.minecraft.CrashReport; import net.minecraft.client.renderer.SectionBufferBuilderPack; import net.minecraft.client.renderer.block.*; import net.minecraft.client.resources.model.geometry.BakedQuad; import net.minecraft.core.*; import net.minecraft.world.level.block.state.BlockState; public class SectionCompiler { public static class Results { public final List<ChunkSectionLayer> seen = new ArrayList<>(); } private Results cur; public Results compile(SectionPos sp, RenderSectionRegion r, VertexSorting vs, SectionBufferBuilderPack pk) { cur = new Results(); var mbr = new ModelBlockRenderer(); BlockQuadOutput o = (x,y,z,q,qi) -> lambda$compile$0(null,pk,x,y,z,q,qi); for (BlockState st : r.states()) { try { ModelBlockRenderer.forceOpaque(true, st); mbr.tesselateBlock(o,0,0,0,r,null,st,null,0L); } catch (Throwable t) { CrashReport.forThrowable(t, \"x\"); throw new RuntimeException(t); } } return cur; } private void lambda$compile$0(Map<?,?> m, SectionBufferBuilderPack pk, float x, float y, float z, BakedQuad q, QuadInstance qi) { cur.seen.add(q.materialInfo().layer()); } }");
        var prevDisp = MarrowBridge.dispatcher; boolean prevHas = MarrowBridge.hasRenderLayers;
        try (var cl = compileStubs(tmp.resolve("audit-sc"), scs)) {
            byte[] raw = Files.readAllBytes(tmp.resolve("audit-sc/net/minecraft/client/renderer/chunk/SectionCompiler.class"));
            byte[] tx = new MarrowAgent.Transformer(null, null, null, false).transform(null, cl, "net/minecraft/client/renderer/chunk/SectionCompiler", null, null, raw);
            check(tx != null, "audit SectionCompiler transformed");
            Class<?> cSc = new ClassLoader(cl) { Class<?> d() { return defineClass("net.minecraft.client.renderer.chunk.SectionCompiler", tx, 0, tx.length); } }.d();
            Class<?> cBlk = cl.loadClass("net.minecraft.world.level.block.Block"), cBs = cl.loadClass("net.minecraft.world.level.block.state.BlockState");
            Class<?> cCsl = cl.loadClass("net.minecraft.client.renderer.chunk.ChunkSectionLayer"), cRsr = cl.loadClass("net.minecraft.client.renderer.chunk.RenderSectionRegion");
            Object lS = cCsl.getField("SOLID").get(null), lC = cCsl.getField("CUTOUT").get(null), lT = cCsl.getField("TRANSLUCENT").get(null);
            Object vS = cBlk.getConstructor(cCsl, boolean.class).newInstance(lS, false), vC = cBlk.getConstructor(cCsl, boolean.class).newInstance(lC, false), vT = cBlk.getConstructor(cCsl, boolean.class).newInstance(lT, false);
            Object mC = cBlk.getConstructor(cCsl, boolean.class).newInstance(lS, false), mT = cBlk.getConstructor(cCsl, boolean.class).newInstance(lS, false), mFail = cBlk.getConstructor(cCsl, boolean.class).newInstance(lS, true);
            int[] lookups = { 0 };
            MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
                @Override public int onHook(long b) { return 0; }
                @Override public void onInit(Object m, int t) {} @Override public void onTick(Object m, int t) {} @Override public void onShutdown(Object m) {}
                @Override public void onResize(Object g, int w, int h) {} @Override public void onFrameBegin(Object m) {} @Override public void onFrameEnd(Object m) {}
                @Override public void onWorldPost(Object g, Object mv, Object p, int t) {} @Override public void onHud(Object g, float pt, int t) {}
                @Override public void onServerTick(Object sv) {} @Override public void onPlayerJoin(Object p) {} @Override public void onPlayerLeave(Object p) {} @Override public void onNetC2S(Object p) {}
                @Override public int getBlockRenderLayer(Object b) { lookups[0]++; return b == mC ? 1 : (b == mT || b == mFail ? 2 : 0); }
            };
            Object sc = cSc.getConstructor().newInstance();
            var mComp = cSc.getMethod("compile", cl.loadClass("net.minecraft.core.SectionPos"), cRsr, cl.loadClass("com.mojang.blaze3d.vertex.VertexSorting"), cl.loadClass("net/minecraft/client/renderer/SectionBufferBuilderPack".replace('/', '.')));
            java.util.function.Function<Object[], Object> run = blks -> {
                try {
                    Object arr = java.lang.reflect.Array.newInstance(cBs, blks.length);
                    for (int i = 0; i < blks.length; i++) java.lang.reflect.Array.set(arr, i, cBs.getConstructor(cBlk).newInstance(blks[i]));
                    Object r = mComp.invoke(sc, null, cRsr.getConstructor(arr.getClass()).newInstance(arr), null, null); return r.getClass().getField("seen").get(r);
                } catch (Throwable t) { throw new RuntimeException(t); }
            };
            MarrowBridge.hasRenderLayers = false; lookups[0] = 0;
            check("[SOLID, CUTOUT, TRANSLUCENT]".equals(String.valueOf(run.apply(new Object[] { vS, vC, vT }))), "vanilla layers preserved when hasRenderLayers=false");
            eq(lookups[0], 0, "zero getBlockRenderLayer calls when hasRenderLayers=false");
            MarrowBridge.hasRenderLayers = true;
            check("[CUTOUT, SOLID, CUTOUT, TRANSLUCENT, TRANSLUCENT, SOLID]".equals(String.valueOf(run.apply(new Object[] { mC, vS, vC, vT, mT, vS }))), "interleaved vanilla layers untouched");
            try { run.apply(new Object[] { mFail }); check(false, "expected boom"); } catch (RuntimeException expected) { passed++; }
            check("[SOLID]".equals(String.valueOf(run.apply(new Object[] { vS }))), "vanilla block after throw keeps SOLID");
        } finally { MarrowBridge.dispatcher = prevDisp; MarrowBridge.hasRenderLayers = prevHas; }
        // ClassFile.verify rejects broken transformed bytecode & skips class-cache write
        Path badCache = tmp.resolve("bad-cache");
        MarrowAgent.Transformer badTr = new MarrowAgent.Transformer(null, null, badCache, false);
        ClassDesc cdBad = ClassDesc.ofInternalName("net/minecraft/client/renderer/chunk/SectionCompiler");
        ClassDesc cdMi = ClassDesc.ofInternalName("net/minecraft/client/resources/model/geometry/BakedQuad$MaterialInfo");
        ClassDesc cdCsl = ClassDesc.ofInternalName("net/minecraft/client/renderer/chunk/ChunkSectionLayer");
        byte[] badSc = ClassFile.of().build(cdBad, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("sink", MethodTypeDesc.of(CD_void, cdCsl), ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, CodeBuilder::return_);
            cb.withMethodBody("lambda$compile$0", MethodTypeDesc.ofDescriptor("(Ljava/util/Map;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;)V"),
                ClassFile.ACC_PRIVATE, b -> b.aconst_null().invokevirtual(cdMi, "layer", MethodTypeDesc.of(CD_String)).invokestatic(cdBad, "sink", MethodTypeDesc.of(CD_void, cdCsl)).return_());
        });
        check(badTr.transform(null, null, "net/minecraft/client/renderer/chunk/SectionCompiler", null, null, badSc) == null, "ClassFile.verify rejects invalid transform");
        check(!Files.exists(badCache), "rejected transform not written to class-cache");
    }

    private static int mockCaptureCfg(List<String[]> out, int ret, long flags, MemorySegment k, long kl, MemorySegment v, long vl) {
        String ks = kl == 0L ? "" : new String(k.asSlice(0, kl).toArray(JAVA_BYTE), java.nio.charset.StandardCharsets.UTF_8);
        String vs = vl == 0L ? "" : new String(v.asSlice(0, vl).toArray(JAVA_BYTE), java.nio.charset.StandardCharsets.UTF_8);
        out.add(new String[] { Long.toString(flags), ks, vs });
        return ret;
    }

    private static NativeRuntime mockCfgRuntime(Path tmp, List<String[]> out, int ret) throws Throwable {
        NativeRuntime rt = mockClotRuntime(tmp, new byte[0]);
        var mh = java.lang.invoke.MethodHandles.insertArguments(
            java.lang.invoke.MethodHandles.lookup().findStatic(HostSelfTest.class, "mockCaptureCfg",
                java.lang.invoke.MethodType.methodType(int.class, List.class, int.class, long.class, MemorySegment.class, long.class, MemorySegment.class, long.class)),
            0, out, ret);
        var f = NativeRuntime.class.getDeclaredField("fnSetCfg"); f.setAccessible(true); f.set(rt, mh);
        return rt;
    }

    private static void checkJarMethod(JarFile jf, String label, String cls, String name, String desc) throws IOException {
        JarEntry je = jf.getJarEntry(cls + ".class");
        check(je != null, label + " contains " + cls);
        if (je == null) return;
        var cm = ClassFile.of().parse(jf.getInputStream(je).readAllBytes());
        boolean found = cm.methods().stream().anyMatch(m -> m.methodName().stringValue().equals(name) && m.methodType().stringValue().equals(desc));
        check(found, label + " " + cls + "." + name + desc);
    }

    private static void checkJarFont(JarFile jf, String label, String file) throws IOException {
        JarEntry je = jf.getJarEntry("assets/minecraft/textures/font/" + file);
        check(je != null, label + " contains font " + file);
        if (je == null) return;
        byte[] b = jf.getInputStream(je).readAllBytes();
        check(b.length >= 8 && b.length <= 262144, label + " font " + file + " size=" + b.length);
        check("89504e470d0a1a0a".equals(HexFormat.of().formatHex(b, 0, 8)), label + " font " + file + " PNG signature");
    }

    private static void testMcAssetStreaming(Path tmp) throws Throwable {
        // 1. Real PrismLauncher 26.1.2 and 1.21.1 JAR descriptors (read-only if installed)
        Path j26 = prismClientJar("26.1.2");
        if (Files.isRegularFile(j26)) try (JarFile jf = new JarFile(j26.toFile())) {
            checkJarMethod(jf, "26.1.2", "net/minecraft/client/Minecraft", "getResourceManager", "()Lnet/minecraft/server/packs/resources/ResourceManager;");
            checkJarMethod(jf, "26.1.2", "net/minecraft/resources/Identifier", "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)Lnet/minecraft/resources/Identifier;");
            checkJarMethod(jf, "26.1.2", "net/minecraft/server/packs/resources/ResourceProvider", "getResource", "(Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;");
            checkJarMethod(jf, "26.1.2", "net/minecraft/server/packs/resources/ReloadableResourceManager", "getResource", "(Lnet/minecraft/resources/Identifier;)Ljava/util/Optional;");
            checkJarMethod(jf, "26.1.2", "net/minecraft/server/packs/resources/Resource", "open", "()Ljava/io/InputStream;");
            checkJarFont(jf, "26.1.2", "ascii.png");
            checkJarFont(jf, "26.1.2", "nonlatin_european.png");
        }
        Path j121 = prismClientJar("1.21.1");
        if (Files.isRegularFile(j121)) try (JarFile jf = new JarFile(j121.toFile())) {
            checkJarMethod(jf, "1.21.1", "fgo", "ab", "()Laue;");
            checkJarMethod(jf, "1.21.1", "akr", "a", "(Ljava/lang/String;Ljava/lang/String;)Lakr;");
            checkJarMethod(jf, "1.21.1", "auh", "getResource", "(Lakr;)Ljava/util/Optional;");
            checkJarMethod(jf, "1.21.1", "aub", "getResource", "(Lakr;)Ljava/util/Optional;");
            checkJarMethod(jf, "1.21.1", "auc", "d", "()Ljava/io/InputStream;");
            checkJarMethod(jf, "1.21.1", "atr", "loadPacks", "(Ljava/util/function/Consumer;)V");
            checkJarFont(jf, "1.21.1", "ascii.png");
            checkJarFont(jf, "1.21.1", "nonlatin_european.png");
        }

        // 2. Classloader fallback + real .jar path + HexFormat + missing file + -2 tolerance + mcAssetsSent guard
        byte[] fakeAscii = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x00, 0x01, 0x7F, (byte) 0xFF };
        Path jarDir = tmp.resolve("mc-asset-jar-src"), fakeJar = tmp.resolve("fake-client.jar");
        try (var ignored = compileStubs(jarDir, Map.of("net/minecraft/client/Minecraft.java",
            "package net.minecraft.client; public class Minecraft { public Object getResourceManager() { throw new RuntimeException(\"boom\"); } }"))) {}
        try (var jos = new JarOutputStream(Files.newOutputStream(fakeJar))) {
            jos.putNextEntry(new JarEntry("net/minecraft/client/Minecraft.class"));
            jos.write(Files.readAllBytes(jarDir.resolve("net/minecraft/client/Minecraft.class")));
            jos.putNextEntry(new JarEntry("assets/minecraft/textures/font/ascii.png"));
            jos.write(fakeAscii);
        }
        List<String[]> seen = new ArrayList<>();
        NativeRuntime rtJar = mockCfgRuntime(tmp, seen, -2);
        try (var ucl = new java.net.URLClassLoader(new java.net.URL[] { fakeJar.toUri().toURL() }, HostSelfTest.class.getClassLoader())) {
            Object mc = ucl.loadClass("net.minecraft.client.Minecraft").getConstructor().newInstance();
            AdapterRegistry ar = new AdapterRegistry(rtJar);
            ar.onInit(mc, MC_26_1_2);
            eq(seen.size(), 2, "jar fallback sends ascii + jar path, skips missing nonlatin");
            check("0".equals(seen.get(0)[0]) && "ui.mc_font_ascii_hex".equals(seen.get(0)[1]), "ascii config key");
            check(HexFormat.of().formatHex(fakeAscii).equals(seen.get(0)[2]), "ascii hex exact match");
            check("0".equals(seen.get(1)[0]) && "ui.mc_jar_path".equals(seen.get(1)[1]), "jar path config key");
            check(fakeJar.toAbsolutePath().toString().equals(seen.get(1)[2]), "jar path exact match");
            ar.onInit(mc, MC_26_1_2);
            ar.onTick(mc, MC_26_1_2);
            eq(seen.size(), 2, "mcAssetsSent prevents duplicate sends on repeat init/tick");
            check(ar.readMcFont("does_not_exist.png") == null, "missing font returns null cleanly");
            // Unbound runtime skips cleanly
            NativeRuntime unbound = new NativeRuntime(tmp, tmp, null, null, false, true);
            AdapterRegistry arUn = new AdapterRegistry(unbound);
            arUn.onInit(mc, MC_26_1_2);
            check(true, "unbound runtime onInit skips asset send cleanly");
        }

        // 3. 26.1.2 ResourceManager + size cap (262144 ok, 262145 & 0 rejected) + VirtualPack.loadPacks hot reload
        Map<String, String> s26 = new LinkedHashMap<>();
        s26.put("net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String ns, String p) { public static Identifier fromNamespaceAndPath(String n, String p) { return new Identifier(n, p); } }");
        s26.put("net/minecraft/server/packs/resources/Resource.java", "package net.minecraft.server.packs.resources; import java.io.*; public class Resource { private final byte[] b; public Resource(byte[] b) { this.b = b; } public InputStream open() { return new ByteArrayInputStream(b); } }");
        s26.put("net/minecraft/server/packs/resources/ResourceManager.java", "package net.minecraft.server.packs.resources; import java.util.*; import net.minecraft.resources.Identifier; public class ResourceManager { public final Map<String, byte[]> m = new HashMap<>(); public Optional<Resource> getResource(Identifier id) { byte[] b = m.get(id.ns() + \":\" + id.p()); return b == null ? Optional.empty() : Optional.of(new Resource(b)); } }");
        s26.put("net/minecraft/client/Minecraft.java", "package net.minecraft.client; import net.minecraft.server.packs.resources.ResourceManager; public class Minecraft { public final ResourceManager rm = new ResourceManager(); public ResourceManager getResourceManager() { return rm; } }");
        s26.put("net/minecraft/server/packs/PackType.java", "package net.minecraft.server.packs; public enum PackType { CLIENT_RESOURCES, SERVER_DATA }");
        s26.put("net/minecraft/server/packs/repository/RepositorySource.java", "package net.minecraft.server.packs.repository; import java.util.function.Consumer; public interface RepositorySource { void loadPacks(Consumer<Object> c); }");
        s26.put("net/minecraft/server/packs/repository/TypedSrc.java", "package net.minecraft.server.packs.repository; import java.util.function.Consumer; import net.minecraft.server.packs.PackType; public class TypedSrc implements RepositorySource { final PackType t; public TypedSrc(PackType t) { this.t = t; } public void loadPacks(Consumer<Object> c) {} }");
        try (var cl = compileStubs(tmp.resolve("mc-asset-26"), s26)) {
            Object mc = cl.loadClass("net.minecraft.client.Minecraft").getConstructor().newInstance();
            Object rm = mc.getClass().getField("rm").get(mc);
            @SuppressWarnings("unchecked") Map<String, byte[]> map = (Map<String, byte[]>) rm.getClass().getField("m").get(rm);
            byte[] a1 = { 1, 2, 3 }, nl1 = { 4, 5 }, a2 = { 0x0A, 0x0B, 0x0C, 0x0D };
            byte[] exact = new byte[262144]; exact[0] = 0x11; exact[262143] = 0x22;
            map.put("minecraft:textures/font/ascii.png", a1);
            map.put("minecraft:textures/font/nonlatin_european.png", nl1);
            map.put("minecraft:textures/font/exact.png", exact);
            map.put("minecraft:textures/font/huge.png", new byte[262145]);
            map.put("minecraft:textures/font/empty.png", new byte[0]);
            List<String[]> c26 = new ArrayList<>();
            AdapterRegistry ar = new AdapterRegistry(mockCfgRuntime(tmp, c26, 0));
            ar.onInit(mc, MC_26_1_2);
            eq(c26.size(), 2, "26.1.2 dir code source skips ui.mc_jar_path");
            check("010203".equals(c26.get(0)[2]), "26.1.2 RM ascii hex");
            check("0405".equals(c26.get(1)[2]), "26.1.2 RM nonlatin hex");
            check(Arrays.equals(ar.readMcFont("exact.png"), exact), "262144 byte cap accepted");
            check(ar.readMcFont("huge.png") == null, "262145 byte font rejected");
            check(ar.readMcFont("empty.png") == null, "0 byte font rejected");
            // Swap font, ensure SERVER_DATA loadPacks does not re-send, CLIENT_RESOURCES loadPacks does on next tick
            map.put("minecraft:textures/font/ascii.png", a2);
            ar.onTick(mc, MC_26_1_2);
            eq(c26.size(), 2, "no resend before loadPacks");
            Class<?> cPt = cl.loadClass("net.minecraft.server.packs.PackType"), cSrc = cl.loadClass("net.minecraft.server.packs.repository.RepositorySource"), cTs = cl.loadClass("net.minecraft.server.packs.repository.TypedSrc");
            Object[] srvArr = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1);
            srvArr[0] = cTs.getConstructor(cPt).newInstance(cPt.getField("SERVER_DATA").get(null));
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(ar.vpack.wrapSources(srvArr, false)[1], (java.util.function.Consumer<Object>) o -> {});
            ar.onTick(mc, MC_26_1_2);
            eq(c26.size(), 2, "SERVER_DATA loadPacks does not trigger font resend");
            Object[] cliArr = (Object[]) java.lang.reflect.Array.newInstance(cSrc, 1);
            cliArr[0] = cTs.getConstructor(cPt).newInstance(cPt.getField("CLIENT_RESOURCES").get(null));
            cSrc.getMethod("loadPacks", java.util.function.Consumer.class).invoke(ar.vpack.wrapSources(cliArr, false)[1], (java.util.function.Consumer<Object>) o -> {});
            ar.onTick(mc, MC_26_1_2);
            eq(c26.size(), 4, "CLIENT_RESOURCES loadPacks re-sends fonts on next tick");
            check("0a0b0c0d".equals(c26.get(2)[2]), "hot-reloaded ascii hex matches new pack");
        }

        // 4. 1.21.1 obfuscated ResourceManager (fgo.ab -> getResource(akr.a) -> auc.d) + classloader fallback
        Map<String, String> s121 = new LinkedHashMap<>();
        s121.put("akr.java", "public record akr(String ns, String p) { public static akr a(String n, String p) { return new akr(n, p); } }");
        s121.put("auc.java", "import java.io.*; public class auc { final byte[] b; public auc(byte[] b) { this.b = b; } public InputStream d() { return new ByteArrayInputStream(b); } }");
        s121.put("aue.java", "import java.util.*; public class aue { public byte[] ascii; public Optional<auc> getResource(akr id) { return (ascii != null && \"minecraft\".equals(id.ns()) && \"textures/font/ascii.png\".equals(id.p())) ? Optional.of(new auc(ascii)) : Optional.empty(); } }");
        s121.put("fgo.java", "public class fgo { public final aue rm = new aue(); public aue ab() { return rm; } }");
        Path d121 = tmp.resolve("mc-asset-121");
        try (var cl = compileStubs(d121, s121)) {
            byte[] b121 = { (byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE }, fbNl = { 0x33, 0x44 };
            Files.createDirectories(d121.resolve("assets/minecraft/textures/font"));
            Files.write(d121.resolve("assets/minecraft/textures/font/nonlatin_european.png"), fbNl);
            Object fgo = cl.loadClass("fgo").getConstructor().newInstance();
            Object rm = fgo.getClass().getField("rm").get(fgo);
            rm.getClass().getField("ascii").set(rm, b121);
            List<String[]> c121 = new ArrayList<>();
            AdapterRegistry ar = new AdapterRegistry(mockCfgRuntime(tmp, c121, 0));
            ar.onInit(fgo, MC_1_21_1);
            eq(c121.size(), 2, "1.21.1 sends RM ascii + classloader fallback nonlatin");
            check("cafebabe".equals(c121.get(0)[2]), "1.21.1 fgo.ab/akr.a/getResource/auc.d ascii hex");
            check("3344".equals(c121.get(1)[2]), "1.21.1 fallback nonlatin hex");
        }
    }

    private static long mockCaptureMmap(List<String> calls, String failName, long slot, MemorySegment p, long pl) {
        String s = pl == 0L ? "" : new String(p.asSlice(0, pl).toArray(JAVA_BYTE), java.nio.charset.StandardCharsets.UTF_8);
        calls.add(slot + "=" + s);
        return (failName != null && s.endsWith(failName)) ? -11L : 64L;
    }

    private static void testSplitAndMountClots(Path tmp) throws Throwable {
        String sep = File.pathSeparator;
        check(NativeRuntime.splitClotPaths(null).isEmpty(), "splitClotPaths null");
        check(NativeRuntime.splitClotPaths("").isEmpty(), "splitClotPaths empty");
        check(NativeRuntime.splitClotPaths("   \t  ").isEmpty(), "splitClotPaths blank");
        check(NativeRuntime.splitClotPaths(sep + sep + "  " + sep).isEmpty(), "splitClotPaths only separators");
        check(NativeRuntime.splitClotPaths("pack.clot").equals(List.of("pack.clot")), "splitClotPaths single");
        check(NativeRuntime.splitClotPaths("  pack.clot  ").equals(List.of("pack.clot")), "splitClotPaths single trimmed");
        check(NativeRuntime.splitClotPaths("a" + sep + "b" + sep + "c").equals(List.of("a", "b", "c")), "splitClotPaths platform sep");
        check(NativeRuntime.splitClotPaths(sep + sep + "  " + sep + "a" + sep + sep + " b " + sep + "  " + sep).equals(List.of("a", "b")), "splitClotPaths skips empty segments");
        String winList = "C:\\foo\\a.clot; D:\\bar\\b.clot ;;E:\\baz\\c.clot;";
        List<String> winExp = List.of("C:\\foo\\a.clot", "D:\\bar\\b.clot", "E:\\baz\\c.clot");
        check(NativeRuntime.splitClotPaths(winList, ";").equals(winExp), "splitClotPaths Windows drive letters");
        if (";".equals(sep)) check(NativeRuntime.splitClotPaths(winList).equals(winExp), "splitClotPaths Windows default sep");
        String posixList = "/opt/a.clot:: /opt/b.clot :";
        List<String> posixExp = List.of("/opt/a.clot", "/opt/b.clot");
        check(NativeRuntime.splitClotPaths(posixList, ":").equals(posixExp), "splitClotPaths POSIX sep");
        if (":".equals(sep)) check(NativeRuntime.splitClotPaths(posixList).equals(posixExp), "splitClotPaths POSIX default sep");
        List<String> twenty = new ArrayList<>(), sixteen = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String p = "p" + i + ".clot";
            twenty.add(p);
            if (i < 16) sixteen.add(p);
        }
        check(NativeRuntime.splitClotPaths(String.join(sep, sixteen)).equals(sixteen), "splitClotPaths exact 16");
        check(NativeRuntime.splitClotPaths(sep + String.join(sep + sep, twenty) + sep).equals(sixteen), "splitClotPaths caps >16 at 16");
        check(NativeRuntime.splitClotPaths("a;b", "").isEmpty() && NativeRuntime.splitClotPaths("a;b", null).isEmpty(), "splitClotPaths empty/null sep");

        // Multi-clot mountClots: skips missing/failed segments, sets clotLoaded when any succeeds, configures clot_path + clot_path.<n>
        Path dir = Files.createDirectories(tmp.resolve("multiclot"));
        Path fa = Files.writeString(dir.resolve("a.clot"), "a"), fbad = Files.writeString(dir.resolve("bad.clot"), "x"), fc = Files.writeString(dir.resolve("c.clot"), "c");
        Path fmiss = dir.resolve("missing.clot");
        List<String[]> cfgs = new ArrayList<>();
        List<String> mmaps = new ArrayList<>();
        NativeRuntime rt = mockCfgRuntime(dir, cfgs, 0);
        var fClot = NativeRuntime.class.getDeclaredField("clotLoaded"); fClot.setAccessible(true); fClot.setBoolean(rt, false);
        var fMmap = NativeRuntime.class.getDeclaredField("fnMmap"); fMmap.setAccessible(true);
        var mhMmap = java.lang.invoke.MethodHandles.insertArguments(
            java.lang.invoke.MethodHandles.lookup().findStatic(HostSelfTest.class, "mockCaptureMmap",
                java.lang.invoke.MethodType.methodType(long.class, List.class, String.class, long.class, MemorySegment.class, long.class)),
            0, mmaps, "bad.clot");
        fMmap.set(rt, mhMmap);
        PrintStream prevErr = System.err;
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int mounted;
        try {
            System.setErr(new PrintStream(errBuf));
            mounted = rt.mountClots(fa + sep + fmiss + sep + sep + fbad + sep + fc);
        } finally { System.setErr(prevErr); }
        eq(mounted, 2, "mountClots mounted 2 of 4 segments");
        check(rt.hasClot(), "mountClots sets clotLoaded when any slot succeeds");
        check(rt.frame.get(LONG_LE, OFF_CLOT_MMAP_US) >= 1L, "mountClots records OFF_CLOT_MMAP_US");
        check(mmaps.equals(List.of("0=" + fa.toAbsolutePath(), "1=" + fbad.toAbsolutePath(), "1=" + fc.toAbsolutePath())), "mountClots slot sequence & retry on failed slot");
        eq(cfgs.size(), 2, "mountClots setConfig only for mounted slots");
        check("clot_path".equals(cfgs.get(0)[1]) && fa.toAbsolutePath().toString().equals(cfgs.get(0)[2]), "slot 0 uses clot_path");
        check("clot_path.1".equals(cfgs.get(1)[1]) && fc.toAbsolutePath().toString().equals(cfgs.get(1)[2]), "slot 1 uses clot_path.1");
        String errText = errBuf.toString();
        check(errText.contains("missing.clot") && errText.contains("bad.clot"), "mountClots warns on missing and failed segments");

        // All failing keeps clotLoaded false and OFF_CLOT_MMAP_US untouched
        cfgs.clear(); mmaps.clear(); fClot.setBoolean(rt, false); rt.frame.set(LONG_LE, OFF_CLOT_MMAP_US, 0L);
        try { System.setErr(new PrintStream(new ByteArrayOutputStream())); mounted = rt.mountClots(fbad.toString()); } finally { System.setErr(prevErr); }
        eq(mounted, 0, "mountClots all-fail returns 0");
        check(!rt.hasClot() && rt.frame.get(LONG_LE, OFF_CLOT_MMAP_US) == 0L && cfgs.isEmpty(), "mountClots all-fail leaves clotLoaded false");

        // Explicit separator-only prop does not fall back to default pack.clot; null/blank does
        Path fdef = Files.writeString(dir.resolve("pack.clot"), "d");
        eq(rt.mountClots(sep + sep), 0, "mountClots separator-only skips default fallback");
        check(!rt.hasClot(), "separator-only leaves clotLoaded false");
        eq(rt.mountClots(null), 1, "mountClots null falls back to pack.clot");
        check(rt.hasClot() && fdef.toAbsolutePath().toString().equals(cfgs.get(0)[2]), "null fallback mounts gameDir/pack.clot");

        // Unbound runtime is a no-op
        NativeRuntime unbound = new NativeRuntime(dir, dir, null, null, false, false);
        eq(unbound.mountClots(fa.toString()), 0, "mountClots unbound returns 0");

        // 18 existing files cap at 16 slots (0..15)
        List<String> files18 = new ArrayList<>();
        for (int i = 0; i < 18; i++) files18.add(Files.writeString(dir.resolve("slot" + i + ".clot"), "s").toString());
        cfgs.clear(); mmaps.clear(); fClot.setBoolean(rt, false);
        eq(rt.mountClots(String.join(sep, files18)), 16, "mountClots caps 18 files at 16 slots");
        check("clot_path.15".equals(cfgs.get(15)[1]) && mmaps.get(15).startsWith("15="), "last mounted slot is 15");
    }
    private static byte[] leBytes(Object... vals) {
        int n = 0;
        for (Object v : vals) n += (v instanceof Long || v instanceof Double) ? 8 : 4;
        var bb = java.nio.ByteBuffer.allocate(n).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (Object v : vals) {
            if (v instanceof Integer i) bb.putInt(i);
            else if (v instanceof Long l) bb.putLong(l);
            else if (v instanceof Double d) bb.putDouble(d);
        }
        return bb.array();
    }

    private static void testPlayableInvAndInteract(Path tmp) throws Throwable {
        runPlayableSuite(tmp, false);
        runPlayableSuite(tmp, true);
    }

    private static void runPlayableSuite(Path tmp, boolean is121) throws Throwable {
        int tag = is121 ? MC_1_21_1 : MC_26_1_2;
        String pfx = is121 ? "121 " : "26 ";
        Map<String, String> s = new LinkedHashMap<>();
        if (!is121) {
            s.put("net/minecraft/resources/Identifier.java", "package net.minecraft.resources; public record Identifier(String ns, String path) { public static Identifier parse(String s) { int i = s.indexOf(':'); return i < 0 ? new Identifier(\"minecraft\", s) : new Identifier(s.substring(0, i), s.substring(i + 1)); } public static Identifier tryParse(String s) { return parse(s); } @Override public String toString() { return ns + ':' + path; } }");
            s.put("net/minecraft/resources/ResourceKey.java", "package net.minecraft.resources; public record ResourceKey<T>(Identifier id) { public Identifier identifier() { return id; } }");
            s.put("net/minecraft/core/BlockPos.java", "package net.minecraft.core; public record BlockPos(int x, int y, int z) { public long asLong() { return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL); } }");
            s.put("net/minecraft/core/Direction.java", "package net.minecraft.core; public enum Direction { DOWN(0), UP(1), NORTH(2), SOUTH(3), WEST(4), EAST(5); final int d; Direction(int d) { this.d = d; } public int get3DDataValue() { return d; } }");
            s.put("net/minecraft/core/Registry.java", "package net.minecraft.core; public interface Registry<T> extends Iterable<T> { net.minecraft.resources.Identifier getKey(T v); }");
            s.put("net/minecraft/core/component/DataComponentPatch.java", "package net.minecraft.core.component; public final class DataComponentPatch { public static final DataComponentPatch EMPTY = new DataComponentPatch(0); final int tag; public DataComponentPatch(int t) { tag = t; } public boolean isEmpty() { return tag == 0; } @Override public int hashCode() { return tag; } }");
            s.put("net/minecraft/world/level/ItemLike.java", "package net.minecraft.world.level; public interface ItemLike {}");
            s.put("net/minecraft/world/item/Item.java", "package net.minecraft.world.item; public class Item implements net.minecraft.world.level.ItemLike { public final String id; public final int max; public Item(String id, int max) { this.id = id; this.max = max; } }");
            s.put("net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; import net.minecraft.core.component.DataComponentPatch; import net.minecraft.world.level.ItemLike; public final class ItemStack { public static final ItemStack EMPTY = new ItemStack(); public final Item item; public int count; public DataComponentPatch patch = DataComponentPatch.EMPTY; private ItemStack() { item = null; count = 0; } public ItemStack(ItemLike il, int c) { item = (Item) il; count = c; } public boolean isEmpty() { return this == EMPTY || item == null || \"minecraft:air\".equals(item.id) || count <= 0; } public Item getItem() { return item; } public int getCount() { return count; } public int getMaxStackSize() { return item == null ? 0 : item.max; } public void shrink(int n) { count = Math.max(0, count - n); } public DataComponentPatch getComponentsPatch() { return patch; } }");
            s.put("net/minecraft/core/registries/BuiltInRegistries.java", "package net.minecraft.core.registries; import java.util.*; import net.minecraft.core.Registry; import net.minecraft.resources.Identifier; import net.minecraft.world.item.Item; public class BuiltInRegistries { public static final class Reg<T> implements Registry<T> { public final List<T> vals = new ArrayList<>(); public final Map<Object, Identifier> rev = new IdentityHashMap<>(); public void add(String id, T v) { vals.add(v); rev.put(v, Identifier.parse(id)); } public Identifier getKey(T v) { return rev.get(v); } public Iterator<T> iterator() { return vals.iterator(); } } public static final Reg<Item> ITEM = new Reg<>(); public static final Item AIR = new Item(\"minecraft:air\", 64), DIAMOND = new Item(\"minecraft:diamond\", 64), PEARL = new Item(\"minecraft:ender_pearl\", 16), CONDUIT = new Item(\"enderio:conduit\", 64); static { ITEM.add(\"minecraft:air\", AIR); ITEM.add(\"minecraft:diamond\", DIAMOND); ITEM.add(\"minecraft:ender_pearl\", PEARL); ITEM.add(\"enderio:conduit\", CONDUIT); } }");
            s.put("net/minecraft/world/InteractionHand.java", "package net.minecraft.world; public enum InteractionHand { MAIN_HAND, OFF_HAND }");
            s.put("net/minecraft/world/InteractionResult.java", "package net.minecraft.world; public interface InteractionResult { final class Success implements InteractionResult {} final class Fail implements InteractionResult {} final class Pass implements InteractionResult {} final class TryEmpty implements InteractionResult {} Success SUCCESS = new Success(); Success CONSUME = new Success(); Fail FAIL = new Fail(); Pass PASS = new Pass(); TryEmpty TRY_WITH_EMPTY_HAND = new TryEmpty(); }");
            s.put("net/minecraft/world/phys/BlockHitResult.java", "package net.minecraft.world.phys; import net.minecraft.core.*; public record BlockHitResult(BlockPos pos, Direction dir) { public BlockPos getBlockPos() { return pos; } public Direction getDirection() { return dir; } }");
            s.put("net/minecraft/world/phys/shapes/VoxelShape.java", "package net.minecraft.world.phys.shapes; public class VoxelShape {}");
            s.put("net/minecraft/world/phys/shapes/CollisionContext.java", "package net.minecraft.world.phys.shapes; public interface CollisionContext {}");
            s.put("net/minecraft/world/level/BlockGetter.java", "package net.minecraft.world.level; public interface BlockGetter {}");
            s.put("net/minecraft/world/level/LevelAccessor.java", "package net.minecraft.world.level; public interface LevelAccessor {}");
            s.put("net/minecraft/world/WorldlyContainer.java", "package net.minecraft.world; public interface WorldlyContainer {}");
            s.put("net/minecraft/world/WorldlyContainerHolder.java", "package net.minecraft.world; import net.minecraft.core.BlockPos; import net.minecraft.world.level.LevelAccessor; import net.minecraft.world.level.block.state.BlockState; public interface WorldlyContainerHolder { WorldlyContainer getContainer(BlockState s, LevelAccessor l, BlockPos p); }");
            s.put("net/minecraft/world/level/block/state/BlockBehaviour.java", "package net.minecraft.world.level.block.state; public class BlockBehaviour { public static class Properties {} }");
            s.put("net/minecraft/world/level/block/state/BlockState.java", "package net.minecraft.world.level.block.state; public class BlockState {}");
            s.put("net/minecraft/world/level/block/state/StateDefinition.java", "package net.minecraft.world.level.block.state; public class StateDefinition<O, S> { public static class Builder<O, S> {} }");
            s.put("net/minecraft/world/entity/Entity.java", "package net.minecraft.world.entity; public class Entity { public int id = 7; public boolean shift; public int getId() { return id; } public boolean isShiftKeyDown() { return shift; } }");
            s.put("net/minecraft/world/entity/LivingEntity.java", "package net.minecraft.world.entity; import net.minecraft.world.item.ItemStack; public class LivingEntity extends Entity { public ItemStack main = ItemStack.EMPTY, off = ItemStack.EMPTY; public ItemStack getMainHandItem() { return main; } public ItemStack getOffhandItem() { return off; } }");
            s.put("net/minecraft/world/entity/item/ItemEntity.java", "package net.minecraft.world.entity.item; import net.minecraft.world.entity.Entity; import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.Level; public class ItemEntity extends Entity { public final double x, y, z; public final ItemStack stack; public int delay = -1; public ItemEntity(Level l, double x, double y, double z, ItemStack s) { this.x = x; this.y = y; this.z = z; this.stack = s; } public void setPickUpDelay(int d) { delay = d; } }");
            s.put("net/minecraft/world/level/Level.java", "package net.minecraft.world.level; import java.util.*; import net.minecraft.resources.*; import net.minecraft.world.entity.Entity; public class Level { public final List<Entity> spawned = new ArrayList<>(); public ResourceKey<Level> dimension() { return new ResourceKey<>(Identifier.parse(\"minecraft:overworld\")); } public boolean addFreshEntity(Entity e) { spawned.add(e); return true; } }");
            s.put("net/minecraft/server/level/ServerLevel.java", "package net.minecraft.server.level; public class ServerLevel extends net.minecraft.world.level.Level {}");
            s.put("net/minecraft/world/level/block/Block.java", "package net.minecraft.world.level.block; import net.minecraft.core.*; import net.minecraft.server.level.ServerLevel; import net.minecraft.world.*; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.player.Player; import net.minecraft.world.item.ItemStack; import net.minecraft.world.level.*; import net.minecraft.world.level.block.state.*; import net.minecraft.world.phys.BlockHitResult; import net.minecraft.world.phys.shapes.*; public class Block { public Block(BlockBehaviour.Properties p) {} public static VoxelShape box(double a, double b, double c, double d, double e, double f) { return new VoxelShape(); } protected InteractionResult useWithoutItem(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) { return InteractionResult.PASS; } protected InteractionResult useItemOn(ItemStack k, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hn, BlockHitResult h) { return InteractionResult.TRY_WITH_EMPTY_HAND; } public void setPlacedBy(Level l, BlockPos p, BlockState s, LivingEntity e, ItemStack i) {} protected void affectNeighborsAfterRemoval(BlockState s, ServerLevel l, BlockPos p, boolean m) {} protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) {} public InteractionResult probeUse(BlockState s, Level l, BlockPos p, Player pl, BlockHitResult h) { return useWithoutItem(s, l, p, pl, h); } public InteractionResult probeUseItem(ItemStack k, BlockState s, Level l, BlockPos p, Player pl, InteractionHand hn, BlockHitResult h) { return useItemOn(k, s, l, p, pl, hn, h); } }");
            s.put("net/minecraft/world/entity/player/Inventory.java", "package net.minecraft.world.entity.player; import java.util.Arrays; import net.minecraft.world.item.ItemStack; public class Inventory { public final ItemStack[] slots = new ItemStack[41]; public Inventory() { Arrays.fill(slots, ItemStack.EMPTY); } public int getContainerSize() { return slots.length; } public ItemStack getItem(int i) { return slots[i]; } public void setItem(int i, ItemStack s) { slots[i] = s; } }");
            s.put("net/minecraft/world/inventory/AbstractContainerMenu.java", "package net.minecraft.world.inventory; import net.minecraft.world.item.ItemStack; public class AbstractContainerMenu { public ItemStack carried = ItemStack.EMPTY; public int broadcasts; public ItemStack getCarried() { return carried; } public void setCarried(ItemStack s) { carried = s; } public void broadcastChanges() { broadcasts++; } }");
            s.put("net/minecraft/world/entity/player/Player.java", "package net.minecraft.world.entity.player; import java.util.*; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.item.ItemEntity; import net.minecraft.world.inventory.AbstractContainerMenu; import net.minecraft.world.item.ItemStack; public class Player extends LivingEntity { public final Inventory inv = new Inventory(); public final AbstractContainerMenu inventoryMenu = new AbstractContainerMenu(); public AbstractContainerMenu containerMenu = new AbstractContainerMenu(); public boolean creative, infMat; public final List<ItemStack> dropped = new ArrayList<>(); public final List<Boolean> dropRandom = new ArrayList<>(); public Inventory getInventory() { return inv; } public boolean isCreative() { return creative; } public boolean hasInfiniteMaterials() { return infMat; } public ItemEntity drop(ItemStack s, boolean r) { dropped.add(s); dropRandom.add(r); return null; } }");
            s.put("net/minecraft/server/players/PlayerList.java", "package net.minecraft.server.players; import java.util.*; public class PlayerList { public final List<Object> players = new ArrayList<>(); public List<Object> getPlayers() { return players; } }");
            s.put("net/minecraft/server/MinecraftServer.java", "package net.minecraft.server; import java.util.*; import java.util.concurrent.Executor; import net.minecraft.server.level.ServerLevel; import net.minecraft.server.players.PlayerList; public class MinecraftServer implements Executor { public final ServerLevel ow = new ServerLevel(); public final PlayerList pl = new PlayerList(); public boolean sameThread = true; public final Deque<Runnable> q = new ArrayDeque<>(); public String getServerVersion() { return \"26.1.2\"; } public ServerLevel overworld() { return ow; } public List<ServerLevel> getAllLevels() { return List.of(ow); } public PlayerList getPlayerList() { return pl; } public boolean isSameThread() { return sameThread; } public void execute(Runnable r) { q.add(r); } public void drain() { while (!q.isEmpty()) q.poll().run(); } }");
            s.put("net/minecraft/client/renderer/LevelRenderer.java", "package net.minecraft.client.renderer; import java.util.*; public class LevelRenderer { public final List<String> calls = new ArrayList<>(); public void setSectionDirty(int x, int y, int z) { calls.add(\"S:\" + x + \",\" + y + \",\" + z); } public void setSectionDirtyWithNeighbors(int x, int y, int z) { calls.add(\"N:\" + x + \",\" + y + \",\" + z); } }");
            s.put("net/minecraft/client/Minecraft.java", "package net.minecraft.client; import net.minecraft.client.renderer.LevelRenderer; import net.minecraft.server.MinecraftServer; import net.minecraft.world.entity.player.Player; public class Minecraft { public LevelRenderer levelRenderer = new LevelRenderer(); public Player player; public MinecraftServer sp; public MinecraftServer getSingleplayerServer() { return sp; } }");
        } else {
            s.put("akr.java", "public record akr(String ns, String path) { public static akr c(String s) { int i = s.indexOf(':'); return i < 0 ? new akr(\"minecraft\", s) : new akr(s.substring(0, i), s.substring(i + 1)); } @Override public String toString() { return ns + ':' + path; } }");
            s.put("akq.java", "public record akq<T>(akr id) { public akr a() { return id; } }");
            s.put("jd.java", "public record jd(int x, int y, int z) { public long a() { return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL); } }");
            s.put("ji.java", "public enum ji { a(0), b(1), c(2), d(3), e(4), f(5); final int k; ji(int k) { this.k = k; } public int d() { return k; } }");
            s.put("jz.java", "public interface jz<T> extends Iterable<T> { akr b(T v); }");
            s.put("kn.java", "public final class kn { public static final kn a = new kn(0); final int t; public kn(int t) { this.t = t; } public boolean d() { return t == 0; } @Override public int hashCode() { return t; } }");
            s.put("dcv.java", "public interface dcv {}");
            s.put("cul.java", "public class cul implements dcv { public final String id; public final int max; public cul(String id, int max) { this.id = id; this.max = max; } }");
            s.put("cuq.java", "public final class cuq { public static final cuq l = new cuq(); public final cul item; public int cnt; public kn patch = kn.a; private cuq() { item = null; cnt = 0; } public cuq(dcv il, int c) { item = (cul) il; cnt = c; } public boolean e() { return this == l || item == null || \"minecraft:air\".equals(item.id) || cnt <= 0; } public cul g() { return item; } public int H() { return cnt; } public int j() { return item == null ? 0 : item.max; } public void h(int n) { cnt = Math.max(0, cnt - n); } public kn d() { return patch; } }");
            s.put("lt.java", "import java.util.*; public class lt { public static final class R<T> implements jz<T> { public final List<T> vals = new ArrayList<>(); public final Map<Object, akr> rev = new IdentityHashMap<>(); public void add(String id, T v) { vals.add(v); rev.put(v, akr.c(id)); } public akr b(T v) { return rev.get(v); } public Iterator<T> iterator() { return vals.iterator(); } } public static final R<cul> g = new R<>(); public static final cul AIR = new cul(\"minecraft:air\", 64), DIAMOND = new cul(\"minecraft:diamond\", 64), PEARL = new cul(\"minecraft:ender_pearl\", 16), CONDUIT = new cul(\"enderio:conduit\", 64); static { g.add(\"minecraft:air\", AIR); g.add(\"minecraft:diamond\", DIAMOND); g.add(\"minecraft:ender_pearl\", PEARL); g.add(\"enderio:conduit\", CONDUIT); } }");
            s.put("bqq.java", "public enum bqq { a, b }");
            s.put("bqr.java", "public enum bqr { a, b, c, d, e, f }");
            s.put("bqt.java", "public enum bqt { a, b, c, d, e, f }");
            s.put("ewy.java", "public record ewy(jd pos, ji dir) { public jd a() { return pos; } public ji b() { return dir; } }");
            s.put("exv.java", "public class exv {}");
            s.put("exh.java", "public interface exh {}");
            s.put("dcc.java", "public interface dcc {}");
            s.put("dcx.java", "public interface dcx {}");
            s.put("brd.java", "public interface brd {}");
            s.put("bre.java", "public interface bre { brd a(dtc s, dcx l, jd p); }");
            s.put("dtb.java", "public class dtb { public static class d {} }");
            s.put("dtc.java", "public class dtc {}");
            s.put("dtd.java", "public class dtd<O, S> { public static class a<O, S> {} }");
            s.put("bsr.java", "public class bsr { public int id = 7; public boolean shift; public int an() { return id; } public boolean bW() { return shift; } }");
            s.put("btn.java", "public class btn extends bsr { public cuq main = cuq.l, off = cuq.l; public cuq eT() { return main; } public cuq eU() { return off; } }");
            s.put("cjh.java", "public class cjh extends bsr { public final double x, y, z; public final cuq stack; public int delay = -1; public cjh(dcw l, double x, double y, double z, cuq s) { this.x = x; this.y = y; this.z = z; this.stack = s; } public void b(int d) { delay = d; } }");
            s.put("dcw.java", "import java.util.*; public class dcw { public final List<bsr> spawned = new ArrayList<>(); public akq<dcw> af() { return new akq<>(akr.c(\"minecraft:overworld\")); } public boolean b(bsr e) { spawned.add(e); return true; } }");
            s.put("aqu.java", "public class aqu extends dcw {}");
            s.put("dfy.java", "public class dfy { public dfy(dtb.d p) {} public static exv a(double a, double b, double c, double d, double e, double f) { return new exv(); } protected bqr a(dtc s, dcw l, jd p, cmx pl, ewy h) { return bqr.e; } protected bqt a(cuq k, dtc s, dcw l, jd p, cmx pl, bqq hn, ewy h) { return bqt.d; } public void a(dcw l, jd p, dtc s, btn e, cuq i) {} protected void a(dtc s, dcw l, jd p, dtc ns, boolean m) {} protected void a(dtd.a<dfy, dtc> b) {} public bqr probeUse(dtc s, dcw l, jd p, cmx pl, ewy h) { return a(s, l, p, pl, h); } public bqt probeUseItem(cuq k, dtc s, dcw l, jd p, cmx pl, bqq hn, ewy h) { return a(k, s, l, p, pl, hn, h); } }");
            s.put("cmw.java", "import java.util.Arrays; public class cmw { public final cuq[] slots = new cuq[41]; public cmw() { Arrays.fill(slots, cuq.l); } public int b() { return slots.length; } public cuq a(int i) { return slots[i]; } public void a(int i, cuq s) { slots[i] = s; } }");
            s.put("cpu.java", "public class cpu { public cuq carried = cuq.l; public int broadcasts; public cuq g() { return carried; } public void b(cuq s) { carried = s; } public void d() { broadcasts++; } }");
            s.put("cmx.java", "import java.util.*; public class cmx extends btn { public final cmw inv = new cmw(); public final cpu cc = new cpu(); public cpu cd = new cpu(); public boolean creative, infMat; public final List<cuq> dropped = new ArrayList<>(); public final List<Boolean> dropRandom = new ArrayList<>(); public cmw fY() { return inv; } public boolean f() { return creative; } public boolean fL() { return infMat; } public cjh a(cuq s, boolean r) { dropped.add(s); dropRandom.add(r); return null; } }");
            s.put("PList.java", "import java.util.*; public class PList { public final List<Object> players = new ArrayList<>(); public List<Object> t() { return players; } }");
            s.put("Srv.java", "import java.util.*; import java.util.concurrent.Executor; public class Srv implements Executor { public final aqu ow = new aqu(); public final PList pl = new PList(); public boolean sameThread = true; public final Deque<Runnable> q = new ArrayDeque<>(); public String getServerVersion() { return \"1.21.1\"; } public aqu I() { return ow; } public List<aqu> K() { return List.of(ow); } public PList ah() { return pl; } public boolean bx() { return sameThread; } public void execute(Runnable r) { q.add(r); } public void drain() { while (!q.isEmpty()) q.poll().run(); } }");
            s.put("gex.java", "import java.util.*; public class gex { public final List<String> calls = new ArrayList<>(); public void b(int x, int y, int z) { calls.add(\"S:\" + x + \",\" + y + \",\" + z); } public void a(int x, int y, int z) { calls.add(\"N:\" + x + \",\" + y + \",\" + z); } }");
            s.put("fgo.java", "public class fgo { public gex f = new gex(); public cmx s; public Srv sp; public Srv V() { return sp; } }");
        }
        try (var cl = compileStubs(tmp.resolve(is121 ? "play-121" : "play-26"), s)) {
            byte[] pbBytes = ContentBridge.generateProxyBlock(is121);
            Class<?> cProxy = new ClassLoader(cl) { Class<?> d() { return defineClass("com.marrow.host.MarrowProxyBlock", pbBytes, 0, pbBytes.length); } }.d();
            Class<?> cProp = cl.loadClass(is121 ? "dtb$d" : "net.minecraft.world.level.block.state.BlockBehaviour$Properties");
            Class<?> cBlk = cl.loadClass(is121 ? "dfy" : "net.minecraft.world.level.block.Block");
            Class<?> cSt = cl.loadClass(is121 ? "dtc" : "net.minecraft.world.level.block.state.BlockState");
            Class<?> cLvl = cl.loadClass(is121 ? "dcw" : "net.minecraft.world.level.Level");
            Class<?> cBp = cl.loadClass(is121 ? "jd" : "net.minecraft.core.BlockPos");
            Class<?> cPl = cl.loadClass(is121 ? "cmx" : "net.minecraft.world.entity.player.Player");
            Class<?> cHand = cl.loadClass(is121 ? "bqq" : "net.minecraft.world.InteractionHand");
            Class<?> cBhr = cl.loadClass(is121 ? "ewy" : "net.minecraft.world.phys.BlockHitResult");
            Class<?> cDir = cl.loadClass(is121 ? "ji" : "net.minecraft.core.Direction");
            Class<?> cStk = cl.loadClass(is121 ? "cuq" : "net.minecraft.world.item.ItemStack");
            Class<?> cIl = cl.loadClass(is121 ? "dcv" : "net.minecraft.world.level.ItemLike");
            Class<?> cPat = cl.loadClass(is121 ? "kn" : "net.minecraft.core.component.DataComponentPatch");
            Class<?> cReg = cl.loadClass(is121 ? "lt" : "net.minecraft.core.registries.BuiltInRegistries");
            Class<?> cIr = cl.loadClass(is121 ? "bqr" : "net.minecraft.world.InteractionResult");
            Class<?> cIir = cl.loadClass(is121 ? "bqt" : "net.minecraft.world.InteractionResult");
            Object air = cReg.getField("AIR").get(null), diamond = cReg.getField("DIAMOND").get(null);
            Object pearl = cReg.getField("PEARL").get(null), conduit = cReg.getField("CONDUIT").get(null);
            Object emptyStk = cStk.getField(is121 ? "l" : "EMPTY").get(null);
            var mkStk = cStk.getConstructor(cIl, int.class);
            long hAir = xxh64("minecraft:air"), hDia = xxh64("minecraft:diamond"), hPrl = xxh64("minecraft:ender_pearl"), hCnd = xxh64("enderio:conduit");

            NativeRuntime rt = new NativeRuntime(tmp, tmp, null, null, false, false);
            var fInit = NativeRuntime.class.getDeclaredField("initialized"); fInit.setAccessible(true); fInit.setBoolean(rt, true);
            AdapterRegistry ar = new AdapterRegistry(rt);
            ContentBridge cb = ar.content;
            Object srv = cl.loadClass(is121 ? "Srv" : "net.minecraft.server.MinecraftServer").getConstructor().newInstance();
            Object ow = srv.getClass().getField("ow").get(srv);
            Object pl = cPl.getConstructor().newInstance();
            @SuppressWarnings("unchecked") List<Object> plist = (List<Object>) srv.getClass().getField("pl").get(srv).getClass().getField("players").get(srv.getClass().getField("pl").get(srv));
            plist.add(pl);
            Object mc = cl.loadClass(is121 ? "fgo" : "net.minecraft.client.Minecraft").getConstructor().newInstance();
            mc.getClass().getField(is121 ? "s" : "player").set(mc, pl);
            ar.onInit(mc, tag);

            // 1. MarrowProxyBlock.useItemOn + useWithoutItem + HostFrame snapshot
            Object blk = cProxy.getConstructor(cProp, int.class).newInstance(cProp.getConstructor().newInstance(), 17);
            Object st = cSt.getConstructor().newInstance();
            Object bp = cBp.getConstructor(int.class, int.class, int.class).newInstance(10, 64, -4);
            Object dirEast = cDir.getField(is121 ? "f" : "EAST").get(null);
            Object dirNorth = cDir.getField(is121 ? "c" : "NORTH").get(null);
            Object mainHand = cHand.getField(is121 ? "a" : "MAIN_HAND").get(null);
            Object offHand = cHand.getField(is121 ? "b" : "OFF_HAND").get(null);
            Object irPass = cIr.getField(is121 ? "e" : "PASS").get(null), irConsume = cIr.getField(is121 ? "c" : "CONSUME").get(null), irSucc = cIr.getField(is121 ? "a" : "SUCCESS").get(null);
            Object iirPass = cIir.getField(is121 ? "d" : "TRY_WITH_EMPTY_HAND").get(null), iirSucc = cIir.getField(is121 ? "a" : "SUCCESS").get(null);
            var mProbeItem = cBlk.getMethod("probeUseItem", cStk, cSt, cLvl, cBp, cPl, cHand, cBhr);
            var mProbeUse = cBlk.getMethod("probeUse", cSt, cLvl, cBp, cPl, cBhr);
            int[] retOut = { 0 }, hits = { 0 }, lastDef = { -1 };
            MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
                @Override public int onHook(long b) { return 0; }
                @Override public void onInit(Object m, int t) {} @Override public void onTick(Object m, int t) {} @Override public void onShutdown(Object m) {}
                @Override public void onResize(Object g, int w, int h) {} @Override public void onFrameBegin(Object m) {} @Override public void onFrameEnd(Object m) {}
                @Override public void onWorldPost(Object g, Object mv, Object p, int t) {} @Override public void onHud(Object g, float pt, int t) {}
                @Override public void onServerTick(Object sv) {} @Override public void onPlayerJoin(Object p) {} @Override public void onPlayerLeave(Object p) {} @Override public void onNetC2S(Object p) {}
                @Override public Object interactionResult(int code, int t) { return ar.interactionResult(code, t); }
                @Override public int onBlockUse(int id, Object s0, Object l, Object p, Object p0, Object h, int t) { hits[0]++; lastDef[0] = id; ar.onBlockUse(id, s0, l, p, p0, h, t); return retOut[0]; }
                @Override public int onBlockInteract(int id, Object k, Object s0, Object l, Object p, Object p0, Object hn, Object h, int t) { hits[0]++; lastDef[0] = id; ar.onBlockInteract(id, k, s0, l, p, p0, hn, h, t); return retOut[0]; }
            };
            Object bhrEast = cBhr.getConstructor(cBp, cDir).newInstance(bp, dirEast);
            Object cndStk = mkStk.newInstance(conduit, 12);
            MarrowBridge.activeHooksMask = 0L;
            check(mProbeItem.invoke(blk, cndStk, st, ow, bp, pl, mainHand, bhrEast) == iirPass && hits[0] == 0, pfx + "useItemOn gated -> pass");

            MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
            pl.getClass().getField("shift").setBoolean(pl, true);
            retOut[0] = 0;
            check(mProbeItem.invoke(blk, cndStk, st, ow, bp, pl, offHand, bhrEast) == iirPass, pfx + "useItemOn ret 0 -> pass");
            eq(lastDef[0], 17, pfx + "useItemOn defId");
            eq(rt.frame.get(LONG_LE, OFF_HELD_ITEM_HASH), hCnd, pfx + "OFF_HELD_ITEM_HASH");
            eq(rt.frame.get(INT_LE, OFF_HELD_ITEM_COUNT), 12, pfx + "OFF_HELD_ITEM_COUNT");
            eq(rt.frame.get(INT_LE, OFF_CLICKED_FACE), 5, pfx + "OFF_CLICKED_FACE EAST=5");
            eq(rt.frame.get(INT_LE, OFF_INTERACT_FLAGS), 3, pfx + "OFF_INTERACT_FLAGS sneak+offhand=3");

            retOut[0] = OUT_CANCEL_EVENT;
            pl.getClass().getField("shift").setBoolean(pl, false);
            Object bhrNullDir = cBhr.getConstructor(cBp, cDir).newInstance(bp, null);
            check(mProbeItem.invoke(blk, emptyStk, st, ow, bp, pl, mainHand, bhrNullDir) == iirPass, pfx + "useItemOn OUT_CANCEL_EVENT only -> pass");
            eq(rt.frame.get(LONG_LE, OFF_HELD_ITEM_HASH), 0L, pfx + "empty held hash=0");
            eq(rt.frame.get(INT_LE, OFF_HELD_ITEM_COUNT), 0, pfx + "empty held count=0");
            eq(rt.frame.get(INT_LE, OFF_CLICKED_FACE), -1, pfx + "null dir clicked_face=-1");
            eq(rt.frame.get(INT_LE, OFF_INTERACT_FLAGS), 0, pfx + "flags=0");

            retOut[0] = OUT_CANCEL_INTERACT;
            Object bhrNorth = cBhr.getConstructor(cBp, cDir).newInstance(bp, dirNorth);
            check(mProbeItem.invoke(blk, cndStk, st, ow, bp, pl, mainHand, bhrNorth) == iirSucc, pfx + "useItemOn OUT_CANCEL_INTERACT -> SUCCESS");
            eq(rt.frame.get(INT_LE, OFF_CLICKED_FACE), 2, pfx + "OFF_CLICKED_FACE NORTH=2");
            eq(rt.frame.get(INT_LE, OFF_INTERACT_FLAGS), 0, pfx + "flags main+stand=0");
            check(mProbeItem.invoke(blk, cndStk, st, ow, bp, pl, offHand, bhrNorth) == iirSucc, pfx + "useItemOn offhand cancel");
            eq(rt.frame.get(INT_LE, OFF_INTERACT_FLAGS), 2, pfx + "flags offhand=2");
            pl.getClass().getField("shift").setBoolean(pl, true);
            check(mProbeItem.invoke(blk, cndStk, st, ow, bp, pl, mainHand, bhrNorth) == iirSucc, pfx + "useItemOn sneak cancel");
            eq(rt.frame.get(INT_LE, OFF_INTERACT_FLAGS), 1, pfx + "flags sneak=1");

            pl.getClass().getField("main").set(pl, mkStk.newInstance(diamond, 5));
            retOut[0] = OUT_CANCEL_EVENT;
            check(mProbeUse.invoke(blk, st, ow, bp, pl, bhrEast) == irConsume, pfx + "useWithoutItem OUT_CANCEL_EVENT -> CONSUME");
            eq(rt.frame.get(LONG_LE, OFF_HELD_ITEM_HASH), hDia, pfx + "useWithoutItem held hash");
            eq(rt.frame.get(INT_LE, OFF_HELD_ITEM_COUNT), 5, pfx + "useWithoutItem held count");
            retOut[0] = OUT_CANCEL_INTERACT;
            check(mProbeUse.invoke(blk, st, ow, bp, pl, bhrEast) == irSucc, pfx + "useWithoutItem OUT_CANCEL_INTERACT -> SUCCESS");
            retOut[0] = 0;
            check(mProbeUse.invoke(blk, st, ow, bp, pl, bhrEast) == irPass, pfx + "useWithoutItem 0 -> PASS");

            // 2. 42-slot PlayerInv mirror (41 slots + carried) + generation counter + O(1) cache
            Object inv = pl.getClass().getField("inv").get(pl);
            Object[] slots = (Object[]) inv.getClass().getField("slots").get(inv);
            Object invMenu = pl.getClass().getField(is121 ? "cc" : "inventoryMenu").get(pl);
            Object contMenu = pl.getClass().getField(is121 ? "cd" : "containerMenu").get(pl);
            Object metaStk = mkStk.newInstance(conduit, 3);
            metaStk.getClass().getField("patch").set(metaStk, cPat.getConstructor(int.class).newInstance(0x5A5A));
            slots[0] = mkStk.newInstance(diamond, 32);
            slots[39] = mkStk.newInstance(pearl, 16);
            slots[40] = metaStk;
            contMenu.getClass().getField("carried").set(contMenu, mkStk.newInstance(conduit, 7));

            MarrowBridge.activeHooksMask = 0L;
            ar.onServerTick(srv);
            eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 0, pfx + "inv mirror gated when mask=0");
            MarrowBridge.activeHooksMask = HOOK_HUD_2D;
            ar.onServerTick(srv);
            eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 1, pfx + "inv mirror gen=1 on first sync");
            eq(rt.playerInv.get(LONG_LE, 0L), hDia, pfx + "slot 0 hash");
            eq(rt.playerInv.get(INT_LE, 8L), 32, pfx + "slot 0 amount");
            eq(rt.playerInv.get(INT_LE, 12L), 64, pfx + "slot 0 max_stack");
            eq(rt.playerInv.get(LONG_LE, 16L), 0L, pfx + "slot 0 empty meta_hash=0");
            eq(rt.playerInv.get(LONG_LE, 1L * 24L), 0L, pfx + "slot 1 empty");
            eq(rt.playerInv.get(LONG_LE, 39L * 24L), hPrl, pfx + "slot 39 hash");
            eq(rt.playerInv.get(INT_LE, 39L * 24L + 12L), 16, pfx + "slot 39 max=16");
            eq(rt.playerInv.get(LONG_LE, 40L * 24L), hCnd, pfx + "slot 40 hash");
            check(rt.playerInv.get(LONG_LE, 40L * 24L + 16L) != 0L, pfx + "slot 40 non-empty meta_hash");
            eq(rt.playerInv.get(LONG_LE, 41L * 24L), hCnd, pfx + "slot 41 carried hash");
            eq(rt.playerInv.get(INT_LE, 41L * 24L + 8L), 7, pfx + "slot 41 carried amount");
            ar.onServerTick(srv);
            eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 1, pfx + "inv mirror unchanged -> gen stays 1");
            slots[2] = mkStk.newInstance(diamond, 1);
            ar.onServerTick(srv);
            eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 2, pfx + "inv mirror changed -> gen=2");
            slots[3] = mkStk.newInstance(diamond, 2);
            MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
            ar.onTick(mc, tag);
            eq(rt.frame.get(INT_LE, OFF_PLAYER_INV_GEN), 3, pfx + "client tick MP inv sync -> gen=3");
            check(cb.resolveItemByHash(null, is121, hCnd) == conduit && cb.resolveItemByHash(null, is121, hDia) == diamond, pfx + "O(1) item_hash cache hit");
            mc.getClass().getField("sp").set(mc, srv);

            // 3. CMD_SET_PLAYER_SLOT (26) + server queue + clamp + empty + unknown + truncated
            srv.getClass().getField("sameThread").setBoolean(srv, false);
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(5, 10, hDia), mc, null, is121, 0L);
            check(slots[5] == emptyStk, pfx + "CMD_SET_PLAYER_SLOT queued off-thread");
            srv.getClass().getMethod("drain").invoke(srv);
            check(slots[5].getClass().getField("item").get(slots[5]) == diamond && slots[5].getClass().getField(is121 ? "cnt" : "count").getInt(slots[5]) == 10, pfx + "CMD_SET_PLAYER_SLOT set slot 5");
            check(invMenu.getClass().getField("broadcasts").getInt(invMenu) >= 1, pfx + "inventoryMenu.broadcastChanges called");
            srv.getClass().getField("sameThread").setBoolean(srv, true);
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(-9, 999, hPrl), mc, null, is121, 0L);
            check(slots[0].getClass().getField("item").get(slots[0]) == pearl && slots[0].getClass().getField(is121 ? "cnt" : "count").getInt(slots[0]) == 16, pfx + "slot clamped -9->0, amt 999->16");
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(99, 4, hCnd), mc, null, is121, 0L);
            check(slots[40].getClass().getField("item").get(slots[40]) == conduit && slots[40].getClass().getField(is121 ? "cnt" : "count").getInt(slots[40]) == 4, pfx + "slot clamped 99->40");
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(40, 0, hCnd), mc, null, is121, 0L);
            check(slots[40] == emptyStk, pfx + "amt 0 -> EMPTY");
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(5, Integer.MIN_VALUE, 0L), mc, null, is121, 0L);
            check(slots[5] == emptyStk, pfx + "amt MIN_VALUE -> EMPTY");
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, leBytes(0, 5, 0x123456789ABCDEF0L), mc, null, is121, 0L);
            check(slots[0].getClass().getField("item").get(slots[0]) == pearl, pfx + "unknown hash leaves slot intact");
            cb.handleCommand(CMD_SET_PLAYER_SLOT, 0, new byte[15], mc, null, is121, 0L);

            // 4. CMD_SET_CARRIED (27)
            cb.handleCommand(CMD_SET_CARRIED, 0, leBytes(50, hPrl), mc, null, is121, 0L);
            Object car = contMenu.getClass().getField("carried").get(contMenu);
            check(car.getClass().getField("item").get(car) == pearl && car.getClass().getField(is121 ? "cnt" : "count").getInt(car) == 16, pfx + "CMD_SET_CARRIED clamped to 16");
            eq(rt.playerInv.get(INT_LE, 41L * 24L + 8L), 16, pfx + "carried mirrored immediately");
            cb.handleCommand(CMD_SET_CARRIED, 0, leBytes(-1, hPrl), mc, null, is121, 0L);
            check(contMenu.getClass().getField("carried").get(contMenu) == emptyStk, pfx + "CMD_SET_CARRIED <=0 -> EMPTY");
            cb.handleCommand(CMD_SET_CARRIED, 0, new byte[11], mc, null, is121, 0L);

            // 5. CMD_CONSUME_HELD (28)
            Object mh = mkStk.newInstance(diamond, 10), oh = mkStk.newInstance(conduit, 5);
            pl.getClass().getField("main").set(pl, mh); pl.getClass().getField("off").set(pl, oh);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(3, 0), mc, null, is121, 0L);
            eq(mh.getClass().getField(is121 ? "cnt" : "count").getInt(mh), 7, pfx + "consume main 10-3=7");
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(20, 1), mc, null, is121, 0L);
            eq(oh.getClass().getField(is121 ? "cnt" : "count").getInt(oh), 0, pfx + "consume off clamped 5->0");
            pl.getClass().getField("creative").setBoolean(pl, true);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(2, 0), mc, null, is121, 0L);
            eq(mh.getClass().getField(is121 ? "cnt" : "count").getInt(mh), 7, pfx + "consume skipped in creative");
            pl.getClass().getField("creative").setBoolean(pl, false);
            pl.getClass().getField("infMat").setBoolean(pl, true);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(2, 0), mc, null, is121, 0L);
            eq(mh.getClass().getField(is121 ? "cnt" : "count").getInt(mh), 7, pfx + "consume skipped with infinite materials");
            pl.getClass().getField("infMat").setBoolean(pl, false);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(0, 0), mc, null, is121, 0L);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(-2, 0), mc, null, is121, 0L);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(1, 2), mc, null, is121, 0L);
            cb.handleCommand(CMD_CONSUME_HELD, 0, leBytes(1, -1), mc, null, is121, 0L);
            cb.handleCommand(CMD_CONSUME_HELD, 0, new byte[7], mc, null, is121, 0L);
            eq(mh.getClass().getField(is121 ? "cnt" : "count").getInt(mh), 7, pfx + "invalid consume args ignored");

            // 6. CMD_DROP_ITEM (29)
            @SuppressWarnings("unchecked") List<Object> dropped = (List<Object>) pl.getClass().getField("dropped").get(pl);
            @SuppressWarnings("unchecked") List<Boolean> dropRand = (List<Boolean>) pl.getClass().getField("dropRandom").get(pl);
            cb.handleCommand(CMD_DROP_ITEM, 0, leBytes(99, hPrl), mc, null, is121, 0L);
            eq(dropped.size(), 1, pfx + "CMD_DROP_ITEM dropped 1");
            check(dropped.get(0).getClass().getField(is121 ? "cnt" : "count").getInt(dropped.get(0)) == 16 && !dropRand.get(0), pfx + "drop clamped 16, throwRandomly=false");
            cb.handleCommand(CMD_DROP_ITEM, 0, leBytes(0, hDia), mc, null, is121, 0L);
            cb.handleCommand(CMD_DROP_ITEM, 0, leBytes(5, hAir), mc, null, is121, 0L);
            cb.handleCommand(CMD_DROP_ITEM, 0, leBytes(5, 0xBADL), mc, null, is121, 0L);
            cb.handleCommand(CMD_DROP_ITEM, 0, new byte[11], mc, null, is121, 0L);
            eq(dropped.size(), 1, pfx + "invalid drops ignored");

            // 7. CMD_SPAWN_WORLD_ITEM (30)
            @SuppressWarnings("unchecked") List<Object> spawned = (List<Object>) ow.getClass().getField("spawned").get(ow);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(1.5d, 65.25d, -2.5d, 40, hCnd), mc, null, is121, 0L);
            eq(spawned.size(), 1, pfx + "CMD_SPAWN_WORLD_ITEM spawned 1");
            Object ie = spawned.get(0);
            check(ie.getClass().getField("x").getDouble(ie) == 1.5d && ie.getClass().getField("y").getDouble(ie) == 65.25d && ie.getClass().getField("z").getDouble(ie) == -2.5d, pfx + "ItemEntity coords");
            eq(ie.getClass().getField("delay").getInt(ie), 10, pfx + "ItemEntity pickupDelay=10");
            Object ieStk = ie.getClass().getField("stack").get(ie);
            check(ieStk.getClass().getField("item").get(ieStk) == conduit && ieStk.getClass().getField(is121 ? "cnt" : "count").getInt(ieStk) == 40, pfx + "ItemEntity stack");
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(Double.NaN, 0d, 0d, 1, hDia), mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(0d, Double.POSITIVE_INFINITY, 0d, 1, hDia), mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(0d, 0d, Double.NEGATIVE_INFINITY, 1, hDia), mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(0d, 0d, 0d, 0, hDia), mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(0d, 0d, 0d, 1, hAir), mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, new byte[35], mc, null, is121, 0L);
            cb.handleCommand(CMD_SPAWN_WORLD_ITEM, 0, leBytes(0d, 0d, 0d, 1, hDia), null, null, is121, 0L);
            eq(spawned.size(), 1, pfx + "invalid spawns ignored");

            // 8. CMD_MARK_SECTION_DIRTY (31)
            Object lr = mc.getClass().getField(is121 ? "f" : "levelRenderer").get(mc);
            @SuppressWarnings("unchecked") List<String> lrCalls = (List<String>) lr.getClass().getField("calls").get(lr);
            cb.handleCommand(CMD_MARK_SECTION_DIRTY, 0, leBytes(2, -1, 7), mc, null, is121, 0L);
            check(List.of("S:2,-1,7").equals(lrCalls), pfx + "CMD_MARK_SECTION_DIRTY calls setSectionDirty");
            cb.handleCommand(CMD_MARK_SECTION_DIRTY, 0, new byte[11], mc, null, is121, 0L);
            mc.getClass().getField(is121 ? "f" : "levelRenderer").set(mc, null);
            cb.handleCommand(CMD_MARK_SECTION_DIRTY, 0, leBytes(3, 4, 5), mc, null, is121, 0L);
            cb.handleCommand(CMD_MARK_SECTION_DIRTY, 0, leBytes(3, 4, 5), null, null, is121, 0L);
            check(List.of("S:2,-1,7").equals(lrCalls), pfx + "null levelRenderer/mc safe");
            check(air != null, pfx + "air ref");
            MarrowBridge.activeHooksMask = 0L; MarrowBridge.dispatcher = null;
        }
    }
    private static boolean keyDown(Object opt, String field) throws Throwable {
        Object km = opt.getClass().getField(field).get(opt);
        return km.getClass().getField("down").getBoolean(km);
    }
}
