package com.marrow.hostcore;

import java.util.Objects;

/**
 * Decodes {@code CMD_SOUND} and {@code CMD_PLAY_SOUND_OGG} binary payloads into
 * a bounded 256-entry FIFO queue for client-thread dispatch through a pluggable
 * {@link SoundPlayer} callback.
 *
 * <p>Wire format (32 bytes little-endian, matching
 * {@code packages/core/wire/abi_schema.blood}):
 * {@code sound_hash:u64 (0), voice_id:u64 (8), x:f32 (16), y:f32 (20),
 * z:f32 (24), vol_q8:u16 (28), pitch_q8:u16 (30)}. {@code CmdHeader.flags} uses
 * bits {@code 0..3} for {@code SOUND_LOOP}, {@code SOUND_UPDATE},
 * {@code SOUND_STOP}, and {@code SOUND_UI_2D} (relative/2D), and bits
 * {@code 4..7} for the Minecraft sound category ({@code 0..9}, clamped).
 *
 * <p>Pure Java 8 with zero external dependencies.
 */
public final class SoundCommandQueue {

    // Command opcodes and fixed payload size (packages/core/wire/abi_schema.blood).
    public static final int CMD_SOUND = 3;
    public static final int CMD_PLAY_SOUND_OGG = 32;
    public static final int CMD_SOUND_BYTES = 32;

    // CmdHeader.flags bits (packages/core/wire/lib.blood).
    public static final int SOUND_LOOP = 1 << 0;
    public static final int SOUND_UPDATE = 1 << 1;
    public static final int SOUND_STOP = 1 << 2;
    public static final int SOUND_UI_2D = 1 << 3;
    public static final int SOUND_RELATIVE = SOUND_UI_2D;

    // Upper nibble (bits 4..7) carries sound category 0..9 (defaults to 0 = master).
    public static final int SOUND_CATEGORY_SHIFT = 4;
    public static final int SOUND_CATEGORY_MASK = 0x0F;

    // Minecraft SoundSource / SoundCategory ordinals (0..9).
    public static final int CATEGORY_MASTER = 0;
    public static final int CATEGORY_MUSIC = 1;
    public static final int CATEGORY_RECORDS = 2;
    public static final int CATEGORY_WEATHER = 3;
    public static final int CATEGORY_BLOCKS = 4;
    public static final int CATEGORY_HOSTILE = 5;
    public static final int CATEGORY_NEUTRAL = 6;
    public static final int CATEGORY_PLAYERS = 7;
    public static final int CATEGORY_AMBIENT = 8;
    public static final int CATEGORY_VOICE = 9;
    public static final int MIN_CATEGORY = 0;
    public static final int MAX_CATEGORY = 9;

    // Output clamps for decoded Q8.8 gain and pitch values.
    public static final float MIN_VOLUME = 0.0f;
    public static final float MAX_VOLUME = 4.0f;
    public static final float MIN_PITCH = 0.25f;
    public static final float MAX_PITCH = 4.0f;

    // Bounded power-of-two FIFO capacity.
    public static final int CAPACITY = 256;
    private static final int CAPACITY_MASK = CAPACITY - 1;

    /** Callback invoked on the client thread for each drained sound command. */
    @FunctionalInterface
    public interface SoundPlayer {
        /** Plays, updates, or stops the validated sound command. */
        void play(SoundCommand command);
    }

    /** Immutable decoded and clamped sound command ready for client playback. */
    public static final class SoundCommand {
        /** Command opcode ({@link #CMD_SOUND} or {@link #CMD_PLAY_SOUND_OGG}). */
        public final int opcode;
        /** Raw unsigned 16-bit {@code CmdHeader.flags}. */
        public final int flags;
        /** {@code xxh64} sound event hash (or OGG asset hash when {@link #oggAsset} is true). */
        public final long soundHash;
        /** Voice identifier ({@code 0} for one-shot sounds or stop-all with {@link #stop}). */
        public final long voiceId;
        /** Sound category index clamped to {@code [0, 9]}. */
        public final int category;
        /** Finite world-space X coordinate. */
        public final float x;
        /** Finite world-space Y coordinate. */
        public final float y;
        /** Finite world-space Z coordinate. */
        public final float z;
        /** Playback gain clamped to {@code [0.0, 4.0]}. */
        public final float volume;
        /** Playback pitch multiplier clamped to {@code [0.25, 4.0]}. */
        public final float pitch;
        /** True when {@link #SOUND_UI_2D} / {@link #SOUND_RELATIVE} is set. */
        public final boolean relative;
        /** True when {@link #SOUND_LOOP} is set. */
        public final boolean loop;
        /** True when {@link #SOUND_UPDATE} is set. */
        public final boolean update;
        /** True when {@link #SOUND_STOP} is set. */
        public final boolean stop;
        /** True when opcode is {@link #CMD_PLAY_SOUND_OGG}. */
        public final boolean oggAsset;

        /** Creates an immutable sound command value. */
        public SoundCommand(
                int opcode,
                int flags,
                long soundHash,
                long voiceId,
                int category,
                float x,
                float y,
                float z,
                float volume,
                float pitch,
                boolean relative,
                boolean loop,
                boolean update,
                boolean stop) {
            this.opcode = opcode;
            this.flags = flags & 0xFFFF;
            this.soundHash = soundHash;
            this.voiceId = voiceId;
            this.category = category;
            this.x = x;
            this.y = y;
            this.z = z;
            this.volume = volume;
            this.pitch = pitch;
            this.relative = relative;
            this.loop = loop;
            this.update = update;
            this.stop = stop;
            this.oggAsset = (opcode == CMD_PLAY_SOUND_OGG);
        }

        /** Returns {@code true} when this command stops every active voice. */
        public boolean isStopAll() {
            return stop && voiceId == 0L;
        }

        /** Returns {@code true} when this command plays a non-looping one-shot sound. */
        public boolean isOneShot() {
            return !stop && !loop && !update;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof SoundCommand)) {
                return false;
            }
            SoundCommand other = (SoundCommand) obj;
            return opcode == other.opcode
                    && flags == other.flags
                    && soundHash == other.soundHash
                    && voiceId == other.voiceId
                    && category == other.category
                    && Float.floatToIntBits(x) == Float.floatToIntBits(other.x)
                    && Float.floatToIntBits(y) == Float.floatToIntBits(other.y)
                    && Float.floatToIntBits(z) == Float.floatToIntBits(other.z)
                    && Float.floatToIntBits(volume) == Float.floatToIntBits(other.volume)
                    && Float.floatToIntBits(pitch) == Float.floatToIntBits(other.pitch)
                    && relative == other.relative
                    && loop == other.loop
                    && update == other.update
                    && stop == other.stop;
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    Integer.valueOf(opcode),
                    Integer.valueOf(flags),
                    Long.valueOf(soundHash),
                    Long.valueOf(voiceId),
                    Integer.valueOf(category),
                    Float.valueOf(x),
                    Float.valueOf(y),
                    Float.valueOf(z),
                    Float.valueOf(volume),
                    Float.valueOf(pitch),
                    Boolean.valueOf(relative),
                    Boolean.valueOf(loop),
                    Boolean.valueOf(update),
                    Boolean.valueOf(stop));
        }

        @Override
        public String toString() {
            return "SoundCommand{op=" + opcode
                    + ", hash=0x" + Long.toHexString(soundHash)
                    + ", voice=" + voiceId
                    + ", cat=" + categoryName(category)
                    + ", pos=(" + x + ", " + y + ", " + z + ")"
                    + ", vol=" + volume
                    + ", pitch=" + pitch
                    + ", rel=" + relative
                    + ", loop=" + loop
                    + ", upd=" + update
                    + ", stop=" + stop + "}";
        }
    }

    private final Object lock = new Object();
    private final SoundCommand[] ring = new SoundCommand[CAPACITY];
    private int head;
    private int tail;
    private int size;
    private long droppedCount;
    private long rejectedCount;
    private long dispatchedCount;

    /** Creates an empty bounded 256-entry sound command queue. */
    public SoundCommandQueue() {
    }

    /**
     * Decodes and enqueues a {@code CMD_SOUND} or {@code CMD_PLAY_SOUND_OGG}
     * payload. Returns {@code false} when the command is invalid (counted in
     * {@link #getRejectedCount()}) or the queue is full (counted in
     * {@link #getDroppedCount()}).
     */
    public boolean enqueue(int opcode, int flags, byte[] payload) {
        if (payload == null) {
            synchronized (lock) {
                rejectedCount++;
            }
            return false;
        }
        return enqueue(opcode, flags, payload, 0, payload.length);
    }

    /** Decodes and enqueues a sound command slice at {@code [offset, offset + length)}. */
    public boolean enqueue(int opcode, int flags, byte[] payload, int offset, int length) {
        SoundCommand cmd = decode(opcode, flags, payload, offset, length);
        if (cmd == null) {
            synchronized (lock) {
                rejectedCount++;
            }
            return false;
        }
        synchronized (lock) {
            if (size == CAPACITY) {
                droppedCount++;
                return false;
            }
            ring[tail] = cmd;
            tail = (tail + 1) & CAPACITY_MASK;
            size++;
            return true;
        }
    }

    /**
     * Drains up to {@link #CAPACITY} pending commands in FIFO order on the
     * calling (client) thread without holding the queue lock during playback.
     */
    public int drain(SoundPlayer player) {
        return drain(player, CAPACITY);
    }

    /**
     * Drains up to {@code maxCount} pending commands in FIFO order on the
     * calling (client) thread. Any runtime exception thrown by {@code player}
     * propagates without losing subsequent queued entries.
     */
    public int drain(SoundPlayer player, int maxCount) {
        if (player == null) {
            throw new IllegalArgumentException("player must not be null");
        }
        if (maxCount < 0) {
            throw new IllegalArgumentException("maxCount must not be negative");
        }
        if (maxCount == 0) {
            return 0;
        }
        int dispatched = 0;
        try {
            for (int i = 0; i < maxCount; i++) {
                SoundCommand cmd;
                synchronized (lock) {
                    if (size == 0) {
                        break;
                    }
                    cmd = ring[head];
                    ring[head] = null;
                    head = (head + 1) & CAPACITY_MASK;
                    size--;
                }
                player.play(cmd);
                dispatched++;
            }
        } finally {
            if (dispatched > 0) {
                synchronized (lock) {
                    dispatchedCount += dispatched;
                }
            }
        }
        return dispatched;
    }

    /** Removes all pending queued commands without resetting lifetime counters. */
    public void clear() {
        synchronized (lock) {
            while (size > 0) {
                ring[head] = null;
                head = (head + 1) & CAPACITY_MASK;
                size--;
            }
            head = 0;
            tail = 0;
        }
    }

    /** Returns the fixed FIFO capacity ({@value #CAPACITY}). */
    public int capacity() {
        return CAPACITY;
    }

    /** Returns the number of queued commands waiting for dispatch. */
    public int size() {
        synchronized (lock) {
            return size;
        }
    }

    /** Returns {@code true} when no commands are queued. */
    public boolean isEmpty() {
        return size() == 0;
    }

    /** Returns {@code true} when {@link #CAPACITY} commands are queued. */
    public boolean isFull() {
        return size() == CAPACITY;
    }

    /** Returns the total number of valid commands dropped due to a full queue. */
    public long getDroppedCount() {
        synchronized (lock) {
            return droppedCount;
        }
    }

    /** Returns the total number of malformed commands rejected during decode. */
    public long getRejectedCount() {
        synchronized (lock) {
            return rejectedCount;
        }
    }

    /** Returns the total number of commands successfully dispatched to a player. */
    public long getDispatchedCount() {
        synchronized (lock) {
            return dispatchedCount;
        }
    }

    /**
     * Decodes one 32-byte {@code CMD_SOUND} or {@code CMD_PLAY_SOUND_OGG}
     * payload. Returns {@code null} when the opcode is unsupported, the slice
     * is shorter than 32 bytes, or a non-stop command carries non-finite
     * {@code x/y/z} coordinates.
     */
    public static SoundCommand decode(int opcode, int flags, byte[] payload, int offset, int length) {
        if (opcode != CMD_SOUND && opcode != CMD_PLAY_SOUND_OGG) {
            return null;
        }
        if (payload == null
                || offset < 0
                || length < CMD_SOUND_BYTES
                || offset > payload.length - length) {
            return null;
        }
        int u16Flags = flags & 0xFFFF;
        boolean loop = (u16Flags & SOUND_LOOP) != 0;
        boolean update = (u16Flags & SOUND_UPDATE) != 0;
        boolean stop = (u16Flags & SOUND_STOP) != 0;
        boolean relative = (u16Flags & SOUND_RELATIVE) != 0;
        int category = clampCategory((u16Flags >>> SOUND_CATEGORY_SHIFT) & SOUND_CATEGORY_MASK);

        long soundHash = getLongLe(payload, offset);
        long voiceId = getLongLe(payload, offset + 8);
        float x = getFloatLe(payload, offset + 16);
        float y = getFloatLe(payload, offset + 20);
        float z = getFloatLe(payload, offset + 24);
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
            if (!stop) {
                return null;
            }
            x = Float.isFinite(x) ? x : 0.0f;
            y = Float.isFinite(y) ? y : 0.0f;
            z = Float.isFinite(z) ? z : 0.0f;
        }

        int volQ8 = getUnsignedShortLe(payload, offset + 28);
        int pitchQ8 = getUnsignedShortLe(payload, offset + 30);
        float volume = clamp((float) volQ8 / 256.0f, MIN_VOLUME, MAX_VOLUME);
        float pitch = clamp((float) pitchQ8 / 256.0f, MIN_PITCH, MAX_PITCH);

        return new SoundCommand(
                opcode,
                u16Flags,
                soundHash,
                voiceId,
                category,
                x,
                y,
                z,
                volume,
                pitch,
                relative,
                loop,
                update,
                stop);
    }

    /** Packs sound control bits and a clamped {@code 0..9} category into {@code CmdHeader.flags}. */
    public static int packFlags(
            boolean loop,
            boolean update,
            boolean stop,
            boolean relative,
            int category) {
        int flags = 0;
        if (loop) {
            flags |= SOUND_LOOP;
        }
        if (update) {
            flags |= SOUND_UPDATE;
        }
        if (stop) {
            flags |= SOUND_STOP;
        }
        if (relative) {
            flags |= SOUND_RELATIVE;
        }
        flags |= (clampCategory(category) & SOUND_CATEGORY_MASK) << SOUND_CATEGORY_SHIFT;
        return flags;
    }

    /**
     * Encodes a 32-byte little-endian {@code CMD_SOUND} /
     * {@code CMD_PLAY_SOUND_OGG} payload using unsigned Q8.8 encoding matching
     * {@code rt_q8_u16} in {@code packages/runtime/world.blood}.
     */
    public static void encodePayload(
            long soundHash,
            long voiceId,
            float x,
            float y,
            float z,
            float volume,
            float pitch,
            byte[] out,
            int offset) {
        if (out == null) {
            throw new IllegalArgumentException("out must not be null");
        }
        if (offset < 0 || offset > out.length - CMD_SOUND_BYTES) {
            throw new IllegalArgumentException("out must hold at least 32 bytes at offset");
        }
        putLongLe(out, offset, soundHash);
        putLongLe(out, offset + 8, voiceId);
        putIntLe(out, offset + 16, Float.floatToRawIntBits(x));
        putIntLe(out, offset + 20, Float.floatToRawIntBits(y));
        putIntLe(out, offset + 24, Float.floatToRawIntBits(z));
        putShortLe(out, offset + 28, toUnsignedQ8(volume));
        putShortLe(out, offset + 30, toUnsignedQ8(pitch));
    }

    /** Encodes a non-negative float to unsigned Q8.8 fixed point ({@code 0..65535}). */
    public static int toUnsignedQ8(float value) {
        if (!Float.isFinite(value) || value <= 0.0f) {
            return 0;
        }
        double scaled = Math.floor((double) value * 256.0 + 0.5);
        if (scaled >= 65535.0) {
            return 65535;
        }
        return (int) scaled;
    }

    /** Clamps a sound category ordinal to {@code [0, 9]}. */
    public static int clampCategory(int category) {
        if (category < MIN_CATEGORY) {
            return MIN_CATEGORY;
        }
        if (category > MAX_CATEGORY) {
            return MAX_CATEGORY;
        }
        return category;
    }

    /** Returns the canonical lowercase Minecraft name for a clamped category ordinal. */
    public static String categoryName(int category) {
        switch (clampCategory(category)) {
            case CATEGORY_MUSIC:
                return "music";
            case CATEGORY_RECORDS:
                return "records";
            case CATEGORY_WEATHER:
                return "weather";
            case CATEGORY_BLOCKS:
                return "blocks";
            case CATEGORY_HOSTILE:
                return "hostile";
            case CATEGORY_NEUTRAL:
                return "neutral";
            case CATEGORY_PLAYERS:
                return "players";
            case CATEGORY_AMBIENT:
                return "ambient";
            case CATEGORY_VOICE:
                return "voice";
            case CATEGORY_MASTER:
            default:
                return "master";
        }
    }

    private static float clamp(float value, float min, float max) {
        if (value < min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private static int getUnsignedShortLe(byte[] buf, int offset) {
        return (buf[offset] & 0xFF) | ((buf[offset + 1] & 0xFF) << 8);
    }

    private static int getIntLe(byte[] buf, int offset) {
        return (buf[offset] & 0xFF)
                | ((buf[offset + 1] & 0xFF) << 8)
                | ((buf[offset + 2] & 0xFF) << 16)
                | ((buf[offset + 3] & 0xFF) << 24);
    }

    private static float getFloatLe(byte[] buf, int offset) {
        return Float.intBitsToFloat(getIntLe(buf, offset));
    }

    private static long getLongLe(byte[] buf, int offset) {
        long lo = getIntLe(buf, offset) & 0xFFFFFFFFL;
        long hi = getIntLe(buf, offset + 4) & 0xFFFFFFFFL;
        return lo | (hi << 32);
    }

    private static void putShortLe(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value & 0xFF);
        buf[offset + 1] = (byte) ((value >>> 8) & 0xFF);
    }

    private static void putIntLe(byte[] buf, int offset, int value) {
        buf[offset] = (byte) (value & 0xFF);
        buf[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        buf[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        buf[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }

    private static void putLongLe(byte[] buf, int offset, long value) {
        putIntLe(buf, offset, (int) value);
        putIntLe(buf, offset + 4, (int) (value >>> 32));
    }
}
