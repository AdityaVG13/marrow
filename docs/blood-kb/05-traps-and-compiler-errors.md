# Blood 0.0.13 traps and compiler errors

Verified against the Blood 0.0.13 binary (`--db ... check` and `test`). Each item gives the WRONG form, the exact diagnostic text, and the RIGHT fix. Line and column suffixes (`at main.blood:L:C`) are omitted unless useful.

## How to read diagnostics

- `[load] rejected <code>` or `[check] rejected <code>` names the checker code (see `docs/ref/references/errors.md`).
- `[contract] rejected <code>`, `[access] rejected <code>`, and `[lower] unsupported construct: <name>` are other compiler phases.
- `error: ... package.blood ...` is a manifest error (`manifest_refused` when raised through the checker).
- A syntax error stops at the first refusal. Fix the first error and re-run; do not chase cascades such as `[lower] unsupported construct: callee_facts`.
- Always pass a private store: `blood --db DIR check`. A `--db` belongs to the first workspace that used it; reusing it in another directory warns `belongs to workspace ...; using its checkout root` and checks the old workspace.

---

## 1. Missing `mut` at the call site

WRONG:

```blood
fn bump(mut n: u64) -> u64 { n + 1 }
let x: u64 = 1
bump(x)
```

Blood 0.0.13:

```
[check] rejected convention_mismatch: takes argument 1 by `mut`, but this argument is `view`; the callee writes it: write `mut` at the call (t.main)
  hint: write `mut <arg>` at the call site (never `<arg>: mut`); if `<arg>` is a parameter of this function, mark it `mut p: T` in the signature too
```

RIGHT: `bump(mut x)`. A dot call supplies the receiver's `mut` itself: `v.push(3)`, never `v.push(mut 3)`.

## 2. `mut` on a read-only parameter

WRONG: `fn bump(n: u64) -> u64 { n + 1 }` then `bump(mut x)`.

Blood 0.0.13:

```
[check] rejected convention_mismatch: takes argument 1 by `view`, but this argument is `mut`; the callee only reads it: drop `move`/`mut`
  hint: drop `mut`/`move` at the call site — read borrows are the default convention
```

RIGHT: `bump(x)`. Read parameters are the default; add `mut` or `move` to the signature only when needed, then mirror it at every call.

## 3. `x: mut` is not call-site syntax

WRONG: `bump(x: mut)` or `|v: mut u64|`.

Blood 0.0.13:

- `bump(x: mut)`: `[load] rejected syntax_error: `mut` is an ownership keyword; use `r#mut` to name it`
- `|v: mut u64|`: `[load] rejected syntax_error: mutability goes before the parameter name: write `mut x: T` instead of `x: mut T``

RIGHT: `bump(mut x)` and `|mut v: u64|`.

## 4. Writing through a read parameter in the body

WRONG:

```blood
fn f(p: P) -> u64 { p.x = 2; p.x }
```

Blood 0.0.13:

```
[check] rejected cannot_mutate_immutable_borrow: this parameter is a read borrow, so it cannot be written through: declare it `mut` in the signature (`mut x: T`) and pass `mut x` at every call site, or mutate an owned `x.clone()`
```

RIGHT: `fn f(mut p: P) -> u64 { p.x = 2; p.x }` and call `f(mut p)`.

## 5. Numeric suffixes

Valid integer suffixes on Blood 0.0.13: `u8 u16 u32 u64 i8 i16 i32 i64`. Valid float suffixes: `f32 f64` (also accepted: `1f32`, `2f64`, `1.0f64`).

WRONG: `let x = 5u128`.

```
[load] rejected syntax_error: expected decimal integer with optional integer suffix
```

WRONG: `let x = 1.0u64` or `let x = 1.0f`.

```
[load] rejected syntax_error: expected `f32` or `f64` after a floating literal
```

RIGHT: `5u64`, `1.0f32`, `1.0f64`, or let the slot type the literal (`let x: u64 = 5`). Omit suffixes when the slot or operand already fixes the type.

## 6. Literal out of range

WRONG: `let x: u64 = -1` or `let x: u8 = 300`.

```
[check] rejected literal_out_of_range
```

RIGHT: use an unsigned-compatible value (`0`) or a signed type (`i64`), and keep values inside the destination range. There is no implicit wrap.

## 7. Untyped literals

Blood 0.0.13:

```
[check] rejected untyped_literal: the literal has no type from its slot: annotate the binding (`let n: u64 = 0`), suffix it (`1u64`), or type the field or parameter it fills
```

WRONG -> RIGHT:

| WRONG | RIGHT |
|---|---|
| `for i in 0..(64 * 16)` | `for i in 0..(64u64 * 16)` or `let k: u64 = ...` |
| `for x in [0.0, 0.5]` | `for x in [0.0f32, 0.5]` |
| `test "x" { assert 1 == 1 }` | `assert 1u64 == 1u64` or type both sides first |
| `std.num.min(3, 4)` | `std.num.min<u64>(3, 4)` |
| `'a'.to_u64()` | `let c: u8 = 'a'; c.to_u64()` |

## 8. Malformed hex literal

WRONG: `let x = 0xZZ`.

```
[load] rejected syntax_error: expected hex digits
```

RIGHT: `let x = 0x9e3779b9u32` (hex digits `0-9a-fA-F`, optional valid suffix).

## 9. Semicolons and statement separators

`;` is accepted but never required: `let x: u64 = 1; let y: u64 = 2; x + y` checks, and `namespace t;` checks. A trailing `;` after an `if` block or `return 1;` also checks. The trap is omitting a separator when two statements share a line.

WRONG: `let x: u64 = 1 let y: u64 = 2`.

```
[load] rejected syntax_error: let separator
```

WRONG: `"a" "b"` or `"he said "hi""`.

```
[load] rejected syntax_error: statement separator
```

RIGHT: one statement per line (house style), or put `;` between statements on one line. Never rely on adjacency.

## 10. `for` ranges

Verified on 0.0.13 with `blood test`:

- `for i in 0..=5 { s += i }` is inclusive and yields `15` for `s: u64`.
- `for i in 5..0` is an empty range (zero iterations), not a descending loop.
- `for i: i64 in 0..5` works.
- `for i in 0..(64 * 16)` fails `untyped_literal` at the range bound; write `0..(64u64 * 16)`.

WRONG: `for i in 0..xs.len` on a `Vec`.

```
[check] rejected unknown_field: no `len` field on this type: use one of the type's fields, or call the length method `x.len()` (t.main)
  hint: `len` and `is_empty` are methods: write `v.len()` (on `str`, `[T]`, `[T; N]`, `Vec<T>`, `Map<K, V>`, `Set<T>` and `std.bytes.Bytes`) and `v.is_empty()`, and use `v.cap()` only where the collection declares it
```

RIGHT: `for i in 0..xs.len()` or `for i in 0..n` where `n: u64`; for descending iteration build a reversed copy or index arithmetic explicitly.

## 11. `else if`, `elif`, and a missing `else`

Blood has `else if`, not `elif`, and an `if` used as a value must have an `else`.

WRONG: `if x == 0 { 1 } elif x == 1 { 2 } else { 3 }`.

```
[load] rejected syntax_error: statement separator
```

WRONG: `fn f(x: u64) -> u64 { if x == 0 { 1 } else if x == 1 { 2 } }`.

```
[check] rejected type_mismatch: expected `u64`, found `()`
```

RIGHT: `if x == 0 { 1 } else if x == 1 { 2 } else { 3 }`. Pattern chains work: `if e is .A(v) { v } else if e is .B { 2 } else { 3 }`.

Related `is` caveat: keep `is` on the left of `&&` when it binds a payload. `if o is .Some(v) && v > 0` works; `if !(o is .Some(v) && v > 0) { 0 } else { v }` fails `[load] rejected unbound_name: v`.

## 12. Match exhaustiveness

WRONG:

```blood
enum E { A, B, C }
match e { .A => 1, .B => 2 }
```

Blood 0.0.13:

```
[check] rejected non_exhaustive_match: no arm matches `C`; add an arm for each, or a `_` => arm
```

RIGHT: cover `.C` or append `_ => ...`. Adding a variant to an enum breaks every non-wildcard `match`.

## 13. Unreachable match arm

WRONG: `.A => 1, .A => 2, .B => 3`.

```
[check] rejected unreachable_match_arm: an earlier `match` arm already covers this one: delete the arm, or move it above the arm that swallows it
```

RIGHT: delete the duplicate, or put the specific arm before a wildcard/or-pattern that swallows it.

## 14. Bare enum constructors in expressions

WRONG: `pub fn main() -> Option<u64> { Some(3) }`.

```
[load] rejected unbound_name: Some
```

RIGHT: `.Some(3)` when the expected type is known, or `Option.Some(3)` / `Option<u64>.None`. Same for `.Ok(x)`, `.Err(e)`, `.None`. Bare `Some(v)` is legal only in `match`, `is`, and `let ... else` patterns.

## 15. Enum variant payload shapes (Rules P and P')

| WRONG | Blood 0.0.13 | RIGHT |
|---|---|---|
| `E.B(1)` for `B(u64, u64)` | `[check] rejected type_mismatch: `B` takes 2 positional fields, not 1` | `E.B(1, 2)` |
| `E.A()` for unit `A` | `[check] rejected unsupported_type: `A` has no fields: write it without parentheses` | `E.A` or `.A` |
| `E.Note("ok", 1)` for `Note { tag: str, score: u64 }` | `[check] rejected unsupported_type: `Note` names its fields: build it as `Note { field: .. }`` | `E.Note { tag: "ok", score: 1 }` or `.Note { tag: "ok", score: 1 }` |
| `.Pt(a, ..)` for `Pt(u64, u64, u64)` | `[load] rejected syntax_error: a positional pattern names every field: write `_` for one you skip` | `.Pt(a, _, _)` |
| `.Pt { 0: a, 1: b }` for tuple variant | `[load] rejected syntax_error: unsupported word in this position: 0` | `.Pt(a, b)` |

Single-field named variants take the field positionally (Rule P'): `.Some(x)`, `.Ok(x)`, `.Err(e)`, `.Paid(ts)`; `Option.Some { value: x }` still compiles. Tuple variants are positional. Multi-field named variants use braces and may use `..` for the rest. `match` patterns may use bare `Some(v)` or `.Some(v)`.

## 16. String interpolation and escaping `$`

WRONG: `"\$x"`.

```
[load] rejected syntax_error: `\$` is not an escape: write `$$` for a literal `$` in a string (`"$$name"` is `$name`), or `'$'` as a character
```

WRONG: `"$if $x"` or `"$ay"`.

- `"$if"`: `[load] rejected syntax_error: bare `$if` is a keyword, not a variable name: write `${r#if}` to interpolate an escaped binding`
- `"$ay"`: reads the longest identifier `ay` -> `[load] rejected unbound_name: ay`

RIGHT:

- Literal dollar: `"$$name $$"` -> `$name $`; `"$${n}"` -> `$` then `n`'s value; `"$5"` and `"5$"` are plain text.
- End a name before trailing text: `"${a}y"` / `"${a}${b}"`, or `"${n + 1}"` for an expression.
- Keyword binding: `"${r#if}"`.
- Raw strings `r"$n\n"` and `r#"say "hi""#` are verbatim: no escapes, no interpolation. Byte strings `b"..."` do not interpolate `$`. Triple-quoted `"""` blocks still interpolate and require a newline after the opener.

## 17. Quotes and escapes

| WRONG | Blood 0.0.13 | RIGHT |
|---|---|---|
| `"a\qb"` | `[load] rejected syntax_error: unknown literal escape` | use a known escape (`\n \t \r \\ \" \' \0 \xNN \u{...}`) or a raw string |
| `"he said "hi""` | `[load] rejected syntax_error: statement separator` | `"he said \"hi\""` or `r#"he said "hi""#` |
| `let c: u8 = b'x'` | `[load] rejected syntax_error: let separator` (there is no byte-char literal) | `let c: u8 = 'x'` |
| `let c: u8 = 'ab'` | `[load] rejected syntax_error: expected one character and closing quote` | one character, or use a string |
| `let c: u8 = ''` | `[load] rejected syntax_error: expected one character` | `'\0'` or `0u8` |
| `"a" "b"` | `[load] rejected syntax_error: statement separator` | `"ab"` or interpolation |

Verified accepted: `'\''`, `'"'`, `'\x41'`, `'\u{41}'`, newline inside a quoted string, `"""..."""` triple-quoted strings, and raw hash strings `r#"..."#`.

## 18. String concatenation with `+`

WRONG: `"a" + "b"`.

```
[check] rejected invalid_operator: found `str`; `str` has no `+`: interpolate, `"${a}${b}"` or `"${a}y"`, or append to an owned copy, `let s = a.clone(); s.push(b)`
```

RIGHT: interpolate with `"${a}${b}"`, or `let s = a.clone(); s.push(b)`, or push into `std.bytes.Bytes` / `str.push_u64`.

## 19. Recursive types: inline struct cycles

WRONG: `struct Node { value: u64, next: Node }`.

```
[contract] rejected unsupported_type: it holds itself by value, so its size is infinite; put the recursion behind a variant of a recursive enum or a buffer (Node)
```

RIGHT (all check on 0.0.13):

- Recursive enum: `enum List { Nil, Cons(u64, Box<List>) }` or `enum Tree { Leaf, Node(Tree, Tree) }`.
- Box field: `struct Node { value: u64, next: Option<Box<Node>> }`.
- Arena index: `struct Node { value: u64, next: Option<u64> }` stored in `Vec<Node>`.

## 20. Recursive graphs: Box field access, `.get()`, and arena indices

Box is a single-owner handle, not shared storage. Verified traps:

- Field access directly through a Box is refused: `let b: Box<Node> = Box.new(n); b.v` gives

  ```
  [check] rejected unknown_field: no `v` field on std.Box: it has `slot`
  ```

  RIGHT: borrow with `b.view().v` (read) or `b.get().v` (owned copy, requires `std.Clone`). Box API: `Box.new(x)`, `.get()`, `.view()`, `.set(x)`, `.take()`.

- `move v[0]` on a `Vec<Node>` where `Node` is not `Copy` gives

  ```
  [check] rejected move_from_index: `move v[i]` cannot move an element out of a `Vec`: bind it first (`let x = v[i].clone(); f(move x)`), or take it out with `v.swap_remove(i)`
  ```

- RIGHT for graphs, shared children, back-edges, or many mutations: use an arena: `nodes: Vec<Node>` plus `u64` / `Option<u64>` indices. `Vec.take(mut v, i)`, `Vec.replace(mut v, i, move x)`, and `std.mem.replace(mut v[i], move x)` (traps `bounds_check`) recycle slots without moving out of an index. `Box` is fine for trees and single-owner recursion, but it does not give aliasing or cheap indexed mutation.

## 21. `as` casts, float conversions, and mixed float arithmetic

WRONG: `x as f32` or `x as u64`.

Blood 0.0.13:

```
[load] rejected syntax_error: Blood has no `as` cast operator; use `.to_f32()` instead
```

RIGHT: method conversions. Integer to float: `x.to_f32()`, `x.to_f64()`. Float to integer: `x.to_u64()`, `x.to_i64()`, `x.to_i32_sat()`, `x.to_u32_sat()`; float-to-int truncates toward zero and saturates (NaN -> 0). Integer-to-integer `to_*` keeps low bits when narrowing and never traps.

Two more verified traps:

- `let x: f32 = 3.0; x / 2` -> `[check] rejected type_mismatch: expected `f32`, found `u64``. Write `x / 2.0`.
- Mixing `f32` and `f64`: `x + y` -> `[check] rejected type_mismatch: expected `f32`, found `f64``. Convert one side explicitly (`.to_f32()`).

## 22. Shadowing and duplicate definitions

Verified on 0.0.13:

- A local may shadow a top-level name (`let helper: u64 = 2` beside `fn helper()` checks), redeclare a local in the same scope (`let x: u64 = 1; let x: u64 = 2`), shadow a parameter, a `for` binder, or a closure parameter.
- Two top-level definitions with one name fail:

  ```
  [load] rejected duplicate_definition: t.helper (first declared at main.blood:2:1, duplicate at main.blood:3:1)
  ```

- A struct field declared twice fails `[load] rejected syntax_error: duplicate field `x`, first declared at byte N`.

RIGHT: rename or delete the duplicate top-level definition; shadowing works but prefer distinct names for clarity. Caveat when stripping `std.` prefixes: a namespace that declares its own `Vec`, `Box`, `Option`, or `Result` shadows the prelude names.

## 23. `r#test`: the `test` keyword and `std.r#test`

WRONG: `fn test() -> u64` or `let test: u64 = 1`.

```
[load] rejected syntax_error: `test` is a keyword; use `r#test` to name it
```

RIGHT: `priv fn r#test() -> u64 { 1 }`, call `r#test()`, bind `let r#test: u64 = 7`. Test blocks are `test "name" { assert ... }`; they are roots, but host layers still need package capabilities. `std.r#test.TempDir.with_prefix("x")` needs `std.sys.Env` (and `Fs` for files): outside a root that declares them, 0.0.13 reports

```
[check] rejected service_wiring: this call needs `std.sys.Env`, which the enclosing definition does not hold — write `needs { std.sys.Env }` on it, or provide it at the root
```

and providing `std.sys.SystemFs, std.sys.SystemEnv` with `caps: []` reports

```
[check] rejected service_wiring: cannot provide `std.sys.SystemFs` (and other layers in this `provide`): package does not declare capabilities `.Fs`, `.Env`
  hint: add the missing capability to `caps` or `test_caps` in `package.blood`, or provide only the needed layers
```

RIGHT: add the capabilities to `package.blood` (`caps: [.Fs, .Env]`) or `test_caps`, and use `defer std.r#test.TempDir.close_quiet(move t)`.

## 24. Other reserved keywords: `region`, `recur`, `mut`

WRONG: `struct R { region: u64 }`, `let recur: u64 = 1`, `bump(x: mut)`.

Blood 0.0.13:

```
[load] rejected syntax_error: `region` is a keyword; use `r#region` to name it
[load] rejected syntax_error: `recur` is a keyword; use `r#recur` to name it
[load] rejected syntax_error: `mut` is an ownership keyword; use `r#mut` to name it
```

RIGHT: `r#region` in declarations, literals, fields and patterns (`struct R { r#region: u64 }`, `R { r#region: 1 }`, `r.r#region` checks); `r#recur`; never name a variable `mut`. Prefer `continue(...)` over legacy `recur(...)`, and `provide { std.mem.Arena }` over `region { .. }`.

## 25. Closures are second-class (storing a literal)

WRONG:

```blood
let f = |y: u64| -> u64 { y + 1 }
```

Blood 0.0.13:

```
[check] unsupported closure: a closure is second-class: pass a closure literal directly as a call argument (such as `|x| { my_fn(x) }` or `|a| -> u64 { a + 1 }`) rather than storing a closure or passing a generic/effectful/fallible named `fn` directly
```

RIGHT: pass the literal directly at a call: `apply(|x: u64| -> u64 { x + 1 }, 2)`. Drop locals and struct fields that hold a closure. Passing a plain named `fn` to a `fn(...) -> ...` parameter checks (e.g. `apply(add1, 2)`).

## 26. Closures inside `fork` / `Shared.with`

Blood 0.0.13 docs list `unsupported:closure` ("unsupported closure: a closure is second-class: ...") for closure calls inline inside `fork { ... }`, including `Shared.with` / `Shared.with_mutex`. Also `fork` itself requires a `scope { ... }` and `std.tasks.Tasks`:

```
[check] rejected service_wiring: fork must appear inside a scope { ... } block
```
```
[check] rejected service_wiring: this concurrent construct needs `std.tasks.Tasks`, which the enclosing definition does not hold
```

RIGHT: provide `caps: [.Scheduler]` plus `needs { std.tasks.Tasks }` and `provide { std.tasks.PoolTasks }` at a root, wrap concurrent work in `scope { ... }`, and move `Shared.with` / `with_mutex` callback calls into a named `fn`:

```blood
fn bump(h: std.sync.Shared<std.sync.Mutex<u64>>) -> u64 {
    std.sync.Shared.with_mutex(h, |mut v: u64| { v += 1; v })
}
```

`Shared<T>` is `linear`: `defer std.sync.Shared.release_mutex(move x)`, and inside `fork { ... }` take `let h = x.share()` with its own deferred release.

## 27. Closure parameter typing, `mut` position, and inference

WRONG/Blood 0.0.13:

| WRONG | Diagnostic | RIGHT |
|---|---|---|
| `apply(|x| -> u64 { x + 1 }, 2)` | `[load] rejected not_built_yet: closure` | annotate parameters: `|x: u64| -> u64 { x + 1 }` |
| `|v: mut u64|` | `[load] rejected syntax_error: mutability goes before the parameter name: write `mut x: T` instead of `x: mut T`` | `|mut v: u64|` |
| `v.for_each(|mut x: u64| { x += 1 })` | `[check] rejected convention_mismatch: closure parameter 1 expects `view`, but is `mut`; write |x|` | write `|x: u64|` or a body that does not require a `mut` binding |
| wildcard closure parameter `|p, _| -> bool` | `[load] rejected not_built_yet: closure` (per blood-pain #328) | name and type every parameter |

Closure parameters default to read borrows. Write `|mut x: T|` or `|move x: T|` only when the callback type expects it. A final closure argument may be written after the call parentheses (trailing closure).

## 28. Closure types in function signatures

WRONG: `fn with<F: fn(u64) -> u64>(f: F, x: u64) -> u64 { f(x) }`.

```
[load] rejected syntax_error: expected trait bound
```

RIGHT (both check on 0.0.13):

```blood
fn apply(f: |u64| -> u64, x: u64) -> u64 { f(x) }
fn apply<T>(f: |T| -> T, x: T) -> T { f(x) }
```

For a borrow-returning callback annotate the lender: `fn twice<T>(x: T, f: |T| -> T from { f }) -> T { f(f(x)) }`.

## 29. Closure captures and failures

- Captures are allowed when the literal is passed inline (e.g. `apply(mut v, |y: u64| -> u64 { y + 1 })` and `v.for_each(|x: u64| { acc += x })` check).
- A closure literal cannot declare its own `fails { .. }` set. WRONG: `apply(|x: u64| -> u64 { parse(x)? })`.

  ```
  [check] rejected undeclared_failure: this `fail` raises a type the signature does not name: add it to the definition's `fails { .. }`, or raise one it declares
  ```

  RIGHT for non-forwarding callbacks: catch inside the literal (`parse(x) ?? 0` or `try { parse(x) } catch { _ => 0 }`). For inline callbacks whose callee forwards `fails E` (such as `std.sync.Shared.with_mutex` and `try_with_mutex`), `fail` and `?` work directly in the closure body and the enclosing function declares or handles the failure. Verified: a `with_mutex` callback containing `if ... { fail Boom { .. } }` and `v += 1` checks when the enclosing function has `fails { Boom }`.
- A closure in a loop that captures a value the loop moves can raise `loop_move_capture`; copy it or restructure. Inline closure calls inside `fork` hit item 26.

## 30. `package.blood` syntax

The manifest is a single `Package { .. }` value. Minimal file that checks (missing `caps` defaults to none):

```blood
Package {
    name: "probe"
    src: "."
    caps: [.Fs, .Env]
}
```

The batch form works too (no `src` needed):

```blood
Package {
    name: "probe"
    batches: [Batch { name: "p", include: ["*.blood"] }]
    caps: [.Scheduler]
}
```

Verified manifest errors:

| WRONG | Blood 0.0.13 |
|---|---|
| `Package { src: "." caps: [] }` (no `name`) | `error: .../package.blood: 1:1: Package needs a field 'name'` |
| `Package { name = "probe" }` | `error: .../package.blood: not a `Package { .. }` value` |
| `caps: ["Fs"]` | `error: .../package.blood: 4:10: 'caps' wants a capability such as .Net` |
| `caps: [.Foo]` | `error: .../package.blood: 4:10: 'Foo' is not a capability in 'caps' (valid: Fs, Net, Process, Env, Stdio, Tty, Clock, Random, Db, Scheduler)` |
| malformed manifest raised through the checker | `manifest_refused` |

RIGHT: fields use `name: "..."`, `src: "."`, `caps: [.Fs, .Env]` with leading-dot capability names.

## 31. `caps` mismatch when providing a layer

WRONG: `caps: []` with `provide { std.sys.SystemFs } { 1 }`.

```
[check] rejected service_wiring: cannot provide `std.sys.SystemFs`: package does not declare capability `.Fs`
  hint: add the missing capability to `caps: [...]` in `package.blood`, or provide only the needed layers
```

WRONG: `caps: [.Fs]` with `provide { std.sys.SystemClock } { 1 }`.

```
[check] rejected service_wiring: cannot provide `std.sys.SystemClock`: package does not declare capability `.Clock`
```

WRONG multi-layer: `provide { std.sys.SystemFs, std.sys.SystemEnv }` under `caps: []`:

```
[check] rejected service_wiring: cannot provide `std.sys.SystemFs` (and other layers in this `provide`): package does not declare capabilities `.Fs`, `.Env`
```

RIGHT: declare every provided capability in `caps: [.Fs, .Env, .Clock, .Scheduler]` (or `test_caps` for test-only layers). `caps: [.Fs]` with `provide { std.sys.SystemFs } { 1 }` checks. A function that declares `needs { std.sys.Fs }` does not by itself require a package capability; providing the layer does.

## 32. `caps` / `needs` mismatch at calls and roots

WRONG: `fn helper() -> u64 needs { std.sys.Fs } { 1 }` called from `main` without `needs`.

Blood 0.0.13:

```
[check] rejected service_wiring: this call needs `std.sys.Fs`, which the enclosing definition does not hold — write `needs { std.sys.Fs }` on it, or provide it at the root
  hint: add `needs { std.sys.Fs }` after the return type (`fn f(...) -> R needs { std.sys.Fs }`), or wire it at a root (`main` / `test`) with `provide { std.sys.Fs } { ... }` (or `provide { std.sys.Fs = MyLayer } { ... }`)
```

WRONG: a helper provides a host layer without `needs`: `fn helper() -> u64 { provide { std.sys.SystemFs } { 1 } }` while the package has `caps: []` (or `needs` missing).

```
[check] rejected service_wiring: cannot provide `std.sys.SystemFs`: package does not declare capability `.Fs`
```

WRONG root: a root declares `needs { std.tasks.Tasks }` without a provider.

```
[check] rejected service_wiring: the program root needs `std.tasks.Tasks`, which no layer provides: a root has no caller to hand it one
  hint: declare the required service in `needs { ... }` after the return type, or wire it at a root (`main` / `test`) with `provide { ... } { ... }`
```

WRONG: `provide { std.sys.Fs } { ... }` (service name instead of a layer) inside `main` gave `[check] unsupported construct: provide`.

RIGHT: write the layer, not the service: `provide { std.sys.SystemFs } { ... }` with `caps: [.Fs]`, or `provide { std.sys.Host }` for the host bundle. Helpers list every capability in `needs { ... }`, or receive it from a root. `needs` entries must be services or bundles (`effect_kind_mismatch` otherwise).

## 33. Mutating a collection while iterating it

WRONG:

```blood
let v: Vec<u64> = [1, 2]
for x in v { v.push(x) }
```

```
[access] rejected aliased_loop_source: cannot mutate `v` while iterating over it (borrowed at expr N) — collect edits or iterate over a `.clone()`
  at main.blood:4:3 (expr N): borrows `v` here
```

RIGHT: index loop `for i in 0u64..v.len()` (snapshot `let n = v.len()` first if pushing), iterate `v.clone()`, or collect pairs and apply after the loop. `for x in mut v { x += 1 }` edits elements in place and checks; `for p in move v` consumes the Vec and owns each item.

## 34. Moving out of an index

WRONG (non-`Copy` element): `let p: P = move v[0]`.

```
[check] rejected move_from_index: `move v[i]` cannot move an element out of a `Vec`: bind it first (`let x = v[i].clone(); f(move x)`), or take it out with `v.swap_remove(i)`
```

(`move v[0]` on a `Copy` `u64` checks; the refusal is for owned elements.)

RIGHT: `let x = v[i].clone()`, `v.swap_remove(i)`, `std.Vec.take(mut v, i)`, `std.Vec.replace(mut v, i, move x)`, or `std.mem.replace(mut v[i], move x)` when in bounds.

## 35. Arena escapes and non-diverge `let ... else`

WRONG: returning a slice from `provide { std.mem.Arena } { std.slice.new<u64>(4, 0u64) }`.

```
[access] rejected region_escape_return: a slice or view leaves the `Arena` block that supplies it: return an owned value (`.to_owned()` or `.clone()`), or keep the scan inside the block
```

Related codes: `region_escape_assign` (slice bound to a name outside the block) and `region_escape_loop_control` (slice carried out by `break`/`continue`). RIGHT: return `.to_owned()` / `.clone()`, or keep all uses inside the `provide` block.

WRONG: `let .Some(v) = o else { 0 }`.

```
[check] rejected let_else_falls_through: a `let .. else` block must diverge: end it in `fail`, `return`, `break` or `continue`
```

RIGHT: `let .Some(v) = o else { return 0 }` (or `else { fail ... }`). A refutable `let` without `else` is `refutable_let`.

## 36. Failure handling (`fails`, `?`, `try`/`catch`)

WRONG: calling `f() -> u64 fails { std.NotFound }` from `main` without handling.

```
[check] rejected unhandled_failure: `t.f` raises `std.NotFound`, which is not handled here — write `try ...`, or handle them with `catch`
  hint: propagate it with `expr?` (and name it in the signature's `fails { ... }` row), or handle it here: `try { expr } catch { Error { .. } => fallback }` (or `expr ?? fallback` for a default). Inside a `test "..." { ... }` block no `fails` row is needed: a `?` there fails the test with that error
```

Other verified traps:

- `try { f() } catch { A { .. } => 0 }`: the call needs `?` for `try` to catch it. Without it: `unhandled_failure: ... `try { ... }` only catches failures raised with `?` or `fail`; add `?` to this call so `try` catches it`.
- `catch` must cover every failure of the body or end with `_ => ?` / `_ => fallback`. One arm names one error type: `A | B` across distinct error types is `unsupported_pattern`; `|` can combine variants of one error enum.
- `fail X` of an undeclared type: `undeclared_failure` ("this `fail` raises a type the signature does not name").
- `??` with nothing after it: `[load] rejected syntax_error: `??` needs a fallback after it: write (f()?)? to unwrap both fails and Option`.

RIGHT: add `fails { ... }` and call `f()?`, or `try { f()? } catch { ... => ... }`, or `f() ?? fallback`. A native `main` may declare `fails { .. }`; uncaught failures print `blood failure: ..` and exit 1.

## 37. Loops: exits, `continue` arity, `break` types

| WRONG | Blood 0.0.13 | RIGHT |
|---|---|---|
| `loop (i: u64 = 0) { continue(i + 1) }` | `[check] rejected infinite_loop_without_type: a `loop` with no `break` or `return` has no value type, and no annotation gives it one: add an exit, as `loop { if done { break } .. }` (`break v` makes `v` the loop's value), or `return` from inside it` | add `if done { break v }` or `return` |
| `loop (i: u64 = 0, acc: u64 = 0) { ... continue(i + 1) }` | `[load] rejected loop_arity_mismatch: `continue` passes a different number of values than the loop holds: pass every loop value in order` | `continue(i + 1, acc)` |
| `loop ... { if i > 5 { break } else { continue(i + 1) } }` in a `-> u64` fn | `[check] rejected type_mismatch: expected `u64`, found `()`` | `break acc` (give `break` the loop's value) |
| `for x in xs { if x == 9 { break x } }` | `[check] rejected for_break_value_without_else` | add `else { fallback }`, or `break ()` |
| `for x in xs { if cond { break } } else { 100 }` | `[check] rejected type_mismatch: expected `()`, found `u64`` | make the `break` value and `else` value the same type |

`break`/`return` with no value yield `()`. No guaranteed tail-call elimination: bounded recursion should use a stateful `loop` with `continue(...)`.

## 38. Guards must be pure; linear values must be consumed; `@derive(Copy)`

WRONG: `match e { .A(v) if { n += 1; v > 0 } => v, _ => 0 }`.

```
[check] rejected invalid_pattern_guard: a `match` guard must be a pure read-only expression: it cannot assign, mutate (`mut`), `move`, fail, defer, or call functions with `needs` — move the effect into the arm body
```

RIGHT: keep the guard read-only (`if v > 0`), move side effects into the arm.

WRONG: `linear struct Token { x: u64 }` bound as `let t: Token = ...` and dropped unused.

```
[access] rejected linear_not_consumed: linear value `t` must be consumed before scope exit; a `linear` value must be consumed exactly once: pass it on to the function that consumes it (`close(move x)`, `send(move x)`), or return it
  hint: consume `t` on every exit path (e.g. `close(move t)` or return it)
```

RIGHT: pass `move t` to a consumer once on every path. Copying a linear value is `linear_copy`.

WRONG: `@derive(Copy)` on `struct P { name: str }`.

```
[contract] rejected invalid_copy: field `name` holds text, which never copies: drop `Copy` from the type's `@derive(...)`, or change the field (P)
```

RIGHT: drop `Copy` (use `.clone()` / `.to_owned()`), or give the type only bit-copyable fields. Also `reserved_copy`: a user method named `copy` is refused (`[load] rejected reserved_copy: copy`); `copy` and `clone` are the language's.

## 39. Struct literals, indexing, and argument mismatches

| WRONG | Blood 0.0.13 | RIGHT |
|---|---|---|
| `P { x: 1 }` missing `y` | `[check] rejected missing_struct_field: y` | write `y`, or declare a default `y: u64 = 0` on the field |
| `v[i]` with `i: i64` | `[check] rejected invalid_index_type: expected `u64`, found `i64`` | index with `u64` (or `u8`/`u16`/`u32`), e.g. `v[i.to_u64()]` |
| `v.map(|x: u64, _: u64| ...)` on one-arg `Vec.map` | `[check] rejected argument_arity_mismatch: expected 1 argument, got 2: match the signature — every parameter with no default is required, so pass it or add `= value` to the parameter` | pass one argument |
| `2` where `f32` expected | `[check] rejected type_mismatch: expected `f32`, found `u64`` | write `2.0` or convert |
| `xs.len` on a `Vec` | `[check] rejected unknown_field: no `len` field on this type: use one of the type's fields, or call the length method `x.len()` (t.main)` | use `.len()` on `str`, `Vec`, `Map`, `[T]`; `Stat.st_len` is a `u64` struct field read without parentheses |

## 40. Ownership, views, and runtime traps

Compiler-phase traps to expect instead of fighting them:

- `view_escapes`: a view stored, returned, or passed where it outlives its lender. Bind the owning `Vec` to a `let` before taking `.view_of()`; return `-> view T` to lend; hoist interpolated strings into `let` bindings before placing them in `view str` struct fields.
- `live_view`: a write or move conflicts with a live loan. Bind `.clone()`, take `mut`, or restructure.
- `use_after_move`: a value used after it moved. `match move` consumes; plain `match` borrows. `move v[i]` is `move_from_index` (item 34).
- `linear_copy`, `linear_not_consumed`, `mut_place_empty`, `region_escape_return`/`assign`/`loop_control` (items 35, 38).
- `unclosed_delimiter`, `old_syntax`, `unterminated_string`: parser codes for unclosed `(`/`[`/`{`, replaced forms (e.g. `as`), and strings with no closing quote. There are no `/* */` block comments: `[load] rejected syntax_error: Blood has no `/*` block comments; write each line as a `//` comment`.
- Quiet clones: `Vec.append`, `Vec.slice`, `Vec.get`, `Vec.find`, `Vec.filter`, `Map.get`/`keys`/`values`/`entries`, `OrderedMap.get`, and `s.items()` clone on every call. Prefer `append_move`/`append_copy`, `view_of()`, `get_view`, `find_index`, `retain`, `keys_view`, `items_view`, `for_each`. Redundant `.clone()` on `to_str()?` and on borrowed keys (`contains_str`, `remove`, ...) is wasted.

Runtime trap codes (a native binary exits 101 or 1; `blood test` reports `fail 101 blood trap: <code>`):

| Trap | Cause / fix |
|---|---|
| `integer_overflow` | `+`, `-`, `*`, unary `-` are checked in dev and release. Use `wrapping_add` or `@overflow(wrap)`; signed `MIN / -1` and `MIN % -1` still trap |
| `division_by_zero`, `shift_out_of_bounds` | still checked under `@overflow(wrap)`; guard or use `checked_div` |
| `bounds_check` | `v[i]` / `xs[i]` out of range. Use `v.get(i)?` for a failure, or prove bounds |
| `requires_violation`, `ensures_violation`, `assertion_failed` | a runtime contract or `assert` failed; fix the condition or the caller |
| `empty_read`, `use_after_free`, `double_free`, `change_under_view` | ownership trap names: reading unwritten storage, use after release, second release, a view used after a conflicting write or move |
| `step_budget_exceeded`, `heap_budget_exceeded`, `buffer_copy_budget_exceeded` | `max_steps`, `max_heap_allocs`, `max_buffer_copies` exceeded; tune the budget on a non-leaf wrapper |

CLI refusals: `dirty_disk` (checked dependency cone differs from the store after sync was skipped — drop `--branch` or pass `--frozen`; under K2 `test` refuses an explicit `--branch` with `--branch requires a stored test snapshot; K2 tests a captured checkout`) and `definition app.main, branch main has no completed load: run blood load . once` (usually the wrong `--db`, `$BLOOD_DB`, or branch never loaded).

- `@c_fn("sym", signal_safe: true)`: traps lower to `@llvm.trap()`/`unreachable` (`SIGTRAP`/`SIGILL`) without Blood trap reporting; opening `provide`, a task scope, or `@budget` is rejected with `extern_signature`.
- Empty test runs exit `2` (`no matching tests`); `assertless_test` flags tests with no assertion-like call; `unwired_export` flags test-only bare/`pub fn` helpers in binary packages (mark them `priv fn`).

---

## Quick code index

- `convention_mismatch`, `cannot_mutate_immutable_borrow`, `invalid_place`: items 1-4.
- `untyped_literal`, `literal_out_of_range`, `syntax_error`: items 5-10, 15-17, 24.
- `non_exhaustive_match`, `unreachable_match_arm`, `unsupported_type`, `unbound_name`: items 12-15.
- `invalid_operator`, `unknown_field`, `move_from_index`: items 18, 20, 34.
- `second_class_closure`, `unsupported:closure`, `not_built_yet: closure`, `undeclared_failure`: items 25-29.
- `service_wiring`, `effect_kind_mismatch`, `manifest_refused`: items 30-32.
- `aliased_loop_source`, `region_escape_*`, `let_else_falls_through`, `unhandled_failure`, `linear_*`, `invalid_copy`: items 33-38.
- `missing_struct_field`, `invalid_index_type`, `argument_arity_mismatch`, `type_mismatch`: items 11, 19-21, 31, 37, 39.