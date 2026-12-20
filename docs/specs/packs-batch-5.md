# Shader Pack Visual Specs — Batch 5 (#25–#30)

Clean-room numeric visual specifications for six iconic Minecraft shader packs. Each entry describes the target look as renderer-agnostic parameters (linear Rec.709 working space, sRGB display output, 20-minute Minecraft day where tick 0 = sunrise, 6000 = noon, 12000 = sunset, 18000 = midnight). No source code or external pack files were consulted; values are original engineering targets chosen to reproduce the public visual identity of each style.

## Shared parameter conventions

| Symbol | Meaning | Range |
|---|---|---|
| `K` | Correlated color temperature (Tanner Helland approximation) | 1800–12000 K |
| `EV` | Exposure bias in stops applied before tone mapping | -2.0–+2.0 |
| `sigma_t` | Extinction coefficient for height fog (1/m, scaled to render distance) | 0.0005–0.02 |
| `g` | Henyey–Greenstein phase anisotropy for Mie scattering | -0.2–0.9 |
| `C` | Cloud coverage fraction of sky dome | 0–1 |
| `rho` | Cloud optical depth scale | 0–8 |
| `gamma_g` | Grade gamma (operating on luminance in Oklab) | 0.8–1.3 |
| `sat` | Saturation multiplier in Oklab a/b plane | 0–1.5 |

Tone mappers: `ACES` = fitted RRT+ODT hill curve; `AgX` = 6-stop log encoding with chroma attenuation; `Filmic` = Uncharted-2 style shoulder; `Soft` = rational shoulder with lifted toe.

---

## 25. Stracciatella

**Identity:** vanilla ice-cream softness; a storybook pastel world with cream sunlight, milk-blue sky, cocoa-flecked clouds, and low-contrast gentle light. Lightweight by design. No harsh blacks, no lens grit.

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `Soft` | shoulder start 0.72, toe lift 0.018 |
| Exposure `EV` | +0.15 | bright airy midtones |
| White balance | 6100 K, tint +0.04 green | creamy neutral |
| `contrast` | 0.94 | gentle, no crushed shadows |
| `gamma_g` | 1.04 | lifts mids slightly |
| `sat` | 1.08 | pastel, never neon |
| Black point | #15171F (linear 0.006) | soft navy-ink shadows |
| Highlight tint | #FFF6E2 | vanilla cream |
| Shadow tint | #C9D2E8 @ 0.18 | milk-blue |
| Bloom | strength 0.34, threshold 0.72, radius 0.62 | soft halo, no streaks |
| Vignette | 0.08, round | barely perceptible |
| Film grain | none | clean |

### Palette

| Role | sRGB hex |
|---|---|
| Sky zenith (noon) | #79A6D9 |
| Sky mid | #A9C8E6 |
| Horizon | #FFE4C8 |
| Vanilla sun disc | #FFF9E8 |
| Cocoa cloud underside | #7B6070 |
| Cloud lit top | #FFFDF8 |
| Grass sunlit | #9FCB6E |
| Grass shadow | #5C8F6A |
| Foliage sunlit | #A8D37A |
| Water surface | #8CC4C1 |
| Water deep | #3E7C8C |
| Water foam | #FFF9EE |
| Torch light | #FFD49A |

### Atmosphere, sun, and sky

- Sun angular radius 1.6 deg (larger, friendlier disc), moon radius 1.2 deg, moon tint #E8F0FF, moon intensity 0.22.
- Sun illuminance curve: peak 3.4 at tick 6000, warm 2.7 K=5000 at 7000, sunset 2.2 K=3400 at 11400, civil twilight 0.35 K=2500 at 12600, night floor 0.05 K=9000.
- Zenith scattering blend: Rayleigh scale 1.0, Mie scale 0.35, Mie `g` = 0.62, mie extinction 0.003.
- Horizon milk haze band: 4.5 deg gaussian, opacity 0.55 at sunrise/sunset, 0.22 at noon.
- Stars: alpha 0.55, density 1400/hemisphere, 1x1 px, warm-white #FFF4E0, no twinkle.
- Rainbow: rare (rain > 0.6 and sun elevation < 25 deg), opacity 0.16, arc radius 42 deg.

### Clouds

- Style: three smooth cumulus "scoop" layers, soft edges, coverage `C` = 0.50 noon, 0.62 sunset, 0.35 night.
- Optical depth `rho` = 2.2; soft-edge erosion 0.28; base 1400 m, top 2600 m.
- "Cocoa flecks": thin higher layer (2800 m) of dark cocoa wisps #6B4C55 at 12% coverage, 0.35 opacity, blown across cumulus tops to give the stracciatella swirl.
- Silver-cream rim: forward scatter boost 1.6 at `g`=0.55; cloud ambient from sky #CDE3F5.

### Lighting and shadows

- Direct sun intensity 3.2, shadow softness 0.045 (PCF 12-tap poisson), penumbra scales with distance 0.02/100 blocks.
- Minimum ambient 0.42 of sky luminance (bright shadows for pastel look).
- Sky light tint #DDEBFF; block light falloff smoothstep 1.0→15.0 blocks, radius 15, warm cream #FFCF96, intensity 1.35.
- Colored block light: none (single warm hue); emissive blocks (glowstone, sea lantern) get +15% intensity and 1.15x bloom weight.
- No screen-space AO darkening beyond 0.25; AO kernel radius 0.6 blocks.

### Water

- Waves: two directional Gerstner trains, wavelengths 11 m / 3.7 m, amplitudes 0.055 / 0.018, speeds 0.7 / 1.3, direction 25 deg / 110 deg.
- Refraction distortion 0.025 m; absorption #4FA6A4, density 0.11/m; clarity 0.78.
- Foam: shoreline width 0.9 blocks, thickness noise 0.35, foam tint #FFF8EA, opacity 0.85, fade-in 0.6 s.
- Specular: GGX roughness 0.14, F0 0.02, sun glint clamp 6.0, sky reflection weight 0.55 + Fresnel.

### Weather and emissive accents

- Rain: streaks alpha 0.22, length 0.7 blocks, speed 1.0; puddle ripples ring frequency 1.2 Hz; fog sigma_t 0.006, tint #D8E2EE.
- Thunder: flash 0.8 for 120 ms, sky tint #F2F4FF, no sharp shadows from lightning.
- Snow: fog sigma_t 0.008, tint #EEF3F8, sun K=4600.

### Time-of-day keyframes (zenith / horizon / sun / fog)

| Tick | Zenith | Horizon | Sun K | Fog tint | Fog sigma_t |
|---|---|---|---|---|---|
| 0 sunrise | #7D9ED0 | #FFD8B8 | 3600 | #FFDCC4 | 0.0042 |
| 3000 morning | #78A5DA | #DDE9F5 | 5300 | #DCE9F4 | 0.0025 |
| 6000 noon | #6F9FD8 | #C9E1F3 | 5900 | #CFE2F1 | 0.0018 |
| 9000 afternoon | #7AA5D9 | #F4E1CD | 5200 | #EFE0D0 | 0.0028 |
| 12000 sunset | #8B8FC6 | #FFC3A6 | 3200 | #FFC9B0 | 0.0048 |
| 13800 dusk | #495A96 | #E7A9A4 | 2600 | #C79FAB | 0.0040 |
| 18000 night | #17223F | #38466E | 9000 (moon) | #283556 | 0.0032 |

### Signature tuning checks

- Midday frame: max luminance should not exceed 0.92 in display space (nothing clips to pure white except sun disc); 95th percentile luma ≈ 0.70–0.76.
- Cloud underside must stay ≥ #6E5566 in shadow; no gray/neutral clouds at golden hour.
- Torch-lit cave: warm light reads as butter-cream, not orange; lift in shadows ≥ 0.055 luma.
- Perf budget: desktop GPU 60 fps at render distance 16; ≤ 14 texture taps per water pixel.

---

## 26. Kuda

**Identity:** vivid lush tropical realism with saturated emerald greens, deep cobalt skies, crisp puffy cumulus with silver rims, strong sun shafts, glossy water, and dramatic amber↔violet sunsets. Punchy, clean, high-clarity fantasy-naturalism.

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `AgX` (punch preset) | chroma retention 0.85 |
| Exposure `EV` | +0.05 | balanced |
| White balance | 6500 K, tint -0.02 | neutral daylight |
| `contrast` | 1.12 | S-curve pivot 0.42 |
| `gamma_g` | 0.98 | rich shadows |
| `sat` | 1.24 | signature vibrance, protect skin/hot hues |
| Vibrance | +0.18 | boosts low-sat pixels only |
| Shadow tint | #0E3B4F @ 0.22 | deep teal |
| Highlight tint | #FFF1D6 @ 0.12 | tropical sun cream |
| Bloom | strength 0.42, threshold 0.78, radius 0.52 | crisp not hazy |
| Anamorphic streak | strength 0.10, tint #7FC8FF | only on sun/water glint |
| Sharpen | 0.22 unsharp mask, radius 1.1 px | crisp foliage |
| Vignette | 0.14 | gentle |
| Film grain | none | |

### Palette

| Role | sRGB hex |
|---|---|
| Sky zenith noon | #1F62C4 |
| Sky mid | #4C93DE |
| Horizon noon | #B7E2F2 |
| Sunset magenta band | #8A4E9C |
| Sunset amber band | #FF8A3C |
| Cumulus lit top | #FFFDF4 |
| Cumulus shadow | #3B5878 |
| Grass sun | #6DBE3F |
| Grass shade | #1E5E3A |
| Jungle leaf sun | #7AD148 |
| Jungle leaf shade | #134F3C |
| Water turquoise | #18B6C8 |
| Water deep cobalt | #0A3F78 |
| Sand sunlit | #F2D79A |
| Torch light | #FFB45E |

### Atmosphere, sun, and sky

- Sun angular radius 1.15 deg; sun disc intensity 18 bloom-units, K-track: 5900 noon → 3000 sunset.
- Rayleigh scale 1.25, Mie scale 0.55, `g` = 0.72, mie extinction 0.004; ozone absorption 0.35 (deep cobalt zenith).
- Aerial perspective: start 96 blocks, density 0.0016, tint toward horizon color, saturation decay 0.18 at 512 blocks.
- Sun shafts: volumetric raymarch 16 steps, intensity 0.80 noon, 1.15 golden hour, density 0.35, decay 0.96, max distance 96 blocks, dithering blue-noise.
- Stars: density 2200/hemisphere, alpha 0.85, size 1–1.5 px, twinkle 0.12 Hz sine amplitude 0.15; Milky Way band opacity 0.22 cool blue #9DB9FF.
- Sun glare: circular flare intensity 0.35, 3 ghosts at 0.15/0.10/0.06, occlusion by clouds 0.7.

### Clouds

- Style: towering tropical cumulus, two volumetric layers + cirrus veil.
- Cumulus: coverage 0.46 noon, 0.58 sunset, 0.28 night; `rho` = 4.0; base 1500 m, top 3600 m; 32-step raymarch, 4-light steps.
- Silver lining: forward scatter 2.4 at `g` = 0.76, rim color #FFFFFF, must be visible on ≥ 60% of cloud edges at sun elevation 20–45 deg.
- Cirrus: 5200 m, coverage 0.22, opacity 0.28, stretched 8:1 along wind 70 deg, tint #FFD9C2 at sunset.
- Cloud ambient: top #7FB4FF, bottom #243B5E; lightning scatter boost inside cumulus 0.6 at 95% cloud thickness.

### Lighting and shadows

- Direct sun illuminance peak 3.8; color transitions to #FF9C52 at tick 11500 and #FFC07A at tick 13500.
- Shadow resolution: 2048² cascade 0–64, 4096² cascade 64–192; softness 0.028; contact-hardening 0.4.
- Sky ambient 0.34 sky luminance, tint #9BC8FF; ground bounce 0.14 tint #4F8A45 (green bounce onto undersides of foliage).
- Block light: warm #FFAF5A radius 15, intensity 1.5, 1.25x on emissive faces; foliage translucency 0.30 with backlit hue #C4E84F.
- Wetness in rain: specular boost 1.4, roughness x0.55, darken albedo 0.82.

### Water

- Waves: 3 Gerstner trains + fine ripple normal; wavelengths 14 / 5.2 / 1.8 m, amplitudes 0.14 / 0.05 / 0.014, speeds 0.9 / 1.6 / 2.4.
- Screen-space reflections 48 steps, roughness 0.06, Fresnel F0 0.02, reflection strength 1.0; fallback sky reflection blend 0.65.
- Refraction 0.04 m with chromatic split ±0.003; absorption #0A6E9E density 0.16/m; scattering #19B8C9 density 0.035/m.
- Caustics: tile 6 blocks, intensity 0.55 at depth 0–4 blocks, falloff exp(-depth/5), color #B9FFF2; animated 0.35 Hz dual-layer Voronoi.
- Foam: shoreline 1.2 blocks, crest foam threshold wave height > 0.65*max, opacity 0.92, tint #F4FFFE.
- Underwater fog: #0B6C9C, density 0.045/m, god-ray shafts from surface 0.5.

### Weather and biome accents

- Rain: drops 0.35 alpha, splash particles 0.4; fog sigma_t 0.007 tint #7E9DB4; cloud coverage +0.20, cloud darkening 0.65.
- Thunder: lightning bolt flash 1.6 (2 frames), sky tint #DCE8FF, cloud internal glow 1.2, thunder delay 1–3 s.
- Desert/savanna: grass saturation -12%, fog tint +12% warm #E8CFA8.
- Jungle/swamp: ambient green bounce x1.5, fog tint #7FA682, density x1.3; swamp water tint #3D6B3F.

### Time-of-day keyframes

| Tick | Zenith | Horizon | Sun K | Fog tint | Cloud coverage |
|---|---|---|---|---|---|
| 0 sunrise | #2D5BA8 | #FF9E6A | 3400 | #FFAF80 | 0.54 |
| 3000 morning | #246AC8 | #A9D8EC | 5600 | #B8DDEC | 0.48 |
| 6000 noon | #1A5FC6 | #B8E4F4 | 5900 | #A6D6EC | 0.44 |
| 9000 afternoon | #2468C4 | #D5E6DE | 5400 | #C6DEDD | 0.48 |
| 12000 sunset | #4A3F9C | #FF7A36 | 2900 | #FF9A5C | 0.60 |
| 13800 dusk | #1E2C6E | #A44A88 | 2600 | #8C5A8C | 0.50 |
| 18000 night | #061330 | #12305C | 9000 (moon) | #0E2648 | 0.30 |

### Signature tuning checks

- Midday foliage: mean hue 100–115 deg, saturation ≥ 0.58 in HSV; shadow foliage remains ≥ 0.32 value.
- Sunset frame must contain both a #FF8A3C-dominant horizon and a #8A4E9C band within 18 deg above it.
- Water reflection resolves sun glitter as discrete ≥ 40 sparkles in 1280×720; SSR artifacts < 2% pixels.
- Night frame: blue channel ≤ 0.45 display max outside moon; stars distinct against #061330.
- Perf budget: 60 fps @ 16 chunks on M4-class GPU with volumetric clouds at medium; 45 fps high.

---

## 27. Continuum

**Identity:** cinematic realism. Soft atmospheric depth, thick velvety volumetric haze, creamy filmic highlight rolloff, restrained natural color, painterly god rays, highly physical water, subtle film grain and vignette. Calm, expensive, filmic.

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `ACES` (filmic variant) | highlight desat 0.35 |
| Exposure `EV` | -0.10 | protects highlights |
| White balance | 6600 K, tint +0.02 | neutral-cool daylight |
| `contrast` | 1.06 | pivot 0.38 |
| `gamma_g` | 1.00 | |
| `sat` | 0.94 | restrained, cinematic |
| Split tone | shadows #173A46 @ 0.16, highlights #FFF0DC @ 0.10 | teal/cream |
| Bloom | strength 0.46, threshold 0.80, radius 0.80, 6 mip levels | wide soft halation |
| Anamorphic | 0.04, tint #9FBFD8 | subtle |
| Chromatic aberration | 0.0012 edge radial | |
| Vignette | 0.22, 1.35 aspect | cinematic |
| Film grain | 0.024 luma-weighted, 24 fps reseed | fine |
| Sharpen | none | optical softness |

### Palette

| Role | sRGB hex |
|---|---|
| Sky zenith noon | #3D6FA8 |
| Sky horizon noon | #C8D9E2 |
| Golden hour horizon | #F2A66B |
| Blue hour zenith | #1B2D52 |
| Cloud lit | #F4EEE2 |
| Cloud shadow | #4A5568 |
| Grass sun | #7E9E5A |
| Grass shade | #3E5D4A |
| Water deep | #173E4A |
| Water surface | #6E9BA4 |
| Sun disc | #FFF3DE |
| Torch light | #FFC27A |

### Atmosphere, sun, and sky

- Sun radius 0.9 deg, disc radiance 22; moon radius 0.85 deg, intensity 0.16, tint #DCE6F5.
- Atmosphere: Preetham-inspired single scattering, turbidity 2.4 noon / 4.8 sunset, Rayleigh 1.0, Mie 0.65, `g` 0.78.
- Aerial fog: dual exponential height fog, base sigma_t 0.0012 at y=62, height scale 38 m, horizon density 0.0022, max opacity 0.92; tint tracks horizon but desaturates 22%.
- Volumetric light: 24 raymarch steps + temporal reprojection 0.9; scattering intensity 0.65, extinction 0.45, `g` = 0.82, max distance 128; god-ray streaks through canopy gaps must read smoothly (no banding, blue-noise + IGN dither).
- Volumetric cloud shadows: 8-sample march, strength 0.55, soft edges 8 blocks.
- Stars: 1800/hemisphere, alpha 0.70, subtle twinkle; Milky Way 0.16, desaturated #AFC0E0.
- Horizon atmospheric glow at sunrise/sunset: 6 deg band, additive 0.35, color #FFB276.

### Clouds

- Style: layered realistic clouds — volumetric cumulus + altocumulus + high cirrus.
- Cumulus: coverage 0.42, `rho` 3.2, base 1600 m top 3000 m, 28 steps, extinction 0.55, light march 5 steps, multi-scatter approximation 3 octaves.
- Altocumulus: coverage 0.30, opacity 0.45, cell scale 90 m, altitude 3600 m.
- Cirrus: coverage 0.20, opacity 0.24, altitude 6000 m.
- Silver rim 1.8, cloud ambient blue-gray #A6B8C8, powder effect 0.35 (dark edges facing sun).
- At sunset cloud underbellies shift to #C9797E (mauve) fading to #4E4A66 at dusk.

### Lighting and shadows

- Sun: 3.3 illuminance peak, K track 6300 noon → 5200 golden → 2900 sunset → 2200 civil twilight.
- Shadows: VRSM/soft PCF 16-tap, resolution 2048² × 3 cascades (0–48 / 48–128 / 128–256), softness 0.036, light bleeding 0.12, minimum penumbra 0.03 blocks.
- Ambient: sky 0.28 #A9C6E2, ground bounce 0.10 #6B6B55, cave ambient floor 0.02.
- Block light: radius 16, #FFBE78, intensity 1.25, smooth 1/(1+d²) falloff, warm pool with slightly cooler spill from lava #FF7A3A; no colored accent per color source except beacon tint momentary.
- Underwater lighting absorbs red first, fog #1C5A68 density 0.05/m.

### Water

- Waves: 2 Gerstner trains + 2 scrolling detail normals; wavelengths 16 / 6.5 m, amplitudes 0.16 / 0.055; detail scale 0.4 / 0.15 m; wind 40 deg, speed 0.8 / 1.4.
- SSR: 64 steps, binary refine 5, roughness 0.05, thickness 1.5; reflection weight 0.92; sky fallback.
- Refraction: 0.045 m, depth-based absorption #225C64 density 0.18/m, scattering #2E6F78 0.03/m.
- Specular GGX roughness 0.09, F0 0.02; sun glitter limit 10.
- Foam: dense shoreline 1.5 blocks + whitecap threshold 0.72, opacity 0.88, subsurface scatter on wave crests #6FC2B8 (translucency 0.25, 2-block depth).
- Rain ripples: 3 overlapping animated ring sets, normal strength 0.4, wind-driven micro-chop roughness +0.15.

### Weather

- Rain: streak alpha 0.28, length 1.1, volumetric rain shafts in light 0.35; fog sigma_t 0.0075 tint #8797A6; clouds coverage +0.24, extinction x1.5.
- Thunder: intra-cloud flash 2.2, 3-frame decay, directional scatter tint #C6D8FF, exposed lightning bolt ladder branch 1.2; no lightning shadow.
- Snow: fog #D8E0E8 sigma_t 0.010, sun K 4800, snow glitter specular 0.5.
- Night visibility: minimum moonlit ambient 0.045 luma so landscapes stay readable; torches remain warm pools (not global lift).

### Time-of-day keyframes

| Tick | Zenith | Horizon | Sun K | Fog tint | God-ray intensity |
|---|---|---|---|---|---|
| 0 sunrise | #35558C | #F0A070 | 3100 | #E8A888 | 1.25 |
| 3000 morning | #3A6DA8 | #C6D6E0 | 5800 | #BFD0DC | 0.80 |
| 6000 noon | #3468A8 | #C4D8E4 | 6300 | #C0D4E0 | 0.62 |
| 9000 afternoon | #3E6FA6 | #D8D8D0 | 5600 | #CED4D0 | 0.78 |
| 12000 sunset | #3A4A86 | #F29A60 | 2900 | #D99474 | 1.35 |
| 13800 blue hour | #18274C | #5F618F | 2400 | #566088 | 0.90 |
| 18000 night | #070E1E | #15203A | 9500 (moon) | #101A30 | 0.45 |

### Signature tuning checks

- Display luma histogram: 1st percentile ≥ 0.025, 99th ≤ 0.94; smooth highlight shoulder with no hue clipping at sun-facing clouds.
- God rays visible under canopy at 10:00 with 12-block gaps: contrast ratio shaft/shade ≥ 1.35 in luma.
- Color must remain restrained: mean saturation in Oklab ≤ 0.14 on clear-noon frame; >= 0.18 fails cinematic target.
- Film grain FFT should show uniform spatial energy, luma std ≈ 0.012 at 1080p.
- Perf budget: 60 fps medium, 40 fps high @ 1080p M4 Air; volumetric cloud temporal reprojection stable (no ghosting > 2 px).

---

## 28. Voyager

**Identity:** dreamy painterly exploration sky. Huge glowing cumulus castles, turquoise-to-indigo ocean, peach-magenta sunset belts, aurora nights, dense Milky Way, and soft golden halo lighting. Stylized naturalism with a sense of wonder; vivid but harmonious.

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `Filmic` (soft shoulder) | shoulder 0.66, desat 0.25 |
| Exposure `EV` | +0.10 | luminous midtones |
| White balance | 6200 K, tint +0.03 magenta | dreamy peach skin |
| `contrast` | 1.03 | painterly gentle |
| `gamma_g` | 1.02 | lifted mids |
| `sat` | 1.16 | rich but never plastic |
| Shadow tint | #223A78 @ 0.20 | indigo-violet |
| Highlight tint | #FFE8D2 @ 0.14 | peach cream |
| Bloom | strength 0.54, threshold 0.68, radius 0.86, 7 mips | big dreamy glow |
| Halation | 0.16 red-orange #FFB48A | soft lightspill |
| Anamorphic | 0.08, tint #FFB48A | horizon sun only |
| Vignette | 0.16 | |
| Film grain | 0.010 | near-clean |
| Sharpen | 0.12 | moderate |

### Palette

| Role | sRGB hex |
|---|---|
| Sky zenith day | #1F58B0 |
| Sky mid day | #4E8FDB |
| Horizon day | #BFE4F4 |
| Sunset peach | #FFB37A |
| Sunset magenta belt | #D26CA8 |
| Sunset violet zenith | #4C3E98 |
| Cloud lit peach | #FFE2C4 |
| Cloud shadow indigo | #45508C |
| Ocean turquoise | #2AB7C9 |
| Ocean deep | #0D3F7A |
| Grass sun | #83C45A |
| Grass shade | #3D7560 |
| Aurora green | #58FFC0 |
| Aurora violet | #9B6BFF |
| Torch | #FFC985 |

### Atmosphere, sun, and sky

- Sun radius 1.3 deg, disc glow layered: core 25, inner halo 1.8 over 5 deg, outer halo 0.35 over 22 deg (warm peach).
- Atmosphere: Rayleigh 1.15, Mie 0.50, `g` 0.68, ozone 0.42 (saturated azure zenith).
- "Belt of Venus" at twilight: pink-magenta band #E58BB4 centered 9 deg above antisolar horizon, opacity 0.42, span ticks 11500–13200 and 300–900.
- Aerial haze: sigma_t 0.0014, height scale 55 m, saturation decay 0.10 (keeps distance colorful).
- Stars: 3200/hemisphere, alpha 0.95, 3 magnitude classes (1px/1.5px/2px), 4 bright stars with 4-point cross flare 0.25; twinkle amplitude 0.22 at 0.2–0.6 Hz.
- Milky Way: procedural band 28 deg wide tilted 58 deg, opacity 0.48, core #D9C8FF / dust lanes #141B3E, brightest at tick 18000; rotates 1 deg/min with sky.
- Shooting star: 1 per 90–180 s, streak 0.35 s, length 12 deg, color #FFFFFF → #9BE8FF, only when clear (cloud < 0.4) and night.
- Aurora (cold biome or y < 140 night): two curtains at altitude 180–260 blocks, green #58FFC0 base → violet #9B6BFF tips, vertical ray frequency 0.12/m, drift 0.8 m/s, alpha 0.55, only visible at night and clear; screen blend additive 0.65.

### Clouds

- Style: stylized painterly "castle" cumulus, high volume and crisp rounded silhouettes, plus long sweeping cirrus.
- Cumulus: coverage 0.44 noon, 0.66 sunset, 0.30 night; `rho` 4.6; base 1300 m, top 4200 m; 36 steps, 6 light steps; erosion 0.22 (smooth rounded sculpted edges).
- Rim light: forward scatter 2.8 at `g` = 0.74; sunset rims #FFD2A0 with magenta transition #E68BB8 on 30–60% thickness shells.
- Internal scattering: 3-octave multi-scatter, brightness floor 0.28 in shadows tinted #46508C.
- Cirrus: 3 sweeping arcs, coverage 0.26, opacity 0.34, stretched 12:1, altitude 5800 m, tint #FFD0C0 sunset / #C6DFFF day.
- Cloud shadows on terrain strength 0.48, softness 14 blocks.

### Lighting and shadows

- Sun peak 3.6; K track 6000 noon → 4800 golden → 2700 sunset (deep peach) → 2100 twilight (rose).
- Shadows: PCF 12-tap, 4096² single cascade 0–160 + 2048² distant 160–320, softness 0.04, colored penumbra tint slight violet at dawn/dusk.
- Ambient sky 0.36, tint #AFD0FF; ground bounce 0.16 #7BAE7A; night ambient floor 0.035 tint #4E62A8.
- Block light #FFC985 radius 15, intensity 1.35; underwater and cave lighting keep indigo shadow tint with warm halos.
- Foliage backlight 0.36, translucent hue #CCF06A; glow berries/flowers sparkle 1.2x bloom.

### Water

- Waves: 3 Gerstner + analytic detail; wavelengths 18 / 6 / 2.2 m, amplitudes 0.17 / 0.06 / 0.016; speeds 0.85 / 1.5 / 2.2; wind 60 deg.
- Palette: shallow #45D6D2 → deep #0A3A7C gradient over 0–14 blocks depth; absorption density 0.12/m scattering 0.04/m.
- SSR 56 steps + sky fallback; roughness 0.07; Fresnel F0 0.02; reflection boost at grazing 1.15.
- Caustics: intensity 0.65, dual-layer, tile 5 blocks, tint #B8FFF4, falloff depth/6; underwater god rays 0.45 at sunset.
- Foam: shoreline 1.1 blocks + wake around entities 0.6; tint #F7FFFD; sunset foam picks up peach #FFE0C4.
- Bioluminescent sparkles: at night only, shoreline and wave crests emit #4FE8FF particles (0.5/block², 0.6 s life, additive 0.8, radius 2 px).

### Weather

- Rain: fog sigma_t 0.0065 tint #8D9DC0; cloud coverage +0.22; wetness specular 1.35; rain streak alpha 0.26.
- Thunder: flash 2.0, tint #E2D8FF, cloud internal luminous veins #C8B8FF for 180 ms.
- Snow: aurora more likely (probability 0.6 on clear nights), fog #D8E2F2 sigma_t 0.009, snow tint #F2F3FF.
- End/Nether: sky palette replaced by #1A1028 zenith → #4A2358 horizon with stars and no sun; fog #3C1E4C.

### Time-of-day keyframes

| Tick | Zenith | Horizon | Sun K | Fog tint | Notes |
|---|---|---|---|---|---|
| 0 sunrise | #3058A4 | #FFA878 | 3000 | #FFB490 | magenta belt 0.40 |
| 3000 morning | #2560BA | #B8E4F6 | 5500 | #B8DFF0 | turquoise haze |
| 6000 noon | #1D57B4 | #BDE6F6 | 6000 | #BCE0F2 | big cloud towers |
| 9000 afternoon | #2663BA | #E6E2D2 | 5400 | #E2DFD2 | warm rim |
| 12000 sunset | #4A3C9C | #FFAE74 | 2700 | #E89A8C | magenta belt 0.50 |
| 13800 dusk | #1C2560 | #D26CA8 | 2300 | #8C6098 | stars fade in |
| 18000 night | #070F2C | #1A2A5E | 9500 (moon) | #12204A | Milky Way 0.48, aurora |

### Signature tuning checks

- Sunset frame: sample 5×5 grid horizon→30 deg must show ordered peach→magenta→violet progression with hue wraps > 55 deg.
- Night frame: ≥ 900 visible star pixels at 1280×720 in clear sky; Milky Way luma ≥ 0.06 above sky background; aurora green peak ≥ 0.35 display.
- Bloom halo around sun subtends ≥ 14 deg at 0.12 luma; no hard ring edges.
- Ocean at noon: hue 175–190 deg, saturation ≥ 0.62, brightness ≥ 0.55 in sun-facing half.
- Perf budget: 60 fps medium @ 16 chunks, 42 fps high; aurora ≤ 1.2 ms additional at 1080p.

---

## 29. IterationT

**Identity:** clean modern high-fidelity. Scientific-neutral clarity and crisp physical materials: sharp PBR water, high-resolution clouds, restrained neutral color, precise shadows, subtle reflections, and minimal "effects" — a polished, crisp, cool-toned laboratory realism with just enough vibrance to never look flat.

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `ACES` (neutral) | hue-preserving matrix tweak |
| Exposure `EV` | 0.0 | calibrated 18% gray → 0.46 display |
| White balance | 6500 K, tint 0.0 | exact D65 |
| `contrast` | 1.10 | pivot 0.40 |
| `gamma_g` | 0.99 | |
| `sat` | 1.05 | clean, accurate |
| Shadow tint | #1A3342 @ 0.12 | subtle cool |
| Highlight tint | #FFF8EE @ 0.06 | slight warmth |
| Bloom | strength 0.24, threshold 0.86, radius 0.45, 5 mips | controlled |
| Anamorphic | none | |
| Chromatic aberration | none | |
| Vignette | 0.06 | technical |
| Film grain | none | |
| Sharpen | 0.18 CAS-style, 1.0 px | detail crispness |
| Local contrast | 0.08 at radius 24 px | clear micro-contrast |

### Palette

| Role | sRGB hex |
|---|---|
| Sky zenith noon | #3A78C2 |
| Sky horizon noon | #B9DAEC |
| Sunset horizon | #F09A62 |
| Cloud lit | #F6F8FA |
| Cloud shadow | #5A6A7E |
| Grass sun | #7DB254 |
| Grass shade | #3F6B4C |
| Foliage | #6FAD52 |
| Water shallow | #49B8C4 |
| Water deep | #104B74 |
| Basalt/stone lit | #A3A6AA |
| Torch light | #FFD08A |

### Atmosphere, sun, and sky

- Sun radius 0.8 deg, disc radiance 24; moon radius 0.8 deg, radiance 0.9, tint #E4ECF5.
- Atmosphere: Rayleigh 1.08, Mie 0.42, `g` 0.74, ozone 0.30, turbidity 2.1 noon.
- Aerial perspective: sigma_t 0.0010, height scale 60 m, tint neutralized horizon, desaturation 20% at 512 blocks; fog start 120 blocks.
- Volumetric light: 20 steps, intensity 0.52, extinction 0.30, `g` 0.80, max 112 blocks; clean shafts with low noise, temporal blend 0.85.
- Stars: 2000/hemisphere, alpha 0.80, crisp 1 px, minimal twinkle 0.08; Milky Way opacity 0.12 cool #A9BCDD.
- Cloud shadows: 10-sample march, strength 0.62, edge softness 6 blocks.

### Clouds

- Style: realistic, finely detailed cumulus + stratocumulus deck; higher spatial frequency than cinematic packs, flatter bottoms, crisp cauliflower detail.
- Cumulus: coverage 0.40 noon / 0.52 sunset / 0.26 night; `rho` 3.4; base 1700 m, top 3200 m; 32 steps with 3D noise at 3 scales (base 280 m, detail 70 m, erode 18 m); light steps 6.
- Stratocumulus deck: coverage 0.18, altitude 2400 m, opacity 0.30, cellular scale 140 m.
- Cirrus: coverage 0.16, altitude 6200 m, opacity 0.18, fine filament scale 22 m.
- Rim scatter 1.7 at `g` 0.72; powder 0.28; cloud ambient #A8BCCF; sunset underside #C27E7E.
- Rain cloud darkening 0.72, extinction x1.6.

### Lighting and shadows

- Sun peak 3.3, K track 6200 noon → 5100 golden → 2950 sunset; physically based color (blackbody), no stylized hue push.
- Shadows: PCSS 24-tap, contact-hardening, resolution 4096² × 2 cascades (0–96 / 96–220) + 2048² far 220–384; softness 0.022; blocker search 12 taps; bias slope-scaled 0.0012.
- Ambient: sky 0.30 #AFC9E0, ground bounce 0.11 neutral-warm #7E7A6E, cave ambient 0.015; diffuse energy conservation PBR (albedo 0.2 default stone).
- Block light radius 16, #FFD08A, intensity 1.3, inverse-square with smooth window; emissive blocks 1.1x.
- Specular: GGX with roughness remapping, F0 0.04 dielectric, 0.85 metal; foliage translucency 0.28; wet surfaces roughness x0.5.

### Water

- Waves: 2 Gerstner + 3-octave capillary normals; wavelengths 15 / 5.5 m amplitudes 0.13 / 0.045; detail wavelengths 0.9 / 0.35 / 0.12 m, wind 35 deg, speed 0.9 / 1.5.
- SSR: 72 steps, roughness-aware mip chain, F0 0.02, roughness 0.045, reflection weight 0.96; contact reflections for blocks within 0.4 m.
- Refraction 0.035 m, absorption #165A78 density 0.15/m, scattering #2B8FA6 0.025/m; depth gradient visible to 12 blocks.
- Caustics 0.60 at depth 0–5, exp falloff /4.5, dual 5-block tiles, tint #C4FFF4.
- Foam: shoreline 1.0 block + crests > 0.70 wave height, opacity 0.90; no foam at calm wind.
- Specular sun glint GGX 0.08 roughness, F0 0.02; rain ripple normal 0.35, 2 ring layers.

### Weather

- Rain: particle alpha 0.30, puddles in low-lying blocks (wetness mask 0.65), roughness x0.45, albedo darken 0.85; fog sigma_t 0.007 tint #8FA0B0; cloud coverage +0.22.
- Thunder: flash 1.8, 2-frame decay, tint #D8E4FF, cloud internal scatter +0.9; lightning illuminates terrain via direct flash 0.5 for 2 frames.
- Snow: fog #DCE4EC sigma_t 0.009, K 4900, snow glitter 0.35, frozen water roughness 0.12 with blue tint #8FBFD8.

### Time-of-day keyframes

| Tick | Zenith | Horizon | Sun K | Fog tint | Fog sigma_t |
|---|---|---|---|---|---|
| 0 sunrise | #3A66A6 | #F2A374 | 3150 | #E6AA8A | 0.0036 |
| 3000 morning | #3C78C2 | #C4DCEC | 5700 | #C0D6E6 | 0.0022 |
| 6000 noon | #3878C6 | #BADCF0 | 6200 | #BBD8EA | 0.0015 |
| 9000 afternoon | #3D7AC2 | #D6E0DE | 5500 | #CEDCE0 | 0.0022 |
| 12000 sunset | #46528C | #F09A62 | 2950 | #CF9E84 | 0.0038 |
| 13800 blue hour | #1C2C52 | #666E98 | 2500 | #5C6888 | 0.0032 |
| 18000 night | #08101F | #17233C | 9200 (moon) | #111C30 | 0.0026 |

### Signature tuning checks

- 18% gray card at noon renders 0.45–0.47 sRGB luma; white snow sample 0.86–0.90 without clipping.
- Mean Oklab chroma on clear noon frame ≤ 0.11; no cast in neutral stone (Δab ≤ 0.01).
- Shadow edge transition at 64 blocks spans 1.5–3.0 px; contact shadow present within 8 px of feet.
- SSR misses < 1.5% pixels on flat water; cloud detail resolvable at 2 px feature scale at 1080p.
- Perf budget: 60 fps High @ 1440p on M4 Air with 12-chunk render distance; 50 fps at 16 chunks.

---

## 30. Vanilla-Plus

**Identity:** Minecraft's familiar look, gently polished. Preserves vanilla palette, block colors, fog distances, sun/moon character, and gameplay readability while adding soft shadows, subtle ambient occlusion, mild bright bloom, soft water reflections, and faint aerial depth. No cinematic grading, no lens artifacts, no palette shift. "You forgot it was installed — until you turn it off."

### Core grade block

| Parameter | Value | Notes |
|---|---|---|
| Tone mapper | `Soft` (near-linear) | shoulder 0.82, no toe lift |
| Exposure `EV` | 0.0 | matches vanilla brightness |
| White balance | 6500 K, tint 0.0 | unchanged |
| `contrast` | 1.02 | pivot 0.45 |
| `gamma_g` | 1.00 | |
| `sat` | 1.04 | barely perceptible boost |
| Shadow tint | none | vanilla neutral cool sky only |
| Highlight tint | #FFF8EA @ 0.04 | slight sun warmth |
| Bloom | strength 0.12, threshold 0.88, radius 0.35 | sun/torch gentle glow only |
| Vignette | 0.0 | off |
| Chromatic aberration | none | |
| Film grain | none | |
| Sharpen | none | |
| Local contrast | none | |

### Palette (anchored to vanilla sky and light values)

| Role | sRGB hex |
|---|---|
| Sky zenith day | #78A7FF |
| Sky horizon day | #C0D8FF |
| Sunset horizon | #FFB07A |
| Cloud lit | #FFFFFF |
| Cloud underside day | #D0D8E0 |
| Grass top | #7CBD56 |
| Grass side | #6FAE4E |
| Dirt | #866043 |
| Water surface | #44A0FF (vanilla biome tint) |
| Water deep | #2B6CB8 |
| Sun | #FFFFE8 |
| Moon | #E8EEF8 |
| Torch | #FFD080 |

### Atmosphere, sun, and sky

- Sun radius 1.0 deg, disc #FFFFE0, bloom halo 0.25 over 3 deg; sunsets fade toward #FFB07A over a 6 deg horizon band.
- Moon: vanilla square-phase stylized disc (round with subtle 4-quadrant phase shading), radius 1.0 deg, tint #E8EEF8, moon glow 0.18.
- Sky gradient: 3-stop vanilla blue — zenith #78A7FF, mid #9FC0FF, horizon #C0D8FF; sunrise/sunset adds a peach band #FFB07A blended 0.55 near horizon.
- Fog: vanilla fog start at 72% of render distance, end 100%; tint = horizon color; density multiplier 1.0; no height fog below y=60. Subtle ground mist only in swamp/jungle at dawn 0.06 alpha.
- Stars: vanilla-like square pixel stars, density 1500, alpha 0.80, white; no Milky Way, no twinkle.
- Clouds: vanilla blocky cloud layer retained at y=192, thickness 4 blocks, 12-block cell grid, coverage 0.42, opacity 0.82, soft underside scatter 0.25, slight cream tint at sunset #FFD8C0. Optional "fancy soft clouds" mode: same grid, edge feather 0.35, altitude/layout unchanged.
- Aerial haze: mild distance desaturation 8% at 128 blocks, fog tint neutralized toward horizon.

### Lighting and shadows

- Sun peak 3.0, K 6000 noon / 5600 afternoon / 3200 sunset; vanilla night light floor ~0.10 sky luminance (readable but still night).
- Shadows: soft PCF 9-tap, resolution 2048² × 2 cascades 0–80 / 80–192, softness 0.032, shadow strength 0.78 (not pitch black); no contact-hardening, no colored penumbra.
- Ambient occlusion: SSAO radius 0.75 blocks, strength 0.55, sample 12, falloff smooth; darkens only crevices/block corners, must not darken open grass more than 6%.
- Sky ambient 0.30 #C0D8FF; ground bounce 0.08 #8A8A7A; cave ambient 0.02.
- Block light: #FFD080 radius 15 (vanilla), intensity 1.2, gamma-like smooth falloff, togglable warm flicker none; lava #FF8A3A; sea lantern #CFE8E0.
- Emissive blocks get subtle 1.1x bloom weight only when bloom enabled; no colored light spill beyond source hue.

### Water

- Surface: vanilla-style translucent blue tinted by biome water color (#44A0FF default, cold ocean #3B74D8, swamp #617B64, warm ocean #44A0FF).
- Waves: gentle 2-octave normals only, amplitude 0.035 blocks, wavelength 9 / 3.5 m, speed 0.55 / 0.9, wind 20 deg; wave geometry off in "vanilla+" mode, subtle vertex bob 0.02 optional.
- Reflections: sky and sun/moon reflection 0.38 + Fresnel F0 0.02; no full SSR (optional screen-space reflection 24 steps, weight 0.45, roughness 0.15); no block reflections in default mode.
- Opacity: alpha 0.72 surface, absorption density 0.08/m, depth lighten gradient to #6DB8FF at 0–3 blocks shallow.
- Foam: thin shoreline ring 0.35 blocks, opacity 0.45, tint #E8F4FF; no whitecap foam.
- Underwater fog: #2B5C9E density 0.03/m, visibility ~24 blocks (close to vanilla 15–24); subtle caustics intensity 0.22, tile 7 blocks, only on blocks within 5 blocks depth.
- Rain ripples: normal strength 0.15, 1 layer, no puddles.

### Weather

- Rain: vanilla streak particles, alpha 0.30; fog tint #9AA8C0, fog distance reduced 15%; cloud layer darkens to #98A0B0; water roughness +0.12, no mirror-slick wet stone.
- Thunder: sky flash 0.5 for 100 ms, no directional lightning shadows; vanilla-like ambient brighten.
- Snow: fog tint #E2E8F2, density x1.25, snow layers render normally; water freezes to ice alpha 0.78, roughness 0.14.
- Biome fog tints: desert #E6D2A8 @ 1.10 density, jungle #9CC49C, swamp #6E7A66 explicit underwater #617B64, mesa #D8A888, snowy #E2E8F2; moderate, never stronger than ×1.3.

### Time-of-day keyframes

| Tick | Zenith | Horizon | Sun K | Fog tint | Notes |
|---|---|---|---|---|---|
| 0 sunrise | #7E9FE8 | #FFB07A | 3300 | #E8C0A8 | peach band 0.55 |
| 3000 morning | #78A7FF | #C0D8FF | 5800 | #C0D8FF | vanilla day |
| 6000 noon | #78A7FF | #C0D8FF | 6000 | #C0D8FF | brightest 3.0 |
| 9000 afternoon | #78A7FF | #CADCFF | 5600 | #C8DAFC | slight warm |
| 12000 sunset | #8A98E0 | #FFB07A | 3200 | #E8B498 | peach band 0.55 |
| 13800 dusk | #4A5AA8 | #C08A98 | 2700 | #9C8498 | stars begin |
| 18000 night | #101A3C | #1E2C58 | 9000 (moon) | #18244A | vanilla night floor |

### Signature tuning checks

- Toggle comparison at noon: block textures retain hue within ΔE2000 ≤ 2.5 vs vanilla; grass #7CBD56 and dirt #866043 read unchanged.
- Brightness difference vs vanilla on a flat lit plain ≤ 5% luma; night ≤ 8% luma.
- Shadows visible but gentle: shadowed grass retains ≥ 72% of sunlit luma; no shadow banding at 80-block cascade seam.
- No vignette, grain, chromatic aberration, or color-grade split tone in output.
- Perf budget: 90+ fps @ 16 chunks on M4 Air default; optional SSR drops ≤ 8 fps.

---

## Cross-pack differentiation summary

| Pack | Tone mapper | Sat | Contrast | Bloom | Key distinguishing signature |
|---|---|---|---|---|---|
| Stracciatella | Soft | 1.08 | 0.94 | 0.34 soft | Cream pastel milk sky + cocoa cloud flecks + foam shoreline |
| Kuda | AgX | 1.24 | 1.12 | 0.42 crisp | Saturated emerald tropics, cobalt sky, amber↔violet sunset, caustics |
| Continuum | ACES filmic | 0.94 | 1.06 | 0.46 wide + grain | Velvety volumetric depth, teal/cream, restrained cinematic |
| Voyager | Filmic | 1.16 | 1.03 | 0.54 dreamy | Painterly towers, peach-magenta belt, aurora + Milky Way |
| IterationT | ACES neutral | 1.05 | 1.10 | 0.24 controlled | Crisp high-fidelity PBR, neutral D65, sharp clouds/water |
| Vanilla-Plus | Soft near-linear | 1.04 | 1.02 | 0.12 hint | Vanilla palette preserved, gentle shadows/AO, no lens effects |
