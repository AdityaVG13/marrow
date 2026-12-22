#version 410 core
// Bloodstream v4 - Dedicated BSL Shaders v10.1.1 full-res sky pass.
// Clean-room implementation matching docs/specs/parity-bsl.md §3 (GetSkyColor, DrawStars,
// SunGlare underwater, exact vanilla 32x32 sun.png/moon quad in sqrt-space blend,
// and 5-tap upsampled volumetric cloud composite from uSkyClouds).

in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uNoise;      // unit 7
uniform sampler2D uSkyClouds;  // unit 8 (0.5x RGBA16F premultiplied HDR clouds + trans)
uniform sampler2D uPackNoise;  // unit 11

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

const float PI            = 3.14159265358979;
const float TAU           = 6.28318530717959;
const float BEDROCK_LEVEL = -64.0;
const float FOG_DENSITY   = 1.0;
const float HDR_MAX       = 32.0;

const vec2 SUN_ROT_DATA    = vec2(0.766044443119, 0.642787609686); // (cos(-40), -sin(-40))
const vec3 LIGHT_MORNING   = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3 LIGHT_DAY       = vec3(196.0, 220.0, 255.0) * (1.40 / 255.0);
const vec3 LIGHT_EVENING   = vec3(255.0, 160.0,  80.0) * (1.20 / 255.0);
const vec3 AMBIENT_MORNING = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3 AMBIENT_DAY     = vec3(120.0, 172.0, 255.0) * (0.60 / 255.0);
const vec3 AMBIENT_EVENING = vec3(255.0, 204.0, 144.0) * (0.35 / 255.0);
const vec3 SKY_COL_SQRT    = vec3( 96.0, 160.0, 255.0) * (1.00 / 255.0);
const vec3 SKY_COL         = SKY_COL_SQRT * SKY_COL_SQRT;
const vec3 WEATHER_RAIN    = vec3(176.0, 224.0, 255.0) * (1.20 / 255.0);

float safePow(float x, float y) {
    return x > 0.0 ? pow(x, y) : 0.0;
}

float bslLuma(vec3 c) {
    return dot(c, vec3(0.299, 0.587, 0.114));
}

float bslGetNoise(vec2 pos) {
    return fract(sin(dot(pos, vec2(12.9898, 4.1414))) * 43758.5453);
}

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

// Exact vanilla Minecraft 1.21.1 sun.png (32x32 on [-0.30, 0.30]^2 celestial quad):
//   4x4 core (m <= 0.0375):  RGB(255, 255, 217)
//   6x6 ring (m <= 0.05625): RGB(255, 255, 170)
//   8x8 ring (m <= 0.07500): RGB(255, 213,  74)
//   outer glow (m < 0.30):   radial falloff from RGB(40, 40, 16) at r=4.5px to 0 (<=0.5/255 MAE)
vec3 evalVanillaSunTex(vec2 pq, float fw) {
    vec2 ap = abs(pq);
    float m = max(ap.x, ap.y);
    if (m >= 0.30) return vec3(0.0);

    float core4 = 1.0 - smoothstep(0.03750 - fw, 0.03750 + fw, m);
    float core6 = 1.0 - smoothstep(0.05625 - fw, 0.05625 + fw, m);
    float core8 = 1.0 - smoothstep(0.07500 - fw, 0.07500 + fw, m);

    vec3 disc = mix(vec3(1.0, 213.0 / 255.0, 74.0 / 255.0), vec3(1.0, 1.0, 170.0 / 255.0), core6);
    disc = mix(disc, vec3(1.0, 1.0, 217.0 / 255.0), core4);

    if (core8 >= 0.999) return disc;

    float r = length(ap);
    float tg = max(1.0 - r * (1.0 / 0.32), 0.0);
    float tb = max(1.0 - r * (1.0 / 0.28), 0.0);
    float rg = tg > 0.0 ? 0.265 * pow(tg, 1.6) : 0.0;
    float b  = tb > 0.0 ? 0.102 * pow(tb, 1.3) : 0.0;
    // Soft quad-border fade over the final half-texel
    float qFade = 1.0 - smoothstep(0.290, 0.300, m);
    vec3 halo = vec3(rg, rg, b) * qFade;
    return mix(halo, disc, core8);
}

// Vanilla Minecraft moon quad ([-0.20, 0.20]^2, core 8x8 = 0.05 half-width) with 8 phases
vec3 evalVanillaMoonTex(vec2 pq, int moonPhase, float fw) {
    vec2 ap = abs(pq);
    float m = max(ap.x, ap.y);
    if (m >= 0.075) return vec3(0.0);
    float mask = 1.0 - smoothstep(0.050 - fw, 0.050 + fw, m);
    if (mask <= 0.0) {
        float rim = (1.0 - smoothstep(0.062 - fw, 0.062 + fw, m)) * 0.18;
        return vec3(0.72, 0.78, 0.88) * rim;
    }
    vec2 cell = floor((pq + 0.050) * 80.0);
    float crater = mix(0.72, 1.0, bslGetNoise(cell * 1.7 + 3.1));
    float nx = pq.x * 20.0; // -1..1 across moon disc
    float lit = 1.0;
    if (moonPhase == 4) lit = 0.08;
    else if (moonPhase == 1) lit = smoothstep( 0.35,  0.15, nx);
    else if (moonPhase == 2) lit = smoothstep( 0.10, -0.10, nx);
    else if (moonPhase == 3) lit = smoothstep(-0.20, -0.40, nx);
    else if (moonPhase == 5) lit = smoothstep( 0.20,  0.40, nx);
    else if (moonPhase == 6) lit = smoothstep(-0.10,  0.10, nx);
    else if (moonPhase == 7) lit = smoothstep(-0.35, -0.15, nx);
    return vec3(0.86, 0.90, 0.96) * (crater * max(lit, 0.06) * mask);
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec2 ndc = uv * 2.0 - 1.0;
    // Fast diagonal inverse-projection for far-plane ray (exact for standard perspective)
    vec3 vd = vec3(ndc.x * gbufferProjectionInverse[0][0],
                   ndc.y * gbufferProjectionInverse[1][1],
                   gbufferProjectionInverse[2][2] + gbufferProjectionInverse[3][2]);
    float vw = gbufferProjectionInverse[2][3] + gbufferProjectionInverse[3][3];
    if (vw < 0.0) vd = -vd;
    vec3 wRaw = mat3(gbufferModelViewInverse) * vd;
    float wLen2 = dot(wRaw, wRaw);
    vec3 rd = wLen2 > 1e-12 ? (wRaw * inversesqrt(wLen2)) : vec3(0.0, 0.25, 0.96);

    // Non-overworld fallback
    if (abs(worldState.w) >= 0.5) {
        vec3 bg = (worldState.w < -0.5)
                ? pow(max(extra[0].rgb, vec3(1e-7)), vec3(2.2))
                : pow(max(extra[2].rgb, vec3(1e-7)), vec3(2.2));
        fragColor = vec4(cleanHDR(bg), 1.0);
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
    float sa = sin(ang);
    vec3 sunVec = normalize(vec3(-sa, ca * SUN_ROT_DATA.x, ca * SUN_ROT_DATA.y));
    vec3 lightVec = sunVec * ((timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0);

    float sunVisibility    = clamp( sunVec.y * 10.0 + 0.5, 0.0, 1.0);
    float moonVisibility   = clamp(-sunVec.y * 10.0 + 0.5, 0.0, 1.0);
    float sunSkyVisibility = clamp( sunVec.y *  2.0 + 0.5, 0.0, 1.0);
    float eBS              = clamp(extra[18].w * (1.0 / 240.0), 0.0, 1.0);
    float rain             = clamp(worldState.y, 0.0, 1.0);
    float voidFade         = clamp((cameraPos.y - BEDROCK_LEVEL + 6.0) * 0.125, 0.0, 1.0);

    float mefade = 1.0 - clamp(abs(timeAngle - 0.5) * 8.0 - 1.5, 0.0, 1.0);
    float oneMinusTb = max(1.0 - timeBrightness, 0.0);
    float dfade  = 1.0 - oneMinusTb * sqrt(oneMinusTb);

    int moonPhase = clamp(int(floor(extra[23].w + 0.5)), 0, 7);
    float nightMult = 0.3 * (0.5 + 0.125 * abs(float(moonPhase) - 4.0));
    vec3 lightNight = vec3(96.0, 192.0, 255.0) * (nightMult / 255.0);

    vec3 lightSun = mix(mix(LIGHT_MORNING, LIGHT_EVENING, mefade), LIGHT_DAY, dfade);

    // 1. Exact BSL §3.1 GetSkyColor (SKY_GROUND = 2)
    float VoU = clamp(rd.y, -1.0, 1.0);
    float VoL = clamp(dot(rd, sunVec), -1.0, 1.0);

    float exposure = exp2(timeBrightness * 0.75 - 0.75);
    // Note: VoL in [-1, 1] intentionally extrapolates gradientCurve to [2.0, 1.0] (quirk §11.5)
    float gradientCurve = mix(1.50, 1.00, VoL);
    float baseGradient  = exp(-(1.0 - safePow(1.0 - max(VoU, 0.0), gradientCurve)) * (1.0 / 0.35));

    float ground = 1.0;
    float groundVoU = -VoU * 1.015 - 0.015;
    if (groundVoU > 1e-6) {
        float groundDensity = 0.1 * (4.0 - 3.0 * sunSkyVisibility) * (10.0 * rain * rain + 1.0);
        ground = 1.0 - exp(-groundDensity * max(FOG_DENSITY, 0.125) / min(groundVoU, 1.0));
    }

    vec3 sky = SKY_COL * baseGradient;
    sky = sky * inversesqrt(sky * sky + vec3(1.0)) * (exposure * sunSkyVisibility);

    float sunMixT    = 1.0 - timeBrightness * 0.6;
    float sunMix     = safePow((VoL * 0.5 + 0.5) * clamp(1.0 - VoU, 0.0, 1.0), 2.0 - sunSkyVisibility)
                     * (sunMixT * sunMixT * sunMixT);
    float oneMinusAbsU = max(1.0 - abs(VoU), 0.0);
    float horizonMix = (oneMinusAbsU * oneMinusAbsU * sqrt(oneMinusAbsU)) * 0.125;
    float lightMix   = 1.0 - (1.0 - sunMix) * (1.0 - horizonMix);

    vec3 lightSky = pow(max(lightSun, vec3(1e-7)), vec3(4.0 - sunSkyVisibility)) * baseGradient;
    if (rain > 0.001) {
        lightSky /= (vec3(1.0) + lightSky * rain);
    }

    sky = mix(sqrt(max(sky * (1.0 - lightMix), vec3(0.0))), sqrt(max(lightSky, vec3(0.0))), lightMix);
    sky *= sky;

    float maxSunVisibility = max(sunVisibility, sunSkyVisibility);
    if (maxSunVisibility < 0.999) {
        float nightGradient = exp(-max(VoU, 0.0) * (1.0 / 0.65));
        vec3 nightSky = lightNight * lightNight * (nightGradient * exp2(-3.5));
        sky = mix(nightSky, sky, maxSunVisibility * maxSunVisibility);
    }

    if (rain > 0.001) {
        vec3 ambientNight = lightNight * 0.60;
        vec3 ambientSun = mix(mix(AMBIENT_MORNING, AMBIENT_EVENING, mefade), AMBIENT_DAY, dfade);
        vec3 ambRaw = mix(ambientNight, ambientSun, sunVisibility);
        vec3 ambSqrt = mix(ambRaw, bslLuma(ambRaw) * WEATHER_RAIN, rain);
        vec3 ambientCol = ambSqrt * ambSqrt;
        float rainGradient = exp(-max(VoU, 0.0) * (1.0 / 1.50));
        vec3 weatherSky = WEATHER_RAIN * WEATHER_RAIN;
        weatherSky *= bslLuma(ambientCol / max(weatherSky, vec3(1e-6))) * (0.2 * sunSkyVisibility + 0.2);
        sky = mix(sky, weatherSky * rainGradient, rain);
    }

    sky *= ground * voidFade;

    // 2. Exact BSL §3.4 DrawStars
    if (moonVisibility > 0.001 && VoU > 0.0) {
        float t = extra[21].w;
        vec3 planeCoord = rd / max(rd.y + length(rd.xz), 1e-6);
        vec2 coord = planeCoord.xz * 0.4 + cameraPos.xz * 0.0001 + vec2(t * 0.00125, 0.0);
        coord = floor(coord * 1024.0) * (1.0 / 1024.0);
        float mult = sqrt(sqrt(VoU)) * 5.0 * (1.0 - rain) * moonVisibility;
        float star = bslGetNoise(coord) * bslGetNoise(coord + 0.10) * bslGetNoise(coord + 0.23);
        star = clamp(star - 0.8125, 0.0, 1.0) * mult * voidFade;
        star *= smoothstep(-0.997, -0.992, VoL);
        if (star > 0.0) {
            sky += star * pow(max(lightNight, vec3(1e-7)), vec3(0.8));
        }
    }

    // 3. Exact BSL §3.5 SunGlare (underwater only when LIGHT_SHAFT is defined)
    if (abs(playerState.x - 1.0) < 0.5) {
        vec3 lightRaw = mix(lightNight, lightSun, sunVisibility);
        vec3 lightSqrt = mix(lightRaw, bslLuma(lightRaw) * WEATHER_RAIN, rain);
        vec3 lightCol = lightSqrt * lightSqrt;
        float visfactor = mix(0.50, mix(0.25, 0.10, timeBrightness), sunVisibility);
        visfactor = min(visfactor * mix(1.0, 8.0, rain) * 0.1, 0.999);
        float invvis = 1.0 - visfactor;
        float vis = clamp(dot(rd, lightVec) * 0.5 + 0.5, 0.0, 1.0);
        vis = visfactor / max(1.0 - invvis * vis, 1e-4) - visfactor;
        vis = clamp(vis * 1.015 / max(invvis, 1e-4) - 0.015, 0.0, 1.0);
        vis = mix(1.0, vis, 0.03125 * eBS + 0.96875) * (1.0 - rain * eBS * 0.875);
        vis *= shadowFade * voidFade;
        sky += 0.25 * lightCol * vis;
    }

    // Night vision boost (§3.2)
    sky *= 1.0 + clamp(playerState.y, 0.0, 1.0);

    // 4. Exact BSL §3.3 vanilla textured sun & moon (SHADER_SUN_MOON OFF, additive blend in sqrt space)
    float celestialAlpha = 1.0 - rain;
    if (celestialAlpha > 0.001 && (VoL > 0.90 || VoL < -0.99)) {
        float uf = max(VoU * 0.975 + 0.025, 0.0);
        float om = 1.0 - uf;
        float om2 = om * om;
        float om4 = om2 * om2;
        float sunFade = smoothstep(0.0, 1.0, 1.0 - om4 * om4);
        sunFade *= sunFade;
        if (sunFade > 0.0001) {
            // Exact MC + Iris LevelRenderer.renderSky celestial quad axes: Y(-90) * Z(-40) * X(ang)
            vec3 sunT = vec3(0.0, -SUN_ROT_DATA.y, SUN_ROT_DATA.x);
            vec3 sunB = vec3(-ca, -sa * SUN_ROT_DATA.x, -sa * SUN_ROT_DATA.y);
            float fw = 1.25 / max(screenSize.y * abs(gbufferProjection[1][1]) * 0.5, 100.0);
            if (VoL > 0.90) {
                vec2 pq = vec2(dot(rd, sunT), dot(rd, sunB)) / VoL;
                vec3 sunTex = evalVanillaSunTex(pq, fw);
                if (sunTex.r + sunTex.g + sunTex.b > 1e-5) {
                    // sqrt(pow(sunTex, 2.2) * (a * 2.25 * sunFade)) * a == pow(sunTex, 1.1) * (1.5 * a * sqrt(a * sunFade))
                    float sunGain = 1.5 * celestialAlpha * sqrt(celestialAlpha * sunFade);
                    vec3 s = sqrt(max(sky, vec3(0.0))) + pow(max(sunTex, vec3(1e-7)), vec3(1.1)) * sunGain;
                    sky = s * s;
                }
            } else {
                vec2 pq = vec2(dot(rd, sunT), -dot(rd, sunB)) / (-VoL);
                vec3 moonTex = evalVanillaMoonTex(pq, moonPhase, fw);
                if (moonTex.r + moonTex.g + moonTex.b > 1e-5) {
                    vec3 moonLin = pow(max(moonTex, vec3(1e-7)), vec3(2.2)) * (celestialAlpha * 2.25 * sunFade);
                    vec3 desat = bslLuma(moonLin) * pow(max(lightNight, vec3(1e-7)), vec3(1.6)) * 4.0;
                    moonLin = mix(desat, moonLin, sunVisibility);
                    vec3 s = sqrt(max(sky, vec3(0.0))) + sqrt(max(moonLin, vec3(0.0))) * celestialAlpha;
                    sky = s * s;
                }
            }
        }
    }

    // 5. Dense fog override when eye in lava/powder snow (§3.2)
    if (playerState.x > 1.5) {
        sky = (playerState.x > 2.5) ? vec3(0.1, 0.16, 0.2) : vec3(1.0, 0.3, 0.01);
        fragColor = vec4(cleanHDR(sky), 1.0);
        return;
    }

    // 6. Composite half-res volumetric clouds with smooth 5-tap rotated upsample (uSkyClouds uses GL_CLAMP_TO_EDGE)
    if (rd.y > -0.15 || cameraPos.y > 180.0) {
        vec2 ct = 0.78 / max(vec2(textureSize(uSkyClouds, 0)), vec2(1.0));
        vec4 cl = textureLod(uSkyClouds, uv, 0.0) * 0.40
                + textureLod(uSkyClouds, uv + vec2( ct.x,  0.5 * ct.y), 0.0) * 0.15
                + textureLod(uSkyClouds, uv + vec2(-ct.x, -0.5 * ct.y), 0.0) * 0.15
                + textureLod(uSkyClouds, uv + vec2(-0.5 * ct.x,  ct.y), 0.0) * 0.15
                + textureLod(uSkyClouds, uv + vec2( 0.5 * ct.x, -ct.y), 0.0) * 0.15;
        vec3 clRgb = cleanHDR(cl.rgb);
        float clTrans = clamp(cl.a, 0.0, 1.0);
        sky = sky * clTrans + clRgb;
    }

    fragColor = vec4(cleanHDR(sky), 1.0);
}