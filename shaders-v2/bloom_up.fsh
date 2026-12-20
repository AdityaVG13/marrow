#version 410 core
// ============================================================================
// Bloodstream v2 - bloom_up.fsh
// 4-tap rotated tent upsample. Fixed sampler unit: uBloom = 4.
// uniform vec4 uBloomParams = (texelX, texelY, ...) where xy are SOURCE texel
// sizes; falls back to 2 * screenSize.zw when zero.
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uBloom;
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

vec3 finite3(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(32.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 tx = max(uBloomParams.xy, vec2(0.0));
    if (tx.x <= 0.0 || tx.y <= 0.0) tx = max(2.0 * screenSize.zw, vec2(1e-6));
    // Rotated 45-degree tent: 4 bilinear taps cover a rotated 4x2 source footprint.
    vec3 c = textureLod(uBloom, uv + vec2( 1.0,  0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2(-1.0,  0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2( 1.0, -0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2(-1.0, -0.5) * tx, 0.0).rgb;
    fragColor = vec4(finite3(c * 0.25), 1.0);
}
