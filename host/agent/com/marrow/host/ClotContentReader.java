package com.marrow.host;

import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.marrow.host.HostAbi.*;

// Decodes marrow/content MCNT v1 blobs (SECT_CONTENT_DEFS = 10) with zero JSON parsing.
public final class ClotContentReader {
    private ClotContentReader() {}
    public static final int MAGIC = 0x4D434E54, VERSION = 1, TABLE_COUNT = 16, HEADER_BYTES = 64, DIR_ENTRY_BYTES = 16, HEADER_AND_DIR_BYTES = 320;
    public static final int CONTENT_FLAG_BLAKE3 = 1, CONTENT_FLAG_BLOCK_SHAPES = 1 << 1, MSHP_MAGIC = 0x4D534850, MSHP_HEADER_BYTES = 16, MSHP_STRIDE = 16;
    public static final int TBL_BLOCK = 0, TBL_ITEM = 1, TBL_ENTITY = 4;
    public static final int[] EXPECTED_STRIDES = { 48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32 };
    public static final int BLK_REQUIRES_TOOL = 1, BLK_OPAQUE = 2, BLK_TICKLESS = 4, BLK_REPLACEABLE = 8, BLK_WATERLOGGABLE = 1 << 4, BLK_SUB_BOX_SHAPE = 1 << 5, BLK_EMITS_REDSTONE = 1 << 6;
    public static final int RENDER_SOLID = 0, RENDER_CUTOUT = 1, RENDER_TRANSLUCENT = 2, RARITY_COMMON = 0, RARITY_UNCOMMON = 1, RARITY_RARE = 2, RARITY_EPIC = 3;
    public static final int ITEM_FIREPROOF = 1, ITEM_GLINT = 2, ITEM_CAT_ARMOR = 3, ITEM_CAT_BLOCK = 10;
    public static final int ARMOR_NONE = 0, ARMOR_HEAD = 1, ARMOR_CHEST = 2, ARMOR_LEGS = 3, ARMOR_FEET = 4;
    public static final int STATE_FACING = 1 << 0, STATE_LIT = 1 << 1, STATE_TIER = 1 << 2, STATE_AXIS = 1 << 3, STATE_OPEN = 1 << 4, STATE_POWERED = 1 << 5, STATE_WATERLOGGED = 1 << 6, STATE_ACTIVE = 1 << 7;
    public static final int STATE_FACING_6 = 1 << 8;

    public record BlockEntry(int defId, long idHash, String id, float hardness, float blastRes, int lightLevel, int minToolTier, int renderLayer, int toolKindMask, int stateBits, int flags, int modelId, int lootTableId, int mapColor, double[] shapeBox) {}
    public record ItemEntry(int defId, long idHash, String id, int maxStack, int durability, int rarity, int category, int armorSlot, int flags, int blockId, int modelId, int tabId) {}
    public record EntityEntry(int defId, long idHash, String id, float width, float height, float eyeHeight, float maxHp, float moveSpeed, float attackDmg, float armor, int trackingRange, int updateInterval, int spawnGroup, int flags, int modelId) {}
    public record ContentPack(BlockEntry[] blocks, ItemEntry[] items, EntityEntry[] entities) {
        public boolean isEmpty() { return blocks.length == 0 && items.length == 0 && entities.length == 0; }
        public Set<String> namespaces() {
            Set<String> ns = new LinkedHashSet<>();
            for (BlockEntry b : blocks) addNs(ns, b.id);
            for (ItemEntry it : items) addNs(ns, it.id);
            for (EntityEntry e : entities) addNs(ns, e.id);
            return ns;
        }
        private static void addNs(Set<String> ns, String id) { int c = id != null ? id.indexOf(':') : -1; if (c > 0) ns.add(id.substring(0, c)); }
    }
    public static final ContentPack EMPTY = new ContentPack(new BlockEntry[0], new ItemEntry[0], new EntityEntry[0]);

    public static ContentPack load(NativeRuntime rt) {
        if (rt == null || !rt.isBound() || !rt.hasClot()) return EMPTY;
        try { return parse(rt.queryBytes(QUERY_CLOT_SECTION, SECT_CONTENT_DEFS)); }
        catch (IllegalArgumentException e) { System.err.println("[Marrow] invalid MCNT section: " + e.getMessage()); return EMPTY; }
    }

    public static ContentPack parse(byte[] raw) {
        if (raw == null || raw.length == 0) return EMPTY;
        if (raw.length < 4) throw new IllegalArgumentException("truncated");
        if (le32(raw, 0) != MAGIC) throw new IllegalArgumentException("bad magic");
        if (raw.length < HEADER_AND_DIR_BYTES) throw new IllegalArgumentException("truncated header");
        if (le32(raw, 4) != VERSION) throw new IllegalArgumentException("bad version");
        int hdrFlags = le32(raw, 8);
        if (le32(raw, 12) != TABLE_COUNT) throw new IllegalArgumentException("bad table count");
        long total = le64(raw, 16), poolOff = Integer.toUnsignedLong(le32(raw, 24)), poolLen = Integer.toUnsignedLong(le32(raw, 28));
        if (total < HEADER_AND_DIR_BYTES || total > raw.length) throw new IllegalArgumentException("bad total length");
        checkRange(poolOff, poolLen, total, "pool");
        long maxEnd = poolLen > 0L ? poolOff + poolLen : HEADER_AND_DIR_BYTES;
        int[] tOff = new int[TABLE_COUNT], tCnt = new int[TABLE_COUNT];
        for (int t = 0; t < TABLE_COUNT; t++) {
            int base = HEADER_BYTES + t * DIR_ENTRY_BYTES, stride = le32(raw, base + 8);
            long off = Integer.toUnsignedLong(le32(raw, base)), cnt = Integer.toUnsignedLong(le32(raw, base + 4));
            if (stride != EXPECTED_STRIDES[t]) throw new IllegalArgumentException("bad stride at table " + t);
            if (cnt > 1_000_000L) throw new IllegalArgumentException("table too large: " + t);
            checkRange(off, cnt * stride, total, "table " + t);
            if (cnt > 0L) maxEnd = Math.max(maxEnd, off + cnt * stride);
            tOff[t] = (int) off; tCnt[t] = (int) cnt;
        }
        double[][] shapes = new double[tCnt[TBL_BLOCK]][];
        if ((hdrFlags & CONTENT_FLAG_BLOCK_SHAPES) != 0) parseShapes(raw, total, maxEnd, shapes);
        int po = (int) poolOff, pl = (int) poolLen;
        BlockEntry[] blocks = new BlockEntry[tCnt[TBL_BLOCK]];
        for (int i = 0; i < blocks.length; i++) {
            int a = tOff[TBL_BLOCK] + i * 48;
            blocks[i] = new BlockEntry(i, le64(raw, a), poolStr(raw, po, pl, le32(raw, a + 8), le32(raw, a + 12)),
                Float.intBitsToFloat(le32(raw, a + 16)), Float.intBitsToFloat(le32(raw, a + 20)),
                raw[a + 24] & 0xFF, raw[a + 25] & 0xFF, raw[a + 26] & 0xFF, le16(raw, a + 28), le16(raw, a + 30),
                le32(raw, a + 32), le32(raw, a + 36), le32(raw, a + 40), le32(raw, a + 44), shapes[i]);
        }
        ItemEntry[] items = new ItemEntry[tCnt[TBL_ITEM]];
        for (int i = 0; i < items.length; i++) {
            int a = tOff[TBL_ITEM] + i * 88;
            items[i] = new ItemEntry(i, le64(raw, a), poolStr(raw, po, pl, le32(raw, a + 8), le32(raw, a + 12)),
                le16(raw, a + 16), le32(raw, a + 20), raw[a + 24] & 0xFF, raw[a + 25] & 0xFF, raw[a + 27] & 0xFF,
                le32(raw, a + 60), le32(raw, a + 72), le32(raw, a + 76), le32(raw, a + 80));
        }
        EntityEntry[] entities = new EntityEntry[tCnt[TBL_ENTITY]];
        for (int i = 0; i < entities.length; i++) {
            int a = tOff[TBL_ENTITY] + i * 56;
            entities[i] = new EntityEntry(i, le64(raw, a), poolStr(raw, po, pl, le32(raw, a + 8), le32(raw, a + 12)),
                Float.intBitsToFloat(le32(raw, a + 16)), Float.intBitsToFloat(le32(raw, a + 20)), Float.intBitsToFloat(le32(raw, a + 24)),
                Float.intBitsToFloat(le32(raw, a + 28)), Float.intBitsToFloat(le32(raw, a + 32)), Float.intBitsToFloat(le32(raw, a + 36)),
                Float.intBitsToFloat(le32(raw, a + 40)), le16(raw, a + 44), raw[a + 46] & 0xFF, raw[a + 47] & 0xFF, le32(raw, a + 48), le32(raw, a + 52));
        }
        return new ContentPack(blocks, items, entities);
    }

    private static void parseShapes(byte[] raw, long total, long maxEnd, double[][] shapes) {
        long extOff = Integer.toUnsignedLong(le32(raw, HEADER_BYTES + 12));
        if (extOff < maxEnd || extOff > total || MSHP_HEADER_BYTES > total - extOff) throw new IllegalArgumentException("mshp out of bounds");
        int base = (int) extOff;
        if (le32(raw, base) != MSHP_MAGIC) throw new IllegalArgumentException("bad mshp magic");
        long scnt = Integer.toUnsignedLong(le32(raw, base + 4));
        if (le32(raw, base + 8) != MSHP_STRIDE) throw new IllegalArgumentException("bad mshp stride");
        if (scnt > shapes.length || scnt * MSHP_STRIDE > total - (extOff + MSHP_HEADER_BYTES)) throw new IllegalArgumentException("mshp body out of bounds");
        long bodyOff = extOff + MSHP_HEADER_BYTES, prev = -1L;
        for (int i = 0; i < scnt; i++) {
            int e = (int) (bodyOff + (long) i * MSHP_STRIDE);
            long idx = Integer.toUnsignedLong(le32(raw, e));
            if (idx >= shapes.length || idx <= prev) throw new IllegalArgumentException("bad mshp block index");
            prev = idx; shapes[(int) idx] = unpackShapeU48(le64(raw, e + 8));
        }
    }
    public static double[] unpackShapeU48(long packed) {
        int x0 = Math.min((int) (packed & 0xFFL), 16), y0 = Math.min((int) ((packed >>> 8) & 0xFFL), 16), z0 = Math.min((int) ((packed >>> 16) & 0xFFL), 16);
        int x1 = 16 - Math.min((int) ((packed >>> 24) & 0xFFL), 16), y1 = 16 - Math.min((int) ((packed >>> 32) & 0xFFL), 16), z1 = 16 - Math.min((int) ((packed >>> 40) & 0xFFL), 16);
        return new double[] { Math.min(x0, x1), Math.min(y0, y1), Math.min(z0, z1), Math.max(x0, x1), Math.max(y0, y1), Math.max(z0, z1) };
    }
    private static void checkRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < HEADER_AND_DIR_BYTES || off > total)))
            throw new IllegalArgumentException(name + " out of bounds");
    }
    private static String poolStr(byte[] raw, int po, int pl, int off, int len) {
        return (len <= 0 || off < 0 || off > pl || len > pl - off) ? "" : new String(raw, po + off, len, StandardCharsets.UTF_8);
    }
}
