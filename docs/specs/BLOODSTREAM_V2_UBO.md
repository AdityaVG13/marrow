# Bloodstream v2 Exact Bit-for-Bit Shared Contract (UBO + Shadow Distortion + Material IDs)

## 1. Exact `std140` Uniform Buffer Object (`binding = 0`, 1,792 bytes = 448 floats = 112 `vec4`s)

Every v2 GLSL shader (`sodium_shadow`, `sodium_gbuffer`, `sodium_water`, `deferred`, `composite`, `final`, `flash_final`) includes this EXACT block verbatim (for `#version 330 core`, bind block index 0 via `glUniformBlockBinding(prog, glGetUniformBlockIndex(prog, "BloodUbo"), 0)` AND add `layout(std140) uniform BloodUbo` — note `binding = 0` qualifier in layout requires `#version 420`, so ALWAYS use `layout(std140) uniform BloodUbo { ... };` and call `glUniformBlockBinding(prog, idx, 0)` in Java for strict OpenGL 4.1 Core compatibility!!):

```glsl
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
// Total size = 1792 bytes (448 f32s)
```

## 2. Exact Shadow Distortion Formula (MUST match identically in shadow.vsh, deferred.fsh, water.fsh, composite.fsh!)

```glsl
vec2 bsDistortShadow(vec2 xy, float bias) {
    float len = length(xy);
    float factor = mix(1.0, len, bias);
    return xy / max(factor, 1e-4);
}
// Standard bias = 0.85 (from shadowParams2.x).
// In shadow.vsh:
//   vec4 clip = shadowMatrix * vec4(worldRelCam, 1.0);
//   clip.xy = bsDistortShadow(clip.xy / max(clip.w, 1e-4), shadowParams2.x) * clip.w;
//   clip.z *= 0.25; // prevent near-plane clipping on tall mountains
//   gl_Position = clip;
// When sampling shadowtex0 (sampler2DShadow):
//   vec3 sc = (shadowMatrix * vec4(worldRelCam + normal * normalBias, 1.0)).xyz;
//   float factor = mix(1.0, length(sc.xy), shadowParams2.x);
//   sc.xy /= max(factor, 1e-4);
//   sc.z *= 0.25;
//   sc = sc * 0.5 + 0.5;
//   float biasZ = 0.00045 * factor * factor + 0.00025;
//   float vis = texture(uShadowTex, vec3(sc.xy + offset, sc.z - biasZ));
```

## 3. Exact 5-Bit Material ID Table (`matId = (a_LightAndData[2] >> 3u) & 31u`, ZERO extra vertex bytes in Sodium 0.6.13!)

- `0`  = generic solid terrain
- `1`  = water (waving, refraction, caustics, Fresnel, SSR, GGX)
- `2`  = leaves (waving 3D, subsurface scattering SSS)
- `3`  = grass / fern / foliage (waving anchored at bottom, SSS)
- `4`  = flowers / saplings / double plants (waving anchored, SSS)
- `5`  = crops / wheat / sugarcane / bamboo (waving anchored, SSS)
- `6`  = vines / hanging plants / lichen (waving anchored at top, SSS)
- `7`  = lava / magma (strong warm emissive glow, gentle ripple)
- `8`  = torch / lantern / campfire / fire / candle (strong warm emissive)
- `9`  = glowstone / shroomlight / jack_o_lantern / redstone_lamp / ochre froglight (warm emissive)
- `10` = sea_lantern / beacon / conduit / soul_torch / soul_lantern / verdant froglight (cool aqua emissive)
- `11` = glowing ores (diamond/emerald/gold/iron/copper/lapis/redstone/quartz/nether_gold)
- `12` = ice / packed_ice / blue_ice (frosted translucent/reflective)
- `13` = glass / stained_glass / tinted_glass / panes (clear tinted Fresnel)
- `14` = nether_portal / end_portal / end_gateway (swirling magenta/violet emissive)
- `15` = metals / gems / copper / iron / gold / diamond / netherite / anvil (glossy GGX specular)
- `16` = sand / red_sand / sandstone (warm diffuse, slight sparkle)
- `17` = grass_block / moss / mycelium / podzol (matte organic, mild SSS rim)
- `18` = snow / snow_block / powder_snow (bright crisp, subtle sparkle, smooth soft shadow)
- `19` = wood / logs / planks (matte, subtle wet sheen in rain)
- `20` = stone / deepslate / cobble / brick / granite / diorite / andesite / basalt (strong rain puddles!)
- `21` = kelp / seagrass / sea_pickle / lily_pad (underwater waving!)
- `22` = amethyst / prismarine (crystalline shimmer)
- `23` = end_stone / obsidian / crying_obsidian / respawn_anchor (purple/faint emissive)
- `24` = netherrack / crimson / warped
- `25` = slime / honey (glossy translucent)
- `26` = redstone_wire / repeater / comparator (red emissive)
- `27` = sculk / sculk_catalyst / sensor (subtle teal emissive)
- `28` = end_rod / pearlescent_froglight (bright white-violet emissive)
- `29` = wool / carpet (matte soft)
- `30` = terracotta / concrete (smooth matte, rain sheen)
- `31` = other emissive

## 4. Exact G-Buffer MRT Attachments & Texture Units

- `gbufferFbo`:
  - `COLOR_ATTACHMENT0` = `colortex0` (`GL_RGBA8`): pure unlit albedo (`rgb = diffuse * biomeTint`, `a = 1.0` — NO vanilla lightmap, NO vanilla fog!)
  - `COLOR_ATTACHMENT1` = `colortex1` (`GL_RGBA8` or `GL_RGB10_A2`): `rgb = worldNormal * 0.5 + 0.5`, `a = float(matId) / 31.0`
  - `COLOR_ATTACHMENT2` = `colortex2` (`GL_RGBA8`): `r = blocklight (0..1)`, `g = skylight (0..1)`, `b = vanillaAO (0..1)`, `a = 1.0` (terrain) / `0.0` (sky or entity)
  - `DEPTH_ATTACHMENT` = Minecraft's `main.getDepthTextureId()` (`depthtex0`)
  - Cleared before opaque pass: `colortex0=(0,0,0,0)`, `colortex1=(0.5,1.0,0.5,0)`, `colortex2=(0,1,1,0)`, depth cleared by MC.
- `shadowFbo`: `GL_DEPTH_COMPONENT24` (`shadowtex0`) with `GL_TEXTURE_COMPARE_MODE = GL_COMPARE_REF_TO_TEXTURE`, `GL_TEXTURE_COMPARE_FUNC = GL_LEQUAL`, `GL_LINEAR` filtering, `GL_CLAMP_TO_BORDER` border `1.0`! (Zero color attachment: `glDrawBuffer(GL_NONE); glReadBuffer(GL_NONE);`!)
- `depthtex1`: same depth format as `main.getDepthTextureId()`, blitted right before translucent pass!
- `hdrFbo` (`GL_RGBA16F`, `hdrTex`, `.a = rawDepth`) + `hdrCopyFbo` (`GL_RGBA16F`, `hdrCopyTex`, copied right before `translucent` so `sodium_water` can refract & SSR the lit underwater seabed & terrain with ZERO feedback loop!).
- `bloomQuarterFbo` (`GL_R11F_G11F_B10F`, `w/4 x h/4`) + `bloomEighthFbo` (`GL_R11F_G11F_B10F`, `w/8 x h/8`).

### Fixed Sampler Units across v2 shaders (bind once at link time!):
- `0`: `u_BlockTex` (Sodium) / `uColortex0` (deferred) / `uHdr` (composite/final/bloom_down) / `uColor` (flash)
- `1`: `u_LightTex` (Sodium) / `uColortex1` (deferred)
- `2`: `uColortex2` (deferred)
- `3`: `uDepth0` (deferred/composite — full depth; NOTE: NEVER bind `mainDepthTex` while drawing into `mainFbo`!)
- `4`: `uDepth1` (water/composite — opaque-only depth) / `uBloom` (bloom_up/final)
- `5`: `uHdrCopy` (water — lit opaque scene for refraction & SSR!) / `uBloom` (deferred unused)
- `6`: `uShadowTex` (`sampler2DShadow`, hardware PCF!)
- `7`: `uNoise` (`blood_noise.png`, 256x256 REPEAT)
- `8`: `uTodAtlas` (`blood_tod_atlas.png`, 256x512 CLAMP)
- `9`: `uGradeAtlas` (`blood_grade_atlas.png`, 256x512 CLAMP)