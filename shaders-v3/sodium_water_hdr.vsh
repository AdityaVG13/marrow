#version 330 core
// Bloodstream v3 - Sodium 0.6.13 HDR Forward+ translucent/water chunk vertex shader.
// Standalone, OpenGL 4.1 Core safe (no #include, no binding= qualifier in layout).
// Exact CompactChunkVertex unpack (20B) + shore-safe water ripple + undistorted shadow clip.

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

// ---- Sodium 0.6.13 DefaultShaderInterface + ChunkShaderFogComponent uniforms ----
uniform sampler2D u_BlockTex;       // unit 0: block atlas
uniform sampler2D u_LightTex;       // unit 1: vanilla lightmap (passthrough / slot 0)
uniform vec2  u_TexCoordShrink;     // sub-texel atlas inset
uniform vec3  u_RegionOffset;       // region origin relative to camera
uniform mat4  u_ModelViewMatrix;    // rotation-only view matrix (camera-relative)
uniform mat4  u_ProjectionMatrix;   // chunk projection matrix
uniform vec4  u_FogColor;           // vanilla fog color (passthrough)
uniform float u_FogStart;           // vanilla fog start (passthrough)
uniform float u_FogEnd;             // vanilla fog end (passthrough)
uniform int   u_FogShape;           // 0 = spherical, 1 = cylindrical

// ---- CompactChunkVertex attributes ----
layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4  a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

// ---- Outputs to sodium_water_hdr.fsh ----
out vec4  v_Color;
out vec3  v_VanillaLight;
out vec2  v_LightCoord;
out vec2  v_TexCoord;
out vec3  v_WorldRel;
out vec3  v_ShadowClip;     // undistorted shadow clip coords (distorted per-pixel in .fsh)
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

    // Subtle shore-safe multi-sine vertical water ripple (matId == 1)
    if (matId == 1u && ctrl.w > 0.5 && split.w > 0.5) {
        vec2 worldXZ = pos.xz + cameraPos.xz;
        float t = cameraPos.w;
        float spd = max(style[1].x, 0.05);
        float amp = clamp(style[1].y, 0.0, 2.0);

        float w1 = sin(worldXZ.x * 0.55 + t * 0.90 * spd) * cos(worldXZ.y * 0.47 - t * 0.72 * spd);
        float w2 = sin((worldXZ.x + worldXZ.y) * 0.34 - t * 0.58 * spd + 1.7);
        float w3 = sin((worldXZ.x * 0.80 - worldXZ.y) * 1.05 + t * 1.12 * spd + 0.4);
        float wave = w1 * 0.52 + w2 * 0.30 + w3 * 0.18;

        vec2 f = fract(worldXZ);
        vec2 edge = min(f, vec2(1.0) - f);
        float edgeAtten = mix(0.35, 1.0, smoothstep(0.0, 0.25, min(edge.x, edge.y)));
        float distFade = 1.0 / (1.0 + 0.0025 * dot(pos.xz, pos.xz));
        pos.y += wave * 0.03 * amp * edgeAtten * distFade;
    }

    v_Color = vec4(a_Color.rgb * a_Color.a, 1.0);
    if (ctrl.w < 0.5 || ctrl.x < 0.5 || ctrl.y < 0.5) {
        v_VanillaLight = texture(u_LightTex, rawLight).rgb;
    } else {
        v_VanillaLight = vec3(1.0);
    }
    v_LightCoord = clamp((vec2(a_LightAndData.xy) - 8.0) / 240.0, 0.0, 1.0);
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
