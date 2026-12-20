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
uniform sampler2D u_Noise;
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
const mat2 ROT = mat2(0.80, -0.60, 0.60, 0.80);
vec3 skyReflW(vec3 rd, float day) {
    rd = bsSafeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (worldState.w < -0.5) return bsToLin(extra[0].rgb) * (0.65 + 0.35 * sat(rd.y * 0.5 + 0.5)) + bsToLin(frame[2].rgb) * 0.15;
    if (worldState.w > 0.5) return bsToLin(extra[1].rgb) * 0.8 + bsToLin(extra[3].rgb) * 0.2 + vec3(0.05, 0.03, 0.12);
    float up = max(rd.y, 0.0);
    float g = 1.0 - up;
    g *= g; g *= g;
    vec3 zen = bsToLin(frame[4].rgb) * vec3(0.97, 1.04, 1.16) * 0.94;
    vec3 hor = bsToLin(frame[5].rgb) * vec3(1.05, 1.03, 1.00) * 0.90;
    vec3 sky = mix(zen, hor, g);
    vec3 Sdir = bsSafeNorm(sunDirWorld.xyz, bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0)));
    vec3 lc = mix(bsToLin(frame[1].rgb) * (frame[1].a * 0.45), bsToLin(frame[0].rgb) * (frame[0].a * 0.95), day);
    float sd = max(dot(rd, Sdir), 0.0);
    float s2 = sd * sd; float s4 = s2 * s2; float s8 = s4 * s4; float s16 = s8 * s8;
    float s32 = s16 * s16; float s64 = s32 * s32; float s96 = s64 * s32;
    sky += lc * (s96 * 0.84 + s8 * 0.105);
    return sky * mix(0.85, 1.05, day);
}
void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) discard;
    float time = cameraPos.w;
    vec3 wRel = v_WorldRel;
    float dist = length(wRel);
    vec3 wRay = bsSafeNorm(wRel, vec3(0.0, 0.0, 1.0));
    vec3 albedo = bsToLin(diff.rgb * v_Color.rgb);
    vec3 N = bsSafeNorm(cross(dFdx(wRel), dFdy(wRel)), vec3(0.0, 1.0, 0.0));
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
    float sm = skyL * sqrt(skyL);
    if (!ow) sm = max(sm, 0.62);
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    float ambF = 0.42 + frame[2].a * 0.35;
    vec3 hH = bsShadeHue(frame[3].a);
    vec3 hemi = mix(bsToLin(frame[3].rgb) * hH, bsAmbSky(bsToLin(frame[2].rgb)) * hH, clamp(N.y, 0.0, 1.0) * 0.5 + 0.5) * ambF;
    vec3 ambTint = mix(vec3(1.0), bsTintHue(bsToLin(frame[12].rgb)) / max(hH, vec3(1e-3)), (1.0 - vis) * 0.45);
    vec3 ambient = hemi * ambTint * sm + vec3(0.045) * (0.55 + 0.45 * sm);
    float blkL = clamp(v_Light.x, 0.0, 1.0);
    vec3 torchCol = bsToLin(frame[11].rgb);
    vec3 torchL = blkL * blkL * sqrt(max(blkL, 0.0)) * torchCol * 1.4;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    vec3 lightCol = mix(bsToLin(frame[1].rgb) * (frame[1].a * 0.45), bsToLin(frame[0].rgb) * (frame[0].a * 0.95), day);
    vec3 V = -wRay;
    vec3 H = bsSafeNorm(Ldir + V, vec3(0.0, 1.0, 0.0));
    vec3 col;
    float alpha;
    if (v_MatId == 1u) {
        vec2 wp = cameraPos.xz + wRel.xz;
        float spd = max(style[1].x, 0.05);
        float amp = clamp(style[1].y, 0.0, 2.0);
        vec2 flow = vec2(time * 0.030 * spd, time * 0.020 * spd);
        vec2 cuv = wp * 0.052 + flow;
        float n1 = texture(u_Noise, cuv).g;
        float n2 = texture(u_Noise, ROT * cuv * 1.47 + vec2(0.21, 0.43)).g;
        vec2 dn = (vec2(n1, n2) - 0.5) * (0.30 + 0.16 * amp);
        vec3 Nw = normalize(vec3(dn.x, 1.0, dn.y));
        vec3 Nm = normalize(mix(N, Nw, clamp(N.y, 0.0, 1.0)));
        float NdotV = clamp(dot(Nm, V), 0.0, 1.0);
        float f = 1.0 - NdotV;
        float f2 = f * f; float f4 = f2 * f2;
        float fresnel = 0.03 + 0.97 * f4 * f;
        float F = clamp(fresnel * (0.64 + 0.48 * style[1].w), 0.025, 0.92);
        vec3 R = reflect(-V, Nm);
        R.y = abs(R.y) + 0.03;
        R = bsSafeNorm(R, vec3(0.0, 1.0, 0.0));
        vec3 refl = skyReflW(R, day) * clamp(frame[10].a * 0.6 + 0.55, 0.0, 1.2);
        refl *= mix(0.25, 1.0, skyL);
        vec3 body = mix(bsToLin(frame[10].rgb), bsToLin(frame[9].rgb), clamp(skyL * 0.26 + fresnel * 0.25, 0.0, 1.0));
        body *= ambient * 0.82 + lightCol * (0.16 + 0.30 * vis) + torchL * 0.5;
        float h = max(dot(Nm, H), 0.0);
        float h2 = h * h; float h4 = h2 * h2; float h8 = h4 * h4; float h16 = h8 * h8; float h32 = h16 * h16;
        float spec = (h32 * 1.7 + h4 * 0.12) * (0.72 + 0.28 * n2);
        vec3 specCol = lightCol * (spec * vis) * (1.2 + 0.5 * clamp(style[1].z, 0.0, 1.0));
        col = mix(body, refl, F) + specCol + body * F * 0.25;
        alpha = clamp(mix(0.30, 0.86, fresnel) * (1.22 - clamp(frame[9].a, 0.0, 1.0) * 0.55), 0.24, 0.90);
    } else if (v_MatId == 12u || v_MatId == 13u || v_MatId == 25u) {
        float NdotL = max(dot(N, Ldir), 0.0);
        float NdotV = clamp(dot(N, V), 0.0, 1.0);
        float f = 1.0 - NdotV;
        float f2 = f * f; float f4 = f2 * f2;
        float F0 = v_MatId == 12u ? 0.03 : 0.05;
        float fres = F0 + (1.0 - F0) * f4 * f;
        vec3 R = reflect(-V, N);
        R.y = abs(R.y) + 0.03;
        R = bsSafeNorm(R, vec3(0.0, 1.0, 0.0));
        vec3 refl = skyReflW(R, day);
        vec3 body;
        if (v_MatId == 12u) {
            body = albedo * (ambient * 1.05 + lightCol * (NdotL * vis * 0.85) + torchL * 0.6) + albedo * 0.12;
            body = mix(body, refl * mix(vec3(1.0), albedo, 0.35), fres * 0.65);
            alpha = clamp(0.68 + fres * 0.24 - clamp(frame[9].a, 0.0, 1.0) * 0.08, 0.55, 0.94);
        } else if (v_MatId == 13u) {
            body = albedo * (ambient + lightCol * (NdotL * vis * 0.75) + torchL * 0.6);
            body = mix(body, refl * mix(vec3(1.0), albedo, 0.62), clamp(fres * 1.1, 0.0, 0.92));
            alpha = clamp(0.16 + fres * 0.62, 0.12, 0.86);
        } else {
            body = albedo * (ambient * 1.1 + lightCol * (NdotL * vis * 0.9) + torchL * 0.6);
            body = mix(body, refl * albedo, fres * 0.45);
            alpha = clamp(0.58 + fres * 0.30, 0.45, 0.94);
        }
        float h = max(dot(N, H), 0.0);
        float h2 = h * h; float h4 = h2 * h2; float h8 = h4 * h4; float h16 = h8 * h8;
        float h32 = h16 * h16; float h64 = h32 * h32;
        body += lightCol * (h64 * h32 * 0.9 * vis);
        col = body;
    } else if (v_MatId == 14u) {
        vec2 wp = wRel.xz * 0.35 + vec2(time * 0.08, -time * 0.06);
        float p1 = texture(u_Noise, wp + vec2(0.0, time * 0.05)).g;
        float p2 = texture(u_Noise, wp * 2.1 + vec2(0.31, 0.17) + vec2(-time * 0.07, time * 0.03)).g;
        float sw = 0.5 + 0.5 * sin((wRel.x + wRel.z) * 1.7 + time * 1.3 + p1 * BS_TAU);
        vec3 purple = bsToLin(extra[3].rgb) * 0.6 + vec3(0.55, 0.12, 0.95);
        vec3 magenta = vec3(0.95, 0.25, 0.75);
        col = mix(purple, magenta, sw) * (1.2 + 0.9 * p2) + bsToLin(frame[13].rgb) * (frame[13].a * 0.6) * sw;
        alpha = 0.94;
    } else {
        float hand = playerState.w * max(0.0, 1.0 - dist / 14.0);
        hand = hand * hand * 0.85;
        col = albedo * (ambient + lightCol * (max(dot(N, Ldir), 0.0) * vis * 0.85) + torchL * 0.6 + hand * torchCol * 0.9);
        alpha = clamp(diff.a * v_Color.a, 0.0, 1.0);
    }
    float fogF = clamp(v_FogFactor, 0.0, 1.0);
    col = mix(col, bsFogCol(bsToLin(frame[6].rgb), bsToLin(frame[5].rgb), day, clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, bsSafeNorm(sunDirWorld.xyz, Ldir)), fogF);
    alpha = mix(alpha, 1.0, fogF * 0.35);
    col = (max(col, 0.0) + vec3(0.011, 0.012, 0.014)) * max(frame[14].x, 0.0) * BS_EXPO;
    vec2 uv = gl_FragCoord.xy * screenSize.zw;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    fragColor = vec4(bsFinish(col, uv, aspect, frame[15]), clamp(alpha, 0.0, 1.0));
}