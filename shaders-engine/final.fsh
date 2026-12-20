#version 410 core
// ============================================================================
// Bloodstream - final.fsh (post-process finishing pass)
//   bloom blend -> exposure -> 16^3 LUT (uGradeAtlas) or analytic tonemap
//   (uFx.w >= 0) -> contrast/saturation/vibrance -> tilt-shift DOF ->
//   subtle chromatic aberration -> vignette -> transition rim glow +
//   refractive UV ripple + chromatic shimmer -> 2px split divider.
//   Exact vanilla passthrough for slot 0. Output clamped to [0, 1], alpha 1.
// Notes: uFx.w >= 0 selects analytic tonemap mode 0..5 (vanilla, reinhard, aces,
// agx, filmic, uncharted2); uFx.w < 0 samples the 16^3 LUT in uGradeAtlas
// (soft-shoulder maps HDR -> [0, 1] first). uFx.z >= 0 overrides tilt-shift.
// Split-screen: left of uSplit.x = Pack A (or vanilla raw if uSplit.y < 0.5).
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

const float TAU = 6.28318530717959;

struct Look {
    float idx;
    vec4 fb;   // exposure, bloomThresh, bloomIntensity, godrayIntensity
    vec4 grad; // contrast, saturation, vibrance, vignette
    float tilt;
};

Look loadLookCur() {
    Look l;
    l.idx = uCtrl.x;
    l.fb = uFrame[14];
    l.grad = uFrame[15];
    l.tilt = uStyle[3].y;
    return l;
}
Look loadLookPrev() {
    Look l;
    l.idx = uCtrl.y;
    l.fb = uPrevFrame[14];
    l.grad = uPrevFrame[15];
    l.tilt = uPrevStyle[3].y;
    return l;
}

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
vec3 linToSrgb(vec3 c) {
    c = clamp(c, vec3(0.0), vec3(1.0));
    return mix(c * 12.92, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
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

// ---- Transition front (identical math to composite.fsh for pixel-exact rim) ----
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

// ---- 16x16x16 3D LUT stacked 16 rows per pack in uGradeAtlas (x = b*16 + r, y = g) ----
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
    vec3 over = max(c - 0.85, vec3(0.0));
    return min(c, vec3(0.85)) + 0.15 * (1.0 - exp(-over / 0.15));
}

// ---- Analytic tonemap fallback (uFx.w >= 0 selects mode 0..5) ----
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
        return sat3(c); // vanilla
    } else if (mode == 1) {
        return sat3((c / (1.0 + c)) * 1.08); // reinhard
    } else if (mode == 2) {
        return acesNarkowicz(c * 1.05); // aces
    } else if (mode == 3) {
        vec3 t = acesNarkowicz(c * 1.02); // agx-like: desaturated highlights, lifted toe
        float l = luma(t);
        t = mix(vec3(l), t, 0.86);
        return sat3(t * 0.97 + 0.018);
    } else if (mode == 4) {
        vec3 x = max(c - 0.004, vec3(0.0)); // filmic (Hejl-Burgess)
        return sat3((x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06));
    }
    vec3 curr = hablePiece(c * 2.0); // uncharted2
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
    c = mix(vec3(l), c, boost);
    return sat3(c);
}

float vigFactor(vec2 uv, float aspect, float vigAmt) {
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = sat(length(vc) * 1.3);
    return 1.0 - vigAmt * smoothstep(0.28, 0.95, v);
}

// Scene fetch with optional tilt-shift disc blur (5 taps).
vec3 hdrFetch(vec2 uv) {
    return textureLod(uColor, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb;
}

// Tiny 4-tap RCAS-style contrast-adaptive sharpening on hdrTex (only when output > 1920 px wide).
// Zero feedback loop, zero extra copy: sharpens the upscaled 0.5x Retina composite for crisp block edges.
vec3 rcasSharp(vec2 uv) {
    vec3 c = hdrFetch(uv);
    if (uScreen.x <= 1920.0) return c;
    vec2 ts = 1.0 / max(vec2(textureSize(uColor, 0)), vec2(1.0));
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
    // RCAS hit clamping: limit overshoot around the local neighborhood to prevent halos.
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

// Soft 5-tap bloom blend (smooths quarter-res bloom edges into a cinematic glow).
vec3 softBloom(vec2 uv) {
    vec2 ts = 1.0 / max(vec2(textureSize(uBloom, 0)), vec2(1.0));
    vec2 o = ts * 1.15;
    vec3 c = textureLod(uBloom, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb * 0.40;
    c += textureLod(uBloom, clamp(uv + vec2( o.x,  o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-o.x,  o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2( o.x, -o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-o.x, -o.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    return c;
}

// Subtle radial chromatic aberration around the (optional) blurred scene.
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

vec3 applyLook(Look L, vec3 scene, vec3 bloomCol, vec3 rimAdd, vec2 uv, float aspect) {
    // Vanilla slot: composite wrote raw sRGB (0..1) into hdrTex; pass through untouched.
    if (L.idx < 0.5) {
        return sat3(scene);
    }
    // Non-vanilla slots receive linear HDR from composite.fsh.
    vec3 c = max(scene, vec3(0.0)) + max(rimAdd, vec3(0.0));
    c += bloomCol * max(L.fb.z, 0.0);
    vec3 outCol;
    if (uFx.w >= 0.0) {
        // Analytic override: tone-map in linear space, then grade, then sRGB encode.
        int mode = int(clamp(floor(uFx.w + 0.5), 0.0, 5.0));
        c *= max(L.fb.x, 0.0);
        c = analyticTonemap(c, mode);
        c = applyGrade(c, L.grad);
        outCol = linToSrgb(c);
    } else {
        // Grade LUT: input domain is scene-referred [0,1] (exposure/tonemap/contrast/
        // saturation/vibrance are baked into uGradeAtlas). Compress linear HDR, look up,
        // then encode linear -> sRGB for Minecraft's RGBA8 main target.
        c = softShoulder(c);
        c = sampleLUT(floor(L.idx + 0.5), sat3(c));
        outCol = linToSrgb(c);
    }
    outCol *= vigFactor(uv, aspect, max(L.grad.a, 0.0));
    return sat3(outCol);
}

vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = uScreen.z > 1e-6 ? uScreen.z : 1.0;
    float px = abs(uv.x - uSplit.x) / invW; // distance in pixels
    float core = 1.0 - smoothstep(0.35, 1.05, px); // crisp ~2 px line
    float glow = exp(-px * px * 0.040);
    vec3 glowC = uTransRim.rgb * max(uTransRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}

float tiltRadius(float tilt, vec2 uv) {
    return sat(tilt) * smoothstep(0.16, 0.46, abs(uv.y - 0.5)) * 0.0105;
}

void main() {
    // Exact vanilla passthrough for slot 0 (idle, no split).
    if (uCtrl.x < 0.5 && uTrans.x >= 0.999 && uSplit.x < 0.0) {
        fragColor = vec4(textureLod(uColor, vUv, 0.0).rgb, 1.0);
        return;
    }
    float time = uCamera.w;
    float aspect = uScreen.y > 0.5 ? uScreen.x * uScreen.w : 1.7777778;
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec3 bloomCol = softBloom(uv);

    bool transActive = uTrans.x < 0.999;
    bool splitActive = uSplit.x >= 0.0;
    vec3 col;

    float caIdle = sat(uFx.x) * 0.004;
    if (transActive) {
        // Depth lives in hdrTex.a (composite writes rawDepth there) — never sample uDepth
        // while mainFbo is bound (Apple GL framebuffer feedback loop).
        float rawDepth = textureLod(uColor, uv, 0.0).a;
        TransInfo ti = computeTrans(uv, rawDepth, aspect, time);
        Look LA = loadLookPrev();
        Look LB = loadLookCur();
        float rimGlow = ti.rim * uTransRim.a;
        // refractive UV ripple + chromatic shimmer concentrated on the front
        float rippleAmt = (0.010 + 0.026 * sat(uFx.x)) * ti.rim * (0.35 + 0.65 * sat(uTransRim.a));
        vec2 rip = ti.dir * (sin(ti.x * 6.0 - time * 9.0) * rippleAmt);
        vec2 suv = clamp(uv + rip, vec2(0.0), vec2(1.0));
        float tilt = uFx.z >= 0.0 ? uFx.z : LB.tilt;
        float blurR = tiltRadius(tilt, uv);
        float shimmer = 1.0 + rimGlow * (1.5 + 1.0 * sin(ti.x * 4.0 + time * 5.0));
        float caAmt = (0.0012 + 0.0035 * sat(uFx.x)) * max(shimmer, 0.0);
        vec3 scene = sampleSceneCA(suv, caAmt, aspect, blurR);
        vec3 rimAdd = uTransRim.rgb * (rimGlow * 0.80);
        // Vanilla sides are already carried as exact raw sRGB inside hdrTex by composite.fsh
        // (uOpaqueColor is unbound: mainColor is never sampled while mainFbo is bound).
        vec3 colA = applyLook(LA, scene, bloomCol, rimAdd, uv, aspect);
        vec3 colB = applyLook(LB, scene, bloomCol, rimAdd, uv, aspect);
        col = mix(colA, colB, sat(ti.mask));
    } else if (splitActive) {
        bool left = uv.x < uSplit.x;
        if (left && uSplit.y < 0.5) {
            col = sat3(rcasSharp(uv)); // vanilla side: exact raw pixels carried in hdrTex
        } else {
            Look L = left ? loadLookPrev() : loadLookCur();
            float tilt = uFx.z >= 0.0 ? uFx.z : L.tilt;
            vec3 scene = sampleSceneCA(uv, caIdle, aspect, tiltRadius(tilt, uv));
            col = applyLook(L, scene, bloomCol, vec3(0.0), uv, aspect);
        }
        col = applySplitDivider(col, uv);
    } else {
        Look L = loadLookCur();
        float tilt = uFx.z >= 0.0 ? uFx.z : L.tilt;
        vec3 scene = sampleSceneCA(uv, caIdle, aspect, tiltRadius(tilt, uv));
        col = applyLook(L, scene, bloomCol, vec3(0.0), uv, aspect);
    }
    fragColor = vec4(clean01(col), 1.0);
}
