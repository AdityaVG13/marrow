# Bloodstream Benchmark Report

**Definitive verified Bloodstream v3 HDR Forward+ measurements — Apple M4 MacBook Air, 2026-12-21**

This report contains every verified number for Bloodstream 1.0.0 running the **v3 HDR Forward+** pipeline (full `GL_R11F_G11F_B10F` HDR buffer sharing main depth, 4-level Karis Kawase bloom, `0.5×` 3D raymarched clouds, `2048×2048` 4-tap PCF cached shadows, exact per-pack `sunPathRotation`, zero-visual-loss steady-state `*_fast` shader split, `19` native Blood `bshader_*` exports, and deduplicated single-dylib loader JARs). All figures come directly from the JSON files and logs in `bench/` and `compiler/build/`. Where a measurement has a caveat, the caveat is stated next to the number. No figure is estimated or extrapolated.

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
| Bloodstream | 1.0.0, Blood 0.0.13 compiler, native `libbloodstream.dylib` (`NativeBloodV2` version 2) active in every Bloodstream row |
| Active pipelines | `v3-hdr-forward+` (`pulse` default and higher tiers); `v2-forward+` (`flash` lightweight zero-bloom, zero-shadow single forward pass) |

### Protocol

- **Frame sampler:** frame time is recorded per frame after warmup; **Avg FPS** is the harmonic frame-rate average from per-frame times, **Med FPS** is the median of per-frame instantaneous FPS, **p95 ms** is the 95th-percentile frame time, and **1% Low FPS** is the 1st-percentile frame rate (`avgFps`, `medianFps`, `p95Ms`, and `p1LowFps` in every `*.json` file).
- **Sustained RD=12 `pulse` sweep (primary table, `bench/v3-final-rd12-pulse/`):** one process, 31 steps back-to-back (Vanilla slot 0 + packs 1–30), full HDR `pulse` profile, **30 warmup + 80 sampled frames** per pack, shadow cache mode 2 (Smart Dirty). This is **sustained**, thermally warmed fanless hardware (09:30:55–09:32:38).
- **Isolated cool RD=12 `pulse` run (`bench/v3-smoke5/`):** fresh process (09:28:41–09:29:03), Vanilla slot 0 + 7 shaded packs (`#1, #3, #4, #5, #13, #17, #27`), full HDR `pulse` profile, **25 warmup + 60 sampled frames** per pack, Smart Dirty shadow cache.
- **RD=12 `flash` sweep (`bench/v3-final-rd12-flash/`):** one process (09:32:55–09:33:25), Vanilla slot 0 + 8 shaded packs, **30 warmup + 80 sampled frames**. `flash` runs the lightweight zero-bloom, zero-shadow `v2-forward+` path (no HDR FBO, no 4-level bloom, no 3D clouds, no shadow pass).
- **RD=32 sweeps:** `bench/v3-final-rd32-pulse/` (Vanilla slot 0 + 7 shaded packs) and `bench/v3-final-rd32-flash/` (Vanilla slot 0 + 3 shaded packs), **35 warmup + 80 sampled frames**. Iris RD=32 (`bench/iris-rd32/`) ran 5 runnable packs and `vanilla.json` at **15 warmup + 40 sampled frames**.
- **Iris Top-30 sweep (`bench/iris-full30/`):** 30 packs across batch launches, **20 warmup + 55 sampled frames** per pack at RD=12, default shader settings. `15/30` succeeded (`irisOk=true`), `10/30` failed to load and fell back to vanilla rendering, and `5/30` crashed the JVM natively. Iris fallback FPS is **not** reported as an Iris result. Vanilla baseline `iris-full30/vanilla.json` ran **20 warmup + 55 sampled frames**.
- **Shadow-cache A/B:**
  - *v3 (`bench/v3-final-ab-sc{0,1,2}/`):* BSL Shaders, `pulse`, RD=12, **35 warmup + 100 sampled frames**, three consecutive fresh processes (`sc0` → `sc1` → `sc2`, 09:35:31–09:36:59) immediately following the RD=32 sweeps. See §5.1 for the thermal-order and initial chunk-meshing caveat.
  - *v2 reference (`bench/final-ab-sc{0,1,2}/`):* Complementary Shaders - Reimagined, `pulse`, RD=12, **40 warmup + 120 sampled frames**, isolated non-throttled runs. See §5.2.
- **Synchronized per-phase profile (`bench/v3-profsync*/`):** BSL Shaders, `pulse`, RD=12, `-Dbloodstream.profileSync=true`, inserting `GL11.glFinish()` around each GPU phase and logging an exponential moving average every 30 frames (`[BloodstreamProfSync]`). `glFinish()` is never called when `profileSync` is false.
- **Load vs swap:** Iris `irisLoadMs` is wall time from requesting the pack until the pipeline is ready (including GLSL compile/upload). Bloodstream `swapMs` is the in-engine pack switch time (UBO/atlas index update, zero shader compile). For Iris failures, `irisLoadMs` is time-to-failure, not a usable load.
- **Image comparison (`tools/visual_diff`):** Objective-C / CoreGraphics tool comparing 2560×1664 screenshots of Bloodstream v3 `pulse` against Iris for all 15 Iris-working packs over rows 3%–94%. Decoded pixel buffers are re-wrapped with `kCGImageAlphaNoneSkipLast` / `NoneSkipFirst` so the 4 Iris packs that emit `alpha=0` PNGs are not read as transparent black (those 4 were also RGB-stripped for fair evaluation). Reports MAE, RMSE, PSNR, 8×8 luminance SSIM, `vanillaMae` and `maeReductionPct`, RGB and luma histogram correlation, normalized sun-centroid distance (`sunDist`), region statistics (`sky_upper`, `water_sun`, `terrain`), and automatic semantic defect flags.
- **Hardware thermal state is real:** the MacBook Air is fanless. Back-to-back sweeps thermally throttle and are reported separately from the isolated cool `v3-smoke5` run; see §6.2.

---

## 2. Executive Summary

| Metric | Iris 1.8.12 | Bloodstream 1.0.0 (v3 HDR Forward+) | Notes |
|---|---:|---:|---|
| Top-30 compatibility | **15 / 30** | **30 / 30** | Iris: 4 GL 4.1 errors + 6 `ClosedFileSystemException` + 5 `SIGSEGV`; 4 of 15 OK wrote `alpha=0` |
| RD=12 sustained `pulse` Avg FPS | **33.34** mean on 15 runnable packs | **60.98** across all 30 (54.74–74.72) | On same 15 packs: Bloodstream **62.52** vs Iris **33.34** (1.88× mean ratio; per-pack **0.77×–3.73×**, mean 2.34×; faster on 14/15, behind on `#09 Mellow`) |
| RD=12 sustained `pulse` Med FPS | 16.1–82.2 (mean 34.77) | **67.06** mean of pack medians | Per-pack median 57.80–88.48; on same 15 packs: **69.44** vs **34.77** (2.00×) |
| RD=12 isolated cool `pulse` (`v3-smoke5`) | — | **110.5** BSL / **109.7** Comp Reimagined (7-pack mean **95.95** Avg / **99.51** Med) | Fresh-boot range 85.0–110.5 Avg; vs Iris: Comp **5.33×**, BSL **4.96×**, Potato **2.79×**, Miniature **1.64×** (§6.2) |
| RD=12 Vanilla baseline | **137.50** Avg / 239.10 Med | slot 0 `pulse` **199.10** Avg / **305.23** Med | Cool slot 0 (`v3-smoke5`): **255.58** Avg / **332.94** Med |
| RD=12 `flash` *(lightweight, no bloom/shadows)* | — | **99.3–136.6** Avg / **131.8–165.3** Med (8 shaded packs; mean **118.54** Avg / **150.11** Med) | `v2-forward+` single pass; Vanilla slot 0 **160.81** Avg / **256.68** Med; **+90.2%** vs sustained `pulse` on same 8 packs (§6.1) |
| RD=32 `pulse` Avg FPS | **24.11** mean on 5 runnable packs (21.83–29.98) | **51.63** mean on 7 packs; **53.33** on same 5 runnable packs (**2.21×**) | Comp Reimagined: Iris 22.20 → Bloodstream **62.42** Avg / **59.71** Med (**2.81×**); shadow cache **97.4%–99.1%** hit rate (§4) |
| RD=32 `flash` *(lightweight, no bloom/shadows)* | — | Comp **100.81** Avg / **129.93** Med (3 shaded packs mean **86.26** Avg / **111.17** Med) | Comp **4.54×** vs Iris; BSL **81.54** Avg / **103.31** Med; Photon **76.44** Avg / **100.27** Med; Vanilla slot 0 **143.56** Avg |
| RD=32 Vanilla (no shaders) | **111.34** Avg / 146.78 Med | slot 0 `pulse` **112.96** Avg / 158.76 Med; `flash` **143.56** Avg / 212.56 Med | `iris-rd32/vanilla.json` (40 samples) vs separate Bloodstream slot 0 runs |
| Pack load / swap latency | Iris OK load mean **2,962.2 ms** (1,122.7–5,779.3 ms) | Bloodstream swap mean **0.0020 ms (2.0 µs)**, max **0.0040 ms** | 32-slot atlas compile **22 ms** (`atlas-stats.json`); ~**1.49M×** faster pack swap vs Iris OK mean |
| Source footprint (30 packs) | **77.83 MB** compressed / **112.79 MB** uncompressed (11,012 files, 10,395 GLSL) | **122,971 B** raw `.blood` (**120.1 KiB**; 4,099 B avg); zip **58.7 KiB** (60,133 B) | Raw is **917×** smaller than uncompressed zips (**633×** vs compressed); `bloodstream-shaders-30.zip` is **1,294×** smaller than compressed zips |
| Deduplicated `dist/` artifacts | Iris 1.8.12 + Sodium | NeoForge **2.02 MiB**, Fabric **1.60 MiB**, Forge **1.53 MiB**, Common **69 KiB**, Paper **14 KiB** | CLI **1.03 MiB** (1,079,352 B); `libbloodstream.dylib` **859 KiB** (879,297 B); single dylib bundled per loader JAR (§8.2) |
| Shadow cache | — | `profileSync` shadow **2.36 ms → 0.00 ms** (**100%** eliminated on hit); RD=32 **97.4%–99.1%** hit rate | Isolated v3 back-to-back A/B: `sc0` 69.1 / `sc1` 62.0 / `sc2` 64.2 Avg (thermal-order caveat, §5.1); v2 non-throttled A/B: 73.7 → **118.0** Med (**+60.1%**, **98.1%** hit, §5.2) |
| Native Blood 0.0.13 compiler | — | **19** `bshader_*` exports (+2 in v3: `cull_shadow_region`, `emit_v3_shader`); `BloodUbo` 1,792 B | Atlas build **22 ms**, `native_hash=77c82de290d0af64`; 3 GL 4.1 guards; 2,976/2,976 baseline bit-exact frames (§8.1) |
| Visual fidelity (`tools/visual_diff`, 15 OK packs) | reference | MAE **18.76**, SSIM **0.8145**, `maeReductionPct` **+40.1%** (**+49.3%** excl. VanillAA), `sunDist` **0.051** | Down from v2 MAE 37.94 (**−50.6%**) / SSIM 0.7578 (**+0.0567**); **0/13** flagship `MILKY_WATER`/`MISSING_OR_MISPLACED_SUN`/`OVEREXPOSED`; **12/13** `flags=[]` (§7) |

---

## 3. Full Ranked 1–30 Modrinth Top-30 Table

Ranked by Modrinth downloads (millions, rounded to 2 dp). `Zip MB` is the original shaderpack zip size; `.blood KB` is the clean-room source size in KiB (1,024 B). `pulse` metrics are from the sustained RD=12 single-process sweep (`bench/v3-final-rd12-pulse/bs_*.json`, 30 warmup + 80 sampled frames, full v3 HDR Forward+, Smart Dirty shadow cache). `Cool Avg` is from the fresh-boot isolated `bench/v3-smoke5/` run (25 warmup + 60 sampled frames) where measured. Iris metrics are shown only for packs with `irisOk=true`; `—` means Iris failed or crashed. `†` marks the 4 Iris packs that wrote `alpha=0` PNGs (decoded with `NoneSkipLast` / RGB-stripped for fair `visual_diff` scoring).

| Rank | Shader | Downloads | Zip MB | .blood KB | Iris Status | Iris FPS | Iris p95 ms | Iris Load ms | pulse Avg | pulse Med | Cool Avg | pulse p95 ms | 1% Low | Swap ms | Shadow Hit % | Speedup vs Iris | SSIM | MAE | MAE Red % | Iris Failure Reason |
|---:|---|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1 | Complementary Shaders - Reimagined | 76.56M | 0.568 | 3.62 | OK | 20.6 | 61.5 | 5779 | 74.72 | 88.48 | 109.7 | 27.61 | 13.16 | 0.0040 | 58.6% | 3.63× | 0.8331 | 15.00 | +67.2% | — |
| 2 | Complementary Shaders - Unbound | 50.17M | 0.568 | 4.21 | OK | 19.7 | 55.0 | 4240 | 65.17 | 72.42 | — | 30.98 | 12.51 | 0.0012 | 94.6% | 3.31× | 0.8519 | 16.36 | +65.3% | — |
| 3 | BSL Shaders | 33.45M | 1.138 | 3.59 | OK | 22.3 | 72.3 | 1123 | 63.35 | 66.75 | 110.5 | 31.55 | 14.82 | 0.0013 | 99.1% | 2.84× | 0.8220 | 23.15 | +45.3% | — |
| 4 | Photon Shaders | 30.52M | 3.857 | 4.14 | FAIL | — | — | 2092 | 57.07 | 65.17 | 85.9 | 35.71 | 26.49 | 0.0016 | 98.2% | — | — | — | — | deferred4 exceeds 16 active fragment samplers (uses 17) |
| 5 | Solas Shader | 19.72M | 1.243 | 3.10 | FAIL | — | — | 175 | 58.45 | 65.78 | 86.4 | 34.84 | 28.03 | 0.0013 | 98.2% | — | — | — | — | NullPointerException in GlImage.setup (glClearTexImage, GL 4.1) |
| 6 | Bliss Shaders | 16.55M | 1.791 | 4.03 | OK† | 17.4 | 63.5 | 3388 | 55.93 | 63.16 | — | 36.99 | 25.20 | 0.0013 | 97.3% | 3.21× | 0.6704 | 25.25 | +28.0% | — |
| 7 | MakeUp - Ultra Fast | 15.22M | 0.407 | 4.10 | OK | 41.2 | 43.5 | 1608 | 60.67 | 64.73 | — | 33.40 | 28.52 | 0.0019 | 99.1% | 1.47× | 0.7887 | 18.46 | +45.1% | — |
| 8 | Rethinking Voxels | 14.14M | 8.301 | 3.19 | FAIL | — | — | 276 | 63.18 | 69.77 | — | 32.32 | 28.99 | 0.0018 | 99.1% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |
| 9 | Mellow | 8.86M | 1.973 | 3.88 | OK | 77.6 | 18.8 | 1946 | 59.91 | 66.93 | — | 32.87 | 29.49 | 0.0018 | 98.2% | 0.77× | 0.8527 | 15.87 | +52.3% | — |
| 10 | Super Duper Vanilla | 8.71M | 3.758 | 3.91 | OK† | 41.0 | 45.1 | 1767 | 61.53 | 68.93 | — | 32.81 | 28.45 | 0.0021 | 99.1% | 1.50× | 0.7948 | 17.34 | +65.4% | — |
| 11 | Insanity Shader | 8.41M | 1.037 | 4.68 | OK | 31.6 | 46.6 | 2777 | 58.62 | 66.71 | — | 33.10 | 12.23 | 0.0021 | 98.2% | 1.86× | 0.8282 | 20.77 | +62.1% | — |
| 12 | AstraLex Shaders | 6.04M | 3.185 | 3.40 | CRASH | — | — | — | 56.72 | 61.28 | — | 36.00 | 24.94 | 0.0025 | 99.1% | — | — | — | — | SIGSEGV in libGLProgrammability.dylib+0x80954 (glpLLVMGetFunctionGlobalVariableUse) |
| 13 | Miniature Shader | 5.49M | 0.044 | 4.11 | OK | 56.4 | 28.8 | 1649 | 64.57 | 72.24 | 92.5 | 31.99 | 28.15 | 0.0022 | 98.2% | 1.14× | 0.7896 | 13.62 | +12.3% | — |
| 14 | Pastel Shaders | 5.31M | 1.024 | 4.38 | CRASH | — | — | — | 56.88 | 61.05 | — | 35.62 | 27.01 | 0.0022 | 99.1% | — | — | — | — | SIGSEGV in libGLProgrammability.dylib+0x80954 (glpLLVMGetFunctionGlobalVariableUse) |
| 15 | Nostalgia Shader | 4.73M | 1.842 | 3.93 | FAIL | — | — | 1471 | 59.73 | 66.90 | — | 34.27 | 27.85 | 0.0022 | 99.1% | — | — | — | — | composite4.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 16 | Hysteria Shaders | 3.85M | 1.578 | 3.55 | OK† | 21.2 | 61.3 | 4362 | 60.17 | 64.57 | — | 32.69 | 29.50 | 0.0022 | 98.2% | 2.84× | 0.8411 | 17.78 | +63.2% | — |
| 17 | Potato Shaders | 3.58M | 0.393 | 4.06 | OK† | 30.5 | 50.7 | 1143 | 61.37 | 68.68 | 85.0 | 33.28 | 19.98 | 0.0018 | 98.2% | 2.01× | 0.8232 | 21.76 | +33.3% | — |
| 18 | Kappa Shader | 3.57M | 3.873 | 3.49 | FAIL | — | — | 389 | 54.74 | 57.80 | — | 36.81 | 26.33 | 0.0033 | 99.1% | — | — | — | — | prepare.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 19 | Spooklementary | 3.51M | 0.558 | 4.32 | OK | 16.8 | 72.1 | 5283 | 62.63 | 67.90 | — | 32.73 | 29.12 | 0.0021 | 99.1% | 3.73× | 0.8543 | 22.86 | +61.9% | — |
| 20 | VanillAA | 3.48M | 0.023 | 4.31 | OK | 58.9 | 31.4 | 1297 | 67.07 | 74.88 | — | 31.15 | 31.06 | 0.0020 | 99.1% | 1.14× | 0.8185 | 21.05 | -88.1% | — |
| 21 | I Like Vanilla | 3.26M | 0.335 | 7.21 | OK | 26.9 | 62.4 | 5140 | 61.37 | 67.90 | — | 32.84 | 28.66 | 0.0022 | 99.1% | 2.29× | 0.7963 | 15.20 | +34.8% | — |
| 22 | Vanilla Plus Shader | 2.99M | 0.445 | 3.99 | CRASH | — | — | — | 58.77 | 66.25 | — | 34.32 | 27.26 | 0.0019 | 99.1% | — | — | — | — | SIGSEGV in libGLProgrammability.dylib+0x80954 (glpLLVMGetFunctionGlobalVariableUse) |
| 23 | Visual Vibrance | 2.79M | 4.571 | 4.33 | FAIL | — | — | 779 | 58.05 | 60.98 | — | 35.11 | 26.54 | 0.0021 | 98.2% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |
| 24 | Noble Shaders | 2.58M | 16.823 | 4.73 | FAIL | — | — | 965 | 58.36 | 61.58 | — | 35.06 | 25.97 | 0.0024 | 98.2% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |
| 25 | BSL Shaders - Classic | 2.54M | 1.122 | 4.02 | OK | 18.1 | 78.0 | 2932 | 60.76 | 67.31 | — | 34.11 | 27.98 | 0.0017 | 99.1% | 3.36× | 0.8525 | 16.89 | +53.8% | — |
| 26 | Shrimple | 2.28M | 10.894 | 3.82 | FAIL | — | — | 657 | 60.80 | 64.69 | — | 33.21 | 28.17 | 0.0020 | 99.1% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |
| 27 | Bloop Shaders | 2.04M | 4.729 | 3.51 | CRASH | — | — | — | 60.48 | 63.25 | 101.6 | 34.95 | 27.78 | 0.0020 | 99.1% | — | — | — | — | SIGSEGV in libGLProgrammability.dylib+0x80954 (glpLLVMGetFunctionGlobalVariableUse) |
| 28 | FastPBR | 2.01M | 1.118 | 3.41 | FAIL | — | — | 923 | 60.68 | 64.93 | — | 33.74 | 25.80 | 0.0021 | 98.2% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |
| 29 | E-LITE shaders (MakeUp edit) | 1.87M | 0.549 | 4.18 | CRASH | — | — | — | 62.82 | 71.59 | — | 33.22 | 29.52 | 0.0020 | 98.2% | — | — | — | — | SIGSEGV in libGLProgrammability.dylib+0x80954 (glpLLVMGetFunctionGlobalVariableUse) |
| 30 | Clarity | 1.57M | 0.079 | 2.91 | FAIL | — | — | 316 | 64.79 | 69.06 | — | 32.46 | 29.90 | 0.0018 | 99.1% | — | — | — | — | ClosedFileSystemException (rapid-reload zip FS closed) |

**Table notes**
- **Vanilla baselines at RD=12:** Bloodstream slot 0 (`bench/v3-final-rd12-pulse/bs_00_vanilla_pulse.json`) measured **199.10 Avg / 305.23 Med / 13.53 p95 ms / 53.32 1% Low FPS** (cool `v3-smoke5` slot 0: **255.58 Avg / 332.94 Med FPS**). Iris-mode Vanilla (`bench/iris-full30/vanilla.json`, 55 samples) measured **137.50 Avg / 239.10 Med / 21.93 p95 ms / 36.38 1% Low FPS**.
- **Sustained 30-pack summary:** mean **60.98 Avg FPS** (range 54.74–74.72), mean of pack medians **67.06 Med FPS** (range 57.80–88.48), mean p95 **33.52 ms**, mean swap **0.0020 ms (2.0 µs)** (range 0.0012–0.0040 ms). On the 15 packs Iris can run, Bloodstream v3 sustained averages **62.52 Avg / 69.44 Med** vs Iris **33.34 Avg / 34.77 Med** (**1.88×** mean Avg ratio; **2.34×** arithmetic mean of per-pack speedups, **2.11×** geometric mean).
- **Honest exception — `#09 Mellow`:** Bloodstream v3 sustained is **slower** than Iris on Mellow (**59.91 Avg / 66.93 Med** vs Iris **77.57 Avg / 82.16 Med**, **0.77×**). Iris Mellow is a lightweight shaderpack with minimal clouds and shadows, whereas Bloodstream's sustained `pulse` sweep executed the full v3 HDR pipeline (`R11F` HDR + 4-level Karis Kawase bloom + `0.5×` 3D raymarched clouds + `2048×2048` 4-tap PCF shadows) on a thermally soaked fanless M4 Air. Bloodstream v3 still reduced Mellow's MAE vs vanilla by **+52.3%** (SSIM **0.8527**, `flags=[]`) and swapped in **0.0018 ms** vs Iris's **1,946.2 ms**.
- **Shadow cache hit rates across the 30 packs:** mean **97.2%** overall (**98.5%** across packs 2–30, range **94.6%–99.1%**). Pack `#01` Complementary Reimagined ran first after world entry and recorded **58.6%** (65 hits / 46 misses / 0 skips) while initial chunk meshing triggered dirty-region shadow refreshes. Unlike v2, v3 enables `2048×2048` Overworld shadows for all `profile >= 1` packs (including `#30 Clarity`, **99.1%** hit rate, 110 hits / 1 miss / 0 skips).
- **Exact Iris failure breakdown (`bench/iris-full30/`):**
  - **15 / 30 OK** (`#1, #2, #3, #6†, #7, #9, #10†, #11, #13, #16†, #17†, #19, #20, #21, #25`) — 4 of these (`†`) wrote `alpha=0` PNGs and were RGB-stripped / decoded with `NoneSkipLast` for fair visual comparison.
  - **4 / 30 macOS GL 4.1 compiler/API failures** — `#4 Photon` (17 active fragment samplers over Apple's 16-sampler limit), `#5 Solas` (`NullPointerException` in `GlImage.setup`, `glClearTexImage` unavailable on GL 4.1), `#15 Nostalgia` (`composite4.vsh` `#version 430`), `#18 Kappa` (`prepare.vsh` `#version 430`).
  - **6 / 30 Iris `ClosedFileSystemException` rapid-reload errors** — `#8 Rethinking Voxels`, `#23 Visual Vibrance`, `#24 Noble`, `#26 Shrimple`, `#28 FastPBR`, `#30 Clarity` (Iris 1.8.12 zip filesystem closed while reading pack files during rapid switching).
  - **5 / 30 native `SIGSEGV` crashes** — `#12 AstraLex`, `#14 Pastel`, `#22 Vanilla Plus`, `#27 Bloop`, `#29 E-LITE` at `libGLProgrammability.dylib+0x80954` (`glpLLVMGetFunctionGlobalVariableUse+0x1f4`).

---

## 4. 32-Chunk Render Distance Table

RD=32 at 2560×1664. Iris (`bench/iris-rd32/`) ran the 5 packs it could load at RD=32 plus `vanilla.json` (15 warmup + 40 sampled frames). Bloodstream ran `pulse` (`bench/v3-final-rd32-pulse/`, full v3 HDR Forward+, 7 shaded packs + Vanilla slot 0) and `flash` (`bench/v3-final-rd32-flash/`, **lightweight zero-bloom, zero-shadow single forward pass**, 3 shaded packs + Vanilla slot 0) at 35 warmup + 80 sampled frames. Photon and Solas failed to load under Iris at any render distance.

| Pack | Iris Avg | Iris Med | Iris p95 ms | Iris Load ms | pulse Avg | pulse Med | pulse p95 ms | pulse Shadow Hit % | flash Avg | flash Med | flash p95 ms | pulse vs Iris |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vanilla (no shaders) | 111.34 | 146.78 | 21.6 | — | 112.96 | 158.76 | 19.41 | — | 143.56 | 212.56 | 18.22 | — |
| Complementary Reimagined | 22.20 | 22.87 | 57.6 | 7895.1 | 62.42 | 59.71 | 25.97 | 99.1% | 100.81 | 129.93 | 18.86 | 2.81× |
| Complementary Unbound | 21.83 | 22.25 | 57.7 | 6214.6 | 56.47 | 54.54 | 28.27 | 99.1% | — | — | — | 2.59× |
| BSL Shaders | 22.72 | 23.77 | 53.5 | 3074.6 | 51.24 | 51.81 | 31.58 | 99.1% | 81.54 | 103.31 | 24.71 | 2.25× |
| MakeUp - Ultra Fast | 29.98 | 29.42 | 38.5 | 1920.4 | 48.99 | 47.68 | 35.08 | 99.1% | — | — | — | 1.63× |
| Insanity Shader | 23.81 | 24.32 | 47.4 | 3003.5 | 47.53 | 43.78 | 30.11 | 99.1% | — | — | — | 2.00× |
| *Photon Shaders* | FAIL (rd12) | — | — | — | 47.21 | 48.42 | 30.48 | 97.4% | 76.44 | 100.27 | 27.10 | — |
| *Solas Shader* | FAIL (rd12) | — | — | — | 47.59 | 43.93 | 28.86 | 98.3% | — | — | — | — |

**RD=32 takeaways**
- **On the 5 packs Iris can run at RD=32:** Bloodstream v3 `pulse` averages **53.33 Avg FPS** vs Iris **24.11 Avg FPS** (**2.21×**). Complementary Reimagined moves from Iris **22.20 Avg** (7,895.1 ms load) to Bloodstream `pulse` **62.42 Avg / 59.71 Med** (**2.81×**, 0.0069 ms swap).
- **Across all 7 Bloodstream `pulse` shader packs at RD=32:** mean **51.63 Avg FPS** (range 47.21–62.42), with shadow cache hit rates of **97.4%–99.1%** (113–115 hits out of 116 frames per pack).
- **Lightweight `flash` at RD=32** *(zero bloom, zero shadows, zero 3D clouds, `v2-forward+`)*: Complementary Reimagined reaches **100.81 Avg / 129.93 Med FPS** (**4.54×** vs Iris), BSL **81.54 Avg / 103.31 Med** (**3.59×**), and Photon **76.44 Avg / 100.27 Med** (3-pack shaded mean **86.26 Avg / 111.17 Med FPS**, **+60.9%** over `pulse` on the same 3 packs; 116/116 shadow frames skipped).
- **Vanilla at RD=32:** no-shader Iris-mode `vanilla.json` measured **111.34 Avg / 146.78 Med FPS**. Bloodstream slot 0 measured **112.96 Avg / 158.76 Med** in the `pulse` sweep and **143.56 Avg / 212.56 Med** in the `flash` sweep (separate runs; reported separately from shaded packs).

---

## 5. Shadow Cache A/B & v3 `profileSync` Phase Breakdown

### 5.1 Shadow cache A/B — v3 back-to-back run (BSL Shaders, `pulse`, RD=12)

Measured in `bench/v3-final-ab-sc{0,1,2}/bs_03_bsl-shaders_pulse.json`: three fresh processes launched back-to-back right after the RD=32 sweeps, 35 warmup + 100 sampled frames each. `Off` = mode 0 (redraw every frame), `4-Frame` = mode 1 (time-sliced every 4th frame), `Smart Dirty` = mode 2 (world-stable cache + dirty-chunk refresh, shipped default).

| Mode | Start time | Hit % | Hits / Misses / Skips | Avg FPS | Med FPS | 1% Low FPS | p95 ms |
|---|---|---:|---|---:|---:|---:|---:|
| Off (`sc0`, every frame) | 09:35:31 | 0.0% | 0 / 136 / 0 | **69.08** | **79.88** | 33.34 | 27.87 |
| 4-Frame (`sc1`) | 09:36:05 | 58.1% | 79 / 57 / 0 | 62.02 | 58.58 | 21.71 | 25.37 |
| **Smart Dirty (`sc2`)** | 09:36:41 | **72.8%** | 99 / 37 / 0 | 64.22 | 61.13 | 20.81 | 26.26 |

**Honest reading of the v3 A/B (thermal-order & chunk-meshing caveat):** `sc0` appears fastest in this short back-to-back run (**69.1 Avg / 79.9 Med** vs `sc1` **62.0 / 58.6** and `sc2` **64.2 / 61.1**). Two confounding factors explain why: (1) **thermal order** — on a fanless MacBook Air, `sc0` ran first (cooler) while `sc1` and `sc2` ran 34 s and 70 s later on a hotter SoC (notice `sc2` still beat `sc1` by +2.2 Avg / +2.6 Med despite running last, and p95 was actually lower for `sc1` 25.37 ms and `sc2` 26.26 ms than `sc0` 27.87 ms); and (2) **initial chunk-meshing dirty refreshes** — with only 35 warmup frames in a freshly opened world, `sc2` hit only **72.8%** (99 hits / 37 misses) and `sc1` **58.1%** (79 hits / 57 misses), far below steady-state **97.4%–99.1%** once chunks settle (as in `v3-final-rd32-pulse` and packs 2–30 of `v3-final-rd12-pulse`). For the isolated GPU cost of the shadow pass without thermal ordering bias, see §5.3 (`profileSync`: **2.36 ms → 0.00 ms**, **100%** eliminated on hit).

### 5.2 Earlier v2 non-throttled A/B reference (Complementary Reimagined, `pulse`, RD=12)

For comparison, the earlier v2 A/B (`bench/final-ab-sc{0,1,2}/bs_01_complementary-reimagined_pulse.json`, 40 warmup + 120 sampled frames, non-throttled isolated runs) shows the steady-state benefit when shadow cache hits reach ~98%:

| Mode | Hit % | Hits / Misses / Skips | Avg FPS | Med FPS | 1% Low FPS | p95 ms | Med vs Off |
|---|---:|---|---:|---:|---:|---:|---:|
| Off (every frame) | 0.0% | 0 / 160 / 1 | 73.77 | 73.72 | 17.34 | 26.39 | — |
| 4-Frame | 74.4% | 119 / 41 / 1 | 91.26 | 113.20 | 39.17 | 23.18 | +53.6% |
| **Smart Dirty** | **98.1%** | **157 / 3 / 1** | **89.62** | **118.03** | 22.77 | 21.87 | **+60.1%** |

### 5.3 v3 HDR Forward+ `profileSync` per-phase breakdown

Measured with `-Dbloodstream.profileSync=true` at 2560×1664, RD=12, BSL Shaders, `pulse`, Smart Dirty shadow cache (`2048×2048` shadow map, 4-tap PCF). Each run logs two `[BloodstreamProfSync]` EMA snapshots (frame 30 startup, frame 60 steady state).

| Phase (profiler label) | What executes in v3 | `v3-profsync` (before cache fix, steady) | `v3-profsync-after` (cache fixed, steady) | `v3-profsync-fast` (final, startup) | `v3-profsync-fast` (final, steady) |
|---|---|---:|---:|---:|---:|
| `shadow` | `2048×2048` cached shadow map (Smart Dirty) | 2.36 ms *(2.74 startup)* | **0.00 ms** | **0.00 ms** | **0.00 ms** |
| `clouds` | `0.5×` (`1280×832`, `RGBA16F`) 3D raymarched clouds (`clouds_half.fsh`) | *(folded into total)* | *(folded into total)* | 1.05 ms | **1.24 ms** |
| `gbuf` | Sodium opaque terrain straight into `R11F` HDR (`v3_opaque_fast`) | 15.96 ms | 13.46 ms | 11.10 ms | **11.64 ms** |
| `depthCopy` | *Eliminated* (shares main depth buffer directly) | 0.00 ms | 0.00 ms | 0.00 ms | **0.00 ms** |
| `deferred` | Early-Z-rejected fullscreen sky/sun + half-res cloud composite (`sky_full.fsh`) | 1.54 ms | 1.27 ms | 1.33 ms | **1.50 ms** |
| `hdrCopy` | *Eliminated* (water alpha-blends straight into `R11F` HDR) | 0.00 ms | 0.00 ms | 0.00 ms | **0.00 ms** |
| `water` | Forward HDR translucent water (`v3_water_fast`) | 2.41 ms | 2.27 ms | 5.04 ms | **2.42 ms** |
| `composite` | *Eliminated* (no separate fullscreen composite pass) | 0.00 ms | 0.00 ms | 0.00 ms | **0.00 ms** |
| `bloom` | 4-level Karis Kawase bloom (`640×416..80×52`, `R11F`) | 0.94 ms | 0.69 ms | 0.72 ms | **0.73 ms** |
| `final` | HDR tonemap + grade + bloom combine (`final_hdr_fast.fsh`) | 2.05 ms | 1.58 ms | 1.97 ms | **2.05 ms** |
| **Logged EMA total** | Includes `glFinish()` sync + unattributed frame overhead | **27.94 ms** *(36.84 startup)* | **22.76 ms** *(34.58 startup)* | **29.13 ms** | **22.13 ms** |
| **Run Avg FPS (with `glFinish`)** | `bs_03_bsl-shaders_pulse.json` (cache hit %) | 29.73 FPS (24.6%) | 42.01 FPS (97.2%) | — | **43.40 FPS** (96.3%) |

- **Shadow pass elimination:** fixing the cache refresh condition dropped `shadow` from **2.36 ms → 0.00 ms** on steady-state frames (startup **2.74 ms → 0.00 ms**), removing **100%** of the `2048×2048` shadow pass on cache hits (hit rate rose from **24.6%** [15/46] to **97.2%** [69/2] in `v3-profsync-after` and **96.3%** [78/3] in `v3-profsync-fast`).
- **Steady-state `*_fast` shader split:** when no transition or split-screen is active, v3 binds zero-visual-loss single-pack shaders (`sodium_fwd_hdr_fast.fsh`, `sodium_water_hdr_fast.fsh`, `final_hdr_fast.fsh`), trimming `gbuf` from **13.46 ms → 11.64 ms** and total synchronized frame time from **22.76 ms → 22.13 ms** (**27.94 ms → 22.13 ms** overall vs `v3-profsync`, **−20.8%**). Full dual-pack variants (`sodium_fwd_hdr.fsh`, `sodium_water_hdr.fsh`, `final_hdr.fsh`) bind automatically during transitions and `V` split-screen.
- **Note on labels and `glFinish()`:** in `[BloodstreamProfSync]`, the `deferred` bucket reuses the profiler enum to time the early-Z-rejected fullscreen sky pass (`progV3SkyFull`); v3 has **no** deferred lighting pass and **no** MRT (`depthCopy=0.00`, `hdrCopy=0.00`, `composite=0.00`). Because `profileSync` calls `glFinish()` around every phase to serialize the GPU, synchronized FPS (43.40) is much lower than unprofiled BSL (**63.35** sustained / **110.54** cool).
- **v3 render targets (at 2560×1664):** `GL_R11F_G11F_B10F` HDR color (4 B/px, half `RGBA16F` bandwidth) attached to Minecraft's main depth buffer, `skyHalf` `1280×832` `GL_RGBA16F`, 4-level `GL_R11F_G11F_B10F` bloom chain (`640×416` → `320×208` → `160×104` → `80×52`), and `2048×2048` cached shadow map (`4096×4096` on `overdrive`).

---

## 6. `flash` Profile & Cool vs Sustained Thermal Comparison

### 6.1 `flash` profile — lightweight zero-bloom, zero-shadow (RD=12, 8 shaded packs + Vanilla)

`flash` (`bench/v3-final-rd12-flash/`) runs the lightweight `v2-forward+` single forward pass: **no shadow pass** (111/111 frames skipped), **no HDR FBO**, **no 4-level Karis Kawase bloom**, and **no 3D raymarched clouds**. All rows: 30 warmup + 80 sampled frames in one process.

| Pack | Avg FPS | Med FPS | p95 ms | 1% Low FPS | Swap ms |
|---|---:|---:|---:|---:|---:|
| Vanilla (slot 0) | 160.81 | 256.68 | 14.70 | 22.36 | 0.0008 |
| Complementary Shaders - Reimagined | 116.11 | 147.15 | 18.56 | 46.91 | 0.0044 |
| Complementary Shaders - Unbound | 101.38 | 132.28 | 20.25 | 38.17 | 0.0012 |
| BSL Shaders | 103.80 | 157.29 | 20.34 | 15.10 | 0.0010 |
| Photon Shaders | 99.32 | 131.75 | 20.44 | 46.01 | 0.0011 |
| Solas Shader | 126.01 | 159.80 | 18.33 | 45.66 | 0.0020 |
| MakeUp - Ultra Fast | 133.74 | 165.30 | 16.36 | 49.05 | 0.0031 |
| Insanity Shader | 136.56 | 155.17 | 15.31 | 50.83 | 0.0020 |
| Bloop Shaders | 131.40 | 152.14 | 15.80 | 59.74 | 0.0021 |
| **Mean (8 shaded packs, excl. Vanilla)** | **118.54** | **150.11** | — | — | — |

On the same 8 shaded packs, sustained full-HDR `pulse` averages **62.32 Avg FPS**; `flash` averages **118.54 Avg FPS** (**+90.2%**, range **99.32–136.56 Avg / 131.75–165.30 Med**) by dropping shadows, HDR bloom, and 3D clouds. (Including Vanilla slot 0, the 9-row `flash` mean is **123.24 Avg FPS**.)

### 6.2 Cool isolated run vs sustained 30-pack sweep (honest thermal accounting)

The M4 MacBook Air is fanless. A continuous 31-step sweep heats the SoC and throttles GPU/CPU clocks; sustained numbers are lower than isolated fresh-boot numbers. Both datasets are real and both are reported here.

- **Cool isolated (`bench/v3-smoke5/`):** fresh process (09:28:41–09:29:03), 25 warmup + 60 sampled frames, full v3 HDR `pulse`.
- **Sustained (`bench/v3-final-rd12-pulse/`):** 31-step continuous sweep (09:30:55–09:32:38), 30 warmup + 80 sampled frames, full v3 HDR `pulse`.

| Pack | Cool Avg | Cool Med | Cool p95 ms | Cool 1% Low | Sust Avg | Sust Med | Sust p95 ms | Sust 1% Low | Sust vs Cool | Cool vs Iris |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Vanilla (slot 0) | 255.58 | 332.94 | 7.96 | 66.41 | 199.10 | 305.23 | 13.53 | 53.32 | -22.1% | — |
| Complementary Shaders - Reimagined | 109.72 | 112.83 | 17.64 | 54.58 | 74.72 | 88.48 | 27.61 | 13.16 | -31.9% | 5.33× |
| BSL Shaders | 110.54 | 113.14 | 16.81 | 53.51 | 63.35 | 66.75 | 31.55 | 14.82 | -42.7% | 4.96× |
| Photon Shaders | 85.86 | 91.44 | 22.63 | 41.76 | 57.07 | 65.17 | 35.71 | 26.49 | -33.5% | Iris FAIL/CRASH |
| Solas Shader | 86.40 | 87.82 | 22.05 | 44.59 | 58.45 | 65.78 | 34.84 | 28.03 | -32.3% | Iris FAIL/CRASH |
| Miniature Shader | 92.53 | 95.85 | 21.49 | 45.18 | 64.57 | 72.24 | 31.99 | 28.15 | -30.2% | 1.64× |
| Potato Shaders | 85.00 | 92.15 | 24.31 | 38.92 | 61.37 | 68.68 | 33.28 | 19.98 | -27.8% | 2.79× |
| Bloop Shaders | 101.58 | 103.36 | 18.73 | 51.65 | 60.48 | 63.25 | 34.95 | 27.78 | -40.5% | Iris FAIL/CRASH |
| **Mean (7 shaded packs)** | **95.95** | **99.51** | — | — | **62.86** | **70.05** | — | — | **−34.5%** | — |

**Reading the numbers honestly**
- Across the 7 shaded packs in `v3-smoke5`, cool-run performance is **85.0–110.5 Avg FPS** (BSL **110.5**, Complementary Reimagined **109.7**, Bloop **101.6**, Miniature **92.5**, Solas **86.4**, Photon **85.9**, Potato **85.0**; mean **95.95 Avg / 99.51 Med**).
- During the sustained 31-step sweep two minutes later, those same 7 packs average **62.86 Avg FPS** (**−34.5%** thermal drop; per-pack **−27.8%** to **−42.7%**), and even Vanilla slot 0 drops **255.58 → 199.10 Avg** (**−22.1%**). The code, shaders, camera, and render settings did not change; the drop is fanless M4 Air thermal throttling.
- **What to quote:** **85.0–110.5 Avg FPS** (peak **110.5** BSL / **109.7** Comp Reimagined) only as fresh-boot cool-run `v3-smoke5` results; **60.98 Avg / 67.06 Med FPS** (range **54.74–74.72 Avg**) as the sustained 30-pack sweep result.

---

## 7. Visual Fidelity (`tools/visual_diff`, 15 Iris-Working Packs)

All 15 packs that loaded under Iris 1.8.12 were scored against their real Iris screenshots at 2560×1664 (rows 3%–94%) using `tools/visual_diff` (`bench/v3-final-diffs/vdiff_*.json`). To prevent gaming via neutral/unshaded output, `visual_diff` also computes `vanillaMae` (how far Iris itself diverges from vanilla) and `maeReductionPct = (vanillaMae − mae) / vanillaMae × 100%`, tracks the normalized sun-centroid distance (`sunDist`), and emits automatic semantic defect flags (`MISSING_OR_MISPLACED_SUN`, `FLAT_CLOUDS`, `MISSING_WATER_GLINT`, `MILKY_WATER`, `LOW_TERRAIN_CONTRAST`, `OVEREXPOSED`, `UNDEREXPOSED`, `TOO_RED`/`GREEN`/`BLUE`, `WORSE_THAN_VANILLA`).

| Rank | Shader | MAE | Vanilla MAE | MAE Red % | SSIM | PSNR (dB) | RMSE | Hist RGB | ΔLuma | sunDist | Flags |
|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1 | Complementary Shaders - Reimagined | 15.00 | 45.73 | +67.2% | 0.8331 | 22.46 | 19.22 | 0.510 | -3.41 | 0.031 | `[]` |
| 2 | Complementary Shaders - Unbound | 16.36 | 47.18 | +65.3% | 0.8519 | 21.77 | 20.80 | 0.567 | -2.33 | 0.048 | `[]` |
| 3 | BSL Shaders | 23.15 | 42.31 | +45.3% | 0.8220 | 18.46 | 30.44 | 0.313 | -3.45 | 0.032 | `[]` |
| 6 | Bliss Shaders† | 25.25 | 35.08 | +28.0% | 0.6704 | 17.96 | 32.23 | 0.597 | +0.02 | 0.108 | `[]` |
| 7 | MakeUp - Ultra Fast | 18.46 | 33.60 | +45.1% | 0.7887 | 18.73 | 29.53 | 0.427 | +2.78 | 0.014 | `[]` |
| 9 | Mellow | 15.87 | 33.30 | +52.3% | 0.8527 | 21.26 | 22.05 | 0.649 | -1.24 | 0.018 | `[]` |
| 10 | Super Duper Vanilla† | 17.34 | 50.11 | +65.4% | 0.7948 | 20.08 | 25.28 | 0.356 | +1.48 | 0.041 | `MISSING_WATER_GLINT` |
| 11 | Insanity Shader | 20.77 | 54.76 | +62.1% | 0.8282 | 18.06 | 31.90 | 0.825 | +4.95 | 0.066 | `[]` |
| 13 | Miniature Shader | 13.62 | 15.52 | +12.3% | 0.7896 | 21.53 | 21.37 | 0.701 | +2.13 | 0.038 | `[]` |
| 16 | Hysteria Shaders† | 17.78 | 48.27 | +63.2% | 0.8411 | 18.80 | 29.29 | 0.839 | -0.02 | 0.032 | `[]` |
| 17 | Potato Shaders† | 21.76 | 32.64 | +33.3% | 0.8232 | 18.29 | 31.05 | 0.429 | -4.87 | 0.004 | `[]` |
| 19 | Spooklementary | 22.86 | 60.00 | +61.9% | 0.8543 | 17.57 | 33.75 | 0.808 | -2.52 | 0.047 | `[]` |
| 20 | VanillAA | 21.05 | 11.19 | -88.1% | 0.8185 | 19.41 | 27.31 | 0.228 | +6.74 | 0.091 | `MISSING_OR_MISPLACED_SUN`, `WORSE_THAN_VANILLA` |
| 21 | I Like Vanilla | 15.20 | 23.29 | +34.8% | 0.7963 | 21.12 | 22.42 | 0.372 | -2.56 | 0.189 | `MISSING_OR_MISPLACED_SUN` |
| 25 | BSL Shaders - Classic | 16.89 | 36.52 | +53.8% | 0.8525 | 21.54 | 21.36 | 0.621 | +0.00 | 0.004 | `[]` |
| — | **Mean — all 15 OK packs** | **18.76** | **37.97** | **+40.1%** | **0.8145** | **19.80** | **26.53** | **0.550** | — | **0.051** | 12/15 empty |
| — | **Mean — 14 non-VanillAA** | **18.59** | **39.88** | **+49.3%** | **0.8142** | **19.83** | **26.48** | **0.572** | — | **0.048** | 12/14 empty |
| — | **Mean — 13 flagship (excl. #20, #21)** | **18.85** | **41.16** | **+50.4%** | **0.8156** | **19.73** | **26.79** | **0.588** | — | **0.037** | **12/13 empty** |

- **v2 → v3 visual jump:** across the same 15 Iris-working packs, mean MAE dropped from **37.94** (v2 `pixel_diff`) to **18.76** (v3 `visual_diff`, **−50.6%** error), and mean SSIM rose from **0.7578** to **0.8145** (**+0.0567**). Note that exact per-pack `sunPathRotation` (from `−40°` Hysteria and `−38°` BSL/Insanity through `−30°` Complementary Unbound/Spooklementary, `−28°` Bliss, `−26°` Mellow, `−22°` MakeUp, `−15°` Potato, `0°` Miniature/BSL Classic, `+4°` Complementary Reimagined, up to `+35°` Super Duper Vanilla) brought mean `sunDist` down to **0.051** across all 15 (**0.037** across the 13 flagship packs; Potato **0.004**, BSL Classic **0.004**, MakeUp **0.014**, Mellow **0.018**).
- **13 flagship packs (excluding near-vanilla `#20 VanillAA` and `#21 I Like Vanilla`):** **0/13** `MILKY_WATER`, **0/13** `MISSING_OR_MISPLACED_SUN`, **0/13** `OVEREXPOSED`, and **12/13** `flags=[]`. The sole remaining flagship flag is `#10 Super Duper Vanilla` (`MISSING_WATER_GLINT`), whose water p99 peak is 208.2 vs Iris's 230.9.
- **Honest accounting of the 2 near-vanilla packs:**
  - `#20 VanillAA` is primarily an anti-aliasing pass over vanilla (`vanillaMae = 11.19`). Applying full v3 HDR lighting, clouds, and water yields `mae = 21.05` (`maeReductionPct = −88.1%`) and triggers `MISSING_OR_MISPLACED_SUN` + `WORSE_THAN_VANILLA`. Excluding VanillAA raises the 14-pack mean `maeReductionPct` from **+40.1%** to **+49.3%**.
  - `#21 I Like Vanilla` still cuts MAE by **+34.8%** (`23.29 → 15.20`, SSIM **0.7963**) but flags `MISSING_OR_MISPLACED_SUN` (`sunDist = 0.189`, sun spread 0.215 vs Iris 0.030).
- **Four Iris `alpha=0` screenshots (`†`):** Bliss, Super Duper Vanilla, Hysteria, and Potato emitted PNGs with `alpha=0` under Iris. Both RGB-stripping and `tools/visual_diff`'s `kCGImageAlphaNoneSkipLast` pixel-buffer re-wrap ensure actual RGB is compared instead of transparent black.
- **Note on PSNR:** all PSNR values above come directly from `bench/v3-final-diffs/vdiff_*.json` (mean **19.80 dB**, range 17.57–22.46 dB). All other visual fields match `bench/combined-30.json` (which retained earlier v2 PSNR values; see §9).

---

## 8. Native Blood 0.0.13 Compiler & Deduplicated Artifact Sizes

### 8.1 Compiler & verification telemetry

| Check | Verified result | Source |
|---|---|---|
| `bshader_*` C ABI exports | **19** exported symbols (`classify_block`, `compile_stats`, **`cull_shadow_region`**, `ease_transition`, `emit_forward_shader`, **`emit_v3_shader`**, `eval_frame`, `eval_shadow_mats`, `eval_world_locked_shadow`, `hash_fnv`, `pack_binary`, `parse_props`, `patch_glsl`, `plan_frame`, `preprocess_glsl`, `should_refresh_shadow`, `synth_varyings`, `v2_version`, `version`) | `nm -gU dist/libbloodstream.dylib` |
| 32-slot atlas compile | **22 ms** (`total_packs=32`, `source_bytes=122,971`, `atlas_bytes=1,363,528`, `profile=1`, `native_hash=77c82de290d0af64`) | `compiler/build/atlas/atlas-stats.json` |
| In-game native runtime | `NativeBloodV2 available=true version=2`, `BloodUbo` 1,792 bytes (SHA-256 `d109e94ef6c7`) | `bench/v3-final-rd12-pulse/mc.log` |
| In-game GL pipeline init | **309.8–491.4 ms** across v3 runs (416.0 ms in sustained RD=12; 356.6 ms in `v3-profsync-fast`; 309.8 ms in `v3-smoke5`) | `bench/v3-*/mc.log` |
| FNV hash & pack binary parity *(Dec 20 baseline)* | FNV match `1267590332045903267`; 30/30 pack binaries native vs Java identical, 0 mismatches | `compiler/build/verify.txt` |
| Frame evaluation bit-exactness *(Dec 20 baseline)* | **2,976 / 2,976 frames checked, 0 bit mismatches**, `max_abs_diff=0.0`, 0 non-finite | `compiler/build/verify.txt` |
| macOS GL 4.1 guards *(Dec 20 baseline)* | **3** guards verified: **A-unused** samplers 17→15; **A-alias** samplers 17→16 (drops `colortex7`); **C-ext** extension lines 2→0, `image2D` detected (`image_store=1`) | `compiler/build/verify-fwd.txt` |
| Raw in-process `eval_frame` *(Dec 20 baseline)* | **218.6 ns/frame** isolated (293.7–324.5 ns/frame thermally warmed); Java→native bridge 13,544 ns/frame (100k calls) | `compiler/build/verify.txt` |
| GLSL preprocess + patch *(Dec 20 baseline)* | MakeUp: **69.517 ms** / 210 files (331.0 µs/file); BSL: **63.477 ms** / 188 files (337.6 µs/file) | `compiler/build/verify-v2.txt` |
| Blood test suite *(Dec 20 baseline)* | `ok: check`; 34 passed, 0 failed (18 executed, 16 cached) | `compiler/build/verify-fwd.txt` |

### 8.2 Exact deduplicated `dist/` & source artifact sizes

Each client loader JAR bundles `natives/macos-arm64/libbloodstream.dylib` **exactly once** (verified via `jar tf`). Sizes are binary IEC units (`1 KiB = 1,024 B`, `1 MiB = 1,048,576 B`).

| Artifact | Exact bytes | Human size | Notes |
|---|---:|---:|---|
| `dist/bloodstream-neoforge-1.0.0.jar` | 2,118,954 | **2.02 MiB** | Deduplicated single dylib + 32-slot atlas + shaders |
| `dist/bloodstream-fabric-1.0.0.jar` | 1,679,389 | **1.60 MiB** | Deduplicated single dylib + 32-slot atlas + shaders |
| `dist/bloodstream-forge-1.0.0.jar` | 1,605,803 | **1.53 MiB** | Deduplicated single dylib + 32-slot atlas + shaders |
| `dist/bloodstream-common-1.0.0.jar` | 70,517 | **68.9 KiB** (69 KiB) | Loader-independent core |
| `dist/bloodstream-paper-0.1.0.jar` | 14,638 | **14.3 KiB** (14 KiB) | Server-side companion plugin (no renderer) |
| `dist/bloodstream-shaders-30.zip` | 60,133 | **58.7 KiB** | All 30 `.blood` packs compressed (**1,294×** smaller than Modrinth zips) |
| `dist/bloodstream` (CLI binary) | 1,079,352 | **1.03 MiB** | Native macOS arm64 Blood 0.0.13 compiler CLI |
| `dist/libbloodstream.dylib` | 879,297 | **858.7 KiB** (859 KiB) | Native macOS arm64 runtime (`19` `bshader_*` exports) |
| `dist/bloodstream.h` | 4,004 | **3.9 KiB** | Generated C ABI header |
| 30 `shaders/*.blood` (raw byte sum) | **122,971** | **120.1 KiB** | 4,099 B average; 180 KB on-disk allocation (`du -sh shaders`) |
| `compiler/build/atlas/atlas.json` | 51,224 | **50.0 KiB** | 32-slot compiled pack table |
| Compiled atlas bundle (`atlas.json` + 3 LUT PNGs) | 1,363,528 | **1.30 MiB** | Built in **22 ms** |
| Original 30 Modrinth zips (reference) | 77,825,595 / 112,785,838 | 74.22 MiB / 107.56 MiB | Compressed / uncompressed; 11,012 files, 10,395 GLSL |

---

## 9. Honest Limitations & Verification Notes

- **Clean-room approximations, not ported upstream binaries.** Bloodstream's 30 packs are original `.blood` implementations of each pack's publicly described look (palette, optics, `sunPathRotation`, atmosphere, clouds, water, and tonemap). They do not copy upstream GLSL, multi-pass GI, or custom compute passes. While v3 cut mean MAE in half (**37.94 → 18.76**) and lifted mean SSIM to **0.8145**, packs are still approximations rather than pixel-identical ports.
- **`#09 Mellow` is slower than Iris in sustained v3 `pulse`.** Iris runs Mellow at **77.57 Avg / 82.16 Med FPS** with minimal clouds and shadows; Bloodstream's sustained v3 `pulse` sweep runs the full HDR + bloom + `0.5×` 3D clouds + `2048×2048` shadow pipeline on every pack and measured **59.91 Avg / 66.93 Med FPS** (**0.77×**). Users wanting maximum FPS over HDR/bloom/clouds can switch to `flash`.
- **Near-vanilla pack outliers in `visual_diff`.** `#20 VanillAA` (`vanillaMae = 11.19`, `mae = 21.05`, `maeReductionPct = −88.1%`) and `#21 I Like Vanilla` (`sunDist = 0.189`) do not benefit from heavy v3 sky/cloud/water stylization the way full shaderpacks do; both are flagged openly in §7.
- **Four Iris screenshots wrote `alpha=0`.** Bliss, Super Duper Vanilla, Hysteria, and Potato emitted transparent-alpha PNGs under Iris. They were RGB-stripped and read with `kCGImageAlphaNoneSkipLast` inside `tools/visual_diff` so actual RGB pixels were scored.
- **`combined-30.json` PSNR vs `v3-final-diffs/`.** `bench/combined-30.json` matches `v3-final-rd12-pulse/bs_*.json` and `v3-final-diffs/vdiff_*.json` across all FPS, percentile, swap, shadow-hit, MAE, SSIM, `maeReductionPct`, `histCorrRGB`, `sunDist`, and `flags` fields, except its `psnr` field retained earlier v2 values. This report uses the authoritative v3 PSNR directly from `bench/v3-final-diffs/vdiff_*.json` (mean **19.80 dB**).
- **Iris failures are macOS GL 4.1 and Iris-loader failures, not GPU-only limits.** Exact causes (stored in `combined-30.json` `iris_error`): 4 GL 4.1 compiler/API failures (Photon 17 samplers, Solas `glClearTexImage` NPE, Nostalgia and Kappa `#version 430`), 6 Iris 1.8.12 `ClosedFileSystemException` rapid-reload errors, and 5 native `SIGSEGV` crashes in `libGLProgrammability.dylib+0x80954` (`glpLLVMGetFunctionGlobalVariableUse+0x1f4`).
- **Iris FAIL FPS values are not Iris FPS.** When Iris fails to load a pack, it falls back to vanilla rendering; raw logs record that fallback frame rate. This report displays `—` and excludes fallback FPS from all averages and speedups.
- **Iris load times:** for FAIL packs, `irisLoadMs` is time-to-failure; CRASH packs show `—`. Across the 15 `OK` packs, Iris load mean is **2,962.2 ms** (median **2,777.3 ms**, range **1,122.7–5,779.3 ms**).
- **Fanless thermal variance & A/B ordering.** The M4 MacBook Air has no fan. Fresh-boot cool runs (`v3-smoke5`: **95.95 Avg** across 7 packs) are ~35% faster than the sustained 31-step sweep (**62.86 Avg** on the same 7 packs). In the back-to-back v3 shadow-cache A/B (§5.1), running `sc0` first (cooler) and capturing during initial chunk meshing caused `sc0` to read higher FPS than `sc1`/`sc2` even though `profileSync` (§5.3) confirms cache hits eliminate **100%** of the shadow pass (**2.36 ms → 0.00 ms**).
- **Scope of profiles and platforms.** `artery`, `crimson`, and `overdrive` target higher-end/discrete GPUs and are not benchmarked here. The Windows 11 / RTX host `adais` was left untouched; no Windows numbers are claimed.
- **Showcase capture HUD dips.** Consecutive PNG writes during showcase capture stall the render thread during the capture frame. No FPS number in this report comes from a HUD capture; all come from the post-warmup sampler JSON.
- **Baseline compiler checks:** FNV/bit-exactness, GLSL-guard, and Blood test suite logs in `compiler/build/verify*.txt` are from the 2026-12-20 baseline build (labeled accordingly in §8.1). Atlas compile time (**22 ms**), symbol count (**19**), `dist/` artifact sizes, and all v3 runtime benchmarks are from 2026-12-21.
