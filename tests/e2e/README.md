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
| `--seed <N\|0xHEX>` / `--cases <n>` | `0x6D6172726F77` / `100` | PRNG/world seed (`120265299357559`) and property test cases per suite (`1..1000000`) passed to `marrow prop` |
| `--require-runtime` / `--require-cli` | off | Fail instead of reporting `pending_runtime` / `pending_cli` |
| `--marrow-dll <path>` / `--marrow-exe <path>` / `--clot <path>` | auto | Override discovered native runtime, CLI binary, or fused pack image |
| `--strict-workspace` | on | Kept for compatibility; check-refused Blood tests always fail with status `refused` and exit code `1` |
| `--dry-run` | off | Resolve the MC launch plan without launching Minecraft |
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
3. On mismatch, inspect the 5x amplified diff PNG written to `%TEMP%\opencode\marrow-e2e-diffs\` (or run `marrow snapshot --actual <dir> --golden <dir>` for a directory or `marrow diff-png <actual.png> <expected.png> --diff-out <diff.png>` for two files).

## Standalone Entry Points

- `marrow snapshot --actual <dir> --golden <dir> [--diff-dir <dir>] [--update] [--max-mae <f64>] [--json]`: verifies captured PNG frames against golden baselines and writes 5x diff PNGs on mismatch.
- `marrow prop [--seed <N|0xHEX>] [--cases <N>] [--json]`: runs the seeded native Blood property-based suites (pair with `marrow check .` for workspace DAG checks).
- `java --enable-native-access=ALL-UNNAMED tests/e2e/NativeE2eTest.java --dll <marrow.dll>`: exercises the Java 25 FFM ABI, rings, hot-reload (`v1` -> `v2`), 3-in-60 trap quarantine (`crashy`), and live `packages/agent/agent` HTTP firewall.
- `bun tests/e2e/mc_driver.ts --versions 26.1.2 --dry-run`: resolves PrismLauncher classpath and mod staging read-only without launching.

## Native CLI Subcommands

The native `marrow` CLI (`cli/`) exposes the following Blood-first testing and capture commands:

- `marrow prop [--seed <N|0xHEX>] [--cases <N>] [--json]`: runs deterministic SplitMix64 property-based suites across pure-Blood packages (default seed `0x6D6172726F77`, default `100` cases per suite).
- `marrow snapshot --actual <dir> --golden <dir> [--diff-dir <dir>] [--update] [--max-mae <f64>] [--json]`: compares captured PNG directories against golden baselines and emits 5x diff PNGs on mismatch.
- `marrow diff-png <a.png> <b.png> [--crop x,y,w,h] [--diff-out <diff.png>] [--max-mae <0..1>] [--json]`: compares two PNG files directly with optional integer crop.
- `marrow check [workspace-root] [--blood] [--strict-wiring] [--json]`: verifies the strict package dependency DAG and optional strict-wiring rules.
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
bun tests/e2e/mod_parity.ts --check-missing %TEMP%\opencode\parity-ref
bun tests/e2e/mod_parity.ts --compare %TEMP%\opencode\parity-ref %TEMP%\opencode\parity-marrow --out-report %TEMP%\opencode\parity-report.json --strict
marrow diff-png ref.png actual.png --crop 272,140,544,404 --json
```

`mod_parity.ts` delegates full-frame and cropped PNG diffing directly to `marrow diff-png --crop x,y,w,h --json` (use `marrow snapshot` for directory-level golden checks), resolving `--marrow-exe`, `MARROW_BIN`, `MARROW_EXE`, repo-local builds, `PATH`, and `~/.local/bin`. Exit code is `0` only when every selected case is `PASS`, `1` on `FAIL` (or missing frames without `--strict`), and `2` on invalid arguments or missing frames under `--strict`.

### Capturing Upstream Reference Frames

Capture upstream NeoForge screenshots into an isolated, untracked temp folder (for example `%TEMP%\opencode\parity-ref\<id>.png`). Never commit upstream reference PNGs to the repository, and keep PrismLauncher profiles read-only. Match `parity_cases.json` `defaults.options` (`1280x720`, `guiScale:2`, `renderClouds:false`, `bobView:false`, `fov:70`, `soundCategory_master:0.0`), launch with `ALSOFT_DRIVERS=null`, teleport to each case's `(x, y, z, yaw, pitch)` in player-feet coordinates, and save `<id>.png` (or `<mod>/<id>.png`).

## Safety & Isolation

- `PrismLauncher` is strictly read-only; each Minecraft version boots inside an isolated temp `--gameDir` under `%TEMP%\opencode\marrow-e2e-<ver>\`.
- Every `blood test` run uses a private `--db` path under temp.
- `NativeE2eTest.java` loads `marrow.dll` inside `Arena.global()` and never unloads it on Windows.