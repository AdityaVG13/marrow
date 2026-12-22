#version 330 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - water/translucent fragment shader.
// Uses uPackNoise = textures/water_256_RG_8bit.png, exact MakeUp Fresnel, refraction,
// 10-step fastRaymarch SSR (single call site for Metal), smoothstep(0.995, 1.0) sun disc
// (no GGX), 5-step volumetric cloud reflection, and MakeUp glass/translucent shading.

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

uniform sampler2D u_BlockTex;
uniform sampler2D u_LightTex;
uniform sampler2DShadow uShadowTex;
uniform sampler2D uNoise;
uniform sampler2D uSkyClouds;
uniform sampler2D uOpaqueHdr;
uniform sampler2D uOpaqueDepth;
uniform sampler2D uPackNoise;
uniform sampler2D uPackAux;

uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;

in vec4  v_Color;
in vec3  v_VanillaLight;
in vec2  v_LightCoord;
in vec2  v_TexCoord;
in vec3  v_WorldRel;
in vec3  v_ShadowClip;
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;
flat in uint v_MatId;

layout(location = 0) out vec4 fragColor;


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
vec3 evalCandleColor(float lmX, float fragDist) {
    float x = max(lmX, 0.0);
    vec3 candle = CANDLE_BASELIGHT * (x * sqrt(x) + sixthPow(x * 1.17));
    float held = clamp(playerState.w, 0.0, 1.0);
    if (held > 0.01) {
        float distOffset = (held >= 0.75) ? 0.0 : 0.5;
        float handDist = 1.0 - clamp(fragDist * 0.06666666666666667 + distOffset, 0.0, 1.0);
        vec3 handLight = CANDLE_BASELIGHT * (handDist * sqrt(handDist) + sixthPow(handDist * 1.17));
        candle = max(candle, handLight);
    }
    return clamp(candle, vec3(0.0), vec3(4.0));
}

float sampleMakeUpShadow(vec3 shadowClip, vec3 Nworld, vec3 Lworld, float dist3, int bIdx) {
    if (shadowParams.w <= 0.5 || shadowParams.x <= 1.0 || abs(worldState.w) >= 0.5) return 1.0;

    float NdotL = clamp(dot(Nworld, Lworld), 0.0, 1.0);
    vec3 bias = Nworld * min(0.07 + dist3 * 0.005, 0.5) * (2.0 - NdotL);
    vec3 sp = shadowClip + mat3(shadowMatrix) * bias;

    float distBias = shadowParams2.x > 0.001 ? shadowParams2.x : 0.83;
    float factor = mix(1.0, length(sp.xy), distBias);
    sp.xy /= max(factor, 1e-4);
    sp.z  *= 0.25;
    vec3 p = sp * 0.5 + 0.5;

    if (p.x <= 0.001 || p.x >= 0.999 || p.y <= 0.001 || p.y >= 0.999 || p.z <= 0.0 || p.z >= 1.0) {
        return 1.0;
    }

    vec2 dc = p.xy * 2.0 - 1.0;
    float d2 = dot(dc, dc);
    float d4 = d2 * d2;
    float shadowDiffuse = clamp(d4 * d4 * d2, 0.0, 1.0);
    if (shadowDiffuse >= 0.9999) return 1.0;

    const float PH[4] = float[4](0.125, 0.625, 0.875, 0.375);
    const vec2 ROT[4] = vec2[4](
        vec2( 0.707107,  0.707107),
        vec2(-0.707107, -0.707107),
        vec2( 0.707107, -0.707107),
        vec2(-0.707107,  0.707107)
    );
    const float BLUR_UV = 2.0 / 840.0;
    float r = PH[bIdx];
    vec2 dir = ROT[bIdx];
    vec2 off1 = dir * (r * BLUR_UV);
    vec2 off2 = vec2(-dir.y, dir.x) * ((1.0 - r) * BLUR_UV);
    float zBias = r * (6.2831853 * 0.00002) + (0.00026 + 0.00040 * (1.0 - NdotL)) * factor * factor + 0.00016;
    float refZ = p.z - zBias;

    float det = 0.25 * (
        texture(uShadowTex, vec3(p.xy + off1, refZ)) +
        texture(uShadowTex, vec3(p.xy - off1, refZ)) +
        texture(uShadowTex, vec3(p.xy + off2, refZ)) +
        texture(uShadowTex, vec3(p.xy - off2, refZ))
    );
    float sv = det * (2.0 - det);
    return clamp(mix(sv, 1.0, shadowDiffuse), 0.0, 1.0);
}

vec3 srgbToLinFast(vec3 c) {
    c = max(c, vec3(0.0));
    return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878);
}

// Fast diagonal perspective projection (view space -> screen [0, 1]^3).
vec3 cameraToScreen(vec3 p) {
    float w = -p.z;
    if (w <= 1e-4) return vec3(2.0, 2.0, -1.0);
    float invW = 0.5 / w;
    return vec3(
        (gbufferProjection[0][0] * p.x) * invW + 0.5,
        (gbufferProjection[1][1] * p.y) * invW + 0.5,
        (gbufferProjection[2][2] * p.z + gbufferProjection[3][2]) * invW + 0.5
    );
}

// MakeUp 9.4c RAYMARCH_STEPS = 10 endpoint for deterministic dither = 0.5: exp2(9.5) - 1.0.
const float SSR_STEP10_DIST = 723.077344;

// Lean MakeUp 9.4c fastRaymarch (single call site for Metal, early exit on frustum/far escape,
// deterministic dither = 0.5 eliminates un-TAA'd pixel-to-pixel speckle on open water).
// Runs 8 depth-tested steps (out to 180 blocks) for terrain hits and projects surviving open-sky
// rays to MakeUp's 10th-step distance in zero extra taps so reflected sky elevation matches ref.
vec3 fastRaymarch(vec3 direction, vec3 hitPoint, out float infinite) {
    vec3 currentMarchPoint = hitPoint;
    vec3 screenMarchPos = cameraToScreen(hitPoint);
    float prevScreenDepth = screenMarchPos.z;
    float hitPointDepth = screenMarchPos.z;
    float depthDifference = 1.0;
    float screenDepth = 1.0;
    bool searchFlag = false;
    bool hiddens = false;
    bool toFar = false;
    int noHiddenSteps = 0;
    vec3 pathIncrement = vec3(0.0);
    float stepScale = 1.41421356; // exp2(0 + 0.5)

    for (int i = 0; i < 8; i++) {
        if (searchFlag) {
            pathIncrement *= 0.5;
            currentMarchPoint += pathIncrement * sign(depthDifference);
        } else {
            vec3 nextPoint = hitPoint + direction * (stepScale - 1.0);
            pathIncrement = nextPoint - currentMarchPoint;
            currentMarchPoint = nextPoint;
            stepScale *= 2.0;
        }
        vec3 lastScreenMarchPos = screenMarchPos;
        screenMarchPos = cameraToScreen(currentMarchPoint);

        if (screenMarchPos.x < 0.0 || screenMarchPos.x > 1.0 ||
            screenMarchPos.y < 0.0 || screenMarchPos.y > 1.0 ||
            screenMarchPos.z < 0.0) {
            infinite = 1.0;
            return vec3(2.0, 2.0, -1.0);
        }
        if (screenMarchPos.z > 0.9999) {
            toFar = true;
            screenDepth = textureLod(uOpaqueDepth, screenMarchPos.xy, 0.0).r;
            break;
        }

        screenDepth = textureLod(uOpaqueDepth, screenMarchPos.xy, 0.0).r;
        depthDifference = screenDepth - screenMarchPos.z;

        bool hiddenFlag = false;
        if (depthDifference < 0.0 && abs(screenDepth - prevScreenDepth) > abs(screenMarchPos.z - lastScreenMarchPos.z)) {
            hiddenFlag = true;
            hiddens = true;
        } else if (depthDifference > 0.0 && !hiddens) {
            noHiddenSteps++;
        }
        if (!searchFlag && depthDifference < 0.0 && !hiddenFlag) {
            searchFlag = true;
        }
        prevScreenDepth = screenDepth;
    }

    infinite = float(screenDepth > 0.9999);
    if (toFar) {
        if (screenDepth > 0.9999) {
            infinite = 1.0;
            return !searchFlag ? cameraToScreen(hitPoint + direction * SSR_STEP10_DIST) : screenMarchPos;
        }
        if (noHiddenSteps < 3 || screenDepth > hitPointDepth) {
            return screenMarchPos;
        }
        infinite = 1.0;
        return vec3(2.0, 2.0, -1.0);
    }
    if (!searchFlag && screenDepth > 0.9999) {
        return cameraToScreen(hitPoint + direction * SSR_STEP10_DIST);
    }
    return screenMarchPos;
}

void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) {
        discard;
    }

    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = diff.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        vec3 outSrgb = mix(base, u_FogColor.rgb, sat(fogF) * u_FogColor.a);
        fragColor = vec4(extra[16].y > 0.5 ? srgbToLinFast(outSrgb) : outSrgb, sat(diff.a * v_Color.a));
        return;
    }

    vec3 wRel = v_WorldRel;
    float dist3 = length(wRel);
    mat3 mv3 = mat3(gbufferModelView);
    vec3 fragposition = mv3 * wRel;
    vec3 normFrag = fragposition / max(dist3, 1e-6);
    vec3 worldposition = wRel + cameraPos.xyz;
    vec2 screenUv = gl_FragCoord.xy * screenSize.zw;

    // Face normal oriented toward the camera so normalDotEye <= 0.
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));
    float nl2 = dot(nc, nc);
    vec3 Nworld = nl2 > 1e-12 ? nc * inversesqrt(nl2) : vec3(0.0, 1.0, 0.0);
    if (dot(Nworld, wRel) > 0.0) Nworld = -Nworld;

    vec3 tWorld, bWorld;
    if (abs(Nworld.y) > 0.9) {
        tWorld = vec3(1.0, 0.0, 0.0);
        bWorld = vec3(0.0, 0.0, sign(Nworld.y));
    } else {
        tWorld = safeNorm(cross(vec3(0.0, 1.0, 0.0), Nworld), vec3(1.0, 0.0, 0.0));
        bWorld = cross(Nworld, tWorld);
    }

    vec3 waterNormal = safeNorm(mv3 * Nworld, vec3(0.0, 1.0, 0.0));
    vec3 tangent     = safeNorm(mv3 * tWorld, vec3(1.0, 0.0, 0.0));
    vec3 binormal    = safeNorm(mv3 * bWorld, vec3(0.0, 0.0, 1.0));
    vec3 upVector    = getUpVectorView();

    MuTime mt = evalMuTime();
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    int eyeInWater = int(floor(playerState.x + 0.5));
    float nightVision = sat(playerState.y);
    float ftc = extra[21].w;
    float irisNear = getIrisNear();
    float irisFar = getIrisFar();

    vec2 lmcoord = (v_LightCoord * 240.0 + 8.0) * (1.0323886639676114 / 256.0);
    float visibleSky = clamp((lmcoord.y - 0.065) * 1.06951871657754, 0.0, 1.0);
    if (eyeInWater == 1) {
        visibleSky = visibleSky * 0.95 + 0.05;
    }

    vec3 candleColor = evalCandleColor(lmcoord.x, dist3);
    vec3 sunPosView = getSunPosView();
    vec3 astroVector = safeNorm(sunPosView, vec3(0.0, 1.0, 0.0));
    float astroLightStrength = dot(waterNormal, astroVector);
    float signedDirect = mix(-astroLightStrength, astroLightStrength, mt.dayNightMix);
    float directLightStrength = clamp(signedDirect, 0.0, 1.0) * visibleSky;
    float omniStrength = ((signedDirect + 1.0) * 0.25) + 0.75;

    vec3 directLightColor = dayBlend(mt, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_BASE * mt.nightBrightPhase);
    directLightColor = mix(directLightColor, ZENITH_SKY_RAIN_COLOR * muLuma(directLightColor) * 0.4, rain);

    vec3 zenithRgb = evalZenithRgb(mt, rain);
    vec3 omniColor = mix(zenithRgb, directLightColor * 0.45, 0.25);
    vec3 omniColorMin = omniColor * (0.030 / max(muColorAverage(omniColor), 0.0001));
    vec3 omniLight = mix(omniColorMin, max(omniColor, omniColorMin), visibleSky) * omniStrength;

    bool isWater = (v_MatId == 1u);
    bool isGlass = (v_MatId == 12u || v_MatId == 13u || v_MatId == 25u);

    // Exact MakeUp normal_waves using uPackNoise (water_256_RG_8bit.png).
    // Mild distance attenuation on wave_3 (0.125) prevents un-mipped far-ocean aliasing without TAA.
    vec3 waterNormalBase = vec3(0.0, 0.0, 1.0);
    vec3 surfaceNormal = waterNormal;
    if (isWater) {
        float speed = ftc * 0.025;
        vec2 wuv = worldposition.xz - worldposition.y * 0.2;
        vec2 wave1 = textureLod(uPackNoise, wuv * 0.05    + vec2(speed,  speed), 0.0).rg - 0.5;
        vec2 wave2 = textureLod(uPackNoise, wuv * 0.03125 - vec2(speed,  speed), 0.0).rg - 0.5;
        float w3Weight = 0.66 / (1.0 + dist3 * 0.02);
        vec2 wave3 = (textureLod(uPackNoise, wuv * 0.125  + vec2(speed, -speed), 0.0).rg - 0.5) * w3Weight;
        float turb = 0.9 - (rain * 0.54 * visibleSky);
        waterNormalBase = safeNorm(vec3(wave1 + wave2 + wave3, turb), vec3(0.0, 0.0, 1.0));

        float NdotE = abs(dot(waterNormal, normFrag));
        vec3 bump = vec3(waterNormalBase.xy * NdotE, waterNormalBase.z);
        surfaceNormal = safeNorm(bump.x * tangent + bump.y * binormal + bump.z * waterNormal, waterNormal);
    }

    float normalDotEye = dot(surfaceNormal, normFrag);
    float fresnelRaw = 1.0 + normalDotEye;
    float fresnel = fresnelRaw * fresnelRaw;

    vec4 blockColor;
    if (isWater || isGlass) {
        vec3 ssrDir = isGlass ? normalize(reflect(normFrag, waterNormal)) : normalize(reflect(normFrag, surfaceNormal));
        float infinite = 1.0;
        vec3 ssrPos = fastRaymarch(ssrDir, fragposition, infinite);

        // Compute border first so skyColorReflect + cloud lookup can be skipped when border == 1.0.
        float border;
        if (isWater) {
            // Smooth 4% edge fade on all four sides (uv < 0.04 or uv > 0.96) plus MakeUp's top
            // rolloff (py^10) so out-of-frustum / edge rays cleanly fall back to sky reflection.
            float bx = clamp(min(ssrPos.x, 1.0 - ssrPos.x) * 25.0, 0.0, 1.0);
            float by = clamp(min(ssrPos.y, 1.0 - ssrPos.y) * 25.0, 0.0, 1.0);
            float py = max(ssrPos.y, 0.0);
            float py2 = py * py;
            float py4 = py2 * py2;
            border = clamp(by - py4 * py4 * py2, 0.0, 1.0) * bx;
        } else {
            if (ssrPos.x > 99.0) ssrPos = cameraToScreen(fragposition + ssrDir * 76.0);
            float bx = max(1.0 - fourthPow(abs(2.0 * ssrPos.x - 1.0)), 0.0);
            float by = max(1.0 - fourthPow(abs(2.0 * ssrPos.y - 1.0)), 0.0);
            border = min(bx, by);
        }

        vec3 skyColorReflect = vec3(0.0);
        if (isGlass || border < 0.999) {
            if (overworld) {
                vec3 zenithLin = muSrgbToLin(zenithRgb);
                vec3 horizonLin = muSrgbToLin(evalHorizonRgb(mt, rain));
                if (eyeInWater == 0 || eyeInWater == 2) {
                    float r_u = clamp(dot(ssrDir, upVector), 0.0001, 1.0);
                    float rt = pow(r_u, 0.333);
                    skyColorReflect = mix(horizonLin, zenithLin, rt * rt * (3.0 - 2.0 * rt));
                } else {
                    float eyeSkyFactor = (extra[18].w * 0.8 + 48.0) * 0.004166666666666667;
                    skyColorReflect = zenithLin * (0.5 * eyeSkyFactor);
                }
                skyColorReflect = muLinToSrgb(skyColorReflect);

                // Reuse half-res uSkyClouds in 1 bilinear tap (matches MakeUp's exact clouds_natural_512
                // without running a 5-step raymarch per full-res water pixel).
                if (ssrDir.z < -0.05) {
                    vec3 rScr = cameraToScreen(ssrDir);
                    if (rScr.x >= 0.0 && rScr.x <= 1.0 && rScr.y >= 0.0 && rScr.y <= 1.0) {
                        vec4 cl = textureLod(uSkyClouds, rScr.xy, 0.0);
                        float clAlpha = 1.0 - sat(cl.a);
                        // Clamp away 13x sun silver-lining halo (MakeUp cloud reflection uses bright = 0.0).
                        vec3 clRgb = min(max(cl.rgb, vec3(0.0)), vec3(1.35 * clAlpha));
                        skyColorReflect = skyColorReflect * sat(cl.a) + clRgb;
                    }
                }
            } else {
                skyColorReflect = extra[19].rgb;
            }
        }

        // Exact MakeUp sun_reflection (switches on worldTime > 12900, stays on moon to 23999).
        vec3 sunAdd = vec3(0.0);
        if (overworld && infinite > 0.0) {
            vec3 astroDir = (mt.worldTime > 12900.0) ? -astroVector : astroVector;
            float astroAlign = dot(ssrDir, astroDir);
            if (astroAlign > 0.995) {
                float sunSpec = smoothstep(0.995, 1.0, astroAlign) * min(lmcoord.y, 1.0) * (1.0 - rain) * 3.0;
                sunAdd = directLightColor * (sunSpec * infinite * visibleSky);
            }
        }

        if (isWater) {
            vec3 realLight = omniLight
                           + directLightColor * (directLightStrength * visibleSky * (1.0 - rain * 0.75))
                           + candleColor;
            vec3 waterBase = realLight * WATER_COLOR;

            vec2 refUv = clamp(screenUv + waterNormalBase.xy * (0.075 / (1.0 + dist3 * 0.4)), vec2(0.0), vec2(1.0));
            float waterAbsorption = 0.0;
            if (eyeInWater == 0) {
                float nfSum = irisFar + irisNear;
                float nfDiff = irisFar - irisNear;
                float nf2 = 2.0 * irisNear * irisFar;
                float waterDist = nf2 / max(nfSum - (2.0 * gl_FragCoord.z - 1.0) * nfDiff, 1e-4);
                float dBg = textureLod(uOpaqueDepth, refUv, 0.0).r;
                float earthDist = nf2 / max(nfSum - (2.0 * dBg - 1.0) * nfDiff, 1e-4);
                float dz = earthDist - waterDist;
                waterAbsorption = clamp(1.0 - 1.0 / (dz * dz * 0.10 + 1.125), 0.0, 1.0);
            }
            vec3 bgCol = clamp(textureLod(uOpaqueHdr, refUv, 0.0).rgb, vec3(0.0), vec3(50.0));
            vec3 refracted = mix(bgCol, waterBase, waterAbsorption);

            vec3 reflectionRgb = skyColorReflect * visibleSky;
            if (border > 0.001) {
                vec2 reflUv = clamp(ssrPos.xy, vec2(0.0), vec2(1.0));
                vec3 reflSample = clamp(textureLod(uOpaqueHdr, reflUv, 0.0).rgb, vec3(0.0), vec3(50.0));
                reflectionRgb = mix(reflectionRgb, reflSample, border);
            }

            blockColor = vec4(mix(refracted, reflectionRgb, min(fresnel * 0.7, 1.0)) + sunAdd, 1.0);
        } else {
            blockColor = vec4(diff.rgb * v_Color.rgb, diff.a);
            float sv = 1.0;
            if (overworld && directLightStrength > 1e-4) {
                vec3 Lworld = safeNorm(mat3(gbufferModelViewInverse) * getShadowLightPosView(),
                                       safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45)));
                sv = sampleMakeUpShadow(v_ShadowClip, Nworld, Lworld, dist3, bayer2x2Idx(gl_FragCoord.xy));
            }
            vec3 realLight = omniLight
                           + directLightColor * (directLightStrength * sv * (1.0 - rain * 0.75))
                           + candleColor;
            blockColor.rgb *= mix(realLight, vec3(1.0), nightVision * 0.125);

            float fresnelG = min(fresnel * fresnel, 1.0);
            vec3 reflSample = clamp(textureLod(uOpaqueHdr, clamp(ssrPos.xy, vec2(0.0), vec2(1.0)), 0.0).rgb, vec3(0.0), vec3(50.0));
            vec3 skyRefl = mix(blockColor.rgb, skyColorReflect, visibleSky * visibleSky);
            vec3 reflectionRgb = mix(skyRefl, reflSample, border);
            blockColor.rgb = mix(blockColor.rgb, skyRefl, fresnelG);
            blockColor.rgb = mix(blockColor.rgb, reflectionRgb, fresnelG);
            blockColor.a = mix(blockColor.a, 1.0, fresnelG * 0.9);
            blockColor.rgb += mix(sunAdd, vec3(0.0), border);
        }
    } else {
        blockColor = vec4(diff.rgb * v_Color.rgb, diff.a);
        float sv = 1.0;
        if (overworld && directLightStrength > 1e-4) {
            vec3 Lworld = safeNorm(mat3(gbufferModelViewInverse) * getShadowLightPosView(),
                                   safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45)));
            sv = sampleMakeUpShadow(v_ShadowClip, Nworld, Lworld, dist3, bayer2x2Idx(gl_FragCoord.xy));
        }
        vec3 realLight = omniLight
                       + directLightColor * (directLightStrength * sv * (1.0 - rain * 0.75))
                       + candleColor;
        blockColor.rgb *= mix(realLight, vec3(1.0), nightVision * 0.125);
    }

    // Exact MakeUp distance fog (compute sRGB->lin endpoints only when frogAdjust > 1e-4).
    if (eyeInWater == 0) {
        float fogIntensity = max(extra[18].w * 0.004166666666666667, visibleSky);
        float frogArg = clamp(dist3 / irisFar, 0.0, 1.0) * fogIntensity;
        float frogAdjust = (rain < 1e-4) ? sixthPow(frogArg) : pow(max(frogArg, 0.0), mix(6.0, 1.0, rain));
        if (frogAdjust > 1e-4) {
            vec3 fogCol;
            if (overworld) {
                vec3 nfp = safeNorm(uvToViewDir(screenUv), normFrag);
                fogCol = evalPrepareSkyLin(nfp, upVector,
                                           muSrgbToLin(evalHorizonRgb(mt, rain)),
                                           muSrgbToLin(zenithRgb));
            } else {
                fogCol = extra[19].rgb;
            }
            blockColor.rgb = mix(blockColor.rgb, fogCol, min(frogAdjust, 1.0));
        }
    }

    fragColor = vec4(cleanHDR(blockColor.rgb), sat(blockColor.a));
}