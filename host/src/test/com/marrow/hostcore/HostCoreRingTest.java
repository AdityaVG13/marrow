package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 verification suite for {@code com.marrow.hostcore} (runs on JDK 25 FFM,
 * JDK 25 forced JNI, and JRE 8 JNI).
 */
public final class HostCoreRingTest {
    private static final long EXPECTED_SCHEMA_HASH = 0xDDF946659267068CL;
    private static final int STRESS_RECORDS = 200_000;
    private static final int STRESS_MAX_PAYLOAD = 512;
    private static final long STRESS_RING_CAP = 4096L;
    private static final long STRESS_TIMEOUT_MS = 30_000L;

    private HostCoreRingTest() {}

    public static void main(String[] args) throws Exception {
        int feature = NativeBackend.javaFeatureVersion();
        String forced = System.getProperty(NativeBackend.BACKEND_PROPERTY, "").trim();
        NativeBackend backend = NativeBackend.create();
        OffHeapRegion probe = backend.allocAligned(128L, HostAbi.ALIGNMENT);
        System.out.println(
            "[HostCoreRingTest] java=" + feature
                + " forced='" + forced + "'"
                + " backend=" + backend.backendName()
                + " hasNativeAddr=" + (probe.address() != 0L)
                + " unsafe=" + JniNativeBackend.isUnsafeAvailable()
        );

        testAbiSchemaAndHeaderConstants();
        testBackendSelection(feature, forced, backend);
        testOffHeapRegionPrimitives(backend);
        testCapacityValidation(backend);
        testHeaderOffsetsAndAttach(backend);
        testExactBoundaryWrapAround(backend);
        testOverflowDroppedAndOversized(backend);
        testTruncationNoHeadOfLineDeadlock(backend);
        testDualDomainRings(backend);
        testRuntimeHostFrameBindingsAndChunkIngest(backend);
        testConcurrentStress(backend);
        testJniAllocationTrackingClearedOnShutdown();
        testJniAllocationPausedDuringShutdown();
        testJniPreloadAddressRefresh();
        testJniPreloadRelocationConcurrency();
        testCursorWrapBoundsAndJniHardening(feature, backend);
        testFfmBackendHardening(feature, backend);
        testMarrowBridgeSmoke();
        testPlayerInvSyncInterruptedScanPreservesDelta();
        testPlayerInvSyncRejectsNestedScan();
        testPlayerInvSyncAbortsCommitWhenRemovedOrReplacedDuringScan();

        backend.shutdown();
        System.out.println("[HostCoreRingTest] ALL PASS (" + backend.backendName() + ")");
    }

    private static void testAbiSchemaAndHeaderConstants() {
        checkEq(EXPECTED_SCHEMA_HASH, HostAbi.ABI_SCHEMA_HASH, "ABI_SCHEMA_HASH");
        checkEq(2, HostAbi.ABI_SCHEMA_VERSION, "ABI_SCHEMA_VERSION");
        checkEq(1, HostAbi.ABI_VERSION, "ABI_VERSION");
        HostAbi.verifySchemaHash(EXPECTED_SCHEMA_HASH);

        boolean threw = false;
        try {
            HostAbi.verifySchemaHash(EXPECTED_SCHEMA_HASH ^ 1L);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "verifySchemaHash must throw IllegalStateException on mismatch");

        checkEq(0L, HostAbi.RING_OFF_HEAD, "RING_OFF_HEAD");
        checkEq(64L, HostAbi.RING_OFF_TAIL, "RING_OFF_TAIL");
        checkEq(128L, HostAbi.RING_OFF_CAP, "RING_OFF_CAP");
        checkEq(136L, HostAbi.RING_OFF_DROPPED, "RING_OFF_DROPPED");
        checkEq(192L, HostAbi.RING_HEADER_BYTES, "RING_HEADER_BYTES");
        checkEq(64L, HostAbi.RING_CACHE_LINE_BYTES, "RING_CACHE_LINE_BYTES");
        checkEq(0L, DualSpscRing.RING_OFF_HEAD, "DualSpscRing.RING_OFF_HEAD");
        checkEq(64L, DualSpscRing.RING_OFF_TAIL, "DualSpscRing.RING_OFF_TAIL");
        checkEq(128L, DualSpscRing.RING_OFF_CAP, "DualSpscRing.RING_OFF_CAP");
        checkEq(136L, DualSpscRing.RING_OFF_DROPPED, "DualSpscRing.RING_OFF_DROPPED");
        checkEq(192L, DualSpscRing.HEADER_BYTES, "DualSpscRing.HEADER_BYTES");
        checkEq(0x068L, HostAbi.HF_EVENT_RING_ADDR, "HF_EVENT_RING_ADDR");
        checkEq(0x070L, HostAbi.HF_CMD_RING_ADDR, "HF_CMD_RING_ADDR");
        checkEq(0x0C8L, HostAbi.HF_MAIN_CHUNK_BUF_ADDR, "HF_MAIN_CHUNK_BUF_ADDR");
        checkEq(0x3D0L, HostAbi.HF_CLIENT_EVENT_RING_ADDR, "HF_CLIENT_EVENT_RING_ADDR");
        checkEq(0x3D8L, HostAbi.HF_SERVER_EVENT_RING_ADDR, "HF_SERVER_EVENT_RING_ADDR");
        checkEq(0x3E0L, HostAbi.HF_CLIENT_CMD_RING_ADDR, "HF_CLIENT_CMD_RING_ADDR");
        checkEq(0x3E8L, HostAbi.HF_SERVER_CMD_RING_ADDR, "HF_SERVER_CMD_RING_ADDR");
        checkEq(0x3F0L, HostAbi.HF_DIAG_RING_ADDR, "HF_DIAG_RING_ADDR");
    }

    private static void testBackendSelection(int feature, String forced, NativeBackend backend) {
        if ("jni".equalsIgnoreCase(forced)) {
            checkEq("jni-8", backend.backendName(), "forced JNI backend name");
            checkEq(HostAbi.HCAP_JNI_8, backend.hostCapBit(), "forced JNI cap bit");
        } else if (feature >= 25) {
            checkEq("ffm-25", backend.backendName(), "Java 25 default backend name");
            checkEq(HostAbi.HCAP_FFM_25, backend.hostCapBit(), "Java 25 cap bit");
        } else if (feature < NativeBackend.FFM_MIN_JAVA_FEATURE) {
            checkEq("jni-8", backend.backendName(), "Java 8..21 default backend name");
            checkEq(HostAbi.HCAP_JNI_8, backend.hostCapBit(), "Java 8..21 cap bit");
        }
        check(!backend.isBound(), "fresh backend must not be bound");
        checkEq(-1, backend.abiVersion(), "unbound abiVersion");
    }

    private static void testOffHeapRegionPrimitives(NativeBackend backend) {
        OffHeapRegion r = backend.allocAligned(256L, HostAbi.ALIGNMENT);
        checkEq(256L, r.byteSize(), "region byteSize");
        if (r.address() != 0L) {
            checkEq(0L, r.address() & (HostAbi.ALIGNMENT - 1L), "128-byte alignment");
        } else {
            check(!"ffm-25".equals(backend.backendName()), "FFM backend must always return non-zero address");
        }

        // Verify zero-initialized memory.
        for (int i = 0; i < 256; i++) {
            checkEq((byte) 0, r.getByte(i), "zero init byte " + i);
        }

        r.putByte(0L, (byte) 0xA5);
        r.putShort(2L, (short) 0x1234);
        r.putInt(4L, 0x78563412);
        r.putLong(8L, 0x0102030405060708L);
        r.putFloat(16L, 3.25f);
        r.putDouble(24L, -42.125d);
        byte[] msg = new byte[] { 10, 20, 30, 40, 50 };
        r.putBytes(32L, msg, 1, 3);

        checkEq((byte) 0xA5, r.getByte(0L), "getByte");
        checkEq((short) 0x1234, r.getShort(2L), "getShort");
        checkEq((byte) 0x34, r.getByte(2L), "little-endian short low byte");
        checkEq((byte) 0x12, r.getByte(3L), "little-endian short high byte");
        checkEq(0x78563412, r.getInt(4L), "getInt");
        checkEq(0x0102030405060708L, r.getLong(8L), "getLong");
        checkEq(Float.floatToRawIntBits(3.25f), Float.floatToRawIntBits(r.getFloat(16L)), "getFloat");
        checkEq(Double.doubleToRawLongBits(-42.125d), Double.doubleToRawLongBits(r.getDouble(24L)), "getDouble");

        byte[] out = new byte[5];
        r.getBytes(32L, out, 2, 3);
        checkEq((byte) 20, out[2], "getBytes[0]");
        checkEq((byte) 30, out[3], "getBytes[1]");
        checkEq((byte) 40, out[4], "getBytes[2]");

        r.storeLongRelease(64L, 0x1122334455667788L);
        checkEq(0x1122334455667788L, r.loadLongAcquire(64L), "loadLongAcquire/storeLongRelease");
        if (r.address() != 0L) {
            backend.storeLongRelease(r.address() + 72L, 0x8877665544332211L);
            checkEq(0x8877665544332211L, backend.loadLongAcquire(r.address() + 72L), "raw-addr acquire/release");
        }
        backend.releaseFence();
        backend.acquireFence();

        r.fillZero(0L, 64L);
        checkEq(0L, r.getLong(8L), "fillZero cleared long");
        checkEq(0x1122334455667788L, r.loadLongAcquire(64L), "fillZero preserved trailing bytes");

        boolean oob = false;
        try {
            r.getLong(252L);
        } catch (IndexOutOfBoundsException expected) {
            oob = true;
        }
        check(oob, "out-of-bounds getLong must throw");
    }

    private static void testCapacityValidation(NativeBackend backend) {
        long[] invalid = { 0L, 1L, 4L, 6L, 12L, 100L, 4084L, 65344L, -64L };
        for (long cap : invalid) {
            boolean threw = false;
            try {
                DualSpscRing.allocate(backend, cap);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "non-power-of-two capacity must be rejected: " + cap);
        }
        DualSpscRing ok = DualSpscRing.allocate(backend, 64L);
        checkEq(64L, ok.capacity(), "valid capacity");
        checkEq(192L + 64L, ok.region().byteSize(), "total allocated bytes");
    }

    private static void testHeaderOffsetsAndAttach(NativeBackend backend) {
        DualSpscRing ring = DualSpscRing.allocate(backend, 128L);
        OffHeapRegion raw = ring.region();
        checkEq(0L, raw.loadLongAcquire(0L), "raw head init");
        checkEq(0L, raw.loadLongAcquire(64L), "raw tail init");
        checkEq(128L, raw.getLong(128L), "raw cap init");
        checkEq(0L, raw.getLong(136L), "raw dropped init");

        byte[] payload = new byte[] { 7, 8, 9, 10, 11 };
        check(ring.tryPush(payload), "push succeeded");
        checkEq(9L, raw.loadLongAcquire(0L), "raw head after 5-byte record");
        checkEq(0L, raw.loadLongAcquire(64L), "raw tail before pop");

        DualSpscRing attached = DualSpscRing.attach(raw);
        checkEq(128L, attached.capacity(), "attached capacity");
        byte[] got = attached.tryPop();
        check(got != null && got.length == 5, "attached pop length");
        for (int i = 0; i < payload.length; i++) {
            checkEq(payload[i], got[i], "attached pop byte " + i);
        }
        checkEq(9L, raw.loadLongAcquire(64L), "raw tail after pop");
        check(ring.isEmpty(), "ring empty after pop");
    }

    private static void testExactBoundaryWrapAround(NativeBackend backend) {
        final int cap = 64;
        DualSpscRing ring = DualSpscRing.allocate(backend, cap);

        // 1. Exact full fill: 4 + 60 = 64 bytes -> free == 0, next push drops.
        byte[] full = makePattern(1, 60);
        check(ring.tryPush(full), "exact-full push must succeed");
        checkEq(0L, ring.freeBytes(), "freeBytes after exact-full push");
        checkEq(64L, ring.head(), "head at exact boundary");
        check(!ring.tryPush(new byte[0]), "push to exact-full ring must fail");
        checkEq(1L, ring.dropped(), "dropped incremented on exact-full overflow");

        byte[] popped = ring.tryPop();
        verifyPattern(1, 60, popped, 60);
        checkEq(64L, ring.tail(), "tail at exact boundary");
        check(ring.isEmpty(), "ring empty at exact boundary");

        // 2. Sweep every starting phase 0..63 modulo 64 (covering split 4-byte headers at 61, 62, 63
        //    and exact boundary alignment at 0 and 60) with empty, odd, and max-size records.
        byte[] scratch = new byte[cap];
        int[] testLens = { 0, 1, 2, 3, 4, 5, 17, 31, 59, 60 };
        int seq = 10;
        for (int phase = 0; phase < cap; phase++) {
            ring.reset();
            advanceToPhase(ring, phase, scratch);
            checkEq((long) phase, ring.head() & (cap - 1L), "phase alignment head=" + phase);
            checkEq((long) phase, ring.tail() & (cap - 1L), "phase alignment tail=" + phase);

            for (int len : testLens) {
                ring.reset();
                advanceToPhase(ring, phase, scratch);
                byte[] rec = makePattern(seq, len);
                check(ring.tryPush(rec), "push failed at phase=" + phase + " len=" + len);
                if (len == cap - 4) {
                    check(!ring.tryPush(new byte[0]), "ring must be full for max len at phase=" + phase);
                }
                int gotLen = ring.tryPop(scratch, 0, scratch.length);
                checkEq(len, gotLen, "pop length at phase=" + phase + " len=" + len);
                verifyPattern(seq, len, scratch, gotLen);
                check(ring.isEmpty(), "ring empty after phase=" + phase + " len=" + len);
                seq++;
            }
        }
    }

    private static void advanceToPhase(DualSpscRing ring, int targetPhase, byte[] scratch) {
        // Advance monotonic cursor using valid records (each costs >= 4 bytes) until head % 64 == targetPhase.
        long pos = ring.head() & (ring.capacity() - 1L);
        int delta = (targetPhase - (int) pos) & ((int) ring.capacity() - 1);
        if (delta == 0) {
            return;
        }
        int needed = delta < 4 ? delta + 64 : delta;
        while (needed > 0) {
            int step;
            if (needed <= 64) {
                step = needed;
            } else {
                // Leave at least 4 bytes for the final spacer record.
                step = Math.min(64, needed - 4);
            }
            byte[] pad = new byte[step - 4];
            check(ring.tryPush(pad), "spacer push failed");
            checkEq(pad.length, ring.tryPop(scratch, 0, scratch.length), "spacer pop failed");
            needed -= step;
        }
    }

    private static void testOverflowDroppedAndOversized(NativeBackend backend) {
        DualSpscRing ring = DualSpscRing.allocate(backend, 128L);

        // Oversized record (> 128 - 4) must be rejected and increment dropped.
        check(!ring.tryPush(new byte[125]), "oversized push must fail");
        checkEq(1L, ring.dropped(), "oversized dropped count");

        // Fill with 10 records of 8 bytes (10 * 12 = 120 bytes used, 8 bytes free).
        for (int i = 0; i < 10; i++) {
            check(ring.tryPush(makePattern(1000 + i, 8)), "fill push " + i);
        }
        checkEq(8L, ring.freeBytes(), "remaining free bytes");
        checkEq(1L, ring.dropped(), "dropped unchanged during valid pushes");

        // 50 failing pushes of 5 bytes (needs 9 > 8 free).
        byte[] tooTight = new byte[5];
        for (int i = 0; i < 50; i++) {
            check(!ring.tryPush(tooTight), "overflow push " + i + " must fail");
        }
        checkEq(51L, ring.dropped(), "dropped after 50 overflows");

        // Original 10 records must still be completely intact.
        for (int i = 0; i < 10; i++) {
            byte[] got = ring.tryPop();
            verifyPattern(1000 + i, 8, got, 8);
        }
        check(ring.tryPop() == null, "ring empty after draining 10 records");
        checkEq(51L, ring.dropped(), "dropped preserved after drain");
    }

    private static void testTruncationNoHeadOfLineDeadlock(NativeBackend backend) {
        DualSpscRing ring = DualSpscRing.allocate(backend, 256L);
        byte[] big = makePattern(77, 24);
        byte[] next = makePattern(78, 6);
        check(ring.tryPush(big), "push big");
        check(ring.tryPush(next), "push next");
        checkEq(24, ring.peekLength(), "peekLength big");

        byte[] small = new byte[8];
        int origLen = ring.tryPop(small, 0, small.length);
        checkEq(24, origLen, "tryPop reports original length on truncation");
        for (int i = 0; i < 8; i++) {
            checkEq(big[i], small[i], "truncated prefix byte " + i);
        }
        byte[] gotNext = ring.tryPop();
        verifyPattern(78, 6, gotNext, 6);
        check(ring.isEmpty(), "ring empty after truncation + next");
    }

    private static void testDualDomainRings(NativeBackend backend) {
        DualSpscRing.DualDomainRings rings = DualSpscRing.DualDomainRings.allocate(backend);
        DualSpscRing[] all = {
            rings.clientEvent, rings.serverEvent, rings.clientCmd, rings.serverCmd, rings.diag
        };
        for (int i = 0; i < all.length; i++) {
            check(all[i] != null, "ring " + i + " non-null");
            for (int j = i + 1; j < all.length; j++) {
                check(all[i] != all[j], "ring " + i + " distinct from " + j);
                long ai = all[i].address();
                long aj = all[j].address();
                if (ai != 0L && aj != 0L) {
                    long si = all[i].region().byteSize();
                    long sj = all[j].region().byteSize();
                    boolean disjoint = (ai + si <= aj) || (aj + sj <= ai);
                    check(disjoint, "rings " + i + " and " + j + " must not overlap");
                }
            }
        }

        // Pushing into clientEvent must not affect any other ring.
        check(rings.clientEvent.tryPush(new byte[] { 1, 2, 3 }), "clientEvent push");
        check(rings.serverEvent.isEmpty(), "serverEvent unaffected");
        check(rings.clientCmd.isEmpty(), "clientCmd unaffected");
        check(rings.serverCmd.isEmpty(), "serverCmd unaffected");
        check(rings.diag.isEmpty(), "diag unaffected");
        checkEq(3, rings.clientEvent.tryPop().length, "clientEvent pop");

        OffHeapRegion frame = backend.allocAligned(HostAbi.HOST_FRAME_BYTES, HostAbi.ALIGNMENT);
        frame.putLong(HostAbi.HF_EVENT_RING_ADDR, 0xDEADBEEFCAFE0068L);
        frame.putLong(HostAbi.HF_CMD_RING_ADDR, 0xDEADBEEFCAFE0070L);
        rings.bindToHostFrame(frame);
        checkEq(0L, frame.getLong(HostAbi.HF_EVENT_RING_ADDR), "frame legacy event slot cleared");
        checkEq(0L, frame.getLong(HostAbi.HF_CMD_RING_ADDR), "frame legacy cmd slot cleared");
        checkEq(rings.clientEvent.address(), frame.getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR), "frame clientEvent");
        checkEq(rings.serverEvent.address(), frame.getLong(HostAbi.HF_SERVER_EVENT_RING_ADDR), "frame serverEvent");
        checkEq(rings.clientCmd.address(), frame.getLong(HostAbi.HF_CLIENT_CMD_RING_ADDR), "frame clientCmd");
        checkEq(rings.serverCmd.address(), frame.getLong(HostAbi.HF_SERVER_CMD_RING_ADDR), "frame serverCmd");
        checkEq(rings.diag.address(), frame.getLong(HostAbi.HF_DIAG_RING_ADDR), "frame diag");
    }

    private static void testRuntimeHostFrameBindingsAndChunkIngest(NativeBackend allocator) {
        Path gameDir = Paths.get(System.getProperty("java.io.tmpdir", ".")).resolve("marrow-ring-test");

        // Case 1: unallocated chunk ingest ring writes 0L on init, lazy alloc publishes address, shutdown clears it.
        StubBoundBackend b1 = new StubBoundBackend(allocator);
        HostCoreRuntime rt1 = new HostCoreRuntime(b1, gameDir, HostAbi.MC_26_1_2, true, false, false);
        try {
            OffHeapRegion f1 = rt1.hostFrame();
            checkEq(0L, f1.getLong(HostAbi.HF_EVENT_RING_ADDR), "rt1 ctor legacy event slot 0");
            checkEq(0L, f1.getLong(HostAbi.HF_CMD_RING_ADDR), "rt1 ctor legacy cmd slot 0");
            checkEq(0L, f1.getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 ctor chunk buf 0");

            f1.putLong(HostAbi.HF_EVENT_RING_ADDR, 0x1111L);
            f1.putLong(HostAbi.HF_CMD_RING_ADDR, 0x2222L);
            f1.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0x3333L);
            b1.observedFrame = f1;
            check(rt1.init(0L), "rt1 init succeeds");
            checkEq(0L, b1.chunkBufAtInit, "rt1 init writes 0L when chunk ingest ring absent");
            checkEq(0L, f1.getLong(HostAbi.HF_EVENT_RING_ADDR), "rt1 init clears legacy event slot");
            checkEq(0L, f1.getLong(HostAbi.HF_CMD_RING_ADDR), "rt1 init clears legacy cmd slot");
            checkEq(rt1.rings().clientEvent.address(), f1.getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR), "rt1 ce");
            checkEq(rt1.rings().serverEvent.address(), f1.getLong(HostAbi.HF_SERVER_EVENT_RING_ADDR), "rt1 se");
            checkEq(rt1.rings().clientCmd.address(), f1.getLong(HostAbi.HF_CLIENT_CMD_RING_ADDR), "rt1 cc");
            checkEq(rt1.rings().serverCmd.address(), f1.getLong(HostAbi.HF_SERVER_CMD_RING_ADDR), "rt1 sc");
            checkEq(rt1.rings().diag.address(), f1.getLong(HostAbi.HF_DIAG_RING_ADDR), "rt1 dg");

            MarrowBridge.eventRingAddr = 0x4444L;
            MarrowBridge.cmdRingAddr = 0x5555L;
            rt1.installIntoBridge();
            checkEq(0L, MarrowBridge.eventRingAddr, "bridge legacy eventRingAddr cleared");
            checkEq(0L, MarrowBridge.cmdRingAddr, "bridge legacy cmdRingAddr cleared");
            checkEq(rt1.rings().clientEvent.address(), MarrowBridge.clientEventRingAddr, "bridge clientEventRingAddr");
            checkEq(rt1.rings().serverEvent.address(), MarrowBridge.serverEventRingAddr, "bridge serverEventRingAddr");
            checkEq(rt1.rings().clientCmd.address(), MarrowBridge.clientCmdRingAddr, "bridge clientCmdRingAddr");
            checkEq(rt1.rings().serverCmd.address(), MarrowBridge.serverCmdRingAddr, "bridge serverCmdRingAddr");
            checkEq(rt1.rings().diag.address(), MarrowBridge.diagRingAddr, "bridge diagRingAddr");

            OffHeapRegion ring1 = rt1.initChunkIngestRing(4096L);
            checkEq(ring1.address(), rt1.chunkIngestRingAddress(), "rt1 chunkIngestRingAddress");
            checkEq(ring1.address(), f1.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 lazy alloc published");
            if (f1.address() != 0L) {
                check(ring1.address() != 0L, "rt1 native chunk ingest ring address non-zero");
            }

            rt1.shutdown();
            checkEq(0L, f1.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt1 shutdown clears chunk buf");
            checkEq(0L, rt1.chunkIngestRingAddress(), "rt1 shutdown clears chunkIngestRingAddress");
        } finally {
            rt1.shutdown();
        }

        // Case 2: chunk ingest ring allocated before init is published into HostFrame before backend.init.
        StubBoundBackend b2 = new StubBoundBackend(allocator);
        HostCoreRuntime rt2 = new HostCoreRuntime(b2, gameDir, HostAbi.MC_1_21_1, true, false, false);
        try {
            OffHeapRegion f2 = rt2.hostFrame();
            OffHeapRegion ring2 = rt2.initChunkIngestRing(4096L);
            long expectedAddr = ring2.address();
            checkEq(expectedAddr, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 pre-init alloc published");

            f2.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0L);
            b2.observedFrame = f2;
            check(rt2.init(0L), "rt2 init succeeds");
            checkEq(expectedAddr, b2.chunkBufAtInit, "rt2 init publishes pre-allocated chunk ingest ring");
            checkEq(expectedAddr, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 frame chunk buf matches");

            rt2.shutdown();
            checkEq(0L, f2.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt2 shutdown clears chunk buf");
        } finally {
            rt2.shutdown();
        }

        // Case 3: shutdown also clears HF_MAIN_CHUNK_BUF_ADDR even when chunk ingest ring was never allocated.
        StubBoundBackend b3 = new StubBoundBackend(allocator);
        HostCoreRuntime rt3 = new HostCoreRuntime(b3, gameDir, HostAbi.MC_1_7_10, true, false, false);
        try {
            OffHeapRegion f3 = rt3.hostFrame();
            f3.putLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR, 0x9999L);
            rt3.shutdown();
            checkEq(0L, f3.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "rt3 shutdown clears stale chunk buf");
        } finally {
            rt3.shutdown();
        }
    }

    private static final class StubBoundBackend implements NativeBackend {
        private final NativeBackend delegate;
        OffHeapRegion observedFrame;
        long chunkBufAtInit = -1L;

        StubBoundBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) { return delegate.allocAligned(bytes, align); }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) {
            if (observedFrame != null) {
                chunkBufAtInit = observedFrame.loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR);
            }
            return 0;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }

    private static void testConcurrentStress(NativeBackend backend) throws Exception {
        final DualSpscRing ring = DualSpscRing.allocate(backend, STRESS_RING_CAP);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final AtomicLong retryCount = new AtomicLong();
        final AtomicLong totalBytes = new AtomicLong();
        final long startNs = System.nanoTime();
        final long deadlineNs = startNs + TimeUnit.MILLISECONDS.toNanos(STRESS_TIMEOUT_MS);

        Thread producer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] buf = new byte[STRESS_MAX_PAYLOAD];
                    long retries = 0L;
                    long bytes = 0L;
                    for (int seq = 0; seq < STRESS_RECORDS; seq++) {
                        int len = recordLengthFor(seq);
                        fillPattern(seq, len, buf);
                        while (!ring.tryPush(buf, 0, len)) {
                            retries++;
                            if (failure.get() != null) {
                                return;
                            }
                            if ((retries & 0x3FFL) == 0L) {
                                if (System.nanoTime() > deadlineNs) {
                                    throw new AssertionError("Producer timed out at seq=" + seq);
                                }
                                Thread.yield();
                            }
                        }
                        bytes += len;
                    }
                    retryCount.set(retries);
                    totalBytes.set(bytes);
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "marrow-ring-producer");

        Thread consumer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] buf = new byte[STRESS_MAX_PAYLOAD];
                    long spins = 0L;
                    for (int seq = 0; seq < STRESS_RECORDS; seq++) {
                        int got;
                        while ((got = ring.tryPop(buf, 0, buf.length)) < 0) {
                            spins++;
                            if (failure.get() != null) {
                                return;
                            }
                            if ((spins & 0x3FFL) == 0L) {
                                if (System.nanoTime() > deadlineNs) {
                                    throw new AssertionError("Consumer timed out at seq=" + seq);
                                }
                                Thread.yield();
                            }
                        }
                        int expectedLen = recordLengthFor(seq);
                        if (got != expectedLen) {
                            throw new AssertionError(
                                "Length mismatch at seq=" + seq + ": expected=" + expectedLen + " got=" + got
                            );
                        }
                        verifyPattern(seq, expectedLen, buf, got);
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "marrow-ring-consumer");

        producer.start();
        consumer.start();
        producer.join(STRESS_TIMEOUT_MS + 1000L);
        consumer.join(STRESS_TIMEOUT_MS + 1000L);

        if (failure.get() != null) {
            throw new AssertionError("Concurrent SPSC stress failed", failure.get());
        }
        check(!producer.isAlive(), "producer thread must terminate");
        check(!consumer.isAlive(), "consumer thread must terminate");
        check(ring.isEmpty(), "ring must be empty after stress");
        checkEq(ring.head(), ring.tail(), "head == tail after stress");
        checkEq(retryCount.get(), ring.dropped(), "dropped must equal exact failed tryPush count");
        long expectedCursor = (long) STRESS_RECORDS * DualSpscRing.RECORD_PREFIX_BYTES + totalBytes.get();
        checkEq(expectedCursor, ring.head(), "monotonic head cursor matches total framed bytes");

        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        long wraps = expectedCursor / STRESS_RING_CAP;
        System.out.println(
            "[HostCoreRingTest] stress OK: " + STRESS_RECORDS + " records, "
                + totalBytes.get() + " payload B, "
                + wraps + " wraps, "
                + retryCount.get() + " backpressure drops, "
                + String.format(java.util.Locale.ROOT, "%.1f ms", elapsedMs)
        );
    }

    private static void testJniPreloadAddressRefresh() throws Exception {
        // 1. Eager refresh on bind() for pre-load regions (both unaligned and already-aligned raw bases),
        // preserving pre-bind contents across pad shifts and clearing the pending list with no leaks.
        final AtomicBoolean loaded = new AtomicBoolean(false);
        final AtomicInteger resolveCalls = new AtomicInteger(0);
        final JniNativeBackend jni = new JniNativeBackend();
        jni.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override
            public boolean load(String absDllPath) {
                if ("fail.dll".equals(absDllPath)) {
                    return false;
                }
                loaded.set(true);
                return true;
            }

            @Override
            public boolean isLoaded() {
                return loaded.get();
            }
        };
        jni.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override
            public long resolve(ByteBuffer buf) {
                if (!loaded.get()) {
                    return 0L;
                }
                int idx = resolveCalls.incrementAndGet();
                // First region gets an unaligned raw base (+0x10) so shiftPrefixRight runs;
                // second gets an already 128-byte-aligned raw base (pad == 0).
                if (idx == 1) {
                    return 0x1000_0010L;
                }
                return 0x2000_0080L;
            }
        };

        OffHeapRegion queryBuf = jni.allocAligned(4096L, HostAbi.ALIGNMENT);
        OffHeapRegion scratch = jni.allocAligned(256L, 128L);
        checkEq(0L, queryBuf.address(), "pre-load queryBuf address is 0 on Java 21 JNI path");
        checkEq(0L, scratch.address(), "pre-load scratch address is 0 on Java 21 JNI path");
        checkEq(2, jni.pendingAddressCount(), "2 pre-load regions queued before bind");

        // Write sentinel bytes across multiple 4096-byte shift boundaries and tail offsets.
        queryBuf.putLong(0L, 0x0123456789ABCDEFL);
        queryBuf.putLong(4088L, 0xFEDCBA9876543210L);
        for (int i = 8; i < 4088; i += 257) {
            queryBuf.putByte(i, (byte) (i & 0x7F));
        }
        scratch.putLong(16L, 0xCAFEBABE11223344L);

        // Failed bind keeps pending regions intact and addresses at 0.
        check(!jni.bind("fail.dll"), "failed bind returns false");
        checkEq(0L, queryBuf.address(), "queryBuf remains 0 after failed bind");
        checkEq(2, jni.pendingAddressCount(), "pending list retained after failed bind");

        // Successful bind eagerly refreshes all pre-load regions and clears pending list.
        check(jni.bind("ok.dll"), "bind succeeds");
        checkEq(0, jni.pendingAddressCount(), "pending list cleared after successful bind");
        checkEq(0x1000_0080L, queryBuf.address(), "unaligned queryBuf rounded up to 128-byte alignment");
        checkEq(0x2000_0080L, scratch.address(), "aligned scratch address preserved");
        checkEq(0x0123456789ABCDEFL, queryBuf.getLong(0L), "queryBuf head sentinel preserved after shift");
        checkEq(0xFEDCBA9876543210L, queryBuf.getLong(4088L), "queryBuf tail sentinel preserved after shift");
        for (int i = 8; i < 4088; i += 257) {
            checkEq((byte) (i & 0x7F), queryBuf.getByte(i), "queryBuf interior byte preserved at " + i);
        }
        checkEq(0xCAFEBABE11223344L, scratch.getLong(16L), "scratch sentinel preserved");
        jni.shutdown();

        // 2. Lazy refresh inside address() when another caller loads the native library,
        // and multi-chunk shift (> 4096 bytes) preserving payload.
        final AtomicBoolean lazyLoaded = new AtomicBoolean(false);
        JniNativeBackend lazy = new JniNativeBackend();
        lazy.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override public boolean load(String absDllPath) { return false; }
            @Override public boolean isLoaded() { return lazyLoaded.get(); }
        };
        lazy.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override public long resolve(ByteBuffer buf) { return lazyLoaded.get() ? 0x3000_0038L : 0L; }
        };
        OffHeapRegion big = lazy.allocAligned(9000L, 128L);
        checkEq(0L, big.address(), "lazy region starts at 0");
        big.putLong(0L, 0x1111222233334444L);
        big.putLong(4096L, 0x5555666677778888L);
        big.putLong(8992L, 0x9999AAAABBBBCCCCL);
        lazyLoaded.set(true);
        checkEq(0x3000_0080L, big.address(), "lazy address() refreshes once library is loaded");
        checkEq(0x1111222233334444L, big.getLong(0L), "big head preserved");
        checkEq(0x5555666677778888L, big.getLong(4096L), "big mid preserved");
        checkEq(0x9999AAAABBBBCCCCL, big.getLong(8992L), "big tail preserved");
        lazy.shutdown();
        checkEq(0, lazy.pendingAddressCount(), "pending list cleared on shutdown");

        // 3. Concurrent allocAligned paused before publish while bind() completes.
        final AtomicBoolean raceLoaded = new AtomicBoolean(false);
        final JniNativeBackend race = new JniNativeBackend();
        race.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override public boolean load(String absDllPath) { raceLoaded.set(true); return true; }
            @Override public boolean isLoaded() { return raceLoaded.get(); }
        };
        race.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override public long resolve(ByteBuffer buf) { return raceLoaded.get() ? 0x4000_0008L : 0L; }
        };
        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicReference<OffHeapRegion> racedRegion = new AtomicReference<OffHeapRegion>();
        final AtomicReference<Throwable> raceErr = new AtomicReference<Throwable>();
        race.beforePublishHookForTest = new Runnable() {
            @Override
            public void run() {
                paused.countDown();
                try {
                    resume.await(5L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    racedRegion.set(race.allocAligned(128L, 64L));
                } catch (Throwable err) {
                    raceErr.set(err);
                }
            }
        }, "jni-bind-alloc-race-test");
        t.start();
        try {
            check(paused.await(5L, TimeUnit.SECONDS), "race allocator paused before publish");
            check(race.bind("race.dll"), "concurrent bind succeeds");
        } finally {
            resume.countDown();
        }
        t.join(5_000L);
        check(raceErr.get() == null, "race allocator threw no error: " + raceErr.get());
        check(racedRegion.get() != null, "race allocator returned region");
        checkEq(0x4000_0040L, racedRegion.get().address(), "concurrent pre-bind allocation refreshed on publish");
        checkEq(0, race.pendingAddressCount(), "pending list empty after concurrent bind/alloc");
        race.shutdown();

        // 4. Real native address resolution gated behind deferred load (exercises getBytes/putBytes/loadLongAcquire
        // safely against genuine native pointers on JRE 8 and JDK 22+).
        ByteBuffer probe = ByteBuffer.allocateDirect(64);
        if (JniNativeBackend.resolveDirectAddress(probe) != 0L) {
            final AtomicBoolean realLoaded = new AtomicBoolean(false);
            JniNativeBackend real = new JniNativeBackend();
            real.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
                @Override public boolean load(String absDllPath) { realLoaded.set(true); return true; }
                @Override public boolean isLoaded() { return realLoaded.get(); }
            };
            real.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
                @Override
                public long resolve(ByteBuffer buf) {
                    return realLoaded.get() ? JniNativeBackend.resolveDirectAddress(buf) : 0L;
                }
            };
            OffHeapRegion r = real.allocAligned(256L, HostAbi.ALIGNMENT);
            checkEq(0L, r.address(), "deferred real region starts at 0");
            byte[] pat = new byte[] { 10, 20, 30, 40, 50, 60, 70, 80 };
            r.putBytes(0L, pat, 0, pat.length);
            r.storeLongRelease(64L, 0x0BADF00D_13572468L);
            check(real.bind("real.dll"), "deferred real bind succeeds");
            long addr = r.address();
            check(addr != 0L, "deferred real region has non-zero native address");
            checkEq(0L, addr & (HostAbi.ALIGNMENT - 1L), "deferred real region matches alignment");
            byte[] got = new byte[pat.length];
            r.getBytes(0L, got, 0, got.length);
            check(Arrays.equals(pat, got), "deferred real region bulk bytes preserved");
            checkEq(0x0BADF00D_13572468L, real.loadLongAcquire(addr + 64L), "raw loadLongAcquire hits refreshed region");
            real.shutdown();
        }
    }

    private interface RegionOp {
        void run(OffHeapRegion region);
    }

    private static final class RelocFixture {
        final JniNativeBackend jni;
        final OffHeapRegion region;
        final ByteBuffer root;
        final int pad;
        final boolean usesRealAddr;

        RelocFixture(JniNativeBackend jni, OffHeapRegion region, ByteBuffer root, int pad, boolean usesRealAddr) {
            this.jni = jni;
            this.region = region;
            this.root = root;
            this.pad = pad;
            this.usesRealAddr = usesRealAddr;
        }
    }

    private static RelocFixture newRelocFixture(final boolean realAddr, final long fixedRawAddr, final long align) {
        final AtomicBoolean loaded = new AtomicBoolean(false);
        final AtomicReference<ByteBuffer> targetRoot = new AtomicReference<ByteBuffer>();
        final JniNativeBackend jni = new JniNativeBackend();
        jni.libraryLoaderForTest = new JniNativeBackend.LibraryLoaderForTest() {
            @Override
            public boolean load(String absDllPath) {
                loaded.set(true);
                return true;
            }

            @Override
            public boolean isLoaded() {
                return loaded.get();
            }
        };
        jni.directAddressResolverForTest = new JniNativeBackend.DirectAddressResolverForTest() {
            @Override
            public long resolve(ByteBuffer buf) {
                targetRoot.set(buf);
                if (!loaded.get()) {
                    return 0L;
                }
                if (realAddr) {
                    return JniNativeBackend.resolveDirectAddress(buf);
                }
                return fixedRawAddr;
            }
        };
        if (!realAddr) {
            OffHeapRegion region = jni.allocAligned(256L, align);
            ByteBuffer root = targetRoot.get();
            check(root != null, "fixture captured backing root buffer");
            long aligned = (fixedRawAddr + (align - 1L)) & ~(align - 1L);
            int pad = (int) (aligned - fixedRawAddr);
            check(pad > 0, "fixture requires positive alignment padding");
            return new RelocFixture(jni, region, root, pad, false);
        }
        long[] aligns = new long[] { 64L, 128L, 256L, 512L, 1024L, 4096L };
        for (int ai = 0; ai < aligns.length; ai++) {
            long a = aligns[ai];
            int tries = (a == 64L) ? 32 : 8;
            for (int t = 0; t < tries; t++) {
                targetRoot.set(null);
                OffHeapRegion region = jni.allocAligned(256L, a);
                ByteBuffer root = targetRoot.get();
                long raw = root != null ? JniNativeBackend.resolveDirectAddress(root) : 0L;
                if (raw != 0L) {
                    long aligned = (raw + (a - 1L)) & ~(a - 1L);
                    int pad = (int) (aligned - raw);
                    if (aligned != 0L && pad > 0) {
                        return new RelocFixture(jni, region, root, pad, true);
                    }
                }
            }
        }
        jni.shutdown();
        return null;
    }

    private static void awaitBlocked(Thread thread, String label) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (thread.getState() != Thread.State.BLOCKED) {
            if (!thread.isAlive()) {
                throw new AssertionError("FAIL: expected thread to block on " + label + " but it exited");
            }
            if (System.nanoTime() > deadline) {
                throw new AssertionError(
                    "FAIL: timed out waiting for thread to block on " + label + " (state=" + thread.getState() + ")"
                );
            }
            Thread.sleep(1L);
        }
    }

    private static void runWriteBeforeRelocateCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp writer,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch entered = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicBoolean bindDone = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadAccessHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        entered.countDown();
                        try {
                            release.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        writer.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-write-a-" + label);
            Thread bt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(fx.jni.bind("reloc.dll"), label + ": bind succeeds");
                        bindDone.set(true);
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-bind-a-" + label);
            wt.start();
            try {
                check(entered.await(5L, TimeUnit.SECONDS), label + ": writer paused inside lock");
                bt.start();
                awaitBlocked(bt, label + " bind waiting on cursorLock");
                check(!bindDone.get(), label + ": bind cannot finish while preload write holds lock");
            } finally {
                release.countDown();
            }
            wt.join(5_000L);
            bt.join(5_000L);
            check(!wt.isAlive() && !bt.isAlive(), label + ": worker threads finished");
            check(err.get() == null, label + ": no error: " + err.get());
            check(bindDone.get(), label + ": bind completed");
            check(fx.region.address() != 0L, label + ": region address published");
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 preserves write after shift");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset holds write");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runWriteDuringRelocateCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp writer,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch relocEntered = new CountDownLatch(1);
            final CountDownLatch relocRelease = new CountDownLatch(1);
            final AtomicBoolean writeDone = new AtomicBoolean(false);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforeRelocateHookForTest = new Runnable() {
                @Override
                public void run() {
                    relocEntered.countDown();
                    try {
                        relocRelease.await(5L, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            Thread bt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        check(fx.jni.bind("reloc.dll"), label + ": bind succeeds");
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-bind-b-" + label);
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        writer.run(fx.region);
                        writeDone.set(true);
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    }
                }
            }, "jni-reloc-write-b-" + label);
            bt.start();
            try {
                check(relocEntered.await(5L, TimeUnit.SECONDS), label + ": bind paused before shift");
                wt.start();
                awaitBlocked(wt, label + " writer waiting on cursorLock");
                check(!writeDone.get(), label + ": writer cannot proceed while shift holds lock");
            } finally {
                relocRelease.countDown();
            }
            bt.join(5_000L);
            wt.join(5_000L);
            check(!wt.isAlive() && !bt.isAlive(), label + ": worker threads finished");
            check(err.get() == null, label + ": no error: " + err.get());
            check(writeDone.get(), label + ": writer completed");
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 has post-shift write");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset has post-shift write");
            checkEq(initial, fx.root.get(0), label + ": stale raw offset 0 was not written");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runOpPausedBeforeLockCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        final RegionOp op,
        byte expectedLogical0
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch beforeLock = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadLockHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        beforeLock.countDown();
                        try {
                            resume.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread wt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        op.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-write-c-" + label);
            wt.start();
            try {
                check(beforeLock.await(5L, TimeUnit.SECONDS), label + ": op paused before cursorLock");
                check(fx.jni.bind("reloc.dll"), label + ": bind completed while op waited before lock");
            } finally {
                resume.countDown();
            }
            wt.join(5_000L);
            check(!wt.isAlive(), label + ": worker thread finished");
            check(err.get() == null, label + ": no error: " + err.get());
            checkEq(expectedLogical0, fx.region.getByte(0L), label + ": logical offset 0 reflects refreshed view");
            checkEq(expectedLogical0, fx.root.get(fx.pad), label + ": shifted raw offset reflects refreshed view");
            checkEq(initial, fx.root.get(0), label + ": stale raw offset 0 was not written");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runReadPausedBeforeLockCase(
        String label,
        boolean realAddr,
        long fixedRawAddr,
        long align,
        byte initial,
        byte updatedAfterBind,
        final RegionOp reader,
        final AtomicInteger observedByte
    ) throws Exception {
        final RelocFixture fx = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fx != null, label + ": allocated fixture");
        try {
            fx.region.fillZero(0L, 16L);
            for (int i = 0; i < 8; i++) {
                fx.region.putByte(i, initial);
            }
            final CountDownLatch beforeLock = new CountDownLatch(1);
            final CountDownLatch resume = new CountDownLatch(1);
            final AtomicBoolean armed = new AtomicBoolean(true);
            final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
            fx.jni.beforePreloadLockHookForTest = new Runnable() {
                @Override
                public void run() {
                    if (armed.compareAndSet(true, false)) {
                        beforeLock.countDown();
                        try {
                            resume.await(5L, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            };
            Thread rt = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        reader.run(fx.region);
                    } catch (Throwable t) {
                        err.set(t);
                    }
                }
            }, "jni-reloc-read-c-" + label);
            rt.start();
            try {
                check(beforeLock.await(5L, TimeUnit.SECONDS), label + ": reader paused before cursorLock");
                check(fx.jni.bind("reloc.dll"), label + ": bind completed while reader waited");
                for (int i = 0; i < 8; i++) {
                    fx.region.putByte(i, updatedAfterBind);
                }
            } finally {
                resume.countDown();
            }
            rt.join(5_000L);
            check(!rt.isAlive(), label + ": reader thread finished");
            check(err.get() == null, label + ": no error: " + err.get());
            checkEq(updatedAfterBind & 0xFF, observedByte.get(), label + ": reader observed refreshed view");
            checkEq(initial, fx.root.get(0), label + ": raw offset 0 kept pre-shift byte");
        } finally {
            fx.jni.shutdown();
        }
    }

    private static void runRelocMatrix(String prefix, boolean realAddr, long fixedRawAddr, long align, boolean includeBulkAndCursor)
        throws Exception {
        RegionOp putByteOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putByte(0L, (byte) 0x7A); }
        };
        RegionOp putShortOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putShort(0L, (short) 0x127B); }
        };
        RegionOp putIntOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putInt(0L, 0x1234567C); }
        };
        RegionOp putLongOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putLong(0L, 0x010203040506077DL); }
        };
        RegionOp putFloatOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putFloat(0L, Float.intBitsToFloat(0x3F80007E)); }
        };
        RegionOp putDoubleOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putDouble(0L, Double.longBitsToDouble(0x3FF000000000006FL)); }
        };

        String[] names = new String[] { "putByte", "putShort", "putInt", "putLong", "putFloat", "putDouble" };
        RegionOp[] ops = new RegionOp[] { putByteOp, putShortOp, putIntOp, putLongOp, putFloatOp, putDoubleOp };
        byte[] expected = new byte[] { 0x7A, 0x7B, 0x7C, 0x7D, 0x7E, 0x6F };
        for (int i = 0; i < ops.length; i++) {
            String tag = prefix + "-" + names[i];
            runWriteBeforeRelocateCase(tag, realAddr, fixedRawAddr, align, (byte) 0x11, ops[i], expected[i]);
            runWriteDuringRelocateCase(tag, realAddr, fixedRawAddr, align, (byte) 0x12, ops[i], expected[i]);
            runOpPausedBeforeLockCase(tag, realAddr, fixedRawAddr, align, (byte) 0x13, ops[i], expected[i]);
        }

        final AtomicInteger readByte = new AtomicInteger(-1);
        runReadPausedBeforeLockCase(prefix + "-getByte", realAddr, fixedRawAddr, align, (byte) 0x21, (byte) 0x51,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getByte(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getShort", realAddr, fixedRawAddr, align, (byte) 0x22, (byte) 0x52,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getShort(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getInt", realAddr, fixedRawAddr, align, (byte) 0x23, (byte) 0x53,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(r.getInt(0L) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getLong", realAddr, fixedRawAddr, align, (byte) 0x24, (byte) 0x54,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set((int) (r.getLong(0L) & 0xFFL)); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getFloat", realAddr, fixedRawAddr, align, (byte) 0x25, (byte) 0x55,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set(Float.floatToRawIntBits(r.getFloat(0L)) & 0xFF); } }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getDouble", realAddr, fixedRawAddr, align, (byte) 0x26, (byte) 0x56,
            new RegionOp() { @Override public void run(OffHeapRegion r) { readByte.set((int) (Double.doubleToRawLongBits(r.getDouble(0L)) & 0xFFL)); } }, readByte);

        if (!includeBulkAndCursor) {
            return;
        }
        RegionOp putBytesOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.putBytes(0L, new byte[] { 0x6A }, 0, 1); }
        };
        RegionOp storeRelOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.storeLongRelease(0L, 0x0A0B0C0D0E0F106BL); }
        };
        RegionOp fillZeroOp = new RegionOp() {
            @Override public void run(OffHeapRegion r) { r.fillZero(0L, 8L); }
        };
        runWriteBeforeRelocateCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x31, putBytesOp, (byte) 0x6A);
        runWriteDuringRelocateCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x32, putBytesOp, (byte) 0x6A);
        runOpPausedBeforeLockCase(prefix + "-putBytes", realAddr, fixedRawAddr, align, (byte) 0x33, putBytesOp, (byte) 0x6A);

        runWriteBeforeRelocateCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x34, storeRelOp, (byte) 0x6B);
        runWriteDuringRelocateCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x35, storeRelOp, (byte) 0x6B);
        runOpPausedBeforeLockCase(prefix + "-storeLongRelease", realAddr, fixedRawAddr, align, (byte) 0x36, storeRelOp, (byte) 0x6B);

        runWriteBeforeRelocateCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x37, fillZeroOp, (byte) 0x00);
        runWriteDuringRelocateCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x38, fillZeroOp, (byte) 0x00);
        runOpPausedBeforeLockCase(prefix + "-fillZero", realAddr, fixedRawAddr, align, (byte) 0x39, fillZeroOp, (byte) 0x00);

        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-getBytes", realAddr, fixedRawAddr, align, (byte) 0x41, (byte) 0x61,
            new RegionOp() {
                @Override
                public void run(OffHeapRegion r) {
                    byte[] tmp = new byte[1];
                    r.getBytes(0L, tmp, 0, 1);
                    readByte.set(tmp[0] & 0xFF);
                }
            }, readByte);
        readByte.set(-1);
        runReadPausedBeforeLockCase(prefix + "-loadLongAcquire", realAddr, fixedRawAddr, align, (byte) 0x42, (byte) 0x62,
            new RegionOp() {
                @Override
                public void run(OffHeapRegion r) {
                    readByte.set((int) (r.loadLongAcquire(0L) & 0xFFL));
                }
            }, readByte);

        // Verify the lock-free fast path never enters the preload hooks once alignedAddr is published.
        RelocFixture fast = newRelocFixture(realAddr, fixedRawAddr, align);
        check(fast != null, prefix + "-fast: allocated fixture");
        try {
            check(fast.jni.bind("fast.dll"), prefix + "-fast: bind succeeds");
            Runnable forbid = new Runnable() {
                @Override
                public void run() {
                    throw new AssertionError("FAIL: post-bind access unexpectedly hit preload slow path");
                }
            };
            fast.jni.beforePreloadLockHookForTest = forbid;
            fast.jni.beforePreloadAccessHookForTest = forbid;
            fast.region.putByte(0L, (byte) 1);
            checkEq((byte) 1, fast.region.getByte(0L), prefix + "-fast getByte");
            fast.region.putShort(2L, (short) 2);
            checkEq((short) 2, fast.region.getShort(2L), prefix + "-fast getShort");
            fast.region.putInt(4L, 3);
            checkEq(3, fast.region.getInt(4L), prefix + "-fast getInt");
            fast.region.putLong(8L, 4L);
            checkEq(4L, fast.region.getLong(8L), prefix + "-fast getLong");
            fast.region.putFloat(16L, 5.0f);
            checkEq(5.0f, fast.region.getFloat(16L), prefix + "-fast getFloat");
            fast.region.putDouble(24L, 6.0d);
            checkEq(6.0d, fast.region.getDouble(24L), prefix + "-fast getDouble");
            byte[] src = new byte[] { 7, 8, 9 };
            byte[] dst = new byte[3];
            fast.region.putBytes(32L, src, 0, 3);
            fast.region.getBytes(32L, dst, 0, 3);
            check(Arrays.equals(src, dst), prefix + "-fast bulk bytes");
            fast.region.storeLongRelease(40L, 0x1122334455667788L);
            checkEq(0x1122334455667788L, fast.region.loadLongAcquire(40L), prefix + "-fast cursor");
            fast.region.fillZero(48L, 16L);
            checkEq(0L, fast.region.getLong(48L), prefix + "-fast fillZero");
        } finally {
            fast.jni.shutdown();
        }
    }

    private static void testJniPreloadRelocationConcurrency() throws Exception {
        // Exact 0x10000010 raw address with alignment 64 (pad 48). Avoid synthetic addresses on
        // bulk/cursor Unsafe paths (JRE 8), where Unsafe dereferences alignedAddr directly.
        runRelocMatrix("fixed-pad48", false, 0x1000_0010L, 64L, !JniNativeBackend.isUnsafeAvailable());

        // Real native address with guaranteed positive padding exercises bulk and cursor paths on
        // both JRE 8 (Unsafe) and JDK 22+ (VarHandle / ByteBuffer bulk handles).
        ByteBuffer probe = ByteBuffer.allocateDirect(64);
        if (JniNativeBackend.resolveDirectAddress(probe) != 0L) {
            runRelocMatrix("real-pad", true, 0L, 64L, true);
        }
    }

    private static void testJniAllocationTrackingClearedOnShutdown() {
        JniNativeBackend jni = new JniNativeBackend();
        checkEq(0, jni.trackedAllocationCount(), "initial tracked count");
        OffHeapRegion a = jni.allocAligned(256L, 64L);
        OffHeapRegion b = jni.allocAligned(512L, 128L);
        check(a != null && b != null, "allocations non-null");
        checkEq(2, jni.trackedAllocationCount(), "tracked count after 2 allocs");
        jni.shutdown();
        checkEq(0, jni.trackedAllocationCount(), "tracked count cleared on shutdown");
    }

    private static void testJniAllocationPausedDuringShutdown() throws Exception {
        final JniNativeBackend jni = new JniNativeBackend();
        OffHeapRegion pre = jni.allocAligned(128L, 64L);
        check(pre != null, "pre-shutdown allocation succeeded");
        checkEq(1, jni.trackedAllocationCount(), "pre-shutdown tracked count == 1");

        final CountDownLatch paused = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicReference<Throwable> thrown = new AtomicReference<Throwable>();
        jni.beforePublishHookForTest = new Runnable() {
            @Override
            public void run() {
                paused.countDown();
                try {
                    resume.await(5L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };

        Thread allocThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    jni.allocAligned(256L, 64L);
                } catch (Throwable t) {
                    thrown.set(t);
                }
            }
        }, "jni-alloc-race-test");
        allocThread.start();
        try {
            check(paused.await(5L, TimeUnit.SECONDS), "allocator paused before publish");
            jni.shutdown();
            checkEq(0, jni.trackedAllocationCount(), "shutdown cleared existing allocations");
        } finally {
            resume.countDown();
        }
        allocThread.join(5_000L);
        check(!allocThread.isAlive(), "allocator thread exited");
        check(thrown.get() instanceof IllegalStateException, "paused allocation rejected after shutdown");
        checkEq(0, jni.trackedAllocationCount(), "paused allocation never appended after shutdown");

        jni.beforePublishHookForTest = null;
        boolean postRejected = false;
        try {
            jni.allocAligned(64L, 64L);
        } catch (IllegalStateException expected) {
            postRejected = true;
        }
        check(postRejected, "post-shutdown allocation rejected");
        checkEq(0, jni.trackedAllocationCount(), "post-shutdown tracked count stays 0");
        check(!jni.bind("nonexistent-marrow-lib.dll"), "bind after shutdown returns false");
    }

    private static void testMarrowBridgeSmoke() {
        MarrowBridge.resetErrorsForTest();
        check(MarrowBridge.isInteractCancelled(MarrowBridge.OUT_CANCEL_EVENT), "OUT_CANCEL_EVENT");
        check(MarrowBridge.isInteractCancelled(MarrowBridge.OUT_CANCEL_INTERACT), "OUT_CANCEL_INTERACT");
        check(!MarrowBridge.isInteractCancelled(0), "not cancelled");

        final AtomicReference<String> seenHook = new AtomicReference<String>();
        MarrowBridge.errorSink = new MarrowBridge.ErrorSink() {
            @Override
            public void onHookError(String hook, Throwable error) {
                seenHook.set(hook);
            }
        };
        MarrowBridge.activeHooksMask = 1L << 16;
        MarrowBridge.hooks17 = new MarrowBridge.Hooks17() {
            @Override public void onReloadResources(Object rm, Object pl) {}
            @Override public void onRegisterBlocks(ClassLoader cl) {}
            @Override public void onRegisterItems(ClassLoader cl) {}
            @Override public void onWorldPre(Object er, float pt) {
                throw new RuntimeException("expected-test-boom");
            }
            @Override public void onFogColor(Object er, int rgba) {}
            @Override public void onBeforeDisplayCreate() {}
            @Override public void onChunkLoad(Object chunk) {}
            @Override public void onChunkUnload(Object chunk) {}
        };
        MarrowBridge.onWorldPre(null, 0.5f);
        checkEq(1L, MarrowBridge.errorCount(), "bridge errorCount incremented");
        checkEq("onWorldPre", seenHook.get(), "bridge errorSink notified");
        MarrowBridge.hooks17 = null;
        MarrowBridge.errorSink = null;
        MarrowBridge.activeHooksMask = 0L;
        MarrowBridge.resetErrorsForTest();
    }

    private static int recordLengthFor(int seq) {
        int m = seq & 31;
        if (m == 0) {
            return 0;
        }
        if (m == 1) {
            return 1;
        }
        if (m == 2) {
            return STRESS_MAX_PAYLOAD;
        }
        long x = mix64(seq + 0x9E3779B97F4A7C15L);
        return (int) (Long.remainderUnsigned(x, STRESS_MAX_PAYLOAD + 1L));
    }

    private static byte[] makePattern(int seq, int len) {
        byte[] out = new byte[len];
        fillPattern(seq, len, out);
        return out;
    }

    private static void fillPattern(int seq, int len, byte[] dst) {
        long s = mix64(((long) seq << 32) ^ (len & 0xFFFFFFFFL) ^ 0xA0761D6478BD642FL);
        int i = 0;
        while (i + 8 <= len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            dst[i] = (byte) s;
            dst[i + 1] = (byte) (s >>> 8);
            dst[i + 2] = (byte) (s >>> 16);
            dst[i + 3] = (byte) (s >>> 24);
            dst[i + 4] = (byte) (s >>> 32);
            dst[i + 5] = (byte) (s >>> 40);
            dst[i + 6] = (byte) (s >>> 48);
            dst[i + 7] = (byte) (s >>> 56);
            i += 8;
        }
        if (i < len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; i < len; i++, k += 8) {
                dst[i] = (byte) (s >>> k);
            }
        }
    }

    private static void verifyPattern(int seq, int len, byte[] buf, int gotLen) {
        if (buf == null) {
            throw new AssertionError("null buffer at seq=" + seq);
        }
        checkEq(len, gotLen, "pattern len seq=" + seq);
        long s = mix64(((long) seq << 32) ^ (len & 0xFFFFFFFFL) ^ 0xA0761D6478BD642FL);
        int i = 0;
        while (i + 8 <= len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; k < 8; k++) {
                byte exp = (byte) (s >>> (k * 8));
                if (buf[i + k] != exp) {
                    throw new AssertionError(
                        "Torn/corrupt byte at seq=" + seq + " len=" + len + " off=" + (i + k)
                            + " exp=" + (exp & 0xFF) + " got=" + (buf[i + k] & 0xFF)
                    );
                }
            }
            i += 8;
        }
        if (i < len) {
            s = mix64(s + 0xE7037ED1A0B428DBL);
            for (int k = 0; i < len; i++, k += 8) {
                byte exp = (byte) (s >>> k);
                if (buf[i] != exp) {
                    throw new AssertionError(
                        "Torn/corrupt tail byte at seq=" + seq + " len=" + len + " off=" + i
                            + " exp=" + (exp & 0xFF) + " got=" + (buf[i] & 0xFF)
                    );
                }
            }
        }
    }

    private static long mix64(long z) {
        z ^= (z >>> 30);
        z *= 0xBF58476D1CE4E5B9L;
        z ^= (z >>> 27);
        z *= 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long exp, long got, String msg) {
        if (exp != got) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + " got=" + got + ")");
        }
    }

    private static void testCursorWrapBoundsAndJniHardening(int feature, NativeBackend backend) {
        // 1. DualSpscRing unsigned 64-bit cursor wraparound across 0xFFFFFFFFFFFFFFFFL.
        DualSpscRing ring = DualSpscRing.allocate(backend, 64L);
        OffHeapRegion raw = ring.region();
        long startCursor = -16L; // 0xFFFFFFFFFFFFFFF0L, aligned mod 64 == 48
        raw.storeLongRelease(DualSpscRing.RING_OFF_TAIL, startCursor);
        raw.storeLongRelease(DualSpscRing.RING_OFF_HEAD, startCursor);
        check(ring.isEmpty(), "empty before u64 wrap");
        checkEq(0L, ring.usedBytes(), "usedBytes 0 before u64 wrap");
        checkEq(64L, ring.freeBytes(), "freeBytes 64 before u64 wrap");

        byte[] p1 = makePattern(901, 20); // 24 framed bytes -> wraps cursor from -16 to +8
        byte[] p2 = makePattern(902, 36); // 40 framed bytes -> exact full (64 B)
        check(ring.tryPush(p1), "push across u64 wrap");
        checkEq(8L, ring.head(), "head wrapped to +8");
        checkEq(24L, ring.usedBytes(), "usedBytes 24 across wrap");
        checkEq(40L, ring.freeBytes(), "freeBytes 40 across wrap");
        check(ring.tryPush(p2), "second push fills ring after wrap");
        check(!ring.tryPush(new byte[0]), "third push drops when full after wrap");
        checkEq(1L, ring.dropped(), "dropped == 1 after wrap overflow");

        verifyPattern(901, 20, ring.tryPop(), 20);
        verifyPattern(902, 36, ring.tryPop(), 36);
        check(ring.isEmpty(), "empty after popping wrapped records");

        // 2. OffHeapRegion int/long off+len wraparound checks.
        final OffHeapRegion r = backend.allocAligned(64L, HostAbi.ALIGNMENT);
        final byte[] buf = new byte[16];
        checkOob("getBytes off+len int wrap", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, Integer.MAX_VALUE, 1); }
        });
        checkOob("putBytes negative len", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, 0, -1); }
        });
        checkOob("getBytes region long wrap", new Runnable() {
            @Override public void run() { r.getBytes(Long.MAX_VALUE, buf, 0, 1); }
        });
        checkOob("fillZero region long wrap", new Runnable() {
            @Override public void run() { r.fillZero(Long.MAX_VALUE, 1L); }
        });

        // 3. JniNativeBackend Java 25 zero-Unsafe path + non-8-byte-aligned fallback + idempotent shutdown.
        JniNativeBackend jni = new JniNativeBackend();
        if (feature >= 9) {
            check(!JniNativeBackend.isUnsafeAvailable(), "Java 9+ skips sun.misc.Unsafe in JniNativeBackend");
        }
        OffHeapRegion aligned128 = jni.allocAligned(128L, 128L);
        if (feature >= NativeBackend.FFM_MIN_JAVA_FEATURE) {
            check(aligned128.address() != 0L, "Java 22+ JNI resolves direct buffer address via MemorySegment");
            checkEq(0L, aligned128.address() & 127L, "Java 22+ JNI 128-byte alignment");
            jni.storeLongRelease(aligned128.address() + 16L, 0xCAFEBABE12345678L);
            checkEq(0xCAFEBABE12345678L, jni.loadLongAcquire(aligned128.address() + 16L), "JNI tracked raw addr");
        }
        OffHeapRegion aligned4 = jni.allocAligned(32L, 4L);
        aligned4.storeLongRelease(0L, 0x0F1E2D3C4B5A6978L);
        checkEq(0x0F1E2D3C4B5A6978L, aligned4.loadLongAcquire(0L), "JNI 4-byte-aligned acquire/release");
        jni.shutdown();
        jni.shutdown();
        checkEq(0, jni.trackedAllocationCount(), "JNI shutdown idempotent");
    }

    private static void testFfmBackendHardening(int feature, final NativeBackend backend) throws Exception {
        // 1. Exhaustive bulk getBytes/putBytes/fillZero wraparound and alignment checks on active backend.
        final OffHeapRegion r = backend.allocAligned(64L, HostAbi.ALIGNMENT);
        final byte[] buf = new byte[16];
        checkOob("putBytes off+len int wrap", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, Integer.MAX_VALUE, 1); }
        });
        checkOob("putBytes max+max int wrap", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, Integer.MAX_VALUE, Integer.MAX_VALUE); }
        });
        checkOob("getBytes 1+max int wrap", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, 1, Integer.MAX_VALUE); }
        });
        checkOob("getBytes negative off", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, -1, 1); }
        });
        checkOob("getBytes negative len", new Runnable() {
            @Override public void run() { r.getBytes(0L, buf, 0, -1); }
        });
        checkOob("putBytes min int len", new Runnable() {
            @Override public void run() { r.putBytes(0L, buf, 0, Integer.MIN_VALUE); }
        });
        checkOob("getBytes null dst", new Runnable() {
            @Override public void run() { r.getBytes(0L, null, 0, 0); }
        });
        checkOob("putBytes null src", new Runnable() {
            @Override public void run() { r.putBytes(0L, null, 0, 0); }
        });
        checkOob("putBytes region long wrap", new Runnable() {
            @Override public void run() { r.putBytes(Long.MAX_VALUE, buf, 0, 1); }
        });
        checkOob("putBytes region negative off", new Runnable() {
            @Override public void run() { r.putBytes(-1L, buf, 0, 1); }
        });
        checkOob("getBytes region end+1", new Runnable() {
            @Override public void run() { r.getBytes(64L, buf, 0, 1); }
        });
        checkOob("fillZero negative len", new Runnable() {
            @Override public void run() { r.fillZero(0L, -1L); }
        });
        checkOob("fillZero 1+Long.MAX_VALUE wrap", new Runnable() {
            @Override public void run() { r.fillZero(1L, Long.MAX_VALUE); }
        });
        checkOob("loadLongAcquire region -8", new Runnable() {
            @Override public void run() { r.loadLongAcquire(-8L); }
        });
        checkOob("loadLongAcquire region end", new Runnable() {
            @Override public void run() { r.loadLongAcquire(64L); }
        });
        checkOob("storeLongRelease region partial tail", new Runnable() {
            @Override public void run() { r.storeLongRelease(60L, 1L); }
        });
        checkOob("storeLongRelease region long wrap", new Runnable() {
            @Override public void run() { r.storeLongRelease(Long.MAX_VALUE - 7L, 1L); }
        });
        // Zero-length copies at exact boundary must succeed without throwing.
        r.putBytes(64L, buf, buf.length, 0);
        r.getBytes(64L, buf, buf.length, 0);
        r.putLong(0L, 0x123456789ABCDEF0L);
        r.fillZero(64L, 0L);
        checkEq(0x123456789ABCDEF0L, r.getLong(0L), "fillZero(64, 0) leaves data untouched");
        r.fillZero(0L, 64L);
        checkEq(0L, r.getLong(0L), "fillZero(0, 64) clears whole region");

        checkIae("allocAligned bytes=0", new Runnable() {
            @Override public void run() { backend.allocAligned(0L, 8L); }
        });
        checkIae("allocAligned align=0", new Runnable() {
            @Override public void run() { backend.allocAligned(8L, 0L); }
        });
        checkIae("allocAligned non-pow2 align", new Runnable() {
            @Override public void run() { backend.allocAligned(8L, 24L); }
        });

        if (feature < NativeBackend.FFM_MIN_JAVA_FEATURE || !"ffm-25".equals(backend.backendName())) {
            return;
        }

        // 2. Raw-address cursor guard checks + stderr WARNING-free FFM verification on JDK 25.
        final PrintStream origErr = System.err;
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(errBuf, true, "UTF-8"));

            checkIae("region loadLongAcquire misaligned", new Runnable() {
                @Override public void run() { r.loadLongAcquire(4L); }
            });
            checkIae("region storeLongRelease misaligned", new Runnable() {
                @Override public void run() { r.storeLongRelease(4L, 1L); }
            });
            checkIae("raw loadLongAcquire 0", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(0L); }
            });
            checkIae("raw loadLongAcquire -8", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(-8L); }
            });
            checkIae("raw loadLongAcquire MIN_VALUE", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(Long.MIN_VALUE); }
            });
            checkIae("raw loadLongAcquire MAX_VALUE", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(Long.MAX_VALUE); }
            });
            checkIae("raw storeLongRelease MAX_VALUE-7 wrap", new Runnable() {
                @Override public void run() { backend.storeLongRelease(Long.MAX_VALUE - 7L, 1L); }
            });
            checkIae("raw loadLongAcquire +1", new Runnable() {
                @Override public void run() { backend.loadLongAcquire(r.address() + 1L); }
            });
            checkIae("raw storeLongRelease +4", new Runnable() {
                @Override public void run() { backend.storeLongRelease(r.address() + 4L, 1L); }
            });
            backend.storeLongRelease(r.address() + 24L, 0x01020304FEDCBA98L);
            checkEq(0x01020304FEDCBA98L, backend.loadLongAcquire(r.address() + 24L), "FFM ALL_MEMORY round-trip");
            checkEq(0x01020304FEDCBA98L, r.loadLongAcquire(24L), "FFM region sees raw ALL_MEMORY store");

            // 3. FfmNativeBackend scratch vs >8 KiB spill, shader.msfu_hex 1,984 B, UTF-8, reentrancy,
            //    exact invokeExact handles, VirtualMachineError rethrow, and idempotent shutdown().
            final Class<?> ffmCls = backend.getClass();
            final Method copyNative = ffmCls.getDeclaredMethod("copyNativeForTest", long.class, int.class);
            final Method forTest = ffmCls.getDeclaredMethod(
                "forTest",
                MethodHandle.class, MethodHandle.class, MethodHandle.class,
                MethodHandle.class, MethodHandle.class, MethodHandle.class,
                MethodHandle.class, MethodHandle.class, MethodHandle.class
            );
            final int scratchBytes = ffmCls.getDeclaredField("SCRATCH_BYTES").getInt(null);
            checkEq(8192, scratchBytes, "FFM SCRATCH_BYTES is 8 KiB");

            final AtomicInteger cfgCalls = new AtomicInteger();
            final AtomicInteger mmapCalls = new AtomicInteger();
            final AtomicInteger shutdownCalls = new AtomicInteger();
            final AtomicLong lastFlags = new AtomicLong();
            final AtomicLong lastP1 = new AtomicLong();
            final AtomicLong lastP2 = new AtomicLong();
            final AtomicLong lastLen1 = new AtomicLong();
            final AtomicLong lastLen2 = new AtomicLong();
            final AtomicReference<byte[]> lastB1 = new AtomicReference<byte[]>();
            final AtomicReference<byte[]> lastB2 = new AtomicReference<byte[]>();
            final AtomicBoolean throwOomNext = new AtomicBoolean();
            final AtomicReference<Runnable> reentrantHook = new AtomicReference<Runnable>();

            MethodHandles.Lookup lk = MethodHandles.lookup();
            FfmTestRecorder rec = new FfmTestRecorder(
                copyNative, cfgCalls, mmapCalls, shutdownCalls,
                lastFlags, lastP1, lastP2, lastLen1, lastLen2, lastB1, lastB2,
                throwOomNext, reentrantHook
            );
            MethodHandle mhAbi = lk.findStatic(
                FfmTestRecorder.class, "abi", MethodType.methodType(int.class)
            );
            MethodHandle mhShutdown = lk.findVirtual(
                FfmTestRecorder.class, "shutdown", MethodType.methodType(void.class)
            ).bindTo(rec);
            MethodHandle mhDispatch = lk.findVirtual(
                FfmTestRecorder.class, "dispatch", MethodType.methodType(int.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhPoll = lk.findStatic(
                FfmTestRecorder.class, "poll", MethodType.methodType(int.class, long.class)
            );
            MethodHandle mhMmap = lk.findVirtual(
                FfmTestRecorder.class, "mmap", MethodType.methodType(long.class, long.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhQuery = lk.findStatic(
                FfmTestRecorder.class, "query",
                MethodType.methodType(long.class, long.class, long.class, long.class, long.class)
            );
            MethodHandle mhSetCfg = lk.findVirtual(
                FfmTestRecorder.class, "setCfg",
                MethodType.methodType(int.class, long.class, long.class, long.class, long.class, long.class)
            ).bindTo(rec);
            MethodHandle mhLastTrap = lk.findStatic(
                FfmTestRecorder.class, "lastTrap", MethodType.methodType(int.class)
            );

            final NativeBackend ffm = (NativeBackend) forTest.invoke(
                null, mhAbi, mhShutdown, mhDispatch, mhPoll, mhMmap, mhSetCfg, mhQuery, mhSetCfg, mhLastTrap
            );
            check(ffm.isBound(), "FFM test backend bound");
            checkEq(HostAbi.ABI_VERSION, ffm.abiVersion(), "FFM abiVersion");
            checkEq(7, ffm.dispatch(0x1000L, 0x20L), "FFM dispatch");
            checkEq(3, ffm.pollControl(0x1000L), "FFM pollControl");
            checkEq(42L, ffm.query(1L, 2L, 0L, 0L), "FFM query");
            checkEq(0, ffm.lastTrap(), "FFM lastTrap");

            // Invalid empty/null keys rejected without invoking native handle.
            checkEq(-1, ffm.setConfig(0L, null, "x"), "FFM setConfig null key");
            checkEq(-1, ffm.setConfig(0L, "", "x"), "FFM setConfig empty key");
            checkEq(0, cfgCalls.get(), "FFM invalid keys did not invoke downcall");

            // Small ASCII config -> thread-local scratch.
            checkEq(0, ffm.setConfig(0x5L, "hud.hidden", "1"), "FFM setConfig small");
            long scratchBase = lastP1.get();
            check(scratchBase != 0L, "FFM scratch address non-zero");
            checkEq(0x5L, lastFlags.get(), "FFM setConfig flags forwarded");
            checkEq(scratchBase + 10L, lastP2.get(), "FFM small val packed right after key");
            check(Arrays.equals("hud.hidden".getBytes(StandardCharsets.UTF_8), lastB1.get()), "FFM small key bytes");
            check(Arrays.equals("1".getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM small val bytes");

            // Empty and null values -> valPtr == 0, valLen == 0.
            checkEq(0, ffm.setConfig(0L, "hud.hidden", null), "FFM setConfig null val");
            checkEq(scratchBase, lastP1.get(), "FFM null val reuses scratch");
            checkEq(0L, lastP2.get(), "FFM null val passes 0 ptr");
            checkEq(0L, lastLen2.get(), "FFM null val passes 0 len");
            checkEq(0, ffm.setConfig(0L, "hud.hidden", ""), "FFM setConfig empty val");
            checkEq(0L, lastP2.get(), "FFM empty val passes 0 ptr");

            // shader.msfu_hex 1,984 B hot path -> reuses scratch, zero error.
            String msfuHex = repeatHex(1984);
            checkEq(0, ffm.setConfig(0L, NativeShaderBridge.CFG_SHADER_MSFU_HEX, msfuHex), "FFM shader.msfu_hex 1984 B");
            checkEq(scratchBase, lastP1.get(), "FFM shader.msfu_hex reuses scratch");
            checkEq(15L, lastLen1.get(), "FFM shader.msfu_hex key len");
            checkEq(1984L, lastLen2.get(), "FFM shader.msfu_hex val len");
            check(Arrays.equals(msfuHex.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM shader.msfu_hex bytes");

            // Exact 8,192 B boundary stays in scratch.
            String exactVal = repeatChar('a', scratchBytes - 1);
            checkEq(0, ffm.setConfig(0L, "k", exactVal), "FFM exact 8 KiB setConfig");
            checkEq(scratchBase, lastP1.get(), "FFM exact 8 KiB stays in scratch");
            check(Arrays.equals(exactVal.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM exact 8 KiB bytes");

            // 8,193 B and 16 KiB spill to Arena.ofConfined() (distinct native address).
            String spill1 = repeatChar('b', scratchBytes);
            checkEq(0, ffm.setConfig(0L, "k", spill1), "FFM 8193 B spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM 8193 B spilled off scratch");
            check(Arrays.equals(spill1.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM 8193 B bytes");

            String spill16k = repeatChar('c', 16384);
            checkEq(0, ffm.setConfig(1L, "k", spill16k), "FFM 16 KiB spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM 16 KiB spilled off scratch");
            checkEq(16384L, lastLen2.get(), "FFM 16 KiB len");
            check(Arrays.equals(spill16k.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM 16 KiB bytes");

            // Non-ASCII UTF-8 small stays in scratch; 5,000 'e-acute' (10,000 UTF-8 B) spills; lone surrogate matches UTF-8.
            String utf8Small = "h\u00E9llo\uD83C\uDF0D";
            checkEq(0, ffm.setConfig(0L, "k", utf8Small), "FFM UTF-8 small");
            checkEq(scratchBase, lastP1.get(), "FFM UTF-8 small stays in scratch");
            check(Arrays.equals(utf8Small.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM UTF-8 small bytes");

            String utf8Spill = repeatChar('\u00E9', 5000);
            checkEq(0, ffm.setConfig(0L, "k", utf8Spill), "FFM UTF-8 spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM UTF-8 10000 B spilled");
            check(Arrays.equals(utf8Spill.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM UTF-8 spill bytes");

            String loneSurrogate = "a\uD800b";
            checkEq(0, ffm.setConfig(0L, "k", loneSurrogate), "FFM lone surrogate");
            check(Arrays.equals(loneSurrogate.getBytes(StandardCharsets.UTF_8), lastB2.get()), "FFM lone surrogate UTF-8");

            // Reentrant setConfig inside active callback spills inner call without corrupting outer scratch.
            final AtomicLong innerP1 = new AtomicLong();
            final AtomicReference<byte[]> outerAfterInner = new AtomicReference<byte[]>();
            final long expectedOuterP1 = scratchBase;
            reentrantHook.set(new Runnable() {
                @Override
                public void run() {
                    checkEq(0, ffm.setConfig(0L, "inner", "2"), "FFM reentrant inner setConfig");
                    innerP1.set(lastP1.get());
                    try {
                        outerAfterInner.set((byte[]) copyNative.invoke(null, expectedOuterP1, 10));
                    } catch (Throwable t) {
                        throw new AssertionError("copyNative failed", t);
                    }
                }
            });
            checkEq(0, ffm.setConfig(0L, "outer", "12345"), "FFM reentrant outer setConfig");
            check(innerP1.get() != 0L && innerP1.get() != expectedOuterP1, "FFM reentrant inner spilled off scratch");
            check(Arrays.equals("outer12345".getBytes(StandardCharsets.UTF_8), outerAfterInner.get()),
                "FFM reentrant inner preserved outer scratch");

            // Subsequent small call reuses the original scratch base address again.
            checkEq(0, ffm.setConfig(0L, "after", "ok"), "FFM post-reentrant setConfig");
            checkEq(scratchBase, lastP1.get(), "FFM scratch released and reused");

            // mmapClot and reloadMod scratch vs spill.
            checkEq(100L, ffm.mmapClot(2L, "pack.clot"), "FFM mmapClot small");
            checkEq(scratchBase, lastP1.get(), "FFM mmapClot small uses scratch");
            String bigPath = repeatChar('p', scratchBytes + 128);
            checkEq(100L, ffm.mmapClot(2L, bigPath), "FFM mmapClot spill");
            check(lastP1.get() != 0L && lastP1.get() != scratchBase, "FFM mmapClot spilled");
            check(Arrays.equals(bigPath.getBytes(StandardCharsets.UTF_8), lastB1.get()), "FFM mmapClot spill bytes");
            checkEq(2, mmapCalls.get(), "FFM mmapClot call count");
            checkEq(0, ffm.reloadMod(1L, "mod.dll", "shadow"), "FFM reloadMod small");
            checkEq(scratchBase, lastP1.get(), "FFM reloadMod small uses scratch");

            // VirtualMachineError must be rethrown rather than swallowed.
            throwOomNext.set(true);
            boolean sawVme = false;
            try {
                ffm.dispatch(0L, 0L);
            } catch (OutOfMemoryError expected) {
                sawVme = true;
            }
            check(sawVme, "FFM dispatch rethrows VirtualMachineError");

            // Concurrent and repeated shutdown() must invoke native shutdown exactly once.
            final int threads = 4;
            final CountDownLatch ready = new CountDownLatch(threads);
            final CountDownLatch go = new CountDownLatch(1);
            final AtomicReference<Throwable> sdFail = new AtomicReference<Throwable>();
            Thread[] workers = new Thread[threads];
            for (int i = 0; i < threads; i++) {
                workers[i] = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        ready.countDown();
                        try {
                            go.await(5L, TimeUnit.SECONDS);
                            ffm.shutdown();
                        } catch (Throwable t) {
                            sdFail.compareAndSet(null, t);
                        }
                    }
                }, "marrow-ffm-shutdown-" + i);
                workers[i].start();
            }
            check(ready.await(5L, TimeUnit.SECONDS), "shutdown workers ready");
            go.countDown();
            for (int i = 0; i < threads; i++) {
                workers[i].join(5000L);
                check(!workers[i].isAlive(), "shutdown worker finished");
            }
            if (sdFail.get() != null) {
                throw new AssertionError("concurrent FFM shutdown failed", sdFail.get());
            }
            ffm.shutdown();
            checkEq(1, shutdownCalls.get(), "FFM shutdown invoked exactly once across concurrent/repeat calls");
            check(!ffm.isBound(), "FFM unbound after shutdown");
            checkEq(-1, ffm.abiVersion(), "FFM abiVersion after shutdown");
            checkEq(0, ffm.dispatch(0L, 1L), "FFM dispatch after shutdown");
            checkEq(-1, ffm.setConfig(0L, "hud.hidden", "1"), "FFM setConfig after shutdown");
            checkEq(-1L, ffm.mmapClot(0L, "pack.clot"), "FFM mmapClot after shutdown");
        } finally {
            System.err.flush();
            System.setErr(origErr);
            String captured = errBuf.toString("UTF-8");
            if (!captured.isEmpty()) {
                origErr.print(captured);
            }
            check(!captured.contains("WARNING:"), "FFM backend must emit 0 WARNING: lines on JDK 25");
        }
    }

    private static final class FfmTestRecorder {
        private final Method copyNative;
        private final AtomicInteger cfgCalls;
        private final AtomicInteger mmapCalls;
        private final AtomicInteger shutdownCalls;
        private final AtomicLong lastFlags;
        private final AtomicLong lastP1;
        private final AtomicLong lastP2;
        private final AtomicLong lastLen1;
        private final AtomicLong lastLen2;
        private final AtomicReference<byte[]> lastB1;
        private final AtomicReference<byte[]> lastB2;
        private final AtomicBoolean throwOomNext;
        private final AtomicReference<Runnable> reentrantHook;

        FfmTestRecorder(
            Method copyNative,
            AtomicInteger cfgCalls,
            AtomicInteger mmapCalls,
            AtomicInteger shutdownCalls,
            AtomicLong lastFlags,
            AtomicLong lastP1,
            AtomicLong lastP2,
            AtomicLong lastLen1,
            AtomicLong lastLen2,
            AtomicReference<byte[]> lastB1,
            AtomicReference<byte[]> lastB2,
            AtomicBoolean throwOomNext,
            AtomicReference<Runnable> reentrantHook
        ) {
            this.copyNative = copyNative;
            this.cfgCalls = cfgCalls;
            this.mmapCalls = mmapCalls;
            this.shutdownCalls = shutdownCalls;
            this.lastFlags = lastFlags;
            this.lastP1 = lastP1;
            this.lastP2 = lastP2;
            this.lastLen1 = lastLen1;
            this.lastLen2 = lastLen2;
            this.lastB1 = lastB1;
            this.lastB2 = lastB2;
            this.throwOomNext = throwOomNext;
            this.reentrantHook = reentrantHook;
        }

        static int abi() {
            return HostAbi.ABI_VERSION;
        }

        static int poll(long frameAddr) {
            return frameAddr != 0L ? 3 : -1;
        }

        static long query(long kind, long arg, long outAddr, long outCap) {
            return (kind == 1L && arg == 2L && outAddr == 0L && outCap == 0L) ? 42L : -1L;
        }

        static int lastTrap() {
            return 0;
        }

        int dispatch(long frameAddr, long hookBit) {
            if (throwOomNext.compareAndSet(true, false)) {
                throw new OutOfMemoryError("synthetic-vme-test");
            }
            return (frameAddr == 0x1000L && hookBit == 0x20L) ? 7 : 0;
        }

        void shutdown() {
            shutdownCalls.incrementAndGet();
        }

        long mmap(long slot, long ptr, long len) throws Exception {
            mmapCalls.incrementAndGet();
            lastP1.set(ptr);
            lastLen1.set(len);
            lastB1.set((byte[]) copyNative.invoke(null, ptr, (int) len));
            return slot == 2L ? 100L : -1L;
        }

        int setCfg(long flags, long p1, long len1, long p2, long len2) throws Exception {
            cfgCalls.incrementAndGet();
            byte[] b1 = (byte[]) copyNative.invoke(null, p1, (int) len1);
            byte[] b2 = (byte[]) copyNative.invoke(null, p2, (int) len2);
            Runnable hook = reentrantHook.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            lastFlags.set(flags);
            lastP1.set(p1);
            lastP2.set(p2);
            lastLen1.set(len1);
            lastLen2.set(len2);
            lastB1.set(b1);
            lastB2.set(b2);
            return 0;
        }
    }

    private static void testPlayerInvSyncInterruptedScanPreservesDelta() {
        PlayerInvSync sync = new PlayerInvSync();
        long pid = 4242L;
        check(sync.registerPlayer(pid), "register player for PlayerInvSync scan test");

        final long stone = 0x1122334455667788L;
        final long shield = 0x8877665544332211L;
        check(sync.syncSlot(pid, 0, stone, 10, 64, 0), "seed slot 0");
        sync.clearInvDirty(pid);
        int genBefore = sync.getInvGen(pid);
        check(genBefore != 0, "initial invGen is non-zero");

        final boolean[] failAtCursor = { true };
        final PlayerInvSync.MutableSlot[] savedRef = { null };
        PlayerInvSync.SlotReader reader = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    savedRef[0] = out;
                    out.set(stone, 25, 64, 7);
                } else if (slot == 40) {
                    out.set(shield, 1, 1, 3);
                } else if (slot == PlayerInvSync.PLAYER_CARRIED_SLOT && failAtCursor[0]) {
                    throw new IllegalStateException("simulated cursor read failure");
                }
            }
        };

        boolean threw = false;
        try {
            sync.syncInventory(pid, reader);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw, "syncInventory propagates reader exception at slot 41");
        checkEq(PlayerInvSync.MirrorStack.of(stone, 10, 64, 0), sync.getSlot(pid, 0),
            "interrupted scan leaves slot 0 unchanged");
        checkEq(PlayerInvSync.MirrorStack.EMPTY, sync.getSlot(pid, 40),
            "interrupted scan leaves slot 40 unchanged");
        checkEq(genBefore, sync.getInvGen(pid), "interrupted scan leaves invGen unchanged");
        check(!sync.isInvDirty(pid), "interrupted scan leaves invDirty false");

        // Retry succeeds and observes the delta.
        failAtCursor[0] = false;
        check(sync.syncInventory(pid, reader), "retry after interrupted scan detects delta");
        check(savedRef[0] != null, "reader received reusable MutableSlot");
        checkEq(PlayerInvSync.MirrorStack.of(stone, 25, 64, 7), sync.getSlot(pid, 0),
            "retry commits updated slot 0");
        checkEq(PlayerInvSync.MirrorStack.of(shield, 1, 1, 3), sync.getSlot(pid, 40),
            "retry commits updated slot 40");
        checkEq(genBefore + 1, sync.getInvGen(pid), "retry bumps invGen once");
        check(sync.isInvDirty(pid), "retry sets invDirty");
        check(!sync.syncInventory(pid, reader), "identical rescan returns false");
        checkEq(genBefore + 1, sync.getInvGen(pid), "identical rescan leaves invGen unchanged");
    }

    private static void testPlayerInvSyncRejectsNestedScan() {
        final PlayerInvSync sync = new PlayerInvSync();
        final long playerA = 101L;
        final long playerB = 202L;
        check(sync.registerPlayer(playerA), "register player A");
        check(sync.registerPlayer(playerB), "register player B");

        final long stone = 0x1001L;
        final long dirt = 0x2002L;
        final long iron = 0x3003L;
        final long gold = 0x4004L;
        final long diamond = 0x5005L;

        check(sync.syncSlot(playerA, 0, stone, 1, 64, 0), "seed A slot 0");
        check(sync.syncSlot(playerB, 0, dirt, 2, 64, 0), "seed B slot 0");
        sync.clearInvDirty(playerA);
        sync.clearInvDirty(playerB);
        int genA = sync.getInvGen(playerA);
        int genB = sync.getInvGen(playerB);

        final int[] readerBCalls = { 0 };
        final PlayerInvSync.SlotReader readerB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                readerBCalls[0]++;
                if (slot == 0) {
                    out.set(diamond, 64, 64, 9);
                }
            }
        };

        // 1. Nested call caught inside A's reader is rejected before touching scratch storage.
        final boolean[] nestedBRejected = { false };
        final boolean[] nestedUnknownRejected = { false };
        PlayerInvSync.SlotReader readerACatch = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 10, 64, 1);
                } else if (slot == 1) {
                    try {
                        sync.syncInventory(playerB, readerB);
                    } catch (IllegalStateException expected) {
                        nestedBRejected[0] = true;
                    }
                    try {
                        sync.syncInventory(999L, readerB);
                    } catch (IllegalStateException expected) {
                        nestedUnknownRejected[0] = true;
                    }
                    out.set(gold, 5, 64, 2);
                }
            }
        };

        check(sync.syncInventory(playerA, readerACatch), "outer A scan commits after rejecting nested call");
        check(nestedBRejected[0], "nested syncInventory for player B throws IllegalStateException");
        check(nestedUnknownRejected[0], "nested syncInventory for unknown player throws IllegalStateException");
        checkEq(0, readerBCalls[0], "nested reader is never invoked");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 10, 64, 1), sync.getSlot(playerA, 0),
            "A slot 0 preserves A's staged iron");
        checkEq(PlayerInvSync.MirrorStack.of(gold, 5, 64, 2), sync.getSlot(playerA, 1),
            "A slot 1 commits A's gold");
        checkEq(genA + 1, sync.getInvGen(playerA), "A invGen bumped once");
        check(sync.isInvDirty(playerA), "A marked dirty");
        checkEq(PlayerInvSync.MirrorStack.of(dirt, 2, 64, 0), sync.getSlot(playerB, 0),
            "B slot 0 remains unchanged");
        checkEq(genB, sync.getInvGen(playerB), "B invGen remains unchanged");
        check(!sync.isInvDirty(playerB), "B remains clean");

        // 2. Uncaught nested call aborts A without committing and clears the guard in finally.
        sync.clearInvDirty(playerA);
        int genAAfter = sync.getInvGen(playerA);
        PlayerInvSync.SlotReader readerAThrow = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 20, 64, 3);
                } else if (slot == 1) {
                    sync.syncInventory(playerB, readerB);
                }
            }
        };
        boolean propagated = false;
        try {
            sync.syncInventory(playerA, readerAThrow);
        } catch (IllegalStateException expected) {
            propagated = true;
        }
        check(propagated, "uncaught nested syncInventory propagates IllegalStateException");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 10, 64, 1), sync.getSlot(playerA, 0),
            "aborted outer scan leaves A slot 0 unchanged");
        checkEq(genAAfter, sync.getInvGen(playerA), "aborted outer scan leaves A invGen unchanged");
        check(!sync.isInvDirty(playerA), "aborted outer scan leaves A clean");

        // 3. Subsequent scan succeeds once the guard is cleared.
        check(sync.syncInventory(playerB, readerB), "scan for B succeeds after outer scan unwinds");
        checkEq(PlayerInvSync.MirrorStack.of(diamond, 64, 64, 9), sync.getSlot(playerB, 0),
            "B slot 0 updates to diamond on clean scan");
        checkEq(genB + 1, sync.getInvGen(playerB), "B invGen bumped once on clean scan");
    }

    private static void testPlayerInvSyncAbortsCommitWhenRemovedOrReplacedDuringScan() {
        final long iron = 0x1111L;
        final long gold = 0x2222L;
        final long emerald = 0x3333L;
        final long playerA = 101L;
        final long playerB = 202L;
        final long playerC = 303L;

        // 1. Only A registered: A's reader removes A and registers B (reusing A's PlayerEntry).
        final PlayerInvSync sync = new PlayerInvSync();
        check(sync.registerPlayer(playerA), "register A");
        PlayerInvSync.SlotReader replaceWithB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 16, 64, 1);
                    check(sync.removePlayer(playerA), "remove A during scan");
                    check(sync.registerPlayer(playerB), "register B into freed entry during scan");
                } else if (slot == 41) {
                    out.set(gold, 4, 64, 2);
                }
            }
        };
        check(!sync.syncInventory(playerA, replaceWithB), "scan aborts when A is removed and replaced by B");
        check(!sync.hasPlayer(playerA), "A remains absent");
        check(sync.hasPlayer(playerB), "B remains registered");
        checkEq(0, sync.getInvGen(playerB), "B starts with invGen 0");
        check(!sync.isInvDirty(playerB), "B starts clean");
        for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
            checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerB, s),
                "B slot " + s + " stays empty after aborted A scan");
        }

        // 2. Removing A without registering anyone discards staged slots and keeps subsequent C empty.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "re-register A for remove-only case");
        PlayerInvSync.SlotReader removeOnly = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 8, 64, 0);
                    check(sync.removePlayer(playerA), "remove A alone during scan");
                }
            }
        };
        check(!sync.syncInventory(playerA, removeOnly), "scan aborts when A is removed alone");
        check(!sync.hasPlayer(playerA), "A is absent after remove-only scan");
        check(sync.registerPlayer(playerC), "register C after remove-only scan");
        checkEq(0, sync.getInvGen(playerC), "C starts with invGen 0");
        check(!sync.isInvDirty(playerC), "C starts clean");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerC, 0),
            "C slot 0 stays empty");

        // 3. Removing A and re-registering the same entityId A still aborts the stale scan.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "register A for remove-and-reregister case");
        PlayerInvSync.SlotReader reregisterA = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(iron, 32, 64, 5);
                    check(sync.removePlayer(playerA), "remove original A during scan");
                    check(sync.registerPlayer(playerA), "re-register fresh A during scan");
                    check(sync.syncSlot(playerA, 2, emerald, 3, 64, 0), "populate fresh A slot 2");
                }
            }
        };
        check(!sync.syncInventory(playerA, reregisterA), "scan aborts when A is removed and re-registered");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerA, 0),
            "fresh A slot 0 does not receive stale scan data");
        checkEq(PlayerInvSync.MirrorStack.of(emerald, 3, 64, 0), sync.getSlot(playerA, 2),
            "fresh A slot 2 keeps its own data");
        checkEq(1, sync.getInvGen(playerA), "fresh A invGen reflects only its own syncSlot");

        // 4. clearAll() + registerPlayer(B) during scan also aborts cleanly.
        sync.clearAll();
        check(sync.registerPlayer(playerA), "register A for clearAll case");
        PlayerInvSync.SlotReader clearAndRegisterB = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    out.set(gold, 12, 64, 0);
                    sync.clearAll();
                    check(sync.registerPlayer(playerB), "register B after clearAll during scan");
                }
            }
        };
        check(!sync.syncInventory(playerA, clearAndRegisterB), "scan aborts after clearAll + register B");
        checkEq(0, sync.getInvGen(playerB), "B invGen stays 0 after clearAll during scan");
        check(!sync.isInvDirty(playerB), "B stays clean after clearAll during scan");
        checkEq(PlayerInvSync.MirrorStack.of(0L, 0, 0, 0), sync.getSlot(playerB, 0),
            "B slot 0 stays empty after clearAll during scan");

        // 5. Removing an unrelated player C (swap-removing A's entry to dense index 0) still commits A.
        sync.clearAll();
        check(sync.registerPlayer(playerC), "register C at dense 0");
        check(sync.registerPlayer(playerA), "register A at dense 1");
        PlayerInvSync.SlotReader removeUnrelatedC = new PlayerInvSync.SlotReader() {
            @Override
            public void read(int slot, PlayerInvSync.MutableSlot out) {
                if (slot == 0) {
                    check(sync.removePlayer(playerC), "remove unrelated C during A scan");
                    out.set(iron, 7, 64, 1);
                }
            }
        };
        check(sync.syncInventory(playerA, removeUnrelatedC), "A scan still commits after removing unrelated C");
        check(!sync.hasPlayer(playerC), "C is removed");
        checkEq(PlayerInvSync.MirrorStack.of(iron, 7, 64, 1), sync.getSlot(playerA, 0),
            "A slot 0 commits after swap-remove");
        checkEq(1, sync.getInvGen(playerA), "A invGen bumped once");
        check(sync.isInvDirty(playerA), "A marked dirty");
    }

    private static String repeatChar(char c, int count) {
        char[] chars = new char[count];
        Arrays.fill(chars, c);
        return new String(chars);
    }

    private static String repeatHex(int count) {
        final char[] hex = "0123456789abcdef".toCharArray();
        char[] chars = new char[count];
        for (int i = 0; i < count; i++) {
            chars[i] = hex[i & 15];
        }
        return new String(chars);
    }

    private static void checkIae(String label, Runnable r) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("FAIL: expected IllegalArgumentException for " + label);
    }

    private static void checkOob(String label, Runnable r) {
        try {
            r.run();
        } catch (IndexOutOfBoundsException expected) {
            return;
        }
        throw new AssertionError("FAIL: expected IndexOutOfBoundsException for " + label);
    }

    private static void checkEq(Object exp, Object got, String msg) {
        if (exp == null ? got != null : !exp.equals(got)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + exp + " got=" + got + ")");
        }
    }
}
