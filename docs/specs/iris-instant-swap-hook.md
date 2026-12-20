# Bloodstream Instant-Swap Iris Hook Contract (Verified against Iris 1.8.12 + MC 1.21.1)

## Verified Iris Classes (from `iris-neoforge-1.8.12+mc1.21.1.jar`)

- Target method for optional Mixin (guarded by `IMixinConfigPlugin` checking `net.irisshaders.iris.uniforms.CommonUniforms` is on classpath):
  `net.irisshaders.iris.uniforms.CommonUniforms.generalCommonUniforms(UniformHolder uniforms, FrameUpdateNotifier updateNotifier, PackDirectives directives)`
  - `@Mixin(targets = "net.irisshaders.iris.uniforms.CommonUniforms", remap = false)`
  - `@Inject(method = "generalCommonUniforms", at = @At("TAIL"), remap = false)`
  - Using `Object` parameter types in the Mixin handler (`Object uniforms, Object notifier, Object directives`) means **zero compile-time dependency on Iris** and zero classloading issues when Iris is absent!
- Verified `UniformHolder` methods (standard `java.util.function` — NO Iris lambda interface needed!):
  - `uniform1f(UniformUpdateFrequency, String, java.util.function.DoubleSupplier)`
  - `uniform1i(UniformUpdateFrequency, String, java.util.function.IntSupplier)`
  - `uniform4fArray(UniformUpdateFrequency, String, java.util.function.Supplier<float[]>)`
- Verified `UniformUpdateFrequency.PER_FRAME` enum constant.

## Registered Uniforms (available in EVERY Iris & Sodium shader stage when Bloodstream mod is loaded)

```glsl
uniform float bloodActive;    // 1.0 when Bloodstream mod is driving uniforms, 0.0 standalone
uniform vec4  bloodCtrl[4];   // 16 floats:
  // [0]: (packIndex 0..30, prevPackIndex, blend 0..1, profile 0=pulse/1=artery/2=crimson/3=flash)
  // [1]: (splitX -1=off else 0..1, splitPack 0..30, exposureMul, vibranceMul)
  // [2]: (bloomMul, fogMul, cloudsMul, waterMul)
  // [3]: (timeTint, atlasRows (32.0), flagsBitmask, customDebug)
uniform vec4  bloodFrame[16]; // 64 floats computed ONCE per frame on M4 CPU by libbloodstream.dylib:
  // [0]:  sunColor.rgb, sunIntensity
  // [1]:  moonColor.rgb, moonIntensity
  // [2]:  ambientSky.rgb, ambientBoost
  // [3]:  ambientGround.rgb, shadowStrength
  // [4]:  skyZenith.rgb, starVis
  // [5]:  skyHorizon.rgb, fogDensity
  // [6]:  fogColor.rgb, fogStart
  // [7]:  cloudLit.rgb, cloudCoverage
  // [8]:  cloudShadow.rgb, cloudHeight
  // [9]:  sunHalo.rgb, sunSize
  // [10]: waterShallow.rgb, waterClarity
  // [11]: waterDeep.rgb, waterReflect
  // [12]: torchColor.rgb, emissiveBoost
  // [13]: shadowTint.rgb, aoStrength
  // [14]: (exposure, bloomThresh, bloomIntensity, godrayIntensity)
  // [15]: (contrast, saturation, vibrance, vignette)
uniform vec4  bloodStyle[4];  // 16 floats of scalar style flags (interpolated or snapped):
  // [0]: (cloudStyle 0=off/1=blocky/2=wispy/3=cumulus/4=layered, cloudSpeed, cloudDensity, cloudSoftness)
  // [1]: (waterWaveSpeed, waterWaveAmp, waterCaustics, waterFresnel)
  // [2]: (foliageWaveAmp, foliageWaveSpeed, auroraIntensity, celBands)
  // [3]: (tiltShift, rainPuddles, blocklightBounce, tonemapMode)
```

When `bloodActive < 0.5` (standalone Iris without the Bloodstream mod), shaders seamlessly fall back to their compiled compile-time defaults + `blood_tod.png` / `blood_grade.png` / `blood_noise.png` LUT textures baked by `bloodstream compile`!
When `bloodActive > 0.5` AND `packIndex < 0.5` (slot 0), shaders perform **instant 0.00 ms vanilla passthrough** (exact unmodified texture + vanilla lightmap + vanilla sky/fog) with ZERO Iris reload!

## Also update `IrisConfig` (verified)
- `Iris.getIrisConfig()` -> `IrisConfig`
- `cfg.setShadersEnabled(boolean)`
- `cfg.setShaderPackName(String)` (folder name inside `shaderpacks/`, e.g. `"Bloodstream-Live"` or `"01_complementary-reimagined.zip"` or `""` for off)
- `cfg.save()`
- `Iris.reload()`
- `Iris.isFallback()` -> boolean
- `Iris.getStoredError()` -> `Optional<Exception>`
## Engine-Level Cinematic Transitions (Generic — works automatically for ALL packs & Vanilla ON/OFF!)

Additional uniforms registered in `CommonUniforms.generalCommonUniforms`:
```glsl
uniform vec4 bloodPrevFrame[16]; // Previous pack's 64 CPU-computed floats (used when transitioning or split-screen)
uniform vec4 bloodPrevStyle[4];  // Previous pack's 16 style floats
uniform vec4 bloodTrans;         // (progress 0..1 [1.0 = idle], mode 0..5, maxRadiusBlocks [e.g. 220.0], rimWidth [0.06])
```

Transition modes (`int(bloodTrans.y + 0.5)`):
- `0` = **Instant** (0.00 ms snap)
- `1` = **Pulse Wave** *(default signature!)* — 3D world-space radial shockwave expanding from the player's position outward across blocks/mountains/sky using reconstructed `linearDepth` (`depthtex0`), with a glowing crimson-gold rim + slight refractive UV ripple + subtle chromatic edge!
- `2` = **Artery Wipe** — diagonal organic liquid-curtain sweep across screen with `blood_noise.png`-warped glowing edge!
- `3` = **Iris Portal** — radial expanding lens aperture from screen center `(0.5, 0.5)` outward to corners!
- `4` = **Dissolve** — tileable Worley/fBM noise threshold morph with incandescent hot edge band!
- `5` = **Crossfade** — silky smooth uniform temporal blend!

**Zero idle cost**: `if (bloodTrans.x < 0.999 || bloodCtrl[1].x >= 0.0)` is 100% wavefront-coherent across all pixels — during normal gameplay (`bloodTrans.x >= 0.999` and `splitX < 0.0`), the GPU skips Pack A evaluation completely (`0.000 ms` overhead)!

## Cross-Platform Portability (macOS M4 Air + Windows 11 RTX 5070 Ti `adais` + Linux)
- GLSL stays strictly compatible with **both** macOS OpenGL 4.1 Core (via Iris `#version 330 compatibility` / `#version 410 core` translation) AND Windows/Linux NVIDIA OpenGL 4.6.
- `BloodCompilerBridge` resolves OS/arch native lib (`libbloodstream.dylib` / `bloodstream.dll` / `libbloodstream.so`) and transparently falls back to a **pure-Java `CpuFrameEvaluator`** reading the Blood-generated `bloodstream-atlas-meta.json` (plus AOT-baked LUT PNGs), so **0 ms instant swapping & all 6 transitions work out of the box on Windows (`adais`) even without compiling a `.dll` first**!
- Include `scripts/build-windows.ps1` and a 5th desktop profile **`overdrive`** (2048–4096 shadows, 256m shadow distance, full volumetric clouds, rich AO) for RTX-class GPUs.
- Keep `adais` completely untouched (no live execution) while the user is gaming there.
## Live Zero-Reload Tinkering Knobs (4-tab floating `B` drawer: Packs · Knobs · FX · Bench)

All knobs drive `bloodCtrl[4]`, `bloodTrans`, and CPU-side `bloodFrame[16]` / `bloodStyle[4]` directly — **0.00 ms instant update, zero reload, game stays live & unpaused**! Includes **Reset** and **Save/Load Preset** (persisted to `config/bloodstream.json`).

- **Packs tab**: Search box, 1-click `[OFF]`, hover-to-preview toggle, click/scroll/`[`/`]` instant swap across all 30 Modrinth packs + custom `.blood` packs, pin-as-compare-A button, profile pills (`Flash` · `Pulse` · `Artery` · `Crimson` · `Overdrive`).
- **Knobs tab (Lighting / World / Color)**: Exposure, Contrast, Saturation, Vibrance, Sun Intensity, Moon Intensity, Ambient Boost, Shadow Strength, Torch Warmth, Emissive Glow, Temperature/Tint, Tonemap override (`Pack` / `ACES` / `AgX` / `Filmic` / `Uncharted2` / `Reinhard` / `Vanilla`), Fog Density, Fog Start, Cloud Coverage, Cloud Style (`Pack` / `Off` / `Blocky` / `Wispy` / `Cumulus` / `Layered`), Water Clarity, Water Reflectivity, Water Wave Amp, Foliage Wave Amp, Aurora Intensity, Star Brightness.
- **FX tab (Transitions & Post)**: Transition Mode (`Pulse Wave` / `Artery Wipe` / `Iris Portal` / `Dissolve` / `Crossfade` / `Instant`), Duration (`0.05–1.5s`), Wave Radius (`60–500m`), Rim Glow (`0–2.0`), Rim Color (`Crimson` / `Gold` / `Cyan` / `Ice` / `Emerald` / `White`), Chromatic Ripple, Bloom Intensity, Bloom Threshold, Godrays Intensity, Vignette, Cel-Shade Bands (`0, 3–8`), Tilt-Shift Blur, Split-Screen toggle (`V`) & divider slider (`0–100%`).
- **Bench tab**: Live FPS, frame time (`avg / p95 / 1% low`), last swap latency (`ms`), active pack size (`KB`), toggle mini corner HUD pill, 1-click hot-reload (`R`) of `bloodshaders/`, 1-click dump JSON benchmark snapshot.

Extend `bloodTrans2` (`vec4(rimR, rimG, rimB, rimGlow)`) and `bloodFx` (`vec4(chromaRipple, celOverride, tiltOverride, tonemapOverride)`) in `CommonUniforms` so every FX knob stays instant and zero-reload.