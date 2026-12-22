package com.marrow.hostcore;

import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.CodeSource;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.jar.JarFile;

/**
 * Unified pure Java 8 {@code -javaagent} entrypoint for Marrow across Minecraft
 * 1.7.10, 1.21.1, and 26.1.2 (Java 8..21 JNI and Java 22+ FFM via multi-release JAR).
 *
 * <p>Kept strictly free of static references to {@code com.marrow.bridge.*} so
 * {@link #premain(String, Instrumentation)} appends {@code marrow-bridge-core.jar}
 * to the bootstrap classloader search path before any bridge class links.
 */
public final class HostCoreAgent {
    /** File name of the bootstrap bridge JAR paired with {@code marrow-agent-core.jar}. */
    public static final String BRIDGE_JAR_NAME = "marrow-bridge-core.jar";

    private static final String EMBEDDED_BRIDGE_RESOURCE = "/META-INF/" + BRIDGE_JAR_NAME;
    private static final String BRIDGE_CLASS_NAME = "com.marrow.bridge.MarrowBridge";
    private static final String BOOT_CLASS_NAME = "com.marrow.hostcore.HostCoreAgent$Boot";
    private static final byte[] EMPTY_BYTES = new byte[0];

    private static final String[] EXCLUDED_PREFIXES = {
        "java/",
        "javax/",
        "sun/",
        "jdk/",
        "com/sun/",
        "com/marrow/"
    };

    private HostCoreAgent() {}

    /** Standard JVM {@code -javaagent} startup entrypoint. */
    public static void premain(String args, Instrumentation inst) {
        try {
            Objects.requireNonNull(inst, "instrumentation");
            Path gameDir = resolveGameDir(parseAgentArgs(args));
            Path agentJar = locateAgentJar();
            ensureBridgeOnBootstrap(inst, agentJar, gameDir);
            Class<?> bootCls = Class.forName(BOOT_CLASS_NAME);
            bootCls.getMethod("install", Instrumentation.class, String.class, Path.class, Path.class)
                .invoke(null, inst, args, agentJar, gameDir);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            System.err.println("[Marrow] HostCoreAgent.premain failed: " + cause);
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            throw new IllegalStateException("HostCoreAgent.premain failed", cause);
        } catch (Throwable t) {
            System.err.println("[Marrow] HostCoreAgent.premain failed: " + t);
            if (t instanceof Error) {
                throw (Error) t;
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            throw new IllegalStateException("HostCoreAgent.premain failed", t);
        }
    }

    /** Dynamic JVM attach entrypoint. */
    public static void agentmain(String args, Instrumentation inst) {
        premain(args, inst);
    }

    /** CLI entrypoint supporting {@code --self-test} to verify hostcore initialization and print JSON status. */
    public static void main(String[] args) {
        boolean selfTest = false;
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if ("--self-test".equals(args[i])) {
                    selfTest = true;
                } else {
                    System.err.println("[Marrow] Unknown argument: " + args[i] + " (expected --self-test)");
                    System.exit(2);
                }
            }
        }
        if (!selfTest) {
            System.err.println("Usage: java -jar marrow-agent-core.jar --self-test");
            System.exit(2);
        }
        try {
            Class<?> bootCls = Class.forName(BOOT_CLASS_NAME);
            String json = (String) bootCls.getMethod("runSelfTest").invoke(null);
            System.out.println(json);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            System.err.println("[Marrow] self-test failed: " + cause);
            System.exit(1);
        } catch (Throwable t) {
            System.err.println("[Marrow] self-test failed: " + t);
            System.exit(1);
        }
    }

    private static void ensureBridgeOnBootstrap(Instrumentation inst, Path agentJar, Path gameDir) throws IOException {
        try {
            Class.forName(BRIDGE_CLASS_NAME, false, null);
            return;
        } catch (ClassNotFoundException notYetLoaded) {
            System.err.println("[Marrow] Appending " + BRIDGE_JAR_NAME + " to bootstrap classloader search");
        }
        Path bridgeJar = resolveBridgeJar(agentJar, gameDir);
        if (bridgeJar == null) {
            throw new IllegalStateException(
                BRIDGE_JAR_NAME + " not found beside agent JAR or at " + EMBEDDED_BRIDGE_RESOURCE
            );
        }
        // Per Instrumentation.appendToBootstrapClassLoaderSearch, leave JarFile open for the JVM.
        inst.appendToBootstrapClassLoaderSearch(new JarFile(bridgeJar.toFile()));
    }

    static Path locateAgentJar() {
        try {
            CodeSource cs = HostCoreAgent.class.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            return Paths.get(cs.getLocation().toURI());
        } catch (Throwable t) {
            System.err.println("[Marrow] Could not resolve agent JAR location: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            return null;
        }
    }

    static Path resolveBridgeJar(Path agentJar, Path gameDir) throws IOException {
        if (agentJar != null && agentJar.getParent() != null) {
            Path sibling = agentJar.getParent().resolve(BRIDGE_JAR_NAME);
            if (Files.isRegularFile(sibling)) {
                return sibling;
            }
        }
        try (InputStream in = HostCoreAgent.class.getResourceAsStream(EMBEDDED_BRIDGE_RESOURCE)) {
            if (in == null) {
                return null;
            }
            Path dir = gameDir.resolve(".marrow");
            Files.createDirectories(dir);
            Path dst = dir.resolve(BRIDGE_JAR_NAME);
            Path tmp = Files.createTempFile(dir, ".bridge-", ".jar.tmp");
            boolean moved = false;
            try {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, dst, StandardCopyOption.REPLACE_EXISTING);
                moved = true;
                return dst;
            } finally {
                if (!moved) {
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (IOException cleanupErr) {
                        System.err.println("[Marrow] Failed cleaning up temp bridge JAR: " + cleanupErr);
                    }
                }
            }
        }
    }

    private static Path resolveGameDir(Map<String, String> parsedArgs) {
        String raw = option("marrow.gamedir", parsedArgs, "gamedir");
        if (raw == null || raw.isEmpty()) {
            raw = System.getProperty("user.dir", ".");
        }
        return Paths.get(raw).toAbsolutePath();
    }

    static Map<String, String> parseAgentArgs(String args) {
        if (args == null || args.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> out = new HashMap<String, String>();
        String[] parts = args.split(",");
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i].trim();
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            if (eq > 0 && eq < part.length() - 1) {
                out.put(part.substring(0, eq).trim().toLowerCase(Locale.ROOT), part.substring(eq + 1).trim());
            } else {
                out.put(part.toLowerCase(Locale.ROOT), "true");
            }
        }
        return out;
    }

    static String option(String propName, Map<String, String> parsedArgs, String argKey) {
        String prop = System.getProperty(propName);
        if (prop != null && !prop.trim().isEmpty()) {
            return prop.trim();
        }
        if (parsedArgs != null && argKey != null) {
            String v = parsedArgs.get(argKey);
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return null;
    }

    static boolean boolOption(String propName, Map<String, String> parsedArgs, String argKey) {
        String raw = option(propName, parsedArgs, argKey);
        return "true".equalsIgnoreCase(raw) || "1".equals(raw);
    }

    /**
     * Parses a Minecraft version string ({@code "1.7.10"}, {@code "1.21.1"}, {@code "26.1.2"},
     * generic {@code major.minor.patch}, or packed integer code) into its packed {@code HostAbi.MC_*} integer.
     */
    public static int parseMcVersion(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return HostAbi.MC_26_1_2;
        }
        String s = raw.trim();
        if ("1.7.10".equals(s)) {
            return HostAbi.MC_1_7_10;
        }
        if ("1.21.1".equals(s)) {
            return HostAbi.MC_1_21_1;
        }
        if ("26.1.2".equals(s)) {
            return HostAbi.MC_26_1_2;
        }
        String[] dots = s.split("\\.");
        if (dots.length == 2 || dots.length == 3) {
            try {
                int major = Integer.parseInt(dots[0]);
                int minor = Integer.parseInt(dots[1]);
                int patch = dots.length == 3 ? Integer.parseInt(dots[2]) : 0;
                if (major >= 0 && minor >= 0 && minor < 100 && patch >= 0 && patch < 100) {
                    return major * 10000 + minor * 100 + patch;
                }
            } catch (NumberFormatException ignoredForFallback) {
                throw new IllegalArgumentException("Invalid Minecraft version string: " + raw, ignoredForFallback);
            }
        }
        try {
            int code = Integer.parseInt(s);
            if (code > 0) {
                return code;
            }
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid Minecraft version string: " + raw, e);
        }
        throw new IllegalArgumentException("Invalid Minecraft version string: " + raw);
    }

    static String nativeLibraryFileName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            return "marrow.dll";
        }
        if (os.contains("mac")) {
            return "libmarrow.dylib";
        }
        return "libmarrow.so";
    }

    static Path findNativeLibrary(String explicitProp, Path agentDir, Path gameDir) {
        if (explicitProp != null && !explicitProp.trim().isEmpty()) {
            Path p = Paths.get(explicitProp.trim()).toAbsolutePath();
            if (!Files.isRegularFile(p)) {
                throw new IllegalStateException("Explicit -Dmarrow.dll not found: " + p);
            }
            return p;
        }
        String name = nativeLibraryFileName();
        Path[] candidates = {
            agentDir != null ? agentDir.resolve(name) : null,
            gameDir.resolve(".marrow").resolve(name),
            gameDir.resolve(name)
        };
        for (int i = 0; i < candidates.length; i++) {
            Path c = candidates[i];
            if (c != null && Files.isRegularFile(c)) {
                return c.toAbsolutePath();
            }
        }
        return null;
    }

    static boolean isExcludedClass(String internalName) {
        if (internalName == null || internalName.isEmpty()) {
            return true;
        }
        for (int i = 0; i < EXCLUDED_PREFIXES.length; i++) {
            if (internalName.startsWith(EXCLUDED_PREFIXES[i])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Remaps all {@code Lowner/Name;} class references inside a JVM field or method descriptor
     * using {@code symbols}. Returns {@code desc} unchanged when no class reference changes.
     */
    public static String remapDescriptor(String mojangDesc, SymbolTable symbols) {
        if (mojangDesc == null || mojangDesc.isEmpty() || symbols == null) {
            return mojangDesc;
        }
        int firstL = mojangDesc.indexOf('L');
        if (firstL < 0) {
            return mojangDesc;
        }
        StringBuilder sb = null;
        int i = 0;
        int len = mojangDesc.length();
        while (i < len) {
            char c = mojangDesc.charAt(i);
            if (c == 'L') {
                int semi = mojangDesc.indexOf(';', i + 1);
                if (semi < 0) {
                    return mojangDesc;
                }
                String orig = mojangDesc.substring(i + 1, semi);
                String mapped = symbols.findClass(orig);
                if (mapped != null && !mapped.equals(orig)) {
                    if (sb == null) {
                        sb = new StringBuilder(len + 16);
                        sb.append(mojangDesc, 0, i);
                    }
                    sb.append('L').append(mapped).append(';');
                } else if (sb != null) {
                    sb.append(mojangDesc, i, semi + 1);
                }
                i = semi + 1;
            } else {
                if (sb != null) {
                    sb.append(c);
                }
                i++;
            }
        }
        return sb == null ? mojangDesc : sb.toString();
    }

    /**
     * Single-pass {@link ClassFileTransformer} backed by {@link ClassFilePatcherV2},
     * {@link SymbolTable}, {@link McptPatchReader}, and {@link TransformCache}.
     *
     * <p>Never swallows exceptions silently: every unresolved target, skipped patch, or
     * bytecode transform failure is recorded to {@link HostDiagRing}.
     */
    public static final class CoreClassTransformer implements ClassFileTransformer {
        private final int mcVersion;
        private final SymbolTable symbols;
        private final TransformCache cache;
        private final HostDiagRing diag;
        private final Map<String, List<McptPatchReader.PatchEntry>> byRuntimeOwner;
        private final AtomicLong transformedCount = new AtomicLong();
        private final AtomicLong skippedCount = new AtomicLong();
        private final AtomicLong errorCount = new AtomicLong();

        /** Builds a transformer for the supplied mapping table, patch table, and optional disk cache. */
        public CoreClassTransformer(
            int mcVersion,
            boolean dedicatedServer,
            SymbolTable symbols,
            McptPatchReader.PatchTable patches,
            TransformCache cache,
            HostDiagRing diag
        ) {
            this.mcVersion = mcVersion;
            this.symbols = Objects.requireNonNull(symbols, "symbols");
            this.cache = cache;
            this.diag = Objects.requireNonNull(diag, "diag");
            this.byRuntimeOwner = indexPatches(
                mcVersion, dedicatedServer, symbols,
                patches != null ? patches : McptPatchReader.PatchTable.EMPTY,
                diag
            );
        }

        private static Map<String, List<McptPatchReader.PatchEntry>> indexPatches(
            int mcVersion,
            boolean dedicatedServer,
            SymbolTable symbols,
            McptPatchReader.PatchTable patches,
            HostDiagRing diag
        ) {
            List<McptPatchReader.PatchEntry> active = patches.filterForMc(mcVersion);
            if (active.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, List<McptPatchReader.PatchEntry>> map = new HashMap<String, List<McptPatchReader.PatchEntry>>();
            for (int i = 0; i < active.size(); i++) {
                McptPatchReader.PatchEntry e = active.get(i);
                if (dedicatedServer && e.hasFlag(McptPatchReader.FLAG_CLIENT_ONLY)) {
                    continue;
                }
                String runtimeOwner = symbols.findClass(e.owner);
                if (runtimeOwner == null || runtimeOwner.isEmpty()) {
                    if (e.hasFlag(McptPatchReader.FLAG_OPTIONAL)) {
                        diag.info("PATCH_OWNER_OPTIONAL_MISS", "Optional patch owner unmapped: " + e.owner);
                    } else {
                        diag.warn("PATCH_OWNER_UNRESOLVED", "Patch owner unmapped for mc=" + mcVersion + ": " + e.owner);
                    }
                    continue;
                }
                List<McptPatchReader.PatchEntry> bucket = map.get(runtimeOwner);
                if (bucket == null) {
                    bucket = new ArrayList<McptPatchReader.PatchEntry>(4);
                    map.put(runtimeOwner, bucket);
                }
                bucket.add(e);
            }
            Comparator<McptPatchReader.PatchEntry> byPriority = new Comparator<McptPatchReader.PatchEntry>() {
                @Override
                public int compare(McptPatchReader.PatchEntry a, McptPatchReader.PatchEntry b) {
                    return Short.compare(a.priority, b.priority);
                }
            };
            Map<String, List<McptPatchReader.PatchEntry>> frozen =
                new HashMap<String, List<McptPatchReader.PatchEntry>>(map.size() * 2);
            for (Map.Entry<String, List<McptPatchReader.PatchEntry>> kv : map.entrySet()) {
                List<McptPatchReader.PatchEntry> list = kv.getValue();
                if (list.size() > 1) {
                    Collections.sort(list, byPriority);
                }
                frozen.put(kv.getKey(), Collections.unmodifiableList(list));
            }
            return Collections.unmodifiableMap(frozen);
        }

        /** Returns the number of distinct runtime class names scheduled for transformation. */
        public int targetClassCount() {
            return byRuntimeOwner.size();
        }

        /** Returns {@code true} if {@code internalName} has at least one active patch entry. */
        public boolean targetsClass(String internalName) {
            return internalName != null && byRuntimeOwner.containsKey(internalName);
        }

        /** Returns the total number of classes returned as transformed (including cache hits). */
        public long transformedCount() {
            return transformedCount.get();
        }

        /** Returns the total number of targeted classes where no bytecode change was emitted. */
        public long skippedCount() {
            return skippedCount.get();
        }

        /** Returns the total number of non-fatal transform errors recorded to {@link HostDiagRing}. */
        public long errorCount() {
            return errorCount.get();
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (className == null || classfileBuffer == null || isExcludedClass(className)) {
                return null;
            }
            List<McptPatchReader.PatchEntry> entries = byRuntimeOwner.get(className);
            if (entries == null || entries.isEmpty()) {
                return null;
            }
            try {
                if (cache != null) {
                    byte[] cached = cache.get(className, classfileBuffer);
                    if (cached != null) {
                        transformedCount.incrementAndGet();
                        return cached;
                    }
                }
                List<ClassFilePatcherV2.MethodHook> hooks = new ArrayList<ClassFilePatcherV2.MethodHook>();
                List<ClassFilePatcherV2.InjectField> fields = new ArrayList<ClassFilePatcherV2.InjectField>();
                for (int i = 0; i < entries.size(); i++) {
                    compileEntry(entries.get(i), hooks, fields);
                }
                if (hooks.isEmpty() && fields.isEmpty()) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                byte[] patched = ClassFilePatcherV2.patch(classfileBuffer, hooks, fields);
                if (patched == null) {
                    skippedCount.incrementAndGet();
                    return null;
                }
                if (cache != null) {
                    cache.put(className, classfileBuffer, patched);
                }
                transformedCount.incrementAndGet();
                return patched;
            } catch (Throwable t) {
                errorCount.incrementAndGet();
                diag.error("TRANSFORM_ERROR", "Failed transforming " + className + ": " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                return null;
            }
        }

        private void compileEntry(
            McptPatchReader.PatchEntry e,
            List<ClassFilePatcherV2.MethodHook> hooks,
            List<ClassFilePatcherV2.InjectField> fields
        ) {
            boolean isStatic = e.hasFlag(McptPatchReader.FLAG_STATIC_TARGET);
            boolean optional = e.hasFlag(McptPatchReader.FLAG_OPTIONAL);
            switch (e.kind) {
                case INJECT_CACHED_FIELD: {
                    String fDesc = remapDescriptor(e.desc, symbols);
                    fields.add(isStatic
                        ? ClassFilePatcherV2.InjectField.syntheticStatic(e.member, fDesc)
                        : ClassFilePatcherV2.InjectField.synthetic(e.member, fDesc));
                    return;
                }
                case HEAD_HOOK:
                case HEAD_VETO:
                case TAIL_HOOK: {
                    SymbolTable.Entry mapped = symbols.findMethod(e.owner, e.member, e.desc);
                    if (mapped == null) {
                        if (optional) {
                            diag.info("PATCH_METHOD_OPTIONAL_MISS", "Optional method unmapped: " + e.owner + "." + e.member + e.desc);
                        } else {
                            diag.warn("PATCH_METHOD_UNRESOLVED", "Method unmapped: " + e.owner + "." + e.member + e.desc);
                        }
                        return;
                    }
                    String mName = mapped.name();
                    String mDesc = (mapped.desc() != null && !mapped.desc().isEmpty())
                        ? mapped.desc()
                        : remapDescriptor(e.desc, symbols);
                    ClassFilePatcherV2.Arg[] args = buildHookArgs(e, isStatic, mDesc, optional);
                    if (args == null) {
                        return;
                    }
                    if (e.kind == McptPatchReader.PatchKind.HEAD_HOOK) {
                        hooks.add(ClassFilePatcherV2.MethodHook.head(mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc, args));
                    } else if (e.kind == McptPatchReader.PatchKind.HEAD_VETO) {
                        hooks.add(ClassFilePatcherV2.MethodHook.headVeto(mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc, args));
                    } else {
                        hooks.add(ClassFilePatcherV2.MethodHook.tail(mName, mDesc, e.helperClass, e.helperMethod, e.helperDesc, args));
                    }
                    return;
                }
                default:
                    if (optional) {
                        diag.info("PATCH_KIND_DEFERRED", "Skipping optional " + e.kind + " on " + e.owner + "." + e.member);
                    } else {
                        diag.warn("PATCH_KIND_DEFERRED", "PatchKind " + e.kind + " awaiting patcher IR support on " + e.owner + "." + e.member);
                    }
                    return;
            }
        }

        private ClassFilePatcherV2.Arg[] buildHookArgs(
            McptPatchReader.PatchEntry e, boolean isStatic, String methodDesc, boolean optional
        ) {
            boolean passThis = e.hasFlag(McptPatchReader.FLAG_PASS_THIS);
            boolean passArgs = e.hasFlag(McptPatchReader.FLAG_PASS_ARGS);
            ClassFilePatcherV2.Arg[] base =
                ClassFilePatcherV2.Arg.argsForParams(isStatic, methodDesc, passThis, passArgs);
            int baseSlots = 0;
            for (int i = 0; i < base.length; i++) {
                baseSlots += base[i].stackSlots();
            }
            int needSlots = ClassFilePatcherV2.descriptorParamSlots(e.helperDesc);
            if (baseSlots == needSlots) {
                return base;
            }
            if (baseSlots + 1 == needSlots && endsWithIntParam(e.helperDesc)) {
                ClassFilePatcherV2.Arg[] extended = Arrays.copyOf(base, base.length + 1);
                extended[base.length] = ClassFilePatcherV2.Arg.intConst(mcVersion);
                return extended;
            }
            String msg = "Arg slot mismatch for " + e.owner + "." + e.member + methodDesc
                + " -> " + e.helperClass + "." + e.helperMethod + e.helperDesc
                + " (have " + baseSlots + ", need " + needSlots + ")";
            if (optional) {
                diag.info("PATCH_ARG_MISMATCH", msg);
            } else {
                diag.warn("PATCH_ARG_MISMATCH", msg);
            }
            return null;
        }

        private static boolean endsWithIntParam(String methodDesc) {
            int close = methodDesc.indexOf(')');
            if (close < 2 || methodDesc.charAt(close - 1) != 'I') {
                return false;
            }
            int i = 1;
            int lastStart = -1;
            while (i < close) {
                lastStart = i;
                char c = methodDesc.charAt(i);
                if (c == '[') {
                    while (i < close && methodDesc.charAt(i) == '[') {
                        i++;
                    }
                    if (i < close && methodDesc.charAt(i) == 'L') {
                        int semi = methodDesc.indexOf(';', i + 1);
                        if (semi < 0 || semi >= close) {
                            return false;
                        }
                        i = semi + 1;
                    } else {
                        i++;
                    }
                } else if (c == 'L') {
                    int semi = methodDesc.indexOf(';', i + 1);
                    if (semi < 0 || semi >= close) {
                        return false;
                    }
                    i = semi + 1;
                } else {
                    i++;
                }
            }
            return lastStart == close - 1 && methodDesc.charAt(lastStart) == 'I';
        }
    }

    /**
     * Post-bootstrap agent installer. Only loaded via reflection after {@code marrow-bridge-core.jar}
     * has been appended to the bootstrap classloader search path.
     */
    public static final class Boot {
        private static volatile HostCoreRuntime activeRuntime;
        private static volatile CoreClassTransformer activeTransformer;

        private Boot() {}

        /** Returns the installed runtime, or {@code null} if {@link #install} has not run. */
        public static HostCoreRuntime activeRuntime() {
            return activeRuntime;
        }

        /** Returns the installed classfile transformer, or {@code null} if {@link #install} has not run. */
        public static CoreClassTransformer activeTransformer() {
            return activeTransformer;
        }

        /** Installs {@link HostCoreRuntime}, wires {@code MarrowBridge}, and registers {@link CoreClassTransformer}. */
        public static synchronized HostCoreRuntime install(
            Instrumentation inst, String args, Path agentJar, Path gameDir
        ) throws IOException {
            Map<String, String> parsedArgs = parseAgentArgs(args);
            int mcVersion = parseMcVersion(option("marrow.mc", parsedArgs, "mc"));
            boolean headless = boolOption("marrow.headless", parsedArgs, "headless");
            boolean agent = boolOption("marrow.agent", parsedArgs, "agent");
            boolean server = boolOption("marrow.server", parsedArgs, "server");

            NativeBackend backend = NativeBackend.create();
            HostCoreRuntime runtime = new HostCoreRuntime(backend, gameDir, mcVersion, headless, agent, server);
            runtime.setStrictSchemaHash(boolOption("marrow.abi.strict", parsedArgs, "abi_strict"));

            Path agentDir = agentJar != null ? agentJar.getParent() : null;
            String dllProp = option("marrow.dll", parsedArgs, "dll");
            Path dll = findNativeLibrary(dllProp, agentDir, gameDir);
            if (dll != null) {
                if (!backend.bind(dll.toString())) {
                    String msg = "Failed to bind native library: " + dll + " via " + backend.backendName();
                    runtime.diagnostics().error("NATIVE_BIND_FAIL", msg);
                    throw new IllegalStateException(msg);
                }
                runtime.verifyNativeAbi();
                runtime.forwardSystemProperties();
            } else {
                runtime.diagnostics().info(
                    "NATIVE_LIB_ABSENT",
                    "Native library " + nativeLibraryFileName() + " not found; running in Java-only mode"
                );
                runtime.forwardSystemProperties();
            }

            String clotProp = option("marrow.clot", parsedArgs, "clot");
            runtime.mountClots(clotProp);

            String mvmapProp = option("marrow.mvmap", parsedArgs, "mvmap");
            if (mvmapProp != null) {
                runtime.loadMappingsFromFile(Paths.get(mvmapProp).toAbsolutePath());
            } else {
                runtime.loadMappingsFromMountedClots();
            }

            String mcptProp = option("marrow.mcpt", parsedArgs, "mcpt");
            if (mcptProp != null) {
                runtime.loadMcptPatchesFromFile(Paths.get(mcptProp).toAbsolutePath());
            } else {
                runtime.loadMcptPatchesFromMountedClots();
            }

            runtime.loadContentDefsFromMountedClots();

            byte[] agentDigest = hashAgentJar(agentJar, runtime.diagnostics());
            String cacheDirProp = option("marrow.cache_dir", parsedArgs, "cache_dir");
            Path cacheDir = null;
            if (cacheDirProp != null) {
                try {
                    cacheDir = Paths.get(cacheDirProp).toAbsolutePath();
                } catch (InvalidPathException e) {
                    runtime.diagnostics().warn("CACHE_BAD_DIR", "Invalid marrow.cache_dir: " + e.getMessage());
                }
            }
            TransformCache cache = runtime.openTransformCache(cacheDir, agentDigest);

            CoreClassTransformer transformer = new CoreClassTransformer(
                mcVersion, server, runtime.symbolTable(), runtime.patchTable(), cache, runtime.diagnostics()
            );
            inst.addTransformer(transformer, false);
            runtime.installIntoBridge();

            activeRuntime = runtime;
            activeTransformer = transformer;

            final HostCoreRuntime rtRef = runtime;
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        rtRef.shutdown();
                    } catch (Throwable t) {
                        System.err.println("[Marrow] Shutdown hook failed: " + t);
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                    }
                }
            }, "marrow-hostcore-shutdown"));

            return runtime;
        }

        private static byte[] hashAgentJar(Path agentJar, HostDiagRing diag) {
            if (agentJar != null && Files.isRegularFile(agentJar)) {
                try {
                    return TransformCache.hashFile(agentJar);
                } catch (IOException e) {
                    diag.warn("AGENT_JAR_HASH_FAIL", "Failed hashing " + agentJar + ": " + e.getMessage());
                }
            }
            return Blake3.hash(EMPTY_BYTES);
        }

        /** Executes a fast standalone smoke check without requiring a live JVM agent or native library. */
        public static String runSelfTest() {
            Path gameDir = Paths.get(System.getProperty("user.dir", ".")).toAbsolutePath();
            int mcVersion = parseMcVersion(System.getProperty("marrow.mc"));
            NativeBackend backend = NativeBackend.create();
            HostCoreRuntime rt = new HostCoreRuntime(backend, gameDir, mcVersion, true, false, false);
            try {
                // Verify 4096-byte HostFrame header and SPSC ring round-trip.
                if (rt.hostFrame().byteSize() != HostAbi.HOST_FRAME_BYTES) {
                    throw new IllegalStateException("Unexpected HostFrame size: " + rt.hostFrame().byteSize());
                }
                if (rt.hostFrame().getInt(HostAbi.HF_MAGIC) != HostAbi.FRAME_MAGIC) {
                    throw new IllegalStateException("HostFrame magic mismatch");
                }
                byte[] ping = new byte[] { 1, 2, 3, 4 };
                if (!rt.rings().clientEvent.tryPush(ping)) {
                    throw new IllegalStateException("DualSpscRing tryPush failed");
                }
                byte[] pong = rt.rings().clientEvent.tryPop();
                if (!Arrays.equals(ping, pong)) {
                    throw new IllegalStateException("DualSpscRing round-trip mismatch");
                }
                // Exercise basic helpers.
                rt.startupDeduplicator().beginReload();
                int[] a = rt.startupDeduplicator().internIntArray(new int[] { 7, 8 });
                int[] b = rt.startupDeduplicator().internIntArray(new int[] { 7, 8 });
                if (a != b) {
                    throw new IllegalStateException("StartupDeduplicator intern mismatch");
                }
                rt.startupDeduplicator().endReload();
                rt.diagnostics().info("SELF_TEST", "HostCoreAgent self-test passed");
                return rt.toStatusJson();
            } finally {
                rt.shutdown();
            }
        }
    }
}