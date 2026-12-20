#version 410 core
// ============================================================================
// Bloodstream - flash_final.fsh (profile 0 "flash"/"turbo": zero-FBO 1-pass)
//   Reads Minecraft's main color (sRGB) + depth, shades in linear space with
//   directional sun/moon + hemisphere ambient, single-pass animated water with
//   Fresnel sky reflection / turquoise tint / GGX glint, sky palette tint + sun
//   halo, height fog, 16^3 LUT (or analytic) tonemap + sRGB encode, vignette,
//   transitions + split divider. No bloom, no SSCS/AO, no godrays, no opaque blit.
// Notes: slot 0 idle = exact raw sRGB passthrough; uFx.w >= 0 = analytic tonemap.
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

struct FP {
    vec3 sunCol; float sunI;
    vec3 moonCol; float moonI;
    vec3 ambSky; float ambBoost;
    vec3 ambGround; float shadowStr;
    vec3 skyZen; float starI;
    vec3 skyHor; float fogDens;
    vec3 fogCol; float fogStart;
    vec3 wShallow; float wClarity;
    vec3 wDeep; float wReflect;
    vec3 torchCol; float emissive;
    vec3 shadowTint;
    float sunHalo; float fogHeight; float rainPuddles;
    float wWaveSpeed; float wWaveAmp; float wFresnel;
};

struct Look {
    float idx;
    vec4 fb;
    vec4 grad;
};

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 srgbToLin(vec3 c) {
    c = max(c, vec3(0.0));
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 linToSrgb(vec3 c) {
    c = clamp(c, vec3(0.0), vec3(1.0));
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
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
vec3 clean01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

FP loadFP() {
    FP p;
    p.sunCol = uFrame[0].rgb;   p.sunI = uFrame[0].a;
    p.moonCol = uFrame[1].rgb;  p.moonI = uFrame[1].a;
    p.ambSky = uFrame[2].rgb;   p.ambBoost = uFrame[2].a;
    p.ambGround = uFrame[3].rgb; p.shadowStr = uFrame[3].a;
    p.skyZen = uFrame[4].rgb;   p.starI = uFrame[4].a;
    p.skyHor = uFrame[5].rgb;   p.fogDens = uFrame[5].a;
    p.fogCol = uFrame[6].rgb;   p.fogStart = uFrame[6].a;
    p.wShallow = uFrame[9].rgb; p.wClarity = uFrame[9].a;
    p.wDeep = uFrame[10].rgb;   p.wReflect = uFrame[10].a;
    p.torchCol = uFrame[11].rgb; p.emissive = uFrame[11].a;
    p.shadowTint = uFrame[12].rgb;
    p.sunHalo = uStyle[2].y; p.fogHeight = uStyle[2].z; p.rainPuddles = uStyle[2].w;
    p.wWaveSpeed = uStyle[1].x; p.wWaveAmp = uStyle[1].y; p.wFresnel = uStyle[1].w;
    return p;
}
FP loadFPPrev() {
    FP p;
    p.sunCol = uPrevFrame[0].rgb;   p.sunI = uPrevFrame[0].a;
    p.moonCol = uPrevFrame[1].rgb;  p.moonI = uPrevFrame[1].a;
    p.ambSky = uPrevFrame[2].rgb;   p.ambBoost = uPrevFrame[2].a;
    p.ambGround = uPrevFrame[3].rgb; p.shadowStr = uPrevFrame[3].a;
    p.skyZen = uPrevFrame[4].rgb;   p.starI = uPrevFrame[4].a;
    p.skyHor = uPrevFrame[5].rgb;   p.fogDens = uPrevFrame[5].a;
    p.fogCol = uPrevFrame[6].rgb;   p.fogStart = uPrevFrame[6].a;
    p.wShallow = uPrevFrame[9].rgb; p.wClarity = uPrevFrame[9].a;
    p.wDeep = uPrevFrame[10].rgb;   p.wReflect = uPrevFrame[10].a;
    p.torchCol = uPrevFrame[11].rgb; p.emissive = uPrevFrame[11].a;
    p.shadowTint = uPrevFrame[12].rgb;
    p.sunHalo = uPrevStyle[2].y; p.fogHeight = uPrevStyle[2].z; p.rainPuddles = uPrevStyle[2].w;
    p.wWaveSpeed = uPrevStyle[1].x; p.wWaveAmp = uPrevStyle[1].y; p.wFresnel = uPrevStyle[1].w;
    return p;
}

Look loadLookCur() {
    Look l;
    l.idx = uCtrl.x;
    l.fb = uFrame[14];
    l.grad = uFrame[15];
    return l;
}
Look loadLookPrev() {
    Look l;
    l.idx = uCtrl.y;
    l.fb = uPrevFrame[14];
    l.grad = uPrevFrame[15];
    return l;
}

// ---- Transition front (identical math to composite.fsh / final.fsh) ----
struct TransInfo {
    float mask;
    float rim;
    float s;
    float x;
    vec2 dir;
};

TransInfo computeTrans(vec2 uv, float rawDepth, float aspect, float time) {
    TransInfo ti;
    ti.mask = 1.0; ti.rim = 0.0; ti.s = 1.0; ti.x = 4.0; ti.dir = vec2(0.0, 1.0);
    if (uTrans.x >= 0.999) return ti;
    float p = clamp(uTrans.x, 0.0, 1.0);
    int mode = int(clamp(floor(uTrans.y + 0.5), 0.0, 5.0));
    float rw = clamp(uTrans.w, 0.004, 0.5);
    vec2 radDir = safeNorm2(uv - 0.5, vec2(0.0, 1.0));
    float s = 0.0;
    float band = 1.0;
    vec2 dir = radDir;
    bool useFront = true;
    if (mode == 0) {
        useFront = false;
        ti.mask = step(0.5, p);
        ti.s = (p - 0.5) * 2.0;
        ti.x = ti.s / max(rw, 1e-3);
        ti.rim = exp(-ti.x * ti.x * 2.0);
        ti.dir = radDir;
    } else if (mode == 1) {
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
        dir = radDir;
    } else if (mode == 2) {
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        float thr = mix(-0.38, 1.38, p);
        band = rw * 0.55;
        s = d - thr;
        dir = vec2(0.932, -0.362);
    } else if (mode == 3) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        float R = p * (rMax + 2.0 * band) - band;
        s = r - R;
        dir = r > 1e-4 ? q / r : radDir;
    } else if (mode == 4) {
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        float thr = mix(-0.20, 1.20, p);
        band = rw * 0.42;
        s = n - thr;
        dir = safeNorm2(vec2(w1.r, w1.g) - 0.5, vec2(0.0, 1.0));
    } else {
        useFront = false;
        ti.mask = smoothstep(0.0, 1.0, p);
        ti.s = p - 0.5;
        ti.x = 4.0;
        ti.rim = 0.0;
        ti.dir = radDir;
    }
    if (useFront) {
        ti.s = s;
        ti.x = s / max(band, 1e-4);
        ti.rim = exp(-ti.x * ti.x * 1.7);
        ti.mask = 1.0 - smoothstep(-band, band, s);
        ti.dir = dir;
    }
    return ti;
}

vec3 sampleLUT(float row, vec3 c) {
    float rows = max(uCtrl.w, 1.0);
    float cb = clamp(c.b, 0.0, 1.0) * 15.0;
    float b0 = floor(cb);
    float bf = cb - b0;
    float b1 = min(b0 + 1.0, 15.0);
    float xr = clamp(c.r, 0.0, 1.0) * 15.0;
    float yg = clamp(c.g, 0.0, 1.0) * 15.0;
    float v = (row * 16.0 + yg + 0.5) / (rows * 16.0);
    float u0 = (b0 * 16.0 + xr + 0.5) / 256.0;
    float u1 = (b1 * 16.0 + xr + 0.5) / 256.0;
    vec3 g0 = textureLod(uGradeAtlas, vec2(u0, v), 0.0).rgb;
    vec3 g1 = textureLod(uGradeAtlas, vec2(u1, v), 0.0).rgb;
    return mix(g0, g1, bf);
}

vec3 softShoulder(vec3 c) {
    c = max(c, vec3(0.0));
    vec3 over = max(c - 0.85, vec3(0.0));
    return min(c, vec3(0.85)) + 0.15 * (1.0 - exp(-over / 0.15));
}

vec3 acesNarkowicz(vec3 x) {
    x = max(x, vec3(0.0));
    return sat3((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14));
}
vec3 hablePiece(vec3 x) {
    const float A = 0.15;
    const float B = 0.50;
    const float C = 0.10;
    const float D = 0.20;
    const float E = 0.02;
    const float F = 0.30;
    return ((x * (A * x + C * B) + D * E) / (x * (A * x + B) + D * F)) - E / F;
}
vec3 analyticTonemap(vec3 c, int mode) {
    c = max(c, vec3(0.0));
    if (mode == 0) {
        return sat3(c);
    } else if (mode == 1) {
        return sat3((c / (1.0 + c)) * 1.08);
    } else if (mode == 2) {
        return acesNarkowicz(c * 1.05);
    } else if (mode == 3) {
        vec3 t = acesNarkowicz(c * 1.02);
        float l = luma(t);
        t = mix(vec3(l), t, 0.86);
        return sat3(t * 0.97 + 0.018);
    } else if (mode == 4) {
        vec3 x = max(c - 0.004, vec3(0.0));
        return sat3((x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06));
    }
    vec3 curr = hablePiece(c * 2.0);
    vec3 white = hablePiece(vec3(11.2));
    return sat3(curr / max(white, vec3(1e-4)));
}

vec3 applyGrade(vec3 c, vec4 grad) {
    c = sat3(c);
    float contrast = clamp(grad.x, 0.2, 3.0);
    c = clamp((c - 0.5) * contrast + 0.5, 0.0, 1.0);
    float l = luma(c);
    float maxc = max(c.r, max(c.g, c.b));
    float minc = min(c.r, min(c.g, c.b));
    float satNow = maxc > 1e-4 ? (maxc - minc) / maxc : 0.0;
    float boost = max(grad.y, 0.0) * (1.0 + max(grad.z, 0.0) * (1.0 - satNow));
    return sat3(mix(vec3(l), c, boost));
}

vec3 applyLook(Look L, vec3 scene, vec3 rimAdd, vec2 uv, float aspect) {
    // Vanilla slot side: scene is raw sRGB, pass through untouched (no LUT/gamma/bloom).
    if (L.idx < 0.5) return sat3(scene);
    // Non-vanilla: scene + rimAdd are linear HDR.
    vec3 c = max(scene, vec3(0.0)) + max(rimAdd, vec3(0.0));
    vec3 outCol;
    if (uFx.w >= 0.0) {
        int mode = int(clamp(floor(uFx.w + 0.5), 0.0, 5.0));
        c *= max(L.fb.x, 0.0);
        c = analyticTonemap(c, mode);
        c = applyGrade(c, L.grad);
        outCol = linToSrgb(c);
    } else {
        c = softShoulder(c);
        c = sampleLUT(floor(L.idx + 0.5), sat3(c));
        outCol = linToSrgb(c);
    }
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = sat(length(vc) * 1.3);
    outCol *= 1.0 - max(L.grad.a, 0.0) * smoothstep(0.28, 0.95, v);
    return sat3(outCol);
}

vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = uScreen.z > 1e-6 ? uScreen.z : 1.0;
    float px = abs(uv.x - uSplit.x) / invW;
    float core = 1.0 - smoothstep(0.35, 1.05, px);
    float glow = exp2(-px * px * 0.0577);
    vec3 glowC = uTransRim.rgb * max(uTransRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}

void main() {
    // Slot 0 exact raw passthrough (no work at all).
    if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) {
        fragColor = vec4(textureLod(uColor, vUv, 0.0).rgb, 1.0);
        return;
    }

    float time = uCamera.w;
    float aspect = uScreen.y > 0.5 ? uScreen.x * uScreen.w : 1.7777778;
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec3 raw = textureLod(uColor, uv, 0.0).rgb; // sRGB from Minecraft main target
    // Resolution-independent depth fetch (flash may draw at 0.5x on Retina while main depth is full-res).
    vec2 mainRes = vec2(textureSize(uColor, 0));
    vec2 mainPos = (gl_FragCoord.xy / max(uScreen.xy, vec2(1.0))) * mainRes;
    float rawDepth = texelFetch(uDepth, ivec2(clamp(floor(mainPos), vec2(0.0), mainRes - 1.0)), 0).r;
    float near = max(uClip.x, 0.01);
    float far = max(uClip.y, near + 1.0);
    float lin = linearDepth(rawDepth, near, far);
    bool isSky = rawDepth >= 0.99985;
    bool transActive = uTrans.x < 0.999;
    bool splitActive = uSplit.x >= 0.0;
    bool eyeWater = uSunDir.w > 0.5;

    FP P = (uCtrl.x < 0.5 && uCtrl.y >= 0.5) ? loadFPPrev() : loadFP();
    vec3 sunDir = safeNorm(uSunDir.xyz, vec3(0.0, 0.8, 0.6));
    float day = smoothstep(-0.06, 0.08, sunDir.y);
    vec3 lightDir = sunDir.y >= 0.0 ? sunDir : -sunDir;
    vec3 sunRad = P.sunCol * P.sunI;
    vec3 moonRad = P.moonCol * P.moonI;
    vec3 lightCol = mix(moonRad, sunRad, day);
    vec3 albedo = srgbToLin(raw);

    // view ray -> world
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 fh = uInvProj * vec4(ndc, 1.0, 1.0);
    float fhw = abs(fh.w) > 1e-6 ? fh.w : 1.0;
    vec3 vDir = fh.xyz / fhw;
    float vzl = abs(vDir.z) > 1e-6 ? abs(vDir.z) : 1.0;
    vec3 vDirN = vDir / vzl;
    vec3 worldRay = safeNorm(mat3(uInvView) * safeNorm(vDirN, vec3(0.0, 0.0, -1.0)), vec3(0.0, 0.0, -1.0));

    vec3 col; // linear HDR for non-vanilla packs
    if (isSky) {
        // Deeper palette sky tint + crisp glowing sun orb and warm Mie halo.
        float cs = sat(dot(worldRay, sunDir));
        float cs2 = cs * cs;
        float cs4 = cs2 * cs2;
        float cs8 = cs4 * cs4;
        float cs16 = cs8 * cs8;
        float cs32 = cs16 * cs16;
        float cs64 = cs32 * cs32;
        float sunUp = smoothstep(-0.12, 0.02, sunDir.y);
        float haloWide = cs8 * 0.20 + cs16 * 0.26 + cs32 * 0.30;
        float haloTight = cs64 * 0.85 + cs32 * cs16 * 0.55;
        float halo = (haloWide * (0.75 + 0.85 * max(P.sunHalo, 0.0)) + haloTight * 0.55 * max(P.sunHalo, 0.0) + cs32 * 0.8) * sunUp;
        float ang2 = max(1.0 - cs, 0.0) * 2.0;
        float rDisk = 0.028 * max(uStyle[2].x, 0.25);
        float disk = 1.0 - smoothstep(rDisk * rDisk * 0.72, rDisk * rDisk * 1.42, ang2);
        float up = sat(worldRay.y);
        vec3 zen = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.12;
        vec3 skyPal = mix(P.skyHor * vec3(0.62, 0.37, 0.16), zen, sqrt(up));
        float haze = exp(-abs(worldRay.y) * 8.0);
        col = mix(albedo * 0.86, skyPal, 0.66);
        col *= 1.0 + 0.14 * sunUp;
        col += P.skyHor * haze * 0.10;
        col += sunRad * halo * 1.15;
        col += sunRad * disk * 7.5 * sunUp;
        if (eyeWater) {
            vec3 wc = mix(P.wShallow, P.wDeep, 0.30) * 0.85 + P.ambSky * 0.18;
            col = mix(col * vec3(0.55, 0.86, 0.96) * 0.88 + wc * 0.10, wc * 1.05, 0.92);
        }
    } else {
        vec3 viewPos = vDirN * lin;
        vec3 wRel = mat3(uInvView) * viewPos;
        float dist = length(wRel);

        // derivative world normal (zero extra depth taps)
        vec3 cr = cross(dFdx(wRel), dFdy(wRel));
        float cl2 = dot(cr, cr);
        vec3 N = cl2 > 1e-14 ? cr * inversesqrt(cl2) : -worldRay;
        if (dot(N, -worldRay) < 0.0) N = -N;
        bool isHand = lin < uClip.x * 2.5;

        // Fast single-pass water detection (flat blue translucent water in raw sRGB).
        bool fastWater = !isHand && abs(uWorld.w) < 0.5
            && rawDepth < 0.9998
            && raw.b > raw.r * 1.15 + 0.04 && raw.b > 0.15
            && raw.g > raw.r * 0.92;
        if (fastWater) {
            vec2 wp = mod(uCamera.xz + wRel.xz, 256.0);
            float speed = max(P.wWaveSpeed, 0.05);
            float amp = max(P.wWaveAmp, 0.0);
            vec2 p1 = wp * (13.0 / 256.0) + vec2(time * 0.033, time * 0.020) * speed;
            vec2 p2 = wp * (34.0 / 256.0) + vec2(-time * 0.052, time * 0.043) * speed + vec2(0.37, 0.61);
            vec2 p3 = wp * (79.0 / 256.0) + vec2(time * 0.092, -time * 0.071) * speed + vec2(0.73, 0.19);
            float e = 0.008;
            vec4 s0 = textureLod(uNoise, p1, 0.0);
            vec4 sx = textureLod(uNoise, p1 + vec2(e, 0.0), 0.0);
            vec4 sy = textureLod(uNoise, p1 + vec2(0.0, e), 0.0);
            vec2 grad = vec2(sx.g - s0.g, sy.g - s0.g) * (0.060 / e);
            float n2v = textureLod(uNoise, p2, 0.0).r;
            float n2x = textureLod(uNoise, p2 + vec2(e, 0.0), 0.0).r;
            float n2y = textureLod(uNoise, p2 + vec2(0.0, e), 0.0).r;
            grad += vec2(n2x - n2v, n2y - n2v) * (0.034 / e);
            float n3v = textureLod(uNoise, p3, 0.0).b;
            float n3x = textureLod(uNoise, p3 + vec2(e, 0.0), 0.0).b;
            float n3y = textureLod(uNoise, p3 + vec2(0.0, e), 0.0).b;
            grad += vec2(n3x - n3v, n3y - n3v) * (0.017 / e);
            vec2 d1 = vec2(0.82, 0.57);
            vec2 d2 = vec2(-0.45, 0.89);
            vec2 d3 = vec2(0.31, -0.95);
            grad += d1 * cos(dot(wp, d1) * 0.55 + time * 1.25 * speed) * 0.100;
            grad += d2 * cos(dot(wp, d2) * 1.15 - time * 1.75 * speed + 1.3) * 0.060;
            grad += d3 * cos(dot(wp, d3) * 2.35 + time * 2.45 * speed + 0.4) * 0.032;
            float nearFade = sat(26.0 / (6.0 + dist));
            float slope = (amp * 1.15 + 0.055) * (0.30 + 0.70 * nearFade);
            vec3 Nw = safeNorm(vec3(-grad.x * slope, 1.0, -grad.y * slope), vec3(0.0, 1.0, 0.0));
            vec3 V = -worldRay;
            float NdotV = sat(dot(Nw, V));
            float nv = 1.0 - NdotV;
            float nv2 = nv * nv;
            float nv5 = nv2 * nv2 * nv;
            float F = (0.02 + 0.98 * nv5) * max(P.wFresnel, 0.0) * (0.78 + 0.34 * sat(P.wReflect));
            F = clamp(F, 0.035, 0.94);
            vec3 R = reflect(worldRay, Nw);
            if (R.y < 0.030) R.y = 0.030;
            R = safeNorm(R, vec3(0.0, 1.0, 0.0));
            // analytic palette sky + cloud reflection + sun glow
            float rup = sat(R.y);
            float rg = 1.0 - rup;
            vec3 zenR = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.14;
            vec3 skyRefl = mix(zenR, mix(P.skyHor * vec3(0.62, 0.37, 0.16), zenR * 1.55, 0.10), rg * rg * rg * sqrt(rg));
            vec2 rdH = normalize(R.xz + vec2(1e-4, 2e-4));
            vec2 sunH = normalize(sunDir.xz + vec2(1e-4, 2e-4));
            float rAz = sat(dot(rdH, sunH) * 0.5 + 0.5);
            float rAz2 = rAz * rAz;
            skyRefl += P.skyHor * vec3(0.30, 0.19, 0.09) * rAz2 * rAz2 * (0.4 + 0.6 * rg);
            float rcs = sat(dot(R, sunDir));
            float rcs2 = rcs * rcs;
            float rcs4 = rcs2 * rcs2;
            float rcs8 = rcs4 * rcs4;
            float rcs16 = rcs8 * rcs8;
            float rcs32 = rcs16 * rcs16;
            float rUp = smoothstep(-0.12, 0.02, sunDir.y);
            skyRefl += sunRad * (rcs32 * 1.6 + rcs16 * 0.42 + rcs8 * rcs4 * 0.22) * rUp;
            float clarity = sat(P.wClarity);
            float viewPath = sat(1.0 - NdotV);
            float distF = smoothstep(10.0, 150.0, dist);
            float deepMix = sat(smoothstep(0.06, 0.96, viewPath * 0.60 + distF * 0.55 + (1.0 - clarity) * 0.22));
            vec3 deepOcean = mix(P.wDeep * 1.10, vec3(0.012, 0.070, 0.21), 0.34);
            vec3 scatterCol = mix(P.wShallow, deepOcean, deepMix);
            scatterCol *= 0.92 + 0.20 * sat(Nw.y * 0.5 + 0.5) + 0.10 * clarity;
            float keep = clamp((0.36 + 0.20 * clarity) * (1.0 - F) * (1.0 - 0.42 * deepMix), 0.10, 0.58);
            vec3 body = mix(scatterCol, albedo, keep);
            body += lightCol * (0.035 + 0.045 * clarity) * sat(Nw.y) * (1.0 - deepMix * 0.55);
            vec3 water = mix(body, skyRefl, F);
            // GGX sun-glitter path
            vec3 Hh = safeNorm(lightDir + V, Nw);
            float NdotL = sat(dot(Nw, lightDir));
            float NdotH = sat(dot(Nw, Hh));
            float rough = mix(0.19, 0.085, sat(P.wReflect));
            float a2 = rough * rough; a2 *= a2;
            float dn = NdotH * NdotH * (a2 - 1.0) + 1.0;
            float D = a2 / (PI * dn * dn + 1e-5);
            float sunAlign = sat(dot(R, lightDir));
            float pathBroad = pow(sunAlign, 12.0);
            float pathSharp = pow(sunAlign, 72.0);
            float sn1 = textureLod(uNoise, p3 * 2.3 + vec2(time * 0.24, -time * 0.19), 0.0).r;
            float sn2 = textureLod(uNoise, p2 * 3.1 - vec2(time * 0.13, time * 0.21), 0.0).g;
            float sp = sat(sn1 * 1.55 - 0.32) * sat(sn2 * 1.45 - 0.20);
            float sp2 = sp * sp;
            float sparkle = 0.20 + 1.15 * sp * sp2 + 1.60 * sp2 * sp2;
            float spec = D * NdotL * (0.016 + 0.055 * pathBroad) * sparkle;
            float glit = min(spec, 10.0) * smoothstep(0.0, 0.07, NdotL);
            vec3 glintCol = mix(moonRad + P.ambSky * 0.25, sunRad * vec3(1.14, 0.95, 0.72), day);
            float sunUpW = smoothstep(-0.06, 0.06, sunDir.y);
            water += glintCol * glit * (0.55 + 0.55 * day) * (0.30 + 0.70 * nearFade);
            vec3 pathCol = mix(moonRad * 0.8, sunRad * vec3(1.10, 0.86, 0.55), day);
            float pathMask = (pathBroad * 0.85 + pathSharp * 2.4 + pow(sunAlign, 28.0) * 1.2) * (0.35 + 0.65 * nearFade);
            float sparklePath = 0.55 + 0.75 * sat(sn1 * 1.6 + sn2 * 0.6 - 0.35);
            water += pathCol * pathMask * sparklePath * (0.45 + 0.35 * sunUpW) * sat(NdotL * 3.0 + 0.15);
            col = water;
        } else {
            // warm directional sunlight vs cool luminous atmospheric shadow fill
            float ndlRaw = dot(N, lightDir);
            float ndl = sat(ndlRaw);
            float skyFac = N.y * 0.5 + 0.5;
            vec3 ambSkyTint = P.ambSky * (0.23 + 0.14 * P.ambBoost);
            vec3 shadowFill = (P.shadowTint * 1.05 + P.ambSky * 0.30) * (0.30 + 0.22 * P.ambBoost);
            vec3 ambient = mix(P.ambGround * (0.16 + 0.05 * P.ambBoost), ambSkyTint, skyFac);
            ambient = mix(ambient, shadowFill, 0.42);
            vec3 direct = lightCol * ((pow(ndl, 0.90) * 0.72 + 0.030) * (0.55 + 0.45 * sat(P.shadowStr)));
            vec3 bounce = lightCol * (0.05 * sat(ndlRaw * 0.5 + 0.5)) * sat(P.shadowStr) * (0.4 + 0.6 * skyFac);
            vec3 light = ambient + direct + bounce;
            light += P.shadowTint * (0.075 * sat(1.0 - ndl) * sat(P.shadowStr));
            col = albedo * max(light, vec3(0.004)) * 0.96;

            // warm emissive / torch lift
            float lr = luma(raw);
            float warm = sat((raw.r - raw.b) / max(lr + 0.10, 0.10));
            float em = sat(P.emissive);
            col += albedo * mix(vec3(1.0), P.torchCol, 0.72) * (warm * smoothstep(0.34, 0.92, lr) * em * 1.5);
            col += albedo * (smoothstep(0.84, 0.99, lr) * (1.0 - warm) * em * 0.8);
        }

        if (eyeWater) {
            vec3 wc = mix(P.wShallow, P.wDeep, 0.30) * 0.85 + P.ambSky * 0.18;
            float f = 1.0 - exp(-lin * 0.075);
            col = mix(col * vec3(0.55, 0.86, 0.96) * 0.88 + wc * 0.10, wc * 1.05, sat(f));
        } else if (!isHand) {
            float fd = sat(P.fogDens) * 0.0072 * (1.0 + 0.55 * sat(uWorld.z));
            float fstart = sat(P.fogStart) * far * 0.85;
            float x = max(dist - fstart, 0.0) * fd;
            float fogX = pow(x, 1.35);
            float worldY = uCamera.y + wRel.y;
            float hk = 0.04 + sat(P.fogHeight) * 0.11;
            float hD = exp(-max(worldY + 2.0, 0.0) * hk);
            fogX += hD * (0.20 + 0.75 * sat(P.fogHeight)) * (1.0 - exp(-dist * 0.020)) * 0.85;
            float fogAmt = sat(1.0 - exp(-fogX));
            if (fogAmt > 0.0005) {
                float cosF = sat(dot(worldRay, lightDir));
                float cf2 = cosF * cosF;
                float cf4 = cf2 * cf2;
                float cf16 = cf4 * cf4; cf16 *= cf16;
                vec3 fogC = mix(P.fogCol, P.skyHor, 0.26) * (0.76 + 0.14 * P.ambBoost);
                fogC += lightCol * (cf4 * 0.18 + cf16 * 0.22) * (1.0 - 0.55 * sat(uWorld.z)) * 0.85;
                col = mix(col, fogC, fogAmt);
            }
        }
    }

    vec3 outCol;
    if (transActive) {
        TransInfo ti = computeTrans(uv, rawDepth, aspect, time);
        Look LA = loadLookPrev();
        Look LB = loadLookCur();
        float rimGlow = ti.rim * uTransRim.a;
        float shim = 0.80 + 0.20 * sin(ti.x * 4.0 + time * 5.0) + 0.10 * sin(ti.x * 9.0 - time * 8.0);
        vec3 rimAdd = uTransRim.rgb * (rimGlow * shim * 0.30);
        rimAdd += vec3(0.75, 0.88, 1.0) * (pow(ti.rim, 6.0) * 0.04 * sat(uTransRim.a + 0.4));
        vec3 sceneA = LA.idx < 0.5 ? raw : col;
        vec3 sceneB = LB.idx < 0.5 ? raw : col;
        vec3 colA = applyLook(LA, sceneA, rimAdd, uv, aspect);
        vec3 colB = applyLook(LB, sceneB, rimAdd, uv, aspect);
        outCol = mix(colA, colB, sat(ti.mask));
    } else if (splitActive) {
        bool left = uv.x < uSplit.x;
        if (left && uSplit.y < 0.5) {
            outCol = sat3(raw);
        } else {
            Look L = left ? loadLookPrev() : loadLookCur();
            vec3 scene = L.idx < 0.5 ? raw : col;
            outCol = applyLook(L, scene, vec3(0.0), uv, aspect);
        }
        outCol = applySplitDivider(outCol, uv);
    } else {
        Look L = loadLookCur();
        outCol = applyLook(L, col, vec3(0.0), uv, aspect);
    }
    fragColor = vec4(clean01(outCol), 1.0);
}
