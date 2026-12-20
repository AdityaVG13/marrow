#version 410 core
// ============================================================================
// Bloodstream v2 - bloom_down.fsh
// First pass (isFirstPass > 0.5): soft-knee bright pass on linear HDR.
// Every pass: 5-tap Karis-averaged downsample (firefly suppression).
// Fixed sampler unit: uHdr = 0 (linear HDR scene; .a ignored).
// uniform vec4 uBloomParams = (texelX, texelY, threshold, isFirstPass)
// where texelX/texelY are the SOURCE texel sizes of this downsample step.
// Output is HDR clamped to [0, 32].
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

// Unity-style soft-knee bright pass (smooth ramp across [thr - knee, thr + knee]).
vec3 brightPass(vec3 c, float thr) {
    c = max(c, vec3(0.0));
    float br = max(c.r, max(c.g, c.b));
    float knee = max(thr * 0.5, 0.05);
    float soft = clamp(br - thr + knee, 0.0, 2.0 * knee);
    soft = soft * soft / (4.0 * knee + 1e-4);
    float contrib = max(soft, br - thr) / max(br, 1e-4);
    return c * contrib;
}

vec3 finite3(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(32.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 tx = max(uBloomParams.xy, vec2(0.0));
    if (tx.x <= 0.0 || tx.y <= 0.0) tx = max(2.0 * screenSize.zw, vec2(1e-6)); // fallback: 1 source texel
    bool first = uBloomParams.w > 0.5;
    float thr = max(uBloomParams.z, 1.8);

    vec3 c0 = textureLod(uHdr, uv, 0.0).rgb;
    vec3 c1 = textureLod(uHdr, uv + vec2( tx.x,  tx.y), 0.0).rgb;
    vec3 c2 = textureLod(uHdr, uv + vec2(-tx.x,  tx.y), 0.0).rgb;
    vec3 c3 = textureLod(uHdr, uv + vec2( tx.x, -tx.y), 0.0).rgb;
    vec3 c4 = textureLod(uHdr, uv + vec2(-tx.x, -tx.y), 0.0).rgb;

    if (first) {
        c0 = brightPass(c0, thr);
        c1 = brightPass(c1, thr);
        c2 = brightPass(c2, thr);
        c3 = brightPass(c3, thr);
        c4 = brightPass(c4, thr);
    }
    c0 = max(c0, vec3(0.0));
    c1 = max(c1, vec3(0.0));
    c2 = max(c2, vec3(0.0));
    c3 = max(c3, vec3(0.0));
    c4 = max(c4, vec3(0.0));

    // Karis average: weight each tap by 1 / (1 + luma) to tame sub-pixel fireflies.
    float k0 = 0.50 / (1.0 + bLuma(c0));
    float k1 = 0.125 / (1.0 + bLuma(c1));
    float k2 = 0.125 / (1.0 + bLuma(c2));
    float k3 = 0.125 / (1.0 + bLuma(c3));
    float k4 = 0.125 / (1.0 + bLuma(c4));
    vec3 col = (c0 * k0 + c1 * k1 + c2 * k2 + c3 * k3 + c4 * k4) / max(k0 + k1 + k2 + k3 + k4, 1e-6);
    fragColor = vec4(finite3(col), 1.0);
}
