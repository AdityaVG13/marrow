# Marrow E2E Suite

Unified unit, property-based, native FFI, and headless Minecraft verification built on `marrow/agent`'s loopback HTTP/1.1 API (no duplicate automation stack).

## Quick Start

```sh
bun marrow/e2e/run.ts
```

By default this runs `--tier fast` and writes `marrow/e2e/report.json` alongside a Markdown summary table. When `marrow.dll` or `marrow.exe` is not yet built, those checks report `pending_runtime` / `pending_cli` and exit `0` unless `--require-runtime` or `--require-cli` is passed.

## Flags

| Flag | Default | Purpose |
|---|---|---|
| `--tier <tier>` | `fast` | `fast`, `full`, `unit`, `props`, `host`, `native`, or `mc` |
| `--versions <list>` | `26.1.2,1.21.1,1.7.10` | Comma-separated Minecraft versions for live or dry-run MC checks |
| `--headless` / `--no-headless` | `--headless` | Pass `-Dmarrow.headless=true` (`GLFW_VISIBLE=GLFW_FALSE`, zero focus steal) |
| `--121-mode <mode>` | `vanilla` | Launch `1.21.1` as `vanilla` or `neoforge` |
| `--update-snapshots` | off | Record new golden PNGs into `marrow/e2e/snapshots/<mc-ver>/<keyframe>.png` |
| `--threshold <mae>` | `0.015` | Maximum normalized RGBA MAE (`0.015` = `1.5%`) before a snapshot fails |
| `--seed <u32>` / `--cases <n>` | `20261222` / `260` | PRNG seed and case count for `prop_suite.ts` |
| `--require-runtime` / `--require-cli` | off | Fail instead of reporting `pending_runtime` / `pending_cli` |
| `--marrow-dll <path>` / `--marrow-exe <path>` / `--clot <path>` | auto | Override discovered native runtime, CLI binary, or fused pack image |
| `--strict-workspace` | off (`on` in `full`) | Fail instead of reporting `pending_wave` for packages with check-refused tests |
| `--keep-temp` / `--json` | off | Retain isolated temp folders or print JSON output |

## Snapshot Workflow

1. Capture real golden frames from a built runtime:
   ```sh
   bun marrow/e2e/run.ts --tier mc --versions 26.1.2 --headless --update-snapshots
   ```
2. Verify subsequent runs against `marrow/e2e/snapshots/<mc-ver>/<keyframe>.png`:
   ```sh
   bun marrow/e2e/run.ts --tier mc --versions 26.1.2,1.21.1,1.7.10 --headless --threshold 0.015
   ```
3. On mismatch, inspect the 5× amplified diff PNG written to `C:\Users\Lukem\AppData\Local\Temp\opencode\marrow-e2e-diffs\` (or compare two files directly with `bun marrow/e2e/snapshot.ts compare <actual.png> <expected.png>`).

## Standalone Entry Points

- `bun marrow/e2e/snapshot.ts --self-test` — verifies the pure-Bun PNG codec and 5× diff generator.
- `pwsh marrow/e2e/run_props.ps1` — runs the seeded property-based suite (`prop_suite.ts` + `prop_test.blood`).
- `java --enable-native-access=ALL-UNNAMED marrow/e2e/NativeE2eTest.java --dll <marrow.dll>` — exercises the Java 25 FFM ABI, rings, hot-reload (`v1` -> `v2`), 3-in-60 trap quarantine (`crashy`), and live `marrow/agent` HTTP firewall.
- `bun marrow/e2e/mc_driver.ts --versions 26.1.2 --dry-run` — resolves PrismLauncher classpath and mod staging read-only without launching.

## Safety & Isolation

- `PrismLauncher` is strictly read-only; each Minecraft version boots inside an isolated temp `--gameDir` under `C:\Users\Lukem\AppData\Local\Temp\opencode\marrow-e2e-<ver>\`.
- Every `blood test` run uses a private `--db` path under temp.
- `NativeE2eTest.java` loads `marrow.dll` inside `Arena.global()` and never unloads it on Windows.