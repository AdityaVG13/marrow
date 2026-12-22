#version 410 core
// ============================================================================
// Bloodstream v3 - sky_full.fsh
// Full-res LINEAR HDR sky pass (GL_R11F_G11F_B10F, NO tonemap here!).
// Drawn with GL_LEQUAL at z = 0.999999 so early-Z rejects 100% of terrain.
// Fixed sampler units:
//   uNoise     = 7 (blood_noise.png, 256x256 REPEAT)
//   uSkyClouds = 8 (skyHalfTex, 0.5x RGBA16F premultiplied HDR clouds + trans)
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;
uniform sampler2D uSkyClouds;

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

struct SkyPack {
    float idx;
    vec3 sunCol; float sunI;
    vec3 moonCol; float moonI;
    vec3 ambSky;
    vec3 ambGround;
    vec3 skyZen; float starI;
    vec3 skyHor;
    vec3 fogCol;
    vec3 torchCol;
    vec3 auroraA; float auroraI;
    float sunSize;
    float sunHalo;
    float sunPathRotRad;
    int sunShape;
    float sunHdr;
    float sunBloom;
    float skyHorPow;
    float cloudStyle;
    float hazeWarmth;
};

SkyPack loadSkyCur() {
    SkyPack s;
    s.idx = ctrl.x;
    s.sunCol = toLin(frame[0].rgb); s.sunI = frame[0].a;
    s.moonCol = toLin(frame[1].rgb); s.moonI = frame[1].a;
    s.ambSky = toLin(frame[2].rgb);
    s.ambGround = toLin(frame[3].rgb);
    s.skyZen = toLin(frame[4].rgb); s.starI = frame[4].a;
    s.skyHor = toLin(frame[5].rgb);
    s.fogCol = toLin(frame[6].rgb);
    s.torchCol = toLin(frame[11].rgb);
    s.auroraA = toLin(frame[13].rgb); s.auroraI = frame[13].a;
    s.sunSize = style[2].x > 0.05 ? style[2].x : 1.0;
    s.sunHalo = sat(style[2].y);
    bool hasV3 = (extra[6].z + extra[7].x + extra[10].x) > 0.01;
    if (hasV3) {
        s.sunPathRotRad = extra[6].x;
        s.sunShape = int(clamp(floor(extra[6].y + 0.5), 0.0, 2.0));
        s.sunHdr = clamp(extra[6].z, 0.0, 32.0);
        s.sunBloom = clamp(extra[6].w, 0.0, 2.5);
        s.skyHorPow = clamp(extra[10].x, 0.8, 8.0);
        s.cloudStyle = extra[10].y;
        s.hazeWarmth = clamp(extra[10].z, 0.0, 1.5);
    } else {
        s.sunPathRotRad = -0.5235988; // -30 deg default
        s.sunShape = 1;
        s.sunHdr = 18.0;
        s.sunBloom = 0.85;
        s.skyHorPow = 2.8;
        s.cloudStyle = style[0].x > 0.5 ? 2.0 : 0.0;
        s.hazeWarmth = 0.55;
    }
    return s;
}

SkyPack loadSkyPrev() {
    SkyPack s;
    s.idx = ctrl.y;
    s.sunCol = toLin(prevFrame[0].rgb); s.sunI = prevFrame[0].a;
    s.moonCol = toLin(prevFrame[1].rgb); s.moonI = prevFrame[1].a;
    s.ambSky = toLin(prevFrame[2].rgb);
    s.ambGround = toLin(prevFrame[3].rgb);
    s.skyZen = toLin(prevFrame[4].rgb); s.starI = prevFrame[4].a;
    s.skyHor = toLin(prevFrame[5].rgb);
    s.fogCol = toLin(prevFrame[6].rgb);
    s.torchCol = toLin(prevFrame[11].rgb);
    s.auroraA = toLin(prevFrame[13].rgb); s.auroraI = prevFrame[13].a;
    s.sunSize = prevStyle[2].x > 0.05 ? prevStyle[2].x : 1.0;
    s.sunHalo = sat(prevStyle[2].y);
    bool hasV3 = (extra[11].z + extra[12].x + extra[15].x) > 0.01;
    if (hasV3) {
        s.sunPathRotRad = extra[11].x;
        s.sunShape = int(clamp(floor(extra[11].y + 0.5), 0.0, 2.0));
        s.sunHdr = clamp(extra[11].z, 0.0, 32.0);
        s.sunBloom = clamp(extra[11].w, 0.0, 2.5);
        s.skyHorPow = clamp(extra[15].x, 0.8, 8.0);
        s.cloudStyle = extra[15].y;
        s.hazeWarmth = clamp(extra[15].z, 0.0, 1.5);
    } else {
        s.sunPathRotRad = -0.5235988;
        s.sunShape = 1;
        s.sunHdr = 18.0;
        s.sunBloom = 0.85;
        s.skyHorPow = 2.8;
        s.cloudStyle = prevStyle[0].x > 0.5 ? 2.0 : 0.0;
        s.hazeWarmth = 0.55;
    }
    return s;
}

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

// Cubemap-projected twinkling star layer (zero pole pinching or seams).
vec3 starLayer(vec3 rd, float time, float density, float prob, float size) {
    vec3 ar = abs(rd);
    vec2 sp;
    float face;
    if (ar.x >= ar.y && ar.x >= ar.z) { sp = rd.yz / max(ar.x, 1e-4); face = 0.0; }
    else if (ar.z >= ar.y) { sp = rd.xy / max(ar.z, 1e-4); face = 1.0; }
    else { sp = rd.xz / max(ar.y, 1e-4); face = 2.0; }
    vec2 sp2 = sp * density + vec2(face * 37.7, face * 11.3);
    vec2 cell = floor(sp2);
    vec2 f = sp2 - cell - 0.5;
    // Fast integer-free hash (uNoise.g is fBM capped at ~0.863; hash guarantees uniform [0,1]).
    float h1 = fract(sin(dot(cell + vec2(face * 19.3, face * 7.1), vec2(127.1, 311.7))) * 43758.5453);
    float exists = step(1.0 - prob, h1);
    if (exists < 0.5) return vec3(0.0);
    float h2 = fract(sin(dot(cell, vec2(269.5, 183.3))) * 43758.5453);
    float h3 = fract(sin(dot(cell, vec2(419.2, 371.9))) * 43758.5453);
    vec2 off = (vec2(h2, h3) - 0.5) * 0.68;
    float s = smoothstep(size, 0.0, length(f - off));
    s *= s;
    float mag = sat((h1 - (1.0 - prob)) / max(prob, 1e-4));
    float tw = 0.62 + 0.38 * sin(time * (1.4 + h2 * 3.6) + h3 * 47.0);
    vec3 tint = mix(vec3(0.74, 0.86, 1.0), vec3(1.0, 0.89, 0.74), step(0.72, h3));
    return tint * (s * tw * (0.45 + 1.35 * mag * mag));
}

// Shimmering multi-band aurora borealis curtain at night.
vec3 auroraCurtain(vec3 aA, vec3 rd, float time) {
    float up = max(rd.y, 0.01);
    vec2 ap = rd.xz / (up + 0.18) * 0.52;
    float drift = time * 0.032;
    float n1 = textureLod(uNoise, ap * vec2(0.20, 0.12) + vec2(drift, 0.0), 0.0).g;
    float n2 = textureLod(uNoise, ap * vec2(0.41, 0.26) + vec2(-drift * 0.6, 0.37), 0.0).g;
    float wob = sin(ap.y * 1.6 + time * 0.16 + n1 * 4.2);
    float w = ap.x * 2.25 + ap.y * 0.55 + n1 * 5.6 + wob * 0.58;
    float s1 = sat(sin(w + time * 0.11));
    float s1_2 = s1 * s1;
    float b1 = s1_2 * s1_2 * s1_2 * s1_2;
    float s2 = sat(sin(w * 1.68 + 2.1 + n2 * 2.8 - time * 0.07));
    float s2_2 = s2 * s2;
    float b2 = s2_2 * s2_2 * s2_2 * s2_2;
    float b3 = sat(sin(w * 0.62 - 1.3 + n1 * 3.4 + time * 0.05));
    b3 *= b3; b3 *= b3;
    float veil = s1_2 * 0.22 + s2_2 * 0.14;
    float curtain = b1 + b2 * 0.78 + b3 * 0.42;
    // Sweep gracefully from ~8 deg horizon up to ~65 deg so aurora crowns both low and high night moons.
    float vert = smoothstep(0.03, 0.14, rd.y) * exp(-max(rd.y - 0.30, 0.0) * 2.15);
    float rayU1 = ap.x * 1.40 + ap.y * 0.55 + n2 * 0.32;
    float rayU2 = ap.x * 3.00 - ap.y * 0.85 + n1 * 0.22;
    float streak1 = textureLod(uNoise, vec2(rayU1, up * 0.18 + time * 0.018), 0.0).r;
    float streak2 = textureLod(uNoise, vec2(rayU2, up * 0.42 - time * 0.013), 0.0).r;
    float rays = 0.36 + 0.88 * streak1 * streak1 + 0.46 * streak2;
    vec3 rawB = extra[3].rgb;
    vec3 aBLin = (max(rawB.r, max(rawB.g, rawB.b)) > 0.01) ? toLin(rawB) : aA;
    vec3 aB = mix(aA, aBLin, 0.85);
    // Anchor vivid auroraA along the lower glowing rim, fading into auroraB ribbons higher up.
    float mixer = sat(smoothstep(0.10, 0.58, rd.y) * 0.88 + (n2 - 0.5) * 0.38);
    vec3 c = mix(aA, aB, mixer);
    float shimmer = 0.84 + 0.16 * sin(time * 1.9 + w * 2.3 + n1 * 9.0);
    return c * (min(curtain, 1.55) * rays + veil) * vert * shimmer * 1.55;
}

vec3 vanillaSky(vec3 rd, vec3 sunDir) {
    float up = pow(max(rd.y, 0.0), 0.6);
    vec3 dayC = mix(toLin(vec3(0.75, 0.85, 1.0)), toLin(vec3(0.47, 0.65, 1.0)), up);
    float dayF = smoothstep(-0.08, 0.22, sunDir.y);
    float duskF = exp(-abs(sunDir.y) * 6.0);
    vec3 duskC = mix(toLin(vec3(0.98, 0.58, 0.34)), toLin(vec3(0.28, 0.36, 0.62)), up);
    vec3 nightC = mix(toLin(vec3(0.05, 0.07, 0.16)), toLin(vec3(0.012, 0.02, 0.06)), up);
    vec3 c = mix(mix(nightC, dayC, dayF), duskC, duskF * 0.55);
    if (rd.y < 0.0) c = mix(c, dayC * 0.55, sat(-rd.y * 4.0));
    return c;
}

vec3 overworldSky(SkyPack S, vec3 rd, vec3 sunDir, float time, float rain) {
    float up = rd.y;
    float upC = max(up, 0.0);
    float sunUp = smoothstep(-0.16, 0.06, sunDir.y);
    float night = smoothstep(0.08, -0.14, sunDir.y);
    float clearF = 1.0 - rain * 0.80;

    // 1. Rich Rayleigh zenith -> horizon gradient controlled by sky_horizon_pow.
    vec3 fogRain = toLin(extra[5].rgb);
    vec3 zen = mix(S.skyZen * 0.92, fogRain * 0.48, rain * 0.55);
    vec3 hor = mix(S.skyHor * 0.86, fogRain * 0.85, rain * 0.65);
    float grad = pow(1.0 - upC, S.skyHorPow);
    vec3 sky = mix(zen, hor, grad);

    // 2. Warm Mie forward-scatter horizon glow toward sunDirWorld.
    float cosS = dot(rd, sunDir);
    vec2 rdH = normalize(rd.xz + vec2(1e-5, 2e-5));
    vec2 sunH = normalize(sunDir.xz + vec2(1e-5, 2e-5));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az;
    float az4 = az2 * az2;
    vec3 sunHue = mix(S.sunCol / max(luma(S.sunCol), 0.08), vec3(1.0, 0.94, 0.80), 0.42);

    float warmBandW = sat((az4 * 0.72 + az2 * 0.18) * exp(-upC * 4.4) * S.hazeWarmth * 0.58) * sunUp;
    vec3 warmHor = mix(hor, sunHue * vec3(1.08, 0.93, 0.78) * (0.58 + 0.30 * sat(S.sunI)), 0.52);
    sky = mix(sky, warmHor, warmBandW);

    // Rich 3-stop twilight/sunset gradient: deep violet-indigo zenith -> warm coral/rose mid -> radiant golden-apricot horizon.
    // Fades cleanly to 0 at up == 0 so the horizon fog seam stays 1:1 with bsHorizonColor in terrain & water passes.
    float twilight = sunUp * (1.0 - smoothstep(0.18, 0.58, sunDir.y));
    float sunsetW = sunUp * (1.0 - smoothstep(0.10, 0.34, sunDir.y)) * clearF;
    if (sunsetW > 0.001 && upC > 0.0005) {
        vec3 deepZen = zen * vec3(0.68, 0.64, 0.90);
        float zenMask = smoothstep(0.20, 0.72, upC);
        sky = mix(sky, deepZen, zenMask * sunsetW * 0.58);

        float midBand = sin(clamp(upC / 0.56, 0.0, 1.0) * PI);
        midBand = midBand * midBand * smoothstep(0.0, 0.08, upC);
        vec3 midTone = mix(hor, vec3(max(luma(hor), 0.05)) * vec3(1.42, 0.74, 0.68), 0.38)
                     * mix(vec3(0.84, 0.78, 0.98), vec3(1.06, 0.90, 0.84), az2);
        sky = mix(sky, midTone, midBand * sunsetW * (0.28 + 0.22 * az2));

        float lowBand = smoothstep(0.0, 0.025, upC) * exp(-upC * 9.5);
        vec3 apricot = mix(sunHue, vec3(1.0, 0.74, 0.38), 0.54) * (0.62 + 0.32 * sat(S.sunI));
        sky = mix(sky, apricot, lowBand * (az4 * 0.78 + az2 * 0.22) * sunsetW * 0.44);
    }

    // Subtle Belt-of-Venus rose-lavender anti-solar glow at twilight/morning.
    float anti = 1.0 - az;
    sky += hor * vec3(1.0, 0.68, 0.76) * (anti * anti * anti * exp(-abs(up) * 7.5) * 0.10 * twilight * clearF);

    // Seamless horizon fog seam matching distant terrain & ocean fog (matches bsHorizonColor).
    vec3 seamCol = mix(mix(S.fogCol * 0.86, fogRain * 0.85, rain * 0.55), mix(hor, warmHor, warmBandW), 0.52);
    float seamBand = exp(-abs(up) * 14.0);
    sky = mix(sky, seamCol, seamBand * 0.48);
    if (up < 0.0) {
        sky = mix(sky, seamCol, sat(-up * 5.5));
    }

    // Multi-layer warm golden-cream Mie forward-scatter solar corona (bridges sun disc smoothly into sky).
    float cs = sat(cosS);
    float cs2 = cs * cs;
    float cs4 = cs2 * cs2;
    float cs8 = cs4 * cs4;
    float cs16 = cs8 * cs8;
    float cs32 = cs16 * cs16;
    float cs64 = cs32 * cs32;
    float cs128 = cs64 * cs64;
    float g = 0.82;
    float g2 = g * g;
    float hg = (1.0 - g2) / pow(max(1.0 + g2 - 2.0 * g * cosS, 1e-3), 1.5);
    float mieHor = 0.48 + 0.75 * exp(-upC * 4.5);
    float mieSum = hg * 0.012 + cs8 * 0.020 + cs32 * 0.062 + cs64 * 0.095 + cs128 * 0.165;
    vec3 mieCol = mix(sunHue, mix(vec3(1.0, 0.94, 0.76), vec3(1.0, 0.78, 0.44), sunsetW), 0.58);
    sky += mieCol * (mieSum * S.sunBloom * (0.58 + 0.42 * S.sunHalo) * mieHor * (1.0 + 0.45 * sunsetW) * sunUp * clearF);

    // 3. Radiant HDR sun in exact rotated celestial tangent frame with smooth multi-layer corona.
    if (cosS > 0.0 && sunUp > 0.001) {
        vec3 upRef = abs(sunDir.y) > 0.99 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
        vec3 sRight = normalize(cross(sunDir, upRef));
        vec3 sUp = cross(sRight, sunDir);
        float cr = cos(S.sunPathRotRad), sr = sin(S.sunPathRotRad);
        // Gnomonic projection keeps square/diamond edges razor-straight at large sizes.
        vec2 sp = vec2(dot(rd, sRight), dot(rd, sUp)) / max(cosS, 0.25);
        vec2 srp = vec2(sp.x * cr - sp.y * sr, sp.x * sr + sp.y * cr);

        float sz = clamp(S.sunSize, 0.2, 2.5);
        float invH = screenSize.y > 0.5 ? screenSize.w : (1.0 / 1664.0);
        float edgeAA = clamp(invH * 2.2, 0.0008, 0.0034);
        vec3 coreTint = vec3(1.0, 0.99, 0.92);
        vec3 rimTint = mix(sunHue, vec3(1.0, 0.86, 0.56), 0.62);
        vec3 haloTint = mix(sunHue, vec3(1.0, 0.72, 0.36), 0.54);
        float bloomScale = 0.65 + 0.35 * S.sunBloom;
        float sunFade = smoothstep(-0.04, 0.08, sunDir.y) * (1.0 - rain * 0.85);
        vec3 sunAdd = vec3(0.0);

        if (S.sunShape == 0) {
            // Round: golden-white blazing core melting via 1-2 px atmospheric glow into multi-layer corona.
            float r = 0.052 * sz;
            float d = length(srp);
            float outD = max(d - r, 0.0);
            float disk = 1.0 - smoothstep(r - edgeAA * 2.2, r + edgeAA * 4.8, d);
            float inner = 1.0 - smoothstep(0.0, r * 0.72, d);
            float limbGlow = exp(-outD / max(r * 0.24, 1e-3)) * 0.16;
            float midCorona = exp(-outD / max(r * 1.15, 1e-3)) * 0.085;
            float wideHalo = exp(-outD / max(r * 3.40, 1e-3)) * 0.028;
            sunAdd = mix(rimTint, coreTint, inner) * (disk * S.sunHdr)
                   + rimTint * (limbGlow * S.sunHdr * bloomScale)
                   + mix(haloTint, rimTint, 0.45) * (midCorona * S.sunHdr * bloomScale)
                   + haloTint * (wideHalo * S.sunHdr * bloomScale);
        } else if (S.sunShape == 1) {
            // Square / tilted diamond: crisp blazing core + warm glowing corona (BSL, Comp, MakeUp, etc.).
            float r = 0.057 * sz;
            float d = max(abs(srp.x), abs(srp.y));
            float dRad = length(srp);
            float disk = 1.0 - smoothstep(r - edgeAA, r + edgeAA * 1.4, d);
            float inner = 1.0 - smoothstep(r * 0.52, r * 0.92, d);
            float softEdge = exp(-max(d - r, 0.0) / max(r * 0.28, 1e-3)) * 0.068;
            float midCorona = exp(-max(dRad - r, 0.0) / max(r * 1.25, 1e-3)) * 0.048;
            float wideHalo = exp(-max(dRad - r, 0.0) / max(r * 3.20, 1e-3)) * 0.018;
            sunAdd = mix(rimTint * 0.90, coreTint, inner) * (disk * S.sunHdr)
                   + rimTint * (softEdge * S.sunHdr * 0.34 * bloomScale)
                   + mix(haloTint, rimTint, 0.50) * (midCorona * S.sunHdr * bloomScale)
                   + haloTint * (wideHalo * S.sunHdr * bloomScale);
        } else {
            // Soft halo: luminous soft-edged solar corona (Bliss).
            float r = 0.036 * sz;
            float d = length(srp);
            float u = d / max(r, 1e-3);
            float core = exp(-u * u * 2.6);
            float corona = exp(-u * 1.40) * 0.18;
            float wideHalo = exp(-u * 0.52) * 0.042;
            sunAdd = mix(rimTint, coreTint, core) * ((core * 1.0 + corona) * S.sunHdr * 0.85)
                   + haloTint * (wideHalo * S.sunHdr * bloomScale);
        }
        sky += sunAdd * sunFade;
    }

    // 4. Crisp moon disc at -sunDir + layered cool luminous corona.
    float moonUp = smoothstep(-0.10, 0.06, -sunDir.y);
    float moonMask = 0.0;
    if (moonUp > 0.001) {
        vec3 moonDir = -sunDir;
        float cosM = dot(rd, moonDir);
        if (cosM > 0.15) {
            vec3 upRef = abs(moonDir.y) > 0.99 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
            vec3 mRight = normalize(cross(moonDir, upRef));
            vec3 mUp = cross(mRight, moonDir);
            vec2 mp = vec2(dot(rd, mRight), dot(rd, mUp)) / max(cosM, 0.25);
            float cm = cos(S.sunPathRotRad), sm = sin(S.sunPathRotRad);
            vec2 mrp = vec2(mp.x * cm - mp.y * sm, mp.x * sm + mp.y * cm);
            float rM = 0.048 * clamp(S.sunSize, 0.4, 2.0);
            float invH = screenSize.y > 0.5 ? screenSize.w : (1.0 / 1664.0);
            float edgeAA = clamp(invH * 2.2, 0.0009, 0.0035);
            float dM = (S.sunShape == 1) ? max(abs(mrp.x), abs(mrp.y)) : length(mrp);
            float dRadM = length(mrp);
            float outM = max(dM - rM, 0.0);
            float mDisk = 1.0 - smoothstep(rM - edgeAA, rM + edgeAA * 1.8, dM);
            float mInner = 1.0 - smoothstep(0.0, rM * 0.85, dM);
            float maria = textureLod(uNoise, mrp * 9.5 + vec2(0.19, 0.61), 0.0).g;
            float fineC = textureLod(uNoise, mrp * 24.0 + vec2(0.31, 0.47), 0.0).g;
            float crater = 0.72 + 0.18 * maria + 0.10 * fineC;
            float limbGlow = exp(-outM / max(rM * 0.32, 1e-3)) * 0.52;
            float midCorona = exp(-max(dRadM - rM, 0.0) / max(rM * 2.0, 1e-3)) * 0.36;
            float wideHalo = exp(-max(dRadM - rM, 0.0) / max(rM * 7.2, 1e-3)) * 0.095;
            vec3 moonRad = mix(S.moonCol * max(S.moonI, 0.2), vec3(0.84, 0.92, 1.0), 0.45);
            vec3 moonCore = mix(moonRad, vec3(0.92, 0.96, 1.0), mInner * 0.38);
            float mVis = moonUp * (1.0 - rain * 0.85);
            sky += (moonCore * (mDisk * 5.6 * crater)
                  + moonRad * ((limbGlow + midCorona + wideHalo) * 0.95)) * mVis;
            moonMask = mDisk * mVis;
        }
    }

    // 5. Twinkling starfield & shimmering multi-band aurora borealis at night.
    if (up > 0.02 && night > 0.004) {
        float hfade = smoothstep(0.025, 0.22, up) * (1.0 - rain * 0.90);
        float starVis = sat(S.starI) * night * hfade * (1.0 - moonMask);
        if (starVis > 0.004) {
            sky += starLayer(rd, time, 34.0, 0.075, 0.082) * starVis * 2.6;
            sky += starLayer(rd + vec3(0.37), time * 1.35, 70.0, 0.050, 0.105) * starVis * 1.60;
        }
        if (S.auroraI > 0.004) {
            sky += auroraCurtain(S.auroraA, rd, time) * S.auroraI * night * hfade * 0.82;
        }
    }

    return sky;
}

vec3 netherSky(SkyPack S, vec3 rd, float time) {
    vec3 rawFog = extra[0].rgb;
    vec3 fog = (max(rawFog.r, max(rawFog.g, rawFog.b)) > 0.01) ? toLin(rawFog) : toLin(vec3(0.42, 0.11, 0.05));
    float ambR = max(extra[0].a, 0.28);
    vec3 naLin = toLin(vec3(ambR, ambR * 0.48, ambR * 0.34));
    vec3 deepFog = fog * vec3(0.85, 0.72, 0.70) + vec3(0.016, 0.005, 0.005);
    vec3 hotFog = deepFog * 1.32 + mix(naLin, vec3(0.32, 0.088, 0.024), 0.58) * 0.34;
    vec3 hot = S.torchCol * 0.42 + vec3(0.40 + naLin.r * 0.28, 0.095, 0.024);
    float band = exp(-abs(rd.y) * 2.8);
    vec3 col = mix(deepFog * 0.38, hotFog, band);
    vec2 p = rd.xz / (abs(rd.y) + 0.42) * 0.95 + vec2(time * 0.010, time * 0.007);
    float n1 = textureLod(uNoise, p * 0.55, 0.0).g;
    float n2 = textureLod(uNoise, p * 1.55 + vec2(0.31 + time * 0.004, 0.27), 0.0).g;
    float ember = sat(n1 * 1.35 - 0.36);
    ember = ember * ember * (0.60 + 0.40 * sin(time * 0.8 + n2 * 9.0));
    col += hot * ember * (0.16 + 0.50 * exp(-abs(rd.y - 0.04) * 2.8)) * 0.68;
    col += vec3(0.95, 0.32, 0.09) * exp(-abs(rd.y + 0.02) * 5.2) * 0.14;
    return col;
}

vec3 endSky(SkyPack S, vec3 rd, float time) {
    vec3 sky0 = toLin(extra[1].rgb);
    vec3 fog = toLin(extra[2].rgb);
    vec3 glowR = toLin(vec3(extra[1].a, extra[2].a, extra[3].a));
    vec3 glow = sky0 * 0.70 + S.auroraA * 0.35 + fog * 0.30 + glowR * 0.55;
    float gl = luma(glow) + 0.04;
    vec3 nebA = mix(glow, vec3(0.42, 0.26, 1.0) * gl * 1.45, 0.55);
    vec3 nebB = mix(fog * 1.30 + sky0 * 0.80, vec3(0.95, 0.40, 0.86) * gl * 1.25, 0.52);
    float y = rd.y;
    vec3 col = sky0 * (0.72 + 0.50 * sat(y * 0.5 + 0.5));
    vec2 p = rd.xz / (abs(y) + 0.62) * 2.2;
    float w1 = textureLod(uNoise, p * 0.31 + vec2(time * 0.004, 0.21), 0.0).g;
    float w2 = textureLod(uNoise, p * 0.67 + vec2(0.53, -time * 0.003) + w1 * 0.24, 0.0).g;
    float w3 = textureLod(uNoise, p * 1.37 + vec2(-time * 0.002, 0.11) + w2 * 0.18, 0.0).r;
    float na = sat(w1 * 0.70 + w2 * 0.52 + w3 * 0.16 - 0.22);
    na = na * na * 1.95;
    float nb = sat(w2 * 1.30 + w3 * 0.30 - 0.38);
    nb = nb * nb * 1.55;
    col += nebA * na * 0.90 + nebB * nb * 0.62 + nebA * (w1 * w2) * 0.48;
    col += starLayer(rd, time, 41.0, 0.085, 0.075) * 1.85 * (0.45 + 0.55 * smoothstep(0.05, 0.35, y));
    col += starLayer(rd * 1.07 + vec3(0.21), time * 1.4, 79.0, 0.050, 0.10) * 1.1;
    // Luminous cosmic vortex ring overhead.
    float ringAng = acos(clamp(rd.y, -1.0, 1.0));
    float ringR = 0.86 + 0.05 * sin(time * 0.21);
    float ringW = 0.035 + 0.012 * w2;
    float rd1 = (ringAng - ringR) / max(ringW, 1e-3);
    float ring = exp(-rd1 * rd1);
    float rd2 = (ringAng - ringR + 0.085) / max(ringW * 0.6, 1e-3);
    float ring2 = exp(-rd2 * rd2) * 0.45;
    float swirl = 0.70 + 0.30 * sin(atan(rd.z, rd.x) * 5.0 + time * 0.35 + w1 * 6.0);
    vec3 ringCol = glowR * (0.75 + 0.70 * gl) + nebA * 0.40 + vec3(0.75, 0.55, 1.0) * 0.22;
    col += ringCol * (ring + ring2) * swirl * 1.65;
    if (y < 0.0) col = mix(col, fog * 0.72 + sky0 * 0.35, sat(-y * 3.2));
    return col;
}

vec3 evalSky(SkyPack S, vec3 rd, vec3 sunDir, float time, float rain) {
    if (S.idx < 0.5) return vanillaSky(rd, sunDir);
    if (worldState.w < -0.5) return netherSky(S, rd, time);
    if (worldState.w > 0.5) return endSky(S, rd, time);
    return overworldSky(S, rd, sunDir, time, rain);
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 vp = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    vec3 vd = vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
    vec3 rd = safeNorm((gbufferModelViewInverse * vec4(vd, 0.0)).xyz, vec3(0.0, 0.25, 0.96));
    vec3 sunDir = safeNorm(sunDirWorld.xyz, vec3(0.0, 0.6, 0.8));
    float time = cameraPos.w;
    float rain = sat(worldState.y);

    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    vec3 sky;
    bool drawClouds = false;
    bool smoothClouds = false;

    if (!transActive && !splitActive) {
        SkyPack S = loadSkyCur();
        sky = evalSky(S, rd, sunDir, time, rain);
        drawClouds = (S.idx >= 0.5) && (S.cloudStyle > 0.5) && (abs(worldState.w) < 0.5);
        smoothClouds = drawClouds && (S.cloudStyle > 1.5);
    } else if (splitActive && !transActive) {
        SkyPack S = (uv.x < split.x) ? loadSkyPrev() : loadSkyCur();
        sky = evalSky(S, rd, sunDir, time, rain);
        drawClouds = (S.idx >= 0.5) && (S.cloudStyle > 0.5) && (abs(worldState.w) < 0.5);
        smoothClouds = drawClouds && (S.cloudStyle > 1.5);
    } else {
        float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
        float m = computeTransMask(uv, aspect, time);
        SkyPack SA = loadSkyPrev();
        SkyPack SB = loadSkyCur();
        vec3 sA = evalSky(SA, rd, sunDir, time, rain);
        vec3 sB = evalSky(SB, rd, sunDir, time, rain);
        sky = mix(sA, sB, m);
        drawClouds = (abs(worldState.w) < 0.5) && ((SA.idx >= 0.5 && SA.cloudStyle > 0.5) || (SB.idx >= 0.5 && SB.cloudStyle > 0.5));
        smoothClouds = drawClouds && ((SA.cloudStyle > 1.5 && m < 0.5) || (SB.cloudStyle > 1.5 && m >= 0.5));
    }

    if (drawClouds && rd.y > 0.005) {
        vec4 cl = texture(uSkyClouds, uv);
        if (smoothClouds) {
            // Subtle 5-tap rotated upsample melts half-res IGN grain into silky volumetric clouds
            // while keeping voxel_3d (style 1) completely razor-sharp.
            vec2 ct = 0.62 / max(vec2(textureSize(uSkyClouds, 0)), vec2(1.0));
            cl = cl * 0.48
               + texture(uSkyClouds, clamp(uv + vec2( ct.x,  0.5 * ct.y), vec2(0.0), vec2(1.0))) * 0.13
               + texture(uSkyClouds, clamp(uv + vec2(-ct.x, -0.5 * ct.y), vec2(0.0), vec2(1.0))) * 0.13
               + texture(uSkyClouds, clamp(uv + vec2(-0.5 * ct.x,  ct.y), vec2(0.0), vec2(1.0))) * 0.13
               + texture(uSkyClouds, clamp(uv + vec2( 0.5 * ct.x, -ct.y), vec2(0.0), vec2(1.0))) * 0.13;
        }
        vec3 clRgb = finiteClamp(cl.rgb, 16.0);
        float clTrans = sat(cl.a);
        // Clouds pass naturally in front of sky & sun; thin edges let blazing HDR sun bleed through.
        sky = sky * clTrans + clRgb;
    }

    fragColor = vec4(finiteClamp(sky, 32.0), 1.0);
}
