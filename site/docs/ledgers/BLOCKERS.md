# Marrow Dogfooding & Blocker Ledger

Long-running mod builders (`Mekanism`, `Ender IO`, `Refined Storage`, `JEI`, `Bloodstream`, etc.) **stop and log here** whenever they hit a missing Marrow SDK/host/E2E primitive, runtime crash, snapshot gap, or API friction instead of hacking around it with fragile Java/Mixin glue or workarounds.

> **For Blood language/compiler/stdlib issues** (anything we can fix in Blood itself rather than Marrow), log in `docs/ledgers/BLOOD_FEEDBACK.md` instead.

## How to Log a Blocker
1. Append the next sequential row (`BLK-001`, `BLK-002`, ...) to **Open Blockers** and add a short detail section below with exact repro steps and the minimal primitive you wish existed.
2. Keep the workspace compiling if possible (leave your partial work cleanly scoped, never invent fake stubs to hide a missing capability).
3. Return immediately saying: *"Stopping on `BLK-XXX` — logged in `docs/ledgers/BLOCKERS.md`."*

## Open Blockers

| ID | Mod / Area | Severity | Subsystem | Summary | Status |
|---|---|---|---|---|---|
| `BLK-001` | `marrow/gpu`, `marrow/ui`, `marrow/e2e` | Low | `package.blood` | `run.ts` now targets `pkg.rel`, but `gpu` (`3`) and `ui` (`1`) FFI tests are refused in shared-workspace `--db` runs because `package.blood` declares `ffi: Ffi { symbols: [] }`. | Open |
| `BLK-004` | Wave 5 tech mods | High | `marrow/host`, `marrow/sdk` | `marrow/host` (`1,116` LOC) hooks frames, ticks, rendering, input, resize, and HUD, but has no batched `RegisterBlock` / `RegisterItem` / `BlockInteract` / `BlockPlaced` / `ChunkUnload` / custom instanced model-render bridge yet. Required for `Mekanism`, `Ender IO`, and `Refined Storage` to place real blocks in Minecraft. | Planned (Wave 5) |
| `BLK-005` | `site` | Low | `marrowmc.com` | Hero Boot Race labels need syncing to exact `prism_startup.json` JAR/JiJ counts and title-vs-in-game labels; `ModToy` `Host.pos()` snippet should use `Vec3d` and exact service count; replace placeholder `install.ps1` with real release/build command; optionally swap sunset still to remove top-right tutorial toast. | Planned (Wave 4) |
| `BLK-006` | `marrow/cli`, `marrow/e2e`, `marrow/bench`, `site` | Medium | Tooling (Blood-first) | Replace remaining Bun/TS helper scripts (`marrow/e2e/{run,prop_suite,mc_driver,snapshot}.ts`, `marrow/bench/{extract_baselines,gen_200_mods,audit_mods_dir}.ts`, `site/scripts/gen_docs.ts`) with first-class pure-Blood `marrow` CLI subcommands (`diff-png`, `docs`, `gen-pack`, `e2e`, `launch`, `import-assets`) so the entire workflow has zero JS/Bun dependency outside `site/`. | Planned (Wave 4) |
| `BLK-009` | `marrow/host` | Medium | Standalone `1.7.10` | Dropped Forge + LWJGL3ify shim (standalone ecosystem only, zero fallbacks). Pure vanilla `1.7.10` standalone host requires our own clean LWJGL2-to-3 or Java 8 JNI launcher with zero Forge. | Open |
| `BLK-010` | `site`, `README.md`, `marrow/bench` | **Release Blocker** | Media & Benchmarks | Current screenshots (`rtx-*.webp`), demo video (`bloodstream-demo.mp4`), and FPS receipts in `site/` and `README.md` were captured on the archived pre-Marrow prototype — **placeholders only**. Before release, replace 100% of screenshots, videos, demos, comparisons, and benchmarks with real captures recorded straight from standalone Marrow on unmodified vanilla Minecraft (Bloodstream, Vitals, Optic, Siphon, Mekanism, Ender IO, Refined Storage, JEI). | Open |
| `BLK-011` | `marrow/ui`, `marrow/mods/vitals`, `marrow/mods/bloodstream` | Low | Live HUD polish | Visual inspection of live `26.1.2` & `1.21.1` screenshots showed non-ASCII middle dots (`·`) and active-pack marker rendering as `?` (ASCII-only 5×8 font), and the `More` toggle knob overlapping its label in `vitals.capsule`. | Open |
| `BLK-012` | `marrow/sim`, `marrow/sdk`, `marrow/mods/siphon`, `site` | Medium | SDK Purity | Delete Wave-1 prototype `sim.MachineKind.{Extractor,Conduit,Smelter}` and `Sim.node_add/link/step`. Replace with domain-neutral `marrow/graph` + `marrow/resource` + `marrow/craft` + `marrow/thermo` primitives and `World` service (`W6-sdk-v2`), then update `siphon`, `marrow bench`, and `/docs/worldgen-and-factories`. | Open |
| `BLK-013` | `marrow/gpu`, `marrow/mods/bloodstream`, `marrow/host` | Medium | In-world `1.21.1` | First live in-world capture (`385 FPS`, `0.134 ms` GPU pass) caught 4 bugs: default FBO alpha `A=0` (fix in `capture_png`), cool-grey sunset sky in `FSH_COMPOSITE`, `1.21.1` `pos/angles` zeroed (fixed in `W6-host-v2`), and `MarrowCursorScreen` background blur (fixed in `W6-host-v2`). | In progress |

## Resolved Blockers

| ID | Mod / Area | Summary | Resolution |
|---|---|---|---|
| `BLK-003` | `tests/bench` | Unmatched `10,256` vs `7,500` edges in 10k-node tick comparator | Aligned `JavaBlockEntityBench.java` to exact `7,500`-edge topology and bit-exact checksum (`62670352`, `62,970,000` transferred). Verified 1:1: Marrow `29.48 us/tick` (`0 B`) vs Java `HashMap` `181.44 us/tick` (`180 KB/tick`, `6.15x`) and `direct_ref_oop` `80.03 us/tick` (`2.71x`). |
| `BLK-002` | `cli`, `tests/e2e` | `package_tier` intra-tier conflicts | Updated to strict Tiers `0..6` with 3-color DFS for acyclic intra-Tier-5 mod deps across Proposal A layout. `marrow check .` passes `61 packages, 169 edges, 0 cycles, 0 upward deps`. |
| `BLK-007` | `marrow/host`, `marrow/runtime`, `marrow/e2e` | `26.1.2` screenshot captured during Mojang splash without visible `B` drawer | Added `HOST_READY` (`overlay == null && screen != null` × 5 frames) + `splash_done`, moved `HOOK_HUD_2D` post-`blitToScreen` before `flipFrame`, flushed UI onto FBO `0`, served `/screenshot` right after `ui.flush_gpu`. |
| `BLK-008` | `marrow/e2e`, `marrow/host` | `1.21.1` vanilla LWJGL 3.3.3 `GLFW.glfwGetTime` NPE under Java 25 | Switched `1.21.1` launcher to official LWJGL `3.4.1` (pre-`JNI_VERSION_24` `ThreadLocalUtil` fix), hooked `fgo.c` before `fam.f`, fixed `mStop` to `q()`. Both `26.1.2` and `1.21.1` pass snapshot diffs and exit `0`. |