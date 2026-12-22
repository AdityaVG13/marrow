#version 410 core
#define SHADER_STYLE 1
// Bloodstream v4 - Complementary r5.7.1 dedicated half-res volumetric clouds pass.
// Clean-room implementation targeting OpenGL 4.1 Core (no #include, no binding=).
// Operates in Complementary gamma-like (~2.2) space (linearized once in final_hdr).
// Output: .rgb = premultiplied cloud color (colorSample * alpha), .a = 1.0 - alpha.
//   SHADER_STYLE 1 -> Reimagined blocky rounded-voxel clouds (uPackAux.b 256x256)
//   SHADER_STYLE 4 -> Unbound 4-octave Noise3D volumetric clouds (uPackNoise.r 128x128)

#if SHADER_STYLE == 1
    #define CLOUD_STYLE 1
    #define COMP_SUN_PATH_ROT 0.0
#else
    #define CLOUD_STYLE 3
    #define COMP_SUN_PATH_ROT -40.0
#endif

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;      // unit 7
uniform sampler2D uPackNoise;  // unit 11: shaders/lib/textures/noise.png (128x128 RGB)
uniform sampler2D uPackAux;    // unit 12: shaders/lib/textures/cloud-water.png (256x256 RGBA)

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
const float DEG2RAD      = 0.01745329251994;
const float VS_BRIGHT    = 0.5;   // MC default options.txt gamma
const float CLOUD_ALT    = 192.0; // cloudAlt1i
const float DIST_THRESH  = 4000.0;

float min1(float x) { return min(x, 1.0); }
float max0(float x) { return max(x, 0.0); }
float clamp01(float x) { return clamp(x, 0.0, 1.0); }
float pow2(float x) { return x * x; }
float pow1_5(float x) { float o = 1.0 - x; return x - x * o * o; }
float sqrt1(float x) { return x * (2.0 - x); }
float sqrt2(float x) { float o = max0(1.0 - x); float o2 = o * o; return 1.0 - o2 * o2; }
float sqrt3(float x) { float o = max0(1.0 - x); float o2 = o * o; float o4 = o2 * o2; return 1.0 - o4 * o4; }
float smoothstep1(float x) { return x * x * (3.0 - 2.0 * x); }
float GetLuminance(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

float safePow(float x, float e) { return pow(max(x, 0.0), e); }
vec3 safePow3(vec3 c, vec3 e) { return pow(max(c, vec3(0.0)), e); }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 cleanHDR(vec3 c) {
    if (any(isnan(c)) || any(isinf(c))) c = vec3(0.0);
    return clamp(c, vec3(0.0), vec3(64.0));
}

struct CompTime {
    float timeAngle;
    float noonFactor;
    float nightFactor;
    float invNightFactor;
    float invNoonFactor;
    float invNoonFactor2;
    vec3  sunDirW;
    vec3  lightDirW;
    float SdotU;
    float sunFactor;
    float sunVisibility;
    float sunVisibility2;
    float shadowTime;
    float rainStrength;
    float rainFactor;
    float rainFactor2;
    float invRainFactor;
    float syncedTime;
    float frameMod;
    float eyeBrightnessM;
    float caveFactor;
    int   isEyeInWater;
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
    T.invNightFactor = 1.0 - T.nightFactor;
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
    float st1 = abs(T.sunVisibility - 0.5) * 2.0;
    float st2 = st1 * st1;
    T.shadowTime = st2 * st2;

    T.rainStrength  = clamp01(worldState.y);
    T.rainFactor    = T.rainStrength;
    T.rainFactor2   = T.rainFactor * T.rainFactor;
    T.invRainFactor = 1.0 - T.rainFactor;

    float modDay = floor(mod(extra[17].y, 100.0) + 5.0);
    T.syncedTime = (extra[17].x + modDay * 24000.0) * 0.05;
    T.frameMod   = mod(clipPlanes.w, 3600.0);

    T.eyeBrightnessM = clamp01(extra[18].w / 240.0);
    T.caveFactor     = clamp(1.0 - cameraPos.y / 61.9, 0.0, 1.0 - T.eyeBrightnessM);
    T.isEyeInWater   = int(floor(playerState.x + 0.5));
    return T;
}

struct SkyPalette {
    vec3 dayUp;
    vec3 dayMid;
    vec3 dayDown;
    vec3 sunsetDownP;
    vec3 nightUp;
    vec3 nightMid;
    vec3 nightDown;
    vec3 caveFog;
    vec3 waterFog;
};

SkyPalette evalSkyPalette(CompTime T, vec3 skyColor, vec3 fogColor) {
    SkyPalette P;
    vec3 skySqrt = sqrt(max(skyColor, vec3(0.0)));
    float invRainStr2 = pow2(1.0 - T.rainStrength);
    vec3 skyM  = mix(max(skySqrt, vec3(0.63, 0.67, 0.73)), skySqrt, invRainStr2);
    vec3 skyM2 = mix(max(skyColor, T.sunFactor * vec3(0.265, 0.295, 0.35)), skyColor, invRainStr2);

    vec3 nuscW = vec3( 0.1,  0.0,  0.1);
    vec3 nmscW = vec3(-0.1, -0.4, -0.6)  + vec3(0.0, 0.06, 0.12) * T.noonFactor;
    vec3 ndscW = vec3(-0.15,-0.3, -0.42) + vec3(0.0, 0.02, 0.08) * T.noonFactor;

    vec3 noonUp   = safePow3(skyM, vec3(2.9)) * (vec3(0.85, 0.92, 0.81) + T.rainFactor * nuscW);
    vec3 noonMid  = safePow3(skyM, vec3(1.5)) * (vec3(1.3) + T.rainFactor * nmscW) + noonUp * 0.65;
    vec3 noonDown = skyM * (vec3(0.9) + T.rainFactor * ndscW) + noonUp * 0.25;

    vec3 sunsetUp    = skyM2 * (vec3(0.72, 0.522, 0.47) + vec3(0.1, 0.2, 0.35) * T.rainFactor2);
    vec3 sunsetMid   = skyM2 * (vec3(1.8,  1.3,   1.2)  + vec3(0.15, 0.25, -0.05) * T.rainFactor2);
    vec3 sunsetDownP = vec3(1.45, 0.86, 0.5) - vec3(0.8, 0.3, 0.0) * T.rainFactor;
    vec3 sunsetDown  = sunsetDownP * 0.5 + 0.25 * sunsetMid;

    P.dayUp       = mix(noonUp,   sunsetUp,   T.invNoonFactor2);
    P.dayMid      = mix(noonMid,  sunsetMid,  T.invNoonFactor2);
    P.dayDown     = mix(noonDown, sunsetDown, T.invNoonFactor2);
    P.sunsetDownP = sunsetDownP;

    vec3 nightColFactor = 0.9 * vec3(0.07, 0.14, 0.24) * (1.0 - 0.5 * T.rainFactor) + skyColor;
    P.nightUp   = safePow3(nightColFactor, vec3(0.90)) * 0.45;
    P.nightMid  = sqrt(max(P.nightUp, vec3(0.0))) * 0.65;
    P.nightDown = P.nightMid * vec3(0.82, 0.82, 0.88);

    P.caveFog  = vec3(0.13, 0.13, 0.15) * (0.7 + 0.3 * VS_BRIGHT);
    P.waterFog = safePow3(max(fogColor, vec3(1e-5)), vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
    return P;
}

vec3 GetSky(CompTime T, SkyPalette P, float VdotU, float VdotS, float dither, bool doGlare) {
    float nfS2 = sqrt2(T.nightFactor);
    float nfM  = sqrt2(nfS2) * 0.4;
    float VdotSM1 = pow2(max0(VdotS));
    float VdotSM2 = pow2(VdotSM1);
    float VdotSM3 = pow2(pow2(max0(-VdotS)));
    float VdotSML = (T.sunVisibility > 0.5) ? VdotS : -VdotS;
    float VdotUmax0  = max0(VdotU);
    float VdotUmax0M = 1.0 - pow2(VdotUmax0);

    vec3 upColor     = mix(P.nightUp  * (1.5 - 0.5 * nfS2 + nfM * VdotSM3 * 1.5), P.dayUp, T.sunFactor);
    vec3 middleColor = mix(P.nightMid * (3.0 - 2.0 * nfS2), P.dayMid * (1.0 + VdotSM2 * 0.3), T.sunFactor);
    vec3 downColor   = mix(P.nightDown, P.dayDown, (T.sunFactor + T.sunVisibility) * 0.5);

    float VdotUM1 = pow2(1.0 - VdotUmax0);
    VdotUM1 = safePow(VdotUM1, 1.0 - VdotSM2 * 0.4);
    VdotUM1 = mix(VdotUM1, 1.0, T.rainFactor2 * 0.15);
    vec3 finalSky = mix(upColor, middleColor, VdotUM1);

    float VdotUM2 = smoothstep1(pow2(1.0 - abs(VdotU)));
    VdotUM2 *= (0.7 - nfM + VdotSM1 * (0.3 + nfM)) * T.invNoonFactor * T.sunFactor;
    finalSky = mix(finalSky, P.sunsetDownP * (1.0 + VdotSM1 * 0.3), VdotUM2 * T.invRainFactor);

    float VdotUM3 = smoothstep1(min(max0(-VdotU + 0.08) / 0.35, 1.0));
    vec3 sgm = vec3(VdotUM3 * VdotUM3, sqrt1(VdotUM3), sqrt3(VdotUM3));
    sgm = mix(vec3(VdotUM3), sgm, 0.75 - 0.5 * T.rainFactor);
    finalSky = mix(finalSky, downColor, sgm);

    if (T.isEyeInWater == 1) {
        finalSky = mix(finalSky * 3.0, P.waterFog, VdotUmax0M);
    }

    if (doGlare && VdotSML > 0.0) {
        float glareScatter = 3.0 * (2.0 - clamp01(VdotS * 1000.0));
        float VdotSM4 = safePow(abs(VdotS), glareScatter);
        const float visfactor = 0.075;
        float glare = (visfactor / max(1.0 - (1.0 - visfactor) * VdotSM4, 1e-5) - visfactor) * 0.7;
        glare *= 1.0 - 0.6 * T.rainFactor;

        vec3 glareColor = mix(vec3(0.38, 0.4, 0.5) * 0.3,
                              vec3(1.5, 0.7, 0.3) + vec3(0.0, 0.5, 0.5) * T.noonFactor,
                              T.sunVisibility);
        glareColor += float(T.isEyeInWater == 1) * T.sunVisibility * vec3(7.0);
        glareColor  = mix(glareColor, vec3(GetLuminance(glareColor)), 0.5 * T.rainFactor);
        finalSky += glareColor * glare * T.shadowTime;
    }

    finalSky = mix(finalSky, P.caveFog, T.caveFactor * VdotUmax0M);
    finalSky += (dither - 0.5) / 128.0;
    return finalSky;
}

void evalDeferredLightColors(CompTime T, vec3 skyColor, out vec3 lightColor, out vec3 ambientColor) {
    vec3 noonLight   = vec3(0.65, 0.55, 0.375) * 2.05;
    vec3 noonAmb     = safePow3(max(skyColor, vec3(0.0)), vec3(0.75)) * 0.85;
    vec3 sunsetLight = safePow3(vec3(0.64, 0.45, 0.3), vec3(1.5 + T.invNoonFactor)) * 5.0;
    vec3 sunsetAmb   = noonAmb * vec3(1.21, 0.92, 0.76) * 0.95;
    // DEFERRED1 nightClearLightColor (no vsBrightness factor!)
    vec3 nightLight  = 0.9 * vec3(0.11, 0.14, 0.20);
    vec3 nightAmb    = 0.9 * vec3(0.09, 0.12, 0.17) * (1.55 + VS_BRIGHT * 0.77);

    vec3 dayRainLight   = vec3(0.21, 0.16, 0.13) * 0.85 + T.noonFactor * vec3(0.0, 0.02, 0.06);
    vec3 dayRainAmb     = vec3(0.2, 0.2, 0.25) * (1.8 + 0.5 * VS_BRIGHT);
    vec3 nightRainLight = vec3(0.03, 0.035, 0.05) * (0.5 + 0.5 * VS_BRIGHT);
    vec3 nightRainAmb   = vec3(0.16, 0.20, 0.3)   * (0.75 + 0.6 * VS_BRIGHT);

    vec3 dayLight   = mix(sunsetLight, noonLight, T.noonFactor);
    vec3 dayAmb     = mix(sunsetAmb,   noonAmb,   T.noonFactor);
    vec3 clearLight = mix(nightLight,  dayLight,  T.sunVisibility2);
    vec3 clearAmb   = mix(nightAmb,    dayAmb,    T.sunVisibility2);
    vec3 rainLight  = mix(nightRainLight, dayRainLight, T.sunVisibility2) * 2.5;
    vec3 rainAmb    = mix(nightRainAmb,   dayRainAmb,   T.sunVisibility2);

    lightColor   = mix(clearLight, rainLight, T.rainFactor);
    ambientColor = mix(clearAmb,   rainAmb,   T.rainFactor);
}

#if CLOUD_STYLE == 1
// ---- Reimagined clouds (spec section 4.1) ----
vec2 GetRoundedCloudCoord(vec2 pos, float r) {
    vec2 coord = pos.yx + 0.5;
    vec2 s = sign(coord);
    coord = abs(coord) + 1.0;
    vec2 i = floor(coord);
    vec2 f = smoothstep(0.5 - r, 0.5 + r, coord - i);
    return (i + f - 0.5) * s / 256.0;
}

float Get2DCloudSample(vec2 pos) {
    return textureLod(uPackAux, GetRoundedCloudCoord(pos, 0.125), 0.0).b;
}

vec4 evalReimaginedClouds(CompTime T, SkyPalette P, vec3 cloudAmb, vec3 cloudLight,
                          vec3 nPlayerPos, float VdotS, float VdotU,
                          float minD, float maxD, float xzLen) {
    const float higherPlane = CLOUD_ALT + 4.2;
    const float invStretch  = 1.0 / 4.2;
    const float invDistThr  = 1.0 / DIST_THRESH;

    float cappedMax = min(maxD, DIST_THRESH / max(xzLen, 1e-4));
    float planeDif = max(maxD - minD, 0.01);
    int sampleCount = max(int(planeDif) / 8, 12);
    if (sampleCount > 64) {
        planeDif = max(cappedMax - minD, 0.01);
        sampleCount = min(max(int(planeDif) / 8, 12), 64);
    }
    float stepMult = planeDif / float(sampleCount);

    // Iris >= 1.8 C-style signed remainder precision wrap (modFactorM = int(256/0.07) = 3657)
    vec2 camI = floor(cameraPos.xz);
    vec2 camF = cameraPos.xz - camI;
    const float modFactorM = 3657.0;
    vec3 cCam = vec3(camI.x - trunc(camI.x / modFactorM) * modFactorM + camF.x,
                     cameraPos.y,
                     camI.y - trunc(camI.y / modFactorM) * modFactorM + camF.y);

    // Preserve exact Comp tracePos.y -= traceAdd.y phase (spec §4.1: xz leads y by 1 step).
    // Use deterministic dither = 0.5 (TAA mean) + 3-step bisection on hit (shifted +0.5 step)
    // to eliminate single-frame dither grain along voxel cloud faces/edges without TAA.
    float curD = minD + stepMult * 1.5;
    vec2 traceXZ = cCam.xz + curD * nPlayerPos.xz;
    vec2 mPos = vec2(traceXZ.x + CLOUD_ALT * 64.0, traceXZ.y - T.syncedTime) * 0.07;
    vec2 mAdd = nPlayerPos.xz * (stepMult * 0.07);
    float yStep = nPlayerPos.y * stepMult;
    float curY = cCam.y + (minD + stepMult * 0.5) * nPlayerPos.y;

    for (int i = 0; i < 64; i++) {
        if (i >= sampleCount || curD > cappedMax) break;
        float t = clamp(abs(CLOUD_ALT - curY) * invStretch, 0.001, 0.999);
        float t2 = t * t;
        float t4 = t2 * t2;
        float noise = textureLod(uPackAux, GetRoundedCloudCoord(mPos, 0.125), 0.0).b;
        if (noise > (t4 * t4) * 0.5 + 0.25) {
            if (i > 0) {
                float lo = -1.0;
                float hi = 0.0;
                for (int b = 0; b < 3; b++) {
                    float mid = 0.5 * (lo + hi);
                    float yM = curY + mid * yStep;
                    float tm = clamp(abs(CLOUD_ALT - yM) * invStretch, 0.001, 0.999);
                    float tm2 = tm * tm;
                    float tm4 = tm2 * tm2;
                    if (Get2DCloudSample(mPos + mid * mAdd) > (tm4 * tm4) * 0.5 + 0.25) {
                        hi = mid;
                    } else {
                        lo = mid;
                    }
                }
                // Expected TAA hit of uniform dither in [0, 1] is t_surface + 0.5 * stepMult
                float shift = hi + 0.5;
                curD += shift * stepMult;
                curY = clamp(curY + shift * yStep, CLOUD_ALT - 4.2, higherPlane);
                mPos += shift * mAdd;
            }
            float lTracePosXZ = curD * xzLen;
            float cs = safePow(max0(1.0 - (higherPlane - curY) * (1.0 / 8.4)), 0.8);
            float VdotSM1 = max0(T.sunVisibility > 0.5 ? VdotS : -VdotS);
            float csM = 1.0 - pow2(cs);
            // Exact TAA expectation (ign = 0.5) of InterleavedGradientNoiseForClouds()
            vec2 cLightAddXZ = T.lightDirW.xz * (0.08 * T.shadowTime);
            vec2 cPos = mPos + 1.5 * cLightAddXZ;
            float light = 2.0 - Get2DCloudSample(cPos) * csM;
            cPos += 0.5 * cLightAddXZ;
            light -= Get2DCloudSample(cPos) * csM;
            float cloudShading = (VdotSM1 * T.shadowTime * 0.25 + 0.5 * cs + 0.08) * light;

            vec3 colorSample = cloudAmb * 0.95 * (1.0 - 0.35 * cloudShading)
                             + cloudLight * (0.1 + cloudShading);
            vec3 cloudSkyColor = GetSky(T, P, VdotU, VdotS, 0.5, T.isEyeInWater == 0);
            float distRatio = (DIST_THRESH - lTracePosXZ) * invDistThr;
            float cloudFogFactor = pow2(clamp01(distRatio)) * 0.75;
            // On sky pixels skyFade == 1.0 -> skyMult1 = 1.0, skyMult2 = 0.66667
            colorSample = mix(cloudSkyColor, colorSample, cloudFogFactor * 0.66667);

            float alpha = sqrt(clamp(distRatio, 0.0, 0.75) * 1.33333);
            return vec4(colorSample, clamp01(alpha));
        }
        curD += stepMult;
        curY += yStep;
        mPos += mAdd;
    }
    return vec4(0.0);
}
#else
// ---- Unbound clouds (spec section 4.2) ----
float Noise3D(vec3 p) {
    p.z = fract(p.z) * 128.0;
    float iz = floor(p.z);
    float fz = fract(p.z);
    float a = textureLod(uPackNoise, p.xy + vec2(23.0, 29.0) * iz / 128.0, 0.0).r;
    float b = textureLod(uPackNoise, p.xy + vec2(23.0, 29.0) * (iz + 1.0) / 128.0, 0.0).r;
    return mix(a, b, fz);
}

float GetUnboundCloudNoise(vec3 tracePos, float cloudPlayerPosY, float syncedTime,
                           float rainFactor, float lTracePosXZ) {
    float thr = clamp(abs(CLOUD_ALT - tracePos.y) * (1.0 / 16.0), 0.001, 0.999);
    float t2 = thr * thr;
    float t4 = t2 * t2;
    float cutoff = (t4 * t4) * 0.2 + 0.25;
    float noiseMult = 1.14 * (0.8 + 0.1 * clamp01(-cloudPlayerPosY * (1.0 / 32.0)) + 0.40 * rainFactor);
    // Exact upper-bound early-out: total weight = 1 + 0.5 + 0.25 + 0.125 = 1.875, Noise3D <= 1.0
    const float invTotal = 1.0 / 1.875;
    float needSum = sqrt(cutoff / max(noiseMult, 1e-4)) * 1.875;

    vec3 p = tracePos * 0.00012;
    float wind = 0.0006 * syncedTime;
    float n = Noise3D(p - vec3(0.0, 0.0, wind));
    if (n + 0.875 <= needSum) return -1.0;

    p *= 3.0; wind *= 0.5;
    n += Noise3D(p - vec3(0.0, 0.0, wind)) * 0.5;
    if (n + 0.375 <= needSum) return -1.0;

    p *= 3.0; wind *= 0.5;
    n += Noise3D(p - vec3(0.0, 0.0, wind)) * 0.25;
    if (n + 0.125 <= needSum) return -1.0;

    // 4th octave is sub-pixel past 1600m; substitute exact texture mean (0.5 * 0.125 = 0.0625)
    if (lTracePosXZ < 1600.0) {
        p *= 3.0; wind *= 0.5;
        n += Noise3D(p - vec3(0.0, 0.0, wind)) * 0.125;
    } else {
        n += 0.0625;
    }

    return pow2(n * invTotal) * noiseMult - cutoff;
}

vec4 evalUnboundClouds(CompTime T, SkyPalette P, vec3 cloudAmb, vec3 cloudLight,
                       vec3 nPlayerPos, float VdotS, float VdotU, float dither,
                       float minD, float maxD, float xzLen) {
    const float cloudStretch  = 16.0;
    const float cloudTallness = 32.0;
    const float higherPlane   = CLOUD_ALT + cloudStretch;
    const float invDistThr    = 1.0 / DIST_THRESH;

    const float refStep = 32.0;
    float cappedMax = min(maxD, DIST_THRESH / max(xzLen, 1e-4));
    float planeDif = max(cappedMax - minD, 0.01);
    // Exact unboundClouds.glsl CLOUD_QUALITY == 2 stepMult = 32.0 (coarsened only right on the horizon
    // to cap iterations at 64). sky_full.fsh's rotated 5-tap upsample converges the blue-noise dither
    // without distorting vol.rgb weighting or doubling overhead steps.
    float stepMult = (planeDif > refStep * 60.0) ? (planeDif / 60.0) : refStep;
    float stepScale = stepMult * (1.0 / refStep);
    int sampleCount = min(int(planeDif / stepMult + dither + 1.0), 64);

    vec2 camI = floor(cameraPos.xz);
    vec2 camF = cameraPos.xz - camI;
    const float modFactorM = 8333.0;
    vec3 cCam = vec3(camI.x - trunc(camI.x / modFactorM) * modFactorM + camF.x,
                     cameraPos.y,
                     camI.y - trunc(camI.y / modFactorM) * modFactorM + camF.y);

    // Exact unboundClouds.glsl:120-126 tracePos.y -= traceAdd.y phase: xz leads y by +refStep (32 blocks)
    float curD = minD + stepMult * dither;
    vec3 traceAdd = nPlayerPos * stepMult;
    vec3 tracePos = vec3(cCam.x + (curD + refStep) * nPlayerPos.x,
                         cCam.y + curD * nPlayerPos.y,
                         cCam.z + (curD + refStep) * nPlayerPos.z);

    float VdotSM1  = max0(T.sunVisibility > 0.5 ? VdotS : -VdotS);
    float VdotSM1M = VdotSM1 * T.invRainFactor;
    float VdotSM2  = pow2(VdotSM1) * abs(T.sunVisibility - 0.5) * 2.0;
    float VdotSM3  = VdotSM2 * (2.5 + T.rainFactor) + 1.5 * T.rainFactor;
    float VdotSM4  = safePow(VdotSM1M, 100.0) * T.sunVisibility;
    float distExp  = 0.5 + 10.0 * safePow(abs(VdotSM1M), 90.0);

    vec3 cloudSkyColor = vec3(0.0);
    bool hasSky = false;
    vec4 vol = vec4(0.0);

    for (int i = 0; i < 64; i++) {
        if (i >= sampleCount) break;
        if (abs(tracePos.y - CLOUD_ALT) > cloudStretch + 1e-3) break;
        float lTracePosXZ = (curD + refStep) * xzLen;
        if (lTracePosXZ > DIST_THRESH) break;
        {
            float cloudNoise = GetUnboundCloudNoise(tracePos, tracePos.y - cCam.y, T.syncedTime, T.rainFactor, lTracePosXZ);
            if (cloudNoise > 0.00001) {
                if (!hasSky) {
                    cloudSkyColor = GetSky(T, P, VdotU, VdotS, dither, T.isEyeInWater == 0);
                    hasSky = true;
                }
                float opacityFactor = min1(cloudNoise * 8.0);
                float cs = (1.0 - (higherPlane - tracePos.y) * (1.0 / cloudTallness))
                         * (1.0 + 0.2 * VdotSM3 * (1.0 - opacityFactor) + VdotSM4);
                vec3 colorSample = cloudAmb * (0.4 + 0.6 * cs) + cloudLight * cs;

                float distRatio = (DIST_THRESH - lTracePosXZ) * invDistThr;
                float cloudDistFactor = clamp(distRatio, 0.0, 0.8) * 1.25;
                float cloudFogFactor = pow2(pow1_5(clamp01(distRatio)));
                // skyFade == 1.0 -> skyMult1 = 1.0, skyMult2 = 0.66667
                colorSample = mix(cloudSkyColor, colorSample, cloudFogFactor * (0.66667 * 0.72));

                vol.rgb = mix(vol.rgb, colorSample, 1.0 - min1(vol.a));
                vol.a += opacityFactor * safePow(cloudDistFactor, distExp) * stepScale;
                if (vol.a > 0.9) {
                    vol.a = 1.0;
                    break;
                }
            }
        }
        curD += stepMult;
        tracePos += traceAdd;
    }
    return vol;
}
#endif

void main() {
    // Only render clouds in the Overworld
    if (abs(worldState.w) >= 0.5 || ctrl.w < 0.5) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 vp = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    vec3 vd = vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
    vec3 nPlayerPos = safeNorm((gbufferModelViewInverse * vec4(vd, 0.0)).xyz, vec3(0.0, 0.25, 0.96));

    // Early-reject rays that miss the cloud slab before evaluating palettes/noise (~55% of screen)
#if CLOUD_STYLE == 1
    const float slabHalf = 4.2;
#else
    const float slabHalf = 16.0;
#endif
    if (abs(nPlayerPos.y) < 1e-4 && abs(cameraPos.y - CLOUD_ALT) > slabHalf) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    float invY = (abs(nPlayerPos.y) >= 1e-4) ? (1.0 / nPlayerPos.y) : (nPlayerPos.y >= 0.0 ? 1e4 : -1e4);
    float d0 = ((CLOUD_ALT - slabHalf) - cameraPos.y) * invY;
    float d1 = ((CLOUD_ALT + slabHalf) - cameraPos.y) * invY;
    float minD = max(min(d0, d1), 0.0);
    float maxD = max(d0, d1);
    float xzLen = length(nPlayerPos.xz);
    if (maxD < 0.0 || minD * xzLen > DIST_THRESH) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    CompTime T = evalCompTime();
    vec3 skyColor = max(extra[20].rgb, vec3(0.0));
    vec3 fogColor = max(extra[19].rgb, vec3(0.0));
    SkyPalette P = evalSkyPalette(T, skyColor, fogColor);

    vec3 lightColor, ambientColor;
    evalDeferredLightColors(T, skyColor, lightColor, ambientColor);

    vec3 cloudRainColor = mix(P.nightMid, P.dayMid, T.sunFactor);
    vec3 cloudAmb = mix(ambientColor * (T.sunVisibility2 * (0.55 + 0.17 * T.noonFactor) + 0.35),
                        cloudRainColor * 0.5, T.rainFactor);
#if CLOUD_STYLE == 1
    cloudAmb *= 1.0 - 0.25 * T.rainFactor;
#endif
    vec3 cloudLight = mix(lightColor * 1.3, cloudRainColor * 0.45, T.noonFactor * T.rainFactor);

    float VdotU = nPlayerPos.y;
    float VdotS = dot(nPlayerPos, T.sunDirW);

#if CLOUD_STYLE == 1
    vec4 cl = evalReimaginedClouds(T, P, cloudAmb, cloudLight, nPlayerPos, VdotS, VdotU, minD, maxD, xzLen);
#else
    float dither = fract(textureLod(uPackNoise, gl_FragCoord.xy / 128.0, 0.0).b + GOLDEN_RATIO * T.frameMod);
    vec4 cl = evalUnboundClouds(T, P, cloudAmb, cloudLight, nPlayerPos, VdotS, VdotU, dither, minD, maxD, xzLen);
#endif

    // Premultiplied gamma-like RGB + transmittance (1 - alpha)
    float a = clamp01(cl.a);
    fragColor = vec4(cleanHDR(cl.rgb * a), 1.0 - a);
}