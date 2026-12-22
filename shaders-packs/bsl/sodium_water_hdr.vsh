#version 330 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 translucent/water chunk vertex shader.
// Clean-room implementation matching docs/specs/parity-bsl.md §8.1 (profile.HIGH defaults).
// Keeps v_Color = a_Color (separateAo contract: .rgb = pure tint, .a = v.ao) and hoists
// per-frame uniform BslEnv constants into flat varyings (v_EnvA..E, v_EnvSpec).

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

// Sodium 0.6.13 DefaultShaderInterface + ChunkShaderFogComponent uniforms
uniform sampler2D u_BlockTex;
uniform sampler2D u_LightTex;
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;
uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;

// CompactChunkVertex attributes
layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4  a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

// Outputs matching shaders-v3/sodium_water_hdr.vsh contract + hoisted flat BSL env
out vec4  v_Color;
out vec3  v_VanillaLight;
out vec2  v_LightCoord;
out vec2  v_TexCoord;
out vec3  v_WorldRel;
out vec3  v_ShadowClip;
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;
flat out uint v_MatId;
flat out vec4 v_EnvA;    // (lightCol.rgb, shadowFade)
flat out vec4 v_EnvB;    // (ambientCol.rgb, fogExposure)
flat out vec4 v_EnvC;    // (sunVec.xyz, sunVisibility)
flat out vec4 v_EnvD;    // (lightSunPow.rgb, sunSkyVisibility)
flat out vec4 v_EnvE;    // (sunMixTime, eBS, voidFade, lightSign * nightMult)
flat out vec3 v_EnvSpec; // GetSpecularColor base (before * skylight)

const uint  POSITION_BITS      = 20u;
const uint  POSITION_MAX_COORD = 1u << POSITION_BITS;
const uint  TEXTURE_BITS       = 15u;
const uint  TEXTURE_MAX_COORD  = 1u << TEXTURE_BITS;
const uint  TEXTURE_MAX_VALUE  = TEXTURE_MAX_COORD - 1u;
const float VERTEX_SCALE       = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET      = -8.0;
const float ALPHA_CUTOFF[4]    = float[4](0.0, 0.1, 0.1, 1.0);
const float PI                 = 3.14159265358979;
const float TAU                = 6.28318530717959;
const vec2  SUN_ROT_DATA       = vec2(0.766044443119, 0.642787609686);
const vec3  LIGHT_MORNING      = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3  LIGHT_DAY          = vec3(196.0, 220.0, 255.0) * (1.40 / 255.0);
const vec3  LIGHT_EVENING      = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3  AMBIENT_MORNING    = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3  AMBIENT_DAY        = vec3(120.0, 172.0, 255.0) * (0.60 / 255.0);
const vec3  AMBIENT_EVENING    = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3  WEATHER_RAIN       = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);

uvec3 _deinterleave_u20x3(uvec2 data) {
    uvec3 hi = (uvec3(data.x) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    uvec3 lo = (uvec3(data.y) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    return (hi << 10u) | lo;
}

vec2 _get_texcoord() {
    return vec2(a_TexCoord & TEXTURE_MAX_VALUE) / float(TEXTURE_MAX_COORD);
}

vec2 _get_texcoord_bias() {
    return mix(vec2(-1.0), vec2(1.0), bvec2(a_TexCoord >> TEXTURE_BITS));
}

uvec3 _get_relative_chunk_coord(uint pos) {
    return (uvec3(pos) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
}

vec3 _get_draw_translation(uint pos) {
    return vec3(_get_relative_chunk_coord(pos)) * vec3(16.0);
}

float bslLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

void main() {
    vec3 vertPos = (_deinterleave_u20x3(a_Position) * VERTEX_SCALE) + VERTEX_OFFSET;
    vec2 texCoord = _get_texcoord();
    vec2 texBias  = _get_texcoord_bias();
    vec2 rawLight = vec2(a_LightAndData.xy) / vec2(256.0);
    uint materialParams = a_LightAndData[2];
    uint drawId = a_LightAndData[3];
    uint matId = (materialParams >> 3u) & 31u;

    vec3 pos = vertPos + u_RegionOffset + _get_draw_translation(drawId);

    // Exact BSL §8.1 WavingWater (applied to water 200/204 and ice/slime/honey 202 when non-integer Y)
    if ((matId == 1u || matId == 12u || matId == 25u) && ctrl.w > 0.5 && split.w > 0.5) {
        vec3 wp = pos + cameraPos.xyz;
        if (fract(wp.y + 0.005) > 0.01) {
            float t = extra[21].w; // frameTimeCounter
            pos.y += (sin(6.2831854 * (t * 0.7 + wp.x * 0.14 + wp.z * 0.07))
                    + sin(6.2831854 * (t * 0.5 + wp.x * 0.10 + wp.z * 0.20))) * 0.0125;
        }
    }

    v_Color = a_Color;
    if (ctrl.w < 0.5 || ctrl.x < 0.5 || ctrl.y < 0.5) {
        v_VanillaLight = texture(u_LightTex, rawLight).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }
    // Exact Iris + Sodium lightmap mapping: iris_LightmapTextureMatrix is v/256 + 0.03125,
    // so BSL clamp((lm - 0.03125) * 1.06667, 0, vec2(0.9333, 1.0)) == a_LightAndData.xy * (1.06667 / 256.0).
    v_LightCoord = clamp(vec2(a_LightAndData.xy) * (1.06667 / 256.0), vec2(0.0), vec2(0.9333, 1.0));
    v_TexCoord = (texBias * u_TexCoordShrink) + texCoord;
    v_WorldRel = pos;
    v_ShadowClip = (shadowMatrix * vec4(pos, 1.0)).xyz;
    v_MipBias = ((materialParams & 1u) != 0u) ? 0.0 : -4.0;
    v_AlphaCutoff = ALPHA_CUTOFF[int((materialParams >> 1u) & 3u)];
    v_MatId = matId;

    if (u_FogShape == 1) {
        v_FragDist = max(length(pos.xz), abs(pos.y));
    } else {
        v_FragDist = length(pos);
    }

    if (ctrl.w >= 0.5 && abs(worldState.w) < 0.5) {
        float wt = mod(extra[17].x, 24000.0);
        float timeAngle = wt * (1.0 / 24000.0);
        float sfOut1 = clamp((wt - 12330.0) * (1.0 / 230.0), 0.0, 1.0);
        float sfIn1  = clamp((wt - 13010.0) * (1.0 / 220.0), 0.0, 1.0);
        float sfOut2 = clamp((wt - 22770.0) * (1.0 / 220.0), 0.0, 1.0);
        float sfIn2  = clamp((wt - 23440.0) * (1.0 / 230.0), 0.0, 1.0);
        float shadowFade = 1.0 - (sfOut1 - sfIn1 + sfOut2 - sfIn2);
        float timeBrightness = max(sin(timeAngle * 6.28318530718), 0.0);

        float ang = fract(timeAngle - 0.25);
        ang = (ang + (cos(ang * PI) * -0.5 + 0.5 - ang) * (1.0 / 3.0)) * TAU;
        float ca = cos(ang);
        vec3 sunVec = normalize(vec3(-sin(ang), ca * SUN_ROT_DATA.x, ca * SUN_ROT_DATA.y));
        float lightSign = (timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0;

        float sunVisibility    = clamp(sunVec.y * 10.0 + 0.5, 0.0, 1.0);
        float sunSkyVisibility = clamp(sunVec.y *  2.0 + 0.5, 0.0, 1.0);
        float eBS              = clamp(extra[18].w * (1.0 / 240.0), 0.0, 1.0);
        float rain             = clamp(worldState.y, 0.0, 1.0);
        float voidFade         = clamp((cameraPos.y + 70.0) * 0.125, 0.0, 1.0);

        float mefade = 1.0 - clamp(abs(timeAngle - 0.5) * 8.0 - 1.5, 0.0, 1.0);
        float oneMinusTb = max(1.0 - timeBrightness, 0.0);
        float dfade  = 1.0 - oneMinusTb * sqrt(oneMinusTb);

        float moonPhase = clamp(floor(extra[23].w + 0.5), 0.0, 7.0);
        float moonMult = 0.5 + 0.125 * abs(moonPhase - 4.0);
        float nightMult = 0.3 * moonMult;
        vec3 lightNight = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);
        vec3 ambientNight = lightNight * 0.60;

        vec3 lightME = mix(LIGHT_MORNING, LIGHT_EVENING, mefade);
        vec3 lightSun = mix(lightME, LIGHT_DAY, dfade);
        vec3 ambientSun = mix(mix(AMBIENT_MORNING, AMBIENT_EVENING, mefade), AMBIENT_DAY, dfade);

        vec3 lightRaw = mix(lightNight, lightSun, sunVisibility);
        vec3 lightSqrt = mix(lightRaw, bslLuma(lightRaw) * WEATHER_RAIN, rain);
        vec3 lightCol = lightSqrt * lightSqrt;

        vec3 ambRaw = mix(ambientNight, ambientSun, sunVisibility);
        vec3 ambSqrt = mix(ambRaw, bslLuma(ambRaw) * WEATHER_RAIN, rain);
        vec3 ambientCol = ambSqrt * ambSqrt;

        float fogExposure = exp2(timeBrightness * 0.75 - 0.75) * sunSkyVisibility;
        vec3 lightSunPow = pow(max(lightSun, vec3(1e-7)), vec3(4.0 - sunSkyVisibility));
        float smt = 1.0 - timeBrightness * 0.6;
        float sunMixTime = smt * smt * smt;

        // Exact BSL §2.3 GetSpecularColor (metalness = 0.0, without * skylight)
        vec3 lightDaySpec = mix(sqrt(lightME), sqrt(LIGHT_DAY), dfade * 0.7);
        vec3 lightNightSpec = sqrt(max(lightNight * (moonMult * 0.2), vec3(0.0)));
        vec3 specCol = mix(lightNightSpec, lightDaySpec * lightDaySpec, sunVisibility);
        v_EnvSpec = specCol * specCol;

        v_EnvA = vec4(lightCol, shadowFade);
        v_EnvB = vec4(ambientCol, fogExposure);
        v_EnvC = vec4(sunVec, sunVisibility);
        v_EnvD = vec4(lightSunPow, sunSkyVisibility);
        v_EnvE = vec4(sunMixTime, eBS, voidFade, lightSign * nightMult);
    } else {
        v_EnvA = vec4(0.0);
        v_EnvB = vec4(0.0);
        v_EnvC = vec4(0.0, 1.0, 0.0, 0.0);
        v_EnvD = vec4(0.0);
        v_EnvE = vec4(0.0, 0.0, 0.0, 0.3);
        v_EnvSpec = vec3(0.0);
    }

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}