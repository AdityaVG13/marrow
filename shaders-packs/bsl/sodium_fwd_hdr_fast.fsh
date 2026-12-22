#version 330 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 opaque/cutout Forward+ fragment shader.
// Clean-room implementation matching docs/specs/parity-bsl.md (profile.HIGH defaults):
//   gbuffers_terrain.glsl + forwardLighting.glsl + shadows.glsl + fog.glsl (FAR_VANILLA_FOG = 2: Nether/End only).
// Outputs linear HDR into R11F_G11F_B10F (single call site for AppleMetalGLRenderer safety).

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

// Inputs from sodium_fwd_hdr.vsh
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
flat in vec4 v_EnvA; // (lightCol.rgb, shadowFade)
flat in vec4 v_EnvB; // (ambientCol.rgb, fogExposure)
flat in vec4 v_EnvC; // (sunVec.xyz, sunVisibility)
flat in vec4 v_EnvD; // (lightSunPow.rgb, sunSkyVisibility)
flat in vec4 v_EnvE; // (sunMixTime, eBS, voidFade, lightSign * nightMult)

layout(location = 0) out vec4 fragColor;

const float FOG_DENSITY    = 1.0;
const float HDR_MAX        = 32.0;
const vec3 MIN_LIGHT_SQRT  = vec3(128.0, 128.0, 128.0) * (0.50 / 255.0);
const vec3 MIN_LIGHT_COL   = MIN_LIGHT_SQRT * MIN_LIGHT_SQRT * 0.04;
const vec3 BLOCKLIGHT_SQRT = vec3(255.0, 212.0, 160.0) * (0.85 / 255.0);
const vec3 BLOCKLIGHT_COL  = BLOCKLIGHT_SQRT * BLOCKLIGHT_SQRT;
const vec3 SKY_COL_SQRT    = vec3( 96.0, 160.0, 255.0) * (1.00 / 255.0);
const vec3 SKY_COL         = SKY_COL_SQRT * SKY_COL_SQRT;
const vec3 WEATHER_RAIN    = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);
const vec3 WEATHER_RAIN_SQ = WEATHER_RAIN * WEATHER_RAIN;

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

vec3 rgb2hsv(vec3 c) {
    vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
    vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
    vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
    float d = q.x - min(q.w, q.y);
    float e = 1.0e-10;
    return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}

// BSL §6.3 9-tap PCF ring matched to shaders-v2/sodium_shadow.vsh (shadowParams2.x & sc.z *= 0.25).
// SHADOW_BIAS == 0 (no normal offset); depth bias scaled from Iris Z span (1280 blk/unit after z*=0.2)
// to Bloodstream's m4_ortho(-sDist, sDist) + z*=0.25 span (8*sDist blk/unit -> 160/sDist = 0.625 at 256).
// Uses lossless 4-tap cardinal (opaque) / 5-tap center+diag (subsurface) early-out before full 9-tap ring.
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
    float scZ = rawShadowPos.z * 0.125 + 0.5; // (z * 0.25) * 0.5 + 0.5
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
        // +0.00002 (~0.04 blk at 256) covers GL_BACK vs Iris GL_FRONT depth ties without peter-panning
        float bias = ((distortBias * biasFactor + dist * 0.005 + 0.05) * invRes) * zScale + 0.00002;
        float refZ = scZ - bias;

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
        s0 *= s0; // Exact BSL §6.3 contrast curve for opaque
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
        s0 *= mix(s0, 1.0, subsurface); // s0 for leaves (1.0), s0*(0.5*s0+0.5) for foliage (0.5)
        return mix(1.0, clamp(s0, 0.0, 1.0), localFade);
    }
}

// Exact BSL §5.2 GetFogColor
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

// Exact BSL §5.3 NormalFog + DenseFog (FAR_VANILLA_FOG = 2 disables FAR_VANILLA_FOG_OVERWORLD)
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

void main() {
    // Compute geometric derivatives strictly in uniform control flow
    vec3 wRel = v_WorldRel;
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));

    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) {
        discard;
    }

    // Vanilla passthrough (separateAo contract: multiply v_Color.rgb * v_Color.a)
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = diff.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        vec3 outSrgb = mix(base, u_FogColor.rgb, clamp(fogF, 0.0, 1.0) * u_FogColor.a);
        fragColor = vec4(extra[16].y > 0.5 ? pow(max(outSrgb, vec3(1e-7)), vec3(2.2)) : outSrgb, diff.a);
        return;
    }

    float viewLen2 = dot(wRel, wRel);
    float invViewLen = viewLen2 > 1e-8 ? inversesqrt(viewLen2) : 0.0;
    float viewLength = viewLen2 * invViewLen;
    vec3 nWorld = viewLen2 > 1e-8 ? (wRel * invViewLen) : vec3(0.0, 0.0, -1.0);
    vec3 Ngeom = safeNorm(nc, vec3(0.0, 1.0, 0.0));
    if (dot(Ngeom, -nWorld) < 0.0) Ngeom = -Ngeom;

    uint matId = v_MatId;
    bool isLeaves   = (matId == 2u || matId == 6u);
    bool isFoliage  = (matId == 3u || matId == 4u || matId == 5u || matId == 21u);
    bool isLava     = (matId == 7u);
    bool isEmissive = (matId == 8u || matId == 9u || matId == 10u || matId == 26u || matId == 28u);

    // oldLighting = false & separateAo = true: strip vanilla directional faceShade from v_Color.a
    float maxAbsN = max(abs(Ngeom.x), max(abs(Ngeom.y), abs(Ngeom.z)));
    bool hasShade = (maxAbsN > 0.9) && !isFoliage && (matId != 6u) && !isLava && (matId != 8u);
    float faceShade = 1.0;
    if (hasShade) {
        if (Ngeom.y > 0.5) faceShade = 1.0;
        else if (Ngeom.y < -0.5) faceShade = 0.5;
        else if (abs(Ngeom.x) > 0.5) faceShade = 0.6;
        else faceShade = 0.8;
    }
    float smoothLighting = (v_Color.a < 0.1) ? 1.0 : clamp(v_Color.a / faceShade, 0.0, 1.0);

    // Pre-gamma albedo & HSV hardcoded emission (§7.2, leaves/vines 1.225x pre-gamma)
    vec3 tint = isLeaves ? (v_Color.rgb * 1.225) : v_Color.rgb;
    vec3 albedoSrgb = diff.rgb * tint;
    vec3 albedo = pow(max(albedoSrgb, vec3(1e-7)), vec3(2.2));

    float emission = 0.0;
    if (isEmissive || isLava) {
        vec3 hsv = rgb2hsv(clamp(albedoSrgb, vec3(0.0), vec3(1.0)));
        float v2 = hsv.z * hsv.z;
        emission = max(clamp(hsv.y * 3.125 - 0.125, 0.0, 1.0) * (v2 * v2),
                       clamp(hsv.z * 7.0 - 6.0, 0.0, 1.0)) * 0.5;
    }

    // Lightmap remap + dynamic handlight (§7.2)
    vec2 lightmap = clamp(v_LightCoord, vec2(0.0), vec2(0.9333, 1.0));
    if (isLava) lightmap.x = clamp(lightmap.x + 0.0667, 0.0, 1.0);
    if (playerState.w > 0.001) {
        float held = clamp(playerState.w, 0.0, 1.0) * 15.0;
        float hl = min((held - 2.0 * length(wRel + vec3(0.0, 0.5, 0.0))) * (1.0 / 15.0), 0.9333);
        lightmap.x = log2(exp2(lightmap.x * 32.0) + exp2(max(hl, -4.0) * 32.0)) * (1.0 / 32.0);
    }

    // NORMAL_PLANTS ON for foliage (§7.2)
    vec3 newNormal = isFoliage ? vec3(0.0, 1.0, 0.0) : Ngeom;
    float NoU = clamp(newNormal.y, -1.0, 1.0);
    float NoE = clamp(newNormal.x, -1.0, 1.0);
    float vanillaDiffuse = (0.25 * NoU + 0.75) + (0.667 - abs(NoE)) * (1.0 - abs(NoU)) * 0.15;
    vanillaDiffuse *= vanillaDiffuse;

    // Non-overworld clean fallback (Nether / End)
    if (abs(worldState.w) >= 0.5) {
        vec3 blockLighting = vec3(0.0);
        if (lightmap.x > 0.001) {
            float lx2 = lightmap.x * lightmap.x;
            float lx4 = lx2 * lx2;
            float newLm = (lx4 * lx4 * lx2) * 1.6 + lightmap.x * 0.6;
            blockLighting = BLOCKLIGHT_COL * (newLm * newLm);
        }
        vec3 amb = (worldState.w < -0.5) ? vec3(0.32, 0.14, 0.08) : vec3(0.16, 0.12, 0.24);
        vec3 fogC = (worldState.w < -0.5)
                  ? pow(max(extra[0].rgb, vec3(1e-7)), vec3(2.2))
                  : pow(max(extra[2].rgb, vec3(1e-7)), vec3(2.2));
        vec3 emL = vec3(0.0);
        float lf = 0.0;
        if (emission > 0.0) {
            emL = mix(normalize(albedo + vec3(1e-5)), vec3(1.0), emission * 0.5) * (emission * 4.0);
            lf = clamp(1.0 - safePow(1.0 - emission, 128.0), 0.0, 1.0);
        }
        albedo *= (amb + blockLighting + emL);
        albedo *= mix(vanillaDiffuse, 1.0, lf) * mix(smoothLighting * smoothLighting, 1.0, lf);
        float f = 1.0 - exp(-viewLength * ((worldState.w < -0.5) ? (1.0 / 96.0) : (1.0 / 192.0)));
        albedo = mix(albedo, fogC, clamp(f, 0.0, 1.0));
        fragColor = vec4(cleanHDR(albedo), 1.0);
        return;
    }

    // Exact BSL Overworld GetLighting (§7.3) using hoisted flat v_EnvA..E
    vec3 lightCol = v_EnvA.rgb;
    float shadowFade = v_EnvA.a;
    vec3 ambientCol = v_EnvB.rgb;
    vec3 sunVec = v_EnvC.rgb;
    float sunVisibility = v_EnvC.a;
    float lightSign = (v_EnvE.w >= 0.0) ? 1.0 : -1.0;
    float nightMult = abs(v_EnvE.w);
    vec3 lightVec = sunVec * lightSign;
    float rain = clamp(worldState.y, 0.0, 1.0);

    float basicSubsurface = isLeaves ? 1.0 : (isFoliage ? 0.5 : 0.0);
    float NoL = clamp(dot(newNormal, lightVec), 0.0, 1.0);
    float skylightSqr = lightmap.y * lightmap.y;

    float shadowVal = 0.0;
    if (NoL > 0.0 || basicSubsurface > 0.0) {
        vec3 shadowL = safeNorm(shadowLightDirWorld.xyz, lightVec);
        shadowVal = sampleBslShadow(v_ShadowClip, viewLength, Ngeom, shadowL, NoL, basicSubsurface, lightmap.y);
    }
    NoL = clamp(NoL * 1.01 - 0.01, 0.0, 1.0);

    float scattering = 0.0;
    if (basicSubsurface > 0.0) {
        float VoL = clamp(dot(nWorld, lightVec) * 0.5 + 0.5, 0.0, 1.0);
        float v2 = VoL * VoL;
        v2 *= v2;
        v2 *= v2;
        scattering = (v2 * v2) * (1.0 - rain) * basicSubsurface * shadowFade;
        NoL = mix(NoL, 1.0, (isLeaves ? 0.7 : 0.49497475)); // sqrt(1.0)*0.7 or sqrt(0.5)*0.7
        NoL = mix(NoL, 1.0, scattering);
    }
    float fullShadow = max(shadowVal * NoL, 0.0);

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
        smoothLighting = mix(smoothLighting, 1.0, lightFlatten);
    }

    // ALBEDO_BALANCING ON
    float albedoBrightness = max(max(albedo.r, albedo.g), albedo.b);
    albedo *= 1.0 / (1.0 + albedoBrightness * 0.25 * (1.0 - lightFlatten));

    albedo *= max(totalLight, vec3(0.0));
    albedo *= vanillaDiffuse * smoothLighting * smoothLighting;

    vec3 lightNightSq = vec3(0.0);
    bool needNight = (lightmap.y < 0.999 || sunVisibility < 0.999 || v_EnvD.a < 0.999);
    if (needNight) {
        vec3 ln = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);
        lightNightSq = ln * ln;
    }

    // DESATURATION ON (DESATURATION_FACTOR = 1.5 -> mix weight 0.4); skipped when identically 0 in clear daylight
    if (lightmap.y < 0.999 || sunVisibility < 0.999 || rain > 0.001) {
        // length(vec3(fullShadow) / 3.0) == fullShadow * sqrt(1/3)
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
            vec3 desatAlbedo  = mix(albedo, bslLuma(albedo) * desatColor, 0.4);
            albedo = mix(desatAlbedo, albedo, desatAmount);
        }
    }

    // Exact BSL §5.3 Fog (NormalFog + DenseFog; FAR_VANILLA_FOG_OVERWORLD is off when FAR_VANILLA_FOG = 2)
    bslApplyFog(albedo, wRel, viewLength, nWorld, rain, ambientCol, lightNightSq);

    fragColor = vec4(cleanHDR(albedo), 1.0);
}