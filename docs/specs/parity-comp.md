# Complementary Reimagined r5.7.1 — Exact Overworld Pipeline Specification

Source archives (read-only):
- `/Users/hona/repos/blood-shaders/bench/mc-run/shaderpacks/ComplementaryReimagined_r5.7.1.zip` (522,970 bytes)
- `/Users/hona/repos/blood-shaders/bench/mc-run/shaderpacks/ComplementaryUnbound_r5.7.1.zip` (522,973 bytes)

**All settings live in `shaders/lib/common.glsl` and `shaders/shaders.properties`** (r5.7.1 has no `lib/shaderSettings/` directory). The default settings correspond identically to `profile.HIGH` (`shaders/shaders.properties:6`).

**Target context:** Overworld (`#define OVERWORLD`, `shaders/world0/*`), default Iris >= 1.8 / MC >= 1.13 (`#define IS_IRIS`, `IRIS_FEATURE_FADE_VARIABLE`, `IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE`), no Distant Horizons (`DISTANT_HORIZONS` undefined), no Colorwheel (`*_COLORWHEEL` undefined), no AMD-only workaround (`FIX_AMD_REFLECTION_CRASH` undefined).

**Color-space invariant (critical):** `gbuffers_terrain`, `gbuffers_water`, `gbuffers_skybasic`, `gbuffers_skytextured`, `deferred1`, and `composite` operate in **gamma-like (~2.2) space** without linearizing sampled albedo textures (`tex`). `composite1` linearizes the accumulated scene once via `color = pow(color, vec3(2.2))` immediately *before* adding `volumetricEffect.rgb` and multiplying by `GetBloomFog(lViewPos)`. Everything from `composite1` output through `composite4` bloom and `composite5` `DoCompTonemap` input is linear HDR in `colortex0` (`R11F_G11F_B10F`, unsigned `>= 0`).

---

## 0. Exact Diff: Reimagined vs. Unbound (`r5.7.1`)

Across all files in both zips, **only one file and one line differs** (`shaders/lib/common.glsl:14`):

```diff
-    #define SHADER_STYLE 1 //[1 4]
+    #define SHADER_STYLE 4 //[1 4]
```

Every derived `#define` and runtime difference caused by `SHADER_STYLE` (`common.glsl:175, 391-446`):

| Setting / Macro | Reimagined (`1`) | Unbound (`4`) | Reference |
|---|---|---|---|
| `WATER_STYLE` (default via `-1`) | `1` (vanilla texture + vertex wave) | `3` (parallax 4-layer normal map) | `common.glsl:392,399,406` |
| `WATER_CAUSTIC_STYLE` (default via `-1`) | `1` (vanilla water luminance) | `3` (dual-sample `cloud-water.png` grad) | `common.glsl:411-415` |
| `AURORA_STYLE` (default via `-1`) | `1` (blocky/snapped `floor(planePos)`) | `2` (smooth) | `common.glsl:394,401` |
| `SUN_MOON_STYLE` (default via `-1`) | `1` (vanilla square textured in `gbuffers_skytextured`) | `2` (procedural round in `gbuffers_skybasic`) | `common.glsl:395,402` |
| `CLOUD_STYLE` (default via `-1`) | `1` (`CLOUDS_REIMAGINED`) | `3` (`CLOUDS_UNBOUND`) | `common.glsl:396,403,545-550` |
| `RAINBOW_STYLE` (default via `-1`) | `1` (pixelated `pixelScale = 45.0`) | `4` (smooth) | `common.glsl:397,404` |
| `sunPathRotation` (`SUN_ANGLE == -1`) | `0.0` (degrees) | `-40.0` (degrees) | `common.glsl:441-446` |
| `PERPENDICULAR_TWEAKS` | **defined** | **undefined** | `common.glsl:443` |
| `GLOWING_ORE_*` (12 macros, `GLOWING_ORE_MASTER == 1`) | **undefined** | **defined** | `common.glsl:175-188` |

`PERPENDICULAR_TWEAKS` affects exactly four places:
1. `shadow.glsl:293`: shifts upper vertices of foliage (`mat == 10005 || 10017`) by `normal * 0.35`.
2. `mainLighting.glsl:188`: fake variable penumbra shadows on `geoNdotU > 0.99` using `dFdx/dFdy(glColor.a)`.
3. `mainLighting.glsl:240`: multiplies shadow PCF `offset` by `1.0 + pow2(absNdotN)` when `subsurfaceMode == 0`.
4. `mainLighting.glsl:493`: adds fake N/S bounced ambient and noon directional `lightColorM` tweak.

---

## 0.1 Resolved Default Preprocessor Table (`SHADER_STYLE == 1`)

Every `#define` affecting the Overworld pipeline (`common.glsl`):

| Macro | Value / State | Notes |
|---|---|---|
| `RP_MODE` | `1` | Enables `IPBR`, `IPBR_PARTICLE_FEATURES`. `CUSTOM_PBR`, `POM` **off**. |
| `GENERATED_NORMALS` | **off** | Commented out at `common.glsl:380`. |
| `COATED_TEXTURES` | **off** | Commented out at `common.glsl:381`. |
| `FANCY_GLASS`, `GREEN_SCREEN_LIME`, `MIRROR_TINTED_GLASS` | **off** | `common.glsl:382-384`. |
| `SHADOW_QUALITY` | `2` | `shadowMapResolution = 2048`. |
| `shadowDistance` | `192.0` | `shadowMapBias = 1.0 - 25.6 / 192.0 = 0.8666666667` (`13/15`). |
| `SHADOW_SMOOTHING` | `4` | Base `offset = 0.00098`. |
| `SIDE_SHADOWING`, `SHADOW_FILTERING`, `SHADOW_FRUSTUM_FIT` | **on** | `common.glsl:345-346, 359`. |
| `ENTITY_SHADOW` | `1` | `shadowBlockEntities = false` (`shaders.properties:130`). |
| `PLAYER_SHADOW` | `1` | Enabled. |
| `SSAO_QUALI_DEFINE` / `SSAO_QUALI` | `2` | `SSAO_I = 100` -> `SSAO_IM = 0.4`. |
| `VANILLAAO_I` | `100` | No final `pow`. |
| `AMBIENT_MULT` | `100` | No boost/attenuation branch. |
| `CAVE_LIGHTING` | `100` | Active. |
| `HELD_LIGHTING_MODE` | `2` | Full range (`lViewPosL` not `* 1.5`). |
| `BLOCKLIGHT_FLICKERING` | `0` | Off. |
| `XLIGHT_R/G/B/I/CURVE` | `1.00` each | Default. |
| `COLORED_LIGHTING` / `COLORED_LIGHTING_INTERNAL` | `0` | Off (`shadowcomp` disabled). |
| `WORLD_SPACE_REFLECTIONS` / `*_INTERNAL` | `-1` | Off. |
| `DETAIL_QUALITY` | `2` | Enables `TAA`, sets `WATER_MAT_QUALITY = 2`. `SKY_EFFECT_REFLECTION`, `ENTITY_TAA_NOISY_CLOUD_FIX`, `DO_MORE_FOLIAGE_WAVING` are **off** (require `>= 3`). |
| `WATER_REFLECT_QUALITY` | `2` | Ray-marched SSR (`30` steps, `6` refinements). |
| `WATER_MAT_QUALITY` | `2` | Depth alpha, foam, noise color **on**; `DoRefraction` (`>= 3`) **off**. |
| `BLOCK_REFLECT_QUALITY` | `3` | Enables `LIGHT_HIGHLIGHT` (except `GBUFFERS_WATER`/`TEXTURED`/`BASIC`) and `PBR_REFLECTIONS`. |
| `REFLECTION_RES` | `0.5` | `colortex1` and `colortex7` sized `0.5 x 0.5` on Iris >= 1.7. |
| `RAIN_PUDDLES` | `0` | Off (so water has **no** rain ripple normal map in Reimagined!). |
| `WATERCOLOR_MODE` | `3` | Biome-tinted with `g = max(g, 0.39)`. |
| `BRIGHT_CAVE_WATER` | **on** | `common.glsl:69`. |
| `WATERCOLOR_R/G/B`, `UNDERWATERCOLOR_R/G/B` | `100` | `*_CHANGED` **off**. |
| `WATER_ALPHA_MULT`, `WATER_FOG_MULT`, `WATER_FOAM_I` | `100` | Default. |
| `WATER_REFRACTION_INTENSITY` | `2.0` | Only used for `UNDERWATER_DISTORTION` at `WATER_MAT_QUALITY == 2`. |
| `WATER_BUMPINESS` | `1.25` | `WATER_BUMPINESS_M = 1.25 * 0.8 = 1.0` (Unbound only). |
| `WATER_BUMP_SMALL/MED/BIG` | `0.75 / 1.70 / 2.00` | Unbound only. |
| `WATER_SPEED_MULT` / `WATER_SIZE_MULT` | `1.10` / `100` | `rawWind = frameTimeCounter * 0.0198`. |
| `ANISOTROPIC_FILTER` | `0` | Off. |
| `CLOUD_QUALITY` | `2` | `VL_CLOUDS_ACTIVE` **on**. |
| `CLOUD_ALT1` / `CLOUD_ALT2` | `192` / `288` | `DOUBLE_REIM_CLOUDS` **off**. |
| `CLOUD_SPEED_MULT`, `CLOUD_R/G/B` | `100` | Uses `syncedTime`. |
| `CLOUD_SHADOWS` | **off** | Commented out at `common.glsl:102`. |
| `CLOUD_CLOSED_AREA_CHECK` | **on** | `common.glsl:103`. |
| `CLOUD_UNBOUND_AMOUNT/SIZE_MULT/RAIN_ADD` | `1.00 / 100 / 0.40` | Unbound only. |
| `AURORA_CONDITION` | `3` | Full moon (`moonPhase == 0`) AND snowy biome (`inSnowy`). |
| `NIGHT_NEBULAE` | `-1` | Off. |
| `NIGHT_STAR_AMOUNT` | `2` | Threshold `0.7`. |
| `RAINBOWS` | `1` | After rain (`inRainy`). |
| `SUN_MOON_HORIZON`, `SUN_MOON_DURING_RAIN` | **on** | `common.glsl:96-97`. |
| `RAIN_STYLE` / `SPECIAL_BIOME_WEATHER` | `1` / **on** | `common.glsl:93-94`. |
| `WEATHER_TEX_OPACITY` | `100` | `rainTexOpacity = 0.25`, `snowTexOpacity = 0.5`. |
| `BORDER_FOG`, `ATMOSPHERIC_FOG`, `CAVE_FOG`, `BLOOM_FOG` | **on** | `BLOOM_FOG_COMPOSITE1` **on** (`WORLD_BLUR == 0`). |
| `ATM_FOG_MULT / DISTANCE / ALTITUDE` | `0.95 / 100 / 63` | `common.glsl:125-127`. |
| `LIGHTSHAFT_QUALI_DEFINE` / `LIGHTSHAFT_QUALI` | `2` | `LIGHTSHAFTS_ACTIVE` **on**. |
| `LIGHTSHAFT_BEHAVIOUR` | `1` | Scene-aware (`vlFactor` in top-right pixel of `colortex5.a`). |
| `LIGHTSHAFT_DAY/NIGHT/RAIN_I` | `100` | Default. |
| `LIGHTSHAFT_SUNSET_SATURATION` | `0.25` | `common.glsl:135`. |
| `LIGHTSHAFT_SMOKE` | **off** | Commented out at `common.glsl:133`. |
| `SPECIAL_PALE_GARDEN_LIGHTSHAFTS` | **on** | `common.glsl:134`. |
| `BLOOM_ENABLED` / `BLOOM_STRENGTH` | `1` / `0.12` | `common.glsl:137-138`. |
| `TM_EXPOSURE` / `TM_CONTRAST` | `1.00` / `1.05` | `common.glsl:267-268`. |
| `T_SATURATION` / `T_VIBRANCE` | `1.00` / `1.00` | `common.glsl:269-270`. |
| `TM_DARK_DESATURATION` / `TM_WHITE_PATH` | `0.25` / `1.00` | `common.glsl:271-272`. |
| `COLORGRADING`, `LIGHT_COLOR_MULTS`, `ATM_COLOR_MULTS` | **off** | `common.glsl:273, 287-288`. |
| `MOON_PHASE_INF_LIGHT`, `*_ATMOSPHERE` | **off** | `common.glsl:255-256`. |
| `MOON_PHASE_INF_REFLECTION` | **on** | `FULL = 1.00`, `PARTIAL = 0.85`, `DARK = 0.60`. |
| `IMAGE_SHARPENING` | `5` | `final.glsl`. |
| `VIGNETTE_R` | **on** | `final.glsl`. |
| `UNDERWATER_DISTORTION` | **on** | `final.glsl`. |
| `DISTANT_LIGHT_BOKEH` | **on** | `deferred1.glsl` + `terrainIPBR`. |
| `LENSFLARE_MODE` / `LENSFLARE_I` | `0` (off) / `1.00` | `common.glsl:145-146`. |
| `MOTION_BLUR_EFFECT` / `WORLD_BLUR` / `CHROMA_ABERRATION` | `-1 / 0 / 0` | All off. |
| `TAA_MODE / SMOOTHING / JITTER / MOVEMENT_IMPROVEMENT_FILTER` | `1 / 3 / 1 / 1` | `TAA` **on**. |
| `FXAA_DEFINE / STRENGTH / TAA_INTERACTION` | `1 / 75 / 10` | `composite7` enabled. |
| `WAVING_FOLIAGE/LEAVES/LAVA/LILY_PAD/WATER_VERTEX/RAIN` | **on** | `NO_WAVING_INDOORS` **on**, `WAVING_SPEED = 1.0`, `WAVING_I = 1.0`, `WAVING_I_RAIN_MULT = 100`. |
| `DIRECTIONAL_SHADING`, `GLOWING_ENTITY_FIX`, `FLICKERING_FIX` | **on** | `common.glsl:350, 355-356`. |
| `PIXELATED_SHADOWS/BLOCKLIGHT/AO`, `SNOWY_WORLD`, `WORLD_OUTLINE`, `DARK_OUTLINE` | **off** | `common.glsl:240-264`. |
| `SELECT_OUTLINE` | `1` | `GLASS_OPACITY = 0.25`. |

---

## 0.2 Pipeline Pass Order, Buffers, & Textures

Active `world0` pass chain (`composite2` does **not** exist in `world0/`):
1. `shadow` (2048×2048, `DRAWBUFFERS:01`)
2. `gbuffers_skybasic` (`0`) -> `gbuffers_skytextured` (`0`) -> `gbuffers_terrain` (`064`) -> `gbuffers_entities` (`0364`) -> `gbuffers_block` (`0364`) -> `gbuffers_basic` (`06`) -> `gbuffers_textured` (`063`) -> `gbuffers_hand` (`064`)
3. `deferred1` (`054`, `colortex0MipmapEnabled = true`)
4. `gbuffers_clouds` (discarded unless `CLOUD_STYLE_DEFINE == 50`) -> `gbuffers_water` (`03`) -> `gbuffers_weather` (`04`)
5. `composite` (`71`, half-res PBR SSR + temporal accumulation)
6. `composite1` (`05`, PBR reflection blend, rainbow, volumetric light, `pow(2.2)`, bloom fog multiply)
7. `composite3` (`0`, pass-through copy when `WORLD_BLUR == 0`)
8. `composite4` (`3`, `colortex0MipmapEnabled = true`, 7-tile bloom pyramid)
9. `composite5` (`3`, bloom fog divide, bloom mix, `DoCompTonemap`, `DoBSLColorSaturation`)
10. `composite6` (`32`, `colortex3MipmapEnabled = true`, TAA)
11. `composite7` (`3`, FXAA 3.11)
12. `final` (`0`, underwater distortion, sharpening, vignette, dither)

Color attachments (`lib/pipelineSettings.glsl`, `shaders.properties:118-119, 143-144, 225-227`):

| Buffer | Format | Clear | Size | Contents |
|---|---|---|---|---|
| `colortex0` | `R11F_G11F_B10F` | `true` | `1×1` | Main scene color (gamma-like until `composite1`, then linear HDR) |
| `colortex1` | `RGB8_SNORM` | `false` | `0.5×0.5` | Previous-frame world `normalM` for reflection reprojection |
| `colortex2` | `RGB16F` | `false` | `1×1` | Previous-frame TAA history (sRGB post-tonemap) |
| `colortex3` | `RGBA8` | `true` | `1×1` | `1 - translucentMult` (gbuffers) -> bloom atlas (`composite4`) -> LDR final (`composite5-7`) |
| `colortex4` (`gaux1`) | `RGBA8_SNORM` | `false` | `1×1` | `rgb`: world `normalM`; `a`: `sqrt(fresnelM * color.a)` (`blend.gbuffers_water.colortex4=off`) |
| `colortex5` (`gaux2`) | `RGBA8` | `false` | `1×1` | `rgb`: `sqrt(waterRefColor) * 0.5`; `a`: `cloudLinearDepth` (top-right pixel: `vlFactor`) |
| `colortex6` (`gaux3`) | `RGB8` | `true` | `1×1` | `r`: `smoothnessD`; `g`: `materialMask` (`k / 255`); `b`: `skyLightFactor` (packed w/ `chunkFade` on Iris) |
| `colortex7` (`gaux4`) | `RGBA16F` | `false` | `0.5×0.5` | Temporal PBR reflection `rgb` & `linearZ1` `a` |
| `colortex8` | `RGBA16F` | `true` | `1×1` | Unused when `WSR == -1` |

Shadow buffers use Iris defaults (`shadowHardwareFiltering = true` on `shadowtex0`/`shadowtex1`; note `shadowtex0` is declared `sampler2D` in `composite1` and `sampler2DShadow` elsewhere; `shadowcolor0`/`shadowcolor1` default `RGBA8`).

**Custom textures** (`shaders.properties:225-227`):
- `noisetex` -> `shaders/lib/textures/noise.png` (`128×128`, 8-bit RGB, `blur: true, clamp: false`, `sha256: c810be7b1154640e...`, `noiseTextureResolution = 128`).
  - `R`: uniform-like `[0..255]`, mean `127.26`, std `73.64` (177 unique) — `Noise3D` / Unbound clouds / rough reflection jitter.
  - `G`: smooth `[30..253]`, mean `144.14`, std `36.30` (152 unique) — water noise tint, underwater lightshaft noise, Unbound foam/moon craters.
  - `B`: `[0..255]`, mean `127.50`, std `73.90` (256 unique, blue-noise-like) — screen-space dither (`deferred1/composite/composite1/composite5/final`), aurora.
- `texture.deferred.colortex3` & `texture.gbuffers.gaux4` -> `shaders/lib/textures/cloud-water.png` (`256×256`, 8-bit RGBA, `blur: true, clamp: false`, `sha256: 49174f769c70f0d1...`).
  - `R`: `[55..208]`, mean `127.48`, std `29.50` — Unbound water normal X.
  - `G`: `[51..203]`, mean `127.52`, std `29.19` — Unbound water normal Y.
  - `B`: **strictly binary `{0, 255}`** (2 unique), mean `61.28` (`24.03%` fill) — Reimagined cloud mask (bilinearly interpolated via `GetRoundedCloudCoord`).
  - `A`: `[2..101]`, mean `38.10`, std `16.94` — Unbound water parallax height.

---

## 0.3 Shared Helper Functions (`lib/util/commonFunctions.glsl`, `dither.glsl`)

```glsl
min1(x) = min(x, 1.0);   max0(x) = max(x, 0.0);   clamp01(x) = clamp(x, 0.0, 1.0);
pow2(x) = x * x;         pow3(x) = x * x * x;
pow1_5(x) = x - x * pow2(1.0 - x);          // approx x^1.5
sqrt1(x)  = x * (2.0 - x);                  // 1 - (1-x)^2
sqrt2(x)  = 1.0 - pow(1.0 - x, 4.0);
sqrt3(x)  = 1.0 - pow(1.0 - x, 8.0);
sqrt4(x)  = 1.0 - pow(1.0 - x, 16.0);
smoothstep1(x) = x * x * (3.0 - 2.0 * x);
GetLuminance(c) = dot(c, vec3(0.299, 0.587, 0.114));
DoLuminanceCorrection(c) = c / GetLuminance(c);
GetHorizonFactor(XdotU) = { // SUN_MOON_HORIZON defined
    float h = clamp((XdotU + 0.1) * 10.0, 0.0, 1.0);
    h *= h;
    return h * h * (3.0 - 2.0 * h);
}
Noise3D(p) = {
    p.z = fract(p.z) * 128.0;
    float iz = floor(p.z), fz = fract(p.z);
    float a = texture2DLod(noisetex, p.xy + vec2(23.0, 29.0) * iz / 128.0, 0.0).r;
    float b = texture2DLod(noisetex, p.xy + vec2(23.0, 29.0) * (iz + 1.0) / 128.0, 0.0).r;
    return mix(a, b, fz);
}
Bayer2(c) = fract(1.5 * fract(0.5 * floor(c.y)) + 0.5 * floor(c.x));
Bayer2^(k+1)(c) = 0.25 * Bayer2^k(0.5 * c) + Bayer2(c); // up to Bayer256
GetLinearDepth(d) = (2.0 * near) / (far + near - d * (far - near)); // in [near/far .. 1]
```

**Dithering summary (TAA on, `frameMod = mod(float(frameCounter), 3600.0)`):**
- `gbuffers_skybasic`: `Bayer8(gl_FragCoord.xy)` (no temporal jitter).
- `gbuffers_terrain` / `gbuffers_water`: `fract(Bayer64(gl_FragCoord.xy) + goldenRatio * frameMod)`.
- `deferred1` / `composite` / `composite1` / `composite5`: `fract(texture2DLod(noisetex, gl_FragCoord.xy / 128.0, 0.0).b + goldenRatio * frameMod)`.
- `final`: `texture2DLod(noisetex, texCoord * view / 128.0, 0.0).b` (no temporal jitter).
- Shadows / Reimagined clouds IGN: `fract(fract(52.9829189 * fract(0.06711056 * x + 0.00583715 * y)) + goldenRatio * frameMod)`. (No temporal jitter in `gbuffers_entities`/`hand`/`textured`.)

---

## 1. Globals, Pipeline Flags, & Time Blending

### 1.1 Pipeline Constants
- `sunPathRotation = 0.0` (Reimagined) / `-40.0` (Unbound) (`common.glsl:442, 445`).
- `shadowMapResolution = 2048` (`common.glsl:477`).
- `shadowDistance = 192.0` (`common.glsl:19`).
- `shadowMapBias = 1.0 - 25.6 / 192.0 = 13.0 / 15.0 = 0.8666666667` (`common.glsl:680`).
- `shadowDistanceRenderMul = 1.0`, `entityShadowDistanceMul = 0.125`, `shadowHardwareFiltering = true` (`pipelineSettings.glsl:26-28`).
- `noiseTextureResolution = 128` (`pipelineSettings.glsl:24`).
- `ambientOcclusionLevel = 1.0`, `drynessHalflife = 300.0`, `wetnessHalflife = 300.0` (`pipelineSettings.glsl:30-33`).
- `shaders.properties:75-82, 146-147`: `oldHandLight = false`, `oldLighting = false`, `separateAo = true`, `underwaterOverlay = false`, `vignette = false`, `beacon.beam.depth = true`, `rain.depth = false`, `particles.ordering = mixed`, `supportsColorCorrection = true`, `breaksAnisotropy = true`.
- Alpha tests (`shaders.properties:85-92`): `GREATER 0.0001` for `weather, skytextured, skybasic, water, beaconbeam, spidereyes, clouds`; `GREATER 0.004` for `damagedblock`.
- Constants (`common.glsl:697-700, 773`): `pi = 3.14159265359`, `goldenRatio = 1.61803398875`, `oceanAltitude = 61.9`, `OSIEBCA = 1.0 / 255.0`.
- `renderDistance = far`.
- `vsBrightness = clamp(screenBrightness, 0.0, 1.0)`.
- `nightVision = (screenBrightness > 1.0) ? 1.0 : nightVision_uniform`.
- `modifiedWorldDay = int(mod(worldDay, 100) + 5.0)`, `syncedTime = (worldTime + modifiedWorldDay * 24000) * 0.05`.
- `cloudHeightM = isnan(cloudHeight) ? 192.0 : cloudHeight`; `cloudAlt1i = int(192 + (cloudHeightM - 192.0))`; `cloudAlt2i = int(288 + (cloudHeightM - 192.0))`.

### 1.2 Custom Uniforms (`shaders.properties:236-268`)
- `framemod2/4/8/600 = frameCounter % {2, 4, 8, 600}`.
- `isEyeInCave = if(isEyeInWater == 0, 1.0 - smooth(202, if(eyeAltitude < 5.0, eyeBrightness.y / 240.0, 1.0), 6, 12), 0.0)`.
- `inDry / inRainy / inSnowy = smooth({101,102,103}, if(in(biome_precipitation, {0,1,2}), 1, 0), 20, 10)`.
- `frameTimeSmooth = smooth(5, frameTime, 5, 5)`.
- `eyeBrightnessM = smooth(4, eyeBrightness.y / 240.0, 5, 5)`.
- `eyeBrightnessM2 = smooth(4, if(eyeBrightness.y > 239.0, 1, 0), 2, 2)`.
- `rainFactor = smooth(1, rainStrength, 3, 3)` (in seconds, exponential halflife; `rainFactor2 = rainFactor * rainFactor`, `invRainFactor = 1.0 - rainFactor`).
- `inPaleGarden = smooth(54, if(in(biome, BIOME_PALE_GARDEN), 1, 0), 15, 15)`.
- `maxBlindnessDarkness = max(blindness, darknessFactor)`.

### 1.3 `sunAngle` -> `timeAngle` & Time Blending (`common.glsl:663-687`, `commonFunctions.glsl:6-18`)
When `SHADOW_QUALITY != -1` (default `2`), `timeAngle` is remapped from `sunAngle`:
```glsl
float tAmin = fract(sunAngle - 0.033333333);
float tAlin = (tAmin < 0.433333333)
    ? tAmin * 1.15384615385
    : tAmin * 0.882352941176 + 0.117647058824;
float hA    = (tAlin > 0.5) ? 1.0 : 0.0;
float tAfrc = fract(tAlin * 2.0);
float tAfrs = tAfrc * tAfrc * (3.0 - 2.0 * tAfrc);
float tAmix = (hA < 0.5) ? 0.3 : -0.1;
float timeAngle = (tAfrc * (1.0 - tAmix) + tAfrs * tAmix + hA) * 0.5;
```
*(When `SHADOW_QUALITY == -1`: `timeAngle = worldTime / 24000.0`.)*

```glsl
float noonFactor     = sqrt(max(sin(timeAngle * 6.28318530718), 0.0));
float nightFactor    = max(sin(timeAngle * -6.28318530718), 0.0);
float invNightFactor = 1.0 - nightFactor;
float invNoonFactor  = 1.0 - noonFactor;
float invNoonFactor2 = invNoonFactor * invNoonFactor;
```

**Sun vector & basis (view space, computed in vertex shader):**
```glsl
upVec    = normalize(gbufferModelView[1].xyz);
eastVec  = normalize(gbufferModelView[0].xyz);
northVec = normalize(gbufferModelView[2].xyz); // actually +Z (South) in Minecraft; named northVec in pack
// GetSunVector():
vec2 sunRotationData = vec2(cos(sunPathRotation * 0.01745329251994),
                           -sin(sunPathRotation * 0.01745329251994));
// Reimagined (0°): (1.0, 0.0).  Unbound (-40°): (0.76604444, 0.64278761).
float ang = fract(timeAngle - 0.25);
ang = (ang + (cos(ang * 3.14159265358979) * -0.5 + 0.5 - ang) / 3.0) * 6.28318530717959;
sunVec = normalize((gbufferModelView * vec4(vec3(-sin(ang), cos(ang) * sunRotationData) * 2000.0, 1.0)).xyz);
// lightVec (in fragment shader):
lightVec = sunVec * ((timeAngle < 0.5325 || timeAngle > 0.9675) ? 1.0 : -1.0);
```

**Sun elevation factors (fragment shader):**
```glsl
float SdotU          = dot(sunVec, upVec);
float sunFactor      = (SdotU < 0.0)
    ? clamp(SdotU + 0.375,   0.0, 0.75)   / 0.75
    : clamp(SdotU + 0.03125, 0.0, 0.0625) / 0.0625;
float sunVisibility  = clamp(SdotU + 0.0625, 0.0, 0.125) / 0.125;
float sunVisibility2 = sunVisibility * sunVisibility;
float shadowTimeVar1 = abs(sunVisibility - 0.5) * 2.0;
float shadowTimeVar2 = shadowTimeVar1 * shadowTimeVar1;
float shadowTime     = shadowTimeVar2 * shadowTimeVar2; // = (2*|sunVisibility - 0.5|)^4
```
Note: `vlTime = min(abs(SdotU) - 0.05, 0.15) / 0.15` (used in `composite1` only; note unclamped negative when `|SdotU| < 0.05`, later clamped via `max(volumetricLight, 0.0)`).

Reference samples (`sunPathRotation = 0°`):

| `sunAngle` | `timeAngle` | `noonFactor` | `nightFactor` | `SdotU` | `sunFactor` | `sunVis` | `sunVis2` | `shadowTime` |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `0.0000` | `0.9681` | `0.0000` | `0.1988` | `+0.0058` | `0.5923` | `0.5461` | `0.2983` | `0.0001` |
| `0.0333` | `1.0000` | `0.0000` | `0.0000` | `+0.2152` | `1.0000` | `1.0000` | `1.0000` | `1.0000` |
| `0.0833` | `0.0459` | `0.5334` | `0.0000` | `+0.4864` | `1.0000` | `1.0000` | `1.0000` | `1.0000` |
| `0.1250` | `0.0913` | `0.7368` | `0.0000` | `+0.7024` | `1.0000` | `1.0000` | `1.0000` | `1.0000` |
| `0.2500` | `0.2500` | `1.0000` | `0.0000` | `+1.0000` | `1.0000` | `1.0000` | `1.0000` | `1.0000` |
| `0.4667` | `0.5000` | `0.0000` | `0.0000` | `+0.2152` | `1.0000` | `1.0000` | `1.0000` | `1.0000` |
| `0.5000` | `0.5319` | `0.0000` | `0.1988` | `+0.0058` | `0.5923` | `0.5461` | `0.2983` | `0.0001` |
| `0.7500` | `0.7500` | `0.0000` | `1.0000` | `-1.0000` | `0.0000` | `0.0000` | `0.0000` | `1.0000` |

*(At Unbound `sunPathRotation = -40°`, `SdotU` at `sunAngle = 0.25` is `cos(-40°) = 0.766044`.)*

---

## 2. Colors (All Gamma-Like Space; `skyColor`/`fogColor` = Vanilla Uniforms)

### 2.1 `lightColor` & `ambientColor` (`lib/colors/lightAndAmbientColors.glsl`)
*Note: stage-dependent constants! `gbuffers`/`composite` vs `deferred1` vs `composite1` differ.*

```glsl
// Clear noon
noonClearLightColor = vec3(0.65, 0.55, 0.375) * 2.05; // = (1.3325, 1.1275, 0.76875)  [non-COMPOSITE1]
noonClearLightColor = vec3(0.4, 0.75, 1.3);           //                              [COMPOSITE1 (VL)]
noonClearAmbientColor = pow(skyColor, vec3(0.75)) * 0.85;

// Clear sunrise/sunset (both use the same formula via invNoonFactor)
sunsetClearLightColor = pow(vec3(0.64, 0.45, 0.3),  vec3(1.5 + invNoonFactor)) * 5.0; // [non-COMPOSITE1]
sunsetClearLightColor = pow(vec3(0.62, 0.39, 0.24), vec3(1.5 + invNoonFactor)) * 6.8; // [COMPOSITE1 (VL)]
sunsetClearAmbientColor = noonClearAmbientColor * vec3(1.21, 0.92, 0.76) * 0.95;

// Clear night
nightClearLightColor = 0.9 * vec3(0.15, 0.14, 0.20) * (0.4 + vsBrightness * 0.4); // [gbuffers & composite]
nightClearLightColor = 0.9 * vec3(0.11, 0.14, 0.20);                              // [DEFERRED1 (clouds)] = (0.099, 0.126, 0.180)
nightClearLightColor = vec3(0.08, 0.12, 0.23);                                    // [COMPOSITE1 (VL)]
nightClearAmbientColor = 0.9 * vec3(0.09, 0.12, 0.17) * (1.55 + vsBrightness * 0.77);

// Rain (SPECIAL_BIOME_WEATHER on, RAIN_STYLE == 1, SUN_MOON_DURING_RAIN on)
vec3 drlcSnowM = inSnowy * vec3(-0.06, 0.0, 0.04);
vec3 drlcDryM  = inDry   * vec3(0.01, -0.035, -0.06);
vec3 dayRainLightColor   = vec3(0.21, 0.16, 0.13) * 0.85 // (0.1785, 0.136, 0.1105)
                         + noonFactor * vec3(0.0, 0.02, 0.06) + drlcSnowM + drlcDryM;
vec3 dayRainAmbientColor = vec3(0.2, 0.2, 0.25) * (1.8 + 0.5 * vsBrightness);
vec3 nightRainLightColor   = vec3(0.03, 0.035, 0.05) * (0.5 + 0.5 * vsBrightness);
vec3 nightRainAmbientColor = vec3(0.16, 0.20, 0.3)   * (0.75 + 0.6 * vsBrightness);
float rainShadowVisReduce  = 0.2 * inSnowy + 0.2 * inDry;

// Blend
float noonFactorDM = noonFactor;              // [non-COMPOSITE1]; noonFactor * noonFactor [COMPOSITE1]
vec3 dayLightColor     = mix(sunsetClearLightColor, noonClearLightColor, noonFactorDM);
vec3 dayAmbientColor   = mix(sunsetClearAmbientColor, noonClearAmbientColor, noonFactorDM);
vec3 clearLightColor   = mix(nightClearLightColor, dayLightColor, sunVisibility2);
vec3 clearAmbientColor = mix(nightClearAmbientColor, dayAmbientColor, sunVisibility2);
vec3 rainLightColor    = mix(nightRainLightColor, dayRainLightColor * (1.0 - rainShadowVisReduce), sunVisibility2) * 2.5;
vec3 rainAmbientColor  = mix(nightRainAmbientColor, dayRainAmbientColor * (1.0 + rainShadowVisReduce), sunVisibility2);
vec3 lightColor        = mix(clearLightColor, rainLightColor, rainFactor);
vec3 ambientColor      = mix(clearAmbientColor, rainAmbientColor, rainFactor);
```
`LIGHT_COLOR_MULTS` and `ATM_COLOR_MULTS` are **off** by default (no multipliers). `MOON_PHASE_INF_LIGHT` and `MOON_PHASE_INF_ATMOSPHERE` are **off**; only `MOON_PHASE_INF_REFLECTION` is **on** (`moonPhaseInfluence` applied as `pow2(moonPhaseInfluence)` to `highlightColor` only).

### 2.2 Sky Palette (`lib/colors/skyColors.glsl`)
```glsl
vec3 skyColorSqrt = sqrt(skyColor);
float invRainStrength2 = pow2(1.0 - rainStrength);
vec3 skyColorM  = mix(max(skyColorSqrt, vec3(0.63, 0.67, 0.73)), skyColorSqrt, invRainStrength2);
vec3 skyColorM2 = mix(max(skyColor, sunFactor * vec3(0.265, 0.295, 0.35)), skyColor, invRainStrength2);

// SPECIAL_BIOME_WEATHER on, RAIN_STYLE == 1 (nmscRainM = ndscRainM = 0)
vec3 nmscSnowM = inSnowy * vec3(-0.1,  0.3,  0.6),   nmscDryM = inDry * vec3(-0.1,  -0.2,  -0.3);
vec3 ndscSnowM = inSnowy * vec3(-0.25, -0.01, 0.25), ndscDryM = inDry * vec3(-0.05, -0.09, -0.1);
vec3 nuscWeatherM = vec3( 0.1,  0.0,  0.1);
vec3 nmscWeatherM = vec3(-0.1, -0.4, -0.6)  + vec3(0.0, 0.06, 0.12) * noonFactor;
vec3 ndscWeatherM = vec3(-0.15,-0.3, -0.42) + vec3(0.0, 0.02, 0.08) * noonFactor;

vec3 noonUpSkyColor     = pow(skyColorM, vec3(2.9)) * (vec3(0.85, 0.92, 0.81) + rainFactor * nuscWeatherM);
vec3 noonMiddleSkyColor = pow(skyColorM, vec3(1.5)) * (vec3(1.3) + rainFactor * (nmscWeatherM + nmscSnowM + nmscDryM))
                        + noonUpSkyColor * 0.65;
vec3 noonDownSkyColor   = skyColorM * (vec3(0.9) + rainFactor * (ndscWeatherM + ndscSnowM + ndscDryM))
                        + noonUpSkyColor * 0.25;

vec3 sunsetUpSkyColor     = skyColorM2 * (vec3(0.72, 0.522, 0.47) + vec3(0.1, 0.2, 0.35) * rainFactor2);
vec3 sunsetMiddleSkyColor = skyColorM2 * (vec3(1.8,  1.3,   1.2)  + vec3(0.15, 0.25, -0.05) * rainFactor2);
vec3 sunsetDownSkyColorP  = vec3(1.45, 0.86, 0.5) - vec3(0.8, 0.3, 0.0) * rainFactor;
vec3 sunsetDownSkyColor   = sunsetDownSkyColorP * 0.5 + 0.25 * sunsetMiddleSkyColor;

vec3 dayUpSkyColor     = mix(noonUpSkyColor,     sunsetUpSkyColor,     invNoonFactor2);
vec3 dayMiddleSkyColor = mix(noonMiddleSkyColor, sunsetMiddleSkyColor, invNoonFactor2);
vec3 dayDownSkyColor   = mix(noonDownSkyColor,   sunsetDownSkyColor,   invNoonFactor2);

vec3 nightColFactor      = 0.9 * vec3(0.07, 0.14, 0.24) * (1.0 - 0.5 * rainFactor) + skyColor;
vec3 nightUpSkyColor     = pow(nightColFactor, vec3(0.90)) * 0.45;
vec3 nightMiddleSkyColor = sqrt(nightUpSkyColor) * 0.65;
vec3 nightDownSkyColor   = nightMiddleSkyColor * vec3(0.82, 0.82, 0.88);
```

### 2.3 Blocklight, Cave Fog, Water Color, Highlight Color
- **Blocklight** (`lib/colors/blocklightColors.glsl:1`, stored in squared-energy units): `blocklightCol = vec3(0.1775, 0.104, 0.077)`.
- **Cave fog** (`common.glsl:714-718`): `caveFogColor = vec3(0.13, 0.13, 0.15) * (0.7 + 0.3 * vsBrightness)`.
- **Underwater fog color** (`common.glsl:723-733`, `WATERCOLOR_MODE == 3`, `UNDERWATERCOLOR_CHANGED` off):
  ```glsl
  waterFogColor = pow(fogColor, vec3(0.33, 0.21, 0.26)) * (0.2 + 0.1 * vsBrightness);
  ```
- **Water surface color** (`translucents/water.glsl:1-31`, `MC >= 1.13`, `WATERCOLOR_MODE == 3`):
  ```glsl
  vec3 glColorM = vec3(glColor.r, max(glColor.g, 0.39), glColor.b);
  translucentMult.rgb = normalize(sqrt2(glColor.rgb)); // uses UN-clamped glColor.rgb!
  translucentMult.g *= 0.88;
  glColorM = sqrt1(glColorM) * vec3(1.0, 0.85, 0.8);
  // Reimagined (WATER_STYLE == 1):
  vec3 colorPM = pow2(colorP.rgb); // colorP = raw texture2D(tex, texCoord)
  color.rgb = colorPM * glColorM;
  // Unbound (WATER_STYLE == 3):
  vec3 colorPM = vec3(0.25);
  color.rgb = 0.375 * glColorM;
  ```
- **Specular highlight color** (`mainLighting.glsl:35`):
  ```glsl
  vec3 highlightColor = normalize(pow(lightColor, vec3(0.37))) * (0.3 + 1.5 * sunVisibility2) * (1.0 - 0.85 * rainFactor);
  ```
- **Moon phase influence** (`lib/colors/moonPhaseInfluence.glsl`):
  - Reimagined (`SUN_MOON_STYLE == 1`):
    ```glsl
    float f = abs(moonPhase - 4.0) * 0.25;
    float p = (f < 0.5) ? mix(0.60, 0.85, smoothstep(0.0, 0.5, f))
                        : mix(0.85, 1.00, smoothstep(0.5, 1.0, f));
    float moonPhaseInfluence = mix(1.0, p, 1.0 - sunVisibility2);
    ```
  - Unbound (`SUN_MOON_STYLE == 2`): `mix(1.0, (moonPhase == 0) ? 1.00 : (moonPhase != 4) ? 0.85 : 0.60, 1.0 - sunVisibility2)`.
- **Cloud colors** (`lib/colors/cloudColors.glsl` + `mainClouds.glsl:85-87`):
  ```glsl
  vec3 cloudRainColor    = mix(nightMiddleSkyColor, dayMiddleSkyColor, sunFactor);
  vec3 cloudAmbientColor = mix(ambientColor * (sunVisibility2 * (0.55 + 0.17 * noonFactor) + 0.35),
                               cloudRainColor * 0.5, rainFactor);
  // Reimagined ONLY (mainClouds.glsl:86):
  cloudAmbientColor *= 1.0 - 0.25 * rainFactor;
  vec3 cloudLightColor   = mix(lightColor * 1.3, cloudRainColor * 0.45, noonFactor * rainFactor);
  ```

---

## 3. Sky, Sun/Moon, & Stars

### 3.1 `GetSky(VdotU, VdotS, dither, doGlare, doGround)` (`lib/atmospherics/sky.glsl:12-104`)
```glsl
float nightFactorSqrt2 = sqrt2(nightFactor);
float nightFactorM     = sqrt2(nightFactorSqrt2) * 0.4;
float VdotSM1 = pow2(max(VdotS, 0.0));
float VdotSM2 = pow2(VdotSM1);                 // max(VdotS,0)^4
float VdotSM3 = pow2(pow2(max(-VdotS, 0.0)));  // max(-VdotS,0)^4
float VdotSML = (sunVisibility > 0.5) ? VdotS : -VdotS;
float VdotUmax0  = max(VdotU, 0.0);
float VdotUmax0M = 1.0 - pow2(VdotUmax0);

vec3 upColor     = mix(nightUpSkyColor * (1.5 - 0.5 * nightFactorSqrt2 + nightFactorM * VdotSM3 * 1.5),
                       dayUpSkyColor, sunFactor);
vec3 middleColor = mix(nightMiddleSkyColor * (3.0 - 2.0 * nightFactorSqrt2),
                       dayMiddleSkyColor * (1.0 + VdotSM2 * 0.3), sunFactor);
vec3 downColor   = mix(nightDownSkyColor, dayDownSkyColor, (sunFactor + sunVisibility) * 0.5);

// 1. Zenith-to-horizon gradient
float VdotUM1 = pow2(1.0 - VdotUmax0);
      VdotUM1 = pow(VdotUM1, 1.0 - VdotSM2 * 0.4);
      VdotUM1 = mix(VdotUM1, 1.0, rainFactor2 * 0.15);
vec3 finalSky = mix(upColor, middleColor, VdotUM1);

// 2. Horizon sunrise/sunset blush-peach glow
float VdotUM2 = pow2(1.0 - abs(VdotU));
      VdotUM2 = smoothstep1(VdotUM2);
      VdotUM2 *= (0.7 - nightFactorM + VdotSM1 * (0.3 + nightFactorM)) * invNoonFactor * sunFactor;
finalSky = mix(finalSky, sunsetDownSkyColorP * (1.0 + VdotSM1 * 0.3), VdotUM2 * invRainFactor);

// 3. Horizon chromatic scattering into downColor (R lags, G faster, B fastest -> subtle warm/pink horizon band)
float VdotUM3 = smoothstep1(min(max0(-VdotU + 0.08) / 0.35, 1.0));
vec3 scatteredGroundMixer = vec3(VdotUM3 * VdotUM3, sqrt1(VdotUM3), sqrt3(VdotUM3));
     scatteredGroundMixer = mix(vec3(VdotUM3), scatteredGroundMixer, 0.75 - 0.5 * rainFactor);
finalSky = mix(finalSky, downColor, scatteredGroundMixer);

// 4. Lower hemisphere darkening
if (doGround)
    finalSky *= smoothstep1(pow2(1.0 + min(VdotU, 0.0)));

// 5. Underwater tint
if (isEyeInWater == 1)
    finalSky = mix(finalSky * 3.0, waterFogColor, VdotUmax0M);

// 6. Sun/Moon Mie-like glare (SUN_MOON_DURING_RAIN on, RAIN_STYLE == 1)
if (doGlare && VdotSML > 0.0) {
    float glareScatter = 3.0 * (2.0 - clamp01(VdotS * 1000.0)); // 3.0 sun, 6.0 moon
    float VdotSM4 = pow(abs(VdotS), glareScatter);
    const float visfactor = 0.075;
    float glare = (visfactor / (1.0 - (1.0 - visfactor) * VdotSM4) - visfactor) * 0.7;
    glare *= 1.0 - 0.6 * rainFactor;

    vec3 glareColor = mix(vec3(0.38, 0.4, 0.5) * 0.3,
                          vec3(1.5, 0.7, 0.3) + vec3(0.0, 0.5, 0.5) * noonFactor,
                          sunVisibility);
    glareColor += (isEyeInWater * sunVisibility) * vec3(7.0);
    glareColor  = mix(glareColor, vec3(GetLuminance(glareColor)), 0.5 * rainFactor);

    finalSky += glareColor * glare * shadowTime;
}

// 7. Cave fog + dither
finalSky = mix(finalSky, caveFogColor, GetCaveFactor() * VdotUmax0M);
finalSky += (dither - 0.5) / 128.0;
```
Call sites: `gbuffers_skybasic` & `DoBorderFog` pass `(doGlare = true, doGround = false)`; `reimaginedClouds`/`unboundClouds` pass `(isEyeInWater == 0, false)`; `reflectionBackground` passes `(isEyeInWater == 0, true)`.

`gbuffers_skybasic` is **not** TAA-jittered (`gl_Position = ftransform()`). It discards vanilla stars when `glColor.r == glColor.g == glColor.b && 0.0 < r < 0.51`, and multiplies the final output by `1.0 - maxBlindnessDarkness`.

### 3.2 Sun & Moon (no `GetSunMoon` helper — inline in `gbuffers_skytextured` / `gbuffers_skybasic`)

- **Reimagined (`SUN_MOON_STYLE == 1`):** `gbuffers_skybasic` draws no disc. Vanilla square sun/moon quads run through `gbuffers_skytextured.glsl` (unjittered, vanilla blend state):
  - `color = texture2D(tex, texCoord); color.rgb *= glColor.rgb;`
  - **Sun** (`renderStage == MC_RENDER_STAGE_SUN`):
    ```glsl
    color.rgb = vec3(pow(dot(color.rgb, color.rgb) * 0.45, 6.0 - 5.0 * rainFactor));
    color.rgb *= mix(vec3(1.1, 0.55, 0.0), vec3(0.35), rainFactor * 0.75) * 4.5;
    color.rgb *= 0.25 + 0.75 * sunVisibility2 + 0.5 * noonFactor;
    ```
    *(Pure white core `(1,1,1)` at clear noon: `1.35^6 * (4.95, 2.475, 0) * 1.5 = (44.947, 22.473, 0.0)`.)*
  - **Moon** (`renderStage == MC_RENDER_STAGE_MOON`): `color.rgb *= smoothstep1(min1(length(color.rgb))) * 1.3;`
  - **Both:** `color.rgb *= GetHorizonFactor(VdotU) * (1.0 - 0.75 * GetCaveFactor());`
  - **Underwater:** `if (isEyeInWater == 1) color.rgb *= 0.25;`
  - **Rain alpha (`SUN_MOON_DURING_RAIN` on):** `color.a *= 1.0 - 0.8 * rainFactor;`
  - **Custom skybox (neither sun nor moon):** `color.rgb *= color.rgb * smoothstep1(sqrt1(max0(VdotU)));`

- **Unbound (`SUN_MOON_STYLE == 2`):** `gbuffers_skytextured` executes `discard` for sun/moon. `gbuffers_skybasic.glsl:97-166` draws procedural round discs inline when `absVdotS = abs(VdotS) > 0.9975`:
  - `sunMoonMixer = sqrt1(400.0 * (absVdotS - 0.9975)) * (1.0 - 0.4 * rainFactor2);`
  - **Sun (`VdotS > 0`):** `m = pow2(sunMoonMixer) * GetHorizonFactor(SdotU) * (1.0 - 0.65 * GetCaveFactor()); color.rgb = mix(color.rgb, vec3(22.5, 12.5, 7.5), m);`
  - **Moon (`VdotS <= 0`):** `m = max0(sunMoonMixer - 0.25) * 1.33333 * GetHorizonFactor(-SdotU);`
    - `sc = GetStarCoord(viewPos.xyz, 1.0) * 0.5 + 0.617;`
    - `moonNoise = max0(tex(noisetex, sc).g + 0.7*tex(sc*2.5).g + 0.5*tex(sc*5.0).g - 0.75) * 1.7;`
    - `moonColor = vec3(0.38, 0.4, 0.5) * (1.2 - (0.2 + 0.2 * sqrt1(nightFactor)) * moonNoise);`
    - If `moonPhase == 0`: `moonColor *= 4.0;` else `moonColor *= (moonPhase == 4) ? 10.0 : 8.5;`, `offset = (moonPhase == 4) ? 0.0 : (moonPhase > 4 ? -0.0055 : 0.0055);`, recompute `rawSunVec2` with `timeAngle - (0.25 + offset)`, `m *= pow2(1.0 - min1(pow(abs(dot(nViewPos, normalize(rawSunVec2))), 750.0) * 2.45));`
    - `m *= 1.0 - 0.5 * GetCaveFactor(); color.rgb = mix(color.rgb, moonColor, m);`

### 3.3 Stars (`lib/atmospherics/stars.glsl`, `NIGHT_STAR_AMOUNT == 2`)
```glsl
vec3 wpos = normalize((gbufferModelViewInverse * vec4(viewPos * 1000.0, 1.0)).xyz);
vec2 sc = (wpos / (wpos.y + length(wpos.xz) * 0.5)).xz;
sc.x += 0.006 * syncedTime;
sc = floor(sc * 0.2 * 1024.0) / 1024.0;
// Return 0 if VdotU < 0
float hash(vec2 p) = fract(sin(dot(p, vec2(12.9898, 4.1414))) * 43758.54953);
float s = max0(hash(sc) * hash(sc + 0.1) * hash(sc + 0.23) - 0.7);
s = s * s * min1(VdotU * 3.0) * max0(1.0 - pow(abs(VdotS) * 1.002, 100.0))
  * invRainFactor * pow2(pow2(invNoonFactor2)) * (1.0 - 0.5 * sunVisibility);
return 40.0 * s * vec3(0.38, 0.4, 0.5); // added in gbuffers_skybasic
```

### 3.4 Aurora Borealis (`lib/atmospherics/auroraBorealis.glsl`, `AURORA_STYLE == 1`, `AURORA_CONDITION == 3`)
Added in `deferred1` for `z0 >= 1.0` (and `+ 0.1 * auroraBorealis` to clouds). Active only when `visibility > 0`, where:
`visibility = (sqrt1(clamp01(VdotU * 1.5 - 0.225)) - sunVisibility - rainFactor - maxBlindnessDarkness) * (1.0 - VdotU * 0.9) - float(moonPhase); visibility *= inSnowy;`
`25` samples (`sampleCountP = 30`), `current = pow2((i + dither + 5.0) / 30.0)`, `planePos = floor((wpos.xz / wpos.y) * (0.8 + current) * 11.0 + cameraPosition.xz * 0.0075 + vec2(syncedTime * 0.04, 0.0)) * 0.0007` (Unbound `STYLE == 2` omits `floor` and samples `noisetex.r` × `b(3x + t)` × `b(5x - t)` with final `* 1.8`). Reimagined: `n = pow(1 - 2|tex(noisetex, planePos).b - 0.5|, 16) * pow1_5(tex(noisetex, planePos * 100.0 + frameTimeCounter * 0.001).b)`, accumulates `n * (1 - current) * mix((7.0, 2.2, 12.0), (6.0, 16.0, 12.0), (1 - current)^4)`, multiplied by `1.3 * visibility / 25.0`.

---

## 4. Clouds (`deferred1`, only when `z0 > 0.56`)

Common setup (`mainClouds.glsl`):
- Single layer (`DOUBLE_REIM_CLOUDS` off) at `cloudAltitude = cloudAlt1i = 192`.
- `distanceThreshold = 4000.0` (blocks XZ).
- `lViewPosM = (lViewPos < renderDistance * 1.5) ? lViewPos - 1.0 : 1e9`.
- `skyMult0 = pow2(skyFade * 3.333333 - 2.333333)` (used only when `skyFade >= 0.7`).
- Precision wrap (Iris >= 1.8): `modFactorM = int(256.0 / 0.07) = 3657` (Reimagined) or `int(1.0 / 0.00012) = 8333` (Unbound); `cameraPos.xz = (cameraPositionInt.xz % modFactorM) + cameraPositionBestFract.xz`.
- Composited in `deferred1`: `color = mix(color, vec4(clouds.rgb, 0.0), clouds.a);` (note alpha goes to `0.0` where clouds cover, which attenuates `colortex4.a`!).

### 4.1 Reimagined Clouds (`reimaginedClouds.glsl` + `cloudCoord.glsl`, `CLOUD_QUALITY == 2`)
- **Geometry:**
  - `cloudAltitude = 192`, `cloudStretch = 4.2`, `cloudTallness = 8.4` (`lowerPlane = 187.8`, `higherPlane = 196.2`).
  - `cloudNarrowness = 0.07` -> **1 cloud-map texel (cell) = `1 / 0.07 = 14.285714` blocks**; full 256×256 tile repeats every `256 / 0.07 = 3657.143` blocks.
  - `cloudRoundness = 0.125`.
- **UV & Sampling:**
  ```glsl
  vec3 ModifyTracePos(vec3 tracePos, int cloudAltitude) {
      tracePos.z -= syncedTime;             // wind = syncedTime (CLOUD_SPEED_MULT == 100)
      tracePos.x += cloudAltitude * 64.0;   // +12288.0 at alt 192
      tracePos.xz *= 0.07;
      return tracePos;
  }
  vec2 GetRoundedCloudCoord(vec2 pos, float r) { // r = 0.125
      vec2 coord = pos.yx + 0.5;
      vec2 s = sign(coord);
      coord = abs(coord) + 1.0;
      vec2 i, f = modf(coord, i);
      f = smoothstep(0.5 - r, 0.5 + r, f);  // [0.375, 0.625]
      return (i + f - 0.5) * s / 256.0;
  }
  ```
  *(Note the `pos.yx` transpose and `abs + 1.0`! Samples `cloud-water.png` `.b` via bilinear `texture2D(colortex3, coord).b`.)*
- **Solid Occupancy Threshold:**
  ```glsl
  float t = clamp(abs(cloudAltitude - tracePos.y) / 4.2, 0.001, 0.999);
  t = pow(t, 8.0);
  bool hit = (noise > t * 0.5 + 0.25); // 0.25 at center, 0.75 at top/bottom planes
  ```
- **Ray March:**
  - Intersect horizontal slab `[187.8, 196.2]`: `d0 = (187.8 - cam.y) / dir.y`, `d1 = (196.2 - cam.y) / dir.y`, `minD = max(min(d0, d1), 0.0)`, `maxD = max(d0, d1)`. Abort if `maxD < 0.0`.
  - `planeDif = maxD - minD`.
  - `sampleCount = max(int(planeDif) / 8, 12)` (`CLOUD_QUALITY == 2`, `DEFERRED1`). *(In reflections/quality 1: `max(int(planeDif) / 16, 6)`; quality 3: `max(int(planeDif), 12)`.)*
  - `stepMult = planeDif / sampleCount`, `traceAdd = nPlayerPos * stepMult`.
  - `tracePos = cameraPos + minD * nPlayerPos + traceAdd * dither; tracePos.y -= traceAdd.y;`
  - Loop `i = 0..sampleCount-1`: `tracePos += traceAdd;`. Break if `lTracePosXZ > 4000.0`. If `lTracePos > lViewPosM`: skip if `skyFade < 0.7`, else `cloudMult = skyMult0`.
  - Stops on **first hit** (`break`), storing `cloudLinearDepth = sqrt(lTracePos / renderDistance)`.
- **Shadow-map-on-cloud check (`SHADOW_QUALITY > -1`):**
  - If `lTracePos < shadowDistance * 0.9166667` (`176.0`), project `tracePos - cameraPos` via `GetShadowPos` (same `distortFactor`, `z * 0.2`, `* 0.5 + 0.5`). If inside unit disc and `shadow2D(shadowtex0, pos).z == 0.0`: if `eyeBrightness.y != 240`, `continue` (`CLOUD_CLOSED_AREA_CHECK`), else `lightMult = 0.25`.
- **Face/Height Shading & 2-Tap Self-Shadow (`CLOUD_QUALITY == 2`, `DEFERRED1`):**
  ```glsl
  float cs = pow(max0(1.0 - (higherPlaneAltitude - tracePos.y) / 8.4), 0.8); // 0 bottom -> 1 top
  float VdotSM1 = max0(sunVisibility > 0.5 ? VdotS : -VdotS);
  float csM = 1.0 - pow2(cs); // (1 - cs outside DEFERRED1)
  float ign = InterleavedGradientNoiseForClouds();
  vec3 cLightAdd = normalize(ViewToPlayer(lightVec * 1e9)) * 0.08 * shadowTime;
  vec3 cPos = tracePosM + (1.0 + ign) * cLightAdd;
  float light = 2.0 - Get2DCloudSample(cPos.xz) * csM;
  cPos += ign * cLightAdd;
  light -= Get2DCloudSample(cPos.xz) * csM;
  float cloudShading = (VdotSM1 * shadowTime * 0.25 + 0.5 * cs + 0.08) * light * lightMult;
  ```
  *(Note: there is no explicit face normal; vertical sides inherit their height `cs` + the 2-tap `cLightAdd` shadow!)*
- **Color & Distance Fade:**
  ```glsl
  vec3 colorSample = cloudAmbientColor * 0.95 * (1.0 - 0.35 * cloudShading)
                   + cloudLightColor * (0.1 + cloudShading);
  vec3 cloudSkyColor = GetSky(VdotU, VdotS, dither, isEyeInWater == 0, false);
  float distRatio = (4000.0 - lTracePosXZ) / 4000.0;
  float cloudFogFactor = pow2(clamp01(distRatio)) * 0.75;
  float skyMult1 = 1.0 - 0.2 * (1.0 - skyFade) * max(sunVisibility2, nightFactor);
  float skyMult2 = 1.0 - 0.33333 * skyFade;
  colorSample = mix(cloudSkyColor, colorSample * skyMult1, cloudFogFactor * skyMult2);
  colorSample *= pow2(1.0 - maxBlindnessDarkness);

  volumetricClouds.rgb = colorSample + auroraBorealis * 0.1;
  volumetricClouds.a   = sqrt(clamp(distRatio, 0.0, 0.75) * 1.33333) * cloudMult;
  ```
- **Terrain cloud shadows (`lib/lighting/cloudShadows.glsl`):** **OFF by default** (`CLOUD_SHADOWS` commented out). When enabled, projects along `eastVec`/`northVec` via `dist / tan(acos(dot))` to `cloudAlt1i`, calls `GetRoundedCloudCoord(..., 0.35)` (soft radius `0.35`), fades by `clamp(dist * 0.1, 0, 1) * sqrt3(1 - |EdotL|)`, returns `1.0 - 0.85 * cloudSample`.

### 4.2 Unbound Clouds Differences (`unboundClouds.glsl`, `CLOUD_QUALITY == 2`)
- `cloudStretch = 16.0`, `cloudTallness = 32.0` (`[176, 208]`). (`11.0` in reflections/quality 1, `18.0` quality 3.)
- `cloudNarrowness = 0.00012` (`0.00006` at quality 1).
- `stepMult = 32.0` (`16.0` at quality 1/3, `64.0` outside `DEFERRED1`), `sampleCount = int(planeDif / stepMult + dither + 1)`.
- **Noise:** 4-octave `Noise3D` (`persistence = 0.5`, lacunarity `3.0`, `noiseMult = 1.14`, `* 1.2` outside `DEFERRED1`), `wind = 0.0006 * syncedTime` (halved each octave):
  `noise = pow2(noise / total) * noiseMult * (0.8 + 0.1 * clamp01(-cloudPlayerPos.y / 32.0) + 0.40 * rainFactor) - (pow(clamp(|192 - y| / 16.0, 0.001, 0.999), 8.0) * 0.2 + 0.25);`
- **Accumulation (multi-hit, breaks at `a > 0.9` -> `1.0`, `cloudLinearDepth` written when `a > 0.5`):**
  - `opacityFactor = min1(cloudNoise * 8.0)`.
  - `VdotSM1M = VdotSM1 * invRainFactor`; `VdotSM2 = pow2(VdotSM1) * abs(sunVisibility - 0.5) * 2.0`; `VdotSM3 = VdotSM2 * (2.5 + rainFactor) + 1.5 * rainFactor`; `VdotSM4 = pow(VdotSM1M, 100.0) * sunVisibility`.
  - `cs = (1.0 - (higher - y) / 32.0) * (1.0 + 0.2 * VdotSM3 * (1.0 - opacityFactor) + VdotSM4)`.
  - `colorSample = cloudAmbientColor * (0.4 + 0.6 * cs) + cloudLightColor * cs;` (without Reimagined's `1 - 0.25 * rainFactor` multiplier!).
  - `cloudFogFactor = pow2(pow1_5(clamp01(distRatio))) * 0.72 * skyMult2`; `cloudDistanceFactor = clamp(distRatio, 0.0, 0.8) * 1.25`.
  - `volumetricClouds.rgb = mix(volumetricClouds.rgb, colorSample, 1.0 - min1(volumetricClouds.a));`
  - `volumetricClouds.a += opacityFactor * pow(cloudDistanceFactor, 0.5 + 10.0 * pow(abs(VdotSM1M), 90.0)) * cloudMult;`
  - *(Note: `unboundClouds.glsl:162` writes `if (shadowLength < lTracePos)` — inverted `<` vs Reimagined's `>` — for `CLOUD_CLOSED_AREA_CHECK`, and has no `lightMult = 0.25` shadow darkening.)*

---

## 5. Fog & Atmospheric Scattering

Applied via `DoFog` (`lib/atmospherics/fog/mainFog.glsl`) in exact order:
1. `DoCaveFog`
2. `DoAtmosphericFog` (when `isReflection == true`, `lViewPosAtm = lViewPos * (0.2 + 0.8 * sqrt1(max0(1.0 - lBlockPos / lViewPos)))`)
3. `DoBorderFog` with `lPos = max(length(playerPos.xz), abs(playerPos.y))`
4. `isEyeInWater == 1` -> `DoWaterFog`; `== 2` -> `DoLavaFog`; `== 3` -> `DoPowderSnowFog`
5. `blindness > 1e-5` -> `DoBlindnessFog`; `darknessFactor > 1e-5` -> `DoDarknessFog`

All fog functions mix `color` (4-component `vec4`) toward `vec4(fogColorM, 0.0)`.

### 5.1 Cave Fog (`caveFactor.glsl`, `mainFog.glsl:69-77`)
```glsl
float GetCaveFactor() = clamp(1.0 - cameraPosition.y / 61.9, 0.0, 1.0 - eyeBrightnessM);
float fog = GetCaveFactor() * (0.9 - 0.9 * exp(-lViewPos * 0.015));
```

### 5.2 `DoAtmosphericFog` (`mainFog.glsl:79-189`, `ATM_FOG_MULT = 0.95`, `DISTANCE = 100`, `ALTITUDE = 63`)
```glsl
float GetAtmFogAltitudeFactor(float alt) {
    return pow2(1.0 - clamp(alt - 63.1, 0.0, 60.0) / 60.0);
}
vec3 GetAtmFogColor(float altRaw, float VdotS) {
    float nightMult = 2.5 - 0.625 * max(pow(altRaw, 4.0), rainFactor);
    float blend = pow(invNightFactor, 4.0 - VdotS - 2.5 * sunVisibility2);
    return mix(nightUpSkyColor * (nightMult * (1.0 - blend)),
               dayDownSkyColor * (0.9 + 0.3 * noonFactor),
               blend);
}

float renDisFactor = min1(192.0 / renderDistance);
float fog = 1.0 - exp(-pow(lViewPos * (0.001 - 0.0007 * rainFactor), 2.0 - rainFactor2) * lViewPos * renDisFactor);
fog *= 0.95 - 0.1 - 0.15 * invRainFactor; // 0.70 clear -> 0.85 rain

float altRaw = GetAtmFogAltitudeFactor(playerPos.y + cameraPosition.y);
float altFac = (altRaw * 0.9 + 0.1) * (1.0 - 0.75 * GetAtmFogAltitudeFactor(cameraPosition.y) * invRainFactor);

// SPECIAL_BIOME_WEATHER on, RAIN_STYLE == 1:
if (isEyeInWater == 0) {
    float bf = max(inSnowy, inDry);
    float ff = (4.0 + 2.0 * inDry) * (0.5 + 0.5 * sunVisibility);
    float fogIntense = pow2(1.0 - exp(-lViewPos * ff / 100.0));
    fog = mix(fog, fogIntense / altFac, 0.8 * rainFactor * bf);
}
fog *= (0.2 + 0.8 * sqrt2(eyeBrightnessM)) * (1.0 - GetCaveFactor()) * altFac;
fog = clamp01(fog);
```
**Extra sky haze in `deferred1.glsl:320-332`:** after clouds, if `isEyeInWater == 0`:
`color = mix(color, vec4(GetAtmFogColor(altRaw, VdotS), 0.0), 0.5 * rainFactor * max(inSnowy, inDry) * sqrt1(skyFade));`

### 5.3 `DoBorderFog` (`mainFog.glsl:16-67`)
```glsl
float fog = 1.0 - exp(-3.0 * pow(lPos / renderDistance, 16.0));
// Iris IRIS_FEATURE_FADE_VARIABLE (in GBUFFERS_WATER & DEFERRED1):
float chunkFadeM = mix(1.0, chunkFade, pow2(clamp01(lPos * 0.015)));
fog = mix(1.0, fog, chunkFadeM);
fog = clamp01(fog);
vec3 fogColorM = GetSky(VdotU, VdotS, dither, true, false);
color = mix(color, vec4(fogColorM, 0.0), fog);
skyFade = fog; // (or fog * (1.0 - isEyeInWater) in GBUFFERS_WATER)
```

### 5.4 `GetWaterFog` & Other Fogs (`waterFog.glsl`, `mainFog.glsl:193-241`)
- **Water (`LIGHTSHAFT_QUALI > 0 && SHADOW_QUALITY > -1`):** `GetWaterFog(d) = 1.0 - exp(-pow2(d / 48.0));` *(Without lightshafts: `1 - exp(-d / 32.0)`.)*
- **Lava:** `fog = clamp01(1.0 - exp(-(d * 3.0 - gl_Fog.start) * gl_Fog.scale))`, color `fogColor * 5.0`.
- **Powder snow:** `fog = clamp01(1.0 - exp(-d * d))`, color `fogColor`.
- **Blindness:** `color *= exp(-pow2(d * 0.3 * blindness))`.
- **Darkness:** `color *= exp(-pow(d * 0.075 * darknessFactor, 4.0))`.

### 5.5 `GetBloomFog` (`lib/atmospherics/fog/bloomFog.glsl`)
Multiplied in `composite1` **after** `pow(color, 2.2)` and **before** `composite4` bloom; divided back out in `composite5` **before** mixing bloom!
```glsl
float bf = pow(1.0 - exp(-lViewPos * (0.02 + 0.04 * float(isEyeInWater == 1))), 4.0);
float mult = (isEyeInWater != 1)
    ? (rainFactor2 * 8.0 + 3.0 * (1.0 - sunFactor)) * eyeBrightnessM + GetCaveFactor() * 14.0
    : 14.0;
mult *= 0.12 * 8.33333; // = 0.9999996
return 1.0 + bf * mult;
```

### 5.6 `GetVolumetricLight` (`lib/atmospherics/volumetricLight.glsl`, `composite1`, `LIGHTSHAFT_QUALI == 2`, `BEHAVIOUR == 1`)
Added **in linear space** after `pow(color, 2.2)`. Uses `composite1`'s `lightColor` (section 2.1, `noonFactorDM = noonFactor^2`).
- `vlSceneIntensity = (isEyeInWater != 1) ? vlFactor : 1.0`; blended toward `1.0` by `inDry * rainFactor` (`vlColor *= 1 + 0.6 * inDry * rainFactor`).
- **Night (`sunVisibility < 0.5`):** `vlSceneIntensity = 0.0`; `vlMult *= mix(0.3 + 0.4 * rainFactor2 + 0.5 * max0(far - lViewPos1) / far, 1.0, inPaleGarden)`; `vlColor = normalize(pow(vlColor, vec3(1.0 - max0(1.0 - 1.5 * nightFactor) + rainFactor))) * (0.0766 + 0.0766 * vsBrightness)`.
- **Day (`sunVisibility >= 0.5`):** `vlColorReducer = 1.0 / sqrt(vlColor)`.
- **Pale garden:** `vlSceneIntensity = mix(vlSceneIntensity, 1.0, inPaleGarden)`; `vlMult *= 1.0 + 3.0 * inPaleGarden * (1.0 - sunVisibility)`.
- **Directional & time envelope:**
  ```glsl
  float rainyNight = (1.0 - sunVisibility) * rainFactor;
  float VdotLM = max0((VdotL + 1.0) * 0.5);
  float VdotUM = pow(smoothstep1(mix(pow2(1.0 - max0(VdotU)), 1.0, 0.5 * vlSceneIntensity)),
                     min(lViewPos1 / far, 1.0) * (3.0 - 2.0 * vlSceneIntensity));
  float vlTime = min(abs(SdotU) - 0.05, 0.15) / 0.15;
  vlMult *= (1.0 - maxBlindnessDarkness) * mix(VdotUM * VdotLM, 1.0, 0.4 * rainyNight) * vlTime
          * mix(invNoonFactor2 * 0.875 + 0.125, 1.0, max(vlSceneIntensity, rainFactor2));
  ```
- **Ray march:**
  - `sampleCount = (vlSceneIntensity < 0.5) ? 10 : 20;` *(Quality 2, TAA on.)*
  - `addition = 1.0`; `viewFactor = 1.0 - 0.7 * pow2(dot(nViewPos.xy, nViewPos.xy))`.
  - `maxDist = mix(max(far, 96.0) * 0.55, 80.0, vlSceneIntensity) * viewFactor`.
  - `distMult = maxDist / (sampleCount + 1.0)`; `maxCurrentDist = min(depth1, maxDist)` where `depth = 2*near*far / (far+near - (2*z-1)*(far-near))`. *(With `chunkFade`, `depth1 = mix(depth1, far, pow(1 - chunkFadeM, 4))`.)*
  - Step `i = 0..sampleCount-1`: `currentDist = (i + dither) * distMult + 1.0`. Reconstruct world `playerPos` via `GetDistX(d) = far*(d-near)/(d*(far-near))`.
  - `sampleMult = mix(currentDist / maxDist * 3.0, (isEyeInWater != 1 ? 1.0 : 0.85), max(rainFactor, vlSceneIntensity)) / sampleCount`; if `currentDist < 5.0`, multiply by `smoothstep1(currentDist / 5.0)`.
  - Inside distorted shadow disc (`length(pos.xy * 2 - 1) < 1`): `shadowSample = clamp((texelFetch(shadowtex0, ivec2(pos.xy * res), 0).x - pos.z) * 65536.0, 0.0, 1.0)`.
    - If `shadowSample == 0.0` and `shadow2D(shadowtex1, pos.xyz).z == 1.0`: `vlSample = pow2(texture2D(shadowcolor1, pos.xy).rgb * 4.0) * vlColorReducer; shadowSample = 1.0;` (colored glass/water caustic shafts!).
    - Else if `isEyeInWater == 1 && translucentMult == vec3(1.0)`: `vlSample = vec3(0.0)`.
    - If `shadowSample > 0` and `translucentMult != vec3(1.0) && currentDist > depth0`: tints by `mix(1.0, tinter, clamp01(61.9 - cameraPosition.y))` where `tinter = pow(translucentMult * 2.8, vec3(sunVisibility * 3.0 * clamp01(playerPos.y * 0.03)))` underwater, else `0.1 + 0.9 * pow(translucentMult * 1.7, 4.0)`.
  - If `currentDist > depth0`: `vlSample *= translucentMult`.
  - Accumulate `volumetricLight += vec4(vlSample, shadowSample) * sampleMult`.
- **Final color shaping:**
  ```glsl
  vlColor = pow(vlColor, vec3(0.5 + (0.5 + 0.25 * sunVisibility) * invNoonFactor * invRainFactor + 0.3 * rainFactor));
  vlColor *= 1.0 - (0.3 + 0.3 * noonFactor) * rainFactor - 0.5 * rainyNight
           + sunVisibility * pow2(invNoonFactor) * invRainFactor;
  volumetricLight = max(volumetricLight * vec4(vlColor * vlMult, 1.0), vec4(0.0));
  ```
- **Scene-aware `vlFactor` update (top-right pixel `w + h - x - y < 1.5`, every `int(0.06666 / frameTimeSmooth + 0.5)` frames):** samples 5×5 grid in shadow map UV `[0.3 + 0.4 * {0.25..4.25}/5] × [0.3 + 0.4 * {0.45..4.45}/5]`; averages `max0(shadowcolor1.a - 0.25) / 0.05` where `shadowtex0 < 0.55 && a > 0`. If `>= 4` of 5 sky probes at `(0.1..0.9, 0.9)` have `depthtex0 == 1.0`, forces `salsCheck = 0, reduce = 3` (else `reduce = 2`). If `salsCheck > 6.0`, `vlFactor += 1/255`, else `vlFactor -= reduce/255`, clamped `[0, 1]`.

### 5.7 Underwater Post-Multiply in `composite1.glsl:262-270` (before `pow(2.2)`)
```glsl
if (isEyeInWater == 1) {
    if (z0 == 1.0) color.rgb = waterFogColor;
    vec3 underwaterMult = vec3(0.80, 0.87, 0.97);
    color.rgb *= underwaterMult * 0.85;           // (0.68, 0.7395, 0.8245)
    volumetricEffect.rgb *= pow2(underwaterMult * 0.71); // (0.3226, 0.3816, 0.4743)
}
```
*(In `composite1`, `GetRainbow` is also added before underwater multiply when `RAINBOWS == 1 && wetness > 0.333 && inRainy > 0 && SdotU > 0.1`.)*

---

## 6. Terrain, Foliage, SSS, Shadows, AO, & Lightmap

### 6.1 Lightmap Coordinate (`commonFunctions.glsl:2-5`)
```glsl
vec2 lmCoord = clamp(((gl_TextureMatrix[1] * gl_MultiTexCoord1).xy - 0.03125) * 1.06667, 0.0, 1.0);
```
`x` = blocklight `[0, 1]`, `y` = skylight `[0, 1]`. `glColor.a` = vanilla AO (via `separateAo = true`; clamped to `1.0` if `< 0.1` in `gbuffers_terrain.vsh`).

### 6.2 Waving Vertices (`lib/materials/materialMethods/wavingBlocks.glsl`, all enabled)
`worldPos = playerPos + cameraPosition`. `indoorMask = clamp(lmCoord.y - 0.87, 0.0, 0.1)`.
- `GetWave(pos, speed)` (`speed = 170.0`, `wind = frameTimeCounter * 170.0`):
  `mag = sin(wind * 0.0027 + pos.x + pos.y) * 0.04 + 0.04`; `d0 = sin(wind * 0.0127)`, `d1 = sin(wind * 0.0089)`, `d2 = sin(wind * 0.0114)`;
  `wave = mag * vec3(sin(wind*0.0224 + d1 + d2 + x - z + y), sin(wind*0.0015 + d2 + d0 + x), sin(wind*0.0063 + d0 + d1 - x + z + y))`.
- **Foliage** (`10005` grounded when `v < midV || fract(y + 0.21) > 0.26`; `10021` upper always): `worldPos.y *= 0.5`; `playerPos += vec3(wave.x * 3.0, 0.0, wave.z * 8.0) * indoorMask`.
- **Leaves (`10009`, mult `1.0`) & Vines (`10013`, mult `0.75`):** `worldPos *= (0.75, 0.375, 0.75)`; `playerPos += wave * (4.0, 3.0, 8.0) * (1.0 - inSnowy) * indoorMask * mult`.
- **Water (`32000`, when `fract(y + 0.005) > 0.06`) & Lily Pad (`10489`):** `t = frameTimeCounter * 6.0`; `p = worldPos.xz * 14.0`; `w = (sin(0.7*t - 0.14*p.y + 0.07*p.x) + sin(0.5*t - 0.10*p.y + 0.05*p.x)) * indoorMask`; `playerPos.y += w * 0.125 - 0.05`. In `gbuffers_water` with `WATER_STYLE == 1`: `normal = mix(normal, tangent, w * 0.01)`.
- **Lava (`10068`, when `fract(y + 0.005) > 0.06`):** `t = frameTimeCounter * 3.0`, `p = worldPos.xz * 14.0`, `w = sin(0.7*t - 0.14*p.y + 0.07*p.x) + sin(0.5*t - 0.05*p.y + 0.10*p.x)`, `playerPos.y += w * 0.0125`; `glColorRaw.rgb = min(glColorRaw.rgb, vec3(0.9))`.

*(Note: `gbuffers_terrain.vsh` exports un-waved `vertexPos` for fragment `playerPos`, while `gl_Position` uses waved `position` + `TAAJitter(gl_Position.xy, gl_Position.w)`.)*

### 6.3 Key Terrain IPBR Materials (`RP_MODE == 1`, `terrainIPBR.glsl`)
Default: `subsurfaceMode = 0`, `smoothnessG = 0`, `smoothnessD = 0`, `highlightMult = 1`, `emission = 0`, `shadowMult = vec3(1)`. `GENERATED_NORMALS` and `COATED_TEXTURES` are **off**.

- **Grounded/Upper Waving Foliage (`10005`, `10021`):** `subsurfaceMode = 1, noSmoothLighting = true, noDirectionalShading = true`; `DoFoliageColorTweaks`:
  `shadowMult *= 1.0 + 0.004 * noonFactor * max(80.0 - lViewPos, 0.0);`
  `color.rgb *= 0.97 - 0.2 * signMidCoordPos.x;`
- **Non-waving Foliage (`10017`):** `subsurfaceMode = 1, noSmoothLighting = true, noDirectionalShading = true` (no `DoFoliageColorTweaks`).
- **Leaves (`10009`):** `subsurfaceMode = 2`, `materialMask = 253 / 255`.
  `f = min1(pow2(color.g - 0.15 * (color.r + color.b)) * 2.5);` `smoothnessG = f * 0.4;` `highlightMult = (f * 4.0 + 2.0) * (1.0 - pow(clamp01(1.0 + dot(normalM, nViewPos)), 4.0));`
  **Leaf skylight shadow clamp (`SHADOW_QUALITY < 3`):** `shadowMult = vec3(sqrt1(max0(max(lmCoordM.y, min1(lmCoordM.x * 2.0)) - 0.95) * 20.0));`
- **Vine (`10013`):** `subsurfaceMode = 3, centerShadowBias = true, noSmoothLighting = true`, `smoothnessG = color.g * 0.5`, `highlightMult = color.g * 4.0 + 2.0`.
- **Grass Block (`10132`):** if `glColor.b < 0.98`: `smoothnessG = pow2(color.g)` (`smoothnessD = 0`); else Dirt.
- **Dirt (`10128`):** `smoothnessG = color.r * 0.1 + 0.1`.
- **Stone / Gravel (`10080`, `10724`):** `smoothnessG = smoothnessD = min1(pow(color.g, 4.0) * 2.0)` (gravel also calls `smoothnessD *= max0(lmCoord.y - 0.95) * 20.0`).
- **Cobblestone (`10152`):** `smoothnessD = dot(c, c) * 0.17`, `smoothnessG = max(smoothnessD, 0.3 * c.g * float(c.g > c.b * 1.5))`.
- **Sand (`10232`):** `smoothnessG = smoothnessD = min1(pow(c.g, 16.0) * 2.0)`, `highlightMult = 2.0`, `DoBrightBlockTweaks(c, 0.5)`: `f = mix(0.75, 1.0, pow(c.r, 4.0)); shadowMult = vec3(f); highlightMult /= f;`, plus `smoothnessD *= max0(lmCoord.y - 0.95) * 20.0`.
- **Snow (`10952` etc.):** `smoothnessG = smoothnessD = (1.0 - pow(c.g, 64.0) * 0.3) * 0.4`, `highlightMult = 2.0`, `DoBrightBlockTweaks(c, 0.5)`.
- **Oak Wood (`10160`):** bark `smoothnessG = smoothnessD = min1(pow(c.g, 4.0) * 2.5)`; planks (`10156`) `pow2(dot(c, c)) * 0.105`.
- **Alpha discard:** `if (color.a <= 0.00001) discard;` (`gbuffers_terrain.glsl:162`).

**Other `materialMask` assignments:** `gbuffers_entities` & `gbuffers_hand` default `254 / 255` (no SSAO, no TAA, entity reflection; IPBR materials add `+100/255`); `gbuffers_textured` `254 / 255` (some particles `251 / 255`, no SSAO).

### 6.4 Shadow Pass (`program/shadow.glsl`, `2048×2048`)
- Vertex:
  - `PERPENDICULAR_TWEAKS` (Reimagined): `if (mat == 10005 || mat == 10017) && texCoord.y < midCoord.y`: `position.xyz += (gl_NormalMatrix * gl_Normal) * 0.35`.
  - Water (`32000`): `position.y += 0.015 * max0(length(position.xyz) - 50.0)`.
  - Projection distortion:
    ```glsl
    gl_Position = shadowProjection * shadowModelView * position;
    float d = length(gl_Position.xy);
    float distortFactor = d * shadowMapBias + (1.0 - shadowMapBias); // bias = 0.8666666667
    gl_Position.xy /= distortFactor;
    gl_Position.z *= 0.2;
    ```
- Fragment (`DRAWBUFFERS:01`; `shadowcolor0` stored **10× lower** so caustics can exceed `1.0`):
  - **Default translucent (`DoNaturalShadowCalculation`):** `c1.rgb *= glColor.rgb; c1.rgb = mix(vec3(1.0), c1.rgb, pow(c1.a, (1.0 - c1.a) * 0.5) * 1.05) * (1.0 - pow(c1.a, 64.0)) * 0.1; c2.rgb = normalize(c1.rgb) * 0.5;`
  - **Water (`32000`):** `positionYM += 3.5`.
    - Reimagined caustics (`WATER_CAUSTIC_STYLE == 1`): `c1.rgb = c1.rgb * pow2(GetLuminance(c1.rgb)) * 1.2;`
    - Unbound caustics (`3`): `wind = vec2(0.0, frameTimeCounter * 0.0385)`, `p1 = worldPos.xz * 0.08 + wind`, `p2 = worldPos.xz * 0.06 - wind`, `offset = 0.001`, `caustic = 14.0 * (dot(gaux4(p1+dx).rg - gaux4(p1-dx).rg, 1) + dot(gaux4(p2+dy).rg - gaux4(p2-dy).rg, 1))`, `c1.rgb = vec3(clamp01(caustic * 0.8 + 0.35) * 0.65 + 0.35);`
    - Both: `c1.rgb = pow(c1.rgb * glColor.rgb * vec3(0.6, 0.8, 1.1), vec3(0.75)) * 0.5;`
    - Underwater lightshaft mask (`c2.rgb`): `w = vec2(syncedTime * 0.01, 0.0)`, `wn = noisetex(worldPos.xz * 0.012 - w).g + noisetex(worldPos.xz * 0.05 + w).g`, `fac = max(2.5 - 0.025 * length(position.xz), 0.8333) * 1.3`, `wn = pow(wn * 0.5, fac) * fac * 1.3`, `c2.rgb = normalize(sqrt1(glColor.rgb)) * vec3(0.24, 0.22, 0.26) * wn * (1.0 + sunVisibility - rainFactor)`.
  - **Ice (`32004`):** `c1.rgb = pow(c1.rgb, 4.0);` then same mix as natural with `* 0.14`; `c2.rgb = normalize(pow(c1.rgb, 0.25)) * 0.5`.
  - **Glass (`32008/32012/32016`):** `if (c1.a > 0.5) c1 = vec4(0,0,0,1); else c1 = vec4(vec3(0.075), c1.a); c2.rgb = vec3(0.3); positionYM = 0.0;`.
  - **Scene-aware height alpha:** `c2.a = 0.25 + max0(positionYM * 0.05);` (set `positionYM = 0.0` for glass/stained glass/tinted glass).

### 6.5 Shadow Sampling (`lib/lighting/shadowSampling.glsl` & `mainLighting.glsl`)
- **NdotLM (`SIDE_SHADOWING` on):**
  - `subsurfaceMode != 0` (terrain): `NdotLM = 1.0`.
  - `gbuffers_textured`: `NdotLM = 1.0`.
  - Otherwise: `NdotLM = max0(NdotL + 0.4) * 0.714`.
  - For `gbuffers_block` (`ENTITY_SHADOW <= 1`): `lightColorM = mix(lightColorM * 0.75, ambientColorM, 0.5 * pow(1.0 - NdotLM, 4.0)); NdotLM = NdotLM * 0.75 + 0.25;`.
- **Distance:** `shadowLength = shadowDistance * 0.9166667 - lViewPos` (`176.0 - lViewPos`). Sample only if `shadowLength > 1e-6 && NdotLM > 1e-4 && shadowMult.r > 1e-5`.
- **Cave leak fix (`gbuffers_terrain`):** `centerPlayerPos = floor(playerPos + cameraPosition + worldGeoNormal * 0.01) - cameraPosition + 0.5`.
  - If `centerShadowBias || subsurfaceMode == 1`: `playerPosM = mix(centerPlayerPos, playerPos, 0.5 + 0.5 * lightmapYM)`.
  - Else: `centerFactor = max(glColor.a, lightmapYM)`. With `PERPENDICULAR_TWEAKS` (Reimagined) when `geoNdotU > 0.99` and `|dFdx(a)| + |dFdy(a)| > 1e-5`: `aoGrad = dFdx(a)*normalize(dFdx(playerPos)) + dFdy(a)*normalize(dFdy(playerPos))`; if `dot(normalize(aoGrad.xz), normalize(ViewToPlayer(lightVec).xz)) < 0.3 + 0.4 * dither && dot(lightVec, upVec) < 0.99999`, `centerFactor = sqrt1(max0(glColor.a - 0.55) / 0.45)`. Then `playerPosM = mix(playerPos, centerPlayerPos, 0.2 * (1.0 - pow(centerFactor, 4.0)))`.
  - `gbuffers_water` / `entities` / `block`: `mix(playerPos, centerPlayerPos, 0.2 * (1.0 - lightmapYM))`. `gbuffers_hand`: `mix(vec3(0), playerPos, 0.2 + 0.8 * lightmapYM)`. `gbuffers_textured`: `mix(centerPlayerPos, playerPos + vec3(0, 0.02, 0), lightmapYM)`.
- **Normal bias (skipped for `subsurfaceMode == 1` and `gbuffers_textured`):**
  ```glsl
  float distanceBias = 0.12 + 0.0008 * pow(dot(playerPos, playerPos), 0.75);
  vec3 bias = worldGeoNormal * distanceBias * (2.0 - 0.95 * NdotLmax0);
  if (subsurfaceMode == 2) { bias *= vec3(0.0, 0.0, -0.5); bias.z += 0.25 * signMidCoordPos.x * NdotE; }
  playerPosM += bias;
  ```
- **Offset & SSS (`SHADOW_SMOOTHING == 4`, `SHADOW_QUALITY == 2`):**
  - Base `offset = 0.00098`.
  - If `subsurfaceMode == 0` and `PERPENDICULAR_TWEAKS` (Reimagined): `offset *= 1.0 + pow2(absNdotN)`.
  - If `subsurfaceMode != 0`: `lightFactor = pow(max0(dot(nViewPos, lightVec)), 10.0) * float(isEyeInWater == 0)`.
    - `mode == 1` (foliage): `offset = 0.0005235 * lightmapYM + 0.0009765`; `shadowPos.z -= max0(NdotL * 0.0001) * lightmapYM`; `subsurfaceHighlight = lightFactor * 0.8`.
    - `mode == 2` (leaves): `leaves = true`; `offset = 0.0005235 * lightmapYM + 0.0009765`; `shadowPos.z -= 0.000175 * lightmapYM`; `subsurfaceHighlight = lightFactor * 0.6`.
    - `mode == 3` (vines): keeps default `offset` (`0.00098`), `subsurfaceHighlight = 0.0`.
  - Rain softening (`GetShadow`): `offset *= 1.0 + rainFactor2 * 2.0` (`SUN_MOON_DURING_RAIN` on). (`gbuffers_block`: `offset *= 4.0` instead.)
  - Pair count (`SHADOW_QUALITY == 2`): `shadowSamples = 2 + 2 * int(subsurfaceMode > 0 && lViewPos < 10.0)` (4 or 8 total PCF taps; doubled for `entities`/`hand`/`textured` with `offset *= 0.69375`; normal terrain/water multiplies `offset *= 1.3875`).
  - Kernel (`SampleTAAFilteredShadow`): for `i = 0..shadowSamples-1`, `x = ign + i`, `n = fract(x * 2.427) * 3.1415`, `off2 = vec2(cos(n), sin(n)) * 1.4 * x / shadowSamples * offset`; if `leaves`, `zM = shadowPos.z - 0.12 * offset * x / shadowSamples`; averages symmetric `+off2` and `-off2`.
  - Colored shadow unpack:
    `colorMult = 2.5 + 5.5 * pow1_5(lm.y) + 2.0 * pow2(lm.y);`
    `colorPow = mix(1.5 + 0.5 * float(isEyeInWater == 0), 0.5, pow(lm.y, 4.0));`
    `s = shadowcol * (1.0 - s0) + s0` where if `s0 < 1.0 && s1 > 0.9999`, `shadowcol = pow(shadowcolor0.rgb * colorMult, colorPow)`.
- **Shadow-distance fade (`shadowSmooth = 16.0`, i.e., `160..176` blocks):**
  `skyLightShadowMult = pow(lm.y, 8.0);`
  `shadowMixer = max0(shadowLength / 16.0);`
  If `subsurfaceMode == 1`: `skyLightShadowMult *= mix(0.6 + 0.3 * pow2(noonFactor), 1.0, pow2(shadowMixer));`
  Else if `subsurfaceMode != 0`: `skyLightShadowMult *= mix(NdotL * 0.4999 + 0.5, 1.0, pow2(shadowMixer));`
  `subsurfaceHighlight *= shadowMixer;`
  `shadowMult = mix(vec3(skyLightShadowMult) * shadowMultBeforeLighting, shadowMult, shadowMixer);`
- **Final shadow factor:** `shadowMult *= max0(NdotLM * shadowTime);`

### 6.6 Blocklight, Minimum Light, Held Light, Tweaks, Directional Shading, AO (`mainLighting.glsl`)
- **Blocklight curve (`XLIGHT_CURVE = 1.0`, `XLIGHT_I = 1.0`):**
  - `!noSmoothLighting`: `lmXM = pow(pow(lm.x, 8.0) * (3.8 - 0.6 * vsBrightness) + lm.x * (1.8 + 0.6 * vsBrightness), 2.25);`
  - `noSmoothLighting`: `lmXM = pow(lm.x, 3.0) * 10.0;`
  - `gbuffers_textured`: `lmXM *= 1.5 - 0.5 * daylightFactor;` where `daylightFactor = smoothstep1(lm.y) * invRainFactor * sunVisibility`.
  - `emission *= 1.0 - 0.25 * daylightFactor;`
  - `blockLighting = lmXM * vec3(0.1775, 0.104, 0.077);`
- **Overworld tweaks (`isEyeInWater != 1`):**
  - `lxFactor = max0((sunVisibility2 * 0.4 + 0.6 - 0.6 * invNoonFactor2) * (6.0 - 5.0 * rainFactor) * (lmY2 + lmY2 * 2.0 * pow2(shadowMultFloat)) - emission * 1e6);` (`shadowMultFloat = min1(GetLuminance(shadowMult))`).
  - `blockLighting *= pow(lmXM / 60.0 + 0.001, 0.09 * lxFactor);` (suppresses blocklight in daylight).
  - `rainLF = 0.1 * rainFactor;` `lightFogTweaks = 1.0 + max0(96.0 - lViewPos) * (0.002 * (1.0 - sunVisibility2) + 0.0104 * rainLF) - rainLF;`
  - `ambientMult = mix(lmYM, lmYM^3, rainFactor) * lightFogTweaks;` (`* 1.3` in `gbuffers_hand`). `lightColorM *= lightFogTweaks;`
- **Held lighting (`HELD_LIGHTING_MODE == 2`, `heldLighting.glsl`):**
  `d = length(playerPos + relativeEyePosition + vec3(0, 0.7, 0)) + 6.0;` `h1 = pow(heldBlockLightValue * 0.47 / d, 4.0);` (same for `h2`; `heldItemId == 45032` lava bucket -> `15`).
  `heldLighting = (h1*h1 + h2*h2) * pow2(DoLuminanceCorrection(blocklightCol + 0.001));` (`blockLighting *= 0.5; heldLighting *= 2.0;` in `gbuffers_hand`).
  Combined: `blockLighting = sqrt(pow2(blockLighting) + heldLighting);`
- **Minimum lighting (`minimumLighting.glsl`):** `minLighting = (0.005625 + vsBrightness * 0.043) * vec3(0.45, 0.475, 0.6) * (1.0 - lmYM) + nightVision * vec3(0.5, 0.5, 0.75);`
- **Directional shading (skipped when `noDirectionalShading`):**
  ```glsl
  directionShade = (0.75 + NdotU * 0.25) * (1.0 - 0.1 * pow2(absNdotE)) * (1.0 + 0.075 * absNdotN);
  lightColorM *= 1.0 + pow2(absNdotE) * 0.75;
  // PERPENDICULAR_TWEAKS (Reimagined ONLY):
  ambientColorM = mix(ambientColorM, lightColorM, (0.05 + 0.03 * subsurfaceMode) * absNdotN * lmY2);
  lightColorM *= 1.0 + max0(1.0 - subsurfaceMode) * pow(noonFactor, 20.0) * (pow2(absNdotN) * 0.8 - pow2(absNdotE) * 0.2);
  ```
- **Scene lighting:** `sceneLighting = lightColorM * shadowMult + ambientColorM * ambientMult;`
- **Vanilla AO (`VANILLAAO_I == 100`):**
  - `subsurfaceMode != 0`: `vanillaAO = mix(min1(glColor.a * 1.15), 1.0, shadowMultFloat);`
  - Else if `!noVanillaAO`: on `gbuffers_terrain`, `v = min1(glColor.a + 0.08); v = pow(pow1_5(v), 1.0 + dot(sceneLighting, sceneLighting) * 0.02 + NdotUmax0 * (0.15 + 0.25 * pow2(noonFactor * lmY2 * lmY2)));`; then `vanillaAO = v * 0.9 + 0.1;`.
- **Direct specular (`LIGHT_HIGHLIGHT`, ON for terrain/entities/block/hand, OFF for `gbuffers_water`):**
  `lightHighlight = (isEyeInWater != 1 ? shadowMult : pow(shadowMult, 0.25) * 0.35) * (subsurfaceHighlight + GGX(normalM, nViewPos, lightVec, NdotLmax0, smoothnessG) * highlightMult) * highlightColor * pow2(moonPhaseInfluence);`
- **Final combine:**
  ```glsl
  vec3 finalDiffuse = sqrt(max(pow2(directionShade * vanillaAO) * (blockLighting + pow2(sceneLighting) + minLighting) + pow2(emission), vec3(0.0)));
  color.rgb = (color.rgb * finalDiffuse + lightHighlight) * pow2(1.0 - darknessLightFactor);
  ```
- **Terrain `skyLightFactor` (`commonFunctions.glsl:71-80`):** `pow2(max(lm.y - 0.7, 0.0) * 3.33333)`. (On Iris with `IRIS_FEATURE_FADE_VARIABLE`, stored as `skyLightFactor * 0.5`, or `1.0 - chunkFade * 0.5` if `chunkFade < 1.0`.)

### 6.7 SSAO & Distant Light Bokeh (`deferred1.glsl`, `SSAO_QUALI == 2`, `z0 < 1.0`)
- **Distant Light Bokeh (before SSAO):** 5-tap cross (`±1` texel) of `colortex0`: `dlb = max(color.rgb, sum5 * 0.2); color.rgb = mix(color.rgb, dlb, clamp01(0.005 * (lViewPos - 60.0)));`
- **SSAO (`z0 >= 0.56`, skipped for `materialMask == 254`):**
  - `samples = 4` (8 taps), `scm = 0.4`, `SSAO_IM = 0.4`.
  - `scale = vec2(0.4 / aspectRatio, 0.4) * gbufferProjection[1][1] / max((far - near) * linearZ0 + near, 3.0)`.
  - For `i = 1..4`: `x = i + dither`, `n = fract(x * 1.414) * 3.1415`, `off = pow2(vec2(cos(n), sin(n)) * x / 4.0) * scale`; if `i % 2 == 0`, `off.y = -off.y`.
  - For `c` in `{texCoord + off, texCoord - off}`: `s = (far - near) * (linearZ0 - GetLinearDepth(depthtex0(c))) * 2.0`; `angle += clamp01(0.5 - s); dist += clamp01(0.5 * s - 1.0);`
  - `ao += clamp01(angle + dist);`
  - `ssao = pow(ao / 4.0, 0.4); color.rgb *= ssao;`
  - *(Note: `materialMask == 251` sets `entityOrParticle = true` but does **not** reset `ssao = 1.0` in `deferredMaterials.glsl:21`!)*

### 6.8 Opaque PBR Reflections (`deferred1` -> `composite` -> `composite1`, `BLOCK_REFLECT_QUALITY == 3`)
- `deferred1`: `fresnel = clamp01(1 + dot(normalM, nViewPos))`; `ff = (1 - smoothnessD) * 0.7`; `fM = max0(fresnel - ff) / (1 - ff)`; `fM = mix(fM^2, fM * 0.75 + 0.25, intenseFresnel) * sqrt1(smoothnessD) - dither * 0.01`; stores `colortex4.a = sqrt(fM * color.a)`.
- `composite` (half-res `colortex7`, when `z0 < 1.0 && z0 == z1 && fresnelM > 0`): adds 3D jittered roughness offset `0.3 * (1 - smoothnessD)^2 * (noise - 0.5)` (`* 0.125` for entities) to `normalM`, traces `GetReflection` (section 7.2, sampling `colortex0` at `lod = max(log2(viewHeight / 8 * (1 - smoothnessD^2) * (1 - exp(-0.125 * (1 - smoothnessD^2) * dist))) * 0.45 * (z0 <= 0.56 ? 2.22 : 1.0) - 1.0, 0.0)`), reprojects virtual reflection point `viewPos + refDist * nViewPos` into `colortex7` with `minBlendFactor = 0.035 + 0.09 * smoothnessD^8` (`0.125` entities), `prevValid = exp(-0.03*dv - min(0.75, 10*sqrt(dcam)) - 0.003*dpix - 12*dnorm - |prevZ - linZ1|*far - 10*oobs)`.
- `composite1`: `fM = pow2(colortex4.a)`. If `0 < fM < 1` and `z0 == z1 || z0 <= 0.56`, applies 5×5 normal-aware Gaussian blur (`sigma = 2.5`, step `(3 + 6 * dither) / view * (1 - 0.75 * smoothnessD^8)`, reject `|n4 - n1| > 0.1`), preserves bright textures via `ref = mix(ref, max(color, ref), 0.7)`, then `color = mix(color, ref, fM)`.

---

## 7. Water, Reflections, & GGX (`gbuffers_water.glsl`, `water.glsl`, `reflections.glsl`, `ggx.glsl`)

Cloud occlusion discard: if `pow2(colortex5.a + dither / 255.0) * renderDistance < min(lViewPos, renderDistance) -> discard`.
Normal flip: `normalM = (dot(nViewPos, normal) > 0.0) ? -normal : normal;`
`fresnel = clamp01(1.0 + dot(normalM, nViewPos));` `fresnelM = pow3(fresnel);` (computed *before* `water.glsl` runs!).
`lmCoordM.y = min(lmCoord.y * 1.07, 1.0);` `reflectMult = 1.0;`

### 7.1 Waves & Normals: Reimagined (`WATER_STYLE == 1`) vs. Unbound (`WATER_STYLE == 3`)
Common setup (`WATER_MAT_QUALITY == 2`): `rawWind = frameTimeCounter * 0.0198`, `wind = vec2(0.0, -rawWind)`, `worldPos = playerPos + cameraPosition`.
- **Reimagined (`WATER_STYLE == 1`, `RAIN_PUDDLES == 0`):**
  - `blockRes = absMidCoordPos.x * atlasSize.x * 2.0;` (typically `16.0` for 16×16 vanilla pack).
  - `waterPos = 0.032 * (floor(worldPos.xz * blockRes) / blockRes + worldPos.y * 2.0);` (quantized to texels!).
  - **No fragment normal map** (`water.glsl:83` is skipped because `WATER_STYLE < 2 && RAIN_PUDDLES == 0`). Only vertex wave tilt `normal = mix(normal, tangent, w * 0.01)` (section 6.2) + vanilla animated blocky water texture `colorPM = pow2(colorP.rgb)`.
  - `fresnel` stays unchanged from geometric/vertex-waved `normalM`.
- **Unbound (`WATER_STYLE == 3`):**
  - `waterPos = 0.032 * (worldPos.xz + worldPos.y * 2.0);` (unquantized).
  - `waterPosM = waterPos * 2.5; wind *= 2.5;`
  - **4-step parallax** (`WATER_MAT_QUALITY >= 2`): `pm = -0.01 * viewVector.xy / viewVector.z;` repeat 4×: `waterPosM += pm * gaux4(waterPosM - wind).a + pm * gaux4(waterPosM * 0.25 - 0.5 * wind).a;` (note sequential update on second line).
  - **4-layer normal map (`cloud-water.png` `.rg`):**
    ```glsl
    vec2 nMed   = gaux4(waterPosM + wind).rg - 0.5;
    vec2 nSmall = gaux4(waterPosM * 4.0 - 2.0 * wind).rg - 0.5;
    vec2 nBig   = (gaux4(waterPosM * 0.25 - 0.5 * wind).rg - 0.5)
                + (gaux4(waterPosM * 0.05 - 0.05 * wind).rg - 0.5);
    normalMap.xy = (nMed * 1.70 + nSmall * 0.75 + nBig * 2.00)
                 * 6.0 * (1.0 - 0.7 * fresnel) * 1.0 * (0.03 * lmCoordM.y + 0.01);
    normalMap.z  = sqrt(1.0 - dot(normalMap.xy, normalMap.xy));
    normalM = clamp(normalize(normalMap * tbnMatrix), -1.0, 1.0);
    // Prevent inward reflection normals:
    vec3 r = reflect(nViewPos, normalM);
    normalM = mix(normalM, normal, pow(1.0 - max0(dot(normal, r)), 8.0) * 0.5);
    fresnel = clamp01(1.0 + dot(normalM, nViewPos)); // NOTE: fresnelM (pow3) is NOT recomputed!
    ```

### 7.2 Noise Tint, Beer-Lambert Depth Alpha, Foam, & Specular Params (`water.glsl:144-279`)
**Above water (`isEyeInWater != 1`):**
- **Noise tint:** `color.rgb = pow(color.rgb, vec3(1.0 + (noisetex((waterPos + wind) * 0.25).g - 0.5) * 0.25));`
- **Beer-Lambert depth alpha:** `viewPosT = ScreenToView(TAAJitter(screenPos.xy, -0.5), depthtex1)` (note `lViewPosDifM = lViewPos - lViewPosT`, negative when floor is deeper!):
  - Reimagined: `color.a = sqrt1(color.a);` (Unbound: `color.a = 0.98;`).
  - `waterFog = max0(1.0 - exp((lViewPos - lViewPosT) * 0.075));` (extinction `k = 0.075 m⁻¹`).
  - `color.a *= 0.25 + 0.75 * waterFog;`
  - `BRIGHT_CAVE_WATER`: `color.rgb *= 2.5 - sqrt2(waterFog) - 0.5 * lmCoordM.y;`
- **Shoreline foam (`NdotU > 0.99`, `WATER_FOAM_I == 100`):**
  - `yPosDif = playerPosT.y - playerPos.y;`
  - Reimagined: `foamThreshold = min(pow2(dot(colorPM, colorPM)) * 1.6, 1.2);` (Unbound: `pow2(noisetex(waterPos * 4.0 + wind * 0.5).g) * 1.6;`).
  - `foam = pow2(clamp01((foamThreshold + yPosDif) / foamThreshold)) * (0.4 + 0.25 * lmCoord.y) * clamp01((fract(worldPos.y) - 0.7) * 10.0);`
  - `color = mix(color, vec4(0.9, 0.95, 1.05, 1.0), foam); reflectMult = 1.0 - foam;`

**Underwater (`isEyeInWater == 1`):** `noDirectionalShading = true; reflectMult = 0.5;` Reimagined: `translucentMult.rgb *= 1.0 - fresnel4;` (Unbound: `*= 1.0 - 0.9 * max(0.5 * sqrt(fresnel4), fresnel4);`).

**Final tweaks (both, note `fresnel2/fresnel4` use the pre-normal-map `fresnel`):**
- `reflectMult *= 0.5 + 0.5 * NdotUmax0;`
- `color.a = mix(color.a, 1.0, fresnel4);`
- **Reimagined (`WATER_STYLE == 1`):** `smoothnessG = 0.5; highlightMult = min(pow(dot(colorP.rgb, colorP.rgb) * 0.4, 4.0), 0.5) * (16.0 - 15.0 * fresnel2) * (sunVisibility > 0.5 ? 0.85 : 0.425);`
- **Unbound (`WATER_STYLE == 3`):** `smoothnessG = 1.0; lightNormal = normalize(vec3(nMed + 0.5 * nSmall, 1.0) * tbnMatrix); hm = max0(dot(lightNormal, lightVec)) / max(dot(normal, lightVec), 0.17); highlightMult = mix(pow(hm * 1.1, 4.0), 1.0, min1(sqrt(miplevel) * 0.45)) * 0.24;` (`WATER_BUMPINESS_M2 = min(1.7*0.75*1.25*0.65, 1.0) = 1.0`).

**Fresnel & blend order in `gbuffers_water.glsl:243-295`:**
1. `translucentMult.rgb = mix(translucentMult.rgb, vec3(1.0), min1(pow(lViewPos / far, 4.0)));`
2. `DoLighting(...)` with `LIGHT_HIGHLIGHT` **disabled** (`noVanillaAO = false`, `centerShadowBias = false`).
3. `skyLightFactor = max(pow2(max(lmCoordM.y - 0.7, 0.0) * 3.33333), dot(shadowMult, shadowMult) * 0.333333);`
4. `highlightColor *= pow2(moonPhaseInfluence);`
5. `fresnelM = (fresnelM * 0.85 + 0.15) * reflectMult;` *(Note: `fresnelM = (1 + dot(N, V))^3`, NOT Schlick `^5`!)*
6. `reflection = GetReflection(...)` -> `color.rgb = mix(color.rgb, reflection.rgb, fresnelM);`
7. `prevAlpha = color.a; color.a = 1.0; DoFog(color, skyFade, ...); color.a = prevAlpha * (1.0 - skyFade);`
8. Outputs `colortex0 = color` (alpha-blended), `colortex3 = vec4(1.0 - translucentMult.rgb, translucentMult.a)`.

*Note: `DoRefraction` (`refraction.glsl`) is **OFF** at default `WATER_MAT_QUALITY == 2`. When enabled (`>= 3`), it offsets `texCoord` by `(noisetex(xz*0.02 + y*0.01 + 0.01*t).rb - 0.5) * 2.0 * gbufferProjection[1][1] / (3 + lViewPos) * 0.015` (`0.02` Unbound), gated by `materialMask == 241` and `approxDif`.*

### 7.3 Water SSR & Background Reflection (`reflections.glsl`, `reflectionBackground.glsl`)
- `rEdge = vec2(0.6, 0.55)`. `nViewPosR = normalize(reflect(nViewPos, normalMR))`. (Unbound only: before ray march, `normalMR = normalize(mix(geoNormal, normalM, 0.8))` and recomputes ray `vector`.)
- `start = viewPos + normalMR * (lViewPos * 0.025 * (1.0 - fresnel) + 0.05)`.
- `vector = vector * 0.5; viewPosRT = viewPos + vector; tvector = vector;`
- `sampleCount = 30`, `refinementCount = 6`:
  ```glsl
  refPos = proj(viewPosRT) * 0.5 + 0.5;
  if (abs(refPos.x - 0.5) > 0.6 || abs(refPos.y - 0.5) > 0.55) break;
  rfragpos = ScreenToView(refPos.xy, texture2D(depthtex1, refPos.xy).r);
  if (length(viewPosRT - rfragpos) * 0.33333 < length(vector)) {
      if (++sr >= 6) break;
      tvector -= vector; vector *= 0.1;
  }
  vector *= 2.0;
  tvector += vector * (0.95 + 0.1 * dither);
  viewPosRT = start + tvector;
  ```
- Hit valid if `refPos.z < 0.99997`:
  - `cdist = abs(refPos.xy - 0.5) / vec2(0.6, 0.55)`.
  - `border = clamp01(1.0 - pow(max(cdist.x, cdist.y), 50.0))`.
  - If `border > 0.001`: `ef = pow(cdist, 8.0)`; `refPos.y += (dither - 0.5) * 0.05 * (ef.x + ef.y)`;
    `reflection = texture2D(gaux2, refPos.xy); reflection.rgb = pow2(reflection.rgb * 2.0);` *(note: overwrites `reflection.a` with `gaux2.a = cloudLinearDepth` — saved/restored across `DoFog(..., true, lViewPos)`!)*
    `ef.x = pow2(ef.x); ef = 1.0 - ef;`
    `reflection.a *= pow(ef.x * ef.y, 2.0 + 3.0 * GetLuminance(reflection.rgb));`
  - `reflection.a *= clamp01((length(rfragpos) - lViewPos) + 3.0);`
- **Fallback (`reflection.a < 1.0`, `SKY_EFFECT_REFLECTION` OFF at `DETAIL_QUALITY == 2`):**
  - `skyRef = GetSky(RVdotU, RVdotS, dither, isEyeInWater == 0, true);`
  - `skyRef += GGX(normalM, nViewPos, lightVec, max0(dot(normalM, lightVec)), smoothnessG) * highlightColor * shadowMult * highlightMult * invRainFactor;`
  - `skyRef = mix(color.rgb * 0.5, skyRef, skyLightFactor);`
  - `reflection.rgb = mix(skyRef, reflection.rgb, reflection.a);`

### 7.4 GGX (`lib/lighting/ggx.glsl`, `WATER_REFLECT_QUALITY >= 2`)
Uses Horizon Zero Dawn spherical-area-light `GetNoHSquared(radiusTan = 0.01, NoL, NoV, VoL)` (returns `1.0` if `2*NoL*NoV - VoL >= 1 / sqrt(1 + 0.01^2)`):
```glsl
s = sqrt1(smoothnessG * 0.9 + 0.1);
roughness = pow(1.35 - s, 4.0);
halfVec = normalize(lightVec - viewDir);
dotLH = clamp01(dot(halfVec, lightVec));
dotNV = dot(normalM, -viewDir);
dotNH2 = GetNoHSquared(0.01, NdotLmax0, dotNV, dot(-viewDir, lightVec));
denom = dotNH2 * roughness - dotNH2 + 1.0;
D = roughness / (3.141592653589793 * denom * denom);
F = exp2((-5.55473 * dotLH - 6.98316) * dotLH) * 0.95 + 0.05; // f0 = 0.05
NdotLmax0M = sqrt3(NdotLmax0 * max0(dot(normal, lightVec)));  // uses geometric `normal`!
spec = max0(NdotLmax0M * D * F / (dotLH * dotLH));
return spec / (0.125 * spec + 1.0);
```

---

## 8. Bloom, Lens Flare, Tonemapper, Color Grading, TAA, FXAA, & Final

### 8.1 Bloom (`composite4.glsl` & `composite5.glsl`, `BLOOM_ENABLED == 1`, `BLOOM_STRENGTH == 0.12`)
`rescale = max(vec2(viewWidth, viewHeight) / vec2(1920.0, 1080.0), vec2(1.0))`.
- **`composite4` (writes `colortex3` `RGBA8`, `colortex0MipmapEnabled = true`):**
  For each tile `(lod, offset, w_enc)`: `scale = exp2(lod)`, `coord = (texCoord * rescale - offset) * scale`, `padding = 0.5 + 0.005 * scale`. If `|coord.x - 0.5| < padding && |coord.y - 0.5| < padding`, computes 7×7 binomial Gaussian with weights `[1, 6, 15, 20, 15, 6, 1]` (divided by `4096.0`), sampling `texture2D(colortex0, (scaledCoord - offset + vec2(i, j) / view) * scale)` (implicit mip LOD from `scale`!), returning `pow(bloom / 128.0, vec3(0.25)) * w_enc`:

| Tile | `lod` (`scale`) | `offset` | Stored `w_enc` | Effective linear weight (`w_enc^4`) |
|---:|---:|---|---:|---:|
| 1 | `2` (`4`) | `(0.0, 0.0)` | `1.0` | `1.0000` |
| 2 | `3` (`8`) | `(0.0, 0.26)` | `1.0` | `1.0000` |
| 3 | `4` (`16`) | `(0.135, 0.26)` | `1.0` | `1.0000` |
| 4 | `5` (`32`) | `(0.2075, 0.26)` | `0.8` | `0.4096` |
| 5 | `6` (`64`) | `(0.135, 0.3325)` | `0.8` | `0.4096` |
| 6 | `7` (`128`) | `(0.160625, 0.3325)` | `0.6` | `0.1296` |
| 7 | `8` (`256`) | `(0.1784375, 0.3325)` | `0.4` | `0.0256` |

- **`composite5`:**
  1. `color /= GetBloomFog(lViewPos);`
  2. For each tile: `bc = clamp(texCoord / scale + offset, offset, 1.0 / scale + offset)`; `b = texture2D(colortex3, bc / rescale).rgb`; `blur_k = b * b * b * b * 128.0`.
  3. `blur = (blur1 + ... + blur7) * 0.14;` *(Effective total linear sum `3.9744 * 0.14 = 0.556416`.)*
  4. `color = mix(color, blur, 0.12 + 0.2 * darknessFactor);`
  5. `COLORGRADING` is **off** (skipped).

### 8.2 Lens Flare (`lib/misc/lensFlare.glsl`)
**OFF by default** (`LENSFLARE_MODE == 0`). When enabled (`1` sun-only, `2` sun+moon), runs in `composite5` after `DoCompTonemap` and before `DoBSLColorSaturation`, probing 8 jittered points at `40 / view` around projected sun against `min(depthtex0, colortex5.a)`, summing 6 `BaseLens` + 5 `OverlapLens` + 5 `PointLens` + 2 `RingLens` elements scaled by `(0.65 - 0.4 * rainFactor) * LENSFLARE_I * clamp01((SdotU + 0.1) * 5.0)`, and mixing `color = mix(color, vec3(1.0), flare)`.

### 8.3 Tonemapper: `DoCompTonemap` (`composite5.glsl:35-84`)
*Note: r5.7.1 does **not** use `BSLTonemap`; it uses a modified Lottes 2016 curve.*
With default `TM_EXPOSURE = 1.0`, `TM_CONTRAST = a = 1.05`, `d = 1.0`, `hdrMax = 8.0`, `midIn = 0.25`, `midOut = 0.25`, `TM_WHITE_PATH = 1.0`, `TM_DARK_DESATURATION = 0.25`:
- Precomputed constants (`a * d = 1.05`, `8^1.05 = 8.8765557765`, `0.25^1.05 = 0.2332582479`):
  - `b = 0.9190384525`
  - `c = 0.7186596924`
```glsl
color *= 1.0; // TM_EXPOSURE
float initialLuminance = dot(color, vec3(0.299, 0.587, 0.114));
vec3 ca = pow(color, vec3(1.05));
vec3 colorOut = ca / (ca * 0.9190384525 + 0.7186596924);

// Exact IEC 61966-2-1 sRGB encoding:
colorOut = mix(1.055 * pow(colorOut, vec3(1.0 / 2.4)) - 0.055,
               12.92 * colorOut,
               lessThan(colorOut, vec3(0.0031308)));

// Dark lift (note pure 1/2.2 gamma, contrast factor = 1.0 at TM_CONTRAST == 1.05):
float darkLift = smoothstep(0.1, 0.0, initialLuminance);
colorOut = mix(colorOut, pow(color, vec3(1.0 / 2.2)), darkLift * 0.75);

// Path to white (TM_WHITE_PATH == 1.0 -> exponent = 1.0):
float whitePath = smoothstep(0.0, 16.0, initialLuminance);
colorOut = mix(colorOut, vec3(1.0), whitePath);

// Dark desaturation (TM_DARK_DESATURATION == 0.25):
float desat = smoothstep(0.1, 0.0, initialLuminance);
colorOut = mix(colorOut, vec3(GetLuminance(colorOut)), desat * 0.25);

color = clamp01(colorOut);
```

### 8.4 Saturation (`DoBSLColorSaturation`, `composite5.glsl:86-102`)
With default `T_SATURATION = 1.0` and `T_VIBRANCE = 1.0` (both vibrance `mix` calls are exact no-ops; `saturationFactor = 1.07 >= 1.0` so average gray is used, **not** Rec.601 luma):
```glsl
float gray = (color.r + color.g + color.b) / 3.0;
color = color * 1.07 - gray * 0.07;
```
Written to `colortex3` (`RGBA8`, quantized to 8-bit UNORM `[0, 1]`).

### 8.5 TAA (`composite6.glsl`, `lib/antialiasing/taa.glsl` & `jitter.glsl`)
- **Projection jitter (`TAA_JITTER == 1`):** `coord + jitterOffsets[frameCounter % 8] * (w / view) * 0.125`, where `jitterOffsets = [(0.125,-0.375), (-0.125,0.375), (0.625,0.125), (0.375,-0.625), (-0.625,0.625), (-0.875,-0.125), (0.375,-0.875), (0.875,0.875)]`.
  - Vertex shaders pass `w = gl_Position.w`; fragment `ScreenToView` unjitters with `w = -0.5`.
- **Skip mask:** if `100 <= materialMask <= 199` (`abs(mask - 149.5) < 50.0`) or `materialMask == 254`, returns without updating `colortex2` (`temp = vec3(0.0)`).
- **Reprojection:** if `z1 > 0.56`, transforms `viewPos1` via `gbufferModelViewInverse`, adds `cameraPosition - previousCameraPosition`, multiplies `gbufferPreviousModelView` and `gbufferPreviousProjection`, maps to `[0, 1]`. (If `z1 <= 0.56`, `prvCoord = texCoord`.)
- **History sample (`TAA_MOVEMENT_IMPROVEMENT_FILTER == 1`):** 5-tap Catmull-Rom of `colortex2` with sharpness `c = 0.7`. If `tempColor == vec3(0)` or any NaN, sets `temp = color` and returns.
- **3×3 AABB clipping (`ClipAABB`):** center `colortex3` pixel + 8 neighbors (clamped inside `[2, view - 2]`). If any neighbor has `max(|linZ0_n - linZ0|, |linZ1_n - linZ1|) > 0.09`, sets `edge = 6.0` (and `* 3.0` if `min(linZ0_n, linZ0) * far < 112.0 && neighborMask == 253`). Also `if (materialMask == 253) edge *= 3.0`.
- **Blend weight (`TAA_SMOOTHING == 3`):**
  `velocity = (texCoord - prvCoord) * view;`
  `inBounds = float(0 < prvCoord.x < 1 && 0 < prvCoord.y < 1);`
  `blendFactor = inBounds * max(exp(-dot(velocity, velocity) * 10.0) * 0.2 + 0.7 - min(length(cameraPosition - previousCameraPosition), 0.05) * edge, 0.35);`
  `color = mix(color, tempColor, blendFactor); temp = color;` -> written to `colortex3` and `colortex2`.

### 8.6 FXAA 3.11 (`composite7.glsl`, `lib/antialiasing/fxaa.glsl`)
Standard FXAA 3.11 on `colortex3` with `edgeThresholdMin = 0.03125`, `edgeThresholdMax = 0.0625`, `subpixelQuality = 0.75`, `iterations = 12`, `quality = [1, 1, 1, 1, 1, 1.5, 2, 2, 2, 2, 4, 8]`, Rec.601 luma.
With `FXAA_STRENGTH == 75` (`FXAA_STRENGTH_SKIP = 0.25`) and `FXAA_TAA_INTERACTION == 10`:
`skipFXAA = min(20.0 * length(cameraPosition - previousCameraPosition), 1.0);` forced to `0.0` if any 8-neighbor depth diff `> 0.09` (linear) or `dot(colortex2.rgb, vec3(1.0)) < 0.01`; then `skipFXAA = mix(skipFXAA, 1.0, 0.25); color = mix(newColor, color, skipFXAA);`.

### 8.7 Final Pass (`final.glsl`)
1. **Underwater distortion (`isEyeInWater == 1`):** `texCoordM = texCoord + 0.0007 * sin((texCoord.x + texCoord.y) * 25.0 + frameTimeCounter * 3.0);` (`2.0 * 0.00035 = 0.0007`).
2. **Sample:** `color = texture2D(colortex3, texCoordM).rgb;` (`CHROMA_ABERRATION == 0`, skipped).
3. **Sharpening (`IMAGE_SHARPENING == 5`, TAA on -> `sharpenMult = 5.0`):**
   `color = color * 1.25 - 0.0625 * (c(+dx, 0) + c(0, +dx) + c(-dx, 0) + c(0, -dx))` where `dx = 1.0 / viewWidth`.
   **Pack quirk (`final.glsl:51-56`):** vertical taps intentionally/accidentally use `viewD.x = 1.0 / viewWidth`, **not** `1.0 / viewHeight`!
4. **Vignette (`VIGNETTE_R` on):**
   `vec2 d = texCoordM - 0.5; color *= 1.0 - dot(d, d) * (1.0 - GetLuminance(color));`
5. **Final dither:**
   `color += (texture2DLod(noisetex, texCoord * view / 128.0, 0.0).b - 0.25) / 128.0;` *(Note `- 0.25`, not `- 0.5`!)*
