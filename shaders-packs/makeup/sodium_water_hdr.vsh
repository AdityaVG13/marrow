#version 330 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - water/translucent chunk vertex shader.
// Per MakeUp spec §7.1, water vertices are NOT displaced.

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

const uint  POSITION_BITS      = 20u;
const uint  POSITION_MAX_COORD = 1u << POSITION_BITS;
const uint  TEXTURE_BITS       = 15u;
const uint  TEXTURE_MAX_COORD  = 1u << TEXTURE_BITS;
const uint  TEXTURE_MAX_VALUE  = TEXTURE_MAX_COORD - 1u;
const float VERTEX_SCALE       = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET      = -8.0;

const float ALPHA_CUTOFF[4] = float[4](0.0, 0.1, 0.1, 1.0);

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

void main() {
    vec3 vertPos = (_deinterleave_u20x3(a_Position) * VERTEX_SCALE) + VERTEX_OFFSET;
    vec2 texCoord = _get_texcoord();
    vec2 texBias  = _get_texcoord_bias();
    vec2 rawLight = vec2(a_LightAndData.xy) / vec2(256.0);
    uint materialParams = a_LightAndData[2];
    uint drawId = a_LightAndData[3];
    uint matId = (materialParams >> 3u) & 31u;

    vec3 pos = vertPos + u_RegionOffset + _get_draw_translation(drawId);

    v_Color = a_Color;
    if (ctrl.w < 0.5) {
        v_VanillaLight = texture(u_LightTex, rawLight).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }
    vec2 rawLightInt = vec2(a_LightAndData.xy);
    v_LightCoord = clamp(mix(vec2(0.0), rawLightInt * (1.0 / 240.0), step(vec2(8.5), rawLightInt)), 0.0, 1.0);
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

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}
