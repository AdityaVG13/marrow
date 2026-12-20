#version 410 core
// ============================================================================
// Bloodstream v2 - final.fsh (gamma-correct HDR finishing pass)
// Fixed sampler units (bound by uniform name from Java):
//   uHdr        = 0  linear HDR scene (R11F_G11F_B10F, no alpha)
//   uBloom      = 4  bloom mip texture
//   uNoise      = 7  blood_noise.png (256x256 tileable)
//   uDepth1     = 3  scene depth copy (used only for world-depth transition wave)
//   uGradeAtlas = 9  declared for unit parity; intentionally NOT sampled so
//                    no pre-encoded LUT can double-gamma the linear HDR image.
// NEVER samples mainDepthTex.
//
// Pipeline: linear HDR + bloom -> exposure -> analytic linear tonemap
//   (0 vanilla, 1 Reinhard, 2 ACES Narkowicz, 3 AgX minimal, 4 Filmic,
//    5 Uncharted2 Hable; fx.w overrides style[3].w) -> linToSrgb (pow 1/2.2)
//   -> contrast/saturation/vibrance in sRGB -> vignette -> 6 transitions
//   (incl. 3D world-depth pulse wave using rawDepth) -> 2px split divider.
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;
uniform sampler2D uBloom;
uniform sampler2D uNoise;
uniform sampler2D uGradeAtlas;
uniform sampler2D uDepth1;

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

const float TAU = 6.28318530717959;

struct Look {
    float idx;
    vec4 fb;   // exposure, bloomThresh, bloomIntensity, godrayIntensity
    vec4 grad; // contrast, saturation, vibrance, vignette
    float tilt;
    int tonemap;
};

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

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

// Display encode used by v2: clamp to [0,1] then pow(1/2.2).
vec3 linToSrgb(vec3 c) {
    return pow(clamp(c, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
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

// ---- Transition front (identical math across composite / final / flash_final) ----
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
        // Instant cut
        useFront = false;
        ti.mask = step(0.5, p);
        ti.s = (p - 0.5) * 2.0;
        ti.x = ti.s / max(rw, 1e-3);
        ti.rim = exp(-ti.x * ti.x * 2.0);
        ti.dir = radDir;
    } else if (mode == 1) {
        // Pulse Wave: 3D world-depth shockwave driven by rawDepth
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
        // Artery Wipe: diagonal noise curtain
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        float thr = mix(-0.38, 1.38, p);
        band = rw * 0.55;
        s = d - thr;
        dir = vec2(0.932, -0.362);
    } else if (mode == 3) {
        // Iris Portal: radial lens
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        float R = p * (rMax + 2.0 * band) - band;
        s = r - R;
        dir = r > 1e-4 ? q / r : radDir;
    } else if (mode == 4) {
        // Dissolve: Worley/fBM morph with hot rim
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        float thr = mix(-0.20, 1.20, p);
        band = rw * 0.42;
        s = n - thr;
        dir = safeNorm2(vec2(w1.r, w1.g) - 0.5, vec2(0.0, 1.0));
    } else {
        // Crossfade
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

// ---- Analytic linear tonemaps (operate on linear HDR, output display-linear [0,1]) ----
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
        return sat3(c); // vanilla clamp
    } else if (mode == 1) {
        return sat3((c / (1.0 + c)) * 1.08); // Reinhard
    } else if (mode == 2) {
        return acesNarkowicz(c * 1.05); // ACES fitted (Narkowicz)
    } else if (mode == 3) {
        return agxMinimal(c * 1.05); // AgX minimal
    } else if (mode == 4) {
        vec3 x = max(c - 0.004, vec3(0.0)); // Filmic (Hejl-Burgess)
        return sat3((x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06));
    }
    vec3 curr = hablePiece(c * 2.0); // Uncharted2 Hable
    vec3 white = hablePiece(vec3(11.2));
    return sat3(curr / max(white, vec3(1e-4)));
}

// Contrast / saturation / vibrance applied in sRGB-encoded space.
vec3 applyGradeSrgb(vec3 c, vec4 grad) {
    c = sat3(c);
    float contrast = clamp(grad.x, 0.2, 3.0);
    c = clamp((c - 0.5) * contrast + 0.5, 0.0, 1.0);
    float l = luma(c);
    float maxc = max(c.r, max(c.g, c.b));
    float minc = min(c.r, min(c.g, c.b));
    float satNow = maxc > 1e-4 ? (maxc - minc) / maxc : 0.0;
    float boost = max(grad.y, 0.0) * (1.0 + max(grad.z, 0.0) * (1.0 - satNow));
    c = mix(vec3(l), c, boost);
    return sat3(c);
}

float vigFactor(vec2 uv, float aspect, float vigAmt) {
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = sat(length(vc) * 1.3);
    return 1.0 - vigAmt * smoothstep(0.28, 0.95, v);
}

// HDR scene fetch (linear, no bloom) with optional RCAS sharpening when wide.
vec3 hdrFetch(vec2 uv) {
    return max(textureLod(uHdr, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0));
}

vec3 rcasSharp(vec2 uv) {
    vec3 c = hdrFetch(uv);
    if (screenSize.x <= 1920.0) return c;
    vec2 ts = 1.0 / max(vec2(textureSize(uHdr, 0)), vec2(1.0));
    vec3 l = hdrFetch(uv - vec2(ts.x, 0.0));
    vec3 r = hdrFetch(uv + vec2(ts.x, 0.0));
    vec3 d = hdrFetch(uv - vec2(0.0, ts.y));
    vec3 u = hdrFetch(uv + vec2(0.0, ts.y));
    vec3 mn = min(c, min(min(l, r), min(d, u)));
    vec3 mx = max(c, max(max(l, r), max(d, u)));
    vec3 blur = (l + r + d + u) * 0.25;
    vec3 local = mx - mn;
    float lc = luma(c) + 0.02;
    float contrast = sat(luma(local) / (lc * 1.35 + 0.04));
    float sharp = mix(0.34, 0.62, contrast);
    vec3 outp = c + (c - blur) * sharp;
    // RCAS hit clamping: limit overshoot around the local neighborhood (no halos).
    outp = clamp(outp, mn - local * 0.10 - 0.0015, mx + local * 0.14 + 0.0025);
    return max(outp, vec3(0.0));
}

vec3 sceneDof(vec2 uv, float radius, float aspect) {
    vec3 c = radius > 0.0006 ? hdrFetch(uv) : rcasSharp(uv);
    if (radius > 0.0006) {
        vec2 r = vec2(radius / max(aspect, 0.3), radius) * 0.7071;
        vec3 b = hdrFetch(uv + vec2( r.x,  r.y))
               + hdrFetch(uv + vec2(-r.x,  r.y))
               + hdrFetch(uv + vec2( r.x, -r.y))
               + hdrFetch(uv + vec2(-r.x, -r.y));
        c = c * 0.36 + b * 0.16;
    }
    return c;
}

// Radial chromatic aberration around the (optional) blurred scene.
vec3 sampleSceneCA(vec2 uv, float ca, float aspect, float blurRadius) {
    vec3 c = sceneDof(uv, blurRadius, aspect);
    if (ca > 1e-5) {
        vec2 d = (uv - 0.5) * vec2(aspect, 1.0);
        float r2 = dot(d, d);
        vec2 off = (uv - 0.5) * (r2 * ca);
        c.r = sceneDof(uv + off, blurRadius, aspect).r;
        c.b = sceneDof(uv - off, blurRadius, aspect).b;
    }
    return c;
}

// Soft 5-tap bloom blend (smooths low-res bloom edges into a cinematic glow).
vec3 softBloom(vec2 uv) {
    vec2 ts = 1.0 / max(vec2(textureSize(uBloom, 0)), vec2(1.0));
    vec2 o = ts * 1.15;
    vec3 c = textureLod(uBloom, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb * 0.40;
    c += textureLod(uBloom, clamp(uv + vec2( o.x,  o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-o.x,  o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2( o.x, -o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-o.x, -o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    return max(c, vec3(0.0));
}

// Global HDR exposure calibration shared by every shader pack (slot 0 vanilla untouched).
const float V2_EXPOSURE_CAL = 0.50;

// Full look: linear HDR + bloom + transition rim -> exposure -> linear tonemap ->
// linToSrgb -> sRGB-space grade -> vignette.
vec3 applyLook(Look L, vec3 scene, vec3 bloomCol, vec3 rimAdd, vec2 uv, float aspect) {
    vec3 c = max(scene, vec3(0.0)) + max(rimAdd, vec3(0.0));
    c += max(bloomCol, vec3(0.0)) * max(L.fb.z, 0.0) * 0.30;
    float cal = L.idx >= 0.5 ? V2_EXPOSURE_CAL : 1.0;
    c *= max(L.fb.x, 0.0) * cal;
    int mode = fx.w >= 0.0 ? int(clamp(floor(fx.w + 0.5), 0.0, 5.0)) : L.tonemap;
    c = analyticTonemap(c, mode);
    vec3 s = linToSrgb(c);
    s = applyGradeSrgb(s, L.grad);
    if (mode == 4) {
        // Filmic pastel finish (Complementary / BSL): lifted soft shadows + gentle shadow desat.
        // Bright sky and cloud tops are left untouched so they never clip or gray out.
        float l = luma(s);
        float sh = 1.0 - smoothstep(0.05, 0.50, l);
        float liftW = 1.0 - smoothstep(0.30, 0.62, l);
        s = mix(s, vec3(l) * vec3(0.97, 1.0, 1.03), 0.08 + 0.40 * sh);
        s = s * mix(1.0, 0.93, liftW) + vec3(0.076, 0.080, 0.086) * liftW;
    }
    s *= vigFactor(uv, aspect, max(L.grad.a, 0.0));
    return sat3(s);
}

vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = screenSize.z > 1e-6 ? screenSize.z : 1.0;
    float px = abs(uv.x - split.x) / invW; // distance in pixels
    float core = 1.0 - smoothstep(0.35, 1.05, px); // crisp ~2 px line
    float glow = exp(-px * px * 0.040);
    vec3 glowC = transRim.rgb * max(transRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}

float tiltRadius(float tilt, vec2 uv) {
    return sat(tilt) * smoothstep(0.16, 0.46, abs(uv.y - 0.5)) * 0.0105;
}

void main() {
    float time = cameraPos.w;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    // Sampler distance is computed once; depth is only read from the separate depth copy
    // during a transition (never from mainDepthTex while drawing mainFbo).
    bool transActive = trans.x < 0.999;
    float rawDepth = transActive ? textureLod(uDepth1, uv, 0.0).r : 1.0;
    vec3 bloomCol = softBloom(uv);

    bool splitActive = split.x >= 0.0;
    float caIdle = sat(fx.x) * 0.004;
    vec3 col;

    if (transActive) {
        TransInfo ti = computeTrans(uv, rawDepth, aspect, time);
        Look LA = loadLookPrev();
        Look LB = loadLookCur();
        float rimGlow = ti.rim * max(transRim.a, 0.0);
        // Refractive UV ripple + chromatic shimmer concentrated on the front.
        float rippleAmt = (0.010 + 0.026 * sat(fx.x)) * ti.rim * (0.35 + 0.65 * sat(transRim.a));
        vec2 rip = ti.dir * (sin(ti.x * 6.0 - time * 9.0) * rippleAmt);
        vec2 suv = clamp(uv + rip, vec2(0.0), vec2(1.0));
        float tilt = fx.z >= 0.0 ? fx.z : LB.tilt;
        float blurR = tiltRadius(tilt, uv);
        float shimmer = 1.0 + rimGlow * (1.5 + 1.0 * sin(ti.x * 4.0 + time * 5.0));
        float caAmt = (0.0012 + 0.0035 * sat(fx.x)) * max(shimmer, 0.0);
        vec3 scene = sampleSceneCA(suv, caAmt, aspect, blurR);
        vec3 bloomS = softBloom(suv);
        vec3 rimAdd = transRim.rgb * (rimGlow * 0.80);
        vec3 colA = applyLook(LA, scene, bloomS, rimAdd, uv, aspect);
        vec3 colB = applyLook(LB, scene, bloomS, rimAdd, uv, aspect);
        col = mix(colA, colB, sat(ti.mask));
    } else if (splitActive) {
        bool left = uv.x < split.x;
        Look L = left ? loadLookPrev() : loadLookCur();
        float tilt = fx.z >= 0.0 ? fx.z : L.tilt;
        vec3 scene = sampleSceneCA(uv, caIdle, aspect, tiltRadius(tilt, uv));
        col = applyLook(L, scene, bloomCol, vec3(0.0), uv, aspect);
        col = applySplitDivider(col, uv);
    } else {
        Look L = loadLookCur();
        float tilt = fx.z >= 0.0 ? fx.z : L.tilt;
        vec3 scene = sampleSceneCA(uv, caIdle, aspect, tiltRadius(tilt, uv));
        col = applyLook(L, scene, bloomCol, vec3(0.0), uv, aspect);
    }
    fragColor = vec4(clean01(col), 1.0);
}
