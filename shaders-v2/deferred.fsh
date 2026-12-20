#version 410 core
// ============================================================================
// Bloodstream v2 - deferred.fsh
//   TRUE DEFERRED PBR LIGHTING ENGINE (GLSL 410 Core, Apple Silicon / M4)
//
//   Reads the MRT G-buffer (unlit albedo, world normal + 5-bit matId, exact
//   blocklight/skylight) + raw depth and emits LINEAR HDR radiance in
//   fragColor.rgb and rawDepth in fragColor.a.
//
//   COLOR SPACE CONTRACT (NO double-gamma):
//     * BloodUbo palette colors (frame[].rgb, extra[].rgb) are sRGB 0..1 and are
//       converted to linear ONCE here via srgbToLin() = pow(max(c,0), 2.2).
//     * colortex0.rgb albedo is sRGB 0..1 and is converted ONCE here.
//     * Output fragColor.rgb is LINEAR HDR (composite/final do tonemap + gamma).
//     * Scalar rows frame[14] / frame[15] are NOT colors and are never converted.
//
//   FEATURES
//     Sky      : Rayleigh + Mie gradient, sun disk + corona, moon disk, stars,
//                multi-band aurora, 4 cloud styles (blocky / wispy / cumulus /
//                layered), Nether ember haze, End nebula + vortex ring.
//     Terrain  : exact flat-triangle normal, distorted shadow map with IGN
//                Vogel-disk PCF (4/8/12/16 taps), leaf SSS, hemisphere sky
//                ambient, warm blocklight + hand light, emissives, GGX
//                speculars, rain puddles, exact-normal SSAO, cel quantization.
//     Entities : linear albedo lift.
//     Packs    : idle = single evaluation (zero idle cost); transition / split
//                = dual A/B evaluation blended with the shared transition mask.
// ============================================================================

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

// ---- Fixed sampler units (bound once at link time) -------------------------
uniform sampler2D uColortex0;       // unit 0: unlit sRGB albedo (rgb) / 1 (a)
uniform sampler2D uColortex1;       // unit 1: worldNormal*0.5+0.5 (rgb) / matId/31 (a)
uniform sampler2D uColortex2;       // unit 2: blocklight, skylight, vanillaAO, terrainFlag
uniform sampler2D uDepth0;          // unit 3: raw depth (full)
uniform sampler2DShadow uShadowTex; // unit 6: distorted shadow map (hardware PCF)
uniform sampler2D uNoise;           // unit 7: 256x256 repeatable noise
uniform sampler2D uTodAtlas;        // unit 8: reserved (bound for contract parity)

// ---- Exact shared BloodUbo (std140, binding index 0 via glUniformBlockBinding) ----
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
// Total size = 1792 bytes (448 f32s)

const float PI = 3.14159265358979;
const float TAU = 6.28318530717959;
const float HDR_MAX = 14.0;
const float SKY_DEPTH = 0.9999;

// ============================================================================
// Shared helpers
// ============================================================================
float sat(float x) { return clamp(x, 0.0, 1.0); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// Single sRGB -> linear conversion for every palette color and albedo texel.
// Fast gamma-2.2 approximation (~1% max error, zero pow calls per pixel).
vec3 srgbToLin(vec3 c) { c = max(c, vec3(0.0)); return c * c * (0.72 + 0.28 * c); }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

float linearDepth(float d, float n, float f) {
    return (n * f) / max(f - d * (f - n), 1e-4);
}

float ign(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

// Exact shadow distortion shared by shadow.vsh, deferred.fsh, water.fsh, composite.fsh
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}

// ============================================================================
// Pack state (all colors LINEAR after load)
// ============================================================================
struct Pack {
    float idx;
    vec3 sunCol; float sunI;
    vec3 moonCol; float moonI;
    vec3 ambSky; float ambBoost;
    vec3 ambGround; float shadowStr;
    vec3 skyZen; float starI;
    vec3 skyHor; float fogDens;
    vec3 fogCol; float fogStart;
    vec3 cloudLit; float cloudCov;
    vec3 cloudShad; float cloudH;
    vec3 wShallow; float wClarity;
    vec3 wDeep; float wReflect;
    vec3 torchCol; float emissive;
    vec3 shadowTint; float aoStr;
    vec3 aurora; float auroraI;
    vec4 fb;    // frame[14] (exposure, bloomThresh, bloomIntensity, godrayIntensity) - scalars
    vec4 grad;  // frame[15] (contrast, saturation, vibrance, vignette) - scalars
    vec4 cs;    // style[0]  (cloudStyle, cloudSpeed, cloudDensity, cloudSoftness)
    vec4 ws;    // style[1]  (waterWaveSpeed, waterWaveAmp, waterCaustics, waterFresnel)
    vec4 ss;    // style[2]  (sunSize, sunHalo, fogHeight, rainPuddles)
    vec4 ms;    // style[3]  (celBands, tiltShift, blocklightBounce, tonemapMode)
    // shared extras
    vec3 netherFog;
    vec3 endSky;
    vec3 endFog;
    vec3 auroraB;
    vec3 endGlow;
    float sssStr;
};

// Shared light state (pack independent)
vec3 gSunDir;
vec3 gLightDir;
float gDay;
float gTime;

vec3 packColor(vec3 srgb, vec3 fallback) {
    float mx = max(max(srgb.r, srgb.g), srgb.b);
    return mx > 0.015 ? srgbToLin(srgb) : fallback;
}

void loadExtras(inout Pack p) {
    p.netherFog = packColor(extra[0].rgb, p.fogCol * 0.72 + p.torchCol * 0.28);
    p.endSky = packColor(extra[1].rgb, p.skyZen * 0.70 + p.aurora * 0.18 + vec3(0.015, 0.012, 0.045));
    p.endFog = packColor(extra[2].rgb, p.fogCol * 0.80 + p.skyHor * 0.25);
    p.auroraB = packColor(extra[3].rgb, mix(p.aurora, vec3(0.42, 0.30, 1.0) * (luma(p.aurora) * 1.6 + 0.12), 0.60));
    p.endGlow = vec3(extra[1].a, extra[2].a, extra[3].a);
    if (max(max(p.endGlow.r, p.endGlow.g), p.endGlow.b) < 0.01) p.endGlow = vec3(0.62, 0.45, 1.0) * 0.55;
    p.sssStr = clamp(extra[4].z, 0.0, 2.0);
}

Pack gP;

Pack loadCur() {
    Pack p;
    p.idx = ctrl.x;
    p.sunCol = srgbToLin(frame[0].rgb);      p.sunI = frame[0].a;
    p.moonCol = srgbToLin(frame[1].rgb);     p.moonI = frame[1].a;
    p.ambSky = srgbToLin(frame[2].rgb);      p.ambBoost = frame[2].a;
    p.ambGround = srgbToLin(frame[3].rgb);   p.shadowStr = frame[3].a;
    p.skyZen = srgbToLin(frame[4].rgb);      p.starI = frame[4].a;
    p.skyHor = srgbToLin(frame[5].rgb);      p.fogDens = frame[5].a;
    p.fogCol = srgbToLin(frame[6].rgb);      p.fogStart = frame[6].a;
    p.cloudLit = srgbToLin(frame[7].rgb);    p.cloudCov = frame[7].a;
    p.cloudShad = srgbToLin(frame[8].rgb);   p.cloudH = frame[8].a;
    p.wShallow = srgbToLin(frame[9].rgb);    p.wClarity = frame[9].a;
    p.wDeep = srgbToLin(frame[10].rgb);      p.wReflect = frame[10].a;
    p.torchCol = srgbToLin(frame[11].rgb);   p.emissive = frame[11].a;
    p.shadowTint = srgbToLin(frame[12].rgb); p.aoStr = frame[12].a;
    p.aurora = srgbToLin(frame[13].rgb);     p.auroraI = frame[13].a;
    p.fb = frame[14];
    p.grad = frame[15];
    p.cs = style[0];
    p.ws = style[1];
    p.ss = style[2];
    p.ms = style[3];
    loadExtras(p);
    return p;
}

Pack loadPrev() {
    Pack p;
    p.idx = ctrl.y;
    p.sunCol = srgbToLin(prevFrame[0].rgb);      p.sunI = prevFrame[0].a;
    p.moonCol = srgbToLin(prevFrame[1].rgb);     p.moonI = prevFrame[1].a;
    p.ambSky = srgbToLin(prevFrame[2].rgb);      p.ambBoost = prevFrame[2].a;
    p.ambGround = srgbToLin(prevFrame[3].rgb);   p.shadowStr = prevFrame[3].a;
    p.skyZen = srgbToLin(prevFrame[4].rgb);      p.starI = prevFrame[4].a;
    p.skyHor = srgbToLin(prevFrame[5].rgb);      p.fogDens = prevFrame[5].a;
    p.fogCol = srgbToLin(prevFrame[6].rgb);      p.fogStart = prevFrame[6].a;
    p.cloudLit = srgbToLin(prevFrame[7].rgb);    p.cloudCov = prevFrame[7].a;
    p.cloudShad = srgbToLin(prevFrame[8].rgb);   p.cloudH = prevFrame[8].a;
    p.wShallow = srgbToLin(prevFrame[9].rgb);    p.wClarity = prevFrame[9].a;
    p.wDeep = srgbToLin(prevFrame[10].rgb);      p.wReflect = prevFrame[10].a;
    p.torchCol = srgbToLin(prevFrame[11].rgb);   p.emissive = prevFrame[11].a;
    p.shadowTint = srgbToLin(prevFrame[12].rgb); p.aoStr = prevFrame[12].a;
    p.aurora = srgbToLin(prevFrame[13].rgb);     p.auroraI = prevFrame[13].a;
    p.fb = prevFrame[14];
    p.grad = prevFrame[15];
    p.cs = prevStyle[0];
    p.ws = prevStyle[1];
    p.ss = prevStyle[2];
    p.ms = prevStyle[3];
    loadExtras(p);
    return p;
}

void setupLight() {
    gTime = cameraPos.w;
    gSunDir = safeNorm(sunDirWorld.xyz, vec3(0.0, 0.8, 0.6));
    gDay = smoothstep(-0.06, 0.08, gSunDir.y);
    gLightDir = gSunDir.y >= 0.0 ? gSunDir : -gSunDir;
}

// ============================================================================
// SKY - stars, aurora, clouds, sun/moon, dimensions
// ============================================================================
vec3 starLayer(vec3 rd, float time, float density, float prob, float size) {
    vec3 ar = abs(rd);
    vec2 sp;
    float face;
    if (ar.x >= ar.y && ar.x >= ar.z) {
        sp = rd.yz / max(ar.x, 1e-4); face = 0.0;
    } else if (ar.z >= ar.y) {
        sp = rd.xy / max(ar.z, 1e-4); face = 1.0;
    } else {
        sp = rd.xz / max(ar.y, 1e-4); face = 2.0;
    }
    vec2 sp2 = sp * density + vec2(face * 37.7, face * 11.3);
    vec2 cell = floor(sp2);
    vec2 f = sp2 - cell - 0.5;
    ivec2 ci = ivec2(mod(cell, 256.0));
    vec4 r1 = texelFetch(uNoise, ci, 0);
    float exists = step(1.0 - prob, r1.g);
    vec2 off = (vec2(r1.r, r1.a) - 0.5) * 0.70;
    float d = length(f - off);
    float s = smoothstep(size, 0.0, d);
    s *= s;
    float tw = 0.58 + 0.42 * sin(time * (1.2 + r1.r * 3.4) + r1.b * 43.0);
    vec3 tint = mix(vec3(0.72, 0.84, 1.0), vec3(1.0, 0.88, 0.72), step(0.72, r1.b));
    return tint * (exists * s * tw * (0.35 + 0.75 * r1.g));
}

vec3 auroraCurtain(vec3 rd, float time) {
    float up = max(rd.y, 0.01);
    vec2 ap = rd.xz / (up + 0.14) * 0.60;
    float drift = time * 0.032;
    float n1 = textureLod(uNoise, ap * vec2(0.20, 0.12) + vec2(drift, 0.0), 0.0).g;
    float n2 = textureLod(uNoise, ap * vec2(0.41, 0.26) + vec2(-drift * 0.6, 0.37), 0.0).g;
    float wob = sin(ap.y * 1.7 + time * 0.16 + n1 * 4.2);
    float w = ap.x * 2.5 + n1 * 5.8 + wob * 0.55;
    // Multi-band curtains: three phase-shifted, folded sin bands (sharp bright folds).
    float b1 = sat(sin(w + time * 0.11));
    b1 = b1 * b1; b1 *= b1; b1 *= b1;
    float b2 = sat(sin(w * 1.70 + 2.1 + n2 * 2.8 - time * 0.07));
    b2 *= b2; b2 *= b2; b2 *= b2;
    float b3 = sat(sin(w * 0.62 - 1.3 + n1 * 3.4 + time * 0.05));
    b3 *= b3; b3 *= b3;
    float curtain = b1 + b2 * 0.72 + b3 * 0.40;
    // Luminous lower hem fading into a soft crown.
    float vert = smoothstep(0.035, 0.16, rd.y) * exp(-max(rd.y - 0.24, 0.0) * 4.8);
    float streak = textureLod(uNoise, vec2(ap.x * 0.33 + n2 * 0.28, up * 0.24 + time * 0.018), 0.0).g;
    float streak2 = textureLod(uNoise, vec2(ap.x * 0.82 + n1 * 0.22, up * 0.61 - time * 0.013), 0.0).r;
    float rays = 0.38 + 0.92 * streak + 0.34 * streak2;
    vec3 aA = gP.aurora;
    vec3 aB = gP.auroraB;
    float mixer = sat(sin(w * 0.63 + n2 * 3.1) * 0.5 + 0.5 + (rd.y - 0.18) * 1.25);
    vec3 c = mix(aA, aB, mixer);
    float shimmer = 0.82 + 0.18 * sin(time * 1.9 + w * 2.3 + n1 * 9.0);
    return c * min(curtain, 1.75) * vert * rays * shimmer * 2.2;
}

vec4 cloudsOverworld(vec3 rd, float time, bool cheap) {
    int style = int(clamp(floor(gP.cs.x + 0.5), 0.0, 4.0));
    if (style <= 0) return vec4(0.0);
    if (rd.y < 0.012) return vec4(0.0);

    const float W = 1536.0;
    float camY = cameraPos.y;
    float alt = max(gP.cloudH - camY, 4.0);
    float t = min(alt / max(rd.y, 0.02), 6500.0);
    vec2 camXZ = mod(cameraPos.xz, W);
    vec2 wx = camXZ + rd.xz * t;

    // Smooth horizon fade (zero aliasing stripe) + distance fade into horizon haze.
    float horizonFade = smoothstep(0.012, 0.075, rd.y);
    float distFade = exp(-t * 0.00068);
    float fade = horizonFade * distFade;
    if (fade < 0.002) return vec4(0.0);

    float cov = sat(gP.cloudCov);
    float density = sat(gP.cs.z);
    float softness = sat(gP.cs.w);
    float speed = gP.cs.y;

    float fdot = sat(dot(rd, gLightDir));
    float fdot2 = fdot * fdot;
    float fdot4 = fdot2 * fdot2;
    float fdot8 = fdot4 * fdot4;
    float dayUp = smoothstep(-0.10, 0.06, gSunDir.y);

    vec2 sunH = normalize(gLightDir.xz + vec2(1e-4, 2e-4));
    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    float sunAz = dot(rdH, sunH) * 0.5 + 0.5;
    float sunAz2 = sunAz * sunAz;
    float sunSide = sat(sunAz2 * sunAz2 + 0.12 * sunAz2);

    vec3 sunRad = gP.sunCol * gP.sunI;
    vec3 litBase = gP.cloudLit;
    vec3 shdBase = gP.cloudShad;
    // Bright cream-white sunlit cloud tops (pop against the pastel sky), cool slate-blue bellies.
    vec3 litC = mix(litBase * 1.50, litBase * vec3(1.70, 1.73, 1.78) + sunRad * vec3(0.014, 0.013, 0.011), 0.35 + 0.25 * sunSide * dayUp);
    vec3 shdC = mix(shdBase * 0.50, shdBase * vec3(0.52, 0.72, 1.20), 0.74);
    vec3 warmUnder = sunRad * vec3(1.10, 0.82, 0.52) * (0.12 + 0.38 * sunSide) * dayUp;
    vec3 silver = sunRad * 0.58 + litC * 0.30 + vec3(0.95, 0.93, 0.90) * 0.05;

    vec3 outCol = vec3(0.0);
    float outA = 0.0;

    if (style == 1) {
        // ---- 1: blocky extruded voxel clouds ----
        // 4-slice march bottom -> top through a finite extruded cloud deck.
        // Lower hits read as cool shaded vertical sides / bellies, upper hits as
        // bright sunlit tops; sun-side voxel edges catch a warm golden rim.
        const float CELL = 18.0;
        vec2 drift = vec2(time * speed * 0.42, time * speed * 0.16);
        vec2 sunStep = normalize(gLightDir.xz + vec2(1.3e-3, 2.1e-3));
        vec2 sunCell = vec2(floor(sunStep.x + 0.5), floor(sunStep.y + 0.5));
        float thr = 0.90 - cov * 0.56;
        float kf = 7.0 / 256.0;
        float sf = 0.010 + softness * 0.018;
        float slab = 2.5 + density * 5.5;
        // Top -> bottom first-hit voxel march: sunlit flat tops read bright white,
        // exposed lower steps and anti-sun sides read as cool slate-blue extrusion.
        vec3 colFinal = vec3(0.0);
        float aOut = 0.0;
        for (int kk = 0; kk < (cheap ? 2 : 4); kk++) {
            int k = cheap ? (3 - kk * 2) : (3 - kk);
            float hf = float(k) * 0.3333333;
            float hk = (float(k) + 0.5) * slab * 0.25;
            float tk = clamp((gP.cloudH + hk - camY) / max(rd.y, 0.02), 0.0, 9000.0);
            vec2 cw = (camXZ + rd.xz * tk + drift) / CELL;
            vec2 ci = floor(cw);
            vec2 fr = cw - ci;
            vec2 off = vec2(0.37 + float(k) * 0.31, 0.57 + float(k) * 0.17);
            float f = textureLod(uNoise, (ci + off) * kf, 0.0).r;
            float pres = smoothstep(thr - sf, thr + sf, f);
            if (pres > 0.01) {
                float fS = textureLod(uNoise, (ci + sunCell + off) * kf, 0.0).r;
                float fA = textureLod(uNoise, (ci - sunCell + off) * kf, 0.0).r;
                float openSun = 1.0 - smoothstep(thr - sf, thr + sf, fS);
                float openAnti = 1.0 - smoothstep(thr - sf, thr + sf, fA);
                float eSun = sat(dot(fr - 0.5, sunStep) + 0.5);
                float edge = min(min(fr.x, 1.0 - fr.x), min(fr.y, 1.0 - fr.y));
                float rim = (1.0 - smoothstep(0.0, 0.16, edge)) * pres;
                float sunFace = openSun * smoothstep(0.48, 0.95, eSun);
                float antiFace = openAnti * smoothstep(0.48, 0.95, 1.0 - eSun);
                float lit = sat(0.06 + hf * 0.66 + sunFace * 0.34 + (1.0 - openAnti) * 0.06 - antiFace * 0.16);
                vec3 c = mix(shdC * 0.74, litC * 1.08 + sunRad * 0.015 * sunSide, lit);
                c *= 0.84 + 0.16 * hf;
                c += sunRad * vec3(1.10, 0.86, 0.62) * rim * (0.14 + 0.34 * sunFace) * (0.45 + 0.55 * sunSide) * dayUp;
                c = mix(c, shdC * 0.72, rim * antiFace * 0.55);
                c += warmUnder * (1.0 - lit) * 0.18;
                c += silver * fdot8 * 0.22;
                colFinal = c;
                aOut = pres * mix(0.84, 0.98, hf) * mix(0.86, 1.00, density);
                break;
            }
        }
        outCol = colFinal;
        outA = aOut;
    } else if (style == 2) {
        // ---- 2: wispy layered cirrus / stratus (BSL / Unbound feel) ----
        vec2 p = wx * (23.0 / W);
        vec2 flow = vec2(time * speed * 0.009, time * speed * 0.0026);
        const mat2 ROT = mat2(0.88, 0.47, -0.47, 0.88);
        vec2 q = ROT * p + flow;
        float n1 = textureLod(uNoise, vec2(q.x * 0.62, q.y * 3.2) + 0.11, 0.0).g;
        float n2 = textureLod(uNoise, vec2(q.x * 1.75 + 0.37, q.y * 7.4), 0.0).r;
        float n3 = textureLod(uNoise, vec2(q.x * 3.40 + 0.19, q.y * 12.5), 0.0).g;
        float base = n1 * 0.58 + n2 * 0.30 + n3 * 0.12;
        float thr = 0.94 - cov * 0.80;
        float d = smoothstep(thr, thr + 0.045 + softness * 0.30, base);
        // High thin stratus veil drifting beneath the cirrus streaks.
        float s1 = textureLod(uNoise, p * 0.55 + flow * 0.45 + vec2(0.31, 0.73), 0.0).r;
        float s2 = textureLod(uNoise, p * 1.35 + flow * 0.30 + vec2(0.61, 0.17), 0.0).g;
        float veil = smoothstep(0.98 - cov * 0.72, 0.98 - cov * 0.72 + 0.22, s1 * 0.75 + s2 * 0.25) * 0.50;
        d = sat(d + veil * (1.0 - d));
        float fil = sat(n2 * 1.28 - 0.20);
        fil *= fil;
        float lit = sat(0.24 + base * 0.95 + fdot2 * 0.28 + sunSide * 0.20);
        vec3 c = mix(shdC * 0.82, litC * 1.18, lit);
        c += warmUnder * (1.0 - lit) * d * 0.50;
        c += silver * fdot4 * d * 0.60;
        c += litC * 0.10 * fil * sunSide;
        outCol = c;
        outA = sat(d * 0.94) * (0.46 + 0.52 * fil) * mix(0.52, 0.92, density);
    } else if (style == 3) {
        // ---- 3: billowing volumetric cumulus (Photon / Solas feel) ----
        // Domain-warped puffs, 2-tap sun light march, Beer-Lambert + multi-scatter
        // octave for glowing bellies and a silver lining toward the sun.
        vec2 p = wx * (15.0 / W) + vec2(time * speed * 0.0048, time * speed * 0.0019);
        float thr = 0.95 - cov * 0.82;
        float soft = 0.055 + softness * 0.26;
        vec2 warp = vec2(textureLod(uNoise, p * 1.7 + vec2(0.21, 0.67), 0.0).r,
                         textureLod(uNoise, p * 1.7 + vec2(0.83, 0.19), 0.0).g) - 0.5;
        vec2 pw = p + warp * 0.085;
        float base = textureLod(uNoise, pw, 0.0).g;
        float det1 = textureLod(uNoise, pw * 3.7 + vec2(0.61, 0.23), 0.0).g;
        float det2 = textureLod(uNoise, pw * 8.3 + vec2(0.17, 0.71), 0.0).r;
        float field = base * 0.72 + det1 * 0.20 + det2 * 0.08;
        float d = smoothstep(thr - soft * 0.55, thr + soft, field);
        float thick = sat((field - thr) / max(1.0 - thr, 0.05));
        thick = sat(thick * (0.70 + 0.45 * det1));
        float l1 = textureLod(uNoise, pw + sunH * 0.070, 0.0).g;
        float l2 = textureLod(uNoise, pw + sunH * 0.155, 0.0).g;
        float occ = sat((l1 - thr + soft * 0.4) * 1.9) * 0.62 + sat((l2 - thr + soft * 0.4) * 1.5) * 0.38;
        float beer = exp(-occ * 2.4) + 0.42 * exp(-occ * 0.85);
        float lit = sat(0.16 + beer * 0.62 + (1.0 - thick) * 0.30);
        vec3 c = mix(shdC * 0.82, litC * 1.16, lit);
        c += warmUnder * thick * (1.0 - lit) * 0.72;
        float forward = fdot2 * fdot2 * fdot * sat(gSunDir.y + 0.30);
        float edge = d * (1.0 - d) * 4.0;
        c += (sunRad * 0.62 + litC * 0.22) * forward * (edge * 0.9 + (1.0 - thick) * 0.55) * 2.2;
        c += silver * fdot4 * edge * 0.55;
        outCol = c;
        outA = sat(d * (0.72 + 0.42 * thick)) * mix(0.72, 0.98, density);
    } else {
        // ---- 4: layered dramatic multi-deck clouds (Bliss / Hysteria feel) ----
        vec3 acc = vec3(0.0);
        float transA = 1.0;
        float thrBase = 0.93 - cov * 0.78;
        float soft = 0.06 + softness * 0.22;
        for (int li = 0; li < 3; li++) {
            float fl = float(li);
            vec2 p = wx * ((11.0 + fl * 9.0) / W) + vec2(0.31 * fl + 0.11, 0.57 * fl + 0.27);
            p += vec2(time * speed * (0.0052 - fl * 0.0011), time * speed * (0.0018 - fl * 0.0004));
            float n = textureLod(uNoise, p, 0.0).g;
            float nD = textureLod(uNoise, p * 3.1 + vec2(0.27, 0.51), 0.0).g;
            float nD2 = textureLod(uNoise, p * 7.3 + vec2(0.43, 0.11), 0.0).r;
            n = n * 0.76 + nD * 0.18 + nD2 * 0.06;
            float thr = thrBase - fl * 0.055;
            float d = smoothstep(thr - soft * 0.5, thr + soft, n);
            float lit = sat((n - thr) * 2.2 + 0.42 - fl * 0.07 + sunSide * 0.14);
            float rimE = d * (1.0 - d) * 4.0;
            vec3 c = mix(shdC * (0.86 - fl * 0.09), litC * (1.10 - fl * 0.05), lit);
            c += warmUnder * (1.0 - lit) * d * (0.30 + fl * 0.16);
            c += sunRad * vec3(1.08, 0.80, 0.48) * rimE * 0.42 * (0.35 + 0.65 * sunSide);
            c += silver * fdot4 * rimE * 0.30;
            float a = sat(d * 0.94) * mix(0.66, 0.95, density) * (1.0 - fl * 0.035);
            acc += c * a * transA;
            transA *= 1.0 - a;
        }
        outCol = acc / max(1.0 - transA, 0.08);
        outA = 1.0 - transA;
    }
    return vec4(outCol, sat(outA) * fade);
}

vec3 overworldSky(vec3 rd, float time, bool refl) {
    float up = rd.y;
    float upC = max(up, 0.0);
    float invH = 1.0 - upC;
    float grad = invH * invH * invH * (0.62 + 0.38 * invH);

    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    vec2 sunH = normalize(gSunDir.xz + vec2(1e-4, 2e-4));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az;
    float az4 = az2 * az2;
    float az8 = az4 * az4;
    float sunUp = smoothstep(-0.16, 0.03, gSunDir.y);
    float night = smoothstep(0.08, -0.12, gSunDir.y);

    // ---- Rayleigh gradient: luminous cobalt zenith -> cool pastel horizon, warm near sun ----
    vec3 zen = gP.skyZen * vec3(0.92, 1.06, 1.30) * 0.92;
    // Cool pale-lavender horizon built from ambient sky + fog (keeps anti-solar sky pastel blue).
    vec3 coolHor = mix(gP.skyHor, gP.ambSky * 1.05 + gP.fogCol * 0.40, 0.72);
    vec3 hor = coolHor * vec3(1.04, 1.04, 1.02) * 0.88;
    // Warm golden sun-side horizon band vs cool cerulean anti-solar side.
    float warmW = sat(az4 * (0.55 + 0.45 * exp(-upC * 2.4)) + 0.10 * az2);
    vec3 warmBand = gP.sunCol * vec3(1.10, 0.86, 0.58) * (0.50 + 0.35 * sat(gP.sunI));
    hor = mix(hor, hor * 0.55 + warmBand * 1.00, warmW * sunUp);
    vec3 sky = mix(zen, hor, sat(grad * 1.04));

    // Belt-of-venus soft rose glow opposite the sun at twilight.
    float antiAz = sat(1.0 - az);
    float antiW = antiAz * antiAz * antiAz;
    sky += gP.skyHor * vec3(1.0, 0.58, 0.70) * (antiW * exp(-abs(up) * 7.5) * 0.30 * sunUp * (1.0 - 0.35 * sunUp));

    // Dense horizon haze (blends into fog colour so distant fog meets the sky cleanly).
    float haze = exp(-abs(up) * 10.0);
    sky = mix(sky, mix(gP.fogCol * 0.86 + gP.ambSky * 0.22, gP.skyHor * 0.96, 0.26), haze * 0.36);
    if (up < 0.0) sky = mix(sky, gP.fogCol * 0.46 + gP.ambGround * 0.22, sat(-up * 6.5));

    vec3 sunRad = gP.sunCol * gP.sunI;
    vec3 moonRad = gP.moonCol * gP.moonI;
    vec3 coreSun = vec3(1.0, 0.94, 0.80) * (max(max(sunRad.r, sunRad.g), sunRad.b) * 1.30 + 0.30);

    // ---- Glowing warm sun horizon band + gentle Mie forward scattering + crisp sun disk ----
    sky += sunRad * vec3(1.08, 0.82, 0.55) * (az8 * 1.00 + az4 * 0.22) * exp(-abs(up) * 5.5) * smoothstep(-0.22, 0.02, gSunDir.y) * 0.30;
    if (sunUp > 0.001 && !refl) {
        float cosS = dot(rd, gSunDir);
        if (cosS > 0.0) {
            float sz = max(gP.ss.x, 0.25);
            float rDisk = 0.026 * sz;
            float r2 = rDisk * rDisk;
            float ang2 = (1.0 - cosS) * 2.0;
            float ang = sqrt(max(ang2, 0.0));
            float disk = 1.0 - smoothstep(r2 * 0.76, r2 * 1.34, ang2);
            float limb = mix(0.58, 1.0, sat(ang / max(rDisk, 1e-4)));
            float haloAmt = sat(gP.ss.y);
            float cs = sat(cosS);
            float cs2 = cs * cs;
            float cs4 = cs2 * cs2;
            float cs8 = cs4 * cs4;
            float cs16 = cs8 * cs8;
            float cs32 = cs16 * cs16;
            float cs64 = cs32 * cs32;
            // Compact sun halo: crisp bright core + soft warm glow, no hemisphere whiteout.
            float halo = cs16 * 0.04 + cs32 * 0.07 + cs64 * 0.12 + cs64 * cs32 * 0.18;
            float mie = exp(-ang * 30.0) * 0.22 + exp(-ang * 11.0) * 0.05;
            vec3 add = sunRad * (disk * limb * 4.2 + halo * 0.16)
                     + coreSun * (disk * limb * 5.5 + halo * (0.50 + 0.50 * haloAmt) + mie * (0.30 + 0.70 * haloAmt));
            sky += add * sunUp;
        }
    }

    // ---- Crisp moon disk + cool luminous corona (night only) ----
    float moonUp = smoothstep(-0.10, 0.05, -gSunDir.y);
    if (moonUp > 0.001 && !refl) {
        float cosM = dot(rd, -gSunDir);
        if (cosM > 0.2) {
            float sz = max(gP.ss.x, 0.25);
            float rM = 0.036 * (0.85 + 0.15 * sz);
            float ang2M = (1.0 - cosM) * 2.0;
            float angM = sqrt(max(ang2M, 0.0));
            float r2M = rM * rM;
            float mDisk = 1.0 - smoothstep(r2M * 0.74, r2M * 1.30, ang2M);
            float mott = 0.80 + 0.20 * textureLod(uNoise, rd.xz * 31.0 + rd.y * 17.0, 0.0).g;
            float mCorona = exp(-angM * 15.0) * 0.42 + exp(-angM * 4.5) * 0.10;
            float cm = sat(cosM);
            float cm2 = cm * cm, cm4 = cm2 * cm2, cm8 = cm4 * cm4, cm16 = cm8 * cm8;
            float mHalo = cm4 * 0.05 + cm8 * 0.10 + cm16 * 0.28;
            vec3 moonCol = mix(moonRad, vec3(0.86, 0.92, 1.0) * (max(max(moonRad.r, moonRad.g), moonRad.b) + 0.24), 0.50);
            sky += moonCol * (mDisk * 3.4 * mott + mCorona * 0.65 + mHalo * 0.70) * moonUp;
            sky += moonRad * (mDisk * 1.5 + mHalo * 0.45) * moonUp;
            sky += gP.ambSky * mHalo * 0.20 * moonUp;
        }
    }

    // ---- Twinkling starfield + shimmering multi-band aurora (night only) ----
    float starVis = sat(gP.starI) * night;
    if (up > 0.02 && !refl) {
        float hfade = smoothstep(0.025, 0.22, up);
        if (starVis > 0.004) {
            sky += starLayer(rd, time, 33.0, 0.075, 0.085) * starVis * hfade * 2.3;
            sky += starLayer(rd + 0.37, time * 1.35, 68.0, 0.050, 0.11) * starVis * hfade * 1.5;
        }
        if (gP.auroraI > 0.004) {
            float aFade = smoothstep(0.03, 0.18, up) * hfade;
            sky += auroraCurtain(rd, time) * gP.auroraI * night * aFade * 1.35;
        }
    }

    // ---- Clouds ----
    // Slight lavender-cool white balance keeps the morning sky pastel (gently magenta-blue).
    sky *= vec3(0.845, 0.816, 0.868);
    vec4 cl = cloudsOverworld(rd, time, refl);
    return mix(sky, cl.rgb, sat(cl.a));
}

vec3 netherSky(vec3 rd, float time) {
    vec3 fog = gP.netherFog;
    vec3 hot = gP.torchCol * (0.55 + 0.45 * sat(gP.sunI)) + vec3(0.55, 0.16, 0.05);
    float band = exp(-abs(rd.y) * 2.4);
    vec3 col = mix(fog * 0.34, fog * 1.15 + hot * 0.16, band) + gP.ambSky * 0.16;
    // Swirling crimson-ember haze.
    vec2 p = rd.xz / (abs(rd.y) + 0.42) * 0.95 + vec2(time * 0.010, time * 0.007);
    float n1 = textureLod(uNoise, p * 0.55, 0.0).g;
    float n2 = textureLod(uNoise, p * 1.55 + vec2(0.31, 0.27) + vec2(time * 0.004, 0.0), 0.0).g;
    float ember = sat(n1 * 1.35 - 0.30);
    ember = ember * ember * (0.60 + 0.40 * sin(time * 0.8 + n2 * 9.0));
    col += hot * ember * (0.30 + 0.55 * exp(-abs(rd.y - 0.06) * 2.4)) * 0.95;
    // Distant lava glow hugging the horizon.
    col += gP.sunCol * vec3(1.0, 0.42, 0.16) * exp(-abs(rd.y + 0.02) * 5.0) * 0.22;
    return col;
}

vec3 endSky(vec3 rd, float time) {
    vec3 sky0 = gP.endSky;
    vec3 fog = gP.endFog;
    vec3 glowR = gP.endGlow;
    vec3 glow = sky0 * 0.70 + gP.aurora * 0.35 + fog * 0.30 + glowR * 0.45;
    float gl = luma(glow) + 0.04;
    vec3 nebA = mix(glow, vec3(0.42, 0.26, 1.0) * gl * 1.45, 0.55);
    vec3 nebB = mix(fog * 1.3 + sky0 * 0.8, vec3(0.95, 0.40, 0.86) * gl * 1.20, 0.52);
    float y = rd.y;
    vec3 col = sky0 * (0.72 + 0.50 * sat(y * 0.5 + 0.5));
    // Cosmic indigo / violet nebula sheets.
    vec2 p = rd.xz / (abs(y) + 0.62) * 2.2;
    float w1 = textureLod(uNoise, p * 0.31 + vec2(time * 0.004, 0.21), 0.0).g;
    float w2 = textureLod(uNoise, p * 0.67 + vec2(0.53, -time * 0.003) + w1 * 0.24, 0.0).g;
    float w3 = textureLod(uNoise, p * 1.37 + vec2(-time * 0.002, 0.11) + w2 * 0.18, 0.0).r;
    float na = sat(w1 * 0.70 + w2 * 0.52 + w3 * 0.16 - 0.22);
    na = na * na * 1.9;
    float nb = sat(w2 * 1.30 + w3 * 0.30 - 0.38);
    nb = nb * nb * 1.5;
    col += nebA * na * 0.85 + nebB * nb * 0.58 + nebA * (w1 * w2) * 0.45;
    // Glowing distant stars.
    col += starLayer(rd, time, 41.0, 0.085, 0.075) * 1.7 * (0.45 + 0.55 * smoothstep(0.05, 0.35, y));
    col += starLayer(rd * 1.07 + 0.21, time * 1.4, 79.0, 0.050, 0.10) * 1.0;
    // Luminous vortex ring around the up axis (vec3(extra[1].a, extra[2].a, extra[3].a)).
    float ringAng = acos(clamp(rd.y, -1.0, 1.0));
    float ringR = 0.86 + 0.05 * sin(time * 0.21);
    float ringW = 0.035 + 0.012 * w2;
    float rd1 = (ringAng - ringR) / max(ringW, 1e-3);
    float ring = exp(-rd1 * rd1);
    float rd2 = (ringAng - ringR + 0.085) / max(ringW * 0.6, 1e-3);
    float ring2 = exp(-rd2 * rd2) * 0.42;
    float swirl = 0.70 + 0.30 * sin(atan(rd.z, rd.x) * 5.0 + time * 0.35 + w1 * 6.0);
    vec3 ringCol = glowR * (0.65 + 0.60 * gl) + nebA * 0.35 + vec3(0.75, 0.55, 1.0) * 0.18;
    col += ringCol * (ring + ring2) * swirl * 1.45;
    if (y < 0.0) col = mix(col, fog * 0.72 + sky0 * 0.35, sat(-y * 3.2));
    return col;
}

vec3 evalSky(vec3 rd, float time, bool refl) {
    rd = safeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (worldState.w < -0.5) return netherSky(rd, time);
    if (worldState.w > 0.5) return endSky(rd, time);
    return overworldSky(rd, time, refl);
}

// ============================================================================
// TERRAIN - shadow map, SSAO, GGX, PBR shading
// ============================================================================
float shadowPCF(vec3 worldRel, vec3 N, float skyLight) {
    float lightFade = smoothstep(0.35, 0.90, skyLight);
    vec3 wb = worldRel + N * shadowParams2.y;
    vec3 sc = (shadowMatrix * vec4(wb, 1.0)).xyz;
    float factor = mix(1.0, length(sc.xy), shadowParams2.x);
    sc.xy = bsDistortShadow(sc.xy, shadowParams2.x);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    if (sc.x <= 0.001 || sc.x >= 0.999 || sc.y <= 0.001 || sc.y >= 0.999 || sc.z <= 0.0 || sc.z >= 1.0) return lightFade;
    float biasZ = 0.00045 * factor * factor + 0.00025;
    float refZ = sc.z - biasZ;
    // Smoothly blend into the skylight curve near the shadow-distance edge (zero hard cutoff line).
    float distFade = 1.0 - smoothstep(shadowParams.y * 0.85, max(shadowParams.y * 1.02, 1.0), length(worldRel));
    int taps = int(clamp(floor(shadowParams.z + 0.5), 1.0, 16.0));
    float res = max(shadowParams.x, 1.0);
    if (taps <= 1) {
        // 1-tap hardware bilinear PCF (GL_LINEAR + GL_COMPARE_REF_TO_TEXTURE = 2x2 PCF in one instruction).
        float vis1 = texture(uShadowTex, vec3(sc.xy, refZ));
        return clamp(mix(lightFade, vis1, distFade), 0.0, 1.0);
    }
    // Soft filter radius scaled by factor / resolution (texel units).
    float radius = (1.20 + 0.05 * float(taps)) * (factor / res);
    // IGN-rotated Vogel disk.
    float ang = ign(gl_FragCoord.xy) * TAU;
    float ca = cos(ang);
    float sa = sin(ang);
    float vis = 0.0;
    for (int i = 0; i < 16; i++) {
        if (i >= taps) break;
        float r = sqrt((float(i) + 0.5) / float(taps));
        float th = float(i) * 2.39996323;
        vec2 disk = vec2(cos(th), sin(th)) * r;
        disk = vec2(disk.x * ca - disk.y * sa, disk.x * sa + disk.y * ca);
        vis += texture(uShadowTex, vec3(sc.xy + disk * radius, refZ));
    }
    vis /= float(taps);
    return clamp(mix(lightFade, vis, distFade), 0.0, 1.0);
}

// Exact-normal SSAO (IGN-rotated hemisphere probes of the depth buffer, smooth range check).
float computeSSAO(ivec2 ip, vec3 worldRel, vec3 N) {
    if (shadowParams2.w < 0.5 || gP.aoStr < 0.02) return 1.0;
    int taps = int(clamp(floor(shadowParams2.w + 0.5), 4.0, 12.0));
    ivec2 gsize = textureSize(uDepth0, 0);
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    vec3 T = safeNorm(cross(N, abs(N.y) < 0.95 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0)), vec3(1.0, 0.0, 0.0));
    vec3 B = cross(N, T);
    mat3 rot = mat3(gbufferModelView);
    float zC = -(rot * worldRel).z;
    float R = 0.42 + 0.28 * sat(gP.aoStr);
    float phase = ign(gl_FragCoord.xy) * TAU;
    float occ = 0.0;
    for (int i = 0; i < 12; i++) {
        if (i >= taps) break;
        float fi = (float(i) + 0.5) / float(taps);
        float r = sqrt(fi);
        float ang = phase + float(i) * 2.39996323;
        float rr = R * (0.35 + 0.65 * fract(float(i) * 0.61803399 + phase * 0.15915494 + 0.17));
        vec3 hd = T * (cos(ang) * r) + B * (sin(ang) * r) + N * sqrt(max(1.0 - fi, 0.04));
        hd = normalize(hd);
        vec3 vS = rot * (worldRel + hd * rr);
        vec4 clip = gbufferProjection * vec4(vS, 1.0);
        if (clip.w <= 1e-5) continue;
        vec2 suv = clip.xy / clip.w * 0.5 + 0.5;
        if (suv.x < 0.0 || suv.x > 1.0 || suv.y < 0.0 || suv.y > 1.0) continue;
        ivec2 sp = clamp(ivec2(suv * vec2(gsize)), ivec2(0), gsize - ivec2(1));
        float ds = texelFetch(uDepth0, sp, 0).r;
        if (ds >= SKY_DEPTH) continue;
        float linS = (near * far) / max(far - ds * (far - near), 1e-4);
        float pz = -vS.z;
        float diff = (pz - linS) / rr;
        if (diff > 0.04) {
            float dz = linS - zC;
            float range = 1.0 - smoothstep(rr * 1.15, rr * 2.8, abs(dz));
            occ += range * sat(diff * 1.6) * (1.0 - fi * 0.5);
        }
    }
    return 1.0 - sat(occ / float(taps) * 1.9) * sat(gP.aoStr) * 0.62;
}

vec3 evalGGX(vec3 N, vec3 V, vec3 L, float rough, vec3 F0) {
    float NdotL = max(dot(N, L), 0.0);
    if (NdotL <= 1e-4) return vec3(0.0);
    float NdotV = max(dot(N, V), 1e-3);
    vec3 hv = L + V;
    vec3 H = dot(hv, hv) > 1e-8 ? normalize(hv) : N;
    float NdotH = max(dot(N, H), 0.0);
    float VdotH = max(dot(V, H), 0.0);
    float a = rough * rough;
    float a2 = a * a;
    float dd = NdotH * NdotH * (a2 - 1.0) + 1.0;
    float D = a2 / max(PI * dd * dd, 1e-6);
    float k = a * 0.5;
    float Gv = NdotV / (NdotV * (1.0 - k) + k);
    float Gl = NdotL / (NdotL * (1.0 - k) + k);
    float f5 = pow(1.0 - VdotH, 5.0);
    vec3 F = F0 + (vec3(1.0) - F0) * f5;
    return F * (D * Gv * Gl / max(4.0 * NdotV * NdotL, 1e-4)) * NdotL;
}

vec3 shadeTerrain(vec4 gAlbedo, vec4 gNormalMat, vec4 gLight, vec3 worldRay, vec3 worldRel, ivec2 ip) {
    // ---- G-buffer decode (albedo sRGB -> linear ONCE) ----
    vec3 albedo = srgbToLin(gAlbedo.rgb);
    vec3 N = safeNorm(gNormalMat.rgb * 2.0 - 1.0, vec3(0.0, 1.0, 0.0));
    uint matId = uint(floor(clamp(gNormalMat.a, 0.0, 1.0) * 31.0 + 0.5));
    float blockLight = sat(gLight.r);
    float skyLight = sat(gLight.g);
    float dist = length(worldRel);
    bool overworld = abs(worldState.w) < 0.5;
    float time = gTime;
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);

    // ---- Rain wetness: gently darken wet albedo, keep puddle mask ----
    float wet = overworld ? sat(worldState.z) : 0.0;
    float puddle = 0.0;
    if (wet > 0.02 && N.y > 0.8 && skyLight > 0.85) {
        vec2 pp = (cameraPos.xz + worldRel.xz) * (1.0 / 96.0) + vec2(time * 0.004, time * 0.0025);
        float pn = textureLod(uNoise, pp, 0.0).r;
        float pn2 = textureLod(uNoise, pp * 2.7 + vec2(0.31, 0.17), 0.0).g;
        float rp = sat(gP.ss.w);
        float th = mix(0.60, 0.44, rp);
        puddle = smoothstep(th, th + 0.17, pn * 0.78 + pn2 * 0.22) * sat(wet * 1.2) * mix(0.30, 1.0, rp);
        albedo *= mix(1.0, 0.78, sat(wet * 0.9));
    }

    // ---- Distorted shadow map PCF (or analytic skylight fallback) ----
    float shadowVis;
    if (shadowParams.w > 0.5 && overworld && skyLight > 0.02) {
        shadowVis = shadowPCF(worldRel, N, skyLight);
    } else {
        shadowVis = smoothstep(0.42, 0.94, skyLight);
    }

    // ---- Direct sun / moon + leaf subsurface scattering (calibrated HDR light) ----
    vec3 L = gLightDir;
    float NdotL = max(dot(N, L), 0.0);
    float sss = 0.0;
    if (matId >= 2u && matId <= 6u) {
        float back = max(dot(worldRay, L), 0.0);
        float sssBase = back * back * back * 0.42 + 0.16;
        sss = sssBase * gP.sssStr * 0.85;   // lush backlit leaves, never neon white
    }
    // Warm cream sunlight (white-balanced from the orange palette sun so foliage stays emerald,
    // sand stays cream, and warm sunsets remain gently golden).
    float sunLuma = max(luma(gP.sunCol), 1e-3);
    vec3 sunCream = mix(gP.sunCol / sunLuma, vec3(1.0, 0.95, 0.88), 0.46) * sunLuma;
    vec3 lightCol = mix(gP.moonCol * gP.moonI, sunCream * gP.sunI, gDay);
    vec3 direct = lightCol * (NdotL + sss) * shadowVis * 0.70;

    // ---- Luminous hemisphere ambient / skylight ----
    float skyMask = pow(max(skyLight, 0.0), 1.6);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hemi = mix(gP.ambGround, gP.ambSky, N.y * 0.5 + 0.5);
    // Hue-only shadow tint + reduced luminance so shadows read crisp, cool blue-lavender.
    vec3 tintHue = gP.shadowTint / max(max(gP.shadowTint.r, gP.shadowTint.g), max(gP.shadowTint.b, 1e-3));
    // Cool, gently darker skylight fill in shadow (keeps lush readable greens, never pitch black).
    vec3 shadeHue = mix(vec3(1.0), vec3(0.86, 0.93, 1.08), 0.55 + 0.35 * gP.shadowStr);
    vec3 shadowed = hemi * (0.76 * shadeHue);
    vec3 shadowColor = mix(hemi, shadowed, 1.0 - shadowVis * min(NdotL * 1.4 + 0.15, 1.0));
    vec3 ambient = shadowColor * skyMask * (0.88 + gP.ambBoost * 0.32) + gP.ambGround * 0.020;
    // Soft ambient floor lifts dark leaf texels and dark packs (Insanity) out of pure black.
    float floorW = (gP.idx > 10.5 && gP.idx < 11.5) ? 1.0 : 1.00;
    ambient += (vec3(0.020, 0.024, 0.030) + gP.ambSky * 0.10) * floorW * (0.30 + 0.70 * skyMask);
    if (playerState.y > 0.5) ambient = ambient * 1.35 + albedo * 0.035;

    // ---- Warm / colored blocklight, dynamic hand light, emissives ----
    float bl = pow(max(blockLight, 0.0), 3.2);
    float handBl = playerState.w * max(0.0, 1.0 - dist / 14.0);
    handBl = handBl * handBl * 0.85;
    vec3 torchL = (bl + handBl) * gP.torchCol * (1.8 + gP.emissive * 1.4);

    // ---- Exact-normal SSAO ----
    float ao = 1.0;
    bool flatMat = (matId >= 3u && matId <= 6u) || matId == 8u || matId == 13u || matId == 14u || matId == 21u || matId == 26u || matId == 28u;
    if (!flatMat) ao = computeSSAO(ip, worldRel, N);
    ambient *= ao;
    torchL *= mix(1.0, ao, 0.35);

    // ---- Material speculars (GGX) & rain puddles ----
    vec3 V = -worldRay;
    vec3 spec = vec3(0.0);
    if (matId == 15u) {
        vec3 F0 = mix(vec3(0.04), albedo, 0.72);
        spec += evalGGX(N, V, L, 0.26, F0) * lightCol * shadowVis;
        spec += F0 * hemi * 0.10 * skyMask * ao;
    } else if (matId == 22u) {
        vec3 F0 = mix(vec3(0.04), albedo, 0.55);
        spec += evalGGX(N, V, L, 0.17, F0) * lightCol * shadowVis * 1.15;
        spec += F0 * hemi * 0.14 * skyMask * ao;
    } else if (matId == 18u) {
        vec3 R = reflect(worldRay, N);
        float glintN = textureLod(uNoise, worldRel.xz * 0.31 + worldRel.y * 0.13, 0.0).r;
        float glint = smoothstep(0.60, 0.94, glintN) * pow(max(dot(R, L), 0.0), 10.0);
        spec += evalGGX(N, V, L, 0.42, vec3(0.035)) * lightCol * shadowVis;
        spec += lightCol * glint * shadowVis * 0.85;
    }
    if (puddle > 0.01 && (matId == 0u || matId == 16u || matId == 19u || matId == 20u || matId == 30u)) {
        float NdotV = sat(dot(N, V));
        float fres = 0.03 + 0.97 * pow(1.0 - NdotV, 5.0);
        vec3 R = reflect(worldRay, N);
        R.y = abs(R.y) + 0.03;
        vec3 refl = evalSky(safeNorm(R, vec3(0.0, 1.0, 0.0)), time, true);
        spec += refl * fres * puddle * 0.90 * skyMask;
        spec += evalGGX(N, V, L, mix(0.15, 0.055, puddle), vec3(0.045)) * lightCol * shadowVis * puddle * 2.0;
    }
    spec = min(spec, vec3(12.0));

    // ---- Emissive materials (HDR radiance so bloom makes them shine at night) ----
    vec3 emissiveAdd = vec3(0.0);
    bool emis = matId == 7u || matId == 8u || matId == 9u || matId == 10u || matId == 26u || matId == 27u || matId == 28u || matId == 31u;
    if (matId == 11u) {
        float cmax = max(max(gAlbedo.r, gAlbedo.g), gAlbedo.b);
        float cmin = min(min(gAlbedo.r, gAlbedo.g), gAlbedo.b);
        float satC = cmax > 1e-4 ? (cmax - cmin) / cmax : 0.0;
        emis = satC > 0.28;
    }
    if (emis) emissiveAdd = albedo * gP.emissive * 2.5;

    // ---- Optional cel-shade quantization of direct lighting (luminance-only, hue preserved) ----
    float cel = gP.ms.x;
    if (cel > 1.5) {
        float bands = max(cel, 2.0);
        float lumD = luma(direct);
        float stepL = max(luma(lightCol) * shadowVis / bands, 1e-4);
        float tq = lumD / stepL;
        float q = (floor(tq) + smoothstep(0.40, 0.60, fract(tq))) * stepL;
        direct *= q / max(lumD, 1e-4);
    }

    return albedo * (direct + ambient + torchL) + spec + emissiveAdd;
}

// ============================================================================
// VANILLA APPROXIMATION (slot 0 inside transition / split-screen)
// ============================================================================
vec3 vanillaApprox(vec4 gAlbedo, vec4 gLight, float rawDepth, vec3 worldRay) {
    if (rawDepth >= SKY_DEPTH) {
        // Crisp vanilla-style gradient sky.
        float up = sat(worldRay.y);
        float day = smoothstep(-0.12, 0.12, sunDirWorld.y);
        vec3 zen = mix(srgbToLin(vec3(0.02, 0.03, 0.09)), srgbToLin(vec3(0.44, 0.62, 1.0)), day);
        vec3 hor = mix(srgbToLin(vec3(0.05, 0.07, 0.16)), srgbToLin(vec3(0.76, 0.86, 1.0)), day);
        vec3 c = mix(hor, zen, pow(up, 0.55));
        vec3 sd = safeNorm(sunDirWorld.xyz, vec3(0.0, 1.0, 0.0));
        float sdot = max(dot(worldRay, sd), 0.0);
        float s2 = sdot * sdot, s4 = s2 * s2, s8 = s4 * s4, s16 = s8 * s8;
        c += srgbToLin(vec3(1.0, 0.95, 0.82)) * (s16 * s16 * 0.55) * day;
        if (worldState.w < -0.5) {
            c = srgbToLin(vec3(0.28, 0.06, 0.04)) * (0.55 + 0.45 * exp(-abs(worldRay.y) * 2.0));
        } else if (worldState.w > 0.5) {
            float l = sat(1.0 - abs(worldRay.y));
            c = srgbToLin(vec3(0.05, 0.03, 0.10)) + srgbToLin(vec3(0.35, 0.25, 0.60)) * (l * l * l * 0.30);
        }
        return c;
    }
    vec3 albedo = srgbToLin(gAlbedo.rgb);
    if (gLight.a <= 0.5) return albedo * 1.15;
    // Crisp vanilla-like lightmap: cool skylight by day, warm blocklight, tiny ambient floor.
    float day = smoothstep(-0.12, 0.12, sunDirWorld.y);
    float skyL = sat(gLight.g);
    float blkL = sat(gLight.r);
    vec3 skyC = mix(vec3(0.42, 0.52, 0.85), vec3(0.94, 0.98, 1.0), day);
    vec3 skyLm = skyC * (pow(skyL, 1.75) * 1.05);
    vec3 blkLm = vec3(1.0, 0.78, 0.52) * (pow(blkL, 1.55) * 1.10);
    vec3 lm = max(skyLm, blkLm) + vec3(0.035);
    float rainDim = 1.0 - 0.25 * sat(worldState.y);
    return albedo * lm * rainDim;
}

// ============================================================================
// PACK EVALUATION
// ============================================================================
vec3 evalPack(vec4 gAlbedo, vec4 gNormalMat, vec4 gLight, float rawDepth, vec3 worldRay, vec3 worldRel, ivec2 ip) {
    if (gP.idx < 0.5) return vanillaApprox(gAlbedo, gLight, rawDepth, worldRay);
    if (rawDepth >= SKY_DEPTH) return evalSky(worldRay, gTime, false);
    if (gLight.a <= 0.5) return srgbToLin(gAlbedo.rgb) * 1.15;   // entities / block entities
    return shadeTerrain(gAlbedo, gNormalMat, gLight, worldRay, worldRel, ip);
}

// ============================================================================
// SHARED TRANSITION MASK (identical math to composite / final)
// ============================================================================
vec3 viewPoint(vec2 ndc, float lin) {
    vec4 h = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
    float w = abs(h.w) > 1e-6 ? h.w : 1.0;
    vec3 d = h.xyz / w;
    float z = abs(d.z) > 1e-6 ? d.z : -1.0;
    return d * (lin / (-z));
}

float computeTransMask(vec2 uv, float rawDepth, float aspect, float time) {
    if (trans.x >= 0.999) return 1.0;
    float p = clamp(trans.x, 0.0, 1.0);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
    if (mode == 0) return step(0.5, p);
    if (mode == 5) return smoothstep(0.0, 1.0, p);
    float s = 0.0;
    float band = 1.0;
    if (mode == 1) {
        float near = max(clipPlanes.x, 0.01);
        float far = max(clipPlanes.y, near + 1.0);
        float wd;
        if (rawDepth >= SKY_DEPTH) {
            wd = 1.0e4;
        } else {
            float lin = linearDepth(rawDepth, near, far);
            wd = length(viewPoint(uv * 2.0 - 1.0, lin));
        }
        float maxR = max(trans.z, 8.0);
        float d = sqrt(clamp(wd / maxR, 0.0, 1.0));
        band = rw * 1.5;
        float R = p * (1.0 + 2.0 * band) - band;
        s = d - R;
    } else if (mode == 2) {
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        float thr = mix(-0.38, 1.38, p);
        band = rw * 0.55;
        s = d - thr;
    } else if (mode == 3) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        float R = p * (rMax + 2.0 * band) - band;
        s = r - R;
    } else {
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        float thr = mix(-0.20, 1.20, p);
        band = rw * 0.42;
        s = n - thr;
    }
    return 1.0 - smoothstep(-band, band, s);
}

// ============================================================================
// MAIN
// ============================================================================
void main() {
    ivec2 gsize = textureSize(uColortex0, 0);
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    ivec2 ip = ivec2(clamp(floor(uv * vec2(gsize)), vec2(0.0), vec2(gsize) - vec2(1.0)));
    vec4 gAlbedo = texelFetch(uColortex0, ip, 0);
    vec4 gNormalMat = texelFetch(uColortex1, ip, 0);
    vec4 gLight = texelFetch(uColortex2, ip, 0);
    float rawDepth = texelFetch(uDepth0, ip, 0).r;

    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.x / max(screenSize.y, 1.0));
    float time = cameraPos.w;
    vec2 tuv = (vec2(ip) + 0.5) / vec2(gsize);
    vec2 ndc = tuv * 2.0 - 1.0;

    // ---- Reconstruct world ray + camera-relative world position ----
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    vec4 vh = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
    vec3 vdir = vh.xyz / (abs(vh.w) > 1e-6 ? vh.w : 1.0);
    vec3 viewRay = safeNorm(vdir, vec3(0.0, 0.0, -1.0));
    vec3 worldRay = safeNorm((gbufferModelViewInverse * vec4(viewRay, 0.0)).xyz, vec3(0.0, 0.0, -1.0));
    float linDepth = linearDepth(rawDepth, near, far);
    vec3 vdn = vdir / max(abs(vdir.z), 1e-6);
    vec3 worldRel = (gbufferModelViewInverse * vec4(vdn * linDepth, 0.0)).xyz;

    setupLight();

    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;

    vec3 hdr;
    if (!transActive && !splitActive) {
        // Idle: evaluate the active pack exactly ONCE (zero idle cost).
        gP = loadCur();
        hdr = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
    } else if (transActive) {
        // Transition: Pack A (prev) -> Pack B (cur) through the shared 0..5 mask.
        float tm = computeTransMask(tuv, rawDepth, aspect, time);
        Pack pCur = loadCur();
        Pack pPrev = loadPrev();
        if (tm <= 0.001) {
            gP = pPrev;
            hdr = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
        } else if (tm >= 0.999) {
            gP = pCur;
            hdr = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
        } else {
            gP = pPrev;
            vec3 a = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
            gP = pCur;
            vec3 b = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
            hdr = mix(a, b, tm);
        }
    } else {
        // Split-screen: left = Pack A (prev), right = Pack B (cur).
        Pack pCur = loadCur();
        Pack pPrev = loadPrev();
        gP = (tuv.x < split.x) ? pPrev : pCur;
        hdr = evalPack(gAlbedo, gNormalMat, gLight, rawDepth, worldRay, worldRel, ip);
    }

    fragColor = vec4(clamp(hdr, 0.0, HDR_MAX), rawDepth);
}
