# Iconic Shaderpack Visual Specs — Batch 1

Clean-room numeric visual specifications for six iconic Minecraft shader families. Values are normalized design targets for a Blood shaderpack implementation: color swatches, geometry sizes, optical coefficients, wave spectra, post-processing parameters, and dimension treatments.

## Evidence base and conventions

- **Read-only cache inspection (configuration defaults and aesthetic direction only):** `BSL_v10.1.1.zip` (BSL v10.1.1), `ComplementaryReimagined_r5.7.1.zip` (r5.7.1, `SHADER_STYLE=1` Reimagined), `ComplementaryUnbound_r5.7.1.zip` (r5.7.1, `SHADER_STYLE=4` Unbound), and `MakeUp-UltraFast-9.4c.zip` (v9.4c, `COLOR_SCHEME=1` New shoka). No GLSL or shader source was copied.
- **Sildur's Vibrant** and **Sildur's Enhanced Default** are not present in the cache; their sections are clean-room target specs anchored to their public family character (vivid high-energy vs. lightweight vanilla-plus).
- **Hex colors** are sRGB 8-bit display swatches (target tints or flat color outputs). Convert to linear light for shading. **Angles** are degrees, **distances** are blocks, **frequencies** are Hz unless noted, **wave scale** is cycles per block, and scalar strengths are 0–1 unless a multiplier is shown.
- **Optical coefficients** use red/green/blue absorption per block. **Shadow maps** are square unless noted.

## Cross-pack quick reference

| Pack | Look in one line | Default shadow map / distance | Exposure / Contrast / Saturation / Vibrance | Bloom | Water identity | Sun & moon | Clouds |
|---|---|---|---|---|---|---|---|
| Complementary Reimagined | Bright, clean Minecraft-plus storybook | 2048² / 192 | 1.00 / 1.05 / 1.00 / 1.00 | 0.12, threshold 0.80 | Clean turquoise, high readability | Pixel-styled, 8.5° sun / 8.0° moon | Puffy layered cumulus at Y192 |
| Complementary Unbound | Cooler semi-realistic fantasy contrast | 2048² / 192 | 1.00 / 1.05 / 1.00 / 1.00 | 0.12, threshold 0.78 | Cold deep ocean, high reflectivity | Round sun 8.1°, crescent moon | Towering volumetric cumulus at Y192 |
| BSL | Cinematic clarity, warm/cool split, rich reflections | 2048² / 256 | 1.00 / 1.05 / 1.00 / 1.00 | 1.00 strength, threshold 0.82 | Deep blue reflective water, rain puddles | Vanilla-texture default, -40° path | Dense detailed volumetric clouds |
| MakeUp UltraFast | Fast pastel-anime "New shoka" clarity | 840² / 105 | 1.00 / 1.04 / 1.08 / 1.05 | ~0.45, threshold 0.85 | Stylized teal-slate, fast raymarch | Simple disc, 6.5° sun / 6.0° moon | Static-shape drifting volumetric clouds |
| Sildur's Vibrant | Saturated, electric, high-energy storybook | 2048² / 160 | 1.05 / 1.08 / 1.20 / 1.18 | 0.38, threshold 0.72 | Tropical turquoise, strong caustics | Golden round 7.2° sun, 6.6° moon | Painted puffy cumulus with cloud shadows |
| Sildur's Enhanced Default | Lightweight vanilla-plus readability | 1024² / 96 | 1.00 / 1.03 / 1.05 / 1.04 | 0.12, threshold 0.88 | Clear vanilla-like water, gentle waves | Vanilla sun/moon art, 1.0× size | Flat/fast two-layer vanilla clouds |

---

## 1. Complementary Reimagined (r5.7.1)

**Thesis and profile.** *Minecraft-plus storybook clarity*: keep Minecraft's silhouettes and readability, then polish them with luminous skies, soft contrast, clean turquoise water, fluffy white cumulus, and golden blocklight. Default target is the **High** profile: `2048²` shadow map at `192` blocks, TAA on, FXAA on, image sharpening `5/10`, shadow smoothing `4/4`, SSAO `100%`, and neutral atmosphere/light multipliers (`1.0` across morning/noon/night/rain). Config anchors: visual style `Reimagined` (`SHADER_STYLE=1`), `sunPathRotation=0°` with perpendicular tweaks, tone-map exposure `1.00`, contrast `1.05`, saturation `1.00`, vibrance `1.00`, dark desaturation `0.25`, bloom `0.12`, shadow distance `192`, cloud/water caustic/sun-moon/aurora/rainbow styles selected by the Reimagined family.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#3B5E9C` | `#FFB27A` | `#FFD2A1` | `#7E8FC8` | `#E8B79B` | `#2E8FB5` |
| Noon | `#2F6FD0` | `#8CC8F0` | `#FFF4DC` | `#9EC7F2` | `#A9D3F2` | `#2AA6C8` |
| Sunset | `#3B4A8F` | `#FF8A4C` | `#FFB36B` | `#A57EA8` | `#F29B6B` | `#3B6FA0` |
| Midnight | `#08142E` | `#1E355C` | `#B8CBFF` | `#2A3F66` | `#182C4C` | `#12365A` |
| Rain | `#4A5C72` | `#8B9AAB` | `#C5D2E0` | `#66788D` | `#7C8D9F` | `#315A6E` |

### Sun, moon, and sky

- **Sun:** pixel-styled, vanilla-like sun art with shader lift; angular diameter `8.5°`, core `#FFF6D8`, limb `#FFC56B`, output scale `4.5×`. Horizon fade over the last `12°`; rain opacity `×0.20`.
- **Sun halo:** inner `14°` `#FFD98A` at alpha `0.30`, mid `24°` `#FFC27A` at `0.14`, outer `42°` `#FFA76A` at `0.05`; Mie forward-scatter lobe `g=0.72`, exponent `8`.
- **Moon:** pixel-textured, angular diameter `8.0°`, core `#DDE6FF`, limb `#93A9D8`, brightness `4.5×`; phase contrast `1.00 / 0.85 / 0.60` for full/partial/dark; halo `11°` `#AFC6FF` at `0.18` and `26°` `#7E93D8` at `0.06`.
- **Sky orientation and night details:** sun path rotation `0°`; star count `2800` with magnitudes `3–6`, twinkle `0.25 Hz`; aurora style 1 (green `#6BFFB0` → violet `#7A5CFF`, cold clear nights only); rainbow style 1 after rain (arc radius `42°`, band width `3.0°`, opacity `0.28`); night nebula off by default; moon-phase influence on reflections.

### Clouds

- Reimagined style 1: layered puffy cumulus. Base altitude `192`, vertical stretch `4.2` (tallness `8.4`), roundness `0.125`, coverage `0.52`, density `0.42`, horizontal scale `1/96` blocks⁻¹, speed `1.0×` (~`2.0 blocks/s`), opacity `0.88`, detail `3` octaves, forward scattering `0.55`, silver lining `0.65`. Cloud-reveal hole around the sun/moon `1.0`; floor fade below `Y=48`.
- **Cloud lit/shade pairs:** dawn `#FFD1A8` / `#C47C92`; noon `#FFF5E6` / `#8FA6C9`; sunset `#FFAE7A` / `#9A668F`; midnight `#41557C` / `#18263F`; rain `#8592A2` / `#3F4B5C`. Cloud shadows off by default.

### Water

- **Colors and clarity:** shallow `#4AC4E0`, mid `#168CAB`, deep `#0B4E72`; absorption RGB `(0.045, 0.110, 0.075) /block`; Secchi clarity `20` blocks; alpha `0.62` shallow → `0.82` deep; bright-cave-water boost `1.0`.
- **Fresnel and reflection:** F0 `0.020`, Schlick exponent `5.0`, grazing reflectance cap `0.55`; reflection strength `0.65`, SSR raymarch quality 2 (`24` steps, `0.5` resolution), sky fallback `100%`, roughness `0.03`, sky falloff `1.0`.
- **Refraction:** strength `2.0`, screen-offset cap `0.035 UV`, dispersion `0.0015`.
- **Waves:** normal spectrum = small `0.75` at `0.48 Hz` + medium `1.70` at `0.22 Hz` + large `2.00` at `0.09 Hz`; bump `1.25`, speed `1.10×`, size `1.0×`, normal sharpness `0.55`; vertex amplitude `0.06` blocks; wind direction `(0.8, 0.6)`.
- **Foam and caustics:** foam `#EAF7FF`, opacity `0.65`, width `0.6` blocks at shore/intersections and wave crests; caustics scale `1/8` blocks⁻¹, speed `0.55 Hz`, intensity `0.50`, color `#FFF0D0`, depth fade `12` blocks. Rain puddles off by default.

### Shadows and ambient occlusion

- **Shadows:** `2048²` map, `192`-block distance, 16-tap PCF, smoothing tier `4/4`, kernel radius `1.75` texels, normal bias `0.0006`, depth bias `0.00015`, side-shadowing `1.0`; entity, block-entity, and player shadows on; colored translucent shadows on; cutout leaf shadows; cloud shadows off.
- **AO:** SSAO `1.00` (`100%`), radius `1.2` blocks, `8` taps, power `1.4`; vanilla AO `1.00`; cave minimum light `1.0`.

### Foliage and materials

- Wind speed `1.0` (~`0.8 blocks/s`), gust frequency `0.18 Hz`, wind direction `(0.85, 0.53)`; displacement: grass `0.08`, crops `0.06`, tall plants `0.11`, leaves `0.035`, vines `0.05` blocks; rain multiplier `1.0`; indoor waving disabled.
- Leaf translucency `0.35`, backlight `#B6E070`, subsurface radius `0.25` blocks. Generated normals `1.0`, coated textures `1.0`, POM depth `0.80` with `128` samples out to `32` blocks. Default roughness/specular: foliage `0.70`, stone `0.75`, wood `0.65`, metal `0.25`; reflection resolution `0.5`; subtle rain darkening `0.10`.

### Torch and emissives

- Blocklight `#FFC48A` at `3200 K`, base intensity `1.0` (~`4.5` core), falloff curve `1.5`, torch flicker `0.05` at `7 Hz`; held-light mode 2 (full hand light).
- Emissive targets: fire `#FF9E4A` ×`12`, glowstone `#FFD08A` ×`8`, lantern `#FFB35E` ×`7`, sea lantern `#9BE8FF` ×`7`, redstone `#FF3A2E` ×`8`, soul fire `#52DDE6` ×`6`, end rod `#F2F0FF` ×`8`, lava `#FF8A40` ×`10`.
- IPBR emissive peak `1.00` (100% multiplier), curve `1.0`, activation threshold `0.10`; ore glow off in Reimagined; amethyst and glow lichen subtle at `0.3×`.

### Fog, bloom, and godrays

- **Fog:** starts at `0.35 × renderDistance`, atmospheric density `0.95`; height fog peak `Y=63`, falloff `30` blocks; night ×`2.5`, rain ×`1.4`; underwater `#1F7295`, visibility `16` blocks (density `0.055/block`); cave `#162230` below `Y=40` (density `0.015/block`); border fog over the last `12%` of render distance.
- **Bloom:** threshold `0.80`, knee `0.15`, strength `0.12`, radius `6.5 px` at 1080p, `5` mips, tint `#FFF2E0`.
- **Godrays:** volumetric-light quality 2 (`8` samples + `4` shadow taps), strength `1.00` in day/night/rain, extinction `0.018/block`, angular radius `0.35°`, Mie `g=0.65`, sunset saturation `+0.25`; tints noon `#FFF4E4`, sunset `#FFB57F`, night `#9DB8FF` (`×0.25`); underwater `×0.5`.

### Tonemap and camera

- Soft filmic rational shoulder; exposure `1.00` (`0.00 EV`), contrast `1.05`, saturation `1.00`, vibrance `1.00`, dark desaturation `0.25`, white path `1.00`; color-grading matrix neutral identity.
- Sharpen `5/10` with highlight clamp; FXAA `75%`; TAA mode 1, smoothing `3`, jitter pattern `1`, movement filter `1`; subtle vignette (effective strength `0.12`); lens flare off; chromatic aberration `0`; DOF off (if enabled, `WB_DOF_I=64`); motion blur off; underwater distortion on; hand sway off.

### Nether and End

- **Nether:** biome-modified color mode; view limit `256` blocks; nether storm on (lower altitude `28`, height `200`, opacity `0.40`); fog `#5A221E` → `#8A3A26`; ambient `#6E3028`; lava/glow accent `#FF8A4A`; soul cyan `#52DDE6`; deep shadow `#2A1618`.
- **End:** shader end sky `#0B0C1C` zenith → `#1A1738` horizon; ender beams `#B9A6FF` / `#7B4DFF`; end stars `#D8E0FF`; fog `#19172F`; end light `#AE82FF`; orange accent `#FF4C00`; end-rod violet `#FFB4FF`; end clouds off.

### Special effects

Rainbow after rain; aurora style 1; 2800-star field with twinkle; rain streak style 1 (opacity `1.0`, fall `1.8 blocks/s`, `8°` slant); surface wetness; shoreline/wave foam; portal edge/emissive effects; selection outline `#FF64E6` at `1.0×` width; vertex waving for foliage and water; leaf-filtered godrays; cloud-reveal clearing around the sun/moon; world outline off.

**`@hook` idea:** `@hook(style.defaults)` — resolve style-coupled defaults (water style, cloud style, sun/moon style, aurora style, rainbow style, ore-glow mode) atomically from the selected visual style so presets can never mix Reimagined and Unbound sub-styles.

---

## 2. Complementary Unbound (r5.7.1)

**Thesis and profile.** *Cooler semi-realistic fantasy*: deeper contrast, colder shadow fill, warm-cool split lighting, sculpted towering clouds, dark reflective ocean, round sun and crescent moon, and glowing ores as a deliberate fantasy accent. Default target is **High**: `2048²` shadow map at `192` blocks, shadow smoothing `4/4`, SSAO `100%`, TAA + FXAA, sharpen `5/10`, atmosphere/light multipliers neutral. Config anchors: `SHADER_STYLE=4` (Unbound), `sunPathRotation=-40°`, exposure `1.00`, contrast `1.05`, saturation `1.00`, vibrance `1.00`, dark desaturation `0.25`, bloom `0.12`, clouds Unbound-style (base altitude `192`, stretch `16`, rain addition `0.40`), glowing ores enabled by the style.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#26417A` | `#FF9D72` | `#FFC38E` | `#6B78B0` | `#D89A87` | `#1E5D78` |
| Noon | `#1D4F9E` | `#74B5E8` | `#FFF1D6` | `#7FA9DD` | `#8FBFE4` | `#14506E` |
| Sunset | `#2B2F6E` | `#FF6B47` | `#FF9A5C` | `#8A5E93` | `#D77A62` | `#274E78` |
| Midnight | `#050B22` | `#122447` | `#A9C2FF` | `#1B2C54` | `#0F203E` | `#0A2744` |
| Rain | `#2F3E52` | `#647488` | `#AAB9CC` | `#4B5C70` | `#56677B` | `#1D3F52` |

### Sun, moon, and sky

- **Sun:** custom round shader disc; angular diameter `8.1°` (cosine cutoff `0.9975`, edge sharpening `400`), core `#FFF5DA`, inner `#FFC07A`, outer `#FF8C52`, glow gain `25×`.
- **Sun halo:** `6°` `#FFB36B` alpha `0.38`, `16°` `#FF8856` alpha `0.16`, `34°` `#FF6E66` alpha `0.06`; forward Mie `g=0.76`, horizon boost `1.35×`; rain visibility `×0.60`.
- **Moon:** round disc, angular diameter `7.8°`, core `#C8D4FF`, limb `#7F91C4`, earthshine `#202B4A` at `0.12`; crisp phase mask, crescent offset `0.0055` rad, phase factor `2.45`; halo `11°` `#9FB6FF` alpha `0.22` and `28°` `#6178D8` at `0.07`.
- **Sky orientation and night details:** sun path rotation `-40°`; stars `2600` with magnitudes `2–6` and twinkle `0.30 Hz`; aurora style 2 (tall curtains; low `#4FFFB4`, high `#6B6BFF`, snowy clear nights); rainbow style 4 (bold arc, radius `42°`, width `3.5°`, opacity `0.34`); night nebula off by default; moon phase affects reflections.

### Clouds

- Unbound style 3: large towering volumetric cumulus. Base altitude `192`, vertical stretch `16` (tallness `32`), narrowness `1.2e-4`, coverage multiplier `1.00`, rain addition `+0.40`, speed `1.0×`, opacity `0.95`, `4` detail octaves, depth-scatter `0.35`, forward lobe `0.70`, silver lining `1.10`. Floor fade below `Y=48`; cloud-reveal hole `0.8`.
- **Cloud lit/shade pairs:** dawn `#FFBE98` / `#8F6688`; noon `#FFF2DA` / `#6C84A8`; sunset `#FF9460` / `#6E4C7A`; midnight `#2A3C62` / `#0B1328`; rain `#6E7D90` / `#2B3444`. Cloud shadows off by default.

### Water

- **Colors and clarity:** cold semi-realistic ocean: shallow `#2A8FA6`, mid `#125B7A`, deep `#061C32`, abyss `#03101E`; absorption RGB `(0.075, 0.120, 0.180) /block`; Secchi clarity `14` blocks; alpha `0.70` shallow → `0.94` deep; bright-cave-water on.
- **Fresnel and reflection:** F0 `0.020`, Schlick exponent `5.0`, grazing reflectance `0.78`; reflection strength `0.95`, SSR raymarch plus full sky fallback, roughness `0.02` calm / `0.08` wind, reflection sky falloff `2.0`; refraction strength `2.0`, dispersion `0.004`.
- **Waves:** small `0.75` at `0.48 Hz` + medium `1.70` at `0.22 Hz` + large `2.00` at `0.09 Hz`; bump `1.25`, speed `1.10×`, size `1.0×`, sharpness `0.55`; vertex amplitude `0.09` blocks; wind direction `(0.9, 0.42)`.
- **Foam and caustics:** foam `#E8F4FF`, opacity `0.70`, width `0.75` blocks; whitecaps appear above wind strength `0.55`; caustics sharp networked style, scale `1/7` blocks⁻¹, speed `0.50 Hz`, intensity `0.70`, color `#FFF2D8`, depth fade `14` blocks. Rain puddles off by default; rain surface wetness `0.55`.

### Shadows and ambient occlusion

- **Shadows:** `2048²` map, `192`-block distance, 16-tap PCF, smoothing `4/4`, kernel radius `1.75` texels, normal bias `0.0005`, depth bias `0.00015`, side-shadowing `1.0`; entity and block-entity shadows on; colored translucent shadows on; cutout leaf shadows.
- **AO:** SSAO `1.00`, radius `1.35` blocks, `10` taps, power `1.5`; vanilla AO `1.00`; contact-shadow strength `0.45`; cave ambient `1.0`.

### Foliage and materials

- Wind speed `1.0`, gust `0.18 Hz`, wind direction `(0.9, 0.42)`; displacement: grass `0.075`, crops `0.055`, tall plants `0.105`, leaves `0.035`, vines `0.05` blocks; rain multiplier `1.0`; no indoor waving.
- Leaf translucency `0.30`, backlight `#A8D36A`, SSS radius `0.22` blocks; generated normals `1.0`, coated textures `1.0`, POM depth `0.80`/`128` samples/`32` blocks; PBR reflections at resolution `0.5`, roughness: foliage `0.68`, stone `0.70`, wood `0.60`, metal `0.20`; metallic/coated blocks reflect strongly; wetness `0.55` in rain; snow sparkle `0.25`.

### Torch and emissives

- Blocklight `#FFB266` at `3100 K`, base intensity `1.0`, core gain `8.0`, falloff curve `1.35`, flicker `0.04` at `7 Hz`; held light full.
- Emissive targets: fire `#FF9E42`, lava `#FF8C33`, glowstone `#FFD27A`, lantern `#FFA94F`, sea lantern `#8FE6FF`, soul fire `#4FD9E8`, redstone `#FF2E2E`, end rod `#FFB4FF`, amethyst `#B78CFF`, beacon `#A0ECFF`. Emissive threshold `0.08`, boost `1.5×`.
- **Glowing ores (on by default in Unbound):** iron `#FFC27A`, gold `#FFD23F`, copper `#FF9A66`, diamond `#7FE8FF`, emerald `#7DFF9A`, redstone `#FF4438`, lapis `#6E8EFF`, nether quartz `#F2ECE0`, ancient debris `#FFB07A`; multiplier `1.0` with `0.30–0.60` base emissive strength plus `0.05–0.15` ambient occlusion lift.

### Fog, bloom, and godrays

- **Fog:** starts at `0.35 × renderDistance`, atmospheric density `0.95`; height fog peak `Y=63`, falloff `30` blocks; night ×`2.5`, rain ×`1.4`; underwater `#0A3650`, visibility `11` blocks (density `0.075/block`); cave `#101826` below `Y=40` (density `0.018/block`); border fog last `12%` of render distance; low horizon haze `0.08`.
- **Bloom:** threshold `0.78`, knee `0.15`, strength `0.12`, radius `7.5 px` at 1080p, `5` mips, tint `#FFE8D0`.
- **Godrays:** volumetric-light quality 2 (`8` samples + `4` shadow taps), strength `1.00` day/night/rain, extinction `0.022/block`, angular radius `0.42°`, Mie `g=0.68`, sunset saturation `+0.25`; tints noon `#FFF0DC`, sunset `#FFA778`, night `#8FA9FF` (`×0.20`); underwater `×0.5`.

### Tonemap and camera

- Soft filmic shoulder; exposure `1.00` (`0.00 EV`), contrast `1.05`, saturation `1.00`, vibrance `1.00`, dark desaturation `0.25`, white path `1.00`; neutral matrix plus grade: shadows lifted toward `#1C3346` by `+0.015`, highlights warmed toward `#FFE8D0` by `+0.01`.
- Sharpen `5/10` with clamp; FXAA `75%`; TAA mode 1, smoothing `3`, jitter `1`; subtle vignette (effective `0.16`); chromatic aberration `0`; lens flare off; DOF off; motion blur off; underwater distortion on.

### Nether and End

- **Nether:** biome-modified palette; view limit `256` blocks; nether storm on (lower `28`, height `200`, opacity `0.40`); fog `#3C1718` → `#7A2A22`; ambient `#5A2824`; lava/glow `#FF6A34`; soul cyan `#4FD9E8`; crimson accent `#A8322A`; ash-blue shadow `#2B2028`.
- **End:** shader end sky `#080A1A` zenith → `#171338` horizon; ender beams `#A98BFF` / `#5C3DFF`; ender stars `#D8E0FF`; fog `#14122C`; end light `#9B7BFF`; orange accent `#FF4C00`; end-rod violet `#FFB4FF`; low-quality ender nebula fallback only when enabled.

### Special effects

Round sun with layered halo and crescent moon; aurora style 2 curtains; rainbow style 4; glowing ores; rain style 1 (streak opacity `1.0`, fall `2.0 blocks/s`, `9°` slant); wet-surface sheen `0.55`; foam and whitecaps; portal edge/emissive effects; selection outline `#FF64E6` at `1.0×` width; wave vertex for foliage and water; ender-beam shimmer; no world outline.

**`@hook` idea:** `@hook(sky.fantasy_layers)` — one ordered post-sky hook that composites aurora → nebula → stars → rainbow with azimuth, altitude, weather, and biome gating, so fantasy sky additions stay modular and never touch the base sky gradient.

---

## 3. BSL (v10.1.1)

**Thesis and profile.** *Cinematic clarity*: warm golden sunsets and cool blue shadows, crisp high-contrast clouds, deep-blue water with parallax, SSR/reflections and rain puddles, rich bloom and lens flare, strong TAA/FXAA polish. Default target mirrors BSL's High profile: `2048²` shadow map, `256`-block shadow distance, `sunPathRotation=-40°`, volumetric clouds mode 2, bloom radius `3` with strength `1.00`, lens flare `1.00`, vignette `1.06`, TAA + FXAA, sharpen auto, exposure `0.00`, auto exposure off, tonemap curves `(1.0, 1.0, 2.0, 1.0)`, saturation `1.00`, vibrance `1.00`. Config anchors: default light RGB/multipliers morning/evening `#FFA050` ×`1.20` (ambient `#FFCC90` ×`0.35`), noon `#C4DCFF` ×`1.40` (ambient `#78ACFF` ×`0.60`), night `#60C0FF` ×`1.00` (ambient `#60C0FF` ×`0.60`), blocklight `#FFD4A0` ×`0.85`, sky/fog `#60A0FF`, water `#40A0FF` intensity `0.35`, alpha `0.70`, weather multipliers ×`1.20`.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#4A6FA8` | `#FFB07A` | `#FFA050` | `#FFCC90` | `#F2B88F` | `#3E7FA8` |
| Noon | `#3F78C8` | `#9CC8F5` | `#DFEAFF` | `#78ACFF` | `#A8C8F0` | `#2A8CC8` |
| Sunset | `#40508A` | `#FF895A` | `#FFA050` | `#FFB58A` | `#EAA07A` | `#486A9A` |
| Midnight | `#081226` | `#14294A` | `#60C0FF` | `#284878` | `#12284A` | `#103A66` |
| Rain | `#56687C` | `#A9C4D6` | `#D8F0FF` | `#B0E0FF` | `#92A9BC` | `#3A6A88` |

*BSL weather palette anchors (×1.20): rain-sky `#B0E0FF`, cloud `#D8F0FF`, day `#FFE8B4`, biome-dry `#FFD8B0`, biome-damp `#C8E0A0`, mist `#D8D8FF`, vapor `#E0E0E0`, rain `#B0E8E8`.*

### Sun, moon, and sky

- **Default sun/moon path:** shader sun/moon geometry is opt-in; default uses vanilla sun/moon textures at `1.0×` size with shader glare; when enabled, rounded square with soft limb, angular diameter `8.4°`, sun core `#FFF0D0`, limb `#FFD49A`, intensity `1.50×`; moon core `#DCE8FF`, limb `#9CB8E8`, intensity `1.50×`.
- **Sun halo:** inner `13°` `#FFD49A` alpha `0.34`, mid `26°` `#FFB878` alpha `0.15`, outer `46°` `#FF9860` alpha `0.05`; Mie `g=0.74`; horizon warming shifts halo toward `#FF9E5A`; rain glare attenuation ×`0.25`.
- **Moon halo:** `12°` `#B8CEFF` alpha `0.20`, `30°` `#7F9EE0` alpha `0.07`; moon phase changes night light/ambient intensity; stars on; sun path rotation `-40°`; skybox intensity `1.00`, skybox opacity `0.50`.
- **Sky gradients:** sky density day `0.35`, night `0.65`, weather `1.50`; horizon curvature night `1.00`, fog `1.50`; sky night desaturation on; shader end sky on; aurora off by default (if enabled: low `#50FFB4`, high `#5050FF`).

### Clouds

- Volumetric clouds mode 2: density `4`, coverage/amount `10.0` (~`62%`), base height auto (about `Y=192`), horizontal scale `12.0`, stretch `1.0`, thickness `5.0` (vertical scale ≈`320` equivalent), detail `1.0`, speed `1.00×`, opacity `1.00`, brightness `1.00`, cloud-reveal reduction around sun/moon on; `12` march steps + `6` depth steps with blue-noise/temporal jitter.
- **Cloud lit/shade pairs:** dawn `#FFC58F` / `#A67D9C`; noon `#FFF0D8` / `#8CA6CA`; sunset `#FF9F6E` / `#7C5F8F`; midnight `#3A4E74` / `#1A2947`; rain `#7A899B` / `#3E4A5D`; silver lining `0.90`; cloud shadows off by default.

### Water

- **Colors and clarity:** flat stylized water `#40A0FF` intensity `0.35`; shallow `#4FAEEA`, mid `#2A83C4`, deep `#0F4370`; absorption RGB `(0.035, 0.085, 0.130) /block`; Secchi clarity `22` blocks; alpha `0.52` shallow → `0.70` surface → `0.88` deep; water fog density `1.0`, visibility `64` blocks.
- **Fresnel and reflection:** F0 `0.020`, Schlick exponent `5.0`, grazing reflectance `0.82`; reflection strength `0.92` with SSR raymarch + full sky fallback, reflection sky falloff `1.0`, roughness `0.04`; rain-wet reflection boost `1.0`; specular highlight mode 2 (sun/moon glitter + GGX); reflection resolution `1.0` for water, `0.5` for translucents.
- **Parallax and refraction:** water parallax on (depth `0.35` blocks, `8` steps); refraction off by default (optional strength `0.015 UV`, dispersion `0.002`).
- **Waves:** bump `1.00`, detail ratio `0.25` (small-to-large normal mix), sharpness `0.20`, speed `1.00×`, vertex amplitude `0.07` blocks; frequencies `0.36 Hz` primary, `0.15 Hz` swell, `0.06 Hz` long wave; wind direction `(0.7, 0.7)`.
- **Foam, caustics, puddles:** foam `#F0F8FF`, opacity `0.55`, width `0.55` blocks; caustics opt-in (off by default; when enabled intensity `1.00`, scale `1/9` blocks⁻¹, speed `0.45 Hz`, color `#FFF0D2`, depth fade `16` blocks). Rain puddles on: coverage threshold `0.35`, puddle roughness `0.02`, ripple rings `1.8 Hz` / `0.12` blocks amplitude, wet-surface darkening `22%`.

### Shadows and ambient occlusion

- **Shadows:** `2048²` map, `256`-block distance, PCF `16` taps + `4×4` Poisson kernel, kernel radius `2.0` texels, sky falloff `0.7333`, normal bias `0.0005` + distance-aware slope bias (BSL bias factor `0.90` at 256 blocks); realtime shadow filtering on; colored translucent shadows on; entity, block-entity, vegetation, and LOD shadows on; cloud shadows off; self-shadow terrain via POM.
- **AO:** SSAO `1.00`, radius `1.4` blocks, `12` taps, power `1.4`; vanilla AO `1.00`; shadow desaturation factor `1.5` (darker areas lose saturation and cool toward `#3A4E6E`).

### Foliage and materials

- Waving enabled for grass, crops, plants, tall plants, leaves, vines, water, lava, fire, and lanterns at strength `1.00`, speed `1.00`, wind `0.75 blocks/s`; displacement: grass `0.075`, crops `0.06`, tall plants `0.12`, leaves `0.045`, vines `0.05` blocks; wind direction `(0.7, 0.7)`.
- Leaf translucency `0.32`, backlight `#D8E070`, SSS radius `0.28` blocks; POM depth `0.25`, quality `128`, distance `64` blocks; self-shadow steps `16`, self-shadow angle `2.0°`, strength `16`; normal dampening on; normal plants on; material format labPBR; reflection on smooth/metallic surfaces, rough reflection on; reflect translucent blocks; albedo-metal off; roughness: foliage `0.68`, stone `0.72`, wood `0.62`, metal `0.22`.

### Torch and emissives

- Blocklight `#FFD4A0`, intensity `0.85`, temperature `3200 K`; warm falloff curve `1.4`, flicker `0.04` at `6.5 Hz`; dynamic handlight mode 2 (full).
- Emissive targets: fire `#FFA040`, lantern `#FFC070`, glowstone `#FFE0A0`, lava `#FF9A48`, sea lantern `#A0E8FF`, soul fire `#55E0F0`, redstone `#FF4030`, end rod `#F5F2FF`, beacon `#A8ECFF`, portal `#C060FF`.
- Emissive mode 2 (brightness threshold `0.10`), peak intensity `4.00×`, curve `1.00`; hardcoded emissive off; glowing ores off by default; basic SSS on; entity flash on.

### Fog, bloom, and godrays

- **Fog:** density `1.00`, height fog enabled at `Y=62` with falloff `7.0`; night ×`4.00`, weather ×`1.50`, cold/dry/damp/indoor ×`1.00`; far vanilla fog mode 2, density `1.00`; sky blend `1.0`, fog blend `1.0`; atmospheric blue fog `#60A0FF`; underwater fog `#15608F`, range `64` blocks; cave fog subtle `#101C2E`; nether/end density `1.00`.
- **Bloom:** radius tier `3` (about `9 px` at 1080p), strength `1.00`, contrast `0`, threshold `0.82`, tint `#FFE8C8`, `5` mips; dirty lens off.
- **Godrays:** strength `1.00`, angular falloff morning `0.25`, day `0.10`, night `0.50`, weather multiplier `8.0`; extinction `0.020/block`, `16` samples, Mie `g=0.70`; tints noon `#FFE8C8`, sunset `#FFA86A`, night `#7FB8FF` (`×0.30`); underwater `×0.5`; end smoke strength `1.0`.
- **Lens flare:** on, strength `1.00`, `6` polygonal ghosts + `1` horizontal streak, warm gold `#FFD08A`, halo `#FFE2B0`.

### Tonemap and camera

- Custom filmic curve with lower curve `1.0`, upper curve `1.0`, white curve `2.0`, white path `1.00`; exposure `0.00`, auto exposure off (if enabled: radius `0.7`, speed `3.33`); saturation `1.00`, vibrance `1.00`; desaturation on, factor `1.5`; color grading identity.
- TAA mode 0 + FXAA on (subpixel `0.50`, edge sensitivity tier 1); sharpen auto (`-1`, effective `0.50` with TAA+FXAA) with clamp; vignette on, strength `1.06` (soft edge, corner transmission `~0.72`); chromatic aberration `0`; underwater distortion on; DOF off (strength `1.00` if enabled); motion blur off; lens flare on; outline off; world curvature off; retro filter off.

### Nether and End

- **Nether:** anchor colors from defaults: normal `#FF6020`, vapor `#68FFFF` ×`0.60`, crimson `#FF2018` ×`1.20`, warp `#FFA0FF` ×`0.60`, base `#ECD8FF` ×`0.55`; fog density `1.00`; fog `#4A1810` zenith → `#B3361E` horizon; ambient `#7A3222`; lava glow `#FF7A34`; godrays tinted `#FF9050`; visible distance about `0.55 × renderDistance`.
- **End:** end color `#C0C4FF` intensity `0.90`; shader end sky `#0B0C1C` zenith → `#282A52` horizon; end light `#C0C4FF`; fog `#1A1E3C`; end-rod and ender-beam accents `#A0B8FF` / `#7A5CFF`; end smoke in light shafts `1.0`; stars on.

### Special effects

Volumetric clouds with sun/moon reveal; rain puddles with dynamic ripples and wet darkening; SSR/sky reflections on water and translucents; parallax water and portal parallax; POM terrain with self-shadowing; colored translucent shadows and blocklight fog; dynamic handlight; lens flare; vignette; bloom; TAA/FXAA; biome-weighted weather palettes (cold/dry/damp/rain/snow); aurora optional; end smoke shafts; hand sway off; world curvature off.

**`@hook` idea:** `@hook(weather.tint)` — a single palette hook that resolves biome/weather class (rain, snow, dry, damp, cold, indoor) into coherent sky, fog, cloud, and light multipliers, making BSL's eight weather palettes data-driven and extensible.

---

## 4. MakeUp UltraFast (9.4c)

**Thesis and profile.** *Fast pastel-anime clarity* with the default `New shoka` palette: soft slate-blue zeniths, luminous cyan-white horizons, creamy peach sunset light, clean teal-slate water, low-cost TAA, depth-based godrays, and bloom at a fraction of the GPU cost of heavier packs. Default target mirrors the compiled defaults: shadow distance `105` blocks, shadow map `840²`, shadow blur `2.0`, filtered shadows, AO `0.70` with `5` sample pairs, TAA on, static-shape volumetric clouds with `10` steps, bloom on, depth-based godrays on, water turbulence `0.9`, fog adjust `2.0`, night brightness `0.60`, blocklight temperature tier `1`, `sunPathRotation=-25°`, and chromatic aberration off. Config anchors: New shoka daylight/light multipliers `#F3ECE6`; sunset light `#FFCAA1`; zenith `#6A87A3`; horizon day `#D3F5FF`, sunset `#FFD3A5`; night zenith/horizon ≈`#171C21` / `#1E252A` at night brightness `0.60`; water base `#3F595D`.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#5B7898` | `#FFD9B8` | `#FFCDA6` | `#A8B6CC` | `#EFC9AE` | `#426773` |
| Noon | `#6A87A3` | `#D3F5FF` | `#F3ECE6` | `#A9C6DC` | `#BEDDE9` | `#3F6E7A` |
| Sunset | `#6A87A3` | `#FFD3A5` | `#FFCAA1` | `#B9A2B4` | `#F0C4A6` | `#4B6876` |
| Midnight | `#111923` | `#1E2A35` | `#BCCBE0` | `#253442` | `#18242F` | `#18333E` |
| Rain | `#4C5D6C` | `#8B9DAB` | `#C8D5E0` | `#6C7E8D` | `#7F909D` | `#375A65` |

### Sun, moon, and sky

- **Sun:** simple flat disc, angular diameter `6.5°`, core `#FFD7A8`, limb `#FFA25C`, output gain `2.2×`; two-stop halo `10°` `#FFC48A` alpha `0.25` and `20°` `#FF9E72` alpha `0.08`; `3`-tap screen-space radial fallback for low quality; sun path rotation `-25°`.
- **Moon:** simple disc, angular diameter `6.0°`, core `#DCE4FF`, limb `#98A8D0`, halo `9°` `#B8C8FF` alpha `0.15`, phase-darkened limb `×0.45`, phase brightness factor based on `NIGHT_BRIGHT=0.60`; rain visibility ×`0.25`.
- **Sky:** two-stop vertical gradient with exponent `1.4`, sun-forward warm lobe width `25°`; moon glow minimal; stars cheap hash field with `900` visible points and twinkle `0.4 Hz`; no nebula; aurora off by default. Clouds move but keep their shape (`V_CLOUDS=1` static volumetric) with optional end clouds on.

### Clouds

- Static-shape drifting volumetric layer (natural style 0): base plane `Y=319`, center `Y=335`, upper plane `Y=380`, coverage `0.55`, average march steps `10`, speed `1.0×` (~`1.5 blocks/s`), opacity `0.82`, `2` noise octaves + cheap density approximation, silver lining `0.50`, sun-forward lobe `0.55`; cloud reflections on; end clouds on (dim).
- **Cloud lit/shade pairs:** dawn `#FFD6BA` / `#B88FA0`; noon `#FFF2DA` / `#9DAEC8`; sunset `#FFBF8E` / `#B07B9A`; midnight `#344260` / `#182238`; rain `#748396` / `#414E60`. Cloud shadows off.

### Water

- **Colors and clarity:** shallow `#4C8A94`, mid `#2F6470`, deep `#143640`, base surface `#3F595D`; absorption RGB `(0.060, 0.100, 0.110) /block` (absorption index `0.10` default); Secchi clarity `16` blocks; alpha `0.68` shallow → `0.90` deep.
- **Fresnel and reflection:** F0 `0.020`, Schlick exponent `5.0`, grazing reflectance `0.65`; reflection on via `10`-step raymarch (reflection index `0.70`), flipped-image fallback for lower tiers, overall reflection strength `0.75`; roughness `0.05`; sun reflection on (glitter `0.60`); cloud reflection on; refraction on (strength `0.018 UV`, `4` steps).
- **Waves:** double-scrolling RG normal texture (water texture mode), turbulence `0.9` (medium-high), base amplitude `0.10` blocks, speed `0.85×` layer A + `0.55×` layer B, frequencies `0.42 Hz` and `0.19 Hz`, sharpness `0.60`, vertex wave amplitude `0.055` blocks; no resource-pack water texture by default.
- **Foam and caustics:** foam `#E8F6FF`, opacity `0.45`, width `0.45` blocks; cheap 2-tap animated caustic noise, scale `1/6` blocks⁻¹, speed `0.40 Hz`, intensity `0.35`, color `#FFF4DC`, depth fade `10` blocks. Rain ripples none by default.

### Shadows and ambient occlusion

- **Shadows:** default `840²` map (presets: short `75` blocks / `600²`, medium `105` blocks / `840²`, far `255` blocks / `2040²`; top-high `4080²`), filtered type 1, blur `2.0`, fix factor `0.07`, shadow dist `0.83`, bias `0.0008`; colored shadows on; shadow casting on; entity shadows on.
- **AO:** SSAO on, `5` sample pairs (`10` taps), strength `0.70`, radius `1.0` block, power `1.3`; vanilla AO `0.70`; minimum cave light `0.030` (`AVOID_DARK_LEVEL`).

### Foliage and materials

- Waving on, amplitude `0.80×`, speed `0.90×`, wind `0.65 blocks/s`; displacement: grass `0.06`, crops `0.045`, tall plants `0.08`, leaves `0.03`, vines `0.04` blocks; no indoor waving control exposed; rain mult `1.15`.
- Leaf translucency `0.18`, backlight `#BCE08A`; no POM; material gloss on (subtle direct-light reflection on metal/luminous blocks), roughness `0.80` matte default, `0.35` metal; no generated normals; no labPBR dependency; water resource-pack texture off.

### Torch and emissives

- Blocklight `#FFC27A` at blocklight temperature tier 1, intensity `1.00`, minimum cave ambient `#111318`, falloff curve `1.5`, flicker `0.03` at `6 Hz`; dynamic hand light on.
- Emissive targets: fire `#FF9A42`, lava `#FF8A36`, glowstone `#FFD07A`, lantern `#FFB45E`, soul fire `#4FE0EA`, sea lantern `#90E8FF`, redstone `#FF3A30`, beacon `#A8ECFF`, end rod `#F0EEFF`; emissive boost `1.25×`, threshold `0.25`, candle base `#8F7455` warmed by temperature tier.

### Fog, bloom, and godrays

- **Fog:** fast exponential-squared depth fog, fog adjust `2.0`, fade starts `0.30 × renderDistance`, density `0.012/block`; height haze at `Y=63`; night ×`1.4`, rain ×`1.3`; fog color = horizon; underwater `#1C4E56`, visibility `14` blocks; cave fog minimal `#0E1418`; border none.
- **Bloom:** on, `3.0` sample pairs, threshold `0.85`, strength `0.45`, radius `5.0 px` at 1080p, `3` mips, tint `#FFF0D8`.
- **Godrays:** depth-based radial blur mode 1, `6` rays / `4` cheap samples, strength `0.55`, decay `0.92`, radial length `0.35` screen radii, threshold `0.75` luminance; tints noon `#FFF2D6`, sunset `#FFB680`, night `#A8C4FF` (`×0.25`), rain ×`0.30`; optional volumetric mode 2 reuses `6` steps.

### Tonemap and camera

- Rational tone-map shoulder `color / (color^2.5 + 1)^0.4` followed by gamma lift `1.15` (clean, bright mids, soft highlights); exposure `1.00` (`0.00 EV`), auto-exposure off by default (target key `0.18`, speed `1.5/s`, range ±`1.0 EV` if enabled); contrast `1.04`, saturation `1.08`, vibrance `1.05`, dark desaturation `0.10`, white path `0.95`; color grading identity.
- AA: TAA tier 2 (temporal blend, `3`-frame history, pentagon jitter), optional denoise tier 1; sharpen `0.15`; motion blur off (strength `1.0`, `4` samples if enabled); DOF off except Extreme+ profile (strength `0.09`); chromatic aberration off (strength `0.04` if enabled); vignette forced off; underwater distortion on; no lens flare; FOV precomputed; color-blindness mode 0 (off).

### Nether and End

- **Nether:** dark desaturated warm-grey base: zenith `#3E3B3A`, light `#4A473E`, lava accent `#FF7A2E`; fog `#5A2A22` → `#7A3326`; view limit `min(renderDistance/2, 96)` blocks; ambient `#3C2A24`; no sun; optional embers; bloom picks up lava only.
- **End:** muted purple-grey: zenith `#3D363D`, horizon `#3D363D`, light `#5A515A`, water `#236871`; static end sky `#14121A` with sparse stars; end fog `#2A2630`; no nebula/aurora; low-cost volumetric clouds if end clouds enabled.

### Special effects

Static-shape drifting volumetric clouds; depth-based godrays; fast SSR water with sun/cloud reflections; refraction; waving plants/water; TAA pentagon jitter; bloom; colored shadows; subtle material gloss; optional DOF on Extreme+; motion blur opt-in; chromatic aberration opt-in; color-blindness simulation; no vignette; no lens flare.

**`@hook` idea:** `@hook(quality.budget)` — one quality-tier hook that derives shadow map size/distance, AO pairs, cloud steps, reflection steps, TAA history, DOF, and bloom mips from a single tier value so UltraFast can scale from potato to Extreme+ without forking shader programs.

---

## 5. Sildur's Vibrant Shaders (High target; clean-room, not cached)

**Thesis and profile.** *Saturated, electric storybook energy*: electric azure noon skies, golden-white sun with wide warm bloom, tropical turquoise water, lush lime-emerald foliage, punchy sunset plums and oranges, strong bloom + lens flare, and loud crimson/turquoise Nether. Target profile: **High** — `2048²` shadow map at `160` blocks, volumetric clouds, strong caustics, TAA/FXAA, bloom, lens flare, light chromatic aberration, and a deliberately saturated grade.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#3C5FB5` | `#FFB06B` | `#FFD08A` | `#8C9BE0` | `#F2B98E` | `#2C9AC4` |
| Noon | `#1E66E0` | `#86D4FF` | `#FFF6DA` | `#8CC8FF` | `#A8DEFF` | `#18B4D2` |
| Sunset | `#473C9E` | `#FF6E52` | `#FFB25E` | `#C06CA8` | `#F28666` | `#3A6FC0` |
| Midnight | `#080E30` | `#1A2C6A` | `#B0C8FF` | `#313E88` | `#162456` | `#103C78` |
| Rain | `#3E5878` | `#7EA2BE` | `#C4DCF0` | `#5F7EA0` | `#7594AE` | `#276A8A` |

### Sun, moon, and sky

- **Sun:** round stylized disc, angular diameter `7.2°`, core `#FFFCE6`, inner `#FFE08A`, limb `#FF9E3D`, output `6.0×`; horizon fade over `14°`; rain visibility ×`0.15`.
- **Sun halo and flare:** halo `4°` `#FFE9A8` alpha `0.42`, `12°` `#FFD070` alpha `0.20`, `28°` `#FF9E5A` alpha `0.09`; lens-flare energy couples to halo strength (see post section).
- **Moon:** round, angular diameter `6.6°`, core `#E8F0FF`, limb `#A8C0FF`, halo `9°` `#B8D4FF` alpha `0.24` + `22°` `#7498E8` alpha `0.08`; moon phase visible and affects night key brightness `0.80–1.0`; sun path rotation `-30°`.
- **Night sky:** `3600` stars, magnitudes `2–6`, twinkle `0.35 Hz`; aurora on cold clear nights — low `#50FFB4`, high `#A05CFF`, height ribbon `28°`, wave speed `0.12 Hz`; faint magenta-cyan night nebula `#5C3DA8` / `#2F8FA8` at opacity `0.18`.

### Clouds

- Painted-puffy volumetric cumulus: base `Y=184`, top `Y=260`, coverage `0.58`, density `0.55`, horizontal scale `1/110` blocks⁻¹, speed `1.25×` (~`2.6 blocks/s`), opacity `0.90`, `4` detail octaves, forward scattering `0.75`, silver lining `1.30`, cloud shadows strength `0.25`.
- **Cloud lit/shade pairs:** dawn `#FFD2A2` / `#B57AA8`; noon `#FFF8E8` / `#8DB4DC`; sunset `#FFAC74` / `#9A5E9A`; midnight `#3E5284` / `#18244A`; rain `#7C8EAA` / `#3E4C66`.

### Water

- **Colors and clarity:** tropical turquoise: shallow `#48D8DC`, mid `#16A8C8`, deep `#0A4E8C`, abyss `#062E62`; absorption RGB `(0.040, 0.075, 0.150) /block`; Secchi clarity `28` blocks; alpha `0.55` shallow → `0.85` deep.
- **Fresnel and reflection:** F0 `0.021`, Schlick exponent `5.0`, grazing reflectance `0.72`; reflection strength `0.85` (SSR `28` steps at half-res + sky fallback), roughness `0.035`, sun/moon specular glitter strength `1.15`; refraction `0.020 UV`, dispersion `0.0025`.
- **Waves:** 3 procedural layers — micro ripples `0.9` at `0.55 Hz`, swell `0.7` at `0.24 Hz`, long wave `0.5` at `0.10 Hz`; wave scale frequencies `0.35`, `0.17`, `0.07` cycles/block; sharpness `0.50`; vertex amplitude `0.08` blocks; wind `(0.82, 0.57)`.
- **Foam and caustics:** foam `#F0FFFF`, opacity `0.80`, width `0.8` blocks, whitecap threshold wind `0.50`; caustics strong: intensity `1.00`, scale `1/7` blocks⁻¹, speed `0.65 Hz`, color `#FFF8D8`, depth fade `14` blocks. Rain ripples on (wetness `0.70`, ring frequency `2.0 Hz`).

### Shadows and ambient occlusion

- **Shadows:** `2048²`, `160`-block distance, `12`-tap PCF, kernel radius `2.2` texels, softness `0.8`, bias `0.0007`; entity/block-entity shadows on; colored translucent shadows on; cloud shadows `0.25`; shadow color tint `#6E78B0`.
- **AO:** SSAO `1.15`, radius `1.25` blocks, `10` taps, power `1.5`; vanilla AO `1.00`; contact darkening `0.35`; warm bounce in lit crevices `#FFD8A8` ×`0.15`.

### Foliage and materials

- Waving amplitude `0.90×`, speed `1.15×`, wind `0.95 blocks/s`, wind direction `(0.82, 0.57)`; displacement: grass `0.09`, crops `0.065`, tall plants `0.13`, leaves `0.045`, vines `0.055` blocks; rain multiplier `1.30`.
- Leaf translucency `0.45`, backlight `#C8FF70`, SSS radius `0.30` blocks; selective grade boost adds `+8%` green to foliage-luma midtones; wet surface sheen `0.60`; roughness: foliage `0.62`, stone `0.68`, wood `0.58`, metal `0.20`; generated normals `0.70`; optional POM depth `0.15` at `64` samples / `24` blocks.

### Torch and emissives

- Blocklight `#FFB04A` at `3000 K`, intensity `1.15`, falloff curve `1.35`, torch flicker `0.04` at `7.5 Hz`; held light on.
- Emissive targets: fire `#FF8F3A`, lava `#FF7E2C`, glowstone `#FFD27A`, lantern `#FFAD58`, sea lantern `#8AF2FF`, soul fire `#4CE6EE`, redstone `#FF3228`, beacon `#A8ECFF`, end rod `#F8F2FF`.
- Emissive threshold `0.10`, intensity `1.35×`; subtle ore glow `0.15×` (gold, diamond, emerald only); heavy bloom coupling makes torches/lava feel hotter than BSL/Complementary.

### Fog, bloom, and godrays

- **Fog:** fade starts at `0.36 × renderDistance`, density `0.0085/block`, height fog at `Y=64`; night ×`1.5`, rain ×`1.7`; horizon-tinted saturated fog `#F2B98E` dawn / `#A8DEFF` noon / `#F28666` sunset / `#162456` midnight / `#7594AE` rain; underwater `#12789A`, visibility `18` blocks; cave `#0C1A26`; nether/end dedicated colors below.
- **Bloom:** threshold `0.72`, knee `0.25`, strength `0.38`, radius `8.5 px` at 1080p, `5` mips, tint `#FFE6B8`; strong coupling to sun halo and emissives.
- **Godrays:** high quality, `12` samples + `6` shadow taps, strength `0.85`, angular radius `0.45°`, extinction `0.018/block`, Mie `g=0.70`; tints noon `#FFF2CC`, sunset `#FFB466`, night `#9CC0FF` (`×0.25`); underwater ×`0.5`; rain ×`0.35`.

### Tonemap and camera

- Filmic ACES-like shoulder with saturation-preserving toe; exposure `1.05` (`+0.07 EV`), contrast `1.08`, saturation `1.20`, vibrance `1.18`, dark desaturation `0.10`, white path `0.95`; grade: shadows shifted `+2% blue` toward `#24306A`, highlights `+2% warm` toward `#FFE7C0`.
- TAA on (`4`-frame history), FXAA on, sharpen `0.35`; vignette strength `0.22` with corners `#070A18`; chromatic aberration `0.0025` radial (clamped at edges); lens flare strength `0.45` (halo + `6` ghosts + anamorphic streak, warm `#FFD890`); motion blur off; DOF off; underwater distortion on; bloom and lens flare driven by same sun visibility ramp.

### Nether and End

- **Nether:** vivid crimson/ember: zenith `#3B0E12`, horizon `#7E2018`, fog `#8A2418` → `#3A0D10`, ambient `#5A1E1E`, lava `#FF6A24`, soul cyan `#34D8E8`, glowstone `#FFD27A`; fog range `0.45 × renderDistance` (about `96–128` blocks); bloom strong on lava; drifting embers and heat-haze strength `0.30`; no sun/godrays.
- **End:** deep violet-indigo: zenith `#080A26`, horizon `#231B5E`, fog `#181546`, end light `#B48CFF`, nebula `#7A4CFF` / `#3FE0D0` at opacity `0.28`, stars `4000`, ender cyan beams `#8CF0FF`, orange accent `#FF5A20`; dim volumetric clouds on; end-rod light `#D8C0FF`.

### Special effects

Wide warm sun halo + coupled lens flare; strong bloom; chromatic aberration; aurora; magenta-cyan night nebula; rainbow after rain (radius `42°`, opacity `0.38`, width `4.0°`); cloud shadows; strong caustics and whitecaps; wet ripples; saturated foliage grade boost; ore accent glow; embers in Nether; heat haze; chroma/vignette camera finish.

**`@hook` idea:** `@hook(grade.energy)` — a post-grade energy hook that jointly drives saturation/vibrance masks (foliage, water, sky), bloom strength, sun-halo boost, and lens-flare gain from one `energy` scalar, keeping Vibrant's intensity coherent instead of independently over-saturating each effect.

---

## 6. Sildur's Enhanced Default (Default target; clean-room, not cached)

**Thesis and profile.** *Lightweight vanilla-plus*: preserve Minecraft's readable palette and silhouette, add soft real-time shadows, gentle warm torchlight, clearer water with subtle waves/reflections, a thin aerial haze, subtle bloom, and a tiny post polish. Target profile: **Default** — `1024²` shadow map at `96` blocks, fast two-layer clouds, `4`-sample optional godrays off by default, FXAA on, TAA off, no lens flare, no chromatic aberration, no DOF, no SSR raymarch by default.

### Palette (sRGB targets)

| State | Zenith | Horizon | Key light | Ambient fill | Fog | Water tint |
|---|---|---|---|---|---|---|
| Dawn | `#446BA8` | `#FFC58F` | `#FFD8B0` | `#9CAAD0` | `#E8C8B0` | `#3D85B0` |
| Noon | `#3F7BD0` | `#A8D4F5` | `#FFF7E4` | `#ACCFF2` | `#B8D8F0` | `#3A9BC0` |
| Sunset | `#3D4E8C` | `#FF9C68` | `#FFC28A` | `#B894A8` | `#EAB292` | `#416F9E` |
| Midnight | `#071228` | `#1A2F52` | `#C0D0FF` | `#2E4266` | `#1A2C48` | `#173E63` |
| Rain | `#526274` | `#98A8B8` | `#D0DAE5` | `#748496` | `#8C9CAC` | `#3A6278` |

### Sun, moon, and sky

- **Sun and moon:** preserve vanilla sun/moon art at `1.0×` angular size (sun about `8.0°`, moon about `7.2°`, square pixel silhouettes); sun core `#FFF9E8`, limb `#FFD79A`, halo `10°` `#FFE6C0` alpha `0.12` + `22°` `#FFD2A0` alpha `0.04`; moon core `#E4ECFF`, halo `9°` `#B8C8FF` alpha `0.08`; sun/moon opacity ×`0.20` in rain; sun path rotation `-20°`.
- **Sky:** vanilla-derived vertical gradient with gentle saturation lift; `1600` stars, twinkle `0.20 Hz`; no aurora, no nebula, no rainbow geometry; sun glow is the only strong sky emphasis.

### Clouds

- Vanilla-faithful fast two-layer clouds: base altitude `Y=192`, cell size `12` blocks, thickness `4` blocks, coverage `0.48`, speed `1.0×` (vanilla cloud drift), opacity `0.78`, nearest-neighbor crisp edges with soft distance fade, no volumetric marching, no cloud shadows.
- **Cloud lit/shade pairs:** dawn `#FFD8B8` / `#C8A8B8`; noon `#FFFFFF` / `#B8C4D8`; sunset `#FFC09A` / `#B08CA8`; midnight `#4A5A7A` / `#283450`; rain `#9AA6B6` / `#6A7688`.

### Water

- **Colors and clarity:** shallow `#6AB8D8`, mid `#3E8DB4`, deep `#1E5C86`, surface base `#4A9CC4`; absorption RGB `(0.035, 0.070, 0.090) /block`; Secchi clarity `22` blocks; alpha `0.45` shallow → `0.68` deep.
- **Fresnel and reflection:** F0 `0.020`, Schlick exponent `5.0`, grazing reflectance `0.55`; reflection strength `0.55`, sky/planar reflections + sun glitter with optional half-res SSR (`12` steps) off by default, roughness `0.05`; refraction subtle `0.008 UV`, no dispersion.
- **Waves:** `2` gentle layers, frequencies `0.22` and `0.09` cycles/block, speeds `0.55 Hz` and `0.35 Hz`, amplitude `0.045` blocks, sharpness `0.35`, vertex amplitude `0.035` blocks; wind `(0.75, 0.66)`.
- **Foam and caustics:** foam `#ECF6FF`, opacity `0.35`, width `0.35` blocks at shoreline only; caustics off by default (optional intensity `0.25`, scale `1/8` blocks⁻¹, speed `0.40 Hz`, color `#FFF4DC`); rain ripples simple 2-ring at `1.5 Hz`, wetness `0.25`.

### Shadows and ambient occlusion

- **Shadows:** `1024²`, `96`-block distance, `8`-tap PCF, kernel radius `1.2` texels, softness `0.65`, bias `0.0008`; entity shadows on; colored translucent shadows off; cloud shadows off; simple leaf cutout; shadow tint `#8A94B8` with distance softening past `64` blocks.
- **AO:** SSAO `0.55`, radius `0.9` blocks, `6` taps, power `1.2`; vanilla AO `0.85`; no cave AO darkening beyond vanilla.

### Foliage and materials

- Waving amplitude `0.55×`, speed `0.75×`, wind `0.50 blocks/s`; displacement: grass `0.045`, crops `0.04`, tall plants `0.07`, leaves `0.025`, vines `0.03` blocks; rain multiplier `1.15`.
- Leaf translucency `0.18`, backlight `#B8D878`, SSS radius `0.15` blocks; no POM, no generated normals, no PBR dependency; roughness: foliage `0.82`, stone `0.86`, wood `0.80`, metal `0.45` (slight specular); simple vanilla lighting with softened shadows.

### Torch and emissives

- Blocklight `#FFC58A` at `3200 K`, intensity `0.95`, smooth falloff `1.5`, flicker `0.03` at `6 Hz`; held light on.
- Emissive targets: fire `#FF9A4C`, lava `#FF8A3C`, glowstone `#FFD490`, lantern `#FFBE74`, sea lantern `#A4E6FF`, redstone `#FF4636`, soul fire `#56DCE8`, beacon `#A8E8FF`, end rod `#F4F0FF`.
- Emissive boost `1.15×`, threshold `0.25`; no ore glow; no hardcoded emission overrides beyond vanilla emissive textures.

### Fog, bloom, and godrays

- **Fog:** light aerial perspective, density `0.0045/block`, fade starts `0.55 × renderDistance`, no height fog; rain fog ×`1.6` toward `#98A8B8`; night fog ×`1.2` toward `#1A2C48`; underwater `#1E6C8C`, visibility `24` blocks; nether `#5C241C` at `0.65 × renderDistance`; end `#201A3A`; no volumetric fog.
- **Bloom:** threshold `0.88`, knee `0.10`, strength `0.12`, radius `4.0 px` at 1080p, `2` mips, tint `#FFF6E8`; bright sun/emissive only.
- **Godrays:** off by default; optional cheap depth-ray mode with `4` samples, strength `0.25`, radius `0.25°`, extinction `0.015/block`, tints noon `#FFF4DE`, sunset `#FFC08A`, night `#A8C4FF` (`×0.20`), rain ×`0.25`.

### Tonemap and camera

- Simple filmic/Reinhard shoulder with mild gamma lift (`1.02`); exposure `1.00` (`0.00 EV`), auto-exposure off; contrast `1.03`, saturation `1.05`, vibrance `1.04`, dark desaturation `0.05`, white path `0.90`; color grade neutral.
- FXAA on (edge `0.50`), TAA off; sharpen `0.15`; vignette off (optional subtle `0.06`); chromatic aberration `0`; lens flare off; DOF off; motion blur off; slight underwater distortion on; no world blur.

### Nether and End

- **Nether:** muted vanilla-like: fog `#5C241C` → `#2E1210`, sky `#2A1210` zenith → `#5A2018` horizon, ambient `#4A2620`, lava `#FF8030`, soul fire cyan `#56DCE8`, glowstone `#FFD490`; visible range `0.65 × renderDistance`; no storm; gentle bloom on lava only.
- **End:** vanilla-like static end sky `#0A0A14` zenith → `#1E1A34` horizon with `1200` stars; void fog `#201A3A`; neutral end-stone light `#D8D0E8`; ender-beam shimmer `#B8A0FF` at `0.25`; no nebula, no aurora, no end clouds.

### Special effects

Soft real-time shadows; gentle water normals with sky/sun reflections; simple rain wetting and 2-ring ripples; subtle bloom; crisp starfield; optional 4-sample godrays; no SSR by default; no lens flare; no chromatic aberration; no TAA; no DOF; tiny post polish; single shadow pass and zero volumetric clouds for low GPU footprint.

**`@hook` idea:** `@hook(lightweight.gate)` — a hard feature gate for the lightweight tier that clamps shadow maps to `≤1024²`, disables volumetric clouds/godrays/TAA/DOF/lens flare/SSR raymarch, and allows only 2-mip bloom, so Enhanced Default shares the pipeline while guaranteeing its low GPU footprint.
