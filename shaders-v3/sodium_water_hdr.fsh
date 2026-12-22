#version 330 core
// Bloodstream v3 - Sodium 0.6.13 HDR Forward+ translucent/water chunk fragment shader.
// Outputs LINEAR HDR radiance, alpha-blended onto GL_R11F_G11F_B10F hdrDepthFbo.
// Zero depth copy, zero HDR copy. Fixed samplers: u_BlockTex=0, u_LightTex=1, uShadowTex=6, uNoise=7.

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
    // extra[0] = (netherFog.rgb, netherAmbient.r)
    // extra[1] = (endSky.rgb, endGlow.r)
    // extra[2] = (endFog.rgb, endGlow.g)
    // extra[3] = (auroraB.rgb, endGlow.b)
    // extra[4] = (eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled)
    // extra[5] = (fogRain.rgb, rainStrength)
};

// ---- Fixed sampler units ----
uniform sampler2D u_BlockTex;       // unit 0: block atlas
uniform sampler2D u_LightTex;       // unit 1: vanilla lightmap (active in .vsh)
uniform sampler2DShadow uShadowTex; // unit 6: 2048x2048 distorted shadow map (hardware PCF)
uniform sampler2D uNoise;           // unit 7: 256x256 tileable noise (R val, G fBM, B Voronoi, A IGN)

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

const float PI  = 3.14159265358979;
const float TAU = 6.28318530717959;
const float GOLDEN_ANGLE = 2.39996323;
const float HDR_MAX = 40.0;

// 4 non-collinear rotation matrices for anisotropic 4-octave ocean waves
const mat2 ROT1 = mat2( 0.9511, -0.3090,  0.3090,  0.9511); //  +18 deg
const mat2 ROT2 = mat2( 0.6820,  0.7314, -0.7314,  0.6820); //  -47 deg
const mat2 ROT3 = mat2( 0.2924, -0.9563,  0.9563,  0.2924); //  +73 deg
const mat2 ROT4 = mat2(-0.6157,  0.7880, -0.7880, -0.6157); // -128 deg

float sat(float x) { return clamp(x, 0.0, 1.0); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 srgbToLin(vec3 c) {
    c = max(c, vec3(0.0));
    return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878);
}

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

float ign(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

vec3 cleanHDR(vec3 c) {
    bvec3 bad = isnan(c);
    bvec3 inf = isinf(c);
    if (bad.r || inf.r) c.r = 0.0;
    if (bad.g || inf.g) c.g = 0.0;
    if (bad.b || inf.b) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}

// ---- Pack state (all palette colors LINEAR after load) ----
struct Pack {
    vec3 sunCol;      float sunI;
    vec3 moonCol;     float moonI;
    vec3 ambSky;      float ambBoost;
    vec3 ambGround;   float shadowStr;
    vec3 skyZen;
    vec3 skyHor;      float fogDens;
    vec3 fogCol;      float fogStart;
    vec3 cloudLit;    float cloudCov;
    vec3 cloudShad;   float cloudH;
    vec3 wShallow;    float wClarity;
    vec3 wDeep;       float wReflect;
    vec3 torchCol;    float emissive;
    vec3 shadowTint;
    vec3 aurora;      float auroraI;
    float cloudSpeed;
    float waterWaveSpeed;
    float waterWaveAmp;
    float waterFresnel;
    float fogHeight;
    // v3 optics
    float sunBloom;
    float cloudBrightness;
    float cloudShadow;
    float cloudScale;
    float waterRoughness;
    float waterSpecHdr;
    float waterDarkness;
    float waterWaveScale;
    float hazeStrength;
    float shadowContrast;
    float skyHorPow;
    float cloudV3Style;
    float fogHazeWarmth;
    float waterFresnelMin;
    // dimension / weather extras
    vec3 netherFog;
    vec3 endFog;
    vec3 fogRain;
};

vec3 optColor(vec3 srgb, vec3 fb) {
    float mx = max(max(srgb.r, srgb.g), srgb.b);
    return mx > 0.01 ? srgbToLin(srgb) : fb;
}

void fillExtras(inout Pack p, vec4 e6, vec4 e7, vec4 e8, vec4 e9, vec4 e10) {
    bool hasV3 = (e8.x > 1e-4 || e8.z > 1e-4 || e9.y > 1e-4 || e10.x > 1e-4);
    p.sunBloom        = hasV3 ? clamp(e6.w, 0.0, 2.0)   : 0.85;
    p.cloudBrightness = hasV3 ? clamp(e7.y, 0.4, 2.2)   : 1.15;
    p.cloudShadow     = hasV3 ? clamp(e7.z, 0.15, 0.95) : 0.55;
    p.cloudScale      = hasV3 ? clamp(e7.w, 0.5, 2.0)   : 1.0;
    p.waterRoughness  = hasV3 ? clamp(e8.x, 0.025, 0.35): 0.09;
    p.waterSpecHdr    = hasV3 ? clamp(e8.y, 0.0, 50.0)  : 26.0;
    p.waterDarkness   = hasV3 ? clamp(e8.z, 0.03, 1.0)  : 0.45;
    p.waterWaveScale  = hasV3 ? clamp(e8.w, 0.4, 2.5)   : 1.0;
    p.hazeStrength    = hasV3 ? clamp(e9.x, 0.0, 1.8)   : 0.65;
    p.shadowContrast  = hasV3 ? clamp(e9.y, 0.4, 1.6)   : 1.0;
    p.skyHorPow       = hasV3 ? clamp(e10.x, 1.2, 6.5)  : 2.8;
    p.cloudV3Style    = hasV3 ? clamp(e10.y, 0.0, 6.0)  : 2.0;
    p.fogHazeWarmth   = hasV3 ? clamp(e10.z, 0.0, 1.2)  : 0.55;
    p.waterFresnelMin = hasV3 ? clamp(e10.w, 0.005, 0.45): 0.06;

    p.netherFog = optColor(extra[0].rgb, srgbToLin(vec3(0.42, 0.11, 0.05)));
    p.endFog    = optColor(extra[2].rgb, srgbToLin(vec3(0.11, 0.10, 0.22)));
    p.fogRain   = optColor(extra[5].rgb, srgbToLin(vec3(0.48, 0.53, 0.59)));
}

Pack loadCur() {
    Pack p;
    p.sunCol         = srgbToLin(frame[0].rgb);  p.sunI      = max(frame[0].a, 0.0);
    p.moonCol        = srgbToLin(frame[1].rgb);  p.moonI     = max(frame[1].a, 0.0);
    p.ambSky         = srgbToLin(frame[2].rgb);  p.ambBoost  = max(frame[2].a, 0.0);
    p.ambGround      = srgbToLin(frame[3].rgb);  p.shadowStr = sat(frame[3].a);
    p.skyZen         = srgbToLin(frame[4].rgb);
    p.skyHor         = srgbToLin(frame[5].rgb);  p.fogDens   = max(frame[5].a, 0.0);
    p.fogCol         = srgbToLin(frame[6].rgb);  p.fogStart  = sat(frame[6].a);
    p.cloudLit       = srgbToLin(frame[7].rgb);  p.cloudCov  = sat(frame[7].a);
    p.cloudShad      = srgbToLin(frame[8].rgb);  p.cloudH    = max(frame[8].a, 96.0);
    p.wShallow       = srgbToLin(frame[9].rgb);  p.wClarity  = sat(frame[9].a);
    p.wDeep          = srgbToLin(frame[10].rgb); p.wReflect  = max(frame[10].a, 0.0);
    p.torchCol       = srgbToLin(frame[11].rgb); p.emissive  = max(frame[11].a, 0.0);
    p.shadowTint     = srgbToLin(frame[12].rgb);
    p.aurora         = srgbToLin(frame[13].rgb); p.auroraI   = max(frame[13].a, 0.0);
    p.cloudSpeed     = style[0].y;
    p.waterWaveSpeed = max(style[1].x, 0.05);
    p.waterWaveAmp   = clamp(style[1].y, 0.0, 2.0);
    p.waterFresnel   = clamp(style[1].w, 0.0, 1.5);
    p.fogHeight      = sat(style[2].z);
    fillExtras(p, extra[6], extra[7], extra[8], extra[9], extra[10]);
    return p;
}

Pack loadPrev() {
    Pack p;
    p.sunCol         = srgbToLin(prevFrame[0].rgb);  p.sunI      = max(prevFrame[0].a, 0.0);
    p.moonCol        = srgbToLin(prevFrame[1].rgb);  p.moonI     = max(prevFrame[1].a, 0.0);
    p.ambSky         = srgbToLin(prevFrame[2].rgb);  p.ambBoost  = max(prevFrame[2].a, 0.0);
    p.ambGround      = srgbToLin(prevFrame[3].rgb);  p.shadowStr = sat(prevFrame[3].a);
    p.skyZen         = srgbToLin(prevFrame[4].rgb);
    p.skyHor         = srgbToLin(prevFrame[5].rgb);  p.fogDens   = max(prevFrame[5].a, 0.0);
    p.fogCol         = srgbToLin(prevFrame[6].rgb);  p.fogStart  = sat(prevFrame[6].a);
    p.cloudLit       = srgbToLin(prevFrame[7].rgb);  p.cloudCov  = sat(prevFrame[7].a);
    p.cloudShad      = srgbToLin(prevFrame[8].rgb);  p.cloudH    = max(prevFrame[8].a, 96.0);
    p.wShallow       = srgbToLin(prevFrame[9].rgb);  p.wClarity  = sat(prevFrame[9].a);
    p.wDeep          = srgbToLin(prevFrame[10].rgb); p.wReflect  = max(prevFrame[10].a, 0.0);
    p.torchCol       = srgbToLin(prevFrame[11].rgb); p.emissive  = max(prevFrame[11].a, 0.0);
    p.shadowTint     = srgbToLin(prevFrame[12].rgb);
    p.aurora         = srgbToLin(prevFrame[13].rgb); p.auroraI   = max(prevFrame[13].a, 0.0);
    p.cloudSpeed     = prevStyle[0].y;
    p.waterWaveSpeed = max(prevStyle[1].x, 0.05);
    p.waterWaveAmp   = clamp(prevStyle[1].y, 0.0, 2.0);
    p.waterFresnel   = clamp(prevStyle[1].w, 0.0, 1.5);
    p.fogHeight      = sat(prevStyle[2].z);
    fillExtras(p, extra[11], extra[12], extra[13], extra[14], extra[15]);
    return p;
}

// ---- Shared sky gradient & horizon glow (matched 1:1 to sodium_fwd_hdr.fsh & sky_full.fsh) ----
vec3 bsSkyBase(Pack P, vec3 rd, vec3 sunDir, float day, float rain) {
    float up = max(rd.y, 0.0);
    float grad = pow(1.0 - up, P.skyHorPow);
    float sunUp = smoothstep(-0.16, 0.06, sunDir.y) * day;

    vec2 rdH = normalize(rd.xz + vec2(1e-5, 2e-5));
    vec2 sunH = normalize(sunDir.xz + vec2(1e-5, 2e-5));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az;
    float az4 = az2 * az2;

    vec3 zen = mix(P.skyZen * 0.92, P.fogRain * 0.48, rain * 0.55);
    vec3 hor = mix(P.skyHor * 0.86, P.fogRain * 0.85, rain * 0.65);
    vec3 sunHue = mix(P.sunCol / max(luma(P.sunCol), 0.08), vec3(1.0, 0.94, 0.80), 0.42);
    float warmW = sat((az4 * 0.72 + az2 * 0.18) * P.fogHazeWarmth * 0.58) * sunUp;
    vec3 warmHor = mix(hor, sunHue * vec3(1.08, 0.93, 0.78) * (0.58 + 0.30 * sat(P.sunI)), 0.52);
    hor = mix(hor, warmHor, warmW);

    return mix(zen, hor, grad);
}

vec3 bsHorizonColor(Pack P, vec3 viewDir, vec3 sunDir, float day, float rain) {
    vec3 hd = safeNorm(vec3(viewDir.x, max(viewDir.y * 0.15, 0.0), viewDir.z), vec3(1.0, 0.0, 0.0));
    float sunUp = smoothstep(-0.16, 0.06, sunDir.y) * day;
    float clearF = 1.0 - rain * 0.80;
    vec3 baseHor = bsSkyBase(P, hd, sunDir, day, rain);
    vec3 fogBase = mix(P.fogCol * 0.86, P.fogRain * 0.85, rain * 0.55);
    vec3 seam = mix(fogBase, baseHor, 0.52);
    vec3 sunHue = mix(P.sunCol / max(luma(P.sunCol), 0.08), vec3(1.0, 0.95, 0.82), 0.40);
    float cosS = max(dot(hd, sunDir), 0.0);
    float cs2 = cosS * cosS;
    float cs4 = cs2 * cs2;
    float mieH = cs4 * (0.08 + 0.14 * cs4) * P.sunBloom * (0.25 + 0.75 * P.fogHazeWarmth) * sunUp * clearF;
    return seam + sunHue * mieH;
}

// Fast sky + horizon glow + 1-tap reflected cloud tint along R
vec3 bsSkyReflection(Pack P, vec3 R, vec3 wRel, vec3 sunDir, float day, float rain, float time) {
    if (worldState.w < -0.5) {
        return mix(P.netherFog * 1.15, P.netherFog * 0.42, sat(R.y * 1.6));
    }
    if (worldState.w > 0.5) {
        return mix(P.endFog * 1.15, P.endFog * 0.50 + P.aurora * 0.15, sat(R.y * 1.4));
    }

    vec3 refl = bsSkyBase(P, R, sunDir, day, rain);
    // Warm sun-side corona glow in reflected sky (tightened so troughs stay deep and crisp between glints)
    float cosS = max(dot(R, sunDir), 0.0);
    float specGate = sat(P.waterSpecHdr / 16.0);
    if (specGate > 0.01) {
        float halo = pow(cosS, 10.0) * 0.12 + pow(cosS, 42.0) * 0.16;
        refl += mix(P.sunCol, vec3(1.0, 0.94, 0.80), 0.45) * (halo * (0.35 + 0.55 * P.sunBloom) * specGate * day * (1.0 - 0.75 * rain));
    }

    // Fast 1-tap reflected cloud tint
    if (P.cloudV3Style > 0.5 && P.cloudCov > 0.02 && R.y > 0.02) {
        float alt = max(P.cloudH - cameraPos.y, 24.0);
        float tHit = min(alt / max(R.y, 0.08), 4200.0);
        vec2 cPos = mod(cameraPos.xz + wRel.xz + R.xz * tHit, 2048.0);
        vec2 cuv = cPos * (0.00088 * P.cloudScale) + vec2(time * P.cloudSpeed * 0.0016, time * P.cloudSpeed * 0.0006);
        float cn = textureLod(uNoise, cuv, 0.0).g;
        float thr = 0.78 - P.cloudCov * 0.38;
        float cMask = smoothstep(thr, thr + 0.20, cn)
                    * smoothstep(0.02, 0.18, R.y)
                    * (1.0 - 0.45 * rain);
        vec3 cLit = P.cloudLit * P.cloudBrightness;
        vec3 cShd = mix(P.cloudShad * P.cloudShadow, cLit * 0.55, 0.22);
        vec3 cCol = mix(cShd, cLit, smoothstep(thr, thr + 0.35, cn) * 0.75 + 0.25 * cosS * day);
        refl = mix(refl, cCol, cMask * 0.62);
    }
    return refl;
}

// ---- Distorted shadow map lookup for water & translucent surfaces ----
float sampleWaterShadow(vec3 shadowClip, vec3 Ngeom, vec3 L, float dist, float skyLight) {
    float lightFade = smoothstep(0.35, 0.90, skyLight);
    int profile = int(clamp(floor(ctrl.z + 0.5), 0.0, 4.0));
    if (profile <= 0 || shadowParams.w <= 0.5 || shadowParams.x <= 1.0) return lightFade;
    if (abs(worldState.w) >= 0.5 || skyLight <= 0.02) return lightFade;

    float sDist = max(shadowParams.y, 16.0);
    if (dist >= sDist * 1.02) return lightFade;

    float nBias = 0.06 * (1.0 + 0.012 * dist);
    vec3 sc = shadowClip + mat3(shadowMatrix) * (Ngeom * nBias);

    float distBias = shadowParams2.x > 0.001 ? shadowParams2.x : 0.82;
    float factor = mix(1.0, length(sc.xy), distBias);
    sc.xy = bsDistortShadow(sc.xy, distBias);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;

    if (sc.x <= 0.002 || sc.x >= 0.998 || sc.y <= 0.002 || sc.y >= 0.998 || sc.z <= 0.0 || sc.z >= 1.0) {
        return lightFade;
    }

    float slope = 1.0 - clamp(dot(Ngeom, L), 0.0, 1.0);
    float biasZ = (0.00035 + 0.00045 * slope) * factor * factor + 0.00022;
    float refZ = sc.z - biasZ;

    float vis;
    if (profile <= 1) {
        vis = texture(uShadowTex, vec3(sc.xy, refZ));
    } else {
        int taps = (profile == 2) ? 2 : 4;
        float radius = (1.65 + 0.12 * float(taps)) / max(shadowParams.x, 256.0);
        float ang = ign(gl_FragCoord.xy) * TAU;
        float ca = cos(ang);
        float sa = sin(ang);
        float invTaps = 1.0 / float(taps);
        vis = 0.0;
        for (int i = 0; i < 4; i++) {
            if (i >= taps) break;
            float r = sqrt((float(i) + 0.5) * invTaps);
            float th = float(i) * GOLDEN_ANGLE;
            vec2 d = vec2(cos(th), sin(th)) * r;
            vec2 rot = vec2(d.x * ca - d.y * sa, d.x * sa + d.y * ca);
            vis += texture(uShadowTex, vec3(sc.xy + rot * radius, refZ));
        }
        vis *= invTaps;
    }

    float distFade = 1.0 - smoothstep(sDist * 0.82, sDist, dist);
    vec2 edgeD = min(sc.xy, vec2(1.0) - sc.xy);
    float edgeFade = smoothstep(0.005, 0.04, min(edgeD.x, edgeD.y));
    return clamp(mix(lightFade, vis, distFade * edgeFade), 0.0, 1.0);
}

// ---- Exact GGX NDF & Smith-GGX geometry term ----
float D_GGX(float NdotH, float rough) {
    float a = rough * rough;
    float a2 = a * a;
    float d = NdotH * NdotH * (a2 - 1.0) + 1.0;
    return a2 / max(PI * d * d, 1e-8);
}

float G_Smith(float NdotV, float NdotL, float rough) {
    float a = rough * rough;
    float k = (a + 0.001) * 0.5;
    float gv = NdotV / (NdotV * (1.0 - k) + k);
    float gl = NdotL / (NdotL * (1.0 - k) + k);
    return gv * gl;
}

// ---- 4-octave animated directional wave height fields (uNoise.g, uNoise.b & uNoise.r) ----
// Split into low (broad swells) and high (crisp faceted ripples) so each uses a texel-matched
// finite-difference epsilon (eliminates 8-bit RGBA8 quantization banding, same 12 taps).
float waterHeightLow(vec2 wp, float t, float freq) {
    vec2 p1 = (ROT1 * wp) * vec2(0.022, 0.042) * freq + vec2( t * 0.030,  t * 0.015);
    vec2 p2 = (ROT2 * wp) * vec2(0.056, 0.092) * freq + vec2(-t * 0.045,  t * 0.034) + vec2(0.37, 0.61);
    return textureLod(uNoise, p1, 0.0).g * 0.38 + textureLod(uNoise, p2, 0.0).g * 0.28;
}

float waterHeightHigh(vec2 wp, float t, float freq, float midFade, float fineFade) {
    vec2 p3 = (ROT3 * wp) * vec2(0.122, 0.178) * freq + vec2( t * 0.074, -t * 0.056) + vec2(0.73, 0.19);
    vec2 p4 = (ROT4 * wp) * vec2(0.265, 0.365) * freq + vec2(-t * 0.108, -t * 0.082) + vec2(0.14, 0.83);
    vec4 n4 = textureLod(uNoise, p4, 0.0);
    float fine = n4.b * 0.52 + n4.r * 0.48;
    return textureLod(uNoise, p3, 0.0).b * (0.22 * midFade) + fine * (0.14 * fineFade);
}

// ---- Water shading (matId == 1) ----
vec4 shadeWater(Pack P, vec3 Ngeom, vec3 viewDir, vec3 wRel, float dist3, float distXZ,
                float blockLight, float skyLight, float shadowVis, float time) {
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    float day   = overworld ? clamp(shadowLightDirWorld.w, 0.0, 1.0) : 0.0;
    vec3 L      = safeNorm(shadowLightDirWorld.xyz, sunDir);
    vec3 V      = -viewDir;

    // 4-octave animated finite-difference wave normal (anisotropic view-aligned micro-facets)
    vec2 wp = cameraPos.xz + wRel.xz;
    float freq = P.waterWaveScale;
    float wt = time * P.waterWaveSpeed;
    float midFade  = 1.0 / (1.0 + 0.000095 * dist3 * dist3);
    float fineFade = 1.0 / (1.0 + 0.00042 * dist3 * dist3);
    float invFreq = 1.0 / max(freq, 0.4);
    float epsLow  = (0.30 + dist3 * 0.0028) * invFreq;
    float epsHigh = (0.072 + dist3 * 0.00075) * invFreq;

    float hLC = waterHeightLow(wp, wt, freq);
    float hLX = waterHeightLow(wp + vec2(epsLow, 0.0), wt, freq);
    float hLZ = waterHeightLow(wp + vec2(0.0, epsLow), wt, freq);

    vec2 gradLow = vec2(hLX - hLC, hLZ - hLC) / epsLow;
    vec2 gradHigh = vec2(0.0);
    if (midFade > 0.04) {
        float hHC = waterHeightHigh(wp, wt, freq, midFade, fineFade);
        float hHX = waterHeightHigh(wp + vec2(epsHigh, 0.0), wt, freq, midFade, fineFade);
        float hHZ = waterHeightHigh(wp + vec2(0.0, epsHigh), wt, freq, midFade, fineFade);
        gradHigh = vec2(hHX - hHC, hHZ - hHC) / epsHigh;
    }

    // Stretch wave micro-facets horizontally relative to view so reflections break into crisp sparkling ribbons
    vec2 vFwd = distXZ > 1e-4 ? (wRel.xz / distXZ) : vec2(0.0, -1.0);
    vec2 vRight = vec2(-vFwd.y, vFwd.x);
    float gFwd = dot(gradLow, vFwd) * 1.12 + dot(gradHigh, vFwd) * 1.48;
    float gRight = dot(gradLow, vRight) * 0.92 + dot(gradHigh, vRight) * 0.78;
    vec2 grad = vFwd * gFwd + vRight * gRight;

    // Crisp faceted ocean ripples with smooth distance attenuation (zero TV-static grain at far range)
    float slopeAmp = (0.16 + 0.88 * P.waterWaveAmp) * (0.50 + 0.50 / (1.0 + dist3 * 0.011));
    vec3 Nwave = safeNorm(vec3(-grad.x * slopeAmp, 1.0, -grad.y * slopeAmp), vec3(0.0, 1.0, 0.0));

    // Preserve smooth geometric normal on vertical waterfall faces & extreme grazing angles
    float flatW = smoothstep(0.30, 0.92, abs(Ngeom.y));
    float NdotVgeom = clamp(dot(Ngeom, V), 0.001, 1.0);
    float grazeSafe = 0.34 + 0.66 * smoothstep(0.0, 0.12, NdotVgeom);
    vec3 N = safeNorm(mix(Ngeom, Nwave, flatW * grazeSafe), Ngeom);
    if (dot(N, V) < 0.02) {
        N = safeNorm(N + V * (0.02 - dot(N, V)), Ngeom);
    }

    // Deep, rich ocean base color (pack water_deep/shallow hue preserved cleanly)
    vec3 deep = mix(P.wShallow, P.wDeep, 0.70) * P.waterDarkness;
    float deepLum = luma(deep);
    deep = mix(deep, vec3(deepLum) * vec3(0.90, 0.96, 1.04), 0.12);

    float sunLum = max(luma(P.sunCol), 1e-4);
    vec3 sunWarm = mix(P.sunCol / sunLum, vec3(1.0, 0.94, 0.80), 0.38) * sunLum;
    vec3 lightCol = mix(P.moonCol * P.moonI, sunWarm * P.sunI, day) * mix(1.0, 0.35, rain);
    float skyMask = overworld ? pow(max(skyLight, 0.0), 1.40) : max(pow(max(skyLight, 0.0), 1.2), 0.55);
    vec3 hemi = mix(P.ambGround, P.ambSky, 0.72);
    vec3 amb = hemi * (0.48 / pow(max(P.shadowContrast, 0.5), 0.65)) * (1.0 + P.ambBoost * 0.36) * skyMask
             + P.ambGround * 0.020 + vec3(0.005, 0.007, 0.010);
    float bl = blockLight * blockLight * blockLight;
    vec3 torchL = bl * 1.4 * P.torchCol;
    float crestShade = 0.84 + 0.28 * sat(N.y * 0.5 + 0.5 - grad.x * 0.14);
    vec3 body = deep * (amb + lightCol * (0.14 + 0.28 * shadowVis) + torchL) * crestShade;

    // Physically balanced Schlick Fresnel (deep dark troughs for BSL/MakeUp/Insanity, airy blue for Comp/Potato)
    float NdotV = clamp(dot(N, V), 0.001, 1.0);
    float F0 = P.waterFresnelMin;
    float fresnel = F0 + (1.0 - F0) * pow(1.0 - NdotV, 4.4);
    float reflMix = clamp(fresnel * mix(0.06, 0.76, sat(P.wReflect)), F0 * sat(P.wReflect * 2.0), 0.82);

    // Rich sky + horizon + 1-tap cloud reflection (attenuated by skyLight so caves stay dark)
    vec3 R = reflect(-V, N);
    R.y = abs(R.y) + 0.025;
    R = safeNorm(R, vec3(0.0, 1.0, 0.0));
    vec3 skyRefl = bsSkyReflection(P, R, wRel, sunDir, day, rain, time) * 0.82;
    vec3 refl = mix(P.ambGround * 0.12 + torchL * 0.20, skyRefl, skyMask);

    // Seamless cylindrical horizon fog parameters (also gates extreme-distance specular)
    float rdBlocks = max(extra[16].x, 96.0);
    float borderFog = smoothstep(rdBlocks * 0.56, rdBlocks * 0.94, distXZ);

    // Opaque deep ocean for low-clarity packs (<=0.35), crystal-clear translucent kelp for Mellow/Mini (>=0.85)
    float clearFactor = clamp(1.38 - P.wClarity * 0.96, 0.30, 1.28);
    float baseAlpha = mix(0.68, 0.94, pow(1.0 - NdotVgeom, 0.95)) * clearFactor;
    float alpha = clamp(mix(baseAlpha, 0.97, smoothstep(0.08, 0.62, fresnel) * clearFactor), 0.28, 0.97);

    // Blazing physically-shaped HDR GGX sun reflection path (+ broad golden bloom lobe)
    vec3 specCol = vec3(0.0);
    if (overworld && skyLight > 0.05 && P.waterSpecHdr > 0.05) {
        float NdotL = max(dot(N, L), 0.0);
        if (NdotL > 1e-4) {
            vec3 H = safeNorm(L + V, N);
            float NdotH = max(dot(N, H), 0.0);
            float VdotH = max(dot(V, H), 0.0);
            float Fspec = max(F0, 0.03) + (1.0 - max(F0, 0.03)) * pow(1.0 - VdotH, 4.0);

            // Tight crisp sparkling primary GGX lobe + restrained warm secondary sheen (no blurry cone)
            float rBase = P.waterRoughness;
            float rTight = max(0.018, rBase * 0.42);
            float r1 = sqrt(rTight * rTight + min(dist3 * dist3 * 0.28e-7, 0.00048));
            float r2 = clamp(r1 * 2.7, 0.07, 0.52);

            float denom = max(4.0 * NdotV * NdotL, 1e-4);
            float lobe1 = min((D_GGX(NdotH, r1) * G_Smith(NdotV, NdotL, r1) / denom) * NdotL, 28.0);
            float lobe2 = (D_GGX(NdotH, r2) * G_Smith(NdotV, NdotL, r2) / denom) * NdotL;
            float sparkle = 1.0 + 1.35 * smoothstep(0.9985, 0.99985, NdotH);

            float radScale = mix(P.moonI * 0.18, 1.0, day) * P.waterSpecHdr
                           * shadowVis * skyMask * (1.0 - 0.82 * rain) * (1.0 - borderFog * 0.85);
            vec3 sunHue = mix(P.sunCol / sunLum, vec3(1.0, 0.92, 0.70), 0.55);
            vec3 coreTint = mix(P.moonCol, mix(sunHue, vec3(1.0, 0.98, 0.86), 0.56), day);
            vec3 haloTint = mix(P.moonCol, mix(sunHue, vec3(1.0, 0.78, 0.38), 0.58), day);
            specCol = (coreTint * (lobe1 * sparkle * 1.25) + haloTint * (0.042 * lobe2)) * Fspec * radScale;
        }
    }

    // Compensate for straight alpha blending so additive specular stays blazing even near shore
    float specBoost = 1.0 / max(alpha, 0.40);
    vec3 col = mix(body, refl, reflMix) + specCol * specBoost;
    alpha = clamp(max(alpha, sat(luma(specCol) * 0.22)), 0.24, 0.98);

    // Seamless cylindrical horizon fog (even lighter near-water fog so ocean stays deep & dark!)
    if (playerState.x > 0.5) {
        vec3 uwCol = mix(P.wDeep, P.wShallow, 0.35) * (0.35 + 0.55 * day);
        float uwFog = max(1.0 - exp(-dist3 * (0.042 + (1.0 - P.wClarity) * 0.055)), borderFog);
        col = mix(col, uwCol, sat(uwFog));
        alpha = mix(alpha, 0.95, sat(uwFog));
    } else if (overworld) {
        float expFog;
        if (P.fogDens <= 0.65) {
            float hazeN = sat(P.hazeStrength);
            float fogStartB = rdBlocks * (mix(0.32, 0.14, hazeN) + clamp(P.fogStart, 0.0, 0.60) * 0.36);
            float dFog = max(dist3 - fogStartB, 0.0);
            expFog = 1.0 - exp(-pow(dFog / (rdBlocks * 0.80), 1.38) * P.fogDens * (0.65 + 1.35 * hazeN) * (1.0 + 0.65 * rain));
            float nearAtten = mix(0.55, 0.95, smoothstep(rdBlocks * 0.42, rdBlocks * 0.72, distXZ));
            expFog *= nearAtten;
        } else {
            float fogStartB = 26.0 + clamp(P.fogStart, 0.0, 0.35) * 48.0;
            float dFog = max(dist3 - fogStartB, 0.0);
            // Keep Insanity's pitch-black ocean moody and dark while Spook/Hysteria soften into mist
            float horrorAtten = mix(0.32, 0.78, sat(P.wReflect * 1.6));
            float rate = (0.0075 + (P.fogDens - 0.65) * 0.018) * horrorAtten * (1.0 + 0.45 * rain);
            expFog = 1.0 - exp(-dFog * rate);
        }

        float totalFog = max(expFog, borderFog);
        if (totalFog > 0.001) {
            vec3 horCol = bsHorizonColor(P, viewDir, sunDir, day, rain);
            vec3 fogBase = mix(P.fogCol * 0.86, P.fogRain * 0.85, rain * 0.55);
            float cosS = max(dot(viewDir, sunDir), 0.0);
            float cs2 = cosS * cosS;
            float mie = cs2 * cs2 * cosS * P.hazeStrength * P.fogHazeWarmth * day * (1.0 - 0.68 * rain);
            vec3 warmTint = mix(P.sunCol, P.skyHor, 0.35) * vec3(1.06, 0.94, 0.80);
            float fogBias = (P.fogDens > 0.65) ? 0.52 : 0.24;
            vec3 aerialCol = mix(horCol, fogBase, fogBias) + warmTint * mie * 0.32;
            vec3 fogCol = mix(aerialCol, horCol, borderFog * borderFog);
            // Let blazing GGX sun glint punch subtly through mid-distance haze
            float fogW = totalFog * mix(1.0, 0.62, sat(luma(specCol) * 0.08) * (1.0 - borderFog));
            col = mix(col, fogCol, fogW);
        }
        alpha = mix(alpha, 0.98, borderFog * 0.85);
        // Feather alpha smoothly to 0 at the outermost ring so open sky meets water with zero seam
        alpha *= 1.0 - smoothstep(rdBlocks * 0.72, rdBlocks * 0.94, distXZ);
    } else if (worldState.w < -0.5) {
        float nf = max(1.0 - exp(-dist3 * (0.014 + P.fogDens * 0.018)), borderFog);
        col = mix(col, P.netherFog, sat(nf));
    } else {
        float ef = max(1.0 - exp(-dist3 * (0.008 + P.fogDens * 0.012)), borderFog);
        col = mix(col, P.endFog, sat(ef));
    }

    return vec4(col, sat(alpha));
}

// ---- Ice (12), Glass (13), Slime/Honey (25): crisp tinted Fresnel + subtle GGX ----
vec4 shadeDielectric(Pack P, uint matId, vec3 albedo, float texA, float vertA,
                     vec3 N, vec3 viewDir, vec3 wRel, float dist3, float distXZ,
                     float blockLight, float skyLight, float shadowVis, float time) {
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    float day   = overworld ? clamp(shadowLightDirWorld.w, 0.0, 1.0) : 0.0;
    vec3 L      = safeNorm(shadowLightDirWorld.xyz, sunDir);
    vec3 V      = -viewDir;

    float NdotL = max(dot(N, L), 0.0);
    float NdotV = clamp(dot(N, V), 0.001, 1.0);
    float F0 = (matId == 13u) ? 0.05 : 0.035;
    float fres = F0 + (1.0 - F0) * pow(1.0 - NdotV, 4.5);

    float skyMask = overworld ? pow(max(skyLight, 0.0), 1.50) : max(pow(max(skyLight, 0.0), 1.2), 0.55);
    vec3 hemi = mix(P.ambGround, P.ambSky, N.y * 0.5 + 0.5);
    vec3 amb = hemi * (0.42 / max(P.shadowContrast, 0.5)) * (1.0 + P.ambBoost * 0.30) * skyMask + vec3(0.02);
    vec3 lightCol = mix(P.moonCol * P.moonI, P.sunCol * P.sunI, day) * mix(1.0, 0.35, rain);
    vec3 torchL = (blockLight * blockLight * blockLight) * 1.8 * P.torchCol;

    vec3 R = reflect(-V, N);
    R.y = abs(R.y) + 0.02;
    vec3 refl = bsSkyReflection(P, safeNorm(R, vec3(0.0, 1.0, 0.0)), wRel, sunDir, day, rain, time) * skyMask;

    vec3 H = safeNorm(L + V, N);
    float NdotH = max(dot(N, H), 0.0);
    float rough = (matId == 13u) ? 0.065 : ((matId == 12u) ? 0.14 : 0.19);
    float ggx = (D_GGX(NdotH, rough) * G_Smith(NdotV, max(NdotL, 0.001), rough)
              / max(4.0 * NdotV * max(NdotL, 0.001), 1e-4)) * NdotL;
    vec3 spec = lightCol * min(ggx * fres * shadowVis * 1.4, 8.0);

    vec3 body = albedo * (amb + lightCol * (0.20 + 0.85 * NdotL) * shadowVis + torchL);
    float alpha;
    if (matId == 12u) {
        body = mix(body + albedo * 0.08, refl * mix(vec3(1.0), albedo, 0.35), fres * 0.72);
        alpha = clamp(0.64 + fres * 0.28 - P.wClarity * 0.08, 0.50, 0.92);
    } else if (matId == 13u) {
        body = mix(body, refl * mix(vec3(1.0), albedo, 0.55), clamp(fres * 1.10, 0.0, 0.90));
        alpha = clamp(max(texA * vertA, 0.12) + fres * 0.64, 0.10, 0.88);
    } else {
        body = mix(body * 1.08, refl * mix(vec3(1.0), albedo, 0.65), fres * 0.48);
        alpha = clamp(0.56 + fres * 0.32, 0.44, 0.90);
    }
    vec3 col = body + spec;

    float rdBlocks = max(extra[16].x, 96.0);
    float borderFog = smoothstep(rdBlocks * 0.62, rdBlocks * 0.96, distXZ);
    if (overworld) {
        float fogStartB = rdBlocks * (0.24 + clamp(P.fogStart, 0.0, 0.70) * 0.58);
        float dFog = max(dist3 - fogStartB, 0.0);
        float expFog = 1.0 - exp(-pow(dFog / (rdBlocks * 0.95), 1.6) * P.fogDens * 1.15);
        float totalFog = max(expFog, borderFog);
        if (totalFog > 0.001) col = mix(col, bsHorizonColor(P, viewDir, sunDir, day, rain), totalFog);
    } else {
        col = mix(col, worldState.w < -0.5 ? P.netherFog : P.endFog, borderFog);
    }
    return vec4(col, alpha);
}

// ---- Portal (14): glowing HDR violet-magenta swirl (3.0 - 6.0 HDR) ----
vec4 shadePortal(Pack P, vec3 albedo, vec3 rawSrgb, vec3 viewDir, vec3 wRel, float distXZ, float time) {
    vec2 p = v_TexCoord * 2.8 + wRel.xz * 0.12;
    float w1 = textureLod(uNoise, p * 0.55 + vec2(-time * 0.060,  time * 0.042), 0.0).g;
    float w2 = textureLod(uNoise, p * 1.35 + vec2( w1 * 0.32,     time * 0.075), 0.0).g;
    float w3 = textureLod(uNoise, p * 2.65 + vec2(-time * 0.105, -w2 * 0.24),    0.0).b;

    float swirl = sat(w1 * 0.52 + w2 * 0.34 + w3 * 0.24 - 0.08);
    float core = pow(swirl, 2.0);
    float web  = pow(sat(1.0 - abs(w1 - w2) * 2.1), 5.0);

    float isEnd = 1.0 - smoothstep(0.05, 0.24, luma(rawSrgb));
    vec3 colA = mix(vec3(0.62, 0.10, 0.98), vec3(0.14, 0.72, 0.96), isEnd);
    vec3 colB = mix(vec3(1.00, 0.34, 0.84), vec3(0.56, 0.28, 1.00), isEnd);
    vec3 glow = mix(colA, colB, sat(core * 0.78 + w3 * 0.38));

    float pulse = 0.88 + 0.12 * sin(time * 2.5 + w1 * 6.0 + wRel.y * 2.0);
    vec3 col = (albedo * 0.85 + glow * (3.1 + 2.2 * core + 1.4 * web)) * pulse;
    col = clamp(col, vec3(0.0), vec3(6.5));

    float rdBlocks = max(extra[16].x, 96.0);
    float borderFog = smoothstep(rdBlocks * 0.52, rdBlocks * 0.92, distXZ);
    if (abs(worldState.w) < 0.5) {
        vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45));
        col = mix(col, bsHorizonColor(P, viewDir, sunDir, clamp(shadowLightDirWorld.w, 0.0, 1.0), sat(worldState.y)), borderFog);
    } else {
        col = mix(col, worldState.w < -0.5 ? P.netherFog : P.endFog, borderFog);
    }
    return vec4(col, 0.92);
}

// ---- Other translucent materials ----
vec4 shadeOther(Pack P, vec3 albedo, float texA, float vertA, vec3 N, vec3 viewDir,
                float dist3, float distXZ, float blockLight, float skyLight, float shadowVis) {
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    float day   = overworld ? clamp(shadowLightDirWorld.w, 0.0, 1.0) : 0.0;
    vec3 L      = safeNorm(shadowLightDirWorld.xyz, sunDir);
    float NdotL = max(dot(N, L), 0.0);
    float skyMask = overworld ? pow(max(skyLight, 0.0), 1.50) : max(pow(max(skyLight, 0.0), 1.2), 0.55);
    vec3 hemi = mix(P.ambGround, P.ambSky, N.y * 0.5 + 0.5);
    vec3 amb = hemi * (0.42 / max(P.shadowContrast, 0.5)) * (1.0 + P.ambBoost * 0.30) * skyMask + vec3(0.015);
    vec3 lightCol = mix(P.moonCol * P.moonI, P.sunCol * P.sunI, day) * mix(1.0, 0.35, rain);
    float hand = playerState.w * max(0.0, 1.0 - dist3 / 14.0);
    vec3 torchL = (blockLight * blockLight * blockLight * 2.2 + hand * hand * 1.2) * P.torchCol;
    vec3 col = albedo * (amb + lightCol * (0.25 + 0.90 * NdotL) * shadowVis + torchL);
    float rdBlocks = max(extra[16].x, 96.0);
    float borderFog = smoothstep(rdBlocks * 0.52, rdBlocks * 0.92, distXZ);
    if (overworld) {
        col = mix(col, bsHorizonColor(P, viewDir, sunDir, day, rain), borderFog);
    } else {
        col = mix(col, worldState.w < -0.5 ? P.netherFog : P.endFog, borderFog);
    }
    return vec4(col, sat(texA * vertA));
}

vec4 shadeTranslucent(Pack P, uint matId, vec3 albedo, vec3 rawSrgb, float texA, float vertA,
                      vec3 Ngeom, vec3 viewDir, vec3 wRel, float dist3, float distXZ,
                      float blockLight, float skyLight, float shadowVis, float time) {
    if (matId == 1u) {
        return shadeWater(P, Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
    }
    if (matId == 12u || matId == 13u || matId == 25u) {
        return shadeDielectric(P, matId, albedo, texA, vertA, Ngeom, viewDir, wRel,
                               dist3, distXZ, blockLight, skyLight, shadowVis, time);
    }
    if (matId == 14u) {
        return shadePortal(P, albedo, rawSrgb, viewDir, wRel, distXZ, time);
    }
    return shadeOther(P, albedo, texA, vertA, Ngeom, viewDir, dist3, distXZ, blockLight, skyLight, shadowVis);
}

vec4 shadeVanillaLinear(vec3 albedo, float texA, float vertA, vec2 lc) {
    float day = smoothstep(-0.12, 0.12, sunDirWorld.y);
    vec3 skyLm = mix(vec3(0.42, 0.52, 0.85), vec3(0.94, 0.98, 1.0), day) * pow(lc.y, 1.75);
    vec3 blkLm = vec3(1.0, 0.78, 0.52) * pow(lc.x, 1.55);
    vec3 c = albedo * (max(skyLm, blkLm) + vec3(0.035));
    float ff = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
    c = mix(c, srgbToLin(u_FogColor.rgb), sat(ff) * u_FogColor.a);
    return vec4(c, sat(texA * vertA));
}

float computeTransMask(vec2 uv, float worldDist, float aspect, float time) {
    float p = sat(trans.x);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
    if (mode == 0) return step(0.5, p);
    if (mode == 5) return smoothstep(0.0, 1.0, p);
    float s = 0.0;
    float band = 1.0;
    if (mode == 1) {
        float d = sqrt(sat(worldDist / max(trans.z, 8.0)));
        band = rw * 1.5;
        s = d - (p * (1.0 + 2.0 * band) - band);
    } else if (mode == 2) {
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        band = rw * 0.55;
        s = d - mix(-0.38, 1.38, p);
    } else if (mode == 3) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        s = length(q) - (p * (rMax + 2.0 * band) - band);
    } else {
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        band = rw * 0.42;
        s = n - mix(-0.20, 1.20, p);
    }
    return 1.0 - smoothstep(-band, band, s);
}

void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) {
        discard;
    }

    // Exact vanilla passthrough when Bloodstream is inactive (keeps Sodium fog/light uniforms live)
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = diff.rgb * v_Color.rgb * v_VanillaLight;
        vec3 outSrgb = mix(base, u_FogColor.rgb, sat(fogF) * u_FogColor.a);
        fragColor = vec4(extra[16].y > 0.5 ? srgbToLin(outSrgb) : outSrgb, sat(diff.a * v_Color.a));
        return;
    }

    vec3 wRel = v_WorldRel;
    float dist3 = length(wRel);
    float distXZ = length(wRel.xz);
    vec3 viewDir = dist3 > 1e-4 ? (wRel / dist3) : vec3(0.0, 0.0, -1.0);
    vec3 V = -viewDir;

    // Derivative face normal in uniform control flow
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));
    float nl2 = dot(nc, nc);
    vec3 Ngeom = nl2 > 1e-12 ? nc * inversesqrt(nl2) : vec3(0.0, 1.0, 0.0);
    if (dot(Ngeom, V) < 0.0) Ngeom = -Ngeom;

    vec3 rawSrgb = diff.rgb * v_Color.rgb;
    vec3 albedo = srgbToLin(rawSrgb);
    float blockLight = sat(v_LightCoord.x);
    float skyLight = sat(v_LightCoord.y);
    float time = cameraPos.w;

    vec3 L = safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    float shadowVis = sampleWaterShadow(v_ShadowClip, Ngeom, L, dist3, skyLight);

    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    vec4 res;

    if (!transActive && !splitActive) {
        res = ctrl.x < 0.5
            ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
            : shadeTranslucent(loadCur(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                               Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
    } else if (transActive) {
        vec2 uv = gl_FragCoord.xy * screenSize.zw;
        float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.x / max(screenSize.y, 1.0));
        float tm = computeTransMask(uv, dist3, aspect, time);
        if (tm <= 0.001) {
            res = ctrl.y < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadPrev(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
        } else if (tm >= 0.999) {
            res = ctrl.x < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadCur(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
        } else {
            vec4 a = ctrl.y < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadPrev(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
            vec4 b = ctrl.x < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadCur(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
            res = mix(a, b, tm);
        }
    } else {
        float ux = gl_FragCoord.x * screenSize.z;
        if (ux < split.x) {
            res = ctrl.y < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadPrev(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
        } else {
            res = ctrl.x < 0.5
                ? shadeVanillaLinear(albedo, diff.a, v_Color.a, vec2(blockLight, skyLight))
                : shadeTranslucent(loadCur(), v_MatId, albedo, rawSrgb, diff.a, v_Color.a,
                                   Ngeom, viewDir, wRel, dist3, distXZ, blockLight, skyLight, shadowVis, time);
        }
    }

    fragColor = vec4(cleanHDR(res.rgb), sat(res.a));
}
