# Iconic Shader Visual Specs — Batch 2 (7–12)

Clean-room numeric look specifications for six iconic Minecraft shaderpacks. Every value below is an independent visual/mathematical parameter derived from public descriptions, screenshot observation, and general rendering theory. No shader source code, GLSL, or option files were copied. Values are sRGB hex for colors unless a linear-light scalar is stated; angles in degrees; distances in blocks; speeds in blocks/second unless noted.

**Conventions used by every pack in this batch**

- **Time phases**: `dawn` = sun elevation +4° to +12°; `noon` = +62°; `sunset` = sun elevation −2° (last light); `midnight` = moon at +48°; `rain` = overcast noon, rain strength 1.0, wetness 1.0, cloud cover +0.25.
- **Sky columns**: `zenith` (0° elevation), `horizon` (0°), `sun disc` (HDR peak tint at tone-mapped core), `moon disc`, `ambient fill` (sky irradiance on upward faces), `fog` (dense-air scattering color), `water body` (deep absorption tint), `cloud lit` (sun-facing), `cloud shade` (self-shadowed base).
- **Emissive tiers**: tier 1 = torch/lantern/campfire (dynamic light), tier 2 = glowstone/sea lantern/redstone lamp, tier 3 = lava, fire, end crystals, beacon core.
- **Bloom**: threshold is measured in post-exposure scene-linear luminance; kernel radius is given in half-resolution taps.
- **Tonemap family** is named by behavior, not by borrowed code: `filmic-soft`, `ACES-fit`, `Reinhard-extended`, `AgX-like-pastel`, `neutral-clamp`.

---

## 7. `seus-renewed` — SEUS Renewed

**Identity (BLUF)**: Natural, softly polished "vanilla perfected" look. A cool-neutral daylight base with emerald foliage, golden hour warmth, soft filmic roll-off, gentle bloom halos, and smooth PCF shadows. Nothing is pushed to extremes; the signature is balance and clean readability at all times of day.

**Master defaults**: `exposure 1.00`, `contrast 1.06`, `saturation 1.08`, `vibrance 0.18`, tonemap `filmic-soft` (white point 2.25). Recommended profile: *Balanced*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFD7A8` | `#33518E` | `#F4B98C` | `#FFF1D2` | `#7890BE` | `#D9A98F` | `#1F4A63` | `#FFD3B5` | `#6D6A8E` |
| Noon | `#FFF7EA` | `#2E6BC4` | `#A9D0F2` | `#FFFDF5` | `#9CBCE8` | `#B9D4EE` | `#0E4763` | `#FFFFFF` | `#9AA9C4` |
| Sunset | `#FF9D63` | `#2B3570` | `#F27E5B` | `#FFD3A0` | `#8D7BA6` | `#C9796E` | `#173A58` | `#FFB08A` | `#5A4A78` |
| Midnight | `#BFD4FF` | `#050A1B` | `#12203F` | `#DCE8FF` (moon) | `#2C3D66` | `#0E1A32` | `#061426` | `#A9BBDB` | `#1C2748` |
| Rain | `#DCE4EE` | `#53647A` | `#9BA9B8` | `#F2F5F8` | `#8796A8` | `#8D9BAA` | `#1A3B49` | `#CBD3DC` | `#586575` |

### Atmosphere, clouds, and sky

- Analytic scattering with mild Mie forward lobe: `mie g = 0.72`, `mie strength = 0.35`, `rayleigh scale height = 8.0 km`, `horizon haze = 0.22`.
- Sun disc angular radius `0.62°`, corona halo radius `9°`, halo falloff exponent `3.0`, halo strength `0.45`.
- Night sky: `2,200` procedural stars with magnitude distribution `dN/dm ∝ 10^(0.45m)`, twinkle amplitude `0.12` at `1.7 Hz` per-star phase, Milky Way band width `18°`, band brightness `0.08` relative to moon.
- Clouds: two-layer procedural 2D cloud sheet, `coverage = 0.42`, `altitude = 300`, `scale = 1.0`, `wind speed = 0.80`, `wind yaw = 18°`, coverage octaves `4`, edge softness `0.18`, self-shadow strength `0.55`, silver lining `0.30`, horizon blend width `6°`.
- Cloud drift wraps every `4096` blocks; far clouds fade to horizon fog over `35°` elevation.

### Water

- Screen-space reflections enabled: `ssr strength 0.78`, `steps 28`, `step scale 1.35`, `thickness 0.45`, roughness blur `1.2` px, fallback sky reflection probe.
- Refraction: `IOR 1.333`, `refraction offset 0.035`, depth-based absorption with `extinction = (0.42, 0.16, 0.085) /block`, red absorbs fastest.
- Fresnel Schlick `F0 = 0.02`, grazing clamp `0.92`.
- Surface waves: Gerstner-octave normal map, `amplitude 0.35` blocks, `wavelength 6.5` blocks, `speed 0.9`, `octaves 3`, roughness `0.06`; rain raises capillary roughness to `0.14`.
- Caustics projected on shallow floors: strength `0.22`, tile `5.0` blocks, speed `0.45`.

### Shadows and ambient occlusion

- Shadow map: cascaded `2048²`, `2` splits at `36 / 96` blocks, bias `0.0006`, normal offset `0.04`.
- Filtering: rotated Poisson PCF, `16` taps, `softness 0.85`, penumbra growth with distance exponent `1.15`.
- Colored shadow tint from stained glass: `transmit 0.70`, `saturation 0.90`.
- SSAO: hemisphere kernel, `12` samples, `radius 1.20`, `intensity 0.85`, `power 1.7`, bilateral depth blur `3×3`; snow/leaves darken limit `0.55`.
- Contact shadow strip near foot of walls: strength `0.25`, width `0.5`.

### Foliage and weather

- Vertex wind: `amplitude 0.045`, `frequency 1.3 Hz`, `gust amplitude 0.03`, `gust period 6.5 s`, `bias 0.55` upward; `amplitude 0.02` on tall grass, `0.055` on leaves.
- Translucency: leaves `0.32` of sun color, grass `0.28`, backlight tint `#B7E36B`.
- Foliage albedo boost on top faces `+8%`, green channel weighted `1.06`.
- Rain wetness: `0.70` on stone, `0.45` on wood, `0.15` foliage; roughness reduction `×0.55`; puddle mask threshold `0.62`, ripple frequency `2.4 Hz`, ripple radius `0.35`.
- Snow: sparkle specular threshold `0.995`, strength `0.10`.

### Torch, emissives, and held items

- Torch dynamic light: `#FFB266`, intensity `1.15`, radius `14`, flicker `±5%` at `8 Hz` noise.
- Lantern `#FFC173`, `1.20`, radius `13`; campfire `#FF9A4D`, `1.30`, radius `15`; soul torch `#7FD4FF`, `0.95`, radius `11`.
- Emissive boost: tier 2 `×2.4`; tier 3 `×3.2` with bloom bias `+0.25`.
- Held item lighting mirrors world sun/moon plus `0.12` fill; hand sway mirror of player motion.

### Post-processing and grading

- Bloom: `threshold 0.72`, `knee 0.35`, `intensity 0.18`, `radius 6.5` taps, mip chain `6`, tint `#FFF4E6`, anamorphic stretch `1.0`.
- Godrays: screen-space radial march, `intensity 0.35`, `samples 24`, `density 0.80`, `decay 0.97`, `exposure 0.25`, colored by sun tint, masked by sky depth.
- Tonemap: filmic soft shoulder, toe `1.9`, shoulder `0.88`, white point `2.25`.
- Exposure adaptation: `1.00` day, `+0.55 EV` night, `+0.20 EV` in caves, adaptation half-life `2.5 s` (bright→dark), `1.2 s` (dark→bright); min exposure `0.55`, max `2.4`.
- Grading: contrast `1.06` around pivot `0.42`; saturation `1.08`; vibrance `0.18` protecting skin and sky; shadows lifted with `#0B1220` at `2%`; highlights tinted `#FFF6E8` at `3%`.
- Vignette `0.12`, chromatic aberration `0.00` (off), sharpening `0.12`, motion blur `0.00` default, DOF `0.20` when enabled.

### Nether and End

- Nether: fog `#8A1F10` to `#3A0B07`, density `0.055`, start `8`, end `72`; ambient `#A34B36`; lava light `#FF7A2E`, intensity `1.8`, radius `20`; sky replaced by dark ceiling haze `#24090A`; heat shimmer amplitude `0.0025` near lava.
- End: fog `#141026` to `#1D1838`, density `0.022`; ambient `#4B3D7A`; void horizon glow `#7A5BC7` at `12%`; no clouds; stars denser ×1.4 and static; Enderman eyes `#B45CFF` boosted `×2.0`; dragon breath `#C95BFF` emissive `×2.6`.

### Special effects

- Underwater: fog `#1C4A66`, density `0.08`, overlay tint `#2C6C85` at `18%`, refraction wobble `0.03`, godrays noise `0.35`.
- Blindness/nausea: darkness vignette radius `0.55`, desaturation to `0.25`.
- Portal overlay: swirl tint `#8A5CFF` at `22%`, edge distortion `0.008`.
- Weather particles: rain streak length `0.65`, splash decal `0.25` s, snow flake size `0.08`.

### Look-match acceptance cues

1. Noon sky is clean cerulean with near-white clouds, not cyan or turquoise.
2. Golden hour produces peach horizon and lavender shadows rather than orange-red flame tones.
3. Water reads deep teal-blue, with visible mirrored cliffs and soft refraction of sand.
4. Bloom is a subtle warm veil; only sun, lava, and sea lanterns clip visibly.

---

## 8. `seus-ptgi` — SEUS PTGI

**Identity (BLUF)**: Path-traced global illumination flagship. The look is defined by physically motivated light transport: multi-bounce colored indirect light, luminous emissive blocks that actually light rooms and cast colored spill, crisp solar shadows with physically thin penumbra, and restrained grading close to a neutral camera response. Signature is colored bounce light in otherwise unlit spaces.

**Master defaults**: `exposure 1.15`, `contrast 1.02`, `saturation 0.98`, `vibrance 0.04`, tonemap `ACES-fit` (white point 4.0). Recommended profile: *PTGI E12-class*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFE2C0` | `#3C5F9E` | `#F1C9A8` | `#FFF7E6` | `#8DA6CC` | `#C9B6AA` | `#1F4C64` | `#FFE3CC` | `#7A7E9A` |
| Noon | `#FFF6E8` | `#3E7FD9` | `#B9D8F5` | `#FFFFFF` | `#A9C5EC` | `#BFD6EC` | `#0F4A67` | `#FFFFFF` | `#9FB0CA` |
| Sunset | `#FFAE7C` | `#333E7C` | `#EC9276` | `#FFE0B8` | `#9C8FB4` | `#C18F88` | `#1A3E5A` | `#FFC2A2` | `#655A82` |
| Midnight | `#C7DAFF` | `#040916` | `#0F1C38` | `#E6EEFF` (moon) | `#26375E` | `#0B1528` | `#061326` | `#B4C4E0` | `#182342` |
| Rain | `#E4EAF1` | `#5B6D84` | `#A3B1BF` | `#F5F7FA` | `#8E9DB0` | `#93A1AF` | `#1C3D4B` | `#D2D9E1` | `#5F6C7C` |

### Atmosphere, clouds, and sky

- Single-scattering Rayleigh + Mie atmosphere, ozone absorption chappuis `0.012`, `mie g = 0.76`, `mie strength = 0.28`, sun angular radius `0.53°`.
- Multiple-scattering approximation order `3` for sky irradiance; night sky irradiance from moon `#BFD4FF` at `0.07` of daytime scale.
- Stars: `1,800` point sources, radiance power-law slope `1.6`, no twinkle; faint zodiacal band `0.015`.
- Clouds: physically inspired thin slab, `coverage 0.38`, `altitude = 1200`, `thickness = 180`, `density 0.45`, single-scattering with 4-step self-shadow, `wind 0.55`, forward-scatter lobe `g = 0.80`, silver lining `0.50`, powder term `0.25`.
- Accumulation: temporal history blend `0.92`, spatial atrous passes `4`, firefly clamp `6.0`, reprojection depth threshold `0.04`.

### Path-traced lighting

- Bounce configuration: `diffuse GI bounces = 2`, `specular GI bounces = 2`, `sky bounces = 1`, `emissive area sampling = on`, stochastic sun sampling with `1` sample per ray.
- Rays per pixel per frame (at 1080p target): `8` direct/indirect pairs; `4` at 1440p; `2` in "Performance" tier.
- Emissive surface radiance: lava `12.0` nits-relative, glowstone `7.5`, sea lantern `6.5`, torch flame `5.0`, fire `8.0`; emissive source colors `lava #FF6A1E`, `glowstone #FFD28A`, `sea lantern #7FE8E0`, `torch #FFB05A`.
- Colored bounce: stained glass, wool, and terracotta albedo reflected at full saturation; indirect diffuse saturation boost `1.06`; GI clamp `10.0`.
- Denoise: edge-stopping sigma color `0.35`, normal `0.12`, depth `0.04`, temporal variance clamp `2.5`.

### Water

- Ray-traced screen-space reflections with depth reprojection: `steps 32`, `refinement 3`, `thickness 0.35`, `roughness 0.03`.
- Refraction `IOR 1.333`; Beer-Lambert absorption `extinction = (0.46, 0.18, 0.10) /block`; scattering coefficient `0.06`; in-scattering tint `#2A6E8E`.
- Wave field: `amplitude 0.30`, `wavelength 7.0`, `speed 0.75`, `octaves 4`, capillary roughness `0.04`.
- Underwater total internal reflection tint at grazing `#0A2C40`; surface foam at wall contact width `0.12`, brightness `0.65`.
- Volumetric light shafts through water depth: `intensity 0.30`, extinction `0.06`, samples `16`.

### Shadows and occlusion

- Solar shadow ray with disc sampling `4` points; penumbra physically derived from `0.53°` sun radius plus PCF `5×5` for stability; `softness 0.25`.
- Cascades `4` at `24 / 56 / 104 / 180` blocks, `2048²` each; normal offset bias `0.03`, constant bias `0.0003`.
- Occlusion is ray-traced: diffuse visibility rays `4/px`, max distance `3.0`, sky visibility `1` ray; no screen-space AO fallback except final denoise blend `0.25`.
- Colored shadows pass stained glass with `transmit 0.85`; light leaking reduced by ray origin bias `0.02`.

### Foliage and weather

- Wind: gentle vertex wave `amplitude 0.030`, `frequency 0.9 Hz`, gust `0.020`, period `8 s`; leaves rotate normals with wave derivative.
- Translucency: physically thin transmission `leaves 0.40`, `grass 0.32`; transmitted light uses sun tint plus GI sky term `0.15`.
- Wetness: rain increases specular `F0` by `+0.015`, roughness ×`0.6` on stone, puddle coverage `0.58` on flat top faces, ripple normal strength `0.15`.
- Snow micro-sparkle `0.06`; leaf subsurface warmth `#9BE05A` tint at `0.20`.

### Torch, emissives, and post

- Torch and lantern are not fake lights: they are emissive meshes fed into the GI sampler; a small `0.35` radius fill light remains for immediate readability.
- Emissive boost `×1.0` in scene linear (no artificial HDR multiplier beyond physical radiance).
- Bloom: threshold `1.00` scene-linear (no pre-threshold bias), knee `0.5`, `intensity 0.06`, radius `5.0` taps, mip chain `6`, tint neutral `#FFFFFF`.
- Godrays: ray-marched volumetric sun scattering, `intensity 0.12`, `samples 12`, `density 0.55`, `g = 0.78`, `decay 0.95`.
- Tonemap: ACES-fit matrix path, toe `2.2`, shoulder `0.88`, white point `4.0`; exposure `1.15` day, `+0.35 EV` night, `+0.50 EV` caves; adaptation halves in `3.0 s` / `1.5 s`; min `0.50`, max `3.0`.
- Grading: contrast `1.02` pivot `0.40`; saturation `0.98`; vibrance `0.04`; shadow tint `#060A12` at `1%`; highlight tint `#FFF8EE` at `2%`.
- Effects: vignette `0.06`, chromatic aberration `0.00`, sharpening `0.06`, grain `0.000` (denoiser only), motion blur off, DOF off by default (optional `0.15`).

### Nether and End

- Nether: no sky light; ambient bounce `#7A3A28` at `0.15`; lava GI dominates — emissive `12.0`, bounce color `#FF5A14`, gold/quartz blocks pick up strong orange spill. Fog `#2A0C08` to `#5C1C10`, density `0.045`, scatter `0.6`.
- End: sky light `#3B2F66` at `0.22`; void black `#03030A`; fog `#0B0B1E` to `#15132C`, density `0.018`; end stone ambient `#8C86B0`; ender crystal `#FF7BE0` emissive `9.0` with magenta bounce; dragon breath `#D06BFF`.
- Nether portal emits `#7A4DFF` at `6.5`, casting violet local GI.

### Special effects

- Underwater: fog `#16425E`, density `0.07`, absorption Beer-Lambert, refraction `0.04`, godrays `0.30`.
- Portal distortion `0.006`; nausea desaturation `0.35`; frost vignette `#CFE8FF` at `15%`.
- Rain droplet lens on camera: `0.00` (disabled); wet-surface specular only.
- Handheld light (torch in offhand) adds ray-traced point source `1.0` at `0.9` intensity.

### Look-match acceptance cues

1. A glowstone room lights adjacent walls with visibly warm indirect bounce, and colored wool casts colored bounce.
2. Sun shadows have tight, physically thin penumbras; dark rooms are dark until light bounces into them.
3. Overall image is neutral and slightly flat compared to stylized packs; no strong bloom or vignette.
4. Water reflections are razor-sharp and refraction/absorption feels physically deep.

---

## 9. `chocapic13` — Chocapic13

**Identity (BLUF)**: Punchy, saturated, high-contrast "classic HD shader" energy. Deep cobalt skies, brilliant turquoise water, strong golden godrays, bold bloom, crisp dark shadows, and lively emerald foliage. Signature is immediate visual pop and strong readability at medium/high presets.

**Master defaults**: `exposure 0.95`, `contrast 1.14`, `saturation 1.16`, `vibrance 0.25`, tonemap `Reinhard-extended` with filmic shoulder (white point 1.85). Recommended profile: *High (v6/v9 lineage)*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFC98A` | `#1F4AA0` | `#FFA76E` | `#FFE9C4` | `#7D93C8` | `#E39E7A` | `#0F5F86` | `#FFC49B` | `#585A94` |
| Noon | `#FFF3DC` | `#1558C8` | `#8EC8FF` | `#FFFDF0` | `#8CB8F2` | `#9DC8EF` | `#0B6C95` | `#FFFFFF` | `#8CA2CC` |
| Sunset | `#FF8348` | `#223080` | `#FF6A4A` | `#FFC27A` | `#8B6FA8` | `#D6675B` | `#0C4A74` | `#FF9A6E` | `#4B3D7C` |
| Midnight | `#B4CCFF` | `#02061A` | `#0A1840` | `#D4E4FF` (moon) | `#22386A` | `#081428` | `#03101F` | `#9FB6E0` | `#111E44` |
| Rain | `#D6E0EC` | `#3F566F` | `#8398AC` | `#EEF3F7` | `#7C90A6` | `#7C8FA2` | `#0D3A4C` | `#BFCBD8` | `#4A5A6C` |

### Atmosphere, clouds, and sky

- Preetham-style analytic sky with stylized saturation curve: `sky saturation 1.18`, `zenith darkening 1.15`, `horizon boost 1.10`, `mie g = 0.80`, `mie strength 0.45`, `turbidity 3.2`.
- Sun disc radius `0.85°` with 6-point stylized star flare, flare rays `4`, flare intensity `0.35`, corona radius `12°`, halo exponent `2.6`, halo strength `0.75`.
- Night: stars `2,600`, brightness boost `1.4×`, twinkle `0.20` at `2.2 Hz`, crisp square-ish pixels scaled to 1.5 px for style consistency.
- Clouds: stylized procedural 2D clouds, `coverage 0.48`, `altitude 220`, `scale 1.35`, `wind speed 1.20`, wind yaw `32°`, edge erosion `0.55`, density `1.0`, self-shadow `0.68`, silver lining `0.42`, puff contrast `1.25`.
- Cloud lighting uses `pow(NdotL, 0.7)` fade, bottom shade tinted `#5A5F92`.

### Water

- SSR `strength 0.88`, `steps 24`, `step scale 1.6`, `thickness 0.55`, reflection roughness `0.04`, sky fallback saturate `×1.10`.
- Refraction `IOR 1.34`, offset `0.045`, depth tint blend `0.55`, absorption `extinction = (0.50, 0.17, 0.08) /block`.
- Fresnel `F0 = 0.025`, reflectance clamp `0.95`; water body saturation `1.20`, brightness `1.08`.
- Waves: `amplitude 0.28`, `wavelength 5.5`, `speed 1.10`, `octaves 3`, roughness `0.07`; rain roughness `0.16`, ripple strength `1.15`.
- Foam at shoreline and waterfalls: threshold `0.70`, intensity `0.80`, noise scale `4.0`, animated speed `1.3`.
- Caustics: strength `0.35`, tile `4.2`, speed `0.55`, sharpness exponent `1.5`.

### Shadows and occlusion

- Shadow map `2048²`, cascades `3` at `32 / 72 / 128` blocks, bias `0.0008`, normal offset `0.05`.
- PCF `12` taps Poisson disc, `softness 0.95`, distance penumbra exponent `1.05`; shadow darkest floor `0.08` (crisp contrast), colored glass transmit `0.80`.
- SSAO `10` samples, `radius 1.05`, `intensity 1.05`, `power 2.0`, `blur 3×3`; darken multiplier `0.42` (stronger than SEUS).
- Entity/player contact AO `0.35`.

### Foliage and weather

- Wind: `amplitude 0.055`, `frequency 1.6 Hz`, `gust amplitude 0.040`, `gust period 5.5 s`, `bias 0.60`; tall grass `0.070`, leaves `0.060`, vines `0.045`.
- Translucency `leaves 0.38`, `grass 0.34`, transmitted tint `#A6F05A`; saturation of foliage `×1.12`; top-face brightness `+12%`.
- Rain wetness `0.80`, puddle threshold `0.58`, puddle reflectivity `0.85`, roughness reduction `×0.45`, ripples `3.0 Hz`; wet surfaces darken albedo `×0.82`.
- Snow sparkle `0.16`; rain splash particles length `0.80`, density `1.25`.

### Torch, emissives, and post

- Torch light `#FF9E4A`, intensity `1.35`, radius `15`, flicker `±7%` at `9 Hz`; lantern `#FFB45C`, `1.35`, radius `14`; soul lantern `#6FD0FF`, `1.10`, radius `12`.
- Emissive boost: tier 2 `×3.0`; tier 3 `×4.0`; bloom bias `+0.30`; fire animated emissive jitter `±12%`.
- Bloom: `threshold 0.62`, `knee 0.30`, `intensity 0.28`, radius `5.0` taps, mip chain `5`, tint `#FFE9D2`, anamorphic stretch `1.25`, subtle streak `0.15`.
- Godrays: radial screen-space, `intensity 0.55`, `samples 24`, `density 0.85`, `decay 0.96`, `exposure 0.32`, `dust noise 0.20`; dappled canopy occlusion sampled at `64` steps.
- Tonemap: extended Reinhard with shoulder `0.82`, toe `2.0`, white `1.85`; exposure `0.95` day, `+0.50 EV` night, `+0.30 EV` caves, adaptation half-life `2.0 s` / `1.0 s`, min `0.55`, max `2.6`.
- Grading: contrast `1.14` pivot `0.45`; saturation `1.16` (luma coefficients R `0.2126`, G `0.7152`, B `0.0722`); vibrance `0.25`; shadow tint `#060B1C` at `4%`; highlight tint `#FFF2DC` at `5%`.
- Effects: vignette `0.22`, chromatic aberration `0.35` px edge-weighted, sharpening `0.25`, sun glare streak `0.30`, motion blur off, DOF `0.25` (optional), film grain `0.015`.

### Nether and End

- Nether: fog `#B62A12` to `#4A0C08`, density `0.065`, start `6`, end `64`; ambient `#C05A3E` at `0.9`; lava `#FF6A22`, intensity `2.2`, radius `22`; red vignette `12%`; heat distortion `0.0035`; godrays tinted `#FF7A3A`.
- End: fog `#6A3FA0` to `#2A1550`, density `0.030`; ambient `#8060C0`; void horizon `#B07CFF` at `22%`; End sky violet with turquoise nebula band `#3FD0C8` at `10%`; purple vignette `14%`; enderman eyes `#C070FF` ×`2.4`; dragon breath `#D45BFF` ×`3.0`.
- Portal `#8E5CFF` at `26%`; portal particles boosted bloom.

### Special effects

- Underwater: fog `#0F5680`, density `0.095`, overlay `#1E7AA6` at `24%`, wobble `0.045`, godrays `0.50`, saturation underwater `1.10`.
- Nausea: spiral distortion `0.012`, desaturation to `0.20`, vignette `+0.25`.
- Blindness: vignette radius `0.45`, ambient drop `0.35`.
- Desert/snow heat shimmer `0.002`; rain overlay streak `0.10`; lens flare orbs `5` along sun vector, intensity `0.22`, rainbow edge `#FFB0D0 → #A0C8FF`.

### Look-match acceptance cues

1. Noon sky is deep cobalt and water is vivid turquoise with strong mirror reflections.
2. Sun-facing clouds have bright cream edges and pronounced slate-violet undersides.
3. Godrays are clearly visible through leaf gaps; bloom halos around lava and torches are obvious.
4. Shadows are deep and contrasty; greens are lush and slightly over-saturated on purpose.

---

## 10. `photon` — Photon

**Identity (BLUF)**: Modern physically informed renderer with a soft, pastel-clean finish. Volumetric 3D clouds, Hillaire-style atmosphere, true volumetric sun shafts, colored shadows, rain wetness with puddles, and an AgX/ACES-like pastel highlight roll-off. Signature is airy, crisp, high-clarity daylight with soft shadows and subtle filmic refinement.

**Master defaults**: `exposure 1.05`, `contrast 1.04`, `saturation 1.03`, `vibrance 0.10`, tonemap `AgX-like-pastel` (white point 3.2, punchy look `0.55`). Recommended profile: *High / High+*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFDDBE` | `#3D63A8` | `#F6CDB4` | `#FFF5E4` | `#96AED6` | `#D3BFB7` | `#1D4E68` | `#FFE0CE` | `#8086A6` |
| Noon | `#FFF8EC` | `#3176D0` | `#B6D9F7` | `#FFFFFA` | `#A8C8F0` | `#C2DAF0` | `#0F4D6B` | `#FFFFFF` | `#A6B6D0` |
| Sunset | `#FFA878` | `#374282` | `#F2927C` | `#FFDDB8` | `#A295BC` | `#CC978F` | `#193F5C` | `#FFC5AC` | `#6B6088` |
| Midnight | `#C6D8FF` | `#050B1D` | `#122244` | `#E2ECFF` (moon) | `#2A3D68` | `#0D1A33` | `#061528` | `#AEC0E0` | `#1A2648` |
| Rain | `#E1E8F0` | `#5A6D86` | `#A2B4C4` | `#F2F6FA` | `#8FA2B8` | `#94A6B8` | `#1B4052` | `#CFD9E3` | `#5D6C80` |

### Atmosphere, clouds, and sky

- Hillaire-style atmosphere LUT (transmittance + multiscattering + sky-view), `rayleigh scale height 8.0 km`, `mie scale height 1.2 km`, `mie g = 0.80`, `mie strength 0.30`, `ozone absorption 0.018`; `sun angular radius 0.545°`.
- Sky-view LUT resolution `192×108`, multiscattering LUT `64×64`; irradiance from sky-view via `9`-coefficient SH (order 2).
- Night: `2,400` crisp stars, brightness `0.9`, twinkle `0.08`; Milky Way intensity `0.10`; moon disc angular radius `0.55°`, phase shading `waxing gibbous`.
- Clouds: 3D ray-marched volumetric layer, `coverage 0.40`, `base altitude 900`, `thickness 360`, `density 0.50`, `steps 24` primary / `6` shadow, `step length 14`, `light march 6` steps, `forward lobe g = 0.82`, `back lobe g = -0.25`, mixture `0.70/0.30`, powder `0.35`, `wind 1.0`, `weather map scale 1/600`.
- Cloud temporal reprojection: history `0.90`, jitter `blue-noise`; distant cloud fade into aerial perspective over `24 km` visibility.

### Water

- SSR with hierarchical depth: `strength 0.82`, steps `28`, refinement `4`, thickness `0.40`, roughness `0.035`.
- Reflection fallback: sky-view LUT + reflection capture; Fresnel `F0 0.02`, IOR `1.333`, refraction offset `0.030`.
- Absorption `extinction = (0.48, 0.17, 0.095) /block`, scattering tint `#2E7896`, scatter `0.08`.
- Waves: `amplitude 0.30`, `wavelength 6.0`, `speed 0.95`, `octaves 4`, capillary roughness `0.045`; rain capillary `0.12`.
- Shore foam: `0.55` intensity, width `0.10`, noise speed `0.8`; underwater volumetric shafts `24` steps, intensity `0.28`, color `#8FD2E8`.

### Shadows and occlusion

- Cascade shadow map: `4` cascades at `24 / 60 / 120 / 192` blocks, `4096²`, PCF `32` taps, `softness 0.60`, `penumbra exponent 1.0`; bias `0.0004`, normal offset `0.035`.
- Contact hardening via blocker-distance search `8` taps, radius `0.08`.
- Colored shadows: glass transmittance `0.85`, saturation `1.0`, shadow color LUT `16` entries, blend `0.75`.
- AO: GTAO on half-res, `16` directions, `6` steps, `radius 1.35`, `intensity 0.80`, `power 1.6`, bilateral `5×5`; horizon-based sky visibility adds `0.25` weight.
- Entity shadows allowed; shadow-casting leaves use cutout alpha with `0.5` threshold.

### Foliage and weather

- Wind field: two-octave traveling gust noise, `amplitude 0.040`, `frequency 1.1 Hz`, `gust amplitude 0.035`, `period 7 s`; cross-model phase offset `0.37 rad`.
- Translucency: leaves `0.35`, grass `0.30`, colored tint `#B2E66E`; thin-surface wrap diffuse `0.15` on leaves for softer foliage.
- Rain: wetness map `0.75` stone / `0.50` wood / `0.15` leaves, roughness ×`0.50`, puddle mask `0.60` with noise scale `0.08`, depth `0.04` blocks, ripple rings `2.6 Hz`, normal `0.16`.
- Snow: micro-sparkle `0.08`; falling snow accumulation driven by block top-face `+0.06` whiteness in rain/snow biomes.
- Foliage saturation `×1.05`, no albedo boost except subsurface.

### Torch, emissives, and post

- Torch light `#FFAA55`, intensity `1.10`, radius `14`, flicker `±4%` at `8.5 Hz`; lantern `#FFC178`, `1.15`, radius `13`; soul `#78D2FF`, `0.95`, radius `11`.
- Emissive boost: tier 2 `×2.2`; tier 3 `×2.9`; emissive surfaces contribute colored light probe spill radius `3.0`, strength `0.25`.
- Bloom: physical energy-conserving convolution, `threshold 0.85`, `knee 0.5`, `intensity 0.14`, radius `5.5` taps, mip chain `6`, tint `#FFF7F0`, lens dirt `0.05` procedural.
- Godrays: froxel volumetric lighting, `64×36×64` froxels, `intensity 0.30`, `samples 8` integrated, `g = 0.80`, extinction `0.012`, noise `0.15`, colored by sun tint, shadow-map sampled.
- Tonemap: AgX-like inset matrix `0.82` + outset, pastel roll-off, look `punchy 0.55`, white point `3.2`; exposure `1.05` day, `+0.40 EV` night, `+0.45 EV` caves, half-life `2.8 s` / `1.3 s`, min `0.50`, max `2.8`.
- Grading: contrast `1.04` pivot `0.42`; saturation `1.03`; vibrance `0.10`; split tone shadows `#0A1424` at `2%`, highlights `#FFF4E4` at `3%`; lift `+0.005`.
- Effects: vignette `0.10`; chromatic aberration `0.25` px radial; sharpening `0.15` (CAS-like); DOF `0.45` focus from depth center; motion blur `0.35` with `6` samples; film grain `0.020`; auto-exposure center-weighted with `12%` sky clip protection.

### Nether and End

- Nether: volumetric fog `#6B1418` to `#2A080B`, density `0.060`, height fog base `32`, height falloff `0.08`; ambient `#904034` at `0.70`; lava emissive `#FF6E26` `2.0` radius `20`; ash particles drifting at `0.35`; heat shimmer `0.003`; godrays tinted crimson `#FF8050` at `0.25`.
- End: sky `#0D0E22`, zenith `#070814`, horizon `#242150`; nebula `#6E58D8` at `14%`, second band `#3A9CC8` at `8%`; `1,200` stars + faint singularity ring; fog `#161634`, density `0.018`; ambient `#514E86`; crystal `#FF86E0` emissive `×2.8`; dragon breath `#C86BFF`.
- End cities get pale violet fog lift `#3A3260` below y=80; void gradient `#02030A`.

### Special effects

- Underwater: volumetric fog `#164866`, density `0.085`, absorption tint `#1E6E92`, refraction wobble `0.035`, godrays `0.35`, caustics `0.25` on floors tile `5.0` speed `0.4`.
- Rain: wet lens droplets off; screen-space rain streaks `0.08`; puddle surface rings; lightning flash `#DCE8FF` exposure `+0.9 EV` for `0.18 s` with `2` double-flash segments.
- Portal `#8A62FF` at `22%`, edge refraction `0.007`; nausea spiral `0.010` + desat `0.30`; blindness vignette radius `0.50`.
- Freeze/frost: screen-edge ice `#D6ECFF` at `18%`, blur radius `2` px in corners; pumpkin overlay tint `#FFB020` at `30%`.

### Look-match acceptance cues

1. Noon has luminous pale-blue horizon, soft pastel clouds with bright silver rims, and gentle shadows rather than crushed blacks.
2. Volumetric clouds show depth parallax and self-shadowed bases as the camera moves.
3. Colored glass projects colored light onto the ground with a slight pastel bias.
4. Rain makes stone visibly glossy with dark mirror-like puddles and cool grey-blue atmosphere.

---

## 11. `bliss` — Bliss

**Identity (BLUF)**: Dreamy, lush, saturated-fantasy realism. Warm golden daylight, deep azure skies, soft rolling haze, plush dramatic clouds, glassy reflective water, strong bloom veils, and luminous saturated foliage. Signature is soft-focus warmth and rich color harmony with high production polish.

**Master defaults**: `exposure 1.08`, `contrast 1.05`, `saturation 1.12`, `vibrance 0.24`, tonemap `filmic-soft` with warmth bias (white point 2.6). Recommended profile: *Bliss+ (default)*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFD29A` | `#2C529E` | `#F9B48C` | `#FFEECF` | `#8FA4D0` | `#E0AE94` | `#1C5270` | `#FFCEAA` | `#6E6C98` |
| Noon | `#FFF4E0` | `#2568C8` | `#9FD2F8` | `#FFFCEF` | `#9DC2EE` | `#B4D6F0` | `#0D5A7C` | `#FFFFFF` | `#98ABCC` |
| Sunset | `#FF9558` | `#2A2F78` | `#FA7A66` | `#FFD0A0` | `#9B7EB0` | `#D27872` | `#164468` | `#FFA888` | `#5A457C` |
| Midnight | `#C2D6FF` | `#040A20` | `#11224A` | `#E4EDFF` (moon) | `#2E4272` | `#0F1C3A` | `#05152C` | `#A8BCE4` | `#1A2850` |
| Rain | `#DEE6F0` | `#4B5F7A` | `#94A6B8` | `#F0F5FA` | `#889AB0` | `#899BAC` | `#184154` | `#C8D4DF` | `#556478` |

### Atmosphere, clouds, and sky

- Artist-tuned scattering: rayleigh tint `(0.32, 0.52, 1.00)`, `mie g = 0.78`, `mie strength 0.50`, `haze density 0.030`, horizon glow boost `1.25`, twilight wrap `+6°` (sunset glow lingers after sunset), sky saturation `1.10`.
- Sun disc radius `0.75°`, corona `11°` radius, halo strength `0.80`, halo exponent `2.4`, warm halo tint `#FFD9B0`.
- Night: `2,800` stars with soft gaussian PSF `1.3 px`, twinkle `0.16` at `1.5 Hz`, aurora-like moon halo `#9CC0FF` at `0.12`, Milky Way `0.14`.
- Clouds: high-detail 2.5D multi-layer clouds, `coverage 0.45`, `altitude 420`, `scale 1.15`, `wind 0.90`, wind yaw `24°`, layer 2 cirrus at `altitude 900` opacity `0.30`, cumulus billow contrast `1.35`, edge softness `0.22`, self-shadow `0.62`, silver lining `0.48`, sunset under-glow `#FF9C7A` at `0.35`.
- Clouds receive aerial perspective with in-scatter `0.65`; horizon cloud bank compression `1.2×` vertical.

### Water

- SSR `strength 0.82`, steps `28`, step scale `1.4`, thickness `0.48`, roughness `0.05`; reflection blend with sky probe `0.25`.
- Refraction `IOR 1.333`, offset `0.060`, depth absorption `extinction = (0.44, 0.15, 0.075) /block` (vivid blue-teal), subsurface scatter tint `#2C8EB8` at `0.18`.
- Fresnel `F0 0.02`, grazing `0.94`; wave field `amplitude 0.36`, `wavelength 6.8`, `speed 0.85`, `octaves 4`, capillary roughness `0.05`, wind direction follows cloud wind `24°`.
- Foam: shoreline width `0.15`, intensity `0.70`, noise scale `3.5`, speed `1.0`; waterfall streaks `0.85`.
- Caustics: `0.28` strength, tile `5.5`, speed `0.38`, soft light pattern `exponent 1.25`.

### Shadows and occlusion

- Shadow map `3072²`, cascades `3` at `32 / 80 / 112` blocks, bias `0.0005`, normal offset `0.04`.
- Rotated PCF `16` taps, `softness 0.90`, distant penumbra exponent `1.2`; shadow floor `0.12` (keeps shadows soft, never crushed).
- Colored shadows: transmittance `0.75`, extra saturation `1.0`, colored glass glow `0.30`.
- SSAO `12` samples, `radius 1.30`, `intensity 0.90`, `power 1.65`, bilateral `5×5`; foliage AO skip weight `0.35` (keeps leaves luminous).
- Cloud shadow projection on terrain: strength `0.32`, drift synced with wind `0.90`, blur `3.0` blocks.

### Foliage and weather

- Wind: `amplitude 0.050`, `frequency 1.2 Hz`, `gust amplitude 0.040`, `period 6.0 s`, `bias 0.58`; leaf flutter `0.020` at `2.4 Hz`; tall grass `0.065`.
- Translucency: leaves `0.42`, grass `0.36`, transmitted tint `#AEE66A`; foliage saturation `×1.10`; leaf specular sheen `0.10` edges.
- Rain wetness `0.65`, puddles on stone `threshold 0.60`, reflectivity `0.80`, roughness ×`0.50`, ripple `2.2 Hz`, ripple normal `0.14`; wet wood `0.40`.
- Snow sparkle `0.12`; falling leaves ambient particle rate `2/min` in forest biomes.

### Torch, emissives, and post

- Torch light `#FFBC70`, intensity `1.25`, radius `15`, flicker `±6%` at `7.5 Hz`; lantern `#FFC784`, `1.25`, radius `14`; campfire `#FF9E5A`, `1.40`, radius `16`; soul `#84DCFF`, `1.00`, radius `12`.
- Emissive boost: tier 2 `×2.8`; tier 3 `×3.6`; glowstone warm spill `#FFD69A`; lava `#FF7228`.
- Bloom: `threshold 0.68`, `knee 0.40`, `intensity 0.22`, radius `7.5` taps (wide soft veil), mip chain `6`, tint `#FFE6CC`, warm highlight bias `1.08` red / `1.0` green / `0.94` blue.
- Godrays: radial march + volumetric dust, `intensity 0.42`, `samples 24`, `density 0.82`, `decay 0.965`, `exposure 0.28`, noise `0.18`, tint `#FFE2C4`; canopy leaf gobo sampled with shadow map `64` steps.
- Tonemap: filmic soft shoulder `0.86`, toe `1.85`, white point `2.6`; exposure `1.08` day, `+0.50 EV` night, `+0.35 EV` caves; adaptation `2.4 s` / `1.2 s`, min `0.55`, max `2.7`.
- Grading: contrast `1.05` pivot `0.43`; saturation `1.12`; vibrance `0.24`; warm lift `#FFE9D2` at `2%`; shadows teal-navy `#081428` at `3%`; gentle S-curve `0.12`.
- Effects: vignette `0.18`; chromatic aberration `0.35` px radial; sharpening `0.18`; DOF `0.50` with hexagonal bokeh `7` blades; motion blur `0.40` (`8` samples); film grain `0.012`; sun glare `0.25` with soft bloom cross `0.10`.

### Nether and End

- Nether: fog `#931D18` to `#3C0B0C`, density `0.058`, start `7`, end `70`; ambient `#A6503E`; lava `#FF7028` `2.0` radius `21`; ember particle density `1.2×`; heat distortion `0.003`; crimson godrays `#FF8A5A` at `0.30`; vignette `#3A0A0A` at `10%`.
- End: fog `#1B1136` to `#2C1C56`, density `0.022`; sky `#0A0920`; aurora ribbons `#4FD8D0` and `#B07CFF` at `18%` combined; ambient `#5F4E98`; void horizon glow `#8C6AE0` at `16%`; crystal `#FF8CE4` ×`3.0`; dragon breath `#D26CFF` ×`3.2`; dragon wings get violet rim light `0.35`.
- Nether roof fog thickens above y=110: density ×`1.8`.

### Special effects

- Underwater: fog `#1A5474`, density `0.085`, overlay `#2C7CA0` at `20%`, refraction wobble `0.04`, godrays `0.45`, absorption saturating blue-green, surface total-internal-reflection darkening at grazing `#0A2C44`.
- Rain: screen streaks `0.09`, wet sheen `0.70`, puddle ripple rings, lightning tint `#D8E6FF`, exposure boost `+0.8 EV` for `0.15 s`.
- Portal `#8A5CFF` at `24%`, swirl `0.30 rad/s`, edge distortion `0.008`; nausea spiral `0.011`, desat `0.28`; blindness radius `0.48`.
- Water-surface screen droplets on camera when underwater exit: `0.0` default.
- Fireflies in warm swamp/forest nights: `0.6/min`, emissive `#D8FF7A` intensity `1.4`, radius `2.5`, sin-flicker `1.3 Hz` (signature Bliss ambience).

### Look-match acceptance cues

1. Daylight has a warm creamy cast in highlights and rich cyan-azure water with a soft wide bloom halo.
2. Shadows are soft and never black; foliage glows lime-emerald when backlit.
3. Sunset leaves a lingering rose-peach glow and purple-rose cloud undersides.
4. Night scenes are deep blue but readable, with larger, softer stars and visible firefly-like points in forests.

---

## 12. `solas` — Solas

**Identity (BLUF)**: Understated vanilla-plus naturalism. Muted, neutral-balanced palette, soft low-contrast shadows, restrained thin bloom, modest godrays, calm stratified clouds, and shallow clean water with gentle reflections. Signature is "vanilla lighting made correct" — no stylized color push and minimal screen effects.

**Master defaults**: `exposure 1.00`, `contrast 1.02`, `saturation 1.02`, `vibrance 0.06`, tonemap `neutral-clamp` with gentle shoulder (white point 1.6, shoulder `0.92`). Recommended profile: *Default*.

### Time-of-day palette

| Phase | Sun tint | Sky zenith | Sky horizon | Sun disc | Ambient fill | Fog | Water body | Cloud lit | Cloud shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | `#FFE4CC` | `#4A67A0` | `#EAD0BE` | `#FFF6EA` | `#9EB2D4` | `#C9C2BC` | `#295A72` | `#FFE7D6` | `#8A8FA8` |
| Noon | `#FFFAF0` | `#3F7AD0` | `#BFD9F2` | `#FFFEFA` | `#ADC8E8` | `#C6D8E8` | `#1A566E` | `#FFFFFF` | `#AAB6C8` |
| Sunset | `#FFB48C` | `#424C80` | `#E3A08E` | `#FFE4C8` | `#A39BB8` | `#C6A39C` | `#244A62` | `#FFCDB6` | `#787090` |
| Midnight | `#CFDCFF` | `#080E20` | `#16243E` | `#E8EFFF` (moon) | `#33446A` | `#111C30` | `#0B1B2C` | `#B6C4DE` | `#202B48` |
| Rain | `#E8EDF2` | `#66758A` | `#A8B4C0` | `#F5F7FA` | `#93A1B2` | `#98A5B2` | `#254450` | `#D6DCE3` | `#687482` |

### Atmosphere, clouds, and sky

- Analytic Preetham-Bird hybrid tuned near vanilla gradients: `turbidity 2.4`, `mie g = 0.70`, `mie strength 0.22`, `horizon haze 0.16`, `sky saturation 1.0`, `zenith darkening 1.02`.
- Sun disc radius `0.60°`, corona `8°`, halo strength `0.30`, halo exponent `3.2`.
- Night: `2,000` stars, subtle brightness `0.85`, twinkle `0.06`, Milky Way `0.06`, moon halo `0.20`.
- Clouds: stratified 2D two-layer clouds, `coverage 0.36`, `altitude 260`, `scale 0.90`, `wind 0.60`, wind yaw `12°`, octaves `4`, edge softness `0.24`, self-shadow `0.45`, silver lining `0.20`, density flatness `0.85`; horizon blend `8°`.
- Sky gradients steeper near horizon to stay close to vanilla's clean band; `aerial perspective visibility 18 km`.

### Water

- SSR `strength 0.70`, steps `20`, step scale `1.4`, thickness `0.50`, roughness `0.06`, sky fallback.
- Refraction `IOR 1.333`, offset `0.028`, absorption `extinction = (0.38, 0.17, 0.11) /block`, scattering `0.05`, tint `#3F7E96` (less saturated than other packs).
- Fresnel `F0 0.02`, grazing clamp `0.90`; waves `amplitude 0.18`, `wavelength 5.5`, `speed 0.70`, `octaves 3`, roughness `0.055`; rain roughness `0.13`.
- Foam narrow `0.08` at `0.50` intensity; caustics subtle `0.14` at tile `5.5`, speed `0.35`.
- Water surface opacity `0.78` so shallow sand and clay bottoms remain readable.

### Shadows and occlusion

- Shadow map `2048²`, cascades `2` at `40 / 88` blocks, bias `0.0007`, normal offset `0.04`, PCF `16` taps, `softness 0.70`, penumbra exponent `1.1`; shadow floor `0.16` (soft, vanilla-like fill).
- Colored glass shadows `transmit 0.65`; shadow distance tuned to stay within render distance `-2` chunks.
- SSAO `10` samples, `radius 1.10`, `intensity 0.72`, `power 1.8`, bilateral `3×3`; very subtle `0.60` max darkening cap.
- No screen-space contact shadows; cloud shadows off by default (optional `0.15`).

### Foliage and weather

- Wind: `amplitude 0.030`, `frequency 0.85 Hz`, `gust amplitude 0.020`, `period 8.5 s`, `bias 0.50`; tall grass `0.040`, leaves `0.032` — the calmest wind of the batch.
- Translucency `leaves 0.28`, `grass 0.24`, tint `#B8E080`; foliage saturation `1.0` (no push); top-face brightness `+4%`.
- Rain wetness `0.45`, puddle threshold `0.68` (fewer puddles), puddle reflectivity `0.70`, roughness ×`0.65`, ripples `2.0 Hz`.
- Snow sparkle `0.05`; rain streak length `0.50`, splash `0.20 s`.

### Torch, emissives, and post

- Torch light `#FFC27D`, intensity `1.05`, radius `13`, flicker `±3.5%` at `8 Hz`; lantern `#FFCB8C`, `1.10`, radius `13`; soul `#86D8FF`, `0.90`, radius `11`; campfire `#FFAA62`, `1.15`, radius `14`.
- Emissive boost: tier 2 `×2.0`; tier 3 `×2.4`; minimal bloom clipping.
- Bloom: `threshold 0.80`, `knee 0.45`, `intensity 0.10`, radius `4.5` taps, mip chain `5`, tint `#FFFAF2`, no lens dirt.
- Godrays: radial march, `intensity 0.22`, `samples 16`, `density 0.70`, `decay 0.965`, `exposure 0.20`, low noise `0.08`.
- Tonemap: neutral clamp with gentle shoulder `0.92`, toe `1.4`, white point `1.6`; exposure `1.00` day, `+0.45 EV` night, `+0.25 EV` caves; adaptation `3.0 s` / `1.5 s`, min `0.60`, max `2.2`.
- Grading: contrast `1.02` pivot `0.42`; saturation `1.02`; vibrance `0.06`; shadows neutral-cool `#0E1218` at `1%`; highlights `#FFFBF4` at `1.5%`.
- Effects: vignette `0.10`; chromatic aberration `0.12` px; sharpening `0.08`; DOF `0.25` optional; motion blur off; film grain `0.000`; auto-exposure gentle, `min 0.65 / max 1.8` to avoid pumping.

### Nether and End

- Nether: fog `#7A2A1C` to `#34120E`, density `0.050`, start `8`, end `68`; ambient `#964E3C`; lava `#FF7C38`, `1.6`, radius `18`; heat distortion `0.0015`; no vignette tint.
- End: fog `#151329` to `#1E1B38`, density `0.016`; sky `#0B0A1C`; stars `1,200`; ambient `#4E4878`; void horizon `#5C4E94` at `10%`; crystal `#FF9AE0` ×`2.0`; dragon breath `#C88CFF` ×`2.2`; portal violet `#7A5AD8` at `15%`.
- Dimension ambience stays close to vanilla: no extra cloud layers or custom fog walls.

### Special effects

- Underwater: fog `#28566E`, density `0.075`, overlay `#3A7488` at `15%`, wobble `0.025`, godrays `0.22`, caustics mild.
- Rain: screen streaks `0.05`, subtle wet sheen, lightning flash `#E4ECFF` `+0.5 EV` for `0.12 s`.
- Nausea: distortion `0.006`, desaturation `0.40`; blindness vignette radius `0.52`; frost edge `#D8ECFF` at `12%`.
- Portal overlay `#7C5CE0` at `16%`, edge distortion `0.004`; pumpkin overlay `#FFB428` at `25%`.
- No lens flare, no fireflies, no procedural lens dirt — restraint is the signature.

### Look-match acceptance cues

1. Noon looks nearly like vanilla with correct smooth lighting, but with soft detailed shadows and clean reflections on water.
2. Colors stay neutral: grass is natural green, sky is standard azure, sunsets are muted peach rather than fiery orange.
3. Reflections on water are visible but broken up gently; shallow water stays transparent over sand.
4. Post-processing is nearly invisible: tiny halos on lava/torches, faint shafts through trees, no vignette or flare distraction.

---

## Cross-pack delta matrix (quick tuning reference)

| Parameter | seus-renewed | seus-ptgi | chocapic13 | photon | bliss | solas |
|---|---|---|---|---|---|---|
| Exposure (day) | 1.00 | 1.15 | 0.95 | 1.05 | 1.08 | 1.00 |
| Contrast | 1.06 | 1.02 | 1.14 | 1.04 | 1.05 | 1.02 |
| Saturation | 1.08 | 0.98 | 1.16 | 1.03 | 1.12 | 1.02 |
| Vibrance | 0.18 | 0.04 | 0.25 | 0.10 | 0.24 | 0.06 |
| Tonemap | filmic-soft | ACES-fit | Reinhard-ext+shoulder | AgX-like-pastel | filmic-soft (warm) | neutral-clamp |
| Bloom threshold / intensity | 0.72 / 0.18 | 1.00 / 0.06 | 0.62 / 0.28 | 0.85 / 0.14 | 0.68 / 0.22 | 0.80 / 0.10 |
| Bloom radius (taps) | 6.5 | 5.0 | 5.0 | 5.5 | 7.5 | 4.5 |
| Godrays intensity | 0.35 | 0.12 | 0.55 | 0.30 | 0.42 | 0.22 |
| AO radius / intensity | 1.20 / 0.85 | 1.50 / 0.90 (RT) | 1.05 / 1.05 | 1.35 / 0.80 | 1.30 / 0.90 | 1.10 / 0.72 |
| Shadow softness | 0.85 | 0.25 | 0.95 | 0.60 | 0.90 | 0.70 |
| Shadow distance (blocks) | 96 | 180 | 128 | 192 | 112 | 88 |
| Cloud model | 2D sheet ×2 | thin slab (phys.) | stylized 2D | 3D volumetric | 2.5D multi-layer | stratified 2D |
| Cloud coverage / altitude | 0.42 / 300 | 0.38 / 1200 | 0.48 / 220 | 0.40 / 900 | 0.45 / 420 | 0.36 / 260 |
| Cloud speed (blocks/s) | 0.80 | 0.55 | 1.20 | 1.00 | 0.90 | 0.60 |
| Water SSR strength | 0.78 | 0.90 (RT) | 0.88 | 0.82 | 0.82 | 0.70 |
| Wave amplitude (blocks) | 0.35 | 0.30 | 0.28 | 0.30 | 0.36 | 0.18 |
| Water extinction (R,G,B /block) | .42,.16,.085 | .46,.18,.10 | .50,.17,.08 | .48,.17,.095 | .44,.15,.075 | .38,.17,.11 |
| Foliage wind amplitude | 0.045 | 0.030 | 0.055 | 0.040 | 0.050 | 0.030 |
| Foliage translucency | 0.32 | 0.40 | 0.38 | 0.35 | 0.42 | 0.28 |
| Torch hex / intensity / radius | #FFB266 / 1.15 / 14 | #FFB05A / 1.00 / GI | #FF9E4A / 1.35 / 15 | #FFAA55 / 1.10 / 14 | #FFBC70 / 1.25 / 15 | #FFC27D / 1.05 / 13 |
| Emissive tier-2 / tier-3 boost | ×2.4 / ×3.2 | ×1.0 / ×1.0 (physical) | ×3.0 / ×4.0 | ×2.2 / ×2.9 | ×2.8 / ×3.6 | ×2.0 / ×2.4 |
| Rain wetness | 0.70 | 0.70 | 0.80 | 0.75 | 0.65 | 0.45 |
| Vignette / CA px / Sharpening | 0.12 / 0.00 / 0.12 | 0.06 / 0.00 / 0.06 | 0.22 / 0.35 / 0.25 | 0.10 / 0.25 / 0.15 | 0.18 / 0.35 / 0.18 | 0.10 / 0.12 / 0.08 |
| Nether fog hex | #8A1F10 | #5C1C10 | #B62A12 | #6B1418 | #931D18 | #7A2A1C |
| End fog hex | #141026 | #0B0B1E | #6A3FA0 | #161634 | #1B1136 | #151329 |
| Signature special effect | soft warm veil + clean water mirror | real colored GI bounce + emissive room lighting | cobalt/turquoise pop + godrays + lens flare | 3D volumetric clouds + pastel AgX + colored shadows | dreamy wide bloom + fireflies + bouncy bokeh | vanilla-plus restraint + transparent shallows |

### Shared implementation guardrails for all six

- Apply exposure before bloom threshold comparison; grade (contrast → vibrance → saturation → split-tone) after tonemap in a perceptual space.
- Keep sky HDR radiance `≥ 1.0`; never tonemap clouds or sky separately from terrain unless matching the pack's horizon fade.
- Clamp negative incoming light to `0.0` after each indirect bounce; clamp firefly outliers to `6.0–10.0` in PTGI/Photon temporal accumulation.
- Convert all sRGB hex values to linear via `c ≤ 0.04045 ? c/12.92 : ((c+0.055)/1.055)^2.4` before multiplying by linear intensities.
- Rain strength should monotonically lerp wetness, puddle fill, cloud cover (+25%), fog density (×1.35), and sun intensity (×0.70) across all packs; heavy storms dampen bloom by `0.85`.
- Each pack's six time-phase palettes are anchor targets for automated screenshot diffing: compare horizon/zenith at fixed pitch `+12°`, sun azimuth `0°`, rain `0`, and match mean RGB within `ΔE76 ≤ 8`.