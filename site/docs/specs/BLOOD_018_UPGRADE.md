# Blood `0.0.18` Toolchain Migration Plan (`Hona/marrow`)

**Recommendation:** Unify all three mesh targets (`adais` Windows `x86_64`, `air` macOS `arm64`, `vps` Linux `x86_64`) on **`anomalyco/blood-private` `v0.0.18`** (`2026-12-22`, commit `a0633a5c86fade72ad02e50f47094f1d9d4508`), retiring the `0.0.12` vs `0.0.13` split-toolchain compatibility tax. Across all 259 `.blood` files in `marrow/**`, the mandatory breaking diff is confined to **12 call/layer sites across 4 source files**, 1 `@budget` key-colon normalization, and 1 `workspace.blood` version pin.

| Host | Current Baseline | Target Archive (`v0.0.18`) | Published SHA-256 |
|---|---|---|---|
| `vps` (`linux-x86_64`) | Unpinned / `0.0.13` | `blood-0.0.18-linux-x86_64.tar.gz` | `ec2498ae0e45470468e45f95a1bf99252517fa20f1eee1e14602387c369d0101` |
| `air` (`macos-arm64`) | `blood 0.0.13` (`#a5e704d9`) | `blood-0.0.18-macos-arm64.tar.gz` | `89dae9ca975f6771de0d59cee53d4bfebb650ceaed07ceded2f88d70af4a3adb` |
| `adais` (`windows-x86_64`) | `blood 0.0.12` (`0b543387349d`) | `blood-0.0.18-windows-x86_64.zip` | Built via `windows.yml` `cold_bootstrap` or `vps -> adais` cross-emit |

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

### 1.3 Option A — Single-Command CI Dispatch (Recommended Canonical ZIP)
Dispatch `windows.yml` pinned to tag `v0.0.18` (`a0633a5c86fa`), then download the gated archive once complete:

```powershell
gh workflow run windows.yml -R anomalyco/blood-private --ref v0.0.18 -f cold_bootstrap=true
gh run download <run-id> -R anomalyco/blood-private -n blood-windows-x86_64-cold-bootstrap -D C:\Users\Lukem\AppData\Local\Temp\opencode\blood-018-win
```

### 1.4 Option B — Local Mesh Cross-Emit (`vps` Linux `0.0.18` -> `adais` Windows `clang` + `lld-link`)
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

Audited against `v0.0.18` `std.sig`, `pkg.sig`, `UPGRADE.md`, `v0.0.14` release notes, and `anomalyco/blood-private@v0.0.18` compiler/runtime sources:

| ID | Fixed in `0.0.18`? | Evidence / Source & PR (`anomalyco/blood-private@v0.0.18`) | Remaining Action in Marrow |
|---|---|---|---|
| `BLD-001` | **No** *(hardened, not unloadable)* | `std/rt/win32.blood` (`@c_fn("blood_win_fls_dtor")`) frees FLS handles with zero TLS/heap touch, but `win_fls_ensure_index` `CDYLIB LIFETIME INVARIANT` explicitly states `--cdylib` DLLs remain process-pinned (no `FlsFree` on `DLL_PROCESS_DETACH`). | **Keep** `marrow/sys/c/dynload.c` 1,024-slot `HMODULE` retirement ring and Java `Arena.global()` binding. |
| `BLD-002` | **No** *(workflow ready)* | `v0.0.13..v0.0.18` shipped with `include_windows=false`; `.github/workflows/windows.yml` `cold_bootstrap` builds and gates `blood-0.0.18-windows-x86_64.zip` cleanly. | Stage `0.0.18` Windows ZIP via §1.3 or §1.4; request `include_windows=true` on `v0.0.19+`. |
| `BLD-003` | **Yes** | `std.Vec.{try_pop,try_remove,zeroed_u8,into_str}` and `std.bytes.{Bytes.into_str,Bytes.into_str_lossy,of_str}` exist in `0.0.18` `std.sig` on all OSes. | Close `BLD-003` on cutover; drop `0.0.12` workarounds in `MARROW_ARCHITECTURE.md` §0. |
| `BLD-004` | **Partial** | K2 (`query-v2`, `.blood/store-main`) auto-syncs without `blood load .` and locks `owner` via non-blocking `ReadNonBlockNoFollow` + `flock` (`compiler/store_v2/open_session_lock_tests.blood`), but parallel writers on one checkout still contend on one store lock. | Drop `--db` for interactive single-process runs; **keep** isolated `--db <temp>` for parallel multi-package `marrow` subprocesses and agent swarms. |
| `BLD-005` | **Mostly** *(2 of 3 fixed)* | K2 `blood test` links package `ffi` for `extern service` tests (`compiler/drive/test_run/runner_ffi_tests.blood`, `#5554` repeatable `-k`/`--exact`/`-x`), and `blood check <dir>/` works directly (`windows.yml`: `blood check std/ compiler/ pkg/`). `blood build` still takes `<pkg>.main` or `<pkg> --cdylib`. | Close `-k` FFI and `check <dir>` items; use `blood check marrow/` and `blood test -k`; keep `blood build cli.main` / `blood build <pkg> --cdylib`. |
| `BLD-006` | **No** *(by design)* | `compiler/drive_core/workspace/discover.blood` (`pkg_member_escapes`) and `ReparsePoint` checks intentionally refuse `../` members and symlinked/junctioned directories. | Keep `workspace.blood` at repo root and full-copy temp dirs in `marrow/e2e/prop_test.blood`. |
| `BLD-007` | **No** | `compiler/drive_core/workspace/manifest/parse.blood` (`PackageManifest`) still requires `unloaded: [...]` or `batches` `exclude` for data-only `.blood` files. | Standardize `marrow/mods/probe/package.blood` on `unloaded: ["marrow/mods/probe/marrow.blood"]`. |
| `BLD-008` | **Yes** | Option 1B visibility (`language.md`, `compiler/check/sealed_field_tests.blood`, `std.meta.Field.private`): `priv` struct fields are `(pkg, ns)`-constructible inside same-namespace methods while sealed outside (`sealed_field_write`). | Close `BLD-008`; tighten internal struct fields in `marrow/pack` back to `priv`. |
| `BLD-009` | **No** | `std.sync.Shared.with_mutex` retains second-class inline callback escape bounds (`compiler/own/sig/ceiling.blood`). | Keep intermediate buffer copy in `marrow/sdk/sim_host.blood` (`SimHost.recv`, `SimHost.asset`). |
| `BLD-010` | **Partial** | `compiler/syntax/parse/attr.blood` standardizes `key: value` (`:` introduces a named key), and `compiler/eval/budget_tests.blood` wires `@budget` on `test` in VM runs, though `perf.md` still advises `priv fn` wrappers for native inlining fidelity. | Normalize `marrow/pack/lib.blood:1172` (`=` -> `:`); keep `priv fn` `@budget(max_heap_allocs: 0)` wrappers. |
| `BLD-011` | **Partial** | `Keyword.Region` stays reserved in binding position (`token/kinds.blood`), while `words.blood` allows `.region` in member position (`WordPosition.Member`) and `r#region` escaped identifiers. | Keep `crop_region` / `r#region` for local bindings (`provide { std.mem.Arena }` replaces `region` blocks). |
| `BLD-012` | **No** | `compiler/syntax/parse/item.blood` (`item_fn`) still parses `parse_needs_row` strictly before `parse_fails_row`. | Keep `needs { ... } fails { ... }` signature order. |
| `BLD-013` | **Yes** | `compiler/eval/interp_const.blood` implements blob-backed `@include_bytes` constants (embedded in native builds; linked-BIR VM eval reports `Gap` on blob consts). | Close `BLD-013`; adopt `@include_bytes` for built-in GLSL shaders, pixel font atlases, and `marrow skill` templates. |
| `BLD-014` | **Partial** *(SIMD yes; `std140` no)* | `0.0.18` `std.simd` ships full `f32x2`/`f32x4`/`f32x8` (`load_slice`, `store_slice`, `fma`, `sqrt`, `min`, `max`, `clamp`, `reduce_*`, `select`). `pkg/abi/shader_decl.blood` emits WGSL, HLSL, Metal, and C, not OpenGL GLSL `std140`. | Adopt `std.simd.f32x4`/`f32x8` in `marrow/math` & `marrow/sim`; keep `UBO_*` `std140` offsets in `marrow/wire` until `Dialect.GlslStd140` lands. |
| `BLD-015` | **No** | `RuleId.BoolParamFlag` remains enabled at `Severity.Advice` (`compiler/lint/types.blood`), exiting `0` (`blood lint` fails only on `Severity.Warning`) and supporting `LintConfig.allowed`. | Keep open as low-priority style tuning (or replace 2-bool flags with enums). |
| `BLD-016` | **Mostly** *(3 of 4 fixed)* | `0.0.18` adds `blood profile --static --cdylib PKG` & `--asm --cdylib --fn SYM PKG` (`cookbook.md`), static BIR alloc-witness propagation (`compiler/emit/budget_audit.blood`), and 2-arg MSVC `_setjmp` (`llvm.frameaddress.p0` in `llvm_cdylib_embed.blood`) + per-export arena scratch reset. | Adopt `blood profile --static --cdylib runtime` in `marrow bench`; narrow `BLD-016` to foreign-thread slab retention controls. |
| `BLD-017` | **No** | Bitfields exist only inside `tools/blood-bindgen` C AST lowering, not as a user `@bitfield(u64)` attribute. | Keep manual bit-packing helpers on `ResourceKey` and `BlockPos`. |
| `BLD-018` | **Partial** | `0.0.18` adds intrinsic `std.bytes.{load,store}_u{16,32,64}_{le,be}_slice`, `std.simd.*.load_slice`, and `std.sys.Fs.mmap_ro_os` (`std.ReadMap`), without generic `view_slice<T>` struct casting. | Use intrinsic `std.bytes.load_*_le` on `.clot` `[u8]` views; keep `BLD-018` open for typed struct slice casting. |
| `BLD-019` | **Partial** | `compiler/emit/budget_audit.blood` and `blood profile --prove` / `--alloc` statically trace BIR allocation witnesses, though `blood check` has no `@no_alloc` effect gate yet. | Pair `@budget(max_heap_allocs: 0)` tests with `blood profile --static --cdylib runtime` in CI. |
| `BLD-020` | **Yes** | `0.0.18` `std.sig` ships `std.hash.crc32c` / `std.hash.crc32c_from` and full `std.simd.u32x8` + `std.simd.boolx8.bitmask` primitives. | Close `BLD-020`; adopt `crc32c` in `marrow/save/wal.blood` and `u32x8` in `TrigramIndex` / `TagDef` queries. |

---

## 3. Breaking Changes & `0.0.18` Adoptions Across `marrow/**/*.blood`

### 3.1 File-by-File Mandatory Migration Checklist
Every `std.*` symbol, prelude method, attribute, and manifest across all 259 `.blood` files was verified against `v0.0.18` `std.sig` and `pkg.sig`. Only these 7 mechanical edits are required:

1. **`marrow/cli/main.blood` (lines `13–14` — `SystemNet`/`SystemRandom` retired for default `.Live` layers):**
   ```blood
   // Before:
   std.sys.SystemNet,
   std.sys.SystemRandom,
   // After (or collapse lines 8..14 into `provide { std.sys.Host }`):
   std.sys.Net.Live,
   std.sys.Random.Live,
   ```
2. **`marrow/runtime/lib.blood` (line `1350` in `@export("marrow_init")`):**
   - Replace `std.sys.SystemRandom,` with `std.sys.Random.Live,`.
3. **`marrow/runtime/tests.blood` (line `140` in test `provide`):**
   - Replace `std.sys.SystemRandom,` with `std.sys.Random.Live,`.
4. **`marrow/agent/tests.blood` (5 layer names + 4 `Net.connect` `SocketAddr` call sites from IPv6 migration `#6435`):**
   - Lines `713`, `889`, `923`: `std.sys.SystemRandom,` -> `std.sys.Random.Live,`
   - Lines `715`, `925`: `std.sys.SystemNet,` -> `std.sys.Net.Live,`
   - Lines `112`, `775`, `815`, `985`: replace raw IPv4 `(u32, u16)` arguments with `std.sys.SocketAddr.localhost`:
     ```blood
     // Before:
     std.sys.Net.connect(0x7f000001u32, srv.port.to_u16(), .None)?
     // After (use `live.port.to_u16()` on line 985):
     std.sys.Net.connect(std.sys.SocketAddr.localhost(srv.port.to_u16()), .None)?
     ```
5. **`marrow/pack/lib.blood` (line `1172` — `@budget` named-argument syntax):**
   - Replace `@budget(max_heap_allocs = 0)` with `@budget(max_heap_allocs: 0)` (matching the other 56 sites and `attr.blood`).
6. **`workspace.blood` & `marrow/mods/probe/package.blood` (manifest hygiene):**
   - Add `toolchain: "0.0.18"` to root `workspace.blood` (`WorkspaceManifest.toolchain`).
   - Replace `batches: [... exclude: ["marrow/mods/probe/marrow.blood"]]` in `marrow/mods/probe/package.blood` with `unloaded: ["marrow/mods/probe/marrow.blood"]`.
7. **`marrow/cli/cmd_new_check.blood` (lines `949–959` — `marrow skill` idiom output):**
   - Update `## 3. Blood 0.0.12 / 0.0.13 Idioms` to `Blood 0.0.18` (`Vec.try_pop`, `Vec.zeroed_u8`, `Bytes.into_str`, `Net.Live` / `Random.Live`, while retaining the Windows `FreeLibrary` ban per `BLD-001`).

### 3.2 Verified Compatible Without Edits
- **Shareable services & `@export` caps (`#5359`, `#6792`):** `sys.SysC` (`marrow/sys/lib.blood:16`) and `runtime.RtC` (`marrow/runtime/state.blood:32`) are already `pub shareable extern service`, and `marrow/runtime/package.blood` already declares `caps: [.Fs, .Clock, .Random]` covering every `@export` root `provide`.
- **Preserved `std` & prelude surfaces:** `std.sys.Net.{send,recv_upto,readable,close}`, `std.sys.Fs.{open_mode_os,temp_seed,write_atomic,remove_tree}`, `std.hot.box_{new_shared,take,put}`, `std.json.Cursor`, `std.Map.lookup` (only `OrderedMap`/`SecureMap` dropped `.lookup`), `std.sync.Shared.{new_mutex,with_mutex,release_mutex}`, and `std.time.millis` retain identical signatures in `0.0.18`.
- **Zero exposure to other `0.0.14..0.0.18` breaks:** Marrow contains zero references to `SystemPoll`, `std.Log` / `std.log.Field`, `Mutex.is_held_by_current_thread`, `cli.OutBuf`, `cli.Color`, `Grant.pin`, or `pkg/{ui,ui_kit,bsqlite,kv,config,grpc,sql,tls}`.

### 3.3 High-Leverage `0.0.18` Wins to Adopt Post-Cutover
- **Vectorized math, simulation & search (`std.simd`):** Vectorize `marrow/math` (`Mat4`, frustum culling), `marrow/sim` SoA ticks, and `TrigramIndex` / `TagDef` bitset scans using `std.simd.{f32x4, f32x8, u32x8, u8x32}` (`load_slice`, `store_slice`, `fma`, `boolx8.bitmask`).
- **Stdlib codecs & hardware checksums:** Adopt `std.compress.{gzip, deflate, zstd}` level/`*_into`/scratch helpers in `marrow/nbt` (`.mca` / `.litematic`), `marrow/zip`, and `marrow/image`, `std.hash.crc32c` in `marrow/save/wal.blood`, and intrinsic `std.bytes.{load,store}_u{16,32,64}_le` in `marrow/wire` / `marrow/pack`.
- **Compile-time assets, first-party `pkg/*` & `--cdylib` profiling:** Embed built-in GLSL shaders, fonts, and `SKILL.md` via `@include_bytes`; add `blood profile --static --cdylib runtime` to `marrow bench`; evaluate `pkg/uint` (`U128`/`U256`), `pkg/config` (`Snapshot.get<T>`), `pkg/http` (`Router` + `WsConn`), and `pkg/ui` (`UI-5`) where they delete custom code without adding capabilities to Tier 0 packages.
- **Bundled `share/skill/` & `api-diff.txt`:** Wire local agent skill references directly to the archive's `share/skill/{SKILL.md,std.sig,pkg.sig}` (`share/blood/skill/` on Windows) so toolchains and signature indexes never drift.

---

## 4. 3-Step Cutover Plan

### Step 1 — Install `0.0.18` on `air` (`macos-arm64`) and `vps` (`linux-x86_64`) in Parallel
```bash
# Run concurrently on air (macos-arm64) and vps (linux-x86_64):
OS_ARCH=$( [ "$(uname -s)" = "Darwin" ] && echo "macos-arm64" || echo "linux-x86_64" )
gh release download v0.0.18 -R anomalyco/blood-private -p "blood-0.0.18-${OS_ARCH}.tar.gz" -p "SHA256SUMS.txt" -D /tmp/blood-018 --clobber
(cd /tmp/blood-018 && grep "blood-0.0.18-${OS_ARCH}.tar.gz" SHA256SUMS.txt | shasum -a 256 -c -)
rm -rf .toolchain/blood && mkdir -p .toolchain/blood
tar -xzf "/tmp/blood-018/blood-0.0.18-${OS_ARCH}.tar.gz" --strip-components=1 -C .toolchain/blood
.toolchain/blood/bin/blood --version   # expect: blood 0.0.18
```

### Step 2 — Obtain & Install Windows `0.0.18` on `adais` (`windows-x86_64`)
- Produce `blood-0.0.18-windows-x86_64.zip` + `SHA256SUMS.txt` via **Option A** (§1.3 `windows.yml` `cold_bootstrap=true` at `--ref v0.0.18`) or **Option B** (§1.4 `vps --emit-ir` -> `adais clang/lld-link`).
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

### Step 3 — Single Mechanical Migration PR on `Hona/marrow` + Retire `0.0.12` Subset

| `MARROW_ARCHITECTURE.md` §0 Rule | Status in `0.0.18` | Action in Step 3 |
|---|---|---|
| Ban `Vec.{try_pop,try_remove,zeroed_u8}` & `Bytes.into_str` | Shipped across all OSes (`BLD-003`) | **Drop workaround**; allow direct calls |
| Mandatory `BLOOD_STD_STORE` env override on Windows | Replaced by `share\blood\std-store.current` (`sysroot.k2`) | **Drop env override** from scripts/docs |
| Mandatory `pub` on `priv struct` fields (`marrow/pack`) | Option 1B `(pkg, ns)` visibility shipped (`BLD-008`) | **Drop workaround**; mark internal fields `priv` |
| `blood test -k` avoidance on `extern service` packages | K2 links `ffi` on `blood test` (`BLD-005`, `#5554`) | **Drop workaround**; allow `blood test -k` |
| No `FreeLibrary` on Windows `--cdylib` (`dynload.c` ring) | Still process-pinned in `std/rt/win32.blood` (`BLD-001`) | **Keep strictly enforced** |
| Private `--db <temp>` on concurrent `blood` runs | K2 `store-v2` still locks one `owner` per store (`BLD-004`) | **Keep for parallel builds/swarms** |
- Apply the 7 mechanical updates in §3.1 in one atomic commit so `air`, `vps`, and `adais` switch together with zero dual-syntax shims.
- Update `docs/specs/MARROW_ARCHITECTURE.md` §0: drop the `0.0.12`-only bans on `Vec.{try_pop,try_remove,zeroed_u8}` and `Bytes.into_str`, update `BLOOD_STD_STORE` guidance, and retain the language-level rules (`let` mutable by default, no `/* */`, no `as` casts, `.Some`/`.None`, `BLD-001` Windows `FreeLibrary` retirement ring, and parallel `--db` isolation).
- Update `docs/ledgers/BLOOD_FEEDBACK.md` to close `BLD-003`, `BLD-008`, `BLD-013`, and `BLD-020` and record `0.0.18` progress on `BLD-001`, `BLD-004`, `BLD-005`, `BLD-010`, `BLD-014`, and `BLD-016`.
- Verify end-to-end across `adais`, `air`, and `vps`: `blood check marrow/`, `blood test marrow/<pkg>` across all workspace members, `blood build cli.main`, and `blood build runtime --cdylib` (`marrow.dll` / `libmarrow.dylib` / `libmarrow.so`), then push and merge.