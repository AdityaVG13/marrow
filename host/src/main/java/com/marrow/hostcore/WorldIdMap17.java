package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.CRC32;

/**
 * Pure Java 8 reader, writer, and runtime binding map for Minecraft 1.7.10 {@code MTLV}
 * {@code registry_remap.msav} files.
 *
 * <p>Wire-compatible (byte-for-byte on {@link #encode()}) with {@code packages/core/save/tlv.blood}
 * and {@code packages/core/save/remap.blood}. Preserves existing numeric IDs across mod additions,
 * removals, and load-order changes, tombstones removed IDs until explicitly compacted, and keeps
 * fresh block IDs in {@code 176..=4095} and item IDs in {@code 4096..=31999}.
 *
 * <p>Also maintains transient runtime {@code defId -> blockObj/itemObj} and
 * {@code defId -> numericId} tables so callers such as {@code ContentBridge17} never pass a
 * 0-based {@code defId} directly to {@code Block.getBlockById}.
 */
public final class WorldIdMap17 {
    /** Current MTLV container format version (1). */
    public static final int TLV_FORMAT_VERSION = 1;

    /** Fixed byte length of the MTLV header (magic + version + schema_ver). */
    public static final int TLV_HEADER_BYTES = 8;

    /** Fixed byte length of the trailing IEEE CRC-32 footer. */
    public static final int TLV_FOOTER_BYTES = 4;

    /** Minimum valid byte length of an MTLV frame. */
    public static final int TLV_MIN_BYTES = 12;

    /** Maximum allowed nesting depth of MTLV Nested containers (root is depth 0). */
    public static final int TLV_MAX_DEPTH = 32;

    /** Maximum accepted remap file size on disk (64 MiB). */
    public static final int MAX_FILE_BYTES = 64 * 1024 * 1024;

    /** Schema version stored in the MTLV header of {@code registry_remap.msav}. */
    public static final int REMAP_SCHEMA_VERSION = 1;

    /** Canonical filename for a world's persisted registry remap table. */
    public static final String REMAP_FILE_NAME = "registry_remap.msav";

    /** Relative path inside a world save directory for the remap table. */
    public static final String REMAP_REL_PATH = "data/marrow/registry_remap.msav";

    /** First modded block ID in Minecraft 1.7.10 (vanilla occupies 0..=175). */
    public static final int BLOCK_ID_MIN = 176;

    /** First reserved vanilla item ID inside 0..=4095 (iron shovel..command-block minecart). */
    public static final int RESERVED_VANILLA_ITEM_MIN_1 = 256;

    /** Last reserved vanilla item ID in the primary vanilla item range. */
    public static final int RESERVED_VANILLA_ITEM_MAX_1 = 422;

    /** First reserved vanilla music-disc item ID inside 0..=4095. */
    public static final int RESERVED_VANILLA_ITEM_MIN_2 = 2256;

    /** Last reserved vanilla music-disc item ID inside 0..=4095. */
    public static final int RESERVED_VANILLA_ITEM_MAX_2 = 2267;

    /** Last valid block ID in Minecraft 1.7.10 (4096 total slots 0..=4095). */
    public static final int BLOCK_ID_MAX = 4095;

    /** Total allocatable block IDs in {@code 176..=4095} excluding {@code 256..=422} and {@code 2256..=2267}. */
    public static final int BLOCK_ID_CAPACITY = (BLOCK_ID_MAX - BLOCK_ID_MIN + 1)
            - (RESERVED_VANILLA_ITEM_MAX_1 - RESERVED_VANILLA_ITEM_MIN_1 + 1)
            - (RESERVED_VANILLA_ITEM_MAX_2 - RESERVED_VANILLA_ITEM_MIN_2 + 1);

    /**
     * Returns {@code true} when {@code id} falls inside Minecraft 1.7.10's reserved vanilla item
     * ID ranges ({@code 256..=422} or {@code 2256..=2267}), which modded blocks must skip so their
     * companion {@code ItemBlock} never collides with a vanilla item.
     */
    public static boolean isReservedVanillaBlockId(int id) {
        return (id >= RESERVED_VANILLA_ITEM_MIN_1 && id <= RESERVED_VANILLA_ITEM_MAX_1)
                || (id >= RESERVED_VANILLA_ITEM_MIN_2 && id <= RESERVED_VANILLA_ITEM_MAX_2);
    }

    /** First modded item ID in Minecraft 1.7.10. */
    public static final int ITEM_ID_MIN = 4096;

    /** Last valid item ID in Minecraft 1.7.10 (32000 total slots 0..=31999). */
    public static final int ITEM_ID_MAX = 31999;

    /** First modded fluid ID (vanilla water/lava reserve 0..=1). */
    public static final int FLUID_ID_MIN = 2;

    /** Last modded fluid ID. */
    public static final int FLUID_ID_MAX = 65535;

    /** First modded entity ID. */
    public static final int ENTITY_ID_MIN = 200;

    /** Last modded entity ID. */
    public static final int ENTITY_ID_MAX = 65535;

    /** First modded biome ID (vanilla occupies 0..=39). */
    public static final int BIOME_ID_MIN = 40;

    /** Last base modded biome ID (mutated biomes occupy 128..=255). */
    public static final int BIOME_ID_MAX = 127;

    private static final int TLV_FIELD_HEADER_BYTES = 3;
    private static final int WT_END = 0;
    private static final int WT_U8 = 1;
    private static final int WT_U16 = 2;
    private static final int WT_U32 = 3;
    private static final int WT_U64 = 4;
    private static final int WT_I64 = 5;
    private static final int WT_F32 = 6;
    private static final int WT_F64 = 7;
    private static final int WT_BOOL = 8;
    private static final int WT_BYTES = 9;
    private static final int WT_STR = 10;
    private static final int WT_NESTED = 11;

    private static final int REMAP_TAG_BLOCKS = 1;
    private static final int REMAP_TAG_ITEMS = 2;
    private static final int REMAP_TAG_FLUIDS = 3;
    private static final int REMAP_TAG_ENTITIES = 4;
    private static final int REMAP_TAG_BIOMES = 5;

    private static final int TBL_TAG_MIN_ID = 1;
    private static final int TBL_TAG_MAX_ID = 2;
    private static final int TBL_TAG_NEXT_CANDIDATE = 3;
    private static final int TBL_TAG_ENTRY = 4;

    private static final int ENT_TAG_NAME = 1;
    private static final int ENT_TAG_ID = 2;
    private static final int ENT_TAG_TOMBSTONED = 3;

    /** Registry category tracked inside {@code registry_remap.msav}. */
    public enum Kind {
        BLOCK(REMAP_TAG_BLOCKS, BLOCK_ID_MIN, BLOCK_ID_MAX),
        ITEM(REMAP_TAG_ITEMS, ITEM_ID_MIN, ITEM_ID_MAX),
        FLUID(REMAP_TAG_FLUIDS, FLUID_ID_MIN, FLUID_ID_MAX),
        ENTITY(REMAP_TAG_ENTITIES, ENTITY_ID_MIN, ENTITY_ID_MAX),
        BIOME(REMAP_TAG_BIOMES, BIOME_ID_MIN, BIOME_ID_MAX);

        final int tag;
        final int defaultMinId;
        final int defaultMaxId;

        Kind(int tag, int defaultMinId, int defaultMaxId) {
            this.tag = tag;
            this.defaultMinId = defaultMinId;
            this.defaultMaxId = defaultMaxId;
        }
    }

    /** Counts reported when reconciling a registry against currently loaded {@code namespace:path} keys. */
    public static final class Diff {
        public static final Diff EMPTY = new Diff(0, 0, 0, 0);

        public final int preserved;
        public final int added;
        public final int missing;
        public final int overflow;

        public Diff(int preserved, int added, int missing, int overflow) {
            this.preserved = preserved;
            this.added = added;
            this.missing = missing;
            this.overflow = overflow;
        }

        public static Diff empty() {
            return EMPTY;
        }

        public static Diff add(Diff a, Diff b) {
            return new Diff(a.preserved + b.preserved, a.added + b.added,
                    a.missing + b.missing, a.overflow + b.overflow);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Diff)) {
                return false;
            }
            Diff o = (Diff) obj;
            return preserved == o.preserved && added == o.added
                    && missing == o.missing && overflow == o.overflow;
        }

        @Override
        public int hashCode() {
            int h = preserved;
            h = 31 * h + added;
            h = 31 * h + missing;
            h = 31 * h + overflow;
            return h;
        }

        @Override
        public String toString() {
            return "Diff(preserved=" + preserved + ", added=" + added
                    + ", missing=" + missing + ", overflow=" + overflow + ")";
        }
    }

    private static final class Entry {
        final String name;
        final int id;
        boolean tombstoned;

        Entry(String name, int id, boolean tombstoned) {
            this.name = name;
            this.id = id;
            this.tombstoned = tombstoned;
        }
    }

    private static final class PendingName {
        final String name;
        final byte[] utf8;

        PendingName(String name, byte[] utf8) {
            this.name = name;
            this.utf8 = utf8;
        }
    }

    private static final Comparator<PendingName> PENDING_UTF8_ORDER = new Comparator<PendingName>() {
        @Override
        public int compare(PendingName a, PendingName b) {
            return compareUnsignedBytes(a.utf8, b.utf8);
        }
    };

    private static final Comparator<Entry> ENTRY_ID_ORDER = new Comparator<Entry>() {
        @Override
        public int compare(Entry a, Entry b) {
            return Integer.compareUnsigned(a.id, b.id);
        }
    };

    private static final class Table {
        int minId;
        int maxId;
        int nextCandidate;
        final boolean skipReservedVanillaItems;
        final ArrayList<Entry> entries = new ArrayList<Entry>();
        final HashMap<String, Integer> nameToIdx = new HashMap<String, Integer>();
        final HashMap<Integer, Integer> idToIdx = new HashMap<Integer, Integer>();

        Table(int minId, int maxId, boolean skipReservedVanillaItems) {
            int hi = Integer.compareUnsigned(maxId, minId) < 0 ? minId : maxId;
            this.minId = minId;
            this.maxId = hi;
            this.skipReservedVanillaItems = skipReservedVanillaItems;
            this.nextCandidate = skipReservedIfNeeded(minId, minId, hi);
        }

        private boolean isReserved(int id) {
            return skipReservedVanillaItems && isReservedVanillaBlockId(id);
        }

        private int skipReservedIfNeeded(long cur, int loInt, int hiInt) {
            if (!skipReservedVanillaItems) {
                return (int) cur;
            }
            long lo = Integer.toUnsignedLong(loInt);
            long hi = Integer.toUnsignedLong(hiInt);
            long c = cur;
            if (c >= RESERVED_VANILLA_ITEM_MIN_1 && c <= RESERVED_VANILLA_ITEM_MAX_1) {
                c = RESERVED_VANILLA_ITEM_MAX_1 + 1L;
            }
            if (c >= RESERVED_VANILLA_ITEM_MIN_2 && c <= RESERVED_VANILLA_ITEM_MAX_2) {
                c = RESERVED_VANILLA_ITEM_MAX_2 + 1L;
            }
            return c <= hi ? (int) c : (int) lo;
        }

        boolean setRange(int lo, int hi) {
            if (Integer.compareUnsigned(lo, hi) > 0) {
                return false;
            }
            this.minId = lo;
            this.maxId = hi;
            if (Integer.compareUnsigned(nextCandidate, lo) < 0
                    || Integer.compareUnsigned(nextCandidate, hi) > 0) {
                nextCandidate = skipReservedIfNeeded(Integer.toUnsignedLong(lo), lo, hi);
            }
            return true;
        }

        boolean insertRaw(String name, int id, boolean tomb) {
            if (name == null || name.isEmpty()) {
                return false;
            }
            Integer idBox = Integer.valueOf(id);
            if (nameToIdx.containsKey(name) || idToIdx.containsKey(idBox)) {
                return false;
            }
            Integer idx = Integer.valueOf(entries.size());
            nameToIdx.put(name, idx);
            idToIdx.put(idBox, idx);
            entries.add(new Entry(name, id, tomb));
            return true;
        }

        long idOf(String name, boolean includeTombstone) {
            if (name == null) {
                return -1L;
            }
            Integer idx = nameToIdx.get(name);
            if (idx == null) {
                return -1L;
            }
            Entry e = entries.get(idx.intValue());
            if (!includeTombstone && e.tombstoned) {
                return -1L;
            }
            return Integer.toUnsignedLong(e.id);
        }

        String nameOf(int id, boolean includeTombstone) {
            Integer idx = idToIdx.get(Integer.valueOf(id));
            if (idx == null) {
                return null;
            }
            Entry e = entries.get(idx.intValue());
            if (!includeTombstone && e.tombstoned) {
                return null;
            }
            return e.name;
        }

        boolean isTombstoned(int id) {
            Integer idx = idToIdx.get(Integer.valueOf(id));
            return idx != null && entries.get(idx.intValue()).tombstoned;
        }

        int activeCount() {
            int count = 0;
            for (int i = 0; i < entries.size(); i++) {
                if (!entries.get(i).tombstoned) {
                    count++;
                }
            }
            return count;
        }

        int tombstoneCount() {
            return entries.size() - activeCount();
        }

        boolean allIdsAtMost(int limit) {
            for (int i = 0; i < entries.size(); i++) {
                if (Integer.compareUnsigned(entries.get(i).id, limit) > 0) {
                    return false;
                }
            }
            return true;
        }

        long allocId() {
            long lo = Integer.toUnsignedLong(minId);
            long hi = Integer.toUnsignedLong(maxId);
            long nc = Integer.toUnsignedLong(nextCandidate);
            long start = (nc >= lo && nc <= hi) ? nc : lo;
            for (long cur = start; cur <= hi; cur++) {
                int cand = (int) cur;
                if (isReserved(cand)) {
                    cur = cand <= RESERVED_VANILLA_ITEM_MAX_1
                            ? RESERVED_VANILLA_ITEM_MAX_1
                            : RESERVED_VANILLA_ITEM_MAX_2;
                    continue;
                }
                if (!idToIdx.containsKey(Integer.valueOf(cand))) {
                    nextCandidate = cur < hi ? skipReservedIfNeeded(cur + 1L, minId, maxId) : minId;
                    return cur;
                }
            }
            for (long cur = lo; cur < start; cur++) {
                int cand = (int) cur;
                if (isReserved(cand)) {
                    cur = cand <= RESERVED_VANILLA_ITEM_MAX_1
                            ? RESERVED_VANILLA_ITEM_MAX_1
                            : RESERVED_VANILLA_ITEM_MAX_2;
                    continue;
                }
                if (!idToIdx.containsKey(Integer.valueOf(cand))) {
                    nextCandidate = cur < hi ? skipReservedIfNeeded(cur + 1L, minId, maxId) : minId;
                    return cur;
                }
            }
            return -1L;
        }

        Diff reconcile(Collection<String> activeNames) {
            int origLen = entries.size();
            boolean[] seen = new boolean[origLen];
            boolean[] relocate = null;
            Set<String> pendingSet = new HashSet<String>();
            List<PendingName> pending = new ArrayList<PendingName>();
            int preserved = 0;
            if (activeNames != null) {
                for (String name : activeNames) {
                    if (name == null || name.isEmpty()) {
                        continue;
                    }
                    Integer idxBox = nameToIdx.get(name);
                    if (idxBox != null) {
                        int idx = idxBox.intValue();
                        if (!seen[idx]) {
                            seen[idx] = true;
                            Entry existing = entries.get(idx);
                            if (isReserved(existing.id)) {
                                if (relocate == null) {
                                    relocate = new boolean[origLen];
                                }
                                relocate[idx] = true;
                                if (pendingSet.add(name)) {
                                    pending.add(new PendingName(name, name.getBytes(StandardCharsets.UTF_8)));
                                }
                            } else {
                                existing.tombstoned = false;
                                preserved++;
                            }
                        }
                    } else if (pendingSet.add(name)) {
                        pending.add(new PendingName(name, name.getBytes(StandardCharsets.UTF_8)));
                    }
                }
            }
            int missing = 0;
            for (int j = 0; j < origLen; j++) {
                if (!seen[j] && !entries.get(j).tombstoned) {
                    entries.get(j).tombstoned = true;
                    missing++;
                }
            }
            if (relocate != null) {
                ArrayList<Entry> kept = new ArrayList<Entry>(entries.size());
                nameToIdx.clear();
                idToIdx.clear();
                for (int j = 0; j < origLen; j++) {
                    if (!relocate[j]) {
                        Entry e = entries.get(j);
                        Integer newIdx = Integer.valueOf(kept.size());
                        kept.add(e);
                        nameToIdx.put(e.name, newIdx);
                        idToIdx.put(Integer.valueOf(e.id), newIdx);
                    }
                }
                entries.clear();
                entries.addAll(kept);
            }
            if (pending.size() > 1) {
                Collections.sort(pending, PENDING_UTF8_ORDER);
            }
            int added = 0;
            int overflow = 0;
            boolean exhausted = false;
            for (int k = 0; k < pending.size(); k++) {
                if (exhausted) {
                    overflow++;
                } else {
                    long id = allocId();
                    if (id >= 0L) {
                        insertRaw(pending.get(k).name, (int) id, false);
                        added++;
                    } else {
                        exhausted = true;
                        overflow++;
                    }
                }
            }
            return new Diff(preserved, added, missing, overflow);
        }

        int compact() {
            int removed = 0;
            ArrayList<Entry> kept = new ArrayList<Entry>(entries.size());
            nameToIdx.clear();
            idToIdx.clear();
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (e.tombstoned) {
                    removed++;
                } else {
                    Integer idx = Integer.valueOf(kept.size());
                    kept.add(e);
                    nameToIdx.put(e.name, idx);
                    idToIdx.put(Integer.valueOf(e.id), idx);
                }
            }
            entries.clear();
            entries.addAll(kept);
            if (removed > 0) {
                nextCandidate = skipReservedIfNeeded(Integer.toUnsignedLong(minId), minId, maxId);
            }
            return removed;
        }
    }

    private static final class DecodeOutcome {
        final WorldIdMap17 map;
        final String error;

        DecodeOutcome(WorldIdMap17 map, String error) {
            this.map = map;
            this.error = error;
        }
    }

    private static final class TlvField {
        final int tag;
        final int wireType;
        final int valueStart;
        final int valueEnd;

        TlvField(int tag, int wireType, int valueStart, int valueEnd) {
            this.tag = tag;
            this.wireType = wireType;
            this.valueStart = valueStart;
            this.valueEnd = valueEnd;
        }
    }

    private static final class TlvWriter {
        private byte[] buf;
        private int len;
        private final int[] openLenOffs = new int[TLV_MAX_DEPTH];
        private int openDepth;

        TlvWriter(int schemaVer, int initialCap) {
            this.buf = new byte[Math.max(64, initialCap + TLV_MIN_BYTES)];
            buf[0] = 0x4D; // 'M'
            buf[1] = 0x54; // 'T'
            buf[2] = 0x4C; // 'L'
            buf[3] = 0x56; // 'V'
            len = 4;
            writeU16Le(TLV_FORMAT_VERSION);
            writeU16Le(schemaVer);
        }

        void putU32(int tag, int v) {
            writeHeader(tag, WT_U32);
            writeU32Le(v);
        }

        void putBool(int tag, boolean v) {
            writeHeader(tag, WT_BOOL);
            ensure(1);
            buf[len++] = (byte) (v ? 1 : 0);
        }

        void putStr(int tag, String s) {
            byte[] raw = s.getBytes(StandardCharsets.UTF_8);
            writeHeader(tag, WT_STR);
            writeU32Le(raw.length);
            if (raw.length > 0) {
                ensure(raw.length);
                System.arraycopy(raw, 0, buf, len, raw.length);
                len += raw.length;
            }
        }

        void beginNested(int tag) {
            if (openDepth >= TLV_MAX_DEPTH) {
                throw new IllegalStateException("MTLV nesting depth exceeded");
            }
            writeHeader(tag, WT_NESTED);
            openLenOffs[openDepth++] = len;
            writeU32Le(0);
        }

        void endNested() {
            if (openDepth == 0) {
                throw new IllegalStateException("MTLV unmatched endNested");
            }
            int lenOff = openLenOffs[--openDepth];
            int bodyLen = len - (lenOff + 4);
            patchU32Le(lenOff, bodyLen);
        }

        byte[] finish() {
            if (openDepth != 0) {
                throw new IllegalStateException("MTLV unclosed nested container");
            }
            CRC32 crc = new CRC32();
            crc.update(buf, 0, len);
            writeU32Le((int) crc.getValue());
            return Arrays.copyOf(buf, len);
        }

        private void writeHeader(int tag, int wt) {
            writeU16Le(tag);
            ensure(1);
            buf[len++] = (byte) wt;
        }

        private void writeU16Le(int v) {
            ensure(2);
            buf[len++] = (byte) (v & 0xFF);
            buf[len++] = (byte) ((v >>> 8) & 0xFF);
        }

        private void writeU32Le(int v) {
            ensure(4);
            buf[len++] = (byte) (v & 0xFF);
            buf[len++] = (byte) ((v >>> 8) & 0xFF);
            buf[len++] = (byte) ((v >>> 16) & 0xFF);
            buf[len++] = (byte) ((v >>> 24) & 0xFF);
        }

        private void patchU32Le(int at, int v) {
            buf[at] = (byte) (v & 0xFF);
            buf[at + 1] = (byte) ((v >>> 8) & 0xFF);
            buf[at + 2] = (byte) ((v >>> 16) & 0xFF);
            buf[at + 3] = (byte) ((v >>> 24) & 0xFF);
        }

        private void ensure(int extra) {
            if (extra < 0 || extra > Integer.MAX_VALUE - len) {
                throw new IllegalStateException("MTLV payload exceeds maximum byte length");
            }
            int need = len + extra;
            if (need <= buf.length) {
                return;
            }
            int next = buf.length << 1;
            if (next < 0 || next < need) {
                next = need;
            }
            buf = Arrays.copyOf(buf, next);
        }
    }

    private final EnumMap<Kind, Table> tables = new EnumMap<Kind, Table>(Kind.class);
    private final ConcurrentHashMap<Integer, Object> defToBlockObj =
            new ConcurrentHashMap<Integer, Object>();
    private final ConcurrentHashMap<Integer, Object> defToItemObj =
            new ConcurrentHashMap<Integer, Object>();
    private final ConcurrentHashMap<Integer, Integer> defToBlockNumericId =
            new ConcurrentHashMap<Integer, Integer>();
    private final ConcurrentHashMap<Integer, Integer> defToItemNumericId =
            new ConcurrentHashMap<Integer, Integer>();
    private final Map<Integer, Object> defToBlockObjView =
            Collections.unmodifiableMap(defToBlockObj);
    private final Map<Integer, Object> defToItemObjView =
            Collections.unmodifiableMap(defToItemObj);
    private final Map<Integer, Integer> defToBlockNumericIdView =
            Collections.unmodifiableMap(defToBlockNumericId);
    private final Map<Integer, Integer> defToItemNumericIdView =
            Collections.unmodifiableMap(defToItemNumericId);
    private final ConcurrentHashMap<Integer, String> defToBlockName =
            new ConcurrentHashMap<Integer, String>();

    /** Creates an empty {@code WorldIdMap17} configured with canonical Minecraft 1.7.10 ID ranges. */
    public WorldIdMap17() {
        for (Kind k : Kind.values()) {
            tables.put(k, new Table(k.defaultMinId, k.defaultMaxId, k == Kind.BLOCK));
        }
    }

    /**
     * Builds {@code <worldDir>/data/marrow/registry_remap.msav}, stripping any trailing slash or
     * backslash on {@code worldDir}. Returns {@link #REMAP_REL_PATH} when {@code worldDir} is
     * {@code null} or empty.
     */
    public static String buildRemapPath(String worldDir) {
        if (worldDir == null || worldDir.isEmpty()) {
            return REMAP_REL_PATH;
        }
        int end = worldDir.length();
        while (end > 0) {
            char c = worldDir.charAt(end - 1);
            if (c == '/' || c == '\\') {
                end--;
            } else {
                break;
            }
        }
        if (end == 0) {
            return REMAP_REL_PATH;
        }
        return worldDir.substring(0, end) + "/" + REMAP_REL_PATH;
    }

    /** Encodes all five registry tables deterministically into a CRC-32-protected {@code MTLV} frame. */
    public synchronized byte[] encode() {
        TlvWriter w = new TlvWriter(REMAP_SCHEMA_VERSION, 128);
        for (Kind k : Kind.values()) {
            encodeTable(w, k.tag, tables.get(k));
        }
        return w.finish();
    }

    private static void encodeTable(TlvWriter w, int tag, Table t) {
        w.beginNested(tag);
        w.putU32(TBL_TAG_MIN_ID, t.minId);
        w.putU32(TBL_TAG_MAX_ID, t.maxId);
        w.putU32(TBL_TAG_NEXT_CANDIDATE, t.nextCandidate);
        ArrayList<Entry> sorted = new ArrayList<Entry>(t.entries);
        if (sorted.size() > 1) {
            Collections.sort(sorted, ENTRY_ID_ORDER);
        }
        for (int i = 0; i < sorted.size(); i++) {
            Entry e = sorted.get(i);
            w.beginNested(TBL_TAG_ENTRY);
            w.putStr(ENT_TAG_NAME, e.name);
            w.putU32(ENT_TAG_ID, e.id);
            if (e.tombstoned) {
                w.putBool(ENT_TAG_TOMBSTONED, true);
            }
            w.endNested();
        }
        w.endNested();
    }

    /**
     * Decodes and validates a {@code WorldIdMap17} from an {@code MTLV} frame.
     *
     * @throws IllegalArgumentException if the frame or any contained table violates the format or
     *                                  Minecraft 1.7.10 block/item upper bounds
     */
    public static WorldIdMap17 decode(byte[] raw) {
        DecodeOutcome out = decodeInternal(raw);
        if (out.error != null) {
            throw new IllegalArgumentException("invalid MTLV registry_remap: " + out.error);
        }
        return out.map;
    }

    /** Decodes and validates a {@code WorldIdMap17}, returning {@code null} on any error. */
    public static WorldIdMap17 tryDecode(byte[] raw) {
        return decodeInternal(raw).map;
    }

    /** Reads and decodes a {@code registry_remap.msav} file from disk without modifying it. */
    public static WorldIdMap17 readFile(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path is null");
        }
        long size = Files.size(path);
        if (size > MAX_FILE_BYTES) {
            throw new IllegalArgumentException(
                    "invalid MTLV registry_remap: file exceeds " + MAX_FILE_BYTES + " bytes (" + size + ")");
        }
        byte[] raw = readBoundedBytes(path, MAX_FILE_BYTES);
        if (raw == null) {
            throw new IllegalArgumentException(
                    "invalid MTLV registry_remap: file exceeds " + MAX_FILE_BYTES + " bytes");
        }
        return decode(raw);
    }

    /**
     * Writes this map to {@code path} via a unique sibling temp file and atomic rename, creating
     * parent directories as needed and cleaning up the temp file on failure. Refuses to overwrite
     * an existing non-empty corrupt remap file with an empty map so a failed load cannot destroy
     * recoverable world IDs.
     */
    public void writeFile(Path path) throws IOException {
        if (path == null) {
            throw new IllegalArgumentException("path is null");
        }
        Path abs = path.toAbsolutePath().normalize();
        Path fileNamePath = abs.getFileName();
        if (fileNamePath == null) {
            throw new IllegalArgumentException("path has no file name: " + path);
        }
        boolean empty;
        byte[] encoded;
        synchronized (this) {
            empty = isEmptyLocked();
            encoded = encode();
        }
        if (empty
                && Files.exists(abs, LinkOption.NOFOLLOW_LINKS)
                && Files.isRegularFile(abs, LinkOption.NOFOLLOW_LINKS)) {
            long existingSize = Files.size(abs);
            if (existingSize > 0L) {
                byte[] existingRaw = existingSize > MAX_FILE_BYTES ? null : readBoundedBytes(abs, MAX_FILE_BYTES);
                if (existingRaw == null || tryDecode(existingRaw) == null) {
                    throw new IOException(
                            "Refusing to overwrite corrupt registry remap file with empty map: " + abs);
                }
            }
        }
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        String fileName = fileNamePath.toString();
        Path tmp = Files.createTempFile(parent != null ? parent : abs.getRoot(), "." + fileName + ".", ".tmp");
        boolean moved = false;
        try {
            Files.write(tmp, encoded);
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException cleanupErr) {
                    System.err.println("[Marrow] Failed cleaning up temp remap file " + tmp + ": " + cleanupErr);
                }
            }
        }
    }

    private boolean isEmptyLocked() {
        for (Kind k : Kind.values()) {
            if (!tables.get(k).entries.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readBoundedBytes(Path path, int maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n == 0) {
                    continue;
                }
                if (n > maxBytes - total) {
                    return null;
                }
                out.write(buf, 0, n);
                total += n;
            }
            return out.toByteArray();
        }
    }

    private static DecodeOutcome decodeInternal(byte[] raw) {
        if (raw == null || raw.length < TLV_MIN_BYTES) {
            return new DecodeOutcome(null, "truncated frame");
        }
        if (raw.length > MAX_FILE_BYTES) {
            return new DecodeOutcome(null, "file exceeds " + MAX_FILE_BYTES + " bytes");
        }
        if (raw[0] != 0x4D || raw[1] != 0x54 || raw[2] != 0x4C || raw[3] != 0x56) {
            return new DecodeOutcome(null, "bad MTLV magic");
        }
        int version = le16u(raw, 4);
        if (version != TLV_FORMAT_VERSION) {
            return new DecodeOutcome(null, "unsupported MTLV version: " + version);
        }
        int schemaVer = le16u(raw, 6);
        int bodyEnd = raw.length - TLV_FOOTER_BYTES;
        int storedCrc = le32(raw, bodyEnd);
        CRC32 crc = new CRC32();
        crc.update(raw, 0, bodyEnd);
        if (storedCrc != (int) crc.getValue()) {
            return new DecodeOutcome(null, "CRC-32 mismatch");
        }
        String treeErr = validateTlvTree(raw, TLV_HEADER_BYTES, bodyEnd);
        if (treeErr != null) {
            return new DecodeOutcome(null, treeErr);
        }
        if (schemaVer != REMAP_SCHEMA_VERSION) {
            return new DecodeOutcome(null, "unsupported schema version: " + schemaVer);
        }
        WorldIdMap17 out = new WorldIdMap17();
        int seenMask = 0;
        List<TlvField> topFields = readContainerFields(raw, TLV_HEADER_BYTES, bodyEnd);
        for (int i = 0; i < topFields.size(); i++) {
            TlvField f = topFields.get(i);
            if (f.tag >= REMAP_TAG_BLOCKS && f.tag <= REMAP_TAG_BIOMES) {
                int bit = 1 << (f.tag - 1);
                if ((seenMask & bit) != 0) {
                    return new DecodeOutcome(null, "duplicate registry tag: " + f.tag);
                }
                seenMask |= bit;
                if (f.wireType != WT_NESTED) {
                    return new DecodeOutcome(null, "registry tag " + f.tag + " is not nested");
                }
                Kind kind = kindForTag(f.tag);
                Table tbl = decodeTable(raw, f.valueStart, f.valueEnd, kind == Kind.BLOCK);
                if (tbl == null) {
                    return new DecodeOutcome(null, "malformed table for registry tag " + f.tag);
                }
                out.tables.put(kind, tbl);
            }
        }
        Table blocks = out.tables.get(Kind.BLOCK);
        Table items = out.tables.get(Kind.ITEM);
        if (Integer.compareUnsigned(blocks.maxId, BLOCK_ID_MAX) > 0
                || !blocks.allIdsAtMost(BLOCK_ID_MAX)) {
            return new DecodeOutcome(null, "block ID or maxId exceeds 1.7.10 limit " + BLOCK_ID_MAX);
        }
        if (Integer.compareUnsigned(items.maxId, ITEM_ID_MAX) > 0
                || !items.allIdsAtMost(ITEM_ID_MAX)) {
            return new DecodeOutcome(null, "item ID or maxId exceeds 1.7.10 limit " + ITEM_ID_MAX);
        }
        return new DecodeOutcome(out, null);
    }

    private static Kind kindForTag(int tag) {
        switch (tag) {
            case REMAP_TAG_BLOCKS: return Kind.BLOCK;
            case REMAP_TAG_ITEMS: return Kind.ITEM;
            case REMAP_TAG_FLUIDS: return Kind.FLUID;
            case REMAP_TAG_ENTITIES: return Kind.ENTITY;
            case REMAP_TAG_BIOMES: return Kind.BIOME;
            default: throw new IllegalArgumentException("unknown registry tag: " + tag);
        }
    }

    private static Table decodeTable(byte[] raw, int start, int end, boolean skipReservedVanillaItems) {
        List<TlvField> fields = readContainerFields(raw, start, end);
        TlvField minField = findFirstTag(fields, TBL_TAG_MIN_ID);
        TlvField maxField = findFirstTag(fields, TBL_TAG_MAX_ID);
        if (minField == null || minField.wireType != WT_U32
                || maxField == null || maxField.wireType != WT_U32) {
            return null;
        }
        int minId = le32(raw, minField.valueStart);
        int maxId = le32(raw, maxField.valueStart);
        if (Integer.compareUnsigned(minId, maxId) > 0) {
            return null;
        }
        Table tbl = new Table(minId, maxId, skipReservedVanillaItems);
        TlvField ncField = findFirstTag(fields, TBL_TAG_NEXT_CANDIDATE);
        if (ncField != null && ncField.wireType == WT_U32) {
            int nc = le32(raw, ncField.valueStart);
            if (Integer.compareUnsigned(nc, minId) >= 0 && Integer.compareUnsigned(nc, maxId) <= 0) {
                tbl.nextCandidate = nc;
            }
        }
        for (int i = 0; i < fields.size(); i++) {
            TlvField f = fields.get(i);
            if (f.tag != TBL_TAG_ENTRY) {
                continue;
            }
            if (f.wireType != WT_NESTED) {
                return null;
            }
            List<TlvField> ef = readContainerFields(raw, f.valueStart, f.valueEnd);
            TlvField nameF = findFirstTag(ef, ENT_TAG_NAME);
            TlvField idF = findFirstTag(ef, ENT_TAG_ID);
            if (nameF == null || nameF.wireType != WT_STR
                    || idF == null || idF.wireType != WT_U32) {
                return null;
            }
            String name = new String(raw, nameF.valueStart,
                    nameF.valueEnd - nameF.valueStart, StandardCharsets.UTF_8);
            int id = le32(raw, idF.valueStart);
            boolean tomb = false;
            TlvField tombF = findFirstTag(ef, ENT_TAG_TOMBSTONED);
            if (tombF != null && tombF.wireType == WT_BOOL) {
                tomb = raw[tombF.valueStart] != 0;
            }
            if (!tbl.insertRaw(name, id, tomb)) {
                return null;
            }
        }
        return tbl;
    }

    private static TlvField findFirstTag(List<TlvField> fields, int tag) {
        for (int i = 0; i < fields.size(); i++) {
            TlvField f = fields.get(i);
            if (f.tag == tag) {
                return f;
            }
        }
        return null;
    }

    private static List<TlvField> readContainerFields(byte[] raw, int start, int end) {
        ArrayList<TlvField> out = new ArrayList<TlvField>();
        int pos = start;
        while (pos < end) {
            int tag = le16u(raw, pos);
            int wt = raw[pos + 2] & 0xFF;
            int p = pos + TLV_FIELD_HEADER_BYTES;
            if (wt == WT_END) {
                break;
            }
            int valStart = p;
            int valLen;
            switch (wt) {
                case WT_U8:
                case WT_BOOL:
                    valLen = 1;
                    break;
                case WT_U16:
                    valLen = 2;
                    break;
                case WT_U32:
                case WT_F32:
                    valLen = 4;
                    break;
                case WT_U64:
                case WT_I64:
                case WT_F64:
                    valLen = 8;
                    break;
                case WT_BYTES:
                case WT_STR:
                case WT_NESTED:
                    valLen = le32(raw, p);
                    valStart = p + 4;
                    break;
                default:
                    return out;
            }
            int valEnd = valStart + valLen;
            out.add(new TlvField(tag, wt, valStart, valEnd));
            pos = valEnd;
        }
        return out;
    }

    private static String validateTlvTree(byte[] raw, int bodyStart, int bodyEnd) {
        int[] ends = new int[TLV_MAX_DEPTH + 1];
        ends[0] = bodyEnd;
        int depth = 0;
        int pos = bodyStart;
        while (true) {
            while (pos == ends[depth]) {
                if (depth == 0) {
                    return null;
                }
                depth--;
            }
            int limit = ends[depth];
            if (limit - pos < TLV_FIELD_HEADER_BYTES) {
                return "truncated field header";
            }
            int tag = le16u(raw, pos);
            int wt = raw[pos + 2] & 0xFF;
            pos += TLV_FIELD_HEADER_BYTES;
            int rem = limit - pos;
            if (wt == WT_END) {
                if (tag != 0 || rem != 0) {
                    return "invalid End sentinel";
                }
            } else if (wt == WT_U8) {
                if (rem < 1) {
                    return "truncated U8 field";
                }
                pos += 1;
            } else if (wt == WT_U16) {
                if (rem < 2) {
                    return "truncated U16 field";
                }
                pos += 2;
            } else if (wt == WT_U32 || wt == WT_F32) {
                if (rem < 4) {
                    return "truncated 32-bit field";
                }
                pos += 4;
            } else if (wt == WT_U64 || wt == WT_I64 || wt == WT_F64) {
                if (rem < 8) {
                    return "truncated 64-bit field";
                }
                pos += 8;
            } else if (wt == WT_BOOL) {
                if (rem < 1 || (raw[pos] & 0xFF) > 1) {
                    return "invalid Bool field";
                }
                pos += 1;
            } else if (wt == WT_BYTES) {
                if (rem < 4) {
                    return "truncated Bytes length";
                }
                long n = Integer.toUnsignedLong(le32(raw, pos));
                pos += 4;
                if (limit - pos < n) {
                    return "truncated Bytes payload";
                }
                pos += (int) n;
            } else if (wt == WT_STR) {
                if (rem < 4) {
                    return "truncated Str length";
                }
                long n = Integer.toUnsignedLong(le32(raw, pos));
                pos += 4;
                if (limit - pos < n) {
                    return "truncated Str payload";
                }
                int nInt = (int) n;
                if (nInt > 0 && !isValidUtf8(raw, pos, nInt)) {
                    return "invalid UTF-8 in Str field";
                }
                pos += nInt;
            } else if (wt == WT_NESTED) {
                if (rem < 4) {
                    return "truncated Nested length";
                }
                long n = Integer.toUnsignedLong(le32(raw, pos));
                pos += 4;
                if (limit - pos < n) {
                    return "truncated Nested payload";
                }
                if (depth >= TLV_MAX_DEPTH) {
                    return "nesting depth exceeds " + TLV_MAX_DEPTH;
                }
                depth++;
                ends[depth] = pos + (int) n;
            } else {
                return "unknown wire type: " + wt;
            }
        }
    }

    /** Reconciles {@code kind} against the currently loaded {@code activeNames}. */
    public synchronized Diff reconcile(Kind kind, Collection<String> activeNames) {
        return tables.get(requireKind(kind)).reconcile(activeNames);
    }

    /** Reconciles {@code kind} against the currently loaded {@code activeNames}. */
    public synchronized Diff reconcile(Kind kind, String... activeNames) {
        List<String> list = activeNames == null ? Collections.<String>emptyList() : Arrays.asList(activeNames);
        return tables.get(requireKind(kind)).reconcile(list);
    }

    public synchronized Diff reconcileBlocks(Collection<String> names) {
        return tables.get(Kind.BLOCK).reconcile(names);
    }

    public synchronized Diff reconcileBlocks(String... names) {
        return reconcile(Kind.BLOCK, names);
    }

    public synchronized Diff reconcileItems(Collection<String> names) {
        return tables.get(Kind.ITEM).reconcile(names);
    }

    public synchronized Diff reconcileItems(String... names) {
        return reconcile(Kind.ITEM, names);
    }

    public synchronized Diff reconcileFluids(Collection<String> names) {
        return tables.get(Kind.FLUID).reconcile(names);
    }

    public synchronized Diff reconcileFluids(String... names) {
        return reconcile(Kind.FLUID, names);
    }

    public synchronized Diff reconcileEntities(Collection<String> names) {
        return tables.get(Kind.ENTITY).reconcile(names);
    }

    public synchronized Diff reconcileEntities(String... names) {
        return reconcile(Kind.ENTITY, names);
    }

    public synchronized Diff reconcileBiomes(Collection<String> names) {
        return tables.get(Kind.BIOME).reconcile(names);
    }

    public synchronized Diff reconcileBiomes(String... names) {
        return reconcile(Kind.BIOME, names);
    }

    /** Returns the active 1.7.10 block ID for {@code name}, or {@code -1} if absent or tombstoned. */
    public synchronized int blockId(String name) {
        long id = tables.get(Kind.BLOCK).idOf(name, false);
        return id < 0L ? -1 : (int) id;
    }

    /** Returns the active 1.7.10 item ID for {@code name}, or {@code -1} if absent or tombstoned. */
    public synchronized int itemId(String name) {
        long id = tables.get(Kind.ITEM).idOf(name, false);
        return id < 0L ? -1 : (int) id;
    }

    /** Returns the active block name for numeric {@code id}, or {@code null} if absent or tombstoned. */
    public synchronized String blockName(int id) {
        return tables.get(Kind.BLOCK).nameOf(id, false);
    }

    /** Returns the active item name for numeric {@code id}, or {@code null} if absent or tombstoned. */
    public synchronized String itemName(int id) {
        return tables.get(Kind.ITEM).nameOf(id, false);
    }

    /** Returns the active unsigned ID for {@code name} in {@code kind}, or {@code -1L} if absent or tombstoned. */
    public synchronized long idOf(Kind kind, String name) {
        return tables.get(requireKind(kind)).idOf(name, false);
    }

    /** Returns the unsigned ID for {@code name} in {@code kind} including tombstones, or {@code -1L}. */
    public synchronized long idOfIncludingTombstone(Kind kind, String name) {
        return tables.get(requireKind(kind)).idOf(name, true);
    }

    /** Returns the active name for numeric {@code id} in {@code kind}, or {@code null}. */
    public synchronized String nameOf(Kind kind, int id) {
        return tables.get(requireKind(kind)).nameOf(id, false);
    }

    /** Returns the name for numeric {@code id} in {@code kind} including tombstones, or {@code null}. */
    public synchronized String nameOfIncludingTombstone(Kind kind, int id) {
        return tables.get(requireKind(kind)).nameOf(id, true);
    }

    /** Returns true when {@code id} is reserved by a tombstoned entry in {@code kind}. */
    public synchronized boolean isTombstoned(Kind kind, int id) {
        return tables.get(requireKind(kind)).isTombstoned(id);
    }

    public synchronized int activeCount(Kind kind) {
        return tables.get(requireKind(kind)).activeCount();
    }

    public synchronized int tombstoneCount(Kind kind) {
        return tables.get(requireKind(kind)).tombstoneCount();
    }

    public synchronized long minId(Kind kind) {
        return Integer.toUnsignedLong(tables.get(requireKind(kind)).minId);
    }

    public synchronized long maxId(Kind kind) {
        return Integer.toUnsignedLong(tables.get(requireKind(kind)).maxId);
    }

    /**
     * Updates the inclusive fresh-ID allocation range for {@code kind}.
     * Rejects inverted ranges and ranges exceeding Minecraft 1.7.10 block (4095) or item (31999) limits.
     */
    public synchronized boolean setRange(Kind kind, int minId, int maxId) {
        Kind k = requireKind(kind);
        if (k == Kind.BLOCK && Integer.compareUnsigned(maxId, BLOCK_ID_MAX) > 0) {
            return false;
        }
        if (k == Kind.ITEM && Integer.compareUnsigned(maxId, ITEM_ID_MAX) > 0) {
            return false;
        }
        return tables.get(k).setRange(minId, maxId);
    }

    /** Removes all tombstones in {@code kind} so their IDs can be reused, returning the count removed. */
    public synchronized int compact(Kind kind) {
        return tables.get(requireKind(kind)).compact();
    }

    /** Removes all tombstones across all five registries, returning the total count removed. */
    public synchronized int compactAll() {
        int total = 0;
        for (Kind k : Kind.values()) {
            total += tables.get(k).compact();
        }
        return total;
    }

    // -----------------------------------------------------------------------
    // Runtime defId -> Block/Item object and numeric ID binding tables
    // -----------------------------------------------------------------------

    /**
     * Synchronizes {@link Kind#BLOCK}'s persisted name table so {@code name} is actively bound to
     * {@code numericId} (updating an existing entry or inserting a new one). Rejects IDs inside
     * {@code 256..=422} or {@code 2256..=2267} and collisions with a different entry.
     *
     * @return {@code true} if the persisted block name table changed
     */
    public synchronized boolean syncBlockNameId(String name, int numericId) {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("block name must be non-null and non-empty");
        }
        if (numericId < 0 || numericId > BLOCK_ID_MAX) {
            throw new IllegalArgumentException("block numericId out of 0..=4095: " + numericId);
        }
        if (isReservedVanillaBlockId(numericId)) {
            throw new IllegalArgumentException("block numericId falls in reserved vanilla item range: " + numericId);
        }
        Table tbl = tables.get(Kind.BLOCK);
        Integer existingNameIdx = tbl.nameToIdx.get(name);
        Integer existingIdIdx = tbl.idToIdx.get(Integer.valueOf(numericId));
        if (existingIdIdx != null && (existingNameIdx == null || !existingIdIdx.equals(existingNameIdx))) {
            Entry conflict = tbl.entries.get(existingIdIdx.intValue());
            throw new IllegalArgumentException(
                    "block numericId " + numericId + " already assigned to " + conflict.name);
        }
        boolean changed;
        if (existingNameIdx != null) {
            int idx = existingNameIdx.intValue();
            Entry prev = tbl.entries.get(idx);
            if (prev.id == numericId && !prev.tombstoned) {
                changed = false;
            } else {
                if (prev.id != numericId) {
                    tbl.idToIdx.remove(Integer.valueOf(prev.id));
                    tbl.entries.set(idx, new Entry(name, numericId, false));
                    tbl.idToIdx.put(Integer.valueOf(numericId), existingNameIdx);
                } else {
                    prev.tombstoned = false;
                }
                changed = true;
            }
        } else {
            changed = tbl.insertRaw(name, numericId, false);
        }
        if (changed && tbl.nextCandidate == numericId) {
            long cur = Integer.toUnsignedLong(numericId);
            long hi = Integer.toUnsignedLong(tbl.maxId);
            tbl.nextCandidate = cur < hi ? tbl.skipReservedIfNeeded(cur + 1L, tbl.minId, tbl.maxId) : tbl.minId;
        }
        return changed;
    }

    /** Binds a 0-based content {@code defId} to its registered 1.7.10 numeric block ID and Block instance. */
    public void bindBlock(int defId, int numericId, Object blockObj) {
        if (defId < 0) {
            throw new IllegalArgumentException("defId must be >= 0: " + defId);
        }
        if (numericId < 0 || numericId > BLOCK_ID_MAX) {
            throw new IllegalArgumentException("block numericId out of 0..=4095: " + numericId);
        }
        if (isReservedVanillaBlockId(numericId)) {
            throw new IllegalArgumentException("block numericId falls in reserved vanilla item range: " + numericId);
        }
        if (blockObj == null) {
            throw new IllegalArgumentException("blockObj is null");
        }
        Integer key = Integer.valueOf(defId);
        String knownName = defToBlockName.get(key);
        if (knownName != null) {
            syncBlockNameId(knownName, numericId);
        }
        defToBlockNumericId.put(key, Integer.valueOf(numericId));
        defToBlockObj.put(key, blockObj);
    }

    /**
     * Resolves {@code name}'s active remapped 1.7.10 block ID and binds {@code defId} to
     * {@code blockObj}.
     *
     * @return the assigned numeric block ID
     * @throws IllegalArgumentException if {@code name} has no active block ID
     */
    public int bindBlock(int defId, String name, Object blockObj) {
        int numId = blockId(name);
        if (numId < 0) {
            throw new IllegalArgumentException("unmapped block id: " + name);
        }
        bindBlock(defId, name, numId, blockObj);
        return numId;
    }

    /**
     * Synchronizes {@code name} to {@code numericId} in {@link Kind#BLOCK}'s name table and binds
     * {@code defId} to {@code (numericId, blockObj)} so persisted and live IDs never diverge.
     */
    public void bindBlock(int defId, String name, int numericId, Object blockObj) {
        if (defId < 0) {
            throw new IllegalArgumentException("defId must be >= 0: " + defId);
        }
        if (blockObj == null) {
            throw new IllegalArgumentException("blockObj is null");
        }
        syncBlockNameId(name, numericId);
        Integer key = Integer.valueOf(defId);
        defToBlockName.put(key, name);
        defToBlockNumericId.put(key, Integer.valueOf(numericId));
        defToBlockObj.put(key, blockObj);
    }

    /**
     * Binds a 0-based content {@code defId} to its registered 1.7.10 numeric item ID and Item instance.
     * Accepts {@code 0..=31999} so {@code ItemBlock} registrations sharing a block's numeric ID
     * ({@code 176..=4095}) and standalone items ({@code 4096..=31999}) are both supported.
     */
    public void bindItem(int defId, int numericId, Object itemObj) {
        if (defId < 0) {
            throw new IllegalArgumentException("defId must be >= 0: " + defId);
        }
        if (numericId < 0 || numericId > ITEM_ID_MAX) {
            throw new IllegalArgumentException("item numericId out of 0..=31999: " + numericId);
        }
        if (itemObj == null) {
            throw new IllegalArgumentException("itemObj is null");
        }
        Integer key = Integer.valueOf(defId);
        defToItemNumericId.put(key, Integer.valueOf(numericId));
        defToItemObj.put(key, itemObj);
    }

    /**
     * Resolves {@code name}'s active remapped 1.7.10 item ID and binds {@code defId} to
     * {@code itemObj}.
     *
     * @return the assigned numeric item ID
     * @throws IllegalArgumentException if {@code name} has no active item ID
     */
    public int bindItem(int defId, String name, Object itemObj) {
        int numId = itemId(name);
        if (numId < 0) {
            throw new IllegalArgumentException("unmapped item id: " + name);
        }
        bindItem(defId, numId, itemObj);
        return numId;
    }

    /** Returns the bound 1.7.10 Block object for {@code defId}, or {@code null} if unbound. */
    public Object getBlockObj(int defId) {
        return defToBlockObj.get(Integer.valueOf(defId));
    }

    /** Returns the bound 1.7.10 Item object for {@code defId}, or {@code null} if unbound. */
    public Object getItemObj(int defId) {
        return defToItemObj.get(Integer.valueOf(defId));
    }

    /**
     * Returns the remapped numeric block ID for {@code defId}, or {@code -1} if unbound.
     * Never returns the raw 0-based {@code defId}.
     */
    public int getBlockNumericId(int defId) {
        Integer v = defToBlockNumericId.get(Integer.valueOf(defId));
        return v == null ? -1 : v.intValue();
    }

    /**
     * Returns the remapped numeric item ID for {@code defId}, or {@code -1} if unbound.
     * Never returns the raw 0-based {@code defId}.
     */
    public int getItemNumericId(int defId) {
        Integer v = defToItemNumericId.get(Integer.valueOf(defId));
        return v == null ? -1 : v.intValue();
    }

    /** Returns the remapped numeric block ID for {@code defId}, or throws if unbound. */
    public int requireBlockNumericId(int defId) {
        int v = getBlockNumericId(defId);
        if (v < 0) {
            throw new IllegalStateException("unbound block defId: " + defId);
        }
        return v;
    }

    /** Returns the remapped numeric item ID for {@code defId}, or throws if unbound. */
    public int requireItemNumericId(int defId) {
        int v = getItemNumericId(defId);
        if (v < 0) {
            throw new IllegalStateException("unbound item defId: " + defId);
        }
        return v;
    }

    /** Removes the runtime block binding for {@code defId}. */
    public void unbindBlock(int defId) {
        Integer key = Integer.valueOf(defId);
        defToBlockObj.remove(key);
        defToBlockNumericId.remove(key);
        defToBlockName.remove(key);
    }

    /** Removes the runtime item binding for {@code defId}. */
    public void unbindItem(int defId) {
        Integer key = Integer.valueOf(defId);
        defToItemObj.remove(key);
        defToItemNumericId.remove(key);
    }

    /** Clears all transient runtime {@code defId} bindings without altering persisted remap IDs. */
    public void clearRuntimeBindings() {
        defToBlockObj.clear();
        defToItemObj.clear();
        defToBlockNumericId.clear();
        defToItemNumericId.clear();
        defToBlockName.clear();
    }

    /** Returns an unmodifiable live view of {@code defId -> Block} bindings. */
    public Map<Integer, Object> defToBlockObj() {
        return defToBlockObjView;
    }

    /** Returns an unmodifiable live view of {@code defId -> Item} bindings. */
    public Map<Integer, Object> defToItemObj() {
        return defToItemObjView;
    }

    /** Returns an unmodifiable live view of {@code defId -> numeric block ID} bindings. */
    public Map<Integer, Integer> defToBlockNumericId() {
        return defToBlockNumericIdView;
    }

    /** Returns an unmodifiable live view of {@code defId -> numeric item ID} bindings. */
    public Map<Integer, Integer> defToItemNumericId() {
        return defToItemNumericIdView;
    }

    private static Kind requireKind(Kind kind) {
        if (kind == null) {
            throw new IllegalArgumentException("kind is null");
        }
        return kind;
    }

    private static int compareUnsignedBytes(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int ua = a[i] & 0xFF;
            int ub = b[i] & 0xFF;
            if (ua != ub) {
                return ua < ub ? -1 : 1;
            }
        }
        return Integer.compare(a.length, b.length);
    }

    // Strict RFC 3629 UTF-8 validator (rejects overlong forms, surrogates, and > U+10FFFF).
    private static boolean isValidUtf8(byte[] buf, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = buf[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end || (buf[i + 1] & 0xC0) != 0x80) {
                    return false;
                }
                i += 2;
            } else if (b0 == 0xE0) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if (b1 < 0xA0 || b1 > 0xBF || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if ((b0 >= 0xE1 && b0 <= 0xEC) || (b0 >= 0xEE && b0 <= 0xEF)) {
                if (i + 2 >= end || (buf[i + 1] & 0xC0) != 0x80 || (buf[i + 2] & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xED) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                if (b1 < 0x80 || b1 > 0x9F || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                i += 3;
            } else if (b0 == 0xF0) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if (b1 < 0x90 || b1 > 0xBF || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 >= 0xF1 && b0 <= 0xF3) {
                if (i + 3 >= end || (buf[i + 1] & 0xC0) != 0x80
                        || (buf[i + 2] & 0xC0) != 0x80 || (buf[i + 3] & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else if (b0 == 0xF4) {
                if (i + 3 >= end) {
                    return false;
                }
                int b1 = buf[i + 1] & 0xFF;
                int b2 = buf[i + 2] & 0xFF;
                int b3 = buf[i + 3] & 0xFF;
                if (b1 < 0x80 || b1 > 0x8F || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                i += 4;
            } else {
                return false;
            }
        }
        return true;
    }

    private static int le16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
                | ((d[i + 1] & 0xFF) << 8)
                | ((d[i + 2] & 0xFF) << 16)
                | ((d[i + 3] & 0xFF) << 24);
    }
}
