package com.marrow.hostcore;

import java.io.ByteArrayInputStream;
import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Standalone, 3-version ({@code 1.7.10}, {@code 1.21.1}, {@code 26.1.2}) dispatcher for world
 * item drops ({@link HostAbi#CMD_DROP_ITEMS}), player teleports ({@link HostAbi#CMD_TELEPORT}),
 * and synthetic vanilla mouse input ({@link HostAbi#CMD_SYNTH_MOUSE}).
 *
 * <p>Every Minecraft class, field, and method lookup goes strictly through {@link SymbolTable}
 * using canonical Mojang/MCP internal names, with {@code setAccessible(true)} plus
 * {@link MethodHandles.Lookup#unreflect} fallback for non-public members.
 *
 * <p>Metadata restoration for {@code metaId != 0} fails closed: if an interned {@code MCP1}
 * patch cannot be decoded or applied to a host {@code ItemStack}, no bare stack is ever spawned.
 */
public final class HostWorldActions {
    /** Fixed 16-byte header length of {@link HostAbi#CMD_DROP_ITEMS} (opcode 10). */
    public static final int CMD_DROP_ITEMS_HEADER_BYTES = 16;
    /** Byte stride of each {@code ResourceStack} entry inside {@link HostAbi#CMD_DROP_ITEMS}. */
    public static final int CMD_DROP_ITEMS_ENTRY_BYTES = 16;
    /** Fixed 40-byte payload length of {@link HostAbi#CMD_TELEPORT} (opcode 4). */
    public static final int CMD_TELEPORT_BYTES = 40;
    /** Fixed 16-byte payload length of {@link HostAbi#CMD_SYNTH_MOUSE} (opcode 36). */
    public static final int CMD_SYNTH_MOUSE_BYTES = HostAbi.CMD_SYNTH_MOUSE_BYTES;
    /** Fixed 16-byte wire length of {@code WorldWrite.chunk_force} ({@code dim:i32, cx:i32, cz:i32, force:u8, pad:[u8;3]}). */
    public static final int CHUNK_FORCE_WIRE_BYTES = 16;
    /** Fixed 40-byte payload length of {@link HostAbi#CMD_ENTITY_SPAWN} (opcode 16). */
    public static final int CMD_ENTITY_SPAWN_BYTES = 40;
    /** Fixed 8-byte payload length of {@link HostAbi#CMD_ENTITY_DESPAWN} (opcode 17). */
    public static final int CMD_ENTITY_DESPAWN_BYTES = 8;
    /** Minimum 6-byte record header length of {@link HostAbi#CMD_ENTITY_SYNC} (opcode 18: {@code mc_id:i32, mask:u16}). */
    public static final int CMD_ENTITY_SYNC_MIN_BYTES = 6;
    /** Dirty-mask bit for world position ({@code x:f64, y:f64, z:f64}) in {@link HostAbi#CMD_ENTITY_SYNC}. */
    public static final int ENTITY_SYNC_DIRTY_POS = 1;
    /** Dirty-mask bit for linear velocity ({@code vx:f32, vy:f32, vz:f32}) in {@link HostAbi#CMD_ENTITY_SYNC}. */
    public static final int ENTITY_SYNC_DIRTY_VEL = 1 << 1;
    /** Dirty-mask bit for facing rotation ({@code yaw:f32, pitch:f32}) in {@link HostAbi#CMD_ENTITY_SYNC}. */
    public static final int ENTITY_SYNC_DIRTY_ROT = 1 << 2;
    /** Bitmask of dirty fields accepted by {@link EntitySyncCommand}. */
    public static final int ENTITY_SYNC_SUPPORTED_MASK =
            ENTITY_SYNC_DIRTY_POS | ENTITY_SYNC_DIRTY_VEL | ENTITY_SYNC_DIRTY_ROT;
    /** Maximum accepted absolute horizontal entity coordinate ({@code |x|}, {@code |z|}). */
    public static final double MAX_ENTITY_HORIZONTAL_COORD = 30_000_000.0;
    /** Maximum accepted absolute vertical entity coordinate ({@code |y|}). */
    public static final double MAX_ENTITY_VERTICAL_COORD = 10_000.0;
    /** Maximum accepted absolute entity velocity component in blocks per tick. */
    public static final float MAX_ENTITY_VELOCITY = 1024.0f;

    /** Maximum number of queued {@link HostAbi#CMD_DROP_ITEMS} commands awaiting level load. */
    public static final int MAX_PENDING_DROPS = 256;
    /** Maximum number of distinct pending chunk force requests across dimensions. */
    public static final int MAX_PENDING_CHUNK_FORCES = 4096;
    /** Upper bound on item entities spawned by a single {@link HostAbi#CMD_DROP_ITEMS} command. */
    public static final int MAX_ENTITIES_PER_DROP = 4096;
    /** Default stack size cap when {@code ItemStack.getMaxStackSize()} is unbound. */
    public static final int DEFAULT_MAX_STACK_SIZE = 64;
    /** Standard vanilla item pickup delay in server ticks (0.5 s). */
    public static final int DEFAULT_PICKUP_DELAY_TICKS = 10;

    /** {@code resource.ResourceKind.Item} discriminant (top 4 bits of packed {@code ResourceKey}). */
    public static final int RESOURCE_KIND_ITEM = 0;
    private static final int RESOURCE_KIND_SHIFT = 60;
    private static final int RESOURCE_ID_SHIFT = 32;
    private static final long RESOURCE_ID_MASK = 0x0FFFFFFFL;
    private static final long RESOURCE_META_MASK = 0xFFFFFFFFL;

    /** Fixed-point scale for signed 10-bit velocity lanes packed in {@code vel_packed} (1/256 b/t). */
    private static final double VEL_FIXED_SCALE = 256.0;
    private static final int VEL_LANE_MIN = -512;
    private static final int VEL_LANE_MAX = 511;
    private static final int VEL_LANE_MASK = 0x3FF;

    /** Minimum interval between repeated {@code HWA_DROP_QUEUE_FULL} warnings in milliseconds (5 s). */
    public static final long OVERFLOW_WARN_INTERVAL_MS = 5_000L;

    private static final int MAX_LOGGED_ONCE_KEYS = 256;
    private static final int MIN_BUTTON = HostAbi.SYNTH_MOUSE_BUTTON_LEFT;
    private static final int MAX_BUTTON = HostAbi.SYNTH_MOUSE_BUTTON_MIDDLE;
    private static final int MIN_ACTION = HostAbi.SYNTH_MOUSE_ACTION_UP;
    private static final int MAX_ACTION = HostAbi.SYNTH_MOUSE_ACTION_MOVE;

    // Canonical Mojang internal names (1.21.1 / 26.1.2).
    private static final String M_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String M_WINDOW = "com/mojang/blaze3d/platform/Window";
    private static final String M_MOUSE_HANDLER = "net/minecraft/client/MouseHandler";
    private static final String M_MOUSE_BUTTON_INFO = "net/minecraft/client/input/MouseButtonInfo";
    private static final String M_SERVER = "net/minecraft/server/MinecraftServer";
    private static final String M_SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    private static final String M_LEVEL = "net/minecraft/world/level/Level";
    private static final String M_LEVEL_ACCESSOR = "net/minecraft/world/level/LevelAccessor";
    private static final String M_LEVEL_READER = "net/minecraft/world/level/LevelReader";
    private static final String M_LEVEL_WRITER = "net/minecraft/world/level/LevelWriter";
    private static final String M_CHUNK_SOURCE = "net/minecraft/world/level/chunk/ChunkSource";
    private static final String M_LEVEL_CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
    private static final String M_PLAYER_LIST = "net/minecraft/server/players/PlayerList";
    private static final String M_SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    private static final String M_SERVER_NET = "net/minecraft/server/network/ServerGamePacketListenerImpl";
    private static final String M_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String M_ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
    private static final String M_ENTITY_SPAWN_REASON = "net/minecraft/world/entity/EntitySpawnReason";
    private static final String M_ITEM_ENTITY = "net/minecraft/world/entity/item/ItemEntity";
    private static final String M_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String M_ITEM = "net/minecraft/world/item/Item";
    private static final String M_ITEM_LIKE = "net/minecraft/world/level/ItemLike";
    private static final String M_DATA_PATCH = "net/minecraft/core/component/DataComponentPatch";
    private static final String M_BUILT_IN_REG = "net/minecraft/core/registries/BuiltInRegistries";
    private static final String M_REGISTRY = "net/minecraft/core/Registry";
    private static final String M_RESOURCE_KEY = "net/minecraft/resources/ResourceKey";
    private static final String M_RESOURCE_LOC = "net/minecraft/resources/ResourceLocation";
    private static final String M_IDENTIFIER = "net/minecraft/resources/Identifier";

    // Canonical MCP internal names (1.7.10).
    private static final String L_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String L_GUI_SCREEN = "net/minecraft/client/gui/GuiScreen";
    private static final String L_GAME_SETTINGS = "net/minecraft/client/settings/GameSettings";
    private static final String L_SERVER = "net/minecraft/server/MinecraftServer";
    private static final String L_WORLD = "net/minecraft/world/World";
    private static final String L_WORLD_SERVER = "net/minecraft/world/WorldServer";
    private static final String L_CHUNK_PROVIDER = "net/minecraft/world/chunk/IChunkProvider";
    private static final String L_WORLD_PROVIDER = "net/minecraft/world/WorldProvider";
    private static final String L_CFG_MANAGER = "net/minecraft/server/management/ServerConfigurationManager";
    private static final String L_PLAYER_MP = "net/minecraft/entity/player/EntityPlayerMP";
    private static final String L_NET_HANDLER = "net/minecraft/network/NetHandlerPlayServer";
    private static final String L_ENTITY = "net/minecraft/entity/Entity";
    private static final String L_ENTITY_ITEM = "net/minecraft/entity/item/EntityItem";
    private static final String L_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String L_ITEM = "net/minecraft/item/Item";
    private static final String L_REGISTRY_NS = "net/minecraft/util/RegistryNamespaced";
    private static final String L_NBT_COMPOUND = "net/minecraft/nbt/NBTTagCompound";
    private static final String L_NBT_TOOLS = "net/minecraft/nbt/CompressedStreamTools";
    private static final String L_NBT_TRACKER = "net/minecraft/nbt/NBTSizeTracker";

    private static final ThreadLocal<int[]> SYNTH_MOUSE_DEPTH = new ThreadLocal<int[]>() {
        @Override
        protected int[] initialValue() {
            return new int[1];
        }
    };

    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final String DEFAULT_NAMESPACE = "minecraft";

    private final int mcVersion;
    private final SymbolTable symbols;
    private final ClassLoader explicitLoader;
    private final ItemStackResolver itemResolver;
    private final HostDiagRing diag;
    private final Set<String> loggedOnceKeys = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    private final Object pendingLock = new Object();
    private final Deque<PendingDrop> pendingDrops = new ArrayDeque<PendingDrop>();
    private int inFlightPendingDrops;
    private long pendingClearEpoch;
    private long nextPendingBatchId;

    private final Object overflowWarnLock = new Object();
    private boolean hasLoggedOverflowWarn;
    private long lastOverflowWarnMs;
    private long suppressedOverflowWarns;

    private final Object chunkForceLock = new Object();
    private final LinkedHashMap<ChunkForceKey, ChunkForceCommand> pendingChunkForces =
            new LinkedHashMap<ChunkForceKey, ChunkForceCommand>();
    private final Map<ChunkForceKey, InFlightChunkForce> inFlightChunkForces =
            new HashMap<ChunkForceKey, InFlightChunkForce>();
    private long pendingChunkForceClearEpoch;
    private final Object chunkForceOverflowWarnLock = new Object();
    private boolean hasLoggedChunkForceOverflowWarn;
    private long lastChunkForceOverflowWarnMs;
    private long suppressedChunkForceOverflowWarns;
    private final AtomicLong pendingChunkForceOverflowCount = new AtomicLong();

    private static final int MAX_TRACKED_ENTITY_IDS = 16_384;
    private static final int ENTITY_SYNC_POS_BYTES = 24;
    private static final int ENTITY_SYNC_VEL_BYTES = 12;
    private static final int ENTITY_SYNC_ROT_BYTES = 8;
    private final Object entityIdLock = new Object();
    private final LinkedHashMap<Long, Integer> trackedWireToMc = new LinkedHashMap<Long, Integer>();
    private final Map<Integer, Long> trackedMcToWire = new HashMap<Integer, Long>();

    private final AtomicLong pendingOverflowCount = new AtomicLong();
    private final AtomicLong failedFlushCount = new AtomicLong();
    private final AtomicLong partialCancelledCount = new AtomicLong();
    private final AtomicLong spawnedEntityCount = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    private volatile DropOutcome lastDropOutcome = DropOutcome.NONE;

    private volatile ServerHandles cachedServerHandles;
    private volatile ClientHandles cachedClientHandles;
    private volatile long windowHandleOverride;
    private volatile LongSupplier clockMillis = System::currentTimeMillis;

    private volatile boolean dispatchingSyntheticMouse;
    private volatile float lastGuiMouseX;
    private volatile float lastGuiMouseY;
    private volatile int synthMouseButtonsMask;
    private int lastSynthPressedButton = -1;
    private long lastSynthPressTimeMs;

    /**
     * Resolves a packed {@code ResourceKey} drop entry into a fresh host {@code ItemStack}.
     *
     * <p>When {@code metaId != 0}, implementations must return {@code null} whenever the metadata
     * cannot be decoded or applied. Returning a bare stack silently strips custom item data and
     * violates the fail-closed contract.
     */
    public interface ItemStackResolver {
        /**
         * Builds a distinct host {@code ItemStack} with {@code count} items and optional metadata
         * {@code metaId}, or returns {@code null} when resolution fails.
         */
        Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId);

        /**
         * Optional maximum stack size for a resolved stack. Return a positive integer to override,
         * or {@code <= 0} to query {@code ItemStack.getMaxStackSize()} via {@link SymbolTable}.
         */
        default int maxStackSize(Object stack) {
            return 0;
        }
    }

    /**
     * Optional override for deserializing a 1.7.10 named uncompressed {@code NBTTagCompound}.
     */
    public interface LegacyNbtReader {
        /** Reads one host {@code NBTTagCompound} from {@code nbtBytes}, or returns {@code null}. */
        Object readCompound(byte[] nbtBytes) throws IOException;
    }

    /** One decoded 16-byte {@code ResourceStack} entry from {@link HostAbi#CMD_DROP_ITEMS}. */
    public static final class DropStack {
        /** Raw packed 64-bit {@code ResourceKey} bits. */
        public final long keyBits;
        /** 4-bit {@code ResourceKind} nibble ({@code 0} = item). */
        public final int kind;
        /** 28-bit folded registry or definition identifier ({@code 1..0x0FFFFFFF}). */
        public final int id28;
        /** 32-bit interned {@code MCP1} metadata identifier ({@code 0} = plain). */
        public final int metaId;
        /** Positive item quantity before stack splitting. */
        public final long amount;

        /** Creates one validated {@code DropStack}. */
        public DropStack(long keyBits, int kind, int id28, int metaId, long amount) {
            this.keyBits = keyBits;
            this.kind = kind;
            this.id28 = id28;
            this.metaId = metaId;
            this.amount = amount;
        }
    }

    /** Decoded {@link HostAbi#CMD_DROP_ITEMS} (opcode 10) command. */
    public static final class DropItemsCommand {
        /** Signed 16-bit target dimension id ({@code 0} overworld, {@code -1} nether, {@code 1} end). */
        public final int dim;
        /** Raw packed 32-bit velocity ({@code 0} preserves default entity constructor velocity). */
        public final int velPacked;
        /** Raw packed 64-bit block position. */
        public final long pos64;
        /** Unpacked integer block X coordinate. */
        public final int blockX;
        /** Unpacked integer block Y coordinate. */
        public final int blockY;
        /** Unpacked integer block Z coordinate. */
        public final int blockZ;
        /** Spawn X coordinate at block center ({@code blockX + 0.5}). */
        public final double x;
        /** Spawn Y coordinate at block center ({@code blockY + 0.5}). */
        public final double y;
        /** Spawn Z coordinate at block center ({@code blockZ + 0.5}). */
        public final double z;
        private final DropStack[] stacks;

        /** Creates one decoded {@code DropItemsCommand}. */
        public DropItemsCommand(
                int dim,
                int velPacked,
                long pos64,
                int blockX,
                int blockY,
                int blockZ,
                DropStack[] stacks) {
            this.dim = dim;
            this.velPacked = velPacked;
            this.pos64 = pos64;
            this.blockX = blockX;
            this.blockY = blockY;
            this.blockZ = blockZ;
            this.x = blockX + 0.5;
            this.y = blockY + 0.5;
            this.z = blockZ + 0.5;
            this.stacks = stacks != null ? stacks.clone() : new DropStack[0];
        }

        /** Returns the number of stack entries in this command. */
        public int stackCount() {
            return stacks.length;
        }

        /** Returns the stack entry at {@code index}. */
        public DropStack stack(int index) {
            return stacks[index];
        }

        /** Returns a defensive copy of all stack entries. */
        public DropStack[] stacks() {
            return stacks.clone();
        }
    }

    /**
     * Explicit per-call result returned by {@link #spawnWorldItemDetailed} and
     * {@link #spawnWorldItemBatchDetailed} so callers can distinguish immediate spawn,
     * deferred queueing, queue overflow, validation failure, unloaded target rejection,
     * and spawn failure without inspecting a bare {@code boolean}.
     */
    public enum DropEnqueueResult {
        /** Every requested item entity was spawned immediately (or the command was empty). */
        SPAWNED,
        /** The command (or its unspawned remainder after partial spawn) was queued for retry. */
        QUEUED,
        /** Rejected because the pending drop queue lacked sufficient remaining capacity. */
        REJECTED_FULL,
        /** Rejected because the payload, command, stack entry, or split entity cap was invalid. */
        REJECTED_INVALID,
        /** Rejected because the server, dimension, or chunk was unloaded and queueing was disabled. */
        REJECTED_UNLOADED,
        /** Failed to spawn (for example unbound handles, resolve failure, refused spawn, or mid-spawn cancel). */
        FAILED_SPAWN;

        /** Returns {@code true} when every requested item was either spawned or queued for retry. */
        public boolean isAccepted() {
            return this == SPAWNED || this == QUEUED;
        }
    }

    /**
     * Immutable outcome summary for the most recent {@link #handleDropItems} invocation.
     *
     * <p>Callers must check {@link #kind()} (or {@link #safeToRetryWholeCommand()}) when
     * {@link #handleDropItems} returns {@code false} so a {@link Kind#PARTIAL_CANCELLED}
     * result (where at least one stack already spawned before {@link #clearPendingDrops()}
     * discarded the remainder) is never confused with a zero-spawn {@link Kind#REJECTED}
     * result and retried in full.
     */
    public static final class DropOutcome {
        /** Classification of a {@link #handleDropItems} outcome. */
        public enum Kind {
            /** No drop command has been processed yet. */
            NONE,
            /** Every item in the command spawned immediately (or the command was empty). */
            SPAWNED_ALL,
            /** Command was queued for deferred spawn (server null or dimension unloaded). */
            QUEUED,
            /** At least one entity spawned and the unspawned remainder was queued for retry. */
            PARTIAL_QUEUED,
            /**
             * At least one entity spawned, then {@link #clearPendingDrops()} cleared the queue
             * before the unspawned remainder could be saved. Do not retry the full command.
             */
            PARTIAL_CANCELLED,
            /** A {@link VirtualMachineError} aborted spawning; do not retry the full command. */
            PARTIAL_ERROR,
            /** Command was rejected before spawning any entity. */
            REJECTED
        }

        /** Initial outcome before any {@link #handleDropItems} call. */
        public static final DropOutcome NONE = new DropOutcome(Kind.NONE, null, 0L, 0L, 0, 0, false);
        /** Outcome for an empty (zero-entry) drop command. */
        public static final DropOutcome EMPTY =
                new DropOutcome(Kind.SPAWNED_ALL, DropEnqueueResult.SPAWNED, 0L, 0L, 0, 0, false);
        /** Outcome for a rejected drop with zero known unspawned items (for example invalid payload). */
        public static final DropOutcome REJECTED =
                new DropOutcome(Kind.REJECTED, DropEnqueueResult.REJECTED_INVALID, 0L, 0L, 0, 0, false);

        private final Kind kind;
        private final DropEnqueueResult enqueueResult;
        private final long spawnedItems;
        private final long unspawnedItems;
        private final int spawnedEntities;
        private final int unspawnedEntities;
        private final boolean remainderQueued;

        private DropOutcome(
                Kind kind,
                DropEnqueueResult enqueueResult,
                long spawnedItems,
                long unspawnedItems,
                int spawnedEntities,
                int unspawnedEntities,
                boolean remainderQueued) {
            this.kind = kind;
            this.enqueueResult = enqueueResult;
            this.spawnedItems = spawnedItems;
            this.unspawnedItems = unspawnedItems;
            this.spawnedEntities = spawnedEntities;
            this.unspawnedEntities = unspawnedEntities;
            this.remainderQueued = remainderQueued;
        }

        static DropOutcome spawnedAll(long spawnedItems, int spawnedEntities) {
            return new DropOutcome(
                    Kind.SPAWNED_ALL, DropEnqueueResult.SPAWNED, spawnedItems, 0L, spawnedEntities, 0, false);
        }

        static DropOutcome queued(long items) {
            return new DropOutcome(Kind.QUEUED, DropEnqueueResult.QUEUED, 0L, items, 0, 0, true);
        }

        static DropOutcome rejected(long items, DropEnqueueResult reason) {
            DropEnqueueResult effective = reason != null ? reason : DropEnqueueResult.FAILED_SPAWN;
            if (items == 0L && effective == DropEnqueueResult.REJECTED_INVALID) {
                return REJECTED;
            }
            return new DropOutcome(Kind.REJECTED, effective, 0L, items, 0, 0, false);
        }

        static DropOutcome partialQueued(
                long spawnedItems, long unspawnedItems, int spawnedEntities, int unspawnedEntities) {
            return new DropOutcome(
                    Kind.PARTIAL_QUEUED,
                    DropEnqueueResult.QUEUED,
                    spawnedItems,
                    unspawnedItems,
                    spawnedEntities,
                    unspawnedEntities,
                    true);
        }

        static DropOutcome partialCancelled(
                long spawnedItems, long unspawnedItems, int spawnedEntities, int unspawnedEntities) {
            return new DropOutcome(
                    Kind.PARTIAL_CANCELLED,
                    DropEnqueueResult.FAILED_SPAWN,
                    spawnedItems,
                    unspawnedItems,
                    spawnedEntities,
                    unspawnedEntities,
                    false);
        }

        static DropOutcome partialError(
                long spawnedItems,
                long unspawnedItems,
                int spawnedEntities,
                int unspawnedEntities,
                boolean remainderQueued) {
            return new DropOutcome(
                    Kind.PARTIAL_ERROR,
                    remainderQueued ? DropEnqueueResult.QUEUED : DropEnqueueResult.FAILED_SPAWN,
                    spawnedItems,
                    unspawnedItems,
                    spawnedEntities,
                    unspawnedEntities,
                    remainderQueued);
        }

        /** Returns the outcome classification (never {@code null}). */
        public Kind kind() {
            return kind;
        }

        /**
         * Returns the corresponding {@link DropEnqueueResult}, or {@code null} when
         * {@link #kind()} is {@link Kind#NONE}.
         */
        public DropEnqueueResult enqueueResult() {
            return enqueueResult;
        }

        /** Returns the confirmed number of items spawned into the world. */
        public long spawnedItems() {
            return spawnedItems;
        }

        /** Returns the number of items that were not spawned immediately. */
        public long unspawnedItems() {
            return unspawnedItems;
        }

        /** Returns the confirmed number of item entities spawned into the world. */
        public int spawnedEntities() {
            return spawnedEntities;
        }

        /** Returns the number of planned item entities that were not spawned immediately. */
        public int unspawnedEntities() {
            return unspawnedEntities;
        }

        /** Returns {@code true} when any unspawned remainder was stored in the pending drop queue. */
        public boolean remainderQueued() {
            return remainderQueued;
        }

        /** Returns {@code true} when at least one item spawned without completing the entire command. */
        public boolean isPartial() {
            return kind == Kind.PARTIAL_QUEUED
                    || kind == Kind.PARTIAL_CANCELLED
                    || (kind == Kind.PARTIAL_ERROR && spawnedItems > 0L);
        }

        /** Returns {@code true} when partial progress was cancelled by {@link #clearPendingDrops()}. */
        public boolean isPartialCancelled() {
            return kind == Kind.PARTIAL_CANCELLED;
        }

        /** Returns {@code true} only when zero items spawned and retrying the whole command is safe. */
        public boolean safeToRetryWholeCommand() {
            return kind == Kind.REJECTED && spawnedItems == 0L;
        }

        @Override
        public String toString() {
            return "DropOutcome{kind=" + kind
                    + ", enqueueResult=" + enqueueResult
                    + ", spawnedItems=" + spawnedItems
                    + ", unspawnedItems=" + unspawnedItems
                    + ", spawnedEntities=" + spawnedEntities
                    + ", unspawnedEntities=" + unspawnedEntities
                    + ", remainderQueued=" + remainderQueued + '}';
        }
    }

    /** Decoded {@link HostAbi#CMD_TELEPORT} (opcode 4) command. */
    public static final class TeleportCommand {
        /** Target X world coordinate (finite). */
        public final double x;
        /** Target Y world coordinate (finite). */
        public final double y;
        /** Target Z world coordinate (finite). */
        public final double z;
        /** Target dimension id ({@code 0} overworld, {@code -1} nether, {@code 1} end, or custom hash). */
        public final int dim;
        /** Target yaw in degrees (finite). */
        public final float yaw;
        /** Target pitch in degrees (finite, clamped to {@code [-90, 90]} on dispatch). */
        public final float pitch;
        /** Target unsigned 32-bit player entity id ({@code 0} selects the first online player). */
        public final int playerId;
        /** Unsigned 16-bit command header flags. */
        public final int flags;

        /** Creates one decoded {@code TeleportCommand}. */
        public TeleportCommand(
                double x, double y, double z, int dim, float yaw, float pitch, int playerId, int flags) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.dim = dim;
            this.yaw = yaw;
            this.pitch = pitch;
            this.playerId = playerId;
            this.flags = flags & 0xFFFF;
        }
    }

    /** Decoded {@link HostAbi#CMD_SYNTH_MOUSE} (opcode 36) command. */
    public static final class SynthMouseCommand {
        /** Finite X coordinate (logical GUI px when bit 0 is clear, framebuffer px when set). */
        public final float x;
        /** Finite Y coordinate (top-down origin). */
        public final float y;
        /** Mouse button code ({@code 0}=left, {@code 1}=right, {@code 2}=middle). */
        public final int button;
        /** Action code ({@code 0}=up, {@code 1}=down, {@code 2}=move). */
        public final int action;
        /** Raw 32-bit flags ({@link HostAbi#SYNTH_MOUSE_FLAG_FRAMEBUFFER} = bit 0). */
        public final int flags;

        /** Creates one decoded {@code SynthMouseCommand}. */
        public SynthMouseCommand(float x, float y, int button, int action, int flags) {
            this.x = x;
            this.y = y;
            this.button = button;
            this.action = action;
            this.flags = flags;
        }

        /** Returns {@code true} when coordinates are expressed in physical framebuffer pixels. */
        public boolean isFramebufferCoords() {
            return (flags & HostAbi.SYNTH_MOUSE_FLAG_FRAMEBUFFER) != 0;
        }
    }

    /**
     * Resolves a wire {@code def_id} from {@link HostAbi#CMD_ENTITY_SPAWN} into a host
     * {@code EntityType} instance, returning {@code null} when unknown.
     */
    public interface EntityTypeResolver {
        /** Resolves unsigned 32-bit {@code defId} to a host {@code EntityType}, or {@code null}. */
        Object resolveEntityType(int defId);
    }

    /** Decoded 16-byte {@code WorldWrite.chunk_force} request ({@code dim:i32, cx:i32, cz:i32, force:u8, pad:[u8;3]}). */
    public static final class ChunkForceCommand {
        /** Target dimension id ({@code 0} overworld, {@code -1} nether, {@code 1} end, or custom hash). */
        public final int dim;
        /** Chunk X coordinate ({@code blockX >> 4}). */
        public final int cx;
        /** Chunk Z coordinate ({@code blockZ >> 4}). */
        public final int cz;
        /** {@code true} to force-load the chunk; {@code false} to release it. */
        public final boolean force;

        /** Creates one immutable {@code ChunkForceCommand}. */
        public ChunkForceCommand(int dim, int cx, int cz, boolean force) {
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
            this.force = force;
        }

        /** Factory returning one immutable {@code ChunkForceCommand}. */
        public static ChunkForceCommand of(int dim, int cx, int cz, boolean force) {
            return new ChunkForceCommand(dim, cx, cz, force);
        }

        /**
         * Decodes an exact 16-byte little-endian {@code WorldWrite.chunk_force} payload, returning
         * {@code null} on invalid bounds or length. Trailing padding bytes {@code 13..15} are ignored.
         */
        public static ChunkForceCommand decode(byte[] payload, int offset, int length) {
            if (!isValidSlice(payload, offset, length) || length != CHUNK_FORCE_WIRE_BYTES) {
                return null;
            }
            int dim = Xxh64.le32(payload, offset);
            int cx = Xxh64.le32(payload, offset + 4);
            int cz = Xxh64.le32(payload, offset + 8);
            boolean force = payload[offset + 12] != 0;
            return new ChunkForceCommand(dim, cx, cz, force);
        }

        /** Decodes an exact 16-byte little-endian {@code WorldWrite.chunk_force} payload. */
        public static ChunkForceCommand decode(byte[] payload) {
            return payload == null ? null : decode(payload, 0, payload.length);
        }

        /**
         * Decodes an exact 16-byte little-endian {@code WorldWrite.chunk_force} payload from
         * {@code buffer} without mutating its position, limit, or byte order.
         */
        public static ChunkForceCommand decode(ByteBuffer buffer) {
            if (buffer == null || buffer.remaining() != CHUNK_FORCE_WIRE_BYTES) {
                return null;
            }
            ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int base = dup.position();
            return new ChunkForceCommand(
                    dup.getInt(base),
                    dup.getInt(base + 4),
                    dup.getInt(base + 8),
                    dup.get(base + 12) != 0);
        }

        /** Encodes a 16-byte little-endian {@code WorldWrite.chunk_force} payload. */
        public static byte[] encode(int dim, int cx, int cz, boolean force) {
            byte[] out = new byte[CHUNK_FORCE_WIRE_BYTES];
            Xxh64.putLe32(out, 0, dim);
            Xxh64.putLe32(out, 4, cx);
            Xxh64.putLe32(out, 8, cz);
            out[12] = (byte) (force ? 1 : 0);
            return out;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ChunkForceCommand)) {
                return false;
            }
            ChunkForceCommand other = (ChunkForceCommand) obj;
            return dim == other.dim && cx == other.cx && cz == other.cz && force == other.force;
        }

        @Override
        public int hashCode() {
            int h = dim;
            h = 31 * h + cx;
            h = 31 * h + cz;
            h = 31 * h + (force ? 1 : 0);
            return h;
        }

        @Override
        public String toString() {
            return "ChunkForceCommand{dim=" + dim + ", cx=" + cx + ", cz=" + cz + ", force=" + force + "}";
        }
    }

    private static final class ChunkForceKey {
        final int dim;
        final int cx;
        final int cz;

        ChunkForceKey(int dim, int cx, int cz) {
            this.dim = dim;
            this.cx = cx;
            this.cz = cz;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ChunkForceKey)) {
                return false;
            }
            ChunkForceKey other = (ChunkForceKey) obj;
            return dim == other.dim && cx == other.cx && cz == other.cz;
        }

        @Override
        public int hashCode() {
            int h = dim;
            h = 31 * h + cx;
            h = 31 * h + cz;
            return h;
        }
    }

    private static final class InFlightChunkForce {
        boolean flushRequested;
        long flushRequestedEpoch;
    }

    private enum ChunkForceOutcome {
        APPLIED,
        UNCHANGED,
        UNLOADED,
        EXCEPTION
    }

    /**
     * Decoded 40-byte {@link HostAbi#CMD_ENTITY_SPAWN} (opcode 16) command
     * ({@code def_id:u32, dim:i32, x:f64, y:f64, z:f64, entity_id:u64}).
     */
    public static final class EntitySpawnCommand {
        /** Unsigned 32-bit entity definition identifier. */
        public final int defId;
        /** Target dimension id ({@code 0} overworld, {@code -1} nether, {@code 1} end, or custom hash). */
        public final int dim;
        /** Finite X coordinate within {@code [-MAX_ENTITY_HORIZONTAL_COORD, MAX_ENTITY_HORIZONTAL_COORD]}. */
        public final double x;
        /** Finite Y coordinate within {@code [-MAX_ENTITY_VERTICAL_COORD, MAX_ENTITY_VERTICAL_COORD]}. */
        public final double y;
        /** Finite Z coordinate within {@code [-MAX_ENTITY_HORIZONTAL_COORD, MAX_ENTITY_HORIZONTAL_COORD]}. */
        public final double z;
        /** Raw 64-bit runtime generational {@code EntityId} bits (or {@code 0}). */
        public final long entityId;
        /** Initial yaw in degrees ({@code 0} on the 40-byte wire payload). */
        public final float yaw;
        /** Initial pitch in degrees ({@code 0} on the 40-byte wire payload). */
        public final float pitch;

        /** Creates one immutable {@code EntitySpawnCommand} with zero initial yaw and pitch. */
        public EntitySpawnCommand(int defId, int dim, double x, double y, double z, long entityId) {
            this(defId, dim, x, y, z, entityId, 0.0f, 0.0f);
        }

        /** Creates one immutable {@code EntitySpawnCommand} with explicit initial yaw and pitch. */
        public EntitySpawnCommand(
                int defId, int dim, double x, double y, double z, long entityId, float yaw, float pitch) {
            this.defId = defId;
            this.dim = dim;
            this.x = x;
            this.y = y;
            this.z = z;
            this.entityId = entityId;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        /** Decodes and validates an exact 40-byte little-endian {@link HostAbi#CMD_ENTITY_SPAWN} payload. */
        public static EntitySpawnCommand decode(byte[] payload) {
            return payload == null ? null : decode(payload, 0, payload.length);
        }

        /** Decodes and validates an exact 40-byte little-endian {@link HostAbi#CMD_ENTITY_SPAWN} payload. */
        public static EntitySpawnCommand decode(byte[] payload, int offset, int length) {
            if (!isValidSlice(payload, offset, length) || length != CMD_ENTITY_SPAWN_BYTES) {
                return null;
            }
            int defId = Xxh64.le32(payload, offset);
            int dim = Xxh64.le32(payload, offset + 4);
            double x = Double.longBitsToDouble(Xxh64.le64(payload, offset + 8));
            double y = Double.longBitsToDouble(Xxh64.le64(payload, offset + 16));
            double z = Double.longBitsToDouble(Xxh64.le64(payload, offset + 24));
            long entityId = Xxh64.le64(payload, offset + 32);
            if (!isValidEntityCoords(x, y, z)) {
                return null;
            }
            return new EntitySpawnCommand(defId, dim, x, y, z, entityId);
        }

        /**
         * Decodes and validates an exact 40-byte little-endian {@link HostAbi#CMD_ENTITY_SPAWN}
         * payload from {@code buffer} without mutating its position, limit, or byte order.
         */
        public static EntitySpawnCommand decode(ByteBuffer buffer) {
            if (buffer == null || buffer.remaining() != CMD_ENTITY_SPAWN_BYTES) {
                return null;
            }
            ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int base = dup.position();
            int defId = dup.getInt(base);
            int dim = dup.getInt(base + 4);
            double x = Double.longBitsToDouble(dup.getLong(base + 8));
            double y = Double.longBitsToDouble(dup.getLong(base + 16));
            double z = Double.longBitsToDouble(dup.getLong(base + 24));
            long entityId = dup.getLong(base + 32);
            if (!isValidEntityCoords(x, y, z)) {
                return null;
            }
            return new EntitySpawnCommand(defId, dim, x, y, z, entityId);
        }

        /** Encodes an exact 40-byte little-endian {@link HostAbi#CMD_ENTITY_SPAWN} payload. */
        public static byte[] encode(int defId, int dim, double x, double y, double z, long entityId) {
            byte[] out = new byte[CMD_ENTITY_SPAWN_BYTES];
            Xxh64.putLe32(out, 0, defId);
            Xxh64.putLe32(out, 4, dim);
            putLe64(out, 8, Double.doubleToRawLongBits(x));
            putLe64(out, 16, Double.doubleToRawLongBits(y));
            putLe64(out, 24, Double.doubleToRawLongBits(z));
            putLe64(out, 32, entityId);
            return out;
        }
    }

    /** Decoded 8-byte {@link HostAbi#CMD_ENTITY_DESPAWN} (opcode 17) command ({@code entity_id:u64}). */
    public static final class EntityDespawnCommand {
        /** Raw 64-bit entity identifier (generational {@code EntityId} or zero-extended positive Minecraft id). */
        public final long entityId;

        /** Creates one immutable {@code EntityDespawnCommand}. */
        public EntityDespawnCommand(long entityId) {
            this.entityId = entityId;
        }

        /** Factory returning one immutable {@code EntityDespawnCommand}. */
        public static EntityDespawnCommand of(long entityId) {
            return new EntityDespawnCommand(entityId);
        }

        /** Returns the low 32-bit slot index or Minecraft entity id. */
        public int entityIndex() {
            return (int) entityId;
        }

        /** Returns the high 32-bit generation counter ({@code 0} for a raw zero-extended Minecraft id). */
        public int entityGen() {
            return (int) (entityId >>> 32);
        }

        /** Decodes an exact 8-byte little-endian {@link HostAbi#CMD_ENTITY_DESPAWN} payload. */
        public static EntityDespawnCommand decode(byte[] payload) {
            return payload == null ? null : decode(payload, 0, payload.length);
        }

        /** Decodes an exact 8-byte little-endian {@link HostAbi#CMD_ENTITY_DESPAWN} payload. */
        public static EntityDespawnCommand decode(byte[] payload, int offset, int length) {
            if (!isValidSlice(payload, offset, length) || length != CMD_ENTITY_DESPAWN_BYTES) {
                return null;
            }
            return new EntityDespawnCommand(Xxh64.le64(payload, offset));
        }

        /**
         * Decodes an exact 8-byte little-endian {@link HostAbi#CMD_ENTITY_DESPAWN} payload from
         * {@code buffer} without mutating its position, limit, or byte order.
         */
        public static EntityDespawnCommand decode(ByteBuffer buffer) {
            if (buffer == null || buffer.remaining() != CMD_ENTITY_DESPAWN_BYTES) {
                return null;
            }
            ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            return new EntityDespawnCommand(dup.getLong(dup.position()));
        }

        /** Encodes an exact 8-byte little-endian {@link HostAbi#CMD_ENTITY_DESPAWN} payload. */
        public static byte[] encode(long entityId) {
            byte[] out = new byte[CMD_ENTITY_DESPAWN_BYTES];
            putLe64(out, 0, entityId);
            return out;
        }
    }

    /**
     * Decoded {@link HostAbi#CMD_ENTITY_SYNC} (opcode 18) record
     * ({@code mc_id:i32, mask:u16} followed by dirty fields in ascending bit order:
     * {@link #ENTITY_SYNC_DIRTY_POS} {@code (x:f64, y:f64, z:f64)},
     * {@link #ENTITY_SYNC_DIRTY_VEL} {@code (vx:f32, vy:f32, vz:f32)},
     * {@link #ENTITY_SYNC_DIRTY_ROT} {@code (yaw:f32, pitch:f32)}).
     */
    public static final class EntitySyncCommand {
        /** Target Minecraft entity id ({@code mc_id:i32}). */
        public final int entityId;
        /** Unsigned 16-bit dirty-field bitmask. */
        public final int dirtyMask;
        /** World X coordinate (valid when {@link #hasPosition()}). */
        public final double x;
        /** World Y coordinate (valid when {@link #hasPosition()}). */
        public final double y;
        /** World Z coordinate (valid when {@link #hasPosition()}). */
        public final double z;
        /** Velocity X component in blocks per tick (valid when {@link #hasVelocity()}). */
        public final float vx;
        /** Velocity Y component in blocks per tick (valid when {@link #hasVelocity()}). */
        public final float vy;
        /** Velocity Z component in blocks per tick (valid when {@link #hasVelocity()}). */
        public final float vz;
        /** Facing yaw in degrees (valid when {@link #hasRotation()}). */
        public final float yaw;
        /** Facing pitch in degrees (valid when {@link #hasRotation()}). */
        public final float pitch;

        /** Creates one immutable {@code EntitySyncCommand}. */
        public EntitySyncCommand(
                int entityId,
                int dirtyMask,
                double x,
                double y,
                double z,
                float vx,
                float vy,
                float vz,
                float yaw,
                float pitch) {
            this.entityId = entityId;
            this.dirtyMask = dirtyMask & 0xFFFF;
            this.x = x;
            this.y = y;
            this.z = z;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            this.yaw = yaw;
            this.pitch = pitch;
        }

        /** Returns {@code true} when {@link #ENTITY_SYNC_DIRTY_POS} is set. */
        public boolean hasPosition() {
            return (dirtyMask & ENTITY_SYNC_DIRTY_POS) != 0;
        }

        /** Returns {@code true} when {@link #ENTITY_SYNC_DIRTY_VEL} is set. */
        public boolean hasVelocity() {
            return (dirtyMask & ENTITY_SYNC_DIRTY_VEL) != 0;
        }

        /** Returns {@code true} when {@link #ENTITY_SYNC_DIRTY_ROT} is set. */
        public boolean hasRotation() {
            return (dirtyMask & ENTITY_SYNC_DIRTY_ROT) != 0;
        }

        /** Decodes and validates one exact-length {@link HostAbi#CMD_ENTITY_SYNC} record. */
        public static EntitySyncCommand decode(byte[] payload) {
            return payload == null ? null : decode(payload, 0, payload.length);
        }

        /** Decodes and validates one exact-length {@link HostAbi#CMD_ENTITY_SYNC} record. */
        public static EntitySyncCommand decode(byte[] payload, int offset, int length) {
            if (!isValidSlice(payload, offset, length) || length < CMD_ENTITY_SYNC_MIN_BYTES) {
                return null;
            }
            int entityId = Xxh64.le32(payload, offset);
            int mask = getLe16u(payload, offset + 4);
            int expected = expectedEntitySyncBytes(mask);
            if (expected < 0 || length != expected) {
                return null;
            }
            int cursor = offset + CMD_ENTITY_SYNC_MIN_BYTES;
            double x = 0.0;
            double y = 0.0;
            double z = 0.0;
            if ((mask & ENTITY_SYNC_DIRTY_POS) != 0) {
                x = Double.longBitsToDouble(Xxh64.le64(payload, cursor));
                y = Double.longBitsToDouble(Xxh64.le64(payload, cursor + 8));
                z = Double.longBitsToDouble(Xxh64.le64(payload, cursor + 16));
                if (!isValidEntityCoords(x, y, z)) {
                    return null;
                }
                cursor += ENTITY_SYNC_POS_BYTES;
            }
            float vx = 0.0f;
            float vy = 0.0f;
            float vz = 0.0f;
            if ((mask & ENTITY_SYNC_DIRTY_VEL) != 0) {
                vx = Float.intBitsToFloat(Xxh64.le32(payload, cursor));
                vy = Float.intBitsToFloat(Xxh64.le32(payload, cursor + 4));
                vz = Float.intBitsToFloat(Xxh64.le32(payload, cursor + 8));
                if (!isValidEntityVelocity(vx, vy, vz)) {
                    return null;
                }
                cursor += ENTITY_SYNC_VEL_BYTES;
            }
            float yaw = 0.0f;
            float pitch = 0.0f;
            if ((mask & ENTITY_SYNC_DIRTY_ROT) != 0) {
                yaw = Float.intBitsToFloat(Xxh64.le32(payload, cursor));
                pitch = Float.intBitsToFloat(Xxh64.le32(payload, cursor + 4));
                if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                    return null;
                }
            }
            return new EntitySyncCommand(entityId, mask, x, y, z, vx, vy, vz, yaw, pitch);
        }

        /**
         * Decodes and validates one exact-length {@link HostAbi#CMD_ENTITY_SYNC} record from
         * {@code buffer} without mutating its position, limit, or byte order.
         */
        public static EntitySyncCommand decode(ByteBuffer buffer) {
            if (buffer == null || buffer.remaining() < CMD_ENTITY_SYNC_MIN_BYTES) {
                return null;
            }
            ByteBuffer dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN);
            int base = dup.position();
            int remaining = dup.remaining();
            int entityId = dup.getInt(base);
            int mask = dup.getShort(base + 4) & 0xFFFF;
            int expected = expectedEntitySyncBytes(mask);
            if (expected < 0 || remaining != expected) {
                return null;
            }
            int cursor = base + CMD_ENTITY_SYNC_MIN_BYTES;
            double x = 0.0;
            double y = 0.0;
            double z = 0.0;
            if ((mask & ENTITY_SYNC_DIRTY_POS) != 0) {
                x = Double.longBitsToDouble(dup.getLong(cursor));
                y = Double.longBitsToDouble(dup.getLong(cursor + 8));
                z = Double.longBitsToDouble(dup.getLong(cursor + 16));
                if (!isValidEntityCoords(x, y, z)) {
                    return null;
                }
                cursor += ENTITY_SYNC_POS_BYTES;
            }
            float vx = 0.0f;
            float vy = 0.0f;
            float vz = 0.0f;
            if ((mask & ENTITY_SYNC_DIRTY_VEL) != 0) {
                vx = Float.intBitsToFloat(dup.getInt(cursor));
                vy = Float.intBitsToFloat(dup.getInt(cursor + 4));
                vz = Float.intBitsToFloat(dup.getInt(cursor + 8));
                if (!isValidEntityVelocity(vx, vy, vz)) {
                    return null;
                }
                cursor += ENTITY_SYNC_VEL_BYTES;
            }
            float yaw = 0.0f;
            float pitch = 0.0f;
            if ((mask & ENTITY_SYNC_DIRTY_ROT) != 0) {
                yaw = Float.intBitsToFloat(dup.getInt(cursor));
                pitch = Float.intBitsToFloat(dup.getInt(cursor + 4));
                if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                    return null;
                }
            }
            return new EntitySyncCommand(entityId, mask, x, y, z, vx, vy, vz, yaw, pitch);
        }

        /** Encodes a little-endian {@link HostAbi#CMD_ENTITY_SYNC} record containing only flagged fields. */
        public static byte[] encode(
                int entityId,
                int dirtyMask,
                double x,
                double y,
                double z,
                float vx,
                float vy,
                float vz,
                float yaw,
                float pitch) {
            int mask = dirtyMask & 0xFFFF;
            int total = expectedEntitySyncBytes(mask);
            if (total < 0) {
                throw new IllegalArgumentException("Unsupported entity sync dirtyMask: 0x" + Integer.toHexString(mask));
            }
            byte[] out = new byte[total];
            Xxh64.putLe32(out, 0, entityId);
            putLe16(out, 4, mask);
            int cursor = CMD_ENTITY_SYNC_MIN_BYTES;
            if ((mask & ENTITY_SYNC_DIRTY_POS) != 0) {
                putLe64(out, cursor, Double.doubleToRawLongBits(x));
                putLe64(out, cursor + 8, Double.doubleToRawLongBits(y));
                putLe64(out, cursor + 16, Double.doubleToRawLongBits(z));
                cursor += ENTITY_SYNC_POS_BYTES;
            }
            if ((mask & ENTITY_SYNC_DIRTY_VEL) != 0) {
                Xxh64.putLe32(out, cursor, Float.floatToRawIntBits(vx));
                Xxh64.putLe32(out, cursor + 4, Float.floatToRawIntBits(vy));
                Xxh64.putLe32(out, cursor + 8, Float.floatToRawIntBits(vz));
                cursor += ENTITY_SYNC_VEL_BYTES;
            }
            if ((mask & ENTITY_SYNC_DIRTY_ROT) != 0) {
                Xxh64.putLe32(out, cursor, Float.floatToRawIntBits(yaw));
                Xxh64.putLe32(out, cursor + 4, Float.floatToRawIntBits(pitch));
            }
            return out;
        }
    }

    /**
     * Creates a {@code HostWorldActions} backed by a default {@link ReflectiveItemStackResolver}
     * (without a {@link ComponentInternBridge}, so non-zero {@code metaId} fails closed).
     */
    public HostWorldActions(int mcVersion, SymbolTable symbols, ClassLoader classLoader, HostDiagRing diag) {
        this(mcVersion, symbols, classLoader,
                new ReflectiveItemStackResolver(mcVersion, symbols, classLoader, null, null, null, diag),
                diag);
    }

    /**
     * Creates a {@code HostWorldActions} using an explicit {@link ItemStackResolver}.
     *
     * @param mcVersion    {@link HostAbi#MC_1_7_10}, {@link HostAbi#MC_1_21_1}, or {@link HostAbi#MC_26_1_2}.
     * @param symbols      loaded {@link SymbolTable} for {@code mcVersion}.
     * @param classLoader  optional game class loader (inferred from server/client instances when {@code null}).
     * @param itemResolver stack resolver; when {@code null}, a fail-closed reflective default is created.
     * @param diag         optional diagnostics ring (a fresh ring is created when {@code null}).
     */
    public HostWorldActions(
            int mcVersion,
            SymbolTable symbols,
            ClassLoader classLoader,
            ItemStackResolver itemResolver,
            HostDiagRing diag) {
        validateMcVersion(mcVersion);
        this.mcVersion = mcVersion;
        this.symbols = Objects.requireNonNull(symbols, "symbols");
        this.explicitLoader = classLoader;
        this.diag = diag != null ? diag : new HostDiagRing();
        this.itemResolver = itemResolver != null
                ? itemResolver
                : new ReflectiveItemStackResolver(mcVersion, symbols, classLoader, null, null, null, this.diag);
    }

    /** Returns the target Minecraft version code configured for this instance. */
    public int mcVersion() {
        return mcVersion;
    }

    /** Returns the diagnostics ring recording warnings and invocation errors. */
    public HostDiagRing diagnostics() {
        return diag;
    }

    /** Returns the {@link ItemStackResolver} used by {@link HostAbi#CMD_DROP_ITEMS}. */
    public ItemStackResolver itemResolver() {
        return itemResolver;
    }

    /** Returns the number of queued (including in-flight flush) drop commands awaiting spawn. */
    public int pendingDropCount() {
        synchronized (pendingLock) {
            return pendingDrops.size() + inFlightPendingDrops;
        }
    }

    /** Returns the fixed maximum number of drop commands the pending queue can hold. */
    public int pendingDropCapacity() {
        return MAX_PENDING_DROPS;
    }

    /**
     * Returns the number of free slots currently available in the pending drop queue, accounting
     * for both queued commands and reserved in-flight flush or split-spawn slots.
     */
    public int pendingDropRemaining() {
        synchronized (pendingLock) {
            return Math.max(0, MAX_PENDING_DROPS - (pendingDrops.size() + inFlightPendingDrops));
        }
    }

    /** Removes all queued pending drop commands and prevents in-flight retries from requeuing them. */
    public void clearPendingDrops() {
        synchronized (pendingLock) {
            pendingDrops.clear();
            pendingClearEpoch++;
        }
    }

    /** Returns the number of queued (including in-flight flush) distinct chunk force requests. */
    public int pendingChunkForceCount() {
        synchronized (chunkForceLock) {
            return distinctChunkForceCountLocked();
        }
    }

    private int distinctChunkForceCountLocked() {
        int pendingSize = pendingChunkForces.size();
        int inFlightSize = inFlightChunkForces.size();
        if (inFlightSize == 0) {
            return pendingSize;
        }
        if (pendingSize == 0) {
            return inFlightSize;
        }
        if (pendingSize <= inFlightSize) {
            int count = inFlightSize;
            for (ChunkForceKey key : pendingChunkForces.keySet()) {
                if (!inFlightChunkForces.containsKey(key)) {
                    count++;
                }
            }
            return count;
        }
        int count = pendingSize;
        for (ChunkForceKey key : inFlightChunkForces.keySet()) {
            if (!pendingChunkForces.containsKey(key)) {
                count++;
            }
        }
        return count;
    }

    /** Removes all queued chunk force requests and prevents in-flight flushes from requeuing them. */
    public void clearPendingChunkForces() {
        synchronized (chunkForceLock) {
            pendingChunkForces.clear();
            pendingChunkForceClearEpoch++;
        }
    }

    /** Returns the total number of distinct chunk force requests rejected because the queue was full. */
    public long pendingChunkForceOverflowCount() {
        return pendingChunkForceOverflowCount.get();
    }

    /**
     * Clears pending drop commands, pending chunk force requests, and tracked generational entity
     * id mappings when a world unloads so state from the departing world is never applied to a
     * later world or requeued by an in-flight flush.
     */
    public void onWorldUnload() {
        clearPendingDrops();
        clearPendingChunkForces();
        clearTrackedEntityIds();
    }

    /** Returns the total number of drop commands rejected because the pending queue was full. */
    public long pendingOverflowCount() {
        return pendingOverflowCount.get();
    }

    /**
     * Returns the total number of drop commands rejected because the pending queue was full
     * (alias for {@link #pendingOverflowCount()} backed by the same counter).
     */
    public long droppedOverflowCount() {
        return pendingOverflowCount.get();
    }

    /** Returns the total number of queued drop commands that failed permanently during flush. */
    public long failedFlushCount() {
        return failedFlushCount.get();
    }

    /**
     * Returns the total number of partially spawned drop commands whose unspawned remainder was
     * discarded because {@link #clearPendingDrops()} ran mid-spawn.
     */
    public long partialCancelledCount() {
        return partialCancelledCount.get();
    }

    /** Returns the immutable outcome summary of the most recent {@link #handleDropItems} call. */
    public DropOutcome lastDropOutcome() {
        return lastDropOutcome;
    }

    /** Returns the total number of item entities spawned across all drop commands. */
    public long spawnedEntityCount() {
        return spawnedEntityCount.get();
    }

    /** Returns the total number of invocation/reflection errors recorded. */
    public long errorCount() {
        return errorCount.get();
    }

    /** Sets an optional GLFW window handle override (pass {@code 0L} to read from {@code Window}). */
    public void setWindowHandleOverride(long handle) {
        this.windowHandleOverride = handle;
    }

    /**
     * Sets the millisecond clock used for 1.7.10 {@code GuiScreen.mouseClickMove} elapsed time
     * and for throttling {@code HWA_DROP_QUEUE_FULL} overflow warnings.
     */
    public void setClockMillis(LongSupplier clockMillis) {
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
    }

    /**
     * Returns {@code true} while this instance is invoking a host mouse callback for
     * {@link HostAbi#CMD_SYNTH_MOUSE}. Input hooks should skip emitting {@code EV_MOUSE} while true.
     */
    public boolean isDispatchingSyntheticMouse() {
        return dispatchingSyntheticMouse;
    }

    /**
     * Returns {@code true} while the calling thread is inside any {@code HostWorldActions}
     * synthetic mouse dispatch.
     */
    public static boolean isCurrentThreadDispatchingSyntheticMouse() {
        return SYNTH_MOUSE_DEPTH.get()[0] > 0;
    }

    /** Returns the most recently dispatched synthetic cursor X coordinate in logical GUI pixels. */
    public float lastGuiMouseX() {
        return lastGuiMouseX;
    }

    /** Returns the most recently dispatched synthetic cursor Y coordinate in logical GUI pixels. */
    public float lastGuiMouseY() {
        return lastGuiMouseY;
    }

    /** Returns the bitmask of currently held synthetic mouse buttons (bits {@code 0..2}). */
    public int synthMouseButtonsMask() {
        return synthMouseButtonsMask;
    }

    // -------------------------------------------------------------------------
    // ResourceKey, velocity, and wire codec helpers
    // -------------------------------------------------------------------------

    /**
     * Folds a 64-bit {@code XXH64} identifier hash into a non-zero 28-bit ID matching Blood's
     * {@code content.canonical_fold_id28}.
     */
    public static int foldId28(long idHash) {
        int raw = (int) ((idHash ^ (idHash >>> 28)) & RESOURCE_ID_MASK);
        return raw == 0 ? 1 : raw;
    }

    /** Packs {@code (kind, id28, metaId)} into a 64-bit {@code resource.ResourceKey} bit pattern. */
    public static long packResourceKey(int kind, int id28, int metaId) {
        return (((long) kind & 0xFL) << RESOURCE_KIND_SHIFT)
                | (((long) id28 & RESOURCE_ID_MASK) << RESOURCE_ID_SHIFT)
                | (metaId & RESOURCE_META_MASK);
    }

    /** Packs an item {@code idHash} and {@code metaId} into {@code resource.ResourceKey} bits. */
    public static long packItemKey(long itemHash, int metaId) {
        if (itemHash == 0L) {
            return 0L;
        }
        return packResourceKey(RESOURCE_KIND_ITEM, foldId28(itemHash), metaId);
    }

    /** Extracts the 4-bit {@code ResourceKind} nibble from packed {@code ResourceKey} bits. */
    public static int unpackResourceKind(long keyBits) {
        return (int) (keyBits >>> RESOURCE_KIND_SHIFT);
    }

    /** Extracts the 28-bit registry identifier from packed {@code ResourceKey} bits. */
    public static int unpackResourceId(long keyBits) {
        return (int) ((keyBits >>> RESOURCE_ID_SHIFT) & RESOURCE_ID_MASK);
    }

    /** Extracts the 32-bit interned {@code metaId} from packed {@code ResourceKey} bits. */
    public static int unpackMetaId(long keyBits) {
        return (int) (keyBits & RESOURCE_META_MASK);
    }

    /**
     * Packs three velocity components (blocks/tick) as signed 10-bit fixed-point lanes (1/256 b/t,
     * clamped to {@code [-2.0, 1.996]}). Returns {@code 0} when all quantized lanes are zero.
     */
    public static int packVelocity(double vx, double vy, double vz) {
        int qx = quantizeVel(vx);
        int qy = quantizeVel(vy);
        int qz = quantizeVel(vz);
        return (qx & VEL_LANE_MASK) | ((qy & VEL_LANE_MASK) << 10) | ((qz & VEL_LANE_MASK) << 20);
    }

    /** Unpacks {@code velPacked} into a 3-element {@code [vx, vy, vz]} array in blocks/tick. */
    public static double[] unpackVelocity(int velPacked) {
        int qx = (velPacked << 22) >> 22;
        int qy = (velPacked << 12) >> 22;
        int qz = (velPacked << 2) >> 22;
        return new double[] { qx / VEL_FIXED_SCALE, qy / VEL_FIXED_SCALE, qz / VEL_FIXED_SCALE };
    }

    private static int quantizeVel(double v) {
        if (!Double.isFinite(v)) {
            return 0;
        }
        long q = Math.round(v * VEL_FIXED_SCALE);
        if (q < VEL_LANE_MIN) {
            return VEL_LANE_MIN;
        }
        if (q > VEL_LANE_MAX) {
            return VEL_LANE_MAX;
        }
        return (int) q;
    }

    /** Encodes a single-stack {@link HostAbi#CMD_DROP_ITEMS} payload (32 bytes). */
    public static byte[] encodeDropItems(
            int dim, int velPacked, int blockX, int blockY, int blockZ, long keyBits, long amount) {
        return encodeDropItems(dim, velPacked, blockX, blockY, blockZ,
                new long[] { keyBits }, new long[] { amount });
    }

    /** Encodes a {@link HostAbi#CMD_DROP_ITEMS} payload ({@code 16 + count * 16} bytes). */
    public static byte[] encodeDropItems(
            int dim, int velPacked, int blockX, int blockY, int blockZ, long[] keyBits, long[] amounts) {
        Objects.requireNonNull(keyBits, "keyBits");
        Objects.requireNonNull(amounts, "amounts");
        if (keyBits.length != amounts.length) {
            throw new IllegalArgumentException("keyBits.length != amounts.length");
        }
        int count = keyBits.length;
        if (count > 0xFFFF) {
            throw new IllegalArgumentException("count exceeds u16: " + count);
        }
        byte[] out = new byte[CMD_DROP_ITEMS_HEADER_BYTES + count * CMD_DROP_ITEMS_ENTRY_BYTES];
        putLe16(out, 0, dim);
        putLe16(out, 2, count);
        Xxh64.putLe32(out, 4, velPacked);
        putLe64(out, 8, WorldEventGate.packBlockPos(blockX, blockY, blockZ));
        for (int i = 0; i < count; i++) {
            int base = CMD_DROP_ITEMS_HEADER_BYTES + i * CMD_DROP_ITEMS_ENTRY_BYTES;
            putLe64(out, base, keyBits[i]);
            putLe64(out, base + 8, amounts[i]);
        }
        return out;
    }

    /**
     * Decodes and strictly validates a {@link HostAbi#CMD_DROP_ITEMS} payload.
     *
     * @return decoded command, or {@code null} when bounds, length, kind, key, or amount is invalid.
     */
    public static DropItemsCommand decodeDropItems(byte[] payload, int offset, int length) {
        if (!isValidSlice(payload, offset, length) || length < CMD_DROP_ITEMS_HEADER_BYTES) {
            return null;
        }
        int dim = (short) getLe16u(payload, offset);
        int count = getLe16u(payload, offset + 2);
        int velPacked = Xxh64.le32(payload, offset + 4);
        long pos64 = Xxh64.le64(payload, offset + 8);
        long required = (long) CMD_DROP_ITEMS_HEADER_BYTES + (long) count * (long) CMD_DROP_ITEMS_ENTRY_BYTES;
        if (length != required) {
            return null;
        }
        DropStack[] stacks = new DropStack[count];
        for (int i = 0; i < count; i++) {
            int base = offset + CMD_DROP_ITEMS_HEADER_BYTES + i * CMD_DROP_ITEMS_ENTRY_BYTES;
            long kb = Xxh64.le64(payload, base);
            long amount = Xxh64.le64(payload, base + 8);
            DropStack decoded = decodeDropStack(kb, amount);
            if (decoded == null) {
                return null;
            }
            stacks[i] = decoded;
        }
        int bx = WorldEventGate.unpackX(pos64);
        int by = WorldEventGate.unpackY(pos64);
        int bz = WorldEventGate.unpackZ(pos64);
        return new DropItemsCommand(dim, velPacked, pos64, bx, by, bz, stacks);
    }

    /** Encodes a 40-byte little-endian {@link HostAbi#CMD_TELEPORT} payload. */
    public static byte[] encodeTeleport(
            double x, double y, double z, int dim, float yaw, float pitch, int playerId) {
        byte[] out = new byte[CMD_TELEPORT_BYTES];
        putLe64(out, 0, Double.doubleToRawLongBits(x));
        putLe64(out, 8, Double.doubleToRawLongBits(y));
        putLe64(out, 16, Double.doubleToRawLongBits(z));
        Xxh64.putLe32(out, 24, dim);
        Xxh64.putLe32(out, 28, Float.floatToRawIntBits(yaw));
        Xxh64.putLe32(out, 32, Float.floatToRawIntBits(pitch));
        Xxh64.putLe32(out, 36, playerId);
        return out;
    }

    /**
     * Decodes and validates a 40-byte {@link HostAbi#CMD_TELEPORT} payload, rejecting non-finite
     * coordinates or angles.
     */
    public static TeleportCommand decodeTeleport(int flags, byte[] payload, int offset, int length) {
        if (!isValidSlice(payload, offset, length) || length != CMD_TELEPORT_BYTES) {
            return null;
        }
        double x = Double.longBitsToDouble(Xxh64.le64(payload, offset));
        double y = Double.longBitsToDouble(Xxh64.le64(payload, offset + 8));
        double z = Double.longBitsToDouble(Xxh64.le64(payload, offset + 16));
        int dim = Xxh64.le32(payload, offset + 24);
        float yaw = Float.intBitsToFloat(Xxh64.le32(payload, offset + 28));
        float pitch = Float.intBitsToFloat(Xxh64.le32(payload, offset + 32));
        int playerId = Xxh64.le32(payload, offset + 36);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return null;
        }
        return new TeleportCommand(x, y, z, dim, yaw, pitch, playerId, flags);
    }

    /** Encodes a 16-byte little-endian {@link HostAbi#CMD_SYNTH_MOUSE} payload. */
    public static byte[] encodeSynthMouse(float x, float y, int button, int action, int flags) {
        byte[] out = new byte[CMD_SYNTH_MOUSE_BYTES];
        Xxh64.putLe32(out, HostAbi.CMD_SYNTH_MOUSE_OFF_X, Float.floatToRawIntBits(x));
        Xxh64.putLe32(out, HostAbi.CMD_SYNTH_MOUSE_OFF_Y, Float.floatToRawIntBits(y));
        out[HostAbi.CMD_SYNTH_MOUSE_OFF_BUTTON] = (byte) (button & 0xFF);
        out[HostAbi.CMD_SYNTH_MOUSE_OFF_ACTION] = (byte) (action & 0xFF);
        putLe16(out, HostAbi.CMD_SYNTH_MOUSE_OFF_PAD, 0);
        Xxh64.putLe32(out, HostAbi.CMD_SYNTH_MOUSE_OFF_FLAGS, flags);
        return out;
    }

    /**
     * Decodes and validates an exact 16-byte {@link HostAbi#CMD_SYNTH_MOUSE} payload, rejecting
     * non-finite coordinates, {@code button} outside {@code 0..2}, and {@code action} outside
     * {@code 0..2}. Reserved padding bytes are ignored on decode to match Blood's codec.
     */
    public static SynthMouseCommand decodeSynthMouse(byte[] payload, int offset, int length) {
        if (!isValidSlice(payload, offset, length) || length != CMD_SYNTH_MOUSE_BYTES) {
            return null;
        }
        float x = Float.intBitsToFloat(Xxh64.le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_X));
        float y = Float.intBitsToFloat(Xxh64.le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_Y));
        int button = payload[offset + HostAbi.CMD_SYNTH_MOUSE_OFF_BUTTON] & 0xFF;
        int action = payload[offset + HostAbi.CMD_SYNTH_MOUSE_OFF_ACTION] & 0xFF;
        int flags = Xxh64.le32(payload, offset + HostAbi.CMD_SYNTH_MOUSE_OFF_FLAGS);
        if (!Float.isFinite(x) || !Float.isFinite(y)) {
            return null;
        }
        if (button < MIN_BUTTON || button > MAX_BUTTON) {
            return null;
        }
        if (action < MIN_ACTION || action > MAX_ACTION) {
            return null;
        }
        return new SynthMouseCommand(x, y, button, action, flags);
    }

    // -------------------------------------------------------------------------
    // Unified dispatch entrypoints
    // -------------------------------------------------------------------------

    /**
     * Dispatches a server-domain command ({@link HostAbi#CMD_DROP_ITEMS} or
     * {@link HostAbi#CMD_TELEPORT}). Returns {@code false} for unknown opcodes or rejected commands.
     */
    public boolean dispatchServerCommand(
            Object server, int opcode, int flags, byte[] payload, int offset, int length) {
        if (opcode == HostAbi.CMD_DROP_ITEMS) {
            return handleDropItems(server, payload, offset, length);
        }
        if (opcode == HostAbi.CMD_TELEPORT) {
            return handleTeleport(server, flags, payload, offset, length);
        }
        return false;
    }

    /**
     * Dispatches a client-domain command ({@link HostAbi#CMD_SYNTH_MOUSE}). Returns {@code false}
     * for unknown opcodes or rejected commands.
     */
    public boolean dispatchClientCommand(
            Object minecraft, int opcode, int flags, byte[] payload, int offset, int length) {
        if (opcode == HostAbi.CMD_SYNTH_MOUSE) {
            return handleSynthMouse(minecraft, payload, offset, length);
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // CMD_DROP_ITEMS (10)
    // -------------------------------------------------------------------------

    /**
     * Decodes and executes (or queues when the server, target dimension, or target chunk is not
     * loaded yet) a {@link HostAbi#CMD_DROP_ITEMS} command.
     */
    public boolean handleDropItems(Object server, byte[] payload, int offset, int length) {
        return spawnWorldItemDetailed(server, payload, offset, length, true).isAccepted();
    }

    /**
     * Convenience wrapper equivalent to {@link #handleDropItems(Object, byte[], int, int)}.
     */
    public boolean spawnWorldItem(Object server, byte[] payload, int offset, int length) {
        return spawnWorldItemDetailed(server, payload, offset, length, true).isAccepted();
    }

    /**
     * Convenience wrapper equivalent to {@link #handleDropItems(Object, DropItemsCommand)}.
     */
    public boolean spawnWorldItem(Object server, DropItemsCommand cmd) {
        return spawnWorldItemDetailed(server, cmd, true).isAccepted();
    }

    /**
     * Spawns (or queues when the target is unloaded) a single-stack world item drop, returning
     * {@code true} when all items were spawned or queued.
     */
    public boolean spawnWorldItem(
            Object server,
            int dim,
            int velPacked,
            int blockX,
            int blockY,
            int blockZ,
            long keyBits,
            long amount) {
        return spawnWorldItemDetailed(server, dim, velPacked, blockX, blockY, blockZ, keyBits, amount, true)
                .isAccepted();
    }

    /**
     * Decodes and executes (or queues when unloaded) a {@link HostAbi#CMD_DROP_ITEMS} payload,
     * returning the exact per-call {@link DropEnqueueResult}.
     */
    public DropEnqueueResult spawnWorldItemDetailed(Object server, byte[] payload, int offset, int length) {
        return spawnWorldItemDetailed(server, payload, offset, length, true);
    }

    /**
     * Decodes and executes a {@link HostAbi#CMD_DROP_ITEMS} payload, returning the exact per-call
     * {@link DropEnqueueResult}. When {@code queueIfUnloaded} is {@code false} and the server,
     * target dimension, or target chunk is unloaded, returns {@link DropEnqueueResult#REJECTED_UNLOADED}
     * without touching the pending queue.
     */
    public DropEnqueueResult spawnWorldItemDetailed(
            Object server, byte[] payload, int offset, int length, boolean queueIfUnloaded) {
        return handleDropItemsDetailed(server, payload, offset, length, queueIfUnloaded, null);
    }

    /**
     * Decodes and executes (or queues when {@code queueIfUnloaded} is {@code true}) a
     * {@link HostAbi#CMD_DROP_ITEMS} payload, rejecting the entire command with
     * {@link DropEnqueueResult#REJECTED_INVALID} before spawning any stack or enqueueing a
     * deferred drop if any entry carries a non-empty {@code meta_id} matched by
     * {@code poisonedMetaFilter}.
     */
    public DropEnqueueResult handleDropItemsDetailed(
            Object server,
            byte[] payload,
            int offset,
            int length,
            boolean queueIfUnloaded,
            PlayerInvSync.IntMetaPredicate poisonedMetaFilter) {
        DropItemsCommand cmd = decodeDropItems(payload, offset, length);
        if (cmd == null) {
            lastDropOutcome = DropOutcome.REJECTED;
            diag.warn("HWA_DROP_INVALID", "Rejected invalid CMD_DROP_ITEMS payload len=" + length);
            return DropEnqueueResult.REJECTED_INVALID;
        }
        return handleDropItemsDetailed(server, cmd, queueIfUnloaded, poisonedMetaFilter);
    }

    /**
     * Spawns (or queues when unloaded) a single-stack world item drop, returning the exact
     * per-call {@link DropEnqueueResult}.
     */
    public DropEnqueueResult spawnWorldItemDetailed(
            Object server,
            int dim,
            int velPacked,
            int blockX,
            int blockY,
            int blockZ,
            long keyBits,
            long amount) {
        return spawnWorldItemDetailed(server, dim, velPacked, blockX, blockY, blockZ, keyBits, amount, true);
    }

    /**
     * Spawns a single-stack world item drop, returning the exact per-call {@link DropEnqueueResult}.
     * When {@code queueIfUnloaded} is {@code false} and the server, target dimension, or target
     * chunk is unloaded, returns {@link DropEnqueueResult#REJECTED_UNLOADED} without queueing.
     */
    public DropEnqueueResult spawnWorldItemDetailed(
            Object server,
            int dim,
            int velPacked,
            int blockX,
            int blockY,
            int blockZ,
            long keyBits,
            long amount,
            boolean queueIfUnloaded) {
        DropStack decoded = decodeDropStack(keyBits, amount);
        if (decoded == null) {
            lastDropOutcome = DropOutcome.REJECTED;
            diag.warn("HWA_DROP_INVALID",
                    "Rejected invalid CMD_DROP_ITEMS key=0x" + Long.toHexString(keyBits) + " amount=" + amount);
            return DropEnqueueResult.REJECTED_INVALID;
        }
        long pos64 = WorldEventGate.packBlockPos(blockX, blockY, blockZ);
        DropItemsCommand cmd = new DropItemsCommand(
                dim, velPacked, pos64, blockX, blockY, blockZ,
                new DropStack[] { decoded });
        return spawnWorldItemDetailed(server, cmd, queueIfUnloaded);
    }

    private static DropStack decodeDropStack(long keyBits, long amount) {
        if (keyBits == 0L || amount <= 0L || amount > Integer.MAX_VALUE) {
            return null;
        }
        int rawKind = unpackResourceKind(keyBits);
        if (rawKind != RESOURCE_KIND_ITEM) {
            // Packed non-item keys (for example packResourceKey(1, 5, 0)) carry metaId == 0.
            // Canonical 64-bit XXH64("ns:path", 0) item hashes with a non-zero top nibble are
            // carried verbatim with metaId = 0 so their low 32 bits are never treated as MCP1 meta.
            if (unpackMetaId(keyBits) == ComponentInternBridge.META_ID_EMPTY) {
                return null;
            }
            return new DropStack(
                    keyBits,
                    RESOURCE_KIND_ITEM,
                    foldId28(keyBits),
                    ComponentInternBridge.META_ID_EMPTY,
                    amount);
        }
        int id28 = unpackResourceId(keyBits);
        int metaId = unpackMetaId(keyBits);
        if (!isValidDropStack(keyBits, rawKind, id28, metaId, amount)) {
            return null;
        }
        return new DropStack(keyBits, rawKind, id28, metaId, amount);
    }

    private static boolean isValidDropStack(long keyBits, int kind, int id28, int metaId, long amount) {
        if (keyBits == 0L
                || amount <= 0L
                || amount > Integer.MAX_VALUE
                || kind != RESOURCE_KIND_ITEM
                || id28 <= 0
                || id28 > (int) RESOURCE_ID_MASK
                || metaId == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        int rawKind = unpackResourceKind(keyBits);
        if (rawKind != RESOURCE_KIND_ITEM) {
            return unpackMetaId(keyBits) != ComponentInternBridge.META_ID_EMPTY;
        }
        return true;
    }

    private static boolean isValidDropCommand(DropItemsCommand cmd) {
        if (cmd == null) {
            return false;
        }
        int n = cmd.stackCount();
        for (int i = 0; i < n; i++) {
            DropStack s = cmd.stack(i);
            if (s == null || !isValidDropStack(s.keyBits, s.kind, s.id28, s.metaId, s.amount)) {
                return false;
            }
        }
        return true;
    }

    private static final class PlannedDropChunk {
        final int entryIndex;
        final int count;
        final Object stack;

        PlannedDropChunk(int entryIndex, int count, Object stack) {
            this.entryIndex = entryIndex;
            this.count = count;
            this.stack = stack;
        }
    }

    private static final class DropProgress {
        DropItemsCommand cmd;
        List<PlannedDropChunk> chunks;
        int confirmedSpawnedChunks;
        long confirmedSpawnedItems;

        void reset() {
            cmd = null;
            chunks = null;
            confirmedSpawnedChunks = 0;
            confirmedSpawnedItems = 0L;
        }
    }

    private static final class PendingDrop {
        final DropItemsCommand cmd;
        final long unvalidatedBatchId;

        PendingDrop(DropItemsCommand cmd, long unvalidatedBatchId) {
            this.cmd = cmd;
            this.unvalidatedBatchId = unvalidatedBatchId;
        }
    }

    private enum ChunkLoadState {
        LOADED,
        UNLOADED,
        UNKNOWN
    }

    private enum CapCheckResult {
        WITHIN_CAP,
        EXCEEDS_CAP,
        UNKNOWN
    }

    private enum SingleSpawnResult {
        SPAWN_OK,
        SPAWN_REFUSED,
        SPAWN_EXCEPTION
    }

    private static final class SpawnOutcome {
        static final SpawnOutcome NONE_SPAWNED = new SpawnOutcome(false, false, false, false, false, null, false, 0L, 0L, 0, 0);
        static final SpawnOutcome SPAWN_REFUSED = new SpawnOutcome(false, false, false, true, false, null, false, 0L, 0L, 0, 0);
        static final SpawnOutcome SPAWN_EXCEPTION = new SpawnOutcome(false, false, false, false, true, null, false, 0L, 0L, 0, 0);
        static final SpawnOutcome REJECTED_FULL = new SpawnOutcome(false, true, false, false, false, null, false, 0L, 0L, 0, 0);
        static final SpawnOutcome REJECTED_INVALID = new SpawnOutcome(false, false, true, false, false, null, false, 0L, 0L, 0, 0);

        final boolean complete;
        final boolean rejectedFull;
        final boolean rejectedInvalid;
        final boolean spawnRefused;
        final boolean spawnException;
        final DropItemsCommand remainder;
        final boolean remainderQueued;
        final long spawnedItems;
        final long unspawnedItems;
        final int spawnedEntities;
        final int unspawnedEntities;

        private SpawnOutcome(
                boolean complete,
                boolean rejectedFull,
                boolean rejectedInvalid,
                boolean spawnRefused,
                boolean spawnException,
                DropItemsCommand remainder,
                boolean remainderQueued,
                long spawnedItems,
                long unspawnedItems,
                int spawnedEntities,
                int unspawnedEntities) {
            this.complete = complete;
            this.rejectedFull = rejectedFull;
            this.rejectedInvalid = rejectedInvalid;
            this.spawnRefused = spawnRefused;
            this.spawnException = spawnException;
            this.remainder = remainder;
            this.remainderQueued = remainderQueued;
            this.spawnedItems = spawnedItems;
            this.unspawnedItems = unspawnedItems;
            this.spawnedEntities = spawnedEntities;
            this.unspawnedEntities = unspawnedEntities;
        }

        static SpawnOutcome allSpawned(long spawnedItems, int spawnedEntities) {
            return new SpawnOutcome(true, false, false, false, false, null, false, spawnedItems, 0L, spawnedEntities, 0);
        }

        static SpawnOutcome partial(
                DropItemsCommand remainder,
                long spawnedItems,
                long unspawnedItems,
                int spawnedEntities,
                int unspawnedEntities) {
            return new SpawnOutcome(
                    false, false, false, false, false, remainder, false, spawnedItems, unspawnedItems, spawnedEntities, unspawnedEntities);
        }

        static SpawnOutcome partialQueued(
                DropItemsCommand remainder,
                long spawnedItems,
                long unspawnedItems,
                int spawnedEntities,
                int unspawnedEntities) {
            return new SpawnOutcome(
                    false, false, false, false, false, remainder, true, spawnedItems, unspawnedItems, spawnedEntities, unspawnedEntities);
        }
    }

    /**
     * Executes or queues a decoded {@link DropItemsCommand}.
     *
     * <p>Multi-entity split drops reserve one pending-queue slot before spawning the first entity so
     * a full queue rejects the command before mutating the world. When a split drop spawns at least
     * one entity before a subsequent entity fails, the reserved slot converts directly into the
     * queued remainder for retry on {@link #flushPendingDrops(Object)} so callers never duplicate
     * already-spawned stacks or lose remaining items. If {@link #clearPendingDrops()} clears the
     * queue mid-spawn, the remainder is discarded, {@link #partialCancelledCount()} increments,
     * {@link #lastDropOutcome()} records {@link DropOutcome.Kind#PARTIAL_CANCELLED} with exact
     * spawned and unspawned counts, and {@code false} is returned.
     */
    public boolean handleDropItems(Object server, DropItemsCommand cmd) {
        return spawnWorldItemDetailed(server, cmd, true).isAccepted();
    }

    /**
     * Executes or queues a decoded {@link DropItemsCommand}, returning the exact per-call
     * {@link DropEnqueueResult}.
     */
    public DropEnqueueResult spawnWorldItemDetailed(Object server, DropItemsCommand cmd) {
        return spawnWorldItemDetailed(server, cmd, true);
    }

    /**
     * Executes a decoded {@link DropItemsCommand}, returning the exact per-call
     * {@link DropEnqueueResult}.
     *
     * <p>When the server, target dimension, or target chunk is unloaded, the entire command is
     * queued as one pending entry if {@code queueIfUnloaded} is {@code true} (or rejected with
     * {@link DropEnqueueResult#REJECTED_FULL} when the queue has no free slot), or rejected with
     * {@link DropEnqueueResult#REJECTED_UNLOADED} if {@code queueIfUnloaded} is {@code false}.
     */
    public DropEnqueueResult spawnWorldItemDetailed(Object server, DropItemsCommand cmd, boolean queueIfUnloaded) {
        return handleDropItemsDetailed(server, cmd, queueIfUnloaded, null);
    }

    /**
     * Executes (or queues when {@code queueIfUnloaded} is {@code true}) a decoded
     * {@link DropItemsCommand}, rejecting the entire command with
     * {@link DropEnqueueResult#REJECTED_INVALID} and diagnostic {@code CMD_DROP_POISONED_META}
     * before spawning any stack or enqueueing a pending drop if any entry carries a non-empty
     * {@code meta_id} matched by {@code poisonedMetaFilter}.
     */
    public DropEnqueueResult handleDropItemsDetailed(
            Object server,
            DropItemsCommand cmd,
            boolean queueIfUnloaded,
            PlayerInvSync.IntMetaPredicate poisonedMetaFilter) {
        if (!isValidDropCommand(cmd)) {
            lastDropOutcome = DropOutcome.REJECTED;
            if (cmd != null) {
                diag.warn("HWA_DROP_INVALID", "Rejected invalid CMD_DROP_ITEMS stack entry dim=" + cmd.dim);
            }
            return DropEnqueueResult.REJECTED_INVALID;
        }
        if (cmd.stackCount() == 0) {
            lastDropOutcome = DropOutcome.EMPTY;
            return DropEnqueueResult.SPAWNED;
        }
        long cmdTotalItems = totalItems(cmd);
        if (poisonedMetaFilter != null) {
            for (int i = 0; i < cmd.stackCount(); i++) {
                int metaId = cmd.stack(i).metaId;
                if (metaId != ComponentInternBridge.META_ID_EMPTY && poisonedMetaFilter.test(metaId)) {
                    lastDropOutcome = DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.REJECTED_INVALID);
                    diag.warn("CMD_DROP_POISONED_META",
                            "Rejected CMD_DROP_ITEMS index=" + i + " metaId=0x" + Integer.toHexString(metaId));
                    return DropEnqueueResult.REJECTED_INVALID;
                }
            }
        }
        if (server == null) {
            return handleUnloadedDrop(cmd, cmdTotalItems, queueIfUnloaded, "server_null");
        }
        ServerHandles sh = ensureServerHandles(server);
        Object level = resolveServerLevel(sh, server, cmd.dim);
        if (level == null) {
            return handleUnloadedDrop(cmd, cmdTotalItems, queueIfUnloaded, "level_unloaded");
        }
        if (!isChunkLoaded(sh, level, cmd.blockX, cmd.blockZ)) {
            return handleUnloadedDrop(cmd, cmdTotalItems, queueIfUnloaded, "chunk_unloaded");
        }
        SpawnOutcome outcome = spawnDropInLevel(sh, level, cmd, true, null);
        if (outcome.complete) {
            lastDropOutcome = DropOutcome.spawnedAll(outcome.spawnedItems, outcome.spawnedEntities);
            return DropEnqueueResult.SPAWNED;
        }
        if (outcome.rejectedFull) {
            lastDropOutcome = DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.REJECTED_FULL);
            return DropEnqueueResult.REJECTED_FULL;
        }
        if (outcome.rejectedInvalid) {
            lastDropOutcome = DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.REJECTED_INVALID);
            return DropEnqueueResult.REJECTED_INVALID;
        }
        if (outcome.remainder != null) {
            if (outcome.remainderQueued) {
                lastDropOutcome = DropOutcome.partialQueued(
                        outcome.spawnedItems,
                        outcome.unspawnedItems,
                        outcome.spawnedEntities,
                        outcome.unspawnedEntities);
                diag.warn("HWA_DROP_PARTIAL_REQUEUE",
                        "Partial CMD_DROP_ITEMS spawn dim=" + cmd.dim
                                + " spawned=" + outcome.spawnedItems
                                + " unspawned=" + outcome.unspawnedItems
                                + "; queued remaining entries=" + outcome.remainder.stackCount());
                return DropEnqueueResult.QUEUED;
            }
            partialCancelledCount.incrementAndGet();
            lastDropOutcome = DropOutcome.partialCancelled(
                    outcome.spawnedItems,
                    outcome.unspawnedItems,
                    outcome.spawnedEntities,
                    outcome.unspawnedEntities);
            diag.warn("DROP_PARTIAL_CANCELLED",
                    "Partial CMD_DROP_ITEMS cancelled dim=" + cmd.dim
                            + " spawned=" + outcome.spawnedItems
                            + " unspawned=" + outcome.unspawnedItems
                            + " spawnedEntities=" + outcome.spawnedEntities
                            + " unspawnedEntities=" + outcome.unspawnedEntities
                            + "; pending queue cleared mid-spawn, remainder dropped entries="
                            + outcome.remainder.stackCount());
            return DropEnqueueResult.FAILED_SPAWN;
        }
        lastDropOutcome = DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.FAILED_SPAWN);
        return DropEnqueueResult.FAILED_SPAWN;
    }

    /**
     * Submits a batch of pre-split {@link DropItemsCommand}s with all-or-nothing queue admission.
     * Equivalent to {@link #spawnWorldItemBatchDetailed(Object, List, boolean)} with
     * {@code queueIfUnloaded = true}.
     */
    public DropEnqueueResult spawnWorldItemBatchDetailed(Object server, List<DropItemsCommand> commands) {
        return spawnWorldItemBatchDetailed(server, commands, true);
    }

    /**
     * Submits a batch of pre-split {@link DropItemsCommand}s (for example a multi-stack drop split
     * into individual max-stack commands by a caller) with all-or-nothing pending-queue admission.
     *
     * <p>Every entry is validated before mutating the world or queue. When remaining pending-queue
     * capacity is smaller than the number of non-empty commands in the batch, zero commands are
     * queued or spawned, existing entries are left untouched, {@link #pendingOverflowCount()} is
     * incremented by the rejected command count, a throttled warning is logged, and
     * {@link DropEnqueueResult#REJECTED_FULL} is returned.
     */
    public DropEnqueueResult spawnWorldItemBatchDetailed(
            Object server, List<DropItemsCommand> commands, boolean queueIfUnloaded) {
        if (commands == null) {
            lastDropOutcome = DropOutcome.REJECTED;
            diag.warn("HWA_DROP_INVALID", "Rejected null CMD_DROP_ITEMS batch");
            return DropEnqueueResult.REJECTED_INVALID;
        }
        List<DropItemsCommand> nonEmpty = new ArrayList<DropItemsCommand>(commands.size());
        long batchTotalItems = 0L;
        for (int i = 0; i < commands.size(); i++) {
            DropItemsCommand cmd = commands.get(i);
            if (!isValidDropCommand(cmd)) {
                lastDropOutcome = DropOutcome.REJECTED;
                diag.warn("HWA_DROP_INVALID", "Rejected invalid CMD_DROP_ITEMS batch entry index=" + i);
                return DropEnqueueResult.REJECTED_INVALID;
            }
            if (cmd.stackCount() > 0) {
                nonEmpty.add(cmd);
                batchTotalItems = satAdd(batchTotalItems, totalItems(cmd));
            }
        }
        int count = nonEmpty.size();
        if (count == 0) {
            lastDropOutcome = DropOutcome.EMPTY;
            return DropEnqueueResult.SPAWNED;
        }
        if (count == 1) {
            return spawnWorldItemDetailed(server, nonEmpty.get(0), queueIfUnloaded);
        }
        if (server == null) {
            CapCheckResult preflight = preflightBatchEntityCap(cachedServerHandles, nonEmpty);
            if (preflight == CapCheckResult.EXCEEDS_CAP) {
                lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_INVALID);
                return DropEnqueueResult.REJECTED_INVALID;
            }
            if (!queueIfUnloaded) {
                lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_UNLOADED);
                return DropEnqueueResult.REJECTED_UNLOADED;
            }
            boolean queued = enqueuePendingDropBatch(
                    nonEmpty, "batch_server_null", preflight == CapCheckResult.UNKNOWN);
            lastDropOutcome = queued
                    ? DropOutcome.queued(batchTotalItems)
                    : DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_FULL);
            return queued ? DropEnqueueResult.QUEUED : DropEnqueueResult.REJECTED_FULL;
        }

        ServerHandles sh = ensureServerHandles(server);
        // Preflight every command's split entity count before spawning or enqueueing any entry so
        // an over-cap tail command rejects the whole batch atomically.
        CapCheckResult preflight = preflightBatchEntityCap(sh, nonEmpty);
        if (preflight == CapCheckResult.EXCEEDS_CAP) {
            lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_INVALID);
            return DropEnqueueResult.REJECTED_INVALID;
        }
        Object[] levels = new Object[count];
        boolean[] loaded = new boolean[count];
        int loadedCount = 0;
        boolean anyLevelMissing = false;
        for (int i = 0; i < count; i++) {
            DropItemsCommand cmd = nonEmpty.get(i);
            Object lvl = resolveServerLevel(sh, server, cmd.dim);
            levels[i] = lvl;
            if (lvl == null) {
                anyLevelMissing = true;
            } else if (isChunkLoaded(sh, lvl, cmd.blockX, cmd.blockZ)) {
                loaded[i] = true;
                loadedCount++;
            }
        }
        if (!queueIfUnloaded && loadedCount < count) {
            lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_UNLOADED);
            return DropEnqueueResult.REJECTED_UNLOADED;
        }
        if (loadedCount == 0) {
            String reason = anyLevelMissing ? "batch_level_unloaded" : "batch_chunk_unloaded";
            boolean queued = enqueuePendingDropBatch(nonEmpty, reason, preflight == CapCheckResult.UNKNOWN);
            lastDropOutcome = queued
                    ? DropOutcome.queued(batchTotalItems)
                    : DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_FULL);
            return queued ? DropEnqueueResult.QUEUED : DropEnqueueResult.REJECTED_FULL;
        }

        // Reserve one slot per non-empty command up front so a mid-batch spawn failure or mixed
        // unloaded target can never drop the trailing commands.
        boolean full = false;
        int pendingNow;
        int inFlightNow;
        long totalOverflow = 0L;
        long reservedClearEpoch = 0L;
        synchronized (pendingLock) {
            pendingNow = pendingDrops.size();
            inFlightNow = inFlightPendingDrops;
            int remaining = MAX_PENDING_DROPS - (pendingNow + inFlightNow);
            if (remaining < count) {
                totalOverflow = pendingOverflowCount.addAndGet(count);
                full = true;
            } else {
                inFlightPendingDrops += count;
                reservedClearEpoch = pendingClearEpoch;
            }
        }
        if (full) {
            warnOverflowThrottled("batch_queue_full", nonEmpty.get(0).dim, count, pendingNow, inFlightNow, totalOverflow);
            lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.REJECTED_FULL);
            return DropEnqueueResult.REJECTED_FULL;
        }

        List<DropItemsCommand> toQueue = null;
        DropProgress activeProgress = new DropProgress();
        int processed = 0;
        long spawnedItems = 0L;
        int spawnedEntities = 0;
        long queuedItems = 0L;
        DropEnqueueResult immediateFailure = null;
        boolean abortedByThrowable = true;
        boolean allQueuedSaved = false;
        boolean cancelledAfterPartial = false;
        try {
            for (int i = 0; i < count; i++) {
                activeProgress.reset();
                DropItemsCommand cmd = nonEmpty.get(i);
                if (!loaded[i]) {
                    if (toQueue == null) {
                        toQueue = new ArrayList<DropItemsCommand>(count - i);
                    }
                    toQueue.add(cmd);
                    queuedItems = satAdd(queuedItems, totalItems(cmd));
                    processed = i + 1;
                    continue;
                }
                SpawnOutcome out = spawnDropInLevel(sh, levels[i], cmd, false, activeProgress);
                if (out.complete) {
                    spawnedItems = satAdd(spawnedItems, out.spawnedItems);
                    spawnedEntities += out.spawnedEntities;
                    processed = i + 1;
                } else if (out.remainder != null) {
                    spawnedItems = satAdd(spawnedItems, out.spawnedItems);
                    spawnedEntities += out.spawnedEntities;
                    if (toQueue == null) {
                        toQueue = new ArrayList<DropItemsCommand>(count - i);
                    }
                    toQueue.add(out.remainder);
                    queuedItems = satAdd(queuedItems, out.unspawnedItems);
                    for (int j = i + 1; j < count; j++) {
                        DropItemsCommand tail = nonEmpty.get(j);
                        toQueue.add(tail);
                        queuedItems = satAdd(queuedItems, totalItems(tail));
                    }
                    processed = count;
                    activeProgress.reset();
                    break;
                } else if (spawnedItems == 0L && (toQueue == null || out.rejectedInvalid)) {
                    toQueue = null;
                    queuedItems = 0L;
                    immediateFailure = out.rejectedInvalid
                            ? DropEnqueueResult.REJECTED_INVALID
                            : DropEnqueueResult.FAILED_SPAWN;
                    processed = count;
                    activeProgress.reset();
                    break;
                } else {
                    if (toQueue == null) {
                        toQueue = new ArrayList<DropItemsCommand>(count - i);
                    }
                    for (int j = i; j < count; j++) {
                        DropItemsCommand tail = nonEmpty.get(j);
                        toQueue.add(tail);
                        queuedItems = satAdd(queuedItems, totalItems(tail));
                    }
                    processed = count;
                    activeProgress.reset();
                    break;
                }
            }
            abortedByThrowable = false;
        } finally {
            try {
                if (abortedByThrowable && processed < count) {
                    int nextIdx = processed;
                    if (activeProgress.cmd == nonEmpty.get(processed)
                            && activeProgress.chunks != null
                            && activeProgress.confirmedSpawnedChunks > 0) {
                        spawnedItems = satAdd(spawnedItems, activeProgress.confirmedSpawnedItems);
                        spawnedEntities += activeProgress.confirmedSpawnedChunks;
                        DropItemsCommand suffix = buildSuffixCommand(
                                activeProgress.cmd, activeProgress.chunks, activeProgress.confirmedSpawnedChunks);
                        if (suffix != null) {
                            if (toQueue == null) {
                                toQueue = new ArrayList<DropItemsCommand>(count - processed);
                            }
                            toQueue.add(suffix);
                            queuedItems = satAdd(
                                    queuedItems,
                                    sumChunkItems(activeProgress.chunks, activeProgress.confirmedSpawnedChunks));
                        }
                        nextIdx = processed + 1;
                    }
                    if (nextIdx < count) {
                        if (toQueue == null) {
                            toQueue = new ArrayList<DropItemsCommand>(count - nextIdx);
                        }
                        for (int j = nextIdx; j < count; j++) {
                            DropItemsCommand tail = nonEmpty.get(j);
                            toQueue.add(tail);
                            queuedItems = satAdd(queuedItems, totalItems(tail));
                        }
                    }
                }
            } finally {
                synchronized (pendingLock) {
                    inFlightPendingDrops -= count;
                    if (pendingClearEpoch == reservedClearEpoch) {
                        if (toQueue != null && !toQueue.isEmpty()) {
                            for (int i = 0; i < toQueue.size(); i++) {
                                pendingDrops.addLast(new PendingDrop(toQueue.get(i), 0L));
                            }
                            allQueuedSaved = true;
                        }
                    } else if (toQueue != null && !toQueue.isEmpty() && spawnedItems > 0L) {
                        cancelledAfterPartial = true;
                    }
                }
            }
            if (abortedByThrowable) {
                int remCmds = toQueue != null ? toQueue.size() : 0;
                lastDropOutcome = DropOutcome.partialError(
                        spawnedItems, queuedItems, spawnedEntities, remCmds, allQueuedSaved);
                if (cancelledAfterPartial) {
                    partialCancelledCount.incrementAndGet();
                    diag.warn("DROP_PARTIAL_CANCELLED",
                            "Partial batch CMD_DROP_ITEMS cancelled on VM error dim=" + nonEmpty.get(0).dim
                                    + " spawned=" + spawnedItems
                                    + " unspawned=" + queuedItems
                                    + " spawnedEntities=" + spawnedEntities
                                    + " unspawnedCommands=" + remCmds
                                    + "; pending queue cleared mid-spawn");
                }
            }
        }

        if (immediateFailure != null) {
            lastDropOutcome = DropOutcome.rejected(batchTotalItems, immediateFailure);
            return immediateFailure;
        }
        if (toQueue == null || toQueue.isEmpty()) {
            lastDropOutcome = DropOutcome.spawnedAll(spawnedItems, spawnedEntities);
            return DropEnqueueResult.SPAWNED;
        }
        if (allQueuedSaved) {
            if (spawnedItems > 0L) {
                lastDropOutcome = DropOutcome.partialQueued(spawnedItems, queuedItems, spawnedEntities, toQueue.size());
                diag.warn("HWA_DROP_PARTIAL_REQUEUE",
                        "Partial batch CMD_DROP_ITEMS spawn dim=" + nonEmpty.get(0).dim
                                + " spawned=" + spawnedItems
                                + " unspawned=" + queuedItems
                                + "; queued remaining commands=" + toQueue.size());
            } else {
                lastDropOutcome = DropOutcome.queued(queuedItems);
            }
            return DropEnqueueResult.QUEUED;
        }
        if (cancelledAfterPartial) {
            partialCancelledCount.incrementAndGet();
            lastDropOutcome = DropOutcome.partialCancelled(spawnedItems, queuedItems, spawnedEntities, toQueue.size());
            diag.warn("DROP_PARTIAL_CANCELLED",
                    "Partial batch CMD_DROP_ITEMS cancelled dim=" + nonEmpty.get(0).dim
                            + " spawned=" + spawnedItems
                            + " unspawned=" + queuedItems
                            + " spawnedEntities=" + spawnedEntities
                            + " unspawnedCommands=" + toQueue.size()
                            + "; pending queue cleared mid-spawn, remainder dropped");
        } else {
            lastDropOutcome = DropOutcome.rejected(batchTotalItems, DropEnqueueResult.FAILED_SPAWN);
        }
        return DropEnqueueResult.FAILED_SPAWN;
    }

    private DropEnqueueResult handleUnloadedDrop(
            DropItemsCommand cmd, long cmdTotalItems, boolean queueIfUnloaded, String reason) {
        if (!queueIfUnloaded) {
            lastDropOutcome = DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.REJECTED_UNLOADED);
            return DropEnqueueResult.REJECTED_UNLOADED;
        }
        boolean queued = enqueuePendingDrop(cmd, reason);
        lastDropOutcome = queued
                ? DropOutcome.queued(cmdTotalItems)
                : DropOutcome.rejected(cmdTotalItems, DropEnqueueResult.REJECTED_FULL);
        return queued ? DropEnqueueResult.QUEUED : DropEnqueueResult.REJECTED_FULL;
    }

    /**
     * Attempts to spawn queued drop commands whose target dimension and chunk are now loaded on
     * {@code server}.
     *
     * <p>Detached commands stay reserved against {@link #MAX_PENDING_DROPS} until flush completes so
     * concurrent enqueues cannot crowd out earlier accepted drops on requeue. Commands whose target
     * dimension or chunk is still unloaded, or that partially spawn a split drop, remain queued
     * (with only the unspawned remainder kept on partial progress, including when a
     * {@link VirtualMachineError} interrupts spawning mid-command). Commands whose target dimension
     * and chunk are confirmed loaded but spawn zero entities due to resolution or spawn failure, or
     * that fail permanent validation (such as exceeding {@link #MAX_ENTITIES_PER_DROP}), or whose
     * spawn invocation throws an exception, are discarded so they cannot block the queue
     * indefinitely. Multi-command batches queued while stack limits were unavailable are validated
     * atomically against {@link #MAX_ENTITIES_PER_DROP} before spawning their first command; if any
     * member breaches the cap, the entire batch is discarded. When no chunk-loaded probe is bound
     * and the level explicitly returns {@code false} for a valid entity spawn, the command is
     * retained for retry rather than silently dropped. When {@code server} is {@code null}, all
     * queued commands remain untouched.
     *
     * @return number of queued drop commands completely spawned.
     */
    public int flushPendingDrops(Object server) {
        if (server == null) {
            return 0;
        }
        List<PendingDrop> batch;
        int batchSize;
        long clearEpoch;
        synchronized (pendingLock) {
            if (pendingDrops.isEmpty()) {
                return 0;
            }
            batchSize = pendingDrops.size();
            batch = new ArrayList<PendingDrop>(batchSize);
            while (!pendingDrops.isEmpty()) {
                batch.add(pendingDrops.pollFirst());
            }
            inFlightPendingDrops += batchSize;
            clearEpoch = pendingClearEpoch;
        }
        int flushed = 0;
        int processed = 0;
        List<PendingDrop> stillPending = null;
        Set<Long> rejectedBatchIds = null;
        Set<Long> unresolvedBatchIds = null;
        Set<Long> validatedBatchIds = null;
        DropProgress activeProgress = new DropProgress();
        int batchPartialCount = 0;
        long batchPartialSpawnedItems = 0L;
        long batchPartialUnspawnedItems = 0L;
        int batchPartialSpawnedEntities = 0;
        int batchPartialUnspawnedEntities = 0;
        int batchPartialLastDim = 0;
        boolean abortedPartialRequeued = false;
        long abortedPartialSpawned = 0L;
        long abortedPartialUnspawned = 0L;
        int abortedPartialDim = 0;
        boolean batchPartialCancelled = false;
        int overflowCount = 0;
        int overflowDim = 0;
        int pendingAfterRequeue = 0;
        int inFlightAfterRequeue = 0;
        long totalOverflowAfterRequeue = 0L;
        try {
            ServerHandles sh = ensureServerHandles(server);
            for (int i = 0; i < batchSize; i++) {
                activeProgress.reset();
                PendingDrop pending = batch.get(i);
                DropItemsCommand cmd = pending.cmd;
                long batchId = pending.unvalidatedBatchId;
                if (batchId != 0L) {
                    Long batchKey = Long.valueOf(batchId);
                    if (rejectedBatchIds != null && rejectedBatchIds.contains(batchKey)) {
                        failedFlushCount.incrementAndGet();
                        processed = i + 1;
                        diag.warn("HWA_DROP_FLUSH_FAIL",
                                "Discarded pending CMD_DROP_ITEMS batch entry after entity cap failure dim=" + cmd.dim);
                        continue;
                    }
                    if (unresolvedBatchIds != null && unresolvedBatchIds.contains(batchKey)) {
                        if (stillPending == null) {
                            stillPending = new ArrayList<PendingDrop>();
                        }
                        stillPending.add(pending);
                        processed = i + 1;
                        continue;
                    }
                    if (validatedBatchIds == null || !validatedBatchIds.contains(batchKey)) {
                        CapCheckResult batchCap = CapCheckResult.WITHIN_CAP;
                        int memberIndex = 0;
                        for (int j = i; j < batchSize; j++) {
                            PendingDrop candidate = batch.get(j);
                            if (candidate.unvalidatedBatchId == batchId) {
                                CapCheckResult res = checkDropEntityCap(sh, candidate.cmd, memberIndex);
                                if (res == CapCheckResult.EXCEEDS_CAP) {
                                    batchCap = CapCheckResult.EXCEEDS_CAP;
                                    break;
                                }
                                if (res == CapCheckResult.UNKNOWN) {
                                    batchCap = CapCheckResult.UNKNOWN;
                                }
                                memberIndex++;
                            }
                        }
                        if (batchCap == CapCheckResult.EXCEEDS_CAP) {
                            if (rejectedBatchIds == null) {
                                rejectedBatchIds = new HashSet<Long>();
                            }
                            rejectedBatchIds.add(batchKey);
                            failedFlushCount.incrementAndGet();
                            processed = i + 1;
                            diag.warn("HWA_DROP_FLUSH_FAIL",
                                    "Discarded pending CMD_DROP_ITEMS batch entry after entity cap failure dim="
                                            + cmd.dim);
                            continue;
                        }
                        if (batchCap == CapCheckResult.UNKNOWN) {
                            if (unresolvedBatchIds == null) {
                                unresolvedBatchIds = new HashSet<Long>();
                            }
                            unresolvedBatchIds.add(batchKey);
                            if (stillPending == null) {
                                stillPending = new ArrayList<PendingDrop>();
                            }
                            stillPending.add(pending);
                            processed = i + 1;
                            logOnceWarn("HWA_DROP_FLUSH_RETAIN_UNVALIDATED",
                                    "Retained pending CMD_DROP_ITEMS batch with unresolved entity cap dim=" + cmd.dim);
                            continue;
                        }
                        if (validatedBatchIds == null) {
                            validatedBatchIds = new HashSet<Long>();
                        }
                        validatedBatchIds.add(batchKey);
                    }
                }
                Object level = resolveServerLevel(sh, server, cmd.dim);
                ChunkLoadState chunkState = level == null
                        ? ChunkLoadState.UNLOADED
                        : probeChunkLoaded(sh, level, cmd.blockX, cmd.blockZ);
                if (level == null || chunkState == ChunkLoadState.UNLOADED) {
                    if (stillPending == null) {
                        stillPending = new ArrayList<PendingDrop>();
                    }
                    stillPending.add(batchId == 0L ? pending : new PendingDrop(cmd, 0L));
                    processed = i + 1;
                } else {
                    SpawnOutcome outcome = spawnDropInLevel(sh, level, cmd, false, activeProgress);
                    if (outcome.complete) {
                        flushed++;
                        processed = i + 1;
                    } else if (outcome.remainder != null) {
                        if (stillPending == null) {
                            stillPending = new ArrayList<PendingDrop>();
                        }
                        stillPending.add(new PendingDrop(outcome.remainder, 0L));
                        batchPartialCount++;
                        batchPartialSpawnedItems += outcome.spawnedItems;
                        batchPartialUnspawnedItems += outcome.unspawnedItems;
                        batchPartialSpawnedEntities += outcome.spawnedEntities;
                        batchPartialUnspawnedEntities += outcome.unspawnedEntities;
                        batchPartialLastDim = cmd.dim;
                        // Retain activeProgress until the suffix is stored, then advance processed
                        // and clear activeProgress before logging so a VirtualMachineError inside
                        // diag.warn neither requeues the original command nor aliases batch[i + 1].
                        processed = i + 1;
                        activeProgress.reset();
                        diag.warn("HWA_DROP_PARTIAL_REQUEUE",
                                "Partial pending CMD_DROP_ITEMS spawn dim=" + cmd.dim
                                        + " spawned=" + outcome.spawnedItems
                                        + " unspawned=" + outcome.unspawnedItems
                                        + "; requeuing remaining entries=" + outcome.remainder.stackCount());
                    } else if (chunkState == ChunkLoadState.UNKNOWN && outcome.spawnRefused && !outcome.spawnException) {
                        if (stillPending == null) {
                            stillPending = new ArrayList<PendingDrop>();
                        }
                        stillPending.add(batchId == 0L ? pending : new PendingDrop(cmd, 0L));
                        processed = i + 1;
                        logOnceWarn("HWA_DROP_FLUSH_RETAIN_UNKNOWN",
                                "Retained pending CMD_DROP_ITEMS after spawn refusal with unknown chunk load state dim="
                                        + cmd.dim);
                    } else {
                        failedFlushCount.incrementAndGet();
                        processed = i + 1;
                        diag.warn("HWA_DROP_FLUSH_FAIL",
                                (outcome.spawnException
                                        ? "Discarded pending CMD_DROP_ITEMS after spawn exception dim="
                                        : "Discarded pending CMD_DROP_ITEMS after spawn failure dim=")
                                        + cmd.dim);
                    }
                }
            }
        } finally {
            synchronized (pendingLock) {
                inFlightPendingDrops -= batchSize;
                if (pendingClearEpoch == clearEpoch) {
                    if (processed < batchSize) {
                        int nextIdx = processed;
                        if (activeProgress.cmd == batch.get(processed).cmd
                                && activeProgress.chunks != null
                                && activeProgress.confirmedSpawnedChunks > 0) {
                            DropItemsCommand suffix = buildSuffixCommand(
                                    activeProgress.cmd, activeProgress.chunks, activeProgress.confirmedSpawnedChunks);
                            if (suffix != null) {
                                if (stillPending == null) {
                                    stillPending = new ArrayList<PendingDrop>(batchSize - processed);
                                }
                                stillPending.add(new PendingDrop(suffix, 0L));
                                abortedPartialRequeued = true;
                                abortedPartialSpawned = activeProgress.confirmedSpawnedItems;
                                abortedPartialUnspawned = sumChunkItems(
                                        activeProgress.chunks, activeProgress.confirmedSpawnedChunks);
                                abortedPartialDim = activeProgress.cmd.dim;
                            }
                            nextIdx = processed + 1;
                        }
                        if (nextIdx < batchSize) {
                            if (stillPending == null) {
                                stillPending = new ArrayList<PendingDrop>(batchSize - nextIdx);
                            }
                            for (int i = nextIdx; i < batchSize; i++) {
                                PendingDrop rem = batch.get(i);
                                if (rejectedBatchIds != null && rem.unvalidatedBatchId != 0L
                                        && rejectedBatchIds.contains(Long.valueOf(rem.unvalidatedBatchId))) {
                                    failedFlushCount.incrementAndGet();
                                    continue;
                                }
                                stillPending.add(rem);
                            }
                        }
                    }
                    if (stillPending != null) {
                        for (int i = stillPending.size() - 1; i >= 0; i--) {
                            if (pendingDrops.size() + inFlightPendingDrops < MAX_PENDING_DROPS) {
                                pendingDrops.addFirst(stillPending.get(i));
                            } else {
                                overflowDim = stillPending.get(i).cmd.dim;
                                totalOverflowAfterRequeue = pendingOverflowCount.incrementAndGet();
                                overflowCount++;
                            }
                        }
                        if (overflowCount > 0) {
                            pendingAfterRequeue = pendingDrops.size();
                            inFlightAfterRequeue = inFlightPendingDrops;
                        }
                    }
                } else {
                    if (processed < batchSize
                            && activeProgress.cmd == batch.get(processed).cmd
                            && activeProgress.chunks != null
                            && activeProgress.confirmedSpawnedChunks > 0
                            && activeProgress.confirmedSpawnedChunks < activeProgress.chunks.size()) {
                        batchPartialCount++;
                        batchPartialSpawnedItems += activeProgress.confirmedSpawnedItems;
                        batchPartialUnspawnedItems += sumChunkItems(
                                activeProgress.chunks, activeProgress.confirmedSpawnedChunks);
                        batchPartialSpawnedEntities += activeProgress.confirmedSpawnedChunks;
                        batchPartialUnspawnedEntities +=
                                activeProgress.chunks.size() - activeProgress.confirmedSpawnedChunks;
                        batchPartialLastDim = activeProgress.cmd.dim;
                    }
                    if (batchPartialCount > 0) {
                        partialCancelledCount.addAndGet(batchPartialCount);
                        batchPartialCancelled = true;
                    }
                }
            }
            if (overflowCount > 0) {
                warnOverflowThrottled(
                        "requeue_overflow",
                        overflowDim,
                        overflowCount,
                        pendingAfterRequeue,
                        inFlightAfterRequeue,
                        totalOverflowAfterRequeue);
            }
            if (abortedPartialRequeued) {
                diag.warn("HWA_DROP_PARTIAL_ERROR_REQUEUE",
                        "Partial pending CMD_DROP_ITEMS aborted by VM error dim=" + abortedPartialDim
                                + " spawned=" + abortedPartialSpawned
                                + " unspawned=" + abortedPartialUnspawned
                                + "; requeued unspawned suffix only");
            }
            if (batchPartialCancelled) {
                diag.warn("DROP_PARTIAL_CANCELLED",
                        "Partial pending CMD_DROP_ITEMS cancelled dim=" + batchPartialLastDim
                                + " spawned=" + batchPartialSpawnedItems
                                + " unspawned=" + batchPartialUnspawnedItems
                                + " spawnedEntities=" + batchPartialSpawnedEntities
                                + " unspawnedEntities=" + batchPartialUnspawnedEntities
                                + "; pending queue cleared mid-flush");
            }
        }
        return flushed;
    }

    private boolean enqueuePendingDrop(DropItemsCommand cmd, String reason) {
        boolean full = false;
        int pendingNow;
        int inFlightNow;
        long totalOverflow = 0L;
        synchronized (pendingLock) {
            pendingNow = pendingDrops.size();
            inFlightNow = inFlightPendingDrops;
            if (pendingNow + inFlightNow >= MAX_PENDING_DROPS) {
                totalOverflow = pendingOverflowCount.incrementAndGet();
                full = true;
            } else {
                pendingDrops.addLast(new PendingDrop(cmd, 0L));
            }
        }
        if (full) {
            warnOverflowThrottled(reason, cmd.dim, 1, pendingNow, inFlightNow, totalOverflow);
            return false;
        }
        return true;
    }

    private boolean enqueuePendingDropBatch(
            List<DropItemsCommand> commands, String reason, boolean needsValidation) {
        int needed = commands.size();
        boolean full = false;
        int pendingNow;
        int inFlightNow;
        long totalOverflow = 0L;
        synchronized (pendingLock) {
            pendingNow = pendingDrops.size();
            inFlightNow = inFlightPendingDrops;
            int remaining = MAX_PENDING_DROPS - (pendingNow + inFlightNow);
            if (remaining < needed) {
                totalOverflow = pendingOverflowCount.addAndGet(needed);
                full = true;
            } else {
                long batchId = 0L;
                if (needsValidation && needed > 1) {
                    batchId = ++nextPendingBatchId;
                    if (batchId == 0L) {
                        batchId = ++nextPendingBatchId;
                    }
                }
                for (int i = 0; i < needed; i++) {
                    pendingDrops.addLast(new PendingDrop(commands.get(i), batchId));
                }
            }
        }
        if (full) {
            warnOverflowThrottled(reason, commands.get(0).dim, needed, pendingNow, inFlightNow, totalOverflow);
            return false;
        }
        return true;
    }

    private void warnOverflowThrottled(
            String reason, int dim, int needed, int pendingNow, int inFlightNow, long totalOverflow) {
        long nowMs = readClockMillisSafe();
        String msg = null;
        synchronized (overflowWarnLock) {
            long elapsed = nowMs - lastOverflowWarnMs;
            if (hasLoggedOverflowWarn && elapsed >= 0L && elapsed < OVERFLOW_WARN_INTERVAL_MS) {
                suppressedOverflowWarns++;
            } else {
                long suppressed = suppressedOverflowWarns;
                suppressedOverflowWarns = 0L;
                lastOverflowWarnMs = nowMs;
                hasLoggedOverflowWarn = true;
                int remaining = Math.max(0, MAX_PENDING_DROPS - (pendingNow + inFlightNow));
                msg = "Rejected CMD_DROP_ITEMS reason=" + reason
                        + " dim=" + dim
                        + " needed=" + needed
                        + " pending=" + pendingNow
                        + " inFlight=" + inFlightNow
                        + " remaining=" + remaining
                        + " cap=" + MAX_PENDING_DROPS
                        + " droppedTotal=" + totalOverflow
                        + " suppressed=" + suppressed;
            }
        }
        if (msg != null) {
            diag.warn("HWA_DROP_QUEUE_FULL", msg);
        }
    }

    private long readClockMillisSafe() {
        try {
            return clockMillis.getAsLong();
        } catch (Throwable t) {
            recordThrowable("HWA_CLOCK_ERR", "clockMillis", t);
            return System.currentTimeMillis();
        }
    }

    private static long satAdd(long a, long b) {
        return (Long.MAX_VALUE - a < b) ? Long.MAX_VALUE : (a + b);
    }

    private SpawnOutcome spawnDropInLevel(
            ServerHandles sh,
            Object level,
            DropItemsCommand cmd,
            boolean reservePendingSlot,
            DropProgress progress) {
        if (sh == null || level == null) {
            return SpawnOutcome.NONE_SPAWNED;
        }
        if (sh.itemEntityCtor == null || sh.levelSpawnEntity == null) {
            logOnceWarn("HWA_DROP_UNBOUND",
                    "Cannot spawn item drops: ItemEntity ctor or level spawn method unbound for mc=" + mcVersion);
            return SpawnOutcome.NONE_SPAWNED;
        }
        // Build and split every stack atomically before spawning any entity.
        List<PlannedDropChunk> chunksToSpawn = new ArrayList<PlannedDropChunk>(cmd.stackCount());
        int totalEntities = 0;
        for (int i = 0; i < cmd.stackCount(); i++) {
            DropStack entry = cmd.stack(i);
            long amount = entry.amount;
            int probeCount = (int) Math.min(amount, DEFAULT_MAX_STACK_SIZE);
            Object first = resolveStackSafe(entry.keyBits, entry.id28, probeCount, entry.metaId);
            if (first == null) {
                diag.warn("HWA_DROP_RESOLVE_FAIL",
                        "Rejected CMD_DROP_ITEMS: failed resolving key=0x" + Long.toHexString(entry.keyBits)
                                + " id28=" + entry.id28 + " metaId=0x" + Integer.toHexString(entry.metaId));
                return SpawnOutcome.NONE_SPAWNED;
            }
            int maxStack = readMaxStackSize(sh, first);
            long needed = (amount + (long) maxStack - 1L) / (long) maxStack;
            if (needed > MAX_ENTITIES_PER_DROP || totalEntities + needed > MAX_ENTITIES_PER_DROP) {
                diag.warn("HWA_DROP_ENTITY_CAP",
                        "Rejected CMD_DROP_ITEMS: split requires > " + MAX_ENTITIES_PER_DROP + " entities");
                return SpawnOutcome.REJECTED_INVALID;
            }
            int desiredFirst = (int) Math.min(amount, maxStack);
            if (desiredFirst != probeCount) {
                if (!setStackCount(sh, first, desiredFirst)) {
                    first = resolveStackSafe(entry.keyBits, entry.id28, desiredFirst, entry.metaId);
                    if (first == null) {
                        diag.warn("HWA_DROP_RESIZE_FAIL",
                                "Rejected CMD_DROP_ITEMS: failed resizing initial stack to " + desiredFirst);
                        return SpawnOutcome.NONE_SPAWNED;
                    }
                }
            }
            chunksToSpawn.add(new PlannedDropChunk(i, desiredFirst, first));
            totalEntities++;
            long remaining = amount - desiredFirst;
            while (remaining > 0L) {
                int chunk = (int) Math.min(remaining, maxStack);
                Object next = resolveStackSafe(entry.keyBits, entry.id28, chunk, entry.metaId);
                if (next == null) {
                    diag.warn("HWA_DROP_SPLIT_FAIL",
                            "Rejected CMD_DROP_ITEMS: failed resolving split chunk count=" + chunk);
                    return SpawnOutcome.NONE_SPAWNED;
                }
                chunksToSpawn.add(new PlannedDropChunk(i, chunk, next));
                totalEntities++;
                remaining -= chunk;
            }
        }

        boolean slotHeld = false;
        long reservedClearEpoch = 0L;
        if (reservePendingSlot && chunksToSpawn.size() > 1) {
            boolean full = false;
            int pendingNow;
            int inFlightNow;
            long totalOverflow = 0L;
            synchronized (pendingLock) {
                pendingNow = pendingDrops.size();
                inFlightNow = inFlightPendingDrops;
                if (pendingNow + inFlightNow >= MAX_PENDING_DROPS) {
                    totalOverflow = pendingOverflowCount.incrementAndGet();
                    full = true;
                } else {
                    inFlightPendingDrops++;
                    reservedClearEpoch = pendingClearEpoch;
                    slotHeld = true;
                }
            }
            if (full) {
                warnOverflowThrottled("split_queue_full", cmd.dim, 1, pendingNow, inFlightNow, totalOverflow);
                return SpawnOutcome.REJECTED_FULL;
            }
        }
        if (progress != null) {
            progress.cmd = cmd;
            progress.chunks = chunksToSpawn;
            progress.confirmedSpawnedChunks = 0;
            progress.confirmedSpawnedItems = 0L;
        }
        DropItemsCommand partialRemainder = null;
        boolean partialQueued = false;
        SingleSpawnResult firstFailure = null;
        boolean abortedByThrowable = true;
        int spawnedCount = 0;
        long spawnedItems = 0L;
        long unspawnedItems = 0L;
        int unspawnedEntities = 0;
        try {
            double[] vel = cmd.velPacked != 0 ? unpackVelocity(cmd.velPacked) : null;
            for (int i = 0; i < chunksToSpawn.size(); i++) {
                PlannedDropChunk chunk = chunksToSpawn.get(i);
                SingleSpawnResult res = spawnSingleItemEntity(sh, level, cmd.x, cmd.y, cmd.z, chunk.stack, vel);
                if (res == SingleSpawnResult.SPAWN_OK) {
                    spawnedCount++;
                    spawnedItems += chunk.count;
                    if (progress != null) {
                        progress.confirmedSpawnedChunks = spawnedCount;
                        progress.confirmedSpawnedItems = spawnedItems;
                    }
                } else {
                    if (spawnedCount == 0) {
                        firstFailure = res;
                        break;
                    }
                    partialRemainder = buildSuffixCommand(cmd, chunksToSpawn, i);
                    unspawnedItems = sumChunkItems(chunksToSpawn, i);
                    unspawnedEntities = chunksToSpawn.size() - i;
                    break;
                }
            }
            abortedByThrowable = false;
        } finally {
            boolean directPartialCancelled = false;
            try {
                if (abortedByThrowable && reservePendingSlot && spawnedCount > 0 && partialRemainder == null) {
                    partialRemainder = buildSuffixCommand(cmd, chunksToSpawn, spawnedCount);
                    unspawnedItems = sumChunkItems(chunksToSpawn, spawnedCount);
                    unspawnedEntities = chunksToSpawn.size() - spawnedCount;
                }
            } finally {
                if (slotHeld) {
                    slotHeld = false;
                    synchronized (pendingLock) {
                        if (inFlightPendingDrops > 0) {
                            inFlightPendingDrops--;
                        }
                        if (partialRemainder != null && pendingClearEpoch == reservedClearEpoch) {
                            pendingDrops.addLast(new PendingDrop(partialRemainder, 0L));
                            partialQueued = true;
                        }
                    }
                }
            }
            if (abortedByThrowable && reservePendingSlot) {
                long remItems = unspawnedItems > 0L ? unspawnedItems : sumChunkItems(chunksToSpawn, spawnedCount);
                int remEntities = unspawnedEntities > 0 ? unspawnedEntities : (chunksToSpawn.size() - spawnedCount);
                lastDropOutcome = DropOutcome.partialError(
                        spawnedItems, remItems, spawnedCount, remEntities, partialQueued);
                if (spawnedCount > 0 && partialRemainder != null && !partialQueued) {
                    partialCancelledCount.incrementAndGet();
                    directPartialCancelled = true;
                }
            }
            if (directPartialCancelled) {
                diag.warn("DROP_PARTIAL_CANCELLED",
                        "Partial CMD_DROP_ITEMS cancelled on VM error dim=" + cmd.dim
                                + " spawned=" + spawnedItems
                                + " unspawned=" + unspawnedItems
                                + " spawnedEntities=" + spawnedCount
                                + " unspawnedEntities=" + unspawnedEntities
                                + "; pending queue cleared mid-spawn");
            }
        }
        if (firstFailure != null) {
            return firstFailure == SingleSpawnResult.SPAWN_REFUSED
                    ? SpawnOutcome.SPAWN_REFUSED
                    : SpawnOutcome.SPAWN_EXCEPTION;
        }
        if (partialRemainder != null) {
            return partialQueued
                    ? SpawnOutcome.partialQueued(
                            partialRemainder, spawnedItems, unspawnedItems, spawnedCount, unspawnedEntities)
                    : SpawnOutcome.partial(
                            partialRemainder, spawnedItems, unspawnedItems, spawnedCount, unspawnedEntities);
        }
        return SpawnOutcome.allSpawned(spawnedItems, spawnedCount);
    }

    private static DropItemsCommand buildSuffixCommand(
            DropItemsCommand cmd, List<PlannedDropChunk> chunks, int startIndex) {
        if (startIndex >= chunks.size()) {
            return null;
        }
        long[] failedByEntry = new long[cmd.stackCount()];
        for (int j = startIndex; j < chunks.size(); j++) {
            PlannedDropChunk rem = chunks.get(j);
            failedByEntry[rem.entryIndex] += rem.count;
        }
        return buildRemainderCommand(cmd, failedByEntry);
    }

    private static long sumChunkItems(List<PlannedDropChunk> chunks, int startIndex) {
        long sum = 0L;
        for (int j = startIndex; j < chunks.size(); j++) {
            long c = chunks.get(j).count;
            sum = (Long.MAX_VALUE - sum < c) ? Long.MAX_VALUE : (sum + c);
        }
        return sum;
    }

    private static long totalItems(DropItemsCommand cmd) {
        long sum = 0L;
        for (int i = 0; i < cmd.stackCount(); i++) {
            long a = cmd.stack(i).amount;
            sum = (Long.MAX_VALUE - sum < a) ? Long.MAX_VALUE : (sum + a);
        }
        return sum;
    }

    private CapCheckResult preflightBatchEntityCap(ServerHandles sh, List<DropItemsCommand> commands) {
        boolean unknown = false;
        for (int i = 0; i < commands.size(); i++) {
            CapCheckResult res = checkDropEntityCap(sh, commands.get(i), i);
            if (res == CapCheckResult.EXCEEDS_CAP) {
                return CapCheckResult.EXCEEDS_CAP;
            }
            if (res == CapCheckResult.UNKNOWN) {
                unknown = true;
            }
        }
        return unknown ? CapCheckResult.UNKNOWN : CapCheckResult.WITHIN_CAP;
    }

    private CapCheckResult checkDropEntityCap(ServerHandles sh, DropItemsCommand cmd, int batchIndex) {
        if (cmd.stackCount() > MAX_ENTITIES_PER_DROP) {
            diag.warn("HWA_DROP_ENTITY_CAP",
                    "Rejected CMD_DROP_ITEMS batch entry index=" + batchIndex
                            + ": split requires > " + MAX_ENTITIES_PER_DROP + " entities");
            return CapCheckResult.EXCEEDS_CAP;
        }
        if (totalItems(cmd) <= MAX_ENTITIES_PER_DROP) {
            return CapCheckResult.WITHIN_CAP;
        }
        long totalEntities = 0L;
        boolean unknown = false;
        for (int i = 0; i < cmd.stackCount(); i++) {
            DropStack entry = cmd.stack(i);
            long amount = entry.amount;
            int probeCount = (int) Math.min(amount, DEFAULT_MAX_STACK_SIZE);
            Object first = resolveStackSafe(entry.keyBits, entry.id28, probeCount, entry.metaId);
            if (first == null) {
                unknown = true;
                continue;
            }
            int maxStack = (sh != null) ? readMaxStackSize(sh, first) : readResolverMaxStackSize(first);
            if (maxStack <= 0) {
                unknown = true;
                continue;
            }
            long needed = (amount + (long) maxStack - 1L) / (long) maxStack;
            if (needed > MAX_ENTITIES_PER_DROP || totalEntities > MAX_ENTITIES_PER_DROP - needed) {
                diag.warn("HWA_DROP_ENTITY_CAP",
                        "Rejected CMD_DROP_ITEMS batch entry index=" + batchIndex
                                + ": split requires > " + MAX_ENTITIES_PER_DROP + " entities");
                return CapCheckResult.EXCEEDS_CAP;
            }
            totalEntities += needed;
        }
        return unknown ? CapCheckResult.UNKNOWN : CapCheckResult.WITHIN_CAP;
    }

    private static DropItemsCommand buildRemainderCommand(DropItemsCommand cmd, long[] failedByEntry) {
        int remainingEntries = 0;
        for (int i = 0; i < failedByEntry.length; i++) {
            if (failedByEntry[i] > 0L) {
                remainingEntries++;
            }
        }
        DropStack[] remStacks = new DropStack[remainingEntries];
        int k = 0;
        for (int i = 0; i < failedByEntry.length; i++) {
            long rem = failedByEntry[i];
            if (rem > 0L) {
                DropStack orig = cmd.stack(i);
                remStacks[k++] = new DropStack(orig.keyBits, orig.kind, orig.id28, orig.metaId, rem);
            }
        }
        return new DropItemsCommand(
                cmd.dim, cmd.velPacked, cmd.pos64, cmd.blockX, cmd.blockY, cmd.blockZ, remStacks);
    }

    private Object resolveStackSafe(long keyBits, int id28, int count, int metaId) {
        try {
            return itemResolver.resolveItemStack(keyBits, id28, count, metaId);
        } catch (Throwable t) {
            recordThrowable("HWA_DROP_RESOLVE_ERR", "ItemStackResolver.resolveItemStack", t);
            return null;
        }
    }

    private int readResolverMaxStackSize(Object stack) {
        try {
            int override = itemResolver.maxStackSize(stack);
            if (override > 0) {
                return override;
            }
        } catch (Throwable t) {
            recordThrowable("HWA_DROP_MAXSTACK_ERR", "ItemStackResolver.maxStackSize", t);
        }
        return 0;
    }

    private int readMaxStackSize(ServerHandles sh, Object stack) {
        int override = readResolverMaxStackSize(stack);
        if (override > 0) {
            return override;
        }
        if (sh.stackGetMaxStackSize != null) {
            try {
                int val = (int) sh.stackGetMaxStackSize.invoke(stack);
                if (val > 0) {
                    return val;
                }
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_MAXSTACK_ERR", "ItemStack.getMaxStackSize", t);
            }
        }
        return DEFAULT_MAX_STACK_SIZE;
    }

    private boolean setStackCount(ServerHandles sh, Object stack, int count) {
        if (sh.stackSetCount != null) {
            try {
                sh.stackSetCount.invoke(stack, count);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_SETCOUNT_ERR", "ItemStack.setCount", t);
                return false;
            }
        }
        return false;
    }

    private SingleSpawnResult spawnSingleItemEntity(
            ServerHandles sh, Object level, double x, double y, double z, Object stack, double[] vel) {
        try {
            Object entity = sh.itemEntityCtor.invoke(level, x, y, z, stack);
            if (entity == null) {
                diag.error("HWA_DROP_CTOR_NULL", "ItemEntity constructor returned null");
                return SingleSpawnResult.SPAWN_EXCEPTION;
            }
            applyDefaultPickupDelay(sh, entity);
            if (vel != null) {
                applyEntityVelocity(sh, entity, vel[0], vel[1], vel[2]);
            }
            boolean added = (boolean) sh.levelSpawnEntity.invoke(level, entity);
            if (added) {
                spawnedEntityCount.incrementAndGet();
                return SingleSpawnResult.SPAWN_OK;
            }
            diag.warn("HWA_DROP_SPAWN_FALSE", "Level spawn entity returned false");
            return SingleSpawnResult.SPAWN_REFUSED;
        } catch (Throwable t) {
            recordThrowable("HWA_DROP_SPAWN_ERR", "spawnSingleItemEntity", t);
            return SingleSpawnResult.SPAWN_EXCEPTION;
        }
    }

    private void applyDefaultPickupDelay(ServerHandles sh, Object entity) {
        if (sh.itemEntitySetDefaultPickup != null) {
            try {
                sh.itemEntitySetDefaultPickup.invoke(entity);
                return;
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_DELAY_ERR", "ItemEntity.setDefaultPickUpDelay", t);
            }
        }
        if (sh.itemEntitySetPickupDelay != null) {
            try {
                sh.itemEntitySetPickupDelay.invoke(entity, DEFAULT_PICKUP_DELAY_TICKS);
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_DELAY_ERR", "ItemEntity.setPickUpDelay", t);
            }
        }
    }

    private void applyEntityVelocity(ServerHandles sh, Object entity, double vx, double vy, double vz) {
        if (sh.entitySetDeltaMovement != null) {
            try {
                sh.entitySetDeltaMovement.invoke(entity, vx, vy, vz);
                return;
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_VEL_ERR", "Entity.setDeltaMovement", t);
                return;
            }
        }
        if (sh.entityMotionXSet != null && sh.entityMotionYSet != null && sh.entityMotionZSet != null) {
            try {
                sh.entityMotionXSet.invoke(entity, vx);
                sh.entityMotionYSet.invoke(entity, vy);
                sh.entityMotionZSet.invoke(entity, vz);
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_VEL_ERR", "Entity.motionXYZ", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // CMD_TELEPORT (4)
    // -------------------------------------------------------------------------

    /** Decodes, validates, and executes a {@link HostAbi#CMD_TELEPORT} command. */
    public boolean handleTeleport(Object server, int flags, byte[] payload, int offset, int length) {
        TeleportCommand cmd = decodeTeleport(flags, payload, offset, length);
        if (cmd == null) {
            diag.warn("HWA_TP_INVALID", "Rejected invalid or non-finite CMD_TELEPORT payload len=" + length);
            return false;
        }
        return handleTeleport(server, cmd);
    }

    /** Validates and executes a decoded {@link TeleportCommand}. */
    public boolean handleTeleport(Object server, TeleportCommand cmd) {
        if (server == null || cmd == null) {
            return false;
        }
        if (!Double.isFinite(cmd.x) || !Double.isFinite(cmd.y) || !Double.isFinite(cmd.z)
                || !Float.isFinite(cmd.yaw) || !Float.isFinite(cmd.pitch)) {
            diag.warn("HWA_TP_NON_FINITE", "Rejected CMD_TELEPORT with non-finite coordinates or rotation");
            return false;
        }
        float pitch = Math.max(-90.0f, Math.min(90.0f, cmd.pitch));
        ServerHandles sh = ensureServerHandles(server);
        if (sh == null) {
            return false;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            return teleport17(sh, server, cmd.x, cmd.y, cmd.z, cmd.dim, cmd.yaw, pitch, cmd.playerId);
        }
        return teleportModern(sh, server, cmd.x, cmd.y, cmd.z, cmd.dim, cmd.yaw, pitch, cmd.playerId);
    }

    private boolean teleportModern(
            ServerHandles sh,
            Object server,
            double x,
            double y,
            double z,
            int dim,
            float yaw,
            float pitch,
            int playerId) {
        Object player = findPlayer(sh, server, playerId);
        if (player == null) {
            diag.warn("HWA_TP_NO_PLAYER", "CMD_TELEPORT target player not found playerId=" + Integer.toUnsignedString(playerId));
            return false;
        }
        Object targetLevel = resolveServerLevel(sh, server, dim);
        Object currentLevel = invokeObj0(sh.entityLevel, player, "Entity.level");
        boolean sameDim = false;
        if (currentLevel != null) {
            if (currentLevel == targetLevel) {
                sameDim = true;
            } else {
                Integer curDim = readDimensionIdOrNull(sh, currentLevel);
                if (curDim != null && curDim.intValue() == dim) {
                    sameDim = true;
                }
            }
        }
        if (targetLevel == null && sameDim) {
            targetLevel = currentLevel;
        }
        if (!sameDim && targetLevel == null) {
            diag.warn("HWA_TP_NODIM", "CMD_TELEPORT target dimension not loaded dim=" + dim);
            return false;
        }

        boolean preferModern8 = mcVersion >= HostAbi.MC_26_1_2;
        if (targetLevel != null) {
            Boolean tpResult = preferModern8
                    ? tryInvokeTeleport8Then6(sh, player, targetLevel, x, y, z, yaw, pitch)
                    : tryInvokeTeleport6Then8(sh, player, targetLevel, x, y, z, yaw, pitch);
            if (tpResult != null) {
                if (tpResult.booleanValue()) {
                    zeroEntityMotion(sh, player);
                }
                return tpResult.booleanValue();
            }
        }

        if (!sameDim) {
            logOnceError("HWA_TP_CROSSDIM_UNBOUND",
                    "ServerPlayer.teleportTo unbound; cannot cross-dimension teleport to dim=" + dim);
            return false;
        }

        // Same-dimension fallbacks: ServerGamePacketListenerImpl.teleport then Entity.absMoveTo/snapTo/moveTo.
        Object conn = invokeObj0(sh.playerConnection, player, "ServerPlayer.connection");
        if (conn != null && sh.connTeleport != null) {
            try {
                sh.connTeleport.invoke(conn, x, y, z, yaw, pitch);
                if (sh.entitySetYHeadRot != null) {
                    sh.entitySetYHeadRot.invoke(player, yaw);
                }
                zeroEntityMotion(sh, player);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_TP_CONN_ERR", "ServerGamePacketListenerImpl.teleport", t);
                return false;
            }
        }
        if (sh.entityAbsMoveTo != null) {
            try {
                sh.entityAbsMoveTo.invoke(player, x, y, z, yaw, pitch);
                if (sh.entitySetYHeadRot != null) {
                    sh.entitySetYHeadRot.invoke(player, yaw);
                }
                zeroEntityMotion(sh, player);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_TP_ABSMOVE_ERR", "Entity.absMoveTo", t);
                return false;
            }
        }
        logOnceError("HWA_TP_UNBOUND", "No modern teleport method bound for mc=" + mcVersion);
        return false;
    }

    private Boolean tryInvokeTeleport6Then8(
            ServerHandles sh, Object player, Object level, double x, double y, double z, float yaw, float pitch) {
        if (sh.playerTeleport6 != null) {
            return invokeTeleport6(sh.playerTeleport6, player, level, x, y, z, yaw, pitch);
        }
        if (sh.playerTeleport8 != null) {
            return invokeTeleport8(sh.playerTeleport8, player, level, x, y, z, yaw, pitch);
        }
        return null;
    }

    private Boolean tryInvokeTeleport8Then6(
            ServerHandles sh, Object player, Object level, double x, double y, double z, float yaw, float pitch) {
        if (sh.playerTeleport8 != null) {
            return invokeTeleport8(sh.playerTeleport8, player, level, x, y, z, yaw, pitch);
        }
        if (sh.playerTeleport6 != null) {
            return invokeTeleport6(sh.playerTeleport6, player, level, x, y, z, yaw, pitch);
        }
        return null;
    }

    /**
     * Immediately snaps a singleplayer client {@code LocalPlayer} (and its previous-tick
     * interpolation fields {@code xo/yo/zo/xOld/yOld/zOld/yRotO/xRotO}) on the render thread
     * before the authoritative server {@link #handleTeleport} task runs, eliminating 20 Hz
     * Netty round-trip jitter and gravity sag during {@code camera_sweep} recordings.
     */
    public void snapClientPlayerImmediate(Object serverOrContext, Object clientPlayer, TeleportCommand cmd) {
        if (clientPlayer == null || cmd == null) {
            return;
        }
        if (!Double.isFinite(cmd.x) || !Double.isFinite(cmd.y) || !Double.isFinite(cmd.z)
                || !Float.isFinite(cmd.yaw) || !Float.isFinite(cmd.pitch)) {
            return;
        }
        ServerHandles sh = ensureServerHandles(serverOrContext != null ? serverOrContext : clientPlayer);
        if (sh == null || sh.entityAbsMoveTo == null) {
            return;
        }
        Object clientLevel = invokeObj0(sh.entityLevel, clientPlayer, "Entity.level");
        if (clientLevel != null) {
            Integer curDim = readDimensionIdOrNull(sh, clientLevel);
            if (curDim != null && curDim.intValue() != cmd.dim) {
                return;
            }
        }
        float pitch = Math.max(-90.0f, Math.min(90.0f, cmd.pitch));
        try {
            sh.entityAbsMoveTo.invoke(clientPlayer, cmd.x, cmd.y, cmd.z, cmd.yaw, pitch);
            if (sh.entitySetYHeadRot != null) {
                sh.entitySetYHeadRot.invoke(clientPlayer, cmd.yaw);
            }
            zeroEntityMotion(sh, clientPlayer);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private void zeroEntityMotion(ServerHandles sh, Object entity) {
        if (sh == null || entity == null) {
            return;
        }
        try {
            if (sh.entitySetDeltaMovement != null) {
                sh.entitySetDeltaMovement.invoke(entity, 0.0d, 0.0d, 0.0d);
            } else {
                if (sh.entityMotionXSet != null) {
                    sh.entityMotionXSet.invoke(entity, 0.0d);
                }
                if (sh.entityMotionYSet != null) {
                    sh.entityMotionYSet.invoke(entity, 0.0d);
                }
                if (sh.entityMotionZSet != null) {
                    sh.entityMotionZSet.invoke(entity, 0.0d);
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
        }
    }

    private Boolean invokeTeleport6(
            MethodHandle mh, Object player, Object level, double x, double y, double z, float yaw, float pitch) {
        try {
            mh.invoke(player, level, x, y, z, yaw, pitch);
            return Boolean.TRUE;
        } catch (Throwable t) {
            recordThrowable("HWA_TP_6_ERR", "ServerPlayer.teleportTo(6)", t);
            return Boolean.FALSE;
        }
    }

    private Boolean invokeTeleport8(
            MethodHandle mh, Object player, Object level, double x, double y, double z, float yaw, float pitch) {
        try {
            Set<Object> relative = Collections.emptySet();
            boolean ok = (boolean) mh.invoke(player, level, x, y, z, relative, yaw, pitch, false);
            return Boolean.valueOf(ok);
        } catch (Throwable t) {
            recordThrowable("HWA_TP_8_ERR", "ServerPlayer.teleportTo(8)", t);
            return Boolean.FALSE;
        }
    }

    private boolean teleport17(
            ServerHandles sh,
            Object server,
            double x,
            double y,
            double z,
            int dim,
            float yaw,
            float pitch,
            int playerId) {
        Object cfgMgr = invokeObj0(sh.serverGetPlayerList, server, "MinecraftServer.getConfigurationManager");
        if (cfgMgr == null) {
            diag.warn("HWA_TP_NO_CFG_17", "ServerConfigurationManager unavailable");
            return false;
        }
        Object player = findPlayerInManager(sh, cfgMgr, playerId);
        if (player == null) {
            diag.warn("HWA_TP_NO_PLAYER_17",
                    "CMD_TELEPORT target player not found playerId=" + Integer.toUnsignedString(playerId));
            return false;
        }
        Object curWorld = invokeObj0(sh.entityLevel, player, "Entity.worldObj");
        Integer curDim = curWorld != null ? readDimensionIdOrNull(sh, curWorld) : null;
        if (curDim != null && curDim.intValue() != dim) {
            if (sh.serverWorldForDim != null) {
                Object target = resolveServerLevel(sh, server, dim);
                if (target == null) {
                    diag.warn("HWA_TP_NODIM_17", "CMD_TELEPORT target dimension not loaded dim=" + dim);
                    return false;
                }
            }
            if (sh.cfgTransferDim == null) {
                logOnceError("HWA_TP_CROSSDIM_UNBOUND_17",
                        "ServerConfigurationManager.transferPlayerToDimension unbound");
                return false;
            }
            try {
                sh.cfgTransferDim.invoke(cfgMgr, player, dim);
            } catch (Throwable t) {
                recordThrowable("HWA_TP_XFER_17_ERR", "ServerConfigurationManager.transferPlayerToDimension", t);
                return false;
            }
        }
        Object netHandler = invokeObj0(sh.playerConnection, player, "EntityPlayerMP.playerNetServerHandler");
        if (netHandler != null && sh.connTeleport != null) {
            try {
                sh.connTeleport.invoke(netHandler, x, y, z, yaw, pitch);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_TP_NET_17_ERR", "NetHandlerPlayServer.setPlayerLocation", t);
                return false;
            }
        }
        if (sh.playerSetPosAndUpdate != null) {
            try {
                if (sh.entityYawSet != null) {
                    sh.entityYawSet.invoke(player, yaw);
                }
                if (sh.entityPitchSet != null) {
                    sh.entityPitchSet.invoke(player, pitch);
                }
                sh.playerSetPosAndUpdate.invoke(player, x, y, z);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_TP_POS_17_ERR", "EntityPlayerMP.setPositionAndUpdate", t);
                return false;
            }
        }
        logOnceError("HWA_TP_UNBOUND_17", "Neither setPlayerLocation nor setPositionAndUpdate is bound");
        return false;
    }

    // -------------------------------------------------------------------------
    // CMD_SYNTH_MOUSE (36)
    // -------------------------------------------------------------------------

    /** Decodes, validates, and dispatches a {@link HostAbi#CMD_SYNTH_MOUSE} command. */
    public boolean handleSynthMouse(Object minecraft, byte[] payload, int offset, int length) {
        SynthMouseCommand cmd = decodeSynthMouse(payload, offset, length);
        if (cmd == null) {
            diag.warn("HWA_MOUSE_INVALID", "Rejected invalid CMD_SYNTH_MOUSE payload len=" + length);
            return false;
        }
        return handleSynthMouse(minecraft, cmd, 0);
    }

    /** Dispatches a decoded {@link SynthMouseCommand} with zero modifier bits. */
    public boolean handleSynthMouse(Object minecraft, SynthMouseCommand cmd) {
        return handleSynthMouse(minecraft, cmd, 0);
    }

    /**
     * Dispatches a decoded {@link SynthMouseCommand} with explicit modifier bits masked to
     * {@link InputDpiNormalizer#MOD_MASK}.
     */
    public boolean handleSynthMouse(Object minecraft, SynthMouseCommand cmd, int mods) {
        if (minecraft == null || cmd == null) {
            return false;
        }
        if (!Float.isFinite(cmd.x) || !Float.isFinite(cmd.y)
                || cmd.button < MIN_BUTTON || cmd.button > MAX_BUTTON
                || cmd.action < MIN_ACTION || cmd.action > MAX_ACTION) {
            diag.warn("HWA_MOUSE_INVALID", "Rejected invalid SynthMouseCommand");
            return false;
        }
        if (dispatchingSyntheticMouse) {
            diag.warn("HWA_MOUSE_REENTRANT", "Rejected re-entrant CMD_SYNTH_MOUSE dispatch");
            return false;
        }
        ClientHandles ch = ensureClientHandles(minecraft);
        if (ch == null) {
            return false;
        }
        int safeMods = InputDpiNormalizer.maskKeyMods(mods);
        if (mcVersion == HostAbi.MC_1_7_10) {
            return dispatchSynthMouse17(ch, minecraft, cmd);
        }
        return dispatchSynthMouseModern(ch, minecraft, cmd, safeMods);
    }

    private boolean dispatchSynthMouseModern(
            ClientHandles ch, Object mc, SynthMouseCommand cmd, int mods) {
        Object window = invokeObj0(ch.mcGetWindow, mc, "Minecraft.getWindow");
        if (window == null) {
            diag.warn("HWA_MOUSE_NO_WINDOW", "Minecraft.getWindow returned null");
            return false;
        }
        long winHandle = this.windowHandleOverride;
        if (winHandle == 0L) {
            winHandle = readWindowHandle(ch, window);
        }
        if (winHandle == 0L) {
            diag.warn("HWA_MOUSE_NO_HANDLE", "Window handle is 0");
            return false;
        }
        Object mouseHandler = invokeObj0(ch.mcMouseHandler, mc, "Minecraft.mouseHandler");
        if (mouseHandler == null) {
            diag.warn("HWA_MOUSE_NO_HANDLER", "Minecraft.mouseHandler is null");
            return false;
        }

        double guiScale = readWindowGuiScale(ch, window);
        int fbW = readInt0(ch.winGetWidth, window, 0, "Window.getWidth");
        int fbH = readInt0(ch.winGetHeight, window, 0, "Window.getHeight");
        int winW = readInt0(ch.winGetScreenWidth, window, 0, "Window.getScreenWidth");
        int winH = readInt0(ch.winGetScreenHeight, window, 0, "Window.getScreenHeight");
        double dpiRatioX = (fbW > 0 && winW > 0) ? ((double) winW / (double) fbW) : 1.0;
        double dpiRatioY = (fbH > 0 && winH > 0) ? ((double) winH / (double) fbH) : 1.0;

        double wx;
        double wy;
        float guiX;
        float guiY;
        if (cmd.isFramebufferCoords()) {
            wx = (double) cmd.x * dpiRatioX;
            wy = (double) cmd.y * dpiRatioY;
            guiX = (float) ((double) cmd.x / guiScale);
            guiY = (float) ((double) cmd.y / guiScale);
        } else {
            wx = (double) cmd.x * guiScale * dpiRatioX;
            wy = (double) cmd.y * guiScale * dpiRatioY;
            guiX = cmd.x;
            guiY = cmd.y;
        }

        boolean isMove = cmd.action == HostAbi.SYNTH_MOUSE_ACTION_MOVE;
        boolean useButtonInfo = mcVersion >= HostAbi.MC_26_1_2;
        if (isMove) {
            if (ch.mouseOnMove == null) {
                logOnceError("HWA_MOUSE_MOVE_UNBOUND", "MouseHandler.onMove unbound");
                return false;
            }
        } else if (useButtonInfo) {
            if (ch.mouseOnButton == null || ch.mouseButtonInfoCtor == null) {
                logOnceError("HWA_MOUSE_BTN_UNBOUND_26",
                        "MouseHandler.onButton or MouseButtonInfo.<init> unbound");
                return false;
            }
        } else {
            if (ch.mouseOnPress == null) {
                logOnceError("HWA_MOUSE_PRESS_UNBOUND_21", "MouseHandler.onPress unbound");
                return false;
            }
        }

        int[] depth = SYNTH_MOUSE_DEPTH.get();
        dispatchingSyntheticMouse = true;
        depth[0]++;
        try {
            if (ch.mouseOnMove != null) {
                ch.mouseOnMove.invoke(mouseHandler, winHandle, wx, wy);
            }
            if (!isMove) {
                if (useButtonInfo) {
                    Object info = ch.mouseButtonInfoCtor.invoke(cmd.button, mods);
                    if (info == null) {
                        diag.error("HWA_MOUSE_INFO_NULL", "MouseButtonInfo constructor returned null");
                        return false;
                    }
                    ch.mouseOnButton.invoke(mouseHandler, winHandle, info, cmd.action);
                } else {
                    ch.mouseOnPress.invoke(mouseHandler, winHandle, cmd.button, cmd.action, mods);
                }
                updateButtonMask(cmd.button, cmd.action);
            }
            this.lastGuiMouseX = guiX;
            this.lastGuiMouseY = guiY;
            return true;
        } catch (Throwable t) {
            recordThrowable("HWA_MOUSE_DISPATCH_ERR", "dispatchSynthMouseModern", t);
            return false;
        } finally {
            depth[0]--;
            dispatchingSyntheticMouse = false;
        }
    }

    private boolean dispatchSynthMouse17(ClientHandles ch, Object mc, SynthMouseCommand cmd) {
        Object screen = invokeObj0(ch.mcCurrentScreen, mc, "Minecraft.currentScreen");
        if (screen == null) {
            return false;
        }
        int gx;
        int gy;
        if (cmd.isFramebufferCoords()) {
            int dispW = readInt0(ch.mcDisplayWidth, mc, 0, "Minecraft.displayWidth");
            int dispH = readInt0(ch.mcDisplayHeight, mc, 0, "Minecraft.displayHeight");
            int scrW = readInt0(ch.guiWidth, screen, 0, "GuiScreen.width");
            int scrH = readInt0(ch.guiHeight, screen, 0, "GuiScreen.height");
            if (dispW > 0 && scrW > 0 && dispH > 0 && scrH > 0) {
                gx = (int) Math.floor((double) cmd.x * (double) scrW / (double) dispW);
                gy = (int) Math.floor((double) cmd.y * (double) scrH / (double) dispH);
            } else {
                int rawScale = 0;
                Object settings = invokeObj0(ch.mcGameSettings, mc, "Minecraft.gameSettings");
                if (settings != null) {
                    rawScale = readInt0(ch.settingsGuiScale, settings, 0, "GameSettings.guiScale");
                }
                int scale = (dispW > 0 && dispH > 0)
                        ? InputDpiNormalizer.computeIntGuiScale(dispW, dispH, rawScale)
                        : Math.max(1, rawScale);
                gx = (int) Math.floor((double) cmd.x / (double) scale);
                gy = (int) Math.floor((double) cmd.y / (double) scale);
            }
        } else {
            gx = (int) Math.floor((double) cmd.x);
            gy = (int) Math.floor((double) cmd.y);
        }

        int action = cmd.action;
        if (action == HostAbi.SYNTH_MOUSE_ACTION_DOWN && ch.guiMouseClicked == null) {
            logOnceError("HWA_MOUSE_CLICK_UNBOUND_17", "GuiScreen.mouseClicked unbound");
            return false;
        }
        if (action == HostAbi.SYNTH_MOUSE_ACTION_UP && ch.guiMouseMovedOrUp == null) {
            logOnceError("HWA_MOUSE_UP_UNBOUND_17", "GuiScreen.mouseMovedOrUp unbound");
            return false;
        }

        int[] depth = SYNTH_MOUSE_DEPTH.get();
        dispatchingSyntheticMouse = true;
        depth[0]++;
        try {
            long now = clockMillis.getAsLong();
            if (action == HostAbi.SYNTH_MOUSE_ACTION_DOWN) {
                updateButtonMask(cmd.button, action);
                lastSynthPressedButton = cmd.button;
                lastSynthPressTimeMs = now;
                if (ch.guiEventButtonSet != null) {
                    ch.guiEventButtonSet.invoke(screen, cmd.button);
                }
                if (ch.guiLastMouseEventSet != null) {
                    ch.guiLastMouseEventSet.invoke(screen, now);
                }
                ch.guiMouseClicked.invoke(screen, gx, gy, cmd.button);
            } else if (action == HostAbi.SYNTH_MOUSE_ACTION_UP) {
                updateButtonMask(cmd.button, action);
                if (lastSynthPressedButton == cmd.button) {
                    lastSynthPressedButton = lowestSetButton(synthMouseButtonsMask);
                }
                if (ch.guiEventButtonSet != null) {
                    ch.guiEventButtonSet.invoke(screen, -1);
                }
                if (ch.guiLastMouseEventSet != null) {
                    ch.guiLastMouseEventSet.invoke(screen, now);
                }
                ch.guiMouseMovedOrUp.invoke(screen, gx, gy, cmd.button);
            } else {
                if (lastSynthPressedButton >= 0 && ch.guiMouseClickMove != null) {
                    long elapsed = Math.max(0L, now - lastSynthPressTimeMs);
                    ch.guiMouseClickMove.invoke(screen, gx, gy, lastSynthPressedButton, elapsed);
                } else if (ch.guiMouseMovedOrUp != null) {
                    ch.guiMouseMovedOrUp.invoke(screen, gx, gy, -1);
                }
            }
            this.lastGuiMouseX = (float) gx;
            this.lastGuiMouseY = (float) gy;
            return true;
        } catch (Throwable t) {
            recordThrowable("HWA_MOUSE_DISPATCH_17_ERR", "dispatchSynthMouse17", t);
            return false;
        } finally {
            depth[0]--;
            dispatchingSyntheticMouse = false;
        }
    }

    private void updateButtonMask(int button, int action) {
        if (action == HostAbi.SYNTH_MOUSE_ACTION_DOWN) {
            synthMouseButtonsMask |= (1 << button);
        } else if (action == HostAbi.SYNTH_MOUSE_ACTION_UP) {
            synthMouseButtonsMask &= ~(1 << button);
        }
    }

    private static int lowestSetButton(int mask) {
        for (int b = MIN_BUTTON; b <= MAX_BUTTON; b++) {
            if ((mask & (1 << b)) != 0) {
                return b;
            }
        }
        return -1;
    }

    // -------------------------------------------------------------------------
    // Chunk forcing (WorldWrite.chunk_force)
    // -------------------------------------------------------------------------

    /**
     * Executes a single {@link ChunkForceCommand} against {@code server} via
     * {@code ServerLevel.setChunkForced(cx, cz, force)} on {@code 1.21.1} and {@code 26.1.2}.
     *
     * <p>Returns {@code true} when the call succeeds (including when the chunk was already in the
     * requested forced state, where vanilla returns {@code false}). Returns {@code false} cleanly
     * when {@code server} or {@code cmd} is {@code null}, on {@code 1.7.10}, when the symbol is
     * unbound, when the dimension is not loaded, or when invocation throws a non-VM error.
     */
    public boolean executeChunkForce(Object server, ChunkForceCommand cmd) {
        if (server == null || cmd == null) {
            return false;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            logOnceWarn("HWA_CHUNK_FORCE_UNSUPPORTED",
                    "ServerLevel.setChunkForced is unavailable on Minecraft 1.7.10");
            return false;
        }
        ServerHandles sh = ensureServerHandles(server);
        if (sh.levelSetChunkForced == null) {
            logOnceWarn("HWA_CHUNK_FORCE_UNBOUND",
                    "ServerLevel.setChunkForced symbol unbound for mc=" + mcVersion);
            return false;
        }
        ChunkForceOutcome outcome = applyChunkForce(sh, server, cmd, true);
        return outcome == ChunkForceOutcome.APPLIED || outcome == ChunkForceOutcome.UNCHANGED;
    }

    /**
     * Enqueues a {@link ChunkForceCommand} for deferred execution, coalescing in place by
     * {@code (dim, cx, cz)} so toggling the same chunk overwrites its latest {@code force} flag
     * without consuming an extra slot. Rejects new distinct entries once
     * {@link #MAX_PENDING_CHUNK_FORCES} ({@code 4096}) distinct entries are queued (or in flight)
     * and logs a warning to {@link #diagnostics()}.
     */
    public boolean enqueueChunkForce(ChunkForceCommand cmd) {
        if (cmd == null) {
            diag.warn("HWA_CHUNK_FORCE_INVALID", "Rejected null ChunkForceCommand");
            return false;
        }
        ChunkForceKey key = new ChunkForceKey(cmd.dim, cmd.cx, cmd.cz);
        boolean full = false;
        int pendingNow = 0;
        int inFlightNow = 0;
        long totalOverflow = 0L;
        synchronized (chunkForceLock) {
            if (pendingChunkForces.containsKey(key) || inFlightChunkForces.containsKey(key)) {
                pendingChunkForces.put(key, cmd);
                return true;
            }
            pendingNow = pendingChunkForces.size();
            inFlightNow = inFlightChunkForces.size();
            if (distinctChunkForceCountLocked() >= MAX_PENDING_CHUNK_FORCES) {
                full = true;
                totalOverflow = pendingChunkForceOverflowCount.incrementAndGet();
            } else {
                pendingChunkForces.put(key, cmd);
            }
        }
        if (full) {
            warnChunkForceOverflowThrottled(
                    "queue_full", cmd.dim, cmd.cx, cmd.cz, 1, pendingNow, inFlightNow, totalOverflow);
            return false;
        }
        return true;
    }

    /**
     * Flushes coalesced pending chunk force requests against {@code server}. Entries targeting
     * currently unloaded dimensions are retained for a later flush; entries that throw a non-VM
     * exception or cannot execute because {@code ServerLevel.setChunkForced} is unavailable are
     * discarded. Concurrent flushes serialize per {@code (dim, cx, cz)} key without holding
     * {@code chunkForceLock} across server calls: keys already in flight stay pending and are
     * drained by the active owner once its current apply completes, so an older flush cannot
     * reverse a newer toggle while distinct keys still flush concurrently. A mid-flush
     * {@link #clearPendingChunkForces()} or {@link #onWorldUnload()} prevents requeuing, cancels
     * pre-clear deferred flush requests, and prevents the active flush from taking post-clear
     * follow-up entries against the previous server.
     *
     * @return number of queued chunk force requests applied without error.
     */
    public int flushPendingChunkForces(Object server) {
        if (server == null) {
            return 0;
        }
        List<ChunkForceKey> batchKeys;
        List<ChunkForceCommand> batch;
        long clearEpoch;
        synchronized (chunkForceLock) {
            if (pendingChunkForces.isEmpty()) {
                return 0;
            }
            long epoch = pendingChunkForceClearEpoch;
            int claimable = 0;
            for (ChunkForceKey key : pendingChunkForces.keySet()) {
                InFlightChunkForce inflight = inFlightChunkForces.get(key);
                if (inflight != null) {
                    inflight.flushRequested = true;
                    inflight.flushRequestedEpoch = epoch;
                } else {
                    claimable++;
                }
            }
            if (claimable == 0) {
                return 0;
            }
            batchKeys = new ArrayList<ChunkForceKey>(claimable);
            batch = new ArrayList<ChunkForceCommand>(claimable);
            boolean registeredAll = false;
            try {
                for (Map.Entry<ChunkForceKey, ChunkForceCommand> entry : pendingChunkForces.entrySet()) {
                    ChunkForceKey key = entry.getKey();
                    if (inFlightChunkForces.containsKey(key)) {
                        continue;
                    }
                    inFlightChunkForces.put(key, new InFlightChunkForce());
                    batchKeys.add(key);
                    batch.add(entry.getValue());
                }
                for (int i = 0; i < batchKeys.size(); i++) {
                    pendingChunkForces.remove(batchKeys.get(i));
                }
                clearEpoch = epoch;
                registeredAll = true;
            } finally {
                if (!registeredAll) {
                    for (int i = 0; i < batchKeys.size(); i++) {
                        inFlightChunkForces.remove(batchKeys.get(i));
                    }
                }
            }
        }
        int totalFlushed = 0;
        while (true) {
            int batchSize = batch.size();
            long passClearEpoch = clearEpoch;
            int processed = 0;
            boolean completedPass = false;
            boolean[] stillPending = null;
            int stillPendingCount = 0;
            int overflowCount = 0;
            int overflowDim = 0;
            int overflowCx = 0;
            int overflowCz = 0;
            int pendingAfterRequeue = 0;
            int inFlightAfterRequeue = 0;
            long totalOverflowAfterRequeue = 0L;
            List<ChunkForceKey> nextBatchKeys = null;
            List<ChunkForceCommand> nextBatch = null;
            long nextClearEpoch = passClearEpoch;
            try {
                if (mcVersion == HostAbi.MC_1_7_10) {
                    processed = batchSize;
                    logOnceWarn("HWA_CHUNK_FORCE_UNSUPPORTED",
                            "ServerLevel.setChunkForced is unavailable on Minecraft 1.7.10; discarded "
                                    + batchSize + " pending chunk force requests");
                } else {
                    ServerHandles sh = ensureServerHandles(server);
                    if (sh.levelSetChunkForced == null) {
                        processed = batchSize;
                        logOnceWarn("HWA_CHUNK_FORCE_UNBOUND",
                                "ServerLevel.setChunkForced symbol unbound for mc=" + mcVersion + "; discarded "
                                        + batchSize + " pending chunk force requests");
                    } else {
                        for (int i = 0; i < batchSize; i++) {
                            ChunkForceCommand cmd = batch.get(i);
                            ChunkForceOutcome outcome = applyChunkForce(sh, server, cmd, false);
                            if (outcome == ChunkForceOutcome.APPLIED || outcome == ChunkForceOutcome.UNCHANGED) {
                                totalFlushed++;
                                processed = i + 1;
                            } else if (outcome == ChunkForceOutcome.UNLOADED) {
                                if (stillPending == null) {
                                    stillPending = new boolean[batchSize];
                                }
                                stillPending[i] = true;
                                stillPendingCount++;
                                processed = i + 1;
                            } else {
                                processed = i + 1;
                            }
                        }
                    }
                }
                completedPass = true;
            } finally {
                synchronized (chunkForceLock) {
                    long curEpoch = pendingChunkForceClearEpoch;
                    boolean[] handedOff = null;
                    int nextCount = 0;
                    if (completedPass && passClearEpoch == curEpoch && !pendingChunkForces.isEmpty()) {
                        for (int i = 0; i < batchSize; i++) {
                            ChunkForceKey key = batchKeys.get(i);
                            InFlightChunkForce inflight = inFlightChunkForces.get(key);
                            if (inflight != null
                                    && inflight.flushRequested
                                    && inflight.flushRequestedEpoch == curEpoch
                                    && pendingChunkForces.containsKey(key)) {
                                nextCount++;
                            }
                        }
                    }
                    boolean preparedNext = false;
                    boolean committedNext = false;
                    try {
                        if (nextCount > 0) {
                            nextBatchKeys = new ArrayList<ChunkForceKey>(nextCount);
                            nextBatch = new ArrayList<ChunkForceCommand>(nextCount);
                            handedOff = new boolean[batchSize];
                            nextClearEpoch = curEpoch;
                            preparedNext = true;
                        }
                        for (int i = 0; i < batchSize; i++) {
                            ChunkForceKey key = batchKeys.get(i);
                            InFlightChunkForce inflight = inFlightChunkForces.get(key);
                            if (preparedNext
                                    && inflight != null
                                    && inflight.flushRequested
                                    && inflight.flushRequestedEpoch == curEpoch
                                    && pendingChunkForces.containsKey(key)) {
                                handedOff[i] = true;
                            } else {
                                inFlightChunkForces.remove(key);
                            }
                        }
                        if (curEpoch == passClearEpoch) {
                            int remainingUnprocessed = batchSize - processed;
                            int retainedCount = stillPendingCount + remainingUnprocessed;
                            if (retainedCount > 0) {
                                LinkedHashMap<ChunkForceKey, ChunkForceCommand> merged =
                                        new LinkedHashMap<ChunkForceKey, ChunkForceCommand>();
                                int maxNewDistinct =
                                        Math.max(0, MAX_PENDING_CHUNK_FORCES - distinctChunkForceCountLocked());
                                int addedDistinct = 0;
                                for (int i = 0; i < batchSize; i++) {
                                    if (i < processed && (stillPending == null || !stillPending[i])) {
                                        continue;
                                    }
                                    ChunkForceKey key = batchKeys.get(i);
                                    if ((handedOff != null && handedOff[i])
                                            || pendingChunkForces.containsKey(key)
                                            || merged.containsKey(key)) {
                                        continue;
                                    }
                                    ChunkForceCommand cmd = batch.get(i);
                                    if (addedDistinct < maxNewDistinct) {
                                        merged.put(key, cmd);
                                        addedDistinct++;
                                    } else {
                                        overflowDim = cmd.dim;
                                        overflowCx = cmd.cx;
                                        overflowCz = cmd.cz;
                                        totalOverflowAfterRequeue = pendingChunkForceOverflowCount.incrementAndGet();
                                        overflowCount++;
                                    }
                                }
                                if (!merged.isEmpty()) {
                                    merged.putAll(pendingChunkForces);
                                    pendingChunkForces.clear();
                                    pendingChunkForces.putAll(merged);
                                }
                                if (overflowCount > 0) {
                                    pendingAfterRequeue = pendingChunkForces.size();
                                    inFlightAfterRequeue = inFlightChunkForces.size();
                                }
                            }
                        }
                        if (preparedNext) {
                            for (int i = 0; i < batchSize; i++) {
                                if (!handedOff[i]) {
                                    continue;
                                }
                                ChunkForceKey key = batchKeys.get(i);
                                InFlightChunkForce inflight = inFlightChunkForces.get(key);
                                ChunkForceCommand nextCmd = pendingChunkForces.remove(key);
                                if (inflight != null && nextCmd != null) {
                                    inflight.flushRequested = false;
                                    inflight.flushRequestedEpoch = 0L;
                                    nextBatchKeys.add(key);
                                    nextBatch.add(nextCmd);
                                } else {
                                    inFlightChunkForces.remove(key);
                                }
                            }
                            committedNext = true;
                        }
                    } finally {
                        if (!committedNext) {
                            nextBatchKeys = null;
                            nextBatch = null;
                            for (int i = 0; i < batchSize; i++) {
                                inFlightChunkForces.remove(batchKeys.get(i));
                            }
                        }
                    }
                }
                if (overflowCount > 0) {
                    boolean warned = false;
                    try {
                        warnChunkForceOverflowThrottled(
                                "requeue_overflow",
                                overflowDim,
                                overflowCx,
                                overflowCz,
                                overflowCount,
                                pendingAfterRequeue,
                                inFlightAfterRequeue,
                                totalOverflowAfterRequeue);
                        warned = true;
                    } finally {
                        if (!warned && nextBatchKeys != null && !nextBatchKeys.isEmpty()) {
                            synchronized (chunkForceLock) {
                                for (int i = 0; i < nextBatchKeys.size(); i++) {
                                    inFlightChunkForces.remove(nextBatchKeys.get(i));
                                }
                                for (int i = 0; i < nextBatchKeys.size(); i++) {
                                    ChunkForceKey key = nextBatchKeys.get(i);
                                    if (!pendingChunkForces.containsKey(key)) {
                                        pendingChunkForces.put(key, nextBatch.get(i));
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (nextBatchKeys == null || nextBatchKeys.isEmpty()) {
                return totalFlushed;
            }
            batchKeys = nextBatchKeys;
            batch = nextBatch;
            clearEpoch = nextClearEpoch;
        }
    }

    private ChunkForceOutcome applyChunkForce(
            ServerHandles sh, Object server, ChunkForceCommand cmd, boolean warnOnUnloaded) {
        Object level = resolveServerLevel(sh, server, cmd.dim);
        if (level == null) {
            if (warnOnUnloaded) {
                diag.warn("HWA_CHUNK_FORCE_NODIM",
                        "Chunk force target dimension not loaded dim=" + cmd.dim
                                + " cx=" + cmd.cx + " cz=" + cmd.cz);
            }
            return ChunkForceOutcome.UNLOADED;
        }
        try {
            boolean changed = (boolean) sh.levelSetChunkForced.invoke(level, cmd.cx, cmd.cz, cmd.force);
            return changed ? ChunkForceOutcome.APPLIED : ChunkForceOutcome.UNCHANGED;
        } catch (Throwable t) {
            recordThrowable("HWA_CHUNK_FORCE_ERR", "ServerLevel.setChunkForced", t);
            return ChunkForceOutcome.EXCEPTION;
        }
    }

    private void warnChunkForceOverflowThrottled(
            String reason,
            int dim,
            int cx,
            int cz,
            int needed,
            int pendingNow,
            int inFlightNow,
            long totalOverflow) {
        long nowMs = readClockMillisSafe();
        String msg = null;
        synchronized (chunkForceOverflowWarnLock) {
            long elapsed = nowMs - lastChunkForceOverflowWarnMs;
            if (hasLoggedChunkForceOverflowWarn && elapsed >= 0L && elapsed < OVERFLOW_WARN_INTERVAL_MS) {
                suppressedChunkForceOverflowWarns++;
            } else {
                long suppressed = suppressedChunkForceOverflowWarns;
                suppressedChunkForceOverflowWarns = 0L;
                lastChunkForceOverflowWarnMs = nowMs;
                hasLoggedChunkForceOverflowWarn = true;
                msg = "Rejected chunk force reason=" + reason
                        + " dim=" + dim
                        + " cx=" + cx
                        + " cz=" + cz
                        + " needed=" + needed
                        + " pending=" + pendingNow
                        + " inFlight=" + inFlightNow
                        + " cap=" + MAX_PENDING_CHUNK_FORCES
                        + " droppedTotal=" + totalOverflow
                        + " suppressed=" + suppressed;
            }
        }
        if (msg != null) {
            diag.warn("HWA_CHUNK_FORCE_QUEUE_FULL", msg);
        }
    }

    // -------------------------------------------------------------------------
    // Entity lifecycle (CMD_ENTITY_SPAWN=16, CMD_ENTITY_DESPAWN=17, CMD_ENTITY_SYNC=18)
    // -------------------------------------------------------------------------

    /**
     * Spawns an entity described by {@code cmd} into the resolved server dimension using
     * {@code EntityType.create(Level)} ({@code 1.21.1}) or
     * {@code EntityType.create(Level, EntitySpawnReason)} ({@code 26.1.2}, passing
     * {@code EntitySpawnReason.COMMAND} or {@code EVENT}), moves it to {@code (x, y, z, yaw, pitch)},
     * and adds it via {@code ServerLevel.addFreshEntity(entity)}.
     *
     * <p>When {@code cmd.entityId} carries a non-zero upper 32-bit generation (a runtime
     * generational {@code EntityId}), the assigned Minecraft entity id is recorded in a bounded
     * table cleared on {@link #onWorldUnload()} so subsequent {@link #executeEntityDespawn} calls
     * resolve the exact spawned entity without truncating the 64-bit id.
     *
     * @return the assigned positive Minecraft entity id ({@code > 0}), or {@code -1} on failure or refusal.
     */
    public int executeEntitySpawn(Object server, EntitySpawnCommand cmd, EntityTypeResolver typeResolver) {
        if (server == null || cmd == null || typeResolver == null) {
            return -1;
        }
        if (cmd.defId == 0) {
            diag.warn("HWA_ENTITY_TYPE_UNKNOWN", "Rejected CMD_ENTITY_SPAWN with reserved wire defId=0");
            return -1;
        }
        if (!isValidEntityCoords(cmd.x, cmd.y, cmd.z)
                || !Float.isFinite(cmd.yaw)
                || !Float.isFinite(cmd.pitch)) {
            diag.warn("HWA_ENTITY_SPAWN_INVALID",
                    "Rejected CMD_ENTITY_SPAWN with non-finite or out-of-bounds transform defId="
                            + Integer.toUnsignedString(cmd.defId));
            return -1;
        }
        ServerHandles sh = ensureServerHandles(server);
        if (!canCreateEntity(sh)) {
            logOnceWarn("HWA_ENTITY_SPAWN_UNBOUND",
                    "EntityType.create symbol unavailable for mc=" + mcVersion);
            return -1;
        }
        if (sh.entityMoveTo == null && sh.entitySetPos == null) {
            logOnceWarn("HWA_ENTITY_SPAWN_UNBOUND",
                    "Entity positioning symbol (moveTo/snapTo/setPos) unbound for mc=" + mcVersion);
            return -1;
        }
        if (sh.levelSpawnEntity == null || sh.entityGetId == null) {
            logOnceWarn("HWA_ENTITY_SPAWN_UNBOUND",
                    "ServerLevel.addFreshEntity or Entity.getId unbound for mc=" + mcVersion);
            return -1;
        }
        Object level = resolveServerLevel(sh, server, cmd.dim);
        if (level == null) {
            diag.warn("HWA_ENTITY_SPAWN_NODIM",
                    "CMD_ENTITY_SPAWN target dimension not loaded dim=" + cmd.dim
                            + " defId=" + Integer.toUnsignedString(cmd.defId));
            return -1;
        }
        Object entityType;
        try {
            entityType = typeResolver.resolveEntityType(cmd.defId);
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_TYPE_ERR", "EntityTypeResolver.resolveEntityType", t);
            return -1;
        }
        if (entityType == null) {
            diag.warn("HWA_ENTITY_TYPE_UNKNOWN",
                    "Unknown entity defId=" + Integer.toUnsignedString(cmd.defId));
            return -1;
        }
        Object entity = createEntityInstance(sh, entityType, level);
        if (entity == null) {
            return -1;
        }
        float pitch = clampEntityPitch(cmd.pitch);
        if (!positionEntityOnSpawn(sh, entity, cmd.x, cmd.y, cmd.z, cmd.yaw, pitch)) {
            return -1;
        }
        boolean added;
        try {
            added = (boolean) sh.levelSpawnEntity.invoke(level, entity);
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_SPAWN_ERR", "ServerLevel.addFreshEntity", t);
            return -1;
        }
        if (!added) {
            diag.warn("HWA_ENTITY_SPAWN_FALSE",
                    "ServerLevel.addFreshEntity returned false defId="
                            + Integer.toUnsignedString(cmd.defId) + " dim=" + cmd.dim);
            return -1;
        }
        int assignedId = readInt0(sh.entityGetId, entity, -1, "Entity.getId");
        if (assignedId <= 0) {
            diag.warn("HWA_ENTITY_ID_INVALID",
                    "Spawned entity returned non-positive id=" + assignedId
                            + " defId=" + Integer.toUnsignedString(cmd.defId));
            return -1;
        }
        if ((cmd.entityId >>> 32) != 0L) {
            recordTrackedEntityId(cmd.entityId, assignedId);
        }
        return assignedId;
    }

    /**
     * Despawns the entity referenced by {@code cmd} across loaded server levels by invoking
     * {@code ServerLevel.getEntity(int)} plus {@code Entity.discard()} on {@code 1.21.1}/{@code 26.1.2},
     * or {@code World.getEntityByID(int)} plus {@code Entity.setDead()} on {@code 1.7.10}.
     *
     * <p>When {@code cmd.entityId} has a zero upper 32-bit word it is treated as a positive Minecraft
     * entity id ({@code 1..Integer.MAX_VALUE}). When the upper 32-bit generation is non-zero it is
     * looked up in the table recorded by {@link #executeEntitySpawn} and fails closed if absent.
     */
    public boolean executeEntityDespawn(Object server, EntityDespawnCommand cmd) {
        if (server == null || cmd == null) {
            return false;
        }
        if (cmd.entityId == 0L) {
            diag.warn("HWA_ENTITY_DESPAWN_INVALID", "Rejected CMD_ENTITY_DESPAWN with null entityId=0");
            return false;
        }
        int mcId;
        boolean generational = (cmd.entityId >>> 32) != 0L;
        if (!generational) {
            if (cmd.entityId > Integer.MAX_VALUE) {
                diag.warn("HWA_ENTITY_DESPAWN_INVALID",
                        "Rejected CMD_ENTITY_DESPAWN with out-of-range entityId="
                                + Long.toUnsignedString(cmd.entityId));
                return false;
            }
            mcId = (int) cmd.entityId;
        } else {
            Integer mapped = lookupTrackedEntityId(cmd.entityId);
            if (mapped == null) {
                diag.warn("HWA_ENTITY_DESPAWN_UNKNOWN",
                        "Unknown generational entityId=0x" + Long.toHexString(cmd.entityId));
                return false;
            }
            mcId = mapped.intValue();
        }
        ServerHandles sh = ensureServerHandles(server);
        if (sh.levelGetEntity == null || sh.entityDiscard == null) {
            logOnceWarn("HWA_ENTITY_DESPAWN_UNBOUND",
                    "Entity lookup or discard symbol unbound for mc=" + mcVersion);
            return false;
        }
        Object entity = findEntityById(sh, server, mcId);
        if (entity == null) {
            if (generational) {
                removeTrackedEntityId(cmd.entityId, mcId);
            }
            return false;
        }
        try {
            sh.entityDiscard.invoke(entity);
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_DESPAWN_ERR",
                    mcVersion == HostAbi.MC_1_7_10 ? "Entity.setDead" : "Entity.discard", t);
            return false;
        }
        if (generational) {
            removeTrackedEntityId(cmd.entityId, mcId);
        } else {
            removeTrackedMcEntityId(mcId);
        }
        return true;
    }

    /**
     * Applies flagged position, velocity, and rotation updates from {@code cmd} to the live entity
     * matching {@code cmd.entityId} across loaded server levels. Returns {@code false} cleanly when
     * {@code server} or {@code cmd} is {@code null}, the payload is invalid, required symbols are
     * unbound, the entity is not found, or a non-VM invocation error occurs.
     */
    public boolean executeEntitySync(Object server, EntitySyncCommand cmd) {
        if (server == null || cmd == null) {
            return false;
        }
        if (cmd.entityId <= 0 || (cmd.dirtyMask & ~ENTITY_SYNC_SUPPORTED_MASK) != 0) {
            diag.warn("HWA_ENTITY_SYNC_INVALID",
                    "Rejected CMD_ENTITY_SYNC entityId=" + cmd.entityId
                            + " mask=0x" + Integer.toHexString(cmd.dirtyMask));
            return false;
        }
        boolean hasPos = cmd.hasPosition();
        boolean hasVel = cmd.hasVelocity();
        boolean hasRot = cmd.hasRotation();
        if ((hasPos && !isValidEntityCoords(cmd.x, cmd.y, cmd.z))
                || (hasVel && !isValidEntityVelocity(cmd.vx, cmd.vy, cmd.vz))
                || (hasRot && (!Float.isFinite(cmd.yaw) || !Float.isFinite(cmd.pitch)))) {
            diag.warn("HWA_ENTITY_SYNC_INVALID",
                    "Rejected CMD_ENTITY_SYNC with non-finite or out-of-bounds field entityId=" + cmd.entityId);
            return false;
        }
        ServerHandles sh = ensureServerHandles(server);
        if (sh.levelGetEntity == null) {
            logOnceWarn("HWA_ENTITY_GET_UNBOUND", "Entity lookup symbol unbound for mc=" + mcVersion);
            return false;
        }
        if (!canApplyEntitySync(sh, hasPos, hasVel, hasRot)) {
            logOnceWarn("HWA_ENTITY_SYNC_UNBOUND",
                    "Required entity sync symbol unbound for mc=" + mcVersion
                            + " mask=0x" + Integer.toHexString(cmd.dirtyMask));
            return false;
        }
        Object entity = findEntityById(sh, server, cmd.entityId);
        if (entity == null) {
            return false;
        }
        float pitch = hasRot ? clampEntityPitch(cmd.pitch) : 0.0f;
        if (hasPos && hasRot) {
            if (!applyEntityPosAndRot(sh, entity, cmd.x, cmd.y, cmd.z, cmd.yaw, pitch)) {
                return false;
            }
        } else if (hasPos) {
            if (!applyEntityPositionOnly(sh, entity, cmd.x, cmd.y, cmd.z)) {
                return false;
            }
        } else if (hasRot) {
            if (!applyEntityRotationOnly(sh, entity, cmd.yaw, pitch)) {
                return false;
            }
        }
        if (hasVel) {
            if (!applyEntityVelocityStrict(sh, entity, cmd.vx, cmd.vy, cmd.vz)) {
                return false;
            }
        }
        return true;
    }

    private boolean canCreateEntity(ServerHandles sh) {
        if (mcVersion == HostAbi.MC_1_7_10) {
            return false;
        }
        boolean has1 = sh.entityTypeCreate1 != null;
        boolean has2 = sh.entityTypeCreate2 != null && sh.entitySpawnReason != null;
        return has1 || has2;
    }

    private Object createEntityInstance(ServerHandles sh, Object entityType, Object level) {
        boolean prefer2 = mcVersion >= HostAbi.MC_26_1_2;
        if (prefer2) {
            if (sh.entityTypeCreate2 != null && sh.entitySpawnReason != null) {
                return invokeCreateEntity2(sh, entityType, level);
            }
            if (sh.entityTypeCreate1 != null) {
                return invokeCreateEntity1(sh, entityType, level);
            }
        } else {
            if (sh.entityTypeCreate1 != null) {
                return invokeCreateEntity1(sh, entityType, level);
            }
            if (sh.entityTypeCreate2 != null && sh.entitySpawnReason != null) {
                return invokeCreateEntity2(sh, entityType, level);
            }
        }
        return null;
    }

    private Object invokeCreateEntity1(ServerHandles sh, Object entityType, Object level) {
        try {
            Object created = sh.entityTypeCreate1.invoke(entityType, level);
            if (created == null) {
                diag.warn("HWA_ENTITY_CREATE_NULL", "EntityType.create(Level) returned null");
            }
            return created;
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_CREATE_ERR", "EntityType.create(Level)", t);
            return null;
        }
    }

    private Object invokeCreateEntity2(ServerHandles sh, Object entityType, Object level) {
        try {
            Object created = sh.entityTypeCreate2.invoke(entityType, level, sh.entitySpawnReason);
            if (created == null) {
                diag.warn("HWA_ENTITY_CREATE_NULL", "EntityType.create(Level, EntitySpawnReason) returned null");
            }
            return created;
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_CREATE_ERR", "EntityType.create(Level, EntitySpawnReason)", t);
            return null;
        }
    }

    private boolean positionEntityOnSpawn(
            ServerHandles sh, Object entity, double x, double y, double z, float yaw, float pitch) {
        if (sh.entityMoveTo != null) {
            try {
                sh.entityMoveTo.invoke(entity, x, y, z, yaw, pitch);
                if (sh.entitySetYHeadRot != null) {
                    sh.entitySetYHeadRot.invoke(entity, yaw);
                }
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_MOVE_ERR", "Entity.moveTo", t);
                return false;
            }
        }
        if (sh.entitySetPos != null) {
            try {
                sh.entitySetPos.invoke(entity, x, y, z);
                if (sh.entityYawSet != null) {
                    sh.entityYawSet.invoke(entity, yaw);
                }
                if (sh.entityPitchSet != null) {
                    sh.entityPitchSet.invoke(entity, pitch);
                }
                if (sh.entitySetYHeadRot != null) {
                    sh.entitySetYHeadRot.invoke(entity, yaw);
                }
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_MOVE_ERR", "Entity.setPos", t);
                return false;
            }
        }
        return false;
    }

    private boolean canApplyEntitySync(ServerHandles sh, boolean hasPos, boolean hasVel, boolean hasRot) {
        boolean hasPosField17 = sh.entityPosXSet != null && sh.entityPosYSet != null && sh.entityPosZSet != null;
        boolean hasPosOnly = sh.entitySetPos != null || sh.entityMoveTo != null || hasPosField17;
        boolean hasRotOnly = sh.entityYawSet != null && sh.entityPitchSet != null;
        if (hasPos && hasRot) {
            if (sh.entityMoveTo == null && !(hasPosOnly && hasRotOnly)) {
                return false;
            }
        } else if (hasPos && !hasPosOnly) {
            return false;
        } else if (hasRot && !hasRotOnly) {
            return false;
        }
        if (hasVel) {
            boolean hasVelModern = sh.entitySetDeltaMovement != null;
            boolean hasVel17 = sh.entityMotionXSet != null && sh.entityMotionYSet != null && sh.entityMotionZSet != null;
            if (!hasVelModern && !hasVel17) {
                return false;
            }
        }
        return true;
    }

    private boolean applyEntityPosAndRot(
            ServerHandles sh, Object entity, double x, double y, double z, float yaw, float pitch) {
        if (sh.entityMoveTo != null) {
            try {
                sh.entityMoveTo.invoke(entity, x, y, z, yaw, pitch);
                if (sh.entitySetYHeadRot != null) {
                    sh.entitySetYHeadRot.invoke(entity, yaw);
                }
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.moveTo", t);
                return false;
            }
        }
        return applyEntityPositionOnly(sh, entity, x, y, z) && applyEntityRotationOnly(sh, entity, yaw, pitch);
    }

    private boolean applyEntityPositionOnly(ServerHandles sh, Object entity, double x, double y, double z) {
        if (sh.entitySetPos != null) {
            try {
                sh.entitySetPos.invoke(entity, x, y, z);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.setPos", t);
                return false;
            }
        }
        if (sh.entityMoveTo != null) {
            float curYaw = readFloat0(sh.entityGetYRot, entity, 0.0f, "Entity.getYRot");
            if (!Float.isFinite(curYaw)) {
                curYaw = 0.0f;
            }
            float curPitch = clampEntityPitch(readFloat0(sh.entityGetXRot, entity, 0.0f, "Entity.getXRot"));
            try {
                sh.entityMoveTo.invoke(entity, x, y, z, curYaw, curPitch);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.moveTo", t);
                return false;
            }
        }
        if (sh.entityPosXSet != null && sh.entityPosYSet != null && sh.entityPosZSet != null) {
            try {
                sh.entityPosXSet.invoke(entity, x);
                sh.entityPosYSet.invoke(entity, y);
                sh.entityPosZSet.invoke(entity, z);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.posXYZ", t);
                return false;
            }
        }
        return false;
    }

    private boolean applyEntityRotationOnly(ServerHandles sh, Object entity, float yaw, float pitch) {
        if (sh.entityYawSet == null || sh.entityPitchSet == null) {
            return false;
        }
        try {
            sh.entityYawSet.invoke(entity, yaw);
            sh.entityPitchSet.invoke(entity, pitch);
            if (sh.entitySetYHeadRot != null) {
                sh.entitySetYHeadRot.invoke(entity, yaw);
            }
            return true;
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.setRot", t);
            return false;
        }
    }

    private boolean applyEntityVelocityStrict(ServerHandles sh, Object entity, double vx, double vy, double vz) {
        if (sh.entitySetDeltaMovement != null) {
            try {
                sh.entitySetDeltaMovement.invoke(entity, vx, vy, vz);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.setDeltaMovement", t);
                return false;
            }
        }
        if (sh.entityMotionXSet != null && sh.entityMotionYSet != null && sh.entityMotionZSet != null) {
            try {
                sh.entityMotionXSet.invoke(entity, vx);
                sh.entityMotionYSet.invoke(entity, vy);
                sh.entityMotionZSet.invoke(entity, vz);
                return true;
            } catch (Throwable t) {
                recordThrowable("HWA_ENTITY_SYNC_ERR", "Entity.motionXYZ", t);
                return false;
            }
        }
        return false;
    }

    private Object findEntityById(ServerHandles sh, Object server, int mcEntityId) {
        if (sh == null || server == null || sh.levelGetEntity == null || mcEntityId <= 0) {
            return null;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            Object arr = invokeObj0(sh.serverWorldServers, server, "MinecraftServer.worldServers");
            if (arr != null && arr.getClass().isArray()) {
                int n = Array.getLength(arr);
                for (int i = 0; i < n; i++) {
                    Object found = invokeGetEntity(sh.levelGetEntity, Array.get(arr, i), mcEntityId);
                    if (found != null) {
                        return found;
                    }
                }
                return null;
            }
            if (sh.serverWorldForDim != null) {
                int[] dims = { 0, -1, 1 };
                for (int i = 0; i < dims.length; i++) {
                    try {
                        Object w = sh.serverWorldForDim.invoke(server, dims[i]);
                        Object found = invokeGetEntity(sh.levelGetEntity, w, mcEntityId);
                        if (found != null) {
                            return found;
                        }
                    } catch (Throwable t) {
                        recordThrowable("HWA_LEVEL_17_ERR", "MinecraftServer.worldServerForDimension", t);
                    }
                }
            }
            return null;
        }
        Object all = invokeObj0(sh.serverGetAllLevels, server, "MinecraftServer.getAllLevels");
        if (all instanceof Iterable<?>) {
            for (Object lvl : (Iterable<?>) all) {
                Object found = invokeGetEntity(sh.levelGetEntity, lvl, mcEntityId);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        int[] dims = { 0, -1, 1 };
        for (int i = 0; i < dims.length; i++) {
            Object lvl = resolveServerLevel(sh, server, dims[i]);
            Object found = invokeGetEntity(sh.levelGetEntity, lvl, mcEntityId);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private Object invokeGetEntity(MethodHandle mh, Object level, int mcEntityId) {
        if (mh == null || level == null) {
            return null;
        }
        try {
            return mh.invoke(level, mcEntityId);
        } catch (Throwable t) {
            recordThrowable("HWA_ENTITY_GET_ERR",
                    mcVersion == HostAbi.MC_1_7_10 ? "World.getEntityByID" : "ServerLevel.getEntity", t);
            return null;
        }
    }

    private void recordTrackedEntityId(long wireEntityId, int mcEntityId) {
        Long wireKey = Long.valueOf(wireEntityId);
        Integer mcKey = Integer.valueOf(mcEntityId);
        synchronized (entityIdLock) {
            Long prevWire = trackedMcToWire.remove(mcKey);
            if (prevWire != null && !prevWire.equals(wireKey)) {
                trackedWireToMc.remove(prevWire);
            }
            Integer prevMc = trackedWireToMc.remove(wireKey);
            if (prevMc != null && !prevMc.equals(mcKey)) {
                trackedMcToWire.remove(prevMc);
            }
            while (trackedWireToMc.size() >= MAX_TRACKED_ENTITY_IDS) {
                Map.Entry<Long, Integer> eldest = trackedWireToMc.entrySet().iterator().next();
                trackedWireToMc.remove(eldest.getKey());
                trackedMcToWire.remove(eldest.getValue());
            }
            trackedWireToMc.put(wireKey, mcKey);
            trackedMcToWire.put(mcKey, wireKey);
        }
    }

    private Integer lookupTrackedEntityId(long wireEntityId) {
        synchronized (entityIdLock) {
            return trackedWireToMc.get(Long.valueOf(wireEntityId));
        }
    }

    private void removeTrackedEntityId(long wireEntityId, int mcEntityId) {
        synchronized (entityIdLock) {
            trackedWireToMc.remove(Long.valueOf(wireEntityId));
            trackedMcToWire.remove(Integer.valueOf(mcEntityId));
        }
    }

    private void removeTrackedMcEntityId(int mcEntityId) {
        synchronized (entityIdLock) {
            Long wireKey = trackedMcToWire.remove(Integer.valueOf(mcEntityId));
            if (wireKey != null) {
                trackedWireToMc.remove(wireKey);
            }
        }
    }

    private void clearTrackedEntityIds() {
        synchronized (entityIdLock) {
            trackedWireToMc.clear();
            trackedMcToWire.clear();
        }
    }

    private static int expectedEntitySyncBytes(int mask) {
        if ((mask & ~ENTITY_SYNC_SUPPORTED_MASK) != 0) {
            return -1;
        }
        int total = CMD_ENTITY_SYNC_MIN_BYTES;
        if ((mask & ENTITY_SYNC_DIRTY_POS) != 0) {
            total += ENTITY_SYNC_POS_BYTES;
        }
        if ((mask & ENTITY_SYNC_DIRTY_VEL) != 0) {
            total += ENTITY_SYNC_VEL_BYTES;
        }
        if ((mask & ENTITY_SYNC_DIRTY_ROT) != 0) {
            total += ENTITY_SYNC_ROT_BYTES;
        }
        return total;
    }

    private static boolean isValidEntityCoords(double x, double y, double z) {
        return Double.isFinite(x)
                && Double.isFinite(y)
                && Double.isFinite(z)
                && Math.abs(x) <= MAX_ENTITY_HORIZONTAL_COORD
                && Math.abs(z) <= MAX_ENTITY_HORIZONTAL_COORD
                && Math.abs(y) <= MAX_ENTITY_VERTICAL_COORD;
    }

    private static boolean isValidEntityVelocity(float vx, float vy, float vz) {
        return Float.isFinite(vx)
                && Float.isFinite(vy)
                && Float.isFinite(vz)
                && Math.abs(vx) <= MAX_ENTITY_VELOCITY
                && Math.abs(vy) <= MAX_ENTITY_VELOCITY
                && Math.abs(vz) <= MAX_ENTITY_VELOCITY;
    }

    private static float clampEntityPitch(float pitch) {
        if (!Float.isFinite(pitch)) {
            return 0.0f;
        }
        return Math.max(-90.0f, Math.min(90.0f, pitch));
    }

    // -------------------------------------------------------------------------
    // World & player lookup helpers
    // -------------------------------------------------------------------------

    private Object resolveServerLevel(ServerHandles sh, Object server, int dim) {
        if (sh == null || server == null) {
            return null;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            if (sh.serverWorldForDim != null) {
                try {
                    Object w = sh.serverWorldForDim.invoke(server, dim);
                    if (w != null) {
                        return w;
                    }
                } catch (Throwable t) {
                    recordThrowable("HWA_LEVEL_17_ERR", "MinecraftServer.worldServerForDimension", t);
                }
            }
            Object arr = invokeObj0(sh.serverWorldServers, server, "MinecraftServer.worldServers");
            if (arr != null && arr.getClass().isArray()) {
                int n = Array.getLength(arr);
                for (int i = 0; i < n; i++) {
                    Object w = Array.get(arr, i);
                    Integer d = w != null ? readDimensionIdOrNull(sh, w) : null;
                    if (d != null && d.intValue() == dim) {
                        return w;
                    }
                }
            }
            return null;
        }

        if (dim == 0 && sh.serverOverworld != null) {
            Object ow = invokeObj0(sh.serverOverworld, server, "MinecraftServer.overworld");
            if (ow != null) {
                return ow;
            }
        }
        if (sh.serverGetLevel != null) {
            Object key = dim == 0 ? sh.levelKeyOverworld
                    : (dim == -1 ? sh.levelKeyNether : (dim == 1 ? sh.levelKeyEnd : null));
            if (key != null) {
                try {
                    Object lvl = sh.serverGetLevel.invoke(server, key);
                    if (lvl != null) {
                        return lvl;
                    }
                } catch (Throwable t) {
                    recordThrowable("HWA_LEVEL_GET_ERR", "MinecraftServer.getLevel", t);
                }
            }
        }
        Object all = invokeObj0(sh.serverGetAllLevels, server, "MinecraftServer.getAllLevels");
        if (all instanceof Iterable<?>) {
            for (Object lvl : (Iterable<?>) all) {
                if (lvl == null) {
                    continue;
                }
                Integer d = readDimensionIdOrNull(sh, lvl);
                if (d != null && d.intValue() == dim) {
                    return lvl;
                }
            }
        }
        return null;
    }

    /**
     * Probes whether the chunk containing {@code (blockX, blockZ)} is currently loaded on
     * {@code level} without triggering chunk loading or generation. Fails closed
     * ({@link ChunkLoadState#UNLOADED}) when a bound probe returns a null chunk source (without a
     * fallback {@code hasChunk} handle) or throws. Returns {@link ChunkLoadState#UNKNOWN} when no
     * optional chunk-query symbol is bound in the active {@link SymbolTable}.
     */
    private ChunkLoadState probeChunkLoaded(ServerHandles sh, Object level, int blockX, int blockZ) {
        if (sh == null || level == null) {
            return ChunkLoadState.UNLOADED;
        }
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        if (sh.levelGetChunkSource != null
                && (sh.chunkSourceGetChunkNow != null || sh.chunkSourceHasChunk != null)) {
            try {
                Object cs = sh.levelGetChunkSource.invoke(level);
                if (cs != null) {
                    if (sh.chunkSourceGetChunkNow != null) {
                        return sh.chunkSourceGetChunkNow.invoke(cs, cx, cz) != null
                                ? ChunkLoadState.LOADED
                                : ChunkLoadState.UNLOADED;
                    }
                    return (boolean) sh.chunkSourceHasChunk.invoke(cs, cx, cz)
                            ? ChunkLoadState.LOADED
                            : ChunkLoadState.UNLOADED;
                }
                if (sh.levelHasChunk == null) {
                    return ChunkLoadState.UNLOADED;
                }
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_CHUNK_ERR", "isChunkLoaded.chunkSource", t);
                return ChunkLoadState.UNLOADED;
            }
        }
        if (sh.levelHasChunk != null) {
            try {
                return (boolean) sh.levelHasChunk.invoke(level, cx, cz)
                        ? ChunkLoadState.LOADED
                        : ChunkLoadState.UNLOADED;
            } catch (Throwable t) {
                recordThrowable("HWA_DROP_CHUNK_ERR", "isChunkLoaded.hasChunk", t);
                return ChunkLoadState.UNLOADED;
            }
        }
        logOnceWarn("HWA_DROP_CHUNK_PROBE_UNBOUND",
                "No chunk-loaded probe symbol bound for mc=" + mcVersion + "; chunk load state is unknown");
        return ChunkLoadState.UNKNOWN;
    }

    private boolean isChunkLoaded(ServerHandles sh, Object level, int blockX, int blockZ) {
        return probeChunkLoaded(sh, level, blockX, blockZ) != ChunkLoadState.UNLOADED;
    }

    private Integer readDimensionIdOrNull(ServerHandles sh, Object level) {
        if (sh == null || level == null) {
            return null;
        }
        if (mcVersion == HostAbi.MC_1_7_10) {
            Object provider = invokeObj0(sh.worldProvider, level, "World.provider");
            if (provider == null || sh.providerDimId == null) {
                return null;
            }
            try {
                return Integer.valueOf((int) sh.providerDimId.invoke(provider));
            } catch (Throwable t) {
                recordThrowable("HWA_DIM_17_ERR", "WorldProvider.dimensionId", t);
                return null;
            }
        }
        Object rk = invokeObj0(sh.levelDimension, level, "Level.dimension");
        if (rk == null) {
            return null;
        }
        if (rk == sh.levelKeyOverworld) {
            return Integer.valueOf(0);
        }
        if (rk == sh.levelKeyNether) {
            return Integer.valueOf(-1);
        }
        if (rk == sh.levelKeyEnd) {
            return Integer.valueOf(1);
        }
        Object loc = invokeObj0(sh.rkLocation, rk, "ResourceKey.location");
        if (loc == null && sh.rkIdentifier != null) {
            loc = invokeObj0(sh.rkIdentifier, rk, "ResourceKey.identifier");
        }
        String name = loc != null ? loc.toString() : null;
        if (name == null) {
            return null;
        }
        if ("minecraft:overworld".equals(name)) {
            return Integer.valueOf(0);
        }
        if ("minecraft:the_nether".equals(name)) {
            return Integer.valueOf(-1);
        }
        if ("minecraft:the_end".equals(name)) {
            return Integer.valueOf(1);
        }
        int h = (int) Xxh64.hash(name);
        if (mcVersion >= HostAbi.MC_26_1_2 && (h == -1 || h == 0 || h == 1)) {
            return Integer.valueOf(2);
        }
        return Integer.valueOf(h);
    }

    private Object findPlayer(ServerHandles sh, Object server, int playerId) {
        Object mgr = invokeObj0(sh.serverGetPlayerList, server, "MinecraftServer.getPlayerList");
        if (mgr == null) {
            return null;
        }
        return findPlayerInManager(sh, mgr, playerId);
    }

    private Object findPlayerInManager(ServerHandles sh, Object mgr, int playerId) {
        Object raw = invokeObj0(sh.playerListPlayers, mgr, "PlayerList.getPlayers");
        if (raw == null && sh.playerListPlayersField != null) {
            raw = invokeObj0(sh.playerListPlayersField, mgr, "PlayerList.players");
        }
        if (!(raw instanceof List<?>)) {
            return null;
        }
        List<?> list = (List<?>) raw;
        if (list.isEmpty()) {
            return null;
        }
        if (playerId == 0) {
            return list.get(0);
        }
        long target = Integer.toUnsignedLong(playerId);
        for (int i = 0; i < list.size(); i++) {
            Object p = list.get(i);
            if (p != null && sh.entityGetId != null) {
                try {
                    int eid = (int) sh.entityGetId.invoke(p);
                    if (Integer.toUnsignedLong(eid) == target) {
                        return p;
                    }
                } catch (Throwable t) {
                    recordThrowable("HWA_ENTITY_ID_ERR", "Entity.getId", t);
                }
            }
        }
        return null;
    }

    private long readWindowHandle(ClientHandles ch, Object window) {
        if (ch.winHandle != null) {
            try {
                long h = (long) ch.winHandle.invoke(window);
                if (h != 0L) {
                    return h;
                }
            } catch (Throwable t) {
                recordThrowable("HWA_WIN_HANDLE_ERR", "Window.handle", t);
            }
        }
        if (ch.winHandleAlt != null) {
            try {
                return (long) ch.winHandleAlt.invoke(window);
            } catch (Throwable t) {
                recordThrowable("HWA_WIN_HANDLE_ERR", "Window.getWindow", t);
            }
        }
        return 0L;
    }

    private double readWindowGuiScale(ClientHandles ch, Object window) {
        if (ch.winGetGuiScale != null) {
            try {
                Object v = ch.winGetGuiScale.invoke(window);
                if (v instanceof Number) {
                    double d = ((Number) v).doubleValue();
                    if (Double.isFinite(d) && d > 0.0) {
                        return d;
                    }
                }
            } catch (Throwable t) {
                recordThrowable("HWA_WIN_SCALE_ERR", "Window.getGuiScale", t);
            }
        }
        return 1.0;
    }

    // -------------------------------------------------------------------------
    // Default reflective ItemStackResolver
    // -------------------------------------------------------------------------

    /**
     * Reflective {@link ItemStackResolver} backed by {@link SymbolTable}, {@link ProxyItemFactory},
     * {@link ComponentInternBridge}, and {@link McComponentSerializers}.
     *
     * <p>Non-zero {@code metaId} values fail closed: if the intern bridge, serializer, host patch
     * bridge, or host patch/NBT application method is absent or fails, {@code resolveItemStack}
     * returns {@code null} instead of a bare stack.
     */
    public static final class ReflectiveItemStackResolver implements ItemStackResolver {
        private final int mcVersion;
        private final SymbolTable symbols;
        private final ClassLoader explicitLoader;
        private final ComponentInternBridge componentBridge;
        private final McComponentSerializers.ModernComponentSerializer modernSerializer;
        private final McComponentSerializers.Legacy1710Serializer legacySerializer;
        private final HostDiagRing diag;

        private final Map<Long, Object> itemsByHash = new ConcurrentHashMap<Long, Object>();
        private final Map<Integer, ItemRecord> itemsById28 = new ConcurrentHashMap<Integer, ItemRecord>();
        private final Object hostPatchEpochLock = new Object();
        private volatile long lastComponentBridgeEpoch;
        private final Map<Integer, Object> hostPatchByMetaId = new ConcurrentHashMap<Integer, Object>();
        private final Set<String> loggedOnceKeys = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

        private volatile ResolverHandles cachedHandles;
        private volatile boolean registryIndexed;
        private volatile LegacyNbtReader legacyNbtReader;

        private static final class ItemRecord {
            final long itemHash;
            final Object item;

            ItemRecord(long itemHash, Object item) {
                this.itemHash = itemHash;
                this.item = item;
            }
        }

        /**
         * Creates a reflective resolver for {@code mcVersion}.
         *
         * @param componentBridge  optional intern table; required whenever {@code metaId != 0}.
         * @param modernSerializer optional modern serializer (1.21.1/26.1.2) bound with a
         *                         {@link McComponentSerializers.HostPatchBridge}.
         * @param legacySerializer optional 1.7.10 serializer (defaults to
         *                         {@link McComponentSerializers.Legacy1710Serializer#INSTANCE}).
         */
        public ReflectiveItemStackResolver(
                int mcVersion,
                SymbolTable symbols,
                ClassLoader classLoader,
                ComponentInternBridge componentBridge,
                McComponentSerializers.ModernComponentSerializer modernSerializer,
                McComponentSerializers.Legacy1710Serializer legacySerializer,
                HostDiagRing diag) {
            validateMcVersion(mcVersion);
            this.mcVersion = mcVersion;
            this.symbols = Objects.requireNonNull(symbols, "symbols");
            this.explicitLoader = classLoader;
            this.componentBridge = componentBridge;
            this.lastComponentBridgeEpoch = componentBridge != null ? componentBridge.clearEpoch() : 0L;
            this.modernSerializer = modernSerializer;
            this.legacySerializer = legacySerializer != null
                    ? legacySerializer
                    : McComponentSerializers.Legacy1710Serializer.INSTANCE;
            this.diag = diag != null ? diag : new HostDiagRing();
        }

        /** Sets an optional 1.7.10 NBT compound reader override (e.g. for unit tests). */
        public void setLegacyNbtReader(LegacyNbtReader reader) {
            this.legacyNbtReader = reader;
        }

        /** Registers an item under its canonical {@code "namespace:path"} resource id. */
        public void registerItem(String resourceId, Object item) {
            if (resourceId == null || item == null) {
                return;
            }
            String norm = normalizeResourceId(resourceId);
            if (norm == null) {
                return;
            }
            registerItemByHash(Xxh64.hash(norm), item);
        }

        /** Registers an item under its 64-bit {@code XXH64} hash (and corresponding {@code foldId28}). */
        public void registerItemByHash(long itemHash, Object item) {
            if (itemHash == 0L || item == null) {
                return;
            }
            itemsByHash.put(Long.valueOf(itemHash), item);
            int id28 = foldId28(itemHash);
            ItemRecord prev = itemsById28.putIfAbsent(Integer.valueOf(id28), new ItemRecord(itemHash, item));
            if (prev != null && prev.itemHash != itemHash) {
                diag.warn("HWA_ITEM_ID28_COLLISION",
                        "28-bit folded item ID collision id28=" + id28
                                + " kept=0x" + Long.toHexString(prev.itemHash)
                                + " dropped=0x" + Long.toHexString(itemHash));
            }
        }

        /** Registers an explicit 28-bit identifier (for example a {@code defId}) mapping to an item. */
        public void registerItemById28(int id28, long itemHash, Object item) {
            if (id28 <= 0 || (id28 & ~0x0FFFFFFF) != 0 || item == null) {
                return;
            }
            long hash = itemHash != 0L ? itemHash : Integer.toUnsignedLong(id28);
            itemsById28.put(Integer.valueOf(id28), new ItemRecord(hash, item));
            if (itemHash != 0L) {
                itemsByHash.putIfAbsent(Long.valueOf(itemHash), item);
            }
        }

        /** Caches a pre-built host {@code DataComponentPatch} for {@code metaId}. */
        public void registerHostPatch(int metaId, Object hostPatch) {
            if (metaId == ComponentInternBridge.META_ID_EMPTY
                    || metaId == ComponentInternBridge.META_ID_INVALID
                    || hostPatch == null) {
                return;
            }
            synchronized (hostPatchEpochLock) {
                syncHostPatchEpochLocked();
                hostPatchByMetaId.put(Integer.valueOf(metaId), hostPatch);
            }
        }

        void registerHostPatch(int metaId, Object hostPatch, long expectedEpoch) {
            if (metaId == ComponentInternBridge.META_ID_EMPTY
                    || metaId == ComponentInternBridge.META_ID_INVALID
                    || hostPatch == null) {
                return;
            }
            synchronized (hostPatchEpochLock) {
                syncHostPatchEpochLocked();
                if (componentBridge != null && this.lastComponentBridgeEpoch != expectedEpoch) {
                    return;
                }
                hostPatchByMetaId.put(Integer.valueOf(metaId), hostPatch);
            }
        }

        /** Clears all cached host {@code DataComponentPatch} entries. */
        public void clearHostPatches() {
            synchronized (hostPatchEpochLock) {
                hostPatchByMetaId.clear();
                if (componentBridge != null) {
                    this.lastComponentBridgeEpoch = componentBridge.clearEpoch();
                }
            }
        }

        private void syncHostPatchEpochLocked() {
            if (componentBridge == null) {
                return;
            }
            long epoch = componentBridge.clearEpoch();
            if (this.lastComponentBridgeEpoch != epoch) {
                hostPatchByMetaId.clear();
                this.lastComponentBridgeEpoch = epoch;
            }
        }

        private void syncHostPatchEpoch() {
            if (componentBridge == null) {
                return;
            }
            long epoch = componentBridge.clearEpoch();
            if (this.lastComponentBridgeEpoch == epoch) {
                return;
            }
            synchronized (hostPatchEpochLock) {
                syncHostPatchEpochLocked();
            }
        }

        private Object lookupCachedHostPatch(int metaId, long expectedEpoch) {
            synchronized (hostPatchEpochLock) {
                syncHostPatchEpochLocked();
                if (componentBridge != null && this.lastComponentBridgeEpoch != expectedEpoch) {
                    return null;
                }
                return hostPatchByMetaId.get(Integer.valueOf(metaId));
            }
        }

        /** Clears the lazy registry-indexed flag so the next miss rescans the host item registry. */
        public void invalidateRegistryIndex() {
            registryIndexed = false;
        }

        @Override
        public Object resolveItemStack(long resourceKeyBits, int id28, int count, int metaId) {
            if (count <= 0 || metaId == ComponentInternBridge.META_ID_INVALID) {
                return null;
            }
            ItemRecord rec = null;
            int effectiveMetaId = metaId;
            if (resourceKeyBits != 0L) {
                int rawKind = unpackResourceKind(resourceKeyBits);
                if (rawKind != RESOURCE_KIND_ITEM) {
                    // Non-zero top nibble can only be a canonical 64-bit XXH64 item hash. Require
                    // an exact hash hit (never fall back to id28) so packed non-item keys cannot
                    // match an item, and never treat raw low-32 hash bits as an interned metaId.
                    Object byHash = findItemByHash(resourceKeyBits);
                    if (byHash == null) {
                        return null;
                    }
                    rec = new ItemRecord(resourceKeyBits, byHash);
                    if (metaId != ComponentInternBridge.META_ID_EMPTY
                            && id28 == unpackResourceId(resourceKeyBits)
                            && metaId == unpackMetaId(resourceKeyBits)) {
                        effectiveMetaId = ComponentInternBridge.META_ID_EMPTY;
                    }
                } else if (metaId != ComponentInternBridge.META_ID_EMPTY
                        && id28 == unpackResourceId(resourceKeyBits)
                        && metaId == unpackMetaId(resourceKeyBits)) {
                    // A canonical 64-bit XXH64 item hash whose top nibble happens to be 0 matches
                    // an exact entry in itemsByHash; resolve it as a bare stack (metaId = 0).
                    Object byHash = findItemByHash(resourceKeyBits);
                    if (byHash != null) {
                        rec = new ItemRecord(resourceKeyBits, byHash);
                        effectiveMetaId = ComponentInternBridge.META_ID_EMPTY;
                    }
                }
            }
            if (rec == null) {
                if (id28 <= 0) {
                    return null;
                }
                rec = findItemRecord(id28);
                if (rec == null || rec.item == null) {
                    return null;
                }
            }
            ResolverHandles rh = ensureHandles(rec.item);
            if (rh == null) {
                return null;
            }
            if (effectiveMetaId == ComponentInternBridge.META_ID_EMPTY) {
                return instantiateBareStack(rh, rec.item, count, 0);
            }
            // Non-zero metaId: strictly fail closed, never return a bare stack.
            if (componentBridge == null) {
                diag.error("HWA_META_NO_BRIDGE",
                        "Rejecting drop with metaId=0x" + Integer.toHexString(effectiveMetaId)
                                + ": ComponentInternBridge unavailable");
                return null;
            }
            syncHostPatchEpoch();
            long bridgeEpoch = componentBridge.clearEpoch();
            byte[] canonical = componentBridge.lookupBytes(effectiveMetaId);
            if (canonical == null) {
                diag.error("HWA_META_UNKNOWN",
                        "Rejecting drop with unknown metaId=0x" + Integer.toHexString(effectiveMetaId));
                return null;
            }
            if (mcVersion == HostAbi.MC_1_7_10) {
                return buildLegacyStackWithMeta(rh, rec.item, rec.itemHash, count, effectiveMetaId, canonical);
            }
            return buildModernStackWithMeta(rh, rec.item, rec.itemHash, count, effectiveMetaId, bridgeEpoch);
        }

        private Object findItemByHash(long itemHash) {
            Object byHash = itemsByHash.get(Long.valueOf(itemHash));
            if (byHash != null) {
                return byHash;
            }
            if (!registryIndexed) {
                indexHostItemRegistry();
                byHash = itemsByHash.get(Long.valueOf(itemHash));
            }
            return byHash;
        }

        private ItemRecord findItemRecord(int id28) {
            ItemRecord rec = lookupItemRecordNoScan(id28);
            if (rec != null) {
                return rec;
            }
            if (!registryIndexed) {
                indexHostItemRegistry();
                rec = lookupItemRecordNoScan(id28);
            }
            return rec;
        }

        private ItemRecord lookupItemRecordNoScan(int id28) {
            ItemRecord direct = itemsById28.get(Integer.valueOf(id28));
            if (direct != null) {
                return direct;
            }
            ItemDef88 def = id28 > 0 ? ProxyItemFactory.getItemDef(id28 - 1) : null;
            if (def != null) {
                Object byHash = itemsByHash.get(Long.valueOf(def.idHash));
                if (byHash != null) {
                    return new ItemRecord(def.idHash, byHash);
                }
                if (def.id != null) {
                    String norm = normalizeResourceId(def.id);
                    if (norm != null) {
                        long h = Xxh64.hash(norm);
                        Object byName = itemsByHash.get(Long.valueOf(h));
                        if (byName != null) {
                            return new ItemRecord(h, byName);
                        }
                    }
                }
            }
            return null;
        }

        private void indexHostItemRegistry() {
            registryIndexed = true;
            ClassLoader cl = explicitLoader != null ? explicitLoader : HostWorldActions.class.getClassLoader();
            ResolverHandles rh = ensureHandlesForLoader(cl);
            if (rh == null || rh.itemRegistryGet == null || rh.registryGetKey == null) {
                return;
            }
            try {
                Object reg = rh.itemRegistryGet.invoke();
                if (!(reg instanceof Iterable<?>)) {
                    return;
                }
                for (Object item : (Iterable<?>) reg) {
                    if (item == null) {
                        continue;
                    }
                    Object key = rh.registryGetKey.invoke(reg, item);
                    if (key != null) {
                        registerItem(key.toString(), item);
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("HWA_ITEM_INDEX_ERR", "Failed indexing host item registry: " + t);
            }
        }

        private Object buildLegacyStackWithMeta(
                ResolverHandles rh, Object item, long itemHash, int count, int metaId, byte[] canonical) {
            McComponentSerializers.LegacyStack decoded;
            try {
                decoded = componentBridge.decodeStack(itemHash, count, metaId, legacySerializer);
            } catch (RuntimeException e) {
                diag.error("HWA_META_LEGACY_ERR",
                        "Failed decoding 1.7.10 MCP1 metaId=0x" + Integer.toHexString(metaId)
                                + ": " + e.getMessage());
                return null;
            }
            if (decoded == null) {
                diag.error("HWA_META_LEGACY_NULL",
                        "Legacy1710Serializer returned null for metaId=0x" + Integer.toHexString(metaId));
                return null;
            }
            int damage = decoded.damage();
            byte[] tagBytes = decoded.hasTag() ? decoded.tagNbt() : extractOpaqueCustomData(canonical);
            if (damage == 0 && (tagBytes == null || tagBytes.length == 0)
                    && canonical.length > ComponentInternBridge.PATCH_HEADER_BYTES) {
                diag.error("HWA_META_LEGACY_EMPTY",
                        "Non-empty MCP1 metaId=0x" + Integer.toHexString(metaId)
                                + " produced no 1.7.10 damage or NBT");
                return null;
            }
            Object tag = null;
            if (tagBytes != null && tagBytes.length > 0) {
                tag = deserializeLegacyNbt(rh, tagBytes);
                if (tag == null) {
                    diag.error("HWA_META_NBT_FAIL",
                            "Failed deserializing 1.7.10 NBTTagCompound for metaId=0x"
                                    + Integer.toHexString(metaId));
                    return null;
                }
            }
            Object stack = instantiateBareStack(rh, item, count, damage);
            if (stack == null) {
                return null;
            }
            if (tag != null) {
                if (!attachLegacyTag(rh, stack, tag)) {
                    diag.error("HWA_META_NBT_ATTACH_FAIL",
                            "Failed attaching NBTTagCompound for metaId=0x" + Integer.toHexString(metaId));
                    return null;
                }
            }
            return stack;
        }

        private Object buildModernStackWithMeta(
                ResolverHandles rh, Object item, long itemHash, int count, int metaId, long bridgeEpoch) {
            if (modernSerializer != null) {
                McComponentSerializers.ModernStack decoded;
                try {
                    decoded = componentBridge.decodeStack(itemHash, count, metaId, modernSerializer);
                } catch (RuntimeException e) {
                    diag.error("HWA_META_MODERN_ERR",
                            "Failed decoding modern MCP1 metaId=0x" + Integer.toHexString(metaId)
                                    + ": " + e.getMessage());
                    return null;
                }
                if (decoded == null) {
                    diag.error("HWA_META_MODERN_NULL",
                            "ModernComponentSerializer returned null for metaId=0x" + Integer.toHexString(metaId));
                    return null;
                }
                if (decoded.hostStack() != null) {
                    return decoded.hostStack();
                }
                Object patch = decoded.hostPatch();
                if (patch != null) {
                    Object stack = instantiateBareStack(rh, item, count, 0);
                    if (stack == null) {
                        return null;
                    }
                    if (applyModernPatch(rh, stack, patch)) {
                        return stack;
                    }
                    diag.error("HWA_META_PATCH_APPLY_FAIL",
                            "Failed applying decoded DataComponentPatch for metaId=0x"
                                    + Integer.toHexString(metaId));
                    return null;
                }
                // When the serializer has no bound HostPatchBridge, decodeStack succeeds with
                // null hostStack and hostPatch; fall back to the exact cached host patch for this
                // already-validated metaId before failing closed.
                Object cachedPatch = lookupCachedHostPatch(metaId, bridgeEpoch);
                if (cachedPatch != null) {
                    return applyCachedModernPatch(rh, item, count, metaId, cachedPatch);
                }
                diag.error("HWA_META_NO_HOST_PATCH",
                        "Rejecting drop with metaId=0x" + Integer.toHexString(metaId)
                                + ": serializer produced neither hostStack nor hostPatch");
                return null;
            }

            Object cachedPatch = lookupCachedHostPatch(metaId, bridgeEpoch);
            if (cachedPatch != null) {
                return applyCachedModernPatch(rh, item, count, metaId, cachedPatch);
            }

            diag.error("HWA_META_NO_SERIALIZER",
                    "Rejecting drop with metaId=0x" + Integer.toHexString(metaId)
                            + ": no ModernComponentSerializer or cached host patch");
            return null;
        }

        private Object applyCachedModernPatch(
                ResolverHandles rh, Object item, int count, int metaId, Object cachedPatch) {
            Object stack = instantiateBareStack(rh, item, count, 0);
            if (stack != null && applyModernPatch(rh, stack, cachedPatch)) {
                return stack;
            }
            diag.error("HWA_META_CACHED_PATCH_FAIL",
                    "Failed applying cached DataComponentPatch for metaId=0x" + Integer.toHexString(metaId));
            return null;
        }

        private Object instantiateBareStack(ResolverHandles rh, Object item, int count, int damage) {
            try {
                if (mcVersion == HostAbi.MC_1_7_10) {
                    if (rh.stackCtor3 != null) {
                        return rh.stackCtor3.invoke(item, count, damage);
                    }
                    if (rh.stackCtor2 != null) {
                        Object st = rh.stackCtor2.invoke(item, count);
                        if (st == null) {
                            return null;
                        }
                        if (damage != 0) {
                            if (rh.stackDamageSet == null) {
                                diag.error("HWA_STACK_DAMAGE_UNBOUND",
                                        "Cannot apply non-zero 1.7.10 itemDamage: setter unbound");
                                return null;
                            }
                            rh.stackDamageSet.invoke(st, damage);
                        }
                        return st;
                    }
                    return null;
                }
                if (rh.stackCtor2 != null) {
                    return rh.stackCtor2.invoke(item, count);
                }
                if (rh.stackCtor2Item != null) {
                    return rh.stackCtor2Item.invoke(item, count);
                }
                if (rh.itemDefaultStack != null && rh.stackSetCount != null) {
                    Object st = rh.itemDefaultStack.invoke(item);
                    if (st != null) {
                        rh.stackSetCount.invoke(st, count);
                    }
                    return st;
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.error("HWA_STACK_CTOR_ERR", "ItemStack instantiation failed: " + t);
            }
            return null;
        }

        private boolean applyModernPatch(ResolverHandles rh, Object stack, Object hostPatch) {
            if (stack == null || hostPatch == null) {
                return false;
            }
            if (rh.patchIsEmpty != null) {
                try {
                    if ((boolean) rh.patchIsEmpty.invoke(hostPatch)) {
                        return false;
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    diag.warn("HWA_PATCH_ISEMPTY_ERR", "DataComponentPatch.isEmpty failed: " + t);
                    return false;
                }
            }
            MethodHandle applier = rh.stackApplyPatch != null ? rh.stackApplyPatch : rh.stackApplyPatchAlt;
            if (applier == null) {
                return false;
            }
            try {
                applier.invoke(stack, hostPatch);
                return true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.error("HWA_PATCH_APPLY_ERR", "ItemStack.applyComponents failed: " + t);
                return false;
            }
        }

        private Object deserializeLegacyNbt(ResolverHandles rh, byte[] bytes) {
            LegacyNbtReader override = this.legacyNbtReader;
            if (override != null) {
                try {
                    return override.readCompound(bytes);
                } catch (IOException | RuntimeException e) {
                    diag.warn("HWA_NBT_OVERRIDE_ERR", "LegacyNbtReader failed: " + e.getMessage());
                    return null;
                }
            }
            MethodHandle reader = rh.nbtRead != null ? rh.nbtRead : rh.nbtReadAlt;
            if (reader == null) {
                return null;
            }
            try {
                Object tracker = null;
                if (rh.nbtTrackerCtor != null) {
                    tracker = rh.nbtTrackerCtor.invoke((long) ComponentInternBridge.MAX_PAYLOAD_BYTES);
                } else if (rh.nbtTrackerInfinite != null) {
                    tracker = rh.nbtTrackerInfinite.invoke();
                }
                if (tracker == null) {
                    return null;
                }
                DataInputStream dis = new DataInputStream(new ByteArrayInputStream(bytes));
                return reader.invoke((DataInput) dis, tracker);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("HWA_NBT_READ_ERR", "CompressedStreamTools.read failed: " + t);
                return null;
            }
        }

        private boolean attachLegacyTag(ResolverHandles rh, Object stack, Object tag) {
            MethodHandle setter = rh.stackSetTag != null ? rh.stackSetTag : rh.stackTagFieldSet;
            if (setter == null) {
                return false;
            }
            try {
                setter.invoke(stack, tag);
                return true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                diag.warn("HWA_NBT_SET_ERR", "ItemStack tag write failed: " + t);
                return false;
            }
        }

        private ResolverHandles ensureHandles(Object probe) {
            ClassLoader cl = explicitLoader;
            if (cl == null && probe != null) {
                cl = probe.getClass().getClassLoader();
            }
            if (cl == null) {
                cl = HostWorldActions.class.getClassLoader();
            }
            return ensureHandlesForLoader(cl);
        }

        private ResolverHandles ensureHandlesForLoader(ClassLoader cl) {
            ResolverHandles cur = cachedHandles;
            if (cur != null && cur.loader == cl) {
                return cur;
            }
            ResolverHandles bound = bindResolverHandles(mcVersion, symbols, cl, diag, loggedOnceKeys);
            cachedHandles = bound;
            return bound;
        }
    }

    private static byte[] extractOpaqueCustomData(byte[] canonicalMcp1) {
        List<ComponentInternBridge.ComponentEntry> entries =
                ComponentInternBridge.decodePatch(canonicalMcp1, 0, canonicalMcp1.length);
        if (entries == null) {
            return null;
        }
        for (int i = 0; i < entries.size(); i++) {
            ComponentInternBridge.ComponentEntry e = entries.get(i);
            if (!e.isRemoved() && ComponentInternBridge.KEY_CUSTOM_DATA.equals(e.keyId())) {
                byte[] pl = e.payload();
                if (pl == null || pl.length == 0) {
                    return null;
                }
                try {
                    JavaNbtMutf8.readNamedCompound(
                            pl, 0, pl.length, JavaNbtMutf8.DEFAULT_MAX_DEPTH, JavaNbtMutf8.DEFAULT_MAX_NODES);
                    return null;
                } catch (JavaNbtMutf8.NbtFormatException opaque) {
                    return pl;
                }
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // SymbolTable binding & handle caches
    // -------------------------------------------------------------------------

    private static final class ServerHandles {
        final ClassLoader loader;
        final MethodHandle serverOverworld;
        final MethodHandle serverGetLevel;
        final MethodHandle serverGetAllLevels;
        final MethodHandle serverWorldForDim;
        final MethodHandle serverWorldServers;
        final MethodHandle serverGetPlayerList;
        final MethodHandle playerListPlayers;
        final MethodHandle playerListPlayersField;
        final MethodHandle cfgTransferDim;
        final MethodHandle levelDimension;
        final MethodHandle rkLocation;
        final MethodHandle rkIdentifier;
        final Object levelKeyOverworld;
        final Object levelKeyNether;
        final Object levelKeyEnd;
        final MethodHandle worldProvider;
        final MethodHandle providerDimId;
        final MethodHandle entityGetId;
        final MethodHandle entityLevel;
        final MethodHandle entitySetDeltaMovement;
        final MethodHandle entityMotionXSet;
        final MethodHandle entityMotionYSet;
        final MethodHandle entityMotionZSet;
        final MethodHandle entitySetYHeadRot;
        final MethodHandle entityAbsMoveTo;
        final MethodHandle entityYawSet;
        final MethodHandle entityPitchSet;
        final MethodHandle playerConnection;
        final MethodHandle connTeleport;
        final MethodHandle playerTeleport6;
        final MethodHandle playerTeleport8;
        final MethodHandle playerSetPosAndUpdate;
        final MethodHandle itemEntityCtor;
        final MethodHandle itemEntitySetDefaultPickup;
        final MethodHandle itemEntitySetPickupDelay;
        final MethodHandle levelSpawnEntity;
        final MethodHandle levelGetChunkSource;
        final MethodHandle chunkSourceGetChunkNow;
        final MethodHandle chunkSourceHasChunk;
        final MethodHandle levelHasChunk;
        final MethodHandle stackGetMaxStackSize;
        final MethodHandle stackSetCount;
        final MethodHandle levelSetChunkForced;
        final MethodHandle levelGetEntity;
        final MethodHandle entityTypeCreate1;
        final MethodHandle entityTypeCreate2;
        final Object entitySpawnReason;
        final MethodHandle entityMoveTo;
        final MethodHandle entitySetPos;
        final MethodHandle entityPosXSet;
        final MethodHandle entityPosYSet;
        final MethodHandle entityPosZSet;
        final MethodHandle entityGetYRot;
        final MethodHandle entityGetXRot;
        final MethodHandle entityDiscard;

        ServerHandles(int mcVersion, SymbolTable sym, ClassLoader cl, HostDiagRing diag, Set<String> once) {
            this.loader = cl;
            if (mcVersion == HostAbi.MC_1_7_10) {
                this.serverOverworld = null;
                this.serverGetLevel = null;
                this.serverGetAllLevels = null;
                this.serverWorldForDim = bindMethodOpt(sym, cl, L_SERVER, "worldServerForDimension",
                        "(I)L" + L_WORLD_SERVER + ";", false, diag, once);
                this.serverWorldServers = bindFieldGetterOpt(sym, cl, L_SERVER, "worldServers", false, diag, once);
                this.serverGetPlayerList = bindMethodOpt(sym, cl, L_SERVER, "getConfigurationManager",
                        "()L" + L_CFG_MANAGER + ";", false, diag, once);
                this.playerListPlayers = null;
                this.playerListPlayersField = bindFieldGetterOpt(sym, cl, L_CFG_MANAGER, "playerEntityList",
                        false, diag, once);
                this.cfgTransferDim = bindMethodOpt(sym, cl, L_CFG_MANAGER, "transferPlayerToDimension",
                        "(L" + L_PLAYER_MP + ";I)V", false, diag, once);
                this.levelDimension = null;
                this.rkLocation = null;
                this.rkIdentifier = null;
                this.levelKeyOverworld = null;
                this.levelKeyNether = null;
                this.levelKeyEnd = null;
                this.worldProvider = bindFieldGetterOpt(sym, cl, L_WORLD, "provider", false, diag, once);
                this.providerDimId = bindFieldGetterOpt(sym, cl, L_WORLD_PROVIDER, "dimensionId", false, diag, once);
                this.entityGetId = bindMethodOpt(sym, cl, L_ENTITY, "getEntityId", "()I", false, diag, once);
                this.entityLevel = bindFieldGetterOpt(sym, cl, L_ENTITY, "worldObj", false, diag, once);
                this.entitySetDeltaMovement = null;
                this.entityMotionXSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "motionX", false, diag, once);
                this.entityMotionYSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "motionY", false, diag, once);
                this.entityMotionZSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "motionZ", false, diag, once);
                this.entitySetYHeadRot = null;
                this.entityAbsMoveTo = null;
                this.entityYawSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "rotationYaw", false, diag, once);
                this.entityPitchSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "rotationPitch", false, diag, once);
                this.playerConnection = bindFieldGetterOpt(sym, cl, L_PLAYER_MP, "playerNetServerHandler",
                        false, diag, once);
                this.connTeleport = bindMethodOpt(sym, cl, L_NET_HANDLER, "setPlayerLocation",
                        "(DDDFF)V", false, diag, once);
                this.playerTeleport6 = null;
                this.playerTeleport8 = null;
                this.playerSetPosAndUpdate = bindMethodOpt(sym, cl, L_PLAYER_MP, "setPositionAndUpdate",
                        "(DDD)V", false, diag, once);
                this.itemEntityCtor = bindMethodOpt(sym, cl, L_ENTITY_ITEM, "<init>",
                        "(L" + L_WORLD + ";DDDL" + L_ITEM_STACK + ";)V", false, diag, once);
                this.itemEntitySetDefaultPickup = null;
                this.itemEntitySetPickupDelay = bindFieldSetterOpt(sym, cl, L_ENTITY_ITEM, "delayBeforeCanPickup",
                        false, diag, once);
                MethodHandle spawn = bindMethodOpt(sym, cl, L_WORLD, "spawnEntityInWorld",
                        "(L" + L_ENTITY + ";)Z", false, diag, once);
                if (spawn == null) {
                    spawn = bindMethodOpt(sym, cl, L_WORLD_SERVER, "spawnEntityInWorld",
                            "(L" + L_ENTITY + ";)Z", false, diag, once);
                }
                this.levelSpawnEntity = spawn;
                MethodHandle getCp = bindMethodOpt(sym, cl, L_WORLD, "getChunkProvider",
                        "()L" + L_CHUNK_PROVIDER + ";", false, diag, once);
                if (getCp == null) {
                    getCp = bindMethodOpt(sym, cl, L_WORLD_SERVER, "getChunkProvider",
                            "()L" + L_CHUNK_PROVIDER + ";", false, diag, once);
                }
                this.levelGetChunkSource = getCp;
                this.chunkSourceGetChunkNow = null;
                this.chunkSourceHasChunk = bindMethodOpt(sym, cl, L_CHUNK_PROVIDER, "chunkExists",
                        "(II)Z", false, diag, once);
                MethodHandle hasChunk17 = bindMethodOpt(sym, cl, L_WORLD, "chunkExists",
                        "(II)Z", false, diag, once);
                if (hasChunk17 == null) {
                    hasChunk17 = bindMethodOpt(sym, cl, L_WORLD_SERVER, "chunkExists",
                            "(II)Z", false, diag, once);
                }
                this.levelHasChunk = hasChunk17;
                this.stackGetMaxStackSize = bindMethodOpt(sym, cl, L_ITEM_STACK, "getMaxStackSize",
                        "()I", false, diag, once);
                this.stackSetCount = bindFieldSetterOpt(sym, cl, L_ITEM_STACK, "stackSize", false, diag, once);
                this.levelSetChunkForced = null;
                MethodHandle getEnt17 = bindMethodOpt(sym, cl, L_WORLD, "getEntityByID",
                        "(I)L" + L_ENTITY + ";", false, diag, once);
                if (getEnt17 == null) {
                    getEnt17 = bindMethodOpt(sym, cl, L_WORLD_SERVER, "getEntityByID",
                            "(I)L" + L_ENTITY + ";", false, diag, once);
                }
                this.levelGetEntity = getEnt17;
                this.entityTypeCreate1 = null;
                this.entityTypeCreate2 = null;
                this.entitySpawnReason = null;
                this.entityMoveTo = bindMethodOpt(sym, cl, L_ENTITY, "setLocationAndAngles",
                        "(DDDFF)V", false, diag, once);
                this.entitySetPos = bindMethodOpt(sym, cl, L_ENTITY, "setPosition",
                        "(DDD)V", false, diag, once);
                this.entityPosXSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "posX", false, diag, once);
                this.entityPosYSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "posY", false, diag, once);
                this.entityPosZSet = bindFieldSetterOpt(sym, cl, L_ENTITY, "posZ", false, diag, once);
                this.entityGetYRot = bindFieldGetterOpt(sym, cl, L_ENTITY, "rotationYaw", false, diag, once);
                this.entityGetXRot = bindFieldGetterOpt(sym, cl, L_ENTITY, "rotationPitch", false, diag, once);
                this.entityDiscard = bindMethodOpt(sym, cl, L_ENTITY, "setDead", "()V", false, diag, once);
            } else {
                this.serverOverworld = bindMethodOpt(sym, cl, M_SERVER, "overworld",
                        "()L" + M_SERVER_LEVEL + ";", false, diag, once);
                this.serverGetLevel = bindMethodOpt(sym, cl, M_SERVER, "getLevel",
                        "(L" + M_RESOURCE_KEY + ";)L" + M_SERVER_LEVEL + ";", false, diag, once);
                this.serverGetAllLevels = bindMethodOpt(sym, cl, M_SERVER, "getAllLevels",
                        "()Ljava/lang/Iterable;", false, diag, once);
                this.serverWorldForDim = null;
                this.serverWorldServers = null;
                this.serverGetPlayerList = bindMethodOpt(sym, cl, M_SERVER, "getPlayerList",
                        "()L" + M_PLAYER_LIST + ";", false, diag, once);
                this.playerListPlayers = bindMethodOpt(sym, cl, M_PLAYER_LIST, "getPlayers",
                        "()Ljava/util/List;", false, diag, once);
                this.playerListPlayersField = bindFieldGetterOpt(sym, cl, M_PLAYER_LIST, "players",
                        false, diag, once);
                this.cfgTransferDim = null;
                this.levelDimension = bindMethodOpt(sym, cl, M_LEVEL, "dimension",
                        "()L" + M_RESOURCE_KEY + ";", false, diag, once);
                this.rkLocation = bindMethodOpt(sym, cl, M_RESOURCE_KEY, "location",
                        "()L" + M_RESOURCE_LOC + ";", false, diag, once);
                this.rkIdentifier = bindMethodOpt(sym, cl, M_RESOURCE_KEY, "identifier",
                        "()L" + M_IDENTIFIER + ";", false, diag, once);
                this.levelKeyOverworld = readStaticFieldOpt(sym, cl, M_LEVEL, "OVERWORLD", diag, once);
                this.levelKeyNether = readStaticFieldOpt(sym, cl, M_LEVEL, "NETHER", diag, once);
                this.levelKeyEnd = readStaticFieldOpt(sym, cl, M_LEVEL, "END", diag, once);
                this.worldProvider = null;
                this.providerDimId = null;
                this.entityGetId = bindMethodOpt(sym, cl, M_ENTITY, "getId", "()I", false, diag, once);
                this.entityLevel = bindMethodOpt(sym, cl, M_ENTITY, "level",
                        "()L" + M_LEVEL + ";", false, diag, once);
                this.entitySetDeltaMovement = bindMethodOpt(sym, cl, M_ENTITY, "setDeltaMovement",
                        "(DDD)V", false, diag, once);
                this.entityMotionXSet = null;
                this.entityMotionYSet = null;
                this.entityMotionZSet = null;
                this.entitySetYHeadRot = bindMethodOpt(sym, cl, M_ENTITY, "setYHeadRot",
                        "(F)V", false, diag, once);
                MethodHandle absMove = bindMethodOpt(sym, cl, M_ENTITY, "absMoveTo",
                        "(DDDFF)V", false, diag, once);
                if (absMove == null) {
                    absMove = bindMethodOpt(sym, cl, M_ENTITY, "snapTo", "(DDDFF)V", false, diag, once);
                }
                if (absMove == null) {
                    absMove = bindMethodOpt(sym, cl, M_ENTITY, "moveTo", "(DDDFF)V", false, diag, once);
                }
                this.entityAbsMoveTo = absMove;
                this.entityYawSet = bindMethodOpt(sym, cl, M_ENTITY, "setYRot", "(F)V", false, diag, once);
                this.entityPitchSet = bindMethodOpt(sym, cl, M_ENTITY, "setXRot", "(F)V", false, diag, once);
                this.playerConnection = bindFieldGetterOpt(sym, cl, M_SERVER_PLAYER, "connection",
                        false, diag, once);
                this.connTeleport = bindMethodOpt(sym, cl, M_SERVER_NET, "teleport",
                        "(DDDFF)V", false, diag, once);
                this.playerTeleport6 = bindMethodOpt(sym, cl, M_SERVER_PLAYER, "teleportTo",
                        "(L" + M_SERVER_LEVEL + ";DDDFF)V", false, diag, once);
                this.playerTeleport8 = bindMethodOpt(sym, cl, M_SERVER_PLAYER, "teleportTo",
                        "(L" + M_SERVER_LEVEL + ";DDDLjava/util/Set;FFZ)Z", false, diag, once);
                this.playerSetPosAndUpdate = null;
                this.itemEntityCtor = bindMethodOpt(sym, cl, M_ITEM_ENTITY, "<init>",
                        "(L" + M_LEVEL + ";DDDL" + M_ITEM_STACK + ";)V", false, diag, once);
                this.itemEntitySetDefaultPickup = bindMethodOpt(sym, cl, M_ITEM_ENTITY, "setDefaultPickUpDelay",
                        "()V", false, diag, once);
                this.itemEntitySetPickupDelay = bindMethodOpt(sym, cl, M_ITEM_ENTITY, "setPickUpDelay",
                        "(I)V", false, diag, once);
                MethodHandle spawn = bindMethodOpt(sym, cl, M_SERVER_LEVEL, "addFreshEntity",
                        "(L" + M_ENTITY + ";)Z", false, diag, once);
                if (spawn == null) {
                    spawn = bindMethodOpt(sym, cl, M_LEVEL, "addFreshEntity",
                            "(L" + M_ENTITY + ";)Z", false, diag, once);
                }
                if (spawn == null) {
                    spawn = bindMethodOpt(sym, cl, M_LEVEL_WRITER, "addFreshEntity",
                            "(L" + M_ENTITY + ";)Z", false, diag, once);
                }
                this.levelSpawnEntity = spawn;
                MethodHandle getCs = bindMethodOpt(sym, cl, M_LEVEL_ACCESSOR, "getChunkSource",
                        "()L" + M_CHUNK_SOURCE + ";", false, diag, once);
                if (getCs == null) {
                    getCs = bindMethodOpt(sym, cl, M_SERVER_LEVEL, "getChunkSource",
                            "()L" + M_CHUNK_SOURCE + ";", false, diag, once);
                }
                if (getCs == null) {
                    getCs = bindMethodOpt(sym, cl, M_LEVEL, "getChunkSource",
                            "()L" + M_CHUNK_SOURCE + ";", false, diag, once);
                }
                this.levelGetChunkSource = getCs;
                this.chunkSourceGetChunkNow = bindMethodOpt(sym, cl, M_CHUNK_SOURCE, "getChunkNow",
                        "(II)L" + M_LEVEL_CHUNK + ";", false, diag, once);
                this.chunkSourceHasChunk = bindMethodOpt(sym, cl, M_CHUNK_SOURCE, "hasChunk",
                        "(II)Z", false, diag, once);
                MethodHandle hasChunkMod = bindMethodOpt(sym, cl, M_SERVER_LEVEL, "hasChunk",
                        "(II)Z", false, diag, once);
                if (hasChunkMod == null) {
                    hasChunkMod = bindMethodOpt(sym, cl, M_LEVEL, "hasChunk",
                            "(II)Z", false, diag, once);
                }
                if (hasChunkMod == null) {
                    hasChunkMod = bindMethodOpt(sym, cl, M_LEVEL_READER, "hasChunk",
                            "(II)Z", false, diag, once);
                }
                this.levelHasChunk = hasChunkMod;
                this.stackGetMaxStackSize = bindMethodOpt(sym, cl, M_ITEM_STACK, "getMaxStackSize",
                        "()I", false, diag, once);
                this.stackSetCount = bindMethodOpt(sym, cl, M_ITEM_STACK, "setCount",
                        "(I)V", false, diag, once);
                this.levelSetChunkForced = bindMethodOpt(sym, cl, M_SERVER_LEVEL, "setChunkForced",
                        "(IIZ)Z", false, diag, once);
                MethodHandle getEnt = bindMethodOpt(sym, cl, M_SERVER_LEVEL, "getEntity",
                        "(I)L" + M_ENTITY + ";", false, diag, once);
                if (getEnt == null) {
                    getEnt = bindMethodOpt(sym, cl, M_LEVEL, "getEntity",
                            "(I)L" + M_ENTITY + ";", false, diag, once);
                }
                this.levelGetEntity = getEnt;
                this.entityTypeCreate1 = bindMethodOpt(sym, cl, M_ENTITY_TYPE, "create",
                        "(L" + M_LEVEL + ";)L" + M_ENTITY + ";", false, diag, once);
                this.entityTypeCreate2 = bindMethodOpt(sym, cl, M_ENTITY_TYPE, "create",
                        "(L" + M_LEVEL + ";L" + M_ENTITY_SPAWN_REASON + ";)L" + M_ENTITY + ";", false, diag, once);
                Object spawnReason = readStaticFieldOpt(sym, cl, M_ENTITY_SPAWN_REASON, "COMMAND", diag, once);
                if (spawnReason == null) {
                    spawnReason = readStaticFieldOpt(sym, cl, M_ENTITY_SPAWN_REASON, "EVENT", diag, once);
                }
                this.entitySpawnReason = spawnReason;
                MethodHandle move = mcVersion >= HostAbi.MC_26_1_2
                        ? bindMethodOpt(sym, cl, M_ENTITY, "snapTo", "(DDDFF)V", false, diag, once)
                        : bindMethodOpt(sym, cl, M_ENTITY, "moveTo", "(DDDFF)V", false, diag, once);
                if (move == null) {
                    move = mcVersion >= HostAbi.MC_26_1_2
                            ? bindMethodOpt(sym, cl, M_ENTITY, "moveTo", "(DDDFF)V", false, diag, once)
                            : bindMethodOpt(sym, cl, M_ENTITY, "snapTo", "(DDDFF)V", false, diag, once);
                }
                if (move == null) {
                    move = absMove;
                }
                this.entityMoveTo = move;
                this.entitySetPos = bindMethodOpt(sym, cl, M_ENTITY, "setPos", "(DDD)V", false, diag, once);
                this.entityPosXSet = null;
                this.entityPosYSet = null;
                this.entityPosZSet = null;
                this.entityGetYRot = bindMethodOpt(sym, cl, M_ENTITY, "getYRot", "()F", false, diag, once);
                this.entityGetXRot = bindMethodOpt(sym, cl, M_ENTITY, "getXRot", "()F", false, diag, once);
                this.entityDiscard = bindMethodOpt(sym, cl, M_ENTITY, "discard", "()V", false, diag, once);
            }
        }
    }

    private static final class ClientHandles {
        final ClassLoader loader;
        final MethodHandle mcGetWindow;
        final MethodHandle mcMouseHandler;
        final MethodHandle winHandle;
        final MethodHandle winHandleAlt;
        final MethodHandle winGetGuiScale;
        final MethodHandle winGetWidth;
        final MethodHandle winGetHeight;
        final MethodHandle winGetScreenWidth;
        final MethodHandle winGetScreenHeight;
        final MethodHandle mouseOnMove;
        final MethodHandle mouseOnPress;
        final MethodHandle mouseOnButton;
        final MethodHandle mouseButtonInfoCtor;
        final MethodHandle mcCurrentScreen;
        final MethodHandle mcDisplayWidth;
        final MethodHandle mcDisplayHeight;
        final MethodHandle mcGameSettings;
        final MethodHandle settingsGuiScale;
        final MethodHandle guiWidth;
        final MethodHandle guiHeight;
        final MethodHandle guiEventButtonSet;
        final MethodHandle guiLastMouseEventSet;
        final MethodHandle guiMouseClicked;
        final MethodHandle guiMouseMovedOrUp;
        final MethodHandle guiMouseClickMove;

        ClientHandles(int mcVersion, SymbolTable sym, ClassLoader cl, HostDiagRing diag, Set<String> once) {
            this.loader = cl;
            if (mcVersion == HostAbi.MC_1_7_10) {
                this.mcGetWindow = null;
                this.mcMouseHandler = null;
                this.winHandle = null;
                this.winHandleAlt = null;
                this.winGetGuiScale = null;
                this.winGetWidth = null;
                this.winGetHeight = null;
                this.winGetScreenWidth = null;
                this.winGetScreenHeight = null;
                this.mouseOnMove = null;
                this.mouseOnPress = null;
                this.mouseOnButton = null;
                this.mouseButtonInfoCtor = null;
                this.mcCurrentScreen = bindFieldGetterOpt(sym, cl, L_MINECRAFT, "currentScreen", false, diag, once);
                this.mcDisplayWidth = bindFieldGetterOpt(sym, cl, L_MINECRAFT, "displayWidth", false, diag, once);
                this.mcDisplayHeight = bindFieldGetterOpt(sym, cl, L_MINECRAFT, "displayHeight", false, diag, once);
                this.mcGameSettings = bindFieldGetterOpt(sym, cl, L_MINECRAFT, "gameSettings", false, diag, once);
                this.settingsGuiScale = bindFieldGetterOpt(sym, cl, L_GAME_SETTINGS, "guiScale", false, diag, once);
                this.guiWidth = bindFieldGetterOpt(sym, cl, L_GUI_SCREEN, "width", false, diag, once);
                this.guiHeight = bindFieldGetterOpt(sym, cl, L_GUI_SCREEN, "height", false, diag, once);
                this.guiEventButtonSet = bindFieldSetterOpt(sym, cl, L_GUI_SCREEN, "eventButton", false, diag, once);
                this.guiLastMouseEventSet = bindFieldSetterOpt(sym, cl, L_GUI_SCREEN, "lastMouseEvent",
                        false, diag, once);
                this.guiMouseClicked = bindMethodOpt(sym, cl, L_GUI_SCREEN, "mouseClicked",
                        "(III)V", false, diag, once);
                this.guiMouseMovedOrUp = bindMethodOpt(sym, cl, L_GUI_SCREEN, "mouseMovedOrUp",
                        "(III)V", false, diag, once);
                this.guiMouseClickMove = bindMethodOpt(sym, cl, L_GUI_SCREEN, "mouseClickMove",
                        "(IIIJ)V", false, diag, once);
            } else {
                this.mcGetWindow = bindMethodOpt(sym, cl, M_MINECRAFT, "getWindow",
                        "()L" + M_WINDOW + ";", false, diag, once);
                this.mcMouseHandler = bindFieldGetterOpt(sym, cl, M_MINECRAFT, "mouseHandler", false, diag, once);
                if (mcVersion >= HostAbi.MC_26_1_2) {
                    this.winHandle = bindMethodOpt(sym, cl, M_WINDOW, "handle", "()J", false, diag, once);
                    this.winHandleAlt = bindMethodOpt(sym, cl, M_WINDOW, "getWindow", "()J", false, diag, once);
                    MethodHandle scale = bindMethodOpt(sym, cl, M_WINDOW, "getGuiScale", "()I", false, diag, once);
                    if (scale == null) {
                        scale = bindMethodOpt(sym, cl, M_WINDOW, "getGuiScale", "()D", false, diag, once);
                    }
                    this.winGetGuiScale = scale;
                } else {
                    this.winHandle = bindMethodOpt(sym, cl, M_WINDOW, "getWindow", "()J", false, diag, once);
                    this.winHandleAlt = bindMethodOpt(sym, cl, M_WINDOW, "handle", "()J", false, diag, once);
                    MethodHandle scale = bindMethodOpt(sym, cl, M_WINDOW, "getGuiScale", "()D", false, diag, once);
                    if (scale == null) {
                        scale = bindMethodOpt(sym, cl, M_WINDOW, "getGuiScale", "()I", false, diag, once);
                    }
                    this.winGetGuiScale = scale;
                }
                this.winGetWidth = bindMethodOpt(sym, cl, M_WINDOW, "getWidth", "()I", false, diag, once);
                this.winGetHeight = bindMethodOpt(sym, cl, M_WINDOW, "getHeight", "()I", false, diag, once);
                this.winGetScreenWidth = bindMethodOpt(sym, cl, M_WINDOW, "getScreenWidth", "()I", false, diag, once);
                this.winGetScreenHeight = bindMethodOpt(sym, cl, M_WINDOW, "getScreenHeight",
                        "()I", false, diag, once);
                this.mouseOnMove = bindMethodOpt(sym, cl, M_MOUSE_HANDLER, "onMove", "(JDD)V", false, diag, once);
                this.mouseOnPress = bindMethodOpt(sym, cl, M_MOUSE_HANDLER, "onPress", "(JIII)V", false, diag, once);
                this.mouseOnButton = bindMethodOpt(sym, cl, M_MOUSE_HANDLER, "onButton",
                        "(JL" + M_MOUSE_BUTTON_INFO + ";I)V", false, diag, once);
                this.mouseButtonInfoCtor = bindMethodOpt(sym, cl, M_MOUSE_BUTTON_INFO, "<init>",
                        "(II)V", false, diag, once);
                this.mcCurrentScreen = null;
                this.mcDisplayWidth = null;
                this.mcDisplayHeight = null;
                this.mcGameSettings = null;
                this.settingsGuiScale = null;
                this.guiWidth = null;
                this.guiHeight = null;
                this.guiEventButtonSet = null;
                this.guiLastMouseEventSet = null;
                this.guiMouseClicked = null;
                this.guiMouseMovedOrUp = null;
                this.guiMouseClickMove = null;
            }
        }
    }

    private static final class ResolverHandles {
        final ClassLoader loader;
        final MethodHandle itemRegistryGet;
        final MethodHandle registryGetKey;
        final MethodHandle stackCtor2;
        final MethodHandle stackCtor2Item;
        final MethodHandle stackCtor3;
        final MethodHandle itemDefaultStack;
        final MethodHandle stackSetCount;
        final MethodHandle stackDamageSet;
        final MethodHandle stackSetTag;
        final MethodHandle stackTagFieldSet;
        final MethodHandle stackApplyPatch;
        final MethodHandle stackApplyPatchAlt;
        final MethodHandle patchIsEmpty;
        final MethodHandle nbtRead;
        final MethodHandle nbtReadAlt;
        final MethodHandle nbtTrackerCtor;
        final MethodHandle nbtTrackerInfinite;

        ResolverHandles(
                ClassLoader loader,
                MethodHandle itemRegistryGet,
                MethodHandle registryGetKey,
                MethodHandle stackCtor2,
                MethodHandle stackCtor2Item,
                MethodHandle stackCtor3,
                MethodHandle itemDefaultStack,
                MethodHandle stackSetCount,
                MethodHandle stackDamageSet,
                MethodHandle stackSetTag,
                MethodHandle stackTagFieldSet,
                MethodHandle stackApplyPatch,
                MethodHandle stackApplyPatchAlt,
                MethodHandle patchIsEmpty,
                MethodHandle nbtRead,
                MethodHandle nbtReadAlt,
                MethodHandle nbtTrackerCtor,
                MethodHandle nbtTrackerInfinite) {
            this.loader = loader;
            this.itemRegistryGet = itemRegistryGet;
            this.registryGetKey = registryGetKey;
            this.stackCtor2 = stackCtor2;
            this.stackCtor2Item = stackCtor2Item;
            this.stackCtor3 = stackCtor3;
            this.itemDefaultStack = itemDefaultStack;
            this.stackSetCount = stackSetCount;
            this.stackDamageSet = stackDamageSet;
            this.stackSetTag = stackSetTag;
            this.stackTagFieldSet = stackTagFieldSet;
            this.stackApplyPatch = stackApplyPatch;
            this.stackApplyPatchAlt = stackApplyPatchAlt;
            this.patchIsEmpty = patchIsEmpty;
            this.nbtRead = nbtRead;
            this.nbtReadAlt = nbtReadAlt;
            this.nbtTrackerCtor = nbtTrackerCtor;
            this.nbtTrackerInfinite = nbtTrackerInfinite;
        }
    }

    private static ResolverHandles bindResolverHandles(
            int mcVersion, SymbolTable sym, ClassLoader cl, HostDiagRing diag, Set<String> once) {
        if (mcVersion == HostAbi.MC_1_7_10) {
            return new ResolverHandles(
                    cl,
                    bindFieldGetterOpt(sym, cl, L_ITEM, "itemRegistry", true, diag, once),
                    bindMethodOpt(sym, cl, L_REGISTRY_NS, "getNameForObject",
                            "(Ljava/lang/Object;)Ljava/lang/String;", false, diag, once),
                    bindMethodOpt(sym, cl, L_ITEM_STACK, "<init>", "(L" + L_ITEM + ";I)V", false, diag, once),
                    null,
                    bindMethodOpt(sym, cl, L_ITEM_STACK, "<init>", "(L" + L_ITEM + ";II)V", false, diag, once),
                    null,
                    bindFieldSetterOpt(sym, cl, L_ITEM_STACK, "stackSize", false, diag, once),
                    bindFieldSetterOpt(sym, cl, L_ITEM_STACK, "itemDamage", false, diag, once),
                    bindMethodOpt(sym, cl, L_ITEM_STACK, "setTagCompound",
                            "(L" + L_NBT_COMPOUND + ";)V", false, diag, once),
                    bindFieldSetterOpt(sym, cl, L_ITEM_STACK, "stackTagCompound", false, diag, once),
                    null,
                    null,
                    null,
                    bindMethodOpt(sym, cl, L_NBT_TOOLS, "read",
                            "(Ljava/io/DataInput;L" + L_NBT_TRACKER + ";)L" + L_NBT_COMPOUND + ";", true, diag, once),
                    bindMethodOpt(sym, cl, L_NBT_TOOLS, "func_152456_a",
                            "(Ljava/io/DataInput;L" + L_NBT_TRACKER + ";)L" + L_NBT_COMPOUND + ";", true, diag, once),
                    bindMethodOpt(sym, cl, L_NBT_TRACKER, "<init>", "(J)V", false, diag, once),
                    bindFieldGetterOpt(sym, cl, L_NBT_TRACKER, "INFINITE", true, diag, once));
        }
        String keyType = mcVersion >= HostAbi.MC_26_1_2 ? M_IDENTIFIER : M_RESOURCE_LOC;
        String altKeyType = mcVersion >= HostAbi.MC_26_1_2 ? M_RESOURCE_LOC : M_IDENTIFIER;
        MethodHandle regGetKey = bindMethodOpt(sym, cl, M_REGISTRY, "getKey",
                "(Ljava/lang/Object;)L" + keyType + ";", false, diag, once);
        if (regGetKey == null) {
            regGetKey = bindMethodOpt(sym, cl, M_REGISTRY, "getKey",
                    "(Ljava/lang/Object;)L" + altKeyType + ";", false, diag, once);
        }
        return new ResolverHandles(
                cl,
                bindFieldGetterOpt(sym, cl, M_BUILT_IN_REG, "ITEM", true, diag, once),
                regGetKey,
                bindMethodOpt(sym, cl, M_ITEM_STACK, "<init>", "(L" + M_ITEM_LIKE + ";I)V", false, diag, once),
                bindMethodOpt(sym, cl, M_ITEM_STACK, "<init>", "(L" + M_ITEM + ";I)V", false, diag, once),
                null,
                bindMethodOpt(sym, cl, M_ITEM, "getDefaultInstance", "()L" + M_ITEM_STACK + ";", false, diag, once),
                bindMethodOpt(sym, cl, M_ITEM_STACK, "setCount", "(I)V", false, diag, once),
                null,
                null,
                null,
                bindMethodOpt(sym, cl, M_ITEM_STACK, "applyComponentsAndValidate",
                        "(L" + M_DATA_PATCH + ";)V", false, diag, once),
                bindMethodOpt(sym, cl, M_ITEM_STACK, "applyComponents",
                        "(L" + M_DATA_PATCH + ";)V", false, diag, once),
                bindMethodOpt(sym, cl, M_DATA_PATCH, "isEmpty", "()Z", false, diag, once),
                null,
                null,
                null,
                null);
    }

    private ServerHandles ensureServerHandles(Object server) {
        ClassLoader cl = explicitLoader != null ? explicitLoader : server.getClass().getClassLoader();
        if (cl == null) {
            cl = HostWorldActions.class.getClassLoader();
        }
        ServerHandles cur = cachedServerHandles;
        if (cur != null && cur.loader == cl) {
            return cur;
        }
        ServerHandles bound = new ServerHandles(mcVersion, symbols, cl, diag, loggedOnceKeys);
        cachedServerHandles = bound;
        return bound;
    }

    private ClientHandles ensureClientHandles(Object mc) {
        ClassLoader cl = explicitLoader != null ? explicitLoader : mc.getClass().getClassLoader();
        if (cl == null) {
            cl = HostWorldActions.class.getClassLoader();
        }
        ClientHandles cur = cachedClientHandles;
        if (cur != null && cur.loader == cl) {
            return cur;
        }
        ClientHandles bound = new ClientHandles(mcVersion, symbols, cl, diag, loggedOnceKeys);
        cachedClientHandles = bound;
        return bound;
    }

    private static MethodHandle bindMethodOpt(
            SymbolTable sym,
            ClassLoader cl,
            String owner,
            String name,
            String mojangDesc,
            boolean isStatic,
            HostDiagRing diag,
            Set<String> once) {
        String obfOwner = sym.findClass(owner);
        if (obfOwner == null || obfOwner.isEmpty()) {
            return null;
        }
        SymbolTable.Entry entry = sym.findMethod(owner, name, mojangDesc);
        String obfName;
        String obfDesc;
        if (entry != null) {
            obfName = entry.name();
            obfDesc = (entry.desc() != null && !entry.desc().isEmpty() && !entry.isIdentity())
                    ? entry.desc()
                    : remapDescriptorStrict(mojangDesc, sym);
        } else if ("<init>".equals(name)) {
            obfName = "<init>";
            obfDesc = remapDescriptorStrict(mojangDesc, sym);
        } else {
            return null;
        }
        if (obfDesc == null) {
            return null;
        }
        if (entry != null && !entry.isIdentity()) {
            try {
                return sym.bindMethod(cl, LOOKUP, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException firstErr) {
                MethodHandle priv = unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic, diag, once);
                if (priv != null) {
                    return priv;
                }
                logOnceInfo(diag, once, "HWA_BIND_MISS", owner + "." + name + ": " + firstErr.getMessage());
                return null;
            }
        }
        return unreflectMethod(cl, owner, name, obfOwner, obfName, obfDesc, isStatic, diag, once);
    }

    private static MethodHandle unreflectMethod(
            ClassLoader cl,
            String owner,
            String name,
            String obfOwner,
            String obfName,
            String obfDesc,
            boolean isStatic,
            HostDiagRing diag,
            Set<String> once) {
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
            MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, cl);
            Class<?>[] params = mt.parameterArray();
            if ("<init>".equals(obfName)) {
                Constructor<?> ctor = cls.getDeclaredConstructor(params);
                ctor.setAccessible(true);
                return LOOKUP.unreflectConstructor(ctor);
            }
            Method m = findDeclaredMethod(cls, obfName, params, mt.returnType(), isStatic);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            return LOOKUP.unreflect(m);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            logOnceInfo(diag, once, "HWA_UNREFLECT_FAIL", owner + "." + name + ": " + e);
            return null;
        }
    }

    private static Method findDeclaredMethod(
            Class<?> start, String name, Class<?>[] params, Class<?> returnType, boolean isStatic) {
        Class<?> cur = start;
        while (cur != null) {
            Method[] methods = cur.getDeclaredMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (Modifier.isStatic(m.getModifiers()) == isStatic
                        && m.getName().equals(name)
                        && m.getReturnType().equals(returnType)
                        && Arrays.equals(m.getParameterTypes(), params)) {
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        if (!isStatic) {
            Set<Class<?>> visited = new HashSet<Class<?>>();
            return findInterfaceMethod(start, name, params, returnType, visited);
        }
        return null;
    }

    private static Method findInterfaceMethod(
            Class<?> cls, String name, Class<?>[] params, Class<?> returnType, Set<Class<?>> visited) {
        if (cls == null) {
            return null;
        }
        Class<?>[] ifaces = cls.getInterfaces();
        for (int i = 0; i < ifaces.length; i++) {
            Class<?> iface = ifaces[i];
            if (!visited.add(iface)) {
                continue;
            }
            Method[] methods = iface.getDeclaredMethods();
            for (int j = 0; j < methods.length; j++) {
                Method m = methods[j];
                if (!Modifier.isStatic(m.getModifiers())
                        && m.getName().equals(name)
                        && m.getReturnType().equals(returnType)
                        && Arrays.equals(m.getParameterTypes(), params)) {
                    return m;
                }
            }
            Method nested = findInterfaceMethod(iface, name, params, returnType, visited);
            if (nested != null) {
                return nested;
            }
        }
        return findInterfaceMethod(cls.getSuperclass(), name, params, returnType, visited);
    }

    private static MethodHandle bindFieldGetterOpt(
            SymbolTable sym,
            ClassLoader cl,
            String owner,
            String name,
            boolean isStatic,
            HostDiagRing diag,
            Set<String> once) {
        return bindFieldOpt(sym, cl, owner, name, isStatic, true, diag, once);
    }

    private static MethodHandle bindFieldSetterOpt(
            SymbolTable sym,
            ClassLoader cl,
            String owner,
            String name,
            boolean isStatic,
            HostDiagRing diag,
            Set<String> once) {
        return bindFieldOpt(sym, cl, owner, name, isStatic, false, diag, once);
    }

    private static MethodHandle bindFieldOpt(
            SymbolTable sym,
            ClassLoader cl,
            String owner,
            String name,
            boolean isStatic,
            boolean getter,
            HostDiagRing diag,
            Set<String> once) {
        String obfOwner = sym.findClass(owner);
        if (obfOwner == null || obfOwner.isEmpty()) {
            return null;
        }
        SymbolTable.Entry entry = sym.findField(owner, name);
        if (entry == null) {
            return null;
        }
        try {
            return getter
                    ? sym.bindFieldGetter(cl, LOOKUP, owner, name, isStatic)
                    : sym.bindFieldSetter(cl, LOOKUP, owner, name, isStatic);
        } catch (IllegalStateException firstErr) {
            try {
                Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, cl);
                Field f = findDeclaredField(cls, entry.name(), isStatic);
                if (f == null) {
                    logOnceInfo(diag, once, "HWA_FIELD_MISS", owner + "." + name + ": " + firstErr.getMessage());
                    return null;
                }
                f.setAccessible(true);
                return getter ? LOOKUP.unreflectGetter(f) : LOOKUP.unreflectSetter(f);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                logOnceInfo(diag, once, "HWA_FIELD_UNREFLECT_FAIL", owner + "." + name + ": " + e);
                return null;
            }
        }
    }

    private static Field findDeclaredField(Class<?> start, String name, boolean isStatic) {
        Class<?> cur = start;
        while (cur != null) {
            try {
                Field f = cur.getDeclaredField(name);
                if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
                // Walk superclass hierarchy below.
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static Object readStaticFieldOpt(
            SymbolTable sym, ClassLoader cl, String owner, String name, HostDiagRing diag, Set<String> once) {
        MethodHandle mh = bindFieldGetterOpt(sym, cl, owner, name, true, diag, once);
        if (mh == null) {
            return null;
        }
        try {
            return mh.invoke();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logOnceInfo(diag, once, "HWA_STATIC_READ_FAIL", owner + "." + name + ": " + t);
            return null;
        }
    }

    private static String remapDescriptorStrict(String mojangDesc, SymbolTable sym) {
        if (mojangDesc == null || mojangDesc.isEmpty()) {
            return mojangDesc;
        }
        int firstL = mojangDesc.indexOf('L');
        if (firstL < 0) {
            return mojangDesc;
        }
        StringBuilder sb = new StringBuilder(mojangDesc.length() + 16);
        int i = 0;
        int len = mojangDesc.length();
        while (i < len) {
            char c = mojangDesc.charAt(i);
            if (c == 'L') {
                int semi = mojangDesc.indexOf(';', i + 1);
                if (semi < 0) {
                    return null;
                }
                String orig = mojangDesc.substring(i + 1, semi);
                String mapped = sym.findClass(orig);
                if (mapped == null) {
                    if (orig.startsWith("net/minecraft/") || orig.startsWith("com/mojang/")) {
                        return null;
                    }
                    sb.append('L').append(orig).append(';');
                } else {
                    sb.append('L').append(mapped).append(';');
                }
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Invocation, diagnostics, and low-level helpers
    // -------------------------------------------------------------------------

    private Object invokeObj0(MethodHandle mh, Object target, String site) {
        if (mh == null || target == null) {
            return null;
        }
        try {
            return mh.invoke(target);
        } catch (Throwable t) {
            recordThrowable("HWA_INVOKE_ERR", site, t);
            return null;
        }
    }

    private int readInt0(MethodHandle mh, Object target, int fallback, String site) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).intValue() : fallback;
        } catch (Throwable t) {
            recordThrowable("HWA_INVOKE_ERR", site, t);
            return fallback;
        }
    }

    private float readFloat0(MethodHandle mh, Object target, float fallback, String site) {
        if (mh == null || target == null) {
            return fallback;
        }
        try {
            Object v = mh.invoke(target);
            return v instanceof Number ? ((Number) v).floatValue() : fallback;
        } catch (Throwable t) {
            recordThrowable("HWA_INVOKE_ERR", site, t);
            return fallback;
        }
    }

    private void recordThrowable(String code, String site, Throwable t) {
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
        errorCount.incrementAndGet();
        diag.error(code, site + ": " + t);
    }

    private void logOnceWarn(String code, String message) {
        if (loggedOnceKeys.size() < MAX_LOGGED_ONCE_KEYS && loggedOnceKeys.add("W:" + code + ":" + message)) {
            diag.warn(code, message);
        }
    }

    private void logOnceError(String code, String message) {
        if (loggedOnceKeys.size() < MAX_LOGGED_ONCE_KEYS && loggedOnceKeys.add("E:" + code + ":" + message)) {
            diag.error(code, message);
        }
    }

    private static void logOnceInfo(HostDiagRing diag, Set<String> once, String code, String message) {
        if (once.size() < MAX_LOGGED_ONCE_KEYS && once.add("I:" + code + ":" + message)) {
            diag.info(code, message);
        }
    }

    private static void validateMcVersion(int mcVersion) {
        if (mcVersion != HostAbi.MC_1_7_10
                && mcVersion != HostAbi.MC_1_21_1
                && mcVersion != HostAbi.MC_26_1_2) {
            throw new IllegalArgumentException("Unsupported mcVersion: " + mcVersion);
        }
    }

    private static String normalizeResourceId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.indexOf(':') < 0) {
            return DEFAULT_NAMESPACE + ":" + trimmed.toLowerCase(Locale.ROOT);
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    private static boolean isValidSlice(byte[] buf, int offset, int length) {
        return buf != null && offset >= 0 && length >= 0 && offset <= buf.length - length;
    }

    private static int getLe16u(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    private static void putLe16(byte[] d, int i, int v) {
        d[i] = (byte) (v & 0xFF);
        d[i + 1] = (byte) ((v >>> 8) & 0xFF);
    }

    private static void putLe64(byte[] d, int i, long v) {
        Xxh64.putLe32(d, i, (int) v);
        Xxh64.putLe32(d, i + 4, (int) (v >>> 32));
    }
}
