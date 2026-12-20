#version 410 core
// ============================================================================
// Bloodstream v3 - bloom_down.fsh
// Soft-knee HDR bright pass + 5-tap Karis-averaged downsample (pass 0) and
// energy-preserving 5-tap downsample (mips 1..3) for wide creamy HDR bloom.
// Fixed sampler unit: uHdr = 0 (linear HDR scene or previous bloom mip).
// uniform vec4 uBloomParams = (texelX, texelY, threshold, isFirstPass)
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;
uniform vec4 uBloomParams;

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
};

float bLuma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 finiteHdr(vec3 c, float hi) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(hi));
}

// Soft-knee bright pass (smooth ramp across [thr - knee, thr + knee]).
vec3 brightPass(vec3 c, float thr) {
    c = finiteHdr(c, 48.0);
    float br = max(c.r, max(c.g, c.b));
    float knee = max(thr * 0.5, 0.08);
    float soft = clamp(br - thr + knee, 0.0, 2.0 * knee);
    soft = (soft * soft) / (4.0 * knee + 1e-4);
    float contrib = max(soft, br - thr) / max(br, 1e-4);
    return c * contrib;
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 tx = max(uBloomParams.xy, vec2(0.0));
    if (tx.x <= 0.0 || tx.y <= 0.0) {
        tx = 1.0 / max(vec2(textureSize(uHdr, 0)), vec2(1.0));
    }
    bool first = uBloomParams.w > 0.5;
    // Pass 0 is a 4x downsample (full -> 1/4): span 1.5 source texels for smooth AA.
    vec2 off = first ? (tx * 1.5) : tx;

    vec3 c0 = textureLod(uHdr, uv, 0.0).rgb;
    vec3 c1 = textureLod(uHdr, clamp(uv + vec2( off.x,  off.y), vec2(0.0), vec2(1.0)), 0.0).rgb;
    vec3 c2 = textureLod(uHdr, clamp(uv + vec2(-off.x,  off.y), vec2(0.0), vec2(1.0)), 0.0).rgb;
    vec3 c3 = textureLod(uHdr, clamp(uv + vec2( off.x, -off.y), vec2(0.0), vec2(1.0)), 0.0).rgb;
    vec3 c4 = textureLod(uHdr, clamp(uv + vec2(-off.x, -off.y), vec2(0.0), vec2(1.0)), 0.0).rgb;

    vec3 col;
    if (first) {
        // Keep bright threshold above normal sky/cloud tops (~0.8..1.25) so only sun,
        // blazing water glitter, emissives and hottest cloud silver-lining bloom.
        float thr = uBloomParams.z > 0.001 ? max(uBloomParams.z, 1.25) : max(frame[14].y * 1.75, 1.35);
        c0 = min(brightPass(c0, thr), vec3(24.0));
        c1 = min(brightPass(c1, thr), vec3(24.0));
        c2 = min(brightPass(c2, thr), vec3(24.0));
        c3 = min(brightPass(c3, thr), vec3(24.0));
        c4 = min(brightPass(c4, thr), vec3(24.0));
        // Jimenez 2014 Karis average on pass 0 only: suppresses single-pixel fireflies
        // while keeping subsequent mips energy-preserving for lush wide sun halos.
        float k0 = 0.500 / (1.0 + bLuma(c0));
        float k1 = 0.125 / (1.0 + bLuma(c1));
        float k2 = 0.125 / (1.0 + bLuma(c2));
        float k3 = 0.125 / (1.0 + bLuma(c3));
        float k4 = 0.125 / (1.0 + bLuma(c4));
        col = (c0 * k0 + c1 * k1 + c2 * k2 + c3 * k3 + c4 * k4) / max(k0 + k1 + k2 + k3 + k4, 1e-6);
    } else {
        c0 = finiteHdr(c0, 32.0);
        c1 = finiteHdr(c1, 32.0);
        c2 = finiteHdr(c2, 32.0);
        c3 = finiteHdr(c3, 32.0);
        c4 = finiteHdr(c4, 32.0);
        col = c0 * 0.500 + (c1 + c2 + c3 + c4) * 0.125;
    }

    fragColor = vec4(finiteHdr(col, 32.0), 1.0);
}
