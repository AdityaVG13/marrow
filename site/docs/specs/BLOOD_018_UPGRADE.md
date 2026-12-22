# Blood `0.0.18` Toolchain Migration Plan (`Hona/marrow`)

**Recommendation:** Unify all three mesh targets (`adais` Windows `x86_64`, `air` macOS `arm64`, `vps` Linux `x86_64`) on **`anomalyco/blood-private` `v0.0.18`** (`2026-12-22`, commit `a0633a5c86fade72ad02e50f47094f1d9d3d4508`), retiring the `0.0.12` vs `0.0.13` split-toolchain compatibility tax.

**Re-audit summary (commit `85e14f9`):** Across all **64 workspace packages** (`458` `.blood` files, `241,067` lines) plus root `workspace.blood` and `tests/e2e/prop_test.blood` (`460` tracked `.blood` files, `241,850` lines), the mandatory source-code breaking diff is **14 sites across 5 `.blood` files**: **13** `std.sys` layer/call sites across 4 files plus **1** `@budget` `=` to `:` normalization in 1 file. Adding **2** manifest updates (`workspace.blood` toolchain pin and `examples/probe/package.blood` `unloaded` normalization) and **1** user-facing `marrow skill` idiom section (`cli/cmd_new_check.blood:1102-1112`) brings the full atomic cutover to **17 edit sites across 8 files** (plus 7 optional comment-only version notes). **Zero new breaking sites** were introduced across `+102,356 / -6,942` lines added between the prior audit (`b8bc0bb`, 259 `.blood` files under `marrow/**`) and `85e14f9` (`85e14f953bd5d2973f29efd52c69a1ed3038b79f`); only paths and line numbers shifted after the `5519be4` layout reorganization and Wave 5-8 additions. *(Note: the prior revision's headline reported "12 call/layer sites across 4 source files" while listing the exact same 13 sites (`2 + 1 + 1 + 5 + 4 = 13`); this revision corrects that arithmetic to 13 call/layer sites, 14 total source-code breaking sites.)*

**Status update (`96d15ba`):** Workspace member count is now **`63`** (`packages/game/sim` deleted in `96d15ba`, `BLK-012` closed), strictly below the old 64-member compiler seed cap. Two cutover items are **already fixed**: `R4` (`packages/core/pack/lib.blood:1244` `@budget` `=` -> `:`, landed in `3e4546d`, squashed from `bd93987`) and `M2` (`examples/probe/package.blood:4` `batches` -> `unloaded`, landed in `15d7ac8`). Remaining mandatory source-code breaks drop from `14` across `5` files to **`13` across `4` files** (`R1..R3`, re-checked via `git grep`), and remaining atomic cutover edits drop from `17` across `8` files to **`15` across `6` files** (`R1..R3` + `M1` + `C1`).

| Host | Current Baseline | Target Archive (`v0.0.18`) | Published SHA-256 |
|---|---|---|---|
| `vps` (`linux-x86_64`) | Unpinned / `0.0.13` | `blood-0.0.18-linux-x86_64.tar.gz` | `ec2498ae0e45470468e45f95a1bf99252517fa20f1eee1e14602387c369d0101` |
| `air` (`macos-arm64`) | `blood 0.0.13` (`#a5e704d9`) | `blood-0.0.18-macos-arm64.tar.gz` | `89dae9ca975f6771de0d59cee53d4bfebb650ceaed07ceded2f88d70af4a3adb` |
| `adais` (`windows-x86_64`) | `blood 0.0.12` (`#8bc281f0`) | `blood-0.0.18-windows-x86_64.zip` | Built via `windows.yml` `cold_bootstrap` or `vps -> adais` cross-emit |

---

## 1. Windows `0.0.18` Status & Exact Bootstrap Options

### 1.1 Why `v0.0.13..v0.0.18` Lack Prebuilt Windows Release ZIPs
- **Immutable release gate:** `anomalyco/blood-private` `.github/workflows/compiler-release.yml` publishes immutable GitHub releases (`publish=true`). Existing tags and release assets are never overwritten or amended after publish.
- **Opt-in Windows staging:** Including `blood-<ver>-windows-x86_64.zip` requires running `.github/workflows/windows.yml` (`cold_bootstrap=true`) at `release_sha` *before* cutting the release, then passing `-f include_windows=true -f windows_artifact_run=<run-id>` to `compiler-release.yml`.
- **Current seed state:** Releases `v0.0.13` through `v0.0.18` were cut with default `include_windows=false` (Windows `x86_64` is experimental in `0.x`). Consequently, `.github/release/seed.json` (`"tag": "v0.0.18"`) pins only `linux-x86_64` and `macos-arm64`, and `windows.yml` PR preflight skips `B0/B1` compiler steps (`has_seed=false`) until a `cold_bootstrap` ZIP is produced.

### 1.2 How `.github/workflows/windows.yml` `cold_bootstrap` Works
1. **`cold-bootstrap-emit` (`blacksmith-32vcpu-ubuntu-2404`):**
   - Sparse-checkouts `anomalyco/blood-private` excluding `apps/` (staying under the seed's 64-package cap) and downloads the pinned Linux `v0.0.18` seed via `.github/release/seed.sh linux-x86_64`.
   - Stages the compiler bootstrap workspace (`tools/stage-bootstrap-ws.sh` from `tools/bootstrap-members.txt`) and builds Linux Stage 1 (`blood.drive.main` -> `blood-stage1`).
   - Emits Win64 LLVM IR shards via `blood-stage1 --db <db> build --emit-ir --target x86_64-pc-windows-msvc blood.drive.main -o win-ir/blood` (`MANIFEST.txt`, `bootstrap.ps1`, `.ll` shards, staged `native/*.c`, and `.res` UTF-8 `RT_MANIFEST` + `FileVersionInfo`).
2. **`cold-bootstrap-windows` (`windows-2025`):**
   - Enters `VsDevShell -Arch amd64`, provisions LLVM `21.1.8` (`clang.exe`, `lld-link.exe`, `LLVM-C.dll`), compiles all `.ll` and `native/*.c` units in parallel (`-O2 -Wno-override-module -fms-runtime-lib=dll --target=x86_64-pc-windows-msvc`), and links `blood-b0.exe` via `lld-link.exe`.
   - Runs the native 3-stage self-hosted fixed-point bootstrap (`B0 -> B1 -> B2 [-> B3]`, asserting SHA-256 identity `B1 == B2` or `B2 == B3`).
   - Builds `b3-bdev.exe` and sealed K2 `std-store` (`sysroot.k2`), stages `share/blood/{skill,migrations}`, packages `blood-0.0.18-windows-x86_64.zip` + `SHA256SUMS.txt` (`tools/install/package-windows.ps1`), and runs a hermetic `install.ps1` -> K2 `query-v2` build/test -> `uninstall.ps1` smoke gate.
3. **`cold-bootstrap-gate` (`ubuntu-latest`):**
   - Verifies `SHA256SUMS.txt` and `tools/check-release-tarball.sh --strict --name blood --target windows-x86_64`, uploading the 30-day Actions artifact **`blood-windows-x86_64-cold-bootstrap`**.

### 1.3 Option A: Single-Command CI Dispatch (Recommended Canonical ZIP)
Dispatch `windows.yml` pinned to tag `v0.0.18` (`a0633a5c86fa`) after explicit user approval (not yet triggered), then download the gated archive once complete:

```powershell
gh workflow run windows.yml -R anomalyco/blood-private --ref v0.0.18 -f cold_bootstrap=true
gh run download <run-id> -R anomalyco/blood-private -n blood-windows-x86_64-cold-bootstrap -D C:\Users\Lukem\AppData\Local\Temp\opencode\blood-018-win
```

### 1.4 Option B: Local Mesh Cross-Emit (`vps` Linux `0.0.18` -> `adais` Windows `clang` + `lld-link`)
Because `blood-0.0.18-linux-x86_64.tar.gz` is already published, `vps` skips Stage 0->1 and emits Win64 IR directly in ~90 seconds with zero Actions queue wait:

```bash
# 1. On vps (linux-x86_64 with blood 0.0.18 installed):
git -C /tmp/blood-private checkout v0.0.18
sh /tmp/blood-private/tools/stage-bootstrap-ws.sh /tmp/bws
(cd /tmp/bws && BLOOD_STD_STORE=0 BLOOD_OBJ_CACHE=0 blood --db /tmp/k2-emit \
  build --emit-ir --target x86_64-pc-windows-msvc blood.drive.main -o /tmp/win-ir/blood)
```

```powershell
# 2. On adais (windows-x86_64, inside VS2022 VsDevShell -Arch amd64 with LLVM clang + lld-link):
Get-ChildItem C:\temp\win-ir\blood -Filter *.ll | ForEach-Object -Parallel {
  clang.exe -c -O2 -Wno-override-module -fms-runtime-lib=dll --target=x86_64-pc-windows-msvc $_.FullName -o "$($_.FullName).obj"
}
lld-link.exe /NOLOGO /Brepro /SUBSYSTEM:CONSOLE /STACK:8388608 /NODEFAULTLIB:libcmt /OPT:REF /OPT:SAFEICF /DEBUG:NONE `
  /OUT:C:\temp\blood-b0.exe C:\temp\win-ir\blood\*.obj C:\temp\win-ir\blood\*.res `
  kernel32.lib synchronization.lib bcrypt.lib ws2_32.lib legacy_stdio_definitions.lib msvcrt.lib ucrt.lib vcruntime.lib
# Self-host B1 + sealed K2 std-store from local blood-private@v0.0.18 checkout and package ZIP:
C:\temp\blood-b0.exe --db C:\temp\s1 build blood.drive.main --target x86_64-pc-windows-msvc -o C:\temp\b1\blood.exe
C:\temp\b1\blood.exe --db C:\temp\s2 build bdev.main -o C:\temp\b1\bdev.exe
C:\temp\b1\blood.exe build --std-store C:\temp\b1\std-store
pwsh -NoProfile -File tools/install/package-windows.ps1 -Version 0.0.18 -BloodExe C:\temp\b1\blood.exe -BdevExe C:\temp\b1\bdev.exe -StdStoreDir C:\temp\b1\std-store -OutDir C:\temp\dist
```

---

## 2. Audit of `BLD-001..020` Against `0.0.13..0.0.18`

Audited against `v0.0.18` `std.sig`, `pkg.sig`, `UPGRADE.md`, `api-diff.txt`, `v0.0.13..v0.0.18` release notes, and `anomalyco/blood-private@v0.0.18` compiler/runtime sources:

| ID | Fixed in `0.0.18`? | Evidence / Source & PR (`anomalyco/blood-private@v0.0.18`) | Remaining Action in Marrow |
|---|---|---|---|
| `BLD-001` | **No** *(hardened, not unloadable)* | `std/rt/win32.blood` (`@c_fn("blood_win_fls_dtor")`) frees FLS handles with zero TLS/heap touch, but `win_fls_ensure_index` `CDYLIB LIFETIME INVARIANT` explicitly states `--cdylib` DLLs remain process-pinned (no `FlsFree` on `DLL_PROCESS_DETACH`). | **Keep** `packages/engine/sys/c/dynload.c` 1,024-slot `HMODULE` retirement ring and Java `Arena.global()` binding. |
| `BLD-002` | **No** *(workflow ready)* | `v0.0.13..v0.0.18` shipped with `include_windows=false`; `.github/workflows/windows.yml` `cold_bootstrap` builds and gates `blood-0.0.18-windows-x86_64.zip` cleanly. | Stage `0.0.18` Windows ZIP via section 1.3 or 1.4; request `include_windows=true` on `v0.0.19+`. |
| `BLD-003` | **Yes** | `std.Vec.{try_pop,try_remove,zeroed_u8,into_str}` and `std.bytes.{Bytes.into_str,Bytes.into_str_lossy,of_str}` exist in `0.0.18` `std.sig` on all OSes. | Close `BLD-003` on cutover; drop `0.0.12` workarounds in `site/docs/specs/MARROW_ARCHITECTURE.md` section 0. |
| `BLD-004` | **Partial** | K2 (`query-v2`, `.blood/store-main`) auto-syncs without `blood load .` and locks `owner` via non-blocking `ReadNonBlockNoFollow` + `flock` (`compiler/store_v2/open_session_lock_tests.blood`), but parallel writers on one checkout still contend on one store lock. | Drop `--db` for interactive single-process runs; **keep** isolated `--db <temp>` for parallel multi-package `marrow` subprocesses and agent swarms. |
| `BLD-005` | **Mostly** *(2 of 3 fixed)* | K2 `blood test` links package `ffi` for `extern service` tests (`compiler/drive/test_run/runner_ffi_tests.blood`, `#5554` repeatable `-k`/`--exact`/`-x`), and `blood check <dir>/` works directly (`windows.yml`: `blood check std/ compiler/ pkg/`). `blood build` still takes `<pkg>.main` or `<pkg> --cdylib`. | Close `-k` FFI and `check <dir>` items; use `blood check` / `blood check <dir>/` and `blood test -k`; keep `blood build cli.main` / `blood build <pkg> --cdylib`. |
| `BLD-006` | **No** *(by design)* | `compiler/drive_core/workspace/discover.blood` (`pkg_member_escapes`) and `ReparsePoint` checks intentionally refuse `../` members and symlinked/junctioned directories. | Keep `workspace.blood` at repo root and full-copy temp dirs in `tests/e2e/prop_test.blood`. |
| `BLD-007` | **No** | `compiler/drive_core/workspace/manifest/parse.blood` (`PackageManifest`) still requires `unloaded: [...]` or `batches` `exclude` for data-only `.blood` files. | **Done (`15d7ac8`):** `examples/probe/package.blood:4` now uses `unloaded: ["examples/probe/marrow.blood"]` (`14/14` mod/kit/example manifests aligned). |
| `BLD-008` | **Yes** | Option 1B visibility (`language.md`, `compiler/check/sealed_field_tests.blood`, `std.meta.Field.private`): `priv` struct fields are `(pkg, ns)`-constructible inside same-namespace methods while sealed outside (`sealed_field_write`). | Close `BLD-008`; tighten internal struct fields in `packages/core/pack` back to `priv`. |
| `BLD-009` | **No** | `std.sync.Shared.with_mutex` retains second-class inline callback escape bounds (`compiler/own/sig/ceiling.blood`). | Keep intermediate buffer copy in `packages/sdk/sim_host.blood` (`SimHost.recv`, `SimHost.asset`). |
| `BLD-010` | **Partial** | `compiler/syntax/parse/attr.blood:12` accepts only `Punct.Colon` (`:`) for named attribute keys, and `compiler/eval/budget_tests.blood` wires `@budget` on `test` in VM runs, though `perf.md` still advises `priv fn` wrappers for native inlining fidelity. | **`R4` fixed (`3e4546d`, squashed from `bd93987`):** `packages/core/pack/lib.blood` (was line `1244`, now `1326`) uses `:`; keep `priv fn` `@budget(max_heap_allocs: 0)` wrappers. |
| `BLD-011` | **Partial** | `Keyword.Region` stays reserved in binding position (`token/kinds.blood`), while `words.blood` allows `.region` in member position (`WordPosition.Member`) and `r#region` escaped identifiers. | Keep `crop_region` / `r#region` (7 existing `r#region` sites) for local/method names (`provide { std.mem.Arena }` replaces `region` blocks). |
| `BLD-012` | **No** | `compiler/syntax/parse/item.blood` (`item_fn`) still parses `parse_needs_row` strictly before `parse_fails_row`. | Keep `needs { ... } fails { ... }` signature order. |
| `BLD-013` | **Yes** | `compiler/eval/interp_const.blood` implements blob-backed `@include_bytes` constants (embedded in native builds; linked-BIR VM eval reports `Gap` on blob consts). | Close `BLD-013`; adopt `@include_bytes` for built-in GLSL shaders, pixel font atlases, and `marrow skill` templates. |
| `BLD-014` | **Partial** *(SIMD yes; `std140` no)* | `0.0.18` `std.simd` ships full `f32x2`/`f32x4`/`f32x8` (`load_slice`, `store_slice`, `fma`, `sqrt`, `min`, `max`, `clamp`, `reduce_*`, `select`). `pkg/abi/shader_decl.blood` emits WGSL, HLSL, Metal, and C, not OpenGL GLSL `std140`. | Adopt `std.simd.f32x4`/`f32x8` in `packages/core/math` & `packages/game/graph` SoA loops (`packages/game/sim` deleted in `96d15ba`); keep `UBO_*` `std140` offsets in `packages/core/wire` until `Dialect.GlslStd140` lands. |
| `BLD-015` | **No** | `RuleId.BoolParamFlag` remains enabled at `Severity.Advice` (`compiler/lint/types.blood`), exiting `0` (`blood lint` fails only on `Severity.Warning`) and supporting `LintConfig.allowed`. | Keep open as low-priority style tuning (or replace 2-bool flags with enums). |
| `BLD-016` | **Mostly** *(3 of 4 fixed)* | `0.0.18` adds `blood profile --static --cdylib PKG` & `--asm --cdylib --fn SYM PKG` (`cookbook.md`), static BIR alloc-witness propagation (`compiler/emit/budget_audit.blood`), and 2-arg MSVC `_setjmp` (`llvm.frameaddress.p0` in `llvm_cdylib_embed.blood`) + per-export arena scratch reset. | Adopt `blood profile --static --cdylib runtime` in `marrow bench`; narrow `BLD-016` to foreign-thread slab retention controls. |
| `BLD-017` | **No** | Bitfields exist only inside `tools/blood-bindgen` C AST lowering, not as a user `@bitfield(u64)` attribute. | Keep manual bit-packing helpers on `ResourceKey` and `BlockPos`. |
| `BLD-018` | **Partial** | `0.0.18` adds intrinsic `std.bytes.{load,store}_u{16,32,64}_{le,be}_slice`, `std.simd.*.load_slice`, and `std.sys.Fs.mmap_ro_os` (`std.ReadMap`), without generic `view_slice<T>` struct casting. | Use intrinsic `std.bytes.load_*_le` on `.clot` `[u8]` views; keep `BLD-018` open for typed struct slice casting. |
| `BLD-019` | **Partial** | `compiler/emit/budget_audit.blood` and `blood profile --prove` / `--alloc` statically trace BIR allocation witnesses, though `blood check` has no `@no_alloc` effect gate yet. | Pair `@budget(max_heap_allocs: 0)` tests with `blood profile --static --cdylib runtime` in CI. |
| `BLD-020` | **Yes** | `0.0.18` `std.sig` ships `std.hash.crc32c` / `std.hash.crc32c_from` and full `std.simd.u32x8` + `std.simd.boolx8.bitmask` primitives. | Close `BLD-020`; adopt `crc32c` in `packages/core/save/wal.blood` and `u32x8` in `TrigramIndex` / `TagDef` queries. |

### 2.1 Post-Audit Ledger Highlights (`BLD-021..029`, `BLD-033..034`)
Entries added to `site/docs/ledgers/BLOOD_FEEDBACK.md` after the initial `b8bc0bb` audit were checked against `v0.0.18` `std.sig` and the `v0.0.18` Blood skill. Three are already resolved in `0.0.18` (and can be closed during Step 3); the rest (`BLD-021`, `BLD-022`, `BLD-024`, `BLD-026..029`, `BLD-034`) remain open for follow-up evaluation:
- **`BLD-023` (SoA layout): Yes.** `@derive(std.SoA)` (`trait std.SoA`, `std.derive_soa`) emits `{T}.SoA` with sealed `priv std.Vec<F>` columns, `{T}.SoA.View`, `Ref`, `Iter`, `push`, `pop`, and `swap_remove`.
- **`BLD-025` (`f16` pack/unpack): Yes.** `0.0.18` ships `f16` and `std.f{16,32,64}` conversion/bitcast intrinsics (`std.f32.to_f16`, `std.f16.to_f32`, `std.f64.to_f16`, `std.f16.to_f64`, `std.f16.to_bits`, `std.f16.from_bits`).
- **`BLD-033` (`test_deps` in `package.blood`): Yes.** `PackageManifest` supports `test_deps` with unique names across `deps` and `test_deps`.

---

## 3. Breaking Changes & `0.0.18` Audit Across Workspace (`85e14f9`)

### 3.0 Workspace Scan Scope
Every tracked `.blood` file in the repository (`git ls-files '*.blood'` = `460`) was parsed with comments and string/raw/block/char literals stripped for code checks, and also scanned raw for version strings, emitted templates, comments, and manifest fields. All `213` unique `std.*` references in source files were checked against `v0.0.18` `std.sig` (`6,170` public items), `api-diff.txt` (`v0.0.17 -> v0.0.18`), `UPGRADE.md`, `v0.0.13..v0.0.18` release notes, and the `v0.0.18` Blood skill.

| Scope | Packages | `.blood` Files | Lines | `test` Blocks |
|---|---:|---:|---:|---:|
| `packages/` | 49 | 296 | 136,121 | 513 |
| `kits/` | 2 | 10 | 4,117 | 22 |
| `mods/` | 6 | 97 | 79,168 | 193 |
| `examples/` | 6 | 43 | 11,660 | 70 |
| `cli/` | 1 | 12 | 10,001 | 15 |
| **Workspace members subtotal** | **64** | **458** *(64 `package.blood`, 14 `marrow.blood`, 380 source)* | **241,067** | **813** |
| `workspace.blood` (root manifest) | 0 | 1 | 68 | 0 |
| `tests/e2e/prop_test.blood` (standalone template) | 0 | 1 | 715 | 6 |
| **Grand total scanned** | **64** | **460** | **241,850** | **819** |

*(Update at `96d15ba`: `packages/game/sim` was deleted and `BLK-012` closed. `workspace.blood` now lists **`63`** workspace members: `48` `packages/`, `2` `kits/`, `6` `mods/`, `6` `examples/`, `1` `cli/`.)*

### 3.1 Exact Breaking-Site Table (Grouped by Rule)

#### Rollup by Rule

| Rule | Category | Severity / Status | Remaining Sites | Distinct Files |
|---|---|---|---:|---:|
| `R1` | `std.sys.SystemNet` -> `std.sys.Net.Live` (`v0.0.18`) | Mandatory (compile break) | 3 | 2 |
| `R2` | `std.sys.SystemRandom` -> `std.sys.Random.Live` (`v0.0.14..0.0.18`) | Mandatory (compile break) | 6 | 4 |
| `R3` | `std.sys.Net.connect(u32, u16, ...)` -> `SocketAddr` (`#6435`) | Mandatory (compile break) | 4 | 1 |
| *Subtotal* | *`std.sys` layer & call breaks (`R1..R3`)* | *Mandatory* | **13** | **4** |
| `R4` | `@budget(key = val)` -> `@budget(key: val)` (`attr.blood:12`) | **Already fixed** (`3e4546d`, squashed from `bd93987`; was 1) | 0 | 0 |
| **Total** | **Remaining mandatory source-code breaking sites (`R1..R3`)** | **Mandatory** | **13** | **4** |
| `M1` | Root `workspace.blood` toolchain pin (`"0.0.18"`) | Cutover manifest | 1 | 1 |
| `M2` | `examples/probe/package.blood` `batches` exclude -> `unloaded` | **Already fixed** (`15d7ac8`; was 1) | 0 | 0 |
| `C1` | `cli/cmd_new_check.blood` `marrow skill` idiom text | Cutover template | 1 | 1 |
| **Cutover total** | **Remaining atomic cutover edits (`R1..R3` + `M1` + `C1`)** | **Cutover** | **15** | **6** |
| `N1` | Comment-only `0.0.12` / `0.0.13` references | Optional (non-breaking; `85e14f9` count) | 7 | 7 |

The **4** distinct source files still containing mandatory breaking sites (`R1..R3`) are (`packages/core/pack/lib.blood` is already fixed):
- `cli/main.blood` (2 sites: 1 `R1`, 1 `R2`)
- `packages/agent/agent/tests.blood` (9 sites: 2 `R1`, 3 `R2`, 4 `R3`)
- `packages/runtime/lib.blood` (1 site: 1 `R2`)
- `packages/runtime/tests.blood` (1 site: 1 `R2`)

#### `R1`: Retired `std.sys.SystemNet` Layer (3 sites, 2 files)

| # | `file:line` | Package | Current Code | Replacement (`0.0.18`) | Prior Audit Ref (`b8bc0bb`) |
|---:|---|---|---|---|---|
| 1 | `cli/main.blood:13` | `cli` | `std.sys.SystemNet,` | `std.sys.Net.Live,` | `marrow/cli/main.blood:13` |
| 2 | `packages/agent/agent/tests.blood:715` | `agent` | `std.sys.SystemNet,` | `std.sys.Net.Live,` | `marrow/agent/tests.blood:715` |
| 3 | `packages/agent/agent/tests.blood:925` | `agent` | `std.sys.SystemNet,` | `std.sys.Net.Live,` | `marrow/agent/tests.blood:925` |

#### `R2`: Retired `std.sys.SystemRandom` Layer (6 sites, 4 files)

| # | `file:line` | Package | Current Code | Replacement (`0.0.18`) | Prior Audit Ref (`b8bc0bb`) |
|---:|---|---|---|---|---|
| 4 | `cli/main.blood:14` | `cli` | `std.sys.SystemRandom,` | `std.sys.Random.Live,` | `marrow/cli/main.blood:14` |
| 5 | `packages/agent/agent/tests.blood:713` | `agent` | `std.sys.SystemRandom,` | `std.sys.Random.Live,` | `marrow/agent/tests.blood:713` |
| 6 | `packages/agent/agent/tests.blood:889` | `agent` | `std.sys.SystemRandom,` | `std.sys.Random.Live,` | `marrow/agent/tests.blood:889` |
| 7 | `packages/agent/agent/tests.blood:923` | `agent` | `std.sys.SystemRandom,` | `std.sys.Random.Live,` | `marrow/agent/tests.blood:923` |
| 8 | `packages/runtime/lib.blood:2168` *(was `1626`)* | `runtime` | `std.sys.SystemRandom,` *(in `@export("marrow_init")`)* | `std.sys.Random.Live,` | `marrow/runtime/lib.blood:1350` |
| 9 | `packages/runtime/tests.blood:186` | `runtime` | `std.sys.SystemRandom,` | `std.sys.Random.Live,` | `marrow/runtime/tests.blood:140` |

*(Optional simplification in `cli/main.blood`: lines `8-14` can stay as explicit layers with `Net.Live`/`Random.Live`, or collapse into `std.sys.Host,` while keeping `sys.SysC,` on line `15`.)*

```blood
// cli/main.blood:13-14 before:
std.sys.SystemNet,
std.sys.SystemRandom,
// After:
std.sys.Net.Live,
std.sys.Random.Live,
```

#### `R3`: `std.sys.Net.connect` IPv6 `SocketAddr` Signature (`#6435`, 4 sites, 1 file)

In `v0.0.18`, `std.sys.Net.connect(addr: std.sys.SocketAddr, timeout: Option<std.os.Timespec>) -> std.os.Fd from {} fails { std.sys.IoError }` replaces the raw `(u32, u16, ...)` IPv4 form.

| # | `file:line` | Package | Current Code | Replacement (`0.0.18`) | Prior Audit Ref (`b8bc0bb`) |
|---:|---|---|---|---|---|
| 10 | `packages/agent/agent/tests.blood:112` | `agent` | `std.sys.Net.connect(0x7f000001u32, srv.port.to_u16(), .None)?` | `std.sys.Net.connect(std.sys.SocketAddr.localhost(srv.port.to_u16()), .None)?` | `marrow/agent/tests.blood:112` |
| 11 | `packages/agent/agent/tests.blood:775` | `agent` | `std.sys.Net.connect(0x7f000001u32, srv.port.to_u16(), .None)?` | `std.sys.Net.connect(std.sys.SocketAddr.localhost(srv.port.to_u16()), .None)?` | `marrow/agent/tests.blood:775` |
| 12 | `packages/agent/agent/tests.blood:815` | `agent` | `std.sys.Net.connect(0x7f000001u32, srv.port.to_u16(), .None)?` | `std.sys.Net.connect(std.sys.SocketAddr.localhost(srv.port.to_u16()), .None)?` | `marrow/agent/tests.blood:815` |
| 13 | `packages/agent/agent/tests.blood:985` | `agent` | `std.sys.Net.connect(0x7f000001u32, live.port.to_u16(), .None)?` | `std.sys.Net.connect(std.sys.SocketAddr.localhost(live.port.to_u16()), .None)?` | `marrow/agent/tests.blood:985` |

#### `R4`: `@budget` Named-Argument Separator (`=` -> `:`) - **Already Fixed**

In `v0.0.18`, `compiler/syntax/parse/attr.blood:12` parses named attribute keys strictly with `Punct.Colon` (`:`). The single remaining `=` site at `85e14f9` (`packages/core/pack/lib.blood:1244`, now line `1326`) was fixed in `3e4546d` (squashed from `bd93987`). At `96d15ba`, all `169/169` `@budget(...)` attribute lines use `:` (`0` remaining `=` sites).

| # | `file:line` | Package | Status | Replacement (`0.0.18`) | Prior Audit Ref (`b8bc0bb`) |
|---:|---|---|---|---|---|
| 14 | `packages/core/pack/lib.blood:1244` *(now `1326`)* | `pack` | **Already fixed** (`3e4546d`, squashed from `bd93987`) | `@budget(max_heap_allocs: 0)` | `marrow/pack/lib.blood:1172` |

#### Manifest & Cutover Companion Edits (`M1`, `C1`: 2 remaining sites, 2 files; `M2` already fixed)

| Rule | `file:line` | Package / Scope | Required Cutover Change | Prior Audit Ref (`b8bc0bb`) |
|---|---|---|---|---|
| `M1` | `workspace.blood:1` | root | Add `toolchain: "0.0.18"` to root `Workspace { ... }` (`WorkspaceManifest.toolchain`, root-only, no leading `v`). | `workspace.blood` |
| `M2` | `examples/probe/package.blood:4` | `probe` | **Already fixed (`15d7ac8`):** Replaced `batches` exclude with `unloaded: ["examples/probe/marrow.blood"]` (`14/14` mod/kit/example manifests now use `unloaded`). | `marrow/mods/probe/package.blood` |
| `C1` | `cli/cmd_new_check.blood:1102-1112` | `cli` | Update `## 3. Blood 0.0.12 / 0.0.13 Idioms` header and bullets to `Blood 0.0.18` (`Vec.try_pop`, `Vec.zeroed_u8`, `Bytes.into_str`, `Net.Live` / `Random.Live`; keep the Windows `FreeLibrary` ban and parallel `--db` note). | `marrow/cli/cmd_new_check.blood:949-959` |

#### `N1`: Optional Comment-Only `0.0.12` / `0.0.13` References (7 sites, 7 files, non-breaking)

These are doc/line comments only and do not block `0.0.18` compilation:
- `mods/enderio/lib.blood:8` (`// Blood 0.0.12 and 0.0.13.`)
- `packages/core/manifest/codegen.blood:150` (`/// Emits a deterministic, portable Blood 0.0.12/0.0.13 generated_dispatch.blood`)
- `packages/core/math/lib.blood:4` (`// Portable across Blood 0.0.12 and 0.0.13 ...`)
- `packages/engine/anim/lib.blood:4` (`// Portable across Blood 0.0.12 and 0.0.13. ...`)
- `packages/engine/audio/lib.blood:5` (`// Zero dependencies, caps: [], portable across Blood 0.0.12 and 0.0.13.`)
- `packages/game/cmd/complete.blood:186` (`// Insertion sort (... stable in Blood 0.0.12).`)
- `packages/runtime/state.blood:1345` (`/// Clones ModMeta explicitly (portable across blood 0.0.12 and 0.0.13).`)

### 3.2 Verified Compatible & Zero-Hit Breaking Rules
- **Retained `System*` layers (29 sites, all valid):** `std.sys.SystemClock` (13), `std.sys.SystemFs` (13), `std.sys.SystemEnv` (1), `std.sys.SystemProcess` (1), and `std.sys.SystemStdio` (1) remain live in `v0.0.18` `std.sig` and back `std.sys.Host`. Zero references to `SystemPoll`, `SystemDns`, `SystemSignals`, `SystemTlsRoots`, `SystemTty`, `SystemUnix`, `SystemCaps`, or `SystemHostTelemetry`.
- **Shareable services, `provide` roots & `caps` / `test_caps` (`#5359`, `#6792`):** Both `extern service` declarations are already `pub shareable extern service` (`packages/engine/sys/lib.blood:16` `SysC`, `packages/runtime/state.blood:41` `RtC`). All 10 non-test system/FFI `provide` blocks live in roots (`cli/main.blood:7` and 9 of the 10 `@export` functions in `packages/runtime/lib.blood:1621-1731`; `c_abi_version` needs none). All 6 capability-bearing manifests (`cli`, `packages/runtime`, `packages/agent/agent`, `examples/showcase`, `kits/vanilla`, `mods/bloodstream`) cover every host layer provided in their source/tests with zero missing capabilities in `caps` / `test_caps`.
- **All `213` unique `std.*` references verified against `v0.0.18` `std.sig`:** `std.sys.Net.{send,recv_upto,readable,close}` (11 remaining non-`connect` calls in `packages/agent/agent/tests.blood`, with `Net.close` verified directly in `std/sys/net.blood:159`), `std.sys.Fs.{read,read_text,write,write_all,write_atomic,list,stat,remove,remove_tree,rename,exists,make_dir_all,close,open_mode_os,temp_seed}`, `std.sys.Process.run_status`, `std.sys.Stdio.{read_in,write_out,eprintln}`, `std.sys.Clock.{now,wall,sleep}`, `std.sys.Env.var`, `std.sys.Random.bytes`, `std.sys.{command,which,home_dir,temp_dir,host_is_windows}`, `std.compress.deflate.{deflate,deflate_zlib_level,inflate,inflate_consumed,adler32,Options,Error,Inflated}`, `std.hot.box_{new_shared,take,put}`, `std.json.{Cursor,Field,Kind,Bad,Token}`, `std.bytes.*` (including `Bytes.push_*`, `of_str`, `to_str`, `decode_utf8_at`, `load_*_le`, `store_*_le_slice`), `std.text.*`, `std.path.*`, `std.num.*`, `std.hash.*`, `std.rand.*`, `std.slice.*`, `std.sync.Shared.{new_mutex,with_mutex,release_mutex}`, `std.time.{millis,format_rfc3339}`, and `std.os.{args,target_os,Errno,Fd}` match `v0.0.18` signatures.
- **Zero-hit breaking rules across all 460 `.blood` files:**
  - Language/syntax: `0` `let mut`, `0` `copy struct`/`copy enum`, `0` `recur(`, `0` unescaped `region` (all `7` hits are `r#region`), `0` `/* */` in code (all `60` raw matches are inside strings or `//` comments), `0` `::`, `0` `as <prim>` casts, `0` `@derive(Clone)` (only `Copy`, `Eq`, `Hash`, `Ord`), `0` `fails` before `needs`, `0` other `@attr(... = ...)` (only `@budget`, `@derive`, `@export`, `@overflow(wrap)`, `@repr(C)` are used), `0` `str`/`[T]`/`Vec` `.len` field accesses (all `56` `.len` hits are struct fields such as `std.sys.Stat.len`, `std.text.Decoded.len`, and Marrow span/ring/record fields).
  - Stdlib & `pkg/*`: `0` `std.test.expect_trap*` (`#5486`), `0` legacy `std.test` layers (`FixedClock`, `StepClock`, `MemEnv`, `MemSignals`, `*Stdio`, `*TlsRoots`, `TestPoll`, `SimPoll`, `*FakeProcess`, `FixedRandom`), `0` `std.text.to_bytes`, `0` `OrderedMap`/`SecureMap`/`BTreeMap` (all `63` `.lookup(` calls target `std.Map.lookup`, which remains live in `0.0.18`, or Marrow's own `MbPool`/`ItemIconAtlas`/`PacketRouter`), `0` `std.Log`/`std.log`, `0` `cli.OutBuf`/`cli.Color`/`cli.*` outside Marrow's own `cli` package, `0` `bind.derive.slice_len`, `0` `Mutex.is_held_by_current_thread`, `0` `std.os.{value,put}_u*`/`change`/`no_event`, `0` `std.sys.{advise_file,set_file_nocache}`/`UnixPeer`, `0` `std.tasks.fiber_spawn`, `0` `std.env.get`, `0` `r#requires`/`requires`, `0` `Secret.wipe_with`, `0` `std.meta.Field`, `0` `std.ffi`/`std.Unsafe`/`std.os.Libc`, `0` `dbg(`, `0` custom `layer` implementations of `std.sys.*`, `0` `Shared`/`Mutex`/`Atomic` type shadowing (`#5763`), `0` `Grant.pin` (`#5579`), `0` `toolchain` in member manifests, `0` stale `marrow/` paths in `package.blood`, and `0` `source: .Blood`/`.Git` external dependencies (all `pkg/*` breaking changes have zero exposure).
  - CLI driver & `marrow.blood`: `14` of `14` mod/kit/example `package.blood` files now use `unloaded` (`examples/probe/package.blood` updated in `15d7ac8`). `cli/cmd_new_check.blood` invokes only live `0.0.18` `blood` verbs and flags (`check`, `test`, `build`, `--no-color`, `--db`, `--cdylib`, `--rt-prefix`, `--release`, `--dev`, `-o`).
- **Non-breaking style note (brace closures):** The workspace has `197` pipe-style closure/function-type matches (`|x|`, `|A| -> B`). Legacy pipe syntax still parses in `v0.0.18`; migrating to canonical `{ x => ... }` / `A -> B` is optional post-cutover cleanup.
- **Two operational watch-items for `0.0.18`:**
  1. **64-package workspace boundary (now `63`):** `workspace.blood` now lists **`63`** members (after deleting `packages/game/sim` in `96d15ba`, closing `BLK-012`), strictly below the old 64-member compiler seed cap (worked around in `anomalyco/blood-private` CI Stage 1 by excluding `apps/`, while Stage 2 restores the full tree). Still confirm `blood 0.0.18 check` loads cleanly before adding a 65th member later.
  2. **`WIDE_TEST_RUN_CAP` (500 tests):** In `0.0.18`, `blood test` without exact targets refuses runs exceeding `500` tests unless `--all-reaching` or `BLOOD_TEST_ALL_REACHING=1` is set. Marrow has **1,111** `test` blocks across the **63** workspace members at `96d15ba` (up from `813` across `64` at `85e14f9`; largest single package: `mods/mekanism` with `78`), so per-package `blood test <member>` passes directly while bare `blood test` / `marrow test` requires `--all-reaching`.

### 3.3 High-Leverage `0.0.18` Wins to Adopt Post-Cutover
- **Vectorized math, simulation & search (`std.simd`):** Vectorize `packages/core/math` (`Mat4`, frustum culling), `packages/game/graph` SoA ticks, and `TrigramIndex` (`packages/core/text`) / `TagDef` bitset scans using `std.simd.{f32x4, f32x8, u32x8, u8x32}` (`load_slice`, `store_slice`, `fma`, `boolx8.bitmask`).
- **SoA derives, `f16` & `test_deps`:** Evaluate `@derive(std.SoA)` (`BLD-023`), `f16` bitcast/cast intrinsics (`BLD-025`), and `test_deps` in `package.blood` (`BLD-033`) to move test-only dependencies out of production `deps`.
- **Stdlib codecs & hardware checksums:** Adopt `std.compress.{gzip, deflate, zstd}` level/`*_into`/scratch helpers in `packages/core/nbt` (`.mca` / `.litematic`), `packages/core/zip`, and `packages/core/image`, `std.hash.crc32c` in `packages/core/save/wal.blood`, and intrinsic `std.bytes.{load,store}_u{16,32,64}_le` in `packages/core/wire` / `packages/core/pack`.
- **Compile-time assets, first-party `pkg/*` & `--cdylib` profiling:** Embed built-in GLSL shaders, fonts, and `SKILL.md` via `@include_bytes`; add `blood profile --static --cdylib runtime` to `marrow bench`; evaluate `pkg/uint` (`U128`/`U256`), `pkg/config` (`Snapshot.get<T>`), `pkg/http` (`Router` + `WsConn`), and `pkg/ui` (`UI-5`) where they delete custom code without adding capabilities to Tier 0 packages.
- **Bundled `share/skill/` & `api-diff.txt`:** Wire local agent skill references directly to the archive's `share/skill/{SKILL.md,std.sig,pkg.sig}` (`share/blood/skill/` on Windows) so toolchains and signature indexes never drift.

---

## 4. 3-Step Cutover Plan

### Step 1: Install `0.0.18` on `air` (`macos-arm64`) and `vps` (`linux-x86_64`) in Parallel
```bash
# Run concurrently on air (macos-arm64) and vps (linux-x86_64):
OS_ARCH=$( [ "$(uname -s)" = "Darwin" ] && echo "macos-arm64" || echo "linux-x86_64" )
gh release download v0.0.18 -R anomalyco/blood-private -p "blood-0.0.18-${OS_ARCH}.tar.gz" -p "SHA256SUMS.txt" -D /tmp/blood-018 --clobber
(cd /tmp/blood-018 && grep "blood-0.0.18-${OS_ARCH}.tar.gz" SHA256SUMS.txt | shasum -a 256 -c -)
rm -rf .toolchain/blood && mkdir -p .toolchain/blood
tar -xzf "/tmp/blood-018/blood-0.0.18-${OS_ARCH}.tar.gz" --strip-components=1 -C .toolchain/blood
.toolchain/blood/bin/blood --version   # expect: blood 0.0.18
```

### Step 2: Obtain & Install Windows `0.0.18` on `adais` (`windows-x86_64`)
- Produce `blood-0.0.18-windows-x86_64.zip` + `SHA256SUMS.txt` via **Option A** (section 1.3 `windows.yml` `cold_bootstrap=true` at `--ref v0.0.18`, once approved) or **Option B** (section 1.4 `vps --emit-ir` -> `adais clang/lld-link`).
- Install into `.toolchain\blood-win\` and verify K2 `sysroot.k2` auto-discovery without `BLOOD_STD_STORE`:
  ```powershell
  $dl = "C:\Users\Lukem\AppData\Local\Temp\opencode\blood-018-win"
  Remove-Item Env:BLOOD_STD_STORE -ErrorAction SilentlyContinue
  if (Test-Path .toolchain\blood-win) { Remove-Item .toolchain\blood-win -Recurse -Force }
  pwsh -NoProfile -File <blood-private>\tools\install\install.ps1 `
    -ArchivePath "$dl\blood-0.0.18-windows-x86_64.zip" `
    -ChecksumsPath "$dl\SHA256SUMS.txt" `
    -InstallRoot (Join-Path $PWD ".toolchain\blood-win") `
    -NoPathUpdate
  .\.toolchain\blood-win\bin\blood.exe --version   # expect: blood 0.0.18
  ```

### Step 3: Single Mechanical Migration PR on `Hona/marrow` + Retire `0.0.12` Subset

| `MARROW_ARCHITECTURE.md` Section 0 Rule | Status in `0.0.18` | Action in Step 3 |
|---|---|---|
| Ban `Vec.{try_pop,try_remove,zeroed_u8}` & `Bytes.into_str` | Shipped across all OSes (`BLD-003`) | **Drop workaround**; allow direct calls |
| Mandatory `BLOOD_STD_STORE` env override on Windows | Replaced by `share\blood\std-store.current` (`sysroot.k2`) | **Drop env override** from scripts/docs |
| Mandatory `pub` on `priv struct` fields (`packages/core/pack`) | Option 1B `(pkg, ns)` visibility shipped (`BLD-008`) | **Drop workaround**; mark internal fields `priv` |
| `blood test -k` avoidance on `extern service` packages | K2 links `ffi` on `blood test` (`BLD-005`, `#5554`) | **Drop workaround**; allow `blood test -k` |
| No `FreeLibrary` on Windows `--cdylib` (`dynload.c` ring) | Still process-pinned in `std/rt/win32.blood` (`BLD-001`) | **Keep strictly enforced** |
| Private `--db <temp>` on concurrent `blood` runs | K2 `store-v2` still locks one `owner` per store (`BLD-004`) | **Keep for parallel builds/swarms** |

- Apply the **15 remaining cutover edits** in section 3.1 (`13` mandatory source-code breaking sites + `1` manifest update `M1` + `1` `marrow skill` idiom block `C1`; `R4` and `M2` are already fixed) in one atomic commit so `air`, `vps`, and `adais` switch together with zero dual-syntax shims (optionally updating the comment-only `N1` notes in the same commit or separately).
- Update `site/docs/specs/MARROW_ARCHITECTURE.md` section 0: drop the `0.0.12`-only bans on `Vec.{try_pop,try_remove,zeroed_u8}` and `Bytes.into_str`, update `BLOOD_STD_STORE` guidance, and retain the language-level rules (`let` mutable by default, no `/* */`, no `as` casts, `.Some`/`.None`, `BLD-001` Windows `FreeLibrary` retirement ring, and parallel `--db` isolation).
- Update `site/docs/ledgers/BLOOD_FEEDBACK.md` to close `BLD-003`, `BLD-008`, `BLD-013`, `BLD-020`, `BLD-023`, `BLD-025`, and `BLD-033`, and record `0.0.18` progress on `BLD-001`, `BLD-004`, `BLD-005`, `BLD-010`, `BLD-014`, and `BLD-016`.
- Verify end-to-end across `adais`, `air`, and `vps`: `blood check packages/ kits/ mods/ examples/ cli/`, `blood test <member>` across all 63 workspace members (or `blood test --all-reaching` since `1,111 > 500`), `blood build cli.main`, and `blood build runtime --cdylib` (`marrow.dll` / `libmarrow.dylib` / `libmarrow.so`), then push and merge.
