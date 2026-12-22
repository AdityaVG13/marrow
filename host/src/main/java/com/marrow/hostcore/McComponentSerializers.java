package com.marrow.hostcore;

import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.ComponentInternBridge.EnchantmentEntry;
import com.marrow.hostcore.ComponentInternBridge.StackSerializer;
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
import com.marrow.hostcore.JavaNbtMutf8.NbtFormatException;
import com.marrow.hostcore.JavaNbtMutf8.ShortTag;
import com.marrow.hostcore.JavaNbtMutf8.StringTag;
import com.marrow.hostcore.JavaNbtMutf8.Tag;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

/**
 * Version-specific {@link ComponentInternBridge.StackSerializer} adapters bridging
 * Minecraft {@code 1.7.10} {@code (damage, NBTTagCompound)} stacks and
 * {@code 1.21.1}/{@code 26.1.2} {@code DataComponentPatch} stacks to and from
 * canonical {@code "MCP1"} v1 bytes matching {@code packages/game/component/lib.blood}.
 */
public final class McComponentSerializers {
    /** Fixed byte length of a tagged {@code marrow:energy} payload ({@code tag + u64_le}). */
    public static final int ENERGY_TYPED_BYTES = 9;

    /** Mojang internal class name for {@code ItemStack}. */
    public static final String MOJANG_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    /** Mojang internal class name for {@code DataComponentPatch}. */
    public static final String MOJANG_DATA_COMPONENT_PATCH = "net/minecraft/core/component/DataComponentPatch";
    /** Mojang internal class name for {@code DataComponentPatch$Builder}. */
    public static final String MOJANG_DATA_COMPONENT_PATCH_BUILDER =
            "net/minecraft/core/component/DataComponentPatch$Builder";
    /** Mojang internal class name for {@code DataComponentType}. */
    public static final String MOJANG_DATA_COMPONENT_TYPE = "net/minecraft/core/component/DataComponentType";
    /** Mojang internal class name for {@code Registry}. */
    public static final String MOJANG_REGISTRY = "net/minecraft/core/Registry";
    /** Mojang internal class name for {@code ResourceLocation} ({@code 1.21.1}). */
    public static final String MOJANG_RESOURCE_LOCATION = "net/minecraft/resources/ResourceLocation";
    /** Mojang internal class name for {@code Identifier} ({@code 26.1.2}). */
    public static final String MOJANG_IDENTIFIER = "net/minecraft/resources/Identifier";

    private static final byte[] EMPTY_BYTES = new byte[0];

    private McComponentSerializers() {
    }

    // -----------------------------------------------------------------------
    // Typed payload helpers matching packages/game/component/lib.blood
    // -----------------------------------------------------------------------

    /** Immutable tagged {@code marrow:energy} value preserving its original NBT numeric tag ID. */
    public static final class EnergyValue {
        private final int nbtTag;
        private final long rawBits;

        private EnergyValue(int nbtTag, long rawBits) {
            if (!isNumericNbtTag(nbtTag)) {
                throw new IllegalArgumentException("Not a numeric NBT tag id: " + nbtTag);
            }
            this.nbtTag = nbtTag;
            this.rawBits = rawBits;
        }

        /** Creates a tagged energy value from an NBT numeric tag ID ({@code 1..6}) and raw 64-bit payload. */
        public static EnergyValue of(int nbtTag, long rawBits) {
            return new EnergyValue(nbtTag, rawBits);
        }

        /** Creates a {@link JavaNbtMutf8#TAG_INT} energy value (sign-extended to 64 bits). */
        public static EnergyValue ofInt(int amount) {
            return new EnergyValue(JavaNbtMutf8.TAG_INT, amount);
        }

        /** Creates a {@link JavaNbtMutf8#TAG_LONG} energy value. */
        public static EnergyValue ofLong(long amount) {
            return new EnergyValue(JavaNbtMutf8.TAG_LONG, amount);
        }

        /** Creates a {@link JavaNbtMutf8#TAG_FLOAT} energy value (zero-extended raw IEEE-754 bits). */
        public static EnergyValue ofFloat(float amount) {
            return new EnergyValue(JavaNbtMutf8.TAG_FLOAT, Integer.toUnsignedLong(Float.floatToRawIntBits(amount)));
        }

        /** Creates a {@link JavaNbtMutf8#TAG_DOUBLE} energy value (raw IEEE-754 bits). */
        public static EnergyValue ofDouble(double amount) {
            return new EnergyValue(JavaNbtMutf8.TAG_DOUBLE, Double.doubleToRawLongBits(amount));
        }

        /** Returns the original numeric NBT tag ID ({@code 1..6}). */
        public int nbtTag() {
            return nbtTag;
        }

        /** Returns the canonical 64-bit payload stored after the tag byte. */
        public long rawBits() {
            return rawBits;
        }

        /** Returns the integer value when this tag is an integer NBT type, or {@code null} for float/double. */
        public Long asLongOrNull() {
            if (isIntegerNbtTag(nbtTag)) {
                return Long.valueOf(rawBits);
            }
            return null;
        }

        /** Converts this value back to its exact numeric {@link Tag}. */
        public Tag toTag() {
            switch (nbtTag) {
                case JavaNbtMutf8.TAG_BYTE:
                    return ByteTag.of((byte) rawBits);
                case JavaNbtMutf8.TAG_SHORT:
                    return ShortTag.of((short) rawBits);
                case JavaNbtMutf8.TAG_INT:
                    return IntTag.of((int) rawBits);
                case JavaNbtMutf8.TAG_LONG:
                    return LongTag.of(rawBits);
                case JavaNbtMutf8.TAG_FLOAT:
                    return FloatTag.fromRawBits((int) rawBits);
                case JavaNbtMutf8.TAG_DOUBLE:
                    return DoubleTag.fromRawBits(rawBits);
                default:
                    throw new IllegalStateException("Unexpected energy NBT tag: " + nbtTag);
            }
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof EnergyValue)) {
                return false;
            }
            EnergyValue other = (EnergyValue) o;
            return nbtTag == other.nbtTag && rawBits == other.rawBits;
        }

        @Override
        public int hashCode() {
            return 31 * nbtTag + Long.hashCode(rawBits);
        }

        @Override
        public String toString() {
            return "EnergyValue(tag=" + nbtTag + ", bits=0x" + Long.toHexString(rawBits) + ")";
        }
    }

    /**
     * Immutable wrapper preserving arbitrary raw {@code "MCP1"} component bytes for
     * custom/unrecognized keys whose payload is not a binary NBT value.
     */
    public static final class RawPayload {
        private final byte[] bytes;

        private RawPayload(byte[] owned) {
            this.bytes = owned;
        }

        /** Creates a {@code RawPayload} copying {@code bytes}. */
        public static RawPayload of(byte[] bytes) {
            if (bytes == null || bytes.length == 0) {
                return new RawPayload(EMPTY_BYTES);
            }
            return new RawPayload(Arrays.copyOf(bytes, bytes.length));
        }

        /** Returns a defensive copy of the raw payload bytes. */
        public byte[] bytes() {
            return bytes.length == 0 ? EMPTY_BYTES : Arrays.copyOf(bytes, bytes.length);
        }

        byte[] raw() {
            return bytes;
        }

        /** Returns the byte length. */
        public int length() {
            return bytes.length;
        }

        @Override
        public boolean equals(Object o) {
            return (o instanceof RawPayload) && Arrays.equals(bytes, ((RawPayload) o).bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(bytes);
        }

        @Override
        public String toString() {
            return "RawPayload[" + bytes.length + "]";
        }
    }

    /** Encodes a 9-byte tagged {@code marrow:energy} payload matching {@code component.encode_energy_typed}. */
    public static byte[] encodeEnergyTyped(int nbtTag, long rawBits) {
        if (!isNumericNbtTag(nbtTag)) {
            throw new IllegalArgumentException("Not a numeric NBT tag id: " + nbtTag);
        }
        byte[] out = new byte[ENERGY_TYPED_BYTES];
        out[0] = (byte) nbtTag;
        ComponentInternBridge.putI64Le(out, 1, rawBits);
        return out;
    }

    /** Encodes a signed 32-bit {@code marrow:energy} payload matching {@code component.encode_energy_i32}. */
    public static byte[] encodeEnergyI32(int amount) {
        return encodeEnergyTyped(JavaNbtMutf8.TAG_INT, amount);
    }

    /** Encodes a signed 64-bit {@code marrow:energy} payload matching {@code component.encode_energy_i64}. */
    public static byte[] encodeEnergyI64(long amount) {
        return encodeEnergyTyped(JavaNbtMutf8.TAG_LONG, amount);
    }

    /** Encodes a 32-bit float {@code marrow:energy} payload (zero-extended raw IEEE-754 bits). */
    public static byte[] encodeEnergyF32(float amount) {
        return encodeEnergyTyped(JavaNbtMutf8.TAG_FLOAT, Integer.toUnsignedLong(Float.floatToRawIntBits(amount)));
    }

    /** Encodes a 64-bit double {@code marrow:energy} payload (raw IEEE-754 bits). */
    public static byte[] encodeEnergyF64(double amount) {
        return encodeEnergyTyped(JavaNbtMutf8.TAG_DOUBLE, Double.doubleToRawLongBits(amount));
    }

    /**
     * Encodes a numeric NBT {@link Tag} into the exact 9-byte {@code marrow:energy}
     * payload produced by Blood's {@code from_legacy_1710}, or returns {@code null}
     * when {@code tag} is not numeric.
     */
    public static byte[] encodeEnergyFromTag(Tag tag) {
        if (tag == null) {
            return null;
        }
        switch (tag.tagId()) {
            case JavaNbtMutf8.TAG_BYTE:
                return encodeEnergyTyped(JavaNbtMutf8.TAG_BYTE, ((ByteTag) tag).value());
            case JavaNbtMutf8.TAG_SHORT:
                return encodeEnergyTyped(JavaNbtMutf8.TAG_SHORT, ((ShortTag) tag).value());
            case JavaNbtMutf8.TAG_INT:
                return encodeEnergyTyped(JavaNbtMutf8.TAG_INT, ((IntTag) tag).value());
            case JavaNbtMutf8.TAG_LONG:
                return encodeEnergyTyped(JavaNbtMutf8.TAG_LONG, ((LongTag) tag).value());
            case JavaNbtMutf8.TAG_FLOAT:
                return encodeEnergyTyped(
                        JavaNbtMutf8.TAG_FLOAT, Integer.toUnsignedLong(((FloatTag) tag).rawBits()));
            case JavaNbtMutf8.TAG_DOUBLE:
                return encodeEnergyTyped(JavaNbtMutf8.TAG_DOUBLE, ((DoubleTag) tag).rawBits());
            default:
                return null;
        }
    }

    /** Decodes a canonical 9-byte, 8-byte, or 4-byte {@code marrow:energy} payload, or returns {@code null}. */
    public static EnergyValue decodeEnergyTyped(byte[] raw) {
        if (raw == null) {
            return null;
        }
        if (raw.length == ENERGY_TYPED_BYTES) {
            int tag = raw[0] & 0xFF;
            if (!isNumericNbtTag(tag)) {
                return null;
            }
            return EnergyValue.of(tag, ComponentInternBridge.getI64Le(raw, 1));
        }
        if (raw.length == 8) {
            return EnergyValue.ofLong(ComponentInternBridge.getI64Le(raw, 0));
        }
        if (raw.length == 4) {
            return EnergyValue.ofInt(ComponentInternBridge.getI32Le(raw, 0));
        }
        return null;
    }

    /** Decodes an integer {@code marrow:energy} payload matching {@code component.decode_energy_i64}. */
    public static Long decodeEnergyI64(byte[] raw) {
        EnergyValue ev = decodeEnergyTyped(raw);
        return ev == null ? null : ev.asLongOrNull();
    }

    /** Encodes a {@code minecraft:custom_name} payload as raw standard UTF-8 bytes, or {@code null} on lone surrogates. */
    public static byte[] encodeCustomNamePayload(String name) {
        if (name == null || ComponentInternBridge.hasLoneSurrogate(name)) {
            return null;
        }
        return name.isEmpty() ? EMPTY_BYTES : name.getBytes(StandardCharsets.UTF_8);
    }

    /** Decodes a {@code minecraft:custom_name} raw standard UTF-8 payload, or {@code null} on invalid UTF-8. */
    public static String decodeCustomNamePayload(byte[] raw) {
        if (raw == null || !ComponentInternBridge.isValidUtf8(raw, 0, raw.length)) {
            return null;
        }
        return raw.length == 0 ? "" : new String(raw, StandardCharsets.UTF_8);
    }

    // -----------------------------------------------------------------------
    // Legacy 1.7.10 stack & serializer
    // -----------------------------------------------------------------------

    /**
     * Immutable Minecraft {@code 1.7.10} item stack snapshot carrying {@code damage}
     * and uncompressed named-root {@code NBTTagCompound} bytes (empty when absent).
     */
    public static final class LegacyStack {
        private final long itemHash;
        private final int count;
        private final int damage;
        private final byte[] tagNbt;

        /** Creates a legacy stack snapshot (copies {@code tagNbt}; {@code null} or empty means absent). */
        public LegacyStack(long itemHash, int count, int damage, byte[] tagNbt) {
            this.itemHash = itemHash;
            this.count = count;
            this.damage = damage;
            if (tagNbt == null || tagNbt.length == 0) {
                this.tagNbt = EMPTY_BYTES;
            } else {
                this.tagNbt = Arrays.copyOf(tagNbt, tagNbt.length);
            }
        }

        /** Creates a legacy stack snapshot with {@code itemHash = 0} and {@code count = 1}. */
        public LegacyStack(int damage, byte[] tagNbt) {
            this(0L, 1, damage, tagNbt);
        }

        /** Creates a legacy stack snapshot with no damage and no NBT compound. */
        public static LegacyStack empty(long itemHash, int count) {
            return new LegacyStack(itemHash, count, 0, EMPTY_BYTES);
        }

        /** Creates a legacy stack snapshot from raw named-root NBT bytes. */
        public static LegacyStack of(long itemHash, int count, int damage, byte[] tagNbt) {
            return new LegacyStack(itemHash, count, damage, tagNbt);
        }

        /** Creates a legacy stack snapshot by encoding {@code tag} via {@link JavaNbtMutf8#writeNamedCompound(CompoundTag)}. */
        public static LegacyStack ofCompound(long itemHash, int count, int damage, CompoundTag tag)
                throws NbtFormatException {
            byte[] encoded = tag == null ? EMPTY_BYTES : JavaNbtMutf8.writeNamedCompound(tag);
            return new LegacyStack(itemHash, count, damage, encoded);
        }

        /** Returns the canonical {@code xxh64} item identifier hash. */
        public long itemHash() {
            return itemHash;
        }

        /** Returns the stack count. */
        public int count() {
            return count;
        }

        /** Returns the legacy {@code 1.7.10} integer item damage/metadata value. */
        public int damage() {
            return damage;
        }

        /** Returns a defensive copy of the named-root {@code NBTTagCompound} bytes (empty when absent). */
        public byte[] tagNbt() {
            return tagNbt.length == 0 ? EMPTY_BYTES : Arrays.copyOf(tagNbt, tagNbt.length);
        }

        byte[] tagNbtRaw() {
            return tagNbt;
        }

        /** Returns {@code true} when {@code stackTagCompound} bytes are present. */
        public boolean hasTag() {
            return tagNbt.length > 0;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof LegacyStack)) {
                return false;
            }
            LegacyStack other = (LegacyStack) o;
            return itemHash == other.itemHash
                    && count == other.count
                    && damage == other.damage
                    && Arrays.equals(tagNbt, other.tagNbt);
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(itemHash);
            h = 31 * h + count;
            h = 31 * h + damage;
            h = 31 * h + Arrays.hashCode(tagNbt);
            return h;
        }

        @Override
        public String toString() {
            return "LegacyStack(item=0x" + Long.toHexString(itemHash)
                    + ", count=" + count + ", damage=" + damage
                    + ", tagBytes=" + tagNbt.length + ")";
        }
    }

    /**
     * Bit-for-bit {@code 1.7.10} serializer matching {@code component.from_legacy_1710}
     * and {@code component.to_legacy_1710} in {@code packages/game/component/lib.blood}.
     */
    public static final class Legacy1710Serializer implements StackSerializer<LegacyStack> {
        /** Shared stateless instance with no diagnostic ring attached. */
        public static final Legacy1710Serializer INSTANCE = new Legacy1710Serializer(null);

        private final HostDiagRing diag;

        /** Creates a serializer with no diagnostic ring. */
        public Legacy1710Serializer() {
            this(null);
        }

        /** Creates a serializer recording codec warnings to {@code diag} when non-null. */
        public Legacy1710Serializer(HostDiagRing diag) {
            this.diag = diag;
        }

        /**
         * Converts a {@code 1.7.10} {@code (damage, tagNbt)} pair into canonical sorted
         * {@code "MCP1"} component entries, or returns {@code null} if {@code tagNbt} is
         * malformed, exceeds size/depth/node bounds, or overflows {@code "MCP1"} limits.
         */
        public static List<ComponentEntry> fromLegacy1710(int damage, byte[] tagNbt) {
            byte[] encoded = encodeLegacy1710Internal(damage, tagNbt, null);
            if (encoded == null) {
                return null;
            }
            return ComponentInternBridge.decodePatch(encoded, 0, encoded.length);
        }

        /**
         * Converts a {@code 1.7.10} {@code (damage, tagNbt)} pair into canonical {@code "MCP1"}
         * v1 bytes, or returns {@code null} on malformed or oversized input.
         */
        public static byte[] encodeLegacy1710(int damage, byte[] tagNbt) {
            return encodeLegacy1710Internal(damage, tagNbt, null);
        }

        /**
         * Converts canonical {@code "MCP1"} v1 bytes back into a {@link LegacyStack},
         * or returns {@code null} when {@code canonicalMcp1} is invalid or cannot be encoded.
         */
        public static LegacyStack toLegacy1710(long itemHash, int count, byte[] canonicalMcp1) {
            return toLegacy1710Internal(itemHash, count, canonicalMcp1, null);
        }

        /**
         * Encodes {@code stack} into canonical {@code "MCP1"} v1 bytes.
         *
         * <p>Fails closed by throwing {@link IllegalArgumentException} if {@code stack}'s
         * NBT payload is malformed or exceeds bounds (never returning {@code null} on error,
         * since {@link ComponentInternBridge#internStack} treats {@code null} as empty).
         */
        @Override
        public byte[] encodeComponents(LegacyStack stack) {
            if (stack == null) {
                return ComponentInternBridge.emptyPatchBytes();
            }
            byte[] encoded = encodeLegacy1710Internal(stack.damage(), stack.tagNbtRaw(), diag);
            if (encoded == null) {
                throw new IllegalArgumentException(
                        "Failed to encode 1.7.10 LegacyStack NBT (malformed, over depth/node cap, or oversized)");
            }
            return encoded;
        }

        @Override
        public LegacyStack decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
            return toLegacy1710Internal(itemHash, count, canonicalMcp1, diag);
        }

        private static byte[] encodeLegacy1710Internal(int damage, byte[] tagNbt, HostDiagRing diag) {
            List<ComponentEntry> entries = new ArrayList<ComponentEntry>();
            if (damage != 0) {
                entries.add(ComponentEntry.present(
                        ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(damage)));
            }
            if (tagNbt != null && tagNbt.length > 0) {
                if (tagNbt.length > ComponentInternBridge.MAX_PATCH_BYTES) {
                    warn(diag, "comp.legacy.size", "Legacy NBT exceeds MAX_PATCH_BYTES: " + tagNbt.length);
                    return null;
                }
                CompoundTag root;
                try {
                    root = JavaNbtMutf8.readNamedCompound(
                            tagNbt, 0, tagNbt.length,
                            JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
                } catch (NbtFormatException e) {
                    warn(diag, "comp.legacy.decode", "Malformed 1.7.10 NBT: " + e.getMessage());
                    return null;
                }

                CompoundTag custom = new CompoundTag();
                boolean hasCustom = false;
                List<String> keys = root.sortedKeys();
                for (int i = 0; i < keys.size(); i++) {
                    String key = keys.get(i);
                    Tag node = root.get(key);
                    int tid = node.tagId();
                    boolean handled = false;

                    if ("Unbreakable".equals(key) && tid == JavaNbtMutf8.TAG_BYTE) {
                        byte v = ((ByteTag) node).value();
                        entries.add(ComponentEntry.present(
                                ComponentInternBridge.KEY_UNBREAKABLE,
                                ComponentInternBridge.encodeBoolPayload(v != 0)));
                        handled = true;
                    } else if ("display".equals(key) && tid == JavaNbtMutf8.TAG_COMPOUND) {
                        CompoundTag disp = (CompoundTag) node;
                        List<String> dkeys = disp.sortedKeys();
                        CompoundTag extraDisp = null;
                        for (int di = 0; di < dkeys.size(); di++) {
                            String dkey = dkeys.get(di);
                            Tag dnode = disp.get(dkey);
                            int dtid = dnode.tagId();
                            boolean dhandled = false;

                            if ("Name".equals(dkey) && dtid == JavaNbtMutf8.TAG_STRING) {
                                byte[] nbytes = encodeCustomNamePayload(((StringTag) dnode).value());
                                if (nbytes == null) {
                                    return null;
                                }
                                entries.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_NAME, nbytes));
                                dhandled = true;
                            } else if ("Lore".equals(dkey) && dtid == JavaNbtMutf8.TAG_LIST) {
                                byte[] lbytes = tryParseLegacyLoreList((ListTag) dnode);
                                if (lbytes != null) {
                                    entries.add(ComponentEntry.present(ComponentInternBridge.KEY_LORE, lbytes));
                                    dhandled = true;
                                }
                            } else if ("color".equals(dkey) && dtid == JavaNbtMutf8.TAG_INT) {
                                int cv = ((IntTag) dnode).value();
                                entries.add(ComponentEntry.present(
                                        ComponentInternBridge.KEY_DYED_COLOR,
                                        ComponentInternBridge.encodeI32Payload(cv)));
                                dhandled = true;
                            }

                            if (!dhandled) {
                                if (extraDisp == null) {
                                    extraDisp = new CompoundTag();
                                }
                                extraDisp.put(dkey, dnode.deepCopy());
                            }
                        }
                        if (dkeys.isEmpty()) {
                            custom.put("display", new CompoundTag());
                            hasCustom = true;
                        } else if (extraDisp != null) {
                            custom.put("display", extraDisp);
                            hasCustom = true;
                        }
                        handled = true;
                    } else if ("ench".equals(key)) {
                        byte[] ebytes = tryParseLegacyEnchList(node);
                        if (ebytes != null) {
                            entries.add(ComponentEntry.present(ComponentInternBridge.KEY_ENCHANTMENTS, ebytes));
                            handled = true;
                        }
                    } else if ("StoredEnchantments".equals(key)) {
                        byte[] ebytes = tryParseLegacyEnchList(node);
                        if (ebytes != null) {
                            entries.add(ComponentEntry.present(
                                    ComponentInternBridge.KEY_STORED_ENCHANTMENTS, ebytes));
                            handled = true;
                        }
                    } else if ("Energy".equals(key) && isNumericNbtTag(tid)) {
                        byte[] ebytes = encodeEnergyFromTag(node);
                        if (ebytes == null) {
                            return null;
                        }
                        entries.add(ComponentEntry.present(ComponentInternBridge.KEY_ENERGY, ebytes));
                        handled = true;
                    } else if ("Fluid".equals(key) && tid == JavaNbtMutf8.TAG_COMPOUND) {
                        byte[] fbytes = encodeCompoundCanonicalOrNull((CompoundTag) node, diag);
                        if (fbytes == null) {
                            return null;
                        }
                        entries.add(ComponentEntry.present(ComponentInternBridge.KEY_FLUID, fbytes));
                        handled = true;
                    } else if ("BlockEntityTag".equals(key) && tid == JavaNbtMutf8.TAG_COMPOUND) {
                        byte[] bbytes = encodeCompoundCanonicalOrNull((CompoundTag) node, diag);
                        if (bbytes == null) {
                            return null;
                        }
                        entries.add(ComponentEntry.present(ComponentInternBridge.KEY_BLOCK_ENTITY_DATA, bbytes));
                        handled = true;
                    }

                    if (!handled) {
                        custom.put(key, node.deepCopy());
                        hasCustom = true;
                    }
                }

                if (hasCustom) {
                    byte[] cbytes = encodeCompoundCanonicalOrNull(custom, diag);
                    if (cbytes == null) {
                        return null;
                    }
                    entries.add(ComponentEntry.present(ComponentInternBridge.KEY_CUSTOM_DATA, cbytes));
                }
            }

            if (entries.isEmpty()) {
                return ComponentInternBridge.emptyPatchBytes();
            }
            byte[] encoded = ComponentInternBridge.encodePatchChecked(entries);
            if (encoded == null) {
                warn(diag, "comp.legacy.mcp1", "Encoded 1.7.10 patch exceeded MCP1 bounds");
            }
            return encoded;
        }

        private static LegacyStack toLegacy1710Internal(
                long itemHash, int count, byte[] canonicalMcp1, HostDiagRing diag) {
            if (canonicalMcp1 == null) {
                return null;
            }
            List<ComponentEntry> entries =
                    ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
            if (entries == null) {
                warn(diag, "comp.legacy.bad_mcp1", "Rejected non-canonical MCP1 while decoding 1.7.10 stack");
                return null;
            }
            if (entries.isEmpty()) {
                return LegacyStack.empty(itemHash, count);
            }

            int damage = 0;
            CompoundTag work = new CompoundTag();

            // Pass 1: copy CustomData first so typed fields merge cleanly on top.
            for (int i = 0; i < entries.size(); i++) {
                ComponentEntry e = entries.get(i);
                if (!e.isRemoved() && ComponentInternBridge.KEY_CUSTOM_DATA.equals(e.keyId())) {
                    byte[] pl = e.payload();
                    CompoundTag cdoc = decodeCompoundBoundedOrNull(pl, diag, "custom_data");
                    if (cdoc != null) {
                        copyCompoundChildren(cdoc, work);
                    }
                    break;
                }
            }

            // Pass 2: apply typed component entries (skipping removal tombstones and unknown keys).
            for (int i = 0; i < entries.size(); i++) {
                ComponentEntry e = entries.get(i);
                if (e.isRemoved()) {
                    continue;
                }
                String key = e.keyId();
                byte[] pl = e.payload();
                if (ComponentInternBridge.KEY_DAMAGE.equals(key)) {
                    Integer v = ComponentInternBridge.decodeI32Payload(pl);
                    if (v != null) {
                        damage = v.intValue();
                    }
                } else if (ComponentInternBridge.KEY_UNBREAKABLE.equals(key)) {
                    Boolean v = ComponentInternBridge.decodeBoolPayload(pl);
                    if (v != null) {
                        work.putByte("Unbreakable", (byte) (v.booleanValue() ? 1 : 0));
                    }
                } else if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(key)) {
                    String s = decodeCustomNamePayload(pl);
                    if (s != null) {
                        ensureDisplay(work).putString("Name", s);
                    }
                } else if (ComponentInternBridge.KEY_LORE.equals(key)) {
                    List<String> lines = ComponentInternBridge.decodeLorePayload(pl);
                    if (lines != null) {
                        ListTag list = ListTag.empty(JavaNbtMutf8.TAG_STRING);
                        for (int li = 0; li < lines.size(); li++) {
                            list.add(StringTag.of(lines.get(li)));
                        }
                        ensureDisplay(work).put("Lore", list);
                    }
                } else if (ComponentInternBridge.KEY_DYED_COLOR.equals(key)) {
                    Integer c = ComponentInternBridge.decodeI32Payload(pl);
                    if (c != null) {
                        ensureDisplay(work).putInt("color", c.intValue());
                    }
                } else if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(key)) {
                    putLegacyEnchList(work, "ench", pl);
                } else if (ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(key)) {
                    putLegacyEnchList(work, "StoredEnchantments", pl);
                } else if (ComponentInternBridge.KEY_ENERGY.equals(key)) {
                    EnergyValue ev = decodeEnergyTyped(pl);
                    if (ev != null) {
                        work.put("Energy", ev.toTag());
                    }
                } else if (ComponentInternBridge.KEY_FLUID.equals(key)) {
                    CompoundTag fdoc = decodeCompoundBoundedOrNull(pl, diag, "fluid");
                    if (fdoc != null) {
                        CompoundTag fc = new CompoundTag();
                        copyCompoundChildren(fdoc, fc);
                        work.put("Fluid", fc);
                    }
                } else if (ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(key)) {
                    CompoundTag bdoc = decodeCompoundBoundedOrNull(pl, diag, "block_entity_data");
                    if (bdoc != null) {
                        CompoundTag bc = new CompoundTag();
                        copyCompoundChildren(bdoc, bc);
                        work.put("BlockEntityTag", bc);
                    }
                }
            }

            if (work.isEmpty()) {
                return new LegacyStack(itemHash, count, damage, EMPTY_BYTES);
            }
            byte[] encoded = encodeCompoundCanonicalOrNull(work, diag);
            if (encoded == null) {
                return null;
            }
            return new LegacyStack(itemHash, count, damage, encoded);
        }

        private static CompoundTag ensureDisplay(CompoundTag work) {
            Tag existing = work.get("display");
            if (existing instanceof CompoundTag) {
                return (CompoundTag) existing;
            }
            CompoundTag d = new CompoundTag();
            work.put("display", d);
            return d;
        }

        private static void putLegacyEnchList(CompoundTag work, String fieldName, byte[] payload) {
            List<EnchantmentEntry> items = ComponentInternBridge.decodeEnchantmentsPayload(payload);
            if (items == null) {
                return;
            }
            ListTag list = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
            for (int i = 0; i < items.size(); i++) {
                EnchantmentEntry item = items.get(i);
                CompoundTag elem = new CompoundTag();
                if (!item.isNamed()) {
                    int nid = item.numericId();
                    if (nid >= Short.MIN_VALUE && nid <= Short.MAX_VALUE) {
                        elem.putShort("id", (short) nid);
                    } else {
                        elem.putInt("id", nid);
                    }
                } else {
                    elem.putString("id", item.namedId());
                }
                int lvl = item.level();
                if (lvl >= Short.MIN_VALUE && lvl <= Short.MAX_VALUE) {
                    elem.putShort("lvl", (short) lvl);
                } else {
                    elem.putInt("lvl", lvl);
                }
                list.add(elem);
            }
            work.put(fieldName, list);
        }
    }

    // -----------------------------------------------------------------------
    // Modern 1.21.1 / 26.1.2 stack, SymbolTable MethodHandle bridge, NbtOps codec
    // -----------------------------------------------------------------------

    /**
     * Pluggable codec translating modern host component values to and from
     * {@link JavaNbtMutf8.Tag}, mirroring Minecraft's
     * {@code DataComponentType.codec()} paired with {@code NbtOps.INSTANCE}.
     */
    public interface NbtOpsCodec {
        /**
         * Default codec passing {@link JavaNbtMutf8.Tag} instances through directly and
         * converting standard Java primitives, strings, primitive arrays, {@link List},
         * {@link Map}, and {@link EnergyValue} on encode. Decoding returns an exact deep
         * copy of the {@link Tag} so numeric widths and raw IEEE-754 bits are never lost.
         */
        NbtOpsCodec DEFAULT = new DefaultNbtOpsCodec();

        /**
         * Encodes a modern component value for {@code keyId} into a {@link Tag}.
         * Returns {@code null} when the value cannot be encoded.
         */
        Tag encodeToNbt(String keyId, Object value) throws IOException;

        /**
         * Decodes a {@link Tag} into a modern component value for {@code keyId}.
         * Returns {@code null} when the tag cannot be decoded.
         */
        Object decodeFromNbt(String keyId, Tag tag) throws IOException;
    }

    private static final class DefaultNbtOpsCodec implements NbtOpsCodec {
        @Override
        public Tag encodeToNbt(String keyId, Object value) throws IOException {
            return javaValueToTag(value, 0);
        }

        @Override
        public Object decodeFromNbt(String keyId, Tag tag) {
            return tag == null ? null : tag.deepCopy();
        }

        static Tag javaValueToTag(Object value, int depth) throws NbtFormatException {
            return javaValueToTag(value, depth, NbtBudget.forMaxBytes(ComponentInternBridge.MAX_PATCH_BYTES));
        }

        static Tag javaValueToTag(Object value, int depth, NbtBudget budget) throws NbtFormatException {
            if (value == null) {
                return null;
            }
            if (value instanceof Tag) {
                Tag tag = (Tag) value;
                chargeTagTree(tag, depth, budget);
                return tag;
            }
            if (value instanceof EnergyValue) {
                Tag tag = ((EnergyValue) value).toTag();
                chargeTagTree(tag, depth, budget);
                return tag;
            }
            budget.chargeNode();
            if (value instanceof Boolean) {
                budget.chargeBytes(1L);
                return ByteTag.of(((Boolean) value).booleanValue());
            }
            if (value instanceof Byte) {
                budget.chargeBytes(1L);
                return ByteTag.of(((Byte) value).byteValue());
            }
            if (value instanceof Short) {
                budget.chargeBytes(2L);
                return ShortTag.of(((Short) value).shortValue());
            }
            if (value instanceof Integer) {
                budget.chargeBytes(4L);
                return IntTag.of(((Integer) value).intValue());
            }
            if (value instanceof Long) {
                budget.chargeBytes(8L);
                return LongTag.of(((Long) value).longValue());
            }
            if (value instanceof Float) {
                budget.chargeBytes(4L);
                return FloatTag.of(((Float) value).floatValue());
            }
            if (value instanceof Double) {
                budget.chargeBytes(8L);
                return DoubleTag.of(((Double) value).doubleValue());
            }
            if (value instanceof String) {
                String s = (String) value;
                budget.chargeStringBytes(s, true);
                return StringTag.of(s);
            }
            if (value instanceof byte[]) {
                byte[] arr = (byte[]) value;
                budget.chargeBytes(4L + arr.length);
                return ByteArrayTag.of(arr);
            }
            if (value instanceof int[]) {
                int[] arr = (int[]) value;
                budget.chargeBytes(4L + 4L * arr.length);
                return IntArrayTag.of(arr);
            }
            if (value instanceof long[]) {
                long[] arr = (long[]) value;
                budget.chargeBytes(4L + 8L * arr.length);
                return LongArrayTag.of(arr);
            }
            if (value instanceof List<?>) {
                budget.checkContainerDepth(depth);
                budget.chargeBytes(5L);
                List<?> src = (List<?>) value;
                if (src.isEmpty()) {
                    return ListTag.empty(JavaNbtMutf8.TAG_END);
                }
                budget.requireChildCapacity(src.size());
                ListTag out = ListTag.empty(JavaNbtMutf8.TAG_END);
                for (int i = 0; i < src.size(); i++) {
                    Tag elem = javaValueToTag(src.get(i), depth + 1, budget);
                    if (elem == null || elem.tagId() == JavaNbtMutf8.TAG_END) {
                        return null;
                    }
                    if (!out.isEmpty() && out.elementTag() != elem.tagId()) {
                        return null;
                    }
                    out.add(elem);
                }
                return out;
            }
            if (value instanceof Map<?, ?>) {
                budget.checkContainerDepth(depth);
                budget.chargeBytes(1L);
                Map<?, ?> src = (Map<?, ?>) value;
                budget.requireChildCapacity(src.size());
                CompoundTag out = new CompoundTag();
                for (Map.Entry<?, ?> e : src.entrySet()) {
                    if (!(e.getKey() instanceof String)) {
                        return null;
                    }
                    String key = (String) e.getKey();
                    budget.chargeBytes(1L);
                    budget.chargeStringBytes(key, true);
                    Tag child = javaValueToTag(e.getValue(), depth + 1, budget);
                    if (child == null || child.tagId() == JavaNbtMutf8.TAG_END) {
                        return null;
                    }
                    out.put(key, child);
                }
                return out;
            }
            return null;
        }
    }

    /** Bidirectional resolver mapping host {@code DataComponentType} objects to canonical string keys. */
    public interface ComponentTypeResolver {
        /** Returns the canonical namespaced string key (e.g. {@code "minecraft:damage"}) for {@code componentType}. */
        String keyForType(Object componentType);

        /** Returns the host {@code DataComponentType} for {@code keyId}, or {@code null} if unknown. */
        Object typeForKey(String keyId);
    }

    /** Factory creating a host {@code ItemStack} from {@code (itemHash, count, hostPatch)}. */
    public interface HostStackFactory {
        /** Creates and returns a host {@code ItemStack}, or {@code null} when reconstruction fails. */
        Object createStack(long itemHash, int count, Object hostPatch);
    }

    /** Bridge reading and constructing host {@code DataComponentPatch} and {@code ItemStack} instances. */
    public interface HostPatchBridge {
        /** Extracts the {@code DataComponentPatch} from {@code hostStack}. */
        Object getComponentsPatch(Object hostStack);

        /** Returns {@code true} when {@code hostPatch} is empty. */
        boolean isPatchEmpty(Object hostPatch);

        /** Reads all {@code (keyId, Optional<value>)} entries (including {@link Optional#empty()} tombstones). */
        Map<String, Optional<Object>> readPatchEntries(Object hostPatch);

        /** Builds a host {@code DataComponentPatch} preserving {@link Optional#empty()} removals. */
        Object buildPatch(Map<String, Optional<Object>> entries);

        /** Creates a host {@code ItemStack} with {@code hostPatch} applied, or returns {@code null}. */
        Object createStack(long itemHash, int count, Object hostPatch);
    }

    /**
     * {@link ComponentTypeResolver} backed by {@link SymbolTable}-bound {@link MethodHandle}s
     * targeting Minecraft's {@code BuiltInRegistries.DATA_COMPONENT_TYPE} registry.
     */
    public static final class SymbolTableComponentTypeResolver implements ComponentTypeResolver {
        private final Object registry;
        private final MethodHandle getKeyMh;
        private final MethodHandle lookupMh;
        private final MethodHandle tryParseIdMh;
        private final HostDiagRing diag;

        private SymbolTableComponentTypeResolver(
                Object registry,
                MethodHandle getKeyMh,
                MethodHandle lookupMh,
                MethodHandle tryParseIdMh,
                HostDiagRing diag) {
            this.registry = Objects.requireNonNull(registry, "registry");
            this.getKeyMh = getKeyMh;
            this.lookupMh = lookupMh;
            this.tryParseIdMh = tryParseIdMh;
            this.diag = diag;
        }

        /** Binds against {@code 1.21.1} {@code Registry.getKey/get} and {@code ResourceLocation.tryParse}. */
        public static SymbolTableComponentTypeResolver bind121(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Object componentRegistry,
                HostDiagRing diag) {
            return bind(symbols, loader, lookup, componentRegistry, MOJANG_RESOURCE_LOCATION, "get", diag);
        }

        /** Binds against {@code 26.1.2} {@code Registry.getKey/getValue} and {@code Identifier.tryParse}. */
        public static SymbolTableComponentTypeResolver bind26(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Object componentRegistry,
                HostDiagRing diag) {
            return bind(symbols, loader, lookup, componentRegistry, MOJANG_IDENTIFIER, "getValue", diag);
        }

        /** Binds using explicit Mojang ID class and registry lookup method name. */
        public static SymbolTableComponentTypeResolver bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Object componentRegistry,
                String mojangIdClass,
                String registryLookupMethod,
                HostDiagRing diag) {
            Objects.requireNonNull(symbols, "symbols");
            Objects.requireNonNull(lookup, "lookup");
            Objects.requireNonNull(componentRegistry, "componentRegistry");
            Objects.requireNonNull(mojangIdClass, "mojangIdClass");
            Objects.requireNonNull(registryLookupMethod, "registryLookupMethod");

            MethodHandle getKey = symbols.bindMethod(
                    loader, lookup, MOJANG_REGISTRY, "getKey",
                    "(Ljava/lang/Object;)L" + mojangIdClass + ";", false)
                    .asType(MethodType.methodType(Object.class, Object.class, Object.class));
            MethodHandle lookupType = symbols.bindMethod(
                    loader, lookup, MOJANG_REGISTRY, registryLookupMethod,
                    "(L" + mojangIdClass + ";)Ljava/lang/Object;", false)
                    .asType(MethodType.methodType(Object.class, Object.class, Object.class));
            MethodHandle tryParse = symbols.bindMethod(
                    loader, lookup, mojangIdClass, "tryParse",
                    "(Ljava/lang/String;)L" + mojangIdClass + ";", true)
                    .asType(MethodType.methodType(Object.class, String.class));
            return new SymbolTableComponentTypeResolver(componentRegistry, getKey, lookupType, tryParse, diag);
        }

        @Override
        public String keyForType(Object componentType) {
            if (componentType == null) {
                return null;
            }
            try {
                Object id = getKeyMh.invokeExact(registry, componentType);
                return id == null ? null : id.toString();
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.reg.getKey", t);
            }
        }

        @Override
        public Object typeForKey(String keyId) {
            if (keyId == null || keyId.isEmpty()) {
                return null;
            }
            try {
                Object id = tryParseIdMh.invokeExact(keyId);
                if (id == null) {
                    return null;
                }
                return lookupMh.invokeExact(registry, id);
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.reg.lookup", t);
            }
        }
    }

    /**
     * {@link HostPatchBridge} bound once via {@link SymbolTable} {@link MethodHandle}s
     * to Minecraft's {@code ItemStack}, {@code DataComponentPatch}, and
     * {@code DataComponentPatch$Builder} (works with both obfuscated {@code 1.21.1}
     * {@code MVMAP} tables and identity-mode {@code 26.1.2} tables).
     */
    public static final class SymbolTablePatchBridge implements HostPatchBridge {
        private final Object emptyPatch;
        private final MethodHandle getComponentsPatchMh;
        private final MethodHandle isEmptyMh;
        private final MethodHandle entrySetMh;
        private final MethodHandle builderMh;
        private final MethodHandle setMh;
        private final MethodHandle removeMh;
        private final MethodHandle buildMh;
        private final ComponentTypeResolver typeResolver;
        private final HostStackFactory stackFactory;
        private final HostDiagRing diag;
        private final DfuCodecSupport dfuCodec;
        private final boolean isModern26;

        private SymbolTablePatchBridge(
                Object emptyPatch,
                MethodHandle getComponentsPatchMh,
                MethodHandle isEmptyMh,
                MethodHandle entrySetMh,
                MethodHandle builderMh,
                MethodHandle setMh,
                MethodHandle removeMh,
                MethodHandle buildMh,
                ComponentTypeResolver typeResolver,
                HostStackFactory stackFactory,
                HostDiagRing diag,
                DfuCodecSupport dfuCodec,
                boolean isModern26) {
            this.emptyPatch = Objects.requireNonNull(emptyPatch, "emptyPatch");
            this.getComponentsPatchMh = getComponentsPatchMh;
            this.isEmptyMh = isEmptyMh;
            this.entrySetMh = entrySetMh;
            this.builderMh = builderMh;
            this.setMh = setMh;
            this.removeMh = removeMh;
            this.buildMh = buildMh;
            this.typeResolver = Objects.requireNonNull(typeResolver, "typeResolver");
            this.stackFactory = stackFactory;
            this.diag = diag;
            this.dfuCodec = dfuCodec;
            this.isModern26 = isModern26;
        }

        /** Binds all {@code DataComponentPatch} and {@code ItemStack} {@link MethodHandle}s via {@code symbols}. */
        public static SymbolTablePatchBridge bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                ComponentTypeResolver typeResolver,
                HostStackFactory stackFactory) {
            return bind(symbols, loader, lookup, typeResolver, stackFactory, null);
        }

        /** Binds all {@code DataComponentPatch} and {@code ItemStack} {@link MethodHandle}s with diagnostics. */
        public static SymbolTablePatchBridge bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                ComponentTypeResolver typeResolver,
                HostStackFactory stackFactory,
                HostDiagRing diag) {
            Objects.requireNonNull(symbols, "symbols");
            Objects.requireNonNull(lookup, "lookup");
            Objects.requireNonNull(typeResolver, "typeResolver");

            MethodHandle getComponentsPatch = symbols.bindMethod(
                    loader, lookup, MOJANG_ITEM_STACK, "getComponentsPatch",
                    "()L" + MOJANG_DATA_COMPONENT_PATCH + ";", false)
                    .asType(MethodType.methodType(Object.class, Object.class));
            MethodHandle emptyGetter = symbols.bindFieldGetter(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH, "EMPTY", true)
                    .asType(MethodType.methodType(Object.class));
            MethodHandle isEmpty = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH, "isEmpty", "()Z", false)
                    .asType(MethodType.methodType(boolean.class, Object.class));
            MethodHandle entrySet = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH, "entrySet", "()Ljava/util/Set;", false)
                    .asType(MethodType.methodType(Set.class, Object.class));
            MethodHandle builder = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH, "builder",
                    "()L" + MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";", true)
                    .asType(MethodType.methodType(Object.class));
            MethodHandle set = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH_BUILDER, "set",
                    "(L" + MOJANG_DATA_COMPONENT_TYPE + ";Ljava/lang/Object;)L"
                            + MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                    false)
                    .asType(MethodType.methodType(Object.class, Object.class, Object.class, Object.class));
            MethodHandle remove = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH_BUILDER, "remove",
                    "(L" + MOJANG_DATA_COMPONENT_TYPE + ";)L" + MOJANG_DATA_COMPONENT_PATCH_BUILDER + ";",
                    false)
                    .asType(MethodType.methodType(Object.class, Object.class, Object.class));
            MethodHandle build = symbols.bindMethod(
                    loader, lookup, MOJANG_DATA_COMPONENT_PATCH_BUILDER, "build",
                    "()L" + MOJANG_DATA_COMPONENT_PATCH + ";", false)
                    .asType(MethodType.methodType(Object.class, Object.class));

            Object emptyPatch;
            try {
                emptyPatch = emptyGetter.invokeExact();
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.patch.empty", t);
            }
            if (emptyPatch == null) {
                throw new IllegalStateException("DataComponentPatch.EMPTY resolved to null");
            }
            DfuCodecSupport dfu = DfuCodecSupport.tryBind(symbols, loader, lookup, diag);
            boolean is26 = symbols.mcCode() >= SymbolTable.MC_26_1_2;
            return new SymbolTablePatchBridge(
                    emptyPatch, getComponentsPatch, isEmpty, entrySet,
                    builder, set, remove, build, typeResolver, stackFactory, diag, dfu, is26);
        }

        /** Returns the bound {@code DataComponentPatch.EMPTY} singleton. */
        public Object emptyPatch() {
            return emptyPatch;
        }

        /** Returns {@code true} when this bridge bound Minecraft's {@code DataComponentType.codec()} + {@code JavaOps}. */
        public boolean hasDfuCodec() {
            return dfuCodec != null;
        }

        boolean isModern26() {
            return isModern26;
        }

        Object decodeHostTag(String keyId, Tag tag) {
            if (dfuCodec == null || keyId == null || tag == null) {
                return null;
            }
            Object type = typeResolver.typeForKey(keyId);
            if (type == null) {
                return null;
            }
            Tag hostTag = tag;
            if (isEnchantmentsKey(keyId) && tag instanceof ListTag) {
                hostTag = enchantmentListToHostCompound((ListTag) tag, isModern26);
                if (hostTag == null) {
                    return null;
                }
            }
            return dfuCodec.decode(type, keyId, hostTag, diag);
        }

        Tag encodeHostValue(String keyId, Object value) {
            return encodeHostValue(keyId, value, NbtBudget.forMaxBytes(ComponentInternBridge.MAX_PATCH_BYTES));
        }

        Tag encodeHostValue(String keyId, Object value, NbtBudget budget) {
            if (dfuCodec == null || keyId == null || value == null) {
                return null;
            }
            Object type = typeResolver.typeForKey(keyId);
            return type == null ? null : dfuCodec.encode(type, keyId, value, diag, budget);
        }

        @Override
        public Object getComponentsPatch(Object hostStack) {
            if (hostStack == null) {
                return emptyPatch;
            }
            try {
                Object patch = getComponentsPatchMh.invokeExact(hostStack);
                return patch == null ? emptyPatch : patch;
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.stack.getPatch", t);
            }
        }

        @Override
        public boolean isPatchEmpty(Object hostPatch) {
            if (hostPatch == null || hostPatch == emptyPatch) {
                return true;
            }
            try {
                return (boolean) isEmptyMh.invokeExact(hostPatch);
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.patch.isEmpty", t);
            }
        }

        @Override
        public Map<String, Optional<Object>> readPatchEntries(Object hostPatch) {
            if (isPatchEmpty(hostPatch)) {
                return Collections.emptyMap();
            }
            Set<?> rawSet;
            try {
                rawSet = (Set<?>) entrySetMh.invokeExact(hostPatch);
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.patch.entrySet", t);
            }
            if (rawSet == null || rawSet.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, Optional<Object>> out = new LinkedHashMap<String, Optional<Object>>(rawSet.size());
            for (Object item : rawSet) {
                if (!(item instanceof Map.Entry<?, ?>)) {
                    throw new IllegalStateException(
                            "DataComponentPatch.entrySet element is not a Map.Entry: " + item);
                }
                Map.Entry<?, ?> entry = (Map.Entry<?, ?>) item;
                String keyId = typeResolver.keyForType(entry.getKey());
                if (keyId == null || keyId.isEmpty()) {
                    throw new IllegalArgumentException(
                            "Unregistered DataComponentType in DataComponentPatch: " + entry.getKey());
                }
                Object rawVal = entry.getValue();
                if (rawVal instanceof Optional<?>) {
                    Optional<?> opt = (Optional<?>) rawVal;
                    out.put(keyId, opt.isPresent() ? Optional.<Object>of(opt.get()) : Optional.<Object>empty());
                } else if (rawVal == null) {
                    out.put(keyId, Optional.<Object>empty());
                } else {
                    out.put(keyId, Optional.<Object>of(rawVal));
                }
            }
            return out;
        }

        @Override
        public Object buildPatch(Map<String, Optional<Object>> entries) {
            if (entries == null || entries.isEmpty()) {
                return emptyPatch;
            }
            try {
                Object builder = builderMh.invokeExact();
                for (Map.Entry<String, Optional<Object>> e : entries.entrySet()) {
                    String keyId = e.getKey();
                    Object type = typeResolver.typeForKey(keyId);
                    if (type == null) {
                        throw new IllegalArgumentException("Unknown DataComponentType key: " + keyId);
                    }
                    Optional<Object> opt = e.getValue();
                    if (opt == null || !opt.isPresent()) {
                        builder = removeMh.invokeExact(builder, type);
                    } else {
                        Object val = opt.get();
                        if (val instanceof Tag || val instanceof RawPayload) {
                            throw new IllegalArgumentException(
                                    "Refusing to insert Marrow " + val.getClass().getSimpleName()
                                            + " directly into DataComponentPatch.Builder for '" + keyId + "'");
                        }
                        builder = setMh.invokeExact(builder, type, val);
                    }
                }
                return buildMh.invokeExact(builder);
            } catch (Error err) {
                throw err;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.patch.build", t);
            }
        }

        @Override
        public Object createStack(long itemHash, int count, Object hostPatch) {
            return stackFactory == null ? null : stackFactory.createStack(itemHash, count, hostPatch);
        }
    }


    /**
     * Optional binding to DataFixerUpper's unobfuscated {@code Codec} and {@code JavaOps.INSTANCE}
     * paired with {@code DataComponentType.codec()} so real Minecraft 1.21.1 and 26.1.2 components
     * decode to their exact vanilla runtime types {@code T} (and encode back to {@link Tag})
     * without hardcoding any obfuscated literals.
     */
    static final class DfuCodecSupport {
        private static final String CLS_CODEC = "com.mojang.serialization.Codec";
        private static final String CLS_DYNAMIC_OPS = "com.mojang.serialization.DynamicOps";
        private static final String CLS_JAVA_OPS = "com.mojang.serialization.JavaOps";
        private static final String CLS_DATA_RESULT = "com.mojang.serialization.DataResult";
        private static final String INT_DYNAMIC_OPS = "com/mojang/serialization/DynamicOps";
        private static final String DESC_CODEC_GETTER = "()Lcom/mojang/serialization/Codec;";
        private static final String MOJANG_MINECRAFT = "net/minecraft/client/Minecraft";
        private static final String MOJANG_MINECRAFT_SERVER = "net/minecraft/server/MinecraftServer";
        private static final String MOJANG_INTEGRATED_SERVER = "net/minecraft/client/server/IntegratedServer";
        private static final String MOJANG_CLIENT_PACKET_LISTENER =
                "net/minecraft/client/multiplayer/ClientPacketListener";
        private static final String MOJANG_HOLDER_LOOKUP_PROVIDER = "net/minecraft/core/HolderLookup$Provider";
        private static final String MOJANG_REGISTRY_ACCESS_FROZEN = "net/minecraft/core/RegistryAccess$Frozen";
        private static final String MOJANG_REGISTRY_OPS = "net/minecraft/resources/RegistryOps";

        private final Object javaOpsInstance;
        private final MethodHandle codecGetterMh;
        private final MethodHandle parseMh;
        private final MethodHandle encodeStartMh;
        private final MethodHandle resultMh;
        private final RegistryOpsResolver registryOpsResolver;

        private DfuCodecSupport(
                Object javaOpsInstance,
                MethodHandle codecGetterMh,
                MethodHandle parseMh,
                MethodHandle encodeStartMh,
                MethodHandle resultMh,
                RegistryOpsResolver registryOpsResolver) {
            this.javaOpsInstance = javaOpsInstance;
            this.codecGetterMh = codecGetterMh;
            this.parseMh = parseMh;
            this.encodeStartMh = encodeStartMh;
            this.resultMh = resultMh;
            this.registryOpsResolver = registryOpsResolver;
        }

        static DfuCodecSupport tryBind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : ClassLoader.getSystemClassLoader();
            Class<?> codecCls;
            Class<?> opsCls;
            Class<?> javaOpsCls;
            Class<?> drCls;
            try {
                codecCls = Class.forName(CLS_CODEC, false, cl);
                opsCls = Class.forName(CLS_DYNAMIC_OPS, false, cl);
                javaOpsCls = Class.forName(CLS_JAVA_OPS, false, cl);
                drCls = Class.forName(CLS_DATA_RESULT, false, cl);
            } catch (ClassNotFoundException | LinkageError absent) {
                return null;
            }
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            Object opsInst;
            MethodHandle parse;
            MethodHandle encodeStart;
            MethodHandle result;
            try {
                opsInst = javaOpsCls.getField("INSTANCE").get(null);
                if (opsInst == null) {
                    return null;
                }
                parse = pub.findVirtual(codecCls, "parse", MethodType.methodType(drCls, opsCls, Object.class))
                        .asType(MethodType.methodType(Object.class, Object.class, Object.class, Object.class));
                encodeStart = pub.findVirtual(codecCls, "encodeStart", MethodType.methodType(drCls, opsCls, Object.class))
                        .asType(MethodType.methodType(Object.class, Object.class, Object.class, Object.class));
                result = pub.findVirtual(drCls, "result", MethodType.methodType(Optional.class))
                        .asType(MethodType.methodType(Optional.class, Object.class));
            } catch (ReflectiveOperationException | SecurityException | LinkageError e) {
                warn(diag, "comp.dfu.bind", "Failed binding DataFixerUpper Codec/JavaOps: " + e.getMessage());
                return null;
            }
            MethodHandle codecGetter = null;
            try {
                codecGetter = symbols.bindMethod(
                        loader, lookup, MOJANG_DATA_COMPONENT_TYPE, "codec", DESC_CODEC_GETTER, false)
                        .asType(MethodType.methodType(Object.class, Object.class));
            } catch (RuntimeException unmapped) {
                codecGetter = findUniqueAbstractCodecGetter(symbols, cl, lookup, codecCls, diag);
            }
            if (codecGetter == null) {
                return null;
            }
            RegistryOpsResolver regResolver = RegistryOpsResolver.tryBind(symbols, loader, cl, lookup, opsCls);
            return new DfuCodecSupport(opsInst, codecGetter, parse, encodeStart, result, regResolver);
        }

        private static MethodHandle findUniqueAbstractCodecGetter(
                SymbolTable symbols,
                ClassLoader cl,
                MethodHandles.Lookup lookup,
                Class<?> codecCls,
                HostDiagRing diag) {
            String rtName = symbols.findClass(MOJANG_DATA_COMPONENT_TYPE);
            if (rtName == null || rtName.isEmpty()) {
                return null;
            }
            try {
                Class<?> dctCls = Class.forName(rtName.replace('/', '.'), false, cl);
                Method match = null;
                Method[] methods = dctCls.getMethods();
                for (int i = 0; i < methods.length; i++) {
                    Method m = methods[i];
                    int mod = m.getModifiers();
                    if (!Modifier.isStatic(mod) && Modifier.isAbstract(mod)
                            && m.getParameterCount() == 0 && m.getReturnType() == codecCls) {
                        if (match != null) {
                            return null;
                        }
                        match = m;
                    }
                }
                if (match == null) {
                    return null;
                }
                return lookup.unreflect(match).asType(MethodType.methodType(Object.class, Object.class));
            } catch (ClassNotFoundException | IllegalAccessException | SecurityException | LinkageError e) {
                warn(diag, "comp.dfu.codec_getter", "Could not resolve DataComponentType.codec(): " + e.getMessage());
                return null;
            }
        }

        private static final class CachedRegistryOps {
            final Object provider;
            final Object ops;

            CachedRegistryOps(Object provider, Object ops) {
                this.provider = provider;
                this.ops = ops;
            }
        }

        private static final class AdapterFieldPair {
            final Field activeField;
            final Field serverField;
            final Field mcField;

            AdapterFieldPair(Field activeField, Field serverField, Field mcField) {
                this.activeField = activeField;
                this.serverField = serverField;
                this.mcField = mcField;
            }
        }

        private static volatile AdapterFieldPair adapter21Fields;
        private static volatile AdapterFieldPair adapter26Fields;
        private static volatile boolean adapter21Probed;
        private static volatile boolean adapter26Probed;

        private static AdapterFieldPair resolveAdapterFields(boolean isModern26) {
            if (isModern26 ? adapter26Probed : adapter21Probed) {
                return isModern26 ? adapter26Fields : adapter21Fields;
            }
            AdapterFieldPair pair = null;
            try {
                Class<?> cls = isModern26 ? MinecraftAdapter26.class : MinecraftAdapter21.class;
                Field fActive = cls.getDeclaredField("active");
                Field fServer = cls.getDeclaredField("serverInstance");
                Field fMc = cls.getDeclaredField("minecraftInstance");
                fActive.setAccessible(true);
                fServer.setAccessible(true);
                fMc.setAccessible(true);
                pair = new AdapterFieldPair(fActive, fServer, fMc);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
            if (isModern26) {
                adapter26Fields = pair;
                adapter26Probed = true;
            } else {
                adapter21Fields = pair;
                adapter21Probed = true;
            }
            return pair;
        }

        private static final class RegistryOpsResolver {
            private final Class<?> opsCls;
            private final Class<?> holderProviderCls;
            private final Class<?> mcCls;
            private final Class<?> mcServerCls;
            private final Class<?> clientConnCls;
            private final MethodHandle createContextMh;
            private final MethodHandle mcGetInstanceMh;
            private final MethodHandle mcGetSingleplayerMh;
            private final MethodHandle mcGetConnectionMh;
            private final MethodHandle serverRegistryAccessMh;
            private final MethodHandle connRegistryAccessMh;
            private final boolean isModern26;
            private volatile CachedRegistryOps cacheA;
            private volatile CachedRegistryOps cacheB;

            private RegistryOpsResolver(
                    Class<?> opsCls,
                    Class<?> holderProviderCls,
                    Class<?> mcCls,
                    Class<?> mcServerCls,
                    Class<?> clientConnCls,
                    MethodHandle createContextMh,
                    MethodHandle mcGetInstanceMh,
                    MethodHandle mcGetSingleplayerMh,
                    MethodHandle mcGetConnectionMh,
                    MethodHandle serverRegistryAccessMh,
                    MethodHandle connRegistryAccessMh,
                    boolean isModern26) {
                this.opsCls = opsCls;
                this.holderProviderCls = holderProviderCls;
                this.mcCls = mcCls;
                this.mcServerCls = mcServerCls;
                this.clientConnCls = clientConnCls;
                this.createContextMh = createContextMh;
                this.mcGetInstanceMh = mcGetInstanceMh;
                this.mcGetSingleplayerMh = mcGetSingleplayerMh;
                this.mcGetConnectionMh = mcGetConnectionMh;
                this.serverRegistryAccessMh = serverRegistryAccessMh;
                this.connRegistryAccessMh = connRegistryAccessMh;
                this.isModern26 = isModern26;
            }

            static RegistryOpsResolver tryBind(
                    SymbolTable symbols,
                    ClassLoader rawLoader,
                    ClassLoader cl,
                    MethodHandles.Lookup lookup,
                    Class<?> opsCls) {
                Class<?> holderProviderCls = loadMappedClass(symbols, cl, MOJANG_HOLDER_LOOKUP_PROVIDER);
                if (holderProviderCls == null) {
                    return null;
                }
                MethodHandle createCtx = bindCreateContext(symbols, rawLoader, cl, lookup, holderProviderCls, opsCls);
                if (createCtx == null) {
                    return null;
                }
                Class<?> mcCls = loadMappedClass(symbols, cl, MOJANG_MINECRAFT);
                Class<?> mcServerCls = loadMappedClass(symbols, cl, MOJANG_MINECRAFT_SERVER);
                Class<?> clientConnCls = loadMappedClass(symbols, cl, MOJANG_CLIENT_PACKET_LISTENER);
                if (mcCls == null && mcServerCls == null) {
                    return null;
                }
                MethodHandle mcGetInst = null;
                MethodHandle mcGetSp = null;
                MethodHandle mcGetConn = null;
                if (mcCls != null) {
                    mcGetInst = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_MINECRAFT,
                            "getInstance", "()L" + MOJANG_MINECRAFT + ";", true,
                            MethodType.methodType(Object.class));
                    if (mcGetInst == null) {
                        mcGetInst = findUniqueZeroArgHandle(mcCls, true, mcCls, lookup,
                                MethodType.methodType(Object.class));
                    }
                    mcGetSp = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_MINECRAFT,
                            "getSingleplayerServer", "()L" + MOJANG_INTEGRATED_SERVER + ";", false,
                            MethodType.methodType(Object.class, Object.class));
                    if (mcGetSp == null && mcServerCls != null) {
                        mcGetSp = findUniqueZeroArgHandle(mcCls, false, mcServerCls, lookup,
                                MethodType.methodType(Object.class, Object.class));
                    }
                    mcGetConn = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_MINECRAFT,
                            "getConnection", "()L" + MOJANG_CLIENT_PACKET_LISTENER + ";", false,
                            MethodType.methodType(Object.class, Object.class));
                    if (mcGetConn == null && clientConnCls != null) {
                        mcGetConn = findUniqueZeroArgHandle(mcCls, false, clientConnCls, lookup,
                                MethodType.methodType(Object.class, Object.class));
                    }
                }
                MethodHandle srvReg = null;
                if (mcServerCls != null) {
                    srvReg = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_MINECRAFT_SERVER,
                            "registryAccess", "()L" + MOJANG_REGISTRY_ACCESS_FROZEN + ";", false,
                            MethodType.methodType(Object.class, Object.class));
                    if (srvReg == null) {
                        srvReg = findUniqueZeroArgHandle(mcServerCls, false, holderProviderCls, lookup,
                                MethodType.methodType(Object.class, Object.class));
                    }
                }
                MethodHandle connReg = null;
                if (clientConnCls != null) {
                    connReg = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_CLIENT_PACKET_LISTENER,
                            "registryAccess", "()L" + MOJANG_REGISTRY_ACCESS_FROZEN + ";", false,
                            MethodType.methodType(Object.class, Object.class));
                    if (connReg == null) {
                        connReg = findUniqueZeroArgHandle(clientConnCls, false, holderProviderCls, lookup,
                                MethodType.methodType(Object.class, Object.class));
                    }
                }
                if (srvReg == null && connReg == null) {
                    return null;
                }
                boolean is26 = symbols.mcCode() >= SymbolTable.MC_26_1_2;
                return new RegistryOpsResolver(
                        opsCls, holderProviderCls, mcCls, mcServerCls, clientConnCls,
                        createCtx, mcGetInst, mcGetSp, mcGetConn, srvReg, connReg, is26);
            }

            private static Class<?> loadMappedClass(SymbolTable symbols, ClassLoader cl, String mojang) {
                String rtName = symbols.findClass(mojang);
                if (rtName == null || rtName.isEmpty()) {
                    return null;
                }
                try {
                    return Class.forName(rtName.replace('/', '.'), false, cl);
                } catch (ClassNotFoundException | LinkageError | SecurityException e) {
                    return null;
                }
            }

            private static MethodHandle bindOptionalMethod(
                    SymbolTable symbols,
                    ClassLoader rawLoader,
                    MethodHandles.Lookup lookup,
                    String owner,
                    String name,
                    String desc,
                    boolean isStatic,
                    MethodType adapted) {
                try {
                    return symbols.bindMethod(rawLoader, lookup, owner, name, desc, isStatic).asType(adapted);
                } catch (RuntimeException | LinkageError missing) {
                    return null;
                }
            }

            private static MethodHandle findUniqueZeroArgHandle(
                    Class<?> owner,
                    boolean isStatic,
                    Class<?> returnBase,
                    MethodHandles.Lookup lookup,
                    MethodType adapted) {
                Method match = null;
                Method[] methods = owner.getMethods();
                for (int i = 0; i < methods.length; i++) {
                    Method m = methods[i];
                    if (m.isBridge() || m.isSynthetic()) {
                        continue;
                    }
                    int mod = m.getModifiers();
                    if (Modifier.isStatic(mod) == isStatic
                            && m.getParameterCount() == 0
                            && returnBase.isAssignableFrom(m.getReturnType())) {
                        if (match != null && !match.getName().equals(m.getName())) {
                            return null;
                        }
                        if (match == null || match.getReturnType().isAssignableFrom(m.getReturnType())) {
                            match = m;
                        }
                    }
                }
                if (match == null) {
                    return null;
                }
                try {
                    return lookup.unreflect(match).asType(adapted);
                } catch (IllegalAccessException | SecurityException e) {
                    return null;
                }
            }

            private static MethodHandle bindCreateContext(
                    SymbolTable symbols,
                    ClassLoader rawLoader,
                    ClassLoader cl,
                    MethodHandles.Lookup lookup,
                    Class<?> holderProviderCls,
                    Class<?> opsCls) {
                MethodType targetType = MethodType.methodType(Object.class, Object.class, Object.class);
                MethodHandle mapped = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_HOLDER_LOOKUP_PROVIDER,
                        "createSerializationContext",
                        "(L" + INT_DYNAMIC_OPS + ";)L" + MOJANG_REGISTRY_OPS + ";",
                        false, targetType);
                if (mapped != null) {
                    return mapped;
                }
                Method match = null;
                Method[] methods = holderProviderCls.getMethods();
                for (int i = 0; i < methods.length; i++) {
                    Method m = methods[i];
                    if (m.isBridge() || m.isSynthetic()) {
                        continue;
                    }
                    if (!Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == opsCls
                            && opsCls.isAssignableFrom(m.getReturnType())) {
                        if (match != null && !match.getName().equals(m.getName())) {
                            return null;
                        }
                        match = m;
                    }
                }
                if (match != null) {
                    try {
                        return lookup.unreflect(match).asType(targetType);
                    } catch (IllegalAccessException | SecurityException ignored) {
                        // Fall through to RegistryOps.create lookup.
                    }
                }
                MethodHandle regCreate = bindOptionalMethod(symbols, rawLoader, lookup, MOJANG_REGISTRY_OPS,
                        "create",
                        "(L" + INT_DYNAMIC_OPS + ";L" + MOJANG_HOLDER_LOOKUP_PROVIDER + ";)L"
                                + MOJANG_REGISTRY_OPS + ";",
                        true, targetType);
                if (regCreate != null) {
                    return MethodHandles.permuteArguments(regCreate, targetType, 1, 0);
                }
                Class<?> regOpsCls = loadMappedClass(symbols, cl, MOJANG_REGISTRY_OPS);
                if (regOpsCls != null) {
                    Method sMatch = null;
                    Method[] rMethods = regOpsCls.getMethods();
                    for (int i = 0; i < rMethods.length; i++) {
                        Method m = rMethods[i];
                        if (m.isBridge() || m.isSynthetic()) {
                            continue;
                        }
                        if (Modifier.isStatic(m.getModifiers())
                                && m.getParameterCount() == 2
                                && m.getParameterTypes()[0] == opsCls
                                && m.getParameterTypes()[1] == holderProviderCls
                                && opsCls.isAssignableFrom(m.getReturnType())) {
                            if (sMatch != null && !sMatch.getName().equals(m.getName())) {
                                return null;
                            }
                            sMatch = m;
                        }
                    }
                    if (sMatch != null) {
                        try {
                            MethodHandle mh = lookup.unreflect(sMatch).asType(targetType);
                            return MethodHandles.permuteArguments(mh, targetType, 1, 0);
                        } catch (IllegalAccessException | SecurityException ignored) {
                            return null;
                        }
                    }
                }
                return null;
            }

            Object resolveOps(Object javaOps, HostDiagRing diag, Object[] outSecondary) {
                Object mc = null;
                Object server = null;
                if (mcGetInstanceMh != null) {
                    try {
                        mc = mcGetInstanceMh.invokeExact();
                    } catch (Error err) {
                        throw err;
                    } catch (Throwable ignored) {
                        mc = null;
                    }
                }
                if (mc != null && mcGetSingleplayerMh != null) {
                    try {
                        server = mcGetSingleplayerMh.invokeExact(mc);
                    } catch (Error err) {
                        throw err;
                    } catch (Throwable ignored) {
                        server = null;
                    }
                }
                if (server == null || mc == null) {
                    AdapterFieldPair pair = resolveAdapterFields(isModern26);
                    if (pair != null) {
                        try {
                            Object adapter = pair.activeField.get(null);
                            if (adapter != null) {
                                if (server == null && mcServerCls != null) {
                                    Object candSrv = pair.serverField.get(adapter);
                                    if (candSrv != null && mcServerCls.isInstance(candSrv)) {
                                        server = candSrv;
                                    }
                                }
                                if (mc == null && mcCls != null) {
                                    Object candMc = pair.mcField.get(adapter);
                                    if (candMc != null && mcCls.isInstance(candMc)) {
                                        mc = candMc;
                                    }
                                }
                            }
                        } catch (Error err) {
                            throw err;
                        } catch (Throwable ignored) {
                            // Leave adapter lookup optional.
                        }
                    }
                }
                Object serverProvider = null;
                if (server != null && serverRegistryAccessMh != null && mcServerCls != null
                        && mcServerCls.isInstance(server)) {
                    try {
                        serverProvider = serverRegistryAccessMh.invokeExact(server);
                    } catch (Error err) {
                        throw err;
                    } catch (Throwable ignored) {
                        serverProvider = null;
                    }
                }
                Object connProvider = null;
                if (mc != null && mcGetConnectionMh != null && connRegistryAccessMh != null) {
                    try {
                        Object conn = mcGetConnectionMh.invokeExact(mc);
                        if (conn != null && clientConnCls != null && clientConnCls.isInstance(conn)) {
                            connProvider = connRegistryAccessMh.invokeExact(conn);
                        }
                    } catch (Error err) {
                        throw err;
                    } catch (Throwable ignored) {
                        connProvider = null;
                    }
                }
                Object primary = wrapProvider(serverProvider, javaOps, diag);
                Object secondary = (connProvider != null && connProvider != serverProvider)
                        ? wrapProvider(connProvider, javaOps, diag)
                        : null;
                if (primary == null) {
                    return secondary;
                }
                if (outSecondary != null) {
                    outSecondary[0] = secondary;
                }
                return primary;
            }

            private Object wrapProvider(Object provider, Object javaOps, HostDiagRing diag) {
                if (provider == null || !holderProviderCls.isInstance(provider)) {
                    return null;
                }
                CachedRegistryOps a = cacheA;
                if (a != null && a.provider == provider) {
                    return a.ops;
                }
                CachedRegistryOps b = cacheB;
                if (b != null && b.provider == provider) {
                    return b.ops;
                }
                try {
                    Object wrapped = createContextMh.invokeExact(provider, javaOps);
                    if (wrapped == null || !opsCls.isInstance(wrapped)) {
                        return null;
                    }
                    cacheB = a;
                    cacheA = new CachedRegistryOps(provider, wrapped);
                    return wrapped;
                } catch (Error err) {
                    throw err;
                } catch (Throwable t) {
                    warn(diag, "comp.dfu.registry_ops",
                            "Failed creating RegistryOps from HolderLookup.Provider: " + t);
                    return null;
                }
            }
        }

        Object decode(Object componentType, String keyId, Tag tag, HostDiagRing diag) {
            if (componentType == null || tag == null) {
                return null;
            }
            Object javaInput = tagToJavaForDfu(keyId, tag, 0, new int[1]);
            if (javaInput == null) {
                return null;
            }
            try {
                Object codec = codecGetterMh.invokeExact(componentType);
                if (codec == null) {
                    return null;
                }
                Object ops = javaOpsInstance;
                Object secondaryOps = null;
                if (isEnchantmentsKey(keyId) && registryOpsResolver != null) {
                    Object[] sec = new Object[1];
                    Object regOps = registryOpsResolver.resolveOps(javaOpsInstance, diag, sec);
                    if (regOps != null) {
                        ops = regOps;
                        secondaryOps = sec[0];
                    }
                }
                Object dr = parseMh.invokeExact(codec, ops, javaInput);
                Optional<?> opt = dr == null ? Optional.empty() : (Optional<?>) resultMh.invokeExact(dr);
                if (opt != null && opt.isPresent()) {
                    return opt.get();
                }
                if (secondaryOps != null) {
                    Object dr2 = parseMh.invokeExact(codec, secondaryOps, javaInput);
                    Optional<?> opt2 = dr2 == null ? Optional.empty() : (Optional<?>) resultMh.invokeExact(dr2);
                    if (opt2 != null && opt2.isPresent()) {
                        return opt2.get();
                    }
                }
                warn(diag, "comp.dfu.decode_err", "DataComponentType.codec().parse rejected '" + keyId + "': " + dr);
                return null;
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                warn(diag, "comp.dfu.decode_ex", "DataComponentType.codec().parse threw for '" + keyId + "': " + t);
                return null;
            }
        }

        Tag encode(Object componentType, String keyId, Object value, HostDiagRing diag) {
            return encode(componentType, keyId, value, diag,
                    NbtBudget.forMaxBytes(ComponentInternBridge.MAX_PATCH_BYTES));
        }

        Tag encode(Object componentType, String keyId, Object value, HostDiagRing diag, NbtBudget budget) {
            if (componentType == null || value == null) {
                return null;
            }
            try {
                Object codec = codecGetterMh.invokeExact(componentType);
                if (codec == null) {
                    return null;
                }
                Object ops = javaOpsInstance;
                Object secondaryOps = null;
                if (isEnchantmentsKey(keyId) && registryOpsResolver != null) {
                    Object[] sec = new Object[1];
                    Object regOps = registryOpsResolver.resolveOps(javaOpsInstance, diag, sec);
                    if (regOps != null) {
                        ops = regOps;
                        secondaryOps = sec[0];
                    }
                }
                Object dr = encodeStartMh.invokeExact(codec, ops, value);
                Optional<?> opt = dr == null ? Optional.empty() : (Optional<?>) resultMh.invokeExact(dr);
                if ((opt == null || !opt.isPresent()) && secondaryOps != null) {
                    Object dr2 = encodeStartMh.invokeExact(codec, secondaryOps, value);
                    opt = dr2 == null ? Optional.empty() : (Optional<?>) resultMh.invokeExact(dr2);
                }
                if (opt == null || !opt.isPresent()) {
                    return null;
                }
                return dfuJavaToTag(opt.get(), 0, budget);
            } catch (Error err) {
                throw err;
            } catch (Throwable t) {
                warn(diag, "comp.dfu.encode_ex", "DataComponentType.codec().encodeStart threw for '" + keyId + "': " + t);
                return null;
            }
        }

        private static boolean isUnitMarkerComponent(String keyId) {
            return ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)
                    || "minecraft:hide_tooltip".equals(keyId)
                    || "minecraft:hide_additional_tooltip".equals(keyId)
                    || "minecraft:intangible_projectile".equals(keyId)
                    || "minecraft:creative_slot_lock".equals(keyId)
                    || "minecraft:glider".equals(keyId)
                    || "minecraft:fire_resistant".equals(keyId);
        }

        private static Object tagToJavaForDfu(String keyId, Tag tag, int depth, int[] nodes) {
            if (tag == null || depth > JavaNbtMutf8.DEFAULT_MAX_DEPTH
                    || ++nodes[0] > JavaNbtMutf8.DEFAULT_MAX_NODES) {
                return null;
            }
            if (depth == 0) {
                if ("minecraft:enchantment_glint_override".equals(keyId) && tag instanceof ByteTag) {
                    return Boolean.valueOf(((ByteTag) tag).value() != 0);
                }
                if (isUnitMarkerComponent(keyId) && tag instanceof ByteTag) {
                    return ((ByteTag) tag).value() != 0 ? Collections.<Object, Object>emptyMap() : null;
                }
            }
            switch (tag.tagId()) {
                case JavaNbtMutf8.TAG_END:
                    return null;
                case JavaNbtMutf8.TAG_BYTE:
                    return Byte.valueOf(((ByteTag) tag).value());
                case JavaNbtMutf8.TAG_SHORT:
                    return Short.valueOf(((ShortTag) tag).value());
                case JavaNbtMutf8.TAG_INT:
                    return Integer.valueOf(((IntTag) tag).value());
                case JavaNbtMutf8.TAG_LONG:
                    return Long.valueOf(((LongTag) tag).value());
                case JavaNbtMutf8.TAG_FLOAT:
                    return Float.valueOf(((FloatTag) tag).value());
                case JavaNbtMutf8.TAG_DOUBLE:
                    return Double.valueOf(((DoubleTag) tag).value());
                case JavaNbtMutf8.TAG_STRING:
                    return ((StringTag) tag).value();
                case JavaNbtMutf8.TAG_BYTE_ARRAY:
                    return ByteBuffer.wrap(((ByteArrayTag) tag).value().clone());
                case JavaNbtMutf8.TAG_INT_ARRAY: {
                    int[] arr = ((IntArrayTag) tag).value();
                    List<Integer> list = new ArrayList<Integer>(arr.length);
                    for (int i = 0; i < arr.length; i++) {
                        list.add(Integer.valueOf(arr[i]));
                    }
                    return list;
                }
                case JavaNbtMutf8.TAG_LONG_ARRAY: {
                    long[] arr = ((LongArrayTag) tag).value();
                    List<Long> list = new ArrayList<Long>(arr.length);
                    for (int i = 0; i < arr.length; i++) {
                        list.add(Long.valueOf(arr[i]));
                    }
                    return list;
                }
                case JavaNbtMutf8.TAG_LIST: {
                    ListTag lt = (ListTag) tag;
                    List<Object> out = new ArrayList<Object>(lt.size());
                    for (int i = 0; i < lt.size(); i++) {
                        Object elem = tagToJavaForDfu(null, lt.get(i), depth + 1, nodes);
                        if (elem == null) {
                            return null;
                        }
                        out.add(elem);
                    }
                    return out;
                }
                case JavaNbtMutf8.TAG_COMPOUND: {
                    CompoundTag ct = (CompoundTag) tag;
                    Map<String, Tag> entries = ct.entries();
                    Map<Object, Object> out = new LinkedHashMap<Object, Object>(entries.size());
                    for (Map.Entry<String, Tag> e : entries.entrySet()) {
                        String k = e.getKey();
                        Tag v = e.getValue();
                        Object child;
                        if (depth == 0 && ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)
                                && "show_in_tooltip".equals(k) && v instanceof ByteTag) {
                            child = Boolean.valueOf(((ByteTag) v).value() != 0);
                        } else {
                            child = tagToJavaForDfu(null, v, depth + 1, nodes);
                        }
                        if (child == null) {
                            return null;
                        }
                        out.put(k, child);
                    }
                    return out;
                }
                default:
                    return null;
            }
        }

        static Tag dfuJavaToTag(Object value, int depth, NbtBudget budget) throws NbtFormatException {
            if (value == null) {
                return null;
            }
            if (value instanceof ByteBuffer) {
                budget.chargeNode();
                ByteBuffer dup = ((ByteBuffer) value).slice();
                budget.chargeBytes(4L + dup.remaining());
                byte[] copy = new byte[dup.remaining()];
                dup.get(copy);
                return ByteArrayTag.wrapOwned(copy);
            }
            if (value instanceof IntStream) {
                budget.chargeNode();
                budget.chargeBytes(4L);
                long maxInts = budget.remainingBytes() / 4L;
                int[] arr = ((IntStream) value).limit(maxInts + 1L).toArray();
                if (arr.length > maxInts) {
                    throw new NbtFormatException("Component IntStream exceeds max byte budget " + budget.maxBytes);
                }
                budget.chargeBytes(4L * arr.length);
                return IntArrayTag.wrapOwned(arr);
            }
            if (value instanceof LongStream) {
                budget.chargeNode();
                budget.chargeBytes(4L);
                long maxLongs = budget.remainingBytes() / 8L;
                long[] arr = ((LongStream) value).limit(maxLongs + 1L).toArray();
                if (arr.length > maxLongs) {
                    throw new NbtFormatException("Component LongStream exceeds max byte budget " + budget.maxBytes);
                }
                budget.chargeBytes(8L * arr.length);
                return LongArrayTag.wrapOwned(arr);
            }
            if (value instanceof List<?>) {
                budget.checkContainerDepth(depth);
                budget.chargeNode();
                budget.chargeBytes(5L);
                List<?> src = (List<?>) value;
                if (src.isEmpty()) {
                    return ListTag.empty(JavaNbtMutf8.TAG_END);
                }
                budget.requireChildCapacity(src.size());
                ListTag out = ListTag.empty(JavaNbtMutf8.TAG_END);
                for (int i = 0; i < src.size(); i++) {
                    Tag elem = dfuJavaToTag(src.get(i), depth + 1, budget);
                    if (elem == null || elem.tagId() == JavaNbtMutf8.TAG_END) {
                        return null;
                    }
                    if (!out.isEmpty() && out.elementTag() != elem.tagId()) {
                        return null;
                    }
                    out.add(elem);
                }
                return out;
            }
            if (value instanceof Map<?, ?>) {
                budget.checkContainerDepth(depth);
                budget.chargeNode();
                budget.chargeBytes(1L);
                Map<?, ?> src = (Map<?, ?>) value;
                budget.requireChildCapacity(src.size());
                CompoundTag out = new CompoundTag();
                for (Map.Entry<?, ?> e : src.entrySet()) {
                    if (!(e.getKey() instanceof String)) {
                        return null;
                    }
                    String key = (String) e.getKey();
                    budget.chargeBytes(1L);
                    budget.chargeStringBytes(key, true);
                    Tag child = dfuJavaToTag(e.getValue(), depth + 1, budget);
                    if (child == null || child.tagId() == JavaNbtMutf8.TAG_END) {
                        return null;
                    }
                    out.put(key, child);
                }
                return out;
            }
            return DefaultNbtOpsCodec.javaValueToTag(value, depth, budget);
        }
    }

    /**
     * {@link NbtOpsCodec} delegating component encoding and decoding to caller-supplied
     * {@link MethodHandle}s backed by Minecraft's {@code NbtOps} and binary tag serialization.
     *
     * <p>The {@code encodeToTaggedBytes} handle has signature
     * {@code (Object componentType, Object value) -> byte[]} returning {@code [tagId][payload]}
     * encoded with Java Modified UTF-8; {@code decodeFromTaggedBytes} has signature
     * {@code (Object componentType, byte[] taggedBytes) -> Object}.
     */
    public static final class MethodHandleNbtOpsCodec implements NbtOpsCodec {
        private final ComponentTypeResolver typeResolver;
        private final MethodHandle encodeToTaggedBytesMh;
        private final MethodHandle decodeFromTaggedBytesMh;
        private final HostDiagRing diag;

        /** Creates an {@code NbtOpsCodec} from {@link MethodHandle}s and a {@link ComponentTypeResolver}. */
        public MethodHandleNbtOpsCodec(
                ComponentTypeResolver typeResolver,
                MethodHandle encodeToTaggedBytesMh,
                MethodHandle decodeFromTaggedBytesMh,
                HostDiagRing diag) {
            this.typeResolver = Objects.requireNonNull(typeResolver, "typeResolver");
            this.encodeToTaggedBytesMh = Objects.requireNonNull(encodeToTaggedBytesMh, "encodeToTaggedBytesMh")
                    .asType(MethodType.methodType(byte[].class, Object.class, Object.class));
            this.decodeFromTaggedBytesMh = Objects.requireNonNull(decodeFromTaggedBytesMh, "decodeFromTaggedBytesMh")
                    .asType(MethodType.methodType(Object.class, Object.class, byte[].class));
            this.diag = diag;
        }

        @Override
        public Tag encodeToNbt(String keyId, Object value) throws IOException {
            Object type = typeResolver.typeForKey(keyId);
            if (type == null || value == null) {
                return null;
            }
            byte[] tagged;
            try {
                tagged = (byte[]) encodeToTaggedBytesMh.invokeExact(type, value);
            } catch (Error err) {
                throw err;
            } catch (IOException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.nbtops.encode", t);
            }
            if (tagged == null || tagged.length == 0) {
                return null;
            }
            if (tagged.length > ComponentInternBridge.MAX_PATCH_BYTES) {
                warn(diag, "comp.nbtops.size",
                        "Encoded tagged NBT for '" + keyId + "' exceeds MAX_PATCH_BYTES: " + tagged.length);
                return null;
            }
            return JavaNbtMutf8.readTagged(
                    tagged, 0, tagged.length,
                    JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
        }

        @Override
        public Object decodeFromNbt(String keyId, Tag tag) throws IOException {
            Object type = typeResolver.typeForKey(keyId);
            if (type == null || tag == null) {
                return null;
            }
            byte[] tagged = JavaNbtMutf8.writeTagged(tag, true);
            try {
                return decodeFromTaggedBytesMh.invokeExact(type, tagged);
            } catch (Error err) {
                throw err;
            } catch (IOException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                throw ex;
            } catch (Throwable t) {
                throw handleInvokeFailure(diag, "comp.nbtops.decode", t);
            }
        }
    }

    /**
     * Immutable Minecraft {@code 1.21.1}/{@code 26.1.2} item stack representation
     * holding explicit {@code DataComponentPatch} entries (where {@link Optional#empty()}
     * marks a {@code !removed} tombstone) and/or live host {@code DataComponentPatch}
     * and {@code ItemStack} references.
     */
    public static final class ModernStack {
        private final long itemHash;
        private final int count;
        private final Map<String, Optional<Object>> patchEntries;
        private final boolean entriesLoaded;
        private final Object hostPatch;
        private final Object hostStack;

        private ModernStack(
                long itemHash,
                int count,
                Map<String, Optional<Object>> patchEntries,
                boolean entriesLoaded,
                Object hostPatch,
                Object hostStack) {
            this.itemHash = itemHash;
            this.count = count;
            this.patchEntries = patchEntries;
            this.entriesLoaded = entriesLoaded;
            this.hostPatch = hostPatch;
            this.hostStack = hostStack;
        }

        /** Creates a modern stack snapshot copying {@code patchEntries} (preserving insertion order). */
        public ModernStack(long itemHash, int count, Map<String, Optional<Object>> patchEntries) {
            this(itemHash, count, copyPatchMap(patchEntries), true, null, null);
        }

        /** Creates a modern stack with an empty component patch. */
        public static ModernStack empty(long itemHash, int count) {
            return new ModernStack(itemHash, count, Collections.<String, Optional<Object>>emptyMap(), true, null, null);
        }

        /** Creates a modern stack from explicit {@code (keyId, Optional<value>)} patch entries. */
        public static ModernStack ofEntries(long itemHash, int count, Map<String, Optional<Object>> patchEntries) {
            return new ModernStack(itemHash, count, patchEntries);
        }

        /** Creates a modern stack backed by a live host {@code DataComponentPatch} object. */
        public static ModernStack ofHostPatch(long itemHash, int count, Object hostPatch) {
            return new ModernStack(
                    itemHash, count, Collections.<String, Optional<Object>>emptyMap(),
                    hostPatch == null, hostPatch, null);
        }

        /** Creates a modern stack backed by a live host {@code ItemStack} object. */
        public static ModernStack ofHostStack(long itemHash, int count, Object hostStack) {
            return new ModernStack(
                    itemHash, count, Collections.<String, Optional<Object>>emptyMap(),
                    hostStack == null, null, hostStack);
        }

        static ModernStack decoded(
                long itemHash,
                int count,
                Map<String, Optional<Object>> ownedEntries,
                Object hostPatch,
                Object hostStack) {
            Map<String, Optional<Object>> view = ownedEntries.isEmpty()
                    ? Collections.<String, Optional<Object>>emptyMap()
                    : Collections.unmodifiableMap(ownedEntries);
            return new ModernStack(itemHash, count, view, true, hostPatch, hostStack);
        }

        /** Returns the canonical {@code xxh64} item identifier hash. */
        public long itemHash() {
            return itemHash;
        }

        /** Returns the stack count. */
        public int count() {
            return count;
        }

        /** Returns an unmodifiable view of the patch entries ({@link Optional#empty()} = removed tombstone). */
        public Map<String, Optional<Object>> patchEntries() {
            return patchEntries;
        }

        /** Returns {@code true} when {@link #patchEntries()} has been populated. */
        public boolean hasPatchEntries() {
            return entriesLoaded;
        }

        /** Returns the live host {@code DataComponentPatch}, or {@code null} if none is attached. */
        public Object hostPatch() {
            return hostPatch;
        }

        /** Returns the live host {@code ItemStack}, or {@code null} if none is attached. */
        public Object hostStack() {
            return hostStack;
        }

        /**
         * Returns the patch entry for {@code keyId}: {@code null} when absent from the patch,
         * {@link Optional#empty()} when explicitly removed, or {@code Optional.of(value)} when present.
         */
        public Optional<Object> getEntry(String keyId) {
            return patchEntries.get(keyId);
        }

        /** Returns {@code true} when {@code keyId} is explicitly marked removed ({@link Optional#empty()}). */
        public boolean isRemoved(String keyId) {
            Optional<Object> opt = patchEntries.get(keyId);
            return opt != null && !opt.isPresent();
        }

        /** Returns {@code true} when {@code keyId} is present with a non-empty value. */
        public boolean isPresent(String keyId) {
            Optional<Object> opt = patchEntries.get(keyId);
            return opt != null && opt.isPresent();
        }

        /** Returns {@code true} when entries are loaded and contain zero mutations. */
        public boolean isEmptyPatch() {
            return entriesLoaded && patchEntries.isEmpty();
        }

        private static Map<String, Optional<Object>> copyPatchMap(Map<String, Optional<Object>> src) {
            if (src == null || src.isEmpty()) {
                return Collections.emptyMap();
            }
            Map<String, Optional<Object>> copy = new LinkedHashMap<String, Optional<Object>>(src.size());
            for (Map.Entry<String, Optional<Object>> e : src.entrySet()) {
                String k = Objects.requireNonNull(e.getKey(), "patchEntries key");
                Optional<Object> v = Objects.requireNonNull(e.getValue(), "patchEntries[" + k + "]");
                copy.put(k, v);
            }
            return Collections.unmodifiableMap(copy);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ModernStack)) {
                return false;
            }
            ModernStack other = (ModernStack) o;
            if (itemHash != other.itemHash || count != other.count || entriesLoaded != other.entriesLoaded) {
                return false;
            }
            if (!Objects.equals(hostPatch, other.hostPatch) || !Objects.equals(hostStack, other.hostStack)) {
                return false;
            }
            if (patchEntries.size() != other.patchEntries.size()) {
                return false;
            }
            for (Map.Entry<String, Optional<Object>> e : patchEntries.entrySet()) {
                if (!other.patchEntries.containsKey(e.getKey())) {
                    return false;
                }
                Optional<Object> a = e.getValue();
                Optional<Object> b = other.patchEntries.get(e.getKey());
                if (a.isPresent() != b.isPresent()) {
                    return false;
                }
                if (a.isPresent() && !Objects.deepEquals(a.get(), b.get())) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(itemHash);
            h = 31 * h + count;
            h = 31 * h + (entriesLoaded ? 1 : 0);
            int entriesHash = 0;
            for (Map.Entry<String, Optional<Object>> e : patchEntries.entrySet()) {
                Optional<Object> opt = e.getValue();
                int vh = (opt != null && opt.isPresent()) ? deepValueHashCode(opt.get()) : 0;
                entriesHash += e.getKey().hashCode() ^ vh;
            }
            h = 31 * h + entriesHash;
            h = 31 * h + Objects.hashCode(hostPatch);
            h = 31 * h + Objects.hashCode(hostStack);
            return h;
        }

        private static int deepValueHashCode(Object v) {
            if (v instanceof byte[]) return Arrays.hashCode((byte[]) v);
            if (v instanceof short[]) return Arrays.hashCode((short[]) v);
            if (v instanceof int[]) return Arrays.hashCode((int[]) v);
            if (v instanceof long[]) return Arrays.hashCode((long[]) v);
            if (v instanceof char[]) return Arrays.hashCode((char[]) v);
            if (v instanceof float[]) return Arrays.hashCode((float[]) v);
            if (v instanceof double[]) return Arrays.hashCode((double[]) v);
            if (v instanceof boolean[]) return Arrays.hashCode((boolean[]) v);
            if (v instanceof Object[]) return Arrays.deepHashCode((Object[]) v);
            return Objects.hashCode(v);
        }

        @Override
        public String toString() {
            return "ModernStack(item=0x" + Long.toHexString(itemHash)
                    + ", count=" + count + ", entries=" + patchEntries.size() + ")";
        }
    }

    /**
     * Modern {@code 1.21.1}/{@code 26.1.2} serializer converting {@code DataComponentPatch}
     * entries (including {@link Optional#empty()} {@code !removed} tombstones via
     * {@link ComponentInternBridge#ENTRY_FLAG_REMOVED}) to and from canonical {@code "MCP1"}
     * bytes using a pluggable {@link NbtOpsCodec} and optional {@link HostPatchBridge}.
     */
    public static final class ModernComponentSerializer implements StackSerializer<ModernStack> {
        /** Shared instance using {@link NbtOpsCodec#DEFAULT} with no {@link HostPatchBridge}. */
        public static final ModernComponentSerializer INSTANCE =
                new ModernComponentSerializer(NbtOpsCodec.DEFAULT, null, null);

        private final NbtOpsCodec nbtOpsCodec;
        private final HostPatchBridge patchBridge;
        private final HostDiagRing diag;

        /** Creates a serializer using {@link NbtOpsCodec#DEFAULT}. */
        public ModernComponentSerializer() {
            this(NbtOpsCodec.DEFAULT, null, null);
        }

        /** Creates a serializer using {@code nbtOpsCodec} and no host patch bridge. */
        public ModernComponentSerializer(NbtOpsCodec nbtOpsCodec) {
            this(nbtOpsCodec, null, null);
        }

        /** Creates a serializer using {@code nbtOpsCodec} and an optional {@code patchBridge}. */
        public ModernComponentSerializer(NbtOpsCodec nbtOpsCodec, HostPatchBridge patchBridge) {
            this(nbtOpsCodec, patchBridge, null);
        }

        /** Creates a serializer using {@code nbtOpsCodec}, optional {@code patchBridge}, and optional {@code diag}. */
        public ModernComponentSerializer(
                NbtOpsCodec nbtOpsCodec, HostPatchBridge patchBridge, HostDiagRing diag) {
            this.nbtOpsCodec = Objects.requireNonNull(nbtOpsCodec, "nbtOpsCodec");
            this.patchBridge = patchBridge;
            this.diag = diag;
        }

        /**
         * Encodes {@code entries} (with {@link Optional#empty()} tombstones mapped to
         * {@link ComponentInternBridge#ENTRY_FLAG_REMOVED}) into canonical {@code "MCP1"} bytes.
         */
        public byte[] encodeEntries(Map<String, Optional<Object>> entries) {
            if (entries == null || entries.isEmpty()) {
                return ComponentInternBridge.emptyPatchBytes();
            }
            if (entries.size() > ComponentInternBridge.MAX_PATCH_ENTRIES) {
                throw new IllegalArgumentException(
                        "Modern component patch exceeds MAX_PATCH_ENTRIES: " + entries.size());
            }
            int remainingBytes = ComponentInternBridge.MAX_PATCH_BYTES - ComponentInternBridge.PATCH_HEADER_BYTES;
            List<ComponentEntry> out = new ArrayList<ComponentEntry>(entries.size());
            for (Map.Entry<String, Optional<Object>> e : entries.entrySet()) {
                String keyId = e.getKey();
                if (keyId == null || keyId.isEmpty()) {
                    throw new IllegalArgumentException("Component key must be non-null and non-empty");
                }
                int keyBytes = boundedUtf8Length(keyId, ComponentInternBridge.MAX_KEY_BYTES);
                if (keyBytes < 0) {
                    throw new IllegalArgumentException("Component key exceeds MAX_KEY_BYTES: " + keyId.length());
                }
                int entryOverhead = ComponentInternBridge.PATCH_ENTRY_HEADER_BYTES + keyBytes;
                if (entryOverhead > remainingBytes) {
                    throw new IllegalArgumentException("Encoded modern component patch exceeds MAX_PATCH_BYTES");
                }
                remainingBytes -= entryOverhead;
                Optional<Object> opt = e.getValue();
                if (opt == null || !opt.isPresent()) {
                    out.add(ComponentEntry.removed(keyId));
                } else {
                    Object rawVal = opt.get();
                    byte[] payload = encodeValuePayload(keyId, rawVal, remainingBytes);
                    if (payload == null) {
                        throw new IllegalArgumentException(
                                "Failed to encode component '" + keyId + "' value of type "
                                        + rawVal.getClass().getName());
                    }
                    if (payload.length > remainingBytes) {
                        throw new IllegalArgumentException("Encoded modern component patch exceeds MAX_PATCH_BYTES");
                    }
                    remainingBytes -= payload.length;
                    out.add(ComponentEntry.present(keyId, payload));
                }
            }
            byte[] encoded = ComponentInternBridge.encodePatchChecked(out);
            if (encoded == null) {
                throw new IllegalArgumentException("Encoded modern component patch exceeds MCP1 bounds or UTF-8");
            }
            return encoded;
        }

        /** Decodes canonical {@code "MCP1"} bytes into an ordered entry map, or returns {@code null} on failure. */
        public Map<String, Optional<Object>> decodeEntries(byte[] canonicalMcp1) {
            if (canonicalMcp1 == null) {
                return null;
            }
            List<ComponentEntry> entries =
                    ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
            if (entries == null) {
                warn(diag, "comp.modern.bad_mcp1", "Rejected non-canonical MCP1 while decoding modern stack");
                return null;
            }
            Map<String, Optional<Object>> out = new LinkedHashMap<String, Optional<Object>>(entries.size());
            for (int i = 0; i < entries.size(); i++) {
                ComponentEntry e = entries.get(i);
                String keyId = e.keyId();
                if (e.isRemoved()) {
                    out.put(keyId, Optional.<Object>empty());
                } else {
                    Object decoded = decodeValuePayload(keyId, e.payload());
                    if (decoded == null) {
                        warn(diag, "comp.modern.bad_payload",
                                "Failed to decode payload for component '" + keyId + "'");
                        return null;
                    }
                    out.put(keyId, Optional.of(decoded));
                }
            }
            return out;
        }

        @Override
        public byte[] encodeComponents(ModernStack stack) {
            if (stack == null) {
                return ComponentInternBridge.emptyPatchBytes();
            }
            if (stack.hostStack() != null || stack.hostPatch() != null) {
                if (patchBridge != null) {
                    Object patch = stack.hostPatch();
                    if (patch == null) {
                        patch = patchBridge.getComponentsPatch(stack.hostStack());
                    }
                    if (patch == null || patchBridge.isPatchEmpty(patch)) {
                        return ComponentInternBridge.emptyPatchBytes();
                    }
                    return encodeEntries(patchBridge.readPatchEntries(patch));
                }
                if (!stack.hasPatchEntries()) {
                    throw new IllegalStateException(
                            "HostPatchBridge is required to encode a host-backed ModernStack");
                }
            }
            return encodeEntries(stack.patchEntries());
        }

        @Override
        public ModernStack decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) {
            Map<String, Optional<Object>> entries = decodeEntries(canonicalMcp1);
            if (entries == null) {
                return null;
            }
            Object hostPatch = null;
            Object hostStack = null;
            if (patchBridge != null) {
                Map<String, Optional<Object>> hostEntries = convertEntriesForHostPatch(entries);
                if (hostEntries == null) {
                    return null;
                }
                try {
                    hostPatch = patchBridge.buildPatch(hostEntries);
                    hostStack = patchBridge.createStack(itemHash, count, hostPatch);
                } catch (RuntimeException ex) {
                    warn(diag, "comp.modern.host_build",
                            "Failed to build host DataComponentPatch/ItemStack: " + ex.getMessage());
                    return null;
                }
                entries = hostEntries;
            }
            return ModernStack.decoded(itemHash, count, entries, hostPatch, hostStack);
        }

        private byte[] encodeValuePayload(String keyId, Object value, int maxPayloadBytes) {
            if (maxPayloadBytes < 0) {
                return null;
            }
            if (value instanceof RawPayload) {
                RawPayload rp = (RawPayload) value;
                return rp.length() > maxPayloadBytes ? null : rp.bytes();
            }
            if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
                    || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId)) {
                byte[] direct = tryEncodeEnchantmentEntryList(value);
                if (direct != null) {
                    return direct.length > maxPayloadBytes ? null : direct;
                }
            }
            if (ComponentInternBridge.KEY_ENERGY.equals(keyId) && value instanceof EnergyValue) {
                if (maxPayloadBytes < ENERGY_TYPED_BYTES) {
                    return null;
                }
                EnergyValue ev = (EnergyValue) value;
                return encodeEnergyTyped(ev.nbtTag(), ev.rawBits());
            }
            if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId)
                    && nbtOpsCodec == NbtOpsCodec.DEFAULT
                    && (value instanceof String || value instanceof StringTag)) {
                String name = (value instanceof String) ? (String) value : ((StringTag) value).value();
                if (boundedUtf8Length(name, maxPayloadBytes) < 0) {
                    return null;
                }
                return encodeCustomNamePayload(name);
            }

            NbtBudget budget = NbtBudget.forMaxBytes(maxPayloadBytes);
            boolean tagBudgeted = false;
            Tag tag;
            try {
                if (nbtOpsCodec == NbtOpsCodec.DEFAULT) {
                    tag = DefaultNbtOpsCodec.javaValueToTag(value, 0, budget);
                    if (tag != null) {
                        tagBudgeted = true;
                    } else if (patchBridge instanceof SymbolTablePatchBridge) {
                        budget = NbtBudget.forMaxBytes(maxPayloadBytes);
                        tag = ((SymbolTablePatchBridge) patchBridge).encodeHostValue(keyId, value, budget);
                        tagBudgeted = (tag != null);
                    }
                } else {
                    tag = nbtOpsCodec.encodeToNbt(keyId, value);
                }
            } catch (IOException e) {
                warn(diag, "comp.modern.encode_io", "NbtOpsCodec failed for '" + keyId + "': " + e.getMessage());
                return null;
            }
            if (tag == null) {
                return null;
            }
            if (!tagBudgeted) {
                if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId) && tag.tagId() == JavaNbtMutf8.TAG_STRING) {
                    if (boundedUtf8Length(((StringTag) tag).value(), maxPayloadBytes) < 0) {
                        return null;
                    }
                } else {
                    try {
                        chargeTagTree(tag, 0, budget);
                    } catch (NbtFormatException e) {
                        warn(diag, "comp.modern.encode_budget",
                                "Component '" + keyId + "' exceeds NBT budget: " + e.getMessage());
                        return null;
                    }
                }
            }

            if (ComponentInternBridge.KEY_DAMAGE.equals(keyId)) {
                return tag.tagId() == JavaNbtMutf8.TAG_INT
                        ? ComponentInternBridge.encodeI32Payload(((IntTag) tag).value())
                        : null;
            }
            if (ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)) {
                if (tag.tagId() == JavaNbtMutf8.TAG_BYTE) {
                    return ComponentInternBridge.encodeBoolPayload(((ByteTag) tag).value() != 0);
                }
                if (tag.tagId() == JavaNbtMutf8.TAG_COMPOUND) {
                    CompoundTag c = (CompoundTag) tag;
                    if (c.isEmpty()) {
                        return ComponentInternBridge.encodeBoolPayload(true);
                    }
                    return encodeCompoundCanonicalBudgetedOrNull(c, budget, diag);
                }
                return null;
            }
            if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId)) {
                return tag.tagId() == JavaNbtMutf8.TAG_STRING
                        ? encodeCustomNamePayload(((StringTag) tag).value())
                        : null;
            }
            if (ComponentInternBridge.KEY_LORE.equals(keyId)) {
                return tag.tagId() == JavaNbtMutf8.TAG_LIST ? tryParseLegacyLoreList((ListTag) tag) : null;
            }
            if (ComponentInternBridge.KEY_DYED_COLOR.equals(keyId)) {
                if (tag.tagId() == JavaNbtMutf8.TAG_INT) {
                    return ComponentInternBridge.encodeI32Payload(((IntTag) tag).value());
                }
                if (tag.tagId() == JavaNbtMutf8.TAG_COMPOUND) {
                    CompoundTag c = (CompoundTag) tag;
                    if (c.isEmpty()) {
                        return null;
                    }
                    return encodeCompoundCanonicalBudgetedOrNull(c, budget, diag);
                }
                return null;
            }
            if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
                    || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId)) {
                return encodeModernEnchantmentsTag(tag);
            }
            if (ComponentInternBridge.KEY_ENERGY.equals(keyId)) {
                return encodeEnergyFromTag(tag);
            }
            if (ComponentInternBridge.KEY_FLUID.equals(keyId)
                    || ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(keyId)
                    || ComponentInternBridge.KEY_CUSTOM_DATA.equals(keyId)) {
                return tag.tagId() == JavaNbtMutf8.TAG_COMPOUND
                        ? encodeCompoundCanonicalBudgetedOrNull((CompoundTag) tag, budget, diag)
                        : null;
            }

            // All other modern components: canonical named compound for TAG_COMPOUND, tagged NBT otherwise.
            if (tag.tagId() == JavaNbtMutf8.TAG_COMPOUND) {
                return encodeCompoundCanonicalBudgetedOrNull((CompoundTag) tag, budget, diag);
            }
            if (budget.remainingBytes() < 1L) {
                warn(diag, "comp.modern.encode_tag", "Tagged NBT for '" + keyId + "' exceeds max byte budget");
                return null;
            }
            try {
                return JavaNbtMutf8.writeTagged(tag, true);
            } catch (NbtFormatException e) {
                warn(diag, "comp.modern.encode_tag", "Failed encoding tagged NBT for '" + keyId + "': " + e.getMessage());
                return null;
            }
        }

        private Object decodeValuePayload(String keyId, byte[] pl) {
            Tag tag;
            if (ComponentInternBridge.KEY_DAMAGE.equals(keyId)) {
                Integer v = ComponentInternBridge.decodeI32Payload(pl);
                tag = v == null ? null : IntTag.of(v.intValue());
            } else if (ComponentInternBridge.KEY_UNBREAKABLE.equals(keyId)) {
                Boolean v = ComponentInternBridge.decodeBoolPayload(pl);
                if (v != null) {
                    tag = ByteTag.of(v.booleanValue());
                } else if (pl.length > 1 && (pl[0] & 0xFF) == JavaNbtMutf8.TAG_COMPOUND) {
                    tag = decodeCompoundBoundedOrNull(pl, diag, keyId);
                } else {
                    tag = null;
                }
            } else if (ComponentInternBridge.KEY_CUSTOM_NAME.equals(keyId)) {
                String s = decodeCustomNamePayload(pl);
                tag = s == null ? null : StringTag.of(s);
            } else if (ComponentInternBridge.KEY_LORE.equals(keyId)) {
                List<String> lines = ComponentInternBridge.decodeLorePayload(pl);
                if (lines == null) {
                    tag = null;
                } else {
                    ListTag list = ListTag.empty(JavaNbtMutf8.TAG_STRING);
                    for (int i = 0; i < lines.size(); i++) {
                        list.add(StringTag.of(lines.get(i)));
                    }
                    tag = list;
                }
            } else if (ComponentInternBridge.KEY_DYED_COLOR.equals(keyId)) {
                if (pl.length == 4) {
                    tag = IntTag.of(ComponentInternBridge.getI32Le(pl, 0));
                } else if (pl.length > 4 && (pl[0] & 0xFF) == JavaNbtMutf8.TAG_COMPOUND) {
                    tag = decodeCompoundBoundedOrNull(pl, diag, keyId);
                } else {
                    tag = null;
                }
            } else if (ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
                    || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId)) {
                List<EnchantmentEntry> items = ComponentInternBridge.decodeEnchantmentsPayload(pl);
                if (items == null) {
                    tag = null;
                } else {
                    ListTag list = ListTag.empty(JavaNbtMutf8.TAG_COMPOUND);
                    for (int i = 0; i < items.size(); i++) {
                        EnchantmentEntry item = items.get(i);
                        CompoundTag elem = new CompoundTag();
                        if (item.isNamed()) {
                            elem.putString("id", item.namedId());
                        } else {
                            elem.putInt("id", item.numericId());
                        }
                        elem.putInt("lvl", item.level());
                        list.add(elem);
                    }
                    tag = list;
                }
            } else if (ComponentInternBridge.KEY_ENERGY.equals(keyId)) {
                EnergyValue ev = decodeEnergyTyped(pl);
                tag = ev == null ? null : ev.toTag();
            } else if (ComponentInternBridge.KEY_FLUID.equals(keyId)
                    || ComponentInternBridge.KEY_BLOCK_ENTITY_DATA.equals(keyId)
                    || ComponentInternBridge.KEY_CUSTOM_DATA.equals(keyId)) {
                tag = decodeCompoundBoundedOrNull(pl, diag, keyId);
            } else {
                // Unknown/custom component key: decode canonical NBT when valid, else keep raw bytes verbatim.
                Tag parsed = tryDecodeUnknownNbt(pl);
                if (parsed == null) {
                    return RawPayload.of(pl);
                }
                tag = parsed;
            }

            if (tag == null) {
                return null;
            }
            try {
                return nbtOpsCodec.decodeFromNbt(keyId, tag);
            } catch (IOException e) {
                warn(diag, "comp.modern.decode_io", "NbtOpsCodec failed for '" + keyId + "': " + e.getMessage());
                return null;
            }
        }

        private Map<String, Optional<Object>> convertEntriesForHostPatch(Map<String, Optional<Object>> entries) {
            if (entries.isEmpty()) {
                return entries;
            }
            Map<String, Optional<Object>> out = new LinkedHashMap<String, Optional<Object>>(entries.size());
            for (Map.Entry<String, Optional<Object>> e : entries.entrySet()) {
                String keyId = e.getKey();
                Optional<Object> opt = e.getValue();
                if (opt == null || !opt.isPresent()) {
                    out.put(keyId, Optional.<Object>empty());
                    continue;
                }
                Object val = opt.get();
                if (val instanceof RawPayload) {
                    warn(diag, "comp.modern.host_decode",
                            "Refusing to pass RawPayload for '" + keyId + "' into host DataComponentPatch");
                    return null;
                }
                if (val instanceof Tag) {
                    if (nbtOpsCodec != NbtOpsCodec.DEFAULT) {
                        warn(diag, "comp.modern.host_decode",
                                "Refusing to pass Marrow " + val.getClass().getSimpleName()
                                        + " for '" + keyId + "' into host DataComponentPatch");
                        return null;
                    }
                    Object converted = convertDefaultTagForHost(keyId, (Tag) val);
                    if (converted == null || converted instanceof Tag || converted instanceof RawPayload) {
                        warn(diag, "comp.modern.host_decode",
                                "Cannot decode '" + keyId + "' (" + val.getClass().getSimpleName()
                                        + ") into host DataComponentPatch value; failing closed");
                        return null;
                    }
                    out.put(keyId, Optional.of(converted));
                } else {
                    out.put(keyId, opt);
                }
            }
            return out;
        }

        private Object convertDefaultTagForHost(String keyId, Tag tag) {
            if (patchBridge instanceof SymbolTablePatchBridge) {
                SymbolTablePatchBridge stBridge = (SymbolTablePatchBridge) patchBridge;
                if (stBridge.hasDfuCodec()) {
                    return stBridge.decodeHostTag(keyId, tag);
                }
                return decodeKnownScalarForHost(keyId, tag, !stBridge.isModern26());
            }
            return decodeKnownScalarForHost(keyId, tag, true);
        }

        private static Object decodeKnownScalarForHost(String keyId, Tag tag, boolean allowOminousBottleInt) {
            if (ComponentInternBridge.KEY_DAMAGE.equals(keyId)
                    || "minecraft:repair_cost".equals(keyId)) {
                if (!(tag instanceof IntTag)) {
                    return null;
                }
                int v = ((IntTag) tag).value();
                return v >= 0 ? Integer.valueOf(v) : null;
            }
            if (ComponentInternBridge.KEY_MAX_DAMAGE.equals(keyId)) {
                if (!(tag instanceof IntTag)) {
                    return null;
                }
                int v = ((IntTag) tag).value();
                return v >= 1 ? Integer.valueOf(v) : null;
            }
            if ("minecraft:max_stack_size".equals(keyId)) {
                if (!(tag instanceof IntTag)) {
                    return null;
                }
                int v = ((IntTag) tag).value();
                return (v >= 1 && v <= 99) ? Integer.valueOf(v) : null;
            }
            if ("minecraft:additional_trade_cost".equals(keyId)) {
                return (tag instanceof IntTag) ? Integer.valueOf(((IntTag) tag).value()) : null;
            }
            if ("minecraft:ominous_bottle_amplifier".equals(keyId)) {
                if (!allowOminousBottleInt || !(tag instanceof IntTag)) {
                    return null;
                }
                int v = ((IntTag) tag).value();
                return (v >= 0 && v <= 4) ? Integer.valueOf(v) : null;
            }
            if ("minecraft:enchantment_glint_override".equals(keyId)) {
                return (tag instanceof ByteTag) ? Boolean.valueOf(((ByteTag) tag).value() != 0) : null;
            }
            if ("minecraft:minimum_attack_charge".equals(keyId)) {
                if (!(tag instanceof FloatTag)) {
                    return null;
                }
                float v = ((FloatTag) tag).value();
                return (Float.isFinite(v) && v >= 0.0f && v <= 1.0f) ? Float.valueOf(v) : null;
            }
            if ("minecraft:potion_duration_scale".equals(keyId)) {
                if (!(tag instanceof FloatTag)) {
                    return null;
                }
                float v = ((FloatTag) tag).value();
                return (Float.isFinite(v) && v >= 0.0f) ? Float.valueOf(v) : null;
            }
            return null;
        }

        private static Tag tryDecodeUnknownNbt(byte[] pl) {
            if (pl == null || pl.length == 0) {
                return null;
            }
            int first = pl[0] & 0xFF;
            if (first > JavaNbtMutf8.TAG_LONG_ARRAY) {
                return null;
            }
            try {
                if (first == JavaNbtMutf8.TAG_COMPOUND) {
                    return JavaNbtMutf8.readNamedCompound(
                            pl, 0, pl.length,
                            JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
                }
                if (first == JavaNbtMutf8.TAG_END) {
                    return pl.length == 1 ? EndTag.INSTANCE : null;
                }
                return JavaNbtMutf8.readTagged(
                        pl, 0, pl.length,
                        JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
            } catch (NbtFormatException notNbt) {
                return null;
            }
        }

        private static byte[] tryEncodeEnchantmentEntryList(Object value) {
            if (!(value instanceof List<?>)) {
                return null;
            }
            List<?> list = (List<?>) value;
            if (list.isEmpty()) {
                return ComponentInternBridge.encodeEnchantmentsPayload(
                        Collections.<EnchantmentEntry>emptyList());
            }
            if (list.size() > ComponentInternBridge.MAX_ENCHANTMENTS) {
                return null;
            }
            List<EnchantmentEntry> typed = new ArrayList<EnchantmentEntry>(list.size());
            for (int i = 0; i < list.size(); i++) {
                Object elem = list.get(i);
                if (!(elem instanceof EnchantmentEntry)) {
                    return null;
                }
                typed.add((EnchantmentEntry) elem);
            }
            return ComponentInternBridge.encodeEnchantmentsPayload(typed);
        }

        private static byte[] encodeModernEnchantmentsTag(Tag tag) {
            if (tag.tagId() == JavaNbtMutf8.TAG_LIST) {
                return tryParseLegacyEnchList(tag);
            }
            if (tag.tagId() != JavaNbtMutf8.TAG_COMPOUND) {
                return null;
            }
            CompoundTag c = (CompoundTag) tag;
            if (c.isEmpty()) {
                return ComponentInternBridge.encodeEnchantmentsPayload(
                        Collections.<EnchantmentEntry>emptyList());
            }
            CompoundTag levelsCompound;
            Tag maybeLevels = c.get("levels");
            if (maybeLevels instanceof CompoundTag) {
                if (c.size() == 1) {
                    levelsCompound = (CompoundTag) maybeLevels;
                } else if (c.size() == 2) {
                    Tag show = c.get("show_in_tooltip");
                    if (show instanceof ByteTag && ((ByteTag) show).value() != 0) {
                        levelsCompound = (CompoundTag) maybeLevels;
                    } else {
                        return null;
                    }
                } else {
                    return null;
                }
            } else {
                levelsCompound = c;
            }
            if (levelsCompound.size() > ComponentInternBridge.MAX_ENCHANTMENTS) {
                return null;
            }
            List<EnchantmentEntry> items = new ArrayList<EnchantmentEntry>(levelsCompound.size());
            for (Map.Entry<String, Tag> e : levelsCompound.entries().entrySet()) {
                String id = e.getKey();
                if (id == null || id.isEmpty() || ComponentInternBridge.hasLoneSurrogate(id)) {
                    return null;
                }
                if (id.getBytes(StandardCharsets.UTF_8).length > ComponentInternBridge.MAX_KEY_BYTES) {
                    return null;
                }
                Integer lvl = tagAsI32OrNull(e.getValue());
                if (lvl == null) {
                    return null;
                }
                items.add(EnchantmentEntry.named(id, lvl.intValue()));
            }
            return ComponentInternBridge.encodeEnchantmentsPayload(items);
        }
    }

    // -----------------------------------------------------------------------
    // Shared internal helpers
    // -----------------------------------------------------------------------

    static boolean isIntegerNbtTag(int tagId) {
        return tagId == JavaNbtMutf8.TAG_BYTE
                || tagId == JavaNbtMutf8.TAG_SHORT
                || tagId == JavaNbtMutf8.TAG_INT
                || tagId == JavaNbtMutf8.TAG_LONG;
    }

    static boolean isNumericNbtTag(int tagId) {
        return isIntegerNbtTag(tagId)
                || tagId == JavaNbtMutf8.TAG_FLOAT
                || tagId == JavaNbtMutf8.TAG_DOUBLE;
    }

    private static Integer tagAsI32OrNull(Tag tag) {
        if (tag == null) {
            return null;
        }
        long v;
        switch (tag.tagId()) {
            case JavaNbtMutf8.TAG_BYTE:
                v = ((ByteTag) tag).value();
                break;
            case JavaNbtMutf8.TAG_SHORT:
                v = ((ShortTag) tag).value();
                break;
            case JavaNbtMutf8.TAG_INT:
                v = ((IntTag) tag).value();
                break;
            case JavaNbtMutf8.TAG_LONG:
                v = ((LongTag) tag).value();
                break;
            default:
                return null;
        }
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            return null;
        }
        return Integer.valueOf((int) v);
    }

    private static byte[] tryParseLegacyLoreList(ListTag list) {
        int count = list.size();
        if (count > ComponentInternBridge.MAX_LORE_LINES) {
            return null;
        }
        int etag = list.elementTag();
        if (count > 0 && etag != JavaNbtMutf8.TAG_STRING) {
            return null;
        }
        if (count == 0 && etag != JavaNbtMutf8.TAG_END && etag != JavaNbtMutf8.TAG_STRING) {
            return null;
        }
        List<String> lines = new ArrayList<String>(count);
        for (int i = 0; i < count; i++) {
            Tag item = list.get(i);
            if (item.tagId() != JavaNbtMutf8.TAG_STRING) {
                return null;
            }
            lines.add(((StringTag) item).value());
        }
        return ComponentInternBridge.encodeLorePayload(lines);
    }

    private static boolean isEnchantmentsKey(String keyId) {
        return ComponentInternBridge.KEY_ENCHANTMENTS.equals(keyId)
                || ComponentInternBridge.KEY_STORED_ENCHANTMENTS.equals(keyId);
    }

    private static CompoundTag enchantmentListToHostCompound(ListTag list, boolean isModern26) {
        int count = list.size();
        if (count > ComponentInternBridge.MAX_ENCHANTMENTS) {
            return null;
        }
        int etag = list.elementTag();
        if (count > 0 && etag != JavaNbtMutf8.TAG_COMPOUND) {
            return null;
        }
        if (count == 0 && etag != JavaNbtMutf8.TAG_END && etag != JavaNbtMutf8.TAG_COMPOUND) {
            return null;
        }
        CompoundTag levels = new CompoundTag();
        for (int i = 0; i < count; i++) {
            Tag elem = list.get(i);
            if (!(elem instanceof CompoundTag)) {
                return null;
            }
            CompoundTag ec = (CompoundTag) elem;
            if (ec.size() != 2) {
                return null;
            }
            Tag idNode = ec.get("id");
            Tag lvlNode = ec.get("lvl");
            if (!(idNode instanceof StringTag) || lvlNode == null) {
                return null;
            }
            String id = ((StringTag) idNode).value();
            if (id.isEmpty() || ComponentInternBridge.hasLoneSurrogate(id)) {
                return null;
            }
            if (id.getBytes(StandardCharsets.UTF_8).length > ComponentInternBridge.MAX_KEY_BYTES) {
                return null;
            }
            Integer lvl = tagAsI32OrNull(lvlNode);
            if (lvl == null || levels.containsKey(id)) {
                return null;
            }
            levels.putInt(id, lvl.intValue());
        }
        if (isModern26) {
            return levels;
        }
        CompoundTag wrapped = new CompoundTag();
        wrapped.put("levels", levels);
        return wrapped;
    }

    private static byte[] tryParseLegacyEnchList(Tag node) {
        if (node == null || node.tagId() != JavaNbtMutf8.TAG_LIST) {
            return null;
        }
        ListTag list = (ListTag) node;
        int count = list.size();
        if (count > ComponentInternBridge.MAX_ENCHANTMENTS) {
            return null;
        }
        int etag = list.elementTag();
        if (count > 0 && etag != JavaNbtMutf8.TAG_COMPOUND) {
            return null;
        }
        if (count == 0 && etag != JavaNbtMutf8.TAG_END && etag != JavaNbtMutf8.TAG_COMPOUND) {
            return null;
        }
        List<EnchantmentEntry> items = new ArrayList<EnchantmentEntry>(count);
        for (int i = 0; i < count; i++) {
            Tag elem = list.get(i);
            if (elem.tagId() != JavaNbtMutf8.TAG_COMPOUND) {
                return null;
            }
            CompoundTag ec = (CompoundTag) elem;
            if (ec.size() != 2) {
                return null;
            }
            Tag idNode = ec.get("id");
            Tag lvlNode = ec.get("lvl");
            if (idNode == null || lvlNode == null) {
                return null;
            }
            Integer lvl = tagAsI32OrNull(lvlNode);
            if (lvl == null) {
                return null;
            }
            if (idNode.tagId() == JavaNbtMutf8.TAG_STRING) {
                String sid = ((StringTag) idNode).value();
                if (sid.isEmpty() || ComponentInternBridge.hasLoneSurrogate(sid)) {
                    return null;
                }
                if (sid.getBytes(StandardCharsets.UTF_8).length > ComponentInternBridge.MAX_KEY_BYTES) {
                    return null;
                }
                items.add(EnchantmentEntry.named(sid, lvl.intValue()));
            } else {
                Integer nid = tagAsI32OrNull(idNode);
                if (nid == null) {
                    return null;
                }
                items.add(EnchantmentEntry.numeric(nid.intValue(), lvl.intValue()));
            }
        }
        return ComponentInternBridge.encodeEnchantmentsPayload(items);
    }

    static final class NbtBudget {
        final int maxNodes;
        final long maxBytes;
        final int maxDepth;
        private int nodes;
        private long bytes;

        NbtBudget(int maxNodes, long maxBytes, int maxDepth) {
            this.maxNodes = maxNodes;
            this.maxBytes = Math.max(0L, maxBytes);
            this.maxDepth = maxDepth;
        }

        static NbtBudget forMaxBytes(long maxBytes) {
            return new NbtBudget(JavaNbtMutf8.DEFAULT_MAX_NODES, maxBytes, JavaNbtMutf8.DEFAULT_MAX_DEPTH);
        }

        long remainingBytes() {
            return maxBytes - bytes;
        }

        void chargeNode() throws NbtFormatException {
            if (nodes >= maxNodes) {
                throw new NbtFormatException("Component value exceeds max node count " + maxNodes);
            }
            nodes++;
        }

        void chargeBytes(long count) throws NbtFormatException {
            if (count < 0L || count > maxBytes - bytes) {
                throw new NbtFormatException("Component value exceeds max byte budget " + maxBytes);
            }
            bytes += count;
        }

        void chargeStringBytes(String s, boolean includeLengthPrefix) throws NbtFormatException {
            if (includeLengthPrefix) {
                chargeBytes(2L);
            }
            long len = boundedMutf8Length(s, maxBytes - bytes);
            if (len < 0L) {
                throw new NbtFormatException("Component value exceeds max byte budget " + maxBytes);
            }
            bytes += len;
        }

        void checkContainerDepth(int depth) throws NbtFormatException {
            if (depth >= maxDepth) {
                throw new NbtFormatException("Component value nesting exceeds depth " + maxDepth);
            }
        }

        void requireChildCapacity(int childCount) throws NbtFormatException {
            if (childCount < 0 || childCount > maxNodes - nodes) {
                throw new NbtFormatException("Component value exceeds max node count " + maxNodes);
            }
        }
    }

    static void chargeTagTree(Tag tag, int depth, NbtBudget budget) throws NbtFormatException {
        if (tag == null) {
            return;
        }
        budget.chargeNode();
        switch (tag.tagId()) {
            case JavaNbtMutf8.TAG_END:
                return;
            case JavaNbtMutf8.TAG_BYTE:
                budget.chargeBytes(1L);
                return;
            case JavaNbtMutf8.TAG_SHORT:
                budget.chargeBytes(2L);
                return;
            case JavaNbtMutf8.TAG_INT:
            case JavaNbtMutf8.TAG_FLOAT:
                budget.chargeBytes(4L);
                return;
            case JavaNbtMutf8.TAG_LONG:
            case JavaNbtMutf8.TAG_DOUBLE:
                budget.chargeBytes(8L);
                return;
            case JavaNbtMutf8.TAG_BYTE_ARRAY:
                budget.chargeBytes(4L + ((ByteArrayTag) tag).length());
                return;
            case JavaNbtMutf8.TAG_INT_ARRAY:
                budget.chargeBytes(4L + 4L * ((IntArrayTag) tag).length());
                return;
            case JavaNbtMutf8.TAG_LONG_ARRAY:
                budget.chargeBytes(4L + 8L * ((LongArrayTag) tag).length());
                return;
            case JavaNbtMutf8.TAG_STRING:
                budget.chargeStringBytes(((StringTag) tag).value(), true);
                return;
            case JavaNbtMutf8.TAG_LIST: {
                budget.checkContainerDepth(depth);
                budget.chargeBytes(5L);
                ListTag lt = (ListTag) tag;
                int sz = lt.size();
                budget.requireChildCapacity(sz);
                for (int i = 0; i < sz; i++) {
                    chargeTagTree(lt.get(i), depth + 1, budget);
                }
                return;
            }
            case JavaNbtMutf8.TAG_COMPOUND: {
                budget.checkContainerDepth(depth);
                budget.chargeBytes(1L);
                CompoundTag ct = (CompoundTag) tag;
                budget.requireChildCapacity(ct.size());
                for (Map.Entry<String, Tag> e : ct.entries().entrySet()) {
                    String k = e.getKey();
                    Tag v = e.getValue();
                    if (k == null || v == null) {
                        throw new NbtFormatException("Null key or value in CompoundTag");
                    }
                    budget.chargeBytes(1L);
                    budget.chargeStringBytes(k, true);
                    chargeTagTree(v, depth + 1, budget);
                }
                return;
            }
            default:
                throw new NbtFormatException("Unknown NBT tag id: " + tag.tagId());
        }
    }

    private static long boundedMutf8Length(String s, long limit) {
        int n = s.length();
        if (n > limit) {
            return -1L;
        }
        long total = 0L;
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c >= 0x0001 && c <= 0x007F) {
                total += 1L;
            } else if (c == 0x0000 || c <= 0x07FF) {
                total += 2L;
            } else {
                total += 3L;
            }
            if (total > limit) {
                return -1L;
            }
        }
        return total;
    }

    private static int boundedUtf8Length(String s, int limit) {
        int n = s.length();
        if (n > limit) {
            return -1;
        }
        int total = 0;
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c <= 0x7F) {
                total += 1;
            } else if (c <= 0x7FF) {
                total += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < n && Character.isLowSurrogate(s.charAt(i + 1))) {
                total += 4;
                i++;
            } else {
                total += 3;
            }
            if (total > limit) {
                return -1;
            }
        }
        return total;
    }

    private static byte[] encodeCompoundCanonicalBudgetedOrNull(
            CompoundTag compound, NbtBudget budget, HostDiagRing diag) {
        if (budget.remainingBytes() < 3L) {
            warn(diag, "comp.nbt.encode", "Canonical NBT compound exceeds max byte budget");
            return null;
        }
        try {
            return JavaNbtMutf8.writeNamedCompoundCanonical(compound);
        } catch (NbtFormatException e) {
            warn(diag, "comp.nbt.encode", "Failed to encode canonical NBT compound: " + e.getMessage());
            return null;
        }
    }

    private static byte[] encodeCompoundCanonicalOrNull(CompoundTag compound, HostDiagRing diag) {
        NbtBudget budget = NbtBudget.forMaxBytes(ComponentInternBridge.MAX_PAYLOAD_BYTES);
        try {
            budget.chargeBytes(3L);
            chargeTagTree(compound, 0, budget);
            return JavaNbtMutf8.writeNamedCompoundCanonical(compound);
        } catch (NbtFormatException e) {
            warn(diag, "comp.nbt.encode", "Failed to encode canonical NBT compound: " + e.getMessage());
            return null;
        }
    }

    private static CompoundTag decodeCompoundBoundedOrNull(byte[] raw, HostDiagRing diag, String label) {
        if (raw == null || raw.length == 0 || raw.length > ComponentInternBridge.MAX_PATCH_BYTES) {
            return null;
        }
        try {
            return JavaNbtMutf8.readNamedCompound(
                    raw, 0, raw.length,
                    JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
        } catch (NbtFormatException e) {
            warn(diag, "comp.nbt.decode", "Malformed NBT in '" + label + "': " + e.getMessage());
            return null;
        }
    }

    private static void copyCompoundChildren(CompoundTag src, CompoundTag dst) {
        List<String> keys = src.sortedKeys();
        for (int i = 0; i < keys.size(); i++) {
            String k = keys.get(i);
            dst.put(k, src.get(k).deepCopy());
        }
    }

    private static IllegalStateException handleInvokeFailure(HostDiagRing diag, String code, Throwable t) {
        if (diag != null) {
            diag.error(code, "MethodHandle invocation failed: " + t);
        }
        return new IllegalStateException("Component MethodHandle invocation failed [" + code + "]: " + t, t);
    }

    private static void warn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }
}
