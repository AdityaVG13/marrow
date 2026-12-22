package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Standalone, pure-Java-8 server-side vanilla JEI {@code [+]} recipe-transfer
 * and OP-gated utility bridge ({@code JEI-P0-2}).
 *
 * <p>Covers:
 * <ul>
 *   <li>{@link VanillaMenuLayout}: classifies vanilla server container menus
 *       across Minecraft 1.7.10, 1.21.1, and 26.1.2 using {@link SymbolTable}
 *       or canonical internal class names (zero hardcoded obfuscated literals).</li>
 *   <li>Exact little-endian wire codecs for {@link JeiTransferC2s} (opcode 7,
 *       22 B), {@link JeiTransferC2sV2} (opcode 11, 30 B), and
 *       {@link JeiTransferResultS2c} (opcode 10, 48 B) matching
 *       {@code packages/game/net/screen_session.blood}, plus {@code JUT1}/{@code JUT2}/{@code JUP1}
 *       utility packet decoders matching {@code mods/jei/utility.blood} and Minecraft 1.7.10
 *       custom-payload channel/frame bounds helpers.</li>
 *   <li>Mass-conserving, atomic dry-run/commit recipe transfer via
 *       {@link #executeTransfer(MenuOps, VanillaMenuLayout, TransferRequest, RecipeSlot[])}.</li>
 *   <li>Reflective {@link MethodHandle} {@link ReflectiveMenuOps} and
 *       {@link ReflectiveUtilityOps} adapters bound solely through {@link SymbolTable}.</li>
 *   <li>Fail-closed, OP/Creative-gated utility actions ({@link UtilityAction}).</li>
 * </ul>
 */
public final class VanillaJeiTransferBridge {
    /** Canonical custom payload channel for JEI recipe-transfer packets. */
    public static final String RECIPE_TRANSFER_CHANNEL = "marrow:recipe_transfer";
    /** Canonical custom payload channel for JEI utility/cheat packets. */
    public static final String UTILITY_CHANNEL = "marrow:jei_utility";
    /** Maximum channel identifier length in UTF-16 code units accepted by Minecraft 1.7.10 custom-payload packets. */
    public static final int LEGACY_17_MAX_CHANNEL_LEN = 20;
    /** Maximum UTF-8 encoded channel byte length accepted by Minecraft 1.7.10 {@code PacketBuffer.readStringFromBuffer(20)}. */
    public static final int LEGACY_17_MAX_CHANNEL_UTF8_BYTES = LEGACY_17_MAX_CHANNEL_LEN * 4;
    /**
     * Maximum client-to-server payload length accepted by Minecraft 1.7.10 {@code C17PacketCustomPayload}.
     *
     * <p>{@code C17PacketCustomPayload} throws at {@code >= 32767} bytes in its constructor and
     * reads a signed 16-bit length, allocating payload bytes only for {@code 0 < len < 32767}
     * (leaving length {@code 0} as {@code null} on decode).
     */
    public static final int LEGACY_17_MAX_C2S_PAYLOAD_BYTES = 32_766;
    /**
     * Maximum server-to-client wire payload length accepted by Minecraft 1.7.10
     * {@code S3FPacketCustomPayload} without wrapping its unsigned 16-bit length field.
     */
    public static final int LEGACY_17_MAX_PAYLOAD_BYTES = 65_535;
    /** Shortened Minecraft 1.7.10 wire channel mapping for {@link #RECIPE_TRANSFER_CHANNEL} (13 chars). */
    public static final String CHANNEL_LEGACY_17 = "marrow:jei_tx";
    /** Shortened Minecraft 1.7.10 wire channel mapping for {@link #UTILITY_CHANNEL} (15 chars). */
    public static final String UTILITY_CHANNEL_LEGACY_17 = "marrow:jei_util";

    /** Wire opcode for legacy client-to-server JEI transfer requests ({@code PKT_JEI_TRANSFER_C2S}). */
    public static final int PKT_JEI_TRANSFER_C2S = 7;
    /** Wire opcode for server-to-client JEI transfer results ({@code PKT_JEI_TRANSFER_RESULT_S2C}). */
    public static final int PKT_JEI_TRANSFER_RESULT_S2C = 10;
    /** Wire opcode for extended client-to-server JEI transfer requests ({@code PKT_JEI_TRANSFER_V2_C2S}). */
    public static final int PKT_JEI_TRANSFER_V2_C2S = 11;

    /** Fixed header size in bytes shared by every screen packet. */
    public static final int SCREEN_PKT_HEADER_BYTES = 17;
    /** Fixed encoded byte length of {@link JeiTransferC2s} (17 header + 5 body). */
    public static final int JEI_TRANSFER_V1_C2S_BYTES = 22;
    /** Fixed encoded byte length of {@link JeiTransferC2sV2} (17 header + 13 body). */
    public static final int JEI_TRANSFER_V2_C2S_BYTES = 30;
    /** Fixed encoded byte length of {@link JeiTransferResultS2c} (17 header + 31 body). */
    public static final int JEI_TRANSFER_RESULT_S2C_BYTES = 48;

    /** Highest valid {@link TransferMode} wire tag ({@code 0..3}). */
    public static final int JEI_TRANSFER_MODE_MAX = 3;
    /** Highest valid {@link JeiTransferStatus} wire tag ({@code 0..9}). */
    public static final int JEI_TRANSFER_STATUS_MAX = 9;

    /** Maximum craft batch count for {@link TransferMode#CRAFT_STACK}. */
    public static final int TRANSFER_CRAFT_STACK_CAP = 64;
    /** Default stack size cap when a host stack or slot reports {@code <= 0}. */
    public static final int DEFAULT_MAX_STACK = 64;
    /** Number of main + hotbar player inventory slots inside every vanilla menu layout. */
    public static final int PLAYER_INV_SLOT_COUNT = 36;
    /** Number of main (non-hotbar) player inventory slots. */
    public static final int PLAYER_MAIN_SLOT_COUNT = 27;

    /** Little-endian magic for 24-byte {@code JUT1} utility packets. */
    public static final int UTILITY_MAGIC = 0x4A555431;
    /** Wire protocol version for {@code JUT1} utility packets. */
    public static final int UTILITY_VERSION = 1;
    /** Fixed byte length of a {@code JUT1} utility packet. */
    public static final int UTILITY_PACKET_BYTES = 24;
    /** Little-endian magic for 36-byte sequenced {@code JUP1} utility envelopes. */
    public static final int UTILITY_PKT_MAGIC = 0x4A555031;
    /** Wire protocol version for {@code JUP1} utility envelopes. */
    public static final int UTILITY_PKT_VERSION = 1;
    /** Fixed byte length of a sequenced {@code JUP1} utility envelope. */
    public static final int UTILITY_PKT_BYTES = 36;
    /** Little-endian magic for 32-byte {@code JUT2} extended cheat-give packets. */
    public static final int UTILITY_GIVE_EX_MAGIC = 0x4A555432;
    /** Wire protocol version for {@code JUT2} extended cheat-give packets. */
    public static final int UTILITY_GIVE_EX_VERSION = 1;
    /** Fixed byte length of a {@code JUT2} extended cheat-give packet. */
    public static final int UTILITY_GIVE_EX_BYTES = 32;
    /** Number of player hotbar slots ({@code 0..8}) addressed by {@code JUT2} hotbar placement. */
    public static final int UTILITY_HOTBAR_SLOTS = 9;
    /** Sentinel hotbar slot index on {@link UtilityRequest} when no hotbar slot is targeted. */
    public static final int UTILITY_NO_HOTBAR_SLOT = -1;
    /** Wire target tag for inserting a {@code JUT2} grant into player inventory ({@code UT_TARGET_INVENTORY}). */
    public static final int UTILITY_GIVE_TARGET_INVENTORY = 0;
    /** Wire target tag for placing a {@code JUT2} grant onto the player's carried cursor ({@code UT_TARGET_MOUSE_PICKUP}). */
    public static final int UTILITY_GIVE_TARGET_CURSOR = 1;
    /** Wire target tag for placing a {@code JUT2} grant into hotbar slot {@code 0..8} ({@code UT_TARGET_HOTBAR}). */
    public static final int UTILITY_GIVE_TARGET_HOTBAR_SLOT = 2;
    /** Highest valid {@code JUT2} target wire tag ({@code 0..2}). */
    public static final int UTILITY_GIVE_TARGET_MAX = UTILITY_GIVE_TARGET_HOTBAR_SLOT;
    /** Default {@code JUT2} resource kind tag for items ({@code 0}, matching {@code content.RES_KIND_ITEM}). */
    public static final int UTILITY_GIVE_KIND_ITEM = 0;
    /** {@code JUT2} resource kind tag for blocks ({@code 1}, matching {@code content.RES_KIND_BLOCK}). */
    public static final int UTILITY_GIVE_KIND_BLOCK = 1;
    /** {@code JUT2} resource kind tag for fluids ({@code 2}, matching {@code content.RES_KIND_FLUID}). */
    public static final int UTILITY_GIVE_KIND_FLUID = 2;
    /** {@code JUT2} resource kind tag for chemicals ({@code 3}, matching {@code content.RES_KIND_CHEMICAL}). */
    public static final int UTILITY_GIVE_KIND_CHEMICAL = 3;
    /** {@code JUT2} resource kind tag for energy ({@code 4}, matching {@code content.RES_KIND_ENERGY}). */
    public static final int UTILITY_GIVE_KIND_ENERGY = 4;
    /** {@code JUT2} resource kind tag for entities ({@code 5}, matching {@code content.RES_KIND_ENTITY}). */
    public static final int UTILITY_GIVE_KIND_ENTITY = 5;
    /** {@code JUT2} resource kind tag for biomes ({@code 6}, matching {@code content.RES_KIND_BIOME}). */
    public static final int UTILITY_GIVE_KIND_BIOME = 6;
    /** Maximum unsigned wire value for the {@code JUT2} resource kind byte ({@code 0..255}). */
    public static final int UTILITY_GIVE_KIND_MAX = 0xFF;

    /** Minimum vanilla operator permission level required for utility actions. */
    public static final int REQUIRED_OP_LEVEL = 2;
    /** Ticks in one full Minecraft day-night cycle. */
    public static final long UTILITY_DAY_TICKS = 24000L;
    /** Default weather duration in ticks (5 minutes) when toggling or setting weather. */
    public static final int DEFAULT_WEATHER_DURATION_TICKS = 6000;
    /**
     * Maximum item count allowed in a single {@link UtilityAction#GIVE_ITEM}, {@code JUT1}, or
     * {@code JUT2} ({@link CheatGiveRequest}) request ({@code 36 * 64 = 2304}, one full player
     * inventory, matching {@code JHK_MAX_GIVE_COUNT} in {@code mods/jei/hooks.blood}).
     *
     * <p>Decoders validate the full signed 64-bit wire count against {@code [1..MAX_GIVE_COUNT]}
     * via {@link #isValidGiveCount(long)} before narrowing to {@code int}. Both Java and Blood
     * ({@code mods/jei/utility.blood}) decoders share this {@code 2304} upper-bound contract.
     */
    public static final int MAX_GIVE_COUNT = PLAYER_INV_SLOT_COUNT * DEFAULT_MAX_STACK;
    /** Full vanilla player food level restored by {@link UtilityAction#FEED}. */
    public static final int MAX_FOOD_LEVEL = 20;
    /** Full vanilla player saturation level restored by {@link UtilityAction#FEED}. */
    public static final float MAX_SATURATION_LEVEL = 20.0f;

    /** Status code returned when a utility action succeeds. */
    public static final int UTILITY_STATUS_OK = 200;
    /** Status code returned when a utility request or packet is malformed. */
    public static final int UTILITY_STATUS_BAD_REQUEST = 400;
    /** Status code returned when the player lacks permission for a utility action. */
    public static final int UTILITY_STATUS_FORBIDDEN = 403;
    /** Status code returned when an authorized action has no bound host operation. */
    public static final int UTILITY_STATUS_UNAVAILABLE = 503;

    /** Named slot index constants for {@link VanillaMenuLayout}. */
    public static final int CRAFTING_RESULT_SLOT = 0;
    public static final int FURNACE_INPUT_SLOT = 0;
    public static final int FURNACE_FUEL_SLOT = 1;
    public static final int FURNACE_RESULT_SLOT = 2;
    public static final int BREWING_BOTTLE_FIRST = 0;
    public static final int BREWING_BOTTLE_LAST = 2;
    public static final int BREWING_INGREDIENT_SLOT = 3;
    public static final int BREWING_BLAZE_SLOT = 4;
    public static final int STONECUTTER_INPUT_SLOT = 0;
    public static final int STONECUTTER_RESULT_SLOT = 1;
    public static final int SMITHING_TEMPLATE_SLOT = 0;
    public static final int SMITHING_BASE_SLOT = 1;
    public static final int SMITHING_ADDITION_SLOT = 2;
    public static final int SMITHING_RESULT_SLOT = 3;
    public static final int ANVIL_LEFT_SLOT = 0;
    public static final int ANVIL_RIGHT_SLOT = 1;
    public static final int ANVIL_RESULT_SLOT = 2;
    public static final int GRINDSTONE_TOP_SLOT = 0;
    public static final int GRINDSTONE_BOTTOM_SLOT = 1;
    public static final int GRINDSTONE_RESULT_SLOT = 2;

    private static final int SS_JEI_FLAG_MAX_TRANSFER = 0x01;
    private static final int SS_JEI_V1_RESERVED_MASK = 0xFE;
    private static final int SS_JEI_V2_MODE_MASK = 0x03;
    private static final int SS_JEI_V2_FLAG_PARTIAL_GHOST = 0x04;
    private static final int SS_JEI_V2_RESERVED_MASK = 0xF8;
    private static final int SS_JEI_RES_FLAG_CHANGED = 0x04;
    private static final int SS_JEI_RES_RESERVED_MASK = 0xF8;

    private static final int UT_OP_TIME_DAWN = 0;
    private static final int UT_OP_TIME_NOON = 1;
    private static final int UT_OP_TIME_DUSK = 2;
    private static final int UT_OP_TIME_MIDNIGHT = 3;
    private static final int UT_OP_TOGGLE_RAIN = 4;
    private static final int UT_OP_HEAL = 5;
    private static final int UT_OP_MODE_SURVIVAL = 6;
    private static final int UT_OP_MODE_CREATIVE = 7;
    private static final int UT_OP_MODE_ADVENTURE = 8;
    private static final int UT_OP_TRASH_CURSOR = 10;
    private static final int UT_OP_GIVE_ITEM = 12;

    private static final long TIME_DAWN = 0L;
    private static final long TIME_NOON = 6000L;
    private static final long TIME_DUSK = 12000L;
    private static final long TIME_MIDNIGHT = 18000L;

    private static final long UNKNOWN_ITEM_HASH = Xxh64.hash("marrow:unknown_unmapped_item");
    private static final RecipeSlot[] EMPTY_RECIPE = new RecipeSlot[0];
    private static final long[] EMPTY_LONGS = new long[0];

    // Canonical internal JVM names for modern Minecraft (1.21.1 / 26.1.2).
    private static final String MOJ_ABSTRACT_MENU = "net/minecraft/world/inventory/AbstractContainerMenu";
    private static final String MOJ_SLOT = "net/minecraft/world/inventory/Slot";
    private static final String MOJ_ITEM_STACK = "net/minecraft/world/item/ItemStack";
    private static final String MOJ_ITEM_INSTANCE = "net/minecraft/world/item/ItemInstance";
    private static final String MOJ_ITEM = "net/minecraft/world/item/Item";
    private static final String MOJ_DATA_COMPONENT_PATCH = "net/minecraft/core/component/DataComponentPatch";
    private static final String MOJ_ENTITY = "net/minecraft/world/entity/Entity";
    private static final String MOJ_LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
    private static final String MOJ_PLAYER = "net/minecraft/world/entity/player/Player";
    private static final String MOJ_SERVER_PLAYER = "net/minecraft/server/level/ServerPlayer";
    private static final String MOJ_CONTAINER = "net/minecraft/world/Container";
    private static final String MOJ_INVENTORY = "net/minecraft/world/entity/player/Inventory";
    private static final String MOJ_ABILITIES = "net/minecraft/world/entity/player/Abilities";
    private static final String MOJ_FOOD_DATA = "net/minecraft/world/food/FoodData";
    private static final String MOJ_LEVEL = "net/minecraft/world/level/Level";
    private static final String MOJ_SERVER_LEVEL = "net/minecraft/server/level/ServerLevel";
    private static final String MOJ_GAME_TYPE = "net/minecraft/world/level/GameType";
    private static final String MOJ_CMD_SOURCE = "net/minecraft/commands/CommandSourceStack";
    private static final String MOJ_PERMISSION = "net/minecraft/server/permissions/Permission";
    private static final String MOJ_PERMISSION_SET = "net/minecraft/server/permissions/PermissionSet";
    private static final String MOJ_PERMISSIONS = "net/minecraft/server/permissions/Permissions";

    // Canonical internal JVM names for legacy Minecraft (1.7.10 MCP).
    private static final String MCP17_CONTAINER = "net/minecraft/inventory/Container";
    private static final String MCP17_IINVENTORY = "net/minecraft/inventory/IInventory";
    private static final String MCP17_SLOT = "net/minecraft/inventory/Slot";
    private static final String MCP17_ITEM_STACK = "net/minecraft/item/ItemStack";
    private static final String MCP17_ITEM = "net/minecraft/item/Item";
    private static final String MCP17_ENTITY_LIVING_BASE = "net/minecraft/entity/EntityLivingBase";
    private static final String MCP17_ENTITY_PLAYER = "net/minecraft/entity/player/EntityPlayer";
    private static final String MCP17_ENTITY_PLAYER_MP = "net/minecraft/entity/player/EntityPlayerMP";
    private static final String MCP17_INVENTORY_PLAYER = "net/minecraft/entity/player/InventoryPlayer";
    private static final String MCP17_CAPABILITIES = "net/minecraft/entity/player/PlayerCapabilities";
    private static final String MCP17_FOOD_STATS = "net/minecraft/util/FoodStats";
    private static final String MCP17_WORLD = "net/minecraft/world/World";
    private static final String MCP17_WORLD_SERVER = "net/minecraft/world/WorldServer";
    private static final String MCP17_WORLD_INFO = "net/minecraft/world/storage/WorldInfo";
    private static final String MCP17_GAME_TYPE = "net/minecraft/world/WorldSettings$GameType";
    private static final String MCP17_IIWM = "net/minecraft/server/management/ItemInWorldManager";

    private VanillaJeiTransferBridge() {}

    // -----------------------------------------------------------------------
    // 1. Vanilla menu classification and slot mapping
    // -----------------------------------------------------------------------

    /** Semantic role of a single slot inside a {@link VanillaMenuLayout}. */
    public enum SlotRole {
        GRID_INPUT,
        MACHINE_INPUT,
        FUEL,
        BOTTLE,
        INGREDIENT,
        BLAZE_POWDER,
        TEMPLATE,
        BASE,
        ADDITION,
        ANVIL_LEFT,
        ANVIL_RIGHT,
        GRINDSTONE_TOP,
        GRINDSTONE_BOTTOM,
        RESULT,
        PLAYER_MAIN,
        PLAYER_HOTBAR,
        OTHER
    }

    /**
     * Canonical slot layout for supported vanilla server container menus across
     * Minecraft 1.7.10, 1.21.1, and 26.1.2.
     */
    public enum VanillaMenuLayout {
        /** {@code CraftingMenu} / {@code ContainerWorkbench}: 3x3 grid 1..9, result 0, inv 10..45. */
        CRAFTING(
            "net/minecraft/world/inventory/CraftingMenu",
            "net/minecraft/inventory/ContainerWorkbench",
            "minecraft:crafting",
            CRAFTING_RESULT_SLOT,
            new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9},
            3, 3, 10, 45, 46, true
        ),
        /** {@code InventoryMenu} / {@code ContainerPlayer}: 2x2 grid 1..4, result 0, inv 9..44. */
        INVENTORY(
            "net/minecraft/world/inventory/InventoryMenu",
            "net/minecraft/inventory/ContainerPlayer",
            "minecraft:crafting",
            CRAFTING_RESULT_SLOT,
            new int[] {1, 2, 3, 4},
            2, 2, 9, 44, 45, true
        ),
        /** {@code FurnaceMenu} / {@code ContainerFurnace}: input 0, fuel 1, result 2, inv 3..38. */
        FURNACE(
            "net/minecraft/world/inventory/FurnaceMenu",
            "net/minecraft/inventory/ContainerFurnace",
            "minecraft:smelting",
            FURNACE_RESULT_SLOT,
            new int[] {FURNACE_INPUT_SLOT, FURNACE_FUEL_SLOT},
            0, 0, 3, 38, 39, false
        ),
        /** {@code BlastFurnaceMenu}: input 0, fuel 1, result 2, inv 3..38. */
        BLAST_FURNACE(
            "net/minecraft/world/inventory/BlastFurnaceMenu",
            null,
            "minecraft:blasting",
            FURNACE_RESULT_SLOT,
            new int[] {FURNACE_INPUT_SLOT, FURNACE_FUEL_SLOT},
            0, 0, 3, 38, 39, false
        ),
        /** {@code SmokerMenu}: input 0, fuel 1, result 2, inv 3..38. */
        SMOKER(
            "net/minecraft/world/inventory/SmokerMenu",
            null,
            "minecraft:smoking",
            FURNACE_RESULT_SLOT,
            new int[] {FURNACE_INPUT_SLOT, FURNACE_FUEL_SLOT},
            0, 0, 3, 38, 39, false
        ),
        /** {@code BrewingStandMenu} (1.21.1 / 26.1.2): bottles 0..2, ingredient 3, blaze 4, inv 5..40. */
        BREWING_STAND(
            "net/minecraft/world/inventory/BrewingStandMenu",
            null,
            "minecraft:brewing",
            -1,
            new int[] {0, 1, 2, BREWING_INGREDIENT_SLOT, BREWING_BLAZE_SLOT},
            0, 0, 5, 40, 41, false
        ),
        /** {@code ContainerBrewingStand} (1.7.10, no blaze slot): bottles 0..2, ingredient 3, inv 4..39. */
        BREWING_STAND_17(
            null,
            "net/minecraft/inventory/ContainerBrewingStand",
            "minecraft:brewing",
            -1,
            new int[] {0, 1, 2, BREWING_INGREDIENT_SLOT},
            0, 0, 4, 39, 40, false
        ),
        /** {@code StonecutterMenu}: input 0, result 1, inv 2..37. */
        STONECUTTER(
            "net/minecraft/world/inventory/StonecutterMenu",
            null,
            "minecraft:stonecutting",
            STONECUTTER_RESULT_SLOT,
            new int[] {STONECUTTER_INPUT_SLOT},
            0, 0, 2, 37, 38, true
        ),
        /** {@code SmithingMenu}: template 0, base 1, addition 2, result 3, inv 4..39. */
        SMITHING(
            "net/minecraft/world/inventory/SmithingMenu",
            null,
            "minecraft:smithing_transform",
            SMITHING_RESULT_SLOT,
            new int[] {SMITHING_TEMPLATE_SLOT, SMITHING_BASE_SLOT, SMITHING_ADDITION_SLOT},
            0, 0, 4, 39, 40, true
        ),
        /** {@code AnvilMenu} / {@code ContainerRepair}: left 0, right 1, result 2, inv 3..38. */
        ANVIL(
            "net/minecraft/world/inventory/AnvilMenu",
            "net/minecraft/inventory/ContainerRepair",
            "minecraft:anvil",
            ANVIL_RESULT_SLOT,
            new int[] {ANVIL_LEFT_SLOT, ANVIL_RIGHT_SLOT},
            0, 0, 3, 38, 39, true
        ),
        /** {@code GrindstoneMenu}: top 0, bottom 1, result 2, inv 3..38. */
        GRINDSTONE(
            "net/minecraft/world/inventory/GrindstoneMenu",
            null,
            "minecraft:grindstone",
            GRINDSTONE_RESULT_SLOT,
            new int[] {GRINDSTONE_TOP_SLOT, GRINDSTONE_BOTTOM_SLOT},
            0, 0, 3, 38, 39, true
        );

        private final String canonicalModern;
        private final String canonicalLegacy17;
        private final String defaultCategoryId;
        private final long defaultCategoryHash;
        private final int resultSlot;
        private final int[] inputSlots;
        private final int gridW;
        private final int gridH;
        private final int playerInvStart;
        private final int playerInvEnd;
        private final int minSlotCount;
        private final boolean clearsUntargetedInputs;

        VanillaMenuLayout(
            String canonicalModern,
            String canonicalLegacy17,
            String defaultCategoryId,
            int resultSlot,
            int[] inputSlots,
            int gridW,
            int gridH,
            int playerInvStart,
            int playerInvEnd,
            int minSlotCount,
            boolean clearsUntargetedInputs
        ) {
            this.canonicalModern = canonicalModern;
            this.canonicalLegacy17 = canonicalLegacy17;
            this.defaultCategoryId = defaultCategoryId;
            this.defaultCategoryHash = Xxh64.hash(defaultCategoryId);
            this.resultSlot = resultSlot;
            this.inputSlots = inputSlots;
            this.gridW = gridW;
            this.gridH = gridH;
            this.playerInvStart = playerInvStart;
            this.playerInvEnd = playerInvEnd;
            this.minSlotCount = minSlotCount;
            this.clearsUntargetedInputs = clearsUntargetedInputs;
        }

        /** Canonical Mojang internal JVM class name (1.21.1 / 26.1.2). */
        public String canonicalModern() {
            return canonicalModern;
        }

        /** Canonical 1.7.10 MCP internal JVM class name, or {@code null} if absent in 1.7.10. */
        public String canonicalLegacy17() {
            return canonicalLegacy17;
        }

        /** Default canonical recipe category ID (for example {@code "minecraft:crafting"}). */
        public String defaultCategoryId() {
            return defaultCategoryId;
        }

        /** {@code xxh64(defaultCategoryId, 0)} recipe category hash. */
        public long defaultCategoryHash() {
            return defaultCategoryHash;
        }

        /** Dedicated output/result slot index, or {@code -1} when none exists (brewing stand). */
        public int resultSlot() {
            return resultSlot;
        }

        /** Returns a defensive copy of all transferable input slot indices. */
        public int[] inputSlots() {
            return inputSlots.clone();
        }

        /** Number of transferable input slots in this menu. */
        public int inputSlotCount() {
            return inputSlots.length;
        }

        /** Returns the {@code localIndex}-th menu input slot index. */
        public int inputSlot(int localIndex) {
            return inputSlots[localIndex];
        }

        /** Crafting grid width in columns, or {@code 0} for non-grid machine menus. */
        public int gridWidth() {
            return gridW;
        }

        /** Crafting grid height in rows, or {@code 0} for non-grid machine menus. */
        public int gridHeight() {
            return gridH;
        }

        /** Returns {@code true} when this menu has a 2D crafting grid ({@code gridW > 0 && gridH > 0}). */
        public boolean isGrid() {
            return gridW > 0 && gridH > 0;
        }

        /** Returns the menu slot index at {@code (row, col)} inside a 2D crafting grid. */
        public int gridSlot(int row, int col) {
            if (!isGrid() || row < 0 || row >= gridH || col < 0 || col >= gridW) {
                throw new IndexOutOfBoundsException(
                    name() + " grid(" + row + "," + col + ") outside " + gridW + "x" + gridH);
            }
            return inputSlots[row * gridW + col];
        }

        /** First (inclusive) player inventory slot index (main inventory start). */
        public int playerInvStart() {
            return playerInvStart;
        }

        /** Last (inclusive) player inventory slot index (hotbar end). */
        public int playerInvEnd() {
            return playerInvEnd;
        }

        /** First (inclusive) player hotbar slot index ({@code playerInvStart + 27}). */
        public int playerHotbarStart() {
            return playerInvStart + PLAYER_MAIN_SLOT_COUNT;
        }

        /** Minimum container {@code slots.size()} required for this layout. */
        public int minSlotCount() {
            return minSlotCount;
        }

        /**
         * Returns {@code true} when untargeted input slots should be cleared back to
         * the player inventory before filling (false for furnaces and brewing stands
         * so existing fuel or blaze powder stays intact unless explicitly targeted).
         */
        public boolean clearsAllInputsOnTransfer() {
            return clearsUntargetedInputs;
        }

        /** Returns {@code true} when {@code this} is a furnace, blast furnace, or smoker. */
        public boolean isFurnaceLike() {
            return this == FURNACE || this == BLAST_FURNACE || this == SMOKER;
        }

        /** Returns {@code true} if {@code slotIndex} is one of this menu's input slots. */
        public boolean isInputSlot(int slotIndex) {
            for (int i = 0; i < inputSlots.length; i++) {
                if (inputSlots[i] == slotIndex) {
                    return true;
                }
            }
            return false;
        }

        /** Returns {@code true} if {@code slotIndex} is within the 36-slot player inventory range. */
        public boolean isPlayerInvSlot(int slotIndex) {
            return slotIndex >= playerInvStart && slotIndex <= playerInvEnd;
        }

        /** Returns {@code true} if {@code slotIndex} is the menu's dedicated result slot. */
        public boolean isResultSlot(int slotIndex) {
            return resultSlot >= 0 && slotIndex == resultSlot;
        }

        /** Returns the semantic {@link SlotRole} for {@code slotIndex}. */
        public SlotRole slotRole(int slotIndex) {
            if (isResultSlot(slotIndex)) {
                return SlotRole.RESULT;
            }
            if (slotIndex >= playerInvStart && slotIndex <= playerInvEnd) {
                return slotIndex < playerHotbarStart() ? SlotRole.PLAYER_MAIN : SlotRole.PLAYER_HOTBAR;
            }
            switch (this) {
                case CRAFTING:
                case INVENTORY:
                    return isInputSlot(slotIndex) ? SlotRole.GRID_INPUT : SlotRole.OTHER;
                case FURNACE:
                case BLAST_FURNACE:
                case SMOKER:
                    if (slotIndex == FURNACE_INPUT_SLOT) {
                        return SlotRole.MACHINE_INPUT;
                    }
                    return slotIndex == FURNACE_FUEL_SLOT ? SlotRole.FUEL : SlotRole.OTHER;
                case BREWING_STAND:
                    if (slotIndex >= BREWING_BOTTLE_FIRST && slotIndex <= BREWING_BOTTLE_LAST) {
                        return SlotRole.BOTTLE;
                    }
                    if (slotIndex == BREWING_INGREDIENT_SLOT) {
                        return SlotRole.INGREDIENT;
                    }
                    return slotIndex == BREWING_BLAZE_SLOT ? SlotRole.BLAZE_POWDER : SlotRole.OTHER;
                case BREWING_STAND_17:
                    if (slotIndex >= BREWING_BOTTLE_FIRST && slotIndex <= BREWING_BOTTLE_LAST) {
                        return SlotRole.BOTTLE;
                    }
                    return slotIndex == BREWING_INGREDIENT_SLOT ? SlotRole.INGREDIENT : SlotRole.OTHER;
                case STONECUTTER:
                    return slotIndex == STONECUTTER_INPUT_SLOT ? SlotRole.MACHINE_INPUT : SlotRole.OTHER;
                case SMITHING:
                    if (slotIndex == SMITHING_TEMPLATE_SLOT) {
                        return SlotRole.TEMPLATE;
                    }
                    if (slotIndex == SMITHING_BASE_SLOT) {
                        return SlotRole.BASE;
                    }
                    return slotIndex == SMITHING_ADDITION_SLOT ? SlotRole.ADDITION : SlotRole.OTHER;
                case ANVIL:
                    if (slotIndex == ANVIL_LEFT_SLOT) {
                        return SlotRole.ANVIL_LEFT;
                    }
                    return slotIndex == ANVIL_RIGHT_SLOT ? SlotRole.ANVIL_RIGHT : SlotRole.OTHER;
                case GRINDSTONE:
                    if (slotIndex == GRINDSTONE_TOP_SLOT) {
                        return SlotRole.GRINDSTONE_TOP;
                    }
                    return slotIndex == GRINDSTONE_BOTTOM_SLOT ? SlotRole.GRINDSTONE_BOTTOM : SlotRole.OTHER;
                default:
                    return SlotRole.OTHER;
            }
        }

        /**
         * Classifies a live server menu object using {@code symbols} (may be {@code null}
         * for canonical-name matching only), returning {@code null} when unsupported.
         */
        public static VanillaMenuLayout classify(Object menu, SymbolTable symbols) {
            if (menu == null) {
                return null;
            }
            return classifyClass(menu.getClass(), symbols);
        }

        /**
         * Returns {@code true} when {@code menu} is a genuine supported vanilla container menu
         * eligible for {@link VanillaJeiTransferBridge}. When {@code menu} is the player's own
         * always-present {@code inventoryMenu}, requires {@code requireScreenForInventory} to be
         * satisfied by an open vanilla screen so closing/opening a Blood mod screen (or walking in
         * the world) never hijacks {@code marrow:recipe_transfer}.
         */
        public static boolean isGenuineVanillaContainerMenu(
            Object menu,
            Object inventoryMenu,
            boolean marrowScreenOpen,
            boolean vanillaScreenOpen,
            boolean checkClientScreenForInventory,
            SymbolTable symbols
        ) {
            if (marrowScreenOpen || menu == null || VanillaPortBusBridge.isMarrowProxy(menu)) {
                return false;
            }
            VanillaMenuLayout layout = classify(menu, symbols);
            if (layout == null) {
                return false;
            }
            if ((layout == INVENTORY || (inventoryMenu != null && menu == inventoryMenu))
                && checkClientScreenForInventory && !vanillaScreenOpen) {
                return false;
            }
            return true;
        }

        /**
         * Classifies a server menu class (walking superclasses up to {@link Object})
         * via {@code symbols} and canonical Mojang/1.7.10 internal names.
         */
        public static VanillaMenuLayout classifyClass(Class<?> menuClass, SymbolTable symbols) {
            for (Class<?> cur = menuClass; cur != null && cur != Object.class; cur = cur.getSuperclass()) {
                VanillaMenuLayout hit = classifyInternalName(cur.getName(), symbols);
                if (hit != null) {
                    return hit;
                }
            }
            return null;
        }

        /**
         * Classifies a dotted or slash-separated JVM class name using {@code symbols}
         * and canonical Mojang/1.7.10 names. Returns {@code null} if unknown.
         */
        public static VanillaMenuLayout classifyInternalName(String className, SymbolTable symbols) {
            if (className == null || className.isEmpty()) {
                return null;
            }
            String internal = className.indexOf('.') >= 0 ? className.replace('.', '/') : className;
            VanillaMenuLayout[] all = values();
            if (symbols != null) {
                for (int i = 0; i < all.length; i++) {
                    VanillaMenuLayout layout = all[i];
                    if (layout.canonicalModern != null
                        && matchesMapped(symbols, layout.canonicalModern, internal)) {
                        return layout;
                    }
                    if (layout.canonicalLegacy17 != null
                        && matchesMapped(symbols, layout.canonicalLegacy17, internal)) {
                        return layout;
                    }
                }
            }
            for (int i = 0; i < all.length; i++) {
                VanillaMenuLayout layout = all[i];
                if (internal.equals(layout.canonicalModern)) {
                    return layout;
                }
                if (layout.canonicalLegacy17 != null && internal.equals(layout.canonicalLegacy17)) {
                    return layout;
                }
            }
            return null;
        }

        private static boolean matchesMapped(SymbolTable symbols, String canonical, String internal) {
            String mapped = symbols.findClass(canonical);
            return mapped != null && mapped.equals(internal);
        }
    }

    // -----------------------------------------------------------------------
    // 2. Wire protocol enums and packet codecs (screen_session.blood parity)
    // -----------------------------------------------------------------------

    /**
     * Returns {@code true} when {@code channel} is one of the reserved short Minecraft 1.7.10
     * wire aliases ({@link #CHANNEL_LEGACY_17} or {@link #UTILITY_CHANNEL_LEGACY_17}) owned by
     * {@link #RECIPE_TRANSFER_CHANNEL} and {@link #UTILITY_CHANNEL}.
     */
    public static boolean isReservedLegacy17WireAlias(String channel) {
        return CHANNEL_LEGACY_17.equals(channel) || UTILITY_CHANNEL_LEGACY_17.equals(channel);
    }

    /**
     * Maps a canonical channel name to its Minecraft 1.7.10 wire channel name
     * ({@code 1..20} well-formed UTF-16 code units, {@code <= 80} UTF-8 bytes).
     *
     * <p>Maps {@link #RECIPE_TRANSFER_CHANNEL} to {@link #CHANNEL_LEGACY_17} and
     * {@link #UTILITY_CHANNEL} to {@link #UTILITY_CHANNEL_LEGACY_17}. The reserved wire aliases
     * themselves ({@link #isReservedLegacy17WireAlias(String)}) are rejected with {@code null}
     * as canonical inputs so independent channels cannot collide with them and every non-null
     * output round-trips losslessly through {@link #fromLegacy17WireChannel(String)}. Other
     * valid channels fitting the 1.7.10 wire limits are returned unchanged; {@code null}, empty
     * strings, unpaired UTF-16 surrogates, and unknown channels exceeding
     * {@link #LEGACY_17_MAX_CHANNEL_LEN} UTF-16 units or {@link #LEGACY_17_MAX_CHANNEL_UTF8_BYTES}
     * UTF-8 bytes return {@code null}.
     */
    public static String toLegacy17WireChannel(String canonicalChannel) {
        if (RECIPE_TRANSFER_CHANNEL.equals(canonicalChannel)) {
            return CHANNEL_LEGACY_17;
        }
        if (UTILITY_CHANNEL.equals(canonicalChannel)) {
            return UTILITY_CHANNEL_LEGACY_17;
        }
        if (isReservedLegacy17WireAlias(canonicalChannel)) {
            return null;
        }
        return isValidLegacy17WireChannel(canonicalChannel) ? canonicalChannel : null;
    }

    /**
     * Maps a Minecraft 1.7.10 wire channel name back to its canonical channel name.
     *
     * <p>Left inverse of {@link #toLegacy17WireChannel(String)}: maps {@link #CHANNEL_LEGACY_17}
     * to {@link #RECIPE_TRANSFER_CHANNEL} and {@link #UTILITY_CHANNEL_LEGACY_17} to
     * {@link #UTILITY_CHANNEL}. Returns {@code null} for {@code null} or empty strings,
     * and returns all other channel names unchanged (passing already-canonical names through).
     */
    public static String fromLegacy17WireChannel(String wireChannel) {
        if (wireChannel == null || wireChannel.isEmpty()) {
            return null;
        }
        if (CHANNEL_LEGACY_17.equals(wireChannel)) {
            return RECIPE_TRANSFER_CHANNEL;
        }
        if (UTILITY_CHANNEL_LEGACY_17.equals(wireChannel)) {
            return UTILITY_CHANNEL;
        }
        return wireChannel;
    }

    /**
     * Returns {@code true} when {@code (wireChannel, payload)} fits within Minecraft 1.7.10
     * client-to-server {@code C17PacketCustomPayload} framing: {@code wireChannel} non-null,
     * well-formed UTF-16 with {@code 1..20} UTF-16 code units ({@code <= 80} UTF-8 bytes),
     * and {@code payload} non-null with {@code 0..32766} bytes
     * ({@link #LEGACY_17_MAX_C2S_PAYLOAD_BYTES}).
     *
     * <p>Zero-length payloads are accepted on the wire, though {@code C17PacketCustomPayload}
     * leaves the backing byte array {@code null} on decode.
     */
    public static boolean isValidLegacy17C2sFrame(String wireChannel, byte[] payload) {
        return payload != null
            && payload.length <= LEGACY_17_MAX_C2S_PAYLOAD_BYTES
            && isValidLegacy17WireChannel(wireChannel);
    }

    /**
     * Returns {@code true} when {@code (wireChannel, payload)} fits within Minecraft 1.7.10
     * server-to-client {@code S3FPacketCustomPayload} wire framing: {@code wireChannel} non-null,
     * well-formed UTF-16 with {@code 1..20} UTF-16 code units ({@code <= 80} UTF-8 bytes),
     * and {@code payload} non-null with {@code 0..65535} bytes
     * ({@link #LEGACY_17_MAX_PAYLOAD_BYTES}) so the unsigned 16-bit length field cannot wrap.
     */
    public static boolean isValidLegacy17S2cFrame(String wireChannel, byte[] payload) {
        return payload != null
            && payload.length <= LEGACY_17_MAX_PAYLOAD_BYTES
            && isValidLegacy17WireChannel(wireChannel);
    }

    /**
     * Returns {@code true} when {@code (wireChannel, payload)} fits within Minecraft 1.7.10
     * custom-payload framing in both directions (C2S and S2C), enforcing the tighter
     * {@link #LEGACY_17_MAX_C2S_PAYLOAD_BYTES} ({@code 0..32766}) payload cap.
     *
     * <p>Prefer {@link #isValidLegacy17C2sFrame(String, byte[])} or
     * {@link #isValidLegacy17S2cFrame(String, byte[])} when the packet direction is known
     * (S2C permits up to {@link #LEGACY_17_MAX_PAYLOAD_BYTES} bytes).
     */
    public static boolean isValidLegacy17Frame(String wireChannel, byte[] payload) {
        return isValidLegacy17C2sFrame(wireChannel, payload);
    }

    private static boolean isValidLegacy17WireChannel(String wireChannel) {
        if (wireChannel == null) {
            return false;
        }
        int charLen = wireChannel.length();
        if (charLen < 1 || charLen > LEGACY_17_MAX_CHANNEL_LEN) {
            return false;
        }
        int utf8Bytes = utf8LengthIfWellFormed(wireChannel);
        return utf8Bytes >= 1 && utf8Bytes <= LEGACY_17_MAX_CHANNEL_UTF8_BYTES;
    }

    private static int utf8LengthIfWellFormed(String s) {
        int len = s.length();
        int bytes = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 >= len || !Character.isLowSurrogate(s.charAt(i + 1))) {
                    return -1;
                }
                i++;
                bytes += 4;
            } else if (Character.isLowSurrogate(c)) {
                return -1;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    /** Execution mode carried by {@link JeiTransferC2sV2} and {@link JeiTransferResultS2c}. */
    public enum TransferMode {
        /** Transfer ingredients for one craft batch (bare click; tag {@code 0}). */
        CRAFT_ONE(0),
        /** Transfer ingredients for up to 64 craft batches (Shift+click; tag {@code 1}). */
        CRAFT_STACK(1),
        /** Transfer ingredients for as many batches as slot caps allow (Ctrl+click, including Ctrl+Shift+click; tag {@code 2}). */
        CRAFT_ALL(2),
        /** Populate virtual ghost slots without moving real items (tag {@code 3}). */
        FILL_GHOST_PATTERN(3);

        private final int code;

        TransferMode(int code) {
            this.code = code;
        }

        /** Canonical unsigned wire tag ({@code 0..3}). */
        public int code() {
            return code;
        }

        /** Returns {@code true} for {@link #CRAFT_STACK} and {@link #CRAFT_ALL}. */
        public boolean isMax() {
            return this == CRAFT_STACK || this == CRAFT_ALL;
        }

        /** Decodes a canonical wire tag ({@code 0..3}), returning {@code null} when invalid. */
        public static TransferMode fromCode(int raw) {
            switch (raw) {
                case 0:
                    return CRAFT_ONE;
                case 1:
                    return CRAFT_STACK;
                case 2:
                    return CRAFT_ALL;
                case 3:
                    return FILL_GHOST_PATTERN;
                default:
                    return null;
            }
        }
    }

    /** Outcome status reported by {@link JeiTransferResultS2c}. */
    public enum JeiTransferStatus {
        /** Transfer succeeded and updated target slots atomically (tag {@code 0}). */
        OK(0),
        /** Request was valid and already satisfied with no slot changes (tag {@code 1}). */
        NO_CHANGE(1),
        /** Player could not reach the backing container (tag {@code 2}). */
        OUT_OF_REACH(2),
        /** Request {@code screen_rev} did not match the server's active revision (tag {@code 3}). */
        STALE_REVISION(3),
        /** Request payload or recipe reference was invalid (tag {@code 4}). */
        INVALID_REQUEST(4),
        /** One or more target slots were invalid, duplicated, or read-only (tag {@code 5}). */
        INVALID_TARGET(5),
        /** Displaced items could not fit back into player inventory (tag {@code 6}). */
        INVENTORY_FULL(6),
        /** At least one required ingredient was missing (tag {@code 7}). */
        MISSING_INGREDIENTS(7),
        /** Recipe dimensions or active slot count exceeded the target grid (tag {@code 8}). */
        TOO_LARGE_FOR_GRID(8),
        /** Available items moved and missing slots received ghost markers (tag {@code 9}). */
        PARTIAL_GHOST(9);

        private final int code;

        JeiTransferStatus(int code) {
            this.code = code;
        }

        /** Canonical unsigned wire tag ({@code 0..9}). */
        public int code() {
            return code;
        }

        /** Returns {@code true} when {@code this == OK}. */
        public boolean isOk() {
            return this == OK;
        }

        /** Decodes a canonical wire tag ({@code 0..9}), returning {@code null} when invalid. */
        public static JeiTransferStatus fromCode(int raw) {
            switch (raw) {
                case 0:
                    return OK;
                case 1:
                    return NO_CHANGE;
                case 2:
                    return OUT_OF_REACH;
                case 3:
                    return STALE_REVISION;
                case 4:
                    return INVALID_REQUEST;
                case 5:
                    return INVALID_TARGET;
                case 6:
                    return INVENTORY_FULL;
                case 7:
                    return MISSING_INGREDIENTS;
                case 8:
                    return TOO_LARGE_FOR_GRID;
                case 9:
                    return PARTIAL_GHOST;
                default:
                    return null;
            }
        }
    }

    /** Peeks the leading unsigned opcode byte ({@code 0..255}) from a packet buffer. */
    public static int peekOpcode(byte[] src, int off, int len) {
        checkSlice(src, off, len);
        if (len < 1) {
            throw new IllegalArgumentException("Truncated screen packet: missing opcode");
        }
        return src[off] & 0xFF;
    }

    /** Legacy v1 client-to-server JEI transfer request ({@code PKT_JEI_TRANSFER_C2S = 7}, 22 B). */
    public static final class JeiTransferC2s {
        public final long playerEntityId;
        public final int screenId;
        public final int screenRev;
        public final int recipeId;
        public final boolean maxTransfer;

        public JeiTransferC2s(long playerEntityId, int screenId, int screenRev, int recipeId, boolean maxTransfer) {
            this.playerEntityId = playerEntityId;
            this.screenId = screenId;
            this.screenRev = screenRev;
            this.recipeId = recipeId;
            this.maxTransfer = maxTransfer;
        }

        /** Promotes this v1 packet to {@link JeiTransferC2sV2} matching {@code JeiTransferC2s.to_v2}. */
        public JeiTransferC2sV2 toV2() {
            return new JeiTransferC2sV2(
                playerEntityId,
                screenId,
                screenRev,
                recipeId,
                0L,
                maxTransfer ? TransferMode.CRAFT_STACK : TransferMode.CRAFT_ONE,
                false
            );
        }

        /** Encodes this packet into a fresh 22-byte little-endian array. */
        public byte[] encode() {
            byte[] out = new byte[JEI_TRANSFER_V1_C2S_BYTES];
            encode(out, 0);
            return out;
        }

        /** Encodes this 22-byte little-endian packet into {@code dst} starting at {@code off}. */
        public void encode(byte[] dst, int off) {
            checkSlice(dst, off, JEI_TRANSFER_V1_C2S_BYTES);
            writeHeader(dst, off, PKT_JEI_TRANSFER_C2S, playerEntityId, screenId, screenRev);
            Xxh64.putLe32(dst, off + 17, recipeId);
            dst[off + 21] = (byte) (maxTransfer ? SS_JEI_FLAG_MAX_TRANSFER : 0);
        }

        /** Decodes a 22-byte {@code PKT_JEI_TRANSFER_C2S} packet. */
        public static JeiTransferC2s decode(byte[] src) {
            Objects.requireNonNull(src, "src");
            return decode(src, 0, src.length);
        }

        /** Decodes a 22-byte {@code PKT_JEI_TRANSFER_C2S} slice, rejecting bad length/opcode/reserved bits. */
        public static JeiTransferC2s decode(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != JEI_TRANSFER_V1_C2S_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid PKT_JEI_TRANSFER_C2S length: " + len + " (expected " + JEI_TRANSFER_V1_C2S_BYTES + ")");
            }
            int op = src[off] & 0xFF;
            if (op != PKT_JEI_TRANSFER_C2S) {
                throw new IllegalArgumentException(
                    "Unexpected opcode for PKT_JEI_TRANSFER_C2S: " + op);
            }
            int flags = src[off + 21] & 0xFF;
            if ((flags & SS_JEI_V1_RESERVED_MASK) != 0) {
                throw new IllegalArgumentException(
                    "Non-zero reserved flags in PKT_JEI_TRANSFER_C2S: 0x" + Integer.toHexString(flags));
            }
            long pid = Xxh64.le64(src, off + 1);
            int sid = Xxh64.le32(src, off + 9);
            int rev = Xxh64.le32(src, off + 13);
            int rid = Xxh64.le32(src, off + 17);
            return new JeiTransferC2s(pid, sid, rev, rid, (flags & SS_JEI_FLAG_MAX_TRANSFER) != 0);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof JeiTransferC2s)) {
                return false;
            }
            JeiTransferC2s that = (JeiTransferC2s) o;
            return playerEntityId == that.playerEntityId
                && screenId == that.screenId
                && screenRev == that.screenRev
                && recipeId == that.recipeId
                && maxTransfer == that.maxTransfer;
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(playerEntityId);
            h = 31 * h + screenId;
            h = 31 * h + screenRev;
            h = 31 * h + recipeId;
            return 31 * h + (maxTransfer ? 1 : 0);
        }

        @Override
        public String toString() {
            return "JeiTransferC2s{player=" + Long.toUnsignedString(playerEntityId)
                + ", screen=" + Integer.toUnsignedString(screenId)
                + ", rev=" + Integer.toUnsignedString(screenRev)
                + ", recipe=" + Integer.toUnsignedString(recipeId)
                + ", max=" + maxTransfer + "}";
        }
    }

    /** Extended v2 client-to-server JEI transfer request ({@code PKT_JEI_TRANSFER_V2_C2S = 11}, 30 B). */
    public static final class JeiTransferC2sV2 {
        public final long playerEntityId;
        public final int screenId;
        public final int screenRev;
        public final int recipeId;
        public final long categoryHash;
        public final TransferMode mode;
        public final boolean allowPartialGhost;

        public JeiTransferC2sV2(
            long playerEntityId,
            int screenId,
            int screenRev,
            int recipeId,
            long categoryHash,
            TransferMode mode,
            boolean allowPartialGhost
        ) {
            this.playerEntityId = playerEntityId;
            this.screenId = screenId;
            this.screenRev = screenRev;
            this.recipeId = recipeId;
            this.categoryHash = categoryHash;
            this.mode = Objects.requireNonNull(mode, "mode");
            this.allowPartialGhost = allowPartialGhost;
        }

        /** Projects this v2 packet down to {@link JeiTransferC2s} matching {@code JeiTransferC2sV2.to_v1}. */
        public JeiTransferC2s toV1() {
            return new JeiTransferC2s(playerEntityId, screenId, screenRev, recipeId, mode.isMax());
        }

        /** Encodes this packet into a fresh 30-byte little-endian array. */
        public byte[] encode() {
            byte[] out = new byte[JEI_TRANSFER_V2_C2S_BYTES];
            encode(out, 0);
            return out;
        }

        /** Encodes this 30-byte little-endian packet into {@code dst} starting at {@code off}. */
        public void encode(byte[] dst, int off) {
            checkSlice(dst, off, JEI_TRANSFER_V2_C2S_BYTES);
            writeHeader(dst, off, PKT_JEI_TRANSFER_V2_C2S, playerEntityId, screenId, screenRev);
            Xxh64.putLe32(dst, off + 17, recipeId);
            putLe64(dst, off + 21, categoryHash);
            int flags = mode.code() | (allowPartialGhost ? SS_JEI_V2_FLAG_PARTIAL_GHOST : 0);
            dst[off + 29] = (byte) flags;
        }

        /** Decodes a 30-byte {@code PKT_JEI_TRANSFER_V2_C2S} packet. */
        public static JeiTransferC2sV2 decode(byte[] src) {
            Objects.requireNonNull(src, "src");
            return decode(src, 0, src.length);
        }

        /** Decodes a 30-byte {@code PKT_JEI_TRANSFER_V2_C2S} slice, rejecting bad length/opcode/reserved bits. */
        public static JeiTransferC2sV2 decode(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != JEI_TRANSFER_V2_C2S_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid PKT_JEI_TRANSFER_V2_C2S length: " + len
                        + " (expected " + JEI_TRANSFER_V2_C2S_BYTES + ")");
            }
            int op = src[off] & 0xFF;
            if (op != PKT_JEI_TRANSFER_V2_C2S) {
                throw new IllegalArgumentException(
                    "Unexpected opcode for PKT_JEI_TRANSFER_V2_C2S: " + op);
            }
            int flags = src[off + 29] & 0xFF;
            if ((flags & SS_JEI_V2_RESERVED_MASK) != 0) {
                throw new IllegalArgumentException(
                    "Non-zero reserved flags in PKT_JEI_TRANSFER_V2_C2S: 0x" + Integer.toHexString(flags));
            }
            TransferMode mode = TransferMode.fromCode(flags & SS_JEI_V2_MODE_MASK);
            if (mode == null) {
                throw new IllegalArgumentException("Invalid TransferMode tag: " + (flags & SS_JEI_V2_MODE_MASK));
            }
            long pid = Xxh64.le64(src, off + 1);
            int sid = Xxh64.le32(src, off + 9);
            int rev = Xxh64.le32(src, off + 13);
            int rid = Xxh64.le32(src, off + 17);
            long cat = Xxh64.le64(src, off + 21);
            boolean partialGhost = (flags & SS_JEI_V2_FLAG_PARTIAL_GHOST) != 0;
            return new JeiTransferC2sV2(pid, sid, rev, rid, cat, mode, partialGhost);
        }

        /** Decodes either v1 ({@code 7}, 22 B) or v2 ({@code 11}, 30 B) into {@link JeiTransferC2sV2}. */
        public static JeiTransferC2sV2 decodeCompat(byte[] src) {
            Objects.requireNonNull(src, "src");
            return decodeCompat(src, 0, src.length);
        }

        /** Decodes either v1 ({@code 7}, 22 B) or v2 ({@code 11}, 30 B) from a slice. */
        public static JeiTransferC2sV2 decodeCompat(byte[] src, int off, int len) {
            int op = peekOpcode(src, off, len);
            if (op == PKT_JEI_TRANSFER_V2_C2S) {
                return decode(src, off, len);
            }
            if (op == PKT_JEI_TRANSFER_C2S) {
                return JeiTransferC2s.decode(src, off, len).toV2();
            }
            throw new IllegalArgumentException("Unsupported JEI transfer C2S opcode: " + op);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof JeiTransferC2sV2)) {
                return false;
            }
            JeiTransferC2sV2 that = (JeiTransferC2sV2) o;
            return playerEntityId == that.playerEntityId
                && screenId == that.screenId
                && screenRev == that.screenRev
                && recipeId == that.recipeId
                && categoryHash == that.categoryHash
                && mode == that.mode
                && allowPartialGhost == that.allowPartialGhost;
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(playerEntityId);
            h = 31 * h + screenId;
            h = 31 * h + screenRev;
            h = 31 * h + recipeId;
            h = 31 * h + Long.hashCode(categoryHash);
            h = 31 * h + mode.code();
            return 31 * h + (allowPartialGhost ? 1 : 0);
        }

        @Override
        public String toString() {
            return "JeiTransferC2sV2{player=" + Long.toUnsignedString(playerEntityId)
                + ", screen=" + Integer.toUnsignedString(screenId)
                + ", rev=" + Integer.toUnsignedString(screenRev)
                + ", recipe=" + Integer.toUnsignedString(recipeId)
                + ", cat=0x" + Long.toHexString(categoryHash)
                + ", mode=" + mode
                + ", partialGhost=" + allowPartialGhost + "}";
        }
    }

    /** Server-to-client JEI transfer outcome packet ({@code PKT_JEI_TRANSFER_RESULT_S2C = 10}, 48 B). */
    public static final class JeiTransferResultS2c {
        public final long playerEntityId;
        public final int screenId;
        public final int screenRev;
        public final int recipeId;
        public final JeiTransferStatus status;
        public final TransferMode mode;
        public final boolean changed;
        public final int craftCount;
        public final int dirtyCount;
        public final long missingMask;
        public final long ghostMask;
        public final int missingCount;

        public JeiTransferResultS2c(
            long playerEntityId,
            int screenId,
            int screenRev,
            int recipeId,
            JeiTransferStatus status,
            TransferMode mode,
            boolean changed,
            int craftCount,
            int dirtyCount,
            long missingMask,
            long ghostMask,
            int missingCount
        ) {
            if (missingCount < 0 || missingCount > 255) {
                throw new IllegalArgumentException("missingCount out of u8 range [0..255]: " + missingCount);
            }
            this.playerEntityId = playerEntityId;
            this.screenId = screenId;
            this.screenRev = screenRev;
            this.recipeId = recipeId;
            this.status = Objects.requireNonNull(status, "status");
            this.mode = Objects.requireNonNull(mode, "mode");
            this.changed = changed;
            this.craftCount = craftCount;
            this.dirtyCount = dirtyCount;
            this.missingMask = missingMask;
            this.ghostMask = ghostMask;
            this.missingCount = missingCount;
        }

        /** Returns {@code true} when {@code status == JeiTransferStatus.OK}. */
        public boolean isOk() {
            return status.isOk();
        }

        /** Encodes this packet into a fresh 48-byte little-endian array. */
        public byte[] encode() {
            byte[] out = new byte[JEI_TRANSFER_RESULT_S2C_BYTES];
            encode(out, 0);
            return out;
        }

        /** Encodes this 48-byte little-endian packet into {@code dst} starting at {@code off}. */
        public void encode(byte[] dst, int off) {
            checkSlice(dst, off, JEI_TRANSFER_RESULT_S2C_BYTES);
            writeHeader(dst, off, PKT_JEI_TRANSFER_RESULT_S2C, playerEntityId, screenId, screenRev);
            Xxh64.putLe32(dst, off + 17, recipeId);
            dst[off + 21] = (byte) status.code();
            dst[off + 22] = (byte) (mode.code() | (changed ? SS_JEI_RES_FLAG_CHANGED : 0));
            dst[off + 23] = (byte) missingCount;
            Xxh64.putLe32(dst, off + 24, craftCount);
            Xxh64.putLe32(dst, off + 28, dirtyCount);
            putLe64(dst, off + 32, missingMask);
            putLe64(dst, off + 40, ghostMask);
        }

        /** Decodes a 48-byte {@code PKT_JEI_TRANSFER_RESULT_S2C} packet. */
        public static JeiTransferResultS2c decode(byte[] src) {
            Objects.requireNonNull(src, "src");
            return decode(src, 0, src.length);
        }

        /** Decodes a 48-byte {@code PKT_JEI_TRANSFER_RESULT_S2C} slice, rejecting invalid tags or reserved bits. */
        public static JeiTransferResultS2c decode(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != JEI_TRANSFER_RESULT_S2C_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid PKT_JEI_TRANSFER_RESULT_S2C length: " + len
                        + " (expected " + JEI_TRANSFER_RESULT_S2C_BYTES + ")");
            }
            int op = src[off] & 0xFF;
            if (op != PKT_JEI_TRANSFER_RESULT_S2C) {
                throw new IllegalArgumentException(
                    "Unexpected opcode for PKT_JEI_TRANSFER_RESULT_S2C: " + op);
            }
            int rawStatus = src[off + 21] & 0xFF;
            JeiTransferStatus status = JeiTransferStatus.fromCode(rawStatus);
            if (status == null) {
                throw new IllegalArgumentException("Invalid JeiTransferStatus tag: " + rawStatus);
            }
            int flags = src[off + 22] & 0xFF;
            if ((flags & SS_JEI_RES_RESERVED_MASK) != 0) {
                throw new IllegalArgumentException(
                    "Non-zero reserved flags in PKT_JEI_TRANSFER_RESULT_S2C: 0x" + Integer.toHexString(flags));
            }
            TransferMode mode = TransferMode.fromCode(flags & SS_JEI_V2_MODE_MASK);
            if (mode == null) {
                throw new IllegalArgumentException("Invalid TransferMode tag: " + (flags & SS_JEI_V2_MODE_MASK));
            }
            long pid = Xxh64.le64(src, off + 1);
            int sid = Xxh64.le32(src, off + 9);
            int rev = Xxh64.le32(src, off + 13);
            int rid = Xxh64.le32(src, off + 17);
            boolean changed = (flags & SS_JEI_RES_FLAG_CHANGED) != 0;
            int missingCount = src[off + 23] & 0xFF;
            int craftCount = Xxh64.le32(src, off + 24);
            int dirtyCount = Xxh64.le32(src, off + 28);
            long missingMask = Xxh64.le64(src, off + 32);
            long ghostMask = Xxh64.le64(src, off + 40);
            return new JeiTransferResultS2c(
                pid, sid, rev, rid, status, mode, changed,
                craftCount, dirtyCount, missingMask, ghostMask, missingCount);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof JeiTransferResultS2c)) {
                return false;
            }
            JeiTransferResultS2c that = (JeiTransferResultS2c) o;
            return playerEntityId == that.playerEntityId
                && screenId == that.screenId
                && screenRev == that.screenRev
                && recipeId == that.recipeId
                && status == that.status
                && mode == that.mode
                && changed == that.changed
                && craftCount == that.craftCount
                && dirtyCount == that.dirtyCount
                && missingMask == that.missingMask
                && ghostMask == that.ghostMask
                && missingCount == that.missingCount;
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(playerEntityId);
            h = 31 * h + screenId;
            h = 31 * h + screenRev;
            h = 31 * h + recipeId;
            h = 31 * h + status.code();
            h = 31 * h + mode.code();
            h = 31 * h + (changed ? 1 : 0);
            h = 31 * h + craftCount;
            h = 31 * h + dirtyCount;
            h = 31 * h + Long.hashCode(missingMask);
            h = 31 * h + Long.hashCode(ghostMask);
            return 31 * h + missingCount;
        }

        @Override
        public String toString() {
            return "JeiTransferResultS2c{player=" + Long.toUnsignedString(playerEntityId)
                + ", screen=" + Integer.toUnsignedString(screenId)
                + ", rev=" + Integer.toUnsignedString(screenRev)
                + ", recipe=" + Integer.toUnsignedString(recipeId)
                + ", status=" + status
                + ", mode=" + mode
                + ", changed=" + changed
                + ", crafts=" + Integer.toUnsignedString(craftCount)
                + ", dirty=" + Integer.toUnsignedString(dirtyCount)
                + ", missingMask=0x" + Long.toHexString(missingMask)
                + ", ghostMask=0x" + Long.toHexString(ghostMask)
                + ", missingCount=" + missingCount + "}";
        }
    }

    // -----------------------------------------------------------------------
    // 3. Transfer data types and MenuOps abstraction
    // -----------------------------------------------------------------------

    /** Immutable snapshot of a single container slot used during dry-run simulation. */
    public static final class SlotSnapshot {
        /** Canonical empty slot snapshot. */
        public static final SlotSnapshot EMPTY = new SlotSnapshot(0L, 0, 0, 0, null);

        public final long itemHash;
        public final int count;
        public final int maxStack;
        public final int metaId;
        public final Object hostToken;

        public SlotSnapshot(long itemHash, int count, int maxStack, int metaId, Object hostToken) {
            if (itemHash == 0L || count <= 0) {
                this.itemHash = 0L;
                this.count = 0;
                this.maxStack = 0;
                this.metaId = 0;
                this.hostToken = null;
            } else {
                this.itemHash = itemHash;
                this.count = count;
                this.maxStack = maxStack > 0 ? maxStack : DEFAULT_MAX_STACK;
                this.metaId = metaId;
                this.hostToken = hostToken;
            }
        }

        /** Convenience factory with {@code hostToken = null} for tests and synthetic stacks. */
        public static SlotSnapshot of(long itemHash, int count, int maxStack, int metaId) {
            if (itemHash == 0L || count <= 0) {
                return EMPTY;
            }
            return new SlotSnapshot(itemHash, count, maxStack, metaId, null);
        }

        /** Convenience factory with default {@code metaId = 0}. */
        public static SlotSnapshot of(long itemHash, int count, int maxStack) {
            return of(itemHash, count, maxStack, 0);
        }

        /** Returns {@code true} when this slot holds no items. */
        public boolean isEmpty() {
            return itemHash == 0L || count <= 0;
        }

        @Override
        public String toString() {
            if (isEmpty()) {
                return "SlotSnapshot{EMPTY}";
            }
            return "SlotSnapshot{item=0x" + Long.toHexString(itemHash)
                + ", count=" + count
                + ", max=" + maxStack
                + ", meta=" + metaId + "}";
        }
    }

    /** Host container operations used by {@link #executeTransfer}. */
    public interface MenuOps {
        /** Total slot count in the open container menu. */
        int slotCount();

        /** Current authoritative screen revision ({@code 0} when untracked). */
        int currentRevision();

        /** Reads an immutable snapshot of {@code slotIndex}; returns {@link SlotSnapshot#EMPTY} if empty. */
        SlotSnapshot readSlot(int slotIndex);

        /** Per-slot maximum stack size cap (defaults to {@link #DEFAULT_MAX_STACK} if {@code <= 0}). */
        int slotMaxStackSize(int slotIndex);

        /** Returns {@code true} if {@code stack} may be placed into {@code slotIndex}. */
        boolean mayPlace(int slotIndex, SlotSnapshot stack);

        /** Returns {@code true} if items may be picked up from {@code slotIndex}. */
        boolean mayPickup(int slotIndex);

        /**
         * Returns {@code true} if two non-empty snapshots may merge into one stack
         * (same item and identical NBT/components).
         */
        default boolean canStackTogether(SlotSnapshot a, SlotSnapshot b) {
            return a != null && b != null && !a.isEmpty() && !b.isEmpty()
                && a.itemHash == b.itemHash && a.metaId == b.metaId;
        }

        /**
         * Writes a fresh copy of {@code template} with quantity {@code count} into
         * {@code slotIndex}, or clears the slot when {@code template == null || count <= 0}.
         */
        void writeSlot(int slotIndex, SlotSnapshot template, int count);

        /** Broadcasts committed container changes to the owning client. */
        void broadcastChanges();

        /** Returns {@code true} when this menu supports ghost overlay/pattern slots. */
        default boolean supportsGhostSlots() {
            return false;
        }

        /** Assigns a virtual ghost marker (or clears when {@code itemHash == 0L || count <= 0}). */
        default void setGhostSlot(int slotIndex, long itemHash, int count, int metaId) {
            // Vanilla menus have no native ghost-filter slots; override when paired with a ghost overlay.
        }
    }

    /** Single ingredient requirement in a recipe transfer request. */
    public static final class RecipeSlot {
        /** 0-based local input slot index (or row-major index within {@code recipeWidth x recipeHeight}). */
        public final int localIndex;
        /** Explicit menu slot index when {@code >= 0}; otherwise derived from {@link #localIndex}. */
        public final int explicitMenuSlot;
        /** Exact 64-bit canonical item hash ({@code 0L} when empty or when using alternatives only). */
        public final long itemHash;
        /** Accepted alternative item hashes for tags/ingredients (empty when exact {@link #itemHash} only). */
        private final long[] acceptedItemHashes;
        /** Required item quantity per craft batch ({@code 0} means explicit empty slot). */
        public final int countPerCraft;
        /** Required 32-bit metadata/component ID when {@link #matchMeta} is {@code true}. */
        public final int requiredMetaId;
        /** When {@code true}, only stacks with {@code metaId == requiredMetaId} match. */
        public final boolean matchMeta;
        /** When {@code true}, treated as a tag/wildcard slot and allocated after exact slots. */
        public final boolean isTag;

        private RecipeSlot(
            int localIndex,
            int explicitMenuSlot,
            long itemHash,
            long[] acceptedItemHashes,
            int countPerCraft,
            int requiredMetaId,
            boolean matchMeta,
            boolean isTag
        ) {
            this.localIndex = localIndex;
            this.explicitMenuSlot = explicitMenuSlot;
            this.itemHash = itemHash;
            this.acceptedItemHashes = acceptedItemHashes;
            this.countPerCraft = countPerCraft;
            this.requiredMetaId = requiredMetaId;
            this.matchMeta = matchMeta;
            this.isTag = isTag;
        }

        /** Creates an exact-item requirement at {@code localIndex} (any metadata). */
        public static RecipeSlot exact(int localIndex, long itemHash, int countPerCraft) {
            return new RecipeSlot(localIndex, -1, itemHash, EMPTY_LONGS, countPerCraft, 0, false, false);
        }

        /** Creates an exact-item requirement at {@code localIndex} matching a specific {@code metaId}. */
        public static RecipeSlot exactWithMeta(int localIndex, long itemHash, int countPerCraft, int metaId) {
            return new RecipeSlot(localIndex, -1, itemHash, EMPTY_LONGS, countPerCraft, metaId, true, false);
        }

        /** Creates an exact-item requirement targeting an explicit menu slot index. */
        public static RecipeSlot forMenuSlot(int menuSlot, long itemHash, int countPerCraft) {
            return new RecipeSlot(menuSlot, menuSlot, itemHash, EMPTY_LONGS, countPerCraft, 0, false, false);
        }

        /** Creates an empty-slot marker at {@code localIndex} (clears any occupant during transfer). */
        public static RecipeSlot empty(int localIndex) {
            return new RecipeSlot(localIndex, -1, 0L, EMPTY_LONGS, 0, 0, false, false);
        }

        /** Creates a tag/alternative ingredient requirement at {@code localIndex}. */
        public static RecipeSlot anyOf(int localIndex, long[] acceptedHashes, int countPerCraft) {
            long[] copy = (acceptedHashes == null || acceptedHashes.length == 0)
                ? EMPTY_LONGS : acceptedHashes.clone();
            long primary = copy.length > 0 ? copy[0] : 0L;
            return new RecipeSlot(localIndex, -1, primary, copy, countPerCraft, 0, false, true);
        }

        /** Returns a defensive copy of accepted alternative item hashes. */
        public long[] acceptedItemHashes() {
            return acceptedItemHashes.length == 0 ? EMPTY_LONGS : acceptedItemHashes.clone();
        }

        /** Returns the primary representative item hash (used for ghost markers), or {@code 0L}. */
        public long primaryItemHash() {
            if (itemHash != 0L) {
                return itemHash;
            }
            for (int i = 0; i < acceptedItemHashes.length; i++) {
                if (acceptedItemHashes[i] != 0L) {
                    return acceptedItemHashes[i];
                }
            }
            return 0L;
        }

        /** Returns {@code true} if this slot specifies at least one non-zero valid item hash. */
        public boolean hasValidItem() {
            if (itemHash != 0L) {
                return true;
            }
            for (int i = 0; i < acceptedItemHashes.length; i++) {
                if (acceptedItemHashes[i] != 0L) {
                    return true;
                }
            }
            return false;
        }

        /** Returns {@code true} if {@code stack} satisfies this ingredient slot's item and meta constraints. */
        public boolean matches(SlotSnapshot stack) {
            if (stack == null || stack.isEmpty() || countPerCraft <= 0) {
                return false;
            }
            if (matchMeta && stack.metaId != requiredMetaId) {
                return false;
            }
            if (acceptedItemHashes.length > 0) {
                for (int i = 0; i < acceptedItemHashes.length; i++) {
                    if (acceptedItemHashes[i] != 0L && acceptedItemHashes[i] == stack.itemHash) {
                        return true;
                    }
                }
                return false;
            }
            return itemHash != 0L && stack.itemHash == itemHash;
        }
    }

    /** Server-side parameters for {@link #executeTransfer}. */
    public static final class TransferRequest {
        public final long playerEntityId;
        public final int screenId;
        public final boolean checkRevision;
        public final int expectedRev;
        public final int recipeId;
        public final long categoryHash;
        public final TransferMode mode;
        public final boolean allowPartialGhost;
        public final boolean canReach;
        public final int recipeWidth;
        public final int recipeHeight;

        public TransferRequest(
            long playerEntityId,
            int screenId,
            boolean checkRevision,
            int expectedRev,
            int recipeId,
            long categoryHash,
            TransferMode mode,
            boolean allowPartialGhost,
            boolean canReach,
            int recipeWidth,
            int recipeHeight
        ) {
            this.playerEntityId = playerEntityId;
            this.screenId = screenId;
            this.checkRevision = checkRevision;
            this.expectedRev = expectedRev;
            this.recipeId = recipeId;
            this.categoryHash = categoryHash;
            this.mode = mode;
            this.allowPartialGhost = allowPartialGhost;
            this.canReach = canReach;
            this.recipeWidth = recipeWidth;
            this.recipeHeight = recipeHeight;
        }

        /** Builds a revision-checked {@link TransferRequest} from a decoded {@link JeiTransferC2sV2} packet. */
        public static TransferRequest fromPacket(
            JeiTransferC2sV2 pkt,
            boolean canReach,
            int recipeWidth,
            int recipeHeight
        ) {
            Objects.requireNonNull(pkt, "pkt");
            return new TransferRequest(
                pkt.playerEntityId,
                pkt.screenId,
                true,
                pkt.screenRev,
                pkt.recipeId,
                pkt.categoryHash,
                pkt.mode,
                pkt.allowPartialGhost,
                canReach,
                recipeWidth,
                recipeHeight
            );
        }

        /** Convenience factory for local/direct transfers without revision checking. */
        public static TransferRequest of(
            int recipeId,
            TransferMode mode,
            int recipeWidth,
            int recipeHeight,
            boolean allowPartialGhost
        ) {
            return new TransferRequest(
                0L, 0, false, 0, recipeId, 0L, mode, allowPartialGhost, true, recipeWidth, recipeHeight);
        }
    }

    /** Detailed result returned by {@link #executeTransfer}. */
    public static final class TransferResult {
        public final JeiTransferStatus status;
        public final TransferMode mode;
        public final boolean changed;
        public final int craftCount;
        public final int dirtyCount;
        public final int firstMissingIndex;
        public final long missingMask;
        public final long ghostMask;
        public final int missingCount;
        public final int newRev;

        public TransferResult(
            JeiTransferStatus status,
            TransferMode mode,
            boolean changed,
            int craftCount,
            int dirtyCount,
            int firstMissingIndex,
            long missingMask,
            long ghostMask,
            int missingCount,
            int newRev
        ) {
            this.status = status;
            this.mode = mode;
            this.changed = changed;
            this.craftCount = craftCount;
            this.dirtyCount = dirtyCount;
            this.firstMissingIndex = firstMissingIndex;
            this.missingMask = missingMask;
            this.ghostMask = ghostMask;
            this.missingCount = Math.max(0, Math.min(255, missingCount));
            this.newRev = newRev;
        }

        /** Returns {@code true} when {@code status == JeiTransferStatus.OK}. */
        public boolean isOk() {
            return status.isOk();
        }

        /** Converts this result into a canonical {@link JeiTransferResultS2c} packet. */
        public JeiTransferResultS2c toPacket(long playerEntityId, int screenId, int recipeId) {
            return new JeiTransferResultS2c(
                playerEntityId,
                screenId,
                newRev,
                recipeId,
                status,
                mode,
                changed,
                craftCount,
                dirtyCount,
                missingMask,
                ghostMask,
                missingCount
            );
        }

        /** Converts this result into a canonical {@link JeiTransferResultS2c} packet echoing {@code req}. */
        public JeiTransferResultS2c toPacket(TransferRequest req) {
            Objects.requireNonNull(req, "req");
            return toPacket(req.playerEntityId, req.screenId, req.recipeId);
        }

        @Override
        public String toString() {
            return "TransferResult{status=" + status
                + ", mode=" + mode
                + ", changed=" + changed
                + ", crafts=" + craftCount
                + ", dirty=" + dirtyCount
                + ", firstMissing=" + firstMissingIndex
                + ", missingMask=0x" + Long.toHexString(missingMask)
                + ", ghostMask=0x" + Long.toHexString(ghostMask)
                + ", missingCount=" + missingCount
                + ", newRev=" + newRev + "}";
        }
    }

    // -----------------------------------------------------------------------
    // 4. Mass-conserving atomic transfer engine
    // -----------------------------------------------------------------------

    /**
     * Executes a server-authoritative, mass-conserving JEI recipe transfer against {@code ops}.
     *
     * <p>Grid dimension checks run first before inspecting or mutating any slot. All
     * clearing, candidate selection, and batch-count binary search run on an isolated
     * snapshot. Incompatible input items are returned to player inventory (failing closed
     * with {@link JeiTransferStatus#INVENTORY_FULL} if no room exists). Mutations are
     * committed only after verifying exact stack-equivalence mass conservation, followed
     * by {@link MenuOps#broadcastChanges()}.
     *
     * <p>Bit {@code i} ({@code 0 <= i < 64}) of {@code missingMask} and {@code ghostMask}
     * corresponds to {@code recipe[i]}.
     */
    public static TransferResult executeTransfer(
        MenuOps ops,
        VanillaMenuLayout layout,
        TransferRequest req,
        RecipeSlot[] recipe
    ) {
        return executeTransfer(ops, layout, req, recipe, null);
    }

    /** Same as {@link #executeTransfer(MenuOps, VanillaMenuLayout, TransferRequest, RecipeSlot[])} with optional diagnostics. */
    public static TransferResult executeTransfer(
        MenuOps ops,
        VanillaMenuLayout layout,
        TransferRequest req,
        RecipeSlot[] recipe,
        HostDiagRing diag
    ) {
        if (ops == null || layout == null || req == null || req.mode == null) {
            int rev = ops != null ? ops.currentRevision() : 0;
            return fail(JeiTransferStatus.INVALID_REQUEST,
                (req != null && req.mode != null) ? req.mode : TransferMode.CRAFT_ONE, rev);
        }
        final TransferMode mode = req.mode;
        final int curRev = ops.currentRevision();

        if (!req.canReach) {
            return fail(JeiTransferStatus.OUT_OF_REACH, mode, curRev);
        }
        if (req.checkRevision && req.expectedRev != curRev) {
            return fail(JeiTransferStatus.STALE_REVISION, mode, curRev);
        }
        if (req.recipeWidth < 0 || req.recipeHeight < 0) {
            return fail(JeiTransferStatus.INVALID_REQUEST, mode, curRev);
        }

        final RecipeSlot[] slots = (recipe == null) ? EMPTY_RECIPE : recipe;
        int activeCount = 0;
        for (int i = 0; i < slots.length; i++) {
            RecipeSlot rs = slots[i];
            if (rs == null) {
                continue;
            }
            if (rs.countPerCraft < 0) {
                return fail(JeiTransferStatus.INVALID_REQUEST, mode, curRev);
            }
            if (rs.countPerCraft > 0) {
                if (!rs.hasValidItem()) {
                    return fail(JeiTransferStatus.INVALID_REQUEST, mode, curRev);
                }
                activeCount++;
            }
        }

        // Step 1: Check grid/capacity dimensions FIRST (zero slot reads or mutations).
        if (!recipeFitsLayout(layout, req.recipeWidth, req.recipeHeight, activeCount, slots)) {
            return fail(JeiTransferStatus.TOO_LARGE_FOR_GRID, mode, curRev);
        }

        final int totalSlots = ops.slotCount();
        if (totalSlots < layout.minSlotCount()) {
            return fail(JeiTransferStatus.INVALID_TARGET, mode, curRev);
        }

        // Step 2: Resolve and validate target menu slot indices.
        final int[] targetSlots = new int[slots.length];
        Arrays.fill(targetSlots, -1);
        final int[] inputToRecipe = new int[totalSlots];
        Arrays.fill(inputToRecipe, -1);

        for (int i = 0; i < slots.length; i++) {
            RecipeSlot rs = slots[i];
            if (rs == null) {
                continue;
            }
            int tid = resolveTargetSlot(layout, req.recipeWidth, req.recipeHeight, rs);
            if (tid < 0) {
                return fail(
                    rs.countPerCraft > 0 ? JeiTransferStatus.TOO_LARGE_FOR_GRID : JeiTransferStatus.INVALID_TARGET,
                    mode, curRev);
            }
            if (tid >= totalSlots || !layout.isInputSlot(tid) || layout.isResultSlot(tid)
                || layout.isPlayerInvSlot(tid)) {
                return fail(JeiTransferStatus.INVALID_TARGET, mode, curRev);
            }
            if (inputToRecipe[tid] != -1) {
                return fail(JeiTransferStatus.INVALID_TARGET, mode, curRev);
            }
            targetSlots[i] = tid;
            inputToRecipe[tid] = i;
        }

        // Step 2b: Handle FillGhostPattern without moving real items.
        if (mode == TransferMode.FILL_GHOST_PATTERN) {
            if (!ops.supportsGhostSlots()) {
                return fail(JeiTransferStatus.INVALID_TARGET, mode, curRev);
            }
            long ghostMask = 0L;
            int ghostWritten = 0;
            for (int i = 0; i < slots.length; i++) {
                RecipeSlot rs = slots[i];
                if (rs == null) {
                    continue;
                }
                int tid = targetSlots[i];
                if (rs.countPerCraft > 0) {
                    ops.setGhostSlot(tid, rs.primaryItemHash(), rs.countPerCraft, rs.requiredMetaId);
                    if (i < 64) {
                        ghostMask |= (1L << i);
                    }
                    ghostWritten++;
                } else {
                    ops.setGhostSlot(tid, 0L, 0, 0);
                }
            }
            boolean changed = ghostWritten > 0;
            int crafts = activeCount > 0 ? 1 : 0;
            int newRev = changed ? (curRev + 1) : curRev;
            if (changed) {
                ops.broadcastChanges();
            }
            return new TransferResult(
                changed ? JeiTransferStatus.OK : JeiTransferStatus.NO_CHANGE,
                mode, changed, crafts, 0, -1, 0L, ghostMask, 0, newRev);
        }

        // Step 3: Build tracked slot list (inputs + 36 player inventory slots) and snapshot once.
        final int[] tracked = buildTrackedSlots(layout);
        final SlotSnapshot[] orig = new SlotSnapshot[totalSlots];
        final SimSlot[] base = new SimSlot[totalSlots];
        for (int i = 0; i < tracked.length; i++) {
            int s = tracked[i];
            SlotSnapshot snap = normalizeSnapshot(ops.readSlot(s));
            orig[s] = snap;
            base[s] = SimSlot.fromSnapshot(snap);
        }

        // Step 4: Clear incompatible items from input slots back to player inventory.
        final int inputCount = layout.inputSlotCount();
        for (int i = 0; i < inputCount; i++) {
            int s = layout.inputSlot(i);
            SimSlot cur = base[s];
            if (cur.isEmpty()) {
                continue;
            }
            int ri = inputToRecipe[s];
            boolean mustClear;
            if (ri >= 0) {
                RecipeSlot rs = slots[ri];
                if (rs.countPerCraft <= 0) {
                    mustClear = true;
                } else {
                    mustClear = !(rs.matches(cur.template) && ops.mayPlace(s, cur.template));
                }
            } else {
                mustClear = layout.clearsAllInputsOnTransfer();
            }
            if (mustClear) {
                if (!ops.mayPickup(s)) {
                    return fail(JeiTransferStatus.INVALID_TARGET, mode, curRev);
                }
                if (!returnToPlayerInv(ops, layout, base, cur.template, cur.count)) {
                    return fail(JeiTransferStatus.INVENTORY_FULL, mode, curRev);
                }
                cur.clear();
            }
        }

        // If recipe requires zero items, commit any clearing that happened (or report NO_CHANGE).
        if (activeCount == 0) {
            return commitIfConserved(
                ops, diag, tracked, orig, base, JeiTransferStatus.OK, mode, 0, -1, 0L, 0L, 0, curRev);
        }

        // Step 5: Order active slots: exact items first, then tag/wildcard slots.
        final int[] order = new int[activeCount];
        int oi = 0;
        for (int pass = 0; pass < 2; pass++) {
            boolean wantTag = (pass == 1);
            for (int i = 0; i < slots.length; i++) {
                RecipeSlot rs = slots[i];
                if (rs != null && rs.countPerCraft > 0 && rs.isTag == wantTag) {
                    order[oi++] = i;
                }
            }
        }

        // Step 6: Compute minExisting sets in grid and upper-bound hiBound from effective stack caps.
        int minExisting = Integer.MAX_VALUE;
        int hiBound = Integer.MAX_VALUE;
        for (int i = 0; i < order.length; i++) {
            int ri = order[i];
            RecipeSlot rs = slots[ri];
            int tid = targetSlots[ri];
            SimSlot cur = base[tid];
            int curSets = cur.isEmpty() ? 0 : (cur.count / rs.countPerCraft);
            if (curSets < minExisting) {
                minExisting = curSets;
            }
            int maxCap;
            if (!cur.isEmpty()) {
                maxCap = effectiveSlotCap(ops, tid, cur.template);
            } else {
                maxCap = 0;
                for (int p = layout.playerInvStart(); p <= layout.playerInvEnd(); p++) {
                    SimSlot ps = base[p];
                    if (!ps.isEmpty() && rs.matches(ps.template)
                        && ops.mayPickup(p) && ops.mayPlace(tid, ps.template)) {
                        int c = effectiveSlotCap(ops, tid, ps.template);
                        if (c > maxCap) {
                            maxCap = c;
                        }
                    }
                }
            }
            int slotHi = maxCap <= 0 ? 0 : (maxCap / rs.countPerCraft);
            if (slotHi < hiBound) {
                hiBound = slotHi;
            }
        }
        if (mode == TransferMode.CRAFT_STACK && hiBound > TRANSFER_CRAFT_STACK_CAP) {
            hiBound = TRANSFER_CRAFT_STACK_CAP;
        }

        // Step 7: Dry-run simulate batch 1 (and binary search for CraftStack / CraftAll).
        final SimSlot[] bestWork = allocSimSlots(totalSlots, tracked);
        final SimSlot[] trial = allocSimSlots(totalSlots, tracked);
        final boolean[] missingFlags = new boolean[slots.length];
        final boolean[] scratchFlags = new boolean[slots.length];
        final BatchOutcome outcome = new BatchOutcome();
        int bestK;

        if (minExisting == 0) {
            tryFillBatch(ops, layout, tracked, base, slots, targetSlots, order, 1, false,
                bestWork, missingFlags, outcome);
            if (outcome.missingCount > 0) {
                if (!req.allowPartialGhost) {
                    return new TransferResult(
                        JeiTransferStatus.MISSING_INGREDIENTS,
                        mode, false, 0, 0,
                        outcome.firstMissing, outcome.missingMask, 0L, outcome.missingCount, curRev);
                }
                long ghostMask = outcome.missingMask;
                TransferResult partialRes = commitIfConserved(
                    ops, diag, tracked, orig, bestWork,
                    JeiTransferStatus.PARTIAL_GHOST, mode, 0,
                    outcome.firstMissing, outcome.missingMask, ghostMask, outcome.missingCount, curRev);
                if (partialRes.status == JeiTransferStatus.PARTIAL_GHOST && ops.supportsGhostSlots()) {
                    for (int i = 0; i < slots.length; i++) {
                        if (missingFlags[i] && slots[i] != null && slots[i].countPerCraft > 0) {
                            ops.setGhostSlot(
                                targetSlots[i], slots[i].primaryItemHash(),
                                slots[i].countPerCraft, slots[i].requiredMetaId);
                        }
                    }
                }
                return partialRes;
            }
            bestK = 1;
        } else {
            copySimSlots(tracked, base, bestWork);
            bestK = minExisting;
            if (!mode.isMax() && minExisting < hiBound) {
                tryFillBatch(ops, layout, tracked, base, slots, targetSlots, order, minExisting + 1, true,
                    trial, scratchFlags, outcome);
                if (outcome.missingCount == 0) {
                    bestK = minExisting + 1;
                    copySimSlots(tracked, trial, bestWork);
                }
            }
        }

        if (mode.isMax() && hiBound > bestK) {
            int lo = bestK + 1;
            int hi = hiBound;
            while (lo <= hi) {
                int mid = lo + ((hi - lo) >>> 1);
                tryFillBatch(ops, layout, tracked, base, slots, targetSlots, order, mid, true,
                    trial, scratchFlags, outcome);
                if (outcome.missingCount == 0) {
                    bestK = mid;
                    copySimSlots(tracked, trial, bestWork);
                    if (mid == hi) {
                        break;
                    }
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
        }

        return commitIfConserved(
            ops, diag, tracked, orig, bestWork, JeiTransferStatus.OK, mode, bestK, -1, 0L, 0L, 0, curRev);
    }

    private static boolean recipeFitsLayout(
        VanillaMenuLayout layout,
        int recipeW,
        int recipeH,
        int activeCount,
        RecipeSlot[] slots
    ) {
        if (layout.isGrid()) {
            if (recipeW > 0 && recipeW > layout.gridWidth()) {
                return false;
            }
            if (recipeH > 0 && recipeH > layout.gridHeight()) {
                return false;
            }
            int cap = layout.gridWidth() * layout.gridHeight();
            if (activeCount > cap) {
                return false;
            }
            if (recipeW == 0 && recipeH == 0) {
                for (int i = 0; i < slots.length; i++) {
                    RecipeSlot rs = slots[i];
                    if (rs != null && rs.countPerCraft > 0 && rs.explicitMenuSlot < 0
                        && rs.localIndex >= layout.inputSlotCount()) {
                        return false;
                    }
                }
            }
            return true;
        }
        return activeCount <= layout.inputSlotCount();
    }

    private static int resolveTargetSlot(VanillaMenuLayout layout, int recipeW, int recipeH, RecipeSlot rs) {
        if (rs.explicitMenuSlot >= 0) {
            return rs.explicitMenuSlot;
        }
        if (rs.localIndex < 0) {
            return -1;
        }
        if (layout.isGrid() && recipeW > 0 && recipeH > 0) {
            int col = rs.localIndex % recipeW;
            int row = rs.localIndex / recipeW;
            if (row >= recipeH || col >= layout.gridWidth() || row >= layout.gridHeight()) {
                return -1;
            }
            return layout.gridSlot(row, col);
        }
        if (rs.localIndex >= layout.inputSlotCount()) {
            return -1;
        }
        return layout.inputSlot(rs.localIndex);
    }

    private static int[] buildTrackedSlots(VanillaMenuLayout layout) {
        int inLen = layout.inputSlotCount();
        int invLen = layout.playerInvEnd() - layout.playerInvStart() + 1;
        int[] tracked = new int[inLen + invLen];
        int k = 0;
        for (int i = 0; i < inLen; i++) {
            tracked[k++] = layout.inputSlot(i);
        }
        for (int p = layout.playerInvStart(); p <= layout.playerInvEnd(); p++) {
            tracked[k++] = p;
        }
        return tracked;
    }

    private static SlotSnapshot normalizeSnapshot(SlotSnapshot snap) {
        return (snap == null || snap.isEmpty()) ? SlotSnapshot.EMPTY : snap;
    }

    private static int effectiveSlotCap(MenuOps ops, int slotIndex, SlotSnapshot stack) {
        int itemMax = (stack != null && stack.maxStack > 0) ? stack.maxStack : DEFAULT_MAX_STACK;
        int slotMax = ops.slotMaxStackSize(slotIndex);
        if (slotMax <= 0) {
            slotMax = DEFAULT_MAX_STACK;
        }
        return Math.min(itemMax, slotMax);
    }

    private static boolean returnToPlayerInv(
        MenuOps ops,
        VanillaMenuLayout layout,
        SimSlot[] work,
        SlotSnapshot template,
        int count
    ) {
        int rem = count;
        int mainStart = layout.playerInvStart();
        int hotbarStart = layout.playerHotbarStart();
        int invEnd = layout.playerInvEnd();

        // Pass order: main merge, main empty, hotbar merge, hotbar empty (matches container_screen.blood).
        for (int range = 0; range < 2 && rem > 0; range++) {
            int lo = (range == 0) ? mainStart : hotbarStart;
            int hi = (range == 0) ? (hotbarStart - 1) : invEnd;
            for (int pass = 0; pass < 2 && rem > 0; pass++) {
                boolean allowEmpty = (pass == 1);
                for (int p = lo; p <= hi && rem > 0; p++) {
                    SimSlot dst = work[p];
                    if (dst.isEmpty()) {
                        if (!allowEmpty || !ops.mayPlace(p, template)) {
                            continue;
                        }
                        int cap = effectiveSlotCap(ops, p, template);
                        if (cap <= 0) {
                            continue;
                        }
                        int put = Math.min(rem, cap);
                        dst.set(template, put);
                        rem -= put;
                    } else if (!allowEmpty && ops.canStackTogether(dst.template, template)
                        && ops.mayPlace(p, template)) {
                        int cap = effectiveSlotCap(ops, p, dst.template);
                        int space = cap - dst.count;
                        if (space > 0) {
                            int put = Math.min(rem, space);
                            dst.count += put;
                            rem -= put;
                        }
                    }
                }
            }
        }
        return rem == 0;
    }

    private static void tryFillBatch(
        MenuOps ops,
        VanillaMenuLayout layout,
        int[] tracked,
        SimSlot[] base,
        RecipeSlot[] slots,
        int[] targetSlots,
        int[] order,
        int batchK,
        boolean stopOnFirst,
        SimSlot[] trial,
        boolean[] missingFlags,
        BatchOutcome out
    ) {
        copySimSlots(tracked, base, trial);
        Arrays.fill(missingFlags, false);
        out.firstMissing = -1;
        out.missingMask = 0L;
        out.missingCount = 0;

        final long kLong = batchK;
        for (int oi = 0; oi < order.length; oi++) {
            int ri = order[oi];
            RecipeSlot rs = slots[ri];
            int tid = targetSlots[ri];
            long need = (long) rs.countPerCraft * kLong;
            SimSlot cur = trial[tid];
            boolean ok = true;

            if (!cur.isEmpty()) {
                long have = cur.count;
                if (have < need) {
                    int cap = effectiveSlotCap(ops, tid, cur.template);
                    long extra = need - have;
                    if (need > cap || countStackableInPlayer(ops, layout, trial, cur.template) < extra) {
                        ok = false;
                    } else {
                        pullStackableFromPlayer(ops, layout, trial, cur.template, (int) extra);
                        cur.count = (int) need;
                    }
                }
            } else {
                SlotSnapshot candidate = pickCandidate(ops, layout, trial, tid, rs, need);
                if (candidate == null) {
                    ok = false;
                } else {
                    pullStackableFromPlayer(ops, layout, trial, candidate, (int) need);
                    cur.set(candidate, (int) need);
                }
            }

            if (!ok) {
                missingFlags[ri] = true;
                if (out.firstMissing < 0) {
                    out.firstMissing = ri;
                }
                if (ri < 64) {
                    out.missingMask |= (1L << ri);
                }
                if (out.missingCount < 255) {
                    out.missingCount++;
                }
                if (stopOnFirst) {
                    break;
                }
            }
        }
        if (out.missingCount > 0) {
            tryFillBatchWithAlternatives(
                ops, layout, tracked, base, slots, targetSlots, order, batchK, trial, missingFlags, out);
        }
    }

    private static final int MAX_BACKTRACK_ASSIGN_NODES = 65_536;

    /**
     * Retries a failed batch by reserving requirements for pre-filled input slots first and then
     * searching for a complete assignment of stackable player-inventory groups to empty slots.
     * Leaves {@code trial}, {@code missingFlags}, and {@code out} untouched when no complete
     * assignment exists so greedy missing-slot diagnostics and partial-ghost previews are preserved.
     */
    private static void tryFillBatchWithAlternatives(
        MenuOps ops,
        VanillaMenuLayout layout,
        int[] tracked,
        SimSlot[] base,
        RecipeSlot[] slots,
        int[] targetSlots,
        int[] order,
        int batchK,
        SimSlot[] trial,
        boolean[] missingFlags,
        BatchOutcome out
    ) {
        if (batchK <= 0) {
            return;
        }
        final int invStart = layout.playerInvStart();
        final int invEnd = layout.playerInvEnd();
        final List<SlotSnapshot> groupReps = new ArrayList<SlotSnapshot>(16);
        final long[] groupAvail = new long[Math.max(0, invEnd - invStart + 1)];
        for (int p = invStart; p <= invEnd; p++) {
            SimSlot ps = base[p];
            if (ps.isEmpty() || !ops.mayPickup(p)) {
                continue;
            }
            int g = findStackableGroup(ops, groupReps, ps.template);
            if (g < 0) {
                g = groupReps.size();
                groupReps.add(ps.template);
            }
            groupAvail[g] += ps.count;
        }
        final int groupCount = groupReps.size();
        if (groupCount == 0) {
            return;
        }

        final long kLong = batchK;
        final int[] emptyOrderIdx = new int[order.length];
        final int[] emptyTid = new int[order.length];
        final long[] emptyNeed = new long[order.length];
        int emptyCount = 0;
        for (int oi = 0; oi < order.length; oi++) {
            int ri = order[oi];
            RecipeSlot rs = slots[ri];
            int tid = targetSlots[ri];
            long need = (long) rs.countPerCraft * kLong;
            if (need <= 0L || need > Integer.MAX_VALUE) {
                return;
            }
            SimSlot cur = base[tid];
            if (!cur.isEmpty()) {
                long have = cur.count;
                if (have < need) {
                    int cap = effectiveSlotCap(ops, tid, cur.template);
                    long extra = need - have;
                    if (need > cap) {
                        return;
                    }
                    int g = findStackableGroup(ops, groupReps, cur.template);
                    if (g < 0 || groupAvail[g] < extra) {
                        return;
                    }
                    groupAvail[g] -= extra;
                }
            } else {
                emptyOrderIdx[emptyCount] = oi;
                emptyTid[emptyCount] = tid;
                emptyNeed[emptyCount] = need;
                emptyCount++;
            }
        }
        if (emptyCount == 0) {
            return;
        }

        final int[][] cands = new int[emptyCount][];
        final int[] tmpCands = new int[groupCount];
        boolean allEqualNeed = true;
        final long firstNeed = emptyNeed[0];
        for (int u = 0; u < emptyCount; u++) {
            RecipeSlot rs = slots[order[emptyOrderIdx[u]]];
            int tid = emptyTid[u];
            long need = emptyNeed[u];
            if (need != firstNeed) {
                allEqualNeed = false;
            }
            int cnt = 0;
            for (int g = 0; g < groupCount; g++) {
                if (groupAvail[g] < need) {
                    continue;
                }
                SlotSnapshot rep = groupReps.get(g);
                if (rs.matches(rep) && ops.mayPlace(tid, rep)
                    && effectiveSlotCap(ops, tid, rep) >= need) {
                    tmpCands[cnt++] = g;
                }
            }
            if (cnt == 0) {
                return;
            }
            cands[u] = Arrays.copyOf(tmpCands, cnt);
        }

        final int[] assigned = new int[emptyCount];
        Arrays.fill(assigned, -1);
        final boolean solved = allEqualNeed
            ? solveUniformSlotAssignment(emptyCount, groupCount, groupAvail, firstNeed, cands, assigned)
            : solveWeightedSlotAssignment(emptyCount, groupCount, groupAvail, emptyNeed, cands, assigned);
        if (!solved) {
            return;
        }

        copySimSlots(tracked, base, trial);
        for (int oi = 0; oi < order.length; oi++) {
            int ri = order[oi];
            int tid = targetSlots[ri];
            SimSlot cur = trial[tid];
            if (!cur.isEmpty()) {
                long need = (long) slots[ri].countPerCraft * kLong;
                if (cur.count < need) {
                    pullStackableFromPlayer(ops, layout, trial, cur.template, (int) (need - cur.count));
                    cur.count = (int) need;
                }
            }
        }
        for (int u = 0; u < emptyCount; u++) {
            int tid = emptyTid[u];
            int need = (int) emptyNeed[u];
            SlotSnapshot chosen = groupReps.get(assigned[u]);
            pullStackableFromPlayer(ops, layout, trial, chosen, need);
            trial[tid].set(chosen, need);
        }
        Arrays.fill(missingFlags, false);
        out.firstMissing = -1;
        out.missingMask = 0L;
        out.missingCount = 0;
    }

    private static int findStackableGroup(MenuOps ops, List<SlotSnapshot> reps, SlotSnapshot template) {
        for (int i = 0; i < reps.size(); i++) {
            if (ops.canStackTogether(reps.get(i), template)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean solveUniformSlotAssignment(
        int emptyCount,
        int groupCount,
        long[] groupAvail,
        long need,
        int[][] cands,
        int[] assigned
    ) {
        final int[] cap = new int[groupCount];
        final int[] used = new int[groupCount];
        final int[][] owner = new int[groupCount][];
        for (int g = 0; g < groupCount; g++) {
            int c = (int) Math.min((long) emptyCount, groupAvail[g] / need);
            cap[g] = c;
            if (c > 0) {
                owner[g] = new int[c];
            }
        }
        final int[] visited = new int[groupCount];
        for (int u = 0; u < emptyCount; u++) {
            if (!kuhnAugment(u, u + 1, cands, cap, used, owner, visited, assigned)) {
                return false;
            }
        }
        return true;
    }

    private static boolean kuhnAugment(
        int u,
        int stamp,
        int[][] cands,
        int[] cap,
        int[] used,
        int[][] owner,
        int[] visited,
        int[] assigned
    ) {
        int[] list = cands[u];
        for (int i = 0; i < list.length; i++) {
            int g = list[i];
            if (used[g] < cap[g]) {
                owner[g][used[g]++] = u;
                assigned[u] = g;
                return true;
            }
        }
        for (int i = 0; i < list.length; i++) {
            int g = list[i];
            if (visited[g] == stamp) {
                continue;
            }
            visited[g] = stamp;
            int count = used[g];
            int[] members = owner[g];
            for (int k = 0; k < count; k++) {
                int prev = members[k];
                if (kuhnAugment(prev, stamp, cands, cap, used, owner, visited, assigned)) {
                    members[k] = u;
                    assigned[u] = g;
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean solveWeightedSlotAssignment(
        int emptyCount,
        int groupCount,
        long[] groupAvail,
        long[] emptyNeed,
        int[][] cands,
        int[] assigned
    ) {
        final boolean useMask = emptyCount <= 63;
        final long[] groupSlotMask = new long[groupCount];
        if (useMask) {
            for (int u = 0; u < emptyCount; u++) {
                long bit = 1L << u;
                int[] list = cands[u];
                for (int i = 0; i < list.length; i++) {
                    groupSlotMask[list[i]] |= bit;
                }
            }
        }
        final long[] remaining = groupAvail.clone();
        final boolean[] done = new boolean[emptyCount];
        final int[] budget = new int[] { MAX_BACKTRACK_ASSIGN_NODES };
        final long[] triedMask = useMask ? new long[emptyCount * groupCount] : null;
        final long[] triedCap = useMask ? new long[emptyCount * groupCount] : null;
        return backtrackWeighted(
            0, emptyCount, groupCount, remaining, emptyNeed, cands,
            useMask, groupSlotMask, done, assigned, budget, triedMask, triedCap);
    }

    private static boolean backtrackWeighted(
        int depth,
        int emptyCount,
        int groupCount,
        long[] remaining,
        long[] emptyNeed,
        int[][] cands,
        boolean useMask,
        long[] groupSlotMask,
        boolean[] done,
        int[] assigned,
        int[] budget,
        long[] triedMask,
        long[] triedCap
    ) {
        if (depth == emptyCount) {
            return true;
        }
        if (budget[0] <= 0) {
            return false;
        }
        budget[0]--;

        int bestSlot = -1;
        int bestOptions = Integer.MAX_VALUE;
        long totalDemand = 0L;
        long unassignedMask = 0L;
        for (int u = 0; u < emptyCount; u++) {
            if (done[u]) {
                continue;
            }
            if (useMask) {
                unassignedMask |= (1L << u);
            }
            long need = emptyNeed[u];
            totalDemand += need;
            int opts = 0;
            int[] list = cands[u];
            for (int i = 0; i < list.length; i++) {
                if (remaining[list[i]] >= need) {
                    opts++;
                }
            }
            if (opts == 0) {
                return false;
            }
            if (opts < bestOptions) {
                bestOptions = opts;
                bestSlot = u;
            }
        }

        if (useMask) {
            long totalUsable = 0L;
            for (int g = 0; g < groupCount; g++) {
                long mask = groupSlotMask[g] & unassignedMask;
                if (mask == 0L) {
                    continue;
                }
                long rem = remaining[g];
                long maxDemand = 0L;
                long m = mask;
                while (m != 0L) {
                    long nu = emptyNeed[Long.numberOfTrailingZeros(m)];
                    if (rem >= nu) {
                        maxDemand += nu;
                    }
                    m &= m - 1L;
                }
                if (maxDemand > 0L) {
                    totalUsable += Math.min(rem, maxDemand);
                }
            }
            if (totalUsable < totalDemand) {
                return false;
            }
        }

        final int u = bestSlot;
        final long need = emptyNeed[u];
        final int[] list = cands[u];
        final int baseOff = depth * groupCount;
        int triedCount = 0;
        done[u] = true;
        for (int i = 0; i < list.length; i++) {
            int g = list[i];
            long rem = remaining[g];
            if (rem < need) {
                continue;
            }
            long activeMask = 0L;
            long cappedRem = rem;
            if (useMask) {
                activeMask = groupSlotMask[g] & unassignedMask;
                long maxDemand = 0L;
                long m = activeMask;
                while (m != 0L) {
                    maxDemand += emptyNeed[Long.numberOfTrailingZeros(m)];
                    m &= m - 1L;
                }
                if (cappedRem > maxDemand) {
                    cappedRem = maxDemand;
                }
                boolean duplicate = false;
                for (int t = 0; t < triedCount; t++) {
                    if (triedMask[baseOff + t] == activeMask && triedCap[baseOff + t] == cappedRem) {
                        duplicate = true;
                        break;
                    }
                }
                if (duplicate) {
                    continue;
                }
            }
            remaining[g] = rem - need;
            assigned[u] = g;
            if (backtrackWeighted(
                depth + 1, emptyCount, groupCount, remaining, emptyNeed, cands,
                useMask, groupSlotMask, done, assigned, budget, triedMask, triedCap)) {
                return true;
            }
            remaining[g] = rem;
            assigned[u] = -1;
            if (budget[0] <= 0) {
                break;
            }
            if (useMask) {
                triedMask[baseOff + triedCount] = activeMask;
                triedCap[baseOff + triedCount] = cappedRem;
                triedCount++;
            }
        }
        done[u] = false;
        return false;
    }

    private static SlotSnapshot pickCandidate(
        MenuOps ops,
        VanillaMenuLayout layout,
        SimSlot[] trial,
        int targetSlot,
        RecipeSlot rs,
        long need
    ) {
        if (need <= 0L || need > Integer.MAX_VALUE) {
            return null;
        }
        int start = layout.playerInvStart();
        int end = layout.playerInvEnd();
        List<SlotSnapshot> seen = new ArrayList<SlotSnapshot>(8);
        for (int p = start; p <= end; p++) {
            SimSlot ps = trial[p];
            if (ps.isEmpty() || !ops.mayPickup(p) || !rs.matches(ps.template)
                || !ops.mayPlace(targetSlot, ps.template)) {
                continue;
            }
            if (effectiveSlotCap(ops, targetSlot, ps.template) < need) {
                continue;
            }
            boolean alreadyChecked = false;
            for (int i = 0; i < seen.size(); i++) {
                if (ops.canStackTogether(seen.get(i), ps.template)) {
                    alreadyChecked = true;
                    break;
                }
            }
            if (alreadyChecked) {
                continue;
            }
            if (countStackableInPlayer(ops, layout, trial, ps.template) >= need) {
                return ps.template;
            }
            seen.add(ps.template);
        }
        return null;
    }

    private static long countStackableInPlayer(
        MenuOps ops,
        VanillaMenuLayout layout,
        SimSlot[] trial,
        SlotSnapshot template
    ) {
        long total = 0L;
        for (int p = layout.playerInvStart(); p <= layout.playerInvEnd(); p++) {
            SimSlot ps = trial[p];
            if (!ps.isEmpty() && ops.mayPickup(p) && ops.canStackTogether(ps.template, template)) {
                total += ps.count;
            }
        }
        return total;
    }

    private static void pullStackableFromPlayer(
        MenuOps ops,
        VanillaMenuLayout layout,
        SimSlot[] trial,
        SlotSnapshot template,
        int amount
    ) {
        int rem = amount;
        for (int p = layout.playerInvStart(); p <= layout.playerInvEnd() && rem > 0; p++) {
            SimSlot ps = trial[p];
            if (!ps.isEmpty() && ops.mayPickup(p) && ops.canStackTogether(ps.template, template)) {
                int take = Math.min(rem, ps.count);
                ps.count -= take;
                if (ps.count == 0) {
                    ps.clear();
                }
                rem -= take;
            }
        }
    }

    private static TransferResult commitIfConserved(
        MenuOps ops,
        HostDiagRing diag,
        int[] tracked,
        SlotSnapshot[] orig,
        SimSlot[] next,
        JeiTransferStatus successStatus,
        TransferMode mode,
        int craftCount,
        int firstMissing,
        long missingMask,
        long ghostMask,
        int missingCount,
        int curRev
    ) {
        // Pre-commit mass conservation & stack-cap verification (fail closed, zero writes on mismatch).
        if (!verifyMassAndCaps(ops, tracked, orig, next)) {
            error(diag, "VXFER_MASS_INVARIANT",
                "Aborted JEI transfer: pre-commit mass conservation or max-stack check failed");
            return fail(JeiTransferStatus.INVALID_REQUEST, mode, curRev);
        }

        int[] dirtySlots = new int[tracked.length];
        SlotSnapshot[] dirtyOrig = new SlotSnapshot[tracked.length];
        int dirtyCount = 0;
        for (int i = 0; i < tracked.length; i++) {
            int s = tracked[i];
            if (!sameSlotState(ops, orig[s], next[s])) {
                dirtySlots[dirtyCount] = s;
                dirtyOrig[dirtyCount] = orig[s];
                dirtyCount++;
            }
        }
        if (dirtyCount == 0) {
            JeiTransferStatus st = (successStatus == JeiTransferStatus.OK)
                ? JeiTransferStatus.NO_CHANGE : successStatus;
            return new TransferResult(
                st, mode, false, craftCount, 0, firstMissing, missingMask, ghostMask, missingCount, curRev);
        }

        int attemptedCount = 0;
        try {
            for (int i = 0; i < dirtyCount; i++) {
                int s = dirtySlots[i];
                SimSlot dst = next[s];
                // Record the attempted slot before calling writeSlot so a partial post-write
                // failure (for example setItem succeeds and setChanged throws) still rolls back
                // slot s in reverse order and broadcasts the restored state.
                attemptedCount = i + 1;
                ops.writeSlot(s, dst.isEmpty() ? null : dst.template, dst.count);
            }
        } catch (RuntimeException | Error ex) {
            for (int i = attemptedCount - 1; i >= 0; i--) {
                int s = dirtySlots[i];
                SlotSnapshot prev = dirtyOrig[i];
                try {
                    ops.writeSlot(s, prev.isEmpty() ? null : prev, prev.count);
                } catch (Throwable rb) {
                    ex.addSuppressed(rb);
                    error(diag, "VXFER_ROLLBACK_FAIL",
                        "Failed rolling back slot " + s + " after commit error: " + rb);
                }
            }
            error(diag, "VXFER_COMMIT_FAIL",
                "JEI transfer commit failed after " + attemptedCount + " attempted writes: " + ex);
            if (attemptedCount > 0) {
                try {
                    ops.broadcastChanges();
                } catch (Throwable bc) {
                    ex.addSuppressed(bc);
                    error(diag, "VXFER_BROADCAST_FAIL", "broadcastChanges failed after rollback: " + bc);
                }
            }
            throw ex;
        }

        ops.broadcastChanges();
        int newRev = curRev + 1;
        return new TransferResult(
            successStatus, mode, true, craftCount, dirtyCount,
            firstMissing, missingMask, ghostMask, missingCount, newRev);
    }

    private static boolean verifyMassAndCaps(
        MenuOps ops,
        int[] tracked,
        SlotSnapshot[] orig,
        SimSlot[] next
    ) {
        List<MassBucket> buckets = new ArrayList<MassBucket>(tracked.length);
        long origTotal = 0L;
        for (int i = 0; i < tracked.length; i++) {
            SlotSnapshot s = orig[tracked[i]];
            if (!s.isEmpty()) {
                addMass(ops, buckets, s, s.count);
                origTotal += s.count;
            }
        }
        long nextTotal = 0L;
        for (int i = 0; i < tracked.length; i++) {
            int idx = tracked[i];
            SimSlot s = next[idx];
            if (!s.isEmpty()) {
                if (s.count <= 0) {
                    return false;
                }
                // Only enforce cap on slots that changed or grew; preserve pre-existing oversized stacks untouched.
                SlotSnapshot prev = orig[idx];
                boolean grew = prev.isEmpty() || !ops.canStackTogether(prev, s.template) || s.count > prev.count;
                if (grew && s.count > effectiveSlotCap(ops, idx, s.template)) {
                    return false;
                }
                if (!subtractMass(ops, buckets, s.template, s.count)) {
                    return false;
                }
                nextTotal += s.count;
            }
        }
        if (origTotal != nextTotal) {
            return false;
        }
        for (int i = 0; i < buckets.size(); i++) {
            if (buckets.get(i).total != 0L) {
                return false;
            }
        }
        return true;
    }

    private static void addMass(MenuOps ops, List<MassBucket> buckets, SlotSnapshot rep, int delta) {
        for (int i = 0; i < buckets.size(); i++) {
            MassBucket b = buckets.get(i);
            if (ops.canStackTogether(b.rep, rep)) {
                b.total += delta;
                return;
            }
        }
        buckets.add(new MassBucket(rep, delta));
    }

    private static boolean subtractMass(MenuOps ops, List<MassBucket> buckets, SlotSnapshot rep, int delta) {
        for (int i = 0; i < buckets.size(); i++) {
            MassBucket b = buckets.get(i);
            if (ops.canStackTogether(b.rep, rep)) {
                b.total -= delta;
                return b.total >= 0L;
            }
        }
        return false;
    }

    private static boolean sameSlotState(MenuOps ops, SlotSnapshot orig, SimSlot next) {
        if (orig.isEmpty()) {
            return next.isEmpty();
        }
        if (next.isEmpty()) {
            return false;
        }
        if (orig.count != next.count) {
            return false;
        }
        if (orig == next.template) {
            return true;
        }
        return ops.canStackTogether(orig, next.template);
    }

    private static TransferResult fail(JeiTransferStatus status, TransferMode mode, int rev) {
        return new TransferResult(status, mode, false, 0, 0, -1, 0L, 0L, 0, rev);
    }

    private static SimSlot[] allocSimSlots(int totalSlots, int[] tracked) {
        SimSlot[] arr = new SimSlot[totalSlots];
        for (int i = 0; i < tracked.length; i++) {
            arr[tracked[i]] = new SimSlot(null, 0);
        }
        return arr;
    }

    private static void copySimSlots(int[] tracked, SimSlot[] src, SimSlot[] dst) {
        for (int i = 0; i < tracked.length; i++) {
            int s = tracked[i];
            dst[s].template = src[s].template;
            dst[s].count = src[s].count;
        }
    }

    private static final class SimSlot {
        SlotSnapshot template;
        int count;

        SimSlot(SlotSnapshot template, int count) {
            this.template = template;
            this.count = count;
        }

        static SimSlot fromSnapshot(SlotSnapshot snap) {
            return snap.isEmpty() ? new SimSlot(null, 0) : new SimSlot(snap, snap.count);
        }

        boolean isEmpty() {
            return template == null || count <= 0;
        }

        void set(SlotSnapshot template, int count) {
            if (template == null || template.isEmpty() || count <= 0) {
                clear();
            } else {
                this.template = template;
                this.count = count;
            }
        }

        void clear() {
            this.template = null;
            this.count = 0;
        }
    }

    private static final class BatchOutcome {
        int firstMissing;
        long missingMask;
        int missingCount;
    }

    private static final class MassBucket {
        final SlotSnapshot rep;
        long total;

        MassBucket(SlotSnapshot rep, long total) {
            this.rep = rep;
            this.total = total;
        }
    }

    // -----------------------------------------------------------------------
    // 5. OP-gated / Creative-gated utility actions
    // -----------------------------------------------------------------------

    /** Server-side JEI utility/cheat actions. */
    public enum UtilityAction {
        /** Clears the stack currently carried on the player's cursor (OP >= 2 or Creative). */
        TRASH_CURSOR(true),
        /** Grants an item stack to the player's inventory, cursor, or hotbar slot (OP >= 2 or Creative). */
        GIVE_ITEM(true),
        /** Advances world time to a target time-of-day (OP >= 2 only). */
        SET_TIME(false),
        /** Sets world weather state and duration (OP >= 2 only). */
        SET_WEATHER(false),
        /** Changes the player's game mode (OP >= 2 only). */
        SET_GAMEMODE(false),
        /** Restores the player's health to maximum (OP >= 2 only). */
        HEAL(false),
        /** Restores the player's hunger and saturation to maximum (OP >= 2 only). */
        FEED(false),
        /** Toggles rain vs clear weather (OP >= 2 only). */
        TOGGLE_RAIN(false);

        private final boolean allowedInCreative;

        UtilityAction(boolean allowedInCreative) {
            this.allowedInCreative = allowedInCreative;
        }

        /**
         * Returns {@code true} if a non-OP player in Creative mode may execute this action.
         * World-altering and privilege actions always require {@code hasPermission(2)}.
         */
        public boolean allowedInCreative() {
            return allowedInCreative;
        }
    }

    /** Target weather state for {@link UtilityAction#SET_WEATHER}. */
    public enum WeatherKind {
        CLEAR(0),
        RAIN(1),
        THUNDER(2);

        private final int code;

        WeatherKind(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }
    }

    /** Immutable server-side utility action request. */
    public static final class UtilityRequest {
        public final UtilityAction action;
        public final long itemHash;
        public final int count;
        public final int metaId;
        public final long timeOfDay;
        public final WeatherKind weather;
        public final int weatherDurationTicks;
        public final int gameMode;
        /**
         * Resource kind discriminator ({@code 0..255}) for {@link UtilityAction#GIVE_ITEM};
         * defaults to {@link #UTILITY_GIVE_KIND_ITEM} ({@code 0}) for {@code JUT1} and other actions.
         */
        public final int giveKind;
        /**
         * Placement target for {@link UtilityAction#GIVE_ITEM}; defaults to
         * {@link CheatGiveTarget#INVENTORY} for {@code JUT1} and other actions, or {@code null}
         * when an unknown target was supplied.
         */
        public final CheatGiveTarget giveTarget;
        /**
         * Hotbar slot index ({@code 0..8}) when {@link #giveTarget} is
         * {@link CheatGiveTarget#HOTBAR_SLOT}; {@link #UTILITY_NO_HOTBAR_SLOT} ({@code -1})
         * otherwise (including {@code JUT1} and other actions).
         */
        public final int giveHotbarSlot;

        private UtilityRequest(
            UtilityAction action,
            long itemHash,
            int count,
            int metaId,
            long timeOfDay,
            WeatherKind weather,
            int weatherDurationTicks,
            int gameMode
        ) {
            this(
                action, itemHash, count, metaId, timeOfDay, weather, weatherDurationTicks, gameMode,
                UTILITY_GIVE_KIND_ITEM, CheatGiveTarget.INVENTORY, UTILITY_NO_HOTBAR_SLOT
            );
        }

        private UtilityRequest(
            UtilityAction action,
            long itemHash,
            int count,
            int metaId,
            long timeOfDay,
            WeatherKind weather,
            int weatherDurationTicks,
            int gameMode,
            int giveKind,
            CheatGiveTarget giveTarget,
            int giveHotbarSlot
        ) {
            this.action = action;
            this.itemHash = itemHash;
            this.count = count;
            this.metaId = metaId;
            this.timeOfDay = timeOfDay;
            this.weather = weather;
            this.weatherDurationTicks = weatherDurationTicks;
            this.gameMode = gameMode;
            this.giveKind = giveKind;
            this.giveTarget = giveTarget;
            this.giveHotbarSlot = giveHotbarSlot;
        }

        /** Returns the {@code JUT2} resource kind discriminator ({@code 0..255}). */
        public int giveKind() {
            return giveKind;
        }

        /** Returns the {@code JUT2} placement target, or {@code null} if unknown/unset. */
        public CheatGiveTarget giveTarget() {
            return giveTarget;
        }

        /** Returns the {@code JUT2} hotbar slot ({@code 0..8}), or {@link #UTILITY_NO_HOTBAR_SLOT} ({@code -1}). */
        public int giveHotbarSlot() {
            return giveHotbarSlot;
        }

        public static UtilityRequest trashCursor() {
            return new UtilityRequest(UtilityAction.TRASH_CURSOR, 0L, 0, 0, 0L, null, 0, -1);
        }

        public static UtilityRequest giveItem(long itemHash, int count, int metaId) {
            return new UtilityRequest(UtilityAction.GIVE_ITEM, itemHash, count, metaId, 0L, null, 0, -1);
        }

        /**
         * Builds a {@link UtilityAction#GIVE_ITEM} request with explicit {@code JUT2} placement metadata.
         *
         * <p>{@code hotbarSlot} must be in {@code 0..8} when {@code target} is
         * {@link CheatGiveTarget#HOTBAR_SLOT}, and {@link #UTILITY_NO_HOTBAR_SLOT} ({@code -1})
         * otherwise. Invalid parameters are rejected with {@link #UTILITY_STATUS_BAD_REQUEST}
         * by {@link #executeUtility} before any authorization or inventory mutation.
         */
        public static UtilityRequest giveItem(
            int kind,
            long itemHash,
            int count,
            int metaId,
            CheatGiveTarget target,
            int hotbarSlot
        ) {
            return new UtilityRequest(
                UtilityAction.GIVE_ITEM, itemHash, count, metaId, 0L, null, 0, -1,
                kind, target, hotbarSlot
            );
        }

        public static UtilityRequest setTime(long timeOfDay) {
            return new UtilityRequest(UtilityAction.SET_TIME, 0L, 0, 0, timeOfDay, null, 0, -1);
        }

        public static UtilityRequest setWeather(WeatherKind weather, int durationTicks) {
            return new UtilityRequest(UtilityAction.SET_WEATHER, 0L, 0, 0, 0L, weather, durationTicks, -1);
        }

        public static UtilityRequest setGamemode(int gameMode) {
            return new UtilityRequest(UtilityAction.SET_GAMEMODE, 0L, 0, 0, 0L, null, 0, gameMode);
        }

        public static UtilityRequest heal() {
            return new UtilityRequest(UtilityAction.HEAL, 0L, 0, 0, 0L, null, 0, -1);
        }

        public static UtilityRequest feed() {
            return new UtilityRequest(UtilityAction.FEED, 0L, 0, 0, 0L, null, 0, -1);
        }

        public static UtilityRequest toggleRain() {
            return new UtilityRequest(UtilityAction.TOGGLE_RAIN, 0L, 0, 0, 0L, null, 0, -1);
        }

        /**
         * Decodes a 24-byte {@code JUT1} utility packet matching {@code mods/jei/utility.blood}.
         *
         * <p>{@code GiveItem} counts are validated in full signed 64-bit width against
         * {@code [1..MAX_GIVE_COUNT]} ({@code 1..2304}) before narrowing to {@code int}.
         *
         * @throws IllegalArgumentException if framing, opcode, or unused fields are invalid.
         */
        public static UtilityRequest decodeJut1(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != UTILITY_PACKET_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid JUT1 length: " + len + " (expected " + UTILITY_PACKET_BYTES + ")");
            }
            int magic = Xxh64.le32(src, off);
            if (magic != UTILITY_MAGIC) {
                throw new IllegalArgumentException("Invalid JUT1 magic: 0x" + Integer.toHexString(magic));
            }
            int ver = le16(src, off + 4);
            if (ver != UTILITY_VERSION) {
                throw new IllegalArgumentException("Unsupported JUT1 version: " + ver);
            }
            int op = src[off + 6] & 0xFF;
            int sub = src[off + 7] & 0xFF;
            long arg0 = Xxh64.le64(src, off + 8);
            long arg1 = Xxh64.le64(src, off + 16);

            if (op == UT_OP_GIVE_ITEM) {
                if (sub != 0 || arg0 == 0L || !isValidGiveCount(arg1)) {
                    throw new IllegalArgumentException("Invalid JUT1 GiveItem payload");
                }
                return giveItem(arg0, (int) arg1, 0);
            }
            if (sub != 0 || arg0 != 0L || arg1 != 0L) {
                throw new IllegalArgumentException("Non-zero reserved payload in JUT1 opcode " + op);
            }
            switch (op) {
                case UT_OP_TIME_DAWN:
                    return setTime(TIME_DAWN);
                case UT_OP_TIME_NOON:
                    return setTime(TIME_NOON);
                case UT_OP_TIME_DUSK:
                    return setTime(TIME_DUSK);
                case UT_OP_TIME_MIDNIGHT:
                    return setTime(TIME_MIDNIGHT);
                case UT_OP_TOGGLE_RAIN:
                    return toggleRain();
                case UT_OP_HEAL:
                    return heal();
                case UT_OP_MODE_SURVIVAL:
                    return setGamemode(PlayerInvSync.GAME_MODE_SURVIVAL);
                case UT_OP_MODE_CREATIVE:
                    return setGamemode(PlayerInvSync.GAME_MODE_CREATIVE);
                case UT_OP_MODE_ADVENTURE:
                    return setGamemode(PlayerInvSync.GAME_MODE_ADVENTURE);
                case UT_OP_TRASH_CURSOR:
                    return trashCursor();
                default:
                    throw new IllegalArgumentException("Unsupported JUT1 host utility opcode: " + op);
            }
        }

        /**
         * Decodes a 32-byte {@code JUT2} extended cheat-give packet into a
         * {@link UtilityRequest}, preserving {@code key}, {@code count}, {@code metaId},
         * {@code kind}, {@code target}, and {@code hotbarSlot} (using
         * {@link #UTILITY_NO_HOTBAR_SLOT} for non-hotbar targets).
         *
         * @throws IllegalArgumentException if framing, target, reserved bytes, hotbar slot, key, or count are invalid.
         */
        public static UtilityRequest decodeJut2(byte[] src, int off, int len) {
            return CheatGiveRequest.decode(src, off, len).toUtilityRequest();
        }
    }

    /** Placement destination carried by a 32-byte {@code JUT2} {@link CheatGiveRequest}. */
    public enum CheatGiveTarget {
        /** Insert into the player's inventory slots (tag {@code 0}). */
        INVENTORY(UTILITY_GIVE_TARGET_INVENTORY),
        /** Place directly onto the player's carried cursor stack (tag {@code 1}). */
        MOUSE_PICKUP(UTILITY_GIVE_TARGET_CURSOR),
        /** Place directly into hotbar slot {@code 0..8} (tag {@code 2}). */
        HOTBAR_SLOT(UTILITY_GIVE_TARGET_HOTBAR_SLOT);

        private final int code;

        CheatGiveTarget(int code) {
            this.code = code;
        }

        /** Canonical unsigned wire tag ({@code 0..2}). */
        public int code() {
            return code;
        }

        /** Decodes a canonical wire tag ({@code 0..2}), returning {@code null} when invalid. */
        public static CheatGiveTarget fromCode(int raw) {
            switch (raw) {
                case UTILITY_GIVE_TARGET_INVENTORY:
                    return INVENTORY;
                case UTILITY_GIVE_TARGET_CURSOR:
                    return MOUSE_PICKUP;
                case UTILITY_GIVE_TARGET_HOTBAR_SLOT:
                    return HOTBAR_SLOT;
                default:
                    return null;
            }
        }
    }

    /**
     * Decoded 32-byte {@code JUT2} extended cheat-give packet matching
     * {@code mods/jei/utility.blood}.
     *
     * <p>Little-endian wire layout: magic {@code 0..4}, version {@code 4..6},
     * target tag {@code 6}, hotbar slot {@code 7}, resource kind {@code 8},
     * reserved zero pad {@code 9..12}, {@code meta_id} {@code 12..16},
     * {@code key} {@code 16..24}, {@code count} {@code 24..32}.
     *
     * <p>The signed 64-bit wire {@code count} is validated against {@code [1..MAX_GIVE_COUNT]}
     * ({@code 1..2304}, matching {@code JHK_MAX_GIVE_COUNT} in {@code mods/jei/hooks.blood} and
     * {@link UtilityRequest#decodeJut1(byte[], int, int)}) before narrowing to {@code int}.
     */
    public static final class CheatGiveRequest {
        /** Unsigned resource kind discriminator ({@code 0..255}). */
        public final int kind;
        /** Non-zero packed resource key or canonical item hash. */
        public final long key;
        /** 32-bit metadata or component intern identifier ({@code 0} when absent). */
        public final int metaId;
        /** Requested item count in {@code [1..MAX_GIVE_COUNT]}. */
        public final int count;
        /** Placement destination. */
        public final CheatGiveTarget target;
        /** Hotbar slot index ({@code 0..8} for {@link CheatGiveTarget#HOTBAR_SLOT}, {@code 0} otherwise). */
        public final int hotbarSlot;

        /** Constructs a validated {@code JUT2} extended cheat-give request. */
        public CheatGiveRequest(int kind, long key, int metaId, int count, CheatGiveTarget target, int hotbarSlot) {
            if (!isValidGiveKind(kind)) {
                throw new IllegalArgumentException("Invalid JUT2 kind: " + kind);
            }
            if (key == 0L) {
                throw new IllegalArgumentException("Invalid JUT2 key: 0");
            }
            if (!isValidGiveCount(count)) {
                throw new IllegalArgumentException(
                    "Invalid JUT2 count: " + count + " (expected 1.." + MAX_GIVE_COUNT + ")");
            }
            if (target == null) {
                throw new IllegalArgumentException("JUT2 target is null");
            }
            validateTargetSlot(target, hotbarSlot);
            this.kind = kind;
            this.key = key;
            this.metaId = metaId;
            this.count = count;
            this.target = target;
            this.hotbarSlot = hotbarSlot;
        }

        private static void validateTargetSlot(CheatGiveTarget target, int hotbarSlot) {
            if (target == CheatGiveTarget.HOTBAR_SLOT) {
                if (hotbarSlot < 0 || hotbarSlot >= UTILITY_HOTBAR_SLOTS) {
                    throw new IllegalArgumentException("Invalid JUT2 hotbar slot: " + hotbarSlot);
                }
            } else if (hotbarSlot != 0) {
                throw new IllegalArgumentException("Non-zero JUT2 hotbar slot for target " + target + ": " + hotbarSlot);
            }
        }

        /**
         * Converts this request to a {@link UtilityRequest}, preserving {@code kind},
         * {@code key}, {@code count}, {@code metaId}, {@code target}, and {@code hotbarSlot}
         * (normalized to {@link #UTILITY_NO_HOTBAR_SLOT} when {@code target} is not
         * {@link CheatGiveTarget#HOTBAR_SLOT}).
         */
        public UtilityRequest toUtilityRequest() {
            int slot = (target == CheatGiveTarget.HOTBAR_SLOT) ? hotbarSlot : UTILITY_NO_HOTBAR_SLOT;
            return UtilityRequest.giveItem(kind, key, count, metaId, target, slot);
        }

        /** Encodes this 32-byte little-endian {@code JUT2} packet into a fresh array. */
        public byte[] encode() {
            byte[] out = new byte[UTILITY_GIVE_EX_BYTES];
            encode(out, 0);
            return out;
        }

        /** Encodes this 32-byte little-endian {@code JUT2} packet into {@code dst} starting at {@code off}. */
        public void encode(byte[] dst, int off) {
            checkSlice(dst, off, UTILITY_GIVE_EX_BYTES);
            Xxh64.putLe32(dst, off, UTILITY_GIVE_EX_MAGIC);
            dst[off + 4] = (byte) UTILITY_GIVE_EX_VERSION;
            dst[off + 5] = (byte) (UTILITY_GIVE_EX_VERSION >>> 8);
            dst[off + 6] = (byte) target.code();
            dst[off + 7] = (byte) hotbarSlot;
            dst[off + 8] = (byte) kind;
            dst[off + 9] = 0;
            dst[off + 10] = 0;
            dst[off + 11] = 0;
            Xxh64.putLe32(dst, off + 12, metaId);
            putLe64(dst, off + 16, key);
            putLe64(dst, off + 24, count);
        }

        /** Decodes a 32-byte {@code JUT2} extended cheat-give packet. */
        public static CheatGiveRequest decode(byte[] src) {
            if (src == null) {
                throw new IllegalArgumentException("Buffer is null");
            }
            return decode(src, 0, src.length);
        }

        /**
         * Decodes a 32-byte {@code JUT2} extended cheat-give slice directly with no
         * intermediate buffer copies.
         *
         * @throws IllegalArgumentException if framing, target, reserved bytes, key, or count are invalid.
         */
        public static CheatGiveRequest decode(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != UTILITY_GIVE_EX_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid JUT2 length: " + len + " (expected " + UTILITY_GIVE_EX_BYTES + ")");
            }
            int magic = Xxh64.le32(src, off);
            if (magic != UTILITY_GIVE_EX_MAGIC) {
                throw new IllegalArgumentException("Invalid JUT2 magic: 0x" + Integer.toHexString(magic));
            }
            int ver = le16(src, off + 4);
            if (ver != UTILITY_GIVE_EX_VERSION) {
                throw new IllegalArgumentException("Unsupported JUT2 version: " + ver);
            }
            if (src[off + 9] != 0 || src[off + 10] != 0 || src[off + 11] != 0) {
                throw new IllegalArgumentException("Non-zero JUT2 reserved bytes");
            }
            int targetTag = src[off + 6] & 0xFF;
            CheatGiveTarget target = CheatGiveTarget.fromCode(targetTag);
            if (target == null) {
                throw new IllegalArgumentException("Unsupported JUT2 target tag: " + targetTag);
            }
            int hotbarSlot = src[off + 7] & 0xFF;
            validateTargetSlot(target, hotbarSlot);
            int kind = src[off + 8] & 0xFF;
            int metaId = Xxh64.le32(src, off + 12);
            long key = Xxh64.le64(src, off + 16);
            long rawCount = Xxh64.le64(src, off + 24);
            if (key == 0L) {
                throw new IllegalArgumentException("Invalid JUT2 key: 0");
            }
            if (!isValidGiveCount(rawCount)) {
                throw new IllegalArgumentException(
                    "Invalid JUT2 count: " + rawCount + " (expected 1.." + MAX_GIVE_COUNT + ")");
            }
            return new CheatGiveRequest(kind, key, metaId, (int) rawCount, target, hotbarSlot);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CheatGiveRequest)) {
                return false;
            }
            CheatGiveRequest that = (CheatGiveRequest) o;
            return kind == that.kind
                && key == that.key
                && metaId == that.metaId
                && count == that.count
                && target == that.target
                && hotbarSlot == that.hotbarSlot;
        }

        @Override
        public int hashCode() {
            int h = kind;
            h = 31 * h + Long.hashCode(key);
            h = 31 * h + metaId;
            h = 31 * h + count;
            h = 31 * h + target.code();
            return 31 * h + hotbarSlot;
        }

        @Override
        public String toString() {
            return "CheatGiveRequest{kind=" + kind
                + ", key=0x" + Long.toHexString(key)
                + ", metaId=" + Integer.toUnsignedString(metaId)
                + ", count=" + count
                + ", target=" + target
                + ", hotbarSlot=" + hotbarSlot + "}";
        }
    }

    /** Decoded 36-byte sequenced {@code JUP1} utility envelope matching {@code mods/jei/transfer_save.blood}. */
    public static final class UtilityEnvelope {
        public final int seq;
        public final UtilityRequest request;

        public UtilityEnvelope(int seq, UtilityRequest request) {
            this.seq = seq;
            this.request = Objects.requireNonNull(request, "request");
        }

        /** Decodes a 36-byte {@code JUP1} utility envelope. */
        public static UtilityEnvelope decode(byte[] src, int off, int len) {
            checkSlice(src, off, len);
            if (len != UTILITY_PKT_BYTES) {
                throw new IllegalArgumentException(
                    "Invalid JUP1 length: " + len + " (expected " + UTILITY_PKT_BYTES + ")");
            }
            int magic = Xxh64.le32(src, off);
            if (magic != UTILITY_PKT_MAGIC) {
                throw new IllegalArgumentException("Invalid JUP1 magic: 0x" + Integer.toHexString(magic));
            }
            int ver = le16(src, off + 4);
            if (ver != UTILITY_PKT_VERSION) {
                throw new IllegalArgumentException("Unsupported JUP1 version: " + ver);
            }
            int reserved = le16(src, off + 6);
            if (reserved != 0) {
                throw new IllegalArgumentException("Non-zero JUP1 reserved field: " + reserved);
            }
            int seq = Xxh64.le32(src, off + 8);
            UtilityRequest req = UtilityRequest.decodeJut1(src, off + 12, UTILITY_PACKET_BYTES);
            return new UtilityEnvelope(seq, req);
        }
    }

    /** Outcome of executing a {@link UtilityRequest}. */
    public static final class UtilityResult {
        public final int statusCode;
        public final UtilityAction action;
        public final String message;

        public UtilityResult(int statusCode, UtilityAction action, String message) {
            this.statusCode = statusCode;
            this.action = action;
            this.message = message;
        }

        public boolean isOk() {
            return statusCode == UTILITY_STATUS_OK;
        }

        @Override
        public String toString() {
            return "UtilityResult{status=" + statusCode + ", action=" + action + ", message='" + message + "'}";
        }
    }

    /** Host operations used by {@link #executeUtility}. */
    public interface UtilityOps {
        /** Returns {@code true} only if the server player holds operator permission {@code >= level}. */
        boolean hasPermission(int level);

        /** Returns {@code true} only if the server player is currently in Creative mode. */
        boolean isCreative();

        boolean trashCursor();

        boolean giveItem(long itemHash, int count, int metaId);

        /**
         * Grants an item stack to the player's inventory with an explicit {@code JUT2}
         * resource kind discriminator ({@code 0..255}).
         *
         * <p>The default implementation delegates to {@link #giveItem(long, int, int)} only when
         * {@code kind == }{@link #UTILITY_GIVE_KIND_ITEM}; other kinds (including blocks, fluids,
         * and chemicals) return {@code false} unless explicitly overridden.
         */
        default boolean giveItem(int kind, long itemHash, int count, int metaId) {
            if (kind != UTILITY_GIVE_KIND_ITEM) {
                return false;
            }
            return giveItem(itemHash, count, metaId);
        }

        /**
         * Places an item stack directly onto the player's carried cursor stack
         * ({@link CheatGiveTarget#MOUSE_PICKUP}).
         *
         * <p>Returns {@code false} by default so implementations that do not support cursor
         * placement reject the request without mutating player inventory.
         */
        default boolean giveToCursor(long itemHash, int count, int metaId) {
            return false;
        }

        /**
         * Places an item stack directly onto the player's carried cursor stack with an
         * explicit {@code JUT2} resource kind discriminator ({@code 0..255}).
         *
         * <p>The default implementation delegates to {@link #giveToCursor(long, int, int)} only
         * when {@code kind == }{@link #UTILITY_GIVE_KIND_ITEM}; other kinds return {@code false}
         * unless explicitly overridden.
         */
        default boolean giveToCursor(int kind, long itemHash, int count, int metaId) {
            if (kind != UTILITY_GIVE_KIND_ITEM) {
                return false;
            }
            return giveToCursor(itemHash, count, metaId);
        }

        /**
         * Places an item stack directly into hotbar slot {@code hotbarSlot} ({@code 0..8},
         * {@link CheatGiveTarget#HOTBAR_SLOT}).
         *
         * <p>Returns {@code false} by default so implementations that do not support direct
         * hotbar placement reject the request without mutating player inventory.
         */
        default boolean giveToHotbarSlot(int hotbarSlot, long itemHash, int count, int metaId) {
            return false;
        }

        /**
         * Places an item stack directly into hotbar slot {@code hotbarSlot} ({@code 0..8})
         * with an explicit {@code JUT2} resource kind discriminator ({@code 0..255}).
         *
         * <p>The default implementation delegates to
         * {@link #giveToHotbarSlot(int, long, int, int)} only when
         * {@code kind == }{@link #UTILITY_GIVE_KIND_ITEM}; other kinds return {@code false}
         * unless explicitly overridden.
         */
        default boolean giveToHotbarSlot(int kind, int hotbarSlot, long itemHash, int count, int metaId) {
            if (kind != UTILITY_GIVE_KIND_ITEM) {
                return false;
            }
            return giveToHotbarSlot(hotbarSlot, itemHash, count, metaId);
        }

        long getDayTime();

        boolean setDayTime(long worldTimeTicks);

        boolean isRaining();

        boolean setWeather(WeatherKind weather, int durationTicks);

        boolean setGamemode(int gameMode);

        boolean heal();

        boolean feed();
    }

    /**
     * Computes the next monotonic world tick {@code >= currentTick} whose time-of-day
     * modulo {@code 24000} equals {@code targetTimeOfDay} modulo {@code 24000}.
     */
    public static long nextForwardWorldTime(long currentTick, long targetTimeOfDay) {
        long cur = currentTick < 0L ? 0L : currentTick;
        long tgt = targetTimeOfDay % UTILITY_DAY_TICKS;
        if (tgt < 0L) {
            tgt += UTILITY_DAY_TICKS;
        }
        long tod = cur % UTILITY_DAY_TICKS;
        long delta = tgt >= tod ? (tgt - tod) : (UTILITY_DAY_TICKS - tod + tgt);
        return cur + delta;
    }

    /**
     * Returns {@code true} iff a player with {@code (isOp, isCreative)} is authorized to
     * run {@code action}. Survival/Adventure/Spectator non-OP players are always denied.
     */
    public static boolean isUtilityAuthorized(UtilityAction action, boolean isOp, boolean isCreative) {
        if (action == null) {
            return false;
        }
        if (isOp) {
            return true;
        }
        return isCreative && action.allowedInCreative();
    }

    /** Executes an OP/Creative-gated utility action (with server cheat mode enabled). */
    public static UtilityResult executeUtility(UtilityOps ops, UtilityRequest req) {
        return executeUtility(ops, req, true);
    }

    /**
     * Validates parameters and enforces fail-closed authorization before dispatching {@code req}.
     *
     * <p>When {@code cheatEnabled} is {@code false}, every utility action is denied with
     * {@link #UTILITY_STATUS_FORBIDDEN}. Otherwise, {@link UtilityAction#TRASH_CURSOR} and
     * {@link UtilityAction#GIVE_ITEM} require {@code hasPermission(2) || isCreative()}, and
     * all other actions require {@code hasPermission(2)}.
     */
    public static UtilityResult executeUtility(UtilityOps ops, UtilityRequest req, boolean cheatEnabled) {
        if (ops == null || req == null || req.action == null) {
            return new UtilityResult(UTILITY_STATUS_BAD_REQUEST, null, "Missing utility ops or request");
        }
        UtilityAction action = req.action;
        String paramErr = validateUtilityParams(req);
        if (paramErr != null) {
            return new UtilityResult(UTILITY_STATUS_BAD_REQUEST, action, paramErr);
        }
        if (!cheatEnabled) {
            return new UtilityResult(UTILITY_STATUS_FORBIDDEN, action, "Cheat utility mode is disabled");
        }
        boolean isOp = ops.hasPermission(REQUIRED_OP_LEVEL);
        boolean isCreative = ops.isCreative();
        if (!isUtilityAuthorized(action, isOp, isCreative)) {
            return new UtilityResult(
                UTILITY_STATUS_FORBIDDEN, action,
                action.allowedInCreative()
                    ? "Requires OP level " + REQUIRED_OP_LEVEL + " or Creative mode"
                    : "Requires OP level " + REQUIRED_OP_LEVEL);
        }

        boolean ok;
        switch (action) {
            case TRASH_CURSOR:
                ok = ops.trashCursor();
                break;
            case GIVE_ITEM:
                return executeGiveItem(ops, req);
            case SET_TIME:
                long nextTick = nextForwardWorldTime(ops.getDayTime(), req.timeOfDay);
                ok = ops.setDayTime(nextTick);
                break;
            case SET_WEATHER:
                int dur = req.weatherDurationTicks > 0 ? req.weatherDurationTicks : DEFAULT_WEATHER_DURATION_TICKS;
                ok = ops.setWeather(req.weather, dur);
                break;
            case SET_GAMEMODE:
                ok = ops.setGamemode(req.gameMode);
                break;
            case HEAL:
                ok = ops.heal();
                break;
            case FEED:
                ok = ops.feed();
                break;
            case TOGGLE_RAIN:
                WeatherKind target = ops.isRaining() ? WeatherKind.CLEAR : WeatherKind.RAIN;
                ok = ops.setWeather(target, DEFAULT_WEATHER_DURATION_TICKS);
                break;
            default:
                return new UtilityResult(UTILITY_STATUS_BAD_REQUEST, action, "Unknown utility action");
        }
        return ok
            ? new UtilityResult(UTILITY_STATUS_OK, action, "OK")
            : new UtilityResult(UTILITY_STATUS_UNAVAILABLE, action, "Host utility operation unavailable or failed");
    }

    private static UtilityResult executeGiveItem(UtilityOps ops, UtilityRequest req) {
        CheatGiveTarget target = req.giveTarget;
        if (target == CheatGiveTarget.INVENTORY) {
            boolean ok = ops.giveItem(req.giveKind, req.itemHash, req.count, req.metaId);
            return ok
                ? new UtilityResult(UTILITY_STATUS_OK, UtilityAction.GIVE_ITEM, "OK")
                : new UtilityResult(UTILITY_STATUS_UNAVAILABLE, UtilityAction.GIVE_ITEM,
                    "Host utility operation unavailable or failed");
        }
        if (target == CheatGiveTarget.MOUSE_PICKUP) {
            boolean ok = ops.giveToCursor(req.giveKind, req.itemHash, req.count, req.metaId);
            return ok
                ? new UtilityResult(UTILITY_STATUS_OK, UtilityAction.GIVE_ITEM, "OK")
                : new UtilityResult(UTILITY_STATUS_UNAVAILABLE, UtilityAction.GIVE_ITEM,
                    "Unsupported or unavailable give target: cursor");
        }
        if (target == CheatGiveTarget.HOTBAR_SLOT) {
            if (req.giveHotbarSlot < 0 || req.giveHotbarSlot >= UTILITY_HOTBAR_SLOTS) {
                return new UtilityResult(UTILITY_STATUS_BAD_REQUEST, UtilityAction.GIVE_ITEM,
                    "GiveItem hotbarSlot must be in [0.." + (UTILITY_HOTBAR_SLOTS - 1) + "]");
            }
            boolean ok = ops.giveToHotbarSlot(
                req.giveKind, req.giveHotbarSlot, req.itemHash, req.count, req.metaId);
            return ok
                ? new UtilityResult(UTILITY_STATUS_OK, UtilityAction.GIVE_ITEM, "OK")
                : new UtilityResult(UTILITY_STATUS_UNAVAILABLE, UtilityAction.GIVE_ITEM,
                    "Unsupported or unavailable give target: hotbar slot " + req.giveHotbarSlot);
        }
        return new UtilityResult(UTILITY_STATUS_BAD_REQUEST, UtilityAction.GIVE_ITEM,
            "Unsupported give target: " + target);
    }

    /**
     * Returns {@code true} when a full-width signed 64-bit give count falls inside
     * {@code [1..MAX_GIVE_COUNT]} ({@code 1..2304}), checked before narrowing to {@code int}.
     */
    public static boolean isValidGiveCount(long rawCount) {
        return rawCount >= 1L && rawCount <= MAX_GIVE_COUNT;
    }

    /**
     * Returns {@code true} when a {@code JUT2} resource kind discriminator fits in the
     * unsigned wire byte range {@code [0..UTILITY_GIVE_KIND_MAX]} ({@code 0..255}).
     */
    public static boolean isValidGiveKind(int kind) {
        return (kind & ~UTILITY_GIVE_KIND_MAX) == 0;
    }

    private static String validateUtilityParams(UtilityRequest req) {
        switch (req.action) {
            case GIVE_ITEM:
                if (req.itemHash == 0L) {
                    return "GiveItem requires non-zero itemHash";
                }
                if (!isValidGiveCount(req.count)) {
                    return "GiveItem count must be in [1.." + MAX_GIVE_COUNT + "]";
                }
                if (!isValidGiveKind(req.giveKind)) {
                    return "GiveItem kind must be in [0.." + UTILITY_GIVE_KIND_MAX + "]";
                }
                if (req.giveTarget == null) {
                    return "GiveItem requires a valid CheatGiveTarget";
                }
                if (req.giveTarget == CheatGiveTarget.HOTBAR_SLOT) {
                    if (req.giveHotbarSlot < 0 || req.giveHotbarSlot >= UTILITY_HOTBAR_SLOTS) {
                        return "GiveItem hotbarSlot must be in [0.." + (UTILITY_HOTBAR_SLOTS - 1) + "]";
                    }
                } else if (req.giveHotbarSlot != UTILITY_NO_HOTBAR_SLOT) {
                    return "GiveItem hotbarSlot must be " + UTILITY_NO_HOTBAR_SLOT
                        + " for target " + req.giveTarget;
                }
                return null;
            case SET_TIME:
                if (req.timeOfDay < 0L) {
                    return "SetTime requires non-negative timeOfDay";
                }
                return null;
            case SET_WEATHER:
                if (req.weather == null) {
                    return "SetWeather requires non-null WeatherKind";
                }
                if (req.weatherDurationTicks < 0) {
                    return "SetWeather requires non-negative durationTicks";
                }
                return null;
            case SET_GAMEMODE:
                if (req.gameMode < PlayerInvSync.GAME_MODE_SURVIVAL
                    || req.gameMode > PlayerInvSync.GAME_MODE_SPECTATOR) {
                    return "SetGamemode requires mode in [0..3]";
                }
                return null;
            default:
                return null;
        }
    }

    // -----------------------------------------------------------------------
    // 6. Reflective MethodHandle host adapters (1.7.10, 1.21.1, 26.1.2)
    // -----------------------------------------------------------------------

    /** Maps live Minecraft {@code ItemStack} objects to/from Marrow's {@code (itemHash, metaId)} identity. */
    public interface ItemIdentityResolver {
        /** Returns the canonical 64-bit {@code itemHash} for a non-empty host {@code ItemStack}, or {@code 0L}. */
        long itemHash(Object hostStack);

        /** Returns the 32-bit metadata/component identity for a non-empty host {@code ItemStack}. */
        int metaId(Object hostStack);

        /**
         * Optional factory constructing a host {@code ItemStack} for {@link UtilityAction#GIVE_ITEM}.
         * Returns {@code null} when unsupported or unknown.
         */
        default Object createStack(long itemHash, int count, int metaId) {
            return null;
        }
    }

    /** Cached {@link MethodHandle} bundle for {@link ReflectiveMenuOps} and {@link ReflectiveUtilityOps}. */
    public static final class ReflectiveHandles {
        public final boolean legacy17;
        final Object emptyStack;

        final MethodHandle menuSlotsGetter;
        final MethodHandle menuBroadcastChanges;
        final MethodHandle menuGetCarried;
        final MethodHandle menuSetCarried;

        final MethodHandle slotGetItem;
        final MethodHandle slotSetItem;
        final MethodHandle slotSetChanged;
        final MethodHandle slotGetMaxStackSize;
        final MethodHandle slotGetMaxStackSizeForStack;
        final MethodHandle slotMayPlace;
        final MethodHandle slotMayPickup;

        final MethodHandle stackIsEmpty;
        final MethodHandle stackGetItem;
        final MethodHandle stackGetCount;
        final MethodHandle stackSetCount;
        final MethodHandle stackGetMaxStackSize;
        final MethodHandle stackCopy;
        final MethodHandle stackSameItemSameComponents;
        final MethodHandle stackIsItemEqual17;
        final MethodHandle stackAreTagsEqual17;
        final MethodHandle stackGetDamage17;
        final MethodHandle stackGetTag17;
        final MethodHandle stackGetComponentsPatch;
        final MethodHandle itemGetDefaultMaxStack;

        final MethodHandle playerHasPermissions;
        final MethodHandle playerCreateCommandSource;
        final MethodHandle cmdSourceHasPermission;
        final MethodHandle playerPermissions;
        final MethodHandle cmdSourcePermissions;
        final MethodHandle permissionSetHas;
        final Object permCommandsModerator;
        final Object permCommandsGamemaster;
        final Object permCommandsAdmin;
        final Object permCommandsOwner;
        final MethodHandle playerCanUseCmd17;
        final MethodHandle playerIsCreative;
        final MethodHandle playerCapabilitiesGetter;
        final MethodHandle abilitiesInstabuildGetter;
        final MethodHandle playerGetInventory;
        final MethodHandle invAddStack;
        final MethodHandle invGetItem;
        final MethodHandle invSetItem;
        final MethodHandle invSetChanged;
        final MethodHandle invGetItemStack17;
        final MethodHandle invSetItemStack17;
        final MethodHandle playerUpdateHeldItem17;
        final MethodHandle playerLevel;
        final MethodHandle levelGetDayTime;
        final MethodHandle levelSetDayTime;
        final MethodHandle levelIsRaining;
        final MethodHandle levelSetWeather;
        final MethodHandle worldGetWorldInfo17;
        final MethodHandle worldInfoIsRaining17;
        final MethodHandle worldInfoSetRaining17;
        final MethodHandle worldInfoSetThundering17;
        final MethodHandle worldInfoSetRainTime17;
        final MethodHandle worldInfoSetThunderTime17;
        final MethodHandle gameTypeById;
        final MethodHandle gameTypeGetId;
        final MethodHandle playerSetGameMode;
        final MethodHandle iiwmGetter17;
        final MethodHandle iiwmGetGameType17;
        final MethodHandle livingGetMaxHealth;
        final MethodHandle livingSetHealth;
        final MethodHandle playerGetFoodData;
        final MethodHandle foodSetFoodLevel;
        final MethodHandle foodSetSaturation;
        final MethodHandle foodAddStats17;

        private ReflectiveHandles(
            SymbolTable symbols,
            ClassLoader loader,
            MethodHandles.Lookup lookup,
            HostDiagRing diag
        ) {
            this.legacy17 = symbols.mcCode() > 0 && symbols.mcCode() < 11300;
            if (legacy17) {
                this.emptyStack = null;
                this.menuSlotsGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_CONTAINER, "inventorySlots", false);
                this.menuBroadcastChanges = optMethod(symbols, loader, lookup, diag,
                    MCP17_CONTAINER, "detectAndSendChanges", "()V", false);
                this.menuGetCarried = null;
                this.menuSetCarried = null;

                this.slotGetItem = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "getStack", "()L" + MCP17_ITEM_STACK + ";", false);
                this.slotSetItem = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "putStack", "(L" + MCP17_ITEM_STACK + ";)V", false);
                this.slotSetChanged = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "onSlotChanged", "()V", false);
                this.slotGetMaxStackSize = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "getSlotStackLimit", "()I", false);
                this.slotGetMaxStackSizeForStack = null;
                this.slotMayPlace = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "isItemValid", "(L" + MCP17_ITEM_STACK + ";)Z", false);
                this.slotMayPickup = optMethod(symbols, loader, lookup, diag,
                    MCP17_SLOT, "canTakeStack", "(L" + MCP17_ENTITY_PLAYER + ";)Z", false);

                this.stackIsEmpty = null;
                this.stackGetItem = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "getItem", "()L" + MCP17_ITEM + ";", false);
                this.stackGetCount = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "stackSize", false);
                this.stackSetCount = optFieldSetter(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "stackSize", false);
                this.stackGetMaxStackSize = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "getMaxStackSize", "()I", false);
                this.stackCopy = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "copy", "()L" + MCP17_ITEM_STACK + ";", false);
                this.stackSameItemSameComponents = null;
                this.stackIsItemEqual17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "isItemEqual", "(L" + MCP17_ITEM_STACK + ";)Z", false);
                this.stackAreTagsEqual17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "areItemStackTagsEqual",
                    "(L" + MCP17_ITEM_STACK + ";L" + MCP17_ITEM_STACK + ";)Z", true);
                MethodHandle dmg = optMethod(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "getItemDamage", "()I", false);
                this.stackGetDamage17 = dmg != null ? dmg
                    : optFieldGetter(symbols, loader, lookup, diag, MCP17_ITEM_STACK, "itemDamage", false);
                this.stackGetTag17 = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_ITEM_STACK, "stackTagCompound", false);
                this.stackGetComponentsPatch = null;
                this.itemGetDefaultMaxStack = null;

                this.playerHasPermissions = null;
                this.playerCreateCommandSource = null;
                this.cmdSourceHasPermission = null;
                this.playerPermissions = null;
                this.cmdSourcePermissions = null;
                this.permissionSetHas = null;
                this.permCommandsModerator = null;
                this.permCommandsGamemaster = null;
                this.permCommandsAdmin = null;
                this.permCommandsOwner = null;
                this.playerCanUseCmd17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER_MP, "canCommandSenderUseCommand", "(ILjava/lang/String;)Z", false);
                this.playerIsCreative = null;
                this.playerCapabilitiesGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER, "capabilities", false);
                this.abilitiesInstabuildGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_CAPABILITIES, "isCreativeMode", false);
                this.playerGetInventory = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER, "inventory", false);
                this.invAddStack = optMethod(symbols, loader, lookup, diag,
                    MCP17_INVENTORY_PLAYER, "addItemStackToInventory", "(L" + MCP17_ITEM_STACK + ";)Z", false);
                this.invGetItem = optMethod(symbols, loader, lookup, diag,
                    MCP17_IINVENTORY, "getStackInSlot", "(I)L" + MCP17_ITEM_STACK + ";", false);
                this.invSetItem = optMethod(symbols, loader, lookup, diag,
                    MCP17_IINVENTORY, "setInventorySlotContents", "(IL" + MCP17_ITEM_STACK + ";)V", false);
                this.invSetChanged = optMethod(symbols, loader, lookup, diag,
                    MCP17_IINVENTORY, "markDirty", "()V", false);
                MethodHandle getCursor17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_INVENTORY_PLAYER, "getItemStack", "()L" + MCP17_ITEM_STACK + ";", false);
                if (getCursor17 == null) {
                    getCursor17 = optFieldGetter(symbols, loader, lookup, diag,
                        MCP17_INVENTORY_PLAYER, "itemStack", false);
                }
                this.invGetItemStack17 = getCursor17;
                this.invSetItemStack17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_INVENTORY_PLAYER, "setItemStack", "(L" + MCP17_ITEM_STACK + ";)V", false);
                this.playerUpdateHeldItem17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER_MP, "updateHeldItem", "()V", false);
                this.playerLevel = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER_MP, "getServerForPlayer", "()L" + MCP17_WORLD_SERVER + ";", false);
                this.levelGetDayTime = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD, "getWorldTime", "()J", false);
                this.levelSetDayTime = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD, "setWorldTime", "(J)V", false);
                this.levelIsRaining = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD, "isRaining", "()Z", false);
                this.levelSetWeather = null;
                this.worldGetWorldInfo17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD, "getWorldInfo", "()L" + MCP17_WORLD_INFO + ";", false);
                this.worldInfoIsRaining17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD_INFO, "isRaining", "()Z", false);
                this.worldInfoSetRaining17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD_INFO, "setRaining", "(Z)V", false);
                this.worldInfoSetThundering17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD_INFO, "setThundering", "(Z)V", false);
                this.worldInfoSetRainTime17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD_INFO, "setRainTime", "(I)V", false);
                this.worldInfoSetThunderTime17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_WORLD_INFO, "setThunderTime", "(I)V", false);
                this.gameTypeById = optMethod(symbols, loader, lookup, diag,
                    MCP17_GAME_TYPE, "getByID", "(I)L" + MCP17_GAME_TYPE + ";", true);
                this.gameTypeGetId = optMethod(symbols, loader, lookup, diag,
                    MCP17_GAME_TYPE, "getID", "()I", false);
                this.playerSetGameMode = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER_MP, "setGameType", "(L" + MCP17_GAME_TYPE + ";)V", false);
                this.iiwmGetter17 = optFieldGetter(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER_MP, "theItemInWorldManager", false);
                this.iiwmGetGameType17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_IIWM, "getGameType", "()L" + MCP17_GAME_TYPE + ";", false);
                this.livingGetMaxHealth = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_LIVING_BASE, "getMaxHealth", "()F", false);
                this.livingSetHealth = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_LIVING_BASE, "setHealth", "(F)V", false);
                this.playerGetFoodData = optMethod(symbols, loader, lookup, diag,
                    MCP17_ENTITY_PLAYER, "getFoodStats", "()L" + MCP17_FOOD_STATS + ";", false);
                this.foodSetFoodLevel = optMethod(symbols, loader, lookup, diag,
                    MCP17_FOOD_STATS, "setFoodLevel", "(I)V", false);
                this.foodSetSaturation = optMethod(symbols, loader, lookup, diag,
                    MCP17_FOOD_STATS, "setFoodSaturationLevel", "(F)V", false);
                this.foodAddStats17 = optMethod(symbols, loader, lookup, diag,
                    MCP17_FOOD_STATS, "addStats", "(IF)V", false);
            } else {
                MethodHandle emptyGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "EMPTY", true);
                this.emptyStack = readStaticValue(emptyGetter, diag, "VXFER_EMPTY_STACK");
                this.menuSlotsGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MOJ_ABSTRACT_MENU, "slots", false);
                this.menuBroadcastChanges = optMethod(symbols, loader, lookup, diag,
                    MOJ_ABSTRACT_MENU, "broadcastChanges", "()V", false);
                this.menuGetCarried = optMethod(symbols, loader, lookup, diag,
                    MOJ_ABSTRACT_MENU, "getCarried", "()L" + MOJ_ITEM_STACK + ";", false);
                this.menuSetCarried = optMethod(symbols, loader, lookup, diag,
                    MOJ_ABSTRACT_MENU, "setCarried", "(L" + MOJ_ITEM_STACK + ";)V", false);

                this.slotGetItem = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "getItem", "()L" + MOJ_ITEM_STACK + ";", false);
                MethodHandle setM = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "set", "(L" + MOJ_ITEM_STACK + ";)V", false);
                this.slotSetItem = setM != null ? setM
                    : optMethod(symbols, loader, lookup, diag,
                        MOJ_SLOT, "setByPlayer", "(L" + MOJ_ITEM_STACK + ";)V", false);
                this.slotSetChanged = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "setChanged", "()V", false);
                this.slotGetMaxStackSize = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "getMaxStackSize", "()I", false);
                this.slotGetMaxStackSizeForStack = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "getMaxStackSize", "(L" + MOJ_ITEM_STACK + ";)I", false);
                this.slotMayPlace = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "mayPlace", "(L" + MOJ_ITEM_STACK + ";)Z", false);
                this.slotMayPickup = optMethod(symbols, loader, lookup, diag,
                    MOJ_SLOT, "mayPickup", "(L" + MOJ_PLAYER + ";)Z", false);

                this.stackIsEmpty = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "isEmpty", "()Z", false);
                this.stackGetItem = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "getItem", "()L" + MOJ_ITEM + ";", false);
                this.stackGetCount = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "getCount", "()I", false);
                this.stackSetCount = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "setCount", "(I)V", false);
                MethodHandle maxS = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "getMaxStackSize", "()I", false);
                if (maxS == null) {
                    maxS = optMethod(symbols, loader, lookup, diag,
                        MOJ_ITEM_INSTANCE, "getMaxStackSize", "()I", false);
                }
                this.stackGetMaxStackSize = maxS;
                this.stackCopy = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "copy", "()L" + MOJ_ITEM_STACK + ";", false);
                this.stackSameItemSameComponents = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "isSameItemSameComponents",
                    "(L" + MOJ_ITEM_STACK + ";L" + MOJ_ITEM_STACK + ";)Z", true);
                this.stackIsItemEqual17 = null;
                this.stackAreTagsEqual17 = null;
                this.stackGetDamage17 = null;
                this.stackGetTag17 = null;
                this.stackGetComponentsPatch = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM_STACK, "getComponentsPatch", "()L" + MOJ_DATA_COMPONENT_PATCH + ";", false);
                this.itemGetDefaultMaxStack = optMethod(symbols, loader, lookup, diag,
                    MOJ_ITEM, "getDefaultMaxStackSize", "()I", false);

                MethodHandle hp = optMethod(symbols, loader, lookup, diag,
                    MOJ_ENTITY, "hasPermissions", "(I)Z", false);
                if (hp == null) {
                    hp = optMethod(symbols, loader, lookup, diag,
                        MOJ_SERVER_PLAYER, "hasPermissions", "(I)Z", false);
                }
                if (hp == null) {
                    hp = optMethod(symbols, loader, lookup, diag,
                        MOJ_ENTITY, "hasPermission", "(I)Z", false);
                }
                this.playerHasPermissions = hp;
                this.playerCreateCommandSource = optMethod(symbols, loader, lookup, diag,
                    MOJ_SERVER_PLAYER, "createCommandSourceStack", "()L" + MOJ_CMD_SOURCE + ";", false);
                this.cmdSourceHasPermission = optMethod(symbols, loader, lookup, diag,
                    MOJ_CMD_SOURCE, "hasPermission", "(I)Z", false);
                boolean hasIntPerm = this.playerHasPermissions != null
                    || (this.playerCreateCommandSource != null && this.cmdSourceHasPermission != null);
                if (!hasIntPerm) {
                    String permSetRet = "()L" + MOJ_PERMISSION_SET + ";";
                    MethodHandle pPerms = optMethod(symbols, loader, lookup, diag,
                        MOJ_PLAYER, "permissions", permSetRet, false);
                    if (pPerms == null) {
                        pPerms = optMethod(symbols, loader, lookup, diag,
                            MOJ_SERVER_PLAYER, "permissions", permSetRet, false);
                    }
                    this.playerPermissions = pPerms;
                    this.cmdSourcePermissions = optMethod(symbols, loader, lookup, diag,
                        MOJ_CMD_SOURCE, "permissions", permSetRet, false);
                    this.permissionSetHas = (pPerms != null
                        || (this.playerCreateCommandSource != null && this.cmdSourcePermissions != null))
                        ? optMethod(symbols, loader, lookup, diag,
                            MOJ_PERMISSION_SET, "hasPermission", "(L" + MOJ_PERMISSION + ";)Z", false)
                        : null;
                    if (this.permissionSetHas != null) {
                        this.permCommandsModerator = readStaticValue(
                            optFieldGetter(symbols, loader, lookup, diag, MOJ_PERMISSIONS, "COMMANDS_MODERATOR", true),
                            diag, "VXFER_PERM_MOD");
                        this.permCommandsGamemaster = readStaticValue(
                            optFieldGetter(symbols, loader, lookup, diag, MOJ_PERMISSIONS, "COMMANDS_GAMEMASTER", true),
                            diag, "VXFER_PERM_GM");
                        this.permCommandsAdmin = readStaticValue(
                            optFieldGetter(symbols, loader, lookup, diag, MOJ_PERMISSIONS, "COMMANDS_ADMIN", true),
                            diag, "VXFER_PERM_ADMIN");
                        this.permCommandsOwner = readStaticValue(
                            optFieldGetter(symbols, loader, lookup, diag, MOJ_PERMISSIONS, "COMMANDS_OWNER", true),
                            diag, "VXFER_PERM_OWNER");
                    } else {
                        this.permCommandsModerator = null;
                        this.permCommandsGamemaster = null;
                        this.permCommandsAdmin = null;
                        this.permCommandsOwner = null;
                    }
                } else {
                    this.playerPermissions = null;
                    this.cmdSourcePermissions = null;
                    this.permissionSetHas = null;
                    this.permCommandsModerator = null;
                    this.permCommandsGamemaster = null;
                    this.permCommandsAdmin = null;
                    this.permCommandsOwner = null;
                }
                this.playerCanUseCmd17 = null;
                this.playerIsCreative = optMethod(symbols, loader, lookup, diag,
                    MOJ_PLAYER, "isCreative", "()Z", false);
                this.playerCapabilitiesGetter = optMethod(symbols, loader, lookup, diag,
                    MOJ_PLAYER, "getAbilities", "()L" + MOJ_ABILITIES + ";", false);
                this.abilitiesInstabuildGetter = optFieldGetter(symbols, loader, lookup, diag,
                    MOJ_ABILITIES, "instabuild", false);
                this.playerGetInventory = optMethod(symbols, loader, lookup, diag,
                    MOJ_PLAYER, "getInventory", "()L" + MOJ_INVENTORY + ";", false);
                this.invAddStack = optMethod(symbols, loader, lookup, diag,
                    MOJ_INVENTORY, "add", "(L" + MOJ_ITEM_STACK + ";)Z", false);
                MethodHandle getItem = optMethod(symbols, loader, lookup, diag,
                    MOJ_INVENTORY, "getItem", "(I)L" + MOJ_ITEM_STACK + ";", false);
                if (getItem == null) {
                    getItem = optMethod(symbols, loader, lookup, diag,
                        MOJ_CONTAINER, "getItem", "(I)L" + MOJ_ITEM_STACK + ";", false);
                }
                this.invGetItem = getItem;
                this.invSetItem = optMethod(symbols, loader, lookup, diag,
                    MOJ_INVENTORY, "setItem", "(IL" + MOJ_ITEM_STACK + ";)V", false);
                this.invSetChanged = optMethod(symbols, loader, lookup, diag,
                    MOJ_CONTAINER, "setChanged", "()V", false);
                this.invGetItemStack17 = null;
                this.invSetItemStack17 = null;
                this.playerUpdateHeldItem17 = null;
                MethodHandle lvl = optMethod(symbols, loader, lookup, diag,
                    MOJ_SERVER_PLAYER, "serverLevel", "()L" + MOJ_SERVER_LEVEL + ";", false);
                if (lvl == null) {
                    lvl = optMethod(symbols, loader, lookup, diag,
                        MOJ_ENTITY, "level", "()L" + MOJ_LEVEL + ";", false);
                }
                this.playerLevel = lvl;
                this.levelGetDayTime = optMethod(symbols, loader, lookup, diag,
                    MOJ_LEVEL, "getDayTime", "()J", false);
                this.levelSetDayTime = optMethod(symbols, loader, lookup, diag,
                    MOJ_SERVER_LEVEL, "setDayTime", "(J)V", false);
                this.levelIsRaining = optMethod(symbols, loader, lookup, diag,
                    MOJ_LEVEL, "isRaining", "()Z", false);
                this.levelSetWeather = optMethod(symbols, loader, lookup, diag,
                    MOJ_SERVER_LEVEL, "setWeatherParameters", "(IIZZ)V", false);
                this.worldGetWorldInfo17 = null;
                this.worldInfoIsRaining17 = null;
                this.worldInfoSetRaining17 = null;
                this.worldInfoSetThundering17 = null;
                this.worldInfoSetRainTime17 = null;
                this.worldInfoSetThunderTime17 = null;
                this.gameTypeById = optMethod(symbols, loader, lookup, diag,
                    MOJ_GAME_TYPE, "byId", "(I)L" + MOJ_GAME_TYPE + ";", true);
                this.gameTypeGetId = optMethod(symbols, loader, lookup, diag,
                    MOJ_GAME_TYPE, "getId", "()I", false);
                this.playerSetGameMode = optMethod(symbols, loader, lookup, diag,
                    MOJ_SERVER_PLAYER, "setGameMode", "(L" + MOJ_GAME_TYPE + ";)Z", false);
                this.iiwmGetter17 = null;
                this.iiwmGetGameType17 = null;
                this.livingGetMaxHealth = optMethod(symbols, loader, lookup, diag,
                    MOJ_LIVING_ENTITY, "getMaxHealth", "()F", false);
                this.livingSetHealth = optMethod(symbols, loader, lookup, diag,
                    MOJ_LIVING_ENTITY, "setHealth", "(F)V", false);
                this.playerGetFoodData = optMethod(symbols, loader, lookup, diag,
                    MOJ_PLAYER, "getFoodData", "()L" + MOJ_FOOD_DATA + ";", false);
                this.foodSetFoodLevel = optMethod(symbols, loader, lookup, diag,
                    MOJ_FOOD_DATA, "setFoodLevel", "(I)V", false);
                this.foodSetSaturation = optMethod(symbols, loader, lookup, diag,
                    MOJ_FOOD_DATA, "setSaturation", "(F)V", false);
                this.foodAddStats17 = null;
            }
        }

        /** Binds all handles resolvable through {@code symbols} and {@code loader}. */
        public static ReflectiveHandles bind(
            SymbolTable symbols,
            ClassLoader loader,
            MethodHandles.Lookup lookup,
            HostDiagRing diag
        ) {
            Objects.requireNonNull(symbols, "symbols");
            Objects.requireNonNull(loader, "loader");
            MethodHandles.Lookup lkp = lookup != null ? lookup : MethodHandles.publicLookup();
            return new ReflectiveHandles(symbols, loader, lkp, diag);
        }

        /** Returns {@code true} when all required handles for {@link ReflectiveMenuOps} are bound. */
        public boolean isMenuReady() {
            return menuSlotsGetter != null
                && menuBroadcastChanges != null
                && slotGetItem != null
                && slotSetItem != null
                && stackGetCount != null
                && stackSetCount != null
                && stackCopy != null
                && (legacy17 || emptyStack != null);
        }

        int readStackMax(Object stack, HostDiagRing diag) {
            if (stack == null) {
                return DEFAULT_MAX_STACK;
            }
            if (stackGetMaxStackSize != null) {
                try {
                    int m = (Integer) stackGetMaxStackSize.invoke(stack);
                    if (m > 0) {
                        return m;
                    }
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_STACK_MAX", "getMaxStackSize failed: " + t);
                }
            }
            if (stackGetItem != null && itemGetDefaultMaxStack != null) {
                try {
                    Object item = stackGetItem.invoke(stack);
                    if (item != null) {
                        int m = (Integer) itemGetDefaultMaxStack.invoke(item);
                        if (m > 0) {
                            return m;
                        }
                    }
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_ITEM_MAX", "getDefaultMaxStackSize failed: " + t);
                }
            }
            return DEFAULT_MAX_STACK;
        }

        int readStrictStackMax(Object stack, HostDiagRing diag) {
            if (stack == null || stackGetMaxStackSize == null) {
                return -1;
            }
            try {
                int m = (Integer) stackGetMaxStackSize.invoke(stack);
                if (m > 0) {
                    return m;
                }
                warn(diag, "VXFER_STACK_MAX", "getMaxStackSize returned non-positive limit: " + m);
                return -1;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_STACK_MAX", "getMaxStackSize failed: " + t);
                return -1;
            }
        }

        Object permissionForLevel(int level) {
            switch (level) {
                case 1:
                    return permCommandsModerator;
                case 2:
                    return permCommandsGamemaster;
                case 3:
                    return permCommandsAdmin;
                case 4:
                    return permCommandsOwner;
                default:
                    return null;
            }
        }
    }

    /** Reflective {@link MenuOps} wrapping a live vanilla server {@code AbstractContainerMenu} / {@code Container}. */
    public static final class ReflectiveMenuOps implements MenuOps {
        private final ReflectiveHandles handles;
        private final Object menu;
        private final Object player;
        private final ItemIdentityResolver resolver;
        private final HostDiagRing diag;
        private int revision;

        public ReflectiveMenuOps(
            ReflectiveHandles handles,
            Object menu,
            Object player,
            ItemIdentityResolver resolver,
            int initialRevision,
            HostDiagRing diag
        ) {
            this.handles = Objects.requireNonNull(handles, "handles");
            this.menu = Objects.requireNonNull(menu, "menu");
            this.player = player;
            this.resolver = Objects.requireNonNull(resolver, "resolver");
            this.revision = initialRevision;
            this.diag = diag;
            if (!handles.isMenuReady()) {
                throw new IllegalStateException("ReflectiveHandles missing required menu/slot/stack bindings");
            }
        }

        private List<?> slotsList() {
            try {
                Object raw = handles.menuSlotsGetter.invoke(menu);
                return (raw instanceof List<?>) ? (List<?>) raw : null;
            } catch (Throwable t) {
                rethrowIfError(t);
                error(diag, "VXFER_SLOTS_READ", "Reading menu slots failed: " + t);
                throw new IllegalStateException("Failed reading menu slots", t);
            }
        }

        @Override
        public int slotCount() {
            List<?> list = slotsList();
            return list == null ? 0 : list.size();
        }

        @Override
        public int currentRevision() {
            return revision;
        }

        /** Updates the tracked revision counter when synchronized externally. */
        public void setRevision(int revision) {
            this.revision = revision;
        }

        @Override
        public SlotSnapshot readSlot(int slotIndex) {
            List<?> list = slotsList();
            if (list == null || slotIndex < 0 || slotIndex >= list.size()) {
                return SlotSnapshot.EMPTY;
            }
            Object slot = list.get(slotIndex);
            if (slot == null) {
                return SlotSnapshot.EMPTY;
            }
            try {
                Object stack = handles.slotGetItem.invoke(slot);
                if (stack == null) {
                    return SlotSnapshot.EMPTY;
                }
                if (handles.stackIsEmpty != null && (Boolean) handles.stackIsEmpty.invoke(stack)) {
                    return SlotSnapshot.EMPTY;
                }
                int count = (Integer) handles.stackGetCount.invoke(stack);
                if (count <= 0) {
                    return SlotSnapshot.EMPTY;
                }
                long hash = resolver.itemHash(stack);
                int meta;
                if (hash == 0L) {
                    warn(diag, "VXFER_UNKNOWN_ITEM", "Unmapped ItemStack in slot " + slotIndex + ": " + stack);
                    // Preserve as an opaque non-matching sentinel so it is never overwritten or voided.
                    hash = UNKNOWN_ITEM_HASH;
                    meta = System.identityHashCode(stack);
                } else {
                    meta = resolver.metaId(stack);
                }
                int max = handles.readStackMax(stack, diag);
                return new SlotSnapshot(hash, count, max, meta, stack);
            } catch (Throwable t) {
                rethrowIfError(t);
                error(diag, "VXFER_SLOT_GET", "Failed reading slot " + slotIndex + ": " + t);
                throw new IllegalStateException("Failed reading slot " + slotIndex, t);
            }
        }

        @Override
        public int slotMaxStackSize(int slotIndex) {
            List<?> list = slotsList();
            if (list == null || slotIndex < 0 || slotIndex >= list.size()) {
                return DEFAULT_MAX_STACK;
            }
            Object slot = list.get(slotIndex);
            if (slot == null || handles.slotGetMaxStackSize == null) {
                return DEFAULT_MAX_STACK;
            }
            try {
                int cap = (Integer) handles.slotGetMaxStackSize.invoke(slot);
                return cap > 0 ? cap : DEFAULT_MAX_STACK;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_SLOT_CAP", "Failed reading max stack size for slot " + slotIndex + ": " + t);
                return DEFAULT_MAX_STACK;
            }
        }

        @Override
        public boolean mayPlace(int slotIndex, SlotSnapshot stack) {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            List<?> list = slotsList();
            if (list == null || slotIndex < 0 || slotIndex >= list.size()) {
                return false;
            }
            Object slot = list.get(slotIndex);
            if (slot == null) {
                return false;
            }
            if (handles.slotMayPlace == null || stack.hostToken == null) {
                return true;
            }
            try {
                return (Boolean) handles.slotMayPlace.invoke(slot, stack.hostToken);
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_MAY_PLACE", "mayPlace threw for slot " + slotIndex + ": " + t);
                return false;
            }
        }

        @Override
        public boolean mayPickup(int slotIndex) {
            List<?> list = slotsList();
            if (list == null || slotIndex < 0 || slotIndex >= list.size()) {
                return false;
            }
            Object slot = list.get(slotIndex);
            if (slot == null) {
                return false;
            }
            if (handles.slotMayPickup == null || player == null) {
                return true;
            }
            try {
                return (Boolean) handles.slotMayPickup.invoke(slot, player);
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_MAY_PICKUP", "mayPickup threw for slot " + slotIndex + ": " + t);
                return false;
            }
        }

        @Override
        public boolean canStackTogether(SlotSnapshot a, SlotSnapshot b) {
            if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
                return false;
            }
            if (a.itemHash != b.itemHash || a.metaId != b.metaId) {
                return false;
            }
            if (a.hostToken == null || b.hostToken == null) {
                return true;
            }
            if (handles.stackSameItemSameComponents != null) {
                try {
                    return (Boolean) handles.stackSameItemSameComponents.invoke(a.hostToken, b.hostToken);
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_SAME_STACK", "isSameItemSameComponents failed: " + t);
                    return false;
                }
            }
            if (handles.legacy17 && handles.stackIsItemEqual17 != null) {
                try {
                    boolean eq = (Boolean) handles.stackIsItemEqual17.invoke(a.hostToken, b.hostToken);
                    if (!eq) {
                        return false;
                    }
                    if (handles.stackAreTagsEqual17 != null) {
                        return (Boolean) handles.stackAreTagsEqual17.invoke(a.hostToken, b.hostToken);
                    }
                    return true;
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_SAME_STACK_17", "1.7.10 stack equality failed: " + t);
                    return false;
                }
            }
            if (handles.stackGetComponentsPatch != null) {
                try {
                    Object pa = handles.stackGetComponentsPatch.invoke(a.hostToken);
                    Object pb = handles.stackGetComponentsPatch.invoke(b.hostToken);
                    return Objects.equals(pa, pb);
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_PATCH_EQ", "Component patch comparison failed: " + t);
                    return false;
                }
            }
            return true;
        }

        @Override
        public void writeSlot(int slotIndex, SlotSnapshot template, int count) {
            List<?> list = slotsList();
            if (list == null || slotIndex < 0 || slotIndex >= list.size()) {
                throw new IndexOutOfBoundsException("Slot index out of range: " + slotIndex);
            }
            Object slot = list.get(slotIndex);
            if (slot == null) {
                throw new IllegalStateException("Null Slot instance at index " + slotIndex);
            }
            try {
                Object toWrite;
                if (template == null || template.isEmpty() || count <= 0) {
                    toWrite = handles.emptyStack;
                } else {
                    if (template.hostToken == null) {
                        throw new IllegalStateException("Missing host ItemStack token for slot " + slotIndex);
                    }
                    Object copy = handles.stackCopy.invoke(template.hostToken);
                    handles.stackSetCount.invoke(copy, count);
                    toWrite = copy;
                }
                handles.slotSetItem.invoke(slot, toWrite);
                if (handles.slotSetChanged != null) {
                    handles.slotSetChanged.invoke(slot);
                }
            } catch (Throwable t) {
                rethrowIfError(t);
                error(diag, "VXFER_SLOT_SET", "Failed writing slot " + slotIndex + ": " + t);
                throw new IllegalStateException("Failed writing slot " + slotIndex, t);
            }
        }

        @Override
        public void broadcastChanges() {
            try {
                handles.menuBroadcastChanges.invoke(menu);
            } catch (Throwable t) {
                rethrowIfError(t);
                error(diag, "VXFER_BROADCAST", "broadcastChanges failed: " + t);
                throw new IllegalStateException("broadcastChanges failed", t);
            }
        }
    }

    /** Reflective, fail-closed {@link UtilityOps} wrapping a live vanilla server player and open menu. */
    public static final class ReflectiveUtilityOps implements UtilityOps {
        private final ReflectiveHandles handles;
        private final Object player;
        private final Object menu;
        private final ItemIdentityResolver resolver;
        private final HostDiagRing diag;

        public ReflectiveUtilityOps(
            ReflectiveHandles handles,
            Object player,
            Object menu,
            ItemIdentityResolver resolver,
            HostDiagRing diag
        ) {
            this.handles = Objects.requireNonNull(handles, "handles");
            this.player = Objects.requireNonNull(player, "player");
            this.menu = menu;
            this.resolver = resolver;
            this.diag = diag;
        }

        @Override
        public boolean hasPermission(int level) {
            if (handles.legacy17) {
                if (handles.playerCanUseCmd17 == null) {
                    return false;
                }
                try {
                    return (Boolean) handles.playerCanUseCmd17.invoke(player, level, "");
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_PERM_17", "canCommandSenderUseCommand failed (denying): " + t);
                    return false;
                }
            }
            if (handles.playerHasPermissions != null) {
                try {
                    return (Boolean) handles.playerHasPermissions.invoke(player, level);
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_PERM", "hasPermissions failed (denying): " + t);
                    return false;
                }
            }
            if (handles.playerCreateCommandSource != null && handles.cmdSourceHasPermission != null) {
                try {
                    Object src = handles.playerCreateCommandSource.invoke(player);
                    if (src != null) {
                        return (Boolean) handles.cmdSourceHasPermission.invoke(src, level);
                    }
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_PERM_SRC", "CommandSourceStack.hasPermission failed (denying): " + t);
                }
            }
            if (handles.permissionSetHas != null) {
                Object required = handles.permissionForLevel(level);
                if (required == null) {
                    return false;
                }
                if (handles.playerPermissions != null) {
                    try {
                        Object perms = handles.playerPermissions.invoke(player);
                        return perms != null && (Boolean) handles.permissionSetHas.invoke(perms, required);
                    } catch (Throwable t) {
                        rethrowIfError(t);
                        warn(diag, "VXFER_PERM_SET", "permissions() failed (denying): " + t);
                        return false;
                    }
                }
                if (handles.playerCreateCommandSource != null && handles.cmdSourcePermissions != null) {
                    try {
                        Object src = handles.playerCreateCommandSource.invoke(player);
                        if (src != null) {
                            Object perms = handles.cmdSourcePermissions.invoke(src);
                            return perms != null && (Boolean) handles.permissionSetHas.invoke(perms, required);
                        }
                    } catch (Throwable t) {
                        rethrowIfError(t);
                        warn(diag, "VXFER_PERM_SRC_SET", "CommandSourceStack.permissions() failed (denying): " + t);
                    }
                }
            }
            return false;
        }

        @Override
        public boolean isCreative() {
            if (handles.playerIsCreative != null) {
                try {
                    return (Boolean) handles.playerIsCreative.invoke(player);
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_CREATIVE", "isCreative failed (denying): " + t);
                    return false;
                }
            }
            if (handles.playerCapabilitiesGetter != null && handles.abilitiesInstabuildGetter != null) {
                try {
                    Object caps = handles.playerCapabilitiesGetter.invoke(player);
                    if (caps != null) {
                        return (Boolean) handles.abilitiesInstabuildGetter.invoke(caps);
                    }
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_CREATIVE_CAP", "Reading creative capability failed (denying): " + t);
                    return false;
                }
            }
            if (handles.legacy17 && handles.iiwmGetter17 != null
                && handles.iiwmGetGameType17 != null && handles.gameTypeGetId != null) {
                try {
                    Object iiwm = handles.iiwmGetter17.invoke(player);
                    Object gt = iiwm != null ? handles.iiwmGetGameType17.invoke(iiwm) : null;
                    if (gt != null) {
                        return (Integer) handles.gameTypeGetId.invoke(gt) == PlayerInvSync.GAME_MODE_CREATIVE;
                    }
                } catch (Throwable t) {
                    rethrowIfError(t);
                    warn(diag, "VXFER_CREATIVE_17", "Reading 1.7.10 game type failed (denying): " + t);
                }
            }
            return false;
        }

        @Override
        public boolean trashCursor() {
            try {
                if (handles.legacy17) {
                    if (handles.playerGetInventory == null || handles.invSetItemStack17 == null) {
                        return false;
                    }
                    Object inv = handles.playerGetInventory.invoke(player);
                    if (inv == null) {
                        return false;
                    }
                    handles.invSetItemStack17.invoke(inv, (Object) null);
                    if (handles.playerUpdateHeldItem17 != null
                        && handles.playerUpdateHeldItem17.type().parameterType(0).isInstance(player)) {
                        try {
                            handles.playerUpdateHeldItem17.invoke(player);
                        } catch (Throwable syncErr) {
                            rethrowIfError(syncErr);
                            warn(diag, "VXFER_TRASH_CURSOR_SYNC_17",
                                "updateHeldItem after trashCursor failed: " + syncErr);
                        }
                    }
                } else {
                    if (menu == null || handles.menuSetCarried == null || handles.emptyStack == null) {
                        return false;
                    }
                    handles.menuSetCarried.invoke(menu, handles.emptyStack);
                }
                broadcastIfPossible();
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_TRASH_CURSOR", "trashCursor failed: " + t);
                return false;
            }
        }

        @Override
        public boolean giveItem(long itemHash, int count, int metaId) {
            if (resolver == null || itemHash == 0L || !isValidGiveCount(count)
                || handles.playerGetInventory == null || handles.invAddStack == null) {
                return false;
            }
            if (count > 1 && handles.stackGetMaxStackSize == null) {
                warn(diag, "VXFER_STACK_MAX_MISSING", "getMaxStackSize unbound for multi-item grant");
                return false;
            }
            try {
                Object inv = handles.playerGetInventory.invoke(player);
                if (inv == null) {
                    return false;
                }
                Object probe = resolver.createStack(itemHash, 1, metaId);
                if (probe == null) {
                    return false;
                }
                int maxStack = 1;
                if (count > 1) {
                    maxStack = handles.readStrictStackMax(probe, diag);
                    if (maxStack <= 0) {
                        return false;
                    }
                }
                int rem = count;
                while (rem > 0) {
                    int chunk = Math.min(rem, maxStack);
                    Object stack = (count == 1 && rem == 1) ? probe : resolver.createStack(itemHash, chunk, metaId);
                    if (stack == null) {
                        return false;
                    }
                    boolean added = (Boolean) handles.invAddStack.invoke(inv, stack);
                    if (!added) {
                        broadcastIfPossible();
                        return false;
                    }
                    rem -= chunk;
                }
                broadcastIfPossible();
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_GIVE_ITEM", "giveItem failed: " + t);
                return false;
            }
        }

        @Override
        public boolean giveToCursor(long itemHash, int count, int metaId) {
            if (resolver == null || itemHash == 0L || !isValidGiveCount(count)) {
                return false;
            }
            try {
                if (handles.legacy17) {
                    if (handles.playerGetInventory == null || handles.invSetItemStack17 == null
                        || handles.playerUpdateHeldItem17 == null
                        || !handles.playerUpdateHeldItem17.type().parameterType(0).isInstance(player)) {
                        return false;
                    }
                    Object inv = handles.playerGetInventory.invoke(player);
                    if (inv == null) {
                        return false;
                    }
                    Object stack = createClampedSingleStack(itemHash, count, metaId);
                    if (stack == null) {
                        return false;
                    }
                    boolean canRestore = handles.invGetItemStack17 != null;
                    Object prev = canRestore ? handles.invGetItemStack17.invoke(inv) : null;
                    handles.invSetItemStack17.invoke(inv, stack);
                    try {
                        handles.playerUpdateHeldItem17.invoke(player);
                    } catch (Throwable syncErr) {
                        rethrowIfError(syncErr);
                        warn(diag, "VXFER_GIVE_CURSOR_SYNC_17", "updateHeldItem failed: " + syncErr);
                        if (canRestore) {
                            try {
                                handles.invSetItemStack17.invoke(inv, prev);
                            } catch (Throwable restoreErr) {
                                rethrowIfError(restoreErr);
                                error(diag, "VXFER_GIVE_CURSOR_ROLLBACK_17",
                                    "Failed restoring 1.7.10 cursor stack: " + restoreErr);
                            }
                        }
                        return false;
                    }
                } else {
                    if (menu == null || handles.menuSetCarried == null) {
                        return false;
                    }
                    Object stack = createClampedSingleStack(itemHash, count, metaId);
                    if (stack == null) {
                        return false;
                    }
                    handles.menuSetCarried.invoke(menu, stack);
                }
                broadcastIfPossible();
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_GIVE_CURSOR", "giveToCursor failed: " + t);
                return false;
            }
        }

        @Override
        public boolean giveToHotbarSlot(int hotbarSlot, long itemHash, int count, int metaId) {
            if (resolver == null || hotbarSlot < 0 || hotbarSlot >= UTILITY_HOTBAR_SLOTS
                || itemHash == 0L || !isValidGiveCount(count)
                || handles.playerGetInventory == null || handles.invGetItem == null
                || handles.invSetItem == null || handles.invSetChanged == null) {
                return false;
            }
            try {
                Object inv = handles.playerGetInventory.invoke(player);
                if (inv == null || !handles.invSetChanged.type().parameterType(0).isInstance(inv)) {
                    return false;
                }
                Object stack = createClampedSingleStack(itemHash, count, metaId);
                if (stack == null) {
                    return false;
                }
                Object prev = handles.invGetItem.invoke(inv, hotbarSlot);
                handles.invSetItem.invoke(inv, hotbarSlot, stack);
                try {
                    handles.invSetChanged.invoke(inv);
                } catch (Throwable notifyErr) {
                    rethrowIfError(notifyErr);
                    warn(diag, "VXFER_GIVE_HOTBAR_NOTIFY", "Inventory change notification failed: " + notifyErr);
                    try {
                        handles.invSetItem.invoke(inv, hotbarSlot, prev);
                    } catch (Throwable restoreErr) {
                        rethrowIfError(restoreErr);
                        error(diag, "VXFER_GIVE_HOTBAR_ROLLBACK",
                            "Failed restoring hotbar slot " + hotbarSlot + ": " + restoreErr);
                    }
                    return false;
                }
                broadcastIfPossible();
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_GIVE_HOTBAR", "giveToHotbarSlot failed: " + t);
                return false;
            }
        }

        private Object createClampedSingleStack(long itemHash, int count, int metaId) {
            if (count > 1 && handles.stackGetMaxStackSize == null) {
                warn(diag, "VXFER_STACK_MAX_MISSING", "getMaxStackSize unbound for multi-item direct grant");
                return null;
            }
            Object probe = resolver.createStack(itemHash, 1, metaId);
            if (probe == null) {
                return null;
            }
            if (count == 1) {
                return probe;
            }
            int maxStack = handles.readStrictStackMax(probe, diag);
            if (maxStack <= 0) {
                return null;
            }
            int grant = Math.min(count, maxStack);
            return grant == 1 ? probe : resolver.createStack(itemHash, grant, metaId);
        }

        @Override
        public long getDayTime() {
            if (handles.playerLevel == null || handles.levelGetDayTime == null) {
                return 0L;
            }
            try {
                Object lvl = handles.playerLevel.invoke(player);
                return lvl != null ? (Long) handles.levelGetDayTime.invoke(lvl) : 0L;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_GET_TIME", "getDayTime failed: " + t);
                return 0L;
            }
        }

        @Override
        public boolean setDayTime(long worldTimeTicks) {
            if (handles.playerLevel == null || handles.levelSetDayTime == null) {
                return false;
            }
            try {
                Object lvl = handles.playerLevel.invoke(player);
                if (lvl == null) {
                    return false;
                }
                handles.levelSetDayTime.invoke(lvl, worldTimeTicks);
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_SET_TIME", "setDayTime failed: " + t);
                return false;
            }
        }

        @Override
        public boolean isRaining() {
            if (handles.playerLevel == null) {
                return false;
            }
            try {
                Object lvl = handles.playerLevel.invoke(player);
                if (lvl == null) {
                    return false;
                }
                if (handles.levelIsRaining != null) {
                    return (Boolean) handles.levelIsRaining.invoke(lvl);
                }
                if (handles.worldGetWorldInfo17 != null && handles.worldInfoIsRaining17 != null) {
                    Object info = handles.worldGetWorldInfo17.invoke(lvl);
                    return info != null && (Boolean) handles.worldInfoIsRaining17.invoke(info);
                }
                return false;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_IS_RAINING", "isRaining failed: " + t);
                return false;
            }
        }

        @Override
        public boolean setWeather(WeatherKind weather, int durationTicks) {
            if (handles.playerLevel == null || weather == null) {
                return false;
            }
            try {
                Object lvl = handles.playerLevel.invoke(player);
                if (lvl == null) {
                    return false;
                }
                if (handles.levelSetWeather != null) {
                    if (weather == WeatherKind.CLEAR) {
                        handles.levelSetWeather.invoke(lvl, durationTicks, 0, false, false);
                    } else if (weather == WeatherKind.RAIN) {
                        handles.levelSetWeather.invoke(lvl, 0, durationTicks, true, false);
                    } else {
                        handles.levelSetWeather.invoke(lvl, 0, durationTicks, true, true);
                    }
                    return true;
                }
                if (handles.legacy17 && handles.worldGetWorldInfo17 != null
                    && handles.worldInfoSetRaining17 != null && handles.worldInfoSetThundering17 != null) {
                    Object info = handles.worldGetWorldInfo17.invoke(lvl);
                    if (info == null) {
                        return false;
                    }
                    boolean rain = weather != WeatherKind.CLEAR;
                    boolean thunder = weather == WeatherKind.THUNDER;
                    handles.worldInfoSetRaining17.invoke(info, rain);
                    handles.worldInfoSetThundering17.invoke(info, thunder);
                    if (handles.worldInfoSetRainTime17 != null) {
                        handles.worldInfoSetRainTime17.invoke(info, durationTicks);
                    }
                    if (handles.worldInfoSetThunderTime17 != null) {
                        handles.worldInfoSetThunderTime17.invoke(info, thunder ? durationTicks : 0);
                    }
                    return true;
                }
                return false;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_SET_WEATHER", "setWeather failed: " + t);
                return false;
            }
        }

        @Override
        public boolean setGamemode(int gameMode) {
            if (handles.gameTypeById == null || handles.playerSetGameMode == null) {
                return false;
            }
            try {
                Object gt = handles.gameTypeById.invoke(gameMode);
                if (gt == null) {
                    return false;
                }
                handles.playerSetGameMode.invoke(player, gt);
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_SET_GAMEMODE", "setGamemode failed: " + t);
                return false;
            }
        }

        @Override
        public boolean heal() {
            if (handles.livingGetMaxHealth == null || handles.livingSetHealth == null) {
                return false;
            }
            try {
                float maxHp = (Float) handles.livingGetMaxHealth.invoke(player);
                handles.livingSetHealth.invoke(player, maxHp);
                return true;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_HEAL", "heal failed: " + t);
                return false;
            }
        }

        @Override
        public boolean feed() {
            if (handles.playerGetFoodData == null) {
                return false;
            }
            try {
                Object food = handles.playerGetFoodData.invoke(player);
                if (food == null) {
                    return false;
                }
                if (handles.foodSetFoodLevel != null) {
                    handles.foodSetFoodLevel.invoke(food, MAX_FOOD_LEVEL);
                    if (handles.foodSetSaturation != null) {
                        handles.foodSetSaturation.invoke(food, MAX_SATURATION_LEVEL);
                    }
                    return true;
                }
                if (handles.foodAddStats17 != null) {
                    handles.foodAddStats17.invoke(food, MAX_FOOD_LEVEL, MAX_SATURATION_LEVEL);
                    return true;
                }
                return false;
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_FEED", "feed failed: " + t);
                return false;
            }
        }

        private void broadcastIfPossible() {
            if (menu == null || handles.menuBroadcastChanges == null) {
                return;
            }
            try {
                handles.menuBroadcastChanges.invoke(menu);
            } catch (Throwable t) {
                rethrowIfError(t);
                warn(diag, "VXFER_UTIL_BROADCAST", "broadcastChanges after utility action failed: " + t);
            }
        }
    }

    // -----------------------------------------------------------------------
    // 7. Internal helpers (little-endian wire, SymbolTable binding, diagnostics)
    // -----------------------------------------------------------------------

    private static void writeHeader(byte[] dst, int off, int opcode, long playerEntityId, int screenId, int screenRev) {
        dst[off] = (byte) opcode;
        putLe64(dst, off + 1, playerEntityId);
        Xxh64.putLe32(dst, off + 9, screenId);
        Xxh64.putLe32(dst, off + 13, screenRev);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        Xxh64.putLe32(dst, off, (int) v);
        Xxh64.putLe32(dst, off + 4, (int) (v >>> 32));
    }

    private static int le16(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    private static void checkSlice(byte[] buf, int off, int len) {
        if (buf == null) {
            throw new IllegalArgumentException("Buffer is null");
        }
        if (off < 0 || len < 0 || off > buf.length - len) {
            throw new IllegalArgumentException(
                "Slice [" + off + ", +" + len + ") out of bounds for length " + buf.length);
        }
    }

    private static MethodHandle optMethod(
        SymbolTable symbols,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        String desc,
        boolean isStatic
    ) {
        if (symbols.findClass(owner) == null || symbols.findMethod(owner, name, desc) == null) {
            return null;
        }
        try {
            return symbols.bindMethod(loader, lookup, owner, name, desc, isStatic);
        } catch (IllegalStateException ex) {
            MethodHandle fallback = unreflectMappedMethod(symbols, loader, lookup, owner, name, desc, isStatic);
            if (fallback != null) {
                return fallback;
            }
            warn(diag, "VXFER_BIND_METHOD", ex.getMessage());
            return null;
        }
    }

    private static MethodHandle optFieldGetter(
        SymbolTable symbols,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic
    ) {
        if (symbols.findClass(owner) == null || symbols.findField(owner, name) == null) {
            return null;
        }
        try {
            return symbols.bindFieldGetter(loader, lookup, owner, name, isStatic);
        } catch (IllegalStateException ex) {
            MethodHandle fallback = unreflectMappedField(symbols, loader, lookup, owner, name, isStatic, true);
            if (fallback != null) {
                return fallback;
            }
            warn(diag, "VXFER_BIND_FIELD_GET", ex.getMessage());
            return null;
        }
    }

    private static MethodHandle optFieldSetter(
        SymbolTable symbols,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        HostDiagRing diag,
        String owner,
        String name,
        boolean isStatic
    ) {
        if (symbols.findClass(owner) == null || symbols.findField(owner, name) == null) {
            return null;
        }
        try {
            return symbols.bindFieldSetter(loader, lookup, owner, name, isStatic);
        } catch (IllegalStateException ex) {
            MethodHandle fallback = unreflectMappedField(symbols, loader, lookup, owner, name, isStatic, false);
            if (fallback != null) {
                return fallback;
            }
            warn(diag, "VXFER_BIND_FIELD_SET", ex.getMessage());
            return null;
        }
    }

    private static MethodHandle unreflectMappedMethod(
        SymbolTable symbols,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        String desc,
        boolean isStatic
    ) {
        String obfOwner = symbols.findClass(owner);
        SymbolTable.Entry entry = symbols.findMethod(owner, name, desc);
        if (obfOwner == null || entry == null) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
            String obfName = entry.name();
            String obfDesc = entry.desc().isEmpty() ? desc : entry.desc();
            java.lang.invoke.MethodType mt = java.lang.invoke.MethodType.fromMethodDescriptorString(obfDesc, loader);
            Class<?>[] params = mt.parameterArray();
            if ("<init>".equals(obfName)) {
                Constructor<?> ctor = cls.getDeclaredConstructor(params);
                ctor.setAccessible(true);
                return lookup.unreflectConstructor(ctor);
            }
            for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
                Method m;
                try {
                    m = cur.getDeclaredMethod(obfName, params);
                } catch (NoSuchMethodException miss) {
                    continue;
                }
                if (Modifier.isStatic(m.getModifiers()) == isStatic && m.getReturnType() == mt.returnType()) {
                    m.setAccessible(true);
                    return lookup.unreflect(m);
                }
            }
            return null;
        } catch (ReflectiveOperationException | SecurityException | IllegalArgumentException
            | TypeNotPresentException | LinkageError ex) {
            return null;
        }
    }

    private static MethodHandle unreflectMappedField(
        SymbolTable symbols,
        ClassLoader loader,
        MethodHandles.Lookup lookup,
        String owner,
        String name,
        boolean isStatic,
        boolean getter
    ) {
        String obfOwner = symbols.findClass(owner);
        SymbolTable.Entry entry = symbols.findField(owner, name);
        if (obfOwner == null || entry == null) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
            String obfName = entry.name();
            for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
                Field f;
                try {
                    f = cur.getDeclaredField(obfName);
                } catch (NoSuchFieldException miss) {
                    continue;
                }
                if (Modifier.isStatic(f.getModifiers()) == isStatic) {
                    f.setAccessible(true);
                    return getter ? lookup.unreflectGetter(f) : lookup.unreflectSetter(f);
                }
            }
            return null;
        } catch (ReflectiveOperationException | SecurityException | IllegalArgumentException | LinkageError ex) {
            return null;
        }
    }

    private static Object readStaticValue(MethodHandle getter, HostDiagRing diag, String code) {
        if (getter == null) {
            return null;
        }
        try {
            return getter.invoke();
        } catch (Throwable t) {
            rethrowIfError(t);
            warn(diag, code, "Reading static field failed: " + t);
            return null;
        }
    }

    private static void rethrowIfError(Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
    }

    private static void warn(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.warn(code, message);
        }
    }

    private static void error(HostDiagRing diag, String code, String message) {
        if (diag != null) {
            diag.error(code, message);
        }
    }
}
