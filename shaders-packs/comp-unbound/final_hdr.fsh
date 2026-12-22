#version 410 core
#define SHADER_STYLE 4
// Bloodstream v4 - Complementary r5.7.1 dedicated final post-processing pass.
// Clean-room implementation targeting OpenGL 4.1 Core (no #include, no binding=).
// Fuses deferred1 SSAO + composite1 underwater/pow(2.2)/VL + composite4/5 bloom
//   + DoCompTonemap (Lottes 2016 + IEC sRGB + darkLift + whitePath + darkDesat)
//   + DoBSLColorSaturation + final.glsl sharpen/vignette/dither.

#if SHADER_STYLE == 1
    #define COMP_SUN_PATH_ROT 0.0
#else
    #define COMP_SUN_PATH_ROT -40.0
#endif

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;         // unit 0: v3HdrTex (gamma-like Complementary scene)
uniform sampler2D uBloom;       // unit 4 (bound by name): 6-level bloom pyramid
uniform sampler2D uNoise;       // unit 7
uniform sampler2D uSkyClouds;   // unit 8
uniform sampler2D uOpaqueHdr;   // unit 9
uniform sampler2D uOpaqueDepth; // unit 10
uniform sampler2D uPackNoise;   // unit 11: noise.png (128x128 RGB)
uniform sampler2D uPackAux;     // unit 12: cloud-water.png (256x256 RGBA)

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView;          // offset 0   (64B)  rotation-only world -> view
    mat4 gbufferModelViewInverse;   // offset 64  (64B)  rotation-only view -> world
    mat4 gbufferProjection;         // offset 128 (64B)
    mat4 gbufferProjectionInverse;  // offset 192 (64B)
    mat4 shadowModelView;           // offset 256 (64B)  world-rel-camera -> shadow view
    mat4 shadowProjection;          // offset 320 (64B)  texel-snapped ortho shadow proj
    mat4 shadowMatrix;              // offset 384 (64B)  shadowProjection * shadowModelView
    mat4 shadowMatrixInverse;       // offset 448 (64B)

    vec4 cameraPos;                 // offset 512 (16B)  (x, y, z, timeSeconds)
    vec4 prevCameraPos;             // offset 528 (16B)  (x, y, z, frameTimeSec)
    vec4 screenSize;                // offset 544 (16B)  (w, h, 1/w, 1/h)
    vec4 clipPlanes;                // offset 560 (16B)  (near, far, aspect, frameCounter)
    vec4 sunDirWorld;               // offset 576 (16B)  (dir.xyz, sunElevation)
    vec4 shadowLightDirWorld;       // offset 592 (16B)  (dir.xyz [sun by day, moon by night], isDay 0..1)
    vec4 sunScreen;                 // offset 608 (16B)  (u, v, vis 0..1, sunAngleRad)
    vec4 worldState;                // offset 624 (16B)  (worldTime01, rainStrength, wetness, dimension 0/-1/1)
    vec4 playerState;               // offset 640 (16B)  (eyeInWater, nightVision, thunder, heldLight 0..1)
    vec4 shadowParams;              // offset 656 (16B)  (res, dist, pcfTaps, enabled 0/1)
    vec4 shadowParams2;             // offset 672 (16B)  (distortion [0.85], normalBias, godraySteps, ssaoTaps)
    vec4 ctrl;                      // offset 688 (16B)  (packIdx, prevPackIdx, profile 0..4, bloodMode 0=off/1=on)
    vec4 split;                     // offset 704 (16B)  (splitX -1=off, splitPack, ssrSteps, wavingEnabled 0/1)
    vec4 trans;                     // offset 720 (16B)  (progress 0..1 [1=idle], mode 0..5, maxRadius, rimWidth)
    vec4 transRim;                  // offset 736 (16B)  (rimR, rimG, rimB, rimGlow)
    vec4 fx;                        // offset 752 (16B)  (chromaRipple, celOverride, tiltOverride, tonemapOverride)

    vec4 frame[16];                 // offset 768  (256B) active pack B (exact same 16 vec4s as v1!)
    vec4 prevFrame[16];             // offset 1024 (256B) previous pack A
    vec4 style[4];                  // offset 1280 (64B)  active style scalars
    vec4 prevStyle[4];              // offset 1344 (64B)  previous style scalars
    vec4 extra[24];                 // offset 1408 (384B) reserved (skyFog, nether/end colors, eyeBrightness, etc.)
};

const float PI           = 3.14159265359;
const float TAU          = 6.28318530718;
const float GOLDEN_RATIO = 1.61803398875;
const float GOLDEN_ANGLE = 2.39996322973;
const float DEG2RAD      = 0.01745329251994;
const float VS_BRIGHT    = 0.5;
// Exact Complementary bloom linear weight sum: (1 + 1 + 1 + 0.8^4 + 0.8^4 + 0.6^4 + 0.4^4) * 0.14
const float COMP_BLOOM_SUM = 0.556416;

float min1(float x) { return min(x, 1.0); }
float max0(float x) { return max(x, 0.0); }
float clamp01(float x) { return clamp(x, 0.0, 1.0); }
float pow2(float x) { return x * x; }
float smoothstep1(float x) { return x * x * (3.0 - 2.0 * x); }
float GetLuminance(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

float safePow(float x, float e) { return pow(max(x, 0.0), e); }
vec3  safePow3(vec3 c, vec3 e) { return pow(max(c, vec3(0.0)), e); }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 cleanHDR(vec3 c) {
    if (any(isnan(c)) || any(isinf(c))) c = vec3(0.0);
    return clamp(c, vec3(0.0), vec3(64.0));
}

vec3 finite01(vec3 c) {
    if (any(isnan(c)) || any(isinf(c))) c = vec3(0.0);
    return clamp(c, vec3(0.0), vec3(1.0));
}

float linearEyeZ(float d, float nearP, float farP) {
    return (2.0 * nearP * farP) / max(farP + nearP - (2.0 * d - 1.0) * (farP - nearP), 1e-4);
}

struct CompTime {
    float timeAngle;
    float noonFactor;
    float nightFactor;
    float invNoonFactor;
    float invNoonFactor2;
    vec3  sunDirW;
    vec3  lightDirW;
    float SdotU;
    float sunFactor;
    float sunVisibility;
    float sunVisibility2;
    float rainFactor;
    float rainFactor2;
    float invRainFactor;
    float frameTime;
    float frameMod;
    float eyeBrightnessM;
    float caveFactor;
    float renderDist;
    int   isEyeInWater;
    int   profile;
};

CompTime evalCompTime() {
    CompTime T;
    float sunAngle = extra[17].z;
    float tAmin = fract(sunAngle - 0.033333333);
    float tAlin = (tAmin < 0.433333333)
        ? (tAmin * 1.15384615385)
        : (tAmin * 0.882352941176 + 0.117647058824);
    float hA = (tAlin > 0.5) ? 1.0 : 0.0;
    float tAfrc = fract(tAlin * 2.0);
    float tAfrs = tAfrc * tAfrc * (3.0 - 2.0 * tAfrc);
    float tAmix = (hA < 0.5) ? 0.3 : -0.1;
    T.timeAngle = (tAfrc * (1.0 - tAmix) + tAfrs * tAmix + hA) * 0.5;

    T.noonFactor     = sqrt(max0(sin(T.timeAngle * TAU)));
    T.nightFactor    = max0(sin(T.timeAngle * -TAU));
    T.invNoonFactor  = 1.0 - T.noonFactor;
    T.invNoonFactor2 = T.invNoonFactor * T.invNoonFactor;

    vec2 sunRot = vec2(cos(COMP_SUN_PATH_ROT * DEG2RAD), -sin(COMP_SUN_PATH_ROT * DEG2RAD));
    float ang = fract(T.timeAngle - 0.25);
    ang = (ang + (cos(ang * PI) * -0.5 + 0.5 - ang) / 3.0) * TAU;
    float ca = cos(ang);
    T.sunDirW = safeNorm(vec3(-sin(ang), ca * sunRot.x, ca * sunRot.y), vec3(0.0, 1.0, 0.0));
    T.lightDirW = T.sunDirW * ((T.timeAngle < 0.5325 || T.timeAngle > 0.9675) ? 1.0 : -1.0);

    T.SdotU          = T.sunDirW.y;
    T.sunFactor      = (T.SdotU < 0.0)
        ? (clamp(T.SdotU + 0.375, 0.0, 0.75) / 0.75)
        : (clamp(T.SdotU + 0.03125, 0.0, 0.0625) / 0.0625);
    T.sunVisibility  = clamp(T.SdotU + 0.0625, 0.0, 0.125) / 0.125;
    T.sunVisibility2 = T.sunVisibility * T.sunVisibility;

    T.rainFactor    = clamp01(worldState.y);
    T.rainFactor2   = T.rainFactor * T.rainFactor;
    T.invRainFactor = 1.0 - T.rainFactor;

    T.frameTime      = extra[21].w;
    T.frameMod       = mod(clipPlanes.w, 3600.0);
    T.eyeBrightnessM = clamp01(extra[18].w / 240.0);
    T.caveFactor     = clamp(1.0 - cameraPos.y / 61.9, 0.0, 1.0 - T.eyeBrightnessM);
    T.renderDist     = max(extra[16].x, 32.0);
    T.isEyeInWater   = int(floor(playerState.x + 0.5));
    T.profile        = int(clamp(floor(ctrl.z + 0.5), 0.0, 4.0));
    return T;
}

// deferred1 SSAO_QUALI == 2 (SSAO_IM = 0.4, spec section 6.7; 3 pairs on profile 1, 4 on >= 2)
float evalCompSSAO(vec2 uv, float linEyeZ0, float nearP, float farP, float aspect, float dither, int pairs) {
    vec2 scale = vec2(0.4 / max(aspect, 0.1), 0.4) * gbufferProjection[1][1] / max(linEyeZ0, 3.0);
    float invPairs = 1.0 / float(pairs);
    float ao = 0.0;
    for (int i = 1; i <= 4; i++) {
        if (i > pairs) break;
        float x = float(i) + dither;
        float n = fract(x * 1.414) * 3.1415;
        vec2 off = vec2(cos(n), sin(n)) * (x * invPairs);
        off = off * off * scale;
        if ((i & 1) == 0) off.y = -off.y;

        vec2 c0 = clamp(uv + off, vec2(0.001), vec2(0.999));
        vec2 c1 = clamp(uv - off, vec2(0.001), vec2(0.999));
        float s0 = (linEyeZ0 - linearEyeZ(textureLod(uOpaqueDepth, c0, 0.0).r, nearP, farP)) * 2.0;
        float s1 = (linEyeZ0 - linearEyeZ(textureLod(uOpaqueDepth, c1, 0.0).r, nearP, farP)) * 2.0;
        float angle = clamp01(0.5 - s0) + clamp01(0.5 - s1);
        float dist  = clamp01(0.5 * s0 - 1.0) + clamp01(0.5 * s1 - 1.0);
        ao += clamp01(angle + dist);
    }
    return safePow(clamp01(ao * invPairs), 0.4);
}

// composite1 GetBloomFog (spec section 5.5)
float GetBloomFog(CompTime T, float lViewPos) {
    float e = 1.0 - exp(-lViewPos * (0.02 + 0.04 * float(T.isEyeInWater == 1)));
    float e2 = e * e;
    float bf = e2 * e2;
    float mult = (T.isEyeInWater != 1)
        ? ((T.rainFactor2 * 8.0 + 3.0 * (1.0 - T.sunFactor)) * T.eyeBrightnessM + T.caveFactor * 14.0)
        : 14.0;
    mult *= 0.9999996;
    return 1.0 + bf * mult;
}

// Exact closed-form integral of Comp VL step weight over [a, b] in [0, sampleCount]
float integrateCompVL(float a, float b, float distMult, float maxDist, float scMix, float uwConst, float invSC) {
    if (b <= a) return 0.0;
    float invMax = 3.0 / max(maxDist, 1e-4);
    float raw = mix(invMax * (0.5 * distMult * (b * b - a * a) + (b - a)), uwConst * (b - a), scMix);
    // Near-camera smoothstep1 fade for currentDist < 5.0 (average attenuation ~0.5)
    float u5 = clamp(4.0 / max(distMult, 1e-4), a, b);
    if (u5 > a) {
        float nearPart = mix(invMax * (0.5 * distMult * (u5 * u5 - a * a) + (u5 - a)), uwConst * (u5 - a), scMix);
        raw -= nearPart * 0.5;
    }
    return raw * invSC;
}

// composite1 GetVolumetricLight (exact Iris GetDepth(z, far=renderDist) + underwater VL tint + analytic integral)
vec3 evalCompVolumetricLight(CompTime T, vec2 uv, vec3 nViewPos, vec3 rdW,
                             float irisDepth0, float irisDepth1, float lViewPos,
                             float dWater, float waterMask, float nearP,
                             float dither, bool hasDepth, bool isSky) {
    if (abs(worldState.w) >= 0.5 || T.profile <= 0) return vec3(0.0);

    float vlTime = min(abs(T.SdotU) - 0.05, 0.15) / 0.15;
    if (vlTime <= 0.0) return vec3(0.0);

    // STAGE_COMPOSITE1 lightColor (spec section 2.1, noonFactorDM = noonFactor^2)
    vec3 noonVL   = vec3(0.4, 0.75, 1.3);
    vec3 sunsetVL = safePow3(vec3(0.62, 0.39, 0.24), vec3(1.5 + T.invNoonFactor)) * 6.8;
    float noonDM = T.noonFactor * T.noonFactor;
    vec3 clearVL = mix(sunsetVL, noonVL, noonDM);
    if (T.sunVisibility2 < 0.999) {
        clearVL = mix(vec3(0.08, 0.12, 0.23), clearVL, T.sunVisibility2);
    }
    vec3 vlColor = clearVL;
    if (T.rainFactor > 1e-4) {
        vec3 dayRainL   = vec3(0.21, 0.16, 0.13) * 0.85 + T.noonFactor * vec3(0.0, 0.02, 0.06);
        vec3 nightRainL = vec3(0.03, 0.035, 0.05) * (0.5 + 0.5 * VS_BRIGHT);
        vec3 rainVL     = mix(nightRainL, dayRainL, T.sunVisibility2) * 2.5;
        vlColor = mix(clearVL, rainVL, T.rainFactor);
    }
    vec3 vlColorRaw = vlColor;

    // Open-sky vlFactor = 0.0 (underwater = 1.0, spec section 5.6)
    float vlSceneIntensity = (T.isEyeInWater != 1) ? 0.0 : 1.0;
    float vlMult = 1.0;
    float lViewPos1 = min(lViewPos, T.renderDist * 4.0);

    if (T.sunVisibility < 0.5) {
        vlSceneIntensity = 0.0;
        vlMult *= 0.3 + 0.4 * T.rainFactor2 + 0.5 * max0(T.renderDist - lViewPos1) / T.renderDist;
        vlColor = safeNorm(safePow3(max(vlColor, vec3(1e-5)),
                  vec3(1.0 - max0(1.0 - 1.5 * T.nightFactor) + T.rainFactor)), vec3(0.5))
                * (0.0766 + 0.0766 * VS_BRIGHT);
    }

    float rainyNight = (1.0 - T.sunVisibility) * T.rainFactor;
    float VdotL = dot(rdW, T.lightDirW);
    float VdotU = rdW.y;
    float VdotLM = max0((VdotL + 1.0) * 0.5);
    float vumBase = smoothstep1(mix(pow2(1.0 - max0(VdotU)), 1.0, 0.5 * vlSceneIntensity));
    float vumExp  = min(lViewPos1 / T.renderDist, 1.0) * (3.0 - 2.0 * vlSceneIntensity);
    float VdotUM  = safePow(vumBase, vumExp);

    vlMult *= mix(VdotUM * VdotLM, 1.0, 0.4 * rainyNight) * vlTime
            * mix(T.invNoonFactor2 * 0.875 + 0.125, 1.0, max(vlSceneIntensity, T.rainFactor2));
    if (vlMult <= 1e-4) return vec3(0.0);

    float scFloat = (vlSceneIntensity < 0.5) ? 10.0 : 20.0;
    float invSC = 1.0 / scFloat;
    float viewFactor = 1.0 - 0.7 * pow2(dot(nViewPos.xy, nViewPos.xy));
    float maxDist = mix(max(T.renderDist, 96.0) * 0.55, 80.0, vlSceneIntensity) * viewFactor;
    float distMult = maxDist / (scFloat + 1.0);
    float maxCurrentDist = min(irisDepth1, maxDist);
    float scMix = max(T.rainFactor, vlSceneIntensity);
    float uwConst = (T.isEyeInWater != 1) ? 1.0 : 0.85;

    // Project exact Comp lightDirW for radial occlusion on opaque terrain facing the sun
    bool useRadial = false;
    vec2 sunUv = vec2(0.5);
    if (hasDepth && !isSky && waterMask <= 0.5 && irisDepth1 > 6.0 && VdotL > 0.2) {
        vec4 scp = gbufferProjection * vec4(mat3(gbufferModelView) * T.lightDirW * 100.0, 1.0);
        if (scp.w > 0.001) {
            sunUv = (scp.xy / scp.w) * 0.5 + 0.5;
            useRadial = (sunUv.x > -0.5 && sunUv.x < 1.5 && sunUv.y > -0.5 && sunUv.y < 1.5);
        }
    }

    vec3 accum = vec3(0.0);
    if (!useRadial) {
        // Zero-fetch, zero-noise exact TAA-converged integral (with underwater water-shadow split)
        float invDM = 1.0 / max(distMult, 1e-4);
        float uMax = clamp((maxCurrentDist - 1.0) * invDM, 0.0, scFloat);
        if (waterMask > 0.001 && irisDepth0 < maxCurrentDist) {
            float uW = clamp((irisDepth0 - 1.0) * invDM, 0.0, uMax);
            float iAir = integrateCompVL(0.0, uW, distMult, maxDist, scMix, uwConst, invSC);
            float iUw  = integrateCompVL(uW, uMax, distMult, maxDist, scMix, uwConst, invSC);
            // Exact Comp shadow.glsl shadowcolor1 * translucentMult for ocean tint #3F76E4
            // normalize(sqrt1(0.247, 0.463, 0.894)) * (0.24, 0.22, 0.26) = (0.0803, 0.1211, 0.1987)
            // normalize(sqrt2(0.247, 0.463, 0.894)) * (1.0, 0.88, 1.0)   = (0.447, 0.532, 0.659)
            vec3 c2 = min(vec3(0.0803, 0.1211, 0.1987) * (0.58 * (1.0 + T.sunVisibility - T.rainFactor)), vec3(1.0));
            vec3 c2s = c2 * 4.0;
            vec3 vlReducer = (T.sunVisibility >= 0.5) ? inversesqrt(max(vlColorRaw, vec3(1e-4))) : vec3(1.0);
            float tf = min1(dWater / T.renderDist);
            vec3 transl = mix(vec3(0.447, 0.532, 0.659), vec3(1.0), pow2(pow2(tf)));
            vec3 uwTint = (c2s * c2s) * vlReducer * transl;
            accum = vec3(iAir) + uwTint * iUw;
        } else {
            accum = vec3(integrateCompVL(0.0, uMax, distMult, maxDist, scMix, uwConst, invSC));
        }
    } else {
        int probeCount = (T.profile == 1) ? 5 : 6;
        float invPC = 1.0 / float(probeCount);
        float visSum = 0.0;
        for (int i = 0; i < 6; i++) {
            if (i >= probeCount) break;
            float u = (float(i) + dither) * invPC;
            float currentDist = u * scFloat * distMult + 1.0;
            if (currentDist > maxCurrentDist) break;
            float sampleMult = mix((currentDist / max(maxDist, 1e-4)) * 3.0, uwConst, scMix) * invPC;
            if (currentDist < 5.0) sampleMult *= smoothstep1(currentDist * 0.2);
            vec2 probeUv = clamp(mix(uv, sunUv, u * 0.32), vec2(0.001), vec2(0.999));
            float zP = textureLod(uOpaqueDepth, probeUv, 0.0).r;
            float vis = 1.0;
            if (zP < 0.99995) {
                float dP = linearEyeZ(zP, nearP, T.renderDist);
                vis = smoothstep(currentDist * 0.65, currentDist * 1.15, dP);
            }
            visSum += vis * sampleMult;
        }
        accum = vec3(visSum);
    }

    // Final color shaping (spec section 5.6)
    vlColor = safePow3(vlColor, vec3(0.5 + (0.5 + 0.25 * T.sunVisibility) * T.invNoonFactor * T.invRainFactor + 0.3 * T.rainFactor));
    vlColor *= 1.0 - (0.3 + 0.3 * T.noonFactor) * T.rainFactor - 0.5 * rainyNight
             + T.sunVisibility * T.invNoonFactor2 * T.invRainFactor;

    vec3 vl = max(accum * vlColor * vlMult, vec3(0.0));
    if (T.isEyeInWater == 1) {
        vl *= vec3(0.3226, 0.3816, 0.4743);
    }
    return vl;
}

vec3 sampleBloomLin(vec2 uv, bool eyeInWater) {
    vec3 s = max(textureLod(uHdr, clamp(uv, vec2(0.001), vec2(0.999)), 0.0).rgb, vec3(0.0));
    if (eyeInWater) s *= vec3(0.68, 0.7395, 0.8245);
    return min(safePow3(s, vec3(2.2)), vec3(16.0));
}

// Warp-coalesced fixed 8-tap dual-ring linear bloom + reused centerLin (matches composite4/5 weight 0.556416)
vec3 evalCompBloom(CompTime T, vec2 uv, vec3 centerLin, float bloomFog) {
    float resScale = max(screenSize.y * (1.0 / 1080.0), 1.0);
    vec2 r1 = screenSize.zw * (14.0 * resScale);
    bool uw = (T.isEyeInWater == 1);
    vec3 ring = sampleBloomLin(uv + vec2( r1.x,  r1.y), uw)
              + sampleBloomLin(uv + vec2(-r1.x,  r1.y), uw)
              + sampleBloomLin(uv + vec2( r1.x, -r1.y), uw)
              + sampleBloomLin(uv + vec2(-r1.x, -r1.y), uw);
    vec3 blur = (min(centerLin, vec3(16.0)) * 0.12 + ring * 0.22) * COMP_BLOOM_SUM * bloomFog;

    // Add wide 6-level thresholded sun/emissive halo from shared v3 bloom pyramid
    if (extra[16].z > 0.5) {
        vec3 b = max(textureLod(uBloom, uv, 0.0).rgb, vec3(0.0));
        if (b.r + b.g + b.b > 1e-4) {
            blur += min(safePow3(b * 1.15, vec3(2.2)), vec3(18.0)) * 0.35 * bloomFog;
        }
    }
    return blur;
}

// Exact DoCompTonemap (modified Lottes 2016) + DoBSLColorSaturation (spec sections 8.3 & 8.4)
vec3 DoCompTonemapAndSat(vec3 linCol) {
    vec3 color = max(linCol, vec3(0.0));
    float initialLuminance = dot(color, vec3(0.299, 0.587, 0.114));
    vec3 ca = safePow3(color, vec3(1.05));
    vec3 colorOut = ca / max(ca * 0.9190384525 + 0.7186596924, vec3(1e-6));

    // Exact IEC 61966-2-1 sRGB encoding
    vec3 srgbHi = 1.055 * safePow3(colorOut, vec3(1.0 / 2.4)) - 0.055;
    vec3 srgbLo = 12.92 * colorOut;
    colorOut = mix(srgbHi, srgbLo, vec3(lessThan(colorOut, vec3(0.0031308))));

    // Dark lift (note: edge0 < edge1 strictly for GLSL 4.1 Core / Metal safety!)
    float darkLift = 1.0 - smoothstep(0.0, 0.1, initialLuminance);
    colorOut = mix(colorOut, safePow3(color, vec3(1.0 / 2.2)), darkLift * 0.75);

    // Path to white
    float whitePath = smoothstep(0.0, 16.0, initialLuminance);
    colorOut = mix(colorOut, vec3(1.0), whitePath);

    // Dark desaturation
    colorOut = mix(colorOut, vec3(GetLuminance(colorOut)), darkLift * 0.25);

    colorOut = clamp(colorOut, vec3(0.0), vec3(1.0));

    // DoBSLColorSaturation (T_SATURATION = 1.0, T_VIBRANCE = 1.0 -> average gray * 0.07)
    float gray = (colorOut.r + colorOut.g + colorOut.b) / 3.0;
    colorOut = colorOut * 1.07 - gray * 0.07;
    return clamp(colorOut, vec3(0.0), vec3(1.0));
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
    if (ctrl.w < 0.5) {
        fragColor = vec4(finite01(textureLod(uHdr, uv, 0.0).rgb), 1.0);
        return;
    }

    CompTime T = evalCompTime();
    float nearP  = max(clipPlanes.x, 0.01);
    float farP   = max(clipPlanes.y, T.renderDist);
    float aspect = (clipPlanes.z > 0.01) ? clipPlanes.z : (screenSize.x / max(screenSize.y, 1.0));

    // 1. Underwater distortion (final.glsl)
    vec2 texCoordM = uv;
    if (T.isEyeInWater == 1) {
        texCoordM = clamp(uv + 0.0007 * sin((uv.x + uv.y) * 25.0 + T.frameTime * 3.0), vec2(0.0), vec2(1.0));
    }

    // 2. Sample gamma-like HDR scene & opaque depth
    vec3 rawColor = max(textureLod(uHdr, texCoordM, 0.0).rgb, vec3(0.0));
    vec3 color = rawColor;
    float z0 = textureLod(uOpaqueDepth, texCoordM, 0.0).r;
    bool hasDepth = (T.profile >= 1 && z0 > 0.0);
    bool isSky = (!hasDepth) || (z0 >= 0.99995);

    // 2b. Contrast-gated 4-tap diagonal sub-pixel AA on non-sky pixels (mirrors Comp TAA_MODE=1 + FXAA_STRENGTH=75).
    // Operates in Complementary's gamma-like space on the <= 1.5 base so bright HDR glints stay sharp;
    // isOpaque below still reads rawColor so terrain silhouettes are never misclassified as translucent.
    if (!isSky && T.isEyeInWater != 1) {
        vec2 tx = screenSize.zw;
        vec3 base0 = min(color, vec3(1.5));
        vec3 cNW = clamp(textureLod(uHdr, texCoordM + vec2(-tx.x, -tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cNE = clamp(textureLod(uHdr, texCoordM + vec2( tx.x, -tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cSW = clamp(textureLod(uHdr, texCoordM + vec2(-tx.x,  tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        vec3 cSE = clamp(textureLod(uHdr, texCoordM + vec2( tx.x,  tx.y), 0.0).rgb, vec3(0.0), vec3(1.5));
        float lM  = GetLuminance(base0);
        float lNW = GetLuminance(cNW);
        float lNE = GetLuminance(cNE);
        float lSW = GetLuminance(cSW);
        float lSE = GetLuminance(cSE);
        float lMin = min(lM, min(min(lNW, lNE), min(lSW, lSE)));
        float lMax = max(lM, max(max(lNW, lNE), max(lSW, lSE)));
        float contrast = (lMax - lMin) / max(lMax, 0.25);
        if (contrast > 0.04) {
            float aaBlend = smoothstep(0.04, 0.18, contrast) * 0.45;
            vec3 avgDiag = (cNW + cNE + cSW + cSE) * 0.25;
            color = (color - base0) + mix(base0, avgDiag, aaBlend);
        }
    }

    vec4 vpFar = gbufferProjectionInverse * vec4(texCoordM * 2.0 - 1.0, 1.0, 1.0);
    vec3 viewDirV = vpFar.xyz / (abs(vpFar.w) > 1e-6 ? vpFar.w : 1.0);
    vec3 nViewPos = safeNorm(viewDirV, vec3(0.0, 0.0, -1.0));
    vec3 rdW = safeNorm((gbufferModelViewInverse * vec4(nViewPos, 0.0)).xyz, vec3(0.0, 0.0, -1.0));

    float linEyeZ0 = isSky ? (T.renderDist * 4.0) : linearEyeZ(z0, nearP, farP);
    float lViewPos = linEyeZ0 / max(-nViewPos.z, 0.05);

    float dither = fract(textureLod(uPackNoise, gl_FragCoord.xy / 128.0, 0.0).b + GOLDEN_RATIO * T.frameMod);

    // 3. deferred1 SSAO (opaque terrain pixels only, skipped on sky/hand/water; reuse opq fetch for VL water mask)
    float isOpaque = 1.0;
    float ssaoFactor = 1.0;
    if (hasDepth && !isSky) {
        vec3 opq = max(textureLod(uOpaqueHdr, texCoordM, 0.0).rgb, vec3(0.0));
        isOpaque = 1.0 - smoothstep(0.005, 0.05, length(rawColor - opq));
        float maxSsaoZ = (T.profile == 1) ? 85.0 : 120.0;
        if (z0 > 0.56 && isOpaque > 0.01 && linEyeZ0 < maxSsaoZ) {
            int ssaoPairs = (T.profile == 1) ? 2 : 4;
            float ssao = evalCompSSAO(texCoordM, linEyeZ0, nearP, farP, aspect, dither, ssaoPairs);
            float distFade = 1.0 - smoothstep(maxSsaoZ - 30.0, maxSsaoZ, linEyeZ0);
            ssaoFactor = mix(1.0, ssao, isOpaque * distFade);
            color *= ssaoFactor;
        }
    }

    // 4. composite1 underwater post-multiply (BEFORE pow(2.2), spec section 5.7)
    if (T.isEyeInWater == 1) {
        if (isSky) {
            vec3 fogColor = max(extra[19].rgb, vec3(1e-5));
            color = safePow3(fogColor, vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
        }
        color *= vec3(0.68, 0.7395, 0.8245);
    }

    // 5. Linearize ONCE (spec color-space invariant)
    vec3 baseLin = safePow3(cleanHDR(color), vec3(2.2));
    vec3 linColor = baseLin;

    // 6. Add composite1 volumetric light in linear space
    // Exact Iris GetDepth(z, far=renderDist) and sea-level water surface split (y = 62.88)
    float irisDepth1 = isSky ? T.renderDist : linearEyeZ(z0, nearP, T.renderDist);
    float irisDepth0 = irisDepth1;
    float dWater = lViewPos;
    float waterMask = 0.0;
    if (T.isEyeInWater == 0 && !isSky && isOpaque < 0.99 && rdW.y < -1e-4 && cameraPos.y > 62.4) {
        float yOpaque = cameraPos.y + rdW.y * lViewPos;
        waterMask = (1.0 - isOpaque) * smoothstep(63.1, 62.85, yOpaque) * smoothstep(62.4, 62.9, cameraPos.y);
        if (waterMask > 0.001) {
            dWater = max((62.88 - cameraPos.y) / rdW.y, nearP);
            float ezWater = clamp(dWater * max(-nViewPos.z, 0.05), nearP, linEyeZ0);
            float id0 = 1.0 / max(1.0 / ezWater - 1.0 / farP + 1.0 / T.renderDist, 1e-5);
            irisDepth0 = mix(irisDepth1, min(id0, irisDepth1), waterMask);
        }
    }
    vec3 vl = evalCompVolumetricLight(T, texCoordM, nViewPos, rdW, irisDepth0, irisDepth1,
                                      lViewPos, dWater, waterMask, nearP, dither, hasDepth, isSky);
    linColor += vl;

    // 7. composite4/5 bloom (GetBloomFog divides back out of linColor, stays inside blur)
    float bloomFog = GetBloomFog(T, min(lViewPos, T.renderDist * 2.0));
    vec3 blur = evalCompBloom(T, texCoordM, baseLin, bloomFog);
    bool v4BloomMod = (uV4Knobs2.x > 0.001 && abs(uV4Knobs2.x - 1.0) > 1e-4);
    bool v4FogMod   = (abs(worldState.w) < 0.5 && T.isEyeInWater == 0 && uV4Knobs2.y > 0.001 && abs(uV4Knobs2.y - 1.0) > 1e-4);
    vec3 linBase = (v4BloomMod || v4FogMod) ? mix(linColor, blur, 0.12) : vec3(0.0);
    if (v4BloomMod) {
        float bm = clamp(uV4Knobs2.x, 0.0, 3.0);
        float wB = (bm <= 1.0) ? (0.12 * bm) : min(0.12 + (bm - 1.0) * 0.14, 0.36);
        linColor = mix(linColor, blur, wB);
        if (bm > 1.0) {
            float extraB = bm - 1.0;
            linColor += max(blur - vec3(0.45), vec3(0.0)) * (extraB * 0.65);
            if (extra[16].z > 0.5) {
                vec3 bh = max(textureLod(uBloom, texCoordM, 0.0).rgb, vec3(0.0));
                linColor += min(safePow3(bh * 1.15, vec3(2.2)), vec3(18.0)) * (extraB * 0.45);
            }
        }
    } else {
        linColor = mix(linColor, blur, 0.12);
    }

    // 7b. Depth-aware atmospheric mist override (exact 0-bit no-op at default fogMul == 1.0)
    if (v4FogMod) {
        float fm = clamp(uV4Knobs2.y, 0.0, 3.0);
        vec3 mcFogLin = safePow3(max(extra[19].rgb, vec3(0.0)), vec3(2.2));
        vec3 mistDay = mix(vec3(0.42, 0.58, 0.86), mcFogLin * 0.85, 0.50);
        vec3 mistSunset = vec3(0.88, 0.40, 0.16);
        vec3 mistNight = vec3(0.04, 0.07, 0.15);
        vec3 mistCol = mix(mistNight, mix(mistSunset, mistDay, T.noonFactor), T.sunVisibility);
        float sDot = max0(dot(rdW, T.lightDirW));
        float sDot2 = sDot * sDot;
        float sunScat = sDot2 * sDot2 * T.sunVisibility * (1.0 - T.noonFactor * 0.65) * T.invRainFactor;
        mistCol += vec3(0.55, 0.28, 0.10) * sunScat;
        mistCol = mix(mistCol, vec3(GetLuminance(mistCol)) * vec3(0.82, 0.90, 1.02), T.rainFactor * 0.7);
        mistCol *= mix(0.35, 1.0, T.eyeBrightnessM);
        if (fm > 1.0) {
            float extraFog = fm - 1.0;
            float fogF = 0.0;
            if (!isSky && z0 > 0.56) {
                float hBias = mix(0.65, 1.0, exp(-max(rdW.y * lViewPos + cameraPos.y - 68.0, 0.0) * 0.012));
                fogF = min(1.0 - exp(-max(lViewPos - 8.0, 0.0) * (0.0115 * extraFog) * hBias), 0.90);
            } else if (isSky && hasDepth) {
                fogF = exp(-max0(rdW.y) * 14.0) * min(extraFog * 0.28, 0.52);
            }
            linColor = mix(linColor, mistCol, fogF);
        } else if (!isSky && z0 > 0.56) {
            float clearAmt = (1.0 - fm) * clamp((lViewPos - 16.0) / 110.0, 0.0, 1.0) * 0.22;
            linColor = max(linColor + (linColor - mistCol * 0.65) * clearAmt, vec3(0.0));
        }
    }

    // 8. DoCompTonemap + DoBSLColorSaturation
    vec3 outCol = DoCompTonemapAndSat(linColor);

    // 9. final.glsl sharpening (non-TAA branch: IMAGE_SHARPENING * 0.5 = 2.5; pack quirk: both axes use 1/viewWidth!)
    // Apply matching ssaoFactor to nAvg so SSAO crevices are not over-amplified against un-SSAO'd uHdr neighbors.
    if (T.profile >= 2) {
        float dx = screenSize.z;
        vec3 nAvg = (max(textureLod(uHdr, clamp(texCoordM + vec2( dx, 0.0), vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0))
                   + max(textureLod(uHdr, clamp(texCoordM + vec2(0.0,  dx), vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0))
                   + max(textureLod(uHdr, clamp(texCoordM + vec2(-dx, 0.0), vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0))
                   + max(textureLod(uHdr, clamp(texCoordM + vec2(0.0, -dx), vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0))) * (0.25 * ssaoFactor);
        if (T.isEyeInWater == 1) nAvg *= vec3(0.68, 0.7395, 0.8245);
        vec3 avgLin = mix(safePow3(cleanHDR(nAvg), vec3(2.2)) + vl, blur, 0.12);
        if (v4BloomMod || v4FogMod) avgLin = max(avgLin + (linColor - linBase), vec3(0.0));
        vec3 outAvg = DoCompTonemapAndSat(avgLin);
        outCol = clamp(outCol * 1.125 - 0.125 * outAvg, vec3(0.0), vec3(1.0));
    }

    // 10. Vignette (VIGNETTE_R)
    vec2 vd = texCoordM - 0.5;
    outCol *= 1.0 - dot(vd, vd) * (1.0 - GetLuminance(outCol));

    // 11. Final dither (note exact -0.25 bias from final.glsl)
    outCol += (textureLod(uPackNoise, uv * screenSize.xy / 128.0, 0.0).b - 0.25) / 128.0;

    fragColor = vec4(applyV4Knobs(finite01(outCol)), 1.0);
}