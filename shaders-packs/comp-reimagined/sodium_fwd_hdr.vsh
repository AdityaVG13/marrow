#version 330 core
#define SHADER_STYLE 1
// Bloodstream v4 - Complementary r5.7.1 dedicated Sodium chunk vertex shader.
// Clean-room implementation targeting OpenGL 3.3/4.1 Core (no #include, no binding=).
// Keeps v_Color = _vert_color (pure biome tint in .rgb, separateAo * faceShade in .a).

#if SHADER_STYLE == 1
    #define COMP_SUN_PATH_ROT 0.0
#else
    #define COMP_SUN_PATH_ROT -40.0
#endif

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

// ---- Sodium 0.6.13 DefaultShaderInterface + ChunkShaderFogComponent uniforms ----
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

// ---- CompactChunkVertex attributes ----
layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4  a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

// ---- Outputs (exact shaders-v3 varying contract) ----
out vec4  v_Color;          // raw biome tint in .rgb, vanillaAO * faceShade in .a
out vec3  v_VanillaLight;   // sampled vanilla lightmap (passthrough when ctrl.w < 0.5)
out vec2  v_LightCoord;     // normalized (blocklight, skylight) in [0, 1]
out vec2  v_TexCoord;       // atlas UV with sub-texel shrink
out vec3  v_WorldRel;       // camera-relative world position (un-waved for flat normal/fog)
out vec3  v_ShadowClip;     // undistorted shadow clip coords (distorted per-pixel in .fsh)
out float v_MipBias;        // Sodium material mip bias (0.0 or -4.0)
out float v_AlphaCutoff;    // Sodium material alpha cutoff
out float v_FragDist;       // Sodium vanilla fog distance
flat out uint v_MatId;      // 5-bit Bloodstream material ID (0..31)

// ---- Exact Sodium 0.6.13 CompactChunkVertex decoding ----
const uint  POSITION_BITS      = 20u;
const uint  POSITION_MAX_COORD = 1u << POSITION_BITS;
const uint  TEXTURE_BITS       = 15u;
const uint  TEXTURE_MAX_COORD  = 1u << TEXTURE_BITS;
const uint  TEXTURE_MAX_VALUE  = TEXTURE_MAX_COORD - 1u;
const float VERTEX_SCALE       = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET      = -8.0;

const float ALPHA_CUTOFF[4] = float[4](0.0, 0.1, 0.1, 1.0);

vec3 _vert_position;
vec2 _vert_tex_diffuse_coord;
vec2 _vert_tex_diffuse_coord_bias;
vec2 _vert_tex_light_coord;
vec4 _vert_color;
uint _material_params;
uint _draw_id;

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

void _vert_init() {
    _vert_position = (_deinterleave_u20x3(a_Position) * VERTEX_SCALE) + VERTEX_OFFSET;
    _vert_color = a_Color;
    _vert_tex_diffuse_coord = _get_texcoord();
    _vert_tex_diffuse_coord_bias = _get_texcoord_bias();
    _vert_tex_light_coord = vec2(a_LightAndData.xy) / vec2(256.0);
    _material_params = a_LightAndData[2];
    _draw_id = a_LightAndData[3];
}

uvec3 _get_relative_chunk_coord(uint pos) {
    return (uvec3(pos) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
}

vec3 _get_draw_translation(uint pos) {
    return vec3(_get_relative_chunk_coord(pos)) * vec3(16.0);
}

float _material_mip_bias(uint material) {
    return ((material & 1u) != 0u) ? 0.0 : -4.0;
}

float _material_alpha_cutoff(uint material) {
    return ALPHA_CUTOFF[int((material >> 1u) & 3u)];
}

// ---- Waving foliage/leaves/vines/lava (synced with shaders-v2/sodium_shadow.vsh) ----
// Matches Bloodstream shadow pass displacement so waving foliage never self-shadows,
// plus Complementary's subtle lava ripple (matId == 7).
void compApplyWaving(inout vec3 pos, vec3 worldPos, uint matId, float skyLm) {
    if (matId == 7u) {
        if (fract(worldPos.y + 0.005) > 0.06) {
            float t = extra[21].w * 3.0;
            vec2 p = worldPos.xz * 14.0;
            float w = sin(0.7 * t - 0.14 * p.y + 0.07 * p.x)
                    + sin(0.5 * t - 0.05 * p.y + 0.10 * p.x);
            pos.y += w * 0.0125;
        }
        return;
    }

    float distSq = dot(pos, pos);
    if (distSq > 12544.0) return;
    float distFade = 1.0 - smoothstep(6400.0, 12544.0, distSq);
    float indoorMask = clamp((skyLm - 0.87) * 10.0, 0.0, 1.0);

    float t = extra[21].w > 0.0 || cameraPos.w == 0.0 ? extra[21].w : cameraPos.w;
    float rain = clamp(worldState.y, 0.0, 1.0);
    float strength = (0.72 + 0.42 * rain) * distFade * indoorMask;

    float phase = dot(worldPos.xz, vec2(0.31, 0.23)) + worldPos.y * 0.17;
    float gust  = 0.65 + 0.35 * sin(t * 0.41 + phase * 0.37);

    float sA = sin(t * 1.55 + phase);
    float sB = sin(t * 2.40 + phase * 1.63 + 1.10);
    float sC = sin(t * 0.95 + phase * 0.71 + 2.30);

    // -1 bias = low V = top of sprite, +1 = bottom (matches sodium_shadow.vsh & CompactChunkVertex)
    float spriteTop    = clamp((1.0 - _vert_tex_diffuse_coord_bias.y) * 0.5, 0.0, 1.0);
    float spriteBottom = 1.0 - spriteTop;

    vec3 wave = vec3(0.0);
    if (matId == 2u) {
        wave.x = (sA * 0.62 + sB * 0.38) * 0.052;
        wave.y = (sC * 0.30 + sB * 0.22) * 0.022;
        wave.z = (sC * 0.62 + sB * 0.38) * 0.052;
        wave *= strength * gust;
    } else if (matId == 3u) {
        float amp = 0.062 * strength * gust * spriteTop;
        wave.x = (sA * 0.70 + sB * 0.30) * amp;
        wave.z = (sC * 0.65 + sB * 0.35) * amp;
        wave.y = (sB * 0.35 + sC * 0.20) * 0.010 * strength * spriteTop;
    } else if (matId == 4u) {
        float amp = 0.036 * strength * gust * spriteTop;
        wave.x = (sA * 0.60 + sC * 0.40) * amp;
        wave.z = (sC * 0.60 + sB * 0.25) * amp;
        wave.y = sin(t * 1.20 + phase * 1.3) * 0.008 * strength * spriteTop;
    } else if (matId == 5u) {
        float amp = 0.042 * strength * gust * spriteTop;
        wave.x = (sB * 0.65 + sA * 0.35) * amp;
        wave.z = (sA * 0.55 + sC * 0.45) * amp;
        wave.y = sin(t * 2.05 + phase * 1.1 + 0.6) * 0.014 * strength * spriteTop;
    } else if (matId == 6u) {
        float amp = 0.046 * strength * gust * spriteBottom;
        wave.x = (sA * 0.65 + sB * 0.35) * amp;
        wave.z = (sC * 0.65 + sB * 0.35) * amp;
    } else if (matId == 21u) {
        float amp = 0.064 * (0.85 + 0.15 * gust) * distFade * spriteTop;
        wave.x = (sin(t * 1.05 + phase * 0.8) * 0.70 + sB * 0.30) * amp;
        wave.z = (cos(t * 0.90 + phase * 0.7) * 0.65 + sC * 0.35) * amp;
        wave.y = sin(t * 1.25 + phase * 1.1 + 0.4) * 0.020 * distFade * spriteTop;
    }

    pos += wave;
}

void main() {
    _vert_init();

    uint matId = (_material_params >> 3u) & 31u;
    v_MatId = matId;

    // Exact Iris + Sodium lightmap mapping: iris_LightmapTextureMatrix is v/256 + 0.03125,
    // and Comp GetLightMapCoordinates does (lm - 0.03125) * 1.06667 => a_LightAndData.xy / 240.
    vec2 lmCoord = clamp(vec2(a_LightAndData.xy) * (1.06667 / 256.0), 0.0, 1.0);
    vec3 basePos = _vert_position + u_RegionOffset + _get_draw_translation(_draw_id);
    vec3 pos = basePos;

    if (ctrl.w > 0.5 && split.w > 0.5) {
        if ((matId >= 2u && matId <= 7u) || matId == 21u) {
            compApplyWaving(pos, basePos + cameraPos.xyz, matId, lmCoord.y);
        }
    }

    // Raw un-multiplied vertex color: .rgb = biome tint, .a = vanillaAO * faceShade
    v_Color = _vert_color;
    if (ctrl.w > 0.5 && matId == 7u) {
        v_Color.rgb = min(v_Color.rgb, vec3(0.9));
    }

    if (ctrl.w < 0.5) {
        v_VanillaLight = texture(u_LightTex, _vert_tex_light_coord).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }

    v_LightCoord = lmCoord;
    v_TexCoord = (_vert_tex_diffuse_coord_bias * u_TexCoordShrink) + _vert_tex_diffuse_coord;
    v_WorldRel = basePos;
    // Un-waved shadow clip coords matching v_WorldRel so .fsh offsets via affine mat3(shadowMatrix)
    v_ShadowClip = (shadowMatrix * vec4(basePos, 1.0)).xyz;
    v_MipBias = _material_mip_bias(_material_params);
    v_AlphaCutoff = _material_alpha_cutoff(_material_params);

    if (u_FogShape == 1) {
        v_FragDist = max(length(basePos.xz), abs(basePos.y));
    } else {
        v_FragDist = length(basePos);
    }

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}