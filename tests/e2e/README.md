# Marrow E2E Suite

Unified unit, property-based, native FFI, and headless Minecraft verification built on `packages/agent/agent`'s loopback HTTP/1.1 API (no duplicate automation stack).

## Quick Start

```sh
bun tests/e2e/run.ts
```

By default this runs `--tier fast` and writes `tests/e2e/report.json` alongside a Markdown summary table. When `marrow.dll` or `marrow.exe` is not yet built, those checks report `pending_runtime` / `pending_cli` and exit `0` unless `--require-runtime` or `--require-cli` is passed.

## Flags

| Flag | Default | Purpose |
|---|---|---|
| `--tier <tier>` | `fast` | `fast`, `full`, `unit`, `props`, `host`, `native`, or `mc` |
| `--versions <list>` | `26.1.2,1.21.1` | Comma-separated vanilla Minecraft versions (`1.7.10` reports `pending_standalone_1_7_10`, `BLK-009`) |
| `--headless` / `--no-headless` | `--headless` | Pass `-Dmarrow.headless=true` (`GLFW_VISIBLE=GLFW_FALSE`, zero focus steal) |
| `--update-snapshots` | off | Record new golden PNGs into `tests/e2e/snapshots/<mc-ver>/<keyframe>.png` |
| `--threshold <mae>` | `0.015` | Maximum normalized RGBA MAE (`0.015` = `1.5%`) before a snapshot fails |
| `--seed <N\|0xHEX>` / `--cases <n>` | `0x6D6172726F77` / `285` | PRNG/world seed (`120265299357559`) and default case count for `prop_suite.ts` and `run_props.ps1` (`run.ts` defaults `--cases` to `260`) |
| `--require-runtime` / `--require-cli` | off | Fail instead of reporting `pending_runtime` / `pending_cli` |
| `--marrow-dll <path>` / `--marrow-exe <path>` / `--clot <path>` | auto | Override discovered native runtime, CLI binary, or fused pack image |
| `--strict-workspace` | off (`on` in `full`) | Fail instead of reporting `pending_wave` for packages with check-refused tests |
| `--keep-temp` / `--json` | off | Retain isolated temp folders or print JSON output |

## Snapshot Workflow

1. Capture real golden frames from a built runtime:
   ```sh
   bun tests/e2e/run.ts --tier mc --versions 26.1.2 --headless --update-snapshots
   ```
2. Verify subsequent runs against `tests/e2e/snapshots/<mc-ver>/<keyframe>.png`:
   ```sh
   bun tests/e2e/run.ts --tier mc --versions 26.1.2,1.21.1,1.7.10 --headless --threshold 0.015
   ```
3. On mismatch, inspect the 5× amplified diff PNG written to `C:\Users\Lukem\AppData\Local\Temp\opencode\marrow-e2e-diffs\` (or compare two files directly with `bun tests/e2e/snapshot.ts compare <actual.png> <expected.png>`).

## Standalone Entry Points

- `bun tests/e2e/snapshot.ts --self-test`: verifies the pure-Bun PNG codec and 5× diff generator.
- `pwsh tests/e2e/run_props.ps1`: runs the seeded property-based suite (`prop_suite.ts` + `prop_test.blood`).
- `java --enable-native-access=ALL-UNNAMED tests/e2e/NativeE2eTest.java --dll <marrow.dll>`: exercises the Java 25 FFM ABI, rings, hot-reload (`v1` -> `v2`), 3-in-60 trap quarantine (`crashy`), and live `packages/agent/agent` HTTP firewall.
- `bun tests/e2e/mc_driver.ts --versions 26.1.2 --dry-run`: resolves PrismLauncher classpath and mod staging read-only without launching.

## Native CLI Subcommands

The native `marrow` CLI (`cli/`) exposes the following Blood-first testing and capture commands:

- `marrow prop [--seed <N|0xHEX>] [--cases <N>] [--json]`: runs deterministic SplitMix64 property-based suites across pure-Blood packages (default seed `0x6D6172726F77`).
- `marrow arena-init --version <V> --game-dir <d>`: creates a deterministic superflat arena world for headless runs.
- `marrow capture-docs [--slug <s>] [--out <d>] [--list]`: captures docs DemoStage media and encodes web assets.
- `marrow encode-web <in> -o <out.webp|out.webm>`: encodes PNG/MP4/MVID inputs with Pareto WebP/VP9 flags.

## 1:1 Upstream Pixel-Diff Parity (`mod_parity.ts`)

`tests/e2e/mod_parity.ts` checks Marrow frames against upstream NeoForge (`1.21.1`) or vanilla golden baselines listed in `tests/e2e/parity_cases.json` (seed `0x6D6172726F77`, `1280x720`, `guiScale: 2`, `time: 6000`, `weather: clear`, `ALSOFT_DRIVERS=null`).

Default tolerances are strict:

- Full frame: `max_mae_full = 0.002` (normalized RGBA MAE, `0.2%`)
- Exact GUI/model crop: `max_mae_crop = 0.001` (`0.1%`; `0.002` for 3D `laser_node_3d` angles)
- Changed pixels: `max_changed_pixel_pct = 0.5%`

Common commands:

```sh
bun tests/e2e/mod_parity.ts --list
bun tests/e2e/mod_parity.ts --self-test
bun tests/e2e/mod_parity.ts --check-missing C:\Users\Lukem\AppData\Local\Temp\opencode\parity-ref
bun tests/e2e/mod_parity.ts --compare C:\Users\Lukem\AppData\Local\Temp\opencode\parity-ref C:\Users\Lukem\AppData\Local\Temp\opencode\parity-marrow --out-report C:\Users\Lukem\AppData\Local\Temp\opencode\parity-report.json --strict
bun tests/e2e/mod_parity.ts --crop-only frame.png 272,140,544,404 crop.png
```

When a compiled `marrow` CLI binary is present, `mod_parity.ts` runs `marrow diff-png --json` on both the full frame and temporary pure-TypeScript PNG crop pairs (deleted in `finally`). Otherwise it uses the pure-Bun codec and 5x diff generator in `tests/e2e/snapshot.ts`. Exit code is `0` only when every selected case is `PASS`, `1` on `FAIL` (or missing frames without `--strict`), and `2` on invalid arguments or missing frames under `--strict`.

### Capturing Upstream Reference Frames

Capture upstream NeoForge screenshots into an isolated, untracked temp folder (for example `C:\Users\Lukem\AppData\Local\Temp\opencode\parity-ref\<id>.png`). Never commit upstream reference PNGs to the repository, and keep PrismLauncher profiles read-only. Match `parity_cases.json` `defaults.options` (`1280x720`, `guiScale:2`, `renderClouds:false`, `bobView:false`, `fov:70`, `soundCategory_master:0.0`), launch with `ALSOFT_DRIVERS=null`, teleport to each case's `(x, y, z, yaw, pitch)` in player-feet coordinates, and save `<id>.png` (or `<mod>/<id>.png`).

## Safety & Isolation

- `PrismLauncher` is strictly read-only; each Minecraft version boots inside an isolated temp `--gameDir` under `C:\Users\Lukem\AppData\Local\Temp\opencode\marrow-e2e-<ver>\`.
- Every `blood test` run uses a private `--db` path under temp.
- `NativeE2eTest.java` loads `marrow.dll` inside `Arena.global()` and never unloads it on Windows.