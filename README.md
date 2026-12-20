# Bloodstream

**Standalone HDR Forward+ Minecraft 1.21.1 shaders, compiled in Blood.**

Bloodstream is a standalone, Iris-free shader loader and compiler pipeline for Minecraft 1.21.1. It runs on **NeoForge**, **Fabric/Quilt**, and **Forge**, with a server-side **Paper** companion. Thirty top Modrinth shaderpacks are clean-room rewritten as portable `.blood` sources and compiled by the native **Blood 0.0.13** compiler into one 32-slot atlas in **22 ms**. Swap packs in **~2 µs** with no reload and no dirt screen, tune **35+ live knobs** without pausing, compare looks with a **`V` split-screen comparator**, and change packs through **six engine-level cinematic transitions**.

---

## What you get

| | |
|---|---|
| **Iris-free loader** | Standalone **v3 HDR Forward+** pipeline for NeoForge, Fabric/Quilt, and Forge. Iris is not required and not bundled. |
| **v3 HDR Forward+ rendering** | Full `R11F` HDR (`GL_R11F_G11F_B10F`) sharing main depth, 4-level Karis Kawase bloom, `0.5×` 3D raymarched clouds, `2048×2048` 4-tap PCF cached shadows, exact per-pack `sunPathRotation`, and a zero-visual-loss steady-state `*_fast` shader split. |
| **30 clean-room shaderpacks** | Every top-30 Modrinth pack is rewritten as one small `.blood` file: 30 files, **122,971 bytes** raw (**120.1 KiB**, 4,099 B average; 180 KB on disk; **58.7 KiB** zipped). |
| **Instant swapping (~2 µs)** | All packs live in one atlas. Changing a pack updates UBO/atlas indices; it never recompiles shaders or reloads the resource manager. |
| **6 cinematic transitions** | **Pulse Wave**, **Artery Wipe**, **Iris Portal**, **Dissolve**, **Crossfade**, and **Instant** — driven by the engine, so they work between every pack and Vanilla. |
| **Live `V` comparator** | Split the screen into pack A and pack B and drag the divider to compare looks in motion. |
| **Live `B` drawer** | Unpaused floating drawer with **Packs**, **Knobs**, **FX**, and **Bench** tabs. Adjust 35+ knobs with zero shader reload. |
| **5 profiles** | **Flash** (lightweight zero-bloom, zero-shadow), **Pulse** (default full v3 HDR Forward+), **Artery**, **Crimson**, and **Overdrive**. |
| **Native Blood runtime** | Blood 0.0.13 compiler CLI, `libbloodstream.dylib` (**19** `bshader_*` exports, bundled once per deduplicated loader JAR), and a pure-Java fallback evaluator for platforms without a native build. |
| **GLSL + Metal emission** | Emits strict GLSL 4.10 Core for the in-game pipeline and Apple Metal 3.1/4.0 source for Apple Silicon verification and native Metal tooling. |
| **Paper companion** | A server-side plugin that recommends a pack and profile to clients over plugin messaging. It never tries to render. |

---

## Architecture (and what is honest about it)

```text
shaders/NN_*.blood                   30 clean-room packs + your custom packs
        │
        ▼
bloodstream CLI + bshader_core       native Blood 0.0.13 compiler (19 bshader_* exports, 22 ms atlas)
        │
        ├── atlas.json                32 slots: 0 = Vanilla, 1..30 = packs, 31 = custom (50.0 KiB)
        ├── textures/                 TOD atlas (256×512), grade atlas (256×512), noise (256×256)
        ├── shaders-v3/*.fsh|vsh      GLSL 4.10 Core v3 HDR Forward+ (+ steady-state *_fast split)
        └── bloodstream.metal         Apple Metal 3.1/4.0 pipeline
        │
        ▼
libbloodstream.dylib  (or Java CpuFrameEvaluator fallback)
        │   evaluates frame + style payload, shadow matrices, dirty-refresh & region culling
        ▼
BloodstreamV2Pipeline (v3 HDR Forward+)
        ├── Pulse..Overdrive:  cached shadow map (0.00 ms on hit) → 0.5× 3D clouds
        │                      → R11F HDR terrain + early-Z sky + alpha-blended water
        │                      → 4-level Karis Kawase bloom → final HDR tonemap
        └── Flash:             lightweight single forward pass (no shadows, bloom, HDR FBO, or 3D clouds)
```

**Why GLSL 4.10 Core and native Blood/Metal.** macOS caps OpenGL at 4.1, so `#version 410 core` is the portable ceiling for Apple GL and still runs on Windows and Linux GPUs. Blood 0.0.13 compiles the pack parser, optimizer, shadow-cache planner, shadow-region culler, v3 shader emitter, LUT generators, and frame evaluator to native code (`19` `bshader_*` exports, `1,792`-byte `BloodUbo`). The GPU samples pre-baked time-of-day, grading, and noise LUTs instead of recomputing palettes per pixel. The same compiler emits `bloodstream.metal` (Metal Shading Language 3.1, forward-compatible with Metal 4), verified with `xcrun metal` and `tools/metal_bench` on Apple M4. In-game macOS rendering uses Apple's OpenGL 4.1-over-Metal driver; native MSL is emitted for offscreen verification and native Metal tooling.

**How v3 HDR Forward+ stays fast without MRT or deferred blits.** Unlike classic Iris deferred pipelines, Bloodstream v3 keeps **zero MRT**, **zero deferred lighting pass**, and **zero depth/HDR copy blits** (`depthCopy = 0.00 ms`, `hdrCopy = 0.00 ms`, `composite = 0.00 ms` in `profileSync`). Sodium opaque terrain and alpha-blended water render directly into a `GL_R11F_G11F_B10F` HDR buffer (4 B/px, half the bandwidth of `RGBA16F`) sharing Minecraft's main depth buffer. Shadows render to a cached `2048×2048` map using **Smart Dirty** invalidation, eliminating **100%** of the shadow pass on hits (**2.36 ms → 0.00 ms** in `profileSync`; **97.4%–99.1%** hit rate at RD=32). 3D clouds raymarch at `0.5×` resolution (`1280×832`), and bloom runs a 4-level Karis Kawase chain (`640×416..80×52`). When no transition or split-screen is active, the pipeline binds zero-visual-loss steady-state `*_fast` shaders (`sodium_fwd_hdr_fast.fsh`, `sodium_water_hdr_fast.fsh`, `final_hdr_fast.fsh`) and switches back to dual-pack variants automatically during transitions. For maximum frame rate on integrated GPUs, `Flash` drops shadows, HDR FBO, bloom, and 3D clouds entirely for a single forward pass. Full measured M4 numbers (including honest fanless thermal throttling) are below and in [`bench/BENCHMARK_REPORT.md`](bench/BENCHMARK_REPORT.md).

**What Paper is.** Paper has no client rendering pipeline, so the Paper plugin is a **server-side companion only**. It never loads shaders, LWJGL, or the native library. It sends a recommended pack and profile over the `bloodstream:recommend` plugin channel; a client with the Bloodstream mod can apply it, and vanilla clients ignore it.

---

## Profiles

| Profile | Index | Aliases | Render budget |
|---|---:|---|---|
| **Flash** | 0 | `turbo` | Lightweight single forward pass (`v2-forward+`). **Zero shadows, zero bloom, zero HDR FBO, zero 3D clouds.** Highest FPS. |
| **Pulse** | 1 | `zerocost` | **Default (v3 HDR Forward+).** `R11F` HDR + shared main depth, `2048×2048` 4-tap PCF Smart Dirty cached shadows (128 m), `0.5×` 3D raymarched clouds, 4-level Karis Kawase bloom, exact per-pack `sunPathRotation`, steady-state `*_fast` split. |
| **Artery** | 2 | `air60` | v3 HDR Forward+ with `2048×2048` 8-tap PCF cached shadows (144 m) and higher reflection/detail budgets. |
| **Crimson** | 3 | `faithful` | v3 HDR Forward+ with `2048×2048` 12-tap PCF cached shadows (176 m); targets faster/discrete GPUs. |
| **Overdrive** | 4 | — | Desktop/RTX showcase: `4096×4096` 16-tap PCF cached shadows (256 m) and maximum quality budgets. |

---

## Controls

Default keybinds are in the **Bloodstream** category under **Options → Controls → Key Binds**.

| Key | Action |
|---|---|
| `B` | Open or close the floating Bloodstream drawer (**Packs · Knobs · FX · Bench**). The game stays live and unpaused. |
| `V` | Toggle the split-screen comparator (pack A on the left, pack B on the right). |
| `R` | Hot-reload `.blood` shaders. |
| `[` / `]` | Previous / next shaderpack. Instant swap. |
| *Unbound* | Toggle Bloodstream on/off. Assign a key in Controls. |
| *Unbound* | Vanilla peek. Assign a key in Controls. |

In the `B` drawer:

- **Packs** — search, `[OFF]` for Vanilla (slot 0), hover-to-preview, click to swap, pin the current pack as compare A, and switch profile pills.
- **Knobs** — exposure, contrast, saturation, vibrance, sun/moon intensity, ambient, shadows, torch warmth, emissive glow, temperature, tonemap override, fog, clouds, water, foliage sway, aurora, and stars.
- **FX** — transition mode, duration, wave radius, rim glow/color, chromatic ripple, bloom, bloom threshold, godrays, vignette, cel bands, tilt-shift, and split-screen divider.
- **Bench** — live FPS, frame time, last swap latency, active pack size, HUD toggle, hot reload, and JSON snapshot.

All knobs persist to `config/bloodstream.json` and take effect immediately; none require a shader reload.

---

## Commands

### Client (`/bloodstream`)

The client command mirrors the drawer and works on NeoForge, Fabric/Quilt, and Forge:

| Command | Result |
|---|---|
| `/bloodstream status` | Enabled state, active pack, profile, renderer/backend, and average FPS. |
| `/bloodstream list` | List all 30 packs and mark the active one. |
| `/bloodstream use <pack>` | Instant-swap to a pack id (for example `complementary-reimagined`). |
| `/bloodstream profile <flash\|pulse\|artery\|crimson\|overdrive>` | Change the quality profile. |
| `/bloodstream split` | Toggle the split-screen comparator. |
| `/bloodstream transition <instant\|pulse-wave\|artery-wipe\|iris-portal\|dissolve\|crossfade>` | Choose the engine transition. |
| `/bloodstream reload` | Hot-reload `shaders/` packs. |
| `/bloodstream enable` / `disable` | Turn the Bloodstream pass on or off. |
| `/bloodstream hud` | Toggle the corner HUD. |
| `/bloodstream bench` | Show benchmark status/options. |

### Paper server (`/bloodstream`, alias `/bs`)

| Command | Permission | Result |
|---|---|---|
| `/bloodstream info` | `bloodstream.info` (default: true) | Show the recommended pack, profile, and server-side-only notice. |
| `/bloodstream set <pack> [profile]` | `bloodstream.admin` (default: op) | Set and persist the recommendation, then notify players. |
| `/bloodstream set none` | `bloodstream.admin` | Stop recommending a pack. |
| `/bloodstream reload` | `bloodstream.admin` | Reload `plugins/BloodstreamPaper/config.yml`. |

---

## Write a custom `.blood` shaderpack

Every pack is one self-contained file. Omitted keys inherit sensible defaults. Save this as `shaders/31_my_custom_look.blood`:

```blood
@pack {
  rank: 31
  id: "my-custom-look"
  name: "My Custom Look"
  tagline: "Cool twilight, warm torches, soft bloom"
  category: "custom"
}

@palette {
  sky_zenith_noon:    #2f6fd0
  sky_horizon_noon:   #a8d8ff
  fog_day:            #b8dcff
  water_shallow:      #29b6b0
  water_deep:         #0b4c6e
  torch_color:        #ffae52
  shadow_tint:        #3a5480
}

@optics {
  exposure:        1.06
  contrast:        1.05
  saturation:      1.10
  vibrance:        0.18
  bloom_intensity: 0.30
  cloud_style:     wispy      // off | blocky | wispy | cumulus | layered
  tonemap:         agx        // vanilla | reinhard | aces | agx | filmic | uncharted2
}

@hook final {
  fn custom_final(c: vec3, uv: vec2, time: f32) -> vec3 {
    let warm: vec3 = vec3(1.03, 1.01, 0.97)
    return c * warm
  }
}
```

**Hot reload.** Edit a pack under `config/bloodshaders/packs/` or the repo's `shaders/` directory and save. The watcher debounces for 250 ms, runs `bloodstream compile-atlas`, marks the atlas dirty on success, and reloads it without restarting the game. Press `R` to trigger a manual recompile.

**Full rebuild from the repo:**

```sh
compiler/build/bloodstream compile-atlas shaders -o dist/atlas
```

---

## CLI

The native `bloodstream` binary lives at `compiler/build/bloodstream` (Windows: `compiler\build\bloodstream.exe`).

| Command | Purpose |
|---|---|
| `bloodstream version` | Print compiler and ABI version. |
| `bloodstream compile <pack.blood> -o <dir> [--profile <name>] [--json]` | Compile one pack into GLSL, LUT PNGs, `bloodstream.metal`, and `stats.json`. |
| `bloodstream compile-atlas <shaders-dir> -o <dir>` | Build the runtime atlas: `atlas.json`, TOD/grade/noise LUTs, GLSL, and MSL. |
| `bloodstream compile-all <shaders-dir> -o <dir>` | Compile every pack into its own output directory. |
| `bloodstream inspect <pack.blood> [--json]` | Show metadata, parsed keys, hooks, and profile statistics. |
| `bloodstream bench-cpu <pack.blood> [--iters N] [--json]` | Benchmark CPU compile time for one pack. |

Examples:

```sh
compiler/build/bloodstream compile shaders/01_complementary-reimagined.blood -o dist/one --profile pulse
compiler/build/bloodstream inspect shaders/01_complementary-reimagined.blood
compiler/build/bloodstream bench-cpu shaders/01_complementary-reimagined.blood --iters 50
```

---

## Install

### Build prerequisites

- **Minecraft 1.21.1** and **Java 21**
- **[Blood 0.0.13](.toolchain/blood/blood)** (repo-local at `.toolchain/blood/blood`)
- **Gradle 8.10.2** (repo-local at `.toolchain/gradle/bin/gradle`)

Build the native compiler and runtime from the repo root:

```sh
export BLOOD="$PWD/.toolchain/blood/blood"
export BLOOD_DB=/private/var/folders/03/20xrzc8x10gg_bydrngzs3c40000gn/T/opencode/blood-db-readme
(cd compiler && "$BLOOD" --db "$BLOOD_DB" build bshader_cli.main --release --opt=3 -o build/bloodstream)
(cd compiler/core && "$BLOOD" --db "$BLOOD_DB" build bshader_core --cdylib --opt=3 --emit-header ../build/bloodstream.h -o ../build/libbloodstream.dylib)
```

Use an isolated `--db` path for every Blood invocation.

### macOS (Apple Silicon)

1. Build a loader module:

   ```sh
   (cd mod/neoforge && ../../.toolchain/gradle/bin/gradle build)
   ```

   Use `mod/fabric` or `mod/forge` for those loaders.

2. Install into a Minecraft 1.21.1 instance:

   ```sh
   scripts/install-mac.sh \
     --game-dir "$HOME/Library/Application Support/minecraft" \
     --loader neoforge \
     --jar "mod/neoforge/build/libs/<loader-jar>.jar" \
     --profile pulse
   ```

   Omit `--jar` to let the script discover the loader JAR. Use `--loader fabric` or `--loader forge` for the other loaders. The script writes the CLI, `libbloodstream.dylib`, the 32-slot atlas, all 30 `.blood` packs, and the loader JAR into the chosen game directory, and writes `config/bloodshaders/config.json`. It never touches PrismLauncher.

3. Launch Minecraft 1.21.1 and press `B`. Start with `--profile pulse`; try `--profile overdrive` on a discrete GPU.

### Windows 11 (RTX GPUs)

`scripts/build-windows.ps1` is a one-step builder and installer:

```powershell
powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1 -Profile overdrive -Loader neoforge
```

- If `blood.exe` is installed, the script builds `bloodstream.exe` and `bloodstream.dll`, compiles the atlas from all 30 packs, and installs the native binaries.
- If `blood.exe` is missing, the script reuses the prebuilt `dist\atlas` and installs the data-only path. The pure-Java `CpuFrameEvaluator` still provides 0 ms swaps, all six transitions, and split-screen without a DLL.
- Options: `-MinecraftDir "D:\Games\MC-1.21.1"`, `-Profile overdrive`, `-Loader neoforge|fabric|forge`, `-Jar <path>`, `-SkipBuild`, `-SkipCompile`, `-SkipJar`.

### Paper server companion

Build and install:

```sh
(cd mod/paper && ../../.toolchain/gradle/bin/gradle build)
# Copy mod/paper/build/libs/bloodstream-paper-0.1.0.jar into <paper-server>/plugins/
```

Then set `recommend.pack` and `recommend.profile` in `plugins/BloodstreamPaper/config.yml`. Clients with the Bloodstream mod receive the recommendation over `bloodstream:recommend`; the plugin itself never renders shaders.

---

## Live M4 MacBook Air Benchmarks

**System:** Apple M4 MacBook Air (10-core GPU, 24 GB, fanless), macOS 27.0.1, 2560×1664 Retina, Minecraft 1.21.1, NeoForge 21.1.222, Sodium 0.6.13, Iris 1.8.12, seed 888888, locked camera/time/weather. Full methodology, caveats, per-phase `profileSync` numbers, and verification logs: **[bench/BENCHMARK_REPORT.md](bench/BENCHMARK_REPORT.md)**.

### Headline results (Bloodstream v3 HDR Forward+)

| Metric | Iris 1.8.12 | Bloodstream 1.0.0 (v3 HDR Forward+) |
|---|---:|---:|
| Top-30 compatibility | **15 / 30** (4 GL 4.1 errors, 6 `ClosedFileSystemException`, 5 `SIGSEGV`) | **30 / 30** |
| RD=12 sustained `pulse` Avg FPS | **33.34** mean on 15 runnable packs | **60.98** across all 30 (54.74–74.72); **62.52** on same 15 (**1.88×** mean; faster on 14/15, behind on `#09 Mellow`) |
| RD=12 sustained `pulse` Med FPS | 16.1–82.2 (mean **34.77**) | **67.06** mean of pack medians (**~67** FPS) |
| RD=12 isolated cool `pulse` (`v3-smoke5`) | — | **85.0–110.5** Avg (BSL **110.5**, Comp **109.7**, 7-pack mean **95.95** Avg / **99.51** Med) |
| RD=12 Vanilla baseline | **137.50** Avg / 239.10 Med | slot 0 **199.10** Avg / **305.23** Med sustained (**255.58** Avg cool) |
| RD=12 `flash` *(lightweight, no bloom/shadows)* | — | **99.3–136.6** Avg / **131.8–165.3** Med (8 shaded packs; mean **118.54** Avg) |
| RD=32 `pulse` Avg FPS | **24.11** mean on 5 runnable packs | **51.63** mean on 7 packs; **53.33** on same 5 (**2.21×**); Comp **62.42** vs 22.20 (**2.81×**) |
| RD=32 `flash` *(lightweight, no bloom/shadows)* | — | Comp **100.81** Avg / **129.93** Med (**4.54×** vs Iris); BSL **81.54**; Photon **76.44** |
| Pack load / swap | Iris OK load mean **2,962.2 ms** (max 5,779.3 ms) | Swap mean **0.0020 ms (2.0 µs)**, max 0.0040 ms; 32-slot atlas compile **22 ms** |
| Source size (30 packs) | 77.83 MB compressed / 112.79 MB uncompressed (11,012 files, 10,395 GLSL) | **122,971 B** raw `.blood` (**120.1 KiB**; 917× smaller uncompressed); zip **58.7 KiB** |
| Deduplicated `dist/` sizes | Iris 1.8.12 + Sodium | NeoForge **2.02 MiB**, Fabric **1.60 MiB**, Forge **1.53 MiB**, Common **69 KiB**, Paper **14 KiB**; CLI **1.03 MiB**, dylib **859 KiB** (**19** `bshader_*` exports) |
| Shadow cache | — | `profileSync` **2.36 ms → 0.00 ms** (**100%** eliminated on hit); RD=32 **97.4%–99.1%** hit rate |
| Visual fidelity (`tools/visual_diff`, 15 OK packs) | reference | MAE **18.76**, SSIM **0.8145**, `maeReductionPct` **+40.1%** (**+49.3%** excl. VanillAA), `sunDist` **0.051**, **12/13** flagship `flags=[]` |

> **Honest note on `#09 Mellow`:** Iris Mellow is lightweight with minimal clouds and shadows (**77.57 Avg / 82.16 Med FPS**), whereas Bloodstream's sustained v3 `pulse` sweep runs full HDR + 4-level bloom + `0.5×` 3D clouds + `2048×2048` shadows on every pack (**59.91 Avg / 66.93 Med FPS**, **0.77×**). Use `flash` when you want maximum FPS over HDR/bloom/clouds.

### Cool isolated run vs sustained 30-pack sweep (RD=12 `pulse`)

The M4 MacBook Air is fanless, so the 31-step sustained sweep (`v3-final-rd12-pulse`) thermally throttles compared to the fresh-boot isolated run (`v3-smoke5`, −34.5% across the 7 shaded packs):

| Pack | Cool Avg | Cool Med | Sust Avg | Sust Med | Sust vs Cool | Cool vs Iris |
|---|---:|---:|---:|---:|---:|---:|
| BSL Shaders | 110.5 | 113.1 | 63.3 | 66.8 | -42.7% | 4.96× |
| Complementary Shaders - Reimagined | 109.7 | 112.8 | 74.7 | 88.5 | -31.9% | 5.33× |
| Bloop Shaders | 101.6 | 103.4 | 60.5 | 63.3 | -40.5% | — |
| Miniature Shader | 92.5 | 95.8 | 64.6 | 72.2 | -30.2% | 1.64× |
| Solas Shader | 86.4 | 87.8 | 58.5 | 65.8 | -32.3% | — |
| Photon Shaders | 85.9 | 91.4 | 57.1 | 65.2 | -33.5% | — |
| Potato Shaders | 85.0 | 92.1 | 61.4 | 68.7 | -27.8% | 2.79× |

### 32-chunk render distance

`flash` is the lightweight zero-bloom, zero-shadow single forward pass (`v2-forward+`) and ran on 3 shaded packs plus Vanilla slot 0. Photon and Solas failed under Iris at every distance.

| Pack | Iris Avg | pulse Avg / Med | pulse Shadow Hit % | flash Avg / Med | pulse vs Iris |
|---|---:|---:|---:|---:|---:|
| Vanilla (no shaders) | 111.34 | 112.96 / 158.76 (slot 0) | — | 143.56 / 212.56 (slot 0) | — |
| Complementary Reimagined | 22.20 | 62.42 / 59.71 | 99.1% | 100.81 / 129.93 | 2.81× |
| Complementary Unbound | 21.83 | 56.47 / 54.54 | 99.1% | — | 2.59× |
| BSL Shaders | 22.72 | 51.24 / 51.81 | 99.1% | 81.54 / 103.31 | 2.25× |
| MakeUp - Ultra Fast | 29.98 | 48.99 / 47.68 | 99.1% | — | 1.63× |
| Insanity Shader | 23.81 | 47.53 / 43.78 | 99.1% | — | 2.00× |
| *Photon Shaders* | FAIL (rd12) | 47.21 / 48.42 | 97.4% | 76.44 / 100.27 | — |
| *Solas Shader* | FAIL (rd12) | 47.59 / 43.93 | 98.3% | — | — |

### Shadow cache A/B & `profileSync`

In `profileSync` (BSL Shaders, `pulse`, RD=12), Smart Dirty cache hits eliminate **100%** of the shadow pass (**2.36 ms → 0.00 ms** steady; final steady-state frame total **22.13 ms** with per-phase `glFinish()`, `depthCopy = hdrCopy = composite = 0.00 ms`), and RD=32 achieves **97.4%–99.1%** hit rates.

| Run / Mode | Hit % | Avg FPS | Med FPS | 1% Low | p95 ms | Notes |
|---|---:|---:|---:|---:|---:|---|
| v3 BSL `sc0` (Off) | 0.0% | 69.08 | 79.88 | 33.34 | 27.87 | Ran first (cooler), 0/136 hits |
| v3 BSL `sc1` (4-Frame) | 58.1% | 62.02 | 58.58 | 21.71 | 25.37 | 79/57 hits/misses; initial chunk meshing |
| v3 BSL `sc2` (Smart Dirty) | 72.8% | 64.22 | 61.13 | 20.81 | 26.26 | Ran last (warmest); 99/37 hits/misses |
| *v2 ref CR Off → Smart Dirty* | *0.0% → 98.1%* | *73.77 → 89.62* | *73.72 → **118.03*** | *17.34 → 22.77* | *26.39 → 21.87* | *Earlier non-throttled A/B (**+60.1%** Med)* |

*In the back-to-back v3 A/B (`v3-final-ab-sc{0,1,2}`), `sc0` ran first on a cooler fanless SoC and all three short runs overlapped initial chunk meshing (35 warmup frames). See [`bench/BENCHMARK_REPORT.md` §5](bench/BENCHMARK_REPORT.md#5-shadow-cache-ab--v3-profilesync-phase-breakdown) for full phase timings.*

### Visual fidelity (`tools/visual_diff`, 15 Iris-working packs)

Scored at 2560×1664 (rows 3%–94%) against real Iris 1.8.12 screenshots with `kCGImageAlphaNoneSkipLast` / RGB-stripping for the 4 Iris packs that emit `alpha=0` PNGs.

- **All 15 OK packs:** MAE **18.76** (down **50.6%** from v2's 37.94), SSIM **0.8145** (up from 0.7578), PSNR **19.80 dB**, `maeReductionPct` **+40.1%** vs vanilla, `sunDist` **0.051**.
- **14 non-VanillAA packs:** `maeReductionPct` **+49.3%** (`#20 VanillAA` is nearly unshaded vanilla, `vanillaMae = 11.19`, `−88.1%`).
- **13 flagship packs** (excl. `#20 VanillAA`, `#21 I Like Vanilla`): **0/13** `MILKY_WATER`, **0/13** `MISSING_OR_MISPLACED_SUN`, **0/13** `OVEREXPOSED`, and **12/13** `flags=[]` (only `#10 Super Duper Vanilla` flags `MISSING_WATER_GLINT`). Full 15-pack table in [`bench/BENCHMARK_REPORT.md` §7](bench/BENCHMARK_REPORT.md#7-visual-fidelity-toolsvisual_diff-15-iris-working-packs).

### Full ranked Top 30 (sustained RD=12 `pulse` unless noted)

Ranked by Modrinth downloads. `—` means Iris failed, crashed, or the metric is not applicable; `†` marks the 4 Iris packs that wrote `alpha=0` PNGs (RGB-stripped for fair SSIM/MAE). Full 21-column table with downloads, zip sizes, p95, 1% low, shadow hit %, and Iris load times: **[bench/BENCHMARK_REPORT.md](bench/BENCHMARK_REPORT.md)**.

| Rank | Shader | Iris | Iris FPS | pulse Avg | pulse Med | Cool Avg | Swap ms | Speedup | SSIM | MAE | MAE Red % | Iris Failure Reason |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1 | Complementary Shaders - Reimagined | OK | 20.6 | 74.72 | 88.48 | 109.7 | 0.0040 | 3.63× | 0.8331 | 15.00 | +67.2% | — |
| 2 | Complementary Shaders - Unbound | OK | 19.7 | 65.17 | 72.42 | — | 0.0012 | 3.31× | 0.8519 | 16.36 | +65.3% | — |
| 3 | BSL Shaders | OK | 22.3 | 63.35 | 66.75 | 110.5 | 0.0013 | 2.84× | 0.8220 | 23.15 | +45.3% | — |
| 4 | Photon Shaders | FAIL | — | 57.07 | 65.17 | 85.9 | 0.0016 | — | — | — | — | deferred4 exceeds 16 active fragment samplers (uses 17) |
| 5 | Solas Shader | FAIL | — | 58.45 | 65.78 | 86.4 | 0.0013 | — | — | — | — | NullPointerException in GlImage.setup (glClearTexImage, GL 4.1) |
| 6 | Bliss Shaders | OK† | 17.4 | 55.93 | 63.16 | — | 0.0013 | 3.21× | 0.6704 | 25.25 | +28.0% | — |
| 7 | MakeUp - Ultra Fast | OK | 41.2 | 60.67 | 64.73 | — | 0.0019 | 1.47× | 0.7887 | 18.46 | +45.1% | — |
| 8 | Rethinking Voxels | FAIL | — | 63.18 | 69.77 | — | 0.0018 | — | — | — | — | ClosedFileSystemException |
| 9 | Mellow | OK | 77.6 | 59.91 | 66.93 | — | 0.0018 | 0.77× | 0.8527 | 15.87 | +52.3% | — |
| 10 | Super Duper Vanilla | OK† | 41.0 | 61.53 | 68.93 | — | 0.0021 | 1.50× | 0.7948 | 17.34 | +65.4% | — |
| 11 | Insanity Shader | OK | 31.6 | 58.62 | 66.71 | — | 0.0021 | 1.86× | 0.8282 | 20.77 | +62.1% | — |
| 12 | AstraLex Shaders | CRASH | — | 56.72 | 61.28 | — | 0.0025 | — | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 13 | Miniature Shader | OK | 56.4 | 64.57 | 72.24 | 92.5 | 0.0022 | 1.14× | 0.7896 | 13.62 | +12.3% | — |
| 14 | Pastel Shaders | CRASH | — | 56.88 | 61.05 | — | 0.0022 | — | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 15 | Nostalgia Shader | FAIL | — | 59.73 | 66.90 | — | 0.0022 | — | — | — | — | composite4.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 16 | Hysteria Shaders | OK† | 21.2 | 60.17 | 64.57 | — | 0.0022 | 2.84× | 0.8411 | 17.78 | +63.2% | — |
| 17 | Potato Shaders | OK† | 30.5 | 61.37 | 68.68 | 85.0 | 0.0018 | 2.01× | 0.8232 | 21.76 | +33.3% | — |
| 18 | Kappa Shader | FAIL | — | 54.74 | 57.80 | — | 0.0033 | — | — | — | — | prepare.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 19 | Spooklementary | OK | 16.8 | 62.63 | 67.90 | — | 0.0021 | 3.73× | 0.8543 | 22.86 | +61.9% | — |
| 20 | VanillAA | OK | 58.9 | 67.07 | 74.88 | — | 0.0020 | 1.14× | 0.8185 | 21.05 | -88.1% | — |
| 21 | I Like Vanilla | OK | 26.9 | 61.37 | 67.90 | — | 0.0022 | 2.29× | 0.7963 | 15.20 | +34.8% | — |
| 22 | Vanilla Plus Shader | CRASH | — | 58.77 | 66.25 | — | 0.0019 | — | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 23 | Visual Vibrance | FAIL | — | 58.05 | 60.98 | — | 0.0021 | — | — | — | — | ClosedFileSystemException |
| 24 | Noble Shaders | FAIL | — | 58.36 | 61.58 | — | 0.0024 | — | — | — | — | ClosedFileSystemException |
| 25 | BSL Shaders - Classic | OK | 18.1 | 60.76 | 67.31 | — | 0.0017 | 3.36× | 0.8525 | 16.89 | +53.8% | — |
| 26 | Shrimple | FAIL | — | 60.80 | 64.69 | — | 0.0020 | — | — | — | — | ClosedFileSystemException |
| 27 | Bloop Shaders | CRASH | — | 60.48 | 63.25 | 101.6 | 0.0020 | — | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 28 | FastPBR | FAIL | — | 60.68 | 64.93 | — | 0.0021 | — | — | — | — | ClosedFileSystemException |
| 29 | E-LITE shaders (MakeUp edit) | CRASH | — | 62.82 | 71.59 | — | 0.0020 | — | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 30 | Clarity | FAIL | — | 64.79 | 69.06 | — | 0.0018 | — | — | — | — | ClosedFileSystemException |

---

## Repository layout

```text
compiler/            Blood 0.0.13 workspace: bshader_core (cdylib) + bshader_cli
shaders/             30 clean-room .blood shaderpacks (Top 30 Modrinth, ranked)
shaders-engine/      GLSL 4.10 Core pipeline + bloodstream.metal
shaders-v3/          v3 HDR Forward+ GLSL 4.10 shaders (+ steady-state *_fast split)
mod/common/          Loader-independent core: atlas loader, knobs, frame evaluator, hot reloader
mod/neoforge/        NeoForge 1.21.1 client mod
mod/fabric/          Fabric / Quilt 1.21.1 client mod
mod/forge/           Forge 1.21.1 client mod
mod/paper/           Paper 1.21.1 server-side companion plugin
scripts/             install-mac.sh, build-windows.ps1, bench_runner.py, launch helpers
tools/               gl_validate, metal_bench, visual_diff (Objective-C SSIM/MAE/flag verifier)
docs/                Contracts, architecture notes, and pack specifications
```

### Build checks

```sh
# Compile and link the GLSL pipeline (Apple GL 4.1 Core)
for f in composite bloom_down bloom_up final flash_final; do
  tools/gl_validate --compile shaders-engine/fullscreen.vsh "shaders-engine/$f.fsh" || exit 1
done

# Compile MSL (Apple Silicon macOS)
xcrun -sdk macosx metal -std=metal3.1 -O2 -c shaders-engine/bloodstream.metal -o /tmp/bloodstream.air
tools/metal_bench --compile shaders-engine/bloodstream.metal
```

---

## Clean-room and credits

Bloodstream's 30 packs are original, clean-room `.blood` implementations of each shaderpack's publicly described look: palette, optics, atmosphere, and post grade. They contain no upstream shader code, textures, or binaries. Shaderpack names remain the property of their authors and are used only to credit the look that inspired each clean-room pack.

Bloodstream is released under the [MIT License](LICENSE).
