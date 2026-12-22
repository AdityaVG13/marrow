package com.marrow.hostcore;

import com.marrow.bridge.MarrowNative;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Java 8..21 {@link NativeBackend} backed by {@link MarrowNative} JNI forwarders and
 * little-endian direct {@link ByteBuffer}s.
 *
 * <p>Uses {@code sun.misc.Unsafe} ({@code loadFence}, {@code storeFence}, {@code getLongVolatile},
 * {@code putOrderedLong}, and {@code copyMemory}) bound once via {@link MethodHandle} for ARM64
 * and x86_64 acquire/release ordering without requiring JDK-internal compile-time APIs under
 * {@code --release 8}. When {@code Unsafe} or a raw native buffer address is unavailable, falls
 * back to explicit {@code volatile} fence and per-region lock-ordered {@code ByteBuffer} cursor ops.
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
        MethodHandle loadFence = null;
        MethodHandle storeFence = null;
        MethodHandle getLongVol = null;
        MethodHandle putOrderedLong = null;
        MethodHandle copyMem = null;
        long byteBase = -1L;
        boolean ok = false;
        String diag = null;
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
            diag = t.toString();
            System.err.println("[Marrow] sun.misc.Unsafe unavailable (" + diag + "); using synchronized volatile fallback");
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
        try {
            Class<?> dbCls = Class.forName("sun.nio.ch.DirectBuffer");
            Method m = dbCls.getMethod("address");
            directAddr = MethodHandles.lookup().unreflect(m)
                .asType(MethodType.methodType(long.class, Object.class));
        } catch (Throwable t) {
            directDiag = t.toString();
        }
        MH_DIRECT_BUFFER_ADDRESS = directAddr;
        DIRECT_ADDR_INIT_DIAG = directDiag;
    }

    private final List<JniOffHeapRegion> allocations = new ArrayList<JniOffHeapRegion>();
    private final AtomicBoolean warnedConfigFlags = new AtomicBoolean();
    private volatile boolean bound;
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
        boolean ok = MarrowNative.loadLibrary(absDllPath);
        this.bound = ok;
        return ok;
    }

    @Override
    public boolean isBound() {
        return bound && MarrowNative.loaded;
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
        synchronized (allocations) {
            if (allocations.size() >= MAX_ALLOCATIONS) {
                throw new IllegalStateException(
                    "JniNativeBackend allocation limit reached (" + MAX_ALLOCATIONS + ")"
                );
            }
        }

        ByteBuffer raw = ByteBuffer.allocateDirect((int) total);
        long rawAddr = resolveDirectAddress(raw);
        long alignedAddr = 0L;
        int pad = 0;
        if (rawAddr != 0L) {
            alignedAddr = (rawAddr + (align - 1L)) & ~(align - 1L);
            pad = (int) (alignedAddr - rawAddr);
        }

        ByteBuffer slice = raw.duplicate();
        slice.position(pad);
        slice.limit(pad + (int) bytes);
        ByteBuffer view = slice.slice().order(ByteOrder.LITTLE_ENDIAN);

        JniOffHeapRegion region = new JniOffHeapRegion(raw, view, alignedAddr, (int) bytes);
        synchronized (allocations) {
            if (allocations.size() >= MAX_ALLOCATIONS) {
                throw new IllegalStateException(
                    "JniNativeBackend allocation limit reached (" + MAX_ALLOCATIONS + ")"
                );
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
        boolean wasBound = isBound();
        bound = false;
        try {
            if (wasBound) {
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
        if (flags != 0L && warnedConfigFlags.compareAndSet(false, true)) {
            System.err.println(
                "[Marrow] JNI setConfig currently forwards flags=0 (non-zero flags=0x"
                    + Long.toHexString(flags)
                    + " await setConfigFlags export in packages/runtime/jni_exports.blood)"
            );
        }
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        byte[] valBytes = (val == null || val.isEmpty())
            ? EMPTY_BYTES
            : val.getBytes(StandardCharsets.UTF_8);
        return MarrowNative.setConfig(keyBytes, valBytes);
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
        if (HAS_UNSAFE) {
            try {
                MH_STORE_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowUnsafe("storeFence", t);
            }
        }
        fallbackFenceWord = 1L;
    }

    @Override
    public void acquireFence() {
        if (HAS_UNSAFE) {
            try {
                MH_LOAD_FENCE.invokeExact();
                return;
            } catch (Throwable t) {
                throw rethrowUnsafe("loadFence", t);
            }
        }
        if (fallbackFenceWord == Long.MIN_VALUE) {
            throw new AssertionError("unreachable volatile fence sentinel");
        }
    }

    @Override
    public long loadLongAcquire(long addr) {
        checkAlignedNativeAddr(addr);
        if (!HAS_UNSAFE) {
            throw new UnsupportedOperationException(
                "Raw-address loadLongAcquire requires sun.misc.Unsafe; use OffHeapRegion.loadLongAcquire"
            );
        }
        return unsafeLoadLongAcquire(addr);
    }

    @Override
    public void storeLongRelease(long addr, long value) {
        checkAlignedNativeAddr(addr);
        if (!HAS_UNSAFE) {
            throw new UnsupportedOperationException(
                "Raw-address storeLongRelease requires sun.misc.Unsafe; use OffHeapRegion.storeLongRelease"
            );
        }
        unsafeStoreLongRelease(addr, value);
    }

    private static long resolveDirectAddress(ByteBuffer buf) {
        if (MarrowNative.loaded) {
            long addr = MarrowNative.directBufferAddress(buf);
            if (addr != 0L) {
                return addr;
            }
        }
        if (MH_DIRECT_BUFFER_ADDRESS != null) {
            try {
                return (long) MH_DIRECT_BUFFER_ADDRESS.invokeExact((Object) buf);
            } catch (Throwable t) {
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
        System.err.println("[Marrow] Unsafe." + op + " failed: " + t);
        if (t instanceof Error) {
            throw (Error) t;
        }
        return new IllegalStateException("Unsafe." + op + " failed", t);
    }

    private static final class JniOffHeapRegion implements OffHeapRegion {
        // Keeps the over-allocated backing direct buffer reachable for the lifetime of this view.
        @SuppressWarnings("unused")
        private final ByteBuffer rootBuffer;
        private final ByteBuffer view;
        private final long alignedAddr;
        private final int size;
        private final Object cursorLock = new Object();

        JniOffHeapRegion(ByteBuffer rootBuffer, ByteBuffer view, long alignedAddr, int size) {
            this.rootBuffer = rootBuffer;
            this.view = view;
            this.alignedAddr = alignedAddr;
            this.size = size;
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
            return alignedAddr;
        }

        @Override
        public long byteSize() {
            return size;
        }

        @Override
        public byte getByte(long offset) {
            return view.get(checkBounds(offset, 1L));
        }

        @Override
        public short getShort(long offset) {
            return view.getShort(checkBounds(offset, 2L));
        }

        @Override
        public int getInt(long offset) {
            return view.getInt(checkBounds(offset, 4L));
        }

        @Override
        public long getLong(long offset) {
            return view.getLong(checkBounds(offset, 8L));
        }

        @Override
        public float getFloat(long offset) {
            return view.getFloat(checkBounds(offset, 4L));
        }

        @Override
        public double getDouble(long offset) {
            return view.getDouble(checkBounds(offset, 8L));
        }

        @Override
        public void putByte(long offset, byte value) {
            view.put(checkBounds(offset, 1L), value);
        }

        @Override
        public void putShort(long offset, short value) {
            view.putShort(checkBounds(offset, 2L), value);
        }

        @Override
        public void putInt(long offset, int value) {
            view.putInt(checkBounds(offset, 4L), value);
        }

        @Override
        public void putLong(long offset, long value) {
            view.putLong(checkBounds(offset, 8L), value);
        }

        @Override
        public void putFloat(long offset, float value) {
            view.putFloat(checkBounds(offset, 4L), value);
        }

        @Override
        public void putDouble(long offset, double value) {
            view.putDouble(checkBounds(offset, 8L), value);
        }

        @Override
        public void getBytes(long offset, byte[] dst, int dstOff, int len) {
            checkArrayBounds(dst, dstOff, len);
            int pos = checkBounds(offset, len);
            if (len == 0) {
                return;
            }
            if (alignedAddr != 0L && MH_COPY_MEMORY != null) {
                unsafeCopyToArray(alignedAddr + pos, dst, dstOff, len);
                return;
            }
            // duplicate() isolates position/limit so concurrent reader/writer threads on
            // disjoint SPSC ring ranges never race on Java 8 (no absolute bulk get).
            ByteBuffer dup = view.duplicate();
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
            if (alignedAddr != 0L && MH_COPY_MEMORY != null) {
                unsafeCopyFromArray(src, srcOff, alignedAddr + pos, len);
                return;
            }
            ByteBuffer dup = view.duplicate();
            dup.position(pos);
            dup.put(src, srcOff, len);
        }

        @Override
        public long loadLongAcquire(long offset) {
            int pos = checkBounds(offset, 8L);
            if ((pos & 7) != 0) {
                throw new IllegalArgumentException("loadLongAcquire offset must be 8-byte aligned: " + offset);
            }
            if (alignedAddr != 0L && HAS_UNSAFE) {
                return unsafeLoadLongAcquire(alignedAddr + pos);
            }
            synchronized (cursorLock) {
                return view.getLong(pos);
            }
        }

        @Override
        public void storeLongRelease(long offset, long value) {
            int pos = checkBounds(offset, 8L);
            if ((pos & 7) != 0) {
                throw new IllegalArgumentException("storeLongRelease offset must be 8-byte aligned: " + offset);
            }
            if (alignedAddr != 0L && HAS_UNSAFE) {
                unsafeStoreLongRelease(alignedAddr + pos, value);
                return;
            }
            synchronized (cursorLock) {
                view.putLong(pos, value);
            }
        }

        @Override
        public void fillZero(long offset, long len) {
            int pos = checkBounds(offset, len);
            int rem = (int) len;
            int cur = pos;
            while (rem > 0) {
                int chunk = Math.min(rem, ZERO_CHUNK.length);
                putBytes(cur, ZERO_CHUNK, 0, chunk);
                cur += chunk;
                rem -= chunk;
            }
        }
    }
}
