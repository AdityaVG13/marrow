#version 410 core
// ============================================================================
// Bloodstream - bloom_up.fsh
// 4-tap rotated tent upsample. Source sampler: uBloom (unit 4).
// uBloomParams.xy = SOURCE texel sizes (texelX, texelY); falls back to 2 * uScreen.zw.
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uBloom;
uniform vec4 uBloomParams;
uniform vec4 uScreen;

vec3 finite3(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(32.0));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 tx = max(uBloomParams.xy, vec2(0.0));
    if (tx.x <= 0.0 || tx.y <= 0.0) tx = max(2.0 * uScreen.zw, vec2(1e-6));
    // Rotated 45-degree tent: 4 bilinear taps cover a rotated 4x2 source footprint.
    vec3 c = textureLod(uBloom, uv + vec2( 1.0,  0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2(-1.0,  0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2( 1.0, -0.5) * tx, 0.0).rgb
           + textureLod(uBloom, uv + vec2(-1.0, -0.5) * tx, 0.0).rgb;
    fragColor = vec4(finite3(c * 0.25), 1.0);
}
