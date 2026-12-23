package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.ComponentInternBridge.EnchantmentEntry;
import com.marrow.hostcore.JavaNbtMutf8.ByteArrayTag;
import com.marrow.hostcore.JavaNbtMutf8.ByteTag;
import com.marrow.hostcore.JavaNbtMutf8.CompoundTag;
import com.marrow.hostcore.JavaNbtMutf8.DoubleTag;
import com.marrow.hostcore.JavaNbtMutf8.EndTag;
import com.marrow.hostcore.JavaNbtMutf8.FloatTag;
import com.marrow.hostcore.JavaNbtMutf8.IntArrayTag;
import com.marrow.hostcore.JavaNbtMutf8.IntTag;
import com.marrow.hostcore.JavaNbtMutf8.ListTag;
import com.marrow.hostcore.JavaNbtMutf8.LongArrayTag;
import com.marrow.hostcore.JavaNbtMutf8.LongTag;
import com.marrow.hostcore.JavaNbtMutf8.NamedCompound;
import com.marrow.hostcore.JavaNbtMutf8.NbtFormatException;
import com.marrow.hostcore.JavaNbtMutf8.ShortTag;
import com.marrow.hostcore.JavaNbtMutf8.StringTag;
import com.marrow.hostcore.JavaNbtMutf8.Tag;
import com.marrow.hostcore.McComponentSerializers.ComponentTypeResolver;
import com.marrow.hostcore.McComponentSerializers.HostStackFactory;
import com.marrow.hostcore.McComponentSerializers.Legacy1710Serializer;
import com.marrow.hostcore.McComponentSerializers.LegacyStack;
import com.marrow.hostcore.McComponentSerializers.MethodHandleNbtOpsCodec;
import com.marrow.hostcore.McComponentSerializers.ModernComponentSerializer;
import com.marrow.hostcore.McComponentSerializers.ModernStack;
import com.marrow.hostcore.McComponentSerializers.NbtOpsCodec;
import com.marrow.hostcore.McComponentSerializers.RawPayload;
import com.marrow.hostcore.McComponentSerializers.SymbolTableComponentTypeResolver;
import com.marrow.hostcore.McComponentSerializers.SymbolTablePatchBridge;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

/**
 * Standalone pure-Java-8 verification suite for {@link JavaNbtMutf8} and
 * {@link McComponentSerializers} ({@link Legacy1710Serializer} and
 * {@link ModernComponentSerializer}), including {@link SymbolTable}
 * {@link MethodHandle} binding, {@link NbtOpsCodec}, {@code !removed} tombstones,
 * Java Modified UTF-8 parity, NBT bomb rejection, and lossless cross-version
 * round-trips through {@link ComponentInternBridge}.
 */
public final class McComponentSerializersTest {
    private static final String PICKAXE_NAME = "\u00C9p\u00E9e \uD83D\uDD25";
    private static final long PICKAXE_HASH = ComponentInternBridge.xxh64("minecraft:diamond_pickaxe");
    private static int checks;

    private McComponentSerializersTest() {
    }

    public static void main(String[] args) throws Exception {
        HostSuite.holdBackHostMessages();
        testEveryNbtTagTypeMatchesTheWireFormat();
        testJavaNbtAll13TagTypesAndStreams();
        testJavaNbtMutf8EncodingAndStrictValidation();
        testJavaNbtUtf8UnsignedSortOrder();
        testJavaNbtRawFloatDoubleBitsAndEmptyLists();
        testJavaNbtBombsDepthAndNodeCaps();
        testLegacy1710EdgeCasesAndEnergyWidths();
        testDiamondPickaxeCrossVersionRoundTripAndOrderStability();
        testModernTombstonesAndEnchantmentFormats();
        testModernSymbolTableMethodHandleAndNbtOpsCodec();
        testModernHostPatchScalarTypesAndNoTagLeak();
        testValueByteBudgetIsExact();
        testCumulativeByteBudgetAndPrebuiltTagTraversal();
        testFailurePathsAndFailClosedBehavior();

        if (args != null && args.length > 0 && "--dump-vector".equals(args[0])) {
            dumpReferenceVector();
        }

        System.out.println("[McComponentSerializersTest] PASS (" + checks + " checks)");
    }

    // -----------------------------------------------------------------------
    // 1. JavaNbtMutf8: all 13 tag types, named/rootless/tagged, streams
    // -----------------------------------------------------------------------

    // The wire bytes are written out by hand from the NBT format, so a tag that loses its value cannot hide
    // behind an equally broken decoder or equals().
    private static void testEveryNbtTagTypeMatchesTheWireFormat() throws Exception {
        Tag[] tags = {
            EndTag.INSTANCE,
            ByteTag.of((byte) 7),
            ShortTag.of((short) 300),
            IntTag.of(-9),
            LongTag.of(1234567890123L),
            FloatTag.of(1.5f),
            DoubleTag.of(2.75d),
            ByteArrayTag.of(new byte[] { 1, -2 }),
            StringTag.of("\u00E9"),
            ListTag.empty(JavaNbtMutf8.TAG_BYTE).add(ByteTag.of((byte) 5)).add(ByteTag.of((byte) 6)),
            new CompoundTag().putByte("a", (byte) 7),
            IntArrayTag.of(new int[] { 7, -1 }),
            LongArrayTag.of(new long[] { -7L, 1L }),
        };
        String[] wire = {
            "00",
            "01 07",
            "02 012C",
            "03 FFFFFFF7",
            "04 0000011F71FB04CB",
            "05 3FC00000",
            "06 4006000000000000",
            "07 00000002 01FE",
            "08 0002 C3A9",
            "09 01 00000002 05 06",
            "0A 01 0001 61 07 00",
            "0B 00000002 00000007 FFFFFFFF",
            "0C 00000002 FFFFFFFFFFFFFFF9 0000000000000001",
        };
        for (int id = 0; id < tags.length; id++) {
            byte[] expected = bytesOfHex(wire[id]);
            check(Arrays.equals(expected, JavaNbtMutf8.writeTagged(tags[id], true)), "wire bytes of tag " + id);
            Tag fromSlice = JavaNbtMutf8.readTagged(expected, 0, expected.length, 32, 4096);
            Tag fromStream = JavaNbtMutf8.readTagged(
                    new DataInputStream(new ByteArrayInputStream(expected)), 32, 4096, expected.length);
            check(Arrays.equals(expected, JavaNbtMutf8.writeTagged(fromSlice, true)), "slice decode of tag " + id);
            check(Arrays.equals(expected, JavaNbtMutf8.writeTagged(fromStream, true)), "stream decode of tag " + id);
            for (int other = 0; other < tags.length; other++) {
                eq(tags[id].equals(tags[other]) ? 1 : 0, id == other ? 1 : 0, "tag " + id + " equals tag " + other);
            }
            check(tags[id].equals(fromSlice), "tag " + id + " equals its decoded copy");
        }
        check(!IntArrayTag.of(new int[] { 7 }).equals(IntArrayTag.of(new int[] { 8 })), "int arrays differ by content");
        check(!LongArrayTag.of(new long[] { 7 }).equals(LongArrayTag.of(new long[] { 8 })),
                "long arrays differ by content");
        String[] intArrays = { "0B 00000000", "0B 00000001 00000007", "0B 00000003 00000007 FFFFFFFF 80000000" };
        String[] longArrays = { "0C 00000000", "0C 00000001 0123456789ABCDEF" };
        for (String[] arrays : new String[][] { intArrays, longArrays }) {
            for (String array : arrays) {
                byte[] expected = bytesOfHex(array);
                Tag fromStream = JavaNbtMutf8.readTagged(
                        new DataInputStream(new ByteArrayInputStream(expected)), 32, 4096, expected.length);
                check(Arrays.equals(expected, JavaNbtMutf8.writeTagged(fromStream, true)), "stream decode of " + array);
            }
        }
        for (int badElementTag : new int[] { -1, 13 }) {
            boolean threw = false;
            try {
                ListTag.empty(badElementTag);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check(threw, "list of unknown tag id " + badElementTag + " is refused");
        }
    }

    private static void testJavaNbtAll13TagTypesAndStreams() throws Exception {
        CompoundTag root = new CompoundTag();
        root.putByte("b", (byte) -42);
        root.putShort("s", (short) -12345);
        root.putInt("i", 0x12345678);
        root.putLong("l", 0x1122334455667788L);
        root.putFloat("f", 3.25f);
        root.putDouble("d", -98765.4321d);
        root.putByteArray("ba", new byte[] { 1, 2, -3, 127, -128 });
        root.putString("str", PICKAXE_NAME + " / A\u0000B");
        ListTag strList = ListTag.empty(JavaNbtMutf8.TAG_STRING);
        strList.add(StringTag.of("one")).add(StringTag.of(PICKAXE_NAME));
        root.put("list", strList);
        CompoundTag nested = new CompoundTag();
        nested.putInt("k", 99);
        root.put("comp", nested);
        root.putIntArray("ia", new int[] { Integer.MIN_VALUE, 0, 42, Integer.MAX_VALUE });
        root.putLongArray("la", new long[] { Long.MIN_VALUE, -1L, 0L, Long.MAX_VALUE });

        // Named root with non-empty Unicode root name.
        byte[] namedBytes = JavaNbtMutf8.writeNamedCompound("root_" + PICKAXE_NAME, root, false);
        eq(namedBytes[0] & 0xFF, JavaNbtMutf8.TAG_COMPOUND, "named root starts with TAG_COMPOUND");
        eq(namedBytes[namedBytes.length - 1] & 0xFF, JavaNbtMutf8.TAG_END, "named root ends with TAG_END");
        NamedCompound nc = JavaNbtMutf8.readNamedCompoundEntry(
                namedBytes, 0, namedBytes.length,
                JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES, JavaNbtMutf8.DEFAULT_MAX_BYTES);
        check(("root_" + PICKAXE_NAME).equals(nc.name()), "root name preserved");
        check(root.equals(nc.tag()), "all 12 non-end tags round-trip (named)");

        // Slice offset > 0 with surrounding sentinel bytes.
        byte[] padded = new byte[namedBytes.length + 10];
        Arrays.fill(padded, (byte) 0x5A);
        System.arraycopy(namedBytes, 0, padded, 4, namedBytes.length);
        CompoundTag fromSlice = JavaNbtMutf8.readNamedCompound(padded, 4, namedBytes.length, 32, 4096);
        check(root.equals(fromSlice), "slice offset decode matches");

        // Rootless 1.20.2+ compound.
        byte[] rootless = JavaNbtMutf8.writeRootlessCompound(root, true);
        eq(rootless[0] & 0xFF, JavaNbtMutf8.TAG_COMPOUND, "rootless starts with TAG_COMPOUND");
        CompoundTag fromRootless = JavaNbtMutf8.readRootlessCompound(rootless);
        check(root.equals(fromRootless), "rootless compound round-trip");
        boolean trailingRejected = false;
        try {
            JavaNbtMutf8.readRootlessCompound(Arrays.copyOf(rootless, rootless.length + 1));
        } catch (NbtFormatException expected) {
            trailingRejected = true;
        }
        check(trailingRejected, "rootless compound with a trailing byte is rejected");

        // Empty named compound matches exact 4 bytes [0x0A, 0x00, 0x00, 0x00].
        byte[] emptyNamed = JavaNbtMutf8.writeNamedCompoundCanonical(new CompoundTag());
        check(Arrays.equals(emptyNamed, new byte[] { 0x0A, 0x00, 0x00, 0x00 }), "empty named compound bytes");
        byte[] emptyRootless = JavaNbtMutf8.writeRootlessCompound(new CompoundTag(), true);
        check(Arrays.equals(emptyRootless, new byte[] { 0x0A, 0x00 }), "empty rootless compound bytes");

        // Streaming two consecutive compounds from one DataInputStream.
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        DataOutputStream dos = new DataOutputStream(baos);
        JavaNbtMutf8.writeNamedCompound(dos, "first", nested, true);
        JavaNbtMutf8.writeNamedCompound(dos, "second", root, true);
        dos.flush();
        DataInputStream dis = new DataInputStream(new ByteArrayInputStream(baos.toByteArray()));
        NamedCompound s1 = JavaNbtMutf8.readNamedCompound(dis);
        NamedCompound s2 = JavaNbtMutf8.readNamedCompound(dis);
        check("first".equals(s1.name()) && nested.equals(s1.tag()), "stream compound 1");
        check("second".equals(s2.name()) && root.equals(s2.tag()), "stream compound 2");

        // Defensive copies on ByteArrayTag/IntArrayTag/LongArrayTag and deepCopy on CompoundTag.
        byte[] ba = new byte[] { 1, 2 };
        ByteArrayTag bat = ByteArrayTag.of(ba);
        ba[0] = 99;
        eq(bat.value()[0], 1, "ByteArrayTag copies input");
        byte[] baOut = bat.value();
        baOut[0] = 88;
        eq(bat.value()[0], 1, "ByteArrayTag copies output");
        CompoundTag copy = root.deepCopy();
        ((CompoundTag) copy.get("comp")).putInt("k", -1);
        eq(((IntTag) ((CompoundTag) root.get("comp")).get("k")).value(), 99, "deepCopy isolates nested compound");
    }

    // -----------------------------------------------------------------------
    // 2. JavaNbtMutf8: exact MUTF-8 wire bytes & strict validation
    // -----------------------------------------------------------------------

    private static void testJavaNbtMutf8EncodingAndStrictValidation() throws Exception {
        // U+0000 -> 0xC0 0x80.
        byte[] nul = JavaNbtMutf8.encodeMutf8("\u0000");
        check(Arrays.equals(nul, new byte[] { (byte) 0xC0, (byte) 0x80 }), "U+0000 -> C0 80");
        check("\u0000".equals(JavaNbtMutf8.decodeMutf8(nul, 0, nul.length)), "C0 80 -> U+0000");

        // "Epee <fire>" -> exact CESU-8 6-byte surrogate pair for U+1F525 (D83D DD25).
        byte[] expectedPickMutf8 = new byte[] {
            (byte) 0xC3, (byte) 0x89, // U+00C9
            0x70,                     // 'p'
            (byte) 0xC3, (byte) 0xA9, // U+00E9
            0x65,                     // 'e'
            0x20,                     // ' '
            (byte) 0xED, (byte) 0xA0, (byte) 0xBD, // U+D83D
            (byte) 0xED, (byte) 0xB4, (byte) 0xA5, // U+DD25
        };
        byte[] actualPickMutf8 = JavaNbtMutf8.encodeMutf8(PICKAXE_NAME);
        check(Arrays.equals(actualPickMutf8, expectedPickMutf8), "PICKAXE_NAME exact CESU-8 bytes");
        check(PICKAXE_NAME.equals(JavaNbtMutf8.decodeMutf8(actualPickMutf8, 0, actualPickMutf8.length)),
                "PICKAXE_NAME decode round-trip");

        // Boundary Unicode scalar values.
        String[] boundaries = new String[] {
            "", "\u0001", "\u007F", "\u0080", "\u07FF", "\u0800", "\uD7FF", "\uE000", "\uFFFF",
            "\uD800\uDC00", "\uD83D\uDD25", "\uDBFF\uDFFF"
        };
        for (int i = 0; i < boundaries.length; i++) {
            byte[] enc = JavaNbtMutf8.encodeMutf8(boundaries[i]);
            check(JavaNbtMutf8.isValidMutf8(enc, 0, enc.length), "boundary valid #" + i);
            check(boundaries[i].equals(JavaNbtMutf8.decodeMutf8(enc, 0, enc.length)), "boundary rt #" + i);
        }

        // Strict rejections matching packages/core/prim/mutf8.blood.
        byte[][] badMutf8 = new byte[][] {
            new byte[] { 0x00 }, // raw NUL
            new byte[] { (byte) 0xC0 }, // truncated C0
            new byte[] { (byte) 0xC0, (byte) 0x81 }, // overlong
            new byte[] { (byte) 0xC1, (byte) 0xBF }, // overlong
            new byte[] { (byte) 0x80 }, // stray continuation
            new byte[] { (byte) 0xC2, 0x20 }, // bad continuation
            new byte[] { (byte) 0xE0, (byte) 0x80, (byte) 0x80 }, // overlong 3-byte
            new byte[] { (byte) 0xE0, (byte) 0x9F, (byte) 0xBF }, // overlong 3-byte
            new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0x80 }, // lone high surrogate
            new byte[] { (byte) 0xED, (byte) 0xB0, (byte) 0x80 }, // lone low surrogate
            new byte[] { (byte) 0xED, (byte) 0xB0, (byte) 0x80, (byte) 0xED, (byte) 0xA0, (byte) 0x80 }, // reversed
            new byte[] { (byte) 0xF0, (byte) 0x9F, (byte) 0x94, (byte) 0xA5 }, // 4-byte UTF-8
            new byte[] { (byte) 0xFF }, // invalid byte
            new byte[] { (byte) 0xC3, (byte) 0xA9, 0x00 }, // raw NUL after a 2-byte character
            new byte[] { (byte) 0xE2, (byte) 0x82, (byte) 0xAC, 0x00 }, // raw NUL after a 3-byte character
            new byte[] { (byte) 0xED, (byte) 0xA0, (byte) 0xBD, (byte) 0xED, (byte) 0xB4, (byte) 0xA5, 0x00 },
        };
        for (int i = 0; i < badMutf8.length; i++) {
            check(!JavaNbtMutf8.isValidMutf8(badMutf8[i], 0, badMutf8[i].length), "reject bad MUTF-8 #" + i);
            // Also rejected inside an NBT TAG_STRING payload (both slice and stream).
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            baos.write(JavaNbtMutf8.TAG_COMPOUND);
            baos.write(0);
            baos.write(0);
            baos.write(JavaNbtMutf8.TAG_STRING);
            baos.write(0);
            baos.write(1);
            baos.write('k');
            baos.write((badMutf8[i].length >>> 8) & 0xFF);
            baos.write(badMutf8[i].length & 0xFF);
            baos.write(badMutf8[i]);
            baos.write(JavaNbtMutf8.TAG_END);
            byte[] raw = baos.toByteArray();
            expectNbtErrorSlice(raw, 32, 4096, "slice bad MUTF-8 #" + i);
            expectNbtErrorStream(raw, 32, 4096, 1024, "stream bad MUTF-8 #" + i);
        }

        // Lone surrogate rejected on write.
        CompoundTag lone = new CompoundTag().putString("x", "\uD83D");
        boolean threw = false;
        try {
            JavaNbtMutf8.writeNamedCompound(lone);
        } catch (NbtFormatException expected) {
            threw = true;
        }
        check(threw, "lone surrogate rejected on write");

        // String exceeding 65,535 MUTF-8 bytes rejected on write (32,768 NULs = 65,536 MUTF-8 bytes).
        char[] nuls = new char[32_768];
        CompoundTag tooLong = new CompoundTag().putString("big", new String(nuls));
        boolean threwLen = false;
        try {
            JavaNbtMutf8.writeNamedCompound(tooLong);
        } catch (NbtFormatException expected) {
            threwLen = true;
        }
        check(threwLen, "string > 65535 MUTF-8 bytes rejected on write");
    }

    // -----------------------------------------------------------------------
    // 3. UTF-8 unsigned sort order (differs from Java UTF-16 String.compareTo)
    // -----------------------------------------------------------------------

    private static void testJavaNbtUtf8UnsignedSortOrder() throws Exception {
        String[] samples = new String[] {
            "", "\u0000", "\u0001", "A", "a", "\u007F", "\u0080", "\u00E9",
            "\u0800", "\uD7FF", "\uE000", "\uFFFD", "\uFFFF",
            "\uD800\uDC00", "\uD83D\uDD25", "\uDBFF\uDFFF"
        };
        for (int i = 0; i < samples.length; i++) {
            for (int j = 0; j < samples.length; j++) {
                int got = Integer.signum(JavaNbtMutf8.compareUtf8Unsigned(samples[i], samples[j]));
                byte[] ba = samples[i].getBytes(StandardCharsets.UTF_8);
                byte[] bb = samples[j].getBytes(StandardCharsets.UTF_8);
                int want = Integer.signum(compareUnsignedBytes(ba, bb));
                eq(got, want, "utf8 sort order (" + i + "," + j + ")");
            }
        }
        // In UTF-16, U+1F525 (0xD83D) < U+E000, but in UTF-8, U+E000 (0xEE) < U+1F525 (0xF0).
        check("\uD83D\uDD25".compareTo("\uE000") < 0, "sanity: UTF-16 puts emoji before U+E000");
        check(JavaNbtMutf8.compareUtf8Unsigned("\uE000", "\uD83D\uDD25") < 0,
                "UTF-8 puts U+E000 before emoji");

        CompoundTag a = new CompoundTag().putInt("\uD83D\uDD25", 1).putInt("\uE000", 2).putInt("\u0000", 3);
        CompoundTag b = new CompoundTag().putInt("\u0000", 3).putInt("\uE000", 2).putInt("\uD83D\uDD25", 1);
        byte[] ca = JavaNbtMutf8.writeNamedCompoundCanonical(a);
        byte[] cb = JavaNbtMutf8.writeNamedCompoundCanonical(b);
        check(Arrays.equals(ca, cb), "canonical compound bytes match across insertion orders");

        CompoundTag decoded = JavaNbtMutf8.readNamedCompound(ca);
        List<String> keys = new ArrayList<String>(decoded.entries().keySet());
        check(Arrays.asList("\u0000", "\uE000", "\uD83D\uDD25").equals(keys),
                "canonical wire order is U+0000, U+E000, U+1F525");
    }

    // -----------------------------------------------------------------------
    // 4. Raw IEEE-754 bits and empty list element tags
    // -----------------------------------------------------------------------

    private static void testJavaNbtRawFloatDoubleBitsAndEmptyLists() throws Exception {
        int negZeroF = 0x80000000;
        int customNanF = 0x7FC01234;
        long negZeroD = 0x8000000000000000L;
        long customNanD = 0x7FF80000CAFEBABEL;
        CompoundTag c = new CompoundTag();
        c.put("nzf", FloatTag.fromRawBits(negZeroF));
        c.put("nanf", FloatTag.fromRawBits(customNanF));
        c.put("nzd", DoubleTag.fromRawBits(negZeroD));
        c.put("nand", DoubleTag.fromRawBits(customNanD));
        c.put("le", ListTag.empty(JavaNbtMutf8.TAG_END));
        c.put("ls", ListTag.empty(JavaNbtMutf8.TAG_STRING));
        c.put("lc", ListTag.empty(JavaNbtMutf8.TAG_COMPOUND));

        byte[] raw = JavaNbtMutf8.writeNamedCompoundCanonical(c);
        CompoundTag back = JavaNbtMutf8.readNamedCompound(raw);
        eq(((FloatTag) back.get("nzf")).rawBits(), negZeroF, "float -0.0 raw bits");
        eq(((FloatTag) back.get("nanf")).rawBits(), customNanF, "float NaN payload bits");
        eq(((DoubleTag) back.get("nzd")).rawBits(), negZeroD, "double -0.0 raw bits");
        eq(((DoubleTag) back.get("nand")).rawBits(), customNanD, "double NaN payload bits");
        eq(((ListTag) back.get("le")).elementTag(), JavaNbtMutf8.TAG_END, "empty TAG_END list elem tag");
        eq(((ListTag) back.get("ls")).elementTag(), JavaNbtMutf8.TAG_STRING, "empty TAG_STRING list elem tag");
        eq(((ListTag) back.get("lc")).elementTag(), JavaNbtMutf8.TAG_COMPOUND, "empty TAG_COMPOUND list elem tag");
    }

    // -----------------------------------------------------------------------
    // 5. NBT bomb protection: depth 32, node cap 4096, allocation bombs, cycles
    // -----------------------------------------------------------------------

    private static void testJavaNbtBombsDepthAndNodeCaps() throws Exception {
        // Depth 32 (root = 1 + 31 nested compounds) succeeds; depth 33 fails.
        byte[] depth32 = buildNestedCompounds(32);
        byte[] depth33 = buildNestedCompounds(33);
        check(JavaNbtMutf8.readNamedCompound(depth32) != null, "depth 32 succeeds");
        expectNbtErrorSlice(depth33, 32, 4096, "depth 33 rejected");
        expectNbtErrorStream(depth33, 32, 4096, 1_048_576, "stream depth 33 rejected");

        // Empty list at depth 32 (inside 32nd compound) fails matching Blood codec.blood.
        byte[] listAtDepth32 = buildNestedCompoundsWithEmptyList(32);
        expectNbtErrorSlice(listAtDepth32, 32, 4096, "empty list at depth 32 rejected");

        // Node count 4096 (root + 4095 byte tags) succeeds; 4097 fails.
        byte[] nodes4096 = buildFlatByteCompound(4095);
        byte[] nodes4097 = buildFlatByteCompound(4096);
        CompoundTag c4096 = JavaNbtMutf8.readNamedCompound(nodes4096);
        eq(c4096.size(), 4095, "4096 total nodes (root + 4095 bytes) succeeds");
        expectNbtErrorSlice(nodes4097, 32, 4096, "4097 total nodes rejected");
        expectNbtErrorStream(nodes4097, 32, 4096, 1_048_576, "stream 4097 total nodes rejected");

        // List claiming 0x7FFFFFFF elements in a tiny buffer.
        byte[] listBomb = new byte[] {
            0x0A, 0x00, 0x00,
            0x09, 0x00, 0x01, 'a',
            0x01, 0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
            0x00
        };
        expectNbtErrorSlice(listBomb, 32, 4096, "list 0x7FFFFFFF bomb rejected");
        expectNbtErrorStream(listBomb, 32, 4096, 1_048_576, "stream list 0x7FFFFFFF bomb rejected");

        // Non-empty TAG_LIST of TAG_END rejected.
        byte[] endList = new byte[] {
            0x0A, 0x00, 0x00,
            0x09, 0x00, 0x01, 'a',
            0x00, 0x00, 0x00, 0x00, 0x01,
            0x00
        };
        expectNbtErrorSlice(endList, 32, 4096, "non-empty TAG_LIST of TAG_END rejected");

        // Negative list length rejected.
        byte[] negList = new byte[] {
            0x0A, 0x00, 0x00,
            0x09, 0x00, 0x01, 'a',
            0x01, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
            0x00
        };
        expectNbtErrorSlice(negList, 32, 4096, "negative list length rejected");

        // Array allocation bombs (byte[], int[], long[]) on both slice and stream.
        int[] arrTags = new int[] {
            JavaNbtMutf8.TAG_BYTE_ARRAY, JavaNbtMutf8.TAG_INT_ARRAY, JavaNbtMutf8.TAG_LONG_ARRAY
        };
        for (int t : arrTags) {
            byte[] bomb = new byte[] {
                0x0A, 0x00, 0x00,
                (byte) t, 0x00, 0x01, 'a',
                0x7F, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF,
                0x00
            };
            expectNbtErrorSlice(bomb, 32, 4096, "array bomb tag " + t);
            expectNbtErrorStream(bomb, 32, 4096, 1_048_576, "stream array bomb tag " + t);
        }

        // Stream claiming 500,000 byte array with only 4 bytes present (within 1 MiB budget -> EOF, no OOM).
        byte[] truncArr = new byte[] {
            0x0A, 0x00, 0x00,
            0x07, 0x00, 0x01, 'a',
            0x00, 0x07, (byte) 0xA1, 0x20,
            0x01, 0x02
        };
        expectNbtErrorStream(truncArr, 32, 4096, 1_048_576, "truncated stream array rejected");

        // Unknown tag ID 13 and 255 rejected.
        expectNbtErrorSlice(new byte[] { 0x0A, 0x00, 0x00, 13, 0x00, 0x00, 0x00 }, 32, 4096, "tag 13 rejected");
        expectNbtErrorSlice(new byte[] { 0x0A, 0x00, 0x00, (byte) 255, 0x00, 0x00, 0x00 }, 32, 4096, "tag 255 rejected");

        // Non-compound root rejected.
        expectNbtErrorSlice(new byte[] { 0x03, 0x00, 0x00, 0x00, 0x01 }, 32, 4096, "non-compound root rejected");

        // Trailing byte and every prefix truncation rejected.
        byte[] sample = JavaNbtMutf8.writeNamedCompoundCanonical(
                new CompoundTag().putString("k", "val").putInt("n", 7));
        byte[] withTail = Arrays.copyOf(sample, sample.length + 1);
        expectNbtErrorSlice(withTail, 32, 4096, "trailing byte rejected");
        for (int cut = 0; cut < sample.length; cut++) {
            expectNbtErrorSlice(Arrays.copyOf(sample, cut), 32, 4096, "prefix cut " + cut);
        }

        // Cyclic compound rejected on write (no StackOverflowError).
        CompoundTag cyc = new CompoundTag();
        cyc.put("self", cyc);
        boolean threwCyc = false;
        try {
            JavaNbtMutf8.writeNamedCompound(cyc);
        } catch (NbtFormatException expected) {
            threwCyc = true;
        }
        check(threwCyc, "cyclic compound rejected on write");
    }

    // -----------------------------------------------------------------------
    // 6. Legacy1710Serializer edge cases matching packages/game/component/tests.blood
    // -----------------------------------------------------------------------

    private static void testLegacy1710EdgeCasesAndEnergyWidths() throws Exception {
        // 1. Empty display: {} preserved in custom_data and restored.
        CompoundTag d1 = new CompoundTag().put("display", new CompoundTag());
        byte[] m1 = Legacy1710Serializer.encodeLegacy1710(0, JavaNbtMutf8.writeNamedCompound(d1));
        List<ComponentEntry> e1 = ComponentInternBridge.decodePatch(m1, 0, m1.length);
        eq(e1.size(), 1, "empty display -> 1 entry (custom_data)");
        check(ComponentInternBridge.KEY_CUSTOM_DATA.equals(e1.get(0).keyId()), "empty display stored in custom_data");
        LegacyStack b1 = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, m1);
        CompoundTag d1b = JavaNbtMutf8.readNamedCompound(b1.tagNbt());
        check(d1b.get("display") instanceof CompoundTag && ((CompoundTag) d1b.get("display")).isEmpty(),
                "empty display restored");

        // 2. Empty Lore: [] (TAG_END & TAG_STRING), empty ench: [], unexpected types, double Energy, negative damage.
        CompoundTag d2 = new CompoundTag();
        CompoundTag disp2 = new CompoundTag();
        disp2.put("Lore", ListTag.empty(JavaNbtMutf8.TAG_END));
        disp2.putInt("Name", 42);
        d2.put("display", disp2);
        d2.put("ench", ListTag.empty(JavaNbtMutf8.TAG_COMPOUND));
        d2.putDouble("Energy", 1234.5d);
        d2.putString("Fluid", "raw_tag");
        d2.putInt("BlockEntityTag", 9);
        d2.putInt("Unbreakable", 1);
        byte[] m2 = Legacy1710Serializer.encodeLegacy1710(-3, JavaNbtMutf8.writeNamedCompound(d2));
        Map<String, ComponentEntry> map2 = indexEntries(m2);
        check(map2.containsKey(ComponentInternBridge.KEY_DAMAGE), "neg damage present");
        check(map2.containsKey(ComponentInternBridge.KEY_LORE), "empty lore present");
        check(!map2.containsKey(ComponentInternBridge.KEY_CUSTOM_NAME), "int Name not mapped to custom_name");
        check(!map2.containsKey(ComponentInternBridge.KEY_UNBREAKABLE), "int Unbreakable not mapped");
        check(map2.containsKey(ComponentInternBridge.KEY_ENCHANTMENTS), "empty ench present");
        check(map2.containsKey(ComponentInternBridge.KEY_ENERGY), "double Energy present");
        check(!map2.containsKey(ComponentInternBridge.KEY_FLUID), "string Fluid not mapped");
        check(!map2.containsKey(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA), "int BlockEntityTag not mapped");
        check(map2.containsKey(ComponentInternBridge.KEY_CUSTOM_DATA), "custom_data holds fallback fields");
        LegacyStack b2 = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, m2);
        eq(b2.damage(), -3, "negative damage restored");
        byte[] m2Again = Legacy1710Serializer.encodeLegacy1710(b2.damage(), b2.tagNbt());
        check(Arrays.equals(m2, m2Again), "edge case round-trip MCP1 identical");
        CompoundTag d2b = JavaNbtMutf8.readNamedCompound(b2.tagNbt());
        eq(d2b.get("Energy").tagId(), JavaNbtMutf8.TAG_DOUBLE, "double Energy tag preserved");
        eq(((DoubleTag) d2b.get("Energy")).rawBits(), Double.doubleToRawLongBits(1234.5d), "double Energy bits");
        eq(((IntTag) ((CompoundTag) d2b.get("display")).get("Name")).value(), 42, "display.Name int preserved");

        // 3. ench entry with extra mod field falls back to custom_data.
        CompoundTag d3 = new CompoundTag();
        ListTag el3 = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        el3.add(new CompoundTag().putShort("id", (short) 16).putShort("lvl", (short) 5).putByte("cursed", (byte) 1));
        d3.put("ench", el3);
        byte[] m3 = Legacy1710Serializer.encodeLegacy1710(0, JavaNbtMutf8.writeNamedCompound(d3));
        Map<String, ComponentEntry> map3 = indexEntries(m3);
        check(!map3.containsKey(ComponentInternBridge.KEY_ENCHANTMENTS), "extra-field ench falls back");
        check(map3.containsKey(ComponentInternBridge.KEY_CUSTOM_DATA), "extra-field ench in custom_data");

        // 4. Out-of-i16 enchantment ID/level preserved as TAG_INT.
        CompoundTag d4 = new CompoundTag();
        ListTag el4 = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        el4.add(new CompoundTag().putInt("id", 70000).putInt("lvl", 50000));
        d4.put("ench", el4);
        byte[] m4 = Legacy1710Serializer.encodeLegacy1710(0, JavaNbtMutf8.writeNamedCompound(d4));
        LegacyStack b4 = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, m4);
        CompoundTag ec4 = (CompoundTag) ((ListTag) JavaNbtMutf8.readNamedCompound(b4.tagNbt()).get("ench")).get(0);
        eq(ec4.get("id").tagId(), JavaNbtMutf8.TAG_INT, "out-of-i16 id stays TAG_INT");
        eq(((IntTag) ec4.get("id")).value(), 70000, "out-of-i16 id value");
        eq(((IntTag) ec4.get("lvl")).value(), 50000, "out-of-i16 lvl value");

        // 5. All 6 numeric Energy tag widths (verify sign-extension for ints, zero-extension for float!).
        Tag[] energies = new Tag[] {
            ByteTag.of((byte) -1),
            ShortTag.of((short) -5),
            IntTag.of(-12345),
            LongTag.of(9_000_000_000_000L),
            FloatTag.of(-1.5f),
            DoubleTag.of(-0.0d),
        };
        long[] expectedBits = new long[] {
            -1L,
            -5L,
            -12345L,
            9_000_000_000_000L,
            Integer.toUnsignedLong(Float.floatToRawIntBits(-1.5f)),
            Double.doubleToRawLongBits(-0.0d),
        };
        for (int i = 0; i < energies.length; i++) {
            byte[] raw = JavaNbtMutf8.writeNamedCompound(new CompoundTag().put("Energy", energies[i]));
            byte[] mcp = Legacy1710Serializer.encodeLegacy1710(0, raw);
            byte[] pl = indexEntries(mcp).get(ComponentInternBridge.KEY_ENERGY).payload();
            eq(pl.length, McComponentSerializers.ENERGY_TYPED_BYTES, "energy payload len 9 #" + i);
            eq(pl[0] & 0xFF, energies[i].tagId(), "energy tag byte #" + i);
            eq(ComponentInternBridge.getI64Le(pl, 1), expectedBits[i], "energy bits match Blood #" + i);
            LegacyStack back = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, mcp);
            Tag restored = JavaNbtMutf8.readNamedCompound(back.tagNbt()).get("Energy");
            check(energies[i].equals(restored), "energy tag exact round-trip #" + i);
        }

        // 6. Unbreakable: 0b preserved as TAG_BYTE(0).
        byte[] u0 = Legacy1710Serializer.encodeLegacy1710(
                0, JavaNbtMutf8.writeNamedCompound(new CompoundTag().putByte("Unbreakable", (byte) 0)));
        LegacyStack u0b = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, u0);
        eq(((ByteTag) JavaNbtMutf8.readNamedCompound(u0b.tagNbt()).get("Unbreakable")).value(), 0,
                "Unbreakable: 0b preserved");

        // 7. Empty / damage-only stacks.
        ComponentInternBridge bridge = new ComponentInternBridge();
        eq(bridge.internStack(LegacyStack.empty(PICKAXE_HASH, 1), Legacy1710Serializer.INSTANCE),
                ComponentInternBridge.META_ID_EMPTY, "empty legacy stack -> meta_id 0");
        byte[] emptyCompoundBytes = JavaNbtMutf8.writeNamedCompound(new CompoundTag());
        eq(bridge.internStack(new LegacyStack(PICKAXE_HASH, 1, 0, emptyCompoundBytes), Legacy1710Serializer.INSTANCE),
                ComponentInternBridge.META_ID_EMPTY, "empty compound legacy stack -> meta_id 0");
        byte[] dmgOnly = Legacy1710Serializer.encodeLegacy1710(42, null);
        LegacyStack dmgBack = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, dmgOnly);
        eq(dmgBack.damage(), 42, "damage-only restored");
        check(!dmgBack.hasTag(), "damage-only has no NBT bytes");
    }

    // -----------------------------------------------------------------------
    // 7. Diamond pickaxe cross-version round-trip & meta_id stability
    // -----------------------------------------------------------------------

    private static CompoundTag buildDiamondPickaxeNbt(boolean reversed) {
        CompoundTag disp = new CompoundTag();
        ListTag lore = ListTag.empty(JavaNbtMutf8.TAG_STRING);
        lore.add(StringTag.of("Forged in Marrow"));
        lore.add(StringTag.of("Tier V \uD83D\uDD25"));
        lore.add(StringTag.of("Null\u0000Safe"));
        if (reversed) {
            disp.putInt("MapColor", 0x112233);
            disp.putInt("color", 0x336699);
            disp.put("Lore", lore);
            disp.putString("Name", PICKAXE_NAME);
        } else {
            disp.putString("Name", PICKAXE_NAME);
            disp.put("Lore", lore);
            disp.putInt("color", 0x336699);
            disp.putInt("MapColor", 0x112233);
        }

        ListTag ench = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        CompoundTag eff = new CompoundTag().putShort("id", (short) 32).putShort("lvl", (short) 5);
        CompoundTag unb = new CompoundTag().putShort("id", (short) 34).putShort("lvl", (short) 3);
        if (reversed) {
            ench.add(unb).add(eff);
        } else {
            ench.add(eff).add(unb);
        }

        ListTag stored = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        stored.add(new CompoundTag().putString("id", "mymod:vein_miner").putShort("lvl", (short) 2));

        CompoundTag fluid = new CompoundTag();
        if (reversed) {
            fluid.putInt("Amount", 1000).putString("FluidName", "water");
        } else {
            fluid.putString("FluidName", "water").putInt("Amount", 1000);
        }

        CompoundTag bet = new CompoundTag().putString("id", "Chest").putInt("x", 12).putInt("y", 64);

        CompoundTag extra = new CompoundTag();
        if (reversed) {
            extra.putLong("z_ts", 9876543210L).putString("a_owner", "Alex");
        } else {
            extra.putString("a_owner", "Alex").putLong("z_ts", 9876543210L);
        }

        CompoundTag root = new CompoundTag();
        if (reversed) {
            root.put("CustomNested", extra);
            root.putInt("RepairCost", 7);
            root.put("BlockEntityTag", bet);
            root.put("Fluid", fluid);
            root.putInt("Energy", 12500);
            root.put("StoredEnchantments", stored);
            root.put("ench", ench);
            root.put("display", disp);
            root.putByte("Unbreakable", (byte) 1);
        } else {
            root.putByte("Unbreakable", (byte) 1);
            root.put("display", disp);
            root.put("ench", ench);
            root.put("StoredEnchantments", stored);
            root.putInt("Energy", 12500);
            root.put("Fluid", fluid);
            root.put("BlockEntityTag", bet);
            root.putInt("RepairCost", 7);
            root.put("CustomNested", extra);
        }
        return root;
    }

    private static void testDiamondPickaxeCrossVersionRoundTripAndOrderStability() throws Exception {
        byte[] nbtFwd = JavaNbtMutf8.writeNamedCompound(buildDiamondPickaxeNbt(false));
        byte[] nbtRev = JavaNbtMutf8.writeNamedCompound(buildDiamondPickaxeNbt(true));
        check(!Arrays.equals(nbtFwd, nbtRev), "raw unsorted 1.7.10 NBT differs between fwd and rev");

        LegacyStack legacyFwd = new LegacyStack(PICKAXE_HASH, 1, 47, nbtFwd);
        LegacyStack legacyRev = new LegacyStack(PICKAXE_HASH, 1, 47, nbtRev);

        ComponentInternBridge bridge = new ComponentInternBridge();
        int idLegacyFwd = bridge.internStack(legacyFwd, Legacy1710Serializer.INSTANCE);
        int idLegacyRev = bridge.internStack(legacyRev, Legacy1710Serializer.INSTANCE);
        check(ComponentInternBridge.isJvmMetaId(idLegacyFwd), "pickaxe gets valid JVM meta_id");
        eq(idLegacyFwd, idLegacyRev, "reversed 1.7.10 NBT yields identical meta_id");

        byte[] mcpA = bridge.lookupBytes(idLegacyFwd);
        Map<String, ComponentEntry> entries = indexEntries(mcpA);
        eq(entries.size(), 11, "all 11 mapped component keys present");

        // Verify exact custom_name UTF-8 bytes in MCP1 vs CESU-8 in 1.7.10 NBT.
        byte[] namePayload = entries.get(ComponentInternBridge.KEY_CUSTOM_NAME).payload();
        check(Arrays.equals(namePayload, PICKAXE_NAME.getBytes(StandardCharsets.UTF_8)),
                "MCP1 custom_name is standard UTF-8 (11 bytes)");
        eq(namePayload.length, 11, "UTF-8 length of PICKAXE_NAME is 11");
        check(containsSubarray(nbtFwd, new byte[] {
            (byte) 0xED, (byte) 0xA0, (byte) 0xBD, (byte) 0xED, (byte) 0xB4, (byte) 0xA5
        }), "1.7.10 NBT contains 6-byte CESU-8 fire emoji");
        check(containsSubarray(nbtFwd, new byte[] { (byte) 0xC0, (byte) 0x80 }),
                "1.7.10 NBT contains C0 80 NUL in lore");
        eq(McComponentSerializers.decodeEnergyI64(entries.get(ComponentInternBridge.KEY_ENERGY).payload()).longValue(),
                12500L, "energy decodes to 12500 FE");

        // MCP1 -> ModernStack -> MCP1 -> ComponentInternBridge.
        ModernStack modern = bridge.decodeStack(PICKAXE_HASH, 1, idLegacyFwd, ModernComponentSerializer.INSTANCE);
        check(modern != null, "decoded to ModernStack");
        eq(modern.patchEntries().size(), 11, "ModernStack has all 11 entries");
        check(IntTag.of(47).equals(modern.getEntry(ComponentInternBridge.KEY_DAMAGE).get()), "modern damage 47");
        check(StringTag.of(PICKAXE_NAME).equals(modern.getEntry(ComponentInternBridge.KEY_CUSTOM_NAME).get()),
                "modern custom_name matches");
        check(IntTag.of(0x336699).equals(modern.getEntry(ComponentInternBridge.KEY_DYED_COLOR).get()),
                "modern dyed_color matches");
        check(IntTag.of(12500).equals(modern.getEntry(ComponentInternBridge.KEY_ENERGY).get()),
                "modern energy preserves IntTag(12500)");

        byte[] mcpB = ModernComponentSerializer.INSTANCE.encodeComponents(modern);
        check(Arrays.equals(mcpA, mcpB), "Legacy -> MCP1 -> Modern -> MCP1 is bit-for-bit identical");
        int idModern = bridge.internStack(modern, ModernComponentSerializer.INSTANCE);
        eq(idModern, idLegacyFwd, "ModernStack re-interns to exact same meta_id");

        // Reverse entry insertion order in ModernStack -> identical MCP1 & meta_id.
        List<String> modernKeys = new ArrayList<String>(modern.patchEntries().keySet());
        Collections.reverse(modernKeys);
        Map<String, Optional<Object>> revModernMap = new LinkedHashMap<String, Optional<Object>>();
        for (String k : modernKeys) {
            revModernMap.put(k, modern.patchEntries().get(k));
        }
        // Also reverse the enchantment list order inside ModernStack.
        ListTag origEnch = (ListTag) modern.getEntry(ComponentInternBridge.KEY_ENCHANTMENTS).get();
        ListTag revEnch = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        revEnch.add(origEnch.get(1).deepCopy()).add(origEnch.get(0).deepCopy());
        revModernMap.put(ComponentInternBridge.KEY_ENCHANTMENTS, Optional.<Object>of(revEnch));
        ModernStack modernRev = ModernStack.ofEntries(PICKAXE_HASH, 1, revModernMap);
        byte[] mcpBRev = ModernComponentSerializer.INSTANCE.encodeComponents(modernRev);
        check(Arrays.equals(mcpA, mcpBRev), "reversed ModernStack produces identical MCP1");
        eq(bridge.internStack(modernRev, ModernComponentSerializer.INSTANCE), idLegacyFwd,
                "reversed ModernStack gets identical meta_id");

        // ModernStack -> MCP1 -> LegacyStack -> MCP1.
        LegacyStack legacyBack = bridge.decodeStack(PICKAXE_HASH, 1, idModern, Legacy1710Serializer.INSTANCE);
        check(legacyBack != null, "decoded back to LegacyStack");
        eq(legacyBack.damage(), 47, "restored damage 47");
        byte[] mcpC = Legacy1710Serializer.INSTANCE.encodeComponents(legacyBack);
        check(Arrays.equals(mcpA, mcpC), "full Legacy <-> MCP1 <-> Modern <-> MCP1 <-> Legacy is bit-identical");

        // Inspect restored 1.7.10 NBT directly: display has 4 merged keys (Name, Lore, color, MapColor).
        CompoundTag restoredRoot = JavaNbtMutf8.readNamedCompound(legacyBack.tagNbt());
        CompoundTag restoredDisp = (CompoundTag) restoredRoot.get("display");
        eq(restoredDisp.size(), 4, "restored display merges typed + extra MapColor");
        check(PICKAXE_NAME.equals(((StringTag) restoredDisp.get("Name")).value()), "restored display.Name");
        ListTag restoredLore = (ListTag) restoredDisp.get("Lore");
        eq(restoredLore.size(), 3, "restored lore count");
        check("Null\u0000Safe".equals(((StringTag) restoredLore.get(2)).value()), "restored lore NUL preserved");
        eq(((IntTag) restoredDisp.get("color")).value(), 0x336699, "restored display.color");
        eq(((IntTag) restoredDisp.get("MapColor")).value(), 0x112233, "restored display.MapColor");
        eq(((IntTag) restoredRoot.get("Energy")).value(), 12500, "restored Energy");
        eq(((ByteTag) restoredRoot.get("Unbreakable")).value(), 1, "restored Unbreakable");
        eq(((IntTag) restoredRoot.get("RepairCost")).value(), 7, "restored RepairCost");
        eq(((IntTag) ((CompoundTag) restoredRoot.get("Fluid")).get("Amount")).value(), 1000, "restored Fluid.Amount");
        eq(((IntTag) ((CompoundTag) restoredRoot.get("BlockEntityTag")).get("y")).value(), 64, "restored BET.y");
        eq(((LongTag) ((CompoundTag) restoredRoot.get("CustomNested")).get("z_ts")).value(), 9876543210L,
                "restored CustomNested.z_ts");

        // Second legacy round-trip yields identical NBT bytes.
        LegacyStack legacyBack2 = Legacy1710Serializer.toLegacy1710(PICKAXE_HASH, 1, mcpC);
        check(Arrays.equals(legacyBack.tagNbt(), legacyBack2.tagNbt()), "canonical 1.7.10 NBT bytes stable");
    }

    // -----------------------------------------------------------------------
    // 8. ModernComponentSerializer: !removed tombstones & enchantment formats
    // -----------------------------------------------------------------------

    private static void testModernTombstonesAndEnchantmentFormats() throws Exception {
        ComponentInternBridge bridge = new ComponentInternBridge();

        // Absent vs Optional.empty() (!removed) vs Optional.of("") (present-empty) -> 3 distinct meta_ids!
        ModernStack absent = ModernStack.empty(PICKAXE_HASH, 1);
        ModernStack removed = ModernStack.ofEntries(PICKAXE_HASH, 1, Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_NAME, Optional.<Object>empty()));
        ModernStack presentEmpty = ModernStack.ofEntries(PICKAXE_HASH, 1, Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_NAME, Optional.<Object>of(StringTag.of(""))));

        int idAbsent = bridge.internStack(absent, ModernComponentSerializer.INSTANCE);
        int idRemoved = bridge.internStack(removed, ModernComponentSerializer.INSTANCE);
        int idPresentEmpty = bridge.internStack(presentEmpty, ModernComponentSerializer.INSTANCE);
        eq(idAbsent, ComponentInternBridge.META_ID_EMPTY, "absent -> meta_id 0");
        check(idRemoved != 0 && idPresentEmpty != 0 && idRemoved != idPresentEmpty,
                "absent, removed, and present-empty get distinct meta_ids");

        // Inspect raw MCP1 entry flag byte for ENTRY_FLAG_REMOVED = 1 and payload_len = 0.
        byte[] remBytes = bridge.lookupBytes(idRemoved);
        eq(remBytes[12 + 10] & 0xFF, ComponentInternBridge.ENTRY_FLAG_REMOVED, "raw MCP1 ENTRY_FLAG_REMOVED = 1");
        eq(ByteBuffer.wrap(remBytes).order(ByteOrder.LITTLE_ENDIAN).getInt(12 + 12), 0,
                "raw MCP1 removed payload_len = 0");

        ModernStack decodedRem = bridge.decodeStack(PICKAXE_HASH, 1, idRemoved, ModernComponentSerializer.INSTANCE);
        check(decodedRem.isRemoved(ComponentInternBridge.KEY_CUSTOM_NAME), "decoded tombstone isRemoved");
        check(Optional.empty().equals(decodedRem.getEntry(ComponentInternBridge.KEY_CUSTOM_NAME)),
                "decoded tombstone is Optional.empty()");
        check(decodedRem.getEntry(ComponentInternBridge.KEY_DAMAGE) == null, "absent key returns null");

        ModernStack decodedPE = bridge.decodeStack(PICKAXE_HASH, 1, idPresentEmpty, ModernComponentSerializer.INSTANCE);
        check(decodedPE.isPresent(ComponentInternBridge.KEY_CUSTOM_NAME)
                && !decodedPE.isRemoved(ComponentInternBridge.KEY_CUSTOM_NAME), "present-empty is not removed");
        check(StringTag.of("").equals(decodedPE.getEntry(ComponentInternBridge.KEY_CUSTOM_NAME).get()),
                "present-empty value is empty StringTag");

        // Mixed present + !removed + modern-only + raw Blood payload in forward & reversed order.
        Map<String, Optional<Object>> fwd = new LinkedHashMap<String, Optional<Object>>();
        fwd.put(ComponentInternBridge.KEY_DAMAGE, Optional.<Object>of(Integer.valueOf(12)));
        fwd.put(ComponentInternBridge.KEY_ATTRIBUTE_MODIFIERS, Optional.<Object>empty());
        fwd.put(ComponentInternBridge.KEY_MAX_DAMAGE, Optional.<Object>empty());
        fwd.put(ComponentInternBridge.KEY_CUSTOM_MODEL_DATA, Optional.<Object>of(Integer.valueOf(77)));
        fwd.put(ComponentInternBridge.KEY_TRIM, Optional.<Object>of(
                new CompoundTag().putString("material", "minecraft:gold").putString("pattern", "minecraft:spire")));
        fwd.put("mymod:tier", Optional.<Object>of(RawPayload.of("gold".getBytes(StandardCharsets.UTF_8))));
        fwd.put(ComponentInternBridge.KEY_UNBREAKABLE, Optional.<Object>of(
                new CompoundTag().putByte("show_in_tooltip", (byte) 0)));
        fwd.put(ComponentInternBridge.KEY_DYED_COLOR, Optional.<Object>of(
                new CompoundTag().putInt("rgb", 0xABCDEF).putByte("show_in_tooltip", (byte) 0)));

        List<String> keys = new ArrayList<String>(fwd.keySet());
        Collections.reverse(keys);
        Map<String, Optional<Object>> rev = new LinkedHashMap<String, Optional<Object>>();
        for (String k : keys) {
            rev.put(k, fwd.get(k));
        }
        int idF = bridge.internStack(ModernStack.ofEntries(PICKAXE_HASH, 1, fwd), ModernComponentSerializer.INSTANCE);
        int idR = bridge.internStack(ModernStack.ofEntries(PICKAXE_HASH, 1, rev), ModernComponentSerializer.INSTANCE);
        eq(idF, idR, "mixed modern + tombstones reversed yields identical meta_id");

        ModernStack back = bridge.decodeStack(PICKAXE_HASH, 1, idF, ModernComponentSerializer.INSTANCE);
        check(back.isRemoved(ComponentInternBridge.KEY_ATTRIBUTE_MODIFIERS), "attribute_modifiers tombstone kept");
        check(back.isRemoved(ComponentInternBridge.KEY_MAX_DAMAGE), "max_damage tombstone kept");
        check(IntTag.of(77).equals(back.getEntry(ComponentInternBridge.KEY_CUSTOM_MODEL_DATA).get()),
                "custom_model_data kept");
        check(RawPayload.of("gold".getBytes(StandardCharsets.UTF_8))
                .equals(back.getEntry("mymod:tier").get()), "raw Blood payload preserved verbatim");
        check(new CompoundTag().putByte("show_in_tooltip", (byte) 0)
                .equals(back.getEntry(ComponentInternBridge.KEY_UNBREAKABLE).get()),
                "unbreakable compound show_in_tooltip=0 preserved");
        check(new CompoundTag().putInt("rgb", 0xABCDEF).putByte("show_in_tooltip", (byte) 0)
                .equals(back.getEntry(ComponentInternBridge.KEY_DYED_COLOR).get()),
                "dyed_color compound show_in_tooltip=0 preserved");

        // Legacy1710Serializer skips tombstones & unknown keys cleanly.
        LegacyStack leg = bridge.decodeStack(PICKAXE_HASH, 1, idF, Legacy1710Serializer.INSTANCE);
        eq(leg.damage(), 12, "legacy keeps damage from mixed modern patch");
        check(!leg.hasTag(), "legacy skips tombstones and non-1.7.10 keys");

        // Modern enchantment input formats: List<EnchantmentEntry>, 1.21.1 {levels:{...}}, 26.1.2 flat {...}.
        byte[] eEntries = ModernComponentSerializer.INSTANCE.encodeEntries(Collections.singletonMap(
                ComponentInternBridge.KEY_ENCHANTMENTS,
                Optional.<Object>of(Arrays.asList(
                        EnchantmentEntry.named("minecraft:unbreaking", 3),
                        EnchantmentEntry.named("minecraft:efficiency", 5)))));
        CompoundTag levels121 = new CompoundTag();
        levels121.put("levels", new CompoundTag()
                .putInt("minecraft:efficiency", 5)
                .putInt("minecraft:unbreaking", 3));
        byte[] e121 = ModernComponentSerializer.INSTANCE.encodeEntries(Collections.singletonMap(
                ComponentInternBridge.KEY_ENCHANTMENTS, Optional.<Object>of(levels121)));
        CompoundTag flat26 = new CompoundTag()
                .putInt("minecraft:unbreaking", 3)
                .putInt("minecraft:efficiency", 5);
        byte[] e26 = ModernComponentSerializer.INSTANCE.encodeEntries(Collections.singletonMap(
                ComponentInternBridge.KEY_ENCHANTMENTS, Optional.<Object>of(flat26)));
        check(Arrays.equals(eEntries, e121) && Arrays.equals(e121, e26),
                "all 3 modern enchantment formats produce identical canonical MCP1");
    }

    // -----------------------------------------------------------------------
    // 9. SymbolTable MethodHandle binding + custom NbtOpsCodec
    // -----------------------------------------------------------------------

    /** Synthetic obfuscated 1.21.1 ResourceLocation stand-in. */
    public static final class FakeResLoc {
        public final String value;

        private FakeResLoc(String value) {
            this.value = value;
        }

        public static FakeResLoc a(String s) {
            return (s == null || s.indexOf(':') <= 0) ? null : new FakeResLoc(s);
        }

        @Override
        public String toString() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof FakeResLoc) && value.equals(((FakeResLoc) o).value);
        }

        @Override
        public int hashCode() {
            return value.hashCode();
        }
    }

    /** Synthetic obfuscated 1.21.1 DataComponentType stand-in. */
    public static final class FakeCompType {
        public final String key;

        public FakeCompType(String key) {
            this.key = key;
        }

        @Override
        public String toString() {
            return key;
        }
    }

    /** Synthetic obfuscated 1.21.1 Registry stand-in. */
    public static final class FakeRegistry {
        private final Map<FakeCompType, FakeResLoc> toKey = new HashMap<FakeCompType, FakeResLoc>();
        private final Map<FakeResLoc, FakeCompType> toType = new HashMap<FakeResLoc, FakeCompType>();

        public FakeCompType register(String key) {
            FakeCompType t = new FakeCompType(key);
            FakeResLoc id = FakeResLoc.a(key);
            toKey.put(t, id);
            toType.put(id, t);
            return t;
        }

        public FakeResLoc b(Object value) {
            return toKey.get(value);
        }

        public Object a(FakeResLoc id) {
            return toType.get(id);
        }
    }

    /** Synthetic obfuscated 1.21.1 DataComponentPatch stand-in. */
    public static final class FakePatch {
        public static final FakePatch a = new FakePatch(Collections.<FakeCompType, Optional<?>>emptyMap());
        final Map<FakeCompType, Optional<?>> map;

        FakePatch(Map<FakeCompType, Optional<?>> map) {
            this.map = map;
        }

        public boolean d() {
            return map.isEmpty();
        }

        public Set<Map.Entry<FakeCompType, Optional<?>>> b() {
            return map.entrySet();
        }

        public static FakePatchBuilder c() {
            return new FakePatchBuilder();
        }
    }

    /** Synthetic obfuscated 1.21.1 DataComponentPatch$Builder stand-in. */
    public static final class FakePatchBuilder {
        private final Map<FakeCompType, Optional<?>> map = new LinkedHashMap<FakeCompType, Optional<?>>();

        public FakePatchBuilder a(FakeCompType type, Object value) {
            map.put(type, Optional.of(value));
            return this;
        }

        public FakePatchBuilder a(FakeCompType type) {
            map.put(type, Optional.empty());
            return this;
        }

        public FakePatch a() {
            return map.isEmpty() ? FakePatch.a : new FakePatch(new LinkedHashMap<FakeCompType, Optional<?>>(map));
        }
    }

    /** Synthetic obfuscated 1.21.1 ItemStack stand-in. */
    public static final class FakeItemStack {
        public final long itemHash;
        public final int count;
        public final FakePatch patch;

        public FakeItemStack(long itemHash, int count, FakePatch patch) {
            this.itemHash = itemHash;
            this.count = count;
            this.patch = patch;
        }

        public FakePatch d() {
            return patch;
        }
    }

    /** Custom host value object verifying MethodHandleNbtOpsCodec / NbtOpsCodec round-trips. */
    public static final class WrappedHostValue {
        public final String kind;
        public final Tag tag;

        public WrappedHostValue(String kind, Tag tag) {
            this.kind = kind;
            this.tag = tag;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof WrappedHostValue)) {
                return false;
            }
            WrappedHostValue other = (WrappedHostValue) o;
            return kind.equals(other.kind) && tag.equals(other.tag);
        }

        @Override
        public int hashCode() {
            return 31 * kind.hashCode() + tag.hashCode();
        }
    }

    public static byte[] fakeNbtOpsEncode(Object type, Object value) throws IOException {
        WrappedHostValue w = (WrappedHostValue) value;
        return JavaNbtMutf8.writeTagged(w.tag, true);
    }

    public static Object fakeNbtOpsDecode(Object type, byte[] tagged) throws IOException {
        FakeCompType t = (FakeCompType) type;
        Tag tag = JavaNbtMutf8.readTagged(tagged, 0, tagged.length, 32, 4096);
        return new WrappedHostValue(t.key, tag);
    }

    private static void testModernSymbolTableMethodHandleAndNbtOpsCodec() throws Exception {
        String pRes = FakeResLoc.class.getName().replace('.', '/');
        String pType = FakeCompType.class.getName().replace('.', '/');
        String pReg = FakeRegistry.class.getName().replace('.', '/');
        String pPatch = FakePatch.class.getName().replace('.', '/');
        String pBuilder = FakePatchBuilder.class.getName().replace('.', '/');
        String pStack = FakeItemStack.class.getName().replace('.', '/');

        List<MvEntry> mv = new ArrayList<MvEntry>();
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_RESOURCE_LOCATION, pRes, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE, pType, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_REGISTRY, pReg, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH, pPatch, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER, pBuilder, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_ITEM_STACK, pStack, "", SymbolTable.KIND_CLASS));

        mv.add(new MvEntry(
                "F\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tEMPTY",
                "a", "L" + pPatch + ";", SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_ITEM_STACK + "\tgetComponentsPatch\t()L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";",
                "d", "()L" + pPatch + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tisEmpty\t()Z",
                "d", "()Z", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tentrySet\t()Ljava/util/Set;",
                "b", "()Ljava/util/Set;", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tbuilder\t()L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                "c", "()L" + pBuilder + ";", SymbolTable.KIND_METHOD | SymbolTable.FLAG_STATIC));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tset\t(L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";Ljava/lang/Object;)L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                "a", "(L" + pType + ";Ljava/lang/Object;)L" + pBuilder + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tremove\t(L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";)L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                "a", "(L" + pType + ";)L" + pBuilder + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tbuild\t()L"
                        + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";",
                "a", "()L" + pPatch + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_REGISTRY + "\tgetKey\t(Ljava/lang/Object;)L"
                        + McComponentSerializers.MOJANG_RESOURCE_LOCATION + ";",
                "b", "(Ljava/lang/Object;)L" + pRes + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_REGISTRY + "\tget\t(L"
                        + McComponentSerializers.MOJANG_RESOURCE_LOCATION + ";)Ljava/lang/Object;",
                "a", "(L" + pRes + ";)Ljava/lang/Object;", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry(
                "M\t" + McComponentSerializers.MOJANG_RESOURCE_LOCATION + "\ttryParse\t(Ljava/lang/String;)L"
                        + McComponentSerializers.MOJANG_RESOURCE_LOCATION + ";",
                "a", "(Ljava/lang/String;)L" + pRes + ";", SymbolTable.KIND_METHOD | SymbolTable.FLAG_STATIC));

        SymbolTable symbols = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, mv));
        FakeRegistry registry = new FakeRegistry();
        FakeCompType tDamage = registry.register(ComponentInternBridge.KEY_DAMAGE);
        FakeCompType tName = registry.register(ComponentInternBridge.KEY_CUSTOM_NAME);
        FakeCompType tEnergy = registry.register(ComponentInternBridge.KEY_ENERGY);
        FakeCompType tAttr = registry.register(ComponentInternBridge.KEY_ATTRIBUTE_MODIFIERS);
        FakeCompType tEnch = registry.register(ComponentInternBridge.KEY_ENCHANTMENTS);

        ClassLoader cl = McComponentSerializersTest.class.getClassLoader();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        HostDiagRing diag = new HostDiagRing();

        ComponentTypeResolver resolver = SymbolTableComponentTypeResolver.bind121(symbols, cl, lookup, registry, diag);
        SymbolTablePatchBridge patchBridge = SymbolTablePatchBridge.bind(
                symbols, cl, lookup, resolver,
                new HostStackFactory() {
                    @Override
                    public Object createStack(long itemHash, int count, Object hostPatch) {
                        return new FakeItemStack(itemHash, count, (FakePatch) hostPatch);
                    }
                },
                diag);

        MethodHandle encMh = lookup.findStatic(
                McComponentSerializersTest.class, "fakeNbtOpsEncode",
                MethodType.methodType(byte[].class, Object.class, Object.class));
        MethodHandle decMh = lookup.findStatic(
                McComponentSerializersTest.class, "fakeNbtOpsDecode",
                MethodType.methodType(Object.class, Object.class, byte[].class));
        NbtOpsCodec codec = new MethodHandleNbtOpsCodec(resolver, encMh, decMh, diag);
        ModernComponentSerializer ser = new ModernComponentSerializer(codec, patchBridge, diag);

        ListTag enchList = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
        enchList.add(new CompoundTag().putInt("id", 32).putInt("lvl", 5));
        enchList.add(new CompoundTag().putInt("id", 34).putInt("lvl", 3));

        FakePatch hostPatch = FakePatch.c()
                .a(tDamage, new WrappedHostValue(tDamage.key, IntTag.of(47)))
                .a(tName, new WrappedHostValue(tName.key, StringTag.of(PICKAXE_NAME)))
                .a(tEnergy, new WrappedHostValue(tEnergy.key, IntTag.of(12500)))
                .a(tEnch, new WrappedHostValue(tEnch.key, enchList))
                .a(tAttr) // !removed tombstone
                .a();
        FakeItemStack hostStack = new FakeItemStack(PICKAXE_HASH, 1, hostPatch);

        ComponentInternBridge bridge = new ComponentInternBridge();
        int id = bridge.internStack(ModernStack.ofHostStack(PICKAXE_HASH, 1, hostStack), ser);
        check(ComponentInternBridge.isJvmMetaId(id), "host-backed ModernStack interned via SymbolTable MethodHandles");

        // Reversed insertion order on hostPatch yields identical meta_id.
        FakePatch hostPatchRev = FakePatch.c()
                .a(tAttr)
                .a(tEnch, new WrappedHostValue(tEnch.key, enchList))
                .a(tEnergy, new WrappedHostValue(tEnergy.key, IntTag.of(12500)))
                .a(tName, new WrappedHostValue(tName.key, StringTag.of(PICKAXE_NAME)))
                .a(tDamage, new WrappedHostValue(tDamage.key, IntTag.of(47)))
                .a();
        eq(bridge.internStack(ModernStack.ofHostPatch(PICKAXE_HASH, 1, hostPatchRev), ser), id,
                "reversed hostPatch yields identical meta_id");

        // Decode back into reconstructed FakeItemStack + FakePatch.
        ModernStack decoded = bridge.decodeStack(PICKAXE_HASH, 1, id, ser);
        check(decoded != null && decoded.hostStack() instanceof FakeItemStack, "hostStack reconstructed");
        FakeItemStack rebuilt = (FakeItemStack) decoded.hostStack();
        eq(rebuilt.itemHash, PICKAXE_HASH, "rebuilt host itemHash");
        eq(rebuilt.count, 1, "rebuilt host count");
        check(Optional.empty().equals(rebuilt.patch.map.get(tAttr)), "rebuilt hostPatch preserves Optional.empty()");
        check(new WrappedHostValue(tName.key, StringTag.of(PICKAXE_NAME))
                .equals(rebuilt.patch.map.get(tName).get()), "rebuilt hostPatch preserves custom NbtOps value");
        check(new WrappedHostValue(tEnergy.key, IntTag.of(12500))
                .equals(rebuilt.patch.map.get(tEnergy).get()), "rebuilt hostPatch preserves 12500 FE");

        // Empty host stack -> meta_id 0, decode -> FakePatch.a singleton.
        eq(bridge.internStack(ModernStack.ofHostStack(PICKAXE_HASH, 1, new FakeItemStack(PICKAXE_HASH, 1, FakePatch.a)), ser),
                ComponentInternBridge.META_ID_EMPTY, "empty hostStack -> meta_id 0");
        ModernStack emptyDec = bridge.decodeStack(PICKAXE_HASH, 1, 0, ser);
        check(emptyDec.hostPatch() == FakePatch.a, "empty decode returns DataComponentPatch.EMPTY singleton");

        // Identity-mode 26.1.2 SymbolTable missing Minecraft classes fails cleanly with Mojang name.
        SymbolTable id26 = SymbolTable.identity(SymbolTable.MC_26_1_2);
        boolean threwMissing = false;
        try {
            SymbolTablePatchBridge.bind(id26, cl, lookup, resolver, null, diag);
        } catch (IllegalStateException expected) {
            threwMissing = expected.getMessage().contains("ItemStack");
        }
        check(threwMissing, "missing 26.1.2 class throws clear IllegalStateException");
    }

    // -----------------------------------------------------------------------

    private static SymbolTable buildFakeModernSymbols(int mcCode) {
        String pRes = FakeResLoc.class.getName().replace('.', '/');
        String pType = FakeCompType.class.getName().replace('.', '/');
        String pReg = FakeRegistry.class.getName().replace('.', '/');
        String pPatch = FakePatch.class.getName().replace('.', '/');
        String pBuilder = FakePatchBuilder.class.getName().replace('.', '/');
        String pStack = FakeItemStack.class.getName().replace('.', '/');
        List<MvEntry> mv = new ArrayList<MvEntry>();
        String idMojang = mcCode >= SymbolTable.MC_26_1_2
                ? McComponentSerializers.MOJANG_IDENTIFIER
                : McComponentSerializers.MOJANG_RESOURCE_LOCATION;
        mv.add(new MvEntry("C\t" + idMojang, pRes, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE, pType, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_REGISTRY, pReg, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH, pPatch, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER, pBuilder, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("C\t" + McComponentSerializers.MOJANG_ITEM_STACK, pStack, "", SymbolTable.KIND_CLASS));
        mv.add(new MvEntry("F\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tEMPTY", "a", "L" + pPatch + ";", SymbolTable.KIND_FIELD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_ITEM_STACK + "\tgetComponentsPatch\t()L" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";", "d", "()L" + pPatch + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tisEmpty\t()Z", "d", "()Z", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tentrySet\t()Ljava/util/Set;", "b", "()Ljava/util/Set;", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + "\tbuilder\t()L" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";", "c", "()L" + pBuilder + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tset\t(L" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";Ljava/lang/Object;)L" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";", "a", "(L" + pType + ";Ljava/lang/Object;)L" + pBuilder + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tremove\t(L" + McComponentSerializers.MOJANG_DATA_COMPONENT_TYPE + ";)L" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";", "a", "(L" + pType + ";)L" + pBuilder + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH_BUILDER + "\tbuild\t()L" + McComponentSerializers.MOJANG_DATA_COMPONENT_PATCH + ";", "a", "()L" + pPatch + ";", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_REGISTRY + "\tgetKey\t(Ljava/lang/Object;)L" + idMojang + ";", "b", "(Ljava/lang/Object;)L" + pRes + ";", SymbolTable.KIND_METHOD));
        String lookupMethod = mcCode >= SymbolTable.MC_26_1_2 ? "getValue" : "get";
        mv.add(new MvEntry("M\t" + McComponentSerializers.MOJANG_REGISTRY + "\t" + lookupMethod + "\t(L" + idMojang + ";)Ljava/lang/Object;", "a", "(L" + pRes + ";)Ljava/lang/Object;", SymbolTable.KIND_METHOD));
        mv.add(new MvEntry("M\t" + idMojang + "\ttryParse\t(Ljava/lang/String;)L" + idMojang + ";", "a", "(Ljava/lang/String;)L" + pRes + ";", SymbolTable.KIND_METHOD));
        return SymbolTable.parse(SyntheticMvmap.encode(mcCode, mv));
    }

    private static void testModernHostPatchScalarTypesAndNoTagLeak() throws Exception {
        ClassLoader cl = McComponentSerializersTest.class.getClassLoader();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        HostDiagRing diag = new HostDiagRing();

        SymbolTable sym21 = buildFakeModernSymbols(SymbolTable.MC_1_21_1);
        FakeRegistry reg21 = new FakeRegistry();
        FakeCompType tDamage = reg21.register(ComponentInternBridge.KEY_DAMAGE);
        FakeCompType tMaxDamage = reg21.register(ComponentInternBridge.KEY_MAX_DAMAGE);
        FakeCompType tMaxStack = reg21.register("minecraft:max_stack_size");
        FakeCompType tRepair = reg21.register("minecraft:repair_cost");
        FakeCompType tOminous = reg21.register("minecraft:ominous_bottle_amplifier");
        FakeCompType tGlint = reg21.register("minecraft:enchantment_glint_override");
        FakeCompType tMinCharge = reg21.register("minecraft:minimum_attack_charge");
        reg21.register("minecraft:potion_duration_scale");
        FakeCompType tCustomData = reg21.register(ComponentInternBridge.KEY_CUSTOM_DATA);
        FakeCompType tRarity = reg21.register("minecraft:rarity");

        ComponentTypeResolver res21 = SymbolTableComponentTypeResolver.bind121(sym21, cl, lookup, reg21, diag);
        SymbolTablePatchBridge pb21 = SymbolTablePatchBridge.bind(
                sym21, cl, lookup, res21,
                new HostStackFactory() {
                    @Override
                    public Object createStack(long itemHash, int count, Object hostPatch) {
                        return new FakeItemStack(itemHash, count, (FakePatch) hostPatch);
                    }
                },
                diag);

        // Damaged tool with scalar components round-trips through NbtOpsCodec.DEFAULT to boxed Java primitives (N1).
        ModernComponentSerializer ser21 = new ModernComponentSerializer(NbtOpsCodec.DEFAULT, pb21, diag);
        FakePatch inPatch = FakePatch.c()
                .a(tDamage, Integer.valueOf(47))
                .a(tMaxDamage, Integer.valueOf(1561))
                .a(tMaxStack, Integer.valueOf(1))
                .a(tRepair, Integer.valueOf(3))
                .a(tOminous, Integer.valueOf(2))
                .a(tGlint, Boolean.TRUE)
                .a(tMinCharge, Float.valueOf(0.5f))
                .a();
        ComponentInternBridge cib = new ComponentInternBridge();
        int metaId = cib.internStack(ModernStack.ofHostStack(PICKAXE_HASH, 1, new FakeItemStack(PICKAXE_HASH, 1, inPatch)), ser21);
        check(metaId != ComponentInternBridge.META_ID_EMPTY, "N1 damaged tool interned");

        ModernStack dec = cib.decodeStack(PICKAXE_HASH, 1, metaId, ser21);
        check(dec != null && dec.hostStack() instanceof FakeItemStack, "N1 damaged tool decoded");
        FakePatch outPatch = ((FakeItemStack) dec.hostStack()).patch;
        Object dmgVal = outPatch.map.get(tDamage).get();
        check(dmgVal instanceof Integer, "N1 damage is java.lang.Integer, not IntTag (got " + dmgVal.getClass().getName() + ")");
        check(!(dmgVal instanceof Tag), "N1 damage is not a Marrow Tag");
        eq(((Integer) dmgVal).intValue(), 47, "N1 damage value == 47");
        check(Integer.valueOf(1561).equals(outPatch.map.get(tMaxDamage).get()), "N1 max_damage is Integer(1561)");
        check(Integer.valueOf(1).equals(outPatch.map.get(tMaxStack).get()), "N1 max_stack_size is Integer(1)");
        check(Integer.valueOf(3).equals(outPatch.map.get(tRepair).get()), "N1 repair_cost is Integer(3)");
        check(Integer.valueOf(2).equals(outPatch.map.get(tOminous).get()), "N1 ominous_bottle_amplifier 1.21.1 is Integer(2)");
        check(Boolean.TRUE.equals(outPatch.map.get(tGlint).get()), "N1 enchantment_glint_override is Boolean.TRUE");
        check(Float.valueOf(0.5f).equals(outPatch.map.get(tMinCharge).get()), "N1 minimum_attack_charge is Float(0.5f)");

        // Decoded ModernStack.patchEntries() also exposes boxed Integer, not IntTag.
        check(dec.getEntry(ComponentInternBridge.KEY_DAMAGE).get() instanceof Integer, "N1 entry map damage is Integer");

        // On 26.1.2 without DFU, ominous_bottle_amplifier is a record wrapper, so scalar decode must fail closed.
        SymbolTable sym26 = buildFakeModernSymbols(SymbolTable.MC_26_1_2);
        FakeRegistry reg26 = new FakeRegistry();
        reg26.register("minecraft:ominous_bottle_amplifier");
        ComponentTypeResolver res26 = SymbolTableComponentTypeResolver.bind26(sym26, cl, lookup, reg26, diag);
        SymbolTablePatchBridge pb26 = SymbolTablePatchBridge.bind(sym26, cl, lookup, res26, null, diag);
        ModernComponentSerializer ser26 = new ModernComponentSerializer(NbtOpsCodec.DEFAULT, pb26, diag);
        byte[] ominousMcp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present("minecraft:ominous_bottle_amplifier", JavaNbtMutf8.writeTagged(IntTag.of(2), true))));
        check(ser26.decodeStack(PICKAXE_HASH, 1, 1, ominousMcp) == null,
                "N1 26.1.2 ominous_bottle_amplifier without DFU fails closed");

        // Direct buildPatch refuses any Marrow Tag or RawPayload.
        Object[] forbidden = new Object[] {
                IntTag.of(12), ByteTag.of(true), StringTag.of("rare"),
                new CompoundTag(), RawPayload.of(new byte[] { 1, 2 })
        };
        for (int i = 0; i < forbidden.length; i++) {
            boolean rejected = false;
            try {
                pb21.buildPatch(Collections.singletonMap(
                        ComponentInternBridge.KEY_DAMAGE, Optional.<Object>of(forbidden[i])));
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check(rejected, "N1 SymbolTablePatchBridge.buildPatch rejects " + forbidden[i].getClass().getSimpleName());
        }

        // Non-scalar components without DFU fail closed rather than inserting Marrow Tag into builder.
        byte[] customMcp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA,
                        JavaNbtMutf8.writeNamedCompound(new CompoundTag().putInt("k", 1)))));
        check(ser21.decodeStack(PICKAXE_HASH, 1, 2, customMcp) == null, "N1 custom_data without DFU fails closed");
        byte[] rarityMcp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present("minecraft:rarity", JavaNbtMutf8.writeTagged(StringTag.of("rare"), true))));
        check(ser21.decodeStack(PICKAXE_HASH, 1, 3, rarityMcp) == null, "N1 rarity without DFU fails closed");
        check(tCustomData != null && tRarity != null, "N1 fake non-scalar types registered");

        // Out-of-range and non-finite host scalars fail closed on the host-patch boundary.
        byte[][] badScalars = new byte[][] {
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(-1)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:repair_cost", JavaNbtMutf8.writeTagged(IntTag.of(-1), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present(ComponentInternBridge.KEY_MAX_DAMAGE, JavaNbtMutf8.writeTagged(IntTag.of(0), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:max_stack_size", JavaNbtMutf8.writeTagged(IntTag.of(0), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:max_stack_size", JavaNbtMutf8.writeTagged(IntTag.of(100), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:ominous_bottle_amplifier", JavaNbtMutf8.writeTagged(IntTag.of(5), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:minimum_attack_charge", JavaNbtMutf8.writeTagged(FloatTag.of(Float.NaN), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:minimum_attack_charge", JavaNbtMutf8.writeTagged(FloatTag.of(1.5f), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:potion_duration_scale", JavaNbtMutf8.writeTagged(FloatTag.of(Float.POSITIVE_INFINITY), true)))),
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                        ComponentEntry.present("minecraft:potion_duration_scale", JavaNbtMutf8.writeTagged(FloatTag.of(-0.1f), true))))
        };
        for (int i = 0; i < badScalars.length; i++) {
            check(ser21.decodeStack(PICKAXE_HASH, 1, i + 10, badScalars[i]) == null,
                    "bad host scalar #" + i + " rejected fail-closed");
        }

        // Exponential shared-reference DAG list rejected via node-count cap (no OOM).
        ModernComponentSerializer unbound = new ModernComponentSerializer(NbtOpsCodec.DEFAULT, null, diag);
        List<Object> dag = Collections.<Object>singletonList(Integer.valueOf(1));
        for (int i = 0; i < 24; i++) {
            dag = Arrays.<Object>asList(dag, dag);
        }
        boolean threwDag = false;
        try {
            unbound.encodeEntries(Collections.singletonMap("mymod:dag", Optional.<Object>of(dag)));
        } catch (IllegalArgumentException expected) {
            threwDag = true;
        }
        check(threwDag, "exponential DAG list rejected by node cap");

        // Oversized entry map fails fast before encoding.
        Map<String, Optional<Object>> tooMany = new LinkedHashMap<String, Optional<Object>>(1030);
        for (int i = 0; i <= ComponentInternBridge.MAX_PATCH_ENTRIES; i++) {
            tooMany.put("mymod:k" + i, Optional.<Object>empty());
        }
        boolean threwCap = false;
        try {
            unbound.encodeEntries(tooMany);
        } catch (IllegalArgumentException expected) {
            threwCap = true;
        }
        check(threwCap, "encodeEntries rejects > MAX_PATCH_ENTRIES");

        // Oversized enchantment list (virtual nCopies) fails closed without huge allocation.
        boolean threwEnch = false;
        try {
            List<EnchantmentEntry> hugeEnch = Collections.nCopies(
                    ComponentInternBridge.MAX_ENCHANTMENTS + 1, EnchantmentEntry.named("minecraft:sharpness", 1));
            unbound.encodeEntries(Collections.singletonMap(
                    ComponentInternBridge.KEY_ENCHANTMENTS, Optional.<Object>of(hugeEnch)));
        } catch (IllegalArgumentException expected) {
            threwEnch = true;
        }
        check(threwEnch, "oversized enchantment list rejected");

        // ModernStack equals/hashCode agreement for array values.
        ModernStack sa = ModernStack.ofEntries(PICKAXE_HASH, 1,
                Collections.singletonMap("mymod:raw", Optional.<Object>of(new byte[] { 1, 2, 3 })));
        ModernStack sb = ModernStack.ofEntries(PICKAXE_HASH, 1,
                Collections.singletonMap("mymod:raw", Optional.<Object>of(new byte[] { 1, 2, 3 })));
        check(sa.equals(sb) && sa.hashCode() == sb.hashCode(), "ModernStack equals/hashCode match for byte[]");

        // Without HostPatchBridge, decodeStack populates patchEntries and leaves host objects null.
        byte[] okDmg = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(5))));
        ModernStack dataOnly = unbound.decodeStack(PICKAXE_HASH, 1, 1, okDmg);
        check(dataOnly != null && dataOnly.hostPatch() == null && dataOnly.hostStack() == null
                && dataOnly.isPresent(ComponentInternBridge.KEY_DAMAGE),
                "unbound ModernComponentSerializer decodes entries with null host objects");
    }

    private static void expectEncodeIae(
            ModernComponentSerializer ser, Map<String, Optional<Object>> entries, String label) {
        boolean threw = false;
        try {
            ser.encodeEntries(entries);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, label);
    }

    private static void expectDfuNbtFormat(Object value, int maxBytes, String label) {
        boolean threw = false;
        try {
            McComponentSerializers.DfuCodecSupport.dfuJavaToTag(
                    value, 0, McComponentSerializers.NbtBudget.forMaxBytes(maxBytes));
        } catch (NbtFormatException expected) {
            threw = true;
        }
        check(threw, label);
    }

    // Sizes follow the NBT payload layout: a length of 4 bytes plus the elements, 5 bytes for a list header,
    // and 1 + 2 + key + value + 1 bytes for a compound with one entry.
    private static void testValueByteBudgetIsExact() throws Exception {
        Object[][] sized = {
            { new byte[10], Integer.valueOf(14) },
            { new int[10], Integer.valueOf(44) },
            { new long[10], Integer.valueOf(84) },
            { ByteArrayTag.of(new byte[10]), Integer.valueOf(14) },
            { IntArrayTag.of(new int[10]), Integer.valueOf(44) },
            { LongArrayTag.of(new long[10]), Integer.valueOf(84) },
            { "\u0000a\u00E9\u20AC", Integer.valueOf(2 + 2 + 1 + 2 + 3) },
            { Arrays.asList(Integer.valueOf(1), Integer.valueOf(2)), Integer.valueOf(5 + 8) },
            { Collections.singletonMap("key", Long.valueOf(1L)), Integer.valueOf(1 + 1 + 2 + 3 + 8) },
        };
        for (int i = 0; i < sized.length; i++) {
            int bytes = ((Integer) sized[i][1]).intValue();
            McComponentSerializers.NbtBudget budget = McComponentSerializers.NbtBudget.forMaxBytes(bytes);
            McComponentSerializers.DfuCodecSupport.dfuJavaToTag(sized[i][0], 0, budget);
            eq(budget.remainingBytes(), 0L, "value #" + i + " uses its exact NBT size");
            expectDfuNbtFormat(sized[i][0], bytes - 1, "value #" + i + " is refused one byte short");
        }

        Object nestedLists = Integer.valueOf(1);
        Object nestedMaps = Integer.valueOf(1);
        for (int depth = 0; depth < JavaNbtMutf8.DEFAULT_MAX_DEPTH; depth++) {
            nestedLists = Collections.singletonList(nestedLists);
            nestedMaps = Collections.singletonMap("k", nestedMaps);
        }
        McComponentSerializers.NbtBudget roomy = McComponentSerializers.NbtBudget.forMaxBytes(65_536);
        check(McComponentSerializers.DfuCodecSupport.dfuJavaToTag(nestedLists, 0, roomy) != null,
                "lists nested to the depth cap are allowed");
        check(McComponentSerializers.DfuCodecSupport.dfuJavaToTag(nestedMaps, 0, roomy) != null,
                "maps nested to the depth cap are allowed");
        expectDfuNbtFormat(Collections.singletonList(nestedLists), 65_536, "lists nested past the depth cap");
        expectDfuNbtFormat(Collections.singletonMap("k", nestedMaps), 65_536, "maps nested past the depth cap");
    }

    private static void testCumulativeByteBudgetAndPrebuiltTagTraversal() throws Exception {
        HostDiagRing diag = new HostDiagRing();
        ModernComponentSerializer ser = new ModernComponentSerializer(NbtOpsCodec.DEFAULT, null, diag);

        // 1,024 shared references to one 1 MiB byte[] fail immediately (no 1 GiB allocation).
        byte[] oneMib = new byte[ComponentInternBridge.MAX_PATCH_BYTES];
        List<byte[]> shared1GiB = Collections.nCopies(1024, oneMib);
        expectEncodeIae(ser, Collections.singletonMap("mymod:bytes", Optional.<Object>of(shared1GiB)),
                "1024x shared 1 MiB byte[] rejected without copying 1 GiB");
        boolean threwDefaultBytes = false;
        try {
            NbtOpsCodec.DEFAULT.encodeToNbt("mymod:bytes", shared1GiB);
        } catch (NbtFormatException expected) {
            threwDefaultBytes = true;
        }
        check(threwDefaultBytes, "DefaultNbtOpsCodec rejects 1024x shared 1 MiB byte[]");

        // Shared int[], long[], and String exceeding MAX_PATCH_BYTES fail fast.
        expectEncodeIae(ser, Collections.singletonMap("mymod:ints",
                Optional.<Object>of(Collections.nCopies(1024, new int[262_144]))),
                "1024x shared 1 MiB int[] rejected");
        expectEncodeIae(ser, Collections.singletonMap("mymod:longs",
                Optional.<Object>of(Collections.nCopies(1024, new long[131_072]))),
                "1024x shared 1 MiB long[] rejected");
        char[] bigChars = new char[4096];
        Arrays.fill(bigChars, 'a');
        String fourKibStr = new String(bigChars);
        expectEncodeIae(ser, Collections.singletonMap("mymod:strs",
                Optional.<Object>of(Collections.nCopies(512, fourKibStr))),
                "512x shared 4 KiB String (2 MiB) rejected");
        expectEncodeIae(ser, Collections.singletonMap("mymod:smallbytes",
                Optional.<Object>of(Collections.nCopies(512, new byte[4096]))),
                "512x shared 4 KiB byte[] (2 MiB) rejected");
        byte[] okSmall = ser.encodeEntries(Collections.singletonMap("mymod:smallbytes",
                Optional.<Object>of(Collections.nCopies(2, new byte[4096]))));
        check(okSmall != null && okSmall.length > 8192, "2x shared 4 KiB byte[] succeeds");

        // Cumulative byte budget across multiple entries and RawPayload values.
        byte[] halfMib = new byte[500_000];
        Map<String, Optional<Object>> multiEntry = new LinkedHashMap<String, Optional<Object>>();
        multiEntry.put("mymod:a", Optional.<Object>of(halfMib));
        multiEntry.put("mymod:b", Optional.<Object>of(halfMib));
        multiEntry.put("mymod:c", Optional.<Object>of(halfMib));
        expectEncodeIae(ser, multiEntry, "3x 500 KB entries exceed MAX_PATCH_BYTES");

        RawPayload raw600k = RawPayload.of(new byte[600_000]);
        Map<String, Optional<Object>> multiRaw = new LinkedHashMap<String, Optional<Object>>();
        multiRaw.put("mymod:ra", Optional.<Object>of(raw600k));
        multiRaw.put("mymod:rb", Optional.<Object>of(raw600k));
        expectEncodeIae(ser, multiRaw, "2x 600 KB RawPayload entries exceed MAX_PATCH_BYTES");

        // DfuCodecSupport cumulative budgets for ByteBuffer, IntStream, and LongStream.
        ByteBuffer oneMibBuf = ByteBuffer.allocate(ComponentInternBridge.MAX_PATCH_BYTES);
        expectDfuNbtFormat(Collections.nCopies(1024, oneMibBuf), ComponentInternBridge.MAX_PATCH_BYTES,
                "DFU rejects 1024x shared 1 MiB ByteBuffer");
        ByteBuffer fourKibBuf = ByteBuffer.allocate(4096);
        expectDfuNbtFormat(Collections.nCopies(512, fourKibBuf), ComponentInternBridge.MAX_PATCH_BYTES,
                "DFU rejects 512x shared 4 KiB ByteBuffer");
        List<Object> twoIntStreams = Arrays.<Object>asList(IntStream.range(0, 200_000), IntStream.range(0, 200_000));
        expectDfuNbtFormat(twoIntStreams, ComponentInternBridge.MAX_PATCH_BYTES,
                "DFU rejects cumulative IntStream > MAX_PATCH_BYTES");
        List<Object> twoLongStreams = Arrays.<Object>asList(LongStream.range(0, 100_000), LongStream.range(0, 100_000));
        expectDfuNbtFormat(twoLongStreams, ComponentInternBridge.MAX_PATCH_BYTES,
                "DFU rejects cumulative LongStream > MAX_PATCH_BYTES");

        // Prebuilt CompoundTag with 4,096 children (4,097 total nodes) fails DefaultNbtOpsCodec and custom codec.
        CompoundTag exact4095 = new CompoundTag();
        for (int i = 0; i < 4095; i++) {
            exact4095.putByte("k" + i, (byte) 1);
        }
        byte[] ok4095 = ser.encodeEntries(Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_DATA, Optional.<Object>of(exact4095)));
        Map<String, Optional<Object>> dec4095 = ser.decodeEntries(ok4095);
        check(dec4095 != null && dec4095.get(ComponentInternBridge.KEY_CUSTOM_DATA).isPresent(),
                "4,095-child custom_data CompoundTag (4,096 nodes) encodes and round-trips");

        CompoundTag over4096 = new CompoundTag();
        for (int i = 0; i < 4096; i++) {
            over4096.putByte("k" + i, (byte) 1);
        }
        expectEncodeIae(ser, Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_DATA, Optional.<Object>of(over4096)),
                "4,096-child custom_data CompoundTag (4,097 nodes) rejected via DefaultNbtOpsCodec");

        ModernComponentSerializer customSer = new ModernComponentSerializer(new NbtOpsCodec() {
            @Override public Tag encodeToNbt(String keyId, Object value) { return (Tag) value; }
            @Override public Object decodeFromNbt(String keyId, Tag tag) { return tag; }
        }, null, diag);
        expectEncodeIae(customSer, Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_DATA, Optional.<Object>of(over4096)),
                "4,096-child custom_data CompoundTag rejected via custom NbtOpsCodec");

        // Prebuilt DAG (2x shared 2,048-child CompoundTag = 4,099 nodes), depth 33, and shared prebuilt ByteArrayTag.
        CompoundTag half = new CompoundTag();
        for (int i = 0; i < 2048; i++) {
            half.putByte("h" + i, (byte) 1);
        }
        expectEncodeIae(ser, Collections.singletonMap("mymod:dagtag",
                Optional.<Object>of(Arrays.<Object>asList(half, half))),
                "shared prebuilt CompoundTag DAG counts every occurrence");

        CompoundTag deep = new CompoundTag();
        CompoundTag cursor = deep;
        for (int i = 0; i < JavaNbtMutf8.DEFAULT_MAX_DEPTH; i++) {
            CompoundTag next = new CompoundTag();
            cursor.put("n", next);
            cursor = next;
        }
        expectEncodeIae(ser, Collections.singletonMap(
                ComponentInternBridge.KEY_CUSTOM_DATA, Optional.<Object>of(deep)),
                "prebuilt CompoundTag exceeding DEFAULT_MAX_DEPTH rejected");

        ByteArrayTag bat4k = ByteArrayTag.of(new byte[4096]);
        ListTag listBat = ListTag.of(JavaNbtMutf8.TAG_BYTE_ARRAY, Collections.nCopies(512, bat4k));
        expectEncodeIae(ser, Collections.singletonMap("mymod:batlist", Optional.<Object>of(listBat)),
                "prebuilt ListTag of 512x shared 4 KiB ByteArrayTag rejected");

        // Exact framing boundary for minecraft:custom_data compound with single byte[].
        String ck = ComponentInternBridge.KEY_CUSTOM_DATA;
        int overhead = ComponentInternBridge.PATCH_HEADER_BYTES
                + ComponentInternBridge.PATCH_ENTRY_HEADER_BYTES
                + ck.length()
                + 3 // named compound header (TAG_COMPOUND + empty root name len)
                + 1 // child tagId (TAG_BYTE_ARRAY)
                + 3 // child key "b" (2-byte len + 1)
                + 4 // byte array length prefix
                + 1; // trailing TAG_END
        int maxArr = ComponentInternBridge.MAX_PATCH_BYTES - overhead;
        CompoundTag exactFit = new CompoundTag();
        exactFit.putByteArray("b", new byte[maxArr]);
        byte[] fitBytes = ser.encodeEntries(Collections.singletonMap(ck, Optional.<Object>of(exactFit)));
        eq(fitBytes.length, ComponentInternBridge.MAX_PATCH_BYTES, "exact MAX_PATCH_BYTES custom_data fits");
        CompoundTag oneOver = new CompoundTag();
        oneOver.putByteArray("b", new byte[maxArr + 1]);
        expectEncodeIae(ser, Collections.singletonMap(ck, Optional.<Object>of(oneOver)),
                "MAX_PATCH_BYTES + 1 custom_data rejected");
    }

    // 10. Failure paths and fail-closed behavior
    // -----------------------------------------------------------------------

    private static void testFailurePathsAndFailClosedBehavior() {
        HostDiagRing diag = new HostDiagRing();
        Legacy1710Serializer legacy = new Legacy1710Serializer(diag);
        ModernComponentSerializer modern = new ModernComponentSerializer(NbtOpsCodec.DEFAULT, null, diag);
        ComponentInternBridge bridge = new ComponentInternBridge();

        // Corrupt 1.7.10 NBT -> null from fromLegacy1710/encodeLegacy1710, IllegalArgumentException from encodeComponents.
        byte[] badNbt = new byte[] { 0x0A, 0x00, (byte) 0xFF };
        check(Legacy1710Serializer.fromLegacy1710(0, badNbt) == null, "fromLegacy1710 returns null on corrupt NBT");
        check(Legacy1710Serializer.encodeLegacy1710(0, badNbt) == null, "encodeLegacy1710 returns null on corrupt NBT");
        boolean threw = false;
        try {
            bridge.internStack(new LegacyStack(PICKAXE_HASH, 1, 5, badNbt), legacy);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "internStack throws on corrupt 1.7.10 NBT instead of stripping to META_ID_EMPTY");

        // Malformed strict-key payload in MCP1 -> ModernComponentSerializer.decodeStack returns null.
        byte[] badDamageMcp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_DAMAGE, new byte[] { 1, 2 })));
        check(modern.decodeStack(PICKAXE_HASH, 1, 1, badDamageMcp) == null,
                "modern decodeStack fails closed on truncated minecraft:damage");

        byte[] badCustomDataMcp = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, badNbt)));
        check(modern.decodeStack(PICKAXE_HASH, 1, 1, badCustomDataMcp) == null,
                "modern decodeStack fails closed on corrupt minecraft:custom_data");

        byte[] badUtf8Name = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME, new byte[] { (byte) 0xFF })));
        check(modern.decodeStack(PICKAXE_HASH, 1, 1, badUtf8Name) == null,
                "modern decodeStack fails closed on invalid UTF-8 custom_name");

        // Unsupported host object in DefaultNbtOpsCodec -> throws IllegalArgumentException.
        boolean threwObj = false;
        try {
            modern.encodeEntries(Collections.singletonMap(
                    "mymod:opaque", Optional.<Object>of(new Object())));
        } catch (IllegalArgumentException expected) {
            threwObj = true;
        }
        check(threwObj, "unsupported object rejected fail-closed");
        expectEncodeIae(modern, Collections.singletonMap("", Optional.<Object>of(IntTag.of(1))),
                "a component without a name is refused instead of dropped");

        // Host-backed ModernStack without HostPatchBridge -> throws IllegalStateException.
        boolean threwBridge = false;
        try {
            modern.encodeComponents(ModernStack.ofHostPatch(PICKAXE_HASH, 1, new Object()));
        } catch (IllegalStateException expected) {
            threwBridge = true;
        }
        check(threwBridge, "hostPatch without bridge throws IllegalStateException");

        // Invalid MCP1 bytes -> null from both decoders.
        byte[] junk = new byte[] { 1, 2, 3, 4 };
        check(legacy.decodeStack(PICKAXE_HASH, 1, 1, junk) == null, "legacy decodeStack rejects junk MCP1");
        check(modern.decodeStack(PICKAXE_HASH, 1, 1, junk) == null, "modern decodeStack rejects junk MCP1");
        check(diag.totalRecorded() > 0L, "diagnostics recorded for failure cases");
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    private static void dumpReferenceVector() throws Exception {
        byte[] nbt = JavaNbtMutf8.writeNamedCompound(buildDiamondPickaxeNbt(false));
        byte[] mcp = Legacy1710Serializer.encodeLegacy1710(47, nbt);
        System.out.println("NBT_HEX=" + Blake3.toHex(nbt));
        System.out.println("MCP_HEX=" + Blake3.toHex(mcp));
    }

    private static byte[] buildNestedCompounds(int depth) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        baos.write(JavaNbtMutf8.TAG_COMPOUND);
        baos.write(0);
        baos.write(0);
        for (int i = 1; i < depth; i++) {
            baos.write(JavaNbtMutf8.TAG_COMPOUND);
            baos.write(0);
            baos.write(1);
            baos.write('a');
        }
        for (int i = 0; i < depth; i++) {
            baos.write(JavaNbtMutf8.TAG_END);
        }
        return baos.toByteArray();
    }

    private static byte[] buildNestedCompoundsWithEmptyList(int depth) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        baos.write(JavaNbtMutf8.TAG_COMPOUND);
        baos.write(0);
        baos.write(0);
        for (int i = 1; i < depth; i++) {
            baos.write(JavaNbtMutf8.TAG_COMPOUND);
            baos.write(0);
            baos.write(1);
            baos.write('a');
        }
        baos.write(JavaNbtMutf8.TAG_LIST);
        baos.write(0);
        baos.write(1);
        baos.write('l');
        baos.write(JavaNbtMutf8.TAG_END);
        baos.write(0);
        baos.write(0);
        baos.write(0);
        baos.write(0);
        for (int i = 0; i < depth; i++) {
            baos.write(JavaNbtMutf8.TAG_END);
        }
        return baos.toByteArray();
    }

    private static byte[] buildFlatByteCompound(int count) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(count * 8 + 4);
        DataOutputStream dos = new DataOutputStream(baos);
        dos.writeByte(JavaNbtMutf8.TAG_COMPOUND);
        dos.writeUTF("");
        for (int i = 0; i < count; i++) {
            dos.writeByte(JavaNbtMutf8.TAG_BYTE);
            dos.writeUTF("k" + i);
            dos.writeByte(i & 0xFF);
        }
        dos.writeByte(JavaNbtMutf8.TAG_END);
        dos.flush();
        return baos.toByteArray();
    }

    private static void expectNbtErrorSlice(byte[] raw, int maxDepth, int maxNodes, String msg) {
        boolean threw = false;
        try {
            JavaNbtMutf8.readNamedCompound(raw, 0, raw.length, maxDepth, maxNodes);
        } catch (NbtFormatException expected) {
            threw = true;
        }
        check(threw, msg);
    }

    private static void expectNbtErrorStream(byte[] raw, int maxDepth, int maxNodes, int maxBytes, String msg) {
        boolean threw = false;
        try {
            JavaNbtMutf8.readNamedCompound(new DataInputStream(new ByteArrayInputStream(raw)),
                    maxDepth, maxNodes, maxBytes);
        } catch (IOException expected) {
            threw = true;
        }
        check(threw, msg);
    }

    private static byte[] bytesOfHex(String hex) {
        String digits = hex.replace(" ", "");
        byte[] out = new byte[digits.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(digits.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    private static Map<String, ComponentEntry> indexEntries(byte[] mcp1) {
        List<ComponentEntry> list = ComponentInternBridge.decodePatch(mcp1, 0, mcp1.length);
        check(list != null, "MCP1 decodes cleanly");
        Map<String, ComponentEntry> map = new LinkedHashMap<String, ComponentEntry>();
        for (ComponentEntry e : list) {
            map.put(e.keyId(), e);
        }
        return map;
    }

    private static boolean containsSubarray(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static int compareUnsignedBytes(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int d = (a[i] & 0xFF) - (b[i] & 0xFF);
            if (d != 0) {
                return d;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void eq(int actual, int expected, String msg) {
        checks++;
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " (expected " + expected + ", got " + actual + ")");
        }
    }

    private static void eq(long actual, long expected, String msg) {
        checks++;
        if (actual != expected) {
            throw new AssertionError("FAIL: " + msg + " (expected 0x" + Long.toHexString(expected)
                    + ", got 0x" + Long.toHexString(actual) + ")");
        }
    }
}
