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
  <img src="site/public/media/rtx-sunset-comp.webp" alt="Minecraft 1.21.1 at sunset rendered with Bloodstream shaders on an RTX 5070 Ti" />
</p>
<p align="center"><sub>Real frame captured on an RTX 5070 Ti. Minecraft 1.21.1 running Bloodstream shaders.</sub></p>

<details>
<summary>Compare Vanilla vs. Bloodstream and the live drawer</summary>
<br />
<table>
  <tr>
    <td><img src="site/public/media/rtx-sunset-vanilla.webp" alt="Vanilla Minecraft 1.21.1 at sunset" /><br /><sub>Vanilla</sub></td>
    <td><img src="site/public/media/rtx-sunset-comp.webp" alt="Bloodstream shader pack at sunset" /><br /><sub>Bloodstream</sub></td>
  </tr>
</table>
<p align="center">
  <img src="site/public/media/rtx-drawer.webp" alt="Bloodstream live in-game drawer" /><br />
  <sub>Live in-game drawer: swap packs and tune settings without pausing or reloading.</sub>
</p>
</details>

> **Placeholder media:** The screenshots and FPS table below are temporary placeholders captured on the archived pre-Marrow shader prototype (except the native `marrow.exe` CLI/kernel rows, which were measured directly on Marrow). All public screenshots, videos, and full-game benchmarks will be replaced with live standalone Marrow captures before release (`BLK-010`).

## Why Marrow

- **Opens in milliseconds, not minutes.** Modpacks load from one compact, pre-built file instead of unpacking and patching hundreds of archives every launch.
- **Higher frame rates, fewer lag spikes.** Mod logic runs directly as native machine code with zero garbage-collection pauses in hot loops.
- **Safe by default.** Every mod starts with zero access to your computer or game internals, and a mod that keeps crashing is automatically paused so your world keeps running.
- **One tool, live reload on save.** Create, test, package, and update a running mod with one small command-line tool, with no Gradle or fragile patching required.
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
| Native `marrow` CLI (`marrow.exe`) | **1.28 MiB** | Windows x64, `--opt=2` (1,340,416 B; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Windows runtime core | **993.9 KiB** | `marrow.dll` 908.0 KiB + `marrow-agent.jar` 82.2 KiB + `marrow-bridge.jar` 3.7 KiB (1,017,787 B; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Java host adapter (`host`) | **2,006 LOC** | Non-test Java under `host/` (Java 25 `-javaagent`, zero ASM, zero Mixin) |
| Fuse 200 mods (`marrow bench --mods 200`) | **0.573 ms** | Produces a **36.0 KiB** `.clot` image (36,864 B, 200 assets; [`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| Warm 200-mod `.clot` `mmap` + header check | **51.2 µs** | 50.8 µs `mmap` + 0.4 µs header; `+ 21.3 µs` BLAKE3-256 verify; cold first `mmap`: **4.05 ms** |
| Asset lookup (`.clot` VFS) | **11.23 ns/op** | 10,000 / 10,000 hits |
| 10,000-node SoA factory tick | **29.48 µs/tick** | **0 B** allocated, 339.3M nodes/s (**7,500 edges**), vs. OpenJDK 25 `HashMap<Long, BlockEntity>`: **181.44 µs/tick** (180.0 KB/tick) and cached direct-ref OOP: **80.03 µs/tick**, all at **7,500 edges (bit-exact checksum 62670352)** ([`java_blockentity_10k.json`](tests/bench/receipts/java_blockentity_10k.json)) |
| Incremental hot reload (`marrow dev --once`) | **292 ms** | Rebuild + live `HTTP 200` reload |
| Legacy JAR audit (`audit-legacy`) | **19.0 ms** | 24 JARs + 179 nested Jar-in-Jar (9,452 entries) |
| Loader + shader stack size (disk) | **74.2 MiB → 58.7 KiB** | Top-30 Modrinth shaderpack ZIPs (77.8 MB decimal) vs. Bloodstream 30-pack ZIP (1,294× smaller). Fabric 0.19.3 + API + Iris + Sodium = **10.53 MiB**; NeoForge 21.1.250 + Iris + Sodium = **18.27 MiB** ([`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |

<sub>For full-game startup context on the same machine, [`prism_startup.json`](tests/bench/receipts/prism_startup.json) records existing PrismLauncher packs taking 15.2 s (NeoForge 1.21.1, 5 JARs) to 45.8 s (ATM10SKY, 329 JARs) and 96.1 s (E2E 1.12.2, 271 JARs).</sub>

## How it works & packages

Marrow compiles a modpack's manifests, hooks, and assets ahead of time into one immutable, content-addressed `.clot` image that the loader maps straight into memory (`mmap`) and checks with BLAKE3-256. A tiny Java host agent (`host`) bridges Minecraft across `1.7.10`, `1.21.1`, and `26.1.2` over a single 10-function C ABI (FFM on Java 25, JNI on Java 8/21), with zero ASM or Mixin. Mods declare `caps: []` (deny-by-default) and are quarantined automatically after 3 traps in 60 seconds.

Every Blood package lives in [`workspace.blood`](workspace.blood) under a strict dependency DAG (`Tier(dep) < Tier(pkg)`):

| Tier | Path | Package | Responsibility |
|---:|---|---|---|
| **0** | `packages/core/wire` | `wire` | Shared binary frame layout, ring buffers, and hook bitmasks |
| **0** | `packages/core/pack` | `pack` | `.clot` image builder, BLAKE3-256 verification, zero-alloc reader |
| **0** | `packages/core/manifest` | `manifest` | `marrow.blood` parser, capability bitmaps, topological sort |
| **0** | `packages/core/math`, `packages/core/image` | `math`, `image` | Vectors, matrices, color/damping helpers, pure-Blood PNG codec |
| **0** | `packages/game/sim` | `sim` | Registries, trigram-indexed recipes, worldgen, SoA factory kernel |
| **1** | `packages/sdk` | `marrow` | Public mod SDK (`Host`, `Ui`, `Gpu`, `Sim`) and deterministic `SimHost` |
| **1** | `packages/engine/sys` | `sys` | Thin C11 OS shim (OpenGL, `mmap`, dynamic loading, IPC, JNI) |
| **2** | `packages/engine/gpu`, `packages/engine/ui` | `gpu`, `ui` | OpenGL pipeline/cache/bloom; immediate-mode 2D HUD + semantic UI tree |
| **2** | `packages/agent/agent` | `agent` | Loopback HTTP/1.1 headless driver, virtual clock, 3-in-60 quarantine |
| **3** | `packages/runtime` | `runtime` | Native shared library (`marrow.dll`/`.dylib`/`.so`), `.clot` mount, 10-fn C ABI |
| **3** | `cli` | `cli` | Single native `marrow` CLI (22 commands: `new`, `check`, `test`, `build`, `fuse`, `inspect`, `import-assets`, `dev`, `install`, `drive`, `mcp`, `skill`, `bench`, `audit-legacy`, `diff-png`, `docs`, `arena-init`, `capture-docs`, `encode-web`, `gen-pack`, `doctor`, `tree`) |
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
marrow arena-init --version 26.1.2 --game-dir ./run  # default seed 0x6D6172726F77 (ASCII "marrow")
marrow drive state --game-dir ./run                  # state, tree, act, wait, shot, bench, logs
marrow mcp --game-dir ./run                          # stdio MCP server exposing 7 driver tools

# 4. Capture docs media, encode web assets, or import upstream mod assets
marrow capture-docs --list                           # list planned demo shots and clips
marrow encode-web clip.mvid -o clip.webm             # PNG/MP4/MVID to WebP or VP9 WebM
marrow import-assets laserio ./LaserIO.zip -o laserio.clot  # jei, refinedstorage, enderio, mekanism, laserio
```

## Status & ledgers

Marrow is in **active development**. The core workspace packages, native runtime, 22-command `marrow` CLI, Java host agent, headless driver, `mods/` (`Bloodstream`, plus unofficial MIT/CC0/Unlicense clean-room ports of `JEI`, `Refined Storage`, `Ender IO`, `Mekanism`, and `LaserIO`), and `examples/` (`Ember`, `Showcase`, `Vitals`, `Optic`, `Probe`, and `Siphon`) are in this repository. `marrow import-assets` imports allowed upstream assets for `jei`, `refinedstorage`, `enderio`, `mekanism`, and `laserio`.

- [`AGENTS.md`](AGENTS.md) - repository rules, portability contract, and Definition of Done
- [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) - wire ABI, `.clot` layout, and full architecture spec
- [`site/docs/ledgers/BLOCKERS.md`](site/docs/ledgers/BLOCKERS.md) - Marrow SDK, host, and E2E gaps encountered while dogfooding
- [`site/docs/ledgers/BLOOD_FEEDBACK.md`](site/docs/ledgers/BLOOD_FEEDBACK.md) - Blood compiler, runtime, and stdlib issues logged upstream
- [`LICENSE`](LICENSE) - MIT
