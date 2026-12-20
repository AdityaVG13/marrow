# Blood Shader Compiler Architecture (Blood 0.0.13)

Status: normative build specification for the `bshader` compiler under `/Users/hona/repos/blood-shaders/compiler/`.
Audience: 10 parallel builder agents implementing modules 1–12. Every public name, field, layout, and error code below is normative unless marked *informative*.

## 0. Verified toolchain facts (Blood 0.0.13)

These facts were verified against `/Users/hona/repos/blood-shaders/.toolchain/blood/blood` (`blood 0.0.13 (#a5e704d9, store vintage #6d46aeab)`) on macOS arm64:

1. **Run the compiler with an isolated store.** Every `blood` invocation MUST pass `--db /private/var/folders/03/20xrzc8x10gg_bydrngzs3c40000gn/T/opencode/blood-db-<your-label>` (replace `<your-label>` with the builder label). Never share a store between agents.
2. **`.Args` is not a capability.** Valid `caps` words are `Fs, Net, Process, Env, Stdio, Tty, Clock, Random, Db, Scheduler` (plus `Ffi` only through `ffi: Ffi { .. }`). Command-line arguments are provided by `.Env` (`std.os.args() needs { std.sys.Env }`). The CLI package therefore declares `caps: [.Stdio, .Fs, .Env, .Clock]` — never `.Args`.
3. **A `@export` function is a native library root and cannot be called from Blood code.** Calling one from another Blood function is rejected with `service_wiring` ("an `@export` function is a native library root"). Pattern: write a plain `pub fn ffi_compile(...)` helper and a thin `@export("bshader_compile") pub fn export_compile(...)` wrapper that calls it. Tests and CLI call the plain helper only.
4. **Single package vs workspace.** A single package can build both the cdylib and the binary only if its `caps` allow host I/O for the CLI, which would make the core impure. **Use a two-package workspace**:
   - `bshader_core`: `caps: []` (pure), `ffi: Ffi { symbols: ["bshader_*"] }`, built with `--cdylib` to `libblood_shader.dylib`.
   - `bshader_cli`: `caps: [.Stdio, .Fs, .Env, .Clock]`, `deps: [Dep { name: "bshader_core", caps: [] }]`, built to binary `blood-shader`.
   A single package with `caps: []` + `ffi` does build a valid cdylib (tested), but cannot host the CLI's file/stdout access. A workspace with `Dep { name: "core_name" }` (no `path`) resolves the member by package name (tested); include `caps: []` explicitly on the edge.
5. **No plain type aliases.** `type ExprId = u32` is rejected ("needs a rule after `where`"). Use raw `u32` arena indices (as required) or a `@derive(Copy) pub struct X { pub raw: u32 }`. This spec uses raw `u32` IDs for AST/arena indices.
6. **`@derive(Copy)` enums/structs may hold `f32`, integers, `bool`, and other Copy values, but never `str`, `Vec`, or slices.** All AST node types, `Rgb`, `TodColors`, `ProfileSpec`, `ConfigDef`, `HookFn`, `Expr`, `Stmt`, `CompileOpts`, `CompileStats`, `CompileError`, `FrameUniforms`, `Param` are `@derive(Copy)` and flat. Only container/spec/output types own heap values.
7. **Blood syntax rules that bind this code**: newline-separated struct fields or commas; `let` is mutable; `mut x: T` at call sites (`f(mut x)`); `move` on consuming params; `pub` on all cross-file items and all exported struct fields; `priv` on file-local helpers; `//` and `///` comments only; `{` `}` enums with `Variant { field: Type }`; `match` exhaustive; `fails { E }` after return type; `? ` propagation; `??` default; `Vec.push`, `.len()`, `v[i]` (traps out of bounds); `std.bytes.Bytes` for output builders; `std.f32.pow(x, y)`, `std.f32.sqrt`, `std.f32.clamp`, `std.f32.lerp`, `std.f32.smoothstep`, `std.f32.floor`, `std.f32.fract`, `std.f32.exp`, `std.f32.log2`, `std.f32.exp2` exist; `std.hash.blake3(bytes) -> [u8; 32]` and `std.hash.crc32(bytes) -> u32` exist and are pure.
8. **Unsafe is forbidden.** No `std.Unsafe`, no `std.ffi.Ptr`/`from_raw`, no `extern service`, no raw address casts. The only foreign surface is `@export` wrappers with scalar/`[u8]`/`mut [u8]` signatures declared under `ffi: Ffi { symbols: ["bshader_*"] }`.
9. **A `Vec`/struct cannot contain itself inline / recursively.** Every AST edge is a `u32` index into `ExprArena` or `StmtArena`.

## 1. Repository layout

```text
compiler/
  workspace.blood            Workspace { members: ["core", "cli"] }
  core/
    package.blood           Package bshader_core (pure cdylib)
    types.blood             module 1
    lexer.blood             module 2
    parser.blood            module 3
    optimizer.blood         module 4
    png.blood               module 5
    lut_gen.blood           module 6
    emit_glsl.blood         module 7
    emit_msl.blood          module 8
    cache.blood             module 9
    ffi.blood               module 10 (+ compile_bytes pipeline)
    tests.blood             module 12 (core tests)
  cli/
    package.blood           Package bshader_cli (binary)
    main.blood              module 11
    tests.blood             module 12 (CLI tests)
  build/                    gitignored outputs (never commit)
```

Every core file starts with `namespace bshader_core`. Every CLI file starts with `namespace bshader_cli`. Same-package sibling files share bare/private helper visibility; only `pub` items are reachable from `bshader_cli` (qualified as `bshader_core.<name>`). Do not create subdirectories inside `core/` or `cli/`: a flat directory is verified to load automatically beside `package.blood`.

### 1.1 Exact manifests

`compiler/workspace.blood`:

```blood
Workspace { members: ["core", "cli"] }
```

`compiler/core/package.blood`:

```blood
Package {
    name: "bshader_core"
    caps: []
    ffi: Ffi { symbols: ["bshader_*"] }
}
```

`compiler/cli/package.blood`:

```blood
Package {
    name: "bshader_cli"
    caps: [.Stdio, .Fs, .Env, .Clock]
    deps: [Dep { name: "bshader_core", caps: [] }]
}
```

Notes:
- `src` defaults to the package directory (flat `*.blood` files auto-load). Do not add `batches`.
- `bshader_core` must stay `caps: []`; it never reads files, env, clocks, or stdio. All I/O lives in `compiler/cli/main.blood`.
- `ffi: Ffi { symbols: ["bshader_*"] }` is required for `@export` in core and was verified to produce `_bshader_*` symbols plus `blood_*` host hooks in the emitted header.

### 1.2 Build and verify commands (run from `compiler/`)

```sh
BLOOD=/Users/hona/repos/blood-shaders/.toolchain/blood/blood
DB=/private/var/folders/03/20xrzc8x10gg_bydrngzs3c40000gn/T/opencode/blood-db-spec-compiler
cd /Users/hona/repos/blood-shaders/compiler

# 1. Type-check the whole workspace (does not link)
"$BLOOD" --db "$DB" check

# 2. Core unit/integration tests
"$BLOOD" --db "$DB" test bshader_core

# 3. CLI tests (pure functions + MemFs/Clock.Test layers)
"$BLOOD" --db "$DB" test bshader_cli

# 4. CLI binary
"$BLOOD" --db "$DB" build bshader_cli.main -o build/blood-shader

# 5. Pure shared library + C11 header (run from member dir)
(cd core && "$BLOOD" --db "$DB" build bshader_core --cdylib \
    -o ../build/libblood_shader.dylib --emit-header ../build/blood_shader.h)

# 6. Smoke
./build/blood-shader version
./build/blood-shader compile <fixture>/shaderpack.blood -o build/out --target both
```

Output paths (all gitignored by `**/build/`, `*.dylib`):
- `compiler/build/blood-shader` — CLI binary.
- `compiler/build/libblood_shader.dylib` — cdylib (exports `bshader_*`).
- `compiler/build/blood_shader.h` — generated C11 ABI header.
- `compiler/build/out/` — default compile-on-disk output.
- `compiler/build/cache/` — optional `--cache-dir`.

GLSL validation (real macOS GL 4.1 context, already built):

```sh
TOOLS=/Users/hona/repos/blood-shaders/tools
for p in shadow gbuffers_basic gbuffers_terrain gbuffers_water gbuffers_skytextured \
         gbuffers_clouds gbuffers_entities gbuffers_hand gbuffers_textured \
         composite composite1 composite2 composite3 composite4 final; do
  "$TOOLS/gl_validate" --compile "build/out/shaders/$p.vsh" "build/out/shaders/$p.fsh" || exit 1
done
"$TOOLS/gl_validate" --compile - build/out/shaders/standalone_final.fsh
"$TOOLS/gl_validate" --compile - build/out/shaders/world-1/standalone_final.fsh
"$TOOLS/gl_validate" --compile - build/out/shaders/world1/standalone_final.fsh
```

`gl_validate` compiles GLSL verbatim in a core-profile context. Every emitted shader MUST be self-contained (no `#include`), start with `#version 410 core`, and never rely on compatibility-profile built-ins. `gl_validate --compile -` supplies a fullscreen-triangle vertex shader with `out vec2 texcoord;` (no other outputs), so `standalone_final.fsh` must declare `in vec2 texcoord;` only if it consumes it, and otherwise use `gl_FragCoord.xy / vec2(viewWidth, viewHeight)`.

## 2. Shared conventions

- **IDs:** arena indices are raw `u32`; `INVALID_ID = 0xffff_ffff` means "none". Valid IDs are `0..len-1`.
- **Spans:** `Span { start: u32, end: u32 }` are half-open byte offsets into the `shaderpack.blood` source buffer. `end == start` is a point span.
- **Strings:** all identifiers and string literals are interned into `PackSpec.strings` (`StringPool`, `Vec<str>`) and referenced by `StrId { raw: u32 }`. Emitters read text with `pack.spec.strings.text(id) -> str` (owned copy; allocation is acceptable at emit boundaries). Never hold a `view str` across an `intern`.
- **Errors:** a single flat `CompileError { code: ErrorCode, line: u32, col: u32, offset: u32, aux: u32 }`. `line` and `col` are 1-based; `offset` is the byte offset; `aux` is a StrId or count as documented per code. `ErrorCode.text(code) -> str` returns a stable lowercase message; `CompileError.describe(e) -> str` returns `"<file-less>:<line>:<col>: <code>: <message>"`. CLI adds the path.
- **Determinism:** all outputs are byte-identical across runs for the same source + options. Iterate `Vec`s in insertion order; sort file lists by path byte order before archiving or writing.
- **Formatting floats:** use `std.text.push_f32(mut s, x, 6)` or `std.text.push_f32_shortest(mut s, x)` for emitted GLSL/MSL/JSON; never emit `NaN`/`inf` in GLSL literals (normalize -0.0 to 0.0 and non-finite to 0.0 before emit).
- **Output builders:** hot emitters build with `std.bytes.Bytes` (`push_str`, `push_byte`, `push_u32_be`, `push_u64`, `push_f32`? use `str.push_f32` then `Bytes.push_str` or write own decimal helper) and convert once with `Bytes.to_str()` / `Bytes.into_str()`. `Bytes.to_str` returns `str fails { std.Malformed }`; emitted text is ASCII/UTF-8 by construction, use `?? ""` only after a successful validation or `into_str` with `?` where the function already `fails { CompileError }`.
- **No unsafe / no globals / no services in core.**

---

## 3. Module 1 — `compiler/core/types.blood` (owner: Agent 1)

Everything here is `pub` in `namespace bshader_core`. Numeric leaf types derive `Copy`.

```blood
pub const ABI_VERSION: u32 = 1
pub const PACK_FORMAT_VERSION: u32 = 1
pub const CACHE_FORMAT_VERSION: u32 = 1
pub const CLI_VERSION: str = "0.1.0"
pub const INVALID_ID: u32 = 0xffff_ffff
pub const MAX_TOKENS: u32 = 1_000_000
pub const MAX_EXPRS: u32 = 262_144
pub const MAX_STMTS: u32 = 262_144
pub const MAX_HOOKS: u32 = 64
pub const MAX_SOURCE_BYTES: u32 = 16_777_216
```

### 3.1 Spans, string pool, colors, palettes

```blood
@derive(Copy)
pub struct Span { pub start: u32, pub end: u32 }

@derive(Copy)
pub struct StrId { pub raw: u32 }

pub struct StringPool { pub items: Vec<str> }

pub fn StringPool.empty() -> StringPool
pub fn StringPool.intern(mut p: StringPool, s: str) -> StrId
pub fn StringPool.text(p: StringPool, id: StrId) -> str
pub fn StringPool.len(p: StringPool) -> u64
pub fn StringPool.eq_str(p: StringPool, id: StrId, s: str) -> bool

@derive(Copy)
pub struct Rgb { pub r: f32, pub g: f32, pub b: f32 }

pub const RGB_BLACK: Rgb = Rgb { r: 0.0, g: 0.0, b: 0.0 }
pub const RGB_WHITE: Rgb = Rgb { r: 1.0, g: 1.0, b: 1.0 }

pub fn Rgb.new(r: f32, g: f32, b: f32) -> Rgb
pub fn Rgb.lerp(a: Rgb, b: Rgb, t: f32) -> Rgb
pub fn Rgb.clamp01(c: Rgb) -> Rgb
pub fn Rgb.linear(c: Rgb) -> Rgb          // exact sRGB EOTF: c <= 0.04045 ? c/12.92 : ((c+0.055)/1.055)^2.4
pub fn Rgb.srgb(c: Rgb) -> Rgb            // inverse transfer
pub fn parse_hex_color(s: str) -> Rgb fails { CompileError }  // requires #RRGGBB or #RGB; components = byte/255.0
pub fn Rgb.hex(c: Rgb) -> str             // uppercase "#RRGGBB" from round(c*255)
```

`Rgb` stores normalized **sRGB-encoded** components in `[0,1]`; conversion to linear happens only in explicit `Rgb.linear` calls and in shaders where stated. `parse_hex_color` accepts exactly 7 chars `#RRGGBB` (case-insensitive hex) or 4 chars `#RGB` (each nibble doubled); anything else fails `ErrorCode.BadColor` with `aux = 0`.

```blood
@derive(Copy)
pub enum TodPhase { Dawn, Noon, Sunset, Midnight, Rain }

@derive(Copy)
pub struct TodColors {
    pub sun_tint: Rgb
    pub zenith: Rgb
    pub horizon: Rgb
    pub sun_disc: Rgb
    pub ambient: Rgb
    pub fog: Rgb
    pub water: Rgb
    pub cloud_lit: Rgb
    pub cloud_shade: Rgb
}

pub fn TodColors.default_for(phase: TodPhase) -> TodColors
pub fn TodColors.lerp(a: TodColors, b: TodColors, t: f32) -> TodColors

@derive(Copy)
pub struct DimPalette {
    pub fog_top: Rgb
    pub fog_bottom: Rgb
    pub ambient: Rgb
    pub accent: Rgb
    pub density: f32
}

pub fn DimPalette.overworld_default() -> DimPalette
pub fn DimPalette.nether_default() -> DimPalette
pub fn DimPalette.end_default() -> DimPalette

@derive(Copy)
pub enum Tonemap { Soft, Filmic, Aces, Reinhard, Agx }

pub fn tonemap_from_name(s: str) -> Option<Tonemap>       // "soft","filmic","aces","reinhard","agx"
pub fn Tonemap.name(t: Tonemap) -> str
pub fn Tonemap.apply(t: Tonemap, x: f32) -> f32            // exact curves in §8.2

@derive(Copy)
pub struct RenderDefaults {
    pub sun_angle: f32          // degrees; default 32.0
    pub water_ext_r: f32        // 0.42
    pub water_ext_g: f32        // 0.16
    pub water_ext_b: f32        // 0.085
    pub water_scatter_r: f32    // 0.16
    pub water_scatter_g: f32    // 0.43
    pub water_scatter_b: f32    // 0.56
    pub cloud_coverage: f32     // 0.42
    pub bloom_radius: f32       // 6.5
}

pub fn RenderDefaults.standard() -> RenderDefaults
pub fn DimPalette.lerp(a: DimPalette, b: DimPalette, t: f32) -> DimPalette
```

Default palette table (sRGB hex, used by `TodColors.default_for` and parser when a `tod` block omits keys):

| Phase | sun_tint | zenith | horizon | sun_disc | ambient | fog | water | cloud_lit | cloud_shade |
|---|---|---|---|---|---|---|---|---|---|
| Dawn | #FFD7A8 | #33518E | #F4B98C | #FFF1D2 | #7890BE | #D9A98F | #1F4A63 | #FFD3B5 | #6D6A8E |
| Noon | #FFF7EA | #2E6BC4 | #A9D0F2 | #FFFDF5 | #9CBCE8 | #B9D4EE | #0E4763 | #FFFFFF | #9AA9C4 |
| Sunset | #FF9D63 | #2B3570 | #F27E5B | #FFD3A0 | #8D7BA6 | #C9796E | #173A58 | #FFB08A | #5A4A78 |
| Midnight | #BFD4FF | #050A1B | #12203F | #DCE8FF | #2C3D66 | #0E1A32 | #061426 | #A9BBDB | #1C2748 |
| Rain | #DCE4EE | #53647A | #9BA9B8 | #F2F5F8 | #8796A8 | #8D9BAA | #1A3B49 | #CBD3DC | #586575 |

Dimension defaults:
- Overworld: `fog_top #B9D4EE`, `fog_bottom #A9D0F2`, `ambient #9CBCE8`, `accent #FFF7EA`, `density 0.008`.
- Nether: `fog_top #8A1F10`, `fog_bottom #3A0B07`, `ambient #A34B36`, `accent #FF7A2E`, `density 0.055`.
- End: `fog_top #1D1838`, `fog_bottom #141026`, `ambient #4B3D7A`, `accent #7A5BC7`, `density 0.022`.

### 3.2 Configs, profiles, hooks, value types

```blood
@derive(Copy)
pub enum ConfigKind { Float, Int, Bool, Enum }

@derive(Copy)
pub struct ConfigDef {
    pub name: StrId
    pub kind: ConfigKind
    pub min_value: f32
    pub max_value: f32
    pub default_value: f32
    pub step: f32
    pub label: StrId
    pub enum_max: u32       // highest enum index for ConfigKind.Enum, else 0
}

@derive(Copy)
pub struct ProfileSpec {
    pub name: StrId
    pub exposure: f32
    pub contrast: f32
    pub saturation: f32
    pub vibrance: f32
    pub bloom_threshold: f32
    pub bloom_intensity: f32
    pub vignette: f32
    pub shadow_softness: f32
    pub water_reflect: f32
    pub tonemap: Tonemap
}

pub fn ProfileSpec.defaults(name: StrId) -> ProfileSpec
// defaults: exposure 1.0, contrast 1.06, saturation 1.08, vibrance 0.18,
// bloom_threshold 0.72, bloom_intensity 0.18, vignette 0.12,
// shadow_softness 0.85, water_reflect 0.78, tonemap .Filmic

@derive(Copy)
pub enum ParamDir { In, Out, InOut }

@derive(Copy)
pub enum ValueType { Void, Float, Int, Bool, Vec2, Vec3, Vec4, Sampler2D }

@derive(Copy)
pub struct Param {
    pub name: StrId
    pub ty: ValueType
    pub dir: ParamDir
}

@derive(Copy)
pub enum Stage {
    Shadow
    GbuffersBasic
    GbuffersTerrain
    GbuffersWater
    GbuffersSkytextured
    GbuffersClouds
    GbuffersEntities
    GbuffersHand
    Composite
    Final
}

@derive(Copy)
pub enum Dim { Any, Overworld, Nether, End }

pub fn stage_from_name(s: str) -> Option<Stage>
pub fn Stage.name(st: Stage) -> str          // "shadow", "gbuffers_terrain", ...
pub fn Stage.program_file(st: Stage) -> str  // "shadow", "gbuffers_basic", ...
pub fn Stage.all() -> [Stage; 10]
pub fn dim_from_name(s: str) -> Option<Dim>
pub fn dim_folder(d: Dim) -> str             // "world0"/"world-1"/"world1"; Any -> ""
pub fn ValueType.name(t: ValueType) -> str   // "void","float","int","bool","vec2","vec3","vec4","sampler2D"
pub fn value_type_from_name(s: str) -> Option<ValueType>
pub fn ValueType.lanes(t: ValueType) -> u32  // Vec2=2, Vec3=3, Vec4=4, other=1
pub fn ValueType.is_vector(t: ValueType) -> bool

@derive(Copy)
pub struct HookFn {
    pub stage: Stage
    pub dim: Dim
    pub name: StrId
    pub body: u32           // StmtId of root Block, or INVALID_ID
    pub params_start: u32   // index into ParsedPack.params / OptimizedPack.params
    pub params_len: u32
}
```

### 3.3 Expression and statement arena (zero recursion, all Copy)

```blood
@derive(Copy)
pub enum UnaryOp { Neg, Not, BitNot }

@derive(Copy)
pub enum BinOp {
    Add, Sub, Mul, Div, Mod, Pow,
    Lt, Le, Gt, Ge, Eq, Ne, And, Or,
}

@derive(Copy)
pub enum AssignOp { Set, Add, Sub, Mul, Div }

@derive(Copy)
pub enum ExprKind {
    FloatLit { value: f32 }
    IntLit { value: i32 }
    BoolLit { value: bool }
    Var { name: StrId }
    Unary { op: UnaryOp, operand: u32 }
    Binary { op: BinOp, lhs: u32, rhs: u32 }
    Ternary { cond: u32, then_expr: u32, else_expr: u32 }
    Call { callee: StrId, args_start: u32, args_len: u32 }
    Construct { ty: ValueType, args_start: u32, args_len: u32 }
    Member { base: u32, swizzle: u32 }
    Index { base: u32, index: u32 }
}

@derive(Copy)
pub struct Expr {
    pub kind: ExprKind
    pub ty: ValueType
    pub span: Span
}

@derive(Copy)
pub enum StmtKind {
    Noop
    Block { first: u32, count: u32 }             // slice of StmtArena.lists
    Decl { name: StrId, ty: ValueType, init: u32 } // init ExprId or INVALID_ID
    Assign { target: u32, op: AssignOp, value: u32 } // target is Var/Member/Index ExprId
    If { cond: u32, body: u32, else_body: u32 }  // StmtIds of Blocks; else_body or INVALID_ID
    Return { value: u32 }                         // ExprId or INVALID_ID
    For { init: u32, cond: u32, step: u32, body: u32 } // init/step StmtIds or INVALID_ID; cond ExprId; body StmtId
    Break
    Continue
    ExprStmt { expr: u32 }
}

@derive(Copy)
pub struct Stmt {
    pub kind: StmtKind
    pub span: Span
}

pub struct ExprArena { pub exprs: Vec<Expr>, pub args: Vec<u32> }
pub struct StmtArena { pub stmts: Vec<Stmt>, pub lists: Vec<u32> }

pub fn ExprArena.new() -> ExprArena
pub fn ExprArena.alloc(mut a: ExprArena, e: Expr) -> u32
pub fn ExprArena.push_args(mut a: ExprArena, ids: [u32]) -> (u32, u32)  // (start, len) into args
pub fn ExprArena.get(a: ExprArena, id: u32) -> Expr                   // traps on bad id; callers validate
pub fn StmtArena.new() -> StmtArena
pub fn StmtArena.alloc(mut s: StmtArena, st: Stmt) -> u32
pub fn StmtArena.push_list(mut s: StmtArena, ids: [u32]) -> (u32, u32)  // (first, count) into lists
pub fn StmtArena.get(s: StmtArena, id: u32) -> Stmt

// Swizzle packing: lane i in bits (2*i)..(2*i+1): 0=x/r, 1=y/g, 2=z/b, 3=w/a.
// Component count is Expr.ty (Float=1, Vec2=2, Vec3=3, Vec4=4). Example: `.rgb` = 0 | 1<<2 | 2<<4 = 0x24.
pub fn pack_swizzle(lanes: [u8]) -> u32
pub fn swizzle_len(ty: ValueType) -> u32
pub fn swizzle_lane(swizzle: u32, i: u32) -> u32
```

Arena ownership: `ParsedPack`/catalog types own their arenas. No node stores a `Vec`, a `str`, a `Span`-external borrow, or a self reference.

### 3.4 Pack model, options, errors, file outputs

```blood
pub struct PackSpec {
    pub name: str
    pub version: str
    pub namespace: str
    pub active_profile: StrId
    pub dawn: TodColors
    pub noon: TodColors
    pub sunset: TodColors
    pub midnight: TodColors
    pub rain: TodColors
    pub overworld: DimPalette
    pub nether: DimPalette
    pub end: DimPalette
    pub configs: Vec<ConfigDef>
    pub profiles: Vec<ProfileSpec>
    pub hooks: Vec<HookFn>
    pub strings: StringPool
    pub defaults: RenderDefaults
}

pub fn PackSpec.empty() -> PackSpec     // name "unnamed", version "1.0.0", namespace "unnamed",
                                        // default palettes, one profile "default", active_profile -> it
pub fn PackSpec.find_profile(spec: PackSpec, name: str) -> u32      // index or INVALID_ID
pub fn PackSpec.find_config(spec: PackSpec, name: str) -> u32       // index or INVALID_ID
pub fn PackSpec.profile_at(spec: PackSpec, index: u32) -> ProfileSpec
pub fn resolve_profile_index(spec: PackSpec, requested: u32) -> u32 // requested if in range; else active_profile; else 0

pub struct ParsedPack {
    pub spec: PackSpec
    pub exprs: ExprArena
    pub stmts: StmtArena
    pub params: Vec<Param>
}

@derive(Copy)
pub enum ErrorCode {
    Ok
    Io
    Usage
    BadManifest
    BadToken
    UnterminatedString
    BadNumber
    UnexpectedEof
    UnexpectedToken
    UnknownTopKey
    DuplicateName
    UnknownConfig
    UnknownProfile
    BadColor
    BadHookStage
    BadHookParam
    BadType
    UndeclaredVar
    Arity
    UnsupportedCall
    UnsupportedSyntax
    TooLarge
    UnknownProfileField
    NoHooks
}

pub fn ErrorCode.text(code: ErrorCode) -> str
pub fn ErrorCode.is_usage(code: ErrorCode) -> bool   // Usage only

@derive(Copy)
pub struct CompileError {
    pub code: ErrorCode
    pub line: u32
    pub col: u32
    pub offset: u32
    pub aux: u32
}

pub fn CompileError.ok() -> CompileError              // code .Ok, all zero
pub fn CompileError.make(code: ErrorCode, offset: u32, aux: u32) -> CompileError // line=0 col=0; lexer/parser fills line/col
pub fn CompileError.at(code: ErrorCode, line: u32, col: u32, offset: u32, aux: u32) -> CompileError
pub fn CompileError.describe(e: CompileError) -> str

@derive(Copy)
pub enum Target { Glsl, Msl, Both }

@derive(Copy)
pub struct CompileOpts {
    pub target: Target
    pub profile: u32            // profile index, or INVALID_ID for active profile
    pub optimize: bool
    pub fold_pow: bool
    pub emit_luts: bool
    pub emit_msl: bool
    pub dimension_variants: bool
    pub flags: u32
    pub max_output_bytes: u64   // 0 = unlimited
}

pub fn CompileOpts.standard() -> CompileOpts
// target .Glsl, profile INVALID_ID, optimize true, fold_pow true, emit_luts true,
// emit_msl false, dimension_variants true, flags 0, max_output_bytes 0
pub fn CompileOpts.unoptimized() -> CompileOpts     // optimize false, fold_pow false, rest standard
pub fn CompileOpts.for_target(t: Target) -> CompileOpts // standard with target t; emit_msl = (t != .Glsl); emit_luts = (t != .Msl)
pub fn CompileOpts.pack(o: CompileOpts) -> u64      // bit layout in §10.2
pub fn CompileOpts.unpack(bits: u64) -> CompileOpts

@derive(Copy)
pub struct CompileStats {
    pub source_bytes: u32
    pub token_count: u32
    pub expr_count: u32
    pub stmt_count: u32
    pub expr_count_after: u32
    pub stmt_count_after: u32
    pub config_folds: u32
    pub const_folds: u32
    pub algebraic_simplifications: u32
    pub dead_branches_removed: u32
    pub dead_stmts_removed: u32
    pub pow_folds: u32
    pub invsqrt_folds: u32
    pub alu_cost_before: u32
    pub tex_cost: u32
    pub branch_cost: u32
    pub alu_cost_after: u32
    pub glsl_bytes: u32
    pub msl_bytes: u32
    pub lut_bytes: u32
    pub file_count: u32
    pub cache_hits: u32
    pub compile_ns: u64
}

@derive(Copy)
pub struct CostEstimate { pub alu: u32, pub tex: u32, pub branch: u32, pub total: u32 }

pub fn CompileStats.zero() -> CompileStats

pub struct TextFile { pub path: str, pub text: str }
pub struct BinFile { pub path: str, pub bytes: Vec<u8> }
pub struct CompileOutput { pub texts: Vec<TextFile>, pub bins: Vec<BinFile>, pub stats: CompileStats }

@derive(Copy)
pub struct FrameUniforms {
    pub time: f32               // Minecraft ticks: tod * 24000.0
    pub tod: f32                // clamped 0..1
    pub rain: f32
    pub wetness: f32
    pub sun_angle: f32          // radians, pack.defaults.sun_angle converted degrees -> radians
    pub sun_elevation: f32      // sin(tod * TAU) pre-rain
    pub sun_dir_x: f32
    pub sun_dir_y: f32
    pub sun_dir_z: f32
    pub moon_dir_x: f32
    pub moon_dir_y: f32
    pub moon_dir_z: f32
    pub sky_zenith: Rgb
    pub sky_horizon: Rgb
    pub sun_tint: Rgb
    pub sun_disc: Rgb
    pub ambient: Rgb
    pub fog: Rgb
    pub water: Rgb
    pub cloud_lit: Rgb
    pub cloud_shade: Rgb
    pub exposure: f32
    pub contrast: f32
    pub saturation: f32
    pub vibrance: f32
    pub bloom_threshold: f32
    pub bloom_intensity: f32
    pub vignette: f32
    pub shadow_softness: f32
    pub water_reflect: f32
    pub tonemap: Tonemap
    pub fog_density: f32
    pub dimension: u32          // 0 overworld, 1 nether, 2 end
    pub rain_strength: f32      // same as rain
}

// Identifier classes shared by parser and emitters:
pub fn is_builtin_uniform(name: str) -> bool
// true for: "time","uv","color","world_pos","normal","sun_dir","rainStrength","wetness",
// "worldTime","frameTimeCounter","viewWidth","viewHeight","sunElevation","sunDir","moonDir",
// "skyZenith","skyHorizon","sunTint","sunDisc","ambientColor","fogColor","waterColor",
// "cloudLit","cloudShade","exposure","contrast","saturation","vibrance","bloomThreshold",
// "bloomIntensity","vignette","shadowSoftness","waterReflect","fogDensity"
pub fn is_builtin_call(name: str) -> bool
// true for: "sin","cos","tan","abs","floor","ceil","fract","mod","min","max","clamp","mix",
// "step","smoothstep","sqrt","inversesqrt","pow","exp","exp2","log","log2","length","distance",
// "dot","cross","normalize","reflect","refract","texture","texelFetch","float","int","bool",
// "vec2","vec3","vec4","luminance"
pub fn is_profile_field(name: str) -> bool
// true for: "exposure","contrast","saturation","vibrance","bloom_threshold",
// "bloom_intensity","vignette","shadow_softness","water_reflect"
```

`CompileError` offset handling: lexer/parser construct errors with `CompileError.make` then fill `line`/`col` through `line_col`. `aux` conventions: `0` = none; `DuplicateName` = StrId.raw; `UnknownConfig`/`UnknownProfile`/`UnknownProfileField` = StrId.raw; `UnsupportedCall`/`UndeclaredVar` = StrId.raw; `Arity` = expected count; `TooLarge` = limit crossed.

---

## 4. Module 2 — `compiler/core/lexer.blood` (owner: Agent 1)

```blood
@derive(Copy)
pub enum TokenKind {
    Eof
    Newline
    Ident
    Number
    String
    LBrace, RBrace
    LParen, RParen
    LBracket, RBracket
    Comma, Colon, Semicolon, Dot, At
    Plus, Minus, Star, Slash, Percent, Tilde, Bang
    Assign, EqEq, NotEq, Lt, Le, Gt, Ge, AndAnd, OrOr, Question, Pipe
    PlusEq, MinusEq, StarEq, SlashEq
}

@derive(Copy)
pub struct Token { pub kind: TokenKind, pub span: Span }

@derive(Copy)
pub struct LineCol { pub line: u32, pub col: u32 }

pub struct LexResult { pub tokens: Vec<Token>, pub failed: bool, pub error: CompileError }

pub fn lex(src: [u8]) -> LexResult
pub fn line_col(src: [u8], offset: u32) -> LineCol
pub fn token_text(src: [u8], tok: Token) -> str
pub fn token_eq(src: [u8], tok: Token, s: str) -> bool
pub fn count_tokens(src: [u8]) -> u32       // lex(src).tokens.len().to_u32() without failing
pub fn span_text(src: [u8], span: Span) -> str
pub fn error_at(src: [u8], code: ErrorCode, offset: u32, aux: u32) -> CompileError
```

Rules:
- Always append a final `.Eof` token whose span is `len..len`. Never call `line_col` on offsets beyond `src.len()`.
- Emit `.Newline` for each `\n` (and collapse runs? No: emit one per physical newline; parser skips repeats). `\r\n` counts as one newline. Do not emit `.Newline` inside strings.
- `//` starts a line comment; skip bytes until `\n` (leave the newline to be tokenized). `/*` is not supported: fail `.BadToken` at the `/` + 1? No: a `/` followed by `*` is simply `Slash` then `Star`; parser rejects it.
- Identifiers: `[A-Za-z_][A-Za-z0-9_]*`. Keywords are not distinct token kinds; parser matches `token_text`.
- Numbers: integer `[0-9]+` (underscores allowed between digits) or float `[0-9]+\.[0-9]+` / `[0-9]+\.` / `\.[0-9]+`? Do not start a number at `. ` followed by digit (member access ambiguity): floats require a leading digit. Optional exponent `[eE][+-]?[0-9]+`. A leading `-` is a separate `Minus` token. Stored as `.Number`; parser decodes via `std.text.parse_u64` / `std.num.parse_f64` or own parser. Invalid spellings fail `.BadNumber`.
- Strings: double-quoted with escapes `\n \r \t \\ \" \0`; raw newline inside string fails `.UnterminatedString` at the opening quote; EOF before closing quote fails `.UnterminatedString` at the opening quote. String token span includes both quotes.
- Operators, longest match first: `== != <= >= && || += -= *= /=` then single chars `{}()[],:;.@+-*/%~!<>=?|`.
- Unknown byte (including non-ASCII outside comments/strings): fail `.BadToken` with `aux = byte.to_u32()` at that offset.
- Stop scanning after the first error: return tokens so far plus `.Eof`, `failed = true`, `error` filled.
- Enforce `MAX_TOKENS`: fail `.TooLarge` with `aux = MAX_TOKENS`.
- `line_col` counts lines from 1 and columns in bytes from 1; `\n` increments line and resets col to 1.

## 5. Module 3 — `compiler/core/parser.blood` (owner: Agent 2)

```blood
pub fn parse_pack(src: [u8]) -> ParsedPack fails { CompileError }
pub fn hook_param_ok(stage: Stage, name: str, ty: ValueType, dir: ParamDir) -> bool
pub fn allowed_hook_params(stage: Stage) -> str   // informative listing for diagnostics
```

Parser pipeline inside `parse_pack`:
1. Reject `src.len() > MAX_SOURCE_BYTES` with `.TooLarge`.
2. `let lexed = lex(src)`; if `lexed.failed` fail `lexed.error`.
3. Create `Parser` state (`src`, `tokens`, `at`, `spec = PackSpec.empty()`, `exprs`, `stmts`, `params`, `locals: Vec<Local>` scoped per hook). Parse top-level items until `.Eof`.
4. Parse the single `pack "name" { ... }` block (required, exactly one; a second fails `.DuplicateName`). `@hook` declarations may appear before or after the `pack` block; collect them in source order.
5. After parsing, require at least one profile; `PackSpec.empty()` provides one named `"default"`, so `profiles` always has index 0. If `active_profile` was not set, set it to profile 0's name.
6. `parse_pack` returns `ParsedPack` only; it does not fill `CompileStats`. The pipeline may call `count_tokens(src)` from `lexer.blood` (see §4) to fill `stats.token_count`; tests may call `lex` directly.

### 5.1 `shaderpack.blood` grammar (normative)

Whitespace and newlines: top-level and block entries are line-oriented; a `.Newline` or `;` terminates an entry. Inside parentheses/brackets, and after binary/assignment operators, newlines are skipped. Inside `@hook fn` bodies, `;` terminates statements (newlines are ignored). Duplicate keys in the same block fail `.DuplicateName` (aux = key StrId).

Top-level items:

```text
pack "NAME" { PACK_ENTRY* }
@hook STAGE_OR_NAME [DIM] fn IDENT ( PARAM_LIST? ) [-> TYPE] { STMT* }
```

`PACK_ENTRY` (each starts with an identifier keyword):
- `version "X.Y.Z"` (string; default `"1.0.0"`)
- `namespace "ns"` (string `[A-Za-z_][A-Za-z0-9_.]*`; default derived from pack name: lower-case, non-alnum -> `_`)
- `active_profile "name"` (must match a declared profile after parsing, else `.UnknownProfile`)
- `tod PHASE { TOD_KEY* }` where `PHASE` ∈ `dawn|noon|sunset|midnight|rain`; keys (each followed by a hex string): `sun_tint zenith horizon sun_disc ambient fog water cloud_lit cloud_shade`. Omitted keys inherit `TodColors.default_for(phase)`.
- `dimension DIM { DIM_KEY* }` where `DIM` ∈ `overworld|nether|end`; keys: `fog_top fog_bottom ambient accent` (hex strings) and `density` (float). Omitted keys keep defaults. `overworld` overrides `PackSpec.overworld`.
- `render { RENDER_KEY* }` keys: `sun_angle water_ext_r water_ext_g water_ext_b water_scatter_r water_scatter_g water_scatter_b cloud_coverage bloom_radius` (floats).
- `config KIND NAME { CONFIG_KEY* }` where `KIND` ∈ `float|int|bool|enum` and `NAME` is an identifier. Keys: `min FLOAT`, `max FLOAT`, `default FLOAT|true|false`, `step FLOAT`, `label "Text"`, `enum_max INT`. Defaults if omitted: float `min 0.0 max 1.0 default 0.5 step 0.01`; int `min 0 max 10 default 5 step 1`; bool `min 0 max 1 default 0 step 1`; enum `min 0 max N default 0 step 1`; label = name text. Duplicate config names fail `.DuplicateName`.
- `profile "NAME" { PROFILE_KEY* }` keys: `exposure contrast saturation vibrance bloom_threshold bloom_intensity vignette shadow_softness water_reflect` (floats) and `tonemap` (string). Any omitted key keeps `ProfileSpec.defaults` value. First profile defaults to name `"default"` if none declared. Duplicate profile names fail `.DuplicateName`.
- Unknown top-level key fails `.UnknownTopKey` with `aux = key StrId`.

`@hook` declaration:
- Stage token is an identifier: one of `shadow gbuffers_basic gbuffers_terrain gbuffers_water gbuffers_skytextured gbuffers_clouds gbuffers_entities gbuffers_hand composite final`. Unknown stage fails `.BadHookStage` at the token.
- Optional dimension identifier immediately after stage: `any|overworld|nether|end` (default `any`).
- Then keyword `fn`, hook name identifier (duplicates across same stage+dim fail `.DuplicateName`), parenthesized parameter list, optional `-> TYPE` (must be `void` or omitted; any other return type fails `.BadType`), then block `{ STMT* }`.
- More than `MAX_HOOKS` fails `.TooLarge`.
- Parameter syntax: `(in|out|inout)? TYPE IDENT`; direction defaults to `in`; duplicate parameter names in one hook fail `.DuplicateName`. Each parameter is appended to `ParsedPack.params`; `HookFn.params_start/params_len` slice it. A parameter must satisfy `hook_param_ok`; otherwise fail `.BadHookParam` (aux = param name StrId) at the param span.

Allowed hook parameters (name + exact type + direction):
- All stages allow `in float time`.
- `shadow`: `inout vec4 color`, `in vec2 uv`, `in vec3 world_pos`.
- `gbuffers_basic/terrain/water/skytextured/clouds/entities/hand`: `inout vec4 color`, `in vec2 uv`, `in vec3 world_pos`, `in vec3 normal`.
- `composite`, `final`: `inout vec4 color`, `in vec2 uv`.
Any other parameter name, type, or direction fails `.BadHookParam`. Parameters are optional; the emitter supplies canonical arguments by name.

Hook statements (inside `{ ... }`):
```text
block   := '{' stmt* '}'
stmt    := block
         | ('let' | TYPE) IDENT ('=' expr)? ';'        // type-led: float x = 1.0; let x = expr; (inferred type from init; let needs init)
         | place ASSIGN_OP expr ';'                    // place := IDENT ('.' swizzle)? ; swizzle assignment allowed only on vec/out params/locals
         | 'if' '(' expr ')' stmt ('else' stmt)?
         | 'return' expr? ';'
         | 'for' '(' (stmt_decl | ';') expr? ';' step ')' stmt   // step := IDENT ('+=' | '-=' | '=') expr ; standard for-header
         | 'break' ';'
         | 'continue' ';'
         | expr ';'
```
- Declarations: `float|int|bool|vec2|vec3|vec4|sampler2D` types; `sampler2D` variables may only come from hook params? No sampler2D locals are parsed but emitter rejects in hooks; keep parser accepting type names. `let` infers the init expression's type; missing init fails `.UnexpectedToken`. Redeclaring a name in the same scope fails `.DuplicateName`; inner blocks may shadow locals and parameters (lookup innermost first). A function parameter cannot be redeclared as `let` in the same scope.
- Identifiers: resolved in order locals -> params -> config names -> profile fields -> builtin uniforms. Unknown -> `.UndeclaredVar` at the identifier token. Config/profile identifiers get `Expr.ty` = `.Float`, except a `ConfigDef` of kind `Bool` gets `.Bool`. Canonical profile field names use underscores as listed in `is_profile_field`.
- Expressions (precedence low -> high):
  1. ternary `?:` (right-assoc)
  2. `||`
  3. `&&`
  4. `== !=`
  5. `< <= > >=`
  6. `+ -`
  7. `* / %`
  8. unary `- ! ~` (right-assoc, repeatable)
  9. postfix: call `IDENT(args...)`, member `.swizzle` (1–4 chars from `xyzwrgba`; mixing sets in one swizzle fails `.BadToken`? Use `.UnexpectedToken` at the swizzle span), index `[expr]` (must be integer index; untyped int literal allowed)
  10. primary: float literal (contains `.` or exponent -> `.Float`), int literal (-> `.Int`; range must fit i32 else `.BadNumber`), `true`/`false` (-> `.Bool`), string literal is NOT an expression (fails `.UnexpectedToken`), `vec2(...)|vec3(...)|vec4(...)|float(...)|int(...)|bool(...)` constructors (type `Construct` with `ty` and args; value type = constructor type), parenthesized expr, identifier, `luminance(expr)` (builtin call, returns Float).
- Calls: callee must satisfy `is_builtin_call`; unknown callee fails `.UnsupportedCall` (aux = callee StrId). Argument count: `vec2` 1–2 (1 arg must be Vec2 or scalar splat? enforce: 1 vec2 arg or 2 scalars/vecs; store as Construct and let emitter flatten? Keep parser lenient: 1..=lanes args), `vec3` 1..=3, `vec4` 1..=4, scalar constructors 1 arg, `mix/clamp/smoothstep` 3 args, `step/mod` 2 args, `texture` 2 args, `texelFetch` 3 args, `luminance` 1 arg, all unary math 1 arg, `min/max/pow/dot/distance/cross/reflect/refract` 2 args (refract 3). Wrong count fails `.Arity` with `aux = expected`. `luminance` is stored as `Call { callee: intern("luminance") }`; emitters expand to `dot(v.rgb, vec3(0.2126,0.7152,0.0722))` (alpha ignored for vec4).
- Value typing (minimum): arithmetic requires Float/Int/VecN with matching operands; scalar op vector broadcasts only for `*` and `/` (result vector); `+`/`-` require same shape or fail `.BadType`; comparisons return `.Bool`; logical ops require Bool; ternary branches must have matching ValueType else `.BadType`; assignment value must match target type (scalar broadcast into vec? disallow except swizzle assignments match component count; `.BadType` on mismatch). `Member` swizzle: base must be Vec2/3/4; each lane index < base lanes else `.BadType`; result type = Float for 1 lane else VecN. `Index`: base VecN, index Int, result Float. Calling `luminance` on non-vec fails `.BadType`. `.BadType` uses `aux = 0`.
- `if` condition must be Bool (or Int? require Bool; else `.BadType`); `return` may carry an expression only if the hook return type is non-void (currently always void -> a `return expr;` fails `.BadType`; bare `return;` allowed). Hooks with void return cannot fall off? They may; emitter appends implicit return.
- `for` header: init is either `TYPE IDENT = expr` (no `let` allowed; any type) or empty (just `;`); cond optional (empty = always true); step is `IDENT += expr` / `IDENT -= expr` / `IDENT = expr`. Loop depth > 8 fails `.TooLarge`.
- AST allocation: every expression creates one `Expr` in `exprs`; every statement creates one `Stmt` in `stmts`; blocks store children in `stmts.lists`; calls/constructors store arg IDs in `exprs.args`.
- Root `HookFn.body` is the StmtId of the root `Block` (never INVALID_ID). Empty hook body is a valid Block with count 0.
- Limits: `exprs.exprs.len() > MAX_EXPRS` or `stmts.stmts.len() > MAX_STMTS` fails `.TooLarge`.

Diagnostics: every parser error must call `error_at(src, code, offset, aux)` so `line`/`col` are filled. `eof` errors use `.UnexpectedEof` at `src.len()`.

---

## 6. Module 4 — `compiler/core/optimizer.blood` (owner: Agent 3)

```blood
pub struct OptimizedPack {
    pub spec: PackSpec
    pub exprs: ExprArena
    pub stmts: StmtArena
    pub params: Vec<Param>
    pub stats: CompileStats
}

@derive(Copy)
pub struct FoldCounts {
    pub config_folds: u32
    pub const_folds: u32
    pub pow_folds: u32
    pub invsqrt_folds: u32
    pub algebraic: u32
    pub dead_branches: u32
    pub dead_stmts: u32
}

pub fn optimize(move parsed: ParsedPack, opts: CompileOpts) -> OptimizedPack
pub fn config_value(spec: PackSpec, profile: ProfileSpec, name: str) -> Option<f32>
pub fn estimate_cost(exprs: ExprArena, stmts: StmtArena, root: u32) -> CostEstimate
pub fn estimate_pack(pack: OptimizedPack) -> CostEstimate
```

`optimize` steps:
1. Move `parsed` fields into `OptimizedPack` with zero stats; set `stats.source_bytes`? Pipeline sets source bytes/tokens; optimizer sets `expr_count`, `stmt_count` = raw arena lengths, `alu_cost_before`/`tex_cost`/`branch_cost` = `estimate_pack` over hooks BEFORE passes.
2. Resolve active profile: `prof_idx = resolve_profile_index(spec, opts.profile)`; if `opts.optimize`:
   a. `specialize_configs` (always when optimize, regardless of fold_pow)
   b. `fold_pow_invsqrt` only if `opts.fold_pow`
   c. `fold_constants`
   d. `simplify_algebraic`
   e. `eliminate_dead_branches`
   f. `eliminate_dead_code`
   Repeat c–f once more? No: run the fixed order once, then run `fold_constants` + `eliminate_dead_branches` + `eliminate_dead_code` a second final pass (fixed 2 iterations of the fold/simplify/dead group) to catch simplifications exposed by dead-branch removal. Deterministic.
3. When `opts.optimize == false`: no rewriting; stats counts before == after; `config_folds` etc. = 0.
4. Set `expr_count_after`, `stmt_count_after`, `alu_cost_after` = `estimate_pack(...).alu`; tex/branch from before estimate.

### 6.1 Config specialization (exact)

`config_value(spec, profile, name)` precedence:
1. If `is_profile_field(name)`, return the corresponding `ProfileSpec` field (profile canonical values win over same-named ConfigDef).
2. Else if `spec.find_config(name) != INVALID_ID`, return that `ConfigDef.default_value`.
3. Else `.None`.

`specialize_configs` visits every `Expr` whose kind is `.Var { name }`: if `config_value(spec, profile, pool.text(name))` is `.Some(v)`:
- If `expr.ty == .Bool`: replace kind with `.BoolLit { value: v != 0.0 }`, else `.FloatLit { value: v }`; keep `ty` and `span`; increment `config_folds`.
- Var IDs for hook params/locals are not distinguished in the AST (all are `.Var`). Because params/locals shadow config names, **parser must intern local/param names in the same pool and optimizer must only specialize `.Var` nodes not shadowed**; implement shadow check by walking hook statement scopes: maintain a name set of in-scope params and `Decl` names during traversal; skip specialization when the name is bound in scope. (`Decl` initializers see earlier declarations; a `Decl` name is visible to its init only if parser allowed self-reference — parser rejects it, so add name after visiting init.)

### 6.2 Constant folding

Bottom-up over each hook body (visit children before parent; rewrite in place). Rules:
- Unary `.Neg` on FloatLit/IntLit -> negated literal (normalize -0.0 to 0.0); `.Not` on BoolLit -> negated; `.BitNot` on IntLit -> `~v`.
- Binary on two literals of matching scalar kind:
  - Float: Add/Sub/Mul/Div (Div skipped if `rhs == 0.0`; result must be finite via `std.f32.is_finite`, else skip), Mod skipped if rhs 0.0; Pow via `std.f32.pow` only if finite & both literal; comparisons `Lt Le Gt Ge Eq Ne` -> BoolLit; `.And/.Or` on BoolLit -> BoolLit.
  - Int: Add/Sub/Mul using wrapping? Use checked-by-default arithmetic on small literals; to avoid overflow traps use i64 math then clamp/skip if outside i32 range: fold only when result fits i32. Div/Mod skip if rhs == 0; comparisons -> BoolLit.
- Ternary with literal cond -> replace parent node kind with chosen branch's kind/ty/span fields copied from chosen Expr (do not free the unchosen node; mark unreachable; count one const fold).
- `Construct` not folded (emit as-is).
- Increment `const_folds` per replaced node.

### 6.3 pow / inversesqrt folding (exact)

Recognize `Call { callee: "pow", args: [a, b] }` and `Call { callee: "inversesqrt", args: [a] }`; `callee` comparison uses `StringPool.eq_str`.
- `inversesqrt(FloatLit v)`: if `v > 0.0`, replace node with `FloatLit { value: 1.0 / std.f32.sqrt(v) }`; increment `invsqrt_folds` (also counts as const fold? No, only invsqrt_folds).
- `inversesqrt(x)` where result feeds? Always legal to rewrite to `Binary { op: Div, lhs: FloatLit 1.0, rhs: Call sqrt(x) }`? Only for GLSL; MSL maps `inversesqrt` -> `rsqrt`. Keep non-literal `inversesqrt(x)` unchanged (emitters map the builtin) and increment nothing.
- `pow(FloatLit a, FloatLit b)`: if finite result via `std.f32.pow(a, b)`, replace with `FloatLit`; increment `pow_folds`.
- `pow(x, FloatLit b)` where b is an exact non-negative integer constant:
  - `b == 0.0` -> `FloatLit 1.0`
  - `b == 1.0` -> copy `x` node (replace parent kind/ty/span from x)
  - `b == 2.0` -> `Binary Mul(x, clone_of_x)` — clone the x subtree because AST is a DAG only if shared; to keep no DAG aliasing, clone the subtree into new ExprArena nodes via `clone_expr_subtree` helper (returns new ExprId); count one pow fold.
  - `b == 3.0` -> `Mul(Mul(x, x'), x'')`
  - `b == 4.0` -> `Mul(sq, sq') where sq = Mul(x, x')`
  - `b == 0.5` -> `Call { callee: "sqrt", args: [x] }` (if `sqrt` is emitted; GLSL/MSL both have `sqrt`)
  - other -> unchanged.
  When x is itself a literal the earlier literal-literal rule wins.
- `pow(x, -1.0)` -> `Binary Div(1.0, x)` (optional; include).
- Every replacement preserves overall `ty` = `.Float`; increment `pow_folds` or `invsqrt_folds` exactly once per rewritten node.

### 6.4 Algebraic simplification

Apply to `Binary`, `Unary`, `Call`:
- Pure predicate: an expression is pure iff it contains no `Call` with callee in `{"texture","texelFetch"}` and no `Index`? Simpler: pure = built from literals and Var only (no Call except math builtins; treat all non-texture calls pure if args pure). Define helper `is_pure(exprs, id) -> bool`: literals/Var true; Unary/Binary/Ternary/Construct/Member pure iff children pure; Call pure iff callee not `texture`/`texelFetch` and all args pure; Index false. Use purity before duplicating/dropping operands in rules marked (P).
- Float identities (literal constant on either side):
  - `x + 0` / `0 + x` -> x; `x - 0` -> x; `x * 1` / `1 * x` -> x; `x / 1` -> x
  - `x * 0` / `0 * x` -> `FloatLit 0.0` (P: x pure; otherwise keep)
  - `x - x` (same ExprId on both sides) -> `FloatLit 0.0` (P)
  - `x / x` is NOT simplified (x may be 0)
  - `-(-x)` -> x; `!!x` -> x; `~(~x)` -> x
  - `x * 2.0` -> `x + x` only if x pure? Skip (cost same); do not rewrite.
- `min(x, x)` / `max(x, x)` -> x; `clamp(x, lo, hi)` unchanged; `mix(a, b, 0.0)` -> a (P), `mix(a, b, 1.0)` -> b (P); `step(0.0, x)` unchanged.
- Comparisons `!(a == b)` -> `a != b`, `!(a != b)` -> `a == b`, `!(a < b)` -> `a >= b`, `!(a <= b)` -> `a > b`, `!(a > b)` -> `a <= b`, `!(a >= b)` -> `a < b` (operands unchanged, no duplication).
- `x * 1.0` etc. also match IntLit 0/1 for Int typed nodes.
- Each replacement increments `algebraic`.
- Rewriting a node to a child copies the child's `kind`/`ty` (span stays parent's span); uses `copy_expr_fields` helper.

### 6.5 Dead branch elimination

Traverse statements; for every `.If { cond, body, else_body }`:
- If `exprs[cond]` is `.BoolLit { value: true }`: copy the `Block` kind/span fields of `body` into the `If` statement node (the body must be a `.Block`; if not, wrap is guaranteed by parser). Increment `dead_branches`.
- If `.BoolLit { value: false }`: if `else_body != INVALID_ID` copy its Block kind/span; else replace stmt kind with `.Noop`; increment `dead_branches`.
- Also fold ternary in expressions during this pass if `cond` is BoolLit (replace node with chosen branch fields; increment `dead_branches`).
- Repeat until no change within the pass (bounded by node counts; simple loop with changed flag).

### 6.6 Dead code elimination

For each `.Block { first, count }` (including hook root): scan children in order; once a child is an unconditional `.Return`, `.Break`, or `.Continue`, every later child in that block becomes `.Noop` (increment `dead_stmts` per removed statement; nested blocks inside a dead statement are removed as one statement). Recursively process live child blocks. Then remove "unused pure Decls": within a block, a `.Decl` whose name never appears as a `.Var` in the remainder of the hook body (post-dominating scope check: scan the root hook body for any `.Var` with that name in scope after declaration; simplest conservative: if the name appears in no `.Var` anywhere in the hook body, remove) and whose init is absent or pure -> `.Noop`; increment `dead_stmts`. Do not remove declarations of names also used as params or shadowed in nested scopes if any match exists conservatively (keep if any Var occurrence exists anywhere in the hook body).

### 6.7 Cost estimator (exact)

`estimate_cost(exprs, stmts, root)` returns `CostEstimate`:
- `alu` weights per Expr node:
  - FloatLit/IntLit/BoolLit/Var: 0
  - Unary: 1 + cost(operand)
  - Binary: op weight + lhs + rhs. Weights: Add/Sub/Mul/Mod/Lt/Le/Gt/Ge/Eq/Ne/And/Or = 1; Div = 2; Pow = 4.
  - Ternary: 1 + cond + then + else
  - Construct: lane count (Vec2=2, Vec3=3, Vec4=4; scalar=1) + sum(args)
  - Member: cost(base) (swizzle free)
  - Index: 1 + base + index
  - Call: weight + sum(args). Weights: `abs, floor, ceil, fract, min, max, clamp, mix, step, smoothstep, mod, dot, length, distance, normalize, reflect, refract` = 1; `sin, cos, tan, exp, exp2, log, log2, sqrt, inversesqrt` = 3; `pow, cross` = 4; `luminance` = 2; `float/int/bool/vecN` constructors = 1; `texture` / `texelFetch` = 0 ALU but +1 to `tex` (tex count per call).
- `branch`: +4 per `.If`, +2 per `.For`, +1 per `.Ternary` expression.
- Statement traversal: Block children, Decl init expr, Assign target+value (target Var/Member cost 0/1), Return value, ExprStmt expr, If cond + branches, For init/cond/step/body. `.Noop` costs 0.
- `total = alu + tex * 8 + branch * 4`.
- `estimate_pack` sums `estimate_cost` for every `HookFn.body` (skipping `INVALID_ID`), adding component-wise; `total` recomputed from summed components.

---

## 7. Module 5 — `compiler/core/png.blood` (owner: Agent 4)

Pure Blood RGBA8 PNG encoder, no compression libs, no services.

```blood
pub struct PngImage {
    pub width: u32
    pub height: u32
    pub pixels: Vec<u8>   // row-major RGBA8, len == width * height * 4
}

pub fn crc32(bytes: [u8]) -> u32
pub fn crc32_update(crc: u32, bytes: [u8]) -> u32
pub fn adler32(bytes: [u8]) -> u32
pub fn png_chunk(kind: [u8; 4], data: [u8]) -> Vec<u8>
pub fn encode_rgba8(img: PngImage) -> Vec<u8>
pub fn validate_image(img: PngImage) -> bool
```

Definitions:
- `crc32`: IEEE 802.3 CRC-32, reflected polynomial `0xEDB88320`, init `0xFFFF_FFFF`, final xor `0xFFFF_FFFF`. `crc32_update(crc, data)` continues from a previous raw (final-xored) CRC: internal `c = ~crc`, feed bytes, return `~c`. Build a 256-entry table once inside the function call using `@overflow(wrap)` on that helper (or compute bitwise per byte; table helper recommended: `@overflow(wrap) priv fn crc_table_entry(i: u32) -> u32`). Must equal `std.hash.crc32` for all inputs.
- `adler32`: `s1 = 1, s2 = 0`; per byte `s1 = (s1 + b) % 65521`, `s2 = (s2 + s1) % 65521`; return `(s2 << 16) | s1`. Use u32 math; modulo can be applied every byte (small LUTs) or deferred every 5552 bytes with u64 — exact modulo required.
- `png_chunk(kind, data)`: 4-byte big-endian length, 4 kind bytes, data bytes, 4-byte big-endian CRC of `kind || data` (CRC computed over type+data only, not length).
- `encode_rgba8(img)` exact byte layout (precondition: `validate_image(img)`, valid non-empty dimensions):
  1. PNG signature: `b"\x89PNG\r\n\x1a\n"` (8 bytes).
  2. IHDR data (13 bytes): width u32 BE, height u32 BE, bit depth `8`, color type `6` (RGBA), compression `0`, filter `0`, interlace `0`.
  3. IDAT data: zlib stream:
     - header `0x78 0x01` (CMF=0x78, FLG=0x01; `(0x78*256+0x01) % 31 == 0`).
     - Raw scanlines = for each row `0..height`: filter byte `0x00`, then `width * 4` pixel bytes. Total raw len `raw_len = height * (1 + width * 4)`.
     - Split raw bytes into chunks of at most `65535` bytes. If `raw_len == 0` emit one empty final stored block. For each chunk i: header byte = `0x01` if last chunk else `0x00` (BFINAL bit 0, BTYPE=00 stored), then LEN u16 LE, then `~LEN & 0xFFFF` u16 LE, then chunk bytes. (Non-final blocks: byte 0x00; final: 0x01.) For raw_len exact multiple of 65535, the last chunk is full and final.
     - Trailer: Adler-32 of raw scanlines as u32 BE.
  4. IEND chunk with empty data.
- `validate_image`: `width > 0 && height > 0` and `pixels.len() == width.to_u64() * height.to_u64() * 4` and len fits u32/u64 safely.
- `@budget(max_heap_allocs: 0)` is NOT required on production leaf; add private budgeted test wrappers in tests if desired.
- Test vectors (exact): `crc32(b"123456789") == 0xCBF4_3926`; `adler32(b"Wikipedia") == 0x11E6_0398`; output begins `89 50 4E 47 0D 0A 1A 0A`; IHDR at bytes 8..33 with length 13 and type `IHDR`; chunk CRCs verify.

## 8. Module 6 — `compiler/core/lut_gen.blood` (owner: Agent 5)

```blood
pub const SKY_W: u32 = 64
pub const SKY_H: u32 = 32
pub const WATER_W: u32 = 64
pub const WATER_H: u32 = 8
pub const CLOUD_W: u32 = 64
pub const CLOUD_H: u32 = 64
pub const TONEMAP_W: u32 = 256
pub const TONEMAP_H: u32 = 4
pub const LUT_SKY_PATH: str = "shaders/luts/sky_lut.png"
pub const LUT_WATER_PATH: str = "shaders/luts/water_lut.png"
pub const LUT_CLOUD_PATH: str = "shaders/luts/cloud_lut.png"
pub const LUT_TONEMAP_PATH: str = "shaders/luts/tonemap_lut.png"

pub struct LutSet {
    pub sky: PngImage
    pub water: PngImage
    pub cloud: PngImage
    pub tonemap: PngImage
}

pub fn eval_frame_uniforms(pack: PackSpec, profile: ProfileSpec, tod: f32, rain: f32, wetness: f32, dimension: u32) -> FrameUniforms
pub fn gen_sky_lut(pack: PackSpec, profile: ProfileSpec) -> PngImage
pub fn gen_water_lut(pack: PackSpec, profile: ProfileSpec) -> PngImage
pub fn gen_cloud_lut(pack: PackSpec, profile: ProfileSpec) -> PngImage
pub fn gen_tonemap_lut(pack: PackSpec, profile: ProfileSpec) -> PngImage
pub fn generate_luts(pack: PackSpec, profile: ProfileSpec) -> LutSet
pub fn encode_luts(luts: LutSet) -> Vec<BinFile>   // sorted by path: cloud, sky, tonemap, water
```

### 8.1 `eval_frame_uniforms` (shared by LUTs, GLSL uniform comments, MSL struct, tests)

Inputs: `tod` clamped to `[0,1)` (if `>= 1.0` or negative use fract-like wrap: `tod = tod - floor(tod)`), `rain` clamped `[0,1]`, `wetness` clamped `[0,1]`, `dimension` clamped to 0..2.
- Palette interpolation over keyframes: `t = tod * 1000` integerized? Use exact float comparisons:
  - `0.0 <= tod < 0.25`: `lerp(dawn, noon, tod / 0.25)`
  - `0.25 <= tod < 0.5`: `lerp(noon, sunset, (tod - 0.25) / 0.25)`
  - `0.5 <= tod < 0.75`: `lerp(sunset, midnight, (tod - 0.5) / 0.25)`
  - `0.75 <= tod < 1.0`: `lerp(midnight, dawn, (tod - 0.75) / 0.25)`
  Each of the 9 `TodColors` fields interpolates linearly via `TodColors.lerp`.
- Rain blend: `r = rain * 0.85`; each color = `Rgb.lerp(base, pack.rain.<field>, r)`.
- Dimension override (after rain blend):
  - `1` (Nether): `sky_zenith = nether.fog_top`, `sky_horizon = nether.fog_bottom`, `ambient = nether.ambient`, `sun_tint = nether.accent`, `sun_disc = nether.accent`, `fog = nether.fog_top`, `water = nether.fog_bottom`, `cloud_lit = nether.ambient`, `cloud_shade = nether.fog_bottom`; `fog_density = nether.density`.
  - `2` (End): `sky_zenith = end.fog_top`, `sky_horizon = end.fog_bottom`, `ambient = end.ambient`, `sun_tint = end.accent`, `sun_disc = end.accent`, `fog = end.fog_top`, `water = end.fog_bottom`, `cloud_lit = end.ambient`, `cloud_shade = end.fog_bottom`; `fog_density = end.density`.
  - `0`: no override; `fog_density = pack.overworld.density * (1.0 + rain * 0.6)`.
- Sun geometry: `theta = tod * 6.2831853`; `sun_elevation = sin(theta)`; raw direction `(0.94 * cos(theta), sun_elevation, 0.34)` normalized (if length 0 use `(0,1,0)`); `moon_dir = -sun_dir`; `sun_angle = pack.defaults.sun_angle * 0.017453292` radians; `time = tod * 24000.0`.
- Profile copies: exposure..water_reflect and `tonemap` from `profile`; `rain_strength = rain`; `wetness` = clamp; `dimension`.
- All `Rgb` outputs are sRGB normalized.

### 8.2 Tonemap curves (`Tonemap.apply(t, x)`; input clamped `>= 0`, output clamped `[0,1]`)

- `.Soft`: `1.0 - exp(-1.6 * x)`
- `.Filmic`: Uncharted2-style: `A=0.15, B=0.50, C=0.10, D=0.20, E=0.02, F=0.30`; `f(v) = ((v*(A*v+C*B)+D*E)/(v*(A*v+B)+D*F)) - E/F`; result `f(x * 2.25) / f(2.25)`? Use normalized white 2.25: `f(x)/f(2.25)` where `f` includes the -E/F term. Clamp [0,1].
- `.Aces`: Narkowicz fit: `clamp((x*(2.51*x+0.03))/(x*(2.43*x+0.59)+0.14), 0.0, 1.0)`
- `.Reinhard`: extended with white `W=2.25`: `clamp(x*(1.0 + x/(W*W))/(1.0 + x), 0.0, 1.0)`
- `.Agx`: pastel shoulder: `clamp(x/(x+0.16)*1.02, 0.0, 1.0)`

### 8.3 LUT pixel formulas (deterministic; byte = `floor(clamp(v,0,1)*255 + 0.5).to_u8()`)

All generators first compute `let u = eval_frame_uniforms(pack, profile, 0.25, 0.0, 0.0, 0)` (noon overworld palette) except where noted; they must not mutate state or allocate globally.

1. **Sky LUT** `gen_sky_lut` (64×32 RGBA, row 0 = zenith, row 31 = horizon):
   - For pixel `(x, y)`: `az = x / 63.0` (0..1 around horizon), `elev = 1.0 - y / 31.0` (0 horizon .. 1 zenith), `t = pow(1.0 - elev, 2.2)`; base = `lerp(u.sky_zenith, u.sky_horizon, t)`.
   - Sun direction in LUT space `s = normalize(vec3(cos((az - 0.5) * 3.1415927), elev, sin((az - 0.5) * 3.1415927) * 0.25))`; `d = max(dot(s, normalize(vec3(0.0, 0.35, 1.0))), 0.0)`.
   - Halo = `pow(d, 32.0) * 0.35 + pow(d, 4.0) * 0.08`; color = `base + u.sun_disc * halo`; RGB = clamp, A = 1.0.
2. **Water LUT** `gen_water_lut` (64×8 RGBA):
   - x: depth `depth = (x / 63.0) * 32.0` blocks. y: view band `v = y / 7.0` (0 = grazing, 1 = normal incidence).
   - Extinction `k = (pack.defaults.water_ext_r, water_ext_g, water_ext_b)`; transmittance `T = exp(-k * depth)`.
   - Scatter tint `S = (water_scatter_r, water_scatter_g, water_scatter_b) * (1.0 - exp(-depth * 0.5))`.
   - Fresnel: `F = 0.02 + 0.98 * pow(1.0 - v, 5.0)`; reflection tint = `lerp(u.water, u.sky_horizon, F) * profile.water_reflect`.
   - Output RGB = `clamp(S * (1.0 - F) + reflection * F * 0.5, 0, 1)`; A = `clamp(1.0 - (T.r+T.g+T.b)/3.0, 0, 1)`.
3. **Cloud LUT** `gen_cloud_lut` (64×64 RGBA, tileable not required):
   - Value-noise: `hash2(ix, iy) = fract(sin(ix * 127.1 + iy * 311.7) * 43758.5453)`; bilinear value noise at `(px * scale / 64.0, py * scale / 64.0)` with integer cell floor and smoothstep interpolation; FBM sums octaves `o=0..3` with lacunarity 2.0, gain 0.5.
   - R = fbm at scale 4.0; G = fbm at scale 8.0 offset `(17.0, 31.0)`; B = fbm at scale 16.0 offset `(43.0, 7.0)`; coverage `c = pack.defaults.cloud_coverage`; A = `smoothstep(1.0 - c, 1.0, R * 0.7 + G * 0.3)`.
4. **Tonemap LUT** `gen_tonemap_lut` (256×4 RGBA; row y = tonemap kind 0 Soft, 1 Filmic, 2 Aces, 3 Reinhard? Must cover 5 kinds? 4 rows only; choose rows: 0 = Filmic (profile default), 1 = Soft, 2 = Aces, 3 = Reinhard; AgX uses analytic curve in shader, not in LUT. Document this mapping and export helper `pub fn tonemap_lut_row(t: Tonemap) -> u32` returning 0..3, AgX -> 3 (approximation? Better: row 0 Soft, 1 Filmic, 2 Aces, 3 Reinhard; AgX analytic only). `tonemap_lut_row(.Agx) == 3` documented as fallback.
   - x: input linear HDR `inp = (x / 255.0) * 4.0`. Value `o = Tonemap.apply(kind_for_row(y), inp)`. RGB = `(o,o,o)`, A = 0.5 + 0.5*o.

Helper `pub fn tonemap_lut_row(t: Tonemap) -> u32`: Soft 0, Filmic 1, Aces 2, Reinhard 3, Agx 3.
Generate each PngImage with `pixels` len `w*h*4`; `encode_luts` encodes via `png.encode_rgba8` into `BinFile` with paths `LUT_*_PATH`, sorted ascending by path (`cloud_lut.png`, `sky_lut.png`, `tonemap_lut.png`, `water_lut.png`).

---

## 9. Module 7 — `compiler/core/emit_glsl.blood` (owner: Agent 6)

Emits the complete Iris 1.8.12 + Sodium 0.6.13 macOS OpenGL 4.1 shaderpack from `OptimizedPack`. All GLSL is clean-room generated from the AST and pack palettes (never copied from external packs).

```blood
pub const GLSL_VERSION_LINE: str = "#version 410 core"
pub const MAX_OUTPUT_TEXT_BYTES: u64 = 4_194_304

pub struct GlslOutput {
    pub files: Vec<TextFile>   // sorted by path ascending
    pub bins: Vec<BinFile>     // empty; LUT PNGs are appended by compile_bytes
    pub stats: CompileStats
}

pub fn emit_glsl(pack: OptimizedPack, opts: CompileOpts) -> GlslOutput fails { CompileError }
pub fn emit_expr_glsl(pack: OptimizedPack, id: u32, mut out: std.bytes.Bytes) fails { CompileError }
pub fn emit_stmt_glsl(pack: OptimizedPack, id: u32, indent: u32, mut out: std.bytes.Bytes) fails { CompileError }
```

### 9.1 Mandatory file list (exact paths under output root)

Root `shaders/`:
- `shaders/shaders.properties`
- `shaders/lang/en_US.lang`
- Fragment/vertex pairs (both `.vsh` and `.fsh` for each program):
  `shadow`, `gbuffers_basic`, `gbuffers_terrain`, `gbuffers_water`, `gbuffers_skytextured`, `gbuffers_clouds`, `gbuffers_entities`, `gbuffers_hand`, `gbuffers_textured`, `composite`, `composite1`, `composite2`, `composite3`, `composite4`, `final`
  (i.e. 15 programs × 2 = 30 files; `composite` shares `composite.vsh`).
- `shaders/standalone_final.fsh` (self-linking standalone final composite using `in vec2 texcoord;` from the fullscreen VS shim and `out vec4 fragColor;`).
- Dimension overrides (only when `opts.dimension_variants` is true; still emitted by default):
  - `shaders/world-1/` (Nether): `composite.fsh`, `composite1.fsh`, `composite2.fsh`, `composite3.fsh`, `composite4.fsh`, `final.fsh`, `standalone_final.fsh`, `gbuffers_skytextured.fsh`.
  - `shaders/world1/` (End): same 8 files.
  When `opts.dimension_variants == false`, omit the `world-1` and `world1` folders entirely.
- `shaders/lang/en_US.lang`: lines `option.<config_name>=<label>` for every `ConfigDef` plus `option.<config_name>.<v>=<v>` enum value labels (generic numeric labels for enum 0..enum_max) and `profile.<PROFILE_NAME>=<PROFILE_NAME>` for every profile. Config names are emitted lower-case as declared.
- `opts.max_output_bytes > 0` and total emitted text bytes exceeding it fails `.TooLarge` (aux = total).

Total required files with defaults (dimension variants on): 1 + 1 + 30 + 1 + 16 = **49 text files**. Tests must assert the exact count and path set.

### 9.2 GLSL header and common prolog (in every `.vsh` and `.fsh`)

Every vertex and fragment file starts with:
```glsl
#version 410 core
```
then a generated comment `// bshader pack: <name> <version> — generated; do not edit`, then the prolog:
- Standard uniforms declared exactly once per file (unused ones are legal):
  `uniform mat4 gbufferModelView; uniform mat4 gbufferModelViewInverse; uniform mat4 gbufferProjection; uniform mat4 gbufferProjectionInverse; uniform mat4 shadowModelView; uniform mat4 shadowProjection; uniform vec3 cameraPosition; uniform vec3 sunPosition; uniform vec3 moonPosition; uniform vec3 shadowLightPosition; uniform vec3 upPosition; uniform float viewWidth; uniform float viewHeight; uniform float near; uniform float far; uniform float sunAngle; uniform int worldTime; uniform float frameTimeCounter; uniform float rainStrength; uniform float wetness; uniform float aspectRatio; uniform vec3 skyColor; uniform vec3 fogColor;`
- Custom pack uniforms (declared in every file where referenced; values come from `shaders.properties` `uniform.<type>.<name>=<literal>` lines generated from the active profile + palettes at noon):
  `uniform float bshaderExposure; uniform float bshaderContrast; uniform float bshaderSaturation; uniform float bshaderVibrance; uniform float bshaderBloomThreshold; uniform float bshaderBloomIntensity; uniform float bshaderVignette; uniform float bshaderShadowSoftness; uniform float bshaderWaterReflect; uniform float bshaderFogDensity; uniform vec3 bshaderSkyZenith; uniform vec3 bshaderSkyHorizon; uniform vec3 bshaderSunTint; uniform vec3 bshaderSunDisc; uniform vec3 bshaderAmbient; uniform vec3 bshaderFog; uniform vec3 bshaderWater; uniform vec3 bshaderCloudLit; uniform vec3 bshaderCloudShade; uniform vec3 bshaderSunDir; uniform vec3 bshaderMoonDir;`
  Note: canonical profile/config names in hook source were already folded to literals by the optimizer, so the emitted hook code does not reference these uniforms; generated built-in stage code uses them for grading/palette color and `shaders.properties` supplies them. Do not redeclare a uniform twice.
- Texture samplers: `uniform sampler2D colortex0; colortex1; colortex2; colortex3; colortex4; colortex5; colortex6; colortex7; depthtex0; depthtex1; shadowtex0; shadowtex1; gtexture; lightmap; normals; specular; skyLut; waterLut; cloudLut; tonemapLut;` (declare only in fragment files that use them, or declare all in all fragment files; vertex files omit samplers).
- Helper functions (emit once per file, `@inline`-style plain GLSL functions): `float bshader_luma(vec3 c)` = `dot(c, vec3(0.2126,0.7152,0.0722))`, `vec3 bshader_tonemap(vec3 c)` (selected by active profile `Tonemap` with exact §8.2 curves), `vec3 bshader_grade(vec3 c)` (exposure, contrast around pivot 0.45 via `clamp((c-0.45)*contrast+0.45, 0.0, 1.0)`, saturation/vibrance), `vec3 bshader_srgb_to_linear(vec3 c)`, `vec3 bshader_linear_to_srgb(vec3 c)`, `vec3 bshader_palette_mix(...)` (noon/dawn/sunset/midnight blend by `sunAngle` using baked literals from pack palettes, dimension variants bake their own palette).
- No `#include` lines. No `#extension` needed on core 4.1.
- Fragment outputs: every `.fsh` declares `layout(location = 0) out vec4 fragColor;` (and for gbuffers programs that write extra buffers, `layout(location = N) out vec4 outN;` plus the Iris directive comment `/* DRAWBUFFERS:...*/` on the first line after the version? Keep the comment right before the first `layout` line or immediately after `#version`). Minimum requirement checked by tests: every `.fsh` contains `layout(location = 0) out vec4 fragColor;`.
- Vertex inputs/outputs: vertex shaders declare only explicit `layout(location = N) in ...` attributes they read (e.g. `layout(location = 0) in vec3 vaPosition; layout(location = 1) in vec4 vaColor; layout(location = 2) in vec2 vaUV2; layout(location = 3) in vec2 vaUV0; layout(location = 4) in ivec2 vaUV1; layout(location = 5) in vec3 vaNormal;`) and `out vec2 texcoord; out vec4 vColor; out vec2 vLightmap;`. Fragment shader inputs must match `in` names for the paired VS. Keep VS/FS pairs link-clean under `gl_validate --compile`.
- All files must end with a newline and be valid UTF-8 ASCII text.

### 9.3 `shaders.properties` (exact required keys)

Generated file with at least:
```properties
# generated by blood-shader <version> for <pack> <version>
dynamicHandLight=true
oldLighting=false
separateAo=true
underwaterOverlay=false
vignette=false
sunPathRotation=0.0
shadowMapResolution=2048
shadowDistance=160.0
sliders=bshaderShadowSoftness
screen=<empty> [PROFILE] <empty> [GRADE] [SKY] [WATER] [POST]
screen.PROFILE=<profile>
screen.GRADE=bshaderExposure bshaderContrast bshaderSaturation bshaderVibrance
screen.SKY=bshaderShadowSoftness
screen.WATER=bshaderWaterReflect
screen.POST=bshaderBloomThreshold bshaderBloomIntensity bshaderVignette
profile.<NAME>=<NAME> <profile overrides>
uniform.float.bshaderExposure=<value>
... one `uniform.<type>.<bshaderName>=<vec/float literal>` per custom uniform in §9.2 ...
texture.skyLut=shaders/luts/sky_lut.png
texture.waterLut=shaders/luts/water_lut.png
texture.cloudLut=shaders/luts/cloud_lut.png
texture.tonemapLut=shaders/luts/tonemap_lut.png
```
Plus option annotations for each `ConfigDef`: emit `const <glsl_type> <name> = <default>; // [<values>]` inside the prolog of one generated helper section (fragment files) or as `option` comments; at minimum emit a line `# option <name>=<default>` in `shaders.properties`? **Normative minimal contract:** `shaders.properties` contains `profile.<NAME>=` lines for every profile in `pack.spec.profiles`, `uniform.<type>.<bshaderName>=` lines for every custom uniform, `texture.<lut>=shaders/luts/<file>.png` for all 4 LUTs, and `sliders=bshaderShadowSoftness`; `en_US.lang` carries the option labels. Builder may add Iris-valid option annotations; they must not break the minimal contract.

### 9.4 Stage generation

For each Stage emitted (shadow, gbuffers_*, composite, composite1..4, final), generate built-in passes that use the pack palette/config and current LUTs:
- **shadow.vsh/fsh**: shadow pass writes depth; vertex applies `shadowModelView`/`shadowProjection` to `vaPosition`; fragment writes `vec4(1.0)` to `fragColor` (color unused); PCF softness uniform `bshaderShadowSoftness` used in shadow shader helper `float bshader_shadow_pcf(...)`.
- **gbuffers_***: pass `colortex0` = albedo * `vColor`, `colortex1` = encoded normal (optional), `colortex2` = lightmap/emissive; terrain/water/entities/hand/skytextured/clouds use `gtexture` (skytextured) / vertex color; `gbuffers_water` writes alpha and reflects via `waterLut`; `gbuffers_skytextured` samples `gtexture` and blends `bshaderSkyHorizon`; `gbuffers_clouds` samples `cloudLut`.
- **composite .. composite4**: chain order:
  - `composite`: sample `colortex0` (and `colortex1`) at `texcoord`, apply bloom threshold `bshaderBloomThreshold`, write to `colortex0` (DRAWBUFFERS:0) and bloom term to `colortex4`.
  - `composite1`: separable blur of `colortex4` using `bshaderBloomIntensity` and `pack.defaults.bloom_radius`, write `colortex0`.
  - `composite2`: water pass `waterLut` + Fresnel reflection and fog color `bshaderFog`/`bshaderFogDensity`, write `colortex0`.
  - `composite3`: grade `bshaderExposure`, `bshaderContrast`, `bshaderSaturation`, `bshaderVibrance`; sample `tonemapLut` at row `tonemap_lut_row(profile.tonemap)`; apply `bshaderVignette`; write `colortex0`.
  - `composite4`: final color correction / copy to `colortex0` (passthrough with dither if needed).
  - `final`: sample `colortex0` at `texcoord`, apply `bshader_tonemap`, sRGB encode, write `fragColor`.
- **standalone_final.fsh**: self-contained final shader: `in vec2 texcoord; layout(location = 0) out vec4 fragColor; uniform sampler2D colortex0; ...`, samples `colortex0` at `texcoord`, applies active tonemap + sRGB encode, writes `fragColor = vec4(col, 1.0);`. Must compile with `gl_validate --compile - standalone_final.fsh`.
- **Dimension variants** (`world-1/` Nether, `world1/` End): copies of composite/composite1..4/final/standalone_final/gbuffers_skytextured fragment shaders with `bshaderSky* / bshaderFog* / bshaderAmbient / bshaderPalette*` baked to `eval_frame_uniforms(pack.spec, active_profile, 0.25, 0.0, 0.0, 1 or 2)` values (Nether = dimension 1: fog #8A1F10→#3A0B07, ambient #A34B36, lava accent #FF7A2E, density 0.055; End = dimension 2: fog #141026→#1D1838, ambient #4B3D7A, void accent #7A5BC7, density 0.022).
- **Hook fusion**: for every `HookFn` whose stage matches a generated program and whose `dim` matches (Any or the dimension variant's Dim; root files handle Any + Overworld hooks, world folders handle their Dim hooks *in addition to* Any hooks), emit:
  1. A helper function before `main`: `void bshader_hook_<hookname>(inout vec4 color, ...params...) { <translated body> }` with parameters in declared order and types from `ValueType` (`vec2/vec3/vec4/float/int/bool/sampler2D`).
  2. A call in the stage's `main` at the point where `color`/`uv`/`world_pos`/`normal`/`time` are available: `bshader_hook_<hookname>(color, ...)` with canonical arguments: `color` (declared vec4), `uv` = `texcoord`, `world_pos` = `(gbufferModelViewInverse * vec4(0.0,0.0,0.0,1.0)).xyz` (placeholder valid vec3), `normal` = `normalize(vaNormal)` in VS or `vec3(0.0,1.0,0.0)` in FS, `time` = `frameTimeCounter`. Every hook param must be one of the allowed names; else fail `.BadHookParam`. Multiple hooks for one stage are emitted and called in `pack.spec.hooks` order. Hooks for `Final` on root files apply to `final.fsh` and `standalone_final.fsh` when they only use `color`, `uv`, `time`; dimension-specific Final hooks apply to the matching world folder's final + standalone_final.
  3. Zero hooks is valid (pure built-in pack).
- **AST translation (`emit_expr_glsl`, `emit_stmt_glsl`)**: emit literals with 6 decimals or shortest (float literal must contain `.` or exponent, e.g. `1.0`; normalize `-0.0`); IntLit decimal; BoolLit `true`/`false`; Var -> name text; Unary -> `-`, `!`, `~`; Binary -> infix with parentheses around every binary node to preserve precedence; Pow node -> `pow(a, b)`; Ternary -> `((c) ? (a) : (b))`; Call -> GLSL builtin names: `sin cos tan abs floor ceil fract mod min max clamp mix step smoothstep sqrt inversesqrt pow exp exp2 log log2 length distance dot cross normalize reflect refract texture texelFetch`; `luminance(x)` -> `bshader_luma((x).rgb)`; `Construct` -> `vecN(...)` or scalar cast `float(x)`/`int(x)`/`bool(x)`; `Member` -> `(base).xyz` using swizzle chars `xyzw` mapped from lane 0..3; `Index` -> `(base)[i]`; Decl -> `<type> name = init;` (or uninitialized `<type> name;`); Assign -> `target op value;` (`.Set` -> `=`, others `+=` etc.); If/else with braces; For; Break; Continue; Return; ExprStmt; Noop emits nothing. Every statement ends with `;\n` and is indented with 2 spaces per level. Unknown call or undeclared var fails `.UnsupportedCall` / `.UndeclaredVar`. `sampler2D` locals fail `.BadType`.

### 9.5 Informative guidance for the builder

- Keep built-in shaders simple but visually coherent with the palettes (gradient sky, water tint/Fresnel via water LUT, cloud LUT lookup, bloom threshold/blur, tonemap + sRGB). They must compile, link, and run at 1080p in `gl_validate --bench` without errors.
- Generate outgoing `texcoord` from `vaUV0` (or fullscreen tri for post passes) so `gl_validate` links; unused varyings are allowed.
- Use `std.bytes.Bytes` for emitters; the largest file is a few KB.

## 10. Module 8 — `compiler/core/emit_msl.blood` (owner: Agent 7)

```blood
pub const MSL_PATH: str = "shaders.metal"

pub struct MslOutput { pub source: str, pub stats: CompileStats }

pub fn emit_msl(pack: OptimizedPack, opts: CompileOpts) -> MslOutput fails { CompileError }
pub fn emit_expr_msl(pack: OptimizedPack, id: u32, mut out: std.bytes.Bytes) fails { CompileError }
```

`shaders.metal` contract:
- Starts with `#include <metal_stdlib>\nusing namespace metal;\n`.
- Declares `struct BShaderFrame { ... };` with exact field order and types:
  `float4x4 gbufferModelView; float4x4 gbufferProjection; float4 cameraPosition; float4 sunDir; float4 moonDir; float4 skyZenith; float4 skyHorizon; float4 sunTint; float4 sunDisc; float4 ambient; float4 fogColor; float4 waterColor; float4 cloudLit; float4 cloudShade; float time; float wetness; float rainStrength; float sunElevation; float exposure; float contrast; float saturation; float vibrance; float bloomThreshold; float bloomIntensity; float vignette; float shadowSoftness; float waterReflect; float fogDensity; uint dimension; float pad0; float pad1;` (all float4 colors use `.rgb` and alpha 1.0; 16-byte alignment maintained if placed after matrices: every float4 aligned, scalar tail ≤ 64 bytes).
- Declares `struct BShaderVertex { float4 position; float2 texcoord; float4 color; float2 lightmap; };` and `struct BShaderVarying { float4 position [[position]]; float2 texcoord; float4 color; float2 lightmap; };`.
- Fullscreen vertex function: `vertex BShaderVarying bshader_fullscreen_vertex(uint vid [[vertex_id]])` producing a fullscreen triangle (`pos = float2((vid << 1) & 2, vid & 2); position = float4(pos * 2.0 - 1.0, 0.0, 1.0); texcoord = pos;`).
- One fragment function per Stage with matching program file in GLSL, named `fragment float4 bshader_<program>_fragment(BShaderVarying in [[stage_in]], constant BShaderFrame& frame [[buffer(0)]], texture2d<float> colortex0 [[texture(0)]], sampler linearSampler [[sampler(0)]])` for post/composite stages, and analogous names `bshader_<program>_fragment` for all 10 stages (`shadow`, `gbuffers_basic`, `gbuffers_terrain`, `gbuffers_water`, `gbuffers_skytextured`, `gbuffers_clouds`, `gbuffers_entities`, `gbuffers_hand`, `composite`, `final`). `bshader_composite_fragment` applies bloom/grade/tonemap; `bshader_final_fragment` samples colortex0 and tonemaps.
- Hook bodies translate with the same rules as §9.4 (GLSL-style syntax is valid MSL for arithmetic): `vecN` -> `floatN`, `mix/clamp/smoothstep/fract/floor/sin/cos/exp/log2/pow` keep names, `inversesqrt` -> `rsqrt`, `mod(a,b)` -> `fmod(a,b)`, `texture(s, uv)` -> `s.sample(linearSampler, (uv))`, `texelFetch(s, uv, l)` -> `s.read(uint2((uv)), l)`, `luminance(x)` -> `bshader_luma((x).rgb)`, `float(x)/int(x)/bool(x)` -> `float(x)/int(x)/bool(x)`, member swizzles identical. Each hook becomes a `static inline` helper `bshader_hook_<name>` invoked from the appropriate stage function (same stage/dim mapping; dim Any applied in base functions, dim Nether/End select baked palettes via `frame.dimension`).
- Helpers: `static inline float bshader_luma(float3 c)`, `static inline float3 bshader_tonemap(float3 c, uint curve)` implementing §8.2 curves (0 Soft, 1 Filmic, 2 Aces, 3 Reinhard, 4 Agx), `static inline float3 bshader_grade(float3 c, constant BShaderFrame& frame)`.
- Deterministic, ASCII, ends in newline; output `opts.max_output_bytes` size check applies (fail `.TooLarge`).
- Verification (manual, not required in `blood test`): if `xcrun -sdk macosx metal` is available, `xcrun -sdk macosx metal -c shaders.metal -o /tmp/bshader.air` must succeed; tests at minimum check markers and absence of unresolved `{{` / `vec` type names inside `struct BShaderFrame`.

### 10.1 Module 9 — `compiler/core/cache.blood` (owner: Agent 8)

```blood
pub const CACHE_DOMAIN: str = "bshader-cache-v1"

pub fn key_material(pack_source: [u8], opts: CompileOpts) -> Vec<u8>
pub fn cache_key(pack_source: [u8], opts: CompileOpts) -> [u8; 32]
pub fn hex_lower(bytes: [u8; 32]) -> str
pub fn cache_key_hex(pack_source: [u8], opts: CompileOpts) -> str
pub fn cache_file_path(cache_root: str, key: [u8; 32]) -> str
```

Exact key material (little-endian integers):
- bytes of `"bshader-cache-v1"` (16 bytes, ASCII) followed by one `0x00` byte (17 bytes total)
- `CACHE_FORMAT_VERSION` u32 LE (1)
- `ABI_VERSION` u32 LE (1)
- `PACK_FORMAT_VERSION` u32 LE (1)
- `pack_source.len().to_u32()` u32 LE
- `pack_source` bytes
- `CompileOpts.pack(opts)` u64 LE

`cache_key` returns `std.hash.blake3(key_material(pack_source, opts))` (pure, no needs). Do not include timestamps, paths, or profile names — only source bytes and packed opts.
`hex_lower`: 64 lowercase hex chars (`0-9a-f`), byte order as returned.
`cache_key_hex` = `hex_lower(cache_key(...))`.
`cache_file_path(cache_root, key)`: `std.path.join(std.path.join(cache_root, hex[0..2]), hex + ".bsha")` (first two hex chars as subdirectory). Construct via `std.path.join` and string append (`let s: str = ...; s.push(".bsha")`), never `"$dir/$name"` for paths (std.path.join only).
Known vectors: `hex_lower(std.hash.blake3(b""))` must be `af1349b9f5f9a1a6a0404dea36dcc9499bcb25c9adc112b7cc9a93cae41f3262` and `std.hash.blake3(b"abc")` = `6437b3ac38465133ffb63b75273a8db548c558465d79db03fd359c6cd5bd9d85`. Key changes when any option bit changes or any source byte changes.

### 10.2 Module 10 — `compiler/core/ffi.blood` (owner: Agent 8)

Responsibilities: pipeline `compile_bytes`, BSHA archive codec, size-query C ABI, `@export` wrappers.

```blood
pub const ARCHIVE_MAGIC: [u8; 4] = b"BSHA"
pub const ARCHIVE_VERSION: u32 = 1
pub const ARCHIVE_STATUS_OK: u32 = 0
pub const ARCHIVE_STATUS_ERROR: u32 = 1

pub struct ArchiveEntry { pub path: str, pub data: Vec<u8> }

pub fn compile_bytes(pack_src: [u8], opts: CompileOpts) -> CompileOutput fails { CompileError }
pub fn archive_encode(entries: Vec<ArchiveEntry>, status: u32) -> Vec<u8>
pub fn archive_decode(bytes: [u8]) -> Vec<ArchiveEntry> fails { CompileError }
pub fn compile_to_archive(pack_src: [u8], opts: CompileOpts) -> Vec<u8>
pub fn version_packed() -> u64
pub fn ffi_compile(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64
pub fn ffi_compile_glsl(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64
pub fn ffi_compile_msl(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64
pub fn ffi_cache_key(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64
```

`CompileOpts.pack(o) -> u64` layout (in types.blood):
- bits 0..=1: target: 0 = `.Glsl`, 1 = `.Msl`, 2 = `.Both` (3 invalid -> unpack maps to `.Glsl`)
- bit 2: optimize
- bit 3: fold_pow
- bit 4: emit_luts
- bit 5: emit_msl
- bit 6: dimension_variants
- bits 7..=15: profile index low 9 bits (`INVALID_ID` -> `0x1ff`)
- bits 16..=23: flags low 8 bits (high bits truncated)
- bits 24..=31: `PACK_FORMAT_VERSION` in low byte (1)
- upper bits zero.
`unpack` mirrors exactly; bits 24..31 mismatch is not an error (reserved).

`compile_bytes` pipeline:
1. If `opts.max_output_bytes > 0` enforce on final serialized text+bin bytes (sum lengths) else ignore.
2. `let parsed = parse_pack(pack_src)?`; record source bytes/tokens (`lex` count optional: set `stats.source_bytes = pack_src.len().to_u32()`, `token_count = 0` is allowed; tests don't require nonzero).
3. `let mut optimized = optimize(move parsed, opts)` (passes gated inside).
4. `profile = resolve_profile_index(optimized.spec, opts.profile)`; `profile_spec = optimized.spec.profiles[profile]`.
5. If `opts.target` is `.Glsl` or `.Both`: call `emit_glsl(optimized, opts)?`; append its `files` to `texts`, `bins` to `bins`; add `stats.glsl_bytes`. If `opts.emit_luts`: `let luts = generate_luts(optimized.spec, profile_spec)`; append `encode_luts(luts)` to `bins`; add `stats.lut_bytes`.
6. If `opts.target` is `.Msl` or `.Both`, or `opts.emit_msl` is true: call `emit_msl(optimized, opts)?`; append `TextFile { path: MSL_PATH, text: msl.source }` to `texts`; add `stats.msl_bytes`.
7. Sort `texts` by path ascending (byte-wise `a.path.cmp(b.path)`? Use `std.Ord` `< ` / `std.slice.sort_by`; exact ascending order), sort `bins` by path ascending. Set `stats.file_count = texts.len() + bins.len()`.
8. Copy optimizer stats fields and return `CompileOutput { texts, bins, stats }`.

BSHA archive format `archive_encode(entries, status)`:
- 4 bytes `"BSHA"`; u32 LE `ARCHIVE_VERSION` (1); u32 LE `status`; u32 LE entry count.
- Entries sorted by `path` ascending (lexicographic byte order) inside `archive_encode` (use `sort_by` comparing `a.path.cmp(b.path)` and `.Less` swap; implement own insertion sort if `sort_by` closure ownership is awkward; n is small).
- Each entry: u32 LE `path_len`, path UTF-8 bytes, u32 LE `data_len`, data bytes. No padding, no compression.
- `archive_decode` validates magic/version/bounds and returns entries; any truncation/bad magic/overflow fails `.BadManifest`.

Archive mapping in `ffi_compile`:
- `opts = CompileOpts.unpack(opts_packed)`.
- On success: entries = every TextFile (`path`, `text.clone()` bytes as UTF-8 via `std.bytes.Bytes.from_vec`? Use `let bytes: Vec<u8> = []` push? Simpler `std.bytes.of_str(text)` returns `Vec<u8>` per docs) + BinFile (`path`, `bytes`) ; status 0.
- On `CompileError`: status 1, single entry `path = "error.txt"`, data = UTF-8 bytes of `CompileError.describe(e)` + `"\n"`.
- Size-query copy: `needed = archive.len()`; `n = min(out.len(), needed)`; copy first `n` bytes into `out[0..n]`; return `needed` (u64). Caller sees `needed > out.len()` means retry with bigger buffer. If `out.len() >= needed`, output is complete and return equals bytes written.
- `ffi_compile_glsl`: forces `opts.target = .Glsl`, `emit_luts = opts.emit_luts` (default from unpack), `emit_msl = false`; same archive.
- `ffi_compile_msl`: forces `opts.target = .Msl`, `emit_msl = true`, `emit_luts = false`; archive contains single entry `shaders.metal` (or error.txt).
- `ffi_cache_key`: compute `cache_key_hex(pack_src, CompileOpts.unpack(opts_packed))` (64 bytes ASCII); copy into `out` with same size-query convention; return 64 (required length always 64).

Exports (each `@export` wrapper calls its plain helper; wrappers have no `needs`; `ffi.symbols ["bshader_*"]` covers all):

```blood
@export("bshader_version")
pub fn export_version() -> u64 { version_packed() }          // (ABI_VERSION << 32) | 13 == 0x0000_0001_0000_000d

@export("bshader_compile")
pub fn export_compile(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64 {
    ffi_compile(pack_src, opts_packed, mut out)
}
@export("bshader_compile_glsl")
pub fn export_compile_glsl(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64 { ... }
@export("bshader_compile_msl")
pub fn export_compile_msl(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64 { ... }
@export("bshader_cache_key")
pub fn export_cache_key(pack_src: [u8], opts_packed: u64, mut out: [u8]) -> u64 { ... }
```

Generated header (`--emit-header`) must contain exactly the C11 prototypes:
`uint64_t bshader_version(void);`
`uint64_t bshader_compile(const uint8_t *pack_src_ptr, size_t pack_src_len, uint64_t opts_packed, uint8_t *out_ptr, size_t out_len);`
`uint64_t bshader_compile_glsl(...);` `uint64_t bshader_compile_msl(...);` `uint64_t bshader_cache_key(...);`
plus the `blood_*` runtime hooks. Remember: tests and CLI never call `export_*` or any `@export` function; they call `ffi_compile`, `ffi_cache_key`, `compile_bytes`, etc.

### 10.3 Module 11 — `compiler/cli/main.blood` (owner: Agent 9)

Namespace `bshader_cli`. All core calls qualified `bshader_core.<name>`.

```blood
@derive(Copy)
pub enum Command { Version, Help, Compile, CompileAll, Inspect, BenchCpu }

pub struct CliArgs {
    pub command: Command
    pub path: str
    pub out_dir: str
    pub profile: str
    pub target: bshader_core.Target
    pub json: bool
    pub no_opt: bool
    pub no_luts: bool
    pub no_msl: bool
    pub no_dims: bool
    pub cache_dir: str
    pub iters: u64
}

pub fn version_line() -> str      // "blood-shader 0.1.0 (abi 1, pack 1)"
pub fn usage_text() -> str
pub fn parse_args(args: Vec<str>) -> CliArgs fails { bshader_core.CompileError }
pub fn run_with(args: Vec<str>, mut out: std.bytes.Bytes) -> u8 needs { std.sys.Fs, std.sys.Clock }
pub fn main() -> u8
```

Argument parsing (`args` excludes argv[0], i.e. `std.os.args()`):
- Empty args or first `-h`/`--help`/`help` -> `Command.Help`. `-V`/`--version`/`version` -> `Command.Version`.
- Subcommands: `compile`, `compile-all`, `inspect`, `bench-cpu`. Unknown subcommand fails `.Usage` (offset 0, aux 0).
- Flags may appear before or after the positional path (except after `--` which ends flag parsing):
  - `-o DIR` / `--out DIR` (compile, compile-all; default `"out"` for compile, `"out"` root for compile-all)
  - `--profile NAME` (default `""` = active profile)
  - `--target glsl|msl|both` (default `glsl`; both sets target .Both)
  - `--json` (all commands; machine-readable output)
  - `--no-opt`, `--no-luts`, `--no-msl`, `--no-dims`
  - `--cache-dir DIR` (compile only)
  - `--iters N` (bench-cpu; positive integer; default 50)
- Positional: `compile`, `inspect`, `bench-cpu` require exactly one path; `compile-all` requires exactly one directory; extra positional fails `.Usage`.
- Missing option value or unknown flag fails `.Usage` (offset = index, aux = 0). Non-integer `--iters` or 0 fails `.Usage`.

Exit codes (constants `pub const EXIT_OK: u8 = 0`, `EXIT_COMPILE_ERROR: u8 = 1`, `EXIT_USAGE: u8 = 2`, `EXIT_IO: u8 = 3`):
- `run_with` catches `CompileError` from `parse_args`: writes `error: <usage message>\n` or `error: <location>: <describe>\n` to `out`, returns `EXIT_USAGE` when code `.Usage`, else `EXIT_COMPILE_ERROR`.
- I/O failures return `EXIT_IO` and write `error: io: <kind>\n`.

Command behavior:
- `version`: writes `version_line() + "\n"`.
- `help`: writes `usage_text() + "\n"`.
- `compile <pack.shaderpack.blood>`:
  1. Read source bytes: `std.sys.Fs.read_text(path)` fails `IoError/Malformed` -> EXIT_IO or read raw `std.sys.Fs.read_os`? Text is UTF-8; use `Fs.read_text(path)` (catch `IoError` -> EXIT_IO; `Malformed` -> EXIT_COMPILE_ERROR with `.BadToken`). `let src: str = ...`; pass `src` as `[u8]` auto-borrow to `compile_bytes`.
  2. Build `CompileOpts`: start `CompileOpts.standard()`; set `target` from flag; if `--profile` nonempty resolve index via `parse_pack(src)`? `compile_bytes` takes opts with profile index; do a cheap parse first? Simpler: call `bshader_core.parse_pack(src)` for profile lookup; on error emit error and exit 1. If `--profile` unknown -> error with `.UnknownProfile` exit 1. Apply `no_opt` (optimize=false, fold_pow=false), `no_luts` (emit_luts=false), `no_msl` (emit_msl=false), `no_dims` (dimension_variants=false), target flags: target .Msl sets emit_msl=true/emit_luts=false, .Both sets emit_msl=true/emit_luts=!no_luts.
     To avoid double parse for profile resolution, resolve profile name after parse only when `--profile` is given; acceptable cost. (Alternative helper in CLI: use `parse_pack` once and call optimizer/emitters directly, but keep single pipeline by parsing twice; fine.)
  3. Cache: if `cache_dir` nonempty: compute `key_hex = cache_key_hex(src, opts)`, `path = cache_file_path(cache_dir, cache_key(src, opts))`; if `Fs.exists(path)`: read archive bytes and `archive_decode` -> write files to `out_dir`; stats.cache_hits = 1; print `cache hit <key> <N> files\n` (or JSON with `"cache":"hit"`). On archive decode failure or write error -> EXIT_IO/COMPILE_ERROR as appropriate. On miss: compile via `compile_bytes`, write files to `out_dir`, encode archive from `CompileOutput` (`archive_encode` with entries from texts+bins, status 0), `ensure_dir` for cache parent and `Fs.write_atomic(path, archive_bytes)`, print summary with `cache miss`.
  4. Writing tree `write_output_tree(out_dir, output) needs { std.sys.Fs } fails { std.sys.IoError }`: for each TextFile and BinFile, path `std.path.join(out_dir, rel_path)`; ensure parent directory exists by walking parent chain from `std.path.parent(full_path)` upward: recursive/iterative `ensure_dir(path)`: if path empty or "/" or "." return; if `Fs.exists(path)` return; ensure parent then `Fs.create_dir(path)` catching `.Exists` (treat as ok); write TextFile via `Fs.write(full, text_bytes)` (`std.bytes.of_str(text)`) and BinFile via `Fs.write(full, bytes)` (`Fs.write` takes `Vec<u8>`; pass move/clone). Ensure `out_dir` itself exists first. Return bytes/files count.
     MemFs/SystemFs note: `Fs.exists` works; `Fs.write` replaces existing file.
  5. Output on stdout (`out` Bytes):
     - Text: `compiled <pack-name> <file_count> files (<glsl_bytes>+<msl_bytes>+<lut_bytes> bytes), alu <before>-><after> (%d%%), tex <tex>, branch <branch>, key <key_hex>\n` (when no cache, `key -` or omit key? Always compute key hex cheaply and print it; deterministic).
     - `--json`: one JSON object line with fields `ok, pack, files, glsl_bytes, msl_bytes, lut_bytes, alu_before, alu_after, tex_cost, branch_cost, const_folds, algebraic, dead_branches, dead_stmts, pow_folds, invsqrt_folds, key, cache`. Build with `std.json.Writer` or manual escaping (pack names are identifiers; key hex safe).
- `compile-all <dir>`:
  - List `std.sys.Fs.list(dir)` (sorted by name already); for each entry whose name does not start with `.`, test `std.path.join(dir, entry.name)` and `std.path.join(that, "shaderpack.blood")`; compile each existing pack into `std.path.join(out_dir, entry.name)` (using same options, no cache). Print one summary line per pack plus final `compiled <ok>/<total> packs\n`; exit 0 if all ok, else EXIT_COMPILE_ERROR but continue remaining packs. If `dir` missing/unreadable -> EXIT_IO.
  - Also accept `<dir>` that directly contains `shaderpack.blood`? Normative: if `<dir>/shaderpack.blood` exists, compile just that pack into `out_dir`. Otherwise treat subdirs as above.
- `inspect <pack>`: read + `parse_pack(src)`; on error print error exit 1. Optimize with `standard()` to compute cost; print:
  - Text: `pack <name> <version> namespace <ns>\n`, `hooks <n> (shadow <n> gbuffers_basic <n> ... composite <n> final <n>)\n`, `configs <n> profiles <n> active <name>\n`, `exprs <raw> <optimized> stmts <raw> <optimized>\n`, `alu <before>-><after> tex <n> branch <n> folds <const> algebraic <n> dead <branches>/<stmts> pow <n> invsqrt <n>\n`, one line per hook: `hook <stage> <dim> <name> params=<n> alu=<n> tex=<n> branch=<n>\n`, and `tod noon zenith=#... horizon=#... fog=#...\n`.
  - `--json`: object `{ok, pack, version, namespace, hooks, configs, profiles, active, exprs_before, exprs_after, stmts_before, stmts_after, alu_before, alu_after, tex_cost, branch_cost, const_folds, algebraic, dead_branches, dead_stmts, pow_folds, invsqrt_folds}`.
- `bench-cpu <pack>`: read + parse once to validate (exit on error). Run `iters` iterations with `CompileOpts.standard()` (or `--no-opt` unoptimized) calling `compile_bytes(src, opts)`; measure each iteration with `std.sys.Clock.now()` (nanoseconds) or `std.time.Timer.start()` + `elapsed_ns()`; track min/mean/max ns (u64 total, sum with saturating? use u64; iters small). Print text: `bench-cpu <pack> iters=<n> min_us=<a> mean_us=<b> max_us=<c> files=<f> bytes=<b>\n`, or JSON `{ok, pack, iters, min_ns, mean_ns, max_ns, files, bytes}`.
- `main()`: 
  ```blood
  pub fn main() -> u8 {
      provide { std.sys.SystemStdio, std.sys.SystemFs, std.sys.SystemEnv, std.sys.SystemClock } {
          let args = std.os.args()
          let out: std.bytes.Bytes = std.bytes.Bytes.with_capacity(1024)
          let code = run_with(args, mut out)
          try {
              std.sys.Stdio.write_out(out.view_of())?
              code
          } catch { std.sys.IoError { .. } => 3 }
      }
  }
  ```
  (If `out.view_of()`/write_out signature needs `Bytes` auto-borrow `[u8]`, use `std.sys.Stdio.write_out(out.view_of())` or `out`; verify with `blood check`.)

### 10.4 Module 12 — tests (owner: Agent 10)

Two sibling test files:
- `compiler/core/tests.blood`: tests for modules 1–10 in `namespace bshader_core`.
- `compiler/cli/tests.blood`: tests for module 11 in `namespace bshader_cli`.

Shared fixture in each test file: a deterministic `fn sample_pack() -> str` returning at least a `pack "fixture" { ... }` with 5 `tod` blocks, `dimension nether`/`end`, 2 `config` entries, 2 `profile` entries, and 3 `@hook` functions (e.g. `@hook gbuffers_terrain fn warm(inout vec4 color, in vec2 uv, in float time) { float l = luminance(color.rgb); color.rgb = mix(vec3(l), color.rgb, 1.08); }`, `@hook composite nether fn nether_tint(inout vec4 color, in vec2 uv) { color.rgb = color.rgb * vec3(1.0, 0.72, 0.62); }`, `@hook final fn grade(inout vec4 color, in vec2 uv, in float time) { color.rgb = pow(color.rgb, vec3(0.4545)); }`). Also an invalid source helper.

Required tests (minimum; one assert per fact):
1. **types**: defaults of tod/dim/profile; `parse_hex_color("#FFD7A8")` components; reject `#GG0000`; `Rgb.hex` roundtrip; `pack_swizzle`/`swizzle_lane`; `CompileOpts.pack/unpack` roundtrip for several opts; `resolve_profile_index`; `is_builtin_call`/`is_builtin_uniform` spot checks.
2. **lexer**: token kinds/spans for a small snippet; newline tokens; comments skipped; string escapes (`"a\n\"b"`); unterminated string -> failed with `.UnterminatedString`; unknown char -> `.BadToken`; `line_col` offsets; `token_eq`.
3. **parser**: `parse_pack(sample_pack())` succeeds; pack name/version; 5 tod palettes non-default check (noon zenith hex); nether dimension density; configs count/kinds/defaults; profiles count and active; hooks count/stages/dim; AST for the `warm` hook: root Block of 2 stmts, Decl, Assign with Binary, Call to `luminance`, Construct `vec3`, Call `mix`; parenthesized precedence; `for` loop parses; `let` infers type; errors: missing pack -> `.UnexpectedEof`/`.UnexpectedToken`; unknown top key -> `.UnknownTopKey`; unknown hook stage -> `.BadHookStage`; bad hook param -> `.BadHookParam`; undeclared var -> `.UndeclaredVar`; unsupported call -> `.UnsupportedCall`; wrong arity -> `.Arity`; duplicate hook -> `.DuplicateName`; color error -> `.BadColor` with line/col filled.
4. **optimizer**: fixture hook with config names: `exposure`, `bloom_intensity` substituted (using profile values); constant folding `1.0 + 2.0 * 3.0` -> 7.0; `pow(2.0, 3.0)` -> 8.0; `pow(x, 2.0)` -> `x*x` and `x` evaluated subtree cloned (two distinct ExprIds); `pow(x, 0.5)` -> `sqrt(x)`; `inversesqrt(4.0)` -> 0.5; `x + 0.0` -> x; `x * 0.0` -> 0.0; `min(x,x)` -> x; `!(a < b)` -> `a >= b`; dead branch `if (true) { return; } else { return; }` keeps then; `if (false) { x = 1.0; }` becomes Noop; statement after `return;` becomes Noop; unused pure decl removed; stats counters equal expected; cost estimator: literal=0, `a+b`=1, `a/b`=2, `pow`=4, `texture` tex=1 alu=0, `if` branch=4, total formula; optimize reduces `alu_cost_after <= alu_cost_before`; unoptimized opts preserve counts.
5. **png**: vectors §7; 2×2 image: signature, IHDR bytes (width/height/bitdepth/colortype), IDAT starts `0x78 0x01`, stored block final byte 0x01, Adler trailer matches, IEND; deterministic same bytes twice; 256×256 image raw length 262400 -> 5 stored blocks with correct LEN/NLEN and final flag; validate_image rejects mismatched len.
6. **lut_gen**: dimensions and pixel lengths; all bytes alpha in range; LUT determinism; sky LUT noon zenith pixel (row 0) vs horizon row differs; water LUT alpha increases with depth (x larger -> A nondecreasing at row 7); cloud LUT has variance (min < max over R); tonemap LUT monotonic nondecreasing per row and 0 at input 0; `eval_frame_uniforms` at tod 0.25 gives noon zenith, dimension 1 gives nether fog (#8A1F10 sRGB components), dimension 2 gives end fog, sun elevation ≈ 1 at noon and 0 at sunrise/sunset (within 1e-4), rain blend moves fog toward rain palette; `encode_luts` 4 BinFiles sorted paths and each starts PNG signature.
7. **emit_glsl**: file count 49 (defaults); exact required paths present; every `.vsh/.fsh` starts `#version 410 core\n`; every `.fsh` contains `layout(location = 0) out vec4 fragColor;`; no `#include`; no unresolved `{{`; `shaders.properties` contains `texture.skyLut=shaders/luts/sky_lut.png`, `profile.`, `uniform.float.bshaderExposure=`; `world-1/` and `world1/` contain the 8 override files each with Nether/End palette hex/float markers; `standalone_final.fsh` present at root and both world folders; hook helper `void bshader_hook_warm(` present in `gbuffers_terrain.fsh` and call present; `bshader_hook_nether_tint` present in `world-1/composite.fsh` (and not root composite.fsh); `bshader_hook_grade` in `final.fsh` and `standalone_final.fsh`; config literal folded (no `bshaderExposure` inside hook helper body); `opts.dimension_variants = false` yields 33 files (49 - 16); deterministic equal outputs twice; `emit_glsl` fails `.TooLarge` when `max_output_bytes = 100`.
8. **emit_msl**: source starts `#include <metal_stdlib>` and `using namespace metal;`; contains `struct BShaderFrame`, exact 10 `bshader_*_fragment` functions, `bshader_fullscreen_vertex`, `bshader_hook_warm`, `bshader_hook_grade`, `rsqrt(` when hook uses `inversesqrt`, and no `vec3`/ `vec4` tokens inside struct BShaderFrame; deterministic; `MSL_PATH == "shaders.metal"`.
9. **cache**: empty and `"abc"` BLAKE3 hex vectors; `cache_key_hex` length 64 and all lowercase hex; deterministic; changes on source edit; changes on target/optimize/fold_pow/profile bit change; `key_material` starts with domain bytes + NUL and length equals 17 + 16 + source len + 8; `cache_file_path` equals `<root>/<first2>/<hex>.bsha`.
10. **ffi**: `version_packed() == 0x0000_0001_0000_000d`; opts pack/unpack; archive encode/decode roundtrip with 2 entries unsorted input -> sorted output, magic/status/count; archive decode rejects bad magic; `compile_to_archive(sample_pack(), standard())` returns archive decode with files including `shaders/shaders.properties`, 4 LUT PNGs, and `shaders/standalone_final.fsh`, and entry data for PNG starts PNG signature; broken source returns archive status 1 with single `error.txt`; `ffi_compile` size-query: call with empty `out` returns needed > 0, call with buffer of needed size returns same needed and writes valid archive (decode succeeds), call with smaller buffer returns needed and copies prefix matching first bytes of full archive; `ffi_cache_key` requires 64, writes 64 lowercase hex chars; `ffi_compile_msl` archive has single `shaders.metal`.
11. **CLI tests** (`compiler/cli/tests.blood`): `parse_args` defaults, flags before/after path, `--target both`, `--iters 3`, unknown flag -> `.Usage`, missing path -> `.Usage`; version output equals `version_line() + "\n"` and exit 0; help contains subcommands; `inspect` on fixture in MemFs: write fixture via `Fs.write("/pack/shaderpack.blood", ...)`, provide `{ std.sys.MemFs, std.sys.Clock.Fixed }` (or `.Clock.Test`), call `run_with(`["inspect", "/pack/shaderpack.blood"], mut out)`, expect exit 0 and output contains `pack fixture`, `hooks 3`, `configs 2`, `profiles 2`; `compile` into MemFs `/out` writes `/out/shaders/shaders.properties`, `/out/shaders/luts/sky_lut.png`, `/out/shaders/world-1/final.fsh`, exit 0; `compile --target both` writes `/out/shaders.metal`; `compile --json` output parses/has `"ok":true` or fields; invalid source file -> exit 1 with `error:`; missing file -> exit 3 (Io); `compile-all` with two pack dirs in MemFs writes both out trees and summary; `bench-cpu --iters 2` exits 0 and prints `min_us=`; `--cache-dir /cache` second run prints `cache hit`.
12. **Integration**: `compile_bytes(sample_pack(), CompileOpts.standard())` returns `texts.len() == 49`, `bins.len() == 4`, stats counts > 0, `stats.file_count == 53`; with `target = .Both`, `emit_msl = true`, texts include `shaders.metal` and count 50.

Test environment rules: tests in core package are pure (no host services needed; `caps: []`). Use no host layers there. CLI tests use `provide { std.sys.MemFs, std.sys.Clock.Fixed }` inside test blocks (root tests may provide layers). Do not use `/tmp` literals; use virtual paths in MemFs. Tests must be deterministic and not depend on wall clock. Use `assert` one fact per line.

---

## 11. Parallel builder assignments

| Agent | Files owned | Depends on | Deliverable gate |
|---|---|---|---|
| 1 | `core/types.blood`, `core/lexer.blood` | manifests | `check` clean; types/lexer tests pass |
| 2 | `core/parser.blood` | Agent 1 API | parser tests pass; `sample_pack` parses |
| 3 | `core/optimizer.blood` | Agents 1–2 API | optimizer tests pass; cost formula matches |
| 4 | `core/png.blood` | Agent 1 (PngImage in png.blood) | png vector tests pass |
| 5 | `core/lut_gen.blood` | Agents 1,4 | LUT dims/determinism/eval tests pass |
| 6 | `core/emit_glsl.blood` | Agents 1,3,5 | GLSL tests pass; `gl_validate` compiles all pairs |
| 7 | `core/emit_msl.blood` | Agents 1,3 | MSL tests pass; optional `xcrun metal` compiles |
| 8 | `core/cache.blood`, `core/ffi.blood` | Agents 1–7 API | cache/ffi/archive tests pass; cdylib builds with 5 `bshader_*` exports |
| 9 | `cli/main.blood` (+ `cli/package.blood` check) | Agent 8, Agent 1 | CLI binary builds; CLI tests pass; smoke commands work |
| 10 | `core/tests.blood`, `cli/tests.blood` | all APIs | full `blood test bshader_core` and `bshader_cli` pass; real GL validation loop passes |

Interfaces are frozen by this document: do not rename public fields or functions. If an implementation needs an extra helper, mark it `priv` (file-local) unless listed above. Agents 1 and 8 own the manifest hardening; all other agents must not edit `package.blood` or `workspace.blood`.

## 12. Acceptance checklist

1. `cd compiler && blood --db "$DB" check` -> `ok: check`.
2. `blood --db "$DB" test bshader_core` -> all pass, 0 refused.
3. `blood --db "$DB" test bshader_cli` -> all pass, 0 refused.
4. `blood --db "$DB" build bshader_cli.main -o build/blood-shader` succeeds; `./build/blood-shader version` prints `blood-shader 0.1.0 (abi 1, pack 1)`.
5. `(cd core && blood --db "$DB" build bshader_core --cdylib -o ../build/libblood_shader.dylib --emit-header ../build/blood_shader.h)` succeeds; `nm -gU build/libblood_shader.dylib` lists `_bshader_version`, `_bshader_compile`, `_bshader_compile_glsl`, `_bshader_compile_msl`, `_bshader_cache_key`; header matches §10.2 prototypes.
6. `./build/blood-shader compile <fixture>/shaderpack.blood -o build/out --target both` exits 0 and writes 49 GLSL/text files + 4 PNG LUTs + `shaders.metal` (54 files).
7. Every `gl_validate --compile` loop in §1.2 prints `OK` for all 15 pairs plus 3 standalone final shaders.
8. Output is deterministic: compile twice, `diff -r` of both trees is empty (or compare bytes in tests).
9. `grep -rn 'std.Unsafe\|from_raw\|extern service' compiler/core compiler/cli` returns nothing.
10. No file outside `docs/specs/compiler-architecture.md` (this spec) was written by the spec author; builder agents write only under `compiler/` and never touch PrismLauncher.
