#version 410 core
// ============================================================================
// Bloodstream v3 - clouds_half.fsh
// Half-res (0.5x, e.g. 1280x832) GL_RGBA16F 3D raymarched & DDA voxel clouds.
// Output:
//   .rgb = premultiplied LINEAR HDR cloud radiance (clamped <= 16.0)
//   .a   = transmittance in [0, 1] (1.0 = clear sky, 0.0 = opaque cloud)
// Fixed sampler unit: uNoise = 7 (256x256 tileable RGBA8: R=value16, G=fBM4/8/16,
//   B=Worley8, A=IGN).
//
// 6 distinct 3D cloud archetypes (extra[10].y = cloud_v3_style):
//   1 = voxel_3d       (Complementary Reimagined, Miniature, Potato) - 10-step 3D DDA
//   2 = puffy_bsl      (BSL)                                         - 8-step smooth pillows
//   3 = wispy_unbound  (Complementary Unbound, Mellow)               - 8-step layered stratus
//   4 = cumulus_bliss  (Bliss, Photon, MakeUp)                       - 10-step eroded cumulus
//   5 = storm_spooky   (Spooklementary, Insanity, Hysteria)          - 8-step dark storm deck
//   6 = pillow_classic (BSL Classic)                                 - 8-step beveled grid pillows
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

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

const float PI = 3.14159265359;
const mat2 ROT1 = mat2(0.80, -0.60, 0.60, 0.80);
const mat2 ROT2 = mat2(0.5403, -0.8415, 0.8415, 0.5403);
const float PLANET_R = 18000.0;

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 c) { return clamp(c, vec3(0.0), vec3(1.0)); }
vec3 toLin(vec3 c) { c = sat3(c); return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 finiteClamp(vec3 c, float hi) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(hi));
}

// Henyey-Greenstein phase function (normalized).
float hgPhase(float cosTheta, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * cosTheta, 1e-3);
    return (1.0 - g2) / (4.0 * PI * denom * sqrt(denom));
}

// Dual-lobe HG scaled around ~1.0 for clean artistic HDR lighting.
float cloudPhase(float cosTheta, float gFwd, float gBack, float blend) {
    float fwd = hgPhase(cosTheta, gFwd) * (4.0 * PI);
    float bck = hgPhase(cosTheta, gBack) * (4.0 * PI);
    return mix(bck, fwd, blend);
}

// Distance from origin (at altitude 0 on sphere of radius PLANET_R) to shell at height h.
float sphereShellDist(float rdY, float h) {
    float b = PLANET_R * rdY;
    float c = 2.0 * PLANET_R * h + h * h;
    return max(sqrt(max(b * b + c, 0.0)) - b, 0.0);
}

struct CloudPack {
    float idx;
    vec3 sunCol; float sunI;
    vec3 moonCol; float moonI;
    vec3 skyHor;
    vec3 fogCol;
    vec3 ambSky;
    vec3 cloudLit; float cov;
    vec3 cloudShad; float height;
    float speed;
    float density;
    float softness;
    float thickness;
    float brightness;
    float shadowDark;
    float scale;
    float hazeWarmth;
    int style;
};

int mapLegacyStyle(float s) {
    int ls = int(floor(s + 0.5));
    if (ls <= 0) return 0;
    if (ls == 1) return 1;
    if (ls == 2) return 3;
    if (ls == 3) return 2;
    return 4;
}

CloudPack loadPackCur() {
    CloudPack p;
    p.idx = ctrl.x;
    p.sunCol = toLin(frame[0].rgb); p.sunI = frame[0].a;
    p.moonCol = toLin(frame[1].rgb); p.moonI = frame[1].a;
    p.ambSky = toLin(frame[2].rgb);
    p.skyHor = toLin(frame[5].rgb);
    p.fogCol = toLin(frame[6].rgb);
    p.cloudLit = toLin(frame[7].rgb); p.cov = sat(frame[7].a);
    p.cloudShad = toLin(frame[8].rgb); p.height = frame[8].a > 16.0 ? frame[8].a : 192.0;
    p.speed = style[0].y;
    p.density = sat(style[0].z);
    p.softness = sat(style[0].w);
    bool hasV3 = (extra[6].z + extra[7].x + extra[10].x) > 0.01;
    if (hasV3) {
        p.thickness = clamp(extra[7].x, 0.3, 2.5);
        p.brightness = clamp(extra[7].y, 0.4, 2.2);
        p.shadowDark = clamp(extra[7].z, 0.15, 0.95);
        p.scale = clamp(extra[7].w, 0.4, 2.5);
        p.style = int(clamp(floor(extra[10].y + 0.5), 0.0, 6.0));
        p.hazeWarmth = clamp(extra[10].z, 0.0, 1.5);
    } else {
        p.thickness = 1.0; p.brightness = 1.15; p.shadowDark = 0.55; p.scale = 1.0;
        p.style = mapLegacyStyle(style[0].x);
        p.hazeWarmth = 0.55;
    }
    return p;
}

CloudPack loadPackPrev() {
    CloudPack p;
    p.idx = ctrl.y;
    p.sunCol = toLin(prevFrame[0].rgb); p.sunI = prevFrame[0].a;
    p.moonCol = toLin(prevFrame[1].rgb); p.moonI = prevFrame[1].a;
    p.ambSky = toLin(prevFrame[2].rgb);
    p.skyHor = toLin(prevFrame[5].rgb);
    p.fogCol = toLin(prevFrame[6].rgb);
    p.cloudLit = toLin(prevFrame[7].rgb); p.cov = sat(prevFrame[7].a);
    p.cloudShad = toLin(prevFrame[8].rgb); p.height = prevFrame[8].a > 16.0 ? prevFrame[8].a : 192.0;
    p.speed = prevStyle[0].y;
    p.density = sat(prevStyle[0].z);
    p.softness = sat(prevStyle[0].w);
    bool hasV3 = (extra[11].z + extra[12].x + extra[15].x) > 0.01;
    if (hasV3) {
        p.thickness = clamp(extra[12].x, 0.3, 2.5);
        p.brightness = clamp(extra[12].y, 0.4, 2.2);
        p.shadowDark = clamp(extra[12].z, 0.15, 0.95);
        p.scale = clamp(extra[12].w, 0.4, 2.5);
        p.style = int(clamp(floor(extra[15].y + 0.5), 0.0, 6.0));
        p.hazeWarmth = clamp(extra[15].z, 0.0, 1.5);
    } else {
        p.thickness = 1.0; p.brightness = 1.15; p.shadowDark = 0.55; p.scale = 1.0;
        p.style = mapLegacyStyle(prevStyle[0].x);
        p.hazeWarmth = 0.55;
    }
    return p;
}

// Screen-space transition mask (matches final_hdr.fsh & sky_full.fsh, no depth).
float computeTransMask(vec2 uv, float aspect, float time) {
    float p = sat(trans.x);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
    if (mode == 0) return step(0.5, p);
    if (mode == 5) return smoothstep(0.0, 1.0, p);
    float s = 0.0;
    float band = rw;
    if (mode == 1) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q) / max(0.5 * length(vec2(aspect, 1.0)), 1e-4);
        float wn = textureLod(uNoise, uv * 2.2 + vec2(time * 0.03, -time * 0.02), 0.0).g;
        float d = sqrt(clamp((r * 0.82 + (uv.y - 0.25) * 0.24 + (wn - 0.5) * 0.06) / 1.25, 0.0, 1.0));
        band = rw * 1.4;
        s = d - (p * (1.0 + 2.0 * band) - band);
    } else if (mode == 2) {
        float n1 = textureLod(uNoise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(uNoise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        band = rw * 0.55;
        s = d - mix(-0.38, 1.38, p);
    } else if (mode == 3) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        s = r - (p * (rMax + 2.0 * band) - band);
    } else {
        vec4 w1 = textureLod(uNoise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(uNoise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        band = rw * 0.42;
        s = n - mix(-0.20, 1.20, p);
    }
    return 1.0 - smoothstep(-band, band, s);
}

// ============================================================================
// Shared rotated noise helpers (uNoise.g is 3-oct fBM, p25=0.45, p50=0.53, p75=0.62)
// ============================================================================
float cellField(vec2 ci) {
    float n1 = textureLod(uNoise, ci * 0.038 + vec2(0.281, 0.643), 0.0).g;
    float n2 = textureLod(uNoise, (ROT1 * ci) * 0.068 + vec2(0.613, 0.191), 0.0).g;
    return n1 * 0.64 + n2 * 0.36;
}

float cellOccHard(vec2 ci, float thr) {
    return step(thr, cellField(ci));
}

// Style 2: Puffy BSL (distinct billowy cumulus puffs with crisp sunlit edges)
float densBsl(vec2 xz, float h, float cov) {
    float prof = smoothstep(0.0, 0.20, h) * smoothstep(1.0, 0.36, h);
    if (prof <= 0.001) return 0.0;
    vec2 p = xz * 0.00162 + vec2(0.47, 0.28);
    float n1 = textureLod(uNoise, p, 0.0).g;
    float n2 = textureLod(uNoise, ROT1 * p * 2.08 + vec2(0.371, 0.719) + vec2(h * 0.028, -h * 0.018), 0.0).g;
    float base = n1 * 0.58 + n2 * 0.42;
    float thr = mix(0.63, 0.43, cov) + h * 0.075;
    float shape = smoothstep(thr, thr + 0.12, base);
    if (shape <= 0.001) return 0.0;
    // Single-tap Worley+value puff sculpting carves distinct rounded cumulus domes along edges
    vec4 puff = textureLod(uNoise, ROT2 * p * 3.85 + vec2(0.613, 0.197) + vec2(-h * 0.035, h * 0.025), 0.0);
    float billow = (1.0 - puff.b) * 0.62 + puff.r * 0.38;
    float carve = (0.34 + 0.40 * h) * (1.0 - shape * 0.58);
    return smoothstep(0.06, 0.56, shape - billow * carve) * prof;
}

// Style 3: Wispy Unbound (soft silky cottony layered stratus-cumulus — zero streaks, zero grain)
float densUnbound(vec2 xz, float h, float cov) {
    float prof = smoothstep(0.0, 0.28, h) * smoothstep(1.0, 0.28, h);
    if (prof <= 0.001) return 0.0;
    vec2 p = xz * 0.00112 + vec2(0.23, 0.61);
    float n1 = textureLod(uNoise, p, 0.0).g;
    float n2 = textureLod(uNoise, ROT1 * p * 2.05 + vec2(0.513, 0.271), 0.0).g;
    float n3 = textureLod(uNoise, ROT2 * p * 3.90 + vec2(0.73, 0.19), 0.0).r;
    float base = n1 * 0.62 + n2 * 0.32 + n3 * 0.06;
    float thr = mix(0.60, 0.37, cov) + h * 0.050;
    return smoothstep(thr, thr + 0.28, base) * prof;
}

// Style 4: Cumulus Bliss (10-15 photographic billowy cumulus clouds with soft wispy edges)
float densBliss(vec2 xz, float h, float cov) {
    float prof = smoothstep(0.0, 0.24, h) * smoothstep(1.0, 0.38, h);
    if (prof <= 0.001) return 0.0;
    vec2 p = xz * 0.00192 + vec2(0.37, 0.19);
    float n1 = textureLod(uNoise, p, 0.0).g;
    float n2 = textureLod(uNoise, ROT1 * p * 2.10 + vec2(0.419, 0.617) + h * 0.03, 0.0).g;
    float base = n1 * 0.60 + n2 * 0.40;
    float thr = mix(0.61, 0.40, cov) + h * 0.075;
    float shape = sat((base - thr) / 0.19);
    if (shape <= 0.001) return 0.0;
    vec4 det1 = textureLod(uNoise, ROT2 * p * 3.70 + vec2(0.173, 0.829) - vec2(h * 0.04, -h * 0.03), 0.0);
    float det2 = textureLod(uNoise, ROT1 * p * 8.40 + vec2(0.611, 0.237), 0.0).r;
    float billow = (1.0 - det1.b) * 0.44 + det1.r * 0.32 + det2 * 0.24;
    float edgeMask = 1.0 - shape * 0.56;
    float eroded = shape - billow * 0.50 * edgeMask * (0.45 + 0.58 * h);
    return sat(eroded * 2.25) * prof;
}

// Style 5: Storm Spooky / Hysteria / Insanity (broad smooth billowing deck, zero streaks, zero noise)
float densStorm(vec2 xz, float h, float cov, float sunHoleBias) {
    float prof = smoothstep(0.0, 0.28, h) * smoothstep(1.0, 0.32, h);
    if (prof <= 0.001) return 0.0;
    vec2 p = xz * 0.00105 + vec2(0.19, 0.44);
    float n1 = textureLod(uNoise, p, 0.0).g;
    float n2 = textureLod(uNoise, ROT1 * p * 2.08 + vec2(0.613, 0.317), 0.0).g;
    float billow = n1 * 0.66 + n2 * 0.34;
    float thr = mix(0.60, 0.34, cov) + sunHoleBias * 0.14 + h * 0.040;
    return smoothstep(thr, thr + 0.30, billow) * prof;
}

// Style 6: Pillow Classic (grid-quantized soft rounded beveled marshmallow clouds)
float densPillow(vec2 xz, float h, float cov, float scale) {
    float prof = smoothstep(0.0, 0.42, h) * smoothstep(1.0, 0.46, h);
    if (prof <= 0.001) return 0.0;
    float cell = 21.5 / max(scale, 0.4);
    vec2 gp = xz / cell - 0.5;
    vec2 ci = floor(gp);
    vec2 f = fract(gp);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float thr = mix(0.70, 0.51, cov);
    float o00 = smoothstep(thr - 0.032, thr + 0.032, cellField(ci + vec2(0.0, 0.0)));
    float o10 = smoothstep(thr - 0.032, thr + 0.032, cellField(ci + vec2(1.0, 0.0)));
    float o01 = smoothstep(thr - 0.032, thr + 0.032, cellField(ci + vec2(0.0, 1.0)));
    float o11 = smoothstep(thr - 0.032, thr + 0.032, cellField(ci + vec2(1.0, 1.0)));
    float m = mix(mix(o00, o10, u.x), mix(o01, o11, u.x), u.y);
    float bevel = 0.38 + 0.24 * pow(abs(h * 2.0 - 1.0), 1.7);
    return smoothstep(bevel - 0.14, bevel + 0.16, m) * prof;
}

// ============================================================================
// Style 1: Exact 10-step 3D extruded blocky voxel clouds (Complementary Reimagined)
// ============================================================================
vec4 evalVoxel3D(CloudPack P, vec3 rd, vec3 sunDir, vec3 lightDir, float time, float day, float rain) {
    float baseAlt = max(P.height - 64.0, 90.0);
    float altNorm = 140.0 / baseAlt;
    float yMin = P.height;
    float thick = (9.5 * P.thickness) / altNorm;
    float yMax = yMin + thick;
    float camY = cameraPos.y;
    if (camY >= yMax) return vec4(0.0, 0.0, 0.0, 1.0);

    float invRy = 1.0 / max(rd.y, 0.035);
    float t0 = max((yMin - camY) * invRy, 0.0);
    float t1 = (yMax - camY) * invRy;
    if (t1 <= t0) return vec4(0.0, 0.0, 0.0, 1.0);

    float cell = (18.5 / max(P.scale, 0.4)) / altNorm;
    vec2 wind = vec2(time * P.speed * 1.4, time * P.speed * 0.45);
    vec2 startXZ = (cameraPos.xz + rd.xz * t0 + wind) / cell;
    vec2 dirXZ = rd.xz / cell;

    vec2 ci = floor(startXZ);
    vec2 f = startXZ - ci;
    float thr = mix(0.69, 0.48, P.cov);

    bool hit = false;
    bool hitBottom = false;
    vec3 hitN = vec3(0.0, -1.0, 0.0);
    float tHit = t0;

    if (cellOccHard(ci, thr) > 0.5) {
        hit = true;
        hitBottom = true;
        hitN = vec3(0.0, -1.0, 0.0);
        tHit = t0;
    } else {
        vec2 stepD = vec2(dirXZ.x >= 0.0 ? 1.0 : -1.0, dirXZ.y >= 0.0 ? 1.0 : -1.0);
        vec2 tDelta = abs(vec2(
            abs(dirXZ.x) > 1e-6 ? 1.0 / dirXZ.x : 1e6,
            abs(dirXZ.y) > 1e-6 ? 1.0 / dirXZ.y : 1e6
        ));
        vec2 tMax = vec2(
            (dirXZ.x >= 0.0 ? (1.0 - f.x) : f.x) * tDelta.x,
            (dirXZ.y >= 0.0 ? (1.0 - f.y) : f.y) * tDelta.y
        );
        float tCur = t0;
        for (int i = 0; i < 10; i++) {
            if (tMax.x < tMax.y) {
                tCur = t0 + tMax.x;
                tMax.x += tDelta.x;
                ci.x += stepD.x;
                hitN = vec3(-stepD.x, 0.0, 0.0);
            } else {
                tCur = t0 + tMax.y;
                tMax.y += tDelta.y;
                ci.y += stepD.y;
                hitN = vec3(0.0, 0.0, -stepD.y);
            }
            if (tCur >= t1) break;
            if (cellOccHard(ci, thr) > 0.5) {
                hit = true;
                tHit = tCur;
                break;
            }
        }
    }

    if (!hit) return vec4(0.0, 0.0, 0.0, 1.0);

    float yHit = camY + rd.y * tHit;
    float h = sat((yHit - yMin) / max(thick, 1e-3));

    // 2-step directional Beer-Lambert self-shadowing toward sunDirWorld.xyz.
    vec2 sStepXZ = (sunDir.xz / max(abs(sunDir.y) + 0.38, 0.38)) * (thick * 0.45 / cell);
    float s1 = cellOccHard(floor(ci + 0.5 + sStepXZ * 1.0), thr);
    float s2 = cellOccHard(floor(ci + 0.5 + sStepXZ * 2.2), thr);
    float selfShadow = exp(-(s1 * 0.65 + s2 * 0.45));

    // Crisp luminous pastel cloud palette anchored to pack colors (preserves golden/sunset hues).
    vec3 litBase = mix(P.cloudLit, vec3(luma(P.cloudLit)) * vec3(1.02, 0.99, 0.95), 0.22);
    vec3 shadBase = mix(P.cloudShad, vec3(luma(P.cloudShad)) * vec3(0.94, 0.96, 1.05), 0.32);
    float dayScale = 0.24 + 0.76 * day;
    vec3 sunTint = mix(P.sunCol / max(luma(P.sunCol), 0.08), vec3(1.0, 0.96, 0.89), 0.45);
    vec3 litCol = litBase * P.brightness * dayScale * mix(vec3(1.0), sunTint, 0.35 * day)
                + P.moonCol * P.moonI * (1.0 - day) * 0.22;
    vec3 shadCol = mix(shadBase, litBase * 0.52, 0.18) * mix(0.28, 0.96, P.shadowDark) * dayScale
                 + P.moonCol * (1.0 - day) * 0.045;

    float cosS = dot(rd, sunDir);
    float silver = hgPhase(cosS, 0.74) * (4.0 * PI) * 0.08 * day * (1.0 - rain * 0.7);
    vec3 col;
    if (hitBottom) {
        // Clean smooth flat cool-lavender underside (no internal cell grid seams).
        float underLit = sat(0.14 + 0.18 * selfShadow + 0.14 * max(cosS, 0.0));
        col = mix(shadCol * 0.78, litCol * 0.80, underLit);
    } else {
        // Crisp 3D vertical wall: warm luminous sun-facing side vs soft cool-lavender shaded side.
        float ndl = dot(hitN, sunDir);
        float sunFace = sat(ndl * 0.82 + 0.25);
        float topRim = smoothstep(0.55, 1.0, h);
        float wallLit = sat(0.16 + sunFace * (0.45 + 0.32 * selfShadow) + h * 0.28 + topRim * 0.26);
        col = mix(shadCol * 0.82, litCol * 1.24, wallLit);
        // Subtle warm bounce on sun-facing vertical wall & cool-lavender tint on shaded wall.
        col *= mix(vec3(0.93, 0.96, 1.05), vec3(1.05, 0.99, 0.92), sat(ndl * 0.5 + 0.5));
        col += litCol * topRim * 0.22;
    }

    col += sunTint * (silver * (0.35 + 0.65 * selfShadow) * P.brightness);
    // Rain dims & flattens voxel clouds gently.
    col = mix(col, toLin(extra[5].rgb) * (0.55 + 0.35 * h) * dayScale, rain * 0.55);

    // Gentle aerial perspective wash near the horizon so distant islands dissolve smoothly.
    vec3 hazeCol = mix(P.fogCol, P.skyHor, 0.52) * 0.86 * (0.45 + 0.55 * day);
    float distHaze = 1.0 - smoothstep(0.03, 0.24, rd.y);
    col = mix(col, hazeCol, distHaze * 0.34);

    // Respect low cloud_density (e.g. faint translucent Potato clouds) while keeping Comp/Mini crisp
    float alpha = (P.density < 0.65)
        ? mix(0.14, 0.84, P.density / 0.65)
        : mix(0.86, 0.96, (P.density - 0.65) / 0.35);
    return vec4(col * alpha, 1.0 - alpha);
}

// ============================================================================
// Styles 2..6: Volumetric 3D IGN-jittered raymarch + 2-step Beer-Lambert + HG
// ============================================================================
float sampleVolDensity(int st, vec2 xz, float h, CloudPack P, float sunHoleBias) {
    if (st == 2) return densBsl(xz, h, P.cov);
    if (st == 3) return densUnbound(xz, h, P.cov);
    if (st == 4) return densBliss(xz, h, P.cov);
    if (st == 5) return densStorm(xz, h, P.cov, sunHoleBias);
    return densPillow(xz, h, P.cov, P.scale);
}

vec4 evalVolumetric(CloudPack P, vec3 rd, vec3 sunDir, float time, float day, float rain, float ign) {
    int st = P.style;
    // Thin, streak-free physical slab ratios (prevents radial extrusion smear at grazing angles).
    float baseAlt = max(P.height - 64.0, 90.0);
    float altNorm = 140.0 / baseAlt;
    float slabThick = (st == 4) ? 32.0 : (st == 5 ? 16.0 : (st == 2 ? 28.0 : (st == 3 ? 16.0 : 18.0)));
    float thick = slabThick * clamp(P.thickness, 0.5, 1.35);

    // Curved-dome intersection using true rd.y (NEVER clamp rd.y or it causes vertical curtain streaks!).
    float camOff = clamp(cameraPos.y - 64.0, -40.0, baseAlt - 12.0) * altNorm;
    float hMin = max((st == 3 || st == 5 ? 185.0 : 145.0) - camOff, 12.0);
    float hMax = hMin + thick;
    float t0 = sphereShellDist(rd.y, hMin);
    float t1 = sphereShellDist(rd.y, hMax);
    float maxSeg = thick * ((st == 3 || st == 5) ? 2.0 : (st == 6 ? 4.0 : 3.0));
    float tSpan = min(max(t1 - t0, 1.0), maxSeg);

    // 8 steps for Bliss/BSL/Pillow, 6 for crisp thin stratus/storm decks (huge FPS win, zero visual loss)
    int steps = (st == 3 || st == 5) ? 6 : 8;
    float dt = tSpan / float(steps);

    vec2 wind = vec2(time * P.speed * 1.9, time * P.speed * 0.65);
    vec2 camXZ = cameraPos.xz * altNorm + wind;

    float cosS = dot(rd, sunDir);
    // For storm_spooky, subtly thin deck around the sun ray so bright pale sun punches through.
    float sunHoleBias = (st == 5) ? smoothstep(0.86, 0.992, cosS) * day : 0.0;

    // Dual-lobe HG phase tuned per archetype.
    float phase;
    if (st == 4) {
        phase = cloudPhase(cosS, 0.80, -0.22, 0.70);
    } else if (st == 2) {
        phase = cloudPhase(cosS, 0.74, -0.26, 0.62);
    } else if (st == 3) {
        phase = cloudPhase(cosS, 0.74, -0.20, 0.66);
    } else if (st == 5) {
        phase = cloudPhase(cosS, 0.78, -0.15, 0.72);
    } else {
        phase = cloudPhase(cosS, 0.70, -0.25, 0.60);
    }
    phase = min(phase, 4.2);

    // Extinction & shadow step length per archetype (tuned for crisp silky 3D volume).
    float sigmaT = (st == 4) ? 0.145 : (st == 5 ? 0.135 : (st == 2 ? 0.118 : (st == 3 ? 0.125 : 0.125)));
    sigmaT *= mix(0.32, 1.38, P.density) * (1.0 + rain * 0.35) / max(clamp(P.thickness, 0.5, 1.35) * 0.55 + 0.45, 0.5);
    float shadowStep = thick * 0.32;
    vec3 sDir = vec3(sunDir.x, max(sunDir.y, 0.24), sunDir.z);
    sDir = safeNorm(sDir, vec3(0.0, 1.0, 0.0));
    float sScale = (st == 6) ? 1.0 : P.scale;

    // Pack-anchored day/night cloud lighting colors (preserve warm morning & glowing sunset hues).
    float dayScale = 0.22 + 0.78 * day;
    vec3 sunTint = mix(P.sunCol / max(luma(P.sunCol), 0.08), vec3(1.0, 0.95, 0.84), 0.38);
    vec3 litBase = mix(P.cloudLit, vec3(luma(P.cloudLit)) * vec3(1.03, 0.99, 0.93), 0.28);
    vec3 shadBase = mix(P.cloudShad, P.ambSky, 0.18);

    // Archetype-specific shadow hue & contrast refinement (clean undersides, crisp sunlit tops).
    if (st == 2) {
        // BSL: clean soft cool-warm neutral underside (lifts away muddy brown-grey)
        shadBase = mix(shadBase, vec3(luma(shadBase)) * vec3(0.96, 0.97, 1.03), 0.48) * 1.14;
    } else if (st == 3) {
        shadBase = mix(shadBase, vec3(luma(shadBase)) * vec3(0.96, 0.92, 0.98), 0.42) * 0.98; // soft cottony mauve-grey belly
    } else if (st == 4) {
        // Bliss: lift dark belly for photographic soft silver-slate cumulus
        shadBase = mix(shadBase, vec3(luma(shadBase)) * vec3(0.90, 0.95, 1.03), 0.42) * 1.10;
    } else if (st == 5) {
        // Preserve each horror pack's exact warm sepia (Spook) vs olive-grey (Hysteria) vs charcoal (Insanity)
        shadBase = mix(P.cloudShad, P.cloudShad * vec3(0.96, 0.93, 0.90), 0.35) * 0.94;
        litBase = mix(P.cloudLit, P.cloudLit * vec3(1.04, 0.98, 0.92), 0.35);
    } else if (st == 6) {
        shadBase = mix(shadBase, vec3(luma(shadBase)) * vec3(1.03, 0.96, 0.91), 0.50) * 1.00; // dreamy warm-taupe
    }

    vec3 sunLitCol = litBase * sunTint * P.brightness * dayScale * (1.0 - rain * 0.45)
                   + P.moonCol * P.moonI * (1.0 - day) * 0.22;
    vec3 ambCol = shadBase * mix(0.38, 1.18, P.shadowDark) * dayScale
                + P.moonCol * (1.0 - day) * 0.04;
    if (rain > 0.01) {
        vec3 rf = toLin(extra[5].rgb) * dayScale;
        ambCol = mix(ambCol, rf * 0.46, rain * 0.62);
    }

    float msWeight = (st == 5) ? 0.26 : ((st == 2 || st == 6) ? 0.34 : 0.38);
    vec3 accum = vec3(0.0);
    float transAcc = 1.0;

    for (int i = 0; i < steps; i++) {
        float t = t0 + (float(i) + ign) * dt;
        // Curved-sphere true altitude above hMin.
        float h = sat((float(i) + ign) / float(steps));

        vec2 posXZ = camXZ + rd.xz * t;
        float d = sampleVolDensity(st, posXZ * sScale, h, P, sunHoleBias);
        if (d > 0.006) {
            // Directional Beer-Lambert self-shadowing toward sunDirWorld.xyz (1-tap on thin stratus, 2-tap on puffy/cumulus)
            vec2 sp1 = (posXZ + sDir.xz * shadowStep) * sScale;
            float sh1 = sat(h + (sDir.y * shadowStep) / max(thick, 1.0));
            float d1 = sampleVolDensity(st, sp1, sh1, P, sunHoleBias);
            float d2 = (st == 3 || st == 5)
                ? d1 * 0.55
                : sampleVolDensity(st, (posXZ + sDir.xz * (shadowStep * 2.3)) * sScale,
                                   sat(h + (sDir.y * shadowStep * 2.3) / max(thick, 1.0)), P, sunHoleBias);
            float odSun = (d1 + d2 * 1.35) * shadowStep * sigmaT * 1.35;

            // Multi-octave Beer-Lambert energy approximation (crisp underside vs sunlit top).
            float beer1 = exp(-odSun);
            float beer2 = exp(-odSun * 0.28) * msWeight;
            float beer = max(beer1, beer2);
            // Soft powder term brightens fluffy outward edges without darkening thin wisps.
            float powder = 1.0 - 0.30 * exp(-d * dt * sigmaT * 2.2);
            float lightE = beer * powder * (0.28 + 0.72 * phase);

            // Height ambient gradient: clean softly shaded undersides, bright luminous tops.
            float ambGrad = mix(0.66, 1.28, smoothstep(0.0, 0.85, h));
            vec3 stepCol = ambCol * ambGrad + sunLitCol * lightE * (0.42 + 0.80 * h);

            // Luminous silver-lining glow around thin sunlit edges toward the sun.
            float rimSilver = exp(-odSun * 0.90) * smoothstep(0.40, 0.99, cosS) * (1.0 - d * 0.45);
            stepCol += sunTint * (rimSilver * phase * (st == 4 ? 0.22 : (st == 2 ? 0.18 : 0.13)) * P.brightness * day * (1.0 - rain * 0.7));

            float stepTrans = exp(-d * dt * sigmaT);
            // Energy-conserving slab integration (Sebastien Hillaire).
            vec3 integ = stepCol * (1.0 - stepTrans);
            accum += integ * transAcc;
            transAcc *= stepTrans;
            if (transAcc < 0.015) {
                transAcc = 0.0;
                break;
            }
        }
    }

    // Smooth aerial perspective blend toward warm horizon haze for distant clouds.
    float opacity = 1.0 - transAcc;
    if (opacity > 0.001) {
        vec3 hazeCol = mix(P.fogCol, P.skyHor, 0.50) * 0.86;
        vec3 warmCol = mix(hazeCol, sunTint * 0.88, clamp(P.hazeWarmth * 0.40, 0.0, 0.60) * sat(cosS * 0.5 + 0.5));
        float distHaze = 1.0 - smoothstep(0.03, 0.24, rd.y);
        accum = mix(accum, warmCol * (0.40 + 0.60 * day) * opacity, distHaze * 0.26);
    }

    return vec4(accum, transAcc);
}

vec4 evalCloudPack(CloudPack P, vec3 rd, vec3 sunDir, vec3 lightDir, float time, float day, float rain, float ign) {
    if (P.idx < 0.5 || P.style <= 0) return vec4(0.0, 0.0, 0.0, 1.0);
    if (P.style == 1) return evalVoxel3D(P, rd, sunDir, lightDir, time, day, rain);
    return evalVolumetric(P, rd, sunDir, time, day, rain, ign);
}

void main() {
    if (worldState.w != 0.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 vp = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    vec3 vd = vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
    vec3 wRaw = (gbufferModelViewInverse * vec4(vd, 0.0)).xyz;
    float wLen2 = dot(wRaw, wRaw);
    if (wLen2 <= 1e-12) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec3 worldRay = wRaw * inversesqrt(wLen2);
    if (worldRay.y <= 0.005) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    float hf = smoothstep(0.025, 0.19, worldRay.y);
    if (hf <= 0.001) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    float time = cameraPos.w;
    float day = sat(shadowLightDirWorld.w);
    float rain = sat(worldState.y);
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.0, 0.6, 0.8));
    vec3 lightDir = safeNorm(shadowLightDirWorld.xyz, sunDir);
    float ign = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));

    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    vec4 res;

    if (!transActive && !splitActive) {
        CloudPack P = loadPackCur();
        res = evalCloudPack(P, worldRay, sunDir, lightDir, time, day, rain, ign);
    } else if (splitActive && !transActive) {
        CloudPack P = (uv.x < split.x) ? loadPackPrev() : loadPackCur();
        res = evalCloudPack(P, worldRay, sunDir, lightDir, time, day, rain, ign);
    } else {
        float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
        float m = computeTransMask(uv, aspect, time);
        if (m <= 0.001) {
            res = evalCloudPack(loadPackPrev(), worldRay, sunDir, lightDir, time, day, rain, ign);
        } else if (m >= 0.999) {
            res = evalCloudPack(loadPackCur(), worldRay, sunDir, lightDir, time, day, rain, ign);
        } else {
            vec4 rA = evalCloudPack(loadPackPrev(), worldRay, sunDir, lightDir, time, day, rain, ign);
            vec4 rB = evalCloudPack(loadPackCur(), worldRay, sunDir, lightDir, time, day, rain, ign);
            res = mix(rA, rB, m);
        }
    }

    float opacity = sat((1.0 - res.a) * hf);
    vec3 premul = finiteClamp(res.rgb * hf, 16.0);
    fragColor = vec4(premul, 1.0 - opacity);
}
