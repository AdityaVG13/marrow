#version 410 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - final post-processing pass.
// Implements coherent 3-pair DBAO, 16-tap M4-calibrated auto-exposure, fluid fog,
// VOL_LIGHT == 1 screen-space godrays, warp-coalesced 8-tap MakeUp bloom (+ uBloom),
// and exact custom_sigmoid tonemapper (NO gamma encode — MakeUp operates in sRGB space).

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;
uniform sampler2D uBloom;
uniform sampler2D uNoise;
uniform sampler2D uSkyClouds;
uniform sampler2D uOpaqueHdr;
uniform sampler2D uOpaqueDepth;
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
float muLd(float depth, float nearP, float farP) {
    return (2.0 * nearP) / max(farP + nearP - depth * (farP - nearP), 1e-5);
}

vec3 finite01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

// Fast 16-tap (4x4) L1-broadcast estimation of MakeUp's 5 summed coarsest-mip taps of colortex1.
// Weights top row by 0.78 (matching Apple Silicon NPOT glGenerateMipmap top-edge rolloff at 2560x1440)
// and uses k = 4.68 to match MakeUp's converged Iris exposure (compensating pre-DBAO uHdr).
float tapExpLuma(vec2 p) {
    return min(muLuma(textureLod(uHdr, p, 0.0).rgb), 1.5);
}

float evalMakeUpExposure() {
    float r0 = tapExpLuma(vec2(0.125, 0.125)) + tapExpLuma(vec2(0.375, 0.125))
             + tapExpLuma(vec2(0.625, 0.125)) + tapExpLuma(vec2(0.875, 0.125));
    float r1 = tapExpLuma(vec2(0.125, 0.375)) + tapExpLuma(vec2(0.375, 0.375))
             + tapExpLuma(vec2(0.625, 0.375)) + tapExpLuma(vec2(0.875, 0.375));
    float r2 = tapExpLuma(vec2(0.125, 0.625)) + tapExpLuma(vec2(0.375, 0.625))
             + tapExpLuma(vec2(0.625, 0.625)) + tapExpLuma(vec2(0.875, 0.625));
    float r3 = tapExpLuma(vec2(0.125, 0.875)) + tapExpLuma(vec2(0.375, 0.875))
             + tapExpLuma(vec2(0.625, 0.875)) + tapExpLuma(vec2(0.875, 0.875));
    float wSum = (r0 + r1 + r2) * 1.0733333 + r3 * 0.78;
    float sceneLuma = clamp(wSum * (4.70 / 16.0), 0.0005, 100.0);
    return exp(-sceneLuma) * 3.03 + 0.6;
}

// Lean cache-coherent MakeUp 9.4c DBAO (3 golden-angle pairs = 6 taps, AO_STRENGTH == 0.70).
// Precomputed 2x2 Bayer rotations eliminate per-pixel sin/cos and suppress single-frame speckle.
float evalMakeUpDbao(vec2 uv, float rawDepth, float linearDepth, float irisNear, float irisFar,
                     float aspectInv, float fovYInv, float rain, int bIdx) {
    float handCheck = (rawDepth < 0.56) ? 1024.0 : 1.0;
    float farAndCheck = handCheck * 2.0 * irisFar;
    float rad = min(fovYInv / max(linearDepth * irisFar, 1e-4), 0.065);
    vec2 scaleFactor = vec2(aspectInv * rad, rad) * (1.0 / 3.0);

    // 4 coherent 2x2 Bayer rotation vectors (phase in {0.125, 0.625, 0.875, 0.375} * golden * PI).
    const vec2 ROT[4] = vec2[4](
        vec2( 0.8045,  0.5939),
        vec2(-0.9999,  0.0099),
        vec2( 0.3547, -0.9350),
        vec2(-0.2960,  0.9552)
    );
    const float PH[4] = float[4](0.125, 0.625, 0.875, 0.375);
    // Golden-angle step increment: cos/sin(1.6180339887 * PI).
    const vec2 GSTEP = vec2(0.362308, -0.932058);

    vec2 dir = ROT[bIdx];
    float ds = PH[bIdx];
    float ao = 0.0;

    for (int i = 0; i < 3; i++) {
        vec2 offset = dir * (ds * scaleFactor);

        float d1 = textureLod(uOpaqueDepth, clamp(uv + offset, vec2(0.0), vec2(1.0)), 0.0).r;
        float cd1 = (linearDepth - muLd(d1, irisNear, irisFar)) * farAndCheck;
        float angle = clamp(0.5 - cd1, 0.0, 1.0);
        float dist  = clamp(0.25 * cd1 - 1.0, 0.0, 1.0);

        float d2 = textureLod(uOpaqueDepth, clamp(uv - offset, vec2(0.0), vec2(1.0)), 0.0).r;
        float cd2 = (linearDepth - muLd(d2, irisNear, irisFar)) * farAndCheck;
        angle += clamp(0.5 - cd2, 0.0, 1.0);
        dist  += clamp(0.25 * cd2 - 1.0, 0.0, 1.0);

        ao += min(angle + dist, 1.0);

        dir = vec2(dir.x * GSTEP.x - dir.y * GSTEP.y, dir.x * GSTEP.y + dir.y * GSTEP.x);
        ds += 1.0;
    }

    ao = sqrt(max((ao * (1.0 / 3.0)) * 0.70 + 0.30, 0.0));
    float attArg = clamp(linearDepth * 1.6, 0.0, 1.0);
    float aoAtt = (rain < 1e-4) ? sixthPow(attArg) : pow(attArg, mix(6.0, 1.0, rain));
    return mix(ao, 1.0, aoAtt);
}

vec3 sampleBloomTap(vec2 p, float exposure) {
    vec3 s = clamp(textureLod(uHdr, clamp(p, vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0), vec3(1.45));
    float bl = smoothstep(0.85, 1.0, muLuma(s * exposure)) * 0.5;
    return s * bl;
}


uniform vec4 uV4Knobs;  // (exposureMul, contrastMul, saturationMul, temperature)
uniform vec4 uV4Knobs2; // (bloomMul, fogMul, emissiveGlowMul, sunIntensityMul)

vec3 applyV4Knobs(vec3 srgb) {
    if (uV4Knobs.x <= 0.001) return srgb;
    if (abs(uV4Knobs.x - 1.0) <= 1e-4 && abs(uV4Knobs.y - 1.0) <= 1e-4 &&
        abs(uV4Knobs.z - 1.0) <= 1e-4 && abs(uV4Knobs.w) <= 1e-4) return srgb;
    vec3 k = pow(max(srgb, vec3(0.0)), vec3(2.2));
    k *= max(uV4Knobs.x, 0.05);
    float temp = uV4Knobs.w;
    k *= vec3(1.0 + temp * 0.65, 1.0 + temp * 0.08, 1.0 - temp * 0.56);
    k = clamp(pow(max(k, vec3(0.0)), vec3(1.0 / 2.2)), vec3(0.0), vec3(1.0));
    float kl = dot(k, vec3(0.2126, 0.7152, 0.0722));
    k = mix(vec3(kl), k, clamp(uV4Knobs.z, 0.0, 2.5));
    k = mix(vec3(0.5), k, clamp(uV4Knobs.y, 0.2, 2.2));
    return clamp(k, vec3(0.0), vec3(1.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec3 blockColor = cleanHDR(textureLod(uHdr, uv, 0.0).rgb);

    if (ctrl.w < 0.5) {
        fragColor = vec4(finite01(blockColor), 1.0);
        return;
    }

    float rawDepth = textureLod(uOpaqueDepth, uv, 0.0).r;

    MuTime mt = evalMuTime();
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    int eyeInWater = int(floor(playerState.x + 0.5));
    float irisNear = getIrisNear();
    float irisFar = getIrisFar();
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.x * max(screenSize.w, 1e-6));
    float aspectInv = 1.0 / max(aspect, 0.01);

    int bIdx = bayer2x2Idx(gl_FragCoord.xy);
    float linearDepth = muLd(rawDepth, irisNear, irisFar);

    // 1. Deferred DBAO on opaque pixels only (skip sky & far terrain where aoAtt == 1).
    if (rawDepth < 0.9999 && linearDepth < 0.625) {
        vec3 opaqueColor = textureLod(uOpaqueHdr, uv, 0.0).rgb;
        bool isOpaque = all(lessThanEqual(abs(blockColor - opaqueColor), vec3(1e-4)));
        if (isOpaque) {
            float fovYInv = (1.0 / max(atan(1.0 / max(abs(gbufferProjection[1][1]), 1e-4)), 1e-4)) * 0.5;
            blockColor *= evalMakeUpDbao(uv, rawDepth, linearDepth, irisNear, irisFar,
                                         aspectInv, fovYInv, rain, bIdx);
        }
    }

    // 2. Auto-exposure (converged steady-state target_exp, spec §8.1).
    float exposure = evalMakeUpExposure();

    // 3. Fluid fog (underwater / lava, spec §5.2).
    if (eyeInWater == 1) {
        float waterAbsorption = clamp(1.0 - pow(max(1.0 - linearDepth, 0.0), 4.4), 0.0, 1.0);
        vec3 dlc = dayBlend(mt, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_BASE * mt.nightBrightPhase);
        dlc = mix(dlc, ZENITH_SKY_RAIN_COLOR * muLuma(dlc), rain);
        float eyeSkyFactor = (extra[18].w * 0.8 + 48.0) * 0.004166666666666667;
        blockColor = mix(blockColor, WATER_COLOR * dlc * eyeSkyFactor, waterAbsorption);
    } else if (eyeInWater == 2) {
        blockColor = mix(blockColor, vec3(1.0, 0.1, 0.0), clamp(sqrt(max(linearDepth * irisFar * 0.125, 0.0)), 0.0, 1.0));
    }

    // 4. Screen-space godrays (VOL_LIGHT == 1, CHEAP_GODRAY_SAMPLES == 4, spec §5.3).
    if (overworld && rain < 0.999) {
        vec3 sunPosView = getSunPosView();
        vec3 astroLightPos = (mt.dayNightMix >= 0.5) ? sunPosView : -sunPosView;
        vec3 astroDirView = safeNorm(astroLightPos, vec3(0.0, 1.0, 0.0));
        // Dot products are rotation-invariant: stay in view space (no mat4*mat4!).
        vec3 centerViewDir = safeNorm(vec3(gbufferProjectionInverse[3][0], gbufferProjectionInverse[3][1], -1.0), vec3(0.0, 0.0, -1.0));
        float centerDot = clamp(dot(centerViewDir, astroDirView), 0.0, 1.0);
        if (centerDot > 1e-4) {
            vec3 eyeViewDir = safeNorm(uvToViewDir(uv), vec3(0.0, 0.0, -1.0));
            float volBase = clamp(centerDot * dot(eyeViewDir, astroDirView), 0.0, 1.0);
            float volInt = pow(volBase, mt.volDayMixer) * 0.5 * abs(mt.dayNightMix * 2.0 - 1.0);

            if (volInt > 1e-4) {
                // Exact MakeUp row-vector * matrix projection quirk (spec §5.3).
                vec4 tpos = vec4(astroLightPos, 1.0) * gbufferProjection;
                vec2 lightpos = (tpos.xy / (abs(tpos.z) > 1e-6 ? tpos.z : 1.0)) * 0.5 + 0.5;

                float comp = 1.0 - (irisNear / max(irisFar * irisFar, 1.0));
                vec2 rayStep = (lightpos - uv) * 0.2;
                float ditherGr = bayer2x2(gl_FragCoord.xy);
                vec2 d2 = uv + rayStep * ditherGr;
                float volLight = step(comp, textureLod(uOpaqueDepth, clamp(d2, vec2(0.0), vec2(1.0)), 0.0).r);
                d2 += rayStep;
                volLight += step(comp, textureLod(uOpaqueDepth, clamp(d2, vec2(0.0), vec2(1.0)), 0.0).r);
                d2 += rayStep;
                volLight += step(comp, textureLod(uOpaqueDepth, clamp(d2, vec2(0.0), vec2(1.0)), 0.0).r);
                d2 += rayStep;
                volLight += step(comp, textureLod(uOpaqueDepth, clamp(d2, vec2(0.0), vec2(1.0)), 0.0).r);
                volLight *= 0.25;

                float volAtt = (eyeInWater == 0) ? 1.0 : (0.1 + extra[18].w * 0.002);
                vec3 volColor = dayBlend(mt, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_BASE * mt.nightBrightPhase)
                              * 1.2 * volAtt;
                blockColor = mix(blockColor, volColor * volLight, volInt * (volLight * 0.5 + 0.5) * (1.0 - rain));
            }
        }
    }

    // 5. Powder snow fog (runs after godrays per spec §5.2).
    if (eyeInWater == 3) {
        blockColor = mix(blockColor, vec3(0.7, 0.8, 1.0) / max(exposure, 1e-4), clamp(linearDepth * irisFar * 0.5, 0.0, 1.0));
    }

    blockColor = clamp(blockColor, vec3(0.0), vec3(50.0));

    // 6. Warp-coalesced 8-tap MakeUp bloom (matches BLOOM_SAMPLES == 3.0 mean radius 0.05) + uBloom halo.
    // Fixed non-rotated offsets keep L2 cache lines shared across adjacent pixels and eliminate speckle.
    vec2 r1 = vec2(0.032 * aspectInv, 0.032);
    vec2 r2 = vec2(0.048 * aspectInv, 0.048);
    vec3 blurSample = sampleBloomTap(uv + vec2( r1.x,  0.0),  exposure)
                    + sampleBloomTap(uv + vec2(-r1.x,  0.0),  exposure)
                    + sampleBloomTap(uv + vec2( 0.0,   r1.y), exposure)
                    + sampleBloomTap(uv + vec2( 0.0,  -r1.y), exposure)
                    + sampleBloomTap(uv + vec2( r2.x,  r2.y), exposure)
                    + sampleBloomTap(uv + vec2(-r2.x,  r2.y), exposure)
                    + sampleBloomTap(uv + vec2( r2.x, -r2.y), exposure)
                    + sampleBloomTap(uv + vec2(-r2.x, -r2.y), exposure);
    vec3 bloomHi = (extra[16].z > 0.5) ? (clamp(textureLod(uBloom, uv, 0.0).rgb, vec3(0.0), vec3(50.0)) * 0.18) : vec3(0.0);
    if (uV4Knobs2.x > 0.001 && abs(uV4Knobs2.x - 1.0) > 1e-4) {
        float bm = clamp(uV4Knobs2.x, 0.0, 3.0);
        float boostHi = bm * (bm > 1.0 ? (1.0 + (bm - 1.0) * 0.7) : 1.0);
        blockColor = clamp(blockColor + blurSample * (0.125 * bm) + bloomHi * boostHi, vec3(0.0), vec3(50.0));
    } else {
        blockColor = clamp(blockColor + blurSample * 0.125 + bloomHi, vec3(0.0), vec3(50.0));
    }

    // 6b. Depth-aware atmospheric mist override (exact 0-bit no-op at default fogMul == 1.0)
    if (overworld && eyeInWater == 0 && uV4Knobs2.y > 0.001 && abs(uV4Knobs2.y - 1.0) > 1e-4) {
        float fm = clamp(uV4Knobs2.y, 0.0, 3.0);
        float farP = max(clipPlanes.y, irisFar);
        bool hasDepthF = (rawDepth > 0.0);
        bool isSkyF = (!hasDepthF) || (rawDepth >= 0.9999);
        float eyeZ = isSkyF ? farP : (2.0 * irisNear * farP) / max(farP + irisNear - (2.0 * rawDepth - 1.0) * (farP - irisNear), 1e-4);
        vec3 viewDirF = safeNorm(uvToViewDir(uv), vec3(0.0, 0.0, -1.0));
        float distF = eyeZ / max(-viewDirF.z, 0.05);
        vec3 rdWF = safeNorm(mat3(gbufferModelViewInverse) * viewDirF, vec3(0.0, 0.0, -1.0));
        vec3 horizCol = clamp(evalHorizonRgb(mt, rain), vec3(0.0), vec3(1.2));
        vec3 mistDay = mix(vec3(0.68, 0.78, 0.92), horizCol * 0.78, 0.55);
        vec3 mistSunset = vec3(0.95, 0.58, 0.34);
        vec3 mistNight = vec3(0.22, 0.28, 0.42);
        vec3 mistTarget = dayBlend(mt, mistSunset, mistDay, mistNight);
        mistTarget = mix(mistTarget, vec3(muLuma(mistTarget)) * vec3(0.84, 0.90, 1.02), rain * 0.7);
        vec3 lightDirF = safeNorm(mat3(gbufferModelViewInverse) * getSunPosView(), vec3(0.0, 1.0, 0.0));
        float sDot = max(dot(rdWF, lightDirF), 0.0);
        float sDot2 = sDot * sDot;
        float sunScat = sDot2 * sDot2 * mt.dayNightMix * (1.0 - mt.dayMixer * 0.65) * (1.0 - rain * 0.7);
        mistTarget += vec3(0.42, 0.24, 0.10) * sunScat;
        mistTarget *= mix(0.35, 1.0, clamp(extra[18].w * (1.0 / 240.0), 0.0, 1.0));
        vec3 mistCol = mistTarget / max(exposure, 1e-4);
        if (fm > 1.0) {
            float extraFog = fm - 1.0;
            float fogF = 0.0;
            if (!isSkyF && rawDepth > 0.56) {
                float hBias = mix(0.65, 1.0, exp(-max(rdWF.y * distF + cameraPos.y - 68.0, 0.0) * 0.012));
                fogF = min(1.0 - exp(-max(distF - 8.0, 0.0) * (0.0115 * extraFog) * hBias), 0.90);
            } else if (isSkyF && hasDepthF) {
                fogF = exp(-max(rdWF.y, 0.0) * 14.0) * min(extraFog * 0.28, 0.52);
            }
            blockColor = mix(blockColor, mistCol, fogF);
        } else if (!isSkyF && rawDepth > 0.56) {
            float clearAmt = (1.0 - fm) * clamp((distF - 16.0) / 110.0, 0.0, 1.0) * 0.22;
            blockColor = max(blockColor + (blockColor - mistCol * 0.65) * clearAmt, vec3(0.0));
        }
    }

    // 7. Exact MakeUp custom_sigmoid tonemapper (lib/tone_maps.glsl, spec §8.5).
    // NO gamma encoding — output goes directly to swapchain.
    vec3 c = min(1.4 * max(blockColor * exposure, vec3(0.0)), vec3(256.0));
    c = c / pow(c * c * sqrt(c) + vec3(1.0), vec3(0.4));
    vec3 outCol = pow(max(c, vec3(0.0)), vec3(1.15));

    fragColor = vec4(applyV4Knobs(finite01(outCol)), 1.0);
}