#version 330 core
uniform mat4 u_ModelViewMatrix;
uniform mat4 u_ProjectionMatrix;
uniform vec3 u_RegionOffset;
uniform vec2 u_TexCoordShrink;
uniform int  u_FogShape;
uniform sampler2D u_LightTex;

layout(location = 0) in uvec2 a_Position;
layout(location = 1) in vec4  a_Color;
layout(location = 2) in uvec2 a_TexCoord;
layout(location = 3) in uvec4 a_LightAndData;

out vec3  v_Color;
out vec3  v_Light;
out vec2  v_TexCoord;
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;

const uint  POSITION_BITS      = 20u;
const uint  POSITION_MAX_COORD = 1u << POSITION_BITS;
const uint  TEXTURE_BITS       = 15u;
const uint  TEXTURE_MAX_COORD  = 1u << TEXTURE_BITS;
const uint  TEXTURE_MAX_VALUE  = TEXTURE_MAX_COORD - 1u;
const float VERTEX_SCALE       = 32.0 / float(POSITION_MAX_COORD);
const float VERTEX_OFFSET      = -8.0;
const float ALPHA_CUTOFF[4]    = float[4](0.0, 0.1, 0.1, 1.0);

void main() {
    uvec3 hi = (uvec3(a_Position.x) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    uvec3 lo = (uvec3(a_Position.y) >> uvec3(0u, 10u, 20u)) & 0x3FFu;
    vec3 vpos = (vec3((hi << 10u) | lo) * VERTEX_SCALE) + VERTEX_OFFSET;

    uint drawId = a_LightAndData[3];
    uvec3 rel = (uvec3(drawId) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u);
    vec3 pos = vpos + u_RegionOffset + (vec3(rel) * 16.0);

    uint mat = a_LightAndData[2] & 0x07u;
    uint mip = (mat >> 0u) & 1u;
    uint cut = (mat >> 1u) & 3u;

    vec2 tc = vec2(a_TexCoord & TEXTURE_MAX_VALUE) / float(TEXTURE_MAX_COORD);
    vec2 tb = mix(vec2(-1.0), vec2(1.0), bvec2(a_TexCoord >> TEXTURE_BITS));
    v_TexCoord = tc + tb * u_TexCoordShrink;
    v_Color = a_Color.rgb * a_Color.a;
    vec2 ltc = (vec2(a_LightAndData.xy) + 8.0) / 256.0;
    v_Light = texture(u_LightTex, ltc).rgb;
    v_MipBias = mip == 0u ? -4.0 : 0.0;
    v_AlphaCutoff = ALPHA_CUTOFF[cut];
    v_FragDist = (u_FogShape == 1) ? max(length(pos.xz), abs(pos.y)) : length(pos);

    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}