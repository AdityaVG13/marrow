#version 410 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - half-res volumetric clouds.
// Output: .rgb = premultiplied MakeUp cloud color, .a = transmittance [0, 1].

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;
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
// Native hardware bilinear fetch from uPackAux (clouds_natural_512_R_8bit.png, GL_LINEAR/GL_REPEAT);
// falls back to uNoise if the 64x64 bluenoise placeholder is bound.
float sampleCloudNoise(vec2 uv, bool hasPackCloud) {
    if (!hasPackCloud) {
        float g = textureLod(uNoise, uv * 2.0, 0.0).g;
        return clamp((g - 0.5310) * 1.0939 + 0.5015, 0.0, 1.0);
    }
    return textureLod(uPackAux, uv, 0.0).r;
}

void evalCloudColors(MuTime t, float rain, out float umbral, out vec3 cloudColor, out vec3 darkCloudColor) {
    umbral = (smoothstep(1.0, 0.0, rain) * 0.3) + 0.25;

    darkCloudColor = evalZenithRgb(t, rain);
    vec3 lightNight = LIGHT_NIGHT_BASE * t.nightBrightPhase;
    vec3 cloudColorAux = mix(
        dayBlend(t, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, lightNight * vec3(0.5, 0.6, 0.75)),
        ZENITH_SKY_RAIN_COLOR * muColorAverage(darkCloudColor),
        rain
    );

    cloudColor = mix(
        clamp(mix(vec3(muLuma(cloudColorAux)), cloudColorAux, 0.5) * 1.5, vec3(0.0), vec3(1.4)),
        dayBlend(t, HORIZON_SUNSET_COLOR, HORIZON_DAY_COLOR, HORIZON_NIGHT_BASE * t.nightBrightPhase),
        0.3
    );
    cloudColor = mix(cloudColor, HORIZON_SKY_RAIN_COLOR * muLuma(cloudColorAux) * 5.0, rain);

    darkCloudColor = mix(darkCloudColor, cloudColor, 0.22);
    darkCloudColor = mix(darkCloudColor, dayBlend(t, cloudColorAux, darkCloudColor, darkCloudColor), 0.4);
}

void main() {
    if (abs(worldState.w) >= 0.5) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec3 eyeDir = safeNorm(mat3(gbufferModelViewInverse) * uvToViewDir(uv), vec3(0.0, 0.0, -1.0));

    float horizonFade = clamp((eyeDir.y - 0.06) * 5.0, 0.0, 1.0);
    if (horizonFade <= 0.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    MuTime mt = evalMuTime();
    float rain = sat(worldState.y);

    float umbral;
    vec3 cloudColor, darkCloudColor;
    evalCloudColors(mt, rain, umbral, cloudColor, darkCloudColor);

    vec3 basePos = cameraPos.xyz;
    float viewYInv = 1.0 / eyeDir.y;
    vec3 intersectionPos    = eyeDir * ((319.0 - basePos.y) * viewYInv) + basePos;
    vec3 intersectionPosSup = eyeDir * ((590.0 - basePos.y) * viewYInv) + basePos;

    // Exact MakeUp 9.4c get_cloud (V_CLOUDS == 1, CLOUD_VOL_STYLE == 0, CLOUD_STEPS_AVG == 10).
    // 2x2 Bayer phase cancels cleanly under sky_full's 4-tap box upsample (matches TAA average).
    const float INV_SAMPLES = 0.1;
    const float UV_SCALE = 0.0002777777777777778; // 1 / 3600
    vec3 increment = (intersectionPosSup - intersectionPos) * INV_SAMPLES;
    float incrementDist = length(increment);
    float opacityDist = 40.65 * viewYInv;
    float invOneMinusUmbral = 1.0 / max(1.0 - umbral, 1e-4);
    float scroll = extra[21].w * 0.0016666666666666666; // 1 / 600

    float dither = bayer2x2(gl_FragCoord.xy);
    vec2 curUv = (intersectionPos.xz + increment.xz * dither) * UV_SCALE + vec2(scroll);
    vec2 stepUv = increment.xz * UV_SCALE;
    float curY = intersectionPos.y + increment.y * dither;
    float stepY = increment.y;

    bool hasPackCloud = textureSize(uPackAux, 0).x >= 256;

    float cloudValue = 0.0;
    float density = 0.0;
    bool firstContact = true;

    for (int i = 0; i < 10; i++) {
        float cv = (sampleCloudNoise(curUv, hasPackCloud) - umbral) * invOneMinusUmbral;
        float surfaceInf = 375.0 - cv * 56.0;
        float surfaceSup = 375.0 + cv * 215.0;
        float cloudThickness = surfaceSup - surfaceInf;
        float currentOpacity = 0.0;

        if (curY > surfaceInf && curY < surfaceSup) {
            currentOpacity = min(incrementDist, cloudThickness);
        } else if (cloudThickness > 0.0 && i > 0) {
            float distAux = min(abs(curY - surfaceInf), abs(curY - surfaceSup));
            if (distAux < 6.0975) {
                float blurFactor = 1.0 - distAux * (1.0 / 6.0975);
                currentOpacity = min(blurFactor * incrementDist, cloudThickness);
            }
        }

        if (currentOpacity > 0.0) {
            cloudValue += currentOpacity;
            if (firstContact) {
                firstContact = false;
                density = (surfaceSup - curY) * (1.0 / 271.0);
            }
        }
        curUv += stepUv;
        curY += stepY;
    }

    if (cloudValue <= 1e-5) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    cloudValue = min(cloudValue / max(opacityDist, 1e-4), 1.0);
    density = clamp(density, 0.0001, 1.0);

    vec3 sunWorld = safeNorm(mat3(gbufferModelViewInverse) * getSunPosView(),
                             safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45)));
    float b = dot(eyeDir, sunWorld);
    float bright = clamp(b * b * b, 0.0, 1.0);

    float clearF = 1.0 - rain;
    float attFactor = 1.0 - 0.25 * bright * clearF;
    vec3 col = mix(cloudColor, darkCloudColor, sqrt(density)) * attFactor;
    float cvQuarter = sqrt(sqrt(cloudValue));
    col *= 1.0 + 12.0 * (1.0 - cvQuarter) * bright * bright * clearF;

    float alpha = cloudValue * horizonFade;
    fragColor = vec4(cleanHDR(col * alpha), clamp(1.0 - alpha, 0.0, 1.0));
}