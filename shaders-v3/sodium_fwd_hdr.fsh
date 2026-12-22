#version 330 core
// Bloodstream v3 - Sodium 0.6.13 HDR Forward+ opaque/cutout chunk fragment shader.
// Outputs LINEAR HDR radiance into GL_R11F_G11F_B10F hdrDepthFbo (NO tonemap, NO gamma).
// Fixed samplers: u_BlockTex=0, u_LightTex=1, uShadowTex=6, uNoise=7.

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

const float PI  = 3.14159265358979;
const float TAU = 6.28318530717959;
const float GOLDEN_ANGLE = 2.39996323;
const float HDR_MAX = 24.0;

float sat(float x) { return clamp(x, 0.0, 1.0); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// Fast exact sRGB -> linear approximation (max err < 0.002, zero pow/exp2/log2).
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

// Exact shared shadow distortion (identical to sodium_shadow.vsh & BLOODSTREAM_V2_UBO.md).
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}

// ---- Pack state (all palette colors LINEAR after load) ----
struct Pack {
    float idx;
    vec3 sunCol;     float sunI;
    vec3 moonCol;    float moonI;
    vec3 ambSky;     float ambBoost;
    vec3 ambGround;  float shadowStr;
    vec3 skyZen;
    vec3 skyHor;     float fogDens;
    vec3 fogCol;     float fogStart;
    vec3 wShallow;   float wClarity;
    vec3 wDeep;
    vec3 torchCol;   float emissive;
    vec3 shadowTint;
    float fogHeight;
    float rainPuddles;
    float celBands;
    // v3 optics (extra[6..10] or extra[11..15])
    float sunBloom;
    float hazeStrength;
    float shadowContrast;
    float leafSss;
    float skyHorPow;
    float fogHazeWarmth;
    // dimension / weather extras
    vec3 netherFog;
    vec3 netherAmb;
    vec3 endFog;
    vec3 fogRain;
};

vec3 optColor(vec3 srgb, vec3 fb) {
    float mx = max(max(srgb.r, srgb.g), srgb.b);
    return mx > 0.01 ? srgbToLin(srgb) : fb;
}

void fillExtras(inout Pack p, vec4 e6, vec4 e8, vec4 e9, vec4 e10) {
    bool hasV3 = (e8.x > 1e-4 || e8.z > 1e-4 || e9.y > 1e-4 || e10.x > 1e-4);
    p.sunBloom       = hasV3 ? clamp(e6.w, 0.0, 2.0)  : 0.85;
    p.hazeStrength   = hasV3 ? clamp(e9.x, 0.0, 1.8)  : 0.65;
    p.shadowContrast = hasV3 ? clamp(e9.y, 0.4, 1.6)  : 1.0;
    p.leafSss        = hasV3 ? clamp(e9.z, 0.0, 1.4)  : 0.65;
    p.skyHorPow      = hasV3 ? clamp(e10.x, 1.2, 6.5) : 2.8;
    p.fogHazeWarmth  = hasV3 ? clamp(e10.z, 0.0, 1.2) : 0.55;

    p.netherFog = optColor(extra[0].rgb, srgbToLin(vec3(0.42, 0.11, 0.05)));
    float naR   = max(extra[0].a, 0.28);
    p.netherAmb = srgbToLin(vec3(naR, naR * 0.48, naR * 0.34));
    p.endFog    = optColor(extra[2].rgb, srgbToLin(vec3(0.11, 0.10, 0.22)));
    p.fogRain   = optColor(extra[5].rgb, srgbToLin(vec3(0.48, 0.53, 0.59)));
}

Pack loadCur() {
    Pack p;
    p.idx         = ctrl.x;
    p.sunCol      = srgbToLin(frame[0].rgb);  p.sunI      = max(frame[0].a, 0.0);
    p.moonCol     = srgbToLin(frame[1].rgb);  p.moonI     = max(frame[1].a, 0.0);
    p.ambSky      = srgbToLin(frame[2].rgb);  p.ambBoost  = max(frame[2].a, 0.0);
    p.ambGround   = srgbToLin(frame[3].rgb);  p.shadowStr = sat(frame[3].a);
    p.skyZen      = srgbToLin(frame[4].rgb);
    p.skyHor      = srgbToLin(frame[5].rgb);  p.fogDens   = max(frame[5].a, 0.0);
    p.fogCol      = srgbToLin(frame[6].rgb);  p.fogStart  = sat(frame[6].a);
    p.wShallow    = srgbToLin(frame[9].rgb);  p.wClarity  = sat(frame[9].a);
    p.wDeep       = srgbToLin(frame[10].rgb);
    p.torchCol    = srgbToLin(frame[11].rgb); p.emissive  = max(frame[11].a, 0.0);
    p.shadowTint  = srgbToLin(frame[12].rgb);
    p.fogHeight   = sat(style[2].z);
    p.rainPuddles = sat(style[2].w);
    p.celBands    = fx.y >= 1.5 ? fx.y : style[3].x;
    fillExtras(p, extra[6], extra[8], extra[9], extra[10]);
    return p;
}

Pack loadPrev() {
    Pack p;
    p.idx         = ctrl.y;
    p.sunCol      = srgbToLin(prevFrame[0].rgb);  p.sunI      = max(prevFrame[0].a, 0.0);
    p.moonCol     = srgbToLin(prevFrame[1].rgb);  p.moonI     = max(prevFrame[1].a, 0.0);
    p.ambSky      = srgbToLin(prevFrame[2].rgb);  p.ambBoost  = max(prevFrame[2].a, 0.0);
    p.ambGround   = srgbToLin(prevFrame[3].rgb);  p.shadowStr = sat(prevFrame[3].a);
    p.skyZen      = srgbToLin(prevFrame[4].rgb);
    p.skyHor      = srgbToLin(prevFrame[5].rgb);  p.fogDens   = max(prevFrame[5].a, 0.0);
    p.fogCol      = srgbToLin(prevFrame[6].rgb);  p.fogStart  = sat(prevFrame[6].a);
    p.wShallow    = srgbToLin(prevFrame[9].rgb);  p.wClarity  = sat(prevFrame[9].a);
    p.wDeep       = srgbToLin(prevFrame[10].rgb);
    p.torchCol    = srgbToLin(prevFrame[11].rgb); p.emissive  = max(prevFrame[11].a, 0.0);
    p.shadowTint  = srgbToLin(prevFrame[12].rgb);
    p.fogHeight   = sat(prevStyle[2].z);
    p.rainPuddles = sat(prevStyle[2].w);
    p.celBands    = fx.y >= 1.5 ? fx.y : prevStyle[3].x;
    fillExtras(p, extra[11], extra[13], extra[14], extra[15]);
    return p;
}

// ---- Shared sky gradient & horizon glow (matched 1:1 to sky_full.fsh seamCol) ----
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

// ---- 2048x2048 distorted shadow map with IGN-rotated Vogel disk PCF ----
// 0 taps on flash (0), 4 on pulse (1), 8 on artery (2), 12 on crimson/overdrive (3+).
float sampleShadowV3(vec3 shadowClip, vec3 Ngeom, vec3 L, float dist, float skyLight, uint matId) {
    float lightFade = smoothstep(0.35, 0.90, skyLight);
    int profile = int(clamp(floor(ctrl.z + 0.5), 0.0, 4.0));
    if (profile <= 0 || shadowParams.w <= 0.5 || shadowParams.x <= 1.0) return lightFade;
    if (abs(worldState.w) >= 0.5 || skyLight <= 0.02) return lightFade;

    float sDist = max(shadowParams.y, 16.0);
    if (dist >= sDist * 1.02) return lightFade;

    // Normal-offset bias (applied in affine ortho shadow space from undistorted v_ShadowClip)
    float matBiasMul = (matId == 2u) ? 0.68 : ((matId >= 3u && matId <= 6u) ? 0.45 : 1.0);
    float nBias = 0.08 * (1.0 + 0.015 * dist) * matBiasMul;
    vec3 sc = shadowClip + mat3(shadowMatrix) * (Ngeom * nBias);

    float distBias = shadowParams2.x > 0.001 ? shadowParams2.x : 0.82;
    float factor = mix(1.0, length(sc.xy), distBias);
    sc.xy = bsDistortShadow(sc.xy, distBias);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;

    if (sc.x <= 0.002 || sc.x >= 0.998 || sc.y <= 0.002 || sc.y >= 0.998 || sc.z <= 0.0 || sc.z >= 1.0) {
        return lightFade;
    }

    // Slope-aware depth bias matched to distortion Jacobian
    float slope = 1.0 - clamp(dot(Ngeom, L), 0.0, 1.0);
    float biasZ = (0.00038 + 0.00056 * slope) * factor * factor + 0.00022;
    float refZ = sc.z - biasZ;

    int taps = (profile == 1) ? 4 : ((profile == 2) ? 8 : 12);
    float res = max(shadowParams.x, 256.0);
    // Crisp yet smooth penumbra (~2 texels on 2048px distorted map; each tap is hw 2x2 PCF)
    float radius = (1.75 + 0.08 * float(taps)) / res;

    float ang = ign(gl_FragCoord.xy) * TAU;
    float ca = cos(ang) * radius;
    float sa = sin(ang) * radius;
    mat2 rotR = mat2(ca, sa, -sa, ca);
    float vis;
    if (profile == 1) {
        // Unrolled 4-tap Vogel disk (100% register-resident on Apple Metal)
        vis = 0.25 * (
            texture(uShadowTex, vec3(sc.xy + rotR * vec2( 0.3536,  0.0000), refZ)) +
            texture(uShadowTex, vec3(sc.xy + rotR * vec2(-0.4516,  0.4136), refZ)) +
            texture(uShadowTex, vec3(sc.xy + rotR * vec2( 0.0691, -0.7876), refZ)) +
            texture(uShadowTex, vec3(sc.xy + rotR * vec2( 0.6045,  0.7138), refZ))
        );
    } else {
        float invTaps = 1.0 / float(taps);
        vis = 0.0;
        for (int i = 0; i < 12; i++) {
            if (i >= taps) break;
            float r = sqrt((float(i) + 0.5) * invTaps);
            float th = float(i) * GOLDEN_ANGLE;
            vis += texture(uShadowTex, vec3(sc.xy + rotR * (vec2(cos(th), sin(th)) * r), refZ));
        }
        vis *= invTaps;
    }

    // Smooth fade to skylight fallback past shadowParams.y * 0.82 and near map border
    float distFade = 1.0 - smoothstep(sDist * 0.82, sDist, dist);
    vec2 edgeD = min(sc.xy, vec2(1.0) - sc.xy);
    float edgeFade = smoothstep(0.005, 0.04, min(edgeD.x, edgeD.y));
    return clamp(mix(lightFade, vis, distFade * edgeFade), 0.0, 1.0);
}

// ---- Cook-Torrance GGX specular (metals, crystals, snow, rain puddles) ----
vec3 evalGGX(vec3 N, vec3 V, vec3 L, float rough, vec3 F0) {
    float NdotL = max(dot(N, L), 0.0);
    if (NdotL <= 1e-4) return vec3(0.0);
    float NdotV = max(dot(N, V), 1e-3);
    vec3 H = safeNorm(L + V, N);
    float NdotH = max(dot(N, H), 0.0);
    float VdotH = max(dot(V, H), 0.0);
    float a = rough * rough;
    float a2 = a * a;
    float dd = NdotH * NdotH * (a2 - 1.0) + 1.0;
    float D = a2 / max(PI * dd * dd, 1e-6);
    float k = a * 0.5;
    float G = (NdotV / (NdotV * (1.0 - k) + k)) * (NdotL / (NdotL * (1.0 - k) + k));
    vec3 F = F0 + (vec3(1.0) - F0) * pow(1.0 - VdotH, 5.0);
    return F * (D * G / max(4.0 * NdotV * NdotL, 1e-4)) * NdotL;
}

// ---- Core terrain PBR shading + seamless horizon fog ----
vec3 shadeTerrain(Pack P, vec3 albedo, vec3 rawSrgb, vec3 texSrgb, vec3 N, vec3 Ngeom,
                  vec3 viewDir, vec3 wRel, float dist3, float distXZ,
                  float blockLight, float skyLight, float shadowVis, uint matId) {
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    float wet  = overworld ? sat(worldState.z) : 0.0;
    float time = cameraPos.w;

    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    float day   = overworld ? clamp(shadowLightDirWorld.w, 0.0, 1.0) : 0.0;
    vec3 L      = safeNorm(shadowLightDirWorld.xyz, sunDir);
    vec3 V      = -viewDir;

    // Gentle warm-golden white-balance so sunlit tree tops pop emerald/lime & sand stays cream
    float sunLum = max(luma(P.sunCol), 1e-4);
    vec3 sunWarm = mix(P.sunCol / sunLum, vec3(1.0, 0.94, 0.82), 0.38) * sunLum;
    vec3 directCol = mix(P.moonCol * P.moonI, sunWarm * P.sunI, day) * mix(1.0, 0.30, rain);
    if (!overworld) {
        directCol = (worldState.w < -0.5) ? (P.netherAmb * 0.45) : (P.endFog * 0.65);
    }

    // Wet rain puddle mask (only on upward-facing sky-exposed solid surfaces)
    float puddle = 0.0;
    if (wet > 0.02 && Ngeom.y > 0.8 && skyLight > 0.80) {
        if (matId == 0u || matId == 16u || matId == 19u || matId == 20u || matId == 30u) {
            vec2 pp = (cameraPos.xz + wRel.xz) * (1.0 / 96.0) + vec2(time * 0.003, time * 0.002);
            float pn1 = textureLod(uNoise, pp, 0.0).r;
            float pn2 = textureLod(uNoise, pp * 2.6 + vec2(0.31, 0.17), 0.0).g;
            float thr = mix(0.62, 0.44, P.rainPuddles);
            float matWet = (matId == 20u || matId == 30u) ? 1.0 : 0.72;
            puddle = smoothstep(thr, thr + 0.18, pn1 * 0.75 + pn2 * 0.25)
                   * sat(wet * 1.25) * mix(0.30, 1.0, P.rainPuddles) * matWet;
            albedo *= mix(1.0, 0.76, sat(wet * 0.85) * (0.55 + 0.45 * puddle));
        }
    }

    // Direct sun / moon lighting (blazing warm golden sunlight vs rich shadow contrast)
    float rawNdotL = dot(N, L);
    float NdotL = max(rawNdotL, 0.0);
    bool isFoliage = (matId >= 2u && matId <= 6u);
    float faceVis = (matId == 2u)
        ? (0.22 + 0.78 * smoothstep(-0.14, 0.22, rawNdotL))
        : (isFoliage ? 1.0 : smoothstep(-0.08, 0.14, rawNdotL));
    vec3 direct = directCol * (0.35 + 1.15 * NdotL) * faceVis * shadowVis;

    // Strong lush backlit + canopy-scattered leaf subsurface scattering (SSS)
    if (isFoliage) {
        float back = max(dot(viewDir, L), 0.0);
        float sss = (back * back * sqrt(back) * 0.90 + 0.26) * P.leafSss * (0.32 + 0.68 * shadowVis);
        vec3 sssTint = mix(vec3(1.0), vec3(1.22, 1.14, 0.58), 0.52);
        direct += directCol * sss * sssTint;
    }

    // Rich, lifted, cinematic atmospheric hemisphere ambient (prevents crushed pitch-black shaded trees)
    float ambLum = max(luma(P.ambSky), 1e-4);
    vec3 ambSkyBal = mix(P.ambSky, vec3(ambLum) * vec3(1.02, 1.00, 0.95), 0.58);
    // Leaves are translucent canopies so vertical sides receive broad sky hemisphere fill
    float hemiW = isFoliage ? (N.y * 0.25 + 0.72) : (N.y * 0.42 + 0.58);
    bool isNether = (worldState.w < -0.5);
    vec3 hemi = mix(P.ambGround, ambSkyBal, sat(hemiW));
    if (isNether) {
        // Warm molten underglow from lava lakes below, moody crimson-obsidian vault above
        vec3 naRaw = max(P.ambSky, P.netherAmb);
        float baseL = max(luma(naRaw), 0.09);
        vec3 naCol = mix(naRaw, vec3(baseL) * vec3(1.32, 0.82, 0.66), 0.35);
        vec3 underGlow = naCol * 1.15 + vec3(0.30, 0.11, 0.048) + P.netherFog * 0.52;
        vec3 upperVault = naCol * 0.85 + vec3(0.14, 0.085, 0.075) + P.netherFog * 0.38;
        hemi = mix(underGlow, upperVault, N.y * 0.5 + 0.5);
    } else if (worldState.w > 0.5) {
        hemi = mix(P.endFog * 0.75, P.endFog * 1.35 + P.ambSky * 0.35, N.y * 0.5 + 0.5);
    }

    // Hue-normalized shadow tint so dark pack shadow_tint hues shadows without washing trees blue
    float tintMax = max(max(P.shadowTint.r, P.shadowTint.g), max(P.shadowTint.b, 0.04));
    vec3 tintHue = P.shadowTint / tintMax;
    vec3 shadowTintEff = isNether ? vec3(1.0) : mix(vec3(0.88, 0.90, 0.92), tintHue, 0.26);

    float skyMask = overworld
        ? pow(max(skyLight, 0.0), 1.35)
        : (isNether ? 0.78 : max(pow(max(skyLight, 0.0), 1.2), 0.58));
    // Blend sky-horizon bounce into ambient so shaded trees harmonize warmly with sunlit morning fog
    vec3 skyBounce = mix(ambSkyBal, P.skyHor * 0.85, 0.28 * sat(P.fogHazeWarmth + 0.2));
    vec3 hemiEff = isNether ? hemi : mix(hemi, max(hemi, skyBounce * 0.65), isFoliage ? 0.55 : 0.32);
    float contrastDiv = pow(max(P.shadowContrast, 0.5), 0.68);
    vec3 shadowAmb = hemiEff * mix(vec3(1.0), shadowTintEff, P.shadowStr * 0.74)
                   * (0.88 / contrastDiv)
                   * (1.0 + P.ambBoost * 0.58) * skyMask;
    if (isFoliage && overworld) {
        shadowAmb *= vec3(1.03, 1.03, 0.96);
    }
    vec3 litAmb = hemiEff * (0.82 + P.ambBoost * 0.42) * skyMask;
    float litMask = shadowVis * faceVis * sat(NdotL * 1.30 + 0.22);
    vec3 ambFloor = isNether ? vec3(0.032, 0.020, 0.020) : vec3(0.018, 0.022, 0.024);
    vec3 ambient = mix(shadowAmb, litAmb, litMask) * mix(1.0, 1.15, rain)
                 + P.ambGround * 0.055
                 + ambFloor * (0.20 + 0.80 * skyMask);
    if (playerState.y > 0.5) {
        ambient = ambient * 1.45 + vec3(0.075);
    }

    // Optional cel-shade quantization (luminance-only, hue preserved)
    if (P.celBands > 1.5) {
        float bands = clamp(P.celBands, 2.0, 8.0);
        float lumD = luma(direct);
        float scale = max(luma(directCol), 1e-4) / bands;
        float tq = lumD / scale;
        float q = (floor(tq) + smoothstep(0.38, 0.62, fract(tq))) * scale;
        direct *= q / max(lumD, 1e-4);
    }

    // Warm/cool blocklight + dynamic hand-light
    float bl = blockLight * blockLight * blockLight;
    float hand = playerState.w * max(0.0, 1.0 - dist3 / 14.0);
    hand = hand * hand * 1.15;
    vec3 torchL = (bl * mix(2.85, 2.10, day) + hand * 1.35) * P.torchCol;

    // Material speculars (metals, crystals, snow sparkle) & wet rain puddles
    vec3 spec = vec3(0.0);
    if (matId == 15u) {
        vec3 F0 = mix(vec3(0.04), albedo, 0.72);
        spec += evalGGX(N, V, L, 0.24, F0) * directCol * shadowVis * 1.25;
        spec += F0 * hemi * 0.14 * skyMask;
    } else if (matId == 22u) {
        vec3 F0 = mix(vec3(0.04), albedo, 0.55);
        spec += evalGGX(N, V, L, 0.16, F0) * directCol * shadowVis * 1.35;
        spec += F0 * hemi * 0.16 * skyMask;
    } else if (matId == 18u) {
        vec3 R = reflect(viewDir, N);
        vec2 sp = (cameraPos.xz + wRel.xz) * 0.29 + vec2(wRel.y * 0.17);
        float glintN = textureLod(uNoise, sp, 0.0).r;
        float glint = smoothstep(0.62, 0.95, glintN) * pow(max(dot(R, L), 0.0), 10.0);
        spec += evalGGX(N, V, L, 0.40, vec3(0.035)) * directCol * shadowVis * 0.75;
        spec += directCol * glint * shadowVis * 1.10;
    }
    if (puddle > 0.01) {
        float NdotV = sat(dot(Ngeom, V));
        float fres = 0.03 + 0.97 * pow(1.0 - NdotV, 5.0);
        vec3 R = reflect(viewDir, Ngeom);
        R.y = abs(R.y) + 0.03;
        vec3 refl = bsSkyBase(P, safeNorm(R, vec3(0.0, 1.0, 0.0)), sunDir, day, rain);
        spec += refl * fres * puddle * 0.85 * skyMask;
        spec += evalGGX(Ngeom, V, L, mix(0.14, 0.055, puddle), vec3(0.045))
              * directCol * shadowVis * puddle * 2.2;
    }

    // HDR glowing emissives: bypass vertex AO/faceShade on untinted light blocks (7,8,9,10,28)
    // and mask dark frames/logs/crusts so lanterns, lava, shroomlights, and sea pickles bloom cleanly.
    vec3 emissiveAdd = vec3(0.0);
    float emMul = 0.0;
    float emMask = 1.0;
    bool untintedEm = (matId == 7u || matId == 8u || matId == 9u || matId == 10u || matId == 28u);
    vec3 emSrgb = untintedEm ? texSrgb : rawSrgb;
    vec3 emAlb = untintedEm ? srgbToLin(texSrgb) : albedo;
    if (untintedEm) {
        float emLum = luma(emSrgb);
        float emMax = max(emSrgb.r, max(emSrgb.g, emSrgb.b));
        float emKey = max(emLum, emMax * 0.72);
        if (matId == 7u) {
            emMul = 2.6; // lava / magma (preserve fiery orange-red crust detail instead of clipping to flat yellow)
            emAlb *= vec3(1.18, 0.66, 0.28);
            emMask = mix(0.08, 1.0, smoothstep(0.32, 0.80, emSrgb.r));
        } else if (matId == 8u) {
            emMul = 8.8; // torch / lantern / campfire / fire / jack_o_lantern / candle
            emMask = smoothstep(0.30, 0.66, emKey);
        } else if (matId == 9u) {
            emMul = 7.0; // glowstone / shroomlight / redstone lamp / ochre & verdant froglight
            emMask = smoothstep(0.26, 0.62, emKey);
        } else if (matId == 10u) {
            emMul = 6.8; // sea lantern / soul / beacon / crying obsidian / sea pickle / glow lichen
            emMask = smoothstep(0.26, 0.62, emKey);
        } else {
            emMul = 7.4; // end rod / pearlescent froglight (28)
        }
    } else if (matId == 26u) {
        emMul = 4.2; // redstone wire / repeater
    } else if (matId == 27u) {
        emMul = 3.2; // sculk
    } else if (matId == 31u) {
        emMul = 4.8; // other emissive
    } else if (matId == 11u) {
        float cmax = max(max(rawSrgb.r, rawSrgb.g), rawSrgb.b);
        float cmin = min(min(rawSrgb.r, rawSrgb.g), rawSrgb.b);
        float satC = cmax > 1e-4 ? (cmax - cmin) / cmax : 0.0;
        if (satC > 0.26) emMul = 3.6;
    }
    if (emMul > 0.0 && emMask > 0.001) {
        float packEm = clamp(0.70 + 0.30 * P.emissive, 0.55, 1.35);
        emissiveAdd = emAlb * (clamp(emMul * packEm, 1.2, 11.5) * emMask);
    }

    vec3 col = albedo * (direct + ambient + torchL) + min(spec, vec3(12.0)) + emissiveAdd;

    // ---- Seamless cylindrical horizon fog + warm golden aerial haze ----
    float rdBlocks = max(extra[16].x, 96.0);
    float borderFog = smoothstep(rdBlocks * 0.62, rdBlocks * 0.96, distXZ);
    float emPunch = sat(luma(emissiveAdd) * 0.12) * (1.0 - borderFog);

    if (playerState.x > 0.5) {
        // Underwater camera fog (let reef sea pickles & sea lanterns shimmer gently through haze)
        vec3 uwCol = mix(P.wDeep, P.wShallow, 0.35) * (0.35 + 0.55 * day);
        float uwRaw = 1.0 - exp(-dist3 * (0.042 + (1.0 - P.wClarity) * 0.055));
        float uwFog = max(uwRaw * (1.0 - 0.22 * emPunch), borderFog);
        col = mix(col, uwCol, sat(uwFog));
    } else if (overworld) {
        float expFog;
        float valleyMist;
        float worldY = cameraPos.y + wRel.y;
        if (P.fogDens <= 0.65) {
            // Normal packs: crisp near trees (10-40m), soft dreamy aerial perspective veil past ~45-80m
            // Clear packs (Bliss/MakeUp/Mini) start late (~70-95m); hazy packs (Comp/SDV/Potato) kiss far ridge gently
            float hazeN = sat(P.hazeStrength);
            float fogStartB = rdBlocks * (mix(0.32, 0.14, hazeN) + clamp(P.fogStart, 0.0, 0.60) * 0.36);
            float dFog = max(dist3 - fogStartB, 0.0);
            float expFogRaw = 1.0 - exp(-pow(dFog / (rdBlocks * 0.80), 1.38) * P.fogDens * (0.65 + 1.35 * hazeN) * (1.0 + 0.65 * rain));
            expFog = expFogRaw;
            valleyMist = P.fogHeight * exp(-max(worldY - 60.0, 0.0) * 0.050)
                       * (1.0 - exp(-max(distXZ - fogStartB * 0.80, 0.0) * 0.008)) * (0.08 + 0.14 * hazeN);
        } else {
            // Horror / heavy-fog packs (Insanity, Hysteria, Spook): crisp near trees, haunting distant mist
            float fogStartB = 18.0 + clamp(P.fogStart, 0.0, 0.35) * 42.0;
            float dFog = max(dist3 - fogStartB, 0.0);
            float rate = (0.0095 + (P.fogDens - 0.65) * 0.022) * (1.0 + 0.45 * rain);
            expFog = 1.0 - exp(-dFog * rate);
            valleyMist = P.fogHeight * exp(-max(worldY - 62.0, 0.0) * 0.045)
                       * (1.0 - exp(-max(distXZ - 20.0, 0.0) * 0.011)) * 0.22;
        }

        // Subtle physical Rayleigh/Mie in-scatter veil on 10-65m shaded trees (lifts crushed black leaves to Iris p15 without washing out!)
        float nearVeil = (1.0 - exp(-max(dist3 - 5.0, 0.0) * 0.026))
                       * (0.012 + 0.098 * sat(P.hazeStrength) * sat(P.fogDens * 2.1));
        if (P.fogDens > 0.65) {
            nearVeil = (1.0 - exp(-max(dist3 - 4.0, 0.0) * 0.032)) * (0.065 + (P.fogDens - 0.65) * 0.14);
        }
        float aerialF = sat(1.0 - (1.0 - expFog) * (1.0 - valleyMist) * (1.0 - nearVeil));
        float totalFog = max(aerialF, borderFog);
        if (totalFog > 0.001) {
            vec3 horCol = bsHorizonColor(P, viewDir, sunDir, day, rain);
            vec3 fogBase = mix(P.fogCol * 0.86, P.fogRain * 0.85, rain * 0.55);
            float cosS = max(dot(viewDir, sunDir), 0.0);
            float cs2 = cosS * cosS;
            float mie = cs2 * cs2 * cosS * P.hazeStrength * P.fogHazeWarmth * day * (1.0 - 0.68 * rain);
            vec3 warmTint = mix(P.sunCol, P.skyHor, 0.35) * vec3(1.06, 0.94, 0.80);
            float fogBias = (P.fogDens > 0.65) ? 0.58 : 0.28;
            vec3 aerialCol = mix(horCol, fogBase, fogBias) + warmTint * mie * 0.36;
            vec3 fogCol = mix(aerialCol, horCol, borderFog * borderFog);
            col = mix(col, fogCol, totalFog);
        }
    } else if (isNether) {
        // Deep crimson-obsidian vault blending into warm molten-amber horizon glow (matched to netherSky)
        float dFog = max(dist3 - 6.0, 0.0);
        float nfRaw = 1.0 - exp(-dFog * (0.0095 + P.fogDens * 0.010));
        float nf = max(nfRaw * (1.0 - 0.22 * emPunch), smoothstep(rdBlocks * 0.42, rdBlocks * 0.88, distXZ));
        vec3 deepFog = P.netherFog * vec3(0.85, 0.72, 0.70) + vec3(0.016, 0.005, 0.005);
        vec3 hotFog = deepFog * 1.32 + mix(P.netherAmb, vec3(0.32, 0.088, 0.024), 0.58) * 0.34;
        vec3 nFogCol = mix(deepFog, hotFog, exp(-abs(viewDir.y) * 2.8));
        col = mix(col, nFogCol, sat(nf));
    } else {
        float ef = max(1.0 - exp(-dist3 * (0.008 + P.fogDens * 0.012)), borderFog);
        col = mix(col, P.endFog, sat(ef));
    }

    return col;
}

// ---- Vanilla slot-0 approximation (used only during transition/split with slot 0) ----
vec3 shadeVanillaLinear(vec3 albedo, vec2 lc, float dist3, float distXZ) {
    float day = smoothstep(-0.12, 0.12, sunDirWorld.y);
    vec3 skyLm = mix(vec3(0.42, 0.52, 0.85), vec3(0.94, 0.98, 1.0), day) * pow(lc.y, 1.75);
    vec3 blkLm = vec3(1.0, 0.78, 0.52) * pow(lc.x, 1.55);
    vec3 lm = max(skyLm, blkLm) + vec3(0.035);
    vec3 c = albedo * lm * (1.0 - 0.25 * sat(worldState.y));
    float ff = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
    float rdBlocks = max(extra[16].x, 96.0);
    ff = max(ff, smoothstep(rdBlocks * 0.65, rdBlocks * 0.96, distXZ));
    return mix(c, srgbToLin(u_FogColor.rgb), sat(ff) * u_FogColor.a);
}

// ---- Shared transition mask (only evaluated when trans.x < 0.999) ----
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
        fragColor = vec4(extra[16].y > 0.5 ? srgbToLin(outSrgb) : outSrgb, diff.a);
        return;
    }

    vec3 wRel = v_WorldRel;
    float dist3 = length(wRel);
    float distXZ = length(wRel.xz);
    vec3 viewDir = dist3 > 1e-4 ? (wRel / dist3) : vec3(0.0, 0.0, -1.0);

    // Exact flat world normal from screen-space derivatives
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));
    float nl2 = dot(nc, nc);
    vec3 Ngeom = nl2 > 1e-12 ? nc * inversesqrt(nl2) : vec3(0.0, 1.0, 0.0);
    vec3 N = Ngeom;
    if (v_MatId == 3u || v_MatId == 4u || v_MatId == 5u) {
        N = safeNorm(mix(N, vec3(0.0, 1.0, 0.0), 0.65), vec3(0.0, 1.0, 0.0));
    }

    vec3 rawSrgb = diff.rgb * v_Color.rgb;
    vec3 albedo = srgbToLin(rawSrgb);
    float blockLight = sat(v_LightCoord.x);
    float skyLight = sat(v_LightCoord.y);

    vec3 L = safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45));
    bool isFol = (v_MatId >= 2u && v_MatId <= 6u);
    vec3 Nshadow = (v_MatId >= 3u && v_MatId <= 6u) ? N : Ngeom;
    // Skip shadow PCF on solid backfaces where faceVis == 0 (zero visual change, huge GPU savings)
    float shadowVis = (!isFol && dot(Ngeom, L) <= -0.08)
        ? 0.0
        : sampleShadowV3(v_ShadowClip, Nshadow, L, dist3, skyLight, v_MatId);

    // Single shadeTerrain call site (avoids 7x LLVM inline blowup / Metal PSO failure on macOS).
    float tm = 1.0;
    if (trans.x < 0.999) {
        vec2 uv = gl_FragCoord.xy * screenSize.zw;
        float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.x / max(screenSize.y, 1.0));
        tm = computeTransMask(uv, dist3, aspect, cameraPos.w);
    } else if (split.x >= 0.0) {
        tm = (gl_FragCoord.x * screenSize.z < split.x) ? 0.0 : 1.0;
    }

    vec3 hdr = vec3(0.0);
    float wSum = 0.0;
    for (int side = 0; side < 2; side++) {
        float sw = (side == 0) ? (1.0 - tm) : tm;
        if (sw <= 0.001) continue;
        float idx = (side == 0) ? ctrl.y : ctrl.x;
        vec3 sc = idx < 0.5
            ? shadeVanillaLinear(albedo, vec2(blockLight, skyLight), dist3, distXZ)
            : shadeTerrain((side == 0) ? loadPrev() : loadCur(), albedo, rawSrgb, diff.rgb, N, Ngeom, viewDir, wRel,
                           dist3, distXZ, blockLight, skyLight, shadowVis, v_MatId);
        hdr += sc * sw;
        wSum += sw;
    }
    if (wSum > 0.001 && wSum < 0.9999) hdr /= wSum;

    fragColor = vec4(cleanHDR(hdr), 1.0);
}
