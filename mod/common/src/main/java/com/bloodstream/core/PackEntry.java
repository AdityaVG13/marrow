package com.bloodstream.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * One slot of the Bloodstream 32-slot atlas: pure metadata, a 34-colour palette
 * (102 floats) and 43 optics scalars. Carries no Minecraft, loader or Iris types.
 *
 * <p>Binary blob layout (fixed 640 bytes, little-endian, magic {@code BST1}):
 * <pre>
 *  0..3    magic 'B','S','T','1'
 *  4..5    u16 format version (1)
 *  6       u8  rank (0..31)
 *  7       u8  flags (bit0 = vanilla, bit1 = reserved custom)
 *  8..11   u32 sourceBytes (unsigned)
 * 12..13   u16 palette float count (102)
 * 14..15   u16 optics float count (43)
 * 16..423  f32[102] palette (34 colours x r,g,b)
 * 424..595 f32[43]  optics (order = OPTICS_KEYS)
 * 596..603 u64 FNV-1a 64 hash of id
 * 604..611 u64 FNV-1a 64 hash of name
 * 612..615 u32 CRC32 of bytes 0..611
 * 616..639 24 reserved zero bytes
 * </pre>
 */
public final class PackEntry {
    public static final int SLOTS = 32;
    public static final int BLOB_BYTES = 640;
    public static final int BLOB_VERSION = 1;
    public static final int HEADER_BYTES = 16;
    public static final int PALETTE_COLORS = 34;
    public static final int PALETTE_FLOATS = 102;
    public static final int OPTICS_FLOATS = 43;
    public static final int V3_FLOATS = 20;
    public static final int BLOB_MAGIC = 0x42535431; // 'B','S','T','1' little-endian
    public static final int FLAG_VANILLA = 1;
    public static final int FLAG_CUSTOM = 2;

    public static final int CRC_OFFSET = 612;
    public static final int ID_HASH_OFFSET = 596;
    public static final int NAME_HASH_OFFSET = 604;
    public static final int OPTICS_OFFSET = HEADER_BYTES + PALETTE_FLOATS * 4;

    /** Palette colour names, in canonical blob order. Palette float index = colourIndex * 3. */
    public static final String[] PALETTE_KEYS = {
            "sun_dawn", "sun_noon", "sun_sunset", "sun_night",
            "sky_zenith_dawn", "sky_zenith_noon", "sky_zenith_sunset", "sky_zenith_night",
            "sky_horizon_dawn", "sky_horizon_noon", "sky_horizon_sunset", "sky_horizon_night",
            "ambient_day", "ambient_night", "ambient_ground",
            "fog_day", "fog_sunset", "fog_night", "fog_rain",
            "cloud_lit_day", "cloud_lit_sunset", "cloud_shadow_day", "cloud_shadow_night",
            "water_shallow", "water_deep", "torch_color", "shadow_tint",
            "nether_fog", "nether_ambient",
            "end_sky", "end_fog", "end_glow",
            "aurora_a", "aurora_b"
    };

    public static final int PAL_SUN_DAWN = 0;
    public static final int PAL_SUN_NOON = 1;
    public static final int PAL_SUN_SUNSET = 2;
    public static final int PAL_SUN_NIGHT = 3;
    public static final int PAL_ZENITH_DAWN = 4;
    public static final int PAL_ZENITH_NOON = 5;
    public static final int PAL_ZENITH_SUNSET = 6;
    public static final int PAL_ZENITH_NIGHT = 7;
    public static final int PAL_HORIZON_DAWN = 8;
    public static final int PAL_HORIZON_NOON = 9;
    public static final int PAL_HORIZON_SUNSET = 10;
    public static final int PAL_HORIZON_NIGHT = 11;
    public static final int PAL_AMBIENT_DAY = 12;
    public static final int PAL_AMBIENT_NIGHT = 13;
    public static final int PAL_AMBIENT_GROUND = 14;
    public static final int PAL_FOG_DAY = 15;
    public static final int PAL_FOG_SUNSET = 16;
    public static final int PAL_FOG_NIGHT = 17;
    public static final int PAL_FOG_RAIN = 18;
    public static final int PAL_CLOUD_LIT_DAY = 19;
    public static final int PAL_CLOUD_LIT_SUNSET = 20;
    public static final int PAL_CLOUD_SHADOW_DAY = 21;
    public static final int PAL_CLOUD_SHADOW_NIGHT = 22;
    public static final int PAL_WATER_SHALLOW = 23;
    public static final int PAL_WATER_DEEP = 24;
    public static final int PAL_TORCH_COLOR = 25;
    public static final int PAL_SHADOW_TINT = 26;
    public static final int PAL_NETHER_FOG = 27;
    public static final int PAL_NETHER_AMBIENT = 28;
    public static final int PAL_END_SKY = 29;
    public static final int PAL_END_FOG = 30;
    public static final int PAL_END_GLOW = 31;
    public static final int PAL_AURORA_A = 32;
    public static final int PAL_AURORA_B = 33;

    /** Optics scalar names, in canonical blob order. */
    public static final String[] OPTICS_KEYS = {
            "sun_intensity", "moon_intensity", "sun_size", "sun_halo",
            "ambient_boost", "shadow_strength", "sscs_length", "ao_strength",
            "torch_intensity", "emissive_boost", "blocklight_bounce",
            "fog_density", "fog_start", "fog_height", "rain_puddles",
            "cloud_style", "cloud_coverage", "cloud_density", "cloud_softness",
            "cloud_height", "cloud_speed",
            "star_intensity", "aurora_intensity",
            "water_clarity", "water_reflect", "water_wave_speed", "water_wave_amp",
            "water_caustics", "water_fresnel",
            "foliage_wave_amp", "foliage_wave_speed",
            "godray_intensity", "bloom_threshold", "bloom_intensity",
            "tonemap", "exposure", "contrast", "saturation", "vibrance", "vignette",
            "cel_bands", "tilt_shift", "chromatic"
    };

    public static final int OPT_SUN_INTENSITY = 0;
    public static final int OPT_MOON_INTENSITY = 1;
    public static final int OPT_SUN_SIZE = 2;
    public static final int OPT_SUN_HALO = 3;
    public static final int OPT_AMBIENT_BOOST = 4;
    public static final int OPT_SHADOW_STRENGTH = 5;
    public static final int OPT_SSCS_LENGTH = 6;
    public static final int OPT_AO_STRENGTH = 7;
    public static final int OPT_TORCH_INTENSITY = 8;
    public static final int OPT_EMISSIVE_BOOST = 9;
    public static final int OPT_BLOCKLIGHT_BOUNCE = 10;
    public static final int OPT_FOG_DENSITY = 11;
    public static final int OPT_FOG_START = 12;
    public static final int OPT_FOG_HEIGHT = 13;
    public static final int OPT_RAIN_PUDDLES = 14;
    public static final int OPT_CLOUD_STYLE = 15;
    public static final int OPT_CLOUD_COVERAGE = 16;
    public static final int OPT_CLOUD_DENSITY = 17;
    public static final int OPT_CLOUD_SOFTNESS = 18;
    public static final int OPT_CLOUD_HEIGHT = 19;
    public static final int OPT_CLOUD_SPEED = 20;
    public static final int OPT_STAR_INTENSITY = 21;
    public static final int OPT_AURORA_INTENSITY = 22;
    public static final int OPT_WATER_CLARITY = 23;
    public static final int OPT_WATER_REFLECT = 24;
    public static final int OPT_WATER_WAVE_SPEED = 25;
    public static final int OPT_WATER_WAVE_AMP = 26;
    public static final int OPT_WATER_CAUSTICS = 27;
    public static final int OPT_WATER_FRESNEL = 28;
    public static final int OPT_FOLIAGE_WAVE_AMP = 29;
    public static final int OPT_FOLIAGE_WAVE_SPEED = 30;
    public static final int OPT_GODRAY_INTENSITY = 31;
    public static final int OPT_BLOOM_THRESHOLD = 32;
    public static final int OPT_BLOOM_INTENSITY = 33;
    public static final int OPT_TONEMAP = 34;
    public static final int OPT_EXPOSURE = 35;
    public static final int OPT_CONTRAST = 36;
    public static final int OPT_SATURATION = 37;
    public static final int OPT_VIBRANCE = 38;
    public static final int OPT_VIGNETTE = 39;
    public static final int OPT_CEL_BANDS = 40;
    public static final int OPT_TILT_SHIFT = 41;
    public static final int OPT_CHROMATIC = 42;

    /** Optics tonemap mode names. Index = shader tonemapMode. */
    public static final String[] TONEMAP_OPTIC_NAMES = {
            "vanilla", "reinhard", "aces", "agx", "filmic", "uncharted2"
    };
    /** Optics cloud style names. Index = shader cloudStyle. */
    public static final String[] CLOUD_STYLE_OPTIC_NAMES = {
            "off", "blocky", "wispy", "cumulus", "layered"
    };

    /** v3 visual-signature scalar names, in canonical JSON {@code v3[0..19]} order (not part of the 640-byte BST1 blob). */
    public static final String[] V3_KEYS = {
            "sun_path_rot", "sun_shape", "sun_hdr", "sun_bloom",
            "cloud_thickness", "cloud_brightness", "cloud_shadow", "cloud_scale",
            "water_roughness", "water_spec_hdr", "water_darkness", "water_wave_scale",
            "haze_strength", "shadow_contrast", "leaf_sss", "lens_flare",
            "sky_horizon_pow", "cloud_v3_style", "fog_haze_warmth", "water_fresnel_min"
    };

    public static final int V3_SUN_PATH_ROT = 0;
    public static final int V3_SUN_SHAPE = 1;
    public static final int V3_SUN_HDR = 2;
    public static final int V3_SUN_BLOOM = 3;
    public static final int V3_CLOUD_THICKNESS = 4;
    public static final int V3_CLOUD_BRIGHTNESS = 5;
    public static final int V3_CLOUD_SHADOW = 6;
    public static final int V3_CLOUD_SCALE = 7;
    public static final int V3_WATER_ROUGHNESS = 8;
    public static final int V3_WATER_SPEC_HDR = 9;
    public static final int V3_WATER_DARKNESS = 10;
    public static final int V3_WATER_WAVE_SCALE = 11;
    public static final int V3_HAZE_STRENGTH = 12;
    public static final int V3_SHADOW_CONTRAST = 13;
    public static final int V3_LEAF_SSS = 14;
    public static final int V3_LENS_FLARE = 15;
    public static final int V3_SKY_HORIZON_POW = 16;
    public static final int V3_CLOUD_V3_STYLE = 17;
    public static final int V3_FOG_HAZE_WARMTH = 18;
    public static final int V3_WATER_FRESNEL_MIN = 19;

    public static final String[] SUN_SHAPE_NAMES = {
            "round", "square", "soft_halo"
    };
    public static final String[] CLOUD_V3_STYLE_NAMES = {
            "off", "voxel_3d", "puffy_bsl", "wispy_unbound", "cumulus_bliss", "storm_spooky", "pillow_classic"
    };

    public int rank;
    public String id;
    public String name;
    public String inspiredBy;
    public String tagline;
    public String category;
    public boolean isVanilla;
    public final float[] palette = new float[PALETTE_FLOATS];
    public final float[] optics = new float[OPTICS_FLOATS];
    public final float[] v3 = defaultV3();
    public int sourceBytes;

    public PackEntry(int rank, String id, String name) {
        this.rank = clampRank(rank);
        this.id = safe(id, "slot-" + this.rank);
        this.name = safe(name, "Slot " + this.rank);
        this.inspiredBy = "";
        this.tagline = "";
        this.category = "custom";
        this.isVanilla = this.rank == 0;
        System.arraycopy(defaultPalette(), 0, this.palette, 0, PALETTE_FLOATS);
        System.arraycopy(defaultOptics(), 0, this.optics, 0, OPTICS_FLOATS);
        if (this.isVanilla) {
            System.arraycopy(vanillaV3(), 0, this.v3, 0, V3_FLOATS);
        }
        this.sourceBytes = 0;
    }

    public static int clampRank(int rank) {
        return Math.max(0, Math.min(SLOTS - 1, rank));
    }

    private static String safe(String s, String fallback) {
        return s == null ? fallback : s;
    }

    /** Neutral slot-0 passthrough entry. */
    public static PackEntry vanilla() {
        PackEntry e = new PackEntry(0, "vanilla", "Vanilla");
        e.inspiredBy = "Minecraft";
        e.tagline = "Unmodified vanilla passthrough";
        e.category = "vanilla";
        e.isVanilla = true;
        e.sourceBytes = 0;
        return e;
    }

    /** Deterministic placeholder for an unused atlas rank. */
    public static PackEntry placeholder(int rank) {
        int r = clampRank(rank);
        PackEntry e = new PackEntry(r, r == 0 ? "vanilla" : "slot-" + r, r == 0 ? "Vanilla" : "Slot " + r);
        if (r == 0) {
            e.isVanilla = true;
            e.inspiredBy = "Minecraft";
            e.tagline = "Unmodified vanilla passthrough";
            e.category = "vanilla";
        } else {
            e.isVanilla = false;
            e.inspiredBy = "Bloodstream";
            e.tagline = "Reserved atlas slot";
            e.category = "reserved";
        }
        return e;
    }

    public float[] paletteColor(int colorIndex, float[] out3) {
        float[] dst = out3 == null || out3.length < 3 ? new float[3] : out3;
        int i = Math.max(0, Math.min(PALETTE_COLORS - 1, colorIndex)) * 3;
        dst[0] = palette[i];
        dst[1] = palette[i + 1];
        dst[2] = palette[i + 2];
        return dst;
    }

    public float optic(int index) {
        if (index < 0 || index >= OPTICS_FLOATS) return 0f;
        return optics[index];
    }

    public int cloudStyleValue() {
        return Math.max(0, Math.min(4, Math.round(optics[OPT_CLOUD_STYLE])));
    }

    public int tonemapValue() {
        return Math.max(0, Math.min(5, Math.round(optics[OPT_TONEMAP])));
    }

    public float v3(int index) {
        if (index < 0 || index >= V3_FLOATS) return 0f;
        return v3[index];
    }

    public float sunPathRot() { return v3[V3_SUN_PATH_ROT]; }
    public int sunShape() { return Math.max(0, Math.min(2, Math.round(v3[V3_SUN_SHAPE]))); }
    public float sunHdr() { return v3[V3_SUN_HDR]; }
    public float sunBloom() { return v3[V3_SUN_BLOOM]; }
    public float cloudThickness() { return v3[V3_CLOUD_THICKNESS]; }
    public float cloudBrightness() { return v3[V3_CLOUD_BRIGHTNESS]; }
    public float cloudShadow() { return v3[V3_CLOUD_SHADOW]; }
    public float cloudScale() { return v3[V3_CLOUD_SCALE]; }
    public float waterRoughness() { return v3[V3_WATER_ROUGHNESS]; }
    public float waterSpecHdr() { return v3[V3_WATER_SPEC_HDR]; }
    public float waterDarkness() { return v3[V3_WATER_DARKNESS]; }
    public float waterWaveScale() { return v3[V3_WATER_WAVE_SCALE]; }
    public float hazeStrength() { return v3[V3_HAZE_STRENGTH]; }
    public float shadowContrast() { return v3[V3_SHADOW_CONTRAST]; }
    public float leafSss() { return v3[V3_LEAF_SSS]; }
    public float lensFlare() { return v3[V3_LENS_FLARE]; }
    public float skyHorizonPow() { return v3[V3_SKY_HORIZON_POW]; }
    public int cloudV3Style() { return Math.max(0, Math.min(6, Math.round(v3[V3_CLOUD_V3_STYLE]))); }
    public float fogHazeWarmth() { return v3[V3_FOG_HAZE_WARMTH]; }
    public float waterFresnelMin() { return v3[V3_WATER_FRESNEL_MIN]; }

    /** Exact 640-byte BST1 little-endian binary blob. */
    public byte[] toBinaryBlob() {
        ByteBuffer bb = ByteBuffer.allocate(BLOB_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bb.put((byte) 'B').put((byte) 'S').put((byte) 'T').put((byte) '1');
        bb.putShort((short) BLOB_VERSION);
        bb.put((byte) clampRank(rank));
        int flags = (isVanilla || rank == 0 ? FLAG_VANILLA : 0);
        bb.put((byte) flags);
        bb.putInt(sourceBytes);
        bb.putShort((short) PALETTE_FLOATS);
        bb.putShort((short) OPTICS_FLOATS);
        for (int i = 0; i < PALETTE_FLOATS; i++) bb.putFloat(finite(palette[i]));
        for (int i = 0; i < OPTICS_FLOATS; i++) bb.putFloat(finite(optics[i]));
        bb.putLong(fnv1a64(id));
        bb.putLong(fnv1a64(name));
        CRC32 crc = new CRC32();
        crc.update(bb.array(), 0, CRC_OFFSET);
        bb.putInt((int) crc.getValue());
        for (int i = 0; i < 24; i++) bb.put((byte) 0);
        return bb.array();
    }

    /** Parses a 640-byte BST1 blob. String fields are reconstructed as placeholders; hashes are verified by caller if needed. */
    public static PackEntry fromBinaryBlob(byte[] blob) {
        if (blob == null || blob.length != BLOB_BYTES) {
            throw new IllegalArgumentException("BST1 blob must be exactly " + BLOB_BYTES + " bytes");
        }
        ByteBuffer bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
        if (bb.get(0) != 'B' || bb.get(1) != 'S' || bb.get(2) != 'T' || bb.get(3) != '1') {
            throw new IllegalArgumentException("Bad BST1 magic");
        }
        int version = bb.getShort(4) & 0xffff;
        if (version != BLOB_VERSION) throw new IllegalArgumentException("Unsupported BST1 version " + version);
        int rank = blob[6] & 0xff;
        int flags = blob[7] & 0xff;
        int srcBytes = bb.getInt(8);
        int palCount = bb.getShort(12) & 0xffff;
        int optCount = bb.getShort(14) & 0xffff;
        if (palCount != PALETTE_FLOATS || optCount != OPTICS_FLOATS) {
            throw new IllegalArgumentException("Unexpected counts " + palCount + "/" + optCount);
        }
        CRC32 crc = new CRC32();
        crc.update(blob, 0, CRC_OFFSET);
        int storedCrc = bb.getInt(CRC_OFFSET);
        if (storedCrc != (int) crc.getValue()) throw new IllegalArgumentException("BST1 CRC mismatch");
        PackEntry e = new PackEntry(rank, "slot-" + rank, "Slot " + rank);
        e.isVanilla = (flags & FLAG_VANILLA) != 0;
        if (e.isVanilla) {
            System.arraycopy(vanillaV3(), 0, e.v3, 0, V3_FLOATS);
        }
        e.sourceBytes = srcBytes;
        for (int i = 0; i < PALETTE_FLOATS; i++) e.palette[i] = bb.getFloat(HEADER_BYTES + i * 4);
        for (int i = 0; i < OPTICS_FLOATS; i++) e.optics[i] = bb.getFloat(OPTICS_OFFSET + i * 4);
        return e;
    }

    public long binaryIdHash() { return fnv1a64(id); }
    public long binaryNameHash() { return fnv1a64(name); }

    public static long fnv1a64(String s) {
        long h = 0xcbf29ce484222325L;
        if (s == null) return h;
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        for (byte b : bytes) {
            h ^= (b & 0xffL);
            h *= 0x100000001b3L;
        }
        return h;
    }

    private static float finite(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    public PackEntry copy() {
        PackEntry e = new PackEntry(rank, id, name);
        e.inspiredBy = inspiredBy;
        e.tagline = tagline;
        e.category = category;
        e.isVanilla = isVanilla;
        e.sourceBytes = sourceBytes;
        System.arraycopy(palette, 0, e.palette, 0, PALETTE_FLOATS);
        System.arraycopy(optics, 0, e.optics, 0, OPTICS_FLOATS);
        System.arraycopy(v3, 0, e.v3, 0, V3_FLOATS);
        return e;
    }

    /** Deterministic default palette (34 RGB triples, sRGB 0..1). */
    public static float[] defaultPalette() {
        float[] p = new float[PALETTE_FLOATS];
        set(p, PAL_SUN_DAWN, 0.96f, 0.80f, 0.68f);
        set(p, PAL_SUN_NOON, 1.00f, 0.98f, 0.94f);
        set(p, PAL_SUN_SUNSET, 0.98f, 0.72f, 0.55f);
        set(p, PAL_SUN_NIGHT, 0.62f, 0.74f, 0.90f);
        set(p, PAL_ZENITH_DAWN, 0.42f, 0.55f, 0.74f);
        set(p, PAL_ZENITH_NOON, 0.32f, 0.55f, 0.86f);
        set(p, PAL_ZENITH_SUNSET, 0.38f, 0.43f, 0.66f);
        set(p, PAL_ZENITH_NIGHT, 0.06f, 0.10f, 0.20f);
        set(p, PAL_HORIZON_DAWN, 0.86f, 0.80f, 0.76f);
        set(p, PAL_HORIZON_NOON, 0.72f, 0.82f, 0.94f);
        set(p, PAL_HORIZON_SUNSET, 0.88f, 0.72f, 0.60f);
        set(p, PAL_HORIZON_NIGHT, 0.10f, 0.15f, 0.25f);
        set(p, PAL_AMBIENT_DAY, 0.72f, 0.80f, 0.90f);
        set(p, PAL_AMBIENT_NIGHT, 0.30f, 0.38f, 0.55f);
        set(p, PAL_AMBIENT_GROUND, 0.55f, 0.52f, 0.48f);
        set(p, PAL_FOG_DAY, 0.84f, 0.90f, 0.96f);
        set(p, PAL_FOG_SUNSET, 0.88f, 0.76f, 0.68f);
        set(p, PAL_FOG_NIGHT, 0.10f, 0.14f, 0.22f);
        set(p, PAL_FOG_RAIN, 0.62f, 0.66f, 0.70f);
        set(p, PAL_CLOUD_LIT_DAY, 0.96f, 0.96f, 0.95f);
        set(p, PAL_CLOUD_LIT_SUNSET, 0.92f, 0.78f, 0.68f);
        set(p, PAL_CLOUD_SHADOW_DAY, 0.66f, 0.72f, 0.82f);
        set(p, PAL_CLOUD_SHADOW_NIGHT, 0.16f, 0.22f, 0.34f);
        set(p, PAL_WATER_SHALLOW, 0.25f, 0.62f, 0.64f);
        set(p, PAL_WATER_DEEP, 0.08f, 0.30f, 0.42f);
        set(p, PAL_TORCH_COLOR, 0.92f, 0.74f, 0.52f);
        set(p, PAL_SHADOW_TINT, 0.36f, 0.44f, 0.58f);
        set(p, PAL_NETHER_FOG, 0.34f, 0.16f, 0.13f);
        set(p, PAL_NETHER_AMBIENT, 0.55f, 0.28f, 0.22f);
        set(p, PAL_END_SKY, 0.10f, 0.08f, 0.16f);
        set(p, PAL_END_FOG, 0.18f, 0.14f, 0.28f);
        set(p, PAL_END_GLOW, 0.68f, 0.52f, 0.88f);
        set(p, PAL_AURORA_A, 0.30f, 0.86f, 0.70f);
        set(p, PAL_AURORA_B, 0.50f, 0.42f, 0.92f);
        return p;
    }

    /** Deterministic default optics (order = OPTICS_KEYS). */
    public static float[] defaultOptics() {
        float[] o = new float[OPTICS_FLOATS];
        o[OPT_SUN_INTENSITY] = 1.20f;
        o[OPT_MOON_INTENSITY] = 0.40f;
        o[OPT_SUN_SIZE] = 1.05f;
        o[OPT_SUN_HALO] = 0.50f;
        o[OPT_AMBIENT_BOOST] = 0.40f;
        o[OPT_SHADOW_STRENGTH] = 0.60f;
        o[OPT_SSCS_LENGTH] = 1.00f;
        o[OPT_AO_STRENGTH] = 0.50f;
        o[OPT_TORCH_INTENSITY] = 1.10f;
        o[OPT_EMISSIVE_BOOST] = 1.20f;
        o[OPT_BLOCKLIGHT_BOUNCE] = 0.30f;
        o[OPT_FOG_DENSITY] = 0.40f;
        o[OPT_FOG_START] = 0.15f;
        o[OPT_FOG_HEIGHT] = 0.30f;
        o[OPT_RAIN_PUDDLES] = 0.45f;
        o[OPT_CLOUD_STYLE] = 3.00f; // cumulus
        o[OPT_CLOUD_COVERAGE] = 0.50f;
        o[OPT_CLOUD_DENSITY] = 0.70f;
        o[OPT_CLOUD_SOFTNESS] = 0.35f;
        o[OPT_CLOUD_HEIGHT] = 192.0f;
        o[OPT_CLOUD_SPEED] = 1.00f;
        o[OPT_STAR_INTENSITY] = 0.80f;
        o[OPT_AURORA_INTENSITY] = 0.35f;
        o[OPT_WATER_CLARITY] = 0.70f;
        o[OPT_WATER_REFLECT] = 0.60f;
        o[OPT_WATER_WAVE_SPEED] = 1.00f;
        o[OPT_WATER_WAVE_AMP] = 0.50f;
        o[OPT_WATER_CAUSTICS] = 0.60f;
        o[OPT_WATER_FRESNEL] = 0.70f;
        o[OPT_FOLIAGE_WAVE_AMP] = 0.50f;
        o[OPT_FOLIAGE_WAVE_SPEED] = 1.00f;
        o[OPT_GODRAY_INTENSITY] = 0.40f;
        o[OPT_BLOOM_THRESHOLD] = 0.92f;
        o[OPT_BLOOM_INTENSITY] = 0.30f;
        o[OPT_TONEMAP] = 2.00f; // aces
        o[OPT_EXPOSURE] = 1.05f;
        o[OPT_CONTRAST] = 1.04f;
        o[OPT_SATURATION] = 1.08f;
        o[OPT_VIBRANCE] = 0.15f;
        o[OPT_VIGNETTE] = 0.12f;
        o[OPT_CEL_BANDS] = 0.0f;
        o[OPT_TILT_SHIFT] = 0.0f;
        o[OPT_CHROMATIC] = 0.0f;
        return o;
    }

    /** Deterministic default v3 visual-signature scalars (order = V3_KEYS). */
    public static float[] defaultV3() {
        return new float[]{
                -30.0f, // sun_path_rot
                1.0f,   // sun_shape (square)
                18.0f,  // sun_hdr
                0.85f,  // sun_bloom
                1.0f,   // cloud_thickness
                1.15f,  // cloud_brightness
                0.55f,  // cloud_shadow
                1.0f,   // cloud_scale
                0.09f,  // water_roughness
                26.0f,  // water_spec_hdr
                0.45f,  // water_darkness
                1.0f,   // water_wave_scale
                0.65f,  // haze_strength
                1.0f,   // shadow_contrast
                0.65f,  // leaf_sss
                0.20f,  // lens_flare
                2.8f,   // sky_horizon_pow
                2.0f,   // cloud_v3_style (puffy_bsl)
                0.55f,  // fog_haze_warmth
                0.06f   // water_fresnel_min
        };
    }

    /** Vanilla v3 visual-signature defaults (passthrough-aligned). */
    public static float[] vanillaV3() {
        float[] v = defaultV3();
        v[V3_SUN_PATH_ROT] = 0.0f;
        v[V3_SUN_SHAPE] = 1.0f;
        v[V3_HAZE_STRENGTH] = 0.0f;
        v[V3_LENS_FLARE] = 0.0f;
        v[V3_CLOUD_V3_STYLE] = 0.0f;
        return v;
    }

    private static void set(float[] p, int colorIdx, float r, float g, float b) {
        int i = colorIdx * 3;
        p[i] = r;
        p[i + 1] = g;
        p[i + 2] = b;
    }

    @Override
    public String toString() {
        return "PackEntry{rank=" + rank + ", id='" + id + "', name='" + name + "', vanilla=" + isVanilla + "}";
    }
}
