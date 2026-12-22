package com.marrow.host17;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowBridge17;
import com.marrow.bridge.MarrowNative;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.marrow.host17.ClassFilePatcher.Arg.*;
import static com.marrow.host17.ClassFilePatcher.MethodHook;
import static com.marrow.host17.Host17Abi.*;

/**
 * Pure Java 8 self-test suite for {@code host/agent17}.
 */
public final class Host17SelfTest {
    private static int passed;
    private static int failed;

    private Host17SelfTest() {}

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "--agent-smoke".equals(args[0])) {
            check(MarrowBridge.class.getClassLoader() == null, "MarrowBridge loaded on bootstrap CL");
            check(MarrowBridge17.class.getClassLoader() == null, "MarrowBridge17 loaded on bootstrap CL");
            Class<?> mn = Class.forName("com.marrow.bridge.MarrowNative");
            check(mn.getClassLoader() == null, "MarrowNative loaded on bootstrap CL");
            finish("agent-smoke");
            return;
        }
        Path workDir = args.length > 0 ? Paths.get(args[0]) : Files.createTempDirectory("marrow17-test");
        Path mcJar = args.length > 1 && !args[1].isEmpty() ? Paths.get(args[1]) : null;
        Files.createDirectories(workDir);

        testAbi();
        testPatcherAndLiveExecution();
        testGeneratedSubclasses();
        testRuntimeAndRings(workDir, mcJar);
        testSplitAndMountClots(workDir);
        testVirtualPack17();
        testContentBridge17();
        testAdapter17(workDir);

        finish("Host17SelfTest");
    }

    private static void finish(String label) {
        System.out.println("[" + label + "] " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("  FAIL: " + msg);
        }
    }

    private static void testAbi() {
        check(MAGIC == 0x4D525731, "MAGIC");
        check(ABI_VERSION == 1, "ABI_VERSION");
        check(MC_1_7_10 == 10710, "MC_1_7_10");
        check(HOST_FRAME_BYTES == 4096, "HOST_FRAME_BYTES");
        check(OFF_ACTIVE_HOOKS_MASK == 0x010, "OFF_ACTIVE_HOOKS_MASK");
        check(OFF_DEPTH_IS_RBO == 0x064, "OFF_DEPTH_IS_RBO");
        check(OFF_KEY_BITMAP == 0x190, "OFF_KEY_BITMAP");
        check(HF_OUT_FOG_RGBA == 0x3C8, "HF_OUT_FOG_RGBA");
        check(OFF_BLOOD_UBO == 0x600, "OFF_BLOOD_UBO");
        check(OFF_STATUS_LEN == 0xD00 && OFF_STATUS_BUF == 0xD04, "STATUS offsets");
        check(MAX_CLOT_SLOTS == 16 && FACE_NONE == 0xFF, "MAX_CLOT_SLOTS and FACE_NONE");
        check(OUT_CANCEL_EVENT == 1 && OUT_CANCEL_INTERACT == (1 << 11), "OUT_CANCEL bits");
        check(INTERACT_FLAG_SNEAKING == 1 && INTERACT_FLAG_OFFHAND == 2, "INTERACT_FLAG bits");
        check(HF_HELD_ITEM_HASH == 0x0D8 && HF_HELD_ITEM_COUNT == 0x0E0 && HF_CLICKED_FACE == 0x0E4,
            "HF_HELD_ITEM / HF_CLICKED_FACE offsets");
        check(HF_PLAYER_INV_ADDR == 0x0E8 && HF_PLAYER_INV_GEN == 0x0F0 && HF_INTERACT_FLAGS == 0x0F4,
            "HF_PLAYER_INV / HF_INTERACT_FLAGS offsets");
        check(HF_HELD_STACK_BYTES == 16, "HF_HELD_STACK_BYTES");

        int[] xs = { 0, 1, -1, 123456, -987654, 33554431, -33554432 };
        int[] ys = { 0, 1, -1, 64, 255, 2047, -2048 };
        int[] zs = { 0, -5, 42, -33554432, 33554431, 999, -999 };
        for (int i = 0; i < xs.length; i++) {
            long p = packBlockPos(xs[i], ys[i], zs[i]);
            check(unpackX(p) == xs[i] && unpackY(p) == ys[i] && unpackZ(p) == zs[i], "packBlockPos #" + i);
        }
        check(encodeDimId("minecraft:overworld") == 0, "dim overworld");
        check(encodeDimId("minecraft:the_nether") == -1, "dim nether");
        check(encodeDimId("minecraft:the_end") == 1, "dim end");
        check(xxh64("") == 0xEF46DB3751D8E999L, "xxh64 empty");
        check(xxh64("abc") == 0x44BC2CF5AD770999L, "xxh64 abc");
        String longStr = "abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        check(xxh64(longStr) == xxh64(longStr.getBytes(StandardCharsets.UTF_8), 0L), "xxh64 >32B deterministic");
        check("hello".equals(trimNull("hello\0world")), "trimNull");
    }

    public static final class TraceSink {
        public static final StringBuilder LOG = new StringBuilder();
        public static boolean vetoNext;
        public static int lastSum;
        public static void mark(int tag) { LOG.append(tag).append(','); }
        public static boolean guard(Object a, Object b, Object c, int x, int y, int z, int f) {
            lastSum = x + y + z + f + (a != null ? 1 : 0) + (b != null ? 2 : 0) + (c != null ? 4 : 0);
            LOG.append(vetoNext ? "V," : "P,");
            return vetoNext;
        }
        public static void reset() { LOG.setLength(0); vetoNext = false; lastSum = 0; }
    }

    /** Exercises long/double CP slots, switches, wide iinc, try/catch at PC 0, and StackMapTable promotions. */
    public static final class StressTarget {
        public static final long BIG_L = 0x123456789ABCDEF0L;
        public static final double BIG_D = 3.141592653589793;

        public static int tableSwitch(int x) {
            int r;
            switch (x) {
                case 0: r = 10; break;
                case 1: r = 20; break;
                case 2: r = 30; break;
                default: r = -1; break;
            }
            return r + (int) (BIG_L & 1L) + (BIG_D > 3.0 ? 1 : 0);
        }

        public static int lookupSwitch(int x) {
            switch (x) {
                case 10: return 1;
                case 1000: return 2;
                case -500: return 3;
                default: return 0;
            }
        }

        public static int tryAtZero(boolean fail) {
            try {
                if (fail) {
                    throw new IllegalStateException("boom");
                }
                return 7;
            } catch (IllegalStateException e) {
                return 9;
            }
        }

        public static String near63Delta(int a, int b) {
            int acc = a + b + (a * 3) - (b * 2) + (a ^ b) + (a & 7) + (b | 3);
            acc = acc + (a * 5) - (b * 4) + (a << 1) + (b >> 1) + (acc ^ 0x55);
            acc = acc + (a * 7) - (b * 6) + (acc & 0xFF) + (a | b);
            String s = (acc & 1) == 0 ? new StringBuilder("even:").append(acc).toString()
                                      : new StringBuilder("odd:").append(acc).toString();
            return s;
        }

        public static int withInvoke(int x) {
            int y = helper(x);
            return y + helper(x + 1);
        }

        public static int helper(int v) {
            return v * 2;
        }

        public static int wideLoop(int n) {
            int x0 = n;
            x0 += 400; // wide iinc (> 127)
            return x0;
        }

        public static boolean vetoStraight(Object a, Object b, Object c, int x, int y, int z, int f) {
            TraceSink.mark(20);
            return false;
        }

        public static boolean vetoBranched(Object a, Object b, Object c, int x, int y, int z, int f) {
            TraceSink.mark(21);
            if (x > 0 && f >= 0) {
                return false;
            }
            return true;
        }
    }

    private static byte[] readClassBytes(Class<?> c) throws Exception {
        String res = "/" + c.getName().replace('.', '/') + ".class";
        try (InputStream in = c.getResourceAsStream(res)) {
            if (in == null) {
                throw new IllegalStateException("missing class resource: " + res);
            }
            return Host17Runtime.readBounded(in, 4 * 1024 * 1024);
        }
    }

    private static void testPatcherAndLiveExecution() throws Exception {
        // Invalid inputs rejected cleanly.
        check(ClassFilePatcher.patch(null, Collections.<MethodHook>emptyList()) == null, "null class returns null");
        boolean threw = false;
        try {
            ClassFilePatcher.patch(new byte[32], Collections.singletonList(
                MethodHook.head("a", "()V", "X", "y", "()V")));
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "bad magic throws IllegalArgumentException");

        byte[] orig = readClassBytes(StressTarget.class);
        String sink = TraceSink.class.getName().replace('.', '/');
        String self = StressTarget.class.getName().replace('.', '/');
        List<MethodHook> hooks = Arrays.asList(
            MethodHook.head("tableSwitch", "(I)I", sink, "mark", "(I)V", intConst(1)),
            MethodHook.tail("tableSwitch", "(I)I", sink, "mark", "(I)V", intConst(2)),
            MethodHook.head("lookupSwitch", "(I)I", sink, "mark", "(I)V", intConst(3)),
            MethodHook.tail("lookupSwitch", "(I)I", sink, "mark", "(I)V", intConst(4)),
            MethodHook.head("tryAtZero", "(Z)I", sink, "mark", "(I)V", intConst(5)),
            MethodHook.tail("tryAtZero", "(Z)I", sink, "mark", "(I)V", intConst(6)),
            MethodHook.head("near63Delta", "(II)Ljava/lang/String;", sink, "mark", "(I)V", intConst(7)),
            MethodHook.tail("near63Delta", "(II)Ljava/lang/String;", sink, "mark", "(I)V", intConst(8)),
            MethodHook.beforeInvoke("withInvoke", "(I)I", self, "helper", "(I)I", sink, "mark", "(I)V", intConst(10)),
            MethodHook.afterInvoke("withInvoke", "(I)I", self, "helper", "(I)I", sink, "mark", "(I)V", intConst(11)),
            MethodHook.head("wideLoop", "(I)I", sink, "mark", "(I)V", intConst(12)),
            MethodHook.tail("wideLoop", "(I)I", sink, "mark", "(I)V", intConst(13)),
            MethodHook.headVeto("vetoStraight",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
                sink, "guard",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
                true, ALOAD_0, ALOAD_1, ALOAD_2, ILOAD_3, iload(4), iload(5), iload(6)),
            MethodHook.headVeto("vetoBranched",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
                sink, "guard",
                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;IIII)Z",
                true, ALOAD_0, ALOAD_1, ALOAD_2, ILOAD_3, iload(4), iload(5), iload(6))
        );
        byte[] patched = ClassFilePatcher.patch(orig, hooks);
        check(patched != null && patched.length > orig.length, "StressTarget patched");

        // Define in child-first ClassLoader and execute under the real JVM bytecode verifier.
        final byte[] pb = patched;
        final String binName = StressTarget.class.getName();
        ClassLoader cl = new ClassLoader(Host17SelfTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (binName.equals(name)) {
                    Class<?> c = defineClass(name, pb, 0, pb.length);
                    if (resolve) {
                        resolveClass(c);
                    }
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> loaded = cl.loadClass(binName);
        TraceSink.reset();
        Method mTs = loaded.getMethod("tableSwitch", int.class);
        check(((Integer) mTs.invoke(null, Integer.valueOf(1))).intValue() == 21, "tableSwitch(1)==21");
        check(((Integer) mTs.invoke(null, Integer.valueOf(99))).intValue() == 0, "tableSwitch(99)==0");
        Method mLs = loaded.getMethod("lookupSwitch", int.class);
        check(((Integer) mLs.invoke(null, Integer.valueOf(1000))).intValue() == 2, "lookupSwitch(1000)==2");
        check(((Integer) mLs.invoke(null, Integer.valueOf(-500))).intValue() == 3, "lookupSwitch(-500)==3");
        Method mTz = loaded.getMethod("tryAtZero", boolean.class);
        check(((Integer) mTz.invoke(null, Boolean.FALSE)).intValue() == 7, "tryAtZero(false)==7");
        check(((Integer) mTz.invoke(null, Boolean.TRUE)).intValue() == 9, "tryAtZero(true)==9");
        Method mN = loaded.getMethod("near63Delta", int.class, int.class);
        check(StressTarget.near63Delta(3, 5).equals(mN.invoke(null, Integer.valueOf(3), Integer.valueOf(5))), "near63Delta");
        Method mWi = loaded.getMethod("withInvoke", int.class);
        check(((Integer) mWi.invoke(null, Integer.valueOf(4))).intValue() == 18, "withInvoke(4)==18");
        Method mWl = loaded.getMethod("wideLoop", int.class);
        check(((Integer) mWl.invoke(null, Integer.valueOf(5))).intValue() == 405, "wideLoop(5)==405");
        check("1,2,1,2,3,4,3,4,5,6,5,6,7,8,10,11,10,11,12,13,".equals(TraceSink.LOG.toString()),
            "hook trace exact: " + TraceSink.LOG);

        Method mVs = loaded.getMethod("vetoStraight",
            Object.class, Object.class, Object.class, int.class, int.class, int.class, int.class);
        Method mVb = loaded.getMethod("vetoBranched",
            Object.class, Object.class, Object.class, int.class, int.class, int.class, int.class);
        TraceSink.reset();
        TraceSink.vetoNext = true;
        check(Boolean.TRUE.equals(mVs.invoke(null, "a", null, "c",
            Integer.valueOf(1), Integer.valueOf(2), Integer.valueOf(3), Integer.valueOf(4))),
            "vetoStraight returns true on veto");
        check(TraceSink.lastSum == (1 + 2 + 3 + 4 + 1 + 4), "headVeto forwarded all 7 args");
        TraceSink.vetoNext = false;
        check(Boolean.FALSE.equals(mVs.invoke(null, null, null, null,
            Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0))),
            "vetoStraight falls through when not vetoed");
        TraceSink.vetoNext = true;
        check(Boolean.TRUE.equals(mVb.invoke(null, null, null, null,
            Integer.valueOf(5), Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(2))),
            "vetoBranched returns true on veto");
        TraceSink.vetoNext = false;
        check(Boolean.FALSE.equals(mVb.invoke(null, null, null, null,
            Integer.valueOf(5), Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(2))),
            "vetoBranched runs body when not vetoed");
        check("V,P,20,V,P,21,".equals(TraceSink.LOG.toString()),
            "headVeto trace exact: " + TraceSink.LOG);

        // No-op when no method matches.
        check(ClassFilePatcher.patch(orig, Collections.singletonList(
            MethodHook.head("doesNotExist", "()V", sink, "mark", "(I)V", intConst(1)))) == null,
            "unmatched hook returns null");
    }

    private static void testGeneratedSubclasses() {
        byte[][] gens = {
            ClassFilePatcher.generateProxyBlock17(),
            ClassFilePatcher.generateProxyItem17(),
            ClassFilePatcher.generateProxyBlockItem17(),
            ClassFilePatcher.generateCursorScreen17()
        };
        for (int i = 0; i < gens.length; i++) {
            byte[] g = gens[i];
            int magic = ((g[0] & 0xFF) << 24) | ((g[1] & 0xFF) << 16) | ((g[2] & 0xFF) << 8) | (g[3] & 0xFF);
            int major = ((g[6] & 0xFF) << 8) | (g[7] & 0xFF);
            check(magic == 0xCAFEBABE && major == 52 && g.length > 80, "generated subclass #" + i);
        }
        String proxyBlkLatin = new String(gens[0], StandardCharsets.ISO_8859_1);
        check(proxyBlkLatin.contains("isInteractCancelled"), "MarrowProxyBlock17 calls isInteractCancelled");
    }

    private static final class MockBackend implements Host17Runtime.NativeBackend {
        private long nextAddr = 0x1000_0007L; // intentionally unaligned to exercise 128B padding
        private final Map<Long, ByteBuffer> bufs = new LinkedHashMap<Long, ByteBuffer>();
        final Map<String, String> configs = new LinkedHashMap<String, String>();
        final List<String> configLog = new ArrayList<String>();
        final List<String> mmapLog = new ArrayList<String>();
        final Map<Long, byte[]> queries = new HashMap<Long, byte[]>();
        int initCalls, shutdownCalls, dispatchCalls, pollCalls, resizeW, resizeH, configCalls, lastReloadSlot;
        long lastHook, lastGlLoader, lastMmapSlot;
        String lastMmapPath, lastReloadDll, lastReloadShadow, failMmapSuffix;
        int nextDispatchOut;
        int nextDispatchFrameOut;
        long nextReloadHooksMask;
        boolean setReloadHooksMask;
        ByteBuffer lastFrameBuf;

        @Override public boolean loadLibrary(String absPath) { return true; }
        @Override public int abiVersion() { return ABI_VERSION; }
        @Override public int init(long fa, long gl) { initCalls++; lastGlLoader = gl; return 0; }
        @Override public void shutdown() { shutdownCalls++; }
        @Override public int dispatch(long fa, long hb) {
            dispatchCalls++;
            lastHook = hb;
            if (nextDispatchFrameOut != 0 && lastFrameBuf != null) {
                lastFrameBuf.putInt(OFF_OUT_FLAGS, nextDispatchFrameOut);
            }
            return nextDispatchOut;
        }
        @Override public void onResize(long fa, int w, int h) { resizeW = w; resizeH = h; }
        @Override public int pollControl(long fa) { pollCalls++; return 0; }
        @Override public long directBufferAddress(ByteBuffer b) {
            for (Map.Entry<Long, ByteBuffer> e : bufs.entrySet()) {
                if (e.getValue() == b) {
                    return e.getKey().longValue();
                }
            }
            long a = nextAddr;
            nextAddr += Math.max(1024L, b.capacity() + 259L);
            bufs.put(Long.valueOf(a), b);
            return a;
        }
        @Override public int mmapClot(int slot, byte[] pathUtf8) {
            lastMmapSlot = slot;
            lastMmapPath = pathUtf8 != null ? new String(pathUtf8, StandardCharsets.UTF_8) : "";
            mmapLog.add(slot + "=" + lastMmapPath);
            if (failMmapSuffix != null && lastMmapPath.endsWith(failMmapSuffix)) {
                return -11;
            }
            return 4096;
        }
        @Override public int reloadMod(int slot, byte[] dllUtf8, byte[] shadowUtf8) {
            lastReloadSlot = slot;
            lastReloadDll = dllUtf8 != null ? new String(dllUtf8, StandardCharsets.UTF_8) : "";
            lastReloadShadow = shadowUtf8 != null ? new String(shadowUtf8, StandardCharsets.UTF_8) : "";
            if (setReloadHooksMask && lastFrameBuf != null) {
                lastFrameBuf.putLong(OFF_ACTIVE_HOOKS_MASK, nextReloadHooksMask);
            }
            return 0;
        }
        @Override public int setConfig(byte[] keyUtf8, byte[] valUtf8) {
            configCalls++;
            String k = keyUtf8 != null ? new String(keyUtf8, StandardCharsets.UTF_8) : "";
            String v = valUtf8 != null ? new String(valUtf8, StandardCharsets.UTF_8) : "";
            configs.put(k, v);
            configLog.add(k + "=" + v);
            return 0;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            byte[] d = queries.get(Long.valueOf((kind << 32) ^ arg));
            if (d == null) {
                return 0L;
            }
            if (outAddr == 0L && outCap == 0L) {
                return d.length;
            }
            ByteBuffer b = bufs.get(Long.valueOf(outAddr));
            ByteBuffer dup = b.duplicate();
            dup.position(0);
            dup.put(d, 0, Math.min(d.length, (int) outCap));
            return d.length;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
    }

    private static void testRuntimeAndRings(Path workDir, Path mcJar) {
        MockBackend mb = new MockBackend();
        Host17Runtime rt = Host17Runtime.forTesting(workDir, true, true, mb);
        check(rt.isBound(), "runtime bound");
        check((rt.frameAddr & 127L) == 0L && rt.frameAddr != 0L, "frameAddr 128B aligned");
        check((rt.eventRingAddr & 127L) == 0L && rt.eventRingAddr != 0L, "eventRingAddr 128B aligned");
        check((rt.cmdRingAddr & 127L) == 0L && rt.cmdRingAddr != 0L, "cmdRingAddr 128B aligned");
        check((rt.packetArenaAddr & 127L) == 0L && rt.packetArenaAddr != 0L, "packetArenaAddr 128B aligned");
        check(rt.frame.getInt(OFF_MAGIC) == MAGIC, "frame MAGIC");
        check(rt.frame.getInt(OFF_MC_VERSION_ID) == MC_1_7_10, "frame MC_1_7_10");
        check(mb.configs.containsKey("game_dir"), "game_dir set");

        check(rt.setConfig(null, "x") == -1 && rt.setConfig("", "x") == -1, "setConfig rejects null/empty key");
        check(rt.setConfig("k", null) == 0 && "".equals(mb.configs.get("k")), "setConfig null val passes empty");
        check(rt.mmapClot(-1, "x") == -1 && rt.mmapClot(16, "x") == -1, "mmapClot rejects bad slot");
        check(rt.mmapClot(0, "pack.clot") == 4096 && rt.hasClot(), "mmapClot ok");
        check(rt.reloadMod(0, "a.dll", "shadow") == 0 && "a.dll".equals(mb.lastReloadDll), "reloadMod ok");
        check(rt.reloadMod(-1, "a.dll", null) == -1 && rt.reloadMod(256, "a.dll", null) == -1, "reloadMod rejects bad slot");
        check(rt.reloadMod(1, null, null) == -1 && rt.reloadMod(1, "", null) == -1, "reloadMod rejects null/empty dll");
        mb.lastFrameBuf = rt.frame;
        mb.setReloadHooksMask = true;
        mb.nextReloadHooksMask = HOOK_BLOCK_INTERACT | HOOK_HUD_2D;
        check(rt.reloadMod(7, "b.dll", null) == 0 && mb.lastReloadSlot == 7 && "".equals(mb.lastReloadShadow),
            "reloadMod null shadow ok");
        check(MarrowBridge.activeHooksMask == (HOOK_BLOCK_INTERACT | HOOK_HUD_2D), "reloadMod syncs activeHooksMask");
        mb.setReloadHooksMask = false;
        rt.frame.putLong(OFF_ACTIVE_HOOKS_MASK, 0L);
        rt.syncHooksMask();
        check(rt.mmapClot(0, null) == -1 && rt.mmapClot(0, "") == -1, "mmapClot rejects null/empty path");
        char[] over = new char[4097];
        Arrays.fill(over, 'a');
        String overStr = new String(over);
        check(rt.mmapClot(0, overStr) == -1, "mmapClot rejects >4096B path");
        check(rt.setConfig(overStr, "v") == -1, "setConfig rejects >4096B key");
        check(rt.reloadMod(0, overStr, null) == -1 && rt.reloadMod(0, "a.dll", overStr) == -1,
            "reloadMod rejects >4096B path");
        check(rt.frame.getInt(HF_CLICKED_FACE) == -1, "HF_CLICKED_FACE defaults to -1");
        check((rt.frame.get(HF_TARGET_BLOCK_FACE) & 0xFF) == FACE_NONE, "HF_TARGET_BLOCK_FACE defaults to FACE_NONE");

        // Verify MarrowNative native methods match JNI bridge signatures.
        try {
            Method mMmap = MarrowNative.class.getDeclaredMethod("mmapClot", int.class, byte[].class);
            Method mReload = MarrowNative.class.getDeclaredMethod("reloadMod", int.class, byte[].class, byte[].class);
            Method mCfg = MarrowNative.class.getDeclaredMethod("setConfig", byte[].class, byte[].class);
            check(Modifier.isNative(mMmap.getModifiers()) && mMmap.getReturnType() == int.class, "MarrowNative.mmapClot sig");
            check(Modifier.isNative(mReload.getModifiers()) && mReload.getReturnType() == int.class, "MarrowNative.reloadMod sig");
            check(Modifier.isNative(mCfg.getModifiers()) && mCfg.getReturnType() == int.class, "MarrowNative.setConfig sig");
        } catch (NoSuchMethodException e) {
            check(false, "MarrowNative missing method: " + e);
        }

        mb.queries.put(Long.valueOf((QUERY_ASSET_BYTES << 32) ^ 77L), "hello17".getBytes(StandardCharsets.UTF_8));
        byte[] q = rt.queryBytes(QUERY_ASSET_BYTES, 77L);
        check(q != null && "hello17".equals(new String(q, StandardCharsets.UTF_8)), "queryBytes 2-step ok");
        check(rt.queryBytes(QUERY_CLOT_SECTION, 16L) == null, "queryBytes rejects bad section");

        check(rt.init(0L) && rt.isInitialized() && mb.lastGlLoader == 0L, "init(0) ok");
        rt.onResize(1280, 720);
        check(mb.resizeW == 1280 && mb.resizeH == 720, "onResize ok");

        // EventRing push & full
        for (int i = 0; i < EVENT_CAP; i++) {
            if (!rt.pushEvent(EV_KEY, 0, i, 1, 0)) {
                check(false, "eventRing failed early at " + i);
                return;
            }
        }
        check(!rt.pushEvent(EV_KEY, 0, 9999, 1, 0), "eventRing rejects when full");
        check(rt.eventRing.getLong(RING_WRITE_OFF) == EVENT_CAP, "eventRing write count");

        // CmdRing wrap & drain
        int tailOff = CMD_DATA_BYTES - 16;
        rt.cmdRing.putLong(RING_READ_OFF, tailOff);
        rt.cmdRing.putShort(RING_DATA_OFF + tailOff, (short) CMD_WRAP);
        rt.cmdRing.putShort(RING_DATA_OFF + tailOff + 2, (short) 0);
        rt.cmdRing.putInt(RING_DATA_OFF + tailOff + 4, 0);
        rt.cmdRing.putShort(RING_DATA_OFF, (short) CMD_CHAT);
        rt.cmdRing.putShort(RING_DATA_OFF + 2, (short) 0);
        rt.cmdRing.putInt(RING_DATA_OFF + 4, 2);
        rt.cmdRing.put(RING_DATA_OFF + 8, (byte) 'o');
        rt.cmdRing.put(RING_DATA_OFF + 9, (byte) 'k');
        rt.cmdRing.putLong(RING_WRITE_OFF, 16L);
        final String[] gotChat = { null };
        rt.drainCommands(new Host17Runtime.CmdHandler() {
            @Override public void accept(int op, int fl, byte[] p) {
                if (op == CMD_CHAT) {
                    gotChat[0] = new String(p, StandardCharsets.UTF_8);
                }
            }
        });
        check("ok".equals(gotChat[0]) && rt.cmdRing.getLong(RING_READ_OFF) == 16L, "cmdRing wrap + drain ok");

        // Corrupt CMD_WRAP (w >= r) drops cleanly to w
        rt.cmdRing.putLong(RING_READ_OFF, 16L);
        rt.cmdRing.putShort(RING_DATA_OFF + 16, (short) CMD_WRAP);
        rt.cmdRing.putShort(RING_DATA_OFF + 18, (short) 1);
        rt.cmdRing.putInt(RING_DATA_OFF + 20, 0);
        rt.cmdRing.putLong(RING_WRITE_OFF, 32L);
        final int[] corruptSeen = { 0 };
        rt.drainCommands(new Host17Runtime.CmdHandler() {
            @Override public void accept(int op, int fl, byte[] p) { corruptSeen[0]++; }
        });
        check(corruptSeen[0] == 0 && rt.cmdRing.getLong(RING_READ_OFF) == 32L, "corrupt CMD_WRAP ignored");

        // Stream real ascii.png from minecraft-1.7.10-client.jar if provided
        if (mcJar != null && Files.isRegularFile(mcJar)) {
            int sent1 = rt.streamMinecraftFonts(null, null, mcJar);
            check(sent1 == 2, "streamMinecraftFonts sent jar_path + ascii.png (got " + sent1 + ")");
            check(mcJar.toAbsolutePath().toString().equals(mb.configs.get("ui.mc_jar_path")), "ui.mc_jar_path exact");
            String hex = mb.configs.get("ui.mc_font_ascii_hex");
            check(hex != null && hex.length() == 2516 * 2 && hex.startsWith("89504e470d0a1a0a"), "ascii.png hex header + 2516 B");
            check(!mb.configs.containsKey("ui.mc_font_nonlatin_hex"), "absent nonlatin skipped cleanly");
            int sent2 = rt.streamMinecraftFonts(null, null, mcJar);
            check(sent2 == 0, "streamMinecraftFonts dedups unchanged reload");
        }

        rt.shutdown();
        check(!rt.isInitialized() && mb.shutdownCalls == 1, "shutdown ok");
    }

    private static void testSplitAndMountClots(Path workDir) throws Exception {
        String sep = File.pathSeparator;
        check(Host17Runtime.splitClotPaths(null).isEmpty(), "splitClotPaths null");
        check(Host17Runtime.splitClotPaths("").isEmpty(), "splitClotPaths empty");
        check(Host17Runtime.splitClotPaths("   \t  ").isEmpty(), "splitClotPaths blank");
        check(Host17Runtime.splitClotPaths(sep + sep + "  " + sep).isEmpty(), "splitClotPaths only separators");
        check(Collections.singletonList("pack.clot").equals(Host17Runtime.splitClotPaths("pack.clot")), "splitClotPaths single");
        check(Collections.singletonList("pack.clot").equals(Host17Runtime.splitClotPaths("  pack.clot  ")), "splitClotPaths trimmed");
        check(Arrays.asList("a", "b", "c").equals(Host17Runtime.splitClotPaths("a" + sep + "b" + sep + "c")),
            "splitClotPaths platform sep");
        check(Arrays.asList("a", "b").equals(
            Host17Runtime.splitClotPaths(sep + sep + "  " + sep + "a" + sep + sep + " b " + sep + "  " + sep)),
            "splitClotPaths skips empty segments");
        List<String> winExp = Arrays.asList("C:\\foo\\a.clot", "D:\\bar\\b.clot", "E:\\baz\\c.clot");
        String winList = "C:\\foo\\a.clot; D:\\bar\\b.clot ;;E:\\baz\\c.clot;";
        check(winExp.equals(Host17Runtime.splitClotPaths(winList, ";")), "splitClotPaths Windows drive letters");
        if (";".equals(sep)) {
            check(winExp.equals(Host17Runtime.splitClotPaths(winList)), "splitClotPaths Windows default sep");
        }
        List<String> posixExp = Arrays.asList("/opt/a.clot", "/opt/b.clot");
        String posixList = "/opt/a.clot:: /opt/b.clot :";
        check(posixExp.equals(Host17Runtime.splitClotPaths(posixList, ":")), "splitClotPaths POSIX sep");
        if (":".equals(sep)) {
            check(posixExp.equals(Host17Runtime.splitClotPaths(posixList)), "splitClotPaths POSIX default sep");
        }
        StringBuilder sb16 = new StringBuilder();
        StringBuilder sb20 = new StringBuilder();
        List<String> sixteen = new ArrayList<String>();
        for (int i = 0; i < 20; i++) {
            String p = "p" + i + ".clot";
            if (i > 0) {
                sb20.append(sep).append(sep);
            }
            sb20.append(p);
            if (i < 16) {
                sixteen.add(p);
                if (i > 0) {
                    sb16.append(sep);
                }
                sb16.append(p);
            }
        }
        check(sixteen.equals(Host17Runtime.splitClotPaths(sb16.toString())), "splitClotPaths exact 16");
        check(sixteen.equals(Host17Runtime.splitClotPaths(sep + sb20.toString() + sep)), "splitClotPaths caps >16 at 16");
        check(Host17Runtime.splitClotPaths("a;b", "").isEmpty() && Host17Runtime.splitClotPaths("a;b", null).isEmpty(),
            "splitClotPaths empty/null sep");

        // Multi-clot mountClots: skips missing/failed segments, retries failed slot, sets clot_path + clot_path.<n>.
        Path dir = Files.createDirectories(workDir.resolve("multiclot"));
        Path fa = dir.resolve("a.clot");
        Path fbad = dir.resolve("bad.clot");
        Path fc = dir.resolve("c.clot");
        Path fmiss = dir.resolve("missing.clot");
        Files.write(fa, new byte[] { 'a' });
        Files.write(fbad, new byte[] { 'x' });
        Files.write(fc, new byte[] { 'c' });

        MockBackend mb = new MockBackend();
        mb.failMmapSuffix = "bad.clot";
        Host17Runtime rt = Host17Runtime.forTesting(dir, false, false, mb);
        mb.configLog.clear();
        mb.mmapLog.clear();
        PrintStream prevErr = System.err;
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int mounted;
        try {
            System.setErr(new PrintStream(errBuf));
            mounted = rt.mountClots(fa + sep + fmiss + sep + sep + fbad + sep + fc);
        } finally {
            System.setErr(prevErr);
        }
        check(mounted == 2 && rt.mountedClotCount() == 2, "mountClots mounted 2 of 4 segments");
        check(rt.hasClot(), "mountClots sets clotLoaded");
        check(rt.frame.getLong(OFF_CLOT_MMAP_US) >= 1L, "mountClots records OFF_CLOT_MMAP_US");
        check(Arrays.asList("0=" + fa.toAbsolutePath(), "1=" + fbad.toAbsolutePath(), "1=" + fc.toAbsolutePath())
            .equals(mb.mmapLog), "mountClots slot sequence and retry on failed slot");
        check(Arrays.asList("clot_path=" + fa.toAbsolutePath(), "clot_path.1=" + fc.toAbsolutePath())
            .equals(mb.configLog), "mountClots setConfig keys for mounted slots only");
        String errText = new String(errBuf.toByteArray(), StandardCharsets.UTF_8);
        check(errText.contains("missing.clot") && errText.contains("bad.clot"), "mountClots warns on missing/failed");

        // All failing keeps clotLoaded false and OFF_CLOT_MMAP_US untouched.
        mb.configLog.clear();
        mb.mmapLog.clear();
        rt.setClotLoadedForTest(false);
        rt.frame.putLong(OFF_CLOT_MMAP_US, 0L);
        try {
            System.setErr(new PrintStream(new ByteArrayOutputStream()));
            mounted = rt.mountClots(fbad.toString());
        } finally {
            System.setErr(prevErr);
        }
        check(mounted == 0 && !rt.hasClot() && rt.mountedClotCount() == 0
            && rt.frame.getLong(OFF_CLOT_MMAP_US) == 0L && mb.configLog.isEmpty(),
            "mountClots all-fail leaves clotLoaded false");

        // Explicit separator-only skips default pack.clot; null/blank falls back to pack.clot.
        Path fdef = dir.resolve("pack.clot");
        Files.write(fdef, new byte[] { 'd' });
        check(rt.mountClots(sep + sep) == 0 && !rt.hasClot(), "separator-only skips default fallback");
        mb.configLog.clear();
        check(rt.mountClots(null) == 1 && rt.hasClot()
            && ("clot_path=" + fdef.toAbsolutePath()).equals(mb.configLog.get(0)),
            "null fallback mounts gameDir/pack.clot");

        // 18 existing files cap at 16 slots (0..15).
        StringBuilder sb18 = new StringBuilder();
        for (int i = 0; i < 18; i++) {
            Path fp = dir.resolve("slot" + i + ".clot");
            Files.write(fp, new byte[] { (byte) i });
            if (i > 0) {
                sb18.append(sep);
            }
            sb18.append(fp.toString());
        }
        mb.configLog.clear();
        mb.mmapLog.clear();
        rt.setClotLoadedForTest(false);
        check(rt.mountClots(sb18.toString()) == 16 && rt.mountedClotCount() == 16, "mountClots caps 18 files at 16");
        check(mb.configLog.size() == 16 && mb.configLog.get(15).startsWith("clot_path.15=")
            && mb.mmapLog.get(15).startsWith("15="), "last mounted slot is 15");

        // Constructor mounts multi-clot before block/item registration.
        Path bootDir = Files.createDirectories(workDir.resolve("multiclot-boot"));
        Path ba = bootDir.resolve("laserio.clot");
        Path bb = bootDir.resolve("enderio.clot");
        Files.write(ba, new byte[] { 1 });
        Files.write(bb, new byte[] { 2 });
        MockBackend bmb = new MockBackend();
        Host17Runtime brt = Host17Runtime.forTesting(bootDir, ba + sep + bb, false, false, bmb);
        check(brt.hasClot() && brt.mountedClotCount() == 2 && bmb.mmapLog.size() == 2,
            "constructor mounts multi-clot eagerly before registration");

        // Unbound runtime rejects mountClots / mmapClot / setConfig / reloadMod.
        Path emptyDir = Files.createDirectories(workDir.resolve("unbound"));
        Host17Runtime unbound = new Host17Runtime(emptyDir, emptyDir, null, null, false, false, new MockBackend(), false);
        check(!unbound.isBound() && unbound.mountClots(fa.toString()) == 0
            && unbound.mmapClot(0, fa.toString()) == -1
            && unbound.setConfig("k", "v") == -1
            && unbound.reloadMod(0, "a.dll", null) == -1,
            "unbound runtime is a no-op");
    }

    private static void testVirtualPack17() {
        final Map<Long, byte[]> assets = new HashMap<Long, byte[]>();
        assets.put(Long.valueOf(xxh64("assets/ember/textures/blocks/kiln.png")), new byte[] { 1, 2, 3 });
        assets.put(Long.valueOf(xxh64("assets/ember/lang/en_us.json")),
            "{\"block.ember.kiln\":\"Kiln\",\"item.ember.ingot\":\"Ember Ingot\",\"itemGroup.ember\":\"Ember\",\"effect.ember.warm\":\"Warmth\"}"
                .getBytes(StandardCharsets.UTF_8));
        assets.put(Long.valueOf(xxh64("assets/raw/lang/en_US.lang")),
            "tile.raw.ore.name=Raw Ore\n".getBytes(StandardCharsets.UTF_8));
        final byte[] listRaw = ("assets/ember/textures/blocks/kiln.png\0assets/ember/lang/en_us.json\0"
            + "assets/raw/lang/en_US.lang\0data/ember/recipes/x.json\0assets/../evil/a.png")
            .getBytes(StandardCharsets.UTF_8);

        VirtualPack17 vp = new VirtualPack17(
            new VirtualPack17.AssetLookup() { @Override public byte[] get(long h) { return assets.get(Long.valueOf(h)); } },
            new VirtualPack17.ListLookup() { @Override public byte[] list() { return listRaw; } },
            null);

        Set<String> doms = vp.getResourceDomains();
        check(doms.contains("ember") && doms.contains("raw") && !doms.contains(".."), "domains filtered");
        check(vp.resourceExists("ember", "textures/blocks/kiln.png"), "asset exists");
        check(vp.getResourceBytes("ember", "../secret.txt") == null, "traversal .. blocked");
        check(vp.getResourceBytes("ember", "a\\b.png") == null, "backslash blocked");
        check(vp.getResourceBytes("ember", "/abs.png") == null, "leading slash blocked");
        check(vp.getResourceBytes("bad:ns", "a.png") == null, "colon in ns blocked");
        check(new String(vp.getPackMcmeta(), StandardCharsets.UTF_8).contains("\"pack_format\":1"), "pack_format 1");

        byte[] lang = vp.getResourceBytes("ember", "lang/en_US.lang");
        String ls = lang != null ? new String(lang, StandardCharsets.UTF_8) : "";
        check(ls.contains("tile.ember.kiln.name=Kiln\n"), "json->lang block key");
        check(ls.contains("item.ember.ingot.name=Ember Ingot\n"), "json->lang item key");
        check(ls.contains("itemGroup.ember=Ember\n"), "json->lang itemGroup");
        check(ls.contains("potion.ember.warm=Warmth\n"), "json->lang effect key");
        byte[] directLang = vp.getResourceBytes("raw", "lang/en_US.lang");
        check(directLang != null && "tile.raw.ore.name=Raw Ore\n".equals(new String(directLang, StandardCharsets.UTF_8)),
            "direct .lang passthrough");

        // 1.7.10 plural textures/items/ & textures/blocks/ fallback to 1.13+ singular item/ & block/.
        byte[] modernItem = new byte[] { 9, 8, 7 };
        byte[] modernBlock = new byte[] { 6, 5, 4 };
        byte[] modernMeta = "{\"animation\":{}}".getBytes(StandardCharsets.UTF_8);
        byte[] colonItem = new byte[] { 3, 3, 3 };
        byte[] legacyOverride = new byte[] { 1, 1, 1 };
        byte[] modernShadowed = new byte[] { 2, 2, 2 };
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/item/laser_wrench.png")), modernItem);
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/item/cards/card_item.png")), modernItem);
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/block/laser_node.png")), modernBlock);
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/block/laser_node.png.mcmeta")), modernMeta);
        assets.put(Long.valueOf(xxh64("laserio:textures/item/colon_card.png")), colonItem);
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/items/override.png")), legacyOverride);
        assets.put(Long.valueOf(xxh64("assets/laserio/textures/item/override.png")), modernShadowed);

        check(vp.resourceExists("laserio", "textures/items/laser_wrench.png"), "items/ -> item/ exists");
        check(Arrays.equals(modernItem, vp.getResourceBytes("laserio", "textures/items/laser_wrench.png")),
            "items/ -> item/ bytes");
        check(Arrays.equals(modernItem, vp.getResourceBytes("laserio", "textures/items/cards/card_item.png")),
            "nested items/ -> item/ bytes");
        check(vp.resourceExists("laserio", "textures/blocks/laser_node.png"), "blocks/ -> block/ exists");
        check(Arrays.equals(modernBlock, vp.getResourceBytes("laserio", "textures/blocks/laser_node.png")),
            "blocks/ -> block/ bytes");
        check(Arrays.equals(modernMeta, vp.getResourceBytes("laserio", "textures/blocks/laser_node.png.mcmeta")),
            "blocks/ -> block/ .mcmeta fallback");
        check(Arrays.equals(colonItem, vp.getResourceBytes("laserio", "textures/items/colon_card.png")),
            "items/ -> colon-form item/ fallback");
        check(Arrays.equals(legacyOverride, vp.getResourceBytes("laserio", "textures/items/override.png")),
            "direct items/ takes precedence over item/");
        check(vp.getResourceBytes("laserio", "textures/items/../item/laser_wrench.png") == null,
            "traversal blocked before texture fallback");
        check(VirtualPack17.mapLegacyTexturePath("textures/items/x.png").equals("textures/item/x.png"),
            "mapLegacyTexturePath items");
        check(VirtualPack17.mapLegacyTexturePath("textures/blocks/x.png").equals("textures/block/x.png"),
            "mapLegacyTexturePath blocks");
        check(VirtualPack17.mapLegacyTexturePath("textures/items_extra/x.png") == null
            && VirtualPack17.mapLegacyTexturePath("textures/entity/x.png") == null
            && VirtualPack17.mapLegacyTexturePath("textures/items/") == null
            && VirtualPack17.mapLegacyTexturePath(null) == null,
            "mapLegacyTexturePath ignores unrelated paths");
    }

    private static void testContentBridge17() throws Exception {
        // ID allocation skips 0..175, 256..422, 2256..2267 for blocks.
        check(ContentBridge17.allocateBlockId(null, null) == 176, "first block id 176");
        ContentBridge17.IdOccupancy upTo255 = new ContentBridge17.IdOccupancy() {
            @Override public boolean isUsed(int id) { return id <= 255; }
        };
        check(ContentBridge17.allocateBlockId(upTo255, null) == 423, "skips vanilla items 256..422");
        ContentBridge17.IdOccupancy upTo2255 = new ContentBridge17.IdOccupancy() {
            @Override public boolean isUsed(int id) { return id <= 2255; }
        };
        check(ContentBridge17.allocateBlockId(upTo2255, null) == 2268, "skips vanilla records 2256..2267");
        check(ContentBridge17.allocateItemId(null) == 4096, "first item id 4096");

        // Build minimal valid MCNT v1 blob with 1 block + 1 item.
        byte[] pool = "ember:kilnember:ingot".getBytes(StandardCharsets.UTF_8);
        int poolOff = 320;
        int blkOff = poolOff + pool.length;
        int itmOff = blkOff + 48;
        int total = itmOff + 88;
        ByteBuffer bb = ByteBuffer.allocate(total).order(ORDER);
        bb.putInt(0, ContentBridge17.MCNT_MAGIC);
        bb.putInt(4, 1);
        bb.putInt(8, 0);
        bb.putInt(12, 16);
        bb.putLong(16, total);
        bb.putInt(24, poolOff);
        bb.putInt(28, pool.length);
        for (int t = 0; t < 16; t++) {
            int base = 64 + t * 16;
            if (t == 0) { bb.putInt(base, blkOff); bb.putInt(base + 4, 1); }
            else if (t == 1) { bb.putInt(base, itmOff); bb.putInt(base + 4, 1); }
            bb.putInt(base + 8, ContentBridge17.EXPECTED_STRIDES[t]);
        }
        bb.position(poolOff);
        bb.put(pool);
        bb.putLong(blkOff, xxh64("ember:kiln"));
        bb.putInt(blkOff + 8, 0); bb.putInt(blkOff + 12, 10);
        bb.putFloat(blkOff + 16, 3.5f); bb.putFloat(blkOff + 20, 12f);
        bb.put(blkOff + 24, (byte) 13);
        bb.putInt(blkOff + 32, ContentBridge17.BLK_OPAQUE);
        bb.putLong(itmOff, xxh64("ember:ingot"));
        bb.putInt(itmOff + 8, 10); bb.putInt(itmOff + 12, 11);
        bb.putShort(itmOff + 16, (short) 64);
        bb.putInt(itmOff + 60, ContentBridge17.ITEM_GLINT);

        ContentBridge17.ContentPack pack = ContentBridge17.parseMcnt(bb.array());
        check(pack.blocks.length == 1 && "ember:kiln".equals(pack.blocks[0].id) && pack.blocks[0].lightLevel == 13, "MCNT block");
        check(pack.items.length == 1 && "ember:ingot".equals(pack.items[0].id) && pack.items[0].maxStack == 64, "MCNT item");

        // Command handling + server queue
        ContentBridge17 cb = new ContentBridge17(null);
        ByteBuffer setBlk = ByteBuffer.allocate(16 + 5).order(ORDER);
        setBlk.putInt(10).putInt(64).putInt(-5).putInt(1).put("stone".getBytes(StandardCharsets.UTF_8));
        cb.handleCommand(CMD_SET_BLOCK, 0, setBlk.array(), null, null);
        cb.handleCommand(CMD_EXEC, 0, "/time set day".getBytes(StandardCharsets.UTF_8), null, null);
        ByteBuffer tp = ByteBuffer.allocate(36).order(ORDER);
        tp.putDouble(1.5).putDouble(70.0).putDouble(-2.5).putInt(-1).putFloat(90f).putFloat(15f);
        cb.handleCommand(CMD_TELEPORT, 0, tp.array(), null, null);
        cb.handleCommand(CMD_SELECT_HOTBAR, 0, ByteBuffer.allocate(4).order(ORDER).putInt(4).array(), null, null);
        cb.handleCommand(CMD_SELECT_HOTBAR, 0, ByteBuffer.allocate(4).order(ORDER).putInt(99).array(), null, null);
        cb.handleCommand(CMD_OPEN_SCREEN, 1, new byte[] { 0, 0, 3, 0 }, null, null);
        check(cb.lastBlockX == 10 && cb.lastBlockY == 64 && cb.lastBlockZ == -5 && "stone".equals(cb.lastBlockName), "CMD_SET_BLOCK");
        check("time set day".equals(cb.lastExecCmd), "CMD_EXEC strips slash");
        check(cb.lastTpX == 1.5 && cb.lastTpDim == -1, "CMD_TELEPORT");
        check(cb.lastHotbarSlot == 4, "CMD_SELECT_HOTBAR ignores 99");
        check(cb.activeScreenId == 3, "CMD_OPEN_SCREEN");
        check(cb.pendingServerTasks() == 3, "3 server tasks queued");
        check(cb.drainServerTasks(null) == 3 && cb.pendingServerTasks() == 0, "server tasks drained");
    }

    public static final class FakeStack {
        public final int b;
        private final Object item;
        public FakeStack(Object item, int count) { this.item = item; this.b = count; }
        public Object b() { return item; }
    }

    public static final class FakeInv {
        public int c;
        public FakeStack held;
        public FakeStack h() { return held; }
    }

    public static final class FakePlayer {
        public final int id;
        public boolean sneaking;
        public final FakeInv bm = new FakeInv();
        public FakePlayer(int id) { this.id = id; }
        public int y() { return id; }
        public boolean an() { return sneaking; }
    }

    public static final class FakeProv {
        public final int i;
        public FakeProv(int dim) { this.i = dim; }
    }

    public static final class FakeProxyBlock {
        public final int marrowDefId;
        public FakeProxyBlock(int defId) { this.marrowDefId = defId; }
    }

    public static final class FakeWorld {
        public final FakeProv t;
        public Object block;
        public FakeWorld(int dim, Object block) { this.t = new FakeProv(dim); this.block = block; }
        public Object a(int x, int y, int z) { return block; }
    }

    private static void testAdapter17(Path workDir) {
        MockBackend mb = new MockBackend();
        Host17Runtime rt = Host17Runtime.forTesting(workDir, false, true, mb);
        rt.init(0L);
        Adapter17 ad = new Adapter17(rt);

        check(Adapter17.lwjgl2ToGlfw(0x11) == 87, "DIK_W -> GLFW_W");
        check(Adapter17.lwjgl2ToGlfw(0x1E) == 65, "DIK_A -> GLFW_A");
        check(Adapter17.lwjgl2ToGlfw(0x1F) == 83, "DIK_S -> GLFW_S");
        check(Adapter17.lwjgl2ToGlfw(0x20) == 68, "DIK_D -> GLFW_D");
        check(Adapter17.lwjgl2ToGlfw(0x30) == 66, "DIK_B -> GLFW_B");
        check(Adapter17.lwjgl2ToGlfw(0x39) == 32, "DIK_SPACE -> GLFW_SPACE");
        check(Adapter17.lwjgl2ToGlfw(0x01) == 256, "DIK_ESCAPE -> GLFW_ESCAPE");
        check(Adapter17.lwjgl2ToGlfw(0x2A) == 340, "DIK_LSHIFT -> GLFW_LSHIFT");
        check(Adapter17.lwjgl2ToGlfw(0x1D) == 341, "DIK_LCTRL -> GLFW_LCTRL");
        check(Adapter17.lwjgl2ToGlfw(0x02) == 49 && Adapter17.lwjgl2ToGlfw(0x0A) == 57, "DIK 1..9");

        // Fog override & OUT_QUIT propagation
        rt.frame.putInt(HF_OUT_FOG_RGBA, 0x11223380);
        ad.applyOut(OUT_QUIT);
        check(MarrowBridge.fogOverrideRgba == 0x11223380, "fogOverrideRgba synced");
        check(ad.quitRequested, "OUT_QUIT observed");
        MarrowBridge.fogOverrideRgba = 0;

        // Command exec status scratch
        ad.onCommandExec(null, "tp 0 64 0", MC_1_7_10);
        check(rt.frame.getInt(OFF_STATUS_LEN) == 9, "onCommandExec writes OFF_STATUS_LEN");

        // 4x4 matrix inversion
        float[] m = {
            2, 0, 0, 0,
            0, 3, 0, 0,
            0, 0, 4, 0,
            5, -6, 7, 1
        };
        float[] inv = new float[16];
        check(Adapter17.invert4x4(m, inv), "invert4x4 invertible");
        check(Math.abs(inv[0] - 0.5f) < 1e-5f && Math.abs(inv[5] - 1f / 3f) < 1e-5f
            && Math.abs(inv[12] - (-2.5f)) < 1e-5f && Math.abs(inv[13] - 2f) < 1e-5f, "invert4x4 values");
        check(!Adapter17.invert4x4(new float[16], inv), "invert4x4 rejects singular");

        // Block interact: held-item hash, count, clicked face, sneak flag, defId, and OUT_CANCEL_INTERACT.
        mb.lastFrameBuf = rt.frame;
        final Object wrenchItem = new Object();
        final Object stickItem = new Object();
        ad.setItemIdLookupForTest(new Adapter17.ItemIdLookup() {
            @Override public String idOf(Object item) {
                if (item == wrenchItem) { return "laserio:laser_wrench"; }
                if (item == stickItem) { return "stick"; }
                return null;
            }
        });
        FakePlayer fp = new FakePlayer(42);
        fp.sneaking = true;
        fp.bm.c = 3;
        fp.bm.held = new FakeStack(wrenchItem, 1);
        FakeWorld fw = new FakeWorld(-1, new FakeProxyBlock(17));

        rt.frame.putLong(OFF_ACTIVE_HOOKS_MASK, HOOK_BLOCK_INTERACT);
        rt.syncHooksMask();
        mb.nextDispatchOut = OUT_CANCEL_INTERACT;
        mb.nextDispatchFrameOut = 0;
        long evIdxBefore = rt.eventRing.getLong(RING_WRITE_OFF);
        int rc = ad.onBlockInteract(fp, fw, new FakeStack(wrenchItem, 2), 10, 65, -7, 4);
        check(rc == OUT_CANCEL_INTERACT && ad.lastInteractCancelled, "onBlockInteract returns OUT_CANCEL_INTERACT");
        check(Adapter17.isInteractCancelled(rc) && MarrowBridge17.isInteractCancelled(rc), "isInteractCancelled true");
        check(rt.frame.getLong(HF_HELD_ITEM_HASH) == xxh64("laserio:laser_wrench"), "HF_HELD_ITEM_HASH forwarded");
        check(rt.frame.getInt(HF_HELD_ITEM_COUNT) == 2 && ad.lastHeldItemCount == 2, "HF_HELD_ITEM_COUNT forwarded");
        check(rt.frame.getInt(HF_HELD_SLOT_FLAGS) == 3, "HF_HELD_SLOT_FLAGS forwarded");
        check(rt.frame.getInt(HF_CLICKED_FACE) == 4 && ad.lastClickedFace == 4, "HF_CLICKED_FACE forwarded");
        check((rt.frame.get(HF_TARGET_BLOCK_FACE) & 0xFF) == 4, "HF_TARGET_BLOCK_FACE forwarded");
        check(rt.frame.getInt(HF_INTERACT_FLAGS) == INTERACT_FLAG_SNEAKING && ad.lastInteractFlags == 1,
            "HF_INTERACT_FLAGS sneak bit set");
        check(rt.eventRing.getLong(RING_WRITE_OFF) == evIdxBefore + 1L, "EV_BLOCK_INTERACT pushed");
        int evOff = RING_DATA_OFF + (int) (evIdxBefore % EVENT_CAP) * EVENT_STRIDE;
        check((rt.eventRing.getShort(evOff) & 0xFFFF) == EV_BLOCK_INTERACT, "event kind EV_BLOCK_INTERACT");
        int mods = rt.eventRing.getShort(evOff + 2) & 0xFFFF;
        check((mods & 0xFF) == 42 && ((mods >>> 8) & 7) == 4 && ((mods >>> 12) & 1) == 1 && ((mods >>> 13) & 7) == 7,
            "event mods packs pid/face/sneak/dim");
        long evPos = (rt.eventRing.getInt(evOff + 4) & 0xFFFFFFFFL)
            | ((rt.eventRing.getInt(evOff + 8) & 0xFFFFFFFFL) << 32);
        check(unpackX(evPos) == 10 && unpackY(evPos) == 65 && unpackZ(evPos) == -7, "event pos unpacked");
        check(rt.eventRing.getInt(evOff + 12) == 17, "event defId read from proxy block");

        // Bare ID normalized to minecraft:, reads held stack from player.bm.h() when onBlockUse called, OUT_CANCEL_INTERACT via frame.
        fp.sneaking = false;
        fp.bm.c = 0;
        fp.bm.held = new FakeStack(stickItem, 16);
        mb.nextDispatchOut = 0;
        mb.nextDispatchFrameOut = OUT_CANCEL_INTERACT;
        int rcUse = ad.onBlockUse(9, null, new FakeWorld(0, null), new int[] { 1, 2, 3 }, fp, Integer.valueOf(5), MC_1_7_10);
        check((rcUse & OUT_CANCEL_INTERACT) != 0 && ad.lastInteractCancelled, "OUT_CANCEL_INTERACT read from OFF_OUT_FLAGS");
        check((rt.frame.getInt(OFF_OUT_FLAGS) & OUT_CANCEL_INTERACT) == 0, "OFF_OUT_FLAGS OUT_CANCEL_INTERACT cleared");
        check(rt.frame.getLong(HF_HELD_ITEM_HASH) == xxh64("minecraft:stick"), "bare item id normalized");
        check(rt.frame.getInt(HF_HELD_ITEM_COUNT) == 16 && rt.frame.getInt(HF_CLICKED_FACE) == 5, "onBlockUse count/face");
        check(rt.frame.getInt(HF_INTERACT_FLAGS) == 0, "sneak bit cleared");

        // OUT_CANCEL_EVENT cancels; non-cancel flag does not; stale OFF_OUT_FLAGS cleared; empty hand & invalid face reset fields.
        mb.nextDispatchFrameOut = 0;
        mb.nextDispatchOut = OUT_CANCEL_EVENT;
        check(Adapter17.isInteractCancelled(ad.onBlockInteract(null, null, null, 0, 0, 0, 99)), "OUT_CANCEL_EVENT cancels");
        check(rt.frame.getLong(HF_HELD_ITEM_HASH) == 0L && rt.frame.getInt(HF_HELD_ITEM_COUNT) == 0, "empty hand resets hash/count");
        check(rt.frame.getInt(HF_CLICKED_FACE) == -1 && (rt.frame.get(HF_TARGET_BLOCK_FACE) & 0xFF) == FACE_NONE,
            "invalid face writes -1 / FACE_NONE");

        rt.frame.putInt(OFF_OUT_FLAGS, OUT_CANCEL_INTERACT); // stale bit must be cleared before dispatch
        mb.nextDispatchOut = OUT_DIRTY_CHUNKS;
        int rcPass = ad.onBlockInteract(null, null, new FakeStack(wrenchItem, 0), 0, 0, 0, -1);
        check(!Adapter17.isInteractCancelled(rcPass) && !ad.lastInteractCancelled, "non-cancel flag does not cancel");
        check(rt.frame.getLong(HF_HELD_ITEM_HASH) == 0L && rt.frame.getInt(HF_HELD_ITEM_COUNT) == 0, "zero-count stack resets");

        // MarrowBridge17.onBlockInteract gate and boolean conversion.
        MarrowBridge17.Hooks17 prevHooks = MarrowBridge17.hooks;
        try {
            MarrowBridge17.hooks = ad;
            mb.nextDispatchOut = OUT_CANCEL_INTERACT;
            MarrowBridge.activeHooksMask = 0L;
            check(!MarrowBridge17.onBlockInteract(fp, fw, null, 1, 2, 3, 1), "MarrowBridge17 gated when mask 0");
            MarrowBridge.activeHooksMask = HOOK_BLOCK_INTERACT;
            check(MarrowBridge17.onBlockInteract(fp, fw, null, 1, 2, 3, 1), "MarrowBridge17 returns true on OUT_CANCEL_INTERACT");
            mb.nextDispatchOut = 0;
            check(!MarrowBridge17.onBlockInteract(fp, fw, null, 1, 2, 3, 1), "MarrowBridge17 returns false on 0");
        } finally {
            MarrowBridge17.hooks = prevHooks;
            MarrowBridge.activeHooksMask = 0L;
            mb.nextDispatchOut = 0;
            mb.nextDispatchFrameOut = 0;
        }

        // Lifecycle
        rt.frame.putLong(OFF_ACTIVE_HOOKS_MASK, HOOK_FRAME_BEGIN | HOOK_FRAME_END);
        ad.onFrameBegin(null);
        ad.onFrameEnd(null);
        check(rt.frame.getLong(OFF_FRAME_INDEX) == 1L, "frame index incremented");
        check(mb.pollCalls == 0, "pollControl deferred from onFrameBegin to HOOK_HUD_2D");
        rt.shutdown();
    }
}
