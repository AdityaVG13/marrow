#version 410 core
// ============================================================================
// Bloodstream - bloom_down.fsh
// First pass (isFirstPass > 0.5): soft-knee bright pass (scene -> bloom).
// Every pass: 5-tap Karis-averaged downsample (firefly suppression).
// Source sampler: uColor (unit 0). uBloomParams = (texelX, texelY, threshold, isFirstPass)
// where texelX/texelY are the SOURCE texel sizes of this downsample step.
// Output is HDR clamped to [0, 32].
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uColor;
uniform vec4 uBloomParams;
uniform vec4 uScreen;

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
    if (tx.x <= 0.0 || tx.y <= 0.0) tx = max(2.0 * uScreen.zw, vec2(1e-6)); // fallback: 1 source texel
    bool first = uBloomParams.w > 0.5;
    float thr = max(uBloomParams.z, 0.0);

    vec3 c0 = textureLod(uColor, uv, 0.0).rgb;
    vec3 c1 = textureLod(uColor, uv + vec2( tx.x,  tx.y), 0.0).rgb;
    vec3 c2 = textureLod(uColor, uv + vec2(-tx.x,  tx.y), 0.0).rgb;
    vec3 c3 = textureLod(uColor, uv + vec2( tx.x, -tx.y), 0.0).rgb;
    vec3 c4 = textureLod(uColor, uv + vec2(-tx.x, -tx.y), 0.0).rgb;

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
