#version 410 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - full-res sky pass.
// Drawn at z = 0.999999 with GL_LEQUAL early-Z rejection.
// Implements prepare gradient, skybasic stars, exact 32x32 vanilla sun.png & moon,
// 4-tap Bayer-canceling uSkyClouds composite, and deferred underwater sky blend.

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;
uniform sampler2D uSkyClouds;
uniform sampler2D uPackNoise;
uniform sampler2D uPackAux;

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
    // extra[16] = (renderDistBlocks, isHdrPass, hasBloom, sunPathRotDeg)
    // extra[17] = (worldTime % 24000, worldDay, irisSunAngle, irisShadowAngle)
    // extra[18] = (eyeBrightBlock, eyeBrightSky, eyeBrightBlockSmooth, eyeBrightSkySmooth)
    // extra[19] = (fogColorR, fogColorG, fogColorB, centerDepthSmooth)
    // extra[20] = (skyColorR, skyColorG, skyColorB, shadowDist)
    // extra[21] = (upPosViewX, upPosViewY, upPosViewZ, frameTimeCounter)
    // extra[22] = (sunPosViewX, sunPosViewY, sunPosViewZ, packNoiseSize)
    // extra[23] = (shadowLightPosViewX, shadowLightPosViewY, shadowLightPosViewZ, moonPhase)
};
// MakeUp 9.4c COLOR_SCHEME == 1 ("New shoka"), BLOCKLIGHT_TEMP == 1
const vec3 LIGHT_SUNSET_COLOR   = vec3(1.0, 0.588, 0.3555);
const vec3 LIGHT_DAY_COLOR      = vec3(0.90, 0.84, 0.79);
const vec3 LIGHT_NIGHT_BASE     = vec3(0.04786874, 0.05175001, 0.06112969);

const vec3 ZENITH_SUNSET_COLOR  = vec3(0.143, 0.24394118, 0.36450981);
const vec3 ZENITH_DAY_COLOR     = vec3(0.143, 0.24394118, 0.36450981);
const vec3 ZENITH_NIGHT_BASE    = vec3(0.014, 0.019, 0.025);

const vec3 HORIZON_SUNSET_COLOR = vec3(1.0, 0.648, 0.37824);
const vec3 HORIZON_DAY_COLOR    = vec3(0.65, 0.91, 1.3); // B > 1.0 by design; clips on linToSrgb
const vec3 HORIZON_NIGHT_BASE   = vec3(0.0213, 0.0306, 0.0387);

const vec3 ZENITH_SKY_RAIN_COLOR  = vec3(0.7, 0.85, 1.0);
const vec3 HORIZON_SKY_RAIN_COLOR = vec3(0.35, 0.425, 0.5);

const vec3 WATER_COLOR      = vec3(0.05, 0.1, 0.11);
const vec3 NV_COLOR         = vec3(0.5, 0.8, 1.0);
const vec3 CANDLE_BASELIGHT = vec3(0.27475, 0.17392353, 0.0899);

float sat(float x) { return clamp(x, 0.0, 1.0); }
float muLuma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float muColorAverage(vec3 c) { return (c.r + c.g + c.b) * 0.3333333333; }

float fourthPow(float x) { float x2 = x * x; return x2 * x2; }
float sixthPow(float x)  { float x2 = x * x; return x2 * x2 * x2; }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(50.0));
}

// 2x2 coherent Bayer index in [0, 3] and phase in {0.125, 0.375, 0.625, 0.875}.
int bayer2x2Idx(vec2 p) {
    ivec2 ip = ivec2(p) & 1;
    return ip.x + (ip.y << 1);
}

float bayer2x2(vec2 p) {
    const float B[4] = float[4](0.125, 0.625, 0.875, 0.375);
    return B[bayer2x2Idx(p)];
}

struct MuTime {
    float worldTime;
    float dayMoment;
    float dayMixer;
    float nightMixer;
    float dayNightMix;
    float volDayMixer;
    float nightBrightPhase;
};

MuTime evalMuTime() {
    MuTime t;
    t.worldTime = extra[17].x;
    t.dayMoment = (t.worldTime * 0.001) * 0.04166666666666667;
    float dmDay = t.dayMoment - 0.25;
    float dmNight = t.dayMoment - 0.75;
    t.dayMixer   = clamp(-(dmDay * dmDay) * 20.0 + 1.25, 0.0, 1.0);
    t.nightMixer = clamp(-(dmNight * dmNight) * 50.0 + 3.125, 0.0, 1.0);

    if (t.worldTime < 12485.0 || t.worldTime >= 23515.0) {
        t.dayNightMix = 1.0;
    } else if (t.worldTime < 13085.0) {
        t.dayNightMix = 1.0 - (t.worldTime - 12485.0) * 0.0016666666666666668;
    } else if (t.worldTime < 22915.0) {
        t.dayNightMix = 0.0;
    } else {
        t.dayNightMix = (t.worldTime - 22915.0) * 0.0016666666666666668;
    }

    float vd = t.dayMoment * 4.0 - 1.0;
    float vn = t.dayMoment * 4.0 - 3.0;
    t.volDayMixer = max(
        clamp((-fourthPow(vd) + 1.0) * 7.0 + 1.0, 1.0, 8.0),
        clamp((-fourthPow(vn) + 1.0) * 7.0 + 1.0, 1.0, 8.0)
    );

    float mp = floor(extra[23].w + 0.5);
    t.nightBrightPhase = 0.60 + 0.15 * abs(4.0 - mp);
    return t;
}

vec3 dayBlend(MuTime t, vec3 sunset, vec3 day, vec3 night) {
    vec3 dayColor   = mix(sunset, day, t.dayMixer);
    vec3 nightColor = mix(sunset, night, t.nightMixer);
    return mix(dayColor, nightColor, step(0.5, t.dayMoment));
}

float dayBlendFloat(MuTime t, float sunset, float day, float night) {
    return mix(mix(sunset, day, t.dayMixer), mix(sunset, night, t.nightMixer), step(0.5, t.dayMoment));
}

// Per spec §2.3, MakeUp's transposed (rgbToXyz, xyzToRgb) matrix pair multiplies to I to 1.4e-7,
// so rgbToXyz -> mix -> xyzToRgb equals exact IEC sRGB->lin -> mix -> lin->sRGB -> clamp(0, 1).
vec3 muSrgbToLin(vec3 rgb) {
    vec3 mask = vec3(greaterThan(rgb, vec3(0.04045)));
    return mix(rgb * (1.0 / 12.92), pow(max((rgb + vec3(0.055)) * (1.0 / 1.055), vec3(0.0)), vec3(2.4)), mask);
}

vec3 muLinToSrgb(vec3 rgb) {
    vec3 mask = vec3(greaterThan(rgb, vec3(0.0031308)));
    return clamp(mix(rgb * 12.92, 1.055 * pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.4)) - vec3(0.055), mask), vec3(0.0), vec3(1.0));
}

float getIrisNear() { return clipPlanes.x > 1e-4 ? clipPlanes.x : 0.05; }
// Iris 'far' uniform is effectiveRenderDistance * 16 (extra[16].x), NOT getDepthFar() (4x larger).
float getIrisFar()  { return extra[16].x > 1.0 ? extra[16].x : max(clipPlanes.y, 16.0); }

// Fast view-space ray direction from UV in [0, 1] using diagonal gbufferProjectionInverse.
vec3 uvToViewDir(vec2 uv) {
    vec2 ndc = uv * 2.0 - 1.0;
    return vec3(gbufferProjectionInverse[0][0] * ndc.x + gbufferProjectionInverse[3][0],
                gbufferProjectionInverse[1][1] * ndc.y + gbufferProjectionInverse[3][1],
                -1.0);
}

vec3 getSunPosView() {
    vec3 sp = extra[22].xyz;
    if (dot(sp, sp) > 1e-4) return sp;
    return (gbufferModelView * vec4(safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45)) * 100.0, 0.0)).xyz;
}

vec3 getShadowLightPosView() {
    vec3 lp = extra[23].xyz;
    if (dot(lp, lp) > 1e-4) return lp;
    return (gbufferModelView * vec4(safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45)) * 100.0, 0.0)).xyz;
}

vec3 getUpVectorView() {
    return safeNorm(gbufferModelView[1].xyz, vec3(0.0, 1.0, 0.0));
}

vec3 evalZenithRgb(MuTime t, float rain) {
    vec3 z = dayBlend(t, ZENITH_SUNSET_COLOR, ZENITH_DAY_COLOR, ZENITH_NIGHT_BASE * t.nightBrightPhase);
    return mix(z, ZENITH_SKY_RAIN_COLOR * muLuma(z), rain);
}

vec3 evalHorizonRgb(MuTime t, float rain) {
    vec3 h = dayBlend(t, HORIZON_SUNSET_COLOR, HORIZON_DAY_COLOR, HORIZON_NIGHT_BASE * t.nightBrightPhase);
    return mix(h, HORIZON_SKY_RAIN_COLOR * muLuma(h), rain);
}

// Closed-form temporal expectation of MakeUp prepare.fsh smoothstep(0, 1, pow(clamp(nu + d, 0, 1), 0.333))
// averaged over uniform d in [-0.03125, +0.03125] (matches AA_TYPE == 2 TAA without single-frame dither noise).
// Antiderivative of 3*x^(2/3) - 2*x is F(x) = 1.8 * x * x^(2/3) - x^2.
float skyMixAntideriv(float x) {
    return x * (1.8 * pow(x, 0.6666667) - x);
}

float evalSkyMixFactor(float nu) {
    if (nu <= -0.03125) return 0.0;
    if (nu >= 0.12) {
        float t = pow(min(nu, 1.0), 0.333);
        return t * t * (3.0 - 2.0 * t);
    }
    float a = max(nu - 0.03125, 0.0);
    float b = nu + 0.03125;
    float fa = (a > 0.0) ? skyMixAntideriv(a) : 0.0;
    return clamp((skyMixAntideriv(b) - fa) * 16.0, 0.0, 1.0);
}

vec3 evalPrepareSkyLin(vec3 nfragpos, vec3 upVec, vec3 horizonLin, vec3 zenithLin) {
    float f = evalSkyMixFactor(dot(nfragpos, upVec));
    return muLinToSrgb(mix(horizonLin, zenithLin, f));
}
float starHash(vec3 p) {
    p = fract(p * vec3(443.8975, 397.2973, 491.1871));
    p += dot(p, p.yxz + 19.19);
    return fract((p.x + p.y) * p.z);
}

// Exact quantized 32x32 vanilla MC 1.21.1 sun.png on quad [-30, +30] at y=100 (1 texel = 0.01875 gnomonic).
// Core 8x8 (r <= 3), warm stepped radial glow (r >= 4, max error 1.5/255 vs sun.png).
vec3 evalVanillaSun(vec2 sp) {
    vec2 ap = abs(sp);
    float d = max(ap.x, ap.y);
    if (d >= 0.30) return vec3(0.0);

    vec2 tc = floor(ap * (16.0 / 0.30)); // 0..15 in quadrant
    float m = max(tc.x, tc.y);
    if (m <= 1.5) return vec3(1.0, 1.0, 217.0 / 255.0);
    if (m <= 2.5) return vec3(1.0, 1.0, 170.0 / 255.0);
    if (m <= 3.5) return vec3(1.0, 213.0 / 255.0, 74.0 / 255.0);

    float dr = length(tc + vec2(0.5));
    float t = clamp(1.0 - (dr - 4.0) * (1.0 / 13.5), 0.0, 1.0);
    float g = (44.0 / 255.0) * pow(t, 1.7);
    return vec3(g, g, g * 0.39);
}

// Vanilla MC 1.21.1 moon_phases.png (quad [-20, +20] at y=-100; core r = 0.050).
vec3 evalVanillaMoon(vec2 mp, float phase) {
    float d = max(abs(mp.x), abs(mp.y));
    if (d >= 0.050) return vec3(0.0);

    float u = mp.x * 20.0; // [-1, 1]
    float lit = 1.0;
    int pi = int(clamp(floor(phase + 0.5), 0.0, 7.0));
    if (pi == 1)      lit = smoothstep(0.35, 0.45, -u);
    else if (pi == 2) lit = smoothstep(-0.05, 0.05, -u);
    else if (pi == 3) lit = smoothstep(-0.45, -0.35, -u);
    else if (pi == 4) lit = 0.12;
    else if (pi == 5) lit = smoothstep(-0.45, -0.35, u);
    else if (pi == 6) lit = smoothstep(-0.05, 0.05, u);
    else if (pi == 7) lit = smoothstep(0.35, 0.45, u);

    float tex = 0.82 + 0.18 * textureLod(uNoise, mp * 12.0 + vec2(0.27, 0.61), 0.0).g;
    return vec3(0.86, 0.90, 0.96) * tex * mix(0.10, 1.0, lit);
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));

    if (abs(worldState.w) >= 0.5) {
        fragColor = vec4(cleanHDR(extra[19].rgb), 1.0);
        return;
    }

    vec3 nfragpos = safeNorm(uvToViewDir(uv), vec3(0.0, 0.0, -1.0));
    vec3 rd = safeNorm(mat3(gbufferModelViewInverse) * nfragpos, vec3(0.0, 0.25, 0.96));

    MuTime mt = evalMuTime();
    float rain = sat(worldState.y);
    float clearF = 1.0 - rain;

    vec3 zenithLin = muSrgbToLin(evalZenithRgb(mt, rain));
    vec3 horizonLin = muSrgbToLin(evalHorizonRgb(mt, rain));

    // 1. Exact MakeUp prepare.fsh base sky gradient (closed-form temporal mean of dither).
    vec3 sky = evalPrepareSkyLin(nfragpos, getUpVectorView(), horizonLin, zenithLin);

    // 2 & 3. Sun, moon, and stars (only compute celestial basis when visible above horizon/clear).
    if (clearF > 0.001) {
        vec3 sunDir = safeNorm(mat3(gbufferModelViewInverse) * getSunPosView(),
                               safeNorm(sunDirWorld.xyz, vec3(0.0, 0.6, 0.8)));
        float cosS = dot(rd, sunDir);
        float starVis = sat((1.0 - mt.dayNightMix) * clearF);
        bool needSun = (cosS > 0.90 && sunDir.y > -0.08);
        bool needMoon = (cosS < -0.90 && sunDir.y < 0.08);
        bool needStars = (starVis > 0.01 && rd.y > 0.0);

        if (needSun || needMoon || needStars) {
            float rotDeg = (abs(extra[16].w) > 1e-4) ? extra[16].w : -25.0;
            float rotRad = radians(rotDeg);
            vec3 localX = vec3(0.0, sin(rotRad), cos(rotRad));
            localX = safeNorm(localX - sunDir * dot(localX, sunDir), vec3(0.0, 0.0, 1.0));
            vec3 localZ = safeNorm(cross(localX, sunDir), vec3(1.0, 0.0, 0.0));

            if (needStars) {
                vec3 celDir = vec3(dot(rd, localX), cosS, dot(rd, localZ)) * 220.0;
                vec3 cell = floor(celDir);
                float h = starHash(cell);
                if (h > 0.9965) {
                    float sMask = smoothstep(0.32, 0.05, length(fract(celDir) - 0.5));
                    float sBright = clamp(((h - 0.9965) * (1.0 / 0.0035)) * sMask * starVis * 0.6, 0.0, 1.0);
                    sky += sky * min(sBright * 2.0, 1.0);
                }
            }

            if (needSun || needMoon) {
                float lightL = muLuma(dayBlend(mt, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_BASE * mt.nightBrightPhase));
                float skyLumaCorr = 3.5 / max((lightL * -2.5) + 3.5, 0.01);
                if (needSun) {
                    vec2 sp = vec2(dot(rd, localX), dot(rd, localZ)) / cosS;
                    float sunHorizon = smoothstep(-0.08, 0.02, sunDir.y);
                    sky += evalVanillaSun(sp) * (skyLumaCorr * clearF * sunHorizon);
                }
                if (needMoon) {
                    vec2 mp = vec2(dot(rd, localX), dot(rd, localZ)) / (-cosS);
                    float moonHorizon = smoothstep(-0.08, 0.02, -sunDir.y);
                    sky += evalVanillaMoon(mp, extra[23].w) * (skyLumaCorr * clearF * moonHorizon);
                }
            }
        }
    }

    // 4. Composite half-res volumetric clouds with exact 4-tap 2x2 Bayer-canceling box upsample.
    if (rd.y > 0.055) {
        vec2 ht = 0.5 / max(vec2(textureSize(uSkyClouds, 0)), vec2(1.0));
        vec4 cl = 0.25 * (
            textureLod(uSkyClouds, uv + vec2( ht.x,  ht.y), 0.0) +
            textureLod(uSkyClouds, uv + vec2(-ht.x,  ht.y), 0.0) +
            textureLod(uSkyClouds, uv + vec2( ht.x, -ht.y), 0.0) +
            textureLod(uSkyClouds, uv + vec2(-ht.x, -ht.y), 0.0)
        );
        sky = sky * sat(cl.a) + clamp(cl.rgb, vec3(0.0), vec3(50.0));
    }

    // 5. MakeUp deferred.fsh underwater sky blend (spec §4.3).
    if (playerState.x > 0.5 && playerState.x < 1.5) {
        float eyeSkyFactor = (extra[18].w * 0.8 + 48.0) * 0.004166666666666667;
        vec3 uwCol = dayBlendFloat(mt, 1.0, 1.0, 0.1) * WATER_COLOR * eyeSkyFactor;
        sky = mix(uwCol, sky, max(clamp(rd.y - 0.1, 0.0, 1.0), rain));
    }

    fragColor = vec4(cleanHDR(sky), 1.0);
}