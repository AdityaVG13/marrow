#version 410 core
// ============================================================================
// Bloodstream v4 - v4_transition.fsh
// Restrained, shader-first transition overlay: razor-thin neutral hairline seam
// (anoma.ly/hex glass discipline: #fafafa core + dark outer seal) that never
// steals attention from the two shader looks behind it.
//
// Sampler units: uPrevFrame = 0, uCurFrame = 1, uNoise = 7 (kept for layout).
// Modes (trans.y):
//   0 = Instant   (1-frame cut)
//   1 = Wipe      (crisp vertical hairline, left -> right)
//   2 = Diagonal  (crisp 14-deg architectural diagonal hairline)
//   3 = Iris      (clean expanding circle hairline from center)
//   4 = Curtain   (twin vertical hairlines opening outward from center)
//   5 = Fade      (calm linear-space crossfade, no seam)
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uPrevFrame;
uniform sampler2D uCurFrame;
uniform sampler2D uNoise;
uniform mat4 uReproj;

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView;
    mat4 gbufferModelViewInverse;
    mat4 gbufferProjection;
    mat4 gbufferProjectionInverse;
    mat4 shadowModelView;
    mat4 shadowProjection;
    mat4 shadowMatrix;
    mat4 shadowMatrixInverse;

    vec4 cameraPos;
    vec4 prevCameraPos;
    vec4 screenSize;
    vec4 clipPlanes;
    vec4 sunDirWorld;
    vec4 shadowLightDirWorld;
    vec4 sunScreen;
    vec4 worldState;
    vec4 playerState;
    vec4 shadowParams;
    vec4 shadowParams2;
    vec4 ctrl;
    vec4 split;
    vec4 trans;      // (progress 0..1, mode 0..5, maxRadius, rimWidth)
    vec4 transRim;   // (rimR, rimG, rimB, rimGlow)
    vec4 fx;

    vec4 frame[16];
    vec4 prevFrame[16];
    vec4 style[4];
    vec4 prevStyle[4];
    vec4 extra[24];
};

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 c) { return clamp(c, vec3(0.0), vec3(1.0)); }

vec3 finite01(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(1.0));
}

vec3 srgbToLin(vec3 c) {
    c = sat3(c);
    return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878);
}

vec3 linToSrgb(vec3 c) {
    return pow(sat3(c), vec3(1.0 / 2.2));
}

// Reproject current UV to pack A's frozen frame for zero rotational drift.
vec3 reprojectUv(vec2 uv) {
    vec4 prevClip = uReproj * vec4(uv * 2.0 - 1.0, 1.0, 1.0);
    if (prevClip.w <= 1e-4) return vec3(uv, 0.0);
    vec2 puv = (prevClip.xy / prevClip.w) * 0.5 + 0.5;
    float edge = max(max(0.0, 0.002 - puv.x), max(max(0.0, puv.x - 0.998), max(max(0.0, 0.002 - puv.y), max(0.0, puv.y - 0.998))));
    float valid = 1.0 - smoothstep(0.0, 0.003, edge);
    return vec3(clamp(puv, vec2(0.0), vec2(1.0)), valid);
}

// Smooth exponential-out glide curve (decisive start, calm architectural settle).
float easeGlide(float p) {
    p = sat(p);
    return p * p * (3.0 - 2.0 * p) * 0.45 + (1.0 - pow(1.0 - p, 3.0)) * 0.55;
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    float rawP = sat(trans.x);
    if (rawP >= 0.999) {
        fragColor = vec4(finite01(textureLod(uCurFrame, uv, 0.0).rgb), 1.0);
        return;
    }

    vec2 res = (screenSize.x > 1.0 && screenSize.y > 1.0) ? screenSize.xy : vec2(2560.0, 1440.0);
    vec2 px = uv * res;
    int mode = int(clamp(floor(trans.y + 0.5), 0.0, 5.0));
    float p = easeGlide(rawP);

    vec3 colB = finite01(textureLod(uCurFrame, uv, 0.0).rgb);
    vec3 reproj = reprojectUv(uv);
    vec3 colA = mix(colB, finite01(textureLod(uPrevFrame, reproj.xy, 0.0).rgb), reproj.z);

    if (mode == 0) {
        fragColor = vec4(rawP >= 0.5 ? colB : colA, 1.0);
        return;
    }
    if (mode == 5) {
        vec3 mixed = linToSrgb(mix(srgbToLin(colA), srgbToLin(colB), smoothstep(0.0, 1.0, rawP)));
        fragColor = vec4(mixed, 1.0);
        return;
    }

    // Signed distance in physical pixels (negative = new shader B, positive = old shader A).
    float sdPx = 0.0;
    float edgeFade = smoothstep(0.0, 0.04, rawP) * (1.0 - smoothstep(0.96, 1.0, rawP));

    if (mode == 1) {
        // 1: Crisp vertical wipe (left -> right)
        float seamX = mix(-4.0, res.x + 4.0, p);
        sdPx = px.x - seamX;
    } else if (mode == 2) {
        // 2: Crisp 14-degree architectural diagonal wipe (top-left -> bottom-right)
        vec2 n = vec2(0.9703, -0.2419); // 14 deg tilt
        float d = dot(px, n);
        float dMin = dot(vec2(0.0, res.y), n) - 4.0;
        float dMax = dot(vec2(res.x, 0.0), n) + 4.0;
        sdPx = d - mix(dMin, dMax, p);
    } else if (mode == 3) {
        // 3: Clean expanding circle hairline from center
        vec2 c = res * 0.5;
        float rMax = length(c) + 4.0;
        sdPx = length(px - c) - p * rMax;
    } else {
        // 4: Twin vertical curtains opening outward from center
        float halfW = p * (res.x * 0.5 + 4.0);
        sdPx = abs(px.x - res.x * 0.5) - halfW;
    }

    // Scale seam thickness gently for Retina vs 1080p (~1.0 CSS pt crisp hairline).
    float dpr = clamp(res.y / 720.0, 1.0, 2.5);
    float aa = 0.85 * dpr;
    float maskB = 1.0 - smoothstep(-aa, aa, sdPx);

    vec3 col = mix(colA, colB, maskB);

    // Subtle dark outer seal (keeps hairline legible over blazing white sunset skies)
    // + razor-thin #fafafa inner hairline core (anoma.ly/hex glass discipline).
    float absD = abs(sdPx);
    float sealW = 1.6 * dpr;
    float coreW = 0.65 * dpr;
    float seal = (1.0 - smoothstep(sealW - aa * 0.6, sealW + aa, absD)) * 0.36 * edgeFade;
    float core = (1.0 - smoothstep(coreW - aa * 0.5, coreW + aa * 0.7, absD)) * 0.86 * edgeFade;

    col = mix(col, vec3(0.02, 0.02, 0.025), seal);
    col = mix(col, vec3(0.98, 0.98, 0.98), core);

    // Keep uNoise binding active (zero-cost) to match existing pipeline uniform map.
    col += textureLod(uNoise, vec2(0.0), 0.0).rgb * 0.0;

    fragColor = vec4(finite01(col), 1.0);
}