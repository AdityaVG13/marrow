package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;

/**
 * Pure Java 8 binary reader and validator for {@code MCPT1} declarative AOT JVM
 * bytecode patch tables matching {@code packages/core/patch/{spec,lib}.blood}.
 *
 * <p>Layout (all multi-byte integers little-endian):
 * <ul>
 *   <li>24-byte header: {@code magic} ({@code 0x4D435054}), {@code version} ({@code 1}),
 *       {@code count}, {@code pool_bytes}, {@code flags} ({@code 0}), {@code crc32}
 *       (IEEE CRC-32 over {@code [0, 20)} followed by {@code [24, end)}).</li>
 *   <li>{@code count} 64-byte entry records: six {@code (off, len)} pool spans
 *       ({@code owner}, {@code member}, {@code desc}, {@code helper_class},
 *       {@code helper_method}, {@code helper_desc}), {@code mc_min: u32},
 *       {@code mc_max: u32}, {@code priority: i16}, {@code flags: u16},
 *       {@code kind: u8} ({@code 0..7}), and 3 zero reserved bytes.</li>
 *   <li>{@code pool_bytes} UTF-8 string pool.</li>
 * </ul>
 */
public final class McptPatchReader {
    public static final int MAGIC = 0x4D435054;
    public static final int VERSION = 1;
    public static final int HEADER_BYTES = 24;
    public static final int ENTRY_BYTES = 64;
    public static final int KIND_COUNT = 8;

    private static final int FLAGS_OFF = 16;
    private static final int CRC_OFF = 20;

    public static final int FLAG_NONE = 0;
    public static final int FLAG_OPTIONAL = 1 << 0;
    public static final int FLAG_STATIC_TARGET = 1 << 1;
    public static final int FLAG_CLIENT_ONLY = 1 << 2;
    public static final int FLAG_SERVER_ONLY = 1 << 3;
    public static final int FLAG_PASS_THIS = 1 << 4;
    public static final int FLAG_PASS_ARGS = 1 << 5;
    public static final int FLAG_RELOAD_SCOPED = 1 << 6;

    private McptPatchReader() {}

    /** Canonical {@code MCPT1} patch operation discriminants ({@code 0..7}). */
    public enum PatchKind {
        HEAD_HOOK(0, false),
        HEAD_VETO(1, false),
        TAIL_HOOK(2, false),
        REPLACE_FIELD_TABLE(3, true),
        DEDUPLICATE_RETURN(4, false),
        LAZY_FIELD_INIT(5, true),
        INJECT_CACHED_FIELD(6, true),
        REDIRECT_INVOKE(7, true);

        private static final PatchKind[] BY_TAG = values();

        public final int tag;
        public final boolean exclusive;

        PatchKind(int tag, boolean exclusive) {
            this.tag = tag;
            this.exclusive = exclusive;
        }

        /** Decodes a 1-byte tag ({@code 0..7}), throwing on out-of-range values. */
        public static PatchKind fromTag(int tag) {
            PatchKind kind = fromTagOrNull(tag);
            if (kind == null) {
                throw new IllegalArgumentException("invalid MCPT1 PatchKind tag: " + tag);
            }
            return kind;
        }

        /** Decodes a 1-byte tag ({@code 0..7}), or returns {@code null} when out of range. */
        public static PatchKind fromTagOrNull(int tag) {
            if (tag < 0 || tag >= BY_TAG.length) {
                return null;
            }
            return BY_TAG[tag];
        }
    }

    /** Decoded, validated {@code MCPT1} patch entry. */
    public static final class PatchEntry {
        public final String owner;
        public final String member;
        public final String desc;
        public final String helperClass;
        public final String helperMethod;
        public final String helperDesc;
        public final int mcMin;
        public final int mcMax;
        public final short priority;
        public final int flags;
        public final PatchKind kind;

        public PatchEntry(
                String owner, String member, String desc,
                String helperClass, String helperMethod, String helperDesc,
                int mcMin, int mcMax, short priority, int flags, PatchKind kind) {
            this.owner = owner;
            this.member = member;
            this.desc = desc;
            this.helperClass = helperClass;
            this.helperMethod = helperMethod;
            this.helperDesc = helperDesc;
            this.mcMin = mcMin;
            this.mcMax = mcMax;
            this.priority = priority;
            this.flags = flags;
            this.kind = kind;
        }

        /** Returns {@code true} when unsigned {@code mcCode} is in {@code [mcMin, mcMax]}. */
        public boolean matchesMc(int mcCode) {
            return Integer.compareUnsigned(mcCode, mcMin) >= 0
                && Integer.compareUnsigned(mcCode, mcMax) <= 0;
        }

        public long mcMinUnsigned() {
            return Integer.toUnsignedLong(mcMin);
        }

        public long mcMaxUnsigned() {
            return Integer.toUnsignedLong(mcMax);
        }

        public boolean hasFlag(int flag) {
            return (flags & flag) != 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof PatchEntry)) {
                return false;
            }
            PatchEntry that = (PatchEntry) o;
            return mcMin == that.mcMin
                && mcMax == that.mcMax
                && priority == that.priority
                && flags == that.flags
                && kind == that.kind
                && owner.equals(that.owner)
                && member.equals(that.member)
                && desc.equals(that.desc)
                && helperClass.equals(that.helperClass)
                && helperMethod.equals(that.helperMethod)
                && helperDesc.equals(that.helperDesc);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                owner, member, desc, helperClass, helperMethod, helperDesc,
                Integer.valueOf(mcMin), Integer.valueOf(mcMax), Short.valueOf(priority),
                Integer.valueOf(flags), kind);
        }

        @Override
        public String toString() {
            return "PatchEntry{kind=" + kind + ", owner=" + owner + ", member=" + member
                + ", desc=" + desc + ", mc=[" + mcMinUnsigned() + ".." + mcMaxUnsigned()
                + "], priority=" + priority + ", flags=0x" + Integer.toHexString(flags) + "}";
        }
    }

    /** Immutable validated {@code MCPT1} patch table. */
    public static final class PatchTable {
        public static final PatchTable EMPTY = new PatchTable(Collections.<PatchEntry>emptyList(), 0);

        private final List<PatchEntry> entries;
        private final int poolBytes;

        PatchTable(List<PatchEntry> entries, int poolBytes) {
            this.entries = Collections.unmodifiableList(entries);
            this.poolBytes = poolBytes;
        }

        public int size() {
            return entries.size();
        }

        public boolean isEmpty() {
            return entries.isEmpty();
        }

        public int poolBytes() {
            return poolBytes;
        }

        public PatchEntry get(int index) {
            return entries.get(index);
        }

        public List<PatchEntry> entries() {
            return entries;
        }

        /** Returns all entries matching unsigned {@code mcCode} in canonical table order. */
        public List<PatchEntry> filterForMc(int mcCode) {
            return filterByMc(entries, mcCode);
        }

        /** Returns all entries targeting {@code ownerMojang} and matching unsigned {@code mcCode}. */
        public List<PatchEntry> filterForClass(String ownerMojang, int mcCode) {
            if (ownerMojang == null || entries.isEmpty()) {
                return Collections.emptyList();
            }
            List<PatchEntry> out = new ArrayList<PatchEntry>();
            for (PatchEntry e : entries) {
                if (e.owner.equals(ownerMojang) && e.matchesMc(mcCode)) {
                    out.add(e);
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    /** Filters {@code entries} to those whose unsigned {@code [mcMin, mcMax]} contains {@code mcCode}. */
    public static List<PatchEntry> filterByMc(List<PatchEntry> entries, int mcCode) {
        if (entries == null || entries.isEmpty()) {
            return Collections.emptyList();
        }
        List<PatchEntry> out = new ArrayList<PatchEntry>();
        for (PatchEntry e : entries) {
            if (e != null && e.matchesMc(mcCode)) {
                out.add(e);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Computes the IEEE CRC-32 over {@code [0, 20)} followed by {@code [24, raw.length)}. */
    public static int computeCrc32(byte[] raw) {
        if (raw == null || raw.length < HEADER_BYTES) {
            throw new IllegalArgumentException("MCPT1 buffer shorter than 24-byte header");
        }
        CRC32 crc = new CRC32();
        crc.update(raw, 0, CRC_OFF);
        if (raw.length > HEADER_BYTES) {
            crc.update(raw, HEADER_BYTES, raw.length - HEADER_BYTES);
        }
        return (int) crc.getValue();
    }

    /** Returns {@code true} when {@code raw} is a fully valid canonical {@code MCPT1} table. */
    public static boolean verify(byte[] raw) {
        return parseInternal(raw, false) != null;
    }

    /**
     * Parses and validates an {@code MCPT1} buffer in full, matching {@code mcpt_verify}.
     *
     * @throws IllegalArgumentException if {@code raw} is null, malformed, tampered,
     *         out of canonical order, or contains conflicting exclusive entries.
     */
    public static PatchTable read(byte[] raw) {
        return parseInternal(raw, true);
    }

    private static PatchTable parseInternal(byte[] raw, boolean throwOnError) {
        if (raw == null) {
            return fail(throwOnError, "MCPT1 buffer is null");
        }
        if (raw.length < HEADER_BYTES) {
            return fail(throwOnError, "MCPT1 buffer truncated: " + raw.length + " bytes");
        }
        int magic = le32(raw, 0);
        if (magic != MAGIC) {
            return fail(throwOnError, "MCPT1 bad magic: 0x" + Integer.toHexString(magic));
        }
        int version = le32(raw, 4);
        if (version != VERSION) {
            return fail(throwOnError, "MCPT1 unsupported version: " + Integer.toUnsignedLong(version));
        }
        int headerFlags = le32(raw, FLAGS_OFF);
        if (headerFlags != 0) {
            return fail(throwOnError, "MCPT1 non-zero reserved header flags: 0x" + Integer.toHexString(headerFlags));
        }
        long countLong = Integer.toUnsignedLong(le32(raw, 8));
        long poolLenLong = Integer.toUnsignedLong(le32(raw, 12));
        long avail = (long) raw.length - HEADER_BYTES;
        if (countLong > avail / ENTRY_BYTES) {
            return fail(throwOnError, "MCPT1 entry count exceeds buffer length: " + countLong);
        }
        long poolStartLong = HEADER_BYTES + countLong * ENTRY_BYTES;
        if (poolLenLong != (long) raw.length - poolStartLong) {
            return fail(throwOnError, "MCPT1 pool_bytes mismatch: " + poolLenLong
                + " vs " + ((long) raw.length - poolStartLong));
        }
        if (countLong == 0L && poolLenLong != 0L) {
            return fail(throwOnError, "MCPT1 non-empty string pool with zero entries");
        }
        int storedCrc = le32(raw, CRC_OFF);
        int computedCrc = computeCrc32(raw);
        if (storedCrc != computedCrc) {
            return fail(throwOnError, "MCPT1 CRC-32 mismatch: stored=0x"
                + Integer.toHexString(storedCrc) + ", computed=0x" + Integer.toHexString(computedCrc));
        }
        int count = (int) countLong;
        int poolStart = (int) poolStartLong;
        int poolLen = (int) poolLenLong;
        if (count == 0) {
            return PatchTable.EMPTY;
        }

        CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        if (!isValidUtf8(utf8, raw, poolStart, poolLen)) {
            return fail(throwOnError, "MCPT1 string pool is not valid UTF-8");
        }

        List<PatchEntry> entries = throwOnError ? new ArrayList<PatchEntry>(count) : null;
        RawEntry[] decoded = new RawEntry[count];
        int runStart = 0;

        for (int i = 0; i < count; i++) {
            int off = HEADER_BYTES + i * ENTRY_BYTES;
            if (raw[off + 61] != 0 || raw[off + 62] != 0 || raw[off + 63] != 0) {
                return fail(throwOnError, "MCPT1 non-zero reserved entry bytes at index " + i);
            }
            int kindTag = raw[off + 60] & 0xFF;
            PatchKind kind = PatchKind.fromTagOrNull(kindTag);
            if (kind == null) {
                return fail(throwOnError, "MCPT1 invalid PatchKind " + kindTag + " at index " + i);
            }
            int mcMin = le32(raw, off + 48);
            int mcMax = le32(raw, off + 52);
            if (Integer.compareUnsigned(mcMin, mcMax) > 0) {
                return fail(throwOnError, "MCPT1 mc_min > mc_max at index " + i);
            }
            short priority = (short) le16(raw, off + 56);
            int flags = le16(raw, off + 58);

            int ownerOff = le32(raw, off);
            int ownerLen = le32(raw, off + 4);
            int memberOff = le32(raw, off + 8);
            int memberLen = le32(raw, off + 12);
            int descOff = le32(raw, off + 16);
            int descLen = le32(raw, off + 20);
            int hClsOff = le32(raw, off + 24);
            int hClsLen = le32(raw, off + 28);
            int hMetOff = le32(raw, off + 32);
            int hMetLen = le32(raw, off + 36);
            int hDescOff = le32(raw, off + 40);
            int hDescLen = le32(raw, off + 44);

            if (!spanInBounds(ownerOff, ownerLen, poolLen)
                    || !spanInBounds(memberOff, memberLen, poolLen)
                    || !spanInBounds(descOff, descLen, poolLen)
                    || !spanInBounds(hClsOff, hClsLen, poolLen)
                    || !spanInBounds(hMetOff, hMetLen, poolLen)
                    || !spanInBounds(hDescOff, hDescLen, poolLen)) {
                return fail(throwOnError, "MCPT1 span out of bounds at index " + i);
            }
            if (ownerLen == 0 || memberLen == 0 || descLen == 0) {
                return fail(throwOnError, "MCPT1 empty target identifier at index " + i);
            }
            if (kind != PatchKind.INJECT_CACHED_FIELD && (hClsLen == 0 || hMetLen == 0 || hDescLen == 0)) {
                return fail(throwOnError, "MCPT1 empty helper identifier at index " + i);
            }

            String owner = decodeSpan(utf8, raw, poolStart + ownerOff, ownerLen);
            String member = decodeSpan(utf8, raw, poolStart + memberOff, memberLen);
            String desc = decodeSpan(utf8, raw, poolStart + descOff, descLen);
            String hCls = decodeSpan(utf8, raw, poolStart + hClsOff, hClsLen);
            String hMet = decodeSpan(utf8, raw, poolStart + hMetOff, hMetLen);
            String hDesc = decodeSpan(utf8, raw, poolStart + hDescOff, hDescLen);
            if (owner == null || member == null || desc == null || hCls == null || hMet == null || hDesc == null) {
                return fail(throwOnError, "MCPT1 invalid UTF-8 or NUL byte in span at index " + i);
            }
            if (owner.indexOf('.') >= 0 || (hClsLen > 0 && hCls.indexOf('.') >= 0)) {
                return fail(throwOnError, "MCPT1 dotted internal class name at index " + i);
            }

            RawEntry cur = new RawEntry(
                poolStart + ownerOff, ownerLen,
                poolStart + memberOff, memberLen,
                poolStart + descOff, descLen,
                poolStart + hClsOff, hClsLen,
                poolStart + hMetOff, hMetLen,
                poolStart + hDescOff, hDescLen,
                mcMin, mcMax, priority, flags, kindTag, kind.exclusive);
            decoded[i] = cur;

            if (i > 0) {
                RawEntry prev = decoded[i - 1];
                if (cmpRaw(raw, prev, cur) >= 0) {
                    return fail(throwOnError, "MCPT1 entries not strictly sorted at index " + i);
                }
                if (cmpTargetKey(raw, prev, cur) != 0) {
                    runStart = i;
                } else if (cur.exclusive) {
                    for (int j = runStart; j < i; j++) {
                        RawEntry earlier = decoded[j];
                        if (earlier.exclusive && rangesOverlapUnsigned(earlier.mcMin, earlier.mcMax, cur.mcMin, cur.mcMax)) {
                            return fail(throwOnError, "MCPT1 conflicting exclusive entries at " + j + " and " + i);
                        }
                    }
                }
            }

            if (entries != null) {
                entries.add(new PatchEntry(owner, member, desc, hCls, hMet, hDesc, mcMin, mcMax, priority, flags, kind));
            }
        }
        return entries != null ? new PatchTable(entries, poolLen) : PatchTable.EMPTY;
    }

    private static final class RawEntry {
        final int ownerAbs, ownerLen;
        final int memberAbs, memberLen;
        final int descAbs, descLen;
        final int hClsAbs, hClsLen;
        final int hMetAbs, hMetLen;
        final int hDescAbs, hDescLen;
        final int mcMin, mcMax;
        final short priority;
        final int flags;
        final int kindTag;
        final boolean exclusive;

        RawEntry(
                int ownerAbs, int ownerLen,
                int memberAbs, int memberLen,
                int descAbs, int descLen,
                int hClsAbs, int hClsLen,
                int hMetAbs, int hMetLen,
                int hDescAbs, int hDescLen,
                int mcMin, int mcMax, short priority, int flags, int kindTag, boolean exclusive) {
            this.ownerAbs = ownerAbs;
            this.ownerLen = ownerLen;
            this.memberAbs = memberAbs;
            this.memberLen = memberLen;
            this.descAbs = descAbs;
            this.descLen = descLen;
            this.hClsAbs = hClsAbs;
            this.hClsLen = hClsLen;
            this.hMetAbs = hMetAbs;
            this.hMetLen = hMetLen;
            this.hDescAbs = hDescAbs;
            this.hDescLen = hDescLen;
            this.mcMin = mcMin;
            this.mcMax = mcMax;
            this.priority = priority;
            this.flags = flags;
            this.kindTag = kindTag;
            this.exclusive = exclusive;
        }
    }

    private static int cmpTargetKey(byte[] raw, RawEntry a, RawEntry b) {
        int c = cmpBytesUnsigned(raw, a.ownerAbs, a.ownerLen, b.ownerAbs, b.ownerLen);
        if (c != 0) {
            return c;
        }
        c = cmpBytesUnsigned(raw, a.memberAbs, a.memberLen, b.memberAbs, b.memberLen);
        if (c != 0) {
            return c;
        }
        c = cmpBytesUnsigned(raw, a.descAbs, a.descLen, b.descAbs, b.descLen);
        if (c != 0) {
            return c;
        }
        return Short.compare(a.priority, b.priority);
    }

    private static int cmpRaw(byte[] raw, RawEntry a, RawEntry b) {
        int c = cmpTargetKey(raw, a, b);
        if (c != 0) {
            return c;
        }
        c = Integer.compare(a.kindTag, b.kindTag);
        if (c != 0) {
            return c;
        }
        c = cmpBytesUnsigned(raw, a.hClsAbs, a.hClsLen, b.hClsAbs, b.hClsLen);
        if (c != 0) {
            return c;
        }
        c = cmpBytesUnsigned(raw, a.hMetAbs, a.hMetLen, b.hMetAbs, b.hMetLen);
        if (c != 0) {
            return c;
        }
        c = cmpBytesUnsigned(raw, a.hDescAbs, a.hDescLen, b.hDescAbs, b.hDescLen);
        if (c != 0) {
            return c;
        }
        c = Integer.compareUnsigned(a.mcMin, b.mcMin);
        if (c != 0) {
            return c;
        }
        c = Integer.compareUnsigned(a.mcMax, b.mcMax);
        if (c != 0) {
            return c;
        }
        return Integer.compare(a.flags, b.flags);
    }

    private static int cmpBytesUnsigned(byte[] raw, int aOff, int aLen, int bOff, int bLen) {
        int min = Math.min(aLen, bLen);
        for (int i = 0; i < min; i++) {
            int ua = raw[aOff + i] & 0xFF;
            int ub = raw[bOff + i] & 0xFF;
            if (ua != ub) {
                return ua < ub ? -1 : 1;
            }
        }
        return Integer.compare(aLen, bLen);
    }

    private static boolean rangesOverlapUnsigned(int aMin, int aMax, int bMin, int bMax) {
        return Integer.compareUnsigned(aMin, bMax) <= 0
            && Integer.compareUnsigned(bMin, aMax) <= 0;
    }

    private static boolean spanInBounds(int rawOff, int rawLen, int poolLen) {
        long off = Integer.toUnsignedLong(rawOff);
        long len = Integer.toUnsignedLong(rawLen);
        if (len == 0L) {
            return off == 0L;
        }
        long pool = poolLen;
        return off <= pool && len <= pool - off;
    }

    private static boolean isValidUtf8(CharsetDecoder utf8, byte[] raw, int off, int len) {
        utf8.reset();
        try {
            utf8.decode(ByteBuffer.wrap(raw, off, len));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static String decodeSpan(CharsetDecoder utf8, byte[] raw, int off, int len) {
        if (len == 0) {
            return "";
        }
        for (int i = 0; i < len; i++) {
            if (raw[off + i] == 0) {
                return null;
            }
        }
        utf8.reset();
        try {
            return utf8.decode(ByteBuffer.wrap(raw, off, len)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static PatchTable fail(boolean throwOnError, String message) {
        if (throwOnError) {
            throw new IllegalArgumentException(message);
        }
        return null;
    }

    private static int le16(byte[] b, int p) {
        return (b[p] & 0xFF) | ((b[p + 1] & 0xFF) << 8);
    }

    private static int le32(byte[] b, int p) {
        return (b[p] & 0xFF)
            | ((b[p + 1] & 0xFF) << 8)
            | ((b[p + 2] & 0xFF) << 16)
            | ((b[p + 3] & 0xFF) << 24);
    }
}