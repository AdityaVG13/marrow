#version 410 core
layout(std140) uniform BloodUbo {
mat4 gbufferModelView;mat4 gbufferModelViewInverse;mat4 gbufferProjection;mat4 gbufferProjectionInverse;
mat4 shadowModelView;mat4 shadowProjection;mat4 shadowMatrix;mat4 shadowMatrixInverse;
vec4 cameraPos;vec4 prevCameraPos;vec4 screenSize;vec4 clipPlanes;vec4 sunDirWorld;vec4 shadowLightDirWorld;
vec4 sunScreen;vec4 worldState;vec4 playerState;vec4 shadowParams;vec4 shadowParams2;vec4 ctrl;vec4 split;
vec4 trans;vec4 transRim;vec4 fx;vec4 frame[16];vec4 prevFrame[16];vec4 style[4];vec4 prevStyle[4];vec4 extra[24];
};
uniform sampler2D u_Noise;
in vec2 vUv;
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
float cloudField(vec2 p) {
    float n1 = texture(u_Noise, p * 0.14).g;
    float n2 = texture(u_Noise, ROT * p * 0.31 + vec2(0.37, 0.71)).g;
    return n1 * 0.68 + n2 * 0.32;
}
vec3 starLayer(vec3 rd, float time, float density, float prob, float size) {
    vec3 ar = abs(rd);
    vec2 sp;
    float face;
    if (ar.x >= ar.y && ar.x >= ar.z) { sp = rd.yz / max(ar.x, 1e-4); face = 0.0; }
    else if (ar.z >= ar.y) { sp = rd.xy / max(ar.z, 1e-4); face = 1.0; }
    else { sp = rd.xz / max(ar.y, 1e-4); face = 2.0; }
    vec2 sp2 = sp * density + vec2(face * 37.7, face * 11.3);
    vec2 cell = floor(sp2);
    vec2 f = sp2 - cell - 0.5;
    ivec2 ci = ivec2(mod(cell, 256.0));
    vec4 r1 = texelFetch(u_Noise, ci, 0);
    float exists = step(1.0 - prob, r1.g);
    vec2 off = (vec2(r1.r, r1.a) - 0.5) * 0.70;
    float s = smoothstep(size, 0.0, length(f - off));
    s *= s;
    float tw = 0.58 + 0.42 * sin(time * (1.2 + r1.r * 3.4) + r1.b * 43.0);
    vec3 tint = mix(vec3(0.72, 0.84, 1.0), vec3(1.0, 0.88, 0.72), step(0.72, r1.b));
    return tint * (exists * s * tw * (0.35 + 0.75 * r1.g));
}
vec3 auroraCurtain(Look L, vec3 rd, float time) {
    float up = max(rd.y, 0.01);
    vec2 ap = rd.xz / (up + 0.14) * 0.60;
    float drift = time * 0.032;
    float n1 = textureLod(u_Noise, ap * vec2(0.20, 0.12) + vec2(drift, 0.0), 0.0).g;
    float n2 = textureLod(u_Noise, ap * vec2(0.41, 0.26) + vec2(-drift * 0.6, 0.37), 0.0).g;
    float wob = sin(ap.y * 1.7 + time * 0.16 + n1 * 4.2);
    float w = ap.x * 2.5 + n1 * 5.8 + wob * 0.55;
    float b1 = sat(sin(w + time * 0.11));
    b1 = b1 * b1; b1 *= b1; b1 *= b1;
    float b2 = sat(sin(w * 1.70 + 2.1 + n2 * 2.8 - time * 0.07));
    b2 *= b2; b2 *= b2; b2 *= b2;
    float b3 = sat(sin(w * 0.62 - 1.3 + n1 * 3.4 + time * 0.05));
    b3 *= b3; b3 *= b3;
    float curtain = b1 + b2 * 0.72 + b3 * 0.40;
    float vert = smoothstep(0.035, 0.16, rd.y) * exp(-max(rd.y - 0.24, 0.0) * 4.8);
    float streak = textureLod(u_Noise, vec2(ap.x * 0.33 + n2 * 0.28, up * 0.24 + time * 0.018), 0.0).g;
    float streak2 = textureLod(u_Noise, vec2(ap.x * 0.82 + n1 * 0.22, up * 0.61 - time * 0.013), 0.0).g;
    float rays = 0.38 + 0.92 * streak + 0.34 * streak2;
    vec3 aB = bsToLin(extra[3].rgb);
    aB = mix(L.aurora, aB, 0.55);
    float mixer = sat(sin(w * 0.63 + n2 * 3.1) * 0.5 + 0.5 + (rd.y - 0.18) * 1.25);
    vec3 c = mix(L.aurora, aB, mixer);
    float shimmer = 0.82 + 0.18 * sin(time * 1.9 + w * 2.3 + n1 * 9.0);
    return c * min(curtain, 1.75) * vert * rays * shimmer * 2.0;
}
vec4 cloudsOverworld(Look L, vec3 rd, float time, vec3 gLightDir, vec3 gSunDir, float camY) {
    int style = int(clamp(floor(L.cs.x + 0.5), 0.0, 4.0));
    if (style <= 0) return vec4(0.0);
    float hf = smoothstep(0.02, 0.20, rd.y);
    if (hf < 0.002) return vec4(0.0);
    float cov = sat(L.cloudCov);
    float dens = sat(L.cs.z);
    float soft = sat(L.cs.w);
    float spd = L.cs.y;
    vec2 base = (rd.xz / max(rd.y, 0.08)) * (L.cloudH / 256.0);
    vec2 wind = vec2(time * spd * 0.008, time * spd * 0.003);
    vec2 cuv = base * 2.2 + wind;
    float fdot = sat(dot(rd, gLightDir));
    float fdot2 = fdot * fdot; float fdot4 = fdot2 * fdot2; float fdot8 = fdot4 * fdot4;
    float dayUp = smoothstep(-0.10, 0.06, gSunDir.y);
    vec2 sunH = normalize(gLightDir.xz + vec2(1e-4, 2e-4));
    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    float sunAz = dot(rdH, sunH) * 0.5 + 0.5;
    float sunAz2 = sunAz * sunAz;
    float sunSide = sat(sunAz2 * sunAz2 + 0.12 * sunAz2);
    vec3 sunRad = L.sunCol * L.sunI;
    vec3 litC = L.cloudLit * 1.28;
    vec3 shdC = mix(L.cloudShad, L.cloudLit, 0.42) * 0.86;
    vec3 warmUnder = sunRad * vec3(1.10, 0.82, 0.52) * (0.14 + 0.34 * sunSide) * dayUp;
    vec3 silver = sunRad * 0.50 + litC * 0.25 + vec3(0.95, 0.93, 0.90) * 0.05;
    vec3 outCol = vec3(0.0);
    float outA = 0.0;
    if (style == 1) {
        vec2 q = floor(cuv * 2.2) / 2.2;
        float d = cloudField(q);
        float thr = 0.78 - cov * 0.34;
        float w = 0.05 + soft * 0.09;
        float pres = smoothstep(thr, thr + w, d);
        float lit = sat(0.42 + (d - thr) * 1.6 + 0.18 * fdot);
        vec3 c = mix(shdC, litC, lit);
        c += warmUnder * (1.0 - lit) * 0.22;
        c += silver * fdot8 * 0.20;
        outCol = c;
        outA = pres * mix(0.84, 0.98, dens);
    } else if (style == 2) {
        float d = cloudField(cuv);
        float pres = smoothstep(cov, cov + 0.38, d);
        float lit = sat(0.35 + d * 0.85 + fdot2 * 0.24 + sunSide * 0.12);
        vec3 c = mix(shdC, litC, lit);
        c += warmUnder * (1.0 - lit) * pres * 0.35;
        c += silver * fdot4 * pres * 0.40;
        outCol = c;
        outA = sat(pres * 0.94) * (0.55 + 0.45 * dens);
    } else if (style == 3) {
        float d = cloudField(cuv);
        float thr = 0.82 - cov * 0.42;
        float pres = smoothstep(thr, thr + 0.24, d);
        float thick = sat((d - thr) / 0.24);
        float lit = sat(0.22 + (1.0 - thick) * 0.42 + fdot * 0.28 + sunSide * 0.10);
        vec3 c = mix(shdC, litC, lit);
        c += warmUnder * (1.0 - lit) * (0.35 + 0.35 * thick);
        float rim = pres * (1.0 - pres) * 4.0;
        c += sunRad * fdot4 * (rim * 0.55 + (1.0 - thick) * 0.22) * dayUp * 0.8;
        c += silver * fdot8 * 0.18;
        outCol = c;
        outA = pres * mix(0.74, 0.98, dens);
    } else {
        vec3 acc = vec3(0.0);
        float tr = 1.0;
        float thrB = 0.80 - cov * 0.38;
        float w = 0.10 + soft * 0.14;
        for (int i = 0; i < 2; i++) {
            float fl = float(i);
            vec2 p = cuv * (0.78 + fl * 0.42) + vec2(0.31 * fl + 0.11, 0.57 * fl + 0.27);
            float d = cloudField(p);
            float thr = thrB - fl * 0.035;
            float dk = smoothstep(thr, thr + w, d);
            float lit = sat((d - thr) * 2.0 + 0.44 - fl * 0.08 + sunSide * 0.14);
            float rim = dk * (1.0 - dk) * 4.0;
            vec3 c = mix(shdC * (0.94 - fl * 0.08), litC * (1.10 - fl * 0.05), lit);
            c += warmUnder * (1.0 - lit) * dk * (0.25 + fl * 0.12);
            c += silver * fdot4 * rim * 0.18 + sunRad * vec3(1.08, 0.80, 0.48) * rim * 0.20 * (0.35 + 0.65 * sunSide) * dayUp;
            float a = sat(dk * 0.92) * mix(0.62, 0.95, dens) * (1.0 - fl * 0.03);
            acc += c * a * tr;
            tr *= 1.0 - a;
        }
        outCol = acc / max(1.0 - tr, 0.08);
        outA = 1.0 - tr;
    }
    return vec4(outCol, sat(outA) * hf);
}
vec3 overworldSky(Look L, vec3 rd, float time, vec3 gSunDir, vec3 gLightDir, float camY) {
    float up = rd.y;
    float upC = max(up, 0.0);
    float invH = 1.0 - upC;
    float grad = invH * invH * invH * (0.62 + 0.38 * invH);
    vec2 rdH = normalize(rd.xz + vec2(1e-4, 2e-4));
    vec2 sunH = normalize(gSunDir.xz + vec2(1e-4, 2e-4));
    float az = sat(dot(rdH, sunH) * 0.5 + 0.5);
    float az2 = az * az; float az4 = az2 * az2; float az8 = az4 * az4;
    float sunUp = smoothstep(-0.16, 0.03, gSunDir.y);
    float night = smoothstep(0.08, -0.12, gSunDir.y);
    vec3 zen = L.skyZen * vec3(0.97, 1.04, 1.16) * 0.90;
    vec3 coolHor = mix(L.skyHor, bsAmbSky(L.ambSky) * 1.05 + L.fogCol * 0.40, 0.72);
    vec3 hor = coolHor * vec3(1.05, 1.03, 1.00) * 0.90;
    float warmW = sat(az4 * (0.55 + 0.45 * exp(-upC * 2.4)) + 0.10 * az2);
    vec3 warmBand = L.sunCol * vec3(1.10, 0.86, 0.58) * (0.50 + 0.35 * sat(L.sunI));
    hor = mix(hor, hor * 0.55 + warmBand * 1.00, warmW * sunUp);
    vec3 sky = mix(zen, hor, sat(grad * 1.04));
    float antiAz = sat(1.0 - az);
    float antiW = antiAz * antiAz * antiAz;
    sky += L.skyHor * vec3(1.0, 0.58, 0.70) * (antiW * exp(-abs(up) * 7.5) * 0.26 * sunUp * (1.0 - 0.35 * sunUp));
    float haze = exp(-abs(up) * 10.0);
    sky = mix(sky, mix(L.fogCol * 0.86 + L.ambSky * 0.22, L.skyHor * 0.96, 0.26), haze * 0.34);
    if (up < 0.0) sky = mix(sky, L.fogCol * 0.46 + L.ambGround * 0.22, sat(-up * 6.5));
    vec3 sunRad = L.sunCol * L.sunI;
    vec3 moonRad = L.moonCol * L.moonI;
    vec3 coreSun = vec3(1.0, 0.94, 0.80) * (max(max(sunRad.r, sunRad.g), sunRad.b) * 1.25 + 0.26);
    sky += sunRad * vec3(1.08, 0.82, 0.55) * (az8 * 1.00 + az4 * 0.22) * exp(-abs(up) * 5.5) * smoothstep(-0.22, 0.02, gSunDir.y) * 0.26;
    if (sunUp > 0.001) {
        float cosS = dot(rd, gSunDir);
        if (cosS > 0.0) {
            float sz = max(L.ss.x, 0.25);
            float rDisk = 0.026 * sz;
            float r2 = rDisk * rDisk;
            float ang2 = (1.0 - cosS) * 2.0;
            float ang = sqrt(max(ang2, 0.0));
            float disk = 1.0 - smoothstep(r2 * 0.76, r2 * 1.34, ang2);
            float limb = mix(0.58, 1.0, sat(ang / max(rDisk, 1e-4)));
            float haloAmt = sat(L.ss.y);
            float cs = sat(cosS);
            float cs2 = cs * cs; float cs4 = cs2 * cs2; float cs8 = cs4 * cs4; float cs16 = cs8 * cs8;
            float cs32 = cs16 * cs16; float cs64 = cs32 * cs32;
            float halo = cs16 * 0.035 + cs32 * 0.06 + cs64 * 0.10 + cs64 * cs32 * 0.15;
            float mie = exp(-ang * 30.0) * 0.20 + exp(-ang * 11.0) * 0.045;
            vec3 add = sunRad * (disk * limb * 3.6 + halo * 0.14)
                     + coreSun * (disk * limb * 4.6 + halo * (0.46 + 0.44 * haloAmt) + mie * (0.28 + 0.64 * haloAmt));
            sky += add * sunUp;
        }
    }
    float moonUp = smoothstep(-0.10, 0.05, -gSunDir.y);
    if (moonUp > 0.001) {
        float cosM = dot(rd, -gSunDir);
        if (cosM > 0.2) {
            float sz = max(L.ss.x, 0.25);
            float rM = 0.036 * (0.85 + 0.15 * sz);
            float ang2M = (1.0 - cosM) * 2.0;
            float angM = sqrt(max(ang2M, 0.0));
            float r2M = rM * rM;
            float mDisk = 1.0 - smoothstep(r2M * 0.74, r2M * 1.30, ang2M);
            float mott = 0.80 + 0.20 * textureLod(u_Noise, rd.xz * 31.0 + rd.y * 17.0, 0.0).g;
            float mCorona = exp(-angM * 15.0) * 0.42 + exp(-angM * 4.5) * 0.10;
            float cm = sat(cosM);
            float cm2 = cm * cm; float cm4 = cm2 * cm2; float cm8 = cm4 * cm4; float cm16 = cm8 * cm8;
            float mHalo = cm4 * 0.05 + cm8 * 0.10 + cm16 * 0.28;
            vec3 moonCol = mix(moonRad, vec3(0.86, 0.92, 1.0) * (max(max(moonRad.r, moonRad.g), moonRad.b) + 0.24), 0.50);
            sky += moonCol * (mDisk * 3.0 * mott + mCorona * 0.65 + mHalo * 0.65) * moonUp;
            sky += moonRad * (mDisk * 1.3 + mHalo * 0.42) * moonUp;
            sky += L.ambSky * mHalo * 0.20 * moonUp;
        }
    }
    float starVis = sat(L.starI) * night;
    if (up > 0.02) {
        float hfade = smoothstep(0.025, 0.22, up);
        if (starVis > 0.004) {
            sky += starLayer(rd, time, 33.0, 0.075, 0.085) * starVis * hfade * 2.1;
            sky += starLayer(rd + 0.37, time * 1.35, 68.0, 0.050, 0.11) * starVis * hfade * 1.4;
        }
        if (L.auroraI > 0.004) {
            float aFade = smoothstep(0.03, 0.18, up) * hfade;
            sky += auroraCurtain(L, rd, time) * L.auroraI * night * aFade * 1.35;
        }
    }
    sky *= vec3(0.86, 0.835, 0.885);
    vec4 cl = cloudsOverworld(L, rd, time, gLightDir, gSunDir, camY);
    return mix(sky, cl.rgb, sat(cl.a));
}
vec3 netherSky(Look L, vec3 rd, float time) {
    vec3 fog = bsToLin(extra[0].rgb);
    vec3 hot = L.torchCol * (0.55 + 0.45 * sat(L.sunI)) + vec3(0.55, 0.16, 0.05);
    float band = exp(-abs(rd.y) * 2.4);
    vec3 col = mix(fog * 0.34, fog * 1.15 + hot * 0.16, band) + L.ambSky * 0.16;
    vec2 p = rd.xz / (abs(rd.y) + 0.42) * 0.95 + vec2(time * 0.010, time * 0.007);
    float n1 = textureLod(u_Noise, p * 0.55, 0.0).g;
    float n2 = textureLod(u_Noise, p * 1.55 + vec2(0.31, 0.27) + vec2(time * 0.004, 0.0), 0.0).g;
    float ember = sat(n1 * 1.35 - 0.30);
    ember = ember * ember * (0.60 + 0.40 * sin(time * 0.8 + n2 * 9.0));
    col += hot * ember * (0.30 + 0.55 * exp(-abs(rd.y - 0.06) * 2.4)) * 0.95;
    col += L.sunCol * vec3(1.0, 0.42, 0.16) * exp(-abs(rd.y + 0.02) * 5.0) * 0.22;
    return col;
}
vec3 endSky(Look L, vec3 rd, float time) {
    vec3 sky0 = bsToLin(extra[1].rgb);
    vec3 fog = bsToLin(extra[2].rgb);
    vec3 glowR = vec3(extra[1].a, extra[2].a, extra[3].a);
    vec3 aB = bsToLin(extra[3].rgb);
    vec3 glow = sky0 * 0.70 + L.aurora * 0.35 + fog * 0.30 + glowR * 0.45;
    float gl = dot(glow, BS_LUMA) + 0.04;
    vec3 nebA = mix(glow, vec3(0.42, 0.26, 1.0) * gl * 1.45, 0.55);
    vec3 nebB = mix(fog * 1.3 + sky0 * 0.8, vec3(0.95, 0.40, 0.86) * gl * 1.20, 0.52);
    float y = rd.y;
    vec3 col = sky0 * (0.72 + 0.50 * sat(y * 0.5 + 0.5));
    vec2 p = rd.xz / (abs(y) + 0.62) * 2.2;
    float w1 = textureLod(u_Noise, p * 0.31 + vec2(time * 0.004, 0.21), 0.0).g;
    float w2 = textureLod(u_Noise, p * 0.67 + vec2(0.53, -time * 0.003) + w1 * 0.24, 0.0).g;
    float w3 = textureLod(u_Noise, p * 1.37 + vec2(-time * 0.002, 0.11) + w2 * 0.18, 0.0).r;
    float na = sat(w1 * 0.70 + w2 * 0.52 + w3 * 0.16 - 0.22);
    na = na * na * 1.9;
    float nb = sat(w2 * 1.30 + w3 * 0.30 - 0.38);
    nb = nb * nb * 1.5;
    col += nebA * na * 0.85 + nebB * nb * 0.58 + nebA * (w1 * w2) * 0.45;
    col += starLayer(rd, time, 41.0, 0.085, 0.075) * 1.7 * (0.45 + 0.55 * smoothstep(0.05, 0.35, y));
    col += starLayer(rd * 1.07 + 0.21, time * 1.4, 79.0, 0.050, 0.10) * 1.0;
    float ringAng = acos(clamp(rd.y, -1.0, 1.0));
    float ringR = 0.86 + 0.05 * sin(time * 0.21);
    float ringW = 0.035 + 0.012 * w2;
    float rd1 = (ringAng - ringR) / max(ringW, 1e-3);
    float ring = exp(-rd1 * rd1);
    float rd2 = (ringAng - ringR + 0.085) / max(ringW * 0.6, 1e-3);
    float ring2 = exp(-rd2 * rd2) * 0.42;
    float swirl = 0.70 + 0.30 * sin(atan(rd.z, rd.x) * 5.0 + time * 0.35 + w1 * 6.0);
    vec3 ringCol = glowR * (0.65 + 0.60 * gl) + nebA * 0.35 + vec3(0.75, 0.55, 1.0) * 0.18;
    col += ringCol * (ring + ring2) * swirl * 1.45;
    if (y < 0.0) col = mix(col, fog * 0.72 + sky0 * 0.35, sat(-y * 3.2));
    return col;
}
vec3 vanillaSky(vec3 ray, vec3 sunDir) {
    float up = pow(max(ray.y, 0.0), 0.6);
    vec3 dayCol = mix(vec3(0.75, 0.85, 1.0), vec3(0.47, 0.65, 1.0), up);
    float sunY = clamp(sunDir.y, -1.0, 1.0);
    float dayF = smoothstep(-0.08, 0.22, sunY);
    float duskF = exp(-abs(sunY) * 6.0);
    vec3 duskCol = mix(vec3(0.98, 0.58, 0.34), vec3(0.28, 0.36, 0.62), up);
    vec3 nightCol = mix(vec3(0.05, 0.07, 0.16), vec3(0.012, 0.02, 0.06), up);
    vec3 c = mix(nightCol, dayCol, dayF);
    c = mix(c, duskCol, duskF * 0.55);
    if (ray.y < 0.0) c = mix(c, dayCol * 0.55, sat(-ray.y * 4.0));
    return c;
}
vec3 evalSkyLook(Look L, vec3 rd, float time, vec3 gSunDir, vec3 gLightDir, float camY) {
    rd = bsSafeNorm(rd, vec3(0.0, 1.0, 0.0));
    if (worldState.w < -0.5) return netherSky(L, rd, time);
    if (worldState.w > 0.5) return endSky(L, rd, time);
    vec3 sc = overworldSky(L, rd, time, gSunDir, gLightDir, camY) * 0.61;
    return mix(sc, vec3(dot(sc, BS_LUMA)) * vec3(0.99, 1.0, 1.01), 0.36);
}
void main() {
    float time = cameraPos.w;
    vec2 uv = clamp(gl_FragCoord.xy * screenSize.zw, vec2(0.0), vec2(1.0));
    if (screenSize.x < 0.5 || screenSize.y < 0.5) uv = vec2(0.5, 0.75);
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    vec4 vp = gbufferProjectionInverse * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    vec3 vd = vp.xyz / (abs(vp.w) > 1e-6 ? vp.w : 1.0);
    vec3 rd = mat3(gbufferModelViewInverse) * bsSafeNorm(vd, vec3(0.0, 0.0, -1.0));
    rd = bsSafeNorm(rd, vec3(0.0, 0.35, 0.94));
    vec3 gSunDir = bsSafeNorm(sunDirWorld.xyz, vec3(0.0, 0.6, 0.8));
    vec3 gLightDir = bsSafeNorm(shadowLightDirWorld.xyz, gSunDir);
    float camY = cameraPos.y;
    vec3 col;
    bool transActive = trans.x < 0.999;
    bool splitActive = split.x >= 0.0;
    bool curVanilla = ctrl.x < 0.5;
    bool prevVanilla = ctrl.y < 0.5;
    if (!transActive && !splitActive) {
        Look L = Lcur();
        vec3 scene = evalSkyLook(L, rd, time, gSunDir, gLightDir, camY);
        col = applyLook(L, scene, vec3(0.0), uv, aspect);
    } else if (transActive) {
        TransInfo ti = computeTrans(uv, 10000.0, aspect, time);
        Look LA = Lprev();
        Look LB = Lcur();
        vec3 rimAdd = transRim.rgb * (ti.rim * max(transRim.a, 0.0) * 0.80);
        vec3 sA = prevVanilla ? vanillaSky(rd, gSunDir) : evalSkyLook(LA, rd, time, gSunDir, gLightDir, camY);
        vec3 sB = curVanilla ? vanillaSky(rd, gSunDir) : evalSkyLook(LB, rd, time, gSunDir, gLightDir, camY);
        vec3 cA = prevVanilla ? sA : applyLook(LA, sA, rimAdd, uv, aspect);
        vec3 cB = curVanilla ? sB : applyLook(LB, sB, rimAdd, uv, aspect);
        col = mix(cA, cB, sat(ti.mask));
    } else {
        bool left = uv.x < split.x;
        Look L = left ? Lprev() : Lcur();
        bool van = left ? prevVanilla : curVanilla;
        vec3 scene = van ? vanillaSky(rd, gSunDir) : evalSkyLook(L, rd, time, gSunDir, gLightDir, camY);
        col = van ? scene : applyLook(L, scene, vec3(0.0), uv, aspect);
        col = applySplitDivider(col, uv);
    }
    fragColor = vec4(col, 1.0);
}