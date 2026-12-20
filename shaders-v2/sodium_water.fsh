#version 330 core
// ============================================================================
// Bloodstream v2 - sodium_water.fsh
//   Sodium 0.6.13 translucent chunk pass fragment shader (standalone, no
//   preprocessor includes). Writes LINEAR HDR radiance for the pack path and
//   pixel-exact vanilla output when bloodMode is off (ctrl.w < 0.5).
//
//   COLOR SPACE CONTRACT (identical to deferred.fsh - NO double gamma):
//     * BloodUbo palette colors (frame[].rgb, extra[].rgb) are sRGB 0..1 and
//       are converted to linear ONCE via srgbToLin() = pow(max(c, 0), 2.2).
//     * u_BlockTex texels are sRGB and are converted ONCE on custom paths.
//     * uHdrCopy.rgb is already LINEAR HDR (lit opaque scene) and is never
//       gamma-converted; its .a = rawDepth.
//     * Output is LINEAR HDR: water / ice / glass / slime / portals composite the
//       refracted opaque scene in-shader, so they write alpha = 1.0.
//
//   Samplers / fixed units (bound once at link time by the Java loader):
//     unit 0: u_BlockTex (Sodium block atlas)
//     unit 1: u_LightTex (Sodium vanilla lightmap)
//     unit 4: uDepth1    (opaque-only depth copy, blitted before translucent pass)
//     unit 5: uHdrCopy   (lit opaque HDR scene copy: rgb = HDR, a = rawDepth)
//     unit 6: uShadowTex (sampler2DShadow, distorted shadow map, hardware PCF)
//     unit 7: uNoise     (blood_noise.png 256x256 REPEAT: r=value, g=fBM, b=Voronoi, a=IGN)
//
//   Materials:
//     1  water          refraction + Voronoi caustics + Beer-Lambert absorption
//                       + Schlick Fresnel sky/cloud reflection + SSR + GGX sun/moon
//     12 ice            frosted translucent scatter + Fresnel + GGX sheen
//     13 glass/stained  crisp tinted absorption + Fresnel sky reflection + GGX
//     14 portal         vibrant glowing swirling HDR emissive
//     25 slime / honey  glossy translucent absorption + Fresnel + GGX
//     *  other          linear diffuse * ambient/sunlight, clean straight alpha
// ============================================================================

// ---- Inputs from sodium_water.vsh ----
in vec4 v_Color;
in vec4 v_VanillaLight;
in vec2 v_LightCoord;
in vec2 v_TexCoord;
in vec3 v_WorldRel;
in float v_MipBias;
flat in uint v_MatId;
in float v_FragDist;

layout(location = 0) out vec4 fragColor;

// ---- Fixed sampler units (units 0, 1, 4, 5, 6, 7) ----
uniform sampler2D u_BlockTex;       // unit 0
uniform sampler2D u_LightTex;       // unit 1
uniform sampler2D uDepth1;          // unit 4: opaque-only depth
uniform sampler2D uHdrCopy;         // unit 5: lit opaque HDR copy (a = rawDepth)
uniform sampler2DShadow uShadowTex; // unit 6: distorted shadow map (hardware PCF)
uniform sampler2D uNoise;           // unit 7: 256x256 repeatable noise

// ---- Optional Sodium fog uniforms (vanilla passthrough path) ----
uniform int u_FogShape;             // 0 = spherical, 1 = cylindrical
uniform vec4 u_FogColor;            // fog rgb + density (alpha)
uniform float u_FogStart;
uniform float u_FogEnd;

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

// ============================================================================
// Shared helpers (identical to deferred.fsh)
// ============================================================================
float sat(float x) { return clamp(x, 0.0, 1.0); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// Single sRGB -> linear conversion for every palette color and albedo texel.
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

// Exact Sodium fog.glsl _linearFog (vanilla passthrough path only; pack paths are
// fogged later by composite.fsh exactly like the deferred opaque scene).
vec4 applyVanillaFog(vec4 col, float fragDistance) {
    if (fragDistance <= u_FogStart) return col;
    float factor = fragDistance < u_FogEnd ? smoothstep(u_FogStart, u_FogEnd, fragDistance) : 1.0;
    vec3 blended = mix(col.rgb, u_FogColor.rgb, factor * u_FogColor.a);
    return vec4(blended, col.a);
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

vec3 auroraCurtain(Pack P, vec3 rd, float time) {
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
    vec3 aA = P.aurora;
    vec3 aB = P.auroraB;
    float mixer = sat(sin(w * 0.63 + n2 * 3.1) * 0.5 + 0.5 + (rd.y - 0.18) * 1.25);
    vec3 c = mix(aA, aB, mixer);
    float shimmer = 0.82 + 0.18 * sin(time * 1.9 + w * 2.3 + n1 * 9.0);
    return c * min(curtain, 1.75) * vert * rays * shimmer * 2.2;
}

vec4 cloudsOverworld(Pack P, vec3 rd, float time) {
    int style = int(clamp(floor(P.cs.x + 0.5), 0.0, 4.0));
    if (style <= 0) return vec4(0.0);
    if (rd.y < 0.012) return vec4(0.0);

    const float W = 1536.0;
    float camY = cameraPos.y;
    float alt = max(P.cloudH - camY, 4.0);
    float t = min(alt / max(rd.y, 0.02), 6500.0);
    vec2 camXZ = mod(cameraPos.xz, W);
    vec2 wx = camXZ + rd.xz * t;

    // Smooth horizon fade (zero aliasing stripe) + distance fade into horizon haze.
    float horizonFade = smoothstep(0.012, 0.075, rd.y);
    float distFade = exp(-t * 0.00068);
    float fade = horizonFade * distFade;
    if (fade < 0.002) return vec4(0.0);

    float cov = sat(P.cloudCov);
    float density = sat(P.cs.z);
    float softness = sat(P.cs.w);
    float speed = P.cs.y;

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

    vec3 sunRad = P.sunCol * P.sunI;
    vec3 litBase = P.cloudLit;
    vec3 shdBase = P.cloudShad;
    vec3 litC = mix(litBase * 0.90, litBase * vec3(1.12, 0.95, 0.76) + sunRad * vec3(0.10, 0.062, 0.024), 0.35 + 0.42 * sunSide * dayUp);
    vec3 shdC = mix(shdBase * 0.56, shdBase * vec3(0.68, 0.77, 1.02), 0.46);
    vec3 warmUnder = sunRad * vec3(1.14, 0.76, 0.40) * (0.16 + 0.55 * sunSide) * dayUp;
    vec3 silver = sunRad * 0.80 + litC * 0.32 + vec3(0.95, 0.92, 0.86) * 0.06;

    vec3 outCol = vec3(0.0);
    float outA = 0.0;

    if (style == 1) {
        // ---- 1: blocky extruded voxel clouds ----
        // 4-slice march bottom -> top through a finite extruded cloud deck.
        // Lower hits read as cool shaded vertical sides / bellies, upper hits as
        // bright sunlit tops; sun-side voxel edges catch a warm golden rim.
        const float CELL = 11.0;
        vec2 drift = vec2(time * speed * 0.42, time * speed * 0.16);
        vec2 sunStep = normalize(gLightDir.xz + vec2(1.3e-3, 2.1e-3));
        vec2 sunCell = vec2(floor(sunStep.x + 0.5), floor(sunStep.y + 0.5));
        float thr = 0.86 - cov * 0.64;
        float kf = 7.0 / 256.0;
        float sf = 0.015 + softness * 0.055;
        float slab = 2.0 + density * 5.5;
        vec3 acc = vec3(0.0);
        float trans = 1.0;
        for (int k = 0; k < 4; k++) {
            float hk = (float(k) + 0.5) * slab * 0.25;
            float tk = clamp((P.cloudH + hk - camY) / max(rd.y, 0.02), 0.0, 9000.0);
            vec2 cw = (camXZ + rd.xz * tk + drift) / CELL;
            vec2 ci = floor(cw);
            vec2 fr = cw - ci;
            float f = textureLod(uNoise, (ci + 0.37) * kf + vec2(0.11, 0.57), 0.0).r;
            float pres = smoothstep(thr - sf, thr + sf, f);
            if (pres > 0.003) {
                float fS = textureLod(uNoise, (ci + sunCell + 0.37) * kf + vec2(0.11, 0.57), 0.0).r;
                float fA = textureLod(uNoise, (ci - sunCell + 0.37) * kf + vec2(0.11, 0.57), 0.0).r;
                float openSun = 1.0 - smoothstep(thr - sf, thr + sf, fS);
                float openAnti = 1.0 - smoothstep(thr - sf, thr + sf, fA);
                float hf = float(k) * 0.3333333;
                float eSun = sat(dot(fr - 0.5, sunStep) + 0.5);
                float edge = min(min(fr.x, 1.0 - fr.x), min(fr.y, 1.0 - fr.y));
                float rim = (1.0 - smoothstep(0.0, 0.14, edge)) * pres;
                float sunFace = openSun * smoothstep(0.50, 0.95, eSun);
                float antiFace = openAnti * smoothstep(0.50, 0.95, 1.0 - eSun);
                float lit = sat(0.20 + hf * 0.50 + sunFace * 0.42 + (1.0 - openAnti) * 0.10 - antiFace * 0.12);
                vec3 c = mix(shdC * 0.86, litC * 1.14 + sunRad * 0.045 * sunSide, lit);
                c *= 0.88 + 0.12 * hf;
                c += sunRad * vec3(1.12, 0.76, 0.40) * rim * (0.25 + 0.60 * sunFace) * (0.45 + 0.55 * sunSide) * dayUp;
                c = mix(c, shdC * 0.74, rim * antiFace * 0.45);
                c += warmUnder * (1.0 - lit) * 0.42;
                c += silver * fdot8 * 0.40;
                float a = pres * mix(0.34, 0.62, hf) * mix(0.62, 0.94, density);
                acc += c * a * trans;
                trans *= 1.0 - a;
            }
        }
        float aOut = 1.0 - trans;
        outCol = aOut > 1e-4 ? acc / aOut : vec3(0.0);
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

vec3 overworldSky(Pack P, vec3 rd, float time, bool refl) {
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

    // ---- Rayleigh gradient: deep saturated azure zenith -> luminous horizon ----
    vec3 zen = P.skyZen * vec3(0.90, 1.02, 1.24) * 1.10;
    vec3 hor = P.skyHor * vec3(1.05, 1.04, 0.99) * 1.24;
    hor = mix(hor, (P.skyHor + P.fogCol) * 0.53, 0.22);
    // Warm golden sun-side horizon band vs cool cerulean anti-solar side.
    float warmW = sat(az4 * (0.50 + 0.50 * exp(-upC * 2.4)) + 0.12 * az2);
    vec3 warmBand = P.sunCol * vec3(1.18, 0.78, 0.40) * (0.45 + 0.35 * sat(P.sunI));
    hor = mix(hor * 0.94, hor * 0.55 + warmBand * 1.15, warmW * sunUp);
    vec3 sky = mix(zen, hor, sat(grad * 1.04));

    // Belt-of-venus soft rose glow opposite the sun at twilight.
    float antiAz = sat(1.0 - az);
    float antiW = antiAz * antiAz * antiAz;
    sky += P.skyHor * vec3(1.0, 0.58, 0.70) * (antiW * exp(-abs(up) * 7.5) * 0.30 * sunUp * (1.0 - 0.35 * sunUp));

    // Dense horizon haze (blends into fog colour so distant fog meets the sky cleanly).
    float haze = exp(-abs(up) * 11.0);
    sky = mix(sky, mix(P.fogCol * 0.72 + P.skyHor * 0.18, P.skyHor * 1.02, 0.40), haze * 0.36);
    if (up < 0.0) sky = mix(sky, P.fogCol * 0.46 + P.ambGround * 0.22, sat(-up * 6.5));

    vec3 sunRad = P.sunCol * P.sunI;
    vec3 moonRad = P.moonCol * P.moonI;
    vec3 coreSun = vec3(1.0, 0.94, 0.80) * (max(max(sunRad.r, sunRad.g), sunRad.b) * 1.30 + 0.30);

    // ---- Glowing warm sun horizon band + Mie forward scattering + crisp sun disk ----
    sky += sunRad * vec3(1.12, 0.72, 0.36) * (az8 * 1.25 + az4 * 0.30) * exp(-abs(up) * 5.5) * smoothstep(-0.22, 0.02, gSunDir.y) * 0.50;
    if (sunUp > 0.001) {
        float cosS = dot(rd, gSunDir);
        if (cosS > 0.0) {
            float sz = max(P.ss.x, 0.25);
            float rDisk = 0.026 * sz;
            float r2 = rDisk * rDisk;
            float ang2 = (1.0 - cosS) * 2.0;
            float ang = sqrt(max(ang2, 0.0));
            float disk = 1.0 - smoothstep(r2 * 0.76, r2 * 1.34, ang2);
            float limb = mix(0.58, 1.0, sat(ang / max(rDisk, 1e-4)));
            float haloAmt = sat(P.ss.y);
            float cs = sat(cosS);
            float cs2 = cs * cs;
            float cs4 = cs2 * cs2;
            float cs8 = cs4 * cs4;
            float cs16 = cs8 * cs8;
            float cs32 = cs16 * cs16;
            float cs64 = cs32 * cs32;
            float halo = cs16 * 0.14 + cs32 * 0.24 + cs64 * 0.52 + cs64 * cs32 * 0.90;
            float mie = exp(-ang * 24.0) * 0.55 + exp(-ang * 7.0) * 0.16;
            vec3 add = sunRad * (disk * limb * 5.2 + 0.55 + halo * 0.28)
                     + coreSun * (disk * limb * 5.5 + halo * (0.75 + 0.55 * haloAmt) + mie * (0.35 + 0.65 * haloAmt));
            sky += add * sunUp;
        }
    }

    // ---- Crisp moon disk + cool luminous corona (night only) ----
    float moonUp = smoothstep(-0.10, 0.05, -gSunDir.y);
    if (moonUp > 0.001) {
        float cosM = dot(rd, -gSunDir);
        if (cosM > 0.2) {
            float sz = max(P.ss.x, 0.25);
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
            sky += P.ambSky * mHalo * 0.20 * moonUp;
        }
    }

    // ---- Twinkling starfield + shimmering multi-band aurora (night only) ----
    float starVis = sat(P.starI) * night;
    if (up > 0.02 && !refl) {
        float hfade = smoothstep(0.025, 0.22, up);
        if (starVis > 0.004) {
            sky += starLayer(rd, time, 33.0, 0.075, 0.085) * starVis * hfade * 2.3;
            sky += starLayer(rd + 0.37, time * 1.35, 68.0, 0.050, 0.11) * starVis * hfade * 1.5;
        }
        if (P.auroraI > 0.004) {
            float aFade = smoothstep(0.03, 0.18, up) * hfade;
            sky += auroraCurtain(P, rd, time) * P.auroraI * night * aFade * 1.35;
        }
    }

    // ---- Clouds ----
    vec4 cl = cloudsOverworld(P, rd, time);
    return mix(sky, cl.rgb, sat(cl.a));
}

vec3 netherSky(Pack P, vec3 rd, float time) {
    vec3 fog = P.netherFog;
    vec3 hot = P.torchCol * (0.55 + 0.45 * sat(P.sunI)) + vec3(0.55, 0.16, 0.05);
    float band = exp(-abs(rd.y) * 2.4);
    vec3 col = mix(fog * 0.34, fog * 1.15 + hot * 0.16, band) + P.ambSky * 0.16;
    // Swirling crimson-ember haze.
    vec2 p = rd.xz / (abs(rd.y) + 0.42) * 0.95 + vec2(time * 0.010, time * 0.007);
    float n1 = textureLod(uNoise, p * 0.55, 0.0).g;
    float n2 = textureLod(uNoise, p * 1.55 + vec2(0.31, 0.27) + vec2(time * 0.004, 0.0), 0.0).g;
    float ember = sat(n1 * 1.35 - 0.30);
    ember = ember * ember * (0.60 + 0.40 * sin(time * 0.8 + n2 * 9.0));
    col += hot * ember * (0.30 + 0.55 * exp(-abs(rd.y - 0.06) * 2.4)) * 0.95;
    // Distant lava glow hugging the horizon.
    col += P.sunCol * vec3(1.0, 0.42, 0.16) * exp(-abs(rd.y + 0.02) * 5.0) * 0.22;
    return col;
}

vec3 endSky(Pack P, vec3 rd, float time) {
    vec3 sky0 = P.endSky;
    vec3 fog = P.endFog;
    vec3 glowR = P.endGlow;
    vec3 glow = sky0 * 0.70 + P.aurora * 0.35 + fog * 0.30 + glowR * 0.45;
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

vec3 evalSky(Pack P, vec3 rd, float time, bool refl) {
    rd = safeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (worldState.w < -0.5) return netherSky(P, rd, time);
    if (worldState.w > 0.5) return endSky(P, rd, time);
    return overworldSky(P, rd, time, refl);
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


// ============================================================================
// SHADOW VISIBILITY (exact bsDistortShadow formula from the shared v2 contract)
//   Returns 1 = lit, 0 = occluded. Hardware PCF via sampler2DShadow; smoothly
//   blends into the analytic skylight curve at the shadow-distance edge and
//   outside the shadow frustum (matches deferred.fsh shadowPCF).
// ============================================================================
float waterShadowVis(vec3 worldRel, vec3 N, float skyLight) {
    float lightFade = smoothstep(0.35, 0.90, skyLight);
    vec3 wb = worldRel + N * shadowParams2.y;
    vec3 sc = (shadowMatrix * vec4(wb, 1.0)).xyz;
    float factor = mix(1.0, length(sc.xy), shadowParams2.x);
    sc.xy = bsDistortShadow(sc.xy, shadowParams2.x);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    if (sc.x <= 0.001 || sc.x >= 0.999 || sc.y <= 0.001 || sc.y >= 0.999 || sc.z <= 0.0 || sc.z >= 1.0) return lightFade;
    float biasZ = 0.00045 * factor * factor + 0.00025;
    float vis = texture(uShadowTex, vec3(sc.xy, sc.z - biasZ));
    float distFade = 1.0 - smoothstep(shadowParams.y * 0.85, max(shadowParams.y * 1.02, 1.0), length(worldRel));
    return clamp(mix(lightFade, vis, distFade), 0.0, 1.0);
}

// ============================================================================
// WATER (matId == 1)
//   Exact screen UV -> opaque seabed depth (uDepth1) vs water surface depth
//   (gl_FragCoord.z) -> linear view depths -> seabed world position.
//   3-octave scrolling ripple normal (uNoise.rg) blended with the derivative
//   face normal; refracted uHdrCopy seabed + kelp; shadow-masked Voronoi
//   caustics (uNoise.b); Beer-Lambert absorption toward waterShallow/waterDeep;
//   Schlick Fresnel sky+cloud reflection (exact deferred sky stack) + SSR;
//   sparkling GGX sun/moon glitter; smooth shoreline foam + contact fade.
//   Already composites the refracted opaque scene -> caller writes alpha 1.0.
// ============================================================================
vec3 shadeWater(Pack P, vec3 wRel, vec3 V, vec3 Ngeom, float shadowVis) {
    float time = gTime;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(uDepth1, 0)); // exact render-target UV (resolution-independent)
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    bool overworld = abs(worldState.w) < 0.5;
    float speed = max(P.ws.x, 0.05);                    // style[1].x waterWaveSpeed
    float amp = max(P.ws.y, 0.0);                       // style[1].y waterWaveAmp
    float dist = length(wRel);
    vec2 surfXZ = wRel.xz + cameraPos.xz;               // absolute world XZ at the water surface

    // ---- 1. Exact linear view depths: water surface (gl_FragCoord.z) vs opaque seabed (uDepth1) ----
    float watZ = gl_FragCoord.z;
    float linWat = linearDepth(watZ, near, far);
    float opqZ = textureLod(uDepth1, uv, 0.0).r;
    float linOpq = linearDepth(opqZ, near, far);
    float waterDepth = clamp(linOpq - linWat, 0.0, 64.0);

    // Reconstruct the camera-relative world position of the opaque seabed pixel behind the water.
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 vh = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
    float vhw = abs(vh.w) > 1e-6 ? vh.w : 1.0;
    vec3 vdir = vh.xyz / vhw;
    vec3 vdn = vdir / max(abs(vdir.z), 1e-6);
    vec3 seabedWorldRel = (gbufferModelViewInverse * vec4(vdn * linOpq, 0.0)).xyz;
    vec2 seabedXZ = seabedWorldRel.xz + cameraPos.xz;   // absolute world XZ of the underwater point

    // ---- 2. Multi-octave scrolling animated ripple normal (uNoise.rg, 3 octaves) ----
    float nearFade = sat(26.0 / (6.0 + dist));
    vec2 p1 = surfXZ * (13.0 / 256.0) + vec2(time * 0.033, time * 0.020) * speed;
    vec2 p2 = surfXZ * (34.0 / 256.0) + vec2(-time * 0.052, time * 0.043) * speed + vec2(0.37, 0.61);
    vec2 p3 = surfXZ * (79.0 / 256.0) + vec2(time * 0.092, -time * 0.071) * speed + vec2(0.73, 0.19);
    const float E = 2.0 / 256.0;
    float n1 = textureLod(uNoise, p1, 0.0).g;
    float n1x = textureLod(uNoise, p1 + vec2(E, 0.0), 0.0).g;
    float n1y = textureLod(uNoise, p1 + vec2(0.0, E), 0.0).g;
    vec2 grad = vec2(n1x - n1, n1y - n1) * (0.060 / E);
    float n2 = textureLod(uNoise, p2, 0.0).r;
    float n2x = textureLod(uNoise, p2 + vec2(E, 0.0), 0.0).r;
    float n2y = textureLod(uNoise, p2 + vec2(0.0, E), 0.0).r;
    grad += vec2(n2x - n2, n2y - n2) * (0.034 / E);
    // High-frequency micro ripple comes from the analytic swell terms below (saves 3 taps).

    // Large-scale directional swell (same phase family as Complementary / BSL).
    vec2 d1 = vec2(0.82, 0.57);
    vec2 d2 = vec2(-0.45, 0.89);
    vec2 d3 = vec2(0.31, -0.95);
    grad += d1 * cos(dot(surfXZ, d1) * 0.55 + time * 1.25 * speed) * 0.085;
    grad += d2 * cos(dot(surfXZ, d2) * 1.15 - time * 1.75 * speed + 1.3) * 0.052;
    grad += d3 * cos(dot(surfXZ, d3) * 2.35 + time * 2.45 * speed + 0.4) * 0.028;

    float slope = (amp * 1.15 + 0.055) * (0.30 + 0.70 * nearFade);
    vec3 Nripple = safeNorm(vec3(-grad.x * slope, 1.0, -grad.y * slope), vec3(0.0, 1.0, 0.0));

    // Blend with the geometric derivative normal: horizontal water uses the full
    // ripple normal; near-vertical faces (waterfalls) keep the smooth geometric
    // normal so falling water never sparkles with flat XZ ripples.
    float flatW = smoothstep(0.35, 0.92, Ngeom.y);
    vec3 N = safeNorm(mix(Ngeom, Nripple, flatW), vec3(0.0, 1.0, 0.0));

    // ---- 3. Refracted underwater seabed & kelp from uHdrCopy ----
    vec2 refrOffset = N.xz * min(waterDepth * 0.012, 0.025) * sat(P.ws.y);
    vec2 refractUV = clamp(uv + refrOffset, vec2(0.002), vec2(0.998));
    float refrZ = textureLod(uDepth1, refractUV, 0.0).r;
    // Only trust the offset sample when the opaque surface behind it is deeper than
    // the water surface: foreground cliffs/islands never bleed into the water.
    vec3 underCol;
    if (refrZ > watZ) {
        underCol = textureLod(uHdrCopy, refractUV, 0.0).rgb;
    } else {
        underCol = textureLod(uHdrCopy, uv, 0.0).rgb;
    }

    // ---- 4. Shadow-masked animated Voronoi underwater caustics (uNoise.b, two scrolling scales) ----
    float cOff1 = time * 0.045 * speed;
    vec4 cn1 = textureLod(uNoise, seabedXZ * (24.0 / 256.0) + vec2(cOff1, cOff1 * 0.72), 0.0);
    vec4 cn2 = textureLod(uNoise, seabedXZ * (43.0 / 256.0) + vec2(-cOff1 * 0.65, cOff1 * 0.92) + vec2(0.37, 0.61), 0.0);
    float c1 = cn1.b;
    float c2 = cn2.b;
    float causWeb = max(1.0 - abs(c1 - c2) * 2.3, 0.0);
    causWeb *= causWeb; causWeb *= causWeb; causWeb *= causWeb;     // sharp bright filaments
    float causCell = sat(c1 * 0.65 + c2 * 0.55 - 0.18);
    float caustic = causWeb + causCell * causCell * 0.42;
    caustic *= 0.70 + 0.30 * sin(time * 1.9 + c1 * 11.0 + c2 * 7.0);
    float caustFade = exp(-waterDepth * 0.14);                     // fades with depth
    float caustAmt = caustic * sat(P.ws.z) * caustFade * shadowVis; // style[1].z = waterCaustics
    vec3 causWarm = vec3(1.00, 0.82, 0.46);                        // warm golden sunlight
    vec3 causCool = vec3(0.42, 0.95, 0.92);                        // cyan water refraction
    vec3 causTint = mix(causCool, causWarm, 0.35 + 0.40 * sat(gDay * shadowVis)) * (0.75 + 0.45 * sat(P.sunI));
    underCol += causTint * caustAmt * 0.95;

    // ---- 5. Physically-based Beer-Lambert absorption + in-scatter ----
    // Shallow shore (< 2 blocks) stays crystal clear; deeper water absorbs toward
    // waterShallow (frame[9]) and deepens to waterDeep (frame[10]).
    float clarity = max(frame[9].a, 0.15);                          // waterClarity
    vec3 absCoeff = vec3(0.22, 0.050, 0.030);                       // per-block absorption (R > G > B)
    vec3 transmittance = exp(-waterDepth * absCoeff / clarity);     // seabed transmittance
    float inscatter = 1.0 - exp(-waterDepth * 0.095 / clarity);     // water body fraction
    vec3 scatterCol = mix(P.wShallow, P.wDeep, sat(inscatter * 1.08));
    scatterCol = mix(scatterCol, vec3(luma(scatterCol)) * vec3(0.94, 0.99, 1.06), 0.44);

    float sunLuma = max(luma(P.sunCol), 1e-3);
    vec3 sunCream = mix(P.sunCol / sunLuma, vec3(1.0, 0.97, 0.92), 0.55) * sunLuma;
    vec3 lightCol = mix(P.moonCol * P.moonI, sunCream * P.sunI, gDay);
    float skyMask = pow(sat(v_LightCoord.y), 1.6);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hemi = mix(P.ambGround, P.ambSky, 0.75);
    vec3 ambient = hemi * skyMask * (0.26 + P.ambBoost * 0.26) + P.ambGround * 0.018;
    float blockL = pow(sat(v_LightCoord.x * 1.03), 3.2);
    vec3 torchL = blockL * P.torchCol * (1.8 + P.emissive * 1.4);
    vec3 bodyInscatter = scatterCol * (ambient * 1.15 + lightCol * (0.14 + 0.26 * shadowVis) + torchL * 0.55);
    vec3 body = underCol * transmittance + bodyInscatter * inscatter;

    // ---- 6. Schlick Fresnel (F0 = 0.02) + rich sky/cloud reflection matching deferred.fsh ----
    float F0 = 0.02;
    float NdotV = max(dot(N, V), 0.0);
    float fresnel = F0 + (1.0 - F0) * pow(1.0 - NdotV, 5.0);
    float F = clamp(fresnel * (0.64 + 0.48 * sat(P.ws.w)), 0.025, 0.92);   // style[1].w = waterFresnel

    vec3 R = reflect(-V, N);
    vec3 Rsky = R;
    if (Rsky.y < 0.02) { Rsky.y = 0.02; Rsky = normalize(Rsky); }
    // Underground / cave water (low skylight) must not mirror the open sky.
    float skyAtten = smoothstep(0.04, 0.80, v_LightCoord.y);
    vec3 skyRefl = evalSky(P, Rsky, time, true) * skyAtten * vec3(0.78, 0.82, 0.90);
    // Blend in cool pale horizon haze so open water reads natural pastel gray-blue, not neon blue.
    vec3 hazeTint = srgbToLin(frame[6].rgb) * 0.92 + srgbToLin(frame[2].rgb) * 0.10;
    skyRefl = mix(skyRefl, hazeTint, 0.55);

    // ---- 7. Fast SSR raymarch (int(split.z) steps, max 12) in uDepth1 / uHdrCopy ----
    int ssrSteps = int(clamp(floor(split.z + 0.5), 0.0, 12.0));
    vec3 ssrCol = vec3(0.0);
    float ssrHit = 0.0;
    if (ssrSteps > 0 && R.y > 0.005) {
        float t = 0.45;
        for (int i = 0; i < 12; i++) {
            if (i >= ssrSteps) break;
            float fi = float(i);
            t += 0.55 + fi * (0.34 + 0.03 * fi);
            vec3 pRel = wRel + R * t;
            vec4 vpos = gbufferModelView * vec4(pRel, 1.0);
            vec4 cclip = gbufferProjection * vpos;
            if (cclip.w <= 1e-4) break;
            vec2 suv = cclip.xy / cclip.w * 0.5 + 0.5;
            if (suv.x <= 0.002 || suv.x >= 0.998 || suv.y <= 0.002 || suv.y >= 0.998) continue;
            float rawS = textureLod(uDepth1, suv, 0.0).r;
            if (rawS >= 0.9999) continue;
            float linS = linearDepth(rawS, near, far);
            float diff = cclip.w - linS;                    // > 0: ray passed behind opaque geometry
            float thick = 0.9 + 0.30 * t;
            if (diff > 0.03 && diff < thick && linS > linWat + 0.05) {
                float edge = smoothstep(0.0, 0.06, suv.x) * smoothstep(1.0, 0.94, suv.x)
                           * smoothstep(0.0, 0.06, suv.y) * smoothstep(1.0, 0.94, suv.y);
                ssrCol = textureLod(uHdrCopy, suv, 0.0).rgb * edge;
                ssrHit = edge;
                break;
            }
        }
    }
    vec3 reflCol = mix(skyRefl, ssrCol, sat(ssrHit) * 0.85);
    vec3 waterCol = mix(body, reflCol, F);

    // ---- 8. Sparkling GGX sun / moon specular toward shadowLightDirWorld.xyz ----
    vec3 L = safeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float NdotL = max(dot(N, L), 0.0);
    vec3 specCol = vec3(0.0);
    if (NdotL > 1e-4) {
        vec3 H = safeNorm(L + V, N);
        float NdotH = max(dot(N, H), 0.0);
        float VdotH = max(dot(V, H), 0.0);
        float NdotVs = max(NdotV, 1e-3);
        float rough = mix(0.17, 0.075, sat(P.wReflect));
        float a = rough * rough;
        float a2 = a * a;
        float dd = NdotH * NdotH * (a2 - 1.0) + 1.0;
        float D = a2 / max(PI * dd * dd, 1e-6);
        float k = a * 0.5;
        float Gv = NdotVs / (NdotVs * (1.0 - k) + k);
        float Gl = NdotL / (NdotL * (1.0 - k) + k);
        float f5 = pow(1.0 - VdotH, 5.0);
        vec3 Fs = vec3(F0) + vec3(1.0 - F0) * f5;
        vec3 ggx = Fs * (D * Gv * Gl / max(4.0 * NdotVs * NdotL, 1e-4)) * NdotL;

        // Twinkling micro-facet sparkle field (uNoise.rg at ripple scales).
        float sp1 = textureLod(uNoise, p3 * 2.3 + vec2(time * 0.24, -time * 0.19) * speed, 0.0).r;
        float sp2 = textureLod(uNoise, p2 * 3.1 - vec2(time * 0.13, time * 0.21) * speed, 0.0).g;
        float sparkle = sat(sp1 * 1.55 - 0.32) * sat(sp2 * 1.45 - 0.20);
        float sparkleAmp = (0.18 + 1.10 * sparkle * sparkle + 1.30 * sparkle * sparkle * sparkle) * 0.30;
        vec3 glintTint = mix(P.moonCol * P.moonI + P.ambSky * 0.25, P.sunCol * P.sunI * vec3(1.14, 0.95, 0.72), gDay);
        vec3 pathTint = mix(P.moonCol * P.moonI * 0.85 + P.ambSky * 0.10, P.sunCol * P.sunI * vec3(1.10, 0.86, 0.55), gDay);

        specCol = ggx * sparkleAmp * glintTint * shadowVis;

        // Broad golden sun-glitter path dancing across the ripples toward the light.
        float sunAlign = sat(dot(R, L));
        float pathBroad = pow(sunAlign, 14.0);
        float pathMid = pow(sunAlign, 32.0);
        float pathSharp = pow(sunAlign, 72.0);
        float pathMask = (pathBroad * 0.10 + pathMid * 0.16 + pathSharp * 0.42) * (0.35 + 0.65 * nearFade);
        float pathSparkle = 0.55 + 0.80 * sat(sp1 * 1.6 + sp2 * 0.6 - 0.35);
        float specFade = smoothstep(0.0, 0.08, L.y);
        specCol += pathTint * pathMask * pathSparkle * specFade * sat(NdotL * 3.0 + 0.20) * shadowVis;
    }
    specCol = min(specCol, vec3(12.0));
    waterCol += specCol;

    // ---- 9. Smooth shoreline foam + crisp contact fade with the refracted scene ----
    float edgeFade = smoothstep(0.0, 0.18, waterDepth);
    float foamN = textureLod(uNoise, surfXZ * (58.0 / 256.0) + vec2(time * 0.06, -time * 0.045) * speed, 0.0).g;
    float foamBand = (1.0 - smoothstep(0.03, 0.42, waterDepth)) * smoothstep(0.02, 0.10, waterDepth);
    float foam = foamBand * smoothstep(0.36, 0.80, foamN) * (0.30 + 0.45 * sat(P.ws.z));
    vec3 foamCol = (ambient * 1.2 + lightCol * (0.35 + 0.45 * shadowVis)) * vec3(0.90, 0.96, 1.0);
    waterCol = mix(underCol, waterCol, edgeFade);
    waterCol += foamCol * foam * 0.55;

    return clamp(waterCol, 0.0, 12.0);
}

// ============================================================================
// ICE (12), GLASS / STAINED GLASS (13), SLIME / HONEY (25)
//   Crisp tinted absorption of uHdrCopy + Schlick Fresnel sky reflection +
//   GGX sun/moon highlight + material scatter. Writes alpha = 1.0 (composited).
// ============================================================================
vec3 shadeDielectric(Pack P, uint matId, vec3 wRel, vec3 V, vec3 Ngeom, float shadowVis) {
    float time = gTime;
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(uDepth1, 0));
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    bool overworld = abs(worldState.w) < 0.5;
    vec3 N = Ngeom;

    float skyLight = sat(v_LightCoord.y);
    float blkL = pow(sat(v_LightCoord.x * 1.03), 3.2);
    vec3 lightCol = mix(P.moonCol * P.moonI, P.sunCol * P.sunI, gDay);
    vec3 L = safeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float NdotL = max(dot(N, L), 0.0);
    float skyMask = pow(skyLight, 1.6);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hemi = mix(P.ambGround, P.ambSky, N.y * 0.5 + 0.5);
    vec3 ambient = hemi * skyMask * (0.48 + P.ambBoost * 0.55) + P.ambGround * 0.035;
    vec3 torchL = blkL * P.torchCol * (1.8 + P.emissive * 1.4);
    vec3 direct = lightCol * NdotL * shadowVis;

    // Block texture albedo (sRGB -> linear ONCE) + vanilla lightmap sample.
    vec4 tex = texture(u_BlockTex, v_TexCoord, v_MipBias);
    vec4 lm = texture(u_LightTex, clamp(v_LightCoord, vec2(0.0), vec2(1.0)));
    vec3 albedo = srgbToLin(tex.rgb * v_Color.rgb);
    vec3 tint = clamp(srgbToLin(v_Color.rgb), vec3(0.0), vec3(1.0));

    // Opaque scene behind this translucent surface (tinted absorption + refraction).
    float watZ = gl_FragCoord.z;
    float linWat = linearDepth(watZ, near, far);
    float opqZ = textureLod(uDepth1, uv, 0.0).r;
    float linOpq = linearDepth(opqZ, near, far);
    float thickness = clamp(linOpq - linWat, 0.0, 32.0);
    vec2 refractUV = clamp(uv + N.xz * 0.010, vec2(0.002), vec2(0.998));
    float refrZ = textureLod(uDepth1, refractUV, 0.0).r;
    vec3 underCol = (refrZ > watZ) ? textureLod(uHdrCopy, refractUV, 0.0).rgb : textureLod(uHdrCopy, uv, 0.0).rgb;

    float rough;
    vec3 absorb;
    vec3 scatterTint;
    float scatterAmt;
    float F0;
    if (matId == 12u) {
        // ICE: frosted milky blue-white scatter, soft frosted GGX sheen, crisp Fresnel rim.
        rough = 0.36;
        absorb = vec3(0.075, 0.026, 0.012);
        scatterTint = mix(albedo, vec3(0.54, 0.78, 0.98) * (0.50 + 1.10 * luma(albedo)), 0.45);
        scatterAmt = 0.72;
        F0 = 0.035;
    } else if (matId == 13u) {
        // GLASS / STAINED GLASS: mirror-smooth Fresnel, crisp tinted absorption.
        rough = 0.055;
        absorb = (vec3(1.0) - tint) * 0.26 + vec3(0.014);
        scatterTint = albedo;
        scatterAmt = 0.08;
        F0 = 0.045;
    } else {
        // SLIME / HONEY (25): glossy translucent goo, tinted absorption + soft inner glow.
        rough = 0.105;
        absorb = clamp(vec3(1.0) - albedo * 1.35, vec3(0.02), vec3(0.95)) * 0.22 + vec3(0.012);
        scatterTint = albedo;
        scatterAmt = 0.60;
        F0 = 0.045;
    }

    vec3 transmittance = exp(-thickness * absorb);

    // Schlick Fresnel sky reflection + GGX sun/moon highlight.
    float NdotV = max(dot(N, V), 0.0);
    float fresnel = F0 + (1.0 - F0) * pow(1.0 - NdotV, 5.0);
    float F = clamp(fresnel, 0.02, 0.92);
    vec3 R = reflect(-V, N);
    if (R.y < 0.02) { R.y = 0.02; R = normalize(R); }
    float skyAtten = smoothstep(0.04, 0.80, v_LightCoord.y);
    vec3 reflCol = evalSky(P, R, time, true) * skyAtten;
    vec3 spec = min(evalGGX(N, V, L, rough, vec3(F0)) * lightCol * shadowVis, vec3(10.0));

    vec3 scatterLight = scatterTint * (ambient + direct + torchL + srgbToLin(lm.rgb) * 0.12) * scatterAmt;
    vec3 col = underCol * transmittance * (1.0 - F) + reflCol * F + spec + scatterLight;
    // Crisp grazing-angle sheen.
    col += lightCol * shadowVis * sat(NdotL + 0.35) * pow(1.0 - NdotV, 3.0) * F0 * 1.6;
    return clamp(col, 0.0, 12.0);
}

// ============================================================================
// NETHER / END PORTAL (matId == 14)
//   Vibrant glowing swirling HDR emissive (magenta/violet nether portals,
//   deep indigo/cyan end portals). Writes alpha = 1.0.
// ============================================================================
vec3 shadePortal(Pack P) {
    float time = gTime;
    vec4 pt = texture(u_BlockTex, v_TexCoord, v_MipBias);
    vec3 base = srgbToLin(pt.rgb * v_Color.rgb);

    // Counter-scrolling domain-warped swirl field from uNoise.rg.
    vec2 p = v_TexCoord * 2.6 + vec2(time * 0.05, time * 0.08);
    float w1 = textureLod(uNoise, p * 0.55 + vec2(0.13, 0.57) - vec2(time * 0.060, 0.0), 0.0).g;
    float w2 = textureLod(uNoise, p * 1.35 + vec2(0.41, 0.19) + vec2(w1 * 0.35, time * 0.070), 0.0).g;
    float w3 = textureLod(uNoise, p * 2.75 - vec2(time * 0.110, w2 * 0.25), 0.0).r;
    float swirl = sat(w1 * 0.55 + w2 * 0.35 + w3 * 0.25 - 0.10);
    float core = pow(swirl, 2.2);
    float vein = pow(sat(w2 * 1.4 - 0.25), 3.0);
    float web = pow(sat(1.0 - abs(w1 - w2) * 2.0), 6.0);

    // Nether portal texture is bright magenta swirl; End portal is a dark starfield.
    float lum = luma(pt.rgb);
    float isEnd = 1.0 - smoothstep(0.06, 0.26, lum);
    vec3 netherA = vec3(0.78, 0.14, 1.00);
    vec3 netherB = vec3(1.00, 0.42, 0.86);
    vec3 endA = vec3(0.16, 0.78, 0.95);
    vec3 endB = vec3(0.55, 0.30, 1.00);
    vec3 colA = mix(netherA, endA, isEnd);
    vec3 colB = mix(netherB, endB, isEnd);

    vec3 glow = mix(colA, colB, sat(core * 0.80 + w3 * 0.40));
    vec3 col = base * 1.5 + glow * (0.85 + 2.90 * core + 2.20 * vein) + vec3(1.0, 0.92, 1.0) * core * core * 1.10;
    col += glow * web * 1.60;
    // Gentle brightness pulse + depth-independent emissive floor (emissiveBoost aware).
    col *= 0.90 + 0.10 * sin(time * 2.4 + w1 * 6.0 + v_TexCoord.x * 4.0);
    col += mix(netherA, endA, isEnd) * 0.35;
    col *= 0.85 + 0.25 * max(P.emissive, 0.0);
    return clamp(col, 0.0, 12.0);
}

// ============================================================================
// OTHER TRANSLUCENT MATERIALS
//   Linear diffuse * ambient/sunlight/blocklight, clean straight alpha blend.
// ============================================================================
vec4 shadeOther(Pack P, vec3 Ngeom, float shadowVis) {
    vec4 tex = texture(u_BlockTex, v_TexCoord, v_MipBias);
    vec3 albedo = srgbToLin(tex.rgb * v_Color.rgb);
    vec4 lm = texture(u_LightTex, clamp(v_LightCoord, vec2(0.0), vec2(1.0)));

    float skyLight = sat(v_LightCoord.y);
    float blkL = pow(sat(v_LightCoord.x * 1.03), 3.2);
    vec3 lightCol = mix(P.moonCol * P.moonI, P.sunCol * P.sunI, gDay);
    vec3 L = safeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float NdotL = max(dot(Ngeom, L), 0.0);
    vec3 hemi = mix(P.ambGround, P.ambSky, Ngeom.y * 0.5 + 0.5);
    vec3 ambient = hemi * pow(skyLight, 1.6) * (0.48 + P.ambBoost * 0.55) + P.ambGround * 0.035;
    vec3 direct = lightCol * NdotL * shadowVis * 0.85;
    vec3 torchL = blkL * P.torchCol * (1.8 + P.emissive * 1.4);

    vec3 col = albedo * (ambient + direct + torchL + srgbToLin(lm.rgb) * 0.20);
    float alpha = clamp(tex.a * v_Color.a, 0.0, 1.0);
    return vec4(clamp(col, 0.0, 12.0), alpha);
}

// ============================================================================
// MAIN
// ============================================================================
void main() {
    // ---- 1. EXACT VANILLA PASSTHROUGH: bloodMode off (ctrl.w < 0.5) or slot 0 (ctrl.x < 0.5,
    //         vanilla identity slot, matching deferred.fsh's P.idx < 0.5 vanilla path) ----
    if (ctrl.w < 0.5 || ctrl.x < 0.5) {
        vec4 d = texture(u_BlockTex, v_TexCoord, v_MipBias);
        d.rgb *= v_Color.rgb * v_VanillaLight.rgb;
        d = applyVanillaFog(d, v_FragDist);
        fragColor = d;
        return;
    }

    // ---- 2. BLOODSTREAM v2 PACK PATHS (bloodMode on) ----
    Pack P = loadCur();
    setupLight();
    float time = gTime;

    vec3 wRel = v_WorldRel;
    vec3 worldRay = safeNorm(wRel, vec3(0.0, 0.0, -1.0));
    vec3 V = -worldRay;

    // Derivative face normal, evaluated in uniform control flow (all prims).
    vec3 dpx = dFdx(wRel);
    vec3 dpy = dFdy(wRel);
    vec3 nc = cross(dpx, dpy);
    float nl2 = dot(nc, nc);
    vec3 Ngeom = nl2 > 1e-14 ? nc * inversesqrt(nl2) : vec3(0.0, 1.0, 0.0);
    if (dot(Ngeom, V) < 0.0) Ngeom = -Ngeom;

    // Shared shadow visibility: exact bsDistortShadow + uShadowTex when enabled,
    // analytic skylight fallback otherwise.
    bool overworld = abs(worldState.w) < 0.5;
    float skyLight = sat(v_LightCoord.y);
    float shadowVis;
    if (shadowParams.w > 0.5 && overworld && skyLight > 0.02) {
        shadowVis = waterShadowVis(wRel, Ngeom, skyLight);
    } else {
        shadowVis = smoothstep(0.4, 0.95, skyLight);
    }

    uint matId = v_MatId;

    if (matId == 1u) {
        // WATER: already composited over the refracted uHdrCopy opaque scene.
        vec3 waterCol = shadeWater(P, wRel, V, Ngeom, shadowVis);
        fragColor = vec4(clamp(waterCol, 0.0, 12.0), 1.0);
        return;
    }
    if (matId == 12u || matId == 13u || matId == 25u) {
        // ICE / GLASS / SLIME-HONEY: already composited over uHdrCopy.
        vec3 col = shadeDielectric(P, matId, wRel, V, Ngeom, shadowVis);
        fragColor = vec4(clamp(col, 0.0, 12.0), 1.0);
        return;
    }
    if (matId == 14u) {
        // NETHER / END PORTAL: vibrant glowing swirling HDR emissive.
        vec3 col = shadePortal(P);
        fragColor = vec4(clamp(col, 0.0, 12.0), 1.0);
        return;
    }

    // OTHER TRANSLUCENT: linear diffuse * ambient/sunlight, clean alpha blend.
    fragColor = shadeOther(P, Ngeom, shadowVis);
}
