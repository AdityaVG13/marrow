package com.marrow.probe;

import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import java.util.regex.*;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

public final class BenchProbeSelfTest {
    private static int passed;

    public static void main(String[] args) throws Throwable {
        Path buildDir = Paths.get(args.length > 0 ? args[0] : "host/build").toAbsolutePath();
        Path jarPath = buildDir.resolve("bench-probe.jar");
        Path tmp = Files.createTempDirectory("marrow-probe-test-");
        try {
            testJarManifestAndJava8Classfile(jarPath);
            testBytecodePatchGuards();
            testZeroAllocHotPath();
            testWarmupCountAndJsonFormat(tmp);
            testNestedSwapGuard(tmp);
            testWorldWaitAndViewport(tmp);
            testEarlyDisplayThreadIgnored(tmp);
            testHideHudAndHand(tmp);
            testSyntheticClassfilePatchAndVerify();
            testPngEncoderRoundTrip();
            testJsonEscape();
            testGlInfoAndVerifyPngEndToEnd(tmp);
            testRealPrismClasses();
            System.out.println("[BenchProbeSelfTest] ALL " + passed + " CHECKS PASSED");
        } finally {
            try (var s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException e) { System.err.println("[BenchProbeSelfTest] cleanup failed: " + p + ": " + e); }
                });
            }
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void testJarManifestAndJava8Classfile(Path jarPath) throws Exception {
        check(Files.isRegularFile(jarPath), "bench-probe.jar exists: " + jarPath);
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            java.util.jar.Attributes a = jf.getManifest().getMainAttributes();
            check("com.marrow.probe.BenchProbeAgent".equals(a.getValue("Premain-Class")), "Premain-Class set");
            check("com.marrow.probe.BenchProbeAgent".equals(a.getValue("Agent-Class")), "Agent-Class set");
            int classes = 0;
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry je = en.nextElement();
                if (!je.getName().endsWith(".class")) continue;
                classes++;
                byte[] bytes = jf.getInputStream(je).readAllBytes();
                ClassModel cm = ClassFile.of().parse(bytes);
                check(cm.majorVersion() == 52, je.getName() + " major version must be 52 (Java 8), got " + cm.majorVersion());
                var errs = ClassFile.of().verify(bytes);
                check(errs.isEmpty(), je.getName() + " verifies cleanly: " + errs);
                if (je.getName().endsWith("BenchProbeAgent$Hook.class")) {
                    for (MethodModel mm : cm.methods()) {
                        String mn = mm.methodName().stringValue();
                        if (mn.equals("recordFrame") || mn.equals("onGlfw") || mn.equals("onSdl") || mn.equals("onDisplay")) {
                            mm.code().ifPresent(code -> {
                                for (CodeElement ce : code) {
                                    boolean alloc = ce instanceof NewObjectInstruction
                                        || ce instanceof NewPrimitiveArrayInstruction
                                        || ce instanceof NewReferenceArrayInstruction
                                        || ce instanceof NewMultiArrayInstruction
                                        || ce instanceof InvokeDynamicInstruction;
                                    check(!alloc, "hot method " + mn + " must not allocate: " + ce);
                                }
                            });
                        }
                    }
                }
            }
            check(classes == 2, "expected exactly 2 classes in bench-probe.jar, got " + classes);
        }
    }

    private static void testBytecodePatchGuards() {
        check(BenchProbeAgent.patchStatic(null, "f", "()V", "onDisplay") == null, "null input");
        check(BenchProbeAgent.patchStatic(new byte[4], "f", "()V", "onDisplay") == null, "short input");
        check(BenchProbeAgent.patchStatic(new byte[64], "f", "()V", "onDisplay") == null, "bad magic");
        check(BenchProbeAgent.transformClass("java/lang/String", new byte[64]) == null, "unrelated class ignored");
        check(BenchProbeAgent.transformClass("net/minecraft/client/Minecraft", new byte[64]) == null, "Minecraft bytecode untouched");
        check(BenchProbeAgent.transformClass("fgo", new byte[64]) == null, "1.21.1 fgo bytecode untouched");
        check(BenchProbeAgent.transformClass("bao", new byte[64]) == null, "1.7.10 bao bytecode untouched");
    }

    private static void testZeroAllocHotPath() {
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "20000");
        System.setProperty("bench.probe.out", "");
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 2, "state enters measuring GLFW (2)");
        for (int i = 0; i < 12000; i++) BenchProbeAgent.Hook.onGlfw(0L);

        var tmb = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        long before = tmb.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 5000; i++) BenchProbeAgent.Hook.onGlfw(0L);
        long after = tmb.getThreadAllocatedBytes(tid);
        check(after - before == 0L, "onGlfw/recordFrame allocated bytes: " + (after - before));
        check(BenchProbeAgent.Hook.count == 17000, "count matches 17000, got " + BenchProbeAgent.Hook.count);
    }

    private static void testWarmupCountAndJsonFormat(Path tmp) throws Exception {
        Path out = tmp.resolve("trial.json");
        System.setProperty("bench.probe.warmup", "5");
        System.setProperty("bench.probe.frames", "12");
        System.setProperty("bench.probe.width", "1920");
        System.setProperty("bench.probe.height", "1080");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        // 1 baseline + 5 warmup + 12 measured = 18 swaps
        for (int i = 0; i < 17; i++) {
            BenchProbeAgent.Hook.onGlfw(0L);
            check(!Files.exists(out), "must not finish early at swap " + i);
        }
        BenchProbeAgent.Hook.onGlfw(0L);
        check(Files.isRegularFile(out), "trial.json written on exact 18th swap");
        // Extra swaps are ignored
        BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.count == 12, "count locked at 12");

        String json = Files.readString(out, StandardCharsets.UTF_8);
        check(json.contains("\"gl_width\":1920"), "gl_width=1920: " + json);
        check(json.contains("\"gl_height\":1080"), "gl_height=1080: " + json);
        check(json.contains("\"gl_vendor\":null"), "gl_vendor null when GL11 absent: " + json);
        check(json.contains("\"gl_renderer\":null"), "gl_renderer null when GL11 absent: " + json);
        check(json.contains("\"gl_version\":null"), "gl_version null when GL11 absent: " + json);
        check(json.contains("\"verify_png_written\":false"), "verify_png_written false when unset: " + json);
        check(json.contains("\"verify_png_sha256\":null"), "verify_png_sha256 null when unset: " + json);
        check(Pattern.compile("\"cold_startup_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "cold_startup_ms numeric");
        check(Pattern.compile("\"world_join_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "world_join_ms numeric");
        check(json.contains("\"draw_calls_per_frame\":null"), "draw_calls_per_frame null");
        check(json.contains("\"warmup_frames\":5"), "warmup_frames=5");
        check(json.contains("\"measured_frames\":12"), "measured_frames=12");
        check(Pattern.compile("\"heap_used_mb\":[0-9]+\\.[0-9]").matcher(json).find(), "heap_used_mb numeric");
        check(Pattern.compile("\"heap_total_mb\":[0-9]+\\.[0-9]").matcher(json).find(), "heap_total_mb numeric");
        Matcher m = Pattern.compile("\"frame_ns\":\\[([0-9,]+)\\]").matcher(json);
        check(m.find(), "frame_ns array present");
        String[] parts = m.group(1).split(",");
        check(parts.length == 12, "frame_ns length == 12, got " + parts.length);
        for (String p : parts) check(Long.parseLong(p) > 0L, "frame_ns entry > 0: " + p);
    }

    private static void testNestedSwapGuard(Path tmp) throws Exception {
        Path out = tmp.resolve("nested.json");
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "4");
        System.setProperty("bench.probe.width", "800");
        System.setProperty("bench.probe.height", "600");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        // Simulate Display.swapBuffers calling SDL_GL_SwapWindow inside: first seen locks kind=2 (SDL)
        for (int i = 0; i < 5; i++) {
            BenchProbeAgent.Hook.onSdl(0L);
            BenchProbeAgent.Hook.onDisplay();
        }
        check(Files.isRegularFile(out), "nested swap wrote output once");
        check(BenchProbeAgent.Hook.count == 4, "no double-counting nested swaps");
    }

    public static final class FakeMc {
        public static FakeMc INST;
        public Object level;
        public Object screen;
        private Object overlay;
        public static FakeMc getInstance() { return INST; }
    }

    private static void testWorldWaitAndViewport(Path tmp) throws Exception {
        Path out = tmp.resolve("world.json");
        FakeMc mc = new FakeMc();
        mc.overlay = new Object();
        FakeMc.INST = mc;
        System.setProperty("bench.probe.warmup", "2");
        System.setProperty("bench.probe.frames", "3");
        System.setProperty("bench.probe.width", "1280");
        System.setProperty("bench.probe.height", "720");
        System.setProperty("bench.probe.settle", "2");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "blood_bench");
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
        // Splash screen active: must stay in state 0
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits during splash overlay");
        // Title screen: splash done, still waiting for world
        mc.overlay = null; mc.screen = new Object();
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits on title screen");
        // Loading terrain: level set, screen still non-null
        mc.level = new Object();
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits while loading screen open");
        // In world: 2 settle + 2 warmup + 3 measured = 7 swaps
        mc.screen = null;
        for (int i = 0; i < 6; i++) {
            BenchProbeAgent.Hook.onGlfw(0L);
            check(!Files.exists(out), "world trial must not finish early at " + i);
        }
        BenchProbeAgent.Hook.onGlfw(0L);
        check(Files.isRegularFile(out), "world trial finished after settle+warmup+frames");
        BenchProbeAgent.Hook.setMc(null, null);
        clearProbeProps();
    }

    public static final class FakeOptions {
        public boolean hideGui;
    }

    public static final class FakeGameRenderer {
        public boolean renderHand = true;
        public int setCalls;
        public void setRenderHand(boolean v) {
            setCalls++;
            renderHand = v;
        }
    }

    public static final class FakeMcWithHud {
        public static FakeMcWithHud INST;
        public Object level;
        public Object screen;
        private Object overlay;
        private Thread gameThread;
        public final FakeOptions options = new FakeOptions();
        public final FakeGameRenderer gameRenderer = new FakeGameRenderer();
        public static FakeMcWithHud getInstance() { return INST; }
    }

    public static final class FakeMcNoHandToggle {
        public static FakeMcNoHandToggle INST;
        public Object level;
        public Object screen;
        private Object overlay;
        public final FakeOptions options = new FakeOptions();
        public static FakeMcNoHandToggle getInstance() { return INST; }
    }

    private static void runOnNamedThread(String name, Runnable task) throws Throwable {
        final Throwable[] err = new Throwable[1];
        Thread t = new Thread(() -> {
            try {
                task.run();
            } catch (Throwable x) {
                err[0] = x;
            }
        }, name);
        t.start();
        t.join(10_000L);
        check(!t.isAlive(), "thread finished within timeout: " + name);
        if (err[0] != null) throw err[0];
    }

    private static void testEarlyDisplayThreadIgnored(Path tmp) throws Throwable {
        check(BenchProbeAgent.transformClass("net/neoforged/fml/earlydisplay/DisplayWindow", new byte[64]) == null,
            "earlydisplay DisplayWindow bytecode untouched");
        check(BenchProbeAgent.Hook.isIgnoredThread(null), "null thread ignored");
        for (String ignored : new String[] {
            "pool-2-thread-1", "pool-1-thread-4", "FML-early-worker", "fml-client-1",
            "earlydisplay-0", "EarlyWindowRender", "ForkJoinPool.commonPool-worker-1",
            "Worker-Main-1", "bootstrap-1"
        }) {
            check(BenchProbeAgent.Hook.isIgnoredThread(new Thread(() -> {}, ignored)),
                "thread must be ignored: " + ignored);
        }
        for (String allowed : new String[] { "Render thread", "Client thread", "main" }) {
            check(!BenchProbeAgent.Hook.isIgnoredThread(new Thread(() -> {}, allowed)),
                "thread must be allowed: " + allowed);
        }

        clearProbeProps();
        Path out = tmp.resolve("early-world.json");
        System.setProperty("bench.probe.warmup", "3");
        System.setProperty("bench.probe.frames", "5");
        System.setProperty("bench.probe.settle", "2");
        System.setProperty("bench.probe.width", "1920");
        System.setProperty("bench.probe.height", "1080");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "blood_bench");
        BenchProbeAgent.Hook.setMc(null, null);
        PrintStream origOut = System.out;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        System.setOut(new PrintStream(cap, true, StandardCharsets.UTF_8));
        try {
            BenchProbeAgent.Hook.init();
            // 1. Swaps on pool-2-thread-1 / FML / earlydisplay before Minecraft loads must do nothing
            for (String tn : new String[] { "pool-2-thread-1", "FML-early-worker", "earlydisplay-render" }) {
                runOnNamedThread(tn, () -> {
                    for (int i = 0; i < 40; i++) BenchProbeAgent.Hook.onGlfw(99L);
                });
            }
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "earlydisplay thread must not emit splash_done");
            check(BenchProbeAgent.Hook.state == 0, "earlydisplay thread must keep state=0, got " + BenchProbeAgent.Hook.state);
            check(BenchProbeAgent.Hook.count == 0, "earlydisplay thread must keep count=0, got " + BenchProbeAgent.Hook.count);
            check(!Files.exists(out), "earlydisplay thread must not write trial.json");

            // 2. Swaps even on Render thread before Minecraft loads (waitWorld=true) must do nothing
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 20; i++) BenchProbeAgent.Hook.onGlfw(99L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "pre-Minecraft Render thread swap must not emit splash_done when waitWorld=true");
            check(BenchProbeAgent.Hook.state == 0 && BenchProbeAgent.Hook.count == 0,
                "pre-Minecraft swap must leave state=0, count=0");

            // 3. Minecraft class registered, but getInstance() is still null
            FakeMcWithHud.INST = null;
            BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 10; i++) BenchProbeAgent.Hook.onGlfw(42L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "null Minecraft.getInstance() must not emit splash_done");

            // 4. Instance exists, gameThread null (mid-constructor) -> must still wait
            FakeMcWithHud mc = new FakeMcWithHud();
            mc.screen = new Object();
            FakeMcWithHud.INST = mc;
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(42L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "null gameThread (mid-init) must not emit splash_done");

            // 5. Run the real render lifecycle on a dedicated Render thread while hammering pool-2-thread-1
            runOnNamedThread("Render thread", () -> {
                mc.gameThread = Thread.currentThread();
                // Wrong non-pool thread must also be rejected via gameThread check
                try {
                    runOnNamedThread("Thread-99", () -> {
                        for (int i = 0; i < 15; i++) BenchProbeAgent.Hook.onGlfw(88L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "mismatched gameThread must not emit splash_done");

                // Overlay still active -> no splash_done
                mc.overlay = new Object();
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(42L);
                check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "active overlay must block splash_done");

                // Overlay cleared on title screen -> splash_done emitted once
                mc.overlay = null;
                BenchProbeAgent.Hook.onGlfw(42L);
                check(cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "clearing overlay on title screen must emit splash_done");
                check(BenchProbeAgent.Hook.state == 0, "still waiting for world on title screen");

                try { Thread.sleep(3L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

                // Enter world: settle=2, warmup=3, frames=5 (10 real swaps total)
                mc.level = new Object();
                mc.screen = null;
                // 1st settle swap on Render thread, then hammer pool-2-thread-1
                BenchProbeAgent.Hook.onGlfw(42L);
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.state == 0, "pool-2-thread-1 must not advance settle");

                // 2nd settle swap -> enters warmup (state=1)
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 1, "entered warmup after 2 real settle swaps");
                // Hammer pool-2-thread-1 during warmup: must NOT decrement warmLeft
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.state == 1 && BenchProbeAgent.Hook.count == 0,
                    "pool-2-thread-1 must not decrement warmup counter");

                // 2 of 3 real warmup swaps -> still in state 1
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 1, "still warming up after 2/3 real swaps");
                // 3rd real warmup swap -> enters measuring (state=2)
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 2 && BenchProbeAgent.Hook.count == 0, "entered measuring state");

                // Record 2 real frames, then hammer pool-2-thread-1 during measurement
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.count == 2, "2 real frames recorded");
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.count == 2, "pool-2-thread-1 must not increment frame count");
                check(!Files.exists(out), "trial.json not written early");

                // Finish remaining 3 real frames
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(!Files.exists(out), "trial.json not written before 5th real frame");
                BenchProbeAgent.Hook.onGlfw(42L);
            });

            check(Files.isRegularFile(out), "trial.json written after exact real-thread swaps");
            String json = Files.readString(out, StandardCharsets.UTF_8);
            Matcher jm = Pattern.compile("\"world_join_ms\":([0-9]+\\.[0-9]{2})").matcher(json);
            check(jm.find() && Double.parseDouble(jm.group(1)) > 0.0,
                "world_join_ms must be > 0 after real splash->world transition: " + json);

            // 6. waitWorld=false: pool-2-thread-1 must STILL be ignored; markEarlyDisplay blocks main until setMc
            cap.reset();
            Path out2 = tmp.resolve("early-noworld.json");
            clearProbeProps();
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", out2.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.setMc(null, null);
            BenchProbeAgent.Hook.init();
            runOnNamedThread("pool-2-thread-1", () -> {
                for (int i = 0; i < 20; i++) BenchProbeAgent.Hook.onGlfw(1L);
            });
            check(BenchProbeAgent.Hook.state == 0 && BenchProbeAgent.Hook.count == 0 && !Files.exists(out2),
                "waitWorld=false must still ignore pool-2-thread-1");
            BenchProbeAgent.Hook.markEarlyDisplay();
            for (int i = 0; i < 10; i++) BenchProbeAgent.Hook.onGlfw(1L);
            check(BenchProbeAgent.Hook.state == 0 && !Files.exists(out2),
                "markEarlyDisplay must gate swaps on main until setMc is called");
            BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(1L);
            check(Files.isRegularFile(out2), "waitWorld=false completes after setMc is called");
        } finally {
            System.setOut(origOut);
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcWithHud.INST = null;
            clearProbeProps();
        }
    }

    private static void testHideHudAndHand(Path tmp) throws Throwable {
        clearProbeProps();
        try {
            // 1. Both hideHud and hideHand enabled
            runOnNamedThread("Render thread", () -> {
                try {
                    Path out = tmp.resolve("hud-both.json");
                    FakeMcWithHud mc = new FakeMcWithHud();
                    mc.gameThread = Thread.currentThread();
                    mc.level = new Object();
                    FakeMcWithHud.INST = mc;
                    System.setProperty("bench.probe.warmup", "1");
                    System.setProperty("bench.probe.frames", "2");
                    System.setProperty("bench.probe.settle", "1");
                    System.setProperty("bench.probe.world", "blood_bench");
                    System.setProperty("bench.probe.hideHud", "true");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", out.toString());
                    System.setProperty("bench.probe.quit", "false");
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc.options.hideGui, "hideGui must be set true");
                    check(!mc.gameRenderer.renderHand, "renderHand must be set false");
                    check(mc.gameRenderer.setCalls == 1, "setRenderHand called once, got " + mc.gameRenderer.setCalls);
                    String j = Files.readString(out, StandardCharsets.UTF_8);
                    check(j.contains("\"hud_hidden\":true") && j.contains("\"hand_hidden\":true"),
                        "trial.json records hud_hidden/hand_hidden true: " + j);

                    // 2. hideHand only (hideHud=false)
                    Path outHand = tmp.resolve("hud-hand-only.json");
                    FakeMcWithHud mc2 = new FakeMcWithHud();
                    mc2.gameThread = Thread.currentThread();
                    mc2.level = new Object();
                    FakeMcWithHud.INST = mc2;
                    System.setProperty("bench.probe.hideHud", "false");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", outHand.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(!mc2.options.hideGui, "hideGui stays false when hideHud=false");
                    check(!mc2.gameRenderer.renderHand, "renderHand becomes false when hideHand=true");
                    String j2 = Files.readString(outHand, StandardCharsets.UTF_8);
                    check(j2.contains("\"hud_hidden\":false") && j2.contains("\"hand_hidden\":true"),
                        "trial.json records hand-only hidden: " + j2);

                    // 3. Both false (default)
                    Path outNone = tmp.resolve("hud-none.json");
                    FakeMcWithHud mc3 = new FakeMcWithHud();
                    mc3.gameThread = Thread.currentThread();
                    mc3.level = new Object();
                    FakeMcWithHud.INST = mc3;
                    System.clearProperty("bench.probe.hideHud");
                    System.clearProperty("bench.probe.hideHand");
                    System.setProperty("bench.probe.out", outNone.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(!mc3.options.hideGui && mc3.gameRenderer.renderHand && mc3.gameRenderer.setCalls == 0,
                        "default leaves HUD and hand untouched");
                    String j3 = Files.readString(outNone, StandardCharsets.UTF_8);
                    check(j3.contains("\"hud_hidden\":false") && j3.contains("\"hand_hidden\":false"),
                        "trial.json records hud_hidden/hand_hidden false: " + j3);

                    // 4. MC 26.1.2-style class without GameRenderer.setRenderHand: hideGui hides both
                    Path out26 = tmp.resolve("hud-no-toggle.json");
                    FakeMcNoHandToggle mc4 = new FakeMcNoHandToggle();
                    mc4.level = new Object();
                    FakeMcNoHandToggle.INST = mc4;
                    System.setProperty("bench.probe.hideHud", "true");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", out26.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcNoHandToggle.class.getName(), FakeMcNoHandToggle.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc4.options.hideGui, "hideGui set true when no separate hand toggle");
                    String j4 = Files.readString(out26, StandardCharsets.UTF_8);
                    check(j4.contains("\"hud_hidden\":true") && j4.contains("\"hand_hidden\":true"),
                        "hideGui counts for both hud_hidden and hand_hidden when setRenderHand absent: " + j4);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcWithHud.INST = null;
            FakeMcNoHandToggle.INST = null;
            clearProbeProps();
        }
    }

    public static final class SyntheticTarget {
        public static int calls;
        public static boolean swapBool(long w) { calls++; return w != 0L; }
    }

    private static void testSyntheticClassfilePatchAndVerify() throws Exception {
        byte[] orig;
        try (InputStream in = SyntheticTarget.class.getResourceAsStream("BenchProbeSelfTest$SyntheticTarget.class")) {
            orig = in.readAllBytes();
        }
        byte[] patched = BenchProbeAgent.patchStatic(orig, "swapBool", "(J)Z", "onSdl");
        check(patched != null, "patched SyntheticTarget.swapBool");
        check(ClassFile.of().verify(patched).isEmpty(), "patched SyntheticTarget verifies");
        check(BenchProbeAgent.patchStatic(patched, "swapBool", "(J)Z", "onSdl") == null, "patchStatic is idempotent");

        ClassLoader cl = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(SyntheticTarget.class.getName())) {
                    Class<?> c = defineClass(name, patched, 0, patched.length);
                    if (resolve) resolveClass(c);
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> reloaded = cl.loadClass(SyntheticTarget.class.getName());
        Method m = reloaded.getMethod("swapBool", long.class);
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "2");
        System.setProperty("bench.probe.out", "");
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        check(Boolean.FALSE.equals(m.invoke(null, 0L)), "return value false preserved");
        check(Boolean.TRUE.equals(m.invoke(null, 0L)) == false, "0L stays false");
        check(((Boolean) m.invoke(null, 99L)).booleanValue(), "return value true preserved");
        check(reloaded.getField("calls").getInt(null) == 3, "original method invoked 3 times");
        check(BenchProbeAgent.Hook.count == 2, "hook recorded 2 deltas");
    }

    private static Path prismRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.isBlank()) return Path.of(env);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) return Path.of(appData, "PrismLauncher");
            String userHome = System.getProperty("user.home", "");
            if (!userHome.isBlank()) return Path.of(userHome, "AppData", "Roaming", "PrismLauncher");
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

    private static void testRealPrismClasses() throws Exception {
        Path libs = prismRoot().resolve("libraries");
        String lwjgl333 = libs.resolve("org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar").toString();
        String lwjgl341 = libs.resolve("org/lwjgl/lwjgl/3.4.1-unsafe/lwjgl-3.4.1-unsafe.jar").toString();
        String lwjgl343 = libs.resolve("org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar").toString();
        String[][] cases = {
            { libs.resolve("org/lwjgl/lwjgl-glfw/3.3.3/lwjgl-glfw-3.3.3.jar").toString(), lwjgl333, "org/lwjgl/glfw/GLFW.class", "org/lwjgl/glfw/GLFW", "glfwSwapBuffers", "(J)V", "onGlfw", "strict" },
            { libs.resolve("org/lwjgl/lwjgl-glfw/3.4.1/lwjgl-glfw-3.4.1.jar").toString(), lwjgl341, "org/lwjgl/glfw/GLFW.class", "org/lwjgl/glfw/GLFW", "glfwSwapBuffers", "(J)V", "onGlfw", "strict" },
            { libs.resolve("org/lwjgl/lwjgl-sdl/3.4.3/lwjgl-sdl-3.4.3.jar").toString(), lwjgl343, "org/lwjgl/sdl/SDLVideo.class", "org/lwjgl/sdl/SDLVideo", "SDL_GL_SwapWindow", "(J)Z", "onSdl", "strict" },
            { libs.resolve("org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar").toString(), null, "org/lwjgl/opengl/Display.class", "org/lwjgl/opengl/Display", "swapBuffers", "()V", "onDisplay", "diff" },
            { libs.resolve("com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar").toString(), lwjgl341, "com/mojang/blaze3d/systems/RenderSystem.class", null, "flipFrame", "(J)V", "onGlfw", "diff" },
            { libs.resolve("com/mojang/minecraft/26.1.2/minecraft-26.1.2-client.jar").toString(), lwjgl341, "com/mojang/blaze3d/systems/RenderSystem.class", null, "pollEvents", "()V", "onDisplay", "diff" },
        };
        int verified = 0;
        for (String[] c : cases) {
            Path p = Paths.get(c[0]);
            if (!Files.isRegularFile(p)) continue;
            List<java.net.URL> urls = new ArrayList<>();
            urls.add(p.toUri().toURL());
            if (c[1] != null && Files.isRegularFile(Paths.get(c[1]))) urls.add(Paths.get(c[1]).toUri().toURL());
            try (var ucl = new java.net.URLClassLoader(urls.toArray(new java.net.URL[0]), BenchProbeSelfTest.class.getClassLoader());
                 JarFile jf = new JarFile(p.toFile())) {
                ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                    .orElse(ClassHierarchyResolver.defaultResolver())
                    .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
                ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
                JarEntry je = jf.getJarEntry(c[2]);
                check(je != null, "entry present: " + c[2] + " in " + p.getFileName());
                byte[] orig = jf.getInputStream(je).readAllBytes();
                byte[] patched = c[3] != null
                    ? BenchProbeAgent.transformClass(c[3], orig)
                    : BenchProbeAgent.patchStatic(orig, c[4], c[5], c[6]);
                check(patched != null, "patched " + p.getFileName() + "!" + c[2]);
                // Confirm both renamed original and wrapper exist in patched ClassModel
                ClassModel pm = cf.parse(patched);
                boolean hasOrig = false, hasWrap = false;
                for (MethodModel mm : pm.methods()) {
                    String mn = mm.methodName().stringValue(), md = mm.methodType().stringValue();
                    if (md.equals(c[5]) && mn.equals("$$probe$" + c[4])) hasOrig = true;
                    if (md.equals(c[5]) && mn.equals(c[4])) hasWrap = true;
                }
                check(hasOrig && hasWrap, "wrapper + renamed original present in " + p.getFileName());
                var patchedErrs = cf.verify(patched).stream().map(Throwable::getMessage).toList();
                if ("strict".equals(c[7])) {
                    check(patchedErrs.isEmpty(), "ClassFile.verify failed for " + p.getFileName() + "!" + c[2] + ": " + patchedErrs);
                } else {
                    var origErrs = cf.verify(orig).stream().map(Throwable::getMessage).toList();
                    check(patchedErrs.equals(origErrs), "ClassFile.verify introduced errors in " + p.getFileName() + ": orig=" + origErrs + " patched=" + patchedErrs);
                    for (String e : patchedErrs) {
                        check(!e.contains(c[4]), "verify error mentions patched method " + c[4] + ": " + e);
                    }
                }
                check(BenchProbeAgent.patchStatic(patched, c[4], c[5], c[6]) == null, "idempotent on " + p.getFileName());
                verified++;
            }
        }
        System.out.println("[BenchProbeSelfTest] verified " + verified + "/" + cases.length + " real PrismLauncher JAR classes");
    }

    private static void clearProbeProps() {
        System.clearProperty("bench.probe.verifyPng");
        System.clearProperty("bench.probe.delayFrames");
        System.clearProperty("bench.probe.settle");
        System.clearProperty("bench.probe.waitWorld");
        System.clearProperty("bench.probe.world");
        System.clearProperty("bench.probe.hideHud");
        System.clearProperty("bench.probe.hideHand");
    }

    private static byte[] parseAndVerifyPng(byte[] png, int expW, int expH) throws Exception {
        byte[] sig = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };
        check(png != null && png.length >= sig.length + 25 + 12, "PNG minimum length");
        for (int i = 0; i < sig.length; i++) {
            check(png[i] == sig[i], "PNG signature byte " + i);
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(png, sig.length, png.length - sig.length));
        int pos = sig.length;
        boolean sawIhdr = false, sawIend = false;
        ByteArrayOutputStream idatAll = new ByteArrayOutputStream();
        CRC32 crc = new CRC32();
        while (pos < png.length) {
            check(!sawIend, "no trailing chunks after IEND");
            int len = in.readInt();
            check(len >= 0 && pos + 12L + len <= png.length, "chunk length in bounds: " + len);
            byte[] type = new byte[4];
            in.readFully(type);
            byte[] data = new byte[len];
            if (len > 0) in.readFully(data);
            int storedCrc = in.readInt();
            pos += 12 + len;
            String tag = new String(type, StandardCharsets.ISO_8859_1);
            crc.reset();
            crc.update(type);
            if (len > 0) crc.update(data);
            check((int) crc.getValue() == storedCrc, "CRC-32 mismatch for chunk " + tag);
            if (!sawIhdr) {
                check("IHDR".equals(tag) && len == 13, "first chunk is 13-byte IHDR, got " + tag + " len=" + len);
                DataInputStream ih = new DataInputStream(new ByteArrayInputStream(data));
                check(ih.readInt() == expW, "IHDR width == " + expW);
                check(ih.readInt() == expH, "IHDR height == " + expH);
                check(ih.readUnsignedByte() == 8, "IHDR bitDepth == 8");
                check(ih.readUnsignedByte() == 6, "IHDR colorType == 6 (RGBA)");
                check(ih.readUnsignedByte() == 0, "IHDR compression == 0");
                check(ih.readUnsignedByte() == 0, "IHDR filter == 0");
                check(ih.readUnsignedByte() == 0, "IHDR interlace == 0");
                sawIhdr = true;
            } else if ("IDAT".equals(tag)) {
                idatAll.write(data);
            } else if ("IEND".equals(tag)) {
                check(len == 0, "IEND length == 0");
                check(storedCrc == 0xAE426082, "IEND CRC matches RFC 2083");
                sawIend = true;
            }
        }
        check(sawIhdr && sawIend && pos == png.length, "PNG ends cleanly at IEND");
        byte[] compressed = idatAll.toByteArray();
        check(compressed.length > 0, "IDAT payload non-empty");
        int rowBytes = expW * 4;
        byte[] inflated = new byte[(rowBytes + 1) * expH];
        Inflater inf = new Inflater();
        try {
            inf.setInput(compressed);
            int off = 0;
            while (!inf.finished() && off < inflated.length) {
                int n = inf.inflate(inflated, off, inflated.length - off);
                if (n == 0) {
                    check(!inf.needsDictionary() && !inf.needsInput(), "Inflater stalled before end of stream");
                    break;
                }
                off += n;
            }
            byte[] extra = new byte[1];
            int trailing = inf.inflate(extra);
            check(trailing == 0 && inf.finished(), "Inflater finished with no trailing uncompressed bytes");
            check(off == inflated.length, "inflated byte count == " + inflated.length + ", got " + off);
        } finally {
            inf.end();
        }
        byte[] topDown = new byte[rowBytes * expH];
        for (int y = 0; y < expH; y++) {
            int srcOff = y * (rowBytes + 1);
            check(inflated[srcOff] == 0, "scanline " + y + " filter byte == 0");
            System.arraycopy(inflated, srcOff + 1, topDown, y * rowBytes, rowBytes);
        }
        return topDown;
    }

    private static byte[] makePatternRgba(int w, int h) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                out[i] = (byte) ((x * 53 + y * 17 + 129) & 0xFF);
                out[i + 1] = (byte) ((x * 29 + y * 97 + 11) & 0xFF);
                out[i + 2] = (byte) ((x * 71 + y * 41 + 200) & 0xFF);
                out[i + 3] = (byte) ((y == 0 && x == 0) ? 0 : (y == h - 1 && x == w - 1) ? 255 : 128 + x);
            }
        }
        return out;
    }

    private static void assertVerticallyFlipped(byte[] bottomUp, byte[] topDown, int w, int h) {
        int rowBytes = w * 4;
        for (int py = 0; py < h; py++) {
            int srcY = h - 1 - py;
            for (int bx = 0; bx < rowBytes; bx++) {
                byte exp = bottomUp[srcY * rowBytes + bx];
                byte got = topDown[py * rowBytes + bx];
                check(got == exp, "pixel mismatch at pngRow=" + py + " byte=" + bx + " exp=" + (exp & 0xFF) + " got=" + (got & 0xFF));
            }
        }
    }

    private static void testPngEncoderRoundTrip() throws Exception {
        int[][] sizes = { { 1, 1 }, { 5, 3 }, { 2, 4 } };
        for (int[] sz : sizes) {
            int w = sz[0], h = sz[1];
            byte[] bottomUp = makePatternRgba(w, h);
            byte[] png = BenchProbeAgent.Hook.encodeRgbaPng(bottomUp, w, h);
            byte[] topDown = parseAndVerifyPng(png, w, h);
            assertVerticallyFlipped(bottomUp, topDown, w, h);
        }
        // Direct ByteBuffer with non-zero starting position must be preserved and flipped identically
        int w = 5, h = 3;
        byte[] bottomUp = makePatternRgba(w, h);
        ByteBuffer direct = ByteBuffer.allocateDirect(bottomUp.length + 16);
        ((Buffer) direct).position(7);
        direct.put(bottomUp);
        ((Buffer) direct).position(7);
        byte[] directPng = BenchProbeAgent.Hook.encodeRgbaPng(direct, w, h);
        check(direct.position() == 7, "encodeRgbaPng preserves ByteBuffer position");
        assertVerticallyFlipped(bottomUp, parseAndVerifyPng(directPng, w, h), w, h);

        boolean threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng((byte[]) null, 2, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects null buffer");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[16], 0, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects zero width");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[16], 2, -1); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects negative height");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[15], 2, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects truncated buffer");
    }

    private static void testJsonEscape() {
        check("null".equals(BenchProbeAgent.Hook.jsonEscape(null)), "jsonEscape(null)");
        check("\"\"".equals(BenchProbeAgent.Hook.jsonEscape("")), "jsonEscape empty");
        check("\"Apple M4\"".equals(BenchProbeAgent.Hook.jsonEscape("Apple M4")), "jsonEscape plain");
        check("\"4.6.0 / PCIe\"".equals(BenchProbeAgent.Hook.jsonEscape("4.6.0 / PCIe")), "jsonEscape slash");
        String raw = "NVIDIA \"RTX\" 3080\\PCIe\b\f\n\r\t\u0000\u0007\u001f";
        String exp = "\"NVIDIA \\\"RTX\\\" 3080\\\\PCIe\\b\\f\\n\\r\\t\\u0000\\u0007\\u001f\"";
        String got = BenchProbeAgent.Hook.jsonEscape(raw);
        check(exp.equals(got), "jsonEscape special chars: got=" + got);
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(b & 0xFF)));
        return sb.toString();
    }

    private static Path compileMockGl11(Path tmp) throws Exception {
        Path srcDir = tmp.resolve("mock-gl-src/org/lwjgl/opengl");
        Path clsDir = tmp.resolve("mock-gl-cls");
        Files.createDirectories(srcDir);
        Files.createDirectories(clsDir);
        Path src = srcDir.resolve("GL11.java");
        String code = """
            package org.lwjgl.opengl;
            import java.nio.ByteBuffer;
            public final class GL11 {
                public static String vendor = "Acme \\"GPU\\"\\\\Lab";
                public static String renderer = "RTX 5070 Ti / \\"Test\\"\\nLine";
                public static String version = "4.6.0 \\"Core\\"\\\\1";
                public static int getStringCalls;
                public static boolean failGetStringOnce;
                public static int packAlign = 8;
                public static int packRowLen = 13;
                public static int packSkipRows = 2;
                public static int packSkipPix = 3;
                public static int readBuffer = 0x0405;
                public static int alignAtRead = -1;
                public static int rowLenAtRead = -1;
                public static int readBufAtRead = -1;
                public static boolean directAtRead;
                public static int readCalls;
                public static boolean throwOnRead;
                public static int errorAfterRead;
                public static int currentError;
                public static byte[] pixels = new byte[0];
                public static void reset() {
                    getStringCalls = 0; failGetStringOnce = false;
                    packAlign = 8; packRowLen = 13; packSkipRows = 2; packSkipPix = 3; readBuffer = 0x0405;
                    alignAtRead = -1; rowLenAtRead = -1; readBufAtRead = -1; directAtRead = false;
                    readCalls = 0; throwOnRead = false; errorAfterRead = 0; currentError = 0;
                }
                public static String glGetString(int name) {
                    getStringCalls++;
                    if (failGetStringOnce) {
                        failGetStringOnce = false;
                        throw new IllegalStateException("No OpenGL context current");
                    }
                    if (name == 0x1F00) return vendor;
                    if (name == 0x1F01) return renderer;
                    if (name == 0x1F02) return version;
                    return null;
                }
                public static int glGetInteger(int pname) {
                    if (pname == 0x0D05) return packAlign;
                    if (pname == 0x0D02) return packRowLen;
                    if (pname == 0x0D03) return packSkipRows;
                    if (pname == 0x0D04) return packSkipPix;
                    if (pname == 0x0C02) return readBuffer;
                    return 0;
                }
                public static void glPixelStorei(int pname, int param) {
                    if (pname == 0x0D05) packAlign = param;
                    else if (pname == 0x0D02) packRowLen = param;
                    else if (pname == 0x0D03) packSkipRows = param;
                    else if (pname == 0x0D04) packSkipPix = param;
                }
                public static void glReadBuffer(int mode) { readBuffer = mode; }
                public static int glGetError() { int e = currentError; currentError = 0; return e; }
                public static void glReadPixels(int x, int y, int w, int h, int fmt, int type, ByteBuffer buf) {
                    readCalls++;
                    alignAtRead = packAlign;
                    rowLenAtRead = packRowLen;
                    readBufAtRead = readBuffer;
                    directAtRead = buf != null && buf.isDirect();
                    if (x != 0 || y != 0 || fmt != 0x1908 || type != 0x1401) throw new IllegalArgumentException("bad glReadPixels args");
                    if (throwOnRead) throw new RuntimeException("simulated read failure");
                    if (errorAfterRead != 0) { currentError = errorAfterRead; return; }
                    if (buf.remaining() < w * h * 4 || pixels.length < w * h * 4) throw new IllegalArgumentException("short pixel buffer");
                    ByteBuffer dup = buf.duplicate();
                    dup.put(pixels, 0, w * h * 4);
                }
            }
            """;
        Files.writeString(src, code, StandardCharsets.UTF_8);
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        check(jc != null, "System JavaCompiler available for mock GL11");
        int rc = jc.run(null, null, null, "--release", "8", "-Xlint:-options", "-d", clsDir.toString(), src.toString());
        check(rc == 0, "mock GL11 compiled cleanly");
        return clsDir;
    }

    private static void testGlInfoAndVerifyPngEndToEnd(Path tmp) throws Exception {
        check(BenchProbeAgent.transformClass("org/lwjgl/opengl/GL11", new byte[64]) == null, "GL11 bytecode untouched");
        Path clsDir = compileMockGl11(tmp);
        Path runDir = tmp.resolve("vpng-run");
        Files.createDirectories(runDir);
        int w = 5, h = 3;
        byte[] pattern = makePatternRgba(w, h);
        try (var mockCl = new java.net.URLClassLoader(new java.net.URL[] { clsDir.toUri().toURL() }, null)) {
            Class<?> gl = mockCl.loadClass("org.lwjgl.opengl.GL11");
            Method reset = gl.getMethod("reset");
            gl.getField("pixels").set(null, pattern);
            BenchProbeAgent.Hook.setGlLoader(mockCl);

            // 1. Happy path: first-frame GL info + final-frame verify.png + state restore
            reset.invoke(null);
            Path out = runDir.resolve("trial-ok.json");
            Path pngPath = runDir.resolve("verify..ok.png"); // double dot inside filename is allowed
            System.setProperty("bench.probe.warmup", "2");
            System.setProperty("bench.probe.frames", "4");
            System.setProperty("bench.probe.width", String.valueOf(w));
            System.setProperty("bench.probe.height", String.valueOf(h));
            System.setProperty("bench.probe.out", out.toString());
            System.setProperty("bench.probe.verifyPng", pngPath.toString());
            System.setProperty("bench.probe.quit", "false");
            System.setProperty("bench.probe.world", "");
            PrintStream origOut = System.out;
            ByteArrayOutputStream cap = new ByteArrayOutputStream();
            System.setOut(new PrintStream(cap, true, StandardCharsets.UTF_8));
            try {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 6; i++) {
                    BenchProbeAgent.Hook.onGlfw(0L);
                    check(!Files.exists(pngPath), "verifyPng not written before final frame " + i);
                }
                BenchProbeAgent.Hook.onGlfw(0L);
            } finally {
                System.setOut(origOut);
            }
            String stdout = cap.toString(StandardCharsets.UTF_8);
            check(stdout.contains("[BenchProbe] gl_renderer=RTX 5070 Ti / \"Test\" Line"), "stdout prints sanitized gl_renderer: " + stdout);
            check(gl.getField("getStringCalls").getInt(null) == 3, "glGetString called once per enum (3 total)");
            check(gl.getField("readCalls").getInt(null) == 1, "glReadPixels called exactly once");
            check(gl.getField("directAtRead").getBoolean(null), "glReadPixels received direct ByteBuffer");
            check(gl.getField("alignAtRead").getInt(null) == 1, "GL_PACK_ALIGNMENT set to 1 during read");
            check(gl.getField("rowLenAtRead").getInt(null) == 0, "GL_PACK_ROW_LENGTH set to 0 during read");
            check(gl.getField("readBufAtRead").getInt(null) == 0x0404, "GL_READ_BUFFER switched to GL_FRONT post-swap");
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored to 8");
            check(gl.getField("packRowLen").getInt(null) == 13, "GL_PACK_ROW_LENGTH restored to 13");
            check(gl.getField("packSkipRows").getInt(null) == 2, "GL_PACK_SKIP_ROWS restored to 2");
            check(gl.getField("packSkipPix").getInt(null) == 3, "GL_PACK_SKIP_PIXELS restored to 3");
            check(gl.getField("readBuffer").getInt(null) == 0x0405, "GL_READ_BUFFER restored to GL_BACK");
            check(Files.isRegularFile(pngPath), "verifyPng written atomically");
            byte[] pngBytes = Files.readAllBytes(pngPath);
            byte[] expectedOpaque = pattern.clone();
            for (int i = 3; i < expectedOpaque.length; i += 4) expectedOpaque[i] = (byte) 0xFF;
            byte[] decoded = parseAndVerifyPng(pngBytes, w, h);
            assertVerticallyFlipped(expectedOpaque, decoded, w, h);
            for (int i = 3; i < decoded.length; i += 4) {
                check((decoded[i] & 0xFF) == 255, "verifyPng alpha byte at " + i + " must be 255, got " + (decoded[i] & 0xFF));
            }
            String expSha = sha256Hex(pngBytes);
            String json = Files.readString(out, StandardCharsets.UTF_8);
            check(json.contains("\"gl_vendor\":\"Acme \\\"GPU\\\"\\\\Lab\""), "gl_vendor escaped: " + json);
            check(json.contains("\"gl_renderer\":\"RTX 5070 Ti / \\\"Test\\\"\\nLine\""), "gl_renderer escaped: " + json);
            check(json.contains("\"gl_version\":\"4.6.0 \\\"Core\\\"\\\\1\""), "gl_version escaped: " + json);
            check(json.contains("\"verify_png_written\":true"), "verify_png_written=true: " + json);
            check(json.contains("\"verify_png_sha256\":\"" + expSha + "\""), "verify_png_sha256 matches file: " + json);
            try (var ls = Files.list(runDir)) {
                check(ls.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "no leftover .tmp files");
            }

            // 2. Reject traversal ('..'), missing parent dir, and directory target cleanly without touching GL
            String[] badPaths = {
                runDir.toString() + File.separator + ".." + File.separator + "escape.png",
                "sub/../escape.png",
                "sub\\..\\escape.png",
                runDir.resolve("missing-parent/verify.png").toString(),
                runDir.toString(),
                runDir.toString() + File.separator + "bad\0name.png"
            };
            for (int bi = 0; bi < badPaths.length; bi++) {
                reset.invoke(null);
                Path badOut = runDir.resolve("trial-bad-" + bi + ".json");
                System.setProperty("bench.probe.warmup", "0");
                System.setProperty("bench.probe.frames", "2");
                System.setProperty("bench.probe.out", badOut.toString());
                System.setProperty("bench.probe.verifyPng", badPaths[bi]);
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                check(Files.isRegularFile(badOut), "trial.json still written for bad verifyPng " + bi);
                check(gl.getField("readCalls").getInt(null) == 0, "glReadPixels skipped for bad path " + bi);
                String bj = Files.readString(badOut, StandardCharsets.UTF_8);
                check(bj.contains("\"verify_png_written\":false"), "verify_png_written=false for bad path " + bi);
                check(bj.contains("\"verify_png_sha256\":null"), "verify_png_sha256=null for bad path " + bi);
            }
            check(!Files.exists(tmp.resolve("escape.png")), "traversal path did not create file");

            // 3. Exception during glReadPixels restores GL state and does not crash trial
            reset.invoke(null);
            gl.getField("throwOnRead").setBoolean(null, true);
            Path errPng = runDir.resolve("should-not-exist-throw.png");
            Path errOut = runDir.resolve("trial-throw.json");
            System.setProperty("bench.probe.out", errOut.toString());
            System.setProperty("bench.probe.verifyPng", errPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored after exception");
            check(gl.getField("readBuffer").getInt(null) == 0x0405, "GL_READ_BUFFER restored after exception");
            check(!Files.exists(errPng), "no PNG written after exception");
            String ej = Files.readString(errOut, StandardCharsets.UTF_8);
            check(ej.contains("\"verify_png_written\":false") && ej.contains("\"verify_png_sha256\":null"), "throw trial JSON flags false/null");

            // 4. GL error during glReadPixels aborts write and restores GL state
            reset.invoke(null);
            gl.getField("errorAfterRead").setInt(null, 0x0502);
            Path glErrPng = runDir.resolve("should-not-exist-glerr.png");
            Path glErrOut = runDir.resolve("trial-glerr.json");
            System.setProperty("bench.probe.out", glErrOut.toString());
            System.setProperty("bench.probe.verifyPng", glErrPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored after GL error");
            check(!Files.exists(glErrPng), "no PNG written after GL error");
            String gj = Files.readString(glErrOut, StandardCharsets.UTF_8);
            check(gj.contains("\"verify_png_written\":false") && gj.contains("\"verify_png_sha256\":null"), "GL error trial JSON flags false/null");

            // 5. Deferred GL context on frame 1 retries once in finish()
            reset.invoke(null);
            gl.getField("failGetStringOnce").setBoolean(null, true);
            Path defOut = runDir.resolve("trial-deferred.json");
            System.setProperty("bench.probe.out", defOut.toString());
            System.clearProperty("bench.probe.verifyPng");
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            String dj = Files.readString(defOut, StandardCharsets.UTF_8);
            check(dj.contains("\"gl_vendor\":\"Acme \\\"GPU\\\"\\\\Lab\""), "deferred GL info populated in finish(): " + dj);

            // 6. All-zero framebuffer alpha (vanilla 1.21.1 on Metal/GL) becomes opaque 255 in verify.png
            reset.invoke(null);
            byte[] zeroAlpha = pattern.clone();
            for (int i = 3; i < zeroAlpha.length; i += 4) zeroAlpha[i] = 0;
            gl.getField("pixels").set(null, zeroAlpha);
            Path zaPng = runDir.resolve("verify-zero-alpha.png");
            Path zaOut = runDir.resolve("trial-zero-alpha.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", zaOut.toString());
            System.setProperty("bench.probe.verifyPng", zaPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            byte[] zaDecoded = parseAndVerifyPng(Files.readAllBytes(zaPng), w, h);
            assertVerticallyFlipped(expectedOpaque, zaDecoded, w, h);
        } finally {
            BenchProbeAgent.Hook.setGlLoader(null);
            clearProbeProps();
        }
    }
}
