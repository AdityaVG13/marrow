#version 410 core
// ============================================================================
// Bloodstream v3 - final_hdr.fsh
// Full-res HDR finishing pass -> mainFbo (NEVER binds or reads mainDepthTex!).
// Fixed sampler units:
//   uHdr   = 0 (linear HDR scene, GL_R11F_G11F_B10F)
//   uBloom = 4 (4-level Karis Kawase bloom pyramid, 1/4 res)
//   uNoise = 7 (blood_noise.png, 256x256 REPEAT)
//
// Pipeline: linear HDR (+ optional tilt-shift DOF) + wide 4-level bloom
//   + subtle warm solar lens flare -> exposure (frame[14].x) -> per-pack
//   linear HDR tonemap (0 vanilla soft clamp, 1 Reinhard, 2 ACES fitted,
//   3 AgX minimal, 4 BSL warm creamy Filmic, 5 Uncharted2 Hable; fx.w override)
//   -> single pow(c, 1/2.2) -> contrast/saturation/vibrance -> optional cel_bands
//   -> vignette -> 6 generic transitions & V split-screen -> subtle 8-bit dither.
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;
uniform sampler2D uBloom;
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

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 c) { return clamp(c, vec3(0.0), vec3(1.0)); }
vec3 toLin(vec3 c) { c = sat3(c); return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec2 safeNorm2(vec2 v, vec2 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 finite01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

struct Look {
    float idx;
    vec4 fb;   // (exposure, bloomThresh, bloomIntensity, godrayIntensity)
    vec4 grad; // (contrast, saturation, vibrance, vignette)
    vec3 sunCol;
    float cel;
    float tilt;
    int tonemap;
    float lensFlare;
};

Look loadLookCur() {
    Look l;
    l.idx = ctrl.x;
    l.fb = frame[14];
    l.grad = frame[15];
    l.sunCol = toLin(frame[0].rgb);
    l.cel = style[3].x;
    l.tilt = style[3].y;
    l.tonemap = int(clamp(floor(style[3].w + 0.5), 0.0, 5.0));
    l.lensFlare = clamp(extra[9].w, 0.0, 1.0);
    return l;
}

Look loadLookPrev() {
    Look l;
    l.idx = ctrl.y;
    l.fb = prevFrame[14];
    l.grad = prevFrame[15];
    l.sunCol = toLin(prevFrame[0].rgb);
    l.cel = prevStyle[3].x;
    l.tilt = prevStyle[3].y;
    l.tonemap = int(clamp(floor(prevStyle[3].w + 0.5), 0.0, 5.0));
    l.lensFlare = clamp(extra[14].w, 0.0, 1.0);
    return l;
}

// ---- 6 generic transitions (depth-free; identical mask across sky & final) ----
struct TransInfo {
    float mask;
    float rim;
    float x;
    vec2 dir;
};

TransInfo computeTrans(vec2 uv, float aspect, float time) {
    TransInfo ti;
    ti.mask = 1.0; ti.rim = 0.0; ti.x = 4.0; ti.dir = vec2(0.0, 1.0);
    float p = sat(trans.x);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
    vec2 radDir = safeNorm2(uv - 0.5, vec2(0.0, 1.0));
    float s = 0.0;
    float band = rw;
    vec2 dir = radDir;
    bool useFront = true;

    if (mode == 0) {
        // 0: Instant cut
        useFront = false;
        ti.mask = step(0.5, p);
        ti.x = (p - 0.5) * 2.0 / max(rw, 1e-3);
        ti.rim = exp(-ti.x * ti.x * 2.0);
    } else if (mode == 1) {
        // 1: Pulse Wave (expanding perspective-biased shockwave, no depth sampler)
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q) / max(0.5 * length(vec2(aspect, 1.0)), 1e-4);
        float wn = textureLod(uNoise, uv * 2.2 + vec2(time * 0.03, -time * 0.02), 0.0).g;
        float d = sqrt(clamp((r * 0.82 + (uv.y - 0.25) * 0.24 + (wn - 0.5) * 0.06) / 1.25, 0.0, 1.0));
        band = rw * 1.4;
        s = d - (p * (1.0 + 2.0 * band) - band);
        dir = radDir;
    } else if (mode == 2) {
        // 2: Artery Wipe (diagonal noise curtain)
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        band = rw * 0.55;
        s = d - mix(-0.38, 1.38, p);
        dir = vec2(0.932, -0.362);
    } else if (mode == 3) {
        // 3: Iris Portal (radial lens)
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        s = r - (p * (rMax + 2.0 * band) - band);
        dir = r > 1e-4 ? (q / r) : radDir;
    } else if (mode == 4) {
        // 4: Dissolve (Worley/fBM morph with glowing rim)
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        band = rw * 0.42;
        s = n - mix(-0.20, 1.20, p);
        dir = safeNorm2(vec2(w1.r, w1.g) - 0.5, vec2(0.0, 1.0));
    } else {
        // 5: Crossfade
        useFront = false;
        ti.mask = smoothstep(0.0, 1.0, p);
        ti.x = 4.0;
        ti.rim = 0.0;
    }

    if (useFront) {
        ti.x = s / max(band, 1e-4);
        ti.rim = exp(-ti.x * ti.x * 1.7);
        ti.mask = 1.0 - smoothstep(-band, band, s);
        ti.dir = dir;
    }
    return ti;
}

// ---- Linear HDR -> display-linear [0, 1] tonemappers (followed by single pow 1/2.2) ----
vec3 acesNarkowicz(vec3 x) {
    x = max(x, vec3(0.0));
    return sat3((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14));
}

vec3 agxDefaultContrastApprox(vec3 x) {
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    return 15.5 * x4 * x2 - 40.14 * x4 * x + 31.96 * x4 - 6.868 * x2 * x + 0.4298 * x2 + 0.1191 * x - 0.00232;
}

vec3 agxMinimalLinear(vec3 c) {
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
    c = sat3(agxMatInv * c);
    // AgX polynomial outputs gamma-encoded sRGB; invert to display-linear for single EOTF.
    return pow(c, vec3(2.2));
}

// BSL warm creamy Filmic (preserves lush warm golden-peach highlights & sky chroma).
vec3 bslWarmFilmic(vec3 c) {
    c = max(c, vec3(0.0));
    float l = luma(c);
    vec3 warmCream = vec3(l) * vec3(1.06, 1.00, 0.88);
    vec3 x = mix(c, warmCream, smoothstep(1.35, 7.5, l) * 0.44);
    return sat3((x * (2.18 * x + 0.10)) / (x * (2.08 * x + 0.90) + 0.14));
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

vec3 tonemapHdr(vec3 c, int mode, bool isVanillaSlot) {
    c = max(c, vec3(0.0));
    if (mode == 0) {
        if (isVanillaSlot) return sat3(c);
        // Vanilla soft clamp: identity below 0.88, smooth shoulder above so HDR highlights roll cleanly.
        vec3 over = max(c - vec3(0.88), vec3(0.0));
        return sat3(min(c, vec3(0.88)) + (over / (1.0 + over * 8.3333)) * 0.12);
    } else if (mode == 1) {
        return sat3((c / (1.0 + c)) * 1.08);
    } else if (mode == 2) {
        return acesNarkowicz(c * 0.85);
    } else if (mode == 3) {
        return agxMinimalLinear(c * 0.95);
    } else if (mode == 4) {
        return bslWarmFilmic(c);
    }
    vec3 curr = hablePiece(c * 2.5);
    vec3 white = hablePiece(vec3(11.2));
    return sat3(curr / max(white, vec3(1e-4)));
}

vec3 linToSrgb(vec3 c) {
    return pow(clamp(c, vec3(0.0), vec3(1.0)), vec3(1.0 / 2.2));
}

// Contrast, saturation, vibrance, and optional hue-preserving cel_bands in sRGB.
vec3 applyGradeSrgb(vec3 c, vec4 grad, float celBands) {
    c = sat3(c);
    // Smooth shadow-preserving S-curve contrast (never crushes dark foliage to bin 0!)
    float contrast = clamp(grad.x, 0.2, 3.0);
    float cAmt = clamp(contrast - 1.0, -0.5, 0.8);
    if (cAmt > 0.001) {
        vec3 sc = c * c * (3.0 - 2.0 * c);
        c = mix(c, sc, cAmt * 0.65);
    } else if (cAmt < -0.001) {
        c = sat3(mix(vec3(0.5), c, contrast));
    }
    float l = luma(c);
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    float satNow = mx > 1e-4 ? (mx - mn) / mx : 0.0;
    float boost = max(grad.y, 0.0) * (1.0 + max(grad.z, 0.0) * (1.0 - satNow));
    // Taper saturation boost smoothly in deep shadows so blue channel of leaves never clips to 0
    float darkSatFade = smoothstep(0.08, 0.30, l);
    float effBoost = mix(min(boost, 1.0), boost, darkSatFade);
    c = sat3(mix(vec3(l), c, effBoost));
    if (celBands > 1.5) {
        float bands = clamp(celBands, 2.0, 12.0);
        float cl = luma(c);
        float tq = cl * bands;
        float q = (floor(tq) + smoothstep(0.38, 0.62, fract(tq))) / bands;
        float nl = mix(cl, q, 0.72);
        c = sat3(c * (nl / max(cl, 1e-4)));
    }
    return c;
}

float vignetteMask(vec2 uv, float aspect, float vigAmt) {
    if (vigAmt <= 0.001) return 1.0;
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = sat(length(vc) * 1.3);
    return 1.0 - clamp(vigAmt, 0.0, 1.0) * smoothstep(0.28, 0.95, v);
}

vec3 fetchHdr(vec2 uv) {
    vec3 c = textureLod(uHdr, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb;
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return max(c, vec3(0.0));
}

// Smooth 5-tap bilinear sample from 1/4-res 4-level bloom pyramid.
vec3 sampleBloom(vec2 uv) {
    vec2 ts = 1.0 / max(vec2(textureSize(uBloom, 0)), vec2(1.0));
    vec3 c = textureLod(uBloom, clamp(uv, vec2(0.0), vec2(1.0)), 0.0).rgb * 0.40;
    c += textureLod(uBloom, clamp(uv + vec2( ts.x,  ts.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-ts.x,  ts.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2( ts.x, -ts.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    c += textureLod(uBloom, clamp(uv + vec2(-ts.x, -ts.y), vec2(0.0), vec2(1.0)), 0.0).rgb * 0.15;
    return max(c, vec3(0.0));
}

float ghostBokeh(vec2 uv, vec2 pos, float radius, float aspect) {
    float d = length((uv - pos) * vec2(aspect, 1.0)) / max(radius, 1e-4);
    float disc = 1.0 - smoothstep(0.70, 1.08, d);
    float ring = exp(-pow((d - 0.84) / 0.18, 2.0)) * 0.45;
    return disc * 0.55 + ring;
}

// Subtle warm solar lens flare (3 radial bokeh ghosts along sun -> center axis).
// Auto-occluded via uBloom/uHdr luminance at sunScreen.xy (never needs depth!).
vec3 evalLensFlare(vec2 uv, float aspect, float strength, vec3 sunCol, bool bloomOn) {
    if (strength <= 0.01 || sunScreen.z <= 0.001 || abs(worldState.w) > 0.5 || playerState.x > 0.5) {
        return vec3(0.0);
    }
    vec2 sunUv = sunScreen.xy;
    if (sunUv.x < -0.25 || sunUv.x > 1.25 || sunUv.y < -0.25 || sunUv.y > 1.25) return vec3(0.0);
    float sunUp = smoothstep(-0.02, 0.14, sunDirWorld.y);
    float rainFade = 1.0 - sat(worldState.y) * 0.85;
    if (sunUp * rainFade <= 0.005) return vec3(0.0);

    vec2 probeUv = clamp(sunUv, vec2(0.0), vec2(1.0));
    float sunLum = bloomOn ? luma(textureLod(uBloom, probeUv, 0.0).rgb) : luma(fetchHdr(probeUv));
    float occ = smoothstep(0.35, 2.4, sunLum);
    if (occ <= 0.005) return vec3(0.0);

    vec2 axis = vec2(0.5) - sunUv;
    float edgeFade = sat(sunScreen.z) * smoothstep(1.30, 0.12, length(axis));
    float g1 = ghostBokeh(uv, sunUv + axis * 0.72, 0.038, aspect);
    float g2 = ghostBokeh(uv, sunUv + axis * 1.38, 0.026, aspect);
    float g3 = ghostBokeh(uv, sunUv + axis * 1.82, 0.064, aspect);
    vec3 sunHue = mix(sunCol / max(luma(sunCol), 0.08), vec3(1.0, 0.94, 0.82), 0.55);
    vec3 flare = g1 * vec3(1.0, 0.86, 0.62) * 0.55
               + g2 * vec3(0.58, 0.94, 0.86) * 0.42
               + g3 * vec3(1.0, 0.74, 0.48) * 0.32;
    return flare * sunHue * (strength * 0.30 * occ * edgeFade * sunUp * rainFade);
}

float tiltRadius(float tilt, vec2 uv) {
    if (tilt <= 0.001) return 0.0;
    return sat(tilt) * smoothstep(0.16, 0.46, abs(uv.y - 0.5)) * 0.0095;
}

vec3 fetchScene(vec2 uv, float blurR, float ca, float aspect) {
    if (blurR <= 0.0005 && ca <= 1e-5) {
        return fetchHdr(uv);
    }
    vec3 c = fetchHdr(uv);
    if (blurR > 0.0005) {
        vec2 r = vec2(blurR / max(aspect, 0.3), blurR) * 0.7071;
        vec3 b = fetchHdr(uv + vec2( r.x,  r.y))
               + fetchHdr(uv + vec2(-r.x,  r.y))
               + fetchHdr(uv + vec2( r.x, -r.y))
               + fetchHdr(uv + vec2(-r.x, -r.y));
        c = c * 0.36 + b * 0.16;
    }
    if (ca > 1e-5) {
        vec2 d = (uv - 0.5) * vec2(aspect, 1.0);
        vec2 off = (uv - 0.5) * (dot(d, d) * ca);
        c.r = fetchHdr(uv + off).r;
        c.b = fetchHdr(uv - off).b;
    }
    return c;
}

vec3 applyLook(Look L, vec3 hdr, vec3 blm, vec3 rimAdd, vec2 uv, float aspect, bool bloomOn) {
    bool isVanilla = L.idx < 0.5;
    // Soft-compress ultra-hot multi-mip sum so diamond sun stays razor-sharp inside a creamy halo.
    // Soft-balanced 4-level pyramid sum: huge creamy halo while keeping diamond sun razor-sharp.
    vec3 c = hdr + blm * (max(L.fb.z, 0.0) * 0.25) + max(rimAdd, vec3(0.0));
    if (!isVanilla && L.lensFlare > 0.01) {
        c += evalLensFlare(uv, aspect, L.lensFlare, L.sunCol, bloomOn);
    }
    // Optical lens vignette applied in linear HDR pre-tonemap so blazing sun & glints stay pure 255!
    if (!isVanilla) {
        float vm = vignetteMask(uv, aspect, L.grad.w);
        c *= mix(1.0, vm, 0.88);
    }
    c *= max(L.fb.x, 0.0);
    int mode = fx.w >= 0.0 ? int(clamp(floor(fx.w + 0.5), 0.0, 5.0)) : L.tonemap;
    c = tonemapHdr(c, mode, isVanilla);
    vec3 s = linToSrgb(c);
    float cel = fx.y >= 0.5 ? fx.y : L.cel;
    if (!isVanilla) {
        s = applyGradeSrgb(s, L.grad, cel);
    }
    return sat3(s);
}

vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = screenSize.z > 1e-6 ? screenSize.z : (1.0 / 2560.0);
    float px = abs(uv.x - split.x) / invW;
    float core = 1.0 - smoothstep(0.35, 1.05, px); // crisp 2px divider
    float glow = exp(-px * px * 0.040);
    vec3 glowC = transRim.rgb * max(transRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    bool bloomOn = (extra[16].y < 0.5) || (extra[16].z > 0.5);
    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    vec3 col;

    if (!transActive && !splitActive) {
        // Zero-idle-cost fast path.
        Look L = loadLookCur();
        float tilt = fx.z >= 0.0 ? fx.z : L.tilt;
        float ca = sat(fx.x) * 0.0035;
        vec3 hdr = fetchScene(uv, tiltRadius(tilt, uv), ca, aspect);
        vec3 blm = (bloomOn && L.fb.z > 0.001) ? sampleBloom(uv) : vec3(0.0);
        col = applyLook(L, hdr, blm, vec3(0.0), uv, aspect, bloomOn);
    } else if (splitActive && !transActive) {
        Look L = (uv.x < split.x) ? loadLookPrev() : loadLookCur();
        float tilt = fx.z >= 0.0 ? fx.z : L.tilt;
        float ca = sat(fx.x) * 0.0035;
        vec3 hdr = fetchScene(uv, tiltRadius(tilt, uv), ca, aspect);
        vec3 blm = (bloomOn && L.fb.z > 0.001) ? sampleBloom(uv) : vec3(0.0);
        col = applyLook(L, hdr, blm, vec3(0.0), uv, aspect, bloomOn);
        col = applySplitDivider(col, uv);
    } else {
        float time = cameraPos.w;
        TransInfo ti = computeTrans(uv, aspect, time);
        Look LA = loadLookPrev();
        Look LB = loadLookCur();
        float rimGlow = ti.rim * max(transRim.a, 0.0);
        float rippleAmt = (0.009 + 0.024 * sat(fx.x)) * ti.rim * (0.35 + 0.65 * sat(transRim.a));
        vec2 suv = clamp(uv + ti.dir * (sin(ti.x * 6.0 - time * 9.0) * rippleAmt), vec2(0.0), vec2(1.0));
        float tilt = fx.z >= 0.0 ? fx.z : mix(LA.tilt, LB.tilt, ti.mask);
        float ca = (0.0010 + 0.0032 * sat(fx.x)) * (1.0 + rimGlow * 1.6);
        vec3 hdr = fetchScene(suv, tiltRadius(tilt, uv), ca, aspect);
        vec3 blm = (bloomOn && (LA.fb.z > 0.001 || LB.fb.z > 0.001)) ? sampleBloom(suv) : vec3(0.0);
        vec3 rimAdd = transRim.rgb * (rimGlow * 0.75);
        vec3 colA = applyLook(LA, hdr, blm, rimAdd, uv, aspect, bloomOn);
        vec3 colB = applyLook(LB, hdr, blm, rimAdd, uv, aspect, bloomOn);
        col = mix(colA, colB, sat(ti.mask));
    }

    // Subtle 8-bit IGN dither eliminates sky gradient banding.
    float dither = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) - 0.5;
    col += dither * (1.0 / 255.0);
    fragColor = vec4(finite01(col), 1.0);
}
