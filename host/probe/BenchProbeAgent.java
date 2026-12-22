package com.marrow.probe;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.CodeSource;
import java.util.*;
import java.util.jar.JarFile;

/** Neutral, read-only frame-timer javaagent matching tests/bench/bench_ab.ts (Java 8, 21, 25). */
public final class BenchProbeAgent {
    private static final String HOOK_BIN = "com.marrow.probe.BenchProbeAgent$Hook", HOOK_INT = "com/marrow/probe/BenchProbeAgent$Hook";
    private static Class<?> hookClass;
    private static Method mSetSwap, mSetMc;
    private BenchProbeAgent() {}

    public static void premain(String args, Instrumentation inst) {
        try {
            CodeSource cs = BenchProbeAgent.class.getProtectionDomain().getCodeSource();
            if (cs != null && cs.getLocation() != null) {
                File jar = new File(cs.getLocation().toURI());
                if (jar.isFile()) inst.appendToBootstrapClassLoaderSearch(new JarFile(jar));
            }
            hookClass = Class.forName(HOOK_BIN, true, null);
            hookClass.getMethod("init").invoke(null);
            mSetSwap = hookClass.getMethod("setSwapLoader", ClassLoader.class);
            mSetMc = hookClass.getMethod("setMc", String.class, ClassLoader.class);
            inst.addTransformer((ClassFileTransformer) Proxy.newProxyInstance(
                BenchProbeAgent.class.getClassLoader(), new Class<?>[] { ClassFileTransformer.class },
                (p, m, a) -> "transform".equals(m.getName())
                    ? (a.length == 6 ? onTransform(inst, a[0], (ClassLoader) a[1], (String) a[2], (byte[]) a[5])
                                     : onTransform(inst, null, (ClassLoader) a[0], (String) a[1], (byte[]) a[4]))
                    : "equals".equals(m.getName()) ? Boolean.valueOf(p == a[0])
                    : "hashCode".equals(m.getName()) ? Integer.valueOf(System.identityHashCode(p)) : "BenchProbe"), false);
        } catch (Throwable t) { System.err.println("[BenchProbe] premain failed: " + t); }
    }
    public static void agentmain(String args, Instrumentation inst) { premain(args, inst); }

    public static byte[] transformClass(String name, byte[] buf) {
        if ("org/lwjgl/glfw/GLFW".equals(name)) return patchStatic(buf, "glfwSwapBuffers", "(J)V", "onGlfw");
        if ("org/lwjgl/sdl/SDLVideo".equals(name)) return patchStatic(buf, "SDL_GL_SwapWindow", "(J)Z", "onSdl");
        return "org/lwjgl/opengl/Display".equals(name) ? patchStatic(buf, "swapBuffers", "()V", "onDisplay") : null;
    }
    private static byte[] onTransform(Instrumentation inst, Object mod, ClassLoader cl, String name, byte[] buf) {
        if (name == null || buf == null) return null;
        boolean namedMc = "net/minecraft/client/Minecraft".equals(name);
        if (namedMc || "fgo".equals(name) || "bao".equals(name)) { openModule(inst, mod, hookClass, namedMc); call(mSetMc, name.replace('/', '.'), cl); return null; }
        byte[] out = transformClass(name, buf);
        if (out != null) { openModule(inst, mod, hookClass, false); call(mSetSwap, cl); }
        return out;
    }
    private static void call(Method m, Object... a) { try { if (m != null) m.invoke(null, a); } catch (Throwable ignored) {} }
    private static void openModule(Instrumentation inst, Object mod, Class<?> target, boolean openMc) {
        if (inst == null || mod == null || target == null) return;
        try {
            if (!((Boolean) mod.getClass().getMethod("isNamed").invoke(mod)).booleanValue()) return;
            Set<?> reads = Collections.singleton(Class.class.getMethod("getModule").invoke(target));
            Map<?, ?> empty = Collections.emptyMap(), opens = openMc ? Collections.singletonMap("net.minecraft.client", reads) : empty;
            Instrumentation.class.getMethod("redefineModule", mod.getClass(), Set.class, Map.class, Map.class, Set.class, Map.class)
                .invoke(inst, mod, reads, empty, opens, Collections.emptySet(), empty);
        } catch (Throwable ignored) {}
    }

    /** Renames a static method to $$probe$<name> and adds a branchless wrapper calling Hook.<hook>. */
    public static byte[] patchStatic(byte[] b, String name, String desc, String hook) {
        boolean isJZ = "(J)Z".equals(desc), hasLong = "(J)V".equals(desc) || isJZ;
        if (b == null || b.length < 24 || (!hasLong && !"()V".equals(desc)) || i4(b, 0) != 0xCAFEBABE) return null;
        try {
            int cpCount = u2(b, 8), p = 10, ni = 0, di = 0, ci = 0, ei = 0;
            String renamed = "$$probe$" + name;
            for (int i = 1; i < cpCount; i++) {
                int tag = b[p++] & 0xFF;
                if (tag == 1) {
                    int len = u2(b, p); p += 2;
                    if (len <= 64) {
                        String s = new String(b, p, len, StandardCharsets.ISO_8859_1);
                        if (renamed.equals(s)) return null;
                        if (ni == 0 && name.equals(s)) ni = i; else if (di == 0 && desc.equals(s)) di = i;
                        else if (ci == 0 && "Code".equals(s)) ci = i; else if (ei == 0 && "Exceptions".equals(s)) ei = i;
                    }
                    p += len;
                } else if (tag == 5 || tag == 6) { p += 8; i++; }
                else if (tag == 3 || tag == 4 || (tag >= 9 && tag <= 12) || tag == 17 || tag == 18) p += 4;
                else if (tag == 7 || tag == 8 || tag == 16 || tag == 19 || tag == 20) p += 2;
                else if (tag == 15) p += 3; else return null;
            }
            if (ni == 0 || di == 0 || ci == 0 || cpCount + 9 >= 0xFFFF || (u2(b, p) & 0x0200) != 0) return null;
            int cpEnd = p, thisCls = u2(b, p + 2); p += 6; p += u2(b, p) * 2 + 2;
            int fc = u2(b, p); p += 2; for (int i = 0; i < fc; i++) p = skipMember(b, p);
            int mcPos = p, mCount = u2(b, p), mStart = p + 2, ts = -1, te = -1, ta = 0, tac = 0; p = mStart;
            for (int i = 0; i < mCount; i++) {
                int ms = p, ma = u2(b, p), mn = u2(b, p + 2), md = u2(b, p + 4), ac = u2(b, p + 6); p = skipMember(b, p);
                if (mn == ni && md == di && (ma & 0x0508) == 0x0008) { ts = ms; te = p; ta = ma; tac = ac; break; }
            }
            if (ts < 0) return null;
            int base = cpCount, oRef = base + 2, hRef = base + 8, oAc = 0, wAc = 0, ap = ts + 8;
            byte[] code = hasLong
                ? new byte[] { 0x1e, (byte) 0xb8, (byte) (oRef >>> 8), (byte) oRef, 0x1e, (byte) 0xb8, (byte) (hRef >>> 8), (byte) hRef, (byte) (isJZ ? 0xac : 0xb1) }
                : new byte[] { (byte) 0xb8, (byte) (oRef >>> 8), (byte) oRef, (byte) 0xb8, (byte) (hRef >>> 8), (byte) hRef, (byte) 0xb1 };
            ByteArrayOutputStream oA = new ByteArrayOutputStream(), wA = new ByteArrayOutputStream(), out = new ByteArrayOutputStream(b.length + 256);
            for (int i = 0; i < tac; i++, ap += 6 + i4(b, ap + 2)) {
                int an = u2(b, ap), al = 6 + i4(b, ap + 2);
                if (an == ci || an == ei) { oA.write(b, ap, al); oAc++; }
                if (an != ci) { wA.write(b, ap, al); wAc++; }
            }
            DataOutputStream d = new DataOutputStream(out);
            d.write(b, 0, 8); d.writeShort(cpCount + 9); d.write(b, 10, cpEnd - 10);
            d.writeByte(1); d.writeUTF(renamed); d.writeByte(12); d.writeShort(base); d.writeShort(di); d.writeByte(10); d.writeShort(thisCls); d.writeShort(base + 1);
            d.writeByte(1); d.writeUTF(HOOK_INT); d.writeByte(7); d.writeShort(base + 3);
            d.writeByte(1); d.writeUTF(hook); d.writeByte(1); d.writeUTF(hasLong ? "(J)V" : "()V");
            d.writeByte(12); d.writeShort(base + 5); d.writeShort(base + 6); d.writeByte(10); d.writeShort(base + 4); d.writeShort(base + 7);
            d.write(b, cpEnd, mcPos - cpEnd); d.writeShort(mCount + 1); d.write(b, mStart, ts - mStart);
            d.writeShort((ta & ~7) | 0x1002); d.writeShort(base); d.writeShort(di); d.writeShort(oAc); d.write(oA.toByteArray());
            d.writeShort(ta & ~0x20); d.writeShort(ni); d.writeShort(di); d.writeShort(wAc + 1);
            d.writeShort(ci); d.writeInt(12 + code.length); d.writeShort(isJZ ? 3 : hasLong ? 2 : 0); d.writeShort(hasLong ? 2 : 0);
            d.writeInt(code.length); d.write(code); d.writeInt(0); d.write(wA.toByteArray()); d.write(b, te, b.length - te);
            return out.toByteArray();
        } catch (Throwable t) { return null; }
    }
    private static int skipMember(byte[] b, int p) { int c = u2(b, p + 6); p += 8; for (int i = 0; i < c; i++) p += 6 + i4(b, p + 2); return p; }
    private static int u2(byte[] b, int p) { return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); }
    private static int i4(byte[] b, int p) { return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF); }

    /** Bootstrap-loaded hook keeping the measured hot path zero-allocation. */
    public static final class Hook {
        public static volatile int state;
        public static long[] samples = new long[300];
        public static long prevNs;
        public static int count;
        private static int kind, warmLeft, warmCfg, reqW, reqH, glW, glH, delay, settleNeed, settleCur, boot, mcState;
        private static long startNs, splashNs, lastWin, rssSteady, rssPeak, heapUsed, heapTotal, commitVm;
        private static double coldMs, joinMs;
        private static boolean splashDone, finished, quit, waitWorld;
        private static String outPath, mcName;
        private static ClassLoader swapCl, mcCl;
        private static Method mInst;
        private static Field fLvl, fScr, fOv;

        public static synchronized void init() {
            warmCfg = pInt("warmup", 120, 0); samples = new long[pInt("frames", 300, 1)];
            reqW = pInt("width", 0, 0); reqH = pInt("height", 0, 0); delay = pInt("delayFrames", 0, 0); settleNeed = pInt("settle", 5, 1);
            outPath = System.getProperty("bench.probe.out", ""); quit = Boolean.parseBoolean(System.getProperty("bench.probe.quit", "true"));
            waitWorld = Boolean.parseBoolean(System.getProperty("bench.probe.waitWorld", "true")) && !System.getProperty("bench.probe.world", "").isEmpty();
            state = kind = count = glW = glH = settleCur = boot = mcState = 0; warmLeft = warmCfg;
            lastWin = 0L; rssSteady = rssPeak = commitVm = -1L; coldMs = joinMs = 0.0; splashDone = finished = false;
            mInst = null; fLvl = fScr = fOv = null; startNs = splashNs = prevNs = System.nanoTime();
        }
        public static void setSwapLoader(ClassLoader cl) { if (cl != null) swapCl = cl; }
        public static void setMc(String name, ClassLoader cl) { mcName = name; mcCl = cl; mcState = 0; }
        public static void onGlfw(long win) { if (state == 2) recordFrame(); else slow(1, win); }
        public static void onSdl(long win) { if (state == 3) recordFrame(); else slow(2, win); }
        public static void onDisplay() { if (state == 4) recordFrame(); else slow(3, 0L); }
        public static void recordFrame() {
            long now = System.nanoTime(), d = now - prevNs; prevNs = now; int i = count; long[] buf = samples;
            if (i < buf.length) { buf[i++] = d > 0L ? d : 1L; count = i; if (i == buf.length) finish(); }
        }
        private static void slow(int k, long win) {
            if (finished || (kind != 0 && kind != k)) return;
            kind = k; if (win != 0L) lastWin = win;
            if (state == 0 && isReady()) {
                long now = System.nanoTime(); if (!splashDone) emitSplash(now);
                joinMs = (now - splashNs) * 1e-6; queryViewport(); warmLeft = warmCfg; state = 1;
                if (warmLeft == 0) { sampleMem(); prevNs = System.nanoTime(); state = 1 + kind; }
            } else if (state == 1 && --warmLeft <= 0) { sampleMem(); prevNs = System.nanoTime(); state = 1 + kind; }
        }
        private static void emitSplash(long now) { splashDone = true; splashNs = now; coldMs = (now - startNs) * 1e-6; System.out.println("[BenchProbe] splash_done"); System.out.flush(); }
        private static boolean isReady() {
            if (!waitWorld || mcName == null) return ++boot > delay;
            if (mcState == 0) try {
                Class<?> c = Class.forName(mcName, false, mcCl);
                for (String n : new String[] { "getInstance", "Q", "B", "func_71410_x", "getMinecraft" }) if (mInst == null) try { mInst = c.getMethod(n); } catch (Throwable ignored) {}
                fLvl = findF(c, "level", "r", "f", "field_71441_e", "theWorld"); fScr = findF(c, "screen", "y", "n", "field_71462_r", "currentScreen"); fOv = findF(c, "overlay", "aW");
                if (fOv != null) try { fOv.setAccessible(true); } catch (Throwable e) { fOv = null; }
                mcState = (mInst != null && fLvl != null) ? 1 : -1;
            } catch (Throwable t) { mcState = -1; }
            if (mcState < 0) return ++boot > Math.max(delay, 60);
            try {
                Object mc = mInst.invoke(null); if (mc == null) return false;
                Object lvl = fLvl.get(mc), scr = fScr != null ? fScr.get(mc) : null, ov = fOv != null ? fOv.get(mc) : null;
                if (!splashDone && ov == null && (scr != null || lvl != null)) emitSplash(System.nanoTime());
                if (lvl != null && scr == null && ov == null) return ++settleCur >= settleNeed + delay;
                settleCur = 0;
            } catch (Throwable ignored) {}
            return false;
        }
        private static void queryViewport() {
            ClassLoader cl = swapCl != null ? swapCl : Thread.currentThread().getContextClassLoader();
            try {
                if (kind == 1 && lastWin != 0L) { int[] w = new int[1], h = new int[1]; Class.forName("org.lwjgl.glfw.GLFW", false, cl).getMethod("glfwGetFramebufferSize", long.class, int[].class, int[].class).invoke(null, Long.valueOf(lastWin), w, h); glW = w[0]; glH = h[0]; return; }
                if (kind == 2 && lastWin != 0L) { IntBuffer w = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer(), h = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer(); Class.forName("org.lwjgl.sdl.SDLVideo", false, cl).getMethod("SDL_GetWindowSizeInPixels", long.class, IntBuffer.class, IntBuffer.class).invoke(null, Long.valueOf(lastWin), w, h); glW = w.get(0); glH = h.get(0); return; }
                if (kind == 3) { Class<?> c = Class.forName("org.lwjgl.opengl.Display", false, cl); float s = 1f; try { s = ((Number) c.getMethod("getPixelScaleFactor").invoke(null)).floatValue(); } catch (Throwable ignored) {} glW = Math.round(((Number) c.getMethod("getWidth").invoke(null)).intValue() * (s > 0f ? s : 1f)); glH = Math.round(((Number) c.getMethod("getHeight").invoke(null)).intValue() * (s > 0f ? s : 1f)); return; }
            } catch (Throwable ignored) {}
            try { int[] vp = new int[4]; Class.forName("org.lwjgl.opengl.GL11", false, cl).getMethod("glGetIntegerv", int.class, int[].class).invoke(null, Integer.valueOf(0x0BA2), vp); if (vp[2] > 0 && vp[3] > 0) { glW = vp[2]; glH = vp[3]; return; } } catch (Throwable ignored) {}
            if (glW <= 0 || glH <= 0) { glW = reqW; glH = reqH; }
        }
        private static void sampleMem() {
            Runtime rt = Runtime.getRuntime(); heapTotal = rt.totalMemory(); heapUsed = heapTotal - rt.freeMemory();
            Path proc = Paths.get("/proc/self/status");
            if (Files.isRegularFile(proc)) try (BufferedReader r = Files.newBufferedReader(proc, StandardCharsets.UTF_8)) {
                for (String ln; (ln = r.readLine()) != null; ) {
                    if (ln.startsWith("VmRSS:")) rssSteady = Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L;
                    else if (ln.startsWith("VmHWM:")) rssPeak = Math.max(rssPeak, Long.parseLong(ln.replaceAll("[^0-9]", "")) * 1024L);
                }
                if (rssSteady > rssPeak) rssPeak = rssSteady;
            } catch (Throwable ignored) {}
            try {
                Object os = Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null);
                Class<?> mx = Class.forName("com.sun.management.OperatingSystemMXBean");
                if (mx.isInstance(os)) { long n = ((Number) mx.getMethod("getCommittedVirtualMemorySize").invoke(os)).longValue(); if (n >= 0L) commitVm = n; }
            } catch (Throwable ignored) {}
        }
        private static synchronized void finish() {
            if (finished) return;
            finished = true; state = 5; queryViewport(); sampleMem(); int ec = 0;
            if (outPath != null && !outPath.isEmpty()) try {
                StringBuilder sb = new StringBuilder(count * 10 + 320).append("{\"gl_width\":").append(glW).append(",\"gl_height\":").append(glH)
                    .append(",\"cold_startup_ms\":").append(fmt(coldMs, 2)).append(",\"world_join_ms\":").append(fmt(joinMs, 2))
                    .append(",\"draw_calls_per_frame\":null,\"rss_mb_steady\":").append(mb(rssSteady)).append(",\"rss_mb_peak\":").append(mb(rssPeak))
                    .append(",\"heap_used_mb\":").append(mb(heapUsed)).append(",\"heap_total_mb\":").append(mb(heapTotal)).append(",\"committed_vm_mb\":").append(mb(commitVm))
                    .append(",\"warmup_frames\":").append(warmCfg).append(",\"measured_frames\":").append(count).append(",\"frame_ns\":[");
                for (int i = 0; i < count; i++) { if (i > 0) sb.append(','); sb.append(samples[i]); }
                Path out = Paths.get(outPath).toAbsolutePath(), tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
                if (out.getParent() != null) Files.createDirectories(out.getParent());
                Files.write(tmp, sb.append("]}\n").toString().getBytes(StandardCharsets.UTF_8)); Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable t) { System.err.println("[BenchProbe] write failed: " + t); ec = 1; }
            System.out.println("[BenchProbe] done frames=" + count + " res=" + glW + "x" + glH); System.out.flush(); System.err.flush();
            if (quit) { final int code = ec; Thread wd = new Thread(() -> { try { Thread.sleep(5000L); } catch (InterruptedException ignored) {} Runtime.getRuntime().halt(code); }, "bench-probe-exit"); wd.setDaemon(true); wd.start(); System.exit(code); }
        }
        private static int pInt(String k, int def, int min) { return Math.max(min, Integer.getInteger("bench.probe." + k, def).intValue()); }
        private static String mb(long b) { return b >= 0L ? fmt(b / 1048576.0, 1) : "null"; }
        private static String fmt(double v, int d) { return String.format(Locale.ROOT, "%." + d + "f", Double.valueOf(Double.isFinite(v) ? v : 0.0)); }
        private static Field findF(Class<?> c, String... ns) { for (String n : ns) { try { return c.getField(n); } catch (Throwable ignored) {} try { return c.getDeclaredField(n); } catch (Throwable ignored2) {} } return null; }
    }
}
