#version 410 core
// ============================================================================
// Bloodstream v2 - flash_final.fsh (profile 0 "flash"/"turbo" 1-pass forward)
// No shadow map, no G-buffer, no bloom FBO. Reads the raw scene color + depth
// and forward-shades in linear space: crisp sky/sun/halo, directional lighting,
// single-pass animated water with Fresnel reflection + GGX glint path, layered
// fog (overworld / underwater / Nether / End), gamma-correct analytic tonemap,
// sRGB-space grade, vignette, all 6 transitions + crisp 2px split divider.
// Fixed sampler units: uColor = 0 (main color sRGB), uDepth0 = 3 (main depth),
//                      uNoise = 7 (blood_noise.png 256x256 REPEAT).
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uColor;
uniform sampler2D uDepth0;
uniform sampler2D uNoise;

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
    float wWaveSpeed; float wWaveAmp; float wFresnel; float wCaustics;
};

struct Look {
    float idx;
    vec4 fb;   // exposure, bloomThresh, bloomIntensity, godrayIntensity
    vec4 grad; // contrast, saturation, vibrance, vignette
    float tilt;
    int tonemap;
};

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 srgbToLin(vec3 c) {
    c = clamp(c, vec3(0.0), vec3(1.0));
    return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(vec3(0.04045), c));
}
vec3 linToSrgb(vec3 c) {
    return pow(clamp(c, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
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
    vec4 h = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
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

// Palette rows are sRGB hex colors -> linearize once on load.
FP loadFPFrom(bool prev) {
    FP p;
    if (!prev) {
        p.sunCol = srgbToLin(frame[0].rgb);   p.sunI = frame[0].a;
        p.moonCol = srgbToLin(frame[1].rgb);  p.moonI = frame[1].a;
        p.ambSky = srgbToLin(frame[2].rgb);   p.ambBoost = frame[2].a;
        p.ambGround = srgbToLin(frame[3].rgb); p.shadowStr = frame[3].a;
        p.skyZen = srgbToLin(frame[4].rgb);   p.starI = frame[4].a;
        p.skyHor = srgbToLin(frame[5].rgb);   p.fogDens = frame[5].a;
        p.fogCol = srgbToLin(frame[6].rgb);   p.fogStart = frame[6].a;
        p.wShallow = srgbToLin(frame[9].rgb); p.wClarity = frame[9].a;
        p.wDeep = srgbToLin(frame[10].rgb);   p.wReflect = frame[10].a;
        p.torchCol = srgbToLin(frame[11].rgb); p.emissive = frame[11].a;
        p.shadowTint = srgbToLin(frame[12].rgb);
        p.sunHalo = style[2].y; p.fogHeight = style[2].z; p.rainPuddles = style[2].w;
        p.wWaveSpeed = style[1].x; p.wWaveAmp = style[1].y; p.wCaustics = style[1].z; p.wFresnel = style[1].w;
    } else {
        p.sunCol = srgbToLin(prevFrame[0].rgb);   p.sunI = prevFrame[0].a;
        p.moonCol = srgbToLin(prevFrame[1].rgb);  p.moonI = prevFrame[1].a;
        p.ambSky = srgbToLin(prevFrame[2].rgb);   p.ambBoost = prevFrame[2].a;
        p.ambGround = srgbToLin(prevFrame[3].rgb); p.shadowStr = prevFrame[3].a;
        p.skyZen = srgbToLin(prevFrame[4].rgb);   p.starI = prevFrame[4].a;
        p.skyHor = srgbToLin(prevFrame[5].rgb);   p.fogDens = prevFrame[5].a;
        p.fogCol = srgbToLin(prevFrame[6].rgb);   p.fogStart = prevFrame[6].a;
        p.wShallow = srgbToLin(prevFrame[9].rgb); p.wClarity = prevFrame[9].a;
        p.wDeep = srgbToLin(prevFrame[10].rgb);   p.wReflect = prevFrame[10].a;
        p.torchCol = srgbToLin(prevFrame[11].rgb); p.emissive = prevFrame[11].a;
        p.shadowTint = srgbToLin(prevFrame[12].rgb);
        p.sunHalo = prevStyle[2].y; p.fogHeight = prevStyle[2].z; p.rainPuddles = prevStyle[2].w;
        p.wWaveSpeed = prevStyle[1].x; p.wWaveAmp = prevStyle[1].y; p.wCaustics = prevStyle[1].z; p.wFresnel = prevStyle[1].w;
    }
    return p;
}

Look loadLookCur() {
    Look l;
    l.idx = ctrl.x;
    l.fb = frame[14];
    l.grad = frame[15];
    l.tilt = style[3].y;
    l.tonemap = int(clamp(floor(style[3].w + 0.5), 0.0, 5.0));
    return l;
}
Look loadLookPrev() {
    Look l;
    l.idx = ctrl.y;
    l.fb = prevFrame[14];
    l.grad = prevFrame[15];
    l.tilt = prevStyle[3].y;
    l.tonemap = int(clamp(floor(prevStyle[3].w + 0.5), 0.0, 5.0));
    return l;
}

// ---- Transition front (identical math to final.fsh) ----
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
    if (trans.x >= 0.999) return ti;
    float p = clamp(trans.x, 0.0, 1.0);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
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
        float near = max(clipPlanes.x, 0.01);
        float far = max(clipPlanes.y, near + 1.0);
        float wd;
        if (rawDepth >= 0.99985) {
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

// ---- Analytic linear tonemaps (same as final.fsh) ----
vec3 acesNarkowicz(vec3 x) {
    x = max(x, vec3(0.0));
    return sat3((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14));
}
vec3 agxDefaultContrastApprox(vec3 x) {
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    return 15.5 * x4 * x2 - 40.14 * x4 * x + 31.96 * x4 - 6.868 * x2 * x + 0.4298 * x2 + 0.1191 * x - 0.00232;
}
vec3 agxMinimal(vec3 c) {
    const mat3 agxMat = mat3(
        0.842479062253094,  0.0423282422610123, 0.0423756549057051,
        0.0784335999999992, 0.878468636469772,  0.0784336,
        0.0792237451477643, 0.0791661274605434, 0.879142973793104);
    const mat3 agxMatInv = mat3(
        1.19687900512017,  -0.0528968517574562, -0.0529716355144438,
       -0.0980208811401368, 1.15190312990417,   -0.0980434501171241,
       -0.0990297440797205,-0.0989611768448433,  1.15107367264116);
    const float minEv = -12.47393;
    const float maxEv = 4.026069;
    c = agxMat * max(c, vec3(0.0));
    c = clamp(log2(max(c, vec3(1e-6))), minEv, maxEv);
    c = (c - minEv) / (maxEv - minEv);
    c = agxDefaultContrastApprox(c);
    c = agxMatInv * c;
    return sat3(c);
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
        return agxMinimal(c * 1.05);
    } else if (mode == 4) {
        vec3 x = max(c - 0.004, vec3(0.0));
        return sat3((x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06));
    }
    vec3 curr = hablePiece(c * 2.0);
    vec3 white = hablePiece(vec3(11.2));
    return sat3(curr / max(white, vec3(1e-4)));
}

vec3 applyGradeSrgb(vec3 c, vec4 grad) {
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

float vigFactor(vec2 uv, float aspect, float vigAmt) {
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = sat(length(vc) * 1.3);
    return 1.0 - vigAmt * smoothstep(0.28, 0.95, v);
}

vec3 applyLookFlash(Look L, vec3 scene, vec3 rimAdd, vec2 uv, float aspect) {
    vec3 c = max(scene, vec3(0.0)) + max(rimAdd, vec3(0.0));
    c *= max(L.fb.x, 0.0);
    int mode = fx.w >= 0.0 ? int(clamp(floor(fx.w + 0.5), 0.0, 5.0)) : L.tonemap;
    c = analyticTonemap(c, mode);
    vec3 s = linToSrgb(c);
    s = applyGradeSrgb(s, L.grad);
    s *= vigFactor(uv, aspect, max(L.grad.a, 0.0));
    return sat3(s);
}

vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = screenSize.z > 1e-6 ? screenSize.z : 1.0;
    float px = abs(uv.x - split.x) / invW;
    float core = 1.0 - smoothstep(0.35, 1.05, px);
    float glow = exp(-px * px * 0.040);
    vec3 glowC = transRim.rgb * max(transRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}

void main() {
    float time = cameraPos.w;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec3 raw = textureLod(uColor, uv, 0.0).rgb; // sRGB from the main target

    // Resolution-independent depth fetch (flash may draw at 0.5x on Retina).
    vec2 mainRes = vec2(textureSize(uColor, 0));
    vec2 mainPos = (gl_FragCoord.xy / max(screenSize.xy, vec2(1.0))) * mainRes;
    float rawDepth = texelFetch(uDepth0, ivec2(clamp(floor(mainPos), vec2(0.0), mainRes - 1.0)), 0).r;
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    float lin = linearDepth(rawDepth, near, far);
    bool isSky = rawDepth >= 0.99985;
    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    bool eyeWater = playerState.x > 0.5;
    float dim = worldState.w;
    float rain = sat(worldState.y);

    FP P = loadFPFrom(false);
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.0, 0.8, 0.6));
    vec3 lightDir = safeNorm(shadowLightDirWorld.xyz, sunDir);
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 sunRad = P.sunCol * P.sunI;
    vec3 moonRad = P.moonCol * P.moonI;
    vec3 lightCol = mix(moonRad, sunRad, day);
    vec3 albedo = srgbToLin(raw);

    // View ray -> world direction.
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 fh = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
    float fhw = abs(fh.w) > 1e-6 ? fh.w : 1.0;
    vec3 vDir = fh.xyz / fhw;
    float vzl = abs(vDir.z) > 1e-6 ? abs(vDir.z) : 1.0;
    vec3 vDirN = vDir / vzl;
    vec3 worldRay = safeNorm(mat3(gbufferModelViewInverse) * safeNorm(vDirN, vec3(0.0, 0.0, -1.0)), vec3(0.0, 0.0, -1.0));

    vec3 col; // linear HDR
    if (isSky) {
        if (dim < -0.5) {
            // Nether sky: crimson ember haze
            vec3 nf = extra[0].rgb;
            if (dot(nf, nf) < 1e-5) nf = vec3(0.46, 0.10, 0.045);
            nf = srgbToLin(nf);
            vec3 e = textureLod(uNoise, uv * vec2(aspect, 1.0) * vec2(1.1, 0.8) + vec2(time * 0.02, -time * 0.025), 0.0).rgb;
            float ember = pow(sat(e.g * 1.25 - 0.30), 2.0);
            col = nf * (0.80 + 0.50 * e.g) + vec3(1.0, 0.32, 0.06) * ember * 0.55;
            col = mix(col, albedo * 0.65, 0.42);
        } else if (dim > 0.5) {
            // End sky: deep cosmic violet with glow swirls
            vec3 es = srgbToLin(extra[1].rgb);
            if (dot(es, es) < 1e-5) es = vec3(0.055, 0.035, 0.10);
            vec3 ef = srgbToLin(extra[2].rgb);
            if (dot(ef, ef) < 1e-5) ef = vec3(0.13, 0.065, 0.24);
            vec3 eg = srgbToLin(extra[3].rgb);
            float s1 = textureLod(uNoise, uv * vec2(aspect, 1.0) * 0.9 + vec2(time * 0.008, -time * 0.005), 0.0).g;
            float s2 = textureLod(uNoise, uv * vec2(aspect, 1.0) * 2.1 - vec2(time * 0.011, time * 0.007), 0.0).r;
            float sw = sat(s1 * 0.7 + s2 * 0.45);
            col = mix(es, ef, 0.35 + 0.45 * sw) + eg * (sw * sw) * 0.30;
            col = mix(col, albedo * 0.70, 0.42);
        } else {
            // Overworld sky: palette gradient + crisp glowing sun orb + Mie halo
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
            float halo = (haloWide * (0.75 + 0.85 * P.sunHalo) + haloTight * 0.55 * max(P.sunHalo, 0.0) + cs32 * 0.8) * sunUp;
            float ang2 = max(1.0 - cs, 0.0) * 2.0;
            float rDisk = 0.028 * max(style[2].x, 0.25);
            float disk = 1.0 - smoothstep(rDisk * rDisk * 0.72, rDisk * rDisk * 1.42, ang2);
            float up = sat(worldRay.y);
            vec3 zen = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.12;
            vec3 skyPal = mix(P.skyHor * vec3(0.95, 0.72, 0.48), zen, sqrt(up));
            float haze = exp(-abs(worldRay.y) * 8.0);
            col = mix(albedo * 0.86, skyPal, 0.70);
            col *= 1.0 + 0.14 * sunUp;
            col += P.skyHor * haze * 0.10;
            col += sunRad * halo * 1.10;
            col += sunRad * disk * 7.0 * sunUp;
            if (eyeWater) {
                vec3 wc = mix(P.wShallow, P.wDeep, 0.35) * 0.85 + P.ambSky * 0.18;
                col = mix(col * vec3(0.55, 0.86, 0.96) * 0.88 + wc * 0.10, wc * 1.05, 0.92);
            }
        }
    } else {
        vec3 viewPos = vDirN * lin;
        vec3 wRel = mat3(gbufferModelViewInverse) * viewPos;
        float dist = length(wRel);
        vec3 wDir = safeNorm(wRel, worldRay);

        // Derivative world normal (zero extra depth taps).
        vec3 cr = cross(dFdx(wRel), dFdy(wRel));
        float cl2 = dot(cr, cr);
        vec3 N = cl2 > 1e-14 ? cr * inversesqrt(cl2) : -worldRay;
        if (dot(N, -worldRay) < 0.0) N = -N;
        bool isHand = lin < clipPlanes.x * 2.5;

        // Fast single-pass water detection (flat blue translucent water in raw sRGB).
        bool fastWater = !isHand && abs(dim) < 0.5
            && rawDepth < 0.9998
            && raw.b > raw.r * 1.15 + 0.04 && raw.b > 0.15
            && raw.g > raw.r * 0.92;
        if (fastWater) {
            vec2 wp = mod(cameraPos.xz + wRel.xz, 256.0);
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
            // Analytic palette sky + sun glow reflection
            float rup = sat(R.y);
            float rg = 1.0 - rup;
            vec3 zenR = P.skyZen * vec3(1.04, 1.16, 1.34) * 1.14;
            vec3 skyRefl = mix(zenR, mix(P.skyHor * vec3(0.95, 0.72, 0.48), zenR * 1.55, 0.10), rg * rg * rg * sqrt(rg));
            vec2 rdH = normalize(R.xz + vec2(1e-4, 2e-4));
            vec2 sunH = normalize(sunDir.xz + vec2(1e-4, 2e-4));
            float rAz = sat(dot(rdH, sunH) * 0.5 + 0.5);
            float rAz2 = rAz * rAz;
            skyRefl += P.skyHor * vec3(0.40, 0.28, 0.15) * rAz2 * rAz2 * (0.4 + 0.6 * rg);
            float rcs = sat(dot(R, lightDir));
            float rcs2 = rcs * rcs;
            float rcs4 = rcs2 * rcs2;
            float rcs8 = rcs4 * rcs4;
            float rcs16 = rcs8 * rcs8;
            float rcs32 = rcs16 * rcs16;
            skyRefl += lightCol * (rcs32 * 1.6 + rcs16 * 0.42 + rcs8 * rcs4 * 0.22);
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
            // Warm directional sunlight vs cool luminous atmospheric shadow fill
            float ndlRaw = dot(N, lightDir);
            float ndl = sat(ndlRaw);
            float skyFac = N.y * 0.5 + 0.5;
            vec3 ambSkyTint = P.ambSky * (0.23 + 0.14 * P.ambBoost);
            vec3 shadowFill = (P.shadowTint * 1.05 + P.ambSky * 0.30) * (0.30 + 0.22 * P.ambBoost);
            vec3 ambient = mix(P.ambGround * (0.16 + 0.05 * P.ambBoost), ambSkyTint, skyFac);
            ambient = mix(ambient, shadowFill, 0.42);
            vec3 direct = lightCol * ((pow(ndl, 0.90) * 0.86 + 0.035) * (0.55 + 0.45 * sat(P.shadowStr)));
            vec3 bounce = lightCol * (0.07 * sat(ndlRaw * 0.5 + 0.5)) * sat(P.shadowStr) * (0.4 + 0.6 * skyFac);
            vec3 light = ambient + direct + bounce;
            light += P.shadowTint * (0.075 * sat(1.0 - ndl) * sat(P.shadowStr));
            col = albedo * max(light, vec3(0.004)) * 0.96;

            // Warm emissive / torch lift
            float lr = luma(raw);
            float warm = sat((raw.r - raw.b) / max(lr + 0.10, 0.10));
            float em = sat(P.emissive);
            col += albedo * mix(vec3(1.0), P.torchCol, 0.72) * (warm * smoothstep(0.34, 0.92, lr) * em * 1.5);
            col += albedo * (smoothstep(0.84, 0.99, lr) * (1.0 - warm) * em * 0.8);
        }

        // Atmosphere / fog
        if (eyeWater) {
            vec3 wc = mix(P.wShallow, P.wDeep, 0.62) * 0.85 + vec3(0.012, 0.085, 0.115) * 0.65;
            wc = mix(wc, vec3(0.025, 0.15, 0.20), 0.30);
            float f = 1.0 - exp(-dist * 0.070 - 0.02);
            col = mix(col, wc * (0.9 + 0.2 * sin(time * 1.8 + uv.x * 7.0)), sat(f));
        } else if (dim < -0.5) {
            vec3 nf = extra[0].rgb;
            if (dot(nf, nf) < 1e-5) nf = vec3(0.46, 0.10, 0.045);
            nf = srgbToLin(nf);
            float e1 = textureLod(uNoise, uv * vec2(aspect, 1.0) * vec2(1.15, 0.78) + vec2(time * 0.018, -time * 0.024), 0.0).g;
            float ember = sat(e1 * 0.9 - 0.15); ember *= ember;
            vec3 fogC = nf * (0.92 + 0.45 * e1) + vec3(1.0, 0.30, 0.05) * ember * 0.35;
            float amt = 1.0 - exp(-max(dist - 3.0, 0.0) * 0.032);
            col = mix(col, fogC, sat(amt));
        } else if (dim > 0.5) {
            vec3 ef = extra[2].rgb;
            if (dot(ef, ef) < 1e-5) ef = vec3(0.13, 0.065, 0.24);
            ef = srgbToLin(ef);
            float s1 = textureLod(uNoise, uv * vec2(aspect, 1.0) * 0.8 + vec2(time * 0.008, -time * 0.005), 0.0).g;
            vec3 fogC = ef * (0.78 + 0.5 * s1) + srgbToLin(extra[1].rgb) * 0.35 + srgbToLin(extra[3].rgb) * s1 * s1 * 0.18;
            float amt = 1.0 - exp(-max(dist - 6.0, 0.0) * 0.022);
            col = mix(col, fogC, sat(amt));
        } else if (!isHand) {
            float fogDens = max(P.fogDens, 0.0);
            float fogStart = clamp(P.fogStart, 0.0, 1.0) * far * 0.85;
            float hMist = sat(P.fogHeight);
            float sd = max(dist - fogStart, 0.0) * fogDens * 0.0072 * (1.0 + 0.55 * rain);
            float fogAmt = 1.0 - exp(-pow(sd, 1.35));
            float worldY = cameraPos.y + wRel.y;
            float hD = exp(-max(worldY + 2.0, 0.0) * (0.04 + hMist * 0.11));
            float mistAmt = hD * (0.20 + 0.80 * hMist) * (1.0 - exp(-dist * 0.020)) * 0.85;
            float totalFog = sat(1.0 - (1.0 - fogAmt) * (1.0 - mistAmt));
            if (totalFog > 0.0005) {
                float cosF = sat(dot(wDir, lightDir));
                float cf2 = cosF * cosF;
                float cf4 = cf2 * cf2;
                float cf16 = cf4 * cf4; cf16 *= cf16;
                float cf64 = cf16 * cf16; cf64 *= cf16;
                vec3 fogC = mix(P.fogCol, P.skyHor, 0.24) * (0.84 + 0.14 * sat(P.ambBoost));
                fogC += lightCol * (cf4 * 0.14 + cf16 * 0.24 + cf64 * 0.62) * (1.0 - 0.55 * rain) * 0.85;
                vec3 rainFog = extra[5].rgb;
                if (dot(rainFog, rainFog) < 1e-5) rainFog = vec3(0.45, 0.50, 0.56);
                vec3 rainCol = srgbToLin(rainFog) * (0.86 + 0.14 * cf4) + lightCol * cf16 * 0.05;
                fogC = mix(fogC, rainCol, sat(rain * 0.88));
                vec3 mistCol = P.fogCol * (0.95 + 0.55 * hMist) + lightCol * (cf16 * 0.26 + cf64 * 0.22) * (1.0 - 0.5 * rain);
                float mistFrac = totalFog > 1e-5 ? sat(mistAmt / totalFog) : 0.0;
                vec3 fogMixed = mix(fogC, mistCol, mistFrac * 0.82);
                fogMixed = mix(fogMixed, rainCol, sat(rain * 0.35 * mistFrac));
                col = mix(col, fogMixed, totalFog);
            }
        }
    }

    vec3 outCol;
    if (transActive) {
        TransInfo ti = computeTrans(uv, rawDepth, aspect, time);
        Look LA = loadLookPrev();
        Look LB = loadLookCur();
        float rimGlow = ti.rim * max(transRim.a, 0.0);
        float shim = 0.80 + 0.20 * sin(ti.x * 4.0 + time * 5.0) + 0.10 * sin(ti.x * 9.0 - time * 8.0);
        vec3 rimAdd = transRim.rgb * (rimGlow * shim * 0.30);
        rimAdd += vec3(0.75, 0.88, 1.0) * (pow(ti.rim, 6.0) * 0.04 * sat(transRim.a + 0.4));
        vec3 colA = applyLookFlash(LA, col, rimAdd, uv, aspect);
        vec3 colB = applyLookFlash(LB, col, rimAdd, uv, aspect);
        outCol = mix(colA, colB, sat(ti.mask));
    } else if (splitActive) {
        bool left = uv.x < split.x;
        Look L = left ? loadLookPrev() : loadLookCur();
        outCol = applyLookFlash(L, col, vec3(0.0), uv, aspect);
        outCol = applySplitDivider(outCol, uv);
    } else {
        Look L = loadLookCur();
        outCol = applyLookFlash(L, col, vec3(0.0), uv, aspect);
    }
    fragColor = vec4(clean01(outCol), 1.0);
}
