package com.marrow.probe;

import java.io.*;
import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.CodeSource;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/** Neutral, read-only frame-timer javaagent matching tests/bench/bench_ab.ts (Java 8, 21, 25). */
public final class BenchProbeAgent {
    private static final String HOOK_BIN = "com.marrow.probe.BenchProbeAgent$Hook", HOOK_INT = "com/marrow/probe/BenchProbeAgent$Hook";
    private static Class<?> hookClass;
    private static Method mSetSwap, mSetGl, mSetMc, mSetEarly;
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
            mSetGl = hookClass.getMethod("setGlLoader", ClassLoader.class);
            mSetMc = hookClass.getMethod("setMc", String.class, ClassLoader.class);
            mSetEarly = hookClass.getMethod("markEarlyDisplay");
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
        if (name.startsWith("net/neoforged/fml/earlydisplay/") || name.startsWith("net/minecraftforge/fml/earlydisplay/")) {
            call(mSetEarly);
            return null;
        }
        if ("org/lwjgl/opengl/GL11".equals(name)) { call(mSetGl, cl); return null; }
        boolean namedMc = "net/minecraft/client/Minecraft".equals(name);
        if (namedMc || "fgo".equals(name) || "bao".equals(name)) { openModule(inst, mod, hookClass, namedMc); call(mSetMc, name.replace('/', '.'), cl); return null; }
        byte[] out = transformClass(name, buf);
        if (out != null) { openModule(inst, mod, hookClass, false); call(mSetSwap, cl); }
        return out;
    }
    private static void call(Method m, Object... a) {
        try { if (m != null) m.invoke(null, a); } catch (Throwable t) { System.err.println("[BenchProbe] hook call failed: " + t); }
    }
    private static void openModule(Instrumentation inst, Object mod, Class<?> target, boolean openMc) {
        if (inst == null || mod == null || target == null) return;
        try {
            Class<?> modCls = mod.getClass();
            if (!((Boolean) modCls.getMethod("isNamed").invoke(mod)).booleanValue()) return;
            Set<?> reads = Collections.singleton(Class.class.getMethod("getModule").invoke(target));
            Map<?, ?> empty = Collections.emptyMap();
            Map<String, Set<?>> opens = emptyMapStrSet();
            if (openMc) {
                Set<?> pkgs = (Set<?>) modCls.getMethod("getPackages").invoke(mod);
                if (pkgs != null && (pkgs.contains("net.minecraft.client") || pkgs.contains("net.minecraft.client.renderer"))) {
                    opens = new HashMap<String, Set<?>>();
                    if (pkgs.contains("net.minecraft.client")) opens.put("net.minecraft.client", reads);
                    if (pkgs.contains("net.minecraft.client.renderer")) opens.put("net.minecraft.client.renderer", reads);
                }
            }
            Instrumentation.class.getMethod("redefineModule", modCls, Set.class, Map.class, Map.class, Set.class, Map.class)
                .invoke(inst, mod, reads, opens, opens, Collections.emptySet(), empty);
        } catch (Throwable t) { System.err.println("[BenchProbe] openModule failed: " + t); }
    }
    private static Map<String, Set<?>> emptyMapStrSet() { return Collections.emptyMap(); }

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
        } catch (Throwable t) {
            System.err.println("[BenchProbe] patchStatic failed for " + name + ": " + t);
            return null;
        }
    }
    private static int skipMember(byte[] b, int p) { int c = u2(b, p + 6); p += 8; for (int i = 0; i < c; i++) p += 6 + i4(b, p + 2); return p; }
    private static int u2(byte[] b, int p) { return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF); }
    private static int i4(byte[] b, int p) { return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF); }

    /** Bootstrap-loaded hook keeping the measured hot path zero-allocation. */
    public static final class Hook {
        private static final byte[] PNG_SIG = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };
        private static final byte[] CHUNK_IHDR = { 'I', 'H', 'D', 'R' };
        private static final byte[] CHUNK_IDAT = { 'I', 'D', 'A', 'T' };
        private static final byte[] CHUNK_IEND = { 'I', 'E', 'N', 'D' };
        private static final byte[] EMPTY_BYTES = new byte[0];
        private static final String HEX_DIGITS = "0123456789abcdef";

        public static volatile int state;
        public static long[] samples = new long[300];
        public static long prevNs;
        public static int count;
        private static int kind, warmLeft, warmCfg, reqW, reqH, glW, glH, delay, settleNeed, settleCur, boot, mcState, mcInspectRetries, glInfoState, warnMask;
        private static long startNs, splashNs, lastWin, rssSteady, rssPeak, heapUsed, heapTotal, commitVm;
        private static double coldMs, joinMs;
        private static volatile boolean earlyDisplaySeen;
        private static boolean splashDone, finished, quit, waitWorld, verifyPngWritten, hideHud, hideHand, hudApplied, hudHidden, handHidden;
        private static volatile String mcName;
        private static volatile ClassLoader mcCl;
        private static volatile Thread renderThread;
        private static String outPath, verifyPngPath, verifyPngSha256, glVendor, glRenderer, glVersion;
        private static ClassLoader swapCl, glCl;
        private static Method mInst, mSetRenderHand;
        private static Field fLvl, fScr, fOv, fGameThread, fOpts, fHideGui, fGameRenderer;

        public static synchronized void init() {
            warmCfg = pInt("warmup", 120, 0); samples = new long[pInt("frames", 300, 1)];
            reqW = pInt("width", 0, 0); reqH = pInt("height", 0, 0); delay = pInt("delayFrames", 0, 0); settleNeed = pInt("settle", 5, 1);
            outPath = System.getProperty("bench.probe.out", "");
            verifyPngPath = System.getProperty("bench.probe.verifyPng", "");
            quit = Boolean.parseBoolean(System.getProperty("bench.probe.quit", "true"));
            waitWorld = Boolean.parseBoolean(System.getProperty("bench.probe.waitWorld", "true")) && !System.getProperty("bench.probe.world", "").isEmpty();
            hideHud = Boolean.parseBoolean(System.getProperty("bench.probe.hideHud", "false"));
            hideHand = Boolean.parseBoolean(System.getProperty("bench.probe.hideHand", "false"));
            state = kind = count = glW = glH = settleCur = boot = mcState = mcInspectRetries = glInfoState = warnMask = 0; warmLeft = warmCfg;
            lastWin = 0L; rssSteady = rssPeak = commitVm = -1L; coldMs = joinMs = 0.0;
            splashDone = finished = verifyPngWritten = earlyDisplaySeen = hudApplied = hudHidden = handHidden = false;
            verifyPngSha256 = glVendor = glRenderer = glVersion = null;
            renderThread = null;
            mInst = mSetRenderHand = null;
            fLvl = fScr = fOv = fGameThread = fOpts = fHideGui = fGameRenderer = null;
            startNs = splashNs = prevNs = System.nanoTime();
        }
        public static void setSwapLoader(ClassLoader cl) { if (cl != null) swapCl = cl; }
        public static void setGlLoader(ClassLoader cl) { glCl = cl; }
        public static void markEarlyDisplay() { earlyDisplaySeen = true; }
        public static synchronized void setMc(String name, ClassLoader cl) {
            mcName = name; mcCl = cl; mcState = 0; mcInspectRetries = 0; hudApplied = false;
            mInst = mSetRenderHand = null;
            fLvl = fScr = fOv = fGameThread = fOpts = fHideGui = fGameRenderer = null;
        }
        /** Returns true when the calling thread belongs to an earlydisplay/FML worker pool rather than the MC render thread. */
        public static boolean isIgnoredThread(Thread t) {
            if (t == null) return true;
            String name = t.getName();
            if (name == null || name.isEmpty()) return false;
            String low = name.toLowerCase(Locale.ROOT);
            return low.startsWith("pool-")
                || low.startsWith("fml")
                || low.contains("earlydisplay")
                || low.contains("earlywindow")
                || low.contains("forkjoinpool")
                || low.startsWith("worker-")
                || low.startsWith("bootstrap");
        }
        private static boolean isEarlyDisplayStack(Thread cur) {
            StackTraceElement[] st = cur.getStackTrace();
            for (int i = 0; i < st.length; i++) {
                String cn = st[i].getClassName();
                if (cn.startsWith("net.neoforged.fml.earlydisplay.")
                    || cn.startsWith("net.minecraftforge.fml.earlydisplay.")
                    || cn.startsWith("net.neoforged.fml.loading.ImmediateWindowHandler")
                    || cn.startsWith("net.minecraftforge.fml.loading.ImmediateWindowHandler")) {
                    return true;
                }
            }
            return false;
        }
        public static void onGlfw(long win) { if (state == 2 && Thread.currentThread() == renderThread) recordFrame(); else slow(1, win); }
        public static void onSdl(long win) { if (state == 3 && Thread.currentThread() == renderThread) recordFrame(); else slow(2, win); }
        public static void onDisplay() { if (state == 4 && Thread.currentThread() == renderThread) recordFrame(); else slow(3, 0L); }
        public static void recordFrame() {
            long now = System.nanoTime(), d = now - prevNs; prevNs = now; int i = count; long[] buf = samples;
            if (i < buf.length) { buf[i++] = d > 0L ? d : 1L; count = i; if (i == buf.length) finish(); }
        }
        private static synchronized void slow(int k, long win) {
            if (finished || state >= 2) return;
            Thread cur = Thread.currentThread();
            if (isIgnoredThread(cur)) return;
            if (renderThread != null && cur != renderThread) return;
            if (state == 0 && earlyDisplaySeen && isEarlyDisplayStack(cur)) return;
            if (mcName == null && (waitWorld || earlyDisplaySeen)) return;
            if (kind != 0 && kind != k) return;
            if (state == 0) {
                if (!isReady(cur)) return;
                kind = k; if (win != 0L) lastWin = win;
                renderThread = cur;
                if (glInfoState == 0) captureGlInfo(false);
                long now = System.nanoTime(); if (!splashDone) emitSplash(now);
                joinMs = (now - splashNs) * 1e-6;
                applyHideHudAndHand();
                queryViewport(); warmLeft = warmCfg; state = 1;
                if (warmLeft == 0) { sampleMem(); prevNs = System.nanoTime(); state = 1 + kind; }
            } else if (state == 1) {
                if (win != 0L) lastWin = win;
                if (glInfoState == 0) captureGlInfo(false);
                if (--warmLeft <= 0) { sampleMem(); prevNs = System.nanoTime(); state = 1 + kind; }
            }
        }
        private static void emitSplash(long now) { splashDone = true; splashNs = now; coldMs = (now - startNs) * 1e-6; System.out.println("[BenchProbe] splash_done"); System.out.flush(); }
        private static void inspectMcClass() {
            String name = mcName;
            ClassLoader cl = mcCl;
            if (name == null) return;
            try {
                Class<?> c = Class.forName(name, false, cl);
                for (String n : new String[] { "getInstance", "Q", "B", "func_71410_x", "getMinecraft" }) {
                    if (mInst == null) mInst = optMethod(c, n);
                }
                fLvl = findF(c, "level", "r", "f", "field_71441_e", "theWorld");
                fScr = findF(c, "screen", "y", "n", "field_71462_r", "currentScreen");
                fOv = findF(c, "overlay", "aW");
                if (fOv != null) {
                    try { fOv.setAccessible(true); } catch (Throwable e) { fOv = null; warnOnce(1, "overlay field inaccessible", e); }
                }
                fGameThread = findFType(c, Thread.class, "gameThread", "aY");
                if (fGameThread != null) {
                    try { fGameThread.setAccessible(true); } catch (Throwable e) { fGameThread = null; warnOnce(8192, "gameThread field inaccessible", e); }
                }
                mcState = (mInst != null && fLvl != null) ? 1 : -1;
            } catch (ClassNotFoundException e) {
                if (++mcInspectRetries >= 60) {
                    mcState = -1;
                    warnOnce(2, "Minecraft class inspection failed after retries", e);
                }
            } catch (Throwable t) {
                mcState = -1;
                warnOnce(2, "Minecraft class inspection failed", t);
            }
        }
        private static boolean isReady(Thread cur) {
            if (!waitWorld) return ++boot > delay;
            if (mcName == null) return false;
            if (mcState == 0) inspectMcClass();
            if (mcState == 0) return false;
            if (mcState < 0) return ++boot > Math.max(delay, 60);
            try {
                Object mc = mInst.invoke(null); if (mc == null) return false;
                if (fGameThread != null && fGameThread.get(mc) != cur) return false;
                Object lvl = fLvl.get(mc), scr = fScr != null ? fScr.get(mc) : null, ov = fOv != null ? fOv.get(mc) : null;
                if (!splashDone && ov == null && (scr != null || lvl != null)) emitSplash(System.nanoTime());
                if (lvl != null && scr == null && ov == null) return ++settleCur >= settleNeed + delay;
                settleCur = 0;
            } catch (Throwable t) { warnOnce(4, "Minecraft state read failed", t); }
            return false;
        }
        private static void applyHideHudAndHand() {
            String name = mcName;
            if ((!hideHud && !hideHand) || hudApplied || name == null) return;
            if (mcState == 0) inspectMcClass();
            if (mcState <= 0 || mInst == null) return;
            hudApplied = true;
            try {
                Object mc = mInst.invoke(null);
                if (mc == null) { hudApplied = false; return; }
                boolean obf21 = "fgo".equals(name);
                boolean obf17 = "bao".equals(name);
                if (hideHud) {
                    if (fOpts == null) {
                        if (obf21) fOpts = findFTypeName(mc.getClass(), "fgs", "m");
                        else if (obf17) fOpts = findFTypeName(mc.getClass(), "bbj", "u");
                        else fOpts = findF(mc.getClass(), "options", "gameSettings", "field_71474_y");
                        makeAccessible(fOpts);
                    }
                    Object opts = fOpts != null ? fOpts.get(mc) : null;
                    if (opts != null) {
                        if (fHideGui == null) {
                            if (obf21) fHideGui = findFType(opts.getClass(), boolean.class, "Y");
                            else if (obf17) fHideGui = findFType(opts.getClass(), boolean.class, "av");
                            else fHideGui = findFType(opts.getClass(), boolean.class, "hideGui", "hideGUI", "field_74319_N");
                            makeAccessible(fHideGui);
                        }
                        if (fHideGui != null) {
                            fHideGui.setBoolean(opts, true);
                            hudHidden = true;
                        } else {
                            warnOnce(1024, "hideHud requested but hideGui field not found on " + opts.getClass().getName(), null);
                        }
                    } else {
                        warnOnce(1024, "hideHud requested but options field unavailable on " + name, null);
                    }
                }
                if (hideHand) {
                    if (fGameRenderer == null) {
                        if (obf21) fGameRenderer = findFTypeName(mc.getClass(), "ges", "j");
                        else if (!obf17) fGameRenderer = findF(mc.getClass(), "gameRenderer");
                        makeAccessible(fGameRenderer);
                    }
                    Object gr = fGameRenderer != null ? fGameRenderer.get(mc) : null;
                    if (gr != null) {
                        if (mSetRenderHand == null) {
                            Method cand = obf21
                                ? optMethod(gr.getClass(), "a", boolean.class)
                                : optMethod(gr.getClass(), "setRenderHand", boolean.class);
                            if (cand != null && cand.getReturnType() == void.class) mSetRenderHand = cand;
                        }
                        if (mSetRenderHand != null) {
                            try {
                                mSetRenderHand.invoke(gr, Boolean.FALSE);
                                handHidden = true;
                            } catch (Throwable t) {
                                warnOnce(2048, "hideHand setRenderHand(false) failed", t);
                            }
                        } else if (hudHidden) {
                            handHidden = true;
                        } else {
                            warnOnce(2048, "hideHand requested but setRenderHand not found on " + gr.getClass().getName(), null);
                        }
                    } else if (hudHidden) {
                        handHidden = true;
                    } else {
                        warnOnce(2048, "hideHand requested but gameRenderer unavailable on " + name, null);
                    }
                }
            } catch (Throwable t) {
                warnOnce(4096, "applyHideHudAndHand failed", t);
            }
        }
        private static Class<?> findGl11() {
            ClassLoader[] cls = { glCl, swapCl, mcCl, Thread.currentThread().getContextClassLoader() };
            for (int i = 0; i < cls.length; i++) {
                ClassLoader cl = cls[i];
                if (cl == null) continue;
                boolean dup = false;
                for (int j = 0; j < i; j++) if (cls[j] == cl) { dup = true; break; }
                if (dup) continue;
                try {
                    return Class.forName("org.lwjgl.opengl.GL11", false, cl);
                } catch (ClassNotFoundException e) {
                    continue;
                } catch (Throwable t) {
                    warnOnce(128, "load org.lwjgl.opengl.GL11 failed", t);
                }
            }
            return null;
        }
        private static void captureGlInfo(boolean finalAttempt) {
            Class<?> gl = findGl11();
            if (gl == null) {
                if (finalAttempt) {
                    glInfoState = 2;
                    warnOnce(512, "org.lwjgl.opengl.GL11 unavailable; skipping GL info", null);
                } else {
                    glInfoState = 1;
                }
                return;
            }
            try {
                Method mGetStr = gl.getMethod("glGetString", int.class);
                glVendor = (String) mGetStr.invoke(null, Integer.valueOf(0x1F00));
                glRenderer = (String) mGetStr.invoke(null, Integer.valueOf(0x1F01));
                glVersion = (String) mGetStr.invoke(null, Integer.valueOf(0x1F02));
            } catch (Throwable t) {
                warnOnce(256, "GL11.glGetString failed", t);
            }
            if (glVendor != null || glRenderer != null || glVersion != null) {
                glInfoState = 2;
                System.out.println("[BenchProbe] gl_renderer=" + cleanLine(glRenderer != null ? glRenderer : "unknown"));
                System.out.flush();
            } else if (finalAttempt) {
                glInfoState = 2;
                System.out.println("[BenchProbe] gl_renderer=unknown");
                System.out.flush();
            } else {
                glInfoState = 1;
            }
        }
        private static void queryViewport() {
            ClassLoader cl = swapCl != null ? swapCl : Thread.currentThread().getContextClassLoader();
            try {
                if (kind == 1 && lastWin != 0L) { int[] w = new int[1], h = new int[1]; Class.forName("org.lwjgl.glfw.GLFW", false, cl).getMethod("glfwGetFramebufferSize", long.class, int[].class, int[].class).invoke(null, Long.valueOf(lastWin), w, h); glW = w[0]; glH = h[0]; return; }
                if (kind == 2 && lastWin != 0L) { IntBuffer w = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer(), h = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer(); Class.forName("org.lwjgl.sdl.SDLVideo", false, cl).getMethod("SDL_GetWindowSizeInPixels", long.class, IntBuffer.class, IntBuffer.class).invoke(null, Long.valueOf(lastWin), w, h); glW = w.get(0); glH = h.get(0); return; }
                if (kind == 3) {
                    Class<?> c = Class.forName("org.lwjgl.opengl.Display", false, cl);
                    Method mScale = optMethod(c, "getPixelScaleFactor");
                    float s = mScale != null ? ((Number) mScale.invoke(null)).floatValue() : 1f;
                    glW = Math.round(((Number) c.getMethod("getWidth").invoke(null)).intValue() * (s > 0f ? s : 1f));
                    glH = Math.round(((Number) c.getMethod("getHeight").invoke(null)).intValue() * (s > 0f ? s : 1f));
                    return;
                }
            } catch (Throwable t) { warnOnce(8, "window viewport query failed", t); }
            Class<?> gl = findGl11();
            if (gl != null) {
                Method mVp = optMethod(gl, "glGetIntegerv", int.class, int[].class);
                if (mVp != null) {
                    try {
                        int[] vp = new int[4];
                        mVp.invoke(null, Integer.valueOf(0x0BA2), vp);
                        if (vp[2] > 0 && vp[3] > 0) { glW = vp[2]; glH = vp[3]; return; }
                    } catch (Throwable t) { warnOnce(16, "GL viewport query failed", t); }
                }
            }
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
            } catch (Throwable t) { warnOnce(32, "proc status read failed", t); }
            try {
                Object os = Class.forName("java.lang.management.ManagementFactory").getMethod("getOperatingSystemMXBean").invoke(null);
                Class<?> mx = Class.forName("com.sun.management.OperatingSystemMXBean");
                if (mx.isInstance(os)) { long n = ((Number) mx.getMethod("getCommittedVirtualMemorySize").invoke(os)).longValue(); if (n >= 0L) commitVm = n; }
            } catch (Throwable t) { warnOnce(64, "committed VM query failed", t); }
        }
        /** Validates a verifyPng output path, rejecting traversal segments and missing parent dirs. */
        public static Path validateVerifyPngPath(String raw) {
            if (raw == null || raw.isEmpty()) return null;
            if (raw.indexOf('\0') >= 0) { warn("verifyPng rejected: NUL byte in path", null); return null; }
            int start = 0;
            for (int i = 0; i <= raw.length(); i++) {
                if (i == raw.length() || raw.charAt(i) == '/' || raw.charAt(i) == '\\') {
                    if (i - start == 2 && raw.charAt(start) == '.' && raw.charAt(start + 1) == '.') {
                        warn("verifyPng rejected: '..' segment in path: " + raw, null);
                        return null;
                    }
                    start = i + 1;
                }
            }
            Path p;
            try { p = Paths.get(raw); } catch (InvalidPathException e) { warn("verifyPng rejected: invalid path: " + raw, e); return null; }
            for (Path seg : p) {
                if ("..".equals(seg.toString())) { warn("verifyPng rejected: '..' segment in path: " + raw, null); return null; }
            }
            Path fileName = p.getFileName();
            if (fileName == null || ".".equals(fileName.toString()) || "..".equals(fileName.toString())) {
                warn("verifyPng rejected: missing file name: " + raw, null);
                return null;
            }
            Path abs = p.toAbsolutePath(), parent = abs.getParent();
            if (parent == null || !Files.isDirectory(parent)) { warn("verifyPng rejected: parent directory missing: " + raw, null); return null; }
            if (Files.isSymbolicLink(abs) || Files.isDirectory(abs)) { warn("verifyPng rejected: target is symlink or directory: " + raw, null); return null; }
            return abs;
        }
        private static void captureVerifyPng() {
            Path target = validateVerifyPngPath(verifyPngPath);
            if (target == null) return;
            if (glW <= 0 || glH <= 0 || glW > 32768 || glH > 32768 || (long) glW * (long) glH > 64_000_000L) {
                warn("verifyPng skipped: invalid framebuffer size " + glW + "x" + glH, null);
                return;
            }
            Class<?> gl = findGl11();
            if (gl == null) { warn("verifyPng skipped: org.lwjgl.opengl.GL11 unavailable", null); return; }
            byte[] png;
            try {
                Method mGetInt = gl.getMethod("glGetInteger", int.class);
                Method mStore = gl.getMethod("glPixelStorei", int.class, int.class);
                Method mRead = gl.getMethod("glReadPixels", int.class, int.class, int.class, int.class, int.class, int.class, ByteBuffer.class);
                Method mErr = optMethod(gl, "glGetError");
                Method mReadBuf = optMethod(gl, "glReadBuffer", int.class);
                int prevAlign = glInt(mGetInt, 0x0D05), prevRowLen = glInt(mGetInt, 0x0D02);
                int prevSkipRows = glInt(mGetInt, 0x0D03), prevSkipPix = glInt(mGetInt, 0x0D04);
                int prevReadBuf = mReadBuf != null ? glInt(mGetInt, 0x0C02) : 0;
                boolean changedReadBuf = false;
                ByteBuffer buf = ByteBuffer.allocateDirect(glW * glH * 4);
                try {
                    if (mErr != null) for (int i = 0; i < 16 && glInt0(mErr) != 0; i++) {}
                    mStore.invoke(null, Integer.valueOf(0x0D05), Integer.valueOf(1));
                    mStore.invoke(null, Integer.valueOf(0x0D02), Integer.valueOf(0));
                    mStore.invoke(null, Integer.valueOf(0x0D03), Integer.valueOf(0));
                    mStore.invoke(null, Integer.valueOf(0x0D04), Integer.valueOf(0));
                    if (mReadBuf != null && prevReadBuf == 0x0405) {
                        mReadBuf.invoke(null, Integer.valueOf(0x0404));
                        if (mErr != null && glInt0(mErr) != 0) mReadBuf.invoke(null, Integer.valueOf(prevReadBuf));
                        else changedReadBuf = true;
                    }
                    mRead.invoke(null, Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(glW), Integer.valueOf(glH),
                        Integer.valueOf(0x1908), Integer.valueOf(0x1401), buf);
                    if (mErr != null) {
                        int err = glInt0(mErr);
                        if (err != 0) { warn("verifyPng failed: glReadPixels error 0x" + Integer.toHexString(err), null); return; }
                    }
                } finally {
                    int safeAlign = (prevAlign == 1 || prevAlign == 2 || prevAlign == 4 || prevAlign == 8) ? prevAlign : 4;
                    try {
                        mStore.invoke(null, Integer.valueOf(0x0D05), Integer.valueOf(safeAlign));
                        mStore.invoke(null, Integer.valueOf(0x0D02), Integer.valueOf(Math.max(0, prevRowLen)));
                        mStore.invoke(null, Integer.valueOf(0x0D03), Integer.valueOf(Math.max(0, prevSkipRows)));
                        mStore.invoke(null, Integer.valueOf(0x0D04), Integer.valueOf(Math.max(0, prevSkipPix)));
                        if (changedReadBuf) mReadBuf.invoke(null, Integer.valueOf(prevReadBuf));
                    } catch (Throwable rt) { warn("verifyPng failed to restore GL pack state", rt); }
                }
                int totalBytes = glW * glH * 4;
                for (int i = 3; i < totalBytes; i += 4) buf.put(i, (byte) 0xFF);
                ((Buffer) buf).rewind();
                png = encodeRgbaPng(buf, glW, glH);
            } catch (Throwable t) {
                warn("verifyPng capture failed", t);
                return;
            }
            writeVerifyPngAtomic(target, png);
        }
        private static void writeVerifyPngAtomic(Path target, byte[] png) {
            Path parent = target.getParent(), tmp = null;
            boolean moved = false;
            try {
                if (Files.isSymbolicLink(target) || Files.isDirectory(target)) { warn("verifyPng rejected: target is symlink or directory: " + target, null); return; }
                tmp = Files.createTempFile(parent, ".marrow-vpng-", ".tmp");
                Files.write(tmp, png);
                moveReplace(tmp, target);
                moved = true;
                verifyPngSha256 = sha256Hex(png);
                verifyPngWritten = true;
            } catch (Throwable t) {
                warn("verifyPng write failed for " + target.getFileName(), t);
            } finally {
                if (!moved && tmp != null) {
                    try { Files.deleteIfExists(tmp); } catch (IOException dt) { warn("verifyPng temp cleanup failed", dt); }
                }
            }
        }
        /** Encodes bottom-up RGBA8 pixels into a deflated RGBA PNG (bitDepth=8, colorType=6). */
        public static byte[] encodeRgbaPng(byte[] bottomUpRgba, int w, int h) throws IOException {
            if (bottomUpRgba == null) throw new IllegalArgumentException("RGBA buffer is null");
            return encodeRgbaPng(ByteBuffer.wrap(bottomUpRgba), w, h);
        }
        /** Encodes a bottom-up RGBA8 ByteBuffer into a deflated RGBA PNG without mutating its position. */
        public static byte[] encodeRgbaPng(ByteBuffer bottomUpRgba, int w, int h) throws IOException {
            if (bottomUpRgba == null || w <= 0 || h <= 0 || w > 32768 || h > 32768 || (long) w * (long) h > 64_000_000L) {
                throw new IllegalArgumentException("Invalid RGBA PNG dimensions: " + w + "x" + h);
            }
            int rowBytes = w * 4, needed = rowBytes * h;
            if (bottomUpRgba.remaining() < needed) {
                throw new IllegalArgumentException("RGBA buffer too small: " + bottomUpRgba.remaining() + " < " + needed);
            }
            ByteBuffer dup = bottomUpRgba.duplicate();
            int base = dup.position();
            ByteArrayOutputStream idat = new ByteArrayOutputStream(Math.max(64, (w * h) >>> 2));
            Deflater def = new Deflater(Deflater.BEST_SPEED);
            try (DeflaterOutputStream dos = new DeflaterOutputStream(idat, def, 8192)) {
                byte[] row = new byte[rowBytes + 1];
                row[0] = 0;
                for (int y = h - 1; y >= 0; y--) {
                    ((Buffer) dup).position(base + y * rowBytes);
                    dup.get(row, 1, rowBytes);
                    dos.write(row);
                }
                dos.finish();
            } finally {
                def.end();
            }
            byte[] idatBytes = idat.toByteArray();
            byte[] ihdr = new byte[] {
                (byte) (w >>> 24), (byte) (w >>> 16), (byte) (w >>> 8), (byte) w,
                (byte) (h >>> 24), (byte) (h >>> 16), (byte) (h >>> 8), (byte) h,
                8, 6, 0, 0, 0
            };
            ByteArrayOutputStream out = new ByteArrayOutputStream(PNG_SIG.length + 25 + 12 + idatBytes.length + 12);
            DataOutputStream d = new DataOutputStream(out);
            CRC32 crc = new CRC32();
            d.write(PNG_SIG);
            writeChunk(d, CHUNK_IHDR, ihdr, crc);
            writeChunk(d, CHUNK_IDAT, idatBytes, crc);
            writeChunk(d, CHUNK_IEND, EMPTY_BYTES, crc);
            d.flush();
            return out.toByteArray();
        }
        private static void writeChunk(DataOutputStream d, byte[] type, byte[] data, CRC32 crc) throws IOException {
            d.writeInt(data.length);
            d.write(type, 0, 4);
            if (data.length > 0) d.write(data);
            crc.reset();
            crc.update(type, 0, 4);
            if (data.length > 0) crc.update(data);
            d.writeInt((int) crc.getValue());
        }
        /** Returns a quoted RFC 8259 JSON string literal, or the bare literal null when input is null. */
        public static String jsonEscape(String s) {
            if (s == null) return "null";
            StringBuilder sb = new StringBuilder(s.length() + 8).append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '"') sb.append("\\\"");
                else if (c == '\\') sb.append("\\\\");
                else if (c == '\b') sb.append("\\b");
                else if (c == '\f') sb.append("\\f");
                else if (c == '\n') sb.append("\\n");
                else if (c == '\r') sb.append("\\r");
                else if (c == '\t') sb.append("\\t");
                else if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", Integer.valueOf(c)));
                else sb.append(c);
            }
            return sb.append('"').toString();
        }
        private static synchronized void finish() {
            if (finished) return;
            finished = true; state = 5; queryViewport();
            if (glInfoState != 2) captureGlInfo(true);
            sampleMem();
            if (verifyPngPath != null && !verifyPngPath.isEmpty()) captureVerifyPng();
            int ec = 0;
            if (outPath != null && !outPath.isEmpty()) try {
                StringBuilder sb = new StringBuilder(count * 10 + 512).append("{\"gl_width\":").append(glW).append(",\"gl_height\":").append(glH)
                    .append(",\"gl_vendor\":").append(jsonEscape(glVendor)).append(",\"gl_renderer\":").append(jsonEscape(glRenderer))
                    .append(",\"gl_version\":").append(jsonEscape(glVersion))
                    .append(",\"cold_startup_ms\":").append(fmt(coldMs, 2)).append(",\"world_join_ms\":").append(fmt(joinMs, 2))
                    .append(",\"draw_calls_per_frame\":null,\"rss_mb_steady\":").append(mb(rssSteady)).append(",\"rss_mb_peak\":").append(mb(rssPeak))
                    .append(",\"heap_used_mb\":").append(mb(heapUsed)).append(",\"heap_total_mb\":").append(mb(heapTotal)).append(",\"committed_vm_mb\":").append(mb(commitVm))
                    .append(",\"warmup_frames\":").append(warmCfg).append(",\"measured_frames\":").append(count)
                    .append(",\"verify_png_written\":").append(verifyPngWritten).append(",\"verify_png_sha256\":").append(jsonEscape(verifyPngSha256))
                    .append(",\"hud_hidden\":").append(hudHidden).append(",\"hand_hidden\":").append(handHidden)
                    .append(",\"frame_ns\":[");
                for (int i = 0; i < count; i++) { if (i > 0) sb.append(','); sb.append(samples[i]); }
                Path out = Paths.get(outPath).toAbsolutePath(), tmp = out.resolveSibling(out.getFileName().toString() + ".tmp");
                if (out.getParent() != null) Files.createDirectories(out.getParent());
                Files.write(tmp, sb.append("]}\n").toString().getBytes(StandardCharsets.UTF_8));
                moveReplace(tmp, out);
            } catch (Throwable t) { warn("write failed", t); ec = 1; }
            System.out.println("[BenchProbe] done frames=" + count + " res=" + glW + "x" + glH); System.out.flush(); System.err.flush();
            if (quit) { final int code = ec; Thread wd = new Thread(() -> { try { Thread.sleep(5000L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } Runtime.getRuntime().halt(code); }, "bench-probe-exit"); wd.setDaemon(true); wd.start(); System.exit(code); }
        }
        private static void moveReplace(Path src, Path dst) throws IOException {
            try { Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING); }
        }
        private static String sha256Hex(byte[] data) throws Exception {
            byte[] dig = MessageDigest.getInstance("SHA-256").digest(data);
            char[] hex = new char[dig.length * 2];
            for (int i = 0; i < dig.length; i++) {
                int v = dig[i] & 0xFF;
                hex[i * 2] = HEX_DIGITS.charAt(v >>> 4);
                hex[i * 2 + 1] = HEX_DIGITS.charAt(v & 0x0F);
            }
            return new String(hex);
        }
        private static String cleanLine(String s) {
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                sb.append((c == '\r' || c == '\n' || c < 0x20) ? ' ' : c);
            }
            return sb.toString();
        }
        private static void warn(String msg, Throwable t) { Throwable c = (t instanceof InvocationTargetException && t.getCause() != null) ? t.getCause() : t; System.err.println(c != null ? "[BenchProbe] " + msg + ": " + c : "[BenchProbe] " + msg); }
        private static void warnOnce(int bit, String msg, Throwable t) { if ((warnMask & bit) == 0) { warnMask |= bit; warn(msg, t); } }
        private static int glInt(Method m, int pname) throws Exception { return ((Number) m.invoke(null, Integer.valueOf(pname))).intValue(); }
        private static int glInt0(Method m) throws Exception { return ((Number) m.invoke(null)).intValue(); }
        private static Method optMethod(Class<?> c, String name, Class<?>... params) {
            try { return c.getMethod(name, params); } catch (NoSuchMethodException e) { return null; }
        }
        private static int pInt(String k, int def, int min) { return Math.max(min, Integer.getInteger("bench.probe." + k, def).intValue()); }
        private static String mb(long b) { return b >= 0L ? fmt(b / 1048576.0, 1) : "null"; }
        private static String fmt(double v, int d) { return String.format(Locale.ROOT, "%." + d + "f", Double.valueOf(Double.isFinite(v) ? v : 0.0)); }
        private static Field findF(Class<?> c, String... ns) {
            for (String n : ns) {
                try { return c.getField(n); } catch (NoSuchFieldException e) { /* check declared */ }
                try { return c.getDeclaredField(n); } catch (NoSuchFieldException e) { /* try next name */ }
            }
            return null;
        }
        private static Field findFType(Class<?> c, Class<?> type, String... ns) {
            for (String n : ns) {
                Field f = findF(c, n);
                if (f != null && f.getType() == type) return f;
            }
            return null;
        }
        private static Field findFTypeName(Class<?> c, String typeName, String... ns) {
            for (String n : ns) {
                Field f = findF(c, n);
                if (f != null && typeName.equals(f.getType().getName())) return f;
            }
            return null;
        }
        private static void makeAccessible(Field f) {
            if (f == null) return;
            if (!Modifier.isPublic(f.getModifiers()) || !Modifier.isPublic(f.getDeclaringClass().getModifiers())) {
                try { f.setAccessible(true); } catch (Throwable t) { warn("field inaccessible: " + f.getName(), t); }
            }
        }
    }
}
