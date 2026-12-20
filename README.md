# Bloodstream

**Zero-cost Minecraft 1.21.1 shaders, compiled in Blood.**

Bloodstream is a standalone, Iris-free shader loader and compiler pipeline for Minecraft 1.21.1. It runs on **NeoForge**, **Fabric/Quilt**, and **Forge**, with a server-side **Paper** companion. Thirty top Modrinth shaderpacks are clean-room rewritten as portable `.blood` sources and compiled by the native **Blood 0.0.13** compiler into one 32-slot atlas. Swap packs in **0 ms** with no reload and no dirt screen, tune **35+ live knobs** without pausing, compare looks with a **`V` split-screen comparator**, and change packs through **six engine-level cinematic transitions**.

---

## What you get

| | |
|---|---|
| **Iris-free loader** | Standalone post-processing pipeline for NeoForge, Fabric/Quilt, and Forge. Iris is not required and not bundled. |
| **30 clean-room shaderpacks** | Every top-30 Modrinth pack is rewritten as one small `.blood` file: 30 files, 108,530 bytes of source (3.62 KB average; 132 KB on disk). |
| **0 ms instant swapping** | All packs live in one atlas. Changing a pack updates uniforms; it never recompiles shaders or reloads the resource manager. |
| **6 cinematic transitions** | **Pulse Wave**, **Artery Wipe**, **Iris Portal**, **Dissolve**, **Crossfade**, and **Instant** — driven by the engine, so they work between every pack and Vanilla. |
| **Live `V` comparator** | Split the screen into pack A and pack B and drag the divider to compare looks in motion. |
| **Live `B` drawer** | Unpaused floating drawer with **Packs**, **Knobs**, **FX**, and **Bench** tabs. Adjust 35+ knobs with zero shader reload. |
| **5 profiles** | **Flash**, **Pulse** (default), **Artery**, **Crimson**, and **Overdrive**. |
| **Native Blood runtime** | Blood 0.0.13 compiler CLI, `libbloodstream.dylib` CPU-GPU LUT engine, and a pure-Java fallback evaluator for platforms without a native build. |
| **GLSL + Metal emission** | Emits strict GLSL 4.10 Core for the in-game pipeline and Apple Metal 3.1/4.0 source for Apple Silicon verification and native Metal tooling. |
| **Paper companion** | A server-side plugin that recommends a pack and profile to clients over plugin messaging. It never tries to render. |

---

## Architecture (and what is honest about it)

```text
shaders/NN_*.blood                   30 clean-room packs + your custom packs
        │
        ▼
bloodstream CLI + bshader_core       native Blood 0.0.13 compiler
        │
        ├── atlas.json                32 slots: 0 = Vanilla, 1..30 = packs, 31 = custom
        ├── textures/                 TOD atlas (256×512), grade atlas (256×512), noise (256×256)
        ├── shaders/*.fsh|vsh         GLSL 4.10 Core fullscreen pipeline
        └── bloodstream.metal         Apple Metal 3.1/4.0 pipeline
        │
        ▼
libbloodstream.dylib  (or Java CpuFrameEvaluator fallback)
        │   evaluates 64 frame floats + 16 style floats once per frame
        ▼
BloodstreamPipeline                   composite → bloom → final, or one-pass Flash
```

**Why GLSL 4.10 Core and native Blood/Metal.** macOS caps OpenGL at 4.1, so `#version 410 core` is the portable ceiling for Apple GL and still runs on Windows and Linux GPUs. Blood 0.0.13 compiles the pack parser, optimizer, LUT generators, and frame evaluator to native code. `libbloodstream.dylib` evaluates the 320-byte frame uniform payload (64 frame floats + 16 style floats, packed as 20 `vec4` lanes) on the CPU in one call; the GPU samples the pre-baked time-of-day, grading, and noise LUTs instead of recomputing palettes per pixel. The same compiler emits `bloodstream.metal` (Metal Shading Language 3.1, forward-compatible with Metal 4), verified with `xcrun metal` and `tools/metal_bench` on Apple M4. In-game macOS rendering uses Apple's OpenGL 4.1-over-Metal driver; native MSL is emitted for Apple GPU offscreen verification and native Metal tooling.

**Why FPS stays near shaders-off at high render distance.** Pulse profile does not add a second shadow pass. It reconstructs normals from depth and spends GPU time on one fullscreen composite, a quarter-resolution Kawase bloom chain, and a final LUT grade. `Flash` is a single forward pass. Pack parameters and knob changes are uploaded as uniforms, so swapping packs never creates a new pipeline. When no transition or split-screen is active, the transition branch is wavefront-coherent and skips previous-pack sampling entirely. The CPU frame evaluator keeps per-frame palette work off the GPU. Higher profiles do real additional work: `Crimson` and `Overdrive` are intended for discrete GPUs, while integrated Apple Silicon stays near shaders-off in the default profiles at high render distance. Measured M4 numbers are below and in [`bench/BENCHMARK_REPORT.md`](bench/BENCHMARK_REPORT.md).

**What Paper is.** Paper has no client rendering pipeline, so the Paper plugin is a **server-side companion only**. It never loads shaders, LWJGL, or the native library. It sends a recommended pack and profile over the `bloodstream:recommend` plugin channel; a client with the Bloodstream mod can apply it, and vanilla clients ignore it.

---

## Profiles

| Profile | Index | Aliases | Render budget |
|---|---:|---|---|
| **Flash** | 0 | `turbo` | One-pass `final` only. No bloom FBO, no SSCS/AO, no pre-water blit. Lowest GPU cost. |
| **Pulse** | 1 | `zerocost` | **Default.** Zero duplicate shadow pass; depth-reconstructed normals, 4-step SSCS, 4-tap IGN SSAO, sky/clouds/stars/aurora, pre-water reflections/caustics, 6-step godrays, `0.25x` Kawase bloom, 16³ LUT tonemap. |
| **Artery** | 2 | `air60` | 8-step SSCS, 6-tap SSAO, richer clouds/SSR, 8-step godrays, crisp `0.25x` bloom, subtle CAS sharpening. |
| **Crimson** | 3 | `faithful` | 12-step long-range SSCS, 8-tap SSAO, full volumetric clouds, full SSR water, 12-step godrays, dual-pass bloom, FXAA + CAS. |
| **Overdrive** | 4 | — | RTX/desktop showcase: 16-step SSCS, 12-tap SSAO, ultra clouds, full-resolution SSR, 16-step godrays, `0.5x` bloom, FXAA + CAS. |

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

**System:** Apple M4 MacBook Air (10-core GPU, 24 GB), macOS 27.0.1, 2560×1664 Retina, Minecraft 1.21.1, NeoForge 21.1.222, Sodium 0.6.13, Iris 1.8.12, seed 888888, locked camera/time/weather. Full methodology, caveats, per-phase profiles, and verification logs: **[bench/BENCHMARK_REPORT.md](bench/BENCHMARK_REPORT.md)**.

### Headline results

| Metric | Iris 1.8.12 | Bloodstream 1.0.0 |
|---|---:|---:|
| Top-30 compatibility | **15 / 30** (10 fail, 5 SIGSEGV) | **30 / 30** |
| RD=12 sustained `pulse` Avg FPS | 33.34 on the 15 runnable packs | **105.46** across all 30 (mean; 71.97–124.78); **101.97** on the same 15 packs (3.06× mean) |
| RD=12 sustained `pulse` Med FPS | 20.0–82.2 | **123.53** mean of pack medians |
| RD=12 `flash` Avg FPS | — | **135.55** mean over 9 packs (114.50–166.99) |
| RD=12 isolated cool `pulse` | — | **152.27** on Complementary Reimagined (fresh boot; 8-pack mean 144.12) |
| RD=32 Avg FPS | **24.11** mean on the 5 runnable packs | **78.09** mean on 7 packs; Complementary Reimagined **87.92** vs Iris 22.20 (3.96×) |
| Pack load / swap | Iris load mean **2,962.2 ms**, max 5,779.3 ms | Swap mean **0.0026 ms (2.6 µs)**, max 0.0096 ms; atlas compile **36 ms** recorded (median 43 ms over 5 re-runs) |
| Source size (30 packs) | 77.83 MB compressed / 112.79 MB uncompressed (11,012 files, 10,395 GLSL) | **108,530 B** `.blood` source (106.0 KiB; 1,039× smaller uncompressed) |
| Native / loader bundle | Iris 1.8.12 + Sodium | NeoForge JAR **2.12 MB** incl. native lib; CLI 798,600 B + dylib 581,921 B; 17 `bshader_*` exports, 3 GL 4.1 guards |
| Shadow cache A/B (CR, `pulse`) | — | Off **73.72** → 4-Frame **113.20** → Smart Dirty **118.03** Med FPS (+60.1%; **98.1%** hits) |
| SSIM / MAE vs Iris (15 runnable packs) | reference | SSIM mean **0.7578** (0.6302–0.8318); MAE mean **37.94** (15.76–73.05) |

### 32-chunk render distance

`flash` rows exist only for the 4 packs in the RD=32 `flash` sweep. Photon and Solas failed under Iris at every distance; their columns are Bloodstream-only. Vanilla (no shaders) = 111.34 Avg FPS; Bloodstream slot 0 = 87.98 `pulse` / 118.51 `flash`.

| Pack | Iris Avg FPS | Bloodstream pulse Avg | Bloodstream flash Avg |
|---|---:|---:|---:|
| Vanilla (no shaders) | 111.34 | 87.98 (slot 0) | 118.51 (slot 0) |
| Complementary Reimagined | 22.20 | 87.92 | 82.96 |
| Complementary Unbound | 21.83 | 73.04 | — |
| BSL Shaders | 22.72 | 77.20 | 73.23 |
| MakeUp - Ultra Fast | 29.98 | 87.56 | — |
| Insanity Shader | 23.81 | 76.91 | — |
| *Photon Shaders* | FAIL (rd12) | 71.29 | 73.99 |
| *Solas Shader* | FAIL (rd12) | 72.69 | — |

### Shadow cache A/B (Complementary Reimagined, `pulse`, RD=12, isolated runs)

| Mode | Hit % | Hits / Misses | Avg FPS | Med FPS | 1% Low FPS | p95 ms |
|---|---:|---|---:|---:|---:|---:|
| Off (every frame) | 0.0% | 0 / 160 | 73.77 | 73.72 | 17.34 | 26.39 |
| 4-Frame | 74.4% | 119 / 41 | 91.26 | 113.20 | 39.17 | 23.18 |
| **Smart Dirty** | **98.1%** | **157 / 3** | **89.62** | **118.03** | 22.77 | 21.87 |

### Full ranked Top 30 (sustained RD=12 `pulse` unless noted)

Ranked by Modrinth downloads. `—` means Iris failed, crashed, or the metric is not applicable; `*` Clarity disables shadows (126/126 frames skipped, 0 redraws). Full 19-column table with downloads, zip sizes, p95, Iris load times, and exact failure reasons: **[bench/BENCHMARK_REPORT.md](bench/BENCHMARK_REPORT.md)**.

| Rank | Shader | Iris | Iris FPS | pulse Avg | pulse Med | pulse p95 ms | 1% Low | Swap ms | Speedup | SSIM | MAE | Iris Failure Reason |
|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| 1 | Complementary Shaders - Reimagined | OK | 20.6 | 79.07 | 106.12 | 26.42 | 32.54 | 0.0058 | 3.84× | 0.8154 | 15.76 | — |
| 2 | Complementary Shaders - Unbound | OK | 19.7 | 71.97 | 87.65 | 29.12 | 23.53 | 0.0011 | 3.65× | 0.8286 | 22.27 | — |
| 3 | BSL Shaders | OK | 22.3 | 74.09 | 71.58 | 24.57 | 37.64 | 0.0010 | 3.32× | 0.7908 | 28.30 | — |
| 4 | Photon Shaders | FAIL | — | 75.04 | 73.05 | 23.69 | 33.76 | 0.0011 | — | — | — | deferred4 exceeds 16 active fragment samplers (uses 17) |
| 5 | Solas Shader | FAIL | — | 113.25 | 141.37 | 18.42 | 43.13 | 0.0012 | — | — | — | NullPointerException in GlImage.setup (glClearTexImage, GL 4.1) |
| 6 | Bliss Shaders | OK | 17.4 | 93.78 | 109.16 | 19.51 | 40.46 | 0.0012 | 5.37× | 0.6617 | 50.53 | — |
| 7 | MakeUp - Ultra Fast | OK | 41.2 | 118.18 | 135.86 | 18.70 | 43.76 | 0.0018 | 2.87× | 0.6302 | 73.05 | — |
| 8 | Rethinking Voxels | FAIL | — | 106.83 | 120.80 | 19.60 | 44.95 | 0.0028 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 9 | Mellow | OK | 77.6 | 109.68 | 120.53 | 19.74 | 47.82 | 0.0020 | 1.41× | 0.7493 | 60.05 | — |
| 10 | Super Duper Vanilla | OK | 41.0 | 104.38 | 119.23 | 19.54 | 44.46 | 0.0019 | 2.54× | 0.7533 | 27.62 | — |
| 11 | Insanity Shader | OK | 31.6 | 116.97 | 138.20 | 18.09 | 21.06 | 0.0024 | 3.71× | 0.6918 | 42.72 | — |
| 12 | AstraLex Shaders | CRASH | — | 117.32 | 137.52 | 17.49 | 41.03 | 0.0057 | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 13 | Miniature Shader | OK | 56.4 | 107.63 | 130.22 | 21.06 | 39.70 | 0.0018 | 1.91× | 0.7252 | 36.78 | — |
| 14 | Pastel Shaders | CRASH | — | 102.84 | 111.12 | 18.97 | 42.82 | 0.0016 | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 15 | Nostalgia Shader | FAIL | — | 108.26 | 122.96 | 19.25 | 45.18 | 0.0019 | — | — | — | composite4.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 16 | Hysteria Shaders | OK | 21.2 | 95.81 | 122.52 | 20.78 | 22.28 | 0.0018 | 4.52× | 0.7642 | 33.62 | — |
| 17 | Potato Shaders | OK | 30.5 | 98.16 | 110.70 | 21.39 | 32.20 | 0.0096 | 3.22× | 0.8318 | 32.66 | — |
| 18 | Kappa Shader | FAIL | — | 112.39 | 138.75 | 20.69 | 38.07 | 0.0023 | — | — | — | prepare.vsh ERROR: version '430' not supported (GL 4.1 max) |
| 19 | Spooklementary | OK | 16.8 | 112.85 | 135.17 | 17.51 | 40.83 | 0.0021 | 6.72× | 0.7308 | 41.63 | — |
| 20 | VanillAA | OK | 58.9 | 124.78 | 147.60 | 18.27 | 49.82 | 0.0031 | 2.12× | 0.8048 | 34.67 | — |
| 21 | I Like Vanilla | OK | 26.9 | 117.16 | 140.74 | 19.48 | 45.22 | 0.0022 | 4.36× | 0.7942 | 31.20 | — |
| 22 | Vanilla Plus Shader | CRASH | — | 108.49 | 130.24 | 19.17 | 39.14 | 0.0020 | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 23 | Visual Vibrance | FAIL | — | 102.18 | 114.22 | 19.56 | 45.22 | 0.0021 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 24 | Noble Shaders | FAIL | — | 117.94 | 138.28 | 17.83 | 50.60 | 0.0047 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 25 | BSL Shaders - Classic | OK | 18.1 | 104.98 | 130.69 | 19.98 | 38.93 | 0.0018 | 5.80× | 0.7948 | 38.23 | — |
| 26 | Shrimple | FAIL | — | 117.92 | 131.64 | 18.35 | 41.88 | 0.0020 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 27 | Bloop Shaders | CRASH | — | 111.19 | 129.99 | 17.85 | 46.16 | 0.0019 | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 28 | FastPBR | FAIL | — | 110.99 | 131.38 | 17.75 | 48.22 | 0.0016 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |
| 29 | E-LITE shaders (MakeUp edit) | CRASH | — | 104.92 | 128.76 | 20.13 | 28.68 | 0.0021 | — | — | — | SIGSEGV in libGLProgrammability.dylib |
| 30 | Clarity | FAIL | — | 124.77 | 149.89 | 17.51 | 55.97 | 0.0065 | — | — | — | ClosedFileSystemException (Failed to load shaderpack) |

---

## Repository layout

```text
compiler/            Blood 0.0.13 workspace: bshader_core (cdylib) + bshader_cli
shaders/             30 clean-room .blood shaderpacks (Top 30 Modrinth, ranked)
shaders-engine/      GLSL 4.10 Core pipeline + bloodstream.metal
mod/common/          Loader-independent core: atlas loader, knobs, frame evaluator, hot reloader
mod/neoforge/        NeoForge 1.21.1 client mod
mod/fabric/          Fabric / Quilt 1.21.1 client mod
mod/forge/           Forge 1.21.1 client mod
mod/paper/           Paper 1.21.1 server-side companion plugin
scripts/             install-mac.sh, build-windows.ps1, bench_runner.py, launch helpers
tools/               gl_validate (GLSL compile/bench), metal_bench (MSL compile/bench)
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
