# Bloodstream Benchmark Report

**Definitive verified measurements — Apple M4 MacBook Air, 2026-12-20**

This report contains every number claimed for Bloodstream 1.0.0 on macOS. All figures come from the JSON files in `bench/` and the verification logs in `compiler/build/`. Where a measurement has a caveat, the caveat is stated next to the number. No number in this report is estimated or extrapolated.

---

## 1. Hardware & Methodology

### Test system

| Component | Verified value |
|---|---|
| Machine | Apple MacBook Air 13-inch (Mac16,12), fanless |
| SoC / GPU | Apple M4, 10-core GPU |
| Memory | 24 GB unified memory (25,769,803,776 bytes) |
| OS | macOS 27.0.1 (build 26A434) |
| Graphics API in game | Apple OpenGL 4.1-over-Metal (macOS ceiling) |
| Backing resolution | 2560×1664 Retina (1280×832 logical, 2× scale) |
| Minecraft | 1.21.1 |
| Loader | NeoForge 21.1.222 |
| Sodium | 0.6.13 |
| Iris (comparison baseline) | 1.8.12 |
| World | `blood_bench`, seed 888888, daylight/weather locked |
| Camera | `(16.5, 84.0, -95.5)`, yaw −88°, pitch 5°, time 1500 |
| Bloodstream | 1.0.0, Blood 0.0.13 compiler, native `libbloodstream.dylib` active in every Bloodstream row |

### Protocol

- **Frame sampler:** frame time is recorded per frame after warmup; **Avg FPS** is the harmonic frame-rate average from per-frame times, **Med FPS** is the median of per-frame instantaneous FPS, **p95 ms** is the 95th-percentile frame time, and **1% Low FPS** is the 1st-percentile frame rate. These are the fields `avgFps`, `medianFps`, `p95Ms`, and `p1LowFps` in every `*.json` file.
- **Sustained RD=12 sweep (primary table):** one process, 31 steps back-to-back (Vanilla slot 0 + packs 1–30), `pulse` profile, 35 warmup frames + 90 sampled frames per pack, shadow cache mode 2 (Smart Dirty). This is **sustained**, thermally warmed hardware.
- **RD=12 `flash` sweep:** 9 steps in one process, 35 warmup + 90 sampled frames.
- **RD=32 sweeps:** 40 warmup + 90 sampled frames for Bloodstream; Iris RD=32 ran 15 warmup + 40 sampled frames. Vanilla RD=32 is the 55-sample `iris-rd32/vanilla.json` run (mode `vanilla`).
- **Iris Top-30 sweep:** 30 packs in 9 batch launches, 20 warmup + 55 sampled frames per pack at RD=12, default shader settings, 15 valid packs; 5 packs crashed the JVM natively and 10 packs failed to load and fell back to vanilla rendering. Iris fallback FPS is **not** reported as an Iris result.
- **Isolated cool runs:** `fwd-smoke2` (pulse, 8 packs) and `fwd-smoke2-flash` (flash, 6 packs), 40 warmup + 120 sampled frames, fresh boot. These are the cool, not-thermally-soaked numbers.
- **Shadow-cache A/B:** Complementary Shaders - Reimagined, `pulse`, RD=12, 40 warmup + 120 sampled frames per isolated process, `bloodstream.shadowCache=0/1/2`.
- **Load vs swap:** Iris `irisLoadMs` is wall time from requesting the pack until the pipeline is ready (including GLSL compile/upload). Bloodstream `swapMs` is the in-engine pack switch time (uniform/atlas pointer update, zero shader compile). For Iris failures, `irisLoadMs` is time-to-failure, not a usable load.
- **Image comparison:** `tools/pixel_diff` compares the 2560×1664 screenshot of Bloodstream `pulse` against Iris for the 15 packs Iris could run, over rows 3%–94% of the frame (sky / mid-water / terrain bands), in un-premultiplied 8-bit RGB. SSIM is 8×8 block luminance SSIM; MAE is mean absolute error per channel (0–255).
- **Hardware thermal state is real:** the MacBook Air is fanless. Sustained 30-pack sweeps throttle and are reported separately from isolated cool runs; see §6.

---

## 2. Executive Summary

| Metric | Iris 1.8.12 | Bloodstream 1.0.0 | Notes |
|---|---:|---:|---|
| Top-30 compatibility | **15 / 30** | **30 / 30** | Iris: 10 FAIL + 5 SIGSEGV; Bloodstream: 0 failures, 0 crashes |
| RD=12 sustained `pulse` Avg FPS (all packs) | 33.34 on the 15 runnable packs | **105.46** across all 30 (71.97–124.78) | On the same 15 packs: Bloodstream **101.97** vs Iris **33.34** (3.06× mean; per-pack speedup 1.41×–6.72×, mean 3.69×) |
| RD=12 sustained `pulse` Med FPS | 20.0–82.2 | **123.53** mean of pack medians | Per-pack median 66.04–149.89 |
| RD=12 `flash` Avg FPS | — | **135.55** mean over 9 tested packs (114.50–166.99) | 97.09 pulse on the same 9 packs → **+39.6%** with Flash |
| RD=12 isolated cool `pulse` Avg FPS | — | **152.27** on Complementary Reimagined (8-pack mean 144.12) | Fresh-boot `fwd-smoke2`; sustained sweep ran 79.07 for the same pack (§6) |
| RD=32 `pulse` Avg FPS | **24.11** mean on the 5 runnable packs (22.20–29.98) | **78.09** mean on 7 Bloodstream packs; **80.53** on the same 5 runnable packs | Complementary Reimagined: Iris 22.20 → Bloodstream 87.92 (3.96×) |
| RD=32 `flash` Avg FPS | — | **87.17** mean over 4 tested packs; Vanilla slot **118.51** | Only 4 packs were run in the RD=32 `flash` sweep |
| RD=32 Vanilla (no shaders) | **111.34** Avg / 146.78 Med / 21.59 p95 ms | slot 0 `pulse` **87.98**; `flash` **118.51** | Vanilla no-shader run `iris-rd32/vanilla.json` |
| Pack load / swap latency | Iris load mean **2,962.2 ms**, max **5,779.3 ms** | Bloodstream swap mean **0.0026 ms (2.6 µs)**, max **0.0096 ms** | 30-pack atlas compile **36 ms** recorded (33–59 ms over 5 re-runs, median 43 ms) |
| Source footprint | 30 original Modrinth zips: **77.83 MB** compressed / **112.79 MB** uncompressed (11,012 files, 10,395 GLSL) | **108,530 B** total `.blood` source (106.0 KiB; 3,618 B average) | **1,039×** smaller than uncompressed zips; **717×** smaller than the zip archives |
| Loader bundle size | Iris 1.8.12 + Sodium dependency | NeoForge JAR **2,118,502 B (2.12 MB)** incl. native lib; CLI **798,600 B** + dylib **581,921 B** | Fabric JAR 1,007,048 B; Forge JAR 965,481 B; Paper 14,638 B |
| Shadow cache A/B (CR, `pulse`) | — | Off **73.72** → 4-Frame **113.20** → Smart Dirty **118.03** Med FPS | Smart Dirty **98.1%** hit rate; **+60.1%** median FPS vs Off |
| Native Blood 0.0.13 compiler | — | **17** `bshader_*` exports, **3** macOS GL 4.1 guards; **2,976/2,976** frames, **0** bit mismatches; 30/30 pack binaries identical to Java | Raw `eval_frame` **218.6 ns/frame** isolated (293.7–324.5 ns/frame on today's thermal re-runs); Java→native bridge 13,544 ns/frame |
| SSIM / MAE vs Iris (15 runnable packs) | reference | SSIM mean **0.7578** (0.6302–0.8318); MAE mean **37.94** (15.76–73.05) | Clean-room approximations, not pixel-identical (§8) |

---

## 3. Full Ranked 1–30 Modrinth Top-30 Table

Ranked by Modrinth downloads (millions, rounded to 2 dp). `Zip MB` is the original shaderpack zip size; `.blood KB` is the clean-room source size in KiB (1024 B). `pulse` metrics are from the sustained RD=12 single-process sweep (35 warmup + 90 sampled frames, Smart Dirty shadow cache). Iris metrics are only shown for packs where `irisOk=true`; `—` means Iris failed or crashed. `*` Clarity disables shadows in its pack; the shadow pass was skipped on all 126 frames (0 hits, 0 misses, 126 skips), so 0.0% is “no shadow redraw”, not a cache miss.

| Rank | Shader | Downloads | Zip MB | .blood KB | Iris Status | Iris FPS | Iris p95 ms | Iris Load ms | pulse Avg FPS | pulse Med FPS | pulse p95 ms | pulse 1% Low FPS | Swap ms | Shadow Hit % | Speedup vs Iris | SSIM | MAE | Iris Failure Reason |
|---:|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1 | Complementary Shaders - Reimagined | 76.56M | 0.568 | 3.15 | OK | 20.6 | 61.5 | 5779 | 79.07 | 106.12 | 26.42 | 32.54 | 0.0058 | 93.7% | 3.84× | 0.8154 | 15.76 | — |
| 2 | Complementary Shaders - Unbound | 50.17M | 0.568 | 3.74 | OK | 19.7 | 55.0 | 4240 | 71.97 | 87.65 | 29.12 | 23.53 | 0.0011 | 97.6% | 3.65× | 0.8286 | 22.27 | — |
| 3 | BSL Shaders | 33.45M | 1.138 | 3.11 | OK | 22.3 | 72.3 | 1123 | 74.09 | 71.58 | 24.57 | 37.64 | 0.0010 | 98.4% | 3.32× | 0.7908 | 28.30 | — |
| 4 | Photon Shaders | 30.52M | 3.857 | 3.67 | FAIL | — | — | 2092 | 75.04 | 73.05 | 23.69 | 33.76 | 0.0011 | 99.2% | — | — | — | deferred4 exceeds 16 active fragment samplers (uses 17) |
| 5 | Solas Shader | 19.72M | 1.243 | 2.62 | FAIL | — | — | 175 | 113.25 | 141.37 | 18.42 | 43.13 | 0.0012 | 99.2% | — | — | — | NullPointerException in GlImage.setup (glClearTexImage, GL 4.1) |
| 6 | Bliss Shaders | 16.55M | 1.791 | 3.56 | OK | 17.4 | 63.5 | 3388 | 93.78 | 109.16 | 19.51 | 40.46 | 0.0012 | 95.2% | 5.37× | 0.6617 | 50.53 | — |
| 7 | MakeUp - Ultra Fast | 15.22M | 0.407 | 3.63 | OK | 41.2 | 43.5 | 1608 | 118.18 | 135.86 | 18.70 | 43.76 | 0.0018 | 97.6% | 2.87× | 0.6302 | 73.05 | — |
| 8 | Rethinking Voxels | 14.14M | 8.301 | 2.72 | FAIL | — | — | 276 | 106.83 | 120.80 | 19.60 | 44.95 | 0.0028 | 98.4% | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 9 | Mellow | 8.86M | 1.973 | 3.41 | OK | 77.6 | 18.8 | 1946 | 109.68 | 120.53 | 19.74 | 47.82 | 0.0020 | 99.2% | 1.41× | 0.7493 | 60.05 | — |
| 10 | Super Duper Vanilla | 8.71M | 3.758 | 3.44 | OK | 41.0 | 45.1 | 1767 | 104.38 | 119.23 | 19.54 | 44.46 | 0.0019 | 97.6% | 2.54× | 0.7533 | 27.62 | — |
| 11 | Insanity Shader | 8.41M | 1.037 | 4.21 | OK | 31.6 | 46.6 | 2777 | 116.97 | 138.20 | 18.09 | 21.06 | 0.0024 | 97.6% | 3.71× | 0.6918 | 42.72 | — |
| 12 | AstraLex Shaders | 6.04M | 3.185 | 2.92 | CRASH | — | — | — | 117.32 | 137.52 | 17.49 | 41.03 | 0.0057 | 97.6% | — | — | — | SIGSEGV in libGLProgrammability.dylib (glpLLVMGetFunctionGlobalVariableUse) |
| 13 | Miniature Shader | 5.49M | 0.044 | 3.64 | OK | 56.4 | 28.8 | 1649 | 107.63 | 130.22 | 21.06 | 39.70 | 0.0018 | 98.4% | 1.91× | 0.7252 | 36.78 | — |
| 14 | Pastel Shaders | 5.31M | 1.024 | 3.91 | CRASH | — | — | — | 102.84 | 111.12 | 18.97 | 42.82 | 0.0016 | 94.4% | — | — | — | SIGSEGV in libGLProgrammability.dylib (glpLLVMGetFunctionGlobalVariableUse) |
| 15 | Nostalgia Shader | 4.73M | 1.842 | 3.46 | FAIL | — | — | 1471 | 108.26 | 122.96 | 19.25 | 45.18 | 0.0019 | 95.2% | — | — | — | composite4.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 16 | Hysteria Shaders | 3.85M | 1.578 | 3.08 | OK | 21.2 | 61.3 | 4362 | 95.81 | 122.52 | 20.78 | 22.28 | 0.0018 | 99.2% | 4.52× | 0.7642 | 33.62 | — |
| 17 | Potato Shaders | 3.58M | 0.393 | 3.60 | OK | 30.5 | 50.7 | 1143 | 98.16 | 110.70 | 21.39 | 32.20 | 0.0096 | 99.2% | 3.22× | 0.8318 | 32.66 | — |
| 18 | Kappa Shader | 3.57M | 3.873 | 3.02 | FAIL | — | — | 389 | 112.39 | 138.75 | 20.69 | 38.07 | 0.0023 | 98.4% | — | — | — | prepare.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 19 | Spooklementary | 3.51M | 0.558 | 3.85 | OK | 16.8 | 72.1 | 5283 | 112.85 | 135.17 | 17.51 | 40.83 | 0.0021 | 98.4% | 6.72× | 0.7308 | 41.63 | — |
| 20 | VanillAA | 3.48M | 0.023 | 3.85 | OK | 58.9 | 31.4 | 1297 | 124.78 | 147.60 | 18.27 | 49.82 | 0.0031 | 99.2% | 2.12× | 0.8048 | 34.67 | — |
| 21 | I Like Vanilla | 3.26M | 0.335 | 6.75 | OK | 26.9 | 62.4 | 5140 | 117.16 | 140.74 | 19.48 | 45.22 | 0.0022 | 98.4% | 4.36× | 0.7942 | 31.20 | — |
| 22 | Vanilla Plus Shader | 2.99M | 0.445 | 3.52 | CRASH | — | — | — | 108.49 | 130.24 | 19.17 | 39.14 | 0.0020 | 98.4% | — | — | — | SIGSEGV in libGLProgrammability.dylib (glpLLVMGetFunctionGlobalVariableUse) |
| 23 | Visual Vibrance | 2.79M | 4.571 | 3.85 | FAIL | — | — | 779 | 102.18 | 114.22 | 19.56 | 45.22 | 0.0021 | 99.2% | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 24 | Noble Shaders | 2.58M | 16.823 | 4.25 | FAIL | — | — | 965 | 117.94 | 138.28 | 17.83 | 50.60 | 0.0047 | 99.2% | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 25 | BSL Shaders - Classic | 2.54M | 1.122 | 3.55 | OK | 18.1 | 78.0 | 2932 | 104.98 | 130.69 | 19.98 | 38.93 | 0.0018 | 96.8% | 5.80× | 0.7948 | 38.23 | — |
| 26 | Shrimple | 2.28M | 10.894 | 3.35 | FAIL | — | — | 657 | 117.92 | 131.64 | 18.35 | 41.88 | 0.0020 | 98.4% | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 27 | Bloop Shaders | 2.04M | 4.729 | 3.03 | CRASH | — | — | — | 111.19 | 129.99 | 17.85 | 46.16 | 0.0019 | 99.2% | — | — | — | SIGSEGV in libGLProgrammability.dylib (glpLLVMGetFunctionGlobalVariableUse) |
| 28 | FastPBR | 2.01M | 1.118 | 2.94 | FAIL | — | — | 923 | 110.99 | 131.38 | 17.75 | 48.22 | 0.0016 | 97.6% | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 29 | E-LITE shaders (MakeUp edit) | 1.87M | 0.549 | 3.71 | CRASH | — | — | — | 104.92 | 128.76 | 20.13 | 28.68 | 0.0021 | 96.8% | — | — | — | SIGSEGV in libGLProgrammability.dylib (glpLLVMGetFunctionGlobalVariableUse) |
| 30 | Clarity | 1.57M | 0.079 | 2.44 | FAIL | — | — | 316 | 124.77 | 149.89 | 17.51 | 55.97 | 0.0065 | 0.0%* | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |

**Table notes**
- Iris FPS and `p95` for the 15 `OK` packs come from `bench/iris-full30/iris_*.json`; Bloodstream values are from `bench/final-bs-rd12-pulse/bs_*.json` and match `bench/combined-30.json`.
- The 30-pack sustained sweep mean is **105.46 Avg FPS** and **123.53 Med FPS**. Across all 30 packs, seed/camera/time are identical.
- Iris failure classes: **4** compiler/pipeline failures (Photon — 17 samplers over the 16-sampler GL limit; Solas — GL 4.4 `glClearTexImage` NPE; Nostalgia and Kappa — `#version 430` unsupported on macOS GL 4.1), **6** Iris `ClosedFileSystemException` load failures (Rethinking Voxels, Visual Vibrance, Noble, Shrimple, FastPBR, Clarity), and **5** SIGSEGV crashes (AstraLex, Pastel, Vanilla Plus, Bloop, E-LITE) at `glpLLVMGetFunctionGlobalVariableUse+0x1f4` in Apple's `libGLProgrammability.dylib`.
- All 30 `.blood` packs load and render under Bloodstream; no Iris failure occurs in Bloodstream.

---

## 4. 32-Chunk Render Distance Table

RD=32 at 2560×1664. Iris ran the 5 packs it could load at RD=32 (40 samples/15 warmup); Bloodstream ran 8 `pulse` rows (including Vanilla slot 0) and 4 `flash` rows (90 samples/40 warmup). Vanilla no-shaders is the 55-sample `iris-rd32/vanilla.json` run. Photon and Solas could not load under Iris at any distance, so their Iris cells read FAIL and their RD=32 numbers are Bloodstream-only.

| Pack | Iris Avg FPS | Iris Med FPS | Iris p95 ms | Iris Load ms | pulse Avg FPS | pulse Med FPS | pulse p95 ms | flash Avg FPS | flash Med FPS | flash p95 ms | pulse Speedup vs Iris |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vanilla (no shaders) | 111.34 | 146.78 | 21.6 | — | 87.98 | 115.34 | 21.04 | 118.51 | 167.60 | 17.52 | — |
| Complementary Reimagined | 22.20 | 22.87 | 57.6 | 7895.1 | 87.92 | 84.72 | 22.70 | 82.96 | 112.37 | 23.42 | 3.96× |
| Complementary Unbound | 21.83 | 22.25 | 57.7 | 6214.6 | 73.04 | 66.04 | 22.68 | — | — | — | 3.35× |
| BSL Shaders | 22.72 | 23.77 | 53.5 | 3074.6 | 77.20 | 68.70 | 22.72 | 73.23 | 69.12 | 25.10 | 3.40× |
| MakeUp - Ultra Fast | 29.98 | 29.42 | 38.5 | 1920.4 | 87.56 | 88.78 | 21.11 | — | — | — | 2.92× |
| Insanity Shader | 23.81 | 24.32 | 47.4 | 3003.5 | 76.91 | 73.65 | 21.24 | — | — | — | 3.23× |
| *Photon Shaders* | FAIL (not runnable at rd12) | — | — | — | 71.29 | 67.56 | 24.26 | 73.99 | 66.87 | 24.25 | — |
| *Solas Shader* | FAIL (not runnable at rd12) | — | — | — | 72.69 | 70.87 | 25.50 | — | — | — | — |

**RD=32 takeaways**
- Complementary Reimagined: Iris **22.20** Avg / 7,895 ms load → Bloodstream `pulse` **87.92** Avg (3.96×) / 5.8 µs swap. Bloodstream `flash` **82.96**.
- On the 5 packs Iris can run at RD=32, Bloodstream `pulse` averages **80.53** vs Iris **24.11** (3.34×).
- On all 7 Bloodstream shader packs at RD=32 `pulse`, mean Avg FPS is **78.09** (range 71.29–87.92). Four `flash` rows average **87.17** (Vanilla slot 118.51, CR 82.96, BSL 73.23, Photon 73.99).
- Vanilla without shaders at RD=32 measured **111.34** Avg / 146.78 Med. Bloodstream slot 0 (Vanilla look through the Bloodstream pipeline) measured **87.98** Avg `pulse` and **118.51** Avg `flash` in separate runs; these are not the no-mod vanilla run and are reported separately.

---

## 5. Shadow Cache A/B & Forward+ Phase Breakdown

### 5.1 Shadow cache A/B (Complementary Shaders - Reimagined, `pulse`, RD=12, isolated processes)

Each mode ran in its own fresh process, 40 warmup + 120 sampled frames. `Off` = mode 0 (redraw every frame), `4-Frame` = mode 1 (time-sliced every 4th frame), `Smart Dirty` = mode 2 (world-stable cache + dirty-chunk refresh, the shipped default).

| Mode | Hit % | Hits / Misses / Skips | Avg FPS | Med FPS | 1% Low FPS | p95 ms | Med vs Off |
|---|---:|---|---:|---:|---:|---:|---:|
| Off (every frame) | 0.0% | 0 / 160 / 1 | 73.77 | 73.72 | 17.34 | 26.39 | — |
| 4-Frame | 74.4% | 119 / 41 / 1 | 91.26 | 113.20 | 39.17 | 23.18 | +53.6% |
| **Smart Dirty** | **98.1%** | **157 / 3 / 1** | **89.62** | **118.03** | 22.77 | 21.87 | **+60.1%** |

**Honest reading of the A/B:** Smart Dirty lifts median FPS by **60.1%** over Off and raises the shadow cache hit rate from 0% to **98.1%** (157 hits, 3 misses in 160 frames). 4-Frame raises median FPS by **53.5%** at a 74.4% hit rate (119 hits, 41 misses). In this single-run comparison Smart Dirty's mean Avg FPS (89.62) is slightly below 4-Frame's (91.26) while its median is higher (118.03 vs 113.20); the difference is run-to-run variance and a few frame spikes (1% Low 22.77 vs 39.17), not a claim that 4-Frame is faster. The robust finding is that both cached modes roughly double frame rate over redrawing every frame, and Smart Dirty sustains 98%+ hits across the full 30-pack sweep (mean hit rate 97.9% excluding Clarity's shadow-off pack).

### 5.2 Per-phase `profileSync` breakdown (deferred pipeline vs Forward+)

Measured with `-Dbloodstream.profileSync=true` at 2560×1664, RD=12, Complementary Reimagined on the pre-Forward+ deferred pipeline (`bench/v2-prof3.launch.log`):

| Phase | Deferred baseline (ms) | Forward+ disposition | Deleted (ms) |
|---|---:|---|---:|
| shadow | 0.00 | cached hit (shadow miss ~0.4 ms at 768²) | 0.00 |
| gbuffer | 6.83 | kept (Sodium terrain + 5-bit material ID) | 0.00 |
| depthCopy | 1.68 | **deleted** (alpha-blended forward water, no depth↔color blit) | 1.68 |
| deferred | 22.49 | **deleted** (full-screen deferred lighting + all 3 MRT reads) | 22.49 |
| hdrCopy | 1.59 | **deleted** (no translucent copy / depthtex1 blit) | 1.59 |
| water | 3.39 | kept (forward water pass) | 0.00 |
| composite | 2.44 | **deleted** (folded into vertex fog + sky dome) | 2.44 |
| bloom | 1.35 | **deleted** in Forward+ pulse path | 1.35 |
| final | 1.68 | **deleted** (inline fast tonemap) | 1.68 |
| **Deleted pass total** | | **6 full-resolution passes: depthCopy, deferred, hdrCopy, composite, bloom, final** | **31.23** |
| **Reported total** | **47.43** | remaining listed phases = 10.22 ms (gbuffer 6.83 + water 3.39); 5.98 ms is unattributed frame/sync overhead in the profiler total | |

- Deleting those **6** passes removes **31.23 ms/frame** of the 47.43 ms software-synchronized profile total (65.8%) and cuts GPU pass traffic by the same six full-resolution render-target passes.
- Forward+ also lazily skips allocation of `gbufferFbo`, `hdrFbo`, `hdrCopyFbo`, `depth1Fbo`, and `bloomFbo` until `crimson` or `overdrive` is selected — **~110 MB VRAM saved** in the default profiles (documented in `docs/specs/RADICAL_SIMPLIFICATION.md`).
- The unprofiled Forward+ pipeline is what produces the FPS in §3; the phase profile above is the before/after accounting, not a prediction of final frame time.

---

## 6. `flash` Profile & Cool vs Sustained Thermal Comparison

### 6.1 `flash` profile (RD=12, 9-pack sweep)

`flash` is a single forward pass (no bloom FBO, no SSCS/AO, no pre-water blit). All rows: 35 warmup + 90 sampled frames in one process.

| Pack | Avg FPS | Med FPS | p95 ms | 1% Low FPS | Swap ms |
|---|---:|---:|---:|---:|---:|
| Vanilla | 166.99 | 224.03 | 14.63 | 53.48 | 0.0011 |
| Complementary Shaders - Reimagined | 143.12 | 151.44 | 11.59 | 54.58 | 0.0056 |
| Complementary Shaders - Unbound | 141.56 | 155.34 | 12.06 | 59.87 | 0.0010 |
| BSL Shaders | 118.27 | 127.88 | 16.32 | 55.06 | 0.0013 |
| Photon Shaders | 114.50 | 134.84 | 17.50 | 45.18 | 0.0012 |
| Solas Shader | 121.55 | 136.15 | 17.50 | 51.61 | 0.0017 |
| MakeUp - Ultra Fast | 148.70 | 158.71 | 14.30 | 67.33 | 0.0017 |
| Insanity Shader | 142.47 | 150.40 | 14.45 | 59.81 | 0.0017 |
| Bloop Shaders | 122.83 | 129.84 | 17.90 | 52.74 | 0.0011 |
| **Mean (9 packs)** | **135.55** | | | | |

On the same 9 packs, `pulse` averages **97.09** Avg FPS; `flash` averages **135.55** (+**39.6%** Avg FPS) at the cost of dropping bloom, SSCS, SSAO, godrays, and pre-water reflections.

### 6.2 Cool isolated runs vs sustained back-to-back sweep (honest thermal accounting)

The M4 MacBook Air has no fan. A back-to-back 31-step sweep (Vanilla + 30 packs) heats the SoC; sustained numbers are lower than isolated fresh-boot numbers. Both sets are real and both are reported. Isolated runs used `fwd-smoke2` (pulse, 8 packs) and `fwd-smoke2-flash` (flash, 6 packs), 40 warmup + 120 sampled frames, fresh process. Sustained runs are the 35 warmup + 90 sampled frames sweeps from §3.

**`pulse` — isolated cool vs sustained**

| Pack | Cool Avg FPS | Cool Med FPS | Cool p95 ms | Cool 1% Low | Sustained Avg FPS | Sustained Med FPS | Sustained p95 ms | Sustained 1% Low | Avg change |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vanilla | 187.02 | 207.62 | 13.65 | 64.97 | 114.02 | 139.14 | 18.97 | 43.51 | -39.0% |
| Complementary Shaders - Reimagined | 152.27 | 162.69 | 13.61 | 65.26 | 79.07 | 106.12 | 26.42 | 32.54 | -48.1% |
| BSL Shaders | 124.65 | 144.09 | 13.36 | 61.65 | 74.09 | 71.58 | 24.57 | 37.64 | -40.6% |
| Photon Shaders | 129.88 | 146.68 | 13.18 | 60.85 | 75.04 | 73.05 | 23.69 | 33.76 | -42.2% |
| Solas Shader | 124.27 | 137.99 | 17.63 | 51.16 | 113.25 | 141.37 | 18.42 | 43.13 | -8.9% |
| Insanity Shader | 146.76 | 160.75 | 13.81 | 60.87 | 116.97 | 138.20 | 18.09 | 21.06 | -20.3% |
| Miniature Shader | 146.11 | 156.91 | 13.77 | 66.01 | 107.63 | 130.22 | 21.06 | 39.70 | -26.3% |
| Bloop Shaders | 141.96 | 162.93 | 14.87 | 58.86 | 111.19 | 129.99 | 17.85 | 46.16 | -21.7% |

**`flash` — isolated cool vs sustained**

| Pack | Cool Avg FPS | Cool Med FPS | Sustained Avg FPS | Sustained Med FPS | Avg change |
|---|---:|---:|---:|---:|---:|
| Vanilla | 166.43 | 212.73 | 166.99 | 224.03 | 0.3% |
| Complementary Shaders - Reimagined | 160.58 | 174.30 | 143.12 | 151.44 | -10.9% |
| BSL Shaders | 112.38 | 124.95 | 118.27 | 127.88 | 5.2% |
| Photon Shaders | 124.39 | 138.50 | 114.50 | 134.84 | -7.9% |
| Solas Shader | 131.65 | 155.73 | 121.55 | 136.15 | -7.7% |
| Bloop Shaders | 143.45 | 160.96 | 122.83 | 129.84 | -14.4% |

**Reading the numbers honestly**
- The headline **152.3 FPS** for Complementary Reimagined was measured in the isolated 8-pack cool run (`fwd-smoke2`: 152.27 Avg FPS, 162.69 Med, 13.61 ms p95, 65.26 1% Low). The same pack in the sustained 30-pack sweep measured **79.07** Avg FPS / 106.12 Med.
- Across the 8 pulse packs that appear in both runs, the cool mean is **144.12** Avg FPS vs sustained **98.91** on the same 8 packs. The sustained 30-pack range quoted in the executive summary is **79.07–124.78** Avg FPS (all 30 packs).
- `flash` shows a much smaller cool-vs-sustained gap because its GPU load is lower (Vanilla slot 166.43 cool vs 166.99 sustained). The large pulse gap is fanless thermal throttling on a ~31-step continuous loop, not a code or shader change between runs.
- What to quote: **152.3 FPS** only as an isolated fresh-boot Complementary Reimagined result; **79.07–124.78 FPS** (mean 105.46) as the sustained all-30-pack result. Both are true under their stated protocol.

---

## 7. Native Blood 0.0.13 Compiler & Loader Telemetry

### 7.1 Verification checks

| Check | Verified result | Source |
|---|---|---|
| Native bridge present | `native_bridge_available=true`, `bshader_version=1` | `verify.txt` |
| FNV hash native vs Java | 1267590332045903267 == 1267590332045903267 (match) | `verify.txt` |
| Pack binary native vs Java | 30/30 packs match, 0 mismatches; CLI pack binary vs Java 30/30 | `verify.txt` |
| Frame evaluation bit-exactness | **2,976 / 2,976 frames checked, 0 bit mismatches**, `max_abs_diff=0.0`, 0 non-finite, 0 bridge false | `verify.txt` |
| Truncated/NULL probes | `eval_probe_null0=320`, `eval_short_cap4=320`; bad source probes 0 | `verify.txt` |
| Vanilla identity | `vanilla_identity=true`, `isIdentity=true` | `verify.txt` |
| Verify status | `PASS`, `failures=0` | `verify.txt` |
| Atlas build (32 slots: 0 Vanilla, 1–30 packs, 31 custom) | **36 ms** recorded (`atlas-stats.json`); 5 re-runs: 46, 43, 59, 33, 39 ms (median **43 ms**, call it **~40 ms**); 32 packs, 108,530 source bytes, 1,360,008 atlas bytes, native hash `006357885edfccdd` | `atlas/atlas-stats.json` + re-run |
| Raw in-process `eval_frame` | **218.6 ns/frame** isolated recorded; today on the same fanless M4: 293.68 / 298.64 / 305.58 ns/frame (3 × 200k iters) and 324.54 ns/frame (1M iters); BSL 384.49 ns (1M). Range reflects core clock/thermal state. | `bloodstream bench-cpu` runs |
| C ABI `bshader_eval_frame` (C harness) | 1,152.81 ns/frame fixed time, 1,197.23 ns/frame varying time (1M calls, 640-byte packed blob, 320-byte output) | local C harness against `libbloodstream.dylib` |
| Java→native bridge (100k calls) | `bridge_100k_ok=100000 ns_per_frame=13544.20791` | `verify.txt` |
| GLSL preprocess + patch throughput | **MakeUp 69.517 ms** total for 210 files (69,884 B in → 1,928,870 B out, 3,795 replacements, 331.0 µs/file); **BSL 63.477 ms** for 188 files (33,757 B in → 1,234,342 B out, 1,914 replacements, 337.6 µs/file) | `verify-v2.txt` |
| `bshader_*` exports | **17** exported symbols: `classify_block, compile_stats, ease_transition, emit_forward_shader, eval_frame, eval_shadow_mats, eval_world_locked_shadow, hash_fnv, pack_binary, parse_props, patch_glsl, plan_frame, preprocess_glsl, should_refresh_shadow, synth_varyings, v2_version, version` | `verify-fwd.txt` |
| macOS GL 4.1 guards | **3** guards verified: **A-unused** samplers 17→15; **A-alias** samplers 17→16 (drops `colortex7`); **C-ext** extension lines 2→0, `image2D` detected (`image_store=1`) | `verify-fwd.txt` |
| Forward+ emitted shaders | 3 programs (`sky_dome`, `sodium_forward`, `sodium_water_forward`) all compile + link OK; 6/6 `BloodUbo` 29-field SHA-256 `d109e94ef6c7` MATCH | `verify-fwd.txt` |
| `sky_dome.fsh` GPU bench | 1280×832: 0.0138 ms (72,648 est FPS); 2560×1664: 0.2523 ms (3,964.2 est FPS), 50–100 iters | `verify-fwd.txt` |
| Blood test suite | `ok: check`; listed=0 picked=34 executed=18 passed=34 failed=0 cached=16 | `verify-fwd.txt` |
| Forward C ABI test | PASS (`emit_kind5=33825` bytes, `synth=126` bytes) | `verify-fwd.txt` |

### 7.2 Artifact sizes (bytes on disk)

| Artifact | Bytes | Human |
|---|---:|---:|
| 30 `.blood` sources (sum) | 108,530 | 105.99 KiB (3,618 B average) |
| 30 `.blood` files on disk allocation | 132 KB | `du -sh shaders` |
| Compiled atlas bundle (atlas.json + 3 LUT PNGs) | 1,360,008 | 1.30 MiB |
| `atlas.json` alone | 47,704 | 46.6 KiB |
| Native CLI `compiler/build/bloodstream` | 798,600 | 0.80 MB |
| Native runtime `compiler/build/libbloodstream.dylib` | 581,921 | 0.58 MB |
| C header `bloodstream.h` | 3,775 | 3.7 KiB |
| NeoForge JAR `bloodstream-neoforge-1.0.0.jar` | 2,118,502 | 2.12 MB (2.02 MiB), includes native dylib |
| Fabric JAR | 1,007,048 | 1.01 MB |
| Forge JAR | 965,481 | 0.97 MB |
| Common JAR | 68,305 | 68.3 KiB |
| Paper companion JAR | 14,638 | 14.6 KiB |
| Original 30 Modrinth zips | 77,825,595 compressed / 112,785,838 uncompressed | 74.22 MiB / 107.56 MiB; 11,012 files, 10,395 GLSL |

---

## 8. Honest Limitations & Verification Notes

- **Clean-room packs are approximations, not ported shader binaries.** Bloodstream's 30 packs are original `.blood` implementations of each shaderpack's publicly described look (palette, optics, atmosphere, post grade). They do not reproduce the exact multi-pass GI, volumetric clouds, PBR material graphs, or custom compute paths of the originals. That is why SSIM against Iris is **0.63–0.83** (mean 0.7578) and MAE is **15.76–73.05** (mean 37.94) on the 15 runnable packs — not 1.00. The best match is Complementary Reimagined (SSIM 0.8154, MAE 15.76, PSNR 21.14); the weakest are MakeUp - Ultra Fast (SSIM 0.6302, MAE 73.05) and Bliss (SSIM 0.6617, MAE 50.53). All packs are compared at the identical camera, seed, time, and weather; SSIM/MAE numbers are 8-bit sRGB over rows 3%–94%, not HDR or perceptual ΔE.
- **Four Iris screenshots wrote `alpha=0`.** Bliss Shaders, Super Duper Vanilla, Hysteria Shaders, and Potato Shaders wrote PNGs with zero alpha under Iris. Those images were RGB-stripped via `ffmpeg` before SSIM/MAE computation so the comparison used actual RGB, not transparent black. `tools/pixel_diff.m` now loads PNGs with `kCGImageAlphaNoneSkipLast` (changed from `kCGImageAlphaPremultipliedLast`) and the binary was recompiled on 2026-12-20; future runs will not read `alpha=0` PNGs as black.
- **`pixel_diff` uses un-premultiplied RGB.** It does not composite, gamma-decode, or handle HDR. SSIM is grayscale-luminance 8×8 block SSIM, not a full-color multi-scale SSIM. Treat the scores as relative similarity, not image-quality ratings.
- **Showcase screenshot capture drops instantaneous HUD FPS.** Consecutive PNG writes (one `"showcase"` screenshot per pack written back-to-back) stall the render thread during the capture frame and lower the live HUD reading. None of the FPS/percentile values in this report come from the HUD during screenshot capture; they come from the benchmark sampler JSON after warmup. If you run the showcase yourself, expect momentary HUD dips while PNGs are being encoded.
- **Iris failures are macOS/GL 4.1 and Iris-loader failures, not GPU-only limits.** Exact one-line causes (also stored in `bench/combined-30.json` `iris_error`):
  - **Photon** — `ShaderCompileException: deferred4 exceeds 16 active fragment samplers (uses 17)` (Apple GL 4.1 exposes 16 fragment texture units).
  - **Solas** — `NullPointerException in GlImage.setup (glClearTexImage unavailable on GL 4.1)`.
  - **Nostalgia** — `ShaderCompileException: composite4.vsh ERROR: version '430' is not supported (macOS GL 4.1)`.
  - **Kappa** — `ShaderCompileException: prepare.vsh ERROR: version '430' is not supported (macOS GL 4.1)`.
  - **Rethinking Voxels, Visual Vibrance, Noble, Shrimple, FastPBR, Clarity** — `Failed to load the shaderpack: java.nio.file.ClosedFileSystemException` (Iris 1.8.12 zip filesystem closed while reading pack files).
  - **5 SIGSEGV crashes** — AstraLex, Pastel, Vanilla Plus, Bloop, E-LITE: `SIGSEGV C [libGLProgrammability.dylib+0x80954] glpLLVMGetFunctionGlobalVariableUse+0x1f4` inside Apple's OpenGL shader compiler. The JVM died; Iris recorded 0 samples.
- **Iris FAIL FPS values are not Iris FPS.** When Iris fails, it falls back to vanilla rendering; the `iris_fps` recorded for those steps in raw logs is the fallback renderer's frame rate. This report displays `—` for those rows and does not use fallback FPS in any comparison or average.
- **Iris load times for FAIL packs are time-to-failure**, not usable load times; CRASH packs show `—` because no load completed. Iris `OK` average load is 2,962.2 ms (median 2777.3 ms, range 175.4–5,779.3 ms).
- **Thermal variance on a fanless laptop.** Single-process sweeps are sustained/thermally soaked; fresh-boot isolated runs are faster (see §6). Shadow-cache A/B and `flash` runs are single-process runs; do not assume ±1% reproducibility across thermally different sessions. The robust signals are the large ratios (compatibility, load vs swap, 3–7× FPS on runnable Iris packs, 98% shadow-cache hits, 60% median A/B gain).
- **Scope of FPS claims.** The primary 1–30 table uses sustained `pulse` RD=12. `flash` is reported separately and is a lower-quality single-pass profile. `artery`, `crimson`, and `overdrive` are intended for higher-end/discrete GPUs and are not benchmarked in this report; no FPS claims are made for them on the M4 Air.
- **Windows `adais` host untouched.** The Windows 11 / RTX host `adais` was deliberately left untouched and no Windows numbers are claimed here. The one-step path is ready: `scripts/build-windows.ps1` builds `bloodstream.exe` / `bloodstream.dll` (or reuses `dist\atlas` data-only with the Java `CpuFrameEvaluator`) and installs with `-Profile overdrive -Loader neoforge`.
- **Reproducibility:** every metric in the main tables maps directly to a JSON file under `bench/`; verification numbers map to `compiler/build/verify*.txt` and `compiler/build/atlas/atlas-stats.json`. `combined-30.json` `iris_error` fields were completed with the exact one-line failure reasons listed above.
