package com.marrow.hostcore;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.lang.ref.Reference;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Java 25 multi-release {@link NativeBackend} using the Foreign Function & Memory API.
 *
 * <p>Package-private so {@code META-INF/versions/25/com/marrow/hostcore/FfmNativeBackend.class}
 * passes {@code jar --validate} without adding a new public entry outside the base release.
 * Instantiated by {@link NativeBackend#create()} on Java 22+.
 *
 * <p>All native library mappings and long-lived off-heap allocations live in {@link Arena#global()}
 * so Windows {@code FreeLibrary} is never called during JVM teardown (preserving {@code BLD-001}
 * safety). Atomic 64-bit cursor loads/stores use a 64-bit-aligned little-endian {@link VarHandle}
 * with {@code getAcquire} and {@code setRelease}.
 */
final class FfmNativeBackend implements NativeBackend {
    private static final int SCRATCH_BYTES = 64 * 1024;
    private static final byte[] EMPTY_BYTES = new byte[0];

    private static final ValueLayout.OfShort SHORT_LE =
        ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE =
        ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG_LE =
        ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE =
        ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfDouble DOUBLE_LE =
        ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    // 8-byte aligned layout required by VarHandle getAcquire/setRelease atomic access modes.
    private static final VarHandle VH_LONG_ALIGNED_LE =
        ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN).varHandle();

    // Thread-local 64 KiB scratch buffer reclaimed automatically when the owning thread exits.
    private static final ThreadLocal<MemorySegment> SCRATCH = ThreadLocal.withInitial(
        () -> Arena.ofAuto().allocate(SCRATCH_BYTES, 8L)
    );

    private volatile boolean bound;
    private MethodHandle fnAbi;
    private MethodHandle fnInit;
    private MethodHandle fnShutdown;
    private MethodHandle fnDispatch;
    private MethodHandle fnResize;
    private MethodHandle fnPoll;
    private MethodHandle fnReload;
    private MethodHandle fnMmap;
    private MethodHandle fnQuery;
    private MethodHandle fnSetCfg;
    private MethodHandle fnThreadEnter;
    private MethodHandle fnThreadLeave;
    private MethodHandle fnLastTrap;
    private final AtomicBoolean warnedMissingTls = new AtomicBoolean();

    FfmNativeBackend() {}

    @Override
    public String backendName() {
        return "ffm-25";
    }

    @Override
    public long hostCapBit() {
        return HostAbi.HCAP_FFM_25;
    }

    @Override
    @SuppressWarnings("restricted")
    public synchronized boolean bind(String absDllPath) {
        if (bound) {
            return true;
        }
        if (absDllPath == null || absDllPath.isEmpty()) {
            System.err.println("[Marrow] FFM bind skipped: native library path is empty");
            return false;
        }
        try {
            Path path = Path.of(absDllPath).toAbsolutePath();
            SymbolLookup lib = SymbolLookup.libraryLookup(path, Arena.global());
            Linker linker = Linker.nativeLinker();

            fnAbi = linker.downcallHandle(
                lib.findOrThrow("marrow_abi_version"),
                FunctionDescriptor.of(JAVA_INT)
            );
            fnInit = linker.downcallHandle(
                lib.findOrThrow("marrow_init"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG)
            );
            fnShutdown = linker.downcallHandle(
                lib.findOrThrow("marrow_shutdown"),
                FunctionDescriptor.ofVoid()
            );
            fnDispatch = linker.downcallHandle(
                lib.findOrThrow("marrow_dispatch"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG)
            );
            fnResize = linker.downcallHandle(
                lib.findOrThrow("marrow_on_resize"),
                FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT, JAVA_INT)
            );
            fnPoll = linker.downcallHandle(
                lib.findOrThrow("marrow_poll_control"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG)
            );
            fnReload = linker.downcallHandle(
                lib.findOrThrow("marrow_reload_mod"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            fnMmap = linker.downcallHandle(
                lib.findOrThrow("marrow_mmap_clot"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            fnQuery = linker.downcallHandle(
                lib.findOrThrow("marrow_query"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            fnSetCfg = linker.downcallHandle(
                lib.findOrThrow("marrow_set_config"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );

            fnThreadEnter = bindOptional(linker, lib.find("blood_thread_enter"), FunctionDescriptor.of(JAVA_INT));
            fnThreadLeave = bindOptional(linker, lib.find("blood_thread_leave"), FunctionDescriptor.ofVoid());
            Optional<MemorySegment> trapSym = lib.find("blood_cdylib_last_trap")
                .or(() -> lib.find("blood_take_last_trap"));
            fnLastTrap = bindOptional(linker, trapSym, FunctionDescriptor.of(JAVA_INT));
            if ((fnThreadEnter == null || fnThreadLeave == null || fnLastTrap == null)
                && warnedMissingTls.compareAndSet(false, true)) {
                System.err.println(
                    "[Marrow] FFM note: optional Blood TLS/trap symbols missing from " + path.getFileName()
                );
            }

            bound = true;
            return true;
        } catch (Throwable t) {
            handleError("bind(" + absDllPath + ")", t);
            return false;
        }
    }

    @SuppressWarnings("restricted")
    private static MethodHandle bindOptional(
        Linker linker, Optional<MemorySegment> sym, FunctionDescriptor desc
    ) {
        return sym.map(s -> linker.downcallHandle(s, desc)).orElse(null);
    }

    @Override
    public boolean isBound() {
        return bound;
    }

    @Override
    public OffHeapRegion allocAligned(long bytes, long align) {
        if (bytes <= 0L) {
            throw new IllegalArgumentException("bytes must be > 0, got " + bytes);
        }
        if (align <= 0L || (align & (align - 1L)) != 0L) {
            throw new IllegalArgumentException("align must be a positive power of two, got " + align);
        }
        MemorySegment seg = Arena.global().allocate(bytes, align);
        seg.fill((byte) 0);
        return new FfmOffHeapRegion(seg);
    }

    @Override
    public int abiVersion() {
        if (!bound) {
            return -1;
        }
        try {
            return (int) fnAbi.invokeExact();
        } catch (Throwable t) {
            handleError("abiVersion", t);
            return -1;
        }
    }

    @Override
    public int init(long frameAddr, long glLoaderAddr) {
        if (!bound) {
            return -1;
        }
        try {
            return (int) fnInit.invokeExact(frameAddr, glLoaderAddr);
        } catch (Throwable t) {
            handleError("init", t);
            return -1;
        }
    }

    @Override
    public synchronized void shutdown() {
        if (!bound) {
            return;
        }
        try {
            fnShutdown.invokeExact();
        } catch (Throwable t) {
            handleError("shutdown", t);
        }
    }

    @Override
    public int dispatch(long frameAddr, long hookBit) {
        if (!bound) {
            return 0;
        }
        try {
            return (int) fnDispatch.invokeExact(frameAddr, hookBit);
        } catch (Throwable t) {
            handleError("dispatch", t);
            return 0;
        }
    }

    @Override
    public int pollControl(long frameAddr) {
        if (!bound) {
            return -1;
        }
        try {
            return (int) fnPoll.invokeExact(frameAddr);
        } catch (Throwable t) {
            handleError("pollControl", t);
            return -1;
        }
    }

    @Override
    public void onResize(long frameAddr, int width, int height) {
        if (!bound) {
            return;
        }
        try {
            fnResize.invokeExact(frameAddr, width, height);
        } catch (Throwable t) {
            handleError("onResize", t);
        }
    }

    @Override
    public long mmapClot(long slot, String clotPath) {
        if (!bound || slot < 0L || clotPath == null || clotPath.isEmpty()) {
            return -1L;
        }
        byte[] utf8 = clotPath.getBytes(StandardCharsets.UTF_8);
        try {
            if (utf8.length <= SCRATCH_BYTES) {
                MemorySegment scratch = SCRATCH.get();
                MemorySegment.copy(utf8, 0, scratch, JAVA_BYTE, 0L, utf8.length);
                try {
                    return (long) fnMmap.invokeExact(slot, scratch.address(), (long) utf8.length);
                } finally {
                    Reference.reachabilityFence(scratch);
                }
            }
            try (Arena tmp = Arena.ofConfined()) {
                MemorySegment seg = tmp.allocateFrom(JAVA_BYTE, utf8);
                return (long) fnMmap.invokeExact(slot, seg.address(), (long) utf8.length);
            }
        } catch (Throwable t) {
            handleError("mmapClot", t);
            return -1L;
        }
    }

    @Override
    public int reloadMod(long slot, String dllPath, String shadowDir) {
        if (!bound || slot < 0L || dllPath == null || dllPath.isEmpty()) {
            return -1;
        }
        return invokeTwoUtf8("reloadMod", fnReload, slot, dllPath, shadowDir);
    }

    @Override
    public int setConfig(long flags, String key, String val) {
        if (!bound || key == null || key.isEmpty()) {
            return -1;
        }
        return invokeTwoUtf8("setConfig", fnSetCfg, flags, key, val);
    }

    private int invokeTwoUtf8(String op, MethodHandle fn, long first, String s1, String s2) {
        byte[] b1 = s1.getBytes(StandardCharsets.UTF_8);
        byte[] b2 = (s2 == null || s2.isEmpty()) ? EMPTY_BYTES : s2.getBytes(StandardCharsets.UTF_8);
        long need = (long) b1.length + (long) b2.length;
        try {
            if (need <= SCRATCH_BYTES) {
                MemorySegment scratch = SCRATCH.get();
                long base = scratch.address();
                long p1 = b1.length == 0 ? 0L : base;
                long p2 = b2.length == 0 ? 0L : base + b1.length;
                if (b1.length > 0) {
                    MemorySegment.copy(b1, 0, scratch, JAVA_BYTE, 0L, b1.length);
                }
                if (b2.length > 0) {
                    MemorySegment.copy(b2, 0, scratch, JAVA_BYTE, b1.length, b2.length);
                }
                try {
                    return (int) fn.invokeExact(first, p1, (long) b1.length, p2, (long) b2.length);
                } finally {
                    Reference.reachabilityFence(scratch);
                }
            }
            try (Arena tmp = Arena.ofConfined()) {
                MemorySegment m1 = b1.length == 0 ? MemorySegment.NULL : tmp.allocateFrom(JAVA_BYTE, b1);
                MemorySegment m2 = b2.length == 0 ? MemorySegment.NULL : tmp.allocateFrom(JAVA_BYTE, b2);
                return (int) fn.invokeExact(first, m1.address(), (long) b1.length, m2.address(), (long) b2.length);
            }
        } catch (Throwable t) {
            handleError(op, t);
            return -1;
        }
    }

    @Override
    public long query(long kind, long arg, long outAddr, long outCap) {
        if (!bound) {
            return -1L;
        }
        try {
            return (long) fnQuery.invokeExact(kind, arg, outAddr, outCap);
        } catch (Throwable t) {
            handleError("query", t);
            return -1L;
        }
    }

    @Override
    public int threadEnter() {
        if (!bound || fnThreadEnter == null) {
            return 0;
        }
        try {
            return (int) fnThreadEnter.invokeExact();
        } catch (Throwable t) {
            handleError("threadEnter", t);
            return -1;
        }
    }

    @Override
    public void threadLeave() {
        if (!bound || fnThreadLeave == null) {
            return;
        }
        try {
            fnThreadLeave.invokeExact();
        } catch (Throwable t) {
            handleError("threadLeave", t);
        }
    }

    @Override
    public int lastTrap() {
        if (!bound || fnLastTrap == null) {
            return 0;
        }
        try {
            return (int) fnLastTrap.invokeExact();
        } catch (Throwable t) {
            handleError("lastTrap", t);
            return -1;
        }
    }

    @Override
    public void releaseFence() {
        VarHandle.releaseFence();
    }

    @Override
    public void acquireFence() {
        VarHandle.acquireFence();
    }

    @Override
    @SuppressWarnings("restricted")
    public long loadLongAcquire(long addr) {
        checkAlignedNativeAddr(addr);
        MemorySegment seg = MemorySegment.ofAddress(addr).reinterpret(8L);
        return (long) VH_LONG_ALIGNED_LE.getAcquire(seg, 0L);
    }

    @Override
    @SuppressWarnings("restricted")
    public void storeLongRelease(long addr, long value) {
        checkAlignedNativeAddr(addr);
        MemorySegment seg = MemorySegment.ofAddress(addr).reinterpret(8L);
        VH_LONG_ALIGNED_LE.setRelease(seg, 0L, value);
    }

    private static void checkAlignedNativeAddr(long addr) {
        if (addr == 0L || (addr & 7L) != 0L) {
            throw new IllegalArgumentException(
                "Native cursor address must be non-zero and 8-byte aligned: 0x" + Long.toHexString(addr)
            );
        }
    }

    private static void handleError(String op, Throwable t) {
        System.err.println("[Marrow] FFM " + op + " failed: " + t);
        if (t instanceof VirtualMachineError err) {
            throw err;
        }
    }

    private static final class FfmOffHeapRegion implements OffHeapRegion {
        private final MemorySegment seg;

        FfmOffHeapRegion(MemorySegment seg) {
            this.seg = seg;
        }

        private void checkBounds(long offset, long len) {
            long size = seg.byteSize();
            if (offset < 0L || len < 0L || offset > size || len > (size - offset)) {
                throw new IndexOutOfBoundsException(
                    "OffHeapRegion bounds exceeded: offset=" + offset + " len=" + len + " size=" + size
                );
            }
        }

        @Override
        public long address() {
            return seg.address();
        }

        @Override
        public long byteSize() {
            return seg.byteSize();
        }

        @Override
        public byte getByte(long offset) {
            return seg.get(JAVA_BYTE, offset);
        }

        @Override
        public short getShort(long offset) {
            return seg.get(SHORT_LE, offset);
        }

        @Override
        public int getInt(long offset) {
            return seg.get(INT_LE, offset);
        }

        @Override
        public long getLong(long offset) {
            return seg.get(LONG_LE, offset);
        }

        @Override
        public float getFloat(long offset) {
            return seg.get(FLOAT_LE, offset);
        }

        @Override
        public double getDouble(long offset) {
            return seg.get(DOUBLE_LE, offset);
        }

        @Override
        public void putByte(long offset, byte value) {
            seg.set(JAVA_BYTE, offset, value);
        }

        @Override
        public void putShort(long offset, short value) {
            seg.set(SHORT_LE, offset, value);
        }

        @Override
        public void putInt(long offset, int value) {
            seg.set(INT_LE, offset, value);
        }

        @Override
        public void putLong(long offset, long value) {
            seg.set(LONG_LE, offset, value);
        }

        @Override
        public void putFloat(long offset, float value) {
            seg.set(FLOAT_LE, offset, value);
        }

        @Override
        public void putDouble(long offset, double value) {
            seg.set(DOUBLE_LE, offset, value);
        }

        @Override
        public void getBytes(long offset, byte[] dst, int dstOff, int len) {
            if (dst == null || dstOff < 0 || len < 0 || dstOff > dst.length - len) {
                throw new IndexOutOfBoundsException("Byte array bounds exceeded: off=" + dstOff + " len=" + len);
            }
            checkBounds(offset, len);
            if (len > 0) {
                MemorySegment.copy(seg, JAVA_BYTE, offset, dst, dstOff, len);
            }
        }

        @Override
        public void putBytes(long offset, byte[] src, int srcOff, int len) {
            if (src == null || srcOff < 0 || len < 0 || srcOff > src.length - len) {
                throw new IndexOutOfBoundsException("Byte array bounds exceeded: off=" + srcOff + " len=" + len);
            }
            checkBounds(offset, len);
            if (len > 0) {
                MemorySegment.copy(src, srcOff, seg, JAVA_BYTE, offset, len);
            }
        }

        @Override
        public long loadLongAcquire(long offset) {
            checkBounds(offset, 8L);
            if ((offset & 7L) != 0L) {
                throw new IllegalArgumentException("loadLongAcquire offset must be 8-byte aligned: " + offset);
            }
            return (long) VH_LONG_ALIGNED_LE.getAcquire(seg, offset);
        }

        @Override
        public void storeLongRelease(long offset, long value) {
            checkBounds(offset, 8L);
            if ((offset & 7L) != 0L) {
                throw new IllegalArgumentException("storeLongRelease offset must be 8-byte aligned: " + offset);
            }
            VH_LONG_ALIGNED_LE.setRelease(seg, offset, value);
        }

        @Override
        public void fillZero(long offset, long len) {
            checkBounds(offset, len);
            if (len > 0L) {
                seg.asSlice(offset, len).fill((byte) 0);
            }
        }
    }
}
