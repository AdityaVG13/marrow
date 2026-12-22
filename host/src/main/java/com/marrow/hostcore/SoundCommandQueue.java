package com.marrow.hostcore;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.WeakHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Decodes {@code CMD_SOUND} and {@code CMD_PLAY_SOUND_OGG} binary payloads into
 * a bounded 256-entry FIFO queue for client-thread dispatch through a pluggable
 * {@link SoundPlayer} or {@link SoundDispatcher} callback, including
 * {@link MinecraftSoundDispatcher} (bound via {@link SymbolTable}
 * {@link MethodHandle}s with a bounded OpenAL {@code AL10} source pool for
 * custom Ogg/PCM assets).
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

    // Bounded OpenAL source/buffer pool and tracked Minecraft voice limits.
    public static final int MAX_CONCURRENT_SOURCES = 16;
    public static final int MAX_CACHED_BUFFERS = 128;
    public static final int MAX_TRACKED_MC_VOICES = 64;
    public static final int MAX_AUDIO_ASSET_BYTES = 16 * 1024 * 1024;

    // Standard OpenAL 1.0/1.1 constants (matching org.lwjgl.openal.AL10).
    public static final int AL_FALSE = 0;
    public static final int AL_TRUE = 1;
    public static final int AL_NO_ERROR = 0;
    public static final int AL_INVALID_NAME = 0xA001;
    public static final int AL_INVALID_ENUM = 0xA002;
    public static final int AL_INVALID_VALUE = 0xA003;
    public static final int AL_INVALID_OPERATION = 0xA004;
    public static final int AL_OUT_OF_MEMORY = 0xA005;
    public static final int AL_SOURCE_RELATIVE = 0x0202;
    public static final int AL_PITCH = 0x1003;
    public static final int AL_POSITION = 0x1004;
    public static final int AL_LOOPING = 0x1007;
    public static final int AL_BUFFER = 0x1009;
    public static final int AL_GAIN = 0x100A;
    public static final int AL_SOURCE_STATE = 0x1010;
    public static final int AL_INITIAL = 0x1011;
    public static final int AL_PLAYING = 0x1012;
    public static final int AL_PAUSED = 0x1013;
    public static final int AL_STOPPED = 0x1014;
    public static final int AL_REFERENCE_DISTANCE = 0x1020;
    public static final int AL_ROLLOFF_FACTOR = 0x1021;
    public static final int AL_MAX_DISTANCE = 0x1023;
    public static final int AL_FORMAT_MONO8 = 0x1100;
    public static final int AL_FORMAT_MONO16 = 0x1101;
    public static final int AL_FORMAT_STEREO8 = 0x1102;
    public static final int AL_FORMAT_STEREO16 = 0x1103;

    // Canonical Mojang / MCP internal names resolved strictly through SymbolTable.
    private static final String MC_MINECRAFT = "net/minecraft/client/Minecraft";
    private static final String MC_RESOURCE_LOCATION_121 = "net/minecraft/resources/ResourceLocation";
    private static final String MC_IDENTIFIER_26 = "net/minecraft/resources/Identifier";
    private static final String MC_SOUND_MANAGER = "net/minecraft/client/sounds/SoundManager";
    private static final String MC_SOUND_ENGINE_PLAY_RESULT = "net/minecraft/client/sounds/SoundEngine$PlayResult";
    private static final String MC_SOUND_INSTANCE = "net/minecraft/client/resources/sounds/SoundInstance";
    private static final String MC_SOUND_ATTENUATION = "net/minecraft/client/resources/sounds/SoundInstance$Attenuation";
    private static final String MC_SIMPLE_SOUND_INSTANCE = "net/minecraft/client/resources/sounds/SimpleSoundInstance";
    private static final String MC_SOUND_EVENT = "net/minecraft/sounds/SoundEvent";
    private static final String MC_SOUND_SOURCE = "net/minecraft/sounds/SoundSource";
    private static final String MC_RANDOM_SOURCE = "net/minecraft/util/RandomSource";

    private static final String MC_RESOURCE_LOCATION_17 = "net/minecraft/util/ResourceLocation";
    private static final String MC_SOUND_HANDLER_17 = "net/minecraft/client/audio/SoundHandler";
    private static final String MC_ISOUND_17 = "net/minecraft/client/audio/ISound";
    private static final String MC_POSITIONED_SOUND_RECORD_17 = "net/minecraft/client/audio/PositionedSoundRecord";

    /** Callback invoked on the client thread for each drained sound command. */
    @FunctionalInterface
    public interface SoundPlayer {
        /** Plays, updates, or stops the validated sound command. */
        void play(SoundCommand command);
    }

    /** Outcome returned by {@link SoundDispatcher#dispatch(SoundCommand)}. */
    public enum DispatchResult {
        /** Command was accepted and dispatched to the backing audio backend. */
        DISPATCHED,
        /** Command was skipped because no active audio or OpenAL context exists. */
        DROPPED_NO_CONTEXT,
        /** Command failed validation, resolution, decoding, or playback. */
        FAILED
    }

    /**
     * Pluggable sound playback backend consumed by {@link SoundCommandQueue}.
     *
     * <p>Extends {@link SoundPlayer} so dispatchers can also be attached directly
     * to {@link HostCoreRuntime#setSoundPlayer(SoundPlayer)} while reporting
     * structured {@link DispatchResult} outcomes and releasing resources on
     * {@link #shutdown()}.
     */
    @FunctionalInterface
    public interface SoundDispatcher extends SoundPlayer {
        /** Dispatches a sound command and returns its delivery outcome. */
        DispatchResult dispatch(SoundCommand command);

        /** Returns {@code true} when the backing audio context is currently ready. */
        default boolean isContextAvailable() {
            return true;
        }

        /** Stops active voices and releases any native audio sources and buffers. */
        default void shutdown() {
        }

        @Override
        default void play(SoundCommand command) {
            dispatch(command);
        }
    }

    /** Resolves a 64-bit {@code xxh64} sound hash to a resource identifier or VFS asset key. */
    @FunctionalInterface
    public interface SoundIdResolver {
        /** Returns a sound ID (for example {@code "minecraft:block.stone.break"}), or {@code null}. */
        String resolveSoundId(long soundHash);
    }

    /** Loads raw encoded audio bytes (such as Ogg Vorbis) for a {@code CMD_PLAY_SOUND_OGG} hash. */
    @FunctionalInterface
    public interface AudioAssetLoader {
        /** Returns encoded bytes for {@code assetHash}, or {@code null} when missing. */
        byte[] loadAssetBytes(long assetHash, String resolvedId);
    }

    /** Resolves a {@code CMD_PLAY_SOUND_OGG} hash directly to decoded {@link PcmAudio}. */
    @FunctionalInterface
    public interface PcmAssetResolver {
        /** Returns decoded PCM audio for {@code assetHash}, or {@code null} when unavailable. */
        PcmAudio resolvePcm(long assetHash, String resolvedId);
    }

    /** Decodes an encoded audio payload (such as Ogg Vorbis) into {@link PcmAudio}. */
    @FunctionalInterface
    public interface OggDecoder {
        /** Decodes {@code encodedBytes} to PCM, returning {@code null} when decoding fails. */
        PcmAudio decode(byte[] encodedBytes) throws Exception;
    }

    /** Immutable decoded uncompressed PCM audio buffer ready for {@code AL10.alBufferData}. */
    public static final class PcmAudio {
        /** OpenAL format constant ({@link #AL_FORMAT_MONO8}..{@link #AL_FORMAT_STEREO16}). */
        public final int format;
        /** Channel count ({@code 1} for mono, {@code 2} for stereo). */
        public final int channels;
        /** Bits per sample ({@code 8} or {@code 16}). */
        public final int bitsPerSample;
        /** Sample rate in Hz (strictly positive). */
        public final int sampleRate;
        private final byte[] pcmBytes;

        /** Creates a validated PCM audio descriptor by copying {@code pcmBytes}. */
        public PcmAudio(int channels, int bitsPerSample, int sampleRate, byte[] pcmBytes) {
            if (pcmBytes == null || pcmBytes.length == 0) {
                throw new IllegalArgumentException("pcmBytes must not be null or empty");
            }
            if (pcmBytes.length > MAX_AUDIO_ASSET_BYTES) {
                throw new IllegalArgumentException("pcmBytes exceeds limit: " + pcmBytes.length);
            }
            if (sampleRate <= 0) {
                throw new IllegalArgumentException("sampleRate must be positive: " + sampleRate);
            }
            int fmt = openAlFormat(channels, bitsPerSample);
            if (fmt == 0) {
                throw new IllegalArgumentException(
                        "Unsupported PCM format: channels=" + channels + " bits=" + bitsPerSample);
            }
            int frameBytes = channels * (bitsPerSample / 8);
            if ((pcmBytes.length % frameBytes) != 0) {
                throw new IllegalArgumentException(
                        "pcmBytes length " + pcmBytes.length + " is not aligned to frame size " + frameBytes);
            }
            this.format = fmt;
            this.channels = channels;
            this.bitsPerSample = bitsPerSample;
            this.sampleRate = sampleRate;
            this.pcmBytes = pcmBytes.clone();
        }

        /** Creates an 8-bit unsigned PCM buffer. */
        public static PcmAudio ofPcm8(int channels, int sampleRate, byte[] pcmBytes) {
            return new PcmAudio(channels, 8, sampleRate, pcmBytes);
        }

        /** Creates a 16-bit signed host-endian PCM buffer. */
        public static PcmAudio ofPcm16(int channels, int sampleRate, byte[] pcmBytes) {
            return new PcmAudio(channels, 16, sampleRate, pcmBytes);
        }

        /** Maps {@code (channels, bitsPerSample)} to an OpenAL format constant, or {@code 0}. */
        public static int openAlFormat(int channels, int bitsPerSample) {
            if (channels == 1 && bitsPerSample == 8) {
                return AL_FORMAT_MONO8;
            }
            if (channels == 1 && bitsPerSample == 16) {
                return AL_FORMAT_MONO16;
            }
            if (channels == 2 && bitsPerSample == 8) {
                return AL_FORMAT_STEREO8;
            }
            if (channels == 2 && bitsPerSample == 16) {
                return AL_FORMAT_STEREO16;
            }
            return 0;
        }

        /** Returns the byte length of the PCM sample data. */
        public int byteLength() {
            return pcmBytes.length;
        }

        /** Returns a defensive copy of the PCM sample bytes. */
        public byte[] copyBytes() {
            return pcmBytes.clone();
        }

        ByteBuffer toDirectBuffer() {
            ByteBuffer direct = ByteBuffer.allocateDirect(pcmBytes.length).order(ByteOrder.nativeOrder());
            direct.put(pcmBytes);
            ((Buffer) direct).flip();
            return direct;
        }
    }

    /** Minimal OpenAL 1.0/1.1 operations required by {@link OpenAlSourcePool}. */
    public interface OpenAlBackend {
        /** Returns {@code true} only when a current OpenAL context is active on this thread/process. */
        boolean hasCurrentContext();

        /** Allocates one OpenAL source handle, returning {@code 0} on failure. */
        int genSource();

        /** Deletes one previously generated OpenAL source handle. */
        void deleteSource(int source);

        /** Allocates one OpenAL buffer handle, returning {@code 0} on failure. */
        int genBuffer();

        /** Deletes one previously generated OpenAL buffer handle. */
        void deleteBuffer(int buffer);

        /** Uploads direct PCM bytes into an OpenAL buffer. */
        void bufferData(int buffer, int format, ByteBuffer pcm, int sampleRate);

        /** Sets an integer OpenAL source property. */
        void sourcei(int source, int param, int value);

        /** Sets a float OpenAL source property. */
        void sourcef(int source, int param, float value);

        /** Sets a 3-float OpenAL source property. */
        void source3f(int source, int param, float v1, float v2, float v3);

        /** Starts playback on an OpenAL source. */
        void sourcePlay(int source);

        /** Stops playback on an OpenAL source. */
        void sourceStop(int source);

        /** Reads an integer OpenAL source property. */
        int getSourcei(int source, int param);

        /** Reads and clears the last OpenAL error code ({@link #AL_NO_ERROR} when clear). */
        int getError();
    }

    /**
     * Dynamic {@link MethodHandle} binding to LWJGL's {@code org.lwjgl.openal.ALC10}
     * and {@code org.lwjgl.openal.AL10} with zero compile-time dependency on LWJGL.
     *
     * <p>On LWJGL 3 ({@code 1.21.1}/{@code 26.1.2}), verifies
     * {@code ALC10.alcGetCurrentContext() != 0L}. On LWJGL 2 ({@code 1.7.10}),
     * verifies {@code AL.isCreated()} and {@code ALC10.alcGetCurrentContext() != null}.
     */
    public static final class LwjglOpenAlBackend implements OpenAlBackend {
        private final MethodHandle alcGetCurrentContextLong;
        private final MethodHandle alcGetCurrentContextObj;
        private final MethodHandle al2IsCreated;
        private final MethodHandle alGenSources;
        private final MethodHandle alDeleteSources;
        private final MethodHandle alGenBuffers;
        private final MethodHandle alDeleteBuffers;
        private final MethodHandle alBufferData;
        private final MethodHandle alSourcei;
        private final MethodHandle alSourcef;
        private final MethodHandle alSource3f;
        private final MethodHandle alSourcePlay;
        private final MethodHandle alSourceStop;
        private final MethodHandle alGetSourcei;
        private final MethodHandle alGetError;
        private final HostDiagRing diag;

        private LwjglOpenAlBackend(
                MethodHandle alcGetCurrentContextLong,
                MethodHandle alcGetCurrentContextObj,
                MethodHandle al2IsCreated,
                MethodHandle alGenSources,
                MethodHandle alDeleteSources,
                MethodHandle alGenBuffers,
                MethodHandle alDeleteBuffers,
                MethodHandle alBufferData,
                MethodHandle alSourcei,
                MethodHandle alSourcef,
                MethodHandle alSource3f,
                MethodHandle alSourcePlay,
                MethodHandle alSourceStop,
                MethodHandle alGetSourcei,
                MethodHandle alGetError,
                HostDiagRing diag) {
            this.alcGetCurrentContextLong = alcGetCurrentContextLong;
            this.alcGetCurrentContextObj = alcGetCurrentContextObj;
            this.al2IsCreated = al2IsCreated;
            this.alGenSources = alGenSources;
            this.alDeleteSources = alDeleteSources;
            this.alGenBuffers = alGenBuffers;
            this.alDeleteBuffers = alDeleteBuffers;
            this.alBufferData = alBufferData;
            this.alSourcei = alSourcei;
            this.alSourcef = alSourcef;
            this.alSource3f = alSource3f;
            this.alSourcePlay = alSourcePlay;
            this.alSourceStop = alSourceStop;
            this.alGetSourcei = alGetSourcei;
            this.alGetError = alGetError;
            this.diag = diag;
        }

        /**
         * Attempts to bind LWJGL OpenAL classes from {@code loader}. Returns
         * {@code null} (recording a diagnostic when {@code diag != null}) if LWJGL
         * OpenAL is absent or cannot be linked.
         */
        public static LwjglOpenAlBackend bind(ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : SoundCommandQueue.class.getClassLoader();
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            try {
                Class<?> al10 = Class.forName("org.lwjgl.openal.AL10", false, cl);
                Class<?> alc10 = Class.forName("org.lwjgl.openal.ALC10", false, cl);

                MethodHandle ctxLong = findStaticOptional(
                        pub, alc10, "alcGetCurrentContext", MethodType.methodType(long.class));
                MethodHandle ctxObj = null;
                MethodHandle isCreated = null;
                if (ctxLong == null) {
                    Class<?> alcCtx = loadClassOptional("org.lwjgl.openal.ALCcontext", cl);
                    Class<?> al2 = loadClassOptional("org.lwjgl.openal.AL", cl);
                    if (alcCtx != null) {
                        MethodHandle rawCtx = findStaticOptional(
                                pub, alc10, "alcGetCurrentContext", MethodType.methodType(alcCtx));
                        if (rawCtx != null) {
                            ctxObj = rawCtx.asType(MethodType.methodType(Object.class));
                        }
                    }
                    if (al2 != null) {
                        isCreated = findStaticOptional(
                                pub, al2, "isCreated", MethodType.methodType(boolean.class));
                    }
                    if (ctxObj == null && isCreated == null) {
                        logInfo(diag, "SOUND_AL_BIND_FAILED", "ALC10.alcGetCurrentContext not found");
                        return null;
                    }
                }

                MethodHandle genSources = pub.findStatic(al10, "alGenSources", MethodType.methodType(int.class));
                MethodHandle deleteSources = pub.findStatic(
                        al10, "alDeleteSources", MethodType.methodType(void.class, int.class));
                MethodHandle genBuffers = pub.findStatic(al10, "alGenBuffers", MethodType.methodType(int.class));
                MethodHandle deleteBuffers = pub.findStatic(
                        al10, "alDeleteBuffers", MethodType.methodType(void.class, int.class));
                MethodHandle bufferData = pub.findStatic(
                        al10, "alBufferData",
                        MethodType.methodType(void.class, int.class, int.class, ByteBuffer.class, int.class));
                MethodHandle sourcei = pub.findStatic(
                        al10, "alSourcei", MethodType.methodType(void.class, int.class, int.class, int.class));
                MethodHandle sourcef = pub.findStatic(
                        al10, "alSourcef", MethodType.methodType(void.class, int.class, int.class, float.class));
                MethodHandle source3f = pub.findStatic(
                        al10, "alSource3f",
                        MethodType.methodType(void.class, int.class, int.class, float.class, float.class, float.class));
                MethodHandle sourcePlay = pub.findStatic(
                        al10, "alSourcePlay", MethodType.methodType(void.class, int.class));
                MethodHandle sourceStop = pub.findStatic(
                        al10, "alSourceStop", MethodType.methodType(void.class, int.class));
                MethodHandle getSourcei = pub.findStatic(
                        al10, "alGetSourcei", MethodType.methodType(int.class, int.class, int.class));
                MethodHandle getError = pub.findStatic(al10, "alGetError", MethodType.methodType(int.class));

                return new LwjglOpenAlBackend(
                        ctxLong, ctxObj, isCreated,
                        genSources, deleteSources, genBuffers, deleteBuffers,
                        bufferData, sourcei, sourcef, source3f,
                        sourcePlay, sourceStop, getSourcei, getError, diag);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logInfo(diag, "SOUND_AL_UNAVAILABLE", "LWJGL OpenAL not bound: " + t);
                return null;
            }
        }

        @Override
        public boolean hasCurrentContext() {
            try {
                if (alcGetCurrentContextLong != null) {
                    return ((long) alcGetCurrentContextLong.invokeExact()) != 0L;
                }
                if (al2IsCreated != null && !((boolean) al2IsCreated.invokeExact())) {
                    return false;
                }
                if (alcGetCurrentContextObj != null) {
                    return ((Object) alcGetCurrentContextObj.invokeExact()) != null;
                }
                return al2IsCreated != null;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SOUND_AL_CONTEXT_CHECK_FAILED", "alcGetCurrentContext failed: " + t);
                return false;
            }
        }

        @Override
        public int genSource() {
            try {
                return (int) alGenSources.invokeExact();
            } catch (Throwable t) {
                throw wrapAlFailure("alGenSources", t);
            }
        }

        @Override
        public void deleteSource(int source) {
            try {
                alDeleteSources.invokeExact(source);
            } catch (Throwable t) {
                throw wrapAlFailure("alDeleteSources", t);
            }
        }

        @Override
        public int genBuffer() {
            try {
                return (int) alGenBuffers.invokeExact();
            } catch (Throwable t) {
                throw wrapAlFailure("alGenBuffers", t);
            }
        }

        @Override
        public void deleteBuffer(int buffer) {
            try {
                alDeleteBuffers.invokeExact(buffer);
            } catch (Throwable t) {
                throw wrapAlFailure("alDeleteBuffers", t);
            }
        }

        @Override
        public void bufferData(int buffer, int format, ByteBuffer pcm, int sampleRate) {
            try {
                alBufferData.invokeExact(buffer, format, pcm, sampleRate);
            } catch (Throwable t) {
                throw wrapAlFailure("alBufferData", t);
            }
        }

        @Override
        public void sourcei(int source, int param, int value) {
            try {
                alSourcei.invokeExact(source, param, value);
            } catch (Throwable t) {
                throw wrapAlFailure("alSourcei", t);
            }
        }

        @Override
        public void sourcef(int source, int param, float value) {
            try {
                alSourcef.invokeExact(source, param, value);
            } catch (Throwable t) {
                throw wrapAlFailure("alSourcef", t);
            }
        }

        @Override
        public void source3f(int source, int param, float v1, float v2, float v3) {
            try {
                alSource3f.invokeExact(source, param, v1, v2, v3);
            } catch (Throwable t) {
                throw wrapAlFailure("alSource3f", t);
            }
        }

        @Override
        public void sourcePlay(int source) {
            try {
                alSourcePlay.invokeExact(source);
            } catch (Throwable t) {
                throw wrapAlFailure("alSourcePlay", t);
            }
        }

        @Override
        public void sourceStop(int source) {
            try {
                alSourceStop.invokeExact(source);
            } catch (Throwable t) {
                throw wrapAlFailure("alSourceStop", t);
            }
        }

        @Override
        public int getSourcei(int source, int param) {
            try {
                return (int) alGetSourcei.invokeExact(source, param);
            } catch (Throwable t) {
                throw wrapAlFailure("alGetSourcei", t);
            }
        }

        @Override
        public int getError() {
            try {
                return (int) alGetError.invokeExact();
            } catch (Throwable t) {
                throw wrapAlFailure("alGetError", t);
            }
        }

        private RuntimeException wrapAlFailure(String op, Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logError(diag, "SOUND_AL_INVOKE_FAILED", op + " failed: " + t);
            if (t instanceof RuntimeException) {
                return (RuntimeException) t;
            }
            return new IllegalStateException(op + " failed", t);
        }
    }

    /**
     * Dynamic {@link MethodHandle} binding to LWJGL 3's
     * {@code org.lwjgl.stb.STBVorbis.stb_vorbis_decode_memory} for decoding
     * {@code .ogg} payloads read from {@link VirtualPackV2}.
     */
    public static final class StbVorbisOggDecoder implements OggDecoder {
        private final MethodHandle memAlloc;
        private final MethodHandle memAllocInt;
        private final MethodHandle memFree;
        private final MethodHandle libcFreeShort;
        private final MethodHandle stbDecode;
        private final HostDiagRing diag;

        private StbVorbisOggDecoder(
                MethodHandle memAlloc,
                MethodHandle memAllocInt,
                MethodHandle memFree,
                MethodHandle libcFreeShort,
                MethodHandle stbDecode,
                HostDiagRing diag) {
            this.memAlloc = memAlloc;
            this.memAllocInt = memAllocInt;
            this.memFree = memFree;
            this.libcFreeShort = libcFreeShort;
            this.stbDecode = stbDecode;
            this.diag = diag;
        }

        /** Binds LWJGL 3 STBVorbis helpers from {@code loader}, returning {@code null} if unavailable. */
        public static StbVorbisOggDecoder bind(ClassLoader loader, HostDiagRing diag) {
            ClassLoader cl = loader != null ? loader : SoundCommandQueue.class.getClassLoader();
            MethodHandles.Lookup pub = MethodHandles.publicLookup();
            try {
                Class<?> memUtil = Class.forName("org.lwjgl.system.MemoryUtil", false, cl);
                Class<?> libc = Class.forName("org.lwjgl.system.libc.LibCStdlib", false, cl);
                Class<?> stb = Class.forName("org.lwjgl.stb.STBVorbis", false, cl);

                MethodHandle memAlloc = pub.findStatic(
                        memUtil, "memAlloc", MethodType.methodType(ByteBuffer.class, int.class));
                MethodHandle memAllocInt = pub.findStatic(
                        memUtil, "memAllocInt", MethodType.methodType(IntBuffer.class, int.class));
                MethodHandle memFree = pub.findStatic(
                        memUtil, "memFree", MethodType.methodType(void.class, Buffer.class));
                MethodHandle libcFreeShort = pub.findStatic(
                        libc, "free", MethodType.methodType(void.class, ShortBuffer.class));
                MethodHandle stbDecode = pub.findStatic(
                        stb, "stb_vorbis_decode_memory",
                        MethodType.methodType(ShortBuffer.class, ByteBuffer.class, IntBuffer.class, IntBuffer.class));
                return new StbVorbisOggDecoder(memAlloc, memAllocInt, memFree, libcFreeShort, stbDecode, diag);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logInfo(diag, "SOUND_STB_UNAVAILABLE", "LWJGL STBVorbis not bound: " + t);
                return null;
            }
        }

        @Override
        public PcmAudio decode(byte[] encodedBytes) throws Exception {
            if (encodedBytes == null || encodedBytes.length < 4 || encodedBytes.length > MAX_AUDIO_ASSET_BYTES) {
                return null;
            }
            if (encodedBytes[0] != 'O' || encodedBytes[1] != 'g'
                    || encodedBytes[2] != 'g' || encodedBytes[3] != 'S') {
                return null;
            }
            ByteBuffer input = null;
            IntBuffer channels = null;
            IntBuffer sampleRate = null;
            ShortBuffer pcm = null;
            try {
                input = (ByteBuffer) memAlloc.invokeExact(encodedBytes.length);
                input.put(encodedBytes);
                ((Buffer) input).flip();
                channels = (IntBuffer) memAllocInt.invokeExact(1);
                sampleRate = (IntBuffer) memAllocInt.invokeExact(1);
                pcm = (ShortBuffer) stbDecode.invokeExact(input, channels, sampleRate);
                if (pcm == null) {
                    return null;
                }
                int ch = channels.get(0);
                int rate = sampleRate.get(0);
                int samples = pcm.remaining();
                if ((ch != 1 && ch != 2) || rate <= 0 || samples <= 0
                        || samples > (MAX_AUDIO_ASSET_BYTES / 2) || (samples % ch) != 0) {
                    return null;
                }
                byte[] out = new byte[samples * 2];
                ShortBuffer dst = ByteBuffer.wrap(out).order(ByteOrder.nativeOrder()).asShortBuffer();
                // Duplicate so pcm stays at position 0 (allocation base) for LibCStdlib.free.
                dst.put(pcm.duplicate());
                return PcmAudio.ofPcm16(ch, rate, out);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                if (t instanceof Exception) {
                    throw (Exception) t;
                }
                throw new IllegalStateException("STBVorbis decode failed", t);
            } finally {
                if (pcm != null) {
                    try {
                        libcFreeShort.invokeExact(pcm);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "SOUND_STB_FREE_FAILED", "LibCStdlib.free(pcm) failed: " + t);
                    }
                }
                freeNativeBuffer(sampleRate);
                freeNativeBuffer(channels);
                freeNativeBuffer(input);
            }
        }

        private void freeNativeBuffer(Buffer buf) {
            if (buf == null) {
                return;
            }
            try {
                memFree.invokeExact(buf);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SOUND_STB_FREE_FAILED", "MemoryUtil.memFree failed: " + t);
            }
        }
    }

    /**
     * Bounded LRU OpenAL source pool and buffer cache for {@code CMD_PLAY_SOUND_OGG}.
     *
     * <p>Caps allocated OpenAL sources at {@code maxSources} (default
     * {@link #MAX_CONCURRENT_SOURCES} = {@value #MAX_CONCURRENT_SOURCES}),
     * reclaims stopped sources before allocating or evicting the least-recently
     * used active source, defers deletion of evicted buffers still attached to a
     * playing source, and deletes all sources and buffers on {@link #shutdown()}.
     * Never calls OpenAL when {@link OpenAlBackend#hasCurrentContext()} is false.
     */
    public static final class OpenAlSourcePool {
        private static final class SourceSlot {
            final int sourceId;
            int bufferId;
            long voiceId;
            long assetHash;
            long lastUsedSeq;
            boolean active;

            SourceSlot(int sourceId) {
                this.sourceId = sourceId;
            }
        }

        private final Object lock = new Object();
        private final OpenAlBackend backend;
        private final int maxSources;
        private final int maxBuffers;
        private final HostDiagRing diag;
        private final List<SourceSlot> slots;
        private final Map<Long, SourceSlot> voiceToSlot = new HashMap<Long, SourceSlot>();
        private final LinkedHashMap<Long, Integer> bufferCache;
        private static final int MAX_AL_ERROR_DRAIN = 8;
        static final int MAX_SHUTDOWN_DELETE_RETRIES = 4;

        private static final class DecodeGeneration {
            long epoch;
            int waiters;
        }

        private final Set<Integer> pendingDeleteBuffers = new LinkedHashSet<Integer>();
        private final Set<Integer> failedDeletesThisCall = new HashSet<Integer>();
        private final Map<Long, DecodeGeneration> activeDecodes = new HashMap<Long, DecodeGeneration>();
        private long useSeq;
        private long evictedCount;
        private long reclaimedCount;
        private int shutdownDeleteRetries;
        private boolean shutdown;

        /** Creates a pool with {@link #MAX_CONCURRENT_SOURCES} sources and {@link #MAX_CACHED_BUFFERS} buffers. */
        public OpenAlSourcePool(OpenAlBackend backend, HostDiagRing diag) {
            this(backend, MAX_CONCURRENT_SOURCES, MAX_CACHED_BUFFERS, diag);
        }

        /** Creates a pool with explicit source and buffer cache bounds. */
        public OpenAlSourcePool(OpenAlBackend backend, int maxSources, int maxBuffers, HostDiagRing diag) {
            this.backend = Objects.requireNonNull(backend, "backend");
            if (maxSources < 1) {
                throw new IllegalArgumentException("maxSources must be >= 1: " + maxSources);
            }
            if (maxBuffers < 1) {
                throw new IllegalArgumentException("maxBuffers must be >= 1: " + maxBuffers);
            }
            this.maxSources = maxSources;
            this.maxBuffers = maxBuffers;
            this.diag = diag;
            this.slots = new ArrayList<SourceSlot>(maxSources);
            this.bufferCache = new LinkedHashMap<Long, Integer>(Math.min(maxBuffers, 64), 0.75f, true);
        }

        /** Returns {@code true} when an OpenAL context is currently active and the pool is open. */
        public boolean hasCurrentContext() {
            synchronized (lock) {
                if (shutdown) {
                    return false;
                }
            }
            return backend.hasCurrentContext();
        }

        /** Returns the configured maximum number of concurrent OpenAL sources. */
        public int maxSources() {
            return maxSources;
        }

        /** Returns the configured maximum number of cached OpenAL buffers. */
        public int maxBuffers() {
            return maxBuffers;
        }

        /** Returns {@code true} after {@link #shutdown()} has been invoked. */
        public boolean isShutdown() {
            synchronized (lock) {
                return shutdown;
            }
        }

        /** Returns the number of currently active (playing/paused) source slots. */
        public int activeSourceCount() {
            synchronized (lock) {
                int count = 0;
                for (int i = 0; i < slots.size(); i++) {
                    if (slots.get(i).active) {
                        count++;
                    }
                }
                return count;
            }
        }

        /** Returns the total number of OpenAL source handles currently owned by this pool. */
        public int allocatedSourceCount() {
            synchronized (lock) {
                return slots.size();
            }
        }

        /** Returns the number of OpenAL buffer handles currently cached by asset hash. */
        public int cachedBufferCount() {
            synchronized (lock) {
                return bufferCache.size();
            }
        }

        /** Returns the number of evicted buffers waiting for active sources to detach. */
        public int pendingDeleteBufferCount() {
            synchronized (lock) {
                return pendingDeleteBuffers.size();
            }
        }

        /** Returns total active sources evicted via LRU replacement. */
        public long getEvictedCount() {
            synchronized (lock) {
                return evictedCount;
            }
        }

        /** Returns total stopped sources reclaimed back into the free pool. */
        public long getReclaimedCount() {
            synchronized (lock) {
                return reclaimedCount;
            }
        }

        /** Returns {@code true} when {@code assetHash} already has an uploaded OpenAL buffer. */
        public boolean hasCachedBuffer(long assetHash) {
            synchronized (lock) {
                return !shutdown && bufferCache.containsKey(Long.valueOf(assetHash));
            }
        }

        long beginDecode(long assetHash) {
            synchronized (lock) {
                if (shutdown) {
                    return -1L;
                }
                Long key = Long.valueOf(assetHash);
                DecodeGeneration gen = activeDecodes.get(key);
                if (gen == null) {
                    gen = new DecodeGeneration();
                    activeDecodes.put(key, gen);
                }
                gen.waiters++;
                return gen.epoch;
            }
        }

        boolean hasDecodeEpochChanged(long assetHash, long expectedEpoch) {
            synchronized (lock) {
                if (shutdown) {
                    return false;
                }
                DecodeGeneration gen = activeDecodes.get(Long.valueOf(assetHash));
                return gen == null || gen.epoch != expectedEpoch;
            }
        }

        void endDecode(long assetHash) {
            synchronized (lock) {
                if (shutdown) {
                    return;
                }
                Long key = Long.valueOf(assetHash);
                DecodeGeneration gen = activeDecodes.get(key);
                if (gen != null) {
                    gen.waiters--;
                    if (gen.waiters <= 0) {
                        activeDecodes.remove(key);
                    }
                }
            }
        }

        boolean invalidateBuffer(long assetHash) {
            synchronized (lock) {
                if (shutdown) {
                    return false;
                }
                Long key = Long.valueOf(assetHash);
                DecodeGeneration gen = activeDecodes.get(key);
                if (gen != null) {
                    gen.epoch++;
                }
                Integer removed = bufferCache.remove(key);
                if (removed == null) {
                    return false;
                }
                pendingDeleteBuffers.add(removed);
                if (backend.hasCurrentContext()) {
                    flushPendingDeleteBuffersLocked();
                }
                return true;
            }
        }

        int invalidateBuffers(Collection<Long> assetHashes) {
            if (assetHashes == null || assetHashes.isEmpty()) {
                return 0;
            }
            synchronized (lock) {
                if (shutdown) {
                    return 0;
                }
                if (!activeDecodes.isEmpty()) {
                    if (assetHashes instanceof Set<?> && activeDecodes.size() < assetHashes.size()) {
                        for (Map.Entry<Long, DecodeGeneration> entry : activeDecodes.entrySet()) {
                            if (assetHashes.contains(entry.getKey())) {
                                entry.getValue().epoch++;
                            }
                        }
                    } else {
                        for (Long key : assetHashes) {
                            if (key != null) {
                                DecodeGeneration gen = activeDecodes.get(key);
                                if (gen != null) {
                                    gen.epoch++;
                                }
                            }
                        }
                    }
                }
                if (bufferCache.isEmpty()) {
                    return 0;
                }
                int invalidated = 0;
                for (Long key : assetHashes) {
                    if (key == null) {
                        continue;
                    }
                    Integer removed = bufferCache.remove(key);
                    if (removed != null) {
                        pendingDeleteBuffers.add(removed);
                        invalidated++;
                    }
                }
                if (invalidated > 0 && backend.hasCurrentContext()) {
                    flushPendingDeleteBuffersLocked();
                }
                return invalidated;
            }
        }

        /** Returns {@code true} when {@code voiceId} currently maps to an active pooled source. */
        public boolean hasActiveVoice(long voiceId) {
            if (voiceId == 0L) {
                return false;
            }
            synchronized (lock) {
                SourceSlot slot = voiceToSlot.get(Long.valueOf(voiceId));
                return !shutdown && slot != null && slot.active;
            }
        }

        /** Queries OpenAL for stopped sources and releases them back to the pool. */
        public int reclaimStopped() {
            synchronized (lock) {
                if (shutdown || !backend.hasCurrentContext()) {
                    return 0;
                }
                int reclaimed = reclaimStoppedLocked();
                flushPendingDeleteBuffersLocked();
                return reclaimed;
            }
        }

        /**
         * Modulates gain, pitch, looping, and position of an existing active voice.
         * Returns {@code true} if an active voice was updated.
         */
        public boolean update(SoundCommand cmd) {
            if (cmd == null || cmd.voiceId == 0L) {
                return false;
            }
            if (!hasFiniteParams(cmd)) {
                logWarn(diag, "SOUND_CMD_NON_FINITE", "Rejecting non-finite OpenAL update command: " + cmd);
                return false;
            }
            synchronized (lock) {
                if (shutdown || !backend.hasCurrentContext()) {
                    return false;
                }
                boolean vmError = false;
                try {
                    reclaimStoppedLocked();
                    SourceSlot slot = voiceToSlot.get(Long.valueOf(cmd.voiceId));
                    if (slot == null || !slot.active) {
                        return false;
                    }
                    applySourceParamsLocked(slot.sourceId, cmd);
                    slot.lastUsedSeq = ++useSeq;
                    int err = backend.getError();
                    if (err != AL_NO_ERROR) {
                        logWarn(diag, "SOUND_AL_ERROR", "AL error 0x" + Integer.toHexString(err)
                                + " updating voice=" + cmd.voiceId);
                        return false;
                    }
                    return true;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        vmError = true;
                        throw (VirtualMachineError) t;
                    }
                    logError(diag, "SOUND_AL_UPDATE_FAILED",
                            "OpenAL update failed for voice=" + cmd.voiceId + ": " + t);
                    return false;
                } finally {
                    if (!vmError && !shutdown && !pendingDeleteBuffers.isEmpty()) {
                        try {
                            if (backend.hasCurrentContext()) {
                                flushPendingDeleteBuffersLocked();
                            }
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                throw (VirtualMachineError) t;
                            }
                            logError(diag, "SOUND_AL_UPDATE_FAILED",
                                    "OpenAL pending buffer flush failed for voice=" + cmd.voiceId + ": " + t);
                        }
                    }
                }
            }
        }

        /**
         * Stops a single active voice ({@code voiceId != 0}) or all active voices
         * ({@code voiceId == 0}).
         */
        public DispatchResult stop(long voiceId) {
            synchronized (lock) {
                if (shutdown) {
                    logWarn(diag, "SOUND_POOL_SHUTDOWN", "stop() called on shut-down OpenAlSourcePool");
                    return DispatchResult.FAILED;
                }
                if (!backend.hasCurrentContext()) {
                    logInfo(diag, "SOUND_NO_CONTEXT", "Skipping OpenAL stop: no current ALC context");
                    return DispatchResult.DROPPED_NO_CONTEXT;
                }
                try {
                    if (voiceId == 0L) {
                        for (int i = 0; i < slots.size(); i++) {
                            SourceSlot slot = slots.get(i);
                            if (slot.active) {
                                stopAndDetachLocked(slot);
                            }
                        }
                        voiceToSlot.clear();
                    } else {
                        SourceSlot slot = voiceToSlot.remove(Long.valueOf(voiceId));
                        if (slot != null && slot.active) {
                            stopAndDetachLocked(slot);
                        }
                    }
                    flushPendingDeleteBuffersLocked();
                    return DispatchResult.DISPATCHED;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logError(diag, "SOUND_AL_STOP_FAILED", "OpenAL stop failed for voice=" + voiceId + ": " + t);
                    return DispatchResult.FAILED;
                }
            }
        }

        /**
         * Plays {@code cmd} using either a cached buffer for {@code cmd.soundHash}
         * or by uploading {@code pcm} into a newly generated OpenAL buffer.
         */
        public DispatchResult play(SoundCommand cmd, PcmAudio pcm) {
            return playInternal(cmd, pcm, false, false, 0L);
        }

        DispatchResult playIfCached(SoundCommand cmd) {
            return playInternal(cmd, null, true, false, 0L);
        }

        DispatchResult playIfEpochMatches(SoundCommand cmd, PcmAudio pcm, long expectedEpoch) {
            return playInternal(cmd, pcm, false, true, expectedEpoch);
        }

        private DispatchResult playInternal(
                SoundCommand cmd, PcmAudio pcm, boolean requireCached, boolean checkEpoch, long expectedEpoch) {
            if (cmd == null) {
                return DispatchResult.FAILED;
            }
            if (!hasFiniteParams(cmd)) {
                logWarn(diag, "SOUND_CMD_NON_FINITE", "Rejecting non-finite OpenAL sound command: " + cmd);
                return DispatchResult.FAILED;
            }
            synchronized (lock) {
                if (shutdown) {
                    logWarn(diag, "SOUND_POOL_SHUTDOWN", "play() called on shut-down OpenAlSourcePool");
                    return DispatchResult.FAILED;
                }
                if (!backend.hasCurrentContext()) {
                    logInfo(diag, "SOUND_NO_CONTEXT", "Skipping OpenAL play: no current ALC context");
                    return DispatchResult.DROPPED_NO_CONTEXT;
                }
                if (requireCached && !bufferCache.containsKey(Long.valueOf(cmd.soundHash))) {
                    return null;
                }
                if (checkEpoch) {
                    DecodeGeneration gen = activeDecodes.get(Long.valueOf(cmd.soundHash));
                    if (gen == null || gen.epoch != expectedEpoch) {
                        return null;
                    }
                }
                try {
                    reclaimStoppedLocked();

                    int bufId = getOrUploadBufferLocked(cmd.soundHash, pcm);
                    if (bufId == 0) {
                        flushPendingDeleteBuffersLocked();
                        return DispatchResult.FAILED;
                    }

                    SourceSlot slot = acquireSlotLocked(cmd.voiceId, cmd.soundHash, cmd.update);
                    if (slot == null) {
                        flushPendingDeleteBuffersLocked();
                        return DispatchResult.FAILED;
                    }

                    if (slot.active && cmd.update && cmd.voiceId != 0L && slot.assetHash == cmd.soundHash) {
                        applySourceParamsLocked(slot.sourceId, cmd);
                        slot.lastUsedSeq = ++useSeq;
                    } else {
                        if (slot.active) {
                            stopAndDetachLocked(slot);
                        }
                        backend.sourcei(slot.sourceId, AL_BUFFER, bufId);
                        applySourceParamsLocked(slot.sourceId, cmd);
                        backend.sourcePlay(slot.sourceId);

                        slot.active = true;
                        slot.bufferId = bufId;
                        slot.voiceId = cmd.voiceId;
                        slot.assetHash = cmd.soundHash;
                        slot.lastUsedSeq = ++useSeq;
                        if (cmd.voiceId != 0L) {
                            voiceToSlot.put(Long.valueOf(cmd.voiceId), slot);
                        }
                    }

                    int err = backend.getError();
                    if (err != AL_NO_ERROR) {
                        logError(diag, "SOUND_AL_ERROR",
                                "AL error 0x" + Integer.toHexString(err)
                                        + " playing asset=0x" + Long.toHexString(cmd.soundHash));
                        if (cmd.voiceId != 0L) {
                            voiceToSlot.remove(Long.valueOf(cmd.voiceId));
                        }
                        stopAndDetachLocked(slot);
                        flushPendingDeleteBuffersLocked();
                        return DispatchResult.FAILED;
                    }

                    flushPendingDeleteBuffersLocked();
                    return DispatchResult.DISPATCHED;
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    logError(diag, "SOUND_AL_PLAY_FAILED",
                            "OpenAL play failed for asset=0x" + Long.toHexString(cmd.soundHash) + ": " + t);
                    return DispatchResult.FAILED;
                } finally {
                    if (!failedDeletesThisCall.isEmpty()) {
                        failedDeletesThisCall.clear();
                    }
                }
            }
        }

        /**
         * Stops all active sources and deletes every allocated OpenAL source and
         * buffer owned by this pool (idempotent once cleanup completes). Retryable
         * buffer delete failures while a context is live remain queued for bounded
         * retry on subsequent {@code shutdown()} calls. If the OpenAL context was
         * already destroyed, logs a warning and clears Java-side bookkeeping without
         * calling into {@code AL10}.
         */
        public void shutdown() {
            synchronized (lock) {
                boolean wasShutdown = shutdown;
                shutdown = true;
                activeDecodes.clear();
                failedDeletesThisCall.clear();
                if (slots.isEmpty() && bufferCache.isEmpty() && pendingDeleteBuffers.isEmpty()) {
                    voiceToSlot.clear();
                    return;
                }
                boolean hasCtx = backend.hasCurrentContext();
                if (!hasCtx) {
                    logWarn(diag, "SOUND_AL_SHUTDOWN_NO_CONTEXT",
                            "OpenAL context lost before shutdown; skipping native delete for "
                                    + slots.size() + " sources and "
                                    + (bufferCache.size() + pendingDeleteBuffers.size()) + " buffers");
                    slots.clear();
                    voiceToSlot.clear();
                    bufferCache.clear();
                    pendingDeleteBuffers.clear();
                    return;
                }
                for (int i = 0; i < slots.size(); i++) {
                    SourceSlot slot = slots.get(i);
                    try {
                        backend.sourceStop(slot.sourceId);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "SOUND_AL_SHUTDOWN_FAILED",
                                "alSourceStop(" + slot.sourceId + ") failed: " + t);
                    }
                    try {
                        backend.sourcei(slot.sourceId, AL_BUFFER, 0);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "SOUND_AL_SHUTDOWN_FAILED",
                                "alSourcei(AL_BUFFER=0) failed on " + slot.sourceId + ": " + t);
                    }
                    try {
                        backend.deleteSource(slot.sourceId);
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        logWarn(diag, "SOUND_AL_SHUTDOWN_FAILED",
                                "alDeleteSources(" + slot.sourceId + ") failed: " + t);
                    }
                }
                slots.clear();
                voiceToSlot.clear();
                if (!bufferCache.isEmpty()) {
                    pendingDeleteBuffers.addAll(bufferCache.values());
                    bufferCache.clear();
                }
                if (!pendingDeleteBuffers.isEmpty()) {
                    Iterator<Integer> it = pendingDeleteBuffers.iterator();
                    while (it.hasNext()) {
                        if (deleteBufferSafely(it.next().intValue())) {
                            it.remove();
                        }
                    }
                    if (!pendingDeleteBuffers.isEmpty() && wasShutdown) {
                        shutdownDeleteRetries++;
                        if (shutdownDeleteRetries >= MAX_SHUTDOWN_DELETE_RETRIES) {
                            logWarn(diag, "SOUND_AL_SHUTDOWN_FAILED",
                                    "Dropping " + pendingDeleteBuffers.size()
                                            + " OpenAL buffer(s) after " + shutdownDeleteRetries
                                            + " failed shutdown delete retries");
                            pendingDeleteBuffers.clear();
                        }
                    }
                }
            }
        }

        private boolean deleteBufferSafely(int bufId) {
            String code = shutdown ? "SOUND_AL_SHUTDOWN_FAILED" : "SOUND_AL_DELETE_BUFFER_FAILED";
            try {
                if (!drainPriorAlErrorsLocked(bufId)) {
                    if (shutdown) {
                        backend.deleteBuffer(bufId);
                    }
                    return false;
                }
                backend.deleteBuffer(bufId);
                int err = backend.getError();
                if (err == AL_NO_ERROR) {
                    return true;
                }
                if (isRetryableDeleteError(err)) {
                    logWarn(diag, code, "alDeleteBuffers(" + bufId + ") returned retryable AL error 0x"
                            + Integer.toHexString(err));
                    return false;
                }
                logWarn(diag, code, "alDeleteBuffers(" + bufId + ") returned non-retryable AL error 0x"
                        + Integer.toHexString(err) + "; dropping buffer ID");
                return true;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, code, "alDeleteBuffers(" + bufId + ") failed: " + t);
                return false;
            }
        }

        private boolean drainPriorAlErrorsLocked(int bufId) {
            int err = backend.getError();
            if (err == AL_NO_ERROR) {
                return true;
            }
            String priorCode = shutdown ? "SOUND_AL_SHUTDOWN_FAILED" : "SOUND_AL_ERROR";
            for (int i = 0; i < MAX_AL_ERROR_DRAIN; i++) {
                logWarn(diag, priorCode, "Clearing prior AL error 0x" + Integer.toHexString(err)
                        + " before alDeleteBuffers(" + bufId + ")");
                err = backend.getError();
                if (err == AL_NO_ERROR) {
                    return true;
                }
            }
            logWarn(diag, priorCode, "Prior AL error 0x" + Integer.toHexString(err)
                    + " persisted before alDeleteBuffers(" + bufId + ")");
            return false;
        }

        private static boolean isRetryableDeleteError(int err) {
            return err != AL_INVALID_NAME && err != AL_INVALID_ENUM && err != AL_INVALID_VALUE;
        }

        private void deleteBufferOrDeferLocked(int bufId) {
            if (!deleteBufferSafely(bufId)) {
                Integer boxed = Integer.valueOf(bufId);
                pendingDeleteBuffers.add(boxed);
                failedDeletesThisCall.add(boxed);
            }
        }

        private int reclaimStoppedLocked() {
            int reclaimed = 0;
            for (int i = 0; i < slots.size(); i++) {
                SourceSlot slot = slots.get(i);
                if (!slot.active) {
                    continue;
                }
                int state = backend.getSourcei(slot.sourceId, AL_SOURCE_STATE);
                if (state == AL_STOPPED || state == AL_INITIAL) {
                    if (slot.voiceId != 0L) {
                        SourceSlot mapped = voiceToSlot.get(Long.valueOf(slot.voiceId));
                        if (mapped == slot) {
                            voiceToSlot.remove(Long.valueOf(slot.voiceId));
                        }
                    }
                    backend.sourcei(slot.sourceId, AL_BUFFER, 0);
                    slot.active = false;
                    slot.bufferId = 0;
                    slot.voiceId = 0L;
                    slot.assetHash = 0L;
                    reclaimed++;
                }
            }
            reclaimedCount += reclaimed;
            return reclaimed;
        }

        private void stopAndDetachLocked(SourceSlot slot) {
            backend.sourceStop(slot.sourceId);
            backend.sourcei(slot.sourceId, AL_BUFFER, 0);
            slot.active = false;
            slot.bufferId = 0;
            slot.voiceId = 0L;
            slot.assetHash = 0L;
        }

        private SourceSlot acquireSlotLocked(long voiceId, long assetHash, boolean update) {
            if (voiceId != 0L) {
                SourceSlot existing = voiceToSlot.get(Long.valueOf(voiceId));
                if (existing != null && existing.active) {
                    if (update && existing.assetHash == assetHash) {
                        return existing;
                    }
                    voiceToSlot.remove(Long.valueOf(voiceId));
                    stopAndDetachLocked(existing);
                    return existing;
                }
            }
            for (int i = 0; i < slots.size(); i++) {
                SourceSlot slot = slots.get(i);
                if (!slot.active) {
                    return slot;
                }
            }
            if (slots.size() < maxSources) {
                int srcId = backend.genSource();
                if (srcId == 0) {
                    logError(diag, "SOUND_AL_GEN_SOURCE_FAILED", "alGenSources returned 0");
                    return null;
                }
                SourceSlot created = new SourceSlot(srcId);
                slots.add(created);
                return created;
            }
            // Evict the least-recently used active source.
            SourceSlot lru = slots.get(0);
            for (int i = 1; i < slots.size(); i++) {
                SourceSlot candidate = slots.get(i);
                if (candidate.lastUsedSeq < lru.lastUsedSeq) {
                    lru = candidate;
                }
            }
            if (lru.voiceId != 0L) {
                SourceSlot mapped = voiceToSlot.get(Long.valueOf(lru.voiceId));
                if (mapped == lru) {
                    voiceToSlot.remove(Long.valueOf(lru.voiceId));
                }
            }
            stopAndDetachLocked(lru);
            evictedCount++;
            return lru;
        }

        private int getOrUploadBufferLocked(long assetHash, PcmAudio pcm) {
            Long key = Long.valueOf(assetHash);
            Integer existing = bufferCache.get(key);
            if (existing != null) {
                return existing.intValue();
            }
            if (pcm == null) {
                return 0;
            }
            while (bufferCache.size() >= maxBuffers) {
                Iterator<Map.Entry<Long, Integer>> it = bufferCache.entrySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                Map.Entry<Long, Integer> eldest = it.next();
                int evictedBuf = eldest.getValue().intValue();
                it.remove();
                if (isBufferAttachedLocked(evictedBuf)) {
                    pendingDeleteBuffers.add(Integer.valueOf(evictedBuf));
                } else {
                    deleteBufferOrDeferLocked(evictedBuf);
                }
            }
            int bufId = backend.genBuffer();
            if (bufId == 0) {
                logError(diag, "SOUND_AL_GEN_BUFFER_FAILED", "alGenBuffers returned 0");
                return 0;
            }
            try {
                backend.bufferData(bufId, pcm.format, pcm.toDirectBuffer(), pcm.sampleRate);
                int err = backend.getError();
                if (err != AL_NO_ERROR) {
                    logError(diag, "SOUND_AL_BUFFER_ERROR",
                            "AL error 0x" + Integer.toHexString(err)
                                    + " uploading buffer for asset=0x" + Long.toHexString(assetHash));
                    deleteBufferOrDeferLocked(bufId);
                    return 0;
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                deleteBufferOrDeferLocked(bufId);
                logError(diag, "SOUND_AL_BUFFER_ERROR",
                        "alBufferData failed for asset=0x" + Long.toHexString(assetHash) + ": " + t);
                return 0;
            }
            bufferCache.put(key, Integer.valueOf(bufId));
            return bufId;
        }

        private boolean isBufferAttachedLocked(int bufId) {
            for (int i = 0; i < slots.size(); i++) {
                SourceSlot slot = slots.get(i);
                if (slot.active && slot.bufferId == bufId) {
                    return true;
                }
            }
            return false;
        }

        private void flushPendingDeleteBuffersLocked() {
            if (pendingDeleteBuffers.isEmpty()) {
                return;
            }
            Iterator<Integer> it = pendingDeleteBuffers.iterator();
            while (it.hasNext()) {
                Integer boxed = it.next();
                if (failedDeletesThisCall.contains(boxed)) {
                    continue;
                }
                int bufId = boxed.intValue();
                if (!isBufferAttachedLocked(bufId) && deleteBufferSafely(bufId)) {
                    it.remove();
                }
            }
        }

        private void applySourceParamsLocked(int srcId, SoundCommand cmd) {
            float volume = clamp(cmd.volume, MIN_VOLUME, MAX_VOLUME);
            float pitch = clamp(cmd.pitch, MIN_PITCH, MAX_PITCH);
            backend.sourcef(srcId, AL_GAIN, volume);
            backend.sourcef(srcId, AL_PITCH, pitch);
            backend.sourcei(srcId, AL_LOOPING, cmd.loop ? AL_TRUE : AL_FALSE);
            if (cmd.relative) {
                backend.sourcei(srcId, AL_SOURCE_RELATIVE, AL_TRUE);
                backend.source3f(srcId, AL_POSITION, 0.0f, 0.0f, 0.0f);
                backend.sourcef(srcId, AL_ROLLOFF_FACTOR, 0.0f);
            } else {
                backend.sourcei(srcId, AL_SOURCE_RELATIVE, AL_FALSE);
                backend.source3f(srcId, AL_POSITION, cmd.x, cmd.y, cmd.z);
                backend.sourcef(srcId, AL_ROLLOFF_FACTOR, 1.0f);
                backend.sourcef(srcId, AL_REFERENCE_DISTANCE, 1.0f);
                backend.sourcef(srcId, AL_MAX_DISTANCE, Math.max(16.0f, 16.0f * volume));
            }
        }
    }

    /** Internal contract for SymbolTable-bound Minecraft sound manager dispatch. */
    private interface MinecraftSoundBackend {
        Object resolveSoundManager(HostDiagRing diag);

        Object createSoundInstance(String soundId, SoundCommand cmd, float volume, float pitch, HostDiagRing diag)
                throws Throwable;

        void playInstance(Object soundManager, Object soundInstance) throws Throwable;

        void stopInstance(Object soundManager, Object soundInstance) throws Throwable;

        void stopAll(Object soundManager) throws Throwable;

        Collection<?> getAvailableSounds(Object soundManager) throws Throwable;
    }

    /** Modern (1.21.1 / 26.1.2) Minecraft SoundManager handle bundle. */
    private static final class ModernMinecraftSoundBackend implements MinecraftSoundBackend {
        private final Supplier<Object> minecraftSupplier;
        private final MethodHandle mcGetInstance;
        private final MethodHandle mcGetSoundManager;
        private final MethodHandle smPlay;
        private final MethodHandle smStopInstance;
        private final MethodHandle smStopAll;
        private final MethodHandle smGetAvailableSounds;
        private final MethodHandle idTryParse;
        private final MethodHandle soundEventCreate;
        private final Object[] soundSources;
        private final Object[] attenuations;
        private final MethodHandle randomCreate;
        private final MethodHandle ssiForUi;
        private final MethodHandle ssiCtorPos;
        private final MethodHandle ssiCtorFull;

        ModernMinecraftSoundBackend(
                Supplier<Object> minecraftSupplier,
                MethodHandle mcGetInstance,
                MethodHandle mcGetSoundManager,
                MethodHandle smPlay,
                MethodHandle smStopInstance,
                MethodHandle smStopAll,
                MethodHandle smGetAvailableSounds,
                MethodHandle idTryParse,
                MethodHandle soundEventCreate,
                Object[] soundSources,
                Object[] attenuations,
                MethodHandle randomCreate,
                MethodHandle ssiForUi,
                MethodHandle ssiCtorPos,
                MethodHandle ssiCtorFull) {
            this.minecraftSupplier = minecraftSupplier;
            this.mcGetInstance = mcGetInstance;
            this.mcGetSoundManager = mcGetSoundManager;
            this.smPlay = smPlay;
            this.smStopInstance = smStopInstance;
            this.smStopAll = smStopAll;
            this.smGetAvailableSounds = smGetAvailableSounds;
            this.idTryParse = idTryParse;
            this.soundEventCreate = soundEventCreate;
            this.soundSources = soundSources;
            this.attenuations = attenuations;
            this.randomCreate = randomCreate;
            this.ssiForUi = ssiForUi;
            this.ssiCtorPos = ssiCtorPos;
            this.ssiCtorFull = ssiCtorFull;
        }

        static ModernMinecraftSoundBackend bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Supplier<Object> minecraftSupplier,
                HostDiagRing diag) {
            boolean is26 = Integer.compareUnsigned(symbols.mcCode(), SymbolTable.IDENTITY_MIN_MC_CODE) >= 0;
            String idClass = is26 ? MC_IDENTIFIER_26 : MC_RESOURCE_LOCATION_121;

            MethodHandle getInstance = null;
            if (minecraftSupplier == null) {
                MethodHandle raw = bindMethodOptional(
                        symbols, loader, lookup, MC_MINECRAFT, "getInstance",
                        "()L" + MC_MINECRAFT + ";", true, diag);
                if (raw != null) {
                    getInstance = raw.asType(MethodType.methodType(Object.class));
                }
            }
            MethodHandle getSoundManager = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_MINECRAFT, "getSoundManager",
                            "()L" + MC_SOUND_MANAGER + ";", false, diag),
                    MethodType.methodType(Object.class, Object.class));

            String playDesc26 = "(L" + MC_SOUND_INSTANCE + ";)L" + MC_SOUND_ENGINE_PLAY_RESULT + ";";
            String playDesc21 = "(L" + MC_SOUND_INSTANCE + ";)V";
            MethodHandle rawPlay = bindMethodOptional(
                    symbols, loader, lookup, MC_SOUND_MANAGER, "play", is26 ? playDesc26 : playDesc21, false, diag);
            if (rawPlay == null) {
                rawPlay = bindMethodOptional(
                        symbols, loader, lookup, MC_SOUND_MANAGER, "play", is26 ? playDesc21 : playDesc26, false, diag);
            }
            MethodHandle smPlay = adaptOptional(rawPlay, MethodType.methodType(void.class, Object.class, Object.class));

            MethodHandle smStopInstance = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_MANAGER, "stop",
                            "(L" + MC_SOUND_INSTANCE + ";)V", false, diag),
                    MethodType.methodType(void.class, Object.class, Object.class));
            MethodHandle smStopAll = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_MANAGER, "stop", "()V", false, diag),
                    MethodType.methodType(void.class, Object.class));
            MethodHandle smAvailable = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_MANAGER, "getAvailableSounds",
                            "()Ljava/util/Collection;", false, diag),
                    MethodType.methodType(Object.class, Object.class));

            MethodHandle idTryParse = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, idClass, "tryParse",
                            "(Ljava/lang/String;)L" + idClass + ";", true, diag),
                    MethodType.methodType(Object.class, String.class));

            MethodHandle soundEventCreate = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_EVENT, "createVariableRangeEvent",
                            "(L" + idClass + ";)L" + MC_SOUND_EVENT + ";", true, diag),
                    MethodType.methodType(Object.class, Object.class));

            Object[] soundSources = resolveEnumConstants(symbols, loader, MC_SOUND_SOURCE, diag);
            Object[] attenuations = resolveEnumConstants(symbols, loader, MC_SOUND_ATTENUATION, diag);

            MethodHandle rawRandom = bindMethodOptional(
                    symbols, loader, lookup, MC_SOUND_INSTANCE, "createUnseededRandom",
                    "()L" + MC_RANDOM_SOURCE + ";", true, diag);
            if (rawRandom == null) {
                rawRandom = bindMethodOptional(
                        symbols, loader, lookup, MC_RANDOM_SOURCE, "create",
                        "()L" + MC_RANDOM_SOURCE + ";", true, diag);
            }
            MethodHandle randomCreate = adaptOptional(rawRandom, MethodType.methodType(Object.class));

            MethodHandle ssiForUi = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SIMPLE_SOUND_INSTANCE, "forUI",
                            "(L" + MC_SOUND_EVENT + ";FF)L" + MC_SIMPLE_SOUND_INSTANCE + ";", true, diag),
                    MethodType.methodType(Object.class, Object.class, float.class, float.class));

            MethodHandle ssiCtorPos = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SIMPLE_SOUND_INSTANCE, "<init>",
                            "(L" + MC_SOUND_EVENT + ";L" + MC_SOUND_SOURCE + ";FFL"
                                    + MC_RANDOM_SOURCE + ";DDD)V",
                            false, diag),
                    MethodType.methodType(Object.class, Object.class, Object.class,
                            float.class, float.class, Object.class, double.class, double.class, double.class));

            MethodHandle ssiCtorFull = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SIMPLE_SOUND_INSTANCE, "<init>",
                            "(L" + idClass + ";L" + MC_SOUND_SOURCE + ";FFL" + MC_RANDOM_SOURCE
                                    + ";ZIL" + MC_SOUND_ATTENUATION + ";DDDZ)V",
                            false, diag),
                    MethodType.methodType(Object.class, Object.class, Object.class,
                            float.class, float.class, Object.class, boolean.class, int.class,
                            Object.class, double.class, double.class, double.class, boolean.class));

            List<String> missing = new ArrayList<String>();
            if (minecraftSupplier == null && getInstance == null) {
                missing.add("Minecraft.getInstance");
            }
            if (getSoundManager == null) {
                missing.add("Minecraft.getSoundManager");
            }
            if (smPlay == null) {
                missing.add("SoundManager.play");
            }
            if (idTryParse == null) {
                missing.add(idClass + ".tryParse");
            }
            if (ssiForUi == null && ssiCtorPos == null && ssiCtorFull == null) {
                missing.add("SimpleSoundInstance factory/ctor");
            }
            if (!missing.isEmpty()) {
                logWarn(diag, "SOUND_MC_BIND_FAILED",
                        "Missing modern Minecraft sound symbols (mc_code=" + symbols.mcCode()
                                + "): " + String.join(", ", missing));
                return null;
            }
            return new ModernMinecraftSoundBackend(
                    minecraftSupplier, getInstance, getSoundManager,
                    smPlay, smStopInstance, smStopAll, smAvailable,
                    idTryParse, soundEventCreate, soundSources, attenuations,
                    randomCreate, ssiForUi, ssiCtorPos, ssiCtorFull);
        }

        @Override
        public Object resolveSoundManager(HostDiagRing diag) {
            try {
                Object mc = minecraftSupplier != null
                        ? minecraftSupplier.get()
                        : (mcGetInstance != null ? (Object) mcGetInstance.invokeExact() : null);
                if (mc == null) {
                    return null;
                }
                return (Object) mcGetSoundManager.invokeExact(mc);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SOUND_MC_MANAGER_FAILED", "getSoundManager() failed: " + t);
                return null;
            }
        }

        @Override
        public Object createSoundInstance(
                String soundId, SoundCommand cmd, float volume, float pitch, HostDiagRing diag) throws Throwable {
            Object id = (Object) idTryParse.invokeExact(soundId);
            if (id == null) {
                logWarn(diag, "SOUND_INVALID_ID", "Minecraft rejected sound id: " + soundId);
                return null;
            }
            Object source = (soundSources != null && soundSources.length > 0)
                    ? soundSources[Math.min(clampCategory(cmd.category), soundSources.length - 1)]
                    : null;

            if (cmd.relative) {
                // Note: SimpleSoundInstance.forUI(SoundEvent, pitch, volume) takes pitch first.
                if (!cmd.loop && cmd.category == CATEGORY_MASTER && ssiForUi != null && soundEventCreate != null) {
                    Object event = (Object) soundEventCreate.invokeExact(id);
                    return (Object) ssiForUi.invokeExact(event, pitch, volume);
                }
                if (ssiCtorFull != null && source != null && randomCreate != null
                        && attenuations != null && attenuations.length > 0) {
                    Object random = (Object) randomCreate.invokeExact();
                    return (Object) ssiCtorFull.invokeExact(
                            id, source, volume, pitch, random, cmd.loop, 0,
                            attenuations[0], 0.0d, 0.0d, 0.0d, true);
                }
                if (ssiForUi != null && soundEventCreate != null) {
                    Object event = (Object) soundEventCreate.invokeExact(id);
                    return (Object) ssiForUi.invokeExact(event, pitch, volume);
                }
                logWarn(diag, "SOUND_MC_UNSUPPORTED_MODE", "No UI SimpleSoundInstance binding available");
                return null;
            }

            if (cmd.loop && ssiCtorFull != null && source != null && randomCreate != null
                    && attenuations != null && attenuations.length > 1) {
                Object random = (Object) randomCreate.invokeExact();
                return (Object) ssiCtorFull.invokeExact(
                        id, source, volume, pitch, random, true, 0,
                        attenuations[1], (double) cmd.x, (double) cmd.y, (double) cmd.z, false);
            }
            if (ssiCtorPos != null && soundEventCreate != null && source != null && randomCreate != null) {
                Object event = (Object) soundEventCreate.invokeExact(id);
                Object random = (Object) randomCreate.invokeExact();
                return (Object) ssiCtorPos.invokeExact(
                        event, source, volume, pitch, random,
                        (double) cmd.x, (double) cmd.y, (double) cmd.z);
            }
            if (ssiCtorFull != null && source != null && randomCreate != null
                    && attenuations != null && attenuations.length > 1) {
                Object random = (Object) randomCreate.invokeExact();
                return (Object) ssiCtorFull.invokeExact(
                        id, source, volume, pitch, random, cmd.loop, 0,
                        attenuations[1], (double) cmd.x, (double) cmd.y, (double) cmd.z, false);
            }
            logWarn(diag, "SOUND_MC_UNSUPPORTED_MODE", "No positional SimpleSoundInstance binding available");
            return null;
        }

        @Override
        public void playInstance(Object soundManager, Object soundInstance) throws Throwable {
            smPlay.invokeExact(soundManager, soundInstance);
        }

        @Override
        public void stopInstance(Object soundManager, Object soundInstance) throws Throwable {
            if (smStopInstance != null && soundInstance != null) {
                smStopInstance.invokeExact(soundManager, soundInstance);
            }
        }

        @Override
        public void stopAll(Object soundManager) throws Throwable {
            if (smStopAll != null) {
                smStopAll.invokeExact(soundManager);
            }
        }

        @Override
        public Collection<?> getAvailableSounds(Object soundManager) throws Throwable {
            if (smGetAvailableSounds == null) {
                return null;
            }
            Object raw = (Object) smGetAvailableSounds.invokeExact(soundManager);
            return raw instanceof Collection<?> ? (Collection<?>) raw : null;
        }
    }

    /** Legacy (1.7.10) Minecraft SoundHandler / PositionedSoundRecord handle bundle. */
    private static final class Legacy17MinecraftSoundBackend implements MinecraftSoundBackend {
        private final Supplier<Object> minecraftSupplier;
        private final MethodHandle mcGetInstance;
        private final MethodHandle mcGetSoundHandler;
        private final MethodHandle shPlaySound;
        private final MethodHandle shStopSound;
        private final MethodHandle shStopSounds;
        private final MethodHandle rlCtor;
        private final MethodHandle psrCtorPos;
        private final MethodHandle psrForUi;

        Legacy17MinecraftSoundBackend(
                Supplier<Object> minecraftSupplier,
                MethodHandle mcGetInstance,
                MethodHandle mcGetSoundHandler,
                MethodHandle shPlaySound,
                MethodHandle shStopSound,
                MethodHandle shStopSounds,
                MethodHandle rlCtor,
                MethodHandle psrCtorPos,
                MethodHandle psrForUi) {
            this.minecraftSupplier = minecraftSupplier;
            this.mcGetInstance = mcGetInstance;
            this.mcGetSoundHandler = mcGetSoundHandler;
            this.shPlaySound = shPlaySound;
            this.shStopSound = shStopSound;
            this.shStopSounds = shStopSounds;
            this.rlCtor = rlCtor;
            this.psrCtorPos = psrCtorPos;
            this.psrForUi = psrForUi;
        }

        static Legacy17MinecraftSoundBackend bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Supplier<Object> minecraftSupplier,
                HostDiagRing diag) {
            MethodHandle getInstance = null;
            if (minecraftSupplier == null) {
                MethodHandle raw = bindMethodOptional(
                        symbols, loader, lookup, MC_MINECRAFT, "getMinecraft",
                        "()L" + MC_MINECRAFT + ";", true, diag);
                if (raw == null) {
                    raw = bindFieldGetterOptional(symbols, loader, lookup, MC_MINECRAFT, "theMinecraft", true, diag);
                }
                getInstance = adaptOptional(raw, MethodType.methodType(Object.class));
            }

            MethodHandle getSoundHandler = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_MINECRAFT, "getSoundHandler",
                            "()L" + MC_SOUND_HANDLER_17 + ";", false, diag),
                    MethodType.methodType(Object.class, Object.class));
            MethodHandle playSound = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_HANDLER_17, "playSound",
                            "(L" + MC_ISOUND_17 + ";)V", false, diag),
                    MethodType.methodType(void.class, Object.class, Object.class));
            MethodHandle stopSound = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_HANDLER_17, "stopSound",
                            "(L" + MC_ISOUND_17 + ";)V", false, diag),
                    MethodType.methodType(void.class, Object.class, Object.class));
            MethodHandle stopSounds = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_SOUND_HANDLER_17, "stopSounds",
                            "()V", false, diag),
                    MethodType.methodType(void.class, Object.class));
            MethodHandle rlCtor = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_RESOURCE_LOCATION_17, "<init>",
                            "(Ljava/lang/String;)V", false, diag),
                    MethodType.methodType(Object.class, String.class));
            MethodHandle psrCtorPos = adaptOptional(
                    bindMethodOptional(symbols, loader, lookup, MC_POSITIONED_SOUND_RECORD_17, "<init>",
                            "(L" + MC_RESOURCE_LOCATION_17 + ";FFFFF)V", false, diag),
                    MethodType.methodType(Object.class, Object.class,
                            float.class, float.class, float.class, float.class, float.class));

            String uiDesc = "(L" + MC_RESOURCE_LOCATION_17 + ";F)L" + MC_POSITIONED_SOUND_RECORD_17 + ";";
            MethodHandle rawUi = bindMethodOptional(
                    symbols, loader, lookup, MC_POSITIONED_SOUND_RECORD_17, "func_147674_a", uiDesc, true, diag);
            if (rawUi == null) {
                rawUi = bindMethodOptional(
                        symbols, loader, lookup, MC_POSITIONED_SOUND_RECORD_17, "create", uiDesc, true, diag);
            }
            MethodHandle psrForUi = adaptOptional(rawUi, MethodType.methodType(Object.class, Object.class, float.class));

            List<String> missing = new ArrayList<String>();
            if (minecraftSupplier == null && getInstance == null) {
                missing.add("Minecraft.getMinecraft");
            }
            if (getSoundHandler == null) {
                missing.add("Minecraft.getSoundHandler");
            }
            if (playSound == null) {
                missing.add("SoundHandler.playSound");
            }
            if (rlCtor == null) {
                missing.add("ResourceLocation.<init>");
            }
            if (psrCtorPos == null && psrForUi == null) {
                missing.add("PositionedSoundRecord ctor/factory");
            }
            if (!missing.isEmpty()) {
                logWarn(diag, "SOUND_MC_BIND_FAILED",
                        "Missing 1.7.10 Minecraft sound symbols: " + String.join(", ", missing));
                return null;
            }
            return new Legacy17MinecraftSoundBackend(
                    minecraftSupplier, getInstance, getSoundHandler,
                    playSound, stopSound, stopSounds, rlCtor, psrCtorPos, psrForUi);
        }

        @Override
        public Object resolveSoundManager(HostDiagRing diag) {
            try {
                Object mc = minecraftSupplier != null
                        ? minecraftSupplier.get()
                        : (mcGetInstance != null ? (Object) mcGetInstance.invokeExact() : null);
                if (mc == null) {
                    return null;
                }
                return (Object) mcGetSoundHandler.invokeExact(mc);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SOUND_MC_MANAGER_FAILED", "getSoundHandler() failed: " + t);
                return null;
            }
        }

        @Override
        public Object createSoundInstance(
                String soundId, SoundCommand cmd, float volume, float pitch, HostDiagRing diag) throws Throwable {
            Object rl = (Object) rlCtor.invokeExact(soundId);
            if (rl == null) {
                return null;
            }
            if (cmd.relative && psrForUi != null) {
                return (Object) psrForUi.invokeExact(rl, pitch);
            }
            if (psrCtorPos != null) {
                return (Object) psrCtorPos.invokeExact(rl, volume, pitch, cmd.x, cmd.y, cmd.z);
            }
            if (psrForUi != null) {
                return (Object) psrForUi.invokeExact(rl, pitch);
            }
            return null;
        }

        @Override
        public void playInstance(Object soundManager, Object soundInstance) throws Throwable {
            shPlaySound.invokeExact(soundManager, soundInstance);
        }

        @Override
        public void stopInstance(Object soundManager, Object soundInstance) throws Throwable {
            if (shStopSound != null && soundInstance != null) {
                shStopSound.invokeExact(soundManager, soundInstance);
            }
        }

        @Override
        public void stopAll(Object soundManager) throws Throwable {
            if (shStopSounds != null) {
                shStopSounds.invokeExact(soundManager);
            }
        }

        @Override
        public Collection<?> getAvailableSounds(Object soundManager) {
            return null;
        }
    }

    /**
     * Real {@link SoundDispatcher} dispatching {@link #CMD_SOUND} through
     * Minecraft's {@code SoundManager.play(SoundInstance)} (or 1.7.10
     * {@code SoundHandler.playSound(ISound)} with {@code PositionedSoundRecord})
     * via {@link SymbolTable}-bound {@link MethodHandle}s, and
     * {@link #CMD_PLAY_SOUND_OGG} through a bounded LRU OpenAL {@code AL10}
     * {@link OpenAlSourcePool} ({@value #MAX_CONCURRENT_SOURCES} concurrent sources).
     */
    public static final class MinecraftSoundDispatcher implements SoundDispatcher {
        private final MinecraftSoundBackend mcBackend;
        private final OpenAlSourcePool openAlPool;
        private final HostDiagRing diag;
        private final VirtualPackV2 virtualPack;

        private final ConcurrentHashMap<Long, String> soundIdsByHash = new ConcurrentHashMap<Long, String>();
        private final ConcurrentHashMap<Long, PcmAudio> registeredPcm = new ConcurrentHashMap<Long, PcmAudio>();
        private final ConcurrentHashMap<Long, byte[]> registeredRawAssets = new ConcurrentHashMap<Long, byte[]>();
        private final Object packIndexLock = new Object();
        private final Map<VirtualPackV2, Set<Long>> indexedPackHashes = new WeakHashMap<VirtualPackV2, Set<Long>>();
        private final Map<VirtualPackV2, Set<String>> indexedPackIds = new WeakHashMap<VirtualPackV2, Set<String>>();

        private final Object mcVoiceLock = new Object();
        private final LinkedHashMap<Long, Object> trackedMcVoices =
                new LinkedHashMap<Long, Object>(64, 0.75f, true);
        private final IdentityHashMap<Object, Boolean> stoppingMcVoices =
                new IdentityHashMap<Object, Boolean>(8);
        private final IdentityHashMap<Object, Boolean> reservedStopMcVoices =
                new IdentityHashMap<Object, Boolean>(8);
        private final IdentityHashMap<Object, Long> failedStopMcVoices =
                new IdentityHashMap<Object, Long>(8);

        private static final class PendingStop {
            final Object handle;
            final Long key;
            boolean stopped;

            PendingStop(Object handle, Long key) {
                this.handle = handle;
                this.key = key;
            }
        }

        private volatile SoundIdResolver soundIdResolver;
        private volatile PcmAssetResolver pcmAssetResolver;
        private volatile AudioAssetLoader audioAssetLoader;
        private volatile OggDecoder oggDecoder;
        private volatile boolean mcSoundIndexLoaded;
        private volatile boolean shutdown;

        private final AtomicLong dispatchedCount = new AtomicLong();
        private final AtomicLong failedCount = new AtomicLong();
        private final AtomicLong droppedNoContextCount = new AtomicLong();

        private MinecraftSoundDispatcher(
                MinecraftSoundBackend mcBackend,
                OpenAlSourcePool openAlPool,
                VirtualPackV2 virtualPack,
                OggDecoder defaultOggDecoder,
                HostDiagRing diag) {
            this.mcBackend = mcBackend;
            this.openAlPool = openAlPool;
            this.virtualPack = virtualPack;
            this.oggDecoder = defaultOggDecoder;
            this.diag = diag;
            if (virtualPack != null) {
                indexVirtualPack(virtualPack);
            }
        }

        /** Binds Minecraft sound handles and LWJGL OpenAL / STBVorbis helpers from {@code loader}. */
        public static MinecraftSoundDispatcher bind(SymbolTable symbols, ClassLoader loader, HostDiagRing diag) {
            return bind(symbols, loader, MethodHandles.publicLookup(), null, null, null, diag);
        }

        /** Binds Minecraft sound handles, virtual pack asset indexing, and LWJGL OpenAL helpers. */
        public static MinecraftSoundDispatcher bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Supplier<Object> minecraftSupplier,
                VirtualPackV2 virtualPack,
                HostDiagRing diag) {
            return bind(symbols, loader, lookup, minecraftSupplier, virtualPack, null, diag);
        }

        /**
         * Binds Minecraft sound handles via {@link SymbolTable} using an optional
         * explicit {@link OpenAlBackend} (falling back to {@link LwjglOpenAlBackend#bind}).
         */
        public static MinecraftSoundDispatcher bind(
                SymbolTable symbols,
                ClassLoader loader,
                MethodHandles.Lookup lookup,
                Supplier<Object> minecraftSupplier,
                VirtualPackV2 virtualPack,
                OpenAlBackend openAlBackend,
                HostDiagRing diag) {
            Objects.requireNonNull(symbols, "symbols");
            ClassLoader cl = loader != null ? loader : SoundCommandQueue.class.getClassLoader();
            MethodHandles.Lookup lk = lookup != null ? lookup : MethodHandles.publicLookup();

            MinecraftSoundBackend mc = (symbols.mcCode() == HostAbi.MC_1_7_10)
                    ? Legacy17MinecraftSoundBackend.bind(symbols, cl, lk, minecraftSupplier, diag)
                    : ModernMinecraftSoundBackend.bind(symbols, cl, lk, minecraftSupplier, diag);

            OpenAlBackend al = openAlBackend != null ? openAlBackend : LwjglOpenAlBackend.bind(cl, diag);
            OpenAlSourcePool pool = al != null ? new OpenAlSourcePool(al, diag) : null;
            OggDecoder decoder = StbVorbisOggDecoder.bind(cl, diag);
            return new MinecraftSoundDispatcher(mc, pool, virtualPack, decoder, diag);
        }

        /** Creates a dispatcher backed solely by the given {@link OpenAlBackend}. */
        public static MinecraftSoundDispatcher forOpenAl(OpenAlBackend backend, HostDiagRing diag) {
            return forOpenAl(backend, MAX_CONCURRENT_SOURCES, MAX_CACHED_BUFFERS, diag);
        }

        /** Creates a dispatcher backed solely by {@code backend} with explicit pool bounds. */
        public static MinecraftSoundDispatcher forOpenAl(
                OpenAlBackend backend, int maxSources, int maxBuffers, HostDiagRing diag) {
            Objects.requireNonNull(backend, "backend");
            return new MinecraftSoundDispatcher(
                    null, new OpenAlSourcePool(backend, maxSources, maxBuffers, diag), null, null, diag);
        }

        /** Registers a sound event or asset ID under its canonical {@code xxh64} hash. */
        public void registerSoundId(String soundId) {
            if (soundId == null || soundId.isEmpty()) {
                return;
            }
            registerSoundId(Xxh64.hash(soundId), soundId);
        }

        /** Registers an explicit {@code soundHash -> soundId} mapping. */
        public void registerSoundId(long soundHash, String soundId) {
            if (soundId == null || soundId.isEmpty()) {
                return;
            }
            String previous = soundIdsByHash.put(Long.valueOf(soundHash), soundId);
            if (openAlPool != null && !soundId.equals(previous)) {
                openAlPool.invalidateBuffer(soundHash);
            }
        }

        /** Registers a collection of sound event or asset IDs. */
        public void registerSoundIds(Collection<String> soundIds) {
            if (soundIds == null) {
                return;
            }
            for (String id : soundIds) {
                registerSoundId(id);
            }
        }

        /** Sets a fallback resolver queried when {@code soundHash} is not in the local table. */
        public void setSoundIdResolver(SoundIdResolver resolver) {
            this.soundIdResolver = resolver;
        }

        /** Registers pre-decoded PCM audio under {@code xxh64(assetId)}. */
        public void registerPcmAsset(String assetId, PcmAudio pcm) {
            Objects.requireNonNull(assetId, "assetId");
            registerPcmAsset(Xxh64.hash(assetId), pcm);
        }

        /** Registers pre-decoded PCM audio under an explicit {@code assetHash}. */
        public void registerPcmAsset(long assetHash, PcmAudio pcm) {
            Objects.requireNonNull(pcm, "pcm");
            registeredPcm.put(Long.valueOf(assetHash), pcm);
            if (openAlPool != null) {
                openAlPool.invalidateBuffer(assetHash);
            }
        }

        /** Sets a dynamic resolver for pre-decoded {@link PcmAudio} buffers. */
        public void setPcmAssetResolver(PcmAssetResolver resolver) {
            this.pcmAssetResolver = resolver;
        }

        /** Registers raw encoded audio bytes (for example Ogg Vorbis) under {@code xxh64(assetId)}. */
        public void registerAudioAsset(String assetId, byte[] encodedBytes) {
            Objects.requireNonNull(assetId, "assetId");
            registerSoundId(assetId);
            registerAudioAsset(Xxh64.hash(assetId), encodedBytes);
        }

        /** Registers raw encoded audio bytes under an explicit {@code assetHash}. */
        public void registerAudioAsset(long assetHash, byte[] encodedBytes) {
            Objects.requireNonNull(encodedBytes, "encodedBytes");
            if (encodedBytes.length > MAX_AUDIO_ASSET_BYTES) {
                throw new IllegalArgumentException("Audio asset exceeds limit: " + encodedBytes.length);
            }
            registeredRawAssets.put(Long.valueOf(assetHash), encodedBytes.clone());
            if (openAlPool != null) {
                openAlPool.invalidateBuffer(assetHash);
            }
        }

        /** Sets a custom raw audio asset loader (queried before {@link VirtualPackV2}). */
        public void setAudioAssetLoader(AudioAssetLoader loader) {
            this.audioAssetLoader = loader;
        }

        /** Overrides the Ogg Vorbis decoder (defaults to LWJGL 3 {@link StbVorbisOggDecoder}). */
        public void setOggDecoder(OggDecoder decoder) {
            this.oggDecoder = decoder;
        }

        /**
         * Indexes {@code assets/<ns>/sounds/**} paths and top-level event keys from
         * {@code assets/<ns>/sounds.json} in {@code pack}. Returns the number of IDs registered.
         */
        public int indexVirtualPack(VirtualPackV2 pack) {
            if (pack == null) {
                return 0;
            }
            int added = 0;
            Set<Long> nextHashes = new HashSet<Long>();
            Set<String> nextIds = new HashSet<String>();
            Set<Long> affected;
            synchronized (packIndexLock) {
                for (String ns : pack.getNamespaces(false)) {
                    List<String> paths = pack.listPaths(ns, "sounds/");
                    for (int i = 0; i < paths.size(); i++) {
                        String rel = paths.get(i);
                        String colonId = ns + ":" + rel;
                        String fullKey = "assets/" + ns + "/" + rel;
                        Long colonHash = Long.valueOf(Xxh64.hash(colonId));
                        Long fullHash = Long.valueOf(Xxh64.hash(fullKey));
                        soundIdsByHash.put(colonHash, colonId);
                        soundIdsByHash.put(fullHash, colonId);
                        nextHashes.add(colonHash);
                        nextHashes.add(fullHash);
                        nextIds.add(colonId);
                        nextIds.add(fullKey);
                        added++;
                    }
                    byte[] soundsJson = pack.getResource(ns, "sounds.json");
                    if (soundsJson != null && soundsJson.length > 0) {
                        List<String> keys = scanTopLevelJsonKeys(new String(soundsJson, StandardCharsets.UTF_8));
                        for (int i = 0; i < keys.size(); i++) {
                            String key = keys.get(i);
                            if (!key.isEmpty()) {
                                String eventId = key.indexOf(':') >= 0 ? key : (ns + ":" + key);
                                Long eventHash = Long.valueOf(Xxh64.hash(eventId));
                                soundIdsByHash.put(eventHash, eventId);
                                nextHashes.add(eventHash);
                                nextIds.add(eventId);
                                added++;
                            }
                        }
                    }
                }
                affected = new HashSet<Long>(nextHashes);
                Set<Long> previous = nextHashes.isEmpty()
                        ? indexedPackHashes.remove(pack)
                        : indexedPackHashes.put(pack, nextHashes);
                if (previous != null) {
                    affected.addAll(previous);
                }
                Set<String> affectedIds = new HashSet<String>(nextIds);
                Set<String> previousIds = nextIds.isEmpty()
                        ? indexedPackIds.remove(pack)
                        : indexedPackIds.put(pack, nextIds);
                if (previousIds != null) {
                    affectedIds.addAll(previousIds);
                }
                if (openAlPool != null && !affectedIds.isEmpty()) {
                    for (Map.Entry<Long, String> entry : soundIdsByHash.entrySet()) {
                        if (affectedIds.contains(entry.getValue())) {
                            affected.add(entry.getKey());
                        }
                    }
                }
            }
            if (openAlPool != null && !affected.isEmpty()) {
                openAlPool.invalidateBuffers(affected);
            }
            return added;
        }

        /** Marks the Minecraft {@code SoundManager.getAvailableSounds()} cache for re-indexing. */
        public void refreshMinecraftSoundIndex() {
            this.mcSoundIndexLoaded = false;
        }

        /** Reclaims stopped OpenAL sources back into the bounded pool. */
        public int reclaimStoppedSources() {
            return openAlPool != null ? openAlPool.reclaimStopped() : 0;
        }

        @Override
        public boolean isContextAvailable() {
            if (shutdown) {
                return false;
            }
            if (mcBackend != null && mcBackend.resolveSoundManager(diag) != null) {
                return true;
            }
            return openAlPool != null && openAlPool.hasCurrentContext();
        }

        @Override
        public DispatchResult dispatch(SoundCommand command) {
            if (shutdown) {
                logWarn(diag, "SOUND_DISPATCHER_SHUTDOWN", "Ignoring sound command after shutdown");
                failedCount.incrementAndGet();
                return DispatchResult.FAILED;
            }
            if (command == null) {
                logWarn(diag, "SOUND_CMD_NULL", "SoundCommand must not be null");
                failedCount.incrementAndGet();
                return DispatchResult.FAILED;
            }
            if (!isFinitePlayCommand(command)) {
                logWarn(diag, "SOUND_CMD_NON_FINITE", "Rejecting non-finite sound command: " + command);
                failedCount.incrementAndGet();
                return DispatchResult.FAILED;
            }

            DispatchResult result;
            try {
                if (command.oggAsset) {
                    result = dispatchOgg(command);
                } else {
                    result = dispatchMinecraft(command);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logError(diag, "SOUND_DISPATCH_ERROR", "Sound dispatch threw for " + command + ": " + t);
                result = DispatchResult.FAILED;
            }

            if (result == DispatchResult.DISPATCHED) {
                dispatchedCount.incrementAndGet();
            } else if (result == DispatchResult.DROPPED_NO_CONTEXT) {
                droppedNoContextCount.incrementAndGet();
            } else {
                failedCount.incrementAndGet();
            }
            return result;
        }

        private DispatchResult dispatchMinecraft(SoundCommand cmd) throws Throwable {
            Object soundManager = mcBackend != null ? mcBackend.resolveSoundManager(diag) : null;
            if (cmd.stop) {
                boolean anyContext = false;
                if (soundManager != null) {
                    anyContext = true;
                    stopMinecraftVoices(soundManager, cmd.voiceId);
                }
                if (openAlPool != null && openAlPool.hasCurrentContext()) {
                    anyContext = true;
                    openAlPool.stop(cmd.voiceId);
                }
                if (!anyContext) {
                    logInfo(diag, "SOUND_NO_CONTEXT", "Skipping CMD_SOUND stop: no SoundManager or OpenAL context");
                    return DispatchResult.DROPPED_NO_CONTEXT;
                }
                return DispatchResult.DISPATCHED;
            }

            if (cmd.update && cmd.voiceId != 0L && openAlPool != null && openAlPool.hasActiveVoice(cmd.voiceId)) {
                return openAlPool.update(cmd) ? DispatchResult.DISPATCHED : DispatchResult.FAILED;
            }

            if (soundManager == null) {
                logInfo(diag, "SOUND_NO_CONTEXT", "Skipping CMD_SOUND: Minecraft SoundManager unavailable");
                return DispatchResult.DROPPED_NO_CONTEXT;
            }

            if (cmd.update && cmd.voiceId != 0L) {
                synchronized (mcVoiceLock) {
                    if (trackedMcVoices.containsKey(Long.valueOf(cmd.voiceId))) {
                        // SimpleSoundInstance / PositionedSoundRecord are immutable once queued;
                        // avoid restarting an active looping voice on every modulation tick.
                        return DispatchResult.DISPATCHED;
                    }
                }
                if (!cmd.loop) {
                    logInfo(diag, "SOUND_VOICE_NOT_FOUND", "CMD_SOUND update for unknown voice=" + cmd.voiceId);
                    return DispatchResult.FAILED;
                }
            }

            String soundId = resolveSoundId(cmd.soundHash, soundManager);
            if (soundId == null || soundId.isEmpty()) {
                logWarn(diag, "SOUND_UNKNOWN_ID",
                        "No sound event ID registered for hash=0x" + Long.toHexString(cmd.soundHash));
                return DispatchResult.FAILED;
            }

            float volume = clamp(cmd.volume, MIN_VOLUME, MAX_VOLUME);
            float pitch = clamp(cmd.pitch, MIN_PITCH, MAX_PITCH);
            Object instance = mcBackend.createSoundInstance(soundId, cmd, volume, pitch, diag);
            if (instance == null) {
                return DispatchResult.FAILED;
            }

            final Long key = cmd.voiceId != 0L ? Long.valueOf(cmd.voiceId) : null;
            Object previous = null;
            Long evictedKey = null;
            Object evicted = null;
            List<PendingStop> pendingStops = null;
            boolean instanceTracked = false;
            if (key != null) {
                synchronized (mcVoiceLock) {
                    if (shutdown) {
                        return DispatchResult.FAILED;
                    }
                    pendingStops = new ArrayList<PendingStop>(4);
                    collectFailedStopsLocked(key, pendingStops);
                    Object current = trackedMcVoices.get(key);
                    boolean previousAlreadyStopping = false;
                    if (current != null) {
                        previous = current;
                        if (stoppingMcVoices.put(current, Boolean.TRUE) == null) {
                            pendingStops.add(new PendingStop(current, key));
                        } else {
                            previousAlreadyStopping = true;
                        }
                    }
                    int remaining = trackedMcVoices.size() - (previous != null ? 1 : 0);
                    int occupiedAfterOwnPrev = remaining
                            + (previousAlreadyStopping && needsRetryReservationLocked(previous) ? 1 : 0)
                            + retryUsedLocked();
                    if (occupiedAfterOwnPrev >= MAX_TRACKED_MC_VOICES) {
                        collectFailedStopsLocked(null, pendingStops);
                    }
                    if (remaining >= MAX_TRACKED_MC_VOICES) {
                        Iterator<Map.Entry<Long, Object>> it = trackedMcVoices.entrySet().iterator();
                        while (it.hasNext()) {
                            Map.Entry<Long, Object> entry = it.next();
                            if (!key.equals(entry.getKey())) {
                                evictedKey = entry.getKey();
                                evicted = entry.getValue();
                                if (evicted != null && stoppingMcVoices.put(evicted, Boolean.TRUE) == null) {
                                    pendingStops.add(new PendingStop(evicted, evictedKey));
                                }
                                break;
                            }
                        }
                    }
                    if (pendingStops.isEmpty()) {
                        // Any prior or evicted handle is already stopping; skip a second stopInstance
                        // and commit only if retry reservations remain before displacing any handle.
                        if (!tryCommitTrackedVoiceLocked(key, instance, previous, evictedKey, evicted)) {
                            return DispatchResult.FAILED;
                        }
                        instanceTracked = true;
                    }
                }
            }
            try {
                // Keep prior and evicted mappings tracked until stopInstance succeeds so a
                // failed stop never orphans a still-playing voice.
                if (pendingStops != null) {
                    for (int i = 0; i < pendingStops.size(); i++) {
                        PendingStop ps = pendingStops.get(i);
                        mcBackend.stopInstance(soundManager, ps.handle);
                        ps.stopped = true;
                    }
                }
                if (key != null && !instanceTracked) {
                    synchronized (mcVoiceLock) {
                        finishStopsLocked(pendingStops);
                        pendingStops.clear();
                        if (!tryCommitTrackedVoiceLocked(key, instance, previous, evictedKey, evicted)) {
                            // Another dispatch replaced the key, consumed capacity, or exhausted retry reservations.
                            return DispatchResult.FAILED;
                        }
                        instanceTracked = true;
                    }
                }
                mcBackend.playInstance(soundManager, instance);
            } catch (Throwable t) {
                if (key != null) {
                    synchronized (mcVoiceLock) {
                        if (pendingStops != null && !pendingStops.isEmpty()) {
                            finishStopsLocked(pendingStops);
                            pendingStops.clear();
                        }
                        if (instanceTracked && trackedMcVoices.get(key) == instance) {
                            removeTrackedLocked(key, instance);
                        }
                    }
                }
                throw t;
            }
            return DispatchResult.DISPATCHED;
        }

        private DispatchResult dispatchOgg(SoundCommand cmd) {
            if (openAlPool == null) {
                logInfo(diag, "SOUND_NO_CONTEXT", "Skipping CMD_PLAY_SOUND_OGG: OpenAL backend unavailable");
                return DispatchResult.DROPPED_NO_CONTEXT;
            }
            if (!openAlPool.hasCurrentContext()) {
                logInfo(diag, "SOUND_NO_CONTEXT", "Skipping CMD_PLAY_SOUND_OGG: no current ALC context");
                return DispatchResult.DROPPED_NO_CONTEXT;
            }
            if (cmd.stop) {
                return openAlPool.stop(cmd.voiceId);
            }
            if (cmd.update) {
                if (openAlPool.update(cmd)) {
                    return DispatchResult.DISPATCHED;
                }
                if (!cmd.loop) {
                    logInfo(diag, "SOUND_VOICE_NOT_FOUND", "CMD_PLAY_SOUND_OGG update for unknown voice=" + cmd.voiceId);
                    return DispatchResult.FAILED;
                }
            }
            for (int attempt = 0; attempt < 4; attempt++) {
                DispatchResult cached = openAlPool.playIfCached(cmd);
                if (cached != null) {
                    return cached;
                }
                long epoch = openAlPool.beginDecode(cmd.soundHash);
                if (epoch < 0L) {
                    return DispatchResult.FAILED;
                }
                try {
                    PcmAudio pcm = resolvePcmAudio(cmd.soundHash);
                    if (pcm == null) {
                        if (openAlPool.hasDecodeEpochChanged(cmd.soundHash, epoch)) {
                            continue;
                        }
                        return DispatchResult.FAILED;
                    }
                    DispatchResult played = openAlPool.playIfEpochMatches(cmd, pcm, epoch);
                    if (played != null) {
                        return played;
                    }
                } finally {
                    openAlPool.endDecode(cmd.soundHash);
                }
            }
            logWarn(diag, "SOUND_OGG_RETRY_EXHAUSTED",
                    "Concurrent buffer invalidation exhausted retries for asset=0x"
                            + Long.toHexString(cmd.soundHash));
            return DispatchResult.FAILED;
        }

        private String resolveSoundId(long soundHash, Object soundManager) {
            Long key = Long.valueOf(soundHash);
            String cached = soundIdsByHash.get(key);
            if (cached != null) {
                return cached;
            }
            SoundIdResolver resolver = this.soundIdResolver;
            if (resolver != null) {
                String resolved = resolver.resolveSoundId(soundHash);
                if (resolved != null && !resolved.isEmpty()) {
                    String existing = soundIdsByHash.putIfAbsent(key, resolved);
                    return existing != null ? existing : resolved;
                }
            }
            if (soundManager != null && mcBackend != null && !mcSoundIndexLoaded) {
                indexMinecraftAvailableSounds(soundManager);
                return soundIdsByHash.get(key);
            }
            return null;
        }

        private void indexMinecraftAvailableSounds(Object soundManager) {
            mcSoundIndexLoaded = true;
            try {
                Collection<?> available = mcBackend.getAvailableSounds(soundManager);
                if (available == null) {
                    return;
                }
                for (Object idObj : available) {
                    if (idObj != null) {
                        String id = idObj.toString();
                        if (!id.isEmpty()) {
                            soundIdsByHash.putIfAbsent(Long.valueOf(Xxh64.hash(id)), id);
                        }
                    }
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logWarn(diag, "SOUND_INDEX_FAILED", "getAvailableSounds() failed: " + t);
            }
        }

        private PcmAudio resolvePcmAudio(long assetHash) {
            Long key = Long.valueOf(assetHash);
            PcmAudio direct = registeredPcm.get(key);
            if (direct != null) {
                return direct;
            }
            String resolvedId = resolveSoundId(assetHash, null);
            PcmAssetResolver pcmResolver = this.pcmAssetResolver;
            if (pcmResolver != null) {
                PcmAudio resolved = pcmResolver.resolvePcm(assetHash, resolvedId);
                if (resolved != null) {
                    return resolved;
                }
            }

            byte[] encoded = registeredRawAssets.get(key);
            if (encoded == null) {
                AudioAssetLoader loader = this.audioAssetLoader;
                if (loader != null) {
                    encoded = loader.loadAssetBytes(assetHash, resolvedId);
                }
            }
            if (encoded == null && virtualPack != null && resolvedId != null) {
                encoded = loadFromVirtualPack(virtualPack, resolvedId);
            }
            if (encoded == null) {
                logWarn(diag, "SOUND_ASSET_MISSING",
                        "No audio asset found for hash=0x" + Long.toHexString(assetHash)
                                + (resolvedId != null ? " id=" + resolvedId : ""));
                return null;
            }
            OggDecoder decoder = this.oggDecoder;
            if (decoder == null) {
                logWarn(diag, "SOUND_OGG_DECODER_MISSING",
                        "No Ogg decoder available for hash=0x" + Long.toHexString(assetHash));
                return null;
            }
            try {
                PcmAudio decoded = decoder.decode(encoded);
                if (decoded == null) {
                    logWarn(diag, "SOUND_OGG_DECODE_FAILED",
                            "Ogg decoder returned null for hash=0x" + Long.toHexString(assetHash));
                }
                return decoded;
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
                logError(diag, "SOUND_OGG_DECODE_FAILED",
                        "Ogg decode failed for hash=0x" + Long.toHexString(assetHash) + ": " + t);
                return null;
            }
        }

        private static byte[] loadFromVirtualPack(VirtualPackV2 pack, String resolvedId) {
            if (resolvedId.startsWith("assets/")) {
                String rest = resolvedId.substring("assets/".length());
                int slash = rest.indexOf('/');
                if (slash > 0 && slash < rest.length() - 1) {
                    return pack.getResource(rest.substring(0, slash), rest.substring(slash + 1));
                }
                return null;
            }
            int colon = resolvedId.indexOf(':');
            if (colon > 0 && colon < resolvedId.length() - 1) {
                return pack.getResource(resolvedId.substring(0, colon), resolvedId.substring(colon + 1));
            }
            return pack.getRaw(resolvedId);
        }

        private void collectFailedStopsLocked(Long filterKey, List<PendingStop> out) {
            if (failedStopMcVoices.isEmpty()) {
                return;
            }
            for (Map.Entry<Object, Long> entry : failedStopMcVoices.entrySet()) {
                Object handle = entry.getKey();
                Long handleKey = entry.getValue();
                if (filterKey != null && !filterKey.equals(handleKey)) {
                    continue;
                }
                if (handle != null && stoppingMcVoices.put(handle, Boolean.TRUE) == null) {
                    out.add(new PendingStop(handle, handleKey));
                }
            }
        }

        private boolean hasFailedStopForKeyLocked(Long key) {
            if (failedStopMcVoices.isEmpty() || key == null) {
                return false;
            }
            for (Long handleKey : failedStopMcVoices.values()) {
                if (key.equals(handleKey)) {
                    return true;
                }
            }
            return false;
        }

        private int retryUsedLocked() {
            return failedStopMcVoices.size() + reservedStopMcVoices.size();
        }

        private boolean needsRetryReservationLocked(Object handle) {
            return handle != null
                    && stoppingMcVoices.containsKey(handle)
                    && !failedStopMcVoices.containsKey(handle)
                    && !reservedStopMcVoices.containsKey(handle);
        }

        private void reserveDisplacedStopLocked(Object handle) {
            if (needsRetryReservationLocked(handle)) {
                reservedStopMcVoices.put(handle, Boolean.TRUE);
            }
        }

        private void removeTrackedLocked(Long key, Object handle) {
            trackedMcVoices.remove(key);
            reserveDisplacedStopLocked(handle);
        }

        private boolean tryCommitTrackedVoiceLocked(
                Long key, Object instance, Object previous, Long evictedKey, Object evicted) {
            if (shutdown || hasFailedStopForKeyLocked(key)) {
                return false;
            }
            boolean canDisplacePrev = previous != null
                    && trackedMcVoices.get(key) == previous
                    && stoppingMcVoices.containsKey(previous);
            if (!canDisplacePrev && trackedMcVoices.containsKey(key)) {
                return false;
            }
            boolean canDisplaceEvicted = evicted != null
                    && evictedKey != null
                    && !key.equals(evictedKey)
                    && trackedMcVoices.size() - (canDisplacePrev ? 1 : 0) >= MAX_TRACKED_MC_VOICES
                    && trackedMcVoices.get(evictedKey) == evicted
                    && stoppingMcVoices.containsKey(evicted);
            int removedCount = (canDisplacePrev ? 1 : 0) + (canDisplaceEvicted ? 1 : 0);
            int displacedNeed = 0;
            if (canDisplacePrev && needsRetryReservationLocked(previous)) {
                displacedNeed++;
            }
            if (canDisplaceEvicted && evicted != previous && needsRetryReservationLocked(evicted)) {
                displacedNeed++;
            }
            int nextTracked = trackedMcVoices.size() - removedCount + 1;
            int nextRetry = retryUsedLocked() + displacedNeed;
            if (nextTracked > MAX_TRACKED_MC_VOICES
                    || nextRetry > MAX_TRACKED_MC_VOICES
                    || nextTracked + nextRetry > MAX_TRACKED_MC_VOICES) {
                return false;
            }
            if (canDisplacePrev) {
                removeTrackedLocked(key, previous);
            }
            if (canDisplaceEvicted) {
                removeTrackedLocked(evictedKey, evicted);
            }
            trackedMcVoices.put(key, instance);
            return true;
        }

        private void collectAndClearTrackedStopsLocked(List<PendingStop> out) {
            for (Map.Entry<Long, Object> entry : trackedMcVoices.entrySet()) {
                Object candidate = entry.getValue();
                if (candidate != null) {
                    if (stoppingMcVoices.put(candidate, Boolean.TRUE) == null) {
                        out.add(new PendingStop(candidate, entry.getKey()));
                    }
                    reserveDisplacedStopLocked(candidate);
                }
            }
            trackedMcVoices.clear();
        }

        private void finishStopLocked(Object handle, Long key, boolean stopped) {
            stoppingMcVoices.remove(handle);
            boolean hadReservation = reservedStopMcVoices.remove(handle) != null;
            if (stopped) {
                failedStopMcVoices.remove(handle);
                if (key != null && trackedMcVoices.get(key) == handle) {
                    trackedMcVoices.remove(key);
                }
            } else if (key == null || trackedMcVoices.get(key) != handle) {
                if (hadReservation || failedStopMcVoices.containsKey(handle)) {
                    failedStopMcVoices.put(handle, key != null ? key : Long.valueOf(0L));
                }
            }
        }

        private void finishStopsLocked(List<PendingStop> stops) {
            if (stops == null) {
                return;
            }
            for (int i = 0; i < stops.size(); i++) {
                PendingStop ps = stops.get(i);
                finishStopLocked(ps.handle, ps.key, ps.stopped);
            }
        }

        private void finishStops(List<PendingStop> stops) {
            if (stops == null || stops.isEmpty()) {
                return;
            }
            synchronized (mcVoiceLock) {
                finishStopsLocked(stops);
            }
        }

        private void stopAllCollected(Object soundManager, List<PendingStop> toStop, boolean callStopAll) throws Throwable {
            Throwable firstError = null;
            try {
                if (callStopAll) {
                    mcBackend.stopAll(soundManager);
                }
                for (int i = 0; i < toStop.size(); i++) {
                    PendingStop ps = toStop.get(i);
                    try {
                        mcBackend.stopInstance(soundManager, ps.handle);
                        ps.stopped = true;
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError) {
                            throw (VirtualMachineError) t;
                        }
                        if (firstError == null) {
                            firstError = t;
                        } else if (firstError != t) {
                            firstError.addSuppressed(t);
                        }
                    }
                }
            } finally {
                finishStops(toStop);
            }
            if (firstError != null) {
                throw firstError;
            }
        }

        private void stopMinecraftVoices(Object soundManager, long voiceId) throws Throwable {
            if (voiceId == 0L) {
                List<PendingStop> snapshot = new ArrayList<PendingStop>();
                synchronized (mcVoiceLock) {
                    collectFailedStopsLocked(null, snapshot);
                    collectAndClearTrackedStopsLocked(snapshot);
                }
                stopAllCollected(soundManager, snapshot, true);
                return;
            }
            final Long key = Long.valueOf(voiceId);
            final List<PendingStop> toStop = new ArrayList<PendingStop>(2);
            synchronized (mcVoiceLock) {
                collectFailedStopsLocked(key, toStop);
                Object candidate = trackedMcVoices.get(key);
                if (candidate != null && stoppingMcVoices.put(candidate, Boolean.TRUE) == null) {
                    toStop.add(new PendingStop(candidate, key));
                }
            }
            if (!toStop.isEmpty()) {
                stopAllCollected(soundManager, toStop, false);
            }
        }

        @Override
        public void shutdown() {
            final boolean alreadyShutdown;
            List<PendingStop> snapshot = new ArrayList<PendingStop>();
            synchronized (mcVoiceLock) {
                alreadyShutdown = this.shutdown;
                this.shutdown = true;
                collectFailedStopsLocked(null, snapshot);
                collectAndClearTrackedStopsLocked(snapshot);
            }
            boolean hasPendingAlDeletes = openAlPool != null && openAlPool.pendingDeleteBufferCount() > 0;
            if (alreadyShutdown && snapshot.isEmpty() && !hasPendingAlDeletes) {
                return;
            }
            try {
                if (mcBackend != null && !snapshot.isEmpty()) {
                    Object soundManager = mcBackend.resolveSoundManager(diag);
                    if (soundManager != null) {
                        for (int i = 0; i < snapshot.size(); i++) {
                            PendingStop ps = snapshot.get(i);
                            try {
                                mcBackend.stopInstance(soundManager, ps.handle);
                                ps.stopped = true;
                            } catch (Throwable t) {
                                if (t instanceof VirtualMachineError) {
                                    throw (VirtualMachineError) t;
                                }
                                logWarn(diag, "SOUND_MC_SHUTDOWN_FAILED", "stopInstance failed on shutdown: " + t);
                            }
                        }
                    }
                }
            } finally {
                finishStops(snapshot);
            }
            if (openAlPool != null && (!alreadyShutdown || openAlPool.pendingDeleteBufferCount() > 0)) {
                openAlPool.shutdown();
            }
        }

        /** Returns {@code true} when Minecraft {@code SoundManager} / {@code SoundHandler} handles bound. */
        public boolean isMinecraftBound() {
            return mcBackend != null;
        }

        /** Returns {@code true} when an OpenAL backend is attached. */
        public boolean isOpenAlBound() {
            return openAlPool != null;
        }

        /** Returns {@code true} after {@link #shutdown()} has been called. */
        public boolean isShutdown() {
            return shutdown;
        }

        /** Returns total commands successfully dispatched by this instance. */
        public long getDispatchedCount() {
            return dispatchedCount.get();
        }

        /** Returns total commands that failed inside this instance. */
        public long getFailedCount() {
            return failedCount.get();
        }

        /** Returns total commands skipped due to missing audio or OpenAL context. */
        public long getDroppedNoContextCount() {
            return droppedNoContextCount.get();
        }

        /** Returns the underlying OpenAL pool, or {@code null} when unbound. */
        public OpenAlSourcePool getOpenAlPool() {
            return openAlPool;
        }

        /** Returns the maximum concurrent OpenAL sources supported (or {@code 0} if unbound). */
        public int getMaxConcurrentSources() {
            return openAlPool != null ? openAlPool.maxSources() : 0;
        }

        /** Returns currently active OpenAL sources (or {@code 0} if unbound). */
        public int getActiveSourceCount() {
            return openAlPool != null ? openAlPool.activeSourceCount() : 0;
        }

        /** Returns currently allocated OpenAL source handles (or {@code 0} if unbound). */
        public int getAllocatedSourceCount() {
            return openAlPool != null ? openAlPool.allocatedSourceCount() : 0;
        }

        /** Returns currently cached OpenAL buffer handles (or {@code 0} if unbound). */
        public int getCachedBufferCount() {
            return openAlPool != null ? openAlPool.cachedBufferCount() : 0;
        }

        /** Returns total active OpenAL sources evicted via LRU replacement. */
        public long getEvictedSourceCount() {
            return openAlPool != null ? openAlPool.getEvictedCount() : 0L;
        }

        /** Returns total stopped OpenAL sources reclaimed back to the pool. */
        public long getReclaimedSourceCount() {
            return openAlPool != null ? openAlPool.getReclaimedCount() : 0L;
        }

        /** Returns the number of tracked Minecraft voices with non-zero {@code voiceId}. */
        public int getTrackedMinecraftVoiceCount() {
            synchronized (mcVoiceLock) {
                return trackedMcVoices.size();
            }
        }

        /** Returns the diagnostic ring attached to this dispatcher, or {@code null}. */
        public HostDiagRing getDiagRing() {
            return diag;
        }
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
    private long failedCount;
    private long droppedNoContextCount;
    private volatile HostDiagRing diagRing;
    private volatile SoundDispatcher dispatcher;

    /** Creates an empty bounded 256-entry sound command queue. */
    public SoundCommandQueue() {
    }

    /** Creates an empty bounded 256-entry sound command queue logging errors to {@code diagRing}. */
    public SoundCommandQueue(HostDiagRing diagRing) {
        this.diagRing = diagRing;
    }

    /** Attaches or replaces the diagnostic ring used to log sound dispatch errors. */
    public void setDiagRing(HostDiagRing diagRing) {
        this.diagRing = diagRing;
    }

    /** Returns the attached diagnostic ring, or {@code null}. */
    public HostDiagRing getDiagRing() {
        return diagRing;
    }

    /** Sets the default {@link SoundDispatcher} used by {@link #drain()} and {@link #shutdown()}. */
    public void setDispatcher(SoundDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /** Returns the default {@link SoundDispatcher}, or {@code null}. */
    public SoundDispatcher getDispatcher() {
        return dispatcher;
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
            logWarn(diagRing, "SOUND_CMD_REJECTED", "Rejected null sound payload for opcode=" + opcode);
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
            logWarn(diagRing, "SOUND_CMD_REJECTED",
                    "Rejected malformed sound command opcode=" + opcode + " offset=" + offset + " len=" + length);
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
     * Drains up to {@link #CAPACITY} pending commands through the installed default
     * {@link SoundDispatcher}. Returns {@code 0} when no dispatcher is installed.
     */
    public int drain() {
        SoundDispatcher target = this.dispatcher;
        if (target == null) {
            return 0;
        }
        return dispatch(target, CAPACITY);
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
     * calling (client) thread. When {@code player} implements {@link SoundDispatcher},
     * structured {@link DispatchResult} outcomes update {@link #getDispatchedCount()},
     * {@link #getFailedCount()}, and {@link #getDroppedNoContextCount()} and
     * exceptions are logged to {@link HostDiagRing} without dropping remaining entries.
     * For plain {@link SoundPlayer} callbacks, any runtime exception propagates
     * (after recording {@link #getFailedCount()}) without losing subsequent queued entries.
     */
    public int drain(SoundPlayer player, int maxCount) {
        if (player == null) {
            throw new IllegalArgumentException("player must not be null");
        }
        if (player instanceof SoundDispatcher) {
            return dispatch((SoundDispatcher) player, maxCount);
        }
        if (maxCount < 0) {
            throw new IllegalArgumentException("maxCount must not be negative");
        }
        if (maxCount == 0) {
            return 0;
        }
        int dispatched = 0;
        int failed = 0;
        try {
            for (int i = 0; i < maxCount; i++) {
                SoundCommand cmd = pollLocked();
                if (cmd == null) {
                    break;
                }
                try {
                    player.play(cmd);
                    dispatched++;
                } catch (RuntimeException ex) {
                    failed++;
                    logError(diagRing, "SOUND_PLAYER_ERROR", "SoundPlayer threw for " + cmd + ": " + ex);
                    throw ex;
                } catch (Error err) {
                    failed++;
                    logError(diagRing, "SOUND_PLAYER_ERROR", "SoundPlayer threw error for " + cmd + ": " + err);
                    throw err;
                }
            }
        } finally {
            if (dispatched > 0 || failed > 0) {
                synchronized (lock) {
                    dispatchedCount += dispatched;
                    failedCount += failed;
                }
            }
        }
        return dispatched;
    }

    /** Drains up to {@link #CAPACITY} pending commands through {@code target}. */
    public int dispatch(SoundDispatcher target) {
        return dispatch(target, CAPACITY);
    }

    /**
     * Drains up to {@code maxCount} pending commands in FIFO order through {@code target},
     * updating {@link #getDispatchedCount()}, {@link #getFailedCount()}, and
     * {@link #getDroppedNoContextCount()}. Returns the count of commands that returned
     * {@link DispatchResult#DISPATCHED}.
     */
    public int dispatch(SoundDispatcher target, int maxCount) {
        if (target == null) {
            throw new IllegalArgumentException("dispatcher must not be null");
        }
        if (maxCount < 0) {
            throw new IllegalArgumentException("maxCount must not be negative");
        }
        if (maxCount == 0) {
            return 0;
        }
        HostDiagRing ringRef = this.diagRing;
        boolean sameRing = (target instanceof MinecraftSoundDispatcher)
                && ((MinecraftSoundDispatcher) target).getDiagRing() == ringRef
                && ringRef != null;

        int dispatched = 0;
        int failed = 0;
        int droppedNoContext = 0;
        try {
            for (int i = 0; i < maxCount; i++) {
                SoundCommand cmd = pollLocked();
                if (cmd == null) {
                    break;
                }
                DispatchResult result;
                try {
                    result = target.dispatch(cmd);
                } catch (Throwable t) {
                    failed++;
                    logError(ringRef, "SOUND_DISPATCH_ERROR", "SoundDispatcher threw for " + cmd + ": " + t);
                    if (t instanceof VirtualMachineError) {
                        throw (VirtualMachineError) t;
                    }
                    continue;
                }
                if (result == DispatchResult.DISPATCHED) {
                    dispatched++;
                } else if (result == DispatchResult.DROPPED_NO_CONTEXT) {
                    droppedNoContext++;
                    if (!sameRing) {
                        logInfo(ringRef, "SOUND_NO_CONTEXT", "Sound dropped (no audio context): " + cmd);
                    }
                } else {
                    failed++;
                    if (!sameRing) {
                        logWarn(ringRef, "SOUND_DISPATCH_FAILED", "Sound dispatch failed: " + cmd);
                    }
                }
            }
        } finally {
            if (dispatched > 0 || failed > 0 || droppedNoContext > 0) {
                synchronized (lock) {
                    dispatchedCount += dispatched;
                    failedCount += failed;
                    droppedNoContextCount += droppedNoContext;
                }
            }
        }
        return dispatched;
    }

    /** Clears pending commands and shuts down the installed default {@link SoundDispatcher}, if any. */
    public void shutdown() {
        clear();
        SoundDispatcher target = this.dispatcher;
        if (target != null) {
            try {
                target.shutdown();
            } catch (Throwable t) {
                logError(diagRing, "SOUND_SHUTDOWN_ERROR", "SoundDispatcher.shutdown() threw: " + t);
                if (t instanceof VirtualMachineError) {
                    throw (VirtualMachineError) t;
                }
            }
        }
    }

    private SoundCommand pollLocked() {
        synchronized (lock) {
            if (size == 0) {
                return null;
            }
            SoundCommand cmd = ring[head];
            ring[head] = null;
            head = (head + 1) & CAPACITY_MASK;
            size--;
            return cmd;
        }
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

    /** Returns the total number of commands successfully dispatched to a player or dispatcher. */
    public long getDispatchedCount() {
        synchronized (lock) {
            return dispatchedCount;
        }
    }

    /** Returns the total number of drained commands that failed during dispatch or playback. */
    public long getFailedCount() {
        synchronized (lock) {
            return failedCount;
        }
    }

    /** Returns the total number of drained commands skipped because no audio context was active. */
    public long getDroppedNoContextCount() {
        synchronized (lock) {
            return droppedNoContextCount;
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

    private static boolean hasFiniteParams(SoundCommand cmd) {
        return Float.isFinite(cmd.x)
                && Float.isFinite(cmd.y)
                && Float.isFinite(cmd.z)
                && Float.isFinite(cmd.volume)
                && Float.isFinite(cmd.pitch);
    }

    private static boolean isFinitePlayCommand(SoundCommand cmd) {
        return cmd.stop || hasFiniteParams(cmd);
    }

    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value) || value <= min) {
            return min;
        }
        if (value > max) {
            return max;
        }
        return value;
    }

    private static void logInfo(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.info(code, msg);
        }
    }

    private static void logWarn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }

    private static void logError(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.error(code, msg);
        }
    }

    private static MethodHandle adaptOptional(MethodHandle mh, MethodType target) {
        if (mh == null) {
            return null;
        }
        return mh.asType(target);
    }

    private static Class<?> loadClassOptional(String binaryName, ClassLoader loader) {
        try {
            return Class.forName(binaryName, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static MethodHandle findStaticOptional(
            MethodHandles.Lookup lookup, Class<?> owner, String name, MethodType type) {
        try {
            return lookup.findStatic(owner, name, type);
        } catch (NoSuchMethodException | IllegalAccessException | LinkageError e) {
            return null;
        }
    }

    private static MethodHandle bindMethodOptional(
            SymbolTable symbols,
            ClassLoader loader,
            MethodHandles.Lookup lookup,
            String owner,
            String name,
            String mojangDesc,
            boolean isStatic,
            HostDiagRing diag) {
        if (symbols.findMethod(owner, name, mojangDesc) != null) {
            try {
                return symbols.bindMethod(loader, lookup, owner, name, mojangDesc, isStatic);
            } catch (IllegalStateException ex) {
                logInfo(diag, "SOUND_SYMBOL_BIND_MISS", ex.getMessage());
                return null;
            }
        }
        if ("<init>".equals(name) && !isStatic) {
            String obfOwner = symbols.findClass(owner);
            String obfDesc = remapDescriptor(mojangDesc, symbols);
            if (obfOwner == null || obfDesc == null) {
                return null;
            }
            try {
                Class<?> cls = Class.forName(obfOwner.replace('/', '.'), false, loader);
                MethodType mt = MethodType.fromMethodDescriptorString(obfDesc, loader);
                return lookup.findConstructor(cls, mt);
            } catch (ClassNotFoundException | NoSuchMethodException | IllegalAccessException
                    | TypeNotPresentException | IllegalArgumentException | LinkageError e) {
                logInfo(diag, "SOUND_SYMBOL_BIND_MISS",
                        "Failed to bind ctor " + owner + mojangDesc + " (" + obfOwner + obfDesc + "): " + e);
                return null;
            }
        }
        return null;
    }

    private static MethodHandle bindFieldGetterOptional(
            SymbolTable symbols,
            ClassLoader loader,
            MethodHandles.Lookup lookup,
            String owner,
            String name,
            boolean isStatic,
            HostDiagRing diag) {
        if (symbols.findField(owner, name) == null) {
            return null;
        }
        try {
            return symbols.bindFieldGetter(loader, lookup, owner, name, isStatic);
        } catch (IllegalStateException ex) {
            logInfo(diag, "SOUND_SYMBOL_BIND_MISS", ex.getMessage());
            return null;
        }
    }

    private static Object[] resolveEnumConstants(
            SymbolTable symbols, ClassLoader loader, String mojangOwner, HostDiagRing diag) {
        String obfOwner = symbols.findClass(mojangOwner);
        if (obfOwner == null) {
            return null;
        }
        try {
            Class<?> cls = Class.forName(obfOwner.replace('/', '.'), true, loader);
            Object[] constants = cls.getEnumConstants();
            if (constants != null && constants.length > 0) {
                return constants;
            }
            return null;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logInfo(diag, "SOUND_SYMBOL_BIND_MISS",
                    "Failed to load enum constants for " + mojangOwner + " (" + obfOwner + "): " + t);
            return null;
        }
    }

    private static String remapDescriptor(String mojangDesc, SymbolTable symbols) {
        StringBuilder sb = new StringBuilder(mojangDesc.length());
        int len = mojangDesc.length();
        int i = 0;
        while (i < len) {
            char c = mojangDesc.charAt(i);
            if (c == 'L') {
                int semi = mojangDesc.indexOf(';', i + 1);
                if (semi < 0) {
                    return null;
                }
                String cls = mojangDesc.substring(i + 1, semi);
                String obf = symbols.findClass(cls);
                if (obf != null) {
                    sb.append('L').append(obf).append(';');
                } else if (cls.startsWith("java/") || cls.startsWith("javax/")
                        || cls.startsWith("org/lwjgl/") || symbols.isIdentityMode()) {
                    sb.append('L').append(cls).append(';');
                } else {
                    return null;
                }
                i = semi + 1;
            } else {
                sb.append(c);
                i++;
            }
        }
        return sb.toString();
    }

    /** Extracts top-level string keys from a Minecraft {@code sounds.json} object. */
    private static List<String> scanTopLevelJsonKeys(String json) {
        List<String> keys = new ArrayList<String>();
        int len = json.length();
        int depth = 0;
        int i = 0;
        while (i < len) {
            char c = json.charAt(i);
            if (c == '{' || c == '[') {
                depth++;
                i++;
            } else if (c == '}' || c == ']') {
                depth--;
                i++;
            } else if (c == '"') {
                StringBuilder sb = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < len) {
                    char ch = json.charAt(i++);
                    if (ch == '\\' && i < len) {
                        char esc = json.charAt(i++);
                        if (esc == '"' || esc == '\\' || esc == '/') {
                            sb.append(esc);
                        } else if (esc == 'n') {
                            sb.append('\n');
                        } else if (esc == 'r') {
                            sb.append('\r');
                        } else if (esc == 't') {
                            sb.append('\t');
                        } else {
                            sb.append(esc);
                        }
                    } else if (ch == '"') {
                        closed = true;
                        break;
                    } else {
                        sb.append(ch);
                    }
                }
                if (closed && depth == 1) {
                    int j = i;
                    while (j < len && Character.isWhitespace(json.charAt(j))) {
                        j++;
                    }
                    if (j < len && json.charAt(j) == ':') {
                        keys.add(sb.toString().toLowerCase(Locale.ROOT));
                    }
                }
            } else {
                i++;
            }
        }
        return keys;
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
