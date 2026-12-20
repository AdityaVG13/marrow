// ============================================================================
// Bloodstream v2 — native Apple Metal Shading Language (MSL 3.1 / 4.0) pipeline
// ============================================================================
// Standalone, Iris-free Metal counterpart to the Bloodstream v2 GLSL 410 Core
// pipeline. Contract: docs/specs/BLOODSTREAM_V2_UBO.md
//   * Exact 1,792-byte std140 BloodUbo (8 mat4 + 16 vec4 + frame[16] +
//     prevFrame[16] + style[4] + prevStyle[4] + extra[24]) in buffer(0).
//   * Exact bsDistortShadow() shared by shadow VS, shadow PCF, water and fog.
//   * Exact 5-bit per-block material ID table (matId in bits 3..7 of
//     a_LightAndData[2]) with per-material shading below.
//   * Real shadow map (depth2d compare LEQUAL hardware PCF), real MRT G-buffer
//     (albedo, world normal + matId/31, blocklight/skylight/AO), real water
//     pass (refraction in lit HDR copy, screen-space reflections, Fresnel,
//     GGX sun glint, caustics, Beer-Lambert absorption), deferred lighting,
//     composite volumetric godrays/fog, bloom downsample/upsample, final
//     (tonemap/LUT, grade, transitions, split-screen) and half-precision flash.
//
// Native Apple Silicon (M4 / Apple9) tuning:
//   * mat4, depth, shadow coordinates and material BRDFs stay in float32.
//   * display hot paths (bloom, grade LUT, sRGB encode, flash) run in half
//     (f16) with half literals; lighting goes through half texture fetches.
//   * constexpr samplers are baked into pipeline state (zero sampler binds).
//   * hot branches (sky/terrain, godrays, SSR, transitions, split) are gated.
//
// Fixed resource ABI (matches v2 GLSL units):
//   buffer(0): BloodUbo (1,792 B); buffer(1): BSDrawParams (per-draw chunk)
//   texture 0: u_BlockTex (shadow/gbuffer/water), uColortex0 (deferred),
//              uHdr (composite/bloom_down/final), uColor (flash)
//   texture 1: uColortex1 (deferred)
//   texture 2: uColortex2 (deferred)
//   texture 3: uDepth0 (deferred/composite)
//   texture 4: uDepth1 (water/composite), uBloom (bloom_up/final)
//   texture 5: uHdrCopy (water — lit opaque scene for refraction + SSR)
//   texture 6: uShadowTex (depth2d<float>, GL_LEQUAL hardware PCF)
//   texture 7: uNoise (256x256 REPEAT)
//   texture 8: uTodAtlas (256x512 CLAMP)
//   texture 9: uGradeAtlas (256x512 CLAMP, 16^3 LUT rows per pack)
//   sampler 0: linear clamp-to-edge display sampler
//
// extra[23] convention for the bloom chain (reserved block, optional):
//   x = isFirstPass (1 quarter, 0 eighth), yz = source texel size,
//   w = bright-pass threshold override. Zeroed block falls back to the
//   first pass with screenSize-derived texels and frame[14].y threshold.
//
// Fullscreen vertex uv is top-left Metal convention (uv.y = 0 at NDC +1) so
// every fullscreen pass samples Metal render targets without vertical flips.
// ============================================================================

#include <metal_stdlib>
using namespace metal;

constant float BS_PI = 3.14159265358979f;
constant float BS_TWO_PI = 6.28318530717959f;
constant float BS_HDR_MAX = 32.0f;
constant float BS_GOLDEN_ANGLE = 2.39996323f;

// ----------------------------------------------------------------------------
// Exact std140 BloodUbo — 1,792 bytes = 448 floats = 112 vec4-equivalents
// ----------------------------------------------------------------------------
struct BloodUbo {
    float4x4 gbufferModelView;          // offset 0    (64B) rotation-only world -> view
    float4x4 gbufferModelViewInverse;   // offset 64   (64B) rotation-only view -> world
    float4x4 gbufferProjection;         // offset 128  (64B)
    float4x4 gbufferProjectionInverse;  // offset 192  (64B)
    float4x4 shadowModelView;           // offset 256  (64B) world-rel-camera -> shadow view
    float4x4 shadowProjection;          // offset 320  (64B) texel-snapped ortho shadow proj
    float4x4 shadowMatrix;              // offset 384  (64B) shadowProjection * shadowModelView
    float4x4 shadowMatrixInverse;       // offset 448  (64B)

    float4 cameraPos;                   // offset 512  (x, y, z, timeSeconds)
    float4 prevCameraPos;               // offset 528  (x, y, z, frameTimeSec)
    float4 screenSize;                  // offset 544  (w, h, 1/w, 1/h)
    float4 clipPlanes;                  // offset 560  (near, far, aspect, frameCounter)
    float4 sunDirWorld;                 // offset 576  (dir.xyz, sunElevation)
    float4 shadowLightDirWorld;         // offset 592  (dir.xyz [sun by day, moon by night], isDay)
    float4 sunScreen;                   // offset 608  (u, v, vis 0..1, sunAngleRad)
    float4 worldState;                  // offset 624  (worldTime01, rainStrength, wetness, dimension 0/-1/1)
    float4 playerState;                 // offset 640  (eyeInWater, nightVision, thunder, heldLight)
    float4 shadowParams;                // offset 656  (res, dist, pcfTaps, enabled 0/1)
    float4 shadowParams2;               // offset 672  (distortion [0.85], normalBias, godraySteps, ssaoTaps)
    float4 ctrl;                        // offset 688  (packIdx, prevPackIdx, profile 0..4, bloodMode 0/1)
    float4 split;                       // offset 704  (splitX -1=off, splitPack, ssrSteps, wavingEnabled 0/1)
    float4 trans;                       // offset 720  (progress 0..1 [1=idle], mode 0..5, maxRadius, rimWidth)
    float4 transRim;                    // offset 736  (rimR, rimG, rimB, rimGlow)
    float4 fx;                          // offset 752  (chromaRipple, celOverride, tiltOverride, tonemapOverride)

    float4 frame[16];                   // offset 768  (256B) active pack B (exact v1 rows)
    float4 prevFrame[16];               // offset 1024 (256B) previous pack A
    float4 style[4];                    // offset 1280 (64B)  active style scalars
    float4 prevStyle[4];                // offset 1344 (64B)  previous style scalars
    float4 extra[24];                   // offset 1408 (384B) reserved
    // extra[0] = (netherFog.rgb, netherAmbient.r)
    // extra[1] = (endSky.rgb, endGlow.r)
    // extra[2] = (endFog.rgb, endGlow.g)
    // extra[3] = (auroraB.rgb, endGlow.b)
    // extra[4] = (eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled)
    // extra[5] = (fogRain.rgb, rainStrength)
};
static_assert(sizeof(BloodUbo) == 1792, "BloodUbo must match the exact 1,792-byte std140 contract");

// Per-draw Sodium chunk parameters (buffer(1)); vertex shaders only.
struct BSDrawParams {
    float4 chunkOrigin; // xyz chunk origin relative to camera, w = animation time override (0 => cameraPos.w)
    float4 flags;       // x waving multiplier, y shadow pass flag, z normal-bias scale, w unused
};

// ----------------------------------------------------------------------------
// Exact shared shadow distortion (docs/specs/BLOODSTREAM_V2_UBO.md section 2)
// ----------------------------------------------------------------------------
static inline float2 bsDistortShadow(float2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0f, len, bias);
    return xy / max(factor, 1e-4f);
}

// ----------------------------------------------------------------------------
// Constexpr samplers (baked into pipeline state)
// ----------------------------------------------------------------------------
constexpr sampler bsNearestClamp(coord::normalized, address::clamp_to_edge, filter::nearest, mip_filter::none);
constexpr sampler bsLinearClamp(coord::normalized, address::clamp_to_edge, filter::linear, mip_filter::none);
constexpr sampler bsRepeatLinear(coord::normalized, address::repeat, filter::linear, mip_filter::none);
constexpr sampler bsBlockAtlas(coord::normalized, address::repeat, filter::nearest, mip_filter::none);
constexpr sampler bsShadowSampler(coord::normalized, address::clamp_to_edge, filter::linear, compare_func::less_equal);

// ----------------------------------------------------------------------------
// Fullscreen triangle vertex output (matches tools/metal_bench.m ABI layout:
// position [[position]] + uv [[user(locn0)]]). Metal top-left uv convention.
// ----------------------------------------------------------------------------
struct BSFSIn {
    float4 position [[position]];
    float2 uv [[user(locn0)]];
};

vertex BSFSIn bs_v2_fullscreen_vs(uint vid [[vertex_id]]) {
    float2 p = float2(float((vid << 1) & 2u), float(vid & 2u));
    BSFSIn o;
    o.position = float4(p * 2.0f - 1.0f, 0.0f, 1.0f);
    o.uv = float2(p.x, 1.0f - p.y);
    return o;
}

// ----------------------------------------------------------------------------
// Small math helpers
// ----------------------------------------------------------------------------
static inline float bsSat(float x) { return clamp(x, 0.0f, 1.0f); }
static inline float3 bsSat3(float3 x) { return clamp(x, float3(0.0f), float3(1.0f)); }
static inline float bsLuma(float3 c) { return dot(c, float3(0.2126f, 0.7152f, 0.0722f)); }
static inline float3 bsPick3(float3 c, float3 def) { return dot(c, c) > 1e-12f ? c : def; }

static inline float3 bsSafeNorm3(float3 v, float3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12f ? v * rsqrt(l2) : fb;
}
static inline float2 bsSafeNorm2(float2 v, float2 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12f ? v * rsqrt(l2) : fb;
}
static inline float3 bsFinite(float3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0f;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0f;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0f;
    return clamp(c, float3(0.0f), float3(BS_HDR_MAX));
}

// ----------------------------------------------------------------------------
// Palette rows (frame[16] / prevFrame[16]) + style rows (style[4] / prevStyle[4])
// Exact v1 row semantics; zeroed bench UBO falls back to contract defaults.
// ----------------------------------------------------------------------------
struct BSPalette {
    float3 sunCol; float sunI;        // row 0
    float3 moonCol; float moonI;      // row 1
    float3 ambSky; float ambBoost;    // row 2
    float3 ambGround; float shadowStr;// row 3
    float3 skyZen; float starI;       // row 4
    float3 skyHor; float fogDens;     // row 5
    float3 fogCol; float fogStart;    // row 6
    float3 cloudLit; float cloudCov;  // row 7
    float3 cloudShad; float cloudH;   // row 8
    float3 wShallow; float wClarity;  // row 9
    float3 wDeep; float wReflect;     // row 10
    float3 torchCol; float emissive;  // row 11
    float3 shadowTint; float aoStr;   // row 12
    float3 auroraA; float auroraI;    // row 13
    float3 auroraB;                   // extra[3] secondary aurora color
    float4 fb;                        // row 14: exposure, bloomThresh, bloomIntensity, godrayIntensity
    float4 grad;                      // row 15: contrast, saturation, vibrance, vignette
    float4 cs;                        // style 0: cloudStyle, cloudSpeed, cloudDensity, cloudSoftness
    float4 ws;                        // style 1: waveSpeed, waveAmp, caustics, fresnel
    float4 ss;                        // style 2: sunSize, sunHalo, fogHeight, rainPuddles
    float4 ms;                        // style 3: celBands, tiltShift, blocklightBounce, tonemapMode
};

static inline float4 bsFrameRow(constant BloodUbo &U, int i, bool prev) {
    return prev ? U.prevFrame[i] : U.frame[i];
}
static inline float4 bsStyleRow(constant BloodUbo &U, int i, bool prev) {
    return prev ? U.prevStyle[i] : U.style[i];
}

struct BSFrame {
    float2 res;
    float2 invRes;
    float aspect;
    float3 camPos;
    float time;
    float3 prevCamPos;
    float frameTime;
    float nearP, farP, frameCounter;
    float3 sunDir; float sunElev;
    float3 lightDir; float isDay;
    float2 sunUV; float sunVis; float sunAngle;
    float worldTime, rain, wetness; int dim;
    float eyeWater, nightVision, thunder, heldLight;
    float shadowRes, shadowDist; int pcfTaps; bool shadowEnabled;
    float distortion, normalBias; int godraySteps; int ssaoTaps;
    int packIdx, prevPackIdx, profile; float bloodMode;
    float splitX; int splitPack; int ssrSteps; bool wavingEnabled;
    float transProgress; int transMode; float maxRadius, rimWidth;
    float3 transRim; float rimGlow;
    float chroma; float celOverride, tiltOverride, tonemapOverride;
    // extra[0..5]
    float3 netherFog; float netherAmb;
    float3 endSky; float endGlowR;
    float3 endFog; float endGlowG;
    float3 auroraB; float endGlowB;
    float eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled;
    float3 fogRain; float rainStrength;
    float day, night, sunset;
    bool zeroUbo;
    BSPalette pal;
    BSPalette prevPal;
};

static inline BSPalette bsLoadPalette(constant BloodUbo &U, bool prev, bool def, int dim,
                                      float day, float night, float sunset, float rain, int packIdx) {
    BSPalette P;
    float4 f0  = bsFrameRow(U, 0, prev);
    float4 f1  = bsFrameRow(U, 1, prev);
    float4 f2  = bsFrameRow(U, 2, prev);
    float4 f3  = bsFrameRow(U, 3, prev);
    float4 f4  = bsFrameRow(U, 4, prev);
    float4 f5  = bsFrameRow(U, 5, prev);
    float4 f6  = bsFrameRow(U, 6, prev);
    float4 f7  = bsFrameRow(U, 7, prev);
    float4 f8  = bsFrameRow(U, 8, prev);
    float4 f9  = bsFrameRow(U, 9, prev);
    float4 f10 = bsFrameRow(U, 10, prev);
    float4 f11 = bsFrameRow(U, 11, prev);
    float4 f12 = bsFrameRow(U, 12, prev);
    float4 f13 = bsFrameRow(U, 13, prev);
    float4 f14 = bsFrameRow(U, 14, prev);
    float4 f15 = bsFrameRow(U, 15, prev);
    float4 s0 = bsStyleRow(U, 0, prev);
    float4 s1 = bsStyleRow(U, 1, prev);
    float4 s2 = bsStyleRow(U, 2, prev);
    float4 s3 = bsStyleRow(U, 3, prev);

    float3 sunBase = bsPick3(f0.rgb, float3(1.0f, 0.94f, 0.84f));
    P.sunCol = mix(sunBase, sunBase * float3(1.0f, 0.66f, 0.40f), sunset * 0.7f);
    P.sunI = def ? 1.35f : f0.a;

    P.moonCol = bsPick3(f1.rgb, float3(0.46f, 0.58f, 0.86f));
    P.moonI = def ? 0.42f : f1.a;

    P.ambSky = def ? mix(float3(0.08f, 0.11f, 0.21f), float3(0.55f, 0.70f, 0.90f), day) : bsPick3(f2.rgb, float3(0.50f, 0.64f, 0.86f));
    P.ambBoost = def ? 0.45f : f2.a;

    P.ambGround = def ? mix(float3(0.05f, 0.05f, 0.07f), float3(0.36f, 0.33f, 0.27f), day) : bsPick3(f3.rgb, float3(0.22f, 0.20f, 0.17f));
    P.shadowStr = def ? 0.72f : f3.a;

    P.skyZen = def ? mix(float3(0.015f, 0.028f, 0.075f), float3(0.18f, 0.48f, 0.90f), 0.12f + 0.88f * day) : bsPick3(f4.rgb, float3(0.18f, 0.48f, 0.90f));
    P.starI = def ? 0.85f : f4.a;

    float3 horDef = mix(float3(0.06f, 0.09f, 0.18f), float3(0.66f, 0.85f, 1.0f), 0.10f + 0.90f * day);
    horDef = mix(horDef, float3(1.0f, 0.56f, 0.32f), sunset * 0.55f);
    P.skyHor = def ? horDef : bsPick3(f5.rgb, float3(0.66f, 0.85f, 1.0f));
    P.fogDens = def ? 0.42f : f5.a;

    float3 fogDef = mix(P.skyHor * 0.92f + float3(0.04f), float3(0.48f, 0.55f, 0.61f), rain * 0.75f);
    P.fogCol = def ? fogDef : bsPick3(f6.rgb, fogDef);
    P.fogStart = def ? 0.18f : f6.a;

    float3 cloudLitDef = mix(float3(0.10f, 0.12f, 0.20f), float3(1.0f, 0.98f, 0.94f), day);
    cloudLitDef = mix(cloudLitDef, float3(1.0f, 0.72f, 0.48f), sunset * 0.65f);
    P.cloudLit = def ? cloudLitDef : bsPick3(f7.rgb, cloudLitDef);
    P.cloudCov = def ? 0.52f : f7.a;

    float3 cloudShadDef = mix(float3(0.045f, 0.06f, 0.11f), float3(0.58f, 0.68f, 0.80f), day);
    P.cloudShad = def ? cloudShadDef : bsPick3(f8.rgb, cloudShadDef);
    P.cloudH = def ? 192.0f : f8.a;

    P.wShallow = bsPick3(f9.rgb, float3(0.16f, 0.71f, 0.69f));
    P.wClarity = def ? 0.68f : f9.a;

    float3 wDeepDef = P.wShallow * float3(0.22f, 0.40f, 0.62f) + float3(0.01f, 0.02f, 0.045f);
    P.wDeep = def ? wDeepDef : bsPick3(f10.rgb, wDeepDef);
    P.wReflect = def ? 0.62f : f10.a;

    P.torchCol = bsPick3(f11.rgb, float3(1.0f, 0.68f, 0.32f));
    P.emissive = def ? 1.35f : f11.a;

    P.shadowTint = bsPick3(f12.rgb, float3(0.23f, 0.33f, 0.50f));
    P.aoStr = def ? 0.55f : f12.a;

    P.auroraA = bsPick3(f13.rgb, float3(0.18f, 0.95f, 0.72f));
    P.auroraI = def ? 0.45f * night * (dim == 0 ? 1.0f : 0.0f) : f13.a;
    P.auroraB = float3(0.48f, 0.38f, 1.0f);

    P.fb = def ? float4(1.08f, 0.92f, 0.34f, 0.45f) : f14;
    P.grad = def ? float4(1.06f, 1.12f, 0.18f, 0.16f) : f15;

    if (def) {
        int cs = (packIdx > 0) ? (1 + (packIdx % 4)) : 3;
        P.cs = float4(float(cs), 1.0f, 0.78f, 0.35f);
        P.ws = float4(1.0f, 0.55f, 0.65f, 0.78f);
        P.ss = float4(1.05f, 0.55f, 0.35f, 0.50f);
        P.ms = float4(0.0f, 0.0f, 0.25f, 2.0f);
    } else {
        P.cs = s0;
        P.ws = s1;
        P.ss = s2;
        P.ms = s3;
    }

    if (dim == -1) { // Nether palette
        P.skyZen = float3(0.14f, 0.035f, 0.02f);
        P.skyHor = float3(0.52f, 0.15f, 0.08f);
        P.fogCol = float3(0.29f, 0.09f, 0.07f);
        P.fogDens = 0.85f;
        P.cs.x = 0.0f;
        P.auroraI = 0.0f;
        P.starI = 0.0f;
        P.sunCol = float3(1.0f, 0.42f, 0.22f);
        P.sunI = 0.5f * day + 0.15f;
    } else if (dim == 1) { // End palette
        P.skyZen = float3(0.035f, 0.022f, 0.085f);
        P.skyHor = float3(0.15f, 0.09f, 0.27f);
        P.fogCol = float3(0.14f, 0.085f, 0.25f);
        P.fogDens = 0.65f;
        P.cs.x = 0.0f;
        P.starI = 0.5f;
        P.auroraA = float3(0.62f, 0.42f, 1.0f);
        P.auroraB = float3(0.90f, 0.55f, 1.0f);
        P.auroraI = 0.30f;
        P.sunI = 0.0f;
    }
    return P;
}

static inline BSFrame bsMakeFrame(constant BloodUbo &U) {
    BSFrame C;
    // Zeroed UBO detection (metal_bench 256-byte zero buffer / fresh state).
    bool zeroU = (U.screenSize.x == 0.0f && U.screenSize.y == 0.0f &&
                  dot(U.cameraPos.xyz, U.cameraPos.xyz) == 0.0f &&
                  U.worldState.w == 0.0f &&
                  dot(U.sunDirWorld.xyz, U.sunDirWorld.xyz) == 0.0f);
    C.zeroUbo = zeroU;

    float2 res = (U.screenSize.x > 0.5f && U.screenSize.y > 0.5f) ? U.screenSize.xy : float2(1280.0f, 832.0f);
    C.res = res;
    C.invRes = (U.screenSize.z > 0.0f && U.screenSize.w > 0.0f) ? U.screenSize.zw : float2(1.0f / res.x, 1.0f / res.y);
    C.aspect = (U.clipPlanes.z > 0.0f) ? U.clipPlanes.z : (res.x / res.y);

    C.camPos = U.cameraPos.xyz;
    C.time = U.cameraPos.w;
    C.prevCamPos = U.prevCameraPos.xyz;
    C.frameTime = U.prevCameraPos.w;

    float nearP = (U.clipPlanes.x > 0.0f) ? U.clipPlanes.x : 0.05f;
    float farP = (U.clipPlanes.y > 0.0f) ? U.clipPlanes.y : 512.0f;
    if (farP <= nearP * 1.01f) farP = nearP + 512.0f;
    C.nearP = nearP;
    C.farP = farP;
    C.frameCounter = U.clipPlanes.w;

    C.dim = zeroU ? 0 : int(round(U.worldState.w));
    float elev = C.sunDir.y;
    float3 sd = bsSafeNorm3(U.sunDirWorld.xyz, zeroU ? normalize(float3(0.35f, 0.55f, 0.40f)) : normalize(float3(0.2f, max(elev, -0.35f), 0.85f)));
    C.sunDir = sd;
    C.sunElev = zeroU ? 1.0f : (U.sunDirWorld.w != 0.0f ? U.sunDirWorld.w : sd.y);

    float day = smoothstep(-0.06f, 0.08f, zeroU ? 1.0f : sd.y);
    if (C.dim == -1) day = 0.0f;
    else if (C.dim == 1) day = 0.15f;
    C.day = zeroU ? 1.0f : day;
    C.night = 1.0f - C.day;
    float nearHorizon = exp(-pow((sd.y - 0.04f) / 0.24f, 2.0f));
    C.sunset = bsSat(nearHorizon * (1.0f - smoothstep(0.35f, 0.85f, sd.y))) * (C.dim == 0 ? 1.0f : 0.0f);
    if (zeroU) C.sunset = 0.0f;

    float3 ld = U.shadowLightDirWorld.xyz;
    float3 lightDir = bsSafeNorm3(ld, C.sunDir.y >= 0.0f ? C.sunDir : -C.sunDir);
    C.lightDir = lightDir;
    C.isDay = zeroU ? 1.0f : (dot(ld, ld) > 1e-8f ? bsSat(U.shadowLightDirWorld.w) : C.day);

    float2 sunUV = U.sunScreen.xy;
    float sunVis = U.sunScreen.z;
    if (zeroU) { sunUV = float2(0.68f, 0.30f); sunVis = 0.6f; }
    C.sunUV = sunUV;
    C.sunVis = saturate(sunVis);
    C.sunAngle = U.sunScreen.w;

    C.worldTime = zeroU ? 0.25f : U.worldState.x;
    C.rain = zeroU ? 0.0f : bsSat(U.worldState.y);
    C.wetness = zeroU ? 0.0f : bsSat(U.worldState.z);

    C.eyeWater = (U.playerState.x > 0.5f) ? 1.0f : 0.0f;
    C.nightVision = zeroU ? 0.0f : U.playerState.y;
    C.thunder = zeroU ? 0.0f : U.playerState.z;
    C.heldLight = zeroU ? 0.0f : U.playerState.w;

    int prof = zeroU ? 2 : int(clamp(round(U.ctrl.z), 0.0f, 4.0f));
    C.profile = prof;
    C.packIdx = zeroU ? 1 : int(round(U.ctrl.x));
    C.prevPackIdx = zeroU ? 1 : int(round(U.ctrl.y));
    C.bloodMode = zeroU ? 1.0f : U.ctrl.w;

    C.shadowRes = (U.shadowParams.x > 0.0f) ? U.shadowParams.x : 2048.0f;
    C.shadowDist = (U.shadowParams.y > 0.0f) ? U.shadowParams.y : 128.0f;
    int defPcf = (prof <= 1) ? 4 : ((prof == 2) ? 8 : ((prof == 3) ? 12 : 16));
    int pcf = (U.shadowParams.z > 0.0f) ? int(round(U.shadowParams.z)) : defPcf;
    C.pcfTaps = clamp(pcf, 1, 16);
    C.shadowEnabled = (!zeroU) && (U.shadowParams.w > 0.5f);

    C.distortion = zeroU ? 0.85f : U.shadowParams2.x;
    if (zeroU) C.distortion = 0.85f;
    C.normalBias = zeroU ? 0.025f : U.shadowParams2.y;
    int defGod = (prof <= 1) ? 6 : ((prof == 2) ? 8 : ((prof == 3) ? 12 : 16));
    C.godraySteps = (U.shadowParams2.z > 0.0f) ? clamp(int(round(U.shadowParams2.z)), 2, 32) : defGod;
    int defAo = (prof <= 1) ? 4 : ((prof == 2) ? 6 : ((prof == 3) ? 8 : 12));
    C.ssaoTaps = (U.shadowParams2.w > 0.0f) ? clamp(int(round(U.shadowParams2.w)), 1, 16) : defAo;

    C.splitX = zeroU ? -1.0f : U.split.x;
    C.splitPack = zeroU ? 1 : int(round(U.split.y));
    C.ssrSteps = (U.split.z > 0.0f) ? clamp(int(round(U.split.z)), 0, 64) : ((prof <= 1) ? 12 : ((prof == 2) ? 20 : 32));
    C.wavingEnabled = zeroU ? true : (U.split.w > 0.5f);

    C.transProgress = zeroU ? 1.0f : bsSat(U.trans.x);
    C.transMode = zeroU ? 0 : int(clamp(round(U.trans.y), 0.0f, 5.0f));
    C.maxRadius = (U.trans.z > 0.0f) ? U.trans.z : 128.0f;
    C.rimWidth = (U.trans.w > 0.0f) ? U.trans.w : 0.08f;
    C.transRim = bsPick3(U.transRim.rgb, float3(1.0f, 0.82f, 0.48f));
    C.rimGlow = (U.transRim.a > 0.0f) ? U.transRim.a : 0.8f;

    C.chroma = zeroU ? 0.0f : max(U.fx.x, 0.0f);
    C.celOverride = zeroU ? 0.0f : U.fx.y;
    C.tiltOverride = zeroU ? 0.0f : U.fx.z;
    C.tonemapOverride = zeroU ? 2.0f : U.fx.w;

    C.netherFog = bsPick3(U.extra[0].rgb, float3(0.29f, 0.09f, 0.07f));
    C.netherAmb = (U.extra[0].a > 0.0f) ? U.extra[0].a : 0.35f;
    C.endSky = bsPick3(U.extra[1].rgb, float3(0.035f, 0.022f, 0.085f));
    C.endGlowR = U.extra[1].a;
    C.endFog = bsPick3(U.extra[2].rgb, float3(0.14f, 0.085f, 0.25f));
    C.endGlowG = U.extra[2].a;
    C.auroraB = bsPick3(U.extra[3].rgb, float3(0.48f, 0.38f, 1.0f));
    C.endGlowB = U.extra[3].a;
    C.eyeBlockLight = zeroU ? 0.0f : U.extra[4].x;
    C.eyeSkyLight = zeroU ? 1.0f : U.extra[4].y;
    C.sssStrength = (U.extra[4].z > 0.0f) ? U.extra[4].z : 0.65f;
    C.fxaaEnabled = zeroU ? true : (U.extra[4].w > 0.5f);
    C.fogRain = bsPick3(U.extra[5].rgb, float3(0.48f, 0.55f, 0.61f));
    C.rainStrength = (U.extra[5].a > 0.0f) ? U.extra[5].a : C.rain;

    C.pal = bsLoadPalette(U, false, zeroU, C.dim, C.day, C.night, C.sunset, C.rain, C.packIdx);
    C.prevPal = bsLoadPalette(U, true, zeroU, C.dim, C.day, C.night, C.sunset, C.rain, C.prevPackIdx);

    // Apply extra[0..3] Nether/End overrides once the palette is loaded.
    if (C.dim == -1) {
        C.pal.fogCol = C.netherFog;
        C.pal.skyHor = mix(C.pal.skyHor, C.netherFog, 0.65f);
        C.pal.ambSky = mix(C.pal.ambSky, float3(C.netherAmb * 1.1f, C.netherAmb * 0.45f, C.netherAmb * 0.30f), 0.6f);
        C.pal.auroraI = 0.0f;
        C.pal.starI = 0.0f;
        C.pal.cs.x = 0.0f;
    } else if (C.dim == 1) {
        C.pal.skyZen = C.endSky;
        C.pal.fogCol = C.endFog;
        C.pal.skyHor = mix(C.endSky, C.endFog, 0.55f);
        float3 glow = float3(C.endGlowR, C.endGlowG, C.endGlowB);
        if (dot(glow, glow) > 1e-8f) C.pal.skyZen += glow * 0.08f;
        C.pal.auroraA = float3(0.62f, 0.42f, 1.0f);
        C.pal.auroraB = C.auroraB;
        C.pal.auroraI = 0.30f;
    }
    // Aurora color B is stored on auoraB extra even in overworld.
    C.pal.skyZen = bsPick3(C.pal.skyZen, float3(0.18f, 0.48f, 0.90f));
    return C;
}

// ----------------------------------------------------------------------------
// Procedural noise (PCG2D hash, value noise, fbm, interleaved gradient noise)
// ----------------------------------------------------------------------------
static inline uint2 bsPcg2d(uint2 v) {
    v = v * 1664525u + 1013904223u;
    v.x += v.y * 1664525u;
    v.y += v.x * 1664525u;
    v ^= v >> 16u;
    v.x += v.y * 1664525u;
    v.y += v.x * 1664525u;
    v ^= v >> 16u;
    return v;
}

static inline float bsHash21(float2 p) {
    uint2 q = uint2(int2(floor(p)) + int2(8192, 4096));
    return float(bsPcg2d(q).x & 0x00FFFFFFu) * (1.0f / 16777216.0f);
}

static inline float bsVnoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    f = f * f * (3.0f - 2.0f * f);
    float a = bsHash21(i);
    float b = bsHash21(i + float2(1.0f, 0.0f));
    float c = bsHash21(i + float2(0.0f, 1.0f));
    float d = bsHash21(i + float2(1.0f, 1.0f));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

static inline float bsFbm(float2 p, int octaves) {
    float amp = 0.5f;
    float sum = 0.0f;
    float norm = 0.0f;
    for (int i = 0; i < 5; ++i) {
        if (i >= octaves) break;
        sum += amp * bsVnoise(p);
        norm += amp;
        p = p * 2.03f + float2(17.1f, 9.2f);
        amp *= 0.5f;
    }
    return sum / max(norm, 1e-4f);
}

static inline float bsIgn(float2 pix) {
    return fract(52.9829189f * fract(dot(pix, float2(0.06711056f, 0.00583715f))));
}

// ----------------------------------------------------------------------------
// Depth reconstruction & ray helpers
// ----------------------------------------------------------------------------
static inline float bsLinearizeDepth(float d, thread const BSFrame &C) {
    if (d <= 1e-5f) return C.farP;
    float z = bsSat(d);
    return (C.nearP * C.farP) / max(C.farP - z * (C.farP - C.nearP), 1e-4f);
}

// Metal top-left uv -> NDC y up (OpenGL-convention UBO matrices)
static inline float3 bsReconstructViewPos(constant BloodUbo &U, float2 uv, float rawD, thread const BSFrame &C) {
    float lin = bsLinearizeDepth(rawD, C);
    float2 ndc = float2(uv.x * 2.0f - 1.0f, 1.0f - uv.y * 2.0f);
    float4 h = U.gbufferProjectionInverse * float4(ndc, 1.0f, 1.0f);
    if (abs(h.w) > 1e-6f && dot(h.xyz, h.xyz) > 1e-10f) {
        float3 d = h.xyz / h.w;
        float z = abs(d.z) > 1e-6f ? -d.z : 1.0f;
        if (abs(z) > 1e-4f) return d * (lin / z);
    }
    // Analytic fallback (rotation-only view ray scaled to linear depth)
    float3 rd = normalize(float3(ndc.x * C.aspect, ndc.y, -1.0f));
    return rd * (lin / max(-rd.z, 1e-3f));
}

static inline float3 bsReconstructWorldRel(constant BloodUbo &U, float2 uv, float rawD, thread const BSFrame &C) {
    float3 vp = bsReconstructViewPos(U, uv, rawD, C);
    float4 wp = U.gbufferModelViewInverse * float4(vp, 1.0f);
    if (dot(wp.xyz, wp.xyz) > 1e-12f) return wp.xyz;
    return vp;
}

static inline float3 bsRayDirWorld(constant BloodUbo &U, float2 uv, thread const BSFrame &C) {
    float2 ndc = float2(uv.x * 2.0f - 1.0f, 1.0f - uv.y * 2.0f);
    float4 vp = U.gbufferProjectionInverse * float4(ndc, 1.0f, 1.0f);
    if (abs(vp.w) > 1e-6f && dot(vp.xyz, vp.xyz) > 1e-10f) {
        float3 viewDir = vp.xyz / vp.w;
        if (viewDir.z > 0.0f) viewDir = -viewDir;
        float4 wp = U.gbufferModelViewInverse * float4(viewDir, 0.0f);
        if (dot(wp.xyz, wp.xyz) > 1e-10f) return normalize(wp.xyz);
    }
    return normalize(float3(ndc.x * C.aspect * 0.65f, ndc.y * 0.65f, 1.0f));
}

// ----------------------------------------------------------------------------
// Sky (overworld / Nether / End), clouds, aurora, stars
// ----------------------------------------------------------------------------
static inline float3 bsSkyBase(float3 rd, thread const BSFrame &C) {
    thread const BSPalette &P = C.pal;
    float y = max(rd.y, 0.0f);

    if (C.dim == -1) {
        // Nether: lava-lit ceiling haze, embers, no sun/stars/clouds.
        float3 low = C.netherFog * (0.45f + 0.35f * C.netherAmb);
        float3 high = mix(C.netherFog, float3(0.08f, 0.02f, 0.015f), 0.75f);
        float3 col = mix(low, high, smoothstep(-0.2f, 0.8f, rd.y));
        float embers = bsVnoise(float2(atan2(rd.x, rd.z) * 4.0f, rd.y * 6.0f + C.time * 0.05f));
        col += float3(1.0f, 0.35f, 0.08f) * smoothstep(0.72f, 0.95f, embers) * 0.22f;
        return col;
    }
    if (C.dim == 1) {
        // End: violet void, drifting nebula bands + stars.
        float3 col = mix(C.endSky, C.endFog, pow(1.0f - y, 3.0f) * 0.7f);
        float az = atan2(rd.x, rd.z);
        float band = bsFbm(float2(az * 1.7f + C.time * 0.008f, rd.y * 3.0f), 3);
        float3 glow = float3(C.endGlowR, C.endGlowG, C.endGlowB);
        col += mix(P.auroraA, C.auroraB, band) * smoothstep(0.42f, 0.85f, band) * 0.22f;
        col += glow * 0.08f * pow(saturate(dot(rd, P.auroraB)), 4.0f);
        if (rd.y > 0.0f && P.starI > 0.001f) {
            float2 suv = float2(az, asin(clamp(rd.y, -1.0f, 1.0f))) * float2(46.0f, 70.0f);
            float2 cell = floor(suv);
            float h = bsHash21(cell);
            float2 f = fract(suv) - 0.5f;
            float2 jitter = float2(bsHash21(cell + 11.3f), bsHash21(cell + 27.9f)) - 0.5f;
            float d2 = dot(f - jitter * 0.6f, f - jitter * 0.6f);
            float star = smoothstep(0.045f, 0.0f, d2) * step(0.985f, h);
            float twinkle = 0.7f + 0.3f * sin(C.time * (2.0f + h * 6.0f) + h * 60.0f);
            col += float3(0.85f, 0.80f, 1.0f) * star * twinkle * P.starI * 1.8f;
        }
        return col;
    }

    // Overworld gradient
    float horizonMix = pow(1.0f - y, 4.5f);
    float3 col = mix(P.skyZen, P.skyHor, horizonMix);
    if (rd.y < 0.0f) {
        col = mix(P.skyHor, P.fogCol, bsSat(-rd.y * 4.0f));
    }

    // Sun disk + halo
    float sd = dot(rd, C.sunDir);
    float sunUp = smoothstep(-0.10f, 0.06f, C.sunDir.y);
    float diskExp = 1400.0f / max(P.ss.x, 0.25f);
    float disk = pow(saturate(sd), diskExp) * 12.0f * sunUp * C.day;
    float halo = (pow(saturate(sd), 64.0f) * 0.9f + pow(saturate(sd), 8.0f) * 0.22f) * P.ss.y * sunUp;
    col += P.sunCol * P.sunI * (disk + halo * C.day);

    // Moon
    float md = dot(rd, -C.sunDir);
    float moonUp = smoothstep(-0.05f, 0.08f, -C.sunDir.y);
    float moonDisk = pow(saturate(md), 2400.0f) * 4.0f * moonUp * C.night;
    float moonHalo = pow(saturate(md), 90.0f) * 0.35f * moonUp * C.night;
    col += P.moonCol * P.moonI * (moonDisk + moonHalo);

    // Stars (night, thresholded PCG cells)
    if (C.night > 0.02f && P.starI > 0.001f && rd.y > 0.0f) {
        float2 suv = float2(atan2(rd.x, rd.z), asin(clamp(rd.y, -1.0f, 1.0f))) * float2(46.0f, 70.0f);
        float2 cell = floor(suv);
        float h = bsHash21(cell);
        float2 f = fract(suv) - 0.5f;
        float2 jitter = float2(bsHash21(cell + 11.3f), bsHash21(cell + 27.9f)) - 0.5f;
        float d2 = dot(f - jitter * 0.6f, f - jitter * 0.6f);
        float star = smoothstep(0.045f, 0.0f, d2) * step(0.985f, h);
        float twinkle = 0.7f + 0.3f * sin(C.time * (2.0f + h * 6.0f) + h * 60.0f);
        col += float3(0.85f, 0.92f, 1.0f) * star * twinkle * P.starI * C.night * 2.2f;
    }

    // Aurora curtains (night, overworld)
    if (P.auroraI > 0.002f && rd.y > 0.02f) {
        float az = atan2(rd.x, rd.z);
        float elevA = rd.y;
        float band = 0.0f;
        for (int i = 0; i < 3; ++i) {
            float fi = float(i);
            float wob = bsVnoise(float2(az * 1.6f + fi * 7.0f, C.time * 0.05f + fi * 3.1f));
            float wave = sin(az * (3.0f + fi * 2.0f) + C.time * (0.22f + 0.09f * fi) + wob * 3.0f);
            float center = 0.26f + 0.085f * fi + 0.07f * wave;
            float curtain = exp(-abs(elevA - center) * (10.0f + fi * 5.0f));
            float ripple = 0.55f + 0.45f * sin(az * 26.0f + wave * 3.0f + C.time * 0.8f + fi);
            band += curtain * ripple;
        }
        band = bsSat(band) * smoothstep(0.0f, 0.12f, elevA) * (1.0f - smoothstep(0.52f, 0.84f, elevA));
        float3 ac = mix(P.auroraA, C.auroraB, bsSat(0.5f + 0.5f * sin(az * 2.0f + C.time * 0.18f)));
        col += ac * band * P.auroraI;
    }

    // Horizon haze
    col = mix(col, P.fogCol, pow(1.0f - y, 7.0f) * bsSat(P.fogDens * 0.7f));
    return col;
}

static inline float bsCloudDensity(float3 p, thread const BSFrame &C) {
    thread const BSPalette &P = C.pal;
    float speed = P.cs.y > 0.0f ? P.cs.y : 1.0f;
    float cover = P.cs.z > 0.0f ? P.cs.w : 0.35f;
    float2 q = p.xz * 0.0035f + float2(C.time * 0.012f * speed, C.time * 0.004f * speed);
    int style = int(clamp(floor(P.cs.x + 0.5f), 0.0f, 4.0f));
    float n = 0.0f;
    if (style == 1) {
        float2 cell = floor(q * 6.0f) / 6.0f;
        float2 warp = float2(bsVnoise(cell * 1.7f + 3.1f), bsVnoise(cell * 1.7f + 9.7f)) * 0.22f;
        n = bsFbm(cell + warp + q * 0.35f, 2);
    } else if (style == 2) {
        float2 w = float2(bsVnoise(q * 0.7f), bsVnoise(q * 0.7f + 5.2f)) * 1.5f;
        n = pow(saturate(bsFbm(q + w, 3)), 1.25f);
    } else if (style == 4) {
        n = bsFbm(q, 3) * 0.65f + bsFbm(q * 2.7f + 4.0f, 2) * 0.35f;
    } else {
        float2 w = float2(bsVnoise(q * 0.5f + 1.3f), bsVnoise(q * 0.5f + 7.7f)) * 0.65f;
        n = sqrt(saturate(bsFbm(q + w, 3)));
    }
    float cov = mix(1.0f, P.cloudCov, 0.85f);
    float d = saturate((n - (1.0f - cov)) / max(cover, 0.05f));
    return d * (P.cs.z > 0.0f ? P.cs.z : 0.8f);
}

static inline float4 bsClouds(float3 rd, thread const BSFrame &C) {
    thread const BSPalette &P = C.pal;
    int style = int(clamp(floor(P.cs.x + 0.5f), 0.0f, 4.0f));
    if (style <= 0 || rd.y < 0.015f || C.dim != 0) return float4(0.0f);
    float h = P.cloudH > 1.0f ? P.cloudH : 192.0f;
    float t0 = max((h - C.camPos.y) / rd.y, 0.0f);
    float t1 = (h + 48.0f - C.camPos.y) / rd.y;
    if (t1 <= t0) return float4(0.0f);
    int steps = (C.profile <= 1) ? 4 : ((C.profile == 2) ? 5 : ((C.profile == 3) ? 6 : 8));
    float dt = (t1 - t0) / float(steps);
    float trans = 1.0f;
    float3 lit = float3(0.0f);
    float sunFacing = saturate(dot(rd, C.lightDir));
    float3 sunTint = P.sunCol * P.sunI * max(C.day, 0.12f);
    for (int i = 0; i < 8; ++i) {
        if (i >= steps) break;
        float t = t0 + dt * (float(i) + 0.45f);
        float3 p = C.camPos + rd * t;
        float dens = bsCloudDensity(p, C);
        if (dens > 0.001f) {
            float ds = bsCloudDensity(p + C.lightDir * 18.0f, C);
            float shadow = exp(-ds * 2.2f);
            float3 cc = mix(P.cloudShad, P.cloudLit, saturate(shadow * 0.72f + sunFacing * 0.32f));
            cc += sunTint * pow(sunFacing, 10.0f) * 0.35f * shadow;
            float a = 1.0f - exp(-dens * dt * 0.0032f);
            lit += trans * a * cc;
            trans *= (1.0f - a);
            if (trans < 0.02f) break;
        }
    }
    float fade = smoothstep(0.015f, 0.12f, rd.y);
    float alpha = (1.0f - trans) * fade;
    return float4(mix(lit * fade, P.fogCol * (1.0f - trans), (1.0f - fade) * 0.8f), alpha);
}

static inline float3 bsSkyReflect(float3 refl, thread const BSFrame &C, bool withClouds) {
    float3 s = bsSkyBase(refl, C);
    if (withClouds && C.dim == 0 && refl.y > 0.02f) {
        int style = int(clamp(floor(C.pal.cs.x + 0.5f), 0.0f, 4.0f));
        if (style > 0) {
            float h = C.pal.cloudH > 1.0f ? C.pal.cloudH : 192.0f;
            float t = (h - C.camPos.y) / max(refl.y, 0.02f);
            float2 q = (C.camPos.xz + refl.xz * t) * 0.0035f + float2(C.time * 0.012f, 0.0f);
            float n = bsVnoise(q) * 0.72f + bsVnoise(q * 2.31f + 4.7f) * 0.28f;
            float dens = saturate((n - (1.0f - C.pal.cloudCov)) / 0.35f);
            s = mix(s, C.pal.cloudLit * (0.75f + 0.25f * max(C.day, 0.15f)), dens * 0.55f);
        }
    }
    return s;
}

// ----------------------------------------------------------------------------
// Exact distorted shadow coordinate + hardware PCF sampling
// ----------------------------------------------------------------------------
struct BSShadowCoord {
    float2 uv;
    float ref;
    float factor;
    float biasZ;
    bool valid;
};

static inline BSShadowCoord bsShadowCoord(constant BloodUbo &U, float3 worldRelCam, float3 normal,
                                          thread const BSFrame &C) {
    // Exact contract formula, shared by deferred, water, composite and trees.
    float3 sc = (U.shadowMatrix * float4(worldRelCam + normal * C.normalBias, 1.0f)).xyz;
    float factor = mix(1.0f, length(sc.xy), C.distortion);
    sc.xy /= max(factor, 1e-4f);
    sc.z *= 0.25f;
    sc = sc * 0.5f + 0.5f;
    BSShadowCoord out;
    out.uv = sc.xy;
    out.factor = factor;
    out.biasZ = 0.00045f * factor * factor + 0.00025f;
    out.ref = sc.z - out.biasZ;
    out.valid = (sc.xy.x > 0.0f && sc.xy.x < 1.0f && sc.xy.y > 0.0f && sc.xy.y < 1.0f &&
                 out.ref > 0.0f && out.ref < 1.0f);
    return out;
}

static inline float bsShadowSampleOffset(depth2d<float> tShadow, sampler sShadow, BSShadowCoord sc, float2 offset) {
    if (!sc.valid) return 1.0f;
    float2 uv = sc.uv + offset;
    if (uv.x <= 0.0f || uv.x >= 1.0f || uv.y <= 0.0f || uv.y >= 1.0f) return 1.0f;
    return tShadow.sample_compare(sShadow, uv, sc.ref);
}

static inline float bsShadowPCF(constant BloodUbo &U, depth2d<float> tShadow, sampler sShadow,
                                float3 worldRelCam, float3 normal, thread const BSFrame &C) {
    if (!C.shadowEnabled) return 1.0f;
    BSShadowCoord sc = bsShadowCoord(U, worldRelCam, normal, C);
    if (!sc.valid) return 1.0f;
    int taps = C.pcfTaps;
    float texel = 1.0f / max(C.shadowRes, 256.0f);
    float radius = (taps > 4) ? 1.75f : 1.0f;
    float vis = 0.0f;
    for (int i = 0; i < 16; ++i) {
        if (i >= taps) break;
        float fi = float(i) + 0.5f;
        float r = sqrt(fi / float(taps));
        float a = fi * BS_GOLDEN_ANGLE;
        float2 off = float2(cos(a), sin(a)) * r * texel * radius;
        vis += bsShadowSampleOffset(tShadow, sShadow, sc, off);
    }
    return vis / float(taps);
}

// Single-tap visibility for volumetric marching (same distortion/bias formula).
static inline float bsShadowSingle(constant BloodUbo &U, depth2d<float> tShadow, sampler sShadow,
                                   float3 worldRelCam, thread const BSFrame &C) {
    if (!C.shadowEnabled) return 1.0f;
    float3 sc = (U.shadowMatrix * float4(worldRelCam, 1.0f)).xyz;
    float factor = mix(1.0f, length(sc.xy), C.distortion);
    sc.xy /= max(factor, 1e-4f);
    sc.z *= 0.25f;
    sc = sc * 0.5f + 0.5f;
    float biasZ = 0.00045f * factor * factor + 0.00025f;
    float ref = sc.z - biasZ;
    if (sc.x <= 0.0f || sc.x >= 1.0f || sc.y <= 0.0f || sc.y >= 1.0f || ref <= 0.0f || ref >= 1.0f) return 1.0f;
    return tShadow.sample_compare(sShadow, sc.xy, ref);
}

// ----------------------------------------------------------------------------
// Exact 5-bit material ID table (matId = (a_LightAndData[2] >> 3u) & 31u)
// ----------------------------------------------------------------------------
struct BSMaterial {
    float roughness;
    float metallic;
    float3 emissive;   // pre-emissiveBoost linear radiance
    float sss;         // subsurface scattering (wrap + back rim)
    float puddle;      // rain puddle strength
    float specScale;   // GGX specular multiplier
    float translucent; // Fresnel/reflection translucency (ice, glass, slime)
    float sparkle;     // snow/sand glints
    float crystalline; // amethyst/prismarine shimmer
    float ripple;      // lava/portal animated emissive
};

static inline uint bsMatId(uint4 lightAndData) {
    return (lightAndData.z >> 3u) & 31u; // exact contract: a_LightAndData[2] bits 3..7
}

static inline BSMaterial bsMaterial(uint matId) {
    BSMaterial m;
    m.roughness = 0.85f; m.metallic = 0.0f; m.emissive = float3(0.0f);
    m.sss = 0.0f; m.puddle = 0.10f; m.specScale = 1.0f; m.translucent = 0.0f;
    m.sparkle = 0.0f; m.crystalline = 0.0f; m.ripple = 0.0f;
    switch (matId) {
        case 0u:  // generic solid terrain
            break;
        case 1u:  // water (normally handled by sodium_water pass)
            m.roughness = 0.06f; m.puddle = 0.90f; m.specScale = 1.5f; m.translucent = 0.35f;
            break;
        case 2u:  // leaves (waving 3D, SSS)
            m.roughness = 0.72f; m.sss = 0.55f; m.puddle = 0.08f;
            break;
        case 3u:  // grass / fern / foliage
            m.roughness = 0.80f; m.sss = 0.50f; m.puddle = 0.08f;
            break;
        case 4u:  // flowers / saplings / double plants
            m.roughness = 0.76f; m.sss = 0.50f; m.puddle = 0.05f;
            break;
        case 5u:  // crops / wheat / sugarcane / bamboo
            m.roughness = 0.76f; m.sss = 0.45f; m.puddle = 0.05f;
            break;
        case 6u:  // vines / hanging plants / lichen
            m.roughness = 0.78f; m.sss = 0.45f; m.puddle = 0.05f;
            break;
        case 7u:  // lava / magma
            m.roughness = 0.42f; m.emissive = float3(2.2f, 0.52f, 0.08f); m.ripple = 1.0f; m.specScale = 0.8f;
            break;
        case 8u:  // torch / lantern / campfire / fire / candle
            m.roughness = 0.55f; m.emissive = float3(2.6f, 1.25f, 0.35f); m.ripple = 0.7f;
            break;
        case 9u:  // glowstone / shroomlight / jack_o_lantern / ochre froglight
            m.roughness = 0.60f; m.emissive = float3(1.7f, 0.95f, 0.38f); m.ripple = 0.15f;
            break;
        case 10u: // sea_lantern / beacon / soul_torch / verdant froglight
            m.roughness = 0.25f; m.emissive = float3(0.45f, 1.45f, 1.65f); m.specScale = 1.2f; m.ripple = 0.2f;
            break;
        case 11u: // glowing ores
            m.roughness = 0.38f; m.metallic = 0.25f; m.emissive = float3(0.85f, 0.75f, 0.42f) * 0.55f; m.sparkle = 0.30f;
            break;
        case 12u: // ice / packed_ice / blue_ice (frosted translucent)
            m.roughness = 0.08f; m.translucent = 0.42f; m.sss = 0.40f; m.specScale = 1.45f; m.sparkle = 0.20f;
            break;
        case 13u: // glass / stained_glass / panes (clear tinted Fresnel)
            m.roughness = 0.05f; m.translucent = 0.55f; m.specScale = 1.55f;
            break;
        case 14u: // nether_portal / end_portal / end_gateway
            m.roughness = 0.30f; m.emissive = float3(1.85f, 0.35f, 2.20f); m.ripple = 1.0f;
            break;
        case 15u: // metals / gems / copper / iron / gold / diamond / netherite / anvil
            m.roughness = 0.22f; m.metallic = 0.85f; m.specScale = 1.55f;
            break;
        case 16u: // sand / red_sand / sandstone
            m.roughness = 0.90f; m.sparkle = 0.25f;
            break;
        case 17u: // grass_block / moss / mycelium / podzol
            m.roughness = 0.92f; m.sss = 0.18f; m.puddle = 0.06f;
            break;
        case 18u: // snow / snow_block / powder_snow
            m.roughness = 0.55f; m.sparkle = 0.40f; m.sss = 0.25f;
            break;
        case 19u: // wood / logs / planks
            m.roughness = 0.78f; m.puddle = 0.45f;
            break;
        case 20u: // stone / deepslate / cobble / brick / basalt (strong puddles)
            m.roughness = 0.82f; m.puddle = 0.95f;
            break;
        case 21u: // kelp / seagrass / sea_pickle / lily_pad (underwater waving)
            m.roughness = 0.48f; m.sss = 0.45f; m.puddle = 0.90f;
            break;
        case 22u: // amethyst / prismarine
            m.roughness = 0.15f; m.crystalline = 0.85f; m.specScale = 1.35f; m.emissive = float3(0.18f, 0.08f, 0.30f);
            break;
        case 23u: // end_stone / obsidian / crying_obsidian / respawn_anchor
            m.roughness = 0.45f; m.emissive = float3(0.22f, 0.08f, 0.38f); m.ripple = 0.25f;
            break;
        case 24u: // netherrack / crimson / warped
            m.roughness = 0.90f;
            break;
        case 25u: // slime / honey (glossy translucent)
            m.roughness = 0.08f; m.translucent = 0.60f; m.sss = 0.50f; m.specScale = 1.40f;
            break;
        case 26u: // redstone_wire / repeater / comparator
            m.roughness = 0.50f; m.emissive = float3(1.5f, 0.12f, 0.08f); m.ripple = 0.5f;
            break;
        case 27u: // sculk / sculk_catalyst / sensor
            m.roughness = 0.65f; m.emissive = float3(0.06f, 0.50f, 0.48f) * 0.55f; m.ripple = 0.3f;
            break;
        case 28u: // end_rod / pearlescent_froglight
            m.roughness = 0.25f; m.emissive = float3(1.6f, 1.3f, 2.0f);
            break;
        case 29u: // wool / carpet
            m.roughness = 0.95f;
            break;
        case 30u: // terracotta / concrete
            m.roughness = 0.62f; m.puddle = 0.55f;
            break;
        default:  // 31 other emissive
            m.roughness = 0.55f; m.emissive = float3(1.0f, 0.8f, 0.5f) * 0.7f;
            break;
    }
    return m;
}

// ----------------------------------------------------------------------------
// Sodium chunk vertex input (attribute layout shared by shadow/g-buffer/water)
//   attribute(0) position (chunk-local), attribute(1) color (biome/block tint),
//   attribute(2) atlas uv, attribute(3) a_LightAndData[4] (uvec4; index 2
//   carries (matId << 3) | ao3), attribute(4) face normal.
// ----------------------------------------------------------------------------
struct BSVertexIn {
    float3 position [[attribute(0)]];
    float4 color [[attribute(1)]];
    float2 uv [[attribute(2)]];
    uint4 lightAndData [[attribute(3)]];
    float3 normal [[attribute(4)]];
};

// Per-vertex waving offset for foliage/water/kelp material IDs.
static inline float3 bsWavingOffset(float3 worldRelCam, float time, uint matId, float wavingEnabled, float rain) {
    if (wavingEnabled <= 0.5f) return float3(0.0f);
    float amp = 0.0f;
    float mode = 0.0f; // 0 = anchored bottom, 1 = 3D leaves, 2 = anchored top
    switch (matId) {
        case 2u: amp = 0.050f; mode = 1.0f; break; // leaves (3D)
        case 3u: amp = 0.100f; mode = 0.0f; break; // grass / fern / foliage
        case 4u: amp = 0.085f; mode = 0.0f; break; // flowers / saplings
        case 5u: amp = 0.090f; mode = 0.0f; break; // crops / wheat / bamboo
        case 6u: amp = 0.065f; mode = 2.0f; break; // vines / hanging plants
        case 21u: amp = 0.130f; mode = 0.0f; break; // kelp / seagrass (underwater)
        case 1u: amp = 0.022f; mode = 0.0f; break; // water surface gentle swell
        case 7u: amp = 0.018f; mode = 1.0f; break; // lava / magma ripple
        default: return float3(0.0f);
    }
    float t = time * (1.25f + rain * 0.55f);
    float2 wp = worldRelCam.xz + float2(worldRelCam.y * 0.37f, -worldRelCam.y * 0.23f);
    float phase = wp.x * 0.73f + wp.y * 0.51f;
    // Gust envelope + two-octave directional sway (no per-vertex trig blowup).
    float gust = 0.55f + 0.45f * sin(t * 0.83f + phase * 0.19f);
    float sway = sin(t * 1.85f + phase) * 0.68f + sin(t * 3.35f + phase * 1.71f + 1.3f) * 0.32f;
    float flutter = sin(t * 5.1f + worldRelCam.y * 2.3f + phase * 2.7f) * 0.35f;
    float2 wind = float2(0.78f, 0.62f);
    float3 off = float3(wind.x, 0.0f, wind.y) * (sway * gust * amp);
    if (mode > 0.5f && mode < 1.5f) {
        // Leaves: 3D independent flutter
        off.x += flutter * amp * 0.55f;
        off.y += sin(t * 2.4f + phase * 1.3f) * amp * 0.42f;
        off.z += cos(t * 2.9f + phase * 1.9f) * amp * 0.45f;
    } else {
        // Anchored: lift slightly with sway, stronger near the tip.
        off.y += abs(sway) * amp * 0.16f;
    }
    off *= (0.65f + 0.35f * bsSat(rain + 0.5f));
    return off;
}

// ----------------------------------------------------------------------------
// Shadow map vertex + alpha-cutout fragment
// ----------------------------------------------------------------------------
struct BSShadowVSOut {
    float4 position [[position]];
    float2 uv [[user(locn0)]];
    float matId [[user(locn1)]];
    float3 worldRelCam [[user(locn2)]];
};

vertex BSShadowVSOut bs_v2_shadow_vs(
    BSVertexIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    constant BSDrawParams &D [[buffer(1)]])
{
    uint matId = bsMatId(in.lightAndData);
    float time = (D.chunkOrigin.w > 0.0f) ? D.chunkOrigin.w : U.cameraPos.w;
    bool zeroU = (U.screenSize.x == 0.0f && U.screenSize.y == 0.0f);
    float waving = zeroU ? 1.0f : U.split.w;
    waving *= (D.flags.x > 0.0f ? D.flags.x : 1.0f);
    float3 worldRelCam = in.position + D.chunkOrigin.xyz;
    worldRelCam += bsWavingOffset(worldRelCam, time, matId, waving, saturate(U.worldState.y));

    float distortion = zeroU ? 0.85f : U.shadowParams2.x;
    float4 clip = U.shadowMatrix * float4(worldRelCam, 1.0f);
    clip.xy = bsDistortShadow(clip.xy / max(clip.w, 1e-4f), distortion) * clip.w;
    clip.z *= 0.25f; // prevent near-plane clipping on tall mountains

    BSShadowVSOut o;
    o.position = clip;
    o.uv = in.uv;
    o.matId = float(matId);
    o.worldRelCam = worldRelCam;
    return o;
}

fragment void bs_v2_shadow_fs(
    BSShadowVSOut in [[stage_in]],
    texture2d<half> tBlockTex [[texture(0)]])
{
    uint matId = uint(round(in.matId));
    bool cutout = (matId == 2u || matId == 3u || matId == 4u || matId == 5u ||
                   matId == 6u || matId == 13u || matId == 21u);
    if (cutout) {
        half4 tex = tBlockTex.sample(bsBlockAtlas, in.uv);
        if (tex.a < 0.1h) discard_fragment();
    }
}

// ----------------------------------------------------------------------------
// G-buffer vertex + MRT fragment
//   color(0): rgb unlit albedo (diffuse * biomeTint), a = 1
//   color(1): rgb worldNormal * 0.5 + 0.5, a = matId / 31
//   color(2): r blocklight, g skylight, b vanillaAO, a = 1 terrain / 0 other
// ----------------------------------------------------------------------------
struct BSGbufferVSOut {
    float4 position [[position]];
    float2 uv [[user(locn0)]];
    float4 color [[user(locn1)]];
    float3 worldNormal [[user(locn2)]];
    float3 worldRelCam [[user(locn3)]];
    float4 lightData [[user(locn4)]];
    float matId [[user(locn5)]];
};

vertex BSGbufferVSOut bs_v2_gbuffer_vs(
    BSVertexIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    constant BSDrawParams &D [[buffer(1)]])
{
    uint matId = bsMatId(in.lightAndData);
    uint ao3 = in.lightAndData.z & 7u;
    float blockL = float(in.lightAndData.x & 0xFu) / 15.0f;
    float skyL = float(in.lightAndData.y & 0xFu) / 15.0f;
    float ao = float(ao3) / 7.0f;

    float time = (D.chunkOrigin.w > 0.0f) ? D.chunkOrigin.w : U.cameraPos.w;
    bool zeroU = (U.screenSize.x == 0.0f && U.screenSize.y == 0.0f);
    float waving = zeroU ? 1.0f : U.split.w;
    waving *= (D.flags.x > 0.0f ? D.flags.x : 1.0f);
    float3 worldRelCam = in.position + D.chunkOrigin.xyz;
    worldRelCam += bsWavingOffset(worldRelCam, time, matId, waving, saturate(U.worldState.y));

    float3 nIn = bsSafeNorm3(in.normal, float3(0.0f, 1.0f, 0.0f));
    float3 nView = (U.gbufferModelView * float4(nIn, 0.0f)).xyz;
    float3 nWorld = (U.gbufferModelViewInverse * float4(nView, 0.0f)).xyz;
    if (dot(nWorld, nWorld) < 1e-8f) nWorld = nIn; // rotation-only inverse fallback
    nWorld = normalize(nWorld);

    float4 viewPos = U.gbufferModelView * float4(worldRelCam, 1.0f);
    float4 clip = U.gbufferProjection * viewPos;
    if (abs(clip.w) < 1e-6f) clip = float4(viewPos.xyz, 1.0f);

    BSGbufferVSOut o;
    o.position = clip;
    o.uv = in.uv;
    o.color = in.color;
    o.worldNormal = nWorld;
    o.worldRelCam = worldRelCam;
    o.lightData = float4(blockL, skyL, ao, float(matId));
    o.matId = float(matId);
    return o;
}

struct BSGbufferOut {
    float4 outAlbedo [[color(0)]];    // colortex0: pure unlit albedo, a = 1
    float4 outNormalMat [[color(1)]]; // colortex1: worldNormal*0.5+0.5, a = matId/31
    float4 outLightData [[color(2)]]; // colortex2: blocklight, skylight, vanillaAO, 1 terrain
};

fragment BSGbufferOut bs_v2_gbuffer_fs(
    BSGbufferVSOut in [[stage_in]],
    texture2d<half> tBlockTex [[texture(0)]])
{
    half4 tex = tBlockTex.sample(bsBlockAtlas, in.uv);
    float3 tint = max(in.color.rgb, float3(0.0f));
    float3 albedo = float3(tex.rgb) * tint; // pure unlit albedo — no vanilla lightmap/fog
    float3 n = bsSafeNorm3(in.worldNormal, float3(0.0f, 1.0f, 0.0f));
    float matId = clamp(round(in.matId), 0.0f, 31.0f);
    BSGbufferOut o;
    o.outAlbedo = float4(albedo, 1.0f);
    o.outNormalMat = float4(n * 0.5f + 0.5f, matId / 31.0f);
    o.outLightData = float4(bsSat(in.lightData.x), bsSat(in.lightData.y), bsSat(in.lightData.z), 1.0f);
    return o;
}

// Single-attachment albedo debug entry (colortex0 only).
fragment float4 bs_v2_gbuffer_albedo_fs(
    BSGbufferVSOut in [[stage_in]],
    texture2d<half> tBlockTex [[texture(0)]])
{
    half4 tex = tBlockTex.sample(bsBlockAtlas, in.uv);
    float3 albedo = float3(tex.rgb) * max(in.color.rgb, float3(0.0f));
    return float4(albedo, 1.0f);
}

// ----------------------------------------------------------------------------
// Water surface vertex + fragment (refraction in uHdrCopy, SSR, Fresnel,
// GGX sun glint, caustics, Beer-Lambert absorption, exact shadow PCF)
// ----------------------------------------------------------------------------
struct BSWaterVSOut {
    float4 position [[position]];
    float2 uv [[user(locn0)]];
    float4 color [[user(locn1)]];
    float3 worldNormal [[user(locn2)]];
    float3 worldRelCam [[user(locn3)]];
    float4 lightData [[user(locn4)]];
    float2 screenUV [[user(locn5)]];
};

vertex BSWaterVSOut bs_v2_water_vs(
    BSVertexIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    constant BSDrawParams &D [[buffer(1)]])
{
    uint matId = bsMatId(in.lightAndData);
    float time = (D.chunkOrigin.w > 0.0f) ? D.chunkOrigin.w : U.cameraPos.w;
    bool zeroU = (U.screenSize.x == 0.0f && U.screenSize.y == 0.0f);
    float waving = zeroU ? 1.0f : U.split.w;
    waving *= (D.flags.x > 0.0f ? D.flags.x : 1.0f);
    float3 worldRelCam = in.position + D.chunkOrigin.xyz;
    worldRelCam += bsWavingOffset(worldRelCam, time, (matId == 0u ? 1u : matId), waving, saturate(U.worldState.y));

    float3 nIn = bsSafeNorm3(in.normal, float3(0.0f, 1.0f, 0.0f));
    float3 nView = (U.gbufferModelView * float4(nIn, 0.0f)).xyz;
    float3 nWorld = (U.gbufferModelViewInverse * float4(nView, 0.0f)).xyz;
    if (dot(nWorld, nWorld) < 1e-8f) nWorld = nIn;

    float4 viewPos = U.gbufferModelView * float4(worldRelCam, 1.0f);
    float4 clip = U.gbufferProjection * viewPos;
    if (abs(clip.w) < 1e-6f) clip = float4(viewPos.xyz, 1.0f);
    float2 suv = clip.xy / max(clip.w, 1e-4f) * 0.5f + 0.5f;

    BSWaterVSOut o;
    o.position = clip;
    o.uv = in.uv;
    o.color = in.color;
    o.worldNormal = normalize(nWorld);
    o.worldRelCam = worldRelCam;
    o.lightData = float4(float(in.lightAndData.x & 0xFu) / 15.0f,
                         float(in.lightAndData.y & 0xFu) / 15.0f,
                         float(in.lightAndData.z & 7u) / 7.0f, float(matId));
    o.screenUV = float2(suv.x, 1.0f - suv.y);
    return o;
}

// Procedural animated water normal (noise texture + analytic ripples).
static inline float3 bsWaterNormal(float2 wp, float time, float rain, thread const BSFrame &C,
                                   texture2d<half> tNoise) {
    thread const BSPalette &P = C.pal;
    float waveSpeed = P.ws.x > 0.0f ? P.ws.x : 1.0f;
    float waveAmp = P.ws.y > 0.0f ? P.ws.y : 0.55f;
    float t = time * waveSpeed;
    float2 nuv1 = wp * 0.11f + float2(t * 0.035f, t * 0.022f);
    float2 nuv2 = wp * 0.37f + float2(-t * 0.061f, t * 0.047f);
    half4 n1 = tNoise.sample(bsRepeatLinear, nuv1);
    half4 n2 = tNoise.sample(bsRepeatLinear, nuv2);
    float2 grad = (float2(n1.r, n1.g) - 0.5f) * 0.55f + (float2(n2.b, n2.a) - 0.5f) * 0.30f;
    // Analytic capillary waves
    float2 w1 = float2(sin(wp.x * 0.9f + t * 1.7f), cos(wp.y * 1.1f - t * 1.4f)) * 0.12f;
    float2 w2 = float2(sin((wp.x + wp.y) * 2.1f - t * 2.6f), cos((wp.x - wp.y) * 2.4f + t * 2.2f)) * 0.06f;
    grad += (w1 + w2) * (1.0f + rain * 0.4f);
    grad *= waveAmp;
    return normalize(float3(-grad.x, 1.0f, -grad.y));
}

static inline float3 bsUnderwaterCaustics(float2 wp, float time, thread const BSFrame &C) {
    float t = time * 0.85f;
    float2 p = wp * 0.72f;
    float v = sin(p.x * 1.7f + t * 1.1f + sin(p.y * 1.3f - t * 0.7f) * 1.6f)
            * sin(p.y * 1.9f - t * 0.9f + sin(p.x * 1.1f + t * 0.6f) * 1.5f);
    float c = pow(saturate(v * 0.5f + 0.5f), 3.2f);
    float v2 = sin(p.x * 3.1f - t * 1.7f + sin(p.y * 2.3f + t * 0.5f) * 1.4f)
             * sin(p.y * 2.7f + t * 1.3f + sin(p.x * 2.1f - t * 0.8f) * 1.2f);
    c += pow(saturate(v2 * 0.5f + 0.5f), 5.0f) * 0.5f;
    return float3(c * 0.75f);
}

fragment float4 bs_v2_water_fs(
    BSWaterVSOut in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    constant BSDrawParams &D [[buffer(1)]],
    texture2d<half> tBlockTex [[texture(0)]],
    depth2d<float> tDepth1 [[texture(4)]],
    texture2d<half> tHdrCopy [[texture(5)]],
    depth2d<float> tShadowTex [[texture(6)]],
    texture2d<half> tNoise [[texture(7)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    thread const BSPalette &P = C.pal;
    float2 uv = clamp(in.screenUV, float2(0.001f), float2(0.999f));
    float rawD = tDepth1.sample(bsNearestClamp, uv);
    float sceneLin = bsLinearizeDepth(rawD, C);
    float fragRaw = in.position.z;
    float surfaceLin = bsLinearizeDepth(fragRaw, C);
    float time = C.time;

    float3 worldRelCam = in.worldRelCam;
    float3 worldPos = worldRelCam + C.camPos;
    float3 V = normalize(-worldRelCam);
    float3 Ng = bsSafeNorm3(in.worldNormal, float3(0.0f, 1.0f, 0.0f));
    if (dot(Ng, V) < 0.0f) Ng = -Ng;

    // Animated normal from noise atlas + analytic capillary waves.
    float3 Nw = bsWaterNormal(worldPos.xz, time, C.rain, C, tNoise);
    float3 N = normalize(mix(Ng, normalize(Ng + float3(Nw.x, 0.0f, Nw.z)), 0.85f));
    if (dot(N, V) < 0.0f) N = reflect(N, Ng);

    // Fresnel (Schlick, F0 = 0.02, water fresnel scaler from style[1].w)
    float fresnelScale = P.ws.w > 0.0f ? P.ws.w : 0.78f;
    float NdotV = saturate(dot(N, V));
    float F = saturate(0.02f + fresnelScale * pow(1.0f - NdotV, 5.0f));

    // ---- Refraction in lit opaque HDR copy (with depth rejection) ----
    float thickness = max(surfaceLin - sceneLin, 0.0f);
    float2 refrUV = uv + N.xz * float2(0.045f, -0.045f) * saturate(thickness * 0.25f + 0.15f) / max(1.0f, surfaceLin * 0.08f);
    refrUV = clamp(refrUV, float2(0.002f), float2(0.998f));
    float refrRaw = tDepth1.sample(bsNearestClamp, refrUV);
    float refrLin = bsLinearizeDepth(refrRaw, C);
    if (refrLin < surfaceLin - 0.02f) { // refracted ray hits something in front of water: reject
        refrUV = uv;
        refrLin = sceneLin;
    }
    half3 refrH = tHdrCopy.sample(samp, refrUV).rgb;
    float3 refracted = float3(refrH);
    float pathLen = max(refrLin - surfaceLin, 0.05f);

    // Beer-Lambert water column absorption + in-scatter
    float clarity = P.wClarity > 0.0f ? P.wClarity : 0.68f;
    float3 absorb = float3(0.42f, 0.14f, 0.09f) * (1.0f - clarity * 0.65f);
    float3 transmittance = exp(-absorb * pathLen);
    float3 scatterCol = mix(P.wDeep, P.wShallow, exp(-pathLen * 0.08f));
    float3 waterCol = refracted * transmittance + scatterCol * (1.0f - transmittance) * 0.85f;

    // ---- Underwater caustics on the lit seabed behind the surface ----
    float shadowVis = bsShadowPCF(U, tShadowTex, bsShadowSampler, worldRelCam, Ng, C);
    float causticAmt = P.ws.z > 0.0f ? P.ws.z : 0.65f;
    float3 caustics = bsUnderwaterCaustics(worldPos.xz, time, C);
    float3 sunRad = (C.isDay > 0.5f ? P.sunCol * P.sunI : P.moonCol * P.moonI) * (1.0f - C.thunder * 0.45f);
    waterCol += refracted * caustics * causticAmt * shadowVis * saturate(sunRad) * 0.55f * exp(-pathLen * 0.12f);
    waterCol += P.wShallow * caustics * causticAmt * 0.10f * exp(-pathLen * 0.05f);

    // ---- Reflection: analytic sky + SSR trace in HDR copy ----
    float3 R = reflect(-V, N);
    R.y = abs(R.y) + 0.015f;
    R = normalize(R);
    float3 skyRefl = bsSkyReflect(R, C, true);

    float3 ssrCol = float3(0.0f);
    float ssrHit = 0.0f;
    int ssrSteps = C.ssrSteps;
    if (ssrSteps > 0) {
        // Project reflected ray through view/projection and march against opaque depth.
        float3 vStart = (U.gbufferModelView * float4(worldRelCam, 1.0f)).xyz;
        float3 vDir = (U.gbufferModelView * float4(R, 0.0f)).xyz;
        float stepLen = 0.35f + surfaceLin * 0.015f;
        float3 vp = vStart + vDir * 0.12f;
        for (int i = 0; i < 64; ++i) {
            if (i >= ssrSteps) break;
            vp += vDir * stepLen;
            float4 clip = U.gbufferProjection * float4(vp, 1.0f);
            if (clip.w <= 1e-4f) break;
            float2 ndc = clip.xy / clip.w;
            float2 suv = float2(ndc.x * 0.5f + 0.5f, 0.5f - ndc.y * 0.5f);
            if (suv.x < 0.002f || suv.x > 0.998f || suv.y < 0.002f || suv.y > 0.998f) break;
            float rayDepth = clip.w;
            float d1 = tDepth1.sample(bsNearestClamp, suv);
            float lin1 = bsLinearizeDepth(d1, C);
            float diff = lin1 - rayDepth;
            if (diff > -0.15f && diff < stepLen * 2.2f + 0.3f) {
                // Fade reflections from screen edges
                float2 edge = smoothstep(0.0f, 0.08f, suv) * smoothstep(0.0f, 0.08f, 1.0f - suv);
                ssrHit = saturate(edge.x * edge.y) * saturate(1.0f - float(i) / float(max(ssrSteps, 1)) * 0.35f);
                ssrCol = float3(tHdrCopy.sample(samp, suv).rgb);
                break;
            }
            stepLen *= 1.12f;
        }
    }
    float3 reflection = mix(skyRefl, ssrCol, ssrHit * 0.75f);

    // ---- GGX sun/moon glint (exact shadow PCF + distortion) ----
    float3 L = C.lightDir;
    float3 H = normalize(L + V);
    float NdotL = saturate(dot(N, L));
    float NdotH = saturate(dot(N, H));
    float VdotH = saturate(dot(V, H));
    float rough = 0.035f + C.rain * 0.03f;
    float a2 = rough * rough * rough * rough;
    float dDen = NdotH * NdotH * (a2 - 1.0f) + 1.0f;
    float Dggx = a2 / max(BS_PI * dDen * dDen, 1e-5f);
    float Fspec = 0.02f + 0.98f * pow(1.0f - VdotH, 5.0f);
    float3 glint = sunRad * (Dggx * Fspec * NdotL * shadowVis * 0.22f);

    // Combine: Fresnel reflection over refracted water body + glint
    float3 hdr = mix(waterCol, reflection, F * saturate(P.wReflect > 0.0f ? P.wReflect : 0.62f) * 0.88f);
    hdr += glint;

    // Underwater camera view: tint + fade with distance
    if (C.eyeWater > 0.5f) {
        float depthFade = saturate(surfaceLin / max(C.farP * 0.25f, 1.0f));
        hdr = mix(hdr, P.wDeep * 0.9f + hdr * 0.18f, 0.35f + depthFade * 0.25f);
        hdr += P.wShallow * caustics * causticAmt * 0.25f;
    }

    // Distance fog (same height-fog family as deferred)
    float fogDens = (P.fogDens > 0.0f ? P.fogDens : 0.42f) * 0.0072f * (1.0f + 0.55f * C.rain);
    float fogStart = (P.fogStart > 0.0f ? P.fogStart : 0.18f) * C.farP * 0.85f;
    float fogX = pow(max(sceneLin - fogStart, 0.0f) * fogDens, 1.35f);
    float worldY = C.camPos.y + worldRelCam.y;
    float hk = 0.04f + (P.ss.z > 0.0f ? P.ss.z : 0.35f) * 0.11f;
    float hD = exp(-max(worldY + 2.0f, 0.0f) * hk);
    fogX += hD * 0.55f * (1.0f - exp(-sceneLin * 0.02f));
    float fogAmt = bsSat(1.0f - exp(-fogX));
    if (fogAmt > 0.0005f) {
        float cosF = saturate(dot(normalize(-worldRelCam), L));
        float cf4 = pow(cosF, 4.0f);
        float3 fogC = mix(P.fogCol, P.skyHor, 0.26f) + sunRad * cf4 * 0.18f;
        fogC = mix(fogC, C.fogRain, C.rain * 0.45f);
        hdr = mix(hdr, fogC, fogAmt);
    }

    return float4(bsFinite(hdr), 1.0f);
}

// ----------------------------------------------------------------------------
// Deferred lighting fragment
//   inputs : 0 colortex0 albedo, 1 colortex1 normal+matId, 2 colortex2 light/AO,
//            3 depth0, 6 shadowtex0 (compare LEQUAL), 7 noise, 8 todAtlas
//   output : hdrTex.rgb linear HDR lit scene, .a = rawDepth
// ----------------------------------------------------------------------------
static inline float bsSSAO(constant BloodUbo &U, float2 uv, float lin, int2 pix,
                           thread const BSFrame &C, depth2d<float> tDepth0) {
    if (C.pal.aoStr <= 0.001f) return 1.0f;
    int taps = C.ssaoTaps;
    float rot = bsIgn(float2(pix)) * BS_TWO_PI;
    float acc = 0.0f;
    for (int i = 0; i < 16; ++i) {
        if (i >= taps) break;
        float fi = float(i);
        float ang = fi * BS_GOLDEN_ANGLE + rot;
        float r = 4.0f * (0.35f + 0.65f * fract(fi * 0.618033f + 0.17f));
        float2 off = float2(cos(ang), sin(ang)) * r * C.invRes;
        float2 s = clamp(uv + off, float2(0.002f), float2(0.998f));
        float ds = bsLinearizeDepth(tDepth0.sample(bsNearestClamp, s), C);
        float diff = lin - ds;
        float w = smoothstep(0.02f, 0.25f, diff) * (1.0f - smoothstep(0.5f, 2.5f, diff));
        acc += w;
    }
    acc /= float(taps);
    return clamp(1.0f - acc * C.pal.aoStr * 1.45f, 0.25f, 1.0f);
}

static inline float3 bsHeightFog(float3 col, float dist, float3 worldRelCam, float3 worldRay,
                                 float3 lightCol, thread const BSFrame &C) {
    thread const BSPalette &P = C.pal;
    float fogDens = (P.fogDens > 0.001f ? P.fogDens : 0.42f) * 0.0072f * (1.0f + 0.55f * C.rain);
    float fstart = (P.fogStart > 0.0f ? P.fogStart : 0.18f) * C.farP * 0.85f;
    float x = max(dist - fstart, 0.0f) * fogDens;
    float fogX = pow(x, 1.35f);
    float worldY = C.camPos.y + worldRelCam.y;
    float hk = 0.04f + (P.ss.z > 0.0f ? P.ss.z : 0.35f) * 0.11f;
    float hD = exp(-max(worldY + 2.0f, 0.0f) * hk);
    fogX += hD * (0.20f + 0.75f * (P.ss.z > 0.0f ? P.ss.z : 0.35f)) * (1.0f - exp(-dist * 0.020f)) * 0.85f;
    float fogAmt = bsSat(1.0f - exp(-fogX));
    if (fogAmt <= 0.0005f) return col;
    float cosF = saturate(dot(worldRay, C.lightDir));
    float cf2 = cosF * cosF;
    float cf4 = cf2 * cf2;
    float cf16 = cf4 * cf4; cf16 *= cf16;
    float3 fogC = mix(P.fogCol, P.skyHor, 0.28f) * (0.74f + 0.16f * bsSat(P.ambBoost));
    fogC += lightCol * (cf4 * 0.22f + cf16 * 0.28f) * (1.0f - 0.55f * C.rain) * 0.85f;
    fogC *= 1.0f - 0.16f * bsSat(C.rain + C.thunder * 0.5f);
    fogC = mix(fogC, C.fogRain, C.rainStrength * 0.35f);
    return mix(col, fogC, fogAmt);
}

static inline float3 bsMaterialEmissive(uint matId, float3 worldPos, float time, float3 baseEmissive) {
    thread const float t = time;
    float3 em = baseEmissive;
    if (matId == 7u) { // lava / magma ripple
        float rip = 0.78f + 0.22f * sin((worldPos.x + worldPos.z) * 1.8f + t * 0.9f)
                              * sin(worldPos.y * 2.3f - t * 0.7f);
        em *= rip;
        em = mix(em, float3(2.4f, 0.85f, 0.16f), 0.28f * saturate(rip));
    } else if (matId == 8u) { // fire / torch flicker
        float flick = 0.86f + 0.14f * sin(t * 11.0f + worldPos.x * 7.0f) * sin(t * 7.3f + worldPos.z * 5.0f);
        em *= flick;
    } else if (matId == 14u) { // nether/end portal swirl
        float sw = 0.5f + 0.5f * sin(worldPos.x * 2.5f + worldPos.y * 1.7f + t * 2.2f)
                               * sin(worldPos.z * 2.1f - t * 1.7f);
        float sw2 = 0.5f + 0.5f * sin(worldPos.x * 5.3f - worldPos.z * 4.1f + t * 3.1f);
        em *= (0.65f + 0.65f * sw);
        em = mix(em, float3(1.2f, 0.30f, 2.4f), sw2 * 0.25f);
    } else if (matId == 26u) { // redstone pulse
        em *= 0.8f + 0.2f * sin(t * 3.0f + worldPos.x * 4.0f + worldPos.z * 2.0f);
    } else if (matId == 27u) { // sculk slow pulse
        em *= 0.75f + 0.25f * sin(t * 1.3f + worldPos.x * 0.8f + worldPos.z * 0.6f);
    } else if (matId == 23u) { // crying obsidian drip shimmer
        em *= 0.7f + 0.3f * sin(t * 1.7f + worldPos.y * 2.1f);
    } else if (matId == 9u || matId == 10u) {
        em *= 0.94f + 0.06f * sin(t * 2.1f + worldPos.x + worldPos.z);
    }
    return em;
}

fragment float4 bs_v2_deferred_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tColortex0 [[texture(0)]],
    texture2d<half> tColortex1 [[texture(1)]],
    texture2d<half> tColortex2 [[texture(2)]],
    depth2d<float> tDepth0 [[texture(3)]],
    depth2d<float> tShadowTex [[texture(6)]],
    texture2d<half> tNoise [[texture(7)]],
    texture2d<half> tTodAtlas [[texture(8)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    thread const BSPalette &P = C.pal;
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    int2 pix = int2(in.position.xy);

    float rawD = tDepth0.sample(bsNearestClamp, uv);
    half4 albH = tColortex0.sample(samp, uv);
    half4 nrmH = tColortex1.sample(samp, uv);
    half4 lgtH = tColortex2.sample(samp, uv);

    float3 albedo = max(float3(albH.rgb), float3(0.0f));
    float terrainFlag = float(lgtH.a);
    bool isSky = (rawD <= 1e-5f) || (rawD >= 0.9999f) ||
                 (terrainFlag < 0.5f && dot(albedo, albedo) < 1e-10f &&
                  dot(float3(nrmH.rgb) - float3(0.5f, 1.0f, 0.5f), float3(nrmH.rgb) - float3(0.5f, 1.0f, 0.5f)) < 1e-4f);

    if (isSky) {
        float3 rd = bsRayDirWorld(U, uv, C);
        float3 col = bsSkyBase(rd, C);
        float4 cl = bsClouds(rd, C);
        col = mix(col, cl.rgb, cl.a);

        // Subtle tod atlas horizon tint (time-of-day x, elevation y).
        if (!C.zeroUbo) {
            half3 tod = tTodAtlas.sample(bsLinearClamp, float2(fract(C.worldTime), clamp(0.55f - rd.y * 0.30f, 0.0f, 1.0f))).rgb;
            if (dot(float3(tod), float3(tod)) > 0.002f) {
                col = mix(col, col * (1.0f + float3(tod) * 0.22f), pow(1.0f - max(rd.y, 0.0f), 4.0f) * 0.5f);
            }
        }

        // Horizon haze + rain veil
        float haze = pow(1.0f - max(rd.y, 0.0f), 9.0f) * (P.fogDens > 0.0f ? P.fogDens : 0.42f) * 0.35f;
        col = mix(col, P.fogCol, bsSat(haze));
        if (C.rain > 0.01f) col = mix(col, C.fogRain * 0.7f, C.rain * 0.18f * (1.0f - max(rd.y, 0.0f)));
        if (C.eyeWater > 0.5f) {
            col = mix(col, P.wDeep * 0.9f + P.wShallow * 0.25f, 0.45f);
        }
        return float4(bsFinite(col), rawD);
    }

    // ---- Terrain / entity g-buffer shading ----
    float matIdF = round(float(nrmH.a) * 31.0f);
    uint matId = uint(clamp(matIdF, 0.0f, 31.0f));
    BSMaterial M = bsMaterial(matId);

    float3 nEnc = float3(nrmH.rgb);
    float3 N = nEnc * 2.0f - 1.0f;
    N = bsSafeNorm3(N, float3(0.0f, 1.0f, 0.0f));
    float blockL = bsSat(float(lgtH.r));
    float skyL = bsSat(float(lgtH.g));
    float vAO = bsSat(float(lgtH.b));

    float lin = bsLinearizeDepth(rawD, C);
    float3 worldRelCam = bsReconstructWorldRel(U, uv, rawD, C);
    float3 worldPos = worldRelCam + C.camPos;
    float3 V = bsSafeNorm3(-worldRelCam, float3(0.0f, 0.0f, 1.0f));
    float3 L = C.lightDir;
    float3 lightCol = (C.isDay > 0.5f ? P.sunCol * P.sunI : P.moonCol * P.moonI) * (1.0f - C.thunder * 0.45f);

    // Surface assessment
    float wet = bsSat(max(C.rain, C.wetness));
    float shadowVis = bsShadowPCF(U, tShadowTex, bsShadowSampler, worldRelCam, N, C);

    // Custom normals for rippled / wet materials
    float3 Ns = N;
    if (matId == 7u) { // gentle lava ripple normal
        float2 rp = worldPos.xz * 0.8f;
        float2 rg = float2(sin(rp.x + C.time * 0.8f) + sin(rp.y * 1.3f - C.time * 0.6f),
                           cos(rp.y * 0.9f - C.time * 0.7f)) * 0.06f;
        Ns = normalize(N + float3(rg.x, 0.0f, rg.y));
    }

    // SSAO (depth-based) * vanilla AO from colortex2.b
    float ssao = bsSSAO(U, uv, lin, pix, C, tDepth0);
    float ao = saturate(1.0f - (1.0f - vAO) * 0.85f) * ssao;

    // ---- Direct sunlight / moonlight (Lambert + GGX) ----
    float NdotL = max(dot(Ns, L), 0.0f);
    float NdotV = max(dot(Ns, V), 1e-4f);
    float3 H = normalize(L + V);
    float NdotH = saturate(dot(Ns, H));
    float VdotH = saturate(dot(V, H));
    float rough = clamp(M.roughness * (1.0f - wet * 0.25f), 0.03f, 1.0f);
    float a = rough * rough;
    float a2 = a * a;
    float dDen = NdotH * NdotH * (a2 - 1.0f) + 1.0f;
    float D = a2 / max(BS_PI * dDen * dDen, 1e-5f);
    float k = (rough + 1.0f) * (rough + 1.0f) / 8.0f;
    float G = (NdotL / (NdotL * (1.0f - k) + k + 1e-5f)) * (NdotV / (NdotV * (1.0f - k) + k + 1e-5f));
    float3 F0 = mix(float3(0.04f), albedo, M.metallic);
    float3 F = F0 + (1.0f - F0) * pow(1.0f - VdotH, 5.0f);
    float specScale = M.specScale * (1.0f + wet * 0.35f);
    float3 spec = (D * G * F) / max(4.0f * NdotV, 1e-4f) * NdotL * lightCol * shadowVis * specScale * 0.55f;
    float3 diffuse = albedo * (1.0f - M.metallic) * NdotL * lightCol * shadowVis;

    // ---- Subsurface scattering (wrap diffuse + backlit rim) ----
    float sssAmt = M.sss * C.sssStrength;
    float3 sss = float3(0.0f);
    if (sssAmt > 0.001f) {
        float wrap = saturate((dot(Ns, L) + 0.45f) / 1.45f);
        sss += albedo * lightCol * shadowVis * wrap * sssAmt * 0.55f;
        float back = pow(saturate(dot(V, -L)), 3.0f);
        sss += albedo * lightCol * back * sssAmt * 0.35f * (0.4f + 0.6f * saturate(skyL + 0.3f));
    }

    // ---- Ambient hemisphere + sky visibility + tod tint ----
    float hemi = Ns.y * 0.5f + 0.5f;
    float skyVis = saturate(skyL * 0.85f + C.eyeSkyLight * 0.15f);
    float3 ambSky = P.ambSky;
    float3 ambGround = P.ambGround;
    if (!C.zeroUbo) {
        half3 tod = tTodAtlas.sample(bsLinearClamp, float2(fract(C.worldTime), clamp(0.55f - Ns.y * 0.30f, 0.0f, 1.0f))).rgb;
        if (dot(float3(tod), float3(tod)) > 0.002f) {
            ambSky *= mix(float3(1.0f), float3(tod) * 1.35f, 0.18f);
        }
    }
    float3 amb = mix(ambGround, ambSky, hemi) * (0.35f + 0.65f * skyVis) *
                 (1.0f + bsSat(P.ambBoost) * 0.10f) * (1.0f + C.nightVision * 1.5f);
    float3 col = diffuse + spec + sss;
    col += albedo * (1.0f - M.metallic * 0.75f) * amb * ao;

    // Metallic / smooth environment reflection
    if (M.metallic > 0.02f || M.translucent > 0.02f || wet > 0.02f) {
        float3 R = reflect(-V, Ns);
        R.y = abs(R.y) + 0.02f;
        float3 env = bsSkyReflect(normalize(R), C, hemi > 0.15f);
        float envF = pow(1.0f - NdotV, 5.0f);
        float3 Fenv = F0 + (max(float3(1.0f - rough), F0) - F0) * envF;
        float reflAmt = M.metallic * 0.75f + M.translucent * 0.35f * (0.4f + envF) + wet * 0.10f * M.puddle;
        col += env * Fenv * ao * saturate(reflAmt);
    }

    // ---- Block light (torch / lantern / held light) ----
    float bl = saturate(blockL + C.eyeBlockLight);
    float3 torch = P.torchCol * pow(bl, 1.35f) * (1.10f + (P.ms.z > 0.0f ? P.ms.z : 0.25f)) * (1.0f + C.heldLight * 0.6f);
    col += albedo * torch * (0.55f + 0.45f * hemi) * ao;
    // Warm blocklight specular sheen on smooth surfaces
    col += torch * (F0 * 0.25f) * pow(bl, 2.0f) * ao * M.specScale;

    // ---- Emissive materials (exact 5-bit table) ----
    float3 emissive = bsMaterialEmissive(matId, worldPos, C.time, M.emissive) * P.emissive;
    if (dot(emissive, emissive) > 1e-6f) {
        // Emissive glows ignore shading but keep a little AO for grounding
        col = max(col, float3(0.0f)) * 0.35f + emissive * (0.85f + 0.15f * ao);
        if (matId == 14u) {
            // Portal adds swirling magenta/violet core over dark obsidian frame
            col += emissive * 0.35f;
        }
    }

    // ---- Rain puddles + wet sheen (strong on stone, terracotta, wood, metals) ----
    if (M.puddle > 0.01f && wet > 0.01f) {
        float pn = bsVnoise(worldPos.xz * 0.55f) * 0.65f + bsVnoise(worldPos.xz * 1.7f + 4.1f) * 0.35f;
        float puddle = smoothstep(0.58f - wet * 0.20f, 0.74f - wet * 0.08f, pn) * wet * M.puddle;
        // Wet darkening & sheen
        float3 wetCol = col * (1.0f - 0.18f * wet * (1.0f - puddle * 0.5f));
        if (puddle > 0.02f) {
            // Raindrop ripple normal (noise-assisted, animated)
            float2 ruv = worldPos.xz * 1.6f + float2(C.time * 0.17f, -C.time * 0.11f);
            half4 rn = tNoise.sample(bsRepeatLinear, ruv);
            float2 rip = (float2(rn.r, rn.g) - 0.5f) * 0.24f * C.rain;
            float3 Np = normalize(mix(N, float3(rip.x, 1.0f, rip.y), 0.35f));
            float3 R = reflect(-V, Np);
            R.y = abs(R.y) + 0.03f;
            float3 refl = bsSkyReflect(normalize(R), C, true);
            float NdotVp = saturate(dot(Np, V));
            float Fp = 0.02f + 0.98f * pow(1.0f - NdotVp, 5.0f);
            float3 puddleCol = refl * mix(0.08f, 1.0f, Fp) * (1.0f - 0.35f * rough);
            // Shadowed puddles lose direct sky glint slightly
            puddleCol += spec * 0.6f;
            wetCol = mix(wetCol * (1.0f - 0.25f * wet), puddleCol, puddle * 0.72f);
        }
        col = wetCol;
    }

    // ---- Sparkles (snow / sand / ores) ----
    if (M.sparkle > 0.001f) {
        float sp = bsHash21(floor(worldPos.xz * 28.0f + worldPos.y * 17.0f));
        float glint = smoothstep(0.982f, 1.0f, sp) * pow(saturate(dot(reflect(-V, Ns), L)), 8.0f) * shadowVis;
        col += (lightCol * glint * 3.2f + amb * glint * 0.6f) * M.sparkle;
    }

    // ---- Crystalline shimmer (amethyst / prismarine) ----
    if (M.crystalline > 0.001f) {
        float3 prism = 0.5f + 0.5f * cos(BS_TWO_PI * (dot(Ns, V) * 2.0f + float3(0.0f, 0.33f, 0.67f)) + C.time * 0.45f);
        col += prism * M.crystalline * (0.06f + 0.10f * skyVis) * (0.5f + 0.5f * ao);
        col += prism * M.crystalline * lightCol * NdotL * shadowVis * 0.25f;
    }

    // ---- Translucent Fresnel rim (ice, glass, slime) ----
    if (M.translucent > 0.001f) {
        float rim = pow(1.0f - NdotV, 3.0f);
        col += amb * M.translucent * rim * 0.30f;
        col += lightCol * M.translucent * rim * NdotL * shadowVis * 0.18f;
    }

    // ---- Underwater camera tint ----
    if (C.eyeWater > 0.5f) {
        float3 wc = mix(P.wShallow, P.wDeep, 0.30f) * 0.85f + ambSky * 0.18f;
        float f = 1.0f - exp(-lin * 0.075f);
        col = mix(col * float3(0.55f, 0.86f, 0.96f) * 0.88f + wc * 0.10f, wc * 1.05f, bsSat(f));
    } else {
        col = bsHeightFog(col, lin, worldRelCam, -V, lightCol, C);
    }

    // Night vision lift + subtle filmic headroom clamp
    col *= (1.0f + C.nightVision * 0.35f * (0.4f + 0.6f * skyVis));
    return float4(bsFinite(col), rawD);
}

// ----------------------------------------------------------------------------
// Composite pass: real shadow-mapped volumetric light shafts, sun glow rays,
// underwater medium absorption and HDR preservation (alpha = rawDepth).
//   inputs: 0 uHdr, 3 uDepth0, 4 uDepth1, 6 uShadowTex, 7 uNoise, 8 uTodAtlas
// ----------------------------------------------------------------------------
fragment float4 bs_v2_composite_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tHdr [[texture(0)]],
    depth2d<float> tDepth0 [[texture(3)]],
    depth2d<float> tDepth1 [[texture(4)]],
    depth2d<float> tShadowTex [[texture(6)]],
    texture2d<half> tNoise [[texture(7)]],
    texture2d<half> tTodAtlas [[texture(8)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    thread const BSPalette &P = C.pal;
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    half4 hdr = tHdr.sample(samp, uv);
    float3 col = max(float3(hdr.rgb), float3(0.0f));
    float rawD = float(hdr.a);
    if (rawD <= 1e-5f) {
        float d0 = tDepth0.sample(bsNearestClamp, uv);
        if (d0 > 1e-5f) rawD = d0;
        else rawD = 1.0f; // zeroed bench texture -> sky
    }
    bool isSky = (rawD >= 0.9999f) || (rawD <= 1e-5f);
    float lin = bsLinearizeDepth(rawD, C);
    if (lin >= C.farP * 0.998f) isSky = true;

    float3 worldRelCam;
    float3 rd;
    float dist;
    if (isSky) {
        rd = bsRayDirWorld(U, uv, C);
        dist = C.farP;
        worldRelCam = rd * min(C.shadowDist, 256.0f);
    } else {
        worldRelCam = bsReconstructWorldRel(U, uv, rawD, C);
        dist = max(length(worldRelCam), 1e-4f);
        rd = worldRelCam / dist;
    }

    float3 lightCol = (C.isDay > 0.5f ? P.sunCol * P.sunI : P.moonCol * P.moonI) * (1.0f - C.thunder * 0.45f);
    float godrayI = P.fb.w > 0.0f ? P.fb.w : 0.45f;

    if (C.eyeWater > 0.5f) {
        // Underwater medium: tDepth1 supplies opaque distance for column thickness.
        float d1 = bsLinearizeDepth(tDepth1.sample(bsNearestClamp, uv), C);
        float column = max(d1 - lin, 0.0f);
        float3 absorb = exp(-float3(0.42f, 0.14f, 0.09f) * (dist * 0.022f + column * 0.035f));
        float3 body = mix(P.wDeep, P.wShallow, 0.32f);
        col = col * absorb + body * (1.0f - absorb.g) * 0.55f;
        // Shallow caustic glow near the surface
        if (!isSky) {
            half3 nz = tNoise.sample(bsRepeatLinear, uv * 3.0f + float2(C.time * 0.02f, -C.time * 0.015f)).rgb;
            col += P.wShallow * float(nz.g) * 0.05f * exp(-lin * 0.06f);
        }
    } else {
        // Height fog/haze (thin atmospheric pass on top of deferred's fog)
        if (!isSky) {
            col = bsHeightFog(col, lin, worldRelCam, rd, lightCol, C);
        } else {
            float haze = pow(1.0f - max(rd.y, 0.0f), 9.0f) * P.fogDens * 0.35f;
            col = mix(col, P.fogCol, bsSat(haze));
            if (!C.zeroUbo) {
                half3 tod = tTodAtlas.sample(bsLinearClamp, float2(fract(C.worldTime), 0.92f)).rgb;
                if (dot(float3(tod), float3(tod)) > 0.002f) {
                    col *= 1.0f + float3(tod) * 0.08f;
                }
            }
        }

        // ---- Real volumetric shadow-mapped godrays ----
        if (C.shadowEnabled && godrayI > 0.002f) {
            int steps = C.godraySteps;
            float marchDist = min(isSky ? C.shadowDist * 0.85f : dist, C.shadowDist);
            if (marchDist > 0.5f) {
                float stepLen = marchDist / float(steps);
                float jitter = bsIgn(float2(in.position.xy)) * 0.9f + 0.05f;
                float acc = 0.0f;
                for (int i = 0; i < 32; ++i) {
                    if (i >= steps) break;
                    float t = (float(i) + jitter) * stepLen;
                    float3 wp = rd * t;
                    acc += bsShadowSingle(U, tShadowTex, bsShadowSampler, wp, C);
                }
                acc /= float(steps);
                float cosT = saturate(dot(rd, C.lightDir));
                float phase = 0.35f + 0.65f * pow(cosT, 6.0f);
                float density = (0.004f + 0.012f * max(P.fogDens, 0.2f)) * (1.0f + C.rain * 0.8f);
                float3 shaft = lightCol * acc * phase * marchDist * density * godrayI * 0.9f;
                col += shaft * (isSky ? 0.35f : 1.0f);
            }
        }

        // ---- Analytic sun glow + noise wind-shafts (always available, cheap) ----
        if (C.sunVis > 0.02f && godrayI > 0.002f) {
            float2 sdiff = (uv - C.sunUV) * float2(C.aspect, 1.0f);
            float sdist = length(sdiff);
            float glowW = exp(-sdist * 1.45f) * 0.34f + exp(-sdist * 3.6f) * 0.38f + exp(-sdist * 8.5f) * 0.28f;
            half n1 = tNoise.sample(bsRepeatLinear, float2(uv.x * 1.25f + uv.y * 0.35f, uv.y * 0.42f + C.time * 0.010f)).g;
            half n2 = tNoise.sample(bsRepeatLinear, float2(uv.x * 0.55f + 0.2f, uv.y * 1.1f - C.time * 0.008f)).g;
            float rays = glowW * (0.48f + 0.42f * float(n1) + 0.36f * float(n2)) * C.sunVis;
            float3 glowCol = lightCol * 0.42f + P.sunCol * P.sunI * float3(1.05f, 0.80f, 0.48f) * 0.16f;
            col += rays * glowCol * godrayI * 0.42f * (isSky ? 1.0f : 0.65f);
        }
    }

    return float4(bsFinite(col), rawD);
}

// ----------------------------------------------------------------------------
// Bloom downsample: 13-tap Jimenez filter in half precision with soft-knee
// bright pass on the first pass (extra[23] convention documented in header).
//   inputs: 0 uHdr
// ----------------------------------------------------------------------------
static inline half3 bsBrightPassH(half3 c, half thr) {
    c = max(c, half3(0.0h));
    half br = max(c.r, max(c.g, c.b));
    half knee = max(thr * 0.5h, 0.05h);
    half soft = clamp(br - thr + knee, 0.0h, 2.0h * knee);
    soft = soft * soft / (4.0h * knee + 1e-4h);
    half contrib = max(soft, br - thr) / max(br, 1e-4h);
    return c * contrib;
}

static inline half3 bsBloomTap(texture2d<half> tHdr, sampler samp, float2 uv, float2 offset,
                               bool first, half thr) {
    half3 c = tHdr.sample(samp, clamp(uv + offset, float2(0.0f), float2(1.0f))).rgb;
    if (first) c = bsBrightPassH(c, thr);
    return max(c, half3(0.0h));
}

fragment float4 bs_v2_bloom_down_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tHdr [[texture(0)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    float4 bp = U.extra[23];
    bool haveTexel = (bp.y > 0.0f && bp.z > 0.0f);
    // First pass: explicit bp.x >= 0.5, or zeroed bp block. Second pass: bp.x == 0 with texels.
    bool second = haveTexel && (bp.x < 0.5f);
    bool first = !second;
    float2 texel = haveTexel ? bp.yz : C.invRes;
    half thr = half(bp.w > 0.0f ? bp.w : (C.pal.fb.y > 0.0f ? C.pal.fb.y : 0.92f));

    // Group taps around center (weights sum to 1.0 over the 13 taps).
    half3 a = bsBloomTap(tHdr, samp, uv, float2(-2.0f, -2.0f) * texel, first, thr);
    half3 b = bsBloomTap(tHdr, samp, uv, float2( 0.0f, -2.0f) * texel, first, thr);
    half3 c = bsBloomTap(tHdr, samp, uv, float2( 2.0f, -2.0f) * texel, first, thr);
    half3 d = bsBloomTap(tHdr, samp, uv, float2(-2.0f,  0.0f) * texel, first, thr);
    half3 e = bsBloomTap(tHdr, samp, uv, float2( 0.0f,  0.0f) * texel, first, thr);
    half3 f = bsBloomTap(tHdr, samp, uv, float2( 2.0f,  0.0f) * texel, first, thr);
    half3 g = bsBloomTap(tHdr, samp, uv, float2(-2.0f,  2.0f) * texel, first, thr);
    half3 h = bsBloomTap(tHdr, samp, uv, float2( 0.0f,  2.0f) * texel, first, thr);
    half3 i = bsBloomTap(tHdr, samp, uv, float2( 2.0f,  2.0f) * texel, first, thr);
    half3 j = bsBloomTap(tHdr, samp, uv, float2(-1.0f, -1.0f) * texel, first, thr);
    half3 k = bsBloomTap(tHdr, samp, uv, float2( 1.0f, -1.0f) * texel, first, thr);
    half3 l = bsBloomTap(tHdr, samp, uv, float2(-1.0f,  1.0f) * texel, first, thr);
    half3 m = bsBloomTap(tHdr, samp, uv, float2( 1.0f,  1.0f) * texel, first, thr);

    half3 col = e * 0.125h
              + (a + c + g + i) * 0.03125h
              + (b + d + f + h) * 0.0625h
              + (j + k + l + m) * 0.125h;
    // Firefly suppression: energy clamp to HDR bloom ceiling.
    col = min(max(col, half3(0.0h)), half3(32.0h));
    return float4(float3(col), 1.0f);
}

// ----------------------------------------------------------------------------
// Bloom upsample: 9-tap tent filter in half precision (source = texture 4).
// ----------------------------------------------------------------------------
fragment float4 bs_v2_bloom_up_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tBloom [[texture(4)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    float4 bp = U.extra[23];
    float2 texel = (bp.y > 0.0f && bp.z > 0.0f) ? bp.yz * 2.0f : (C.invRes * 4.0f);
    half3 center = tBloom.sample(samp, uv).rgb * 4.0h;
    half3 edges = tBloom.sample(samp, clamp(uv + float2( texel.x, 0.0f), 0.0f, 1.0f)).rgb
                + tBloom.sample(samp, clamp(uv + float2(-texel.x, 0.0f), 0.0f, 1.0f)).rgb
                + tBloom.sample(samp, clamp(uv + float2(0.0f,  texel.y), 0.0f, 1.0f)).rgb
                + tBloom.sample(samp, clamp(uv + float2(0.0f, -texel.y), 0.0f, 1.0f)).rgb;
    half3 corners = tBloom.sample(samp, clamp(uv + float2( texel.x,  texel.y), 0.0f, 1.0f)).rgb
                  + tBloom.sample(samp, clamp(uv + float2(-texel.x,  texel.y), 0.0f, 1.0f)).rgb
                  + tBloom.sample(samp, clamp(uv + float2( texel.x, -texel.y), 0.0f, 1.0f)).rgb
                  + tBloom.sample(samp, clamp(uv + float2(-texel.x, -texel.y), 0.0f, 1.0f)).rgb;
    half3 blur = (center + edges * 2.0h + corners) * (1.0h / 16.0h);
    blur = min(max(blur, half3(0.0h)), half3(32.0h));
    return float4(float3(blur), 1.0f);
}

// ----------------------------------------------------------------------------
// Final post-process: transitions (6 modes, identical v1 semantics), split
// screen A/B, tilt-shift DOF, chromatic aberration, CAS/FXAA, bloom combine,
// analytic tonemaps or 16^3 grade LUT, grade, cel bands, vignette, sRGB.
//   inputs: 0 uHdr, 4 uBloom, 7 uNoise, 9 uGradeAtlas
// ----------------------------------------------------------------------------
struct BSTransInfo {
    float mask;
    float rim;
    float s;
    float x;
    float2 dir;
};

static inline BSTransInfo bsComputeTrans(float2 uv, float rawDepth, thread const BSFrame &C,
                                         texture2d<half> tNoise) {
    BSTransInfo ti;
    ti.mask = 1.0f; ti.rim = 0.0f; ti.s = 1.0f; ti.x = 4.0f; ti.dir = float2(0.0f, 1.0f);
    if (C.transProgress >= 0.999f) return ti;
    float p = clamp(C.transProgress, 0.0f, 1.0f);
    int mode = C.transMode;
    float rw = clamp(C.rimWidth, 0.004f, 0.5f);
    float2 radDir = bsSafeNorm2(uv - 0.5f, float2(0.0f, 1.0f));
    bool useFront = true;
    float s = 0.0f;
    float band = 1.0f;
    float2 dir = radDir;
    if (mode == 0) {
        useFront = false;
        ti.mask = step(0.5f, p);
        ti.s = (p - 0.5f) * 2.0f;
        ti.x = ti.s / max(rw, 1e-3f);
        ti.rim = exp(-ti.x * ti.x * 2.0f);
        ti.dir = radDir;
    } else if (mode == 1) {
        float wd;
        if (rawDepth >= 0.99985f || rawDepth <= 1e-5f) {
            wd = 1.0e4f;
        } else {
            wd = bsLinearizeDepth(rawDepth, C); // view-space range (radial front)
        }
        float maxR = max(C.maxRadius, 8.0f);
        float d = sqrt(clamp(wd / maxR, 0.0f, 1.0f));
        band = rw * 1.5f;
        float R = p * (1.0f + 2.0f * band) - band;
        s = d - R;
        dir = radDir;
    } else if (mode == 2) {
        half4 h1 = tNoise.sample(bsRepeatLinear, uv * float2(1.15f, 0.72f) + float2(C.time * 0.021f, -C.time * 0.013f));
        half4 h2 = tNoise.sample(bsRepeatLinear, uv * float2(2.7f, 1.85f) + float2(-C.time * 0.031f, C.time * 0.017f));
        float d = uv.x * 0.72f + (1.0f - uv.y) * 0.28f + (float(h1.g) - 0.5f) * 0.46f + (float(h2.r) - 0.5f) * 0.10f;
        float thr = mix(-0.38f, 1.38f, p);
        band = rw * 0.55f;
        s = d - thr;
        dir = float2(0.932f, -0.362f);
    } else if (mode == 3) {
        float2 q = (uv - 0.5f) * float2(C.aspect, 1.0f);
        float r = length(q);
        float rMax = 0.5f * length(float2(C.aspect, 1.0f));
        band = rw * rMax * 0.5f;
        float R = p * (rMax + 2.0f * band) - band;
        s = r - R;
        dir = r > 1e-4f ? q / r : radDir;
    } else if (mode == 4) {
        half4 w1 = tNoise.sample(bsRepeatLinear, uv * 2.3f + float2(0.13f, 0.57f) + C.time * 0.006f);
        half4 w2 = tNoise.sample(bsRepeatLinear, uv * 5.1f + float2(0.41f, 0.19f) - C.time * 0.004f);
        float n = bsSat(float(w1.b) * 0.55f + float(w2.g) * 0.28f + float(w2.b) * 0.17f);
        float thr = mix(-0.20f, 1.20f, p);
        band = rw * 0.42f;
        s = n - thr;
        dir = bsSafeNorm2(float2(float(w1.r), float(w1.g)) - 0.5f, float2(0.0f, 1.0f));
    } else {
        useFront = false;
        ti.mask = smoothstep(0.0f, 1.0f, p);
        ti.s = p - 0.5f;
        ti.x = 4.0f;
        ti.rim = 0.0f;
        ti.dir = radDir;
    }
    if (useFront) {
        ti.s = s;
        ti.x = s / max(band, 1e-4f);
        ti.rim = exp(-ti.x * ti.x * 1.7f);
        ti.mask = 1.0f - smoothstep(-band, band, s);
        ti.dir = dir;
    }
    return ti;
}

// Soft shoulder compresses HDR into [0, 1] LUT input domain.
static inline float3 bsSoftShoulder(float3 c) {
    c = max(c, float3(0.0f));
    float3 over = max(c - 0.85f, float3(0.0f));
    return min(c, float3(0.85f)) + 0.15f * (1.0f - exp(-over / 0.15f));
}

// 16^3 LUT stacked as 16 rows per pack in uGradeAtlas (256x512, 32 packs).
static inline half3 bsSampleLUT(texture2d<half> tGrade, float row, half3 c) {
    const float rows = 32.0f;
    float cb = clamp(float(c.b), 0.0f, 1.0f) * 15.0f;
    float b0 = floor(cb);
    float bf = cb - b0;
    float b1 = min(b0 + 1.0f, 15.0f);
    float xr = clamp(float(c.r), 0.0f, 1.0f) * 15.0f;
    float yg = clamp(float(c.g), 0.0f, 1.0f) * 15.0f;
    float v = (row * 16.0f + yg + 0.5f) / (rows * 16.0f);
    float u0 = (b0 * 16.0f + xr + 0.5f) / 256.0f;
    float u1 = (b1 * 16.0f + xr + 0.5f) / 256.0f;
    half3 g0 = tGrade.sample(bsLinearClamp, float2(u0, v)).rgb;
    half3 g1 = tGrade.sample(bsLinearClamp, float2(u1, v)).rgb;
    return mix(g0, g1, half(bf));
}

static inline half3 bsLinToSrgbH(half3 c) {
    c = clamp(c, half3(0.0h), half3(1.0h));
    half3 lo = c * 12.92h;
    half3 hi = 1.055h * pow(c, half3(1.0h / 2.4h)) - 0.055h;
    return mix(lo, hi, step(half3(0.0031308h), c));
}

static inline half3 bsApplyGradeH(half3 c, float4 grad, float celBands) {
    half l = dot(c, half3(0.2126h, 0.7152h, 0.0722h));
    c = mix(half3(l), c, half(grad.y));
    half mx = max(c.r, max(c.g, c.b));
    half mn = min(c.r, min(c.g, c.b));
    half satv = mx - mn;
    half l2 = dot(c, half3(0.2126h, 0.7152h, 0.0722h));
    c = mix(half3(l2), c, 1.0h + half(grad.z) * (1.0h - satv) * 0.55h);
    c = (c - half3(0.5h)) * half(grad.x) + half3(0.5h);
    if (celBands > 0.5f) {
        half bands = half(clamp(celBands, 2.0f, 12.0f));
        half3 q = floor(clamp(c, half3(0.0h), half3(1.0h)) * bands + half3(0.5h)) / bands;
        c = mix(c, q, half(0.72f));
    }
    return c;
}

static inline float3 bsTonemap(float3 c, int mode) {
    c = max(c, float3(0.0f));
    if (mode == 0) return bsSat3(c); // vanilla
    if (mode == 1) return bsSat3((c / (1.0f + c)) * 1.08f); // reinhard
    if (mode == 2) { // ACES Narkowicz
        float3 x = c * 1.05f;
        return bsSat3((x * (2.51f * x + 0.03f)) / (x * (2.43f * x + 0.59f) + 0.14f));
    }
    if (mode == 3) { // agx-like
        float3 x = c * 1.02f;
        float3 t = bsSat3((x * (2.51f * x + 0.03f)) / (x * (2.43f * x + 0.59f) + 0.14f));
        float l = bsLuma(t);
        t = mix(float3(l), t, 0.86f);
        return bsSat3(t * 0.97f + 0.018f);
    }
    if (mode == 4) { // Hejl-Burgess-Dawson filmic
        float3 x = max(c - 0.004f, float3(0.0f));
        return bsSat3((x * (6.2f * x + 0.5f)) / (x * (6.2f * x + 1.7f) + 0.06f));
    }
    // mode 5: Uncharted 2 filmic
    const float A = 0.15f, B = 0.50f, Cc = 0.10f, D = 0.20f, E = 0.02f, F = 0.30f;
    float3 x = max(c, float3(0.0f));
    float3 v = ((x * (A * x + Cc) + D * E) / (x * (B * x + D) + F)) - E / F;
    float w = 11.2f;
    float wv = ((w * (A * w + Cc) + D * E) / (w * (B * w + D) + F)) - E / F;
    return bsSat3(v / wv);
}

struct BSLook {
    float idx;
    float4 fb;    // exposure, bloomThresh, bloomIntensity, godrayIntensity
    float4 grad;  // contrast, saturation, vibrance, vignette
    float4 style; // celBands, tiltShift, blocklightBounce, tonemapMode
    float tilt;
};

static inline BSLook bsMakeLook(thread const BSFrame &C, bool prev) {
    BSLook L;
    if (prev) {
        L.idx = float(C.prevPackIdx);
        L.fb = C.prevPal.fb;
        L.grad = C.prevPal.grad;
        L.style = C.prevPal.ms;
        L.tilt = C.prevPal.ms.y;
    } else {
        L.idx = float(C.packIdx);
        L.fb = C.pal.fb;
        L.grad = C.pal.grad;
        L.style = C.pal.ms;
        L.tilt = C.pal.ms.y;
    }
    return L;
}

static inline half3 bsSampleSceneH(texture2d<half> tHdr, sampler samp, float2 uv,
                                   float ca, float tilt, thread const BSFrame &C) {
    float2 d = (uv - 0.5f) * float2(C.aspect, 1.0f);
    float caAmt = dot(d, d) * ca;
    float2 caOff = (uv - 0.5f) * caAmt;
    float blurR = bsSat(tilt) * smoothstep(0.16f, 0.46f, abs(uv.y - 0.5f)) * 0.0105f;
    if (blurR > 0.0004f) {
        half3 acc = half3(0.0h);
        for (int i = 0; i < 8; ++i) {
            float fi = float(i);
            float ang = fi * BS_GOLDEN_ANGLE + 0.4f;
            float rr = blurR * (0.5f + 0.5f * fract(fi * 0.618f));
            float2 o = float2(cos(ang), sin(ang)) * rr;
            acc += tHdr.sample(samp, clamp(uv + o, 0.001f, 0.999f)).rgb;
        }
        half3 col = acc * 0.125h;
        if (caAmt > 1e-5f) {
            col.r = tHdr.sample(samp, clamp(uv + caOff, 0.001f, 0.999f)).r;
            col.b = tHdr.sample(samp, clamp(uv - caOff, 0.001f, 0.999f)).b;
        }
        return col;
    }
    if (caAmt > 1e-5f) {
        half3 col;
        col.r = tHdr.sample(samp, clamp(uv + caOff, 0.001f, 0.999f)).r;
        col.g = tHdr.sample(samp, clamp(uv, 0.001f, 0.999f)).g;
        col.b = tHdr.sample(samp, clamp(uv - caOff, 0.001f, 0.999f)).b;
        return col;
    }
    return tHdr.sample(samp, clamp(uv, 0.001f, 0.999f)).rgb;
}

static inline half3 bsRcasH(texture2d<half> tHdr, sampler samp, float2 uv, float2 px,
                            half3 col, half strength) {
    half3 n = tHdr.sample(samp, clamp(uv + float2(0.0f, -px.y), 0.002f, 0.998f)).rgb;
    half3 s = tHdr.sample(samp, clamp(uv + float2(0.0f,  px.y), 0.002f, 0.998f)).rgb;
    half3 w = tHdr.sample(samp, clamp(uv + float2(-px.x, 0.0f), 0.002f, 0.998f)).rgb;
    half3 e = tHdr.sample(samp, clamp(uv + float2( px.x, 0.0f), 0.002f, 0.998f)).rgb;
    half3 sharp = col * 4.0h - (n + s + w + e);
    half damp = 1.0h - clamp(abs(dot(sharp, half3(0.333h))) * 4.0h, 0.0h, 1.0h);
    return max(col + sharp * strength * damp, half3(0.0h));
}

static inline half3 bsFxaaH(texture2d<half> tHdr, sampler samp, float2 uv, float2 px, half3 col) {
    half3 wL = tHdr.sample(samp, clamp(uv + float2(-px.x, 0.0f), 0.002f, 0.998f)).rgb;
    half3 wR = tHdr.sample(samp, clamp(uv + float2( px.x, 0.0f), 0.002f, 0.998f)).rgb;
    half lM = dot(col, half3(0.299h, 0.587h, 0.114h));
    half lL = dot(wL, half3(0.299h, 0.587h, 0.114h));
    half lR = dot(wR, half3(0.299h, 0.587h, 0.114h));
    half contrast = max(lL, lR) - min(lL, lR);
    half edge = smoothstep(0.04h, 0.22h, contrast) * (1.0h - smoothstep(0.0h, 0.08h, abs(lM - (lL + lR) * 0.5h)));
    half3 blend = (col * 2.0h + wL + wR) * 0.25h;
    return mix(col, blend, edge * 0.45h);
}

static inline float3 bsApplyLook(thread const BSLook &L, float3 scene, float3 bloomCol, float3 rimAdd,
                                 float2 uv, thread const BSFrame &C, texture2d<half> tGrade) {
    if (L.idx < 0.5f) return bsSat3(scene); // vanilla slot passthrough
    float3 c = max(scene, float3(0.0f)) + max(rimAdd, float3(0.0f));
    c += bloomCol * max(L.fb.z, 0.0f);
    float cel = C.celOverride > 0.5f ? C.celOverride : L.style.x;
    float3 outCol;
    if (C.tonemapOverride >= 0.0f) {
        int mode = int(clamp(floor(C.tonemapOverride + 0.5f), 0.0f, 5.0f));
        c *= max(L.fb.x, 0.0f);
        c = bsTonemap(c, mode);
        half3 g = bsApplyGradeH(half3(c), L.grad, cel);
        outCol = float3(bsLinToSrgbH(g));
    } else {
        // Grade LUT: scene-referred [0,1] input, soft-shoulder compression, sRGB encode.
        c = bsSoftShoulder(c);
        half3 lc = bsSampleLUT(tGrade, floor(L.idx + 0.5f), clamp(half3(c), half3(0.0h), half3(1.0h)));
        outCol = float3(bsLinToSrgbH(lc));
    }
    float2 vc = uv - 0.5f;
    float vig = bsSat(1.0f - max(L.grad.w, 0.0f) * dot(vc, vc) * 1.9f);
    return bsSat3(outCol * vig);
}

static inline float3 bsSplitDivider(float3 col, float2 uv, thread const BSFrame &C) {
    float invW = C.invRes.x > 1e-6f ? C.invRes.x : 1.0f;
    float pxDist = abs(uv.x - C.splitX) / invW;
    float core = 1.0f - smoothstep(0.35f, 1.05f, pxDist);
    float glow = exp(-pxDist * pxDist * 0.040f);
    float3 glowC = C.transRim * C.rimGlow + float3(0.52f, 0.84f, 1.0f) * 0.65f;
    col = mix(col, float3(1.0f), core * 0.96f);
    col += glowC * glow * (1.0f - core) * 0.42f;
    return col;
}

fragment float4 bs_v2_final_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tHdr [[texture(0)]],
    texture2d<half> tBloom [[texture(4)]],
    texture2d<half> tNoise [[texture(7)]],
    texture2d<half> tGradeAtlas [[texture(9)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    float2 px = C.invRes;
    float rawDepth = float(tHdr.sample(samp, uv).a);
    float3 bloomCol = float3(tBloom.sample(samp, clamp(uv, float2(0.001f), float2(0.999f))).rgb);

    float caIdle = bsSat(C.chroma) * 0.004f;
    bool transActive = (C.transProgress < 0.999f);
    bool splitActive = (C.splitX >= 0.0f && C.splitX <= 1.0f);
    float3 col;

    if (transActive) {
        BSTransInfo ti = bsComputeTrans(uv, rawDepth, C, tNoise);
        BSLook LA = bsMakeLook(C, true);
        BSLook LB = bsMakeLook(C, false);
        float rimGlow = ti.rim * C.rimGlow;
        float rippleAmt = (0.010f + 0.026f * bsSat(C.chroma)) * ti.rim * (0.35f + 0.65f * bsSat(C.rimGlow));
        float2 rip = ti.dir * (sin(ti.x * 6.0f - C.time * 9.0f) * rippleAmt);
        float2 suv = clamp(uv + rip, 0.0f, 1.0f);
        float tilt = C.tiltOverride >= 0.0f ? C.tiltOverride : LB.tilt;
        float shimmer = 1.0f + rimGlow * (1.5f + 1.0f * sin(ti.x * 4.0f + C.time * 5.0f));
        float caAmt = (0.0012f + 0.0035f * bsSat(C.chroma)) * max(shimmer, 0.0f);
        half3 sceneH = bsSampleSceneH(tHdr, samp, suv, caAmt, tilt, C);
        float3 scene = float3(sceneH);
        float3 rimAdd = C.transRim * (rimGlow * 0.80f);
        float3 colA = bsApplyLook(LA, scene, bloomCol, rimAdd, uv, C, tGradeAtlas);
        float3 colB = bsApplyLook(LB, scene, bloomCol, rimAdd, uv, C, tGradeAtlas);
        col = mix(colA, colB, bsSat(ti.mask));
    } else if (splitActive) {
        bool left = uv.x < C.splitX;
        if (left && C.splitPack < 0.5) {
            col = bsSat3(float3(bsSampleSceneH(tHdr, samp, uv, caIdle, 0.0f, C)));
        } else {
            BSLook L = bsMakeLook(C, left);
            float tilt = C.tiltOverride >= 0.0f ? C.tiltOverride : L.tilt;
            half3 sceneH = bsSampleSceneH(tHdr, samp, uv, caIdle, tilt, C);
            col = bsApplyLook(L, float3(sceneH), bloomCol, float3(0.0f), uv, C, tGradeAtlas);
        }
        col = bsSplitDivider(col, uv, C);
    } else {
        BSLook L = bsMakeLook(C, false);
        float tilt = C.tiltOverride >= 0.0f ? C.tiltOverride : L.tilt;
        half3 sceneH = bsSampleSceneH(tHdr, samp, uv, caIdle, tilt, C);
        if (C.profile >= 2) {
            half strength = (C.profile == 2) ? 0.10h : 0.16h;
            sceneH = bsRcasH(tHdr, samp, uv, px, sceneH, strength);
        }
        if (C.profile >= 3 && C.fxaaEnabled) {
            sceneH = bsFxaaH(tHdr, samp, uv, px, sceneH);
        }
        col = bsApplyLook(L, float3(sceneH), bloomCol, float3(0.0f), uv, C, tGradeAtlas);
    }
    return float4(bsSat3(col), 1.0f);
}

// ----------------------------------------------------------------------------
// Flash final (profile 0 / turbo): single-pass half-precision display path.
//   inputs: 0 uColor, 7 uNoise, 9 uGradeAtlas
// ----------------------------------------------------------------------------
static inline half3 bsFlashLook(thread const BSLook &L, half3 sceneH, half3 rimH,
                                thread const BSFrame &C, texture2d<half> tGrade,
                                bool useLut, float2 uv) {
    if (L.idx < 0.5f) return clamp(sceneH, half3(0.0h), half3(1.0h));
    half3 c = max(sceneH, half3(0.0h)) + max(rimH, half3(0.0h));
    half cel = half(C.celOverride > 0.5f ? C.celOverride : L.style.x);
    half3 outCol;
    if (!useLut) {
        c *= half(max(L.fb.x, 0.0f));
        // ACES fit in half (display hot path)
        c = saturate((c * (2.51h * c + 0.03h)) / (c * (2.43h * c + 0.59h) + 0.14h));
        c = bsApplyGradeH(c, L.grad, float(cel));
        outCol = bsLinToSrgbH(c);
    } else {
        float3 scF = bsSoftShoulder(float3(c));
        half3 lc = bsSampleLUT(tGrade, floor(L.idx + 0.5f), clamp(half3(scF), half3(0.0h), half3(1.0h)));
        outCol = bsLinToSrgbH(lc);
    }
    float2 vc = uv - 0.5f;
    half vig = half(bsSat(1.0f - max(L.grad.w, 0.0f) * dot(vc, vc) * 1.9f));
    return clamp(outCol * vig, half3(0.0h), half3(1.0h));
}

fragment float4 bs_v2_flash_final_fs(
    BSFSIn in [[stage_in]],
    constant BloodUbo &U [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    texture2d<half> tNoise [[texture(7)]],
    texture2d<half> tGradeAtlas [[texture(9)]],
    sampler samp [[sampler(0)]])
{
    BSFrame C = bsMakeFrame(U);
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    half4 rawH = tColor.sample(samp, uv);
    float rawDepth = float(rawH.a);
    half3 sceneH = rawH.rgb;
    bool useLut = C.tonemapOverride < 0.0f;
    float caIdle = bsSat(C.chroma) * 0.004f;
    bool transActive = (C.transProgress < 0.999f);
    bool splitActive = (C.splitX >= 0.0f && C.splitX <= 1.0f);
    half3 colH;

    if (transActive) {
        BSTransInfo ti = bsComputeTrans(uv, rawDepth, C, tNoise);
        BSLook LA = bsMakeLook(C, true);
        BSLook LB = bsMakeLook(C, false);
        float rimGlow = ti.rim * C.rimGlow;
        float rippleAmt = (0.010f + 0.026f * bsSat(C.chroma)) * ti.rim * (0.35f + 0.65f * bsSat(C.rimGlow));
        float2 suv = clamp(uv + ti.dir * (sin(ti.x * 6.0f - C.time * 9.0f) * rippleAmt), 0.0f, 1.0f);
        half3 scH = tColor.sample(samp, suv).rgb;
        half shimmer = half(1.0f + rimGlow * (1.5f + 1.0f * sin(ti.x * 4.0f + C.time * 5.0f)));
        float caAmt = (0.0012f + 0.0035f * bsSat(C.chroma)) * max(float(shimmer), 0.0f);
        if (caAmt > 1e-5f) {
            float2 d = (uv - 0.5f) * float2(C.aspect, 1.0f);
            float2 caOff = (uv - 0.5f) * dot(d, d) * caAmt;
            scH.r = tColor.sample(samp, clamp(suv + caOff, 0.001f, 0.999f)).r;
            scH.b = tColor.sample(samp, clamp(suv - caOff, 0.001f, 0.999f)).b;
        }
        half3 rimH = half3(C.transRim * (rimGlow * 0.80f));
        half3 colA = bsFlashLook(LA, scH, rimH, C, tGradeAtlas, useLut, uv);
        half3 colB = bsFlashLook(LB, scH, rimH, C, tGradeAtlas, useLut, uv);
        colH = mix(colA, colB, half(bsSat(ti.mask)));
    } else if (splitActive) {
        bool left = uv.x < C.splitX;
        if (left && C.splitPack < 0.5) {
            colH = clamp(sceneH, half3(0.0h), half3(1.0h));
        } else {
            BSLook L = bsMakeLook(C, left);
            colH = bsFlashLook(L, sceneH, half3(0.0h), C, tGradeAtlas, useLut, uv);
        }
        float3 col = bsSplitDivider(float3(colH), uv, C);
        colH = half3(bsSat3(col));
    } else {
        BSLook L = bsMakeLook(C, false);
        if (caIdle > 1e-5f) {
            float2 d = (uv - 0.5f) * float2(C.aspect, 1.0f);
            float2 caOff = (uv - 0.5f) * dot(d, d) * caIdle;
            sceneH.r = tColor.sample(samp, clamp(uv + caOff, 0.001f, 0.999f)).r;
            sceneH.b = tColor.sample(samp, clamp(uv - caOff, 0.001f, 0.999f)).b;
        }
        colH = bsFlashLook(L, sceneH, half3(0.0h), C, tGradeAtlas, useLut, uv);
    }
    return float4(float3(clamp(colH, half3(0.0h), half3(1.0h))), 1.0f);
}

// ----------------------------------------------------------------------------
// Compact metal_bench ABI fragment (self-contained: buffer(0)=256B clear/unused,
// texture(0)=color, texture(1)=depth, texture(2)=lut, sampler(0)). Useful for
// GPU-side verification of the half-precision display path with tools/metal_bench.
// ----------------------------------------------------------------------------
fragment float4 bs_v2_bench_final_fs(
    BSFSIn in [[stage_in]],
    constant float4 *benchU [[buffer(0)]],
    texture2d<half> tColor [[texture(0)]],
    depth2d<float> tDepth [[texture(1)]],
    texture2d<half> tLut [[texture(2)]],
    sampler samp [[sampler(0)]])
{
    float2 uv = clamp(in.uv, float2(0.0f), float2(1.0f));
    // Only the first 256 bytes (16 lanes) are touched — safe with metal_bench's buffer.
    float screenX = benchU[0].x > 0.5f ? benchU[0].x : 1280.0f;
    float screenY = benchU[0].y > 0.5f ? benchU[0].y : 832.0f;
    half3 sceneH = tColor.sample(samp, uv).rgb;
    float rawD = tDepth.sample(bsNearestClamp, clamp(uv, float2(0.001f), float2(0.999f)));
    half3 lutH = tLut.sample(samp, float2(saturate(dot(float3(sceneH), float3(0.2126f, 0.7152f, 0.0722f))), 0.5f)).rgb;
    // half exposure + ACES + LUT + sRGB + vignette (display hot path benchmark)
    half3 c = max(sceneH, half3(0.0h)) * 1.08h;
    c = saturate((c * (2.51h * c + 0.03h)) / (c * (2.43h * c + 0.59h) + 0.14h));
    if (max(max(lutH.r, lutH.g), lutH.b) > 0.0015h) c = mix(c, lutH, 0.4h);
    c = bsApplyGradeH(c, float4(1.06f, 1.12f, 0.18f, 0.16f), 0.0f);
    float2 vc = uv - 0.5f;
    half vig = half(bsSat(1.0f - 0.16f * dot(vc, vc) * 1.9f));
    c = clamp(bsLinToSrgbH(c) * vig, half3(0.0h), half3(1.0h));
    // Keep screen/depth lanes live so the compiler preserves the ABI reads.
    float meta = screenX * 0.0f + screenY * 0.0f + rawD * 0.0f;
    return float4(float3(c) + meta, 1.0f);
}