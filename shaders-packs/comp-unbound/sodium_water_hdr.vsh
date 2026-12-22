#version 330 core
#define SHADER_STYLE 4
// Bloodstream v4 - Complementary r5.7.1 dedicated Sodium translucent/water vertex shader.
// Clean-room implementation targeting OpenGL 3.3/4.1 Core (no #include, no binding=).
// Applies exact Complementary water vertex wave and preserves raw v_Color = a_Color.

#if SHADER_STYLE == 1
    #define WATER_STYLE 1
#else
    #define WATER_STYLE 3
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
out vec4  v_Color;
out vec3  v_VanillaLight;
out vec2  v_LightCoord;
out vec2  v_TexCoord;
out vec3  v_WorldRel;       // un-waved camera-relative position for exact flat geometric normal
out vec3  v_ShadowClip;
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;
flat out uint v_MatId;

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

void main() {
    _vert_init();

    uint matId = (_material_params >> 3u) & 31u;
    // Exact Iris + Sodium lightmap mapping (full skylight 15 = 240 -> 1.0)
    vec2 lmCoord = clamp(vec2(a_LightAndData.xy) * (1.06667 / 256.0), 0.0, 1.0);

    vec3 basePos = _vert_position + u_RegionOffset + _get_draw_translation(_draw_id);
    vec3 pos = basePos;

    // Exact Complementary r5.7.1 water vertex wave (spec section 6.2)
    if (matId == 1u && ctrl.w > 0.5 && split.w > 0.5) {
        vec3 worldPos = basePos + cameraPos.xyz;
        if (fract(worldPos.y + 0.005) > 0.06) {
            float indoorMask = clamp(lmCoord.y - 0.87, 0.0, 0.1);
            float t = extra[21].w * 6.0;
            vec2 p = worldPos.xz * 14.0;
            float w = (sin(0.7 * t - 0.14 * p.y + 0.07 * p.x)
                     + sin(0.5 * t - 0.10 * p.y + 0.05 * p.x)) * indoorMask;
            pos.y += w * 0.125 - 0.05;
        }
    }

    // Raw un-multiplied vertex color: .rgb = biome tint, .a = vanillaAO * faceShade
    v_Color = _vert_color;
    if (ctrl.w < 0.5) {
        v_VanillaLight = texture(u_LightTex, _vert_tex_light_coord).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }

    v_LightCoord = lmCoord;
    v_TexCoord = (_vert_tex_diffuse_coord_bias * u_TexCoordShrink) + _vert_tex_diffuse_coord;
    v_WorldRel = basePos;
    v_ShadowClip = (shadowMatrix * vec4(basePos, 1.0)).xyz;
    v_MipBias = ((_material_params & 1u) != 0u) ? 0.0 : -4.0;
    v_AlphaCutoff = ALPHA_CUTOFF[int((_material_params >> 1u) & 3u)];
    v_MatId = matId;

    if (u_FogShape == 1) {
        v_FragDist = max(length(basePos.xz), abs(basePos.y));
    } else {
        v_FragDist = length(basePos);
    }

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}