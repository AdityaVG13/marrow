package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Immutable reader, verifier, and {@link MethodHandle} binder for Marrow's
 * binary {@code MVMAP\0\0\1} symbol table format (see {@code packages/core/mappings/mvmap.blood}).
 */
public final class SymbolTable {
    /** Binary format version stored at byte 7 of the magic header. */
    public static final int VERSION = 1;
    /** Fixed header byte size. */
    public static final int HEADER_BYTES = 32;
    /** Fixed entry byte size. */
    public static final int ENTRY_BYTES = 36;
    /** Fixed trailing BLAKE3-256 checksum byte size. */
    public static final int CHECKSUM_BYTES = 32;
    /** Minimum valid image length (header plus trailing checksum). */
    public static final int MIN_BYTES = HEADER_BYTES + CHECKSUM_BYTES;

    /** Minimum packed {@code mc_code} where unmapped symbols pass through as identity. */
    public static final int IDENTITY_MIN_MC_CODE = 260100;

    /** Packed Minecraft version code for 1.7.10. */
    public static final int MC_1_7_10 = 10710;
    /** Packed Minecraft version code for 1.21.1. */
    public static final int MC_1_21_1 = 12101;
    /** Packed Minecraft version code for 26.1.2. */
    public static final int MC_26_1_2 = 260102;

    /** Bitmask for the 2-bit entry kind tag in {@link Entry#flags()}. */
    public static final int KIND_MASK = 0x3;
    /** Entry kind tag for a class mapping. */
    public static final int KIND_CLASS = 0;
    /** Entry kind tag for a field mapping. */
    public static final int KIND_FIELD = 1;
    /** Entry kind tag for a method mapping. */
    public static final int KIND_METHOD = 2;

    /** Attribute flag set when target matches canonical Mojang name and descriptor. */
    public static final int FLAG_IDENTITY = 1 << 2;
    /** Attribute flag marking a static member when recorded by the producer. */
    public static final int FLAG_STATIC = 1 << 3;
    /** Attribute flag marking a synthetic or bridge member. */
    public static final int FLAG_SYNTHETIC = 1 << 4;
    /** Attribute flag marking a symbol actively hooked by the host agent. */
    public static final int FLAG_HOOK = 1 << 5;
    /** Attribute flag marking an entry inserted or replaced by a version overlay. */
    public static final int FLAG_OVERLAY = 1 << 6;

    private static final int RESERVED_FLAGS_MASK = 0xFFFF0000;
    private static final long U32_MAX = 0xFFFFFFFFL;
    private static final byte SEP = (byte) '\t';
    private static final byte[] MAGIC = {'M', 'V', 'M', 'A', 'P', 0, 0, 1};
    private static final int KEY_SCRATCH_BYTES = 512;
    private static final int KEY_INVALID = -1;
    private static final int KEY_TOO_LONG = -2;
    private static final ThreadLocal<byte[]> KEY_SCRATCH =
        ThreadLocal.withInitial(() -> new byte[KEY_SCRATCH_BYTES]);

    /** Resolved symbol entry returned by field, method, and exact lookups. */
    public static final class Entry {
        private final String name;
        private final String desc;
        private final int flags;

        /** Creates a resolved entry. */
        public Entry(String name, String desc, int flags) {
            this.name = Objects.requireNonNull(name, "name");
            this.desc = Objects.requireNonNull(desc, "desc");
            this.flags = flags;
        }

        /** Target (obfuscated or identity) symbol name. */
        public String name() {
            return name;
        }

        /** Target JVM descriptor, or {@code ""} when omitted (such as for classes). */
        public String desc() {
            return desc;
        }

        /** Packed kind tag (bits 0..1) and attribute flags (bits 2..15). */
        public int flags() {
            return flags;
        }

        /** Returns the 2-bit symbol kind tag. */
        public int kind() {
            return flags & KIND_MASK;
        }

        /** Returns {@code true} when {@link #FLAG_IDENTITY} is set. */
        public boolean isIdentity() {
            return (flags & FLAG_IDENTITY) != 0;
        }

        /** Returns {@code true} when {@link #FLAG_STATIC} is set. */
        public boolean isStatic() {
            return (flags & FLAG_STATIC) != 0;
        }

        /** Returns {@code true} when {@link #FLAG_SYNTHETIC} is set. */
        public boolean isSynthetic() {
            return (flags & FLAG_SYNTHETIC) != 0;
        }

        /** Returns {@code true} when {@link #FLAG_HOOK} is set. */
        public boolean isHook() {
            return (flags & FLAG_HOOK) != 0;
        }

        /** Returns {@code true} when {@link #FLAG_OVERLAY} is set. */
        public boolean isOverlay() {
            return (flags & FLAG_OVERLAY) != 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Entry)) {
                return false;
            }
            Entry other = (Entry) o;
            return flags == other.flags && name.equals(other.name) && desc.equals(other.desc);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * name.hashCode() + desc.hashCode()) + flags;
        }

        @Override
        public String toString() {
            return "Entry{name=" + name + ", desc=" + desc + ", flags=0x" + Integer.toHexString(flags) + "}";
        }
    }

    private final byte[] data;
    private final int mcCode;
    private final int classCount;
    private final int fieldCount;
    private final int methodCount;
    private final int entryCount;
    private final int poolStart;
    private final int poolLen;
    private final boolean identityMode;
    private final byte[] checksum;
    private final byte[] imageHash;

    private SymbolTable(
        byte[] data,
        int mcCode,
        int classCount,
        int fieldCount,
        int methodCount,
        int entryCount,
        int poolStart,
        int poolLen,
        byte[] checksum,
        byte[] imageHash
    ) {
        this.data = data;
        this.mcCode = mcCode;
        this.classCount = classCount;
        this.fieldCount = fieldCount;
        this.methodCount = methodCount;
        this.entryCount = entryCount;
        this.poolStart = poolStart;
        this.poolLen = poolLen;
        this.identityMode = Integer.compareUnsigned(mcCode, IDENTITY_MIN_MC_CODE) >= 0;
        this.checksum = checksum;
        this.imageHash = imageHash;
    }

    /**
     * Parses and fully verifies an {@code MVMAP\0\0\1} binary image.
     *
     * <p>Copies the input array before validating header magic/version, bounds,
     * trailing BLAKE3-256 checksum, UTF-8 validity, unsigned ascending {@code key_hash}
     * order, exact {@code xxh64(key, 0)} hashes, canonical key syntax, per-kind counts,
     * and absence of duplicate keys.
     *
     * @throws IllegalArgumentException if the image is null or fails any check.
     */
    public static SymbolTable parse(byte[] raw) {
        if (raw == null) {
            throw new IllegalArgumentException("MVMAP image is null");
        }
        byte[] data = raw.clone();
        int len = data.length;
        if (len < MIN_BYTES) {
            throw new IllegalArgumentException("MVMAP truncated: " + len + " bytes (minimum " + MIN_BYTES + ")");
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) {
                throw new IllegalArgumentException("MVMAP bad magic/version at byte " + i);
            }
        }

        int mcCode = Xxh64.le32(data, 8);
        int classCount = Xxh64.le32(data, 12);
        int fieldCount = Xxh64.le32(data, 16);
        int methodCount = Xxh64.le32(data, 20);
        int poolBytes = Xxh64.le32(data, 24);
        int headerFlags = Xxh64.le32(data, 28);
        if (headerFlags != 0) {
            throw new IllegalArgumentException("MVMAP unsupported header_flags: 0x" + Integer.toHexString(headerFlags));
        }

        long totalLong = Integer.toUnsignedLong(classCount)
            + Integer.toUnsignedLong(fieldCount)
            + Integer.toUnsignedLong(methodCount);
        if (totalLong > U32_MAX) {
            throw new IllegalArgumentException("MVMAP entry count overflow: " + totalLong);
        }

        int bodyLen = len - CHECKSUM_BYTES;
        int avail = bodyLen - HEADER_BYTES;
        if (totalLong > avail / ENTRY_BYTES) {
            throw new IllegalArgumentException("MVMAP entry table truncated: need " + totalLong + " entries");
        }
        int total = (int) totalLong;
        int poolStart = HEADER_BYTES + total * ENTRY_BYTES;
        long poolLenLong = Integer.toUnsignedLong(poolBytes);
        long rem = bodyLen - poolStart;
        if (poolLenLong > rem) {
            throw new IllegalArgumentException("MVMAP string pool truncated: declared " + poolLenLong + ", have " + rem);
        }
        if (poolLenLong < rem) {
            throw new IllegalArgumentException("MVMAP trailing bytes after pool: " + (rem - poolLenLong));
        }
        int poolLen = (int) poolLenLong;

        byte[] digest = Blake3.hash(data, 0, bodyLen);
        if (!Blake3.constantTimeEquals(digest, 0, data, bodyLen, CHECKSUM_BYTES)) {
            throw new IllegalArgumentException("MVMAP BLAKE3-256 checksum mismatch");
        }

        if (total == 0) {
            if (poolLen != 0) {
                throw new IllegalArgumentException("MVMAP empty table has non-empty string pool: " + poolLen);
            }
            return new SymbolTable(data, mcCode, 0, 0, 0, 0, poolStart, 0, digest, Blake3.hash(data));
        }

        if (!isValidUtf8(data, poolStart, poolLen)) {
            throw new IllegalArgumentException("MVMAP string pool contains invalid UTF-8");
        }

        int seenC = 0;
        int seenF = 0;
        int seenM = 0;
        long prevHash = 0L;
        int runStart = 0;
        for (int i = 0; i < total; i++) {
            int off = HEADER_BYTES + i * ENTRY_BYTES;
            long h = Xxh64.le64(data, off);
            if (i > 0 && Long.compareUnsigned(h, prevHash) < 0) {
                throw new IllegalArgumentException("MVMAP entry table unsorted at index " + i);
            }

            long ko = Integer.toUnsignedLong(Xxh64.le32(data, off + 8));
            long kl = Integer.toUnsignedLong(Xxh64.le32(data, off + 12));
            long no = Integer.toUnsignedLong(Xxh64.le32(data, off + 16));
            long nl = Integer.toUnsignedLong(Xxh64.le32(data, off + 20));
            long doff = Integer.toUnsignedLong(Xxh64.le32(data, off + 24));
            long dl = Integer.toUnsignedLong(Xxh64.le32(data, off + 28));
            int flags = Xxh64.le32(data, off + 32);

            if ((flags & RESERVED_FLAGS_MASK) != 0) {
                throw new IllegalArgumentException("MVMAP entry " + i + " sets reserved flags: 0x" + Integer.toHexString(flags));
            }
            int kind = flags & KIND_MASK;
            byte wantTag;
            int wantSeps;
            if (kind == KIND_CLASS) {
                seenC++;
                wantTag = (byte) 'C';
                wantSeps = 1;
            } else if (kind == KIND_FIELD) {
                seenF++;
                wantTag = (byte) 'F';
                wantSeps = 2;
            } else if (kind == KIND_METHOD) {
                seenM++;
                wantTag = (byte) 'M';
                wantSeps = 3;
            } else {
                throw new IllegalArgumentException("MVMAP entry " + i + " has invalid kind: " + kind);
            }

            if (kl == 0L || nl == 0L) {
                throw new IllegalArgumentException("MVMAP entry " + i + " has empty key or obfuscated name");
            }
            if (ko > poolLenLong || kl > poolLenLong - ko) {
                throw new IllegalArgumentException("MVMAP entry " + i + " key out of pool bounds");
            }
            if (no > poolLenLong || nl > poolLenLong - no) {
                throw new IllegalArgumentException("MVMAP entry " + i + " obf_name out of pool bounds");
            }
            if (dl == 0L) {
                if (doff != 0L && doff > poolLenLong) {
                    throw new IllegalArgumentException("MVMAP entry " + i + " empty obf_desc offset out of bounds");
                }
            } else if (doff > poolLenLong || dl > poolLenLong - doff) {
                throw new IllegalArgumentException("MVMAP entry " + i + " obf_desc out of pool bounds");
            }

            int ks = poolStart + (int) ko;
            int kli = (int) kl;
            int ns = poolStart + (int) no;
            int nli = (int) nl;
            if (!isValidUtf8(data, ks, kli) || !isValidUtf8(data, ns, nli)) {
                throw new IllegalArgumentException("MVMAP entry " + i + " key or name is not valid UTF-8");
            }
            if (dl > 0L && !isValidUtf8(data, poolStart + (int) doff, (int) dl)) {
                throw new IllegalArgumentException("MVMAP entry " + i + " obf_desc is not valid UTF-8");
            }
            if (!isValidCanonicalKey(data, ks, kli, wantTag, wantSeps)) {
                throw new IllegalArgumentException("MVMAP entry " + i + " has invalid canonical key");
            }
            long computed = Xxh64.hash(data, ks, kli, 0L);
            if (computed != h) {
                throw new IllegalArgumentException("MVMAP entry " + i + " key_hash mismatch");
            }

            if (i == 0 || h != prevHash) {
                runStart = i;
            } else {
                for (int j = runStart; j < i; j++) {
                    int poff = HEADER_BYTES + j * ENTRY_BYTES;
                    int pko = Xxh64.le32(data, poff + 8);
                    int pkl = Xxh64.le32(data, poff + 12);
                    if (pkl == kli && bytesEqual(data, poolStart + pko, data, ks, kli)) {
                        throw new IllegalArgumentException("MVMAP duplicate canonical key at index " + i);
                    }
                }
            }
            prevHash = h;
        }

        if (seenC != classCount || seenF != fieldCount || seenM != methodCount) {
            throw new IllegalArgumentException(
                "MVMAP kind count mismatch: header=(" + Integer.toUnsignedString(classCount) + ","
                    + Integer.toUnsignedString(fieldCount) + "," + Integer.toUnsignedString(methodCount)
                    + ") actual=(" + seenC + "," + seenF + "," + seenM + ")");
        }

        return new SymbolTable(data, mcCode, classCount, fieldCount, methodCount, total, poolStart, poolLen, digest, Blake3.hash(data));
    }

    /** Creates an empty verified table in identity pass-through mode for {@code mcCode >= 260100}. */
    public static SymbolTable identity(int mcCode) {
        if (Integer.compareUnsigned(mcCode, IDENTITY_MIN_MC_CODE) < 0) {
            throw new IllegalArgumentException(
                "Identity table requires mc_code >= " + IDENTITY_MIN_MC_CODE + ", got " + Integer.toUnsignedString(mcCode));
        }
        byte[] img = new byte[MIN_BYTES];
        System.arraycopy(MAGIC, 0, img, 0, MAGIC.length);
        Xxh64.putLe32(img, 8, mcCode);
        byte[] digest = Blake3.hash(img, 0, HEADER_BYTES);
        System.arraycopy(digest, 0, img, HEADER_BYTES, CHECKSUM_BYTES);
        return new SymbolTable(img, mcCode, 0, 0, 0, 0, HEADER_BYTES, 0, digest, Blake3.hash(img));
    }

    /** Returns the packed Minecraft version code (for example {@code 10710}, {@code 12101}, {@code 260102}). */
    public int mcCode() {
        return mcCode;
    }

    /** Returns the number of class entries stored in the table. */
    public int classCount() {
        return classCount;
    }

    /** Returns the number of field entries stored in the table. */
    public int fieldCount() {
        return fieldCount;
    }

    /** Returns the number of method entries stored in the table. */
    public int methodCount() {
        return methodCount;
    }

    /** Returns the total number of class, field, and method entries stored in the table. */
    public int entryCount() {
        return entryCount;
    }

    /** Returns the UTF-8 string pool length in bytes. */
    public int poolBytes() {
        return poolLen;
    }

    /** Returns {@code true} when {@code mc_code >= 260100} and unmapped lookups pass through as identity. */
    public boolean isIdentityMode() {
        return identityMode;
    }

    /** Returns a copy of the embedded trailing 32-byte BLAKE3-256 checksum over {@code [0..bodyLen)}. */
    public byte[] checksum() {
        return checksum.clone();
    }

    /** Returns a copy of the 32-byte BLAKE3-256 digest of the complete raw MVMAP image. */
    public byte[] imageHash() {
        return imageHash.clone();
    }

    /**
     * Looks up a class by JVM internal Mojang name.
     *
     * <p>Returns the mapped obfuscated internal name, {@code mojang} when absent in
     * identity mode ({@code mc_code >= 260100}), or {@code null} otherwise.
     */
    public String findClass(String mojang) {
        Entry e = findClassExact(mojang);
        if (e != null) {
            return e.name();
        }
        return identityMode ? mojang : null;
    }

    /**
     * Looks up a field by JVM internal owner name and Mojang field name.
     *
     * <p>Returns the mapped entry, a synthetic identity entry (with empty descriptor)
     * when absent in identity mode ({@code mc_code >= 260100}), or {@code null} otherwise.
     */
    public Entry findField(String owner, String name) {
        Entry e = findFieldExact(owner, name);
        if (e != null) {
            return e;
        }
        return identityMode ? new Entry(name, "", KIND_FIELD | FLAG_IDENTITY) : null;
    }

    /**
     * Looks up a method by JVM internal owner name, Mojang method name, and Mojang JVM descriptor.
     *
     * <p>Returns the mapped entry, a synthetic identity entry when absent in identity
     * mode ({@code mc_code >= 260100}), or {@code null} otherwise.
     */
    public Entry findMethod(String owner, String name, String desc) {
        Entry e = findMethodExact(owner, name, desc);
        if (e != null) {
            return e;
        }
        return identityMode ? new Entry(name, desc, KIND_METHOD | FLAG_IDENTITY) : null;
    }

    /** Raw table lookup for a class entry without identity pass-through. */
    public Entry findClassExact(String mojang) {
        Objects.requireNonNull(mojang, "mojang");
        return findExact(KIND_CLASS, (byte) 'C', mojang, null, null);
    }

    /** Raw table lookup for a field entry without identity pass-through. */
    public Entry findFieldExact(String owner, String name) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
        return findExact(KIND_FIELD, (byte) 'F', owner, name, null);
    }

    /** Raw table lookup for a method entry without identity pass-through. */
    public Entry findMethodExact(String owner, String name, String desc) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(desc, "desc");
        return findExact(KIND_METHOD, (byte) 'M', owner, name, desc);
    }

    private Entry findExact(int kind, byte tag, String p0, String p1, String p2) {
        if (entryCount == 0) {
            return null;
        }
        byte[] scratch = KEY_SCRATCH.get();
        int keyLen = encodeKeyInto(tag, p0, p1, p2, scratch);
        if (keyLen >= 0) {
            return findByKey(kind, scratch, keyLen);
        }
        if (keyLen == KEY_INVALID) {
            return null;
        }
        byte[] key = encodeKey(tag, p0, p1, p2);
        return key == null ? null : findByKey(kind, key, key.length);
    }

    /**
     * Resolves and binds a method (or {@code <init>} constructor when {@code !isStatic})
     * using {@code lookup}, throwing an {@link IllegalStateException} listing both Mojang
     * and obfuscated names if resolution or linking fails.
     */
    public MethodHandle bindMethod(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        String desc,
        boolean isStatic
    ) {
        Objects.requireNonNull(lookup, "lookup");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(desc, "desc");

        String obfOwner = findClass(owner);
        if (obfOwner == null) {
            throw new IllegalStateException(
                "Missing class mapping for Mojang '" + owner + "' (obf=<unmapped>, mc_code="
                    + Integer.toUnsignedString(mcCode) + ") while binding method " + owner + "." + name + desc);
        }
        Entry m = findMethod(owner, name, desc);
        if (m == null) {
            throw new IllegalStateException(
                "Missing method mapping for Mojang '" + owner + "." + name + desc
                    + "' (obfOwner='" + obfOwner + "', obf=<unmapped>, mc_code="
                    + Integer.toUnsignedString(mcCode) + ")");
        }
        String obfName = m.name();
        String obfDesc = m.desc().isEmpty() ? desc : m.desc();
        String kindLabel = "<init>".equals(obfName) ? "constructor" : (isStatic ? "static method" : "virtual method");
        String mojangSig = owner + "." + name + desc;
        String obfSig = obfOwner + "." + obfName + obfDesc;

        Class<?> ownerClass = loadClass(loader, owner, obfOwner, kindLabel, mojangSig, obfSig);
        try {
            MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, loader);
            if ("<init>".equals(obfName)) {
                if (isStatic) {
                    throw new IllegalStateException(
                        "Cannot bind constructor as static: Mojang '" + mojangSig + "', obf '" + obfSig + "'");
                }
                return lookup.findConstructor(ownerClass, mt);
            }
            return isStatic ? lookup.findStatic(ownerClass, obfName, mt) : lookup.findVirtual(ownerClass, obfName, mt);
        } catch (NoSuchMethodException | IllegalAccessException | TypeNotPresentException
            | IllegalArgumentException | LinkageError e) {
            throw new IllegalStateException(
                "Failed to bind " + kindLabel + ": Mojang '" + mojangSig + "', obf '" + obfSig
                    + "' (mc_code=" + Integer.toUnsignedString(mcCode) + "): " + e, e);
        }
    }

    /**
     * Resolves and binds a field getter, inferring the JVM field type from the table's
     * {@code obf_desc} or (when empty, such as in identity mode) from the target class.
     */
    public MethodHandle bindFieldGetter(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        boolean isStatic
    ) {
        return bindField(loader, lookup, owner, name, null, isStatic, true);
    }

    /** Resolves and binds a field getter with an explicit target {@code fieldType}. */
    public MethodHandle bindFieldGetter(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        Class<?> fieldType,
        boolean isStatic
    ) {
        Objects.requireNonNull(fieldType, "fieldType");
        return bindField(loader, lookup, owner, name, fieldType, isStatic, true);
    }

    /**
     * Resolves and binds a field setter, inferring the JVM field type from the table's
     * {@code obf_desc} or (when empty, such as in identity mode) from the target class.
     */
    public MethodHandle bindFieldSetter(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        boolean isStatic
    ) {
        return bindField(loader, lookup, owner, name, null, isStatic, false);
    }

    /** Resolves and binds a field setter with an explicit target {@code fieldType}. */
    public MethodHandle bindFieldSetter(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        Class<?> fieldType,
        boolean isStatic
    ) {
        Objects.requireNonNull(fieldType, "fieldType");
        return bindField(loader, lookup, owner, name, fieldType, isStatic, false);
    }

    private MethodHandle bindField(
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        Class<?> explicitType,
        boolean isStatic,
        boolean isGetter
    ) {
        Objects.requireNonNull(lookup, "lookup");
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(name, "name");

        String kindLabel = (isStatic ? "static " : "") + (isGetter ? "field getter" : "field setter");
        String obfOwner = findClass(owner);
        if (obfOwner == null) {
            throw new IllegalStateException(
                "Missing class mapping for Mojang '" + owner + "' (obf=<unmapped>, mc_code="
                    + Integer.toUnsignedString(mcCode) + ") while binding " + kindLabel + " " + owner + "." + name);
        }
        Entry f = findField(owner, name);
        if (f == null) {
            throw new IllegalStateException(
                "Missing field mapping for Mojang '" + owner + "." + name
                    + "' (obfOwner='" + obfOwner + "', obf=<unmapped>, mc_code="
                    + Integer.toUnsignedString(mcCode) + ")");
        }
        String obfName = f.name();
        String obfDesc = f.desc();
        String mojangSig = owner + "." + name;
        String obfSig = obfOwner + "." + obfName + (obfDesc.isEmpty() ? "" : ":" + obfDesc);

        Class<?> ownerClass = loadClass(loader, owner, obfOwner, kindLabel, mojangSig, obfSig);
        try {
            Class<?> fieldType = explicitType;
            if (fieldType == null) {
                if (!obfDesc.isEmpty()) {
                    MethodType mt = MethodType.fromMethodDescriptorString("(" + obfDesc + ")V", loader);
                    if (mt.parameterCount() != 1) {
                        throw new IllegalArgumentException("Invalid field descriptor: " + obfDesc);
                    }
                    fieldType = mt.parameterType(0);
                } else {
                    fieldType = findFieldType(ownerClass, obfName, isStatic);
                    if (fieldType == null) {
                        throw new NoSuchFieldException(obfOwner + "." + obfName);
                    }
                }
            }
            if (isGetter) {
                return isStatic
                    ? lookup.findStaticGetter(ownerClass, obfName, fieldType)
                    : lookup.findGetter(ownerClass, obfName, fieldType);
            }
            return isStatic
                ? lookup.findStaticSetter(ownerClass, obfName, fieldType)
                : lookup.findSetter(ownerClass, obfName, fieldType);
        } catch (NoSuchFieldException | IllegalAccessException | TypeNotPresentException
            | IllegalArgumentException | LinkageError e) {
            throw new IllegalStateException(
                "Failed to bind " + kindLabel + ": Mojang '" + mojangSig + "', obf '" + obfSig
                    + "' (mc_code=" + Integer.toUnsignedString(mcCode) + "): " + e, e);
        }
    }

    private Class<?> loadClass(
        ClassLoader loader,
        String mojangOwner,
        String obfOwner,
        String kindLabel,
        String mojangSig,
        String obfSig
    ) {
        String binaryName = obfOwner.replace('/', '.');
        try {
            return Class.forName(binaryName, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException(
                "Failed to load owner class while binding " + kindLabel + ": Mojang '" + mojangOwner
                    + "' ('" + mojangSig + "'), obf '" + obfOwner + "' ('" + obfSig
                    + "', mc_code=" + Integer.toUnsignedString(mcCode) + "): " + e, e);
        }
    }

    private static Class<?> findFieldType(Class<?> ownerClass, String obfName, boolean isStatic) {
        for (Class<?> c = ownerClass; c != null; c = c.getSuperclass()) {
            Field[] declared = c.getDeclaredFields();
            for (Field f : declared) {
                if (f.getName().equals(obfName)) {
                    return f.getType();
                }
            }
        }
        if (isStatic) {
            Field[] pub = ownerClass.getFields();
            for (Field f : pub) {
                if (f.getName().equals(obfName)) {
                    return f.getType();
                }
            }
        }
        return null;
    }

    private Entry findByKey(int kind, byte[] key, int keyLen) {
        if (entryCount == 0) {
            return null;
        }
        long target = Xxh64.hash(key, 0, keyLen, 0L);
        int lo = 0;
        int hi = entryCount;
        while (lo < hi) {
            int mid = lo + ((hi - lo) >>> 1);
            long h = Xxh64.le64(data, HEADER_BYTES + mid * ENTRY_BYTES);
            if (Long.compareUnsigned(h, target) < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        int pos = lo;
        while (pos < entryCount) {
            int off = HEADER_BYTES + pos * ENTRY_BYTES;
            if (Xxh64.le64(data, off) != target) {
                break;
            }
            int flags = Xxh64.le32(data, off + 32);
            if ((flags & KIND_MASK) == kind) {
                int ko = Xxh64.le32(data, off + 8);
                int kl = Xxh64.le32(data, off + 12);
                if (kl == keyLen && bytesEqual(data, poolStart + ko, key, 0, kl)) {
                    int no = Xxh64.le32(data, off + 16);
                    int nl = Xxh64.le32(data, off + 20);
                    int doff = Xxh64.le32(data, off + 24);
                    int dl = Xxh64.le32(data, off + 28);
                    String obfName = new String(data, poolStart + no, nl, StandardCharsets.UTF_8);
                    String obfDesc = dl > 0 ? new String(data, poolStart + doff, dl, StandardCharsets.UTF_8) : "";
                    return new Entry(obfName, obfDesc, flags);
                }
            }
            pos++;
        }
        return null;
    }

    private static int encodeKeyInto(byte tag, String p0, String p1, String p2, byte[] buf) {
        if (buf.length < 3) {
            return KEY_TOO_LONG;
        }
        buf[0] = tag;
        buf[1] = SEP;
        int pos = appendUtf8Token(p0, buf, 2);
        if (pos < 0) {
            return pos;
        }
        if (p1 != null) {
            if (pos >= buf.length) {
                return KEY_TOO_LONG;
            }
            buf[pos++] = SEP;
            pos = appendUtf8Token(p1, buf, pos);
            if (pos < 0) {
                return pos;
            }
        }
        if (p2 != null) {
            if (pos >= buf.length) {
                return KEY_TOO_LONG;
            }
            buf[pos++] = SEP;
            pos = appendUtf8Token(p2, buf, pos);
            if (pos < 0) {
                return pos;
            }
        }
        return pos;
    }

    private static int appendUtf8Token(String s, byte[] buf, int pos) {
        int len = s.length();
        if (len == 0) {
            return KEY_INVALID;
        }
        int cap = buf.length;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                if (c == '\0' || c == '\t' || c == '\n' || c == '\r') {
                    return KEY_INVALID;
                }
                if (pos >= cap) {
                    return KEY_TOO_LONG;
                }
                buf[pos++] = (byte) c;
            } else if (c < 0x800) {
                if (cap - pos < 2) {
                    return KEY_TOO_LONG;
                }
                buf[pos++] = (byte) (0xC0 | (c >>> 6));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= len) {
                    return KEY_INVALID;
                }
                char lo = s.charAt(i + 1);
                if (!Character.isLowSurrogate(lo)) {
                    return KEY_INVALID;
                }
                i++;
                int cp = Character.toCodePoint(c, lo);
                if (cap - pos < 4) {
                    return KEY_TOO_LONG;
                }
                buf[pos++] = (byte) (0xF0 | (cp >>> 18));
                buf[pos++] = (byte) (0x80 | ((cp >>> 12) & 0x3F));
                buf[pos++] = (byte) (0x80 | ((cp >>> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (cp & 0x3F));
            } else if (Character.isLowSurrogate(c)) {
                return KEY_INVALID;
            } else {
                if (cap - pos < 3) {
                    return KEY_TOO_LONG;
                }
                buf[pos++] = (byte) (0xE0 | (c >>> 12));
                buf[pos++] = (byte) (0x80 | ((c >>> 6) & 0x3F));
                buf[pos++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return pos;
    }

    private static byte[] encodeKey(byte tag, String p0, String p1, String p2) {
        if (!isValidQueryToken(p0)) {
            return null;
        }
        if (p1 != null && !isValidQueryToken(p1)) {
            return null;
        }
        if (p2 != null && !isValidQueryToken(p2)) {
            return null;
        }
        byte[] b0 = p0.getBytes(StandardCharsets.UTF_8);
        byte[] b1 = p1 != null ? p1.getBytes(StandardCharsets.UTF_8) : null;
        byte[] b2 = p2 != null ? p2.getBytes(StandardCharsets.UTF_8) : null;
        int len = 2 + b0.length + (b1 != null ? 1 + b1.length : 0) + (b2 != null ? 1 + b2.length : 0);
        byte[] key = new byte[len];
        key[0] = tag;
        key[1] = SEP;
        int pos = 2;
        System.arraycopy(b0, 0, key, pos, b0.length);
        pos += b0.length;
        if (b1 != null) {
            key[pos++] = SEP;
            System.arraycopy(b1, 0, key, pos, b1.length);
            pos += b1.length;
        }
        if (b2 != null) {
            key[pos++] = SEP;
            System.arraycopy(b2, 0, key, pos, b2.length);
        }
        return key;
    }

    private static boolean isValidQueryToken(String s) {
        int len = s.length();
        if (len == 0) {
            return false;
        }
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c == '\0' || c == '\t' || c == '\n' || c == '\r') {
                return false;
            }
            if (Character.isHighSurrogate(c)) {
                if (i + 1 >= len || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return false;
                }
                i++;
            } else if (Character.isLowSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidCanonicalKey(byte[] d, int off, int len, byte wantTag, int wantSeps) {
        if (len < 3 || d[off] != wantTag || d[off + 1] != SEP || d[off + len - 1] == SEP) {
            return false;
        }
        int seps = 0;
        for (int i = 0; i < len; i++) {
            byte b = d[off + i];
            if (b == SEP) {
                seps++;
                if (i > 0 && d[off + i - 1] == SEP) {
                    return false;
                }
            } else if (b == '\0' || b == '\r' || b == '\n') {
                return false;
            }
        }
        return seps == wantSeps;
    }

    private static boolean isValidUtf8(byte[] d, int off, int len) {
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = d[i++] & 0xFF;
            if (b0 <= 0x7F) {
                continue;
            }
            if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i >= end || (d[i++] & 0xC0) != 0x80) {
                    return false;
                }
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (i + 1 >= end) {
                    return false;
                }
                int b1 = d[i++] & 0xFF;
                int b2 = d[i++] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xE0 && b1 < 0xA0) {
                    return false;
                }
                if (b0 == 0xED && b1 >= 0xA0) {
                    return false;
                }
            } else if (b0 >= 0xF0 && b0 <= 0xF4) {
                if (i + 2 >= end) {
                    return false;
                }
                int b1 = d[i++] & 0xFF;
                int b2 = d[i++] & 0xFF;
                int b3 = d[i++] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xF0 && b1 < 0x90) {
                    return false;
                }
                if (b0 == 0xF4 && b1 >= 0x90) {
                    return false;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    private static boolean bytesEqual(byte[] a, int aOff, byte[] b, int bOff, int len) {
        for (int i = 0; i < len; i++) {
            if (a[aOff + i] != b[bOff + i]) {
                return false;
            }
        }
        return true;
    }
}