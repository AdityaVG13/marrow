#version 410 core
#define SHADER_STYLE 1
// Bloodstream v4 - Complementary r5.7.1 dedicated full-res sky pass.
// Clean-room implementation targeting OpenGL 4.1 Core (no #include, no binding=).
// Drawn at z = 0.999999 with GL_LEQUAL (early-Z rejects 100% of opaque terrain).
// Outputs Complementary gamma-like (~2.2) color into v3HdrTex (linearized in final_hdr).

#if SHADER_STYLE == 1
    #define SUN_MOON_STYLE 1
    #define CLOUD_STYLE 1
    #define COMP_SUN_PATH_ROT 0.0
#else
    #define SUN_MOON_STYLE 2
    #define CLOUD_STYLE 3
    #define COMP_SUN_PATH_ROT -40.0
#endif

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;      // unit 7
uniform sampler2D uSkyClouds;  // unit 8: half-res RGBA16F (premul RGB, transmittance 1-alpha)
uniform sampler2D uPackNoise;  // unit 11: noise.png (128x128 RGB)
uniform sampler2D uPackAux;    // unit 12: cloud-water.png (256x256 RGBA)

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

const float PI        = 3.14159265359;
const float TAU       = 6.28318530718;
const float DEG2RAD   = 0.01745329251994;
const float VS_BRIGHT = 0.5;

float min1(float x) { return min(x, 1.0); }
float max0(float x) { return max(x, 0.0); }
float clamp01(float x) { return clamp(x, 0.0, 1.0); }
float pow2(float x) { return x * x; }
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

float Bayer2(vec2 c) {
    vec2 f = floor(c);
    return fract(1.5 * fract(0.5 * f.y) + 0.5 * f.x);
}
float Bayer4(vec2 c) { return 0.25 * Bayer2(0.5 * c) + Bayer2(c); }
float Bayer8(vec2 c) { return 0.25 * Bayer4(0.5 * c) + Bayer2(c); }

float GetHorizonFactor(float XdotU) {
    float h = clamp((XdotU + 0.1) * 10.0, 0.0, 1.0);
    h *= h;
    return h * h * (3.0 - 2.0 * h);
}

vec3 sunDirFromTimeAngle(float ta, vec2 sunRot) {
    float ang = fract(ta - 0.25);
    ang = (ang + (cos(ang * PI) * -0.5 + 0.5 - ang) / 3.0) * TAU;
    float ca = cos(ang);
    return safeNorm(vec3(-sin(ang), ca * sunRot.x, ca * sunRot.y), vec3(0.0, 1.0, 0.0));
}

struct CompTime {
    float timeAngle;
    float noonFactor;
    float nightFactor;
    float invNoonFactor;
    float invNoonFactor2;
    vec2  sunRot;
    vec3  sunDirW;
    vec3  vanillaSunDirW;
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
    float caveFactor;
    int   isEyeInWater;
    int   moonPhase;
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

    T.sunRot = vec2(cos(COMP_SUN_PATH_ROT * DEG2RAD), -sin(COMP_SUN_PATH_ROT * DEG2RAD));
    T.sunDirW = sunDirFromTimeAngle(T.timeAngle, T.sunRot);

    // Exact Minecraft sky quad sun direction (rotated by COMP_SUN_PATH_ROT)
    float skyAngle = (sunAngle >= 0.25) ? (sunAngle - 0.25) : (sunAngle + 0.75);
    float va = skyAngle * TAU;
    float cva = cos(va);
    T.vanillaSunDirW = safeNorm(vec3(-sin(va), cva * T.sunRot.x, cva * T.sunRot.y), T.sunDirW);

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

    float eyeBrightnessM = clamp01(extra[18].w / 240.0);
    T.caveFactor   = clamp(1.0 - cameraPos.y / 61.9, 0.0, 1.0 - eyeBrightnessM);
    T.isEyeInWater = int(floor(playerState.x + 0.5));
    T.moonPhase    = int(clamp(floor(extra[23].w + 0.5), 0.0, 7.0));
    return T;
}

vec3 GetSky(CompTime T, vec3 skyColor, vec3 fogColor, float VdotU, float VdotS, float dither) {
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

    vec3 dayUp   = mix(noonUp,   sunsetUp,   T.invNoonFactor2);
    vec3 dayMid  = mix(noonMid,  sunsetMid,  T.invNoonFactor2);
    vec3 dayDown = mix(noonDown, sunsetDown, T.invNoonFactor2);

    vec3 nightColFactor = 0.9 * vec3(0.07, 0.14, 0.24) * (1.0 - 0.5 * T.rainFactor) + skyColor;
    vec3 nightUp   = safePow3(nightColFactor, vec3(0.90)) * 0.45;
    vec3 nightMid  = sqrt(max(nightUp, vec3(0.0))) * 0.65;
    vec3 nightDown = nightMid * vec3(0.82, 0.82, 0.88);

    float nfS2 = sqrt2(T.nightFactor);
    float nfM  = sqrt2(nfS2) * 0.4;
    float VdotSM1 = pow2(max0(VdotS));
    float VdotSM2 = pow2(VdotSM1);
    float VdotSM3 = pow2(pow2(max0(-VdotS)));
    float VdotSML = (T.sunVisibility > 0.5) ? VdotS : -VdotS;
    float VdotUmax0  = max0(VdotU);
    float VdotUmax0M = 1.0 - pow2(VdotUmax0);

    vec3 upColor     = mix(nightUp  * (1.5 - 0.5 * nfS2 + nfM * VdotSM3 * 1.5), dayUp, T.sunFactor);
    vec3 middleColor = mix(nightMid * (3.0 - 2.0 * nfS2), dayMid * (1.0 + VdotSM2 * 0.3), T.sunFactor);
    vec3 downColor   = mix(nightDown, dayDown, (T.sunFactor + T.sunVisibility) * 0.5);

    // 1. Zenith-to-horizon gradient
    float VdotUM1 = pow2(1.0 - VdotUmax0);
    VdotUM1 = safePow(VdotUM1, 1.0 - VdotSM2 * 0.4);
    VdotUM1 = mix(VdotUM1, 1.0, T.rainFactor2 * 0.15);
    vec3 finalSky = mix(upColor, middleColor, VdotUM1);

    // 2. Horizon sunrise/sunset blush-peach glow
    float VdotUM2 = smoothstep1(pow2(1.0 - abs(VdotU)));
    VdotUM2 *= (0.7 - nfM + VdotSM1 * (0.3 + nfM)) * T.invNoonFactor * T.sunFactor;
    finalSky = mix(finalSky, sunsetDownP * (1.0 + VdotSM1 * 0.3), VdotUM2 * T.invRainFactor);

    // 3. Horizon chromatic scattering into downColor
    float VdotUM3 = smoothstep1(min(max0(-VdotU + 0.08) / 0.35, 1.0));
    vec3 sgm = vec3(VdotUM3 * VdotUM3, sqrt1(VdotUM3), sqrt3(VdotUM3));
    sgm = mix(vec3(VdotUM3), sgm, 0.75 - 0.5 * T.rainFactor);
    finalSky = mix(finalSky, downColor, sgm);

    // 4. Underwater tint (doGround == false in gbuffers_skybasic)
    if (T.isEyeInWater == 1) {
        vec3 waterFog = safePow3(max(fogColor, vec3(1e-5)), vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
        finalSky = mix(finalSky * 3.0, waterFog, VdotUmax0M);
    }

    // 5. Sun/Moon Mie-like glare (doGlare == true)
    if (VdotSML > 0.0) {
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

    // 6. Cave fog + Bayer8 dither
    vec3 caveFog = vec3(0.13, 0.13, 0.15) * (0.7 + 0.3 * VS_BRIGHT);
    finalSky = mix(finalSky, caveFog, T.caveFactor * VdotUmax0M);
    finalSky += (dither - 0.5) / 128.0;
    return finalSky;
}

float starHash(vec2 p) {
    return fract(sin(dot(p, vec2(12.9898, 4.1414))) * 43758.54953);
}

vec2 GetStarCoord(vec3 rd, float factor) {
    float denom = rd.y + length(rd.xz) * 0.5;
    denom = (abs(denom) > 1e-4) ? denom : 1e-4;
    return (rd.xz / denom) * factor;
}

vec3 GetStars(CompTime T, vec3 rd, float VdotU, float VdotS) {
    if (VdotU < 0.0 || T.noonFactor > 0.85) return vec3(0.0);
    vec2 sc = GetStarCoord(rd, 1.0);
    sc.x += 0.006 * T.syncedTime;
    sc = floor(sc * 0.2 * 1024.0) / 1024.0;
    float s = max0(starHash(sc) * starHash(sc + 0.1) * starHash(sc + 0.23) - 0.7);
    float in4 = pow2(T.invNoonFactor2);
    s = s * s * min1(VdotU * 3.0) * max0(1.0 - safePow(abs(VdotS) * 1.002, 100.0))
      * T.invRainFactor * pow2(in4) * (1.0 - 0.5 * T.sunVisibility);
    return 40.0 * s * vec3(0.38, 0.4, 0.5);
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 vp = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    vec3 vd = vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
    vec3 rd = safeNorm((gbufferModelViewInverse * vec4(vd, 0.0)).xyz, vec3(0.0, 0.25, 0.96));

    // Non-Overworld simple sky fallback
    if (abs(worldState.w) >= 0.5 || ctrl.w < 0.5) {
        vec3 fb = (worldState.w > 0.5) ? vec3(0.06, 0.04, 0.09) : max(extra[19].rgb, vec3(0.02));
        fragColor = vec4(cleanHDR(fb), 1.0);
        return;
    }

    CompTime T = evalCompTime();
    vec3 skyColor = max(extra[20].rgb, vec3(0.0));
    vec3 fogColor = max(extra[19].rgb, vec3(0.0));
    float VdotU = rd.y;
    float VdotS = dot(rd, T.sunDirW);
    float dither = Bayer8(gl_FragCoord.xy);

    vec3 color = GetSky(T, skyColor, fogColor, VdotU, VdotS, dither);
    color += GetStars(T, rd, VdotU, VdotS);

#if SUN_MOON_STYLE == 1
    // Reimagined: crisp vanilla square sun/moon quad (gbuffers_skytextured, additive blend)
    vec3 tZ = safeNorm(vec3(0.0, -T.sunRot.y, T.sunRot.x), vec3(0.0, 0.0, 1.0));
    vec3 tP = safeNorm(cross(T.vanillaSunDirW, tZ), vec3(1.0, 0.0, 0.0));
    float vS = dot(rd, T.vanillaSunDirW);
    if (vS > 0.85) {
        vec2 suv = vec2(dot(rd, tP), dot(rd, tZ)) / vS;
        float m = max(abs(suv.x), abs(suv.y));
        // Exact vanilla sun.png: 32x32 on [-30, +30] at d=100 (1 texel = 0.01875 tan).
        // 4x4 inner (0.0375), 6x6 ring (0.05625), 8x8 golden-white outer edge (0.075).
        if (m < 0.30) {
            vec3 outerGlow = vec3(0.157, 0.157, 0.063) * max0(1.0 - (m - 0.075) * (1.0 / 0.225));
            vec3 discCol = (m < 0.0375) ? vec3(1.0, 1.0, 0.851)
                         : ((m < 0.05625) ? vec3(1.0, 1.0, 0.667)
                                          : vec3(1.0, 0.835, 0.290));
            float edge = 1.0 - smoothstep(0.0742, 0.0758, m);
            vec3 texRgb = mix(outerGlow, discCol, edge);
            vec3 sunCol = vec3(safePow(dot(texRgb, texRgb) * 0.45, 6.0 - 5.0 * T.rainFactor));
            sunCol *= mix(vec3(1.1, 0.55, 0.0), vec3(0.35), T.rainFactor * 0.75) * 4.5;
            sunCol *= 0.25 + 0.75 * T.sunVisibility2 + 0.5 * T.noonFactor;
            sunCol *= GetHorizonFactor(VdotU) * (1.0 - 0.75 * T.caveFactor);
            if (T.isEyeInWater == 1) sunCol *= 0.25;
            color += sunCol * (1.0 - 0.8 * T.rainFactor);
        }
    } else if (vS < -0.85) {
        vec2 muv = vec2(dot(rd, tP), dot(rd, tZ)) / (-vS);
        float m = max(abs(muv.x), abs(muv.y));
        // Vanilla moon_phases.png: [-20, +20] at d=100; core 8x8 of 32x32 -> half-tan 0.050
        if (m < 0.06) {
            float disc = 1.0 - smoothstep(0.046, 0.052, m);
            vec3 moonRgb = vec3(0.82, 0.86, 0.96) * disc;
            float phaseVis = (T.moonPhase == 4) ? 0.15 : 1.0;
            if (T.moonPhase > 0 && T.moonPhase != 4) {
                float shift = (T.moonPhase < 4) ? (float(T.moonPhase) * 0.025) : -(float(8 - T.moonPhase) * 0.025);
                float mask = smoothstep(-0.008, 0.008, (muv.x + shift) * (T.moonPhase < 4 ? -1.0 : 1.0) + 0.025);
                phaseVis = mix(0.18, 1.0, mask);
            }
            moonRgb *= phaseVis;
            moonRgb *= smoothstep1(min1(length(moonRgb))) * 1.3;
            moonRgb *= GetHorizonFactor(VdotU) * (1.0 - 0.75 * T.caveFactor);
            if (T.isEyeInWater == 1) moonRgb *= 0.25;
            color += moonRgb * (1.0 - 0.8 * T.rainFactor);
        }
    }
#else
    // Unbound: procedural round sun/moon disc (spec section 3.2)
    float absVdotS = abs(VdotS);
    if (absVdotS > 0.9975) {
        float sunMoonMixer = sqrt1(400.0 * (absVdotS - 0.9975)) * (1.0 - 0.4 * T.rainFactor2);
        if (VdotS > 0.0) {
            float m = pow2(sunMoonMixer) * GetHorizonFactor(T.SdotU) * (1.0 - 0.65 * T.caveFactor);
            color = mix(color, vec3(22.5, 12.5, 7.5), clamp01(m));
        } else {
            float m = max0(sunMoonMixer - 0.25) * 1.33333 * GetHorizonFactor(-T.SdotU);
            vec2 sc = GetStarCoord(rd, 1.0) * 0.5 + 0.617;
            float moonNoise = max0(textureLod(uPackNoise, sc, 0.0).g
                                 + 0.7 * textureLod(uPackNoise, sc * 2.5, 0.0).g
                                 + 0.5 * textureLod(uPackNoise, sc * 5.0, 0.0).g - 0.75) * 1.7;
            vec3 moonColor = vec3(0.38, 0.4, 0.5) * (1.2 - (0.2 + 0.2 * sqrt1(T.nightFactor)) * moonNoise);
            if (T.moonPhase == 0) {
                moonColor *= 4.0;
            } else {
                moonColor *= (T.moonPhase == 4) ? 10.0 : 8.5;
                float offset = (T.moonPhase == 4) ? 0.0 : ((T.moonPhase > 4) ? -0.0055 : 0.0055);
                vec3 rawSun2 = sunDirFromTimeAngle(T.timeAngle - offset, T.sunRot);
                float cut = min1(safePow(abs(dot(rd, rawSun2)), 750.0) * 2.45);
                m *= pow2(1.0 - cut);
            }
            m *= 1.0 - 0.5 * T.caveFactor;
            color = mix(color, moonColor, clamp01(m));
        }
    }
#endif

    // Composite half-res clouds (premultiplied RGB + transmittance 1 - alpha)
    vec4 cl = texture(uSkyClouds, uv);
#if CLOUD_STYLE != 1
    // Wide rotated 5-tap bilinear upsample (Unbound only; Reimagined stays razor-sharp single-tap)
    vec2 ct = 1.0 / max(vec2(textureSize(uSkyClouds, 0)), vec2(1.0));
    vec2 oA = ct * vec2(1.35, 0.55);
    vec2 oB = ct * vec2(-0.55, 1.35);
    cl = cl * 0.24
       + (texture(uSkyClouds, clamp(uv + oA, vec2(0.0), vec2(1.0)))
        + texture(uSkyClouds, clamp(uv - oA, vec2(0.0), vec2(1.0)))
        + texture(uSkyClouds, clamp(uv + oB, vec2(0.0), vec2(1.0)))
        + texture(uSkyClouds, clamp(uv - oB, vec2(0.0), vec2(1.0)))) * 0.19;
#endif
    color = color * clamp01(cl.a) + cleanHDR(cl.rgb);

    fragColor = vec4(cleanHDR(color), 1.0);
}