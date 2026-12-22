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
            testXxh64();
            testNativeRuntimeNoDllAndRings(tmp);
            testFastGate();
            testBytecodeTransformsAndCache(tmp);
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
            check(clsCount >= 2, "bridge jar has MarrowBridge + MarrowNative");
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
        eq(OFF_SODIUM_GBUFFER_FBO, 0x080, "OFF_SODIUM_GBUFFER_FBO");
        eq(OFF_SODIUM_COLORTEX0, 0x084, "OFF_SODIUM_COLORTEX0");
        eq(OFF_SODIUM_COLORTEX1, 0x088, "OFF_SODIUM_COLORTEX1");
        eq(OFF_SODIUM_COLORTEX2, 0x08C, "OFF_SODIUM_COLORTEX2");
        eq(OFF_SODIUM_DEPTHTEX1, 0x090, "OFF_SODIUM_DEPTHTEX1");
        eq(OFF_SODIUM_SHADOW_FBO, 0x094, "OFF_SODIUM_SHADOW_FBO");
        eq(OFF_SODIUM_SHADOW_TEX, 0x098, "OFF_SODIUM_SHADOW_TEX");
        eq(OFF_SODIUM_HDR_COPY_TEX, 0x09C, "OFF_SODIUM_HDR_COPY_TEX");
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
        eq(OFF_EYE_IN_WATER, 0x154, "OFF_EYE_IN_WATER");
        eq(OFF_EYE_BLOCK_LIGHT, 0x158, "OFF_EYE_BLOCK_LIGHT");
        eq(OFF_EYE_SKY_LIGHT, 0x15C, "OFF_EYE_SKY_LIGHT");
        eq(OFF_NIGHT_VISION, 0x160, "OFF_NIGHT_VISION");
        eq(OFF_HELD_LIGHT, 0x164, "OFF_HELD_LIGHT");
        eq(OFF_PLAYER_HEALTH, 0x168, "OFF_PLAYER_HEALTH");
        eq(OFF_PLAYER_FOOD, 0x16C, "OFF_PLAYER_FOOD");
        eq(OFF_MOUSE_X, 0x170, "OFF_MOUSE_X");
        eq(OFF_MOUSE_Y, 0x174, "OFF_MOUSE_Y");
        eq(OFF_SCROLL_DX, 0x178, "OFF_SCROLL_DX");
        eq(OFF_SCROLL_DY, 0x17C, "OFF_SCROLL_DY");
        eq(OFF_MOUSE_BUTTONS, 0x180, "OFF_MOUSE_BUTTONS");
        eq(OFF_CURSOR_GRABBED, 0x184, "OFF_CURSOR_GRABBED");
        eq(OFF_MC_SCREEN_OPEN, 0x188, "OFF_MC_SCREEN_OPEN");
        eq(OFF_CHUNK_DIRTY, 0x18C, "OFF_CHUNK_DIRTY");
        eq(OFF_KEY_BITMAP, 0x190, "OFF_KEY_BITMAP");
        eq(OFF_PLAYER_BLOCK_POS, 0x1D0, "OFF_PLAYER_BLOCK_POS");
        eq(OFF_TARGET_BLOCK_ID, 0x1DC, "OFF_TARGET_BLOCK_ID");
        eq(OFF_GBUFFER_MV, 0x200, "OFF_GBUFFER_MV");
        eq(OFF_GBUFFER_PROJ, 0x240, "OFF_GBUFFER_PROJ");
        eq(OFF_GBUFFER_MV_INV, 0x280, "OFF_GBUFFER_MV_INV");
        eq(OFF_GBUFFER_PROJ_INV, 0x2C0, "OFF_GBUFFER_PROJ_INV");
        eq(OFF_FRUSTUM_PLANES, 0x300, "OFF_FRUSTUM_PLANES");
        eq(OFF_OUT_FOV_SCALE, 0x360, "OFF_OUT_FOV_SCALE");
        eq(OFF_OUT_FREECAM_ACTIVE, 0x364, "OFF_OUT_FREECAM_ACTIVE");
        eq(OFF_OUT_FREECAM_POS, 0x368, "OFF_OUT_FREECAM_POS");
        eq(OFF_OUT_FREECAM_YAW_PITCH, 0x380, "OFF_OUT_FREECAM_YAW_PITCH");
        eq(OFF_BOOT_US, 0x400, "OFF_BOOT_US");
        eq(OFF_CLOT_MMAP_US, 0x408, "OFF_CLOT_MMAP_US");
        eq(OFF_DISPATCH_NS, 0x410, "OFF_DISPATCH_NS");
        eq(OFF_GPU_PASS_NS, 0x418, "OFF_GPU_PASS_NS");
        eq(OFF_MOD_COUNT, 0x420, "OFF_MOD_COUNT");
        eq(OFF_QUARANTINED_COUNT, 0x424, "OFF_QUARANTINED_COUNT");
        eq(OFF_CLOCK_MODE, 0x428, "OFF_CLOCK_MODE");
        eq(OFF_STEP_REMAINING, 0x42C, "OFF_STEP_REMAINING");
        eq(OFF_VIRTUAL_TIME_NS, 0x430, "OFF_VIRTUAL_TIME_NS");
        eq(OFF_CONTROL_PORT, 0x438, "OFF_CONTROL_PORT");
        eq(OFF_FPS_EWMA, 0x43C, "OFF_FPS_EWMA");
        eq(OFF_PER_MOD_US_TOP32, 0x440, "OFF_PER_MOD_US_TOP32");
        eq(OFF_BLOOD_UBO, 0x600, "OFF_BLOOD_UBO");
        eq(BLOOD_UBO_BYTES, 1792, "BLOOD_UBO_BYTES");
        eq(OFF_STATUS_LEN, 0xD00, "OFF_STATUS_LEN");
        eq(OFF_STATUS_BUF, 0xD04, "OFF_STATUS_BUF");
        eq(EVENT_CAP * EVENT_STRIDE + RING_DATA_OFF, EVENT_RING_BYTES, "EventRing total");
        eq(CMD_DATA_BYTES + RING_DATA_OFF, CMD_RING_BYTES, "CmdRing total");
        eq(MC_1_7_10, 10710, "MC_1_7_10");
        eq(MC_1_21_1, 12101, "MC_1_21_1");
        eq(MC_26_1_2, 260102, "MC_26_1_2");
        eq(HOOK_INIT, 1L, "HOOK_INIT");
        eq(HOOK_SODIUM_WATER, 1L << 18, "HOOK_SODIUM_WATER");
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

        // Write CMD_WRAP at end, then CMD_CURSOR at 0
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
            @Override public void onFrameBegin(Object mc) {}
            @Override public void onFrameEnd(Object mc) {}
            @Override public void onWorldPost(Object t, Object mv, Object p, int tag) { TRACE.add("onWorldPost:" + tag); }
            @Override public void onHud(Object t, float pt, int tag) { TRACE.add("onHud:" + tag); }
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

        // 1. Synthetic 1.7.10 EntityRenderer: func_78471_a(FJ)V with ldc "hand"
        byte[] erOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/client/renderer/EntityRenderer"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MTD_void, ClassFile.ACC_PUBLIC, b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
            cb.withMethodBody("func_78471_a", MethodTypeDesc.of(CD_void, CD_float, CD_long), ClassFile.ACC_PUBLIC, b -> {
                b.ldc("world").invokestatic(cdSelf, "mark", mtdMark);
                b.ldc("hand").invokestatic(cdSelf, "mark", mtdMark);
                b.ldc("clearDepth").invokestatic(cdSelf, "mark", mtdMark);
                b.return_();
            });
            cb.withMethodBody("func_78480_b", MethodTypeDesc.of(CD_void, CD_float), ClassFile.ACC_PUBLIC, b -> {
                b.ldc("hudBody").invokestatic(cdSelf, "mark", mtdMark).return_();
            });
        });
        byte[] erOut1 = tr.transform(null, HostSelfTest.class.getClassLoader(), "net/minecraft/client/renderer/EntityRenderer", null, null, erOrig);
        check(erOut1 != null, "EntityRenderer transformed");
        check(cf.verify(erOut1).isEmpty(), "EntityRenderer passes JVM verification");
        eq(tr.transformCount.get(), 1, "transformCount == 1 after miss");

        // Second transform hits cache without calling ClassFile.transformClass
        byte[] erOut2 = tr.transform(null, HostSelfTest.class.getClassLoader(), "net/minecraft/client/renderer/EntityRenderer", null, null, erOrig);
        check(Arrays.equals(erOut1, erOut2), "cache hit returns identical bytes");
        eq(tr.transformCount.get(), 1, "transformCount unchanged on cache hit");
        Path expectedCache = cacheDir.resolve(String.format("%016x_%d.class", xxh64("net/minecraft/client/renderer/EntityRenderer"), erOrig.length));
        check(Files.isRegularFile(expectedCache), "cache file created at <hash>_<origLen>.class");

        // Verify exact execution order: world -> onWorldPost:10710 -> hand -> clearDepth
        TRACE.clear();
        MarrowBridge.activeHooksMask = HOOK_WORLD_POST | HOOK_HUD_2D;
        Class<?> erCls = new ClassLoader(HostSelfTest.class.getClassLoader()) {
            Class<?> def(byte[] b) { return defineClass("net.minecraft.client.renderer.EntityRenderer", b, 0, b.length); }
        }.def(erOut1);
        Object er = erCls.getConstructor().newInstance();
        erCls.getMethod("func_78471_a", float.class, long.class).invoke(er, 0.5f, 0L);
        erCls.getMethod("func_78480_b", float.class).invoke(er, 0.5f);
        check(TRACE.equals(List.of("world", "onWorldPost:10710", "hand", "clearDepth", "hudBody", "onHud:10710")),
            "EntityRenderer execution order: " + TRACE);

        // 2. Synthetic 26.1.2 GameRenderer: resize, renderLevel, render
        ClassDesc cdLr = ClassDesc.ofInternalName("net/minecraft/client/renderer/LevelRenderer");
        ClassDesc cdDt = ClassDesc.ofInternalName("net/minecraft/client/DeltaTracker");
        byte[] grOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/client/renderer/GameRenderer"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("resize", MethodTypeDesc.of(CD_void, CD_int, CD_int), ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("renderLevel", MethodTypeDesc.of(CD_void, cdDt), ClassFile.ACC_PUBLIC, b -> {
                b.aconst_null().invokevirtual(cdLr, "renderLevel", MTD_void);
                b.ldc("clearDepth26").invokestatic(cdSelf, "mark", mtdMark);
                b.return_();
            });
            cb.withMethodBody("render", MethodTypeDesc.of(CD_void, cdDt, CD_boolean), ClassFile.ACC_PUBLIC, CodeBuilder::return_);
        });
        byte[] grOut = tr.transform(null, null, "net/minecraft/client/renderer/GameRenderer", null, null, grOrig);
        check(grOut != null && verifyWithDummyHierarchy(grOut), "GameRenderer transformed & verified");
        check(indexOfInvoke(grOut, "renderLevel", "com/marrow/bridge/MarrowBridge", "onWorldPost")
            < indexOfInvoke(grOut, "renderLevel", HostSelfTest.class.getName().replace('.', '/'), "mark"),
            "GameRenderer.onWorldPost injected before clearDepth");
        check(indexOfInvoke(grOut, "resize", "com/marrow/bridge/MarrowBridge", "onResize") >= 0, "GameRenderer.resize hooked");
        check(indexOfInvoke(grOut, "render", "com/marrow/bridge/MarrowBridge", "onHud") >= 0, "GameRenderer.render hooked");

        // 3. Synthetic Minecraft: <init>, tick, close
        ClassDesc cdGc = ClassDesc.ofInternalName("net/minecraft/client/main/GameConfig");
        byte[] mcOrig = cf.build(ClassDesc.ofInternalName("net/minecraft/client/Minecraft"), cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("<init>", MethodTypeDesc.of(CD_void, cdGc), ClassFile.ACC_PUBLIC,
                b -> b.aload(0).invokespecial(CD_Object, "<init>", MTD_void).return_());
            cb.withMethodBody("tick", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
            cb.withMethodBody("close", MTD_void, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
        });
        byte[] mcOut = tr.transform(null, null, "net/minecraft/client/Minecraft", null, null, mcOrig);
        check(mcOut != null && verifyWithDummyHierarchy(mcOut), "Minecraft transformed & verified");
        check(indexOfInvoke(mcOut, "<init>", "com/marrow/bridge/MarrowBridge", "onInit") >= 0, "Minecraft.<init> hooked");
        check(indexOfInvoke(mcOut, "tick", "com/marrow/bridge/MarrowBridge", "onTick") >= 0, "Minecraft.tick hooked");
        check(indexOfInvoke(mcOut, "close", "com/marrow/bridge/MarrowBridge", "onShutdown") == 0, "Minecraft.close hooked at @HEAD");

        // 4. Synthetic 1.21.1 LevelRenderer
        ClassDesc cdMat = ClassDesc.ofInternalName("org/joml/Matrix4f");
        MethodTypeDesc mtdLr121 = MethodTypeDesc.of(CD_void, cdDt, CD_boolean, CD_Object, CD_Object, CD_Object, cdMat, cdMat);
        byte[] lrOrig = cf.build(cdLr, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.withMethodBody("renderLevel", mtdLr121, ClassFile.ACC_PUBLIC, CodeBuilder::return_);
        });
        byte[] lrOut = tr.transform(null, null, "net/minecraft/client/renderer/LevelRenderer", null, null, lrOrig);
        check(lrOut != null && verifyWithDummyHierarchy(lrOut), "LevelRenderer transformed & verified");
        check(indexOfInvoke(lrOut, "renderLevel", "com/marrow/bridge/MarrowBridge", "onWorldPost") >= 0, "LevelRenderer.renderLevel hooked");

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