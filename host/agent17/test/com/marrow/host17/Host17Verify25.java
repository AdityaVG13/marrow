package com.marrow.host17;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.constant.ClassDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static java.lang.constant.ConstantDescs.CD_Object;

/**
 * Java 25 verifier using {@link ClassFile#verify(byte[])} to validate:
 * <ul>
 *   <li>All patched real vanilla Minecraft 1.7.10 classes (normal + headless {@code bao})
 *       at both native major 50 and strict major 51 (no inference fallback),</li>
 *   <li>All 4 generated 1.7.10 proxy subclasses against the real 1.7.10 hierarchy,</li>
 *   <li>All classes in {@code marrow-agent17.jar} and {@code marrow-bridge17.jar}
 *       for bytecode major version 52 and zero external dependencies.</li>
 * </ul>
 */
public final class Host17Verify25 {
    private static final String[] MC_1710_LIBS = {
        "org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar",
        "org/lwjgl/lwjgl/lwjgl_util/2.9.4-nightly-20150209/lwjgl_util-2.9.4-nightly-20150209.jar",
        "com/google/guava/guava/17.0/guava-17.0.jar",
        "com/google/guava/guava/15.0/guava-15.0.jar",
        "com/google/code/gson/gson/2.2.4/gson-2.2.4.jar",
        "io/netty/netty-all/4.0.10.Final/netty-all-4.0.10.Final.jar",
        "com/mojang/netty/1.8.8/netty-1.8.8.jar",
        "com/mojang/authlib/1.5.21/authlib-1.5.21.jar",
        "com/mojang/realms/1.3.5/realms-1.3.5.jar",
        "org/apache/logging/log4j/log4j-api/2.0-beta9-fixed/log4j-api-2.0-beta9-fixed.jar",
        "org/apache/logging/log4j/log4j-core/2.0-beta9-fixed/log4j-core-2.0-beta9-fixed.jar",
        "commons-io/commons-io/2.4/commons-io-2.4.jar",
        "org/apache/commons/commons-lang3/3.1/commons-lang3-3.1.jar",
        "commons-codec/commons-codec/1.9/commons-codec-1.9.jar",
        "org/apache/commons/commons-compress/1.8.1/commons-compress-1.8.1.jar",
        "net/sf/trove4j/trove4j/3.0.3/trove4j-3.0.3.jar",
        "java3d/vecmath/1.3.1/vecmath-1.3.1.jar",
        "com/ibm/icu/icu4j-core-mojang/51.2/icu4j-core-mojang-51.2.jar",
        "net/sf/jopt-simple/jopt-simple/4.5/jopt-simple-4.5.jar",
        "tv/twitch/twitch/5.16/twitch-5.16.jar",
        "com/paulscode/codecjorbis/20101023/codecjorbis-20101023.jar",
        "com/paulscode/codecwav/20101023/codecwav-20101023.jar",
        "com/paulscode/libraryjavasound/20101123/libraryjavasound-20101123.jar",
        "com/paulscode/librarylwjglopenal/20100824/librarylwjglopenal-20100824.jar",
        "com/paulscode/soundsystem/20120107/soundsystem-20120107.jar"
    };

    private static int passed;
    private static int failed;

    private Host17Verify25() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("Usage: Host17Verify25 <mc-1.7.10.jar> <prism-libraries-dir> <bridge17.jar> <agent17.jar>");
            System.exit(2);
        }
        Path mcJar = Paths.get(args[0]);
        Path libsDir = Paths.get(args[1]);
        Path bridgeJar = Paths.get(args[2]);
        Path agentJar = Paths.get(args[3]);

        auditJarBytecodeAndDeps(bridgeJar);
        auditJarBytecodeAndDeps(agentJar);

        if (!Files.isRegularFile(mcJar)) {
            System.out.println("[Host17Verify25] SKIP real 1.7.10 jar (not found): " + mcJar);
            finish();
            return;
        }

        List<Path> jarPaths = new ArrayList<>();
        jarPaths.add(mcJar);
        jarPaths.add(bridgeJar);
        jarPaths.add(agentJar);
        if (Files.isDirectory(libsDir)) {
            for (String rel : MC_1710_LIBS) {
                Path p = libsDir.resolve(rel);
                if (Files.isRegularFile(p)) {
                    jarPaths.add(p);
                }
            }
        }
        System.out.println("[Host17Verify25] hierarchy jars loaded: " + jarPaths.size());

        try (JarHierarchyResolver jarResolver = new JarHierarchyResolver(jarPaths)) {
            ClassHierarchyResolver chr = ClassHierarchyResolver.defaultResolver()
                .orElse(jarResolver)
                .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(CD_Object));
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));

            // 1. Verify all 10 patched real vanilla 1.7.10 classes + expected injected symbols.
            String[][] targets = {
                { "bao", "onInit", "onFrameBegin", "onHud", "onFrameEnd", "onTick", "onResize", "onShutdown" },
                { "blt", "onScreenOverlay", "onWorldPre", "onWorldPost", "onFogColor" },
                { "aji", "onRegisterBlocks" },
                { "adb", "onRegisterItems" },
                { "brg", "onReloadResources" },
                { "apx", "onChunkLoad", "onChunkUnload" },
                { "net/minecraft/server/MinecraftServer", "onServerTick", "onWorldEvent" },
                { "oi", "onPlayerJoin", "onPlayerLeave" },
                { "mx", "onBlockInteract" },
                { "z", "onCommandExec" }
            };
            MarrowAgent17.Transformer17 tr = new MarrowAgent17.Transformer17(null, null, false);
            for (String[] spec : targets) {
                String cls = spec[0];
                byte[] orig = jarResolver.readRaw(cls + ".class");
                check(orig != null, "found " + cls + " in 1.7.10 jar");
                if (orig == null) {
                    continue;
                }
                byte[] patched = tr.applyTransform(cls, orig);
                check(patched != null && patched.length > orig.length,
                    "patched " + cls + " (" + orig.length + " -> " + (patched != null ? patched.length : -1) + " B)");
                if (patched == null) {
                    continue;
                }
                String latin = new String(patched, StandardCharsets.ISO_8859_1);
                for (int i = 1; i < spec.length; i++) {
                    check(latin.contains(spec[i]), cls + " contains hook " + spec[i]);
                }
                List<VerifyError> errs50 = cf.verify(patched);
                check(errs50.isEmpty(), "ClassFile.verify(" + cls + ", v50)" + fmtErr(errs50));
                byte[] strict51 = patched.clone();
                strict51[6] = 0; strict51[7] = 51;
                List<VerifyError> errs51 = cf.verify(strict51);
                check(errs51.isEmpty(), "ClassFile.verify(" + cls + ", strict v51)" + fmtErr(errs51));
            }

            // 2. Verify bao in headless=true mode injects onBeforeDisplayCreate cleanly.
            MarrowAgent17.Transformer17 trHeadless = new MarrowAgent17.Transformer17(null, null, true);
            byte[] baoOrig = jarResolver.readRaw("bao.class");
            byte[] baoHeadless = trHeadless.applyTransform("bao", baoOrig);
            check(baoHeadless != null && new String(baoHeadless, StandardCharsets.ISO_8859_1).contains("onBeforeDisplayCreate"),
                "bao headless contains onBeforeDisplayCreate");
            if (baoHeadless != null) {
                List<VerifyError> errs50 = cf.verify(baoHeadless);
                check(errs50.isEmpty(), "ClassFile.verify(bao headless, v50)" + fmtErr(errs50));
                byte[] strict51 = baoHeadless.clone();
                strict51[6] = 0; strict51[7] = 51;
                List<VerifyError> errs51 = cf.verify(strict51);
                check(errs51.isEmpty(), "ClassFile.verify(bao headless, strict v51)" + fmtErr(errs51));
            }

            // 3. Verify all 4 generated 1.7.10 subclasses against real 1.7.10 hierarchy.
            Map<String, byte[]> gens = new HashMap<>();
            gens.put("MarrowProxyBlock17", ClassFilePatcher.generateProxyBlock17());
            gens.put("MarrowProxyItem17", ClassFilePatcher.generateProxyItem17());
            gens.put("MarrowProxyBlockItem17", ClassFilePatcher.generateProxyBlockItem17());
            gens.put("MarrowCursorScreen17", ClassFilePatcher.generateCursorScreen17());
            for (Map.Entry<String, byte[]> e : gens.entrySet()) {
                List<VerifyError> errs = cf.verify(e.getValue());
                check(errs.isEmpty(), "ClassFile.verify(" + e.getKey() + ")" + fmtErr(errs));
            }
        }
        finish();
    }

    private static String fmtErr(List<VerifyError> errs) {
        if (errs.isEmpty()) {
            return "";
        }
        return ": " + errs.get(0).getMessage().split("\n")[0];
    }

    private static void auditJarBytecodeAndDeps(Path jarPath) throws IOException {
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> en = jf.entries();
            int count = 0;
            while (en.hasMoreElements()) {
                JarEntry je = en.nextElement();
                if (!je.getName().endsWith(".class")) {
                    continue;
                }
                count++;
                byte[] bytes;
                try (InputStream in = jf.getInputStream(je)) {
                    bytes = in.readAllBytes();
                }
                int major = ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF);
                check(major == 52, je.getName() + " major==52 (got " + major + ")");
                ClassModel cm = ClassFile.of().parse(bytes);
                for (PoolEntry pe : cm.constantPool()) {
                    if (pe instanceof ClassEntry ce) {
                        String nm = ce.asInternalName();
                        if (nm.startsWith("[")) {
                            continue;
                        }
                        boolean ok = nm.startsWith("java/") || nm.startsWith("com/marrow/");
                        check(ok, je.getName() + " allowed ref: " + nm);
                    }
                }
            }
            check(count > 0, jarPath.getFileName() + " has classes (" + count + ")");
        }
    }

    private static final class JarHierarchyResolver implements ClassHierarchyResolver, AutoCloseable {
        private final List<JarFile> jars = new ArrayList<>();
        private final Map<ClassDesc, ClassHierarchyInfo> cache = new HashMap<>();

        JarHierarchyResolver(List<Path> paths) throws IOException {
            for (Path p : paths) {
                if (Files.isRegularFile(p)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
        }

        byte[] readRaw(String entry) {
            for (JarFile jf : jars) {
                JarEntry je = jf.getJarEntry(entry);
                if (je != null) {
                    try (InputStream in = jf.getInputStream(je)) {
                        return in.readAllBytes();
                    } catch (IOException ignored) {
                    }
                }
            }
            return null;
        }

        @Override
        public ClassHierarchyInfo getClassInfo(ClassDesc cd) {
            if (!cd.isClassOrInterface()) {
                return null;
            }
            if (cache.containsKey(cd)) {
                return cache.get(cd);
            }
            String desc = cd.descriptorString();
            String internal = desc.substring(1, desc.length() - 1);
            byte[] raw = readRaw(internal + ".class");
            if (raw == null) {
                cache.put(cd, null);
                return null;
            }
            ClassModel cm = ClassFile.of().parse(raw);
            ClassHierarchyInfo info;
            if ((cm.flags().flagsMask() & ClassFile.ACC_INTERFACE) != 0) {
                info = ClassHierarchyResolver.ClassHierarchyInfo.ofInterface();
            } else {
                ClassDesc sup = cm.superclass().map(ClassEntry::asSymbol).orElse(CD_Object);
                info = ClassHierarchyResolver.ClassHierarchyInfo.ofClass(sup);
            }
            cache.put(cd, info);
            return info;
        }

        @Override
        public void close() {
            for (JarFile jf : jars) {
                try {
                    jf.close();
                } catch (IOException ignored) {
                }
            }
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

    private static void finish() {
        System.out.println("[Host17Verify25] " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }
}
