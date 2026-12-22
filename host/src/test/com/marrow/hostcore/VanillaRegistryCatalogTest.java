package com.marrow.hostcore;

import com.marrow.hostcore.VanillaRegistryCatalog.CatalogEntry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Pure Java 8 verification suite for {@link VanillaRegistryCatalog}.
 *
 * <p>Covers {@code VCAT} v1 round-trip encoding/decoding across 1,500 synthetic entries,
 * deterministic sorting, deduplication, strict truncation/corruption/UTF-8 rejection, missing
 * registry diagnostics, and fake 1.21.1, 26.1.2, and 1.7.10 registry collection via synthetic
 * {@link SymbolTable} {@code MVMAP} images (with zero hardcoded obfuscated literals).
 */
public final class VanillaRegistryCatalogTest {
    private static int passed;
    private static int failed;

    private VanillaRegistryCatalogTest() {}

    // -------------------------------------------------------------------------
    // Entry Point
    // -------------------------------------------------------------------------

    public static void main(String[] args) throws Exception {
        String javaVer = System.getProperty("java.version", "unknown");
        System.out.println("[VanillaRegistryCatalogTest] java=" + javaVer);

        testEncodeDecodeRoundTrip1500();
        testEmptyAndTieBreakAndImmutability();
        testValidationAndRejection();
        testFormatDisplayName();
        testCollectMissingRegistries();
        testCollectFake1211KeySetAndGet();
        testCollectFake1211EntrySetAndIterableFallback();
        testCollectFake2612IdentifierAndGetName();
        testCollectFake1710GetKeysAndIterable();

        if (failed > 0) {
            throw new AssertionError("VanillaRegistryCatalogTest FAILED: " + failed + " failure(s), " + passed + " passed");
        }
        System.out.println("[VanillaRegistryCatalogTest] ALL PASS (" + passed + " checks, java=" + javaVer + ")");
    }

    // -------------------------------------------------------------------------
    // Fake 1.21.1 / 26.1.2 Minecraft Types (descriptive non-Mojang member names)
    // -------------------------------------------------------------------------

    public static final class FakeLoc {
        private final String ns;
        private final String path;

        public FakeLoc(String ns, String path) {
            this.ns = ns;
            this.path = path;
        }

        public String mNs() {
            return ns;
        }

        public String mPath() {
            return path;
        }

        @Override
        public String toString() {
            return ns + ":" + path;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof FakeLoc)) {
                return false;
            }
            FakeLoc other = (FakeLoc) o;
            return ns.equals(other.ns) && path.equals(other.path);
        }

        @Override
        public int hashCode() {
            return 31 * ns.hashCode() + path.hashCode();
        }
    }

    public static final class FakeResKey {
        private final FakeLoc loc;

        public FakeResKey(FakeLoc loc) {
            this.loc = loc;
        }

        public FakeLoc mLoc() {
            return loc;
        }

        @Override
        public String toString() {
            return "ResourceKey[minecraft:root / " + loc + "]";
        }
    }

    public static final class FakeComp {
        private final String text;

        public FakeComp(String text) {
            this.text = text;
        }

        public String mStr() {
            return text;
        }

        @Override
        public String toString() {
            return "translation{raw=" + text + "}";
        }
    }

    public interface FakeItemLike {}

    public static final class FakeItem21 implements FakeItemLike {
        final int defaultMaxStack;
        final int stackMaxStack;
        final int itemMaxDamage;
        final int stackMaxDamage;
        final String descText;
        final boolean throwOnDesc;

        public FakeItem21(
            int defaultMaxStack,
            int stackMaxStack,
            int itemMaxDamage,
            int stackMaxDamage,
            String descText,
            boolean throwOnDesc
        ) {
            this.defaultMaxStack = defaultMaxStack;
            this.stackMaxStack = stackMaxStack;
            this.itemMaxDamage = itemMaxDamage;
            this.stackMaxDamage = stackMaxDamage;
            this.descText = descText;
            this.throwOnDesc = throwOnDesc;
        }

        public int mDefMaxStack() {
            return defaultMaxStack;
        }

        public FakeStack21 mDefStack() {
            return new FakeStack21(this);
        }

        public int mMaxDmg() {
            return itemMaxDamage;
        }

        public FakeComp mDesc() {
            if (throwOnDesc) {
                throw new IllegalStateException("simulated description failure");
            }
            return descText == null ? null : new FakeComp(descText);
        }

        public FakeComp mName26() {
            return descText == null ? null : new FakeComp(descText);
        }
    }

    public static final class FakeStack21 {
        private final FakeItem21 item;

        public FakeStack21(FakeItemLike like) {
            this.item = (FakeItem21) like;
        }

        public FakeItem21 mItem() {
            return item;
        }

        public int mStackMax() {
            return item.stackMaxStack;
        }

        public int mStackDmg() {
            return item.stackMaxDamage;
        }
    }

    public static final class FakeFluid21 {
        private final String descText;

        public FakeFluid21(String descText) {
            this.descText = descText;
        }

        public FakeComp mDesc() {
            return descText == null ? null : new FakeComp(descText);
        }
    }

    public static final class FakeTab21 {
        public final Collection<Object> fDisplay;

        public FakeTab21(List<Object> stacks) {
            this.fDisplay = stacks;
        }
    }

    public static final class FakeRegistry21<T> implements Iterable<T> {
        private final FakeResKey regKey;
        private final List<FakeLoc> keys = new ArrayList<FakeLoc>();
        private final List<T> values = new ArrayList<T>();
        private final Map<FakeLoc, T> byKey = new LinkedHashMap<FakeLoc, T>();

        public FakeRegistry21(String regPath) {
            this.regKey = new FakeResKey(new FakeLoc("minecraft", regPath));
        }

        public void add(String ns, String path, T val) {
            FakeLoc loc = new FakeLoc(ns, path);
            keys.add(loc);
            values.add(val);
            if (!byKey.containsKey(loc)) {
                byKey.put(loc, val);
            }
        }

        public FakeResKey mRegKey() {
            return regKey;
        }

        /** Intentionally yields duplicates added via {@link #add} to test deduplication. */
        public Set<FakeLoc> mKeys() {
            return new AbstractSet<FakeLoc>() {
                @Override
                public Iterator<FakeLoc> iterator() {
                    return keys.iterator();
                }

                @Override
                public int size() {
                    return keys.size();
                }
            };
        }

        public Object mGet(FakeLoc loc) {
            return byKey.get(loc);
        }

        public Object mGetVal26(FakeLoc loc) {
            return byKey.get(loc);
        }

        public Set<Map.Entry<FakeResKey, T>> mEntries() {
            final List<Map.Entry<FakeResKey, T>> list = new ArrayList<Map.Entry<FakeResKey, T>>(keys.size());
            for (int i = 0; i < keys.size(); i++) {
                final FakeResKey rk = new FakeResKey(keys.get(i));
                final T val = values.get(i);
                list.add(new Map.Entry<FakeResKey, T>() {
                    @Override
                    public FakeResKey getKey() {
                        return rk;
                    }

                    @Override
                    public T getValue() {
                        return val;
                    }

                    @Override
                    public T setValue(T v) {
                        throw new UnsupportedOperationException();
                    }
                });
            }
            return new AbstractSet<Map.Entry<FakeResKey, T>>() {
                @Override
                public Iterator<Map.Entry<FakeResKey, T>> iterator() {
                    return list.iterator();
                }

                @Override
                public int size() {
                    return list.size();
                }
            };
        }

        public FakeLoc mKeyOf(Object obj) {
            for (int i = 0; i < values.size(); i++) {
                if (values.get(i) == obj) {
                    return keys.get(i);
                }
            }
            return null;
        }

        @Override
        public Iterator<T> iterator() {
            return values.iterator();
        }
    }

    public static final class FakeBuiltIn21 {
        public static FakeRegistry21<FakeItem21> fItems;
        public static FakeRegistry21<FakeFluid21> fFluids;
        public static FakeRegistry21<FakeTab21> fTabs;

        private FakeBuiltIn21() {}
    }

    // -------------------------------------------------------------------------
    // Fake 1.7.10 Minecraft Types (descriptive non-Mojang member names)
    // -------------------------------------------------------------------------

    public static final class FakeTab17 {
        public static final FakeTab17 fTabBlock = new FakeTab17("buildingBlocks");
        public static final FakeTab17 fTabTools = new FakeTab17("tools");
        public static final FakeTab17 fTabSearch = new FakeTab17("search");

        private final String label;

        public FakeTab17(String label) {
            this.label = label;
        }

        public String mLabel() {
            return label;
        }
    }

    public static final class FakeItem17 {
        public static FakeReg17 fItemReg;

        final int stackLimit;
        final int stackMax;
        final int maxDamage;
        final String displayName;
        final FakeTab17 tab;

        public FakeItem17(int stackLimit, int stackMax, int maxDamage, String displayName, FakeTab17 tab) {
            this.stackLimit = stackLimit;
            this.stackMax = stackMax;
            this.maxDamage = maxDamage;
            this.displayName = displayName;
            this.tab = tab;
        }

        public int mLimit() {
            return stackLimit;
        }

        public int mDamage() {
            return maxDamage;
        }

        public String mDisplayName(FakeStack17 stack) {
            return displayName;
        }

        public FakeTab17 mTab() {
            return tab;
        }
    }

    public static final class FakeStack17 {
        private final FakeItem17 item;

        public FakeStack17(FakeItem17 item) {
            this.item = item;
        }

        public int mMaxStack() {
            return item.stackMax;
        }
    }

    public static final class FakeReg17 implements Iterable<Object> {
        private final List<String> names = new ArrayList<String>();
        private final List<Object> objects = new ArrayList<Object>();
        private final Map<String, Object> map = new LinkedHashMap<String, Object>();

        public FakeReg17() {}

        public void put(String name, Object obj) {
            names.add(name);
            objects.add(obj);
            if (!map.containsKey(name)) {
                map.put(name, obj);
            }
        }

        public Set<String> mGetKeys() {
            return new AbstractSet<String>() {
                @Override
                public Iterator<String> iterator() {
                    return names.iterator();
                }

                @Override
                public int size() {
                    return names.size();
                }
            };
        }

        public Object mGetObj(String name) {
            return map.get(name);
        }

        public String mNameFor(Object obj) {
            for (int i = 0; i < objects.size(); i++) {
                if (objects.get(i) == obj) {
                    return names.get(i);
                }
            }
            return null;
        }

        @Override
        public Iterator<Object> iterator() {
            return objects.iterator();
        }
    }

    // -------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------

    private static void testEncodeDecodeRoundTrip1500() {
        int[] stacks = { 0, 1, 16, 64, 99, 255 };
        int[] damages = { 0, 59, 131, 250, 1561, 2031 };
        String[] utf8Names = {
            "Cobblestone",
            "\u00c9p\u00e9e en fer",
            "\u9244\u306e\u30a4\u30f3\u30b4\u30c3\u30c8",
            "\u0416\u0435\u043b\u0435\u0437\u043d\u044b\u0439 \u0441\u043b\u0438\u0442\u043e\u043a",
            "\ud83d\udd25 Ember Core",
            ""
        };
        String[] tabs = {
            "minecraft:building_blocks",
            "minecraft:ingredients",
            "minecraft:tools_and_utilities",
            "minecraft:redstone_blocks",
            ""
        };

        int count = 1500;
        List<CatalogEntry> input = new ArrayList<CatalogEntry>(count);
        for (int i = 0; i < count; i++) {
            int kind = (i % 15 == 0) ? VanillaRegistryCatalog.KIND_FLUID : VanillaRegistryCatalog.KIND_ITEM;
            int maxStack = (kind == VanillaRegistryCatalog.KIND_FLUID) ? 0 : stacks[i % stacks.length];
            int maxDamage = (kind == VanillaRegistryCatalog.KIND_FLUID) ? 0 : damages[(i / 3) % damages.length];
            String ns = (i % 20 == 0) ? "marrow" : "minecraft";
            String prefix = (kind == VanillaRegistryCatalog.KIND_FLUID) ? "fluid_" : "item_";
            String id = String.format("%s:%s%04d", ns, prefix, Integer.valueOf(i));
            String name = utf8Names[i % utf8Names.length].isEmpty()
                ? ""
                : (utf8Names[i % utf8Names.length] + " #" + i);
            String tab = (kind == VanillaRegistryCatalog.KIND_FLUID) ? "" : tabs[i % tabs.length];
            input.add(new CatalogEntry(kind, maxStack, maxDamage, id, name, tab));
        }

        List<CatalogEntry> shuffledA = new ArrayList<CatalogEntry>(input);
        List<CatalogEntry> shuffledB = new ArrayList<CatalogEntry>(input);
        Collections.shuffle(shuffledA, new Random(12345L));
        Collections.shuffle(shuffledB, new Random(99999L));

        byte[] encodedA = VanillaRegistryCatalog.encode(shuffledA);
        byte[] encodedB = VanillaRegistryCatalog.encode(shuffledB);
        check(Arrays.equals(encodedA, encodedB), "encode is byte-deterministic across shuffle orders");

        // Verify header fields.
        checkEq(VanillaRegistryCatalog.MAGIC, Xxh64.le32(encodedA, 0), "VCAT magic LE");
        checkEq((byte) 'V', encodedA[0], "magic byte 0");
        checkEq((byte) 'C', encodedA[1], "magic byte 1");
        checkEq((byte) 'A', encodedA[2], "magic byte 2");
        checkEq((byte) 'T', encodedA[3], "magic byte 3");
        checkEq(1, (encodedA[4] & 0xFF) | ((encodedA[5] & 0xFF) << 8), "version == 1");
        checkEq(0, (encodedA[6] & 0xFF) | ((encodedA[7] & 0xFF) << 8), "flags == 0");
        checkEq(count, Xxh64.le32(encodedA, 8), "entry_count == 1500");
        checkEq(encodedA.length, Xxh64.le32(encodedA, 12), "total_bytes matches length");

        // Verify hex round-trip.
        String hex = VanillaRegistryCatalog.encodeHex(encodedA);
        checkEq(encodedA.length * 2, hex.length(), "hex length is 2x binary");
        check(hex.startsWith("5643415401000000"), "hex starts with VCAT v1 flags 0");
        check(Arrays.equals(encodedA, VanillaRegistryCatalog.decodeHex(hex)), "decodeHex round-trip");

        // Verify decode and strict lexicographic sort order.
        List<CatalogEntry> decoded = VanillaRegistryCatalog.decode(encodedA);
        checkEq(count, decoded.size(), "decoded count == 1500");

        List<CatalogEntry> expectedSorted = new ArrayList<CatalogEntry>(input);
        Collections.sort(expectedSorted);
        for (int i = 0; i < count; i++) {
            CatalogEntry want = expectedSorted.get(i);
            CatalogEntry got = decoded.get(i);
            if (!want.equals(got)) {
                fail("entry " + i + " mismatch: want=" + want + " got=" + got);
                break;
            }
            if (got.idHash() != Xxh64.hash(got.id())) {
                fail("entry " + i + " xxh64 mismatch");
                break;
            }
            if (i > 0) {
                CatalogEntry prev = decoded.get(i - 1);
                if (prev.compareTo(got) >= 0) {
                    fail("entry " + i + " out of order: " + prev.id() + " >= " + got.id());
                    break;
                }
            }
        }
        passed++;
        System.out.println("  [roundtrip] 1500 entries -> " + encodedA.length + " B binary / " + hex.length() + " chars hex");
    }

    private static void testEmptyAndTieBreakAndImmutability() {
        byte[] empty = VanillaRegistryCatalog.encode(Collections.<CatalogEntry>emptyList());
        checkEq(VanillaRegistryCatalog.HEADER_BYTES, empty.length, "empty frame is 16 bytes");
        checkEq(0, VanillaRegistryCatalog.decode(empty).size(), "empty frame decodes empty");
        checkEq("56434154010000000000000010000000", VanillaRegistryCatalog.encodeHex(empty), "empty hex header");
        checkEq("", VanillaRegistryCatalog.encodeHex(new byte[0]), "encodeHex empty array");
        checkEq(0, VanillaRegistryCatalog.decodeHex("").length, "decodeHex empty string");
        check(Arrays.equals(new byte[] { (byte) 0xAB, 0x0F }, VanillaRegistryCatalog.decodeHex("Ab0f")),
            "decodeHex accepts mixed case");

        // Same id with KIND_ITEM vs KIND_FLUID: both preserved, item (0) sorted before fluid (1).
        CatalogEntry waterFluid = new CatalogEntry(VanillaRegistryCatalog.KIND_FLUID, 0, 0, "minecraft:water", "Water", "");
        CatalogEntry waterItem = new CatalogEntry(VanillaRegistryCatalog.KIND_ITEM, 1, 0, "minecraft:water", "Water Block", "minecraft:misc");
        CatalogEntry dupFluid = new CatalogEntry(VanillaRegistryCatalog.KIND_FLUID, 1, 0, "minecraft:water", "Duplicate", "");
        CatalogEntry stone = new CatalogEntry(VanillaRegistryCatalog.KIND_ITEM, 64, 0, "minecraft:stone", "Stone", "minecraft:building_blocks");

        List<CatalogEntry> mutable = new ArrayList<CatalogEntry>(Arrays.asList(waterFluid, stone, dupFluid, waterItem));
        List<CatalogEntry> snapshot = new ArrayList<CatalogEntry>(mutable);
        byte[] encoded = VanillaRegistryCatalog.encode(mutable);
        checkEq(snapshot, mutable, "encode does not mutate caller list");

        List<CatalogEntry> decoded = VanillaRegistryCatalog.decode(encoded);
        checkEq(3, decoded.size(), "same id different kind kept; duplicate (kind, id) dropped");
        checkEq("minecraft:stone", decoded.get(0).id(), "stone first");
        checkEq(waterItem, decoded.get(1), "item water before fluid water");
        checkEq(waterFluid, decoded.get(2), "first fluid water kept over duplicate");

        // Unsigned u16 string length (> 32767 bytes) and negative i32 maxDamage round-trip.
        char[] longChars = new char[40000];
        Arrays.fill(longChars, 'x');
        CatalogEntry wide = new CatalogEntry(VanillaRegistryCatalog.KIND_ITEM, 255, -7, "minecraft:wide", new String(longChars), "");
        List<CatalogEntry> wideDec = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.encode(Collections.singletonList(wide)));
        checkEq(1, wideDec.size(), "wide entry count");
        checkEq(wide, wideDec.get(0), "wide u16 (>32767) and u8=255 round-trip");
    }

    private static void testValidationAndRejection() {
        CatalogEntry e1 = new CatalogEntry(VanillaRegistryCatalog.KIND_ITEM, 64, 0, "minecraft:stone", "Stone", "minecraft:building_blocks");
        CatalogEntry e2 = new CatalogEntry(VanillaRegistryCatalog.KIND_FLUID, 0, 0, "minecraft:water", "Water", "");
        byte[] valid = VanillaRegistryCatalog.encode(Arrays.asList(e1, e2));

        expectThrows(IllegalArgumentException.class, "decode null", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.decode(null);
            }
        });
        expectThrows(NullPointerException.class, "encode null", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.encode(null);
            }
        });
        expectThrows(IllegalArgumentException.class, "encode null element", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.encode(Collections.<CatalogEntry>singletonList(null));
            }
        });
        expectThrows(NullPointerException.class, "encodeHex null", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.encodeHex(null);
            }
        });
        expectThrows(IllegalArgumentException.class, "decodeHex null", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.decodeHex(null);
            }
        });
        expectThrows(IllegalArgumentException.class, "decodeHex odd length", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.decodeHex("abc");
            }
        });
        expectThrows(IllegalArgumentException.class, "decodeHex invalid char", new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.decodeHex("zz");
            }
        });

        // Every truncated prefix from 0..valid.length-1 must throw IllegalArgumentException.
        for (int len = 0; len < valid.length; len++) {
            final byte[] prefix = Arrays.copyOf(valid, len);
            try {
                VanillaRegistryCatalog.decode(prefix);
                fail("expected truncation rejection at len=" + len);
            } catch (IllegalArgumentException expected) {
                // OK.
            }
        }
        passed++;

        // Trailing byte.
        byte[] withExtra = Arrays.copyOf(valid, valid.length + 1);
        expectDecodeReject("trailing byte with original total_bytes", withExtra);

        // Trailing byte with matching updated total_bytes.
        byte[] withExtraHeader = withExtra.clone();
        Xxh64.putLe32(withExtraHeader, 12, withExtraHeader.length);
        expectDecodeReject("trailing byte inside total_bytes", withExtraHeader);

        // Empty catalog with trailing byte.
        byte[] emptyExtra = Arrays.copyOf(VanillaRegistryCatalog.encode(Collections.<CatalogEntry>emptyList()), 17);
        Xxh64.putLe32(emptyExtra, 12, 17);
        expectDecodeReject("empty catalog with trailing byte", emptyExtra);

        // total_bytes < HEADER_BYTES.
        byte[] smallTotal = valid.clone();
        Xxh64.putLe32(smallTotal, 12, 12);
        expectDecodeReject("total_bytes < HEADER_BYTES", smallTotal);

        // Bad magic.
        byte[] badMagic = valid.clone();
        badMagic[3] = 'X';
        expectDecodeReject("bad magic", badMagic);

        // Bad version.
        byte[] badVer0 = valid.clone();
        badVer0[4] = 0;
        expectDecodeReject("version 0", badVer0);
        byte[] badVer2 = valid.clone();
        badVer2[4] = 2;
        expectDecodeReject("version 2", badVer2);

        // Non-zero flags.
        byte[] badFlags = valid.clone();
        badFlags[6] = 1;
        expectDecodeReject("non-zero flags", badFlags);

        // Overflow / inflated entry_count (must not OOM).
        byte[] hugeCount = valid.clone();
        Xxh64.putLe32(hugeCount, 8, -1);
        expectDecodeReject("entry_count 0xFFFFFFFF", hugeCount);
        byte[] plusOne = valid.clone();
        Xxh64.putLe32(plusOne, 8, 3);
        expectDecodeReject("entry_count + 1", plusOne);

        // Truncated inside entry payload when total_bytes is shrunk to match.
        byte[] truncatedPayload = Arrays.copyOf(valid, valid.length - 2);
        Xxh64.putLe32(truncatedPayload, 12, truncatedPayload.length);
        expectDecodeReject("entry payload truncated with matching total_bytes", truncatedPayload);

        // Invalid kind.
        byte[] badKind = valid.clone();
        badKind[16] = 2;
        expectDecodeReject("invalid kind 2", badKind);

        // Zero id_len (keep total_bytes consistent by shifting payload).
        byte[] zeroId = new byte[16 + 20];
        Xxh64.putLe32(zeroId, 0, VanillaRegistryCatalog.MAGIC);
        zeroId[4] = 1;
        Xxh64.putLe32(zeroId, 8, 1);
        Xxh64.putLe32(zeroId, 12, zeroId.length);
        expectDecodeReject("zero id_len", zeroId);

        // Corrupted id_hash_xxh64.
        byte[] badHash = valid.clone();
        badHash[16 + 12] ^= 0x01;
        expectDecodeReject("corrupted id_hash_xxh64", badHash);

        // Invalid UTF-8 sequences in displayName.
        byte[][] badUtf8 = {
            { (byte) 0x80 },
            { (byte) 0xC0, (byte) 0xAF },
            { (byte) 0xE0, (byte) 0x80, (byte) 0xAF },
            { (byte) 0xED, (byte) 0xA0, (byte) 0x80 },
            { (byte) 0xF4, (byte) 0x90, (byte) 0x80, (byte) 0x80 },
            { (byte) 0xE2, (byte) 0x82 }
        };
        for (int i = 0; i < badUtf8.length; i++) {
            byte[] badBytes = badUtf8[i];
            byte[] idBytes = "minecraft:x".getBytes(StandardCharsets.UTF_8);
            int total = 16 + 20 + idBytes.length + badBytes.length;
            byte[] frame = new byte[total];
            Xxh64.putLe32(frame, 0, VanillaRegistryCatalog.MAGIC);
            frame[4] = 1;
            Xxh64.putLe32(frame, 8, 1);
            Xxh64.putLe32(frame, 12, total);
            frame[16] = 0;
            frame[17] = 64;
            frame[18] = (byte) idBytes.length;
            frame[20] = (byte) badBytes.length;
            long h = Xxh64.hash(idBytes, 0, idBytes.length, 0L);
            Xxh64.putLe32(frame, 28, (int) h);
            Xxh64.putLe32(frame, 32, (int) (h >>> 32));
            System.arraycopy(idBytes, 0, frame, 36, idBytes.length);
            System.arraycopy(badBytes, 0, frame, 36 + idBytes.length, badBytes.length);
            expectDecodeReject("invalid UTF-8 displayName case " + i, frame);
        }

        // CatalogEntry constructor guards.
        expectThrows(IllegalArgumentException.class, "ctor bad kind", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(2, 64, 0, "minecraft:stone", "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor negative maxStack", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(0, -1, 0, "minecraft:stone", "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor maxStack > 255", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(0, 256, 0, "minecraft:stone", "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor empty id", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(0, 64, 0, "", "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor null id", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(0, 64, 0, null, "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor wrong hash", new ThrowingRunnable() {
            @Override
            public void run() {
                new CatalogEntry(0, 64, 0, 12345L, "minecraft:stone", "Stone", "");
            }
        });
        expectThrows(IllegalArgumentException.class, "ctor id > 65535 bytes", new ThrowingRunnable() {
            @Override
            public void run() {
                char[] big = new char[65536];
                Arrays.fill(big, 'a');
                new CatalogEntry(0, 64, 0, new String(big), "Big", "");
            }
        });
    }

    private static void testFormatDisplayName() {
        checkEq("Cobblestone", VanillaRegistryCatalog.formatDisplayName("minecraft:cobblestone"), "cobblestone");
        checkEq("Iron Ingot", VanillaRegistryCatalog.formatDisplayName("minecraft:iron_ingot"), "iron_ingot");
        checkEq("Waxed Weathered Cut Copper Stairs",
            VanillaRegistryCatalog.formatDisplayName("minecraft:waxed_weathered_cut_copper_stairs"), "long id");
        checkEq("Sub Path Name V2", VanillaRegistryCatalog.formatDisplayName("modid:sub/path.name-v2"), "separators");
        checkEq("Plain Item", VanillaRegistryCatalog.formatDisplayName("plain_item"), "no namespace");
        checkEq("", VanillaRegistryCatalog.formatDisplayName(""), "empty");
        checkEq("", VanillaRegistryCatalog.formatDisplayName(null), "null");
    }

    private static void testCollectMissingRegistries() throws IOException {
        HostDiagRing dNull = new HostDiagRing();
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_21_1, null, null, dNull).size(),
            "null syms returns empty");
        check(hasDiag(dNull, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "null syms logs VCAT_REGISTRY_MISSING");

        HostDiagRing d17 = new HostDiagRing();
        SymbolTable empty17 = buildMvmap(HostAbi.MC_1_7_10, Collections.<MvEntry>emptyList());
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_7_10, empty17, null, d17).size(),
            "1.7.10 missing Item returns empty");
        check(hasDiag(d17, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "1.7.10 missing logs VCAT_REGISTRY_MISSING");

        HostDiagRing d21 = new HostDiagRing();
        SymbolTable empty21 = buildMvmap(HostAbi.MC_1_21_1, Collections.<MvEntry>emptyList());
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_21_1, empty21, null, d21).size(),
            "1.21.1 missing BuiltInRegistries returns empty");
        check(hasDiag(d21, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "1.21.1 missing logs VCAT_REGISTRY_MISSING");

        HostDiagRing d26 = new HostDiagRing();
        SymbolTable id26 = SymbolTable.identity(HostAbi.MC_26_1_2);
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_26_1_2, id26, null, d26).size(),
            "26.1.2 missing classes returns empty");
        check(hasDiag(d26, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "26.1.2 missing logs VCAT_REGISTRY_MISSING");

        // Null diag is accepted.
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_21_1, empty21, null, null).size(),
            "null diag safe");

        // Mapped BuiltInRegistries with null ITEM and FLUID fields.
        FakeBuiltIn21.fItems = null;
        FakeBuiltIn21.fFluids = null;
        FakeBuiltIn21.fTabs = null;
        List<MvEntry> mv21 = new ArrayList<MvEntry>();
        addClass(mv21, "net/minecraft/core/registries/BuiltInRegistries", FakeBuiltIn21.class);
        addField(mv21, "net/minecraft/core/registries/BuiltInRegistries", "ITEM", "fItems", true);
        addField(mv21, "net/minecraft/core/registries/BuiltInRegistries", "FLUID", "fFluids", true);
        HostDiagRing dBothNull = new HostDiagRing();
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_21_1, buildMvmap(HostAbi.MC_1_21_1, mv21), loader(), dBothNull).size(),
            "null ITEM and FLUID returns empty");
        check(hasDiag(dBothNull, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "both null logs VCAT_REGISTRY_MISSING");

        // Mapped 1.7.10 Item with null itemRegistry.
        FakeItem17.fItemReg = null;
        List<MvEntry> mv17 = new ArrayList<MvEntry>();
        addClass(mv17, "net/minecraft/item/Item", FakeItem17.class);
        addField(mv17, "net/minecraft/item/Item", "itemRegistry", "fItemReg", true);
        HostDiagRing d17Null = new HostDiagRing();
        checkEq(0, VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_7_10, buildMvmap(HostAbi.MC_1_7_10, mv17), loader(), d17Null).size(),
            "null 1.7.10 itemRegistry returns empty");
        check(hasDiag(d17Null, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "null 1.7.10 reg logs VCAT_REGISTRY_MISSING");
    }

    private static void testCollectFake1211KeySetAndGet() throws IOException {
        FakeRegistry21<FakeItem21> items = new FakeRegistry21<FakeItem21>("item");
        FakeItem21 air = new FakeItem21(64, 64, 0, 0, "Air", false);
        FakeItem21 empty = new FakeItem21(64, 64, 0, 0, "Empty", false);
        FakeItem21 cobble = new FakeItem21(64, 64, 0, 0, "Cobblestone", false);
        FakeItem21 pearl = new FakeItem21(16, 16, 0, 0, "Ender Pearl", false);
        FakeItem21 pick = new FakeItem21(1, 1, 1561, 1561, "Diamond Pickaxe", false);
        FakeItem21 iron = new FakeItem21(0, 64, 0, 0, null, false);
        FakeItem21 gem = new FakeItem21(64, 64, 0, 0, "Gemme d'\u00e9t\u00e9", false);
        FakeItem21 broken = new FakeItem21(32, 32, 0, 0, "Ignored", true);

        items.add("minecraft", "air", air);
        items.add("minecraft", "empty", empty);
        items.add("minecraft", "cobblestone", cobble);
        items.add("minecraft", "cobblestone", cobble); // duplicate
        items.add("minecraft", "ender_pearl", pearl);
        items.add("minecraft", "diamond_pickaxe", pick);
        items.add("minecraft", "iron_ingot", iron);
        items.add("minecraft", "unicode_gem", gem);
        items.add("minecraft", "broken_desc", broken);

        FakeRegistry21<FakeFluid21> fluids = new FakeRegistry21<FakeFluid21>("fluid");
        fluids.add("minecraft", "empty", new FakeFluid21("Empty"));
        fluids.add("minecraft", "water", new FakeFluid21("Water"));
        fluids.add("minecraft", "lava", new FakeFluid21(null));

        FakeRegistry21<FakeTab21> tabs = new FakeRegistry21<FakeTab21>("creative_mode_tab");
        tabs.add("minecraft", "search", new FakeTab21(Arrays.<Object>asList(new FakeStack21(pearl), new FakeStack21(cobble))));
        tabs.add("minecraft", "building_blocks", new FakeTab21(Collections.<Object>singletonList(new FakeStack21(cobble))));
        tabs.add("minecraft", "ingredients", new FakeTab21(Arrays.<Object>asList(new FakeStack21(pearl), new FakeStack21(iron))));
        tabs.add("minecraft", "tools_and_utilities", new FakeTab21(Collections.<Object>singletonList(new FakeStack21(pick))));
        tabs.add("minecraft", "op_blocks", new FakeTab21(Arrays.<Object>asList(new FakeStack21(cobble), new FakeStack21(gem))));

        FakeBuiltIn21.fItems = items;
        FakeBuiltIn21.fFluids = fluids;
        FakeBuiltIn21.fTabs = tabs;

        List<MvEntry> mv = baseMv21(true, false, false, false);
        SymbolTable syms = buildMvmap(HostAbi.MC_1_21_1, mv);
        HostDiagRing diag = new HostDiagRing();

        List<CatalogEntry> got = VanillaRegistryCatalog.collectFromRegistries(HostAbi.MC_1_21_1, syms, loader(), diag);
        checkEq(8, got.size(), "1.21.1 collected 6 items + 2 fluids (skipped air/empty, deduped cobble)");
        check(hasDiag(diag, VanillaRegistryCatalog.DIAG_COLLECT_WARN), "throwing getDescription logged warning");
        check(hasDiag(diag, VanillaRegistryCatalog.DIAG_COLLECTED), "logged VCAT_COLLECTED");

        Map<String, CatalogEntry> byId = indexById(got);
        check(!byId.containsKey("minecraft:air"), "air skipped");
        check(!byId.containsKey("minecraft:empty"), "empty skipped");

        CatalogEntry eCobble = byId.get("minecraft:cobblestone");
        checkEq(64, eCobble.maxStack(), "cobble maxStack");
        checkEq("Cobblestone", eCobble.displayName(), "cobble name");
        checkEq("minecraft:building_blocks", eCobble.tabId(), "cobble regular tab beats search and op_blocks");

        CatalogEntry ePearl = byId.get("minecraft:ender_pearl");
        checkEq(16, ePearl.maxStack(), "pearl maxStack");
        checkEq("minecraft:ingredients", ePearl.tabId(), "pearl tab skips search");

        CatalogEntry ePick = byId.get("minecraft:diamond_pickaxe");
        checkEq(1, ePick.maxStack(), "pick maxStack");
        checkEq(1561, ePick.maxDamage(), "pick itemMaxDamage returned when mapped");
        checkEq("minecraft:tools_and_utilities", ePick.tabId(), "pick tab");

        CatalogEntry eIron = byId.get("minecraft:iron_ingot");
        checkEq(64, eIron.maxStack(), "iron falls back to ItemStack.getMaxStackSize");
        checkEq("Iron Ingot", eIron.displayName(), "iron falls back to Title Case");

        CatalogEntry eGem = byId.get("minecraft:unicode_gem");
        checkEq("Gemme d'\u00e9t\u00e9", eGem.displayName(), "UTF-8 component string");
        checkEq("minecraft:op_blocks", eGem.tabId(), "op_blocks used when item is in no regular tab");

        CatalogEntry eBroken = byId.get("minecraft:broken_desc");
        checkEq("Broken Desc", eBroken.displayName(), "throwing desc falls back to Title Case");
        checkEq(32, eBroken.maxStack(), "throwing desc item still keeps maxStack");

        CatalogEntry eWater = byId.get("minecraft:water");
        checkEq(VanillaRegistryCatalog.KIND_FLUID, eWater.kind(), "water is fluid");
        checkEq("Water", eWater.displayName(), "water name");

        CatalogEntry eLava = byId.get("minecraft:lava");
        checkEq(VanillaRegistryCatalog.KIND_FLUID, eLava.kind(), "lava is fluid");
        checkEq("Lava", eLava.displayName(), "lava fallback Title Case");

        // Verify sorted and full VCAT round-trip.
        byte[] blob = VanillaRegistryCatalog.encode(got);
        checkEq(got, VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(VanillaRegistryCatalog.encodeHex(blob))),
            "1.21.1 VCAT hex round-trip");
    }

    private static void testCollectFake1211EntrySetAndIterableFallback() throws IOException {
        FakeRegistry21<FakeItem21> items = new FakeRegistry21<FakeItem21>("item");
        items.add("minecraft", "sand", new FakeItem21(64, 64, 0, 0, "Sand", false));
        items.add("minecraft", "diamond_sword", new FakeItem21(0, 1, 0, 1561, "Diamond Sword", false));

        FakeBuiltIn21.fItems = items;
        FakeBuiltIn21.fFluids = null; // partial: FLUID missing
        FakeBuiltIn21.fTabs = null;

        // entrySet path (no keySet, no Item.getMaxDamage -> reads ItemStack.getMaxDamage).
        List<MvEntry> mvEntrySet = baseMv21(false, true, false, false);
        HostDiagRing diagEs = new HostDiagRing();
        List<CatalogEntry> gotEs = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_21_1, buildMvmap(HostAbi.MC_1_21_1, mvEntrySet), loader(), diagEs);
        checkEq(2, gotEs.size(), "entrySet collected 2 items");
        check(hasDiag(diagEs, VanillaRegistryCatalog.DIAG_REGISTRY_MISSING), "missing FLUID logged");
        checkEq("minecraft:diamond_sword", gotEs.get(0).id(), "sorted: diamond_sword before sand");
        checkEq(1561, gotEs.get(0).maxDamage(), "maxDamage read from ItemStack.getMaxDamage");
        checkEq(1, gotEs.get(0).maxStack(), "maxStack read from ItemStack.getMaxStackSize");

        // Iterable + Registry.getKey path (matches current builtin.blood without keySet/entrySet).
        List<MvEntry> mvIter = baseMv21(false, false, true, false);
        HostDiagRing diagIt = new HostDiagRing();
        List<CatalogEntry> gotIt = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_21_1, buildMvmap(HostAbi.MC_1_21_1, mvIter), loader(), diagIt);
        checkEq(2, gotIt.size(), "Iterable+getKey collected 2 items");
        checkEq("minecraft:sand", gotIt.get(1).id(), "sand collected via Iterable+getKey");

        // Structural discovery: omit ITEM/FLUID field mappings on BuiltInRegistries, rely on Registry.key().
        List<MvEntry> mvStruct = new ArrayList<MvEntry>();
        for (int i = 0; i < mvIter.size(); i++) {
            MvEntry e = mvIter.get(i);
            if (!e.key.equals("F\tnet/minecraft/core/registries/BuiltInRegistries\tITEM")
                && !e.key.equals("F\tnet/minecraft/core/registries/BuiltInRegistries\tFLUID")) {
                mvStruct.add(e);
            }
        }
        List<CatalogEntry> gotStruct = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_21_1, buildMvmap(HostAbi.MC_1_21_1, mvStruct), loader(), new HostDiagRing());
        checkEq(2, gotStruct.size(), "structural Registry.key() discovery collected 2 items");
    }

    private static void testCollectFake2612IdentifierAndGetName() throws IOException {
        FakeRegistry21<FakeItem21> items = new FakeRegistry21<FakeItem21>("item");
        items.add("minecraft", "gravel", new FakeItem21(64, 64, 0, 0, "Gravel 26", false));
        items.add("minecraft", "glass", new FakeItem21(64, 64, 0, 0, "Glass 26", false));

        FakeRegistry21<FakeFluid21> fluids = new FakeRegistry21<FakeFluid21>("fluid");
        fluids.add("minecraft", "water", new FakeFluid21(null));

        FakeBuiltIn21.fItems = items;
        FakeBuiltIn21.fFluids = fluids;
        FakeBuiltIn21.fTabs = null;

        List<MvEntry> mv26 = baseMv21(true, false, false, true);
        SymbolTable syms = buildMvmap(HostAbi.MC_26_1_2, mv26);
        List<CatalogEntry> got = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_26_1_2, syms, loader(), new HostDiagRing());
        checkEq(3, got.size(), "26.1.2 collected 2 items + 1 fluid");
        checkEq("Glass 26", indexById(got).get("minecraft:glass").displayName(), "26.1.2 Item.getName() used");
        checkEq("Gravel 26", indexById(got).get("minecraft:gravel").displayName(), "26.1.2 getValue(Identifier) used");
        checkEq("Water", indexById(got).get("minecraft:water").displayName(), "26.1.2 fluid fallback name");
    }

    private static void testCollectFake1710GetKeysAndIterable() throws IOException {
        FakeReg17 reg = new FakeReg17();
        FakeItem17 stone = new FakeItem17(64, 64, 0, "Stone", FakeTab17.fTabBlock);
        FakeItem17 stoneDup = new FakeItem17(64, 64, 0, "Stone Dup", FakeTab17.fTabBlock);
        FakeItem17 pick = new FakeItem17(0, 1, 250, null, FakeTab17.fTabTools);
        FakeItem17 searchOnly = new FakeItem17(16, 16, 0, "Compass", FakeTab17.fTabSearch);
        FakeItem17 air = new FakeItem17(64, 64, 0, "Air", null);

        reg.put("air", air);
        reg.put("minecraft:empty", air);
        reg.put("stone", stone);
        reg.put("minecraft:stone", stoneDup); // duplicates bare "stone" after normalization
        reg.put("minecraft:iron_pickaxe", pick);
        reg.put("compass", searchOnly);
        FakeItem17.fItemReg = reg;

        // Path 1: getKeys() + getObject(String).
        List<CatalogEntry> gotKeys = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_7_10, buildMvmap(HostAbi.MC_1_7_10, baseMv17(true)), loader(), new HostDiagRing());
        verify1710Result("getKeys+getObject", gotKeys);

        // Path 2: Iterable + getNameForObject(Object) (matches current builtin.blood).
        List<CatalogEntry> gotIter = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_7_10, buildMvmap(HostAbi.MC_1_7_10, baseMv17(false)), loader(), new HostDiagRing());
        verify1710Result("Iterable+getNameForObject", gotIter);

        // Path 3: 1.7.10 CreativeTabs identity fallback when getTabLabel and getCreativeTab are unmapped.
        List<MvEntry> mvNoTabLabel = new ArrayList<MvEntry>();
        List<MvEntry> base17 = baseMv17(false);
        for (int i = 0; i < base17.size(); i++) {
            MvEntry e = base17.get(i);
            if (!e.key.contains("getTabLabel") && !e.key.contains("getCreativeTab")) {
                mvNoTabLabel.add(e);
            }
        }
        List<CatalogEntry> gotNoLabel = VanillaRegistryCatalog.collectFromRegistries(
            HostAbi.MC_1_7_10, buildMvmap(HostAbi.MC_1_7_10, mvNoTabLabel), loader(), new HostDiagRing());
        verify1710Result("1.7.10 tab identity fallback", gotNoLabel);
    }

    private static void verify1710Result(String label, List<CatalogEntry> got) {
        checkEq(5, got.size(), label + ": 3 items + water + lava");
        Map<String, CatalogEntry> byId = indexById(got);
        check(!byId.containsKey("minecraft:air"), label + ": air skipped");
        check(!byId.containsKey("minecraft:empty"), label + ": empty skipped");

        CatalogEntry stone = byId.get("minecraft:stone");
        checkEq("Stone", stone.displayName(), label + ": first stone kept");
        checkEq(64, stone.maxStack(), label + ": stone maxStack");
        checkEq("minecraft:buildingBlocks", stone.tabId(), label + ": stone tab");

        CatalogEntry pick = byId.get("minecraft:iron_pickaxe");
        checkEq("Iron Pickaxe", pick.displayName(), label + ": pick Title Case fallback");
        checkEq(1, pick.maxStack(), label + ": pick stack fallback");
        checkEq(250, pick.maxDamage(), label + ": pick maxDamage");
        checkEq("minecraft:tools", pick.tabId(), label + ": pick tab");

        CatalogEntry compass = byId.get("minecraft:compass");
        checkEq(16, compass.maxStack(), label + ": compass maxStack");
        checkEq("", compass.tabId(), label + ": search tab ignored");

        CatalogEntry water = byId.get("minecraft:water");
        checkEq(VanillaRegistryCatalog.KIND_FLUID, water.kind(), label + ": water fluid present");
        checkEq("Water", water.displayName(), label + ": water name");
        CatalogEntry lava = byId.get("minecraft:lava");
        checkEq(VanillaRegistryCatalog.KIND_FLUID, lava.kind(), label + ": lava fluid present");
        checkEq("Lava", lava.displayName(), label + ": lava name");
    }

    // -------------------------------------------------------------------------
    // Synthetic MVMAP & Assertion Helpers
    // -------------------------------------------------------------------------

    private static List<MvEntry> baseMv21(boolean useKeySet, boolean useEntrySet, boolean useIterable, boolean is26) {
        String idClass = is26 ? "net/minecraft/resources/Identifier" : "net/minecraft/resources/ResourceLocation";
        String idDesc = "L" + idClass + ";";
        List<MvEntry> mv = new ArrayList<MvEntry>();
        addClass(mv, "net/minecraft/core/registries/BuiltInRegistries", FakeBuiltIn21.class);
        addClass(mv, "net/minecraft/core/Registry", FakeRegistry21.class);
        addClass(mv, idClass, FakeLoc.class);
        addClass(mv, "net/minecraft/resources/ResourceKey", FakeResKey.class);
        addClass(mv, "net/minecraft/network/chat/Component", FakeComp.class);
        addClass(mv, "net/minecraft/world/level/ItemLike", FakeItemLike.class);
        addClass(mv, "net/minecraft/world/item/Item", FakeItem21.class);
        addClass(mv, "net/minecraft/world/item/ItemStack", FakeStack21.class);
        addClass(mv, "net/minecraft/world/level/material/Fluid", FakeFluid21.class);
        addClass(mv, "net/minecraft/world/item/CreativeModeTab", FakeTab21.class);

        addField(mv, "net/minecraft/core/registries/BuiltInRegistries", "ITEM", "fItems", true);
        addField(mv, "net/minecraft/core/registries/BuiltInRegistries", "FLUID", "fFluids", true);
        addField(mv, "net/minecraft/core/registries/BuiltInRegistries", "CREATIVE_MODE_TAB", "fTabs", true);
        addField(mv, "net/minecraft/world/item/CreativeModeTab", "displayItems", "fDisplay", false);

        addMethod(mv, idClass, "getNamespace", "()Ljava/lang/String;", "mNs", "()Ljava/lang/String;");
        addMethod(mv, idClass, "getPath", "()Ljava/lang/String;", "mPath", "()Ljava/lang/String;");
        addMethod(mv, "net/minecraft/resources/ResourceKey", is26 ? "identifier" : "location",
            "()" + idDesc, "mLoc", "()" + desc(FakeLoc.class));
        addMethod(mv, "net/minecraft/core/Registry", "key",
            "()Lnet/minecraft/resources/ResourceKey;", "mRegKey", "()" + desc(FakeResKey.class));
        if (useKeySet) {
            addMethod(mv, "net/minecraft/core/Registry", "keySet", "()Ljava/util/Set;", "mKeys", "()Ljava/util/Set;");
            addMethod(mv, "net/minecraft/core/Registry", is26 ? "getValue" : "get",
                "(" + idDesc + ")Ljava/lang/Object;", is26 ? "mGetVal26" : "mGet",
                "(" + desc(FakeLoc.class) + ")Ljava/lang/Object;");
        }
        if (useEntrySet) {
            addMethod(mv, "net/minecraft/core/Registry", "entrySet", "()Ljava/util/Set;", "mEntries", "()Ljava/util/Set;");
        }
        if (useIterable) {
            addMethod(mv, "net/minecraft/core/Registry", "getKey",
                "(Ljava/lang/Object;)" + idDesc, "mKeyOf", "(Ljava/lang/Object;)" + desc(FakeLoc.class));
        }

        addMethod(mv, "net/minecraft/network/chat/Component", "getString", "()Ljava/lang/String;", "mStr", "()Ljava/lang/String;");
        addMethod(mv, "net/minecraft/world/item/Item", "getDefaultMaxStackSize", "()I", "mDefMaxStack", "()I");
        addMethod(mv, "net/minecraft/world/item/Item", "getDefaultInstance",
            "()Lnet/minecraft/world/item/ItemStack;", "mDefStack", "()" + desc(FakeStack21.class));
        if (useKeySet && !is26) {
            addMethod(mv, "net/minecraft/world/item/Item", "getMaxDamage", "()I", "mMaxDmg", "()I");
        }
        if (is26) {
            addMethod(mv, "net/minecraft/world/item/Item", "getName",
                "()Lnet/minecraft/network/chat/Component;", "mName26", "()" + desc(FakeComp.class));
        } else {
            addMethod(mv, "net/minecraft/world/item/Item", "getDescription",
                "()Lnet/minecraft/network/chat/Component;", "mDesc", "()" + desc(FakeComp.class));
        }
        addMethod(mv, "net/minecraft/world/level/material/Fluid", "getDescription",
            "()Lnet/minecraft/network/chat/Component;", "mDesc", "()" + desc(FakeComp.class));
        addMethod(mv, "net/minecraft/world/item/ItemStack", "getItem",
            "()Lnet/minecraft/world/item/Item;", "mItem", "()" + desc(FakeItem21.class));
        addMethod(mv, "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "mStackMax", "()I");
        addMethod(mv, "net/minecraft/world/item/ItemStack", "getMaxDamage", "()I", "mStackDmg", "()I");
        return mv;
    }

    private static List<MvEntry> baseMv17(boolean useGetKeys) {
        List<MvEntry> mv = new ArrayList<MvEntry>();
        addClass(mv, "net/minecraft/item/Item", FakeItem17.class);
        addClass(mv, "net/minecraft/item/ItemStack", FakeStack17.class);
        addClass(mv, "net/minecraft/util/RegistryNamespaced", FakeReg17.class);
        addClass(mv, "net/minecraft/creativetab/CreativeTabs", FakeTab17.class);

        addField(mv, "net/minecraft/item/Item", "itemRegistry", "fItemReg", true);
        addField(mv, "net/minecraft/creativetab/CreativeTabs", "tabBlock", "fTabBlock", true);
        addField(mv, "net/minecraft/creativetab/CreativeTabs", "tabTools", "fTabTools", true);

        if (useGetKeys) {
            addMethod(mv, "net/minecraft/util/RegistryNamespaced", "getKeys", "()Ljava/util/Set;", "mGetKeys", "()Ljava/util/Set;");
            addMethod(mv, "net/minecraft/util/RegistryNamespaced", "getObject",
                "(Ljava/lang/String;)Ljava/lang/Object;", "mGetObj", "(Ljava/lang/String;)Ljava/lang/Object;");
        } else {
            addMethod(mv, "net/minecraft/util/RegistryNamespaced", "getNameForObject",
                "(Ljava/lang/Object;)Ljava/lang/String;", "mNameFor", "(Ljava/lang/Object;)Ljava/lang/String;");
        }

        addMethod(mv, "net/minecraft/item/Item", "getItemStackLimit", "()I", "mLimit", "()I");
        addMethod(mv, "net/minecraft/item/Item", "getMaxDamage", "()I", "mDamage", "()I");
        addMethod(mv, "net/minecraft/item/Item", "getItemStackDisplayName",
            "(Lnet/minecraft/item/ItemStack;)Ljava/lang/String;", "mDisplayName",
            "(" + desc(FakeStack17.class) + ")Ljava/lang/String;");
        addMethod(mv, "net/minecraft/item/Item", "getCreativeTab",
            "()Lnet/minecraft/creativetab/CreativeTabs;", "mTab", "()" + desc(FakeTab17.class));
        addMethod(mv, "net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "mMaxStack", "()I");
        addMethod(mv, "net/minecraft/creativetab/CreativeTabs", "getTabLabel", "()Ljava/lang/String;", "mLabel", "()Ljava/lang/String;");
        return mv;
    }

    private static final class MvEntry {
        final long hash;
        final String key;
        final String name;
        final String desc;
        final int flags;

        MvEntry(String key, String name, String desc, int flags) {
            this.hash = Xxh64.hash(key);
            this.key = key;
            this.name = name;
            this.desc = desc;
            this.flags = flags;
        }
    }

    private static void addClass(List<MvEntry> mv, String mojang, Class<?> target) {
        mv.add(new MvEntry("C\t" + mojang, internal(target), "", SymbolTable.KIND_CLASS));
    }

    private static void addField(List<MvEntry> mv, String owner, String mojangName, String targetName, boolean isStatic) {
        int flags = SymbolTable.KIND_FIELD | (isStatic ? SymbolTable.FLAG_STATIC : 0);
        mv.add(new MvEntry("F\t" + owner + "\t" + mojangName, targetName, "", flags));
    }

    private static void addMethod(
        List<MvEntry> mv,
        String owner,
        String mojangName,
        String mojangDesc,
        String targetName,
        String targetDesc
    ) {
        mv.add(new MvEntry("M\t" + owner + "\t" + mojangName + "\t" + mojangDesc,
            targetName, targetDesc, SymbolTable.KIND_METHOD));
    }

    private static String internal(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    private static String desc(Class<?> c) {
        return "L" + internal(c) + ";";
    }

    private static ClassLoader loader() {
        return VanillaRegistryCatalogTest.class.getClassLoader();
    }

    private static SymbolTable buildMvmap(int mcCode, List<MvEntry> input) throws IOException {
        List<MvEntry> list = new ArrayList<MvEntry>(input);
        Collections.sort(list, new Comparator<MvEntry>() {
            @Override
            public int compare(MvEntry a, MvEntry b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                return c != 0 ? c : a.key.compareTo(b.key);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = list.size();
        int[] ko = new int[n];
        int[] kl = new int[n];
        int[] no = new int[n];
        int[] nl = new int[n];
        int[] doff = new int[n];
        int[] dl = new int[n];
        int cc = 0;
        int fc = 0;
        int mc = 0;
        for (int i = 0; i < n; i++) {
            MvEntry e = list.get(i);
            byte[] kb = e.key.getBytes(StandardCharsets.UTF_8);
            byte[] nb = e.name.getBytes(StandardCharsets.UTF_8);
            byte[] db = e.desc.getBytes(StandardCharsets.UTF_8);
            ko[i] = pool.size();
            kl[i] = kb.length;
            pool.write(kb);
            no[i] = pool.size();
            nl[i] = nb.length;
            pool.write(nb);
            if (db.length > 0) {
                doff[i] = pool.size();
                dl[i] = db.length;
                pool.write(db);
            }
            int kind = e.flags & SymbolTable.KIND_MASK;
            if (kind == SymbolTable.KIND_CLASS) {
                cc++;
            } else if (kind == SymbolTable.KIND_FIELD) {
                fc++;
            } else {
                mc++;
            }
        }
        byte[] poolBytes = pool.toByteArray();
        int bodyLen = SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES + poolBytes.length;
        byte[] out = new byte[bodyLen + SymbolTable.CHECKSUM_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, cc);
        Xxh64.putLe32(out, 16, fc);
        Xxh64.putLe32(out, 20, mc);
        Xxh64.putLe32(out, 24, poolBytes.length);
        for (int i = 0; i < n; i++) {
            MvEntry e = list.get(i);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            Xxh64.putLe32(out, off, (int) e.hash);
            Xxh64.putLe32(out, off + 4, (int) (e.hash >>> 32));
            Xxh64.putLe32(out, off + 8, ko[i]);
            Xxh64.putLe32(out, off + 12, kl[i]);
            Xxh64.putLe32(out, off + 16, no[i]);
            Xxh64.putLe32(out, off + 20, nl[i]);
            Xxh64.putLe32(out, off + 24, doff[i]);
            Xxh64.putLe32(out, off + 28, dl[i]);
            Xxh64.putLe32(out, off + 32, e.flags);
        }
        System.arraycopy(poolBytes, 0, out, SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES, poolBytes.length);
        byte[] digest = Blake3.hash(out, 0, bodyLen);
        System.arraycopy(digest, 0, out, bodyLen, SymbolTable.CHECKSUM_BYTES);
        return SymbolTable.parse(out);
    }

    private static Map<String, CatalogEntry> indexById(List<CatalogEntry> list) {
        Map<String, CatalogEntry> map = new LinkedHashMap<String, CatalogEntry>(list.size());
        for (int i = 0; i < list.size(); i++) {
            CatalogEntry e = list.get(i);
            map.put(e.id(), e);
        }
        return map;
    }

    private static boolean hasDiag(HostDiagRing ring, String code) {
        List<HostDiagRing.Entry> snap = ring.snapshot();
        for (int i = 0; i < snap.size(); i++) {
            if (code.equals(snap.get(i).code())) {
                return true;
            }
        }
        return false;
    }

    private interface ThrowingRunnable {
        void run();
    }

    private static void expectDecodeReject(String label, final byte[] bytes) {
        expectThrows(IllegalArgumentException.class, label, new ThrowingRunnable() {
            @Override
            public void run() {
                VanillaRegistryCatalog.decode(bytes);
            }
        });
    }

    private static void expectThrows(Class<? extends Throwable> type, String label, ThrowingRunnable body) {
        try {
            body.run();
        } catch (Throwable t) {
            if (type.isInstance(t)) {
                passed++;
                return;
            }
            fail(label + ": expected " + type.getSimpleName() + ", got " + t);
            return;
        }
        fail(label + ": expected " + type.getSimpleName() + ", but no exception thrown");
    }

    private static void check(boolean cond, String label) {
        if (cond) {
            passed++;
        } else {
            fail(label);
        }
    }

    private static void checkEq(Object expected, Object actual, String label) {
        if (expected == null ? actual == null : expected.equals(actual)) {
            passed++;
        } else {
            fail(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(int expected, int actual, String label) {
        if (expected == actual) {
            passed++;
        } else {
            fail(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void fail(String msg) {
        failed++;
        System.err.println("FAIL: " + msg);
    }
}
