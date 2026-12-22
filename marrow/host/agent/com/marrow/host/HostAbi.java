package com.marrow.host;

import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class HostAbi {
    private HostAbi() {}

    public static final int MAGIC = 0x4D525731, ABI_VERSION = 1;
    public static final long ALIGNMENT = 128L, HOST_FRAME_BYTES = 4096L;
    public static final long EVENT_RING_BYTES = 65536L, CMD_RING_BYTES = 65536L, PACKET_ARENA_BYTES = 262144L;
    public static final int MC_1_7_10 = 10710, MC_1_21_1 = 12101, MC_26_1_2 = 260102, TAG_1_21_1_VANILLA = -12101;
    public static final int HOST_HEADLESS = 1, HOST_AGENT = 2, HOST_SODIUM = 4, HOST_SERVER = 8, HOST_MACOS = 16, HOST_CORE_GL = 32;
    public static final int OUT_CANCEL_EVENT = 1, OUT_GRAB_CURSOR = 2, OUT_UNGRAB_CURSOR = 4, OUT_DIRTY_CHUNKS = 8;
    public static final int OUT_SCREENSHOT_READY = 16, OUT_QUIT = 32, OUT_CAMERA_OVERRIDE = 64;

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
    public static final long OFF_SODIUM_GBUFFER_FBO = 0x080L, OFF_SODIUM_COLORTEX0 = 0x084L, OFF_SODIUM_COLORTEX1 = 0x088L, OFF_SODIUM_COLORTEX2 = 0x08CL;
    public static final long OFF_SODIUM_DEPTHTEX1 = 0x090L, OFF_SODIUM_SHADOW_FBO = 0x094L, OFF_SODIUM_SHADOW_TEX = 0x098L, OFF_SODIUM_HDR_COPY_TEX = 0x09CL;
    public static final long OFF_ACTIVE_PACK_IDX = 0x0A0L, OFF_DRAWER_OPEN = 0x0A4L;

    // World, Player & Input Snapshot (0x100..0x1FF)
    public static final long OFF_CAM_POS = 0x100L, OFF_PREV_CAM_POS = 0x118L;
    public static final long OFF_CAM_YAW = 0x130L, OFF_CAM_PITCH = 0x134L, OFF_CAM_ROLL = 0x138L, OFF_SUN_ANGLE_RAD = 0x13CL;
    public static final long OFF_WORLD_TIME_TICKS = 0x140L, OFF_RAIN_STRENGTH = 0x148L, OFF_THUNDER_STRENGTH = 0x14CL;
    public static final long OFF_DIMENSION_ID = 0x150L, OFF_EYE_IN_WATER = 0x154L, OFF_EYE_BLOCK_LIGHT = 0x158L, OFF_EYE_SKY_LIGHT = 0x15CL;
    public static final long OFF_NIGHT_VISION = 0x160L, OFF_HELD_LIGHT = 0x164L, OFF_PLAYER_HEALTH = 0x168L, OFF_PLAYER_FOOD = 0x16CL;
    public static final long OFF_MOUSE_X = 0x170L, OFF_MOUSE_Y = 0x174L, OFF_SCROLL_DX = 0x178L, OFF_SCROLL_DY = 0x17CL;
    public static final long OFF_MOUSE_BUTTONS = 0x180L, OFF_CURSOR_GRABBED = 0x184L, OFF_MC_SCREEN_OPEN = 0x188L, OFF_CHUNK_DIRTY = 0x18CL;
    public static final long OFF_KEY_BITMAP = 0x190L, OFF_PLAYER_BLOCK_POS = 0x1D0L, OFF_TARGET_BLOCK_ID = 0x1DCL;

    // Matrices & Camera Overrides (0x200..0x3FF)
    public static final long OFF_GBUFFER_MV = 0x200L, OFF_GBUFFER_PROJ = 0x240L, OFF_GBUFFER_MV_INV = 0x280L, OFF_GBUFFER_PROJ_INV = 0x2C0L;
    public static final long OFF_FRUSTUM_PLANES = 0x300L, OFF_OUT_FOV_SCALE = 0x360L, OFF_OUT_FREECAM_ACTIVE = 0x364L;
    public static final long OFF_OUT_FREECAM_POS = 0x368L, OFF_OUT_FREECAM_YAW_PITCH = 0x380L;

    // Telemetry & Control (0x400..0x5FF), BloodUbo (0x600..0xCFF), Scratch (0xD00..0xFFF)
    public static final long OFF_BOOT_US = 0x400L, OFF_CLOT_MMAP_US = 0x408L, OFF_DISPATCH_NS = 0x410L, OFF_GPU_PASS_NS = 0x418L;
    public static final long OFF_MOD_COUNT = 0x420L, OFF_QUARANTINED_COUNT = 0x424L, OFF_CLOCK_MODE = 0x428L, OFF_STEP_REMAINING = 0x42CL;
    public static final long OFF_VIRTUAL_TIME_NS = 0x430L, OFF_CONTROL_PORT = 0x438L, OFF_FPS_EWMA = 0x43CL, OFF_PER_MOD_US_TOP32 = 0x440L;
    public static final long OFF_BLOOD_UBO = 0x600L, BLOOD_UBO_BYTES = 1792L, OFF_STATUS_LEN = 0xD00L, OFF_STATUS_BUF = 0xD04L;

    // Rings & Event/Cmd/Query/Hook IDs
    public static final long RING_WRITE_OFF = 0L, RING_READ_OFF = 128L, RING_DATA_OFF = 256L;
    public static final long EVENT_CAP = 4080L, EVENT_STRIDE = 16L, CMD_DATA_BYTES = 65280L;
    public static final int EV_KEY = 1, EV_CHAR = 2, EV_MOUSE_BTN = 3, EV_SCROLL = 4;
    public static final int EV_BLOCK_BREAK = 5, EV_BLOCK_PLACE = 6, EV_PLAYER_JOIN = 7, EV_PLAYER_LEAVE = 8, EV_CHUNK_LOAD = 9;
    public static final int CMD_SET_BLOCK = 1, CMD_CHAT = 2, CMD_SOUND = 3, CMD_TELEPORT = 4;
    public static final int CMD_EXEC = 5, CMD_CURSOR = 6, CMD_NET_SEND = 7, CMD_WRAP = 0xFFFF;
    public static final long QUERY_BOOT_US = 1L, QUERY_LAST_ERROR = 2L, QUERY_MOD_LIST_JSON = 3L;
    public static final long QUERY_CLASS_PATCH = 4L, QUERY_ASSET_BYTES = 5L, QUERY_UI_TREE_JSON = 6L;
    public static final long HOOK_INIT = 1L << 0, HOOK_SHUTDOWN = 1L << 1, HOOK_CLIENT_TICK = 1L << 2, HOOK_SERVER_TICK = 1L << 3;
    public static final long HOOK_FRAME_BEGIN = 1L << 4, HOOK_WORLD_POST = 1L << 5, HOOK_HUD_2D = 1L << 6, HOOK_FRAME_END = 1L << 7;
    public static final long HOOK_INPUT = 1L << 8, HOOK_RESIZE = 1L << 9, HOOK_CHUNK_GEN = 1L << 10, HOOK_PLAYER_JOIN = 1L << 11;
    public static final long HOOK_PLAYER_LEAVE = 1L << 12, HOOK_NET_C2S = 1L << 13, HOOK_NET_S2C = 1L << 14;
    public static final long HOOK_SODIUM_SHADOW = 1L << 15, HOOK_SODIUM_GBUFFER = 1L << 16, HOOK_SODIUM_DEFERRED = 1L << 17, HOOK_SODIUM_WATER = 1L << 18;

    public static final ValueLayout.OfShort SHORT_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfInt INT_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfLong LONG_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfFloat FLOAT_LE = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    public static final ValueLayout.OfDouble DOUBLE_LE = ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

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
    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF) | ((d[i + 1] & 0xFF) << 8) | ((d[i + 2] & 0xFF) << 16) | ((d[i + 3] & 0xFF) << 24);
    }
    private static long le64(byte[] d, int i) { return (le32(d, i) & 0xFFFFFFFFL) | ((le32(d, i + 4) & 0xFFFFFFFFL) << 32); }
}