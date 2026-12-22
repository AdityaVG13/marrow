<p align="center">
  <img src="site/public/favicon.svg" width="40" alt="Marrow" />
</p>

<h1 align="center">Marrow</h1>

<p align="center"><strong>The standalone native mod loader for Minecraft.</strong></p>

<p align="center">
  Native Blood execution, compact <code>.clot</code> modpacks, and deny-by-default sandboxing.<br />
  Attaches directly to unmodified vanilla Minecraft 1.21.1 and 26.1.2 (1.7.10 host in progress), with zero Forge, Fabric, NeoForge, ASM, or Mixin.
</p>

<p align="center">
  <a href="https://marrowmc.com">Website</a> ·
  <a href="https://marrowmc.com/docs">Docs</a> ·
  <a href="site/docs/specs/MARROW_ARCHITECTURE.md">Architecture</a> ·
  <a href="LICENSE">License</a>
</p>

<p align="center">
  <img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 running standalone Marrow with Bloodstream's built-in Complementary Reimagined grading preset" />
</p>
<p align="center"><sub>Captured on standalone Marrow running on unmodified vanilla Minecraft 26.1.2 using Bloodstream's built-in Complementary Reimagined grading preset.</sub></p>

<details>
<summary>Compare Vanilla vs. Bloodstream and in-game preview screenshots (Minecraft 26.1.2)</summary>
<br />
<table>
  <tr>
    <td><img src="site/public/media/standalone-sunset-vanilla.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with Bloodstream off" /><br /><sub><strong>Vanilla:</strong> Bloodstream off, same scene on unmodified vanilla Minecraft 26.1.2.</sub></td>
    <td><img src="site/public/media/standalone-sunset-comp.webp" alt="Ember Shrine at sunset on unmodified vanilla Minecraft 26.1.2 with Bloodstream's built-in Complementary Reimagined grading preset" /><br /><sub><strong>Bloodstream:</strong> built-in Complementary Reimagined grading preset at sunset.</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-drawer.webp" alt="Bloodstream live in-game shader drawer showing 30 built-in presets plus Off beside the Ember Shrine on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Bloodstream drawer:</strong> switch between Off and 30 built-in grading presets over a live, unblurred world.</sub></td>
    <td><img src="site/public/media/standalone-laserio-beams.webp" alt="Early LaserIO preview showing depth-occluded dual-core beams on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>LaserIO preview:</strong> depth-occluded dual-core laser beams rendered in Blood (early preview capture).</sub></td>
  </tr>
  <tr>
    <td><img src="site/public/media/standalone-showcase-dark.webp" alt="Dark-slate Ember Forge machine screen with gauges and side I/O grid beside the Marrow Inspector drawer and Probe HUD on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Minecraft-native UI kits:</strong> integer-snapped dark-slate showcase screen, Inspector, and Probe HUD.</sub></td>
    <td><img src="site/public/media/standalone-laserio-gui.webp" alt="Classic stone Laser Node North screen with six-face tabs and docked Holder drawer preview on unmodified vanilla Minecraft 26.1.2" /><br /><sub><strong>Classic stone screens:</strong> Laser Node screen preview with six-face tabs and docked Holder drawer.</sub></td>
  </tr>
</table>
<p align="center"><sub>Preview stills captured directly on standalone Marrow running on unmodified vanilla Minecraft 26.1.2.</sub></p>
</details>

> **Media & benchmark note:** Preview stills above were captured on standalone Marrow running on unmodified vanilla Minecraft `26.1.2`. Several preview scenes use staged overlay triggers while live in-world mechanics and 3D icon baking are being finished. Standalone FPS and A/B parity benchmarks are pending; earlier shader FPS runs executed inside NeoForge with Sodium are excluded from standalone claims.

## Why Marrow

- **Compact, memory-mapped `.clot` images.** Mod manifests, hook tables, and assets pack ahead of time into one immutable file verified with a BLAKE3-256 integrity hash (not an asymmetric cryptographic signature).
- **Native hot paths.** Mod logic compiles to native machine code in Blood with zero garbage-collection pauses in tight simulation loops.
- **Safe by default.** Every mod starts with `caps: []` (no filesystem, network, or renderer access unless declared) and is quarantined automatically after 3 traps in 60 seconds.
- **Live code reload workflow.** `marrow dev` watches, rebuilds `--dev --cdylib` mod logic, and swaps running slots without Gradle or an IDE debugger. Adding new blocks, items, or `.clot` content still requires a restart because vanilla registries freeze during startup.
- **Built-in headless testing.** Unit-test mod logic without a JVM using `marrow.SimHost`, or drive a real client over loopback HTTP with `marrow drive` and `marrow mcp`.

## A mod in 12 lines

Marrow mods are written in **Blood**, where every required service is declared directly on the function signature. This mod prints your coordinates when you press `F6` and asks only for `marrow.Host`:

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

## Honest status

Marrow is in **active development**. Here is what works today and what is still being built:

| Area | Works today | Actively being built |
|---|---|---|
| **Standalone 1.21.1/26.1.2** | Attaches directly to unmodified vanilla via the Java 25 `-javaagent` and FFM host (`host/`). Boots, renders HUD and UI overlays, registers proxy blocks and items, and passes headless `/screenshot` and snapshot tests. | Live JVM/GL hookup for `Vessel`, 3D isometric item icon baking, and fixing `marrow install --prism` flags and LWJGL `3.4.1` defaults. |
| **Standalone 1.7.10** | Standalone Java 8 host (`host/agent17/`), `jni_bridge.c` (verified with `-Xcheck:jni` on Windows), launcher metadata, and CLI `arena-init` / `launch-plan` support exist with zero Forge or ASM. | First live boot on a Java 8 JRE on Windows, macOS `arm64` JNI symbol exports in `libmarrow.dylib`, and enabling `marrow install --prism 1.7.10`. |
| **Dynamic mod loader / fuse** | `marrow fuse` packs manifests and assets into BLAKE3-256 verified 16-section `.clot` images (`marrow inspect` mounts and checks them). `marrow dev` hot-reloads dynamic `--dev --cdylib` mod logic slots. | Compiling user `.blood` source and populating content, recipe, and worldgen sections inside `marrow fuse`; fusing a single mod folder directly; outside-repo `marrow new` -> `test` -> `build` wiring; and loading mods beyond the 8 currently linked into the default runtime. |
| **5 Ported Mods** | Unofficial clean-room Blood packages for `LaserIO`, `JEI`, `Refined Storage`, `Ender IO`, and `Mekanism` live in `mods/`. `marrow import-assets` imports verified MIT/CC0/Unlicense upstream assets. `LaserIO` is linked into the default runtime. | Linking `JEI`, `Refined Storage`, `Ender IO`, and `Mekanism` into the default runtime; 3D isometric icon baking; full in-world mechanics replacing staged preview overlays; and automated pixel-diff parity runs against upstream references. |
| **Vessel** | All 10 sub-modules (`ferrite`, `dynamicfps`, `badopt`, `entitycull`, `hudcache`, `perf_terrain`, `perf_batch`, `perf_startup`, `perf_sim`, `c2me`), the `mods/vessel` umbrella package, and the benchmark probe harness are merged with unit tests. | Linking `Vessel` into the runtime, wiring live JVM/OpenGL hooks, and running idle 3-machine A/B FPS and memory benchmarks against vanilla and NeoForge + Sodium (`vessel_ab_parity.json` is pending). |
| **Bloodstream** | Runs standalone on vanilla `26.1.2` with 30 built-in procedural grading presets (`Off` plus 30 presets on one unified post-process pipeline) and an instant in-game drawer (`B`). | Third-party `.zip` GLSL shaderpack compiler and loader, plus standalone FPS and visual parity benchmarks (earlier shader FPS runs used NeoForge + Sodium and are excluded here). |

## Measured numbers

All figures below come directly from recorded receipts in [`tests/bench/receipts/`](tests/bench/receipts/) (Windows x64, `--opt=2`) or exact line counts of this checkout. Unmeasured items stay `pending`.

| Metric | Result | Conditions / Receipt |
|---|---:|---|
| Native `marrow` CLI (`marrow.exe`) | **1.79 MiB** | Windows x64, `--opt=2` (1,872,384 B; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| Windows runtime core | **1.42 MiB** | `marrow.dll` (1,384,448 B) + `marrow-agent.jar` (98,680 B) + `marrow-bridge.jar` (4,865 B) = 1,487,993 B (**4.30x** smaller than Fabric 0.19.3 + API at 6.10 MiB; **10.46x** smaller than NeoForge 21.1.250 at 14.84 MiB; [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json)) |
| macOS `libmarrow.dylib` / fused `pack.clot` | **pending** | Not yet recorded in [`bundle_sizes.json`](tests/bench/receipts/bundle_sizes.json) |
| Java host adapter (`host`) | **2,692 LOC** | Non-test Java under `host/bridge` (136) + `host/agent` (2,556); Java 25 `-javaagent`, zero ASM/Mixin. Separate in-progress `host/agent17` Java 8 host is 6,506 LOC. |
| Offline 200-mod manifest fuse (`marrow bench --mods 200`) | **0.631 ms** | Packs manifests and 200 synthetic assets into a **36.0 KiB** `.clot` image (36,864 B); does not compile Blood code or start a JVM ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| Warm 200-mod `.clot` `mmap` + header check | **56.1 us** | 55.6 us `mmap` + 0.5 us header; `+ 22.1 us` BLAKE3-256 verify; cold first `mmap`: **5.56 ms** (3-run median: 46.6 us warm, 4.48 ms cold) |
| Asset lookup (`.clot` VFS) | **12.26 ns/op** | 10,000 / 10,000 hits ([`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json)) |
| 10,000-node SoA factory tick | **35.56 us/tick** | **0 B** allocated, 281.2M nodes/s (**7,500 edges**), vs. OpenJDK 25 `HashMap<Long, BlockEntity>` **181.44 us/tick** (180.0 KB/tick, **5.10x** faster) and cached direct-ref OOP **80.03 us/tick** (**2.25x** faster), bit-exact checksum `62670352` ([`java_blockentity_10k.json`](tests/bench/receipts/java_blockentity_10k.json)) |
| 5-mod upstream asset import (`marrow import-assets`) | **2,788/2,788 PNGs** | `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`: **21,435** included assets (**59** sounds), **420.34 ms** under concurrent load, **28.26 MB** `.clot` vs. **56.07 MB** ZIPs, **0** failed ([`asset_import.json`](tests/bench/receipts/asset_import.json)) |
| End-to-end live reload (`marrow dev`) | **pending** | No receipt records end-to-end save-to-reload latency yet; incremental `--dev` DLL compile-only baseline is **315 ms** in [`marrow_200mod.json`](tests/bench/receipts/marrow_200mod.json) (excluding file watching, shadow copy, and HTTP dispatch). |
| Standalone FPS & `Vessel` A/B parity | **pending** | [`vessel_ab_parity.json`](tests/bench/receipts/vessel_ab_parity.json) (0/60 matrix cells measured on idle hardware). |

<sub>For future end-to-end reference, [`prism_startup.json`](tests/bench/receipts/prism_startup.json) logs full JVM + OpenGL + modpack cold launches to title screen on the same machine ranging from 15.2 s (NeoForge 1.21.1, 5 JARs) to 45.8 s (ATM10SKY 1.21.1, 329 JARs) and 96.1 s (E2E 1.12.2, 271 JARs). Those full-client timings are not comparable to Marrow's offline `.clot` fuse step.</sub>

## How it works & packages

Marrow packs manifests, hook metadata, and assets into a single `.clot` image verified with BLAKE3-256 and mapped directly with `mmap`. A small Java host agent (`host`) bridges vanilla Minecraft over a 10-function C ABI (FFM on Java 25, JNI on Java 8/21) with zero ASM or Mixin and 45 typed hooks (bits `0..44`). Mods declare `caps: []` by default and are quarantined automatically after 3 traps in 60 seconds.

All **75** active Blood packages live in [`workspace.blood`](workspace.blood) under a strict dependency DAG (`Tier(dep) < Tier(pkg)`, with acyclic intra-Tier-5 mod dependencies allowed):

| Tier | Count | Packages | Responsibility |
|---:|---:|---|---|
| **0** | 20 | `wire`, `pack`, `math`, `image`, `sys`, `resource`, `graph`, `thermo`, `nbt`, `text`, `cmd`, `semver`, `audio`, `font`, `zip`, `input`, `expr`, `theme`, `http`, `bcfg` | Wire ABI, `.clot` codec/BLAKE3, math, PNG, C11 OS/GL/JNI shim, resources, graphs, thermo, NBT, text, commands, semver, audio, fonts, ZIP, input, expressions, themes, HTTP, config |
| **1** | 18 | `manifest`, `save`, `craft`, `layout`, `mesh`, `content`, `combat`, `ai`, `net`, `noise`, `anim`, `schematic`, `particle`, `diag`, `portal`, `chunk`, `video`, `launcher` | Manifests and caps, saves, crafting, layout, meshes, content defs, combat, AI, networking, noise, animation, schematics, particles, diagnostics, portals, chunks, video, launcher |
| **2** | 7 | `marrow` (`packages/sdk`), `storage`, `progress`, `worldgen`, `bot`, `importer`, `gpu` | Public 5-service SDK v2 (`Host`, `Ui`, `World`, `Data`, `Gpu`) + `SimHost`, storage, progression, worldgen, bot, upstream asset importer, OpenGL pipeline |
| **3** | 1 | `ui` | Immediate-mode 2D HUD and semantic UI tree (integer-snapped pixel rendering) |
| **4** | 5 | `agent`, `kit_studio`, `kit_vanilla`, `mui`, `cli` | Loopback HTTP/1.1 headless driver and quarantine, dark/light Minecraft-native UI kits, modular UI library, 25-command native `marrow` CLI |
| **5** | 23 | `mods/*` (17): `bloodstream`, `jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`, `vessel`, `ferrite`, `dynamicfps`, `badopt`, `entitycull`, `hudcache`, `perf_terrain`, `perf_batch`, `perf_startup`, `perf_sim`, `c2me`; `examples/*` (6): `ember`, `showcase`, `vitals`, `optic`, `probe`, `siphon` | Shaders, unofficial clean-room mod ports, `Vessel` performance suite, and example mods |
| **6** | 1 | `runtime` (`packages/runtime`) | Native shared library (`marrow.dll`/`.dylib`/`.so`), `.clot` mount, 10-function `marrow_*` C ABI |

The Java host (`host/bridge`, `host/agent`, `host/agent17`, `host/probe`) sits outside the Blood workspace DAG and binds only the 10-function `marrow_*` C ABI.

The single `cli` binary exposes **25** commands: `new`, `check`, `test`, `prop`, `build`, `fuse`, `inspect`, `import-assets`, `dev`, `install`, `drive`, `mcp`, `skill`, `bench`, `audit-legacy`, `audit-mods`, `diff-png`, `docs`, `arena-init`, `launch-plan`, `capture-docs`, `encode-web`, `gen-pack`, `doctor`, `tree`.

## Quick start

Requires Git, the Blood toolchain (`0.0.12` on Windows x64 or `0.0.13` on macOS arm64; see [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md)), JDK 25 (to build `marrow-agent.jar`), and a C11 compiler (to build the native runtime library).

You can build from a local checkout below, or use [`site/public/install.ps1`](site/public/install.ps1) (Windows) / [`site/public/install.sh`](site/public/install.sh) (macOS/Linux) to install `marrow`, the SDK workspace tree, and the built runtime/agent artifacts.

```sh
# 1. Build the native CLI and the Java host agent
blood --db /tmp/marrow-db build cli.main --opt=2 -o marrow
blood --db /tmp/marrow-db build runtime --cdylib --opt=2 -o packages/runtime/build/libmarrow.so
./host/build.sh                  # .\host\build.ps1 on Windows

# 2. Scaffold, test, pack, and watch a mod (inside the workspace checkout)
marrow new whereami                     # scaffold a starter Blood mod
marrow test whereami                    # run unit tests with SimHost (no JVM)
marrow fuse ./mods -o pack.clot         # pack manifests and assets into a .clot image
marrow dev whereami --game-dir ./run    # watch, rebuild, and reload live

# 3. Create a deterministic arena world, drive --agent, or connect MCP
marrow arena-init --version 26.1.2 --game-dir ./run  # canonical seed 0x6D6172726F77 (120265299357559, ASCII "marrow")
marrow drive state --game-dir ./run                  # state, tree, act, wait, shot, bench, logs
marrow mcp --game-dir ./run                          # stdio MCP server exposing 7 driver tools

# 4. Import verified upstream mod assets or inspect a pack
marrow import-assets laserio ./LaserIO.zip -o laserio.clot  # jei, refinedstorage, enderio, mekanism, laserio
marrow inspect laserio.clot                                 # verify BLAKE3-256 and list sections
```

## Docs & license

- [`AGENTS.md`](AGENTS.md) - repository rules, portability contract, and Definition of Done
- [`site/docs/specs/MARROW_ARCHITECTURE.md`](site/docs/specs/MARROW_ARCHITECTURE.md) - wire ABI, `.clot` layout, and full architecture spec
- [`site/docs/ledgers/BLOCKERS.md`](site/docs/ledgers/BLOCKERS.md) - open SDK, host, and E2E gaps encountered while dogfooding
- [`site/docs/ledgers/BLOOD_FEEDBACK.md`](site/docs/ledgers/BLOOD_FEEDBACK.md) - Blood compiler, runtime, and stdlib issues logged upstream
- [`LICENSE`](LICENSE) - MIT
