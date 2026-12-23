package com.marrow.hostcore;

import com.marrow.hostcore.Msh2ShapeReader.QuarterBox;
import com.marrow.hostcore.PortMirrorContainer.ChangeListener;
import com.marrow.hostcore.PortMirrorContainer.Slot;
import com.marrow.hostcore.PortMirrorContainer.Store;
import com.marrow.hostcore.WorldIdMap17.Diff;
import com.marrow.hostcore.WorldIdMap17.Kind;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.CRC32;

/**
 * Self-contained pure Java 8 test suite verifying {@link Msh2ShapeReader},
 * {@link PortMirrorContainer}, {@link WorldIdMap17}, and {@link ItemDef88} against real
 * golden binary blobs emitted by {@code packages/game/content}, {@code packages/core/save},
 * and {@code packages/engine/world_mirror}.
 */
public final class ProxyHelpersTest {
    private static int passed;

    // Golden MSH2 v1 blob emitted by content.Msh2Builder (10 entries, 21 QuarterBoxes).
    private static final String GOLDEN_MSH2_HEX =
            "4d534832010000000a0000001500000000000000ffff000000000000010000000700000000000000"
            + "01000000030000000700000001000000040000000300000007000000020000000700000003000000"
            + "07000000030000000a00000003000000070000000300010000000000000000000700000004000000"
            + "0d000000030000000700000005000000100000000300000007000000ffff02001300000001000000"
            + "010000803f0001001400000001000000e0ff0000fcff6000410044001400f8ff14002c00faff2c00"
            + "1500faff15002b0000002b001a0004001a002600050026001400460014002c0048002c0015004000"
            + "15002b0046002b001a003b001a0026003c00260014001400f8ff2c002c00faff15001500faff2b00"
            + "2b0000001a001a0004002600260005001400140046002c002c0048001500150040002b002b004600"
            + "1a001a003b00260026003c00f8ff14001400faff2c002c00faff1500150000002b002b0004001a00"
            + "1a0005002600260046001400140048002c002c0040001500150046002b002b003b001a001a003c00"
            + "26002600100010001000300030003000080000000800380020003800c7dad9e2";

    // Golden 36 (fromFace, toFace) QuarterBox rotations emitted by content.quarter_box_rotate_facing
    // for QuarterBox(-12, 7, 19, 29, 51, 83).
    private static final String GOLDEN_ROT36_HEX =
            "f4ff070013001d0033005300f4ff0d00edff1d0039002d00f4ffedff07001d002d0033002300edff"
            + "0d004c002d0039000700edff230033002d004c000d00edfff4ff39002d001d00f4ff0d00edff1d00"
            + "39002d00f4ff070013001d0033005300f4ff13000d001d00530039002300130007004c0053003300"
            + "0d0013002300390053004c0007001300f4ff330053001d00f4ff13000d001d0053003900f4ffedff"
            + "07001d002d003300f4ff070013001d003300530023000700edff4c0033002d001300070023005300"
            + "33004c00edff0700f4ff2d0033001d002300edff0d004c002d0039002300130007004c0053003300"
            + "23000700edff4c0033002d00f4ff070013001d0033005300edff0700f4ff2d0033001d0013000700"
            + "2300530033004c00edfff4ff0d002d001d003900edff230007002d004c003300edff0700f4ff2d00"
            + "33001d00130007002300530033004c00f4ff070013001d003300530023000700edff4c0033002d00"
            + "130023000d0053004c0039001300f4ff070053001d003300130007002300530033004c00edff0700"
            + "f4ff2d0033001d0023000700edff4c0033002d00f4ff070013001d0033005300";

    // Golden MCNT v1 blob emitted by content.ContentPackBuilder with an ItemDef and embedded MSH2.
    private static final String GOLDEN_MCNT_HEX =
            "544e434d0100000005000000100000002802000000000000c80100002f000000fd82a0614ef5c107"
            + "36b0f4af11731132877a35594769a5c6d0aef07d156a444340010000010000003000000000000000"
            + "700100000100000058000000f8010000000000000000000038000000000000000000000000000000"
            + "30000000000000000000000000000000380000000000000000000000000000002800000000000000"
            + "00000000000000002000000000000000000000000000000020000000000000000000000000000000"
            + "28000000000000000000000000000000280000000000000000000000000000004000000000000000"
            + "00000000000000003000000000000000000000000000000020000000000000000000000000000000"
            + "20000000000000000000000000000000380000000000000000000000000000002000000000000000"
            + "14a03bb36a0c2102180000001700000000006040000040410702010001000001210000002a000000"
            + "09000000996633ffc7a00f5d95d06835000000001800000010001900001000000303040200004841"
            + "9a9919c000001c4100000041000060400000803e0e0000000000e03f07000000f0debc9a78563412"
            + "4d000000eeffc0000500000000000000656e646572696f3a6461726b5f737465656c5f706c617465"
            + "6c61736572696f3a6c617365725f636f6e6e6563746f72004d534832010000000100000001000000"
            + "0000000002000000000000000100000014001400f8ff2c002c00faffe4a76d7c";

    // Golden MTLV registry_remap.msav blob emitted by save.WorldIdMap17.encode.
    private static final String GOLDEN_REMAP17_HEX =
            "4d544c560100010001000bc8000000010003b0000000020003ff0f0000030003b400000004000b23"
            + "00000001000a15000000656e646572696f3a616c6c6f795f736d656c746572020003b00000000400"
            + "0b2400000001000a120000006c61736572696f3a6c617365725f6e6f6465020003b1000000030008"
            + "0104000b2900000001000a1b0000006d656b616e69736d3a656e726963686d656e745f6368616d62"
            + "6572020003b200000004000b2700000001000a19000000726566696e656473746f726167653a636f"
            + "6e74726f6c6c6572020003b300000002000b5e00000001000300100000020003ff7c000003000302"
            + "10000004000b1c00000001000a0e000000656e646572696f3a7772656e6368020003001000000400"
            + "0b1f00000001000a110000006c61736572696f3a636172645f6974656d0200030110000003000b47"
            + "00000001000302000000020003ffff00000300030300000004000b2b00000001000a1d000000656e"
            + "646572696f3a6e75747269656e745f64697374696c6c6174696f6e0200030200000004000b3f0000"
            + "00010003c8000000020003ffff0000030003c900000004000b2300000001000a15000000656e6465"
            + "72696f3a656e6465726d616e5f68656164020003c800000005000b3c000000010003280000000200"
            + "037f0000000300032900000004000b2000000001000a120000006d6172726f773a636166c3a95f67"
            + "726f7665020003280000006becdbf4";

    // Golden 40-byte PortSlotDesc emitted by world_mirror.encode_port_slot_le.
    private static final String GOLDEN_PORTSLOT_HEX =
            "1b00010303000000efbeaddebebafeca40e201000000000040420f0000000000efcdab0063000000";

    private ProxyHelpersTest() {
    }

    public static void main(String[] args) throws Exception {
        SuiteLog.holdBackHostMessages();
        testMsh2GoldenAndLookup();
        testMsh2Rotations36();
        testMsh2TamperAndValidation();
        testMsh2FromMcnt();
        testPortMirrorContainer();
        testPortMirrorSyncSlotPreservesDirty();
        testPortMirrorConservesItemsUnderRandomTransfers();
        testPortMirrorBoundsAndSlotEquality();
        testWorldIdMap17GoldenAndReconcile();
        testWorldIdMap17TlvValidationAndBindings();
        testWorldIdMap17RejectsTruncatedFieldsAndMalformedNames();
        testWorldIdMap17FileNeverLosesIds();
        testWorldIdMap17SkipsReservedRangesAndSyncs1000Blocks();
        testItemDef88GoldenAndAll88Bytes();
        testAuditPortFallbackAndWorldIdMapCap();
        System.out.println("[ProxyHelpersTest] PASS (" + passed + " checks)");
    }

    private static void testMsh2GoldenAndLookup() {
        Msh2ShapeReader empty = Msh2ShapeReader.empty();
        check(empty.entryCount() == 0, "empty entryCount == 0");
        check(empty.boxCount() == 0, "empty boxCount == 0");
        check(empty.lookup(0, 0, Msh2ShapeReader.OUTLINE) == null, "empty lookup == null");

        byte[] raw = hex(GOLDEN_MSH2_HEX);
        check(Msh2ShapeReader.verify(raw), "golden MSH2 verifies");
        Msh2ShapeReader reader = Msh2ShapeReader.parse(raw);
        check(reader.entryCount() == 10, "golden MSH2 entryCount == 10");
        check(reader.boxCount() == 21, "golden MSH2 boxCount == 21");

        // Defensive copy: mutating caller buffer after parse must not affect reader.
        raw[0] ^= 0x55;
        raw[raw.length - 1] = (byte) (raw[raw.length - 1] ^ 0xAA);

        QuarterBox baseA = QuarterBox.of(20, 20, -8, 44, 44, -6);
        QuarterBox baseB = QuarterBox.of(21, 21, -6, 43, 43, 0);
        QuarterBox baseC = QuarterBox.of(26, 26, 4, 38, 38, 5);
        for (int dir = 0; dir < Msh2ShapeReader.FACE_COUNT; dir++) {
            QuarterBox[] qbs = reader.lookupQuarterBoxes(7, dir, Msh2ShapeReader.OUTLINE);
            check(qbs != null && qbs.length == 3, "block 7 facing " + dir + " has 3 boxes");
            check(qbs[0].equals(Msh2ShapeReader.rotateFacing(baseA, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 0 facing " + dir);
            check(qbs[1].equals(Msh2ShapeReader.rotateFacing(baseB, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 1 facing " + dir);
            check(qbs[2].equals(Msh2ShapeReader.rotateFacing(baseC, Msh2ShapeReader.FACE_NORTH, dir)),
                    "block 7 box 2 facing " + dir);

            double[][] dbl = reader.lookupOutline(7, dir);
            check(dbl != null && dbl.length == 3, "block 7 double lookup facing " + dir);
            check(Arrays.equals(dbl[0], qbs[0].toBlockBox()), "block 7 double box 0 exact");
            check(Arrays.equals(dbl[1], qbs[1].toBlockBox()), "block 7 double box 1 exact");
            check(Arrays.equals(dbl[2], qbs[2].toBlockBox()), "block 7 double box 2 exact");
        }

        // Extended [-32, 96] -> [-0.5, 1.5] conversion and STATE_DEFAULT fallback.
        double[][] blk0St0 = reader.lookup(0, 0, Msh2ShapeReader.OUTLINE);
        double[][] blk0St42 = reader.lookup(0, 42, Msh2ShapeReader.OUTLINE);
        double[][] blk0Def = reader.lookup(0, Msh2ShapeReader.STATE_DEFAULT, Msh2ShapeReader.OUTLINE);
        double[] expectedBlk0 = { -0.5, 0.0, -4.0 / 64.0, 1.5, 65.0 / 64.0, 68.0 / 64.0 };
        check(blk0St0 != null && blk0St0.length == 1, "block 0 default fallback hits");
        check(Arrays.equals(blk0St0[0], expectedBlk0), "block 0 block-space [-0.5, 1.5] exact");
        check(blk0St0 == blk0St42 && blk0St0 == blk0Def, "fallback states share cached double[][]");

        // Zero cross-channel fallback.
        check(reader.lookup(0, 0, Msh2ShapeReader.COLLISION) == null, "no OUTLINE->COLLISION fallback");
        check(reader.lookup(0, 0, Msh2ShapeReader.RAYCAST) == null, "no OUTLINE->RAYCAST fallback");
        check(reader.lookup(7, 0, Msh2ShapeReader.COLLISION) == null, "block 7 state 0 COLLISION absent");
        check(!reader.hasShape(7, 0, Msh2ShapeReader.COLLISION), "hasShape false when absent");
        double[][] blk7Ray = reader.lookup(7, 0, Msh2ShapeReader.RAYCAST);
        check(blk7Ray != null && blk7Ray.length == 1, "block 7 RAYCAST hits STATE_DEFAULT");
        check(Arrays.equals(blk7Ray[0], new double[] { 0.25, 0.25, 0.25, 0.75, 0.75, 0.75 }),
                "block 7 RAYCAST box exact");

        // Explicit empty 0-box shape vs absent.
        double[][] blk7Col3 = reader.lookup(7, 3, Msh2ShapeReader.COLLISION);
        check(blk7Col3 != null && blk7Col3.length == 0, "explicit empty shape is non-null len 0");
        check(reader.hasShape(7, 3, Msh2ShapeReader.COLLISION), "hasShape true for explicit empty");
        check(reader.lookup(7, 4, Msh2ShapeReader.COLLISION) == null, "absent sibling state is null");

        // High unsigned block index 0x80000001.
        int hiBlk = 0x80000001;
        double[][] hiShape = reader.lookup(hiBlk, 63, Msh2ShapeReader.COLLISION);
        check(hiShape != null && hiShape.length == 1, "unsigned high block_idx lookup hits");
        check(Arrays.equals(hiShape[0], new double[] { 0.125, 0.0, 0.125, 0.875, 0.5, 0.875 }),
                "fromPixels high block_idx exact");
        check(reader.lookup(hiBlk, 62, Msh2ShapeReader.COLLISION) == null, "high block_idx no default");

        // Out-of-range channel / stateKey.
        check(reader.lookup(0, 0, -1) == null, "negative channel null");
        check(reader.lookup(0, 0, 3) == null, "channel 3 null");
        check(reader.lookup(0, -1, 0) == null, "negative stateKey null");
        check(reader.lookup(0, 0x10000, 0) == null, "stateKey > 0xFFFF null");

        // Cache identity, copy isolation, and clearCache.
        double[][] first = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        double[][] second = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        check(first == second, "repeated lookup returns cached reference");
        check(reader.cacheSize() > 0, "cacheSize populated");
        double[][] copy = reader.lookupCopy(7, 2, Msh2ShapeReader.OUTLINE);
        check(copy != first && copy[0] != first[0], "lookupCopy returns fresh deep copy");
        copy[0][0] = 999.0;
        check(first[0][0] != 999.0, "mutating copy does not mutate cache");
        reader.clearCache();
        check(reader.cacheSize() == 0, "clearCache resets size");
        double[][] third = reader.lookup(7, 2, Msh2ShapeReader.OUTLINE);
        check(third != first && Arrays.equals(third[0], first[0]), "re-decoded after clearCache");
    }

    private static void testMsh2Rotations36() {
        byte[] rotBytes = hex(GOLDEN_ROT36_HEX);
        check(rotBytes.length == 36 * 12, "ROT36 length is 432 bytes");
        QuarterBox asym = QuarterBox.of(-12, 7, 19, 29, 51, 83);
        double[] asymDbl = asym.toBlockBox();
        int off = 0;
        for (int ff = 0; ff < 6; ff++) {
            for (int tf = 0; tf < 6; tf++) {
                QuarterBox want = new QuarterBox(
                        le16s(rotBytes, off), le16s(rotBytes, off + 2), le16s(rotBytes, off + 4),
                        le16s(rotBytes, off + 6), le16s(rotBytes, off + 8), le16s(rotBytes, off + 10));
                off += 12;
                QuarterBox got = Msh2ShapeReader.rotateFacing(asym, ff, tf);
                check(got.equals(want), "QuarterBox rotate " + ff + " -> " + tf);
                double[] gotDbl = Msh2ShapeReader.rotateFacing(asymDbl, ff, tf);
                check(Arrays.equals(gotDbl, want.toBlockBox()), "double[] rotate " + ff + " -> " + tf);
            }
        }
        // Invalid faces and inverted input normalize cleanly.
        QuarterBox inverted = QuarterBox.of(40, 50, 60, 10, 20, 30);
        QuarterBox norm = QuarterBox.of(10, 20, 30, 40, 50, 60);
        check(Msh2ShapeReader.rotateFacing(inverted, 2, 2).equals(norm), "same-face normalizes");
        check(Msh2ShapeReader.rotateFacing(inverted, 6, 2).equals(norm), "invalid fromFace normalizes");
        check(Msh2ShapeReader.rotateFacing(inverted, 2, -1).equals(norm), "invalid toFace normalizes");

        // Short.MIN_VALUE saturation matches mm2_flip_q (64 - (-32768) clamps to 32767).
        QuarterBox extreme = QuarterBox.of(Short.MIN_VALUE, 0, 0, 0, 64, 64);
        QuarterBox rotSouth = Msh2ShapeReader.rotateFacing(extreme, Msh2ShapeReader.FACE_NORTH,
                Msh2ShapeReader.FACE_SOUTH);
        check(rotSouth.minX == 64 && rotSouth.maxX == Short.MAX_VALUE, "flipQ saturates Short.MIN_VALUE");
    }

    private static void testMsh2TamperAndValidation() {
        byte[] golden = hex(GOLDEN_MSH2_HEX);
        // Flip every single byte and verify rejection.
        for (int i = 0; i < golden.length; i++) {
            byte[] bad = golden.clone();
            bad[i] ^= 0x01;
            check(!Msh2ShapeReader.verify(bad), "MSH2 tamper byte " + i + " rejected by verify");
            check(Msh2ShapeReader.tryParse(bad) == null, "MSH2 tamper byte " + i + " rejected by tryParse");
        }
        expectIllegalArg(new Runnable() {
            @Override public void run() {
                byte[] bad = hex(GOLDEN_MSH2_HEX);
                bad[bad.length - 1] = (byte) (bad[bad.length - 1] ^ 0x80);
                Msh2ShapeReader.parse(bad);
            }
        }, "parse throws on CRC mismatch");

        // Truncated and trailing byte.
        check(!Msh2ShapeReader.verify(Arrays.copyOf(golden, golden.length - 1)), "truncated rejected");
        check(!Msh2ShapeReader.verify(Arrays.copyOf(golden, golden.length + 1)), "trailing byte rejected");

        // Re-signed structural violations.
        byte[] badMagic = golden.clone();
        badMagic[0] = 'X';
        resignCrc(badMagic);
        check(!Msh2ShapeReader.verify(badMagic), "bad magic rejected");

        byte[] badVer = golden.clone();
        badVer[4] = 2;
        resignCrc(badVer);
        check(!Msh2ShapeReader.verify(badVer), "bad version rejected");

        byte[] badFlags = golden.clone();
        badFlags[6] = 1;
        resignCrc(badFlags);
        check(!Msh2ShapeReader.verify(badFlags), "non-zero flags rejected");

        byte[] badCh = golden.clone();
        badCh[16 + 6] = 3;
        resignCrc(badCh);
        check(!Msh2ShapeReader.verify(badCh), "invalid channel rejected");

        byte[] badRes = golden.clone();
        badRes[16 + 7] = 1;
        resignCrc(badRes);
        check(!Msh2ShapeReader.verify(badRes), "non-zero index reserved byte rejected");

        // Unsorted index: swap entry 0 and entry 1.
        byte[] unsorted = golden.clone();
        for (int k = 0; k < 16; k++) {
            byte tmp = unsorted[16 + k];
            unsorted[16 + k] = unsorted[32 + k];
            unsorted[32 + k] = tmp;
        }
        resignCrc(unsorted);
        check(!Msh2ShapeReader.verify(unsorted), "unsorted index rejected");

        // Out-of-bounds box span.
        byte[] badSpan = golden.clone();
        putU32Le(badSpan, 16 + 8, 21);
        putU32Le(badSpan, 16 + 12, 1);
        resignCrc(badSpan);
        check(!Msh2ShapeReader.verify(badSpan), "OOB box span rejected");

        // Inverted QuarterBox (minX > maxX).
        byte[] invBox = golden.clone();
        int poolOff = 16 + 10 * 16;
        putU16Le(invBox, poolOff, 96);
        putU16Le(invBox, poolOff + 6, -32);
        resignCrc(invBox);
        check(!Msh2ShapeReader.verify(invBox), "inverted QuarterBox rejected");

        // Empty span past end of box pool (first_box > box_count, count == 0) rejected.
        byte[] badEmptySpan = golden.clone();
        putU32Le(badEmptySpan, 16 + 8, 22);
        putU32Le(badEmptySpan, 16 + 12, 0);
        resignCrc(badEmptySpan);
        check(!Msh2ShapeReader.verify(badEmptySpan), "empty span past box_count rejected");

        // Concurrent lookup + clearCache must never throw NPE or return null for an existing entry.
        final Msh2ShapeReader shared = Msh2ShapeReader.parse(golden);
        final java.util.concurrent.atomic.AtomicReference<Throwable> boom =
                new java.util.concurrent.atomic.AtomicReference<Throwable>();
        final java.util.concurrent.atomic.AtomicBoolean running =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread[] workers = new Thread[4];
        for (int t = 0; t < workers.length; t++) {
            final boolean isClearer = (t == 0);
            workers[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        for (int i = 0; i < 4000 && running.get(); i++) {
                            if (isClearer) {
                                shared.clearCache();
                            } else {
                                double[][] boxes = shared.lookup(7, i % 6, Msh2ShapeReader.OUTLINE);
                                if (boxes == null || boxes.length != 3) {
                                    throw new AssertionError("unexpected null/short lookup during clearCache race");
                                }
                            }
                        }
                    } catch (Throwable ex) {
                        boom.compareAndSet(null, ex);
                        running.set(false);
                    }
                }
            });
            workers[t].start();
        }
        for (int t = 0; t < workers.length; t++) {
            try {
                workers[t].join();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ie);
            }
        }
        check(boom.get() == null, "concurrent Msh2ShapeReader lookup/clearCache threw: " + boom.get());
    }

    private static void testMsh2FromMcnt() {
        byte[] mcnt = hex(GOLDEN_MCNT_HEX);
        Msh2ShapeReader embedded = Msh2ShapeReader.parseFromMcnt(mcnt);
        check(embedded != null, "parseFromMcnt extracts embedded MSH2");
        double[][] boxes = embedded.lookupOutline(0, 2);
        check(boxes != null && boxes.length == 1, "embedded MSH2 block 0 state 2 found");
        check(Arrays.equals(boxes[0],
                new double[] { 20.0 / 64.0, 20.0 / 64.0, -8.0 / 64.0, 44.0 / 64.0, 44.0 / 64.0, -6.0 / 64.0 }),
                "embedded MSH2 coordinates exact");

        final byte[] noFlag = mcnt.clone();
        putU32Le(noFlag, 8, le32(noFlag, 8) & ~Msh2ShapeReader.MCNT_FLAG_BLOCK_SHAPES_V2);
        check(Msh2ShapeReader.parseFromMcnt(noFlag) == null, "parseFromMcnt returns null when flag clear");

        // Unaligned MSH2 offset rejected.
        final byte[] unaligned = mcnt.clone();
        putU32Le(unaligned, 64 + 16 + 12, le32(unaligned, 64 + 16 + 12) + 1);
        expectIllegalArg(new Runnable() {
            @Override public void run() { Msh2ShapeReader.parseFromMcnt(unaligned); }
        }, "unaligned embedded MSH2 offset rejected");

        // Table cnt * stride signed-long overflow rejected.
        final byte[] overflow = mcnt.clone();
        int tbl2 = 64 + 2 * 16;
        putU32Le(overflow, tbl2, 320);
        putU32Le(overflow, tbl2 + 4, 0xFFFFFFFF);
        putU32Le(overflow, tbl2 + 8, 0xFFFFFFFF);
        expectIllegalArg(new Runnable() {
            @Override public void run() { Msh2ShapeReader.parseFromMcnt(overflow); }
        }, "cnt * stride overflow rejected");
    }

    private static void testPortMirrorContainer() {
        // Exact 40-byte LE parity with world_mirror.encode_port_slot_le.
        byte[] goldenSlotBytes = hex(GOLDEN_PORTSLOT_HEX);
        Slot decoded = Slot.decodeLe(goldenSlotBytes, 0);
        check(decoded.slotIndex == 27, "slotIndex == 27");
        check(decoded.kind == PortMirrorContainer.PORT_KIND_FLUID, "kind == FLUID");
        check(decoded.access == PortMirrorContainer.PORT_DIR_BOTH, "access == BOTH");
        check(decoded.flags == (PortMirrorContainer.PORT_SLOT_FILTERED | PortMirrorContainer.PORT_SLOT_LOCKED),
                "flags == FILTERED|LOCKED");
        check(decoded.resourceHash == 0xCAFEBABEDEADBEEFL, "resourceHash exact");
        check(decoded.amount == 123456L, "amount == 123456");
        check(decoded.capacity == 1000000L, "capacity == 1000000");
        check(decoded.metaId == 0x00ABCDEF, "metaId exact");
        check(decoded.generation == 99, "generation == 99");
        byte[] reencoded = new byte[40];
        check(decoded.encodeLe(reencoded, 0), "encodeLe succeeds");
        check(Arrays.equals(reencoded, goldenSlotBytes), "encodeLe matches Blood byte-for-byte");
        check(!decoded.encodeLe(new byte[39], 0), "encodeLe rejects short buffer");
        check(Slot.decodeLeOrEmpty(new byte[10], 0).equals(Slot.EMPTY), "decodeLeOrEmpty short buffer");

        // Negative amount/capacity clamped to 0.
        Slot clamped = new Slot(0, 0, 0, 0, 1L, -5L, -10L, 0, 0);
        check(clamped.amount == 0L && clamped.capacity == 0L, "negative amount/capacity clamped");

        Store store = new Store();
        final int[] listenerEvents = { 0 };
        store.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerEvents[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerEvents[0] += 100;
            }
        });

        Slot[] upSlots = {
            Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0),
            Slot.item(1, PortMirrorContainer.PORT_DIR_INSERT, 0xABCDL, 64L, 64L, 10)
        };
        Slot[] downSlots = {
            Slot.item(2, PortMirrorContainer.PORT_DIR_EXTRACT, 0xBEEFL, 12L, 64L, 55)
        };
        PortMirrorContainer up = store.setPort(0, 10, 64, -5, PortMirrorContainer.FACE_UP, 1, upSlots);
        PortMirrorContainer down = store.setPort(0, 10, 64, -5, PortMirrorContainer.FACE_DOWN, 1, downSlots);
        check(up != null && down != null, "store created UP and DOWN ports");
        check(store.portCount() == 2, "store portCount == 2");
        check(store.getPort(0, 10, 64, -5, PortMirrorContainer.FACE_NORTH) == null, "NORTH absent");
        check(store.setPort(0, 0, 0, 0, 6, 1, upSlots) == null, "invalid side 6 rejected");
        check(up.getContainerSize() == 2, "UP size == 2");
        check(Arrays.equals(up.getSlotsForFace(PortMirrorContainer.FACE_UP), new int[] { 0, 1 }),
                "getSlotsForFace UP");
        check(up.getSlotsForFace(PortMirrorContainer.FACE_DOWN).length == 0, "getSlotsForFace wrong face");

        // Insert / extract checks matching world_mirror/tests.blood.
        check(up.canPlaceItemThroughFace(0, 0x1234L, 0, PortMirrorContainer.FACE_UP), "insert item empty");
        check(!up.canPlaceItemThroughFace(0, PortMirrorContainer.PORT_KIND_FLUID, 0x1234L, 0,
                PortMirrorContainer.FACE_UP), "reject fluid in item slot");
        check(!up.canPlaceItemThroughFace(0, 0x1234L, 0, PortMirrorContainer.FACE_DOWN), "reject wrong face");
        check(!up.canPlaceItemThroughFace(1, 0xABCDL, 10, PortMirrorContainer.FACE_UP), "reject full slot");
        check(!up.canPlaceItemThroughFace(0, 0L, 0, PortMirrorContainer.FACE_UP), "reject hash 0");
        check(!up.canTakeItemThroughFace(1, PortMirrorContainer.FACE_UP), "reject extract insert-only");
        check(down.canTakeItemThroughFace(0, PortMirrorContainer.FACE_DOWN), "allow extract DOWN");
        check(down.canTakeItemThroughFace(0, 0xBEEFL, 55, PortMirrorContainer.FACE_DOWN), "allow matching extract");
        check(!down.canTakeItemThroughFace(0, 0xBEEFL, 54, PortMirrorContainer.FACE_DOWN), "reject wrong meta extract");
        check(!down.canPlaceItemThroughFace(0, 0xBEEFL, 55, PortMirrorContainer.FACE_DOWN), "reject insert extract-only");

        // Comparator levels on UP.
        check(up.getComparatorLevel() == 8, "1 full + 1 empty -> comparator 8");
        check(up.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0xABCDL, 64L, 64L, 10)), "fill slot 0");
        check(up.getComparatorLevel() == 15, "2 full -> comparator 15");
        check(up.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0)), "clear slot 0");
        check(up.setSlot(1, Slot.item(1, PortMirrorContainer.PORT_DIR_INSERT, 0L, 0L, 64L, 0)), "clear slot 1");
        check(up.getComparatorLevel() == 0, "2 empty -> comparator 0");
        check(up.insertItemThroughFace(0, 0xABCDL, 10, 1L, PortMirrorContainer.FACE_UP) == 1L, "insert 1 item");
        check(up.getComparatorLevel() == 1, "1 item -> comparator 1");
        check(!up.canPlaceItemThroughFace(0, 0xABCDL, 11, PortMirrorContainer.FACE_UP), "reject mismatched meta");
        check(up.insertItemThroughFace(0, 0xABCDL, 10, 100L, PortMirrorContainer.FACE_UP) == 63L, "caps at capacity");
        check(listenerEvents[0] == 5, "5 host mutations notified listener");

        // Filtered and locked slots + un-sided FACE_NONE.
        Slot filtered = new Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_FILTERED, 0xF101L, 0L, 16L, 4, 0);
        Slot locked = new Slot(1, PortMirrorContainer.PORT_KIND_ENERGY, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_LOCKED, 0xE001L, 50L, 1000L, 0, 0);
        PortMirrorContainer unsided = store.setPort(0, 1, 2, 3, PortMirrorContainer.FACE_NONE, 2,
                new Slot[] { filtered, locked });
        check(store.getOrFallbackPort(0, 1, 2, 3, PortMirrorContainer.FACE_EAST) == unsided,
                "getOrFallbackPort hits FACE_NONE");
        check(!unsided.canPlaceItemThroughFace(0, 0xF102L, 4, PortMirrorContainer.FACE_EAST), "filter blocks mismatch");
        check(unsided.insertItemThroughFace(0, 0xF101L, 4, 5L, PortMirrorContainer.FACE_EAST) == 5L,
                "filter allows match");
        check(unsided.extractThroughFace(0, 10L, PortMirrorContainer.FACE_WEST) == 5L, "extract filtered to 0");
        Slot afterEmpty = unsided.getSlot(0);
        check(afterEmpty.amount == 0L && afterEmpty.resourceHash == 0xF101L && afterEmpty.metaId == 4,
                "filtered slot preserves filter on empty");
        check(!unsided.canPlaceItemThroughFace(1, PortMirrorContainer.PORT_KIND_ENERGY, 0xE001L, 0,
                PortMirrorContainer.FACE_NORTH), "locked rejects insert");
        check(!unsided.canTakeItemThroughFace(1, PortMirrorContainer.FACE_NORTH), "locked rejects extract");

        // Unfiltered extract to 0 clears resourceHash and metaId.
        check(down.extractThroughFace(0, 20L, PortMirrorContainer.FACE_DOWN) == 12L, "extract down");
        check(down.getSlot(0).resourceHash == 0L && down.getSlot(0).metaId == 0,
                "unfiltered slot clears hash/meta on empty");

        // syncFromLe does not trigger ChangeListener; writeToLe round-trips.
        int beforeSync = listenerEvents[0];
        byte[] bulk = new byte[80];
        check(unsided.writeToLe(bulk, 0) == 2, "writeToLe writes 2 slots");
        PortMirrorContainer mirror = new PortMirrorContainer(0, 9, 9, 9, PortMirrorContainer.FACE_UP, 0, 0);
        mirror.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerEvents[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerEvents[0]++;
            }
        });
        check(mirror.syncFromLe(bulk, 0, 2, 77, false), "syncFromLe succeeds");
        check(listenerEvents[0] == beforeSync, "syncFromLe does not fire listener");
        check(!mirror.isDirty() && mirror.getOwnerId() == 77, "syncFromLe clears dirty & sets owner");
        check(mirror.getSlot(0).equals(unsided.getSlot(0)), "syncFromLe slot 0 exact");
        check(mirror.getKindMask() == (PortMirrorContainer.PORT_MASK_ITEM | PortMirrorContainer.PORT_MASK_ENERGY),
                "kindMask tracks ITEM|ENERGY");

        // Exhaustive 0..=15 comparator sweep on a single 14-capacity slot.
        PortMirrorContainer sweep = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, 1);
        for (int amt = 0; amt <= 14; amt++) {
            sweep.setSlot(0, Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 1L, amt, 14L, 0));
            int expected = amt == 0 ? 0 : amt + 1;
            check(sweep.getComparatorLevel() == expected, "comparator sweep amt=" + amt + " -> " + expected);
        }

        // Cleanup operations.
        check(store.removePortsAtBlock(0, 10, 64, -5) == 2, "removePortsAtBlock removes 2");
        store.setPort(-1, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, null);
        check(store.clearDimension(0) == 1, "clearDimension removes overworld only");
        check(store.portCount() == 1, "nether port remains");
        store.clearAll();
        check(store.portCount() == 0, "clearAll empties store");
    }

    private static void testPortMirrorSyncSlotPreservesDirty() {
        PortMirrorContainer port = new PortMirrorContainer(
                0, 1, 2, 3, PortMirrorContainer.FACE_UP, 10, 2);
        final int[] listenerCalls = new int[1];
        port.setChangeListener(new ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer c, int idx, Slot s) {
                listenerCalls[0]++;
            }
            @Override public void onPortReplaced(PortMirrorContainer c) {
                listenerCalls[0]++;
            }
        });
        port.clearDirty();
        check(!port.isDirty(), "two-slot port starts clean after clearDirty");

        // Edit slot 0 locally; single-slot import of slot 1 must preserve the dirty bit.
        Slot local0 = Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x1111L, 5L, 64L, 0);
        check(port.setSlot(0, local0), "local edit on slot 0 succeeds");
        check(port.isDirty(), "local edit marks port dirty");
        int callsAfterLocal = listenerCalls[0];

        Slot remote1 = Slot.item(1, PortMirrorContainer.PORT_DIR_BOTH, 0x2222L, 12L, 64L, 0);
        byte[] slot1Buf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        check(remote1.encodeLe(slot1Buf, 0), "encode remote slot 1");
        check(port.syncSlotFromLe(1, slot1Buf, 0), "syncSlotFromLe slot 1 succeeds");
        check(port.isDirty(), "syncSlotFromLe on slot 1 preserves dirty bit for pending slot 0 edit");
        check(listenerCalls[0] == callsAfterLocal, "syncSlotFromLe does not fire ChangeListener");
        check(port.getSlot(0).resourceHash == 0x1111L && port.getSlot(0).amount == 5L,
                "slot 0 local edit remains intact");
        check(port.getSlot(1).resourceHash == 0x2222L && port.getSlot(1).amount == 12L,
                "slot 1 updated from LE bytes");

        // Single-slot import of slot 0 itself also preserves dirty until explicit clear or full sync.
        Slot remote0 = Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x3333L, 8L, 64L, 0);
        byte[] slot0Buf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES];
        check(remote0.encodeLe(slot0Buf, 0), "encode remote slot 0");
        check(port.syncSlotFromLe(0, slot0Buf, 0), "syncSlotFromLe slot 0 succeeds");
        check(port.isDirty(), "syncSlotFromLe on slot 0 preserves dirty bit");

        // Invalid syncSlotFromLe calls reject without altering dirty state.
        check(!port.syncSlotFromLe(2, slot0Buf, 0), "out-of-range syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(-1, slot0Buf, 0), "negative-index syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(0, null, 0), "null-buffer syncSlotFromLe rejected");
        check(!port.syncSlotFromLe(0, new byte[8], 0), "short-buffer syncSlotFromLe rejected");
        check(port.isDirty(), "rejected syncSlotFromLe preserves dirty bit");

        // Explicit clearDirty clears it; subsequent syncSlotFromLe on a clean port stays clean.
        port.clearDirty();
        check(!port.isDirty(), "clearDirty clears dirty bit");
        check(port.syncSlotFromLe(1, slot1Buf, 0), "syncSlotFromLe on clean port succeeds");
        check(!port.isDirty(), "syncSlotFromLe does not spuriously mark clean port dirty");

        // Full syncFromLe clears dirty when markDirty == false and sets it when markDirty == true.
        check(port.setSlot(0, local0), "re-dirty port via slot 0");
        check(port.isDirty(), "port dirty before full syncFromLe");
        byte[] fullBuf = new byte[PortMirrorContainer.PORT_SLOT_LE_BYTES * 2];
        check(remote0.encodeLe(fullBuf, 0) && remote1.encodeLe(fullBuf, PortMirrorContainer.PORT_SLOT_LE_BYTES),
                "encode full two-slot buffer");
        check(port.syncFromLe(fullBuf, 0, 2, 42, false), "full syncFromLe markDirty=false succeeds");
        check(!port.isDirty() && port.getOwnerId() == 42, "full syncFromLe clears dirty bit");
        check(port.syncFromLe(fullBuf, 0, 2, 42, true), "full syncFromLe markDirty=true succeeds");
        check(port.isDirty(), "full syncFromLe sets dirty bit when requested");
    }

    // Items must never appear or vanish: what a transfer reports is exactly what the slot gained or lost.
    private static void testPortMirrorConservesItemsUnderRandomTransfers() {
        final int insert = PortMirrorContainer.PORT_DIR_INSERT;
        final int extract = PortMirrorContainer.PORT_DIR_EXTRACT;
        final int both = PortMirrorContainer.PORT_DIR_BOTH;
        final int insertOnlySlot = 2;
        final int extractOnlySlot = 3;
        final int filteredSlot = 4;
        final int lockedSlot = 5;
        Slot[] slots = {
            Slot.item(0, both, 0L, 0L, 64L, 0),
            Slot.item(1, both, 0xA1L, 3L, 16L, 1),
            Slot.item(insertOnlySlot, insert, 0xA1L, 5L, 64L, 1),
            Slot.item(extractOnlySlot, extract, 0xA2L, 40L, 64L, 2),
            new Slot(filteredSlot, PortMirrorContainer.PORT_KIND_ITEM, both,
                    PortMirrorContainer.PORT_SLOT_FILTERED, 0xA1L, 0L, 32L, 1, 0),
            new Slot(lockedSlot, PortMirrorContainer.PORT_KIND_ITEM, both,
                    PortMirrorContainer.PORT_SLOT_LOCKED, 0xA2L, 9L, 64L, 2, 0),
        };
        PortMirrorContainer port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, slots);
        Random random = new Random(7L);
        int[] inserts = new int[slots.length];
        int[] extracts = new int[slots.length];
        for (int step = 0; step < 20_000; step++) {
            int idx = random.nextInt(slots.length);
            int face = random.nextInt(8) == 0 ? PortMirrorContainer.FACE_DOWN : PortMirrorContainer.FACE_UP;
            long amount = random.nextInt(40) - 2L;
            boolean inserting = random.nextBoolean();
            int metaId = 1 + random.nextInt(2);
            long resource = 0xA1L + random.nextInt(2);
            Slot[] before = port.copySlots();
            long moved = inserting
                    ? port.insertItemThroughFace(idx, resource, metaId, amount, face)
                    : port.extractThroughFace(idx, amount, face);
            Slot was = before[idx];
            Slot now = port.getSlot(idx);
            String at = "transfer " + step + " in slot " + idx + ", " + was + " to " + now;
            if (now.amount - was.amount != (inserting ? moved : -moved)
                    || moved < 0L || moved > Math.max(0L, amount) || now.amount < 0L || now.amount > now.capacity) {
                check(false, at + ": reported " + moved);
            }
            if (moved > 0L) {
                boolean open = face == PortMirrorContainer.FACE_UP && idx != lockedSlot
                        && idx != (inserting ? extractOnlySlot : insertOnlySlot);
                check(open, at + ": moved through a closed face or slot");
                boolean sameItem = was.resourceHash == resource && was.metaId == metaId;
                check(!inserting || sameItem || was.amount == 0L && idx != filteredSlot, at + ": two items merged");
                check(!inserting || now.resourceHash == resource && now.metaId == metaId, at + ": item changed");
                (inserting ? inserts : extracts)[idx]++;
            }
            for (int i = 0; i < before.length; i++) {
                if (i != idx && !before[i].equals(port.getSlot(i))) {
                    check(false, at + ": slot " + i + " changed too");
                }
            }
        }
        for (int idx : new int[] { 0, 1, filteredSlot }) {
            check(inserts[idx] > 100 && extracts[idx] > 100, "the random run uses slot " + idx + " both ways");
        }
    }

    private static void testPortMirrorBoundsAndSlotEquality() {
        Slot[] slots = {
            new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 7, 9),
            new Slot(2, 0, 3, 0, 0xAL, 5L, 64L, 7, 9), new Slot(1, 1, 3, 0, 0xAL, 5L, 64L, 7, 9),
            new Slot(1, 0, 1, 0, 0xAL, 5L, 64L, 7, 9), new Slot(1, 0, 3, 1, 0xAL, 5L, 64L, 7, 9),
            new Slot(1, 0, 3, 0, 0xBL, 5L, 64L, 7, 9), new Slot(1, 0, 3, 0, 0xAL, 6L, 64L, 7, 9),
            new Slot(1, 0, 3, 0, 0xAL, 5L, 65L, 7, 9), new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 8, 9),
            new Slot(1, 0, 3, 0, 0xAL, 5L, 64L, 7, 8),
        };
        for (int i = 0; i < slots.length; i++) {
            for (int j = 0; j < slots.length; j++) {
                check(slots[i].equals(slots[j]) == (i == j), "slot " + i + " equals slot " + j);
            }
        }

        PortMirrorContainer port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1,
                new Slot[] { slots[0], slots[1] });
        check(port.getSlot(-1) == null && port.getSlot(2) == null, "getSlot outside the port is null");
        for (int idx : new int[] { -1, 2 }) {
            check(!port.canTakeItemThroughFace(idx, PortMirrorContainer.FACE_UP), "no take from slot " + idx);
            check(!port.canPlaceItemThroughFace(idx, 0xAL, 7, PortMirrorContainer.FACE_UP), "no place in " + idx);
            check(port.insertItemThroughFace(idx, 0xAL, 7, 1L, PortMirrorContainer.FACE_UP) == 0L, "insert " + idx);
            check(port.extractThroughFace(idx, 1L, PortMirrorContainer.FACE_UP) == 0L, "extract " + idx);
        }

        int twoSlots = 2 * PortMirrorContainer.PORT_SLOT_LE_BYTES;
        check(port.writeToLe(new byte[twoSlots + 3], 3) == 2, "writeToLe fits exactly behind an offset");
        check(port.writeToLe(new byte[twoSlots + 2], 3) == -1, "writeToLe one byte short");
        check(port.syncFromLe(new byte[twoSlots + 3], 3, 2, 1, false), "syncFromLe fits exactly behind an offset");
        check(!port.syncFromLe(new byte[twoSlots + 2], 3, 2, 1, false), "syncFromLe one byte short");
        check(!port.syncSlotFromLe(0, new byte[twoSlots], -1), "syncSlotFromLe negative offset");
        check(!port.syncSlotFromLe(0, new byte[twoSlots], twoSlots - 39), "syncSlotFromLe one byte short");

        // Vanilla redstone: floor(fill * 14) + 1, so half a stack in one slot reads 8.
        port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1,
                new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0xAL, 32L, 64L, 0) });
        check(port.getComparatorLevel() == 8, "half full slot reads 8, got " + port.getComparatorLevel());

        Slot locksVariant = new Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                PortMirrorContainer.PORT_SLOT_FILTERED, 0xAL, 0L, 64L, 7, 0);
        port = new PortMirrorContainer(0, 0, 0, 0, PortMirrorContainer.FACE_UP, 1, new Slot[] { locksVariant });
        check(!port.canPlaceItemThroughFace(0, 0xAL, 8, PortMirrorContainer.FACE_UP), "filter compares the metaId");
        check(port.canPlaceItemThroughFace(0, 0xAL, 7, PortMirrorContainer.FACE_UP), "filter accepts its own item");
    }

    private static void testWorldIdMap17GoldenAndReconcile() throws IOException {
        byte[] golden = hex(GOLDEN_REMAP17_HEX);
        WorldIdMap17 dec = WorldIdMap17.decode(golden);
        check(dec.blockId("enderio:alloy_smelter") == 176, "alloy_smelter == 176");
        check(dec.blockId("laserio:laser_node") == -1, "tombstoned block_id == -1");
        check(dec.isTombstoned(Kind.BLOCK, 177), "177 is tombstoned");
        check(dec.idOfIncludingTombstone(Kind.BLOCK, "laserio:laser_node") == 177L,
                "tombstoned id lookup == 177");
        check("laserio:laser_node".equals(dec.nameOfIncludingTombstone(Kind.BLOCK, 177)),
                "tombstoned name lookup");
        check(dec.blockName(177) == null, "a tombstoned block has no active name");
        check(dec.blockId("mekanism:enrichment_chamber") == 178, "enrichment_chamber == 178");
        check(dec.blockId("refinedstorage:controller") == 179, "controller == 179");
        check(dec.activeCount(Kind.BLOCK) == 3 && dec.tombstoneCount(Kind.BLOCK) == 1,
                "block active=3 tombstone=1");
        check(dec.itemId("enderio:wrench") == 4096, "wrench == 4096");
        check(dec.itemId("laserio:card_item") == 4097, "card_item == 4097");
        check(dec.idOf(Kind.FLUID, "enderio:nutrient_distillation") == 2L, "fluid == 2");
        check(dec.idOf(Kind.ENTITY, "enderio:enderman_head") == 200L, "entity == 200");
        check(dec.idOf(Kind.BIOME, "marrow:caf\u00E9_grove") == 40L, "UTF-8 biome == 40");

        // Re-encoding matches Blood byte-for-byte.
        check(Arrays.equals(dec.encode(), golden), "re-encoded MTLV matches Blood byte-for-byte");

        // Building from scratch in Java produces the exact same bytes as Blood.
        WorldIdMap17 fresh = new WorldIdMap17();
        Diff d1 = fresh.reconcileBlocks("laserio:laser_node", "enderio:alloy_smelter",
                "mekanism:enrichment_chamber");
        check(d1.equals(new Diff(0, 3, 0, 0)), "d1 == (0,3,0,0)");
        Diff d2 = fresh.reconcileBlocks("mekanism:enrichment_chamber", "refinedstorage:controller",
                "enderio:alloy_smelter");
        check(d2.equals(new Diff(2, 1, 1, 0)), "d2 == (2,1,1,0)");
        fresh.reconcileItems("enderio:wrench", "laserio:card_item");
        fresh.reconcileFluids("enderio:nutrient_distillation");
        fresh.reconcileEntities("enderio:enderman_head");
        fresh.reconcileBiomes("marrow:caf\u00E9_grove");
        check(Arrays.equals(fresh.encode(), golden), "Java-built MTLV matches Blood byte-for-byte");

        // Reorder preserves IDs; duplicates/empty/null ignored; tombstone resurrects at 177.
        Diff d3 = fresh.reconcileBlocks("refinedstorage:controller", "", null, "laserio:laser_node",
                "enderio:alloy_smelter", "mekanism:enrichment_chamber", "enderio:alloy_smelter");
        check(d3.equals(new Diff(4, 0, 0, 0)), "resurrect + reorder == (4,0,0,0)");
        check(fresh.blockId("laserio:laser_node") == 177 && !fresh.isTombstoned(Kind.BLOCK, 177),
                "resurrected at 177");

        // Remove again + compact frees 177 for reuse.
        fresh.reconcileBlocks("enderio:alloy_smelter", "mekanism:enrichment_chamber",
                "refinedstorage:controller");
        check(fresh.compact(Kind.BLOCK) == 1, "compact reclaimed 1");
        check(fresh.compact(Kind.BLOCK) == 0, "second compact reclaimed 0");
        fresh.reconcileBlocks("enderio:alloy_smelter", "mekanism:enrichment_chamber",
                "refinedstorage:controller", "jei:bookmark_block");
        check(fresh.blockId("jei:bookmark_block") == 177, "compacted slot 177 reused");
        check(fresh.blockId("refinedstorage:controller") == 179, "existing 179 untouched");

        // UTF-8 unsigned-byte ordering: U+E000 (EE 80 80) < U+10000 (F0 90 80 80).
        WorldIdMap17 utf8Map = new WorldIdMap17();
        String sBmp = "m:\uE000";
        String sSupp = "m:\uD800\uDC00";
        check(sSupp.compareTo(sBmp) < 0, "UTF-16 order differs from UTF-8");
        utf8Map.reconcileBlocks(sSupp, sBmp);
        check(utf8Map.blockId(sBmp) == 176 && utf8Map.blockId(sSupp) == 177,
                "reconcile sorts by UTF-8 bytes matching Blood std.bytes.cmp");

        // Capacity limits: blocks 176..=4095 minus 256..=422 and 2256..=2267 (3741), items 4096..=31999 (27904).
        WorldIdMap17 capMap = new WorldIdMap17();
        int blockCap = WorldIdMap17.BLOCK_ID_CAPACITY;
        check(blockCap == 3741, "BLOCK_ID_CAPACITY == 3741");
        List<String> blocks = new ArrayList<String>(blockCap + 2);
        for (int i = 0; i < blockCap + 2; i++) {
            blocks.add("m:b" + i);
        }
        check(capMap.reconcileBlocks(blocks).equals(new Diff(0, blockCap, 0, 2)), "block cap 3741 + 2 overflow");
        List<String> items = new ArrayList<String>(27905);
        for (int i = 0; i < 27905; i++) {
            items.add("m:i" + i);
        }
        check(capMap.reconcileItems(items).equals(new Diff(0, 27904, 0, 1)), "item cap 27904 + 1 overflow");

        // buildRemapPath and disk writeFile / readFile round-trip.
        check("data/marrow/registry_remap.msav".equals(WorldIdMap17.buildRemapPath("")), "empty worldDir");
        check("C:/saves/w1/data/marrow/registry_remap.msav".equals(WorldIdMap17.buildRemapPath("C:/saves/w1/")),
                "strip trailing /");
        check("C:\\saves\\w1/data/marrow/registry_remap.msav".equals(WorldIdMap17.buildRemapPath("C:\\saves\\w1\\\\")),
                "strip trailing backslash");
        Path tmpDir = Files.createTempDirectory("marrow-w17-test");
        try {
            Path file = tmpDir.resolve("data").resolve("marrow").resolve(WorldIdMap17.REMAP_FILE_NAME);
            fresh.writeFile(file);
            WorldIdMap17 loaded = WorldIdMap17.readFile(file);
            check(Arrays.equals(loaded.encode(), fresh.encode()), "disk round-trip exact");
        } finally {
            deleteTree(tmpDir);
        }
    }

    private static void testWorldIdMap17TlvValidationAndBindings() {
        // Empty MTLV frame gets canonical 1.7.10 defaults.
        byte[] emptyFrame = makeMtlv(1, 1, new byte[0]);
        WorldIdMap17 defMap = WorldIdMap17.decode(emptyFrame);
        check(defMap.minId(Kind.BLOCK) == 176L && defMap.maxId(Kind.BLOCK) == 4095L, "default block range");
        check(defMap.minId(Kind.ITEM) == 4096L && defMap.maxId(Kind.ITEM) == 31999L, "default item range");

        // Forward compatibility: unknown nested tag 99 + End sentinel accepted.
        byte[] unknownNested = tlvNested(99, tlvStr(1, "future_registry"));
        byte[] withUnknown = concat(unknownNested, new byte[] { 0, 0, 0 });
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, withUnknown)) != null, "unknown tag 99 skipped");

        // Corrupt CRC, wrong magic, wrong version, wrong schema, truncated.
        byte[] golden = hex(GOLDEN_REMAP17_HEX);
        byte[] badCrc = golden.clone();
        badCrc[10] ^= 0x01;
        check(WorldIdMap17.tryDecode(badCrc) == null, "bad CRC rejected");
        check(WorldIdMap17.tryDecode(Arrays.copyOf(golden, 11)) == null, "truncated < 12 rejected");
        check(WorldIdMap17.tryDecode(makeMtlv(2, 1, new byte[0])) == null, "version 2 rejected");
        check(WorldIdMap17.tryDecode(makeMtlv(1, 99, new byte[0])) == null, "schema 99 rejected");

        // Non-canonical bool (2) and invalid UTF-8 rejected.
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, new byte[] { 50, 0, 8, 2 })) == null,
                "bool 2 rejected");
        byte[] badUtf8 = { 50, 0, 10, 2, 0, 0, 0, (byte) 0xC0, (byte) 0xAF };
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, badUtf8)) == null, "overlong UTF-8 rejected");
        byte[] surrogateUtf8 = { 50, 0, 10, 3, 0, 0, 0, (byte) 0xED, (byte) 0xA0, (byte) 0x80 };
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, surrogateUtf8)) == null, "surrogate UTF-8 rejected");
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, new byte[] { 1, 0, 0 })) == null,
                "End with non-zero tag rejected");
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, new byte[] { 0, 0, 0, 50, 0, 1, 0 })) == null,
                "End with trailing bytes rejected");

        // Nesting depth 33 exceeds TLV_MAX_DEPTH (32).
        byte[] deep = new byte[0];
        for (int d = 0; d < 32; d++) {
            deep = tlvNested(99, deep);
        }
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, deep)) != null, "depth 32 accepted");
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, tlvNested(99, deep))) == null, "depth 33 rejected");

        // Block maxId > 4095 and rogue entry id = 4096 rejected.
        byte[] badMax = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 4096)));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, badMax)) == null, "block maxId 4096 rejected");
        byte[] rogueBlk = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 4095),
                tlvNested(4, concat(tlvStr(1, "m:rogue"), tlvU32(2, 4096)))));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, rogueBlk)) == null, "rogue block id 4096 rejected");
        byte[] rogueItem = tlvNested(2, concat(tlvU32(1, 4096), tlvU32(2, 31999),
                tlvNested(4, concat(tlvStr(1, "m:rogue"), tlvU32(2, 32000)))));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, rogueItem)) == null, "rogue item id 32000 rejected");

        // Duplicate name and duplicate ID rejected.
        byte[] dupName = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 200),
                tlvNested(4, concat(tlvStr(1, "a:b"), tlvU32(2, 176))),
                tlvNested(4, concat(tlvStr(1, "a:b"), tlvU32(2, 177)))));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, dupName)) == null, "duplicate name rejected");
        byte[] dupId = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 200),
                tlvNested(4, concat(tlvStr(1, "a:b"), tlvU32(2, 176))),
                tlvNested(4, concat(tlvStr(1, "a:c"), tlvU32(2, 176)))));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, dupId)) == null, "duplicate id rejected");
        byte[] emptyName = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 200),
                tlvNested(4, concat(tlvStr(1, ""), tlvU32(2, 176)))));
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, emptyName)) == null, "empty name rejected");

        // Runtime defId -> defToBlockObj / defToItemObj binding tables.
        final WorldIdMap17 map = WorldIdMap17.decode(golden);
        check(map.getBlockObj(0) == null, "unbound defId 0 blockObj == null");
        check(map.getBlockNumericId(0) == -1, "unbound defId 0 numericId == -1 (never raw 0)");
        check(map.getItemNumericId(0) == -1, "unbound defId 0 item numericId == -1");
        try {
            map.requireBlockNumericId(0);
            throw new AssertionError("expected IllegalStateException for unbound defId 0");
        } catch (IllegalStateException expected) {
            passed++;
        }

        final Object fakeBlock = new Object();
        final Object fakeBlockItem = new Object();
        final Object fakeItem = new Object();
        int assignedBlk = map.bindBlock(0, "enderio:alloy_smelter", fakeBlock);
        check(assignedBlk == 176, "bindBlock returns 176");
        check(map.getBlockObj(0) == fakeBlock, "getBlockObj(0) == fakeBlock");
        check(map.getBlockNumericId(0) == 176, "getBlockNumericId(0) == 176");
        check(map.defToBlockObj().get(Integer.valueOf(0)) == fakeBlock, "defToBlockObj map view");

        // Tombstoned block cannot be bound by name.
        expectIllegalArg(new Runnable() {
            @Override public void run() { map.bindBlock(1, "laserio:laser_node", fakeBlock); }
        }, "tombstoned block cannot bind");

        // ItemBlock can bind at block's numeric ID 176; standalone item binds at 4096.
        map.bindItem(0, 176, fakeBlockItem);
        int assignedIt = map.bindItem(1, "enderio:wrench", fakeItem);
        check(assignedIt == 4096, "bindItem returns 4096");
        check(map.getItemObj(0) == fakeBlockItem && map.getItemNumericId(0) == 176, "ItemBlock binding");
        check(map.getItemObj(1) == fakeItem && map.getItemNumericId(1) == 4096, "standalone item binding");
        check(map.defToItemObj().get(Integer.valueOf(1)) == fakeItem, "defToItemObj map view");

        expectIllegalArg(new Runnable() {
            @Override public void run() { map.bindBlock(2, 4096, fakeBlock); }
        }, "bindBlock rejects 4096");
        expectIllegalArg(new Runnable() {
            @Override public void run() { map.bindItem(2, 32000, fakeItem); }
        }, "bindItem rejects 32000");

        try {
            map.defToBlockObj().put(Integer.valueOf(99), fakeBlock);
            throw new AssertionError("expected UnsupportedOperationException on unmodifiable view");
        } catch (UnsupportedOperationException expected) {
            passed++;
        }

        map.unbindBlock(0);
        check(map.getBlockObj(0) == null && map.getBlockNumericId(0) == -1, "unbindBlock forgets the block");
        check(map.getItemObj(0) == fakeBlockItem, "unbindBlock keeps the item");
        map.unbindItem(0);
        check(map.getItemObj(0) == null && map.getItemNumericId(0) == -1, "unbindItem forgets the item");
        map.bindBlock(0, "enderio:alloy_smelter", fakeBlock);

        map.clearRuntimeBindings();
        check(map.getBlockNumericId(0) == -1 && map.getItemNumericId(1) == -1, "clearRuntimeBindings clears ids");
        check(map.getBlockObj(0) == null && map.getItemObj(1) == null, "clearRuntimeBindings clears objects");
        check(map.blockId("enderio:alloy_smelter") == 176, "persisted remap IDs survive clearRuntimeBindings");
    }


    private static void testWorldIdMap17RejectsTruncatedFieldsAndMalformedNames() {
        // { wire type, payload bytes } of MTLV (packages/core/save), read from a field this version does not know.
        int[][] sizeByWireType = {
            { 1, 1 }, { 2, 2 }, { 3, 4 }, { 4, 8 }, { 5, 8 }, { 6, 4 }, { 7, 8 }, { 8, 1 }, { 9, 4 }, { 10, 4 }, { 11, 4 }
        };
        for (int[] type : sizeByWireType) {
            byte[] field = new byte[3 + type[1]];
            field[0] = 99;
            field[2] = (byte) type[0];
            check(WorldIdMap17.tryDecode(makeMtlv(1, 1, field)) != null, "unknown field of wire type " + type[0]);
            check(WorldIdMap17.tryDecode(makeMtlv(1, 1, Arrays.copyOf(field, field.length - 1))) == null,
                    "one byte short, wire type " + type[0]);
            byte[] followed = concat(field, new byte[] { 98, 0, 8, 2 });
            check(WorldIdMap17.tryDecode(makeMtlv(1, 1, followed)) == null,
                    "a bad field after wire type " + type[0] + " is still found");
        }
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, new byte[] { 99, 0, 12, 0 })) == null, "wire type 12 is unknown");

        for (byte[] malformed : Utf8Samples.MALFORMED) {
            byte[] field = concat(new byte[] { 99, 0, 10, (byte) malformed.length, 0, 0, 0 }, malformed);
            check(WorldIdMap17.tryDecode(makeMtlv(1, 1, field)) == null, "name bytes " + Arrays.toString(malformed));
        }
        byte[] nameThenHighTag = { 99, 0, 10, 1, 0, 0, 0, 'a', (byte) 200, 0, 8, 1 };
        check(WorldIdMap17.tryDecode(makeMtlv(1, 1, nameThenHighTag)) != null, "a name ends where its length says");
        WorldIdMap17 named = new WorldIdMap17();
        named.reconcileBlocks("m:" + Utf8Samples.VALID);
        WorldIdMap17 decoded = WorldIdMap17.decode(named.encode());
        check(decoded.blockId("m:" + Utf8Samples.VALID) == 176, "a name with every UTF-8 length survives");

        WorldIdMap17 ranges = new WorldIdMap17();
        check(ranges.setRange(Kind.BLOCK, 176, 4095) && !ranges.setRange(Kind.BLOCK, 176, 4096), "block id limit");
        check(ranges.setRange(Kind.ITEM, 4096, 31999) && !ranges.setRange(Kind.ITEM, 4096, 32000), "item id limit");
        check(!ranges.setRange(Kind.FLUID, 5, 4), "inverted range refused");
    }

    // Losing registry_remap.msav swaps blocks in the world, so a failed load must never be saved over it.
    private static void testWorldIdMap17FileNeverLosesIds() throws IOException {
        Path dir = Files.createTempDirectory("marrow-w17-file-");
        try {
            Path file = dir.resolve(WorldIdMap17.REMAP_FILE_NAME);
            byte[] corrupt = hex(GOLDEN_REMAP17_HEX);
            corrupt[20] ^= 0x40;
            Files.write(file, corrupt);
            check(writeFails(new WorldIdMap17(), file), "an empty map does not replace a corrupt file");
            check(Arrays.equals(corrupt, Files.readAllBytes(file)), "the corrupt file keeps its bytes");

            Files.write(file, hex(GOLDEN_REMAP17_HEX));
            check(!writeFails(new WorldIdMap17(), file), "an empty map replaces a readable file");
            check(WorldIdMap17.readFile(file).activeCount(Kind.BLOCK) == 0, "the readable file is now empty");

            Path folder = dir.resolve("folder");
            Files.createDirectories(folder.resolve("not-empty"));
            check(writeFails(WorldIdMap17.decode(hex(GOLDEN_REMAP17_HEX)), folder), "a folder is not replaced");
            check(dir.toFile().list().length == 2, "a failed write leaves no temp file behind");
        } finally {
            deleteTree(dir);
        }
    }

    private static boolean writeFails(WorldIdMap17 map, Path file) {
        try {
            map.writeFile(file);
            return false;
        } catch (IOException expected) {
            return true;
        }
    }

    private static void testWorldIdMap17SkipsReservedRangesAndSyncs1000Blocks() throws IOException {
        // Verify 1,000 blocks across save, reload, and reordered mod list never enter 256..=422 or 2256..=2267 (N3).
        WorldIdMap17 map = new WorldIdMap17();
        List<String> names = new ArrayList<String>(1000);
        for (int i = 0; i < 1000; i++) {
            names.add(String.format("m:blk_%04d", Integer.valueOf(i)));
        }
        Diff d = map.reconcileBlocks(names);
        check(d.equals(new Diff(0, 1000, 0, 0)), "1000 blocks added with 0 overflow");
        int[] expected = new int[1000];
        for (int i = 0; i < 1000; i++) {
            int id = map.blockId(names.get(i));
            check(id >= WorldIdMap17.BLOCK_ID_MIN && id <= WorldIdMap17.BLOCK_ID_MAX, "block id in 176..=4095: " + id);
            check(!(id >= 256 && id <= 422), "block id avoids 256..=422: " + id);
            check(!(id >= 2256 && id <= 2267), "block id avoids 2256..=2267: " + id);
            expected[i] = id;
        }
        check(expected[79] == 255, "80th block gets ID 255");
        check(expected[80] == 423, "81st block skips 256..=422 and gets ID 423");

        // Save, reload, and reconcile with reversed mod list -> exact same IDs for all 1,000 blocks.
        Path tmpDir = Files.createTempDirectory("marrow-w17-n3-");
        try {
            Path file = tmpDir.resolve("data").resolve("marrow").resolve(WorldIdMap17.REMAP_FILE_NAME);
            map.writeFile(file);
            WorldIdMap17 reloaded = WorldIdMap17.readFile(file);
            List<String> reversed = new ArrayList<String>(names);
            java.util.Collections.reverse(reversed);
            Diff dr = reloaded.reconcileBlocks(reversed);
            check(dr.equals(new Diff(1000, 0, 0, 0)), "reloaded 1000 blocks preserved on reversed order");
            for (int i = 0; i < 1000; i++) {
                check(reloaded.blockId(names.get(i)) == expected[i], "block " + i + " restored exact id " + expected[i]);
            }

            // Extend past 2256..=2267 (2,500 total blocks) on reloaded map -> 0 reserved IDs.
            List<String> expanded = new ArrayList<String>(reversed);
            for (int i = 1000; i < 2500; i++) {
                expanded.add(String.format("m:blk_%04d", Integer.valueOf(i)));
            }
            Diff de = reloaded.reconcileBlocks(expanded);
            check(de.equals(new Diff(1000, 1500, 0, 0)), "expanded 2500 blocks added cleanly");
            for (int i = 0; i < 2500; i++) {
                String n = String.format("m:blk_%04d", Integer.valueOf(i));
                int id = reloaded.blockId(n);
                check(!(id >= 256 && id <= 422), "expanded id avoids 256..=422: " + id);
                check(!(id >= 2256 && id <= 2267), "expanded id avoids 2256..=2267: " + id);
            }
        } finally {
            deleteTree(tmpDir);
        }

        // bindBlock(defId, name, numericId, obj) and syncBlockNameId keep name table strictly synchronized.
        final WorldIdMap17 syncMap = new WorldIdMap17();
        syncMap.reconcileBlocks("m:alpha", "m:beta");
        check(syncMap.blockId("m:alpha") == 176, "alpha starts at 176");
        final Object alphaObj = new Object();
        syncMap.bindBlock(0, "m:alpha", 500, alphaObj);
        check(syncMap.blockId("m:alpha") == 500, "alpha name table updated to 500");
        check(syncMap.blockName(500).equals("m:alpha"), "reverse lookup 500 -> alpha");
        check(syncMap.blockName(176) == null, "old id 176 freed from reverse lookup");
        check(syncMap.getBlockNumericId(0) == 500, "defId 0 bound to 500");
        syncMap.reconcileBlocks("m:alpha", "m:beta", "m:gamma");
        check(syncMap.blockId("m:gamma") == 178, "a new block still takes the next free id");
        expectIllegalArg(new Runnable() {
            @Override public void run() { syncMap.bindBlock(1, "m:beta", 500, new Object()); }
        }, "syncBlockNameId rejects collision with alpha");
        expectIllegalArg(new Runnable() {
            @Override public void run() { syncMap.bindBlock(2, 256, new Object()); }
        }, "bindBlock rejects reserved 256");
        expectIllegalArg(new Runnable() {
            @Override public void run() { syncMap.bindBlock(2, 2260, new Object()); }
        }, "bindBlock rejects reserved 2260");

        // Legacy pre-fix MTLV save holding a block at reserved ID 256 is relocated cleanly on reconcile.
        byte[] legacyTbl = tlvNested(1, concat(tlvU32(1, 176), tlvU32(2, 4095),
                tlvNested(4, concat(tlvStr(1, "m:stuck"), tlvU32(2, 256)))));
        WorldIdMap17 legacy = WorldIdMap17.decode(makeMtlv(1, 1, legacyTbl));
        Diff dl = legacy.reconcileBlocks("m:stuck");
        check(dl.equals(new Diff(0, 1, 0, 0)), "legacy reserved-id block relocated");
        int moved = legacy.blockId("m:stuck");
        check(!WorldIdMap17.isReservedVanillaBlockId(moved) && moved == 176, "legacy block moved to 176 (got " + moved + ")");
    }

    private static void testItemDef88GoldenAndAll88Bytes() {
        byte[] mcnt = hex(GOLDEN_MCNT_HEX);
        ItemDef88[] items = ItemDef88.decodeTableFromMcnt(mcnt);
        check(items.length == 1, "MCNT has 1 ItemDef");
        ItemDef88 it = items[0];
        check(it.defId == 0, "defId == 0");
        check("enderio:dark_steel_plate".equals(it.id), "id resolved from string pool");
        check(it.maxStack == 16, "maxStack == 16");
        check(it.enchantability == 25, "enchantability == 25");
        check(it.durability == 4096 && it.durabilityUnsigned() == 4096L, "durability == 4096");
        check(it.rarity == ItemDef88.RARITY_EPIC, "rarity == EPIC");
        check(it.category == ItemDef88.ITEM_ARMOR, "category == ARMOR");
        check(it.harvestTier == 4, "harvestTier == 4");
        check(it.armorSlot == ItemDef88.ARMOR_CHEST, "armorSlot == CHEST");
        check(Float.floatToRawIntBits(it.attackDamage) == Float.floatToRawIntBits(12.5f), "attackDamage");
        check(Float.floatToRawIntBits(it.attackSpeed) == Float.floatToRawIntBits(-2.4f), "attackSpeed");
        check(Float.floatToRawIntBits(it.miningSpeed) == Float.floatToRawIntBits(9.75f), "miningSpeed");
        check(Float.floatToRawIntBits(it.armorDefense) == Float.floatToRawIntBits(8.0f), "armorDefense");
        check(Float.floatToRawIntBits(it.armorToughness) == Float.floatToRawIntBits(3.5f), "armorToughness");
        check(Float.floatToRawIntBits(it.knockbackRes) == Float.floatToRawIntBits(0.25f), "knockbackRes");
        check(it.nutrition == 14, "nutrition == 14");
        check(it.reserved54 == 0, "reserved54 == 0");
        check(Float.floatToRawIntBits(it.saturation) == Float.floatToRawIntBits(1.75f), "saturation");
        check(it.flags == (ItemDef88.ITEM_FIREPROOF | ItemDef88.ITEM_GLINT | ItemDef88.ITEM_STACKABLE_META),
                "flags exact");
        check(it.isFireproof() && it.hasGlint() && it.isStackableMeta(), "flag predicates");
        check(it.energyCap == 0x123456789ABCDEF0L, "energyCap 64-bit exact");
        check(it.blockId == 77, "blockId == 77");
        check(it.modelId == 0x00C0FFEE, "modelId == 0x00C0FFEE");
        check(it.tabId == 5, "tabId == 5");
        check(it.reserved84 == 0, "reserved84 == 0");

        // Exact 88-byte round-trip + sensitivity check on EVERY SINGLE BYTE 0..87.
        byte[] raw = new byte[ItemDef88.STRIDE];
        for (int i = 0; i < ItemDef88.STRIDE; i++) {
            raw[i] = (byte) (0x11 + i);
        }
        ItemDef88 base = ItemDef88.decodeRecord(raw, 0);
        check(base.defId == -1 && base.id.isEmpty(), "standalone defaults");
        check(Arrays.equals(base.toBytes(), raw), "all 88 bytes round-trip");
        for (int i = 0; i < ItemDef88.STRIDE; i++) {
            byte[] flipped = raw.clone();
            flipped[i] ^= 0x01;
            ItemDef88 mod = ItemDef88.decodeRecord(flipped, 0);
            check(!mod.equals(base), "byte " + i + " is observed and changes equality");
            check(Arrays.equals(mod.toBytes(), flipped), "byte " + i + " round-trips cleanly");
        }

        // Non-canonical NaN bits preserved; unsigned durability works at 0xFFFFFFFF.
        byte[] special = new byte[ItemDef88.STRIDE];
        putU32Le(special, ItemDef88.OFF_DURABILITY, 0xFFFFFFFF);
        int nanBits = 0x7FC01234;
        putU32Le(special, ItemDef88.OFF_ATTACK_DAMAGE, nanBits);
        ItemDef88 sp = ItemDef88.decodeRecord(special, 0);
        check(sp.durabilityUnsigned() == 4294967295L, "unsigned u32 durability");
        check(Float.floatToRawIntBits(sp.attackDamage) == nanBits, "raw NaN bits preserved");

        // Pool string validation: invalid UTF-8 and OOB return "".
        byte[] badPool = { (byte) 0xFF, (byte) 0xFE, 'a' };
        byte[] rec = new byte[ItemDef88.STRIDE];
        putU32Le(rec, ItemDef88.OFF_NAME_OFF, 0);
        putU32Le(rec, ItemDef88.OFF_NAME_LEN, 2);
        check(ItemDef88.decodeRecord(rec, 0, 0, badPool, 0, badPool.length).id.isEmpty(),
                "invalid UTF-8 pool string -> empty");
        putU32Le(rec, ItemDef88.OFF_NAME_LEN, 99);
        check(ItemDef88.decodeRecord(rec, 0, 0, badPool, 0, badPool.length).id.isEmpty(),
                "OOB pool string -> empty");

        // Bad MCNT stride rejected.
        final byte[] badStride = mcnt.clone();
        putU32Le(badStride, 64 + 16 + 8, 84);
        expectIllegalArg(new Runnable() {
            @Override public void run() { ItemDef88.decodeTableFromMcnt(badStride); }
        }, "bad TBL_ITEM stride rejected");
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    private static void expectIllegalArg(Runnable fn, String msg) {
        try {
            fn.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAILED (expected IllegalArgumentException): " + msg);
    }

    private static byte[] hex(String s) {
        if ((s.length() & 1) != 0) {
            throw new IllegalArgumentException("odd hex length");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw new IllegalArgumentException("bad hex at " + (i * 2));
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    private static void resignCrc(byte[] buf) {
        int crcOff = buf.length - 4;
        CRC32 crc = new CRC32();
        crc.update(buf, 0, crcOff);
        putU32Le(buf, crcOff, (int) crc.getValue());
    }

    private static byte[] makeMtlv(int version, int schemaVer, byte[] body) {
        byte[] out = new byte[8 + body.length + 4];
        out[0] = 'M';
        out[1] = 'T';
        out[2] = 'L';
        out[3] = 'V';
        putU16Le(out, 4, version);
        putU16Le(out, 6, schemaVer);
        System.arraycopy(body, 0, out, 8, body.length);
        resignCrc(out);
        return out;
    }

    private static byte[] tlvU32(int tag, int val) {
        byte[] out = new byte[7];
        putU16Le(out, 0, tag);
        out[2] = 3;
        putU32Le(out, 3, val);
        return out;
    }

    private static byte[] tlvStr(int tag, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[7 + b.length];
        putU16Le(out, 0, tag);
        out[2] = 10;
        putU32Le(out, 3, b.length);
        System.arraycopy(b, 0, out, 7, b.length);
        return out;
    }

    private static byte[] tlvNested(int tag, byte[] inner) {
        byte[] out = new byte[7 + inner.length];
        putU16Le(out, 0, tag);
        out[2] = 11;
        putU32Le(out, 3, inner.length);
        System.arraycopy(inner, 0, out, 7, inner.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            baos.write(p, 0, p.length);
        }
        return baos.toByteArray();
    }

    private static short le16s(byte[] d, int i) {
        return (short) ((d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8));
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }

    private static void putU16Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putU32Le(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
        d[i + 2] = (byte) ((v >>> 16) & 0xFF);
        d[i + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static void testAuditPortFallbackAndWorldIdMapCap() throws IOException {
        Store store = new Store();
        Slot[] unsidedSlots = new Slot[] { Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 0x11L, 1, 64, 0) };
        PortMirrorContainer unsided = store.setPort(0, 5, 6, 7, PortMirrorContainer.FACE_NONE, 1, unsidedSlots);
        check(unsided != null, "unsided port registered");
        check(store.getOrFallbackPort(0, 5, 6, 7, PortMirrorContainer.FACE_NORTH) == unsided,
                "valid side falls back to FACE_NONE");
        check(store.getOrFallbackPort(0, 5, 6, 7, PortMirrorContainer.FACE_NONE) == unsided,
                "FACE_NONE resolves unsided port");
        int[] badSides = new int[] { -1, PortMirrorContainer.FACE_COUNT, 99, 254, 256 };
        for (int i = 0; i < badSides.length; i++) {
            check(store.getOrFallbackPort(0, 5, 6, 7, badSides[i]) == null,
                    "getOrFallbackPort rejects invalid side " + badSides[i]);
        }

        Path tmpDir = Files.createTempDirectory("marrow-w17-cap-");
        try {
            Path bigFile = tmpDir.resolve(WorldIdMap17.REMAP_FILE_NAME);
            try (RandomAccessFile raf = new RandomAccessFile(bigFile.toFile(), "rw")) {
                raf.setLength((long) WorldIdMap17.MAX_FILE_BYTES + 1L);
            }
            boolean readRejected = false;
            try {
                WorldIdMap17.readFile(bigFile);
            } catch (IllegalArgumentException e) {
                readRejected = true;
            }
            check(readRejected, "readFile rejects file exceeding 64 MiB");

            boolean writeRejected = false;
            try {
                new WorldIdMap17().writeFile(bigFile);
            } catch (IOException e) {
                writeRejected = true;
            }
            check(writeRejected, "empty writeFile refuses to overwrite oversized file");
            check(Files.size(bigFile) == (long) WorldIdMap17.MAX_FILE_BYTES + 1L,
                    "oversized file size preserved");
            check(tmpDir.toFile().list().length == 1, "no temp file left after refused oversized overwrite");
        } finally {
            deleteTree(tmpDir);
        }

        if (Runtime.getRuntime().maxMemory() >= 256L * 1024L * 1024L) {
            byte[] oversized = new byte[WorldIdMap17.MAX_FILE_BYTES + 1];
            check(WorldIdMap17.tryDecode(oversized) == null, "tryDecode rejects buffer exceeding 64 MiB");
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        List<Path> paths = new ArrayList<Path>();
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            stream.forEach(paths::add);
        }
        for (int i = paths.size() - 1; i >= 0; i--) {
            Files.deleteIfExists(paths.get(i));
        }
    }
}
