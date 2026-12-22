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
float bsWindStrength() {
    return 0.72 + 0.42 * clamp(worldState.y, 0.0, 1.0);
}
void bsApplyWaving(inout vec3 pos, inout vec3 worldPos, uint matId, float texBiasY) {
    float t = cameraPos.w;
    float strength = bsWindStrength();
    float phase = dot(worldPos.xz, vec2(0.31, 0.23)) + worldPos.y * 0.17;
    float gust = 0.65 + 0.35 * sin(t * 0.41 + phase * 0.37);
    float sA = sin(t * 1.55 + phase);
    float sB = sin(t * 2.40 + phase * 1.63 + 1.10);
    float sC = sin(t * 0.95 + phase * 0.71 + 2.30);
    float spriteTop = clamp((texBiasY + 1.0) * 0.5, 0.0, 1.0);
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
        float amp = 0.064 * (0.85 + 0.15 * gust) * spriteTop;
        wave.x = (sin(t * 1.05 + phase * 0.8) * 0.70 + sB * 0.30) * amp;
        wave.z = (cos(t * 0.90 + phase * 0.7) * 0.65 + sC * 0.35) * amp;
        wave.y = sin(t * 1.25 + phase * 1.1 + 0.4) * 0.020 * spriteTop;
    }
    pos += wave;
    worldPos += wave;
}
float bsFogFactor(vec3 pos, vec3 worldPos) {
    float distW = length(pos);
    float fogStartW = max(frame[6].a * 64.0, 24.0);
    float heightMul = 1.0 + clamp(style[2].z, 0.0, 1.0) * 0.5 * exp(-max(worldPos.y - 64.0, 0.0) * 0.02);
    return 1.0 - exp(-max(distW - fogStartW, 0.0) * max(frame[5].a * 0.38, 0.0) * 0.012 * heightMul);
}
uvec3 di(uvec2 d) {
    uvec3 hi = (uvec3(d.x) >> uvec3(0u, 10u, 20u)) & 1023u;
    uvec3 lo = (uvec3(d.y) >> uvec3(0u, 10u, 20u)) & 1023u;
    return (hi << 10u) | lo;
}
void main() {
    uint matId = (a_LightAndData.z >> 3u) & 31u;
    v_MatId = matId;
    vec3 pos = di(a_Position) * (32.0 / 1048576.0) - 8.0 + u_RegionOffset
             + vec3((uvec3(a_LightAndData.w) >> uvec3(5u, 0u, 2u)) & uvec3(7u, 3u, 7u)) * 16.0;
    vec3 worldPos = pos + cameraPos.xyz;
    vec2 td = vec2(a_TexCoord & 32767u) / 32768.0;
    vec2 tb = mix(vec2(-1.0), vec2(1.0), bvec2(a_TexCoord >> 15u));
    if (ctrl.w > 0.5 && split.w > 0.5) bsApplyWaving(pos, worldPos, matId, tb.y);
    v_Color = vec4(a_Color.rgb * a_Color.a, 1.0);
    vec2 lc = vec2(a_LightAndData.xy);
    if (ctrl.w > 0.5) {
        v_VanillaLight = vec3(1.0);
        v_LightCoord = clamp((lc - 8.0) / 240.0, 0.0, 1.0);
    } else {
        vec2 tl = lc / 256.0;
        v_VanillaLight = texture(u_LightTex, tl).rgb;
        v_LightCoord = clamp((lc - 8.0) / 240.0, 0.0, 1.0);
    }
    v_TexCoord = (tb * u_TexCoordShrink) + td;
    v_WorldRel = pos;
    v_MipBias = ((a_LightAndData.z & 1u) != 0u) ? 0.0 : -4.0;
    v_AlphaCutoff = ALPHA_CUTOFF[int((a_LightAndData.z >> 1u) & 3u)];
    v_FragDist = u_FogShape == 1 ? max(length(pos.xz), abs(pos.y)) : length(pos);
    vec3 sc = (shadowMatrix * vec4(pos, 1.0)).xyz;
    float factor = mix(1.0, length(sc.xy), shadowParams2.x);
    sc.xy = bsDistortShadow(sc.xy, shadowParams2.x);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    v_ShadowPos = sc;
    v_ShadowFactor = factor;
    v_FogFactor = bsFogFactor(pos, worldPos);
    gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(pos, 1.0);
}