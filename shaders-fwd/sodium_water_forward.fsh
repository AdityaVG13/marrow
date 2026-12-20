#version 330 core
layout(std140) uniform BloodUbo {
mat4 gbufferModelView;mat4 gbufferModelViewInverse;mat4 gbufferProjection;mat4 gbufferProjectionInverse;
mat4 shadowModelView;mat4 shadowProjection;mat4 shadowMatrix;mat4 shadowMatrixInverse;
vec4 cameraPos;vec4 prevCameraPos;vec4 screenSize;vec4 clipPlanes;vec4 sunDirWorld;vec4 shadowLightDirWorld;
vec4 sunScreen;vec4 worldState;vec4 playerState;vec4 shadowParams;vec4 shadowParams2;vec4 ctrl;vec4 split;
vec4 trans;vec4 transRim;vec4 fx;vec4 frame[16];vec4 prevFrame[16];vec4 style[4];vec4 prevStyle[4];vec4 extra[24];
};
uniform sampler2D u_BlockTex;
uniform sampler2D u_LightTex;
uniform sampler2DShadow u_ShadowTex;
uniform sampler2D u_Noise;
uniform vec4 u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int u_FogShape;
in vec4 v_Color;
in vec3 v_VanillaLight;
in vec2 v_LightCoord;
in vec2 v_TexCoord;
in vec3 v_WorldRel;
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;
in vec3 v_ShadowPos;
in float v_ShadowFactor;
in float v_FogFactor;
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
struct Look {
    vec3 sunCol; float sunI; vec3 moonCol; float moonI; vec3 ambSky; float ambBoost;
    vec3 ambGround; float shadowStr; vec3 skyZen; float starI; vec3 skyHor; float fogDens;
    vec3 fogCol; float fogStart; vec3 cloudLit; float cloudCov; vec3 cloudShad; float cloudH;
    vec3 wShallow; float wClarity; vec3 wDeep; float wReflect; vec3 torchCol; float emissive;
    vec3 shadowTint; float aoStr; vec3 aurora; float auroraI; vec4 fb; vec4 grad;
    vec4 cs; vec4 ws; vec4 ss; vec4 ms;
};
Look Lcur() {
    Look L;
    L.sunCol = bsToLin(frame[0].rgb); L.sunI = frame[0].a;
    L.moonCol = bsToLin(frame[1].rgb); L.moonI = frame[1].a;
    L.ambSky = bsToLin(frame[2].rgb); L.ambBoost = frame[2].a;
    L.ambGround = bsToLin(frame[3].rgb); L.shadowStr = frame[3].a;
    L.skyZen = bsToLin(frame[4].rgb); L.starI = frame[4].a;
    L.skyHor = bsToLin(frame[5].rgb); L.fogDens = frame[5].a;
    L.fogCol = bsToLin(frame[6].rgb); L.fogStart = frame[6].a;
    L.cloudLit = bsToLin(frame[7].rgb); L.cloudCov = frame[7].a;
    L.cloudShad = bsToLin(frame[8].rgb); L.cloudH = frame[8].a;
    L.wShallow = bsToLin(frame[9].rgb); L.wClarity = frame[9].a;
    L.wDeep = bsToLin(frame[10].rgb); L.wReflect = frame[10].a;
    L.torchCol = bsToLin(frame[11].rgb); L.emissive = frame[11].a;
    L.shadowTint = bsToLin(frame[12].rgb); L.aoStr = frame[12].a;
    L.aurora = bsToLin(frame[13].rgb); L.auroraI = frame[13].a;
    L.fb = frame[14]; L.grad = frame[15];
    L.cs = style[0]; L.ws = style[1]; L.ss = style[2]; L.ms = style[3];
    return L;
}
Look Lprev() {
    Look L;
    L.sunCol = bsToLin(prevFrame[0].rgb); L.sunI = prevFrame[0].a;
    L.moonCol = bsToLin(prevFrame[1].rgb); L.moonI = prevFrame[1].a;
    L.ambSky = bsToLin(prevFrame[2].rgb); L.ambBoost = prevFrame[2].a;
    L.ambGround = bsToLin(prevFrame[3].rgb); L.shadowStr = prevFrame[3].a;
    L.skyZen = bsToLin(prevFrame[4].rgb); L.starI = prevFrame[4].a;
    L.skyHor = bsToLin(prevFrame[5].rgb); L.fogDens = prevFrame[5].a;
    L.fogCol = bsToLin(prevFrame[6].rgb); L.fogStart = prevFrame[6].a;
    L.cloudLit = bsToLin(prevFrame[7].rgb); L.cloudCov = prevFrame[7].a;
    L.cloudShad = bsToLin(prevFrame[8].rgb); L.cloudH = prevFrame[8].a;
    L.wShallow = bsToLin(prevFrame[9].rgb); L.wClarity = prevFrame[9].a;
    L.wDeep = bsToLin(prevFrame[10].rgb); L.wReflect = prevFrame[10].a;
    L.torchCol = bsToLin(prevFrame[11].rgb); L.emissive = prevFrame[11].a;
    L.shadowTint = bsToLin(prevFrame[12].rgb); L.aoStr = prevFrame[12].a;
    L.aurora = bsToLin(prevFrame[13].rgb); L.auroraI = prevFrame[13].a;
    L.fb = prevFrame[14]; L.grad = prevFrame[15];
    L.cs = prevStyle[0]; L.ws = prevStyle[1]; L.ss = prevStyle[2]; L.ms = prevStyle[3];
    return L;
}
vec3 applyLook(Look L, vec3 scene, vec3 rimAdd, vec2 uv, float aspect) {
    vec3 c = (max(scene, 0.0) + max(rimAdd, 0.0) + vec3(0.011, 0.012, 0.014)) * max(L.fb.x, 0.0) * BS_EXPO;
    return bsFinish(c, uv, aspect, L.grad);
}
struct TransInfo { float mask; float rim; float s; float x; vec2 dir; };
TransInfo computeTrans(vec2 uv, float worldDist, float aspect, float time) {
    TransInfo ti;
    ti.mask = 1.0; ti.rim = 0.0; ti.s = 1.0; ti.x = 4.0; ti.dir = vec2(0.0, 1.0);
    if (trans.x >= 0.999) return ti;
    float p = clamp(trans.x, 0.0, 1.0);
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float rw = clamp(trans.w, 0.004, 0.5);
    vec2 rv = uv - 0.5;
    float rl = length(rv);
    vec2 radDir = rl > 1e-4 ? rv / rl : vec2(0.0, 1.0);
    float s = 0.0;
    float band = 1.0;
    vec2 dir = radDir;
    bool useFront = true;
    if (mode == 0) {
        useFront = false;
        ti.mask = step(0.5, p);
        ti.s = (p - 0.5) * 2.0;
        ti.x = ti.s / max(rw, 1e-3);
        ti.rim = exp(-ti.x * ti.x * 2.0);
        ti.dir = radDir;
    } else if (mode == 1) {
        float maxR = max(trans.z, 8.0);
        float d = sqrt(clamp(worldDist / maxR, 0.0, 1.0));
        band = rw * 1.5;
        float R = p * (1.0 + 2.0 * band) - band;
        s = d - R;
        dir = radDir;
    } else if (mode == 2) {
        float n1 = textureLod(u_Noise, uv * vec2(1.15, 0.72) + vec2(time * 0.021, -time * 0.013), 0.0).g;
        float n2 = textureLod(u_Noise, uv * vec2(2.7, 1.85) + vec2(-time * 0.031, time * 0.017), 0.0).r;
        float d = uv.x * 0.72 + (1.0 - uv.y) * 0.28 + (n1 - 0.5) * 0.46 + (n2 - 0.5) * 0.10;
        float thr = mix(-0.38, 1.38, p);
        band = rw * 0.55;
        s = d - thr;
        dir = vec2(0.932, -0.362);
    } else if (mode == 3) {
        vec2 q = (uv - 0.5) * vec2(aspect, 1.0);
        float r = length(q);
        float rMax = 0.5 * length(vec2(aspect, 1.0));
        band = rw * rMax * 0.5;
        float R = p * (rMax + 2.0 * band) - band;
        s = r - R;
        dir = r > 1e-4 ? q / r : radDir;
    } else if (mode == 4) {
        vec4 w1 = textureLod(u_Noise, uv * 2.3 + vec2(0.13, 0.57) + time * 0.006, 0.0);
        vec4 w2 = textureLod(u_Noise, uv * 5.1 + vec2(0.41, 0.19) - time * 0.004, 0.0);
        float n = sat(w1.b * 0.55 + w2.g * 0.28 + w2.b * 0.17);
        float thr = mix(-0.20, 1.20, p);
        band = rw * 0.42;
        s = n - thr;
        vec2 dd = vec2(w1.r, w1.g) - 0.5;
        float dl = length(dd);
        dir = dl > 1e-4 ? dd / dl : vec2(0.0, 1.0);
    } else {
        useFront = false;
        ti.mask = smoothstep(0.0, 1.0, p);
        ti.s = p - 0.5;
        ti.x = 4.0;
        ti.rim = 0.0;
        ti.dir = radDir;
    }
    if (useFront) {
        ti.s = s;
        ti.x = s / max(band, 1e-4);
        ti.rim = exp(-ti.x * ti.x * 1.7);
        ti.mask = 1.0 - smoothstep(-band, band, s);
        ti.dir = dir;
    }
    return ti;
}
vec3 applySplitDivider(vec3 col, vec2 uv) {
    float invW = screenSize.z > 1e-6 ? screenSize.z : 1.0;
    float px = abs(uv.x - split.x) / invW;
    float core = 1.0 - smoothstep(0.35, 1.05, px);
    float glow = exp(-px * px * 0.040);
    vec3 glowC = transRim.rgb * max(transRim.a, 0.0) + vec3(0.52, 0.84, 1.0) * 0.65;
    col = mix(col, vec3(1.0), core * 0.96);
    col += glowC * glow * (1.0 - core) * 0.42;
    return col;
}
const mat2 ROT = mat2(0.80, -0.60, 0.60, 0.80);
float computeShadowVisW(float skyLight, vec3 sc, float factor, vec3 wRel) {
    int profile = int(clamp(floor(ctrl.z + 0.5), 0.0, 4.0));
    float lightFade = smoothstep(0.35, 0.90, skyLight);
    if (profile <= 0) return lightFade;
    bool overworld = abs(worldState.w) < 0.5;
    if (shadowParams.w <= 0.5 || !overworld || skyLight <= 0.02) return lightFade;
    if (sc.x <= 0.001 || sc.x >= 0.999 || sc.y <= 0.001 || sc.y >= 0.999 || sc.z <= 0.0 || sc.z >= 1.0) return lightFade;
    float biasZ = 0.00045 * factor * factor + 0.00025;
    float refZ = sc.z - biasZ - shadowParams2.y * 0.0009;
    float distFade = 1.0 - smoothstep(shadowParams.y * 0.85, max(shadowParams.y * 1.02, 1.0), length(wRel));
    float vis;
    if (profile <= 1) {
        vis = texture(u_ShadowTex, vec3(sc.xy, refZ));
    } else {
        int taps = profile <= 2 ? 2 : 4;
        float radius = (0.9 + 0.08 * float(taps)) * (factor / max(shadowParams.x, 1.0));
        float ang = ignBlue(gl_FragCoord.xy) * BS_TAU;
        float ca = cos(ang);
        float sa = sin(ang);
        vis = 0.0;
        for (int i = 0; i < 4; i++) {
            if (i >= taps) break;
            float r = sqrt((float(i) + 0.5) / float(taps));
            float th = float(i) * 2.39996323;
            vec2 disk = vec2(cos(th), sin(th)) * r;
            disk = vec2(disk.x * ca - disk.y * sa, disk.x * sa + disk.y * ca);
            vis += texture(u_ShadowTex, vec3(sc.xy + disk * radius, refZ));
        }
        vis /= float(taps);
    }
    return clamp(mix(lightFade, vis, distFade), 0.0, 1.0);
}
vec3 evalSkyReflLook(Look L, vec3 rd, float time) {
    rd = bsSafeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (worldState.w < -0.5) {
        return bsToLin(extra[0].rgb) * (0.65 + 0.35 * sat(rd.y * 0.5 + 0.5)) + L.ambSky * 0.15;
    }
    if (worldState.w > 0.5) {
        return bsToLin(extra[1].rgb) * 0.8 + bsToLin(extra[3].rgb) * 0.2 + vec3(0.05, 0.03, 0.12);
    }
    float up = max(rd.y, 0.0);
    float g = 1.0 - up;
    g *= g; g *= g;
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 zen = L.skyZen * vec3(0.97, 1.04, 1.16) * 0.94;
    vec3 hor = L.skyHor * vec3(1.05, 1.03, 1.00) * 0.90;
    vec3 sky = mix(zen, hor, g);
    vec3 Sdir = bsSafeNorm(sunDirWorld.xyz, bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0)));
    vec3 lightCol = mix(L.moonCol * (L.moonI * 0.45), L.sunCol * (L.sunI * 0.95), day);
    float sdot = max(dot(rd, Sdir), 0.0);
    float s2 = sdot * sdot; float s4 = s2 * s2; float s8 = s4 * s4; float s16 = s8 * s8;
    float s32 = s16 * s16; float s64 = s32 * s32; float s96 = s64 * s32;
    sky += lightCol * (s96 * 0.84 + s8 * 0.105);
    return sky * mix(0.85, 1.05, day);
}
vec4 shadeWaterL(Look L, vec3 Ngeom, vec2 lc, vec3 wRel, vec3 wRay, float shadowVis, float time, float fogF) {
    float blockLight = clamp(lc.x, 0.0, 1.0);
    float skyLight = clamp(lc.y, 0.0, 1.0);
    bool overworld = abs(worldState.w) < 0.5;
    vec3 V = -wRay;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 lightCol = mix(L.moonCol * (L.moonI * 0.45), L.sunCol * (L.sunI * 0.95), day);
    float sm0 = clamp(skyLight, 0.0, 1.0);
    float skyMask = sm0 * sqrt(sm0);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hHue = bsShadeHue(L.shadowStr);
    vec3 tintH = bsTintHue(L.shadowTint);
    vec3 ambSky = bsAmbSky(L.ambSky);
    vec3 hemi = mix(L.ambGround, ambSky, clamp(Ngeom.y, 0.0, 1.0) * 0.5 + 0.5);
    vec3 ambient = hemi * mix(hHue, tintH, (1.0 - shadowVis) * 0.45) * skyMask * (0.42 + L.ambBoost * 0.35)
                 + vec3(0.045) * (0.55 + 0.45 * skyMask);
    vec3 torchL = blockLight * blockLight * sqrt(max(blockLight, 0.0)) * L.torchCol * 1.4;
    vec2 wp = cameraPos.xz + wRel.xz;
    float spd = max(L.ws.x, 0.05);
    float amp = clamp(L.ws.y, 0.0, 2.0);
    vec2 flow = vec2(time * 0.030 * spd, time * 0.020 * spd);
    vec2 cuv = wp * 0.052 + flow;
    float n1 = texture(u_Noise, cuv).g;
    float n2 = texture(u_Noise, ROT * cuv * 1.47 + vec2(0.21, 0.43)).g;
    vec2 dn = (vec2(n1, n2) - 0.5) * (0.30 + 0.16 * amp);
    vec3 Nw = normalize(vec3(dn.x, 1.0, dn.y));
    vec3 N = normalize(mix(Ngeom, Nw, clamp(Ngeom.y, 0.0, 1.0)));
    float NdotV = clamp(dot(N, V), 0.0, 1.0);
    float f = 1.0 - NdotV;
    float f2 = f * f; float f4 = f2 * f2;
    float fresnel = 0.03 + 0.97 * f4 * f;
    float F = clamp(fresnel * (0.64 + 0.48 * clamp(L.ws.w, 0.0, 1.0)), 0.025, 0.92);
    vec3 R = reflect(-V, N);
    R.y = abs(R.y) + 0.03;
    R = bsSafeNorm(R, vec3(0.0, 1.0, 0.0));
    vec3 refl = evalSkyReflLook(L, R, time) * clamp(L.wReflect * 0.6 + 0.55, 0.0, 1.2);
    refl *= mix(0.25, 1.0, skyLight);
    vec3 body = mix(L.wDeep, L.wShallow, clamp(skyLight * 0.26 + fresnel * 0.25, 0.0, 1.0));
    body *= ambient * 0.82 + lightCol * (0.16 + 0.30 * shadowVis) + torchL * 0.5;
    vec3 H = bsSafeNorm(Ldir + V, vec3(0.0, 1.0, 0.0));
    float h = max(dot(N, H), 0.0);
    float h2 = h * h; float h4 = h2 * h2; float h8 = h4 * h4; float h16 = h8 * h8; float h32 = h16 * h16;
    float spec = (h32 * 1.7 + h4 * 0.12) * (0.72 + 0.28 * n2);
    vec3 specCol = lightCol * (spec * shadowVis) * (1.2 + 0.5 * clamp(L.ws.z, 0.0, 1.0));
    vec3 col = mix(body, refl, F) + specCol + body * F * 0.25;
    vec3 fogCol = bsFogCol(L.fogCol, L.skyHor, day, clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, bsSafeNorm(sunDirWorld.xyz, Ldir));
    col = mix(col, fogCol, clamp(fogF, 0.0, 1.0));
    float clarity = clamp(L.wClarity, 0.0, 1.0);
    float alpha = clamp(mix(0.30, 0.86, fresnel) * (1.22 - clarity * 0.55), 0.24, 0.90);
    alpha = mix(alpha, 1.0, clamp(fogF, 0.0, 1.0) * 0.35);
    return vec4(max(col, vec3(0.0)), alpha);
}
vec4 shadeDielectric(Look L, uint matId, vec3 albedo, vec3 N, vec2 lc, vec3 wRel, vec3 wRay, float shadowVis, float time, float fogF) {
    float blockLight = clamp(lc.x, 0.0, 1.0);
    float skyLight = clamp(lc.y, 0.0, 1.0);
    bool overworld = abs(worldState.w) < 0.5;
    vec3 V = -wRay;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 lightCol = mix(L.moonCol * (L.moonI * 0.45), L.sunCol * (L.sunI * 0.95), day);
    float sm0 = clamp(skyLight, 0.0, 1.0);
    float skyMask = sm0 * sqrt(sm0);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hHue = bsShadeHue(L.shadowStr);
    vec3 tintH = bsTintHue(L.shadowTint);
    vec3 ambSky = bsAmbSky(L.ambSky);
    vec3 hemi = mix(L.ambGround, ambSky, N.y * 0.5 + 0.5);
    vec3 ambient = hemi * mix(hHue, tintH, (1.0 - shadowVis) * 0.45) * skyMask * (0.42 + L.ambBoost * 0.35)
                 + vec3(0.045) * (0.55 + 0.45 * skyMask);
    vec3 torchL = blockLight * blockLight * sqrt(max(blockLight, 0.0)) * L.torchCol * 1.4;
    float NdotL = max(dot(N, Ldir), 0.0);
    float NdotV = clamp(dot(N, V), 0.0, 1.0);
    float f = 1.0 - NdotV;
    float f2 = f * f; float f4 = f2 * f2;
    float F0 = matId == 12u ? 0.03 : 0.05;
    float fres = F0 + (1.0 - F0) * f4 * f;
    vec3 R = reflect(-V, N);
    R.y = abs(R.y) + 0.03;
    R = bsSafeNorm(R, vec3(0.0, 1.0, 0.0));
    vec3 refl = evalSkyReflLook(L, R, time);
    vec3 body;
    float alpha;
    float cl = clamp(L.wClarity, 0.0, 1.0);
    if (matId == 12u) {
        body = albedo * (ambient * 1.05 + lightCol * (NdotL * shadowVis * 0.85) + torchL * 0.6) + albedo * 0.12;
        body = mix(body, refl * mix(vec3(1.0), albedo, 0.35), fres * 0.65);
        alpha = clamp(0.68 + fres * 0.24 - cl * 0.08, 0.55, 0.94);
    } else if (matId == 13u) {
        body = albedo * (ambient + lightCol * (NdotL * shadowVis * 0.75) + torchL * 0.6);
        body = mix(body, refl * mix(vec3(1.0), albedo, 0.62), clamp(fres * 1.1, 0.0, 0.92));
        alpha = clamp(0.16 + fres * 0.62, 0.12, 0.86);
    } else {
        body = albedo * (ambient * 1.1 + lightCol * (NdotL * shadowVis * 0.9) + torchL * 0.6);
        body = mix(body, refl * albedo, fres * 0.45);
        alpha = clamp(0.58 + fres * 0.30, 0.45, 0.94);
    }
    vec3 H = bsSafeNorm(Ldir + V, vec3(0.0, 1.0, 0.0));
    float h = max(dot(N, H), 0.0);
    float h2 = h * h; float h4 = h2 * h2; float h8 = h4 * h4; float h16 = h8 * h8;
    float h32 = h16 * h16; float h64 = h32 * h32;
    body += lightCol * (h64 * h32 * 0.9 * shadowVis);
    vec3 fogCol = bsFogCol(L.fogCol, L.skyHor, day, clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, bsSafeNorm(sunDirWorld.xyz, Ldir));
    body = mix(body, fogCol, clamp(fogF, 0.0, 1.0));
    alpha = mix(alpha, 1.0, clamp(fogF, 0.0, 1.0) * 0.35);
    return vec4(max(body, vec3(0.0)), alpha);
}
vec4 shadePortal(Look L, vec3 wRel, vec3 wRay, float time, float fogF) {
    vec2 wp = wRel.xz * 0.35 + vec2(time * 0.08, -time * 0.06);
    float n1 = texture(u_Noise, wp + vec2(0.0, time * 0.05)).g;
    float n2 = texture(u_Noise, wp * 2.1 + vec2(0.31, 0.17) + vec2(-time * 0.07, time * 0.03)).g;
    float sw = 0.5 + 0.5 * sin((wRel.x + wRel.z) * 1.7 + time * 1.3 + n1 * BS_TAU);
    vec3 purple = bsToLin(extra[3].rgb) * 0.6 + vec3(0.55, 0.12, 0.95);
    vec3 magenta = vec3(0.95, 0.25, 0.75);
    vec3 col = mix(purple, magenta, sw) * (1.2 + 0.9 * n2);
    col += L.aurora * (L.auroraI * 0.6) * sw;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    vec3 fogCol = bsFogCol(L.fogCol, L.skyHor, clamp(shadowLightDirWorld.w, 0.0, 1.0), clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, bsSafeNorm(sunDirWorld.xyz, Ldir));
    col = mix(col, fogCol, clamp(fogF, 0.0, 1.0));
    return vec4(max(col, vec3(0.0)), 0.94);
}
vec4 shadeOtherL(Look L, vec3 albedo, vec3 N, vec2 lc, vec3 wRel, vec3 wRay, float shadowVis, float texA, float vertA, float fogF) {
    float blockLight = clamp(lc.x, 0.0, 1.0);
    float skyLight = clamp(lc.y, 0.0, 1.0);
    bool overworld = abs(worldState.w) < 0.5;
    vec3 Ldir = bsSafeNorm(shadowLightDirWorld.xyz, vec3(0.0, 1.0, 0.0));
    float day = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 lightCol = mix(L.moonCol * (L.moonI * 0.45), L.sunCol * (L.sunI * 0.95), day);
    float sm0 = clamp(skyLight, 0.0, 1.0);
    float skyMask = sm0 * sqrt(sm0);
    if (!overworld) skyMask = max(skyMask, 0.62);
    vec3 hHue = bsShadeHue(L.shadowStr);
    vec3 tintH = bsTintHue(L.shadowTint);
    vec3 ambSky = bsAmbSky(L.ambSky);
    vec3 hemi = mix(L.ambGround, ambSky, N.y * 0.5 + 0.5);
    vec3 ambient = hemi * mix(hHue, tintH, (1.0 - shadowVis) * 0.45) * skyMask * (0.42 + L.ambBoost * 0.35)
                 + vec3(0.045) * (0.55 + 0.45 * skyMask);
    vec3 torchL = blockLight * blockLight * sqrt(max(blockLight, 0.0)) * L.torchCol * 1.4;
    float NdotL = max(dot(N, Ldir), 0.0);
    float dist = length(wRel);
    float handBl = playerState.w * max(0.0, 1.0 - dist / 14.0);
    handBl = handBl * handBl * 0.85;
    vec3 col = albedo * (ambient + lightCol * (NdotL * shadowVis * 0.85) + torchL * 0.6 + handBl * L.torchCol * 0.9);
    vec3 fogCol = bsFogCol(L.fogCol, L.skyHor, day, clamp(worldState.y, 0.0, 1.0), bsToLin(extra[5].rgb), wRay, bsSafeNorm(sunDirWorld.xyz, Ldir));
    col = mix(col, fogCol, clamp(fogF, 0.0, 1.0));
    float alpha = clamp(texA * vertA, 0.0, 1.0);
    alpha = mix(alpha, 1.0, clamp(fogF, 0.0, 1.0) * 0.35);
    return vec4(max(col, vec3(0.0)), alpha);
}
vec4 shadeTranslucent(Look L, uint matId, vec3 albedo, vec3 N, vec2 lc, vec3 wRel, vec3 wRay, float shadowVis, float time, float fogF, float texA, float vertA) {
    if (matId == 1u) return shadeWaterL(L, N, lc, wRel, wRay, shadowVis, time, fogF);
    if (matId == 12u || matId == 13u || matId == 25u) return shadeDielectric(L, matId, albedo, N, lc, wRel, wRay, shadowVis, time, fogF);
    if (matId == 14u) return shadePortal(L, wRel, wRay, time, fogF);
    return shadeOtherL(L, albedo, N, lc, wRel, wRay, shadowVis, texA, vertA, fogF);
}
void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) discard;
    if (ctrl.w < 0.5) {
        float ff = 0.0;
        if (v_FragDist >= u_FogEnd) ff = 1.0;
        else if (v_FragDist > u_FogStart) ff = smoothstep(u_FogStart, u_FogEnd, v_FragDist);
        fragColor = vec4(mix(diff.rgb * v_Color.rgb * v_VanillaLight, u_FogColor.rgb, ff), diff.a * v_Color.a);
        return;
    }
    float time = cameraPos.w;
    vec3 wRel = v_WorldRel;
    float dist = length(wRel);
    vec3 wRay = dist > 1e-4 ? wRel / dist : vec3(0.0, 0.0, 1.0);
    vec3 albedo = bsToLin(diff.rgb * v_Color.rgb);
    vec3 N = bsSafeNorm(cross(dFdx(wRel), dFdy(wRel)), vec3(0.0, 1.0, 0.0));
    float skyLight = clamp(v_LightCoord.y, 0.0, 1.0);
    float shadowVis = computeShadowVisW(skyLight, v_ShadowPos, v_ShadowFactor, wRel);
    vec2 uv = gl_FragCoord.xy * screenSize.zw;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    float fogF = clamp(v_FogFactor, 0.0, 1.0);
    vec3 col;
    float alpha;
    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    if (!transActive && !splitActive) {
        Look L = Lcur();
        vec4 wc = shadeTranslucent(L, v_MatId, albedo, N, v_LightCoord, wRel, wRay, shadowVis, time, fogF, diff.a, v_Color.a);
        col = applyLook(L, wc.rgb, vec3(0.0), uv, aspect);
        alpha = wc.a;
    } else if (transActive) {
        TransInfo ti = computeTrans(uv, dist, aspect, time);
        Look LA = Lprev();
        Look LB = Lcur();
        vec3 rimAdd = transRim.rgb * (ti.rim * max(transRim.a, 0.0) * 0.80);
        vec4 wA = shadeTranslucent(LA, v_MatId, albedo, N, v_LightCoord, wRel, wRay, shadowVis, time, fogF, diff.a, v_Color.a);
        vec4 wB = shadeTranslucent(LB, v_MatId, albedo, N, v_LightCoord, wRel, wRay, shadowVis, time, fogF, diff.a, v_Color.a);
        col = mix(applyLook(LA, wA.rgb, rimAdd, uv, aspect), applyLook(LB, wB.rgb, rimAdd, uv, aspect), sat(ti.mask));
        alpha = mix(wA.a, wB.a, sat(ti.mask));
    } else {
        bool left = uv.x < split.x;
        Look L = left ? Lprev() : Lcur();
        vec4 wc = shadeTranslucent(L, v_MatId, albedo, N, v_LightCoord, wRel, wRay, shadowVis, time, fogF, diff.a, v_Color.a);
        col = applyLook(L, wc.rgb, vec3(0.0), uv, aspect);
        col = applySplitDivider(col, uv);
        alpha = wc.a;
    }
    fragColor = vec4(col, clamp(alpha, 0.0, 1.0));
}