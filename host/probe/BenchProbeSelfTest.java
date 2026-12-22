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
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.regex.*;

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
            testSyntheticClassfilePatchAndVerify();
            testRealPrismClasses();
            System.out.println("[BenchProbeSelfTest] ALL " + passed + " CHECKS PASSED");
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
}
