#version 330 core
// MakeUp Ultra Fast 9.4c (clean-room fused Forward+) - opaque/cutout chunk fragment shader.
// Outputs MakeUp's sRGB-space HDR radiance into GL_R11F_G11F_B10F (clamped [0, 50], NO linearization).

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
    // extra[16] = (renderDistBlocks, isHdrPass, hasBloom, sunPathRotDeg)
    // extra[17] = (worldTime % 24000, worldDay, irisSunAngle, irisShadowAngle)
    // extra[18] = (eyeBrightBlock, eyeBrightSky, eyeBrightBlockSmooth, eyeBrightSkySmooth)
    // extra[19] = (fogColorR, fogColorG, fogColorB, centerDepthSmooth)
    // extra[20] = (skyColorR, skyColorG, skyColorB, shadowDist)
    // extra[21] = (upPosViewX, upPosViewY, upPosViewZ, frameTimeCounter)
    // extra[22] = (sunPosViewX, sunPosViewY, sunPosViewZ, packNoiseSize)
    // extra[23] = (shadowLightPosViewX, shadowLightPosViewY, shadowLightPosViewZ, moonPhase)
};

uniform sampler2D u_BlockTex;
uniform sampler2D u_LightTex;
uniform sampler2DShadow uShadowTex;
uniform sampler2D uNoise;
uniform sampler2D uPackNoise;
uniform sampler2D uPackAux;

uniform vec4  u_FogColor;
uniform float u_FogStart;
uniform float u_FogEnd;
uniform int   u_FogShape;
uniform vec2  u_TexCoordShrink;
uniform vec3  u_RegionOffset;
uniform mat4  u_ModelViewMatrix;
uniform mat4  u_ProjectionMatrix;

in vec4  v_Color;
in vec3  v_VanillaLight;
in vec2  v_LightCoord;
in vec2  v_TexCoord;
in vec3  v_WorldRel;
in vec3  v_ShadowClip;
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;
flat in uint v_MatId;

layout(location = 0) out vec4 fragColor;


// MakeUp 9.4c COLOR_SCHEME == 1 ("New shoka"), BLOCKLIGHT_TEMP == 1
const vec3 LIGHT_SUNSET_COLOR   = vec3(1.0, 0.588, 0.3555);
const vec3 LIGHT_DAY_COLOR      = vec3(0.90, 0.84, 0.79);
const vec3 LIGHT_NIGHT_BASE     = vec3(0.04786874, 0.05175001, 0.06112969);

const vec3 ZENITH_SUNSET_COLOR  = vec3(0.143, 0.24394118, 0.36450981);
const vec3 ZENITH_DAY_COLOR     = vec3(0.143, 0.24394118, 0.36450981);
const vec3 ZENITH_NIGHT_BASE    = vec3(0.014, 0.019, 0.025);

const vec3 HORIZON_SUNSET_COLOR = vec3(1.0, 0.648, 0.37824);
const vec3 HORIZON_DAY_COLOR    = vec3(0.65, 0.91, 1.3); // B > 1.0 by design; clips on linToSrgb
const vec3 HORIZON_NIGHT_BASE   = vec3(0.0213, 0.0306, 0.0387);

const vec3 ZENITH_SKY_RAIN_COLOR  = vec3(0.7, 0.85, 1.0);
const vec3 HORIZON_SKY_RAIN_COLOR = vec3(0.35, 0.425, 0.5);

const vec3 WATER_COLOR      = vec3(0.05, 0.1, 0.11);
const vec3 NV_COLOR         = vec3(0.5, 0.8, 1.0);
const vec3 CANDLE_BASELIGHT = vec3(0.27475, 0.17392353, 0.0899);

float sat(float x) { return clamp(x, 0.0, 1.0); }
float muLuma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float muColorAverage(vec3 c) { return (c.r + c.g + c.b) * 0.3333333333; }

float fourthPow(float x) { float x2 = x * x; return x2 * x2; }
float sixthPow(float x)  { float x2 = x * x; return x2 * x2 * x2; }

vec3 safeNorm(vec3 v, vec3 fb) {
    float l2 = dot(v, v);
    return l2 > 1e-12 ? v * inversesqrt(l2) : fb;
}

vec3 cleanHDR(vec3 c) {
    if (isnan(c.r) || isinf(c.r)) c.r = 0.0;
    if (isnan(c.g) || isinf(c.g)) c.g = 0.0;
    if (isnan(c.b) || isinf(c.b)) c.b = 0.0;
    return clamp(c, vec3(0.0), vec3(50.0));
}

// 2x2 coherent Bayer index in [0, 3] and phase in {0.125, 0.375, 0.625, 0.875}.
int bayer2x2Idx(vec2 p) {
    ivec2 ip = ivec2(p) & 1;
    return ip.x + (ip.y << 1);
}

float bayer2x2(vec2 p) {
    const float B[4] = float[4](0.125, 0.625, 0.875, 0.375);
    return B[bayer2x2Idx(p)];
}

struct MuTime {
    float worldTime;
    float dayMoment;
    float dayMixer;
    float nightMixer;
    float dayNightMix;
    float volDayMixer;
    float nightBrightPhase;
};

MuTime evalMuTime() {
    MuTime t;
    t.worldTime = extra[17].x;
    t.dayMoment = (t.worldTime * 0.001) * 0.04166666666666667;
    float dmDay = t.dayMoment - 0.25;
    float dmNight = t.dayMoment - 0.75;
    t.dayMixer   = clamp(-(dmDay * dmDay) * 20.0 + 1.25, 0.0, 1.0);
    t.nightMixer = clamp(-(dmNight * dmNight) * 50.0 + 3.125, 0.0, 1.0);

    if (t.worldTime < 12485.0 || t.worldTime >= 23515.0) {
        t.dayNightMix = 1.0;
    } else if (t.worldTime < 13085.0) {
        t.dayNightMix = 1.0 - (t.worldTime - 12485.0) * 0.0016666666666666668;
    } else if (t.worldTime < 22915.0) {
        t.dayNightMix = 0.0;
    } else {
        t.dayNightMix = (t.worldTime - 22915.0) * 0.0016666666666666668;
    }

    float vd = t.dayMoment * 4.0 - 1.0;
    float vn = t.dayMoment * 4.0 - 3.0;
    t.volDayMixer = max(
        clamp((-fourthPow(vd) + 1.0) * 7.0 + 1.0, 1.0, 8.0),
        clamp((-fourthPow(vn) + 1.0) * 7.0 + 1.0, 1.0, 8.0)
    );

    float mp = floor(extra[23].w + 0.5);
    t.nightBrightPhase = 0.60 + 0.15 * abs(4.0 - mp);
    return t;
}

vec3 dayBlend(MuTime t, vec3 sunset, vec3 day, vec3 night) {
    vec3 dayColor   = mix(sunset, day, t.dayMixer);
    vec3 nightColor = mix(sunset, night, t.nightMixer);
    return mix(dayColor, nightColor, step(0.5, t.dayMoment));
}

float dayBlendFloat(MuTime t, float sunset, float day, float night) {
    return mix(mix(sunset, day, t.dayMixer), mix(sunset, night, t.nightMixer), step(0.5, t.dayMoment));
}

// Per spec §2.3, MakeUp's transposed (rgbToXyz, xyzToRgb) matrix pair multiplies to I to 1.4e-7,
// so rgbToXyz -> mix -> xyzToRgb equals exact IEC sRGB->lin -> mix -> lin->sRGB -> clamp(0, 1).
vec3 muSrgbToLin(vec3 rgb) {
    vec3 mask = vec3(greaterThan(rgb, vec3(0.04045)));
    return mix(rgb * (1.0 / 12.92), pow(max((rgb + vec3(0.055)) * (1.0 / 1.055), vec3(0.0)), vec3(2.4)), mask);
}

vec3 muLinToSrgb(vec3 rgb) {
    vec3 mask = vec3(greaterThan(rgb, vec3(0.0031308)));
    return clamp(mix(rgb * 12.92, 1.055 * pow(max(rgb, vec3(0.0)), vec3(1.0 / 2.4)) - vec3(0.055), mask), vec3(0.0), vec3(1.0));
}

float getIrisNear() { return clipPlanes.x > 1e-4 ? clipPlanes.x : 0.05; }
// Iris 'far' uniform is effectiveRenderDistance * 16 (extra[16].x), NOT getDepthFar() (4x larger).
float getIrisFar()  { return extra[16].x > 1.0 ? extra[16].x : max(clipPlanes.y, 16.0); }

// Fast view-space ray direction from UV in [0, 1] using diagonal gbufferProjectionInverse.
vec3 uvToViewDir(vec2 uv) {
    vec2 ndc = uv * 2.0 - 1.0;
    return vec3(gbufferProjectionInverse[0][0] * ndc.x + gbufferProjectionInverse[3][0],
                gbufferProjectionInverse[1][1] * ndc.y + gbufferProjectionInverse[3][1],
                -1.0);
}

vec3 getSunPosView() {
    vec3 sp = extra[22].xyz;
    if (dot(sp, sp) > 1e-4) return sp;
    return (gbufferModelView * vec4(safeNorm(sunDirWorld.xyz, vec3(0.7, 0.55, 0.45)) * 100.0, 0.0)).xyz;
}

vec3 getShadowLightPosView() {
    vec3 lp = extra[23].xyz;
    if (dot(lp, lp) > 1e-4) return lp;
    return (gbufferModelView * vec4(safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45)) * 100.0, 0.0)).xyz;
}

vec3 getUpVectorView() {
    return safeNorm(gbufferModelView[1].xyz, vec3(0.0, 1.0, 0.0));
}

vec3 evalZenithRgb(MuTime t, float rain) {
    vec3 z = dayBlend(t, ZENITH_SUNSET_COLOR, ZENITH_DAY_COLOR, ZENITH_NIGHT_BASE * t.nightBrightPhase);
    return mix(z, ZENITH_SKY_RAIN_COLOR * muLuma(z), rain);
}

vec3 evalHorizonRgb(MuTime t, float rain) {
    vec3 h = dayBlend(t, HORIZON_SUNSET_COLOR, HORIZON_DAY_COLOR, HORIZON_NIGHT_BASE * t.nightBrightPhase);
    return mix(h, HORIZON_SKY_RAIN_COLOR * muLuma(h), rain);
}

// Closed-form temporal expectation of MakeUp prepare.fsh smoothstep(0, 1, pow(clamp(nu + d, 0, 1), 0.333))
// averaged over uniform d in [-0.03125, +0.03125] (matches AA_TYPE == 2 TAA without single-frame dither noise).
// Antiderivative of 3*x^(2/3) - 2*x is F(x) = 1.8 * x * x^(2/3) - x^2.
float skyMixAntideriv(float x) {
    return x * (1.8 * pow(x, 0.6666667) - x);
}

float evalSkyMixFactor(float nu) {
    if (nu <= -0.03125) return 0.0;
    if (nu >= 0.12) {
        float t = pow(min(nu, 1.0), 0.333);
        return t * t * (3.0 - 2.0 * t);
    }
    float a = max(nu - 0.03125, 0.0);
    float b = nu + 0.03125;
    float fa = (a > 0.0) ? skyMixAntideriv(a) : 0.0;
    return clamp((skyMixAntideriv(b) - fa) * 16.0, 0.0, 1.0);
}

vec3 evalPrepareSkyLin(vec3 nfragpos, vec3 upVec, vec3 horizonLin, vec3 zenithLin) {
    float f = evalSkyMixFactor(dot(nfragpos, upVec));
    return muLinToSrgb(mix(horizonLin, zenithLin, f));
}
vec3 evalCandleColor(float lmX, float fragDist) {
    float x = max(lmX, 0.0);
    vec3 candle = CANDLE_BASELIGHT * (x * sqrt(x) + sixthPow(x * 1.17));
    float held = clamp(playerState.w, 0.0, 1.0);
    if (held > 0.01) {
        float distOffset = (held >= 0.75) ? 0.0 : 0.5;
        float handDist = 1.0 - clamp(fragDist * 0.06666666666666667 + distOffset, 0.0, 1.0);
        vec3 handLight = CANDLE_BASELIGHT * (handDist * sqrt(handDist) + sixthPow(handDist * 1.17));
        candle = max(candle, handLight);
    }
    return clamp(candle, vec3(0.0), vec3(4.0));
}

// Exact shared Bloodstream shadow distortion (matches shaders-v2/sodium_shadow.vsh & MakeUp SHADOW_DIST=0.83).
vec3 projectMakeUpShadow(vec3 shadowClip, vec3 Nworld, vec3 Lworld, float dist3, bool isFol, out float factor, out float NdotL) {
    float dp = dot(Nworld, Lworld);
    NdotL = clamp(isFol ? abs(dp) : dp, 0.0, 1.0);
    vec3 bias = Nworld * min(0.07 + dist3 * 0.005, 0.5) * (2.0 - NdotL);
    vec3 sp = shadowClip + mat3(shadowMatrix) * bias;

    float distBias = shadowParams2.x > 0.001 ? shadowParams2.x : 0.83;
    factor = mix(1.0, length(sp.xy), distBias);
    sp.xy /= max(factor, 1e-4);
    sp.z  *= 0.25; // Must match shaders-v2/sodium_shadow.vsh clip.z *= 0.25
    return sp * 0.5 + 0.5;
}

// MakeUp 9.4c 4-tap rotated soft shadow (SHADOW_TYPE == 1, SHADOW_BLUR == 2.0, 840px map).
// Precomputed 2x2 Bayer rotations eliminate per-pixel sin/cos while matching MakeUp's soft disc.
float sampleMakeUpShadow(vec3 shadowClip, vec3 Nworld, vec3 Lworld, float dist3, bool isFol, int bIdx) {
    if (shadowParams.w <= 0.5 || shadowParams.x <= 1.0 || abs(worldState.w) >= 0.5) return 1.0;

    float factor;
    float NdotL;
    vec3 p = projectMakeUpShadow(shadowClip, Nworld, Lworld, dist3, isFol, factor, NdotL);

    if (p.x <= 0.001 || p.x >= 0.999 || p.y <= 0.001 || p.y >= 0.999 || p.z <= 0.0 || p.z >= 1.0) {
        return 1.0;
    }

    vec2 dc = p.xy * 2.0 - 1.0;
    float d2 = dot(dc, dc);
    float d4 = d2 * d2;
    float shadowDiffuse = clamp(d4 * d4 * d2, 0.0, 1.0);
    if (shadowDiffuse >= 0.9999) return 1.0;

    const float PH[4] = float[4](0.125, 0.625, 0.875, 0.375);
    const vec2 ROT[4] = vec2[4](
        vec2( 0.707107,  0.707107),
        vec2(-0.707107, -0.707107),
        vec2( 0.707107, -0.707107),
        vec2(-0.707107,  0.707107)
    );
    const float BLUR_UV = 2.0 / 840.0;
    float r = PH[bIdx];
    vec2 dir = ROT[bIdx];
    vec2 off1 = dir * (r * BLUR_UV);
    vec2 off2 = vec2(-dir.y, dir.x) * ((1.0 - r) * BLUR_UV);

    float zBias = r * (6.2831853 * 0.00002) + (0.00026 + 0.00040 * (1.0 - NdotL)) * factor * factor + 0.00016;
    float refZ = p.z - zBias;

    float det = 0.25 * (
        texture(uShadowTex, vec3(p.xy + off1, refZ)) +
        texture(uShadowTex, vec3(p.xy - off1, refZ)) +
        texture(uShadowTex, vec3(p.xy + off2, refZ)) +
        texture(uShadowTex, vec3(p.xy - off2, refZ))
    );

    float sv = det * (2.0 - det);
    return clamp(mix(sv, 1.0, shadowDiffuse), 0.0, 1.0);
}

vec3 srgbToLinFast(vec3 c) {
    c = max(c, vec3(0.0));
    return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878);
}

void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) {
        discard;
    }

    // Vanilla passthrough when Bloodstream is inactive (keeps v_Color.a AO/face-shade).
    if (ctrl.w < 0.5) {
        float fogF = smoothstep(u_FogStart, max(u_FogEnd, u_FogStart + 1.0), v_FragDist);
        vec3 base = diff.rgb * v_Color.rgb * v_Color.a * v_VanillaLight;
        vec3 outSrgb = mix(base, u_FogColor.rgb, sat(fogF) * u_FogColor.a);
        fragColor = vec4(extra[16].y > 0.5 ? srgbToLinFast(outSrgb) : outSrgb, diff.a);
        return;
    }

    // Exact MakeUp: oldLighting = false, separateAo = false, ambientOcclusionLevel = 0.0.
    // Ignore v_Color.a completely; operate directly in sRGB space (no linearization).
    vec3 blockColor = diff.rgb * v_Color.rgb;
    float blockLuma = muLuma(blockColor);

    vec3 wRel = v_WorldRel;
    float dist3 = length(wRel);
    vec3 viewPos = (gbufferModelView * vec4(wRel, 1.0)).xyz;
    vec3 viewPosNorm = viewPos / max(dist3, 1e-6);

    // Flat geometric world normal from screen-space derivatives.
    vec3 nc = cross(dFdx(wRel), dFdy(wRel));
    float nl2 = dot(nc, nc);
    vec3 Nworld = nl2 > 1e-12 ? nc * inversesqrt(nl2) : vec3(0.0, 1.0, 0.0);
    // Keep kelp/seagrass (21u) unflipped: MakeUp block.properties excludes kelp/kelp_plant from isFoliage.
    if (!gl_FrontFacing && (v_MatId >= 2u && v_MatId <= 6u)) {
        Nworld = -Nworld;
    }
    vec3 normal = mat3(gbufferModelView) * Nworld;
    float nLen2 = dot(normal, normal);

    MuTime mt = evalMuTime();
    bool overworld = abs(worldState.w) < 0.5;
    float rain = overworld ? sat(worldState.y) : 0.0;
    int eyeInWater = int(floor(playerState.x + 0.5));
    float nightVision = sat(playerState.y);

    // Exact MakeUp lightmap reconstruction (gl_TextureMatrix[1] = (L + 0.5) / 16).
    vec2 lmcoord = ((v_LightCoord * 240.0 + 8.0) * (1.0323886639676114 / 256.0));
    float visibleSky = clamp((lmcoord.y - 0.065) * 1.06951871657754, 0.0, 1.0);
    if (eyeInWater == 1) {
        visibleSky = visibleSky * 0.95 + 0.05;
    }

    vec3 candleColor = evalCandleColor(lmcoord.x, dist3);
    bool isEmissive = (v_MatId == 8u || v_MatId == 9u || v_MatId == 10u || v_MatId == 28u)
                   || (v_MatId == 26u && v_LightCoord.x > 0.3);
    if (isEmissive) {
        candleColor *= blockLuma * 1.5;
    }

    vec3 sunPosView = getSunPosView();
    vec3 astroVector = safeNorm(sunPosView, vec3(0.0, 1.0, 0.0));
    float astroLightStrength;
    if (nLen2 > 0.0001) {
        normal *= inversesqrt(nLen2);
        astroLightStrength = dot(normal, astroVector);
    } else {
        normal = vec3(0.0, 1.0, 0.0);
        astroLightStrength = 1.0;
    }

    float directLightStrength = mix(-astroLightStrength, astroLightStrength, mt.dayNightMix);
    vec3 directLightColor = dayBlend(mt, LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_BASE * mt.nightBrightPhase);
    float omniStrength = ((directLightStrength + 1.0) * 0.25) + 0.75;

    // Foliage IDs in MakeUp: leaves (2), grass/fern (3), flowers/saplings (4), crops (5).
    // Exclude 21u (kelp/kelp_plant are NOT in MakeUp block.properties, preventing glowing underwater kelp).
    bool isFol = (v_MatId >= 2u && v_MatId <= 5u);
    float farDirectLightStrength = clamp(directLightStrength, 0.0, 1.0);
    if (v_MatId != 2u) {
        farDirectLightStrength = farDirectLightStrength * 0.75 + 0.25;
    }
    if (isFol) {
        directLightStrength = sqrt(abs(directLightStrength));
        omniStrength = 1.0;
    } else {
        directLightStrength = clamp(directLightStrength, 0.0, 1.0);
    }

    // 1st rain attenuation (applied BEFORE omniColor per MakeUp spec §6.1).
    directLightColor = mix(directLightColor, ZENITH_SKY_RAIN_COLOR * muLuma(directLightColor) * 0.4, rain);

    vec3 zenithRgb = evalZenithRgb(mt, rain);
    vec3 omniColor = mix(zenithRgb, directLightColor * 0.45, 0.25);
    vec3 omniColorMin = omniColor * (0.030 / max(muColorAverage(omniColor), 0.0001));
    omniColor = max(omniColor, omniColorMin);
    vec3 omniLight = mix(omniColorMin, omniColor, visibleSky) * omniStrength;

    directLightStrength *= visibleSky;
    if (isFol) {
        float clipZ = gbufferProjection[2][2] * viewPos.z + gbufferProjection[3][2];
        directLightStrength = mix(
            directLightStrength,
            farDirectLightStrength,
            clamp(clipZ * (2.0 / 105.0) - 0.5, 0.0, 1.0)
        );
    }

    if (!overworld) {
        vec3 dimAmb = (worldState.w < -0.5) ? vec3(0.45, 0.24, 0.18) : vec3(0.28, 0.26, 0.34);
        omniLight = dimAmb * omniStrength;
        directLightStrength = 0.0;
    }

    // Exact MakeUp MATERIAL_GLOSS (lib/material_gloss_fragment.glsl).
    float lumaFactor = 1.0;
    float lumaPower  = 2.0;
    float glossPower = 6.0;
    float glossFactor = 1.05;
    if (v_MatId == 15u) {
        lumaFactor = 1.35; lumaPower = -1.0; glossPower = 100.0; glossFactor = 1.05;
    } else if (v_MatId == 16u) {
        lumaFactor = 1.0;  lumaPower = 4.0;  glossPower = 6.0;   glossFactor = 1.05;
    } else if (v_MatId == 29u) {
        lumaFactor = 1.0;  lumaPower = 2.0;  glossPower = 3.0;   glossFactor = 0.1;
    }

    float glossTerm = 0.0;
    if (overworld) {
        vec3 astroLightPos = mix(-astroVector, astroVector, mt.dayNightMix);
        if (dot(astroLightPos, normal) > 0.0001) {
            vec3 reflected = reflect(viewPosNorm, normal);
            float align = max(dot(reflected, astroLightPos), 0.0) * 2.0 - 1.0;
            if (align > 0.001) {
                float glossLuma = blockLuma * lumaFactor;
                float finalGlossPower = glossPower;
                if (lumaPower < 0.0) {
                    finalGlossPower = max(finalGlossPower - glossLuma * 73.334, 0.01);
                } else {
                    glossLuma = pow(max(glossLuma, 0.0), lumaPower);
                }
                float gloss = clamp(pow(align, finalGlossPower) * min(lmcoord.y, 1.0) * (1.0 - rain), 0.0, 1.0)
                            * abs(mix(1.0, -1.0, mt.dayNightMix)) * glossFactor;
                glossTerm = gloss * glossLuma;
            }
        }
    }

    float shadowValue = 0.0;
    if (overworld && (directLightStrength > 1e-4 || glossTerm > 1e-4)) {
        vec3 Lworld = safeNorm(mat3(gbufferModelViewInverse) * getShadowLightPosView(),
                               safeNorm(shadowLightDirWorld.xyz, vec3(0.7, 0.55, 0.45)));
        shadowValue = sampleMakeUpShadow(v_ShadowClip, Nworld, Lworld, dist3, isFol, bayer2x2Idx(gl_FragCoord.xy));
    }

    // 2nd rain attenuation on direct light (exact MakeUp spec §6.4).
    vec3 realLight = omniLight
                   + directLightColor * (shadowValue * (directLightStrength + glossTerm) * (1.0 - rain * 0.75))
                   + candleColor;

    // Approximate MakeUp's pre-water deferred DBAO on vertical submerged plants (uOpaqueHdr is
    // captured before final_hdr_fast runs DBAO; excludes horizontal lily pads).
    if (v_MatId == 21u && abs(Nworld.y) < 0.5) {
        realLight *= 0.65;
    }

    blockColor *= mix(realLight, vec3(1.0), nightVision * 0.125);
    blockColor *= mix(vec3(1.0), NV_COLOR, nightVision);

    // Exact MakeUp distance fog (src/fog_vertex.glsl + src/finalcolor.glsl).
    // Compute sRGB->lin sky endpoints only when fog is actually non-zero (~10% of terrain pixels).
    if (eyeInWater == 0) {
        float irisFar = getIrisFar();
        float fogIntensity = max(extra[18].w * 0.004166666666666667, visibleSky);
        float frogArg = clamp(dist3 / irisFar, 0.0, 1.0) * fogIntensity;
        float frogAdjust = (rain < 1e-4) ? sixthPow(frogArg) : pow(max(frogArg, 0.0), mix(6.0, 1.0, rain));
        if (frogAdjust > 1e-4) {
            vec3 fogCol;
            if (overworld) {
                vec2 uv = gl_FragCoord.xy * screenSize.zw;
                vec3 nfp = safeNorm(uvToViewDir(uv), viewPosNorm);
                fogCol = evalPrepareSkyLin(nfp, getUpVectorView(),
                                           muSrgbToLin(evalHorizonRgb(mt, rain)),
                                           muSrgbToLin(zenithRgb));
            } else {
                fogCol = extra[19].rgb;
            }
            blockColor = mix(blockColor, fogCol, min(frogAdjust, 1.0));
        }
    }

    fragColor = vec4(cleanHDR(blockColor), 1.0);
}