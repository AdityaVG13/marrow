# 07 — Shader AST, interpreter, and emission patterns (Blood 0.0.13)

Source studied: `docs/ref/pkg_shader/{shader,wgsl,value,schema,color,controls,interp}.blood`, plus Blood 0.0.13 stdlib signatures in the sealed std-store.

## 1. Error model: `Error` + `fails { Error }`

The front end uses one small, owned error value and typed failure rows everywhere. No exceptions, no panics, no sentinel return values.

```blood
@derive(Eq, Show)
pub struct Error { msg: str, line: u64 }

pub fn serr(move msg: str, line: u64) -> Error { Error { msg, line } }

pub fn Error.text(e: Error) -> str {
    if e.line > 0 { "line ${e.line}: ${e.msg}" } else { e.msg.clone() }
}
```

Idioms used throughout:

- Declare fallible functions with `fails { Error }`:
  `pub fn lex(s: str) -> Vec<Tok> fails { Error }`.
- Propagate with postfix `?`:
  `let p = index_module(source)?`.
- Refuse a case with `fail serr("message", line)`. The argument can be a clone, a `move`d string, or an interpolated string:
  `fail serr("WGSL exceeds 64 KiB", 0)`.
- Catch and remap a failure with `try { ... } catch { e => fail ... }`:
  ```blood
  let prog: Prog = try { parse(assemble(source))? } catch { e => fail rebase(e, head_lines, line_count(source)) }
  ```
- Fall back between loaders with a catch-all arm:
  ```blood
  pub fn load_module(id: str, source: str) -> Shader fails { Error } {
      try { load_source(id, source)? } catch { _ => gpu_source(id, source)? }
  }
  ```
- Unwrap `Option` with `??`: `let x = std.num.parse_f64(s.trim()) ?? return .None`; unwrap a known `Option` with `let .Some(v) = opt else { ... }` or test with `if opt is .Some(x)`.
- Line numbers are 1-based `u64` inside the front end; `0` means "no line". `Tok.line` is 1-based, while AST nodes narrow to `u32`.
- `rebase(e, head, body)` maps errors from the assembled host+prelude+source module back to the user's source: `0` stays `0`, lines in `(head, head + body + 1]` subtract `head`, and errors in the prelude/entry become `"(prelude/entry line N) msg"` with line `0`.
- Error fields are private to the package; callers use `Error.text`.

## 2. Arena AST: `Vec<Node>` + `u32` IDs

`wgsl.blood` stores one parsed shader in a flat `Prog` arena. Nodes are plain `@derive(Copy)` structs; links are `u32` indices. There are no per-node heap allocations, no recursive pointer trees, no `unsafe`, no FFI.

```blood
pub const NONE: u32 = 0xffffffff

@derive(Copy)
pub struct Ex { op: u8, ty: u8, n: u32, a: u32, b: u32, c: u32, lit: V, line: u32 }

@derive(Copy)
pub struct St { op: u8, ty: u8, n: u32, a: u32, b: u32, c: u32, line: u32 }

pub struct Func { name: str, arity: u32, ptys: Vec<u8>, ret: u8, slots: u32, body: u32 }
pub struct GConst { name: str, ty: u8, expr: u32 }
pub struct Field { name: str, ty: u8, line: u64 }

pub struct Prog {
    exprs: Vec<Ex>
    args: Vec<u32>
    stmts: Vec<St>
    list: Vec<u32>
    funcs: Vec<Func>
    consts: Vec<GConst>
    const_vals: Vec<V>
    params_line: u64 = 0
    frame_line: u64 = 0
    fields: Vec<Field>
    entry: u32
}
```

Allocation helpers make arena building terse:

```blood
fn Parser.push_ex(mut p: Parser, e: Ex) -> u32 {
    p.prog.exprs.push(e)
    (p.prog.exprs.len() - 1).to_u32()
}

fn Parser.push_st(mut p: Parser, s: St) -> u32 {
    p.prog.stmts.push(s)
    (p.prog.stmts.len() - 1).to_u32()
}

fn ex(op: u8, a: u32, b: u32, c: u32, line: u64) -> Ex {
    Ex { op, ty: 0, n: 0, a, b, c, lit: vzero(), line: line.to_u32() }
}
fn st(op: u8, a: u32, b: u32, c: u32, line: u64) -> St {
    St { op, ty: 0, n: 0, a, b, c, line: line.to_u32() }
}
```

### Arena conventions

- **Sentinel**: `NONE = 0xffffffff` (`u32`) marks absent child/block/condition/return expression.
- **Variable-length child runs** live in side arenas:
  - Call/builtin/constructor arguments: start `a` and count `n` index `Prog.args[a .. a+n]`.
  - Block statements: start `a` and count `n` index `Prog.list[a .. a+n]`.
  - `push_args(ids)` appends the vector and returns the start index; `block_of(items, line)` appends the block's statement IDs and returns the block `St` ID.
- **Overloaded fields by opcode** keep nodes 24 bytes or less:
  - `Ex`: `a`/`b`/`c` are child IDs or operator/function/builtin codes depending on `op`; `E_SWZ` packs the lane mask in `b` and lane count in `n`; `E_CTOR`/`E_BITCAST` put target type code in `ty`.
  - `St`: `S_STORE` uses slot `a`, expression `b`, coercion type `ty`; `S_ASSIGN` uses slot `a`, expression `b`, lane mask `c`, lane count `n`, and compound-op code `ty` (`ASSIGN_PLAIN = 255` for plain `=`); `S_IF` is cond/then/else; `S_LOOP` is cond/body/continuing; `S_RETURN` has expr `a` or `NONE`; `S_BLOCK` uses `list[a..a+n]`.
- **Opcode constants are `u8`** for expressions/statements and `u32` for binary operators:
  - `E_LIT, E_LOCAL, E_CONST, E_FRAME, E_PARAM, E_SWZ, E_BIN, E_NEG, E_NOT, E_BNOT, E_AND, E_OR, E_CALL, E_BUILTIN, E_CTOR, E_BITCAST` (0..15).
  - `S_STORE, S_ASSIGN, S_IF, S_LOOP, S_BREAK, S_CONTINUE, S_RETURN, S_EXPR, S_BLOCK` (0..8).
- **Type codes are packed bytes**: `ty_of(k, n) = k * 8 + n`; `ty_k(t) = t / 8`; `ty_n(t) = t % 8`.
  - Kinds: `K_F=0, K_I=1, K_U=2, K_B=3, K_A=4, K_AF=5` (float, int, uint, bool, AbstractInt, AbstractFloat).
  - `0` means "none"/infer; `TY_ABSTRACT = 254` keeps an untyped `const` initializer abstract.
  - `vec2`/`vec3`/`vec4` temporarily encode kind `7`; `parse_type` completes the kind from `<T>`.
- **Forward references are resolved in a pre-pass**: `index_module` lexes, checks balanced delimiters/nesting (64 max), and collects top-level `fn` names. `parse` creates one placeholder `Func` per name, so functions may call functions declared later. Duplicate functions are rejected during indexing.
- **Names resolve while parsing**:
  - Lexical scope is `scope: Vec<Bind>` where `Bind { name, slot, mutable }`. `marks: Vec<u64>` stores `scope.len()` at block entry; `close_scope` truncates.
  - `slots: u32` numbers every declared local/parameter in a function; only `var` sets `mutable = true`. Assigning a `let`/`const`/parameter is rejected with `cannot assign to ... (only var is mutable)`.
  - `frame.<field>` resolves through `FRAME_FIELDS` to an `E_FRAME` index; `params.<field>` resolves through `field_index` to an `E_PARAM` index.
  - Calls resolve to `E_CALL` with function index in `b`, else `E_BUILTIN` with builtin code in `b`; `builtin_code(name)` linearly scans `BUILTIN_NAMES`.
- **Parser shape**:
  - Recursive-descent parser over `Vec<Tok>` with `depth` guard of 64 via `p.enter()` / `p.depth -= 1`.
  - `peek()`, `peek_at(k)`, `is(s)`, `accept(s)`, `expect(s)`, `ident()`; `text(t)` is `src[t.a..t.b].clone()`.
  - Precedence climbing for binary operators over three const parallel arrays `BINOP_TEXT`, `BINOP_CODE`, `BINOP_PREC`; logical `||`/`&&` use `OP_LOR=100`/`OP_LAND=101` and become short-circuit `E_OR`/`E_AND`; others become `E_BIN` with opcode in `c`. Right operand parses with `prec + 1` (left-associative).
  - `for (init; cond; update) body` desugars to a `S_BLOCK` containing optional init statement plus one `S_LOOP(cond, body, update)`. `while` is `S_LOOP(cond, body, NONE)`; `loop` is `S_LOOP(NONE, body, NONE)`.
  - ```blood
    pub fn parse(src: str) -> Prog fails { Error } {
        let p = index_module(src)?
        ...
        if p.prog.entry == NONE { fail serr("no `fn shade(uv: vec2f, px: vec2f) -> vec4f`", 0) }
        ...
        p.prog
    }
    ```

## 3. Copy value model and Copy enums

Small data stays by value; heap strings stay owned in structs.

### `@derive(Copy, Eq)` enums

```blood
@derive(Eq, Show, Copy)
pub enum Runs { Anywhere, GpuOnly }

@derive(Copy, Eq)
enum Flow { Next, Break, Continue, Return }

@derive(Copy, Eq)
enum LoopLimit { PerLoopFault, SharedBreak }

@derive(Eq, Show, Copy)
pub enum Control { Knob, Int, Color, Point, Vec, Choice, Toggle, Angle, Seed, Monitor, Hidden }
```

- `Eq` lets code compare with `==`/`!=` (`if fl != Flow.Next`); `Copy` lets enums be passed, returned, and stored in structs without moves.
- `Show` is only needed where formatted/debug output is wanted; `Error` derives `Eq, Show` but not `Copy` because it owns `str`.
- Variants are accessed as `.Knob`, `.GpuOnly`, etc.; type is often inferred. Exhaustive `match` maps variants to text or logic:
  ```blood
  match c {
      .Knob => "knob",
      .Color => "color",
      ...
  }
  ```
- `is` tests a variant directly: `if sh.runs is .GpuOnly`, `if p.control is .Color`, `if control_item(nm) is .Some(c)`.

### Other compact derives

- `@derive(Copy)` on AST nodes, tokens, `V`, `Bounds`, `Stated`. Copy structs can be updated through local copies:
  `let v: V = ...; v.set_f(i, x)`.
- Methods are free functions whose name is `Type.method` and whose receiver is the first parameter:
  `pub fn V.f(v: V, i: u8) -> f32`, `pub fn Schema.find(s: Schema, name: str) -> Option<u64>`, `pub fn Shader.render_cpu(...)`.
  Tiny helpers use `@inline`.
- `V` is a 4-lane tagged union-by-constants value: `k: u8`, `n: u8`, `f0..f3: f32`, `u0..u3: u32`, `ai: i64`, `af: f64`.
  - Scalars store lane 0; `V.f(v, i)` and `V.u(v, i)` force `j = 0` when `v.n == 1` so lane indexing works for scalar splats.
  - `V.widen(v, n)` splats a scalar and truncates a vector; `V.to_kind(v, k)` converts lane by lane with WGSL saturating float-to-int rules; `V.as_f64` keeps abstract precision.
  - `K_A`/`K_AF` abstract values unify with concrete operands in `unify_k` and materialize on store/pass (`materialize`, `coerce`).

## 4. Byte scanning of `str`

Blood `str` is a byte-indexed string value; the compiler uses raw byte scans and slices instead of regex or decoding UTF-8.

### Lexer (`wgsl.blood`)

- `s.byte(i) -> u8`, `s.len() -> u64`, slices `s[a..b]` are `str` views; call `.clone()` to own a slice.
- `Tok` stores source spans `a`/`b` ("source span + line; numbers carry value") instead of copying identifier text:
  ```blood
  @derive(Copy)
  pub struct Tok { kind: u8, a: u64, b: u64, line: u64, fv: f64, iv: u64, ik: u8 }
  ```
- Token kinds: `T_IDENT=0, T_FLOAT=1, T_INT=2, T_PUNCT=3, T_EOF=4`, private `T_HEX_FLOAT=5`. The stream always ends with one `T_EOF` at `a = b = n`.
- Main loop:
  - `let c: u8 = s.byte(i)`; increment `line` on `'\n'`; skip space, tab, CR.
  - Line comments: consume until newline. Block comments: track nesting `depth`, update line count on newlines, fail `"unterminated block comment"`.
  - ASCII/non-ASCII identifier bytes: `is_alpha(c)` is `a-z || A-Z || '_'`, `is_digit(c)` is `0-9`; bytes `>= 128` are accepted as identifier bytes and scanned byte-by-byte with no Unicode decode.
  - Punctuators: `punct_len` checks longest first against `PUNCT3` (2 entries) and `PUNCT2` (19 entries), guarding bounds and ASCII (`s.byte(i + 1) < 128`) before slicing; `in_table(s, table) -> bool` linearly compares slices.
  - Numbers: `lex_number(s, mut at, line)` handles hex `0x` with integer/float forms, decimal integers/floats with `.`/exponent/`f`, suffixes `u`/`i`, overflow checks via `int_literal_fits(k, v, line)`.
- Bits of style:
  ```blood
  if is_alpha(c) || c >= 128 {
      let a: u64 = i
      while i < n && (is_alpha(s.byte(i)) || is_digit(s.byte(i)) || s.byte(i) >= 128) { i += 1 }
      out.push(Tok { kind: T_IDENT, a, b: i, line, fv: 0.0, iv: 0, ik: K_A })
      continue
  }
  ```

### Annotation text scanning (`schema.blood`)

- `items_of(s)`: scans annotation names with `is_name_byte(c) = is_alpha(c) || is_digit(c) || c == '-'`; if followed by `(`, tracks `depth` and `quote` to find the matching `)`, recording `Item { name, args, has_args }`.
- `split_args(s)`: splits top-level commas only, tracking parentheses depth and double-quote state, then calls `.trim()` and `unquote`.
- `derive_schema` is line-oriented only for annotations: `src.split("\n")`, `.trim()`, `starts_with("//")`; collects comment lines directly above each param and the trailing `//` comment on the field's line. A trailing comment is attached only to the last field sharing that line:
  `if fi + 1 == prog.fields.len() || prog.fields[fi + 1].line != field.line`.
- `Parser.skip_attrs` / `parse_struct` / `parse_fn` also scan raw `str` by byte/span without decoding identifiers into maps.

### Number formatting scan (`schema.blood`)

- `fnum(x: f64) -> str`: non-finite -> `"0"`; exact integers in range -> `s.push_i64(x.to_i64())`; very large -> `s.push_f64_shortest_compact(x)`; otherwise rounds to six fractional digits with `std.f64.round`, splits integer/fraction with integer arithmetic, formats fraction padded by adding `1000000` and slicing `[1..7]`, then trims trailing `'0'` bytes from the end using `frac.byte(end - 1)`.
- `num(s)` bounds inputs to `[-1.0e12, 1.0e12]`, which rejects NaN/infinities.

## 5. Constant evaluation and interpreter

### Constant evaluation (`eval_consts`)

```blood
pub fn eval_consts(mut p: Prog) fails { Error } {
    let vm: Vm = Vm.new([], [], LoopLimit.PerLoopFault)
    p.const_vals.clear()
    for i in 0..p.consts.len() {
        let v: V = eval(p, mut vm, p.consts[i].expr)
        let stored: V = if p.consts[i].ty == 0 { v } else { coerce(v, p.consts[i].ty) }
        p.const_vals.push(stored)
        if vm.fault.len() > 0 { fail serr("const ${p.consts[i].name}: ${vm.fault}", vm.fault_line) }
    }
}
```

- Module-scope `const NAME [: T] = expr;` is parsed into `GConst { name, ty, expr }`; the expression node stays in the `exprs` arena and the name is added to `const_names`, so later constants and functions can reference it as `E_CONST(ci)`.
- Evaluation order is declaration order; each constant sees prior `const_vals` only.
- An explicit type coerces with `coerce(v, ty)`; untyped `const` (`ty == 0`) keeps abstract kind (`K_A`/`K_AF`) so precision survives into use sites. Local untyped `const` uses `TY_ABSTRACT = 254` as the `S_STORE` coercion target, and `coerce` returns it unchanged.
- A fresh `Vm` with empty frame/params and `LoopLimit.PerLoopFault` is used; in constant context, `E_PARAM`/`E_FRAME` out of range fault with `"value unavailable in a constant expression"` and index `0` is safe because the frame/param vectors are empty.
- The first fault wins (`Vm.fault_at` only records when `vm.fault.len() == 0`) and is turned into `Error` with the fault's line.
- `load_source` runs `parse(assemble(source))`, then `eval_consts(mut prog)`, each wrapped with `rebase` to map assembled lines back to user source.

### Interpreter shape (`interp.blood`)

- `Vm` state: `stack: Vec<V>`, `base: u64`, `ret: V`, `frame: Vec<V>`, `params: Vec<V>`, `fault: str`, `fault_line: u64`, `steps: u64`, `loop_iters: u64`, `loop_limit: LoopLimit`, `depth: u64 = 0`.
- `Vm.enter(mut vm, line)` guards every `eval`/`exec` entry:
  - stops if a fault already exists;
  - `depth >= 96` -> `"evaluation nesting limit exceeded"`;
  - `steps >= 65536` -> `"shader instruction budget exceeded"`;
  - otherwise increments `steps` and `depth`.
- `eval(p: Prog, mut vm: Vm, id: u32) -> V` is a dispatch chain over `p.exprs[idx].op`; it decrements `vm.depth` before returning. Constructors and builtins evaluate argument IDs from `p.args`; short-circuit `E_AND`/`E_OR` evaluate the RHS only if needed.
- `exec(p: Prog, mut vm: Vm, id: u32) -> Flow` dispatches over `p.stmts[idx].op`; `S_BLOCK` loops over `p.list[a..a+n]` and stops on any non-`Flow.Next`; `S_LOOP` checks `cond`, bounds iterations, executes body, handles `Break`/`Return`, runs `cont` if present. Loop budget is one of:
  - `.SharedBreak`: stop when `vm.loop_iters >= GPU_LOOP_BUDGET` (256), matching the GPU guard; increment `loop_iters` per iteration;
  - `.PerLoopFault`: per-loop counter `iters > MAX_LOOP` (256) faults at the loop line.
- Function calls: `call` checks arity, rejects entry-point bodies, caps stack at 4096 slots, evaluates arguments, coerces each to `f.ptys[j]`, pushes them plus zeroed remaining slots to `f.slots`, saves/restores `vm.base`, sets `vm.ret`, executes body `f.body`, coerces return value to `f.ret`, then truncates stack to `new_base`.
- Pixel execution: `shade_px` resets `steps`, `loop_iters`, clears `stack`, pushes `uv`, `px`, zero-fills up to `f.slots`, runs entry `shade`, and returns `vm.ret`. `render_prog` walks `y in 0..h`, `x in 0..w`, builds pixel centres `x + 0.5`, `y + 0.5`, calls `shade`, maps RGBA lanes through `q8` (clamp to 0..1, `floor(c * 255 + 0.5).to_u8()`), and checks `vm.fault` per pixel.
- Integer arithmetic uses explicit helpers for WGSL semantics: `wrapping_add/sub/mul` for overflow, `y & 31` shift masks, `(sgn_i(x) >> ...)` for signed shifts, `int_bin`, `int_cmp`, `round_even` (round-half-to-even), `f32_neg`/`f64_neg` via bit XOR. Builtins have fixed arity table and implementation in one `builtin(mut vm, code, n, x0, y0, z0, line)` function.

## 6. Color hex and OKLCH parsing (`color.blood`)

`color_bits(s: str) -> Option<u32>` returns packed `0xRRGGBBAA`:

```blood
pub fn color_bits(s: str) -> Option<u32> {
    let t: str = s.trim().lower()
    if t.starts_with("#") { return hex_bits(t) }
    if t.starts_with("oklch(") && t.ends_with(")") { return oklch_bits(t[6..t.len() - 1].clone()) }
    .None
}
```

Hex parsing details:

- Accepts `#rgb`, `#rgba`, `#rrggbb`, `#rrggbbaa` (lengths 3, 4, 6, 8 after `#`).
- Reads each byte with `std.enc.hex_nibble(t.byte(i)) -> Option<u8>`; uses `let .Some(d) = ... else { return .None }`.
- Short form (n <= 4) expands each nibble with `digits[ci] * 17` (0x0 -> 0, 0xF -> 255); long form pairs `digits[ci * 2] * 16 + digits[ci * 2 + 1]`.
- Iterates `for ci in 0..4u64`, filling missing channels with `255` (alpha defaults to opaque), shifts left 8, ORs channel: final layout RGBA big-endian.
- `hex_of(bits: u32) -> str` goes the other way: extracts four bytes into `[u8; 4]`, starts `"#"`, calls `std.enc.push_hex(mut s, bytes, if bits & 255 == 255 { 3 } else { 4 })` to drop an opaque alpha byte.
- Schema conversion: `value_of` treats each byte as `((bits >> shift) & 255).to_f32() / 255.0` and packs via `vf(n, r, g, b, a)` (n = field lanes 3 or 4).
- `oklch(L C H [/ A])`: `body.replace("/", " / ").replace(",", " ").split(" ")`, skipping empty tokens; allows 3 parts or `[L, C, H, "/", A]`; `css_num` supports `%` scaling and `deg` suffix, checks `std.f64.is_finite`; converts OKLCH -> Oklab -> cube -> linear sRGB -> gamma encoding via `gamma8` (piecewise sRGB transfer function, clamp and round `s * 255`); alpha clamps to 0..1 and rounds.

Related control-value parsing in `schema.blood`:

- `value_of` trims, rejects `var(...)` until token binding, handles colors, enum labels or integer index, booleans `true/false`, numeric lists via `split_args(t.replace(" ", ","))`, scalar broadcast to all lanes, range checks for `u32`/`i32`, and count checks.
- `infer(name, ty)`, `infer_range(control, name)`, and `infer_default(p)` fill unannotated fields from lowercase name substrings (`*color*`, `*speed*`, `*center*`, etc.).
- Malformed annotations are refused at the field line: bad range count/order, non-positive step, duplicate/empty enum options, controls incompatible with type.

## 7. Structured code emission without unsafe (`controls.blood`)

JSON and binary output use `std.bytes.Bytes` as one growable byte sink; no pointer arithmetic, no `unsafe`, no FFI. The package has no GPU or native code.

```blood
fn jf(x: f32) -> str { fnum(x.to_f64()) }
fn jbool(b: bool) -> str { if b { "true" } else { "false" } }

fn push_options(mut o: std.bytes.Bytes, key: str, options: [str]) {
    o.push_str(",\"${key}\":[")
    for j in 0..options.len() {
        if j > 0 { o.push_str(",") }
        std.json.push_str(mut o, options[j])
    }
    o.push_str("]")
}
```

Emission idioms:

- Create the sink with `let o = std.bytes.Bytes.new()` or `with_capacity(n)`; `push_str`/`push_byte` mutate the owned buffer. Helper functions take `mut o: std.bytes.Bytes` and callers pass `mut o`:
  `push_options(mut o, "options", p.options)`.
- Return the final `str` with `std.text.from_utf8_lossy(o)` (or `o.to_str()?` when fallible; `into_vec()` for binary data). JSON strings are escaped by `std.json.push_str(mut o, s)`; literals are emitted with Blood string interpolation and backslash-escaped quotes in the Blood source: `o.push_str(",\"min\":${fnum(p.min)}")`.
- Structure emission as composable functions that append a fragment (`push_controls`, `push_knobs`, `push_leva`, `push_bounds`, `push_options`, `push_lane_json`, `knob_value`). Each function owns comma placement for its own list using a boolean `first` flag:
  ```blood
  let first: bool = true
  for i in 0..s.params.len() {
      let p: view Param = s.params[i]
      if p.control is .Hidden { continue }
      if !first { o.push_str(",") }
      first = false
      ...
  }
  ```
- Read-only views into arena/struct fields use `view Type` locals (`let p: view Param = s.params[i]`) to avoid cloning `Param` while appending to the byte sink.
- Binary writer methods on `std.bytes.Bytes`: `push_byte(x: u8)`, `push_bytes(xs: [u8])`, `push_str(s: str)`, `push_u16_le`, `push_u32_le/be`, `push_u64_le/be`, `put_*`, `view_of() -> [u8]`, `view_range(from, to) -> [u8]`, `into_vec() -> Vec<u8>`, `into_str() fails { std.Malformed }`.
- For raw source rewriting, `shader.blood`'s `bounded_module` scans `lex(src)` and emits slices of original source around inserted guard text:
  `out.push(src[start..t.b].clone())` then `out.push(" if ($BUDGET_VAR >= ${GPU_LOOP_BUDGET}u) { break; } $BUDGET_VAR++; ")`. It inserts no newlines in guards so line numbers in GPU diagnostics stay identical; it reserves `BUDGET_VAR` across tokens, detects `loop`/`for`/`while` identifiers, and appends a padding `Params` struct when none exists.

## 8. `std.hash.crc32` and `std.compress` in Blood 0.0.13

Verified via `blood map --sig` and `blood show` against the sealed std-store:

- `std/hash_fast.blood`:
  - `pub fn std.hash.crc32(d: [u8]) -> u32` — `crc32_from(0, d)`.
  - `pub fn std.hash.crc32_from(crc: u32, d: [u8]) -> u32` — incremental/seedable CRC-32.
  - Doc comment: CRC-32 of gzip, PNG and zip (polynomial `0xEDB88320`, reflected); `crc32("123456789")` is `0xcbf43926`. Verified by running the built binary.
- `std/hash.blood` also has `crc32c` / `crc32c_from` (Castagnoli), distinct from PNG's `crc32`.
- `std/compress/deflate.blood`:
  - `pub fn std.compress.deflate.adler32(bytes: [u8]) -> u32` and `adler32_from(adler: u32, bytes: [u8]) -> u32` — RFC 1950 Adler-32. `adler32(b"123456789") == 0x091e01deu32` (verified).
  - `pub fn deflate_zlib(input: [u8]) -> Vec<u8>`, `deflate_zlib_into(input: [u8], mut out: Vec<u8>) -> u64`, `deflate_zlib_level(input, level) -> Vec<u8>`, `deflate_zlib_level_into(input, level, mut out) -> u64`.
  - `deflate_zlib_into` **appends** an RFC 1950 zlib stream at default level `6` (CMF/FLG for 32 KiB window, no preset dictionary; raw DEFLATE body; big-endian Adler-32) and returns bytes written. `deflate_zlib_level_into` clamps levels above 9 to 9.
  - Raw/other counterparts: `deflate`, `deflate_into`, `deflate_level`, `inflate`, `inflate_raw`, `inflate_zlib`, `inflate_zlib_into`, `Options.default()`; the package also includes `std.compress.gzip` and `std.compress.zstd`.
- PNG use: for a fully compressed IDAT, feed filtered scanlines to `deflate_zlib` (or `deflate_zlib_into`) and wrap the result in an `IDAT` chunk with `std.hash.crc32_from` over chunk type + data. For minimal zero-dependency bytes, the stored-DEFLATE writer below uses only `std.hash.crc32_from` and `std.compress.deflate.adler32`.

## 9. Exact 40-line stored-DEFLATE PNG writer

Straight-alpha RGBA8 input, filter byte `0` per scanline, zlib header `0x78 0x01`, stored blocks up to 65,535 bytes, Adler-32 big-endian, and PNG chunk CRC-32 over type+data. Assumes `rgba.len() == w * h * 4`; validate at the call site.

```blood
namespace shader
fn png_chunk(mut o: std.bytes.Bytes, kind: [u8], data: [u8]) {
    o.push_u32_be(data.len().to_u32()); o.push_bytes(kind); o.push_bytes(data)
    let c: u32 = std.hash.crc32_from(std.hash.crc32_from(0u32, kind), data)
    o.push_u32_be(c)
}

fn zlib_stored(src: [u8]) -> Vec<u8> {
    let o = std.bytes.Bytes.with_capacity(src.len() + 64)
    o.push_byte(0x78u8); o.push_byte(0x01u8)
    let i: u64 = 0
    let n: u64 = src.len()
    loop {
        let rem: u64 = n - i
        let take: u64 = if rem > 65535 { 65535 } else { rem }
        let last: bool = i + take >= n
        o.push_byte(if last { 1u8 } else { 0u8 })
        o.push_u16_le(take.to_u16()); o.push_u16_le(~take.to_u16())
        if take > 0 { o.push_bytes(src[i..i + take]) }
        i += take
        if last { break }
    }
    o.push_u32_be(std.compress.deflate.adler32(src))
    o.into_vec()
}

pub fn encode_png(rgba: [u8], w: u64, h: u64) -> Vec<u8> {
    let raw = std.bytes.Bytes.with_capacity(h * (w * 4 + 1))
    for y in 0..h {
        raw.push_byte(0u8)
        let at: u64 = y * w * 4
        raw.push_bytes(rgba[at..at + w * 4])
    }
    let hdr = std.bytes.Bytes.with_capacity(13)
    hdr.push_u32_be(w.to_u32()); hdr.push_u32_be(h.to_u32()); hdr.push_bytes(b"\x08\x06\x00\x00\x00")
    let o = std.bytes.Bytes.with_capacity(raw.len() + 128)
    o.push_bytes([0x89u8, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
    png_chunk(mut o, b"IHDR", hdr.view_of())
    let z: Vec<u8> = zlib_stored(raw.view_of())
    png_chunk(mut o, b"IDAT", z.view_of()); png_chunk(mut o, b"IEND", []); o.into_vec()
}
```

### Format details in that code

- PNG signature: bytes `89 50 4E 47 0D 0A 1A 0A`.
- Chunk layout: `length: u32 BE` (data bytes only), 4-byte type, data, `crc: u32 BE` over type+data. `png_chunk` computes CRC incrementally with `crc32_from(crc32_from(0, kind), data)`.
- IHDR data (13 bytes): width BE u32, height BE u32, bit depth `8` (0x08), color type `6` RGBA (0x06), compression `0`, filter `0`, interlace `0`.
- Filtered scanlines: for each row, one `0u8` filter byte followed by `w * 4` RGBA bytes.
- Zlib stream: header `0x78 0x01` (32 KiB window, level bits 0, check bits valid: `0x7801 % 31 == 0`); each stored DEFLATE block starts with a byte whose low 3 bits are BFINAL(bit0) and BTYPE=00(bits1-2), padded to byte boundary, so `0x00` non-final / `0x01` final; then `LEN` little-endian u16, `NLEN = ~LEN` little-endian u16, then raw `LEN` bytes; after the final block, big-endian Adler-32 of the uncompressed scanline bytes.
- Verified: the 40-line code above compiled under Blood 0.0.13 and produced a 2x2 PNG whose IHDR, IDAT and IEND CRCs all matched `binascii.crc32` and whose IDAT decompressed with Python `zlib.decompress` to the expected filtered rows:
  `00 ff0000ff 00ff0080 | 00 0000ffff ffffff00`.
  `std.hash.crc32(b"123456789") == 0xcbf43926u32` and `std.compress.deflate.adler32(b"123456789") == 0x091e01deu32` also passed in the same binary.

## 10. Quick checklist for a Blood shader compiler/AST/interpreter

1. Put every node in `Vec<T>`; link by `u32` index; reserve `0xffffffff` as `NONE`.
2. Use side arenas for variable-length runs (`args`, `list`) and store start+count in nodes.
3. Derive `Copy` on compact tokens/nodes/value structs; derive `Copy, Eq` on tag enums used in comparisons/matches; derive `Eq, Show` on owned error structs.
4. Pack types/operators into small integers (`ty_of(k, n) = k * 8 + n`, opcode `u8`/`u32` constants) and document overloaded node fields in one comment.
5. Resolve names at parse time into slot/field/function/builtin indices; keep brackets/scopes as `Vec` stacks with mark lengths.
6. Return `fails { Error }`, refuse with `fail serr(msg, line)`, propagate with `?`, remap lines with `rebase`.
7. Keep source as one `str`; lex by `s.byte(i)` with span tokens; clone only the final identifier slices.
8. Evaluate module constants in order into `const_vals` using the same evaluator as runtime, with a per-loop fault policy and a first-fault-wins `Vm`.
9. Emit structured text/binary through `std.bytes.Bytes` helper functions with `mut o`, escaping JSON via `std.json.push_str`, and finish with `std.text.from_utf8_lossy(o)` or `o.into_vec()`.
10. For PNG CRC/Adler use `std.hash.crc32_from` and `std.compress.deflate.adler32`, or `std.compress.deflate.deflate_zlib_into` for compressed IDAT.
