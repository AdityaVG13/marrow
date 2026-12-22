#version 410 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 full-res HDR finishing pass.
// Clean-room implementation matching docs/specs/parity-bsl.md §§5.5, 8.7, 9.1-9.7:
//   underwater distortion + 4-tap diagonal contrast-gated sub-pixel AA (non-sky, matching
//   BSL's default FXAA/TAA edge softening) + underwater fog + volumetric light shafts (exact
//   BSL falloff & analytical 7-step expectation + gated radial occlusion) + exact-weight
//   0.20 un-thresholded 12-tap Vogel bloom veil (720p-scaled r=1.5..81px, post-VL) + 6-level
//   Karis Kawase uBloom + exact vignette (1.06) + exact BSLTonemap (4.0x + symmetric
//   white-path matrices) + exact GetLensFlare (all 21 primitives) + gamma 1/2.2 + grain.

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

// Fixed sampler units (bound by BloodstreamV2Pipeline V3_FULLSCREEN_SAMPLERS)
uniform sampler2D uHdr;          // unit 0 (linear HDR scene, R11F_G11F_B10F, CLAMP_TO_EDGE)
uniform sampler2D uBloom;        // unit 4 (6-level Karis Kawase bloom sum)
uniform sampler2D uNoise;        // unit 7
uniform sampler2D uSkyClouds;    // unit 8
uniform sampler2D uOpaqueHdr;    // unit 9
uniform sampler2D uOpaqueDepth;  // unit 10
uniform sampler2D uPackNoise;    // unit 11 (BSL 512x512 RGBA noise.png)

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView;          // offset 0   (64B)
    mat4 gbufferModelViewInverse;   // offset 64  (64B)
    mat4 gbufferProjection;         // offset 128 (64B)
    mat4 gbufferProjectionInverse;  // offset 192 (64B)
    mat4 shadowModelView;           // offset 256 (64B)
    mat4 shadowProjection;          // offset 320 (64B)
    mat4 shadowMatrix;              // offset 384 (64B)
    mat4 shadowMatrixInverse;       // offset 448 (64B)

    vec4 cameraPos;                 // offset 512 (16B)  (x, y, z, timeSeconds)
    vec4 prevCameraPos;             // offset 528 (16B)  (x, y, z, frameTimeSec)
    vec4 screenSize;                // offset 544 (16B)  (w, h, 1/w, 1/h)
    vec4 clipPlanes;                // offset 560 (16B)  (near, far, aspect, frameCounter)
    vec4 sunDirWorld;               // offset 576 (16B)  (dir.xyz, sunElevation)
    vec4 shadowLightDirWorld;       // offset 592 (16B)  (dir.xyz, isDay 0..1)
    vec4 sunScreen;                 // offset 608 (16B)  (u, v, vis 0..1, sunAngleRad)
    vec4 worldState;                // offset 624 (16B)  (worldTime01, rainStrength, wetness, dimension 0/-1/1)
    vec4 playerState;               // offset 640 (16B)  (eyeInWater, nightVision, thunder, heldLight 0..1)
    vec4 shadowParams;              // offset 656 (16B)  (res, dist, pcfTaps, enabled 0/1)
    vec4 shadowParams2;             // offset 672 (16B)  (distortion, normalBias, godraySteps, ssaoTaps)
    vec4 ctrl;                      // offset 688 (16B)  (packIdx, prevPackIdx, profile 0..4, bloodMode 0=off/1=on)
    vec4 split;                     // offset 704 (16B)  (splitX -1=off, splitPack, ssrSteps, wavingEnabled 0/1)
    vec4 trans;                     // offset 720 (16B)  (progress 0..1, mode 0..5, maxRadius, rimWidth)
    vec4 transRim;                  // offset 736 (16B)  (rimR, rimG, rimB, rimGlow)
    vec4 fx;                        // offset 752 (16B)  (chromaRipple, celOverride, tiltOverride, tonemapOverride)

    vec4 frame[16];                 // offset 768  (256B)
    vec4 prevFrame[16];             // offset 1024 (256B)
    vec4 style[4];                  // offset 1280 (64B)
    vec4 prevStyle[4];              // offset 1344 (64B)
    vec4 extra[24];                 // offset 1408 (384B)
};

const float PI            = 3.14159265358979;
const float TAU           = 6.28318530717959;
const float BEDROCK_LEVEL = -64.0;
const float HDR_MAX       = 48.0;

const vec2 SUN_ROT_DATA   = vec2(0.766044443119, 0.642787609686);
const vec3 LIGHT_MORNING  = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3 LIGHT_DAY      = vec3(196.0, 220.0, 255.0) * (1.40 / 255.0);
const vec3 LIGHT_EVENING  = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec4 WATER_COL_SQRT = vec4(vec3(64.0, 160.0, 255.0) / 255.0, 1.0) * 0.35;
const vec4 WATER_COL      = WATER_COL_SQRT * WATER_COL_SQRT;
const vec3 WEATHER_RAIN   = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);
const vec3 WATER_TINT_VL  = vec3(0.55565538, 3.02497503, 7.55217588); // §5.5 exact

// 12-tap golden-angle Vogel disk in 720p pixels (r = 1.5..80.7), weighted by BSL's
// exact 7-mip geometric weights (0.794^m -> 4.00..1.00, normalized to sum = 1.0).
const vec3 BLOOM_VOGEL[12] = vec3[12](
    vec3(  1.7838,   0.0000, 0.14535),
    vec3( -1.8602,   1.7041, 0.12952),
    vec3(  0.3119,  -3.5540, 0.11541),
    vec3(  3.0698,   4.0040, 0.10284),
    vec3( -7.0262,  -1.2428, 0.09164),
    vec3(  8.5141,  -5.4160, 0.08165),
    vec3( -3.7047,  13.7812, 0.07276),
    vec3( -9.3018, -17.9100, 0.06483),
    vec3( 26.8091,   9.7906, 0.05777),
    vec3(-37.3094,  15.4008, 0.05148),
    vec3( 24.1939, -51.7011, 0.04587),
    vec3( 24.1600,  77.0259, 0.04087)
);

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

float bslLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

vec3 finite01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

// Fast exact BSL ToNDC (screen [0,1] -> view space) using diagonal inverse projection
vec3 screenToView(vec3 spos) {
    vec3 p3 = spos * 2.0 - 1.0;
    vec4 v = vec4(gbufferProjectionInverse[0].x, gbufferProjectionInverse[1].y,
                  gbufferProjectionInverse[2].zw) * p3.xyzz + gbufferProjectionInverse[3];
    return v.xyz / (abs(v.w) > 1e-6 ? v.w : 1.0);
}

// Exact BSL §9.5 Lens Flare primitives (algebraically simplified, zero redundant pow)
float baseLens(vec2 uv, vec2 lp, float s, float d, float h, float aspect, float fovmult) {
    vec2 lc = (uv + (lp * d - 0.5)) * vec2(aspect, 1.0);
    float invR = 1.0 / max(s * fovmult, 1e-4);
    float l = clamp(1.0 - length(lc) * invR, 0.0, 1.0 / h) * h;
    float l2 = l * l;
    return l2 * l2;
}

float overlapLens(vec2 uv, vec2 lp, float s, float da, float db, float aspect, float fovmult) {
    float a = baseLens(uv, lp, s, da, 2.0, aspect, fovmult);
    return a > 0.0 ? a * baseLens(uv, lp, s, db, 2.0, aspect, fovmult) : 0.0;
}

float pointLens(vec2 uv, vec2 lp, float s, float d, float aspect, float fovmult) {
    vec2 lc = (uv + (lp * d - 0.5)) * vec2(aspect, 1.0);
    float dist = length(lc);
    float sf = max(s * fovmult, 1e-4);
    float l2raw = clamp(1.0 - dist / (sf * 4.0), 0.0, 1.0);
    if (l2raw <= 0.0) return 0.0;
    float l2sq = l2raw * l2raw;
    float l1raw = clamp(1.0 - dist / sf, 0.0, 1.0 / 1.5) * 1.5;
    float l1sq = l1raw * l1raw;
    return l1sq * l1sq + l2sq * l2sq * 0.5;
}

// RingLensTransform(l^4) == (1 - (1 - l)^10)^5
float ringShapeFromL(float l) {
    float om = 1.0 - l;
    float om2 = om * om;
    float om4 = om2 * om2;
    float b = 1.0 - om4 * om4 * om2;
    float b2 = b * b;
    return b2 * b2 * b;
}

float ringLens(vec2 uv, vec2 lp, float s, float da, float db, float aspect, float fovmult) {
    float invR = 1.0 / max(s * fovmult, 1e-4);
    float lb = clamp(1.0 - length((uv + (lp * db - 0.5)) * vec2(aspect, 1.0)) * invR, 0.0, 1.0);
    if (lb <= 0.0) return 0.0;
    float la = clamp(1.0 - length((uv + (lp * da - 0.5)) * vec2(aspect, 1.0)) * invR, 0.0, 1.0);
    float r = clamp(ringShapeFromL(lb) - ringShapeFromL(la), 0.0, 1.0);
    return r * sqrt(r);
}

float anamorphicLens(vec2 uv, vec2 lp, float s, float d, float aspect, float fovmult) {
    vec2 lc = abs(uv + (lp * d - 0.5)) * vec2(aspect * 0.07, 2.0);
    float invDenom = 1.0 / max(s * fovmult, 1e-4);
    vec2 q = lc * invDenom;
    // q^0.85 * 4 >= 1 when q >= 0.25^(1/0.85) = 0.1956
    if (q.x >= 0.20 || q.y >= 0.20) return 0.0;
    vec2 p = vec2(q.x > 0.0 ? pow(q.x, 0.85) : 0.0, q.y > 0.0 ? pow(q.y, 0.85) : 0.0);
    float l = clamp(1.0 - length(p) * 4.0, 0.0, 1.0);
    return l * l * l;
}

vec3 rainbowLens(vec2 uv, vec2 lp, float s, float d, float r, float aspect, float fovmult) {
    float l = clamp(1.0 - length((uv + (lp * d - 0.5)) * vec2(aspect, 1.0)) / max(s * fovmult, 1e-4), 0.0, 1.0);
    if (l <= 0.0 || l >= 3.0 * r) return vec3(0.0);
    return vec3(
        smoothstep(0.0, r, l) - smoothstep(r, 2.0 * r, l),
        smoothstep(0.5 * r, 1.5 * r, l) - smoothstep(1.5 * r, 2.5 * r, l),
        smoothstep(r, 2.0 * r, l) - smoothstep(2.0 * r, 3.0 * r, l)
    );
}

// Exact BSL §9.5 GetLensFlare
vec3 getLensFlare(vec2 uv, vec2 lp, float truePos, float lensFlareFactor, float aspect,
                  float fovmult, vec3 lightNight, float sunVis, float moonVis) {
    float falloffBase = length(lp * vec2(aspect, 1.0));
    float falloffOut = clamp(falloffBase * 3.0 - 1.5, 0.0, 1.0);
    if (falloffOut >= 0.999) return vec3(0.0);
    float falloffIn = clamp(falloffBase * 10.0, 0.0, 1.0);
    falloffIn *= falloffIn;

    vec3 lensA = vec3(0.0);
    float wA = max(falloffIn - falloffOut, 0.0);
    if (wA > 0.0001) {
        lensA += baseLens(uv, lp, 0.3, -0.45, 1.0, aspect, fovmult) * vec3(0.154, 0.084, 0.007);
        lensA += baseLens(uv, lp, 0.3,  0.10, 1.0, aspect, fovmult) * vec3(0.066, 0.012, 0.003);
        lensA += baseLens(uv, lp, 0.3,  0.30, 1.0, aspect, fovmult) * vec3(0.088, 0.008, 0.004);
        lensA += baseLens(uv, lp, 0.3,  0.50, 1.0, aspect, fovmult) * vec3(0.110, 0.020, 0.125);
        lensA += baseLens(uv, lp, 0.3,  0.70, 1.0, aspect, fovmult) * vec3(0.108, 0.024, 0.150);
        lensA += baseLens(uv, lp, 0.3,  0.95, 1.0, aspect, fovmult) * vec3(0.010, 0.020, 0.250);

        lensA += overlapLens(uv, lp, 0.18, -0.30, -0.41, aspect, fovmult) * vec3(0.025, 0.012, 0.001);
        lensA += overlapLens(uv, lp, 0.16, -0.18, -0.29, aspect, fovmult) * vec3(0.050, 0.010, 0.002);
        lensA += overlapLens(uv, lp, 0.15,  0.06,  0.19, aspect, fovmult) * vec3(0.0375, 0.003, 0.0015);
        lensA += overlapLens(uv, lp, 0.14,  0.15,  0.28, aspect, fovmult) * vec3(0.027, 0.0015, 0.018);
        lensA += overlapLens(uv, lp, 0.16,  0.24,  0.37, aspect, fovmult) * vec3(0.015, 0.0015, 0.0375);

        lensA += pointLens(uv, lp, 0.03, -0.55, aspect, fovmult) * vec3(0.50, 0.32, 0.00);
        lensA += pointLens(uv, lp, 0.02, -0.40, aspect, fovmult) * vec3(0.375, 0.15, 0.00);
        lensA += pointLens(uv, lp, 0.04,  0.43, aspect, fovmult) * vec3(0.50, 0.12, 0.12);
        lensA += pointLens(uv, lp, 0.02,  0.60, aspect, fovmult) * vec3(0.03, 0.09, 0.375);
        lensA += pointLens(uv, lp, 0.03,  0.67, aspect, fovmult) * vec3(0.05, 0.40, 0.625);

        lensA += ringLens(uv, lp, 0.25, 0.43, 0.45, aspect, fovmult) * vec3(0.15, 0.525, 3.75);
        lensA += ringLens(uv, lp, 0.18, 0.98, 0.99, aspect, fovmult) * vec3(0.375, 2.50, 6.375);
        lensA *= wA;
    }

    vec3 lensB = anamorphicLens(uv, lp, 1.0, -1.0, aspect, fovmult) * vec3(0.105, 0.245, 0.35);
    lensB += rainbowLens(uv, lp, 0.525, -1.0, 0.2, aspect, fovmult) * 0.05;
    lensB += rainbowLens(uv, lp, 2.0,    4.0, 0.1, aspect, fovmult) * 0.05;
    lensB *= max(1.0 - falloffOut, 0.0);

    vec3 lens = lensA + lensB;
    float isMoon = truePos * 0.5 + 0.5;
    lens = mix(lens, bslLuma(lens) * lightNight, isMoon * 0.98) * (mix(sunVis, moonVis, isMoon) * lensFlareFactor);
    return clamp(lens, vec3(0.0), vec3(1.0));
}

// Exact BSL §9.4 BSLTonemap (EXPOSURE = 0.00, TONEMAP_WHITE_CURVE = 2.0, WHITE_PATH = 1.00)
vec3 bslTonemap(vec3 color) {
    color *= 4.0;
    const mat3 desatMatrix = mat3(
        0.96, 0.03, 0.01,
        0.03, 0.94, 0.03,
        0.01, 0.03, 0.96
    );
    const mat3 satMatrix = mat3(
         1803.0 / 1729.0,  -3.0 / 91.0,  -17.0 / 1729.0,
           -3.0 /   91.0,  97.0 / 91.0,   -3.0 /   91.0,
          -17.0 / 1729.0,  -3.0 / 91.0, 1803.0 / 1729.0
    );
    color = desatMatrix * color;
    color = color * inversesqrt(color * color + vec3(1.0));
    color = satMatrix * color;
    return clamp(color, vec3(0.0), vec3(1.0));
}


uniform vec4 uV4Knobs;  // (exposureMul, contrastMul, saturationMul, temperature)
uniform vec4 uV4Knobs2; // (bloomMul, fogMul, emissiveGlowMul, sunIntensityMul)

vec3 applyV4Knobs(vec3 srgb) {
    if (uV4Knobs.x <= 0.001) return srgb;
    if (abs(uV4Knobs.x - 1.0) <= 1e-4 && abs(uV4Knobs.y - 1.0) <= 1e-4 &&
        abs(uV4Knobs.z - 1.0) <= 1e-4 && abs(uV4Knobs.w) <= 1e-4) return srgb;
    vec3 k = pow(max(srgb, vec3(0.0)), vec3(2.2));
    k *= max(uV4Knobs.x, 0.05);
    float temp = uV4Knobs.w;
    k *= vec3(1.0 + temp * 0.65, 1.0 + temp * 0.08, 1.0 - temp * 0.56);
    k = clamp(pow(max(k, vec3(0.0)), vec3(1.0 / 2.2)), vec3(0.0), vec3(1.0));
    float kl = dot(k, vec3(0.2126, 0.7152, 0.0722));
    k = mix(vec3(kl), k, clamp(uV4Knobs.z, 0.0, 2.5));
    k = mix(vec3(0.5), k, clamp(uV4Knobs.y, 0.2, 2.2));
    return clamp(k, vec3(0.0), vec3(1.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));

    // Vanilla passthrough
    if (ctrl.w < 0.5 || ctrl.x < 0.5) {
        vec3 c = cleanHDR(textureLod(uHdr, uv, 0.0).rgb);
        if (extra[16].y > 0.5) c = pow(max(c, vec3(1e-9)), vec3(1.0 / 2.2));
        fragColor = vec4(finite01(c), 1.0);
        return;
    }

    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.x / max(screenSize.y, 1.0));
    float t = extra[21].w;
    bool eyeInWater = abs(playerState.x - 1.0) < 0.5;
    bool isOverworld = abs(worldState.w) < 0.5;
    float noiseRes = max(extra[22].w, 256.0);
    float blueNoise = textureLod(uPackNoise, uv * screenSize.xy / noiseRes, 0.0).b;

    // 1. Exact BSL §9.1 Underwater Distortion
    vec2 suv = uv;
    if (eyeInWater) {
        vec2 duv = uv + vec2(cos(uv.y * 32.0 + t * 3.0), sin(uv.x * 32.0 + t * 1.7)) * 0.0005;
        if (duv.x > 0.0 && duv.x < 1.0 && duv.y > 0.0 && duv.y < 1.0) suv = duv;
    }

    vec3 color = cleanHDR(textureLod(uHdr, suv, 0.0).rgb);
    bool hasDepth = (ctrl.z >= 0.5);
    float zOpaque = hasDepth ? textureLod(uOpaqueDepth, suv, 0.0).r : 1.0;

    // 1b. Contrast-gated 4-tap diagonal sub-pixel AA on non-sky pixels (mirrors BSL FXAA+TAA edge softening).
    // Operates strictly on the <= 1.5 LDR/mid base so ultra-bright HDR specular sparks stay sharp.
    if (zOpaque < 0.9999 && !eyeInWater) {
        vec2 tx = screenSize.zw;
        vec3 base0 = min(color, vec3(1.5));
        vec3 cNW = clamp(textureLod(uHdr, suv + vec2(-tx.x, -tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cNE = clamp(textureLod(uHdr, suv + vec2( tx.x, -tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cSW = clamp(textureLod(uHdr, suv + vec2(-tx.x,  tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cSE = clamp(textureLod(uHdr, suv + vec2( tx.x,  tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        float lM  = sqrt(max(bslLuma(base0), 0.0));
        float lNW = sqrt(max(bslLuma(cNW), 0.0));
        float lNE = sqrt(max(bslLuma(cNE), 0.0));
        float lSW = sqrt(max(bslLuma(cSW), 0.0));
        float lSE = sqrt(max(bslLuma(cSE), 0.0));
        float lMin = min(lM, min(min(lNW, lNE), min(lSW, lSE)));
        float lMax = max(lM, max(max(lNW, lNE), max(lSW, lSE)));
        float contrast = (lMax - lMin) / max(lMax, 0.25);
        if (contrast > 0.03) {
            float aaBlend = smoothstep(0.03, 0.15, contrast) * 0.55;
            vec3 avgDiag = (cNW + cNE + cSW + cSE) * 0.25;
            color = (color - base0) + mix(base0, avgDiag, aaBlend);
        }
    }

    // Time & colors (§1.5, §2.1-2.3)
    float wt = mod(extra[17].x, 24000.0);
    float timeAngle = wt * (1.0 / 24000.0);
    float sfOut1 = clamp((wt - 12330.0) * (1.0 / 230.0), 0.0, 1.0);
    float sfIn1  = clamp((wt - 13010.0) * (1.0 / 220.0), 0.0, 1.0);
    float sfOut2 = clamp((wt - 22770.0) * (1.0 / 220.0), 0.0, 1.0);
    float sfIn2  = clamp((wt - 23440.0) * (1.0 / 230.0), 0.0, 1.0);
    float shadowFade = 1.0 - (sfOut1 - sfIn1 + sfOut2 - sfIn2);
    float timeBrightness = max(sin(timeAngle * 6.28318530718), 0.0);

    float ang = fract(timeAngle - 0.25);
    ang = (ang + (cos(ang * PI) * -0.5 + 0.5 - ang) * (1.0 / 3.0)) * TAU;
    float caSun = cos(ang);
    vec3 sunVecWorld = normalize(vec3(-sin(ang), caSun * SUN_ROT_DATA.x, caSun * SUN_ROT_DATA.y));
    vec3 lightVecWorld = sunVecWorld * ((timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0);

    float sunVisibility  = clamp( sunVecWorld.y * 10.0 + 0.5, 0.0, 1.0);
    float moonVisibility = clamp(-sunVecWorld.y * 10.0 + 0.5, 0.0, 1.0);
    float eBS            = clamp(extra[18].w * (1.0 / 240.0), 0.0, 1.0);
    float rain           = clamp(worldState.y, 0.0, 1.0);
    float voidFade       = clamp((cameraPos.y - BEDROCK_LEVEL + 6.0) * 0.125, 0.0, 1.0);

    float mefade = 1.0 - clamp(abs(timeAngle - 0.5) * 8.0 - 1.5, 0.0, 1.0);
    float oneMinusTb = max(1.0 - timeBrightness, 0.0);
    float dfade  = 1.0 - oneMinusTb * sqrt(oneMinusTb);
    int moonPhase = clamp(int(floor(extra[23].w + 0.5)), 0, 7);
    float nightMult = 0.3 * (0.5 + 0.125 * abs(float(moonPhase) - 4.0));
    vec3 lightNight = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);
    vec3 lightSun = mix(mix(LIGHT_MORNING, LIGHT_EVENING, mefade), LIGHT_DAY, dfade);
    vec3 lightRaw = mix(lightNight, lightSun, sunVisibility);
    vec3 lightSqrt = mix(lightRaw, bslLuma(lightRaw) * WEATHER_RAIN, rain);
    vec3 lightCol = lightSqrt * lightSqrt;

    vec3 vl = vec3(0.0);
    if (isOverworld) {
        vec3 viewPos = screenToView(vec3(suv, zOpaque));
        float linZ = max(-viewPos.z, 0.01);
        vec3 nViewPos = safeNorm(viewPos, vec3(0.0, 0.0, -1.0));
        vec3 rd = safeNorm(mat3(gbufferModelViewInverse) * nViewPos, vec3(0.0, 0.0, -1.0));

        // 2. Exact BSL §8.7 Underwater Fog (WATER_FOG = 0, composite.glsl)
        if (eyeInWater) {
            float wfDist = length(viewPos);
            float wfAlpha = mix(0.35, 1.0, 1.0 - exp(-wfDist * (2.0 / 64.0)));
            vec3 wfc = WATER_COL.rgb * WATER_COL.a * (1.20 * 1.20);
            vec3 wft = lightCol * (eBS * shadowFade * 0.9) + vec3(0.1);
            wft = sqrt(max(wft * length(wft), vec3(0.0)));
            vec3 wfSqrt = mix(sqrt(color), sqrt(max(wfc * wft, vec3(0.0))), wfAlpha);
            color = wfSqrt * wfSqrt;
        }

        // 3. BSL §5.5 Volumetric Light Shafts (exact phase falloff + analytical 7-step expectation + gated radial occlusion)
        if (shadowFade > 0.001 && voidFade > 0.001) {
            float VoL = dot(rd, lightVecWorld);
            float factor = mix(0.50, mix(0.25, 0.10, timeBrightness), sunVisibility);
            factor = min(factor * mix(1.0, 8.0, rain) * 0.1, 0.999);
            float rf = 1.0 - factor;
            float falloff = clamp(VoL * 0.5 + 0.5, 0.0, 1.0);
            falloff = factor / max(1.0 - rf * falloff, 1e-4) - factor;
            falloff = clamp(falloff * 1.015 / max(rf, 1e-4) - 0.015, 0.0, 1.0);
            falloff = mix(1.0, falloff, 0.03125 * eBS + 0.96875);

            if (falloff > 0.0002) {
                vec3 vlScale = lightCol * (0.25 * (1.0 - rain * eBS * 0.875) * shadowFade * voidFade * falloff * (1.0 / 7.0));
                if (eyeInWater) {
                    vec3 acc = vec3(0.0);
                    for (int i = 0; i < 7; i++) {
                        float cd = exp2(float(i) + blueNoise) - 0.95;
                        if (cd >= 128.0 || cd > linZ) break;
                        acc += WATER_TINT_VL * (cd * (1.0 / 512.0) * (1.0 + eBS));
                    }
                    vl = acc * vlScale;
                } else if (zOpaque >= 0.9999) {
                    // Open sky: all 7 exponential steps in open air (exact BSL)
                    vl = 7.0 * vlScale;
                } else {
                    float expectedSteps = clamp(log2(min(linZ, 128.0) + 0.95), 0.0, 7.0);
                    float radVis = 1.0;
                    // Gate 4-tap radial occlusion to regions where VL is perceptually visible
                    if (hasDepth && VoL > 0.0 && falloff > 0.015) {
                        vec3 lView = mat3(gbufferModelView) * lightVecWorld;
                        if (lView.z < -0.0005) {
                            vec2 lNdc = vec2(lView.x * gbufferProjection[0][0], lView.y * gbufferProjection[1][1]) / (-lView.z);
                            vec2 toSun = (lNdc * 0.5 + 0.5) - suv;
                            float toLen = length(toSun);
                            vec2 stepVec = toSun * (min(toLen, 0.22) / max(toLen, 1e-4));
                            float occ = 4.0
                                - smoothstep(zOpaque - 0.004, zOpaque, textureLod(uOpaqueDepth, suv + stepVec * 0.22, 0.0).r)
                                - smoothstep(zOpaque - 0.004, zOpaque, textureLod(uOpaqueDepth, suv + stepVec * 0.46, 0.0).r)
                                - smoothstep(zOpaque - 0.004, zOpaque, textureLod(uOpaqueDepth, suv + stepVec * 0.72, 0.0).r)
                                - smoothstep(zOpaque - 0.004, zOpaque, textureLod(uOpaqueDepth, suv + stepVec * 0.98, 0.0).r);
                            radVis = mix(1.0, 1.0 - occ * (0.25 * 0.45), smoothstep(0.0, 0.6, VoL));
                        }
                    }
                    vl = (expectedSteps * radVis) * vlScale;
                }
                color += vl;
            }
        }
    }

    // 4. BSL §9.2 Bloom: exact 0.20 mix weight (BLOOM_STRENGTH = 1.00, BLOOM_CONTRAST = 0).
    // 12-tap blue-noise-rotated Vogel gather covers BSL's un-thresholded 7-mip veil (r=1.5..81px @ 720p),
    // while uBloom supplies the smooth 6-level Kawase pyramid for HDR excess above ~1.45.
    bool bloomOn = (extra[16].y < 0.5) || (extra[16].z > 0.5);
    if (bloomOn) {
        vec2 px = vec2(1.0 / (720.0 * aspect), 1.0 / 720.0);
        float rotAng = blueNoise * TAU;
        float rCos = cos(rotAng);
        float rSin = sin(rotAng);
        vec3 base = min(color, vec3(1.5));
        vec3 bLow = vec3(0.0);
        for (int i = 0; i < 12; i++) {
            vec3 tap = BLOOM_VOGEL[i];
            vec2 off = vec2(tap.x * rCos - tap.y * rSin, tap.x * rSin + tap.y * rCos) * px;
            // uHdr is sanitized on write and uses GL_CLAMP_TO_EDGE
            bLow += clamp(textureLod(uHdr, suv + off, 0.0).rgb, vec3(0.0), vec3(1.5)) * tap.z;
        }
        // Preserve post-VL ordering (composite1 adds VL before composite4 blurs colortex0)
        bLow = min(bLow + vl, vec3(1.5));
        vec3 bHigh = clamp(textureLod(uBloom, suv, 0.0).rgb, vec3(0.0), vec3(HDR_MAX));
        if (uV4Knobs2.x > 0.001 && abs(uV4Knobs2.x - 1.0) > 1e-4) {
            float bm = clamp(uV4Knobs2.x, 0.0, 3.0);
            float wLow = (bm <= 1.0) ? (0.20 * bm) : min(0.20 + (bm - 1.0) * 0.16, 0.50);
            float wHigh = 0.11 * bm * (bm > 1.0 ? (1.0 + (bm - 1.0) * 1.4) : 1.0);
            color = (color - base) * (1.0 - wLow) + mix(base, bLow, wLow) + bHigh * wHigh;
            if (bm > 1.0) {
                color += max(bLow - vec3(0.30), vec3(0.0)) * ((bm - 1.0) * 0.18);
            }
        } else {
            color = (color - base) * 0.80 + mix(base, bLow, 0.20) + bHigh * 0.11;
        }
    }

    // 4b. Depth-aware atmospheric mist override (exact 0-bit no-op at default fogMul == 1.0)
    if (isOverworld && !eyeInWater && uV4Knobs2.y > 0.001 && abs(uV4Knobs2.y - 1.0) > 1e-4) {
        float fm = clamp(uV4Knobs2.y, 0.0, 3.0);
        bool isSkyF = (!hasDepth) || (zOpaque >= 0.9999);
        vec3 vpF = screenToView(vec3(suv, isSkyF ? 1.0 : zOpaque));
        float distF = length(vpF);
        vec3 rdF = safeNorm(mat3(gbufferModelViewInverse) * safeNorm(vpF, vec3(0.0, 0.0, -1.0)), vec3(0.0, 0.0, -1.0));
        vec3 mcFogLin = pow(max(extra[19].rgb, vec3(0.0)), vec3(2.2));
        vec3 mistDay = mix(vec3(0.18, 0.24, 0.34), mcFogLin * 0.36, 0.55);
        vec3 mistSunset = vec3(0.28, 0.14, 0.06);
        vec3 mistNight = vec3(0.012, 0.022, 0.048);
        vec3 mistCol = mix(mistNight, mix(mistSunset, mistDay, dfade), sunVisibility);
        float sDot = max(dot(rdF, lightVecWorld), 0.0);
        float sDot2 = sDot * sDot;
        float sunScat = sDot2 * sDot2 * shadowFade * sunVisibility * (1.0 - dfade * 0.65) * (1.0 - rain * 0.7);
        mistCol += lightCol * (sunScat * 0.22);
        mistCol = mix(mistCol, vec3(bslLuma(mistCol)) * vec3(0.82, 0.90, 1.02), rain * 0.7);
        mistCol *= mix(0.35, 1.0, eBS);
        if (fm > 1.0) {
            float extraFog = fm - 1.0;
            float fogF = 0.0;
            if (!isSkyF && zOpaque > 0.56) {
                float hBias = mix(0.65, 1.0, exp(-max(rdF.y * distF + cameraPos.y - 68.0, 0.0) * 0.012));
                fogF = min(1.0 - exp(-max(distF - 8.0, 0.0) * (0.0115 * extraFog) * hBias), 0.90);
            } else if (isSkyF && hasDepth) {
                fogF = exp(-max(rdF.y, 0.0) * 14.0) * min(extraFog * 0.28, 0.52);
            }
            color = mix(color, mistCol, fogF);
        } else if (!isSkyF && zOpaque > 0.56) {
            float clearAmt = (1.0 - fm) * clamp((distF - 16.0) / 110.0, 0.0, 1.0) * 0.22;
            color = max(color + (color - mistCol * 0.65) * clearAmt, vec3(0.0));
        }
    }

    // 5. Exact BSL §9.3 Vignette (applied pre-tonemap using un-distorted uv, VIGNETTE_STRENGTH = 1.06)
    float screenDist = length(uv - vec2(0.5));
    screenDist *= screenDist * 0.3535 + 0.75;
    color *= max(1.0 - screenDist * 1.06, 0.0);

    // 6. Exact BSL §9.4 BSLTonemap (4.0x exposure + symmetric white-path matrices)
    color = bslTonemap(max(color, vec3(0.0)));

    // 7. Exact BSL §9.5 Lens Flare (applied post-tonemap, pre-gamma, LENS_FLARE_STRENGTH = 1.00)
    if (isOverworld && rain < 0.999) {
        vec3 sunPosView = mat3(gbufferModelView) * (sunVecWorld * 100.0);
        float tposZ = sunPosView.z * gbufferProjection[2][2] + gbufferProjection[3][2];
        if (abs(tposZ) > 1e-6) {
            vec2 lightPos = vec2(sunPosView.x * gbufferProjection[0][0],
                                 sunPosView.y * gbufferProjection[1][1]) * (0.5 / tposZ);
            vec2 lpUv = lightPos + vec2(0.5);
            if (lpUv.x >= 0.0 && lpUv.x <= 1.0 && lpUv.y >= 0.0 && lpUv.y <= 1.0) {
                float visibleSun = (!hasDepth || textureLod(uOpaqueDepth, lpUv, 0.0).r >= 0.9999) ? 1.0 : 0.0;
                visibleSun *= max(eyeInWater ? 0.0 : 1.0, eBS) * (1.0 - rain);
                float lensFlareFactor = visibleSun * (length(color) * 0.25 + 0.25);
                lensFlareFactor *= lensFlareFactor;
                if (lensFlareFactor > 0.0001) {
                    float truePos = (sunPosView.z >= 0.0) ? 1.0 : -1.0;
                    float fovmult = max(gbufferProjection[1][1] * (1.0 / 1.37373871), 0.1);
                    vec3 lens = getLensFlare(uv, lightPos, truePos, lensFlareFactor, aspect,
                                             fovmult, lightNight, sunVisibility, moonVisibility);
                    color = mix(color, vec3(1.0), lens);
                }
            }
        }
    }

    // 8. Exact BSL §9.6 Gamma (1/2.2) + blue-noise film grain (SATURATION=VIBRANCE=1.0 is identity)
    color = pow(max(color, vec3(1e-9)), vec3(1.0 / 2.2));
    color += (blueNoise - 0.5) * (1.0 / 256.0);

    fragColor = vec4(applyV4Knobs(finite01(color)), 1.0);
}