package com.marrow.host;

import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class HostAbi {
    private HostAbi() {}

    public static final int MAGIC = 0x4D525731, CHUNK_BUF_MAGIC = 0x4D43484B, ABI_VERSION = 1;
    public static final long ALIGNMENT = 128L, HOST_FRAME_BYTES = 4096L, CHUNK_BUF_BYTES = 262144L;
    public static final long EVENT_RING_BYTES = 65536L, CMD_RING_BYTES = 65536L, PACKET_ARENA_BYTES = 262144L;
    public static final int MC_1_21_1 = 12101, MC_26_1_2 = 260102, BAKE_ICON_CAP = 256, CMD_SOUND_BYTES = 32, PLAYER_INV_SLOTS = 42;
    public static final long PLAYER_INV_STRIDE = 24L, PLAYER_INV_BYTES = PLAYER_INV_SLOTS * PLAYER_INV_STRIDE;
    public static final int SOUND_LOOP = 1, SOUND_UPDATE = 2, SOUND_STOP = 4, SOUND_UI_2D = 8, STORAGE_FLAG_SIMULATE = 1, STORAGE_FLAG_EXACT_META = 2, INTERACT_FLAG_SNEAKING = 1, INTERACT_FLAG_OFFHAND = 2;

    // Host flags (WAVE5_MASTER_ABI §2.2 / marrow/wire/lib.blood)
    public static final int HOST_FLAG_HEADLESS = 1 << 0, HOST_FLAG_AGENT = 1 << 1, HOST_FLAG_SPLASH_DONE = 1 << 2;
    public static final int HOST_FLAG_SERVER = 1 << 3, HOST_FLAG_MACOS = 1 << 4, HOST_FLAG_CORE_GL = 1 << 5;
    public static final int HOST_FLAG_REDUCED_MOTION = 1 << 6, HOST_FLAG_HIGH_CONTRAST = 1 << 7;
    public static final int HOST_HEADLESS = HOST_FLAG_HEADLESS, HOST_AGENT = HOST_FLAG_AGENT;
    public static final int HOST_SERVER = HOST_FLAG_SERVER, HOST_MACOS = HOST_FLAG_MACOS, HOST_CORE_GL = HOST_FLAG_CORE_GL;

    // Out flags (0..11)
    public static final int OUT_CANCEL_EVENT = 1 << 0, OUT_GRAB_CURSOR = 1 << 1, OUT_UNGRAB_CURSOR = 1 << 2, OUT_DIRTY_CHUNKS = 1 << 3;
    public static final int OUT_SCREENSHOT_READY = 1 << 4, OUT_QUIT = 1 << 5, OUT_CAMERA_OVERRIDE = 1 << 6;
    public static final int OUT_BAKE_ICONS = 1 << 7, OUT_MOVEMENT_OVERRIDE = 1 << 8, OUT_BREAK_SPEED_OVERRIDE = 1 << 9, OUT_SET_ANGLES = 1 << 10, OUT_CANCEL_INTERACT = 1 << 11;
    public static final int MOVE_ALLOW_FLIGHT = 1 << 0, MOVE_FLYING = 1 << 1, MOVE_SET_THRUST = 1 << 2, MOVE_NO_FALL_DAMAGE = 1 << 3;
    public static final int MOVE_FORWARD = 1 << 4, MOVE_BACK = 1 << 5, MOVE_LEFT = 1 << 6, MOVE_RIGHT = 1 << 7, MOVE_JUMP = 1 << 8, MOVE_SNEAK = 1 << 9, MOVE_SPRINT = 1 << 10, MOVE_ATTACK = 1 << 11, MOVE_USE = 1 << 12, MOVE_SET_ANGLES = 1 << 13;

    // Control Granule 0 (0x000..0x07F)
    public static final long OFF_MAGIC = 0x000L, OFF_ABI_VERSION = 0x004L, OFF_MC_VERSION_ID = 0x008L, OFF_HOST_FLAGS = 0x00CL;
    public static final long OFF_ACTIVE_HOOKS_MASK = 0x010L, OFF_OUT_FLAGS = 0x018L, OFF_TRAP_COUNT = 0x01CL;
    public static final long OFF_FRAME_INDEX = 0x020L, OFF_SERVER_TICK = 0x028L, OFF_WALL_TIME_NS = 0x030L;
    public static final long OFF_DT_SEC = 0x038L, OFF_PARTIAL_TICK = 0x03CL;
    public static final long OFF_FB_WIDTH = 0x040L, OFF_FB_HEIGHT = 0x044L, OFF_WIN_WIDTH = 0x048L, OFF_WIN_HEIGHT = 0x04CL;
    public static final long OFF_GUI_SCALE = 0x050L, OFF_FOV_DEG = 0x054L;
    public static final long OFF_MAIN_FBO_ID = 0x058L, OFF_MAIN_COLOR_TEX = 0x05CL, OFF_MAIN_DEPTH_TEX = 0x060L, OFF_DEPTH_IS_RBO = 0x064L;
    public static final long OFF_EVENT_RING_ADDR = 0x068L, OFF_CMD_RING_ADDR = 0x070L, OFF_PACKET_ARENA_ADDR = 0x078L;

    // Control Granule 1 (0x080..0x0FF)
    public static final long HF_GBUFFER_FBO = 0x080L, HF_COLORTEX0 = 0x084L, HF_COLORTEX1 = 0x088L, HF_COLORTEX2 = 0x08CL;
    public static final long HF_DEPTHTEX1 = 0x090L, HF_SHADOW_FBO = 0x094L, HF_SHADOW_TEX = 0x098L, HF_HDR_COPY_TEX = 0x09CL;
    public static final long OFF_ACTIVE_PACK_IDX = 0x0A0L, OFF_DRAWER_OPEN = 0x0A4L;
    public static final long HF_ACTIVE_PACK_IDX = 0x0A0L, HF_DRAWER_OPEN = 0x0A4L;
    public static final long HF_ITEM_SHEET_TEX = 0x0A8L, HF_ITEM_SHEET_GEN = 0x0ACL, HF_LIGHTMAP_TEX_ID = 0x0B0L, HF_TERRAIN_ATLAS_TEX = 0x0B4L;
    public static final long HF_MC_CONTAINER_RECT = 0x0B8L, HF_MAIN_CHUNK_BUF_ADDR = 0x0C8L;
    public static final long HF_BAKE_ICON_COUNT = 0x0D0L, HF_BAKE_ICON_CAP = 0x0D2L, HF_CFG_GENERATION = 0x0D4L;
    public static final long OFF_HELD_ITEM_HASH = 0x0D8L, OFF_HELD_ITEM_COUNT = 0x0E0L, OFF_CLICKED_FACE = 0x0E4L, OFF_PLAYER_INV_ADDR = 0x0E8L, OFF_PLAYER_INV_GEN = 0x0F0L, OFF_INTERACT_FLAGS = 0x0F4L;
    public static final long HF_HELD_ITEM_HASH = 0x0D8L, HF_HELD_ITEM_COUNT = 0x0E0L, HF_CLICKED_FACE = 0x0E4L, HF_PLAYER_INV_ADDR = 0x0E8L, HF_PLAYER_INV_GEN = 0x0F0L, HF_INTERACT_FLAGS = 0x0F4L;

    // World, Player & Input Snapshot (0x100..0x1FF)
    public static final long OFF_CAM_POS = 0x100L, OFF_PREV_CAM_POS = 0x118L;
    public static final long OFF_CAM_YAW = 0x130L, OFF_CAM_PITCH = 0x134L, OFF_CAM_ROLL = 0x138L, OFF_SUN_ANGLE_RAD = 0x13CL;
    public static final long OFF_WORLD_TIME_TICKS = 0x140L, OFF_RAIN_STRENGTH = 0x148L, OFF_THUNDER_STRENGTH = 0x14CL;
    public static final long OFF_DIMENSION_ID = 0x150L, OFF_EYE_IN_WATER = 0x154L, OFF_EYE_BLOCK_LIGHT = 0x158L, OFF_EYE_SKY_LIGHT = 0x15CL;
    public static final long OFF_NIGHT_VISION = 0x160L, OFF_HELD_LIGHT = 0x164L, OFF_PLAYER_HEALTH = 0x168L, OFF_PLAYER_FOOD = 0x16CL;
    public static final long OFF_MOUSE_X = 0x170L, OFF_MOUSE_Y = 0x174L, OFF_SCROLL_DX = 0x178L, OFF_SCROLL_DY = 0x17CL;
    public static final long OFF_MOUSE_BUTTONS = 0x180L, OFF_CURSOR_GRABBED = 0x184L, OFF_MC_SCREEN_OPEN = 0x188L, OFF_CHUNK_DIRTY = 0x18CL;
    public static final long OFF_KEY_BITMAP = 0x190L, OFF_PLAYER_BLOCK_POS = 0x1D0L, OFF_TARGET_BLOCK_ID = 0x1DCL;
    public static final long HF_LOCAL_PLAYER_ENTITY = 0x1E0L, HF_TARGET_ENTITY_ID = 0x1E8L;
    public static final long HF_TARGET_BLOCK_FACE = 0x1F0L, HF_KEY_MODS_MASK = 0x1F1L, HF_PERM_LEVEL = 0x1F2L;

    // Matrices & Camera/Movement Overrides (0x200..0x3FF)
    public static final long OFF_GBUFFER_MV = 0x200L, OFF_GBUFFER_PROJ = 0x240L, OFF_GBUFFER_MV_INV = 0x280L, OFF_GBUFFER_PROJ_INV = 0x2C0L;
    public static final long OFF_FRUSTUM_PLANES = 0x300L, OFF_OUT_FOV_SCALE = 0x360L, OFF_OUT_FREECAM_ACTIVE = 0x364L;
    public static final long OFF_OUT_FREECAM_POS = 0x368L, OFF_OUT_FREECAM_YAW_PITCH = 0x380L;
    public static final long HF_OUT_MOVE_BLOCK = 0x388L, HF_OUT_MOVE_BLOCK_BYTES = 40L;
    public static final long HF_OUT_MOVE_FLAGS = 0x388L, HF_OUT_MOVE_FLY_SPEED = 0x38CL, HF_OUT_MOVE_WALK_MULT = 0x390L;
    public static final long HF_OUT_MOVE_STEP_H = 0x394L, HF_OUT_MOVE_THRUST = 0x398L, HF_OUT_MOVE_GRAV_MULT = 0x3A4L;
    public static final long HF_OUT_BREAK_SPEED = 0x3B0L, HF_HELD_SLOT_FLAGS = 0x3B4L, HF_HELD_STACK = 0x3B8L, HF_HELD_STACK_BYTES = 16L;
    public static final long HF_OUT_FOG_RGBA = 0x3C8L;

    // Telemetry & Combat/Loot Mailbox (0x400..0x5FF)
    public static final long OFF_BOOT_US = 0x400L, OFF_CLOT_MMAP_US = 0x408L, OFF_DISPATCH_NS = 0x410L, OFF_GPU_PASS_NS = 0x418L;
    public static final long OFF_MOD_COUNT = 0x420L, OFF_QUARANTINED_COUNT = 0x424L, OFF_CLOCK_MODE = 0x428L, OFF_STEP_REMAINING = 0x42CL;
    public static final long OFF_VIRTUAL_TIME_NS = 0x430L, OFF_CONTROL_PORT = 0x438L, OFF_FPS_EWMA = 0x43CL, OFF_PER_MOD_US_TOP32 = 0x440L;
    public static final long HF_COMBAT_LOOT_MAILBOX = 0x540L, HF_COMBAT_LOOT_MAILBOX_BYTES = 192L, HF_COMBAT_LOOT_HEADER_BYTES = 48L;
    public static final long HF_COMBAT_LOOT_ACTOR = 0x540L, HF_COMBAT_LOOT_TARGET = 0x548L, HF_COMBAT_LOOT_HASH = 0x550L;
    public static final long HF_COMBAT_LOOT_IN_AMT = 0x558L, HF_COMBAT_LOOT_OUT_AMT = 0x55CL, HF_COMBAT_LOOT_POS64 = 0x560L;
    public static final long HF_COMBAT_LOOT_LOOTING = 0x568L, HF_COMBAT_LOOT_FORTUNE = 0x569L, HF_COMBAT_LOOT_FLAGS = 0x56AL;
    public static final long HF_COMBAT_LOOT_DROP_COUNT = 0x56BL, HF_COMBAT_LOOT_TICKS_HELD = 0x56CL, HF_COMBAT_LOOT_ACTION_RES = 0x56EL;
    public static final long HF_COMBAT_LOOT_DROPS = 0x570L, HF_COMBAT_LOOT_DROP_STRIDE = 16L;
    public static final int HF_COMBAT_LOOT_MAX_DROPS = 9;

    // BloodUbo (0x600..0xCFF) & Scratch (0xD00..0xFFF)
    public static final long OFF_BLOOD_UBO = 0x600L, BLOOD_UBO_BYTES = 1792L;
    public static final long HF_UBO_EXTRA = 0xB80L, HF_UBO_DIM_EFFECTS = 0xC80L, HF_UBO_MAT_LUT = 0xCC0L;
    public static final long OFF_STATUS_LEN = 0xD00L, OFF_STATUS_BUF = 0xD04L;

    // .clot Directory Slots (0..15) & Rings & EV/CMD/QUERY/HOOK IDs
    public static final long SECT_MOD_TABLE = 0L, SECT_TOPO_ORDER = 1L, SECT_HOOK_TABLES = 2L, SECT_CAP_BITMAP = 3L, SECT_ASSET_VFS = 4L, SECT_BIN_TABLES = 5L, SECT_CLASS_PATCHES = 6L, SECT_TEX_ATLAS = 7L;
    public static final long SECT_SHADER_CACHE = 8L, SECT_DATA_ARENA = 9L, SECT_CONTENT_DEFS = 10L, SECT_RECIPE_GRAPH = 11L, SECT_MODELS_PACK = 12L, SECT_LOCALIZATION = 13L, SECT_ENTITIES_COMBAT = 14L, SECT_WORLDGEN_DIMS = 15L;
    public static final long RING_WRITE_OFF = 0L, RING_READ_OFF = 128L, RING_DATA_OFF = 256L, EVENT_CAP = 4080L, EVENT_STRIDE = 16L, CMD_DATA_BYTES = 65280L;
    public static final int EV_KEY = 1, EV_CHAR = 2, EV_MOUSE_BTN = 3, EV_SCROLL = 4, EV_BLOCK_BREAK = 5, EV_BLOCK_PLACE = 6, EV_PLAYER_JOIN = 7, EV_PLAYER_LEAVE = 8, EV_CHUNK_LOAD = 9, EV_CHUNK_UNLOAD = 10, EV_BLOCK_INTERACT = 11, EV_NEIGHBOR_CHANGED = 12;
    public static final int EV_INVENTORY_DELTA = 13, EV_COMMAND_EXEC = 14, EV_DIM_CHANGE = 15, EV_ENTITY_SPAWN = 16, EV_ENTITY_DESPAWN = 17, EV_ENTITY_INTERACT = 18, EV_ENTITY_ATTACK = 19, EV_ENTITY_DAMAGE = 20, EV_ITEM_USE = 21, EV_ITEM_MINE = 22, EV_LOOT_ROLL = 23;
    public static final int CMD_SET_BLOCK = 1, CMD_CHAT = 2, CMD_SOUND = 3, CMD_TELEPORT = 4, CMD_EXEC = 5, CMD_CURSOR = 6, CMD_NET_SEND = 7, CMD_BLOCK_BATCH = 8, CMD_INVENTORY_DELTA = 9, CMD_DROP_ITEMS = 10, CMD_OPEN_SCREEN = 11, CMD_PARTICLE_BATCH = 12;
    public static final int CMD_DIRTY_CHUNK = 13, CMD_BAKE_ICON = 14, CMD_CLIPBOARD = 15, CMD_ENTITY_SPAWN = 16, CMD_ENTITY_DESPAWN = 17, CMD_ENTITY_SYNC = 18, CMD_APPLY_DAMAGE = 19, CMD_EFFECT_SYNC = 20, CMD_STACK_MUTATE = 21, CMD_GRANT_ADVANCEMENT = 22, CMD_ADD_STAT = 23, CMD_STORAGE_TRANSFER = 24, CMD_SELECT_HOTBAR = 25;
    public static final int CMD_SET_PLAYER_SLOT = 26, CMD_SET_CARRIED = 27, CMD_CONSUME_HELD = 28, CMD_DROP_ITEM = 29, CMD_SPAWN_WORLD_ITEM = 30, CMD_MARK_SECTION_DIRTY = 31, CMD_WRAP = 0xFFFF;
    public static final long QUERY_BOOT_US = 1L, QUERY_LAST_ERROR = 2L, QUERY_MOD_LIST_JSON = 3L, QUERY_CLASS_PATCH = 4L, QUERY_ASSET_BYTES = 5L, QUERY_UI_TREE_JSON = 6L;
    public static final long QUERY_CLOT_SECTION = 7L, QUERY_BIN_SUBTABLE = 8L, QUERY_ASSET_LIST = 9L, QUERY_MODEL_QUADS = 10L, QUERY_COLUMN_HEIGHT = 11L, QUERY_CMD_TREE = 12L;

    public static final int HOOK_ACTIVE_COUNT = 45, HOOK_SLOT_COUNT = 64;
    public static final long HOOK_INIT = 1L << 0, HOOK_SHUTDOWN = 1L << 1, HOOK_CLIENT_TICK = 1L << 2, HOOK_SERVER_TICK = 1L << 3;
    public static final long HOOK_FRAME_BEGIN = 1L << 4, HOOK_WORLD_POST = 1L << 5, HOOK_HUD_2D = 1L << 6, HOOK_FRAME_END = 1L << 7;
    public static final long HOOK_INPUT = 1L << 8, HOOK_RESIZE = 1L << 9, HOOK_CHUNK_GEN = 1L << 10, HOOK_PLAYER_JOIN = 1L << 11;
    public static final long HOOK_PLAYER_LEAVE = 1L << 12, HOOK_NET_C2S = 1L << 13, HOOK_NET_S2C = 1L << 14;
    public static final long HOOK_WORLD_SHADOW = 1L << 15, HOOK_WORLD_GBUFFER = 1L << 16, HOOK_WORLD_DEFERRED = 1L << 17, HOOK_WORLD_TRANSLUCENT = 1L << 18;
    public static final long HOOK_REGISTER_CONTENT = 1L << 19;
    public static final long HOOK_BLOCK_PLACE = 1L << 20, HOOK_BLOCK_BREAK = 1L << 21, HOOK_BLOCK_INTERACT = 1L << 22;
    public static final long HOOK_CHUNK_LOAD = 1L << 23, HOOK_CHUNK_UNLOAD = 1L << 24, HOOK_WORLD_LOAD = 1L << 25, HOOK_WORLD_SAVE = 1L << 26;
    public static final long HOOK_WORLD_RENDER_INSTANCED = 1L << 27;
    public static final long HOOK_CHUNK_NOISE = 1L << 28, HOOK_CHUNK_SURFACE = 1L << 29, HOOK_CHUNK_CARVE = 1L << 30, HOOK_CHUNK_DECORATE = 1L << 31;
    public static final long HOOK_PORTAL_IGNITE = 1L << 32;
    public static final long HOOK_ENTITY_TICK = 1L << 33, HOOK_COMBAT_DAMAGE = 1L << 34, HOOK_ITEM_ACTION = 1L << 35, HOOK_EFFECT_TICK = 1L << 36, HOOK_LOOT_MODIFY = 1L << 37;
    public static final long HOOK_CONFIG_RELOAD = 1L << 38, HOOK_COMMAND_EXEC = 1L << 39;
    public static final long HOOK_VESSEL_TERRAIN_REBUILD = 1L << 40, HOOK_VESSEL_TERRAIN_DRAW = 1L << 41, HOOK_VESSEL_ENTITY_CULL = 1L << 42, HOOK_VESSEL_HUD_CACHE = 1L << 43, HOOK_VESSEL_STATE_DEDUP = 1L << 44;

    public static final ValueLayout.OfShort SHORT_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfInt INT_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfLong LONG_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfFloat FLOAT_LE = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfDouble DOUBLE_LE = ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    public static long packBlockPos(int x, int y, int z) {
        return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL);
    }
    public static int unpackX(long p) { return (int) (p >> 38); }
    public static int unpackZ(long p) { return (int) ((p << 26) >> 38); }
    public static int unpackY(long p) { return (int) ((p << 52) >> 52); }

    public static int encodeDimId(String dim) {
        if (dim == null || "minecraft:overworld".equals(dim)) return 0;
        if ("minecraft:the_nether".equals(dim)) return -1;
        if ("minecraft:the_end".equals(dim)) return 1;
        return (int) xxh64(dim);
    }

    private static final long P1 = 0x9E3779B185EBCA87L, P2 = 0xC2B2AE3D27D4EB4FL, P3 = 0x165667B19E3779F9L;
    private static final long P4 = 0x85EBCA77C2B2AE63L, P5 = 0x27D4EB2F165667C5L;

    public static long xxh64(String s) { return xxh64(s.getBytes(StandardCharsets.UTF_8), 0L); }

    public static long xxh64(byte[] d, long seed) {
        int len = d.length, i = 0;
        long h;
        if (len >= 32) {
            long v1 = seed + P1 + P2, v2 = seed + P2, v3 = seed, v4 = seed - P1;
            int lim = len - 32;
            do {
                v1 = round(v1, le64(d, i)); v2 = round(v2, le64(d, i + 8));
                v3 = round(v3, le64(d, i + 16)); v4 = round(v4, le64(d, i + 24));
                i += 32;
            } while (i <= lim);
            h = Long.rotateLeft(v1, 1) + Long.rotateLeft(v2, 7) + Long.rotateLeft(v3, 12) + Long.rotateLeft(v4, 18);
            h = mergeRound(mergeRound(mergeRound(mergeRound(h, v1), v2), v3), v4);
        } else {
            h = seed + P5;
        }
        h += len;
        while (i + 8 <= len) { h = Long.rotateLeft(h ^ round(0L, le64(d, i)), 27) * P1 + P4; i += 8; }
        while (i + 4 <= len) { h = Long.rotateLeft(h ^ ((le32(d, i) & 0xFFFFFFFFL) * P1), 23) * P2 + P3; i += 4; }
        while (i < len) { h = Long.rotateLeft(h ^ ((d[i++] & 0xFFL) * P5), 11) * P1; }
        h = (h ^ (h >>> 33)) * P2;
        h = (h ^ (h >>> 29)) * P3;
        return h ^ (h >>> 32);
    }

    private static long round(long acc, long in) { return Long.rotateLeft(acc + in * P2, 31) * P1; }
    private static long mergeRound(long acc, long val) { return (acc ^ round(0L, val)) * P1 + P4; }
    public static int le16(byte[] d, int i) { return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8); }
    public static int le32(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8) | ((d[i + 2] & 0xFF) << 16) | ((d[i + 3] & 0xFF) << 24);
    }
    public static long le64(byte[] d, int i) { return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32); }
}
