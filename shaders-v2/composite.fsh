#version 410 core
// ============================================================================
// Bloodstream v2 - composite.fsh (post-lighting atmosphere + true 3D godrays)
// Fixed sampler units (bound by uniform name from Java):
//   uHdr       = 0  linear HDR scene, .a = rawDepth (RGBA16F)
//   uDepth0    = 3  full-res scene depth (depth probe fallback)
//   uShadowTex = 6  sampler2DShadow (GL_LEQUAL, distortion-matched)
//   uNoise     = 7  blood_noise.png (256x256 tileable: R value, G fBM, B Voronoi, A IGN)
// Output: linear HDR scene with volumetric shafts, multi-layer fog, underwater
// haze + caustics, Nether ember fog, End cosmic fog; rawDepth preserved in .a.
// ============================================================================
in vec2 vUv;
layout(location = 0) out vec4 fragColor;

uniform sampler2D uHdr;
uniform sampler2D uDepth0;
uniform sampler2DShadow uShadowTex;
uniform sampler2D uNoise;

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

const float PI = 3.14159265358979;
const float HDR_MAX = 32.0;

float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 sat3(vec3 x) { return clamp(x, vec3(0.0), vec3(1.0)); }
float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

vec3 srgbToLin(vec3 c) {
    c = clamp(c, vec3(0.0), vec3(1.0));
    return c * c * (0.72 + 0.28 * c);
}
vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}
float linearDepth(float d, float n, float f) {
    return (n * f) / max(f - d * (f - n), 1e-4);
}
vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(HDR_MAX));
}

// ---- Exact Bloodstream v2 shadow distortion (matches shadow.vsh / deferred / water) ----
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}

// Returns shadow visibility (1 = lit, 0 = occluded) at a world-relative-to-camera point.
float shadowVisAt(vec3 worldRelCam) {
    vec3 sc = (shadowMatrix * vec4(worldRelCam, 1.0)).xyz;
    float factor = mix(1.0, length(sc.xy), shadowParams2.x);
    sc.xy = bsDistortShadow(sc.xy, shadowParams2.x);
    sc.z *= 0.25;
    sc = sc * 0.5 + 0.5;
    float biasZ = 0.00045 * factor * factor + 0.00025;
    float zq = sc.z - biasZ;
    if (sc.x <= 0.0 || sc.x >= 1.0 || sc.y <= 0.0 || sc.y >= 1.0 || zq <= 0.0 || zq >= 1.0) {
        return 1.0;
    }
    return texture(uShadowTex, vec3(sc.xy, zq));
}

// Henyey-Greenstein phase, normalized so its spherical average is 1.0 (4*PI * HG).
float hgPhase4pi(float cosT, float g) {
    float g2 = g * g;
    float denom = max(1.0 + g2 - 2.0 * g * cosT, 1e-4);
    return (1.0 - g2) / (denom * sqrt(denom));
}

void main() {
    vec2 uv = clamp(vUv, vec2(0.0), vec2(1.0));
    vec4 hdrS = textureLod(uHdr, uv, 0.0);
    vec3 hdr = max(hdrS.rgb, vec3(0.0));
    // Depth always comes from the dedicated depth copy (R11F HDR targets carry no alpha).
    float rawDepth = textureLod(uDepth0, uv, 0.0).r;
    if (rawDepth <= 0.0) rawDepth = hdrS.a;

    float time = cameraPos.w;
    float aspect = clipPlanes.z > 0.01 ? clipPlanes.z : (screenSize.y > 0.5 ? screenSize.x * screenSize.w : 1.7777778);
    float near = max(clipPlanes.x, 0.01);
    float far = max(clipPlanes.y, near + 1.0);
    float linDepth = linearDepth(rawDepth, near, far);
    bool isSky = rawDepth >= 0.99985;
    float eyeWater = playerState.x;
    float dim = worldState.w;
    float rain = sat(worldState.y);

    // View ray -> world direction (rotation-only modelview inverse).
    vec2 ndc = uv * 2.0 - 1.0;
    vec4 fh = gbufferProjectionInverse * vec4(ndc, 1.0, 1.0);
    float fhw = abs(fh.w) > 1e-6 ? fh.w : 1.0;
    vec3 vDir = fh.xyz / fhw;
    float vzl = abs(vDir.z) > 1e-6 ? abs(vDir.z) : 1.0;
    vec3 vDirN = vDir / vzl;
    vec3 worldRay = safeNorm(mat3(gbufferModelViewInverse) * safeNorm(vDirN, vec3(0.0, 0.0, -1.0)), vec3(0.0, 0.0, -1.0));
    vec3 wRel = mat3(gbufferModelViewInverse) * (vDirN * linDepth);
    float dist = isSky ? far : length(wRel);
    float worldY = cameraPos.y + wRel.y;

    // Shared light state (palette rows are sRGB hex colors -> linearize for HDR).
    vec3 lightDir = safeNorm(shadowLightDirWorld.xyz, vec3(0.0, 0.8, 0.6));
    float isDay = clamp(shadowLightDirWorld.w, 0.0, 1.0);
    vec3 sunColLin = srgbToLin(frame[0].rgb);
    vec3 moonColLin = srgbToLin(frame[1].rgb);
    vec3 sunCream = mix(sunColLin / max(luma(sunColLin), 1e-3), vec3(1.0, 0.97, 0.92), 0.55) * luma(sunColLin);
    vec3 lightCol = mix(moonColLin * frame[1].a, sunCream * frame[0].a, isDay);

    if (dim > -0.5 && dim < 0.5) {
        // ====================================================================
        // OVERWORLD: distance fog + valley mist + Mie forward scatter + rain +
        //            TRUE 3D shadow-map volumetric godrays
        // ====================================================================
        float fogDens = max(frame[5].a, 0.0);
        // fogStart in world blocks (far is the 4x sky depth, ~768 at rd 12).
        float fogStart = clamp(frame[6].a, 0.0, 1.0) * far * 0.22;
        float hMist = sat(style[2].z);
        vec3 fogSlope = srgbToLin(frame[6].rgb);
        vec3 skyHorLin = srgbToLin(frame[5].rgb);

        float cosF = sat(dot(worldRay, lightDir));
        float cf2 = cosF * cosF;
        float cf4 = cf2 * cf2;
        float cf8 = cf4 * cf4;
        float cf16 = cf8 * cf8;
        float cf32 = cf16 * cf16;
        float cf64 = cf32 * cf32;

        // Gentle sun/Mie forward-scatter glow in the fog medium (calibrated: never flashbang).
        float mie = cf4 * 0.035 + cf16 * 0.060 + cf64 * 0.100;
        float sunGlow = 0.0;
        if (sunScreen.z > 0.01) {
            vec2 sdiff = (uv - sunScreen.xy) * vec2(aspect, 1.0);
            float sd = length(sdiff);
            sunGlow = (exp(-sd * 2.2) * 0.35 + exp(-sd * 6.0) * 0.45) * sat(sunScreen.z);
        }

        vec3 fogC = mix(fogSlope, skyHorLin, 0.36) * (0.84 + 0.14 * sat(frame[2].a));
        fogC += lightCol * mie * (1.0 - 0.55 * rain) * 0.32;
        fogC += (lightCol * 0.10 + sunColLin * 0.04) * sunGlow * (1.0 - 0.6 * rain);

        // Rain smoothly shifts the fog palette toward extra[5].rgb (fogRain).
        vec3 rainFog = extra[5].rgb;
        if (dot(rainFog, rainFog) < 1e-5) rainFog = vec3(0.45, 0.50, 0.56);
        rainFog = srgbToLin(rainFog);
        vec3 rainCol = rainFog * (0.86 + 0.14 * cf4) + lightCol * cf8 * 0.05;
        fogC = mix(fogC, rainCol, sat(rain * 0.88));

        // Exponential distance fog (world geometry) vs horizon haze (sky).
        float distFog = 0.0;
        float mistAmt = 0.0;
        if (!isSky) {
            float sd = max(dist - fogStart, 0.0) * fogDens * 0.0180 * (1.0 + 0.55 * rain);
            distFog = 1.0 - exp(-pow(sd, 1.35));
            // Valley mist only builds with real distance so nearby trees (20-50 m) stay crisp.
            float hD = exp(-max(worldY + 2.0, 0.0) * (0.04 + hMist * 0.10));
            mistAmt = hD * (0.25 + 0.75 * hMist) * (1.0 - exp(-max(dist - 14.0, 0.0) * 0.0075)) * 0.62;
        } else {
            float horizon = 1.0 - smoothstep(-0.03, 0.30, worldRay.y);
            distFog = sat(horizon * (0.34 + 0.42 * sat(fogDens / 0.6)) * (0.55 + 0.45 * rain + 0.25 * hMist));
            mistAmt = horizon * hMist * 0.18;
        }

        // Gentle low-altitude valley mist tinted by srgbToLin(frame[6].rgb).
        vec3 mistCol = fogSlope * (0.95 + 0.45 * hMist) + lightCol * (cf16 * 0.12 + cf64 * 0.10) * (1.0 - 0.5 * rain);
        float totalFog = sat(1.0 - (1.0 - distFog) * (1.0 - mistAmt));
        float mistFrac = totalFog > 1e-5 ? sat(mistAmt / totalFog) : 0.0;
        vec3 fogMixed = mix(fogC, mistCol, mistFrac * 0.82);
        fogMixed = mix(fogMixed, rainCol, sat(rain * 0.35 * mistFrac));
        if (totalFog > 0.0005) hdr = mix(hdr, fogMixed, totalFog);

        // ---- TRUE 3D Shadow-Map Volumetric Godrays / Light Shafts ----
        float godrayI = frame[14].a;
        if (godrayI > 0.01 && shadowParams2.z > 0.5 && shadowParams.w > 0.5 && worldState.w == 0.0) {
            int steps = int(clamp(shadowParams2.z, 4.0, 16.0));
            float maxT = min(isSky ? 1.0e6 : linDepth, max(shadowParams.y, 1.0));
            maxT = min(maxT, 192.0);
            if (maxT > 0.25) {
                float dt = maxT / float(steps);
                // IGN + blue-noise dither breaks up marching bands cleanly.
                float ign = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
                float blue = textureLod(uNoise, gl_FragCoord.xy * (1.0 / 256.0), 0.0).a;
                float jitter = fract(ign + blue);

                float accum = 0.0;
                float wsum = 0.0;
                for (int i = 0; i < 16; i++) {
                    if (i >= steps) break;
                    float t = (float(i) + jitter) * dt;
                    vec3 p = worldRay * t;
                    float vis = shadowVisAt(p);
                    float fall = exp(-t * 0.040);
                    accum += vis * fall;
                    wsum += fall;
                }
                float shaft = accum / max(wsum, 1e-4);

                // Directional Henyey-Greenstein shafts: localized near the sun azimuth (plus a
                // faint multi-scatter floor) so they stay crisp golden rays, never a uniform veil.
                float cosT = clamp(dot(worldRay, lightDir), -1.0, 1.0);
                float hg = min(hgPhase4pi(cosT, 0.68), 3.0);
                float phase = 0.10 + 0.90 * hg;
                float dirW = 0.08 + 0.92 * smoothstep(0.25, 0.92, cosT);

                float sunUp = smoothstep(-0.10, 0.06, sunDirWorld.y);
                float upMul = mix(0.35, 1.0, sunUp * isDay + (1.0 - isDay) * 0.75);
                // Strongly prefer open-air gaps between tree shadows (shaft^1.6).
                float shaftC = shaft * shaft * (0.55 + 0.45 * shaft);
                vec3 shaftCol = lightCol * vec3(1.08, 0.90, 0.66) * (shaftC * phase * dirW * godrayI * 0.13 * upMul);
                shaftCol += sunColLin * (sunGlow * godrayI * 0.035 * sunUp * isDay * (0.25 + 0.75 * shaft));
                if (eyeWater > 0.5) shaftCol *= vec3(0.35, 0.72, 0.82) * 0.45;
                hdr += shaftCol;
            }
        }
    } else if (dim < -0.5) {
        // ====================================================================
        // NETHER: thick warm crimson-ember distance fog
        // ====================================================================
        vec3 nf = extra[0].rgb;
        if (dot(nf, nf) < 1e-5) nf = vec3(0.46, 0.10, 0.045);
        nf = srgbToLin(nf);
        float e1 = textureLod(uNoise, uv * vec2(aspect, 1.0) * vec2(1.15, 0.78) + vec2(time * 0.018, -time * 0.024), 0.0).g;
        float e2 = textureLod(uNoise, uv * vec2(aspect, 1.0) * vec2(2.6, 1.9) + vec2(-time * 0.035, time * 0.020), 0.0).r;
        float ember = sat(e1 * 0.80 + e2 * 0.45 - 0.12);
        ember *= ember;
        float flick = 0.86 + 0.14 * sin(time * 3.3 + e1 * 14.0);
        vec3 fogC = nf * (0.92 + 0.50 * e1) * flick + vec3(1.0, 0.30, 0.05) * ember * 0.42;
        float thick;
        if (isSky) {
            thick = 0.55 + 0.35 * (1.0 - smoothstep(-0.10, 0.45, worldRay.y));
        } else {
            thick = 1.0 - exp(-max(dist - 3.0, 0.0) * 0.034);
        }
        hdr = mix(hdr, fogC, sat(thick));
        hdr += vec3(1.0, 0.32, 0.07) * ember * flick * 0.10;
    } else {
        // ====================================================================
        // END: deep cosmic violet atmospheric fog
        // ====================================================================
        vec3 ef = extra[2].rgb;
        if (dot(ef, ef) < 1e-5) ef = vec3(0.13, 0.065, 0.24);
        ef = srgbToLin(ef);
        vec3 es = srgbToLin(extra[1].rgb);
        vec3 ea = srgbToLin(extra[3].rgb);
        float sw1 = textureLod(uNoise, uv * vec2(aspect, 1.0) * 0.80 + vec2(time * 0.008, -time * 0.005), 0.0).g;
        float sw2 = textureLod(uNoise, uv * vec2(aspect, 1.0) * 1.90 - vec2(time * 0.012, time * 0.007) + 0.37, 0.0).r;
        float swirl = sat(sw1 * 0.70 + sw2 * 0.45);
        vec3 fogC = ef * (0.78 + 0.55 * swirl) + es * 0.35 + ea * (swirl * swirl) * 0.22;
        float thick;
        if (isSky) {
            thick = 0.48 + 0.30 * (1.0 - smoothstep(-0.15, 0.45, worldRay.y));
        } else {
            thick = 1.0 - exp(-max(dist - 6.0, 0.0) * 0.022);
        }
        hdr = mix(hdr, fogC, sat(thick));
    }

    // ========================================================================
    // UNDERWATER: dreamy teal-blue Beer-Lambert haze + subtle caustics shimmer
    // ========================================================================
    if (eyeWater > 0.5) {
        float absorb = 1.0 - exp(-dist * 0.070 - 0.02);
        vec3 uwDeep = srgbToLin(frame[10].rgb);
        vec3 uwShallow = srgbToLin(frame[9].rgb);
        vec3 uwBase = mix(uwShallow, uwDeep, 0.62);
        float down = sat(worldRay.y * 0.5 + 0.5);
        vec3 uwCol = uwBase * (0.58 + 0.42 * down) + vec3(0.012, 0.085, 0.115) * (0.65 + 0.35 * down);
        uwCol = mix(uwCol, vec3(0.025, 0.15, 0.20), 0.30);
        float ripple = textureLod(uNoise, uv * vec2(aspect, 1.0) * 1.6 + vec2(time * 0.030, time * 0.022), 0.0).g;
        uwCol *= 0.90 + 0.20 * ripple;
        hdr = mix(hdr, uwCol, sat(absorb));

        // Subtle animated caustics shimmer (Voronoi + fBM from uNoise).
        vec2 cp = uv * vec2(aspect, 1.0) * 3.4 + vec2(time * 0.045, -time * 0.032);
        vec4 c1 = textureLod(uNoise, cp, 0.0);
        vec4 c2 = textureLod(uNoise, cp * 1.73 + vec2(0.37, 0.61) - vec2(time * 0.026, time * 0.041), 0.0);
        float caust = sat(c1.b * 0.65 + c2.b * 0.55 - 0.18);
        caust = caust * caust * (0.55 + 0.45 * c2.g);
        float shimmer = 0.75 + 0.25 * sin(time * 2.1 + c1.r * 12.0 + uv.x * 9.0);
        float caustW = sat(style[1].z + 0.25);
        vec3 caustCol = vec3(0.35, 0.92, 0.88) * (lightCol * 0.35 + vec3(0.20, 0.28, 0.30));
        hdr += caustCol * caust * shimmer * caustW * (1.0 - sat(absorb) * 0.55) * 0.35 * (0.35 + 0.65 * down);
    }

    fragColor = vec4(cleanHDR(hdr), rawDepth);
}
