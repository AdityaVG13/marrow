#version 410 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 half-res volumetric clouds.
// Clean-room implementation matching docs/specs/parity-bsl.md §4 (CLOUDS = 2, CLOUD_BASE = 0).
// Output: (premultiplied linear HDR cloud radiance, transmittance = 1.0 - cloudAlpha).

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;      // unit 7
uniform sampler2D uPackNoise;  // unit 11 (BSL 512x512 RGBA noise.png: R=Perlin, G=Worley, B=blue noise)

layout(std140) uniform BloodUbo {
    mat4 gbufferModelView;          // offset 0   (64B)
    mat4 gbufferModelViewInverse;   // offset 64  (64B)
    mat4 gbufferProjection;         // offset 128 (64B)
    mat4 gbufferProjectionInverse;  // offset 192 (64B)
    mat4 shadowModelView;           // offset 256 (64B)
    mat4 shadowProjection;          // offset 320 (64B)
    mat4 shadowMatrix;              // offset 384 (64B)
    mat4 shadowMatrixInverse;       // offset 448 (64B)

    vec4 cameraPos;                 // offset 512 (16B)  (x, y, z, timeSeconds)
    vec4 prevCameraPos;             // offset 528 (16B)  (x, y, z, frameTimeSec)
    vec4 screenSize;                // offset 544 (16B)  (w, h, 1/w, 1/h)
    vec4 clipPlanes;                // offset 560 (16B)  (near, far, aspect, frameCounter)
    vec4 sunDirWorld;               // offset 576 (16B)  (dir.xyz, sunElevation)
    vec4 shadowLightDirWorld;       // offset 592 (16B)  (dir.xyz, isDay 0..1)
    vec4 sunScreen;                 // offset 608 (16B)  (u, v, vis 0..1, sunAngleRad)
    vec4 worldState;                // offset 624 (16B)  (worldTime01, rainStrength, wetness, dimension 0/-1/1)
    vec4 playerState;               // offset 640 (16B)  (eyeInWater, nightVision, thunder, heldLight 0..1)
    vec4 shadowParams;              // offset 656 (16B)  (res, dist, pcfTaps, enabled 0/1)
    vec4 shadowParams2;             // offset 672 (16B)  (distortion, normalBias, godraySteps, ssaoTaps)
    vec4 ctrl;                      // offset 688 (16B)  (packIdx, prevPackIdx, profile 0..4, bloodMode 0=off/1=on)
    vec4 split;                     // offset 704 (16B)  (splitX -1=off, splitPack, ssrSteps, wavingEnabled 0/1)
    vec4 trans;                     // offset 720 (16B)  (progress 0..1, mode 0..5, maxRadius, rimWidth)
    vec4 transRim;                  // offset 736 (16B)  (rimR, rimG, rimB, rimGlow)
    vec4 fx;                        // offset 752 (16B)  (chromaRipple, celOverride, tiltOverride, tonemapOverride)

    vec4 frame[16];                 // offset 768  (256B)
    vec4 prevFrame[16];             // offset 1024 (256B)
    vec4 style[4];                  // offset 1280 (64B)
    vec4 prevStyle[4];              // offset 1344 (64B)
    vec4 extra[24];                 // offset 1408 (384B)
};

const float PI             = 3.14159265358979;
const float TAU            = 6.28318530717959;
const float BEDROCK_LEVEL  = -64.0;
const float LOWER_Y        = 192.0; // MC 1.21.1 Overworld cloudHeight
const float UPPER_Y        = 252.0; // LOWER_Y + CLOUD_THICKNESS(5) * CLOUD_SCALE(12)
const float INV_SLAB_H     = 1.0 / 60.0;
// Exact BSL §4.3 / §11.6 quirk: uses literal CLOUD_HEIGHT = -1 -> 10.0 / abs(-1 - 72) = 10.0 / 73.0
const float XZ_NORM_FACTOR = 10.0 / 73.0;
const float HDR_MAX        = 24.0;

const vec2 SUN_ROT_DATA    = vec2(0.766044443119, 0.642787609686);
const vec3 LIGHT_MORNING   = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3 LIGHT_DAY       = vec3(196.0, 220.0, 255.0) * (1.40 / 255.0);
const vec3 LIGHT_EVENING   = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3 AMBIENT_MORNING = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3 AMBIENT_DAY     = vec3(120.0, 172.0, 255.0) * (0.60 / 255.0);
const vec3 AMBIENT_EVENING = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3 WEATHER_RAIN    = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);

float safePow(float x, float y) {
    return x > 0.0 ? pow(x, y) : 0.0;
}

float bslLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

// Exact BSL §10 BayerCloud8 (does NOT square a.y, unlike Bayer2)
float bayerCloud2(vec2 a) {
    a = floor(a);
    return fract(a.x * 0.5 + a.y * 0.75);
}
float bayerCloud4(vec2 a) { return bayerCloud2(a * 0.5) * 0.25 + bayerCloud2(a); }
float bayerCloud8(vec2 a) { return bayerCloud4(a * 0.5) * 0.25 + bayerCloud2(a); }

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

// Exact BSL §4.2 CloudSample (CLOUD_BASE = 0, CLOUD_AMOUNT = 10, CLOUD_DENSITY = 4, CLOUD_DETAIL = 1)
// Lossless early-out skips both detail taps whenever even noiseDetail = 1.0 cannot exceed threshold.
float cloudSample(vec2 posXZ, vec2 wind, float cloudGradient, float threshold, float densityScale, float rain) {
    float c = abs(cloudGradient - 0.125);
    c *= (cloudGradient > 0.125) ? 1.14 : 8.0;
    float noiseCoverage = c * c * 4.0;

    // coord = (posXZ / 12.0) * 0.004; baseCoord = coord * 0.25 + wind
    vec2 coord = posXZ * (0.004 / 12.0);
    float noiseBase = textureLod(uPackNoise, coord * 0.25 + wind, 0.0).r;

    if (rain <= 0.001 && (noiseBase * 20.0004 + 0.9996 - noiseCoverage) <= threshold) {
        return 0.0;
    }

    vec2 detailCoord = coord * 0.50 - wind * 2.0;
    float g = cloudGradient * 5.0;
    float detailZ = floor(g) * 0.04;
    float detailFrac = fract(g);
    float noiseDetail = mix(
        textureLod(uPackNoise, detailCoord + detailZ, 0.0).b,
        textureLod(uPackNoise, detailCoord + detailZ + 0.04, 0.0).b,
        detailFrac
    );

    float noise = mix(noiseBase, noiseDetail, 0.0476) * 21.0 - noiseCoverage;
    if (rain > 0.001) {
        noise = mix(noise, 21.0 - noiseCoverage * 2.5, 0.33 * rain);
    }
    noise -= threshold;
    if (noise <= 0.0) return 0.0;

    noise *= densityScale;
    return noise * inversesqrt(noise * noise + 0.5);
}

void main() {
    if (abs(worldState.w) >= 0.5 || playerState.x > 1.5 || ctrl.w < 0.5) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 ndc = uv * 2.0 - 1.0;
    vec3 vd = vec3(ndc.x * gbufferProjectionInverse[0][0],
                   ndc.y * gbufferProjectionInverse[1][1],
                   gbufferProjectionInverse[2][2] + gbufferProjectionInverse[3][2]);
    if (gbufferProjectionInverse[2][3] + gbufferProjectionInverse[3][3] < 0.0) vd = -vd;
    vec3 wRaw = mat3(gbufferModelViewInverse) * vd;
    float wLen2 = dot(wRaw, wRaw);
    if (wLen2 <= 1e-12) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    vec3 nWorldPos = wRaw * inversesqrt(wLen2);

    // Slab intersection [192, 252] (§4.3)
    float denomY = abs(nWorldPos.y) < 1e-5 ? (nWorldPos.y < 0.0 ? -1e-5 : 1e-5) : nWorldPos.y;
    float invDenomY = 1.0 / denomY;
    float lowerPlane = (LOWER_Y - cameraPos.y) * invDenomY;
    float upperPlane = (UPPER_Y - cameraPos.y) * invDenomY;
    float nearestPlane = max(min(lowerPlane, upperPlane), 0.0);
    float furthestPlane = max(lowerPlane, upperPlane);
    if (furthestPlane < 0.0) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    const float fadeStart = 32.0;
    const float fadeEnd = 240.0;
    const float invFadeSpan = 1.0 / (fadeStart - fadeEnd);

    vec3 startPos = cameraPos.xyz + nearestPlane * nWorldPos;
    float startDistNorm = length(startPos.xz - cameraPos.xz) * XZ_NORM_FACTOR;
    if (startDistNorm >= fadeEnd) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    // Time & colors (§1.5, §2.1-2.3)
    float wt = mod(extra[17].x, 24000.0);
    float timeAngle = wt * (1.0 / 24000.0);
    float sfOut1 = clamp((wt - 12330.0) * (1.0 / 230.0), 0.0, 1.0);
    float sfIn1  = clamp((wt - 13010.0) * (1.0 / 220.0), 0.0, 1.0);
    float sfOut2 = clamp((wt - 22770.0) * (1.0 / 220.0), 0.0, 1.0);
    float sfIn2  = clamp((wt - 23440.0) * (1.0 / 230.0), 0.0, 1.0);
    float shadowFade = 1.0 - (sfOut1 - sfIn1 + sfOut2 - sfIn2);
    float timeBrightness = max(sin(timeAngle * 6.28318530718), 0.0);

    float ang = fract(timeAngle - 0.25);
    ang = (ang + (cos(ang * PI) * -0.5 + 0.5 - ang) * (1.0 / 3.0)) * TAU;
    float ca = cos(ang);
    vec3 sunVec = normalize(vec3(-sin(ang), ca * SUN_ROT_DATA.x, ca * SUN_ROT_DATA.y));
    vec3 lightVec = sunVec * ((timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0);

    float sunVisibility = clamp(sunVec.y * 10.0 + 0.5, 0.0, 1.0);
    float sunSkyVisibility = clamp(sunVec.y * 2.0 + 0.5, 0.0, 1.0);
    float rain = clamp(worldState.y, 0.0, 1.0);
    float mefade = 1.0 - clamp(abs(timeAngle - 0.5) * 8.0 - 1.5, 0.0, 1.0);
    float oneMinusTb = max(1.0 - timeBrightness, 0.0);
    float dfade = 1.0 - oneMinusTb * sqrt(oneMinusTb);

    int moonPhase = clamp(int(floor(extra[23].w + 0.5)), 0, 7);
    float nightMult = 0.3 * (0.5 + 0.125 * abs(float(moonPhase) - 4.0));
    vec3 lightNight = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);
    vec3 ambientNight = lightNight * 0.60;

    vec3 lightSun = mix(mix(LIGHT_MORNING, LIGHT_EVENING, mefade), LIGHT_DAY, dfade);
    vec3 ambientSun = mix(mix(AMBIENT_MORNING, AMBIENT_EVENING, mefade), AMBIENT_DAY, dfade);
    vec3 lightRaw = mix(lightNight, lightSun, sunVisibility);
    vec3 lightSqrt = mix(lightRaw, bslLuma(lightRaw) * WEATHER_RAIN, rain);
    vec3 lightCol = lightSqrt * lightSqrt;
    vec3 ambRaw = mix(ambientNight, ambientSun, sunVisibility);
    vec3 ambSqrt = mix(ambRaw, bslLuma(ambRaw) * WEATHER_RAIN, rain);
    vec3 ambientCol = ambSqrt * ambSqrt;

    // Adaptive step length (§4.3)
    float planeDifference = furthestPlane - nearestPlane;
    const float midY = (UPPER_Y + LOWER_Y) * 0.5;
    const float invHalfH = 2.0 / (UPPER_Y - LOWER_Y);
    float lengthScaling = clamp((abs(cameraPos.y - midY) * invHalfH - 1.0) * 0.625, 0.0, 1.0);
    float sampleLength = 30.0 / ((4.0 * nWorldPos.y * nWorldPos.y) * lengthScaling + 1.0);
    vec3 sampleStep = nWorldPos * sampleLength;
    int samples = int(min(planeDifference / sampleLength, 32.0) + 1.0);

    // Static BayerCloud8 (smoothed by 5-tap rotated upsample in sky_full)
    float dither = bayerCloud8(gl_FragCoord.xy);
    vec3 samplePos = startPos + sampleStep * dither;

    // Exact BSL clouds.glsl wind (CLOUD_SPEED = 1.00, frameTimeCounter = extra[21].w)
    float t = extra[21].w;
    vec2 wind = vec2(t * 0.0005, sin(t * 0.001) * 0.005) * 0.667;

    float VoL = dot(nWorldPos, lightVec);
    float VoS = dot(nWorldPos, sunVec);
    float sunCovBase = clamp(mix(abs(VoL), max(VoL, 0.0), shadowFade) * 2.0 - 1.0, 0.0, 1.0);
    float sc2 = sunCovBase * sunCovBase;
    float sc4 = sc2 * sc2;
    float sunCoverage = (sc4 * sc4 * sc4) * (1.0 - rain);
    float threshold = sunCoverage * 3.0 + 10.0;
    float densityScale = 0.5 * (1.0 - 0.75 * rain);

    float halfVoL = mix(abs(VoL) * 0.8, VoL, shadowFade) * 0.5 + 0.5;
    float halfVoLSqr = halfVoL * halfVoL;
    float halfVoS = VoS * 0.5 + 0.5;
    float halfVoSSqr = halfVoS * halfVoS;
    float scattering = halfVoLSqr * halfVoLSqr * halfVoLSqr;
    float lightExp = 1.125 * halfVoLSqr + 0.875;
    float noiseLightFactor = (2.0 - 1.5 * VoL * shadowFade) * 2.0;

    float xzStepNorm = length(sampleStep.xz) * XZ_NORM_FACTOR;
    float xzNormDist = startDistNorm + xzStepNorm * dither;

    float cloud = 0.0;
    float cloudFaded = 0.0;
    float cloudLighting = 0.0;
    float distanceFade = 1.0;

    for (int i = 0; i < 33; i++) {
        if (i >= samples || cloud > 0.99 || xzNormDist >= fadeEnd) break;

        if (samplePos.y >= LOWER_Y && samplePos.y <= UPPER_Y) {
            float cloudGradient = clamp((samplePos.y - LOWER_Y) * INV_SLAB_H, 0.0, 1.0);
            float noise = cloudSample(samplePos.xz, wind, cloudGradient, threshold, densityScale, rain);
            if (noise > 0.0) {
                float sampleLighting = safePow(cloudGradient, lightExp) * 0.8 + 0.2;
                sampleLighting *= 1.0 - safePow(noise, noiseLightFactor);

                float sampleFade = clamp((xzNormDist - fadeEnd) * invFadeSpan, 0.0, 1.0);
                distanceFade *= mix(1.0, sampleFade, noise * (1.0 - cloud));

                cloudLighting = mix(cloudLighting, sampleLighting, noise * (1.0 - cloud * cloud));
                cloud = mix(cloud, 1.0, noise);
                cloudFaded = mix(cloudFaded, 1.0, noise);
            }
        }

        samplePos += sampleStep;
        xzNormDist += xzStepNorm;
    }

    if (cloudFaded <= 1e-5) {
        fragColor = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }

    cloudFaded *= distanceFade;
    cloudLighting = mix(cloudLighting, 1.0, (1.0 - cloud * cloud) * scattering * 0.5);
    cloudLighting *= (1.0 - 0.9 * rain);

    float horizonSunFactor = sunSkyVisibility * (1.0 - sunVisibility) * halfVoSSqr * 0.5;
    vec3 horizonSunCol = pow(max(lightSun, vec3(1e-7)), vec3(4.0 - 3.0 * sunSkyVisibility));
    vec3 cloudAmbientCol = ambientCol * (0.3 * sunSkyVisibility + 0.5);
    vec3 cloudLightCol = mix(lightCol, horizonSunCol, horizonSunFactor) * (0.85 + 1.15 * scattering);

    vec3 cloudColor = mix(cloudAmbientCol, cloudLightCol, cloudLighting);
    cloudColor *= 1.0 - 0.4 * rain;
    cloudColor *= 0.5 - 0.25 * (1.0 - sunSkyVisibility) * (1.0 - rain);
    cloudFaded = clamp(cloudFaded * cloudFaded, 0.0, 1.0); // squared alpha * CLOUD_OPACITY(1.0)

    float voidFade = clamp((cameraPos.y - BEDROCK_LEVEL + 6.0) * 0.125, 0.0, 1.0);
    cloudColor *= voidFade;

    fragColor = vec4(cleanHDR(cloudColor * cloudFaded), 1.0 - cloudFaded);
}