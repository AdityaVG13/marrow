package com.marrow.hostcore;

import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.CRC32;

/**
 * Pure Java 8 reader for {@code MSH2} v1 multi-box, per-state, per-channel voxel shape tables.
 *
 * <p>Matches {@code packages/game/content/mshp_multi.blood} and its embedded {@code MCNT} v1
 * section offset in {@code packages/game/content/codec.blood}. All multi-byte integers are
 * little-endian. Wire layout:
 * <ul>
 *   <li>Header (16 bytes): magic {@code 0x3248534D} ("MSH2"), version {@code 1}, flags {@code 0},
 *       {@code entry_count} (u32), {@code box_count} (u32).</li>
 *   <li>Index ({@code entry_count * 16} bytes): strictly ascending unsigned
 *       {@code (block_idx: u32, state_key: u16, channel: u8)}, reserved {@code 0} (u8),
 *       {@code first_box} (u32, must be {@code 0} when {@code box_count == 0}), {@code box_count} (u32).</li>
 *   <li>Box pool ({@code box_count * 12} bytes): {@code 6 x i16} quarter-pixel coordinates
 *       ({@code 64} units = {@code 1.0} block, canonical extended range {@code [-32, 96]} =
 *       {@code [-0.5, 1.5]} blocks) with {@code min <= max} on every axis.</li>
 *   <li>Trailer (4 bytes): IEEE CRC-32 (u32 LE) over bytes {@code 0 .. total - 4}.</li>
 * </ul>
 *
 * <p>Lookups never fall back across channels ({@link #OUTLINE}, {@link #COLLISION},
 * {@link #RAYCAST}). Within the requested channel, an absent {@code stateKey} falls back to
 * {@link #STATE_DEFAULT} ({@code 0xFFFF}). Returned arrays distinguish an absent shape
 * ({@code null}) from an explicit empty shape (length {@code 0}).
 */
public final class Msh2ShapeReader {
    /** Little-endian 4-byte magic word ("MSH2", bytes 0x4D, 0x53, 0x48, 0x32). */
    public static final int MAGIC = 0x3248534D;

    /** Supported binary format version (1). */
    public static final int VERSION = 1;

    /** Fixed byte length of the MSH2 header (16 bytes). */
    public static final int HEADER_BYTES = 16;

    /** Fixed byte stride of one sorted index entry (16 bytes). */
    public static final int INDEX_ENTRY_BYTES = 16;

    /** Fixed byte stride of one serialized QuarterBox record (12 bytes). */
    public static final int BOX_BYTES = 12;

    /** Fixed byte length of the trailing IEEE CRC-32 checksum (4 bytes). */
    public static final int CRC_BYTES = 4;

    /** Minimum valid byte length of an MSH2 frame (header + trailer). */
    public static final int MIN_BYTES = HEADER_BYTES + CRC_BYTES;

    /** Quarter-pixel units per Minecraft pixel (4 = 1.0 pixel). */
    public static final short UNITS_PER_PIXEL = 4;

    /** Quarter-pixel units per full Minecraft block (64 = 16 pixels = 1.0 block). */
    public static final short UNITS_PER_BLOCK = 64;

    /** Floating-point divisor converting quarter-pixels to block coordinates (exact power of 2). */
    public static final double INV_UNITS_PER_BLOCK = 1.0 / 64.0;

    /** Minimum coordinate of the canonical extended voxel range (-32 = -0.5 blocks). */
    public static final short MIN_COORD = -32;

    /** Maximum coordinate of the canonical extended voxel range (96 = 1.5 blocks). */
    public static final short MAX_COORD = 96;

    /** Highest standard 6-bit block-state key (63, covering 0..=63). */
    public static final int MAX_STATE_KEY = 63;

    /** Fallback state_key matching any state without an explicit index entry (0xFFFF). */
    public static final int STATE_DEFAULT = 0xFFFF;

    /** Shape channel 0: visual selection outline shape. */
    public static final int OUTLINE = 0;

    /** Shape channel 1: physical entity collision shape. */
    public static final int COLLISION = 1;

    /** Shape channel 2: raycast and pointer interaction shape. */
    public static final int RAYCAST = 2;

    /** Total number of valid shape channels (0..=2). */
    public static final int CHANNEL_COUNT = 3;

    /** Canonical Minecraft downward face index (-Y). */
    public static final int FACE_DOWN = 0;

    /** Canonical Minecraft upward face index (+Y). */
    public static final int FACE_UP = 1;

    /** Canonical Minecraft northward face index (-Z). */
    public static final int FACE_NORTH = 2;

    /** Canonical Minecraft southward face index (+Z). */
    public static final int FACE_SOUTH = 3;

    /** Canonical Minecraft westward face index (-X). */
    public static final int FACE_WEST = 4;

    /** Canonical Minecraft eastward face index (+X). */
    public static final int FACE_EAST = 5;

    /** Number of canonical cube faces (6). */
    public static final int FACE_COUNT = 6;

    /** MCNT v1 header flag bit indicating an embedded MSH2 v1 table is present. */
    public static final int MCNT_FLAG_BLOCK_SHAPES_V2 = 1 << 2;

    private static final int MCNT_MAGIC = 0x4D434E54;
    private static final int MCNT_VERSION = 1;
    private static final int MCNT_HEADER_BYTES = 64;
    private static final int MCNT_DIR_ENTRY_BYTES = 16;
    private static final int MCNT_TABLE_COUNT = 16;
    private static final int MCNT_HEADER_AND_DIR_BYTES = 320;
    private static final int MCNT_TBL_BLOCK = 0;
    private static final int MCNT_STRIDE_BLOCK = 48;
    private static final int MCNT_TBL_ITEM = 1;
    private static final int MCNT_MSH2_DIR_EXT_OFF =
            MCNT_HEADER_BYTES + MCNT_TBL_ITEM * MCNT_DIR_ENTRY_BYTES + 12;

    private static final int FULL_I32 = 64;
    private static final int MIN_CACHE_CAP = 4096;
    private static final int MAX_CACHE_CAP = 1 << 20;
    private static final double[][] EMPTY_BOXES = new double[0][];
    private static final QuarterBox[] EMPTY_QUARTER_BOXES = new QuarterBox[0];

    private static final Msh2ShapeReader EMPTY_READER = buildEmptyReader();

    private final byte[] data;
    private final int entryCount;
    private final int boxCount;
    private final int poolOff;
    private final AtomicReferenceArray<double[][]> entryCache;
    private final ConcurrentHashMap<Long, double[][]> lookupCache;
    private final int maxCacheEntries;

    /**
     * Axis-aligned voxel sub-box in signed quarter-pixel integer units ({@code 64} = {@code 1.0} block).
     */
    public static final class QuarterBox {
        /** Full unit cube (0, 0, 0)..=(64, 64, 64). */
        public static final QuarterBox FULL_CUBE = new QuarterBox(
                (short) 0, (short) 0, (short) 0,
                UNITS_PER_BLOCK, UNITS_PER_BLOCK, UNITS_PER_BLOCK);

        public final short minX;
        public final short minY;
        public final short minZ;
        public final short maxX;
        public final short maxY;
        public final short maxZ;

        /** Constructs a QuarterBox from signed quarter-pixel coordinates. */
        public QuarterBox(short minX, short minY, short minZ, short maxX, short maxY, short maxZ) {
            this.minX = minX;
            this.minY = minY;
            this.minZ = minZ;
            this.maxX = maxX;
            this.maxY = maxY;
            this.maxZ = maxZ;
        }

        /** Constructs a QuarterBox from integer coordinates, validating signed 16-bit range. */
        public static QuarterBox of(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
            if (minX < Short.MIN_VALUE || minX > Short.MAX_VALUE
                    || minY < Short.MIN_VALUE || minY > Short.MAX_VALUE
                    || minZ < Short.MIN_VALUE || minZ > Short.MAX_VALUE
                    || maxX < Short.MIN_VALUE || maxX > Short.MAX_VALUE
                    || maxY < Short.MIN_VALUE || maxY > Short.MAX_VALUE
                    || maxZ < Short.MIN_VALUE || maxZ > Short.MAX_VALUE) {
                throw new IllegalArgumentException("quarter-pixel coordinate out of i16 range");
            }
            return new QuarterBox((short) minX, (short) minY, (short) minZ,
                    (short) maxX, (short) maxY, (short) maxZ);
        }

        /** Constructs a QuarterBox from whole Minecraft pixel coordinates (scaled by 4, saturating to i16). */
        public static QuarterBox fromPixels(short minX, short minY, short minZ,
                short maxX, short maxY, short maxZ) {
            return new QuarterBox(
                    clampI16(minX * UNITS_PER_PIXEL),
                    clampI16(minY * UNITS_PER_PIXEL),
                    clampI16(minZ * UNITS_PER_PIXEL),
                    clampI16(maxX * UNITS_PER_PIXEL),
                    clampI16(maxY * UNITS_PER_PIXEL),
                    clampI16(maxZ * UNITS_PER_PIXEL));
        }

        /** Returns a copy with every axis ordered so {@code min <= max}. */
        public QuarterBox normalize() {
            short x0 = minX <= maxX ? minX : maxX;
            short x1 = minX <= maxX ? maxX : minX;
            short y0 = minY <= maxY ? minY : maxY;
            short y1 = minY <= maxY ? maxY : minY;
            short z0 = minZ <= maxZ ? minZ : maxZ;
            short z1 = minZ <= maxZ ? maxZ : minZ;
            if (x0 == minX && x1 == maxX && y0 == minY && y1 == maxY && z0 == minZ && z1 == maxZ) {
                return this;
            }
            return new QuarterBox(x0, y0, z0, x1, y1, z1);
        }

        /** Returns true when every axis satisfies {@code min <= max}. */
        public boolean isValid() {
            return minX <= maxX && minY <= maxY && minZ <= maxZ;
        }

        /** Returns true when valid and inside the canonical extended range {@code [-32, 96]}. */
        public boolean isInRange() {
            return isValid()
                    && minX >= MIN_COORD && maxX <= MAX_COORD
                    && minY >= MIN_COORD && maxY <= MAX_COORD
                    && minZ >= MIN_COORD && maxZ <= MAX_COORD;
        }

        /** Returns true when at least one axis has zero or negative extent. */
        public boolean isEmpty() {
            return minX >= maxX || minY >= maxY || minZ >= maxZ;
        }

        /**
         * Converts this box to {@code double[6]} {@code [minX, minY, minZ, maxX, maxY, maxZ]}
         * in block coordinates (canonical {@code [-32, 96]} maps to {@code [-0.5, 1.5]}).
         */
        public double[] toBlockBox() {
            return new double[] {
                minX * INV_UNITS_PER_BLOCK,
                minY * INV_UNITS_PER_BLOCK,
                minZ * INV_UNITS_PER_BLOCK,
                maxX * INV_UNITS_PER_BLOCK,
                maxY * INV_UNITS_PER_BLOCK,
                maxZ * INV_UNITS_PER_BLOCK
            };
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof QuarterBox)) {
                return false;
            }
            QuarterBox o = (QuarterBox) obj;
            return minX == o.minX && minY == o.minY && minZ == o.minZ
                    && maxX == o.maxX && maxY == o.maxY && maxZ == o.maxZ;
        }

        @Override
        public int hashCode() {
            int h = minX;
            h = 31 * h + minY;
            h = 31 * h + minZ;
            h = 31 * h + maxX;
            h = 31 * h + maxY;
            h = 31 * h + maxZ;
            return h;
        }

        @Override
        public String toString() {
            return "QuarterBox[" + minX + ", " + minY + ", " + minZ
                    + " -> " + maxX + ", " + maxY + ", " + maxZ + "]";
        }
    }

    private Msh2ShapeReader(byte[] data, int entryCount, int boxCount, int poolOff) {
        this.data = data;
        this.entryCount = entryCount;
        this.boxCount = boxCount;
        this.poolOff = poolOff;
        this.entryCache = new AtomicReferenceArray<double[][]>(entryCount);
        this.lookupCache = new ConcurrentHashMap<Long, double[][]>();
        long cap = Math.max(MIN_CACHE_CAP, (long) entryCount * 4L);
        this.maxCacheEntries = cap > MAX_CACHE_CAP ? MAX_CACHE_CAP : (int) cap;
    }

    private static Msh2ShapeReader buildEmptyReader() {
        byte[] buf = new byte[MIN_BYTES];
        putU32Le(buf, 0, MAGIC);
        putU16Le(buf, 4, VERSION);
        putU16Le(buf, 6, 0);
        putU32Le(buf, 8, 0);
        putU32Le(buf, 12, 0);
        putU32Le(buf, HEADER_BYTES, crc32(buf, 0, HEADER_BYTES));
        return new Msh2ShapeReader(buf, 0, 0, HEADER_BYTES);
    }

    /** Returns an empty verified {@code Msh2ShapeReader}. */
    public static Msh2ShapeReader empty() {
        return EMPTY_READER;
    }

    /** Returns true when {@code raw} is a valid CRC-32-checked {@code MSH2} v1 table. */
    public static boolean verify(byte[] raw) {
        return raw != null && validate(raw, 0, raw.length) == null;
    }

    /** Returns true when {@code raw[offset .. offset + length)} is a valid {@code MSH2} v1 table. */
    public static boolean verify(byte[] raw, int offset, int length) {
        return validate(raw, offset, length) == null;
    }

    /**
     * Parses and verifies a complete {@code MSH2} v1 byte buffer.
     *
     * @throws IllegalArgumentException if the buffer fails any structural or CRC-32 check
     */
    public static Msh2ShapeReader parse(byte[] raw) {
        if (raw == null) {
            throw new IllegalArgumentException("MSH2 buffer is null");
        }
        return parse(raw, 0, raw.length);
    }

    /**
     * Parses and verifies an {@code MSH2} v1 slice, copying the verified bytes defensively.
     *
     * @throws IllegalArgumentException if the slice fails any structural or CRC-32 check
     */
    public static Msh2ShapeReader parse(byte[] raw, int offset, int length) {
        String err = validate(raw, offset, length);
        if (err != null) {
            throw new IllegalArgumentException("invalid MSH2: " + err);
        }
        return constructValidated(raw, offset, length);
    }

    /** Parses and verifies {@code raw}, returning {@code null} on any error. */
    public static Msh2ShapeReader tryParse(byte[] raw) {
        return raw == null ? null : tryParse(raw, 0, raw.length);
    }

    /** Parses and verifies {@code raw[offset .. offset + length)}, returning {@code null} on any error. */
    public static Msh2ShapeReader tryParse(byte[] raw, int offset, int length) {
        if (validate(raw, offset, length) != null) {
            return null;
        }
        return constructValidated(raw, offset, length);
    }

    /**
     * Extracts and verifies the optional embedded {@code MSH2} v1 table from an {@code MCNT} v1 blob.
     *
     * @return parsed reader, or {@code null} if {@code CONTENT_FLAG_BLOCK_SHAPES_V2} is clear
     * @throws IllegalArgumentException if the MCNT envelope or embedded MSH2 table is malformed
     */
    public static Msh2ShapeReader parseFromMcnt(byte[] mcntRaw) {
        if (mcntRaw == null || mcntRaw.length < MCNT_HEADER_AND_DIR_BYTES) {
            throw new IllegalArgumentException("invalid MCNT: truncated header");
        }
        if (le32(mcntRaw, 0) != MCNT_MAGIC) {
            throw new IllegalArgumentException("invalid MCNT: bad magic");
        }
        if (le32(mcntRaw, 4) != MCNT_VERSION) {
            throw new IllegalArgumentException("invalid MCNT: unsupported version");
        }
        int hdrFlags = le32(mcntRaw, 8);
        if (le32(mcntRaw, 12) != MCNT_TABLE_COUNT) {
            throw new IllegalArgumentException("invalid MCNT: bad table count");
        }
        long total = le64(mcntRaw, 16);
        if (total < MCNT_HEADER_AND_DIR_BYTES || total > mcntRaw.length) {
            throw new IllegalArgumentException("invalid MCNT: bad total length");
        }
        if ((hdrFlags & MCNT_FLAG_BLOCK_SHAPES_V2) == 0) {
            return null;
        }
        long poolOff = Integer.toUnsignedLong(le32(mcntRaw, 24));
        long poolLen = Integer.toUnsignedLong(le32(mcntRaw, 28));
        checkMcntRange(poolOff, poolLen, total, "string pool");
        long maxEnd = poolLen > 0L ? poolOff + poolLen : MCNT_HEADER_AND_DIR_BYTES;
        long blockCount = 0L;
        for (int t = 0; t < MCNT_TABLE_COUNT; t++) {
            int base = MCNT_HEADER_BYTES + t * MCNT_DIR_ENTRY_BYTES;
            long off = Integer.toUnsignedLong(le32(mcntRaw, base));
            long cnt = Integer.toUnsignedLong(le32(mcntRaw, base + 4));
            long stride = Integer.toUnsignedLong(le32(mcntRaw, base + 8));
            if (stride != 0L && cnt > total / stride) {
                throw new IllegalArgumentException("invalid MCNT: table " + t + " size overflow");
            }
            long bytes = cnt * stride;
            checkMcntRange(off, bytes, total, "table " + t);
            if (bytes > 0L && off + bytes > maxEnd) {
                maxEnd = off + bytes;
            }
            if (t == MCNT_TBL_BLOCK) {
                if (cnt > 0L && stride != MCNT_STRIDE_BLOCK) {
                    throw new IllegalArgumentException("invalid MCNT: bad TBL_BLOCK stride " + stride);
                }
                blockCount = cnt;
            }
        }
        long extOff = Integer.toUnsignedLong(le32(mcntRaw, MCNT_MSH2_DIR_EXT_OFF));
        if (extOff < maxEnd || (extOff & 7L) != 0L || extOff > total || MIN_BYTES > total - extOff) {
            throw new IllegalArgumentException("invalid MCNT: MSH2 offset out of bounds");
        }
        int base = (int) extOff;
        if (le32(mcntRaw, base) != MAGIC) {
            throw new IllegalArgumentException("invalid MSH2: bad magic");
        }
        long entryCnt = Integer.toUnsignedLong(le32(mcntRaw, base + 8));
        long boxCnt = Integer.toUnsignedLong(le32(mcntRaw, base + 12));
        long msh2Len = HEADER_BYTES + entryCnt * INDEX_ENTRY_BYTES + boxCnt * BOX_BYTES + CRC_BYTES;
        if (msh2Len > total - extOff) {
            throw new IllegalArgumentException("invalid MSH2: length exceeds MCNT total");
        }
        int msh2LenInt = (int) msh2Len;
        String err = validate(mcntRaw, base, msh2LenInt);
        if (err != null) {
            throw new IllegalArgumentException("invalid MSH2: " + err);
        }
        if (entryCnt > 0L) {
            // Entries are strictly ascending by unsigned block_idx, so the last entry is the maximum.
            int lastRec = base + HEADER_BYTES + (int) (entryCnt - 1L) * INDEX_ENTRY_BYTES;
            long lastBlockIdx = Integer.toUnsignedLong(le32(mcntRaw, lastRec));
            if (lastBlockIdx >= blockCount) {
                throw new IllegalArgumentException(
                        "invalid MSH2: block index " + lastBlockIdx + " out of bounds for block count " + blockCount);
            }
        }
        return constructValidated(mcntRaw, base, msh2LenInt);
    }

    private static Msh2ShapeReader constructValidated(byte[] raw, int offset, int length) {
        int entries = le32(raw, offset + 8);
        int boxes = le32(raw, offset + 12);
        if (entries == 0 && boxes == 0) {
            return EMPTY_READER;
        }
        byte[] copy = Arrays.copyOfRange(raw, offset, offset + length);
        int pool = HEADER_BYTES + entries * INDEX_ENTRY_BYTES;
        return new Msh2ShapeReader(copy, entries, boxes, pool);
    }

    private static String validate(byte[] raw, int offset, int length) {
        if (raw == null || offset < 0 || length < 0 || offset > raw.length - length) {
            return "buffer out of bounds";
        }
        if (length < MIN_BYTES) {
            return "truncated header";
        }
        if (le32(raw, offset) != MAGIC) {
            return "bad magic";
        }
        if (le16u(raw, offset + 4) != VERSION) {
            return "unsupported version";
        }
        if (le16u(raw, offset + 6) != 0) {
            return "non-zero reserved flags";
        }
        long entryCnt = Integer.toUnsignedLong(le32(raw, offset + 8));
        long boxCnt = Integer.toUnsignedLong(le32(raw, offset + 12));
        long pool = HEADER_BYTES + entryCnt * INDEX_ENTRY_BYTES;
        long crcOff = pool + boxCnt * BOX_BYTES;
        if (crcOff + CRC_BYTES != (long) length) {
            return "length mismatch";
        }
        int crcOffInt = (int) crcOff;
        int storedCrc = le32(raw, offset + crcOffInt);
        int actualCrc = crc32(raw, offset, crcOffInt);
        if (storedCrc != actualCrc) {
            return "CRC-32 mismatch";
        }
        int prevBlk = 0;
        int prevSt = 0;
        int prevCh = 0;
        int entryCntInt = (int) entryCnt;
        for (int i = 0; i < entryCntInt; i++) {
            int rec = offset + HEADER_BYTES + i * INDEX_ENTRY_BYTES;
            int curBlk = le32(raw, rec);
            int curSt = le16u(raw, rec + 4);
            int curCh = raw[rec + 6] & 0xFF;
            int reserved = raw[rec + 7] & 0xFF;
            if (curCh >= CHANNEL_COUNT) {
                return "invalid channel at index " + i;
            }
            if (reserved != 0) {
                return "non-zero reserved byte at index " + i;
            }
            if (i > 0 && compareKey(prevBlk, prevSt, prevCh, curBlk, curSt, curCh) >= 0) {
                return "index is not strictly ascending at " + i;
            }
            long firstBox = Integer.toUnsignedLong(le32(raw, rec + 8));
            long cnt = Integer.toUnsignedLong(le32(raw, rec + 12));
            if (cnt == 0L && firstBox != 0L) {
                return "non-zero first_box for empty span at index " + i;
            }
            if (firstBox > boxCnt || cnt > boxCnt - firstBox) {
                return "box span out of bounds at index " + i;
            }
            prevBlk = curBlk;
            prevSt = curSt;
            prevCh = curCh;
        }
        int boxCntInt = (int) boxCnt;
        int poolBase = offset + (int) pool;
        for (int bi = 0; bi < boxCntInt; bi++) {
            int at = poolBase + bi * BOX_BYTES;
            short minX = le16s(raw, at);
            short minY = le16s(raw, at + 2);
            short minZ = le16s(raw, at + 4);
            short maxX = le16s(raw, at + 6);
            short maxY = le16s(raw, at + 8);
            short maxZ = le16s(raw, at + 10);
            if (minX > maxX || minY > maxY || minZ > maxZ) {
                return "inverted QuarterBox at pool index " + bi;
            }
        }
        return null;
    }

    private static void checkMcntRange(long off, long len, long total, String name) {
        if ((len > 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total || len > total - off))
                || (len == 0L && off != 0L && (off < MCNT_HEADER_AND_DIR_BYTES || off > total))) {
            throw new IllegalArgumentException("invalid MCNT: " + name + " out of bounds");
        }
    }

    /** Returns the number of index entries in this table. */
    public int entryCount() {
        return entryCount;
    }

    /** Returns the total number of {@link QuarterBox} records in the box pool. */
    public int boxCount() {
        return boxCount;
    }

    /** Returns the number of cached {@code (blockIdx, stateKey, channel)} lookup keys. */
    public int cacheSize() {
        return lookupCache.size();
    }

    /** Clears all cached decoded shape arrays. */
    public void clearCache() {
        lookupCache.clear();
        for (int i = 0; i < entryCount; i++) {
            entryCache.set(i, null);
        }
    }

    /**
     * Looks up {@code (blockIdx, stateKey, channel)} in block space ({@code double[6]}
     * {@code [minX, minY, minZ, maxX, maxY, maxZ]}, where {@code [-32, 96]} maps to {@code [-0.5, 1.5]}).
     *
     * <p>Falls back to {@link #STATE_DEFAULT} ({@code 0xFFFF}) within the same channel only.
     * Never crosses channels. Returns {@code null} when absent (or when {@code stateKey}/{@code channel}
     * is out of range), and an empty array when an explicit 0-box shape is recorded.
     *
     * <p>The returned array and its {@code double[6]} elements are cached and shared; callers must
     * treat them as read-only or call {@link #lookupCopy(int, int, int)} when mutation is needed.
     */
    public double[][] lookup(int blockIdx, int stateKey, int channel) {
        if (entryCount == 0 || channel < 0 || channel >= CHANNEL_COUNT
                || stateKey < 0 || stateKey > STATE_DEFAULT) {
            return null;
        }
        Long cacheKey = Long.valueOf(packCacheKey(blockIdx, stateKey, channel));
        double[][] cached = lookupCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        int idx = findEntryIndex(blockIdx, stateKey, channel);
        if (idx < 0) {
            return null;
        }
        double[][] decoded = getOrDecodeEntry(idx);
        if (lookupCache.size() < maxCacheEntries) {
            double[][] prev = lookupCache.putIfAbsent(cacheKey, decoded);
            if (prev != null) {
                return prev;
            }
        }
        return decoded;
    }

    /** Looks up {@code (blockIdx, stateKey)} on the {@link #OUTLINE} channel. */
    public double[][] lookupOutline(int blockIdx, int stateKey) {
        return lookup(blockIdx, stateKey, OUTLINE);
    }

    /**
     * Returns a freshly allocated deep copy of {@link #lookup(int, int, int)}, or {@code null}
     * if absent.
     */
    public double[][] lookupCopy(int blockIdx, int stateKey, int channel) {
        double[][] cached = lookup(blockIdx, stateKey, channel);
        if (cached == null) {
            return null;
        }
        if (cached.length == 0) {
            return EMPTY_BOXES;
        }
        double[][] copy = new double[cached.length][];
        for (int i = 0; i < cached.length; i++) {
            copy[i] = Arrays.copyOf(cached[i], 6);
        }
        return copy;
    }

    /**
     * Returns the raw {@link QuarterBox} records for {@code (blockIdx, stateKey, channel)},
     * falling back to {@link #STATE_DEFAULT} within the same channel only, or {@code null} if absent.
     */
    public QuarterBox[] lookupQuarterBoxes(int blockIdx, int stateKey, int channel) {
        if (entryCount == 0 || channel < 0 || channel >= CHANNEL_COUNT
                || stateKey < 0 || stateKey > STATE_DEFAULT) {
            return null;
        }
        int idx = findEntryIndex(blockIdx, stateKey, channel);
        if (idx < 0) {
            return null;
        }
        int rec = HEADER_BYTES + idx * INDEX_ENTRY_BYTES;
        int firstBox = le32(data, rec + 8);
        int count = le32(data, rec + 12);
        if (count == 0) {
            return EMPTY_QUARTER_BOXES;
        }
        QuarterBox[] out = new QuarterBox[count];
        for (int i = 0; i < count; i++) {
            int at = poolOff + (firstBox + i) * BOX_BYTES;
            out[i] = new QuarterBox(
                    le16s(data, at), le16s(data, at + 2), le16s(data, at + 4),
                    le16s(data, at + 6), le16s(data, at + 8), le16s(data, at + 10));
        }
        return out;
    }

    /** Returns true if an explicit or {@link #STATE_DEFAULT} entry exists for the given channel. */
    public boolean hasShape(int blockIdx, int stateKey, int channel) {
        if (entryCount == 0 || channel < 0 || channel >= CHANNEL_COUNT
                || stateKey < 0 || stateKey > STATE_DEFAULT) {
            return false;
        }
        return findEntryIndex(blockIdx, stateKey, channel) >= 0;
    }

    private int findEntryIndex(int blockIdx, int stateKey, int channel) {
        int exact = bsearch(blockIdx, stateKey, channel);
        if (exact >= 0) {
            return exact;
        }
        if (stateKey != STATE_DEFAULT) {
            return bsearch(blockIdx, STATE_DEFAULT, channel);
        }
        return -1;
    }

    private int bsearch(int blockIdx, int stateKey, int channel) {
        int lo = 0;
        int hi = entryCount;
        while (lo < hi) {
            int mid = lo + ((hi - lo) >>> 1);
            int rec = HEADER_BYTES + mid * INDEX_ENTRY_BYTES;
            int curBlk = le32(data, rec);
            int curSt = le16u(data, rec + 4);
            int curCh = data[rec + 6] & 0xFF;
            int cmp = compareKey(curBlk, curSt, curCh, blockIdx, stateKey, channel);
            if (cmp < 0) {
                lo = mid + 1;
            } else if (cmp > 0) {
                hi = mid;
            } else {
                return mid;
            }
        }
        return -1;
    }

    private double[][] getOrDecodeEntry(int idx) {
        double[][] existing = entryCache.get(idx);
        if (existing != null) {
            return existing;
        }
        int rec = HEADER_BYTES + idx * INDEX_ENTRY_BYTES;
        int firstBox = le32(data, rec + 8);
        int count = le32(data, rec + 12);
        double[][] decoded;
        if (count == 0) {
            decoded = EMPTY_BOXES;
        } else {
            decoded = new double[count][];
            for (int i = 0; i < count; i++) {
                int at = poolOff + (firstBox + i) * BOX_BYTES;
                decoded[i] = new double[] {
                    le16s(data, at) * INV_UNITS_PER_BLOCK,
                    le16s(data, at + 2) * INV_UNITS_PER_BLOCK,
                    le16s(data, at + 4) * INV_UNITS_PER_BLOCK,
                    le16s(data, at + 6) * INV_UNITS_PER_BLOCK,
                    le16s(data, at + 8) * INV_UNITS_PER_BLOCK,
                    le16s(data, at + 10) * INV_UNITS_PER_BLOCK
                };
            }
        }
        if (entryCache.compareAndSet(idx, null, decoded)) {
            return decoded;
        }
        double[][] raced = entryCache.get(idx);
        return raced != null ? raced : decoded;
    }

    /**
     * Rotates a {@link QuarterBox} around the block center {@code (32, 32, 32)} from
     * {@code fromFace} to {@code toFace}, matching {@code content.quarter_box_rotate_facing}.
     *
     * <p>Always returns a normalized box ({@code min <= max}). When {@code fromFace == toFace}
     * or either face is outside {@code 0..=5}, returns {@code box.normalize()}.
     */
    public static QuarterBox rotateFacing(QuarterBox box, int fromFace, int toFace) {
        if (box == null) {
            throw new IllegalArgumentException("box is null");
        }
        QuarterBox norm = box.normalize();
        if (fromFace == toFace || fromFace < 0 || fromFace >= FACE_COUNT
                || toFace < 0 || toFace >= FACE_COUNT) {
            return norm;
        }
        return rotateFromNorth(rotateToNorth(norm, fromFace), toFace).normalize();
    }

    /**
     * Rotates a block-space {@code double[6]} box {@code [minX, minY, minZ, maxX, maxY, maxZ]}
     * around the block center {@code (0.5, 0.5, 0.5)} from {@code fromFace} to {@code toFace},
     * matching {@code content.quarter_box_rotate_facing}.
     *
     * <p>Returns a new normalized {@code double[6]} array. When {@code fromFace == toFace} or
     * either face is outside {@code 0..=5}, returns the normalized input box.
     */
    public static double[] rotateFacing(double[] box, int fromFace, int toFace) {
        if (box == null || box.length < 6) {
            throw new IllegalArgumentException("box must have at least 6 coordinates");
        }
        double[] norm = normalizeDoubleBox(box[0], box[1], box[2], box[3], box[4], box[5]);
        if (fromFace == toFace || fromFace < 0 || fromFace >= FACE_COUNT
                || toFace < 0 || toFace >= FACE_COUNT) {
            return norm;
        }
        double[] rot = rotateDoubleFromNorth(rotateDoubleToNorth(norm, fromFace), toFace);
        return normalizeDoubleBox(rot[0], rot[1], rot[2], rot[3], rot[4], rot[5]);
    }

    private static QuarterBox rotateFromNorth(QuarterBox b, int dir) {
        if (dir == FACE_EAST) {
            return new QuarterBox(flipQ(b.maxZ), b.minY, b.minX, flipQ(b.minZ), b.maxY, b.maxX);
        } else if (dir == FACE_SOUTH) {
            return new QuarterBox(flipQ(b.maxX), b.minY, flipQ(b.maxZ),
                    flipQ(b.minX), b.maxY, flipQ(b.minZ));
        } else if (dir == FACE_WEST) {
            return new QuarterBox(b.minZ, b.minY, flipQ(b.maxX), b.maxZ, b.maxY, flipQ(b.minX));
        } else if (dir == FACE_DOWN) {
            return new QuarterBox(b.minX, b.minZ, flipQ(b.maxY), b.maxX, b.maxZ, flipQ(b.minY));
        } else if (dir == FACE_UP) {
            return new QuarterBox(b.minX, flipQ(b.maxZ), b.minY, b.maxX, flipQ(b.minZ), b.maxY);
        }
        return b;
    }

    private static QuarterBox rotateToNorth(QuarterBox b, int dir) {
        if (dir == FACE_EAST) {
            return rotateFromNorth(b, FACE_WEST);
        } else if (dir == FACE_SOUTH) {
            return rotateFromNorth(b, FACE_SOUTH);
        } else if (dir == FACE_WEST) {
            return rotateFromNorth(b, FACE_EAST);
        } else if (dir == FACE_DOWN) {
            return rotateFromNorth(b, FACE_UP);
        } else if (dir == FACE_UP) {
            return rotateFromNorth(b, FACE_DOWN);
        }
        return b;
    }

    private static double[] rotateDoubleFromNorth(double[] b, int dir) {
        if (dir == FACE_EAST) {
            return new double[] { 1.0 - b[5], b[1], b[0], 1.0 - b[2], b[4], b[3] };
        } else if (dir == FACE_SOUTH) {
            return new double[] { 1.0 - b[3], b[1], 1.0 - b[5], 1.0 - b[0], b[4], 1.0 - b[2] };
        } else if (dir == FACE_WEST) {
            return new double[] { b[2], b[1], 1.0 - b[3], b[5], b[4], 1.0 - b[0] };
        } else if (dir == FACE_DOWN) {
            return new double[] { b[0], b[2], 1.0 - b[4], b[3], b[5], 1.0 - b[1] };
        } else if (dir == FACE_UP) {
            return new double[] { b[0], 1.0 - b[5], b[1], b[3], 1.0 - b[2], b[4] };
        }
        return b;
    }

    private static double[] rotateDoubleToNorth(double[] b, int dir) {
        if (dir == FACE_EAST) {
            return rotateDoubleFromNorth(b, FACE_WEST);
        } else if (dir == FACE_SOUTH) {
            return rotateDoubleFromNorth(b, FACE_SOUTH);
        } else if (dir == FACE_WEST) {
            return rotateDoubleFromNorth(b, FACE_EAST);
        } else if (dir == FACE_DOWN) {
            return rotateDoubleFromNorth(b, FACE_UP);
        } else if (dir == FACE_UP) {
            return rotateDoubleFromNorth(b, FACE_DOWN);
        }
        return b;
    }

    private static double[] normalizeDoubleBox(double x0, double y0, double z0,
            double x1, double y1, double z1) {
        return new double[] {
            x0 <= x1 ? x0 : x1,
            y0 <= y1 ? y0 : y1,
            z0 <= z1 ? z0 : z1,
            x0 <= x1 ? x1 : x0,
            y0 <= y1 ? y1 : y0,
            z0 <= z1 ? z1 : z0
        };
    }

    private static short flipQ(short v) {
        return clampI16(FULL_I32 - (int) v);
    }

    private static short clampI16(int v) {
        if (v < Short.MIN_VALUE) {
            return Short.MIN_VALUE;
        }
        if (v > Short.MAX_VALUE) {
            return Short.MAX_VALUE;
        }
        return (short) v;
    }

    private static long packCacheKey(int blockIdx, int stateKey, int channel) {
        return (Integer.toUnsignedLong(blockIdx) << 24)
                | ((stateKey & 0xFFFFL) << 8)
                | (channel & 0xFFL);
    }

    private static int compareKey(int blkA, int stA, int chA, int blkB, int stB, int chB) {
        int c = Integer.compareUnsigned(blkA, blkB);
        if (c != 0) {
            return c;
        }
        if (stA != stB) {
            return stA < stB ? -1 : 1;
        }
        return Integer.compare(chA, chB);
    }

    private static int crc32(byte[] buf, int off, int len) {
        CRC32 crc = new CRC32();
        crc.update(buf, off, len);
        return (int) crc.getValue();
    }

    private static short le16s(byte[] d, int i) {
        return (short) ((d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8));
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

    private static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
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
}
