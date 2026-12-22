#version 330 core
// ============================================================================
// Bloodstream v2 - sodium_water.vsh
//   Sodium 0.6.13 translucent chunk pass vertex shader (CompactChunkVertex).
//   Standalone Iris replacement: NO Sodium includes, NO preprocessor needed.
//
//   Exact Sodium 0.6.13 CompactChunkVertex unpacking (stride 20B):
//     loc 0  a_Position       uvec2  (2 x u32, 20-bit deinterleaved X/Y/Z)
//     loc 1  a_Color          vec4   (normalized u8x4 vertex color / biome tint)
//     loc 2  a_TexCoord       uvec2  (u16x2: low 15 bits = UV, bit 15 = shrink bias sign)
//     loc 3  a_LightAndData   uvec4  (u8x4: x=blockLight, y=skyLight, z=material, w=drawId)
//                                    material byte: bit0 = mip bias, bits 1..2 = alpha cutoff,
//                                    bits 3..7 = 5-bit Bloodstream material ID (0..31).
//
//   Per-vertex waving: water (matId == 1) gets a subtle smooth multi-sine vertical
//   ripple (<= 0.03 * style[1].y blocks) attenuated near integer world block edges.
//
//   Samplers / fixed units (bound once at link time by the Java loader):
//     unit 0: u_BlockTex    unit 1: u_LightTex    unit 4: uDepth1
//     unit 5: uHdrCopy      unit 6: uShadowTex    unit 7: uNoise
// ============================================================================

// ---- Sodium 0.6.13 CompactChunkVertex attributes (ChunkShaderBindingPoints) ----
layout(location = 0) in uvec2 a_Position;       // ATTRIBUTE_POSITION
layout(location = 1) in vec4 a_Color;           // ATTRIBUTE_COLOR
layout(location = 2) in uvec2 a_TexCoord;       // ATTRIBUTE_TEXTURE
layout(location = 3) in uvec4 a_LightAndData;   // ATTRIBUTE_LIGHT_MATERIAL_INDEX

// ---- Outputs to sodium_water.fsh ----
out vec4 v_Color;            // raw vertex color (biome / glass tint)
out vec4 v_VanillaLight;     // vanilla lightmap sample = texture(u_LightTex, v_LightCoord)
out vec2 v_LightCoord;       // (blockLight / 256, skyLight / 256)
out vec2 v_TexCoord;         // block texture UV (with Sodium u_TexCoordShrink FMA)
out vec3 v_WorldRel;         // camera-relative world position (world axes)
out float v_MipBias;         // Sodium material mip bias (0.0 or -4.0)
flat out uint v_MatId;       // 5-bit Bloodstream material ID (0..31)
out float v_FragDist;        // Sodium fog distance (spherical / cylindrical)

// ---- All 6 Sodium 0.6.13 chunk shader uniforms + optional fog uniforms ----
uniform mat4 u_ModelViewMatrix;   // rotation-only modelview (camera at origin)
uniform mat4 u_ProjectionMatrix;  // chunk projection (with view bobbing)
uniform vec3 u_RegionOffset;      // region origin relative to camera
uniform vec2 u_TexCoordShrink;    // per-mip texture coordinate shrink
uniform sampler2D u_BlockTex;     // unit 0 (used in fragment stage, declared for parity)
uniform sampler2D u_LightTex;     // unit 1: vanilla lightmap
uniform int u_FogShape;           // 0 = spherical, 1 = cylindrical
uniform vec4 u_FogColor;          // fog rgb + density (alpha)
uniform float u_FogStart;
uniform float u_FogEnd;

// ---- Exact shared BloodUbo (std140, binding index 0 via glUniformBlockBinding) ----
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
// Total size = 1792 bytes (448 f32s)

// ---- Exact Sodium 0.6.13 chunk_vertex.glsl constants / unpacking ----
const uint POSITION_BITS        = 20u;
const uint POSITION_MAX_COORD   = 1u << POSITION_BITS;
const uint POSITION_MAX_VALUE   = POSITION_MAX_COORD - 1u;

const uint TEXTURE_BITS         = 15u;
const uint TEXTURE_MAX_COORD    = 1u << TEXTURE_BITS;
const uint TEXTURE_MAX_VALUE    = TEXTURE_MAX_COORD - 1u;

const float VERTEX_SCALE = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET = -8.0;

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

float _material_mip_bias(uint material) {
    // MATERIAL_USE_MIP_OFFSET = 0u
    return ((material >> 0u) & 1u) != 0u ? 0.0 : -4.0;
}

uvec3 _get_relative_chunk_coord(uint pos) {
    // Packing scheme is defined by LocalSectionIndex
    return (uvec3(pos) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
}

vec3 _get_draw_translation(uint pos) {
    return _get_relative_chunk_coord(pos) * vec3(16.0);
}

float getFragDistance(int fogShape, vec3 position) {
    // Exact Sodium fog.glsl (spherical = 0, cylindrical = 1)
    if (fogShape == 1) return max(length(position.xz), abs(position.y));
    return length(position);
}

void main() {
    // ---- Exact Sodium 0.6.13 _vert_init() ----
    vec3 vertPosition = (_deinterleave_u20x3(a_Position) * VERTEX_SCALE) + VERTEX_OFFSET;
    vec4 vertColor = a_Color;
    vec2 vertTexDiffuseCoord = _get_texcoord();
    vec2 vertTexDiffuseCoordBias = _get_texcoord_bias();
    vec2 vertTexLightCoord = vec2(a_LightAndData.xy) / vec2(256.0);
    uint materialParams = a_LightAndData[2];
    uint drawId = a_LightAndData[3];

    // ---- 5-bit Bloodstream material ID packed into Sodium's unused material bits ----
    uint matId = (materialParams >> 3u) & 31u;

    // ---- Chunk-local -> world-relative-to-camera (world axes, origin at camera) ----
    vec3 translation = u_RegionOffset + _get_draw_translation(drawId);
    vec3 position = vertPosition + translation;

    // ---- Water vertex waving: matId == 1, pack mode + waving enabled ----
    if (matId == 1u && ctrl.w > 0.5 && split.w > 0.5) {
        vec2 worldXZ = position.xz + cameraPos.xz;
        float t = cameraPos.w;
        float spd = max(style[1].x, 0.05);
        float amp = clamp(style[1].y, 0.0, 2.0);

        // Subtle smooth multi-sine vertical ripple (peak 0.03 * waterWaveAmp blocks).
        float w1 = sin(worldXZ.x * 0.55 + t * 0.90 * spd) * cos(worldXZ.y * 0.47 - t * 0.72 * spd);
        float w2 = sin((worldXZ.x + worldXZ.y) * 0.34 - t * 0.58 * spd + 1.7);
        float w3 = sin((worldXZ.x * 0.80 - worldXZ.y) * 1.05 + t * 1.12 * spd + 0.4);
        float wave = w1 * 0.52 + w2 * 0.30 + w3 * 0.18;

        // Attenuate near integer world block edges so the ripple never pokes into
        // adjacent shore blocks. (Block corners keep a small 0.35 floor so corner-only
        // vanilla water quads still receive a gentle, shore-safe displacement.)
        vec2 f = fract(worldXZ);
        vec2 edge = min(f, vec2(1.0) - f);
        float edgeDist = min(edge.x, edge.y);
        float edgeAtten = mix(0.35, 1.0, smoothstep(0.0, 0.25, edgeDist));

        // Fade the ripple far from the camera (sub-pixel stability).
        float distFade = 1.0 / (1.0 + 0.0025 * dot(position.xz, position.xz));

        position.y += wave * 0.03 * amp * edgeAtten * distFade;
    }

    // ---- Exact Sodium transforms ----
    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(position, 1.0);

    // ---- Varyings ----
    v_Color = vec4(vertColor.rgb * vertColor.a, 1.0);
    v_VanillaLight = texture(u_LightTex, vertTexLightCoord);
    v_LightCoord = vertTexLightCoord;
    v_TexCoord = (vertTexDiffuseCoordBias * u_TexCoordShrink) + vertTexDiffuseCoord;
    v_WorldRel = position;
    v_MipBias = _material_mip_bias(materialParams);
    v_MatId = matId;
    v_FragDist = getFragDistance(u_FogShape, position);
}
