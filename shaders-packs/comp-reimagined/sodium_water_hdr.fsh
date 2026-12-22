#version 330 core
#define SHADER_STYLE 1
// Bloodstream v4 - Complementary r5.7.1 dedicated Forward+ translucent/water fragment shader.
// Clean-room implementation targeting OpenGL 3.3/4.1 Core (no #include, no binding=).
// Fuses gbuffers_water + water.glsl + translucentIPBR + DoLighting + reflections.glsl + GGX + DoFog.
// Outputs Complementary gamma-like (~2.2) color alpha-blended onto v3HdrTex.

#if SHADER_STYLE == 1
    #define WATER_STYLE 1
    #define COMP_SUN_PATH_ROT 0.0
    #define PERPENDICULAR_TWEAKS
#else
    #define WATER_STYLE 3
    #define COMP_SUN_PATH_ROT -40.0
#endif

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

// ---- Fixed sampler units ----
uniform sampler2D u_BlockTex;       // unit 0
uniform sampler2D u_LightTex;       // unit 1
uniform sampler2DShadow uShadowTex; // unit 6
uniform sampler2D uNoise;           // unit 7
uniform sampler2D uSkyClouds;       // unit 8
uniform sampler2D uOpaqueHdr;       // unit 9
uniform sampler2D uOpaqueDepth;     // unit 10
uniform sampler2D uPackNoise;       // unit 11: noise.png (128x128 RGB)
uniform sampler2D uPackAux;         // unit 12: cloud-water.png (256x256 RGBA)

// ---- Sodium 0.6.13 fog + interface parity uniforms ----
uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;

// ---- Inputs from sodium_water_hdr.vsh ----
in vec4  v_Color;
in vec3  v_VanillaLight;
in vec2  v_LightCoord;
in vec2  v_TexCoord;
in vec3  v_WorldRel;
in vec3  v_ShadowClip;
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;
flat in uint v_MatId;

layout(location = 0) out vec4 fragColor;

const float PI             = 3.14159265359;
const float TAU            = 6.28318530718;
const float GOLDEN_RATIO   = 1.61803398875;
const float DEG2RAD        = 0.01745329251994;
const float VS_BRIGHT      = 0.5;
const vec3  BLOCKLIGHT_COL = vec3(0.1775, 0.104, 0.077);

float min1(float x) { return min(x, 1.0); }
float max0(float x) { return max(x, 0.0); }
float clamp01(float x) { return clamp(x, 0.0, 1.0); }
float pow2(float x) { return x * x; }
float pow3(float x) { return x * x * x; }
float pow4(float x) { float x2 = x * x; return x2 * x2; }
float sqrt1(float x) { return x * (2.0 - x); }
vec3  sqrt1v(vec3 c) { return c * (vec3(2.0) - c); }
float sqrt2(float x) { float o = max0(1.0 - x); float o2 = o * o; return 1.0 - o2 * o2; }
float sqrt3(float x) { float o = max0(1.0 - x); float o2 = o * o; float o4 = o2 * o2; return 1.0 - o4 * o4; }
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

float Bayer2(vec2 c) {
    vec2 f = floor(c);
    return fract(1.5 * fract(0.5 * f.y) + 0.5 * f.x);
}
float Bayer4(vec2 c)  { return 0.25 * Bayer2(0.5 * c)  + Bayer2(c); }
float Bayer8(vec2 c)  { return 0.25 * Bayer4(0.5 * c)  + Bayer2(c); }
float Bayer16(vec2 c) { return 0.25 * Bayer8(0.5 * c)  + Bayer2(c); }
float Bayer32(vec2 c) { return 0.25 * Bayer16(0.5 * c) + Bayer2(c); }
float Bayer64(vec2 c) { return 0.25 * Bayer32(0.5 * c) + Bayer2(c); }

float ignShadow(vec2 p, float frameMod) {
    float n = fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
    return fract(n + GOLDEN_RATIO * frameMod);
}

vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}

vec3 ScreenToView(vec2 uv, float depth) {
    vec4 ndc = vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    vec4 vp = gbufferProjectionInverse * ndc;
    return vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
}

// Horizon Zero Dawn spherical-area-light NoH^2 (spec section 7.4)
float GetNoHSquared(float radiusTan, float NoL, float NoV, float VoL) {
    float radiusCos = inversesqrt(1.0 + radiusTan * radiusTan);
    float RoL = 2.0 * NoL * NoV - VoL;
    if (RoL >= radiusCos) return 1.0;

    float rOverLengthT = radiusCos * radiusTan * inversesqrt(max(1.0 - RoL * RoL, 1e-6));
    float NoTr = rOverLengthT * (NoV - RoL * NoL);
    float VoTr = rOverLengthT * (2.0 * NoV * NoV - 1.0 - RoL * VoL);
    float triple = sqrt(clamp(1.0 - NoL * NoL - NoV * NoV - VoL * VoL + 2.0 * NoL * NoV * VoL, 0.0, 1.0));

    float NoBr = rOverLengthT * triple;
    float VoBr = rOverLengthT * (2.0 * triple * NoV);
    float NoLVTr = NoL * radiusCos + NoV + NoTr;
    float VoLVTr = VoL * radiusCos + 1.0 + VoTr;
    float p = NoBr * VoLVTr;
    float q = NoLVTr * VoLVTr;
    float s = VoBr * NoLVTr;
    float xNum = q * (-0.5 * p + 0.25 * VoBr * NoLVTr);
    float xDenom = p * p + s * (s - 2.0 * p)
                 + NoLVTr * ((NoL * radiusCos + NoV) * VoLVTr * VoLVTr
                 + q * (-0.5 * (VoLVTr + VoL * radiusCos) - 0.5));
    float twoX1 = 2.0 * xNum / max(xDenom * xDenom + xNum * xNum, 1e-12);
    float sinTheta = twoX1 * xDenom;
    float cosTheta = 1.0 - twoX1 * xNum;
    NoTr = cosTheta * NoTr + sinTheta * NoBr;
    VoTr = cosTheta * VoTr + sinTheta * VoBr;

    float newNoL = NoL * radiusCos + NoTr;
    float newVoL = VoL * radiusCos + VoTr;
    float NoH = NoV + newNoL;
    float HoH = max(2.0 * newVoL + 2.0, 1e-5);
    return clamp(NoH * NoH / HoH, 0.0, 1.0);
}

float evalCompGGX(vec3 normalM, vec3 geoNormal, vec3 viewDir, vec3 lightDir, float NdotLmax0, float smoothnessG) {
    float s = sqrt1(smoothnessG * 0.9 + 0.1);
    float rp = 1.35 - s;
    float roughness = pow2(rp * rp);
    vec3 halfVec = safeNorm(lightDir - viewDir, normalM);
    float dotLH = clamp01(dot(halfVec, lightDir));
    float dotNH2;
    if (smoothnessG > 0.35) {
        float dotNV = dot(normalM, -viewDir);
        float VoL = dot(-viewDir, lightDir);
        if (2.0 * NdotLmax0 * dotNV - VoL > 0.90) {
            dotNH2 = GetNoHSquared(0.01, NdotLmax0, dotNV, VoL);
        } else {
            float noh = max0(dot(normalM, halfVec));
            dotNH2 = noh * noh;
        }
    } else {
        float noh = max0(dot(normalM, halfVec));
        dotNH2 = noh * noh;
    }
    float denom = max(dotNH2 * roughness - dotNH2 + 1.0, 1e-5);
    float D = roughness / (PI * denom * denom);
    float F = exp2((-5.55473 * dotLH - 6.98316) * dotLH) * 0.95 + 0.05;
    float NdotLmax0M = sqrt3(NdotLmax0 * max0(dot(geoNormal, lightDir)));
    float spec = max0(NdotLmax0M * D * F / max(dotLH * dotLH, 1e-5));
    return spec / (0.125 * spec + 1.0);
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
    float frameTime;
    float frameMod;
    float eyeBrightnessM;
    float caveFactor;
    float nightVision;
    float moonPhaseInf;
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

    T.frameTime      = extra[21].w;
    T.frameMod       = mod(clipPlanes.w, 3600.0);
    T.eyeBrightnessM = clamp01(extra[18].w / 240.0);
    T.caveFactor     = clamp(1.0 - cameraPos.y / 61.9, 0.0, 1.0 - T.eyeBrightnessM);
    T.nightVision    = clamp01(playerState.y);
    T.renderDist     = max(extra[16].x, 32.0);
    T.isEyeInWater   = int(floor(playerState.x + 0.5));
    T.profile        = int(clamp(floor(ctrl.z + 0.5), 0.0, 4.0));

    float mp = clamp(floor(extra[23].w + 0.5), 0.0, 7.0);
#if SHADER_STYLE == 1
    float mf = abs(mp - 4.0) * 0.25;
    float mval = (mf < 0.5) ? mix(0.60, 0.85, smoothstep(0.0, 0.5, mf))
                            : mix(0.85, 1.00, smoothstep(0.5, 1.0, mf));
#else
    int mpi = int(mp);
    float mval = (mpi == 0) ? 1.00 : ((mpi != 4) ? 0.85 : 0.60);
#endif
    T.moonPhaseInf = mix(1.0, mval, 1.0 - T.sunVisibility2);
    return T;
}

struct SkyPalette {
    vec3 dayUp, dayMid, dayDown, sunsetDownP;
    vec3 nightUp, nightMid, nightDown;
    vec3 caveFog, waterFog;
};

SkyPalette evalSkyPalette(CompTime T, vec3 skyColor, vec3 fogColor) {
    SkyPalette P;
    vec3 skySqrt = sqrt(max(skyColor, vec3(0.0)));
    float invRainStr2 = pow2(1.0 - T.rainStrength);
    vec3 skyM  = mix(max(skySqrt, vec3(0.63, 0.67, 0.73)), skySqrt, invRainStr2);
    vec3 skyM2 = mix(max(skyColor, T.sunFactor * vec3(0.265, 0.295, 0.35)), skyColor, invRainStr2);

    vec3 noonUp   = safePow3(skyM, vec3(2.9)) * (vec3(0.85, 0.92, 0.81) + T.rainFactor * vec3(0.1, 0.0, 0.1));
    vec3 noonMid  = safePow3(skyM, vec3(1.5)) * (vec3(1.3) + T.rainFactor * (vec3(-0.1, -0.4, -0.6) + vec3(0.0, 0.06, 0.12) * T.noonFactor)) + noonUp * 0.65;
    vec3 noonDown = skyM * (vec3(0.9) + T.rainFactor * (vec3(-0.15, -0.3, -0.42) + vec3(0.0, 0.02, 0.08) * T.noonFactor)) + noonUp * 0.25;

    vec3 sunsetUp    = skyM2 * (vec3(0.72, 0.522, 0.47) + vec3(0.1, 0.2, 0.35) * T.rainFactor2);
    vec3 sunsetMid   = skyM2 * (vec3(1.8, 1.3, 1.2) + vec3(0.15, 0.25, -0.05) * T.rainFactor2);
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
    P.caveFog   = vec3(0.13, 0.13, 0.15) * (0.7 + 0.3 * VS_BRIGHT);
    P.waterFog  = safePow3(max(fogColor, vec3(1e-5)), vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
    return P;
}

vec3 GetSky(CompTime T, SkyPalette P, float VdotU, float VdotS, float dither, bool doGlare, bool doGround) {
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

    if (doGround) {
        finalSky *= smoothstep1(pow2(1.0 + min(VdotU, 0.0)));
    }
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

float sampleWaterShadow(vec3 deltaPos, float offset, float frameMod) {
    // Reuse vertex-interpolated v_ShadowClip (affine ortho shadowMatrix)
    vec3 sc = v_ShadowClip + mat3(shadowMatrix) * deltaPos;
    float distBias = (shadowParams2.x > 0.001) ? shadowParams2.x : (13.0 / 15.0);
    sc.xy = bsDistortShadow(sc.xy, distBias);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    sc.z -= 0.00022;

    vec2 centered = sc.xy * 2.0 - 1.0;
    if (dot(centered, centered) >= 0.996 || sc.z <= 0.0 || sc.z >= 1.0) return 1.0;

    float ign = ignShadow(gl_FragCoord.xy, frameMod);
    float acc = 0.0;
    for (int i = 0; i < 2; i++) {
        float x = ign + float(i);
        float n = fract(x * 2.427) * 3.1415;
        vec2 off2 = vec2(cos(n), sin(n)) * (0.7 * x * offset);
        acc += texture(uShadowTex, vec3(clamp(sc.xy + off2, vec2(0.001), vec2(0.999)), sc.z));
        acc += texture(uShadowTex, vec3(clamp(sc.xy - off2, vec2(0.001), vec2(0.999)), sc.z));
    }
    return acc * 0.25;
}

// Single-call-site SSR + sky/GGX background reflection (spec section 7.3)
vec3 GetCompReflection(CompTime T, SkyPalette P, vec3 viewPos, vec3 nViewPos, vec3 viewDirW,
                       vec3 geoNormalW, vec3 normalMW, float fresnel, float lViewPos,
                       vec3 baseColor, float skyLightFactor, vec3 highlightColor,
                       vec3 shadowMult, float smoothnessG, float highlightMult,
                       float dither, bool hasSnapshot, bool allowSsr) {
    vec4 reflection = vec4(0.0);

    vec3 normalMR_W = normalMW;
#if WATER_STYLE == 3
    normalMR_W = safeNorm(mix(geoNormalW, normalMW, 0.8), geoNormalW);
#endif
    vec3 normalMR = safeNorm(mat3(gbufferModelView) * normalMR_W, vec3(0.0, 1.0, 0.0));
    vec3 nViewPosR = safeNorm(reflect(nViewPos, normalMR), vec3(0.0, 1.0, 0.0));

    if (hasSnapshot && allowSsr && T.profile >= 1) {
        const vec2 rEdge = vec2(0.6, 0.55);
        int sampleCount = (T.profile == 1) ? 12 : 24;
        int refineCount = (T.profile == 1) ? 4 : 5;

        float p00 = gbufferProjection[0][0];
        float p11 = gbufferProjection[1][1];
        float p22 = gbufferProjection[2][2];
        float p32 = gbufferProjection[3][2];
        float invP00 = 1.0 / (abs(p00) > 1e-6 ? p00 : 1.0);
        float invP11 = 1.0 / (abs(p11) > 1e-6 ? p11 : 1.0);

        vec3 start = viewPos + normalMR * (lViewPos * 0.025 * (1.0 - fresnel) + 0.05);
        vec3 vector = nViewPosR * 0.5;
        vec3 viewPosRT = viewPos + vector;
        vec3 tvector = vector;
        vec3 refPos = vec3(0.0);
        vec3 rfragpos = vec3(0.0);
        float refDepth = 1.0;
        int sr = 0;

        for (int i = 0; i < 24; i++) {
            if (i >= sampleCount) break;
            float cw = -viewPosRT.z;
            if (cw <= 1e-4) break;
            float invW = 0.5 / cw;
            refPos.xy = vec2(p00 * viewPosRT.x, p11 * viewPosRT.y) * invW + 0.5;
            if (abs(refPos.x - 0.5) > rEdge.x || abs(refPos.y - 0.5) > rEdge.y) break;
            refPos.z = (p22 * viewPosRT.z + p32) * invW + 0.5;
            vec2 clampedUv = clamp(refPos.xy, vec2(0.001), vec2(0.999));
            refDepth = textureLod(uOpaqueDepth, clampedUv, 0.0).r;
            if (refDepth < 0.99997) {
                float dNdc = refDepth * 2.0 - 1.0;
                float vz = -p32 / (abs(dNdc + p22) > 1e-6 ? (dNdc + p22) : -1e-6);
                vec2 ndcXY = refPos.xy * 2.0 - 1.0;
                rfragpos = vec3(ndcXY.x * (-vz) * invP00, ndcXY.y * (-vz) * invP11, vz);
                vec3 diff = viewPosRT - rfragpos;
                if (dot(diff, diff) < 9.0 * dot(vector, vector)) {
                    sr++;
                    if (sr >= refineCount) break;
                    tvector -= vector;
                    vector *= 0.1;
                }
            }
            vector *= 2.0;
            tvector += vector * (0.95 + 0.1 * dither);
            viewPosRT = start + tvector;
        }

        if (sr > 0 && refPos.z < 0.99997 && refDepth < 0.99997
            && abs(refPos.x - 0.5) <= rEdge.x && abs(refPos.y - 0.5) <= rEdge.y) {
            vec2 cdist = abs(refPos.xy - 0.5) / rEdge;
            float cm = max(cdist.x, cdist.y);
            float cm2 = cm * cm;
            float cm8 = pow4(cm2);
            float cm16 = cm8 * cm8;
            float cm50 = cm16 * cm16 * cm16 * cm2;
            float border = clamp01(1.0 - cm50);
            reflection.a = border;
            if (border > 0.001) {
                vec2 ef = vec2(pow2(pow4(cdist.x)), pow2(pow4(cdist.y)));
                vec2 sampleUv = refPos.xy;
                sampleUv.y += (dither - 0.5) * 0.05 * (ef.x + ef.y);
                sampleUv = clamp(sampleUv, vec2(0.001), vec2(0.999));
                // uOpaqueHdr is already in Complementary gamma-like space with fog applied
                reflection.rgb = max(textureLod(uOpaqueHdr, sampleUv, 0.0).rgb, vec3(0.0));
                ef.x = pow2(ef.x);
                ef = vec2(1.0) - ef;
                float refFactor = safePow(max0(ef.x * ef.y), 2.0 + 3.0 * GetLuminance(reflection.rgb));
                reflection.a *= refFactor;
            }
            float lViewPosRT = length(rfragpos);
            reflection.a *= clamp01((lViewPosRT - lViewPos) + 3.0);
        }
    }

    // Fallback sky + GGX (SKY_EFFECT_REFLECTION is OFF at DETAIL_QUALITY == 2)
    if (reflection.a < 1.0) {
        vec3 reflW = safeNorm(reflect(viewDirW, normalMW), vec3(0.0, 1.0, 0.0));
        float RVdotU = reflW.y;
        float RVdotS = dot(reflW, T.sunDirW);
        vec3 skyRef = GetSky(T, P, RVdotU, RVdotS, dither, T.isEyeInWater == 0, true);
        float NdotLmax0 = max0(dot(normalMW, T.lightDirW));
        if (NdotLmax0 > 1e-4 && (shadowMult.r + shadowMult.g + shadowMult.b) > 1e-4) {
            float spec = evalCompGGX(normalMW, geoNormalW, viewDirW, T.lightDirW, NdotLmax0, smoothnessG);
            skyRef += spec * highlightColor * shadowMult * highlightMult * T.invRainFactor;
        }
        skyRef = mix(baseColor * 0.5, skyRef, skyLightFactor);
        reflection.rgb = mix(skyRef, reflection.rgb, reflection.a);
    }

    return reflection.rgb;
}

void buildWaterTBN(vec3 N, out vec3 T, out vec3 B) {
    if (abs(N.y) > 0.5) {
        T = vec3(1.0, 0.0, 0.0);
        B = vec3(0.0, 0.0, N.y >= 0.0 ? 1.0 : -1.0);
    } else if (abs(N.x) > 0.5) {
        T = vec3(0.0, 0.0, N.x >= 0.0 ? -1.0 : 1.0);
        B = vec3(0.0, 1.0, 0.0);
    } else {
        T = vec3(N.z >= 0.0 ? 1.0 : -1.0, 0.0, 0.0);
        B = vec3(0.0, 1.0, 0.0);
    }
}

void main() {
    vec4 colorP = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if ((v_AlphaCutoff > 0.0 && colorP.a < v_AlphaCutoff) || colorP.a <= 0.0001) {
        discard;
    }

    // Vanilla passthrough when Bloodstream is inactive
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = colorP.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        fragColor = vec4(cleanHDR(mix(base, u_FogColor.rgb, clamp01(fogF) * u_FogColor.a)), colorP.a);
        return;
    }

    vec3 wRel = v_WorldRel;
    float lViewPos = length(wRel);
    vec3 viewDirW = (lViewPos > 1e-4) ? (wRel / lViewPos) : vec3(0.0, 0.0, -1.0);
    vec3 viewPos = (gbufferModelView * vec4(wRel, 1.0)).xyz;
    vec3 nViewPos = safeNorm(viewPos, vec3(0.0, 0.0, -1.0));
    vec3 worldPos = wRel + cameraPos.xyz;

    // Non-Overworld clean fallback
    if (abs(worldState.w) >= 0.5) {
        vec3 col = colorP.rgb * v_Color.rgb;
        if (v_MatId == 14u) col *= 2.5;
        vec3 fCol = max(extra[19].rgb, vec3(0.08, 0.04, 0.08));
        float ff = clamp01(smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 8.0), v_FragDist));
        fragColor = vec4(cleanHDR(mix(col, fCol, ff)), clamp01(colorP.a * (1.0 - ff)));
        return;
    }

    // Hoist water UV derivatives to uniform control flow for textureGrad safety
    vec2 wpRawGrad = 0.08 * (worldPos.xz + worldPos.y * 2.0);
    vec2 wpDx = dFdx(wpRawGrad);
    vec2 wpDy = dFdy(wpRawGrad);

    // Flat geometric normal in world space
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));
    float nl2 = dot(nc, nc);
    vec3 geoNormalW = (nl2 > 1e-12) ? (nc * inversesqrt(nl2)) : vec3(0.0, 1.0, 0.0);

    // Strip vanilla directional faceShade from v_Color.a (separateAo = true, oldLighting = false)
    float maxAbsN = max(abs(geoNormalW.x), max(abs(geoNormalW.y), abs(geoNormalW.z)));
    float faceShade = (maxAbsN < 0.9) ? 1.0
                    : ((geoNormalW.y > 0.5) ? 1.0
                    : ((geoNormalW.y < -0.5) ? 0.5
                    : ((abs(geoNormalW.x) > 0.5) ? 0.6 : 0.8)));
    float rawAo = (v_Color.a < 0.1) ? 1.0 : v_Color.a;
    float glColorA = clamp01(rawAo / faceShade);

    CompTime T = evalCompTime();
    vec3 skyColor = max(extra[20].rgb, vec3(0.0));
    vec3 fogColor = max(extra[19].rgb, vec3(0.0));
    SkyPalette P = evalSkyPalette(T, skyColor, fogColor);

    // Stage 0 lightColor & ambientColor (uniform day/rain fast paths)
    vec3 noonLight   = vec3(0.65, 0.55, 0.375) * 2.05;
    vec3 noonAmb     = safePow3(skyColor, vec3(0.75)) * 0.85;
    vec3 sunsetLight = safePow3(vec3(0.64, 0.45, 0.3), vec3(1.5 + T.invNoonFactor)) * 5.0;
    vec3 sunsetAmb   = noonAmb * vec3(1.21, 0.92, 0.76) * 0.95;

    vec3 clearLight = mix(sunsetLight, noonLight, T.noonFactor);
    vec3 clearAmb   = mix(sunsetAmb,   noonAmb,   T.noonFactor);
    if (T.sunVisibility2 < 0.999) {
        vec3 nightLight = 0.9 * vec3(0.15, 0.14, 0.20) * (0.4 + VS_BRIGHT * 0.4);
        vec3 nightAmb   = 0.9 * vec3(0.09, 0.12, 0.17) * (1.55 + VS_BRIGHT * 0.77);
        clearLight = mix(nightLight, clearLight, T.sunVisibility2);
        clearAmb   = mix(nightAmb,   clearAmb,   T.sunVisibility2);
    }
    vec3 lightColor   = clearLight;
    vec3 ambientColor = clearAmb;
    if (T.rainFactor > 1e-4) {
        vec3 dayRainLight   = vec3(0.21, 0.16, 0.13) * 0.85 + T.noonFactor * vec3(0.0, 0.02, 0.06);
        vec3 dayRainAmb     = vec3(0.2, 0.2, 0.25) * (1.8 + 0.5 * VS_BRIGHT);
        vec3 nightRainLight = vec3(0.03, 0.035, 0.05) * (0.5 + 0.5 * VS_BRIGHT);
        vec3 nightRainAmb   = vec3(0.16, 0.20, 0.3)   * (0.75 + 0.6 * VS_BRIGHT);
        lightColor   = mix(clearLight, mix(nightRainLight, dayRainLight, T.sunVisibility2) * 2.5, T.rainFactor);
        ambientColor = mix(clearAmb,   mix(nightRainAmb,   dayRainAmb,   T.sunVisibility2),       T.rainFactor);
    }

    // Normal flip so normal always faces camera
    vec3 normalMW = (dot(viewDirW, geoNormalW) > 0.0) ? -geoNormalW : geoNormalW;
    // Pre-normal-map Fresnel (spec section 7: fresnel2/fresnel4/fresnelM are NOT recomputed!)
    float fresnel  = clamp01(1.0 + dot(normalMW, viewDirW));
    float fresnel2 = fresnel * fresnel;
    float fresnel4 = fresnel2 * fresnel2;
    float fresnelM = fresnel2 * fresnel;

    vec2 lmCoord = clamp(v_LightCoord, vec2(0.0), vec2(1.0));
    vec2 lmCoordM = vec2(lmCoord.x, min(lmCoord.y * 1.07, 1.0));

    vec4 color = vec4(colorP.rgb * v_Color.rgb, colorP.a);
    float reflectMult = 1.0;
    float smoothnessG = 0.0;
    float highlightMult = 1.0;
    float emission = 0.0;
    bool noDirectionalShading = false;

    vec2 screenUv = clamp(gl_FragCoord.xy * screenSize.zw, vec2(0.0), vec2(1.0));
    float zOpaque = textureLod(uOpaqueDepth, screenUv, 0.0).r;
    bool hasSnapshot = (T.profile >= 1 && zOpaque > 0.0);

    if (v_MatId == 1u) {
        // ---- Water (spec sections 2.3, 7.1, 7.2) ----
        vec3 glColorM = vec3(v_Color.r, max(v_Color.g, 0.39), v_Color.b);
        glColorM = sqrt1v(glColorM) * vec3(1.0, 0.85, 0.8);

        float rawWind = T.frameTime * 0.0198;
        vec2 wind = vec2(0.0, -rawWind);
        vec3 tang, bitang;
        buildWaterTBN(normalMW, tang, bitang);

#if WATER_STYLE == 1
        // Reimagined: quantized waterPos, vanilla water texture, subtle vertex wave normal tilt
        vec3 colorPM = colorP.rgb * colorP.rgb;
        color.rgb = colorPM * glColorM;
        const float blockRes = 16.0;
        vec2 waterPos = 0.032 * (floor(worldPos.xz * blockRes) / blockRes + worldPos.y * 2.0);
        if (split.w > 0.5 && abs(normalMW.y) > 0.5) {
            float indoorMask = clamp(lmCoord.y - 0.87, 0.0, 0.1);
            float wt = T.frameTime * 6.0;
            vec2 wp = worldPos.xz * 14.0;
            float w = (sin(0.7 * wt - 0.14 * wp.y + 0.07 * wp.x)
                     + sin(0.5 * wt - 0.10 * wp.y + 0.05 * wp.x)) * indoorMask;
            normalMW = safeNorm(mix(normalMW, tang, w * 0.01), normalMW);
        }
#else
        // Unbound: 4-step parallax + 4-layer normal map from cloud-water.png (uPackAux)
        color.rgb = 0.375 * glColorM;
        vec2 waterPos = 0.032 * (worldPos.xz + worldPos.y * 2.0);
        vec2 waterPosM = waterPos * 2.5;
        vec2 windM = wind * 2.5;
        if (lViewPos < 96.0) {
            vec3 viewVec = safeNorm(vec3(dot(-viewDirW, tang), dot(-viewDirW, bitang),
                                         max(abs(dot(-viewDirW, normalMW)), 0.08)), vec3(0.0, 0.0, 1.0));
            vec2 pm = -0.01 * viewVec.xy / max(viewVec.z, 0.08);
            int pSteps = (lViewPos < 48.0) ? 4 : 2;
            for (int pStep = 0; pStep < 4; pStep++) {
                if (pStep >= pSteps) break;
                waterPosM += pm * textureLod(uPackAux, waterPosM - windM, 0.0).a;
                waterPosM += pm * textureLod(uPackAux, waterPosM * 0.25 - 0.5 * windM, 0.0).a;
            }
        }
        vec2 nMed   = textureGrad(uPackAux, waterPosM + windM, wpDx, wpDy).rg - 0.5;
        vec2 nSmall = textureGrad(uPackAux, waterPosM * 4.0 - 2.0 * windM, wpDx * 4.0, wpDy * 4.0).rg - 0.5;
        vec2 nBig   = (textureGrad(uPackAux, waterPosM * 0.25 - 0.5 * windM, wpDx * 0.25, wpDy * 0.25).rg - 0.5)
                    + (textureGrad(uPackAux, waterPosM * 0.05 - 0.05 * windM, wpDx * 0.05, wpDy * 0.05).rg - 0.5);
        vec3 normalMap;
        normalMap.xy = (nMed * 1.70 + nSmall * 0.75 + nBig * 2.00)
                     * 6.0 * (1.0 - 0.7 * fresnel) * (0.03 * lmCoordM.y + 0.01);
        float nmLen2 = dot(normalMap.xy, normalMap.xy);
        if (nmLen2 > 0.96) normalMap.xy *= inversesqrt(nmLen2) * 0.9798;
        normalMap.z = sqrt(max0(1.0 - dot(normalMap.xy, normalMap.xy)));

        vec3 baseN = normalMW;
        normalMW = safeNorm(tang * normalMap.x + bitang * normalMap.y + baseN * normalMap.z, baseN);
        vec3 rVec = reflect(viewDirW, normalMW);
        normalMW = safeNorm(mix(normalMW, baseN, pow2(pow4(1.0 - max0(dot(baseN, rVec)))) * 0.5), baseN);
        // Update fresnel only (fresnel2/fresnel4/fresnelM intentionally keep pre-normal-map value)
        fresnel = clamp01(1.0 + dot(normalMW, viewDirW));
#endif

        float NdotUmax0 = max0(normalMW.y);
        if (T.isEyeInWater != 1) {
            // Noise tint
            float wn = textureLod(uPackNoise, (waterPos + wind) * 0.25, 0.0).g;
            color.rgb = safePow3(color.rgb, vec3(1.0 + (wn - 0.5) * 0.25));

            // Beer-Lambert depth alpha via uOpaqueDepth
            float lViewPosT = lViewPos + 8.0;
            vec3 playerPosT = wRel - vec3(0.0, 8.0, 0.0);
            if (hasSnapshot) {
                vec3 viewPosT = ScreenToView(screenUv, zOpaque);
                lViewPosT = length(viewPosT);
                playerPosT = (gbufferModelViewInverse * vec4(viewPosT, 1.0)).xyz;
            }
#if WATER_STYLE == 1
            color.a = sqrt1(color.a);
#else
            color.a = 0.98;
#endif
            float waterFog = max0(1.0 - exp((lViewPos - lViewPosT) * 0.075));
            color.a *= 0.25 + 0.75 * waterFog;
            // BRIGHT_CAVE_WATER
            color.rgb *= 2.5 - sqrt2(waterFog) - 0.5 * lmCoordM.y;

            // Shoreline foam (NdotU > 0.99)
            if (geoNormalW.y > 0.99) {
                float yPosDif = playerPosT.y - wRel.y;
#if WATER_STYLE == 1
                float foamThreshold = min(pow2(dot(colorPM, colorPM)) * 1.6, 1.2);
#else
                float foamThreshold = pow2(textureLod(uPackNoise, waterPos * 4.0 + wind * 0.5, 0.0).g) * 1.6;
#endif
                if (foamThreshold > 1e-4) {
                    float foam = pow2(clamp01((foamThreshold + yPosDif) / foamThreshold))
                               * (0.4 + 0.25 * lmCoord.y)
                               * clamp01((fract(worldPos.y) - 0.7) * 10.0);
                    color = mix(color, vec4(0.9, 0.95, 1.05, 1.0), foam);
                    reflectMult = 1.0 - foam;
                }
            }
        } else {
            noDirectionalShading = true;
            reflectMult = 0.5;
        }

        reflectMult *= 0.5 + 0.5 * NdotUmax0;
        color.a = mix(color.a, 1.0, fresnel4);

#if WATER_STYLE == 1
        smoothnessG = 0.5;
        highlightMult = min(pow4(dot(colorP.rgb, colorP.rgb) * 0.4), 0.5)
                      * (16.0 - 15.0 * fresnel2)
                      * (T.sunVisibility > 0.5 ? 0.85 : 0.425);
#else
        smoothnessG = 1.0;
        vec3 lightNormalW = safeNorm(tang * (nMed.x + 0.5 * nSmall.x) + bitang * (nMed.y + 0.5 * nSmall.y) + geoNormalW, geoNormalW);
        float hm = max0(dot(lightNormalW, T.lightDirW)) / max(dot(geoNormalW, T.lightDirW), 0.17);
        float miplevel = clamp(log2(max(lViewPos * 0.06, 1.0)), 0.0, 6.0);
        highlightMult = mix(pow4(hm * 1.1), 1.0, min1(sqrt(max0(miplevel)) * 0.45)) * 0.24;
#endif
    } else if (v_MatId == 12u) {
        // Ice (32004)
        smoothnessG = pow3(color.g);
        highlightMult = pow2(min1(pow2(color.g) * 1.5)) * 3.5;
        reflectMult = 0.7;
    } else if (v_MatId == 13u) {
        // Glass / stained / tinted glass
        smoothnessG = 0.5;
        highlightMult = 2.0;
        reflectMult = 1.0;
        color.a = safePow(color.a, 1.0 - fresnelM);
    } else if (v_MatId == 14u) {
        // Nether portal
        emission = 2.5;
        reflectMult = 0.3;
    } else if (v_MatId == 25u) {
        // Slime / honey
        smoothnessG = color.g * 0.7;
        highlightMult = 2.5;
        reflectMult = 0.7;
    } else {
        reflectMult = 0.25;
        smoothnessG = 0.2;
    }

    // ---- DoLighting (LIGHT_HIGHLIGHT disabled for gbuffers_water, spec section 6.6 & 7.2) ----
    float lmY2 = pow2(lmCoordM.y);
    float lmYM = smoothstep1(lmCoordM.y);
    float skyLightShadowMult = pow2(pow2(lmY2));

    float NdotL = dot(normalMW, T.lightDirW);
    float NdotLM = max0(NdotL + 0.4) * 0.714;
    float NdotU = normalMW.y;
    float absNdotE2 = pow2(abs(normalMW.x));
    float absNdotN = abs(normalMW.z);

    vec3 shadowMult = vec3(1.0);
    float sDist = max(shadowParams.y, 16.0);
    float shadowLength = sDist * 0.9166667 - lViewPos;
    if (T.profile > 0 && shadowParams.w > 0.5 && shadowParams.x > 1.0 && shadowLength > 1e-6) {
        if (NdotLM > 1e-4 && T.shadowTime > 1e-4) {
            vec3 centerPlayerPos = floor(wRel + cameraPos.xyz + geoNormalW * 0.01) - cameraPos.xyz + 0.5;
            vec3 deltaPos = (centerPlayerPos - wRel) * (0.2 * (1.0 - lmYM));
            vec3 shadL = safeNorm(shadowLightDirWorld.xyz, T.lightDirW);
            float distanceBias = 0.12 + 0.0008 * lViewPos * sqrt(lViewPos);
            deltaPos += geoNormalW * distanceBias * (2.0 - 0.95 * max0(dot(geoNormalW, shadL)));
            float offset = 0.00098 * (1.0 + T.rainFactor2 * 2.0) * 1.3875;
#ifdef PERPENDICULAR_TWEAKS
            offset *= 1.0 + pow2(absNdotN);
#endif
            shadowMult *= sampleWaterShadow(deltaPos, offset, T.frameMod);
        }
        if (shadowLength < 16.0) {
            float shadowMixer = max0(shadowLength / 16.0);
            shadowMult = mix(vec3(skyLightShadowMult), shadowMult, shadowMixer);
        }
    } else {
        shadowMult *= skyLightShadowMult;
    }
    shadowMult *= max0(NdotLM * T.shadowTime);

    float lmXM = 0.0;
    if (lmCoordM.x > 1e-4) {
        float lx2 = lmCoordM.x * lmCoordM.x;
        float lx4 = lx2 * lx2;
        lmXM = safePow(lx4 * lx4 * (3.8 - 0.6 * VS_BRIGHT) + lmCoordM.x * (1.8 + 0.6 * VS_BRIGHT), 2.25);
    }
    float daylightFactor = lmYM * T.invRainFactor * T.sunVisibility;
    emission *= 1.0 - 0.25 * daylightFactor;
    vec3 blockLighting = lmXM * BLOCKLIGHT_COL;

    vec3 lightColorM = lightColor;
    vec3 ambientColorM = ambientColor;
    float shadowMultFloat = min1(GetLuminance(shadowMult));
    float ambientMult = (T.rainFactor > 1e-4) ? mix(lmYM, lmYM * lmYM * lmYM, T.rainFactor) : lmYM;

    if (T.isEyeInWater != 1) {
        if (lmXM > 1e-5) {
            float lxFactor = (T.sunVisibility2 * 0.4 + 0.6 - 0.6 * T.invNoonFactor2) * (6.0 - 5.0 * T.rainFactor);
            lxFactor *= lmY2 + lmY2 * 2.0 * pow2(shadowMultFloat);
            lxFactor = max0(lxFactor - emission * 1e6);
            blockLighting *= safePow(lmXM / 60.0 + 0.001, 0.09 * lxFactor);
        }

        if (T.sunVisibility2 < 0.999 || T.rainFactor > 1e-4) {
            float rainLF = 0.1 * T.rainFactor;
            float lightFogTweaks = 1.0 + max0(96.0 - lViewPos) * (0.002 * (1.0 - T.sunVisibility2) + 0.0104 * rainLF) - rainLF;
            ambientMult *= lightFogTweaks;
            lightColorM *= lightFogTweaks;
        }
    }

    vec3 minLighting = (0.005625 + VS_BRIGHT * 0.043) * vec3(0.45, 0.475, 0.6) * (1.0 - lmYM)
                     + T.nightVision * vec3(0.5, 0.5, 0.75);

    float directionShade = 1.0;
    if (!noDirectionalShading) {
        directionShade = (0.75 + NdotU * 0.25) * (1.0 - 0.1 * absNdotE2) * (1.0 + 0.075 * absNdotN);
        lightColorM *= 1.0 + absNdotE2 * 0.75;
#ifdef PERPENDICULAR_TWEAKS
        ambientColorM = mix(ambientColorM, lightColorM, 0.05 * absNdotN * lmY2);
        float nf4 = pow4(T.noonFactor);
        lightColorM *= 1.0 + pow4(nf4) * nf4 * (pow2(absNdotN) * 0.8 - absNdotE2 * 0.2);
#endif
    }

    vec3 sceneLighting = lightColorM * shadowMult + ambientColorM * ambientMult;
    float vanillaAO = glColorA * 0.9 + 0.1;
    vec3 finalDiffuse = sqrt(max(pow2(directionShade * vanillaAO)
                      * (blockLighting + sceneLighting * sceneLighting + minLighting)
                      + vec3(emission * emission), vec3(0.0)));
    color.rgb *= finalDiffuse;

    // ---- Reflection blend (spec section 7.2 steps 3-6) ----
    float lPos = max(length(wRel.xz), abs(wRel.y));
    float borderRatio = lPos / T.renderDist;
    float borderFog = (borderRatio > 0.58) ? clamp01(1.0 - exp(-3.0 * pow4(pow4(borderRatio)))) : 0.0;

    float dither = 0.5;
    bool hasDither = false;
    float reflBlend = clamp01((fresnelM * 0.85 + 0.15) * reflectMult);
    if (reflBlend > 0.001) {
        dither = fract(Bayer64(gl_FragCoord.xy) + GOLDEN_RATIO * T.frameMod);
        hasDither = true;
        float skyLightFactor = max(pow2(max0(lmCoordM.y - 0.7) * 3.33333), dot(shadowMult, shadowMult) * 0.333333);
        vec3 highlightColor = safeNorm(safePow3(max(lightColor, vec3(1e-5)), vec3(0.37)), vec3(1.0))
                            * (0.3 + 1.5 * T.sunVisibility2) * (1.0 - 0.85 * T.rainFactor)
                            * pow2(T.moonPhaseInf);
        vec3 reflection = GetCompReflection(T, P, viewPos, nViewPos, viewDirW, geoNormalW, normalMW,
                                            fresnel, lViewPos, color.rgb, skyLightFactor,
                                            highlightColor, shadowMult, smoothnessG, highlightMult,
                                            dither, hasSnapshot, borderRatio < 0.92);
        color.rgb = mix(color.rgb, reflection, reflBlend);
    }

    // ---- DoFog (spec section 5 & 7.2 step 7) ----
    float prevAlpha = color.a;
    if (T.caveFactor > 1e-4) {
        float cf = T.caveFactor * (0.9 - 0.9 * exp(-lViewPos * 0.015));
        color.rgb = mix(color.rgb, P.caveFog, clamp01(cf));
    }

    float VdotS = dot(viewDirW, T.sunDirW);
    float VdotU = viewDirW.y;

    float renDisFactor = min1(192.0 / T.renderDist);
    float atmBase = (T.rainFactor > 1e-4)
        ? safePow(lViewPos * (0.001 - 0.0007 * T.rainFactor), 2.0 - T.rainFactor2)
        : pow2(lViewPos * 0.001);
    float atmFog = 1.0 - exp(-atmBase * lViewPos * renDisFactor);
    atmFog *= 0.95 - 0.1 - 0.15 * T.invRainFactor;
    float altRaw = pow2(1.0 - clamp((wRel.y + cameraPos.y) - 63.1, 0.0, 60.0) / 60.0);
    float camAlt = pow2(1.0 - clamp(cameraPos.y - 63.1, 0.0, 60.0) / 60.0);
    float altFac = (altRaw * 0.9 + 0.1) * (1.0 - 0.75 * camAlt * T.invRainFactor);
    atmFog = clamp01(atmFog * (0.2 + 0.8 * sqrt2(T.eyeBrightnessM)) * (1.0 - T.caveFactor) * altFac);
    if (atmFog > 1e-4) {
        float blend = (T.invNightFactor < 0.999)
            ? safePow(T.invNightFactor, 4.0 - VdotS - 2.5 * T.sunVisibility2)
            : 1.0;
        vec3 atmCol = P.dayDown * (0.9 + 0.3 * T.noonFactor);
        if (blend < 0.999) {
            float ar2 = altRaw * altRaw;
            float nightMult = 2.5 - 0.625 * max(ar2 * ar2, T.rainFactor);
            atmCol = mix(P.nightUp * (nightMult * (1.0 - blend)), atmCol, blend);
        }
        color.rgb = mix(color.rgb, atmCol, atmFog);
    }

    float skyFade = 0.0;
    if (borderFog > 0.0005) {
        if (!hasDither) dither = fract(Bayer64(gl_FragCoord.xy) + GOLDEN_RATIO * T.frameMod);
        vec3 borderCol = GetSky(T, P, VdotU, VdotS, dither, true, false);
        color.rgb = mix(color.rgb, borderCol, borderFog);
        skyFade = borderFog * float(T.isEyeInWater == 0);
    }

    if (T.isEyeInWater == 1) {
        float wf = clamp01(1.0 - exp(-pow2(lViewPos / 48.0)));
        color.rgb = mix(color.rgb, P.waterFog, wf);
    } else if (T.isEyeInWater == 2) {
        float lf = clamp01(1.0 - exp(-max0(lViewPos * 3.0 - u_FogStart) / max(u_FogEnd - u_FogStart, 0.5)));
        color.rgb = mix(color.rgb, fogColor * 5.0, lf);
    } else if (T.isEyeInWater == 3) {
        float pf = clamp01(1.0 - exp(-lViewPos * lViewPos));
        color.rgb = mix(color.rgb, fogColor, pf);
    }

    color.a = clamp01(prevAlpha * (1.0 - skyFade));
    fragColor = vec4(cleanHDR(color.rgb), color.a);
}