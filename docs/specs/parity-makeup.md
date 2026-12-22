# MakeUp Ultra Fast 9.4c — Exact Overworld Default Specification (Iris 1.8.12 / MC 1.21.1)

**Source archive (read-only reference):** `bench/mc-run/shaderpacks/MakeUp-UltraFast-9.4c.zip` (MakeUp Ultra Fast `9.4c`, LGPL-3.0, Javier Garduño).
**Runtime target:** Iris `1.8.12` on Minecraft `1.21.1` (`IS_IRIS` defined, `MC_VERSION = 12101`, `DISTANT_HORIZONS` undefined, no `.txt` shaderpack config file).
**Dimension:** Overworld (`minecraft:overworld` → `shaders/world0/` via `shaders/dimension.properties`). Therefore `NETHER`, `THE_END`, `NO_CLOUDY_SKY`, `USE_BASIC_SH`, and `UNKNOWN_DIM` are all **undefined** (unlike root `shaders/*.{vsh,fsh}`, which define `USE_BASIC_SH` → `UNKNOWN_DIM` for unrecognized dimensions).

> **Clean-room note:** This document specifies every constant, directive, coordinate transform, equation, and implementation quirk needed to write an independent clean-room fused Forward+ shader that matches Iris 1.8.12 + MakeUp Ultra Fast 9.4c pixel-for-pixel in the default overworld.

---

## 0. Complete `shaders/lib/config.glsl` Resolution (Default, No `.txt` Config)

When Iris 1.8.12 loads a shaderpack with no `.txt` override file, it does **not** activate any `profile.*` line; it uses the `#define` and `const` values declared in source. By coincidence, MakeUp 9.4c's source defaults are identical to `profile.medium` in `shaders/shaders.properties`.

Every `#define` (active, commented-out, and branch-derived) and every `const` in `shaders/lib/config.glsl` is listed below.

### 0.1 Block / Entity ID Macros (`lib/config.glsl:8-24`)

| Macro | Value | Notes |
|---|---|---|
| `ENTITY_SMALLGRASS` | `10031.0` | Grass, flowers, saplings, seagrass |
| `ENTITY_LOWERGRASS` | `10175.0` | Lower half of 2-tall plants |
| `ENTITY_UPPERGRASS` | `10176.0` | Upper half of 2-tall plants |
| `ENTITY_SMALLENTS` | `10059.0` | Crops (wheat, carrots, potatoes, beetroots) |
| `ENTITY_SMALLENTS_NW` | `10032.0` | Non-waving foliage (sugar cane, corals, nether wart) |
| `ENTITY_LEAVES` | `10018.0` | Leaves |
| `ENTITY_VINES` | `10106.0` | Unused in shaders and absent from `block.properties` |
| `ENTITY_EMMISIVE` | `10089.0` | Emissive blocks (note spelling) |
| `ENTITY_S_EMMISIVE` | `10090.0` | Secondary emissive blocks (note spelling) |
| `ENTITY_F_EMMISIVE` | `10213.0` | Fake emissive (`minecraft:soul_fire`), no shadow |
| `ENTITY_NO_SHADOW_FIRE` | `10214.0` | Fire (`minecraft:fire`), emissive, no shadow |
| `ENTITY_WATER` | `10008.0` | Water & flowing water |
| `ENTITY_PORTAL` | `10090.0` | Same numeric ID as `ENTITY_S_EMMISIVE`; unused by name |
| `ENTITY_STAINED` | `10079.0` | Ice, slime block, stained glass/panes, tinted glass |
| `ENTITY_METAL` | `10400.0` | Metallic glossy blocks |
| `ENTITY_SAND` | `10410.0` | Sand-like glossy blocks |
| `ENTITY_FABRIC` | `10440.0` | Fabric-like glossy blocks (wool, carpet) |

### 0.2 Rain Sky Tint Constants (`lib/config.glsl:27-28`)

| Macro | Default Value |
|---|---|
| `ZENITH_SKY_RAIN_COLOR` | `vec3(0.7, 0.85, 1.0)` |
| `HORIZON_SKY_RAIN_COLOR` | `vec3(0.35, 0.425, 0.5)` |

### 0.3 User Options & Derived Macros (`lib/config.glsl:31-89, 138-325`)

| Macro | Default | Allowed / Meaning |
|---|---|---|
| `REFLECTION_SLIDER` | `2` | `[0 1 2]` (`2` = Raymarching SSR) |
| `REFLECTION` *(derived)* | `1` | From `REFLECTION_SLIDER == 2` |
| `SSR_TYPE` *(derived)* | `1` | From `REFLECTION_SLIDER == 2` (`1` = raymarch; `0` = flipped image) |
| `REFLEX_INDEX` *(derived)* | `0.7` | From `REFLECTION_SLIDER == 2` (`0.45` when `0`) |
| `FOG_ACTIVE` | **defined** (flag) | Fog enabled |
| `NETHER_FOG_DISTANCE` | `1` | `[0 1]` (Nether only) |
| `NETHER_SIGHT` *(derived)* | `min(far / 2, 96)` | Unused in overworld |
| `ACERCADE` | `0` | UI "About" dummy `[0]` |
| `WAVING` | `1` | `[0 1]` Waving foliage on |
| `TINTED_WATER` | `1` | `[0 1]` **Dead macro** (never referenced anywhere in pack) |
| `REFRACTION` | `1` | `[0 1]` Water refraction on |
| `DOF` | **undefined** (`// #define DOF`) | Depth of field off |
| `DOF_STRENGTH` | `0.09` | Unused because `DOF` undefined |
| `AO` | `1` | `[0 1]` Deferred DBAO on |
| `AOSTEPS` | `5` | `[2..11]` DBAO sample pairs |
| `AO_STRENGTH` | `0.70` | `[0.20..0.85]` DBAO strength |
| `AA_TYPE` | `2` | `[0 1 2 3]` (`2` = TAA; no FXAA) |
| `MOTION_BLUR` | **undefined** (`//#define MOTION_BLUR`) | Motion blur off |
| `MOTION_BLUR_STRENGTH` | `1.0` | Unused |
| `MOTION_BLUR_SAMPLES` | `4` | Unused |
| `SUN_REFLECTION` | `1` | `[0 1]` Sun/moon specular on water & glass |
| `SHADOW_TYPE` | `1` | `[0 1]` (`1` = Filtered / soft) |
| `SHADOW_BLUR` | `2.0` | `[0.1..3.0]` Soft shadow disc radius in shadow texels |
| `COLORED_SHADOW` | **defined** (flag) | Translucent-tinted shadows via `shadowtex0` + `shadowcolor0` |
| `WATER_ABSORPTION` | `0.10` | `[0.02..0.80]` Water depth absorption factor |
| `COLOR_SCHEME` | `1` | `[0..7 99]` (`1` = New shoka) |
| `WATER_TEXTURE` | `0` | `[0 1]` (`0` = procedural/flat water, no vanilla water texture) |
| `AVOID_DARK_LEVEL` | `0.030` | `[0.000..0.060]` Minimum `colorAverage(omniColor)` |
| `NIGHT_BRIGHT` | `0.60` | `[0.05..0.70]` Night brightness multiplier base |
| `V_CLOUDS` | `1` | `[0 1 2]` (`1` = Volumetric static; disables vanilla clouds) |
| `CLOUD_VOL_STYLE` | `0` | `[0 1]` (`0` = Natural; `1` = Boxy) |
| `CLOUD_REFLECTION` | **defined** (flag) | Off-screen volumetric cloud reflection on water/glass |
| `END_CLOUDS` | **defined** (flag) | End only |
| `BLACK_ENTITY_FIX` | `0` | `[0 1]` Disabled |
| `BLOOM` | **defined** (flag) | Bloom enabled |
| `BLOOM_SAMPLES` | `3.0` | `[2.0..10.0]` Bloom loop count (×4 taps = 12 taps) |
| `CHROMA_ABER` | `0` | `[0 1]` Chromatic aberration off |
| `CHROMA_ABER_STRENGTH` | `0.04` | Unused |
| `VOL_LIGHT` | `1` | `[0 1 2]` (`1` = Depth-based screen-space godrays; NOT shadow-mapped) |
| `VANILLA_WATER` | **undefined** (`// #define VANILLA_WATER`) | Custom water on |
| `WATER_COLOR_SOURCE` | `0` | `[0 1]` (`0` = shader scheme `WATER_COLOR`) |
| `WATER_TURBULENCE` | `0.9` | `[7.0 1.75 0.9 0.5]` (`0.9` = Medium; **smaller = stronger waves**) |
| `FOG_ADJUST` | `2.0` | `[10.0 8.0 4.0 2.0 1.0]` (`2.0` = Medium) |
| `DEBUG_MODE` | **undefined** (`// #define DEBUG_MODE`) | Debug overlay off |
| `BLOCKLIGHT_TEMP` | `1` | `[0 1 2 3 4]` (`1` = Warm) |
| `MATERIAL_GLOSS` | **defined** (flag) | Subtle directional gloss on solid blocks |
| `DYN_HAND_LIGHT` | **defined** (flag) | Fake dynamic held-item light |
| `RAYMARCH_STEPS` | `10` | SSR raymarch iteration count |
| `CLOUD_PLANE` *(derived)* | `319.0` | From `CLOUD_VOL_STYLE == 0` |
| `CLOUD_PLANE_CENTER` *(derived)* | `375.0` | From `CLOUD_VOL_STYLE == 0` |
| `CLOUD_PLANE_SUP` *(derived)* | `590.0` | From `CLOUD_VOL_STYLE == 0` |
| `CLOUD_STEPS_AVG` | `10` | `[7..16]` Primary cloud raymarch steps (`5` for reflection) |
| `CLOUD_SPEED` | `0` | `[0 1 2]` |
| `CLOUD_HI_FACTOR` *(derived)* | `0.0016666666666666666` (`1/600`) | From `CLOUD_VOL_STYLE == 0`, `CLOUD_SPEED == 0` |
| `CLOUD_LOW_FACTOR` *(derived)* | `0.0002777777777777778` (`1/3600`) | Unused because `V_CLOUDS != 2` |
| `GODRAY_STEPS` | `6` | Unused because `VOL_LIGHT != 2` |
| `CHEAP_GODRAY_SAMPLES` | `4` | Active (`VOL_LIGHT == 1`) |
| `COLOR_BLINDNESS` | **undefined** (`// #define COLOR_BLINDNESS`) | Off |
| `COLOR_BLIND_MODE` | `0` | Unused |
| `SHADOW_DISTANCE_SLIDER` | `1` | `[0 1 2]` (`1` = Medium, `105.0`) |
| `SHADOW_QTY_SLIDER` | `2` | `[1 2 3]` (`2` = Medium, `840`) |
| `SHADOW_LOCK` | `0` | `[0 16 32 64 128 256]` (`0` = pixel-lock off) |
| `SHADOW_CASTING` | **defined** (flag) | Shadows enabled |
| `SHADOW_LIMIT` *(derived)* | `105.0` | Only defined when `NO_SHADOWS` is **not** defined |
| `SHADOW_FIX_FACTOR` *(derived)* | `0.07` | Only defined when `NO_SHADOWS` is **not** defined |
| `SHADOW_DIST` *(derived)* | `0.83` | Only defined when `NO_SHADOWS` is **not** defined |
| `SHADOW_RES` | **undefined** | Only defined in `#else` of `SHADOW_CASTING` (also unused) |
| `TRANSITION_DH_SUP` | **undefined** | Only defined when `DISTANT_HORIZONS` is defined (`0.05`) |
| `TRANSITION_DH_INF` | **undefined** | Only defined when `DISTANT_HORIZONS` is defined (`0.90`) |

### 0.4 Custom-Color Slider Macros (`lib/config.glsl:92-136`)

All 31 macros below are defined, though only `NV_COLOR_*` are active when `COLOR_SCHEME == 1` (the rest are only read when `COLOR_SCHEME == 99`):

| Macro | Default | Macro | Default | Macro | Default |
|---|---:|---|---:|---|---:|
| `LIGHT_SUNSET_COLOR_R` | `1` | `LIGHT_SUNSET_COLOR_G` | `0.59` | `LIGHT_SUNSET_COLOR_B` | `0.35` |
| `LIGHT_DAY_COLOR_R` | `0.90` | `LIGHT_DAY_COLOR_G` | `0.84` | `LIGHT_DAY_COLOR_B` | `0.79` |
| `LIGHT_NIGHT_COLOR_R` | `0.05` | `LIGHT_NIGHT_COLOR_G` | `0.05` | `LIGHT_NIGHT_COLOR_B` | `0.06` |
| `ZENITH_SUNSET_COLOR_R` | `0.14` | `ZENITH_SUNSET_COLOR_G` | `0.24` | `ZENITH_SUNSET_COLOR_B` | `0.36` |
| `ZENITH_DAY_COLOR_R` | `0.14` | `ZENITH_DAY_COLOR_G` | `0.24` | `ZENITH_DAY_COLOR_B` | `0.36` |
| `ZENITH_NIGHT_COLOR_R` | `0.014` | `ZENITH_NIGHT_COLOR_G` | `0.019` | `ZENITH_NIGHT_COLOR_B` | `0.025` |
| `HORIZON_SUNSET_COLOR_R` | `1.0` | `HORIZON_SUNSET_COLOR_G` | `0.65` | `HORIZON_SUNSET_COLOR_B` | `0.38` |
| `HORIZON_DAY_COLOR_R` | `0.65` | `HORIZON_DAY_COLOR_G` | `0.91` | `HORIZON_DAY_COLOR_B` | `1.3` |
| `HORIZON_NIGHT_COLOR_R` | `0.021` | `HORIZON_NIGHT_COLOR_G` | `0.031` | `HORIZON_NIGHT_COLOR_B` | `0.039` |
| `WATER_COLOR_R` | `0.05` | `WATER_COLOR_G` | `0.1` | `WATER_COLOR_B` | `0.11` |
| **`NV_COLOR_R`** *(active)* | **`0.5`** | **`NV_COLOR_G`** *(active)* | **`0.8`** | **`NV_COLOR_B`** *(active)* | **`1.0`** |
| `OMNI_TINT_CUSTOM` | `0.3` | | | | |

---

## 1. Globals, Pipeline Directives, Render Targets & Custom Uniforms

### 1.1 Resolved `const` Directives (`lib/config.glsl:198-319`)

| Directive | Type | Default Value | Iris 1.8.12 Effect |
|---|---|---:|---|
| `sunPathRotation` | `float` | `-25.0` | Rotates celestial & shadow Z/X path by `-25.0°` |
| `shadowIntervalSize` | `float` | `3.0` | Shadow snapping grid (`(float)cam % 3.0 - 1.5`) |
| `shadowMapResolution` | `int` | `840` | Non-power-of-two `840 × 840` shadow map |
| `shadowDistance` | `float` | `105.0` | Ortho half-plane length `105.0` blocks (`[-105, +105]`) |
| `shadowNearPlane` *(Iris default)* | `float` | `-100.05` | Not overridden by pack |
| `shadowFarPlane` *(Iris default)* | `float` | `156.0` | Not overridden by pack |
| `shadowDistanceRenderMul` | `float` | `1.0` | Caps shadow chunk radius via `halfPlaneLength * 1.0 / 16.0` (`6.5625` chunks) |
| `shadowHardwareFiltering` | `bool` | `true` | Enables `GL_COMPARE_REF_TO_TEXTURE` (PCF) on **both** `shadowtex0` and `shadowtex1` |
| `shadowtex1Nearest` | `bool` | `false` | Linear filtering on `shadowtex1` (`shadowtex0Nearest` also defaults `false`) |
| `shadowtex0Mipmap` | `bool` | `false` | No shadow depth mipmaps |
| `shadowtex1Mipmap` | `bool` | `false` | No shadow depth mipmaps |
| `shadowColor0Mipmap` | `bool` | `false` | No shadow color mipmaps |
| `shadowColor1Mipmap` | `bool` | `false` | No shadow color mipmaps |
| `shadowtex0Clear` | `bool` | `false` | **Ignored by Iris 1.8.12** (`PackShadowDirectives` only accepts color clear; depth is cleared to `1.0` every frame) |
| `shadowtex1Clear` | `bool` | `false` | **Ignored by Iris 1.8.12** (copied from `shadowtex0` pre-translucent) |
| `shadowcolor0Clear` | `bool` | `false` | Honored by Iris (`shadowcolor0` is not cleared each frame; only queried where `shadowtex1 != shadowtex0`) |
| `shadowcolor1Clear` | `bool` | `false` | Unused |
| `ambientOcclusionLevel` | `float` | `0.0` | Because `AO == 1` — **disables vanilla Minecraft AO** completely |
| `eyeBrightnessHalflife` | `float` | `3.0` | Exponential smoothing half-life (seconds) for `eyeBrightnessSmooth` |
| `centerDepthHalflife` | `float` | `0.66` | Exponential smoothing half-life (seconds) for `centerDepthSmooth` (unused since `DOF` off) |

### 1.2 `shaders/shaders.properties` Forced Options (Default)

```properties
vignette = false
separateAo = false
oldLighting = false
dynamicHandLight = true
oldHandLight = false
underwaterOverlay = false
sun = true
moon = true
frustum.culling = true
shadow.culling = true
particles.before.deferred = true
clouds = off                                                # V_CLOUDS == 1 > 0
texture.gbuffers.noisetex = textures/water_256_RG_8bit.png
texture.gbuffers.gaux2 = textures/clouds_natural_512_R_8bit.png
texture.deferred.gaux2 = textures/clouds_natural_512_R_8bit.png
program.shadow.enabled = true                               # SHADOW_CASTING defined
program.world0/shadow.enabled = true
```

> **Note:** `oldLighting = false` disables vanilla directional face shading (`0.5 / 0.6 / 0.8 / 1.0`) baked into `gl_Color.rgb`. `separateAo = false` plus `ambientOcclusionLevel = 0.0` means `gl_Color` carries only biome/vertex tint (no AO).

### 1.3 Render Target Formats, Clears, Mipmaps & Custom Textures

Declared in `shaders/common/final_fragment.glsl:16-57` (formats inside `/* ... */` comments, parsed by Iris after `#ifdef` preprocessing), `composite_fragment.glsl:2`, `composite1_fragment.glsl:8`, and `composite2_fragment.glsl:3-10`:

| Index / Name | Legacy Alias | Format (default) | Clear | Mipmap | Role |
|---|---|---|---:|---:|---|
| `colortex0` | `gcolor` | `R8` | `false` | `false` | Unused |
| `colortex1` | `gdepth` | `R11F_G11F_B10F` | `false` | **`true`** (in `composite`) | Main HDR scene color (**no alpha channel!**) |
| `colortex2` | `gnormal` | `R8` | `false` | `false` | Unused (bluenoise lines are commented out) |
| `colortex3` | `composite` | `R11F_G11F_B10F` | `false` | `false` | TAA history (persisted across frames) |
| `colortex4` | `gaux1` | `R11F_G11F_B10F` | `false` | **`true`** (in `composite1`) | Pre-water scene (for SSR/refraction), then bloom source |
| `colortex5` | `gaux2` | `R8` | `false` | `false` | Overridden by `clouds_natural_512_R_8bit.png` in `gbuffers` & `deferred` |
| `colortex6` | `gaux3` | `R16F` | `false` | `false` | Previous-frame scalar `exposure` (persisted across frames) |
| `colortex7` | `gaux4` | `R11F_G11F_B10F` | `false` | `false` | Base sky gradient (written by `prepare`, sampled as fog color) |
| `shadowcolor0` | — | `RGBA8` | `false` | `false` | Translucent shadow caster albedo+alpha |
| `shadowtex0` | — | Depth (`DEPTH`) | *(always cleared)* | `false` | Full shadow depth (opaque + translucent), HW PCF compare |
| `shadowtex1` | — | Depth (`DEPTH`) | *(copied)* | `false` | Opaque-only shadow depth (pre-translucent copy), HW PCF compare |
| `noisetex` | — | `RG8` *(comment ignored by Iris)* | — | `false` | Bound to `water_256_RG_8bit.png` in `gbuffers` |

**Packaged active PNG textures (verified from zip + `.mcmeta`):**

| File | Dimensions | PNG Format | `.mcmeta` | Channel Stats (`0..255`) | SHA-256 |
|---|---|---|---|---|---|
| `shaders/textures/water_256_RG_8bit.png` | `256 × 256` | 8-bit RGB (`color_type=2`) | `blur: true, clamp: false` | R: `[86, 173]` mean `127.5688`; G: `[78, 181]` mean `127.5768`; B: `[0, 0]` | `ef9cbc14ed70f3b6fac8f93c8e26d7cf0c4167f2ee65eea1a03b4b4d2f27db64` |
| `shaders/textures/clouds_natural_512_R_8bit.png` | `512 × 512` | 8-bit Gray (`color_type=0`) | `blur: true, clamp: false` | R: `[0, 253]` mean `127.8632` | `15464859fad1cc5871b9fec2ae289d727cee75b48f881182f47e9f3c33da4d59` |

*(Unused by default: `clouds_blocky_512_R_8bit.png`, `bluenoise_64.png`, `bluenoise_RG_64.png`.)*

### 1.4 Full Overworld Pass Order (`shaders/world0/`)

All shaders start with `#version 120` and `#extension GL_ARB_shader_texture_lod : enable`.

| # | Program (`world0/`) | Extra Defines (V = vert, F = frag) | Common Source | `DRAWBUFFERS` | TAA Jitter? |
|---:|---|---|---|---|---:|
| 1 | `shadow` | V,F: `SHADOW_SHADER` | `shadow_{vertex,fragment}` | `0` (`shadowcolor0`) | No |
| 2 | `prepare` | V: `PREPARE_SHADER`, `NO_SHADOWS`; F: +`SET_FOG_COLOR` | `prepare_{vertex,fragment}` | `17` (`colortex1`, `gaux4`) | No |
| 3 | `gbuffers_skybasic` | V,F: `GBUFFER_SKYBASIC`, `NO_SHADOWS` | `skybasic_{vertex,fragment}` | `1` (`colortex1`) | Yes (`AA_TYPE > 0`) |
| 4 | `gbuffers_skytextured` | V,F: `GBUFFER_SKYTEXTURED`, `NO_SHADOWS` | `skytextured_{vertex,fragment}` | `1` (`colortex1`) | Yes (`AA_TYPE > 0`) |
| 5 | `gbuffers_clouds` | V: `GBUFFER_CLOUDS`, `NO_SHADOWS`; F: +`SPECIAL_TRANS` | `clouds_blocks_*` | *(skipped; `clouds = off` & empty F)* | — |
| 6 | `gbuffers_terrain` | V: `GBUFFER_TERRAIN`, `FOLIAGE_V`, `EMMISIVE_V`; F: `GBUFFER_TERRAIN`, `FOLIAGE_V` | `solid_blocks_*` | `1` | Yes (`AA_TYPE > 1`) |
| 7 | `gbuffers_block` | V,F: `GBUFFER_BLOCK` | `solid_blocks_*` | `1` | Yes |
| 8 | `gbuffers_beaconbeam` | V,F: `GBUFFER_BEACONBEAM` | `solid_blocks_*` | `1` | Yes |
| 9 | `gbuffers_entities` | V: `GBUFFER_ENTITIES`, `CAVEENTITY_V`; F: `GBUFFER_ENTITIES` | `solid_blocks_*` | `1` | Yes |
| 10 | `gbuffers_entities_glowing` | V: `GBUFFER_ENTITIES`, `GBUFFER_ENTITY_GLOW`, `CAVEENTITY_V`; F: `GBUFFER_ENTITIES`, `GBUFFER_ENTITY_GLOW` | `solid_blocks_*` | `1` | Yes |
| 11 | `gbuffers_armor_glint` | V: `GBUFFER_ARMOR_GLINT`, `ENTITY_GLINT`, `SHADER_BASIC`; F: `GBUFFER_ARMOR_GLINT`, `SHADER_BASIC` | `glint_blocks_*` | `1` | Yes |
| 12 | `gbuffers_spidereyes` | V,F: `GBUFFER_SPIDEREYES`, `NO_SHADOWS` | `spidereyes_blocks_*` | `1` | Yes |
| 13 | `gbuffers_damagedblock` | V,F: `NO_SHADOWS`, `GBUFFER_DAMAGE` | `damage_*` | `1` | **No** |
| 14 | `gbuffers_basic` | V: `GBUFFER_BASIC`, `NO_SHADOWS`, `SHADER_LINE`; F: `GBUFFER_BASIC`, `NO_SHADOWS` | `basic_blocks_*` | `1` | Yes |
| 15 | `gbuffers_line` | V: `GBUFFER_LINE`, `NO_SHADOWS`, `SHADER_BASIC`, `SHADER_LINE`; F: `GBUFFER_LINE` | `line_blocks_*` | `1` | Yes |
| 16 | `gbuffers_textured` | V,F: `GBUFFER_TEXTURED` *(particles; before deferred)* | `solid_blocks_*` | `1` | Yes |
| 17 | `gbuffers_hand` | V,F: `GBUFFER_HAND` | `solid_blocks_*` | `1` | Yes |
| 18 | `deferred` | V: `DEFERRED_SHADER`; F: `DEFERRED_SHADER`, `NO_SHADOWS` | `deferred_*` | `14` (`colortex1`, `gaux1`) | No |
| 19 | `gbuffers_water` | V: `WATER_F`; F: `GBUFFER_WATER`, `WATER_F` | `water_blocks_*` | `1` | Yes |
| 20 | `gbuffers_weather` | V: `GBUFFER_WEATHER`; F: `GBUFFER_WEATHER`, `SPECIAL_TRANS` | `solid_blocks_*` | `1` | Yes |
| 21 | `gbuffers_hand_water` | V: `GBUFFER_HAND_WATER`; F: `GBUFFER_HAND_WATER`, `SPECIAL_TRANS` | `solid_blocks_*` | `1` | Yes |
| 22 | `composite` | V,F: `COMPOSITE_SHADER` | `composite_*` | `146` (`colortex1`, `gaux1`, `gaux3`) | No |
| 23 | `composite1` | V,F: `COMPOSITE1_SHADER` | `composite1_*` | `1` (`colortex1`) | No |
| 24 | `composite2` | V: `COMPOSITE2_SHADER`; F: `COMPOSITE2_SHADER`, `NO_SHADOWS` | `composite2_*` | `13` (`colortex1`, `colortex3`) | No |
| 25 | `final` | V: `FINAL_SHADER`; F: `FINAL_SHADER`, `NO_SHADOWS` | `final_*` | Swapchain | No |

*(Iris inherits `gbuffers_terrain_solid`, `gbuffers_terrain_cutout`, `gbuffers_terrain_cutout_mipped`, `gbuffers_textured_lit`, etc. from `gbuffers_terrain` / `gbuffers_textured` with standard alpha-test refs injected via `iris_currentAlphaTest`. `writebuffers.glsl` clamps RGB to `[0.0, 50.0]` and A to `[0.0, 1.0]` for all gbuffers **except** `gbuffers_weather`, `gbuffers_hand_water`, and `gbuffers_clouds` where `SPECIAL_TRANS` / `GBUFFER_HAND_WATER` skips the clamp.)*

### 1.5 Custom Uniforms & `day_blend` Curves (`shaders/shaders.properties:91-230`)

Let `worldTime` $\in [0, 23999]$ (ticks; `0` = sunrise, `6000` = noon, `12000` = sunset, `18000` = midnight):

```glsl
pixelSizeX         = 1.0 / viewWidth
pixelSizeY         = 1.0 / viewHeight
aspectRatioInverse = 1.0 / aspectRatio          // aspectRatio = viewWidth / viewHeight

dayMoment = (worldTime * 0.001) * 0.04166666666666667   // = worldTime / 24000.0

dayMixer   = clamp(-((dayMoment - 0.25)^2) * 20.0 + 1.25,  0.0, 1.0)
nightMixer = clamp(-((dayMoment - 0.75)^2) * 50.0 + 3.125, 0.0, 1.0)

day_vol_mixer      = clamp(((-((dayMoment * 4.0) - 1.0)^4 + 1.0) * 7.0) + 1.0, 1.0, 8.0)
night_vol_mixer    = clamp(((-((dayMoment * 4.0) - 3.0)^4 + 1.0) * 7.0) + 1.0, 1.0, 8.0)
volumetricDayMixer = max(day_vol_mixer, night_vol_mixer)

dayNightMix =
    1.0                                                     if worldTime < 12485 || worldTime >= 23515
    1.0 - (worldTime - 12485) * 0.0016666666666666668       if 12485 <= worldTime < 13085   // 1/600
    0.0                                                     if 13085 <= worldTime < 22915
    (worldTime - 22915) * 0.0016666666666666668             if 22915 <= worldTime < 23515   // 1/600

frameMod    = fmod(frameCounter, 16)                        // integer 0..15
fovYInverse = (1.0 / atan(1.0 / gbufferProjection[1][1])) * 0.5
softLod     = max(0.0, log(max(1.0, viewHeight / 128.0)) / 0.69314718)
```

Exact `dayMixer` / `nightMixer` plateaus:
- `dayMixer == 0.0` at `dayMoment = 0.0, 0.5` (`worldTime = 0, 12000`); `dayMixer == 1.0` for `dayMoment ∈ [0.13819660, 0.36180340]` (`worldTime ∈ [3316.72, 8683.28]`).
- `nightMixer == 0.0` at `dayMoment = 0.5, 1.0` (`worldTime = 12000, 24000`); `nightMixer == 1.0` for `dayMoment ∈ [0.54384472, 0.95615528]` (`worldTime ∈ [13052.27, 22947.73]`).

Reference table:

| `worldTime` | `dayMoment` | `dayMixer` | `nightMixer` | `volumetricDayMixer` | `dayNightMix` |
|---:|---:|---:|---:|---:|---:|
| `0` | `0.000000` | `0.000000` | `0.000000` | `1.000000` | `1.000000` |
| `1000` | `0.041667` | `0.381944` | `0.000000` | `4.624228` | `1.000000` |
| `6000` | `0.250000` | `1.000000` | `0.000000` | `8.000000` | `1.000000` |
| `12000` | `0.500000` | `0.000000` | `0.000000` | `1.000000` | `1.000000` |
| `12485` | `0.520208` | `0.000000` | `0.484789` | `3.003394` | `1.000000` |
| `12785` | `0.532708` | `0.000000` | `0.764217` | `4.005060` | `0.500000` |
| `13085` | `0.545208` | `0.000000` | `1.000000` | `4.847993` | `0.000000` |
| `18000` | `0.750000` | `0.000000` | `1.000000` | `8.000000` | `0.000000` |
| `22915` | `0.954792` | `0.000000` | `1.000000` | `4.847993` | `0.000000` |
| `23215` | `0.967292` | `0.000000` | `0.764217` | `4.005060` | `0.500000` |
| `23515` | `0.979792` | `0.000000` | `0.484789` | `3.003394` | `1.000000` |

**TAA Jitter & Dither Shift (`AA_TYPE == 2 > 0`):**

`taaOffset` repeats a 4-sample pattern 4 times (despite the comment calling it a pentagon):
- `frameMod % 4 == 0`: `(+0.5 * pixelSizeX, +0.5 * pixelSizeY)`
- `frameMod % 4 == 1`: `(-0.5 * pixelSizeX, -0.5 * pixelSizeY)`
- `frameMod % 4 == 2`: `(-0.5 * pixelSizeX, +0.5 * pixelSizeY)`
- `frameMod % 4 == 3`: `(+0.5 * pixelSizeX, -0.5 * pixelSizeY)`

Applied in vertex shaders as `gl_Position.xy += taaOffset * gl_Position.w;` (which shifts NDC by `±0.5 / viewSize`, i.e., `±0.25` pixels).

`ditherShift` lookup table by `frameMod` (`0..15`):

```
[0.0625, 0.4375, 0.875, 0.625, 0.25, 0.8125, 0.125, 0.9375,
 0.3125, 0.5,    0.375, 0.5625, 0.75, 0.6875, 0.1875, 0.0]
```

*(Note: in a single-frame / non-TAA capture, `frameCounter = 0` uses `frameMod = 0`, `ditherShift = 0.0625`, `taaOffset = (+0.5/W, +0.5/H)`.)*

### 1.6 Iris 1.8.12 Celestial & Shadow Matrix Conventions (Verified via `javap`)

- `skyAngle` = Minecraft's `ClientLevel.getTimeOfDay(tickDelta)` (`0.0` at noon, `0.25` at sunset, `0.5` at midnight, `0.75` at sunrise).
- `sunAngle = (skyAngle < 0.75) ? (skyAngle + 0.25) : (skyAngle - 0.75)` (`0.0` at sunrise, `0.25` noon, `0.5` sunset).
- `isDay = (sunAngle <= 0.5)`.
- `shadowAngle = isDay ? sunAngle : (sunAngle - 0.5)`.
- `sunPosition = (gbufferModelView * Ry(-90°) * Rz(sunPathRotation) * Rx(skyAngle * 360°) * vec4(0, +100, 0, 0)).xyz`.
- `moonPosition = -sunPosition` (same transform with `y = -100`).
- `shadowLightPosition = isDay ? sunPosition : moonPosition`.
- `shadowProjection = orthoSymmetric(width = 2 * 105.0, height = 2 * 105.0, near = -100.05, far = 156.0)`.
- `shadowModelView`:
  1. `Rx(+90°) * Rz(-360° * ((shadowAngle < 0.25) ? (shadowAngle + 0.75) : (shadowAngle - 0.25))) * Rx(sunPathRotation)`
  2. Followed by grid-snap translation: `translate((float)camX % 3.0 - 1.5, (float)camY % 3.0 - 1.5, (float)camZ % 3.0 - 1.5)` (using Java truncated remainder `frem`, then subtracting `1.5`).
  *(Note: `sunPosition` switches shadow side at `sunAngle == 0.5` while `dayNightMix` fades smoothly over `worldTime ∈ [12485, 13085]` and `[22915, 23515]`.)*

### 1.7 Shared Utility Functions (`lib/luma.glsl`, `lib/depth.glsl`, `lib/dither.glsl`, `lib/projection_utils.glsl`)

```glsl
float luma(vec3 c)         { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
float colorAverage(vec3 c) { return (c.r + c.g + c.b) * 0.3333333333; }

// NOTE: depth is in [0, 1] and is NOT remapped to 2*depth - 1!
// ld(0) = 2*near/(far+near), ld(1) = 1.0.
float ld(float depth)      { return (2.0 * near) / (far + near - depth * (far - near)); }

vec3 camera_to_screen(vec3 fragpos) {
    vec4 pos = gbufferProjection * vec4(fragpos, 1.0);
    pos /= pos.w;
    return pos.xyz * 0.5 + 0.5;
}
```

**Active dither functions (`AA_TYPE == 2`, `MC_VERSION >= 11300`):**

| Pass | Function Called (with `p = gl_FragCoord.xy`) | Exact Formula |
|---|---|---|
| `prepare`, `gbuffers_water` | `shiftedRDither(p)` | `fract(ditherShift + dot(p, vec2(0.75487766624669276, 0.569840290998)))` |
| `solid_blocks` (terrain/entities/etc.) | `shiftedDither13(p)` | `fract(ditherShift + dot(p, vec2(0.3076923076923077, 0.5384615384615384)))` |
| `deferred`, `composite1` | `shiftedSemiblue(p)` | `q = p + vec2(frameMod * 5.0, frameMod * 15.0); tile = floor(q * 0.25); q = mix(q, q.yx, mod(tile.x + tile.y, 2.0)); fract(ditherShift + dot(vec2(0.75487766624669276, 0.569840290998), q) + hash12(tile))` |
| `composite` | `shiftedDither17(p)` | `fract(ditherShift + dot(p, vec2(0.11764705882352941, 0.4117647058823529)))` |

Where `hash12(pt)`:
```glsl
vec2 r = 0.0002314814814814815 * pt + vec2(0.25, 0.0);
float state = fract(dot(r * r, vec2(3571.0)));
return fract(state * state * 7142.0);
```

---

## 2. Colors & `day_blend` (`lib/color_utils.glsl`, `lib/day_blend.glsl`, `lib/color_conversion.glsl`)

**Color space convention:** MakeUp operates directly in **sRGB-encoded (non-linear) space**. Block/entity textures are never linearized before shading, and `final.fsh` performs **no** gamma encoding after `custom_sigmoid`. The **only** exception is sky gradient interpolation (`prepare`, `water` sky reflection), which converts via `rgbToXyz` → `mix` → `xyzToRgb`.

### 2.1 `dayBlend` / `dayBlendFloat` (`lib/day_blend.glsl`)

```glsl
vec3 dayBlend(vec3 sunset, vec3 day, vec3 night) {
    vec3 dayColor   = mix(sunset, day, dayMixer);
    vec3 nightColor = mix(sunset, night, nightMixer);
    return mix(dayColor, nightColor, step(0.5, dayMoment));
}
// dayBlendFloat has the identical formula on floats.
```

### 2.2 Active Palette (`COLOR_SCHEME == 1`, "New shoka", `BLOCKLIGHT_TEMP == 1`)

```glsl
NIGHT_BRIGHT_PHASE = NIGHT_BRIGHT + (NIGHT_BRIGHT * (abs(4.0 - moonPhase) * 0.25))
                   = 0.60 + 0.15 * abs(4.0 - float(moonPhase))
```

| `moonPhase` | `0` (Full) | `1` | `2` | `3` | `4` (New) | `5` | `6` | `7` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `NIGHT_BRIGHT_PHASE` | `1.20` | `1.05` | `0.90` | `0.75` | `0.60` | `0.75` | `0.90` | `1.05` |

| Macro | Exact Value (`COLOR_SCHEME == 1`) |
|---|---|
| `OMNI_TINT` | `0.25` |
| `LIGHT_SUNSET_COLOR` | `vec3(1.0, 0.588, 0.3555)` |
| `LIGHT_DAY_COLOR` | `vec3(0.90, 0.84, 0.79)` |
| `LIGHT_NIGHT_COLOR` | `vec3(0.04786874, 0.05175001, 0.06112969) * NIGHT_BRIGHT_PHASE` |
| `ZENITH_SUNSET_COLOR` | `vec3(0.143, 0.24394118, 0.36450981)` |
| `ZENITH_DAY_COLOR` | `vec3(0.143, 0.24394118, 0.36450981)` *(identical to sunset)* |
| `ZENITH_NIGHT_COLOR` | `vec3(0.014, 0.019, 0.025) * NIGHT_BRIGHT_PHASE` |
| `HORIZON_SUNSET_COLOR` | `vec3(1.0, 0.648, 0.37824)` |
| `HORIZON_DAY_COLOR` | `vec3(0.65, 0.91, 1.3)` *(B > 1.0!)* |
| `HORIZON_NIGHT_COLOR` | `vec3(0.0213, 0.0306, 0.0387) * NIGHT_BRIGHT_PHASE` |
| `WATER_COLOR` | `vec3(0.05, 0.1, 0.11)` |
| `NV_COLOR` | `vec3(0.5, 0.8, 1.0)` |
| `CANDLE_BASELIGHT` (`BLOCKLIGHT_TEMP == 1`) | `vec3(0.27475, 0.17392353, 0.0899)` |
| `FOG_DENSITY` (`VOL_LIGHT == 1`) | `3.0` |

### 2.3 `rgbToXyz` / `xyzToRgb` (`lib/color_conversion.glsl:1-64`)

```glsl
vec3 rgbToXyz(vec3 rgb) {
    vec3 mask = vec3(greaterThan(rgb, vec3(0.04045)));
    vec3 rgb2 = mix(rgb / 12.92, pow((rgb + 0.055) / 1.055, vec3(2.4)), mask);
    // NOTE: GLSL mat3 is column-major, so both matrices are written TRANSPOSED!
    const mat3 rgbToXyzMatrix = mat3(
        0.4124564, 0.3575761, 0.1804375,
        0.2126729, 0.7151522, 0.0721750,
        0.0193339, 0.1191920, 0.9503041
    );
    return rgbToXyzMatrix * rgb2;
}

vec3 xyzToRgb(vec3 xyz) {
    const mat3 xyzToRgbMatrix = mat3(
         3.2404542, -1.5371385, -0.4985314,
        -0.9692660,  1.8760108,  0.0415560,
         0.0556434, -0.2040259,  1.0572252
    );
    vec3 rgb = xyzToRgbMatrix * xyz;
    vec3 mask = vec3(greaterThan(rgb, vec3(0.0031308)));
    rgb = mix(12.92 * rgb, 1.055 * pow(rgb, vec3(1.0 / 2.4)) - 0.055, mask);
    return clamp(rgb, 0.0, 1.0);
}
```

**Mathematical quirk:** Both matrices are transposed (`M^T` and `(M^-1)^T`). Since `(M^-1)^T * M^T = (M * M^-1)^T = I` (verified to `1.4e-7`), linear interpolation in `rgbToXyz` followed by `xyzToRgb` is mathematically equivalent to **linear-sRGB interpolation** followed by `linearToSrgb` and **`clamp(..., 0.0, 1.0)`** — including `HORIZON_DAY_COLOR.b = 1.3`, which produces `((1.3 + 0.055) / 1.055)^2.4` in linear space, stays saturated near the horizon, and clips to `1.0` on output!

---

## 3. Sky, Stars, Sun & Moon (`prepare`, `gbuffers_skybasic`, `gbuffers_skytextured`)

### 3.1 `src/hi_sky.glsl` & `src/low_sky.glsl` (Shared by `prepare`, `solid_blocks`, `water_blocks`)

```glsl
vec3 ZenithSkyColorRGB = dayBlend(ZENITH_SUNSET_COLOR, ZENITH_DAY_COLOR, ZENITH_NIGHT_COLOR);
ZenithSkyColorRGB = mix(ZenithSkyColorRGB, ZENITH_SKY_RAIN_COLOR * luma(ZenithSkyColorRGB), rainStrength);
zenithSkyColor = rgbToXyz(ZenithSkyColorRGB);

vec3 horizonSkyColorRGB = dayBlend(HORIZON_SUNSET_COLOR, HORIZON_DAY_COLOR, HORIZON_NIGHT_COLOR);
horizonSkyColorRGB = mix(horizonSkyColorRGB, HORIZON_SKY_RAIN_COLOR * luma(horizonSkyColorRGB), rainStrength);
horizonSkyColor = rgbToXyz(horizonSkyColorRGB);
```

### 3.2 Base Sky Gradient — `prepare.{vsh,fsh}`

On `MC_VERSION >= 11604`, the sky gradient is rendered **exclusively** in `prepare` (not `gbuffers_skybasic`) into **both** `colortex1` and `gaux4` (`DRAWBUFFERS:17`). `gaux4` serves as the screen-space fog buffer for the entire frame.

- **Vertex:** computes `zenithSkyColor`, `horizonSkyColor`, and `upVector = normalize(gbufferModelView[1].xyz)`.
- **Fragment:**
  ```glsl
  float dither = (shiftedRDither(gl_FragCoord.xy) - 0.5) * 0.0625;
  vec4 fragpos = gbufferProjectionInverse *
      (vec4(gl_FragCoord.xy * vec2(pixelSizeX, pixelSizeY), gl_FragCoord.z, 1.0) * 2.0 - 1.0);
  vec3 nfragpos = normalize(fragpos.xyz);
  float n_u = clamp(dot(nfragpos, upVector) + dither, 0.0, 1.0);
  vec3 blockColor = mix(horizonSkyColor, zenithSkyColor, smoothstep(0.0, 1.0, pow(n_u, 0.333)));
  blockColor = xyzToRgb(blockColor);
  blockColor = clamp(blockColor, vec3(0.0), vec3(50.0));
  gl_FragData[0] = vec4(blockColor, 1.0); // colortex1
  gl_FragData[1] = vec4(blockColor, 1.0); // gaux4
  ```
  *(Note: `smoothstep(0.0, 1.0, t) = t * t * (3.0 - 2.0 * t)` where `t = n_u^0.333`. `gl_FragCoord.z` on Iris's fullscreen quad is `0.5`, so NDC `z = 0.0`; `normalize(fragpos.xyz)` is equivalent to the camera ray direction in view space. `pow(0.0, 0.333) = 0.0`.)*

Midday clear reference (`worldTime = 6000`, `rainStrength = 0`, `dither = 0`):

| `n_u` | `t = n_u^0.333` | `smoothstep(t)` | `blockColor` (RGB) |
|---:|---:|---:|---|
| `0.00` | `0.0000` | `0.0000` | `(0.65000, 0.91000, 1.00000)` *(B clipped from 1.3)* |
| `0.01` | `0.2158` | `0.1196` | `(0.61536, 0.86323, 1.00000)` |
| `0.05` | `0.3688` | `0.3077` | `(0.55514, 0.78206, 1.00000)` |
| `0.10` | `0.4645` | `0.4469` | `(0.50456, 0.71404, 1.00000)` |
| `0.25` | `0.6303` | `0.6910` | `(0.39576, 0.56849, 0.82042)` |
| `0.50` | `0.7939` | `0.8901` | `(0.26674, 0.39863, 0.58184)` |
| `1.00` | `1.0000` | `1.0000` | `(0.14300, 0.24394, 0.36451)` |

### 3.3 `gbuffers_skybasic.{vsh,fsh}` (`MC_VERSION >= 11604`)

- **Vertex:**
  ```glsl
  gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
  gl_Position.xy += taaOffset * gl_Position.w;
  star_data = vec4(float(gl_Color.r == gl_Color.g && gl_Color.g == gl_Color.b && gl_Color.r > 0.0) * gl_Color.r);
  ```
- **Fragment** (lines 79–93):
  The `mix(background_color, blockColor, blockColor)` is immediately **overwritten** by:
  ```glsl
  blockColor.rgba = vec4(
      texture2D(gaux4, gl_FragCoord.xy * vec2(pixelSizeX, pixelSizeY)).rgb,
      clamp(star_data.a * 2.0, 0.0, 1.0)
  );
  // Clamped to [0, 50] RGB, [0, 1] A -> DRAWBUFFERS:1 (colortex1)
  ```
  **Quirk:** Stars are **not** white; they output the underlying sky color `gaux4.rgb` with alpha `clamp(star_data.a * 2.0, 0.0, 1.0)`. With Minecraft's additive star blend (`SRC_ALPHA, ONE`), stars multiply the night sky by `1 + clamp(2 * star_brightness, 0, 1)` (very faint). The sky dome & void plane have blending disabled, so they simply preserve `gaux4.rgb`.

### 3.4 Sun & Moon — `gbuffers_skytextured.{vsh,fsh}`

- **Vertex:**
  ```glsl
  texcoord  = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
  tintColor = gl_Color;
  float L   = luma(dayBlend(LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_COLOR));
  // VOL_LIGHT == 1 branch:
  sky_luma_correction = 3.5 / ((L * -2.5) + 3.5);
  gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
  gl_Position.xy += taaOffset * gl_Position.w;
  ```
  *(Values of `sky_luma_correction`: sunset `1.888841`, midday `2.541508`, midnight full moon `1.046277`, midnight new moon `1.022615`.)*
- **Fragment:**
  ```glsl
  vec4 blockColor = texture2D(tex, texcoord) * tintColor;
  blockColor.rgb *= sky_luma_correction;
  // Clamped to [0, 50] RGB, [0, 1] A -> DRAWBUFFERS:1 (colortex1), vanilla additive blend
  ```

---

## 4. Clouds (`lib/volumetric_clouds_vertex.glsl`, `lib/volumetric_clouds.glsl`, `gbuffers_clouds`)

### 4.1 `gbuffers_clouds.{vsh,fsh}` (Inactive by Default)

Because `V_CLOUDS == 1`, `shaders.properties` sets `clouds = off`, and `clouds_blocks_fragment.glsl` compiles to an **empty `main()`** on `MC_VERSION > 11300`.
*(For reference only, if `V_CLOUDS == 0`: `blockColor = texture2D(tex, texcoord) * tintColor;`, then `cloudfinalcolor.glsl` for `MC_VERSION < 12106` mixes toward `texture2DLod(gaux4, gl_FragCoord.xy * vec2(pixelSizeX, pixelSizeY), 0.0).rgb` by `clamp(pow(length(viewPos.xz) / (far * 1.66), 1.5), 0.0, 1.0)`.)*

### 4.2 Volumetric Cloud Colors & Threshold (`lib/volumetric_clouds_vertex.glsl`)

Evaluated in `deferred.vsh` and `gbuffers_water.vsh` (`MC_VERSION >= 11300`):

```glsl
umbral = (smoothstep(1.0, 0.0, rainStrength) * 0.3) + 0.25;
// Clear (rain=0): 0.55. Full rain (rain=1): 0.25.

darkCloudColor = dayBlend(ZENITH_SUNSET_COLOR, ZENITH_DAY_COLOR, ZENITH_NIGHT_COLOR);
darkCloudColor = mix(darkCloudColor, ZENITH_SKY_RAIN_COLOR * colorAverage(darkCloudColor), rainStrength);

vec3 cloudColor_aux = mix(
    dayBlend(LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_COLOR * vec3(0.5, 0.6, 0.75)),
    ZENITH_SKY_RAIN_COLOR * colorAverage(darkCloudColor),
    rainStrength
);

cloudColor = mix(
    clamp(mix(vec3(luma(cloudColor_aux)), cloudColor_aux, 0.5) * vec3(1.5), 0.0, 1.4),
    dayBlend(HORIZON_SUNSET_COLOR, HORIZON_DAY_COLOR, HORIZON_NIGHT_COLOR),
    0.3
);
cloudColor = mix(cloudColor, HORIZON_SKY_RAIN_COLOR * luma(cloudColor_aux) * 5.0, rainStrength);

darkCloudColor = mix(darkCloudColor, cloudColor, 0.22);
darkCloudColor = mix(darkCloudColor, dayBlend(cloudColor_aux, darkCloudColor, darkCloudColor), 0.4);
```

*(Note: `darkCloudColor` is already multiplied by `rainStrength` BEFORE being used in `cloudColor_aux`!)*

Clear reference values (`rainStrength = 0`):

| Time | `cloudColor` | `darkCloudColor` |
|---|---|---|
| Sunset (`wt=0, 12000`) | `(1.17087, 0.84897, 0.64598)` | `(0.62148, 0.46143, 0.39806)` |
| Day (`wt=6000`) | `(1.11330, 1.15980, 1.25055)` | `(0.35647, 0.44543, 0.55944)` |
| Night (`wt=18000, mp=0`) | `(0.04203, 0.04986, 0.06210)` | `(0.02235, 0.02875, 0.03706)` |

### 4.3 `get_cloud` Raymarch (`lib/volumetric_clouds.glsl:148-246`)

`get_cloud_old` is **dead code**. Both `deferred.fsh` and `gbuffers_water.fsh` call `get_cloud`.
With defaults (`V_CLOUDS == 1`, `CLOUD_VOL_STYLE == 0`, `VOL_LIGHT == 1`):
- `CLOUD_PLANE = 319.0`, `CLOUD_PLANE_CENTER = 375.0`, `CLOUD_PLANE_SUP = 590.0`
- `dif_inf = 56.0`, `dif_sup = 215.0`, thickness `CLOUD_PLANE_SUP - CLOUD_PLANE = 271.0`
- `dist_aux_coeff = 271.0 * 0.075 = 20.325`
- `dist_aux_coeff_blur = 20.325 * 0.3 = 6.0975`
- `CLOUD_HI_FACTOR = 0.0016666666666666666` (`1/600`)
- UV scale = `0.0002777777777777778` (`1/3600`), so one `512 × 512` tile covers `3600 × 3600` blocks and scrolls diagonally at `(+6, +6)` blocks/sec (`frameTimeCounter * (1/600) * 3600`).

Exact algorithm (runs **only** when `eyeDirection.y > 0.0`; note there is no `base_pos.y < CLOUD_PLANE` guard, so above `y = 319` rays march behind the camera):

```glsl
if (eyeDirection.y > 0.0) {
    float view_y_inv = 1.0 / eyeDirection.y;
    vec3 intersection_pos     = eyeDirection * ((319.0 - base_pos.y) * view_y_inv) + base_pos;
    vec3 intersection_pos_sup = eyeDirection * ((590.0 - base_pos.y) * view_y_inv) + base_pos;

    vec3  increment      = (intersection_pos_sup - intersection_pos) / samples;
    float increment_dist = length(increment);
    float opacity_dist   = 40.65 * view_y_inv;   // dist_aux_coeff * 2.0 * view_y_inv

    float cloud_value = 0.0;
    float density     = 0.0;
    bool  first_contact = true;

    intersection_pos += increment * dither;

    for (int i = 0; i < samples; i++) {
        // gaux2 = clouds_natural_512_R_8bit.png (bilinear, repeat)
        float cv = texture2D(gaux2, intersection_pos.xz * 0.0002777777777777778
                                  + frameTimeCounter * 0.0016666666666666666).r;
        // (No second octave because V_CLOUDS == 1 != 2)
        cv = (cv - umbral) / (1.0 - umbral);

        float surface_inf     = 375.0 - cv * 56.0;
        float surface_sup     = 375.0 + cv * 215.0;
        float cloud_thickness = surface_sup - surface_inf; // = cv * 271.0
        float current_opacity = 0.0;

        if (intersection_pos.y > surface_inf && intersection_pos.y < surface_sup) {
            current_opacity = min(increment_dist, cloud_thickness);
        } else if (cloud_thickness > 0.0 && i > 0) {
            float distance_aux = min(abs(intersection_pos.y - surface_inf),
                                     abs(intersection_pos.y - surface_sup));
            if (distance_aux < 6.0975) {
                float blur_factor = 1.0 - (distance_aux / 6.0975);
                current_opacity = min(blur_factor * increment_dist, cloud_thickness);
            }
        }

        if (current_opacity > 0.0) {
            cloud_value += current_opacity;
            if (first_contact) {
                first_contact = false;
                density = (surface_sup - intersection_pos.y) / 271.0;
            }
        }
        intersection_pos += increment;
    }

    cloud_value = clamp(cloud_value / opacity_dist, 0.0, 1.0);
    density     = clamp(density, 0.0001, 1.0);

    float att_factor = mix(1.0, 0.75, bright * (1.0 - rainStrength));
    // CLOUD_VOL_STYLE == 0 uses sqrt(density) (NOT pow(density, 0.4))
    cloudColor = mix(cloudColor * att_factor, darkCloudColor * att_factor, sqrt(density));
    // Forward-scattering silver-lining halo (uses sqrt(sqrt(x)) = x^0.25)
    cloudColor = mix(cloudColor, cloudColor * 13.0,
                     (1.0 - sqrt(sqrt(cloud_value))) * bright * bright * (1.0 - rainStrength));

    blockColor = mix(blockColor, cloudColor,
                     cloud_value * clamp((eyeDirection.y - 0.06) * 5.0, 0.0, 1.0));
}
```

**Two call sites:**
1. **`deferred.fsh:126-147`** (only when `linearDepth > 0.9999`):
   - `farPlaneClipPos = gbufferModelViewInverse * gbufferProjectionInverse * (vec4(texcoord, 1.0, 1.0) * 2.0 - 1.0);`
   - `eyeDirection = normalize(farPlaneClipPos.xyz);`
   - `float b = dot(eyeDirection, normalize((gbufferModelViewInverse * vec4(sunPosition, 0.0)).xyz));`
   - `bright = clamp(b * b * b, 0.0, 1.0);` *(sun only, no moon halo)*
   - `dither = shiftedSemiblue(gl_FragCoord.xy)`, `base_pos = cameraPosition`, `samples = 10` (`CLOUD_STEPS_AVG`).
   - Also in `deferred.fsh:189-194`, if `isEyeInWater == 1 && linearDepth > 0.9999` (after clouds and AO):
     ```glsl
     blockColor.rgb = mix(
         dayBlendFloat(1.0, 1.0, 0.1) * WATER_COLOR * ((float(eyeBrightnessSmooth.y) * 0.8 + 48.0) * 0.004166666666666667),
         blockColor.rgb,
         max(clamp(eyeDirection.y - 0.1, 0.0, 1.0), rainStrength)
     );
     ```
2. **`gbuffers_water.fsh:196-198`** (reflection, even when `isEyeInWater == 1`):
   - `eyeDirection = normalize((gbufferModelViewInverse * vec4(reflectWaterVector * far, 1.0)).xyz);`
   - `bright = 0.0`, `dither = shiftedRDither(gl_FragCoord.xy)`, `base_pos = worldposition.xyz`, `samples = 5` (`int(CLOUD_STEPS_AVG * 0.5)`).

---

## 5. Fog & Volumetric Light (`src/fog_vertex.glsl`, `src/finalcolor.glsl`, `lib/volumetric_light.glsl`, `composite.{vsh,fsh}`)

### 5.1 Distance Fog (Per-Vertex `fog_vertex.glsl` + Per-Fragment `finalcolor.glsl`)

Applied in `solid_blocks` and `water_blocks` (NOT `prepare`, `skybasic`, `skytextured`, `basic`, `line`, `damage`, `glint`, `spidereyes`).

- **Vertex (`fog_vertex.glsl`):**
  ```glsl
  float fogDensityCoeff   = FOG_DENSITY * FOG_ADJUST; // = 3.0 * 2.0 = 6.0
  float fogIntensityCoeff = max(float(eyeBrightnessSmooth.y) * 0.004166666666666667, visibleSky); // 1/240
  frogAdjust = pow(
      clamp(gl_FogFragCoord / far, 0.0, 1.0) * fogIntensityCoeff,
      mix(6.0, 1.0, rainStrength)
  );
  ```
  where `gl_FogFragCoord = length(viewPos.xyz)` (computed from post-jitter `gl_Position` in `solid_blocks`, and from pre-jitter `gl_ModelViewMatrix * gl_Vertex` in `water_blocks`).
- **Fragment (`finalcolor.glsl`, `MC_VERSION >= 11900`, `FOG_ACTIVE` defined):**
  ```glsl
  vec3 fog_texture = (darknessFactor > 0.01)
      ? vec3(0.0)
      : texture2D(gaux4, gl_FragCoord.xy * vec2(pixelSizeX, pixelSizeY)).rgb;

  if (isEyeInWater == 0 /* && entityId != 10101 in GBUFFER_ENTITIES */) {
      blockColor.rgb = mix(blockColor.rgb, fog_texture, frogAdjust);
  }
  if (blindness > 0.01 || darknessFactor > 0.01) {
      // NOTE: mix factor is NOT clamped! Can go negative for large gl_FogFragCoord.
      blockColor.rgb = mix(blockColor.rgb, vec3(0.0), max(blindness, darknessLightFactor) * gl_FogFragCoord * 0.24);
  }
  ```

### 5.2 Fluid Fog & Darkness Sky Cutout (`composite.fsh:104-127, 211-216`)

Using `d = texture2DLod(depthtex0, texcoord, 0).r`, `linearDepth = ld(d)`, `screen_distance = linearDepth * far * 0.5`:
- **Underwater (`isEyeInWater == 1`):**
  ```glsl
  // Exponent = 4.0 + WATER_ABSORPTION * 4.0 = 4.4
  float waterAbsorption = clamp(1.0 - pow(1.0 - linearDepth, 4.4), 0.0, 1.0);
  // directLightColor from composite.vsh (rain-desaturated, NO 0.4 factor):
  //   dlc = dayBlend(LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_COLOR)
  //   dlc = mix(dlc, ZENITH_SKY_RAIN_COLOR * luma(dlc), rainStrength)
  blockColor.rgb = mix(
      blockColor.rgb,
      WATER_COLOR * dlc * ((float(eyeBrightnessSmooth.y) * 0.8 + 48.0) * 0.004166666666666667),
      waterAbsorption
  );
  ```
- **Lava (`isEyeInWater == 2`):**
  ```glsl
  blockColor = mix(blockColor, vec4(1.0, 0.1, 0.0, 1.0), clamp(sqrt(linearDepth * far * 0.125), 0.0, 1.0));
  ```
- **Blindness / Darkness sky (`MC_VERSION >= 11900`):**
  ```glsl
  if ((blindness > 0.01 || darknessFactor > 0.01) && linearDepth > 0.999) {
      blockColor.rgb = vec3(0.0);
  }
  ```
- **Powder snow (`isEyeInWater == 3`, `BLOOM` defined — runs *after* godrays):**
  ```glsl
  blockColor.rgb = mix(blockColor.rgb, vec3(0.7, 0.8, 1.0) / exposure, clamp(screen_distance, 0.0, 1.0));
  ```

### 5.3 Screen-Space Godrays (`VOL_LIGHT == 1`, `lib/volumetric_light.glsl:103-119`, `composite.{vsh,fsh}`)

By default `VOL_LIGHT == 1` (**depth-based `ssGodrays`**). Shadow-mapped volumetric light (`VOL_LIGHT == 2`) is **inactive** *(see note below)*.

- **Vertex (`composite.vsh:89-109`):**
  ```glsl
  float vol_attenuation = (isEyeInWater == 0) ? 1.0 : (0.1 + float(eyeBrightnessSmooth.y) * 0.002);
  volumetricLightColor  = dayBlend(LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_COLOR) * 1.2 * vol_attenuation;

  astroLightPos = sunPosition * step(0.5, dayNightMix) * 2.0 + moonPosition;
  // Since moonPosition == -sunPosition: +sunPosition when dayNightMix >= 0.5, else moonPosition.

  // NOTE: ROW-VECTOR * matrix (transpose(gbufferProjection) * vec4(astroLightPos, 1.0))!
  vec4 tpos = vec4(astroLightPos, 1.0) * gbufferProjection;
  tpos = vec4(tpos.xyz / tpos.w, 1.0);
  vec2 pos1 = tpos.xy / tpos.z;
  lightpos = pos1 * 0.5 + 0.5;

  modeli_times_projectioni = gbufferModelViewInverse * gbufferProjectionInverse;
  ```
  *(Quirk: because of `vec4 * P`, `pos1 = (x * P[0][0], y * P[1][1]) / (z * P[2][2] - 1.0)` — differs by `~1%` from standard `(P * vec4).xy / -z` because `|z| <= 100`.)*
- **Fragment (`composite.fsh:129-174`):**
  ```glsl
  float dither = shiftedDither17(gl_FragCoord.xy);

  // ssGodrays(dither) with CHEAP_GODRAY_SAMPLES = 4:
  float comp = 1.0 - (near / (far * far));
  vec2 ray_step = (lightpos - texcoord) * 0.2;
  vec2 dither2d = texcoord + ray_step * dither;
  float volumetricLight = 0.0;
  for (int i = 0; i < 4; i++) {
      volumetricLight += step(comp, texture2D(depthtex1, dither2d).x);
      dither2d += ray_step;
  }
  volumetricLight *= 0.25;

  vec3 centerEyeDirection = normalize((modeli_times_projectioni * vec4(0.0, 0.0, 1.0, 1.0)).xyz);
  vec3 eyeDirection       = normalize((modeli_times_projectioni * (vec4(texcoord, 1.0, 1.0) * 2.0 - 1.0)).xyz);
  vec3 auxVector          = normalize((gbufferModelViewInverse * vec4(astroLightPos, 0.0)).xyz);

  float volumetricIntensity = clamp(dot(centerEyeDirection, auxVector), 0.0, 1.0);
  volumetricIntensity *= dot(eyeDirection, auxVector);
  volumetricIntensity = pow(clamp(volumetricIntensity, 0.0, 1.0), volumetricDayMixer)
                      * 0.5 * abs(dayNightMix * 2.0 - 1.0);

  blockColor.rgb = mix(
      blockColor.rgb,
      volumetricLightColor * volumetricLight,
      volumetricIntensity * (volumetricLight * 0.5 + 0.5) * (1.0 - rainStrength)
  );
  ```
  *(Note: `volumetricLight` reads `depthtex1` — opaque depth, ignoring water — and runs only when looking roughly toward the sun/moon because of `dot(centerEyeDirection, auxVector) > 0`.)*

*(Inactive `VOL_LIGHT == 2` reference: `GODRAY_STEPS = 6`, `currentDistance = exp2(i + dither) - 0.6`, break if `> screen_distance`, converts to NDC depth `(far * (d - near)) / (d * (far - near))`, samples `shadow2D(shadowtex0, get_volumetric_pos(viewPos)).r` when `COLORED_SHADOW` is defined (`shadowtex1` otherwise, squared), divides by `6`, `volumetricIntensity = pow(clamp((dot(eyeDir, shadowLightWorld) + 0.5) * 0.666666666666666, 0.0, 1.0), volumetricDayMixer) * 0.6 * abs(dayNightMix * 2.0 - 1.0)`.)*

---

## 6. Terrain, Foliage, Lightmap, Shadows, Gloss & AO

### 6.1 Lightmap & Vertex Lighting (`src/basiccoords_vertex.glsl`, `src/light_vertex.glsl`)

In Iris 1.8.12, `gl_MultiTexCoord1.xy` carries `(blockLight << 4, skyLight << 4)` in `[0, 240]`, and `gl_TextureMatrix[1]` maps `L` to `(L + 8) / 256 = (level + 0.5) / 16` (`0.03125` at level 0, `0.96875` at level 15).

```glsl
texcoord = (gl_TextureMatrix[0] * gl_MultiTexCoord0).xy;
lmcoord  = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy * 1.0323886639676114; // 255.0 / 247.0
// NOTE: At level 15, lmcoord = 0.96875 * (255/247) = 1.0001265 (NOT clamped for lmcoord.x!).

vec2 illumination = lmcoord;
illumination.y = max(illumination.y - 0.065, 0.0) * 1.06951871657754; // 1.0 / 0.935
visibleSky = clamp(illumination.y, 0.0, 1.0);
if (isEyeInWater == 1) {
    visibleSky = visibleSky * 0.95 + 0.05;
}

// Blocklight (candleColor):
candleColor = CANDLE_BASELIGHT * (illumination.x * sqrt(illumination.x) + sixthPow(illumination.x * 1.17));

// Dynamic hand light (DYN_HAND_LIGHT defined; item IDs from item.properties):
if (heldItemId == 11001 || heldItemId2 == 11001 || heldItemId == 11002 || heldItemId2 == 11002) {
    float distanceOffset = (heldItemId == 11001 || heldItemId2 == 11001) ? 0.0 : 0.5;
    float handDistance   = 1.0 - clamp(gl_FogFragCoord * 0.06666666666666667 + distanceOffset, 0.0, 1.0); // 1/15
    vec3  handLight      = CANDLE_BASELIGHT * (handDistance * sqrt(handDistance) + sixthPow(handDistance * 1.17));
    candleColor = max(candleColor, handLight);
}
candleColor = clamp(candleColor, vec3(0.0), vec3(4.0));
```

Reference lightmap table (`raw = (L + 0.5) / 16`):

| `L` | `lmcoord` | `visibleSky` (air) | `cf` (`x^1.5 + (1.17x)^6`) | `candleColor` (RGB) |
|---:|---:|---:|---:|---|
| `0` | `0.03226` | `0.00000` | `0.00579` | `(0.00159, 0.00101, 0.00052)` |
| `4` | `0.29036` | `0.24103` | `0.15800` | `(0.04341, 0.02748, 0.01420)` |
| `8` | `0.54846` | `0.51707` | `0.47599` | `(0.13078, 0.08279, 0.04279)` |
| `12` | `0.80655` | `0.79311` | `1.43053` | `(0.39304, 0.24880, 0.12860)` |
| `14` | `0.93560` | `0.93113` | `2.62551` | `(0.72136, 0.45664, 0.23603)` |
| `15` | `1.00013` | `1.00000` | `3.56730` | `(0.98012, 0.62044, 0.32070)` |

**Direct & ambient (`omniLight`) calculation (`src/light_vertex.glsl:36-135`):**

```glsl
vec3 astroVector = normalize(sunPosition);
vec3 normal = gl_NormalMatrix * gl_Normal;
float astroLightStrength;
if (dot(normal, normal) > 0.0001) {
    normal = normalize(normal);
    astroLightStrength = dot(normal, astroVector);
} else {
    normal = vec3(0.0, 1.0, 0.0);
    astroLightStrength = 1.0;
}

directLightStrength = mix(-astroLightStrength, astroLightStrength, dayNightMix);
directLightColor    = dayBlend(LIGHT_SUNSET_COLOR, LIGHT_DAY_COLOR, LIGHT_NIGHT_COLOR);
float omniStrength  = ((directLightStrength + 1.0) * 0.25) + 0.75; // in [0.75, 1.25]

// Foliage override (only when FOLIAGE_V defined, i.e. gbuffers_terrain):
#ifdef FOLIAGE_V
    float farDirectLightStrength = clamp(directLightStrength, 0.0, 1.0);
    if (mc_Entity.x != ENTITY_LEAVES) {
        farDirectLightStrength = farDirectLightStrength * 0.75 + 0.25;
    }
    if (isFoliage > 0.2) { // isFoliage is 0.4 for foliage IDs, else 0.0
        directLightStrength = sqrt(abs(directLightStrength)); // SHADOW_CASTING defined
        omniStrength = 1.0;
    } else {
        directLightStrength = clamp(directLightStrength, 0.0, 1.0);
    }
#else
    directLightStrength = clamp(directLightStrength, 0.0, 1.0);
#endif

// Rain desaturation + darkening applied BEFORE omniColor!
directLightColor = mix(directLightColor, ZENITH_SKY_RAIN_COLOR * luma(directLightColor) * 0.4, rainStrength);

vec3  omniColor     = mix(ZenithSkyColorRGB, directLightColor * 0.45, 0.25); // OMNI_TINT = 0.25
float omniColorLuma = colorAverage(omniColor);
float lumaRatio     = 0.030 / max(omniColorLuma, 0.0001);                    // AVOID_DARK_LEVEL = 0.030
vec3  omniColorMin  = omniColor * lumaRatio;
omniColor           = max(omniColor, omniColorMin);
omniLight           = mix(omniColorMin, omniColor, visibleSky) * omniStrength;

// Entities only (CAVEENTITY_V defined):
#ifdef CAVEENTITY_V
    candleColor *= mix(directLightStrength * 0.5 + 0.5, 1.0, visibleSky);
#endif

// SHADOW_CASTING defined:
directLightStrength = mix(0.0, directLightStrength, visibleSky);

// gbuffers_terrain only (EMMISIVE_V defined):
#ifdef EMMISIVE_V
    if (mc_Entity.x == ENTITY_F_EMMISIVE) { // 10213.0 (soul_fire)
        omniLight = vec3(0.45);
    }
#endif
```

*(Note: at night (`wt=18000`), even at full moon `mp=0`, `colorAverage(omniColor) = 0.02463 < 0.030`, so `omniColor` is clamped up to `omniColorMin = (0.02321, 0.02933, 0.03745)` for **all** moon phases 0–7.)*

Reference `omniColor` (clear, `rainStrength = 0`):
- Sunset: `omniColor = (0.21975, 0.24911, 0.31338)`, `omniColorMin = (0.02528, 0.02866, 0.03606)`
- Day: `omniColor = (0.20850, 0.27746, 0.36226)`, `omniColorMin = (0.02212, 0.02944, 0.03844)`
- Night (`mp=0`): `omniColor` clamped = `omniColorMin = (0.02321, 0.02933, 0.03745)`

And in `solid_blocks_vertex.glsl:178-188` (after `shadow_src_vertex.glsl`), foliage blends toward `farDirectLightStrength` at the edge of the shadow distance:
```glsl
if (isFoliage > 0.2) {
    directLightStrength = mix(
        directLightStrength,
        farDirectLightStrength,
        clamp((gl_Position.z / 105.0) * 2.0 - 0.5, 0.0, 1.0) // SHADOW_LIMIT = 105.0
    );
}
```

### 6.2 Foliage Detection & Waving (`src/position_vertex.glsl`, `lib/vector_utils.glsl`)

In `gbuffers_terrain.vsh` (`FOLIAGE_V` defined), `isFoliage = 0.4` if `mc_Entity.x ∈ {10175, 10176, 10031, 10059, 10018, 10032}`, else `0.0`.
If `isFoliageEntity && mc_Entity.x != 10032.0` (`WAVING == 1`):

```glsl
vec3  worldpos = (gbufferModelViewInverse * gl_ModelViewMatrix * gl_Vertex).xyz + cameraPosition;
float weight   = float(gl_MultiTexCoord0.t < mc_midTexCoord.t);
if (mc_Entity.x == 10176.0)      weight += 1.0;        // UPPERGRASS -> 1.0 (bottom) or 2.0 (top)
else if (mc_Entity.x == 10018.0) weight  = 0.3;        // LEAVES
else if (mc_Entity.x == 10059.0 && (weight > 0.9 || fract(worldpos.y + 0.0675) > 0.01)) weight = 1.0;
weight *= lmcoord.y * lmcoord.y;

// wave_move(worldpos.xzy):
float timer = frameTimeCounter * 3.141592653589793;
vec3  p     = mod(worldpos.xzy, 157.07963267948966);   // 50 * PI (comment says PI * 25)
vec2  wy    = vec2(timer * 0.5, timer * 0.25) - p.zx;
vec2  wx    = sin(vec2(timer * 0.5, timer) + p.xy + wy);
vec2  wz    = cos(vec2(timer, timer * 1.5) + p.xy + wy);
vec3  waveOffsetWorld = vec3(wx.x + wx.y, 0.0, wz.x + wz.y) * weight * (0.03 + rainStrength * 0.05);

gl_Position += gl_ModelViewProjectionMatrix * vec4(waveOffsetWorld, 0.0);
// NOTE: `position` (used for shadowPos) is NOT updated, and `shadow.vsh` does NOT wave!
```

### 6.3 Shadows (`shadow.{vsh,fsh}`, `lib/shadow_vertex.glsl`, `src/shadow_src_vertex.glsl`, `lib/shadow_frag.glsl`)

**Shadow distortion (identical in `shadow.vsh` and `get_shadow_pos`):**
```glsl
// Input: shadow clip-space xyz in [-1, 1] (with shadowProjection ortho [-105, 105])
float dist       = length(s.xy);
float distortion = dist * 0.83 + 0.17; // SHADOW_DIST = 0.83, 1.0 - SHADOW_DIST = 0.17
s.xy /= distortion;
s.z  *= 0.2;
```
- **`shadow.vsh`:** transforms `position = shadowModelViewInverse * shadowProjectionInverse * gl_ModelViewProjectionMatrix * gl_Vertex; gl_Position = shadowProjection * shadowModelView * position;`, applies distortion above. Marks `is_noshadow = 1.0` for `mc_Entity.x ∈ {10214.0, 10213.0}` (fire, soul fire), and `is_water = 1.0` for `mc_Entity.x == 10008.0` (water).
- **`shadow.fsh`:** discards if `is_water > 0.98` or `is_noshadow > 0.98`. Otherwise outputs `texture2D(tex, texcoord)` to `shadowcolor0` (`DRAWBUFFERS:0`). (Opaque depth is copied by Iris into `shadowtex1` before translucent pass; `shadowtex0` holds opaque + non-discarded translucent depth, e.g. stained glass.)

**Receiver projection & bias (`src/shadow_src_vertex.glsl`):**
```glsl
vec3  light_direction = normalize(shadowLightPosition);
float dot_product     = dot(normal, light_direction);
float NdotL           = dot_product;
// In FOLIAGE_V: NdotL = mix(dot_product, abs(dot_product), step(0.2, isFoliage));
NdotL = clamp(NdotL, 0.0, 1.0);

vec3 shadowWorldNormal = normalize(mat3(gbufferModelViewInverse) * normal);
vec3 bias = shadowWorldNormal * min(0.07 + length(position.xyz) * 0.005, 0.5) * (2.0 - max(NdotL, 0.0));
// SHADOW_FIX_FACTOR = 0.07; position is player-feet-relative (gbufferModelViewInverse * viewPosition)

vec3 sp = mat3(shadowModelView) * (position.xyz + bias) + shadowModelView[3].xyz;
sp = vec3(shadowProjection[0].x, shadowProjection[1].y, shadowProjection[2].z) * sp + shadowProjection[3].xyz;
sp.xy /= (length(sp.xy) * 0.83 + 0.17);
sp.z  *= 0.2;
shadowPos = sp * 0.5 + 0.5;

float diffuse = length(shadowPos.xy * 2.0 - 1.0);
shadowDiffuse = clamp(pow(diffuse, 10.0), 0.0, 1.0); // computed via repeated squaring
```

**Colored soft shadow filter (`get_colored_shadow`, `SHADOW_TYPE == 1`, `COLORED_SHADOW` defined, `lib/shadow_frag.glsl:65-162`):**
*(Inputs: `p = shadowPos`, `dither = shiftedDither13(gl_FragCoord.xy)` in `solid_blocks`, or `shiftedRDither` for glass/other translucents in `water_blocks`.)*

```glsl
float current_radius = dither;
float angle1         = dither * 6.283185307179586;
float angle2         = angle1 + 1.5707963267948966;

// SHADOW_BLUR = 2.0, shadowMapResolution = 840
vec2 offset  = (vec2(cos(angle1), sin(angle1)) * current_radius         * 2.0) / 840.0;
vec2 offset2 = (vec2(cos(angle2), sin(angle2)) * (1.0 - current_radius) * 2.0) / 840.0;

// NOTE: z_bias uses angle1 (post * 2*PI), NOT the original [0,1] dither!
// Range: [0, 0.0001256637].
float z_bias = angle1 * 0.00002;
```

For each of the 4 offsets $k \in \{+\text{offset}, -\text{offset}, +\text{offset2}, -\text{offset2}\}$:
```glsl
// shadow2D uses hardware PCF comparison (shadowHardwareFiltering = true)
float det_k   = shadow2D(shadowtex0, vec3(p.xy + off_k, p.z - z_bias)).r;
float blk_k   = 1.0;
vec3  col_k   = vec3(1.0);
if (det_k < 1.0) {
    blk_k = shadow2D(shadowtex1, vec3(p.xy + off_k, p.z - z_bias)).r;
    if (blk_k != det_k) {
        vec4 sc = texture2D(shadowcolor0, p.xy + off_k);
        float ac = 1.0 - sc.a;
        col_k = mix(sc.rgb, vec3(1.0), ac) * ac;
    }
}
col_k *= blk_k;
```
Combine (averages **first**, then mixes — differs from `SHADOW_TYPE == 0`):
```glsl
float det_avg = (det_0 + det_1 + det_2 + det_3) * 0.25;
vec3  col_avg = (col_0 + col_1 + col_2 + col_3) * 0.25;
vec3  shadowValue = mix(col_avg, vec3(1.0), det_avg);
shadowValue = mix(shadowValue, vec3(1.0), shadowDiffuse);
```

### 6.4 Material Gloss & Solid Fragment Assembly (`solid_blocks_{vertex,fragment}.glsl`, `lib/material_gloss_fragment.glsl`)

Per-vertex gloss parameters (`MATERIAL_GLOSS` defined):

| `mc_Entity.x` | `lumaFactor` | `lumaPower` | `glossPower` | `glossFactor` |
|---|---:|---:|---:|---:|
| Default (all other blocks) | `1.0` | `2.0` | `6.0` | `1.05` |
| `ENTITY_SAND` (`10410.0`) | `1.0` | `4.0` | `6.0` | `1.05` |
| `ENTITY_METAL` (`10400.0`) | `1.35` | `-1.0` *(metallic flag)* | `100.0` | `1.05` |
| `ENTITY_FABRIC` (`10440.0`) | `1.0` | `2.0` | `3.0` | `0.1` |

`flatNormal = normal; viewPositionNormalized = normalize(viewPosition.xyz); lmcoordAlt = lmcoord;` *(all linearly interpolated without re-normalizing `flatNormal` or `viewPositionNormalized` in the fragment shader)*.

Per-fragment:
```glsl
vec4  blockColor = texture2D(tex, texcoord) * tintColor;
float block_luma = luma(blockColor.rgb);

vec3 finalCandleColor = candleColor;
// GBUFFER_TERRAIN | GBUFFER_HAND: isEmissiveEntity = 1.0 if mc_Entity.x in {10214, 10089, 10090}
// GBUFFER_ENTITIES: isEmissiveEntity = 1.0 if entityId == 10103 (NOTE: uninitialized otherwise!)
if (isEmissiveEntity > 0.5) {
    finalCandleColor *= block_luma * 1.5;
}

float final_gloss_power = glossPower;
block_luma *= lumaFactor;
if (lumaPower < 0.0) final_gloss_power -= block_luma * 73.334;
else                 block_luma = pow(block_luma, lumaPower);

vec3  reflected       = reflect(viewPositionNormalized, flatNormal);
vec3  astroLightPos   = mix(-sunPosition, sunPosition, dayNightMix);
float astroAlignment  = max(dot(normalize(reflected), normalize(astroLightPos)), 0.0)
                      * step(0.0001, dot(astroLightPos, flatNormal));
float gloss = clamp(
    pow(clamp(astroAlignment * 2.0 - 1.0, 0.0, 1.0), final_gloss_power)
    * clamp(lmcoordAlt.y, 0.0, 1.0)
    * (1.0 - rainStrength),
    0.0, 1.0
) * abs(mix(1.0, -1.0, dayNightMix)) * glossFactor;

// NOTE: rainStrength attenuates directLightColor a SECOND time here!
vec3 realLight = omniLight
               + (shadowValue * (directLightColor * directLightStrength + directLightColor * (gloss * block_luma)))
                 * (1.0 - rainStrength * 0.75)
               + finalCandleColor;

blockColor.rgb *= mix(realLight, vec3(1.0), nightVision * 0.125);
blockColor.rgb *= mix(vec3(1.0), vec3(0.5, 0.8, 1.0), nightVision); // NV_COLOR
// Then finalcolor.glsl (fog) -> writebuffers.glsl (clamp [0, 50], DRAWBUFFERS:1)
```

**Special `solid_blocks` variants & minor gbuffers:**
- `GBUFFER_WEATHER`: `blockColor.a *= 0.5;` before shading; unclamped write.
- `GBUFFER_BEACONBEAM`: skips `realLight` & `nightVision`; `blockColor.rgb *= 1.5;`.
- `GBUFFER_ENTITY_GLOW`: `gl_Position.z *= 0.01;` in VS; in FS, `blockColor.rgb = clamp(vec3(luma(blockColor.rgb)) * vec3(0.75, 0.75, 1.5), vec3(0.3), vec3(1.0));` (no `realLight` multiply, no `nightVision`).
- `GBUFFER_ENTITIES`: if `entityId == 10101` (lightning bolt), sets `blockColor = vec4(1.0, 1.0, 1.0, 0.5)` and skips air fog; otherwise blends damage flash: `blockColor.rgb = mix(blockColor.rgb, entityColor.rgb, entityColor.a * luma(realLight) * 3.0);`.
- `gbuffers_basic`: `basicLight = rain-desaturated dayBlend(LIGHT_*) + CANDLE_BASELIGHT * (ix^2 + pow(ix * 1.165, 6.0))` (note different exponent/coeff from `light_vertex.glsl`); `blockColor = tintColor; blockColor.rgb *= basicLight;`.
- `gbuffers_line`: `muFtransform()` with `lineWidth = 2.0`, `VIEW_SCALE = 1.0 - 0.00390625`, outputs `tintColor`.
- `gbuffers_damagedblock`: unjittered, outputs `texture2D(tex, texcoord)`.
- `gbuffers_armor_glint`: reads previous-frame `exposure = texture2D(gaux3, vec2(0.5)).r`, outputs `texture2D(tex, texcoord) * tintColor / max(0.001, exposure)`.
- `gbuffers_spidereyes`: outputs `texture2D(tex, texcoord)`.

### 6.5 Deferred Ambient Occlusion — `dbao` (`lib/ao.glsl`, `deferred.fsh:164-179`)

Runs in `deferred.fsh` right after clouds, using the **same** `dither = shiftedSemiblue(gl_FragCoord.xy)`.
Constants: `AOSTEPS = 5`, `AO_STRENGTH = 0.70`, `stepsInverse = 0.2`.

```glsl
float rawDepth    = texture2DLod(depthtex0, texcoord, 0.0).r;
float handCheck   = (rawDepth < 0.56) ? 1024.0 : 1.0;
float linearDepth = ld(rawDepth); // (2 * near) / (far + near - rawDepth * (far - near))

float farAndCheck = handCheck * 2.0 * far;
vec2  scale       = vec2(aspectRatioInverse, 1.0) * (fovYInverse / (linearDepth * far));
vec2  scaleFactor = scale * 0.2;

float ao = 0.0;
for (int i = 0; i < 5; i++) {
    float ds     = float(i) + dither;
    float n      = fract(ds * 1.6180339887) * 3.141592653589793; // golden ratio * PI
    vec2  offset = vec2(cos(n), sin(n)) * ds * scaleFactor;

    float cd1   = (linearDepth - ld(texture2DLod(depthtex0, texcoord + offset, 0.0).r)) * farAndCheck;
    float angle = clamp(0.5 - cd1, 0.0, 1.0);
    float dist  = clamp(0.25 * cd1 - 1.0, 0.0, 1.0);

    float cd2   = (linearDepth - ld(texture2DLod(depthtex0, texcoord - offset, 0.0).r)) * farAndCheck;
    angle      += clamp(0.5 - cd2, 0.0, 1.0);
    dist       += clamp(0.25 * cd2 - 1.0, 0.0, 1.0);

    ao += clamp(angle + dist, 0.0, 1.0);
}
ao = sqrt((ao * 0.2) * 0.70 + 0.30); // range [sqrt(0.3) = 0.54772, 1.0]

// Distance attenuation (saturates to 1.0 for linearDepth >= 0.625, so sky is unaffected):
float ao_att   = pow(clamp(linearDepth * 1.6, 0.0, 1.0), mix(6.0, 1.0, rainStrength));
float final_ao = mix(ao, 1.0, ao_att);
blockColor.rgb *= final_ao;
```

`deferred.fsh` finishes by applying the underwater sky blend (§4.3), clamping `blockColor` to `[0, 50]` RGB / `[0, 1]` A, and writing `DRAWBUFFERS:14`:
- `gl_FragData[0] = vec4(blockColor.rgb, depth);` → `colortex1` *(alpha dropped by `R11F_G11F_B10F`)*
- `gl_FragData[1] = blockColor;` → `gaux1` *(pre-water scene for refraction & SSR)*

---

## 7. Water & Translucent Blocks (`water_blocks_{vertex,fragment}.glsl`, `lib/water.glsl`)

> **No GGX:** MakeUp Ultra Fast 9.4c does **not** use a GGX BRDF. Sun/moon reflection is a simple `smoothstep(0.995, 1.0, dot(R, L))` disc.

### 7.1 Vertex Attributes & TBN (`water_blocks_vertex.glsl`, `src/position_vertex_water.glsl`)

```glsl
vec4 viewSpacePos4D = gl_ModelViewMatrix * gl_Vertex;
fragposition        = viewSpacePos4D.xyz;
vec4 position       = gbufferModelViewInverse * viewSpacePos4D;
worldposition       = position + vec4(cameraPosition.xyz, 0.0);
gl_Position         = gl_ModelViewProjectionMatrix * gl_Vertex;
gl_FogFragCoord     = length(viewSpacePos4D.xyz); // pre-jitter
gl_Position.xy     += taaOffset * gl_Position.w;

// Runs hi_sky, low_sky, light_vertex, fog_vertex, shadow_src_vertex, volumetric_clouds_vertex
waterNormal = normal;
tangent     = normalize(gl_NormalMatrix * at_tangent.xyz);
binormal    = normalize(gl_NormalMatrix * -cross(gl_Normal, at_tangent.xyz)); // ignores at_tangent.w!
upVector    = normalize(gbufferModelView[1].xyz);

blockType = (mc_Entity.x == 10008.0) ? 3.0   // Water
          : (mc_Entity.x == 10079.0) ? 2.0   // Glass / ice / slime
          : 0.0;                             // Other translucents
```

### 7.2 Wave Normal Map (`normal_waves`, `get_normals`, `textures/water_256_RG_8bit.png`)

`noisetex` = `textures/water_256_RG_8bit.png` (`256 × 256`, RGB8 with B=0, bilinear, `GL_REPEAT`).
Called as `normal_waves(worldposition.xzy)` (note `.xzy` swizzle: `pos.xy = world.xz`, `pos.z = world.y`):

```glsl
float speed = frameTimeCounter * 0.025;
vec2  uv    = pos.xy - pos.z * 0.2; // = world.xz - world.y * 0.2

vec2 wave_1 = texture2D(noisetex, uv * 0.05    + vec2(speed,  speed)).rg - 0.5;
vec2 wave_2 = texture2D(noisetex, uv * 0.03125 - vec2(speed,  speed)).rg - 0.5;
vec2 wave_3 = (texture2D(noisetex, uv * 0.125  + vec2(speed, -speed)).rg - 0.5) * 0.66;

float turb = 0.9 - (rainStrength * 0.6 * 0.9 * visibleSky); // WATER_TURBULENCE = 0.9
vec3  waterNormalBase = normalize(vec3(wave_1 + wave_2 + wave_3, turb));
```

Tangent-to-view normal (`get_normals(bump, fragposition)` — uses `waterNormalBase` for `blockType > 2.5`, else `vec3(0, 0, 1)`):
```glsl
float NdotE = abs(dot(waterNormal, normalize(fragposition)));
bump *= vec3(NdotE, NdotE, 1.0); // grazing-angle bump flattening
// tbn_matrix stores tangent, binormal, waterNormal as ROWS, so row-vector `bump * tbn_matrix` =
vec3 surfaceNormal = normalize(bump.x * tangent + bump.y * binormal + bump.z * waterNormal);
```

### 7.3 Fresnel & Sky/Cloud Reflection (`water_blocks_fragment.glsl:178-198`)

```glsl
float normalDotEye = dot(surfaceNormal, normalize(fragposition)); // negative for front-facing
float fresnel      = (1.0 + normalDotEye) * (1.0 + normalDotEye); // NOT clamped before squaring!

vec3 reflectWaterVector           = reflect(fragposition, surfaceNormal);
vec3 normalizedReflectWaterVector = normalize(reflectWaterVector);

vec3 skyColorReflect;
if (isEyeInWater == 0 || isEyeInWater == 2) {
    float r_u = clamp(dot(normalizedReflectWaterVector, upVector), 0.0001, 1.0);
    skyColorReflect = mix(horizonSkyColor, zenithSkyColor, smoothstep(0.0, 1.0, pow(r_u, 0.333)));
} else {
    // Scaled in XYZ space before xyzToRgb!
    skyColorReflect = zenithSkyColor * 0.5 * ((float(eyeBrightnessSmooth.y) * 0.8 + 48.0) * 0.004166666666666667);
}
skyColorReflect = xyzToRgb(skyColorReflect);

// CLOUD_REFLECTION (5 samples, bright = 0.0, runs even when isEyeInWater == 1):
skyColorReflect = get_cloud(
    normalize((gbufferModelViewInverse * vec4(reflectWaterVector * far, 1.0)).xyz),
    skyColorReflect, 0.0, dither, worldposition.xyz, 5, umbral, cloudColor, darkCloudColor
);
```
*(Here `dither = shiftedRDither(gl_FragCoord.xy)`.)*

### 7.4 Water Shading, Refraction & Alpha (`blockType > 2.5`, `VANILLA_WATER` off, `WATER_TEXTURE == 0`, `WATER_COLOR_SOURCE == 0`)

```glsl
// NOTE: Water does NOT sample the shadow map!
// Because directLightStrength already contains visibleSky, direct light scales by visibleSky^2!
// NOTE: Water also skips nightVision completely!
vec3 realLight = omniLight
               + (directLightStrength * visibleSky * directLightColor) * (1.0 - rainStrength * 0.75)
               + candleColor;
vec3 waterBase = realLight * WATER_COLOR; // WATER_COLOR = vec3(0.05, 0.1, 0.11)

// Refraction (REFRACTION == 1):
vec2 pos = gl_FragCoord.xy * vec2(pixelSizeX, pixelSizeY);
pos += waterNormalBase.xy * (0.075 / (1.0 + length(fragposition) * 0.4));

float water_absortion = 0.0;
if (isEyeInWater == 0) {
    // True linear view-space depth in blocks (NOT lib/depth.glsl's ld()!):
    float water_distance = 2.0 * near * far / (far + near - (2.0 * gl_FragCoord.z - 1.0) * (far - near));
    float d_bg           = texture2D(depthtex1, pos).r;
    float earth_distance = 2.0 * near * far / (far + near - (2.0 * d_bg - 1.0) * (far - near));
    // NOTE: no rejection when earth_distance < water_distance (foreground leaks in)
    float dz = earth_distance - water_distance;
    water_absortion = 1.0 - 1.0 / (dz * dz * 0.10 + 1.125); // WATER_ABSORPTION = 0.10
    // Minimum at dz=0 is 1 - 8/9 = 0.111111; dz=1 -> 0.18367; dz=2 -> 0.34426; dz=5 -> 0.72414
}
vec3 refracted = mix(texture2D(gaux1, pos).rgb, waterBase, water_absortion);

// Output alpha is unconditionally 1.0 (refraction manually blends gaux1)!
vec4 blockColor = vec4(refracted, 1.0);
```

### 7.5 Screen-Space Reflection (`fastRaymarch`, `reflection_calc`) & Sun Disc (`water_shader`)

`fastRaymarch(direction = normalizedReflectWaterVector, hitPoint = fragposition, inout infinite, dither)` (`RAYMARCH_STEPS = 10`):
```glsl
vec3  currentMarchPoint = hitPoint;
vec3  screenMarchPos    = camera_to_screen(hitPoint);
float prevScreenDepth   = screenMarchPos.z;
float hitPointDepth     = screenMarchPos.z;
float depthDifference   = 1.0;
float screenDepth;
bool  searchFlag = false, hiddenFlag = false, firstHidden = true;
bool  outOfEyeFlag = false, toFar = false, hiddens = false;
int   no_hidden_steps = 0;
vec3  pathIncrement, oldMarchPoint, lastScreenMarchPos;

for (int i = 0; i < 10; i++) {
    if (searchFlag) {
        pathIncrement     *= 0.5;
        currentMarchPoint += pathIncrement * sign(depthDifference);
    } else {
        oldMarchPoint     = currentMarchPoint;
        currentMarchPoint = hitPoint + (direction * exp2(float(i) + dither) - direction);
        pathIncrement     = currentMarchPoint - oldMarchPoint;
    }
    lastScreenMarchPos = screenMarchPos;
    screenMarchPos     = camera_to_screen(currentMarchPoint);

    if (screenMarchPos.x < 0.0 || screenMarchPos.x > 1.0 ||
        screenMarchPos.y < 0.0 || screenMarchPos.y > 1.0 ||
        screenMarchPos.z < 0.0) {
        outOfEyeFlag = true;
    }
    if (screenMarchPos.z > 0.9999) toFar = true;

    screenDepth     = texture2D(depthtex1, screenMarchPos.xy).x;
    depthDifference = screenDepth - screenMarchPos.z;

    if (depthDifference < 0.0 && abs(screenDepth - prevScreenDepth) > abs(screenMarchPos.z - lastScreenMarchPos.z)) {
        hiddenFlag = true;
        hiddens    = true;
        firstHidden = false;
    } else if (depthDifference > 0.0) {
        hiddenFlag = false;
        if (!hiddens) no_hidden_steps++;
    }
    if (!searchFlag && depthDifference < 0.0 && !hiddenFlag) {
        searchFlag = true;
    }
    prevScreenDepth = screenDepth;
}

infinite = float(screenDepth > 0.9999);
if (outOfEyeFlag) { infinite = 1.0; return screenMarchPos; }
if (toFar) {
    if (screenDepth > 0.9999)                                { infinite = 1.0; return screenMarchPos; }
    if (no_hidden_steps < 3 || screenDepth > hitPointDepth)  { return screenMarchPos; }
    infinite = 1.0; return vec3(1.0);
}
return screenMarchPos;
```

**Border fade & X-mirroring (`reflection_calc`):**
```glsl
float border = clamp((1.0 - max(0.0, abs(pos.y - 0.5)) * 2.0) * 50.0, 0.0, 1.0);
border = clamp(border - pow(pos.y, 10.0), 0.0, 1.0); // NOTE: pow(neg, 10.0) undefined when pos.y < 0

pos.x = abs(pos.x);
if (pos.x > 1.0) pos.x = 1.0 - (pos.x - 1.0); // mirrors once; NOTE: outOfEyeFlag can still keep border > 0!
vec4 reflection = vec4(texture2D(gaux1, pos.xy).rgb, border);
```

**Water composite + sun reflection (`water_shader`, `REFLEX_INDEX = 0.7`, `SUN_REFLECTION == 1`):**
```glsl
reflection.rgb = mix(skyColorReflect * visibleSky, reflection.rgb, reflection.a);

// sun_reflection(R):
// NOTE: worldTime > 12900 stays on moonPosition all the way to 23999 (does NOT flip at 23215)!
vec3  astroLightPos  = (worldTime > 12900) ? moonPosition : sunPosition;
float astroAlignment = max(dot(normalize(reflect(normalize(fragposition), surfaceNormal)),
                               normalize(astroLightPos)), 0.0);
float sunSpec = smoothstep(0.995, 1.0, astroAlignment)
              * clamp(lmcoord.y, 0.0, 1.0)
              * (1.0 - rainStrength) * 3.0;

blockColor.rgb = mix(refracted, reflection.rgb, fresnel * 0.7)
               + vec3(sunSpec) * directLightColor * infinite * visibleSky;
// Then finalcolor.glsl (fog) -> writebuffers.glsl (clamp [0, 50], DRAWBUFFERS:1)
```

### 7.6 Glass (`blockType > 1.5`) & Other Translucents (`blockType <= 1.5`)

- Both compute `blockColor = texture2D(tex, texcoord) * tintColor;`, sample `shadowValue = mix(get_colored_shadow(shadowPos, dither), vec3(1.0), shadowDiffuse)`, `realLight = omniLight + (directLightStrength * shadowValue * directLightColor) * (1.0 - rainStrength * 0.75) + candleColor;`, and multiply `blockColor.rgb *= mix(realLight, vec3(1.0), nightVision * 0.125);` *(no `NV_COLOR` tint!)*.
- For **glass** (`blockType > 1.5`), `cristal_shader` runs with `normal = waterNormal`, `fresnel_g = fresnel * fresnel` (`(1 + NdotE)^4`):
  - `cristal_reflection_calc` runs `fastRaymarch` (if `pos.x > 99.0`, fallback `camera_to_screen(fragpos + reflected * 76.0)` — unreachable for normal rays unless `pos.x > 99`).
  - `border_x = max(1.0 - fourthPow(abs(2.0 * pos.x - 1.0)), 0.0)`, `border_y = max(1.0 - fourthPow(abs(2.0 * pos.y - 1.0)), 0.0)`, `border = min(border_x, border_y)`.
  - `skyRefl = mix(color.rgb, skyColorReflect, visibleSky * visibleSky);`
  - `reflection.rgb = mix(skyRefl, reflection.rgb, border);`
  - `color.rgb = mix(color.rgb, skyRefl, fresnel_g);` *(double mix!)*
  - `color.rgb = mix(color.rgb, reflection.rgb, fresnel_g);`
  - `color.a   = mix(color.a, 1.0, fresnel_g * 0.9);`
  - Adds `vec4(mix(vec3(sunSpec * directLightColor * infinite * visibleSky), vec3(0.0), border), 0.0)`.

---

## 8. Auto-Exposure, Bloom, TAA, Post & Tonemapper

### 8.1 Auto-Exposure & Bloom Extraction (`composite.{vsh,fsh}`)

- **`composite.vsh`:**
  Requires `colortex1MipmapEnabled = true` (generated by Iris before `composite`, i.e., **before** underwater fog, godrays, and bloom).
  ```glsl
  float mipmap_level = log2(min(viewWidth, viewHeight)) - 1.0;

  // NOTE: 5 samples are SUMMED, NOT averaged (NOT divided by 5)!
  vec3 exposure_col = texture2DLod(colortex1, vec2(0.50, 0.50), mipmap_level).rgb
                    + texture2DLod(colortex1, vec2(0.25, 0.25), mipmap_level).rgb
                    + texture2DLod(colortex1, vec2(0.75, 0.75), mipmap_level).rgb
                    + texture2DLod(colortex1, vec2(0.25, 0.75), mipmap_level).rgb
                    + texture2DLod(colortex1, vec2(0.75, 0.25), mipmap_level).rgb;

  float scene_luma    = clamp(luma(exposure_col), 0.0005, 100.0);
  float prev_exposure = texture2D(gaux3, vec2(0.5)).r; // R16F, not cleared
  float target_exp    = exp(-scene_luma) * 3.03 + 0.6; // range (0.6, 3.63]
  exposure            = mix(target_exp, prev_exposure, exp(-frameTime * 1.25)); // half-life 0.5545 s
  ```
  Reference `target_exp`:

  | `scene_luma` (sum of 5 taps) | Avg pixel luma | `target_exp` |
  |---:|---:|---:|
  | `0.0005` | `0.0001` | `3.628485` |
  | `1.0` | `0.2` | `1.714675` |
  | `2.0` | `0.4` | `1.010066` |
  | `2.5` | `0.5` | `0.848718` |
  | `3.5` | `0.7` | `0.691498` |
  | `5.0` | `1.0` | `0.620416` |

- **`composite.fsh:226-234`** (after fluid fog, godrays, snow fog):
  ```glsl
  // Note: bloom_luma is evaluated BEFORE the [0, 50] clamp; gaux1 stores UN-EXPOSED blockColor * bloom_luma!
  float bloom_luma = smoothstep(0.85, 1.0, luma(blockColor.rgb * exposure)) * 0.5;
  blockColor = clamp(blockColor, vec4(0.0), vec4(vec3(50.0), 1.0));
  /* DRAWBUFFERS:146 */
  gl_FragData[0] = blockColor;                // colortex1
  gl_FragData[1] = blockColor * bloom_luma;   // gaux1
  gl_FragData[2] = vec4(exposure, 0.0, 0.0, 0.0); // gaux3
  ```

### 8.2 Bloom (`composite1.{vsh,fsh}`, `lib/bloom.glsl`)

Requires `gaux1MipmapEnabled = true` (`softLod = max(0.0, log(max(1.0, viewHeight / 128.0)) / 0.69314718)`).
Examples: `480p → 1.90689`, `720p → 2.49185`, `1080p → 3.07682`, `1440p → 3.49185`.
*(DOF is inactive because `DOF` is undefined.)*

```glsl
vec4  blockColor = texture2DLod(colortex1, texcoord, 0);
float dither     = shiftedSemiblue(gl_FragCoord.xy);

// mipmap_bloom(gaux1, texcoord, dither), BLOOM_SAMPLES = 3.0 (3 * 4 = 12 taps):
vec2 blurRadiusFactor = vec2(0.1 * aspectRatioInverse, 0.1) * (1.0 / 3.0);
vec3 blurSample = vec3(0.0);
for (int i = 0; i < 3; i++) {
    float ds      = float(i) + dither;
    float n       = fract(ds * 1.6180339887) * 6.283185307179586;
    vec2  offset  = vec2(cos(n), sin(n)) * ds * blurRadiusFactor;
    // NOTE: offset2 swaps x/y WITHOUT re-applying aspectRatioInverse!
    vec2  offset2 = vec2(-offset.y * 1.25, offset.x * 1.25);

    blurSample += texture2DLod(gaux1, texcoord + offset,  softLod).rgb;
    blurSample += texture2DLod(gaux1, texcoord - offset,  softLod).rgb;
    blurSample += texture2DLod(gaux1, texcoord + offset2, softLod).rgb;
    blurSample += texture2DLod(gaux1, texcoord - offset2, softLod).rgb;
}
blockColor.rgb += blurSample / 12.0;
blockColor = clamp(blockColor, vec4(0.0), vec4(vec3(50.0), 1.0));
/* DRAWBUFFERS:1 */
gl_FragData[0] = blockColor;
```

### 8.3 Temporal Antialiasing — `fastTaa` (`composite2.{vsh,fsh}`, `lib/fast_taa.glsl`)

Active because `AA_TYPE == 2` (`MOTION_BLUR` and `DOF` are undefined).

- **Reprojection (`composite2.fsh:60-85`):** uses `depthtex1` (opaque depth, ignoring water).
  ```glsl
  float z_depth = texture2DLod(depthtex1, texcoord, 0).r;
  vec2  texcoordPast;
  if (z_depth < 0.56) {
      texcoordPast = texcoord; // hand pixels
  } else {
      vec3 curr_view_pos = vec3(
          vec2(gbufferProjectionInverse[0].x, gbufferProjectionInverse[1].y) * (texcoord * 2.0 - 1.0)
              + gbufferProjectionInverse[3].xy,
          gbufferProjectionInverse[3].z
      );
      curr_view_pos /= (gbufferProjectionInverse[2].w * (z_depth * 2.0 - 1.0) + gbufferProjectionInverse[3].w);
      vec3 curr_feet = mat3(gbufferModelViewInverse) * curr_view_pos + gbufferModelViewInverse[3].xyz;
      vec3 prev_feet = (z_depth > 0.56) ? (curr_feet + cameraPosition - previousCameraPosition) : curr_feet;
      vec3 prev_view = mat3(gbufferPreviousModelView) * prev_feet + gbufferPreviousModelView[3].xyz;
      vec2 final_pos = vec2(gbufferPreviousProjection[0].x, gbufferPreviousProjection[1].y) * prev_view.xy
                     + gbufferPreviousProjection[3].xy;
      texcoordPast   = (final_pos / -prev_view.z) * 0.5 + 0.5;
  }
  ```
- **RGB Variance Clamp & Blend (`fastTaa`):**
  If `clamp(texcoordPast, 0.0, 1.0) != texcoordPast`, returns `currentColor`.
  Otherwise samples `previous = texture2DLod(colortex3, texcoordPast, 0.0).rgb` and the 8 neighbors of `texcoord` at `±(pixelSizeX, pixelSizeY)` from `colortex1` at LOD 0.
  In **RGB** space (NOT YCoCg):
  ```glsl
  vec3 mean     = sum_9 * 0.1111111111111111;
  vec3 variance = abs(sum_sq_9 * 0.1111111111111111 - mean * mean);
  vec3 stdDev   = sqrt(variance);
  vec3 minValid = mean - stdDev;
  vec3 maxValid = mean + stdDev;
  vec3 prevClip = clamp(previous, minValid, maxValid);
  float hullDiag = distance(minValid, maxValid); // = 2.0 * length(stdDev)

  vec3  colorMin = min over all 9 samples;
  vec3  colorMax = max over all 9 samples;
  // NOTE: On flat uniform 3x3 patches, hullDiag == 0 -> 0.0/0.0 (NaN); guard to 0.0 if needed.
  float ponderation = clamp((distance(colorMax, colorMin) - hullDiag) / hullDiag, 0.0, 1.0);
  float alpha       = 0.99 - smoothstep(0.0, 1.0, ponderation) * 0.33; // history weight in [0.66, 0.99]
  blockColor.rgb    = mix(currentColor, prevClip, alpha);
  ```
  Clamps to `[0, 50]` RGB / `[0, 1]` A and writes `DRAWBUFFERS:13` (`colortex1` and `colortex3`).

### 8.4 `lib/post.glsl` (Unused)

`lib/post.glsl` is **not included anywhere** in MakeUp 9.4c (commented out even in the `AA_TYPE == 3` branch of `final_fragment.glsl`). For completeness, its only function is a 5-tap unsharp kernel:
`sharpen = (11.0 * color - left - right - up - down) * 0.14285714285714285` (`1/7`).

### 8.5 Tonemapper & Final Output (`final.{vsh,fsh}`, `lib/tone_maps.glsl`)

*(With defaults `CHROMA_ABER == 0`, `AA_TYPE == 2` [no FXAA], `COLOR_BLINDNESS` undefined, `DEBUG_MODE` undefined.)*

- **Vertex:** `exposure = texture2D(gaux3, vec2(0.5)).r;` (reads the exposure just written by `composite`!).
- **Fragment:**
  ```glsl
  vec3 blockColor = texture2D(colortex1, texcoord).rgb;
  blockColor *= vec3(exposure);

  // custom_sigmoid(blockColor) — lib/tone_maps.glsl:14-19:
  vec3 c = 1.4 * blockColor;
  c = c / pow(pow(c, vec3(2.5)) + 1.0, vec3(0.4));
  blockColor = pow(c, vec3(1.15));

  // NO gamma encoding! Output directly to swapchain:
  gl_FragData[0] = vec4(blockColor, 1.0);
  ```

Reference `custom_sigmoid(x)` (per channel):

| `x` | `0.0` | `0.1` | `0.25` | `0.5` | `1.0` | `1.5` | `2.0` | `5.0` | `10.0` | `50.0` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `out` | `0.000000` | `0.103893` | `0.289535` | `0.566536` | `0.847965` | `0.935313` | `0.966773` | `0.996472` | `0.999373` | `0.999989` |

---

## 9. Block, Item & Entity ID Mappings (`MC_VERSION >= 11300`)

### 9.1 `shaders/block.properties` (Active `#if MC_VERSION >= 11300` Section, Vanilla Entries)

- **`10008` (`ENTITY_WATER`):** `water`, `flowing_water`
- **`10018` (`ENTITY_LEAVES`):** `cherry_leaves`, `oak_leaves`, `spruce_leaves`, `birch_leaves`, `jungle_leaves`, `acacia_leaves`, `dark_oak_leaves`, `pale_oak_leaves`, `azalea_leaves`, `azalea_leaves_flowers`, `flowering_azalea_leaves`, `mangrove_leaves` *(plus 2 typo/modded entries without namespace)*
- **`10031` (`ENTITY_SMALLGRASS`):** `cherry_sapling`, `torchflower`, `short_grass`, `grass`, `fern`, `seagrass`, `nether_sprouts`, `warped_roots`, `crimson_roots`, `oak_sapling`, `spruce_sapling`, `birch_sapling`, `jungle_sapling`, `acacia_sapling`, `dark_oak_sapling`, `dead_bush`, `dandelion`, `poppy`, `blue_orchid`, `allium`, `azure_bluet`, `red_tulip`, `orange_tulip`, `white_tulip`, `pink_tulip`, `oxeye_daisy`, `cornflower`, `lily_of_the_valley`, `wither_rose`, `sweet_berry_bush` *(+ 1.21.4+ `firefly_bush`, `bush`, `short_dry_grass`, `tall_dry_grass`, `cactus_flower`)*
- **`10032` (`ENTITY_SMALLENTS_NW`):** `sugar_cane`, all 10 corals (`tube/brain/fire/bubble/horn_coral` + `dead_*`), all 10 coral fans (`*_coral_fan` + `dead_*`), `nether_wart`
- **`10059` (`ENTITY_SMALLENTS`):** `wheat`, `carrots`, `potatoes`, `beetroots`
- **`10079` (`ENTITY_STAINED`):** `ice`, `slime_block`, all 16 `*_stained_glass`, all 16 `*_stained_glass_pane`, `tinted_glass`
- **`10089` (`ENTITY_EMMISIVE`):** `ochre/verdant/pearlescent_froglight`, `glowstone`, `shroomlight`, `torch`, `wall_torch`, `redstone_torch`, `redstone_wall_torch`, `jack_o_lantern`, `redstone_lamp`, `lantern`, `sea_lantern`, `soul_lantern`, `soul_torch`, `soul_wall_torch` *(+ copper lanterns)*
- **`10090` (`ENTITY_S_EMMISIVE`):** `magma_block`, `end_root` *(typo for `end_rod`)*, `beacon`
- **`10213` (`ENTITY_F_EMMISIVE`):** `soul_fire`
- **`10214` (`ENTITY_NO_SHADOW_FIRE`):** `fire`
- **`10400` (`ENTITY_METAL`):** `iron_block`, `iron_trapdoor`, `gold_block`, `emerald_block`, `lapis_block`, `diamond_block`, `netherite_block`, copper block/cut/stairs/slab variants (normal/exposed/weathered/oxidized × waxed), `heavy/light_weighted_pressure_plate`, `iron_bars`, `chain` *(+ copper bars/chains/golem statues)*
- **`10410` (`ENTITY_SAND`):** `sand`, `red_sand`, `dirt_path`, `gravel`, `suspicious_gravel`, `suspicious_sand`, all 16 `*_concrete_powder`, `coarse_dirt`
- **`10440` (`ENTITY_FABRIC`):** all 16 `*_carpet`, all 16 `*_wool`

### 9.2 `shaders/item.properties` (Vanilla Entries)

- **`11001` (`distanceOffset = 0.0`):** `glowstone`, `sea_lantern`, `shroomlight`, `jack_o_lantern`, `beacon`, `end_rod`, `lantern`, `soul_lantern`, `torch`, `soul_torch`, `campfire`, `soul_campfire`, `lava_bucket` *(+ copper lanterns)*
- **`11002` (`distanceOffset = 0.5`):** `redstone_torch`, `crying_obsidian`, `respawn_anchor`, `nether_star`, `magma_cream`, `blaze_powder`, `blaze_rod`, `prismarine_crystals`, `glowstone_dust`, `glow_item_frame`, `glow_berries`, `glow_lichen`, `glow_ink_sac`

### 9.3 `shaders/world0/entity.properties` vs `shaders/entity.properties`

- `entity.10101 = minecraft:lightning_bolt` (in both)
- `entity.10102 = minecraft:entity_flame` (unused; commented out in `solid_blocks_vertex.glsl`)
- `entity.10103 = auroraslanterns:wall_lantern` (modded; sets `isEmissiveEntity = 1.0`)

---

## 10. Pixel-Exact Parity Checklist (Easy-to-Miss Quirks)

1. **No linearization / no gamma encode:** Work in sRGB directly; `custom_sigmoid` goes straight to swapchain.
2. **Transposed XYZ matrices & horizon blue clamp:** `HORIZON_DAY_COLOR.b = 1.3` converts via sRGB→linear, mixes, converts back, and clamps to `1.0`.
3. **`skybasic` stars:** Overwrites RGB with `gaux4.rgb`, alpha = `clamp(star_data.a * 2.0, 0.0, 1.0)` (stars are sky-tinted, not white).
4. **Non-remapped `ld(depth)`:** `2*near / (far + near - d*(far - near))` (used in `dbao`, `deferred`, `composite` underwater/lava/snow), whereas `water` `refraction()` uses true linear depth `2*near*far / (far + near - (2*d - 1)*(far - near))`.
5. **Double rain darkening on direct light:** `light_vertex` mixes `directLightColor` toward `ZENITH_SKY_RAIN_COLOR * luma * 0.4` (before `omniColor`), and fragment shaders multiply direct light again by `(1.0 - rainStrength * 0.75)`. `composite.vsh` underwater fog's `directLightColor` does **not** multiply by `0.4`.
6. **Water skips shadows & night vision, doubles `visibleSky`:** Non-vanilla water uses `directLightStrength * visibleSky` (so `visibleSky^2`), no shadow map, no `nightVision`, alpha = `1.0`, minimum `water_absortion = 1/9` at zero depth, no foreground refraction rejection.
7. **Shadow `z_bias` uses `2π * dither`:** `angle1 * 0.00002 ∈ [0, 0.00012566]`; `get_colored_shadow` averages all 4 detectors and colors before mixing.
8. **Waving does not wave shadows:** Neither `shadow.vsh` nor `position` (used for `shadowPos`) receives `waveOffsetWorld`.
9. **Exposure sums 5 mip taps without dividing by 5:** `target_exp = exp(-luma(sum5)) * 3.03 + 0.6`; bloom extracts `blockColor * bloom_luma` (un-exposed) and swaps `offset2` without re-applying `aspectRatioInverse`.
10. **Godray `lightpos` uses row-vector multiplication:** `vec4(astroLightPos, 1.0) * gbufferProjection`.
11. **Water `sun_reflection` switch:** Uses `worldTime > 12900` (stays on moon until `23999`), unlike `dayNightMix` and `shadowLightPosition`.
12. **TAA (`AA_TYPE == 2`):** 4-corner `±0.25 px` jitter (not applied to `prepare`, `shadow`, `damage`, or fullscreen passes); RGB (not YCoCg) `mean ± 1·σ` clamp; reprojects with `depthtex1`; history weight `[0.66, 0.99]`; guard `0/0` on uniform 3×3 patches.
13. **`R11F_G11F_B10F` main buffers:** `colortex1`, `colortex3`, `gaux1`, `gaux4` have no alpha channel and are never cleared (`*Clear = false`).