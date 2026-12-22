#version 330 core
layout(std140) uniform BloodUbo {
mat4 gbufferModelView;mat4 gbufferModelViewInverse;mat4 gbufferProjection;mat4 gbufferProjectionInverse;
mat4 shadowModelView;mat4 shadowProjection;mat4 shadowMatrix;mat4 shadowMatrixInverse;
vec4 cameraPos;vec4 prevCameraPos;vec4 screenSize;vec4 clipPlanes;vec4 sunDirWorld;vec4 shadowLightDirWorld;
vec4 sunScreen;vec4 worldState;vec4 playerState;vec4 shadowParams;vec4 shadowParams2;vec4 ctrl;vec4 split;
vec4 trans;vec4 transRim;vec4 fx;vec4 frame[16];vec4 prevFrame[16];vec4 style[4];vec4 prevStyle[4];vec4 extra[24];
};
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}
uniform sampler2D u_BlockTex;
uniform sampler2D u_LightTex;
uniform vec2 u_TexCoordShrink;
uniform vec3 u_RegionOffset;
uniform mat4 u_ModelViewMatrix;
uniform mat4 u_ProjectionMatrix;
uniform vec4 u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int u_FogShape;
layout(location=0) in uvec2 a_Position;
layout(location=1) in vec4 a_Color;
layout(location=2) in uvec2 a_TexCoord;
layout(location=3) in uvec4 a_LightAndData;
out vec4 v_Color;
out vec3 v_VanillaLight;
out vec2 v_LightCoord;
out vec2 v_TexCoord;
out vec3 v_WorldRel;
out float v_MipBias;
out float v_AlphaCutoff;
out float v_FragDist;
out vec3 v_ShadowPos;
out float v_ShadowFactor;
out float v_FogFactor;
flat out uint v_MatId;
const float ALPHA_CUTOFF[4] = float[4](0.0, 0.1, 0.1, 1.0);
float bsFogFactor(vec3 pos, vec3 worldPos) {
    float distW = length(pos);
    float fogStartW = max(frame[6].a * 64.0, 24.0);
    float heightMul = 1.0 + clamp(style[2].z, 0.0, 1.0) * 0.5 * exp(-max(worldPos.y - 64.0, 0.0) * 0.02);
    return 1.0 - exp(-max(distW - fogStartW, 0.0) * max(frame[5].a * 0.38, 0.0) * 0.012 * heightMul);
}
uvec3 di2(uvec2 d) {
    uvec3 hi = (uvec3(d.x) >> uvec3(0u, 10u, 20u)) & 1023u;
    uvec3 lo = (uvec3(d.y) >> uvec3(0u, 10u, 20u)) & 1023u;
    return (hi << 10u) | lo;
}
void main() {
    vec3 vertPosition = di2(a_Position) * (32.0 / 1048576.0) - 8.0;
    uint matId = (a_LightAndData.z >> 3u) & 31u;
    vec3 position = vertPosition + u_RegionOffset
        + vec3((uvec3(a_LightAndData.w) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u)) * 16.0;
    vec2 td = vec2(a_TexCoord & 32767u) / 32768.0;
    vec2 tb = mix(vec2(-1.0), vec2(1.0), bvec2(a_TexCoord >> 15u));
    if (matId == 1u && ctrl.w > 0.5 && split.w > 0.5) {
        vec2 worldXZ = position.xz + cameraPos.xz;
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
        float distFade = 1.0 / (1.0 + 0.0025 * dot(position.xz, position.xz));
        position.y += wave * 0.03 * amp * edgeAtten * distFade;
    }
    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(position, 1.0);
    v_Color = vec4(a_Color.rgb * a_Color.a, 1.0);
    v_MatId = matId;
    v_WorldRel = position;
    v_TexCoord = (tb * u_TexCoordShrink) + td;
    vec2 lc = vec2(a_LightAndData.xy);
    if (ctrl.w > 0.5) {
        v_VanillaLight = vec3(1.0);
        v_LightCoord = clamp((lc - 8.0) / 240.0, 0.0, 1.0);
    } else {
        vec2 tl = lc / 256.0;
        v_VanillaLight = texture(u_LightTex, tl).rgb;
        v_LightCoord = clamp((lc - 8.0) / 240.0, 0.0, 1.0);
    }
    v_MipBias = ((a_LightAndData.z & 1u) != 0u) ? 0.0 : -4.0;
    v_AlphaCutoff = ALPHA_CUTOFF[int((a_LightAndData.z >> 1u) & 3u)];
    v_FragDist = u_FogShape == 1 ? max(length(position.xz), abs(position.y)) : length(position);
    vec3 sc = (shadowMatrix * vec4(position, 1.0)).xyz;
    float factor = mix(1.0, length(sc.xy), shadowParams2.x);
    sc.xy = bsDistortShadow(sc.xy, shadowParams2.x);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    v_ShadowPos = sc;
    v_ShadowFactor = factor;
    v_FogFactor = bsFogFactor(position, position + cameraPos.xyz);
}