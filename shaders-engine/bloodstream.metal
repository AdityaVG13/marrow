// Bloodstream — native Apple Metal Shading Language (MSL 3.1+ / Metal 4) shader engine.
// Standalone, Iris-free engine counterpart to the Bloodstream GLSL 410 Core pipeline.
// Clean-room implementation for Apple Silicon (M4): half/f16 math on hot display paths,
// coherent branch gating for sky/water/transition work, procedural noise (no lookup fetches).
//
// Bench ABI (matches tools/metal_bench.m exactly):
//   vertex output:    float4 position [[position]]; float2 uv [[user(locn0)]];
//   fragment buffer:  index 0 = 256-byte BloodUniforms block (16 x float4)
//   fragment textures: index 0 = color (RGBA16Float), index 1 = depth (Depth32Float),
//                      index 2 = lut (RGBA16Float, 256x1)
//   fragment sampler:  index 0 = linear, clamp-to-edge
//   color attachment:  index 0 = RGBA16Float
//
// Compact 256-byte uniform block mapping (contract Section 4 fields):
//   uScreen     (width, height, 1/width, 1/height)          -- zero -> 1280x832
//   uCamera     (camX, camY, camZ, timeSeconds)
//   uWorld      (worldTime01, sunAngleRad, rainStrength, dimension 0=ow/-1=nether/1=end)
//   uSunDir     (sunDir.xyz, isEyeInWater)
//   uSunScreen  (sunUV.x, sunUV.y, sunVisible, near)
//   uClip       (near, far, thunderStrength, nightVision)
//   uCtrl       (packIdx, prevPackIdx, profile, atlasRows)
//   uSplit      (splitX -1=off or 0..1, splitPack, hasOpaque, debugMode)
//   uTrans      (progress 0..1 [1=idle], mode 0..5, maxRadiusBlocks, rimWidth)
//   uTransRim   (rimR, rimG, rimB, rimGlow)
//   uFx         (chromaRipple, celOverride, tiltOverride, tonemapOverride)
//   uSunColorI  uFrame[0]  (sunColor.rgb, sunIntensity)
//   uSkyStar    uFrame[4]  (skyZenith.rgb, starIntensity)
//   uHorizonFog uFrame[5]  (skyHorizon.rgb, fogDensity)
//   uWaterClar  uFrame[9]  (waterShallow.rgb, waterClarity)
//   uPost       uFrame[14] (exposure, bloomThresh, bloomIntensity, godrayIntensity)
// Zeroed components fall back to sensible defaults so --bench zero buffers are well behaved.

#include <metal_stdlib>
using namespace metal;

constant float BS_PI = 3.14159265358979;
constant float BS_TWO_PI = 6.28318530717959;

struct BloodUniforms {
    float4 uScreen;
    float4 uCamera;
    float4 uWorld;
    float4 uSunDir;
    float4 uSunScreen;
    float4 uClip;
    float4 uCtrl;
    float4 uSplit;
    float4 uTrans;
    float4 uTransRim;
    float4 uFx;
    float4 uSunColorI;
    float4 uSkyStar;
    float4 uHorizonFog;
    float4 uWaterClarity;
    float4 uPost;
};
static_assert(sizeof(BloodUniforms) == 256, "BloodUniforms must stay 256 bytes for metal_bench");

struct BloodVSOut {
    float4 position [[position]];
    float2 uv [[user(locn0)]];
};

// Fullscreen triangle: positions (-1,-1), (3,-1), (-1,3), uv 0..1 matching metal_bench.
vertex BloodVSOut blood_fs_vs(uint vid [[vertex_id]]) {
    float2 p = float2(float((vid << 1) & 2u), float(vid & 2u));
    BloodVSOut o;
    o.position = float4(p * 2.0 - 1.0, 0.0, 1.0);
    o.uv = p;
    return o;
}

// ---------------------------------------------------------------------------
// Resolved frame context (CPU-evaluated uFrame/uStyle semantics with defaults)
// ---------------------------------------------------------------------------
struct BloodCtx {
    float2 res;
    float2 invRes;
    float aspect;
    float3 camPos;
    float time;
    float worldTime;
    float sunAngle;
    float rain;
    int   dim;
    float3 sunDir;
    float eyeWater;
    float2 sunUV;
    float sunVisible;
    float nearP;
    float farP;
    int   profile;
    int   packIdx;
    int   prevPack;
    int   splitPack;
    float splitX;
    bool  splitActive;
    bool  transActive;
    int   transMode;
    float transProgress;
    float maxRadius;
    float rimWidth;
    float3 transRim;
    float rimGlow;
    float chroma;
    float celBandsF;
    float tilt;
    int   tonemap;
    float3 sunColor;
    float sunI;
    float3 moonColor;
    float moonI;
    float3 ambientSky;
    float ambientBoost;
    float3 ambientGround;
    float shadowStrength;
    float3 skyZenith;
    float starI;
    float3 skyHorizon;
    float fogDensity;
    float fogStart;
    float3 fogColor;
    float3 cloudLit;
    float cloudCoverage;
    float3 cloudShadow;
    float cloudHeight;
    float3 waterShallow;
    float waterClarity;
    float3 waterDeep;
    float waterReflect;
    float3 torchColor;
    float emissiveBoost;
    float3 shadowTint;
    float aoStrength;
    float3 auroraA;
    float3 auroraB;
    float auroraI;
    float exposure;
    float bloomThresh;
    float bloomIntensity;
    float godrayI;
    float contrast;
    float saturation;
    float vibrance;
    float vignette;
    int   cloudStyle;
    float cloudSpeed;
    float cloudDensity;
    float cloudSoft;
    float waveSpeed;
    float waveAmp;
    float caustics;
    float fresnel;
    float sunSize;
    float sunHalo;
    float fogHeight;
    float rainPuddles;
    float day;
    float night;
    float sunset;
};

static inline float3 bs_pick3(float3 c, float3 def) {
    return dot(c, c) > 1e-12 ? c : def;
}

static inline BloodCtx blood_make_ctx(constant BloodUniforms &U) {
    BloodCtx C;
    float2 res = U.uScreen.xy;
    if (res.x < 0.5 || res.y < 0.5) res = float2(1280.0, 832.0);
    C.res = res;
    C.invRes = float2(1.0 / res.x, 1.0 / res.y);
    C.aspect = res.x / res.y;
    C.camPos = U.uCamera.xyz;
    C.time = U.uCamera.w;

    bool wZero = (U.uWorld.x == 0.0 && U.uWorld.y == 0.0 && U.uWorld.z == 0.0 && U.uWorld.w == 0.0);
    C.worldTime = wZero ? 0.25 : fract(U.uWorld.x < 0.0 ? U.uWorld.x + 1.0 : U.uWorld.x);
    C.sunAngle = wZero ? 1.5707963 : U.uWorld.y;
    C.rain = wZero ? 0.0 : saturate(U.uWorld.z);
    C.dim = wZero ? 0 : int(round(U.uWorld.w));

    float elev = wZero ? 1.0 : ((abs(U.uWorld.y) > 1e-6) ? sin(U.uWorld.y) : sin(C.worldTime * BS_TWO_PI));
    C.day = smoothstep(-0.15, 0.25, elev);
    if (C.dim != 0) C.day = (C.dim == -1) ? 0.0 : 0.15;
    C.night = 1.0 - C.day;
    float sunNearHorizon = exp(-pow((elev - 0.04) / 0.24, 2.0));
    C.sunset = saturate(sunNearHorizon * (1.0 - smoothstep(0.35, 0.85, elev))) * (C.dim == 0 ? 1.0 : 0.0);

    float3 sd = U.uSunDir.xyz;
    float sdl = length(sd);
    if (sdl < 1e-4) {
        sd = wZero ? normalize(float3(0.35, 0.55, 0.40)) : normalize(float3(0.2, max(elev, -0.35), 0.85));
    } else {
        sd = sd / sdl;
    }
    C.sunDir = sd;
    C.eyeWater = (U.uSunDir.w > 0.5) ? 1.0 : 0.0;

    bool ssZero = (U.uSunScreen.x == 0.0 && U.uSunScreen.y == 0.0 && U.uSunScreen.z == 0.0);
    C.sunUV = ssZero ? float2(0.68, 0.30) : U.uSunScreen.xy;
    C.sunVisible = ssZero ? 0.6 : U.uSunScreen.z;

    C.nearP = (U.uClip.x > 0.0) ? U.uClip.x : 0.05;
    float farP = (U.uClip.y > 0.0) ? U.uClip.y : 512.0;
    if (farP <= C.nearP * 1.01) farP = C.nearP + 512.0;
    C.farP = farP;
    float thunder = U.uClip.z;
    float nightVision = U.uClip.w;

    C.packIdx = int(round(U.uCtrl.x));
    C.prevPack = int(round(U.uCtrl.y));
    int prof = int(round(U.uCtrl.z));
    C.profile = clamp(prof, 1, 4);

    C.splitX = U.uSplit.x;
    C.splitPack = int(round(U.uSplit.y));
    C.splitActive = (C.splitX > 0.002 && C.splitX < 0.998);

    C.transProgress = saturate(U.uTrans.x);
    C.transMode = int(clamp(round(U.uTrans.y), 0.0, 5.0));
    C.transActive = (C.transProgress > 0.002 && C.transProgress < 0.998);
    C.maxRadius = U.uTrans.z;
    C.rimWidth = (U.uTrans.w > 0.0) ? U.uTrans.w : 1.0;
    C.transRim = bs_pick3(U.uTransRim.rgb, float3(1.0, 0.82, 0.48));
    C.rimGlow = (U.uTransRim.a > 0.0) ? U.uTransRim.a : 0.8;

    C.chroma = max(U.uFx.x, 0.0);
    C.celBandsF = (U.uFx.y > 0.5) ? U.uFx.y : 0.0;
    C.tilt = saturate(U.uFx.z);
    C.tonemap = (U.uFx.w > 0.5) ? int(clamp(round(U.uFx.w), 0.0, 5.0)) : 2;

    // Palette (uFrame subset with procedural fallback for omitted rows)
    float3 sunBase = bs_pick3(U.uSunColorI.rgb, float3(1.0, 0.94, 0.84));
    C.sunColor = mix(sunBase, sunBase * float3(1.0, 0.66, 0.40), C.sunset * 0.7);
    C.sunI = (U.uSunColorI.a > 0.0) ? U.uSunColorI.a : 1.35;
    C.moonColor = float3(0.46, 0.58, 0.86);
    C.moonI = 0.42;

    C.ambientSky = mix(float3(0.08, 0.11, 0.21), float3(0.55, 0.70, 0.90), C.day);
    C.ambientGround = mix(float3(0.05, 0.05, 0.07), float3(0.36, 0.33, 0.27), C.day);
    C.ambientBoost = 0.45;
    C.shadowStrength = 0.72;
    C.shadowTint = float3(0.23, 0.33, 0.50);
    C.torchColor = float3(1.0, 0.68, 0.32);
    C.emissiveBoost = 1.35;
    C.aoStrength = 0.55;

    float3 zenIn = bs_pick3(U.uSkyStar.rgb, float3(0.18, 0.48, 0.90));
    float3 zenNight = float3(0.015, 0.028, 0.075);
    C.skyZenith = mix(zenNight, zenIn, 0.12 + 0.88 * C.day);
    C.starI = (U.uSkyStar.a > 0.0) ? U.uSkyStar.a : 0.85;

    float3 horIn = bs_pick3(U.uHorizonFog.rgb, float3(0.66, 0.85, 1.0));
    float3 horNight = float3(0.06, 0.09, 0.18);
    C.skyHorizon = mix(horNight, horIn, 0.10 + 0.90 * C.day);
    C.skyHorizon = mix(C.skyHorizon, float3(1.0, 0.56, 0.32), C.sunset * 0.55);
    C.fogDensity = (U.uHorizonFog.a > 0.0) ? U.uHorizonFog.a : 0.42;
    C.fogStart = 0.18;
    C.fogColor = mix(C.skyHorizon * 0.92 + float3(0.04), float3(0.48, 0.55, 0.61), C.rain * 0.75);
    C.fogHeight = 0.35;

    float3 cloudLitDay = mix(float3(0.10, 0.12, 0.20), float3(1.0, 0.98, 0.94), C.day);
    C.cloudLit = mix(cloudLitDay, float3(1.0, 0.72, 0.48), C.sunset * 0.65);
    C.cloudShadow = mix(float3(0.045, 0.06, 0.11), float3(0.58, 0.68, 0.80), C.day);
    C.cloudCoverage = 0.52;
    C.cloudHeight = 192.0;
    C.cloudDensity = 0.78;
    C.cloudSoft = 0.35;
    C.cloudSpeed = 1.0;
    C.cloudStyle = (C.packIdx > 0) ? (1 + (C.packIdx % 4)) : 3;

    C.waterShallow = bs_pick3(U.uWaterClarity.rgb, float3(0.16, 0.71, 0.69));
    C.waterClarity = (U.uWaterClarity.a > 0.0) ? U.uWaterClarity.a : 0.68;
    C.waterDeep = C.waterShallow * float3(0.22, 0.40, 0.62) + float3(0.01, 0.02, 0.045);
    C.waterReflect = 0.62;
    C.waveSpeed = 1.0;
    C.waveAmp = 0.55;
    C.caustics = 0.65;
    C.fresnel = 0.78;

    C.sunSize = 1.05;
    C.sunHalo = 0.55;
    C.rainPuddles = 0.50;
    C.auroraA = float3(0.18, 0.95, 0.72);
    C.auroraB = float3(0.48, 0.38, 1.0);
    C.auroraI = 0.45 * C.night * (C.dim == 0 ? 1.0 : 0.0);

    C.exposure = (U.uPost.x > 0.0) ? U.uPost.x : 1.08;
    C.bloomThresh = (U.uPost.y > 0.0) ? U.uPost.y : 0.92;
    C.bloomIntensity = (U.uPost.z > 0.0) ? U.uPost.z : 0.34;
    C.godrayI = (U.uPost.w > 0.0) ? U.uPost.w : 0.45;
    C.contrast = 1.06;
    C.saturation = 1.12;
    C.vibrance = 0.18;
    C.vignette = 0.16;

    if (C.dim == -1) { // Nether palette
        C.skyZenith = float3(0.14, 0.035, 0.02);
        C.skyHorizon = float3(0.52, 0.15, 0.08);
        C.fogColor = float3(0.29, 0.09, 0.07);
        C.fogDensity = 0.85;
        C.cloudStyle = 0;
        C.auroraI = 0.0;
        C.starI = 0.0;
        C.sunColor = float3(1.0, 0.42, 0.22);
        C.sunI = 0.5 * C.day + 0.15;
    } else if (C.dim == 1) { // End palette
        C.skyZenith = float3(0.035, 0.022, 0.085);
        C.skyHorizon = float3(0.15, 0.09, 0.27);
        C.fogColor = float3(0.14, 0.085, 0.25);
        C.fogDensity = 0.65;
        C.cloudStyle = 0;
        C.starI = 0.5;
        C.auroraA = float3(0.62, 0.42, 1.0);
        C.auroraB = float3(0.90, 0.55, 1.0);
        C.auroraI = 0.30;
        C.sunI = 0.0;
    }
    C.sunI *= (thunder > 0.05) ? (1.0 - thunder * 0.45) : 1.0;
    C.ambientSky *= (1.0 + nightVision * 1.5);
    return C;
}

// ---------------------------------------------------------------------------
// Noise (PCG3D / PCG2D — procedural, zero texture fetches)
// ---------------------------------------------------------------------------
static inline uint2 pcg2d(uint2 v) {
    v = v * 1664525u + 1013904223u;
    v.x += v.y * 1664525u;
    v.y += v.x * 1664525u;
    v ^= v >> 16u;
    v.x += v.y * 1664525u;
    v.y += v.x * 1664525u;
    v ^= v >> 16u;
    return v;
}

static inline float hash21(float2 p) {
    uint2 q = uint2(int2(floor(p)) + int2(8192, 4096));
    return float(pcg2d(q).x & 0x00FFFFFFu) * (1.0 / 16777216.0);
}

static inline float vnoise2(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float a = hash21(i);
    float b = hash21(i + float2(1.0, 0.0));
    float c = hash21(i + float2(0.0, 1.0));
    float d = hash21(i + float2(1.0, 1.0));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

static inline float fbm2(float2 p, int octaves) {
    float amp = 0.5;
    float sum = 0.0;
    float norm = 0.0;
    for (int i = 0; i < 5; ++i) {
        if (i >= octaves) break;
        sum += amp * vnoise2(p);
        norm += amp;
        p = p * 2.03 + float2(17.1, 9.2);
        amp *= 0.5;
    }
    return sum / max(norm, 1e-4);
}

static inline float ign(float2 pix) {
    return fract(52.9829189 * fract(dot(pix, float2(0.06711056, 0.00583715))));
}

// ---------------------------------------------------------------------------
// Depth & sky / clouds / aurora / stars
// ---------------------------------------------------------------------------
static inline float linearize_depth(float d, thread const BloodCtx &C) {
    if (d <= 1e-5) return C.farP; // zeroed / sky sentinel
    float z = saturate(d);
    return (C.nearP * C.farP) / max(C.farP - z * (C.farP - C.nearP), 1e-4);
}

static inline float3 blood_sky_base(float3 rd, thread const BloodCtx &C) {
    float y = max(rd.y, 0.0);
    float horizonMix = pow(1.0 - y, 4.5);
    float3 col = mix(C.skyZenith, C.skyHorizon, horizonMix);

    // grounded lower hemisphere haze
    if (rd.y < 0.0) {
        col = mix(C.skyHorizon, C.fogColor, saturate(-rd.y * 4.0));
    }

    // sun & halo
    float sd = dot(rd, C.sunDir);
    float sunUp = smoothstep(-0.10, 0.06, C.sunDir.y);
    float diskExp = 1400.0 / max(C.sunSize, 0.25);
    float disk = pow(saturate(sd), diskExp) * 12.0 * sunUp * C.day;
    float halo = (pow(saturate(sd), 64.0) * 0.9 + pow(saturate(sd), 8.0) * 0.22) * C.sunHalo * sunUp;
    col += C.sunColor * C.sunI * (disk + halo * C.day);

    // moon
    float md = dot(rd, -C.sunDir);
    float moonUp = smoothstep(-0.05, 0.08, -C.sunDir.y);
    float moonDisk = pow(saturate(md), 2400.0) * 4.0 * moonUp * C.night;
    float moonHalo = pow(saturate(md), 90.0) * 0.35 * moonUp * C.night;
    col += C.moonColor * C.moonI * (moonDisk + moonHalo);

    // stars (night only, thresholded PCG cells)
    if (C.night > 0.02 && C.starI > 0.001 && rd.y > 0.0) {
        float2 suv = float2(atan2(rd.x, rd.z), asin(clamp(rd.y, -1.0, 1.0))) * float2(46.0, 70.0);
        float2 cell = floor(suv);
        float h = hash21(cell);
        float2 f = fract(suv) - 0.5;
        float2 jitter = float2(hash21(cell + 11.3), hash21(cell + 27.9)) - 0.5;
        float d2 = dot(f - jitter * 0.6, f - jitter * 0.6);
        float star = smoothstep(0.045, 0.0, d2) * step(0.985, h);
        float twinkle = 0.7 + 0.3 * sin(C.time * (2.0 + h * 6.0) + h * 60.0);
        col += float3(0.85, 0.92, 1.0) * star * twinkle * C.starI * C.night * 2.2;
    }

    // aurora curtains (night, overworld)
    if (C.auroraI > 0.002 && rd.y > 0.02) {
        float az = atan2(rd.x, rd.z);
        float elev = rd.y;
        float band = 0.0;
        for (int i = 0; i < 3; ++i) {
            float fi = float(i);
            float wob = vnoise2(float2(az * 1.6 + fi * 7.0, C.time * 0.05 + fi * 3.1));
            float wave = sin(az * (3.0 + fi * 2.0) + C.time * (0.22 + 0.09 * fi) + wob * 3.0);
            float center = 0.26 + 0.085 * fi + 0.07 * wave;
            float curtain = exp(-abs(elev - center) * (10.0 + fi * 5.0));
            float ripple = 0.55 + 0.45 * sin(az * 26.0 + wave * 3.0 + C.time * 0.8 + fi);
            band += curtain * ripple;
        }
        band = saturate(band) * smoothstep(0.0, 0.12, elev) * (1.0 - smoothstep(0.52, 0.84, elev));
        float3 ac = mix(C.auroraA, C.auroraB, saturate(0.5 + 0.5 * sin(az * 2.0 + C.time * 0.18)));
        col += ac * band * C.auroraI;
    }

    // horizon haze
    col = mix(col, C.fogColor, pow(1.0 - y, 7.0) * saturate(C.fogDensity * 0.7));
    return col;
}

static inline float blood_cloud_density(float3 p, thread const BloodCtx &C) {
    float2 q = p.xz * 0.0035 + float2(C.time * 0.012 * C.cloudSpeed, C.time * 0.004 * C.cloudSpeed);
    float n = 0.0;
    int style = C.cloudStyle;
    if (style == 1) { // blocky cells
        float2 cell = floor(q * 6.0) / 6.0;
        float2 warp = float2(vnoise2(cell * 1.7 + 3.1), vnoise2(cell * 1.7 + 9.7)) * 0.22;
        n = fbm2(cell + warp + q * 0.35, 2);
    } else if (style == 2) { // wispy
        float2 w = float2(vnoise2(q * 0.7), vnoise2(q * 0.7 + 5.2)) * 1.5;
        n = pow(saturate(fbm2(q + w, 3)), 1.25);
    } else if (style == 4) { // layered
        n = fbm2(q, 3) * 0.65 + fbm2(q * 2.7 + 4.0, 2) * 0.35;
    } else { // cumulus (3)
        float2 w = float2(vnoise2(q * 0.5 + 1.3), vnoise2(q * 0.5 + 7.7)) * 0.65;
        n = sqrt(saturate(fbm2(q + w, 3)));
    }
    float cov = mix(1.0, C.cloudCoverage, 0.85);
    float d = saturate((n - (1.0 - cov)) / max(C.cloudSoft, 0.05));
    return d * C.cloudDensity;
}

static inline float4 blood_clouds(float3 rd, thread const BloodCtx &C) {
    if (C.cloudStyle == 0 || rd.y < 0.015 || C.cloudDensity <= 0.001) return float4(0.0);
    float h = C.cloudHeight;
    float t0 = max((h - C.camPos.y) / rd.y, 0.0);
    float thickness = 48.0;
    float t1 = (h + thickness - C.camPos.y) / rd.y;
    if (t1 <= t0) return float4(0.0);
    int steps = (C.profile <= 1) ? 4 : ((C.profile == 2) ? 5 : ((C.profile == 3) ? 6 : 8));
    float dt = (t1 - t0) / float(steps);
    float trans = 1.0;
    float3 lit = 0.0;
    float sunFacing = saturate(dot(rd, C.sunDir));
    float3 sunTint = C.sunColor * C.sunI * max(C.day, 0.12);
    for (int i = 0; i < 8; ++i) {
        if (i >= steps) break;
        float t = t0 + dt * (float(i) + 0.45);
        float3 p = C.camPos + rd * t;
        float dens = blood_cloud_density(p, C);
        if (dens > 0.001) {
            float ds = blood_cloud_density(p + C.sunDir * 18.0, C);
            float shadow = exp(-ds * 2.2);
            float3 cc = mix(C.cloudShadow, C.cloudLit, saturate(shadow * 0.72 + sunFacing * 0.32));
            cc += sunTint * pow(sunFacing, 10.0) * 0.35 * shadow;
            float a = 1.0 - exp(-dens * dt * 0.0032);
            lit += trans * a * cc;
            trans *= (1.0 - a);
            if (trans < 0.02) break;
        }
    }
    // horizon fog fade for clouds
    float fade = smoothstep(0.015, 0.12, rd.y);
    float alpha = (1.0 - trans) * fade;
    return float4(mix(lit * fade, C.fogColor * (1.0 - trans), (1.0 - fade) * 0.8), alpha);
}

// ---------------------------------------------------------------------------
// Screen-space contact shadows (SSCS), SSAO, water, fog
// ---------------------------------------------------------------------------
static inline float blood_sscs(float2 uv, float lin, thread const BloodCtx &C, texture2d<float> tDepth, int steps) {
    if (C.sunVisible < 0.05) return 1.0;
    constexpr sampler sdepth(coord::normalized, address::clamp_to_edge, filter::nearest);
    float2 toSun = C.sunUV - uv;
    float lenL = length(toSun);
    if (lenL < 0.02) return 1.0;
    float2 dir = toSun / lenL;
    float maxDist = clamp(lenL * 0.35, 0.02, 0.25);
    float stride = maxDist / float(steps);
    float occ = 0.0;
    for (int i = 0; i < 16; ++i) {
        if (i >= steps) break;
        float fi = float(i) + 1.0;
        float2 s = clamp(uv + dir * stride * fi, float2(0.002), float2(0.998));
        float ds = linearize_depth(tDepth.sample(sdepth, s).r, C);
        float diff = lin - ds;
        float w = saturate(diff * 0.35) * (1.0 - saturate(fi / float(steps + 1)));
        occ = max(occ, w * step(0.04, diff));
    }
    return 1.0 - saturate(occ) * C.shadowStrength * 0.75;
}

static inline float blood_ssao(float2 uv, float lin, int2 pix, thread const BloodCtx &C, texture2d<float> tDepth, int taps) {
    if (C.aoStrength < 0.001) return 1.0;
    constexpr sampler sdepth(coord::normalized, address::clamp_to_edge, filter::nearest);
    float rot = ign(float2(pix)) * BS_TWO_PI;
    float acc = 0.0;
    for (int i = 0; i < 12; ++i) {
        if (i >= taps) break;
        float fi = float(i);
        float ang = fi * 2.39996323 + rot;
        float r = 3.0 * (0.45 + 0.55 * fract(fi * 0.618033 + 0.17));
        float2 off = float2(cos(ang), sin(ang)) * r * C.invRes;
        float2 s = clamp(uv + off, float2(0.002), float2(0.998));
        float ds = linearize_depth(tDepth.sample(sdepth, s).r, C);
        float diff = lin - ds;
        float w = smoothstep(0.02, 0.22, diff) * (1.0 - smoothstep(0.45, 2.2, diff));
        acc += w;
    }
    acc /= float(taps);
    return clamp(1.0 - acc * C.aoStrength * 1.45, 0.28, 1.0);
}

static inline float blood_caustics(float2 p, float t) {
    // clean-room 3x3 cellular shimmer (PCG cells)
    float2 ip = floor(p);
    float2 fp = fract(p);
    float best = 8.0;
    for (int y = -1; y <= 1; ++y) {
        for (int x = -1; x <= 1; ++x) {
            float2 o = float2(float(x), float(y));
            float2 h = float2(hash21(ip + o), hash21(ip + o + 17.0));
            float2 pt = o + 0.5 + 0.42 * sin(t * 0.7 + h * BS_TWO_PI);
            float d = dot(pt - fp, pt - fp);
            best = min(best, d);
        }
    }
    float v = exp(-best * 6.0);
    return v * v;
}

static inline float3 blood_sky_reflect(float3 refl, thread const BloodCtx &C) {
    float3 s = blood_sky_base(refl, C);
    return s;
}

static inline float3 blood_water_apply(float3 base, float2 uv, float3 rd, float lin, thread const BloodCtx &C,
                                       texture2d<float> tDepth, texture2d<half> tColor, sampler samp) {
    if (C.waterReflect < 0.001 && C.eyeWater < 0.5) return base;
    constexpr sampler sdepth(coord::normalized, address::clamp_to_edge, filter::nearest);
    float2 px = C.invRes * 2.0;
    float dR = linearize_depth(tDepth.sample(sdepth, clamp(uv + float2(px.x, 0.0), float2(0.002), float2(0.998))).r, C);
    float dU = linearize_depth(tDepth.sample(sdepth, clamp(uv + float2(0.0, px.y), float2(0.002), float2(0.998))).r, C);
    float flatness = 1.0 - saturate((abs(dR - lin) + abs(dU - lin)) / max(lin * 0.05, 0.05));
    float blue = saturate((base.b - base.r) * 2.6 + 0.12);

    float2 wp = float2(uv.x * C.aspect, uv.y) * (lin * 0.055) + C.camPos.xz * 0.01;
    float t = C.time * C.waveSpeed;
    float2 w1 = float2(vnoise2(wp * 3.0 + float2(t * 0.35, 0.0)), vnoise2(wp * 3.0 + float2(4.7, t * 0.31))) - 0.5;
    float2 w2 = float2(vnoise2(wp * 13.0 + float2(t * 1.6, 2.0)), vnoise2(wp * 13.0 + float2(7.3, -t * 1.4))) - 0.5;
    float2 n2 = (w1 * 0.6 + w2 * 0.28 * (0.4 + C.rain)) * C.waveAmp;
    float3 n = normalize(float3(n2.x, 1.0, n2.y));
    float3 refl = reflect(rd, n);
    refl.y = abs(refl.y) + 0.02;
    refl = normalize(refl);
    float3 reflCol = blood_sky_reflect(refl, C);
    float3 hs = reflect(rd, normalize(float3(0.001, 1.0, 0.0)));
    reflCol += blood_sky_reflect(normalize(float3(hs.x, abs(hs.y) + 0.02, hs.z)), C) * 0.25;

    float cosT = saturate(dot(-rd, n));
    float F = saturate(0.03 + C.fresnel * pow(1.0 - cosT, 4.0));

    float ca = blood_caustics(wp * 9.0 + n2 * 1.5, t * 1.1);
    float3 waterCol = mix(C.waterDeep, base * 0.82 + C.waterShallow * 0.18, C.waterClarity);
    waterCol += C.waterShallow * ca * C.caustics * 0.55 * max(C.day, 0.12);

    float mask = saturate(flatness * (blue * 0.85 + C.rainPuddles * 0.55) * C.waterReflect);
    float3 outCol = mix(base, waterCol, mask * 0.55);
    outCol = mix(outCol, reflCol, F * mask * 0.75);
    if (C.eyeWater > 0.5) {
        float depthFade = saturate(lin / max(C.farP * 0.25, 1.0));
        outCol = mix(outCol, C.waterDeep + base * 0.15, 0.55);
        outCol += C.waterShallow * ca * C.caustics * 0.35;
        outCol = mix(outCol, outCol * C.waterShallow * 1.4, depthFade * 0.3);
    }
    return outCol;
}

static inline float3 blood_fog_apply(float3 col, float dist, float3 rd, thread const BloodCtx &C) {
    float startD = C.fogStart * C.farP;
    float d = max(dist - startD, 0.0);
    float heightAtt = exp(-max(C.camPos.y, 0.0) * C.fogHeight * 0.045);
    float k = 1.0 - exp(-d * 0.0016 * C.fogDensity * (0.6 + 0.4 * heightAtt));
    float3 fc = C.fogColor;
    // sun in-scatter tint
    fc += C.sunColor * C.sunI * pow(saturate(dot(rd, C.sunDir)), 6.0) * 0.25 * C.day;
    return mix(col, fc, saturate(k));
}

// ---------------------------------------------------------------------------
// Tonemap / LUT / post / pack grading
// ---------------------------------------------------------------------------
static inline float3 blood_tonemap(float3 c, int mode) {
    c = max(c, 0.0);
    if (mode == 0) return saturate(c);
    if (mode == 1) return c / (1.0 + c);
    if (mode == 3) { // agx-style curve
        float3 a = c * (c + 0.0245786) - 0.000090537;
        float3 b = c * (0.983729 * c + 0.4329510) + 0.238081;
        return saturate(a / max(b, float3(1e-4)));
    }
    if (mode == 4) { // Hejl-Burgess-Dawson filmic
        float3 x = max(c - 0.004, 0.0);
        return saturate((x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06));
    }
    if (mode == 5) { // Uncharted 2
        const float A = 0.15, B = 0.50, Cc = 0.10, D = 0.20, E = 0.02, F = 0.30;
        float3 x = c;
        float3 v = ((x * (A * x + Cc) + D * E) / (x * (B * x + D) + F)) - E / F;
        float w = 11.2;
        float wv = ((w * (A * w + Cc) + D * E) / (w * (B * w + D) + F)) - E / F;
        return saturate(v / wv);
    }
    // mode 2: ACES fit (contract default)
    float3 x = c * 0.6;
    return saturate((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14));
}

static inline float3 blood_lut_grade(float3 c, texture2d<half> tLut, sampler samp) {
    float lum = saturate(dot(c, float3(0.2126, 0.7152, 0.0722)));
    half3 lc = tLut.sample(samp, float2(lum, 0.5)).rgb;
    float3 l = float3(lc);
    if (max(max(l.r, l.g), l.b) > 0.0015) {
        // luminance-keyed grade curve; preserves chroma proportion
        float3 scaled = l * (c / max(lum, 0.08)) * 0.5;
        return mix(c, scaled, 0.45);
    }
    return c;
}

static inline float3 blood_post_grade(float3 c, float2 uv, thread const BloodCtx &C, texture2d<half> tLut, sampler samp) {
    c *= C.exposure;
    c = blood_tonemap(c, C.tonemap);
    float lum = dot(c, float3(0.2126, 0.7152, 0.0722));
    c = mix(float3(lum), c, C.saturation);
    float mx = max(max(c.r, c.g), c.b);
    float mn = min(min(c.r, c.g), c.b);
    float sat = mx - mn;
    c = mix(float3(dot(c, float3(0.2126, 0.7152, 0.0722))), c, 1.0 + C.vibrance * (1.0 - sat) * 0.55);
    c = (c - 0.5) * C.contrast + 0.5;
    c = blood_lut_grade(c, tLut, samp);
    if (C.celBandsF > 0.5) {
        float bands = clamp(C.celBandsF, 2.0, 12.0);
        float3 q = floor(saturate(c) * bands + 0.5) / bands;
        c = mix(c, q, 0.72);
    }
    float2 vc = uv - 0.5;
    float vig = 1.0 - C.vignette * dot(vc, vc) * 1.9;
    c *= saturate(vig);
    return saturate(c);
}

static inline float3 blood_pack_grade(float3 c, float2 uv, int packId, thread const BloodCtx &C) {
    float id = float(packId);
    float h1 = fract(sin(id * 12.9898 + 4.1) * 43758.5453);
    float h2 = fract(sin(id * 78.233 + 1.7) * 24634.6345);
    float h3 = fract(sin(id * 39.425 + 9.3) * 17321.1234);
    // palette white-balance + split-tone variation per pack slot
    float3 tint = float3(0.93 + 0.16 * h1, 0.94 + 0.12 * h2, 0.90 + 0.20 * h3);
    c *= tint;
    float l = dot(c, float3(0.2126, 0.7152, 0.0722));
    float sat = 0.92 + 0.22 * h2;
    c = mix(float3(l), c, sat);
    float cont = 0.95 + 0.12 * h3;
    c = (c - 0.5) * cont + 0.5;
    // alternate tonemap variant
    int tm = (packId > 0) ? ((packId + 1) % 6) : C.tonemap;
    if (tm != C.tonemap) c = blood_tonemap(c * C.exposure, tm);
    // split tone shadows warm / highlights cool
    c += float3((h1 - 0.5) * 0.05, 0.0, (h2 - 0.5) * 0.06) * (1.0 - l);
    return saturate(c);
}

// ---------------------------------------------------------------------------
// 6 transitions + split-screen + rim glow
// ---------------------------------------------------------------------------
struct BloodTransResult {
    float mask; // 0 = previous pack A, 1 = active pack B
    float rim;
    float2 warp;
};

static inline BloodTransResult blood_transition_eval(float2 uv, thread const BloodCtx &C) {
    BloodTransResult r;
    r.mask = 1.0;
    r.rim = 0.0;
    r.warp = float2(0.0);
    if (!C.transActive) return r;
    float p = C.transProgress;
    float2 c = uv - 0.5;
    float aspect = C.aspect;
    float w = max(C.rimWidth * 0.035, 0.006);
    int mode = C.transMode;
    if (mode == 0) { // PCG noise dissolve with soft burn rim
        float2 np = uv * float2(aspect, 1.0) * 16.0 + 3.7;
        float n = fbm2(np, 3);
        float thresh = p * 1.28 - 0.14;
        r.mask = 1.0 - smoothstep(thresh - w, thresh + w, n);
        r.rim = exp(-abs(n - thresh) / max(w * 0.9, 0.012));
    } else if (mode == 1) { // radial circular wipe (maxRadiusBlocks scales reach)
        float rad = length(c * float2(aspect, 1.0));
        float maxR = length(float2(aspect, 1.0)) * 0.52;
        float scale = (C.maxRadius > 0.5) ? clamp(C.maxRadius / 128.0, 0.15, 2.0) : 1.0;
        float rr = p * maxR * 1.15 * scale;
        r.mask = 1.0 - smoothstep(rr - w, rr + w, rad);
        r.rim = exp(-abs(rad - rr) / max(w * 0.9, 0.012));
    } else if (mode == 2) { // water ripple chromatic wipe
        float rad = length(c * float2(aspect, 1.0));
        float wave = sin(rad * 42.0 - p * 24.0) * 0.035 * sin(p * BS_PI);
        float rr = p * 0.92;
        float edge = rad + wave;
        r.mask = 1.0 - smoothstep(rr - w, rr + w, edge);
        r.rim = exp(-abs(edge - rr) / max(w * 0.9, 0.012));
        r.warp = normalize(c + 1e-5) * wave * 0.12;
    } else if (mode == 3) { // vertical blinds per column
        float cols = 10.0;
        float col = floor(uv.x * cols);
        float h = hash21(float2(col, 3.0));
        float localP = saturate(p * 1.35 - h * 0.35);
        float edge = uv.y;
        r.mask = smoothstep(localP - w, localP + w, edge);
        r.rim = exp(-abs(edge - localP) / max(w * 0.9, 0.012)) * step(0.01, localP);
    } else if (mode == 4) { // cellular voronoi burn
        float2 q = (c * float2(aspect, 1.0) + 0.5) * 5.0;
        float2 ip = floor(q);
        float2 fp = fract(q);
        float best = 8.0;
        for (int y = -1; y <= 1; ++y) {
            for (int x = -1; x <= 1; ++x) {
                float2 o = float2(float(x), float(y));
                float2 h = float2(hash21(ip + o + 1.7), hash21(ip + o + 5.3));
                float2 pt = o + 0.15 + 0.7 * h;
                best = min(best, length(pt - fp));
            }
        }
        float n = best / 1.2;
        float thresh = p * 1.15 - 0.05;
        r.mask = 1.0 - smoothstep(thresh - w, thresh + w, n);
        r.rim = exp(-abs(n - thresh) / max(w * 0.9, 0.012));
    } else { // mode 5: diagonal sweep + chroma dispersion
        float diag = (uv.x + (1.0 - uv.y) * 0.55) / 1.55;
        float pos = p * 1.25 - 0.125;
        r.mask = 1.0 - smoothstep(pos - w, pos + w, diag);
        r.rim = exp(-abs(diag - pos) / max(w * 0.9, 0.012));
        float chromaAmt = (0.006 + C.chroma * 0.012) * sin(p * BS_PI);
        r.warp = float2(chromaAmt * (1.0 - 2.0 * uv.x), chromaAmt * 0.5);
    }
    r.mask = saturate(r.mask);
    r.rim = saturate(r.rim) * C.rimGlow;
    return r;
}

static inline float3 blood_apply_trans_split(float3 col, float2 uv, thread const BloodCtx &C) {
    if (C.splitActive) {
        if (uv.x > C.splitX) {
            col = blood_pack_grade(col, uv, C.splitPack, C);
        }
        float px = abs(uv.x - C.splitX) * C.res.x;
        float line = exp(-px * 0.65);
        col += C.transRim * line * 0.55 * C.rimGlow;
    }
    if (C.transActive) {
        BloodTransResult t = blood_transition_eval(uv, C);
        float3 prevCol = blood_pack_grade(col, uv + t.warp, C.prevPack, C);
        col = mix(prevCol, col, t.mask);
        col += C.transRim * t.rim * 0.85;
    }
    return saturate(col);
}

// ---------------------------------------------------------------------------
// Vertex / composite / bloom / final / flash fragment entry points
// ---------------------------------------------------------------------------
fragment float4 blood_composite_fs(
    BloodVSOut in [[stage_in]],
    constant BloodUniforms &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    constexpr sampler sdepth(coord::normalized, address::clamp_to_edge, filter::nearest);
    BloodCtx C = blood_make_ctx(U);
    float2 uv = in.uv;
    int2 pix = int2(in.position.xy);

    half4 scH = tColor.sample(samp, uv);
    float3 scene = float3(scH.rgb);
    float rawD = tDepth.sample(sdepth, clamp(uv, float2(0.001), float2(0.999))).r;
    float lin = linearize_depth(rawD, C);
    bool isSky = (rawD <= 1e-4) || (lin >= C.farP * 0.975);

    float2 ndc = uv * 2.0 - 1.0;
    float3 rd = normalize(float3(ndc.x * C.aspect * 0.65, -ndc.y * 0.65, 1.0));

    float3 col;
    if (isSky) {
        col = blood_sky_base(rd, C);
        float4 clouds = blood_clouds(rd, C);
        col = mix(col, clouds.rgb, clouds.a);
        // radial godray shafts through cloud breaks
        if (C.sunVisible > 0.02) {
            int steps = (C.profile <= 1) ? 6 : ((C.profile == 2) ? 8 : ((C.profile == 3) ? 12 : 16));
            float2 sdir = (C.sunUV - uv) / float(max(steps, 1)) * 0.8;
            float2 p = uv;
            float acc = 0.0;
            float wgt = 1.0;
            for (int i = 0; i < 16; ++i) {
                if (i >= steps) break;
                p = clamp(p + sdir, float2(0.002), float2(0.998));
                float d = tDepth.sample(sdepth, p).r;
                float skySample = (d <= 1e-4 || d >= 0.985) ? 1.0 : 0.0;
                acc += skySample * wgt;
                wgt *= 0.86;
            }
            acc /= float(steps);
            float radial = exp(-length(uv - C.sunUV) * 2.3);
            col += C.sunColor * C.sunI * C.godrayI * acc * radial * 0.55 * max(C.day, 0.15);
        }
        col = mix(col, C.fogColor, pow(1.0 - max(rd.y, 0.0), 9.0) * C.fogDensity * 0.35);
    } else {
        col = scene;
        // ambient tint & sun/exposure base
        col *= mix(float3(1.0), float3(1.05, 1.02, 0.98), C.day * 0.6);
        col *= (1.0 + C.ambientBoost * 0.08);

        // SSCS
        int sscsSteps = (C.profile <= 1) ? 4 : ((C.profile == 2) ? 8 : ((C.profile == 3) ? 12 : 16));
        float shadow = blood_sscs(uv, lin, C, tDepth, sscsSteps);
        col *= mix(C.shadowTint * 0.65 + 0.35, float3(1.0), shadow);

        // SSAO
        int aoTaps = (C.profile <= 1) ? 4 : ((C.profile == 2) ? 6 : ((C.profile == 3) ? 8 : 12));
        col *= blood_ssao(uv, lin, pix, C, tDepth, aoTaps);

        // water sheen / reflections / caustics
        col = blood_water_apply(col, uv, rd, lin, C, tDepth, tColor, samp);

        // godrays scattered through geometry openings
        if (C.sunVisible > 0.02) {
            int steps = (C.profile <= 1) ? 6 : ((C.profile == 2) ? 8 : ((C.profile == 3) ? 12 : 16));
            float2 sdir = (C.sunUV - uv) / float(max(steps, 1)) * 0.85;
            float2 p = uv;
            float acc = 0.0;
            float wgt = 1.0;
            for (int i = 0; i < 16; ++i) {
                if (i >= steps) break;
                p = clamp(p + sdir, float2(0.002), float2(0.998));
                float d = tDepth.sample(sdepth, p).r;
                float skySample = (d <= 1e-4 || d >= 0.985) ? 1.0 : 0.0;
                acc += skySample * wgt;
                wgt *= 0.86;
            }
            acc /= float(steps);
            float radial = exp(-length(uv - C.sunUV) * 2.0);
            col += C.sunColor * C.sunI * C.godrayI * acc * radial * 0.4 * max(C.day, 0.15);
        }

        // exponential height fog
        col = blood_fog_apply(col, lin, rd, C);
    }

    col = blood_post_grade(col, uv, C, tLut, samp);
    col = blood_apply_trans_split(col, uv, C);
    return float4(col, 1.0);
}

// 13-tap Kawase-style bloom downsample with soft-knee prefilter.
fragment float4 blood_bloom_down_fs(
    BloodVSOut in [[stage_in]],
    constant BloodUniforms &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    BloodCtx C = blood_make_ctx(U);
    float2 uv = in.uv;
    float2 t = C.invRes;
    half4 c = tColor.sample(samp, uv) * 0.25h;
    c += tColor.sample(samp, uv + float2( t.x,  t.y) * 1.5) * 0.125h;
    c += tColor.sample(samp, uv + float2(-t.x,  t.y) * 1.5) * 0.125h;
    c += tColor.sample(samp, uv + float2( t.x, -t.y) * 1.5) * 0.125h;
    c += tColor.sample(samp, uv + float2(-t.x, -t.y) * 1.5) * 0.125h;
    c += tColor.sample(samp, uv + float2( t.x * 3.0, 0.0)) * 0.0833333h;
    c += tColor.sample(samp, uv + float2(-t.x * 3.0, 0.0)) * 0.0833333h;
    c += tColor.sample(samp, uv + float2(0.0,  t.y * 3.0)) * 0.0833333h;
    c += tColor.sample(samp, uv + float2(0.0, -t.y * 3.0)) * 0.0833333h;
    float3 col = float3(c.rgb);
    float br = max(col.r, max(col.g, col.b));
    float thresh = C.bloomThresh;
    float knee = 0.6;
    float soft = clamp(br - thresh + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-4);
    float contrib = max(soft, br - thresh) / max(br, 1e-4);
    return float4(col * contrib, 1.0);
}

// 9-tap tent upsample, additive combine.
fragment float4 blood_bloom_up_fs(
    BloodVSOut in [[stage_in]],
    constant BloodUniforms &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    BloodCtx C = blood_make_ctx(U);
    float2 uv = in.uv;
    float2 t = C.invRes * 1.5;
    half3 center = tColor.sample(samp, uv).rgb;
    half3 sum = center * 4.0h;
    sum += (tColor.sample(samp, uv + float2( t.x, 0.0)).rgb + tColor.sample(samp, uv + float2(-t.x, 0.0)).rgb
          + tColor.sample(samp, uv + float2(0.0,  t.y)).rgb + tColor.sample(samp, uv + float2(0.0, -t.y)).rgb) * 2.0h;
    sum += (tColor.sample(samp, uv + float2( t.x,  t.y)).rgb + tColor.sample(samp, uv + float2(-t.x,  t.y)).rgb
          + tColor.sample(samp, uv + float2( t.x, -t.y)).rgb + tColor.sample(samp, uv + float2(-t.x, -t.y)).rgb);
    half3 blur = sum * 0.0625h;
    float inten = C.bloomIntensity;
    half3 outc = center + blur * half(inten);
    return float4(float3(outc), 1.0);
}

// Final pass: bloom combine, CAS/FXAA, tilt-shift DOF, chroma, cel, LUT, transitions, split.
fragment float4 blood_final_fs(
    BloodVSOut in [[stage_in]],
    constant BloodUniforms &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    BloodCtx C = blood_make_ctx(U);
    float2 uv = in.uv;
    float2 px = C.invRes;

    // chromatic aberration / transition warp (coherent skip when off)
    float2 radial = uv - 0.5;
    float chromaAmt = C.chroma * 0.02;
    BloodTransResult tRes = blood_transition_eval(uv, C);
    chromaAmt += length(tRes.warp) * 0.6;
    float2 sampleUV = uv + tRes.warp * 0.25;

    float3 col;
    if (chromaAmt > 0.0005) {
        float2 off = radial * chromaAmt;
        col.r = float(tColor.sample(samp, clamp(sampleUV + off, 0.001, 0.999)).r);
        col.g = float(tColor.sample(samp, clamp(sampleUV, 0.001, 0.999)).g);
        col.b = float(tColor.sample(samp, clamp(sampleUV - off, 0.001, 0.999)).b);
    } else {
        col = float3(tColor.sample(samp, sampleUV).rgb);
    }

    // tilt-shift miniature DOF (off unless tilt > 0.05)
    if (C.tilt > 0.05) {
        float band = smoothstep(0.16, 0.42, abs(uv.y - 0.5));
        float radius = C.tilt * band * 0.010;
        if (radius > 0.0004) {
            float3 acc = col;
            for (int i = 0; i < 6; ++i) {
                float a = float(i) * 1.0471976 + 0.4;
                float2 o = float2(cos(a), sin(a)) * radius;
                acc += float3(tColor.sample(samp, clamp(uv + o, 0.002, 0.998)).rgb);
            }
            col = mix(col, acc / 7.0, saturate(band * C.tilt));
        }
    }

    // bloom combine synthesized from scene taps (engine uBloom equivalent)
    float3 bloom = 0.0;
    float bThresh = C.bloomThresh;
    float2 br = px * 5.0;
    float3 b0 = float3(tColor.sample(samp, clamp(uv + float2( br.x,  br.y * 0.4), 0.002, 0.998)).rgb);
    float3 b1 = float3(tColor.sample(samp, clamp(uv + float2(-br.x,  br.y * 0.4), 0.002, 0.998)).rgb);
    float3 b2 = float3(tColor.sample(samp, clamp(uv + float2( br.x * 0.4, -br.y), 0.002, 0.998)).rgb);
    float3 b3 = float3(tColor.sample(samp, clamp(uv + float2(-br.x * 0.4, -br.y), 0.002, 0.998)).rgb);
    float3 b4 = float3(tColor.sample(samp, clamp(uv + float2( br.x * 2.0, 0.0), 0.002, 0.998)).rgb);
    float3 b5 = float3(tColor.sample(samp, clamp(uv + float2(-br.x * 2.0, 0.0), 0.002, 0.998)).rgb);
    float3 b6 = float3(tColor.sample(samp, clamp(uv + float2(0.0,  br.y * 2.0), 0.002, 0.998)).rgb);
    float3 b7 = float3(tColor.sample(samp, clamp(uv + float2(0.0, -br.y * 2.0), 0.002, 0.998)).rgb);
    bloom = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + b7) * 0.125;
    float brLum = max(bloom.r, max(bloom.g, bloom.b));
    float knee = 0.55;
    float soft = clamp(brLum - bThresh + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-4);
    float bloomW = max(soft, brLum - bThresh) / max(brLum, 1e-4);
    col += bloom * bloomW * C.bloomIntensity * 0.75;

    // profile >= 2: contrast-adaptive sharpening; >= 3: FXAA luma blend
    if (C.profile >= 2) {
        float3 n = float3(tColor.sample(samp, clamp(uv + float2(0.0, -px.y), 0.002, 0.998)).rgb);
        float3 s = float3(tColor.sample(samp, clamp(uv + float2(0.0,  px.y), 0.002, 0.998)).rgb);
        float3 w = float3(tColor.sample(samp, clamp(uv + float2(-px.x, 0.0), 0.002, 0.998)).rgb);
        float3 e = float3(tColor.sample(samp, clamp(uv + float2( px.x, 0.0), 0.002, 0.998)).rgb);
        float3 sharp = col * 4.0 - (n + s + w + e);
        float amt = (C.profile == 2) ? 0.08 : 0.14;
        col = saturate(col + sharp * amt * (1.0 - saturate(abs(dot(sharp, float3(0.333))) * 4.0)));
    }
    if (C.profile >= 3) {
        float lM = dot(col, float3(0.299, 0.587, 0.114));
        float lN = dot(float3(tColor.sample(samp, clamp(uv + float2(px.x, 0.0), 0.002, 0.998)).rgb), float3(0.299, 0.587, 0.114));
        float lS = dot(float3(tColor.sample(samp, clamp(uv + float2(-px.x, 0.0), 0.002, 0.998)).rgb), float3(0.299, 0.587, 0.114));
        float contrast = max(lN, lS) - min(lN, lS);
        float edge = smoothstep(0.04, 0.22, contrast) * (1.0 - smoothstep(0.0, 0.08, abs(lM - (lN + lS) * 0.5)));
        float3 fxaa = mix(col, float3(tColor.sample(samp, clamp(uv + float2(px.x * 0.5, 0.0), 0.002, 0.998)).rgb), 0.35);
        col = mix(col, fxaa, edge * 0.45);
    }

    col = blood_post_grade(col, uv, C, tLut, samp);
    col = blood_apply_trans_split(col, uv, C);
    return float4(col, 1.0);
}

// Flash (profile 0 / turbo): single-pass forward, half-precision hot path, no bloom/SSCS/AO.
fragment float4 blood_flash_fs(
    BloodVSOut in [[stage_in]],
    constant BloodUniforms &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    constexpr sampler sdepth(coord::normalized, address::clamp_to_edge, filter::nearest);
    BloodCtx C = blood_make_ctx(U);
    float2 uv = in.uv;
    half4 scH = tColor.sample(samp, uv);
    float rawD = tDepth.sample(sdepth, clamp(uv, float2(0.001), float2(0.999))).r;
    bool sky = (rawD <= 1e-4) || (rawD >= 0.985);

    half3 colH;
    if (sky) {
        float2 ndc = uv * 2.0 - 1.0;
        float3 rd = normalize(float3(ndc.x * C.aspect * 0.65, -ndc.y * 0.65, 1.0));
        float y = max(rd.y, 0.0);
        half3 zen = half3(C.skyZenith);
        half3 hor = half3(C.skyHorizon);
        half h1 = half(1.0 - y);
        half h2 = h1 * h1;
        half h4 = h2 * h2;
        half h8 = h4 * h4;
        colH = mix(zen, hor, h4);
        // sun disk + cheap halo (square chain for pow(sd, 18))
        float sdf = max(dot(rd, C.sunDir), 0.0);
        half sd = half(sdf);
        half sd2 = sd * sd;
        half sd4 = sd2 * sd2;
        half sd8 = sd4 * sd4;
        half sd16 = sd8 * sd8;
        half disk = half(pow(sdf, 900.0 / max(C.sunSize, 0.25)) * 10.0 * C.day);
        half halo = sd16 * sd2 * half(C.sunHalo * C.day * 0.55);
        colH += half3(C.sunColor * C.sunI) * (disk + halo);
        // single-octave stylized cloud sheet (one PCG value-noise fetch set)
        if (C.cloudStyle != 0 && rd.y > 0.02) {
            float2 q = (C.camPos.xz + rd.xz * ((C.cloudHeight - C.camPos.y) / max(rd.y, 0.02))) * 0.0035
                     + float2(C.time * 0.012 * C.cloudSpeed, 0.0);
            float n = vnoise2(q) * 0.72 + vnoise2(q * 2.31 + 4.7) * 0.28;
            half cov = half(1.0 - C.cloudCoverage);
            half dens = half(saturate((n - float(cov)) / max(C.cloudSoft, 0.05)));
            half3 cc = mix(half3(C.cloudShadow), half3(C.cloudLit), half(0.55 + 0.35 * sd * sd2));
            colH = mix(colH, cc, dens * half(0.85 * smoothstep(0.02, 0.14, rd.y)));
        }
        // horizon haze
        colH = mix(colH, half3(C.fogColor), h8 * half(C.fogDensity * 0.5));
    } else {
        colH = half3(scH.rgb);
        float lin = linearize_depth(rawD, C);
        float startD = C.fogStart * C.farP;
        half k = half(1.0 - exp(-max(lin - startD, 0.0) * 0.0016 * C.fogDensity));
        colH = mix(colH, half3(C.fogColor), k);
    }

    // cheap exposure + reinhard/aces tonemap (half)
    colH *= half(C.exposure);
    colH = saturate((colH * (half(2.51) * colH + half(0.03))) / (colH * (half(2.43) * colH + half(0.59)) + half(0.14)));
    // LUT (only when present)
    half3 lc = tLut.sample(samp, float2(saturate(dot(float3(colH), float3(0.2126, 0.7152, 0.0722))), 0.5)).rgb;
    if (max(max(lc.r, lc.g), lc.b) > 0.0015h) {
        colH = mix(colH, lc, half(0.4));
    }
    // subtle contrast/vignette (half)
    colH = (colH - half(0.5)) * half(C.contrast) + half(0.5);
    float2 vc = uv - 0.5;
    colH *= half(saturate(1.0 - C.vignette * float(dot(vc, vc)) * 1.9));

    float3 col = saturate(float3(colH));
    col = blood_apply_trans_split(col, uv, C);
    return float4(col, 1.0);
}
