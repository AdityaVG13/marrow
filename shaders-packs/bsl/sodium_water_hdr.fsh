#version 330 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 water/translucent Forward+ fragment shader.
// Clean-room implementation matching docs/specs/parity-bsl.md §8 (profile.HIGH defaults):
//   gbuffers_water.glsl + WATER_NORMALS=1 (Worley, uPackNoise.g) + WATER_PARALLAX (4 iters)
//   + fast diagonal SSR (16 steps + 4 refinements) + sky/cloud fallback + Decima GGX
//   + fog.glsl (FAR_VANILLA_FOG = 2: Nether/End only) + ALPHA_BLEND=0 sqrt-space composite over uOpaqueHdr
//   + hue-preserving HDR clamp at 25.45 so golden sunrise specular bloom stays warm in uBloom.

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView;          // offset 0   (64B)
    mat4 gbufferModelViewInverse;   // offset 64  (64B)
    mat4 gbufferProjection;         // offset 128 (64B)
    mat4 gbufferProjectionInverse;  // offset 192 (64B)
    mat4 shadowModelView;           // offset 256 (64B)
    mat4 shadowProjection;          // offset 320 (64B)
    mat4 shadowMatrix;              // offset 384 (64B)
    mat4 shadowMatrixInverse;       // offset 448 (64B)

    vec4 cameraPos;                 // offset 512 (16B)  (x, y, z, timeSeconds)
    vec4 prevCameraPos;             // offset 528 (16B)  (x, y, z, frameTimeSec)
    vec4 screenSize;                // offset 544 (16B)  (w, h, 1/w, 1/h)
    vec4 clipPlanes;                // offset 560 (16B)  (near, far, aspect, frameCounter)
    vec4 sunDirWorld;               // offset 576 (16B)  (dir.xyz, sunElevation)
    vec4 shadowLightDirWorld;       // offset 592 (16B)  (dir.xyz, isDay 0..1)
    vec4 sunScreen;                 // offset 608 (16B)  (u, v, vis 0..1, sunAngleRad)
    vec4 worldState;                // offset 624 (16B)  (worldTime01, rainStrength, wetness, dimension 0/-1/1)
    vec4 playerState;               // offset 640 (16B)  (eyeInWater, nightVision, thunder, heldLight 0..1)
    vec4 shadowParams;              // offset 656 (16B)  (res, dist, pcfTaps, enabled 0/1)
    vec4 shadowParams2;             // offset 672 (16B)  (distortion, normalBias, godraySteps, ssaoTaps)
    vec4 ctrl;                      // offset 688 (16B)  (packIdx, prevPackIdx, profile 0..4, bloodMode 0=off/1=on)
    vec4 split;                     // offset 704 (16B)  (splitX -1=off, splitPack, ssrSteps, wavingEnabled 0/1)
    vec4 trans;                     // offset 720 (16B)  (progress 0..1, mode 0..5, maxRadius, rimWidth)
    vec4 transRim;                  // offset 736 (16B)  (rimR, rimG, rimB, rimGlow)
    vec4 fx;                        // offset 752 (16B)  (chromaRipple, celOverride, tiltOverride, tonemapOverride)

    vec4 frame[16];                 // offset 768  (256B)
    vec4 prevFrame[16];             // offset 1024 (256B)
    vec4 style[4];                  // offset 1280 (64B)
    vec4 prevStyle[4];              // offset 1344 (64B)
    vec4 extra[24];                 // offset 1408 (384B)
};

// Fixed sampler units (bound by BloodChunkShaderInterface)
uniform sampler2D u_BlockTex;       // unit 0
uniform sampler2D u_LightTex;       // unit 1
uniform sampler2DShadow uShadowTex; // unit 6
uniform sampler2D uNoise;           // unit 7
uniform sampler2D uSkyClouds;       // unit 8
uniform sampler2D uOpaqueHdr;       // unit 9
uniform sampler2D uOpaqueDepth;     // unit 10
uniform sampler2D uPackNoise;       // unit 11

// Sodium 0.6.13 fog + interface uniforms
uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;

// Inputs from sodium_water_hdr.vsh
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
flat in vec4 v_EnvA;    // (lightCol.rgb, shadowFade)
flat in vec4 v_EnvB;    // (ambientCol.rgb, fogExposure)
flat in vec4 v_EnvC;    // (sunVec.xyz, sunVisibility)
flat in vec4 v_EnvD;    // (lightSunPow.rgb, sunSkyVisibility)
flat in vec4 v_EnvE;    // (sunMixTime, eBS, voidFade, lightSign * nightMult)
flat in vec3 v_EnvSpec; // GetSpecularColor base (before * skylight)

layout(location = 0) out vec4 fragColor;

const float FOG_DENSITY    = 1.0;
const float HDR_MAX        = 40.0;
// Match shaders-v3/bloom_down.fsh brightPass cap (24.0 + thr 1.45) via proportional clamp so
// golden sunrise water specular glints (1 : 0.61 : 0.34) keep their exact hue instead of clipping white.
const float WATER_HDR_CAP  = 25.45;
const float XZ_NORM_FACTOR = 10.0 / 73.0;

const vec3  MIN_LIGHT_SQRT  = vec3(128.0, 128.0, 128.0) * (0.50 / 255.0);
const vec3  MIN_LIGHT_COL   = MIN_LIGHT_SQRT * MIN_LIGHT_SQRT * 0.04;
const vec3  BLOCKLIGHT_SQRT = vec3(255.0, 212.0, 160.0) * (0.85 / 255.0);
const vec3  BLOCKLIGHT_COL  = BLOCKLIGHT_SQRT * BLOCKLIGHT_SQRT;
const vec3  SKY_COL_SQRT    = vec3( 96.0, 160.0, 255.0) * (1.00 / 255.0);
const vec3  SKY_COL         = SKY_COL_SQRT * SKY_COL_SQRT;
const vec4  WATER_COL_SQRT  = vec4(vec3(64.0, 160.0, 255.0) / 255.0, 1.0) * 0.35;
const vec4  WATER_COL       = WATER_COL_SQRT * WATER_COL_SQRT;
const float WATER_ALPHA     = 0.70;
const vec3  WEATHER_RAIN    = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);
const vec3  WEATHER_RAIN_SQ = WEATHER_RAIN * WEATHER_RAIN;

float safePow(float x, float y) {
    return x > 0.0 ? pow(x, y) : 0.0;
}

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

float bslLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

vec3 cleanHDRHue(vec3 c, float hi) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    c = max(c, vec3(0.0));
    float mx = max(c.r, max(c.g, c.b));
    if (mx > hi) c *= (hi / mx);
    return c;
}

// Exact BSL §8.2 GetWaterHeightMap (WATER_NORMALS = 1 Worley -> uPackNoise.g)
float getWaterHeightMap(vec2 wpXZ, float wpY, vec2 offset, vec2 wind) {
    vec2 p = wpXZ + wpY * 0.2;
    float noiseA = textureLod(uPackNoise, (p - wind) * (1.0 / 256.0) + offset, 0.0).g;
    float noiseB = textureLod(uPackNoise, (p + wind) * (1.0 /  48.0) + offset, 0.0).g;
    return mix(noiseA, noiseB, 0.25);
}

// Exact BSL §8.2 GetWaterNormal (4-iter WATER_PARALLAX, WATER_SHARPNESS = 0.2, WATER_BUMP = 1.0)
vec3 getWaterNormal(vec3 wRel, float dist, vec3 viewDir, vec3 Ngeom, vec3 T, vec3 B, float t) {
    float f1 = clamp(1.0 + dot(Ngeom, viewDir), 0.0, 1.0);
    float f2 = f1 * f1;
    float f4 = f2 * f2;
    float normalStrength = 0.35 * (1.0 - f4 * f4);
    if (normalStrength < 0.002) return Ngeom;

    vec3 waterPos = wRel + cameraPos.xyz;
    vec2 wind = vec2(t * 0.5);
    vec2 viewStep = vec2(dot(T, wRel), dot(B, wRel)) * (1.0 / max(dist, 0.001));
    for (int i = 0; i < 4; i++) {
        float h = -1.25 * getWaterHeightMap(waterPos.xz, waterPos.y, vec2(0.0), wind) + 0.25;
        waterPos.xz += h * viewStep;
    }
    const float o = 0.2;
    const float ou = 0.2 / 256.0;
    float h1 = getWaterHeightMap(waterPos.xz, waterPos.y, vec2( ou, 0.0), wind);
    float h2 = getWaterHeightMap(waterPos.xz, waterPos.y, vec2(-ou, 0.0), wind);
    float h3 = getWaterHeightMap(waterPos.xz, waterPos.y, vec2(0.0,  ou), wind);
    float h4 = getWaterHeightMap(waterPos.xz, waterPos.y, vec2(0.0, -ou), wind);

    // Exact BSL quirk §11.15: divided by o (not 2*o), z = 1 - (dx^2 + dy^2) (not sqrt)
    float dx = (h2 - h1) * (1.0 / o);
    float dy = (h4 - h3) * (1.0 / o);
    vec3 nm = vec3(dx, dy, 1.0 - (dx * dx + dy * dy));
    nm = nm * normalStrength + vec3(0.0, 0.0, 1.0 - normalStrength);
    return safeNorm(T * nm.x + B * nm.y + Ngeom * nm.z, Ngeom);
}

// BSL §6.3 9-tap shadow matched to sodium_shadow.vsh (shadowParams2.x & sc.z *= 0.25, exact Z bias scaling)
float sampleBslShadow(vec3 rawShadowPos, float dist, vec3 Ngeom, vec3 shadowL, float NoL, float subsurface, float skylight) {
    if (ctrl.z < 0.5 || shadowParams.w <= 0.5 || shadowParams.x <= 1.0) {
        return 1.0;
    }
    float localFade = clamp(100.0 - 100.0 * max(abs(rawShadowPos.x), abs(rawShadowPos.y)), 0.0, 1.0);
    localFade *= clamp(skylight * 1000.0 - 1.0, 0.0, 1.0);
    if (localFade < 0.00001) return 1.0;

    float sDist = max(shadowParams.y, 16.0);
    if (dist >= sDist) return 1.0;
    localFade *= 1.0 - smoothstep(sDist * 0.88, sDist, dist);

    float distBias = shadowParams2.x > 0.001 ? shadowParams2.x : 0.82;
    float distb = length(rawShadowPos.xy);
    float distortFactor = mix(1.0, distb, distBias);

    vec2 scXY = (rawShadowPos.xy / max(distortFactor, 1e-4)) * 0.5 + 0.5;
    float scZ = rawShadowPos.z * 0.125 + 0.5;
    if (scXY.x <= 0.001 || scXY.x >= 0.999 || scXY.y <= 0.001 || scXY.y >= 0.999 || scZ <= 0.0 || scZ >= 1.0) {
        return 1.0;
    }

    float invRes = 1.0 / max(shadowParams.x, 256.0);
    float zScale = 160.0 / sDist;

    if (subsurface <= 0.0) {
        float sNoL = max(dot(Ngeom, shadowL), 0.05);
        float biasFactor = min(sqrt(max(1.0 - sNoL * sNoL, 0.0)) / sNoL, 10.0);
        float distortBias = distortFactor * (sDist * (1.0 / 256.0));
        distortBias *= 8.0 * distortBias;
        float refZ = scZ - (((distortBias * biasFactor + dist * 0.005 + 0.05) * invRes) * zScale + 0.00002);

        float sCard = texture(uShadowTex, vec3(scXY + vec2( 0.0,    invRes), refZ))
                    + texture(uShadowTex, vec3(scXY + vec2( invRes, 0.0),    refZ))
                    + texture(uShadowTex, vec3(scXY + vec2( 0.0,   -invRes), refZ))
                    + texture(uShadowTex, vec3(scXY + vec2(-invRes, 0.0),    refZ));
        if (sCard >= 3.999) return 1.0;
        if (sCard <= 0.001) return 1.0 - localFade;

        float dOff = invRes * 0.7;
        float s0 = sCard
                 + texture(uShadowTex, vec3(scXY, refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( dOff,  dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( dOff, -dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2(-dOff, -dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2(-dOff,  dOff), refZ));
        s0 *= (1.0 / 9.0);
        s0 *= s0;
        return mix(1.0, clamp(s0, 0.0, 1.0), localFade);
    } else {
        float blurFadeIn  = clamp(distb * 20.0, 0.0, 1.0);
        float blurFadeOut = 1.0 - clamp(distb * 10.0 - 2.0, 0.0, 1.0);
        float blurMult    = blurFadeIn * blurFadeOut * (1.0 - NoL) * 1.5 + 1.0;
        float offset = (0.0007 * (2048.0 * invRes)) * blurMult;
        float refZ = scZ - (0.0002 * zScale);

        float dOff = offset * 0.7;
        float s5 = texture(uShadowTex, vec3(scXY, refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( dOff,  dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( dOff, -dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2(-dOff, -dOff), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2(-dOff,  dOff), refZ));
        if (s5 >= 4.999) return 1.0;
        if (s5 <= 0.001) return 1.0 - localFade;

        float s0 = s5
                 + texture(uShadowTex, vec3(scXY + vec2( 0.0,    offset), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( offset, 0.0),    refZ))
                 + texture(uShadowTex, vec3(scXY + vec2( 0.0,   -offset), refZ))
                 + texture(uShadowTex, vec3(scXY + vec2(-offset, 0.0),    refZ));
        s0 *= (1.0 / 9.0);
        s0 *= mix(s0, 1.0, subsurface);
        return mix(1.0, clamp(s0, 0.0, 1.0), localFade);
    }
}

// Exact BSL §3.1 GetSkyColor (SKY_GROUND = 2)
vec3 bslGetSkyColor(vec3 rd, float rain, vec3 ambientCol, vec3 lightNightSq) {
    float VoU = clamp(rd.y, -1.0, 1.0);
    float VoL = clamp(dot(rd, v_EnvC.rgb), -1.0, 1.0);
    float sunVis = v_EnvC.a;
    float sunSkyVis = v_EnvD.a;

    float gradientCurve = mix(1.50, 1.00, VoL);
    float baseGradient  = exp(-(1.0 - safePow(1.0 - max(VoU, 0.0), gradientCurve)) * (1.0 / 0.35));

    float ground = 1.0;
    float groundVoU = -VoU * 1.015 - 0.015;
    if (groundVoU > 1e-6) {
        float groundDensity = 0.1 * (4.0 - 3.0 * sunSkyVis) * (10.0 * rain * rain + 1.0);
        ground = 1.0 - exp(-groundDensity * max(FOG_DENSITY, 0.125) / min(groundVoU, 1.0));
    }

    vec3 sky = SKY_COL * baseGradient;
    sky = sky * inversesqrt(sky * sky + vec3(1.0)) * v_EnvB.a;

    float sunMix = safePow((VoL * 0.5 + 0.5) * clamp(1.0 - VoU, 0.0, 1.0), 2.0 - sunSkyVis) * v_EnvE.x;
    float omu = max(1.0 - abs(VoU), 0.0);
    float horizonMix = (omu * omu * sqrt(omu)) * 0.125;
    float lightMix = 1.0 - (1.0 - sunMix) * (1.0 - horizonMix);

    vec3 lightSky = v_EnvD.rgb * baseGradient;
    if (rain > 0.001) {
        lightSky /= (vec3(1.0) + lightSky * rain);
    }

    sky = mix(sqrt(max(sky * (1.0 - lightMix), vec3(0.0))), sqrt(max(lightSky, vec3(0.0))), lightMix);
    sky *= sky;

    float maxSunVis = max(sunVis, sunSkyVis);
    if (maxSunVis < 0.999) {
        float nightGradient = exp(-max(VoU, 0.0) * (1.0 / 0.65));
        sky = mix(lightNightSq * (nightGradient * exp2(-3.5)), sky, maxSunVis * maxSunVis);
    }

    if (rain > 0.001) {
        float rainGradient = exp(-max(VoU, 0.0) * (1.0 / 1.50));
        vec3 weatherSky = WEATHER_RAIN_SQ * (bslLuma(ambientCol / max(WEATHER_RAIN_SQ, vec3(1e-6))) * (0.2 * sunSkyVis + 0.2));
        sky = mix(sky, weatherSky * rainGradient, rain);
    }

    return sky * (ground * v_EnvE.z);
}

// Exact BSL §5.2-5.3 Fog (FAR_VANILLA_FOG = 2 disables FAR_VANILLA_FOG_OVERWORLD)
vec3 bslGetFogColor(float viewLength, vec3 nWorld, float rain, vec3 ambientCol, vec3 lightNightSq) {
    float lViewPos = viewLength * (1.0 / 64.0);
    lViewPos = 1.0 - exp(-lViewPos * lViewPos);

    float VoU = clamp(nWorld.y, -1.0, 1.0);
    float VoL = clamp(dot(nWorld, v_EnvC.rgb), -1.0, 1.0);
    float sunSkyVis = v_EnvD.a;
    float eBS = v_EnvE.y;

    float baseGradient = exp(-(VoU * 0.5 + 0.5) * 1.25);
    vec3 fog = SKY_COL * baseGradient;
    fog = fog * inversesqrt(fog * fog + vec3(1.0)) * v_EnvB.a;

    float sunMix = safePow((VoL * 0.5 + 0.5) * clamp(1.0 - VoU, 0.0, 1.0), 2.0 - sunSkyVis) * v_EnvE.x;
    float omu = max(1.0 - abs(VoU), 0.0);
    float horizonMix = (omu * omu * sqrt(omu)) * 0.125;
    float lightMix = (1.0 - (1.0 - sunMix) * (1.0 - horizonMix)) * lViewPos;

    vec3 lightFog = v_EnvD.rgb * baseGradient;
    if (rain > 0.001) {
        lightFog /= (vec3(1.0) + lightFog * rain);
    }

    fog = mix(sqrt(max(fog * (1.0 - lightMix), vec3(0.0))), sqrt(max(lightFog, vec3(0.0))), lightMix);
    fog *= fog;

    if (sunSkyVis < 0.999) {
        float nightGradient = exp(-(VoU * 0.5 + 0.5) * 0.35);
        fog = mix(lightNightSq * (nightGradient * exp2(-3.5)), fog, sunSkyVis * sunSkyVis);
    }

    if (rain > 0.001) {
        float rainGradient = exp(-(VoU * 0.5 + 0.5) * (0.125 / 1.5));
        vec3 weatherFog = WEATHER_RAIN_SQ * (bslLuma(ambientCol / max(WEATHER_RAIN_SQ, vec3(1e-6))) * (0.2 * sunSkyVis + 0.2));
        fog = mix(fog, weatherFog * rainGradient, rain);
    }

    if (eBS < 0.999) {
        fog = mix(MIN_LIGHT_COL * 0.5, fog * eBS, eBS);
    }
    return fog * v_EnvE.z;
}

void bslApplyFog(inout vec3 color, vec3 wRel, float viewLength, vec3 nWorld, float rain, vec3 ambientCol, vec3 lightNightSq) {
    if (viewLength > 0.25) {
        float sunSkyVis = v_EnvD.a;
        float exteriorFactor = v_EnvE.y;
        float fog = viewLength * (FOG_DENSITY / 1024.0);
        float clearDay = sunSkyVis * (1.0 - rain);

        float fogDensityMult = mix(1.0, 1.50, rain) / mix(0.25, 1.0, clearDay);
        fogDensityMult = mix(1.00, fogDensityMult * exteriorFactor, exteriorFactor);
        fog *= fogDensityMult;

        float fogDampen = 0.3 * rain + 0.5;
        fog = min(fog, (fog - fogDampen) * 0.25 + fogDampen);

        fog *= exp2(-max(wRel.y + cameraPos.y - 62.0, 0.0) * (1.0 / 128.0));
        fog = 1.0 - exp(-2.0 * safePow(fog, 0.35 * clearDay * exteriorFactor + 1.25));

        if (fog > 0.0001) {
            color = mix(color, bslGetFogColor(viewLength, nWorld, rain, ambientCol, lightNightSq), fog);
        }
    }

    if (playerState.x > 1.5) {
        vec3 denseCol = (playerState.x > 2.5) ? vec3(0.1, 0.16, 0.2) : vec3(1.0, 0.3, 0.01);
        float df = viewLength * 0.5;
        df = 1.0 - exp(-4.0 * df * df * df);
        color = mix(color, denseCol, df);
    }
}

// Exact BSL §8.6 Decima Engine sphere area-light GetNoHSquared
float getNoHSquared(float radiusTan, float NoL, float NoV, float VoL) {
    float radiusCos = inversesqrt(1.0 + radiusTan * radiusTan);
    float RoL = 2.0 * NoL * NoV - VoL;
    if (RoL >= radiusCos) return 1.0;
    float rOverLengthT = radiusCos * radiusTan * inversesqrt(max(1.0 - RoL * RoL, 1e-8));
    float NoTr = rOverLengthT * (NoV - RoL * NoL);
    float VoTr = rOverLengthT * (2.0 * NoV * NoV - 1.0 - RoL * VoL);
    float triple = sqrt(clamp(1.0 - NoL * NoL - NoV * NoV - VoL * VoL + 2.0 * NoL * NoV * VoL, 0.0, 1.0));
    float NoBr = rOverLengthT * triple;
    float VoBr = rOverLengthT * (2.0 * triple * NoV);
    float NoLVTr = NoL * radiusCos + NoV + NoTr;
    float VoLVTr = VoL * radiusCos + 1.0 + VoTr;
    float p = NoBr * VoLVTr;
    float q = NoLVTr * VoLVTr;
    float s = VoBr * NoLVTr;
    float xNum = q * (-0.5 * p + 0.25 * VoBr * NoLVTr);
    float xDenom = p * p + s * (s - 2.0 * p) + NoLVTr * ((NoL * radiusCos + NoV) * VoLVTr * VoLVTr
                 + q * (-0.5 * (VoLVTr + VoL * radiusCos) - 0.5));
    float twoX1 = 2.0 * xNum / max(xDenom * xDenom + xNum * xNum, 1e-12);
    float sinTheta = twoX1 * xDenom;
    float cosTheta = 1.0 - twoX1 * xNum;
    NoTr = cosTheta * NoTr + sinTheta * NoBr;
    VoTr = cosTheta * VoTr + sinTheta * VoBr;
    float NoH = NoV + (NoL * radiusCos + NoTr);
    float HoH = max(2.0 * (VoL * radiusCos + VoTr) + 2.0, 1e-6);
    return clamp(NoH * NoH / HoH, 0.0, 1.0);
}

// Fast exact BSL §8.4 Raytrace SSR (16 steps + 4 refinements, inc = 2.0, errMult = 1.3).
// Replaces per-step mat4*vec4 proj & invProj with diagonal perspective math and scalar tracked lengths.
vec4 bslRaytrace(vec3 viewPos, vec3 nViewPos, vec3 viewN, float maxRayDist) {
    float p00 = gbufferProjection[0][0];
    float p11 = gbufferProjection[1][1];
    float p22 = gbufferProjection[2][2];
    float p32 = gbufferProjection[3][2];
    vec2 invPz = vec2(gbufferProjectionInverse[2].z, gbufferProjectionInverse[3].z);
    vec2 invPw = vec2(gbufferProjectionInverse[2].w, gbufferProjectionInverse[3].w);

    vec3 start = viewPos + viewN * 0.075;
    vec3 vector = reflect(nViewPos, viewN);
    vec3 vp = viewPos + vector; // Exact BSL quirk §11.16: step 0 uses un-offset viewPos
    vec3 tvector = vector;
    float vecLen = 1.0;
    float tvecLen = 1.0;
    vec2 posXY = vec2(0.0);
    vec2 hitPosXY = vec2(0.0);
    float hitVpZ = -1.0;
    int sr = 0;
    bool hit = false;

    for (int i = 0; i < 16; i++) {
        if (vp.z >= -0.05 || (sr == 0 && -vp.z > maxRayDist)) break;
        float invNegZ = 1.0 / (-vp.z);
        posXY = vec2(vp.x * p00, vp.y * p11) * (0.5 * invNegZ) + 0.5;
        if (posXY.x < -0.05 || posXY.x > 1.05 || posXY.y < -0.05 || posXY.y > 1.05) break;

        vec2 suv = clamp(posXY, vec2(0.0), vec2(1.0));
        float sd = textureLod(uOpaqueDepth, suv, 0.0).r;
        float sdNdc = sd * 2.0 - 1.0;
        float rDen = sdNdc * invPw.x + invPw.y;
        float rZ = (sdNdc * invPz.x + invPz.y) / (abs(rDen) > 1e-6 ? rDen : 1.0);

        // rfragpos = vp * (rZ / vp.z) -> |vp - rfragpos|^2 = |vp|^2 * (1 - rZ / vp.z)^2
        float relZ = 1.0 + rZ * invNegZ;
        float dist2 = dot(vp, vp) * (relZ * relZ);
        float err = vecLen * pow(max(tvecLen, 1e-4), 0.1) * 1.3;
        if (dist2 < err * err) {
            sr++;
            hit = true;
            hitPosXY = posXY;
            hitVpZ = vp.z;
            if (sr >= 4) break;
            tvector -= vector;
            tvecLen -= vecLen;
            vector *= 0.1;
            vecLen *= 0.1;
        }
        vector *= 2.0;
        vecLen *= 2.0;
        tvector += vector;
        tvecLen += vecLen;
        vp = start + tvector;
    }

    if (!hit) return vec4(0.0);
    float border = clamp(13.333 * (1.0 - max(abs(hitPosXY.x - 0.5), abs(hitPosXY.y - 0.5)) * 1.85), 0.0, 1.0);
    float posZ = ((hitVpZ * p22 + p32) / (-hitVpZ)) * 0.5 + 0.5;
    if (posZ < 1.0 && border > 0.001 && hitPosXY.x >= 0.0 && hitPosXY.x <= 1.0 && hitPosXY.y >= 0.0 && hitPosXY.y <= 1.0) {
        float sdEnd = textureLod(uOpaqueDepth, hitPosXY, 0.0).r;
        if (sdEnd < 0.9999) {
            vec3 col = max(textureLod(uOpaqueHdr, hitPosXY, 0.0).rgb, vec3(0.0));
            return vec4(col, border);
        }
    }
    return vec4(0.0);
}

void main() {
    vec3 wRel = v_WorldRel;
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));

    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    float cutoff = max(v_AlphaCutoff, 0.001);
    if (diff.a <= cutoff) {
        discard;
    }

    // Vanilla passthrough (separateAo contract)
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = diff.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        vec3 outSrgb = mix(base, u_FogColor.rgb, clamp(fogF, 0.0, 1.0) * u_FogColor.a);
        fragColor = vec4(extra[16].y > 0.5 ? pow(max(outSrgb, vec3(1e-7)), vec3(2.2)) : outSrgb, clamp(diff.a, 0.0, 1.0));
        return;
    }

    float dist2 = dot(wRel, wRel);
    float invDist = dist2 > 1e-8 ? inversesqrt(dist2) : 0.0;
    float dist3 = dist2 * invDist;
    vec3 viewDir = dist2 > 1e-8 ? (wRel * invDist) : vec3(0.0, 0.0, -1.0);
    vec3 Ngeom = safeNorm(nc, vec3(0.0, 1.0, 0.0));
    if (dot(Ngeom, -viewDir) < 0.0) Ngeom = -Ngeom;

    uint matId = v_MatId;
    bool isWater       = (matId == 1u);
    bool isIce         = (matId == 12u);
    bool isGlass       = (matId == 13u);
    bool isPortal      = (matId == 14u);
    bool isSlimeHoney  = (matId == 25u);
    bool isTranslucent = (isIce || isSlimeHoney);

    // Separate vanilla AO (used for GGX specular; GetLighting uses smoothLighting = 1.0 per §8.3)
    float maxAbsN = max(abs(Ngeom.x), max(abs(Ngeom.y), abs(Ngeom.z)));
    float faceShade = 1.0;
    if (maxAbsN > 0.9 && !isPortal) {
        if (Ngeom.y > 0.5) faceShade = 1.0;
        else if (Ngeom.y < -0.5) faceShade = 0.5;
        else if (abs(Ngeom.x) > 0.5) faceShade = 0.6;
        else faceShade = 0.8;
    }
    float vanillaAo = (v_Color.a < 0.1) ? 1.0 : clamp(v_Color.a / faceShade, 0.0, 1.0);

    vec3 newNormal = Ngeom;
    if (isWater) {
        vec3 T, B;
        if (abs(Ngeom.y) > 0.5) {
            T = safeNorm(vec3(1.0, 0.0, 0.0) - Ngeom * Ngeom.x, vec3(1.0, 0.0, 0.0));
            B = cross(T, Ngeom);
        } else {
            T = safeNorm(cross(vec3(0.0, 1.0, 0.0), Ngeom), vec3(1.0, 0.0, 0.0));
            B = cross(Ngeom, T);
        }
        newNormal = getWaterNormal(wRel, dist3, viewDir, Ngeom, T, B, extra[21].w);
    }

    // Base albedo & alpha (§8.3)
    vec3 albedo;
    float alpha;
    float emission = 0.0;
    if (isWater) {
        albedo = WATER_COL.rgb * WATER_COL.a;
        alpha = WATER_ALPHA;
    } else if (isPortal) {
        vec3 srgb = diff.rgb * v_Color.rgb;
        albedo = pow(max(srgb, vec3(1e-7)), vec3(2.2));
        alpha = diff.a;
        emission = 0.75 * max(max(srgb.r, srgb.g), srgb.b);
    } else {
        albedo = pow(max(diff.rgb * v_Color.rgb, vec3(1e-7)), vec3(2.2));
        alpha = diff.a;
    }

    // Lightmap remap + dynamic handlight
    vec2 lightmap = clamp(v_LightCoord, vec2(0.0), vec2(0.9333, 1.0));
    if (playerState.w > 0.001) {
        float held = clamp(playerState.w, 0.0, 1.0) * 15.0;
        float hl = min((held - 2.0 * length(wRel + vec3(0.0, 0.5, 0.0))) * (1.0 / 15.0), 0.9333);
        lightmap.x = log2(exp2(lightmap.x * 32.0) + exp2(max(hl, -4.0) * 32.0)) * (1.0 / 32.0);
    }

    // Non-overworld clean fallback
    if (abs(worldState.w) >= 0.5) {
        vec3 blockLighting = vec3(0.0);
        if (lightmap.x > 0.001) {
            float lx2 = lightmap.x * lightmap.x;
            float lx4 = lx2 * lx2;
            float newLm = (lx4 * lx4 * lx2) * 1.6 + lightmap.x * 0.6;
            blockLighting = BLOCKLIGHT_COL * (newLm * newLm);
        }
        vec3 amb = (worldState.w < -0.5) ? vec3(0.32, 0.14, 0.08) : vec3(0.16, 0.12, 0.24);
        vec3 emL = emission > 0.0 ? (mix(normalize(albedo + vec3(1e-5)), vec3(1.0), emission * 0.5) * (emission * 4.0)) : vec3(0.0);
        albedo *= (amb + blockLighting + emL);
        fragColor = vec4(cleanHDR(albedo), clamp(alpha, 0.0, 1.0));
        return;
    }

    vec3 lightCol = v_EnvA.rgb;
    float shadowFade = v_EnvA.a;
    vec3 ambientCol = v_EnvB.rgb;
    vec3 sunVec = v_EnvC.rgb;
    float sunVisibility = v_EnvC.a;
    float lightSign = (v_EnvE.w >= 0.0) ? 1.0 : -1.0;
    float nightMult = abs(v_EnvE.w);
    vec3 lightVec = sunVec * lightSign;
    float rain = clamp(worldState.y, 0.0, 1.0);

    vec3 lightNightSq = vec3(0.0);
    if (lightmap.y < 0.999 || sunVisibility < 0.999 || v_EnvD.a < 0.999) {
        vec3 ln = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);
        lightNightSq = ln * ln;
    }

    float basicSubsurface = isWater ? 1.0 : 0.0;
    float NoL = clamp(dot(newNormal, lightVec), 0.0, 1.0);
    float NoU = clamp(newNormal.y, -1.0, 1.0);
    float NoE = clamp(newNormal.x, -1.0, 1.0);
    float vanillaDiffuse = (0.25 * NoU + 0.75) + (0.667 - abs(NoE)) * (1.0 - abs(NoU)) * 0.15;
    vanillaDiffuse *= vanillaDiffuse;
    float skylightSqr = lightmap.y * lightmap.y;

    float shadowVal = 0.0;
    if (NoL > 0.0 || basicSubsurface > 0.0) {
        vec3 shadowL = safeNorm(shadowLightDirWorld.xyz, lightVec);
        shadowVal = sampleBslShadow(v_ShadowClip, dist3, Ngeom, shadowL, NoL, basicSubsurface, lightmap.y);
    }
    float NoLlit = clamp(NoL * 1.01 - 0.01, 0.0, 1.0);

    float scattering = 0.0;
    if (basicSubsurface > 0.0) {
        float VoL = clamp(dot(viewDir, lightVec) * 0.5 + 0.5, 0.0, 1.0);
        float v2 = VoL * VoL;
        v2 *= v2;
        v2 *= v2;
        scattering = (v2 * v2) * (1.0 - rain) * shadowFade;
        NoLlit = mix(NoLlit, 1.0, 0.7);
        NoLlit = mix(NoLlit, 1.0, scattering);
    }
    float fullShadow = max(shadowVal * NoLlit, 0.0);

    float shadowMult = (1.0 - 0.95 * rain) * shadowFade;
    vec3 totalLight = mix(ambientCol * lightmap.y, lightCol, fullShadow * shadowMult);
    totalLight *= skylightSqr * (1.0 + scattering * shadowVal);

    if (lightmap.x > 0.001) {
        float lx2 = lightmap.x * lightmap.x;
        float lx4 = lx2 * lx2;
        float newLightmap = (lx4 * lx4 * lx2) * 1.6 + lightmap.x * 0.6;
        totalLight += BLOCKLIGHT_COL * (newLightmap * newLightmap);
    }
    if (lightmap.y < 0.999) {
        totalLight += MIN_LIGHT_COL * (1.0 - skylightSqr);
    }
    if (playerState.y > 0.001) {
        totalLight += vec3(clamp(playerState.y, 0.0, 1.0) * 0.25);
    }

    float lightFlatten = 0.0;
    if (emission > 0.0) {
        vec3 albedoNormalized = normalize(albedo + vec3(0.00001));
        totalLight += mix(albedoNormalized, vec3(1.0), emission * 0.5) * (emission * 4.0);
        lightFlatten = clamp(1.0 - safePow(1.0 - emission, 128.0), 0.0, 1.0);
        vanillaDiffuse = mix(vanillaDiffuse, 1.0, lightFlatten);
    }

    float albedoBrightness = max(max(albedo.r, albedo.g), albedo.b);
    albedo *= 1.0 / (1.0 + albedoBrightness * 0.25 * (1.0 - lightFlatten));
    // §8.3: smoothLighting = 1.0 in GetLighting for water/translucent
    albedo *= max(totalLight, vec3(0.0));
    albedo *= vanillaDiffuse;

    // DESATURATION ON (exact §7.3 parity at night/rain/indoors; skipped in open clear daylight)
    if (lightmap.y < 0.999 || sunVisibility < 0.999 || rain > 0.001) {
        float fsTerm = sqrt(fullShadow * 0.57735027) * lightmap.y;
        float desatAmount = 1.0 - sqrt(max(fsTerm, lightmap.y)) * sunVisibility * (1.0 - rain * 0.7);
        float omLx = 1.0 - lightmap.x;
        desatAmount *= smoothstep(0.25, 1.0, omLx * omLx) * (1.0 - lightFlatten);
        desatAmount = 1.0 - desatAmount;
        if (desatAmount < 0.999) {
            vec3 desatNight   = normalize(lightNightSq + vec3(0.000001));
            vec3 desatWeather = normalize(WEATHER_RAIN_SQ + vec3(0.000001));
            vec3 desatColor   = mix(desatWeather, desatNight, (1.0 - sunVisibility) * (1.0 - rain));
            desatColor        = mix(vec3(0.4), desatColor, sqrt(lightmap.y)) * 1.7;
            albedo = mix(mix(albedo, bslLuma(albedo) * desatColor, 0.4), albedo, desatAmount);
        }
    }

    // Reflections & GGX specular (§8.4-8.6)
    bool reflective = isWater || ((isTranslucent || isGlass) && alpha > 0.01 && alpha < 0.95);
    if (reflective) {
        float eyeInWater = (abs(playerState.x - 1.0) < 0.5) ? 1.0 : 0.0;
        float f1 = clamp(1.0 + dot(newNormal, viewDir), 0.0, 1.0);
        float f2 = f1 * f1;
        float fresnel = (f2 * f2 * f1) * 0.98 + 0.02;
        fresnel *= max(1.0 - eyeInWater * 0.5 * (isWater ? 1.0 : 0.0), 0.5);

        vec3 reflection = vec3(0.0);
        float reflAlpha = 0.0;
        float reflMask = 0.0;

        vec3 viewPos = mat3(gbufferModelView) * wRel;
        vec3 nViewPos = safeNorm(viewPos, vec3(0.0, 0.0, -1.0));
        vec3 viewN = safeNorm(mat3(gbufferModelView) * newNormal, vec3(0.0, 1.0, 0.0));
        if (ctrl.z >= 0.5) {
            float maxRayDist = max(extra[16].x, 96.0) + 32.0;
            vec4 ssr = bslRaytrace(viewPos, nViewPos, viewN, maxRayDist);
            reflection = ssr.rgb;
            reflAlpha = ssr.a;
            reflMask = ssr.a;
        }

        // Sky & cloud reflection fallback (§8.5)
        if (reflAlpha < 0.999) {
            vec3 skyRefWorld = reflect(viewDir, newNormal);
            vec3 skyRef = bslGetSkyColor(skyRefWorld, rain, ambientCol, lightNightSq);

            // Fast screen-projected uSkyClouds sample with exact BSL fadeFaster (fadeEnd = 80 vs 240)
            if (skyRefWorld.y > 0.005 || cameraPos.y + wRel.y > 180.0) {
                vec3 skyRefView = reflect(nViewPos, viewN);
                if (skyRefView.z < -0.0005) {
                    vec2 rUv = vec2(skyRefView.x * gbufferProjection[0][0],
                                    skyRefView.y * gbufferProjection[1][1]) * (0.5 / (-skyRefView.z)) + 0.5;
                    if (rUv.x > 0.0 && rUv.x < 1.0 && rUv.y > 0.0 && rUv.y < 1.0) {
                        vec2 edgeD = min(rUv, vec2(1.0) - rUv);
                        float edgeF = smoothstep(0.0, 0.06, min(edgeD.x, edgeD.y));
                        vec4 cl = textureLod(uSkyClouds, rUv, 0.0);
                        float dy = max(abs(skyRefWorld.y), 0.002);
                        float hitH = abs(192.0 - (cameraPos.y + wRel.y)) / dy;
                        float xzNorm = hitH * length(skyRefWorld.xz) * XZ_NORM_FACTOR;
                        float fastFade = clamp((80.0 - xzNorm) * (1.0 / 48.0), 0.0, 1.0);
                        float origFade = max(clamp((240.0 - xzNorm) * (1.0 / 208.0), 0.0, 1.0), 0.01);
                        float ratio = fastFade / origFade;
                        float scale = clamp(edgeF * ratio * ratio, 0.0, 1.0);
                        float cA = clamp((1.0 - cl.a) * scale, 0.0, 1.0);
                        skyRef = skyRef * (1.0 - cA) + cleanHDR(cl.rgb) * scale;
                    }
                }
            }

            skyRef *= skylightSqr * mix(1.0, 0.36, eyeInWater);
            reflection = max(mix(skyRef, reflection, reflAlpha), vec3(0.0));
        }

        // Exact BSL §8.6 Decima GGX sun/moon specular (smoothness = 0.9, F0 = 0.02)
        if (shadowVal > 0.0018 && reflMask < 0.999) {
            const float roughnessSqr = 0.0001;
            const float k = 0.005;
            const vec3 F0 = vec3(0.02);

            float sunSize = 0.025 * sunVisibility + 0.05;
            vec3 V = -viewDir;
            vec3 H = safeNorm(lightVec + V, newNormal);
            float HoL = clamp(dot(H, lightVec), 0.0, 1.0);
            float sNoL = clamp(dot(newNormal, lightVec), 0.0, 1.0);
            float sNoVraw = clamp(dot(newNormal, V), -1.0, 1.0);
            float sVoL = dot(lightVec, V);
            float NoH = dot(newNormal, H);
            float NoHsqr = (sNoVraw < 0.0) ? (NoH * NoH) : getNoHSquared(sunSize, sNoL, sNoVraw, sVoL);
            float sNoV = max(sNoVraw, 0.0);

            float distr = NoHsqr * (roughnessSqr - 1.0) + 1.0;
            float D = roughnessSqr / max(3.14159 * distr * distr, 1e-8);
            vec3 F = exp2(((-5.55473 * HoL) - 6.98316) * HoL) * (vec3(1.0) - F0) + F0;
            float G = 0.25 / max((sNoL * (1.0 - k) + k) * (sNoV * (1.0 - k) + k), 1e-6);
            float Fl = max(length(F), 0.001);
            vec3 Fn = F / Fl;
            float spec = D * Fl * G;
            vec3 spec3 = (spec / (1.0 + 0.0078125 * spec)) * Fn * (sNoL * (1.0 - roughnessSqr));
            float rainAtten = (1.0 - rain) * (1.0 - rain);
            vec3 specular = spec3 * (shadowVal * shadowFade * vanillaAo * vanillaAo * rainAtten * lightmap.y) * v_EnvSpec;

            float specularAlpha = pow(max(mix(alpha, 1.0, fresnel), 1e-5), 2.2) * fresnel;
            reflection += specular * (1.0 - reflMask) / max(specularAlpha, 1e-5);
        }

        albedo = mix(albedo, reflection, fresnel);
        alpha = mix(alpha, 1.0, fresnel);
    }

    // Exact BSL §5.3 Fog (WATER_FOG = 0: underwater-only; FAR_VANILLA_FOG_OVERWORLD is off at default = 2)
    bslApplyFog(albedo, wRel, dist3, viewDir, rain, ambientCol, lightNightSq);
    albedo = cleanHDRHue(albedo, WATER_HDR_CAP);
    alpha = clamp(alpha, 0.0, 1.0);

    // Exact BSL ALPHA_BLEND = 0 gamma-2.0 (sqrt-space) blend for water against uOpaqueHdr
    if (isWater && ctrl.z >= 0.5) {
        vec2 screenUv = clamp(gl_FragCoord.xy * screenSize.zw, vec2(0.0), vec2(1.0));
        vec3 bg = cleanHDR(textureLod(uOpaqueHdr, screenUv, 0.0).rgb);
        vec3 blendedSqrt = mix(sqrt(bg), sqrt(albedo), alpha);
        fragColor = vec4(cleanHDRHue(blendedSqrt * blendedSqrt, WATER_HDR_CAP), 1.0);
        return;
    }

    fragColor = vec4(albedo, alpha);
}