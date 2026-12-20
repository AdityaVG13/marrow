# Bloodstream Master Contract v1 (Standalone Shader Mod Loader + Blood 0.0.13 Compiler)

Bloodstream is a **standalone, Iris-free Minecraft 1.21.1 shader mod loader** (works on NeoForge, Fabric/Quilt, and Forge, plus Paper server-side pack advertiser), paired with a **native Blood 0.0.13 shader compiler & CPU-GPU runtime** (`bloodstream` CLI + `libbloodstream.dylib`).

## 1. Profiles (5)
- `0` = `flash` (alias `turbo`): 1-pass forward `final` only, no bloom FBO, no SSCS/AO, no pre-water blit. `<0.4 ms` GPU.
- `1` = `pulse` (alias `zerocost`, **DEFAULT**): Zero duplicate shadow pass! Depth-reconstructed normals + 4-step SSCS + 4-tap IGN SSAO + sky/clouds/stars/aurora + pre-water reflections/caustics + 6-step godrays + `0.25x` Kawase bloom + 16^3 3D LUT tonemap. Runs inside M4 CPU frame bubble for near-zero FPS drop even at 32 chunks!
- `2` = `artery` (alias `air60`): 8-step SSCS + 6-tap SSAO + richer clouds/SSR + 8-step godrays + crisp `0.25x` bloom + subtle CAS sharpening.
- `3` = `crimson` (alias `faithful`): 12-step long-range SSCS + 8-tap SSAO + full volumetric clouds + full SSR water + 12-step godrays + dual-pass bloom + FXAA + CAS.
- `4` = `overdrive`: RTX / desktop (`adais`) — 16-step SSCS + 12-tap SSAO + ultra clouds + full-res SSR + 16-step godrays + `0.5x` bloom + FXAA + CAS.

## 2. Canonical `.blood` Shaderpack Syntax (`shaders/<NN>_<slug>.blood`)
Clean, typed, Blood-native DSL. Every pack is ONE file (typically 2–4 KB). Line comments start with `//`.
Every section uses `key: value` lines (commas optional, `#RRGGBB` hex colors, floats with decimal point like `1.0`, ints like `1`, bools `true`/`false`, strings `"..."`, bare enum words).

```blood
@pack {
  rank: 1
  id: "complementary-reimagined"
  name: "Complementary Reimagined"
  inspired_by: "Complementary Shaders - Reimagined"
  tagline: "Warm golden light, crisp stylized clouds, luminous clear water"
  category: "stylized"
}
@palette {
  // 4 times of day: dawn (0), noon (6000), sunset (12000), night (18000)
  sun_dawn: #ffb074
  sun_noon: #fff4df
  sun_sunset: #ff7e47
  sun_night: #6e92d4
  sky_zenith_dawn: #4b6fa8
  sky_zenith_noon: #2f7ae5
  sky_zenith_sunset: #3a4278
  sky_zenith_night: #081024
  sky_horizon_dawn: #ffd0a6
  sky_horizon_noon: #a8d8ff
  sky_horizon_sunset: #ff9a62
  sky_horizon_night: #12203f
  ambient_day: #8cb4e6
  ambient_night: #1f3056
  ambient_ground: #5c5346
  fog_day: #b8dcff
  fog_sunset: #ffad78
  fog_night: #0e1933
  fog_rain: #7c8b99
  cloud_lit_day: #fffcf5
  cloud_lit_sunset: #ffbc8a
  cloud_shadow_day: #9eb4cf
  cloud_shadow_night: #17233d
  water_shallow: #29b6b0
  water_deep: #0b4c6e
  torch_color: #ffae52
  shadow_tint: #3a5480
  nether_fog: #4a1712
  nether_ambient: #8f3524
  end_sky: #0e091a
  end_fog: #261642
  end_glow: #b57bff
  aurora_a: #2ef2b8
  aurora_b: #7b61ff
}
@optics {
  sun_intensity: 1.35
  moon_intensity: 0.42
  sun_size: 1.05
  sun_halo: 0.55
  ambient_boost: 0.45
  shadow_strength: 0.72
  sscs_length: 1.0
  ao_strength: 0.55
  torch_intensity: 1.15
  emissive_boost: 1.35
  blocklight_bounce: 0.35
  fog_density: 0.42
  fog_start: 0.18
  fog_height: 0.35
  rain_puddles: 0.50
  cloud_style: blocky       // off | blocky | wispy | cumulus | layered
  cloud_coverage: 0.52
  cloud_density: 0.78
  cloud_softness: 0.35
  cloud_height: 192.0
  cloud_speed: 1.0
  star_intensity: 0.85
  aurora_intensity: 0.45
  water_clarity: 0.68
  water_reflect: 0.62
  water_wave_speed: 1.0
  water_wave_amp: 0.55
  water_caustics: 0.65
  water_fresnel: 0.78
  foliage_wave_amp: 0.55
  foliage_wave_speed: 1.0
  godray_intensity: 0.45
  bloom_threshold: 0.92
  bloom_intensity: 0.34
  tonemap: aces             // vanilla | reinhard | aces | agx | filmic | uncharted2
  exposure: 1.08
  contrast: 1.06
  saturation: 1.12
  vibrance: 0.18
  vignette: 0.16
  cel_bands: 0.0            // 0.0 = off, 3.0..8.0 = quantized stylized bands
  tilt_shift: 0.0           // 0.0 = off, 0.1..1.0 = miniature diorama DOF
  chromatic: 0.0            // 0.0 = off, 0.0..1.0 = subtle lens chroma
}
```
Optional `@hook` block for custom user `.blood` shader logic (compiled by our AST optimizer into GLSL & MSL):
```blood
@hook final {
  fn custom_final(c: vec3, uv: vec2, time: f32) -> vec3 {
    return c
  }
}
```
Any omitted key gets a clean sensible default.

## 3. Shared CPU-GPU LUT & Atlas Layouts (Bit-for-Bit Contract)
Single-pack output (`<out>/`):
- `textures/blood_tod.png` (256 x 16 RGBA8): `u = fract(worldTime / 24000.0)`, 16 rows:
  0=sunColor, 1=moonColor, 2=ambientSky, 3=ambientGround, 4=skyZenith, 5=skyHorizon, 6=fogColor, 7=cloudLit, 8=cloudShadow, 9=waterShallow, 10=waterDeep, 11=torchColor, 12=shadowTint, 13=netherFog, 14=endSky, 15=params(sunI/4, moonI/2, starVis, exposure/4).
- `textures/blood_sky.png` (256 x 64 RGBA8): precomputed Rayleigh+Mie sky (`u = cosTheta*0.5+0.5`, `v = viewY`), sun-noon/golden-hour/night encoded across 4 vertical 16-row bands (0=dawn, 1=noon, 2=sunset, 3=night).
- `textures/blood_noise.png` (256 x 256 RGBA8): tileable 4-ch PCG3D (R=value noise, G=3-oct smooth fBM, B=Voronoi caustics, A=IGN/blue-noise dither).
- `textures/blood_grade.png` (256 x 16 RGBA8): 16x16x16 3D color-grading/tonemap LUT (`x = b*16 + r`, `y = g`).
- `shaders/fullscreen.vsh` (`#version 410 core`)
- `shaders/composite.fsh` (`#version 410 core`)
- `shaders/bloom_down.fsh` (`#version 410 core`)
- `shaders/bloom_up.fsh` (`#version 410 core`)
- `shaders/final.fsh` (`#version 410 core`)
- `shaders/flash_final.fsh` (`#version 410 core`)
- `shaders/bloodstream.metal` (Apple Metal Shading Language — compiles with `xcrun metal` & `tools/metal_bench`)
- `stats.json` (compile_us, input_bytes, output_bytes, alu_naive, alu_blood, tex_naive, tex_blood, passes_naive, passes_blood, reduction_pct, cache_key, profile)

Unified Atlas output (`bloodstream compile-atlas <shaders-dir> -o <out>/`):
- Stacks 32 slots (`0` = vanilla passthrough / identity, `1..30` = Modrinth Top 30 ranked packs, `31` = reserved custom slot):
  - `textures/blood_tod_atlas.png` (256 x 512 RGBA8)
  - `textures/blood_grade_atlas.png` (256 x 512 RGBA8)
  - `textures/blood_noise.png` (256 x 256 RGBA8)
  - `atlas.json` (array of 32 pack descriptors with full numeric RGB/optics so Java's pure fallback `CpuFrameEvaluator` AND the in-game `B` drawer work instantaneously on macOS, Windows `adais`, and Linux!)
  - `shaders/fullscreen.vsh`, `composite.fsh`, `bloom_down.fsh`, `bloom_up.fsh`, `final.fsh`, `flash_final.fsh`, `bloodstream.metal`

## 4. Exact `BloodstreamPipeline` GLSL 410 Core Uniforms (Standalone Loader)
```glsl
// Texture samplers
uniform sampler2D uColor;       // unit 0: main scene color (opaque + translucent)
uniform sampler2D uDepth;       // unit 1: main scene hardware depth
uniform sampler2D uOpaqueColor; // unit 2: pre-translucent color (or uColor if not captured)
uniform sampler2D uOpaqueDepth; // unit 3: pre-translucent depth (or uDepth if not captured)
uniform sampler2D uBloom;       // unit 4: bloom texture (final pass)
uniform sampler2D uNoise;       // unit 5: blood_noise.png (256x256 REPEAT)
uniform sampler2D uGradeAtlas;  // unit 6: blood_grade_atlas.png (256x512 CLAMP)
uniform sampler2D uTodAtlas;    // unit 7: blood_tod_atlas.png (256x512)

// Camera & world matrices
uniform mat4 uInvProj;
uniform mat4 uInvView;          // inverse rotation-only modelview (view -> world-relative)
uniform mat4 uProj;
uniform mat4 uView;             // rotation-only modelview

// Core scalar/vec uniforms
uniform vec4 uScreen;           // (width, height, 1/width, 1/height)
uniform vec4 uCamera;           // (camX, camY, camZ, timeSeconds)
uniform vec4 uWorld;            // (worldTime01 0..1, sunAngleRad, rainStrength, dimension 0=ow/-1=nether/1=end)
uniform vec4 uSunDir;           // (worldSunDir.xyz, isEyeInWater 0/1)
uniform vec4 uSunScreen;        // (sunUV.x, sunUV.y, sunVisible 0..1, near)
uniform vec4 uClip;             // (near, far, thunderStrength, nightVision)

// Engine state & transitions (zero reload!)
uniform vec4 uCtrl;             // (packIdx 0..31, prevPackIdx 0..31, profile 0..4, atlasRows 32.0)
uniform vec4 uSplit;            // (splitX -1=off else 0..1, splitPack 0..31, hasOpaque 0/1, debugMode)
uniform vec4 uTrans;            // (progress 0..1 [1=idle], mode 0..5, maxRadiusBlocks, rimWidth)
uniform vec4 uTransRim;         // (rimR, rimG, rimB, rimGlow)
uniform vec4 uFx;               // (chromaRipple, celOverride, tiltOverride, tonemapOverride)

// CPU-evaluated frame uniforms (computed ONCE/frame by libbloodstream.dylib in ~1 us!)
// uFrame[0..15] = active pack B, uPrevFrame[0..15] = previous pack A
// [0]:  sunColor.rgb, sunIntensity
// [1]:  moonColor.rgb, moonIntensity
// [2]:  ambientSky.rgb, ambientBoost
// [3]:  ambientGround.rgb, shadowStrength
// [4]:  skyZenith.rgb, starIntensity
// [5]:  skyHorizon.rgb, fogDensity
// [6]:  fogColor.rgb, fogStart
// [7]:  cloudLit.rgb, cloudCoverage
// [8]:  cloudShadow.rgb, cloudHeight
// [9]:  waterShallow.rgb, waterClarity
// [10]: waterDeep.rgb, waterReflect
// [11]: torchColor.rgb, emissiveBoost
// [12]: shadowTint.rgb, aoStrength
// [13]: auroraA.rgb, auroraIntensity
// [14]: (exposure, bloomThresh, bloomIntensity, godrayIntensity)
// [15]: (contrast, saturation, vibrance, vignette)
// uStyle[0..3] = active style scalars, uPrevStyle[0..3] = previous style scalars
// [0]: (cloudStyle 0..4, cloudSpeed, cloudDensity, cloudSoftness)
// [1]: (waterWaveSpeed, waterWaveAmp, waterCaustics, waterFresnel)
// [2]: (sunSize, sunHalo, fogHeight, rainPuddles)
// [3]: (celBands, tiltShift, blocklightBounce, tonemapMode)
uniform vec4 uFrame[16];
uniform vec4 uPrevFrame[16];
uniform vec4 uStyle[4];
uniform vec4 uPrevStyle[4];
```

## 5. Exact Blood 0.0.13 Compiler Workspace (`compiler/`)
- `compiler/workspace.blood`: `Workspace { members: ["core", "cli"] }`
- `compiler/core/package.blood`:
  ```blood
  Package {
      name: "bshader_core"
      caps: []
      ffi: Ffi { symbols: ["bshader_*"] }
  }
  ```
- `compiler/cli/package.blood`:
  ```blood
  Package {
      name: "bshader_cli"
      caps: [.Stdio, .Fs, .Env, .Clock]
      deps: [Dep { name: "bshader_core", caps: [] }]
  }
  ```
- Outputs:
  - `compiler/build/bloodstream` (CLI binary, built with `blood build bshader_cli.main --release --opt=3 -o build/bloodstream`)
  - `compiler/build/libbloodstream.dylib` (cdylib, built from `compiler/core` with `blood build bshader_core --cdylib --opt=3 --emit-header ../build/bloodstream.h -o ../build/libbloodstream.dylib`)
- C ABI exports (`@export("bshader_*")` wrapping plain `pub fn`):
  - `bshader_version() -> u32` (returns `1`)
  - `bshader_hash_fnv(src: [u8]) -> u64`
  - `bshader_compile_stats(src: [u8], profile: u32, mut out: [u8]) -> i64` (parses, optimizes, writes compact `stats.json` UTF-8)
  - `bshader_eval_frame(params: [u8], world_time01: f32, rain: f32, dim: i32, knobs: [u8], mut out: [u8]) -> i64` (evaluates exact 80 floats = 320 bytes: 64 floats `uFrame[16]` + 16 floats `uStyle[4]` in little-endian f32 from a packed binary/text `PackSpec`!)
  - `bshader_pack_binary(src: [u8], mut out: [u8]) -> i64` (packs a `.blood` pack into a fixed 512-byte flat binary `PackBlob` for zero-parse sub-microsecond per-frame `bshader_eval_frame` calls!)