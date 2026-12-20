#version 330 core
layout(std140) uniform BloodUbo {
mat4 gbufferModelView;mat4 gbufferModelViewInverse;mat4 gbufferProjection;mat4 gbufferProjectionInverse;
mat4 shadowModelView;mat4 shadowProjection;mat4 shadowMatrix;mat4 shadowMatrixInverse;
vec4 cameraPos;vec4 prevCameraPos;vec4 screenSize;vec4 clipPlanes;vec4 sunDirWorld;vec4 shadowLightDirWorld;
vec4 sunScreen;vec4 worldState;vec4 playerState;vec4 shadowParams;vec4 shadowParams2;vec4 ctrl;vec4 split;
vec4 trans;vec4 transRim;vec4 fx;vec4 frame[16];vec4 prevFrame[16];vec4 style[4];vec4 prevStyle[4];vec4 extra[24];
};
uniform sampler2D u_BlockTex;
uniform sampler2DShadow u_ShadowTex;
in vec4 v_Color;
in vec2 v_TexCoord;
in vec3 v_WorldRel;
in vec3 v_ShadowUV;
in vec2 v_Light;
in float v_FogFactor;
in float v_AlphaCutoff;
in float v_MipBias;
flat in uint v_MatId;
layout(location = 0) out vec4 fragColor;
const vec3 BS_LUMA = vec3(0.2126, 0.7152, 0.0722);
const float BS_EXPO = 1.90;
const float BS_TAU = 6.28318530717959;
float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 bsToLin(vec3 c) { c = clamp(c, 0.0, 1.0); return c * c; }
vec3 bsSafeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}
float ignBlue(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}
vec3 bsAces(vec3 x) {
    x = max(x, 0.0);
    return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
}
vec3 bsFinish(vec3 c, vec2 uv, float aspect, vec4 g) {
    c = sqrt(bsAces(c));
    c = clamp((c - 0.5) * clamp(g.x, 0.2, 3.0) + 0.5, 0.0, 1.0);
    float l = dot(c, BS_LUMA);
    float mx = max(c.r, max(c.g, c.b));
    float mn = min(c.r, min(c.g, c.b));
    float sn = mx > 1e-4 ? (mx - mn) / mx : 0.0;
    c = clamp(mix(vec3(l), c, max(g.y, 0.0) * (1.0 + max(g.z, 0.0) * (1.0 - sn))), 0.0, 1.0);
    vec2 vc = (uv - 0.5) * vec2(aspect * 0.62, 1.0);
    float v = clamp(length(vc) * 1.3, 0.0, 1.0);
    return clamp(c * (1.0 - max(g.w, 0.0) * smoothstep(0.28, 0.95, v)), 0.0, 1.0);
}
vec3 bsAmbSky(vec3 a) {
    float l = dot(a, BS_LUMA);
    return mix(a, vec3(l) * vec3(1.04, 1.0, 0.94), 0.56);
}
vec3 bsShadeHue(float s) {
    return mix(vec3(1.0), vec3(0.88, 0.94, 1.08), 0.55 + 0.35 * s);
}
vec3 bsTintHue(vec3 st) {
    vec3 th = st / max(max(st.r, st.g), max(st.b, 1e-3));
    th = mix(vec3(0.68, 0.74, 0.86), th, 0.45);
    return th / max(max(th.r, th.g), max(th.b, 1e-3));
}
vec3 bsFogCol(vec3 fog, vec3 skyH, float day, float rain, vec3 fogR, vec3 wRay, vec3 sunDir) {
    if (abs(worldState.w) < 0.5) {
        fog = mix(fog, fogR, clamp(rain, 0.0, 1.0) * 0.45);
        float sd = max(dot(wRay, sunDir), 0.0);
        sd *= sd; sd *= sd;
        fog = mix(fog, skyH, clamp(0.35 + 0.35 * sd * day, 0.0, 0.75));
    }
    return fog;
}
void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) discard;
    vec3 wRel = v_WorldRel;
    float dist = length(wRel);
    vec3 wRay = dist > 1e-4 ? wRel / dist : vec3(0.0, 0.0, 1.0);
    vec3 albedo = bsToLin(diff.rgb * v_Color.rgb);
    vec3 N = bsSafeNorm(cross(dFdx(wRel), dFdy(wRel)), vec3(0.0, 1.0, 0.0));
    if (v_MatId == 3u || v_MatId == 4u || v_MatId == 5u) N = normalize(mix(N, vec3(0.0, 1.0, 0.0), 0.7));
    float skyL = clamp(v_Light.y, 0.0, 1.0);
    float lightFade = smoothstep(0.35, 0.90, skyL);
    float vis = lightFade;
    if (shadowParams.w > 0.5) {
        float sampled = texture(u_ShadowTex, v_ShadowUV);
        float inb = step(0.001, v_ShadowUV.x) * step(v_ShadowUV.x, 0.999)
                  * step(0.001, v_ShadowUV.y) * step(v_ShadowUV.y, 0.999)
                  * step(0.0, v_ShadowUV.z) * step(v_ShadowUV.z, 1.0);
        float distFade = 1.0 - smoothstep(shadowParams.y * 0.85, max(shadowParams.y * 1.02, 1.0), dist);
        float worldOk = step(abs(worldState.w), 0.5) * step(0.02, skyL);
        vis = clamp(mix(lightFade, mix(lightFade, sampled, distFade), inb * worldOk), 0.0, 1.0);
    }
    bool ow = abs(worldState.w) < 0.5;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    vec3 sunDir = bsSafeNorm(sunDirWorld.xyz, Ldir);
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 sunL = bsToLin(frame[0].rgb) * (0.95 * frame[0].a) * day + bsToLin(frame[1].rgb) * (0.55 * frame[1].a) * (1.0 - day);
    vec3 direct = sunL * max(dot(N, Ldir), 0.0) * vis;
    if (v_MatId >= 2u && v_MatId <= 6u) {
        float back = max(dot(wRay, Ldir), 0.0);
        direct += sunL * (0.14 + 0.22 * back * back) * clamp(extra[4].z, 0.0, 2.0) * vis * mix(vec3(0.55, 1.0, 0.38), vec3(1.0, 0.86, 0.36), 0.35);
    }
    float sm = skyL * sqrt(skyL);
    if (!ow) sm = max(sm, 0.62);
    vec3 hH = bsShadeHue(frame[3].a);
    float ambF = 0.42 + frame[2].a * 0.35;
    vec3 hemi = mix(bsToLin(frame[3].rgb) * hH, bsAmbSky(bsToLin(frame[2].rgb)) * hH, N.y * 0.5 + 0.5) * ambF;
    vec3 ambTint = mix(vec3(1.0), bsTintHue(bsToLin(frame[12].rgb)) / max(hH, vec3(1e-3)), (1.0 - vis) * 0.45);
    vec3 ambient = hemi * ambTint * sm + vec3(0.045) * (0.55 + 0.45 * sm);
    float blkL = clamp(v_Light.x, 0.0, 1.0);
    float bl = blkL * blkL * sqrt(max(blkL, 0.0));
    float hand = playerState.w * max(0.0, 1.0 - dist / 14.0);
    hand = hand * hand * 0.85;
    vec3 torchL = bsToLin(frame[11].rgb) * (bl * 1.4 + hand * 0.9);
    float cel = style[3].x;
    if (cel > 1.5) {
        float lumD = dot(direct, vec3(0.2126, 0.7152, 0.0722));
        float newL = mix(lumD, floor(lumD * cel + 0.5) / cel, 0.65);
        direct *= newL / max(lumD, 1e-4);
    }
    albedo *= mix(1.0, 0.80, (ow ? clamp(worldState.z, 0.0, 1.0) : 0.0) * 0.9);
    bool emis = v_MatId == 7u || v_MatId == 8u || v_MatId == 9u || v_MatId == 10u || v_MatId == 26u || v_MatId == 27u || v_MatId == 28u || v_MatId == 31u;
    if (v_MatId == 11u) {
        float cmax = max(max(albedo.r, albedo.g), albedo.b);
        float cmin = min(min(albedo.r, albedo.g), albedo.b);
        emis = cmax > 1e-4 && (cmax - cmin) / cmax > 0.25;
    }
    vec3 col = albedo * (direct + ambient + torchL);
    if (emis) col += albedo * vec3(1.4 + 0.6 * clamp(frame[11].a, 0.0, 1.0));
    vec3 fogC = bsFogCol(bsToLin(frame[6].rgb), bsToLin(frame[5].rgb), day, clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, sunDir);
    col = mix(col, fogC, clamp(v_FogFactor, 0.0, 1.0));
    col = (col + vec3(0.011, 0.012, 0.014)) * max(frame[14].x, 0.0) * BS_EXPO;
    vec2 uv = gl_FragCoord.xy * screenSize.zw;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    fragColor = vec4(bsFinish(col, uv, aspect, frame[15]), 1.0);
}