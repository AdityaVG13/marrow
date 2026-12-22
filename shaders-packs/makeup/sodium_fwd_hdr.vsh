#version 330 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - opaque/cutout chunk vertex shader.
// Exact Sodium 0.6.13 CompactChunkVertex unpack + MakeUp wave_move + unwaved shadow clip.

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
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;
uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;

layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4  a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

out vec4  v_Color;          // pure biome tint in .rgb; Sodium v.ao in .a (ignored by MakeUp)
out vec3  v_VanillaLight;
out vec2  v_LightCoord;
out vec2  v_TexCoord;
out vec3  v_WorldRel;
out vec3  v_ShadowClip;
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;
flat out uint v_MatId;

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

// Exact MakeUp 9.4c wave_move (lib/vector_utils.glsl + src/position_vertex.glsl).
vec3 evalMakeUpWave(vec3 worldPos, uint matId, float lmY, float spriteTop, float ftc, float rain) {
    float weight = spriteTop;
    if (matId == 2u) {
        weight = 0.3;
    } else if (matId == 5u && (weight > 0.9 || fract(worldPos.y + 0.0675) > 0.01)) {
        weight = 1.0;
    }
    weight *= lmY * lmY;

    float timer = ftc * 3.141592653589793;
    vec3 p = mod(worldPos.xzy, 157.07963267948966); // 50 * PI
    vec2 wy = vec2(timer * 0.5, timer * 0.25) - p.zx;
    vec2 wx = sin(vec2(timer * 0.5, timer) + p.xy + wy);
    vec2 wz = cos(vec2(timer, timer * 1.5) + p.xy + wy);
    return vec3(wx.x + wx.y, 0.0, wz.x + wz.y) * weight * (0.03 + rain * 0.05);
}

void main() {
    _vert_init();

    uint matId = (_material_params >> 3u) & 31u;
    v_MatId = matId;

    vec3 basePos = _vert_position + u_RegionOffset + _get_draw_translation(_draw_id);
    vec3 pos = basePos;

    // Sodium CompactChunkVertex.encodeLight clamps L*16 (0..240) to [8, 248], so L=15 is 240
    // (not 248) while L=0 is clamped to 8. Iris's iris_LightmapTextureMatrix maps L -> (L+8)/256,
    // which .fsh reconstructs via (v_LightCoord * 240.0 + 8.0) / 256.0; zero the L=0 sentinel (8).
    vec2 rawLightInt = vec2(a_LightAndData.xy);
    vec2 lmCoord = clamp(mix(vec2(0.0), rawLightInt * (1.0 / 240.0), step(vec2(8.5), rawLightInt)), 0.0, 1.0);

    if (ctrl.w > 0.5 && split.w > 0.5) {
        // Waving foliage: leaves (2), grass/fern (3), flowers/saplings (4), crops (5).
        // MakeUp ENTITY_SMALLENTS_NW (corals/sugar cane) and vines (6) do not wave.
        if (matId >= 2u && matId <= 5u) {
            float lmY = (lmCoord.y * 240.0 + 8.0) * (1.0323886639676114 / 256.0);
            // -1 bias = low V = top of sprite, +1 = bottom (matches CompactChunkVertex.encodeTexture).
            float spriteTop = clamp((1.0 - _vert_tex_diffuse_coord_bias.y) * 0.5, 0.0, 1.0);
            float ftc = extra[21].w;
            float rain = clamp(worldState.y, 0.0, 1.0);
            pos += evalMakeUpWave(basePos + cameraPos.xyz, matId, lmY, spriteTop, ftc, rain);
        }
    }

    // Keep v_Color.rgb un-multiplied by v_Color.a (MakeUp uses oldLighting=false, separateAo=false, AO=0).
    v_Color = _vert_color;
    if (ctrl.w < 0.5) {
        v_VanillaLight = texture(u_LightTex, _vert_tex_light_coord).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }
    v_LightCoord = lmCoord;
    v_TexCoord = (_vert_tex_diffuse_coord_bias * u_TexCoordShrink) + _vert_tex_diffuse_coord;
    v_WorldRel = pos;
    // Per MakeUp 9.4c spec §6.2, shadowPos uses unwaved position.
    v_ShadowClip = (shadowMatrix * vec4(basePos, 1.0)).xyz;
    v_MipBias = _material_mip_bias(_material_params);
    v_AlphaCutoff = _material_alpha_cutoff(_material_params);

    if (u_FogShape == 1) {
        v_FragDist = max(length(pos.xz), abs(pos.y));
    } else {
        v_FragDist = length(pos);
    }

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}
