<p align="center">
  <img src="site/public/favicon.svg" width="40" alt="Marrow" />
</p>

<h1 align="center">Marrow</h1>

<p align="center"><strong>The modern mod loader for Minecraft.</strong></p>

<p align="center">
  Instant startup, dramatically higher frame rates, and live reload on save.<br />
  Write a mod once and run it on Minecraft 1.7.10, 1.21.1, and 26.1.2, sandboxed so a buggy mod cannot crash your world.
</p>

<p align="center">
  <a href="https://marrowmc.com">Website</a> ·
  <a href="site/docs/specs/MARROW_ARCHITECTURE.md">Architecture</a> ·
  <a href="site/docs/ledgers/BLOCKERS.md">Blockers</a> ·
  <a href="site/docs/ledgers/BLOOD_FEEDBACK.md">Blood Feedback</a>
</p>

<p align="center">
  <img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 running standalone Marrow with the Bloodstream Complementary Reimagined preset and Vitals HUD" />
</p>
<p align="center"><sub>Captured directly on standalone Marrow running on unmodified vanilla Minecraft 26.1.2 (Bloodstream Complementary Reimagined preset).</sub></p>

<details>
<summary>Compare Vanilla vs. Bloodstream and in-game screenshots (Minecraft 26.1.2)</summary>
<br />
<table>
  <tr>
    <td><img src="site/public/media/standalone-sunset-vanilla.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with Bloodstream shaders off" /><br /><sub><strong>Vanilla:</strong> shaders off, same scene on unmodified vanilla Minecraft 26.1.2.</sub></td>
    <td><img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with the Bloodstream Complementary Reimagined preset" /><br /><sub><strong>Bloodstream:</strong> Complementary Reimagined preset at sunset.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-drawer.webp" alt="Bloodstream live in-game shader drawer showing 31 presets beside the Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Bloodstream drawer:</strong> switch between 31 shader presets over a live, unblurred world.</sub></td>
    <td><img src="site/public/media/standalone-laserio-beams.webp" alt="LaserIO dual-core red, gold, and cyan laser beams occluded behind a stone-brick pillar at sunset on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>LaserIO:</strong> depth-occluded dual-core laser beams routed cleanly in Blood.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-showcase-dark.webp" alt="Dark-slate Ember Forge machine screen with gauges and side I/O grid beside the Marrow Inspector drawer and Probe HUD on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Minecraft-native UI kits:</strong> integer-snapped dark-slate Ember Forge screen, Marrow Inspector, and Probe HUD.</sub></td>
    <td><img src="site/public/media/standalone-laserio-gui.webp" alt="Classic stone Laser Node North screen with six-face tabs and docked Holder drawer over live LaserIO beams on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Classic stone screens:</strong> Laser Node screen with six-face tabs and docked Holder drawer.</sub></td>
  </tr>
</table>
<p align="center"><sub>All screenshots captured directly on standalone Marrow running on unmodified vanilla Minecraft 26.1.2.</sub></p>
</details>

> **Media & benchmark status:** Preview stills above and **45/45** baseline docs captures on the site (`30` WebP stills + `15` VP9 WebM videos, with Opus audio on `first-effects`) were captured on standalone Marrow running on unmodified vanilla Minecraft `26.1.2`. `standalone-demo.webm` and docs captures are being re-shot with the real Minecraft `Mojangles` font, logical `guiScale`, real `uItem` icons, distinct `Bloodstream` shader presets, the real 3D `LaserIO` `laser_node.json` model, and scenic terrain (`BLK-010`). Prior `Bloodstream` `1.21.1` FPS receipts ([`rtx5070ti_fps.json`](tests/bench/receipts/rtx5070ti_fps.json), [`m4_air_fps.json`](tests/bench/receipts/m4_air_fps.json)) ran inside NeoForge alongside `Sodium`, `ImmediatelyFast`, `FerriteCore`, and `ModernFix`; standalone Marrow plus native performance-mod A/B parity is tracked in [`BLK-020`](site/docs/ledgers/BLOCKERS.md#blk-020-performance-parity). All rows in **Measured numbers** below come directly from verified Marrow receipts.

## Why Marrow

- **Opens in milliseconds, not minutes.** Modpacks load from one compact, pre-built file instead of unpacking and patching hundreds of archives every launch.
- **Higher frame rates, fewer lag spikes.** Mod logic runs directly as native machine code with zero garbage-collection pauses in hot loops.
- **Safe by default.** Every mod starts with zero access to your computer or game internals, and a mod that keeps crashing is automatically paused so your world keeps running.
- **Native live reload on save.** Neither Fabric nor NeoForge ships built-in save-to-reload. Marrow builds `marrow dev` in natively at **~292 ms**, so you can create, test, package, and update a running mod with no debugger, restart, Gradle, or fragile patching required.
- **Built-in headless testing.** Launch and drive a real game programmatically so both humans and AI agents can inspect menus, trigger actions, and capture real screenshots.

## A mod in 12 lines

Marrow mods are written in **Blood**, a fast compiled language where every permission is declared right on the function. This mod prints your coordinates when you press `F6` and asks only for `marrow.Host`. It cannot touch your files, network, or renderer:

```blood
namespace whereami

pub fn on_client_tick() needs { marrow.Host } {
    if !marrow.Host.tapped(marrow.KEY_F6) {
        return
    }
    let pos: marrow.Vec3d = marrow.Host.pos()
    let x: i64 = std.f64.floor(pos.x).to_i64()
    let y: i64 = std.f64.floor(pos.y).to_i64()
    let z: i64 = std.f64.floor(pos.z).to_i64()
    marrow.Host.cmd("/say At ${x}, ${y}, ${z}")
}
```

## Measured numbers

All figures below come from real Windows x64 runs (`marrow.exe bench` / `dev` / `audit-legacy`, `--opt=2`) and disk-measured receipts in [`tests/bench/receipts/`](tests/bench/receipts/). No values are estimated.

| Metric | Result | Conditions / Baseline |
|---|---:|---|
| Native `marrow` CLI (`marrow.exe`) | **1.79 MiB** | Windows x64, `--opt=2` (1,872,384 B; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Windows runtime core | **1.42 MiB** | `marrow.dll` 1,384,448 B + `marrow-agent.jar` 98,680 B + `marrow-bridge.jar` 4,865 B = 1,487,993 B (**4.30x** smaller than Fabric + API, **10.46x** smaller than NeoForge; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Java host adapter (`host`) | **2,006 LOC** | Non-test Java under `host/` (Java 25 `-javaagent`, zero ASM, zero Mixin) |
| Fuse 200 mods (`marrow bench --mods 200`) | **0.631 ms** | Produces a **36.0 KiB** `.clot` image (36,864 B, 200 assets, canonical seed `0x6D6172726F77` / `120265299357559`; [`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| Warm 200-mod `.clot` `mmap` + header check | **56.1 µs** | 55.6 µs `mmap` + 0.5 µs header; `+ 22.1 µs` BLAKE3-256 verify; cold first `mmap`: **5.56 ms** (3-run median: 46.6 µs warm, 4.48 ms cold) |
| Asset lookup (`.clot` VFS) | **12.26 ns/op** | 10,000 / 10,000 hits |
| 10,000-node SoA factory tick | **35.56 µs/tick** | **0 B** allocated, 281.2M nodes/s (**7,500 edges**), vs. OpenJDK 25 `HashMap<Long, BlockEntity>`: **181.44 µs/tick** (180.0 KB/tick, 5.10x faster) and cached direct-ref OOP: **80.03 µs/tick** (2.25x faster), all at **7,500 edges (bit-exact checksum 62670352)** ([`java_blockentity_10k.json`](tests/bench/receipts/java_blockentity_10k.json)) |
| 5-mod upstream asset import (`marrow import-assets`) | **2,788/2,788 PNGs** | `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`: **21,435** included assets (**59** sounds; `enderio` **0** sounds), **420.34 ms** under concurrent load, **28.26 MB** `.clot` vs. **56.07 MB** ZIPs, **0** failed, **0** leaked; exact reconciliation `21,435 + 10,428 + 4,242 + 9 = 36,114` ([`asset_import.json`](tests/bench/receipts/asset_import.json)) |
| Native live reload (`marrow dev --once`) | **292 ms** | Rebuild + live `HTTP 200` reload; built in natively (neither Fabric nor NeoForge ships built-in save-to-reload) |
| Legacy JAR audit (`audit-legacy`) | **19.0 ms** | 24 JARs + 179 nested Jar-in-Jar (9,452 entries) |
| Loader + shader stack size (disk) | **74.2 MiB → 58.7 KiB** | Top-30 Modrinth shaderpack ZIPs (77.8 MB decimal) vs. Bloodstream 30-pack ZIP (1,294× smaller). Fabric 0.19.3 + API + Iris + Sodium = **10.53 MiB**; NeoForge 21.1.250 + Iris + Sodium = **18.27 MiB** ([`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |

<sub>For full-game startup context on the same machine, [`prism_startup.json`](tests/bench/receipts/prism_startup.json) records existing PrismLauncher packs taking 15.2 s (NeoForge 1.21.1, 5 JARs) to 45.8 s (ATM10SKY, 329 JARs) and 96.1 s (E2E 1.12.2, 271 JARs). Prior `Bloodstream` `1.21.1` FPS receipts ran inside NeoForge alongside `Sodium`, `ImmediatelyFast`, `FerriteCore`, and `ModernFix`; standalone Marrow plus native performance-mod A/B parity is tracked in [`BLK-020`](site/docs/ledgers/BLOCKERS.md#blk-020-performance-parity).</sub>

## How it works & packages

Marrow compiles a modpack's manifests, hooks, and assets ahead of time into one immutable, content-addressed `.clot` image that the loader maps straight into memory (`mmap`) and checks with BLAKE3-256. A tiny Java host agent (`host`) bridges Minecraft across `1.7.10`, `1.21.1`, and `26.1.2` over a single 10-function C ABI (FFM on Java 25, JNI on Java 8/21), with zero ASM or Mixin. Mods declare `caps: []` (deny-by-default) and are quarantined automatically after 3 traps in 60 seconds.

All **63** active Blood packages live in [`workspace.blood`](workspace.blood) under a strict dependency DAG (`Tier(dep) < Tier(pkg)`, `0` cycles):

| Tier | Path | Package | Responsibility |
|---:|---|---|---|
| **0** | `packages/core/wire` | `wire` | Shared binary frame layout, ring buffers, and hook bitmasks |
| **0** | `packages/core/pack` | `pack` | `.clot` image builder, BLAKE3-256 verification, zero-alloc reader |
| **0** | `packages/core/manifest` | `manifest` | `marrow.blood` parser, capability bitmaps, topological sort |
| **0** | `packages/core/math`, `packages/core/image` | `math`, `image` | Vectors, matrices, color/damping helpers, pure-Blood PNG codec |
| **0** | `packages/core/text` | `text` | Text styling, wrapping, locale, `TrigramIndex`, and `ascii_lower` |
| **1** | `packages/sdk` | `marrow` | Public mod SDK (`Host`, `Ui`, `Gpu`, `World`, `Data`) and deterministic `SimHost` |
| **1** | `packages/engine/sys` | `sys` | Thin C11 OS shim (OpenGL, `mmap`, dynamic loading, IPC, JNI) |
| **2** | `packages/engine/gpu`, `packages/engine/ui` | `gpu`, `ui` | OpenGL pipeline/cache/bloom; immediate-mode 2D HUD + semantic UI tree |
| **2** | `packages/agent/agent` | `agent` | Loopback HTTP/1.1 headless driver, virtual clock, 3-in-60 quarantine |
| **3** | `packages/runtime` | `runtime` | Native shared library (`marrow.dll`/`.dylib`/`.so`), `.clot` mount, 10-fn C ABI |
| **3** | `cli` | `cli` | Single native `marrow` CLI (25 commands: `new`, `check`, `test`, `prop`, `build`, `fuse`, `inspect`, `import-assets`, `dev`, `install`, `drive`, `mcp`, `skill`, `bench`, `audit-legacy`, `audit-mods`, `diff-png`, `docs`, `arena-init`, `launch-plan`, `capture-docs`, `encode-web`, `gen-pack`, `doctor`, `tree`) |
| **3** | `host` | *(Java)* | Thin `-javaagent` and JNI/FFM bridge for `1.7.10`, `1.21.1`, `26.1.2`, and server |
| **4** | `mods/*` | `bloodstream`, `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio` | Shaders (30 packs) plus unofficial clean-room Blood mod ports |
| **4** | `examples/*` | `ember`, `showcase`, `vitals`, `optic`, `probe`, `siphon` | Guide samples, FPS HUD, zoom/freecam, mod inspector, and SoA factory sim |


## Quick start

Requires the Blood toolchain (`0.0.12` on Windows x64 or `0.0.13` on macOS arm64; see [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) for toolchain and `--db` setup) and JDK 25 to build `host`.

```sh
# 1. Build the native CLI and the Java host agent
blood --db /tmp/marrow-db build cli/main.blood --opt=2 -o marrow
./host/build.sh                  # .\host\build.ps1 on Windows

# 2. Create, test, fuse, and hot-reload a mod
marrow new whereami                     # scaffold a starter Blood mod
marrow test whereami                    # run unit tests with SimHost (no JVM)
marrow fuse ./mods -o pack.clot         # build a single .clot pack image
marrow dev whereami --game-dir ./run    # watch, rebuild, and reload live

# 3. Create a deterministic arena world, drive --agent, or connect MCP
marrow arena-init --version 26.1.2 --game-dir ./run  # canonical seed 0x6D6172726F77 (120265299357559, ASCII "marrow")
marrow drive state --game-dir ./run                  # state, tree, act, wait, shot, bench, logs
marrow mcp --game-dir ./run                          # stdio MCP server exposing 7 driver tools

# 4. Capture docs media, encode web assets, or import upstream mod assets
marrow capture-docs --list                           # list planned demo shots and clips
marrow encode-web clip.mvid -o clip.webm             # PNG/MP4/MVID to WebP or VP9 WebM
marrow import-assets laserio ./LaserIO.zip -o laserio.clot  # jei, refinedstorage, enderio, mekanism, laserio
```

## Status & ledgers

Marrow is in **active development**. The core workspace packages, native runtime, 25-command `marrow` CLI, Java host agent, headless driver, `mods/` (`Bloodstream`, plus unofficial MIT/CC0/Unlicense clean-room ports of `JEI`, `Refined Storage`, `Ender IO`, `Mekanism`, and `LaserIO`), and `examples/` (`Ember`, `Showcase`, `Vitals`, `Optic`, `Probe`, and `Siphon`) are in this repository. `marrow import-assets` imports allowed upstream assets for `jei`, `refinedstorage`, `enderio`, `mekanism`, and `laserio`, and **45/45** baseline standalone `26.1.2` docs captures exist using canonical seed `0x6D6172726F77` (`120265299357559`) and are being re-shot under `BLK-010`. Legacy `packages/game/sim/` has been removed (`BLK-012`), leaving `63` active workspace packages and `0` cycles.

- [`AGENTS.md`](AGENTS.md) - repository rules, portability contract, and Definition of Done
- [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) - wire ABI, `.clot` layout, and full architecture spec
- [`site/docs/ledgers/BLOCKERS.md`](site/docs/ledgers/BLOCKERS.md) - Marrow SDK, host, and E2E gaps encountered while dogfooding
- [`site/docs/ledgers/BLOOD_FEEDBACK.md`](site/docs/ledgers/BLOOD_FEEDBACK.md) - Blood compiler, runtime, and stdlib issues logged upstream
- [`LICENSE`](LICENSE) - MIT
