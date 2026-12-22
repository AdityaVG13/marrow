#version 330 core
#define SHADER_STYLE 4
// Bloodstream v4 - Complementary r5.7.1 dedicated Forward+ opaque/cutout fragment shader.
// Clean-room implementation targeting OpenGL 3.3/4.1 Core (no #include, no binding=).
// Fuses gbuffers_terrain + terrainIPBR + mainLighting + shadowSampling + deferred1 fog.
// Outputs Complementary gamma-like (~2.2) color into v3HdrTex (linearized once in final_hdr).

#if SHADER_STYLE == 1
    #define COMP_SUN_PATH_ROT 0.0
    #define PERPENDICULAR_TWEAKS
#else
    #define COMP_SUN_PATH_ROT -40.0
    #define GLOWING_ORES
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

// ---- Inputs from sodium_fwd_hdr.vsh ----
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
float pow4(float x) { float x2 = x * x; return x2 * x2; }
float pow1_5(float x) { float o = 1.0 - x; return x - x * o * o; }
float sqrt1(float x) { return x * (2.0 - x); }
float sqrt2(float x) { float o = max0(1.0 - x); float o2 = o * o; return 1.0 - o2 * o2; }
float sqrt3(float x) { float o = max0(1.0 - x); float o2 = o * o; float o4 = o2 * o2; return 1.0 - o4 * o4; }
float smoothstep1(float x) { return x * x * (3.0 - 2.0 * x); }
float GetLuminance(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
vec3 DoLuminanceCorrection(vec3 c) { return c / max(GetLuminance(c), 1e-6); }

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
float Bayer4(vec2 c)  { return 0.25 * Bayer2(0.5 * c)  + Bayer2(c); }
float Bayer8(vec2 c)  { return 0.25 * Bayer4(0.5 * c)  + Bayer2(c); }
float Bayer16(vec2 c) { return 0.25 * Bayer8(0.5 * c)  + Bayer2(c); }
float Bayer32(vec2 c) { return 0.25 * Bayer16(0.5 * c) + Bayer2(c); }
float Bayer64(vec2 c) { return 0.25 * Bayer32(0.5 * c) + Bayer2(c); }

float ignShadow(vec2 p, float frameMod) {
    float n = fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
    return fract(n + GOLDEN_RATIO * frameMod);
}

// Exact shared shadow distortion matching shaders-v2/sodium_shadow.vsh
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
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

// Complementary GGX (viewDir points FROM camera TO surface)
// Uses exact spherical-area GetNoHSquared only near glossy mirror lobe; standard NoH^2 elsewhere (0.000 diff).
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
    float frameMod;
    float eyeBrightnessM;
    float caveFactor;
    float nightVision;
    float heldLight;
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

    T.frameMod       = mod(clipPlanes.w, 3600.0);
    T.eyeBrightnessM = clamp01(extra[18].w / 240.0);
    T.caveFactor     = clamp(1.0 - cameraPos.y / 61.9, 0.0, 1.0 - T.eyeBrightnessM);
    T.nightVision    = clamp01(playerState.y);
    T.heldLight      = clamp01(playerState.w) * 15.0;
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

float GetAtmFogAltitudeFactor(float alt) {
    return pow2(1.0 - clamp(alt - 63.1, 0.0, 60.0) / 60.0);
}

vec3 GetSkyForBorder(CompTime T, vec3 skyColor, vec3 fogColor, float VdotU, float VdotS, float dither,
                     vec3 dayUp, vec3 dayMid, vec3 dayDown, vec3 sunsetDownP,
                     vec3 nightUp, vec3 nightMid, vec3 nightDown, vec3 caveFog) {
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

    float VdotUM1 = pow2(1.0 - VdotUmax0);
    VdotUM1 = safePow(VdotUM1, 1.0 - VdotSM2 * 0.4);
    VdotUM1 = mix(VdotUM1, 1.0, T.rainFactor2 * 0.15);
    vec3 finalSky = mix(upColor, middleColor, VdotUM1);

    float VdotUM2 = smoothstep1(pow2(1.0 - abs(VdotU)));
    VdotUM2 *= (0.7 - nfM + VdotSM1 * (0.3 + nfM)) * T.invNoonFactor * T.sunFactor;
    finalSky = mix(finalSky, sunsetDownP * (1.0 + VdotSM1 * 0.3), VdotUM2 * T.invRainFactor);

    float VdotUM3 = smoothstep1(min(max0(-VdotU + 0.08) / 0.35, 1.0));
    vec3 sgm = vec3(VdotUM3 * VdotUM3, sqrt1(VdotUM3), sqrt3(VdotUM3));
    sgm = mix(vec3(VdotUM3), sgm, 0.75 - 0.5 * T.rainFactor);
    finalSky = mix(finalSky, downColor, sgm);

    if (T.isEyeInWater == 1) {
        vec3 waterFog = safePow3(max(fogColor, vec3(1e-5)), vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
        finalSky = mix(finalSky * 3.0, waterFog, VdotUmax0M);
    }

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

    finalSky = mix(finalSky, caveFog, T.caveFactor * VdotUmax0M);
    finalSky += (dither - 0.5) / 128.0;
    return finalSky;
}

// Single-call-site Complementary shadow PCF matching shaders-v2/sodium_shadow.vsh (sc.z *= 0.25)
// Reuses vertex-interpolated v_ShadowClip (affine ortho shadowMatrix) to avoid per-pixel mat4*vec4 + div.
float sampleCompShadow(vec3 deltaPos, float offset, int shadowSamples, bool leaves,
                       float zBias, float frameMod) {
    vec3 sc = v_ShadowClip + mat3(shadowMatrix) * deltaPos;
    float distBias = (shadowParams2.x > 0.001) ? shadowParams2.x : (13.0 / 15.0);
    sc.xy = bsDistortShadow(sc.xy, distBias);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    sc.z -= zBias;

    vec2 centered = sc.xy * 2.0 - 1.0;
    if (dot(centered, centered) >= 0.996 || sc.z <= 0.0 || sc.z >= 1.0) {
        return 1.0;
    }

    float ign = ignShadow(gl_FragCoord.xy, frameMod);
    float invSamples = 1.0 / float(shadowSamples);
    float acc = 0.0;
    for (int i = 0; i < 4; i++) {
        if (i >= shadowSamples) break;
        float x = ign + float(i);
        float n = fract(x * 2.427) * 3.1415;
        float frac = x * invSamples;
        vec2 off2 = vec2(cos(n), sin(n)) * (1.4 * frac * offset);
        float zM = leaves ? (sc.z - 0.12 * offset * frac) : sc.z;
        acc += texture(uShadowTex, vec3(clamp(sc.xy + off2, vec2(0.001), vec2(0.999)), zM));
        acc += texture(uShadowTex, vec3(clamp(sc.xy - off2, vec2(0.001), vec2(0.999)), zM));
    }
    return acc * (0.5 * invSamples);
}

// Single-call-site Overworld terrain lighting + fog (spec sections 5 & 6)
vec3 shadeCompTerrain(CompTime T, vec3 colorP, vec3 colorTint, float glColorA,
                      vec2 dGlColorA, vec3 dWdx, vec3 dWdy,
                      vec3 Ngeom, vec3 wRel, vec3 viewDirW, float lViewPos,
                      vec2 lmCoord, uint matId) {
    vec3 skyColor = max(extra[20].rgb, vec3(0.0));
    vec3 fogColor = max(extra[19].rgb, vec3(0.0));

    // Stage 0 (gbuffers) lightColor & ambientColor (spec section 2.1; uniform day/rain fast paths)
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

    // Base albedo in gamma-like space (NO linearization!)
    vec3 color = colorP * colorTint;

    // Terrain IPBR material properties (spec section 6.3, mapped from BlockMaterialCache 5-bit matId)
    int   subsurfaceMode       = 0;
    bool  noSmoothLighting     = false;
    bool  noDirectionalShading = false;
    bool  noVanillaAO          = false;
    bool  centerShadowBias     = false;
    float smoothnessG          = 0.0;
    float highlightMult        = 1.0;
    float emission             = 0.0;
    vec3  shadowMult           = vec3(1.0);
    vec3  normalM              = Ngeom;

    if (matId == 2u) {
        // Leaves (10009)
        subsurfaceMode = 2;
        float f = min1(pow2(color.g - 0.15 * (color.r + color.b)) * 2.5);
        smoothnessG = f * 0.4;
        highlightMult = (f * 4.0 + 2.0) * (1.0 - pow4(clamp01(1.0 + dot(normalM, viewDirW))));
        shadowMult = vec3(sqrt1(max0(max(lmCoord.y, min1(lmCoord.x * 2.0)) - 0.95) * 20.0));
    } else if (matId == 3u || matId == 4u || matId == 5u) {
        // Grounded/upper waving foliage (10005/10021)
        subsurfaceMode = 1;
        noSmoothLighting = true;
        noDirectionalShading = true;
        normalM = vec3(0.0, 1.0, 0.0);
        shadowMult *= 1.0 + 0.004 * T.noonFactor * max0(80.0 - lViewPos);
        color *= 0.97;
    } else if (matId == 21u) {
        // Non-waving / underwater foliage (10017)
        subsurfaceMode = 1;
        noSmoothLighting = true;
        noDirectionalShading = true;
        normalM = vec3(0.0, 1.0, 0.0);
    } else if (matId == 6u) {
        // Vines (10013)
        subsurfaceMode = 3;
        centerShadowBias = true;
        noSmoothLighting = true;
        smoothnessG = color.g * 0.5;
        highlightMult = color.g * 4.0 + 2.0;
    } else if (matId == 17u) {
        // Grass block (10132) / dirt (10128)
        if (colorTint.b < 0.98) {
            smoothnessG = pow2(color.g);
        } else {
            smoothnessG = color.r * 0.1 + 0.1;
        }
    } else if (matId == 16u) {
        // Sand (10232) vs gravel (10724)
        if (color.r - color.b > 0.08) {
            smoothnessG = min1(pow4(pow4(color.g)) * 2.0);
            float bf = mix(0.75, 1.0, pow4(color.r));
            shadowMult = vec3(bf);
            highlightMult = 2.0 / bf;
        } else {
            smoothnessG = min1(pow4(color.g) * 2.0);
        }
    } else if (matId == 18u) {
        // Snow (10952)
        float g16 = pow4(pow4(color.g));
        smoothnessG = (1.0 - pow4(g16) * 0.3) * 0.4;
        float bf = mix(0.75, 1.0, pow4(color.r));
        shadowMult = vec3(bf);
        highlightMult = 2.0 / bf;
    } else if (matId == 19u) {
        // Wood planks / logs (10156/10160)
        smoothnessG = min1(pow2(dot(color, color)) * 0.105);
    } else if (matId == 20u) {
        // Stone / cobblestone (10080/10152)
        smoothnessG = min1(pow4(color.g) * 2.0);
    } else if (matId == 15u) {
        // Metals / gems
        smoothnessG = clamp01(0.45 + 0.35 * GetLuminance(color));
        highlightMult = 2.0;
    } else if (matId == 7u) {
        // Lava / magma
        emission = smoothstep(0.25, 0.72, color.r) * 3.2;
        noDirectionalShading = true;
        noVanillaAO = true;
    } else if (matId == 8u) {
        // Torch / lantern / fire / candle
        emission = smoothstep(0.45, 0.85, max(color.r, color.g)) * 2.8;
        noDirectionalShading = true;
        noVanillaAO = true;
    } else if (matId == 9u) {
        // Glowstone / shroomlight / warm light
        emission = smoothstep(0.22, 0.72, GetLuminance(color)) * 2.6;
        noVanillaAO = true;
    } else if (matId == 10u) {
        // Sea lantern / beacon / cool light
        emission = smoothstep(0.28, 0.78, max(color.g, color.b)) * 2.4;
        noVanillaAO = true;
    } else if (matId == 28u) {
        // End rod / pearlescent froglight
        emission = 2.4;
        noVanillaAO = true;
    } else if (matId == 26u) {
        // Redstone
        if (color.r > color.g * 1.6 + 0.15) emission = 1.6;
    } else if (matId == 11u) {
        // Ores (glowing only in Unbound SHADER_STYLE == 4)
        smoothnessG = 0.25;
#ifdef GLOWING_ORES
        float cMax = max(colorP.r, max(colorP.g, colorP.b));
        float cMin = min(colorP.r, min(colorP.g, colorP.b));
        float chroma = cMax - cMin;
        if (chroma > 0.10) {
            emission = smoothstep(0.10, 0.34, chroma) * 1.4;
        }
#endif
    } else if (matId == 31u) {
        emission = smoothstep(0.50, 0.90, GetLuminance(color)) * 1.2;
    }

    // Lightmap helpers
    float lmY2 = pow2(lmCoord.y);
    float lmYM = smoothstep1(lmCoord.y);
    float skyLightShadowMult = pow2(pow2(lmY2));

    // Geometric dot products (world space == view space because gbufferModelView is orthonormal)
    float NdotL = dot(normalM, T.lightDirW);
    float NdotLmax0 = max0(NdotL);
    float NdotU = normalM.y;
    float NdotUmax0 = max0(NdotU);
    float absNdotE = abs(normalM.x);
    float absNdotN = abs(normalM.z);
    float absNdotE2 = pow2(absNdotE);
    float geoNdotU = Ngeom.y;

    float NdotLM = (subsurfaceMode != 0) ? 1.0 : (max0(NdotL + 0.4) * 0.714);

    // Shadow sampling (spec section 6.5)
    float sDist = max(shadowParams.y, 16.0);
    float shadowLength = sDist * 0.9166667 - lViewPos;
    vec3 shadowMultBeforeLighting = shadowMult;
    float subsurfaceHighlight = 0.0;
    bool shadowsEnabled = (T.profile > 0 && shadowParams.w > 0.5 && shadowParams.x > 1.0);

    if (shadowsEnabled && shadowLength > 1e-6) {
        if (NdotLM > 1e-4 && shadowMult.r > 1e-5 && T.shadowTime > 1e-4) {
            vec3 centerPlayerPos = floor(wRel + cameraPos.xyz + Ngeom * 0.01) - cameraPos.xyz + 0.5;
            vec3 deltaPos;
            if (centerShadowBias || subsurfaceMode == 1) {
                deltaPos = (centerPlayerPos - wRel) * (0.5 - 0.5 * lmYM);
            } else {
                float centerFactor = max(glColorA, lmYM);
#ifdef PERPENDICULAR_TWEAKS
                if (geoNdotU > 0.99) {
                    float dAx = dGlColorA.x;
                    float dAy = dGlColorA.y;
                    if (abs(dAx) + abs(dAy) > 1e-5) {
                        vec3 aoGrad = dAx * safeNorm(dWdx, vec3(0.0))
                                    + dAy * safeNorm(dWdy, vec3(0.0));
                        vec2 gxz = aoGrad.xz;
                        vec2 lxz = T.lightDirW.xz;
                        float gl2 = dot(gxz, gxz);
                        float ll2 = dot(lxz, lxz);
                        if (gl2 > 1e-10 && ll2 > 1e-10 && T.lightDirW.y < 0.99999) {
                            float dp = dot(gxz * inversesqrt(gl2), lxz * inversesqrt(ll2));
                            float dither = fract(Bayer64(gl_FragCoord.xy) + GOLDEN_RATIO * T.frameMod);
                            if (dp < 0.3 + 0.4 * dither) {
                                centerFactor = sqrt1(max0(glColorA - 0.55) / 0.45);
                            }
                        }
                    }
                }
#endif
                float cf2 = centerFactor * centerFactor;
                deltaPos = (centerPlayerPos - wRel) * (0.2 * (1.0 - cf2 * cf2));
            }

            if (subsurfaceMode != 1) {
                vec3 shadL = safeNorm(shadowLightDirWorld.xyz, T.lightDirW);
                float NdotLshad = max0(dot(Ngeom, shadL));
                float distanceBias = 0.12 + 0.0008 * lViewPos * sqrt(lViewPos);
                vec3 bias = Ngeom * distanceBias * (2.0 - 0.95 * NdotLshad);
                if (subsurfaceMode == 2) {
                    bias *= vec3(0.0, 0.0, -0.5);
                }
                deltaPos += bias;
            }

            float offset = 0.00098;
            bool leaves = false;
            float zBias = 0.00018; // precision safety for sc.z *= 0.25 on D24
#ifdef PERPENDICULAR_TWEAKS
            if (subsurfaceMode == 0) {
                offset *= 1.0 + pow2(absNdotN);
            }
#endif
            if (subsurfaceMode != 0) {
                float vdL = max0(dot(viewDirW, T.lightDirW));
                float vdL2 = vdL * vdL;
                float lightFactor = pow4(vdL2) * vdL2 * float(T.isEyeInWater == 0);
                if (subsurfaceMode == 1) {
                    offset = 0.0005235 * lmYM + 0.0009765;
                    // Exact mainLighting.glsl:248 (scaled 0.25/0.20) with minimal D24 floor so short grass self-shadows
                    zBias = max0(NdotL * 0.000125) * lmYM + 0.00002;
                    subsurfaceHighlight = lightFactor * 0.8;
                } else if (subsurfaceMode == 2) {
                    leaves = true;
                    offset = 0.0005235 * lmYM + 0.0009765;
                    zBias += 0.00022 * lmYM;
                    subsurfaceHighlight = lightFactor * 0.6;
                }
            }

            offset *= (1.0 + T.rainFactor2 * 2.0) * 1.3875;
            int shadowSamples = (T.profile == 1) ? 2 : (2 + 2 * int(subsurfaceMode > 0 && lViewPos < 10.0));
            float sVis = sampleCompShadow(deltaPos, offset, shadowSamples, leaves, zBias, T.frameMod);
            vec3 shadowVis = vec3(sVis);
            // Approximate Comp's water colored shadow (shadowcolor0, spec §6.4 & §6.5) since water
            // skips Bloodstream's single opaque shadow map; dry sunlit ravines (lmY == 1) & caves (sVis == 0) untouched.
            float worldY = wRel.y + cameraPos.y;
            if (sVis > 1e-4 && worldY < 62.88 && (lmCoord.y < 0.985 || matId == 21u)) {
                float uwMask = (matId == 21u) ? 1.0 : smoothstep(0.985, 0.94, lmCoord.y);
                float cm = 2.5 + 5.5 * pow1_5(lmCoord.y) + 2.0 * lmY2;
                float cp = mix(1.5 + 0.5 * float(T.isEyeInWater == 0), 0.5, lmY2 * lmY2);
#if SHADER_STYLE == 1
                const vec3 waterSc0 = vec3(0.0602, 0.1195, 0.2494);
#else
                const vec3 waterSc0 = vec3(0.0792, 0.1573, 0.3282);
#endif
                vec3 waterShadowCol = min(safePow3(waterSc0 * cm, vec3(cp)), vec3(3.0));
                shadowVis *= mix(vec3(1.0), waterShadowCol, uwMask);
            }
            shadowMult *= shadowVis;
        }

        const float shadowSmooth = 16.0;
        if (shadowLength < shadowSmooth) {
            float shadowMixer = max0(shadowLength / shadowSmooth);
            if (subsurfaceMode != 0) {
                float smM = pow2(shadowMixer);
                if (subsurfaceMode == 1) {
                    skyLightShadowMult *= mix(0.6 + 0.3 * pow2(T.noonFactor), 1.0, smM);
                } else {
                    skyLightShadowMult *= mix(NdotL * 0.4999 + 0.5, 1.0, smM);
                }
                subsurfaceHighlight *= shadowMixer;
            }
            shadowMult = mix(vec3(skyLightShadowMult) * shadowMultBeforeLighting, shadowMult, shadowMixer);
        }
    } else {
        if (subsurfaceMode == 1) {
            skyLightShadowMult *= 0.6 + 0.3 * pow2(T.noonFactor);
        } else if (subsurfaceMode != 0) {
            skyLightShadowMult *= NdotL * 0.4999 + 0.5;
        }
        shadowMult *= skyLightShadowMult;
    }
    shadowMult *= max0(NdotLM * T.shadowTime);

    // Blocklight curve (spec section 6.6)
    float lmXM = 0.0;
    if (lmCoord.x > 1e-4) {
        if (!noSmoothLighting) {
            float lx2 = lmCoord.x * lmCoord.x;
            float lx4 = lx2 * lx2;
            float lx8 = lx4 * lx4;
            lmXM = safePow(lx8 * (3.8 - 0.6 * VS_BRIGHT) + lmCoord.x * (1.8 + 0.6 * VS_BRIGHT), 2.25);
        } else {
            lmXM = lmCoord.x * lmCoord.x * lmCoord.x * 10.0;
        }
    }
    float daylightFactor = lmYM * T.invRainFactor * T.sunVisibility;
    emission *= 1.0 - 0.25 * daylightFactor;
    vec3 blockLighting = lmXM * BLOCKLIGHT_COL;

    // Overworld ambient / blocklight tweaks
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

    // Held lighting
    if (T.heldLight > 0.01) {
        float dh = length(wRel + vec3(0.0, 0.7, 0.0)) + 6.0;
        float h1 = safePow(T.heldLight * 0.47 / dh, 4.0);
        vec3 blCorr = DoLuminanceCorrection(BLOCKLIGHT_COL + vec3(0.001));
        vec3 heldLighting = (h1 * h1) * (blCorr * blCorr);
        blockLighting = sqrt(blockLighting * blockLighting + heldLighting);
    }

    // Minimum lighting
    vec3 minLighting = (0.005625 + VS_BRIGHT * 0.043) * vec3(0.45, 0.475, 0.6) * (1.0 - lmYM)
                     + T.nightVision * vec3(0.5, 0.5, 0.75);

    // Directional shading
    float directionShade = 1.0;
    if (!noDirectionalShading) {
        directionShade = (0.75 + NdotU * 0.25) * (1.0 - 0.1 * absNdotE2) * (1.0 + 0.075 * absNdotN);
        lightColorM *= 1.0 + absNdotE2 * 0.75;
#ifdef PERPENDICULAR_TWEAKS
        float ssF = float(subsurfaceMode);
        ambientColorM = mix(ambientColorM, lightColorM, (0.05 + 0.03 * ssF) * absNdotN * lmY2);
        float nf4 = pow4(T.noonFactor);
        float nf20 = pow4(nf4) * nf4;
        lightColorM *= 1.0 + max0(1.0 - ssF) * nf20 * (pow2(absNdotN) * 0.8 - absNdotE2 * 0.2);
#endif
    }

    // Scene lighting + Vanilla AO
    vec3 sceneLighting = lightColorM * shadowMult + ambientColorM * ambientMult;
    float vanillaAO = glColorA;
    if (subsurfaceMode != 0) {
        vanillaAO = mix(min1(vanillaAO * 1.15), 1.0, shadowMultFloat);
    } else if (!noVanillaAO) {
        float v = min1(vanillaAO + 0.08);
        float aoExp = 1.0 + dot(sceneLighting, sceneLighting) * 0.02
                    + NdotUmax0 * (0.15 + 0.25 * pow2(T.noonFactor * lmY2 * lmY2));
        v = safePow(pow1_5(v), aoExp);
        vanillaAO = v * 0.9 + 0.1;
    }

    // Direct specular (LIGHT_HIGHLIGHT; skip GGX on shadowed/backfacing pixels)
    vec3 lightHighlight = vec3(0.0);
    if ((shadowMult.r + shadowMult.g + shadowMult.b) > 1e-4 && (NdotLmax0 > 1e-4 || subsurfaceHighlight > 1e-4)) {
        float specGGX = (NdotLmax0 > 1e-4)
            ? evalCompGGX(normalM, Ngeom, viewDirW, T.lightDirW, NdotLmax0, smoothnessG)
            : 0.0;
        vec3 highlightColor = safeNorm(safePow3(max(lightColor, vec3(1e-5)), vec3(0.37)), vec3(1.0))
                            * (0.3 + 1.5 * T.sunVisibility2) * (1.0 - 0.85 * T.rainFactor);
        vec3 shadowForSpec = (T.isEyeInWater != 1) ? shadowMult : (safePow3(shadowMult, vec3(0.25)) * 0.35);
        lightHighlight = shadowForSpec * (subsurfaceHighlight + specGGX * highlightMult)
                       * highlightColor * pow2(T.moonPhaseInf);
    }

    // Final combine in gamma-like space
    vec3 finalDiffuse = sqrt(max(pow2(directionShade * vanillaAO)
                      * (blockLighting + sceneLighting * sceneLighting + minLighting)
                      + vec3(emission * emission), vec3(0.0)));
    color = color * finalDiffuse + lightHighlight;

    // ---- Fog (spec section 5: DoCaveFog -> DoAtmosphericFog -> DoBorderFog -> DoWaterFog) ----
    vec3 caveFogColor = vec3(0.13, 0.13, 0.15) * (0.7 + 0.3 * VS_BRIGHT);
    if (T.caveFactor > 1e-4) {
        float cf = T.caveFactor * (0.9 - 0.9 * exp(-lViewPos * 0.015));
        color = mix(color, caveFogColor, clamp01(cf));
    }

    // DoAtmosphericFog & DoBorderFog (evaluate sky palette lazily only when fog is visible)
    float renDisFactor = min1(192.0 / T.renderDist);
    float atmBase = (T.rainFactor > 1e-4)
        ? safePow(lViewPos * (0.001 - 0.0007 * T.rainFactor), 2.0 - T.rainFactor2)
        : pow2(lViewPos * 0.001);
    float atmFog = 1.0 - exp(-atmBase * lViewPos * renDisFactor);
    atmFog *= 0.95 - 0.1 - 0.15 * T.invRainFactor;
    float altRaw = GetAtmFogAltitudeFactor(wRel.y + cameraPos.y);
    float altFac = (altRaw * 0.9 + 0.1) * (1.0 - 0.75 * GetAtmFogAltitudeFactor(cameraPos.y) * T.invRainFactor);
    atmFog = clamp01(atmFog * (0.2 + 0.8 * sqrt2(T.eyeBrightnessM)) * (1.0 - T.caveFactor) * altFac);

    float lPos = max(length(wRel.xz), abs(wRel.y));
    float borderRatio = lPos / T.renderDist;
    float borderFog = (borderRatio > 0.58) ? clamp01(1.0 - exp(-3.0 * pow4(pow4(borderRatio)))) : 0.0;

    if (atmFog > 1e-4 || borderFog > 0.0005) {
        vec3 skySqrt = sqrt(max(skyColor, vec3(0.0)));
        vec3 skyM  = skySqrt;
        vec3 skyM2 = skyColor;
        if (T.rainStrength > 1e-4) {
            float invRainStr2 = pow2(1.0 - T.rainStrength);
            skyM  = mix(max(skySqrt, vec3(0.63, 0.67, 0.73)), skySqrt, invRainStr2);
            skyM2 = mix(max(skyColor, T.sunFactor * vec3(0.265, 0.295, 0.35)), skyColor, invRainStr2);
        }

        vec3 noonUp      = safePow3(skyM, vec3(2.9)) * (vec3(0.85, 0.92, 0.81) + T.rainFactor * vec3(0.1, 0.0, 0.1));
        vec3 noonDown    = skyM * (vec3(0.9) + T.rainFactor * (vec3(-0.15, -0.3, -0.42) + vec3(0.0, 0.02, 0.08) * T.noonFactor)) + noonUp * 0.25;
        vec3 sunsetMid   = skyM2 * (vec3(1.8, 1.3, 1.2) + vec3(0.15, 0.25, -0.05) * T.rainFactor2);
        vec3 sunsetDownP = vec3(1.45, 0.86, 0.5) - vec3(0.8, 0.3, 0.0) * T.rainFactor;
        vec3 sunsetDown  = sunsetDownP * 0.5 + 0.25 * sunsetMid;
        vec3 dayDown     = mix(noonDown, sunsetDown, T.invNoonFactor2);

        float VdotS = dot(viewDirW, T.sunDirW);
        vec3 nightUp = vec3(0.0);
        if (T.invNightFactor < 0.999 || borderFog > 0.0005) {
            vec3 nightColFactor = 0.9 * vec3(0.07, 0.14, 0.24) * (1.0 - 0.5 * T.rainFactor) + skyColor;
            nightUp = safePow3(nightColFactor, vec3(0.90)) * 0.45;
        }

        if (atmFog > 1e-4) {
            float blend = (T.invNightFactor < 0.999)
                ? safePow(T.invNightFactor, 4.0 - VdotS - 2.5 * T.sunVisibility2)
                : 1.0;
            vec3 atmCol = dayDown * (0.9 + 0.3 * T.noonFactor);
            if (blend < 0.999) {
                float ar2 = altRaw * altRaw;
                float nightMult = 2.5 - 0.625 * max(ar2 * ar2, T.rainFactor);
                atmCol = mix(nightUp * (nightMult * (1.0 - blend)), atmCol, blend);
            }
            color = mix(color, atmCol, atmFog);
        }

        if (borderFog > 0.0005) {
            vec3 noonMid   = skyM * sqrt(max(skyM, vec3(0.0))) * (vec3(1.3) + T.rainFactor * (vec3(-0.1, -0.4, -0.6) + vec3(0.0, 0.06, 0.12) * T.noonFactor)) + noonUp * 0.65;
            vec3 sunsetUp  = skyM2 * (vec3(0.72, 0.522, 0.47) + vec3(0.1, 0.2, 0.35) * T.rainFactor2);
            vec3 dayUp     = mix(noonUp, sunsetUp, T.invNoonFactor2);
            vec3 dayMid    = mix(noonMid, sunsetMid, T.invNoonFactor2);
            vec3 nightMid  = sqrt(max(nightUp, vec3(0.0))) * 0.65;
            vec3 nightDown = nightMid * vec3(0.82, 0.82, 0.88);
            float dither   = fract(Bayer64(gl_FragCoord.xy) + GOLDEN_RATIO * T.frameMod);
            vec3 borderCol = GetSkyForBorder(T, skyColor, fogColor, viewDirW.y, VdotS, dither,
                                             dayUp, dayMid, dayDown, sunsetDownP,
                                             nightUp, nightMid, nightDown, caveFogColor);
            color = mix(color, borderCol, borderFog);
        }
    }

    // DoWaterFog (when camera is underwater)
    if (T.isEyeInWater == 1) {
        vec3 waterFogCol = safePow3(max(fogColor, vec3(1e-5)), vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * VS_BRIGHT);
        float wf = clamp01(1.0 - exp(-pow2(lViewPos / 48.0)));
        color = mix(color, waterFogCol, wf);
    } else if (T.isEyeInWater == 2) {
        float lf = clamp01(1.0 - exp(-max0(lViewPos * 3.0 - u_FogStart) / max(u_FogEnd - u_FogStart, 0.5)));
        color = mix(color, fogColor * 5.0, lf);
    } else if (T.isEyeInWater == 3) {
        float pf = clamp01(1.0 - exp(-lViewPos * lViewPos));
        color = mix(color, fogColor, pf);
    }

    return color;
}

void main() {
    vec4 colorP = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && colorP.a < v_AlphaCutoff) {
        discard;
    }
    if (colorP.a <= 0.00001) {
        discard;
    }

    // Vanilla passthrough when Bloodstream is inactive (keeps Sodium uniforms active)
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = colorP.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        fragColor = vec4(cleanHDR(mix(base, u_FogColor.rgb, clamp01(fogF) * u_FogColor.a)), colorP.a);
        return;
    }

    // Non-Overworld (Nether/End) clean fallback in gamma-like space
    if (abs(worldState.w) >= 0.5) {
        bool isNether = (worldState.w < -0.5);
        vec3 amb = isNether ? vec3(0.42, 0.20, 0.14) : vec3(0.28, 0.24, 0.36);
        vec3 blk = safePow(v_LightCoord.x, 2.2) * vec3(1.15, 0.72, 0.42);
        vec3 col = colorP.rgb * v_Color.rgb * (v_Color.a * 0.85 + 0.15) * (amb + blk);
        if (v_MatId == 7u) col = colorP.rgb * 2.5;
        vec3 fCol = max(extra[19].rgb, isNether ? vec3(0.22, 0.07, 0.04) : vec3(0.06, 0.04, 0.09));
        float ff = clamp01(smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 8.0), v_FragDist));
        fragColor = vec4(cleanHDR(mix(col, fCol, ff)), 1.0);
        return;
    }

    vec3 wRel = v_WorldRel;
    float lViewPos = length(wRel);
    vec3 viewDirW = (lViewPos > 1e-4) ? (wRel / lViewPos) : vec3(0.0, 0.0, -1.0);

    // Exact flat world geometric normal from derivatives (uniform control flow)
    vec3 dWdx = dFdx(wRel);
    vec3 dWdy = dFdy(wRel);
    vec3 nc = cross(dWdx, dWdy);
    float nl2 = dot(nc, nc);
    vec3 Ngeom = (nl2 > 1e-12) ? (nc * inversesqrt(nl2)) : vec3(0.0, 1.0, 0.0);

    // oldLighting = false + separateAo = true: strip vanilla directional faceShade from v_Color.a
    float maxAbsN = max(abs(Ngeom.x), max(abs(Ngeom.y), abs(Ngeom.z)));
    bool unshadedModel = (v_MatId == 3u || v_MatId == 4u || v_MatId == 5u || v_MatId == 6u || v_MatId == 21u)
                      || (maxAbsN < 0.9);
    float faceShade = unshadedModel ? 1.0
                    : ((Ngeom.y > 0.5) ? 1.0
                    : ((Ngeom.y < -0.5) ? 0.5
                    : ((abs(Ngeom.x) > 0.5) ? 0.6 : 0.8)));
    float rawAo = (v_Color.a < 0.1) ? 1.0 : v_Color.a;
    float glColorA = clamp01(rawAo / faceShade);
#ifdef PERPENDICULAR_TWEAKS
    vec2 dGlColorA = vec2(dFdx(glColorA), dFdy(glColorA));
#else
    vec2 dGlColorA = vec2(0.0);
#endif

    CompTime T = evalCompTime();
    vec2 lmCoord = clamp(v_LightCoord, vec2(0.0), vec2(1.0));

    vec3 outCol = shadeCompTerrain(T, colorP.rgb, v_Color.rgb, glColorA,
                                   dGlColorA, dWdx, dWdy,
                                   Ngeom, wRel, viewDirW, lViewPos, lmCoord, v_MatId);
    fragColor = vec4(cleanHDR(outCol), 1.0);
}