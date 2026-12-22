package com.marrow.hostcore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UTFDataFormatException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Compact, iterative big-endian Minecraft binary NBT reader and writer matching
 * {@code packages/core/nbt/{lib,codec}.blood} and {@code packages/core/prim/mutf8.blood}.
 *
 * <p>Uses {@link DataInputStream#readUTF()} and {@link DataOutputStream#writeUTF(String)}
 * for native Java Modified UTF-8 ({@code 0xC0 0x80} for {@code U+0000} and 6-byte
 * CESU-8 surrogate pairs for supplementary code points), validates strict MUTF-8
 * (rejecting raw {@code 0x00}, other overlong sequences, lone or reversed UTF-16
 * surrogates, and 4-byte UTF-8 sequences), supports all 13 NBT tag types {@code 0..12},
 * preserves raw IEEE-754 float/double bit patterns, and enforces depth and node caps
 * (default {@link #DEFAULT_MAX_DEPTH} = 32, {@link #DEFAULT_MAX_NODES} = 4096) to
 * block NBT bombs.
 */
public final class JavaNbtMutf8 {
    /** Tag ID 0: compound terminator or element type of an empty list. */
    public static final int TAG_END = 0;
    /** Tag ID 1: signed 8-bit integer. */
    public static final int TAG_BYTE = 1;
    /** Tag ID 2: signed 16-bit big-endian integer. */
    public static final int TAG_SHORT = 2;
    /** Tag ID 3: signed 32-bit big-endian integer. */
    public static final int TAG_INT = 3;
    /** Tag ID 4: signed 64-bit big-endian integer. */
    public static final int TAG_LONG = 4;
    /** Tag ID 5: IEEE-754 32-bit big-endian float. */
    public static final int TAG_FLOAT = 5;
    /** Tag ID 6: IEEE-754 64-bit big-endian double. */
    public static final int TAG_DOUBLE = 6;
    /** Tag ID 7: length-prefixed signed byte array. */
    public static final int TAG_BYTE_ARRAY = 7;
    /** Tag ID 8: u16-length-prefixed Java Modified UTF-8 string. */
    public static final int TAG_STRING = 8;
    /** Tag ID 9: homogeneous length-prefixed list of unnamed tags. */
    public static final int TAG_LIST = 9;
    /** Tag ID 10: collection of named tags terminated by {@link #TAG_END}. */
    public static final int TAG_COMPOUND = 10;
    /** Tag ID 11: length-prefixed array of big-endian 32-bit integers. */
    public static final int TAG_INT_ARRAY = 11;
    /** Tag ID 12: length-prefixed array of big-endian 64-bit integers. */
    public static final int TAG_LONG_ARRAY = 12;

    /** Default maximum container nesting depth matching {@code component.LEGACY_NBT_MAX_DEPTH}. */
    public static final int DEFAULT_MAX_DEPTH = 32;
    /** Default maximum total NBT nodes matching {@code component.LEGACY_NBT_MAX_NODES}. */
    public static final int DEFAULT_MAX_NODES = 4096;
    /** Default maximum encoded NBT byte length ({@code 1 MiB}, matching {@code MAX_PATCH_BYTES}). */
    public static final int DEFAULT_MAX_BYTES = ComponentInternBridge.MAX_PATCH_BYTES;
    /** Maximum byte length of one Java Modified UTF-8 NBT string. */
    public static final int MAX_MUTF8_STRING_BYTES = 65_535;

    private static final int STREAM_CHUNK_BYTES = 4096;

    /** Comparator ordering valid Unicode strings by unsigned standard UTF-8 byte order. */
    public static final Comparator<String> UTF8_UNSIGNED_ORDER = new Comparator<String>() {
        @Override
        public int compare(String a, String b) {
            return compareUtf8Unsigned(a, b);
        }
    };

    private JavaNbtMutf8() {
    }

    /** Checked exception thrown when binary NBT is malformed, over budget, or violates strict MUTF-8. */
    public static final class NbtFormatException extends IOException {
        private static final long serialVersionUID = 1L;

        /** Creates an exception with {@code message}. */
        public NbtFormatException(String message) {
            super(message);
        }

        /** Creates an exception with {@code message} and {@code cause}. */
        public NbtFormatException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Base class for all 13 NBT tag types ({@code 0..12}). */
    public abstract static class Tag {
        Tag() {
        }

        /** Returns the numeric NBT tag ID in {@code 0..12}. */
        public abstract int tagId();

        /** Returns a deep copy of this tag (immutable scalars return {@code this}). */
        public abstract Tag deepCopy();
    }

    /** Singleton {@link #TAG_END} marker tag. */
    public static final class EndTag extends Tag {
        /** Shared {@code TAG_END} instance. */
        public static final EndTag INSTANCE = new EndTag();

        private EndTag() {
        }

        @Override
        public int tagId() {
            return TAG_END;
        }

        @Override
        public Tag deepCopy() {
            return this;
        }

        @Override
        public String toString() {
            return "EndTag";
        }
    }

    /** Immutable {@link #TAG_BYTE} value. */
    public static final class ByteTag extends Tag {
        private final byte value;

        private ByteTag(byte value) {
            this.value = value;
        }

        /** Returns a {@code ByteTag} wrapping {@code value}. */
        public static ByteTag of(byte value) {
            return new ByteTag(value);
        }

        /** Returns a {@code ByteTag} with {@code 1} for {@code true} and {@code 0} for {@code false}. */
        public static ByteTag of(boolean value) {
            return new ByteTag((byte) (value ? 1 : 0));
        }

        /** Returns the signed 8-bit value. */
        public byte value() {
            return value;
        }

        @Override
        public int tagId() {
            return TAG_BYTE;
        }

        @Override
        public ByteTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof ByteTag) && value == ((ByteTag) o).value;
        }

        @Override
        public int hashCode() {
            return TAG_BYTE * 31 + value;
        }

        @Override
        public String toString() {
            return value + "b";
        }
    }

    /** Immutable {@link #TAG_SHORT} value. */
    public static final class ShortTag extends Tag {
        private final short value;

        private ShortTag(short value) {
            this.value = value;
        }

        /** Returns a {@code ShortTag} wrapping {@code value}. */
        public static ShortTag of(short value) {
            return new ShortTag(value);
        }

        /** Returns the signed 16-bit value. */
        public short value() {
            return value;
        }

        @Override
        public int tagId() {
            return TAG_SHORT;
        }

        @Override
        public ShortTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof ShortTag) && value == ((ShortTag) o).value;
        }

        @Override
        public int hashCode() {
            return TAG_SHORT * 31 + value;
        }

        @Override
        public String toString() {
            return value + "s";
        }
    }

    /** Immutable {@link #TAG_INT} value. */
    public static final class IntTag extends Tag {
        private final int value;

        private IntTag(int value) {
            this.value = value;
        }

        /** Returns an {@code IntTag} wrapping {@code value}. */
        public static IntTag of(int value) {
            return new IntTag(value);
        }

        /** Returns the signed 32-bit value. */
        public int value() {
            return value;
        }

        @Override
        public int tagId() {
            return TAG_INT;
        }

        @Override
        public IntTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof IntTag) && value == ((IntTag) o).value;
        }

        @Override
        public int hashCode() {
            return TAG_INT * 31 + value;
        }

        @Override
        public String toString() {
            return Integer.toString(value);
        }
    }

    /** Immutable {@link #TAG_LONG} value. */
    public static final class LongTag extends Tag {
        private final long value;

        private LongTag(long value) {
            this.value = value;
        }

        /** Returns a {@code LongTag} wrapping {@code value}. */
        public static LongTag of(long value) {
            return new LongTag(value);
        }

        /** Returns the signed 64-bit value. */
        public long value() {
            return value;
        }

        @Override
        public int tagId() {
            return TAG_LONG;
        }

        @Override
        public LongTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof LongTag) && value == ((LongTag) o).value;
        }

        @Override
        public int hashCode() {
            return TAG_LONG * 31 + Long.hashCode(value);
        }

        @Override
        public String toString() {
            return value + "L";
        }
    }

    /** Immutable {@link #TAG_FLOAT} value preserving exact raw IEEE-754 bits. */
    public static final class FloatTag extends Tag {
        private final int rawBits;

        private FloatTag(int rawBits) {
            this.rawBits = rawBits;
        }

        /** Returns a {@code FloatTag} preserving {@link Float#floatToRawIntBits(float)}. */
        public static FloatTag of(float value) {
            return new FloatTag(Float.floatToRawIntBits(value));
        }

        /** Returns a {@code FloatTag} storing exact IEEE-754 bits. */
        public static FloatTag fromRawBits(int rawBits) {
            return new FloatTag(rawBits);
        }

        /** Returns the raw 32-bit IEEE-754 representation. */
        public int rawBits() {
            return rawBits;
        }

        /** Returns the decoded {@code float} value. */
        public float value() {
            return Float.intBitsToFloat(rawBits);
        }

        @Override
        public int tagId() {
            return TAG_FLOAT;
        }

        @Override
        public FloatTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof FloatTag) && rawBits == ((FloatTag) o).rawBits;
        }

        @Override
        public int hashCode() {
            return TAG_FLOAT * 31 + rawBits;
        }

        @Override
        public String toString() {
            return Float.intBitsToFloat(rawBits) + "f";
        }
    }

    /** Immutable {@link #TAG_DOUBLE} value preserving exact raw IEEE-754 bits. */
    public static final class DoubleTag extends Tag {
        private final long rawBits;

        private DoubleTag(long rawBits) {
            this.rawBits = rawBits;
        }

        /** Returns a {@code DoubleTag} preserving {@link Double#doubleToRawLongBits(double)}. */
        public static DoubleTag of(double value) {
            return new DoubleTag(Double.doubleToRawLongBits(value));
        }

        /** Returns a {@code DoubleTag} storing exact IEEE-754 bits. */
        public static DoubleTag fromRawBits(long rawBits) {
            return new DoubleTag(rawBits);
        }

        /** Returns the raw 64-bit IEEE-754 representation. */
        public long rawBits() {
            return rawBits;
        }

        /** Returns the decoded {@code double} value. */
        public double value() {
            return Double.longBitsToDouble(rawBits);
        }

        @Override
        public int tagId() {
            return TAG_DOUBLE;
        }

        @Override
        public DoubleTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof DoubleTag) && rawBits == ((DoubleTag) o).rawBits;
        }

        @Override
        public int hashCode() {
            return TAG_DOUBLE * 31 + Long.hashCode(rawBits);
        }

        @Override
        public String toString() {
            return Double.longBitsToDouble(rawBits) + "d";
        }
    }

    /** Immutable {@link #TAG_BYTE_ARRAY} value. */
    public static final class ByteArrayTag extends Tag {
        private static final byte[] EMPTY = new byte[0];
        private final byte[] value;

        private ByteArrayTag(byte[] owned) {
            this.value = owned;
        }

        /** Returns a {@code ByteArrayTag} copying {@code value}. */
        public static ByteArrayTag of(byte[] value) {
            if (value == null || value.length == 0) {
                return new ByteArrayTag(EMPTY);
            }
            return new ByteArrayTag(Arrays.copyOf(value, value.length));
        }

        static ByteArrayTag wrapOwned(byte[] owned) {
            return owned.length == 0 ? new ByteArrayTag(EMPTY) : new ByteArrayTag(owned);
        }

        /** Returns a defensive copy of the underlying byte array. */
        public byte[] value() {
            return value.length == 0 ? EMPTY : Arrays.copyOf(value, value.length);
        }

        byte[] raw() {
            return value;
        }

        /** Returns the array length. */
        public int length() {
            return value.length;
        }

        @Override
        public int tagId() {
            return TAG_BYTE_ARRAY;
        }

        @Override
        public ByteArrayTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof ByteArrayTag) && Arrays.equals(value, ((ByteArrayTag) o).value);
        }

        @Override
        public int hashCode() {
            return TAG_BYTE_ARRAY * 31 + Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return "ByteArrayTag[" + value.length + "]";
        }
    }

    /** Immutable {@link #TAG_STRING} value. */
    public static final class StringTag extends Tag {
        private final String value;

        private StringTag(String value) {
            this.value = Objects.requireNonNull(value, "value");
        }

        /** Returns a {@code StringTag} wrapping {@code value}. */
        public static StringTag of(String value) {
            return new StringTag(value);
        }

        /** Returns the Java string value. */
        public String value() {
            return value;
        }

        @Override
        public int tagId() {
            return TAG_STRING;
        }

        @Override
        public StringTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof StringTag) && value.equals(((StringTag) o).value);
        }

        @Override
        public int hashCode() {
            return TAG_STRING * 31 + value.hashCode();
        }

        @Override
        public String toString() {
            return "StringTag(" + value + ")";
        }
    }

    /** Homogeneous {@link #TAG_LIST} value preserving its declared element tag ID. */
    public static final class ListTag extends Tag {
        private int elementTag;
        private final List<Tag> elements;

        /** Creates an empty {@code ListTag} with declared element tag {@code elementTag} ({@code 0..12}). */
        public ListTag(int elementTag) {
            checkValidTagId(elementTag, true);
            this.elementTag = elementTag;
            this.elements = new ArrayList<Tag>();
        }

        ListTag(int elementTag, int initialCapacity) {
            this.elementTag = elementTag;
            this.elements = new ArrayList<Tag>(initialCapacity);
        }

        /** Creates an empty {@code ListTag} with declared element tag {@code elementTag}. */
        public static ListTag empty(int elementTag) {
            return new ListTag(elementTag);
        }

        /** Creates a {@code ListTag} copying {@code items} and validating homogeneity. */
        public static ListTag of(int elementTag, List<? extends Tag> items) {
            Objects.requireNonNull(items, "items");
            ListTag list = new ListTag(elementTag, items.size());
            if (items.isEmpty()) {
                checkValidTagId(elementTag, true);
                return list;
            }
            checkValidTagId(elementTag, false);
            for (int i = 0; i < items.size(); i++) {
                Tag item = Objects.requireNonNull(items.get(i), "items[" + i + "]");
                if (item.tagId() != elementTag) {
                    throw new IllegalArgumentException(
                            "List element tag mismatch: expected " + elementTag + ", got " + item.tagId());
                }
                list.elements.add(item);
            }
            return list;
        }

        /** Returns the declared element tag ID ({@code 0..12}). */
        public int elementTag() {
            return elementTag;
        }

        /** Returns the number of elements in this list. */
        public int size() {
            return elements.size();
        }

        /** Returns {@code true} when the list has zero elements. */
        public boolean isEmpty() {
            return elements.isEmpty();
        }

        /** Returns the element at {@code index}. */
        public Tag get(int index) {
            return elements.get(index);
        }

        /** Appends {@code element}, adopting its tag ID when this list is empty with {@link #TAG_END}. */
        public ListTag add(Tag element) {
            Objects.requireNonNull(element, "element");
            int tid = element.tagId();
            if (tid == TAG_END) {
                throw new IllegalArgumentException("Cannot add TAG_END to ListTag");
            }
            if (elements.isEmpty() && elementTag == TAG_END) {
                elementTag = tid;
            } else if (tid != elementTag) {
                throw new IllegalArgumentException(
                        "List element tag mismatch: expected " + elementTag + ", got " + tid);
            }
            elements.add(element);
            return this;
        }

        void addUnchecked(Tag element) {
            elements.add(element);
        }

        /** Returns an unmodifiable view of the elements. */
        public List<Tag> elements() {
            return Collections.unmodifiableList(elements);
        }

        @Override
        public int tagId() {
            return TAG_LIST;
        }

        @Override
        public ListTag deepCopy() {
            return (ListTag) deepCopyIterative(this);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ListTag)) {
                return false;
            }
            ListTag other = (ListTag) o;
            return elementTag == other.elementTag && elements.equals(other.elements);
        }

        @Override
        public int hashCode() {
            return (TAG_LIST * 31 + elementTag) * 31 + elements.hashCode();
        }

        @Override
        public String toString() {
            return "ListTag(elem=" + elementTag + ", size=" + elements.size() + ")";
        }
    }

    /** Insertion-ordered {@link #TAG_COMPOUND} mapping string keys to non-end tags. */
    public static final class CompoundTag extends Tag {
        private final LinkedHashMap<String, Tag> entries = new LinkedHashMap<String, Tag>();

        /** Creates an empty {@code CompoundTag}. */
        public CompoundTag() {
        }

        /** Inserts or replaces {@code key} with {@code value}. */
        public CompoundTag put(String key, Tag value) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(value, "value");
            if (value.tagId() == TAG_END) {
                throw new IllegalArgumentException("Cannot store TAG_END in CompoundTag for key: " + key);
            }
            entries.put(key, value);
            return this;
        }

        /** Inserts or replaces {@code key} with a {@link ByteTag}. */
        public CompoundTag putByte(String key, byte value) {
            return put(key, ByteTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link ShortTag}. */
        public CompoundTag putShort(String key, short value) {
            return put(key, ShortTag.of(value));
        }

        /** Inserts or replaces {@code key} with an {@link IntTag}. */
        public CompoundTag putInt(String key, int value) {
            return put(key, IntTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link LongTag}. */
        public CompoundTag putLong(String key, long value) {
            return put(key, LongTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link FloatTag}. */
        public CompoundTag putFloat(String key, float value) {
            return put(key, FloatTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link DoubleTag}. */
        public CompoundTag putDouble(String key, double value) {
            return put(key, DoubleTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link ByteArrayTag}. */
        public CompoundTag putByteArray(String key, byte[] value) {
            return put(key, ByteArrayTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link StringTag}. */
        public CompoundTag putString(String key, String value) {
            return put(key, StringTag.of(value));
        }

        /** Inserts or replaces {@code key} with an {@link IntArrayTag}. */
        public CompoundTag putIntArray(String key, int[] value) {
            return put(key, IntArrayTag.of(value));
        }

        /** Inserts or replaces {@code key} with a {@link LongArrayTag}. */
        public CompoundTag putLongArray(String key, long[] value) {
            return put(key, LongArrayTag.of(value));
        }

        /** Returns the tag bound to {@code key}, or {@code null} if absent. */
        public Tag get(String key) {
            return entries.get(key);
        }

        /** Returns {@code true} when {@code key} is present. */
        public boolean containsKey(String key) {
            return entries.containsKey(key);
        }

        /** Removes and returns the tag bound to {@code key}, or {@code null} if absent. */
        public Tag remove(String key) {
            return entries.remove(key);
        }

        /** Returns the number of entries in this compound. */
        public int size() {
            return entries.size();
        }

        /** Returns {@code true} when this compound contains zero entries. */
        public boolean isEmpty() {
            return entries.isEmpty();
        }

        /** Returns an unmodifiable view of the entry map in insertion order. */
        public Map<String, Tag> entries() {
            return Collections.unmodifiableMap(entries);
        }

        /** Returns the keys sorted by unsigned standard UTF-8 byte order. */
        public List<String> sortedKeys() {
            List<String> keys = new ArrayList<String>(entries.keySet());
            Collections.sort(keys, UTF8_UNSIGNED_ORDER);
            return keys;
        }

        @Override
        public int tagId() {
            return TAG_COMPOUND;
        }

        @Override
        public CompoundTag deepCopy() {
            return (CompoundTag) deepCopyIterative(this);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CompoundTag)) {
                return false;
            }
            return entries.equals(((CompoundTag) o).entries);
        }

        @Override
        public int hashCode() {
            return TAG_COMPOUND * 31 + entries.hashCode();
        }

        @Override
        public String toString() {
            return "CompoundTag(size=" + entries.size() + ")";
        }
    }

    /** Immutable {@link #TAG_INT_ARRAY} value. */
    public static final class IntArrayTag extends Tag {
        private static final int[] EMPTY = new int[0];
        private final int[] value;

        private IntArrayTag(int[] owned) {
            this.value = owned;
        }

        /** Returns an {@code IntArrayTag} copying {@code value}. */
        public static IntArrayTag of(int[] value) {
            if (value == null || value.length == 0) {
                return new IntArrayTag(EMPTY);
            }
            return new IntArrayTag(Arrays.copyOf(value, value.length));
        }

        static IntArrayTag wrapOwned(int[] owned) {
            return owned.length == 0 ? new IntArrayTag(EMPTY) : new IntArrayTag(owned);
        }

        /** Returns a defensive copy of the underlying int array. */
        public int[] value() {
            return value.length == 0 ? EMPTY : Arrays.copyOf(value, value.length);
        }

        int[] raw() {
            return value;
        }

        /** Returns the array length. */
        public int length() {
            return value.length;
        }

        @Override
        public int tagId() {
            return TAG_INT_ARRAY;
        }

        @Override
        public IntArrayTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof IntArrayTag) && Arrays.equals(value, ((IntArrayTag) o).value);
        }

        @Override
        public int hashCode() {
            return TAG_INT_ARRAY * 31 + Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return "IntArrayTag[" + value.length + "]";
        }
    }

    /** Immutable {@link #TAG_LONG_ARRAY} value. */
    public static final class LongArrayTag extends Tag {
        private static final long[] EMPTY = new long[0];
        private final long[] value;

        private LongArrayTag(long[] owned) {
            this.value = owned;
        }

        /** Returns a {@code LongArrayTag} copying {@code value}. */
        public static LongArrayTag of(long[] value) {
            if (value == null || value.length == 0) {
                return new LongArrayTag(EMPTY);
            }
            return new LongArrayTag(Arrays.copyOf(value, value.length));
        }

        static LongArrayTag wrapOwned(long[] owned) {
            return owned.length == 0 ? new LongArrayTag(EMPTY) : new LongArrayTag(owned);
        }

        /** Returns a defensive copy of the underlying long array. */
        public long[] value() {
            return value.length == 0 ? EMPTY : Arrays.copyOf(value, value.length);
        }

        long[] raw() {
            return value;
        }

        /** Returns the array length. */
        public int length() {
            return value.length;
        }

        @Override
        public int tagId() {
            return TAG_LONG_ARRAY;
        }

        @Override
        public LongArrayTag deepCopy() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof LongArrayTag) && Arrays.equals(value, ((LongArrayTag) o).value);
        }

        @Override
        public int hashCode() {
            return TAG_LONG_ARRAY * 31 + Arrays.hashCode(value);
        }

        @Override
        public String toString() {
            return "LongArrayTag[" + value.length + "]";
        }
    }

    /** Named root {@link CompoundTag} pair returned by named-root readers. */
    public static final class NamedCompound {
        private final String name;
        private final CompoundTag tag;

        /** Creates a named compound pair. */
        public NamedCompound(String name, CompoundTag tag) {
            this.name = Objects.requireNonNull(name, "name");
            this.tag = Objects.requireNonNull(tag, "tag");
        }

        /** Returns the root compound name (usually {@code ""}). */
        public String name() {
            return name;
        }

        /** Returns the root compound tag. */
        public CompoundTag tag() {
            return tag;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof NamedCompound)) {
                return false;
            }
            NamedCompound other = (NamedCompound) o;
            return name.equals(other.name) && tag.equals(other.tag);
        }

        @Override
        public int hashCode() {
            return 31 * name.hashCode() + tag.hashCode();
        }
    }

    // -----------------------------------------------------------------------
    // Public reading API
    // -----------------------------------------------------------------------

    /**
     * Decodes a standard named-root big-endian NBT {@link CompoundTag} using the
     * default depth cap (32), node cap (4096), and byte cap (1 MiB).
     */
    public static CompoundTag readNamedCompound(byte[] raw) throws NbtFormatException {
        if (raw == null) {
            throw new NbtFormatException("Null NBT buffer");
        }
        return readNamedCompoundEntry(raw, 0, raw.length, DEFAULT_MAX_DEPTH, DEFAULT_MAX_NODES, DEFAULT_MAX_BYTES)
                .tag();
    }

    /** Decodes a named-root NBT {@link CompoundTag} from {@code raw[off..off+len)}. */
    public static CompoundTag readNamedCompound(
            byte[] raw, int off, int len, int maxDepth, int maxNodes) throws NbtFormatException {
        return readNamedCompoundEntry(raw, off, len, maxDepth, maxNodes, DEFAULT_MAX_BYTES).tag();
    }

    /** Decodes a named-root NBT compound (preserving its root name) from {@code raw[off..off+len)}. */
    public static NamedCompound readNamedCompoundEntry(
            byte[] raw, int off, int len, int maxDepth, int maxNodes, int maxBytes) throws NbtFormatException {
        validateSliceAndLimits(raw, off, len, maxDepth, maxNodes, maxBytes);
        SliceReader reader = new SliceReader(raw, off, len);
        NamedCompound result = readCompoundInternal(reader, true, maxDepth, maxNodes);
        if (reader.available() != 0) {
            throw new NbtFormatException("Trailing bytes after NBT root compound: " + reader.available());
        }
        return result;
    }

    /**
     * Decodes a named-root NBT compound from {@code in} with explicit depth, node,
     * and total byte budgets. Does not close {@code in}.
     */
    public static NamedCompound readNamedCompound(
            DataInputStream in, int maxDepth, int maxNodes, int maxBytes) throws IOException {
        Objects.requireNonNull(in, "in");
        validateLimits(maxDepth, maxNodes, maxBytes);
        StreamReader reader = new StreamReader(in, maxBytes);
        return readCompoundInternal(reader, true, maxDepth, maxNodes);
    }

    /** Decodes a named-root NBT compound from {@code in} using default caps (32 / 4096 / 1 MiB). */
    public static NamedCompound readNamedCompound(DataInputStream in) throws IOException {
        return readNamedCompound(in, DEFAULT_MAX_DEPTH, DEFAULT_MAX_NODES, DEFAULT_MAX_BYTES);
    }

    /** Decodes a rootless ({@code 1.20.2+} network) NBT {@link CompoundTag} using default caps. */
    public static CompoundTag readRootlessCompound(byte[] raw) throws NbtFormatException {
        if (raw == null) {
            throw new NbtFormatException("Null NBT buffer");
        }
        return readRootlessCompound(raw, 0, raw.length, DEFAULT_MAX_DEPTH, DEFAULT_MAX_NODES);
    }

    /** Decodes a rootless NBT {@link CompoundTag} from {@code raw[off..off+len)}. */
    public static CompoundTag readRootlessCompound(
            byte[] raw, int off, int len, int maxDepth, int maxNodes) throws NbtFormatException {
        validateSliceAndLimits(raw, off, len, maxDepth, maxNodes, DEFAULT_MAX_BYTES);
        SliceReader reader = new SliceReader(raw, off, len);
        NamedCompound result = readCompoundInternal(reader, false, maxDepth, maxNodes);
        if (reader.available() != 0) {
            throw new NbtFormatException("Trailing bytes after rootless NBT compound: " + reader.available());
        }
        return result.tag();
    }

    /**
     * Decodes a single unnamed tag framed as {@code [tagId (1 byte)][payload]} supporting
     * all 13 NBT tag types {@code 0..12}, rejecting trailing bytes.
     */
    public static Tag readTagged(byte[] raw, int off, int len, int maxDepth, int maxNodes) throws NbtFormatException {
        validateSliceAndLimits(raw, off, len, maxDepth, maxNodes, DEFAULT_MAX_BYTES);
        SliceReader reader = new SliceReader(raw, off, len);
        int tagId = readUnsignedByteChecked(reader, "root tag id");
        if (tagId > TAG_LONG_ARRAY) {
            throw new NbtFormatException("Unknown NBT tag id: " + tagId);
        }
        if (maxNodes <= 0) {
            throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
        }
        Tag tag;
        if (tagId == TAG_END) {
            tag = EndTag.INSTANCE;
        } else {
            tag = readRootPayload(reader, tagId, maxDepth, maxNodes);
        }
        if (reader.available() != 0) {
            throw new NbtFormatException("Trailing bytes after tagged NBT value: " + reader.available());
        }
        return tag;
    }

    /** Decodes a single unnamed tag framed as {@code [tagId][payload]} from {@code in} using explicit caps. */
    public static Tag readTagged(
            DataInputStream in, int maxDepth, int maxNodes, int maxBytes) throws IOException {
        Objects.requireNonNull(in, "in");
        validateLimits(maxDepth, maxNodes, maxBytes);
        StreamReader reader = new StreamReader(in, maxBytes);
        int tagId = readUnsignedByteChecked(reader, "root tag id");
        if (tagId > TAG_LONG_ARRAY) {
            throw new NbtFormatException("Unknown NBT tag id: " + tagId);
        }
        if (maxNodes <= 0) {
            throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
        }
        if (tagId == TAG_END) {
            return EndTag.INSTANCE;
        }
        return readRootPayload(reader, tagId, maxDepth, maxNodes);
    }

    // -----------------------------------------------------------------------
    // Public writing API
    // -----------------------------------------------------------------------

    /** Encodes {@code root} as a named-root NBT compound with empty root name, preserving insertion order. */
    public static byte[] writeNamedCompound(CompoundTag root) throws NbtFormatException {
        return writeNamedCompound("", root, false);
    }

    /** Encodes {@code root} as a named-root NBT compound with empty root name and UTF-8-sorted keys. */
    public static byte[] writeNamedCompoundCanonical(CompoundTag root) throws NbtFormatException {
        return writeNamedCompound("", root, true);
    }

    /** Encodes {@code root} as a named-root NBT compound with {@code rootName}. */
    public static byte[] writeNamedCompound(
            String rootName, CompoundTag root, boolean sortKeys) throws NbtFormatException {
        Objects.requireNonNull(rootName, "rootName");
        Objects.requireNonNull(root, "root");
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        DataOutputStream dos = new DataOutputStream(baos);
        try {
            writeNamedCompound(dos, rootName, root, sortKeys);
            dos.flush();
        } catch (NbtFormatException e) {
            throw e;
        } catch (IOException e) {
            throw new NbtFormatException("Failed to encode NBT compound: " + e.getMessage(), e);
        }
        return baos.toByteArray();
    }

    /** Writes {@code root} as a named-root NBT compound to {@code out}. Does not close {@code out}. */
    public static void writeNamedCompound(
            DataOutputStream out, String rootName, CompoundTag root, boolean sortKeys) throws IOException {
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(rootName, "rootName");
        Objects.requireNonNull(root, "root");
        out.writeByte(TAG_COMPOUND);
        writeMutf8(out, rootName);
        writePayloadIterative(out, root, sortKeys);
    }

    /** Encodes {@code root} as a rootless ({@code 1.20.2+} network) NBT compound. */
    public static byte[] writeRootlessCompound(CompoundTag root, boolean sortKeys) throws NbtFormatException {
        Objects.requireNonNull(root, "root");
        ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
        DataOutputStream dos = new DataOutputStream(baos);
        try {
            outWriteRootless(dos, root, sortKeys);
            dos.flush();
        } catch (NbtFormatException e) {
            throw e;
        } catch (IOException e) {
            throw new NbtFormatException("Failed to encode rootless NBT compound: " + e.getMessage(), e);
        }
        return baos.toByteArray();
    }

    private static void outWriteRootless(DataOutputStream out, CompoundTag root, boolean sortKeys)
            throws IOException {
        out.writeByte(TAG_COMPOUND);
        writePayloadIterative(out, root, sortKeys);
    }

    /** Encodes a single unnamed tag as {@code [tagId (1 byte)][payload]} supporting all 13 tag types. */
    public static byte[] writeTagged(Tag tag, boolean sortKeys) throws NbtFormatException {
        Objects.requireNonNull(tag, "tag");
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32);
        DataOutputStream dos = new DataOutputStream(baos);
        try {
            writeTagged(dos, tag, sortKeys);
            dos.flush();
        } catch (NbtFormatException e) {
            throw e;
        } catch (IOException e) {
            throw new NbtFormatException("Failed to encode tagged NBT value: " + e.getMessage(), e);
        }
        return baos.toByteArray();
    }

    /** Writes a single unnamed tag as {@code [tagId (1 byte)][payload]} to {@code out}. */
    public static void writeTagged(DataOutputStream out, Tag tag, boolean sortKeys) throws IOException {
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(tag, "tag");
        out.writeByte(tag.tagId());
        if (tag.tagId() != TAG_END) {
            writePayloadIterative(out, tag, sortKeys);
        }
    }

    // -----------------------------------------------------------------------
    // Java Modified UTF-8 & ordering helpers
    // -----------------------------------------------------------------------

    /**
     * Validates strict Java Modified UTF-8 matching {@code prim.mutf8_decoded_len}:
     * accepts ASCII {@code 0x01..0x7F}, {@code 0xC0 0x80} for {@code U+0000},
     * non-overlong 2-byte and 3-byte BMP sequences, and paired 6-byte CESU-8 surrogates.
     * Rejects raw {@code 0x00}, other overlong sequences, lone or reversed surrogates,
     * 4-byte UTF-8 sequences ({@code 0xF0..0xFF}), stray continuations, and truncation.
     */
    public static boolean isValidMutf8(byte[] data, int off, int len) {
        if (data == null || !ComponentInternBridge.rangeValid(data, off, len)) {
            return false;
        }
        int i = off;
        int end = off + len;
        while (i < end) {
            int b0 = data[i] & 0xFF;
            if (b0 == 0x00) {
                return false;
            } else if (b0 < 0x80) {
                i++;
            } else if (b0 == 0xC0) {
                if (end - i < 2 || (data[i + 1] & 0xFF) != 0x80) {
                    return false;
                }
                i += 2;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (end - i < 2 || (data[i + 1] & 0xC0) != 0x80) {
                    return false;
                }
                i += 2;
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (end - i < 3) {
                    return false;
                }
                int b1 = data[i + 1] & 0xFF;
                int b2 = data[i + 2] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xE0 && b1 < 0xA0) {
                    return false;
                }
                if (b0 == 0xED && b1 >= 0xA0) {
                    if (b1 > 0xAF || end - i < 6) {
                        return false;
                    }
                    int b3 = data[i + 3] & 0xFF;
                    int b4 = data[i + 4] & 0xFF;
                    int b5 = data[i + 5] & 0xFF;
                    if (b3 != 0xED || b4 < 0xB0 || b4 > 0xBF || (b5 & 0xC0) != 0x80) {
                        return false;
                    }
                    i += 6;
                } else {
                    i += 3;
                }
            } else {
                return false;
            }
        }
        return true;
    }

    /** Encodes {@code text} as unframed Java Modified UTF-8 bytes via {@link DataOutputStream#writeUTF(String)}. */
    public static byte[] encodeMutf8(String text) throws NbtFormatException {
        Objects.requireNonNull(text, "text");
        if (ComponentInternBridge.hasLoneSurrogate(text)) {
            throw new NbtFormatException("Lone UTF-16 surrogate in NBT string");
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(text.length() + 8);
        DataOutputStream dos = new DataOutputStream(baos);
        try {
            dos.writeUTF(text);
            dos.flush();
        } catch (IOException e) {
            throw new NbtFormatException("Failed to encode MUTF-8 string: " + e.getMessage(), e);
        }
        byte[] framed = baos.toByteArray();
        return Arrays.copyOfRange(framed, 2, framed.length);
    }

    /** Decodes unframed strict Java Modified UTF-8 bytes via {@link DataInputStream#readUTF()}. */
    public static String decodeMutf8(byte[] data, int off, int len) throws NbtFormatException {
        if (data == null || !ComponentInternBridge.rangeValid(data, off, len)) {
            throw new NbtFormatException("Invalid MUTF-8 slice bounds");
        }
        if (len > MAX_MUTF8_STRING_BYTES) {
            throw new NbtFormatException("MUTF-8 string exceeds 65535 bytes: " + len);
        }
        if (!isValidMutf8(data, off, len)) {
            throw new NbtFormatException("Invalid Java Modified UTF-8 byte sequence");
        }
        if (len == 0) {
            return "";
        }
        byte[] framed = new byte[2 + len];
        framed[0] = (byte) (len >>> 8);
        framed[1] = (byte) len;
        System.arraycopy(data, off, framed, 2, len);
        try {
            return new DataInputStream(new ByteArrayInputStream(framed)).readUTF();
        } catch (IOException e) {
            throw new NbtFormatException("Failed to decode MUTF-8 string: " + e.getMessage(), e);
        }
    }

    /**
     * Compares two valid Unicode strings in unsigned standard UTF-8 byte order
     * (identical to Unicode scalar value order, matching Blood's {@code cmp_nbt_child}).
     */
    public static int compareUtf8Unsigned(String a, String b) {
        int la = a.length();
        int lb = b.length();
        int ia = 0;
        int ib = 0;
        while (ia < la && ib < lb) {
            int cpa = a.codePointAt(ia);
            int cpb = b.codePointAt(ib);
            if (cpa != cpb) {
                return cpa < cpb ? -1 : 1;
            }
            ia += Character.charCount(cpa);
            ib += Character.charCount(cpb);
        }
        return Integer.compare(la - ia, lb - ib);
    }

    // -----------------------------------------------------------------------
    // Internal reader abstraction (zero-copy validation for byte[] slices)
    // -----------------------------------------------------------------------

    private interface NbtReader {
        long remainingBudget();

        DataInputStream data();

        void consumeBudget(long bytes) throws NbtFormatException;

        String readUtf() throws NbtFormatException;

        byte[] readByteArray(int count) throws NbtFormatException;

        int[] readIntArray(int count) throws NbtFormatException;

        long[] readLongArray(int count) throws NbtFormatException;
    }

    private static final class SliceReader implements NbtReader {
        private final byte[] buf;
        private final int end;
        private final ByteArrayInputStream bais;
        private final DataInputStream dis;

        SliceReader(byte[] buf, int off, int len) {
            this.buf = buf;
            this.end = off + len;
            this.bais = new ByteArrayInputStream(buf, off, len);
            this.dis = new DataInputStream(bais);
        }

        int available() {
            return bais.available();
        }

        @Override
        public long remainingBudget() {
            return bais.available();
        }

        @Override
        public DataInputStream data() {
            return dis;
        }

        @Override
        public void consumeBudget(long bytes) throws NbtFormatException {
            if (bytes < 0L || bais.available() < bytes) {
                throw new NbtFormatException("Truncated NBT payload");
            }
        }

        @Override
        public String readUtf() throws NbtFormatException {
            int avail = bais.available();
            if (avail < 2) {
                throw new NbtFormatException("Truncated NBT string length");
            }
            int pos = end - avail;
            int utflen = ((buf[pos] & 0xFF) << 8) | (buf[pos + 1] & 0xFF);
            if (avail - 2 < utflen) {
                throw new NbtFormatException("Truncated NBT string payload (need " + utflen + " bytes)");
            }
            if (!isValidMutf8(buf, pos + 2, utflen)) {
                throw new NbtFormatException("Invalid Java Modified UTF-8 in NBT string");
            }
            try {
                return dis.readUTF();
            } catch (IOException e) {
                throw new NbtFormatException("Invalid MUTF-8 string: " + e.getMessage(), e);
            }
        }

        @Override
        public byte[] readByteArray(int count) throws NbtFormatException {
            if (count < 0 || count > bais.available()) {
                throw new NbtFormatException("Invalid or truncated TAG_BYTE_ARRAY length: " + count);
            }
            byte[] out = new byte[count];
            readFullyChecked(dis, out, 0, count);
            return out;
        }

        @Override
        public int[] readIntArray(int count) throws NbtFormatException {
            if (count < 0 || count > bais.available() / 4) {
                throw new NbtFormatException("Invalid or truncated TAG_INT_ARRAY length: " + count);
            }
            int[] out = new int[count];
            try {
                for (int i = 0; i < count; i++) {
                    out[i] = dis.readInt();
                }
            } catch (IOException e) {
                throw new NbtFormatException("Truncated TAG_INT_ARRAY", e);
            }
            return out;
        }

        @Override
        public long[] readLongArray(int count) throws NbtFormatException {
            if (count < 0 || count > bais.available() / 8) {
                throw new NbtFormatException("Invalid or truncated TAG_LONG_ARRAY length: " + count);
            }
            long[] out = new long[count];
            try {
                for (int i = 0; i < count; i++) {
                    out[i] = dis.readLong();
                }
            } catch (IOException e) {
                throw new NbtFormatException("Truncated TAG_LONG_ARRAY", e);
            }
            return out;
        }
    }

    private static final class BoundedInputStream extends InputStream {
        private final InputStream delegate;
        private long remaining;

        BoundedInputStream(InputStream delegate, long maxBytes) {
            this.delegate = delegate;
            this.remaining = maxBytes;
        }

        long remaining() {
            return remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0L) {
                throw new NbtFormatException("NBT stream exceeds maximum byte budget");
            }
            int b = delegate.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (remaining <= 0L) {
                throw new NbtFormatException("NBT stream exceeds maximum byte budget");
            }
            int toRead = (int) Math.min(len, remaining);
            int n = delegate.read(b, off, toRead);
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }
    }

    private static final class StreamReader implements NbtReader {
        private final BoundedInputStream bounded;
        private final DataInputStream dis;

        StreamReader(DataInputStream in, int maxBytes) {
            this.bounded = new BoundedInputStream(in, maxBytes);
            this.dis = new DataInputStream(bounded);
        }

        @Override
        public long remainingBudget() {
            return bounded.remaining();
        }

        @Override
        public DataInputStream data() {
            return dis;
        }

        @Override
        public void consumeBudget(long bytes) throws NbtFormatException {
            if (bytes < 0L || bounded.remaining() < bytes) {
                throw new NbtFormatException("NBT stream exceeds maximum byte budget");
            }
        }

        @Override
        public String readUtf() throws NbtFormatException {
            if (bounded.remaining() < 2L) {
                throw new NbtFormatException("NBT stream exceeds maximum byte budget");
            }
            int utflen;
            try {
                utflen = dis.readUnsignedShort();
            } catch (EOFException e) {
                throw new NbtFormatException("Truncated NBT string length", e);
            } catch (IOException e) {
                throw wrapIo("Failed to read NBT string length", e);
            }
            if (utflen > bounded.remaining()) {
                throw new NbtFormatException("NBT string exceeds maximum byte budget: " + utflen);
            }
            if (utflen == 0) {
                return "";
            }
            byte[] framed = new byte[2 + utflen];
            framed[0] = (byte) (utflen >>> 8);
            framed[1] = (byte) utflen;
            readFullyChecked(dis, framed, 2, utflen);
            if (!isValidMutf8(framed, 2, utflen)) {
                throw new NbtFormatException("Invalid Java Modified UTF-8 in NBT string");
            }
            try {
                return new DataInputStream(new ByteArrayInputStream(framed)).readUTF();
            } catch (IOException e) {
                throw new NbtFormatException("Invalid MUTF-8 string: " + e.getMessage(), e);
            }
        }

        @Override
        public byte[] readByteArray(int count) throws NbtFormatException {
            if (count < 0 || count > bounded.remaining()) {
                throw new NbtFormatException("Invalid or oversized TAG_BYTE_ARRAY length: " + count);
            }
            if (count == 0) {
                return new byte[0];
            }
            return readChunkedBytes(count);
        }

        @Override
        public int[] readIntArray(int count) throws NbtFormatException {
            if (count < 0 || count > bounded.remaining() / 4L) {
                throw new NbtFormatException("Invalid or oversized TAG_INT_ARRAY length: " + count);
            }
            if (count == 0) {
                return new int[0];
            }
            byte[] raw = readChunkedBytes(count * 4);
            int[] out = new int[count];
            for (int i = 0; i < count; i++) {
                int p = i * 4;
                out[i] = ((raw[p] & 0xFF) << 24)
                        | ((raw[p + 1] & 0xFF) << 16)
                        | ((raw[p + 2] & 0xFF) << 8)
                        | (raw[p + 3] & 0xFF);
            }
            return out;
        }

        @Override
        public long[] readLongArray(int count) throws NbtFormatException {
            if (count < 0 || count > bounded.remaining() / 8L) {
                throw new NbtFormatException("Invalid or oversized TAG_LONG_ARRAY length: " + count);
            }
            if (count == 0) {
                return new long[0];
            }
            byte[] raw = readChunkedBytes(count * 8);
            long[] out = new long[count];
            for (int i = 0; i < count; i++) {
                int p = i * 8;
                long hi = ((raw[p] & 0xFFL) << 24)
                        | ((raw[p + 1] & 0xFFL) << 16)
                        | ((raw[p + 2] & 0xFFL) << 8)
                        | (raw[p + 3] & 0xFFL);
                long lo = ((raw[p + 4] & 0xFFL) << 24)
                        | ((raw[p + 5] & 0xFFL) << 16)
                        | ((raw[p + 6] & 0xFFL) << 8)
                        | (raw[p + 7] & 0xFFL);
                out[i] = (hi << 32) | lo;
            }
            return out;
        }

        private byte[] readChunkedBytes(int total) throws NbtFormatException {
            int initCap = Math.min(total, STREAM_CHUNK_BYTES);
            ByteArrayOutputStream baos = new ByteArrayOutputStream(initCap);
            byte[] chunk = new byte[initCap];
            int left = total;
            while (left > 0) {
                int take = Math.min(left, chunk.length);
                readFullyChecked(dis, chunk, 0, take);
                baos.write(chunk, 0, take);
                left -= take;
            }
            return baos.toByteArray();
        }
    }

    // -----------------------------------------------------------------------
    // Iterative decoding engine
    // -----------------------------------------------------------------------

    private static final class DecodeFrame {
        final CompoundTag compound;
        final ListTag list;
        final int elemTag;
        int remaining;

        private DecodeFrame(CompoundTag compound, ListTag list, int elemTag, int remaining) {
            this.compound = compound;
            this.list = list;
            this.elemTag = elemTag;
            this.remaining = remaining;
        }

        static DecodeFrame compound(CompoundTag c) {
            return new DecodeFrame(c, null, TAG_END, 0);
        }

        static DecodeFrame list(ListTag l, int elemTag, int remaining) {
            return new DecodeFrame(null, l, elemTag, remaining);
        }

        boolean isList() {
            return list != null;
        }
    }

    private static NamedCompound readCompoundInternal(
            NbtReader reader, boolean namedRoot, int maxDepth, int maxNodes) throws NbtFormatException {
        int rootTag = readUnsignedByteChecked(reader, "root tag id");
        if (rootTag > TAG_LONG_ARRAY) {
            throw new NbtFormatException("Unknown NBT root tag id: " + rootTag);
        }
        if (rootTag != TAG_COMPOUND) {
            throw new NbtFormatException("Expected root TAG_COMPOUND (10), got " + rootTag);
        }
        String rootName = namedRoot ? reader.readUtf() : "";
        if (maxDepth <= 0) {
            throw new NbtFormatException("NBT max depth exceeded: " + maxDepth);
        }
        if (maxNodes <= 0) {
            throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
        }
        CompoundTag root = new CompoundTag();
        Deque<DecodeFrame> stack = new ArrayDeque<DecodeFrame>();
        stack.push(DecodeFrame.compound(root));
        drainDecodeStack(reader, stack, 1, maxDepth, maxNodes);
        return new NamedCompound(rootName, root);
    }

    private static Tag readRootPayload(
            NbtReader reader, int tagId, int maxDepth, int maxNodes) throws NbtFormatException {
        if (tagId == TAG_COMPOUND) {
            if (maxDepth <= 0) {
                throw new NbtFormatException("NBT max depth exceeded: " + maxDepth);
            }
            CompoundTag root = new CompoundTag();
            Deque<DecodeFrame> stack = new ArrayDeque<DecodeFrame>();
            stack.push(DecodeFrame.compound(root));
            drainDecodeStack(reader, stack, 1, maxDepth, maxNodes);
            return root;
        }
        if (tagId == TAG_LIST) {
            if (maxDepth <= 0) {
                throw new NbtFormatException("NBT max depth exceeded: " + maxDepth);
            }
            int etag = readUnsignedByteChecked(reader, "list element tag");
            int count = readIntChecked(reader, "list length");
            if (etag > TAG_LONG_ARRAY) {
                throw new NbtFormatException("Unknown NBT list element tag: " + etag);
            }
            if (count < 0) {
                throw new NbtFormatException("Negative NBT list length: " + count);
            }
            if (count > 0 && etag == TAG_END) {
                throw new NbtFormatException("Non-empty TAG_LIST of TAG_END");
            }
            int nodesLeft = maxNodes - 1;
            if (count > nodesLeft) {
                throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
            }
            if (count > 0 && count > reader.remainingBudget() / tagMinBytes(etag)) {
                throw new NbtFormatException("Truncated or oversized NBT list (count=" + count + ")");
            }
            ListTag list = new ListTag(etag, Math.min(count, 64));
            if (count > 0) {
                Deque<DecodeFrame> stack = new ArrayDeque<DecodeFrame>();
                stack.push(DecodeFrame.list(list, etag, count));
                drainDecodeStack(reader, stack, 1, maxDepth, maxNodes);
            }
            return list;
        }
        return readScalarOrArray(reader, tagId);
    }

    private static void drainDecodeStack(
            NbtReader reader, Deque<DecodeFrame> stack, int initialNodes, int maxDepth, int maxNodes)
            throws NbtFormatException {
        int nodes = initialNodes;
        while (!stack.isEmpty()) {
            DecodeFrame top = stack.peek();
            int tag;
            String name = null;
            if (top.isList()) {
                if (top.remaining == 0) {
                    stack.pop();
                    continue;
                }
                tag = top.elemTag;
                top.remaining--;
            } else {
                tag = readUnsignedByteChecked(reader, "compound entry tag");
                if (tag == TAG_END) {
                    stack.pop();
                    continue;
                }
                if (tag > TAG_LONG_ARRAY) {
                    throw new NbtFormatException("Unknown NBT tag id: " + tag);
                }
                name = reader.readUtf();
            }

            if (nodes >= maxNodes) {
                throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
            }

            Tag child;
            if (tag == TAG_LIST) {
                int etag = readUnsignedByteChecked(reader, "list element tag");
                int count = readIntChecked(reader, "list length");
                if (etag > TAG_LONG_ARRAY) {
                    throw new NbtFormatException("Unknown NBT list element tag: " + etag);
                }
                if (count < 0) {
                    throw new NbtFormatException("Negative NBT list length: " + count);
                }
                if (count > 0 && etag == TAG_END) {
                    throw new NbtFormatException("Non-empty TAG_LIST of TAG_END");
                }
                if (stack.size() >= maxDepth) {
                    throw new NbtFormatException("NBT max depth exceeded: " + maxDepth);
                }
                int nodesLeft = maxNodes - nodes - 1;
                if (count > nodesLeft) {
                    throw new NbtFormatException("NBT max nodes exceeded: " + maxNodes);
                }
                if (count > 0 && count > reader.remainingBudget() / tagMinBytes(etag)) {
                    throw new NbtFormatException("Truncated or oversized NBT list (count=" + count + ")");
                }
                ListTag list = new ListTag(etag, Math.min(count, 64));
                nodes++;
                attachChild(top, name, list);
                if (count > 0) {
                    stack.push(DecodeFrame.list(list, etag, count));
                }
                continue;
            }
            if (tag == TAG_COMPOUND) {
                if (stack.size() >= maxDepth) {
                    throw new NbtFormatException("NBT max depth exceeded: " + maxDepth);
                }
                CompoundTag compound = new CompoundTag();
                nodes++;
                attachChild(top, name, compound);
                stack.push(DecodeFrame.compound(compound));
                continue;
            }

            child = readScalarOrArray(reader, tag);
            nodes++;
            attachChild(top, name, child);
        }
    }

    private static void attachChild(DecodeFrame parent, String name, Tag child) {
        if (parent.isList()) {
            parent.list.addUnchecked(child);
        } else {
            parent.compound.entries.put(name, child);
        }
    }

    private static Tag readScalarOrArray(NbtReader reader, int tag) throws NbtFormatException {
        DataInputStream dis = reader.data();
        try {
            switch (tag) {
                case TAG_BYTE:
                    reader.consumeBudget(1L);
                    return ByteTag.of(dis.readByte());
                case TAG_SHORT:
                    reader.consumeBudget(2L);
                    return ShortTag.of(dis.readShort());
                case TAG_INT:
                    reader.consumeBudget(4L);
                    return IntTag.of(dis.readInt());
                case TAG_LONG:
                    reader.consumeBudget(8L);
                    return LongTag.of(dis.readLong());
                case TAG_FLOAT:
                    reader.consumeBudget(4L);
                    return FloatTag.fromRawBits(dis.readInt());
                case TAG_DOUBLE:
                    reader.consumeBudget(8L);
                    return DoubleTag.fromRawBits(dis.readLong());
                case TAG_BYTE_ARRAY: {
                    int len = readIntChecked(reader, "TAG_BYTE_ARRAY length");
                    return ByteArrayTag.wrapOwned(reader.readByteArray(len));
                }
                case TAG_STRING:
                    return StringTag.of(reader.readUtf());
                case TAG_INT_ARRAY: {
                    int len = readIntChecked(reader, "TAG_INT_ARRAY length");
                    return IntArrayTag.wrapOwned(reader.readIntArray(len));
                }
                case TAG_LONG_ARRAY: {
                    int len = readIntChecked(reader, "TAG_LONG_ARRAY length");
                    return LongArrayTag.wrapOwned(reader.readLongArray(len));
                }
                default:
                    throw new NbtFormatException("Unknown NBT tag id: " + tag);
            }
        } catch (NbtFormatException e) {
            throw e;
        } catch (EOFException e) {
            throw new NbtFormatException("Truncated NBT tag " + tag, e);
        } catch (IOException e) {
            throw wrapIo("Failed reading NBT tag " + tag, e);
        }
    }

    private static int tagMinBytes(int tag) {
        switch (tag) {
            case TAG_SHORT:
            case TAG_STRING:
                return 2;
            case TAG_INT:
            case TAG_FLOAT:
            case TAG_BYTE_ARRAY:
            case TAG_INT_ARRAY:
            case TAG_LONG_ARRAY:
                return 4;
            case TAG_LIST:
                return 5;
            case TAG_LONG:
            case TAG_DOUBLE:
                return 8;
            default:
                return 1;
        }
    }

    // -----------------------------------------------------------------------
    // Iterative encoding engine (with cycle guard and optional UTF-8 key sort)
    // -----------------------------------------------------------------------

    private static final class EncodeFrame {
        final Tag container;
        final boolean isList;
        final Iterator<Map.Entry<String, Tag>> compoundIt;
        final Iterator<String> sortedKeyIt;
        final CompoundTag compound;
        final ListTag list;
        int listIndex;

        private EncodeFrame(
                Tag container,
                boolean isList,
                Iterator<Map.Entry<String, Tag>> compoundIt,
                Iterator<String> sortedKeyIt,
                CompoundTag compound,
                ListTag list) {
            this.container = container;
            this.isList = isList;
            this.compoundIt = compoundIt;
            this.sortedKeyIt = sortedKeyIt;
            this.compound = compound;
            this.list = list;
        }

        static EncodeFrame compound(CompoundTag c, boolean sortKeys) {
            if (sortKeys) {
                return new EncodeFrame(c, false, null, c.sortedKeys().iterator(), c, null);
            }
            return new EncodeFrame(c, false, c.entries.entrySet().iterator(), null, c, null);
        }

        static EncodeFrame list(ListTag l) {
            return new EncodeFrame(l, true, null, null, null, l);
        }
    }

    private static void writePayloadIterative(DataOutputStream out, Tag root, boolean sortKeys)
            throws IOException {
        int rtid = root.tagId();
        if (rtid != TAG_COMPOUND && rtid != TAG_LIST) {
            writeScalarOrArray(out, root);
            return;
        }
        Set<Tag> inStack = Collections.newSetFromMap(new IdentityHashMap<Tag, Boolean>());
        Deque<EncodeFrame> stack = new ArrayDeque<EncodeFrame>();
        pushContainerEncode(out, root, sortKeys, inStack, stack);

        while (!stack.isEmpty()) {
            EncodeFrame top = stack.peek();
            if (top.isList) {
                if (top.listIndex >= top.list.elements.size()) {
                    inStack.remove(top.container);
                    stack.pop();
                    continue;
                }
                Tag elem = top.list.elements.get(top.listIndex++);
                writeChildValue(out, elem, sortKeys, inStack, stack);
            } else {
                String key;
                Tag val;
                if (top.sortedKeyIt != null) {
                    if (!top.sortedKeyIt.hasNext()) {
                        out.writeByte(TAG_END);
                        inStack.remove(top.container);
                        stack.pop();
                        continue;
                    }
                    key = top.sortedKeyIt.next();
                    val = top.compound.entries.get(key);
                } else {
                    if (!top.compoundIt.hasNext()) {
                        out.writeByte(TAG_END);
                        inStack.remove(top.container);
                        stack.pop();
                        continue;
                    }
                    Map.Entry<String, Tag> e = top.compoundIt.next();
                    key = e.getKey();
                    val = e.getValue();
                }
                out.writeByte(val.tagId());
                writeMutf8(out, key);
                writeChildValue(out, val, sortKeys, inStack, stack);
            }
        }
    }

    private static void writeChildValue(
            DataOutputStream out, Tag val, boolean sortKeys, Set<Tag> inStack, Deque<EncodeFrame> stack)
            throws IOException {
        int tid = val.tagId();
        if (tid == TAG_COMPOUND || tid == TAG_LIST) {
            pushContainerEncode(out, val, sortKeys, inStack, stack);
        } else {
            writeScalarOrArray(out, val);
        }
    }

    private static void pushContainerEncode(
            DataOutputStream out, Tag container, boolean sortKeys, Set<Tag> inStack, Deque<EncodeFrame> stack)
            throws IOException {
        if (!inStack.add(container)) {
            throw new NbtFormatException("Cyclic NBT container reference detected");
        }
        if (container.tagId() == TAG_COMPOUND) {
            stack.push(EncodeFrame.compound((CompoundTag) container, sortKeys));
        } else {
            ListTag list = (ListTag) container;
            int count = list.elements.size();
            if (count == 0) {
                int etag = (list.elementTag == TAG_END || list.elementTag > TAG_LONG_ARRAY)
                        ? TAG_END : list.elementTag;
                out.writeByte(etag);
                out.writeInt(0);
                inStack.remove(container);
            } else {
                out.writeByte(list.elementTag);
                out.writeInt(count);
                stack.push(EncodeFrame.list(list));
            }
        }
    }

    private static void writeScalarOrArray(DataOutputStream out, Tag tag) throws IOException {
        switch (tag.tagId()) {
            case TAG_BYTE:
                out.writeByte(((ByteTag) tag).value());
                break;
            case TAG_SHORT:
                out.writeShort(((ShortTag) tag).value());
                break;
            case TAG_INT:
                out.writeInt(((IntTag) tag).value());
                break;
            case TAG_LONG:
                out.writeLong(((LongTag) tag).value());
                break;
            case TAG_FLOAT:
                out.writeInt(((FloatTag) tag).rawBits());
                break;
            case TAG_DOUBLE:
                out.writeLong(((DoubleTag) tag).rawBits());
                break;
            case TAG_BYTE_ARRAY: {
                byte[] arr = ((ByteArrayTag) tag).raw();
                out.writeInt(arr.length);
                if (arr.length > 0) {
                    out.write(arr);
                }
                break;
            }
            case TAG_STRING:
                writeMutf8(out, ((StringTag) tag).value());
                break;
            case TAG_INT_ARRAY: {
                int[] arr = ((IntArrayTag) tag).raw();
                out.writeInt(arr.length);
                for (int i = 0; i < arr.length; i++) {
                    out.writeInt(arr[i]);
                }
                break;
            }
            case TAG_LONG_ARRAY: {
                long[] arr = ((LongArrayTag) tag).raw();
                out.writeInt(arr.length);
                for (int i = 0; i < arr.length; i++) {
                    out.writeLong(arr[i]);
                }
                break;
            }
            default:
                throw new NbtFormatException("Unsupported NBT tag id: " + tag.tagId());
        }
    }

    private static void writeMutf8(DataOutputStream out, String text) throws IOException {
        if (text == null) {
            throw new NbtFormatException("Null NBT string");
        }
        if (ComponentInternBridge.hasLoneSurrogate(text)) {
            throw new NbtFormatException("Lone UTF-16 surrogate in NBT string");
        }
        try {
            out.writeUTF(text);
        } catch (UTFDataFormatException e) {
            throw new NbtFormatException("NBT MUTF-8 string exceeds 65535 bytes", e);
        }
    }

    // -----------------------------------------------------------------------
    // Iterative deep copy (guards against stack overflow and cycles)
    // -----------------------------------------------------------------------

    private static final class CopyFrame {
        final Tag src;
        final CompoundTag dstCompound;
        final ListTag dstList;
        final Iterator<Map.Entry<String, Tag>> compoundIt;
        final ListTag srcList;
        int listIndex;

        CopyFrame(CompoundTag src, CompoundTag dst) {
            this.src = src;
            this.dstCompound = dst;
            this.dstList = null;
            this.compoundIt = src.entries.entrySet().iterator();
            this.srcList = null;
        }

        CopyFrame(ListTag src, ListTag dst) {
            this.src = src;
            this.dstCompound = null;
            this.dstList = dst;
            this.compoundIt = null;
            this.srcList = src;
        }
    }

    private static Tag deepCopyIterative(Tag root) {
        if (root.tagId() != TAG_COMPOUND && root.tagId() != TAG_LIST) {
            return root;
        }
        Set<Tag> inStack = Collections.newSetFromMap(new IdentityHashMap<Tag, Boolean>());
        Deque<CopyFrame> stack = new ArrayDeque<CopyFrame>();
        Tag rootCopy = beginCopy(root, inStack, stack);
        while (!stack.isEmpty()) {
            CopyFrame top = stack.peek();
            if (top.dstList != null) {
                if (top.listIndex >= top.srcList.elements.size()) {
                    inStack.remove(top.src);
                    stack.pop();
                    continue;
                }
                Tag elem = top.srcList.elements.get(top.listIndex++);
                top.dstList.addUnchecked(beginCopy(elem, inStack, stack));
            } else {
                if (!top.compoundIt.hasNext()) {
                    inStack.remove(top.src);
                    stack.pop();
                    continue;
                }
                Map.Entry<String, Tag> e = top.compoundIt.next();
                top.dstCompound.entries.put(e.getKey(), beginCopy(e.getValue(), inStack, stack));
            }
        }
        return rootCopy;
    }

    private static Tag beginCopy(Tag node, Set<Tag> inStack, Deque<CopyFrame> stack) {
        if (node.tagId() == TAG_COMPOUND) {
            if (!inStack.add(node)) {
                throw new IllegalStateException("Cyclic NBT CompoundTag cannot be copied");
            }
            CompoundTag copy = new CompoundTag();
            stack.push(new CopyFrame((CompoundTag) node, copy));
            return copy;
        }
        if (node.tagId() == TAG_LIST) {
            if (!inStack.add(node)) {
                throw new IllegalStateException("Cyclic NBT ListTag cannot be copied");
            }
            ListTag src = (ListTag) node;
            ListTag copy = new ListTag(src.elementTag, src.elements.size());
            stack.push(new CopyFrame(src, copy));
            return copy;
        }
        return node;
    }

    // -----------------------------------------------------------------------
    // Validation & low-level read helpers
    // -----------------------------------------------------------------------

    private static void validateSliceAndLimits(
            byte[] raw, int off, int len, int maxDepth, int maxNodes, int maxBytes) throws NbtFormatException {
        validateLimits(maxDepth, maxNodes, maxBytes);
        if (raw == null || !ComponentInternBridge.rangeValid(raw, off, len)) {
            throw new NbtFormatException("Invalid NBT buffer slice");
        }
        if (len == 0) {
            throw new NbtFormatException("Empty NBT buffer");
        }
        if (len > maxBytes) {
            throw new NbtFormatException("NBT payload exceeds maxBytes (" + len + " > " + maxBytes + ")");
        }
    }

    private static void validateLimits(int maxDepth, int maxNodes, int maxBytes) throws NbtFormatException {
        if (maxDepth < 0) {
            throw new NbtFormatException("Negative maxDepth: " + maxDepth);
        }
        if (maxNodes < 0) {
            throw new NbtFormatException("Negative maxNodes: " + maxNodes);
        }
        if (maxBytes < 0) {
            throw new NbtFormatException("Negative maxBytes: " + maxBytes);
        }
    }

    private static void checkValidTagId(int tagId, boolean allowEnd) {
        int min = allowEnd ? TAG_END : TAG_BYTE;
        if (tagId < min || tagId > TAG_LONG_ARRAY) {
            throw new IllegalArgumentException("Invalid NBT tag id: " + tagId);
        }
    }

    private static int readUnsignedByteChecked(NbtReader reader, String label) throws NbtFormatException {
        reader.consumeBudget(1L);
        try {
            return reader.data().readUnsignedByte();
        } catch (EOFException e) {
            throw new NbtFormatException("Truncated NBT " + label, e);
        } catch (IOException e) {
            throw wrapIo("Failed reading NBT " + label, e);
        }
    }

    private static int readIntChecked(NbtReader reader, String label) throws NbtFormatException {
        reader.consumeBudget(4L);
        try {
            return reader.data().readInt();
        } catch (EOFException e) {
            throw new NbtFormatException("Truncated NBT " + label, e);
        } catch (IOException e) {
            throw wrapIo("Failed reading NBT " + label, e);
        }
    }

    private static void readFullyChecked(DataInputStream dis, byte[] dst, int off, int len)
            throws NbtFormatException {
        try {
            dis.readFully(dst, off, len);
        } catch (EOFException e) {
            throw new NbtFormatException("Truncated NBT payload", e);
        } catch (IOException e) {
            throw wrapIo("Failed reading NBT payload", e);
        }
    }

    private static NbtFormatException wrapIo(String message, IOException cause) {
        if (cause instanceof NbtFormatException) {
            return (NbtFormatException) cause;
        }
        return new NbtFormatException(message + ": " + cause.getMessage(), cause);
    }
}
