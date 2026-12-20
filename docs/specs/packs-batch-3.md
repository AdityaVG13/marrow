# Iconic Shader Visual Specs — Batch 3 (13–18)

Clean-room numeric look specifications for six iconic Minecraft shaderpacks: **Kappa**, **Nostalgia**,
**AstraLex**, **Rethinking Voxels**, **Insanity**, and **Spooklementary**. Every value below is an
independent visual/mathematical design parameter derived from public descriptions, observed look
intent, and general rendering theory. No shader source code, GLSL, or option files were copied.

## Conventions used by every pack in this batch

- **Color** values are sRGB hex swatches (target tints or flat outputs); convert to linear light with
  `c ≤ 0.04045 ? c/12.92 : ((c + 0.055)/1.055)^2.4` before multiplying by linear intensities.
- **Angles** are degrees at the option surface and radians in formulas; **distances** are blocks;
  **speeds** are blocks/second; **time** is seconds; scalar strengths are 0–1 unless a multiplier is shown.
- **Tonemap families** are named by behavior: `ACES-fit`, `filmic-soft`, `Reinhard-extended`,
  `AgX-like`, `neutral-clamp`. `ACES-fit` is the Narkowicz fit with a white-point pre-scale.
- **Time phases** (for every time-of-day table): `dawn` = sun elevation +4° to +12°; `noon` = +62°;
  `sunset` = sun elevation −2° (last light); `midnight` = moon at +48°; `rain` = overcast noon, rain
  strength 1.0, wetness 1.0, cloud cover +0.25.
- **Sky column names**: `sun tint` (direct key light), `zenith`, `horizon`, `sun/moon disc` (HDR peak
  tint at the tone-mapped core), `ambient fill` (sky irradiance on upward faces), `fog` (dense-air
  scattering color), `water body` (deep absorption tint), `cloud lit`, `cloud shade`.
- **Emissive tiers**: tier 1 = torch / lantern / campfire (dynamic block light), tier 2 = glowstone /
  sea lantern / redstone lamp, tier 3 = lava, fire, end crystal, beacon core.
- **Bloom** threshold is measured in post-exposure scene-linear luminance; kernel radius is in
  half-resolution taps.
- **Stage vocabulary**: shadow → gbuffers → deferred → composite → final (Iris/OptiFine pipeline).
- **Identity key art**: each pack also lists one numeric "hero frame" composition (camera yaw/pitch,
  time phase, block-scale tableau) that must be reproducible for golden-image checks.

## Cross-pack quick reference

| Pack | Look in one line | Anchor phase | Exposure / Contrast / Saturation / Vibrance | Tonemap | Bloom (thr / int / radius) | Cloud model | Signature |
|---|---|---|---|---|---|---|---|
| 13 Kappa | Photoreal golden-hour valley: cumulus towers, godrays, teal shadows | Sunset | 1.08 / 1.06 / 1.08 / 0.12 | ACES-fit (white 1.60) | 0.72 / 0.30 / 6.5 | 3D volumetric cumulus + cirrus | Authentic naturalism, cloud shadows, long rays |
| 14 Nostalgia | First-gen shader memory: blocky clouds, square sun, sepia, heavy bloom, grain | Sunset | 1.12 / 1.08 / 1.14 / 0.22 | filmic-soft (white 2.10) | 0.62 / 0.55 / 8.0 | 2D block-quantized planar clouds | Exaggerated halo + 24 fps grain + warm vignette |
| 15 AstraLex | Cosmic fantasy night: aurora, ringed planet, nebula, cherry blossoms, mirror lake | Midnight | 1.10 / 1.05 / 1.16 / 0.20 | ACES-fit (white 1.80) | 0.55 / 0.36 / 7.0 | 2.5D fBm wisps (thin, moon-lit) | Planet + aurora + shooting stars + petals |
| 16 Rethinking Voxels | Crisp daylight diorama: cyan/amber colored block light with sharp shadows | Noon | 1.04 / 1.04 / 1.04 / 0.06 | ACES-fit (white 1.45) | 0.78 / 0.24 / 4.5 | 3D voxel-flavored but clean | Voxel flood-fill colored light + sharp colored shadows |
| 17 Insanity | Desaturated slate folk horror: dead tree, lantern, crimson eyes, grain, CA | Midnight | 0.95 / 1.12 / 0.23 / 0.00 | ACES-fit (white 1.35) | 0.70 / 0.42 / 5.5 | Dense low 3D fog-sheet cumulus | Monochrome + single amber pool + pulsing aberration |
| 18 Spooklementary | Halloween storybook: giant blood moon, violet mist, crooked manor, jack-o'-lanterns | Midnight (blood moon) | 1.05 / 1.08 / 1.08 / 0.16 | ACES-fit (white 1.55) | 0.55 / 0.30 / 7.5 | Soft violet layered 2.5D | Blood moon halo + orange/violet split + embers |

---

## 13. `kappa` — Kappa Shader

| Field | Value |
|---|---|
| Author | RRe36 |
| Lineage | Realistic-but-authentic atmospheric renderer (sibling of KappaPT); original technique stack |
| Genre | Photoreal golden-hour naturalism with stylized liberties |
| Option surface | Deep atmosphere/cloud/weather/water menus (hundreds of options) |
| Visual thesis | "Nature, not the lab." Physically informed scattering, clouds and water tweaked toward what the eye finds beautiful: golden low sun, luminous silver-rimmed cumulus, long clear godrays, teal shadows and clean air. |

**Master defaults**: `exposure 1.08`, `contrast 1.06`, `saturation 1.08`, `vibrance 0.12`, tonemap
`ACES-fit` (white point 1.60). Recommended profile: *High (volumetric clouds + clouds shadows + SSR)*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun/moon disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFC58A` | `#1F4C8C` | `#FFD9A0` | `#FFF3C4` | `#6F86B0` | `#E8C6A0` | `#1E5E7E` | `#FFF1DC` | `#8E9FC4` |
| Noon | `#FFF7E8` | `#16508F` | `#BBDCF4` | `#FFF9EA` | `#8FB4DE` | `#C9DDF0` | `#1F6F92` | `#FFFFFF` | `#9AAFD0` |
| Sunset | `#FFB347` | `#1A3F7A` | `#FFD9A0` | `#FFF3C4` | `#8C8FB5` | `#F2C08A` | `#2E7F9E` | `#FFF1DC` | `#8E9FC4` |
| Midnight | `#C9D8F0` | `#071226` | `#17304E` | `#DCE8FA` | `#1E334D` | `#16283E` | `#0F2E44` | `#9DB3D4` | `#2B3E5C` |
| Rain | `#D8DEE6` | `#3E5870` | `#94A8B8` | `#E8EEF2` | `#7088A0` | `#8698A8` | `#1C4A5E` | `#D2D9E0` | `#566478` |

Key swatches (hero sunset frame): sun core `#FFF3C4`, corona `#FFB347`, horizon haze `#FFD9A0`,
cumulus lit `#FFF1DC`, cumulus shade `#8E9FC4`, cloud rim `#FFE2A8`, deep teal shadow `#12364A`,
sunlit meadow `#8FBF4A`, meadow shadow `#2C5A3A`, far ridge `#6F8FB0`, mid ridge `#3D6B78`.

### Atmosphere, clouds, and sky

- Preetham-style analytic sky with stylized saturation curve: sky saturation `1.10`, zenith darkening
  `1.08`, horizon boost `1.12`, Mie `g = 0.80`, Mie strength `0.42`, turbidity `3.4`, Rayleigh scale
  height `8.0 km`, ozone absorption `0.25`.
- Sun disc angular radius `0.72°`, limb darkening `0.35`, corona radius `11°`, halo exponent `2.4`, halo
  strength `0.70`; sunset sun tint ramps to `#FFB347` and horizon Mie color to `#FFD9A0` at elevation −2°.
- Night: moon disc `1.05°` radius, albedo `#DCE8FA`, brightness `0.55×`; stars `1,800`, threshold `0.985`,
  size `1.1 px` at 1080p, twinkle `±14%` at `1.8 Hz`, Milky Way band opacity `0.12`.
- **Volumetric cumulus (hero feature)**: base `420` blocks, top `1450` blocks, coverage `0.52`
  (per-day weather range `0.28–0.72`), density `0.35`, base shape scale `1.0`, erosion detail `0.35`,
  `48` primary march steps over `160` blocks, light march `6` steps × `80` blocks, wind `(1.40, 0.30)`
  blocks/s, multiple-scattering octaves `4`, powder term `0.35`, silver lining `0.42`, self-shadow
  strength `0.62`, ambient floor `0.18` of sky fill. Cloud band vertical scale responds to a
  per-day `cumulus_height` `0.60–1.50` (default `1.00`).
- **Cirrus sheet**: altitude `2400` blocks, coverage `0.35`, streak anisotropy `9:1`, wind `2.2`
  blocks/s, opacity `0.22`, tint `#FFE2A8` at sunset / `#FFFFFF` at noon.
- Cloud shadows: strength `0.55`, softness `0.18` (in normalized shadow depth), drift matched to wind;
  `0.22` residual light inside shadow for bounce realism.
- Weather system: per-ingame-day seeded humidity (0.20–0.85), cloud cover `0.25–0.75`, rain probability
  `0.18` per day, rain cloud tint `#8698A8`, clear-sky horizon boost `+10%`.

### Water

- SSR: strength `0.85`, steps `32`, step scale `1.8`, thickness `0.55`, roughness `0.035`, edge fade
  `0.08` of screen; sky fallback saturation `×1.06`.
- Refraction: IOR `1.333`, screen offset `0.040`, depth blend `0.55`, absorption extinction
  `(0.42, 0.14, 0.075) /block`, scatter tint toward `#2E7F9E` in shallow sunlit water.
- Fresnel `F0 = 0.020`, Schlick exponent `5`, reflectance clamp `0.96`.
- Waves: amplitude `0.22` blocks, wavelength `6.5`, wind speed `0.85`, octaves `4`, roughness `0.06`,
  gust modulation `±20%` on a `7 s` period; rain roughness `0.15`, ripple amplitude `1.0`.
- Foam: shoreline threshold `0.72`, intensity `0.70`, noise scale `3.5`, speed `1.1`; waterfall foam
  length `1.4` blocks. Caustics: strength `0.32`, tile `4.5`, speed `0.50`, sharpness exponent `1.6`.
- Underwater fog: `#1F6F92`, density `0.085 /block`, godrays `0.45`, wobble `0.040`.

### Shadows and occlusion

- Shadow map `2048²` (High `3072²`), cascades `4` at `48 / 112 / 192 / 256` blocks, bias `0.0006`,
  normal offset `0.05`; distance fade `0.10` of far cascade.
- PCF `16` taps Poisson disc, softness `0.75`, distance penumbra exponent `1.05`; cloud-shadow overlay
  multiplies direct light before PCF accumulation.
- SSAO `12` samples, radius `1.30` blocks, intensity `0.90`, power `1.8`, blur `3×3`; entity contact AO
  `0.30`; strongest AO darkening multiplier `0.48`.
- Colored glass shadows transmit `0.72`; leaf shadows keep `0.78` direct contrast (crisp dapple).
- Shadow ambient floor: direct term can reach `0.0`, but sky ambient keeps shadowed surfaces ≥ `0.035`
  linear in daylight (teal `#12364A` cast).

### Foliage and weather

- Wind: leaves amplitude `0.045`, tall grass `0.065`, flowers `0.050`, vines `0.038`; frequency
  `1.25 Hz`; gust amplitude `0.035` with `6.5 s` period; gust bias `0.55`.
- Translucency: leaves `0.34`, grass `0.30`; transmitted tint `#A8D24E`; foliage saturation `×1.06`;
  top-face brightness bonus `+8%`; per-leaf specular sheen `0.15`.
- Rain: wetness `0.70`, puddle threshold `0.60`, puddle reflectivity `0.82`, roughness reduction
  `×0.50`, ripples `2.6 Hz`; wet albedo darkening `×0.86`; rain streak length `0.85` blocks, density
  `1.10`, splash radius `0.08` blocks. Thunderstorm adds flash `#D8E4F8` at `0.9` intensity for
  `2` frames.
- Snow: sparkle threshold `0.992`, intensity `0.12`, glint size `1 px`.
- Fog: height fog starts at `Y = 70`, half-life `26` blocks, density `0.018` at day and `0.034` at night;
  rain fog `×1.35`, sea-level calm morning mist `0.8×` extra below `Y = 66`.

### Torches, emissives, and post

- Torch `#FFC27A`, intensity `1.15`, radius `14` blocks, flicker `±5%` at `8 Hz`; lantern `#FFD08C`,
  `1.15`, radius `14`; soul lantern `#4CC4E8`, `1.05`, radius `12`; glowstone `#FFD9A0`, `1.05`, radius `15`.
- Emissive boost: tier 2 `×2.4`, tier 3 `×3.4`; lava emission `#FF7A2E`; fire jitter `±8%`; water
  specular glints boosted by `+0.15` before bloom threshold.
- Bloom: `threshold 0.72`, `knee 0.25`, `intensity 0.30`, radius `6.5` taps, mip chain `5`, tint
  `#FFE8C8`, anamorphic stretch `1.0` (none).
- Godrays: screen-space radial from sun/moon, `intensity 0.85`, samples `28`, density `0.82`, decay
  `0.97`, exposure `0.36`, dust noise `0.22`; shadowed by cloud map (`cloud mask ×0.35`); colored by
  `sun tint`. Ray shafts remain visible `28–40%` of the sun-to-camera path below cloud base.
- Tonemap: `ACES-fit`, white point `1.60`; exposure `1.08` day, `+0.55 EV` night, `+0.35 EV` caves;
  auto-exposure adaptation half-life `2.2 s` light / `1.1 s` dark, min `0.55`, max `2.8`.
- Grade: contrast `1.06` pivot `0.45`; saturation `1.08` (luma R `0.2126`, G `0.7152`, B `0.0722`);
  vibrance `0.12`; shadow tint `#12364A` at `5%`; highlight tint `#FFF2DC` at `4%`.
- Effects: vignette `0.14` tinted 30% toward `#12364A`; chromatic aberration `0.00 px`; sharpening
  `0.18`; film grain `0.000` (none); motion blur off (optional `0.20`); DOF optional `0.20`.

### Nether and End

- Nether: fog `#8A2614` → `#2A0A08`, density `0.058 /block`, start `6`, end `64`; ambient `#B8523A`
  at `0.85×`; lava `#FF7A2E`, intensity `2.0`, radius `20`; heat distortion `0.003`; godrays tinted
  `#FF8A3E`; soul fire `#4CC4E8`.
- End: fog `#101A30` → `#060B18`, density `0.024`; ambient `#52648C`; void horizon `#7C9CD8` at `18%`;
  crisp stars (`1.2×` brightness, no nebula); purple vignette `12%`; enderman eyes `#C070FF` ×`2.2`;
  dragon breath `#D45BFF` ×`2.6`.
- Portals `#8E5CFF` at `22%` with bloom boost `+0.20`.

### Hero frame and special effects

- **Hero key art** (`sunset`, sun elevation `+4.5°` at yaw `-34°`): camera on a meadow rise at
  `Y = 84`, pitch `+4°`; foreground grass occupies lower `26%` of frame; a stream S-curve crosses the
  lower-left `u ∈ [-0.62, -0.30]`; ridge silhouettes at 18% and 28% of frame height; cumulus towers fill
  `u ∈ [-0.15, 0.72]`, `v ∈ [0.10, 0.62]` (measured from top) with silver rims toward the sun; five
  birds cross `u ≈ 0.34, v ≈ 0.30`.
- Legendary weather: rain breaks into golden sun-break — cloud cover `0.62`, godrays `1.0`, wet grass
  specular `+0.18`; waterspouts not included.
- Lava/campfire smoke column rises `12` blocks with `0.55` opacity and drifts with wind.

### Look-match acceptance cues

1. At sunset the sun sits low in a warm `#FFD9A0` horizon band under a `#1A3F7A` zenith; cumulus tops are
   `#FFF1DC` with slate-blue `#8E9FC4` bases and visible `#FFE2A8` rims.
2. Godrays form distinct bright wedges from the sun's screen position to the bottom edge, modulated by
   cloud occlusion, never a uniform screen-wide fog.
3. Shadows are crisp near the camera and clearly blue-teal (`#12364A` cast), with long cloud shadows
   drifting across the meadow.
4. Water at sunset shows a broken gold glitter path toward the sun over `#2E7F9E` body water and clear
   sky reflections; SSR reflects terrain at grazing angles.
5. Noon reads clean and natural (`#16508F` zenith, `#BBDCF4` horizon, white cumulus); frame grain is zero.

---

## 14. `nostalgia` — Nostalgia Shader

| Field | Value |
|---|---|
| Author | RRe36 |
| Lineage | Homage to first-generation shaderpacks (SEUS v08, Chocapic13 v3 era); sibling of NostalgiaVX |
| Genre | Stylized retro-real "remastered 2013 shader" look |
| Option surface | Time/weather, sky, clouds (vanilla-styled + optional second layer), color, effects |
| Visual thesis | "A warm memory of the first shader you ever installed." Warm sepia-orange sunsets, planar block clouds, a square sun with a fat halo, exaggerated bloom and godrays, wavy glassy water, soft cyan-lilac skies, granular 24 fps film texture and a cozy umber vignette. |

**Master defaults**: `exposure 1.12`, `contrast 1.08`, `saturation 1.14`, `vibrance 0.22`, tonemap
`filmic-soft` (white point 2.10). Recommended profile: *Classic (vanilla clouds + bloom + grain)*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun/moon disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFC27E` | `#3F6FC2` | `#FFD08A` | `#FFF0B3` | `#8FA6D4` | `#E8B77A` | `#4F86B8` | `#FFF6DF` | `#D9A2A0` |
| Noon | `#FFF2D0` | `#2F6CD0` | `#BFE2F8` | `#FFFBE6` | `#9FC4EC` | `#CFE4F2` | `#3F86C4` | `#FFFFFF` | `#B8B8D8` |
| Sunset | `#FFB45A` | `#3F6FC2` | `#FFD08A` | `#FFF0B3` | `#B39CB8` | `#E8B77A` | `#4F86B8` | `#FFF6DF` | `#D9A2A0` |
| Midnight | `#C4D2F2` | `#142452` | `#3E4E8E` | `#E8EEFF` | `#3B4A7E` | `#2E3A6A` | `#274E7E` | `#D8DCF2` | `#5A5E98` |
| Rain | `#D8D4D0` | `#6A7890` | `#B8B8C2` | `#E8E4DC` | `#98A0B0` | `#A8A8B4` | `#466A8C` | `#E4E2E0` | `#7A7E92` |

Key swatches (hero frame): peach horizon `#FFD08A`, sun square `#FFF0B3`, cloud cream `#FFF6DF`,
cloud mauve `#D9A2A0`, sepia veil `#E8B77A`, reflection gold `#FFCF87`, grass `#6FAE3B`, dirt `#8A5A32`,
leaf `#3F8F3A`, trunk `#5B3A22`, vignette umber `#2A1A12`.

### Atmosphere, clouds, and sky

- Sky is a three-stop stylized gradient: horizon `sky_horizon` (`#FFD08A`) → mid `#8FB2E0` at `30%`
  elevation → zenith `sky_top` (`#3F6FC2`), blended in Oklab for a creamy pastel transition; warm
  horizon glow `+0.30 · exp(-elevation · 9)` in `sky_horizon`.
- **Square sun**: a crisp rounded-square disc (`radius 0.70°`, corner radius `0.14°`, slight `0.02°`
  edge softness) in `#FFF0B3`, with a two-term halo `0.70·exp(-r·9) + 0.30·exp(-r·26)` in `#FFD08A`
  (`r` in sun radii); sun square is never circular. Moon is a square pale disc `#E8EEFF` at night.
- Clouds: **two planar vanilla-styled block layers** quantized on a `12 × 4` block cell grid.
  - Layer 1 (hero): altitude `192` blocks, cell `12 × 12` blocks with a half-block `6`-block top step on
    `50%` of active cells, coverage `0.42` (scaled by `cloud_amount`), thickness `4` blocks, wind `0.80`
    blocks/s along +X, crisp block edges (`≤ 1 px` AA), lit top `cloud lit` `#FFF6DF`, underside
    `cloud shade` `#D9A2A0`, sun-side left edge rim `#FFD08A`.
  - Layer 2 (optional): altitude `240` blocks, half cell size (`6 × 2` blocks), coverage `0.28`, opacity
    `0.55`, drift `1.10` blocks/s, tinted `#F2D2B8` (lit) / `#C8A0B0` (shade).
  - No volumetric marching, no soft noise edges; clouds read as floating voxel islands.
- Night: stars `900`, threshold `0.988`, square `2 px` sprites at 1080p, brightness `0.75×`, twinkle
  `±18%` at `1.2 Hz`; Milky Way absent.
- Fog: warm horizon haze `#E8B77A` at sunset (`density 0.022`), cool lilac `#A8A8D0` at night
  (`0.028`), computed without height falloff below `Y = 90` so distant terrain fades into a soft veil.

### Water

- Reflection: planar-style mirror reflection of sky, sun square and cloud layer, perturbed by
  2D ripple shears `dx = 0.014·sin(38x + 6ωt) + 0.006·sin(61x − 8ωt + 24y)` (`ω = 0.2618`,
  equivalent to 24 s loop) and `dy = 0.016·sin(34x + 6ωt + 0.5)`; vertical reflection strength `0.75`.
- Water body `#4F86B8` at noon (`#4F86B8` sunset), shallow brightening `×1.10`, depth blend `0.58`
  near horizon → `0.30` near camera; reflection mix clamped to `0.80`.
- Sun path: vertical gold column beneath the square sun, width `0.03 + 0.10·distance`, stripes
  `pow(max(0, sin(140v + 16·sin(30u) + 10ωt)), 8)` in `#FFCF87` at intensity `0.9`.
- Waves: amplitude `0.26` blocks, wavelength `4.8`, speed `1.05` blocks/s, three visible ripple
  trains; froth only at waterfalls (`threshold 0.80`, strength `0.45`); no SSR (mirror + sky fallback).
- Underwater: fog `#3F6E98`, density `0.090`, wobble `0.050`, desaturation `0.15`.

### Shadows and occlusion

- Shadow map `2048²`, single cascade-style `160`-block distance, bias `0.0008`, normal offset `0.06`;
  edges softened by `0.85` softness, PCF `8` taps.
- Shadow color is warm violet-grey `#6A5A88` at `18%` ambient fill, never pure black; darkest shadow
  multiplier `0.16` at noon, `0.22` at sunset.
- SSAO `8` samples, radius `1.00`, intensity `0.80`, power `1.8`, soft blur; entity AO `0.25`.
- Shadows fade softly beyond `120` blocks into the sepia haze (`fade 0.25`); cloud layer casts blocky
  planar shadows with `0.35` strength and soft `0.12` penumbra.

### Foliage and weather

- Wind: **exaggerated old-school sway** — leaves amplitude `0.075`, tall grass `0.095`, flowers `0.080`,
  vines `0.060`; frequency `1.6 Hz`; gust amplitude `0.045` every `5.5 s`; wave phase travels along +X
  at `2.2` blocks/s so whole forests visibly undulate.
- Translucency: leaves `0.38`, grass `0.34`, transmitted tint `#C8E060`; foliage saturation `×1.14`;
  top-face brightness `+14%`.
- Rain: wetness `0.65`, puddles off (planar water only), roughness `×0.60`; rain streaks long
  (`1.3` blocks) and slightly diagonal (`8°`), density `1.30`, splash rings `0.10` blocks at `2.0 Hz`.
- Snow: full-block white with sparkle `0.10`; warm sepia casts on snow at sunset (`#FFE2C0`).
- Clear-night fireflies `24` per 32×32 area, `#E8E070`, blink `0.4 Hz`.

### Torches, emissives, and post

- Torch `#FFB870`, intensity `1.25`, radius `14`, flicker `±8%` at `9 Hz`; lantern `#FFD08A`,
  `1.25`, radius `14`; glowstone `#FFD890`, `1.10`, radius `15`.
- Emissive boost: tier 2 `×2.6`, tier 3 `×3.6`; fire `±12%`; lava tint `#FF7A30`.
- **Bloom (exaggerated)**: `threshold 0.62`, `knee 0.28`, `intensity 0.55`, radius `8.0` taps across
  `6` mips, weighted ring kernel with weights `0.45 / 0.33 / 0.22` at `0.012 / 0.045 / 0.110` screen
  radii, tint `#FFDCA0`, plus veil `+0.10 · #E8B77A` scaled by bloom; wide dreamy halos around sun,
  clouds and torches.
- Godrays: radial wedges, `intensity 0.70`, `12` discrete wedges with `pow(..., 3.0)` angular falloff,
  samples `20`, decay `0.96`, exposure `0.34`, dust `0.15`, warm `#FFD08A`, applied at `0.45` strength
  over terrain.
- Tonemap: `filmic-soft` (soft shoulder, toe `0.15`, white point `2.10`); exposure `1.12` day,
  `+0.35 EV` night; auto-exposure adaptation half-life `3.0 s`, min `0.70`, max `2.2`.
- Grade: contrast `1.08` pivot `0.48`; saturation `1.14`; vibrance `0.22`; warmth
  `c = mix(c, c·(1.10, 0.98, 0.80), 0.55)`; sepia `c = mix(c, luma(c)·(1.10, 0.98, 0.80), 0.20)`;
  shadow lift `+0.06` in `#2A1A12`; highlight tint `#FFE8C0` at `8%`.
- Effects: vignette `0.30` umber `#2A1A12`; **film grain** `0.028` stepped at `24 fps` (re-seeded each
  `1/24 s`), luminance-weighted `0.6 + 0.4·luma`; chromatic aberration `0.00 px`; sharpening `0.10`;
  motion blur off; optional CRT preset (scanlines `0.06`) off by default.

### Nether and End

- Nether: fog `#C4502A` → `#4A140C`, density `0.060`, ambient `#D07850` at `0.9×`; lava `#FF8030`,
  intensity `2.2`, radius `22`; warm sepia grade holds (highlight `#FFD08A` at `15%`); godrays tinted
  `#FFB870`; vignette `0.32`.
- End: fog `#6E5AA0` → `#2A1E52`, density `0.026`; ambient `#8870C0`; End sky `#4A3E9A` horizon to
  `#1E1A4E` zenith; void horizon `#C090FF` at `20%`; blocky stars `2 px`; purple umber vignette `0.26`.
- Portals `#A070FF` at `25%`, strong bloom (`+0.25`).

### Hero frame and special effects

- **Hero key art** (`sunset`, sun elevation `+1.0°` at yaw `-22°`): camera at `Y = 72`, pitch `0°`
  over a lake; square sun sits at frame-left (`u = 0.28`, `v = 0.50` from top) partly behind a small
  voxel grass islet at `u ∈ [0.32, 0.56]` topped by a 3×3×2-block cube tree (`trunk 4` blocks tall);
  mirror lake fills the lower `38%` of frame; `7` block-cloud clusters occupy the upper band
  `v ∈ [0.14, 0.40]`; `12` godray wedges fan across the frame; vignette corners at `30%`.
- Alternate preset "Super Duper": bloom `0.65`, godrays `0.85`, cloud coverage `0.52`, grain `0.020`.

### Look-match acceptance cues

1. The sun is a crisp **square** with a fat warm halo, never a circle; block clouds have stair-stepped
   tops and mauve undersides (`#D9A2A0`).
2. Whole frame carries a warm sepia-orange cast (mean `R − B ≥ 0.10`), while upper sky stays soft blue
   (`#3F6FC2`) and lake reflections show the square sun as a wobbling gold column.
3. Bloom is obviously exaggerated: halos around sun and cream cloud edges, plus low-contrast warm veil;
   the image is noticeably soft, not crisp-modern.
4. Film grain is visible in flat sky (std-dev `0.012–0.030`) and the corners fall to warm umber
   (`#2A1A12`) at `~30%` vignette.
5. At noon the scene still reads as a bright saturated cartoon-Minecraft postcard, not photoreal:
   cyan-blue sky, cream block clouds, vivid green islets, zero SSR complexity.

---

## 15. `astralex` — AstraLex Shaders

| Field | Value |
|---|---|
| Author | LexBoosT |
| Lineage | BSL Shaders edit (Capt Tatsu), with additions from the Complementary family and Lex's own LexShino lineage |
| Genre | Maximal cosmic fantasy with very high customization (1000+ options, 9 presets) |
| Option surface | Full BSL-style tree plus cel shading, CRT/scanlines, planet/Majora moon, nebula, constellations, shooting stars, birds, reticles, screen raindrops |
| Visual thesis | "More sky than anyone else." A jewel-box night: three aurora curtains, a tilted ringed planet, magenta-cyan nebula, twinkling stars, a periodic shooting star, mirror lake, cherry-blossom shores and drifting petals — saturated, luminous, never muddy. |

**Master defaults**: `exposure 1.10`, `contrast 1.05`, `saturation 1.16`, `vibrance 0.20`, tonemap
`ACES-fit` (white point 1.80). Recommended profile: *Astra Dream (aurora + planet + bloom + petals)*.

### Time-of-day palette

| Phase | Sun/moon tint | Sky zenith | Sky horizon | Sun/moon disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFB6D8` | `#22165E` | `#D86AA8` | `#FFE0B0` | `#7A5AB0` | `#B678C0` | `#2A3A86` | `#FFD0E8` | `#6A4A9A` |
| Noon | `#FFF4F0` | `#2A4FB8` | `#9FD8F2` | `#FFFDF6` | `#8FB8EC` | `#BFDCF2` | `#1F6FA8` | `#FFFFFF` | `#A8B6E8` |
| Sunset | `#FF8A8A` | `#2B1B6E` | `#FF7AB0` | `#FFD090` | `#8A5AA8` | `#E080A8` | `#2E3A8E` | `#FFC8D8` | `#5E3F94` |
| Midnight | `#B7C9FF` | `#070B2E` | `#3B2A78` | `#FFD9F2` | `#3A3A8E` | `#2A2266` | `#17306E` | `#8A7ADC` | `#3A2E7A` |
| Rain | `#C8D0EE` | `#1B2054` | `#5A4E96` | `#D8D8FF` | `#4A4A8E` | `#4E4488` | `#1C2E6E` | `#9A90D0` | `#443A7E` |

Key swatches (hero midnight): deep space `#070B2E`, indigo `#1B1F66`, horizon violet `#3B2A78`,
nebula magenta `#D13FA8`, nebula cyan `#2FD5E8`, aurora mint `#37F2C4`, aurora violet `#8A5CFF`,
planet blue `#5D7BF0`, planet pale `#B7C9FF`, ring pink `#FFD9F2`, star white `#F2F6FF`, blossom pink
`#FF8FC7`, shore ink `#120F2E`, trail cyan `#9FE8FF`.

### Atmosphere, clouds, and sky

- Sky gradient in Oklab: horizon violet → mid `#1B1F66` → zenith `sky_deep` (`#070B2E`), with horizon
  violet bloom `+0.16·#8A5CFF·exp(-elevation·10)`. No Rayleigh/Mie scattering model; sky is an
  artistic emissive dome.
- **Nebula**: two 5-octave warped fBm sheets — magenta `#D13FA8` (screen weight `0.62`, threshold
  `0.05–0.55`) and cyan `#2FD5E8` (weight `0.42`, threshold `0.12–0.62`), domain-warped `0.20`, dust-lane
  attenuation `0.35`, nebula strength `0.90`; biased to the right half of the sky; fades within `3°` of
  the horizon.
- **Stars**: three cell layers (`cell 0.050 / prob 0.30`, `0.031 / 0.42`, `0.020 / 0.55` scaled by
  `star_density 0.62`), total `≈ 420` above horizon, brightness quartic, twinkle `±28%` at integer
  frequencies 2–5 cycles per 24 s loop, 10% warm `#FFE0B0`, 12% cyan `#9FE8FF`, 78% `#F2F6FF`; brightest
  `2.5%` get a 4-point cross glint at `0.45` weight. **Constellation**: 9-node "W + handle" in
  `u ∈ [0.52, 0.86], v ∈ [0.26, 0.44]` (from top), nodes `0.95` brightness, edges `0.38` alpha `#9FE8FF`.
- **Ringed planet**: planet centre at `(-13°, +23°)` from view centre at midnight, angular radius
  `6.6°` (`R = 0.115` screen units), tilted ring system `−18°`, rings from `1.35R` to `2.25R` with
  Cassini gap at `1.78R` (`±0.035R`) and ringlets `sin(rr·46 + 1.3)`; banded albedo `#5D7BF0` ↔
  `#B7C9FF` at 11 bands + 1 sine warp, terminator lit from upper-left, cyan-violet atmospheric rim
  `pow(1 − z, 3)` at `0.55`; rings `#FFD9F2` → `#B7C9FF`, back half rendered behind the disc, front half
  in front; shadow side darkened `×0.55`.
- **Aurora curtains**: three ribbons at base heights `+0.15 / +0.205 / +0.26` screen units above horizon,
  heights `0.24 / 0.20 / 0.16`, wave lengths `2.4 / 3.0 / 3.6` rad/unit, drift `1–3` cycles per 24 s,
  vertical rays `150–178` rad/unit shimmering via 3-octave fBm, strength `0.92 / 0.76 / 0.60 × aurora`.
  Colour ramp mint `#37F2C4` → cyan `#2FD5E8` → violet `#8A5CFF`, pink `#D13FA8` fringe on the top
  ribbon; additive, spans `|u| ≤ 0.80` of the sky. Aurora brightness feeds bloom at `×0.65`.
- **Shooting star**: one per `6.0 s` period, active `τ ∈ [0.20, 0.36]`, diagonal from `(0.55, 0.40)` to
  `(−0.42, 0.22)`, tail `0.17` units, width `0.0035·(1 + s/0.17)`, cyan `#9FE8FF` → white `#F2F6FF`,
  head flare radius `0.006` at `1.4` gain.
- **Clouds**: thin `2.5D` layered violet-mauve fBm wisps, coverage `0.34`, altitude `260` blocks,
  opacity `0.40` at night (`0.55` at day), wind `0.70` blocks/s; night tint `lit #8A7ADC / shade #3A2E7A`
  lit by moon; day clouds are soft pink-cream cumulus wisps (no heavy volumetric reward).
- Night moon: when the planet is enabled it replaces the moon; with planet off, moon disc `1.0°` `#FFD9F2`
  with `#FF8FC7` halo. Birds: `9` small silhouettes crossing the sky in a loose V at `0.55` blocks/s,
  wing flap `2.8 Hz` (toggle).
- Fog: fantasy colored fog tinted by phase (`#2A2266` night, `#E080A8` sunset), density `0.016` day /
  `0.026` night, height falloff half-life `30` blocks; no desaturation.

### Water

- Mirror lake: SSR strength `0.82`, steps `28`, step scale `1.6`, thickness `0.50`, roughness `0.04`;
  recursion-style sky+planet+aurora+stars reflection with depth attenuation `0.82·exp(-depth·1.2)`;
  ripples `dx = 0.010·sin(140v + 6ωt) + 0.006·sin(77v − 3ωt + 1.3)`, `dy = 0.012·sin(95v + 2ωt)`.
- Deep tint `#17306E`; water body saturates toward `#2A4FB0` at day; horizon glint line `#9FE8FF` at
  `0.22` alpha, width `0.004` screen.
- Fresnel `F0 0.02`, reflectance clamp `0.92`; waves amplitude `0.14` blocks, wavelength `5.2`,
  speed `0.75`, octaves `3`, roughness `0.04`; caustics strength `0.30`, tile `4.0`, speed `0.45`.
- Underwater fog `#1A2E80`, density `0.080`, wobble `0.045`, godrays tinted `#8A5CFF` at `0.35`
  (underwater aurora light).
- Optional screen raindrops: `30` drops, lens refraction `0.025`, slide speed `0.20`, enabled only in rain.

### Shadows and occlusion

- Shadow map `2048²`, distance `128` blocks, bias `0.0007`, normal offset `0.05`; PCF `8` taps soft
  `0.85`, purple-tinted penumbra (`#3A2E7A` ambient floor `0.14`).
- SSAO `10` samples, radius `1.20`, intensity `0.85`, power `1.8`, blur `3×3`; entity AO `0.28`;
  colored shadows on (glass transmit `0.80`, water tinted).
- Cel-shading option: `2`-band ramp, shadow edge at `0.35` luminance, outline `0.6 px` `#120F2E` at
  `0.45` alpha; off by default.
- Cloud-shadow strength from wisps `0.25` (subtle).

### Foliage and weather

- Cherry blossoms: leaves amplitude `0.055`, frequency `1.1 Hz`, gust `0.040` every `7.5 s`; falling
  petals `26` per `24 s` loop per 16-block area, speed `0.18` blocks/s, lateral sway `0.05` blocks,
  size `0.12` blocks, colour `#FF8FC7` with `#FFD9F2` lit side; petals glowing `×1.15` for bloom.
- Foliage translucency `0.42` (leaves), `0.36` (grass); transmitted tint `#FF9FC8` for cherry leaves and
  `#8AE0A0` for normal leaves; saturation `×1.12`; top-face brightness `+10%`.
- Rain: wetness `0.80`, puddles `0.66` threshold, ripple `3.0 Hz`, puddle reflection tinted violet;
  rain streaks `0.9` blocks, density `1.20`; lightning `#D8D0FF` at `0.8` flash, tints clouds lilac.
- Snow sparkle `0.18`, colour `#CFE0FF` (moonlit blue); night fog near ground carries `#3A2E7A`.

### Torches, emissives, and post

- Torch stays warm `#FFB070`, intensity `1.20`, radius `14`, flicker `±6%` at `7 Hz`; lantern
  `#FFD0A0`, `1.20`, radius `14`; soul lantern `#5CE0FF`, `1.15`, radius `13`.
- Emissive boost: tier 2 `×2.8`, tier 3 `×3.8`; fire `#FF9A50`; glowstone `#FFE0B0`; cherry leaves
  `+0.10` emissive at night; aurora `×0.65` bloom bias.
- **Bloom**: `threshold 0.55`, `knee 0.30`, `intensity 0.36` (`0.65·bloom`, default bloom `0.55`),
  radius `7.0` taps, weights `0.40 / 0.34 / 0.26` at `0.012 / 0.035 / 0.085` screen radii, mips `6`,
  tint `#FFE0F4` (pink-white), anamorphic streak `0.10`.
- Godrays: `intensity 0.30` at day (BSL-style volumetric), `0.15` at night; at night an **aurora
  ambient shaft** fills the upper sky at `+0.08` luma; samples `24`, decay `0.96`.
- Tonemap: `ACES-fit`, white point `1.80`; exposure `1.10` day, `+0.40 EV` night; adaptation half-life
  `2.0 s`, min `0.65`, max `2.4`.
- Grade: contrast `1.05` pivot `0.45`; saturation `1.16`; vibrance `0.20`; hue shift option
  `−0.20..+0.20` turns (default `0`); shadow tint `#120F2E` at `5%`; highlight tint `#FFE0F4` at `5%`;
  optional `hue_shift = +0.05` yields the "Dream" magenta-leaning variant.
- Effects: vignette `0.16` tinted `#070B2E`; chromatic aberration `0.00 px` (optional `0.25 px`);
  sharpening `0.12`; film grain `0.000`; motion blur off; DOF optional `0.22`; optional CRT/scanline
  preset (scanlines `0.08`, barrel `0.02`, enabled off by default).

### Nether and End

- Nether: fog `#5A2A9A` → `#1E1048`, density `0.055`, ambient `#7A4AC0` at `0.85×`; lava `#FF7AC8`
  (magenta-shifted for fantasy consistency, intensity `2.2`, radius `22`); soul fire `#5CE0FF`;
  godrays tinted `#C08AFF`; nebula-tinted heat distortion `0.003`.
- End: fog `#140C3A` → `#07041C`, density `0.022`; ambient `#5A4AB0`; void horizon `#B07CFF` at `26%`;
  End sky gets nebula `×1.3` and `2×` star density; aurora ribbons in violet-pink; enderman eyes
  `#D07CFF` ×`2.6`; dragon breath `#FF7AD8` ×`3.0`; shooting stars every `4 s`.
- Portals `#9A6CFF` at `28%`, strong pink bloom bias `+0.30`.

### Hero frame and special effects

- **Hero key art** (`midnight`, moon elevation `+46°`, camera yaw `+18°`, at a still lake `Y = 64`,
  pitch `+2°`):
  - Planet disc centre at `(u = 0.43, v = 0.30)` from top-left with rings spanning `u ∈ [0.27, 0.60]`,
    `v ∈ [0.17, 0.43]`.
  - Aurora ribbon 0 base crossing `v ≈ 0.42` at `u = 0.5`, ribbons stacked to `v ≈ 0.12`.
  - Shooting star visible near `(0.62, 0.30)` when `t = 1.5 s` in its 6 s loop.
  - Cherry tree silhouette on right shore `u ∈ [0.72, 0.90]`, blossoms glowing `#FF8FC7` with halo.
  - Mirror lake lower `34%` of frame reflecting planet, aurora and blossoms (`B/R ≥ 1.6`).
- Preset "PlayStation": cel shading on, CRT scanlines on, saturation `1.05`, bloom `0.25`, grain `0.015`.
- Preset "Realistic Day": aurora/planet off, saturation `1.06`, clouds `0.55` volumetric-lite, bloom `0.24`.

### Look-match acceptance cues

1. Night sky is deep indigo-violet (`#070B2E` → `#3B2A78`), never black, carrying a bright ringed
   planet in the upper-left third and 3 additive aurora ribbons (mint → cyan → violet) with vertical ray
   striation.
2. Stars are dense and twinkling (`≈ 420` above horizon), with a 4-point glint on the brightest and a
   visible 9-node constellation; a shooting star crosses once every 6 s.
3. Cherry blossoms (`#FF8FC7`) glow on the right shore and drift as petals; lake reflections reproduce
   the aurora and planet with horizontal ripple shear.
4. Palette is saturated violet + cyan + magenta with no warm sepia cast, no daylight sun, no grain.
5. Bloom halos around planet rim, aurora, blossoms and stars are soft and pink-white (`#FFE0F4`).

---

## 16. `rethinking-voxels` — Rethinking Voxels

| Field | Value |
|---|---|
| Author | gri573 |
| Lineage | Complementary Reimagined edit (EminGT) with voxelization, ray-traced occlusion checks and colored flood-fill block light |
| Genre | Gameplay-first clean daylight shader with colored dynamic lighting |
| Option surface | Complementary-style tree plus voxelization / colored lighting / volumetric settings |
| Visual thesis | "Light should have a color and a sharp shadow." Crisp, bright, airy Minecraft daylight where every torch, sea lantern and glowstone floods its surroundings with saturated colored light and casts hard voxel-shaped shadows — cyan crystal pools on the left, amber torch pools on the right, neutral white where they meet, soft light shafts rising into a clean blue sky. |

**Master defaults**: `exposure 1.04`, `contrast 1.04`, `saturation 1.04`, `vibrance 0.06`, tonemap
`ACES-fit` (white point 1.45). Recommended profile: *Voxel High (colored lights + sharp colored shadows + VL)*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun/moon disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFE2C0` | `#3F7EC8` | `#FFD2B0` | `#FFF4E0` | `#8FA8D0` | `#D8D8E8` | `#3F8AC0` | `#FFF6EC` | `#B0BEDC` |
| Noon | `#FFF7E0` | `#4F9BE6` | `#CFE9FF` | `#FFFBE8` | `#A8C8EC` | `#DCEBF8` | `#4FA9E0` | `#FFFFFF` | `#B9CFE8` |
| Sunset | `#FFC890` | `#3A6FC0` | `#FFC8A0` | `#FFEED0` | `#A0A4CC` | `#E8C8B8` | `#3F88BC` | `#FFF0E0` | `#A8A8CC` |
| Midnight | `#BFD4FF` | `#0A1430` | `#1E3258` | `#DCE8FF` | `#2E4268` | `#182848` | `#143A5E` | `#A8B8DC` | `#3A4E78` |
| Rain | `#DCE4EC` | `#5A7690` | `#B0C4D4` | `#E8EEF4` | `#8AA0B8` | `#9CB0C0` | `#3A7AA0` | `#D8E0E8` | `#6E8298` |

Key swatches: sun ivory `#FFF7E0`, cyan light `#43DCFF`, cyan shade `#0E5A7A`, amber light `#FF9D3D`,
amber shade `#7A3410`, grass top `#6CBF4A`, grass side `#4D9338`, dirt `#8A623F`, stone `#8E99A6`,
pond blue `#4FA9E0`, slate ambient `#24364D`.

### Atmosphere, clouds, and sky

- Clean analytic sky: zenith → horizon gradient (`#4F9BE6` → `#CFE9FF`), `turbidity 2.4`, Mie `g 0.78`,
  Mie strength `0.18`, Rayleigh `1.0`, horizon boost `1.06`; broad out-of-frame sun brightening
  `+0.22·#FFF7E0·exp(-r·2.2)` toward upper-left.
- Sun disc `0.80°` radius, `#FFFBE8` at `1.0` intensity; moon `1.0°` `#DCE8FF`; night stars `1,400`,
  crisp `1.1 px`, twinkle `±12%` at `1.6 Hz`.
- Clouds: clean stylized **voxel-box clouds** — `3` clusters built from `0.07 × 0.035` box units
  (block-quantized silhouettes with soft `1 px` AA), cream `#FFFFFF` tops, `#B9CFE8` bottoms, altitude
  `220` blocks, drift `0.42` blocks/s, coverage `0.38`; no volumetric march (performance-first), plus a
  faint high cirrus veil at `0.10` opacity.
- Fog: bright aerial perspective only near the horizon: density `0.008` day / `0.018` night, tint
  `#DCEBF8` day / `#182848` night, exponential height falloff half-life `40` blocks; colored lights do
  not fog out.
- Sky ambient is bright cool blue: upward faces receive `#4F9BE6`-tinted hemisphere fill at `0.42`
  relative to sun `1.15` (see lighting model).

### Lighting model (colored flood-fill signature)

- Direct sun: `#FFF7E0` at intensity `1.15`, direction `normalize(-0.45, 0.55, 0.70)` (adjusted by
  `sun_elevation`, default `0.70`, range `0.25–0.95`). Direct light obeys a hard voxel shadow map / DDA
  (`shadow = 0` on occluded voxels).
- Ambient hemisphere: `mix(#24364D, #4F9BE6, 0.5 + 0.5·N.z) · 0.42`; top faces brightest, side faces
  shaded ×`0.84` (left) / ×`0.68` (right) relative to albedo; no dark room floors — shadowed stone stays
  readable around luma `0.20–0.28`.
- **Colored block lights (Voxel flood-fill)**: each emitter carries a color, intensity and radius;
  light floods voxel cells with BFS-style propagation (light level decays `1` per block along each
  axis, subtract `1` extra on diagonal propagation) then converts to smooth per-pixel colored
  irradiance with inverse-square-like falloff `att = max(0, 1 − d/R)^2`, intensity `2.6·voxel_light`,
  radius `R = 13·light_radius` blocks (default `light_radius 1.0`, range `0.65–1.6`). Emitters:
  - Sea lantern / crystal lamp `#43DCFF` (cyan), `6` per 32-block diorama, dynamic radius `13` blocks;
  - Torch `#FF9D3D` (amber), intensity `1.15`, radius `13` blocks, flicker `±10%` at `6 Hz`;
  - Glowstone `#FFD27A` warm-neutral, radius `15`; soul lantern `#4FD8FF` cyan, radius `12`;
  - Lava `#FF7A2E`, radius `18`; redstone lamp `#FFB060`, radius `14`; sculk `#3FE0C8`, radius `10`.
- **Colored shadows**: every colored emitter traces sharp voxel occlusion rays (DDA over the voxel
  grid, `10` steps default, `8` angular jitter taps scaled by `shadow_softness` `0.06` → crisp `≤ 2 px`
  penumbra). Occluded voxels receive `0` from that emitter, so a torch behind a stone block leaves a
  hard-edged amber shadow on the grass while cyan still fills it from the other side.
- **Color mixing**: light contributions add in linear space. Overlap of cyan (`#0E5A7A`-tinted
  shadows on the left) and amber (`#7A3410`-tinted on the right) produces neutral warm-white
  (saturation ≤ `0.15`, luma ≥ sunlit stone `0.72`) in a `7`-block overlap zone; never muddy grey.
- Bounce: one-bounce flood fill at `0.25×` colored light into neighboring floor cells (subtle color
  bleed around corners, radius `3` blocks).
- **Volumetric light shafts**: each emitter casts a soft cone upward (`half-angle 0.20 rad`, length
  `0.34` screen units, noise `0.82 + 0.18·fbm`, additive `0.34·volumetric` at default `0.80`) for both
  cyan and amber emitters; plus cool sky shafts through clouds at `0.12` strength. Cones composite at
  `0.6` alpha over sky and terrain.
- End/Nether ambient remains readable: Nether `#5A2A24` ambient `0.35`, End `#1C1C40` ambient `0.25`.

### Water

- Clean, bright, low-noise: SSR strength `0.80`, steps `24`, step scale `1.5`, thickness `0.50`,
  roughness `0.05`; pond body `#4FA9E0`, sky reflection mix `0.35` toward `#CFE9FF` near the surface.
- Fresnel `F0 0.02`, reflectance clamp `0.90`; waves amplitude `0.12` blocks, wavelength `4.5`, speed
  `0.80` blocks/s, octaves `2`, ripple highlights `sin((x + y)·90 + 2ωt)` thresholded `> 0.86` in
  `#FFFFFF` at `0.35`.
- Refraction offset `0.030`; absorption extinction `(0.36, 0.12, 0.075) /block`; underwater fog
  `#2F7FB0`, density `0.075`, wobble `0.030`.
- Foam: shoreline threshold `0.78`, intensity `0.45`, scale `3.0`, speed `0.9`; caustics `0.28`,
  tile `4.0`, speed `0.50`. Colored lights tint the water surface (`cyan`/`amber` reflection lobes).
- Rain wetness `0.55`, puddle threshold `0.66`, roughness reduction `×0.55`, ripples `2.4 Hz`.

### Shadows and occlusion

- Voxel shadow resolution `1/1` block (exact voxel grid, no shadow-map aliasing in the near field),
  ray-traced occlusion sphere radius `0.35` blocks; screen-space shadow map `2048²` for entities and
  far terrain at `144` blocks.
- PCF only for the sun (Poisson `8` taps, softness `0.80`), hard for colored voxel lights by default
  (`shadow_softness 0.06`); `shadow_softness` max `0.30` gives soft `4–6 px` penumbrae.
- **Voxel AO**: edge proximity to a taller neighboring column (`ΔH ≥ 1` within `0.03` tile of the
  edge) multiplies `0.72` (edges) and `0.56` (corners), crisp smooth over `0.012` screen units, depth
  scaled by `ao_strength` (`0.85` default); 1-voxel seams darken `×0.93`; no black outlines.
- Per-voxel texture jitter `0.95 + 0.09·hash12(voxel)`; stone strata lines `2` per block; grass-side
  overhang `1/8` block darker `#4D9338`.
- Entity shadows from colored lights use capsule-vs-voxel DDA with the same colors, so mobs cast cyan
  or amber tinted shadows matching the emitter that casts them.

### Foliage and weather

- Wind: crisp but modest — leaves amplitude `0.035`, grass `0.050`, crops `0.040`, frequency `1.3 Hz`,
  gust `0.025` every `6 s`, bias `0.60`.
- Translucency: leaves `0.32`, grass `0.28`, transmitted tint `#A8E060`; foliage saturation `×1.04`;
  top-face brightness `+8%`; no color exaggeration.
- Rain: wetness `0.55`, puddle threshold `0.66`, roughness reduction `×0.55`; rain streaks `0.80`
  blocks, density `1.10`, splash `0.08`; during rain `cover +0.25`, fog `×1.3`, sun `×0.80`, colored
  light pools stay saturated (`×1.10` compensation) so gameplay reads in storms.
- Snow: clean white with sparkle `0.14`; colored block lights tint snow strongly (saturation `×1.15`
  on snow faces) — a signature gameplay read.
- Clear night: sky ambient `#1E3258`, no horror crush; torches remain the main light; stars clean.

### Torches, emissives, and post

- Emissive core colors: sea lantern `#43DCFF` (`×2.6` tier 2), torch flame `#FF9D3D` (`×2.2` tier 1),
  glowstone `#FFD27A` (`×2.6`), lava `#FF7A2E` (`×3.4`), beacon `#9FE8FF` (`×3.8`); flames flicker
  `±8%` at `7 Hz` with small geometric flame sway.
- **Bloom**: `threshold 0.78`, `knee 0.30`, `intensity 0.24`, radius `4.5` taps, mips `4`, tint
  `#FFF8EC`, threshold applied per-emitter color so cyan and amber halos stay hue-pure (`0.010` and
  `0.030` screen radii, weights `0.6 / 0.4`).
- Godrays: only volumetric cones from colored emitters (`0.34` each, see above) plus cool sun shafts
  `0.12`; samples `16`, decay `0.95`.
- Tonemap: `ACES-fit`, white point `1.45`; exposure `1.04` day, `+0.45 EV` night, `+0.35 EV` caves;
  adaptation half-life `1.8 s`, min `0.70`, max `2.2`.
- Grade: contrast `1.04` pivot `0.46`; saturation `1.04`; vibrance `0.06`; shadow tint `#24364D` at
  `3%`; highlight tint `#FFF8EC` at `3%`.
- Effects: vignette `≤ 0.04`; chromatic aberration `0.00 px`; sharpening `0.15`; film grain `0.000`;
  motion blur off; DOF off; no scanlines, no CRT, no lens dirt.

### Nether and End

- Nether: fog `#4A2018` → `#1A0A08`, density `0.048`, ambient `#5A2A24` at `0.35×`; lava `#FF7A2E`
  radius `18`; cyan soul fire `#4FD8FF` and soul lanterns flood cyan pools beside amber lava —
  the colored-light showcase; heat distortion `0.002`.
- End: fog `#141430` → `#080818`, density `0.018`; ambient `#1C1C40` at `0.25×`; void horizon `#4A4A9A`
  at `14%`; enderman eyes `#C070FF` ×`2.2`; end rods `#E8E0FF` radius `12` neutral-cool; crisp stars.
- Portals `#8E5CFF` at `18%`, clean bloom.

### Hero frame and special effects

- **Hero key art** (`noon`, sun elevation `+62°`): isometric-like 3/4 view of a `11 × 11` tile voxel
  diorama (camera at `Y = 78`, pitch `−28°` equivalent game view looking down on a `24 × 24` block
  terrace):
  - Left garden terrace at `H = 1` with `3` cyan crystal lamps (sea lantern on stone pedestal) producing
    `3` bright cyan pools (`#43DCFF` cast) with hard cyan shadows away from each lamp.
  - Right stone shelf at `H = 2` with `3` amber torch poles (`#FF9D3D` pools) and hard amber shadows.
  - Front-left `4 × 4` pond (`#4FA9E0`), back hill `H = 3` with two cube trees, one chimney with `3`
    smoke puffs.
  - Overlap zone near centre-left where cyan + amber light yields neutral warm-white on stone.
  - `6` upward volumetric cones (3 cyan, 3 amber) rising into a `#4F9BE6` sky with `3` white box
    clouds; zero grain, near-zero vignette.
- Preset "Colored Lights Off": `voxel_light = 0` returns neutral block lighting (vanilla-plus day look);
  `volumetric = 0` removes shafts; `shadow_softness = 0.30` gives soft colored shadows for low-end GPUs.

### Look-match acceptance cues

1. Noon frame is bright and clean (mean luma `0.52–0.58`, p10 `≥ 0.22`, no crushed blacks, no grain,
   corners within `12%` of centre luma): a crisp daylight voxel diorama under `#4F9BE6` → `#CFE9FF` sky.
2. Cyan light pools (`#43DCFF`, hue 185–200°, `B − R ≥ 0.22`) cover `3–8%` of frame around crystal lamps;
   amber pools (`#FF9D3D`, hue 24–36°, `R − B ≥ 0.22`) cover `2–6%` around torch poles.
3. Shadows cast by cyan lamps are cyan-tinted (not grey), shadows cast by torches are amber-tinted, and
   both edges are hard voxel shapes (`≤ 2 px` transition); where the pools overlap the light reads
   near-neutral bright white.
4. Six upward light shafts are visible above emitter tops; voxel AO crisply darkens inside corners while
   faces remain clean flat colors.
5. Setting `voxel_light = 0` drops saturated cyan+amber coverage below `1.5%` without changing geometry.

---

## 17. `insanity` — Insanity Shader

| Field | Value |
|---|---|
| Author | ElocinDev |
| Lineage | BSL Shaders base (Capt Tatsu); original horror weather, fog and grade systems; predecessor of Hysteria |
| Genre | Monochrome folk-horror survival (built for horror modpacks such as Fear Nightfall) |
| Option surface | ~251 options across fog, weather, clouds, lighting, post, quick-presets |
| Visual thesis | "The lantern is the only friend you have." Strip color to cold slate, drop ambient to near-black, let thick rolling grey fog swallow the forest, light one tiny flickering amber lantern, and hide two crimson eyes in the dark — then add grain, breathing warp, ghosting, radial chromatic aberration and a heavy vignette. |

**Master defaults**: `exposure 0.95`, `contrast 1.12`, `saturation 0.23`, `vibrance 0.00`, tonemap
`ACES-fit` (white point 1.35). Recommended profile: *Fear Nightfall (default horror)*.

### Time-of-day palette

| Phase | Key tint | Sky zenith | Sky horizon | Moon/sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#B8BEC4` | `#0A0E14` | `#2A343C` | `#C8D0CC` | `#1A232B` | `#3A464E` | `#121A20` | `#6F7A80` | `#2D3840` |
| Noon | `#D0D4D6` | `#2A3640` | `#6F7E88` | `#E0E2DE` | `#3A4A56` | `#7A8A94` | `#1E2E38` | `#A8B2B8` | `#56646E` |
| Sunset | `#B0A8A4` | `#0C1018` | `#343A40` | `#D0CCC0` | `#1E242C` | `#3E464C` | `#141C24` | `#7A7E80` | `#303840` |
| Midnight | `#CFD8D2` | `#05070B` | `#1A2129` | `#CFD8D2` | `#0E141B` | `#2D3840` | `#0A1218` | `#6A747A` | `#1E262E` |
| Rain | `#A8B0B8` | `#06090D` | `#202A32` | `#B8C0C0` | `#101820` | `#404E58` | `#0C161E` | `#5A666E` | `#242E36` |

Chromatic accents (only non-slate colors allowed): lantern amber `#FFB055` (flame core `#FFF1C9`),
crimson eyes `#E02A2A` (core hot centre `#FF8A7A`) with fog spill `#A10F1C`. Key swatches: night void
`#05070B`, fog slate `#1A2129`, moon pale `#CFD8D2`, fog mid `#2D3840`, tree ink `#020304`,
ash grey `#6F7A80`, pale mist `#8C9A9A`.

### Atmosphere, clouds, and sky

- Sky is a two-stop foggy gradient `#1A2129` → `#05070B` with no stylized glow; moon disc radius
  `3.15°` (screen `0.055` units) in `moon_tint #CFD8D2`, mottled `0.86 + 0.14·fbm`, halo
  `+0.20·#8C9A9A·exp(-r·14)`; thin fog wisps cross the disc at `0.45` opacity, drifting `0.05` rad/s.
- Stars: at most `22` dim pinpricks (`threshold 0.985`, size `0.9 px`, brightness `≤ 0.35`), only
  above `+15°` elevation; no Milky Way.
- **Rolling fog banks (hero feature)**: 4 stacked world-space fog layers with densities
  `0.020 / 0.026 / 0.032 / 0.040 /block` and gradients `7.5 / 8.5 / 9.5 / 11.0`; each layer is a
  4-octave fBm sheet at wavelengths `48 / 28 / 16 / 10` blocks, drifting at `0.18 / 0.36 / 0.54 / 0.72`
  blocks/s with lateral wave `±0.15·sin(ω·t)`; colors ramp `#1A2129 → #2D3840 → #6F7A80 → #8C9A9A`
  from bottom to top; horizon glow strip `#8C9A9A` at `0.26` alpha centered on `elevation −3.5°`;
  total fog opacity scales `0.55 + 0.42·fog_density` (default `fog_density 0.75`); ground fog pools
  below `Y = 70` with height falloff `0.20 /block`. Fog swallows all geometry beyond `36–48` blocks at night.
- Clouds: low, dense 3D fog-sheet clouds at `Y = 96–150`, coverage `0.62`, density `0.70`, cloud base
  hidden in fog; lit `#6A747A`, shade `#1E262E`; moon-glow edge silhouette only, `0.20` silver lining.
- No colorful sunsets: dawn/sunset are slightly lifted grey bands (`#2A343C`, `#3A464E`), sun disc
  never visible through haze (opacity `≥ 0.85`).
- Rain: fog density `×1.60`, cloud coverage `+0.20`, key light `×0.55`, horizon `#404E58`.

### Water

- Dark, cold, reflective: body `#0A1218` night (`#1E2E38` noon), absorption extinction
  `(0.55, 0.48, 0.46) /block` (near-neutral, slightly green), SSR strength `0.55`, steps `20`,
  roughness `0.07`, sky fallback tint `#1A2129`.
- Fresnel `F0 0.02`, reflectance clamp `0.85`; waves amplitude `0.16` blocks, wavelength `5.5`, speed
  `0.70`, octaves `3`; wet sheen streak under moon `#2D3840` at `0.45` along a `0.5`-block meander.
- Foam: thin pale-grey `#6F7A80`, threshold `0.80`, intensity `0.35`; no caustics (suppressed to `0.08`).
- Underwater: fog `#05090C`, density `0.110`, wobble `0.050`, desaturation `0.85`; lantern still lights
  `6` blocks of murky amber around the camera.
- Rain: wetness `0.90`, puddle threshold `0.48`, puddle reflectivity `0.70`, ripples `3.2 Hz`, wet
  albedo `×0.78` (all colors lose saturation further toward slate).

### Shadows and occlusion

- Shadow map `2048²`, distance `128` blocks, bias `0.0008`, normal offset `0.06`; PCF `10` taps
  softness `1.0`, penumbra exponent `1.15`; shadowed surfaces fall to `0.04` of day ambient (crushed
  slate, but fog still visible).
- Colored lights do **not** rainbow the scene: all block lights are desaturated toward warm
  amber-grey (`#FFB055` saturation `×0.85` for torches, spectral lights forced to amber `#D8A870`);
  lava glow is dull blood-orange `#B84A2A` at `0.55` intensity.
- SSAO `12` samples, radius `1.30`, intensity `1.15`, power `2.0`, blur `3×3`; entity AO `0.40`;
  contact darkening multiplier `0.38` — deep ground crevices.
- Voxel-less; screen-space sky visibility feeds volumetric fog scattering only.

### Foliage and weather

- Wind: slow, uneasy sway — amplitude leaves `0.050`, tall grass `0.070`, frequency `0.9 Hz`; gusts
  `0.050` every `6.0 s`; tree branches creak at `0.25 Hz` with `±0.04` blocks directional lean.
- Translucency: leaves `0.18`, grass `0.15`; transmitted tint `#5A6660` (grey-green); foliage
  saturation `×0.25`; top-face brightness `+4%`.
- Rain: heavy, long diagonal streaks (`1.4` blocks, `11°` lean), density `1.60`, wetness `0.90`,
  puddles `0.48` threshold, ripples `3.2 Hz`; splash `0.10` blocks. Storm wind `×1.5`, leaves amplitude
  `0.075`.
- Ash/rain flecks in air: `48` streaks per view volume, half-width `1.2 px`, length `0.014` screen,
  falling along `(−0.42, −0.95)` at `0.075` units/s, colour `#6F7A80` at `0.32` alpha.
- Lightning: rare sheet flash every `12 s` (window `0.22 s`), `#CFD8D2` at `0.55·lightning`, lifting
  fog by `+0.35` and rim-lighting silhouettes `×2.5`; no bolt geometry.
- Snow: desaturated blue-grey `#A8B2B8`, sparkle suppressed (`0.05`).

### Torches, emissives, and post

- Torch `#FFB055`, intensity `1.10`, radius `8` blocks (short!), flicker `±14%` at irregular `~4 Hz`
  plus slow `0.8 Hz` waver (combined `f(t) = clamp(0.72 + 0.20·sin(10.47t) + 0.08·sin(3.67t + 1.3) +
  0.10·gnoise(1.57t), 0.45, 1.10)`); lantern `#FFB055`, same radius; held light radius `10` blocks.
  Everything else (glowstone, sea lantern, soul lantern, lava) is pulled toward spectral amber or dull
  `#B84A2A`; emissive boosts tier 2 `×1.6`, tier 3 `×1.9` (never cheerful).
- **Crimson eyes**: pairs of intense `#E02A2A` eyes in cave dark / tree hollows, spaced `6–14` blocks,
  staring at the player, blink on a `6 s` cycle (open `38%` of the cycle), hot centre `#FF8A7A`,
  fog spill `#A10F1C` at `0.55` within `3.5` blocks; active only on `crimson > 0`. Rate: `1` pair per
  `24 × 16 × 24` block volume near the player; render through fog to `24` blocks.
- Bloom: `threshold 0.70`, `knee 0.30`, `intensity 0.42`, radius `5.5` taps, mips `5`, tint `#FFD0A0`,
  weights `0.6 / 0.4` at `0.012 / 0.040` screen radii; applied only to lantern, eyes and moon (not fog).
- Godrays: none by day; moon shafts suppressed to `intensity 0.08`; lantern gets an analytic halo
  `0.85·exp(-r·22) + 0.35·exp(-r·7)` and a downward cone `0.18·exp(-r·9)`.
- Tonemap: `ACES-fit`, white point `1.35`; exposure `0.95`, `+0.30 EV` caves, adaptation half-life
  `2.5 s`, min `0.60`, max `1.6` (auto-exposure deliberately limited so darkness stays dark).
- Grade: contrast `1.12` pivot `0.38`; desaturation applied to non-emissive layers with factor
  `k = mix(0.18, 0.42, 1 − monochrome)` (default `monochrome 0.80` → `k = 0.228`); emissives
  (lantern, eyes, moon) bypass desaturation. Split-tone: shadows multiply `(0.92, 1.00, 1.10)`,
  highlights `(1.03, 1.00, 0.97)`; shadow lift `0.0`.
- **Chromatic aberration**: radial `ca = (0.0035 + 0.008·dread·(0.5 + 0.5·sin(2ωt)))·|r|` (default
  `dread 0.60` → `5–10 px` separation at screen edge: R sampled inward, B outward); 0 when `dread=0`.
- **Warp**: breathing domain warp `p' = p + 0.007·warp·sin(p.yx·24 + 4ωt)·smoothstep(0.18, 0.60, |r|)`
  (`warp 0.35` default); subtle `±2–3 px` edge wobble.
- **Ghost / double vision**: at pulse peaks (`sin(3ωt) > 0.72`), mix in a `1.5%` luma ghost offset
  `(0.014, 0)` screen units at `0.30·pulse·dread`; scanline shimmer
  `×(1 + 0.025·dread·pulse·sin(pixelY·1.6 + 6ωt))`.
- **Vignette**: `1 − vignette·(0.72 + 0.10·sin(3ωt)·dread)·smoothstep(0.22, 0.92, |r·(1, 1.18)|)`,
  default `vignette 0.62` → corners at `~25–33%` of centre brightness, tinted `#05070B`.
- **Film grain**: `0.055` (default `grain_amount`), stepped at `24 fps`, signed ±, weighted
  `0.55 + 0.60·(1 − luma)` so embers stay crisp; high-pass std-dev in midtones `0.024–0.045`.
- Sharpening `0.10`; motion blur off; DOF off; letterbox bars optional (off).

### Nether and End

- Nether: fog `#1A1414` → `#060404`, density `0.095`, ambient `#2A1C18` at `0.20×`; lava
  `#B84A2A` intensity `1.1` radius `12`; soul fire forced to dim amber-grey `#C8A070`; crimson forest
  spores desaturated to ash `#6F7A80`; fog banks roll at `0.5×` Overworld speed, vignette `+0.08`.
- End: fog `#0E1018` → `#05060A`, density `0.045`, ambient `#141820` at `0.15×`; void horizon
  `#2A3038` at `8%`; no colorful nebula; enderman eyes `#C070FF` desaturated to pale `#A8A8C8` unless
  `crimson` accent overrides to `#E02A2A`; enderman stare triggers ghost pulse; dragon breath `#8A5A70`.
- Portals `#6A5A8A` at `15%`, no bloom boost.

### Hero frame and special effects

- **Hero key art** (`midnight`, moon elevation `+48°`, camera in a forest clearing at `Y = 68`,
  pitch `+2°`):
  - Dead gnarled tree silhouette at frame-right (`u ∈ [0.52, 0.88]` from left, trunk base at `v = 0.92`,
    crown to `v = 0.28` from top) in `#020304` with `#6F7A80` moon rim.
  - Pale veiled moon at `u = 0.62, v = 0.34` from top, radius `0.055` of short side.
  - Hanging lantern on a low bough at `u = 0.60, v = 0.60` from top, warm `#FFB055` halo radius `0.08`,
    the only saturated warm light; ground pool `#FFB055` at `0.18`.
  - Hollow in the trunk at `u = 0.66, v = 0.55`: two crimson eyes (`#E02A2A`) with `#A10F1C` fog spill.
  - `4` fog banks filling `v ∈ [0.52, 0.86]`, far and mid rows of leafless trunks dissolving into
    `#1A2129`; wet ground lower `22%` with `70` grass-tuft silhouettes and ash flecks.
  - Corners crushed by `0.62` vignette, radial CA `5–10 px`, film grain `0.055`.
- Preset "Foggy Morning": dawn palette, fog density `0.85`, key `#B8BEC4`, ambient `#1A232B`, vignette
  `0.50`, grain `0.040`, eyes off, lantern still lit.
- Preset "Misty Rain": rain palette, fog density `0.90`, rain density `1.6`, lightning strength `0.8`.
- Preset "Pure Desat": `monochrome = 1.0`, `crimson = 0`, `saturation 0.0` – slate-only variant.

### Look-match acceptance cues

1. Midnight frame is near-monochrome slate: mean luma `0.10–0.14`, `≥ 65%` of pixels below luma `0.12`,
   corners `≤ 0.035`, and all sky pixels outside moon/rim have saturation `≤ 0.08`.
2. Saturated pixels (HSV S `≥ 0.45`) cover `≤ 6%` of frame and only appear in two pockets: the amber
   lantern (`#FFB055`, hue 25–40°) and the crimson hollow eyes (`#E02A2A`, hue ~358°); eyes are open at
   `t = 1.5 s` in their 6 s cycle.
3. Fog rolls in ≥ 3 distinguishable horizontal banks with drifting internal structure; far trunks
   dissolve by ~40 blocks; moon disc reads luma `0.55–0.75` and neutral (`R ≈ G ≈ B`).
4. Image is visibly dirty: grain high-pass std-dev `0.024–0.045`, radial chromatic fringes `5–10 px` at
   screen edges, corners at `25–33%` of centre, and subtle warp/ghost pulses modulate edges over time.
5. No colorful lighting, pumpkins, bats, aurora or daylight cheerfulness ever appear; lantern region is
   `≥ 6×` frame median luma.

---

## 18. `spooklementary` — Spooklementary

| Field | Value |
|---|---|
| Author | SpacEagle17 |
| Lineage | Complementary Shaders edit (EminGT); horror/Halloween atmospheric rework |
| Genre | Halloween storybook horror: moody, illustrative, orange-vs-violet |
| Option surface | Complementary-style tree plus Spooklementary horror toggles (blood moon, flicker, eyes, lightning, desaturation) |
| Visual thesis | "Trick-or-treat under a blood moon." A giant blood-orange moon hangs behind a crooked violet manor on a hill; violet mist rolls between mountain ridges; jack-o'-lanterns and windows burn candle-yellow and orange; tombstones lean in silhouette; bats stitch across the moon; embers drift upward; lightning and hidden eyes keep it playful-spooky rather than grim. |

**Master defaults**: `exposure 1.05`, `contrast 1.08`, `saturation 1.08`, `vibrance 0.16`, tonemap
`ACES-fit` (white point 1.55). Recommended profile: *Blood Moon (default)*.

### Time-of-day palette

| Phase | Key tint | Sky zenith | Sky horizon | Moon/sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#C8A0E0` | `#1C1646` | `#6A4A9C` | `#FFD0A0` | `#5A4488` | `#8A70B8` | `#241E5E` | `#B89AD8` | `#4A3878` |
| Noon | `#C8C0E0` | `#4A4A8A` | `#8A78B8` | `#FFF0E0` | `#8A82B8` | `#9A8CC0` | `#3A3A86` | `#D8D0F0` | `#7A6EA8` |
| Sunset | `#FF9A60` | `#241850` | `#C05A8A` | `#FFB070` | `#7A4A88` | `#C070A0` | `#2E2668` | `#FFB890` | `#5A3A80` |
| Midnight | `#FF4B2E` | `#0D0B26` | `#3D2F6E` | `#FF4B2E` (blood moon) | `#2A2258` | `#7F6BB5` | `#1B1A52` | `#6A4C9C` | `#2A1F52` |
| Rain | `#A89AC8` | `#0E0C30` | `#342858` | `#C04A3E` | `#201A4A` | `#5A4A8A` | `#161548` | `#584488` | `#241C48` |

Key swatches: blood moon `#FF4B2E`, moon glow `#FF8A3D`, moon maria `#C42D1E`, moon inner highlight
`#FF8A3D`, pumpkin orange `#FF7A1A`, pumpkin shade `#B34A10`, candle yellow `#FFC857`, face core
`#FFF0A8`, window amber `#FFB347`, manor ink `#0A0714`, hill ink `#1B1230`, mist violet `#6A4C9C`,
graveyard mist `#7F6BB5`, ember gold `#FFCF6B`, lightning lilac `#D9D0FF`, bat ink `#05030D`.

### Atmosphere, clouds, and sky

- Sky gradient in Oklab: horizon `#3D2F6E` → mid `#22174A` → zenith `#0D0B26`, plus warm lunar scatter
  `+0.10·#FF8A3D·exp(-r·3.0)` around the moon; no blue daytime sky at blood-moon night.
- **Blood moon (hero feature)**: angular radius `9.6°` (screen `R = 0.165·moon_size`), fixed at
  midnight elevation `+26°`.
  - Disc radial colour `mix_oklab(#FF8A3D, #FF4B2E, smoothstep(0, 0.55, r/R))` × limb darkening
    `(1 − 0.30·smoothstep(0.55, 1.0, r/R))`.
  - Maria: 4-octave fBm blotches covering `≥ 18%` of disc (`#C42D1E` blend `0.62`) with banding term
    `0.25·sin(18·x/R + 1)`; `7` fixed craters (radii `0.06–0.17 R`) with `#FF8A3D` upper-left rims at
    `0.25` and floors `×0.88`.
  - Halo: `0.55·#FF8A3D·exp(-max(0, r − R)·5/R)·moon_glow` + `0.22·#FF8A3D·exp(-r·3.2)` reaching `≈ 3R`
    (`45%` of frame width of glow at `moon_glow 1.0`), bloom-enabled.
  - One thin violet mist band (`#6A4C9C`, `0.35` alpha) drifts across the disc, moon stays `≥ 80%`
    visible.
- Violet mist clouds: two `2.5D` fBm layers above `+4°` elevation — layer 1 coverage `0.45`, altitude
  `200` blocks, opacity `0.85`, wavelength `160` blocks, drifting `0.10` blocks/s with `±0.35` screen
  oscillation; layer 2 thinner (coverage `0.30`, opacity `0.35`, altitude `260`, opposite drift); color
  `mix(#3D2F6E, #6A4C9C, elevation)` with `#FFB347` moon-edge lighting at `0.55` within `2R`.
- Stars: sparse `260`, dim (`0.40` brightness), dusty violet-white `#C8C0F0`, mostly hidden behind
  mist; no Milky Way.
- Sun/moon at other phases: blood moon persists at night; daytime sun is a dim lilac-veiled disc
  (`0.60×` brightness, heavy purple haze, ambient desaturated `0.35`); dawn/sunset are magenta-violet
  with `#FFB890` cloud rims.
- Noon is "eerie overcast": key `#C8C0E0` at `0.75×`, sky `#4A4A8A → #8A78B8`, ambient `0.8×`,
  violet fog density `0.030`; never a cheerful blue-sky day.

### Water

- Dark violet mirror lake: body `#1B1A52`, SSR strength `0.78`, steps `24`, roughness `0.05`, sky
  reflection tinted `#2A2266`; reflection carries the blood-moon orange column (`#FF7A3A` at `0.80`
  weight) and violet mist.
- Absorption extinction `(0.46, 0.30, 0.22) /block` (blue-violet retaining); Fresnel `F0 0.02`,
  reflectance clamp `0.92`; waves amplitude `0.16` blocks, wavelength `5.5`, speed `0.70`, octaves `3`.
- Moon path: vertical wavy orange-gold column beneath the moon, width `0.04 + 0.08·distance`, stripes
  `pow(max(0, sin(120v + 12·sin(22u) + 8ωt)), 6)` in `#FF8A3D` at intensity `0.75`.
- Foam pale violet `#B8A8E0`, threshold `0.78`, intensity `0.40`; caustics `0.22`, tile `4.0`,
  speed `0.42` tinted `#FFB070` near pumpkins.
- Underwater: fog `#171448`, density `0.095`, wobble `0.045`, warm embers float in the water
  (`12` motes, `#FFCF6B`).
- Rain: wetness `0.80`, puddle threshold `0.58`, puddle reflectivity `0.80`, ripples `2.8 Hz`, puddles
  mirror the orange moon; wet albedo `×0.84`.

### Shadows and occlusion

- Shadow map `2048²`, distance `144` blocks, bias `0.0007`, normal offset `0.05`; PCF `10` taps
  softness `1.0`, penumbra exponent `1.05`; shadows tinted violet `#1B1230` ambient floor (daylight
  shadows never black).
- Moonlight key `#FF4B2E` at `0.85` intensity with cool violet sky fill `#6A4C9C` at `0.35` (shadow
  sides stay clearly violet, silhouette readable); far ridges get aerial violet fog blend.
- Colored block lights: torches `#FFB347`, pumpkin light `#FF7A1A` (radius `10`, flicker `±14%` at
  `~9 Hz`), jack-o'-lantern face emission `#FFC857`, candle `#FFD27A`, soul lantern cool violet-cyan
  `#9A8CFF` (radius `11`) — only orange and violet hues exist; greens/cyans suppressed.
- SSAO `10` samples, radius `1.20`, intensity `0.95`, power `1.8`, blur `3×3`; entity AO `0.30`;
  contact multiplier `0.45`.
- Volumetric fog: 16-step half-res march, density `0.026 /block`, violet `#7F6BB5`, height falloff
  half-life `24` blocks, scattering `g 0.55`; all light sources produce soft colored halos in fog
  (pumpkin/local light halos radius `8` blocks, moon shafts subtle `0.20`).

### Foliage and weather

- Wind: gentle Halloween night breeze — leaves amplitude `0.040`, tall grass `0.055`, frequency
  `1.0 Hz`, gust `0.035` every `7 s`; hanging vines/branches sway `0.045`.
- Translucency: leaves `0.28`, grass `0.24`; transmitted tint desaturated `#8A9A78`; foliage saturation
  `×0.70` (muted violet-grey greens), top-face brightness `+6%`.
- Autumn floor: leaf litter colors remapped toward rust/violet `#8A4A3A` / `#5A3A6A`; pumpkins on
  grass emit local warm pools.
- **Embers**: `36` motes per view volume, rising `0.36` blocks/s from pumpkins, windows and ground
  cracks, sway `±0.04`, twinkle `0.5 + 0.5·sin(8ωt + 3φ)`, size `0.004–0.008` screen units, colour
  `#FFCF6B`, alpha `0.75·embers`, additive halo `exp(-d·60)·0.4`; one rise per `14 s` loop.
- **Bats**: `bat_count 9` (range `0–24`), wingspan `0.056–0.100` screen units (≈ `1.1–2.0` blocks
  silhouettes against the moon), speed `2.2` blocks/s across the moon, flap `13.46 rad/s`
  (30 cycles / 14 s), sinusoidal path amplitude `±2.8` blocks vertical, at least `3` overlap the moon
  disc in the hero frame.
- Rain: wetness `0.80`, density `1.15`, streaks `0.9` blocks; rain clouds tint `#584488`; puddles
  reflect moon glow; lightning `#D9D0FF` flash at `0.70` strength.
- **Lightning**: event every `14 s` (flash window `0.20 s`, envelope `exp(-Δ·16)`), sky and ridges
  lift `+0.45·#D9D0FF·lightning`, jagged bolt at `u ≈ 0.54` in hero frame: `14` segments across
  `v ∈ [0.04, 0.48]`, lateral jag `±0.025`, core half-width `0.0035`, glow half-width `0.018` at
  `0.35`, visible only while flashing.
- Snow: moonlit lavender `#D8D0F0` with ember-gold sparkle `0.10`; fog `#5A4A8A`.

### Torches, emissives, and post

- Torch `#FFB347`, intensity `1.20`, radius `13`, flicker `±8%` at `8 Hz`; lantern `#FFC857`, `1.20`,
  radius `13`; jack-o'-lantern `#FF7A1A` light (`1.25`, radius `10`) with face emission `#FFC857`
  flicker `0.86 + 0.14·sin(8.976t + phase)`; glowstone `#FFD27A` (`1.10`, radius `15`); sea lantern
  `#9A8CFF` (`1.10`, radius `12`); lava `#FF7A2A` (`1.9`, radius `20`).
- Emissive boost: tier 2 `×2.5`, tier 3 `×3.4`; windows `#FFB347` emit `×2.2` with per-window flicker
  (`20` cycles / 14 s, hash phase); smoke wisps from chimneys `alpha 0.25`; pumpkin ground pools
  `#FFB347` at `0.26·lantern_glow` elongated `1.4 : 0.7`.
- **Bloom**: `threshold 0.55`, `knee 0.30`, `intensity 0.30` (`0.55·bloom`, default bloom `0.55`),
  radius `7.5` taps across `6` mips, weights `0.42 / 0.34 / 0.24` at `0.014 / 0.045 / 0.110` screen
  radii, tint `#FFD8B0`; emissive mask excludes fog so violet mist stays deep.
- Godrays: moon shafts `intensity 0.20`, `16` samples, decay `0.95`, tint `#FF8A3D`; pumpkin/window
  halos analytic `exp(-r·20)·0.55 + exp(-r·7)·0.28` per lantern.
- Tonemap: `ACES-fit`, white point `1.55`; exposure `1.05`, `+0.35 EV` night; adaptation half-life
  `2.2 s`, min `0.70`, max `2.2`; lightning auto-exposure pull-down `−0.25 EV`.
- Grade: contrast `1.08` pivot `0.44`; saturation `1.08`; vibrance `0.16`; **selective desaturation**
  `k = 1 − 0.30·desaturation` (default `desaturation 0.25` → `0.925`) toward luma, excluding emissives
  (moon disc, faces, windows, embers, eyes) by `(1 − 0.85·e)`; split-tone: shadows multiply
  `mix(1, (0.86, 0.82, 1.12), 1 − luma)` (violet), highlights multiply
  `mix(1, (1.08, 0.98, 0.86), smoothstep(0.55, 1.0, luma))` (warm); shadow tint `#1B1230` at `6%`.
- Effects: vignette `0.32` tinted 40% `#1B1230`; edge chromatic aberration `off = 0.0022·|r|²`
  (`≤ 2 px` at edges, R inward, B outward); sharpening `0.12`; **film grain** `0.022` at `24 fps`
  weighted `0.6 + 0.4·(1 − luma)`; motion blur off; DOF optional `0.15`.

### Nether and End

- Nether: fog `#4A1A3A` → `#180820`, density `0.065`, ambient `#5A2A4A` at `0.55×`; lava `#FF7A2A`
  intensity `2.0`, radius `20`; pumpkin-orange pools persist; soul fire recolored lavender `#9A8CFF`
  and emits violet pools; heat distortion `0.0025`; vignette `0.36`.
- End: fog `#141038` → `#070518`, density `0.024`, ambient `#3A2E68`; void horizon `#7A5AB8` at `22%`;
  End sky `#1A1648` with heavy violet mist and a **second blood moon** at `0.8×` size; enderman eyes
  `#C070FF` ×`2.4`; dragon breath `#C05AE0` ×`2.8`; `12` bats added to the End sky.
- Portals `#A06CFF` at `24%`, violet bloom boost.

### Hero frame and special effects

- **Hero key art** (`midnight`, blood moon at elevation `+26°`, camera on a low ridge at `Y = 74`,
  pitch `+3°`, yaw so the moon sits at frame-left):
  - Blood moon disc centred at `(u = 0.43, v = 0.30)` from top-left, radius `0.165` of short side
    (diameter `33%` of frame height), halo spanning `u ∈ [0.05, 0.80]`.
  - Crooked manor silhouette on right hill: main hall `u ∈ [0.64, 0.73]` in frame fractions, top of
    spire at `v ≈ 0.24` from top; `5` amber windows (`#FFB347`, `0.016 × 0.024` short-side units);
    attic window holds two pale eyes (`#D9D0FF`) visible during `fract(t/7) ∈ [0.10, 0.42]`.
  - `7` tombstones across the foreground `v ∈ [0.66, 0.86]` (from top), `2` tilted ±`0.12 rad`, with
    violet `#7F6BB5` left rims.
  - Three jack-o'-lanterns on lower-left ledge: centres `(u, v)` from top-left `(0.21, 0.855)` r `0.075`,
    `(0.32, 0.905)` r `0.060`, `(0.17, 0.915)` r `0.050`; ribbed `#FF7A1A` bodies, candle-yellow
    `#FFC857`/`#FFF0A8` carved faces, orange halos, ground pools.
  - `9` bats crossing the sky, `≥ 3` overlapping the moon disc; `36` embers rising; dead branch frame
    in top-left and top-right corners; `4` violet mountain ridges with mist between layers; hidden
    pale-violet graveyard eyes at `(0.61, 0.65)` from top.
- Preset "Foggy Mountain": moon_size `1.2`, fog_layers `1.0`, bloom `0.45`, desaturation `0.40`.
- Preset "Dark Hallway": indoor fog density `0.050`, moon hidden, window/false-light eyes only,
  saturation `0.85`, grain `0.035`.
- Preset "Lightning Night": lightning `1.0`, rain `1.0`, fog `+0.20`, bats `12`, embers `0.4`.

### Look-match acceptance cues

1. Midnight hero frame is an orange-vs-violet composition: mean luma `0.15–0.19`, chromatic pixels split
   between warm hues `8–40°` (blood moon, pumpkins, windows, embers) and violet `245–285°` (mist, hills)
   with `≥ 65%` combined, green/cyan `< 3%` and no monochrome slate domination.
2. Blood moon is huge (`radius 0.165 ± 0.012` of short side), warm orange-red (`#FF4B2E` core,
   `#C42D1E` maria on `≥ 18%` of disc), with a fat `#FF8A3D` halo reaching `~3R` and a mist band
   crossing it.
3. `≥ 5` amber manor windows, `3` glowing carved pumpkins (face cores luma `≥ 0.85`, hue 38–52°), and
   `3+` bat silhouettes overlap the moon; with `bat_count = 0` those blobs vanish.
4. Foreground graveyard/manor silhouettes are `#0A0714 → #1B1230` with `#7F6BB5` violet rim light; mist
   bands show horizontal waves in `#6A4C9C → #7F6BB5`; grain high-pass std-dev `0.008–0.020`, vignette
   corners `~65–74%` of centre, edge CA `≤ 2 px`.
5. Once per `14 s` loop (`t ≈ 10.05 s`) a lilac `#D9D0FF` lightning flash lifts frame mean luma by
   `≥ 0.06` and reveals a jagged bolt near `u ≈ 0.54`; at `t = 1.5 s` the frame is flash-free.

---

## Cross-pack delta matrix (quick tuning reference)

| Parameter | Kappa | Nostalgia | AstraLex | Rethinking Voxels | Insanity | Spooklementary |
|---|---|---|---|---|---|---|
| Anchor time phase | Sunset | Sunset | Midnight | Noon | Midnight | Midnight (blood moon) |
| Exposure (day) | 1.08 | 1.12 | 1.10 | 1.04 | 0.95 | 1.05 |
| Contrast / pivot | 1.06 / 0.45 | 1.08 / 0.48 | 1.05 / 0.45 | 1.04 / 0.46 | 1.12 / 0.38 | 1.08 / 0.44 |
| Saturation / Vibrance | 1.08 / 0.12 | 1.14 / 0.22 | 1.16 / 0.20 | 1.04 / 0.06 | 0.23 / 0.00 | 1.08 / 0.16 |
| Tonemap (white point) | ACES-fit (1.60) | filmic-soft (2.10) | ACES-fit (1.80) | ACES-fit (1.45) | ACES-fit (1.35) | ACES-fit (1.55) |
| Mean luma (anchor frame) | 0.40–0.46 | 0.42–0.48 | 0.14–0.20 | 0.52–0.58 | 0.10–0.14 | 0.15–0.19 |
| Bloom thr / int / radius (taps) | 0.72 / 0.30 / 6.5 | 0.62 / 0.55 / 8.0 | 0.55 / 0.36 / 7.0 | 0.78 / 0.24 / 4.5 | 0.70 / 0.42 / 5.5 | 0.55 / 0.30 / 7.5 |
| Bloom tint | `#FFE8C8` | `#FFDCA0` | `#FFE0F4` | `#FFF8EC` | `#FFD0A0` | `#FFD8B0` |
| Godrays / shafts intensity | 0.85 (28 steps) | 0.70 (12 wedges) | 0.30 day / 0.15 night | 0.34 per colored emitter | 0.08 moon / halo only | 0.20 moon + halos |
| AO radius / intensity | 1.30 / 0.90 | 1.00 / 0.80 | 1.20 / 0.85 | 1 voxel (0.85 AO) | 1.30 / 1.15 | 1.20 / 0.95 |
| Shadow softness / distance | 0.75 / 256 (4 cascades) | 0.85 / 160 | 0.85 / 128 | 0.06 (colored) / 144 | 1.00 / 128 | 1.00 / 144 |
| Colored lighting | Off (colored glass only) | Off | On (optional) | **Hero**: cyan `#43DCFF` + amber `#FF9D3D`, sharp | Spectral forced amber-grey; crimson eyes only | Orange `#FF7A1A`/`#FFB347` + violet `#9A8CFF` |
| Cloud model | 3D volumetric cumulus + cirrus | 2D block-quantized planars | 2.5D violet fBm wisps | 3 box clusters + cirrus veil | Low dense fog-sheet 3D cumulus | Violet layered 2.5D mist |
| Cloud coverage / altitude | 0.52 / 420–1450 | 0.42+0.28 / 192+240 | 0.34 / 260 | 0.38 / 220 | 0.62 / 96–150 | 0.45+0.30 / 200+260 |
| Cloud speed (blocks/s) | 1.40 | 0.80 | 0.70 | 0.42 | 0.72 | 0.10 |
| Water SSR strength | 0.85 | mirror (no SSR) | 0.82 | 0.80 | 0.55 | 0.78 |
| Wave amplitude (blocks) | 0.22 | 0.26 | 0.14 | 0.12 | 0.16 | 0.16 |
| Water extinction (R,G,B /block) | .42,.14,.075 | .40,.18,.09 | .44,.19,.11 | .36,.12,.075 | .55,.48,.46 | .46,.30,.22 |
| Foliage wind amplitude | 0.045 | 0.075 | 0.055 | 0.035 | 0.050 | 0.040 |
| Foliage translucency | 0.34 | 0.38 | 0.42 | 0.32 | 0.18 | 0.28 |
| Torch hex / intensity / radius | `#FFC27A` / 1.15 / 14 | `#FFB870` / 1.25 / 14 | `#FFB070` / 1.20 / 14 | `#FF9D3D` / 1.15 / 13 | `#FFB055` / 1.10 / 8 | `#FFB347` / 1.20 / 13 |
| Emissive tier-2 / tier-3 boost | ×2.4 / ×3.4 | ×2.6 / ×3.6 | ×2.8 / ×3.8 | ×2.6 / ×3.4 | ×1.6 / ×1.9 | ×2.5 / ×3.4 |
| Rain wetness / fog density mult | 0.70 / ×1.35 | 0.65 / ×1.30 | 0.80 / ×1.30 | 0.55 / ×1.30 | 0.90 / ×1.60 | 0.80 / ×1.35 |
| Vignette / CA px / Sharpening | 0.14 / 0.00 / 0.18 | 0.30 / 0.00 / 0.10 | 0.16 / 0.00 / 0.12 | ≤ 0.04 / 0.00 / 0.15 | 0.62 / 5–10 / 0.10 | 0.32 / ≤2 / 0.12 |
| Film grain | 0.000 | 0.028 | 0.000 | 0.000 | 0.055 | 0.022 |
| Nether fog hex | `#8A2614` | `#C4502A` | `#5A2A9A` | `#4A2018` | `#1A1414` | `#4A1A3A` |
| End fog hex | `#101A30` | `#6E5AA0` | `#140C3A` | `#141430` | `#0E1018` | `#141038` |
| Signature special effect | 3D cumulus + cloud shadows + long godrays | Square sun + block clouds + heavy bloom/grain | Ringed planet + 3 aurora ribbons + shooting stars + petals | Colored flood-fill block light with sharp voxel colored shadows + 6 shafts | Breathing warp + ghost pulse + radial CA + crimson eyes + single lantern | Giant blood moon + crooked manor + jack-o'-lanterns + bats + embers + bolt |

### Shared implementation guardrails for all six

- Apply exposure before bloom threshold comparison; grade (contrast → vibrance → saturation → split-tone)
  after tonemap in a perceptual space. Keep sky radiance HDR `≥ 1.0`; never tonemap sky separately from
  terrain except across the pack's documented horizon haze.
- Clamp negative incoming light to `0.0` after each indirect or colored-bounce term; clamp fireflies
  and specular glints to `8.0` before bloom so SSR and water speckles do not smear.
- Convert all sRGB hex swatches to linear before multiplying by intensities; convert back only after
  tonemap. Keep all tints numeric and deterministic.
- **Colored lighting belongs to Rethinking Voxels and Spooklementary only**: in Rethinking Voxels cyan
  and amber lights must stay saturated and cast sharp hue-tinted shadows; in Spooklementary block
  lights must stay within orange (`#FF7A1A`–`#FFD27A`) and violet (`#9A8CFF`). Kappa, Nostalgia and
  AstraLex must not emit point-light pools; Insanity must desaturate all block lights except the amber
  lantern and crimson eyes.
- Rain strength must monotonically lerp wetness, puddle fill, cloud cover (+25%), fog density (×1.30–1.60)
  and key-light reduction (×0.55–0.80) consistently within each pack.
- Loop timing: Kappa weather/cloud drift, Nostalgia 24 s water/grain loop, AstraLex 24 s aurora/star/petal
  loop with 6 s shooting star, Rethinking Voxels 16 s emitter/cloud loop, Insanity 12 s fog/flicker/
  lightning loop with 6 s eye blink, Spooklementary 14 s loop with 7 s eye blink and lightning window
  `τ ∈ [10.0, 10.20]`. Golden-image diffs must compare `t = 0` and `t = P` (grain excluded) for seam closure.
- Each pack's five time-phase palettes are anchor targets for automated screenshot diffing: compare
  zenith/horizon at fixed pitch `+12°`, sun azimuth `0°`, rain `0`, and match mean RGB within `ΔE76 ≤ 8`.