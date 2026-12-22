package com.marrow.host17;

import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Pure Java 8 mirror of {@code com.marrow.host.HostAbi} and
 * {@code packages/core/wire/lib.blood} (1:1 identical offsets and IDs).
 */
public final class Host17Abi {
    private Host17Abi() {}

    public static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;

    public static final int MAGIC = 0x4D525731;
    public static final int CHUNK_BUF_MAGIC = 0x4D43484B;
    public static final int ABI_VERSION = 1;
    public static final int ALIGNMENT = 128;
    public static final int HOST_FRAME_BYTES = 4096;
    public static final int CHUNK_BUF_BYTES = 262144;
    public static final int EVENT_RING_BYTES = 65536;
    public static final int CMD_RING_BYTES = 65536;
    public static final int PACKET_ARENA_BYTES = 262144;
    public static final int MC_1_7_10 = 10710;
    public static final int BAKE_ICON_CAP = 256;
    public static final int MAX_ABI_STR_BYTES = 1048576;
    public static final int MAX_CLOT_SLOTS = 16;
    public static final int FACE_NONE = 0xFF;

    // Host flags (WAVE5_MASTER_ABI 2.2)
    public static final int HOST_FLAG_HEADLESS = 1 << 0;
    public static final int HOST_FLAG_AGENT = 1 << 1;
    public static final int HOST_FLAG_SPLASH_DONE = 1 << 2;
    public static final int HOST_FLAG_SERVER = 1 << 3;
    public static final int HOST_FLAG_MACOS = 1 << 4;
    public static final int HOST_FLAG_CORE_GL = 1 << 5;
    public static final int HOST_FLAG_REDUCED_MOTION = 1 << 6;
    public static final int HOST_FLAG_HIGH_CONTRAST = 1 << 7;

    // Out flags (0..11)
    public static final int OUT_CANCEL_EVENT = 1 << 0;
    public static final int OUT_GRAB_CURSOR = 1 << 1;
    public static final int OUT_UNGRAB_CURSOR = 1 << 2;
    public static final int OUT_DIRTY_CHUNKS = 1 << 3;
    public static final int OUT_SCREENSHOT_READY = 1 << 4;
    public static final int OUT_QUIT = 1 << 5;
    public static final int OUT_CAMERA_OVERRIDE = 1 << 6;
    public static final int OUT_BAKE_ICONS = 1 << 7;
    public static final int OUT_MOVEMENT_OVERRIDE = 1 << 8;
    public static final int OUT_BREAK_SPEED_OVERRIDE = 1 << 9;
    public static final int OUT_SET_ANGLES = 1 << 10;
    public static final int OUT_CANCEL_INTERACT = 1 << 11;

    // Interaction modifier flags (HF_INTERACT_FLAGS)
    public static final int INTERACT_FLAG_SNEAKING = 1 << 0;
    public static final int INTERACT_FLAG_OFFHAND = 1 << 1;

    // Movement override flags (HF_OUT_MOVE_FLAGS)
    public static final int MOVE_ALLOW_FLIGHT = 1 << 0;
    public static final int MOVE_FLYING = 1 << 1;
    public static final int MOVE_SET_THRUST = 1 << 2;
    public static final int MOVE_NO_FALL_DAMAGE = 1 << 3;
    public static final int MOVE_FORWARD = 1 << 4;
    public static final int MOVE_BACK = 1 << 5;
    public static final int MOVE_LEFT = 1 << 6;
    public static final int MOVE_RIGHT = 1 << 7;
    public static final int MOVE_JUMP = 1 << 8;
    public static final int MOVE_SNEAK = 1 << 9;
    public static final int MOVE_SPRINT = 1 << 10;
    public static final int MOVE_ATTACK = 1 << 11;
    public static final int MOVE_USE = 1 << 12;
    public static final int MOVE_SET_ANGLES = 1 << 13;

    // Control Granule 0 (0x000..0x07F)
    public static final int OFF_MAGIC = 0x000;
    public static final int OFF_ABI_VERSION = 0x004;
    public static final int OFF_MC_VERSION_ID = 0x008;
    public static final int OFF_HOST_FLAGS = 0x00C;
    public static final int OFF_ACTIVE_HOOKS_MASK = 0x010;
    public static final int OFF_OUT_FLAGS = 0x018;
    public static final int OFF_TRAP_COUNT = 0x01C;
    public static final int OFF_FRAME_INDEX = 0x020;
    public static final int OFF_SERVER_TICK = 0x028;
    public static final int OFF_WALL_TIME_NS = 0x030;
    public static final int OFF_DT_SEC = 0x038;
    public static final int OFF_PARTIAL_TICK = 0x03C;
    public static final int OFF_FB_WIDTH = 0x040;
    public static final int OFF_FB_HEIGHT = 0x044;
    public static final int OFF_WIN_WIDTH = 0x048;
    public static final int OFF_WIN_HEIGHT = 0x04C;
    public static final int OFF_GUI_SCALE = 0x050;
    public static final int OFF_FOV_DEG = 0x054;
    public static final int OFF_MAIN_FBO_ID = 0x058;
    public static final int OFF_MAIN_COLOR_TEX = 0x05C;
    public static final int OFF_MAIN_DEPTH_TEX = 0x060;
    public static final int OFF_DEPTH_IS_RBO = 0x064;
    public static final int OFF_EVENT_RING_ADDR = 0x068;
    public static final int OFF_CMD_RING_ADDR = 0x070;
    public static final int OFF_PACKET_ARENA_ADDR = 0x078;

    // Control Granule 1 (0x080..0x0FF)
    public static final int HF_GBUFFER_FBO = 0x080;
    public static final int HF_COLORTEX0 = 0x084;
    public static final int HF_COLORTEX1 = 0x088;
    public static final int HF_COLORTEX2 = 0x08C;
    public static final int HF_DEPTHTEX1 = 0x090;
    public static final int HF_SHADOW_FBO = 0x094;
    public static final int HF_SHADOW_TEX = 0x098;
    public static final int HF_HDR_COPY_TEX = 0x09C;
    public static final int OFF_ACTIVE_PACK_IDX = 0x0A0;
    public static final int OFF_DRAWER_OPEN = 0x0A4;
    public static final int HF_ITEM_SHEET_TEX = 0x0A8;
    public static final int HF_ITEM_SHEET_GEN = 0x0AC;
    public static final int HF_LIGHTMAP_TEX_ID = 0x0B0;
    public static final int HF_TERRAIN_ATLAS_TEX = 0x0B4;
    public static final int HF_MC_CONTAINER_RECT = 0x0B8;
    public static final int HF_MAIN_CHUNK_BUF_ADDR = 0x0C8;
    public static final int HF_BAKE_ICON_COUNT = 0x0D0;
    public static final int HF_BAKE_ICON_CAP = 0x0D2;
    public static final int HF_CFG_GENERATION = 0x0D4;
    public static final int HF_HELD_ITEM_HASH = 0x0D8;
    public static final int HF_HELD_ITEM_COUNT = 0x0E0;
    public static final int HF_CLICKED_FACE = 0x0E4;
    public static final int HF_PLAYER_INV_ADDR = 0x0E8;
    public static final int HF_PLAYER_INV_GEN = 0x0F0;
    public static final int HF_INTERACT_FLAGS = 0x0F4;

    // World, Player & Input Snapshot (0x100..0x1FF)
    public static final int OFF_CAM_POS = 0x100;
    public static final int OFF_PREV_CAM_POS = 0x118;
    public static final int OFF_CAM_YAW = 0x130;
    public static final int OFF_CAM_PITCH = 0x134;
    public static final int OFF_CAM_ROLL = 0x138;
    public static final int OFF_SUN_ANGLE_RAD = 0x13C;
    public static final int OFF_WORLD_TIME_TICKS = 0x140;
    public static final int OFF_RAIN_STRENGTH = 0x148;
    public static final int OFF_THUNDER_STRENGTH = 0x14C;
    public static final int OFF_DIMENSION_ID = 0x150;
    public static final int OFF_EYE_IN_WATER = 0x154;
    public static final int OFF_EYE_BLOCK_LIGHT = 0x158;
    public static final int OFF_EYE_SKY_LIGHT = 0x15C;
    public static final int OFF_NIGHT_VISION = 0x160;
    public static final int OFF_HELD_LIGHT = 0x164;
    public static final int OFF_PLAYER_HEALTH = 0x168;
    public static final int OFF_PLAYER_FOOD = 0x16C;
    public static final int OFF_MOUSE_X = 0x170;
    public static final int OFF_MOUSE_Y = 0x174;
    public static final int OFF_SCROLL_DX = 0x178;
    public static final int OFF_SCROLL_DY = 0x17C;
    public static final int OFF_MOUSE_BUTTONS = 0x180;
    public static final int OFF_CURSOR_GRABBED = 0x184;
    public static final int OFF_MC_SCREEN_OPEN = 0x188;
    public static final int OFF_CHUNK_DIRTY = 0x18C;
    public static final int OFF_KEY_BITMAP = 0x190;
    public static final int OFF_PLAYER_BLOCK_POS = 0x1D0;
    public static final int OFF_TARGET_BLOCK_ID = 0x1DC;
    public static final int HF_LOCAL_PLAYER_ENTITY = 0x1E0;
    public static final int HF_TARGET_ENTITY_ID = 0x1E8;
    public static final int HF_TARGET_BLOCK_FACE = 0x1F0;
    public static final int HF_KEY_MODS_MASK = 0x1F1;
    public static final int HF_PERM_LEVEL = 0x1F2;

    // Matrices & Overrides (0x200..0x3FF)
    public static final int OFF_GBUFFER_MV = 0x200;
    public static final int OFF_GBUFFER_PROJ = 0x240;
    public static final int OFF_GBUFFER_MV_INV = 0x280;
    public static final int OFF_GBUFFER_PROJ_INV = 0x2C0;
    public static final int OFF_FRUSTUM_PLANES = 0x300;
    public static final int OFF_OUT_FOV_SCALE = 0x360;
    public static final int OFF_OUT_FREECAM_ACTIVE = 0x364;
    public static final int OFF_OUT_FREECAM_POS = 0x368;
    public static final int OFF_OUT_FREECAM_YAW_PITCH = 0x380;
    public static final int HF_OUT_MOVE_FLAGS = 0x388;
    public static final int HF_OUT_MOVE_FLY_SPEED = 0x38C;
    public static final int HF_OUT_MOVE_WALK_MULT = 0x390;
    public static final int HF_OUT_MOVE_STEP_H = 0x394;
    public static final int HF_OUT_MOVE_THRUST = 0x398;
    public static final int HF_OUT_MOVE_GRAV_MULT = 0x3A4;
    public static final int HF_OUT_BREAK_SPEED = 0x3B0;
    public static final int HF_HELD_SLOT_FLAGS = 0x3B4;
    public static final int HF_HELD_STACK = 0x3B8;
    public static final int HF_HELD_STACK_BYTES = 16;
    public static final int HF_OUT_FOG_RGBA = 0x3C8;

    // Telemetry (0x400..0x5FF)
    public static final int OFF_BOOT_US = 0x400;
    public static final int OFF_CLOT_MMAP_US = 0x408;
    public static final int OFF_DISPATCH_NS = 0x410;
    public static final int OFF_GPU_PASS_NS = 0x418;
    public static final int OFF_MOD_COUNT = 0x420;
    public static final int OFF_QUARANTINED_COUNT = 0x424;
    public static final int OFF_CLOCK_MODE = 0x428;
    public static final int OFF_STEP_REMAINING = 0x42C;
    public static final int OFF_VIRTUAL_TIME_NS = 0x430;
    public static final int OFF_CONTROL_PORT = 0x438;
    public static final int OFF_FPS_EWMA = 0x43C;

    // BloodUbo (0x600..0xCFF) & Scratch (0xD00..0xFFF)
    public static final int OFF_BLOOD_UBO = 0x600;
    public static final int BLOOD_UBO_BYTES = 1792;
    public static final int OFF_STATUS_LEN = 0xD00;
    public static final int OFF_STATUS_BUF = 0xD04;

    // .clot Directory Slots (0..15)
    public static final long SECT_ASSET_VFS = 4L;
    public static final long SECT_CLASS_PATCHES = 6L;
    public static final long SECT_CONTENT_DEFS = 10L;
    public static final long SECT_LOCALIZATION = 13L;

    // Rings
    public static final int RING_WRITE_OFF = 0;
    public static final int RING_READ_OFF = 128;
    public static final int RING_DATA_OFF = 256;
    public static final long EVENT_CAP = 4080L;
    public static final int EVENT_STRIDE = 16;
    public static final int CMD_DATA_BYTES = 65280;

    // Events
    public static final int EV_KEY = 1;
    public static final int EV_CHAR = 2;
    public static final int EV_MOUSE_BTN = 3;
    public static final int EV_SCROLL = 4;
    public static final int EV_BLOCK_BREAK = 5;
    public static final int EV_BLOCK_PLACE = 6;
    public static final int EV_PLAYER_JOIN = 7;
    public static final int EV_PLAYER_LEAVE = 8;
    public static final int EV_CHUNK_LOAD = 9;
    public static final int EV_CHUNK_UNLOAD = 10;
    public static final int EV_BLOCK_INTERACT = 11;
    public static final int EV_COMMAND_EXEC = 14;

    // Commands
    public static final int CMD_SET_BLOCK = 1;
    public static final int CMD_CHAT = 2;
    public static final int CMD_SOUND = 3;
    public static final int CMD_TELEPORT = 4;
    public static final int CMD_EXEC = 5;
    public static final int CMD_CURSOR = 6;
    public static final int CMD_BLOCK_BATCH = 8;
    public static final int CMD_OPEN_SCREEN = 11;
    public static final int CMD_DIRTY_CHUNK = 13;
    public static final int CMD_CLIPBOARD = 15;
    public static final int CMD_SELECT_HOTBAR = 25;
    public static final int CMD_WRAP = 0xFFFF;

    // Queries
    public static final long QUERY_CLASS_PATCH = 4L;
    public static final long QUERY_ASSET_BYTES = 5L;
    public static final long QUERY_CLOT_SECTION = 7L;
    public static final long QUERY_ASSET_LIST = 9L;

    // Hooks (1L << bit)
    public static final long HOOK_INIT = 1L << 0;
    public static final long HOOK_SHUTDOWN = 1L << 1;
    public static final long HOOK_CLIENT_TICK = 1L << 2;
    public static final long HOOK_SERVER_TICK = 1L << 3;
    public static final long HOOK_FRAME_BEGIN = 1L << 4;
    public static final long HOOK_WORLD_POST = 1L << 5;
    public static final long HOOK_HUD_2D = 1L << 6;
    public static final long HOOK_FRAME_END = 1L << 7;
    public static final long HOOK_INPUT = 1L << 8;
    public static final long HOOK_RESIZE = 1L << 9;
    public static final long HOOK_PLAYER_JOIN = 1L << 11;
    public static final long HOOK_PLAYER_LEAVE = 1L << 12;
    public static final long HOOK_NET_C2S = 1L << 13;
    public static final long HOOK_WORLD_GBUFFER = 1L << 16;
    public static final long HOOK_REGISTER_CONTENT = 1L << 19;
    public static final long HOOK_BLOCK_PLACE = 1L << 20;
    public static final long HOOK_BLOCK_BREAK = 1L << 21;
    public static final long HOOK_BLOCK_INTERACT = 1L << 22;
    public static final long HOOK_CHUNK_LOAD = 1L << 23;
    public static final long HOOK_CHUNK_UNLOAD = 1L << 24;
    public static final long HOOK_WORLD_LOAD = 1L << 25;
    public static final long HOOK_WORLD_SAVE = 1L << 26;
    public static final long HOOK_WORLD_RENDER_INSTANCED = 1L << 27;
    public static final long HOOK_COMMAND_EXEC = 1L << 39;

    public static long packBlockPos(int x, int y, int z) {
        return ((x & 0x3FFFFFFL) << 38) | ((z & 0x3FFFFFFL) << 12) | (y & 0xFFFL);
    }

    public static int unpackX(long p) {
        return (int) (p >> 38);
    }

    public static int unpackZ(long p) {
        return (int) ((p << 26) >> 38);
    }

    public static int unpackY(long p) {
        return (int) ((p << 52) >> 52);
    }

    public static int encodeDimId(String dim) {
        if (dim == null || "minecraft:overworld".equals(dim)) {
            return 0;
        }
        if ("minecraft:the_nether".equals(dim)) {
            return -1;
        }
        if ("minecraft:the_end".equals(dim)) {
            return 1;
        }
        return (int) xxh64(dim);
    }

    private static final long P1 = 0x9E3779B185EBCA87L;
    private static final long P2 = 0xC2B2AE3D27D4EB4FL;
    private static final long P3 = 0x165667B19E3779F9L;
    private static final long P4 = 0x85EBCA77C2B2AE63L;
    private static final long P5 = 0x27D4EB2F165667C5L;

    public static long xxh64(String s) {
        return xxh64(s.getBytes(StandardCharsets.UTF_8), 0L);
    }

    public static long xxh64(byte[] d, long seed) {
        int len = d.length;
        int i = 0;
        long h;
        if (len >= 32) {
            long v1 = seed + P1 + P2;
            long v2 = seed + P2;
            long v3 = seed;
            long v4 = seed - P1;
            int lim = len - 32;
            do {
                v1 = round(v1, le64(d, i));
                i += 8;
                v2 = round(v2, le64(d, i));
                i += 8;
                v3 = round(v3, le64(d, i));
                i += 8;
                v4 = round(v4, le64(d, i));
                i += 8;
            } while (i <= lim);
            h = Long.rotateLeft(v1, 1) + Long.rotateLeft(v2, 7)
                + Long.rotateLeft(v3, 12) + Long.rotateLeft(v4, 18);
            h = mergeRound(h, v1);
            h = mergeRound(h, v2);
            h = mergeRound(h, v3);
            h = mergeRound(h, v4);
        } else {
            h = seed + P5;
        }
        h += len;
        while (i + 8 <= len) {
            h = Long.rotateLeft(h ^ round(0L, le64(d, i)), 27) * P1 + P4;
            i += 8;
        }
        while (i + 4 <= len) {
            h = Long.rotateLeft(h ^ ((le32(d, i) & 0xFFFFFFFFL) * P1), 23) * P2 + P3;
            i += 4;
        }
        while (i < len) {
            h = Long.rotateLeft(h ^ ((d[i++] & 0xFFL) * P5), 11) * P1;
        }
        h = (h ^ (h >>> 33)) * P2;
        h = (h ^ (h >>> 29)) * P3;
        return h ^ (h >>> 32);
    }

    private static long round(long acc, long in) {
        return Long.rotateLeft(acc + in * P2, 31) * P1;
    }

    private static long mergeRound(long acc, long val) {
        return (acc ^ round(0L, val)) * P1 + P4;
    }

    public static int le16(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8);
    }

    public static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    public static long le64(byte[] d, int i) {
        return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32);
    }

    public static String trimNull(String s) {
        int z = s.indexOf('\0');
        return z >= 0 ? s.substring(0, z) : s;
    }
}
