#version 330 core
// Bloodstream v2 - Sodium 0.6.13 terrain G-buffer fragment shader (MRT: albedo, normal+matId, light).
// Exact vanilla passthrough when ctrl.w < 0.5; Bloodstream MRT G-buffer when ctrl.w >= 0.5.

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
    // extra[0] = (netherFog.rgb, netherAmbient.r)
    // extra[1] = (endSky.rgb, endGlow.r)
    // extra[2] = (endFog.rgb, endGlow.g)
    // extra[3] = (auroraB.rgb, endGlow.b)
    // extra[4] = (eyeBlockLight, eyeSkyLight, sssStrength, fxaaEnabled)
    // extra[5] = (fogRain.rgb, rainStrength)
};

// ---- Sodium 0.6.13 DefaultShaderInterface + ChunkShaderFogComponent uniforms (kept alive) ----
uniform sampler2D u_BlockTex;    // block atlas
uniform vec2  u_TexCoordShrink;  // kept alive (also active in vertex stage)
uniform vec4  u_FogColor;        // vanilla fog color
uniform float u_FogStart;        // vanilla fog start
uniform float u_FogEnd;          // vanilla fog end

uniform sampler2D u_LightTex;    // kept alive (active in vertex stage)
uniform vec3  u_RegionOffset;    // kept alive (active in vertex stage)
uniform mat4  u_ModelViewMatrix; // kept alive (active in vertex stage)
uniform mat4  u_ProjectionMatrix;// kept alive (active in vertex stage)
uniform int   u_FogShape;        // kept alive (active in vertex stage)

in vec4  v_Color;          // biome tint * vanilla vertex AO
in vec3  v_VanillaLight;   // vanilla lightmap sample (passthrough only)
in vec2  v_LightCoord;     // (blocklight, skylight) normalized [0, 1]
in vec2  v_TexCoord;
in vec3  v_WorldRel;       // camera-relative world position
in float v_MipBias;
in float v_AlphaCutoff;
in float v_FragDist;
flat in uint v_MatId;

layout(location = 0) out vec4 gAlbedo;    // colortex0: unlit albedo (rgb = diffuse * tint, a = 1)
layout(location = 1) out vec4 gNormalMat; // colortex1: world normal * 0.5 + 0.5, a = matId / 31
layout(location = 2) out vec4 gLight;     // colortex2: (blocklight, skylight, 1.0, 1.0 terrain marker)

void main() {
    vec4 diff = texture(u_BlockTex, v_TexCoord, v_MipBias);
    if (v_AlphaCutoff > 0.0 && diff.a < v_AlphaCutoff) {
        discard;
    }

    if (ctrl.w < 0.5) {
        // Exact unmodified vanilla passthrough (opaque/cutout colors with fog).
        float fogFactor = 0.0;
        if (v_FragDist >= u_FogEnd) {
            fogFactor = 1.0;
        } else if (v_FragDist > u_FogStart) {
            fogFactor = smoothstep(u_FogStart, u_FogEnd, v_FragDist);
        }
        gAlbedo = mix(vec4(diff.rgb * v_Color.rgb * v_VanillaLight, diff.a), u_FogColor, fogFactor);
        gNormalMat = vec4(0.5, 1.0, 0.5, 0.0);
        gLight = vec4(0.0, 1.0, 1.0, 0.0);
        return;
    }

    // Bloodstream MRT mode: exact flat world-space geometric normal from screen derivatives.
    vec3 n = cross(dFdx(v_WorldRel), dFdy(v_WorldRel));
    float nl = length(n);
    n = nl > 1e-6 ? (n / nl) : vec3(0.0, 1.0, 0.0);

    // Cross-quad foliage: blend softly toward up to avoid harsh vertical shading seams.
    if (v_MatId == 3u || v_MatId == 4u || v_MatId == 5u) {
        n = normalize(mix(n, vec3(0.0, 1.0, 0.0), 0.7));
    }

    gAlbedo = vec4(diff.rgb * v_Color.rgb, 1.0);
    gNormalMat = vec4(n * 0.5 + 0.5, float(v_MatId) / 31.0);
    gLight = vec4(v_LightCoord.x, v_LightCoord.y, 1.0, 1.0);
}
