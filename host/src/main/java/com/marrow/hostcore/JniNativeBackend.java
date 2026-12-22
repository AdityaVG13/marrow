package com.marrow.hostcore;

import com.marrow.bridge.MarrowNative;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Java 8..21 (and forced {@code -Dmarrow.backend=jni} on Java 22+) {@link NativeBackend} backed
 * by {@link MarrowNative} JNI forwarders and little-endian direct {@link ByteBuffer}s.
 *
 * <p>On Java 9+, binds public {@code java.lang.invoke.VarHandle} acquire/release fences and a
 * little-endian {@code byteBufferViewVarHandle} (plus Java 13+ absolute bulk {@code ByteBuffer}
 * copy and Java 22+ non-restricted {@code MemorySegment.ofBuffer(buf).address()}) via
 * {@link MethodHandle} without touching {@code sun.misc.Unsafe} or {@code sun.nio.ch.DirectBuffer},
 * eliminating JDK 24+/25 JEP 498 deprecation warnings while keeping the JNI C ABI unchanged.
 * On Java 8 (where {@code VarHandle} does not exist), binds {@code sun.misc.Unsafe}
 * ({@code loadFence}, {@code storeFence}, {@code getLongVolatile}, {@code putOrderedLong}, and
 * {@code copyMemory}) once via {@link MethodHandle} for ARM64 and x86_64 acquire/release ordering
 * under {@code --release 8}. When neither is available, falls back to an explicit {@code volatile}
 * fence and per-region lock-ordered {@code ByteBuffer} cursor ops.
 *
 * <p>Zero global {@code gcPin} leak: every allocated region holds its own backing {@code ByteBuffer}
 * and is registered in a bounded per-backend list that {@link #shutdown()} clears.
 */
public final class JniNativeBackend implements NativeBackend {
    /** Maximum simultaneously tracked allocations per backend instance (prevents unbounded pinning). */
    public static final int MAX_ALLOCATIONS = 1024;

    private static final boolean NATIVE_LE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final byte[] EMPTY_BYTES = new byte[0];
    private static final byte[] ZERO_CHUNK = new byte[4096];

    private static final MethodHandle MH_VH_ACQUIRE_FENCE;
    private static final MethodHandle MH_VH_RELEASE_FENCE;
    private static final MethodHandle MH_VH_GET_ACQUIRE;
    private static final MethodHandle MH_VH_SET_RELEASE;
    private static final MethodHandle MH_BB_GET;
    private static final MethodHandle MH_BB_PUT;
    private static final MethodHandle MH_MS_BUFFER_ADDRESS;
    private static final boolean HAS_VARHANDLE;

    private static final MethodHandle MH_LOAD_FENCE;
    private static final MethodHandle MH_STORE_FENCE;
    private static final MethodHandle MH_GET_LONG_VOLATILE;
    private static final MethodHandle MH_PUT_ORDERED_LONG;
    private static final MethodHandle MH_COPY_MEMORY;
    private static final MethodHandle MH_DIRECT_BUFFER_ADDRESS;
    private static final long BYTE_ARRAY_BASE_OFFSET;
    private static final boolean HAS_UNSAFE;
    private static final String UNSAFE_INIT_DIAG;
    private static final String DIRECT_ADDR_INIT_DIAG;

    static {
        int feature = NativeBackend.javaFeatureVersion();
        MethodHandles.Lookup pub = MethodHandles.publicLookup();

        MethodHandle vhAcq = null;
        MethodHandle vhRel = null;
        MethodHandle vhGet = null;
        MethodHandle vhSet = null;
        boolean hasVh = false;
        if (feature >= 9) {
            try {
                Class<?> vhCls = Class.forName("java.lang.invoke.VarHandle");
                vhAcq = pub.findStatic(vhCls, "acquireFence", MethodType.methodType(void.class));
                vhRel = pub.findStatic(vhCls, "releaseFence", MethodType.methodType(void.class));
                Method bbView = MethodHandles.class.getMethod(
                    "byteBufferViewVarHandle", Class.class, ByteOrder.class
                );
                Object vh = bbView.invoke(null, long[].class, ByteOrder.LITTLE_ENDIAN);
                vhGet = pub.findVirtual(
                    vhCls, "getAcquire", MethodType.methodType(long.class, ByteBuffer.class, int.class)
                ).bindTo(vh);
                vhSet = pub.findVirtual(
                    vhCls, "setRelease", MethodType.methodType(void.class, ByteBuffer.class, int.class, long.class)
                ).bindTo(vh);
                hasVh = true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                vhAcq = null;
                vhRel = null;
                vhGet = null;
                vhSet = null;
                System.err.println("[Marrow] VarHandle init failed on Java " + feature + " (" + t + ")");
            }
        }
        MH_VH_ACQUIRE_FENCE = vhAcq;
        MH_VH_RELEASE_FENCE = vhRel;
        MH_VH_GET_ACQUIRE = vhGet;
        MH_VH_SET_RELEASE = vhSet;
        HAS_VARHANDLE = hasVh;

        MethodHandle bbGet = null;
        MethodHandle bbPut = null;
        if (feature >= 13) {
            try {
                MethodType mt = MethodType.methodType(
                    ByteBuffer.class, int.class, byte[].class, int.class, int.class
                );
                MethodType voidMt = MethodType.methodType(
                    void.class, ByteBuffer.class, int.class, byte[].class, int.class, int.class
                );
                bbGet = pub.findVirtual(ByteBuffer.class, "get", mt).asType(voidMt);
                bbPut = pub.findVirtual(ByteBuffer.class, "put", mt).asType(voidMt);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                bbGet = null;
                bbPut = null;
                System.err.println("[Marrow] ByteBuffer bulk copy init failed on Java " + feature + " (" + t + ")");
            }
        }
        MH_BB_GET = bbGet;
        MH_BB_PUT = bbPut;

        MethodHandle msBufAddr = null;
        if (feature >= NativeBackend.FFM_MIN_JAVA_FEATURE) {
            try {
                Class<?> msCls = Class.forName("java.lang.foreign.MemorySegment");
                MethodHandle ofBuf = pub.findStatic(msCls, "ofBuffer", MethodType.methodType(msCls, Buffer.class));
                MethodHandle addr = pub.findVirtual(msCls, "address", MethodType.methodType(long.class));
                msBufAddr = MethodHandles.filterReturnValue(ofBuf, addr)
                    .asType(MethodType.methodType(long.class, ByteBuffer.class));
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                msBufAddr = null;
                System.err.println("[Marrow] MemorySegment.ofBuffer init failed on Java " + feature + " (" + t + ")");
            }
        }
        MH_MS_BUFFER_ADDRESS = msBufAddr;

        MethodHandle loadFence = null;
        MethodHandle storeFence = null;
        MethodHandle getLongVol = null;
        MethodHandle putOrderedLong = null;
        MethodHandle copyMem = null;
        long byteBase = -1L;
        boolean ok = false;
        String diag = null;
        if (hasVh) {
            diag = "Skipped on Java " + feature + " (using VarHandle acquire/release)";
        } else {
            try {
                Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
                Field f = unsafeCls.getDeclaredField("theUnsafe");
                f.setAccessible(true);
                Object unsafe = f.get(null);
                MethodHandles.Lookup lk = MethodHandles.lookup();

                loadFence = lk.unreflect(unsafeCls.getMethod("loadFence")).bindTo(unsafe)
                    .asType(MethodType.methodType(void.class));
                storeFence = lk.unreflect(unsafeCls.getMethod("storeFence")).bindTo(unsafe)
                    .asType(MethodType.methodType(void.class));
                getLongVol = lk.unreflect(
                    unsafeCls.getMethod("getLongVolatile", Object.class, long.class)
                ).bindTo(unsafe).asType(MethodType.methodType(long.class, Object.class, long.class));
                putOrderedLong = lk.unreflect(
                    unsafeCls.getMethod("putOrderedLong", Object.class, long.class, long.class)
                ).bindTo(unsafe).asType(MethodType.methodType(void.class, Object.class, long.class, long.class));
                copyMem = lk.unreflect(
                    unsafeCls.getMethod("copyMemory", Object.class, long.class, Object.class, long.class, long.class)
                ).bindTo(unsafe).asType(
                    MethodType.methodType(void.class, Object.class, long.class, Object.class, long.class, long.class)
                );
                Method baseOff = unsafeCls.getMethod("arrayBaseOffset", Class.class);
                Method indexScale = unsafeCls.getMethod("arrayIndexScale", Class.class);
                int scale = ((Integer) indexScale.invoke(unsafe, byte[].class)).intValue();
                if (scale == 1) {
                    byteBase = ((Integer) baseOff.invoke(unsafe, byte[].class)).longValue();
                }
                ok = true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag = t.toString();
                System.err.println(
                    "[Marrow] sun.misc.Unsafe unavailable (" + diag + "); using synchronized volatile fallback"
                );
            }
        }
        MH_LOAD_FENCE = loadFence;
        MH_STORE_FENCE = storeFence;
        MH_GET_LONG_VOLATILE = getLongVol;
        MH_PUT_ORDERED_LONG = putOrderedLong;
        MH_COPY_MEMORY = (byteBase >= 0L) ? copyMem : null;
        BYTE_ARRAY_BASE_OFFSET = byteBase;
        HAS_UNSAFE = ok;
        UNSAFE_INIT_DIAG = diag;

        MethodHandle directAddr = null;
        String directDiag = null;
        if (msBufAddr != null) {
            directDiag = null;
        } else if (feature >= 9) {
            directDiag = "Skipped sun.nio.ch.DirectBuffer on Java " + feature;
        } else {
            try {
                Class<?> dbCls = Class.forName("sun.nio.ch.DirectBuffer");
                Method m = dbCls.getMethod("address");
                directAddr = MethodHandles.lookup().unreflect(m)
                    .asType(MethodType.methodType(long.class, Object.class));
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                directDiag = t.toString();
            }
        }
        MH_DIRECT_BUFFER_ADDRESS = directAddr;
        DIRECT_ADDR_INIT_DIAG = directDiag;
    }

    interface DirectAddressResolverForTest {
        long resolve(ByteBuffer buf);
    }

    interface LibraryLoaderForTest {
        boolean load(String absDllPath);
        boolean isLoaded();
    }

    private final List<JniOffHeapRegion> allocations = new ArrayList<JniOffHeapRegion>();
    private final List<JniOffHeapRegion> pendingAddresses = new ArrayList<JniOffHeapRegion>();
    private final AtomicBoolean bound = new AtomicBoolean();
    private long lifecycleGeneration;
    private boolean shuttingDown;
    private boolean closed;
    volatile Runnable beforePublishHookForTest;
    volatile Runnable beforeRelocateHookForTest;
    volatile Runnable beforePreloadLockHookForTest;
    volatile Runnable beforePreloadAccessHookForTest;
    volatile Runnable nativeShutdownHookForTest;
    volatile DirectAddressResolverForTest directAddressResolverForTest;
    volatile LibraryLoaderForTest libraryLoaderForTest;
    private volatile long fallbackFenceWord;

    public JniNativeBackend() {}

    /** Returns {@code true} when {@code sun.misc.Unsafe} fences and ordered accessors are active. */
    public static boolean isUnsafeAvailable() {
        return HAS_UNSAFE;
    }

    /** Returns diagnostic text if {@code sun.misc.Unsafe} failed to bind, or {@code null}. */
    public static String unsafeInitDiagnostic() {
        return UNSAFE_INIT_DIAG;
    }

    /** Returns diagnostic text if reflective {@code DirectBuffer.address()} is unavailable, or {@code null}. */
    public static String directAddressInitDiagnostic() {
        return DIRECT_ADDR_INIT_DIAG;
    }

    /** Returns the number of direct regions currently pinned by this backend instance. */
    public int trackedAllocationCount() {
        synchronized (allocations) {
            return allocations.size();
        }
    }

    /** Returns the number of pre-load direct regions still waiting for a native address refresh. */
    int pendingAddressCount() {
        synchronized (allocations) {
            return pendingAddresses.size();
        }
    }

    @Override
    public String backendName() {
        return "jni-8";
    }

    @Override
    public long hostCapBit() {
        return HostAbi.HCAP_JNI_8;
    }

    @Override
    public boolean bind(String absDllPath) {
        final long gen;
        synchronized (allocations) {
            if (closed || shuttingDown) {
                return false;
            }
            gen = lifecycleGeneration;
        }
        boolean ok = loadNativeLibrary(absDllPath);
        synchronized (allocations) {
            if (closed || shuttingDown || lifecycleGeneration != gen) {
                return false;
            }
            if (ok && !pendingAddresses.isEmpty()) {
                for (int i = 0; i < pendingAddresses.size(); i++) {
                    pendingAddresses.get(i).tryRefreshAddress();
                }
                pendingAddresses.clear();
            }
            this.bound.set(ok);
        }
        return ok;
    }

    @Override
    public boolean isBound() {
        return bound.get() && isLibraryLoaded();
    }

    @Override
    public OffHeapRegion allocAligned(long bytes, long align) {
        if (bytes <= 0L) {
            throw new IllegalArgumentException("bytes must be > 0, got " + bytes);
        }
        if (align <= 0L || (align & (align - 1L)) != 0L) {
            throw new IllegalArgumentException("align must be a positive power of two, got " + align);
        }
        long total = bytes + align;
        if (total < bytes || total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                "Allocation exceeds direct ByteBuffer limit: bytes=" + bytes + " align=" + align
            );
        }
        final long gen;
        synchronized (allocations) {
            if (closed || shuttingDown) {
                throw new IllegalStateException("JniNativeBackend is shut down");
            }
            if (allocations.size() >= MAX_ALLOCATIONS) {
                throw new IllegalStateException(
                    "JniNativeBackend allocation limit reached (" + MAX_ALLOCATIONS + ")"
                );
            }
            gen = lifecycleGeneration;
        }

        ByteBuffer raw = ByteBuffer.allocateDirect((int) total);
        long rawAddr = resolveAddress(raw);
        long alignedAddr = 0L;
        int pad = 0;
        if (rawAddr != 0L) {
            long candidate = (rawAddr + (align - 1L)) & ~(align - 1L);
            if (candidate != 0L) {
                alignedAddr = candidate;
                pad = (int) (candidate - rawAddr);
            }
        }

        ByteBuffer view = sliceAligned(raw, pad, (int) bytes);
        JniOffHeapRegion region = new JniOffHeapRegion(this, raw, view, alignedAddr, align, (int) bytes);
        Runnable hook = this.beforePublishHookForTest;
        if (hook != null) {
            hook.run();
        }
        synchronized (allocations) {
            if (closed || shuttingDown || lifecycleGeneration != gen) {
                throw new IllegalStateException("JniNativeBackend shut down during allocation");
            }
            if (allocations.size() >= MAX_ALLOCATIONS) {
                throw new IllegalStateException(
                    "JniNativeBackend allocation limit reached (" + MAX_ALLOCATIONS + ")"
                );
            }
            if (region.alignedAddr == 0L) {
                if (bound.get() || isLibraryLoaded()) {
                    region.tryRefreshAddress();
                } else {
                    pendingAddresses.add(region);
                }
            }
            allocations.add(region);
        }
        return region;
    }

    @Override
    public int abiVersion() {
        return isBound() ? MarrowNative.abiVersion() : -1;
    }

    @Override
    public int init(long frameAddr, long glLoaderAddr) {
        return isBound() ? MarrowNative.init(frameAddr, glLoaderAddr) : -1;
    }

    @Override
    public void shutdown() {
        final boolean callNativeShutdown;
        final Runnable shutdownHook;
        synchronized (allocations) {
            if (closed) {
                return;
            }
            lifecycleGeneration++;
            shuttingDown = true;
            closed = true;
            boolean wasBound = bound.getAndSet(false);
            shutdownHook = wasBound ? this.nativeShutdownHookForTest : null;
            callNativeShutdown = wasBound && (this.libraryLoaderForTest == null) && MarrowNative.loaded;
        }
        try {
            if (shutdownHook != null) {
                shutdownHook.run();
            } else if (callNativeShutdown) {
                MarrowNative.shutdown();
            }
        } catch (Throwable t) {
            System.err.println("[Marrow] JNI shutdown failed: " + t);
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        } finally {
            synchronized (allocations) {
                allocations.clear();
                pendingAddresses.clear();
                shuttingDown = false;
                lifecycleGeneration++;
            }
        }
    }

    @Override
    public int dispatch(long frameAddr, long hookBit) {
        return isBound() ? MarrowNative.dispatch(frameAddr, hookBit) : 0;
    }

    @Override
    public int pollControl(long frameAddr) {
        return isBound() ? MarrowNative.pollControl(frameAddr) : -1;
    }

    @Override
    public void onResize(long frameAddr, int width, int height) {
        if (isBound()) {
            MarrowNative.onResize(frameAddr, width, height);
        }
    }

    @Override
    public long mmapClot(long slot, String clotPath) {
        if (!isBound() || slot < 0L || slot > Integer.MAX_VALUE || clotPath == null || clotPath.isEmpty()) {
            return -1L;
        }
        return MarrowNative.mmapClot((int) slot, clotPath.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public int reloadMod(long slot, String dllPath, String shadowDir) {
        if (!isBound() || slot < 0L || slot > Integer.MAX_VALUE || dllPath == null || dllPath.isEmpty()) {
            return -1;
        }
        byte[] dllBytes = dllPath.getBytes(StandardCharsets.UTF_8);
        byte[] shadowBytes = (shadowDir == null || shadowDir.isEmpty())
            ? EMPTY_BYTES
            : shadowDir.getBytes(StandardCharsets.UTF_8);
        return MarrowNative.reloadMod((int) slot, dllBytes, shadowBytes);
    }

    @Override
    public int setConfig(long flags, String key, String val) {
        if (!isBound() || key == null || key.isEmpty()) {
            return -1;
        }
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = (val == null || val.isEmpty())
            ? EMPTY_BYTES
            : val.getBytes(StandardCharsets.UTF_8);
        return MarrowNative.setConfigFlags(flags, keyBytes, valBytes);
    }

    @Override
    public long query(long kind, long arg, long outAddr, long outCap) {
        return isBound() ? MarrowNative.query(kind, arg, outAddr, outCap) : -1L;
    }

    @Override
    public int threadEnter() {
        return isBound() ? MarrowNative.threadEnter() : 0;
    }

    @Override
    public void threadLeave() {
        if (isBound()) {
            MarrowNative.threadLeave();
        }
    }

    @Override
    public int lastTrap() {
        return isBound() ? MarrowNative.lastTrap() : 0;
    }

    @Override
    public void releaseFence() {
        if (HAS_VARHANDLE) {
            try {
                MH_VH_RELEASE_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowHandle("VarHandle.releaseFence", t);
            }
        }
        if (HAS_UNSAFE) {
            try {
                MH_STORE_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowHandle("Unsafe.storeFence", t);
            }
        }
        fallbackFenceWord = 1L;
    }

    @Override
    public void acquireFence() {
        if (HAS_VARHANDLE) {
            try {
                MH_VH_ACQUIRE_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowHandle("VarHandle.acquireFence", t);
            }
        }
        if (HAS_UNSAFE) {
            try {
                MH_LOAD_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowHandle("Unsafe.loadFence", t);
            }
        }
        if (fallbackFenceWord == Long.MIN_VALUE) {
            throw new AssertionError("unreachable volatile fence sentinel");
        }
    }

    @Override
    public long loadLongAcquire(long addr) {
        checkAlignedNativeAddr(addr);
        if (HAS_VARHANDLE) {
            JniOffHeapRegion region = findRegionForAddress(addr);
            if (region != null) {
                long base = region.alignedAddr;
                if (base != 0L) {
                    return region.loadLongAcquire(addr - base);
                }
            }
        }
        if (HAS_UNSAFE) {
            return unsafeLoadLongAcquire(addr);
        }
        throw new UnsupportedOperationException(
            "Raw-address loadLongAcquire outside tracked allocations is unavailable without sun.misc.Unsafe; "
                + "use OffHeapRegion.loadLongAcquire"
        );
    }

    @Override
    public void storeLongRelease(long addr, long value) {
        checkAlignedNativeAddr(addr);
        if (HAS_VARHANDLE) {
            JniOffHeapRegion region = findRegionForAddress(addr);
            if (region != null) {
                long base = region.alignedAddr;
                if (base != 0L) {
                    region.storeLongRelease(addr - base, value);
                    return;
                }
            }
        }
        if (HAS_UNSAFE) {
            unsafeStoreLongRelease(addr, value);
            return;
        }
        throw new UnsupportedOperationException(
            "Raw-address storeLongRelease outside tracked allocations is unavailable without sun.misc.Unsafe; "
                + "use OffHeapRegion.storeLongRelease"
        );
    }

    private JniOffHeapRegion findRegionForAddress(long addr) {
        synchronized (allocations) {
            for (int i = 0; i < allocations.size(); i++) {
                JniOffHeapRegion r = allocations.get(i);
                long base = r.address();
                if (base != 0L && r.size >= 8
                        && Long.compareUnsigned(addr, base) >= 0
                        && Long.compareUnsigned(addr - base, (long) r.size - 8L) <= 0) {
                    return r;
                }
            }
        }
        return null;
    }

    boolean isLibraryLoaded() {
        LibraryLoaderForTest loader = this.libraryLoaderForTest;
        return loader != null ? loader.isLoaded() : MarrowNative.loaded;
    }

    private boolean loadNativeLibrary(String absDllPath) {
        LibraryLoaderForTest loader = this.libraryLoaderForTest;
        return loader != null ? loader.load(absDllPath) : MarrowNative.loadLibrary(absDllPath);
    }

    long resolveAddress(ByteBuffer buf) {
        DirectAddressResolverForTest resolver = this.directAddressResolverForTest;
        if (resolver != null) {
            return resolver.resolve(buf);
        }
        return resolveDirectAddress(buf);
    }

    static ByteBuffer sliceAligned(ByteBuffer root, int pad, int size) {
        ByteBuffer slice = root.duplicate();
        slice.position(pad);
        slice.limit(pad + size);
        return slice.slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    static void shiftPrefixRight(ByteBuffer root, int size, int pad) {
        ByteBuffer dup = root.duplicate();
        byte[] tmp = new byte[Math.min(size, ZERO_CHUNK.length)];
        int rem = size;
        while (rem > 0) {
            int chunk = Math.min(rem, tmp.length);
            int srcOff = rem - chunk;
            dup.limit(srcOff + chunk);
            dup.position(srcOff);
            dup.get(tmp, 0, chunk);
            dup.limit(srcOff + pad + chunk);
            dup.position(srcOff + pad);
            dup.put(tmp, 0, chunk);
            rem = srcOff;
        }
    }

    static long resolveDirectAddress(ByteBuffer buf) {
        if (MarrowNative.loaded) {
            long addr = MarrowNative.directBufferAddress(buf);
            if (addr != 0L) {
                return addr;
            }
        }
        if (MH_MS_BUFFER_ADDRESS != null) {
            try {
                return (long) MH_MS_BUFFER_ADDRESS.invokeExact(buf);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] MemorySegment.ofBuffer().address() failed: " + t);
            }
        }
        if (MH_DIRECT_BUFFER_ADDRESS != null) {
            try {
                return (long) MH_DIRECT_BUFFER_ADDRESS.invokeExact((Object) buf);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                System.err.println("[Marrow] DirectBuffer.address() invocation failed: " + t);
            }
        }
        return 0L;
    }

    private static void checkAlignedNativeAddr(long addr) {
        if (addr == 0L || (addr & 7L) != 0L) {
            throw new IllegalArgumentException(
                "Native cursor address must be non-zero and 8-byte aligned: 0x" + Long.toHexString(addr)
            );
        }
    }

    static long unsafeLoadLongAcquire(long addr) {
        try {
            long v = (long) MH_GET_LONG_VOLATILE.invokeExact((Object) null, addr);
            MH_LOAD_FENCE.invokeExact();
            return NATIVE_LE ? v : Long.reverseBytes(v);
        } catch (Throwable t) {
            throw rethrowUnsafe("getLongVolatile/loadFence", t);
        }
    }

    static void unsafeStoreLongRelease(long addr, long value) {
        long le = NATIVE_LE ? value : Long.reverseBytes(value);
        try {
            // storeFence provides LoadStore | StoreStore so prior payload reads and writes
            // cannot reorder past the cursor publish on weakly ordered CPUs (ARM64).
            MH_STORE_FENCE.invokeExact();
            MH_PUT_ORDERED_LONG.invokeExact((Object) null, addr, le);
        } catch (Throwable t) {
            throw rethrowUnsafe("storeFence/putOrderedLong", t);
        }
    }

    static void unsafeCopyToArray(long srcAddr, byte[] dst, int dstOff, int len) {
        try {
            MH_COPY_MEMORY.invokeExact(
                (Object) null, srcAddr, (Object) dst, BYTE_ARRAY_BASE_OFFSET + dstOff, (long) len
            );
        } catch (Throwable t) {
            throw rethrowUnsafe("copyMemory(native->array)", t);
        }
    }

    static void unsafeCopyFromArray(byte[] src, int srcOff, long dstAddr, int len) {
        try {
            MH_COPY_MEMORY.invokeExact(
                (Object) src, BYTE_ARRAY_BASE_OFFSET + srcOff, (Object) null, dstAddr, (long) len
            );
        } catch (Throwable t) {
            throw rethrowUnsafe("copyMemory(array->native)", t);
        }
    }

    private static RuntimeException rethrowUnsafe(String op, Throwable t) {
        return rethrowHandle("Unsafe." + op, t);
    }

    private static RuntimeException rethrowHandle(String op, Throwable t) {
        System.err.println("[Marrow] " + op + " failed: " + t);
        if (t instanceof Error) {
            throw (Error) t;
        }
        return new IllegalStateException(op + " failed", t);
    }

    private static final class JniOffHeapRegion implements OffHeapRegion {
        private final JniNativeBackend owner;
        // Keeps the over-allocated backing direct buffer reachable for the lifetime of this view
        // and supplies the base buffer for post-load address resolution on Java 9..21.
        private final ByteBuffer rootBuffer;
        private volatile ByteBuffer view;
        private volatile long alignedAddr;
        private final long alignment;
        private final int size;
        private final Object cursorLock = new Object();

        JniOffHeapRegion(
            JniNativeBackend owner,
            ByteBuffer rootBuffer,
            ByteBuffer view,
            long alignedAddr,
            long alignment,
            int size
        ) {
            this.owner = owner;
            this.rootBuffer = rootBuffer;
            this.view = view;
            this.alignedAddr = alignedAddr;
            this.alignment = alignment;
            this.size = size;
        }

        long tryRefreshAddress() {
            long cur = this.alignedAddr;
            if (cur != 0L || !owner.isLibraryLoaded()) {
                return cur;
            }
            long rawAddr = owner.resolveAddress(rootBuffer);
            if (rawAddr == 0L) {
                return 0L;
            }
            long aligned = (rawAddr + (alignment - 1L)) & ~(alignment - 1L);
            if (aligned == 0L) {
                return 0L;
            }
            int pad = (int) (aligned - rawAddr);
            synchronized (cursorLock) {
                cur = this.alignedAddr;
                if (cur != 0L) {
                    return cur;
                }
                if (pad != 0) {
                    Runnable hook = owner.beforeRelocateHookForTest;
                    if (hook != null) {
                        hook.run();
                    }
                    shiftPrefixRight(rootBuffer, size, pad);
                    this.view = sliceAligned(rootBuffer, pad, size);
                }
                // Publish alignedAddr after shiftPrefixRight and view replacement so threads
                // observing alignedAddr != 0L take the lock-free fast path against the final view.
                this.alignedAddr = aligned;
                return aligned;
            }
        }

        private void runPreloadLockHook() {
            Runnable hook = owner.beforePreloadLockHookForTest;
            if (hook != null) {
                hook.run();
            }
        }

        private ByteBuffer preloadViewForAccess() {
            ByteBuffer v = this.view;
            Runnable hook = owner.beforePreloadAccessHookForTest;
            if (hook != null && this.alignedAddr == 0L) {
                hook.run();
            }
            return v;
        }

        private int checkBounds(long offset, long len) {
            if (offset < 0L || len < 0L || offset > size || len > (size - offset)) {
                throw new IndexOutOfBoundsException(
                    "OffHeapRegion bounds exceeded: offset=" + offset + " len=" + len + " size=" + size
                );
            }
            return (int) offset;
        }

        private static void checkArrayBounds(byte[] arr, int off, int len) {
            if (arr == null || off < 0 || len < 0 || off > arr.length - len) {
                throw new IndexOutOfBoundsException(
                    "Byte array bounds exceeded: off=" + off + " len=" + len
                );
            }
        }

        @Override
        public long address() {
            long addr = this.alignedAddr;
            return addr != 0L ? addr : tryRefreshAddress();
        }

        @Override
        public long byteSize() {
            return size;
        }

        @Override
        public byte getByte(long offset) {
            int pos = checkBounds(offset, 1L);
            if (this.alignedAddr != 0L) {
                return this.view.get(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().get(pos);
            }
        }

        @Override
        public short getShort(long offset) {
            int pos = checkBounds(offset, 2L);
            if (this.alignedAddr != 0L) {
                return this.view.getShort(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().getShort(pos);
            }
        }

        @Override
        public int getInt(long offset) {
            int pos = checkBounds(offset, 4L);
            if (this.alignedAddr != 0L) {
                return this.view.getInt(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().getInt(pos);
            }
        }

        @Override
        public long getLong(long offset) {
            int pos = checkBounds(offset, 8L);
            if (this.alignedAddr != 0L) {
                return this.view.getLong(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().getLong(pos);
            }
        }

        @Override
        public float getFloat(long offset) {
            int pos = checkBounds(offset, 4L);
            if (this.alignedAddr != 0L) {
                return this.view.getFloat(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().getFloat(pos);
            }
        }

        @Override
        public double getDouble(long offset) {
            int pos = checkBounds(offset, 8L);
            if (this.alignedAddr != 0L) {
                return this.view.getDouble(pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                return preloadViewForAccess().getDouble(pos);
            }
        }

        @Override
        public void putByte(long offset, byte value) {
            int pos = checkBounds(offset, 1L);
            if (this.alignedAddr != 0L) {
                this.view.put(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().put(pos, value);
            }
        }

        @Override
        public void putShort(long offset, short value) {
            int pos = checkBounds(offset, 2L);
            if (this.alignedAddr != 0L) {
                this.view.putShort(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().putShort(pos, value);
            }
        }

        @Override
        public void putInt(long offset, int value) {
            int pos = checkBounds(offset, 4L);
            if (this.alignedAddr != 0L) {
                this.view.putInt(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().putInt(pos, value);
            }
        }

        @Override
        public void putLong(long offset, long value) {
            int pos = checkBounds(offset, 8L);
            if (this.alignedAddr != 0L) {
                this.view.putLong(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().putLong(pos, value);
            }
        }

        @Override
        public void putFloat(long offset, float value) {
            int pos = checkBounds(offset, 4L);
            if (this.alignedAddr != 0L) {
                this.view.putFloat(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().putFloat(pos, value);
            }
        }

        @Override
        public void putDouble(long offset, double value) {
            int pos = checkBounds(offset, 8L);
            if (this.alignedAddr != 0L) {
                this.view.putDouble(pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                preloadViewForAccess().putDouble(pos, value);
            }
        }

        @Override
        public void getBytes(long offset, byte[] dst, int dstOff, int len) {
            checkArrayBounds(dst, dstOff, len);
            int pos = checkBounds(offset, len);
            if (len == 0) {
                return;
            }
            long addr = this.alignedAddr;
            if (addr != 0L) {
                getBytesUnlocked(this.view, addr, pos, dst, dstOff, len);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                ByteBuffer v = preloadViewForAccess();
                getBytesUnlocked(v, this.alignedAddr, pos, dst, dstOff, len);
            }
        }

        private static void getBytesUnlocked(ByteBuffer v, long addr, int pos, byte[] dst, int dstOff, int len) {
            if (MH_BB_GET != null) {
                try {
                    MH_BB_GET.invokeExact(v, pos, dst, dstOff, len);
                    return;
                } catch (Throwable t) {
                    throw rethrowHandle("ByteBuffer.get", t);
                }
            }
            if (addr != 0L && MH_COPY_MEMORY != null) {
                unsafeCopyToArray(addr + pos, dst, dstOff, len);
                return;
            }
            // duplicate() isolates position/limit so concurrent reader/writer threads on
            // disjoint SPSC ring ranges never race on Java 8 (no absolute bulk get).
            ByteBuffer dup = v.duplicate();
            dup.position(pos);
            dup.get(dst, dstOff, len);
        }

        @Override
        public void putBytes(long offset, byte[] src, int srcOff, int len) {
            checkArrayBounds(src, srcOff, len);
            int pos = checkBounds(offset, len);
            if (len == 0) {
                return;
            }
            long addr = this.alignedAddr;
            if (addr != 0L) {
                putBytesUnlocked(this.view, addr, pos, src, srcOff, len);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                ByteBuffer v = preloadViewForAccess();
                putBytesUnlocked(v, this.alignedAddr, pos, src, srcOff, len);
            }
        }

        private static void putBytesUnlocked(ByteBuffer v, long addr, int pos, byte[] src, int srcOff, int len) {
            if (MH_BB_PUT != null) {
                try {
                    MH_BB_PUT.invokeExact(v, pos, src, srcOff, len);
                    return;
                } catch (Throwable t) {
                    throw rethrowHandle("ByteBuffer.put", t);
                }
            }
            if (addr != 0L && MH_COPY_MEMORY != null) {
                unsafeCopyFromArray(src, srcOff, addr + pos, len);
                return;
            }
            ByteBuffer dup = v.duplicate();
            dup.position(pos);
            dup.put(src, srcOff, len);
        }

        @Override
        public long loadLongAcquire(long offset) {
            int pos = checkBounds(offset, 8L);
            if ((pos & 7) != 0) {
                throw new IllegalArgumentException("loadLongAcquire offset must be 8-byte aligned: " + offset);
            }
            long addr = this.alignedAddr;
            if (addr != 0L) {
                return loadLongAcquireUnlocked(this.view, addr, pos);
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                ByteBuffer v = preloadViewForAccess();
                long lockedAddr = this.alignedAddr;
                if (lockedAddr != 0L) {
                    return loadLongAcquireUnlocked(v, lockedAddr, pos);
                }
                return v.getLong(pos);
            }
        }

        private long loadLongAcquireUnlocked(ByteBuffer v, long addr, int pos) {
            if (HAS_VARHANDLE && (addr & 7L) == 0L) {
                try {
                    return (long) MH_VH_GET_ACQUIRE.invokeExact(v, pos);
                } catch (Throwable t) {
                    throw rethrowHandle("VarHandle.getAcquire", t);
                }
            }
            if (addr != 0L && HAS_UNSAFE) {
                return unsafeLoadLongAcquire(addr + pos);
            }
            synchronized (cursorLock) {
                return v.getLong(pos);
            }
        }

        @Override
        public void storeLongRelease(long offset, long value) {
            int pos = checkBounds(offset, 8L);
            if ((pos & 7) != 0) {
                throw new IllegalArgumentException("storeLongRelease offset must be 8-byte aligned: " + offset);
            }
            long addr = this.alignedAddr;
            if (addr != 0L) {
                storeLongReleaseUnlocked(this.view, addr, pos, value);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                ByteBuffer v = preloadViewForAccess();
                long lockedAddr = this.alignedAddr;
                if (lockedAddr != 0L) {
                    storeLongReleaseUnlocked(v, lockedAddr, pos, value);
                    return;
                }
                v.putLong(pos, value);
            }
        }

        private void storeLongReleaseUnlocked(ByteBuffer v, long addr, int pos, long value) {
            if (HAS_VARHANDLE && (addr & 7L) == 0L) {
                try {
                    MH_VH_SET_RELEASE.invokeExact(v, pos, value);
                    return;
                } catch (Throwable t) {
                    throw rethrowHandle("VarHandle.setRelease", t);
                }
            }
            if (addr != 0L && HAS_UNSAFE) {
                unsafeStoreLongRelease(addr + pos, value);
                return;
            }
            synchronized (cursorLock) {
                v.putLong(pos, value);
            }
        }

        @Override
        public void fillZero(long offset, long len) {
            int pos = checkBounds(offset, len);
            int rem = (int) len;
            if (rem == 0) {
                return;
            }
            long addr = this.alignedAddr;
            if (addr != 0L) {
                fillZeroUnlocked(this.view, addr, pos, rem);
                return;
            }
            runPreloadLockHook();
            synchronized (cursorLock) {
                ByteBuffer v = preloadViewForAccess();
                fillZeroUnlocked(v, this.alignedAddr, pos, rem);
            }
        }

        private static void fillZeroUnlocked(ByteBuffer v, long addr, int pos, int rem) {
            int cur = pos;
            while (rem > 0) {
                int chunk = Math.min(rem, ZERO_CHUNK.length);
                putBytesUnlocked(v, addr, cur, ZERO_CHUNK, 0, chunk);
                cur += chunk;
                rem -= chunk;
            }
        }
    }
}
