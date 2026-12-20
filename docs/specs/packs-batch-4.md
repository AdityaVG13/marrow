# Shader Visual Specs — Batch 4 (19–24)

Clean-room, implementation-agnostic numeric specs for six iconic Minecraft shaderpacks. Every value is a visual design parameter derived from public descriptions, option surfaces, and observed look intent; no GLSL source is reproduced.

Conventions:
- Colors are sRGB hex unless marked `lin` (linear-light).
- Angles in degrees at the parameter surface; radians in formulas.
- Pixel lengths are in device pixels at 1080p (scale linearly by `height / 1080`).
- Time `t` is seconds; weather `wet` is 0..1 (rain strength).
- All packs share the Iris/OptiFine stage vocabulary: shadow → gbuffers → deferred → composite → final.

---

## 19. Hysteria

| Field | Value |
|---|---|
| Author | ElocinDev |
| Lineage | Horror successor to Insanity; built on the Photon rendering family |
| Genre | Stylized atmospheric horror |
| Option surface | 417 options, 5 presets (Quick Options + Advanced Options) |
| Visual thesis | "The dark is not flat." Drop ambient until a torch is equipment, then let warm volumetric fog, colored light spill and overcast sky carry the scene. |

### 1. Look anatomy

**Palette (sRGB)**
| Role | Hex | Notes |
|---|---|---|
| Midnight zenith | `#050913` | Near-black indigo; never pure black |
| Overcast horizon | `#2b3540` | Slate-teal band before fog blend |
| Sickly moonlight | `#b8c9d9` | Cold, low-saturation key |
| Fog teal-grey | `#5f716c` | Day/dawn volumetric scatter tint |
| Fog charcoal-umber | `#2a2622` | Night scatter tint |
| Torch amber | `#ff9a3c` | Block light peak (blackbody ~1900 K) |
| Ember / lava | `#d6452a` | Colored light source |
| Blood rust | `#8f2f24` | Accent for Nether fog and UI-adjacent sky break |
| Rot green | `#3d5a3a` | Faint swamp/foliage bounce |
| Dawn blush | `#b76a5a` | Only sky break in the cycle |

**Time-of-day light schedule**
| Phase | Key intensity | Ambient floor | Fog density (per block, total) |
|---|---|---|---|
| Dawn / Dusk | 0.55 | 0.030 | 0.022 |
| Morning | 0.80 | 0.035 | 0.014 |
| Noon | 1.00 | 0.045 | 0.008 |
| Evening | 0.45 | 0.022 | 0.024 |
| Midnight | 0.12 | 0.010 | 0.060 |
| Rain multiplier | ×0.55 | ×0.70 | ×1.85 (cap 0.110) |

- Dimension floors: Overworld night ambient 0.010; Nether 0.006; End 0.002. The End keeps only point-light and portal spill on the void.
- Fog vertical profile: Mie falloff start at `Y = 64`; density halves every `28 blocks` above start. Ground fog pools below `Y = 72` with exponential height falloff `k = 0.18 / block` and radius scaled by `wet`.
- Cloudy fog: 2-octave low-frequency fbm mask (scale 1/96 blocks, contrast 0.45) modulating fog density by `0.75..1.35`; only evaluated when volumetric fog is On.

**Lighting and shadows**
- Default shadow map 2048²; shadow distance 160 blocks; soft filter PCF 5×5 with blue-noise rotation refreshed each frame.
- Colored lighting: torch = amber, soul fire = `#49c8ff`, glowstone = `#ffc66b`, lava = `#e04a22`, sculk = `#1f8f8a`, End crystal = `#ff7ae0`. Falloff is inverse-square with a 0.15-block softening radius and a 24-block clamp.
- Hand torch reaches ~10 blocks at 1.0 luminance; ambient outside is below 2% of day value so unlit caves read near-black with readable silhouette edges from fog.

**Water, sky, atmosphere**
- Water scatter color `#0d2a2e`, absorption `(0.42, 0.11, 0.08) / block`, deep-water fog to `#061214`. Underwater fog density 0.045.
- Sky dome gradient: zenith → horizon by `pow(1 - y, 3.2)`; night adds 1,100 dim stars (threshold 0.985, size 1.2 px, twinkle ±15%) and a desaturated moon disc at 0.6 intensity.
- Volumetric clouds: single 3D layer from `Y = 110` to `Y = 190`, coverage 0.42, density 0.6, 24–48 march steps, lit by sun/moon with a 0.30 multiple-scatter approximation; weather drifts coverage ±0.15 day to day via a slow 3-octave noise seed.

**Post chain**
1. Exposure 1.00; contrast 1.06; saturation 0.92 (horror = slightly withdrawn color, pushed locally by colored lights).
2. Split tone: shadows → `#0b1422`, highlights → `#d6d2c4` at 0.18 weight.
3. Bloom threshold 0.80, knee 0.30, strength 0.22, 5-mip Gaussian; slight anamorphic horizontal streak 0.08.
4. Volumetric godrays strength 0.50 (scaled by sun visibility), 32 steps at half-res.
5. Film grain luminance-only 0.035 animated at 24 Hz; vignette radial `smoothstep(1.10, 0.35, r)` × 0.42.
6. Tonemap: ACES-fitted (Narkowicz) with white 1.4, then sRGB encode.

### 2. Presets (numeric budgets)
| Preset | Shadow res | Vol fog quality | Vol steps | Clouds | AA | Bloom | Colored lights | Shadow dist |
|---|---|---|---|---|---|---|---|---|
| Potato | 1024 | Low | 8 | Off | FXAA | Off | Off | 96 |
| Performance | 1024 | Low | 12 | Low | FXAA | Low | On | 112 |
| Balanced (default) | 2048 | Medium | 20 | Medium | TAA | On | On | 160 |
| High | 2048 | High | 32 | High | TAA | On | On | 192 |
| Cinematic | 4096 | High | 48 | High | TAA | On + godrays | On | 224 |

### 3. Clean-room controls (default in bold)
| Control | Range | Units | Effect |
|---|---|---|---|
| `horror_darkness` | 0.00–1.00, **0.80** | — | Scales midnight ambient and moon key |
| `saturation` | 0.50–1.50, **0.92** | — | Post saturation; reviewers suggest +0.20 for more punch |
| `volumetric_fog_quality` | 0–3, **1** | enum | Low/Medium/High/Ultra step count 8/12/20/32 |
| `fog_dawn` / `fog_noon` / `fog_dusk` / `fog_night` | 0–0.2, **0.022 / 0.008 / 0.024 / 0.060** | 1/blk | Time-sliced total density |
| `fog_rain_multiplier` | 1–3, **1.85** | × | Wet-weather fog density multiplier |
| `mie_falloff_start` | 0–200, **64** | Y | Altitude where Mie fog starts thinning |
| `mie_falloff_half_life` | 4–128, **28** | blocks | Altitude for 50% density |
| `ground_fog` | 0–1, **0.55** | — | Low-lying fog amount |
| `cloudy_fog` | bool, **true** | — | Clouds shape fog density |
| `colored_light_shafts` | bool, **true** | — | Tint godrays through stained glass |
| `torch_rgb` | color, **#ff9a3c** | sRGB | Block-light color |
| `moon_intensity` | 0–1, **0.60** | — | Moon disc and key brightness |
| `ambient_night` | 0–0.1, **0.010** | — | Night ambient floor |
| `grain` | 0–0.12, **0.035** | — | Final film grain |
| `vignette` | 0–0.8, **0.42** | — | Corner darkening |
| `colored_lights` | bool, **true** | — | Per-light color spill (labPBR aware) |

### 4. Acceptance probes
- Noon meadow: mean luminance 0.36–0.44; sky zenith ≤ 0.10 sRGB; shadows must retain visible texture (no crushed 0).
- Midnight unlit plains: mean luminance 0.012–0.028; a single torch raises a 6-block radius to ≥ 0.18 luminance with amber hue (R/B ratio ≥ 2.5).
- End void: mean luminance ≤ 0.015 except light sources and fog-adjacent geometry.

---

## 20. Super Duper Vanilla

| Field | Value |
|---|---|
| Author | Eldeston |
| Lineage | Conveys the cancelled Super Duper Graphics Pack (SDGP) and stylized Minecraft title screens |
| Genre | PBR-forward stylized vanilla-plus with crisp outlines |
| Option surface | 150 options, 5 inheriting profiles (Potato, Low, Medium default, High, Ultra); 7 dimensions × 59 options |
| Visual thesis | Clean, graphic, saturated-but-grounded worlds: sharp outlined forms, bright sky gradient, voxel clouds, soft contact shadow, wet PBR highlights, and a stylized extended Reinhard-Jodie tonemap. |

### 1. Look anatomy

**Pipeline**
- Hybrid forward/deferred across 8 color targets (0–7); targets 4 and 6 at half-resolution, target 7 at 1×1 for auto exposure.
- Stages: Shadow → Gbuffers (forward direct light + G-buffer) → Deferred (SSAO, sky, SSR/SSGI, outlines, fog) → Composite 0–14 → Final (retro, chromatic aberration, sharpen).
- PBR modes: 0 Off, 1 Basic, 2 Integrated (inferred from vanilla albedo + block IDs), 3 LabPBR 1.3.
- Vertex wave stack: terrain, water, weather with wind speed / frequency and current speed / frequency, plus timelapse mode 0 Off, 1 Fragment, 2 Full for 24-hour world-time-synced smooth animation.

**Default palette and light schedule (sRGB 0–255, linearized then blended)**
| Channel set | Day | Twilight | Night |
|---|---|---|---|
| Direct light RGB × intensity | 255, 210, 165 × 1.40 | 255, 180, 75 × 1.40 | 45, 90, 150 × 1.00 |
| Sky RGB × intensity | 45, 105, 165 × 1.40 | 60, 30, 78 × 1.00 | 3, 15, 90 × 1.00 |
| Star intensity | 0.0 | 1.0 | 4.0 (constant 4.0) |
| Fog total density | 0.005 | 0.005 | 0.005 |
| Fog vertical density | 0.080 | 0.040 | 0.020 |

- Dimension archetypes: Overworld full day cycle + weather; Nether enclosed cave, no directional light, no skybox/clouds/weather/stars, fixed skylight 1.0, vanilla fog replace mode; End constant void with black hole celestial size 0.25, Aether on, stars on, no clouds/weather, sky ground on.
- Sun/moon: default type 0 Squircle (alternatives 1 Round, 2 Vanilla, 3 Square), celestial size 0.10, sun/moon intensity 4, light path angle `sunPathRotation = 30°`, sun/moon rendered only for type 2 else procedural.
- Shadow map: 512 / 1024 / 2048 / 4096 per profile (domain 512–8192); shadow distance 128 blocks (Potato/Low/Medium/High default), 256 Ultra; colored shadows from stained glass/water; noise-rotated soft filter; underwater caustics 0 Off / 1 Underwater / 2 Full; entity shadows up to half shadow distance.
- SSAO: 4 sample screen-space AO, box blur in deferred pass; skips sky, hand, and normal-less pixels.
- SSR/SSGI: screen-space ray march with binary refinement; steps 8 / 16 / 32 / 64; bisection 2 / 4; rough reflections scatter for non-mirror surfaces; previous-frame bounce buffer optional.
- Outlines (signature): default mode 2 Dungeons (stylized highlighted edges like Minecraft Dungeons/SDGP), alternative 1 Standard crisp silhouettes; outline brightness default `+1.00` (−1 black lines, 0 invisible), pixel size 1 (options 1, 2, 4, 8, 16, 32, 64).
- Voxel clouds: DDA-traced voxel cloud map, cloud render distance 1024 blocks (shortened in rain), two layers (second at Y = 128), cloud thickness 8, fade speed 0.10, dynamic weather response; vanilla cloud mode 0 is flat graded clouds.
- Volumetric lighting: half-res ray-march into target 4, temporal history in target 6, upsample add; strength 0.50, 0–1.
- Water: stylized noise-varied brightness, normal map tile 16, blur size 8.0, depth size 0.5, stylized depth absorption, shoreline foam, flat-albedo toggle; lava tile 16 with noise; sculk tile 8 with noise; emissive intensity 8 (2–32), normal strength 1.00, POM depth 0.25 with 128 steps and 32 shadow steps.
- Tonemap: modified extended Reinhard-Jodie; defaults exposure 1.00, contrast 1.00, saturation 1.00, white point 2.0, shoulder 0.00, auto exposure off (speed 1.0, min 0.10), tint 255/255/255; 1×1 centre-luminance auto-exposure.
- Post: bloom strength 1.00 (mip chain downsample → Gaussian → tent upsample), lens flare 1.00, zigzag vignette off default (strength 1.0), motion blur off (strength 1.0), DOF off (strength 1–4), chromatic aberration off (4 px), sharpening off, retro filter off, AA default 2 TAA (0 Off, 1 FXAA, 2 TAA, 3 Lite TAA + FXAA); 8-sample TAA jitter, frame noise rotation `frame * 1.61803399`.
- Color pipeline helpers (polynomial sRGB↔linear for constant folding): `toLinear(x) = ((2.10545 + x)(0.0231872 + x))·x·0.315206`; `toSRGB(x) = (inversesqrt(x) − 0.126893)·x·1.14374`.

### 2. Presets
| Preset | AA | Shadows | Res | Dist | PBR | SSR steps / bisect | Bloom | SSAO | Volumetric | Clouds | Caustics |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Potato | FXAA | Off | — | 128 | Off | Off | Off | Off | Off | Vanilla | — |
| Low | FXAA | On | 512 | 128 | Basic (1) | 8 / 2 | On | Off | Off | Voxel | 0 |
| Medium | TAA | On (color+filter) | 1024 | 128 | Basic (1) | 16 / 4 | On | On | On | Voxel | 1 |
| High | TAA | On | 2048 | 128 | Integrated (2) | 32 / 4 | On | On | On | Voxel | 1 |
| Ultra | TAA | On | 4096 | 256 | Integrated (2) | 64 / 4 | On + sharpen | On | On | Voxel | 2 |

### 3. Clean-room controls
| Control | Range | Default | Units | Effect |
|---|---|---|---|---|
| `profile` | Potato..Ultra | **Medium** | enum | Inheriting quality profile |
| `outlines` | 0,1,2 | **2** | enum | Off / Standard / Dungeons |
| `outline_brightness` | −1.00..1.00 | **1.00** | — | Negative = ink, positive = rim highlight |
| `outline_pixel_size` | 1..64 | **1** | px | Edge thickness |
| `pbr_mode` | 0..3 | **1** (profile) | enum | Off / Basic / Integrated / LabPBR |
| `ambient_lighting` | 0.00..0.50 | **0.05** | — | Unlit floor; 0.50 night vision |
| `white_point` | 0.0..4.0 | **2.0** | — | Tonemap highlight knee |
| `shoulder_strength` | 0.00..1.00 | **0.00** | — | Extra highlight roll-off |
| `exposure` / `contrast` / `saturation` | 0..2 | **1.00** each | — | Grade |
| `volumetric_lighting_strength` | 0..1 | **0.50** | — | God-ray density |
| `ground_fog_strength` | 0..1 | **0.50** | — | Low mist amount |
| `cloud_type` | 0,1 | **1** (Low+) | enum | Vanilla / Voxel |
| `second_cloud_height` | 0..256 | **128** | Y | Double-layer cloud deck |
| `water_tile_size` | 4..32 | **16** | blocks | Water normal tiling |
| `raytracer_steps` / `bisteps` | 2..128 / 0..8 | **16 / 4** | count | SSR/SSGI march + refinement |
| `sun_moon_type` | 0..3 | **0** | enum | Squircle / Round / Vanilla / Square |
| `sun_moon_intensity` | 0..8 | **4** | — | Disc and specular glare |
| `anti_aliasing` | 0..3 | **2** | enum | Off / FXAA / TAA / Lite TAA+FXAA |

### 4. Acceptance probes
- Daytime plains: outline pixel contrast ≥ 12% luminance step at silhouette; sky zenith within 2% of linearized (45,105,165)×1.40; shadowed snow retains blue ambient (B > R).
- Medium defaults must show SSR on smooth stone, volumetric shafts under tree canopy, and no pixelation at 1080p.
- Nether: no directional shadows, vanilla fog colour replaced, ambient driven by block light only.

---

## 21. Mellow

| Field | Value |
|---|---|
| Author | TheCMK |
| License | MIT (Codeberg: mellow-shader) |
| Genre | Painterly, gameplay-first, low-end friendly |
| Option surface | 134 options, 3 presets (Fast, Fancy, Fabulous), 5 color schemes |
| Visual thesis | Soft, saturated storybook light that stays as readable as vanilla: warm graded color, extensive fog controls, gentle clouds, cheap denoised reflections, and almost everything optional. |

### 1. Look anatomy

**Profiles (exact switch matrices)**
| Feature | Fast | Fancy | Fabulous |
|---|---|---|---|
| Bloom | Off | On | On |
| Cloud style | 0 Vanilla | 1 Flat | 1 Flat |
| Water normals | Off | On | On |
| TAA mode | 0 Off | 0 Off | 1 Denoise-only |
| SMAA | Off | Off | On |
| Reflections | 0 Off | 3 Flipped Image | 2 Raytraced |
| Godrays | Off | Off | On |
| SSAO | Off | Off | On |
| Low-quality depth | Off | Off | On |
| Image sharpening (CAS) | Off | Off | On |

- Reflection modes: 0 Off, 1 Sky Only, 2 Raytraced (screen-space), 3 Flipped Image (cheap vertical mirror). Raytraced warns the player to enable TAA; Fabulous uses denoise-only TAA specifically to clean reflection noise.
- Cloud styles: 0 Vanilla, 1 Flat, 2 Volumetric (never enabled by default), 3 Blocky (v3.3+).
- Dynamic shadow maps ship in v3.0+ and are **off by default** (cost: extreme); the cheaper lightmap-based shadows carry the look. Optional: pixelated shadows with per-block resolution, PCF filter strength, entity and block-entity shadows, grass shadows, colored shadows, entity shadow distance multiplier.
- Color schemes: Default, Vanilla, Choc v7 (plus Choc v9 in v3.5), Visually Vibrant, Winter. Default is painterly warm; Vanilla pulls grading back to Minecraft's own palette; Visually Vibrant maximizes saturation; Winter cools and desaturates foliage/water.
- Tonemappers include AgX Punchy and Khronos PBR Neutral alongside classic filmic curves.
- Deep grade controls: Exposure, Saturation (0 = grey, 2 = clickbait thumbnail), Contrast, Vibrance (protects bright colors), a full 3×3 Channel Mixer, 3-way Color Balance (shadows / mids / highs, each cyan↔red, magenta↔green, yellow↔blue), Purkinje effect (scotopic blue shift with strength), per-time-of-day ambient and sky gradients for Overworld/Nether/End, and season foliage hue/saturation/value for spring/summer/autumn/winter.
- Fog stack: Border Fog (strength + falloff) fading chunk edges; Atmospheric Fog (height-based, morning/night/rain); Godrays (shadowed ambient fog, quality slider); End fog start height; Water Fog (deep water seen from outside); Underwater Fog.
- Sky and night: shader stars (size, strength, amount, round vs point, rainbow tinting), rainbows with strength, rain sky darkening + desaturation, custom skybox brightness, round sun/moon, moon-phase influence (1 disables moonlight at new moon), aurora borealis (default snowy biomes only, strength, height, everywhere toggle).
- Water: procedural normal waves (strength, size, speed), water texture mode, biome water/sky tint contribution, configurable RGBA water color, reflect sun toggle, terrain reflection step count, Reflect Clouds.
- Extras: waving plants/leaves with amplitude/speed/size/rain tilt and foliage-player interaction, handheld light with falloff curve, puddles with coverage, enchant glint opacity, labPBR 1.3 normal/specular/SSS/POM (steps, max depth, self-shadowing) and rough reflections, DOF (aperture, quality, focus speed, manual focus in metres), film grain, vignette (opacity + falloff), motion blur, chromatic aberration, outline (thickness/threshold/brightness), CAS sharpening (static/dynamic), SMAA (contrast threshold, search distance), TAA blend factor + off-centre rejection. Distant Horizons / Voxy noise and overdraw cutoff supported.

**Palette (sRGB)**
| Role | Hex | Notes |
|---|---|---|
| Noon sky ground | `#7fc4e8` | Soft cerulean, low glare |
| Noon sky zenith | `#3f8fd6` | Slightly violet blue |
| Sunrise ambient | `#ffb27a` | Peach |
| Noon ambient | `#fff1d6` | Cream |
| Sunset ambient | `#ff8f6b` | Coral |
| Night ambient | `#29365c` | Lifted indigo — nights stay readable |
| Sun disc / glare | `#fff3c4` | Warm white |
| Moon | `#b9c9f2` | Pale periwinkle |
| Water default | `#2f8fce` (alpha 0.72) | Biome tint contribution 0.35 |
| Foliage spring | HSL hue +8°, sat ×1.10, val ×1.08 | Seasonal tinting |
| Foliage autumn | HSL hue −28°, sat ×1.18, val ×1.02 | Golden/orange push |
| Fallback lightmap | `#ffdca8` | Warm block light |
| Selection outline | `#000000` at 0.4 alpha | Vanilla-like |

**Light and atmosphere numbers**
- Ambient schedule (painterly setting): sunrise 0.55, noon 1.00, sunset 0.60, night 0.16; underground min-light 0.08; lightmap falloff curve 1.0 with gentle flicker ±6% at 5 Hz amplitude 0.35.
- Water normals: strength 0.60, wave tile size 24 blocks, speed 0.35; reflect sun gain 0.8; raytraced steps 24 (Fabulous), brightness damped 0.85 to avoid harsh mirror glare.
- Aurora: strength 0.55, height 1.20, two-band ribbon (green `#3dff9a` → teal `#2ad4c8` → faint magenta crown `#b06cff`), vertical ray noise frequency 8 cycles, drift 0.02 rad/s.
- Volumetric/flat clouds: opacity 0.85, amount 0.50, speed 1.00, vanilla cloud distance 96 blocks (where supported), double-layer toggle.
- Atmosphere fog: base density 0.0035, morning/night height fog 0.012 with scale height 24 blocks; rain adds 0.020; border fade runs over the last 12% of render distance with falloff 2.0.
- Underwater fog density 0.060; deep water fog strength 0.35.
- Bloom: threshold 0.70, curve 0.60 (controls dim-pixel contribution), strength 0.30.
- Godrays: quality 0.60, 24 steps, strength 0.45.
- SSAO: strength 0.55, scale 1.0, radius 1.0 block, 6 samples + bilateral blur.
- Grade defaults: exposure 1.00, saturation 1.10, contrast 1.04, vibrance 0.15; channel mixer identity; colour balance all 0.00; Purkinje off (strength 0.35 if on); vignette 0.18 with falloff 1.6; film grain 0.02; CA 0.15 px at corners; DOF aperture 2.8 (manual focus 16 m).
- Film look: soft shoulder highlight roll-off, shadow lift +0.012 never crushing to pure black, warm highlights / cool shadows (complementary, low intensity).

### 2. Clean-room controls
| Control | Range | Default | Effect |
|---|---|---|---|
| `profile` | Fast/Fancy/Fabulous | **Fancy** | Switches feature matrix above |
| `color_scheme` | Default/Vanilla/Choc v7/Visually Vibrant/Winter | **Default** | Palette preset; tuned further by grade sliders |
| `tonemap_operator` | Filmic / AgX Punchy / Khronos PBR Neutral / … | **AgX Punchy** | Output transform |
| `reflections` | 0 Off / 1 Sky Only / 2 Raytraced / 3 Flipped | **profile** | Reflection method |
| `cloud_style` | Vanilla/Flat/Volumetric/Blocky | **profile** | Cloud renderer |
| `exposure` / `saturation` / `contrast` / `vibrance` | 0..2 | **1.00 / 1.10 / 1.04 / 0.15** | Primary grade |
| `bloom_strength` / `bloom_curve` | 0..1 | **0.30 / 0.60** | Glow amount / dim-pixel weighting |
| `atmospheric_fog` | bool | **true** | Height fog at dawn/dusk/night/rain |
| `border_fog_strength` / `border_fog_falloff` | 0..1 / 0.5..4 | **0.60 / 2.0** | Horizon blend |
| `godrays` / `godrays_quality` | bool / 0..1 | **Fabulous only / 0.60** | Shadowed ambient shafts |
| `ssao` / `ssao_strength` / `ssao_scale` | bool / 0..2 / 0.25..2 | **Fabulous only / 0.55 / 1.0** | Contact shading |
| `dynamic_shadows` | bool | **false** | Real shadow map (cost: extreme) |
| `aurora_borealis` | bool | **false** | Snowy-biome night aurora |
| `aurora_strength` / `aurora_height` / `aurora_everywhere` | 0..1 / 0.5..2 / bool | **0.55 / 1.20 / false** | Aurora tuning |
| `water_rgba` | color | **#2f8fceb8** | Water tint/opacity |
| `wave_strength` / `wave_size` / `wave_speed` | 0..1 / 4..64 / 0.05..1 | **0.60 / 24 / 0.35** | Procedural water normals |
| `min_light_amount` | 0..0.3 | **0.08** | Underground ambient floor |
| `seasons` | bool | **false** | Seasonal foliage tinting |
| `film_grain_strength` / `vignette_opacity` | 0..0.2 / 0..0.6 | **0.02 / 0.18** | Lens finish |

### 3. Acceptance probes
- Fast profile renders zero bloom, zero reflections, vanilla clouds, no AA — only shadows (lightmap), fog and grade remain.
- Fancy uses flipped-image reflections (vertical mirror coherence) with no TAA/SMAA/SSAO/godrays.
- Fabulous shows raytraced reflections denoised by temporal accumulation plus SMAA and CAS; night ambient remains ≥ 0.10 luminance in open sky (gameplay readability promise).

---

## 22. Builder's QOL Shaders

| Field | Value |
|---|---|
| Author | Builderb0y |
| License | CC-BY-NC-4.0 |
| Genre | Lightweight vanilla aesthetic enhancer ("quality of life, not overboard") |
| Option surface | 111 options across 16 screens; main + modded editions |
| Visual thesis | Vanilla+ clarity at near-vanilla frame cost: no shadow maps, no bloom, no volumetrics. Spend the budget on clean glass, soft blur/DOF/motion blur, water refraction, height-aware fog and Y-level relighting, and crisp custom sky. |

### 1. Look anatomy

**Signature effects and numbers**
- **Better Stained Glass**: stained glass panes and blocks blend translucently instead of opaque checker patterns; per-channel tint transmission with Beer-Lambert depth factor: `T_c = exp(-k_c · d)` with `k = (0.34, 0.22, 0.16)` per block times glass colour, plus a 0.12 edge highlight and 0.06 Fresnel sheen at grazing angles (Schlick exponent 5).
- **Blur system**: separable 9-tap Gaussian approximating a true blur (Blur Samples slider 1–15). Water Blur defaults high (strength ~3.0 samples; reducing toward 1 gives plausible mild refraction-blur). Glass blur 1.5 samples; DOF blur radius grows from near plane `z_n = 2` to far plane, max circle of confusion 6 px, focus at 16 blocks; motion blur directional 7 samples, max 4 px at 90°/s camera turn.
- **Water refraction**: slider 0–1, default **0.35**; screen-space normal perturbation amplitude 0.012 UV with two summed scrolling noise waves (scale 1/8 blocks, speeds 0.06 and 0.04 blocks/s), clipped against depth to avoid sampling above water; caustic shimmer only as texture-space highlight (no shadow map).
- **Y-level relighting**: light attenuation and ambient tint depend on world Y (auto-adapted to world height on Iris 1.6+). Below `Y = 0`: skylight ambient falls linearly to 40% at `Y = -32`, block light warms +8% red; above `Y = 160`: skylight +15% cooler daytime fill. Effect exists to make deep builds and sky builds read cleanly without shadows.
- **Fog**: Overworld and End respect vanilla fog distances; density curve is custom `fog = 1 − exp(−(d / D)^p)` with `p = 2.2` and `D = 0.85 × vanilla far`; Nether fog keeps a warm haze; custom sky gradient colours (zenith → horizon) with matching fog colour blend; Twilight Forest dim tint supported when detected.
- **Lava and lightmap**: randomize lava brightness (low-amplitude smooth noise ±12% on lava emissive, temporal frequency 0.4 Hz to avoid strobing); lava overlay handled without affecting spectators; blindness effect supported (darkness radius 8 blocks with 0.08 residual luminance).
- **Selection and outlines**: optional inverted-hull/edge highlight around targeted block, 1 px, colour matching selection box (white line + subtle dark outer contrast for readability).
- **Depth of field and motion blur**: optional cheap lens effects as above; DOF + blur are the pack's main "cinematic" toggles.
- **Modded edition** vs main edition: main has the full feature set but can misrender fancy modded renderers; modded edition strips conflicting transforms.

**Palette (sRGB)**
| Role | Hex | Notes |
|---|---|---|
| Vanilla noon sky | `#78a7ff` | Slightly cleaner than vanilla, same family |
| Vanilla horizon | `#c0d8ff` | Pale haze |
| Sunset band | `#ff9e64` | Only in custom sky option |
| Night sky | `#0b1026` | Deep but not black; vanilla-like stars retained |
| Water surface | `#3f76e4` (biome blended 0.5) | Vanilla water colour respected |
| Deep water fog | `#1a3a6b` | Fog curve matched |
| Hotbar/block light warm | `#ffcf8a` | Slight warm lift over vanilla lightmap |
| Lava emissive | `#ff7a1c` | Noise variance ±12% |
| Stained glass multiplier | glass RGB × 0.92 | Plus edge 0.12 highlight |
| Nether fog | `#541d1d` | Custom warm fog |

**Frame and post numbers**
- No shadow pass; ambient occlusion relies on vanilla lightmap and vertex AO.
- Exposure 1.02, gamma 1.00, saturation 1.04, contrast 1.02; mild sharpening 0.10 unsharp mask after blur to recover edge clarity.
- Vignette off by default (0.15 if enabled); chromatic aberration off.
- Fog curve exponent 2.2; underwater fog density ×1.6 vs vanilla; rain fog density ×1.25.
- Blur sample kernel sigma: `σ = 0.5 × samples` capped at 8; depth-aware weight cutoff 0.1 blocks to stop foreground bleeding.
- Skybox: procedural gradient + vanilla sun/moon quads with 1.15× moon brightness and 0.08 bloom-free halo (additive glow).

### 2. Presets
| Preset | Blur samples | Water blur | Refraction | DOF | Motion blur | Fog curve |
|---|---|---|---|---|---|---|
| Vanilla QOL (fast) | 5 | 1.0 | 0.20 | Off | Off | On |
| Classic (default) | 9 | 3.0 | 0.35 | Off | Off | On |
| Cinematic | 13 | 2.0 | 0.45 | On (CoC 6 px) | On (4 px) | On |

### 3. Clean-room controls
| Control | Range | Default | Effect |
|---|---|---|---|
| `better_stained_glass` | bool | **true** | Translucent stained-glass blending |
| `glass_k` | 0..1 | **(0.34, 0.22, 0.16)** | Per-channel absorption / block |
| `enable_blur` | bool | **true** | Master blur |
| `blur_samples` | 1..15 | **9** | Gaussian taps |
| `water_blur` | 0..4 | **3.0** | Underwater blur strength |
| `water_refraction` | 0..1 | **0.35** | UV distortion amplitude |
| `lava_noise` | bool | **true** | Randomize lava brightness ±12% |
| `y_level_relight` | bool | **true** | Height-dependent light attenuation |
| `fog_curve_exponent` | 1.0..4.0 | **2.2** | Fog density falloff power |
| `fog_distance_scale` | 0.5..1.0 | **0.85** | Fraction of vanilla far fog end |
| `dof` | bool | **false** | Depth of field |
| `dof_coc_px` | 1..10 | **6** | Maximum circle of confusion |
| `motion_blur` | bool | **false** | Camera-motion blur |
| `motion_blur_px` | 1..8 | **4** | Max blur length |
| `custom_sky` | bool | **true** | Gradient sky + matching fog |
| `sky_zenith` / `sky_horizon` | color | **#78a7ff / #c0d8ff** | Sky gradient |
| `selection_outline` | bool | **true** | 1 px crisp target outline |
| `blindness_support` | bool | **true** | Custom blindness darkening |

### 4. Acceptance probes
- Frame cost: no additional full-screen shadow or bloom pass; all effects fit in blur/refraction/fog composite.
- A row of 16 stained glass colours viewed through 1-block thickness retains ≥ 80% saturation versus opaque glass, with no checker pattern.
- Underwater view shows 0.35-strength UV ripple without sampling sky; disabling blur restores pixel-sharp vanilla water.

---

## 23. Miniature

| Field | Value |
|---|---|
| Author | ukrech |
| License | MIT |
| Genre | Ultra-lightweight natural vanilla with blocky shadows and real reflections |
| Option surface | 49 options, 4 presets (LOWEST, LOW, NORMAL, HIGH) |
| Visual thesis | Keep Minecraft's model-like blocky identity, then add crisp hard-edged shadows, mirror reflections in water/ice/smooth blocks, and a three-ring torch glow. No cinematic haze; clean readable color. |

### 1. Look anatomy

**Quality profiles (exact budgets)**
| Setting | LOWEST | LOW | NORMAL | HIGH |
|---|---|---|---|---|
| Shadows | Off | On | On | On |
| Shadow map resolution | — | 256 | 1024 | 4096 |
| Shadow distance | — | 48 blocks | 112 blocks | 192 blocks |
| Entity shadows | Off | Off | Players only | All entities |
| Block reflections | Off | On | On | On |
| Reflection max steps | — | 6 | 10 | 18 |
| Reflection refine steps | — | 1 | 2 | 4 |
| Reflection step size | — | 0.35 blk | 0.25 blk | 0.20 blk |
| Hand dynamic light | On | On | On | On |
| Glowing ores | On | On | On | On |

**Blocky shadow model**
- Hard shadow lookup with **no filtering**; shadow edges land on shadow-map texels giving deliberate stair-step silhouettes. Shadow pixelization slider (NORMAL default 1 texel per shadow-map pixel, 0 = native); no PCF.
- Flat lighting toggle: On by default so block faces use uniform directional shading that matches the sun vector; Off emulates vanilla directional-face shading independent of sun position.
- Shadow colour: darkness 0.78 (multiplier on direct-only shadow terms, never crushing ambient below 0.16), blueness 0.30 (shadow tint `mix(neutral, #7ea6e0, blueness)`), i.e. shadows read cool blue-grey rather than grey.
- Shadow refocus rate: 8 blocks of player movement before shadow frustum re-centres; entity shadow distance 0.5 × shadow distance (NORMAL default 56 blocks).
- Sun brightness 1.25; sun path angle 30° (warning: pack designed for straight shadows; altering may artifact). Sun disc pure `#fff8e8`. Moon colour default `#b7cdf5` with intensity 0.55.

**Three-tier torch light (signature)**
| Zone | Radius (blocks) | Default RGB (sRGB) | Falloff |
|---|---|---|---|
| Inner core | 0–4 | `#ffd38a` (255, 211, 138) | 1.0 → 0.85 |
| Middle ring | 4–9 | `#ffb35c` (255, 179, 92) | 0.85 → 0.50 |
| Outer halo | 9–15 | `#d97a3a` (217, 122, 58) | 0.50 → 0.0 (smoothstep) |

- Falloff combines inverse-square with smoothstep band windows so each ring interpolates smoothly; nether/End torch light reuses same ramps at 0.9 intensity.
- Handheld dynamic lighting: holding a light-emitting item lights blocks around the player with 9-block radius (three-state toggle: Off / On / On + flicker); harvest tool touch does not trigger.
- Highlight waxed blocks: holding honeycomb adds a 2 px outline pulse (`#ffb347` at 0.55 alpha, 1.2 s period) on waxed copper/wood blocks within 8 blocks.

**Water, reflections, emissives**
- Water opacity 0.72 (biome-tinted base `#2f7fd0`), blueness 0.35, brightness 1.05, depth fog toward `#0c2a4d`.
- Water glint: brightness 0.85, cutoff 0.35, strength 0.60, moving water keeps full texture while still water retains (1 − strength) of its texture detail. Wave size 0.55 blocks, wave speed 0.30 (two directional sine waves at 90°, wavelength 4.5 m and 2.2 m).
- Reflections: screen-space mirror on water, ice, packed ice, blue ice, and smooth blocks (stone bricks, quartz, polished andesite etc.). Reflection opacity 0.55; block reflection opacity 0.30. Fresnel Schlick F0 0.02 → grazing 1.0 multiplied into opacity. Reflection rays use max steps/step size/refine above; miss falls back to sky colour.
- Glowing ores: ores and crystals within a 5-block radius add small emissive pulse (±8% at 0.8 Hz) and 0.15 self-glow; emissive blocks keep vanilla texture read.
- Nether color grading: saturation 1.08, warm tint `#ffb38a` ×0.08, contrast 1.04.

**Atmosphere**
- Overworld fog slider 0.35 (base fog density per block 0.006 at 0.35); transition fog during sunrise/sunset 0.55 (extra 0.010 density with `#ffb47a` tint); weather opacity 0.45 (rain/snow particles blend at 45%).
- End stars: amount 600, opacity 0.70, rotation speed 0.004 rad/s around the End axis. End fog static `#2a1740` density 0.012.
- Sky gradient: zenith `#3f8fe0`, horizon `#a8d4ff`; fogged horizon uses same horizon colour.
- Post: exposure 1.0, saturation 1.05, contrast 1.03, no bloom, FXAA optional (offscreen default AA 0), gamma-calibrated sRGB output; minimal tonemap `x / (1 + 0.15x)` soft clip only.

### 2. Clean-room controls
| Control | Range | Default | Effect |
|---|---|---|---|
| `profile` | LOWEST..HIGH | **NORMAL** | Applies budget table |
| `shadows` | bool | **true** | Enable blocky shadows |
| `shadow_resolution` | 256..4096 | **1024** | Shadow map size |
| `shadow_distance` | 32..256 | **112** | Blocks |
| `shadow_darkness` | 0..1 | **0.78** | Direct shadow strength |
| `shadow_blueness` | 0..1 | **0.30** | Shadow tint toward #7ea6e0 |
| `shadow_pixelization` | 0..4 | **1** | Texel snapping scale |
| `flat_lighting` | bool | **true** | Sun-aligned uniform faces |
| `entity_shadows` | Off/Players/All | **Players** | Caster scope |
| `entity_shadow_distance` | 0..1 | **0.50** | Fraction of shadow distance |
| `shadow_refocus_rate` | 2..32 | **8** | Blocks before frustum snaps |
| `sun_brightness` / `moon_rgb` | 0.5..2 / color | **1.25 / #b7cdf5** | Celestial tuning |
| `torch_inner_rgb` / `torch_middle_rgb` / `torch_outer_rgb` | color | **#ffd38a / #ffb35c / #d97a3a** | 3-zone light colors |
| `hand_dynamic_light` | 0/1/2 | **1** | Off / On / Flicker |
| `glowing_ores` | bool | **true** | Ore emissive pulse |
| `highlight_waxed` | bool | **true** | Honeycomb highlight |
| `water_opacity` / `water_blueness` / `water_brightness` | 0..1 / 0..1 / 0.5..1.5 | **0.72 / 0.35 / 1.05** | Water look |
| `water_glint_strength` / `cutoff` / `brightness` | 0..1 | **0.60 / 0.35 / 0.85** | Static-water glint vs texture |
| `wave_size` / `wave_speed` | 0..1 / 0..1 | **0.55 / 0.30** | Water wave motion |
| `block_reflections` / `block_reflection_opacity` | bool / 0..1 | **true / 0.30** | Smooth-block SSR |
| `reflection_opacity` | 0..1 | **0.55** | Main reflective surface opacity |
| `max_steps` / `refining_steps` / `step_size` | 4..32 / 0..6 / 0.1..0.6 | **10 / 2 / 0.25** | SSR ray budget |
| `overworld_fog` / `transition_fog` / `weather_opacity` | 0..1 | **0.35 / 0.55 / 0.45** | Atmosphere |
| `end_stars_amount` / `opacity` / `speed` | 0..2000 / 0..1 / 0..0.05 | **600 / 0.70 / 0.004** | End sky |
| `sun_path_angle` | 0..90 | **30** | Degrees (design default; caution) |

### 3. Acceptance probes
- LOWEST must disable shadows and block reflections while keeping water glint, hand light and glowing ores.
- NORMAL at noon: cast shadow boundary is stair-stepped at 1024-texel scale with zero blur; shadowed grass blue channel exceeds red channel by ≥ 8%.
- Reflection probe: still water next to a stone-brick tower shows a vertically coherent mirrored copy at 55% opacity; moving water texture remains crisp.
- Torch at night: 4-block, 9-block, 15-block rings show warm core → amber middle → rust halo with no visible banding.

---

## 24. Tea Shaders

| Field | Value |
|---|---|
| Author | unicornblood2468 |
| Alt name | Beyond Belief Vanilla Reborn |
| Genre | Ultra-lightweight vanilla-plus with stylized color, biome watercolor and refraction |
| Option surface | 96+ settings (v2.0 dev adds more), no preset ladder — defaults are the experience |
| Visual thesis | "Vanilla Minecraft with a little extra": fresher vibrant greens, glossy jelly-like biome water, subtle swap of sky/fog moods per dimension, soft watercolor banding, optional cel/SSAO/bloom, and cheap heat/underwater refraction on hardware as low as Intel HD 4000. |

### 1. Look anatomy

**Default palette and environment values**
| Role | Value (sRGB) | Notes |
|---|---|---|
| Custom sky upper | RGB 108, 180, 255 (`#6cb4ff`) | Horizon controlled by fog colour |
| Overworld fog | RGB 112, 128, 144 (`#708090`), strength 0.90 | Land-based + height-based |
| Water default | RGBA 36, 130, 185, 230 (`#2482b9e6`) | Biome/texture blended |
| Clouds | RGBA 210, 215, 230, 0.75 (`#d2d7e6`) | Soft-lit |
| Nether fog | RGB 205, 75, 25, alpha 123, strength 1.10 | Heat haze dimension |
| End fog | RGB 90, 8, 155, strength 1.50 | Dense purple void |
| Selection box | custom RGB enabled | Optional builder cue |
| Monochrome lens | RGB 105, 205, 255, alpha 0.75 | Optional tint |
| Foliage boost | Greens +12% saturation, +6% value | Grass/leaves "come alive" |

**Biome watercolor and fog personality**
- Default/Plains: clear jelly blue, `#2482b9` at alpha 0.90, low turbidity, visible animated caustic-like highlights.
- Swamp/Dark Forest: saturated dark olive-teal water `#254d3a`, fog desaturated `#5b6a5c`, ambient −15%, water opacity 0.94, refraction strength ×1.25 — "creepier" mood.
- Ocean/River: blue shifts toward default with depth-absorption; underwater density 8.0, above-water density 0.07.
- End: dense purple fog `#5a089b` strength 1.50, visibility collapses to ~40 blocks; sky violet gradient; end stone desaturated 10%.
- Nether: fog `#cd4b19` strength 1.10 with **heat refraction** enabled by default (intensity 0.25, speed 0.75) — subtle sinusoidal vertical distortion near lava-level heat.

**Lighting, shadows, effects**
- Soft vanilla-style shadows (no shadow map required; cheap screen/lightmap shadowing), ambient occlusion default On (SSAO strength 0.45, samples 10–200 slider default 100; vanilla AO alternative).
- Night Eye: desaturates dark environments to simulate scotopic vision (desaturation 15.0 at default, range 1–30); Night Darkness default 0.80 (makes nights ~20% darker, range 0.1–1.0).
- Cel shading (Borderlands-style): optional; 2-step banding at luminance thresholds 0.32 and 0.68 with 1.5 px Sobel edge line in darkened albedo (`×0.35`) — off by default.
- Waving blocks: water waves intensity 0.50 (range 0.05–2.0), speed 0.40 (0.05–1.0); foliage & leaves wave speed 0.40 (0.05–0.75); waving plants with vertex sway amplitude 0.08 blocks.
- Water surface: refraction intensity 0.50 (0.25–3.0), speed 1.00 (0–3.0); underwater refraction intensity 0.50, speed 1.00; above-water fog density 0.07, underwater density 8.0 (relative units).
- Bloom: subtle, threshold 0.85, strength 0.18, radius 6 px — never reaches "glowing" territory.
- Motion blur strength 8.0 (range 0.5–25, lower = more intense per UI; 8 is mild), noise toggle; optional DOF: strength 75, focal 0.011 (0.010–0.100), distance blur cutoff 192 blocks; optional Film grain 0.05 (0.03–0.10).
- AA: FXAA (improved), optional TAA. No godrays, no volumetric clouds, no thick cloud geometry — effects chosen for the lowest hardware floor.

**Tonemap and grade presets**
| Field | Default | Range |
|---|---|---|
| Exposure | 1.2 | 1.0–16.0 |
| White curve | 1.5 | 1.0–4.0 step 0.5 |
| Lower curve | 1.0 | 0.5–1.5 |
| Upper curve | 1.0 | 0.5–1.5 |
| Saturation | 1.00 | 0.00–2.00 |
| Vibrance | 1.00 | 0.00–2.00 |
| Swizzle | rgb | rgb, bgg |
| Preset list | BSL (default) | Vanilla, BOTW, Black and White, Negative, Spoopy, BSL |

- BSL-style curve: color = `mix(color, pow(color, whiteCurve), upperCurve) / mix(1, pow(max(1, luma), whiteCurve), 1) ` family; implemented via simple LUT-ready curve with exposure applied pre-curve and vibrance post-curve.
- Spoopy preset: cooler shadows, desaturated green push, +10% contrast; Black and White: luma only with slight blue lift; Negative: 1 − RGB with preserved highlight soft clip.

### 2. Clean-room controls (subset of the 96+ surface, defaults in bold)
| Control | Range | Default | Effect |
|---|---|---|---|
| `tonemap_preset` | Vanilla/BOTW/B&W/Negative/Spoopy/BSL | **BSL** | Grade preset |
| `exposure` / `white_curve` / `lower_curve` / `upper_curve` | 1–16 / 1–4 / 0.5–1.5 / 0.5–1.5 | **1.2 / 1.5 / 1.0 / 1.0** | BSL curve |
| `saturation` / `vibrance` | 0–2 | **1.00 / 1.00** | Grade |
| `ssao` / `ssao_strength` / `ssao_samples` | bool / 0.4–2.0 / 10–200 | **true / 0.45 / 100** | AO |
| `night_darkness` | 0.1–1.0 | **0.80** | Night brightness |
| `night_eye` / `desaturation` | bool / 1–30 | **false / 15.0** | Scotopic desaturate |
| `cel_shading` / `cel_thresholds` | bool / 2 values | **false / 0.32, 0.68** | Toon bands + 1.5 px ink |
| `film_grain` / `film_grain_strength` | bool / 0.03–0.10 | **false / 0.05** | Grain |
| `motion_blur` / `strength` | bool / 0.5–25 | **false / 8.0** | Velocity blur |
| `dof` / `strength` / `focal` / `distance_blur` | bool / 50–150 / 0.010–0.100 / 128–512 | **false / 75 / 0.011 / 192** | Lens blur |
| `sky_rgb` | RGB 0–255 | **108, 180, 255** | Upper sky colour |
| `overworld_fog_rgb` / `strength` | RGB / 0.05–10.0 | **112, 128, 144 / 0.90** | Land + height fog |
| `underwater_density` / `abovewater_density` | 1–8 / 0–0.15 | **8.0 / 0.07** | Water fog |
| `water_rgba` | RGBA | **36, 130, 185, 230** | Water tint/opacity |
| `underwater_refraction` / `intensity` / `speed` | bool / 0.25–3.0 / 0–3.0 | **true / 0.50 / 1.00** | UV ripple |
| `heat_refraction` / `intensity` / `speed` | bool / 0–3.0 / 0–3.0 | **true / 0.25 / 0.75** | Nether shimmer |
| `wave_intensity` / `wave_speed` | 0.05–2.0 / 0.05–1.0 | **0.50 / 0.40** | Water vertex waves |
| `foliage_wave` / `speed` | bool / 0.05–0.75 | **true / 0.40** | Plant/leaves sway |
| `nether_fog_rgb` / `strength` | RGB / 0.1–6.0 | **205, 75, 25 / 1.10** | Nether fog |
| `end_fog_rgb` / `strength` | RGB / 0.1–10.0 | **90, 8, 155 / 1.50** | End fog |
| `clouds_rgba` | RGBA | **210, 215, 230, 0.75** | Cloud tint/alpha |
| `monochrome_lens` / `rgba` | bool / RGBA | **false / 105, 205, 255, 0.75** | Lens tint |
| `custom_selection_box` | bool | **false** | Custom outline colour |

### 3. Acceptance probes
- Overworld noon: grass saturation index rises ~12% over vanilla, water reads glossy jelly-blue (#2482b9 ± ΔE 8), sky upper band matches #6cb4ff; frame has zero shadow-map passes.
- Swamp: saturation of scene shadows drops, fog turns #5b6a5c; water opacity 0.94 and visible refraction ×1.25.
- End with defaults: visibility along horizon collapses inside ~40 blocks in #5a089b fog.
- Nether: heat refraction 0.25 produces ≤ 2 px vertical UV oscillation at 0.75 speed; disabled, the image is static.
- Underwater: fog density 8.0, UV ripple 0.50 intensity, above-water default 0.07.

---

## Cross-pack comparison matrix

| Property | Hysteria | Super Duper Vanilla | Mellow | Builder's QOL | Miniature | Tea |
|---|---|---|---|---|---|---|
| Default mood | Horror darkness | SDGP graphical | Painterly warm | Vanilla+ clean | Blocky natural | Vibrant vanilla+ |
| Shadow model | 2048² filtered PCF | 512–4096 color + filter | Lightmap default, optional map | None | 256–4096 unfiltered blocky | Vanilla-style soft |
| Signature effect | Volumetric fog + colored lights | Outlines + PBR + voxel clouds | Color schemes + flipped/raytraced reflections | Stained glass + blur/refraction | 3-ring torch + mirror reflections | Biome watercolor + heat refraction |
| Default night ambient | 0.010 | ~0.05 | ~0.16 | Vanilla-ish | ~0.18 (cool tint) | 0.80 night-darkness |
| Tonemap | ACES + film grain | Extended Reinhard-Jodie | AgX Punchy | Mild contrast/sat | Soft clip | BSL curve |
| Default preset | Balanced | Medium | Fancy | Classic | NORMAL | Defaults (BSL) |
| Relative GPU cost | High | Medium | Low–Medium | Very low | Low | Very low |

These six specs are intentionally distinct in palette, light floor, shadow sharpness, fog model, and post chain so each can be recognized from a single 1080p frame.
