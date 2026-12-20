package com.bloodstream.core;

/**
 * Pure-Java 64+16 float CPU frame evaluator. Produces the exact
 * {@code uFrame[16]} (64 floats) and {@code uStyle[4]} (16 floats) layout from
 * the Bloodstream pipeline contract for any {@link PackEntry}, world time, rain,
 * dimension and {@link BloodKnobs}. Slot 0 (vanilla) is an exact identity.
 *
 * <p>One instance owns reusable scratch arrays and is safe to share when calls
 * are synchronized; {@link #evaluateStatic} uses a thread-local instance.
 */
public final class CpuFrameEvaluator {
    private static final ThreadLocal<CpuFrameEvaluator> TL = ThreadLocal.withInitial(CpuFrameEvaluator::new);
    private static final BloodKnobs DEFAULT_KNOBS = new BloodKnobs();

    private final float[] pal = new float[PackEntry.PALETTE_FLOATS];
    private final float[] opt = new float[PackEntry.OPTICS_FLOATS];

    public CpuFrameEvaluator() {}

    /** Thread-local convenience entry point. */
    public static void evaluateStatic(PackEntry entry, float worldTime01, float rain, int dim,
                                      BloodKnobs knobs, float[] outFrame, float[] outStyle) {
        TL.get().evaluate(entry, worldTime01, rain, dim, knobs, outFrame, outStyle);
    }

    /** Writes the exact slot-0 vanilla identity frame/style. */
    public static void fillIdentity(float[] outFrame, float[] outStyle) {
        if (outFrame == null || outFrame.length < 64) throw new IllegalArgumentException("outFrame must hold 64 floats");
        if (outStyle == null || outStyle.length < 16) throw new IllegalArgumentException("outStyle must hold 16 floats");
        for (int row = 0; row < 16; row++) {
            int o = row * 4;
            outFrame[o] = 1f;
            outFrame[o + 1] = 1f;
            outFrame[o + 2] = 1f;
            outFrame[o + 3] = 0f;
        }
        // [0] sunColor.rgb, sunIntensity (neutral 1.0)
        outFrame[3] = 1f;
        // [14] (exposure, bloomThresh, bloomIntensity, godrayIntensity)
        outFrame[56] = 1f;
        outFrame[57] = 0f;
        outFrame[58] = 0f;
        outFrame[59] = 0f;
        // [15] (contrast, saturation, vibrance, vignette)
        outFrame[60] = 1f;
        outFrame[61] = 1f;
        outFrame[62] = 0f;
        outFrame[63] = 0f;
        for (int i = 0; i < 16; i++) outStyle[i] = 0f;
    }

    public static boolean isIdentity(float[] frame, float[] style) {
        if (frame == null || frame.length < 64 || style == null || style.length < 16) return false;
        float[] refF = new float[64];
        float[] refS = new float[16];
        fillIdentity(refF, refS);
        for (int i = 0; i < 64; i++) {
            if (Float.floatToIntBits(frame[i]) != Float.floatToIntBits(refF[i])) return false;
        }
        for (int i = 0; i < 16; i++) {
            if (Float.floatToIntBits(style[i]) != Float.floatToIntBits(refS[i])) return false;
        }
        return true;
    }

    public synchronized void evaluate(PackEntry entry, float worldTime01, float rain, int dim,
                                      BloodKnobs knobs, float[] outFrame, float[] outStyle) {
        if (outFrame == null || outFrame.length < 64) throw new IllegalArgumentException("outFrame must hold 64 floats");
        if (outStyle == null || outStyle.length < 16) throw new IllegalArgumentException("outStyle must hold 16 floats");
        if (entry == null || entry.isVanilla || entry.rank == 0) {
            fillIdentity(outFrame, outStyle);
            return;
        }
        BloodKnobs k = knobs == null ? DEFAULT_KNOBS : knobs;

        System.arraycopy(entry.palette, 0, pal, 0, PackEntry.PALETTE_FLOATS);
        System.arraycopy(entry.optics, 0, opt, 0, PackEntry.OPTICS_FLOATS);

        // ---- 1. Smooth circular dawn -> noon -> sunset -> night interpolation ----
        float u = worldTime01;
        if (!Float.isFinite(u)) u = 0f;
        u = u - (float) Math.floor(u);
        float scaled = u * 4f;
        int seg = Math.min(3, Math.max(0, (int) scaled));
        float frac = scaled - seg;
        if (frac < 0f) frac = 0f;
        if (frac > 1f) frac = 1f;
        float t = frac * frac * (3f - 2f * frac);

        interpGroup(PackEntry.PAL_SUN_DAWN, 0, 1, 2, 3, seg, t);
        interpGroup(PackEntry.PAL_ZENITH_DAWN, 4, 5, 6, 7, seg, t);
        interpGroup(PackEntry.PAL_HORIZON_DAWN, 8, 9, 10, 11, seg, t);
        interpGroup(PackEntry.PAL_AMBIENT_DAY, 12, 12, 12, 13, seg, t);
        interpGroup(PackEntry.PAL_FOG_DAY, 15, 15, 16, 17, seg, t);
        interpGroup(PackEntry.PAL_CLOUD_SHADOW_DAY, 21, 21, 21, 22, seg, t);
        interpCloudLit(seg, t);

        // ---- 2. Rain desaturation + fog blend ----
        float r = Float.isFinite(rain) ? clamp(rain, 0f, 1f) : 0f;
        if (r > 0f) {
            float desat = 0.28f * r;
            for (int ci = 0; ci < PackEntry.PALETTE_COLORS; ci++) {
                if (ci >= PackEntry.PAL_NETHER_FOG && ci <= PackEntry.PAL_END_GLOW) continue;
                if (ci == PackEntry.PAL_FOG_RAIN) continue;
                desatPal(ci, desat);
            }
            blendPal(PackEntry.PAL_FOG_DAY, PackEntry.PAL_FOG_RAIN, 0.65f * r);
        }

        // ---- 3. Temperature / tint shift ----
        float temp = Float.isFinite(k.temperature) ? clamp(k.temperature, -1f, 1f) : 0f;
        if (temp != 0f) {
            float mr = 1f + 0.18f * temp;
            float mb = 1f - 0.16f * temp;
            for (int ci = 0; ci < PackEntry.PALETTE_COLORS; ci++) {
                if (ci >= PackEntry.PAL_NETHER_FOG && ci <= PackEntry.PAL_END_GLOW) continue;
                int i = ci * 3;
                pal[i] = clamp01(pal[i] * mr);
                pal[i + 2] = clamp01(pal[i + 2] * mb);
            }
        }

        // ---- 4. Optics snapshot + rain scalar adjustments ----
        float sunI = opt[PackEntry.OPT_SUN_INTENSITY];
        float moonI = opt[PackEntry.OPT_MOON_INTENSITY];
        float sunSize = opt[PackEntry.OPT_SUN_SIZE];
        float sunHalo = opt[PackEntry.OPT_SUN_HALO];
        float ambientBoost = opt[PackEntry.OPT_AMBIENT_BOOST];
        float shadowStrength = opt[PackEntry.OPT_SHADOW_STRENGTH];
        float aoStrength = opt[PackEntry.OPT_AO_STRENGTH];
        float emissiveBoost = opt[PackEntry.OPT_EMISSIVE_BOOST];
        float blocklightBounce = opt[PackEntry.OPT_BLOCKLIGHT_BOUNCE];
        float fogDensity = opt[PackEntry.OPT_FOG_DENSITY];
        float fogStart = opt[PackEntry.OPT_FOG_START];
        float fogHeight = opt[PackEntry.OPT_FOG_HEIGHT];
        float rainPuddles = opt[PackEntry.OPT_RAIN_PUDDLES];
        int cloudStyle = clamp(Math.round(opt[PackEntry.OPT_CLOUD_STYLE]), 0, 4);
        float cloudCoverage = opt[PackEntry.OPT_CLOUD_COVERAGE];
        float cloudDensity = opt[PackEntry.OPT_CLOUD_DENSITY];
        float cloudSoftness = opt[PackEntry.OPT_CLOUD_SOFTNESS];
        float cloudHeight = opt[PackEntry.OPT_CLOUD_HEIGHT];
        float cloudSpeed = opt[PackEntry.OPT_CLOUD_SPEED];
        float starI = opt[PackEntry.OPT_STAR_INTENSITY];
        float auroraI = opt[PackEntry.OPT_AURORA_INTENSITY];
        float waterClarity = opt[PackEntry.OPT_WATER_CLARITY];
        float waterReflect = opt[PackEntry.OPT_WATER_REFLECT];
        float waterWaveSpeed = opt[PackEntry.OPT_WATER_WAVE_SPEED];
        float waterWaveAmp = opt[PackEntry.OPT_WATER_WAVE_AMP];
        float waterCaustics = opt[PackEntry.OPT_WATER_CAUSTICS];
        float waterFresnel = opt[PackEntry.OPT_WATER_FRESNEL];
        float godray = opt[PackEntry.OPT_GODRAY_INTENSITY];
        float bloomThresh = opt[PackEntry.OPT_BLOOM_THRESHOLD];
        float bloomIntensity = opt[PackEntry.OPT_BLOOM_INTENSITY];
        int tonemapMode = clamp(Math.round(opt[PackEntry.OPT_TONEMAP]), 0, 5);
        float exposure = opt[PackEntry.OPT_EXPOSURE];
        float contrast = opt[PackEntry.OPT_CONTRAST];
        float saturation = opt[PackEntry.OPT_SATURATION];
        float vibrance = opt[PackEntry.OPT_VIBRANCE];
        float vignette = opt[PackEntry.OPT_VIGNETTE];
        float celBands = opt[PackEntry.OPT_CEL_BANDS];
        float tiltShift = opt[PackEntry.OPT_TILT_SHIFT];
        float chromatic = opt[PackEntry.OPT_CHROMATIC];

        if (r > 0f) {
            sunI *= 1f - 0.45f * r;
            moonI *= 1f - 0.35f * r;
            ambientBoost *= 1f - 0.10f * r;
            cloudCoverage = lerp(cloudCoverage, 1f, 0.45f * r);
            cloudDensity = clamp01(cloudDensity + 0.20f * r);
            fogDensity = clamp(fogDensity * (1f + 0.80f * r) + 0.08f * r, 0f, 1.5f);
            exposure *= 1f - 0.06f * r;
            saturation *= 1f - 0.10f * r;
            waterClarity = clamp01(waterClarity * (1f - 0.20f * r));
            bloomIntensity *= 1f - 0.20f * r;
            starI *= 1f - 0.85f * r;
            auroraI *= 1f - 0.75f * r;
            rainPuddles = clamp01(rainPuddles + 0.35f * r);
        }

        // ---- 5. Dimension handling (0 overworld, -1 nether, 1 end) ----
        if (dim == -1) {
            float nfR = pal[PackEntry.PAL_NETHER_FOG * 3];
            float nfG = pal[PackEntry.PAL_NETHER_FOG * 3 + 1];
            float nfB = pal[PackEntry.PAL_NETHER_FOG * 3 + 2];
            float naR = pal[PackEntry.PAL_NETHER_AMBIENT * 3];
            float naG = pal[PackEntry.PAL_NETHER_AMBIENT * 3 + 1];
            float naB = pal[PackEntry.PAL_NETHER_AMBIENT * 3 + 2];
            setPal(PackEntry.PAL_SUN_DAWN, 1.00f, 0.42f, 0.18f);
            setPal(PackEntry.PAL_ZENITH_DAWN, nfR * 0.35f, nfG * 0.35f, nfB * 0.35f);
            setPal(PackEntry.PAL_HORIZON_DAWN, nfR * 0.80f, nfG * 0.80f, nfB * 0.80f);
            setPal(PackEntry.PAL_AMBIENT_DAY, naR, naG, naB);
            setPal(PackEntry.PAL_AMBIENT_GROUND, naR * 0.45f, naG * 0.45f, naB * 0.45f);
            setPal(PackEntry.PAL_FOG_DAY, nfR, nfG, nfB);
            setPal(PackEntry.PAL_CLOUD_LIT_DAY, lerp(naR, nfR, 0.4f), lerp(naG, nfG, 0.4f), lerp(naB, nfB, 0.4f));
            setPal(PackEntry.PAL_CLOUD_SHADOW_DAY, nfR * 0.5f, nfG * 0.5f, nfB * 0.5f);
            setPal(PackEntry.PAL_AURORA_A, naR, naG, naB);
            setPal(PackEntry.PAL_AURORA_B, nfR, nfG, nfB);
            sunI = 0.18f;
            moonI = 0f;
            starI = 0f;
            auroraI = 0f;
            cloudStyle = 0;
            cloudCoverage = 0f;
            cloudDensity = 0f;
            fogDensity = Math.max(0.85f, fogDensity);
            fogStart = Math.min(fogStart, 0.04f);
            waterReflect = Math.min(waterReflect, 0.40f);
            exposure = Math.min(exposure * 1.04f, 2.0f);
        } else if (dim == 1) {
            float esR = pal[PackEntry.PAL_END_SKY * 3];
            float esG = pal[PackEntry.PAL_END_SKY * 3 + 1];
            float esB = pal[PackEntry.PAL_END_SKY * 3 + 2];
            float efR = pal[PackEntry.PAL_END_FOG * 3];
            float efG = pal[PackEntry.PAL_END_FOG * 3 + 1];
            float efB = pal[PackEntry.PAL_END_FOG * 3 + 2];
            float egR = pal[PackEntry.PAL_END_GLOW * 3];
            float egG = pal[PackEntry.PAL_END_GLOW * 3 + 1];
            float egB = pal[PackEntry.PAL_END_GLOW * 3 + 2];
            setPal(PackEntry.PAL_SUN_DAWN, egR * 0.9f, egG * 0.9f, egB * 0.9f);
            setPal(PackEntry.PAL_ZENITH_DAWN, esR, esG, esB);
            setPal(PackEntry.PAL_HORIZON_DAWN, lerp(esR, efR, 0.45f), lerp(esG, efG, 0.45f), lerp(esB, efB, 0.45f));
            setPal(PackEntry.PAL_AMBIENT_DAY, lerp(esR, egR, 0.35f), lerp(esG, egG, 0.35f), lerp(esB, egB, 0.35f));
            setPal(PackEntry.PAL_AMBIENT_GROUND, lerp(esR, egR, 0.12f), lerp(esG, egG, 0.12f), lerp(esB, egB, 0.12f));
            setPal(PackEntry.PAL_FOG_DAY, efR, efG, efB);
            setPal(PackEntry.PAL_CLOUD_LIT_DAY, egR, egG, egB);
            setPal(PackEntry.PAL_CLOUD_SHADOW_DAY, esR * 0.6f, esG * 0.6f, esB * 0.6f);
            setPal(PackEntry.PAL_AURORA_A, egR, egG, egB);
            setPal(PackEntry.PAL_AURORA_B, lerp(efR, egR, 0.5f), lerp(efG, egG, 0.5f), lerp(efB, egB, 0.5f));
            sunI = 0.35f;
            moonI = 0.20f;
            starI = Math.max(1.0f, starI);
            auroraI = Math.max(0.55f, auroraI);
            cloudStyle = 0;
            cloudCoverage = 0f;
            cloudDensity = 0f;
            fogDensity = clamp(fogDensity, 0.35f, 0.45f);
            fogStart = Math.min(fogStart, 0.08f);
            waterClarity = Math.max(0.80f, waterClarity);
        }

        // ---- 6. Live zero-reload knobs ----
        float exposureMul, contrastMul, saturationMul, vibranceMul;
        float sunMul, moonMul, ambientMul, shadowMul, torchWarmth, emissiveMul;
        float fogMul, fogStartAdd, cloudCovMul, waterClarityMul, waterReflectMul, waterWaveAmpMul;
        float auroraMul, starMul, bloomMul, bloomThresholdMul, godrayMul, vignetteMul;
        float celOverride, tiltOverride;
        int tonemapOverride, cloudStyleOverride;
        synchronized (k) {
            exposureMul = k.exposureMul;
            contrastMul = k.contrastMul;
            saturationMul = k.saturationMul;
            vibranceMul = k.vibranceMul;
            sunMul = k.sunIntensityMul;
            moonMul = k.moonIntensityMul;
            ambientMul = k.ambientBoostMul;
            shadowMul = k.shadowStrengthMul;
            torchWarmth = k.torchWarmth;
            emissiveMul = k.emissiveGlowMul;
            fogMul = k.fogMul;
            fogStartAdd = k.fogStartAdd;
            cloudCovMul = k.cloudCoverageMul;
            waterClarityMul = k.waterClarityMul;
            waterReflectMul = k.waterReflectMul;
            waterWaveAmpMul = k.waterWaveAmpMul;
            auroraMul = k.auroraIntensityMul;
            starMul = k.starBrightnessMul;
            bloomMul = k.bloomMul;
            bloomThresholdMul = k.bloomThresholdMul;
            godrayMul = k.godrayMul;
            vignetteMul = k.vignetteMul;
            celOverride = k.celOverride;
            tiltOverride = k.tiltOverride;
            tonemapOverride = k.tonemapOverride;
            cloudStyleOverride = k.cloudStyleOverride;
        }

        if (torchWarmth != 0f) {
            float w = clamp(torchWarmth, -1f, 1f);
            int ti = PackEntry.PAL_TORCH_COLOR * 3;
            pal[ti] = clamp01(pal[ti] * (1f + 0.40f * w));
            pal[ti + 1] = clamp01(pal[ti + 1] * (1f + 0.12f * w));
            pal[ti + 2] = clamp01(pal[ti + 2] * (1f - 0.45f * w));
        }

        exposure *= exposureMul;
        contrast *= contrastMul;
        saturation *= saturationMul;
        vibrance *= vibranceMul;
        sunI *= sunMul;
        moonI *= moonMul;
        ambientBoost *= ambientMul;
        shadowStrength *= shadowMul;
        emissiveBoost *= emissiveMul;
        fogDensity *= fogMul;
        fogStart += fogStartAdd;
        cloudCoverage *= cloudCovMul;
        waterClarity *= waterClarityMul;
        waterReflect *= waterReflectMul;
        waterWaveAmp *= waterWaveAmpMul;
        auroraI *= auroraMul;
        starI *= starMul;
        bloomIntensity *= bloomMul;
        bloomThresh *= bloomThresholdMul;
        godray *= godrayMul;
        vignette *= vignetteMul;

        if (cloudStyleOverride > 0) cloudStyle = clamp(cloudStyleOverride - 1, 0, 4);
        if (tonemapOverride > 0) {
            int idx = Math.min(tonemapOverride, 6);
            tonemapMode = new int[]{0, 0, 1, 2, 3, 4, 5}[idx];
        }
        if (celOverride >= 3f) celBands = clamp(celOverride, 3f, 8f);
        if (tiltOverride > 0.001f) tiltShift = clamp(tiltOverride, 0f, 1f);

        // ---- 7. Write 64-float uFrame[16] ----
        // [0] sunColor.rgb, sunIntensity
        writeRow3(outFrame, 0, PackEntry.PAL_SUN_DAWN, sunI);
        // [1] moonColor.rgb, moonIntensity
        writeRow3(outFrame, 1, PackEntry.PAL_SUN_NIGHT, moonI);
        // [2] ambientSky.rgb, ambientBoost
        writeRow3(outFrame, 2, PackEntry.PAL_AMBIENT_DAY, ambientBoost);
        // [3] ambientGround.rgb, shadowStrength
        writeRow3(outFrame, 3, PackEntry.PAL_AMBIENT_GROUND, shadowStrength);
        // [4] skyZenith.rgb, starIntensity
        writeRow3(outFrame, 4, PackEntry.PAL_ZENITH_DAWN, starI);
        // [5] skyHorizon.rgb, fogDensity
        writeRow3(outFrame, 5, PackEntry.PAL_HORIZON_DAWN, fogDensity);
        // [6] fogColor.rgb, fogStart
        writeRow3(outFrame, 6, PackEntry.PAL_FOG_DAY, fogStart);
        // [7] cloudLit.rgb, cloudCoverage
        writeRow3(outFrame, 7, PackEntry.PAL_CLOUD_LIT_DAY, cloudCoverage);
        // [8] cloudShadow.rgb, cloudHeight
        writeRow3(outFrame, 8, PackEntry.PAL_CLOUD_SHADOW_DAY, cloudHeight);
        // [9] waterShallow.rgb, waterClarity
        writeRow3(outFrame, 9, PackEntry.PAL_WATER_SHALLOW, waterClarity);
        // [10] waterDeep.rgb, waterReflect
        writeRow3(outFrame, 10, PackEntry.PAL_WATER_DEEP, waterReflect);
        // [11] torchColor.rgb, emissiveBoost
        writeRow3(outFrame, 11, PackEntry.PAL_TORCH_COLOR, emissiveBoost);
        // [12] shadowTint.rgb, aoStrength
        writeRow3(outFrame, 12, PackEntry.PAL_SHADOW_TINT, aoStrength);
        // [13] auroraA.rgb, auroraIntensity
        writeRow3(outFrame, 13, PackEntry.PAL_AURORA_A, auroraI);
        // [14] (exposure, bloomThresh, bloomIntensity, godrayIntensity)
        outFrame[56] = nonNeg(exposure);
        outFrame[57] = clamp01(bloomThresh);
        outFrame[58] = nonNeg(bloomIntensity);
        outFrame[59] = nonNeg(godray);
        // [15] (contrast, saturation, vibrance, vignette)
        outFrame[60] = nonNeg(contrast);
        outFrame[61] = nonNeg(saturation);
        outFrame[62] = vibrance;
        outFrame[63] = clamp01(vignette);

        // ---- 8. Write 16-float uStyle[4] ----
        // [0] (cloudStyle, cloudSpeed, cloudDensity, cloudSoftness)
        outStyle[0] = cloudStyle;
        outStyle[1] = finite(cloudSpeed);
        outStyle[2] = clamp01(cloudDensity);
        outStyle[3] = clamp01(cloudSoftness);
        // [1] (waterWaveSpeed, waterWaveAmp, waterCaustics, waterFresnel)
        outStyle[4] = nonNeg(waterWaveSpeed);
        outStyle[5] = nonNeg(waterWaveAmp);
        outStyle[6] = clamp01(waterCaustics);
        outStyle[7] = clamp01(waterFresnel);
        // [2] (sunSize, sunHalo, fogHeight, rainPuddles)
        outStyle[8] = nonNeg(sunSize);
        outStyle[9] = clamp01(sunHalo);
        outStyle[10] = clamp01(fogHeight);
        outStyle[11] = clamp01(rainPuddles);
        // [3] (celBands, tiltShift, blocklightBounce, tonemapMode)
        outStyle[12] = clamp(celBands, 0f, 8f);
        outStyle[13] = clamp01(tiltShift);
        outStyle[14] = clamp01(blocklightBounce);
        outStyle[15] = tonemapMode;

        // Keep chromatic out of the 80 floats contract but sanitize inputs invariant.
        if (!Float.isFinite(chromatic)) chromatic = 0f;
    }

    private void interpGroup(int dstColor, int k0, int k1, int k2, int k3, int seg, float t) {
        int a, b;
        switch (seg) {
            case 0 -> { a = k0; b = k1; }
            case 1 -> { a = k1; b = k2; }
            case 2 -> { a = k2; b = k3; }
            default -> { a = k3; b = k0; }
        }
        lerpPal(dstColor, a, b, t);
    }

    private void interpCloudLit(int seg, float t) {
        int day = PackEntry.PAL_CLOUD_LIT_DAY * 3;
        int sunset = PackEntry.PAL_CLOUD_LIT_SUNSET * 3;
        int shadowNight = PackEntry.PAL_CLOUD_SHADOW_NIGHT * 3;
        float dayR = pal[day], dayG = pal[day + 1], dayB = pal[day + 2];
        float setR = pal[sunset], setG = pal[sunset + 1], setB = pal[sunset + 2];
        float snR = pal[shadowNight], snG = pal[shadowNight + 1], snB = pal[shadowNight + 2];
        float nR = lerp(dayR, snR, 0.85f);
        float nG = lerp(dayG, snG, 0.85f);
        float nB = lerp(dayB, snB, 0.85f);
        float r, g, b;
        switch (seg) {
            case 0 -> { r = dayR; g = dayG; b = dayB; }
            case 1 -> { r = lerp(dayR, setR, t); g = lerp(dayG, setG, t); b = lerp(dayB, setB, t); }
            case 2 -> { r = lerp(setR, nR, t); g = lerp(setG, nG, t); b = lerp(setB, nB, t); }
            default -> { r = lerp(nR, dayR, t); g = lerp(nG, dayG, t); b = lerp(nB, dayB, t); }
        }
        pal[day] = clamp01(r);
        pal[day + 1] = clamp01(g);
        pal[day + 2] = clamp01(b);
    }

    private void lerpPal(int dstColor, int aColor, int bColor, float t) {
        int a = aColor * 3, b = bColor * 3, d = dstColor * 3;
        float r0 = pal[a], g0 = pal[a + 1], b0 = pal[a + 2];
        float r1 = pal[b], g1 = pal[b + 1], b1 = pal[b + 2];
        pal[d] = clamp01(lerp(r0, r1, t));
        pal[d + 1] = clamp01(lerp(g0, g1, t));
        pal[d + 2] = clamp01(lerp(b0, b1, t));
    }

    private void blendPal(int dstColor, int srcColor, float t) {
        lerpPal(dstColor, dstColor, srcColor, t);
    }

    private void desatPal(int colorIdx, float amount) {
        int i = colorIdx * 3;
        float r = pal[i], g = pal[i + 1], b = pal[i + 2];
        float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
        pal[i] = clamp01(lerp(r, luma, amount));
        pal[i + 1] = clamp01(lerp(g, luma, amount));
        pal[i + 2] = clamp01(lerp(b, luma, amount));
    }

    private void setPal(int colorIdx, float r, float g, float b) {
        int i = colorIdx * 3;
        pal[i] = clamp01(r);
        pal[i + 1] = clamp01(g);
        pal[i + 2] = clamp01(b);
    }

    private void writeRow3(float[] outFrame, int row, int colorIdx, float scalar) {
        int o = row * 4;
        int c = colorIdx * 3;
        outFrame[o] = clamp01(pal[c]);
        outFrame[o + 1] = clamp01(pal[c + 1]);
        outFrame[o + 2] = clamp01(pal[c + 2]);
        outFrame[o + 3] = finite(scalar);
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static float nonNeg(float v) {
        return Float.isFinite(v) ? Math.max(0f, v) : 0f;
    }

    private static float finite(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
