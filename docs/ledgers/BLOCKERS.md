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
| `BLK-001` | `marrow/e2e` | Medium | `e2e/run.ts` | `blood test -k "<pkg>."` refuses FFI tests in `gpu` (3) and `ui` (1); standalone `blood test marrow/<pkg>` passes (`9/9`, `8/8`). Switch `run.ts` to target `pkg.rel`. | Open |
| `BLK-002` | `marrow/cli`, `marrow/e2e` | Medium | DAG checker | `package_tier` places `agent` at Tier 2 (same as `gpu`/`ui`) and `bloodstream` at Tier 4 (same as `probe`), while `agent` depends on `gpu`/`ui` and `bloodstream` embeds `probe`. Split tiers cleanly (`gpu`/`ui` = 2, `agent` = 3, `runtime`/`cli` = 4, `mods` = 5, with `bloodstream` = 6 or intra-tier DAG check). | Open |
| `BLK-003` | `marrow/bench` | Low | Benchmarks | `JavaBlockEntityBench` uses `10,256` edges while `sim.build_demo_factory(10000)` uses `7,500` edges. Match edge counts identically for a strict 1:1 hardware receipt. | Open |
| `BLK-004` | Wave 5 tech mods | High | `marrow/host`, `marrow/sdk` | `marrow/host` (`1,116` LOC) hooks frames, ticks, rendering, input, resize, and HUD, but has no batched `RegisterBlock` / `RegisterItem` / `BlockInteract` / `BlockPlaced` / `ChunkUnload` / custom instanced model-render bridge yet. Required for `Mekanism`, `Ender IO`, and `Refined Storage` to place real blocks in Minecraft. | Planned (Wave 5) |
| `BLK-005` | `site` | Low | `marrowmc.com` | Hero Boot Race labels need syncing to exact `prism_startup.json` JAR/JiJ counts and title-vs-in-game labels; `ModToy` `Host.pos()` snippet should use `Vec3d` and exact service count; replace placeholder `install.ps1` with real release/build command; optionally swap sunset still to remove top-right tutorial toast. | Planned (Wave 4) |
| `BLK-006` | `marrow/cli`, `marrow/e2e`, `marrow/bench`, `site` | Medium | Tooling (Blood-first) | Replace remaining Bun/TS helper scripts (`marrow/e2e/{run,prop_suite,mc_driver,snapshot}.ts`, `marrow/bench/{extract_baselines,gen_200_mods,audit_mods_dir}.ts`, `site/scripts/gen_docs.ts`) with first-class pure-Blood `marrow` CLI subcommands (`diff-png`, `docs`, `gen-pack`, `e2e`, `launch`, `import-assets`) so the entire workflow has zero JS/Bun dependency outside `site/`. | Planned (Wave 4) |
| `BLK-007` | `marrow/e2e`, `marrow/host`, `marrow/runtime` | High | Live MC `26.1.2` | Headless vanilla `26.1.2` boots (`2.95 ms`, `traps=0`, `/tree` shows `B` drawer, exit `0`), but `/screenshot` fires during the Mojang Studios loading splash and does not show the rendered `B` drawer yet. Wait for post-splash title screen (`overlay == null`), render `ui.flush_gpu` on top of the title screen frame on the default FBO before swap, and serve `/screenshot` after `HOOK_HUD_2D`. | In progress |
| `BLK-008` | `marrow/host` | High | Live MC `1.21.1` | Headless vanilla `1.21.1` boots (`3.45 ms`, `traps=0`, `/tree` OK), then throws `NullPointerException` in `GLFW.glfwGetTime` / `IncompatibleClassChangeError` (`AppClassLoader` vs `CallbackI`) in `fam` under Java 25, returning `503` on `/screenshot`. Investigate `fam` bytecode transform / Java 21 vs LWJGL 3.3.3. | In progress |
| `BLK-009` | `marrow/host` | Medium | Standalone `1.7.10` | Dropped Forge + LWJGL3ify shim (standalone ecosystem only, zero fallbacks). Pure vanilla `1.7.10` standalone host requires our own clean LWJGL2-to-3 or Java 8 JNI launcher with zero Forge. | Open |
| `BLK-010` | `site`, `README.md`, `marrow/bench` | **Release Blocker** | Media & Benchmarks | Current screenshots (`rtx-*.webp`), demo video (`bloodstream-demo.mp4`), and FPS receipts in `site/` and `README.md` were captured on the archived pre-Marrow prototype — **placeholders only**. Before release, replace 100% of screenshots, videos, demos, comparisons, and benchmarks with real captures recorded straight from standalone Marrow on unmodified vanilla Minecraft (Bloodstream, Vitals, Optic, Siphon, Mekanism, Ender IO, Refined Storage, JEI). | Open |

## Resolved Blockers

| ID | Mod / Area | Summary | Resolution |
|---|---|---|---|
| *(none yet)* | — | — | — |