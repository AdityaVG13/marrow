#version 330 core
// Bloodstream v2 - Sodium 0.6.13 terrain G-buffer vertex shader (self-contained, OpenGL 4.1 Core-safe).
// Decodes Sodium CompactChunkVertex (20B, RG32_UINT + RGBA8_UNORM + RG16_UINT + RGBA8_UINT),
// extracts the 5-bit per-block Bloodstream material ID, applies gentle multi-sine waving when
// Bloodstream is active and waving is enabled, and forwards unlit albedo / exact light coords /
// flat world-relative position for derivative normals.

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
    // extra[0] = (netherFog.rgb, netherAmbient.r)
    // extra[1] = (endSky.rgb, endGlow.r)
    // extra[2] = (endFog.rgb, endGlow.g)
    // extra[3] = (auroraB.rgb, endGlow.b)
    // extra[4] = (eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled)
    // extra[5] = (fogRain.rgb, rainStrength)
};

// ---- Sodium 0.6.13 DefaultShaderInterface + ChunkShaderFogComponent uniforms (kept alive) ----
uniform sampler2D u_BlockTex;    // block atlas (used in fragment stage)
uniform sampler2D u_LightTex;    // vanilla lightmap (vanilla passthrough only)
uniform vec2  u_TexCoordShrink;  // sub-texel atlas inset
uniform vec3  u_RegionOffset;    // region origin relative to camera
uniform mat4  u_ModelViewMatrix; // rotation-only view matrix (camera-relative)
uniform mat4  u_ProjectionMatrix;
uniform vec4  u_FogColor;        // used in fragment stage (vanilla passthrough)
uniform float u_FogStart;        // used in fragment stage (vanilla passthrough)
uniform float u_FogEnd;          // used in fragment stage (vanilla passthrough)
uniform int   u_FogShape;        // 0 = spherical, 1 = cylindrical (vanilla passthrough)

// ---- CompactChunkVertex attributes ----
layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4 a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

// ---- Interpolants / flat outputs ----
out vec4  v_Color;          // pure biome tint * vanilla vertex AO (NO lightmap baked in)
out vec3  v_VanillaLight;   // sampled vanilla lightmap, used only when ctrl.w < 0.5
out vec2  v_LightCoord;     // normalized (blocklight, skylight) in [0, 1]
out vec2  v_TexCoord;
out vec3  v_WorldRel;       // camera-relative world position (for exact flat triangle normal)
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;       // vanilla fog distance when ctrl.w < 0.5
flat out uint v_MatId;      // Bloodstream 5-bit material ID (0..31)

// ---- CompactChunkVertex decoding (exact Sodium 0.6.13 chunk_vertex.glsl math) ----
const uint  POSITION_BITS       = 20u;
const uint  POSITION_MAX_COORD  = 1u << POSITION_BITS;
const uint  TEXTURE_BITS        = 15u;
const uint  TEXTURE_MAX_COORD   = 1u << TEXTURE_BITS;
const uint  TEXTURE_MAX_VALUE   = TEXTURE_MAX_COORD - 1u;
const float VERTEX_SCALE        = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET       = -8.0;

// Sodium 0.6.13 chunk_material.glsl alpha cutoff table (ZERO, ONE_TENTH, HALF/ONE_TENTH, ONE)
const float ALPHA_CUTOFF[4] = float[4](0.0, 0.1, 0.1, 1.0);

vec3  _vert_position;
vec2  _vert_tex_diffuse_coord;
vec2  _vert_tex_diffuse_coord_bias;
vec2  _vert_tex_light_coord;
vec4  _vert_color;
uint  _material_params;
uint  _draw_id;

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
    // Packing scheme is defined by LocalSectionIndex (exact Sodium 0.6.13)
    return uvec3(pos) >> uvec3(5u, 0u, 2u) & uvec3(7u, 3u, 7u);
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

// ---- Bloodstream per-vertex waving ----
// Multi-sine, phase-varied, gentle wind. Material IDs:
//   2  leaves (full 3D sway)
//   3  grass / fern (bottom anchored)
//   4  flowers / saplings / double plants (bottom anchored)
//   5  crops / wheat / sugarcane / bamboo (bottom anchored)
//   6  vines / hanging plants / lichen (top anchored)
//   21 kelp / seagrass / lily pad (underwater waving)
//
// Anchor note: Sodium stores section-local vertex positions, so a 1-block-tall cross quad
// has vertices at integer y and y+1 (their fract() is identical). To anchor correctly we use
// Sodium's per-vertex vertical atlas bias (_vert_tex_diffuse_coord_bias.y): top-of-sprite
// vertices (low V) carry +1 and bottom-of-sprite vertices (high V) carry -1, independent of atlas layout.
float bsWindStrength() {
    float rain = clamp(worldState.y, 0.0, 1.0);
    return 0.72 + 0.42 * rain;
}

void bsApplyWaving(inout vec3 pos, inout vec3 worldPos, uint matId) {
    float t = cameraPos.w;
    float strength = bsWindStrength();

    // Low-frequency spatial phase so neighboring plant vertices move coherently.
    float phase = dot(worldPos.xz, vec2(0.31, 0.23)) + worldPos.y * 0.17;
    float gust  = 0.65 + 0.35 * sin(t * 0.41 + phase * 0.37);

    float sA = sin(t * 1.55 + phase);
    float sB = sin(t * 2.40 + phase * 1.63 + 1.10);
    float sC = sin(t * 0.95 + phase * 0.71 + 2.30);

    // Top of sprite = 1.0, bottom of sprite = 0.0 (vertical texture bias from Sodium:
    // +1 = low V = top of sprite, -1 = high V = bottom of sprite).
    float spriteTop    = clamp((_vert_tex_diffuse_coord_bias.y + 1.0) * 0.5, 0.0, 1.0);
    float spriteBottom = 1.0 - spriteTop;

    vec3 wave = vec3(0.0);

    if (matId == 2u) {
        // Leaves: full 3D sway with gentle vertical breathing.
        wave.x = (sA * 0.62 + sB * 0.38) * 0.052;
        wave.y = (sC * 0.30 + sB * 0.22) * 0.022;
        wave.z = (sC * 0.62 + sB * 0.38) * 0.052;
        wave *= strength * gust;
    } else if (matId == 3u) {
        // Grass / fern: bend from the ground, bottom vertices fixed.
        float h = spriteTop;
        float amp = 0.062 * strength * gust * h;
        wave.x = (sA * 0.70 + sB * 0.30) * amp;
        wave.z = (sC * 0.65 + sB * 0.35) * amp;
        wave.y = (sB * 0.35 + sC * 0.20) * 0.010 * strength * h;
    } else if (matId == 4u) {
        // Flowers / saplings: softer, slightly slower nod from the base.
        float h = spriteTop;
        float amp = 0.036 * strength * gust * h;
        wave.x = (sA * 0.60 + sC * 0.40) * amp;
        wave.z = (sC * 0.60 + sB * 0.25) * amp;
        wave.y = sin(t * 1.20 + phase * 1.3) * 0.008 * strength * h;
    } else if (matId == 5u) {
        // Crops: bend and spring slightly at the top.
        float h = spriteTop;
        float amp = 0.042 * strength * gust * h;
        wave.x = (sB * 0.65 + sA * 0.35) * amp;
        wave.z = (sA * 0.55 + sC * 0.45) * amp;
        wave.y = sin(t * 2.05 + phase * 1.1 + 0.6) * 0.014 * strength * h;
    } else if (matId == 6u) {
        // Vines / hanging plants: anchored at the top, free end swings at the bottom.
        float h = spriteBottom;
        float amp = 0.046 * strength * gust * h;
        wave.x = (sA * 0.65 + sB * 0.35) * amp;
        wave.z = (sC * 0.65 + sB * 0.35) * amp;
    } else if (matId == 21u) {
        // Kelp / seagrass (and gentle ripple on lily pads): slow underwater current.
        float h = spriteTop;
        float amp = 0.064 * (0.85 + 0.15 * gust) * h;
        wave.x = (sin(t * 1.05 + phase * 0.8) * 0.70 + sB * 0.30) * amp;
        wave.z = (cos(t * 0.90 + phase * 0.7) * 0.65 + sC * 0.35) * amp;
        wave.y = sin(t * 1.25 + phase * 1.1 + 0.4) * 0.020 * h;
    }

    pos += wave;
    worldPos += wave;
}

void main() {
    _vert_init();

    uint matId = (_material_params >> 3u) & 31u;
    v_MatId = matId;

    // Camera-relative world position (exact Sodium composition).
    vec3 pos = _vert_position + u_RegionOffset + _get_draw_translation(_draw_id);
    vec3 worldPos = pos + cameraPos.xyz;

    // Waving only when Bloodstream is active (ctrl.w) and waving is enabled (split.w).
    if (ctrl.w > 0.5 && split.w > 0.5) {
        bsApplyWaving(pos, worldPos, matId);
    }

    v_Color = vec4(_vert_color.rgb * _vert_color.a, 1.0); // pure biome tint * vanilla AO, no lightmap
    v_VanillaLight = texture(u_LightTex, _vert_tex_light_coord).rgb;
    v_LightCoord = clamp((_vert_tex_light_coord * 256.0 - 8.0) / 240.0, 0.0, 1.0);
    v_TexCoord = (_vert_tex_diffuse_coord_bias * u_TexCoordShrink) + _vert_tex_diffuse_coord;
    v_WorldRel = pos;
    v_MipBias = _material_mip_bias(_material_params);
    v_AlphaCutoff = _material_alpha_cutoff(_material_params);

    // Vanilla fog distance for exact passthrough when ctrl.w < 0.5 (Sodium fog.glsl).
    if (u_FogShape == 1) {
        v_FragDist = max(length(pos.xz), abs(pos.y));
    } else {
        v_FragDist = length(pos);
    }

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}
