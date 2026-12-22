# Blood Language & Toolchain Feedback Ledger

Every real bug, compiler quirk, missing stdlib primitive, or awkward workaround encountered while building Marrow and porting real Minecraft mods in Blood goes here. Because we also own Blood, **do not silently normalize a workaround** - record it with the exact version, symptom, workaround used, and minimal fix we want upstream.

## Baseline Toolchains
- **Windows (`adais`, `x86_64`):** `blood 0.0.12` (`#8bc281f0`, latest release with a prebuilt `windows-x86_64` zip)
- **macOS (`air`, `arm64`):** `blood 0.0.13` (`#a5e704d9`, shares store vintage `#6d46aeab`)

## Open Items

| ID | Severity | Area | Version | Summary | Status |
|---|---|---|---|---|---|
| `BLD-001` | **Blocker** | Runtime / `--cdylib` (Win) | `0.0.12` | Calling Win32 `FreeLibrary` on a Blood `--cdylib` crashes with `0xC0000005` on thread/JVM exit due to missing `FlsFree` in `DLL_PROCESS_DETACH`. | Reported / Workaround active |
| `BLD-002` | **High** | Release / Packaging | `0.0.13` | No prebuilt `windows-x86_64` release zip for `0.0.13`, forcing Windows to stay on `0.0.12` while macOS is on `0.0.13`. | Reported |
| `BLD-003` | **High** | Stdlib parity | `0.0.12` vs `0.0.13` | `Vec.try_pop`, `Vec.try_remove`, `Vec.zeroed_u8`, and `Bytes.into_str` exist in `0.0.13` but not `0.0.12`, breaking cross-OS builds of `compiler/core`. | Workaround active |
| `BLD-004` | **High** | CLI / Workspace | `0.0.12` | Concurrent `blood` invocations contend/lock on the default DB unless every caller passes a private `--db <dir>`. | Workaround active |
| `BLD-005` | **High** | CLI / `test` & `check` | `0.0.12` | `blood test -k "<pkg>."` refuses FFI tests in packages depending on an `extern service` (`gpu`: 3/9 refused, `ui`: 1/8 refused), while `blood test marrow/<pkg>` passes. Also `blood check marrow/<pkg>` returns `error: no matching definitions` (requires package name or `.blood` file path), and `blood build marrow/cli/main.blood` inside a workspace fails with `error: expected exactly one build entry` (requires symbol `cli.main` or package name for `--cdylib`). | Open |
| `BLD-006` | **High** | Workspace / Filesystem | `0.0.12` | `workspace.blood` rejects `../` member paths and Windows directory junctions/symlinks, forcing `workspace.blood` at repo root and temp full-directory copies for isolated property tests. | Workaround active |
| `BLD-007` | **Medium** | Package manifests | `0.0.12` | Declarative data-only `.blood` files inside a package folder (like `marrow.blood` containing `Mod { ... }`) are parsed as source code unless listed in `unloaded: [...]` (with `examples/probe/package.blood` already migrated from `batches` to `unloaded` for `0.0.18` `M2`). A first-class `manifest:` / data-file convention (or `*.marrow.blood` ignore) would remove boilerplate. | Workaround active |
| `BLD-008` | **Medium** | Visibility | `0.0.12` | `priv struct` fields must still be marked `pub` to be constructed inside associated methods on the same struct (hit in `marrow/pack`). | Workaround active |
| `BLD-009` | **Medium** | Escape analysis / `Shared` | `0.0.12` | `Shared.with_mutex` callback escape ceiling rejects writing into an outer `mut [u8]` slice directly (hit in `marrow/sdk` `SimHost.recv` and `SimHost.asset`), requiring an extra intermediate copy/buffer outside the lock. | Workaround active |
| `BLD-010` | **Medium** | Attributes | `0.0.12` | `@budget(max_heap_allocs: 0)` and `@budget(max_heap_allocs = 0)` appear across stdlib/packages, and annotating a `test` directly is rejected (must wrap in a `priv fn`). Unify attribute syntax and allow `@budget` directly on `test` blocks. | Open |
| `BLD-011` | **Medium** | Syntax / Lexer | `0.0.12` | `region` is a reserved keyword (surprising for graphics/E2E code parsing `?region=x,y,w,h` or worldgen chunk regions; hit in `marrow/cli`). | Open |
| `BLD-012` | **Medium** | Syntax / Effects | `0.0.12` | `needs { ... }` must strictly precede `fails { ... }` (`fails` before `needs` fails to parse). Emit a clear fix-it diagnostic or accept either order. | Open |
| `BLD-013` | **Medium** | Compile-time assets | `0.0.12` | No `std.meta.embed` / `include_bytes!` / `include_str!` for embedding GLSL shaders, fonts, `SKILL.md`, or mod textures without writing large string literals. | Reported |
| `BLD-014` | **Medium** | GPU / ABI & SIMD | `0.0.12` | Need `pkg/abi` `std140` / GLSL struct layout generation (currently hand-maintained `UBO_*` byte offsets in `marrow/wire`) and richer `f32x4` SIMD ops for SoA simulation/math kernels. | Reported |
| `BLD-015` | **Low** | Lint noise | `0.0.12` | `advice lint[bool_param_flag]` fires on idiomatic 2-bool GL texture helpers (`linear: bool, repeat: bool`) and frame input (`mdown: bool, mclicked: bool`). | Open |
| `BLD-016` | **Low** | Profiling / FFI | `0.0.12` | Need `blood profile --cdylib`, static `no_alloc` verification (in addition to runtime `@budget` traps), foreign-thread slab retention controls, and JVM-safe `_setjmp` handling across FFI boundaries. | Reported |
| `BLD-017` | **Medium** | Types / Layout | `0.0.12` | Add packed `@bitfield(u64)` support to remove manual shift/sign-extension boilerplate on `ResourceKey`, `BlockPos` (`i26`/`i12`), and `EventRecord.mods`. | Open |
| `BLD-018` | **Medium** | Stdlib / Zero-copy | `0.0.12` | Add `std.bytes.view_slice<T>` + `@assert_size` for safe zero-copy casting of 64-byte-aligned `.clot` `mmap` tables. | Open |
| `BLD-019` | **Medium** | Effects / Perf | `0.0.12` | Static `@no_alloc` effect checking at `blood check` time (complementing runtime `@budget` traps) for simulation and tick hot paths. | Open |
| `BLD-020` | **Low** | Stdlib / SIMD | `0.0.12` | Add hardware `std.hash.crc32c` and `u32x8` SIMD set intersection for WAL checksums and `TrigramIndex`/`TagDef` queries. | Open |
| `BLD-021` | **Medium** | Types / Attributes | `0.0.12` | Add `@bitflags` on `u8`/`u16`/`u32`/`u64` enums for type-safe `\|`/`&`/`.has()` flag masks without manual `1u32 << N` constant boilerplate. | Open |
| `BLD-022` | **Medium** | Compile-time `const fn` | `0.0.12` | Support `const fn` evaluation including `std.hash.xxh64("ns:id", 0u64)` and LUT generation so `match` arms dispatch on registry hashes at zero startup cost. | Open |
| `BLD-023` | **Medium** | Types / Memory Layout | `0.0.12` | Add first-class `soa struct` sugar lowering one row schema into cache-aligned parallel `Vec<T>` columns with generated `swap_remove` and slice views. | Open |
| `BLD-024` | **Medium** | SIMD / Determinism | `0.0.12` | Add `@fp_strict` non-contracted IEEE-754 rounding on `f32x4`/`f32x8` (disabling auto-FMA contraction) for bit-identical `x86_64` vs `arm64` worldgen densities. | Open |
| `BLD-025` | **Low** | Stdlib / Intrinsics | `0.0.12` | Add hardware IEEE-754 `f16` pack/unpack intrinsics (`std.f32.to_f16_bits` / `from_f16_bits`) for compact GPU vertex and particle instance attributes. | Open |
| `BLD-026` | **Medium** | ABI / `--cdylib` | `0.0.12` | Provide a first-class cross-`--cdylib` typed `pub service` vtable ABI for hot-reloaded child modules without custom codegen fn-pointer tables. | Open |
| `BLD-027` | **Medium** | Runtime / Diagnostics | `0.0.12` | Expose symbolicated `(file, line, fn_name)` trap ring frames in `blood_cdylib_last_trap()` for zero-`pdb`/`dSYM` `crash-<ts>.json` attribution. | Open |
| `BLD-028` | **Low** | Stdlib / FS & Data | `0.0.12` | Add `std.fs.rename_atomic`, `std.fs.watch`, and typed `std.data` Blood literal deserialization (`Mod { ... }`) to retire C11 FS shims and custom parsers. | Open |
| `BLD-029` | **Low** | Stdlib / Fixed-Point | `0.0.12` | Add `i128` `mul_div` and saturating fixed-point helpers in `std.num` for overflow-proof milli-Kelvin thermal and `81,000`-unit fluid stoichiometry. | Open |
| `BLD-033` | **Low** | Package manifests | `0.0.12` | No `test_deps` field in `package.blood` (`Package has no field 'test_deps'`), forcing test-only dependencies like `manifest` into production `deps`. | Open |
| `BLD-034` | **Low** | Syntax / Lexer | `0.0.12` | `requires` is a reserved keyword (cannot be used as a plain struct field name without escaping; hit in `cli/cmd_capture.blood`). | Open |

## Notes on Active Workarounds
- **`BLD-001` (`FreeLibrary`):** `marrow/sys/c/dynload.c` retires shadow-copied `bmod_s*_g*.dll` `HMODULE`s into a 1,024-entry ring without calling `FreeLibrary` after `BMOD_OP_SHUTDOWN` + `bmod_thread_leave()`, and `marrow/host` binds `marrow.dll` in `Arena.global()`. Once Blood calls `FlsFree` cleanly in `DLL_PROCESS_DETACH`, we can re-enable unloading and drop the retirement leak on long dev sessions.
- **`BLD-003` (`0.0.12` vs `0.0.13`):** Once a Windows `0.0.13+` release zip ships, upgrade `.toolchain/blood-win/` and drop the `0.0.12` compatibility subset in `docs/specs/MARROW_ARCHITECTURE.md` Section 0.
- **`BLD-007` (`unloaded`):** `examples/probe/package.blood` is already migrated from `batches` to `unloaded: ["examples/probe/marrow.blood"]` (`0.0.18` `M2`).
- **`BLD-034` (`requires` keyword):** `cli/cmd_capture.blood` avoids using the reserved `requires` keyword as an unescaped struct field name; tracked above until the lexer allows contextual field names.