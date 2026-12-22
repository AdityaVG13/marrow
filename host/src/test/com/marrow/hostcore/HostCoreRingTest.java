package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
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
        testCursorWrapBoundsAndJniHardening(feature, backend);
        testMarrowBridgeSmoke();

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
