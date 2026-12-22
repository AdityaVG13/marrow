package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Standalone, pure Java 8 bridge between vanilla Minecraft item containers and
 * Marrow's {@code PortBus} / {@link PortMirrorContainer} layer across Minecraft
 * 1.7.10, 1.21.1, and 26.1.2.
 *
 * <p>Supports vanilla Chests (including merged 54-slot Double Chests via
 * {@code ChestBlock.getContainer} or 1.7.10 {@code BlockChest}), Barrels,
 * Hoppers, Furnaces / Blast Furnaces / Smokers (face-aware input/fuel/output via
 * {@code WorldlyContainer} / {@code ISidedInventory}), Shulker Boxes (rejecting
 * nested shulkers via {@code canPlaceItem}), and Dispensers / Droppers.
 *
 * <p>Always skips Marrow-generated {@code ProxyBlock} and {@code ProxyTile}
 * containers as well as {@link PortMirrorContainer} wrappers so a Blood mod's
 * own block is never double-handled. Uses zero hardcoded obfuscated literals:
 * reflective bindings resolve every class, field, and method through
 * {@link SymbolTable} using canonical Mojang names, falling back only to
 * unambiguous structural signatures where no other member shares the signature.
 */
public final class VanillaPortBusBridge {
    /** Canonical downward face index (-Y). */
    public static final int FACE_DOWN = PortMirrorContainer.FACE_DOWN;
    /** Canonical upward face index (+Y). */
    public static final int FACE_UP = PortMirrorContainer.FACE_UP;
    /** Canonical northward face index (-Z). */
    public static final int FACE_NORTH = PortMirrorContainer.FACE_NORTH;
    /** Canonical southward face index (+Z). */
    public static final int FACE_SOUTH = PortMirrorContainer.FACE_SOUTH;
    /** Canonical westward face index (-X). */
    public static final int FACE_WEST = PortMirrorContainer.FACE_WEST;
    /** Canonical eastward face index (+X). */
    public static final int FACE_EAST = PortMirrorContainer.FACE_EAST;
    /** Sentinel face representing an un-sided access (255). */
    public static final int FACE_NONE = PortMirrorContainer.FACE_NONE;

    /** {@link HostAbi#CMD_STORAGE_TRANSFER} flag requesting dry-run simulation with zero mutations. */
    public static final int STORAGE_FLAG_SIMULATE = 1 << 0;
    /** {@link HostAbi#CMD_STORAGE_TRANSFER} flag requiring strict {@code (itemId, metaId)} matching. */
    public static final int STORAGE_FLAG_EXACT_META = 1 << 1;
    /** Fixed header byte length of {@link HostAbi#CMD_STORAGE_TRANSFER} payloads (40 bytes). */
    public static final int CMD_STORAGE_TRANSFER_HEADER_BYTES = 40;

    /** Default vanilla stack size limit when a container does not expose a tighter limit. */
    public static final int DEFAULT_MAX_STACK_SIZE = 64;
    /** Default maximum number of endpoints tracked simultaneously for {@link InventoryDelta} emission. */
    public static final int DEFAULT_MAX_TRACKED_ENDPOINTS = PortMirrorContainer.MAX_PORTS;

    /** Diagnostic code emitted when required container or stack bindings are unavailable. */
    public static final String DIAG_BIND_MISSING = "VPBUS_BIND_MISSING";
    /** Diagnostic code emitted when a reflective container or stack invocation throws. */
    public static final String DIAG_INVOKE_ERROR = "VPBUS_INVOKE_ERROR";
    /** Diagnostic code emitted when a failed slot write leaves indeterminate state requiring resync. */
    public static final String DIAG_INDETERMINATE_STATE = "VPBUS_INDETERMINATE_STATE";
    /** Diagnostic code emitted when {@link ComponentInternBridge} fails to intern a stack's metadata. */
    public static final String DIAG_META_INTERN_FAIL = "VPBUS_META_INTERN_FAIL";
    /** Diagnostic code emitted when a stack cannot be constructed for insertion. */
    public static final String DIAG_STACK_CREATE_FAIL = "VPBUS_STACK_CREATE_FAIL";
    /** Diagnostic code emitted when a sided container is encountered with unbound sided methods. */
    public static final String DIAG_SIDED_UNBOUND = "VPBUS_SIDED_UNBOUND";
    /** Diagnostic code emitted when the endpoint delta tracker hits its configured capacity. */
    public static final String DIAG_TRACKER_FULL = "VPBUS_TRACKER_FULL";

    private static final int FINGERPRINT_MAGIC = 0x31425056; // "VPB1" LE
    private static final int FINGERPRINT_HEADER_BYTES = 16;
    private static final int FINGERPRINT_SLOT_BYTES = 24;
    private static final int[] EMPTY_INTS = new int[0];
    private static final String GENERATED_BINARY_PREFIX = ProxyBlockFactory.GENERATED_PACKAGE.replace('/', '.');
    private static final String AIR_ITEM_ID = "minecraft:air";
    private static final String[] DIRECTION_NAMES = { "DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST" };

    // Canonical Mojang internal names (1.21.1 / 26.1.2).
    private static final String MC_CONTAINER = "net/minecraft/world/Container";
    private static final String MC_COMPOUND_CONTAINER = "net/minecraft/world/CompoundContainer";
    private static final String MC_RANDOMIZABLE_CONTAINER = "net/minecraft/world/RandomizableContainer";
    private static final String MC_RANDOMIZABLE_CONTAINER_BE =
        "net/minecraft/world/level/block/entity/RandomizableContainerBlockEntity";
    private static final String MC_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String MC_WORLDLY_CONTAINER = "net/minecraft/world/WorldlyContainer";
    private static final String MC_WORLDLY_CONTAINER_HOLDER = "net/minecraft/world/WorldlyContainerHolder";
    private static final String MC_CHEST_BLOCK = "net/minecraft/world/level/block/ChestBlock";
    private static final String MC_BLOCK = "net/minecraft/world/level/block/Block";
    private static final String MC_BLOCK_STATE = "net/minecraft/world/level/block/state/BlockState";
    private static final String MC_BLOCK_STATE_BASE = "net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase";
    private static final String MC_BLOCK_ENTITY = "net/minecraft/world/level/block/entity/BlockEntity";
    private static final String MC_HOPPER_BE = "net/minecraft/world/level/block/entity/HopperBlockEntity";
    private static final String MC_LEVEL = "net/minecraft/world/level/Level";
    private static final String MC_LEVEL_ACCESSOR = "net/minecraft/world/level/LevelAccessor";
    private static final String MC_BLOCK_POS = "net/minecraft/core/BlockPos";
    private static final String MC_DIRECTION = "net/minecraft/core/Direction";
    private static final String MC_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String MC_ITEM = "net/minecraft/world/item/Item";
    private static final String MC_ITEM_LIKE = "net/minecraft/world/level/ItemLike";

    // Canonical Mojang/MCP internal names (1.7.10).
    private static final String MC17_IINVENTORY = "net/minecraft/inventory/IInventory";
    private static final String MC17_ISIDED_INVENTORY = "net/minecraft/inventory/ISidedInventory";
    private static final String MC17_BLOCK_CHEST = "net/minecraft/block/BlockChest";
    private static final String MC17_BLOCK = "net/minecraft/block/Block";
    private static final String MC17_TILE_ENTITY = "net/minecraft/tileentity/TileEntity";
    private static final String MC17_WORLD = "net/minecraft/world/World";
    private static final String MC17_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String MC17_ITEM = "net/minecraft/item/Item";

    private static final ClassValue<Boolean> PROXY_CLASS_CACHE = new ClassValue<Boolean>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                String name = c.getName();
                if (name.startsWith(GENERATED_BINARY_PREFIX)) {
                    return Boolean.TRUE;
                }
                try {
                    Field f = c.getDeclaredField(ProxyBlockFactory.FIELD_DEF_ID);
                    if (!Modifier.isStatic(f.getModifiers()) && f.getType() == int.class) {
                        return Boolean.TRUE;
                    }
                } catch (NoSuchFieldException miss) {
                    // Continue inspecting superclass chain.
                }
            }
            return Boolean.FALSE;
        }
    };

    private static final Comparator<SlotDelta> SLOT_DELTA_ORDER = new Comparator<SlotDelta>() {
        @Override
        public int compare(SlotDelta a, SlotDelta b) {
            return Integer.compare(a.slot, b.slot);
        }
    };

    private final ContainerOps ops;
    private final ComponentInternBridge componentBridge;
    private final ComponentInternBridge.StackSerializer<Object> stackSerializer;
    private final HostDiagRing diag;
    private final int maxTrackedEndpoints;
    private final Object trackerLock = new Object();
    private final LinkedHashMap<EndpointKey, TrackedEndpoint> tracked =
        new LinkedHashMap<EndpointKey, TrackedEndpoint>();
    private final AtomicLong errorCount = new AtomicLong();
    private final AtomicLong indeterminateCount = new AtomicLong();
    private static final int INDETERMINATE_ALL_SLOTS = -1;
    private final ReferenceQueue<Object> indeterminateQueue = new ReferenceQueue<Object>();
    private final Map<WeakIdentityKey, IndeterminateState> indeterminateContainers =
        new HashMap<WeakIdentityKey, IndeterminateState>();
    private volatile DeltaListener deltaListener;

    // -------------------------------------------------------------------------
    // Public abstractions
    // -------------------------------------------------------------------------

    /**
     * Version-neutral container and stack operations implemented by
     * {@link ReflectiveContainerOps} (for 1.7.10, 1.21.1, and 26.1.2) or by
     * lightweight test doubles.
     */
    public interface ContainerOps {
        /** Returns {@code true} when {@code obj} is a Marrow proxy block, tile, or container wrapper. */
        boolean isProxy(Object obj);

        /**
         * Resolves a vanilla container at {@code (level, x, y, z)}, merging double chests via
         * {@code ChestBlock.getContainer} (or 1.7.10 {@code BlockChest}) and returning {@code null}
         * when absent, non-container, or a Marrow proxy block/tile.
         */
        Object resolveContainer(Object level, int x, int y, int z);

        /** Returns {@code true} when {@code container} implements {@code WorldlyContainer} or {@code ISidedInventory}. */
        boolean isSided(Object container);

        /**
         * Returns {@code true} when {@code container} still has a pending (un-unpacked) loot table
         * such as {@code RandomizableContainerBlockEntity} with {@code lootTable != null}, where
         * calling {@link #getItem(Object, int)} would trigger loot generation as a side effect.
         */
        default boolean hasPendingLootTable(Object container) {
            return false;
        }

        /** Returns the total slot count of {@code container}, or {@code 0} when unavailable. */
        int getContainerSize(Object container);

        /**
         * Returns the slot indices accessible through directional {@code face} ({@code 0..5}),
         * an empty array when a sided container exposes no slots on {@code face}, or {@code null}
         * when the container is un-sided (or {@code face == FACE_NONE}) to inspect all slots.
         */
        int[] getSlotsForFace(Object container, int face);

        /** Returns the stack object stored in {@code slot}, or {@code null} / empty stack. */
        Object getItem(Object container, int slot);

        /** Writes {@code stack} into {@code slot} ({@code null} or {@link #emptyStack()} clears it). */
        void setItem(Object container, int slot, Object stack);

        /** Returns the container's maximum stack size limit. */
        int getMaxStackSize(Object container);

        /** Returns the maximum stack size allowed for {@code stack} inside {@code container}. */
        default int getMaxStackSizeForStack(Object container, Object stack) {
            int cMax = getMaxStackSize(container);
            int sMax = getStackMaxSize(stack);
            return Math.max(0, Math.min(cMax, sMax));
        }

        /** Returns {@code true} when {@code container} permits placing {@code stack} into {@code slot}. */
        boolean canPlaceItem(Object container, int slot, Object stack);

        /** Returns {@code true} when {@code container} permits inserting {@code stack} into {@code slot} from {@code face}. */
        boolean canPlaceItemThroughFace(Object container, int slot, Object stack, int face);

        /** Returns {@code true} when {@code container} permits extracting {@code stack} from {@code slot} through {@code face}. */
        boolean canTakeItemThroughFace(Object container, int slot, Object stack, int face);

        /** Marks {@code container} dirty ({@code setChanged} on 1.21.1/26.1.2, {@code markDirty} on 1.7.10). */
        void setChanged(Object container);

        /** Returns {@code true} when {@code stack} is {@code null}, empty, or has count {@code <= 0}. */
        boolean isStackEmpty(Object stack);

        /** Returns the item count of {@code stack} ({@code 0} when empty). */
        int getStackCount(Object stack);

        /** Returns the intrinsic maximum stack size of {@code stack} (for example 1, 16, or 64). */
        int getStackMaxSize(Object stack);

        /**
         * Returns a stack containing the same item and components as {@code stack} with count
         * {@code newCount}. Implementations should return a fresh copy whenever possible.
         */
        Object copyStackWithCount(Object stack, int newCount);

        /**
         * Shrinks {@code slot} (currently holding {@code currentStack}) by up to {@code amount},
         * clearing the slot when depleted, and returns the actual count removed.
         */
        default int shrinkSlot(Object container, int slot, Object currentStack, int amount) {
            int have = getStackCount(currentStack);
            int take = Math.min(have, amount);
            if (take <= 0) {
                return 0;
            }
            String origId = normalizeItemId(getStackItemId(currentStack));
            int left = have - take;
            if (left <= 0) {
                try {
                    setItem(container, slot, emptyStack());
                } catch (Throwable setErr) {
                    rethrowIfFatal(setErr);
                    SlotWriteOutcome outcome = reconcileSlotWrite(
                        this, null, container, slot, currentStack, have, false,
                        origId, ComponentInternBridge.META_ID_EMPTY, 0, true, false, setErr);
                    throw new SlotWriteException(outcome,
                        "shrinkSlot(" + slot + ") clear failed (" + outcome + "): " + setErr, setErr);
                }
                return take;
            }
            Object updated = copyStackWithCount(currentStack, left);
            if (updated == null) {
                return 0;
            }
            boolean inPlace = (updated == currentStack);
            try {
                setItem(container, slot, updated);
            } catch (Throwable setErr) {
                rethrowIfFatal(setErr);
                SlotWriteOutcome outcome = reconcileSlotWrite(
                    this, null, container, slot, currentStack, have, false,
                    origId, ComponentInternBridge.META_ID_EMPTY, left, false, inPlace, setErr);
                throw new SlotWriteException(outcome,
                    "shrinkSlot(" + slot + ") failed (" + outcome + "): " + setErr, setErr);
            }
            return take;
        }

        /** Returns the canonical namespaced item ID of {@code stack}, or {@code null} when unknown/empty. */
        String getStackItemId(Object stack);

        /** Returns the version-specific canonical empty stack ({@code ItemStack.EMPTY} on modern, {@code null} on 1.7.10). */
        Object emptyStack();

        /**
         * Creates a host stack for normalized {@code itemId}, {@code count}, and {@code metaId}
         * (with {@code canonicalMcp1} when non-empty). Must return {@code null} instead of
         * stripping components when a non-empty {@code metaId} cannot be reconstructed.
         */
        Object createStack(String itemId, int count, int metaId, byte[] canonicalMcp1);
    }

    /**
     * Resolves host {@code Item} instances to and from canonical namespaced item IDs for
     * {@link ReflectiveContainerOps}.
     */
    public interface ItemResolver {
        /** Returns the canonical namespaced item ID (for example {@code "minecraft:iron_ingot"}), or {@code null}. */
        String getItemId(Object item);

        /** Returns the host {@code Item} object for a normalized {@code itemId}, or {@code null} if unknown. */
        Object resolveItem(String itemId);

        /**
         * Optional hook constructing a host {@code ItemStack} for {@code (item, itemId, count, metaId, canonicalMcp1)}.
         * Returning {@code null} falls back to the {@link ComponentInternBridge.StackSerializer}
         * or (when {@code metaId == ComponentInternBridge.META_ID_EMPTY}) the reflective constructor.
         */
        default Object createStack(Object item, String itemId, int count, int metaId, byte[] canonicalMcp1) {
            return null;
        }
    }

    /** Resolves the live container object for a tracked {@link EndpointKey} during bulk polling. */
    @FunctionalInterface
    public interface ContainerResolver {
        /** Returns the live container for {@code key}, or {@code null} if absent or skipped. */
        Object resolve(EndpointKey key);
    }

    /** Receives {@link InventoryDelta} notifications whenever a tracked endpoint is added, modified, or removed. */
    @FunctionalInterface
    public interface DeltaListener {
        /** Invoked outside the bridge's internal tracker lock when an endpoint changes. */
        void onInventoryDelta(InventoryDelta delta);
    }

    // -------------------------------------------------------------------------
    // Immutable value types
    // -------------------------------------------------------------------------

    /** Immutable endpoint coordinate {@code (dim, x, y, z, face)}. */
    public static final class EndpointKey {
        public final int dim;
        public final int x;
        public final int y;
        public final int z;
        public final int face;

        /** Constructs a validated {@code EndpointKey}. */
        public EndpointKey(int dim, int x, int y, int z, int face) {
            if (!isValidFace(face)) {
                throw new IllegalArgumentException("Invalid face index: " + face);
            }
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.face = face;
        }

        /** Converts a {@link PortMirrorContainer.PortKey} into an {@code EndpointKey}. */
        public static EndpointKey fromPortKey(PortMirrorContainer.PortKey key) {
            Objects.requireNonNull(key, "key");
            return new EndpointKey(key.dim, key.x, key.y, key.z, key.side);
        }

        /** Converts this endpoint key into a {@link PortMirrorContainer.PortKey}. */
        public PortMirrorContainer.PortKey toPortKey() {
            return new PortMirrorContainer.PortKey(dim, x, y, z, face);
        }

        /** Returns the packed 26/26/12 {@code BlockPos} bits matching {@link WorldEventGate#packBlockPos}. */
        public long pos64() {
            return WorldEventGate.packBlockPos(x, y, z);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof EndpointKey)) {
                return false;
            }
            EndpointKey other = (EndpointKey) o;
            return dim == other.dim && x == other.x && y == other.y && z == other.z && face == other.face;
        }

        @Override
        public int hashCode() {
            long h = splitmix(Integer.toUnsignedLong(dim) ^ 0x9E3779B97F4A7C15L);
            h = splitmix(Integer.toUnsignedLong(x) ^ h);
            h = splitmix(Integer.toUnsignedLong(y) ^ h);
            h = splitmix(Integer.toUnsignedLong(z) ^ h);
            h = splitmix((face & 0xFFL) ^ h);
            return (int) (h ^ (h >>> 32));
        }

        private static long splitmix(long v) {
            v += 0x9E3779B97F4A7C15L;
            v = (v ^ (v >>> 30)) * 0xBF58476D1CE4E5B9L;
            v = (v ^ (v >>> 27)) * 0x94D049BB133111EBL;
            return v ^ (v >>> 31);
        }

        @Override
        public String toString() {
            return "EndpointKey(" + dim + ", " + x + ", " + y + ", " + z + ", face=" + face + ")";
        }
    }

    /** Immutable snapshot of a single accessible slot inside a vanilla container. */
    public static final class SlotSnapshot {
        public final int slot;
        public final String itemId;
        public final long itemHash;
        public final int metaId;
        public final int count;
        public final int maxStack;
        public final boolean canInsert;
        public final boolean canExtract;

        /** Constructs a slot snapshot. */
        public SlotSnapshot(
            int slot,
            String itemId,
            long itemHash,
            int metaId,
            int count,
            int maxStack,
            boolean canInsert,
            boolean canExtract
        ) {
            this.slot = slot;
            this.count = Math.max(0, count);
            this.itemId = this.count == 0 ? "" : (itemId != null ? itemId : "");
            this.itemHash = this.count == 0 ? 0L : itemHash;
            this.metaId = this.count == 0 ? ComponentInternBridge.META_ID_EMPTY : metaId;
            this.maxStack = Math.max(0, maxStack);
            this.canInsert = canInsert;
            this.canExtract = canExtract;
        }

        /** Returns {@code true} when this slot holds zero items. */
        public boolean isEmpty() {
            return count <= 0 || itemHash == 0L;
        }

        /** Converts this snapshot into a wire-compatible {@link PortMirrorContainer.Slot}. */
        public PortMirrorContainer.Slot toPortSlot() {
            int access = (canInsert ? PortMirrorContainer.PORT_DIR_INSERT : 0)
                | (canExtract ? PortMirrorContainer.PORT_DIR_EXTRACT : 0);
            return PortMirrorContainer.Slot.item(slot, access, itemHash, count, maxStack, metaId);
        }

        boolean sameContents(SlotSnapshot other) {
            return slot == other.slot
                && itemHash == other.itemHash
                && metaId == other.metaId
                && count == other.count
                && maxStack == other.maxStack;
        }

        @Override
        public String toString() {
            return "SlotSnapshot{slot=" + slot + ", itemId='" + itemId + "', metaId=" + metaId
                + ", count=" + count + ", maxStack=" + maxStack + "}";
        }
    }

    /** Immutable face-filtered summary of a vanilla container's contents and fingerprint. */
    public static final class ContainerSummary {
        private static final List<SlotSnapshot> EMPTY_SLOTS = Collections.emptyList();

        public final boolean present;
        public final boolean proxySkipped;
        public final boolean sided;
        public final int face;
        public final int totalSlots;
        public final int maxStackLimit;
        public final int nonEmptyAccessibleSlots;
        public final int emptyAccessibleSlots;
        public final long totalItemCount;
        public final int accessMask;
        public final long fingerprint;
        private final int[] accessibleSlots;
        private final List<SlotSnapshot> slots;
        private final boolean lootReadsSkipped;

        ContainerSummary(
            boolean present,
            boolean proxySkipped,
            boolean sided,
            int face,
            int totalSlots,
            int maxStackLimit,
            int[] accessibleSlots,
            List<SlotSnapshot> slots,
            int nonEmptyAccessibleSlots,
            long totalItemCount,
            int accessMask,
            long fingerprint
        ) {
            this(present, proxySkipped, sided, face, totalSlots, maxStackLimit, accessibleSlots,
                slots, nonEmptyAccessibleSlots, totalItemCount, accessMask, fingerprint, false);
        }

        private ContainerSummary(
            boolean present,
            boolean proxySkipped,
            boolean sided,
            int face,
            int totalSlots,
            int maxStackLimit,
            int[] accessibleSlots,
            List<SlotSnapshot> slots,
            int nonEmptyAccessibleSlots,
            long totalItemCount,
            int accessMask,
            long fingerprint,
            boolean lootReadsSkipped
        ) {
            this.present = present;
            this.proxySkipped = proxySkipped;
            this.sided = sided;
            this.face = face;
            this.totalSlots = totalSlots;
            this.maxStackLimit = maxStackLimit;
            this.accessibleSlots = accessibleSlots.length == 0 ? EMPTY_INTS : accessibleSlots.clone();
            this.slots = slots.isEmpty() ? EMPTY_SLOTS : Collections.unmodifiableList(slots);
            this.nonEmptyAccessibleSlots = nonEmptyAccessibleSlots;
            this.emptyAccessibleSlots = this.slots.size() - nonEmptyAccessibleSlots;
            this.totalItemCount = totalItemCount;
            this.accessMask = accessMask;
            this.fingerprint = fingerprint;
            this.lootReadsSkipped = lootReadsSkipped;
        }

        static ContainerSummary absent(int face, boolean proxySkipped) {
            return new ContainerSummary(
                false, proxySkipped, false, face, 0, 0, EMPTY_INTS, EMPTY_SLOTS, 0, 0L,
                PortMirrorContainer.PORT_DIR_NONE, 0L);
        }

        /** Returns a defensive copy of the deduplicated, in-bounds slot indices accessible on {@link #face}. */
        public int[] accessibleSlots() {
            return accessibleSlots.length == 0 ? EMPTY_INTS : accessibleSlots.clone();
        }

        /** Returns the number of accessible slots on {@link #face}. */
        public int accessibleSlotCount() {
            return slots.size();
        }

        /** Returns an unmodifiable list of {@link SlotSnapshot} entries in {@link #accessibleSlots()} order. */
        public List<SlotSnapshot> slots() {
            return slots;
        }

        /** Counts total items in accessible slots matching {@code itemId} (and {@code metaId} when {@code exactMeta}). */
        public long countMatching(String itemId, int metaId, boolean exactMeta) {
            String norm = normalizeItemId(itemId);
            if (norm.isEmpty() || AIR_ITEM_ID.equals(norm)) {
                return 0L;
            }
            long hash = Xxh64.hash(norm);
            long total = 0L;
            for (int i = 0; i < slots.size(); i++) {
                SlotSnapshot s = slots.get(i);
                if (s.isEmpty() || s.itemHash != hash || !norm.equals(s.itemId)) {
                    continue;
                }
                if (exactMeta && s.metaId != metaId) {
                    continue;
                }
                total = satAdd(total, s.count);
            }
            return total;
        }

        /** Converts every accessible {@link SlotSnapshot} into a {@link PortMirrorContainer.Slot} array. */
        public PortMirrorContainer.Slot[] toPortSlots() {
            int n = Math.min(slots.size(), PortMirrorContainer.MAX_SLOTS_PER_PORT);
            PortMirrorContainer.Slot[] out = new PortMirrorContainer.Slot[n];
            for (int i = 0; i < n; i++) {
                out[i] = slots.get(i).toPortSlot();
            }
            return out;
        }
    }

    /** Reason a transfer moved zero items (or {@link #NONE} when items moved). */
    public enum RejectReason {
        NONE,
        ZERO_AMOUNT,
        INVALID_FACE,
        NO_CONTAINER,
        PROXY_SKIPPED,
        EMPTY_OR_AIR_ITEM,
        INVALID_META,
        NO_ACCESSIBLE_SLOTS,
        ITEM_NOT_ALLOWED,
        FULL,
        NOT_FOUND,
        STACK_CREATE_FAILED,
        CONTAINER_ERROR
    }

    /** Immutable per-{@code (itemId, metaId)} entry extracted during {@link #extractItem}. */
    public static final class StackEntry {
        public final String itemId;
        public final long itemHash;
        public final int metaId;
        public final long count;

        /** Constructs a stack entry. */
        public StackEntry(String itemId, long itemHash, int metaId, long count) {
            this.itemId = itemId;
            this.itemHash = itemHash;
            this.metaId = metaId;
            this.count = count;
        }

        @Override
        public String toString() {
            return "StackEntry{itemId='" + itemId + "', metaId=" + metaId + ", count=" + count + "}";
        }
    }

    /** Immutable outcome of an {@link #insertItem}, {@link #extractItem}, or {@link #transfer} call. */
    public static final class TransferResult {
        private static final List<StackEntry> EMPTY_ENTRIES = Collections.emptyList();

        public final long requested;
        public final long moved;
        public final long remaining;
        public final boolean simulate;
        public final boolean mutated;
        public final boolean rejected;
        public final String itemId;
        public final long itemHash;
        public final int metaId;
        public final int slotsTouched;
        public final RejectReason rejectReason;
        public final boolean indeterminate;
        private final List<StackEntry> extractedStacks;

        TransferResult(
            long requested,
            long moved,
            boolean simulate,
            String itemId,
            long itemHash,
            int metaId,
            int slotsTouched,
            RejectReason rejectReason,
            List<StackEntry> extractedStacks
        ) {
            this(requested, moved, simulate, itemId, itemHash, metaId, slotsTouched,
                rejectReason, extractedStacks, false);
        }

        TransferResult(
            long requested,
            long moved,
            boolean simulate,
            String itemId,
            long itemHash,
            int metaId,
            int slotsTouched,
            RejectReason rejectReason,
            List<StackEntry> extractedStacks,
            boolean indeterminate
        ) {
            this.requested = Math.max(0L, requested);
            this.moved = Math.max(0L, moved);
            this.remaining = Math.max(0L, this.requested - this.moved);
            this.simulate = simulate;
            this.mutated = !simulate && this.moved > 0L;
            this.rejected = this.requested > 0L && this.moved == 0L;
            this.itemId = itemId != null ? itemId : "";
            this.itemHash = itemHash;
            this.metaId = metaId;
            this.slotsTouched = slotsTouched;
            this.rejectReason = this.moved > 0L ? RejectReason.NONE : rejectReason;
            this.indeterminate = indeterminate;
            this.extractedStacks = (extractedStacks == null || extractedStacks.isEmpty())
                ? EMPTY_ENTRIES
                : Collections.unmodifiableList(extractedStacks);
        }

        static TransferResult reject(long requested, boolean simulate, String itemId, long itemHash, int metaId,
                RejectReason reason) {
            return new TransferResult(requested, 0L, simulate, itemId, itemHash, metaId, 0,
                reason, EMPTY_ENTRIES, false);
        }

        static TransferResult rejectIndeterminate(long requested, boolean simulate, String itemId,
                long itemHash, int metaId) {
            return new TransferResult(requested, 0L, simulate, itemId, itemHash, metaId, 0,
                RejectReason.CONTAINER_ERROR, EMPTY_ENTRIES, true);
        }

        /** Returns the signed count moved ({@code +moved} for insert, {@code -moved} for extract). */
        public long signedDelta(boolean insert) {
            return insert ? moved : -moved;
        }

        /**
         * Returns the exact per-{@code (itemId, metaId)} breakdown extracted by {@link #extractItem}
         * (empty for {@link #insertItem} or zero-moved calls).
         */
        public List<StackEntry> extractedStacks() {
            return extractedStacks;
        }

        /** Returns {@code true} when all extracted items share a single {@code (itemId, metaId)}. */
        public boolean isHomogeneousMeta() {
            return extractedStacks.size() <= 1;
        }

        @Override
        public String toString() {
            return "TransferResult{requested=" + requested + ", moved=" + moved + ", simulate=" + simulate
                + ", mutated=" + mutated + ", itemId='" + itemId + "', metaId=" + metaId
                + ", slotsTouched=" + slotsTouched + ", rejectReason=" + rejectReason + "}";
        }
    }

    /** Exact change observed in a single slot between two snapshots. */
    public static final class SlotDelta {
        public final int slot;
        public final long oldItemHash;
        public final int oldMetaId;
        public final int oldCount;
        public final long newItemHash;
        public final int newMetaId;
        public final int newCount;

        /** Constructs a slot delta record. */
        public SlotDelta(
            int slot,
            long oldItemHash,
            int oldMetaId,
            int oldCount,
            long newItemHash,
            int newMetaId,
            int newCount
        ) {
            this.slot = slot;
            this.oldItemHash = oldItemHash;
            this.oldMetaId = oldMetaId;
            this.oldCount = oldCount;
            this.newItemHash = newItemHash;
            this.newMetaId = newMetaId;
            this.newCount = newCount;
        }

        @Override
        public String toString() {
            return "SlotDelta{slot=" + slot + ", old=(" + oldItemHash + "," + oldMetaId + "," + oldCount + ")"
                + ", new=(" + newItemHash + "," + newMetaId + "," + newCount + ")}";
        }
    }

    /** Notification emitted when a tracked vanilla container endpoint changes or disappears. */
    public static final class InventoryDelta {
        /** Transition kind for a tracked endpoint. */
        public enum Kind {
            ADDED,
            MODIFIED,
            REMOVED
        }

        public final EndpointKey endpoint;
        public final Kind kind;
        public final long previousGeneration;
        public final long generation;
        public final long previousFingerprint;
        public final long fingerprint;
        public final ContainerSummary summary;
        private final List<SlotDelta> slotDeltas;

        InventoryDelta(
            EndpointKey endpoint,
            Kind kind,
            long previousGeneration,
            long generation,
            long previousFingerprint,
            long fingerprint,
            ContainerSummary summary,
            List<SlotDelta> slotDeltas
        ) {
            this.endpoint = endpoint;
            this.kind = kind;
            this.previousGeneration = previousGeneration;
            this.generation = generation;
            this.previousFingerprint = previousFingerprint;
            this.fingerprint = fingerprint;
            this.summary = summary;
            this.slotDeltas = (slotDeltas == null || slotDeltas.isEmpty())
                ? Collections.<SlotDelta>emptyList()
                : Collections.unmodifiableList(slotDeltas);
        }

        /** Returns the unmodifiable list of per-slot changes carried by this delta. */
        public List<SlotDelta> slotDeltas() {
            return slotDeltas;
        }

        /**
         * Encodes this delta as a {@link HostAbi#CMD_PORT_MIRROR_SYNC} payload matching
         * {@link HostCoreRuntime#encodePortMirrorSyncPayload}.
         */
        public byte[] toPortMirrorSyncPayload() {
            PortMirrorContainer.Slot[] slots = (kind == Kind.REMOVED || summary == null)
                ? new PortMirrorContainer.Slot[0]
                : summary.toPortSlots();
            return HostCoreRuntime.encodePortMirrorSyncPayload(
                endpoint.dim, endpoint.face, PortMirrorContainer.PORT_KIND_ITEM,
                endpoint.pos64(), generation, slots);
        }

        @Override
        public String toString() {
            return "InventoryDelta{endpoint=" + endpoint + ", kind=" + kind
                + ", gen=" + previousGeneration + "->" + generation
                + ", slotsChanged=" + slotDeltas.size() + "}";
        }
    }

    /** Decoded {@link HostAbi#CMD_STORAGE_TRANSFER} wire payload. */
    public static final class StorageTransferRequest {
        public final int dim;
        public final int x;
        public final int y;
        public final int z;
        public final int face;
        public final int modeFlags;
        public final int metaId;
        public final long delta;
        public final long playerEntityId;
        public final boolean simulate;
        public final boolean exactMeta;
        public final String itemId;

        /** Constructs a storage transfer request. */
        public StorageTransferRequest(
            int dim, int x, int y, int z, int face, int modeFlags, int metaId,
            long delta, long playerEntityId, String itemId
        ) {
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.face = face;
            this.modeFlags = modeFlags;
            this.metaId = metaId;
            this.delta = delta;
            this.playerEntityId = playerEntityId;
            this.simulate = (modeFlags & STORAGE_FLAG_SIMULATE) != 0;
            this.exactMeta = (modeFlags & STORAGE_FLAG_EXACT_META) != 0;
            this.itemId = itemId != null ? itemId : "";
        }

        /**
         * Decodes one 40-byte header plus UTF-8 item ID {@link HostAbi#CMD_STORAGE_TRANSFER}
         * payload, returning {@code null} when {@code payload} is truncated or invalid.
         */
        public static StorageTransferRequest decode(byte[] payload, int offset, int length, int extraFlags) {
            if (payload == null || offset < 0 || length < CMD_STORAGE_TRANSFER_HEADER_BYTES
                    || offset > payload.length - length) {
                return null;
            }
            int dim = Xxh64.le32(payload, offset);
            int x = Xxh64.le32(payload, offset + 4);
            int y = Xxh64.le32(payload, offset + 8);
            int z = Xxh64.le32(payload, offset + 12);
            int face = payload[offset + 16] & 0xFF;
            int modeFlags = (payload[offset + 17] & 0xFF) | extraFlags;
            int idLen = (payload[offset + 18] & 0xFF) | ((payload[offset + 19] & 0xFF) << 8);
            int metaId = Xxh64.le32(payload, offset + 20);
            long delta = Xxh64.le64(payload, offset + 24);
            long playerEntityId = Xxh64.le64(payload, offset + 32);
            int avail = length - CMD_STORAGE_TRANSFER_HEADER_BYTES;
            if (idLen > avail) {
                return null;
            }
            int useLen = idLen > 0 ? idLen : avail;
            String itemId = "";
            if (useLen > 0) {
                int start = offset + CMD_STORAGE_TRANSFER_HEADER_BYTES;
                int end = start + useLen;
                while (end > start && payload[end - 1] == 0) {
                    end--;
                }
                if (end > start) {
                    if (!ComponentInternBridge.isValidUtf8(payload, start, end - start)) {
                        return null;
                    }
                    itemId = new String(payload, start, end - start, StandardCharsets.UTF_8);
                }
            }
            return new StorageTransferRequest(dim, x, y, z, face, modeFlags, metaId, delta, playerEntityId, itemId);
        }

        /** Returns the {@link EndpointKey} for this request when {@link #face} is valid, else {@code null}. */
        public EndpointKey toEndpointKey() {
            return isValidFace(face) ? new EndpointKey(dim, x, y, z, face) : null;
        }
    }

    private static final class TrackedEndpoint {
        long generation;
        long fingerprint;
        int totalSlots;
        SlotSnapshot[] slots;

        TrackedEndpoint(long generation, long fingerprint, int totalSlots, SlotSnapshot[] slots) {
            this.generation = generation;
            this.fingerprint = fingerprint;
            this.totalSlots = totalSlots;
            this.slots = slots;
        }
    }

    // -------------------------------------------------------------------------
    // Constructors & static factories
    // -------------------------------------------------------------------------

    /**
     * Creates a bridge using {@code ops} and a fresh {@link ComponentInternBridge} without a
     * {@link ComponentInternBridge.StackSerializer} or diagnostics. Without a serializer, existing
     * non-empty stacks cannot be proved component-free and are skipped by extraction and merging.
     */
    public VanillaPortBusBridge(ContainerOps ops) {
        this(ops, new ComponentInternBridge(), null, null, DEFAULT_MAX_TRACKED_ENDPOINTS);
    }

    /** Creates a bridge using {@code ops}, {@code componentBridge}, optional {@code stackSerializer}, and optional {@code diag}. */
    public VanillaPortBusBridge(
        ContainerOps ops,
        ComponentInternBridge componentBridge,
        ComponentInternBridge.StackSerializer<Object> stackSerializer,
        HostDiagRing diag
    ) {
        this(ops, componentBridge, stackSerializer, diag, DEFAULT_MAX_TRACKED_ENDPOINTS);
    }

    /** Creates a bridge with an explicit cap on concurrently tracked endpoints. */
    public VanillaPortBusBridge(
        ContainerOps ops,
        ComponentInternBridge componentBridge,
        ComponentInternBridge.StackSerializer<Object> stackSerializer,
        HostDiagRing diag,
        int maxTrackedEndpoints
    ) {
        this.ops = Objects.requireNonNull(ops, "ops");
        this.componentBridge = Objects.requireNonNull(componentBridge, "componentBridge");
        this.stackSerializer = stackSerializer;
        this.diag = diag;
        this.maxTrackedEndpoints = Math.max(1, maxTrackedEndpoints);
    }

    /**
     * Binds reflective {@link MethodHandle} container operations for {@code mcVersion}
     * ({@link HostAbi#MC_1_7_10}, {@link HostAbi#MC_1_21_1}, or {@link HostAbi#MC_26_1_2})
     * via {@code symbols} with zero hardcoded obfuscated literals.
     */
    public static ReflectiveContainerOps bindReflective(
        int mcVersion,
        SymbolTable symbols,
        ClassLoader loader,
        ItemResolver itemResolver,
        HostDiagRing diag
    ) {
        return ReflectiveContainerOps.bind(mcVersion, symbols, loader, itemResolver, diag);
    }

    /** Creates a complete {@code VanillaPortBusBridge} backed by {@link ReflectiveContainerOps}. */
    public static VanillaPortBusBridge createReflective(
        int mcVersion,
        SymbolTable symbols,
        ClassLoader loader,
        ItemResolver itemResolver,
        ComponentInternBridge componentBridge,
        ComponentInternBridge.StackSerializer<Object> stackSerializer,
        HostDiagRing diag
    ) {
        ReflectiveContainerOps ops = bindReflective(mcVersion, symbols, loader, itemResolver, diag);
        ComponentInternBridge bridge = componentBridge != null ? componentBridge : new ComponentInternBridge();
        return new VanillaPortBusBridge(ops, bridge, stackSerializer, diag);
    }

    // -------------------------------------------------------------------------
    // Static helpers
    // -------------------------------------------------------------------------

    /** Returns {@code true} when {@code face} is in {@code 0..5} or equals {@link #FACE_NONE} (255). */
    public static boolean isValidFace(int face) {
        return PortMirrorContainer.isValidSide(face);
    }

    /** Returns {@code true} when {@code face} is one of the 6 canonical directional faces ({@code 0..5}). */
    public static boolean isDirectionalFace(int face) {
        return face >= FACE_DOWN && face <= FACE_EAST;
    }

    /** Returns the opposite canonical face ({@code 0..5}), or {@link #FACE_NONE} for non-directional values. */
    public static int oppositeFace(int face) {
        return isDirectionalFace(face) ? ProxyBlockFactory.oppositeFace(face) : FACE_NONE;
    }

    /**
     * Trims {@code rawItemId} and prepends {@code "minecraft:"} when no namespace colon is present.
     * Returns {@code ""} for {@code null} or blank input.
     */
    public static String normalizeItemId(String rawItemId) {
        if (rawItemId == null) {
            return "";
        }
        String trimmed = rawItemId.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.indexOf(':') < 0 ? ("minecraft:" + trimmed) : trimmed;
    }

    /**
     * Returns {@code true} when {@code obj} is a Marrow-generated {@code ProxyBlock} or
     * {@code ProxyTile}, a {@link PortMirrorContainer}, or a dynamic container proxy created
     * by {@link ProxyBlockFactory}.
     */
    public static boolean isMarrowProxy(Object obj) {
        if (obj == null) {
            return false;
        }
        if (obj instanceof PortMirrorContainer) {
            return true;
        }
        if (ProxyBlockFactory.unwrapPortContainer(obj) != null) {
            return true;
        }
        return PROXY_CLASS_CACHE.get(obj.getClass()).booleanValue();
    }

    /**
     * Applies one {@link InventoryDelta} into {@code store}, updating or removing the matching
     * {@link PortMirrorContainer} endpoint. Returns {@code true} on success.
     */
    public static boolean syncPortMirror(PortMirrorContainer.Store store, InventoryDelta delta) {
        if (store == null || delta == null) {
            return false;
        }
        EndpointKey k = delta.endpoint;
        if (delta.kind == InventoryDelta.Kind.REMOVED || delta.summary == null) {
            return store.removePort(k.dim, k.x, k.y, k.z, k.face);
        }
        return store.setPort(k.dim, k.x, k.y, k.z, k.face, 0, delta.summary.toPortSlots()) != null;
    }

    // -------------------------------------------------------------------------
    // Accessors & resolution
    // -------------------------------------------------------------------------

    /** Returns the bound {@link ContainerOps}. */
    public ContainerOps ops() {
        return ops;
    }

    /** Returns the {@link ComponentInternBridge} used for {@code metaId} matching and reconstruction. */
    public ComponentInternBridge componentBridge() {
        return componentBridge;
    }

    /** Returns the optional diagnostic ring, or {@code null}. */
    public HostDiagRing diag() {
        return diag;
    }

    /** Installs or clears the {@link DeltaListener} notified by polling methods. */
    public void setDeltaListener(DeltaListener listener) {
        this.deltaListener = listener;
    }

    /** Returns the currently installed {@link DeltaListener}, or {@code null}. */
    public DeltaListener deltaListener() {
        return deltaListener;
    }

    /** Returns the total number of non-fatal container or binding errors recorded by this bridge. */
    public long errorCount() {
        return errorCount.get();
    }

    /** Returns the total number of indeterminate slot-write events recorded for resync. */
    public long indeterminateCount() {
        return indeterminateCount.get();
    }

    /** Returns {@code true} when {@code container} is paused pending resync after an indeterminate write failure. */
    public boolean needsResync(Object container) {
        return isIndeterminate(container);
    }

    /** Clears the pending-resync flag for {@code container}. Returns {@code true} if it was flagged. */
    public boolean clearResync(Object container) {
        return clearIndeterminate(container);
    }

    /**
     * Resolves a vanilla container at {@code (level, x, y, z)}, returning {@code null} when none
     * exists or when the target is a Marrow proxy block or tile.
     */
    public Object resolveContainer(Object level, int x, int y, int z) {
        if (level == null || ops.isProxy(level)) {
            return null;
        }
        try {
            Object cont = ops.resolveContainer(level, x, y, z);
            if (cont == null || ops.isProxy(cont) || isMarrowProxy(cont)) {
                return null;
            }
            return cont;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "resolveContainer(" + x + "," + y + "," + z + ") failed: " + t);
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Face-aware transfer & query
    // -------------------------------------------------------------------------

    /**
     * Inserts up to {@code amount} of {@code (itemId, metaId)} into {@code container} through
     * {@code face}, merging into matching partial stacks first up to
     * {@code min(containerMaxStack, itemMaxStack)} and then filling empty allowed slots.
     *
     * <p>When {@code simulate} is {@code true}, performs zero container mutations and never calls
     * {@code setChanged()} / {@code markDirty()}. Stack merging always requires identical
     * {@code (itemId, metaId)} so component metadata is never silently discarded.
     */
    public TransferResult insertItem(
        Object container,
        int face,
        String itemId,
        int metaId,
        long amount,
        boolean simulate,
        boolean exactMeta
    ) {
        String normId = normalizeItemId(itemId);
        long itemHash = normId.isEmpty() ? 0L : Xxh64.hash(normId);
        if (amount <= 0L) {
            return TransferResult.reject(0L, simulate, normId, itemHash, metaId, RejectReason.ZERO_AMOUNT);
        }
        if (!isValidFace(face)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.INVALID_FACE);
        }
        if (container == null) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.NO_CONTAINER);
        }
        if (ops.isProxy(container) || isMarrowProxy(container)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.PROXY_SKIPPED);
        }
        if (isIndeterminate(container)) {
            recordError(DIAG_INDETERMINATE_STATE,
                "insertItem(" + normId + ", face=" + face + ") blocked: container requires resync");
            return TransferResult.rejectIndeterminate(amount, simulate, normId, itemHash, metaId);
        }
        if (normId.isEmpty() || AIR_ITEM_ID.equals(normId)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.EMPTY_OR_AIR_ITEM);
        }
        int effectiveMeta = metaId;
        byte[] canonicalMcp1 = null;
        if (effectiveMeta != ComponentInternBridge.META_ID_EMPTY) {
            if (effectiveMeta == ComponentInternBridge.META_ID_INVALID) {
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.INVALID_META);
            }
            if (stackSerializer == null) {
                warn(DIAG_META_INTERN_FAIL,
                    "Refusing insert with non-empty metaId=" + effectiveMeta + " without a StackSerializer");
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.INVALID_META);
            }
            canonicalMcp1 = componentBridge.lookupBytes(effectiveMeta);
            if (canonicalMcp1 == null) {
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.INVALID_META);
            }
        }

        long moved = 0L;
        int slotsTouched = 0;
        boolean errored = false;
        boolean aborted = false;
        boolean indeterminate = false;
        try {
            int size = ops.getContainerSize(container);
            if (size <= 0) {
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.NO_ACCESSIBLE_SLOTS);
            }
            boolean sidedFace = isDirectionalFace(face) && ops.isSided(container);
            int[] slots = resolveAccessibleSlots(container, size, face, sidedFace);
            if (slots.length == 0) {
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.NO_ACCESSIBLE_SLOTS);
            }
            Object probe = buildStack(normId, itemHash, 1, effectiveMeta, canonicalMcp1);
            if (probe == null || ops.isStackEmpty(probe)) {
                warn(DIAG_STACK_CREATE_FAIL, "Could not construct probe stack for " + normId + " metaId=" + effectiveMeta);
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta,
                    RejectReason.STACK_CREATE_FAILED);
            }

            long rem = amount;
            int probeLimit = ops.getMaxStackSizeForStack(container, probe);
            boolean skipLootReads = simulate && ops.hasPendingLootTable(container);

            // Pass 0: merge into matching partial stacks first.
            if (probeLimit > 0) {
                for (int i = 0; i < slots.length && rem > 0L; i++) {
                    int slot = slots[i];
                    Object cur = skipLootReads ? ops.emptyStack() : ops.getItem(container, slot);
                    if (ops.isStackEmpty(cur)) {
                        continue;
                    }
                    String curId = normalizeItemId(ops.getStackItemId(cur));
                    if (!normId.equals(curId)) {
                        continue;
                    }
                    int curMeta = resolveStackMeta(cur, true);
                    if (curMeta == ComponentInternBridge.META_ID_INVALID || curMeta != effectiveMeta) {
                        continue;
                    }
                    int limit = Math.min(probeLimit, Math.max(0, ops.getStackMaxSize(cur)));
                    int have = ops.getStackCount(cur);
                    if (have <= 0 || have >= limit) {
                        continue;
                    }
                    int space = limit - have;
                    if (!isInsertAllowed(container, slot, probe, face, sidedFace)) {
                        continue;
                    }
                    int add = (int) Math.min(rem, space);
                    if (!simulate) {
                        Object updated = ops.copyStackWithCount(cur, have + add);
                        if (updated == null) {
                            warn(DIAG_STACK_CREATE_FAIL,
                                "Could not copy stack for merge into slot " + slot + " (" + normId + ")");
                            continue;
                        }
                        boolean inPlace = (updated == cur);
                        try {
                            ops.setItem(container, slot, updated);
                        } catch (Throwable setErr) {
                            rethrowIfFatal(setErr);
                            SlotWriteOutcome outcome = reconcileSlotWrite(
                                ops, this, container, slot, cur, have, false,
                                normId, effectiveMeta, have + add, false, inPlace, setErr);
                            if (outcome == SlotWriteOutcome.COMMITTED) {
                                moved = satAdd(moved, add);
                                rem -= add;
                                slotsTouched++;
                            } else if (outcome == SlotWriteOutcome.INDETERMINATE) {
                                indeterminate = true;
                                markIndeterminate(container, slot);
                            }
                            errored = true;
                            aborted = true;
                            recordError(
                                outcome == SlotWriteOutcome.INDETERMINATE
                                    ? DIAG_INDETERMINATE_STATE
                                    : DIAG_INVOKE_ERROR,
                                "insertItem(" + normId + ", slot=" + slot + ", face=" + face
                                    + ") failed (" + outcome + "): " + setErr);
                            break;
                        }
                    }
                    moved = satAdd(moved, add);
                    rem -= add;
                    slotsTouched++;
                }

                // Pass 1: fill empty allowed slots.
                for (int i = 0; i < slots.length && rem > 0L && !aborted; i++) {
                    int slot = slots[i];
                    Object cur = skipLootReads ? ops.emptyStack() : ops.getItem(container, slot);
                    if (!ops.isStackEmpty(cur)) {
                        continue;
                    }
                    if (!isInsertAllowed(container, slot, probe, face, sidedFace)) {
                        continue;
                    }
                    int add = (int) Math.min(rem, probeLimit);
                    if (add <= 0) {
                        continue;
                    }
                    if (!simulate) {
                        Object created = buildStack(normId, itemHash, add, effectiveMeta, canonicalMcp1);
                        if (created == null || ops.isStackEmpty(created)) {
                            warn(DIAG_STACK_CREATE_FAIL,
                                "Could not construct stack of count " + add + " for " + normId + " metaId=" + effectiveMeta);
                            break;
                        }
                        try {
                            ops.setItem(container, slot, created);
                        } catch (Throwable setErr) {
                            rethrowIfFatal(setErr);
                            SlotWriteOutcome outcome = reconcileSlotWrite(
                                ops, this, container, slot, cur, 0, true,
                                normId, effectiveMeta, add, false, false, setErr);
                            if (outcome == SlotWriteOutcome.COMMITTED) {
                                moved = satAdd(moved, add);
                                rem -= add;
                                slotsTouched++;
                            } else if (outcome == SlotWriteOutcome.INDETERMINATE) {
                                indeterminate = true;
                                markIndeterminate(container, slot);
                            }
                            errored = true;
                            aborted = true;
                            recordError(
                                outcome == SlotWriteOutcome.INDETERMINATE
                                    ? DIAG_INDETERMINATE_STATE
                                    : DIAG_INVOKE_ERROR,
                                "insertItem(" + normId + ", slot=" + slot + ", face=" + face
                                    + ") failed (" + outcome + "): " + setErr);
                            break;
                        }
                    }
                    moved = satAdd(moved, add);
                    rem -= add;
                    slotsTouched++;
                }
            }

            if (!aborted && moved == 0L) {
                RejectReason reason = anySlotAllowsInsert(container, slots, probe, face, sidedFace)
                    ? RejectReason.FULL
                    : RejectReason.ITEM_NOT_ALLOWED;
                return TransferResult.reject(amount, simulate, normId, itemHash, effectiveMeta, reason);
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            errored = true;
            recordError(DIAG_INVOKE_ERROR, "insertItem(" + normId + ", face=" + face + ") failed: " + t);
        }

        if (!simulate && (moved > 0L || indeterminate)) {
            markContainerChanged(container);
        }
        return new TransferResult(
            amount, moved, simulate, normId, itemHash, effectiveMeta, slotsTouched,
            errored ? RejectReason.CONTAINER_ERROR : RejectReason.NONE, null, indeterminate);
    }

    /**
     * Endpoint-aware overload of {@link #insertItem(Object, int, String, int, long, boolean, boolean)}.
     * When {@code key} is already tracked and {@code simulate} is {@code false}, polls {@code key}
     * first so prior external edits are delivered before the write. If the call mutates
     * {@code container}, updates the tracked baseline so subsequent {@link #pollEndpoint} calls
     * only emit deltas for external edits.
     */
    public TransferResult insertItem(
        EndpointKey key,
        Object container,
        String itemId,
        int metaId,
        long amount,
        boolean simulate,
        boolean exactMeta
    ) {
        Objects.requireNonNull(key, "key");
        if (!pollTrackedBeforeTransfer(key, container, simulate, amount)) {
            return rejectPreTransferReadFailure(amount, simulate, itemId, metaId);
        }
        TransferResult res = insertItem(container, key.face, itemId, metaId, amount, simulate, exactMeta);
        if (res.mutated && !res.indeterminate) {
            refreshTrackedBaseline(key, container);
        }
        return res;
    }

    /**
     * Extracts up to {@code amount} of {@code itemId} (or the first extractable item when
     * {@code itemId} is {@code null} or blank) from {@code container} through {@code face}.
     *
     * <p>When {@code exactMeta} is {@code true}, strictly matches {@code metaId} via
     * {@link ComponentInternBridge}. When {@code exactMeta} is {@code false}, extracts stacks of
     * the matched {@code itemId} regardless of metadata and records the exact per-{@code metaId}
     * breakdown in {@link TransferResult#extractedStacks()}.
     *
     * <p>When {@code simulate} is {@code true}, performs zero container mutations and never calls
     * {@code setChanged()} / {@code markDirty()}.
     */
    public TransferResult extractItem(
        Object container,
        int face,
        String itemId,
        int metaId,
        long amount,
        boolean simulate,
        boolean exactMeta
    ) {
        String normId = normalizeItemId(itemId);
        long itemHash = normId.isEmpty() ? 0L : Xxh64.hash(normId);
        if (amount <= 0L) {
            return TransferResult.reject(0L, simulate, normId, itemHash, metaId, RejectReason.ZERO_AMOUNT);
        }
        if (!isValidFace(face)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.INVALID_FACE);
        }
        if (container == null) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.NO_CONTAINER);
        }
        if (ops.isProxy(container) || isMarrowProxy(container)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.PROXY_SKIPPED);
        }
        if (isIndeterminate(container)) {
            recordError(DIAG_INDETERMINATE_STATE,
                "extractItem(" + normId + ", face=" + face + ") blocked: container requires resync");
            return TransferResult.rejectIndeterminate(amount, simulate, normId, itemHash, metaId);
        }
        if (AIR_ITEM_ID.equals(normId)) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.EMPTY_OR_AIR_ITEM);
        }
        if (exactMeta && metaId == ComponentInternBridge.META_ID_INVALID) {
            return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.INVALID_META);
        }

        String lockedId = normId;
        long lockedHash = itemHash;
        int firstMeta = exactMeta ? metaId : ComponentInternBridge.META_ID_EMPTY;
        boolean hasFirstMeta = exactMeta;
        long moved = 0L;
        int slotsTouched = 0;
        boolean errored = false;
        boolean aborted = false;
        boolean indeterminate = false;
        boolean sawBlockedMatch = false;
        List<StackEntry> extracted = new ArrayList<StackEntry>(2);
        List<Integer> acquiredExtractedMetas = null;

        try {
            int size = ops.getContainerSize(container);
            if (size <= 0) {
                return TransferResult.reject(amount, simulate, normId, itemHash, metaId,
                    RejectReason.NO_ACCESSIBLE_SLOTS);
            }
            boolean sidedFace = isDirectionalFace(face) && ops.isSided(container);
            int[] slots = resolveAccessibleSlots(container, size, face, sidedFace);
            if (slots.length == 0) {
                return TransferResult.reject(amount, simulate, normId, itemHash, metaId,
                    RejectReason.NO_ACCESSIBLE_SLOTS);
            }

            boolean skipLootReads = simulate && ops.hasPendingLootTable(container);
            boolean readOnlyMeta = simulate || exactMeta;
            long rem = amount;
            for (int i = 0; i < slots.length && rem > 0L; i++) {
                int slot = slots[i];
                Object cur = skipLootReads ? ops.emptyStack() : ops.getItem(container, slot);
                if (ops.isStackEmpty(cur)) {
                    continue;
                }
                String curId = normalizeItemId(ops.getStackItemId(cur));
                if (curId.isEmpty() || AIR_ITEM_ID.equals(curId)) {
                    continue;
                }
                if (!lockedId.isEmpty() && !lockedId.equals(curId)) {
                    continue;
                }
                int curMeta = resolveStackMeta(cur, readOnlyMeta);
                boolean keepUntilExit = false;
                try {
                    if (curMeta == ComponentInternBridge.META_ID_INVALID
                            && (!simulate || exactMeta || stackSerializer == null)) {
                        continue;
                    }
                    if (exactMeta && curMeta != metaId) {
                        continue;
                    }
                    if (sidedFace && !ops.canTakeItemThroughFace(container, slot, cur, face)) {
                        sawBlockedMatch = true;
                        continue;
                    }
                    int have = ops.getStackCount(cur);
                    int want = (int) Math.min(rem, have);
                    if (want <= 0) {
                        continue;
                    }
                    int taken;
                    if (simulate) {
                        taken = want;
                    } else {
                        try {
                            taken = ops.shrinkSlot(container, slot, cur, want);
                        } catch (Throwable shrinkErr) {
                            rethrowIfFatal(shrinkErr);
                            int targetCount = have - want;
                            boolean targetEmpty = targetCount <= 0;
                            SlotWriteOutcome outcome;
                            if (shrinkErr instanceof SlotWriteException) {
                                SlotWriteException swe = (SlotWriteException) shrinkErr;
                                outcome = swe.outcome;
                                if (stackSerializer != null && outcome != SlotWriteOutcome.INDETERMINATE) {
                                    int expectedCount = (outcome == SlotWriteOutcome.COMMITTED) ? targetCount : have;
                                    boolean expectedEmpty = (outcome == SlotWriteOutcome.COMMITTED) && targetEmpty;
                                    if (!verifySlotMatches(
                                            container, slot, curId, curMeta, expectedCount, expectedEmpty, swe)) {
                                        outcome = SlotWriteOutcome.INDETERMINATE;
                                    }
                                }
                            } else {
                                outcome = reconcileSlotWrite(
                                    ops, this, container, slot, cur, have, false,
                                    curId, curMeta, targetCount, targetEmpty, false, shrinkErr);
                            }
                            if (outcome == SlotWriteOutcome.COMMITTED) {
                                if (lockedId.isEmpty()) {
                                    lockedId = curId;
                                    lockedHash = Xxh64.hash(curId);
                                }
                                if (!hasFirstMeta) {
                                    firstMeta = curMeta;
                                    hasFirstMeta = true;
                                }
                                accumulateExtracted(extracted, lockedId, lockedHash, curMeta, want);
                                moved = satAdd(moved, want);
                                rem = want >= rem ? 0L : (rem - want);
                                slotsTouched++;
                            } else if (outcome == SlotWriteOutcome.INDETERMINATE) {
                                indeterminate = true;
                                markIndeterminate(container, slot);
                            }
                            errored = true;
                            aborted = true;
                            recordError(
                                outcome == SlotWriteOutcome.INDETERMINATE
                                    ? DIAG_INDETERMINATE_STATE
                                    : DIAG_INVOKE_ERROR,
                                "extractItem(" + (lockedId.isEmpty() ? curId : lockedId)
                                    + ", slot=" + slot + ", face=" + face
                                    + ") failed (" + outcome + "): " + shrinkErr);
                            break;
                        }
                    }
                    if (taken <= 0) {
                        continue;
                    }
                    if (lockedId.isEmpty()) {
                        lockedId = curId;
                        lockedHash = Xxh64.hash(curId);
                    }
                    if (!hasFirstMeta) {
                        firstMeta = curMeta;
                        hasFirstMeta = true;
                    }
                    accumulateExtracted(extracted, lockedId, lockedHash, curMeta, taken);
                    if (!readOnlyMeta && isTrackedMetaId(curMeta)) {
                        if (acquiredExtractedMetas == null) {
                            acquiredExtractedMetas = new ArrayList<Integer>(2);
                        }
                        acquiredExtractedMetas.add(Integer.valueOf(curMeta));
                        keepUntilExit = true;
                    }
                    moved = satAdd(moved, taken);
                    rem = taken >= rem ? 0L : (rem - taken);
                    slotsTouched++;
                } finally {
                    if (!readOnlyMeta && !keepUntilExit) {
                        releaseMeta(curMeta);
                    }
                }
            }

            if (!aborted && moved == 0L) {
                RejectReason reason = sawBlockedMatch ? RejectReason.ITEM_NOT_ALLOWED : RejectReason.NOT_FOUND;
                return TransferResult.reject(amount, simulate, lockedId, lockedHash, firstMeta, reason);
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            errored = true;
            recordError(DIAG_INVOKE_ERROR, "extractItem(" + lockedId + ", face=" + face + ") failed: " + t);
        } finally {
            if (acquiredExtractedMetas != null) {
                for (int i = 0; i < acquiredExtractedMetas.size(); i++) {
                    releaseMeta(acquiredExtractedMetas.get(i).intValue());
                }
            }
        }

        if (!simulate && (moved > 0L || indeterminate)) {
            markContainerChanged(container);
        }
        return new TransferResult(
            amount, moved, simulate, lockedId, lockedHash, firstMeta, slotsTouched,
            errored ? RejectReason.CONTAINER_ERROR : RejectReason.NONE, extracted, indeterminate);
    }

    /**
     * Endpoint-aware overload of {@link #extractItem(Object, int, String, int, long, boolean, boolean)}.
     * When {@code key} is already tracked and {@code simulate} is {@code false}, polls {@code key}
     * first so prior external edits are delivered before the write. If the call mutates
     * {@code container}, updates the tracked baseline so subsequent {@link #pollEndpoint} calls
     * only emit deltas for external edits.
     */
    public TransferResult extractItem(
        EndpointKey key,
        Object container,
        String itemId,
        int metaId,
        long amount,
        boolean simulate,
        boolean exactMeta
    ) {
        Objects.requireNonNull(key, "key");
        if (!pollTrackedBeforeTransfer(key, container, simulate, amount)) {
            return rejectPreTransferReadFailure(amount, simulate, itemId, metaId);
        }
        TransferResult res = extractItem(container, key.face, itemId, metaId, amount, simulate, exactMeta);
        if (res.mutated && !res.indeterminate) {
            refreshTrackedBaseline(key, container);
        }
        return res;
    }

    /**
     * Performs a signed transfer: positive {@code signedDelta} inserts, negative extracts, and
     * {@code 0} returns a rejected {@link RejectReason#ZERO_AMOUNT} result.
     */
    public TransferResult transfer(
        Object container,
        int face,
        String itemId,
        int metaId,
        long signedDelta,
        boolean simulate,
        boolean exactMeta
    ) {
        if (signedDelta == 0L) {
            String norm = normalizeItemId(itemId);
            return TransferResult.reject(0L, simulate, norm, norm.isEmpty() ? 0L : Xxh64.hash(norm),
                metaId, RejectReason.ZERO_AMOUNT);
        }
        if (signedDelta > 0L) {
            return insertItem(container, face, itemId, metaId, signedDelta, simulate, exactMeta);
        }
        long amount = signedDelta == Long.MIN_VALUE ? Long.MAX_VALUE : -signedDelta;
        return extractItem(container, face, itemId, metaId, amount, simulate, exactMeta);
    }

    /** Resolves the container referenced by {@code req} in {@code level} and executes the signed transfer. */
    public TransferResult executeStorageTransfer(Object level, StorageTransferRequest req) {
        if (req == null) {
            return TransferResult.reject(0L, false, "", 0L, ComponentInternBridge.META_ID_EMPTY,
                RejectReason.ZERO_AMOUNT);
        }
        Object cont = resolveContainer(level, req.x, req.y, req.z);
        EndpointKey key = req.toEndpointKey();
        if (key == null) {
            long reqAmt = req.delta == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(req.delta);
            String norm = normalizeItemId(req.itemId);
            return TransferResult.reject(reqAmt, req.simulate, norm, norm.isEmpty() ? 0L : Xxh64.hash(norm),
                req.metaId, RejectReason.INVALID_FACE);
        }
        if (req.delta > 0L) {
            return insertItem(key, cont, req.itemId, req.metaId, req.delta, req.simulate, req.exactMeta);
        }
        if (req.delta < 0L) {
            long amt = req.delta == Long.MIN_VALUE ? Long.MAX_VALUE : -req.delta;
            return extractItem(key, cont, req.itemId, req.metaId, amt, req.simulate, req.exactMeta);
        }
        return transfer(cont, req.face, req.itemId, req.metaId, 0L, req.simulate, req.exactMeta);
    }

    /**
     * Queries a face-filtered snapshot, item totals, access bitmask, and deterministic 64-bit
     * fingerprint for {@code container} through {@code face}. Skips reading slots of containers
     * with a pending (un-unpacked) loot table so querying never triggers loot generation.
     */
    public ContainerSummary querySummary(Object container, int face) {
        return querySummary(container, face, false);
    }

    /**
     * Overload of {@link #querySummary(Object, int)}. When {@code readOnlyMeta} is {@code true},
     * looks up existing component metadata IDs without inserting new entries into
     * {@link ComponentInternBridge}.
     */
    public ContainerSummary querySummary(Object container, int face, boolean readOnlyMeta) {
        ContainerSummary summary = querySummaryInternal(container, face, readOnlyMeta);
        if (summary == null) {
            return ContainerSummary.absent(face, false);
        }
        if (!readOnlyMeta) {
            releaseSummary(summary);
        }
        return summary;
    }

    /**
     * Returns {@code null} when reading a present container throws, distinguishing transient read
     * failures from confirmed absence or proxy replacement. When {@code readOnlyMeta} is
     * {@code false} and the returned summary is present, the caller takes ownership of one
     * {@link ComponentInternBridge} reference per slot carrying a tracked {@code metaId}.
     */
    private ContainerSummary querySummaryInternal(Object container, int face, boolean readOnlyMeta) {
        if (!isValidFace(face) || container == null) {
            return ContainerSummary.absent(face, false);
        }
        List<SlotSnapshot> list = null;
        boolean transferOwnership = false;
        try {
            if (ops.isProxy(container) || isMarrowProxy(container)) {
                return ContainerSummary.absent(face, true);
            }
            int totalSlots = Math.max(0, ops.getContainerSize(container));
            int containerMax = Math.max(0, ops.getMaxStackSize(container));
            boolean sidedFace = isDirectionalFace(face) && ops.isSided(container);
            boolean skipLootReads = ops.hasPendingLootTable(container);
            int[] accessible = totalSlots > 0
                ? resolveAccessibleSlots(container, totalSlots, face, sidedFace)
                : EMPTY_INTS;
            list = new ArrayList<SlotSnapshot>(accessible.length);
            int nonEmpty = 0;
            long totalItems = 0L;
            boolean anyInsert = false;
            boolean anyExtract = false;

            for (int i = 0; i < accessible.length; i++) {
                int slot = accessible[i];
                Object cur = skipLootReads ? ops.emptyStack() : ops.getItem(container, slot);
                if (ops.isStackEmpty(cur)) {
                    list.add(new SlotSnapshot(slot, "", 0L, ComponentInternBridge.META_ID_EMPTY,
                        0, containerMax, true, false));
                    anyInsert = true;
                    continue;
                }
                String curId = normalizeItemId(ops.getStackItemId(cur));
                long curHash = curId.isEmpty() ? 0L : Xxh64.hash(curId);
                int count = Math.max(0, ops.getStackCount(cur));
                int curMeta = count == 0
                    ? ComponentInternBridge.META_ID_EMPTY
                    : resolveStackMeta(cur, readOnlyMeta);
                boolean slotAdded = false;
                try {
                    int maxStack = Math.max(0, Math.min(containerMax, ops.getStackMaxSize(cur)));
                    boolean canExtract = !sidedFace || ops.canTakeItemThroughFace(container, slot, cur, face);
                    boolean canInsert = true;
                    list.add(new SlotSnapshot(slot, curId, curHash, curMeta, count, maxStack, canInsert, canExtract));
                    slotAdded = true;
                    if (count > 0 && curHash != 0L) {
                        nonEmpty++;
                        totalItems = satAdd(totalItems, count);
                    }
                    if (canInsert) {
                        anyInsert = true;
                    }
                    if (canExtract) {
                        anyExtract = true;
                    }
                } finally {
                    if (!slotAdded && !readOnlyMeta) {
                        releaseMeta(curMeta);
                    }
                }
            }

            int accessMask = (anyInsert ? PortMirrorContainer.PORT_DIR_INSERT : 0)
                | (anyExtract ? PortMirrorContainer.PORT_DIR_EXTRACT : 0);
            long fp = computeFingerprint(face, totalSlots, list);
            ContainerSummary result = new ContainerSummary(
                true, false, sidedFace, face, totalSlots, containerMax,
                accessible, list, nonEmpty, totalItems, accessMask, fp, skipLootReads);
            transferOwnership = true;
            return result;
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "querySummary(face=" + face + ") failed: " + t);
            return null;
        } finally {
            if (!transferOwnership && !readOnlyMeta) {
                releaseSlotList(list);
            }
        }
    }

    /** Convenience method combining {@link #resolveContainer} and {@link #querySummary}. */
    public ContainerSummary queryWorldSummary(Object level, int x, int y, int z, int face) {
        Object cont = resolveContainer(level, x, y, z);
        return querySummary(cont, face);
    }

    // -------------------------------------------------------------------------
    // Per-endpoint generation, fingerprint & InventoryDelta tracking
    // -------------------------------------------------------------------------

    /**
     * Polls one endpoint and emits (and returns) an {@link InventoryDelta} if the container was
     * newly observed, modified externally, or removed/replaced by a proxy. Returns {@code null}
     * when unchanged.
     */
    private static final class PollResult {
        static final PollResult UNCHANGED = new PollResult(null, false);
        static final PollResult READ_FAILED = new PollResult(null, true);
        final InventoryDelta delta;
        final boolean readFailed;

        PollResult(InventoryDelta delta, boolean readFailed) {
            this.delta = delta;
            this.readFailed = readFailed;
        }
    }

    public InventoryDelta pollEndpoint(EndpointKey key, Object container) {
        return pollEndpointInternal(key, container, false).delta;
    }

    private PollResult pollEndpointInternal(EndpointKey key, Object container, boolean onlyIfTracked) {
        Objects.requireNonNull(key, "key");
        if (onlyIfTracked && !isTracked(key)) {
            return PollResult.UNCHANGED;
        }
        boolean absent;
        try {
            absent = (container == null || ops.isProxy(container) || isMarrowProxy(container));
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "pollEndpoint(face=" + key.face + ") proxy check failed: " + t);
            return PollResult.READ_FAILED;
        }
        ContainerSummary summary = null;
        boolean summaryOwned = false;
        SlotSnapshot[] slotsToRelease = null;
        InventoryDelta delta = null;
        boolean overflow = false;
        try {
            if (!absent) {
                summary = querySummaryInternal(container, key.face, false);
                if (summary == null) {
                    return PollResult.READ_FAILED;
                }
                if (summary.present) {
                    summaryOwned = true;
                } else {
                    summary = null;
                }
            }
            if (summary != null && !summary.lootReadsSkipped) {
                clearIndeterminateCovered(container, summary.accessibleSlots, summary.totalSlots);
            }

            synchronized (trackerLock) {
                TrackedEndpoint prev = tracked.get(key);
                if (onlyIfTracked && prev == null) {
                    // Untracked concurrently; do not re-register or emit ADDED.
                } else if (summary == null) {
                    if (prev != null) {
                        List<SlotDelta> slotDeltas = diffSlotsRemoved(prev.slots);
                        tracked.remove(key);
                        slotsToRelease = prev.slots;
                        delta = new InventoryDelta(
                            key, InventoryDelta.Kind.REMOVED, prev.generation, prev.generation + 1L,
                            prev.fingerprint, 0L, null, slotDeltas);
                    }
                } else {
                    SlotSnapshot[] currSlots = summary.slots().toArray(new SlotSnapshot[summary.accessibleSlotCount()]);
                    if (prev == null) {
                        if (tracked.size() >= maxTrackedEndpoints) {
                            overflow = true;
                        } else {
                            List<SlotDelta> slotDeltas = diffSlotsAdded(currSlots);
                            tracked.put(key, new TrackedEndpoint(1L, summary.fingerprint, summary.totalSlots, currSlots));
                            summaryOwned = false;
                            delta = new InventoryDelta(
                                key, InventoryDelta.Kind.ADDED, 0L, 1L,
                                0L, summary.fingerprint, summary, slotDeltas);
                        }
                    } else if (prev.fingerprint != summary.fingerprint
                            || prev.totalSlots != summary.totalSlots
                            || !slotsEqual(prev.slots, currSlots)) {
                        long prevGen = prev.generation;
                        long prevFp = prev.fingerprint;
                        long nextGen = prevGen + 1L;
                        SlotSnapshot[] oldSlots = prev.slots;
                        List<SlotDelta> slotDeltas = diffSlots(oldSlots, currSlots);
                        prev.generation = nextGen;
                        prev.fingerprint = summary.fingerprint;
                        prev.totalSlots = summary.totalSlots;
                        prev.slots = currSlots;
                        summaryOwned = false;
                        slotsToRelease = oldSlots;
                        delta = new InventoryDelta(
                            key, InventoryDelta.Kind.MODIFIED, prevGen, nextGen,
                            prevFp, summary.fingerprint, summary, slotDeltas);
                    }
                }
            }
        } finally {
            if (summaryOwned) {
                releaseSummary(summary);
            }
            if (slotsToRelease != null) {
                releaseSlots(slotsToRelease);
            }
        }
        if (overflow) {
            warn(DIAG_TRACKER_FULL, "Tracked endpoint limit (" + maxTrackedEndpoints + ") reached; skipping " + key);
            return PollResult.UNCHANGED;
        }
        if (delta != null) {
            notifyDelta(delta);
            return new PollResult(delta, false);
        }
        return PollResult.UNCHANGED;
    }

    /** Convenience overload creating an {@link EndpointKey} from coordinates and face. */
    public InventoryDelta pollEndpoint(int dim, int x, int y, int z, int face, Object container) {
        return pollEndpoint(new EndpointKey(dim, x, y, z, face), container);
    }

    /** Resolves {@code key} inside {@code level} and calls {@link #pollEndpoint(EndpointKey, Object)}. */
    public InventoryDelta pollWorldEndpoint(Object level, EndpointKey key) {
        Objects.requireNonNull(key, "key");
        return pollEndpoint(key, resolveContainer(level, key.x, key.y, key.z));
    }

    /** Polls every entry in {@code containers} and returns all emitted {@link InventoryDelta} records. */
    public List<InventoryDelta> pollEndpoints(Map<EndpointKey, Object> containers) {
        if (containers == null || containers.isEmpty()) {
            return Collections.emptyList();
        }
        List<InventoryDelta> deltas = new ArrayList<InventoryDelta>();
        for (Map.Entry<EndpointKey, Object> e : containers.entrySet()) {
            InventoryDelta d = pollEndpoint(e.getKey(), e.getValue());
            if (d != null) {
                deltas.add(d);
            }
        }
        return deltas;
    }

    /** Polls every currently tracked endpoint using {@code resolver} and returns all emitted deltas. */
    public List<InventoryDelta> pollAllTracked(ContainerResolver resolver) {
        Objects.requireNonNull(resolver, "resolver");
        List<EndpointKey> keys;
        synchronized (trackerLock) {
            if (tracked.isEmpty()) {
                return Collections.emptyList();
            }
            keys = new ArrayList<EndpointKey>(tracked.keySet());
        }
        List<InventoryDelta> deltas = new ArrayList<InventoryDelta>();
        for (int i = 0; i < keys.size(); i++) {
            EndpointKey key = keys.get(i);
            Object cont = null;
            try {
                cont = resolver.resolve(key);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                recordError(DIAG_INVOKE_ERROR, "ContainerResolver failed for " + key + ": " + t);
                continue;
            }
            InventoryDelta d = pollEndpoint(key, cont);
            if (d != null) {
                deltas.add(d);
            }
        }
        return deltas;
    }

    /**
     * Advances the stored generation and fingerprint for an already-tracked {@code key} without
     * notifying {@link #deltaListener()}, used after bridge-initiated mutations so only external
     * hopper/player changes trigger {@link InventoryDelta} callbacks.
     *
     * @return {@code true} if {@code key} was tracked and its baseline changed.
     */
    public boolean refreshTrackedBaseline(EndpointKey key, Object container) {
        Objects.requireNonNull(key, "key");
        synchronized (trackerLock) {
            if (!tracked.containsKey(key)) {
                return false;
            }
        }
        boolean absent;
        try {
            absent = (container == null || ops.isProxy(container) || isMarrowProxy(container));
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "refreshTrackedBaseline(face=" + key.face + ") proxy check failed: " + t);
            return false;
        }
        ContainerSummary summary = null;
        boolean summaryOwned = false;
        SlotSnapshot[] slotsToRelease = null;
        try {
            if (!absent) {
                summary = querySummaryInternal(container, key.face, false);
                if (summary == null) {
                    return false;
                }
                if (summary.present) {
                    summaryOwned = true;
                } else {
                    summary = null;
                }
            }
            if (summary != null && !summary.lootReadsSkipped) {
                clearIndeterminateCovered(container, summary.accessibleSlots, summary.totalSlots);
            }
            synchronized (trackerLock) {
                TrackedEndpoint prev = tracked.get(key);
                if (prev == null) {
                    return false;
                }
                if (summary == null) {
                    tracked.remove(key);
                    slotsToRelease = prev.slots;
                    return true;
                }
                SlotSnapshot[] currSlots = summary.slots().toArray(new SlotSnapshot[summary.accessibleSlotCount()]);
                if (prev.fingerprint == summary.fingerprint
                        && prev.totalSlots == summary.totalSlots
                        && slotsEqual(prev.slots, currSlots)) {
                    return false;
                }
                slotsToRelease = prev.slots;
                prev.generation++;
                prev.fingerprint = summary.fingerprint;
                prev.totalSlots = summary.totalSlots;
                prev.slots = currSlots;
                summaryOwned = false;
                return true;
            }
        } finally {
            if (summaryOwned) {
                releaseSummary(summary);
            }
            if (slotsToRelease != null) {
                releaseSlots(slotsToRelease);
            }
        }
    }

    /** Returns the current generation for {@code key}, or {@code 0} if not tracked. */
    public long endpointGeneration(EndpointKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (trackerLock) {
            TrackedEndpoint e = tracked.get(key);
            return e != null ? e.generation : 0L;
        }
    }

    /** Returns the last recorded 64-bit fingerprint for {@code key}, or {@code 0} if not tracked. */
    public long endpointFingerprint(EndpointKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (trackerLock) {
            TrackedEndpoint e = tracked.get(key);
            return e != null ? e.fingerprint : 0L;
        }
    }

    /** Returns {@code true} when {@code key} is currently tracked. */
    public boolean isTracked(EndpointKey key) {
        Objects.requireNonNull(key, "key");
        synchronized (trackerLock) {
            return tracked.containsKey(key);
        }
    }

    /** Stops tracking {@code key} without emitting a delta. Returns {@code true} if it was present. */
    public boolean untrackEndpoint(EndpointKey key) {
        Objects.requireNonNull(key, "key");
        TrackedEndpoint removed;
        synchronized (trackerLock) {
            removed = tracked.remove(key);
        }
        if (removed != null) {
            releaseSlots(removed.slots);
            return true;
        }
        return false;
    }

    /**
     * Returns all currently tracked {@link EndpointKey}s at block coordinates {@code (dim, x, y, z)}
     * (excluding {@code excludeFace} when {@code excludeFace >= 0}), or an empty list when none exist.
     */
    public List<EndpointKey> trackedEndpointsAt(int dim, int x, int y, int z, int excludeFace) {
        List<EndpointKey> hits = null;
        synchronized (trackerLock) {
            if (tracked.isEmpty()) {
                return Collections.emptyList();
            }
            for (EndpointKey k : tracked.keySet()) {
                if (k.dim == dim && k.x == x && k.y == y && k.z == z && k.face != excludeFace) {
                    if (hits == null) {
                        hits = new ArrayList<EndpointKey>(2);
                    }
                    hits.add(k);
                }
            }
        }
        return hits != null ? hits : Collections.<EndpointKey>emptyList();
    }

    /**
     * Removes all currently tracked endpoints whose block coordinates fall inside chunk
     * {@code (dim, cx, cz)}, emitting and returning one {@link InventoryDelta.Kind#REMOVED} delta
     * per removed endpoint so mirrors purge unloaded containers.
     */
    public List<InventoryDelta> untrackChunk(int dim, int cx, int cz) {
        List<InventoryDelta> deltas = null;
        List<SlotSnapshot[]> removedSlots = null;
        synchronized (trackerLock) {
            if (tracked.isEmpty()) {
                return Collections.emptyList();
            }
            Iterator<Map.Entry<EndpointKey, TrackedEndpoint>> it = tracked.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<EndpointKey, TrackedEndpoint> entry = it.next();
                EndpointKey k = entry.getKey();
                if (k.dim == dim && (k.x >> 4) == cx && (k.z >> 4) == cz) {
                    TrackedEndpoint prev = entry.getValue();
                    List<SlotDelta> slotDeltas = diffSlotsRemoved(prev.slots);
                    if (deltas == null) {
                        deltas = new ArrayList<InventoryDelta>();
                        removedSlots = new ArrayList<SlotSnapshot[]>();
                    }
                    deltas.add(new InventoryDelta(
                        k, InventoryDelta.Kind.REMOVED, prev.generation, prev.generation + 1L,
                        prev.fingerprint, 0L, null, slotDeltas));
                    removedSlots.add(prev.slots);
                    it.remove();
                }
            }
        }
        if (deltas == null) {
            return Collections.emptyList();
        }
        for (int i = 0; i < removedSlots.size(); i++) {
            releaseSlots(removedSlots.get(i));
        }
        for (int i = 0; i < deltas.size(); i++) {
            notifyDelta(deltas.get(i));
        }
        return deltas;
    }

    /**
     * Forces a fresh snapshot publication for {@code key} even when the local tracker baseline
     * already matches {@code container} (for example after a partial or rejected
     * {@link HostAbi#CMD_STORAGE_TRANSFER} whose optimistic native mirror must be reconciled).
     */
    public InventoryDelta forceRepublishEndpoint(EndpointKey key, Object container) {
        Objects.requireNonNull(key, "key");
        boolean wasTracked = untrackEndpoint(key);
        InventoryDelta delta = pollEndpoint(key, container);
        if (delta == null && wasTracked) {
            delta = new InventoryDelta(
                key, InventoryDelta.Kind.REMOVED, 1L, 2L, 0L, 0L, null, Collections.<SlotDelta>emptyList());
            notifyDelta(delta);
        }
        return delta;
    }

    /** Removes all tracked endpoints belonging to {@code dim} and returns how many were removed. */
    public int clearDimension(int dim) {
        List<SlotSnapshot[]> removedSlots = null;
        synchronized (trackerLock) {
            Iterator<Map.Entry<EndpointKey, TrackedEndpoint>> it = tracked.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<EndpointKey, TrackedEndpoint> entry = it.next();
                if (entry.getKey().dim == dim) {
                    if (removedSlots == null) {
                        removedSlots = new ArrayList<SlotSnapshot[]>();
                    }
                    removedSlots.add(entry.getValue().slots);
                    it.remove();
                }
            }
        }
        if (removedSlots == null) {
            return 0;
        }
        for (int i = 0; i < removedSlots.size(); i++) {
            releaseSlots(removedSlots.get(i));
        }
        return removedSlots.size();
    }

    /** Clears all tracked endpoints without emitting deltas. */
    public void clearTracked() {
        List<SlotSnapshot[]> removedSlots = null;
        synchronized (trackerLock) {
            if (!tracked.isEmpty()) {
                removedSlots = new ArrayList<SlotSnapshot[]>(tracked.size());
                for (TrackedEndpoint entry : tracked.values()) {
                    removedSlots.add(entry.slots);
                }
                tracked.clear();
            }
        }
        if (removedSlots != null) {
            for (int i = 0; i < removedSlots.size(); i++) {
                releaseSlots(removedSlots.get(i));
            }
        }
    }

    /** Returns the number of currently tracked endpoints. */
    public int trackedCount() {
        synchronized (trackerLock) {
            return tracked.size();
        }
    }

    // -------------------------------------------------------------------------
    // Internal transfer & diff helpers
    // -------------------------------------------------------------------------

    private int[] resolveAccessibleSlots(Object container, int size, int face, boolean sidedFace) {
        if (!sidedFace) {
            int[] all = new int[size];
            for (int i = 0; i < size; i++) {
                all[i] = i;
            }
            return all;
        }
        int[] raw = ops.getSlotsForFace(container, face);
        if (raw == null || raw.length == 0) {
            return EMPTY_INTS;
        }
        int[] dedup = new int[Math.min(raw.length, size)];
        int count = 0;
        if (size <= 4096) {
            boolean[] seen = new boolean[size];
            for (int i = 0; i < raw.length; i++) {
                int s = raw[i];
                if (s >= 0 && s < size && !seen[s]) {
                    seen[s] = true;
                    dedup[count++] = s;
                }
            }
        } else {
            BitSet seen = new BitSet();
            for (int i = 0; i < raw.length; i++) {
                int s = raw[i];
                if (s >= 0 && s < size && !seen.get(s)) {
                    seen.set(s);
                    dedup[count++] = s;
                }
            }
        }
        return count == dedup.length ? dedup : Arrays.copyOf(dedup, count);
    }

    private boolean isInsertAllowed(Object container, int slot, Object probe, int face, boolean sidedFace) {
        if (!ops.canPlaceItem(container, slot, probe)) {
            return false;
        }
        return !sidedFace || ops.canPlaceItemThroughFace(container, slot, probe, face);
    }

    private boolean anySlotAllowsInsert(Object container, int[] slots, Object probe, int face, boolean sidedFace) {
        for (int i = 0; i < slots.length; i++) {
            if (isInsertAllowed(container, slots[i], probe, face, sidedFace)) {
                return true;
            }
        }
        return false;
    }

    private boolean pollTrackedBeforeTransfer(EndpointKey key, Object container, boolean simulate, long amount) {
        if (simulate || amount <= 0L || container == null || isIndeterminate(container) || !isTracked(key)) {
            return true;
        }
        if (isMarrowProxy(container)) {
            return true;
        }
        try {
            if (ops.isProxy(container)) {
                return true;
            }
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "pre-transfer proxy check failed for " + key + ": " + t);
            return false;
        }
        return !pollEndpointInternal(key, container, true).readFailed;
    }

    private static TransferResult rejectPreTransferReadFailure(
        long amount,
        boolean simulate,
        String itemId,
        int metaId
    ) {
        String normId = normalizeItemId(itemId);
        long itemHash = normId.isEmpty() ? 0L : Xxh64.hash(normId);
        return TransferResult.reject(amount, simulate, normId, itemHash, metaId, RejectReason.CONTAINER_ERROR);
    }

    private static boolean isTrackedMetaId(int metaId) {
        return metaId != ComponentInternBridge.META_ID_EMPTY
            && metaId != ComponentInternBridge.META_ID_INVALID;
    }

    private void releaseMeta(int metaId) {
        if (isTrackedMetaId(metaId)) {
            componentBridge.release(metaId);
        }
    }

    private void releaseSlots(SlotSnapshot[] slots) {
        if (slots == null) {
            return;
        }
        for (int i = 0; i < slots.length; i++) {
            SlotSnapshot s = slots[i];
            if (s != null) {
                releaseMeta(s.metaId);
            }
        }
    }

    private void releaseSlotList(List<SlotSnapshot> slots) {
        if (slots == null) {
            return;
        }
        for (int i = 0; i < slots.size(); i++) {
            releaseMeta(slots.get(i).metaId);
        }
    }

    private void releaseSummary(ContainerSummary summary) {
        if (summary != null && summary.present) {
            releaseSlotList(summary.slots());
        }
    }

    private int resolveStackMeta(Object stack, boolean readOnly) {
        if (stack == null) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        if (stackSerializer == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (readOnly) {
            byte[] raw = stackSerializer.encodeComponents(stack);
            if (raw == null || raw.length == 0) {
                return ComponentInternBridge.META_ID_EMPTY;
            }
            return componentBridge.lookupIdByBytes(raw, 0, raw.length);
        }
        int metaId = componentBridge.internStack(stack, stackSerializer);
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            warn(DIAG_META_INTERN_FAIL, "Failed to intern component metadata for stack of type "
                + stack.getClass().getName());
        }
        return metaId;
    }

    private Object buildStack(String normItemId, long itemHash, int count, int metaId, byte[] canonicalMcp1) {
        if (count <= 0 || normItemId.isEmpty()) {
            return ops.emptyStack();
        }
        if (metaId != ComponentInternBridge.META_ID_EMPTY && canonicalMcp1 == null) {
            return null;
        }
        if (stackSerializer != null) {
            Object decoded = componentBridge.decodeStack(itemHash, count, metaId, stackSerializer);
            if (decoded != null) {
                return decoded;
            }
        }
        return ops.createStack(normItemId, count, metaId, canonicalMcp1);
    }

    private enum SlotWriteOutcome {
        COMMITTED,
        ROLLED_BACK,
        INDETERMINATE
    }

    private static final class SlotWriteException extends IllegalStateException {
        private static final long serialVersionUID = 1L;
        final SlotWriteOutcome outcome;

        SlotWriteException(SlotWriteOutcome outcome, String message, Throwable cause) {
            super(message, cause);
            this.outcome = outcome;
        }
    }

    private static final class WeakIdentityKey extends WeakReference<Object> {
        private final int hash;

        WeakIdentityKey(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.hash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof WeakIdentityKey)) {
                return false;
            }
            Object a = get();
            Object b = ((WeakIdentityKey) o).get();
            return a != null && a == b;
        }
    }

    private static final class IndeterminateState {
        boolean allSlots;
        final BitSet slots = new BitSet();

        void mark(int slot) {
            if (slot == INDETERMINATE_ALL_SLOTS || slot < 0) {
                allSlots = true;
                slots.clear();
            } else if (!allSlots) {
                slots.set(slot);
            }
        }

        boolean clearCovered(int[] coveredSlots, int totalSlots) {
            if (allSlots) {
                if (totalSlots <= 0 || coveredSlots == null || coveredSlots.length < totalSlots) {
                    return false;
                }
                BitSet seen = new BitSet(totalSlots);
                for (int i = 0; i < coveredSlots.length; i++) {
                    int s = coveredSlots[i];
                    if (s >= 0 && s < totalSlots) {
                        seen.set(s);
                    }
                }
                if (seen.cardinality() >= totalSlots) {
                    allSlots = false;
                    slots.clear();
                    return true;
                }
                return false;
            }
            if (coveredSlots != null) {
                for (int i = 0; i < coveredSlots.length; i++) {
                    int s = coveredSlots[i];
                    if (s >= 0) {
                        slots.clear(s);
                    }
                }
            }
            return slots.isEmpty();
        }
    }

    private void expungeStaleIndeterminateLocked() {
        Reference<?> ref;
        while ((ref = indeterminateQueue.poll()) != null) {
            indeterminateContainers.remove(ref);
        }
    }

    private void markIndeterminate(Object container, int slot) {
        indeterminateCount.incrementAndGet();
        if (container == null) {
            return;
        }
        synchronized (trackerLock) {
            expungeStaleIndeterminateLocked();
            WeakIdentityKey lookup = new WeakIdentityKey(container, null);
            IndeterminateState state = indeterminateContainers.get(lookup);
            if (state == null) {
                state = new IndeterminateState();
                indeterminateContainers.put(new WeakIdentityKey(container, indeterminateQueue), state);
            }
            state.mark(slot);
        }
    }

    private boolean isIndeterminate(Object container) {
        if (container == null) {
            return false;
        }
        synchronized (trackerLock) {
            expungeStaleIndeterminateLocked();
            if (indeterminateContainers.isEmpty()) {
                return false;
            }
            return indeterminateContainers.containsKey(new WeakIdentityKey(container, null));
        }
    }

    private boolean clearIndeterminateCovered(Object container, int[] coveredSlots, int totalSlots) {
        if (container == null) {
            return false;
        }
        synchronized (trackerLock) {
            expungeStaleIndeterminateLocked();
            if (indeterminateContainers.isEmpty()) {
                return false;
            }
            WeakIdentityKey lookup = new WeakIdentityKey(container, null);
            IndeterminateState state = indeterminateContainers.get(lookup);
            if (state == null) {
                return false;
            }
            if (state.clearCovered(coveredSlots, totalSlots)) {
                indeterminateContainers.remove(lookup);
                return true;
            }
            return false;
        }
    }

    private boolean clearIndeterminate(Object container) {
        if (container == null) {
            return false;
        }
        synchronized (trackerLock) {
            expungeStaleIndeterminateLocked();
            if (indeterminateContainers.isEmpty()) {
                return false;
            }
            return indeterminateContainers.remove(new WeakIdentityKey(container, null)) != null;
        }
    }

    private boolean verifySlotMatches(
        Object container,
        int slot,
        String expectedId,
        int expectedMeta,
        int expectedCount,
        boolean expectedEmpty,
        Throwable setErr
    ) {
        try {
            Object after = ops.getItem(container, slot);
            return matchesSlot(ops, this, after, expectedId, expectedMeta, expectedCount, expectedEmpty);
        } catch (Throwable probeErr) {
            rethrowIfFatal(probeErr);
            if (setErr != null && probeErr != setErr) {
                setErr.addSuppressed(probeErr);
            }
            return false;
        }
    }

    private static boolean matchesSlot(
        ContainerOps ops,
        VanillaPortBusBridge metaOwner,
        Object stack,
        String expectedId,
        int expectedMeta,
        int expectedCount,
        boolean expectedEmpty
    ) {
        if (expectedEmpty) {
            return ops.isStackEmpty(stack);
        }
        if (ops.isStackEmpty(stack)) {
            return false;
        }
        if (ops.getStackCount(stack) != expectedCount) {
            return false;
        }
        String id = normalizeItemId(ops.getStackItemId(stack));
        if (!expectedId.equals(id)) {
            return false;
        }
        if (metaOwner != null) {
            if (expectedMeta == ComponentInternBridge.META_ID_INVALID) {
                return false;
            }
            int actualMeta = metaOwner.resolveStackMeta(stack, true);
            return actualMeta != ComponentInternBridge.META_ID_INVALID && actualMeta == expectedMeta;
        }
        return true;
    }

    private static SlotWriteOutcome reconcileSlotWrite(
        ContainerOps ops,
        VanillaPortBusBridge metaOwner,
        Object container,
        int slot,
        Object origStack,
        int origCount,
        boolean origEmpty,
        String itemId,
        int itemMeta,
        int targetCount,
        boolean targetEmpty,
        boolean inPlace,
        Throwable setErr
    ) {
        try {
            Object after = ops.getItem(container, slot);
            if (inPlace && after == origStack) {
                if (matchesSlot(ops, metaOwner, after, itemId, itemMeta, origCount, false)) {
                    return SlotWriteOutcome.ROLLED_BACK;
                }
                Object restored = ops.copyStackWithCount(origStack, origCount);
                Object verify = ops.getItem(container, slot);
                if (restored == origStack
                        && verify == origStack
                        && matchesSlot(ops, metaOwner, verify, itemId, itemMeta, origCount, false)) {
                    return SlotWriteOutcome.ROLLED_BACK;
                }
                if (restored != null
                        && restored != origStack
                        && matchesSlot(ops, metaOwner, restored, itemId, itemMeta, origCount, false)) {
                    ops.setItem(container, slot, restored);
                    verify = ops.getItem(container, slot);
                    if (matchesSlot(ops, metaOwner, verify, itemId, itemMeta, origCount, false)) {
                        return SlotWriteOutcome.ROLLED_BACK;
                    }
                }
                return SlotWriteOutcome.INDETERMINATE;
            }
            if (matchesSlot(ops, metaOwner, after, itemId, itemMeta, targetCount, targetEmpty)) {
                return SlotWriteOutcome.COMMITTED;
            }
            if (matchesSlot(ops, metaOwner, after, itemId, itemMeta, origCount, origEmpty)) {
                return SlotWriteOutcome.ROLLED_BACK;
            }
            return SlotWriteOutcome.INDETERMINATE;
        } catch (Throwable probeErr) {
            rethrowIfFatal(probeErr);
            if (setErr != null && probeErr != setErr) {
                setErr.addSuppressed(probeErr);
            }
            return SlotWriteOutcome.INDETERMINATE;
        }
    }

    private void markContainerChanged(Object container) {
        try {
            ops.setChanged(container);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "setChanged/markDirty failed: " + t);
        }
    }

    private static void accumulateExtracted(List<StackEntry> list, String itemId, long itemHash, int metaId, int count) {
        for (int i = 0; i < list.size(); i++) {
            StackEntry e = list.get(i);
            if (e.itemHash == itemHash && e.metaId == metaId && e.itemId.equals(itemId)) {
                list.set(i, new StackEntry(itemId, itemHash, metaId, satAdd(e.count, count)));
                return;
            }
        }
        list.add(new StackEntry(itemId, itemHash, metaId, count));
    }

    private static long computeFingerprint(int face, int totalSlots, List<SlotSnapshot> slots) {
        int n = slots.size();
        byte[] buf = new byte[FINGERPRINT_HEADER_BYTES + n * FINGERPRINT_SLOT_BYTES];
        Xxh64.putLe32(buf, 0, FINGERPRINT_MAGIC);
        Xxh64.putLe32(buf, 4, face);
        Xxh64.putLe32(buf, 8, totalSlots);
        Xxh64.putLe32(buf, 12, n);
        for (int i = 0; i < n; i++) {
            SlotSnapshot s = slots.get(i);
            int off = FINGERPRINT_HEADER_BYTES + i * FINGERPRINT_SLOT_BYTES;
            Xxh64.putLe32(buf, off, s.slot);
            putLe64(buf, off + 4, s.itemHash);
            Xxh64.putLe32(buf, off + 12, s.metaId);
            Xxh64.putLe32(buf, off + 16, s.count);
            Xxh64.putLe32(buf, off + 20, s.maxStack);
        }
        return Xxh64.hash(buf, 0, buf.length, 0L);
    }

    private static long satAdd(long a, long b) {
        if (b <= 0L) {
            return a;
        }
        return (a > Long.MAX_VALUE - b) ? Long.MAX_VALUE : (a + b);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        Xxh64.putLe32(dst, off, (int) v);
        Xxh64.putLe32(dst, off + 4, (int) (v >>> 32));
    }

    private static boolean slotsEqual(SlotSnapshot[] a, SlotSnapshot[] b) {
        if (a.length != b.length) {
            return false;
        }
        for (int i = 0; i < a.length; i++) {
            if (!a[i].sameContents(b[i])) {
                return false;
            }
        }
        return true;
    }

    private static List<SlotDelta> diffSlotsAdded(SlotSnapshot[] curr) {
        List<SlotDelta> out = new ArrayList<SlotDelta>();
        for (int i = 0; i < curr.length; i++) {
            SlotSnapshot s = curr[i];
            if (!s.isEmpty()) {
                out.add(new SlotDelta(s.slot, 0L, 0, 0, s.itemHash, s.metaId, s.count));
            }
        }
        return out;
    }

    private static List<SlotDelta> diffSlotsRemoved(SlotSnapshot[] prev) {
        List<SlotDelta> out = new ArrayList<SlotDelta>();
        for (int i = 0; i < prev.length; i++) {
            SlotSnapshot s = prev[i];
            if (!s.isEmpty()) {
                out.add(new SlotDelta(s.slot, s.itemHash, s.metaId, s.count, 0L, 0, 0));
            }
        }
        return out;
    }

    private static List<SlotDelta> diffSlots(SlotSnapshot[] prev, SlotSnapshot[] curr) {
        List<SlotDelta> out = new ArrayList<SlotDelta>();
        if (prev.length == curr.length) {
            boolean aligned = true;
            for (int i = 0; i < prev.length; i++) {
                if (prev[i].slot != curr[i].slot) {
                    aligned = false;
                    break;
                }
            }
            if (aligned) {
                for (int i = 0; i < prev.length; i++) {
                    SlotSnapshot a = prev[i];
                    SlotSnapshot b = curr[i];
                    if (a.itemHash != b.itemHash || a.metaId != b.metaId || a.count != b.count) {
                        out.add(new SlotDelta(a.slot, a.itemHash, a.metaId, a.count,
                            b.itemHash, b.metaId, b.count));
                    }
                }
                return out;
            }
        }
        Map<Integer, SlotSnapshot> prevMap = new HashMap<Integer, SlotSnapshot>(prev.length * 2 + 1);
        for (int i = 0; i < prev.length; i++) {
            prevMap.put(Integer.valueOf(prev[i].slot), prev[i]);
        }
        for (int i = 0; i < curr.length; i++) {
            SlotSnapshot b = curr[i];
            SlotSnapshot a = prevMap.remove(Integer.valueOf(b.slot));
            if (a == null) {
                if (!b.isEmpty()) {
                    out.add(new SlotDelta(b.slot, 0L, 0, 0, b.itemHash, b.metaId, b.count));
                }
            } else if (a.itemHash != b.itemHash || a.metaId != b.metaId || a.count != b.count) {
                out.add(new SlotDelta(a.slot, a.itemHash, a.metaId, a.count,
                    b.itemHash, b.metaId, b.count));
            }
        }
        for (SlotSnapshot a : prevMap.values()) {
            if (!a.isEmpty()) {
                out.add(new SlotDelta(a.slot, a.itemHash, a.metaId, a.count, 0L, 0, 0));
            }
        }
        Collections.sort(out, SLOT_DELTA_ORDER);
        return out;
    }

    private void notifyDelta(InventoryDelta delta) {
        DeltaListener listener = deltaListener;
        if (listener == null) {
            return;
        }
        try {
            listener.onInventoryDelta(delta);
        } catch (Throwable t) {
            rethrowIfFatal(t);
            recordError(DIAG_INVOKE_ERROR, "DeltaListener failed for " + delta.endpoint + ": " + t);
        }
    }

    private void warn(String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }

    private void recordError(String code, String message) {
        errorCount.incrementAndGet();
        warn(code, message);
    }

    private static void rethrowIfFatal(Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        if (t instanceof ThreadDeath) {
            throw (ThreadDeath) t;
        }
        if (t instanceof AssertionError) {
            throw (AssertionError) t;
        }
    }

    // -------------------------------------------------------------------------
    // Reflective MethodHandle ContainerOps (SymbolTable-driven)
    // -------------------------------------------------------------------------

    /**
     * {@link ContainerOps} implementation bound exclusively through {@link SymbolTable} and
     * {@link MethodHandle} for Minecraft 1.7.10, 1.21.1, and 26.1.2 (zero hardcoded obfuscated
     * literals).
     */
    public static final class ReflectiveContainerOps implements ContainerOps {
        private final int mcVersion;
        private final boolean legacy17;
        private final ItemResolver itemResolver;
        private final HostDiagRing diag;

        private static final MethodHandle NO_LOOT_PROBE = MethodHandles.constant(Object.class, null);
        private static final ClassValue<MethodHandle> LOOT_TABLE_PROBE_CACHE = new ClassValue<MethodHandle>() {
            @Override
            protected MethodHandle computeValue(Class<?> type) {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                Method m = findMethodInHierarchy(type, "getLootTable", false, new Class<?>[0]);
                if (m != null && !m.getReturnType().isPrimitive()) {
                    MethodHandle mh = unreflectMethod(lookup, m, null);
                    if (mh != null) {
                        return mh;
                    }
                }
                for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                    try {
                        Field f = c.getDeclaredField("lootTable");
                        if (!Modifier.isStatic(f.getModifiers()) && !f.getType().isPrimitive()) {
                            tryMakeAccessible(f);
                            return lookup.unreflectGetter(f);
                        }
                    } catch (NoSuchFieldException | IllegalAccessException | RuntimeException miss) {
                        // Continue scanning superclass chain.
                    }
                }
                return NO_LOOT_PROBE;
            }
        };

        // Modern (1.21.1 / 26.1.2) bindings.
        private final Class<?> clsContainer;
        private final Class<?> clsCompoundContainer;
        private final Class<?> clsRandomizableContainer;
        private final Class<?> clsRandomizableContainerBe;
        private final MethodHandle mRandGetLootTable;
        private final MethodHandle fRandLootTable;
        private final MethodHandle fCompound1;
        private final MethodHandle fCompound2;
        private final Class<?> clsWorldlyContainer;
        private final Class<?> clsWorldlyContainerHolder;
        private final Class<?> clsChestBlock;
        private final MethodHandle cBlockPos;
        private final MethodHandle mLevelGetBlockState;
        private final MethodHandle mStateGetBlock;
        private final MethodHandle mChestGetContainer;
        private final MethodHandle mHopperGetContainerAt;
        private final MethodHandle mWchGetContainer;
        private final MethodHandle mLevelGetBlockEntity;
        private final MethodHandle mContGetSize;
        private final MethodHandle mContGetItem;
        private final MethodHandle mContSetItem;
        private final MethodHandle mContRemoveItem;
        private final MethodHandle mContGetMaxStack;
        private final MethodHandle mContGetMaxStackStack;
        private final MethodHandle mContCanPlace;
        private final MethodHandle mContSetChanged;
        private final MethodHandle mWContGetSlots;
        private final MethodHandle mWContCanPlace;
        private final MethodHandle mWContCanTake;
        private final Object[] directions;
        private final Object modernEmptyStack;
        private final MethodHandle mStackIsEmpty;
        private final MethodHandle mStackGetCount;
        private final MethodHandle mStackSetCount;
        private final MethodHandle mStackCopyWithCount;
        private final MethodHandle mStackCopy;
        private final MethodHandle mStackGetMaxSize;
        private final MethodHandle mStackGetItem;
        private final MethodHandle cStackItemInt;

        // Legacy (1.7.10) bindings.
        private final Class<?> clsIInventory;
        private final Class<?> clsISidedInventory;
        private final Class<?> clsBlockChest17;
        private final MethodHandle mWorldGetBlock17;
        private final MethodHandle mWorldGetTile17;
        private final MethodHandle mBlockChestGetInv17;
        private final MethodHandle mInvGetSize17;
        private final MethodHandle mInvGetSlot17;
        private final MethodHandle mInvSetSlot17;
        private final MethodHandle mInvDecrStack17;
        private final MethodHandle mInvStackLimit17;
        private final MethodHandle mInvIsValid17;
        private final MethodHandle mInvMarkDirty17;
        private final MethodHandle mSidedGetSlots17;
        private final MethodHandle mSidedCanInsert17;
        private final MethodHandle mSidedCanExtract17;
        private final MethodHandle fStackSizeGet17;
        private final MethodHandle fStackSizeSet17;
        private final MethodHandle mStackGetItem17;
        private final MethodHandle mStackGetMaxSize17;
        private final MethodHandle mStackCopy17;
        private final MethodHandle cStackItemInt17;
        private final MethodHandle cStackItemIntInt17;

        private ReflectiveContainerOps(Builder b) {
            this.mcVersion = b.mcVersion;
            this.legacy17 = b.legacy17;
            this.itemResolver = b.itemResolver;
            this.diag = b.diag;
            this.clsContainer = b.clsContainer;
            this.clsCompoundContainer = b.clsCompoundContainer;
            this.clsRandomizableContainer = b.clsRandomizableContainer;
            this.clsRandomizableContainerBe = b.clsRandomizableContainerBe;
            this.mRandGetLootTable = b.mRandGetLootTable;
            this.fRandLootTable = b.fRandLootTable;
            this.fCompound1 = b.fCompound1;
            this.fCompound2 = b.fCompound2;
            this.clsWorldlyContainer = b.clsWorldlyContainer;
            this.clsWorldlyContainerHolder = b.clsWorldlyContainerHolder;
            this.clsChestBlock = b.clsChestBlock;
            this.cBlockPos = b.cBlockPos;
            this.mLevelGetBlockState = b.mLevelGetBlockState;
            this.mStateGetBlock = b.mStateGetBlock;
            this.mChestGetContainer = b.mChestGetContainer;
            this.mHopperGetContainerAt = b.mHopperGetContainerAt;
            this.mWchGetContainer = b.mWchGetContainer;
            this.mLevelGetBlockEntity = b.mLevelGetBlockEntity;
            this.mContGetSize = b.mContGetSize;
            this.mContGetItem = b.mContGetItem;
            this.mContSetItem = b.mContSetItem;
            this.mContRemoveItem = b.mContRemoveItem;
            this.mContGetMaxStack = b.mContGetMaxStack;
            this.mContGetMaxStackStack = b.mContGetMaxStackStack;
            this.mContCanPlace = b.mContCanPlace;
            this.mContSetChanged = b.mContSetChanged;
            this.mWContGetSlots = b.mWContGetSlots;
            this.mWContCanPlace = b.mWContCanPlace;
            this.mWContCanTake = b.mWContCanTake;
            this.directions = b.directions;
            this.modernEmptyStack = b.modernEmptyStack;
            this.mStackIsEmpty = b.mStackIsEmpty;
            this.mStackGetCount = b.mStackGetCount;
            this.mStackSetCount = b.mStackSetCount;
            this.mStackCopyWithCount = b.mStackCopyWithCount;
            this.mStackCopy = b.mStackCopy;
            this.mStackGetMaxSize = b.mStackGetMaxSize;
            this.mStackGetItem = b.mStackGetItem;
            this.cStackItemInt = b.cStackItemInt;
            this.clsIInventory = b.clsIInventory;
            this.clsISidedInventory = b.clsISidedInventory;
            this.clsBlockChest17 = b.clsBlockChest17;
            this.mWorldGetBlock17 = b.mWorldGetBlock17;
            this.mWorldGetTile17 = b.mWorldGetTile17;
            this.mBlockChestGetInv17 = b.mBlockChestGetInv17;
            this.mInvGetSize17 = b.mInvGetSize17;
            this.mInvGetSlot17 = b.mInvGetSlot17;
            this.mInvSetSlot17 = b.mInvSetSlot17;
            this.mInvDecrStack17 = b.mInvDecrStack17;
            this.mInvStackLimit17 = b.mInvStackLimit17;
            this.mInvIsValid17 = b.mInvIsValid17;
            this.mInvMarkDirty17 = b.mInvMarkDirty17;
            this.mSidedGetSlots17 = b.mSidedGetSlots17;
            this.mSidedCanInsert17 = b.mSidedCanInsert17;
            this.mSidedCanExtract17 = b.mSidedCanExtract17;
            this.fStackSizeGet17 = b.fStackSizeGet17;
            this.fStackSizeSet17 = b.fStackSizeSet17;
            this.mStackGetItem17 = b.mStackGetItem17;
            this.mStackGetMaxSize17 = b.mStackGetMaxSize17;
            this.mStackCopy17 = b.mStackCopy17;
            this.cStackItemInt17 = b.cStackItemInt17;
            this.cStackItemIntInt17 = b.cStackItemIntInt17;
        }

        private static final class Builder {
            final int mcVersion;
            final boolean legacy17;
            final ItemResolver itemResolver;
            final HostDiagRing diag;

            Class<?> clsContainer;
            Class<?> clsCompoundContainer;
            Class<?> clsRandomizableContainer;
            Class<?> clsRandomizableContainerBe;
            MethodHandle mRandGetLootTable;
            MethodHandle fRandLootTable;
            MethodHandle fCompound1;
            MethodHandle fCompound2;
            Class<?> clsWorldlyContainer;
            Class<?> clsWorldlyContainerHolder;
            Class<?> clsChestBlock;
            MethodHandle cBlockPos;
            MethodHandle mLevelGetBlockState;
            MethodHandle mStateGetBlock;
            MethodHandle mChestGetContainer;
            MethodHandle mHopperGetContainerAt;
            MethodHandle mWchGetContainer;
            MethodHandle mLevelGetBlockEntity;
            MethodHandle mContGetSize;
            MethodHandle mContGetItem;
            MethodHandle mContSetItem;
            MethodHandle mContRemoveItem;
            MethodHandle mContGetMaxStack;
            MethodHandle mContGetMaxStackStack;
            MethodHandle mContCanPlace;
            MethodHandle mContSetChanged;
            MethodHandle mWContGetSlots;
            MethodHandle mWContCanPlace;
            MethodHandle mWContCanTake;
            Object[] directions = new Object[PortMirrorContainer.FACE_COUNT];
            Object modernEmptyStack;
            MethodHandle mStackIsEmpty;
            MethodHandle mStackGetCount;
            MethodHandle mStackSetCount;
            MethodHandle mStackCopyWithCount;
            MethodHandle mStackCopy;
            MethodHandle mStackGetMaxSize;
            MethodHandle mStackGetItem;
            MethodHandle cStackItemInt;

            Class<?> clsIInventory;
            Class<?> clsISidedInventory;
            Class<?> clsBlockChest17;
            MethodHandle mWorldGetBlock17;
            MethodHandle mWorldGetTile17;
            MethodHandle mBlockChestGetInv17;
            MethodHandle mInvGetSize17;
            MethodHandle mInvGetSlot17;
            MethodHandle mInvSetSlot17;
            MethodHandle mInvDecrStack17;
            MethodHandle mInvStackLimit17;
            MethodHandle mInvIsValid17;
            MethodHandle mInvMarkDirty17;
            MethodHandle mSidedGetSlots17;
            MethodHandle mSidedCanInsert17;
            MethodHandle mSidedCanExtract17;
            MethodHandle fStackSizeGet17;
            MethodHandle fStackSizeSet17;
            MethodHandle mStackGetItem17;
            MethodHandle mStackGetMaxSize17;
            MethodHandle mStackCopy17;
            MethodHandle cStackItemInt17;
            MethodHandle cStackItemIntInt17;

            Builder(int mcVersion, boolean legacy17, ItemResolver itemResolver, HostDiagRing diag) {
                this.mcVersion = mcVersion;
                this.legacy17 = legacy17;
                this.itemResolver = itemResolver;
                this.diag = diag;
            }
        }

        static ReflectiveContainerOps bind(
            int mcVersion,
            SymbolTable symbols,
            ClassLoader loader,
            ItemResolver itemResolver,
            HostDiagRing diag
        ) {
            boolean legacy = (mcVersion == HostAbi.MC_1_7_10);
            Builder b = new Builder(mcVersion, legacy, itemResolver, diag);
            if (symbols == null) {
                if (diag != null) {
                    diag.warn(DIAG_BIND_MISSING, "Cannot bind ReflectiveContainerOps: SymbolTable is null");
                }
                return new ReflectiveContainerOps(b);
            }
            ClassLoader cl = loader != null ? loader : ReflectiveContainerOps.class.getClassLoader();
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            if (legacy) {
                bindLegacy17(b, symbols, cl, lookup, diag);
            } else {
                bindModern(b, symbols, cl, lookup, diag);
            }
            ReflectiveContainerOps ops = new ReflectiveContainerOps(b);
            if (!ops.isCoreBound() && diag != null) {
                diag.warn(DIAG_BIND_MISSING, "Core container bindings incomplete for mcVersion=" + mcVersion);
            }
            return ops;
        }

        private static void bindModern(
            Builder b, SymbolTable syms, ClassLoader cl, MethodHandles.Lookup lookup, HostDiagRing diag
        ) {
            Class<?> clsCont = loadMappedClass(syms, cl, MC_CONTAINER);
            Class<?> clsCompound = loadMappedClass(syms, cl, MC_COMPOUND_CONTAINER);
            Class<?> clsRandIface = loadMappedClass(syms, cl, MC_RANDOMIZABLE_CONTAINER);
            Class<?> clsRandBe = loadMappedClass(syms, cl, MC_RANDOMIZABLE_CONTAINER_BE);
            Class<?> clsResourceKey = loadMappedClass(syms, cl, MC_RESOURCE_KEY);
            Class<?> clsWCont = loadMappedClass(syms, cl, MC_WORLDLY_CONTAINER);
            Class<?> clsWch = loadMappedClass(syms, cl, MC_WORLDLY_CONTAINER_HOLDER);
            Class<?> clsChest = loadMappedClass(syms, cl, MC_CHEST_BLOCK);
            Class<?> clsBlock = loadMappedClass(syms, cl, MC_BLOCK);
            Class<?> clsState = loadMappedClass(syms, cl, MC_BLOCK_STATE);
            Class<?> clsStateBase = loadMappedClass(syms, cl, MC_BLOCK_STATE_BASE);
            Class<?> clsBe = loadMappedClass(syms, cl, MC_BLOCK_ENTITY);
            Class<?> clsHopper = loadMappedClass(syms, cl, MC_HOPPER_BE);
            Class<?> clsLevel = loadMappedClass(syms, cl, MC_LEVEL);
            Class<?> clsLevelAcc = loadMappedClass(syms, cl, MC_LEVEL_ACCESSOR);
            Class<?> clsPos = loadMappedClass(syms, cl, MC_BLOCK_POS);
            Class<?> clsDir = loadMappedClass(syms, cl, MC_DIRECTION);
            Class<?> clsStack = loadMappedClass(syms, cl, MC_ITEM_STACK);
            Class<?> clsItem = loadMappedClass(syms, cl, MC_ITEM);
            Class<?> clsItemLike = loadMappedClass(syms, cl, MC_ITEM_LIKE);

            b.clsContainer = clsCont;
            b.clsCompoundContainer = clsCompound;
            b.clsRandomizableContainer = clsRandIface;
            b.clsRandomizableContainerBe = clsRandBe;
            if (clsRandBe != null) {
                b.mRandGetLootTable = bindMappedMethod(syms, cl, lookup, clsRandBe,
                    MC_RANDOMIZABLE_CONTAINER_BE, "getLootTable", "()L" + MC_RESOURCE_KEY + ";",
                    false, new Class<?>[0], diag);
                b.fRandLootTable = bindMappedFieldGetter(syms, lookup, clsRandBe,
                    MC_RANDOMIZABLE_CONTAINER_BE, "lootTable", false, diag);
            }
            if (b.mRandGetLootTable == null && clsRandIface != null) {
                b.mRandGetLootTable = bindMappedMethod(syms, cl, lookup, clsRandIface,
                    MC_RANDOMIZABLE_CONTAINER, "getLootTable", "()L" + MC_RESOURCE_KEY + ";",
                    false, new Class<?>[0], diag);
            }
            if (b.mRandGetLootTable == null && clsRandBe != null && clsResourceKey != null) {
                b.mRandGetLootTable = bindUniqueMethod(lookup, clsRandBe, false, clsResourceKey,
                    new Class<?>[0], diag);
            }
            if (b.fRandLootTable == null && clsRandBe != null && clsResourceKey != null) {
                b.fRandLootTable = bindUniqueFieldGetter(lookup, clsRandBe, clsResourceKey);
            }
            if (clsCompound != null) {
                b.fCompound1 = bindMappedFieldGetter(syms, lookup, clsCompound,
                    MC_COMPOUND_CONTAINER, "container1", false, diag);
                b.fCompound2 = bindMappedFieldGetter(syms, lookup, clsCompound,
                    MC_COMPOUND_CONTAINER, "container2", false, diag);
                if (b.fCompound1 == null && b.fCompound2 == null && clsCont != null) {
                    MethodHandle[] pair = bindTwoFieldGetters(lookup, clsCompound, clsCont);
                    if (pair != null) {
                        b.fCompound1 = pair[0];
                        b.fCompound2 = pair[1];
                    }
                }
            }
            b.clsWorldlyContainer = clsWCont;
            b.clsWorldlyContainerHolder = clsWch;
            b.clsChestBlock = clsChest;

            b.cBlockPos = bindConstructor(lookup, clsPos, new Class<?>[] { int.class, int.class, int.class }, diag);
            b.mLevelGetBlockState = bindMappedMethod(syms, cl, lookup, clsLevel, MC_LEVEL, "getBlockState",
                "(L" + MC_BLOCK_POS + ";)L" + MC_BLOCK_STATE + ";", false, new Class<?>[] { clsPos }, diag);
            if (b.mLevelGetBlockState == null) {
                b.mLevelGetBlockState = bindUniqueMethod(lookup, clsLevel, false, clsState, new Class<?>[] { clsPos }, diag);
            }
            b.mStateGetBlock = bindMappedMethod(syms, cl, lookup, clsStateBase != null ? clsStateBase : clsState,
                MC_BLOCK_STATE_BASE, "getBlock", "()L" + MC_BLOCK + ";", false, new Class<?>[0], diag);
            if (b.mStateGetBlock == null) {
                b.mStateGetBlock = bindMappedMethod(syms, cl, lookup, clsState,
                    MC_BLOCK_STATE, "getBlock", "()L" + MC_BLOCK + ";", false, new Class<?>[0], diag);
            }
            if (b.mStateGetBlock == null) {
                b.mStateGetBlock = bindUniqueMethod(lookup, clsState, false, clsBlock, new Class<?>[0], diag);
            }
            b.mChestGetContainer = bindMappedMethod(syms, cl, lookup, clsChest, MC_CHEST_BLOCK, "getContainer",
                "(L" + MC_CHEST_BLOCK + ";L" + MC_BLOCK_STATE + ";L" + MC_LEVEL + ";L" + MC_BLOCK_POS
                    + ";Z)L" + MC_CONTAINER + ";",
                true, new Class<?>[] { clsChest, clsState, clsLevel, clsPos, boolean.class }, diag);
            if (b.mChestGetContainer == null) {
                b.mChestGetContainer = bindUniqueMethod(lookup, clsChest, true, clsCont,
                    new Class<?>[] { clsChest, clsState, clsLevel, clsPos, boolean.class }, diag);
            }
            b.mHopperGetContainerAt = bindMappedMethod(syms, cl, lookup, clsHopper, MC_HOPPER_BE, "getContainerAt",
                "(L" + MC_LEVEL + ";L" + MC_BLOCK_POS + ";)L" + MC_CONTAINER + ";",
                true, new Class<?>[] { clsLevel, clsPos }, diag);
            if (b.mHopperGetContainerAt == null) {
                b.mHopperGetContainerAt = bindUniqueMethod(lookup, clsHopper, true, clsCont,
                    new Class<?>[] { clsLevel, clsPos }, diag);
            }
            Class<?> accParam = clsLevelAcc != null ? clsLevelAcc : clsLevel;
            b.mWchGetContainer = bindMappedMethod(syms, cl, lookup, clsWch, MC_WORLDLY_CONTAINER_HOLDER, "getContainer",
                "(L" + MC_BLOCK_STATE + ";L" + MC_LEVEL_ACCESSOR + ";L" + MC_BLOCK_POS
                    + ";)L" + MC_WORLDLY_CONTAINER + ";",
                false, new Class<?>[] { clsState, accParam, clsPos }, diag);
            if (b.mWchGetContainer == null) {
                b.mWchGetContainer = bindUniqueMethod(lookup, clsWch, false, clsWCont,
                    new Class<?>[] { clsState, accParam, clsPos }, diag);
            }
            b.mLevelGetBlockEntity = bindMappedMethod(syms, cl, lookup, clsLevel, MC_LEVEL, "getBlockEntity",
                "(L" + MC_BLOCK_POS + ";)L" + MC_BLOCK_ENTITY + ";", false, new Class<?>[] { clsPos }, diag);
            if (b.mLevelGetBlockEntity == null && clsBe != null) {
                b.mLevelGetBlockEntity = bindUniqueMethod(lookup, clsLevel, false, clsBe,
                    new Class<?>[] { clsPos }, diag);
            }

            b.mContGetSize = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "getContainerSize",
                "()I", false, new Class<?>[0], diag);
            b.mContGetItem = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "getItem",
                "(I)L" + MC_ITEM_STACK + ";", false, new Class<?>[] { int.class }, diag);
            b.mContSetItem = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "setItem",
                "(IL" + MC_ITEM_STACK + ";)V", false, new Class<?>[] { int.class, clsStack }, diag);
            b.mContRemoveItem = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "removeItem",
                "(II)L" + MC_ITEM_STACK + ";", false, new Class<?>[] { int.class, int.class }, diag);
            b.mContGetMaxStack = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "getMaxStackSize",
                "()I", false, new Class<?>[0], diag);
            b.mContGetMaxStackStack = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "getMaxStackSize",
                "(L" + MC_ITEM_STACK + ";)I", false, new Class<?>[] { clsStack }, diag);
            if (b.mContGetMaxStackStack == null) {
                b.mContGetMaxStackStack = bindUniqueMethod(lookup, clsCont, false, int.class,
                    new Class<?>[] { clsStack }, diag);
            }
            b.mContCanPlace = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "canPlaceItem",
                "(IL" + MC_ITEM_STACK + ";)Z", false, new Class<?>[] { int.class, clsStack }, diag);
            b.mContSetChanged = bindMappedMethod(syms, cl, lookup, clsCont, MC_CONTAINER, "setChanged",
                "()V", false, new Class<?>[0], diag);

            b.mWContGetSlots = bindMappedMethod(syms, cl, lookup, clsWCont, MC_WORLDLY_CONTAINER, "getSlotsForFace",
                "(L" + MC_DIRECTION + ";)[I", false, new Class<?>[] { clsDir }, diag);
            if (b.mWContGetSlots == null) {
                b.mWContGetSlots = bindUniqueMethod(lookup, clsWCont, false, int[].class,
                    new Class<?>[] { clsDir }, diag);
            }
            b.mWContCanPlace = bindMappedMethod(syms, cl, lookup, clsWCont, MC_WORLDLY_CONTAINER,
                "canPlaceItemThroughFace", "(IL" + MC_ITEM_STACK + ";L" + MC_DIRECTION + ";)Z",
                false, new Class<?>[] { int.class, clsStack, clsDir }, diag);
            b.mWContCanTake = bindMappedMethod(syms, cl, lookup, clsWCont, MC_WORLDLY_CONTAINER,
                "canTakeItemThroughFace", "(IL" + MC_ITEM_STACK + ";L" + MC_DIRECTION + ";)Z",
                false, new Class<?>[] { int.class, clsStack, clsDir }, diag);

            resolveDirections(b.directions, syms, cl, lookup, clsDir, diag);

            MethodHandle gEmpty = bindMappedFieldGetter(syms, lookup, clsStack, MC_ITEM_STACK, "EMPTY", true, diag);
            if (gEmpty != null) {
                try {
                    b.modernEmptyStack = gEmpty.invoke();
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    if (diag != null) {
                        diag.warn(DIAG_INVOKE_ERROR, "Failed reading ItemStack.EMPTY: " + t);
                    }
                }
            }
            b.mStackIsEmpty = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "isEmpty",
                "()Z", false, new Class<?>[0], diag);
            b.mStackGetCount = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "getCount",
                "()I", false, new Class<?>[0], diag);
            b.mStackSetCount = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "setCount",
                "(I)V", false, new Class<?>[] { int.class }, diag);
            b.mStackCopyWithCount = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "copyWithCount",
                "(I)L" + MC_ITEM_STACK + ";", false, new Class<?>[] { int.class }, diag);
            b.mStackCopy = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "copy",
                "()L" + MC_ITEM_STACK + ";", false, new Class<?>[0], diag);
            b.mStackGetMaxSize = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "getMaxStackSize",
                "()I", false, new Class<?>[0], diag);
            b.mStackGetItem = bindMappedMethod(syms, cl, lookup, clsStack, MC_ITEM_STACK, "getItem",
                "()L" + MC_ITEM + ";", false, new Class<?>[0], diag);
            if (clsItemLike != null) {
                b.cStackItemInt = bindConstructor(lookup, clsStack, new Class<?>[] { clsItemLike, int.class }, diag);
            }
            if (b.cStackItemInt == null && clsItem != null) {
                b.cStackItemInt = bindConstructor(lookup, clsStack, new Class<?>[] { clsItem, int.class }, diag);
            }
        }

        private static void bindLegacy17(
            Builder b, SymbolTable syms, ClassLoader cl, MethodHandles.Lookup lookup, HostDiagRing diag
        ) {
            Class<?> clsInv = loadMappedClass(syms, cl, MC17_IINVENTORY);
            Class<?> clsSided = loadMappedClass(syms, cl, MC17_ISIDED_INVENTORY);
            Class<?> clsChest = loadMappedClass(syms, cl, MC17_BLOCK_CHEST);
            Class<?> clsBlock = loadMappedClass(syms, cl, MC17_BLOCK);
            Class<?> clsTile = loadMappedClass(syms, cl, MC17_TILE_ENTITY);
            Class<?> clsWorld = loadMappedClass(syms, cl, MC17_WORLD);
            Class<?> clsStack = loadMappedClass(syms, cl, MC17_ITEM_STACK);
            Class<?> clsItem = loadMappedClass(syms, cl, MC17_ITEM);

            b.clsIInventory = clsInv;
            b.clsISidedInventory = clsSided;
            b.clsBlockChest17 = clsChest;

            Class<?>[] xyz = new Class<?>[] { int.class, int.class, int.class };
            b.mWorldGetBlock17 = bindMappedMethod(syms, cl, lookup, clsWorld, MC17_WORLD, "getBlock",
                "(III)L" + MC17_BLOCK + ";", false, xyz, diag);
            if (b.mWorldGetBlock17 == null) {
                b.mWorldGetBlock17 = bindUniqueMethod(lookup, clsWorld, false, clsBlock, xyz, diag);
            }
            b.mWorldGetTile17 = bindMappedMethod(syms, cl, lookup, clsWorld, MC17_WORLD, "getTileEntity",
                "(III)L" + MC17_TILE_ENTITY + ";", false, xyz, diag);
            if (b.mWorldGetTile17 == null) {
                b.mWorldGetTile17 = bindUniqueMethod(lookup, clsWorld, false, clsTile, xyz, diag);
            }
            Class<?>[] wxyz = new Class<?>[] { clsWorld, int.class, int.class, int.class };
            String chestDesc = "(L" + MC17_WORLD + ";III)L" + MC17_IINVENTORY + ";";
            b.mBlockChestGetInv17 = bindMappedMethod(syms, cl, lookup, clsChest, MC17_BLOCK_CHEST,
                "getInventory", chestDesc, false, wxyz, diag);
            if (b.mBlockChestGetInv17 == null) {
                b.mBlockChestGetInv17 = bindUniqueMethod(lookup, clsChest, false, clsInv, wxyz, diag);
            }

            b.mInvGetSize17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "getSizeInventory",
                "()I", false, new Class<?>[0], diag);
            b.mInvGetSlot17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "getStackInSlot",
                "(I)L" + MC17_ITEM_STACK + ";", false, new Class<?>[] { int.class }, diag);
            b.mInvSetSlot17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "setInventorySlotContents",
                "(IL" + MC17_ITEM_STACK + ";)V", false, new Class<?>[] { int.class, clsStack }, diag);
            if (b.mInvSetSlot17 == null) {
                b.mInvSetSlot17 = bindUniqueMethod(lookup, clsInv, false, void.class,
                    new Class<?>[] { int.class, clsStack }, diag);
            }
            b.mInvDecrStack17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "decrStackSize",
                "(II)L" + MC17_ITEM_STACK + ";", false, new Class<?>[] { int.class, int.class }, diag);
            if (b.mInvDecrStack17 == null) {
                b.mInvDecrStack17 = bindUniqueMethod(lookup, clsInv, false, clsStack,
                    new Class<?>[] { int.class, int.class }, diag);
            }
            b.mInvStackLimit17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "getInventoryStackLimit",
                "()I", false, new Class<?>[0], diag);
            b.mInvIsValid17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "isItemValidForSlot",
                "(IL" + MC17_ITEM_STACK + ";)Z", false, new Class<?>[] { int.class, clsStack }, diag);
            if (b.mInvIsValid17 == null) {
                b.mInvIsValid17 = bindUniqueMethod(lookup, clsInv, false, boolean.class,
                    new Class<?>[] { int.class, clsStack }, diag);
            }
            b.mInvMarkDirty17 = bindMappedMethod(syms, cl, lookup, clsInv, MC17_IINVENTORY, "markDirty",
                "()V", false, new Class<?>[0], diag);

            b.mSidedGetSlots17 = bindMappedMethod(syms, cl, lookup, clsSided, MC17_ISIDED_INVENTORY,
                "getAccessibleSlotsFromSide", "(I)[I", false, new Class<?>[] { int.class }, diag);
            if (b.mSidedGetSlots17 == null) {
                b.mSidedGetSlots17 = bindUniqueMethod(lookup, clsSided, false, int[].class,
                    new Class<?>[] { int.class }, diag);
            }
            b.mSidedCanInsert17 = bindMappedMethod(syms, cl, lookup, clsSided, MC17_ISIDED_INVENTORY,
                "canInsertItem", "(IL" + MC17_ITEM_STACK + ";I)Z",
                false, new Class<?>[] { int.class, clsStack, int.class }, diag);
            b.mSidedCanExtract17 = bindMappedMethod(syms, cl, lookup, clsSided, MC17_ISIDED_INVENTORY,
                "canExtractItem", "(IL" + MC17_ITEM_STACK + ";I)Z",
                false, new Class<?>[] { int.class, clsStack, int.class }, diag);

            b.fStackSizeGet17 = bindMappedFieldGetter(syms, lookup, clsStack, MC17_ITEM_STACK, "stackSize", false, diag);
            b.fStackSizeSet17 = bindMappedFieldSetter(syms, lookup, clsStack, MC17_ITEM_STACK, "stackSize", false, diag);
            b.mStackGetItem17 = bindMappedMethod(syms, cl, lookup, clsStack, MC17_ITEM_STACK, "getItem",
                "()L" + MC17_ITEM + ";", false, new Class<?>[0], diag);
            b.mStackGetMaxSize17 = bindMappedMethod(syms, cl, lookup, clsStack, MC17_ITEM_STACK, "getMaxStackSize",
                "()I", false, new Class<?>[0], diag);
            b.mStackCopy17 = bindMappedMethod(syms, cl, lookup, clsStack, MC17_ITEM_STACK, "copy",
                "()L" + MC17_ITEM_STACK + ";", false, new Class<?>[0], diag);
            if (clsItem != null) {
                b.cStackItemInt17 = bindConstructor(lookup, clsStack, new Class<?>[] { clsItem, int.class }, diag);
                b.cStackItemIntInt17 = bindConstructor(lookup, clsStack,
                    new Class<?>[] { clsItem, int.class, int.class }, diag);
            }
        }

        private static void resolveDirections(
            Object[] out, SymbolTable syms, ClassLoader cl, MethodHandles.Lookup lookup,
            Class<?> clsDir, HostDiagRing diag
        ) {
            if (clsDir == null) {
                return;
            }
            MethodHandle from3d = bindMappedMethod(syms, cl, lookup, clsDir, MC_DIRECTION, "from3DDataValue",
                "(I)L" + MC_DIRECTION + ";", true, new Class<?>[] { int.class }, diag);
            if (from3d == null) {
                from3d = bindUniqueMethod(lookup, clsDir, true, clsDir, new Class<?>[] { int.class }, diag);
            }
            if (from3d != null) {
                for (int i = 0; i < out.length; i++) {
                    try {
                        out[i] = from3d.invoke(i);
                    } catch (Throwable t) {
                        rethrowIfFatal(t);
                        if (diag != null) {
                            diag.warn(DIAG_INVOKE_ERROR, "Direction.from3DDataValue(" + i + ") failed: " + t);
                        }
                    }
                }
                return;
            }
            Object[] constants = clsDir.getEnumConstants();
            if (constants == null || constants.length == 0) {
                return;
            }
            MethodHandle get3d = bindMappedMethod(syms, cl, lookup, clsDir, MC_DIRECTION, "get3DDataValue",
                "()I", false, new Class<?>[0], diag);
            if (get3d != null) {
                for (int i = 0; i < constants.length; i++) {
                    try {
                        int idx = (int) get3d.invoke(constants[i]);
                        if (idx >= 0 && idx < out.length) {
                            out[idx] = constants[i];
                        }
                    } catch (Throwable t) {
                        rethrowIfFatal(t);
                        if (diag != null) {
                            diag.warn(DIAG_INVOKE_ERROR, "Direction.get3DDataValue failed: " + t);
                        }
                    }
                }
                return;
            }
            for (int i = 0; i < constants.length; i++) {
                if (constants[i] instanceof Enum<?>) {
                    String name = ((Enum<?>) constants[i]).name();
                    for (int f = 0; f < DIRECTION_NAMES.length; f++) {
                        if (DIRECTION_NAMES[f].equals(name)) {
                            out[f] = constants[i];
                            break;
                        }
                    }
                }
            }
        }

        /** Returns the packed Minecraft version code this instance was bound for. */
        public int mcVersion() {
            return mcVersion;
        }

        /** Returns {@code true} when required container read/write and stack count handles are bound. */
        public boolean isCoreBound() {
            if (legacy17) {
                return clsIInventory != null && mInvGetSize17 != null && mInvGetSlot17 != null
                    && mInvSetSlot17 != null && fStackSizeGet17 != null;
            }
            return clsContainer != null && mContGetSize != null && mContGetItem != null
                && mContSetItem != null && mStackGetCount != null;
        }

        /** Returns {@code true} when sided face slot and insert/extract handles are fully bound. */
        public boolean isSidedBound() {
            if (legacy17) {
                return clsISidedInventory != null && mSidedGetSlots17 != null
                    && mSidedCanInsert17 != null && mSidedCanExtract17 != null;
            }
            return clsWorldlyContainer != null && mWContGetSlots != null
                && mWContCanPlace != null && mWContCanTake != null && directions[FACE_DOWN] != null;
        }

        /** Returns {@code true} when double-chest container resolution is bound. */
        public boolean isDoubleChestBound() {
            if (legacy17) {
                return clsBlockChest17 != null && mBlockChestGetInv17 != null;
            }
            return (clsChestBlock != null && mChestGetContainer != null) || mHopperGetContainerAt != null;
        }

        @Override
        public boolean isProxy(Object obj) {
            return isMarrowProxy(obj);
        }

        @Override
        public Object resolveContainer(Object level, int x, int y, int z) {
            if (level == null || isProxy(level)) {
                return null;
            }
            try {
                if (legacy17) {
                    if (mWorldGetBlock17 != null) {
                        Object block = mWorldGetBlock17.invoke(level, x, y, z);
                        if (isProxy(block)) {
                            return null;
                        }
                        if (block != null && clsBlockChest17 != null && clsBlockChest17.isInstance(block)
                                && mBlockChestGetInv17 != null) {
                            Object inv = mBlockChestGetInv17.invoke(block, level, x, y, z);
                            if (inv != null) {
                                return isProxy(inv) ? null : inv;
                            }
                        }
                    }
                    if (mWorldGetTile17 != null && clsIInventory != null) {
                        Object te = mWorldGetTile17.invoke(level, x, y, z);
                        if (te != null && !isProxy(te) && clsIInventory.isInstance(te)) {
                            return te;
                        }
                    }
                    return null;
                }
                if (cBlockPos == null) {
                    return null;
                }
                Object pos = cBlockPos.invoke(x, y, z);
                if (pos == null) {
                    return null;
                }
                Object state = null;
                Object block = null;
                if (mLevelGetBlockState != null) {
                    state = mLevelGetBlockState.invoke(level, pos);
                    if (isProxy(state)) {
                        return null;
                    }
                    if (state != null && mStateGetBlock != null) {
                        block = mStateGetBlock.invoke(state);
                        if (isProxy(block)) {
                            return null;
                        }
                    }
                    if (block != null && clsChestBlock != null && clsChestBlock.isInstance(block)
                            && mChestGetContainer != null) {
                        Object cont = mChestGetContainer.invoke(block, state, level, pos, Boolean.TRUE);
                        if (cont != null) {
                            return isProxy(cont) ? null : cont;
                        }
                    }
                }
                if (mHopperGetContainerAt != null) {
                    Object cont = mHopperGetContainerAt.invoke(level, pos);
                    if (cont != null) {
                        return isProxy(cont) ? null : cont;
                    }
                }
                if (mLevelGetBlockEntity != null && clsContainer != null) {
                    Object be = mLevelGetBlockEntity.invoke(level, pos);
                    if (be != null && !isProxy(be) && clsContainer.isInstance(be)) {
                        return be;
                    }
                }
                if (block != null && state != null && clsWorldlyContainerHolder != null
                        && mWchGetContainer != null && clsWorldlyContainerHolder.isInstance(block)) {
                    Object cont = mWchGetContainer.invoke(block, state, level, pos);
                    if (cont != null && !isProxy(cont)) {
                        return cont;
                    }
                }
                return null;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "Reflective resolveContainer failed: " + t);
                return null;
            }
        }

        @Override
        public boolean hasPendingLootTable(Object container) {
            return hasPendingLootTableDepth(container, 0);
        }

        private boolean hasPendingLootTableDepth(Object container, int depth) {
            if (container == null || legacy17 || depth > 4) {
                return false;
            }
            try {
                if (clsCompoundContainer != null && clsCompoundContainer.isInstance(container)) {
                    Object c1 = fCompound1 != null ? fCompound1.invoke(container) : null;
                    if (hasPendingLootTableDepth(c1, depth + 1)) {
                        return true;
                    }
                    Object c2 = fCompound2 != null ? fCompound2.invoke(container) : null;
                    return hasPendingLootTableDepth(c2, depth + 1);
                }
                if ((clsRandomizableContainerBe != null && clsRandomizableContainerBe.isInstance(container))
                        || (clsRandomizableContainer != null && clsRandomizableContainer.isInstance(container))) {
                    if (mRandGetLootTable != null) {
                        return mRandGetLootTable.invoke(container) != null;
                    }
                    if (fRandLootTable != null) {
                        return fRandLootTable.invoke(container) != null;
                    }
                }
                MethodHandle probe = LOOT_TABLE_PROBE_CACHE.get(container.getClass());
                if (probe != NO_LOOT_PROBE) {
                    return probe.invoke(container) != null;
                }
                return false;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "hasPendingLootTable probe failed: " + t);
                return true;
            }
        }

        @Override
        public boolean isSided(Object container) {
            if (container == null) {
                return false;
            }
            if (legacy17) {
                return clsISidedInventory != null && clsISidedInventory.isInstance(container);
            }
            return clsWorldlyContainer != null && clsWorldlyContainer.isInstance(container);
        }

        @Override
        public int getContainerSize(Object container) {
            if (container == null) {
                return 0;
            }
            MethodHandle mh = legacy17 ? mInvGetSize17 : mContGetSize;
            if (mh == null) {
                return 0;
            }
            try {
                return (int) mh.invoke(container);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "getContainerSize failed: " + t);
                return 0;
            }
        }

        @Override
        public int[] getSlotsForFace(Object container, int face) {
            if (!isSided(container) || face == FACE_NONE) {
                return null;
            }
            if (!isDirectionalFace(face)) {
                return EMPTY_INTS;
            }
            try {
                if (legacy17) {
                    if (mSidedGetSlots17 == null) {
                        warn(DIAG_SIDED_UNBOUND, "ISidedInventory.getAccessibleSlotsFromSide is unbound");
                        return EMPTY_INTS;
                    }
                    Object raw = mSidedGetSlots17.invoke(container, face);
                    return raw instanceof int[] ? (int[]) raw : EMPTY_INTS;
                }
                Object dir = directions[face];
                if (mWContGetSlots == null || dir == null) {
                    warn(DIAG_SIDED_UNBOUND, "WorldlyContainer.getSlotsForFace or Direction is unbound");
                    return EMPTY_INTS;
                }
                Object raw = mWContGetSlots.invoke(container, dir);
                return raw instanceof int[] ? (int[]) raw : EMPTY_INTS;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "getSlotsForFace failed: " + t);
                return EMPTY_INTS;
            }
        }

        @Override
        public Object getItem(Object container, int slot) {
            MethodHandle mh = legacy17 ? mInvGetSlot17 : mContGetItem;
            if (container == null || mh == null) {
                String msg = "getItem(" + slot + ") failed: container or getItem handle is unavailable";
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg);
            }
            try {
                return mh.invoke(container, slot);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                String msg = "getItem(" + slot + ") failed: " + t;
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg, t);
            }
        }

        @Override
        public void setItem(Object container, int slot, Object stack) {
            MethodHandle mh = legacy17 ? mInvSetSlot17 : mContSetItem;
            if (container == null || mh == null) {
                String msg = "setItem(" + slot + ") failed: container or setItem handle is unavailable";
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg);
            }
            Object value = (stack == null && !legacy17) ? modernEmptyStack : stack;
            try {
                mh.invoke(container, slot, value);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                String msg = "setItem(" + slot + ") failed: " + t;
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg, t);
            }
        }

        @Override
        public int getMaxStackSize(Object container) {
            MethodHandle mh = legacy17 ? mInvStackLimit17 : mContGetMaxStack;
            if (container == null || mh == null) {
                return DEFAULT_MAX_STACK_SIZE;
            }
            try {
                return (int) mh.invoke(container);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "getMaxStackSize failed: " + t);
                return DEFAULT_MAX_STACK_SIZE;
            }
        }

        @Override
        public int getMaxStackSizeForStack(Object container, Object stack) {
            int limit = Math.min(getMaxStackSize(container), getStackMaxSize(stack));
            if (!legacy17 && container != null && stack != null && mContGetMaxStackStack != null) {
                try {
                    limit = Math.min(limit, (int) mContGetMaxStackStack.invoke(container, stack));
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    warn(DIAG_INVOKE_ERROR, "getMaxStackSize(ItemStack) failed: " + t);
                }
            }
            return Math.max(0, limit);
        }

        @Override
        public boolean canPlaceItem(Object container, int slot, Object stack) {
            MethodHandle mh = legacy17 ? mInvIsValid17 : mContCanPlace;
            if (container == null || mh == null) {
                return true;
            }
            try {
                return (boolean) mh.invoke(container, slot, stack);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "canPlaceItem(" + slot + ") failed: " + t);
                return false;
            }
        }

        @Override
        public boolean canPlaceItemThroughFace(Object container, int slot, Object stack, int face) {
            if (!isSided(container) || face == FACE_NONE) {
                return true;
            }
            if (!isDirectionalFace(face)) {
                return false;
            }
            try {
                if (legacy17) {
                    if (mSidedCanInsert17 == null) {
                        warn(DIAG_SIDED_UNBOUND, "ISidedInventory.canInsertItem is unbound");
                        return false;
                    }
                    return (boolean) mSidedCanInsert17.invoke(container, slot, stack, face);
                }
                Object dir = directions[face];
                if (mWContCanPlace == null || dir == null) {
                    warn(DIAG_SIDED_UNBOUND, "WorldlyContainer.canPlaceItemThroughFace or Direction is unbound");
                    return false;
                }
                return (boolean) mWContCanPlace.invoke(container, slot, stack, dir);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "canPlaceItemThroughFace(" + slot + ", " + face + ") failed: " + t);
                return false;
            }
        }

        @Override
        public boolean canTakeItemThroughFace(Object container, int slot, Object stack, int face) {
            if (!isSided(container) || face == FACE_NONE) {
                return true;
            }
            if (!isDirectionalFace(face)) {
                return false;
            }
            try {
                if (legacy17) {
                    if (mSidedCanExtract17 == null) {
                        warn(DIAG_SIDED_UNBOUND, "ISidedInventory.canExtractItem is unbound");
                        return false;
                    }
                    return (boolean) mSidedCanExtract17.invoke(container, slot, stack, face);
                }
                Object dir = directions[face];
                if (mWContCanTake == null || dir == null) {
                    warn(DIAG_SIDED_UNBOUND, "WorldlyContainer.canTakeItemThroughFace or Direction is unbound");
                    return false;
                }
                return (boolean) mWContCanTake.invoke(container, slot, stack, dir);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "canTakeItemThroughFace(" + slot + ", " + face + ") failed: " + t);
                return false;
            }
        }

        @Override
        public void setChanged(Object container) {
            MethodHandle mh = legacy17 ? mInvMarkDirty17 : mContSetChanged;
            if (container == null || mh == null) {
                return;
            }
            try {
                mh.invoke(container);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "setChanged/markDirty failed: " + t);
            }
        }

        @Override
        public boolean isStackEmpty(Object stack) {
            if (stack == null) {
                return true;
            }
            if (!legacy17 && mStackIsEmpty != null) {
                try {
                    if ((boolean) mStackIsEmpty.invoke(stack)) {
                        return true;
                    }
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    String msg = "ItemStack.isEmpty failed: " + t;
                    warn(DIAG_INVOKE_ERROR, msg);
                    throw new IllegalStateException(msg, t);
                }
            }
            return getStackCount(stack) <= 0;
        }

        @Override
        public int getStackCount(Object stack) {
            if (stack == null) {
                return 0;
            }
            MethodHandle mh = legacy17 ? fStackSizeGet17 : mStackGetCount;
            if (mh == null) {
                String msg = "getStackCount failed: stack count handle is unavailable";
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg);
            }
            try {
                return (int) mh.invoke(stack);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                String msg = "getStackCount failed: " + t;
                warn(DIAG_INVOKE_ERROR, msg);
                throw new IllegalStateException(msg, t);
            }
        }

        @Override
        public int getStackMaxSize(Object stack) {
            if (stack == null) {
                return DEFAULT_MAX_STACK_SIZE;
            }
            MethodHandle mh = legacy17 ? mStackGetMaxSize17 : mStackGetMaxSize;
            if (mh == null) {
                return DEFAULT_MAX_STACK_SIZE;
            }
            try {
                return (int) mh.invoke(stack);
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "getStackMaxSize failed: " + t);
                return DEFAULT_MAX_STACK_SIZE;
            }
        }

        @Override
        public Object copyStackWithCount(Object stack, int newCount) {
            if (stack == null || newCount <= 0) {
                return emptyStack();
            }
            try {
                if (legacy17) {
                    if (mStackCopy17 != null && fStackSizeSet17 != null) {
                        Object copied = mStackCopy17.invoke(stack);
                        if (copied != null) {
                            fStackSizeSet17.invoke(copied, newCount);
                            return copied;
                        }
                    }
                    if (fStackSizeSet17 != null) {
                        fStackSizeSet17.invoke(stack, newCount);
                        return stack;
                    }
                    return null;
                }
                if (mStackCopyWithCount != null) {
                    return mStackCopyWithCount.invoke(stack, newCount);
                }
                if (mStackCopy != null && mStackSetCount != null) {
                    Object copied = mStackCopy.invoke(stack);
                    if (copied != null) {
                        mStackSetCount.invoke(copied, newCount);
                        return copied;
                    }
                }
                if (mStackSetCount != null) {
                    mStackSetCount.invoke(stack, newCount);
                    return stack;
                }
                return null;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "copyStackWithCount failed: " + t);
                return null;
            }
        }

        @Override
        public int shrinkSlot(Object container, int slot, Object currentStack, int amount) {
            boolean hasNonMutatingCopy = legacy17
                ? (mStackCopy17 != null && fStackSizeSet17 != null)
                : (mStackCopyWithCount != null || (mStackCopy != null && mStackSetCount != null));
            MethodHandle removeMh = legacy17 ? mInvDecrStack17 : mContRemoveItem;
            if (!hasNonMutatingCopy && removeMh != null && container != null) {
                int take = Math.min(getStackCount(currentStack), amount);
                if (take <= 0) {
                    return 0;
                }
                try {
                    Object removed = removeMh.invoke(container, slot, take);
                    return isStackEmpty(removed) ? 0 : getStackCount(removed);
                } catch (Throwable t) {
                    rethrowIfFatal(t);
                    String msg = "removeItem/decrStackSize(" + slot + ") failed: " + t;
                    warn(DIAG_INVOKE_ERROR, msg);
                    throw new IllegalStateException(msg, t);
                }
            }
            return ContainerOps.super.shrinkSlot(container, slot, currentStack, amount);
        }

        @Override
        public String getStackItemId(Object stack) {
            if (stack == null || itemResolver == null) {
                return null;
            }
            MethodHandle mh = legacy17 ? mStackGetItem17 : mStackGetItem;
            if (mh == null) {
                return null;
            }
            try {
                Object item = mh.invoke(stack);
                return item != null ? itemResolver.getItemId(item) : null;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_INVOKE_ERROR, "getStackItemId failed: " + t);
                return null;
            }
        }

        @Override
        public Object emptyStack() {
            return legacy17 ? null : modernEmptyStack;
        }

        @Override
        public Object createStack(String itemId, int count, int metaId, byte[] canonicalMcp1) {
            if (count <= 0 || itemResolver == null) {
                return null;
            }
            Object item = itemResolver.resolveItem(itemId);
            if (item == null) {
                return null;
            }
            Object custom = itemResolver.createStack(item, itemId, count, metaId, canonicalMcp1);
            if (custom != null) {
                return custom;
            }
            if (metaId != ComponentInternBridge.META_ID_EMPTY) {
                return null;
            }
            try {
                if (legacy17) {
                    if (cStackItemInt17 != null) {
                        return cStackItemInt17.invoke(item, count);
                    }
                    if (cStackItemIntInt17 != null) {
                        return cStackItemIntInt17.invoke(item, count, 0);
                    }
                    return null;
                }
                if (cStackItemInt != null) {
                    return cStackItemInt.invoke(item, count);
                }
                return null;
            } catch (Throwable t) {
                rethrowIfFatal(t);
                warn(DIAG_STACK_CREATE_FAIL, "ItemStack constructor failed for " + itemId + ": " + t);
                return null;
            }
        }

        private void warn(String code, String message) {
            if (diag != null) {
                diag.warn(code, message);
            }
        }

        // ---- Reflection helpers (zero hardcoded obfuscated literals) ----

        private static Class<?> loadMappedClass(SymbolTable syms, ClassLoader cl, String mojangInternal) {
            String runtime = syms.findClass(mojangInternal);
            if (runtime == null || runtime.isEmpty()) {
                return null;
            }
            try {
                return Class.forName(runtime.replace('/', '.'), false, cl);
            } catch (ClassNotFoundException | LinkageError miss) {
                return null;
            }
        }

        private static MethodHandle bindMappedMethod(
            SymbolTable syms,
            ClassLoader cl,
            MethodHandles.Lookup lookup,
            Class<?> owner,
            String mojangOwner,
            String mojangName,
            String mojangDesc,
            boolean isStatic,
            Class<?>[] paramTypes,
            HostDiagRing diag
        ) {
            if (owner == null) {
                return null;
            }
            SymbolTable.Entry entry = syms.findMethod(mojangOwner, mojangName, mojangDesc);
            if (entry == null || entry.name() == null || entry.name().isEmpty()) {
                return null;
            }
            Class<?>[] params = paramTypes;
            if (hasNullClass(params)) {
                params = parseParamTypes(entry.desc(), cl);
            }
            if (hasNullClass(params)) {
                return null;
            }
            Method m = findMethodInHierarchy(owner, entry.name(), isStatic, params);
            if (m == null) {
                return null;
            }
            return unreflectMethod(lookup, m, diag);
        }

        private static MethodHandle bindUniqueMethod(
            MethodHandles.Lookup lookup,
            Class<?> owner,
            boolean isStatic,
            Class<?> returnType,
            Class<?>[] paramTypes,
            HostDiagRing diag
        ) {
            if (owner == null || returnType == null || hasNullClass(paramTypes)) {
                return null;
            }
            Map<String, Method> found = new LinkedHashMap<String, Method>();
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                collectMatchingMethods(c.getDeclaredMethods(), isStatic, returnType, paramTypes, found);
            }
            if (owner.isInterface()) {
                collectMatchingMethods(owner.getMethods(), isStatic, returnType, paramTypes, found);
            }
            if (found.size() != 1) {
                return null;
            }
            return unreflectMethod(lookup, found.values().iterator().next(), diag);
        }

        private static void collectMatchingMethods(
            Method[] methods,
            boolean isStatic,
            Class<?> returnType,
            Class<?>[] paramTypes,
            Map<String, Method> out
        ) {
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                if (Modifier.isStatic(m.getModifiers()) != isStatic) {
                    continue;
                }
                if (m.getReturnType() != returnType) {
                    continue;
                }
                if (Arrays.equals(m.getParameterTypes(), paramTypes)) {
                    String sig = m.getName() + Arrays.toString(paramTypes) + returnType.getName();
                    if (!out.containsKey(sig)) {
                        out.put(sig, m);
                    }
                }
            }
        }

        private static Method findMethodInHierarchy(Class<?> owner, String name, boolean isStatic, Class<?>[] params) {
            for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
                try {
                    Method m = c.getDeclaredMethod(name, params);
                    if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                        return m;
                    }
                } catch (NoSuchMethodException miss) {
                    // Continue searching hierarchy.
                }
            }
            if (owner.isInterface()) {
                try {
                    Method m = owner.getMethod(name, params);
                    if (Modifier.isStatic(m.getModifiers()) == isStatic) {
                        return m;
                    }
                } catch (NoSuchMethodException miss) {
                    // Fall through to interface recursion for non-public interfaces.
                }
                Class<?>[] ifaces = owner.getInterfaces();
                for (int i = 0; i < ifaces.length; i++) {
                    Method m = findMethodInHierarchy(ifaces[i], name, isStatic, params);
                    if (m != null) {
                        return m;
                    }
                }
            }
            return null;
        }

        private static MethodHandle bindUniqueFieldGetter(
            MethodHandles.Lookup lookup, Class<?> owner, Class<?> fieldType
        ) {
            Field found = null;
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] fields = c.getDeclaredFields();
                for (int i = 0; i < fields.length; i++) {
                    Field f = fields[i];
                    if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (f.getType() == fieldType) {
                        if (found != null) {
                            return null;
                        }
                        found = f;
                    }
                }
            }
            if (found == null) {
                return null;
            }
            try {
                tryMakeAccessible(found);
                return lookup.unreflectGetter(found);
            } catch (IllegalAccessException | RuntimeException e) {
                return null;
            }
        }

        private static MethodHandle[] bindTwoFieldGetters(
            MethodHandles.Lookup lookup, Class<?> owner, Class<?> fieldType
        ) {
            List<Field> matches = new ArrayList<Field>(2);
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] fields = c.getDeclaredFields();
                for (int i = 0; i < fields.length; i++) {
                    Field f = fields[i];
                    if (f.isSynthetic() || Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    if (fieldType.isAssignableFrom(f.getType())) {
                        matches.add(f);
                    }
                }
            }
            if (matches.size() != 2) {
                return null;
            }
            try {
                Field f0 = matches.get(0);
                Field f1 = matches.get(1);
                tryMakeAccessible(f0);
                tryMakeAccessible(f1);
                return new MethodHandle[] { lookup.unreflectGetter(f0), lookup.unreflectGetter(f1) };
            } catch (IllegalAccessException | RuntimeException e) {
                return null;
            }
        }

        private static MethodHandle bindMappedFieldGetter(
            SymbolTable syms, MethodHandles.Lookup lookup, Class<?> owner,
            String mojangOwner, String mojangName, boolean isStatic, HostDiagRing diag
        ) {
            Field f = findMappedField(syms, owner, mojangOwner, mojangName, isStatic);
            if (f == null) {
                return null;
            }
            try {
                tryMakeAccessible(f);
                return lookup.unreflectGetter(f);
            } catch (IllegalAccessException | RuntimeException e) {
                if (diag != null) {
                    diag.warn(DIAG_BIND_MISSING, "Could not bind getter " + mojangOwner + "." + mojangName + ": " + e);
                }
                return null;
            }
        }

        private static MethodHandle bindMappedFieldSetter(
            SymbolTable syms, MethodHandles.Lookup lookup, Class<?> owner,
            String mojangOwner, String mojangName, boolean isStatic, HostDiagRing diag
        ) {
            Field f = findMappedField(syms, owner, mojangOwner, mojangName, isStatic);
            if (f == null) {
                return null;
            }
            try {
                tryMakeAccessible(f);
                return lookup.unreflectSetter(f);
            } catch (IllegalAccessException | RuntimeException e) {
                if (diag != null) {
                    diag.warn(DIAG_BIND_MISSING, "Could not bind setter " + mojangOwner + "." + mojangName + ": " + e);
                }
                return null;
            }
        }

        private static Field findMappedField(
            SymbolTable syms, Class<?> owner, String mojangOwner, String mojangName, boolean isStatic
        ) {
            if (owner == null) {
                return null;
            }
            SymbolTable.Entry entry = syms.findField(mojangOwner, mojangName);
            if (entry == null || entry.name() == null || entry.name().isEmpty()) {
                return null;
            }
            String name = entry.name();
            for (Class<?> c = owner; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                        return f;
                    }
                } catch (NoSuchFieldException miss) {
                    // Continue searching superclass chain.
                }
            }
            return null;
        }

        private static MethodHandle bindConstructor(
            MethodHandles.Lookup lookup, Class<?> owner, Class<?>[] paramTypes, HostDiagRing diag
        ) {
            if (owner == null || hasNullClass(paramTypes)) {
                return null;
            }
            try {
                Constructor<?> ctor = owner.getDeclaredConstructor(paramTypes);
                if (!Modifier.isPublic(ctor.getModifiers())
                        || !Modifier.isPublic(ctor.getDeclaringClass().getModifiers())) {
                    ctor.setAccessible(true);
                }
                return lookup.unreflectConstructor(ctor);
            } catch (NoSuchMethodException miss) {
                return null;
            } catch (IllegalAccessException | RuntimeException e) {
                if (diag != null) {
                    diag.warn(DIAG_BIND_MISSING, "Could not bind constructor for " + owner.getName() + ": " + e);
                }
                return null;
            }
        }

        private static MethodHandle unreflectMethod(MethodHandles.Lookup lookup, Method m, HostDiagRing diag) {
            try {
                if (!Modifier.isPublic(m.getModifiers())
                        || !Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                    m.setAccessible(true);
                }
                return lookup.unreflect(m);
            } catch (IllegalAccessException | RuntimeException e) {
                if (diag != null) {
                    diag.warn(DIAG_BIND_MISSING, "Could not unreflect method " + m.getName() + ": " + e);
                }
                return null;
            }
        }

        private static void tryMakeAccessible(Field f) {
            if (!Modifier.isPublic(f.getModifiers())
                    || !Modifier.isPublic(f.getDeclaringClass().getModifiers())
                    || Modifier.isFinal(f.getModifiers())) {
                f.setAccessible(true);
            }
        }

        private static boolean hasNullClass(Class<?>[] classes) {
            if (classes == null) {
                return true;
            }
            for (int i = 0; i < classes.length; i++) {
                if (classes[i] == null) {
                    return true;
                }
            }
            return false;
        }

        private static Class<?>[] parseParamTypes(String desc, ClassLoader cl) {
            if (desc == null || desc.isEmpty()) {
                return null;
            }
            try {
                return MethodType.fromMethodDescriptorString(desc, cl).parameterArray();
            } catch (IllegalArgumentException | TypeNotPresentException | LinkageError miss) {
                return null;
            }
        }
    }
}
