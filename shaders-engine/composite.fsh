#version 410 core
// ============================================================================
// Bloodstream - composite.fsh (lean, cinematic, Apple M4 / GLSL 410 Core)
//   Reads Minecraft main color (sRGB) + main depth DIRECTLY (zero copy) and writes
//   linear HDR + rawDepth alpha into hdrFbo (RGBA16F).
//   * Sky: az-aware golden/blue gradient, sun disk + halo (acos-free), single
//     star layer + aurora at night, 4 lightweight cloud styles, Nether & End moods.
//   * Terrain: depth-reconstructed world normal, hemisphere ambient + warm
//     sun/moon directional light, emissive lift, crisp linear block detail.
//   * Water: single-pass detector (pulse & up) with smooth ripples from uNoise,
//     Schlick Fresnel sky/cloud reflection, turquoise scattering, GGX glint.
//   * Atmosphere: height/valley fog + sun inscatter, analytic sun glow shafts.
//   * 6 transition masks + split-screen A/B; slot 0 = exact raw sRGB passthrough.
// ============================================================================

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uColor;
uniform sampler2D uDepth;
uniform sampler2D uOpaqueColor;
uniform sampler2D uOpaqueDepth;
uniform sampler2D uBloom;
uniform sampler2D uNoise;
uniform sampler2D uGradeAtlas;
uniform sampler2D uTodAtlas;

uniform mat4 uInvProj;
uniform mat4 uInvView;
uniform mat4 uProj;
uniform mat4 uView;

uniform vec4 uScreen;
uniform vec4 uCamera;
uniform vec4 uWorld;
uniform vec4 uSunDir;
uniform vec4 uSunScreen;
uniform vec4 uClip;
uniform vec4 uCtrl;
uniform vec4 uSplit;
uniform vec4 uTrans;
uniform vec4 uTransRim;
uniform vec4 uFx;

uniform vec4 uFrame[16];
uniform vec4 uPrevFrame[16];
uniform vec4 uStyle[4];
uniform vec4 uPrevStyle[4];

const float PI = 3.14159265358979;
const float HDR_MAX = 12.0;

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
    vec4 fb;
    vec4 grad;
    vec4 cs;
    vec4 ws;
    vec4 ss;
    vec4 ms;
};

Pack P;
vec3 gSunDir;
vec3 gLightDir;
vec3 gLightCol;
vec3 gSunRad;
vec3 gMoonRad;
float gDay;
int gProfile;
float gTime;

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 srgbToLin(vec3 c) {
    c = max(c, vec3(0.0));
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}
vec2 safeNorm2(vec2 v, vec2 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}
float linearDepth(float d, float n, float f) {
    return (n * f) / max(f - d * (f - n), 1e-4);
}
vec3 viewPoint(vec2 ndc, float lin) {
    vec4 h = uInvProj * vec4(ndc, 1.0, 1.0);
    float w = abs(h.w) > 1e-6 ? h.w : 1.0;
    vec3 d = h.xyz / w;
    float z = abs(d.z) > 1e-6 ? d.z : -1.0;
    return d * (lin / (-z));
}
vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

// Palette rows are already linear (converted once per frame on the CPU).
Pack loadCur() {
    Pack p;
    p.idx = uCtrl.x;
    p.sunCol = uFrame[0].rgb;   p.sunI = uFrame[0].a;
    p.moonCol = uFrame[1].rgb;  p.moonI = uFrame[1].a;
    p.ambSky = uFrame[2].rgb;   p.ambBoost = uFrame[2].a;
    p.ambGround = uFrame[3].rgb; p.shadowStr = uFrame[3].a;
    p.skyZen = uFrame[4].rgb;   p.starI = uFrame[4].a;
    p.skyHor = uFrame[5].rgb;   p.fogDens = uFrame[5].a;
    p.fogCol = uFrame[6].rgb;   p.fogStart = uFrame[6].a;
    p.cloudLit = uFrame[7].rgb; p.cloudCov = uFrame[7].a;
    p.cloudShad = uFrame[8].rgb; p.cloudH = uFrame[8].a;
    p.wShallow = uFrame[9].rgb; p.wClarity = uFrame[9].a;
    p.wDeep = uFrame[10].rgb;   p.wReflect = uFrame[10].a;
    p.torchCol = uFrame[11].rgb; p.emissive = uFrame[11].a;
    p.shadowTint = uFrame[12].rgb; p.aoStr = uFrame[12].a;
    p.aurora = uFrame[13].rgb;  p.auroraI = uFrame[13].a;
    p.fb = uFrame[14];
    p.grad = uFrame[15];
    p.cs = uStyle[0];
    p.ws = uStyle[1];
    p.ss = uStyle[2];
    p.ms = uStyle[3];
    return p;
}
Pack loadPrev() {
    Pack p;
    p.idx = uCtrl.y;
    p.sunCol = uPrevFrame[0].rgb;   p.sunI = uPrevFrame[0].a;
    p.moonCol = uPrevFrame[1].rgb;  p.moonI = uPrevFrame[1].a;
    p.ambSky = uPrevFrame[2].rgb;   p.ambBoost = uPrevFrame[2].a;
    p.ambGround = uPrevFrame[3].rgb; p.shadowStr = uPrevFrame[3].a;
    p.skyZen = uPrevFrame[4].rgb;   p.starI = uPrevFrame[4].a;
    p.skyHor = uPrevFrame[5].rgb;   p.fogDens = uPrevFrame[5].a;
    p.fogCol = uPrevFrame[6].rgb;   p.fogStart = uPrevFrame[6].a;
    p.cloudLit = uPrevFrame[7].rgb; p.cloudCov = uPrevFrame[7].a;
    p.cloudShad = uPrevFrame[8].rgb; p.cloudH = uPrevFrame[8].a;
    p.wShallow = uPrevFrame[9].rgb; p.wClarity = uPrevFrame[9].a;
    p.wDeep = uPrevFrame[10].rgb;   p.wReflect = uPrevFrame[10].a;
    p.torchCol = uPrevFrame[11].rgb; p.emissive = uPrevFrame[11].a;
    p.shadowTint = uPrevFrame[12].rgb; p.aoStr = uPrevFrame[12].a;
    p.aurora = uPrevFrame[13].rgb;  p.auroraI = uPrevFrame[13].a;
    p.fb = uPrevFrame[14];
    p.grad = uPrevFrame[15];
    p.cs = uPrevStyle[0];
    p.ws = uPrevStyle[1];
    p.ss = uPrevStyle[2];
    p.ms = uPrevStyle[3];
    return p;
}

void setupLight() {
    gSunDir = safeNorm(uSunDir.xyz, vec3(0.0, 0.8, 0.6));
    gDay = smoothstep(-0.06, 0.08, gSunDir.y);
    gLightDir = gSunDir.y >= 0.0 ? gSunDir : -gSunDir;
    gSunRad = P.sunCol * P.sunI;
    gMoonRad = P.moonCol * P.moonI;
    gLightCol = mix(gMoonRad, gSunRad, gDay);
    gTime = uCamera.w;
}

// ============================================================================
// SKY
// ============================================================================
vec4 cloudsOverworld(vec3 rd, float time, bool refl) {
    int style = int(clamp(floor(P.cs.x + 0.5), 0.0, 4.0));
    if (style <= 0) return vec4(0.0);
    if (rd.y < 0.004) return vec4(0.0);
    float alt = P.cloudH - uCamera.y;
    if (alt < 3.0) return vec4(0.0);
    float t = min(alt / max(rd.y, 0.012), 6500.0);
    const float W = 1536.0;
    vec2 wx = mod(uCamera.xz, W) + rd.xz * t;
    // Smooth perspective horizon fade so clouds never alias into a sharp stripe near the horizon.
    float horizonFade = smoothstep(0.006, 0.30, rd.y);
    float distFade = exp(-t * 0.00072);
    float fade = horizonFade * distFade;
    if (fade < 0.002) return vec4(0.0);
    float density = sat(P.cs.z);
    float cov = sat(P.cloudCov);
    vec3 litBase = P.cloudLit;
    vec3 shdBase = P.cloudShad;
    float fdot = sat(dot(rd, gLightDir));
    float fdot2 = fdot * fdot;
    float fdot4 = fdot2 * fdot2;
    vec2 sunXZ = gLightDir.xz;
    float sl = length(sunXZ);
    vec2 sunH = sl > 1e-3 ? sunXZ / sl : vec2(0.3, 0.95);
    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    float sunAz = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float sunAz2 = sunAz * sunAz;
    float sunSide = sat(sunAz2 * sunAz2 + 0.15 * sunAz2);
    float dayUp = smoothstep(-0.10, 0.06, gSunDir.y);
    // Warm golden underside near the sun, cool slate shadow away from it.
    vec3 litC = mix(litBase * 0.86, litBase * vec3(1.12, 0.93, 0.70) + gSunRad * vec3(0.10, 0.065, 0.025), 0.35 + 0.40 * sunSide * dayUp);
    vec3 shdC = mix(shdBase * 0.56, shdBase * vec3(0.72, 0.79, 1.02), 0.45);
    vec3 warmUnder = gSunRad * vec3(1.15, 0.80, 0.42) * (0.20 + 0.55 * sunSide) * dayUp;
    vec3 outCol = vec3(0.0);
    float outA = 0.0;

    if (style == 1) {
        // Blocky extruded storybook cells with soft anti-aliased edges.
        vec2 cellW = wx * (1.0 / 12.0) + vec2(time * P.cs.y * 0.010, time * P.cs.y * 0.0035);
        vec2 cell = floor(cellW);
        float kf = 9.0 / 128.0;
        float field = textureLod(uNoise, cell * kf + 0.13, 0.0).g;
        float thr = 0.98 - cov * 0.82;
        float sf = 0.018 + sat(P.cs.w) * 0.075;
        float pres = smoothstep(thr - sf, thr + sf, field);
        vec2 sStep = sign(gLightDir.xz + vec2(1e-3, 2e-3));
        float fS = textureLod(uNoise, (cell + sStep) * kf + 0.13, 0.0).g;
        float fS2 = textureLod(uNoise, (cell + sStep * 2.0) * kf + 0.13, 0.0).g;
        float sideLit = sat(0.30 + (field - fS) * 3.1 + (field - fS2) * 1.4);
        float fx2 = cellW.x - cell.x;
        float fy2 = cellW.y - cell.y;
        float border = min(min(fx2, 1.0 - fx2), min(fy2, 1.0 - fy2));
        float bevel = 1.0 - smoothstep(0.0, 0.10, border);
        vec3 c = mix(shdC * 0.94, litC * 1.16 + gSunRad * 0.06 * sunSide, sideLit);
        c *= 1.0 - bevel * 0.15;
        c += warmUnder * (1.0 - sideLit) * pres * 0.55;
        c += gSunRad * fdot2 * pres * (1.0 - bevel) * 0.12 * dayUp;
        outCol = c;
        outA = pres * mix(0.66, 0.94, density);
    } else if (style == 2) {
        // Wispy cirrus streaks with golden filaments.
        vec2 p = wx * (23.0 / W);
        vec2 q = mat2(0.88, 0.48, -0.48, 0.88) * p + vec2(time * P.cs.y * 0.009, time * P.cs.y * 0.0028);
        float n1 = textureLod(uNoise, vec2(q.x * 0.70, q.y * 3.1) + 0.11, 0.0).g;
        float n2 = textureLod(uNoise, vec2(q.x * 1.85 + 0.37, q.y * 7.2), 0.0).g;
        float n3 = textureLod(uNoise, vec2(q.x * 3.6 + 0.19, q.y * 13.0), 0.0).r;
        float base = n1 * 0.60 + n2 * 0.28 + n3 * 0.12;
        float thr = 0.96 - cov * 0.84;
        float d = smoothstep(thr, thr + 0.05 + sat(P.cs.w) * 0.28, base);
        float fil = n2 * 1.25 - 0.20; fil = fil * fil;
        float lit = sat(0.26 + base * 1.02 + fdot2 * 0.24 + sunSide * 0.16);
        vec3 c = mix(shdC * 0.86, litC * 1.14, lit);
        c += warmUnder * (1.0 - lit) * d * 0.55 + gSunRad * fdot4 * d * 0.22 * dayUp;
        outCol = c;
        outA = sat(d * 0.94) * (0.50 + 0.42 * fil) * mix(0.55, 0.92, density);
    } else if (style == 3) {
        // Puffy cumulus with glowing silver-gold lining and soft slate bellies.
        vec2 p = wx * (17.0 / W) + vec2(time * P.cs.y * 0.0048, time * P.cs.y * 0.0019);
        float base = textureLod(uNoise, p, 0.0).g;
        float thr = 0.97 - cov * 0.84;
        float sf = 0.05 + sat(P.cs.w) * 0.30;
        float d = smoothstep(thr - sf * 0.45, thr + sf, base);
        float det = textureLod(uNoise, p * 4.3 + vec2(0.7, 0.3), 0.0).g;
        float det2 = textureLod(uNoise, p * 9.1 + vec2(0.2, 0.6), 0.0).r;
        d = sat(d * (0.78 + 0.44 * det + 0.12 * det2));
        float towardSun = textureLod(uNoise, p + sunH * 0.085, 0.0).g;
        float towardSun2 = textureLod(uNoise, p + sunH * 0.18, 0.0).g;
        float lit = sat(0.48 + (base - towardSun) * 3.6 + (base - towardSun2) * 1.8);
        float thick = smoothstep(0.18, 0.82, d);
        vec3 c = mix(shdC * 0.88, litC * 1.16, lit);
        c *= 1.0 - thick * 0.26 * sat(0.75 - lit * 0.5);
        c += warmUnder * thick * (1.0 - lit) * 0.80;
        float fwd3 = fdot2 * fdot2 * fdot * sat(gSunDir.y + 0.25);
        c += (gSunRad * 0.55 + litC * 0.18) * fwd3 * ((1.0 - thick) * d) * 1.8;
        c += litC * 0.12 * sunSide * d * (1.0 - thick) * 0.8;
        outCol = c;
        outA = sat(d * 1.25) * mix(0.70, 0.98, density);
    } else {
        // Layered dramatic decks (2 parallax layers, warm lit rims, cool slate shadows).
        vec3 acc = vec3(0.0);
        float transA = 1.0;
        float thrBase = 0.98 - cov * 0.80;
        float sf = 0.07 + sat(P.cs.w) * 0.25;
        for (int li = 0; li < 2; li++) {
            float fl = float(li);
            vec2 p = wx * ((13.0 + fl * 11.0) / W) + vec2(0.37 * fl + 0.11, 0.61 * fl + 0.27);
            p += vec2(time * P.cs.y * 0.0042, time * P.cs.y * 0.0014);
            float n = textureLod(uNoise, p, 0.0).g;
            float nD = textureLod(uNoise, p * 3.3 + vec2(0.27, 0.51), 0.0).g;
            n = n * 0.82 + nD * 0.18;
            float thr = thrBase - fl * 0.03;
            float d = smoothstep(thr - sf * 0.45, thr + sf, n);
            float lit = sat((n - thr) * 2.5 + 0.44 - fl * 0.04 + sunSide * 0.10);
            float rimE = d * (1.0 - d) * 4.0;
            vec3 c = mix(shdC * (0.84 - fl * 0.05), litC * (1.10 - fl * 0.04), lit);
            c += warmUnder * (1.0 - lit) * d * (0.35 + fl * 0.15);
            c += gSunRad * fdot * rimE * 0.36;
            c += litC * rimE * 0.10 * sunSide;
            float a = sat(d * 0.92) * mix(0.70, 0.95, density) * (1.0 - fl * 0.05);
            acc += c * a * transA;
            transA *= 1.0 - a;
        }
        outCol = acc / max(1.0 - transA, 0.08);
        outA = 1.0 - transA;
    }
    return vec4(outCol, sat(outA) * fade);
}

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
    vec2 off = (vec2(r1.r, r1.a) - 0.5) * 0.72;
    float d = length(f - off);
    float s = smoothstep(size, 0.0, d);
    float tw = 0.62 + 0.38 * sin(time * (1.2 + r1.r * 3.2) + r1.b * 43.0);
    return vec3(0.75, 0.86, 1.0) * (exists * s * tw * (0.45 + 0.55 * r1.g));
}

vec3 auroraLayer(vec3 rd, float time) {
    float up = rd.y;
    vec2 ap = rd.xz / (up + 0.16) * 0.62;
    float drift = time * 0.035;
    float n1 = textureLod(uNoise, ap * vec2(0.21, 0.13) + vec2(drift, 0.0), 0.0).g;
    float n2 = textureLod(uNoise, ap * vec2(0.43, 0.27) + vec2(-drift * 0.6, 0.37), 0.0).g;
    float wob = sin(ap.y * 1.6 + time * 0.17 + n1 * 4.0);
    float w = ap.x * 2.4 + n1 * 5.5 + wob * 0.55;
    float b1 = sat(sin(w + time * 0.11)); b1 = b1 * b1; b1 *= b1; b1 *= b1; b1 *= b1;
    float b2 = sat(sin(w * 1.71 + 2.1 + n2 * 2.8 - time * 0.07)); b2 *= b2; b2 *= b2; b2 *= b2;
    float curtain = b1 + b2 * 0.7;
    float vert = exp(-abs(up - 0.40) * 5.4) * smoothstep(0.05, 0.24, up);
    float streak = textureLod(uNoise, vec2(ap.x * 0.37 + n2 * 0.25, up * 0.22 + time * 0.02), 0.0).g;
    vec3 aA = P.aurora;
    vec3 aB = mix(aA, vec3(0.42, 0.30, 1.0) * (0.55 + 1.3 * luma(aA)), 0.62);
    vec3 c = mix(aA, aB, sat(sin(w * 0.63 + n2 * 3.1) * 0.5 + 0.5));
    return c * min(curtain, 1.6) * vert * (0.42 + 1.05 * streak) * 1.55;
}

vec3 overworldSky(vec3 rd, float time, bool refl) {
    float up = rd.y;
    float h = sat(up);
    float g1 = 1.0 - h;
    float grad = g1 * g1 * g1 * sqrt(g1); // (1-h)^3.5
    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    vec2 sunH = normalize(gSunDir.xz + vec2(1e-4, 2e-4));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az;
    float az4 = az2 * az2;
    float az8 = az4 * az4;
    // Deep, rich zenith and a sun-kissed warm horizon.
    vec3 zen = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.12;
    vec3 coolHor = mix(zen * 1.62, P.fogCol * 0.40, 0.10);
    vec3 warmHor = P.skyHor * vec3(0.62, 0.37, 0.16);
    float sunUp = smoothstep(-0.14, 0.02, gSunDir.y);
    float warmAz = az4 * az * (0.30 + 0.70 * exp(-abs(up) * 2.4)) + 0.12 * az2;
    vec3 hor = mix(coolHor, warmHor, sat(warmAz));
    float hGlow = az8 * exp(-abs(up) * 4.2) * sunUp;
    hor += (gSunRad * vec3(1.08, 0.82, 0.50) * 0.16 + P.skyHor * 0.10) * hGlow;
    vec3 sky = mix(zen, hor, grad);
    float haze = exp(-abs(up) * 10.0);
    sky = mix(sky, mix(hor * 0.76, P.fogCol * 0.34, 0.18), haze * 0.34);
    if (up < 0.0) sky = mix(sky, P.fogCol * 0.34 + P.ambGround * 0.10, sat(-up * 5.0));

    float night = smoothstep(0.10, -0.12, gSunDir.y);
    float starVis = sat(P.starI) * night;
    if (starVis > 0.01 && up > 0.02) {
        float hfade = smoothstep(0.02, 0.22, up);
        if (!refl) sky += starLayer(rd, time, 37.0, 0.060, 0.085) * starVis * hfade * 2.5;
        if (P.auroraI > 0.004) sky += auroraLayer(rd, time) * (P.auroraI * starVis * hfade * 1.45);
    }

    // Crisp luminous glowing sun orb + wide warm Mie scattering halo.
    if (sunUp > 0.001) {
        float cosS = dot(rd, gSunDir);
        if (cosS > 0.0) {
            float sz = max(P.ss.x, 0.25);
            float rDisk = 0.027 * sz;
            float r2 = rDisk * rDisk;
            float ang2 = max(1.0 - cosS, 0.0) * 2.0;
            float disk = 1.0 - smoothstep(r2 * 0.72, r2 * 1.42, ang2);
            float limb = mix(0.62, 1.0, sat(sqrt(ang2) / max(rDisk, 1e-4)));
            float cpt = max(P.ss.y, 0.0);
            float cs = sat(cosS);
            float cs2 = cs * cs;
            float cs4 = cs2 * cs2;
            float cs8 = cs4 * cs4;
            float cs16 = cs8 * cs8;
            float cs32 = cs16 * cs16;
            float cs64 = cs32 * cs32;
            float haloWide = cs8 * 0.20 + cs16 * 0.26 + cs32 * 0.30;
            float haloTight = cs64 * 0.85 + cs32 * cs16 * 0.55;
            float halo = (haloWide * (0.75 + 0.85 * cpt) + haloTight * (0.45 + 0.45 * cpt));
            halo *= 0.55 + 0.45 * exp(-abs(gSunDir.y) * 3.0);
            vec3 coreCol = mix(gSunRad, vec3(1.0, 0.95, 0.82) * (max(max(gSunRad.r, gSunRad.g), gSunRad.b) * 1.25 + 0.35), 0.5);
            vec3 sunAdd = gSunRad * (disk * limb * 4.6) * sunUp + coreCol * (disk * limb * 6.5 + halo * 1.15) * sunUp;
            if (refl) sunAdd *= 0.88;
            sky += sunAdd;
        }
    }

    // Crisp moon disk + cool luminous halo (night only).
    float moonUp = smoothstep(-0.06, 0.06, -gSunDir.y);
    if (moonUp > 0.001) {
        float cosM = dot(rd, -gSunDir);
        float cm = sat(cosM);
        if (cm > 0.30) {
            float sz = max(P.ss.x, 0.25);
            float rM = 0.036 * (0.85 + 0.15 * sz);
            float r2M = rM * rM;
            float ang2M = max(1.0 - cosM, 0.0) * 2.0;
            float mDisk = 1.0 - smoothstep(r2M * 0.72, r2M * 1.28, ang2M);
            float mCorona = 1.0 - smoothstep(0.0, r2M * 6.0, ang2M);
            float cm2 = cm * cm;
            float cm3 = cm2 * cm;
            float cm4 = cm2 * cm2;
            float cm8 = cm4 * cm4;
            float cm16 = cm8 * cm8;
            float mHalo = cm8 * cm3 * 0.20 + cm16 * 0.42 + cm4 * cm4 * cm3 * 0.15;
            vec3 moonCol = mix(gMoonRad, vec3(0.86, 0.92, 1.0) * (max(max(gMoonRad.r, gMoonRad.g), gMoonRad.b) + 0.25), 0.45);
            sky += moonCol * (mDisk * 3.4 + mCorona * 0.40 + mHalo * 1.05) * moonUp;
            sky += gMoonRad * (mDisk * 2.0 + mHalo * 0.75) * moonUp;
            sky += P.ambSky * cm8 * 0.20 * moonUp;
        }
    }

    vec4 cl = cloudsOverworld(rd, time, refl);
    return mix(sky, cl.rgb, sat(cl.a));
}

vec3 netherSky(vec3 rd, float time) {
    vec3 fog = P.fogCol;
    vec3 hot = P.torchCol * (0.55 + 0.45 * sat(P.sunI));
    float band = exp(-abs(rd.y) * 2.6);
    vec3 col = mix(fog * 0.40, fog * 1.10 + hot * 0.10, band) + P.ambSky * 0.20;
    vec2 p = rd.xz / (abs(rd.y) + 0.38) * 0.85 + vec2(time * 0.011, time * 0.008);
    float n1 = textureLod(uNoise, p * 0.55, 0.0).g;
    float n2 = textureLod(uNoise, p * 1.55 + vec2(0.31, 0.27), 0.0).g;
    float ember = sat(n1 * 1.3 - 0.28); ember = ember * ember * (0.62 + 0.38 * sin(time * 0.8 + n2 * 9.0));
    col += hot * ember * (0.28 + 0.5 * exp(-abs(rd.y - 0.08) * 2.6)) * 0.9;
    return col;
}

vec3 endSky(vec3 rd, float time) {
    vec3 glow = P.ambSky * 0.65 + P.aurora * 0.55 + P.skyHor * 0.30;
    float gl = luma(glow) + 0.05;
    vec3 nebA = mix(glow, vec3(0.52, 0.30, 1.0) * gl * 1.25, 0.55);
    vec3 nebB = mix(P.skyHor * 1.4 + P.skyZen, vec3(0.95, 0.42, 0.85) * gl, 0.55);
    float y = rd.y;
    vec3 col = P.skyZen * (0.70 + 0.55 * sat(y * 0.5 + 0.5));
    vec2 p = rd.xz / (abs(y) + 0.65) * 2.3;
    float w1 = textureLod(uNoise, p * 0.31 + vec2(time * 0.004, 0.21), 0.0).g;
    float w2 = textureLod(uNoise, p * 0.67 + vec2(0.53, -time * 0.003) + w1 * 0.22, 0.0).g;
    float na = sat(w1 * 0.72 + w2 * 0.55 - 0.20); na = na * na * 1.8;
    float nb = sat(w2 * 1.32 - 0.36); nb = nb * nb * 1.4;
    col += nebA * na * 0.78 + nebB * nb * 0.52;
    col += nebA * (w1 * w2) * 0.42;
    if (y < 0.0) col = mix(col, P.fogCol * 0.7 + P.skyZen, sat(-y * 3.0));
    return col;
}

vec3 evalSky(vec3 rd, float time, bool refl) {
    rd = safeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (uWorld.w < -0.5) return netherSky(rd, time);
    if (uWorld.w > 0.5) return endSky(rd, time);
    return overworldSky(rd, time, refl);
}

// ============================================================================
// TERRAIN NORMAL
// ============================================================================
vec3 reconstructWorldNormal(vec2 uv, ivec2 ip, float linC, vec3 viewPos) {
    float near = max(uClip.x, 0.01);
    float far = max(uClip.y, near + 1.0);
    vec2 maxF = max(uScreen.xy - 1.0, vec2(0.0));
    ivec2 maxIp = ivec2(maxF);
    ivec2 pL = clamp(ip + ivec2(-1, 0), ivec2(0), maxIp);
    ivec2 pR = clamp(ip + ivec2(1, 0), ivec2(0), maxIp);
    ivec2 pD = clamp(ip + ivec2(0, -1), ivec2(0), maxIp);
    ivec2 pU = clamp(ip + ivec2(0, 1), ivec2(0), maxIp);
    float lL = linearDepth(texelFetch(uDepth, pL, 0).r, near, far);
    float lR = linearDepth(texelFetch(uDepth, pR, 0).r, near, far);
    float lD = linearDepth(texelFetch(uDepth, pD, 0).r, near, far);
    float lU = linearDepth(texelFetch(uDepth, pU, 0).r, near, far);
    float tol = max(linC * 0.06, 0.015);
    bool useR = abs(lR - linC) <= abs(lL - linC);
    bool useU = abs(lU - linC) <= abs(lD - linC);
    float lx = useR ? lR : lL;
    float ly = useU ? lU : lD;
    if (lx < linC - tol) lx = linC;
    if (ly < linC - tol) ly = linC;
    lx = min(lx, linC * 4.0 + 2.0);
    ly = min(ly, linC * 4.0 + 2.0);
    vec2 texel = 1.0 / max(vec2(textureSize(uColor, 0)), vec2(1.0));
    vec2 ndc = uv * 2.0 - 1.0;
    vec3 vx = viewPoint(ndc + vec2(useR ? texel.x : -texel.x, 0.0) * 2.0, lx) - viewPos;
    vec3 vy = viewPoint(ndc + vec2(0.0, useU ? texel.y : -texel.y) * 2.0, ly) - viewPos;
    vec3 nv = cross(vx, vy);
    float nl2 = dot(nv, nv);
    vec3 fallback = safeNorm(-viewPos, vec3(0.0, 0.0, 1.0));
    if (nl2 < 1e-12) nv = fallback; else nv *= inversesqrt(nl2);
    if (dot(nv, -viewPos) < 0.0) nv = -nv;
    return safeNorm(mat3(uInvView) * nv, vec3(0.0, 1.0, 0.0));
}

// ============================================================================
// WATER (single-pass, linear HDR)
// ============================================================================
vec3 skyReflectFast(vec3 R, float time) {
    float rup = sat(R.y);
    float g1 = 1.0 - rup;
    float grad = g1 * g1 * g1 * sqrt(g1);
    vec2 rdH = normalize(R.xz + vec2(1e-4, 2e-4));
    vec2 sunH = normalize(gSunDir.xz + vec2(1e-4, 2e-4));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az;
    float az4 = az2 * az2;
    vec3 zen = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.14;
    vec3 coolHor = mix(zen * 1.62, P.fogCol * 0.40, 0.10);
    vec3 warmHor = P.skyHor * vec3(0.62, 0.37, 0.16);
    float warmAz = az4 * az * (0.30 + 0.70 * exp(-abs(R.y) * 2.4)) + 0.12 * az2;
    vec3 hor = mix(coolHor, warmHor, sat(warmAz));
    vec3 sky = mix(zen, hor, grad);
    if (P.cloudCov > 0.02 && P.cloudH > uCamera.y + 2.0 && R.y > 0.025) {
        // Reflect procedural cloud field with matching lit/shade colors.
        float t = min((P.cloudH - uCamera.y) / max(R.y, 0.035), 4200.0);
        vec2 wx = mod(uCamera.xz + R.xz * t, 1536.0);
        vec2 cp = wx * (15.0 / 1536.0) + vec2(time * P.cs.y * 0.0035, 0.0);
        float cn = textureLod(uNoise, cp, 0.0).g;
        float cn2 = textureLod(uNoise, cp * 3.7 + vec2(0.31, 0.57), 0.0).g;
        cn = cn * 0.78 + cn2 * 0.22;
        float thr = 0.98 - sat(P.cloudCov) * 0.84;
        float cl = smoothstep(thr - 0.04, thr + 0.18, cn) * smoothstep(0.02, 0.20, R.y) * exp(-t * 0.00075);
        float sunSide = az4 + 0.15 * az2;
        vec3 ccol = mix(P.cloudShad * 0.62, P.cloudLit * 0.82 + gSunRad * 0.05, sat(0.55 + sunSide * 0.35));
        sky = mix(sky, ccol, sat(cl * 0.76));
    }
    float cosR = sat(dot(R, gSunDir));
    float cr2 = cosR * cosR;
    float cr4 = cr2 * cr2;
    float cr8 = cr4 * cr4;
    float cr16 = cr8 * cr8;
    float cr32 = cr16 * cr16;
    sky += gSunRad * (cr32 * 1.6 + cr16 * 0.42 + cr8 * cr4 * 0.22) * smoothstep(-0.10, 0.02, gSunDir.y);
    float hz = exp(-abs(R.y) * 7.0);
    sky = mix(sky, hor * 0.85 + gSunRad * 0.05 * cr4, hz * 0.25);
    return sky;
}

vec3 shadeWaterFast(float linDepth, vec3 wRel, vec3 worldRay, vec3 Ngeom, vec3 behindLin, bool hasOpaque) {
    float time = gTime;
    float dist = length(wRel);
    vec2 wp = mod(uCamera.xz + wRel.xz, 256.0);
    float speed = max(P.ws.x, 0.05);
    float amp = max(P.ws.y, 0.0);

    // ---- multi-octave animated wave height gradient ----
    vec2 p1 = wp * (13.0 / 256.0) + vec2(time * 0.033, time * 0.020) * speed;
    vec2 p2 = wp * (34.0 / 256.0) + vec2(-time * 0.052, time * 0.043) * speed + vec2(0.37, 0.61);
    vec2 p3 = wp * (79.0 / 256.0) + vec2(time * 0.092, -time * 0.071) * speed + vec2(0.73, 0.19);
    float e = 0.008;
    float n1 = textureLod(uNoise, p1, 0.0).g;
    float n1x = textureLod(uNoise, p1 + vec2(e, 0.0), 0.0).g;
    float n1y = textureLod(uNoise, p1 + vec2(0.0, e), 0.0).g;
    vec2 grad = vec2(n1x - n1, n1y - n1) * (0.060 / e);
    float n2 = textureLod(uNoise, p2, 0.0).r;
    float n2x = textureLod(uNoise, p2 + vec2(e, 0.0), 0.0).r;
    float n2y = textureLod(uNoise, p2 + vec2(0.0, e), 0.0).r;
    grad += vec2(n2x - n2, n2y - n2) * (0.034 / e);
    float n3 = textureLod(uNoise, p3, 0.0).b;
    float n3x = textureLod(uNoise, p3 + vec2(e, 0.0), 0.0).b;
    float n3y = textureLod(uNoise, p3 + vec2(0.0, e), 0.0).b;
    grad += vec2(n3x - n3, n3y - n3) * (0.017 / e);
    vec2 d1 = vec2(0.82, 0.57);
    vec2 d2 = vec2(-0.45, 0.89);
    vec2 d3 = vec2(0.31, -0.95);
    grad += d1 * cos(dot(wp, d1) * 0.55 + time * 1.25 * speed) * 0.100;
    grad += d2 * cos(dot(wp, d2) * 1.15 - time * 1.75 * speed + 1.3) * 0.060;
    grad += d3 * cos(dot(wp, d3) * 2.35 + time * 2.45 * speed + 0.4) * 0.032;

    float nearFade = sat(26.0 / (6.0 + dist));
    float slope = (amp * 1.15 + 0.055) * (0.30 + 0.70 * nearFade);
    vec3 Nbase = safeNorm(mix(Ngeom, vec3(0.0, 1.0, 0.0), 0.78), vec3(0.0, 1.0, 0.0));
    vec3 Nw = safeNorm(vec3(Nbase.x - grad.x * slope, 1.0, Nbase.z - grad.y * slope), vec3(0.0, 1.0, 0.0));

    vec3 V = -worldRay;
    float NdotV = sat(dot(Nw, V));
    float nv = 1.0 - NdotV;
    float nv2 = nv * nv;
    float nv5 = nv2 * nv2 * nv;
    // Crisp Schlick Fresnel (F0 = 0.02) modulated by pack optics.
    float F = (0.02 + 0.98 * nv5) * max(P.ws.w, 0.0) * (0.78 + 0.34 * sat(P.wReflect));
    F = clamp(F, 0.035, 0.94);

    vec3 R = reflect(worldRay, Nw);
    if (R.y < 0.030) R.y = 0.030;
    R = safeNorm(R, vec3(0.0, 1.0, 0.0));
    vec3 skyRefl = skyReflectFast(R, time);

    // ---- body color: translucent tinted rawCol + deep rich ocean absorption ----
    float clarity = sat(P.wClarity);
    float viewPath = sat(1.0 - NdotV);
    float distF = smoothstep(10.0, 150.0, dist);
    float deepMix = sat(smoothstep(0.06, 0.96, viewPath * 0.60 + distF * 0.55 + (1.0 - clarity) * 0.22));
    vec3 deepOcean = mix(P.wDeep * 1.10, vec3(0.012, 0.070, 0.21), 0.34);
    vec3 scatterCol = mix(P.wShallow, deepOcean, deepMix);
    scatterCol *= 0.92 + 0.20 * sat(Nw.y * 0.5 + 0.5) + 0.10 * sat(clarity);
    // Preserve 35-55% of the underlying tinted rawCol, scaled by clarity * (1 - F).
    float keep = clamp((0.36 + 0.20 * clarity) * (1.0 - F) * (1.0 - 0.42 * deepMix), 0.10, 0.58);
    vec3 body = mix(scatterCol, behindLin, keep);
    body += gLightCol * (0.035 + 0.045 * sat(clarity)) * sat(Nw.y) * (1.0 - deepMix * 0.55);

    // caustic network glints in clear shallows
    float cq = textureLod(uNoise, wp * (24.0 / 256.0) + vec2(time * 0.045, time * 0.032), 0.0).b;
    float caust = max(1.0 - abs(cq - 0.5) * 2.0, 0.0);
    caust *= caust; caust *= caust; caust *= caust;
    body += (gLightCol * 0.28 + P.ambSky * 0.18) * caust * sat(P.ws.z) * 0.40 * (1.0 - deepMix * 0.6);

    vec3 water = mix(body, skyRefl, F);

    // ---- GGX sun-glitter path + sparkling facets toward uSunDir ----
    vec3 Hh = safeNorm(gLightDir + V, Nw);
    float NdotL = sat(dot(Nw, gLightDir));
    float NdotH = sat(dot(Nw, Hh));
    float rough = mix(0.19, 0.085, sat(P.wReflect));
    float a2 = rough * rough;
    a2 *= a2;
    float dn = NdotH * NdotH * (a2 - 1.0) + 1.0;
    float D = a2 / (PI * dn * dn + 1e-5);
    float sunAlign = sat(dot(R, gLightDir));
    float pathBroad = pow(sunAlign, 12.0);
    float pathSharp = pow(sunAlign, 72.0);
    float sn1 = textureLod(uNoise, p3 * 2.3 + vec2(time * 0.24, -time * 0.19), 0.0).r;
    float sn2 = textureLod(uNoise, p2 * 3.1 - vec2(time * 0.13, time * 0.21), 0.0).g;
    float sp = sat(sn1 * 1.55 - 0.32) * sat(sn2 * 1.45 - 0.20);
    float sp2 = sp * sp;
    float sparkle = 0.20 + 1.15 * sp * sp2 + 1.60 * sp2 * sp2;
    float spec = D * NdotL * (0.016 + 0.055 * pathBroad) * sparkle;
    float glit = min(spec, 10.0) * smoothstep(0.0, 0.07, NdotL);
    vec3 glintCol = mix(gMoonRad + P.ambSky * 0.25, gSunRad * vec3(1.14, 0.95, 0.72), gDay);
    float sunUpW = smoothstep(-0.06, 0.06, gSunDir.y);
    water += glintCol * glit * (0.55 + 0.55 * gDay) * (0.30 + 0.70 * nearFade);
    vec3 pathCol = mix(gMoonRad * 0.8, gSunRad * vec3(1.10, 0.86, 0.55), gDay);
    float pathMask = (pathBroad * 0.85 + pathSharp * 2.4 + pow(sunAlign, 28.0) * 1.2) * (0.35 + 0.65 * nearFade);
    float sparklePath = 0.55 + 0.75 * sat(sn1 * 1.6 + sn2 * 0.6 - 0.35);
    water += pathCol * pathMask * sparklePath * (0.45 + 0.35 * sunUpW) * sat(NdotL * 3.0 + 0.15);
    return water;
}

vec3 underwaterGrade(vec3 col, float lin, float time, vec3 worldRay, vec2 uv, float aspect) {
    vec3 wc = mix(P.wShallow, P.wDeep, 0.30) * 0.85 + P.ambSky * 0.18;
    float f = 1.0 - exp(-lin * 0.075);
    vec3 tinted = col * vec3(0.55, 0.86, 0.96) * 0.88 + wc * 0.10;
    vec2 p = uv * vec2(aspect, 1.0) * 3.2 + worldRay.xz * 1.4;
    float c1 = textureLod(uNoise, p * 0.37 + vec2(time * 0.045, time * 0.031), 0.0).b;
    float c2 = textureLod(uNoise, p * 0.61 - vec2(time * 0.037, time * 0.052), 0.0).b;
    float web = max(1.0 - abs(c1 - c2) * 2.1, 0.0);
    web *= web; web *= web; web *= web; web *= web;
    vec3 shimmer = (P.ambSky * 0.55 + gLightCol * 0.22) * web * 0.42 * (1.0 - f * 0.6) * smoothstep(0.6, 3.0, lin);
    return mix(tinted + shimmer, wc * 1.05, sat(f));
}

// ============================================================================
// EVAL SCENE
// ============================================================================
// Transition front mask (identical math to final.fsh for pixel-exact vanilla/pack handoff).
float computeTransMask(vec2 uv, float rawDepth, float aspect, float time) {
    if (uTrans.x >= 0.999) return 1.0;
    float p = clamp(uTrans.x, 0.0, 1.0);
    int mode = int(clamp(floor(uTrans.y + 0.5), 0.0, 5.0));
    float rw = clamp(uTrans.w, 0.004, 0.5);
    if (mode == 0) return step(0.5, p);
    if (mode == 5) return smoothstep(0.0, 1.0, p);
    float s = 0.0;
    float band = 1.0;
    if (mode == 1) {
        float near = max(uClip.x, 0.01);
        float far = max(uClip.y, near + 1.0);
        float wd;
        if (rawDepth >= 0.99985) {
            wd = 1.0e4;
        } else {
            float lin = linearDepth(rawDepth, near, far);
            wd = length(viewPoint(uv * 2.0 - 1.0, lin));
        }
        float maxR = max(uTrans.z, 8.0);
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

// Screen-space contact shadow along the projected sun direction (4 taps pulse, 6 artery, 10 crimson+).
float computeSSCS(ivec2 ip, float linC, vec2 uv, float aspect) {
    if (uSunScreen.z <= 0.01 || gProfile < 1) return 1.0;
    vec2 sunUv = uSunScreen.xy - vec2(0.5);
    if (dot(sunUv, sunUv) < 1e-6) return 1.0;
    vec2 mainRes = vec2(textureSize(uDepth, 0));
    vec2 dpx = normalize(sunUv * mainRes);
    ivec2 maxIp = ivec2(max(mainRes - 1.0, vec2(0.0)));
    float near = max(uClip.x, 0.01);
    float far = max(uClip.y, near + 1.0);
    int taps = gProfile <= 1 ? 4 : (gProfile == 2 ? 6 : 10);
    float occ = 0.0;
    float reach = 26.0 * (0.75 + 0.35 * sat(P.shadowStr));
    for (int i = 0; i < 10; i++) {
        if (i >= taps) break;
        float fi = (float(i) + 0.5) / float(taps);
        float px = 2.0 + fi * reach;
        ivec2 sp = clamp(ip + ivec2(round(dpx * px)), ivec2(0), maxIp);
        float dS = texelFetch(uDepth, sp, 0).r;
        if (dS >= 0.99985) continue;
        float linS = linearDepth(dS, near, far);
        float dz = linC - linS;
        float bias = max(linC * 0.010, 0.025);
        if (dz > bias && linS > near) {
            float thick = sat(dz / (linC * 0.35 + 0.6));
            float w = (1.0 - fi * 0.72) * (0.35 + 0.65 * thick);
            occ = max(occ, w);
        }
    }
    return 1.0 - occ * 0.45 * sat(P.shadowStr);
}

// Soft 4-tap crevice ambient occlusion (concave corners where nearby geometry is closer).
float computeSSAO(ivec2 ip, float linC, vec2 uv) {
    if (gProfile < 1) return 1.0;
    vec2 mainRes = vec2(textureSize(uDepth, 0));
    ivec2 maxIp = ivec2(max(mainRes - 1.0, vec2(0.0)));
    float near = max(uClip.x, 0.01);
    float far = max(uClip.y, near + 1.0);
    int r = int(max(3.0, 8.0 * (0.55 + 0.45 * sat(P.aoStr))));
    float occ = 0.0;
    for (int i = 0; i < 4; i++) {
        ivec2 off = ivec2((i & 1) == 0 ? ((i < 2) ? r : -r) : 0, (i & 1) == 1 ? ((i == 1) ? r : -r) : 0);
        ivec2 sp = clamp(ip + off, ivec2(0), maxIp);
        float dS = texelFetch(uDepth, sp, 0).r;
        if (dS >= 0.99985) continue;
        float linS = linearDepth(dS, near, far);
        float dz = linC - linS;
        if (dz > max(linC * 0.015, 0.04) && linS > near) {
            float nearOcc = sat(dz / (linC * 0.22 + 0.35));
            float farFall = sat(1.0 - dz / (linC * 0.9 + 2.0));
            occ += nearOcc * farFall;
        }
    }
    return 1.0 - sat(occ * 0.25) * 0.45 * sat(P.aoStr);
}

vec3 evalScene(vec2 uv, ivec2 ip, float rawDepth, vec4 rawCol, float aspect) {
    if (P.idx < 0.5) return rawCol.rgb; // slot 0: exact sRGB passthrough

    float time = gTime;
    float near = max(uClip.x, 0.01);
    float far = max(uClip.y, near + 1.0);
    float linDepth = linearDepth(rawDepth, near, far);
    bool isSky = rawDepth >= 0.99985;
    bool eyeWater = uSunDir.w > 0.5;

    vec2 ndc = uv * 2.0 - 1.0;
    vec4 fh = uInvProj * vec4(ndc, 1.0, 1.0);
    float fhw = abs(fh.w) > 1e-6 ? fh.w : 1.0;
    vec3 vDir = fh.xyz / fhw;
    float vzl = abs(vDir.z) > 1e-6 ? abs(vDir.z) : 1.0;
    vec3 vDirN = vDir / vzl;
    vec3 worldRay = safeNorm(mat3(uInvView) * safeNorm(vDirN, vec3(0.0, 0.0, -1.0)), vec3(0.0, 0.0, -1.0));

    if (isSky) {
        vec3 sc = evalSky(worldRay, time, false) * 0.90;
        if (eyeWater) sc = underwaterGrade(sc, far, time, worldRay, uv, aspect);
        return sc;
    }

    vec3 viewPos = vDirN * linDepth;
    vec3 wRel = mat3(uInvView) * viewPos;
    float dist = length(wRel);
    bool hasOpaque = uSplit.z > 0.5;
    bool isHand = linDepth < uClip.x * 2.5;
    vec3 albedo = srgbToLin(rawCol.rgb);
    vec3 N = reconstructWorldNormal(uv, ip, linDepth, viewPos);
    vec3 col;

    // Soft shoreline water mask (smooth edge, no hard bright cyan step).
    float wb = rawCol.b - rawCol.r * 1.15 - 0.04;
    float wg = rawCol.g - rawCol.r * 0.92;
    float waterScore = smoothstep(-0.018, 0.060, wb) * smoothstep(-0.018, 0.050, wg) * smoothstep(0.10, 0.24, rawCol.b);
    bool waterEligible = !isHand && abs(uWorld.w) < 0.5 && rawDepth < 0.9998;
    float wAmt = waterEligible ? waterScore : 0.0;
    bool isWaterPixel = wAmt > 0.002;

    vec3 waterCol = vec3(0.0);
    if (isWaterPixel) {
        vec3 behind = albedo;
        if (hasOpaque) {
            vec3 opqS = textureLod(uOpaqueColor, uv, 0.0).rgb;
            behind = srgbToLin(opqS);
            float res = 0.014;
            float opqLin = linearDepth(textureLod(uOpaqueDepth, uv, 0.0).r, near, far);
            float depthDiff = max(opqLin - linDepth, 0.0);
            behind *= exp(-depthDiff * res * (1.15 - sat(P.wClarity) * 0.65));
            behind = mix(behind, albedo, 0.25);
        }
        waterCol = shadeWaterFast(linDepth, wRel, worldRay, N, behind, hasOpaque);
    }

    vec3 landCol = waterCol;
    if (!isWaterPixel || wAmt < 0.998) {
        float ndlRaw = dot(N, gLightDir);
        float ndl = sat(ndlRaw);
        float ao = isHand ? 1.0 : computeSSAO(ip, linDepth, uv);
        float sscs = isHand ? 1.0 : computeSSCS(ip, linDepth, uv, aspect);
        // Warm directional sunlight vs cool luminous atmospheric shadow fill (never pitch black).
        float skyFac = N.y * 0.5 + 0.5;
        vec3 ambSkyTint = P.ambSky * (0.20 + 0.12 * P.ambBoost);
        vec3 shadowFill = (P.shadowTint * 1.05 + P.ambSky * 0.30) * (0.26 + 0.20 * P.ambBoost);
        vec3 ambient = mix(P.ambGround * (0.16 + 0.05 * P.ambBoost), ambSkyTint, skyFac);
        ambient = mix(ambient, shadowFill, 0.42);
        ambient *= ao;
        vec3 direct = gLightCol * ((pow(ndl, 0.90) * 0.72 + 0.030) * (0.55 + 0.45 * sat(P.shadowStr)));
        direct *= sscs;
        vec3 bounce = gLightCol * (0.05 * sat(ndlRaw * 0.5 + 0.5)) * sat(P.shadowStr) * (0.4 + 0.6 * skyFac);
        vec3 light = ambient + direct + bounce;
        light += P.shadowTint * (0.075 * sat(1.0 - ndl) * sat(P.shadowStr)) * ao;
        light += vec3(0.10) * sat(uClip.w);
        col = albedo * max(light, vec3(0.004)) * 0.96;

        float lraw = luma(rawCol.rgb);
        float warm = sat((rawCol.r - rawCol.b) / max(lraw + 0.10, 0.10));
        float em = sat(P.emissive) * (0.55 + 0.45 * sat(P.ms.z));
        float brightWarm = warm * smoothstep(0.34, 0.92, lraw) * em;
        col += albedo * mix(vec3(1.0), P.torchCol, 0.72) * brightWarm * 1.5;
        col += albedo * (smoothstep(0.84, 0.99, lraw) * (1.0 - warm) * em * 0.72);

        // rain wetness on upward faces
        float rain = sat(uWorld.z);
        if (rain > 0.01 && N.y > 0.65 && !isHand) {
            vec2 pq = mod(uCamera.xz + wRel.xz, 256.0) * (10.0 / 256.0) + vec2(time * 0.012, time * 0.007);
            float pn = textureLod(uNoise, pq, 0.0).g;
            float rp = sat(P.ss.w);
            float puddle = smoothstep(0.58 - rp * 0.20, 0.74 - rp * 0.08, pn) * rain * rp;
            col *= 1.0 - rain * (1.0 - puddle * 0.5) * 0.18;
            if (puddle > 0.05) {
                vec3 Rr = reflect(worldRay, vec3(0.0, 1.0, 0.0));
                Rr.y = abs(Rr.y) + 0.04;
                vec3 refl = skyReflectFast(safeNorm(Rr, vec3(0.0, 1.0, 0.0)), time);
                col = mix(col, refl * 0.85, sat(puddle * 0.55));
            }
        }
        landCol = col;
    }
    col = isWaterPixel ? mix(landCol, waterCol, wAmt) : landCol;

    // Atmosphere: underwater / height fog + sun inscatter + analytic sun shafts
    if (eyeWater) {
        col = underwaterGrade(col, linDepth, time, worldRay, uv, aspect);
    } else {
        float fogX = 0.0;
        if (!isHand) {
            float fd = sat(P.fogDens) * 0.0072 * (1.0 + 0.55 * sat(uWorld.z));
            float fstart = sat(P.fogStart) * far * 0.85;
            float x = max(dist - fstart, 0.0) * fd;
            fogX = pow(x, 1.35);
            float worldY = uCamera.y + wRel.y;
            float hk = 0.04 + sat(P.ss.z) * 0.11;
            float hD = exp(-max(worldY + 2.0, 0.0) * hk);
            fogX += hD * (0.20 + 0.75 * sat(P.ss.z)) * (1.0 - exp(-dist * 0.020)) * 0.85;
        }
        float fogAmt = sat(1.0 - exp(-fogX));
        if (fogAmt > 0.0005) {
            float cosF = sat(dot(worldRay, gLightDir));
            float cf2 = cosF * cosF;
            float cf4 = cf2 * cf2;
            float cf16 = cf4 * cf4; cf16 *= cf16;
            vec3 fogC = mix(P.fogCol, P.skyHor, 0.28) * (0.74 + 0.16 * sat(P.ambBoost));
            fogC += gLightCol * (cf4 * 0.22 + cf16 * 0.28) * (1.0 - 0.55 * sat(uWorld.z)) * 0.85;
            fogC *= 1.0 - 0.16 * sat(uWorld.z + uClip.z * 0.5);
            col = mix(col, fogC, fogAmt);
        }
        if (!isHand && P.fb.w > 0.002 && uSunScreen.z > 0.01) {
            // Soft analytic warm volumetric sun shafts / horizon glow (zero depth taps).
            vec2 sdiff = (uv - uSunScreen.xy) * vec2(aspect, 1.0);
            float sd = length(sdiff);
            float glowW = exp(-sd * 1.45) * 0.34 + exp(-sd * 3.6) * 0.38 + exp(-sd * 8.5) * 0.28;
            float streak = textureLod(uNoise, vec2(uv.x * 1.25 + uv.y * 0.35, uv.y * 0.42 + time * 0.010), 0.0).g;
            float streak2 = textureLod(uNoise, vec2(uv.x * 0.55 + 0.2, uv.y * 1.1 - time * 0.008), 0.0).g;
            float rays = glowW * (0.48 + 0.42 * streak + 0.36 * streak2) * sat(uSunScreen.z);
            col += rays * (gLightCol * 0.42 + gSunRad * vec3(1.05, 0.80, 0.48) * 0.16) * P.fb.w * 0.46 * (1.0 - fogAmt * 0.35);
        }
    }
    return col;
}

void main() {
    // Resolution-independent: gl_FragCoord is in composite FBO pixels (possibly scaled),
    // while main color/depth textures may be higher resolution. Map to full-res texel index.
    vec2 mainRes = vec2(textureSize(uColor, 0));
    vec2 mainPos = (gl_FragCoord.xy / max(uScreen.xy, vec2(1.0))) * mainRes;
    ivec2 ip = ivec2(clamp(floor(mainPos), vec2(0.0), mainRes - 1.0));
    float rawDepth = texelFetch(uDepth, ip, 0).r;
    if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) {
        fragColor = vec4(textureLod(uColor, vUv, 0.0).rgb, rawDepth);
        return;
    }
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 rawCol = textureLod(uColor, uv, 0.0);
    float aspect = uScreen.y > 0.5 ? uScreen.x * uScreen.w : 1.7777778;
    bool transActive = uTrans.x < 0.999;
    bool splitActive = uSplit.x >= 0.0;
    bool usePrev = false;
    if (transActive) {
        if (uCtrl.x < 0.5 && uCtrl.y >= 0.5) usePrev = true;
    } else if (splitActive && uv.x < uSplit.x && uCtrl.y >= 0.5) {
        usePrev = true;
    }
    P = loadCur();
    if (usePrev) P = loadPrev();
    setupLight();
    gProfile = int(clamp(floor(uCtrl.z + 0.5), 1.0, 4.0));

    // Vanilla sides of transitions / split-screen are carried in hdrTex as exact raw sRGB
    // (no mainColor sampling in final -> zero framebuffer feedback loop).
    float vanillaBlend = 0.0;
    if (splitActive) {
        bool left = uv.x < uSplit.x;
        if (left && uCtrl.y < 0.5) vanillaBlend = 1.0;
        else if (!left && uCtrl.x < 0.5) vanillaBlend = 1.0;
    } else if (transActive) {
        bool prevVanilla = uCtrl.y < 0.5;
        bool curVanilla = uCtrl.x < 0.5;
        if (prevVanilla != curVanilla) {
            float tm = computeTransMask(uv, rawDepth, aspect, gTime);
            vanillaBlend = curVanilla ? tm : (1.0 - tm);
        }
    }

    vec3 col = evalScene(uv, ip, rawDepth, rawCol, aspect);
    if (vanillaBlend > 0.0) col = mix(col, rawCol.rgb, sat(vanillaBlend));
    fragColor = vec4(cleanHDR(col), rawDepth);
}
