# BSL Shaders v10.1.1 — Exact Overworld Default Specification

Clean-room mathematical specification of **BSL Shaders v10.1.1** (`BSL_v10.1.1.zip`, Capt Tatsu) running in the **Overworld (`world0`)** with **zero `.txt` override file** on **Iris 1.8.12 + Minecraft 1.21.1 (macOS, OpenGL 4.1)**.

Every `#define`, `#ifdef`, buffer format, constant, sign, and quirk below is resolved directly from the pack's GLSL and `.properties` sources.

---

## Table of Contents

1. [Environment, Default Profile, Globals & Pipeline](#1-environment-default-profile-globals--pipeline)
2. [Color System & Time-of-Day Constants](#2-color-system--time-of-day-constants)
3. [Sky, Sun, Moon & Stars](#3-sky-sun-moon--stars)
4. [Clouds & `noisetex` Specification](#4-clouds--noisetex-specification)
5. [Fog & Volumetric Light Shafts](#5-fog--volumetric-light-shafts)
6. [Shadows & Ambient Occlusion](#6-shadows--ambient-occlusion)
7. [Terrain, Foliage & Forward Lighting](#7-terrain-foliage--forward-lighting)
8. [Water, Reflections, GGX Specular & Water Fog](#8-water-reflections-ggx-specular--water-fog)
9. [Post-Processing: Bloom, Exposure, Vignette, Tonemapper, Lens Flare, AA & Sharpen](#9-post-processing-bloom-exposure-vignette-tonemapper-lens-flare-aa--sharpen)
10. [Shared Utilities, Dithering & Secondary G-Buffer Passes](#10-shared-utilities-dithering--secondary-g-buffer-passes)
11. [Pixel-Parity Quirks & Edge Cases](#11-pixel-parity-quirks--edge-cases)

---

## 1. Environment, Default Profile, Globals & Pipeline

### 1.1 Active Preprocessor Context (Zero Config File, Iris 1.8.12 / MC 1.21.1 / macOS GL 4.1)

With no `BSL_v10.1.1.zip.txt` file, `shaders/lib/settings.glsl` matches **`profile.HIGH`** exactly (`shaders.properties:7`).

* **Platform macros:** BSL v10.1.1 contains **zero** `MC_OS_MAC` or `MC_GL_*` conditionals. All `#version 120` / `#version 130` passes are patched by Iris to GL 4.1 core; `shadowcomp.csh` (`#version 430 compatibility`) is **disabled** (`program.world0/shadowcomp.enabled=MULTICOLORED_BLOCKLIGHT`, and `MULTICOLORED_BLOCKLIGHT` is undefined).
* **Host-defined macros:** `IS_IRIS` (defined), `MC_VERSION = 12101` (`>= 11300`, `>= 11605`, `>= 11800`, `< 12106`, `< 12109`), `OVERWORLD` (defined by `world0/*`), `FSH` or `VSH`.
* **Host-undefined macros:** `NETHER`, `END`, `DISTANT_HORIZONS`, `VOXY`, `VOXY_PATCH`, `FOG` (leftover undefined macro; never defined anywhere in the pack).
* **Overworld Iris uniforms (MC 1.21.1):** `cloudHeight = 192.0`, `bedrockLevel = -64`.
* **Dimension mapping (`dimension.properties`):** `world0 = minecraft:overworld *`.

### 1.2 Resolved `shaders/lib/settings.glsl` Defaults

Every option affecting the Overworld is listed below with its exact resolved state and numeric value.

| Macro / Constant | Default Value | Status / Notes |
| --- | --- | --- |
| `SHADOW` | defined | ON |
| `shadowMapResolution` | `2048` | `const int` |
| `shadowDistance` | `256.0` | `const float` |
| `shadowMapBias` | `0.9` | `1.0 - 25.6 / shadowDistance` |
| `SHADOW_FILTER` | defined | ON (9-tap PCF) |
| `SHADOW_COLOR` | defined | ON (`shadowtex1` + `shadowcolor0`) |
| `SHADOW_ENTITY` | defined | ON |
| `SHADOW_BLOCK_ENTITY` | defined | ON |
| `SHADOW_VEGETATION` | defined | ON |
| `SHADOW_CLOUD` | undefined | OFF |
| `sunPathRotation` | `-40.0` | `const float` (degrees) |
| `SHADOW_BIAS` | `0` | Light-direction bias |
| `SHADOW_PIXEL` | `0` | Off (no world-space shadow snapping) |
| `SHADOW_SKY_FALLOFF` | `0.7333` | Unused while `SHADOW` is defined |
| `AO` | defined | ON |
| `AO_METHOD` | `0` | Modern (depth-reconstructed normal) |
| `AO_STRENGTH` | `1.00` | Exponent applied after bilateral blur |
| `ambientOcclusionLevel` | `1.00` | `const float` (vanilla AO intensity) |
| `MULTICOLORED_BLOCKLIGHT` | undefined | OFF (`shadowcomp` disabled) |
| `MCBL_FOG` | defined | Guarded; active branch tweaks only `lightShafts.glsl` early-out (see §5.5) |
| `MCBL_SS` | undefined | OFF |
| `DESATURATION` | defined | ON |
| `DESATURATION_FACTOR` | `1.5` | Scale = `1.0 - 1.5 * 0.4 = 0.4` |
| `DYNAMIC_HANDLIGHT` | `2` | Full (world + hand) |
| `HALF_LAMBERT` | undefined | OFF |
| `ADVANCED_MATERIALS` | undefined | OFF (disables PBR, normal maps, parallax, self-shadow, directional lightmap, rain puddles, rough reflections, opaque specular) |
| `MATERIAL_FORMAT` | `1` | labPBR 1.3 (inactive) |
| `REFLECTION` | `2` | Full (SSR + sky + clouds) |
| `REFLECTION_TRANSLUCENT` | defined | ON |
| `REFLECTION_MODE` | `1` | Balanced (`errMult = 1.3` when `WATER_NORMALS != 0`) |
| `REFLECTION_PREVIOUS` | undefined | OFF (uses current-frame `colortex5` from `deferred1`) |
| `SPECULAR_HIGHLIGHT` | `2` | Full (water/translucent active; opaque inactive without `ADVANCED_MATERIALS`) |
| `SPECULAR_HIGHLIGHT_ROUGH` | undefined | OFF (applies `1.0 - roughness * roughness`) |
| `REFLECTION_SKY_FALLOFF` | `1` | `skyOcclusion = lightmap.y` (then squared) |
| `REFLECTION_SKYBOX` | undefined | OFF (`zThreshold = 1.0`) |
| `DIRECTIONAL_LIGHTMAP` | undefined | OFF (also requires `ADVANCED_MATERIALS`) |
| `NORMAL_PLANTS` | defined | ON (`foliage` normal forced to `upVec`) |
| `PARALLAX_PORTAL` | defined | ON (applies to `blockID == 203` even without `ADVANCED_MATERIALS`) |
| `EMISSIVE` | `2` | Full |
| `EMISSIVE_HARDCODED` | `0` | Default HSV-based curve |
| `GLOWING_ORES` | undefined | OFF |
| `EMISSIVE_INTENSITY` | `4.0` | Linear multiplier |
| `EMISSIVE_CURVE` | `1.00` | Exponent |
| `EMISSIVE_RECOLOR` | undefined | OFF |
| `SSS` | defined | Inactive without `ADVANCED_MATERIALS` (`subsurface = 0.0`) |
| `BASIC_SSS` | defined | ON |
| `ENTITY_FLASH` | defined | ON |
| `REFRACTION` | `0` | OFF |
| `ALBEDO_BALANCING` | defined | ON |
| `ALPHA_BLEND` | `0` | Gamma (`sqrt`-encoded `colortex0` during gbuffers & `deferred1` output) |
| `CLOUDS` | `2` | **Volumetric** (`1` = Skybox, `2` = Volumetric, `3` = Vanilla) |
| `CLOUD_BASE` | `0` | Perlin (`noisetex.r`) |
| `CLOUD_DENSITY` | `4` | Integer |
| `CLOUD_AMOUNT` | `10.0` | Float |
| `CLOUD_HEIGHT` | `-1` | Auto (`cloudHeight` uniform = `192.0` on Iris MC 1.21.1) |
| `CLOUD_SCALE` | `12.0` | Float |
| `CLOUD_STRETCH` | `1.0` | Float |
| `CLOUD_THICKNESS` | `5` | Integer |
| `CLOUD_DETAIL` | `1.0` | Float |
| `CLOUD_SPEED` | `1.00` | Float |
| `CLOUD_OPACITY` | `1.0` | Float |
| `CLOUD_BRIGHTNESS` | `1.0` | Float |
| `CLOUD_REVEAL` | defined | ON |
| `FOG_DENSITY` | `1.00` | Base density |
| `FOG_HEIGHT` | defined | ON |
| `FOG_HEIGHT_Y` | `62` | Reference world Y |
| `FOG_HEIGHT_FALLOFF` | `7.00` | `exp2(7.0) = 128.0` |
| `FOG_DENSITY_NIGHT` | `4.00` | Night multiplier |
| `FOG_DENSITY_WEATHER` | `1.50` | Rain multiplier |
| `FOG_DENSITY_COLD/DRY/DAMP` | `1.00` | All `1.00` -> `fogDensity == 1.0` everywhere by default |
| `FOG_DENSITY_INDOOR` | `1.00` | Indoor multiplier |
| `FAR_VANILLA_FOG` | `2` | Nether & End only -> `FAR_VANILLA_FOG_OVERWORLD` is **undefined** |
| `FOG_INTERIOR` | undefined | OFF (`exteriorFactor = eBS`) |
| `SKY_DENSITY_D` / `SKY_EXPOSURE_D` | `0.35` / `0.00` | Day |
| `SKY_DENSITY_N` / `SKY_EXPOSURE_N` | `0.65` / `0.00` | Night |
| `SKY_DENSITY_W` / `SKY_EXPOSURE_W` | `1.50` / `0.00` | Weather |
| `SKY_HORIZON_N` / `SKY_HORIZON_F` | `1.00` / `1.50` | Horizon gradient exponents |
| `SKY_DESATURATION` | defined | ON |
| `SKY_GROUND` | `2` | Full (primary sky + reflections) |
| `SKY_UNDERGROUND` | undefined | OFF |
| `SKY_DEFERRED` | undefined | OFF (sky rendered in `gbuffers_skybasic` + `gbuffers_skytextured`) |
| `SHADER_SUN_MOON` | undefined | **OFF** (vanilla textured sun/moon rendered in `gbuffers_skytextured`) |
| `SUN_MOON_GROUND` | defined | ON |
| `STARS` | defined | ON |
| `AURORA` | `0` | OFF |
| `SKYBOX_INTENSITY` / `SKYBOX_OPACITY` | `1.00` / `0.50` | Custom skyboxes only |
| `SUN_INTENSITY` / `MOON_INTENSITY` | `1.50` / `1.50` | Squared (`2.25`) when applied |
| `SHADER_SUN_MOON_SHAPE` / `SIZE` | `0` / `1.00` | Round; `SIZE` still scales GGX area-light `sunSize` |
| `WATER_MODE` | `0` | Default (`waterColor.rgb * waterColor.a`) |
| `WATER_ALPHA_MODE` | `0` | Flat (`waterAlpha = 0.70`) |
| `WATER_NORMALS` | `1` | Worley (`noisetex.g`) |
| `WATER_PARALLAX` | defined | ON (4 iterations) |
| `WATER_SHADOW_COLOR` | undefined | OFF (water discarded in `shadow.fsh`) |
| `WATER_CAUSTICS` | undefined | OFF |
| `WATER_BUMP` | `1.00` | Height multiplier |
| `WATER_DETAIL` | `0.25` | Mix weight of high-frequency octave |
| `WATER_SHARPNESS` | `0.2` | Finite-difference offset |
| `WATER_SPEED` | `1.00` | Wind multiplier |
| `WATER_FOG` | `0` | **Underwater Only** (no surface-to-bed water fog in `gbuffers_water`) |
| `WATER_FOG_DENSITY` | `1.00` | `waterFogRange = 64.0` |
| `WATER_PIXEL` | `0` | Off |
| `ANIMATION_STRENGTH` / `SPEED` | `1.00` / `1.00` | Vertex waving & water/cloud animation |
| `WORLD_TIME_ANIMATION` | undefined | OFF (`time = frameTimeCounter * 1.0`) |
| `WAVING_*` | all 10 defined | `GRASS`, `CROP`, `PLANT`, `TALL_PLANT`, `LEAF`, `VINE`, `WATER`, `LAVA`, `FIRE`, `LANTERN` |
| `LIGHT_SHAFT` | defined | ON |
| `LIGHT_SHAFT_STRENGTH` | `1.00` | Multiplier |
| `LIGHT_SHAFT_MORNING/DAY/NIGHT/WEATHER_FALLOFF` | `0.25` / `0.10` / `0.50` / `8.0` | Phase-function sharpness |
| `WEATHER_PERBIOME` / `WEATHER` | defined / defined | ON; `WEATHER_OPACITY = 1.00` |
| `DOF` / `MOTION_BLUR` | undefined / undefined | OFF (`composite2` and `composite3` disabled) |
| `BLOOM_RADIUS` | `3` | High (7 tiles, LODs 1–7) |
| `BLOOM_STRENGTH` | `1.00` | Mix factor `0.2 * 1.00 = 0.2` |
| `BLOOM_CONTRAST` | `0` | Linear mix |
| `DISABLE_BLOOM` / `DIRTY_LENS` | undefined / undefined | Bloom ON, dirty lens OFF |
| `LENS_FLARE` | defined | ON; `LENS_FLARE_STRENGTH = 1.00` |
| `VIGNETTE` | defined | ON; `VIGNETTE_STRENGTH = 1.06` |
| `CHROMATIC_ABERRATION` | `0` | OFF |
| `UNDERWATER_DISTORTION` | defined | ON |
| `FXAA` | defined | ON (`FXAA_SUBPIXEL = 0.50`, `FXAA_EDGE_SENSITIVITY = 1`) |
| `TAA` | defined | ON (`TAA_MODE = 0` Smooth, `TAA_SELECTIVE` undefined) |
| `SHARPEN` | `-1` | Auto -> **`SHARPEN_ENABLED` defined** (`FXAA && TAA`); `SHARPEN_CLAMP` defined |
| `EXPOSURE` | `0.00` | Fixed gain `exp2(2.0 + 0.0) = 4.0` |
| `AUTO_EXPOSURE` / `CLASSIC_EXPOSURE` | undefined / undefined | OFF |
| `COLOR_GRADING` | undefined | OFF |
| `TONEMAP_LOWER_CURVE` / `UPPER_CURVE` | `1.0` / `1.0` | Power `1.0` (identity) |
| `TONEMAP_WHITE_CURVE` | `2.0` | `x / sqrt(x^2 + 1)` |
| `TONEMAP_WHITE_PATH` | `1.00` | Symmetric desat/resat matrix |
| `SATURATION` / `VIBRANCE` | `1.00` / `1.00` | Identity at default |
| `NIGHT_MOON_PHASE` | defined | ON |
| `SKY_VANILLA` / `USE_FOG_COLOR` | undefined / undefined | OFF |
| `OUTLINE` | `0` | OFF (`OUTLINE_ENABLED` undefined) |
| `TOON_LIGHTMAP` / `RETRO_FILTER` / `WORLD_CURVATURE` / `WHITE_WORLD` | undefined | OFF |

### 1.3 Pack Directives (`shaders.properties` & `final.glsl`)

| Directive | Value | Source |
| --- | --- | --- |
| `dynamicHandLight` | `true` | `shaders.properties:11` |
| `oldHandLight` | `false` | `shaders.properties:12` |
| `oldLighting` | `false` | `shaders.properties:13` |
| `particles.ordering` | `mixed` | `shaders.properties:14` |
| `separateAo` | `true` | `shaders.properties:15` (vanilla AO in `gl_Color.a`, not baked into `gl_Color.rgb`) |
| `underwaterOverlay` | `false` | `shaders.properties:16` |
| `vignette` | `false` | `shaders.properties:17` |
| `beacon.beam.depth` | `true` | `shaders.properties:135` |
| `shadowHardwareFiltering` | `true` | `final.glsl:37` (enables 2×2 HW PCF on `sampler2DShadow`) |
| `shadowDistanceRenderMul` | `1.0` | `final.glsl:38` |
| `shadowIntervalSize` | `2.0` | **Not declared** in pack -> Iris/OptiFine default `2.0` |
| `noiseTextureResolution` | `512` | `final.glsl:41` |
| `drynessHalflife` | `5.0` | `final.glsl:43` (seconds) |
| `wetnessHalflife` | `30.0` | `final.glsl:44` (seconds) |
| `eyeBrightnessHalflife` | `10.0` | **Not declared** in pack -> Iris/OptiFine default `10.0` |
| `centerDepthHalflife` | `1.0` | **Not declared** in pack -> Iris/OptiFine default `1.0` |
| `alphaTest.gbuffers_block` | `GREATER 0.005` | `shaders.properties:128` |
| `alphaTest.gbuffers_clouds` | `GREATER 0.005` | `shaders.properties:129` |
| `alphaTest.gbuffers_hand` | `GREATER 0.005` | `shaders.properties:130` |
| `alphaTest.gbuffers_water` | `GREATER 0.001` | `shaders.properties:131` |
| `alphaTest.gbuffers_weather` | `GREATER 0.0001` | `shaders.properties:132` |
| `texture.noise` | `tex/noise.png` | `shaders.properties:138` (`blur: true, clamp: false`) |
| `texture.composite.colortex7` | `tex/dirt.png` | `shaders.properties:139` (unused while `DIRTY_LENS` is off) |

### 1.4 Render Targets & Default Buffer Lifecycle

Formats declared in `final.glsl:22-35`; clear flags in `composite.glsl:99` and `composite5.glsl:54`; mipmap flags in `composite4.glsl:21`, `composite6.glsl:23`, `composite7.glsl:46`:

| Buffer | Alias | Format | Clear? | Mipmap (default) | Default Role in Overworld |
| --- | --- | --- | --- | --- | --- |
| `colortex0` | `gcolor` | `R11F_G11F_B10F` | `true` | `true` (`composite4`) | Main HDR scene (`sqrt`-encoded during gbuffers & `deferred1` out; linear after `composite` in) |
| `colortex1` | `gdepth` | `RGB8` | `true` | `true` (`composite6/7` via `LIGHT_SHAFT`) | `vlAlbedo` (`gbuffers_water`) -> encoded VL (`composite`) -> bloom atlas (`composite4`) -> LDR gamma (`composite5/6/7`) |
| `colortex2` | `gnormal` | `RGBA16` | **`false`** | `false` | `.r` = temporal `visibleSun` at `[2pw,4pw)×[0,2ph)`; `.gba` = TAA previous-frame LDR color |
| `colortex3` | `composite` | `RGB8` | `true` | `false` | Unused by default (only written by `gbuffers_entities_glowing` as `(0,0,1,1)`) |
| `colortex4` | `gaux1` | `R8` | `true` | `false` | Raw AO (`deferred`) -> normalized `cloudViewLength` (`deferred1`) |
| `colortex5` | `gaux2` | `RGB10_A2` | **`false`** | `false` | Encoded reflection color `pow(rgb, 0.125) * 0.5`, `.a = float(z < 1.0)` (`deferred1`) |
| `colortex6` | `gaux3` | `RGBA16` | `true` | `false` | Unused by default |
| `colortex7` | `gaux4` | `RGBA16` | `true` | `false` | Unused by default |

> **Active pass order (default):** `shadow` (`shadowcomp` off) -> `gbuffers_skybasic` -> `gbuffers_skytextured` -> `gbuffers_clouds` (all fragments `discard`) -> `gbuffers_terrain` / `basic` / `textured` / `block` / `entities` / `entities_glowing` / `spidereyes` / `armor_glint` / `beaconbeam` / `damagedblock` / `hand` -> `deferred` (AO -> `4`) -> `deferred1` (AO blur, fog, volumetric clouds, `sqrt` encode, reflection buffer -> `0, 4, 5`) -> `gbuffers_water` (translucent -> `0, 1`) -> `gbuffers_weather` (`0`) -> `composite` (square `0`, underwater fog, light shafts, `darknessLightFactor` -> `0, 1`) -> `composite1` (4-tap VL blur + add -> `0`) -> (`composite2` off, `composite3` off) -> `composite4` (7-tile bloom -> `1`) -> `composite5` (underwater distort, bloom, vignette, tonemap, lens flare, gamma `1/2.2`, saturation, grain -> `1, 2`) -> `composite6` (FXAA -> `1`) -> `composite7` (TAA -> `1, 2`) -> `final` (sharpen -> backbuffer).

### 1.5 Time, Shadow Fade & Sun Direction Formulas

BSL v10.1.1 has no `time.glsl`. Custom time uniforms are declared in `shaders.properties:149-155` (the older `sunAngle` spline is commented out):

```glsl
// shaders.properties (exact)
timeAngle      = worldTime / 24000.0;
shadowFadeOut1 = clamp((worldTime - 12330.0) / 230.0, 0.0, 1.0); // 12330..12560
shadowFadeIn1  = clamp((worldTime - 13010.0) / 220.0, 0.0, 1.0); // 13010..13230
shadowFadeOut2 = clamp((worldTime - 22770.0) / 220.0, 0.0, 1.0); // 22770..22990
shadowFadeIn2  = clamp((worldTime - 23440.0) / 230.0, 0.0, 1.0); // 23440..23670
shadowFade     = 1.0 - (shadowFadeOut1 - shadowFadeIn1 + shadowFadeOut2 - shadowFadeIn2);
timeBrightness = max(sin(timeAngle * 6.28318530718), 0.0);

// Blindness custom uniform (shaders.properties:158-159)
blindFactorSqrt = clamp(blindness * 2.0 - 1.0, 0.0, 1.0);
blindFactor     = blindFactorSqrt * blindFactorSqrt;
```

> **Note:** `shadowFade = 0.0` strictly on `worldTime ∈ [12560, 13010]` (sunset) and `[22990, 23440]` (sunrise). The `lightVec` flip occurs at `timeAngle = 0.5325` (`worldTime = 12780`) and `0.9675` (`worldTime = 23220`), directly inside the zero windows.

**Sun, Up, East & Light vectors** (identical in every vertex shader; e.g. `gbuffers_terrain.glsl:570-579`):

```glsl
const vec2 sunRotationData = vec2(
     cos(-40.0 * 0.01745329251994), //  0.766044443119
    -sin(-40.0 * 0.01745329251994)  //  0.642787609686
);
float ang = fract(timeAngle - 0.25);
ang = (ang + (cos(ang * 3.14159265358979) * -0.5 + 0.5 - ang) / 3.0) * 6.28318530717959;
vec3 sunVecWorld = normalize(vec3(-sin(ang), cos(ang) * sunRotationData.x, cos(ang) * sunRotationData.y));
// In shaders (view space):
sunVec  = normalize((gbufferModelView * vec4(vec3(-sin(ang), cos(ang) * sunRotationData) * 2000.0, 1.0)).xyz);
upVec   = normalize(gbufferModelView[1].xyz);
eastVec = normalize(gbufferModelView[0].xyz);
```

**Visibility & interpolation weights** (`lightColor.glsl:60-61`, `lightSkyColor.glsl:2`, fragment headers):

```glsl
float eBS              = eyeBrightnessSmooth.y / 240.0;
float sunVisibility    = clamp(dot( sunVec, upVec) * 10.0 + 0.5, 0.0, 1.0);
float moonVisibility   = clamp(dot(-sunVec, upVec) * 10.0 + 0.5, 0.0, 1.0);
float sunSkyVisibility = clamp(dot( sunVec, upVec) *  2.0 + 0.5, 0.0, 1.0);

vec3 lightVec = sunVec * ((timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0);
// Note: gbuffers_skybasic writes (1.0 - 2.0 * float(timeAngle > 0.5325 && timeAngle < 0.9675)) — identical except exact boundary.

float mefade = 1.0 - clamp(abs(timeAngle - 0.5) * 8.0 - 1.5, 0.0, 1.0);
// 0.0 for worldTime <= 4500 or >= 19500 (morning); 1.0 for worldTime in [7500, 16500] (evening).
float dfade  = 1.0 - pow(1.0 - timeBrightness, 1.5);
```

---

## 2. Color System & Time-of-Day Constants

> **Gamma convention:** Palette constants in `lib/color/*.glsl` are **squared** (`c * c`), **NOT** raised to `2.2`! `pow(..., vec3(2.2))` is used only for albedo textures, `SKY_VANILLA` (disabled), and `gbuffers_skytextured`.

### 2.1 Base Palette Constants (Default Overworld)

| Variable | Formula (in `sqrt` / perceptual space) | Raw 8-bit `(R,G,B)` × `I` | Exact `sqrt`-space value | Exact linear (`c * c`) value |
| --- | --- | --- | --- | --- |
| `lightMorning` | `vec3(255, 160, 80) * 1.20 / 255.0` | `(255, 160, 80) × 1.20` | `(1.20000000, 0.75294118, 0.37647059)` | `(1.44000000, 0.56692042, 0.14173010)` |
| `lightDay` | `vec3(196, 220, 255) * 1.40 / 255.0` | `(196, 220, 255) × 1.40` | `(1.07607843, 1.20784314, 1.40000000)` | `(1.15794479, 1.45888504, 1.96000000)` |
| `lightEvening` | `vec3(255, 160, 80) * 1.20 / 255.0` | `(255, 160, 80) × 1.20` | `(1.20000000, 0.75294118, 0.37647059)` | identical to `lightMorning` |
| `ambientMorning` | `vec3(255, 204, 144) * 0.35 / 255.0` | `(255, 204, 144) × 0.35` | `(0.35000000, 0.28000000, 0.19764706)` | `(0.12250000, 0.07840000, 0.03906436)` |
| `ambientDay` | `vec3(120, 172, 255) * 0.60 / 255.0` | `(120, 172, 255) × 0.60` | `(0.28235294, 0.40470588, 0.60000000)` | `(0.07972318, 0.16378685, 0.36000000)` |
| `ambientEvening` | `vec3(255, 204, 144) * 0.35 / 255.0` | `(255, 204, 144) × 0.35` | `(0.35000000, 0.28000000, 0.19764706)` | identical to `ambientMorning` |
| `lightNight` (`moonPhase=0`) | `vec3(96, 192, 255) * 1.00 * nightMult / 255.0` | `(96, 192, 255) × 0.30` | `(0.11294118, 0.22588235, 0.30000000)` | `(0.01275571, 0.05102284, 0.09000000)` |
| `ambientNight` (`moonPhase=0`) | `vec3(96, 192, 255) * 0.60 * nightMult / 255.0` | `(96, 192, 255) × 0.18` | `(0.06776471, 0.13552941, 0.18000000)` | `(0.00459206, 0.01836822, 0.03240000)` |
| `minLightColSqrt` | `vec3(128, 128, 128) * 0.50 / 255.0` | `(128, 128, 128) × 0.50` | `(0.25098039, 0.25098039, 0.25098039)` | `minLightCol = sq * 0.04 = (0.00251965, ...)` |
| `blocklightColSqrt` | `vec3(255, 212, 160) * 0.85 / 255.0` | `(255, 212, 160) × 0.85` | `(0.85000000, 0.70666667, 0.53333333)` | `(0.72250000, 0.49937778, 0.28444444)` |
| `skyColSqrt` | `vec3(96, 160, 255) * 1.00 / 255.0` | `(96, 160, 255) × 1.00` | `(0.37647059, 0.62745098, 1.00000000)` | `(0.14173010, 0.39369473, 1.00000000)` |
| `fogColSqrt` | `vec3(96, 160, 255) * 1.00 / 255.0` | `(96, 160, 255) × 1.00` | `(0.37647059, 0.62745098, 1.00000000)` | `(0.14173010, 0.39369473, 1.00000000)` |
| `waterColorSqrt` (`vec4`) | `vec4(vec3(64, 160, 255) / 255.0, 1.0) * 0.35` | `(64, 160, 255) × 0.35` | `(0.08784314, 0.21960784, 0.35000000, 0.35)` | `(0.00771642, 0.04822760, 0.12250000, 0.1225)` |

Additional `waterColor.glsl` constants: `waterAlpha = 0.70`, `waterFogRange = 64.0`.
Moon phase multiplier (`NIGHT_MOON_PHASE` defined):
```glsl
const float moonPhaseMultiplier[8] = float[8](1.0, 0.875, 0.75, 0.625, 0.5, 0.625, 0.75, 0.875);
float nightMult = 0.3 * moonPhaseMultiplier[moonPhase];
```

### 2.2 Per-Biome `weatherCol` (`lightColor.glsl:29-55`, `WEATHER_PERBIOME` ON)

Each `vec4` is `vec4(vec3(R, G, B) / 255.0, 1.0) * 1.20` (all default intensities = `1.20`, so `.a = 1.20`):

| Preset | 8-bit `(R, G, B)` | Exact `.rgb` (`.a = 1.20`) |
| --- | --- | --- |
| `weatherRain` (default/plains) | `(176, 224, 255)` | `(0.82823529, 1.05411765, 1.20000000)` |
| `weatherCold` (`isCold`) | `(216, 240, 255)` | `(1.01647059, 1.12941176, 1.20000000)` |
| `weatherDesert` (`isDesert`) | `(255, 232, 180)` | `(1.20000000, 1.09176471, 0.84705882)` |
| `weatherBadlands` (`isMesa`) | `(255, 216, 176)` | `(1.20000000, 1.01647059, 0.82823529)` |
| `weatherSwamp` (`isSwamp`) | `(200, 224, 160)` | `(0.94117647, 1.05411765, 0.75294118)` |
| `weatherMushroom` (`isMushroom`) | `(216, 216, 255)` | `(1.01647059, 1.01647059, 1.20000000)` |
| `weatherSavanna` (`isSavanna`) | `(224, 224, 224)` | `(1.05411765, 1.05411765, 1.05411765)` |
| `weatherJungle` (`isJungle`) | `(176, 232, 232)` | `(0.82823529, 1.09176471, 1.09176471)` |

```glsl
float weatherWeight = clamp(isCold + isDesert + isMesa + isSwamp + isMushroom + isSavanna + isJungle, 0.0, 1.0);
vec4 weatherCol = mix(
    weatherRain,
    (weatherCold * isCold + weatherDesert * isDesert + weatherBadlands * isMesa +
     weatherSwamp * isSwamp + weatherMushroom * isMushroom + weatherSavanna * isSavanna +
     weatherJungle * isJungle) / max(weatherWeight, 0.0001),
    weatherWeight
);
```
Biome weights are smoothed in `shaders.properties:171-180` with `smooth(..., 10, 10)` (10 s half-life). `isCold` includes altitude-gated terms for windswept hills/shores (`cameraPosition.y >= 113.0`), taiga (`>= 153.0`), and old-growth pine taiga (`>= 193.0`).

### 2.3 Derived Light & Specular Colors

```glsl
// lightColor.glsl:74-84
vec3 lightSun   = mix(mix(lightMorning, lightEvening, mefade), lightDay, dfade);
vec3 ambientSun = mix(mix(ambientMorning, ambientEvening, mefade), ambientDay, dfade);

vec3 lightColRaw  = mix(lightNight, lightSun, sunVisibility);
vec3 lightColSqrt = mix(lightColRaw, dot(lightColRaw, vec3(0.299, 0.587, 0.114)) * weatherCol.rgb, rainStrength);
vec3 lightCol     = lightColSqrt * lightColSqrt;

vec3 ambientColRaw  = mix(ambientNight, ambientSun, sunVisibility);
vec3 ambientColSqrt = mix(ambientColRaw, dot(ambientColRaw, vec3(0.299, 0.587, 0.114)) * weatherCol.rgb, rainStrength);
vec3 ambientCol     = ambientColSqrt * ambientColSqrt;

// lightSkyColor.glsl:4-6 (note: lightSkyCol itself is unused; sunSkyVisibility IS used heavily)
vec3 lightSkyColRaw  = mix(lightNight, lightSun, sunSkyVisibility);
vec3 lightSkyColSqrt = mix(lightSkyColRaw, dot(lightSkyColRaw, vec3(0.299, 0.587, 0.114)) * weatherCol.rgb, rainStrength);
vec3 lightSkyCol     = lightSkyColSqrt * lightSkyColSqrt;

// specularColor.glsl:15-37 (at default, metalness == 0.0)
vec3 GetSpecularColor(float skylight, float metalness, vec3 baseReflectance) {
    vec3 lightME        = mix(lightMorning, lightEvening, mefade);
    vec3 lightDaySpec   = mix(sqrt(lightME), sqrt(lightDay), dfade * 0.7);
    vec3 lightNightSpec = sqrt(lightNight * moonPhaseMultiplier[moonPhase] * 1.00 * 0.2);
    vec3 specularColor  = mix(lightNightSpec, lightDaySpec * lightDaySpec, sunVisibility);
    specularColor      *= specularColor * skylight;
    // With metalness == 0.0 the next line is pow(specularColor, 1) * pow(..., 0) = identity:
    specularColor = pow(specularColor, vec3(1.0 - 0.5 * metalness)) *
                    pow(max(length(specularColor), 0.0001), 0.5 * metalness);
    return specularColor;
}
```
> **Note:** At default settings `lightMorning == lightEvening`, so `lightME == lightMorning` regardless of `mefade`.

### 2.4 Exact Evaluated Values (`rainStrength = 0`, `moonPhase = 0`, `eBS = 1`)

#### Primary benchmark ticks: `worldTime = 1500` and `worldTime = 4500`

| Quantity | `worldTime = 1500` | `worldTime = 4500` |
| --- | --- | --- |
| `timeAngle` | `0.06250000` (`1/16`) | `0.18750000` (`3/16`) |
| `shadowFade` | `1.00000000` | `1.00000000` |
| `timeBrightness` | `0.38268343` (`sin(π/8)`) | `0.92387953` (`sin(3π/8)`) |
| `ang` (rad) | `5.32130253` | `6.00126431` |
| `sunVecWorld` | `(0.82026992, 0.43815951, 0.36765948)` | `(0.27820132, 0.73580314, 0.61741215)` |
| Sun elevation | `25.986510°` | `47.375124°` |
| `sunVisibility` / `moonVisibility` / `sunSkyVisibility` | `1.0` / `0.0` / `1.0` | `1.0` / `0.0` / `1.0` |
| `lightVec` sign | `+sunVec` | `+sunVec` |
| `mefade` | `0.00000000` | `0.00000000` |
| `dfade` | `0.51497749` | `0.97899841` |
| `lightSun` (= `lightColSqrt`) | `(1.13618318, 0.98720544, 0.90356519)` | `(1.07868098, 1.19828947, 1.37850426)` |
| `ambientSun` (= `ambientColSqrt`) | `(0.31516329, 0.34422072, 0.40484976)` | `(0.28377364, 0.40208686, 0.59154995)` |
| `lightCol` (linear) | `(1.29091222, 0.97457459, 0.81643005)` | `(1.16355266, 1.43589766, 1.90027398)` |
| `ambientCol` (linear) | `(0.09932790, 0.11848791, 0.16390333)` | `(0.08052748, 0.16167384, 0.34993134)` |
| `lightSkyCol` (linear) | `(1.29091222, 0.97457459, 0.81643005)` | `(1.16355266, 1.43589766, 1.90027398)` |
| `GetSpecularColor(1, 0, ·)` | `(1.33298558, 0.81828827, 0.44974381)` | `(1.24177283, 1.10911918, 1.01588725)` |
| `skyExposure` (`exp2(0.75*(tb-1))`) | `0.72548243` | `0.96120073` |
| `lightSun^3` (used in sky/fog) | `(1.46671276, 0.96210534, 0.73769778)` | `(1.25510212, 1.72062105, 2.61953577)` |
| `lightShaftFactor` | `0.01925975` | `0.01114181` |
| `waterFogTint` (`eBS=1`) | `(1.50751988, 1.32659234, 1.22617377)` | `(1.71227521, 1.88634939, 2.15091556)` |
| `waterFogColor` (`eBS=1`) | `(0.00205200, 0.01128578, 0.02649639)` | `(0.00233071, 0.01604783, 0.04647913)` |
| `cloudAmbientCol` (`0.8 * ambientCol`) | `(0.07946232, 0.09479032, 0.13112267)` | `(0.06442198, 0.12933907, 0.27994507)` |

#### Additional reference ticks (`0`, `6000`, `12500`, `18000`)

| `worldTime` | `timeAngle` | `shadowFade` | `timeBrightness` | `sunVis` / `sunSkyVis` | `lightCol` (linear) | `ambientCol` (linear) |
| --- | --- | --- | --- | --- | --- | --- |
| `0` | `0.0000` | `1.0000` | `0.0000` | `1.0000` / `0.8297` | `(1.440000, 0.566920, 0.141730)` | `(0.122500, 0.078400, 0.039064)` |
| `6000` | `0.2500` | `1.0000` | `1.0000` | `1.0000` / `1.0000` | `(1.157945, 1.458885, 1.960000)` | `(0.079723, 0.163787, 0.360000)` |
| `12500` | `0.5208` | `0.2609` | `0.0000` | `1.0000` / `0.6218` | `(1.440000, 0.566920, 0.141730)` | `(0.122500, 0.078400, 0.039064)` |
| `18000` | `0.7500` | `1.0000` | `0.0000` | `0.0000` / `0.0000` | `(0.012756, 0.051023, 0.090000)` | `(0.004592, 0.018368, 0.032400)` |

---

## 3. Sky, Sun, Moon & Stars

With `SKY_DEFERRED` undefined, the primary sky is drawn in **`gbuffers_skybasic`** (followed by **`gbuffers_skytextured`**), encoded with `sqrt` + dither into `colortex0`, and decoded in **`deferred1`** before clouds are composited.

### 3.1 `GetSkyColor` (`lib/atmospherics/sky.glsl`, resolved defaults)

```glsl
vec3 GetSkyColor(vec3 viewPos, bool isReflection) {
    vec3 nViewPos = normalize(viewPos);
    float VoU = clamp(dot(nViewPos,  upVec), -1.0, 1.0);
    float VoL = clamp(dot(nViewPos, sunVec), -1.0, 1.0);

    float groundDensity = 0.1 * (4.0 - 3.0 * sunSkyVisibility) *
                          (10.0 * rainStrength * rainStrength + 1.0);

    float exposure      = exp2(timeBrightness * 0.75 - 0.75);
    float nightExposure = exp2(-3.5); // 0.088388347648

    // NOTE: VoL is in [-1, 1], NOT [0, 1]! So gradientCurve spans [2.0, 1.0].
    float gradientCurve = mix(1.50, 1.00, VoL);
    float baseGradient  = exp(-(1.0 - pow(1.0 - max(VoU, 0.0), gradientCurve)) / 0.35);

    // SKY_GROUND == 2 (applies both to primary sky and reflections):
    float groundVoU = clamp(-VoU * 1.015 - 0.015, 0.0, 1.0);
    float ground    = 1.0 - exp(-groundDensity * max(fogDensity, 0.125) / groundVoU);
    // When groundVoU == 0.0, guard to ground = 1.0 (matches IEEE -inf -> exp(-inf) = 0).

    // Day sky (Rayleigh-like)
    vec3 sky = skyCol * baseGradient;
    sky = sky / sqrt(sky * sky + 1.0) * exposure * sunSkyVisibility;

    // Solar glow + horizon scattering (Mie-like)
    float sunMix     = pow((VoL * 0.5 + 0.5) * clamp(1.0 - VoU, 0.0, 1.0), 2.0 - sunSkyVisibility) *
                       pow(1.0 - timeBrightness * 0.6, 3.0);
    float horizonMix = pow(1.0 - abs(VoU), 2.5) * 0.125;
    float lightMix   = 1.0 - (1.0 - sunMix) * (1.0 - horizonMix);

    vec3 lightSky = pow(lightSun, vec3(4.0 - sunSkyVisibility)) * baseGradient;
    lightSky = lightSky / (1.0 + lightSky * rainStrength);

    sky = mix(sqrt(sky * (1.0 - lightMix)), sqrt(lightSky), lightMix);
    sky *= sky;

    // Night sky
    float nightGradient = exp(-max(VoU, 0.0) / 0.65);
    vec3 nightSky = lightNight * lightNight * nightGradient * nightExposure;
    float maxSunVisibility = max(sunVisibility, sunSkyVisibility);
    sky = mix(nightSky, sky, maxSunVisibility * maxSunVisibility);

    // Weather sky
    float rainGradient = exp(-max(VoU, 0.0) / 1.50);
    vec3 weatherSky = weatherCol.rgb * weatherCol.rgb;
    weatherSky *= GetLuminance(ambientCol / weatherSky) * (0.2 * sunSkyVisibility + 0.2);
    sky = mix(sky, weatherSky * rainGradient, rainStrength);

    sky *= ground;
    // IS_IRIS void fade (bedrockLevel = -64 in MC 1.21.1):
    sky *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
    return sky;
}
```

#### Reference `GetSkyColor` values (linear, clear, `eBS=1`, `cameraPosition.y > -58`)

| Direction | `worldTime = 1500` | `worldTime = 4500` |
| --- | --- | --- |
| Zenith `(0, 1, 0)` | `(0.00590518, 0.01639963, 0.04159781)` | `(0.00782385, 0.02172808, 0.05511345)` |
| Horizon toward sun (`VoU=0`) | `(0.52212678, 0.45537015, 0.46671342)` | `(0.23094442, 0.46483381, 0.82536348)` |
| Horizon opposite sun (`VoU=0`) | `(0.18321026, 0.30233631, 0.47714295)` | `(0.20090739, 0.42991191, 0.77953983)` |
| Directly toward sun (`sunVec`) | `(0.08154966, 0.10287238, 0.16127010)` | `(0.01810106, 0.04784674, 0.11765500)` |

### 3.2 `gbuffers_skybasic` & `deferred1` Sky Round-Trip

* **VSH (`gbuffers_skybasic.glsl:148-178`):** `gl_Position = ftransform()` (no TAA jitter). Sets `alpha = 0.0` when `renderStage == MC_RENDER_STAGE_STARS` or `renderStage == MC_RENDER_STAGE_MOON` (suppressing vanilla stars and the vanilla sunset gradient); otherwise `alpha = 1.0`.
* **FSH (`gbuffers_skybasic.glsl:84-123`):**
  1. `screenPos = vec4(gl_FragCoord.xy / vec2(viewWidth, viewHeight), gl_FragCoord.z, 1.0)`; unproject to `viewPos`.
  2. `albedo = GetSkyColor(viewPos.xyz, false)`.
  3. `if (moonVisibility > 0.0) DrawStars(albedo, viewPos.xyz)` (§3.4).
  4. `dither = Bayer8(gl_FragCoord.xy)`.
  5. `SunGlare(albedo, viewPos.xyz, lightCol)` (§3.5 — **no-op on land** because `LIGHT_SHAFT` is defined; only adds when `isEyeInWater == 1`).
  6. `albedo *= 1.0 + nightVision`.
  7. `albedo = sqrt(max(albedo, vec3(0.0))) + dither / vec3(128.0)`.
  8. Write `vec4(albedo, alpha)` to `colortex0`.
* **Decode in `deferred1` (`deferred1.glsl:320-328` & `469-515`):**
  * `if (z == 1.0) color.rgb = max(color.rgb - Bayer8(gl_FragCoord.xy) / vec3(128.0), vec3(0.0));`
  * `color.rgb *= color.rgb;`
  * On `z == 1.0`: if `isEyeInWater > 1`, `color.rgb = denseFogColor[isEyeInWater - 2]`; if `blindFactor > 0.0 || darknessFactor > 0.0`, `color.rgb *= 1.0 - max(blindFactor, darknessFactor)`.

### 3.3 Sun & Moon (`gbuffers_skytextured.glsl` — Default Active Path)

Because `SHADER_SUN_MOON` is **undefined** by default, BSL renders Minecraft's **vanilla textured sun and moon quads** via `gbuffers_skytextured` (TAA-jittered in VSH: `gl_Position.xy = TAAJitter(gl_Position.xy, gl_Position.w)`):

```glsl
vec4 albedo = texture2D(texture, texCoord) * color;
albedo.rgb = pow(albedo.rgb, vec3(2.2)) * albedo.a;

float VoU = dot(normalize(viewPos.xyz), upVec);
// SUN_MOON_GROUND defined:
float sunFade = smoothstep(0.0, 1.0, 1.0 - pow(1.0 - max(VoU * 0.975 + 0.025, 0.0), 8.0));
sunFade *= sunFade;

if (renderStage == MC_RENDER_STAGE_CUSTOM_SKY) {
    albedo.rgb *= 1.0;  // SKYBOX_INTENSITY^2
    albedo.a   *= 0.50; // SKYBOX_OPACITY
}
if (renderStage == MC_RENDER_STAGE_SUN) {
    albedo.rgb *= 2.25 * sunFade; // SUN_INTENSITY^2 = 1.5^2
}
if (renderStage == MC_RENDER_STAGE_MOON) {
    albedo.rgb *= 2.25 * sunFade; // MOON_INTENSITY^2 = 1.5^2
}
// SKY_DESATURATION defined:
if (renderStage != MC_RENDER_STAGE_SUN) {
    vec3 desat = GetLuminance(albedo.rgb) * pow(lightNight, vec3(1.6)) * 4.0;
    albedo.rgb = mix(desat, albedo.rgb, sunVisibility);
}
albedo.rgb = sqrt(max(albedo.rgb, vec3(0.0)));
gl_FragData[0] = albedo;
```
> Note: Minecraft blends `MC_RENDER_STAGE_SUN` and `MC_RENDER_STAGE_MOON` with additive blending (`SRC_ALPHA, ONE`) directly onto the `sqrt`-encoded `colortex0` sky buffer! (And note `gbuffers_skytextured` does **not** add the `dither / 128.0` term.)

#### Inactive Reference: `ShaderSunMoon` (`lib/atmospherics/sunmoon.glsl`, only if `SHADER_SUN_MOON` defined)

If enabled, `gbuffers_skytextured` zeros `SUN`/`MOON` (`albedo *= 0.0`) and `gbuffers_skybasic` invokes `ShaderSunMoon(albedo, viewPos.xyz, sunColor, moonColor)` with:
* `lightMA = mix(lightMorning, lightEvening, mefade)`
* `sunColor = mix(lightMA, sqrt(lightDay * lightMA * LIGHT_DI), timeBrightness)` (1500: `(1.255316, 0.896610, 0.561127)`; 4500: `(1.333546, 1.099788, 0.822270)`)
* `moonColor = lightNight * 1.25`
* Early return if `VoU < -0.1`; `isMoon = float(VoL < 0.0)`.
* Tangent frame from `ang = fract(timeAngle + 0.0001 - 0.25)` through same easing; `sunTangent = normalize(nextSunVec - sunVec)`, `sunBinormal = -cross(sunVec, sunTangent)`.
* Round shape (`0`): `sunMoonSize = (0.007 - 0.004 * isMoon) * SHADER_SUN_MOON_SIZE`; `sun = pow(smoothstep(1.0 - sunMoonSize, 1.0, abs(VoL)), 3.0)`.
* Square shape (`1`): `sunMoonSize = (0.08 - 0.03 * isMoon) * SHADER_SUN_MOON_SIZE`; `sdfCoord = abs(vec2(VoLt, VoLb) / sunMoonSize * 1.667) - 1.0`; `sun = pow(smoothstep(0.667, 0.0, length(max(sdfCoord, 0.0))), 3.0)`.
* `miniGlare = pow(abs(VoL), 192.0 + 64.0 * isMoon) * (0.05 - 0.04 * isMoon)`.
* Horizon fades: `sunFade = smoothstep(0, 1, 1 - (1 - max(VoU * 0.98 + 0.02, 0))^8)`, `glareFade = smoothstep(0, 1, 1 - (1 - max(VoU * 0.93 + 0.07, 0))^8)`, `rainVisibility = 1.0 - sqrt(rainStrength)`.
* Moon phases (`moonPhase > 0`): `rad = 0.08 * sqrt(SHADER_SUN_MOON_SIZE)`, `moonPhaseVecs[8]` & `moonDiffuse[8]` smoothstep.
* `sunColorPower = pow(1.0 - max(VoU, 0.0), 16.0) * 4.0 * sunVisibility + 1.0`.
* `color += (sun + miniGlare) * mix(pow(sunColor, vec3(sunColorPower)) * sunVisibility * 2.25, moonColor * moonVisibility * 2.25, isMoon) * 4.0`.

### 3.4 `DrawStars` (`lib/atmospherics/clouds.glsl:476-515`)

```glsl
float GetNoise(vec2 pos) {
    return fract(sin(dot(pos, vec2(12.9898, 4.1414))) * 43758.5453);
}
void DrawStars(inout vec3 color, vec3 viewPos) {
    vec3 wpos = vec3(gbufferModelViewInverse * vec4(viewPos * 100.0, 1.0));
    vec3 planeCoord = wpos / (wpos.y + length(wpos.xz));
    vec2 coord = planeCoord.xz * 0.4 + cameraPosition.xz * 0.0001 + vec2(time, 0.0) * 0.00125;
    coord = floor(coord * 1024.0) / 1024.0;

    float VoU = clamp(dot(normalize(viewPos), upVec), 0.0, 1.0);
    float VoL = dot(normalize(viewPos), sunVec);
    float multiplier = sqrt(sqrt(VoU)) * 5.0 * (1.0 - rainStrength) * moonVisibility;

    float star = 1.0;
    if (VoU > 0.0) {
        star *= GetNoise(coord.xy) * GetNoise(coord.xy + 0.10) * GetNoise(coord.xy + 0.23);
    }
    star = clamp(star - 0.8125, 0.0, 1.0) * multiplier;
    star *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
    star *= smoothstep(-0.997, -0.992, VoL); // moon occlusion mask
    color += star * pow(lightNight, vec3(0.8));
}
```

### 3.5 `SunGlare` (`lib/atmospherics/sunmoon.glsl:97-129`)

Uses the identical phase-function math as `GetLightShaftsFalloff` (§5.5):
```glsl
float visfactor = mix(0.50, mix(0.25, 0.10, timeBrightness), sunVisibility);
visfactor = min(visfactor * mix(1.0, 8.0, rainStrength) * 0.1, 0.999);
float invvisfactor = 1.0 - visfactor;
float visibility = clamp(dot(normalize(viewPos), lightVec) * 0.5 + 0.5, 0.0, 1.0);
visibility = visfactor / (1.0 - invvisfactor * visibility) - visfactor;
visibility = clamp(visibility * 1.015 / invvisfactor - 0.015, 0.0, 1.0);
visibility = mix(1.0, visibility, 0.03125 * eBS + 0.96875) * (1.0 - rainStrength * eBS * 0.875);
visibility *= shadowFade * 1.00;
visibility *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
// With LIGHT_SHAFT defined (default):
if (isEyeInWater == 1) color += 0.25 * lightCol * visibility;
```

---

## 4. Clouds & `noisetex` Specification

### 4.1 `shaders/tex/noise.png` (`noisetex`) Layout

* **Dimensions & encoding:** `512 × 512`, 8-bit **RGBA** (`color_type = 6`, PNG with Adobe XMP `iTXt` and `iCCP`).
* **Sampler state (`noise.png.mcmeta`):** `blur: true` (`GL_LINEAR`), `clamp: false` (`GL_REPEAT`).
* **Measured channel statistics:**

| Channel | Min | Max | Mean | Std Dev | Lag-1 Autocorr | Usage in BSL v10.1.1 |
| --- | --- | --- | --- | --- | --- | --- |
| **R** | `19` (`0.0745`) | `181` (`0.7098`) | `122.55` (`0.4806`) | `25.05` (`0.0982`) | `+0.7504` | Tileable smooth Perlin-like noise — **cloud base (`CLOUD_BASE == 0`)**, Perlin water (`WATER_NORMALS == 2`), rain puddles |
| **G** | `2` (`0.0078`) | `183` (`0.7176`) | `71.39` (`0.2800`) | `28.96` (`0.1136`) | `+0.9600` | Low-frequency smooth Worley/cellular noise — **water normals (`WATER_NORMALS == 1`)**, Worley clouds (`CLOUD_BASE == 1`) |
| **B** | `0` (`0.0000`) | `255` (`1.0000`) | `127.50` (`0.5000`) | `73.90` (`0.2898`) | `-0.2157` | Uniform **blue noise** — cloud detail (`.b`), AO dither, VL dither, `composite5` film grain |
| **A** | `191` (`0.7490`) | `255` (`1.0000`) | `237.69` (`0.9321`) | `28.43` (`0.1115`) | `+0.6188` | Binary blocky pattern (only `191` [70,888 px] and `255` [191,256 px]) — blocky clouds (`CLOUD_BASE == 2`, unused) |

### 4.2 Default Cloud Mode & Noise Sampling (`lib/atmospherics/clouds.glsl`)

* **`CLOUDS = 2` (Volumetric)** — `gbuffers_clouds` immediately `discard`s all fragments when `CLOUDS != 3`. `DrawCloudSkybox` (`CLOUDS == 1`) is **not** called.
* **`CLOUD_BASE = 0` (Perlin)**, **`CLOUD_HEIGHT = -1`** (uses `cloudHeight = 192.0`), **`CLOUD_THICKNESS = 5`**, **`CLOUD_SCALE = 12.0`**, **`CLOUD_STRETCH = 1.0`**, **`CLOUD_AMOUNT = 10.0`**, **`CLOUD_DENSITY = 4`**, **`CLOUD_DETAIL = 1.0`**, **`CLOUD_SPEED = 1.00`**, **`CLOUD_OPACITY = 1.0`**, **`CLOUD_BRIGHTNESS = 1.0`**, **`CLOUD_REVEAL` ON**.
* **Vertical slab:** `lowerY = cloudHeight = 192.0`, `upperY = 192.0 + 5.0 * 12.0 = 252.0` (thickness `60.0` blocks).
* **Animation wind:** `wind = vec2(time * 0.0005, sin(time * 0.001) * 0.005) * 0.667` where `time = frameTimeCounter`.

```glsl
// Resolved CloudSample for CLOUD_BASE == 0 and default constants:
float CloudSample(vec2 coord, vec2 wind, float cloudGradient, float sunCoverage) {
    coord *= 0.004; // 0.004 * CLOUD_STRETCH
    vec2 baseCoord   = coord * 0.25 + wind;        // = worldXZ / 12000.0 + wind (with 512px tex, 1 texel ≈ 23.4375 blocks)
    vec2 detailCoord = coord * 0.50 - wind * 2.0;  // = worldXZ / 6000.0 - 2*wind

    float noiseBase = texture2D(noisetex, baseCoord).r;

    float g = cloudGradient * 5.0; // * CLOUD_THICKNESS
    float detailZ    = floor(g) * 0.04;
    float detailFrac = fract(g);
    float noiseDetail = mix(
        texture2D(noisetex, detailCoord + detailZ).b,
        texture2D(noisetex, detailCoord + detailZ + 0.04).b,
        detailFrac
    );

    // CloudCoverageDefault: 2.14 - CLOUD_AMOUNT * 0.1 = 2.14 - 1.0 = 1.14
    float c = abs(cloudGradient - 0.125);
    c *= (cloudGradient > 0.125) ? 1.14 : 8.0;
    float noiseCoverage = c * c * 4.0;

    // CloudCombineDefault:
    float noise = mix(noiseBase, noiseDetail, 0.0476) * 21.0; // 0.0476 * CLOUD_DETAIL
    noise = mix(noise - noiseCoverage, 21.0 - noiseCoverage * 2.5, 0.33 * rainStrength);
    noise = max(noise - (sunCoverage * 3.0 + 10.0), 0.0);

    // CloudApplyDensity: CLOUD_DENSITY * 0.125 = 4 * 0.125 = 0.5
    noise *= 0.5 * (1.0 - 0.75 * rainStrength);
    noise = noise / sqrt(noise * noise + 0.5);
    return noise;
}
```

### 4.3 `DrawCloudVolumetric` Raymarch & Lighting (`clouds.glsl:301-474`)

Called in `deferred1` with `(viewPos.xyz, cameraPosition, z, BayerCloud8(gl_FragCoord.xy), lightCol, ambientCol, cloudViewLength, false)` where initial `cloudViewLength = cloudMaxDistance = 2.0 * far`. Also called in `gbuffers_water` reflections with `(skyRefPos * 8192.0, cameraPosition + worldPos, 1.0, Bayer8(gl_FragCoord.xy), lightCol, ambientCol, dummy, true)` (`fadeFaster = true`).

1. **Cloud mask & dither:**
   * With `FAR_VANILLA_FOG_OVERWORLD` undefined: `cloudMask = (z == 1.0) ? 1.0 : 0.0`.
   * `dither = fract(dither + frameCounter * 0.618)` (`TAA` ON, `TAA_MODE == 0`).
2. **Ray/slab setup:**
   * `nViewPos = normalize(viewPos)`, `worldPos = (gbufferModelViewInverse * vec4(viewPos, 1.0)).xyz`, `nWorldPos = normalize(worldPos)`, `viewLength = length(viewPos)`.
   * `lowerY = cloudHeight` (`192.0`), `upperY = lowerY + 60.0` (`252.0`).
   * `lowerPlane = (lowerY - cameraPos.y) / nWorldPos.y`, `upperPlane = (upperY - cameraPos.y) / nWorldPos.y`.
   * `nearestPlane = max(min(lowerPlane, upperPlane), 0.0)`, `furthestPlane = max(lowerPlane, upperPlane)`.
   * If `furthestPlane < 0.0`, return `vec4(0.0)`.
   * `planeDifference = furthestPlane - nearestPlane`, `startPos = cameraPos + nearestPlane * nWorldPos`.
   * **Adaptive step length** (note: uses `cameraPosition.y`, not `cameraPos.y`!):
     ```glsl
     float midY = (upperY + lowerY) * 0.5;
     float halfH = (upperY - lowerY) * 0.5; // 30.0
     float lengthScaling = clamp((abs(cameraPosition.y - midY) / halfH - 1.0) * 0.625, 0.0, 1.0); // 5 * 0.125 = 0.625
     float sampleLength = 30.0 / ((4.0 * nWorldPos.y * nWorldPos.y) * lengthScaling + 1.0);
     vec3  sampleStep = nWorldPos * sampleLength;
     int   samples = int(min(planeDifference / sampleLength, 32.0) + 1.0);
     vec3  samplePos = startPos + sampleStep * dither;
     float sampleTotalLength = nearestPlane + sampleLength * dither;
     ```
     *(Examples at `cameraPos.y = 70`: `dirY = 1.0` -> `sampleLength = 6.0`, `samples = 11`; `dirY = 0.5` -> `15.0`, `9`; `dirY = 0.1` -> `28.8462`, `21`; inside slab `y = 222, dirY = 0.05` -> `lengthScaling = 0`, `30.0`, `21`.)*
3. **Angular & fade terms:**
   * `VoL = dot(nViewPos, lightVec)`, `VoS = dot(nViewPos, sunVec)`.
   * `sunCoverage = mix(abs(VoL), max(VoL, 0.0), shadowFade);`
   * `sunCoverage = pow(clamp(sunCoverage * 2.0 - 1.0, 0.0, 1.0), 12.0) * (1.0 - rainStrength);`
   * `halfVoL = mix(abs(VoL) * 0.8, VoL, shadowFade) * 0.5 + 0.5`, `halfVoLSqr = halfVoL * halfVoL`.
   * `halfVoS = VoS * 0.5 + 0.5`, `halfVoSSqr = halfVoS * halfVoS`.
   * `scattering = pow(halfVoL, 6.0)`.
   * `noiseLightFactor = (2.0 - 1.5 * VoL * shadowFade) * 2.0` (`CLOUD_DENSITY * 0.5 = 2.0`).
   * `viewLengthSoftMin = viewLength - sampleLength * 0.5`, `viewLengthSoftMax = viewLength + sampleLength * 0.5`.
   * `fadeStart = 32.0 / max(fogDensity, 0.5)` (= `32.0` default).
   * `fadeEnd = (fadeFaster ? 80.0 : 240.0) / max(fogDensity, 0.5)` (= `240.0` primary, `80.0` reflected).
   * **Quirk:** `xzNormalizeFactor = 10.0 / max(abs(float(CLOUD_HEIGHT) - 72.0), 56.0)` uses the macro `-1`, **not** `lowerY` (`192.0`)! Thus `xzNormalizeFactor = 10.0 / 73.0 ≈ 0.13698630` (so horizontal fade starts at `32 * 7.3 = 233.6` blocks and ends at `240 * 7.3 = 1752.0` blocks primary / `584.0` blocks reflected!).
4. **Loop (`i = 0 .. samples - 1`):**
   ```glsl
   float InvLerp(float v, float l, float h) { return clamp((v - l) / (h - l), 0.0, 1.0); }

   if (cloud > 0.99) break;
   if (sampleTotalLength > viewLengthSoftMax && cloudMask == 0.0) break;

   float cloudGradient = InvLerp(samplePos.y, lowerY, upperY);
   float xzNormalizedDistance = length(samplePos.xz - cameraPos.xz) * xzNormalizeFactor;
   float noise = CloudSample(samplePos.xz / 12.0, wind, cloudGradient, sunCoverage);
   noise *= step(lowerY, samplePos.y) * step(samplePos.y, upperY);

   float sampleLighting = pow(cloudGradient, 1.125 * halfVoLSqr + 0.875) * 0.8 + 0.2;
   sampleLighting *= 1.0 - pow(noise, noiseLightFactor);

   float sampleFade = InvLerp(xzNormalizedDistance, fadeEnd, fadeStart);
   distanceFade *= mix(1.0, sampleFade, noise * (1.0 - cloud));
   noise *= step(xzNormalizedDistance, fadeEnd);

   cloudLighting = mix(cloudLighting, sampleLighting, noise * (1.0 - cloud * cloud));
   cloud = mix(cloud, 1.0, noise);

   if (z < 1.0) {
       float softFade = InvLerp(sampleTotalLength, viewLengthSoftMax, viewLengthSoftMin);
       noise *= mix(softFade, 1.0, cloudMask * cloudMask);
   }
   cloudFaded = mix(cloudFaded, 1.0, noise);

   if (cloudViewLength == maxcloudViewLength && cloud > 0.5) {
       cloudViewLength = sampleTotalLength;
   }
   samplePos += sampleStep;
   sampleTotalLength += sampleLength;
   ```
5. **Final shading & composite (`clouds.glsl:438-473`, `deferred1.glsl:560-570`):**
   ```glsl
   cloudFaded *= distanceFade;
   cloudLighting = mix(cloudLighting, 1.0, (1.0 - cloud * cloud) * scattering * 0.5);
   cloudLighting *= (1.0 - 0.9 * rainStrength);

   float horizonSunFactor = sunSkyVisibility * (1.0 - sunVisibility) * halfVoSSqr * 0.5;
   vec3  horizonSunCol    = pow(lightSun, vec3(4.0 - 3.0 * sunSkyVisibility));
   vec3  cloudAmbientCol  = ambientCol * (0.3 * sunSkyVisibility + 0.5);
   vec3  cloudLightCol    = mix(lightCol, horizonSunCol, horizonSunFactor) * (0.85 + 1.15 * scattering);

   vec3 cloudColor = mix(cloudAmbientCol, cloudLightCol, cloudLighting);
   cloudColor *= 1.0 - 0.4 * rainStrength;
   cloudColor *= 1.0 * (0.5 - 0.25 * (1.0 - sunSkyVisibility) * (1.0 - rainStrength));
   cloudFaded *= cloudFaded * 1.0; // squared alpha * CLOUD_OPACITY

   if (cloudFaded < dither) cloudViewLength = maxcloudViewLength;
   cloudColor *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
   ```
   In `deferred1`: if `isEyeInWater > 1`, `cloud.a = 0.0`; `cloud.rgb *= 1.0 - max(blindFactor, darknessFactor)`; `color.rgb = mix(color.rgb, cloud.rgb, cloud.a)`; write `vec4(cloudViewLength / (2.0 * far), 0.0, 0.0, 1.0)` to `colortex4` (`gaux1`).

---

## 5. Fog & Volumetric Light Shafts

### 5.1 `fogDensity` (`lib/atmospherics/weatherDensity.glsl`)

With `FOG_DENSITY = FOG_DENSITY_COLD = FOG_DENSITY_DRY = FOG_DENSITY_DAMP = 1.00`, `fogDensity` evaluates identically to **`1.0`** in every biome.

### 5.2 `GetFogColor` (`lib/atmospherics/fog.glsl:2-78`)

```glsl
vec3 GetFogColor(vec3 viewPos) {
    vec3 nViewPos = normalize(viewPos);
    float lViewPos = length(viewPos) / 64.0;
    lViewPos = 1.0 - exp(-lViewPos * lViewPos);

    float VoU = clamp(dot(nViewPos,  upVec), -1.0, 1.0);
    float VoL = clamp(dot(nViewPos, sunVec), -1.0, 1.0);

    float exposure      = exp2(timeBrightness * 0.75 - 0.75);
    float nightExposure = exp2(-3.5);
    float baseGradient  = exp(-(VoU * 0.5 + 0.5) * 1.25); // 0.5 / 0.4 = 1.25

    // Note: groundDensity and ground are computed in source but NEVER used in GetFogColor!
    vec3 fog = skyCol * baseGradient;
    fog = fog / sqrt(fog * fog + 1.0) * exposure * sunSkyVisibility;

    float sunMix     = pow((VoL * 0.5 + 0.5) * clamp(1.0 - VoU, 0.0, 1.0), 2.0 - sunSkyVisibility) *
                       pow(1.0 - timeBrightness * 0.6, 3.0);
    float horizonMix = pow(1.0 - abs(VoU), 2.5) * 0.125;
    float lightMix   = (1.0 - (1.0 - sunMix) * (1.0 - horizonMix)) * lViewPos;

    vec3 lightFog = pow(lightSun, vec3(4.0 - sunSkyVisibility)) * baseGradient;
    lightFog = lightFog / (1.0 + lightFog * rainStrength);

    fog = mix(sqrt(fog * (1.0 - lightMix)), sqrt(lightFog), lightMix);
    fog *= fog;

    float nightGradient = exp(-(VoU * 0.5 + 0.5) * 0.35); // 0.35 / 1.0
    vec3 nightFog = lightNight * lightNight * nightGradient * nightExposure;
    fog = mix(nightFog, fog, sunSkyVisibility * sunSkyVisibility);

    float rainGradient = exp(-(VoU * 0.5 + 0.5) * (0.125 / 1.5)); // 0.08333333
    vec3 weatherFog = weatherCol.rgb * weatherCol.rgb;
    weatherFog *= GetLuminance(ambientCol / weatherFog) * (0.2 * sunSkyVisibility + 0.2);
    fog = mix(fog, weatherFog * rainGradient, rainStrength);

    // FOG_INTERIOR undefined -> exteriorFactor = eBS:
    fog = mix(minLightCol * 0.5, fog * eBS, eBS);
    fog *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
    return fog;
}
```

### 5.3 `NormalFog`, `DenseFog`, `BlindFog` (`lib/atmospherics/fog.glsl:81-225`)

Called as `Fog(color, viewPos)` in `deferred1` (opaque pixels `z < 1.0`, after AO) and `gbuffers_water` (all translucent pixels, before `sqrt` encode). **Not** called in `gbuffers_textured` (dead `#ifdef FOG`).

```glsl
void NormalFog(inout vec3 color, vec3 viewPos) {
    float viewLength = length(viewPos);
    vec4 worldPos = gbufferModelViewInverse * vec4(viewPos, 1.0);
    worldPos.xyz /= worldPos.w;

    float fog = viewLength * fogDensity / 1024.0;
    float clearDay = sunSkyVisibility * (1.0 - rainStrength);
    float exteriorFactor = eBS;

    float fogDensityMult = mix(1.0, 1.50, rainStrength) / mix(0.25, 1.0, clearDay); // 1/4.0 = 0.25
    fogDensityMult = mix(1.00, fogDensityMult * exteriorFactor, exteriorFactor);
    fog *= fogDensityMult;

    float fogDampen = 0.3 * rainStrength + 0.5;
    fog = min(fog, (fog - fogDampen) * 0.25 + fogDampen);

    // FOG_HEIGHT defined (FOG_HEIGHT_Y = 62, exp2(7.0) = 128.0):
    fog *= exp2(-max(worldPos.y + cameraPosition.y - 62.0, 0.0) / 128.0);
    fog = 1.0 - exp(-2.0 * pow(fog, 0.35 * clearDay * exteriorFactor + 1.25));
    // Clear day exterior exponent = 1.60; night/rain/indoor = 1.25.
    // FAR_VANILLA_FOG_OVERWORLD is UNDEFINED -> no border/vanilla fog in Overworld!

    color = mix(color, GetFogColor(viewPos), fog);
}

const vec3 denseFogColor[2] = vec3[2](
    vec3(1.0, 0.3, 0.01), // isEyeInWater == 2 (lava)
    vec3(0.1, 0.16, 0.2)  // isEyeInWater == 3 (powder snow)
);
void DenseFog(inout vec3 color, vec3 viewPos) {
    float fog = length(viewPos) * 0.5;
    fog = 1.0 - exp(-4.0 * fog * fog * fog);
    color = mix(color, denseFogColor[isEyeInWater - 2], fog);
}

void BlindFog(inout vec3 color, vec3 viewPos) {
    float fog = length(viewPos) * max(blindFactor * 0.2, darknessFactor * 0.075);
    fog = (1.0 - exp(-6.0 * fog * fog * fog)) * max(blindFactor, darknessFactor);
    color = mix(color, vec3(0.0), fog);
}

void Fog(inout vec3 color, vec3 viewPos) {
    NormalFog(color, viewPos);
    if (isEyeInWater > 1) DenseFog(color, viewPos);
    if (blindFactor > 0.0 || darknessFactor > 0.0) BlindFog(color, viewPos);
}
```

#### Reference `NormalFog` values (`VoU = 0`, `worldY = 64`, `eBS = 1`, `rain = 0`)

| Distance | Direction | `fog` (alpha) | `GetFogColor` at `wt = 1500` | `GetFogColor` at `wt = 4500` |
| --- | --- | --- | --- | --- |
| `100` | toward sun | `0.04642403` | `(0.25111164, 0.23410970, 0.27167542)` | `(0.11887485, 0.25099314, 0.50620797)` |
| `100` | perpendicular | `0.04642403` | `(0.16087091, 0.19452662, 0.28253785)` | `(0.11157301, 0.24270969, 0.49742144)` |
| `100` | opposite sun | `0.04642403` | `(0.09408307, 0.16614499, 0.30914946)` | `(0.10458388, 0.23476634, 0.48915100)` |
| `256` | toward sun | `0.19256987` | `(0.27977911, 0.24705963, 0.27155082)` | `(0.12410426, 0.25691842, 0.51258580)` |

### 5.4 `GetWaterFog` (`lib/atmospherics/waterFog.glsl`)

See §8.7 for exact formulas and `composite.glsl` underwater compositing (with `WATER_FOG == 0`, water fog applies **only** when `isEyeInWater == 1`).

### 5.5 Volumetric Light Shafts (`lib/atmospherics/lightShafts.glsl`, `composite`, `composite1`)

`LIGHT_SHAFT` is **enabled** by default. Computed in **`composite.glsl`** and blurred/added in **`composite1.glsl`**.

1. **Inputs (`composite.glsl:360-385`):**
   * `translucent = texture2D(colortex1, texCoord).rgb` (written by `gbuffers_water`, `(0,0,0)` where no translucent pixel was drawn).
   * `dither = fract(texture2D(noisetex, gl_FragCoord.xy / 512.0).b + frameCounter * 0.618)`.
   * `hand = float(z0 < 0.56)`, `linZ0 = -viewPos.z`, `linZ1 = GetLinearDepth(z1, gbufferProjectionInverse)`, `maxDist = 128.0`.
   * `waterTint = mix(vec3(1.0), waterColor.rgb / (waterColor.a * waterColor.a), pow(0.70, 0.25))` = `(0.55565538, 3.02497503, 7.55217588)`.
2. **Angular falloff (`GetLightShaftsFalloff`):**
   ```glsl
   float VoL = dot(normalize(viewPos), lightVec);
   float factor = mix(0.50, mix(0.25, 0.10, timeBrightness), sunVisibility);
   factor = min(factor * mix(1.0, 8.0, rainStrength) * 0.1, 0.999);
   float rf = 1.0 - factor;
   float falloff = clamp(VoL * 0.5 + 0.5, 0.0, 1.0);
   falloff = factor / (1.0 - rf * falloff) - factor;
   falloff = clamp(falloff * 1.015 / rf - 0.015, 0.0, 1.0);
   falloff = mix(1.0, falloff, 0.03125 * eBS + 0.96875) * (1.0 - hand);
   ```
   *(At `VoL = [1.0, 0.95, 0.9, 0.5, 0.0, -1.0]`, `eBS = 1`: `wt=1500` -> `[1.000000, 0.420374, 0.256919, 0.040443, 0.004179, 0.0]`; `wt=4500` -> `[1.000000, 0.292451, 0.162330, 0.017829, 0.0, 0.0]`.)*
   *(Quirk: because `MCBL_FOG` is defined, `if (falloff < 0.0) return vec3(0.0);` is skipped and instead `isShadowSampleValid` checks `&& falloff > 0.0`; since `falloff >= 0` and multiplies the sum later, `falloff == 0` yields `0`.)*
3. **7-step exponential raymarch (`i = 0..6`):**
   ```glsl
   float currentDist = exp2(float(i) + dither) - 0.95;
   if (currentDist >= 128.0 || currentDist > linZ1 ||
       (currentDist > linZ0 && translucent == vec3(0.0))) break;

   vec3 shadowTint = vec3(1.0);
   if (currentDist > linZ0) {
       shadowTint = translucent;
   } else if (isEyeInWater == 1) {
       shadowTint = waterTint * currentDist / 512.0 * (1.0 + eBS);
   }

   float depth = (far * (currentDist - near)) / (currentDist * (far - near));
   vec3 sampleWorldPos = ToWorld(ToNDC(vec3(texCoord, depth)));
   vec3 sp = ToShadow(sampleWorldPos);
   float distb = sqrt(dot(sp.xy, sp.xy));
   sp.xy /= (0.1 + distb * 0.9);
   sp.z  *= 0.2;
   sp     = sp * 0.5 + 0.5;
   sp.z  += 0.0512 / 2048.0; // +0.000025

   vec3 shadow = vec3(1.0);
   if (length(sp.xy * 2.0 - 1.0) < 1.0 && sp.z < 0.5 && falloff > 0.0) {
       float s0 = shadow2D(shadowtex0, sp).z;
       vec3 sc = vec3(0.0);
       if (s0 < 1.0) {
           float s1 = shadow2D(shadowtex1, sp).z;
           if (s1 > 0.0) {
               sc = texture2D(shadowcolor0, sp.xy).rgb;
               sc *= sc * s1;
           }
       }
       s0 *= s0;
       sc *= sc; // NOTE: squared a SECOND time -> sc_tex^4 * s1^2!
       shadow = clamp(sc * (1.0 - s0) + s0, vec3(0.0), vec3(16.0));
   }
   totalShadow += shadow * shadowTint;
   ```
   > **Note:** `sp.z < 0.5` treats the far half of the shadow map (`rawShadowZ >= 0`) as unshadowed (`vec3(1.0)`).
4. **Scale & encode (`composite.glsl` -> `colortex1`):**
   ```glsl
   totalShadow *= falloff * lightCol * 0.25 * (1.0 - rainStrength * eBS * 0.875) * shadowFade;
   totalShadow *= clamp((cameraPosition.y - float(bedrockLevel) + 6.0) / 8.0, 0.0, 1.0);
   vec3 vl = totalShadow / 7.0 * (1.0 - max(blindFactor, darknessFactor));
   vl = pow(vl / 32.0, vec3(0.25));
   if (dot(vl, vl) > 0.0) vl += (dither - 0.25) / 128.0; // NOTE: offset -0.25, NOT -0.5!
   ```
5. **4-tap rotated-grid blur & decode (`composite1.glsl:36-53`):**
   ```glsl
   const vec2 vlOffsets[4] = vec2[4](vec2(1.5, 0.5), vec2(-0.5, 1.5), vec2(-1.5, -0.5), vec2(0.5, -1.5));
   vec3 vl = vec3(0.0);
   for (int i = 0; i < 4; i++)
       vl += texture2D(colortex1, texCoord + vlOffsets[i] / vec2(viewWidth, viewHeight)).rgb;
   vl *= vl; vl *= vl; vl *= 0.125; // (4 * (L/32)^0.25)^4 * 0.125 = L
   color.rgb += vl;
   ```

---

## 6. Shadows & Ambient Occlusion

### 6.1 Shadow Map Pass (`program/shadow.glsl`)

* **Resolution:** `2048 × 2048`, `shadowDistance = 256.0`, `shadowDistanceRenderMul = 1.0`, `shadowIntervalSize = 2.0`, `shadowHardwareFiltering = true`.
* **VSH:**
  * `blockID = int(mc_Entity.x / 100)`.
  * `mat = 1` if `blockID == 201 || 202` (glass/translucent); `mat = 2` if `blockID == 200 || 204` (water); `SHADOW_VEGETATION` is ON so `mat = 3` is never set.
  * `position = shadowModelViewInverse * shadowProjectionInverse * ftransform()`, then `position.xyz = WavingBlocks(position.xyz, blockID, istopv)` (§7.5).
  * `gl_Position = shadowProjection * shadowModelView * position`.
  * **Distortion:**
    ```glsl
    float dist = sqrt(gl_Position.x * gl_Position.x + gl_Position.y * gl_Position.y);
    float distortFactor = dist * 0.9 + 0.1; // dist * shadowMapBias + (1 - shadowMapBias)
    gl_Position.xy /= distortFactor;
    gl_Position.z  *= 0.2;
    ```
* **FSH (`SHADOW_COLOR` ON, `WATER_SHADOW_COLOR` & `WATER_CAUSTICS` OFF):**
  * `if (blockEntityId / 100 == 155) discard;` (beacon).
  * `if (mat == 2) discard;` (water is **completely discarded** from the shadow map by default!).
  * `albedo = texture2D(tex, texCoord) * vec4(color.rgb, 1.0)`.
  * `albedo.rgb = mix(vec3(1.0), albedo.rgb, 1.0 - pow(1.0 - albedo.a, 1.5));`
  * `albedo.rgb *= 1.0 - pow(albedo.a, 96.0);` (opaque `a = 1` writes black to `shadowcolor0`).

### 6.2 `DistortShadow` & Distortion Table

With `shadowMapBias = 0.9`: `distb = length(rawShadowPos.xy)`, `distortFactor = 0.9 * distb + 0.1`, `shadowPos = vec3(rawShadowPos.xy / distortFactor, rawShadowPos.z * 0.2) * 0.5 + 0.5`.

| `distb` (NDC) | World radius (blocks) | `distortFactor` | Distorted `xy` (NDC) | Approx. texel size (blocks) |
| --- | --- | --- | --- | --- |
| `0.00` | `0.0` | `0.100` | `0.0000` | `0.0250` |
| `0.10` | `25.6` | `0.190` | `0.5263` | `0.0902` |
| `0.25` | `64.0` | `0.325` | `0.7692` | `0.2641` |
| `0.50` | `128.0` | `0.550` | `0.9091` | `0.7563` |
| `1.00` | `256.0` | `1.000` | `1.0000` | `2.5000` |

### 6.3 `GetShadow` & 9-Tap PCF (`lib/lighting/shadows.glsl`)

Called only when `NoL > 0.0 || basicSubsurface > 0.0` (`forwardLighting.glsl:23`).

```glsl
vec3 rawShadowPos = ToShadow(worldPos);
float distb = sqrt(dot(rawShadowPos.xy, rawShadowPos.xy));
float distortFactor = distb * 0.9 + 0.1;
vec3 shadowPos = vec3(rawShadowPos.xy / distortFactor, rawShadowPos.z * 0.2) * 0.5 + 0.5;

// Local shadowFade (shadows the global uniform inside GetShadow!)
float localFade = clamp(100.0 - 100.0 * max(abs(rawShadowPos.x), abs(rawShadowPos.y)), 0.0, 1.0);
localFade *= clamp(skylight * 1000.0 - 1.0, 0.0, 1.0);
if (localFade < 0.00001) return vec3(1.0);

float offset = 1.0 / 2048.0; // 0.00048828125
float bias;
if (subsurface > 0.0) {
    float blurFadeIn  = clamp(distb * 20.0, 0.0, 1.0);
    float blurFadeOut = 1.0 - clamp(distb * 10.0 - 2.0, 0.0, 1.0);
    float blurMult    = blurFadeIn * blurFadeOut * (1.0 - NoL) * 1.5 + 1.0;
    offset = 0.0007 * blurMult;
    bias   = 0.0002;
} else {
    // SHADOW_BIAS == 0 (light-direction bias), shadowDistance == 256.0 -> distortBias = 8 * distortFactor^2
    float biasFactor   = sqrt(1.0 - NoL * NoL) / NoL;
    float distortBias  = distortFactor * 1.0;
    distortBias       *= 8.0 * distortBias;
    float distanceBias = length(worldPos) * 0.005;
    bias = (distortBias * biasFactor + distanceBias + 0.05) / 2048.0;
}
shadowPos.z -= bias;
```
> *(Note: in raw BSL, `biasFactor` is computed unconditionally before the `if (subsurface > 0.0)` overwrite, which divides by zero when `NoL == 0 && subsurface > 0` before discarding the result; guard with `else` in clean-room code.)*

**9-tap `SampleFilteredShadow` (`SHADOW_FILTER` & `SHADOW_COLOR` ON):**
```glsl
const vec2 shadowOffsets[9] = vec2[9](
    vec2( 0.0,  0.0),
    vec2( 0.0,  1.0), vec2( 0.7,  0.7), vec2( 1.0,  0.0), vec2( 0.7, -0.7),
    vec2( 0.0, -1.0), vec2(-0.7, -0.7), vec2(-1.0,  0.0), vec2(-0.7,  0.7)
);
float s0 = 0.0;
for (int i = 0; i < 9; i++)
    s0 += shadow2D(shadowtex0, vec3(shadowPos.xy + shadowOffsets[i] * offset, shadowPos.z)).x;
s0 /= 9.0;

vec3 sc = vec3(0.0);
if (s0 < 0.999) {
    for (int i = 0; i < 9; i++) {
        vec2 uv = shadowPos.xy + shadowOffsets[i] * offset;
        sc += texture2D(shadowcolor0, uv).rgb * shadow2D(shadowtex1, vec3(uv, shadowPos.z)).x;
    }
    sc /= 9.0;
}
s0 *= mix(s0, 1.0, subsurface); // s0^2 for opaque; s0 for leaves/water (subsurface=1); s0*(0.5*s0+0.5) for foliage (0.5)
sc *= sc;
vec3 shadow = clamp(sc * (1.0 - s0) + s0, vec3(0.0), vec3(16.0));
return mix(vec3(1.0), shadow, localFade);
```

### 6.4 Ambient Occlusion (`lib/lighting/ambientOcclusion.glsl`, `deferred`, `deferred1`)

* **Enabled by default:** `AO` defined, `AO_METHOD = 0` (Modern), `AO_STRENGTH = 1.00`, `radius = 0.25`.
* **Compute pass (`deferred.glsl` -> `colortex4` `R8`):**
  * If `z >= 1.0`, return `1.0`.
  * `dither = fract(texture2D(noisetex, gl_FragCoord.xy / 512.0).b + frameCounter * 0.618)`.
  * `hand = float(z < 0.56)`, `linZ = GetLinearDepth(z, gbufferProjectionInverse)`.
  * `currentStep = 0.2475 * dither + 0.01`.
  * `distanceScale = max(linZ, 2.5)`, `fovScale = gbufferProjection[1][1] / 1.37`.
  * `scale = 0.25 * vec2(1.0 / aspectRatio, 1.0) * fovScale / distanceScale`.
  * `differenceScale = linZ / distanceScale`.
  * `baseOffset = vec2(cos(dither * 6.28), sin(dither * 6.28))` (exact literal `6.28`, not `2π`).
  * **Reconstructed normal:** picks closer of `±(pw, 0)` for `hDeriv` and `±(0, ph)` for `vDeriv` by `abs(neighborLinZ - linZ)`, then `normal = normalize(cross(hDeriv, vDeriv))`.
  * `angleThreshold = 0.15 + linZ * 0.01`.
  * **4 opposed pairs (8 depth taps):**
    ```glsl
    float ao = 0.0, pointiness = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 offset = baseOffset * currentStep * scale;
        float visibility = 0.0;
        for (int j = 0; j < 2; j++) {
            vec2 sc = texCoord + offset;
            vec3 svp = GetViewPos(vec3(sc, texture2D(depthtex0, sc).r), gbufferProjectionInverse);
            vec3 diff = (svp - viewPos) / (0.25 * currentStep * differenceScale);
            float atten = clamp(1.0 + 0.5 / currentStep - 0.25 * length(diff), 0.0, 1.0);
            if (hand > 0.5) {
                visibility += clamp(0.5 - diff.z * 4096.0, 0.0, 1.0);
            } else {
                float angle = dot(normal, normalize(diff)) * (1.0 + angleThreshold);
                visibility += 0.5 - max(angle - angleThreshold, 0.0) * atten;
                pointiness += max(-angle - angleThreshold, 0.0);
            }
            offset = -offset;
        }
        ao += clamp(visibility, 0.0, 1.0);
        currentStep += 0.2475;
        baseOffset = vec2(baseOffset.x - baseOffset.y, baseOffset.x + baseOffset.y) * 0.7071;
    }
    ao = mix(ao * 0.25, 1.0, pointiness * 0.25); // note: pointiness not clamped to [0,1]
    ```
* **Bilateral blur (`deferred1.glsl:154-174`, applied to `color.rgb` for `z < 1.0` before `Fog`):**
  ```glsl
  const vec2 aoSampleOffsets[4] = vec2[4](vec2(1.5, 0.5), vec2(-0.5, 1.5), vec2(-1.5, -0.5), vec2(0.5, -1.5));
  const vec2 aoDepthOffsets[4]  = vec2[4](vec2(2.0, 1.0), vec2(-1.0, 2.0), vec2(-2.0, -1.0), vec2(1.0, -2.0));
  float ao = 0.0, tw = 0.0, lz = GetLinearDepth(z, gbufferProjectionInverse);
  for (int i = 0; i < 4; i++) {
      vec2 so = aoSampleOffsets[i] / vec2(viewWidth, viewHeight);
      vec2 doff = aoDepthOffsets[i] / vec2(viewWidth, viewHeight);
      float sz = GetLinearDepth(texture2D(depthtex0, texCoord + doff).r, gbufferProjectionInverse);
      float wg = max(1.0 - 4.0 * abs(lz - sz), 0.00001);
      ao += texture2D(colortex4, texCoord + so).r * wg;
      tw += wg;
  }
  ao /= tw;
  if (tw < 0.0001) ao = texture2D(colortex4, texCoord).r;
  color.rgb *= pow(ao, 1.00); // AO_STRENGTH = 1.00
  ```
* **Vanilla AO (`separateAo = true`, `ambientOcclusionLevel = 1.00`):** arrives in `gl_Color.a`, clamped via `if (color.a < 0.1) color.a = 1.0;` in VSH, flattened on emissives, and multiplied as **`smoothLighting * smoothLighting`** in `GetLighting` (§7.3).

---

## 7. Terrain, Foliage & Forward Lighting

### 7.1 Block Categories (`block.properties`, `MC_VERSION >= 11300`)

`mc_Entity.x` encodes `AAABB`; `blockID = int(mc_Entity.x / 100)`. (`BB` is MCBL color data, unused when `MULTICOLORED_BLOCKLIGHT` is off.)

| `blockID` | Category | `gbuffers_terrain` `mat` | `gbuffers_water` `mat` | Special behavior |
| --- | --- | --- | --- | --- |
| `100` | Short grass, fern, seagrass, bush | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, waves + bends |
| `101` | Flowers / flat single plants | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, waves + bends |
| `102` / `103` | Tall plants (lower / upper) | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, waves |
| `104` | Crops (wheat, carrots, stems, …) | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, waves + bends |
| `105` | Leaves | `2.0` (`leaves`) | `0` | **`color.rgb *= 1.225` in VSH**, `basicSubsurface=1.0`, NO `NORMAL_PLANTS`, waves |
| `106` | Vines, hanging moss | `2.0` (`leaves`) | `0` | **`color.rgb *= 1.225` in VSH**, `basicSubsurface=1.0`, NO `NORMAL_PLANTS`, waves |
| `107` | Kelp, azalea, dripleaf, pink petals | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, waves |
| `108` | Lily pad | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, `CalcLilypadMove` |
| `109` | Saplings, sugar cane, cobweb, mushrooms | `1.0` (`foliage`) | `0` | `basicSubsurface=0.5`, `NORMAL_PLANTS`, static |
| `150–152, 154–157, 159–160` | Emissive blocks (torches, glowstone, furnaces, fire, lanterns, lit ores) | `3.0` (159→`6`, 160→`7`) | `0` | `emission` from `GetHardcodedEmission` (`159/160` non-emissive with `GLOWING_ORES` off); **`152` (furnace): `lmCoord.x -= 0.0667`** |
| `153` | Lava, flowing lava | `4.0` (`lava`) | `0` | `emission`, **`lmCoord.x += 0.0667`**, `CalcLavaMove` |
| `158` | Lit candles | `5.0` (`candle`) | `0` | `emission`, `basicSubsurface=0.5` |
| `200`, `204` | Water, flowing/modded water | `0` | `1.0` (`water`) | Water shader + `WavingWater` |
| `201` | Glass, stained glass & panes | `0` | `2.0` (`glass`) | Reflections/specular when `0.01 < a < 0.95` |
| `202` | Ice, slime block, honey block | `0` | `3.0` (`translucent`) | Reflections/specular when `0.01 < a < 0.95` + **`WavingWater`!** |
| `203` | Nether portal | `0` | `4.0` (`portal`) | `NetherPortalParallax` + `emission` |

### 7.2 `gbuffers_terrain` Setup (`program/gbuffers_terrain.glsl`)

* **VSH lightmap remap:**
  ```glsl
  lmCoord = (gl_TextureMatrix[1] * gl_MultiTexCoord1).xy;
  lmCoord = clamp((lmCoord - 0.03125) * 1.06667, vec2(0.0), vec2(0.9333, 1.0));
  ```
  *(Vanilla light levels `0..15` sit at `(lvl + 0.5) / 16.0` = `[0.03125, 0.96875]`; `(lvl/16) * 1.06667 ≈ lvl / 15.0`. Note `x` caps at `0.9333 ≈ 14/15`, except lava `+0.0667 -> 1.0` and furnace `-0.0667`!)*
* **VSH TAA jitter:** `gl_Position.xy = TAAJitter(gl_Position.xy, gl_Position.w)`.
* **FSH albedo & emission:**
  * `albedo = texture2D(texture, texCoord) * vec4(color.rgb, 1.0)` (for leaves/vines `color.rgb` was multiplied by `1.225` **in sRGB space** before `pow(2.2)` -> `1.225^2.2 ≈ 1.5625` linear!).
  * `hsv = RGB2HSV(albedo.rgb)` (in **sRGB** space, before `pow(2.2)`).
  * `emission = (emissive + candle + lava) * max(clamp(hsv.y * 3.125 - 0.125, 0.0, 1.0) * pow(hsv.z, 4.0), clamp(hsv.z * 7.0 - 6.0, 0.0, 1.0)) * 0.5`.
  * `basicSubsurface = (foliage + candle) * 0.5 + leaves`; `subsurface = 0.0`.
  * Un-jittered view/world pos: `viewPos = ToNDC(vec3(TAAJitter(gl_FragCoord.xy / vec2(viewWidth, viewHeight), -0.5), gl_FragCoord.z))`, `worldPos = ToWorld(viewPos)`.
  * Dynamic handlight (`DYNAMIC_HANDLIGHT == 2`):
    ```glsl
    float held = max(float(heldBlockLightValue), float(heldBlockLightValue2));
    if (held != 0.0) {
        float hl = min((held - 2.0 * length(worldPos + relativeEyePosition + vec3(0.0, 0.5, 0.0))) / 15.0, 0.9333);
        lightmap.x = log2(exp2(lightmap.x * 32.0) + exp2(hl * 32.0)) / 32.0; // smooth-max!
    }
    ```
  * Linearize albedo: `albedo.rgb = pow(albedo.rgb, vec3(2.2))`.
  * `NORMAL_PLANTS` ON: `newNormal = (foliage > 0.5) ? upVec : normal`. (Note: `GetLighting` still receives the original `normal` for `GetShadow`, though `SHADOW_BIAS == 0` doesn't use it.)
  * `NoL = clamp(dot(newNormal, lightVec), 0.0, 1.0)` (`HALF_LAMBERT` OFF).
  * **`vanillaDiffuse`:**
    ```glsl
    float NoU = clamp(dot(newNormal, upVec), -1.0, 1.0);
    float NoE = clamp(dot(newNormal, eastVec), -1.0, 1.0);
    float vanillaDiffuse = (0.25 * NoU + 0.75) + (0.667 - abs(NoE)) * (1.0 - abs(NoU)) * 0.15;
    vanillaDiffuse *= vanillaDiffuse;
    ```
    * `+Y` (up): `1.000000² = 1.000000`
    * `-Y` (down): `0.500000² = 0.250000`
    * `±X` (east/west): `0.700050² = 0.490070`
    * `±Z` (north/south): `0.850050² = 0.722585`
  * Output encode (`ALPHA_BLEND == 0`): `albedo.rgb = sqrt(max(albedo.rgb, vec3(0.0)))` -> `colortex0` (`/* DRAWBUFFERS:0 */`).

### 7.3 `GetLighting` (`lib/lighting/forwardLighting.glsl`, resolved defaults)

```glsl
void GetLighting(inout vec3 albedo, out vec3 shadow, vec3 viewPos, vec3 worldPos, vec3 normal,
                 vec2 lightmap, float smoothLighting, float NoL, float vanillaDiffuse,
                 float parallaxShadow /*=1*/, float emission, float subsurface /*=0*/, float basicSubsurface) {
    float skylightSqr = lightmap.y * lightmap.y;

    shadow = vec3(0.0); // initialized by caller
    if (NoL > 0.0 || basicSubsurface > 0.0) {
        shadow = GetShadow(worldPos, normal, NoL, basicSubsurface, lightmap.y);
    }
    shadow = max(shadow, vec3(0.0));
    NoL = clamp(NoL * 1.01 - 0.01, 0.0, 1.0);

    // BASIC_SSS (leaves/vines/water = 1.0, foliage/candle = 0.5):
    float scattering = 0.0;
    if (basicSubsurface > 0.0) {
        float VoL = clamp(dot(normalize(viewPos), lightVec) * 0.5 + 0.5, 0.0, 1.0);
        scattering = pow(VoL, 16.0) * (1.0 - rainStrength) * basicSubsurface * shadowFade;
        NoL = mix(NoL, 1.0, sqrt(basicSubsurface) * 0.7);
        NoL = mix(NoL, 1.0, scattering);
    }
    vec3 fullShadow = max(shadow * NoL, vec3(0.0));

    // Sun/moon + ambient sky lighting
    float shadowMult = (1.0 - 0.95 * rainStrength) * shadowFade;
    vec3 sceneLighting = mix(ambientCol * lightmap.y, lightCol, fullShadow * shadowMult);
    sceneLighting *= skylightSqr * (1.0 + scattering * shadow);

    // Blocklight
    float newLightmap = pow(lightmap.x, 10.0) * 1.6 + lightmap.x * 0.6;
    vec3 blockLighting = blocklightCol * newLightmap * newLightmap;

    // Minimum light & emissive
    vec3 minLighting = minLightCol * (1.0 - skylightSqr);
    vec3 albedoNormalized = normalize(albedo + 0.00001);
    vec3 emissiveLighting = mix(albedoNormalized, vec3(1.0), emission * 0.5) * (emission * 4.0);

    float lightFlatten = clamp(1.0 - pow(1.0 - emission, 128.0), 0.0, 1.0);
    vanillaDiffuse = mix(vanillaDiffuse, 1.0, lightFlatten);
    smoothLighting = mix(smoothLighting, 1.0, lightFlatten);

    float nightVisionLighting = nightVision * 0.25;

    // ALBEDO_BALANCING ON:
    float albedoBrightness = max(max(albedo.r, albedo.g), albedo.b);
    albedo /= 1.0 + albedoBrightness * 0.25 * (1.0 - lightFlatten);

    albedo *= max(sceneLighting + blockLighting + emissiveLighting + nightVisionLighting + minLighting, vec3(0.0));
    albedo *= vanillaDiffuse * smoothLighting * smoothLighting;

    // DESATURATION ON (DESATURATION_FACTOR = 1.5 -> mix weight 1.0 - 1.5 * 0.4 = 0.4):
    float desatAmount = 1.0 - sqrt(max(sqrt(length(fullShadow / 3.0)) * lightmap.y, lightmap.y)) *
                        sunVisibility * (1.0 - rainStrength * 0.7);
    desatAmount *= smoothstep(0.25, 1.0, (1.0 - lightmap.x) * (1.0 - lightmap.x)) * (1.0 - lightFlatten);
    desatAmount = 1.0 - desatAmount;

    vec3 desatNight   = normalize(lightNight * lightNight + 0.000001);
    vec3 desatWeather = normalize(weatherCol.rgb * weatherCol.rgb + 0.000001);
    vec3 desatColor   = mix(desatWeather, desatNight, (1.0 - sunVisibility) * (1.0 - rainStrength));
    desatColor        = mix(vec3(0.4), desatColor, sqrt(lightmap.y)) * 1.7;

    vec3 desatAlbedo  = mix(albedo, GetLuminance(albedo) * desatColor, 0.4);
    albedo = mix(desatAlbedo, albedo, desatAmount);
}
```
> **Constant vectors:** `desatNight (moonPhase=0) = (0.12237618, 0.48947595, 0.86338714)`, `desatWeatherRain = (0.35288091, 0.57160843, 0.74076910)`. `DIRECTIONAL_LIGHTMAP` is **OFF**. Note: in open clear daylight (`sunVisibility = 1, rain = 0, lm.y = 1`), `desatAmount == 1.0` so desaturation is **zero** (even in full shadow).

### 7.4 Lightmap Curve Reference (Levels `0..15`)

| Level | `lm.x` | `newLightmap` | `newLightmap²` | `lm.y` | `skylightSqr` |
| --- | --- | --- | --- | --- | --- |
| `0` | `0.000000` | `0.000000` | `0.000000` | `0.000000` | `0.000000` |
| `4` | `0.266668` | `0.160003` | `0.025601` | `0.266668` | `0.071112` |
| `8` | `0.533335` | `0.322980` | `0.104316` | `0.533335` | `0.284446` |
| `11` | `0.733336` | `0.511971` | `0.262114` | `0.733336` | `0.537781` |
| `13` | `0.866669` | `0.902522` | `0.814546` | `0.866669` | `0.751116` |
| `14` | `0.933300` | `1.362272` | `1.855786` | `0.933336` | `0.871117` |
| `15` | `0.933300` | `1.362272` | `1.855786` | `1.000000` | `1.000000` |

### 7.5 Vertex Waving (`lib/vertex/waving.glsl`, all enabled, `ANIMATION_STRENGTH = 1.0`)

`worldPos = position + cameraPosition`, `istopv = gl_MultiTexCoord0.t < mc_midTexCoord.t ? 1.0 : 0.0`, `pi = 3.1415927`, `time = frameTimeCounter`.
`Noise2D(p)`: bilinear value noise with cubic Hermite `f*f*(3-2*f)` over `GetNoise(p) = fract(sin(dot(p, vec2(12.9898, 4.1414))) * 43758.5453)`, minus `0.5` (range `[-0.5, 0.5]`).
`CalcMove(pos, d, s, mult)`: `p = pos * d + time * s`; returns `vec3(Noise2D(p.yz), Noise2D(p.xz + 0.333), Noise2D(p.xy + 0.667)) * vec3(mult.x, mult.y, mult.x)`.
`CalcGrassBend(pos)`: `q = pos + relativeEyePosition + vec3(0.0, 0.62, 0.0)`; `return q * vec3(1.0, 0.25, 1.0) * max(2.0 / max(length(q * vec3(4.0, 2.0, 4.0)), 1.0) - 0.35, 0.0)`.

* `100` (`istopv > 0.9`): `CalcMove(w, 0.35, 1.0, (0.25, 0.06)) + CalcGrassBend(p)`
* `104` (`istopv > 0.9 || fract(w.y + 0.0675) > 0.01`): `CalcMove(w, 0.35, 1.0, (0.15, 0.06)) + CalcGrassBend(p)`
* `101` (`istopv > 0.9 || fract(w.y + 0.005) > 0.01`): `CalcMove(w, 0.7, 1.35, (0.12, 0.0)) + CalcGrassBend(p)`
* `107, 157`: `CalcMove(w, 0.5, 1.25, (0.06, 0.0))`
* `108` (lily pad): `wave.y += (sin(2π*(t*0.7 + w.x*0.14 + w.z*0.07)) + sin(2π*(t*0.5 + w.x*0.10 + w.z*0.20))) * 0.0125`
* `102` (`istopv > 0.9 || fract(w.y + 0.005) > 0.01`) or `103`: `CalcMove(w, 0.35, 1.15, (0.15, 0.06))`
* `105` (leaves): `CalcMove(w, 0.25, 1.0, (0.08, 0.08))`
* `106` (vines): `CalcMove(w, 0.35, 1.25, (0.06, 0.06))`
* `153` (lava, `fract(w.y + 0.005) > 0.01`): same sum as lily pad with `π` instead of `2π`, `* 0.0125`
* `154` (fire, `istopv > 0.9`): `CalcMove(w, 2.0, 3.0, (0.0, 1.0))`
* `156` (hanging lantern): pivots `frc = vec3(fract(w.x)-0.5, fract(w.y-0.001)-1.0, fract(w.z)-0.5)` around `flr = w - frc` using `rotx(rx)*roty(ry)*rotz(rz)` with `offset = dot(flr, vec3(2.4, 2.7, 2.2))`, `(rx, ry, rz) = sin(t * vec3(1.0, 1.7, 1.4) + offset) * (pi * 0.016)`.

---

## 8. Water, Reflections, GGX Specular & Water Fog

### 8.1 Water Vertex & Cloud-Occlusion Discard (`program/gbuffers_water.glsl`)

* **TBN matrix (rows = `tangent`, `binormal`, `normal` in view space):**
  `binormal = normalize(gl_NormalMatrix * cross(at_tangent.xyz, gl_Normal.xyz) * at_tangent.w)`, `tangent = normalize(gl_NormalMatrix * at_tangent.xyz)`, `viewVector = tbnMatrix * (gl_ModelViewMatrix * gl_Vertex).xyz`, `dist = length(gl_ModelViewMatrix * gl_Vertex)`.
* **`WavingWater` (`WAVING_WATER` ON, applied to `blockID == 200 || 202 || 204`):**
  ```glsl
  if (fract((position.y + cameraPosition.y) + 0.005) > 0.01) {
      vec3 wp = position + cameraPosition;
      position.y += (sin(6.2831854 * (time * 0.7 + wp.x * 0.14 + wp.z * 0.07)) +
                     sin(6.2831854 * (time * 0.5 + wp.x * 0.10 + wp.z * 0.20))) * 0.0125;
  }
  ```
* If `mat == 0.0`, `gl_Position.z -= 0.00001`. Then `gl_Position.xy = TAAJitter(gl_Position.xy, gl_Position.w)`.
* **FSH volumetric-cloud depth discard (`CLOUDS == 2`):**
  ```glsl
  float cloudViewLength = texture2D(gaux1, screenPos.xy).r * (2.0 * far);
  if (step(length(viewPos), cloudViewLength) == 0.0) discard;
  ```

### 8.2 Water Height Map, Parallax & Normal (`WATER_NORMALS = 1`, `WATER_PARALLAX` ON)

Uses **`noisetex.g`** (Worley channel, `512 × 512`, `GL_LINEAR`, `GL_REPEAT`), `WATER_SPEED = 1.0`, `WATER_DETAIL = 0.25`, `WATER_BUMP = 1.0`, `WATER_SHARPNESS = 0.2`:

```glsl
float GetWaterHeightMap(vec3 wp, vec2 offset) {
    vec2 wind = vec2(time * 0.5);
    wp.xz += wp.y * 0.2;
    offset /= 256.0;
    float noiseA = texture2D(noisetex, (wp.xz - wind) / 256.0 + offset).g;
    float noiseB = texture2D(noisetex, (wp.xz + wind) /  48.0 + offset).g;
    return mix(noiseA, noiseB, 0.25) * 1.0;
}

vec3 GetWaterNormal(vec3 worldPos, vec3 viewPos, vec3 viewVector) {
    vec3 waterPos = worldPos + cameraPosition;
    // WATER_PARALLAX (4 iterations):
    for (int i = 0; i < 4; i++) {
        float h = -1.25 * GetWaterHeightMap(waterPos, vec2(0.0)) + 0.25;
        waterPos.xz += h * viewVector.xy / dist;
    }
    const float o = 0.2; // WATER_SHARPNESS
    float fresnel = pow(clamp(1.0 + dot(normalize(normal), normalize(viewPos)), 0.0, 1.0), 8.0);
    float normalStrength = 0.35 * (1.0 - fresnel);

    float h1 = GetWaterHeightMap(waterPos, vec2( o, 0.0));
    float h2 = GetWaterHeightMap(waterPos, vec2(-o, 0.0));
    float h3 = GetWaterHeightMap(waterPos, vec2(0.0,  o));
    float h4 = GetWaterHeightMap(waterPos, vec2(0.0, -o));

    // Note: divided by o (0.2), NOT 2*o! And z = 1 - (dx^2 + dy^2), NOT sqrt!
    float dx = (h2 - h1) / o;
    float dy = (h4 - h3) / o;
    vec3 nm = vec3(dx, dy, 1.0 - (dx * dx + dy * dy));
    return nm * normalStrength + vec3(0.0, 0.0, 1.0 - normalStrength);
}
// Tangent -> view space (row vector * row-basis matrix):
newNormal = clamp(normalize(normalMap * tbnMatrix), vec3(-1.0), vec3(1.0));
```

### 8.3 Base Water Color, Lighting & `vlAlbedo`

* **Nether portal (`mat == 4`, `PARALLAX_PORTAL` ON):** 4-layer parallax before `pow(2.2)`: `d = fract(Bayer8 + frameCounter * 0.618)`, `cd = (i + d) / 4.0 * 0.125`, `weight = 1.0 - cd * 2.0`, `offset = viewVector.xy / -viewVector.z * cd`, `albedo = max(albedo, tex * weight)`.
* Linearize `albedo.rgb = pow(albedo.rgb, vec3(2.2))`; `vlAlbedo = albedo.rgb`.
* For **water (`mat == 1`, `WATER_MODE == 0`, `WATER_ALPHA_MODE == 0`):**
  * `albedo.rgb = waterColor.rgb * waterColor.a` = **`(0.00094526, 0.00590788, 0.01500625)`**.
  * `albedo.a = waterAlpha = 0.70`.
  * `vlAlbedo = sqrt(albedo.rgb)` = `(0.03074510, 0.07686275, 0.12250000)`.
* All translucent pixels: `vlAlbedo = mix(vec3(1.0), vlAlbedo, sqrt(albedo.a)) * (1.0 - pow(albedo.a, 64.0))` -> written to `colortex1`.
* Lighting: `GetLighting(albedo.rgb, shadow, viewPos, worldPos, normal, lightmap, 1.0, NoL, vanillaDiffuse, 1.0, emission, 0.0, water)` — note **`smoothLighting = 1.0`** and **`basicSubsurface = water` (`1.0`)**.

### 8.4 Fresnel & Screen-Space Reflections (`simpleReflections.glsl`, `raytrace.glsl`)

Applies when `water > 0.5 || ((translucent + glass) > 0.5 && albedo.a > 0.01 && albedo.a < 0.95)`:

```glsl
float fresnel = pow(clamp(1.0 + dot(newNormal, normalize(viewPos)), 0.0, 1.0), 5.0);
fresnel = fresnel * 0.98 + 0.02; // Schlick F0 = 0.02
fresnel *= max(1.0 - float(isEyeInWater) * 0.5 * water, 0.5); // 0.5x when underwater looking at water
```

**`SimpleReflection` (`WATER_NORMALS != 0` -> `inc = 2.0, maxf = 4`, `REFLECTION_MODE == 1` -> `errMult = 1.3`):**
* Calls `Raytrace(depthtex1, viewPos, newNormal, dither, border, 4, 1.0, 0.1, 2.0)`.
* *(Note: `dither` is computed with `fract(dither + frameCounter * 0.618)` inside `Raytrace` and **never read**!)*
  ```glsl
  vec3 start = viewPos + normal * 0.075;
  vec3 vector = 1.0 * reflect(normalize(viewPos), normalize(normal));
  viewPos += vector; // NOTE: first step starts at original viewPos, NOT start!
  vec3 tvector = vector;
  int sr = 0;
  for (int i = 0; i < 30; i++) {
      pos = nvec3(gbufferProjection * vec4(viewPos, 1.0)) * 0.5 + 0.5;
      if (pos.x < -0.05 || pos.x > 1.05 || pos.y < -0.05 || pos.y > 1.05) break;
      float sd = texture2D(depthtex1, pos.xy).r;
      vec3 rfragpos = nvec3(gbufferProjectionInverse * vec4(vec3(pos.xy, sd) * 2.0 - 1.0, 1.0));
      if (length(viewPos - rfragpos) < length(vector) * pow(length(tvector), 0.1) * 1.3) {
          sr++;
          if (sr >= 4) break;
          tvector -= vector;
          vector *= 0.1;
      }
      vector *= 2.0;
      tvector += vector;
      viewPos = start + tvector;
  }
  border = max(abs(pos.x - 0.5), abs(pos.y - 0.5)) * 1.85;
  border = clamp(13.333 * (1.0 - border), 0.0, 1.0);
  ```
* If `pos.z < 1.0`: `color = texture2D(gaux2, pos.xy); reflectionMask = color.a * border; color.a *= border;`.
* Decode in `gbuffers_water`: `reflection.rgb = pow(reflection.rgb * 2.0, vec3(8.0))` (matching `deferred1`'s `pow(color.rgb, 0.125) * 0.5` stored in `colortex5` `RGB10_A2`).

### 8.5 Sky & Cloud Reflection Fallback

When `reflection.a < 1.0`:
```glsl
vec3 skyRefPos = reflect(normalize(viewPos), newNormal);
vec3 skyReflection = GetSkyColor(skyRefPos, true);
vec4 cloud = DrawCloudVolumetric(skyRefPos * 8192.0, cameraPosition + worldPos, 1.0,
                                 dither, lightCol, ambientCol, dummy, true);
skyReflection = mix(skyReflection, cloud.rgb, cloud.a);
skyReflection *= lightmap.y * lightmap.y; // REFLECTION_SKY_FALLOFF == 1
skyReflection *= clamp(1.0 - float(isEyeInWater), 0.0, 1.0);
reflection.rgb = max(mix(skyReflection, reflection.rgb, reflection.a), vec3(0.0));
```

### 8.6 GGX Sun/Moon Specular (`lib/surface/ggx.glsl`, `SPECULAR_HIGHLIGHT == 2`)

Called on reflective water/glass/translucent with **`smoothness = 0.9`**, **`baseReflectance = vec3(0.02)`**, **`smoothLighting = color.a`** (note: `color.a`, unlike `GetLighting`'s `1.0`!).
* Early out if `dot(shadow, shadow) < 0.00001`.
* `roughness = max(1.0 - 0.9, 0.025) = 0.1` -> `roughness *= roughness = 0.01` (`roughnessSqr = 0.0001`).
* `sunSize = (0.025 * sunVisibility + 0.05) * 1.00` (`0.075` day, `0.05` night).
* `NoHsqr`: Decima Engine sphere area-light `GetNoHSquared(sunSize, NoL, NoV, VoL)` (with `viewPos = -normalize(viewPos)`, `halfVec = normalize(lightVec + viewPos)`, `HoL = clamp(dot(H, L), 0, 1)`, `NoL = clamp(dot(N, L), 0, 1)`, `NoV = clamp(dot(N, V), -1, 1)`, `VoL = dot(L, V)`); falls back to `dot(normal, halfVec)^2` if `NoV < 0.0`, then `NoV = max(NoV, 0.0)`:
  ```glsl
  float GetNoHSquared(float radiusTan, float NoL, float NoV, float VoL) {
      float radiusCos = 1.0 / sqrt(1.0 + radiusTan * radiusTan);
      float RoL = 2.0 * NoL * NoV - VoL;
      if (RoL >= radiusCos) return 1.0;
      float rOverLengthT = radiusCos * radiusTan / sqrt(1.0 - RoL * RoL);
      float NoTr = rOverLengthT * (NoV - RoL * NoL);
      float VoTr = rOverLengthT * (2.0 * NoV * NoV - 1.0 - RoL * VoL);
      float triple = sqrt(clamp(1.0 - NoL * NoL - NoV * NoV - VoL * VoL + 2.0 * NoL * NoV * VoL, 0.0, 1.0));
      float NoBr = rOverLengthT * triple, VoBr = rOverLengthT * (2.0 * triple * NoV);
      float NoLVTr = NoL * radiusCos + NoV + NoTr, VoLVTr = VoL * radiusCos + 1.0 + VoTr;
      float p = NoBr * VoLVTr, q = NoLVTr * VoLVTr, s = VoBr * NoLVTr;
      float xNum = q * (-0.5 * p + 0.25 * VoBr * NoLVTr);
      float xDenom = p * p + s * (s - 2.0 * p) + NoLVTr * ((NoL * radiusCos + NoV) * VoLVTr * VoLVTr +
                     q * (-0.5 * (VoLVTr + VoL * radiusCos) - 0.5));
      float twoX1 = 2.0 * xNum / (xDenom * xDenom + xNum * xNum);
      float sinTheta = twoX1 * xDenom, cosTheta = 1.0 - twoX1 * xNum;
      NoTr = cosTheta * NoTr + sinTheta * NoBr;
      VoTr = cosTheta * VoTr + sinTheta * VoBr;
      float NoH = NoV + (NoL * radiusCos + NoTr);
      float HoH = 2.0 * (VoL * radiusCos + VoTr) + 2.0;
      return clamp(NoH * NoH / HoH, 0.0, 1.0);
  }
  ```
* `D = roughnessSqr / (3.14159 * distr * distr)` where `distr = NoHsqr * (roughnessSqr - 1.0) + 1.0` (`SHADER_SUN_MOON_SHAPE == 0`).
* `F = exp2(((-5.55473 * HoL) - 6.98316) * HoL) * (1.0 - F0) + F0` (Spherical Gaussian Fresnel).
* `G = 0.25 / ((NoL * (1.0 - k) + k) * (NoV * (1.0 - k) + k))` with `k = roughness * 0.5 = 0.005`.
* `Fl = max(length(F), 0.001)`, `Fn = F / Fl`, `spec = D * Fl * G`.
* Highlight roll-off: `spec3 = spec / (1.0 + 0.0078125 * spec) * Fn * NoL * (1.0 - roughnessSqr)` (`0.03125 / 4.0 = 0.0078125`).
* Final: `specular = spec3 * shadow * shadowFade * (color.a * color.a) * (1.0 - rainStrength)^2 * GetSpecularColor(lightmap.y, 0.0, vec3(1.0))`.
* **Composite into reflection & alpha:**
  ```glsl
  float specularAlpha = pow(mix(albedo.a, 1.0, fresnel), 2.2) * fresnel; // ALPHA_BLEND == 0
  reflection.rgb += specular * (1.0 - reflectionMask) / specularAlpha;
  albedo.rgb = mix(albedo.rgb, reflection.rgb, fresnel);
  albedo.a   = mix(albedo.a, 1.0, fresnel);
  ```
* Finally `Fog(albedo.rgb, viewPos)` and `albedo.rgb = sqrt(max(albedo.rgb, vec3(0.0)))` -> `colortex0`, `vec4(vlAlbedo, 1.0)` -> `colortex1`.

### 8.7 Water Fog (`lib/atmospherics/waterFog.glsl` & `composite.glsl:350-355`)

```glsl
vec4 GetWaterFog(vec3 viewPos, vec3 waterAlbedo) {
    float fog = 1.0 - exp(-2.0 * length(viewPos) / 64.0); // waterFogRange = 64.0
    vec3 wfc = waterColor.rgb * waterColor.a * (1.20 * 1.20) * (1.0 - max(blindFactor, darknessFactor));
    vec3 wft = lightCol * eBS * shadowFade * 0.9 + 0.1;
    wft = sqrt(wft * length(wft));
    return vec4(wfc * wft, fog);
}
```
* **Default (`WATER_FOG == 0` — Underwater Only):** `gbuffers_water` does **NOT** apply water fog when looking into water from air. Instead, only `composite.glsl` runs when `isEyeInWater == 1`:
  ```glsl
  vec4 wf = GetWaterFog(viewPos.xyz, vec3(0.0)); // viewPos reconstructed from depthtex0
  wf.a = mix(0.35, 1.0, wf.a);                   // waterAlpha * 0.5 = 0.35
  color.rgb = mix(sqrt(color.rgb), sqrt(wf.rgb), wf.a);
  color.rgb *= color.rgb;
  ```
* **Inactive reference (`WATER_FOG == 1` — Full):** in `gbuffers_water`, when `(isEyeInWater == 0 && water > 0.5) || (isEyeInWater == 1 && water < 0.5)`, unprojects `depthtex1` (un-jittered) to `opaqueViewPos`, calls `wf = GetWaterFog(opaqueViewPos - viewPos, fogAlbedo)`, `wf.rgb *= wf.a`, `albedo = mix(wf, albedo / max(albedo.a, 0.0001), albedo.a)`.

> **Note:** After water fog and light-shaft calculation, `composite.glsl:390` multiplies `color.rgb *= clamp(1.0 - 2.0 * darknessLightFactor, 0.0, 1.0);` (linear HDR stays in `colortex0`).

---

## 9. Post-Processing: Bloom, Exposure, Vignette, Tonemapper, Lens Flare, AA & Sharpen

### 9.1 Underwater Distortion (`composite5.glsl:74-89`, ON)

When `isEyeInWater == 1`, `newTexCoord = texCoord + vec2(cos(texCoord.y * 32.0 + frameTimeCounter * 3.0), sin(texCoord.x * 32.0 + frameTimeCounter * 1.7)) * 0.0005` (reverted to `texCoord` if out of `(0, 1)²`). Used to sample `colortex0` and bloom tiles.

### 9.2 Bloom (`composite4.glsl` -> `colortex1`, read in `composite5.glsl`)

* **Downsample & blur (`composite4.glsl`, `colortex0MipmapEnabled = true`):**
  * `ph = 0.8 / min(720.0, viewHeight)`, `pw = ph / aspectRatio`, `view = 1.0 / vec2(viewWidth, viewHeight)`.
  * `bloomCoord = texCoord * viewHeight * 0.8 / min(720.0, viewHeight)`.
  * 6×6 separable kernel: `weight[6] = { 0.03, 0.15, 0.32, 0.32, 0.15, 0.03 }` (sum = `1.00`).
  * For each tile `(lod, offset)`: `scale = exp2(lod)`, `c = (bloomCoord - offset) * scale`, `padding = vec2(0.5) + 2.0 * view * scale`; if `abs(c.x - 0.5) < padding.x && abs(c.y - 0.5) < padding.y`, sum `weight[i] * weight[j] * texture2D(colortex0, c + vec2((i - 2.5) * pw, (j - 2.5) * ph) * scale)` (note implicit hardware mipmap selection from `texture2D`, not `texture2DLod`!).
  * Encode into `colortex1` (`RGB8`):
    ```glsl
    blur = pow(blur / 32.0, vec3(0.25));
    blur = clamp(blur + (Bayer8(gl_FragCoord.xy) - 0.5) / 384.0, vec3(0.0), vec3(1.0));
    ```
* **Reconstruct & combine (`composite5.glsl:101-147`, `BLOOM_RADIUS = 3`, `BLOOM_STRENGTH = 1.0`, `BLOOM_CONTRAST = 0`):**
  * `resScale = 1.25 * min(720.0, viewHeight) / viewHeight` (`1.25 = 1 / 0.8`).
  * `GetBloomTile(lod, coord, readOffset)`: `b = texture2D(colortex1, (coord / exp2(lod) + readOffset) * resScale).rgb; return b * b * b * b * 32.0;`
  * **Quirk:** Every tile read adds **`+ 0.5 * view.x`** horizontally relative to its write offset!

| Tile | `lod` (`scale`) | Write offset (`composite4`) | Read offset (`composite5`) | Weight | Normalized weight |
| --- | --- | --- | --- | --- | --- |
| `blur1` | `1` (`2`) | `(0.0, 0.0)` | `(0.0, 0.0) + (0.5, 0) * view` | `4.00` | `0.25723473` |
| `blur2` | `2` (`4`) | `(0.50, 0.0) + (4, 0) * view` | `(0.50, 0.0) + (4.5, 0) * view` | `3.18` | `0.20450161` |
| `blur3` | `3` (`8`) | `(0.50, 0.25) + (4, 4) * view` | `(0.50, 0.25) + (4.5, 4) * view` | `2.52` | `0.16205788` |
| `blur4` | `4` (`16`) | `(0.625, 0.25) + (8, 4) * view` | `(0.625, 0.25) + (8.5, 4) * view` | `2.00` | `0.12861736` |
| `blur5` | `5` (`32`) | `(0.6875, 0.25) + (12, 4) * view` | `(0.6875, 0.25) + (12.5, 4) * view` | `1.59` | `0.10225080` |
| `blur6` | `6` (`64`) | `(0.625, 0.3125) + (8, 8) * view` | `(0.625, 0.3125) + (8.5, 8) * view` | `1.26` | `0.08102894` |
| `blur7` | `7` (`128`) | `(0.640625, 0.3125) + (12, 8) * view` | `(0.640625, 0.3125) + (12.5, 8) * view` | `1.00` | `0.06430868` |

  * `blur = (4.00*b1 + 3.18*b2 + 2.52*b3 + 2.00*b4 + 1.59*b5 + 1.26*b6 + 1.00*b7) / 15.55`.
  * `color = mix(color, blur, 0.2)` (`0.2 * BLOOM_STRENGTH`).

### 9.3 Exposure, Color Grading & Vignette (`composite5.glsl`)

* **Auto-Exposure:** **OFF** (`AUTO_EXPOSURE` undefined). Fixed exposure is inside `BSLTonemap`: **`exp2(2.0 + 0.0) = 4.0`**. *(If enabled: `exposure = max(length(texture2DLod(colortex0, vec2(0.5), log2(viewHeight * 0.7)).rgb), 0.0001)`, `color /= 2.0 * tempExposure + 0.125`, temporally smoothed `mix(sqrt(exposure), tempExposure, exp2(-frameTime * 3.33))` in `colortex2.r` at `[0, 2pw) × [0, 2ph)`.)*
* **Color Grading:** **OFF** (`COLOR_GRADING` undefined).
* **Vignette (`VIGNETTE` ON, `VIGNETTE_STRENGTH = 1.06`, applied BEFORE tonemap):**
  ```glsl
  float screenDist = length(texCoord - 0.5);
  screenDist *= screenDist * 0.3535 + 0.75;
  color *= 1.0 - screenDist * 1.06;
  ```
  *(Center `(0.5, 0.5)` -> `1.000000`; edge midpoint `(1.0, 0.5)` -> `0.508822`; corner `(1.0, 1.0)` -> `0.250495`.)*

### 9.4 `BSLTonemap` (`composite5.glsl:221-248`)

BSL v10.1.1 includes a symmetric white-path desaturation/resaturation matrix (`TONEMAP_WHITE_PATH = 1.00`, `EXPOSURE = 0.00`, `TONEMAP_WHITE_CURVE = 2.0`, `TONEMAP_LOWER_CURVE = 1.0`, `TONEMAP_UPPER_CURVE = 1.0`):

```glsl
color *= 4.0; // exp2(2.0 + EXPOSURE)

const mat3 desatMatrix = mat3(
    0.96, 0.03, 0.01,
    0.03, 0.94, 0.03,
    0.01, 0.03, 0.96
);
const mat3 satMatrix = mat3( // exact inverse, det = 0.8645 = 1729 / 2000
     1803.0 / 1729.0, -3.0 / 91.0,   -17.0 / 1729.0, // ( 1.0427993060, -0.0329670330, -0.0098322730)
       -3.0 /   91.0, 97.0 / 91.0,    -3.0 /   91.0, // (-0.0329670330,  1.0659340659, -0.0329670330)
      -17.0 / 1729.0, -3.0 / 91.0,  1803.0 / 1729.0  // (-0.0098322730, -0.0329670330,  1.0427993060)
);

color = desatMatrix * color;            // symmetric, so color * M == M * color
color = color / sqrt(color * color + 1.0); // pow(pow(c, 2) + 1, 0.5)
// pow(color, mix(1.0, 1.0, sqrt(color))) -> identity for color >= 0
color = satMatrix * color;
color = clamp(color, vec3(0.0), vec3(1.0));
```

#### Neutral-gray & sky tonemap reference (after `pow(..., 1/2.2)`, center of screen, no bloom)

| Input linear | Tonemapped linear | `pow(..., 1/2.2)` |
| --- | --- | --- |
| `0.05` | `0.196116` | `0.476887` |
| `0.10` | `0.371391` | `0.637483` |
| `0.25` | `0.707107` | `0.854248` |
| `0.50` | `0.894427` | `0.950550` |
| `1.00` | `0.970143` | `0.986316` |
| `2.00` | `0.992278` | `0.996483` |
| `wt=1500` sky zenith | — | `(0.182273, 0.289697, 0.439928)` |
| `wt=1500` sky horiz sun | — | `(0.954238, 0.941948, 0.944294)` |
| `wt=4500` sky zenith | — | `(0.207185, 0.329054, 0.497748)` |
| `wt=4500` sky horiz sun | — | `(0.844644, 0.946449, 0.981763)` |

### 9.5 Lens Flare (`lib/post/lensFlare.glsl`, `LENS_FLARE` ON, `LENS_FLARE_STRENGTH = 1.00`)

Applied in `composite5.glsl:323-341` **after** `BSLTonemap` and **before** `pow(1/2.2)`:

* `tpos = gbufferProjection * vec4(sunPosition, 1.0); tpos.xyz /= tpos.w; lightPos = tpos.xy / tpos.z * 0.5;`
* `truePos = sign(sunVec.z);` (note: in view space, sun is in front when `sunVec.z < 0`, so `isMoon = truePos * 0.5 + 0.5` is `0.0` when facing the sun and `1.0` when looking away toward the moon/anti-solar point!).
* `visibleSun = float(texture2D(depthtex0, lightPos + 0.5).r >= 1.0) * max(1.0 - float(isEyeInWater), eBS) * (1.0 - max(blindFactor, darknessFactor)) * (1.0 - rainStrength);`
* `tempVisibleSun = texture2D(colortex2, vec2(3.0 * pw, ph)).r;` updated at `texCoord.x ∈ [2*pw, 4*pw) && texCoord.y < 2*ph` via `mix(visibleSun, tempVisibleSun, exp2(-frameTime * 12.5))`.
* `lensFlareFactor = tempVisibleSun * 1.00 * (length(color) * 0.25 + 0.25); lensFlareFactor *= lensFlareFactor;`
* If `lensFlareFactor > 0.0001`: `color = mix(color, vec3(1.0), GetLensFlare(lightPos, truePos, lensFlareFactor));`

**Primitives (`fovmult = gbufferProjection[1][1] / 1.37373871`):**
* `BaseLens(lp, s, d, h)`: `lc = (texCoord + (lp * d - 0.5)) * vec2(aspectRatio, 1.0)`; `l = clamp(1.0 - length(lc) / (s * fovmult), 0.0, 1.0 / h) * h`; return `l^4`.
* `OverlapLens(lp, s, da, db)`: `BaseLens(lp, s, da, 2.0) * BaseLens(lp, s, db, 2.0)`.
* `PointLens(lp, s, d)`: `BaseLens(lp, s, d, 1.5) + BaseLens(lp, s * 4.0, d, 1.0) * 0.5`.
* `RingLens(lp, s, da, db)`: `T(x) = pow(1.0 - pow(1.0 - pow(x, 0.25), 10.0), 5.0)`; `r = clamp(T(BaseLens(lp, s, db, 1.0)) - T(BaseLens(lp, s, da, 1.0)), 0.0, 1.0)`; return `r * sqrt(r)`.
* `AnamorphicLens(lp, s, d)`: `lc = abs(texCoord + (lp * d - 0.5)) * vec2(aspectRatio * 0.07, 2.0)`; `l = clamp(1.0 - length(pow(lc / (s * fovmult), vec2(0.85))) * 4.0, 0.0, 1.0)`; return `l^3`.
* `RainbowLens(lp, s, d, rad)`: `l = clamp(1.0 - length((texCoord + (lp * d - 0.5)) * vec2(aspectRatio, 1.0)) / (s * fovmult), 0.0, 1.0)`; returns `vec3(S(0,r) - S(r,2r), S(0.5r,1.5r) - S(1.5r,2.5r), S(r,2r) - S(2r,3r))` where `S(a,b) = smoothstep(a, b, l)`.

**Sum (`falloffBase = length(lp * vec2(aspectRatio, 1.0))`, `falloffIn = clamp(falloffBase * 10, 0, 1)^2`, `falloffOut = clamp(falloffBase * 3 - 1.5, 0, 1)`; only if `falloffOut < 0.999`):**
* **Group A** (multiplied by `falloffIn - falloffOut` — trapezoid: `0` at `0`, ramps quadratically to `1` at `0.1`, flat `1` on `[0.1, 0.5]`, ramps linearly to `0` at `0.8333`):
  * `BaseLens`: `(0.3, -0.45, 1.0) * (2.2, 1.2, 0.1) * 0.07`, `(0.3, 0.10, 1.0) * (2.2, 0.4, 0.1) * 0.03`, `(0.3, 0.30, 1.0) * (2.2, 0.2, 0.1) * 0.04`, `(0.3, 0.50, 1.0) * (2.2, 0.4, 2.5) * 0.05`, `(0.3, 0.70, 1.0) * (1.8, 0.4, 2.5) * 0.06`, `(0.3, 0.95, 1.0) * (0.1, 0.2, 2.5) * 0.10`
  * `OverlapLens`: `(0.18, -0.30, -0.41) * (2.5, 1.2, 0.1) * 0.010`, `(0.16, -0.18, -0.29) * (2.5, 0.5, 0.1) * 0.020`, `(0.15, 0.06, 0.19) * (2.5, 0.2, 0.1) * 0.015`, `(0.14, 0.15, 0.28) * (1.8, 0.1, 1.2) * 0.015`, `(0.16, 0.24, 0.37) * (1.0, 0.1, 2.5) * 0.015`
  * `PointLens`: `(0.03, -0.55) * (2.5, 1.6, 0.0) * 0.20`, `(0.02, -0.40) * (2.5, 1.0, 0.0) * 0.15`, `(0.04, 0.43) * (2.5, 0.6, 0.6) * 0.20`, `(0.02, 0.60) * (0.2, 0.6, 2.5) * 0.15`, `(0.03, 0.67) * (0.2, 1.6, 2.5) * 0.25`
  * `RingLens`: `(0.25, 0.43, 0.45) * (0.10, 0.35, 2.50) * 1.5`, `(0.18, 0.98, 0.99) * (0.15, 1.00, 2.55) * 2.5`
* **Group B** (multiplied by `1.0 - falloffOut`):
  * `AnamorphicLens(lp, 1.0, -1.0) * (0.3, 0.7, 1.0) * 0.35`
  * `RainbowLens(lp, 0.525, -1.0, 0.2) * 0.05`
  * `RainbowLens(lp, 2.0, 4.0, 0.1) * 0.05`
* **Tint:** `lens = mix(lens, GetLuminance(lens) * lightNight, isMoon * 0.98) * mix(sunVisibility, moonVisibility, isMoon) * lensFlareFactor`.

### 9.6 Gamma, Saturation & Film Grain (`composite5.glsl:364-376`)

1. `color = pow(color, vec3(1.0 / 2.2))`.
2. `ColorSaturation(color)`:
   ```glsl
   float grayVib = (c.r + c.g + c.b) / 3.0, graySat = dot(c, vec3(0.299, 0.587, 0.114));
   float mn = min(c.r, min(c.g, c.b)), mx = max(c.r, max(c.g, c.b));
   float sat = (1.0 - (mx - mn)) * (1.0 - mx) * grayVib * 5.0;
   vec3 L = vec3((mn + mx) * 0.5);
   c = mix(c, mix(c, L, 1.0 - VIBRANCE), sat);
   c = mix(c, L, (1.0 - L) * (2.0 - VIBRANCE) / 2.0 * abs(VIBRANCE - 1.0));
   c = c * SATURATION - graySat * (SATURATION - 1.0);
   ```
   With `SATURATION = 1.00, VIBRANCE = 1.00`, this is an **exact identity**.
3. **Film grain:** `color += (texture2D(noisetex, texCoord * vec2(viewWidth, viewHeight) / 512.0).b - 0.5) / 256.0`.
4. Output `vec4(color, 1.0)` -> `colortex1` (`RGB8`), `vec4(temporalData, temporalColor)` -> `colortex2` (`RGBA16`).

### 9.7 FXAA 3.11 (`composite6.glsl` + `lib/antialiasing/fxaa.glsl`, ON)

Runs on gamma-encoded `colortex1` (`RGB8`), **before** TAA:
* `FXAA_EDGE_SENSITIVITY = 1`: `edgeThreshold = 0.125`, `edgeThresholdMin = 0.0312`.
* `iterations = 12`, `quality[12] = { 1.0, 1.0, 1.0, 1.0, 1.0, 1.5, 2.0, 2.0, 2.0, 2.0, 4.0, 8.0 }`.
* `luma = dot(rgb, vec3(0.299, 0.587, 0.114))`.
* `subPixelOffsetFinal = subPixelOffset2 * subPixelOffset2 * 0.50 * 0.5` (`FXAA_SUBPIXEL = 0.50`, halved because `TAA` is defined -> `0.25`).
* Standard Simon Rodriguez FXAA 3.11 edge walk; writes `colortex1`.

### 9.8 TAA (`composite7.glsl` + `lib/antialiasing/taa.glsl`, ON, `TAA_MODE = 0`)

* **Sub-pixel jitter (`lib/util/jitter.glsl`):** `framemod8 = frameCounter % 8`, `TAAJitter(coord, w) = coord + jitterOffsets8[int(framemod8)] * (w / vec2(viewWidth, viewHeight))`:
  ```glsl
  const vec2 jitterOffsets8[8] = vec2[8](
      vec2( 0.125, -0.375), vec2(-0.125,  0.375), vec2( 0.625,  0.125), vec2( 0.375, -0.625),
      vec2(-0.625,  0.625), vec2(-0.875, -0.125), vec2( 0.375, -0.875), vec2( 0.875,  0.875)
  );
  ```
  Applied with `w = gl_Position.w` in VSH (so UV shifts by `0.5 * jitter / res`), inverted with `w = -0.5` in FSH.
* **Reprojection:** samples `depthtex1` at `texCoord`, unprojects with `gbufferProjectionInverse` + `gbufferModelViewInverse`, adds `(cameraPosition - previousCameraPosition) * float(depth > 0.56)` (note: bug/quirk in `Reprojection` — it checks **`pos.z > 0.56` AFTER `pos = pos * 2.0 - 1.0`**, so `depth > 0.78`, not `0.56`!), reprojects with `gbufferPreviousModelView` and `gbufferPreviousProjection`.
* **History fetch:** 5-tap approximate Catmull-Rom (`c = 0.7`, omitting the 4 outer corners and dividing by `color.a`) from `colortex2.gba`.
* **Disocclusion / first-frame fallback:** if `tempColor == vec3(0.0)`, `color = GetBlurredColor(view)` (average of 4 diagonal taps at `±(0.1667, 0.1667) / view`) and returns `vec4(tempData, color)`.
* **Neighbourhood clamping:** 3×3 neighborhood of `colortex1` converted to YCoCg (`Y = 0.25R + 0.5G + 0.25B`, `Co = 0.5R - 0.5B`, `Cg = -0.25R + 0.5G - 0.25B`), ray-clipped to AABB (`ClipAABB`, `epsilon = 1e-8`), converted back to RGB.
* **Blend (`TAA_MODE == 0`):**
  ```glsl
  vec2 velocity = (texCoord - prvCoord) * view;
  float blendFactor = float(prvCoord.x > 0.0 && prvCoord.x < 1.0 && prvCoord.y > 0.0 && prvCoord.y < 1.0);
  blendFactor *= exp(-length(velocity)) * 0.2 + 0.7; // 0.9 static, 0.7 fast motion
  color = mix(color, tempColor, blendFactor);
  ```
* Writes `vec4(color, 1.0)` -> `colortex1`, `vec4(tempData, color)` -> `colortex2` (`/*DRAWBUFFERS:12*/`).

### 9.9 Final Sharpen (`program/final.glsl`, `SHARPEN_ENABLED` ON)

Because `SHARPEN == -1 && defined(FXAA) && defined(TAA)`, `SHARPEN_ENABLED` is active with **`mult = 0.125`** and **`SHARPEN_CLAMP` ON** (`CHROMATIC_ABERRATION = 0`):

```glsl
vec3 c = texture2DLod(colortex1, texCoord, 0.0).rgb;
vec3 mn = c, mx = c, outC = c * 1.5; // mult * 4.0 + 1.0 = 1.5
// 4 cardinal neighbors: (±1, 0), (0, ±1) in texels
for (int i = 0; i < 4; i++) {
    vec3 s = texture2DLod(colortex1, texCoord + offsets[i] / vec2(viewWidth, viewHeight), 0.0).rgb;
    outC -= s * 0.125;
    mn = min(mn, s); mx = max(mx, s);
}
gl_FragColor = vec4(clamp(outC, mn, mx), 1.0);
```

---

## 10. Shared Utilities, Dithering & Secondary G-Buffer Passes

* **Luminance (all passes):** `dot(color, vec3(0.299, 0.587, 0.114))`.
* **Linear depth:** `d = depth * 2.0 - 1.0; vec2 zw = d * invProj[2].zw + invProj[3].zw; return -zw.x / zw.y;`.
* **Bayer dithering (`lib/util/dither.glsl`):** both output 64 values in `[0, 63/64]` (`[0, 0.984375]`), but **differ in 48 of 64 entries** because `Bayer2` squares `a.y` while `BayerCloud2` does not:
  ```glsl
  float Bayer2(vec2 a)      { a = floor(a); return fract(a.x * 0.5 + a.y * a.y * 0.75); }
  float BayerCloud2(vec2 a) { a = floor(a); return fract(a.x * 0.5 + a.y * 0.75); }
  // Recursive: B4(a) = B2(a * 0.5) * 0.25 + B2(a); B8(a) = B4(a * 0.5) * 0.25 + B2(a);
  ```
* **Space conversions (`lib/util/spaceConversion.glsl`):**
  * `ToNDC(pos)` (actually **screen `[0,1]` -> view space**): `p3 = pos * 2 - 1; v = vec4(invP[0].x, invP[1].y, invP[2].zw) * p3.xyzz + invP[3]; return v.xyz / v.w;`.
  * `ToWorld(pos)`: `mat3(gbufferModelViewInverse) * pos + gbufferModelViewInverse[3].xyz`.
  * `ToShadow(pos)`: `s = mat3(shadowModelView) * pos + shadowModelView[3].xyz; return diagonal3(shadowProjection) * s + shadowProjection[3].xyz;`.
* **Secondary G-buffer differences from `gbuffers_terrain`** (all use `sqrt(max(rgb, 0))` for `ALPHA_BLEND == 0` except `damagedblock`, and all write `colortex0` only except `entities_glowing` -> `0, 3`):
  * `gbuffers_basic`: untextured `color`, `NoL = clamp(dot(normal, lightVec) * 1.01 - 0.01, 0, 1)` (applied again inside `GetLighting`), `smoothLighting = 1.0`.
  * `gbuffers_textured` (particles): `NoL = 1.0`, `vanillaDiffuse = 1.0`, `smoothLighting = 1.0`, no fog.
  * `gbuffers_block`: `blockID = blockEntityId / 100`; `155` (beacon) emissive + `albedo.a = sqrt(albedo.a)`; `109` -> `basicSubsurface = 0.5`; `252` (end portal/gateway) calls procedural triplanar `DrawEndPortal`; `smoothLighting = color.a`.
  * `gbuffers_entities`: `ENTITY_FLASH` ON -> `albedo.rgb = mix(albedo.rgb, entityColor.rgb, entityColor.a)`; `emission = (float(entityColor.a > 0.05) * 0.125 + endCrystal) * GetHardcodedEmission + endBeam`; `entityId == 10101` (lightning) writes `(weatherCol.rgb / weatherCol.a)^3`, `a = 1.0`; `smoothLighting = 1.0`.
  * `gbuffers_entities_glowing`: same + `colortex3 = (0, 0, 1, 1)` (unused on Iris because `GlowOutline` is guarded by `!defined IS_IRIS`).
  * `gbuffers_hand`: `ApplyDynamicHandlightHand` (`lightmap.x = max(lm.x, min(held / 15.0, 0.9333))`), `isMainHand = float(gl_Position.x * (isRightHanded ? 1 : -1) > 0.0)`, `normal` arg to `GetLighting` is `vec3(0.0)`, `smoothLighting = 1.0`.
  * `gbuffers_weather`: VSH `lmCoord = clamp(lmCoord * 2.0 - 1.0, 0.0, 1.0)` (no TAA jitter); FSH if `a > 0.001`: `a *= 0.35 * rainStrength * length(rgb / 3.0) * float(a > 0.1)`, `rgb = sqrt(rgb) * (ambientCol + lm.x^2 * blocklightCol)`, then `rgb = sqrt(max(rgb, 0))`, `a *= 1.4`.
  * `gbuffers_beaconbeam`: `rgb = pow(rgb, 2.2) * 4.0`, `rgb = sqrt(rgb)`, `a = sqrt(a)`.
  * `gbuffers_spidereyes`: `rgb = pow(rgb, 2.2) * 4.0`, `rgb = sqrt(rgb)`.
  * `gbuffers_armor_glint`: `rgb *= a; rgb = pow(rgb, 2.2) / (4.0 - 3.0 * eBS); rgb = sqrt(rgb)`.
  * `gbuffers_damagedblock`: raw `texture2D(texture, texCoord)` (no gamma conversion in `ALPHA_BLEND == 0`).

---

## 11. Pixel-Parity Quirks & Edge Cases

1. **`colortex0` is `sqrt`-encoded for gbuffers, linear for `composite1..5`:** `ALPHA_BLEND == 0` forces `sqrt(max(rgb, 0))` in every gbuffer and at `deferred1` output, so vanilla alpha/additive blending (including sun, moon, water, weather, particles) happens in **gamma-2.0 (`sqrt`) space**, not linear space.
2. **Colors are squared, textures are `pow(2.2)`:** `lightColor`, `skyColor`, `waterColor`, `blocklightColor`, `minLightCol` all use `c * c`. Only textures use `pow(c, 2.2)`.
3. **Leaves/vines `1.225` multiplier is pre-gamma:** applied in `gbuffers_terrain.vsh` before `pow(2.2)` (~`1.5625×` linear).
4. **Sun/moon are vanilla textures by default:** `SHADER_SUN_MOON` is OFF; `gbuffers_skytextured` draws vanilla quads additive-blended in `sqrt` space.
5. **Sky `gradientCurve` extrapolates for `VoL < 0`:** `mix(1.5, 1.0, VoL)` with `VoL ∈ [-1, 1]` yields `2.0` at the anti-solar point.
6. **Volumetric cloud `xzNormalizeFactor` ignores `cloudHeight`:** uses literal `CLOUD_HEIGHT = -1`, giving `10.0 / 73.0` (`0.1369863`) instead of `10.0 / 120.0`.
7. **Volumetric cloud `lengthScaling` reads `cameraPosition.y`, not `cameraPos.y`:** matters during reflected cloud evaluation.
8. **Water shadow discard & underwater-only water fog:** by default water casts **no** shadows/caustics (`shadow.fsh` discards it) and has **no** surface-to-bed water fog (`WATER_FOG == 0`).
9. **Ice/slime/honey wave in `gbuffers_water.vsh`:** `blockID == 202` is included alongside `200`/`204` in `WavingWater`.
10. **Bloom read offset has `+0.5` texel X shift** relative to `composite4` write offsets, and `composite4` uses implicit hardware mipmap selection.
11. **Light shafts `SampleShadow` raises `shadowcolor0` to the 4th power** (squared inside the `if` and again after) and encodes dither with `(dither - 0.25) / 128.0`.
12. **Light shafts `sp.z < 0.5` clips far half of shadow volume** (treats `rawShadowPos.z >= 0` as fully lit).
13. **TAA `Reprojection` hand threshold is `depth > 0.78`**, because `pos.z > 0.56` runs after `pos * 2.0 - 1.0`.
14. **Both FXAA 3.11 AND TAA AND 5-tap Sharpen are active** simultaneously in the default `HIGH` profile.
15. **`GetWaterNormal` divides by `normalOffset` (not `2 * normalOffset`)** and sets `z = 1.0 - (x² + y²)` (not `sqrt`).
16. **`Raytrace` computes and discards `dither`, and uses un-offset `viewPos` on step 0:** `dither = fract(dither + frameCounter * 0.618)` is never used; iteration 0 tests `viewPos + vector`, while iterations `1..29` test `start + tvector` where `start = viewPos + normal * 0.075`.