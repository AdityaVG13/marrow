#version 330 core
uniform sampler2D u_BlockTex;
uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;

in vec3  v_Color;
in vec3  v_Light;
in vec2  v_TexCoord;
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;

layout(location = 0) out vec4 fragColor;

void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) discard;
    vec3 col = diff.rgb * v_Color * v_Light;
    float ff = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
    col = mix(col, u_FogColor.rgb, clamp(ff, 0.0, 1.0) * u_FogColor.a);
    fragColor = vec4(col, diff.a);
}