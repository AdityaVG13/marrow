package com.bloodstream.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * All live zero-reload tinkering knobs (Lighting / World / Color / FX).
 * Every field is public and instantly consumed by {@link CpuFrameEvaluator}
 * and the GLSL uniform bridge; no shader or pack reload is required.
 */
public final class BloodKnobs {
    public static final String[] PROFILE_NAMES = {"Flash", "Pulse", "Artery", "Crimson", "Overdrive"};
    public static final String[] TRANSITION_NAMES = {"Instant", "Pulse Wave", "Artery Wipe", "Iris Portal", "Dissolve", "Crossfade"};
    public static final String[] TONEMAP_NAMES = {"Pack", "Vanilla", "Reinhard", "ACES", "AgX", "Filmic", "Uncharted2"};
    public static final String[] CLOUD_NAMES = {"Pack", "Off", "Blocky", "Wispy", "Cumulus", "Layered"};
    public static final String[] RIM_NAMES = {"Crimson", "Gold", "Cyan", "Ice", "Emerald", "White"};
    public static final String[] SHADOW_CACHE_NAMES = {"Off", "4-Frame", "Smart Dirty"};

    public static final float[][] RIM_COLORS = {
            {0.95f, 0.10f, 0.16f}, // Crimson
            {1.00f, 0.72f, 0.22f}, // Gold
            {0.20f, 0.86f, 1.00f}, // Cyan
            {0.72f, 0.90f, 1.00f}, // Ice
            {0.18f, 0.90f, 0.55f}, // Emerald
            {1.00f, 1.00f, 1.00f}  // White
    };

    /** Knob tonemap override (0=Pack) -> shader tonemapMode 0..5. */
    private static final int[] TONEMAP_OVERRIDE_TO_MODE = {0, 0, 1, 2, 3, 4, 5};

    // ---- Lighting ----
    public float exposureMul = 1.0f;
    public float contrastMul = 1.0f;
    public float saturationMul = 1.0f;
    public float vibranceMul = 1.0f;
    public float sunIntensityMul = 1.0f;
    public float moonIntensityMul = 1.0f;
    public float ambientBoostMul = 1.0f;
    public float shadowStrengthMul = 1.0f;
    public float torchWarmth = 0.0f;
    public float emissiveGlowMul = 1.0f;
    public float temperature = 0.0f;
    public int tonemapOverride = 0;

    // ---- World ----
    public float fogMul = 1.0f;
    public float fogStartAdd = 0.0f;
    public float cloudCoverageMul = 1.0f;
    public int cloudStyleOverride = 0;
    public float waterClarityMul = 1.0f;
    public float waterReflectMul = 1.0f;
    public float waterWaveAmpMul = 1.0f;
    public float foliageWaveAmpMul = 1.0f;
    public float auroraIntensityMul = 1.0f;
    public float starBrightnessMul = 1.0f;

    // ---- FX / Transitions / Post ----
    public int transitionMode = 1;
    public float transitionDuration = 0.55f;
    public float waveRadius = 220.0f;
    public float rimGlow = 1.0f;
    public int rimColor = 0;
    public float chromaticRipple = 0.0f;
    public float bloomMul = 1.0f;
    public float bloomThresholdMul = 1.0f;
    public float godrayMul = 1.0f;
    public float vignetteMul = 1.0f;
    public float celOverride = 0.0f;
    public float tiltOverride = 0.0f;
    public float splitX = 0.5f;
    public boolean splitScreen = false;
    public float timeTint = 0.0f;
    public boolean showHud = true;
    public int shadowCacheMode = 2;
    public boolean wavingEnabled = true;
    public float shadowDistScale = 1.0f;
    public boolean forceV1 = false;

    public BloodKnobs() {}

    public BloodKnobs(BloodKnobs other) {
        if (other != null) copyFrom(other);
    }

    /** Restores every knob to its clean default. */
    public void reset() {
        exposureMul = 1.0f;
        contrastMul = 1.0f;
        saturationMul = 1.0f;
        vibranceMul = 1.0f;
        sunIntensityMul = 1.0f;
        moonIntensityMul = 1.0f;
        ambientBoostMul = 1.0f;
        shadowStrengthMul = 1.0f;
        torchWarmth = 0.0f;
        emissiveGlowMul = 1.0f;
        temperature = 0.0f;
        tonemapOverride = 0;
        fogMul = 1.0f;
        fogStartAdd = 0.0f;
        cloudCoverageMul = 1.0f;
        cloudStyleOverride = 0;
        waterClarityMul = 1.0f;
        waterReflectMul = 1.0f;
        waterWaveAmpMul = 1.0f;
        foliageWaveAmpMul = 1.0f;
        auroraIntensityMul = 1.0f;
        starBrightnessMul = 1.0f;
        transitionMode = 1;
        transitionDuration = 0.55f;
        waveRadius = 220.0f;
        rimGlow = 1.0f;
        rimColor = 0;
        chromaticRipple = 0.0f;
        bloomMul = 1.0f;
        bloomThresholdMul = 1.0f;
        godrayMul = 1.0f;
        vignetteMul = 1.0f;
        celOverride = 0.0f;
        tiltOverride = 0.0f;
        splitX = 0.5f;
        splitScreen = false;
        timeTint = 0.0f;
        showHud = true;
        shadowCacheMode = 2;
        wavingEnabled = true;
        shadowDistScale = 1.0f;
        forceV1 = false;
    }

    public BloodKnobs copy() {
        BloodKnobs k = new BloodKnobs();
        k.copyFrom(this);
        return k;
    }

    public void copyFrom(BloodKnobs o) {
        if (o == null) return;
        exposureMul = o.exposureMul;
        contrastMul = o.contrastMul;
        saturationMul = o.saturationMul;
        vibranceMul = o.vibranceMul;
        sunIntensityMul = o.sunIntensityMul;
        moonIntensityMul = o.moonIntensityMul;
        ambientBoostMul = o.ambientBoostMul;
        shadowStrengthMul = o.shadowStrengthMul;
        torchWarmth = o.torchWarmth;
        emissiveGlowMul = o.emissiveGlowMul;
        temperature = o.temperature;
        tonemapOverride = o.tonemapOverride;
        fogMul = o.fogMul;
        fogStartAdd = o.fogStartAdd;
        cloudCoverageMul = o.cloudCoverageMul;
        cloudStyleOverride = o.cloudStyleOverride;
        waterClarityMul = o.waterClarityMul;
        waterReflectMul = o.waterReflectMul;
        waterWaveAmpMul = o.waterWaveAmpMul;
        foliageWaveAmpMul = o.foliageWaveAmpMul;
        auroraIntensityMul = o.auroraIntensityMul;
        starBrightnessMul = o.starBrightnessMul;
        transitionMode = o.transitionMode;
        transitionDuration = o.transitionDuration;
        waveRadius = o.waveRadius;
        rimGlow = o.rimGlow;
        rimColor = o.rimColor;
        chromaticRipple = o.chromaticRipple;
        bloomMul = o.bloomMul;
        bloomThresholdMul = o.bloomThresholdMul;
        godrayMul = o.godrayMul;
        vignetteMul = o.vignetteMul;
        celOverride = o.celOverride;
        tiltOverride = o.tiltOverride;
        splitX = o.splitX;
        splitScreen = o.splitScreen;
        timeTint = o.timeTint;
        showHud = o.showHud;
        shadowCacheMode = o.shadowCacheMode;
        wavingEnabled = o.wavingEnabled;
        shadowDistScale = o.shadowDistScale;
        forceV1 = o.forceV1;
    }

    /** Current rim colour as RGB 0..1 (copy; safe to modify). */
    public float[] rimRgb() {
        int idx = Math.max(0, Math.min(RIM_COLORS.length - 1, rimColor));
        return RIM_COLORS[idx].clone();
    }

    /** Maps the knob tonemap override to the shader tonemapMode 0..5. */
    public int tonemapModeOverride() {
        int i = Math.max(0, Math.min(TONEMAP_OVERRIDE_TO_MODE.length - 1, tonemapOverride));
        return TONEMAP_OVERRIDE_TO_MODE[i];
    }

    /** Maps the knob cloud style override (0=Pack, 1..5) to shader cloudStyle 0..4, or -1 when Pack. */
    public int cloudStyleModeOverride() {
        if (cloudStyleOverride <= 0) return -1;
        return Math.max(0, Math.min(4, cloudStyleOverride - 1));
    }

    /**
     * Fixed 32-float knob vector for the native bridge / uniform packing:
     * 0 exposureMul, 1 contrastMul, 2 saturationMul, 3 vibranceMul,
     * 4 sunIntensityMul, 5 moonIntensityMul, 6 ambientBoostMul, 7 shadowStrengthMul,
     * 8 torchWarmth, 9 emissiveGlowMul, 10 temperature, 11 tonemapOverride,
     * 12 fogMul, 13 fogStartAdd, 14 cloudCoverageMul, 15 cloudStyleOverride,
     * 16 waterClarityMul, 17 waterReflectMul, 18 waterWaveAmpMul, 19 foliageWaveAmpMul,
     * 20 auroraIntensityMul, 21 starBrightnessMul, 22 transitionMode, 23 transitionDuration,
     * 24 waveRadius, 25 rimGlow, 26 rimColor, 27 chromaticRipple,
     * 28 bloomMul, 29 bloomThresholdMul, 30 godrayMul, 31 vignetteMul.
     */
    public synchronized float[] toFloatArray() {
        return new float[]{
                exposureMul, contrastMul, saturationMul, vibranceMul,
                sunIntensityMul, moonIntensityMul, ambientBoostMul, shadowStrengthMul,
                torchWarmth, emissiveGlowMul, temperature, tonemapOverride,
                fogMul, fogStartAdd, cloudCoverageMul, cloudStyleOverride,
                waterClarityMul, waterReflectMul, waterWaveAmpMul, foliageWaveAmpMul,
                auroraIntensityMul, starBrightnessMul, transitionMode, transitionDuration,
                waveRadius, rimGlow, rimColor, chromaticRipple,
                bloomMul, bloomThresholdMul, godrayMul, vignetteMul
        };
    }

    public static float[] defaultFloatArray() {
        return new BloodKnobs().toFloatArray();
    }

    /** Writes this knob set as pretty JSON (atomic replace). Returns false on I/O error. */
    public synchronized boolean save(Path path) {
        if (path == null) return false;
        try {
            writeJsonAtomic(path, toJsonObject().toString());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Loads knobs from JSON (flat object or config wrapper with a "knobs" object). Missing keys keep defaults. */
    public synchronized boolean loadInto(Path path) {
        if (path == null || !Files.isRegularFile(path)) return false;
        try {
            String text = Files.readString(path, StandardCharsets.UTF_8);
            JsonElement root = JsonParser.parseString(text);
            if (root == null || !root.isJsonObject()) return false;
            JsonObject obj = root.getAsJsonObject();
            JsonElement nested = obj.get("knobs");
            if (nested != null && nested.isJsonObject()) obj = nested.getAsJsonObject();
            fromJsonObject(obj);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static BloodKnobs load(Path path) {
        BloodKnobs k = new BloodKnobs();
        k.loadInto(path);
        return k;
    }

    public JsonObject toJsonObject() {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        JsonObject o = new JsonObject();
        o.addProperty("exposureMul", exposureMul);
        o.addProperty("contrastMul", contrastMul);
        o.addProperty("saturationMul", saturationMul);
        o.addProperty("vibranceMul", vibranceMul);
        o.addProperty("sunIntensityMul", sunIntensityMul);
        o.addProperty("moonIntensityMul", moonIntensityMul);
        o.addProperty("ambientBoostMul", ambientBoostMul);
        o.addProperty("shadowStrengthMul", shadowStrengthMul);
        o.addProperty("torchWarmth", torchWarmth);
        o.addProperty("emissiveGlowMul", emissiveGlowMul);
        o.addProperty("temperature", temperature);
        o.addProperty("tonemapOverride", tonemapOverride);
        o.addProperty("fogMul", fogMul);
        o.addProperty("fogStartAdd", fogStartAdd);
        o.addProperty("cloudCoverageMul", cloudCoverageMul);
        o.addProperty("cloudStyleOverride", cloudStyleOverride);
        o.addProperty("waterClarityMul", waterClarityMul);
        o.addProperty("waterReflectMul", waterReflectMul);
        o.addProperty("waterWaveAmpMul", waterWaveAmpMul);
        o.addProperty("foliageWaveAmpMul", foliageWaveAmpMul);
        o.addProperty("auroraIntensityMul", auroraIntensityMul);
        o.addProperty("starBrightnessMul", starBrightnessMul);
        o.addProperty("transitionMode", transitionMode);
        o.addProperty("transitionDuration", transitionDuration);
        o.addProperty("waveRadius", waveRadius);
        o.addProperty("rimGlow", rimGlow);
        o.addProperty("rimColor", rimColor);
        o.addProperty("chromaticRipple", chromaticRipple);
        o.addProperty("bloomMul", bloomMul);
        o.addProperty("bloomThresholdMul", bloomThresholdMul);
        o.addProperty("godrayMul", godrayMul);
        o.addProperty("vignetteMul", vignetteMul);
        o.addProperty("celOverride", celOverride);
        o.addProperty("tiltOverride", tiltOverride);
        o.addProperty("splitX", splitX);
        o.addProperty("splitScreen", splitScreen);
        o.addProperty("timeTint", timeTint);
        o.addProperty("showHud", showHud);
        o.addProperty("shadowCacheMode", shadowCacheMode);
        o.addProperty("wavingEnabled", wavingEnabled);
        o.addProperty("shadowDistScale", shadowDistScale);
        o.addProperty("forceV1", forceV1);
        return o;
    }

    private void fromJsonObject(JsonObject o) {
        exposureMul = f(o, "exposureMul", exposureMul);
        contrastMul = f(o, "contrastMul", contrastMul);
        saturationMul = f(o, "saturationMul", saturationMul);
        vibranceMul = f(o, "vibranceMul", vibranceMul);
        sunIntensityMul = f(o, "sunIntensityMul", sunIntensityMul);
        moonIntensityMul = f(o, "moonIntensityMul", moonIntensityMul);
        ambientBoostMul = f(o, "ambientBoostMul", ambientBoostMul);
        shadowStrengthMul = f(o, "shadowStrengthMul", shadowStrengthMul);
        torchWarmth = f(o, "torchWarmth", torchWarmth);
        emissiveGlowMul = f(o, "emissiveGlowMul", emissiveGlowMul);
        temperature = f(o, "temperature", temperature);
        tonemapOverride = i(o, "tonemapOverride", tonemapOverride);
        fogMul = f(o, "fogMul", fogMul);
        fogStartAdd = f(o, "fogStartAdd", fogStartAdd);
        cloudCoverageMul = f(o, "cloudCoverageMul", cloudCoverageMul);
        cloudStyleOverride = i(o, "cloudStyleOverride", cloudStyleOverride);
        waterClarityMul = f(o, "waterClarityMul", waterClarityMul);
        waterReflectMul = f(o, "waterReflectMul", waterReflectMul);
        waterWaveAmpMul = f(o, "waterWaveAmpMul", waterWaveAmpMul);
        foliageWaveAmpMul = f(o, "foliageWaveAmpMul", foliageWaveAmpMul);
        auroraIntensityMul = f(o, "auroraIntensityMul", auroraIntensityMul);
        starBrightnessMul = f(o, "starBrightnessMul", starBrightnessMul);
        transitionMode = clamp(i(o, "transitionMode", transitionMode), 0, 5);
        transitionDuration = clampF(f(o, "transitionDuration", transitionDuration), 0.05f, 1.5f);
        waveRadius = clampF(f(o, "waveRadius", waveRadius), 60f, 500f);
        rimGlow = clampF(f(o, "rimGlow", rimGlow), 0f, 2f);
        rimColor = clamp(i(o, "rimColor", rimColor), 0, RIM_COLORS.length - 1);
        chromaticRipple = clampF(f(o, "chromaticRipple", chromaticRipple), 0f, 1f);
        bloomMul = f(o, "bloomMul", bloomMul);
        bloomThresholdMul = f(o, "bloomThresholdMul", bloomThresholdMul);
        godrayMul = f(o, "godrayMul", godrayMul);
        vignetteMul = f(o, "vignetteMul", vignetteMul);
        celOverride = clampF(f(o, "celOverride", celOverride), 0f, 8f);
        tiltOverride = clampF(f(o, "tiltOverride", tiltOverride), 0f, 1f);
        splitX = clampF(f(o, "splitX", splitX), -1f, 1f);
        splitScreen = b(o, "splitScreen", splitScreen);
        timeTint = f(o, "timeTint", timeTint);
        showHud = b(o, "showHud", showHud);
        shadowCacheMode = clamp(i(o, "shadowCacheMode", shadowCacheMode), 0, 2);
        wavingEnabled = b(o, "wavingEnabled", wavingEnabled);
        shadowDistScale = clampF(f(o, "shadowDistScale", shadowDistScale), 0.1f, 4.0f);
        forceV1 = b(o, "forceV1", forceV1);
    }

    private static float f(JsonObject o, String key, float def) {
        try {
            if (!o.has(key) || o.get(key).isJsonNull()) return def;
            float v = o.get(key).getAsFloat();
            return Float.isFinite(v) ? v : def;
        } catch (Exception e) {
            return def;
        }
    }

    private static int i(JsonObject o, String key, int def) {
        try {
            if (!o.has(key) || o.get(key).isJsonNull()) return def;
            return Math.round(o.get(key).getAsFloat());
        } catch (Exception e) {
            return def;
        }
    }

    private static boolean b(JsonObject o, String key, boolean def) {
        try {
            if (!o.has(key) || o.get(key).isJsonNull()) return def;
            return o.get(key).getAsBoolean();
        } catch (Exception e) {
            return def;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clampF(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static void writeJsonAtomic(Path path, String json) throws IOException {
        Path abs = path.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent == null ? Path.of(".") : parent, abs.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, json, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort
            }
        }
    }
}
