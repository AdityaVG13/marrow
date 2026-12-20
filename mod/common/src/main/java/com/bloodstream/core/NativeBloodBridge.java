package com.bloodstream.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Optional native Bloodstream runtime bridge. Resolves {@code libbloodstream.dylib} /
 * {@code bloodstream.dll} / {@code libbloodstream.so} and calls {@code bshader_version()}
 * and {@code bshader_eval_frame(params_ptr, params_len, world_time01, rain, dim, knobs_ptr,
 * knobs_len, out_ptr, out_len) -> i64} through LWJGL 3.3.3 LibFFI loaded by reflection.
 *
 * <p>Uses the verified slot-pointer pattern: every {@code avalues} entry is the address of a
 * storage slot holding the argument value, never the scalar value itself. If LWJGL or the
 * library is absent, {@link #available()} stays false and all calls return false so
 * {@link CpuFrameEvaluator} handles the frame seamlessly on any OS.
 */
public final class NativeBloodBridge implements AutoCloseable {
    public static final int ABI_VERSION = 1;
    public static final int PARAMS_BYTES = PackEntry.BLOB_BYTES; // 640-byte BST1 blob
    public static final int KNOBS_FLOATS = 32;
    public static final int OUTPUT_FLOATS = 80;
    public static final int OUTPUT_BYTES = OUTPUT_FLOATS * 4; // 320

    private static final String[] LIBS_MAC = {"libbloodstream.dylib", "bloodstream.dylib"};
    private static final String[] LIBS_WIN = {"bloodstream.dll", "libbloodstream.dll"};
    private static final String[] LIBS_UNIX = {"libbloodstream.so", "bloodstream.so"};

    private boolean available;
    private String libPath = "";
    private String lastError = "";
    private Object sharedLibrary;

    private long fnVersion;
    private long fnEvalFrame;
    private long fnThreadEnter;
    private long fnThreadLeave;

    private Class<?> pbClass;
    private Class<?> cifClass;
    private Class<?> libFfiClass;
    private Class<?> stackClass;
    private Method stackPush;
    private Method stackMalloc;
    private Method stackMallocPointer;
    private Method stackMallocLong;
    private Method stackMallocFloat;
    private Method stackClose;
    private Method pbPutLong;
    private Method bufferPosition;
    private Method bufferLimit;
    private Method memAddress;
    private Method pbAddress;
    private Method ffiPrepCif;
    private Method ffiCall;
    private Method cifFree;

    private Method callocStack;
    private int ffiAbi;
    private Object retTypeUint32;
    private Object retTypeSint64;
    private long typePointer;
    private long typeUint64;
    private long typeFloat;
    private long typeSint32;
    private long typeSint64;

    private final ThreadLocal<Boolean> entered = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private volatile String lastCliOutput = "";
    private volatile int lastCliExitCode = -1;
    private volatile float lastCompileMs = 0f;

    private NativeBloodBridge() {}

    public static NativeBloodBridge disabled() {
        return new NativeBloodBridge();
    }

    /** Searches standard locations and the classpath for the native library. Never throws. */
    public static NativeBloodBridge load() {
        NativeBloodBridge b = new NativeBloodBridge();
        try {
            Path found = findLibraryOnDisk();
            if (found != null) {
                b.initFromPath(found.toAbsolutePath().toString());
                return b;
            }
            // Classpath fallback: /natives/<plat>/<libname> then /natives/<libname>
            String libName = primaryLibName();
            byte[] bytes = readResource("/natives/" + platformTag() + "/" + libName);
            if (bytes == null) bytes = readResource("/natives/" + libName);
            if (bytes == null) bytes = readResource("/" + libName);
            if (bytes != null) {
                String suffix = primaryLibName().endsWith(".dll") ? ".dll" : (primaryLibName().endsWith(".dylib") ? ".dylib" : ".so");
                Path tmp = Files.createTempFile("bloodstream-native-", suffix);
                tmp.toFile().deleteOnExit();
                Files.write(tmp, bytes);
                b.initFromPath(tmp.toAbsolutePath().toString());
                return b;
            }
            b.lastError = "libbloodstream native library not found";
        } catch (Throwable t) {
            b.available = false;
            b.lastError = "native load failed: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return b;
    }

    /** Loads an explicit native library path. Returns an unavailable bridge on any failure. */
    public static NativeBloodBridge loadFromPath(Path path) {
        NativeBloodBridge b = new NativeBloodBridge();
        if (path == null) {
            b.lastError = "native path is null";
            return b;
        }
        try {
            Path abs = path.toAbsolutePath();
            if (!Files.isRegularFile(abs)) {
                b.lastError = "native library not found: " + abs;
                return b;
            }
            b.initFromPath(abs.toString());
        } catch (Throwable t) {
            b.available = false;
            b.lastError = "native load failed: " + t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return b;
    }

    public boolean available() { return available; }
    public String libraryPath() { return libPath; }
    public String lastError() { return lastError; }
    public long versionFunctionAddress() { return fnVersion; }
    public String lastCliOutput() { return lastCliOutput; }
    public int lastCliExitCode() { return lastCliExitCode; }
    public float lastCompileMs() { return lastCompileMs; }

    private static String platformTag() {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("mac") || os.contains("darwin")) return "macos-arm64";
        if (os.contains("win")) return "windows-x64";
        return "linux-x64";
    }

    private static String primaryLibName() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "bloodstream.dll";
        if (os.contains("mac") || os.contains("darwin")) return "libbloodstream.dylib";
        return "libbloodstream.so";
    }

    private static String[] candidateNames() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return LIBS_WIN;
        if (os.contains("mac") || os.contains("darwin")) return LIBS_MAC;
        return LIBS_UNIX;
    }

    private static Path findLibraryOnDisk() {
        List<Path> dirs = new ArrayList<>();
        String explicit = System.getProperty("bloodstream.native.path", System.getenv("BLOODSTREAM_NATIVE"));
        if (explicit != null && !explicit.isBlank()) {
            Path p = Path.of(explicit);
            if (Files.isRegularFile(p)) return p;
        }
        String dirProp = System.getProperty("bloodstream.native.dir", System.getenv("BLOODSTREAM_NATIVE_DIR"));
        if (dirProp != null && !dirProp.isBlank()) dirs.add(Path.of(dirProp));

        Path cwd = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath();
        dirs.add(cwd.resolve("natives"));
        dirs.add(cwd);
        dirs.add(cwd.resolve("compiler/build"));
        dirs.add(cwd.resolve("../compiler/build"));
        dirs.add(cwd.resolve("../../compiler/build"));
        dirs.add(cwd.resolve("../../../compiler/build"));
        dirs.add(cwd.resolve("build/natives"));
        dirs.add(cwd.resolve("run/natives"));
        try {
            Path code = Path.of(NativeBloodBridge.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path base = Files.isDirectory(code) ? code : code.getParent();
            if (base != null) {
                dirs.add(base.resolve("natives"));
                dirs.add(base);
                dirs.add(base.resolve("../../compiler/build"));
                dirs.add(base.resolve("../../../compiler/build"));
            }
        } catch (Throwable ignored) {
            // code source unavailable
        }
        for (String name : candidateNames()) {
            for (Path d : dirs) {
                if (d == null) continue;
                try {
                    Path p = d.resolve(name).normalize();
                    if (Files.isRegularFile(p)) return p;
                } catch (Exception ignored) {
                    // skip malformed path
                }
            }
        }
        return null;
    }

    private static byte[] readResource(String name) {
        try {
            InputStream in = NativeBloodBridge.class.getResourceAsStream(name);
            if (in == null) {
                ClassLoader cl = Thread.currentThread().getContextClassLoader();
                if (cl != null) in = cl.getResourceAsStream(name.startsWith("/") ? name.substring(1) : name);
            }
            if (in == null) return null;
            try (InputStream s = in) {
                return s.readAllBytes();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private void initFromPath(String absPath) throws Exception {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null) cl = NativeBloodBridge.class.getClassLoader();

        Class<?> libraryClass, sharedLibClass, memUtilClass, c;
        try {
            libraryClass = Class.forName("org.lwjgl.system.Library", true, cl);
            sharedLibClass = Class.forName("org.lwjgl.system.SharedLibrary", true, cl);
            memUtilClass = Class.forName("org.lwjgl.system.MemoryUtil", true, cl);
            stackClass = Class.forName("org.lwjgl.system.MemoryStack", true, cl);
            pbClass = Class.forName("org.lwjgl.PointerBuffer", true, cl);
            libFfiClass = Class.forName("org.lwjgl.system.libffi.LibFFI", true, cl);
            cifClass = Class.forName("org.lwjgl.system.libffi.FFICIF", true, cl);
            c = Class.forName("org.lwjgl.system.libffi.FFIType", true, cl);
        } catch (ClassNotFoundException e) {
            lastError = "LWJGL 3.3.3 not on classpath";
            available = false;
            return;
        }

        stackPush = stackClass.getMethod("stackPush");
        stackMalloc = stackClass.getMethod("malloc", int.class);
        stackMallocPointer = stackClass.getMethod("mallocPointer", int.class);
        stackMallocLong = stackClass.getMethod("mallocLong", int.class);
        stackMallocFloat = stackClass.getMethod("mallocFloat", int.class);
        stackClose = stackClass.getMethod("close");
        pbPutLong = pbClass.getMethod("put", int.class, long.class);
        bufferPosition = pbClass.getMethod("position", int.class);
        bufferLimit = pbClass.getMethod("limit", int.class);
        memAddress = findMemAddress(memUtilClass);
        pbAddress = pbClass.getMethod("address");

        Method prep = null;
        for (Method m : libFfiClass.getMethods()) {
            if (m.getName().equals("ffi_prep_cif") && m.getParameterCount() == 4
                    && m.getParameterTypes()[0] == cifClass
                    && m.getParameterTypes()[1] == int.class
                    && c.isAssignableFrom(m.getParameterTypes()[2])
                    && m.getParameterTypes()[3] == pbClass) {
                prep = m;
                break;
            }
        }
        if (prep == null) throw new NoSuchMethodException("LibFFI.ffi_prep_cif");
        ffiPrepCif = prep;

        Method call = null;
        for (Method m : libFfiClass.getMethods()) {
            if (m.getName().equals("ffi_call") && m.getParameterCount() == 4
                    && m.getParameterTypes()[0] == cifClass
                    && m.getParameterTypes()[1] == long.class
                    && m.getParameterTypes()[2] == ByteBuffer.class
                    && m.getParameterTypes()[3] == pbClass) {
                call = m;
                break;
            }
        }
        if (call == null) throw new NoSuchMethodException("LibFFI.ffi_call");
        ffiCall = call;
        callocStack = cifClass.getMethod("calloc", stackClass);
        ffiAbi = libFfiClass.getField("FFI_DEFAULT_ABI").getInt(null);
        Object typeUint32Obj = fieldType(libFfiClass, "ffi_type_uint32");
        Object typeSint64Obj = fieldType(libFfiClass, "ffi_type_sint64");
        Object typeSint32Obj = fieldType(libFfiClass, "ffi_type_sint32");
        Object typeFloatObj = fieldType(libFfiClass, "ffi_type_float");
        Object typeUint64Obj = fieldType(libFfiClass, "ffi_type_uint64");
        Object typePointerObj = fieldType(libFfiClass, "ffi_type_pointer");
        retTypeUint32 = typeUint32Obj;
        retTypeSint64 = typeSint64Obj;
        Method addr = c.getMethod("address");
        typeUint64 = (Long) addr.invoke(typeUint64Obj);
        typeFloat = (Long) addr.invoke(typeFloatObj);
        typeSint32 = (Long) addr.invoke(typeSint32Obj);
        typeSint64 = (Long) addr.invoke(typeSint64Obj);
        typePointer = (Long) addr.invoke(typePointerObj);

        // Load the shared library and resolve symbols.
        Method loadNative = libraryClass.getMethod("loadNative", String.class, String.class);
        sharedLibrary = loadNative.invoke(null, "bloodstream", absPath);
        Method getAddr = sharedLibClass.getMethod("getFunctionAddress", CharSequence.class);
        fnVersion = (Long) getAddr.invoke(sharedLibrary, "bshader_version");
        fnEvalFrame = (Long) getAddr.invoke(sharedLibrary, "bshader_eval_frame");
        if (fnEvalFrame == 0L) throw new IllegalStateException("symbol bshader_eval_frame not found");
        try {
            fnThreadEnter = (Long) getAddr.invoke(sharedLibrary, "blood_thread_enter");
        } catch (Throwable t) {
            fnThreadEnter = 0L;
        }
        try {
            fnThreadLeave = (Long) getAddr.invoke(sharedLibrary, "blood_thread_leave");
        } catch (Throwable t) {
            fnThreadLeave = 0L;
        }
        if (fnVersion == 0L) throw new IllegalStateException("symbol bshader_version not found");

        libPath = absPath;
        enterThread();
        long ver = callVersion();
        if (ver <= 0L) throw new IllegalStateException("bshader_version returned 0");
        available = true;
        lastError = "";
    }

    private static Method findMemAddress(Class<?> memUtilClass) throws NoSuchMethodException {
        try {
            return memUtilClass.getMethod("memAddress", Buffer.class);
        } catch (NoSuchMethodException ignored) {
            // scan overloads
        }
        for (Method m : memUtilClass.getMethods()) {
            if (m.getName().equals("memAddress") && m.getParameterCount() == 1) {
                Class<?> p = m.getParameterTypes()[0];
                if (p == Buffer.class || p == ByteBuffer.class || p.isAssignableFrom(Buffer.class)) return m;
            }
        }
        throw new NoSuchMethodException("MemoryUtil.memAddress(Buffer)");
    }

    private static Object fieldType(Class<?> libFfi, String name) throws Exception {
        Field f = libFfi.getField(name);
        return f.get(null);
    }

    private void prepCif(Object stack, Object cif, Object retType, Long[] argTypeAddrs) throws Exception {
        Object argTypes = null;
        if (argTypeAddrs != null && argTypeAddrs.length > 0) {
            argTypes = newPointerBuffer(stack, argTypeAddrs.length);
            for (int i = 0; i < argTypeAddrs.length; i++) pbPutLong.invoke(argTypes, i, argTypeAddrs[i]);
            bufferPosition.invoke(argTypes, 0);
            bufferLimit.invoke(argTypes, argTypeAddrs.length);
        }
        int rc = (Integer) ffiPrepCif.invoke(null, cif, ffiAbi, retType, argTypes);
        if (rc != 0) throw new IllegalStateException("ffi_prep_cif failed: " + rc);
    }

    private Object newPointerBuffer(Object stack, int cap) throws Exception {
        return stackMallocPointer.invoke(stack, cap);
    }

    private long callVersion() {
        if (fnVersion == 0L) return 0L;
        Object stack = null;
        try {
            stack = stackPush.invoke(null);
            Object cif = callocStack.invoke(null, stack);
            prepCif(stack, cif, retTypeUint32, null);
            ByteBuffer ret = (ByteBuffer) stackMalloc.invoke(stack, 8);
            ret.order(ByteOrder.nativeOrder());
            ffiCall.invoke(null, cif, fnVersion, ret, null);
            return Integer.toUnsignedLong(ret.getInt(0));
        } catch (Throwable t) {
            lastError = "bshader_version failed: " + t.getMessage();
            if (t instanceof RuntimeException re) throw re;
            return 0L;
        } finally {
            closeStackQuietly(stack);
        }
    }

    private void enterThread() {
        if (fnThreadEnter == 0L) return;
        if (Boolean.TRUE.equals(entered.get())) return;
        Object stack = null;
        try {
            stack = stackPush.invoke(null);
            Object cif = callocStack.invoke(null, stack);
            prepCif(stack, cif, retTypeUint32, null);
            ByteBuffer ret = (ByteBuffer) stackMalloc.invoke(stack, 8);
            ret.order(ByteOrder.nativeOrder());
            ffiCall.invoke(null, cif, fnThreadEnter, ret, null);
            entered.set(Boolean.TRUE);
        } catch (Throwable ignored) {
            // runtime without thread entry hook is fine
        } finally {
            closeStackQuietly(stack);
        }
    }

    /**
     * Evaluates 64 frame floats + 16 style floats through {@code bshader_eval_frame}.
     * Returns false (leaving output arrays untouched) when native is unavailable or the
     * library returns an unexpected byte count. Never throws.
     */
    public synchronized boolean evalFrame(PackEntry entry, float worldTime01, float rain, int dim,
                                           float[] knobs32, float[] outFrame64, float[] outStyle16) {
        if (!available || entry == null || outFrame64 == null || outStyle16 == null
                || outFrame64.length < 64 || outStyle16.length < 16) {
            return false;
        }
        try {
            enterThread();
            byte[] params = entry.toBinaryBlob();
            if (params.length != PARAMS_BYTES) throw new IllegalStateException("BST1 blob size " + params.length);
            float[] kn = knobs32 != null && knobs32.length >= KNOBS_FLOATS ? knobs32 : BloodKnobs.defaultFloatArray();
            Object stack = stackPush.invoke(null);
            try {
                ByteBuffer paramsBuf = (ByteBuffer) stackMalloc.invoke(stack, PARAMS_BYTES);
                paramsBuf.put(0, params); // absolute bulk put keeps position 0 so memAddress stays at byte 0

                FloatBuffer knobsBuf = (FloatBuffer) stackMallocFloat.invoke(stack, KNOBS_FLOATS);
                for (int i = 0; i < KNOBS_FLOATS; i++) {
                    float v = Float.isFinite(kn[i]) ? kn[i] : 0f;
                    knobsBuf.put(i, v);
                }
                ByteBuffer outBuf = (ByteBuffer) stackMalloc.invoke(stack, OUTPUT_BYTES);
                outBuf.order(ByteOrder.nativeOrder());

                // Every argument lives in its own storage slot; avalues holds pointers to slots.
                Object paramsSlot = newPointerBuffer(stack, 1);
                pbPutLong.invoke(paramsSlot, 0, memAddressOf(paramsBuf));
                LongBuffer paramsLenSlot = (LongBuffer) stackMallocLong.invoke(stack, 1);
                paramsLenSlot.put(0, (long) PARAMS_BYTES);

                FloatBuffer timeSlot = (FloatBuffer) stackMallocFloat.invoke(stack, 1);
                timeSlot.put(0, Float.isFinite(worldTime01) ? worldTime01 : 0f);
                FloatBuffer rainSlot = (FloatBuffer) stackMallocFloat.invoke(stack, 1);
                rainSlot.put(0, Float.isFinite(rain) ? rain : 0f);

                ByteBuffer dimSlot = (ByteBuffer) stackMalloc.invoke(stack, 4);
                dimSlot.order(ByteOrder.nativeOrder());
                dimSlot.putInt(0, dim);

                Object knobsSlot = newPointerBuffer(stack, 1);
                pbPutLong.invoke(knobsSlot, 0, memAddressOf(knobsBuf));
                LongBuffer knobsLenSlot = (LongBuffer) stackMallocLong.invoke(stack, 1);
                knobsLenSlot.put(0, (long) (KNOBS_FLOATS * 4));

                Object outSlot = newPointerBuffer(stack, 1);
                pbPutLong.invoke(outSlot, 0, memAddressOf(outBuf));
                LongBuffer outLenSlot = (LongBuffer) stackMallocLong.invoke(stack, 1);
                outLenSlot.put(0, (long) OUTPUT_BYTES);

                Object avalues = newPointerBuffer(stack, 9);
                pbPutLong.invoke(avalues, 0, memAddressOf(paramsSlot));
                pbPutLong.invoke(avalues, 1, memAddressOf(paramsLenSlot));
                pbPutLong.invoke(avalues, 2, memAddressOf(timeSlot));
                pbPutLong.invoke(avalues, 3, memAddressOf(rainSlot));
                pbPutLong.invoke(avalues, 4, memAddressOf(dimSlot));
                pbPutLong.invoke(avalues, 5, memAddressOf(knobsSlot));
                pbPutLong.invoke(avalues, 6, memAddressOf(knobsLenSlot));
                pbPutLong.invoke(avalues, 7, memAddressOf(outSlot));
                pbPutLong.invoke(avalues, 8, memAddressOf(outLenSlot));
                bufferPosition.invoke(avalues, 0);
                bufferLimit.invoke(avalues, 9);

                Object cif = callocStack.invoke(null, stack);
                Long[] evalArgTypes = {typePointer, typeUint64, typeFloat, typeFloat, typeSint32, typePointer, typeUint64, typePointer, typeUint64};
                prepCif(stack, cif, retTypeSint64, evalArgTypes);
                ByteBuffer ret = (ByteBuffer) stackMalloc.invoke(stack, 8);
                ret.order(ByteOrder.nativeOrder());
                ffiCall.invoke(null, cif, fnEvalFrame, ret, avalues);

                long written = ret.getLong(0);
                if (written != OUTPUT_BYTES) {
                    lastError = "bshader_eval_frame returned " + written + " bytes (expected " + OUTPUT_BYTES + ")";
                    return false;
                }
                boolean ok = true;
                for (int i = 0; i < 64; i++) {
                    float v = outBuf.getFloat(i * 4);
                    if (!Float.isFinite(v)) ok = false;
                    outFrame64[i] = Float.isFinite(v) ? v : 0f;
                }
                for (int i = 0; i < 16; i++) {
                    float v = outBuf.getFloat(256 + i * 4);
                    if (!Float.isFinite(v)) ok = false;
                    outStyle16[i] = Float.isFinite(v) ? v : 0f;
                }
                if (!ok) {
                    lastError = "bshader_eval_frame produced a non-finite float";
                    return false;
                }
                return true;
            } finally {
                closeStackQuietly(stack);
            }
        } catch (Throwable t) {
            StackTraceElement top = null;
            for (StackTraceElement el : t.getStackTrace()) {
                if (el.getClassName().startsWith("com.bloodstream.")) { top = el; break; }
            }
            lastError = "bshader_eval_frame failed: " + t.getClass().getSimpleName() + ": " + t.getMessage()
                    + (top != null ? " @ " + top : "");
            return false;
        }
    }

    private long memAddressOf(Object buffer) throws Exception {
        if (pbClass.isInstance(buffer)) return (Long) pbAddress.invoke(buffer);
        return (Long) memAddress.invoke(null, buffer);
    }

    private void closeStackQuietly(Object stack) {
        if (stack == null) return;
        try {
            stackClose.invoke(stack);
        } catch (Throwable ignored) {
            // ignore
        }
    }

    private void freeCifQuietly(Object cif) {
        if (cif == null || cifFree == null) return;
        try {
            cifFree.invoke(cif);
        } catch (Throwable ignored) {
            // ignore
        }
    }

    // ---- CLI compiler bridge (async-friendly; uses ProcessBuilder) ----

    /** Invokes {@code bloodstream compile-atlas <srcDir> -o <outDir> [--profile <n>]}. */
    public boolean runCliCompile(Path cli, Path srcDir, Path outDir, int profile) {
        if (cli == null || srcDir == null || outDir == null) {
            lastError = "runCliCompile: null argument";
            return false;
        }
        long t0 = System.nanoTime();
        try {
            Files.createDirectories(outDir);
            List<String> args = new ArrayList<>();
            args.add(cli.toAbsolutePath().toString());
            args.add("compile-atlas");
            args.add(srcDir.toAbsolutePath().toString());
            args.add("-o");
            args.add(outDir.toAbsolutePath().toString());
            CliResult r = runProcess(args, 180);
            if (r.exit != 0) {
                List<String> withProfile = new ArrayList<>(args);
                withProfile.add("--profile");
                withProfile.add(String.valueOf(profile));
                CliResult r2 = runProcess(withProfile, 180);
                if (r2.exit == 0) r = r2;
            }
            lastCliExitCode = r.exit;
            lastCliOutput = r.output;
            lastCompileMs = (System.nanoTime() - t0) / 1_000_000f;
            if (r.exit != 0) lastError = "CLI compile failed (exit " + r.exit + "): " + r.output;
            return r.exit == 0;
        } catch (Throwable t) {
            lastCompileMs = (System.nanoTime() - t0) / 1_000_000f;
            lastError = "runCliCompile failed: " + t.getClass().getSimpleName() + ": " + t.getMessage();
            return false;
        }
    }

    /** Invokes the CLI with an arbitrary argument list. */
    public CliResult runCli(Path cli, List<String> args, int timeoutSeconds) {
        List<String> full = new ArrayList<>();
        if (cli != null) full.add(cli.toAbsolutePath().toString());
        if (args != null) full.addAll(args);
        CliResult r = runProcess(full, timeoutSeconds);
        lastCliExitCode = r.exit;
        lastCliOutput = r.output;
        return r;
    }

    private static CliResult runProcess(List<String> command, int timeoutSeconds) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectErrorStream(true);
            p = pb.start();
            final Process proc = p;
            final ByteArrayOutputStream buf = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream in = proc.getInputStream()) {
                    byte[] tmp = new byte[1024];
                    int n;
                    while ((n = in.read(tmp)) > 0) {
                        if (buf.size() < 8192) buf.write(tmp, 0, Math.min(n, 8192 - buf.size()));
                    }
                } catch (IOException ignored) {
                    // process closed
                }
            }, "bloodstream-cli-reader");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                p.waitFor(5, TimeUnit.SECONDS);
                String out = buf.toString(StandardCharsets.UTF_8);
                return new CliResult(-9, out + "\n[timeout after " + timeoutSeconds + "s]");
            }
            reader.join(2000);
            return new CliResult(p.exitValue(), buf.toString(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            if (p != null) p.destroyForcibly();
            return new CliResult(-1, "failed to run CLI: " + t.getMessage());
        }
    }

    public record CliResult(int exit, String output) {}

    @Override
    public synchronized void close() {
        if (available && fnThreadLeave != 0L && Boolean.TRUE.equals(entered.get())) {
            enterReturnCall(fnThreadLeave);
            entered.set(Boolean.FALSE);
        }
        if (sharedLibrary != null) {
            try {
                Method free = sharedLibrary.getClass().getMethod("free");
                free.invoke(sharedLibrary);
            } catch (Throwable ignored) {
                // ignore
            }
            sharedLibrary = null;
        }
        available = false;
    }

    private void enterReturnCall(long fn) {
        Object stack = null;
        try {
            stack = stackPush.invoke(null);
            Object cif = callocStack.invoke(null, stack);
            prepCif(stack, cif, retTypeUint32, null);
            ByteBuffer ret = (ByteBuffer) stackMalloc.invoke(stack, 8);
            ret.order(ByteOrder.nativeOrder());
            ffiCall.invoke(null, cif, fn, ret, null);
        } catch (Throwable ignored) {
            // ignore
        } finally {
            closeStackQuietly(stack);
        }
    }
}
