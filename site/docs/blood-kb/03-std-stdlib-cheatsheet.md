# Blood 0.0.13 std cheatsheet (verified signatures)

Every signature below was read from `blood map --sig` / `blood show` on the bundled Blood 0.0.13 binary and cross-checked against `docs/ref/references/std.md`, `references/bytes.md`, and `blood-guide-std.txt`. Snippets marked **[check]** compile with `blood check`.

> **No `std.sys.Args` service exists in 0.0.13** (`blood show std.sys.Args` returns `not found`). Use `std.sys.Env.arg(i)` / `arg_bytes(i)`, or `std.os.args()` / `std.os.args_bytes()` (need `std.sys.Env`).

## Notation and general rules

- A method call is the path call stored once: `s.split(",")` == `std.text.split(s, ",")`; `v.push(x)` == `std.Vec.push(mut v, x)`.
- Params borrow unless marked `mut` or `move`. A mutating receiver must be a writable place (local, `mut` param, or field).
- `requires` traps if violated; `fails { E }` is handled with `?` (propagate) or `try { ... } catch { E { .. } => fallback }`; a wildcard catch arm `_ => fallback` also checks. `try` can be used as an expression: `let x = try { f()? } catch { E { .. } => fb }`.
- `.clone()` is a language dot-call (`std.Clone`); `buf<T>` is 24 bytes; `str` is 24 bytes with 23-byte inline SSO. `str`, `Vec<T>`, arrays, and `std.bytes.Bytes` auto-borrow to `[T]`/`[u8]`.
- `std.sys.Host` bundles `SystemFs`, `SystemClock`, `SystemProcess`, `SystemEnv`, `SystemStdio`, `SystemRandom`, `SystemNet`, `SystemUnix`, `SystemDns`, `SystemPoll`, `SystemSignals`, `SystemTty`, `SystemTlsRoots` (lazy per service; excludes `std.os.Libc` and `std.tasks.*`). Only program roots (`main`, `test`, needs-free `@export`) may `provide { std.sys.Host }`; helpers declare `needs { ... }`.

## `str` and `std.text`

`str` is a prelude type; its methods are the `std.text.*` functions and dot-call on `str` and `view str`. Format literals: `"hi $name (${n + 1})"`.

| Signature | Notes |
|---|---|
| `pub fn std.text.len(s: str) -> u64` | byte length |
| `pub fn std.text.byte(s: str, i: u64) -> u8` | `s.byte(i)` |
| `pub fn std.text.is_empty(s: str) -> bool` | |
| `pub fn std.text.cmp(a: str, b: str) -> Ordering` | |
| `pub fn std.text.eq_ignore_ascii_case(a: str, b: str) -> bool` | ASCII only |
| `pub fn std.text.concat(a: str, b: str) -> str` | |
| `pub fn std.text.contains(s: str, needle: str) -> bool` | |
| `pub fn std.text.starts_with(s: str, prefix: str) -> bool` | |
| `pub fn std.text.ends_with(s: str, suffix: str) -> bool` | |
| `pub fn std.text.find(s: str, needle: str) -> u64 fails { NotFound }` | byte offset |
| `pub fn std.text.find_from(s: str, needle: str, from: u64) -> u64 fails { NotFound }` | |
| `pub fn std.text.rfind(s: str, needle: str) -> u64 fails { NotFound }` | |
| `pub fn std.text.find_byte_from(s: str, from: u64, pred: |u8| -> bool) -> Option<u64>` | |
| `pub fn std.text.find_sub_in(s: str, from: u64, to: u64, needle: str) -> Option<u64> requires from <= to && to <= s.len()` | |
| `pub fn std.text.find_byte_in(s: str, from: u64, to: u64, c: u8) -> u64 requires from <= to && to <= s.len()` | returns `to` on miss |
| `pub fn std.text.split(s: str, sep: str) -> Vec<str>` | |
| `pub fn std.text.splitn(s: str, sep: str, n: u64) -> Vec<str>` | |
| `pub fn std.text.split_once(s: str, sep: str) -> std.text.Pair fails { NotFound }` | `Pair { before, after }` |
| `pub fn std.text.split_whitespace(s: str) -> Vec<str>` | |
| `pub fn std.text.split_views(s: str, move sep: str) -> Vec<view str>` | zero-copy slices |
| `pub fn std.text.lines(s: str) -> Vec<str>` | |
| `pub fn std.text.lines_views(s: str) -> Vec<view str>` | |
| `pub fn std.text.words(move s: str) -> std.text.Words` | iterator |
| `pub fn std.text.words_views(s: view str) -> Vec<view str>` | |
| `pub fn std.text.chars(s: str) -> std.text.Chars` | |
| `pub fn std.text.join(parts: Vec<str>, sep: str) -> str` | |
| `pub fn std.text.trim(s: str) -> str` | also `trim_start`, `trim_end`, `trim_view`, `trim_start_view`, `trim_end_view`, `trim_bytes(s: str, pred: |u8| -> bool) -> str`, `trim_matches(s: str, cut: str) -> str` |
| `pub fn std.text.replace(s: str, from: str, to: str) -> str` | also `replace_ascii_byte(s, from, to) requires from < 128 && to < 128` |
| `pub fn std.text.repeat(s: str, n: u64) -> str` | |
| `pub fn std.text.strip_prefix(s: str, prefix: str) -> str fails { NotFound }` | also `strip_suffix` |
| `pub fn std.text.count(s: str, needle: str) -> u64` | |
| `pub fn std.text.matches_at(s: str, at: u64, needle: str) -> bool` | |
| `pub fn std.text.lower(s: str) -> str` | simple 1:1 Unicode mapping |
| `pub fn std.text.upper(s: str) -> str` | simple 1:1 Unicode mapping |
| `pub fn std.text.ascii_lower(b: u8) -> u8` | also `ascii_upper(b: u8) -> u8`, `is_ascii_digit`, `is_ascii_alpha`, `is_ascii_alnum`, `is_ascii_space`, `is_ascii_hexdigit` |
| `pub fn std.text.parse_u64(s: str) -> u64 fails { std.Malformed, std.Overflow }` | also `parse_i64(s: str) -> i64 fails { std.Malformed, std.Overflow }` |
| `pub fn std.text.from_scalar(c: u32) -> str` | inline 1 scalar; U+FFFD for invalid |
| `pub fn std.text.char_count(s: str) -> u64` | also `is_char_boundary(s, at) -> bool`, `floor_char_boundary(s, at) -> u64`, `scalar_len(lead: u8) -> u64` |
| `pub fn std.text.decode_char(s: str, at: u64) -> std.text.Decoded requires at < s.len && s.is_char_boundary(at)` | `d.c: Char`, `d.len: u64` |
| `pub fn std.text.from_utf8(bs: Vec<u8>) -> str fails { std.Malformed }` | `from_utf8_slice(bytes: [u8]) -> str fails { std.Malformed }`; `from_utf8_lossy(bytes: [u8]) -> str` |
| `pub fn std.text.from_hex(s: str) -> Vec<u8> fails { std.Malformed }` | `to_hex(bs: Vec<u8>) -> str` |

### Building and formatting strings

| Signature |
|---|
| `pub fn std.text.with_capacity(cap: u64) -> str` |
| `pub fn std.text.push(mut s: str, x: str)` (appends without extra argument; dot-call `out.push("x")`) |
| `pub fn std.text.push_ascii(mut s: str, c: std.text.Ascii)` |
| `pub fn std.text.push_byte(mut s: str, b: u8) requires b < 128` |
| `pub fn std.text.push_char(mut s: str, c: std.text.Char)` |
| `pub fn std.text.push_scalar(mut s: str, c: u32)` |
| `pub fn std.text.push_u64(mut s: str, x: u64)` |
| `pub fn std.text.push_i64(mut s: str, x: i64)` |
| `pub fn std.text.push_bool(mut s: str, x: bool)` |
| `pub fn std.text.push_f64(mut s: str, x: f64, decimals: u8) requires decimals <= 18` |
| `pub fn std.text.push_f32(mut s: str, x: f32, decimals: u8) requires decimals <= 18` |
| `pub fn std.text.push_f64_shortest(mut s: str, x: f64)` (e.g. `42.0`, `-0.0`, `1e16`) |
| `pub fn std.text.push_f64_shortest_compact(mut s: str, x: f64)` (`42`, `-0`, `1e16`) |
| `pub fn std.text.push_f32_shortest(mut s: str, x: f32)` |
| `pub fn std.text.push_f64_trimmed(mut s: str, x: f64, decimals: u8) requires decimals <= 18` |
| `pub fn std.text.fmt_f64_fixed(x: f64, decimals: u64) -> str` (clamps decimals to 18) |
| `pub fn std.text.fmt_f32_fixed(x: f32, decimals: u64) -> str` |
| `pub fn std.text.fmt_hex_u64(x: u64, width: u64) -> str` / `fmt_hex_u64_upper(x: u64, width: u64) -> str` |
| `pub fn std.text.push_hex_u64(mut s: str, x: u64, width: u64)` / `push_hex_u64_upper(mut s: str, x: u64, width: u64)` |
| `pub fn std.text.push_u64_pad_start(mut s: str, x: u64, width: u64, fill: std.text.Char)` |
| `pub fn std.text.push_pad_start(mut s: str, x: str, width: u64, fill: std.text.Char)` / `push_pad_end` |
| `pub fn std.text.show<T: std.Show + ?Discard>(x: T) -> str` |
| `pub fn std.text.push_utf8(mut s: str, bytes: [u8]) fails { std.Malformed }` |
| `pub fn std.text.zeroize(mut s: str)` |

`std.text.float` helpers return `()`, have no `needs` or `fails`, and spell non-finite values `NaN`, `inf`, `-inf`. `std.text.fmt_*_fixed` prints non-finite values as `NaN`/`inf`/`-inf` (invalid JSON; guard with `is_finite`).

`std.text.Builder` (`std/text/builder.blood`): `new() -> Builder`, `with_capacity(cap: u64)`, `from_str(s: str)`, `from_bytes(move bytes: std.bytes.Bytes) fails { std.Malformed }`, `push_str(mut b, s: str)`, `push_str_range(...) requires ...`, `push_byte`, `push_char`, `push_u64`, `push_i64`, `push_hex(mut b, x: u64, width: u64, case: std.enc.Case)`, `push_line(mut b, s: str)`, `push_show<T: std.Show + ?Discard>(mut b, x: T)`, `push_utf8`, `push_utf8_lossy`, `to_str(b: Builder) -> str`, `finish(move b: Builder) -> str`, `into_bytes(move b: Builder) -> std.bytes.Bytes`, `view_of(b: Builder) -> [u8]`, `len`, `is_empty`, `clear`, `truncate(mut b, len: u64) requires ...`, `reserve`, `zeroize`.

```blood
pub fn text_demo(s: str) -> u64 { // [check]
    let parts: Vec<str> = s.split(",")
    let trimmed: str = s.trim()
    let found: u64 = try { s.find("x")? } catch { std.NotFound { .. } => 0 }
    let joined: str = std.text.join(parts, "|")
    let _ = joined
    let out: str = ""
    out.push("n=")
    out.push_u64(trimmed.len())
    out.push_f64(1.5, 2)
    out.push_f64_shortest(2.0)
    out.push_f32_shortest(0.1f32)
    out.push_hex_u64_upper(31, 4)
    let fx: str = std.text.fmt_hex_u64_upper(31, 4)
    let f2: str = std.text.fmt_f64_fixed(1.5, 2)
    let lines: Vec<str> = s.lines()
    let r: str = s.replace("a", "b")
    let pair: std.text.Pair = try { s.split_once("=")? } catch { std.NotFound { .. } => std.text.Pair { before: "", after: "" } }
    let _ = pair.before
    let _ = lines.len()
    let _ = fx
    let _ = f2
    let _ = r
    found
}
```

## `Vec<T>` and `Vec` helpers

Prelude type (no import). `v[i]` traps `bounds_check`; `v.get(i)?` clones or fails `NotFound`; `v.get_view(i)` returns `Option<view T>`.

| Signature |
|---|
| `pub fn std.Vec.new<T: ?Discard>() -> std.Vec<T>` |
| `pub fn std.Vec.with_capacity<T: ?Discard>(cap: u64) -> std.Vec<T>` |
| `pub fn std.Vec.with_capacity_default<T: std.Default + ?Discard>(cap: u64) -> std.Vec<T>` |
| `pub fn std.Vec.filled<T>(n: u64, move x: T) -> std.Vec<T>` |
| `pub fn std.Vec.from_fn<T>(n: u64, f: |u64| -> T from { f } fails E) -> Vec<T> fails E` |
| `pub fn std.Vec.len<T: ?Discard>(v: std.Vec<T>) -> u64` |
| `pub fn std.Vec.is_empty<T: ?Discard>(v: std.Vec<T>) -> bool` |
| `pub fn std.Vec.reserve<T: ?Discard>(mut v: std.Vec<T>, spare: u64)` |
| `pub fn std.Vec.push<T: ?Discard>(mut v: std.Vec<T>, move x: T)` |
| `pub fn std.Vec.pop<T: ?Discard>(mut v: std.Vec<T>) -> T fails { std.NotFound }` |
| `pub fn std.Vec.try_pop<T: ?Discard>(mut v: std.Vec<T>) -> std.Option<T>` |
| `pub fn std.Vec.get<T: std.Clone>(v: std.Vec<T>, i: u64) -> T fails { std.NotFound }` |
| `pub fn std.Vec.get_view<T>(v: std.Vec<T>, i: u64) -> std.Option<view T>` |
| `pub fn std.Vec.get_cloned<T: std.Clone>(v: std.Vec<T>, i: u64) -> std.Option<T>` |
| `pub fn std.Vec.set<T>(mut v: std.Vec<T>, i: u64, move x: T) fails { std.NotFound }` |
| `pub fn std.Vec.replace<T: std.Storable>(mut v: std.Vec<T>, i: u64, move x: T) -> T fails { std.NotFound }` |
| `pub fn std.Vec.insert<T>(mut v: std.Vec<T>, i: u64, move x: T) fails { std.NotFound }` |
| `pub fn std.Vec.insert_copy<T: std.Copy>(mut v: std.Vec<T>, i: u64, move x: T) fails { std.NotFound }` |
| `pub fn std.Vec.remove<T: ?Discard>(mut v: std.Vec<T>, i: u64) -> T fails { std.NotFound }` |
| `pub fn std.Vec.remove_copy<T: std.Copy>(mut v: std.Vec<T>, i: u64) -> T fails { std.NotFound }` |
| `pub fn std.Vec.try_remove<T: ?Discard>(mut v: std.Vec<T>, i: u64) -> std.Option<T>` |
| `pub fn std.Vec.swap_remove<T: ?Discard>(mut v: std.Vec<T>, i: u64) -> T fails { std.NotFound }` |
| `pub fn std.Vec.swap<T: ?Discard>(mut v: std.Vec<T>, i: u64, j: u64)` |
| `pub fn std.Vec.clear<T>(mut v: std.Vec<T>)` |
| `pub fn std.Vec.truncate<T>(mut v: std.Vec<T>, len: u64)` |
| `pub fn std.Vec.drop_front<T>(mut v: std.Vec<T>, n: u64)` |
| `pub fn std.Vec.contains<T: std.Eq + ?Discard>(v: std.Vec<T>, x: T) -> bool` |
| `pub fn std.Vec.index_of<T: std.Eq + ?Discard>(v: std.Vec<T>, x: T) -> u64 fails { std.NotFound }` |
| `pub fn std.Vec.slice<T: std.Clone>(v: std.Vec<T>, from: u64, to: u64) -> std.Vec<T>` |
| `pub fn std.Vec.slice_mut<T>(mut v: std.Vec<T>, from: u64, to: u64) -> [T]` |
| `pub fn std.Vec.view_of<T: ?Discard>(v: std.Vec<T>) -> [T]` / `view_of_mut<T>(mut v) -> [T]` |
| `pub fn std.Vec.append<T: std.Clone>(mut v: std.Vec<T>, more: std.Vec<T>)` / `append_move<T>(mut v, move more)` / `append_copy<T: std.Copy>(mut v, more)` |
| `pub fn std.Vec.extend<T, I: std.Iter<T>>(mut v: std.Vec<T>, move it: I)` |
| `pub fn std.Vec.reverse<T: ?Discard>(mut v: std.Vec<T>)` |
| `pub fn std.Vec.dedup<T: std.Eq>(mut v: std.Vec<T>)` / `dedup_by<T>(mut v, same: |T, T| -> bool fails E) fails E` |
| `pub fn std.Vec.retain<T>(mut v: std.Vec<T>, keep: |T| -> bool fails E) fails E` |
| `pub fn std.Vec.sort<T: std.Ord>(mut v: std.Vec<T>)` |
| `pub fn std.Vec.sort_by<T>(mut v: std.Vec<T>, cmp: |T, T| -> std.Ordering fails E) fails E` |
| `pub fn std.Vec.sort_unstable<T: std.Ord>(mut v: std.Vec<T>)` / `sort_unstable_by<T>(mut v, cmp)` |
| `pub fn std.Vec.sort_by_key<T, K: std.Ord>(mut v: Vec<T>, key: |T| -> K from { key } fails E) fails E` |
| `pub fn std.Vec.sort_u64(mut v: Vec<u64>)` |
| `pub fn std.Vec.binary_search<T: std.Ord + ?Discard>(v: std.Vec<T>, x: T) -> u64 fails { std.NotFound }` |
| `pub fn std.Vec.map<T: ?Discard, U: ?Discard>(v: std.Vec<T>, f: |T| -> U from { f }) -> std.Vec<U>` |
| `pub fn std.Vec.filter<T: std.Clone>(v: std.Vec<T>, keep: (T) -> bool) -> std.Vec<T>` |
| `pub fn std.Vec.fold<T: ?Discard, U>(v: std.Vec<T>, move init: U, f: |U, T| -> U from { f }) -> U` |
| `pub fn std.Vec.for_each<T: ?Discard>(v: std.Vec<T>, f: (T) -> ())` |
| `pub fn std.Vec.any<T: ?Discard>(v: Vec<T>, pred: |T| -> bool) -> bool` / `all` / `count(v, pred) -> u64` |
| `pub fn std.Vec.find<T: std.Clone>(v: Vec<T>, pred: |T| -> bool) -> Option<T>` / `find_index(v, pred) -> Option<u64>` |
| `pub fn std.Vec.copy_within<T: std.Copy>(mut v: std.Vec<T>, at: u64, from: u64, count: u64) requires at <= v.len() && count <= v.len() - at && from <= v.len() && count <= v.len() - from` |
| `pub fn std.Vec.insert_top_k<T>(mut v: std.Vec<T>, move cand: T, limit: u64, beats: (T, T) -> bool)` |
| `pub fn std.Vec.push_bytes(mut v: std.Vec<u8>, bytes: [u8])` / `push_byte`, `push_str`, `push_u32_be`, `push_u64_le`, `put_u32_be(mut v, at, x)`, `consume(mut v, count)`, `resize_u8(mut v, new_len, fill)`, `zeroize(mut v)`, `truncate_zeroize(mut v, new_len)` |
| `pub fn std.Vec.zeroed_u8(n: u64) -> Vec<u8>` |
| `pub fn std.Vec.into_empty<T: ?Discard>(move v: std.Vec<T>) -> std.Result<(), std.Vec<T>>` |
| `pub fn std.Vec.new_linear<T: ?Discard>() -> std.Vec<T>` / `push_linear`, `pop_linear`, `len_linear`, `is_empty_linear`, `view_linear`, `drain_with(move v, |move T| -> ())` |

`Vec.items` is the writable slice field used as `v.items.set(i, x)` / `g.counts.items.set(id, c0 + 1)` (`skills/blood/examples/bytes.blood`). `std.Vec.remove_copy`/`insert_copy` preserve order with a bulk shift; plain `remove`/`insert` shift by swaps.

## `Map<K, V>` and `Set<T>`

Prelude types; `K`/`T: std.Eq + std.Hash` for keyed ops. `m.get(k)?` clones or fails `NotFound`; `m.lookup(k)` returns `Option<V>`.

| Signature |
|---|
| `pub fn std.Map.new<K, V>() -> std.Map<K, V>` |
| `pub fn std.Map.with_capacity<K, V>(n: u64) -> std.Map<K, V>` |
| `pub fn std.Map.len<K, V>(m: std.Map<K, V>) -> u64` / `is_empty<K, V>(m) -> bool` / `capacity<K, V>(m) -> u64` |
| `pub fn std.Map.reserve<K, V>(mut m: std.Map<K, V>, additional: u64)` |
| `pub fn std.Map.insert<K: std.Eq + std.Hash, V>(mut m: std.Map<K, V>, move k: K, move v: V)` |
| `pub fn std.Map.remove<K: std.Eq + std.Hash, V>(mut m: std.Map<K, V>, k: K) -> Option<V>` / `shift_remove(...) -> Option<V>` |
| `pub fn std.Map.clear<K, V>(mut m: std.Map<K, V>)` |
| `pub fn std.Map.contains<K: std.Eq + std.Hash, V>(m: std.Map<K, V>, k: K) -> bool` |
| `pub fn std.Map.get<K: std.Eq + std.Hash, V: std.Clone>(m: std.Map<K, V>, k: K) -> V fails { std.NotFound }` |
| `pub fn std.Map.get_cloned<K: std.Eq + std.Hash, V: std.Clone>(m: std.Map<K, V>, k: K) -> std.Option<V>` |
| `pub fn std.Map.lookup<K: std.Eq + std.Hash, V: std.Clone>(m: std.Map<K, V>, k: K) -> std.Option<V>` |
| `pub fn std.Map.get_view<K: std.Eq + std.Hash, V>(m: std.Map<K, V>, k: K) -> std.Option<view V>` |
| `pub fn std.Map.keys<K: std.Clone, V>(m: std.Map<K, V>) -> std.Vec<K>` / `values<K, V: std.Clone>(m) -> std.Vec<V>` |
| `pub fn std.Map.keys_view<K, V>(m: std.Map<K, V>) -> [K]` / `values_view<K, V>(m) -> [V]` / `values_view_mut<K, V>(mut m) -> [V]` |
| `pub fn std.Map.entries<K: std.Clone, V: std.Clone>(m: Map<K, V>) -> Vec<(K, V)>` / `into_entries<K, V>(move m) -> Vec<(K, V)>` |
| `pub fn std.Map.for_each<K, V>(m: Map<K, V>, f: |K, V| -> () fails E) fails E` |
| `pub fn std.Map.for_each_mut<K, V>(mut m: Map<K, V>, f: |K, mut V| -> () fails E) fails E` |
| `pub fn std.Map.modify<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, k: K, f: |mut V| -> () fails E) -> bool fails E` |
| `pub fn std.Map.retain<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, keep: |K, V| -> bool fails E) fails E` |
| `pub fn std.Map.ensure<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, move k: K, move init: V) -> u64` |
| `pub fn std.Map.ensure_default<K: std.Eq + std.Hash, V: std.Default>(mut m: Map<K, V>, move k: K) -> u64` |
| `pub fn std.Map.index_of<K: std.Eq + std.Hash, V>(m: std.Map<K, V>, k: K) -> u64 fails { std.NotFound }` / `index_of_opt(m, k) -> Option<u64>` |
| `pub fn std.Map.put<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, move k: K, move v: V) -> u64` |
| `pub fn std.Map.replace<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, move k: K, move v: V) -> Option<V>` |
| `pub fn std.Map.take_or<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, k: K, move fallback: V) -> V` / `take_or_default` |
| `pub fn std.Map.with_value_mut<K, V>(mut m: Map<K, V>, i: u64, f: |mut V| -> ())` |
| `pub fn std.Map.get_or_insert_with<K: std.Eq + std.Hash, V: std.Clone>(mut m: Map<K, V>, move k: K, make: || -> V fails E) -> V fails E` |
| `pub fn std.Map.update_or_insert<K: std.Eq + std.Hash, V>(mut m: Map<K, V>, move k: K, make: || -> V from { make } fails E, update: |mut V| -> () fails E) -> u64 fails E` |
| `pub fn std.Map.push_entry<K: std.Eq + std.Hash, T>(mut m: Map<K, Vec<T>>, move k: K, move item: T)` / `push_at(mut m, i, move item)`, `pop_at(mut m, i) -> T fails { NotFound }` |

Borrowed-`str` helpers on `Map<str, V>`: `contains_str(m, key)`, `contains_bytes(m, key: [u8])`, `get_str(m, key) -> V fails { NotFound }`, `get_cloned_str`, `lookup_str -> Option<V>`, `lookup_bytes`, `get_view_str -> Option<view V>`, `insert_str_view(mut m, key: view str, move val: V)` (copies only on miss), `ensure_str(mut m, key: view str, move val: V) -> u64`, `index_of_str`, `index_of_str_opt`.
For `Map<Vec<T>, V>`: `index_of_slice(m, k: [T]) -> u64 fails { NotFound }`, `index_of_slice_opt(m, k: [T]) -> Option<u64>`.

`Set<T>`: `Set.new<T>() -> Set<T>`, `mut .insert(move x: T) -> bool`, `mut .remove(T) -> bool`, `.contains(T) -> bool`, `.len() -> u64`, `.items_view() -> [T]`, `shift_remove`, `clear`, `is_empty`, `items`, `contains_str`. Set literal: `let tags: Set<str> = ["ui", "perf"]`.

```blood
pub fn map_demo(items: Vec<str>) -> u64 { // [check]
    let m: Map<str, u64> = Map.new()
    for it in items {
        let old: u64 = m.lookup_str(it) ?? 0
        m.insert_str_view(it, old + 1)
    }
    let v: u64 = try { m.get_str("x")? } catch { std.NotFound { .. } => 0 }
    let _ = m.contains_str("y")
    let _ = m.remove("z")
    let _ = v
    m.len()
}
```

## `std.sys` services

### `std.sys.Fs` (needs `{ std.sys.Fs }`; fallible ops fail `{ std.sys.IoError }`)

Service methods (verbatim from `blood show std.sys.Fs`; `needs { std.sys.Fs }` on callers):

```text
fn read(path: str) -> std.Vec<u8> fails { std.sys.IoError };
fn read_into(path: str, mut into: std.bytes.Bytes) fails { std.sys.IoError };
fn read_text(path: str) -> str fails { std.sys.IoError, std.Malformed };
fn write(path: str, bytes: std.Vec<u8>) fails { std.sys.IoError };
fn list(dir: str) -> std.Vec<std.sys.DirEntry> fails { std.sys.IoError };
fn list_lossless(dir: str) -> std.os.DirListing fails { std.sys.IoError };
fn stat(path: str) -> std.sys.Stat fails { std.sys.IoError };           // lstat: does not follow final symlink
fn stat_fd(fd: std.os.Fd) -> std.sys.Stat fails { std.sys.IoError };   // fstat
fn remove(path: str) fails { std.sys.IoError };
fn rename(from: str, to: str) fails { std.sys.IoError };
fn create_dir_mode(path: str, mode: u32) fails { std.sys.IoError };
fn read_link(path: str) -> str fails { std.sys.IoError };
fn resolve(path: str) -> str fails { std.sys.IoError };
fn exists(path: str) -> bool fails { std.sys.IoError };
fn make_dir_all(path: str) fails { std.sys.IoError };
fn remove_tree(path: str) fails { std.sys.IoError };
fn open(path: str, how: std.sys.OpenHow) -> std.os.Fd from {} fails { std.sys.IoError };
fn read_some(fd: std.os.Fd, mut into: std.bytes.Bytes) -> u64 fails { std.sys.IoError };
fn write_all(fd: std.os.Fd, bytes: [u8]) fails { std.sys.IoError };
fn sync(fd: std.os.Fd, how: std.os.SyncMode) fails { std.sys.IoError };
fn lock(fd: std.os.Fd, how: std.os.FlockMode) fails { std.sys.IoError };
fn size(fd: std.os.Fd) -> u64 fails { std.sys.IoError };
fn read_at(fd: std.os.Fd, at: u64, len: u64, mut into: std.bytes.Bytes) -> u64 fails { std.sys.IoError };
fn write_at(fd: std.os.Fd, at: u64, bytes: [u8]) -> u64 fails { std.sys.IoError };
fn truncate(fd: std.os.Fd, len: u64) fails { std.sys.IoError };
fn temp_seed(leaf: str) -> (i32, u64);
fn copy_file_with(from: str, to: str, opts: std.sys.CopyOptions) -> u64 fails { std.sys.IoError };
fn native_fd(fd: std.os.Fd) -> std.Option<std.sys.NativeFileFd> from { fd };
fn allow_native_child_mutations(_dir: std.os.Fd) -> bool { false };
fn close(move fd: std.os.Fd) fails { std.sys.IoError };
fn open_mode_os(path: std.path.OsPath, how: std.sys.OpenHow, mode: u32) -> std.os.Fd from {} fails { std.sys.IoError };
fn read_into_os(path: std.path.OsPath, mut into: std.bytes.Bytes) fails { std.sys.IoError };
fn write_os(path: std.path.OsPath, bytes: std.Vec<u8>) fails { std.sys.IoError };
fn stat_os(path: std.path.OsPath) -> std.sys.Stat fails { std.sys.IoError };
fn stat_follow_os(path: std.path.OsPath) -> std.sys.Stat fails { std.sys.IoError };
fn exists_os(path: std.path.OsPath) -> bool fails { std.sys.IoError };
fn remove_os(path: std.path.OsPath) fails { std.sys.IoError };
fn rename_os(from: std.path.OsPath, to: std.path.OsPath) fails { std.sys.IoError };
fn link_os(from: std.path.OsPath, to: std.path.OsPath) fails { std.sys.IoError };
fn symlink(_target: str, link: str) fails { std.sys.IoError };
fn create_dir_mode_os(path: std.path.OsPath, mode: u32) fails { std.sys.IoError };
fn sync_dir_os(dir: std.path.OsPath) fails { std.sys.IoError };
fn mmap_ro_os(path: std.path.OsPath) -> std.ReadMap from {} fails { std.sys.IoError };
fn mmap_ro_fd(fd: std.os.Fd) -> std.ReadMap from {} fails { std.sys.IoError };
fn mmap_shm_ro_fd(fd: std.os.Fd) -> std.SharedReadMap from {} fails { std.sys.IoError };
```

Free helpers (from `blood map --sig std/sys/fs.blood` etc.):

- `pub fn std.sys.write_text(path: str, text: str) needs { std.sys.Fs } fails { std.sys.IoError }` - **not** `Fs.write_text`.
- `pub fn std.sys.Fs.copy_file(from: str, to: str) -> u64 needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.create_dir(path: str) needs { std.sys.Fs } fails { std.sys.IoError }` / `create_dir_os(path: std.path.OsPath)`
- `pub fn std.sys.Fs.lstat(path: str) -> std.sys.Stat needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.open_os(path: std.path.OsPath, how: std.sys.OpenHow) -> std.os.Fd needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.read_os(path: std.path.OsPath) -> std.Vec<u8> needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.read_exact_at(fd: std.os.Fd, at: u64, len: u64) -> Vec<u8> needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.read_text_os(path: std.path.OsPath) -> str needs { std.sys.Fs } fails { std.sys.IoError, std.Malformed }`
- `pub fn std.sys.Fs.read_regular_bounded(path: str, max_bytes: u64) -> std.bytes.Bytes needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.Fs.with_lock<R>(path: str, mode: std.os.FlockMode, f: || -> R from { f } fails E) -> R needs { std.sys.Fs } fails { std.sys.IoError, E }`
- `pub fn std.sys.Fs.write_atomic(path: str, bytes: [u8]) needs { std.sys.Fs } fails { std.sys.IoError }` (rename-only) / `write_atomic_os(path: std.path.OsPath, bytes: [u8])`
- `pub fn std.sys.Fs.write_durable(path: str, bytes: [u8], mode: std.os.SyncMode) needs { std.sys.Fs } fails { std.sys.IoError }` / `write_durable_os(path: std.path.OsPath, bytes: [u8], mode: std.os.SyncMode)`
- `pub fn std.sys.Fs.close_quiet(move fd: std.os.Fd) needs { std.sys.Fs }` (also `std.sys.close_quiet(move fd)`)
- `pub fn std.sys.set_file_mode(fd: std.os.Fd, mode: u32) needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.open_flags(how: std.sys.OpenHow) -> i32`
- `pub fn std.sys.Stat.file_id(st: std.sys.Stat) -> Option<std.sys.FileId>`
- `pub fn std.sys.mmap_shm_rw_fd(fd: std.os.Fd) -> std.SharedReadWriteMap needs { std.sys.Fs } fails { std.sys.IoError }`
- `pub fn std.sys.write_at_non_append_fd(fd: std.os.Fd, at: u64, bytes: [u8]) -> u64 needs { std.sys.Fs } fails { std.sys.IoError }`
- `std.sys.OpenHow` variants: `Read`, `ReadNonBlock`, `ReadNonBlockNoFollow`, `WriteOnly`, `ReadWrite`, `ReadWriteCreate`, `ReadWriteCreateNoFollow`, `ReadCreate`, `Truncate`, `Append`, `CreateNew`, `ReadWriteNoFollow`.
- `std.os.SyncMode`: `Ordered`, `Stable`. `std.sys.DirEntry { name: str, kind: std.sys.FileKind, hidden: bool = false }`.

```blood
pub fn fs_demo(src: str, dst: str) -> u8 needs { std.sys.Fs, std.sys.Stdio } { // [check]
    try {
        let text: str = std.sys.Fs.read_text(src)?
        std.sys.write_text(dst, text)?
        let entries: Vec<std.sys.DirEntry> = std.sys.Fs.list(".")?
        let ok: bool = std.sys.Fs.exists(src)?
        let _ = ok
        std.sys.Fs.make_dir_all("out/tmp")?
        if entries.len() > 0 {
            std.sys.Stdio.eprintln(entries[0].name)
        }
        let data: Vec<u8> = std.sys.Fs.read(src)?
        std.sys.Fs.write(dst, data)?
        let raw: std.bytes.Bytes = std.bytes.Bytes.new()
        std.sys.Fs.read_into(src, mut raw)?
        let _ = raw.len()
        0
    } catch { std.sys.IoError { .. } => 1, std.Malformed { .. } => 1 }
}
```

### `std.sys.AtomicFile` (linear; `needs { std.sys.Fs }` on I/O, fallible ops fail `std.sys.IoError`)

```text
pub linear struct std.sys.AtomicFile
pub fn std.sys.AtomicFile.create(path: str, mode: u32) -> std.sys.AtomicFile needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.create_os(path: std.path.OsPath, mode: u32) -> std.sys.AtomicFile needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.write_all(f: std.sys.AtomicFile, bytes: [u8]) needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.borrow_fd(f: std.sys.AtomicFile) -> std.os.BorrowedFd
pub fn std.sys.AtomicFile.temp_path(f: std.sys.AtomicFile) -> std.path.OsPath
pub fn std.sys.AtomicFile.into_parts(move f: std.sys.AtomicFile) -> (std.path.OsPath, std.os.Fd)
pub fn std.sys.AtomicFile.commit(move f: std.sys.AtomicFile) needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.commit_durable(move f: std.sys.AtomicFile, mode: std.os.SyncMode) needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.commit_with(move f: std.sys.AtomicFile, sync: std.Option<std.os.SyncMode>) needs { std.sys.Fs } fails { std.sys.IoError }
pub fn std.sys.AtomicFile.abort(move f: std.sys.AtomicFile) needs { std.sys.Fs }
```

`write_all` borrows `f` (callers must still consume `f` on every path). On any pre-commit failure call `abort(move f)`; on success call `commit(move f)?` or `commit_durable(move f, mode)?`. The handle is linear, so a bare `?` that exits without consuming `f` is rejected (`linear_not_consumed`).

```blood
pub fn atomic_demo(path: str, bytes: [u8]) -> u8 needs { std.sys.Fs } { // [check]
    let f: std.sys.AtomicFile = try { std.sys.AtomicFile.create(path, 0o644)? } catch { std.sys.IoError { .. } => return 1 }
    let ok: bool = try { std.sys.AtomicFile.write_all(f, bytes)?; true } catch { std.sys.IoError { .. } => false }
    if ok {
        try { std.sys.AtomicFile.commit(move f)?; 0 } catch { std.sys.IoError { .. } => 1 }
    } else {
        std.sys.AtomicFile.abort(move f)
        1
    }
}
```

### `std.sys.Stdio` service

```text
pub service std.sys.Stdio {
    fn read_in(mut into: std.bytes.Bytes) -> u64 fails { std.sys.IoError };   // 0 = EOF
    fn write_out(bytes: [u8]) fails { std.sys.IoError };
    fn write_err_bytes(bytes: [u8]) fails { std.sys.IoError };
    fn eprintln(s: str);                                                       // no fails
    fn is_tty(fd: i32) -> bool;
}
pub fn std.sys.Stdio.read_all_bytes(cap: u64) -> std.bytes.Bytes needs { std.sys.Stdio } fails { std.sys.IoError }
pub fn std.sys.Stdio.stdin_stat() -> Option<std.sys.Stat> needs { std.sys.Fs }  // also std.sys.stdin_stat()
pub fn std.sys.stdin_size() -> u64 needs { std.sys.Fs }
```

### `std.sys.Env` service

```text
pub service std.sys.Env {
    fn var(name: str) -> std.Option<str>;
    fn arg(i: u64) -> std.Option<str>;                  // argv[i + 1]; None past last
    fn arg_bytes(i: u64) -> std.Option<std.bytes.Bytes>;
    fn hostname() -> str fails { std.sys.IoError };
}
```

Free env helpers (`needs { std.sys.Env }`, no `fails`):
`pub fn std.sys.home_dir() -> std.Option<str>`, `state_dir()`, `cache_dir()`, `config_dir()` (plus `*_for(flavor: std.path.PathFlavor)`), `temp_dir() -> str`, `env_knob(suffix: str) -> std.Option<str>`, `host_is_windows() -> bool`.

### Args (`std.sys.Args` does not exist)

```text
pub fn std.os.args() -> Vec<str> needs { std.sys.Env }               // skips argv[0]
pub fn std.os.args_bytes() -> Vec<std.bytes.Bytes> needs { std.sys.Env }
pub fn std.os.environ_bytes() -> Vec<std.bytes.Bytes> needs { std.sys.Env }
pub fn std.sys.Env.arg(i: u64) -> Option<str>
pub fn std.sys.Env.arg_bytes(i: u64) -> Option<std.bytes.Bytes>
pub fn std.os.env(name: str) -> str needs { std.os.Libc } fails { NotFound }
pub fn std.os.env_bytes(name: str) -> Option<std.bytes.Bytes> needs { std.os.Libc }
pub fn std.os.print(s: str) needs { std.os.Libc } fails { std.os.Errno }
pub fn std.os.filter(body: |[u8], mut std.bytes.Bytes| -> ()) needs { std.os.Libc } fails { std.os.Errno }
```

```blood
pub fn cli_args() -> Vec<str> needs { std.sys.Env } { // [check]
    std.os.args()
}
```

### `std.sys.Clock` service

```text
pub service std.sys.Clock {
    fn now() -> u64;                                         // monotonic nanoseconds
    fn wall() -> std.time.Timestamp;                         // UTC wall clock
    fn zone_offset(t: std.time.Timestamp) -> i64 fails { std.sys.IoError }; // seconds east of UTC
    fn sleep(d: std.time.Duration);
}
pub layer std.sys.SystemClock: std.sys.Clock
```

Test layers: `std.r#test.FixedClock`, `StepClock`. Auto-supplied to `main`.

```blood
pub fn io_demo() -> u8 needs { std.sys.Stdio, std.sys.Env, std.sys.Clock, std.sys.Fs } { // [check]
    let b: std.bytes.Bytes = std.bytes.Bytes.new()
    try {
        while std.sys.Stdio.read_in(mut b)? > 0 {}
        let home: str = std.sys.Env.var("HOME") ?? "/tmp"
        let first: Option<str> = std.sys.Env.arg(0)
        let t0: u64 = std.sys.Clock.now()
        let wall: std.time.Timestamp = std.sys.Clock.wall()
        std.sys.Clock.sleep(std.time.millis(1))
        let elapsed: u64 = std.sys.Clock.now() - t0
        let _ = elapsed
        let _ = home
        let _ = first
        let _ = wall
        let s: str = b.to_str()?
        std.sys.Stdio.write_out(std.bytes.of_str(s))?
        std.sys.Stdio.write_err_bytes(std.bytes.of_str(s))?
        0
    } catch { std.sys.IoError { .. } => 1, std.Malformed { .. } => 1 }
}
```

## `std.path`

Plain `str` lexical forms are POSIX (`PathFlavor.Posix`); `_in(flavor, ..)` forms take an explicit `std.path.PathFlavor` (`.Posix`, `.Windows`, or `std.path.host_flavor()`).

| Signature |
|---|
| `pub fn std.path.join(base: str, child: str) -> str` |
| `pub fn std.path.join_in(flavor: PathFlavor, base: str, child: str) -> str` |
| `pub fn std.path.parent(p: str) -> str fails { std.NotFound }` / `parent_view(p: str) -> Option<view str>` / `parent_in(flavor, p)` / `parent_view_in` |
| `pub fn std.path.file_name(p: str) -> str fails { std.NotFound }` / `file_name_view(p) -> Option<view str>` / `file_name_in` / `file_name_view_in` |
| `pub fn std.path.extension(p: str) -> str fails { std.NotFound }` / `extension_view(p) -> Option<view str>` / `extension_in` / `extension_view_in` |
| `pub fn std.path.normalize(p: str) -> str` / `normalize_in(flavor, p) -> str` |
| `pub fn std.path.relative(base: str, path: str) -> str` / `relative_in(flavor, base, path) -> str` |
| `pub fn std.path.resolve(path: str) -> str needs { std.sys.Fs } fails { std.sys.IoError }` (symlink-aware) |
| `pub fn std.path.host_flavor() -> PathFlavor` |
| `pub fn std.path.is_abs_in(flavor: PathFlavor, p: str) -> bool` / `is_root_in` / `is_sep_in(flavor, c: u8)` |
| `pub fn std.path.is_under_in(flavor: PathFlavor, path: str, dir: str) -> bool` (no plain `is_under`) |
| `pub fn std.path.split_paths(raw: str) -> std.Vec<str>` / `split_paths_in(flavor, raw)` |
| `pub const ROOTS: [str; 2]` = `["/", "."]` |
| `pub fn std.path.trim_slashes(p: str) -> u64` / `trim_dir_in(flavor, p) -> str` |

`std.path.OsPath` (raw OS bytes, defaults to `host_flavor()`):
`from_str(s: str) -> OsPath`, `from_bytes(b: [u8]) -> OsPath`, `from_owned_bytes(move raw: std.bytes.Bytes) -> OsPath`, `new() -> OsPath`, `with_capacity(cap: u64) -> OsPath`, `view_of(p) -> [u8]`, `len(p) -> u64`, `is_empty`, `is_dash`, `is_absolute`, `is_absolute_in(p, flavor)`, `join(p, seg: [u8]) -> OsPath`, `join_str(p, seg: str) -> OsPath`, `join_path(p, other: OsPath)`, `push(mut p, seg: [u8])`, `push_str(mut p, seg: str)`, `parent(p) -> Option<[u8]>`, `file_name(p) -> Option<[u8]>`, `file_stem(p) -> Option<[u8]>`, `extension(p) -> Option<[u8]>`, `normalize(p) -> OsPath`, `to_str(p) -> str fails { std.Malformed }`, `to_str_lossy(p) -> str`, `display_safe(p) -> str`, `into_bytes(move p) -> std.bytes.Bytes`, `to_cstr(p) -> std.bytes.Bytes fails { std.Malformed }`, `eq_bytes(p, other: [u8]) -> bool`, `starts_with_bytes`, `ends_with_bytes`.

```blood
pub fn path_demo(base: str, child: str, dir: str) -> str { // [check]
    let j: str = std.path.join(base, child)
    let n: str = std.path.normalize(j)
    let rel: str = std.path.relative(base, n)
    let nm: str = try { std.path.file_name(j)? } catch { std.NotFound { .. } => "" }
    let _ = rel
    let _ = nm
    let _ = dir
    n
}
```

## `std.bytes` (Bytes, Writer, Reader, raw endian I/O)

### `std.bytes.Bytes`

Signatures are `std.bytes.Bytes.*` (all borrow `b`, `mut` where listed). Auto-borrows to `[u8]`/`[u8; N]`.

| Signature |
|---|
| `pub fn std.bytes.Bytes.new() -> std.bytes.Bytes` |
| `pub fn std.bytes.Bytes.with_capacity(cap: u64) -> std.bytes.Bytes` |
| `pub fn std.bytes.Bytes.zeroed(len: u64) -> std.bytes.Bytes` |
| `pub fn std.bytes.Bytes.from_vec(move v: Vec<u8>) -> std.bytes.Bytes` |
| `pub fn std.bytes.Bytes.into_vec(move b: std.bytes.Bytes) -> Vec<u8>` / `into_str(move b) -> str fails { std.Malformed }` / `into_buf(move b) -> buf<u8>` |
| `pub fn std.bytes.Bytes.len(b) -> u64` / `is_empty(b) -> bool` / `cap(b) -> u64` |
| `pub fn std.bytes.Bytes.view_of(b) -> [u8]` / `view_range(b, from: u64, to: u64) -> [u8]` / `view_span(b, s: Span) -> [u8]` |
| `pub fn std.bytes.Bytes.slice_mut(mut b, from: u64, to: u64) -> [u8]` |
| `pub fn std.bytes.Bytes.reserve(mut b, spare: u64)` / `grow(mut b, want: u64)` / `clear(mut b)` / `truncate(mut b, len: u64)` |
| `pub fn std.bytes.Bytes.resize(mut b, new_len: u64, fill: u8)` |
| `pub fn std.bytes.Bytes.push_byte(mut b, x: u8)` / `push_bytes(mut b, xs: [u8])` / `push_str(mut b, s: str)` / `push_str_range(mut b, s, from, count)` |
| `pub fn std.bytes.Bytes.push_u64(mut b, x: u64)` / `push_i64(mut b, x: i64)` |
| `pub fn std.bytes.Bytes.push_u16_le(mut b, v: u16)` / `push_u16_be` / `push_u24_le(mut b, v: u32)` / `push_u24_be` / `push_u32_le(mut b, v: u32)` / `push_u32_be` / `push_u64_le(mut b, v: u64)` / `push_u64_be` |
| `pub fn std.bytes.Bytes.put_u16_le(mut b, at: u64, v: u16)` / `put_u16_be` / `put_u24_le` / `put_u24_be` / `put_u32_le` / `put_u32_be` / `put_u64_le` / `put_u64_be` |
| `pub fn std.bytes.Bytes.push_hex(mut b, x: u64, width: u64, case: std.enc.Case)` / `push_hex_decoded(mut b, s: str) -> u64 fails { std.Malformed }` / `push_scalar(mut b, input: u32) -> u64` |
| `pub fn std.bytes.Bytes.to_str(b) -> str fails { std.Malformed }` / `to_str_range(b, from, to) -> str fails { std.Malformed }` / `to_str_ascii(b) -> str fails { std.Malformed }` |
| `pub fn std.bytes.Bytes.consume(mut b, count: u64)` | drops prefix in place; traps `bounds_check` past `len` |
| `pub fn std.bytes.Bytes.copy_within(mut b, dst: u64, src: u64, count: u64)` |
| `pub fn std.bytes.Bytes.copy_from_slice(mut b, at: u64, xs: [u8], from: u64, count: u64)` / `copy_from_str(...)` |
| `pub fn std.bytes.Bytes.zeroize(mut b)` / `truncate_zeroize(mut b, len: u64)` |
| `pub fn std.bytes.Bytes.byte(b, i: u64) -> u8` / `set(mut b, i: u64, v: u8)` |
| `pub fn std.bytes.Bytes.read_from_fd(mut b, fd: std.os.Fd, min_spare: u64) -> u64 needs { std.os.Libc } fails { std.os.Errno }` / `read_from_fd_upto(mut b, fd, max_bytes) -> u64` / `read_at(mut b, raw: i32, at: u64, len: u64) -> u64` |
| `pub fn std.bytes.Bytes.write_spare(mut b, max_add: u64, f: |mut std.bytes.SpareWriter| -> () fails E) -> u64 fails E` |

Free byte helpers:
- `pub fn std.bytes.of_str(s: str) -> Vec<u8>`
- `pub fn std.bytes.to_str(bytes: [u8]) -> str fails { std.Malformed }` / `to_str_ascii(bytes: [u8]) -> str fails { std.Malformed }`
- `pub fn std.bytes.load_u16_le(bytes: [u8], at: u64) -> u16` / `load_u16_be` / `load_u24_le(bytes, at) -> u32` / `load_u24_be` / `load_u32_le` / `load_u32_be` / `load_u64_le` / `load_u64_be`, and signed `load_i16_{le,be}`, `load_i32_{le,be}`, `load_i64_{le,be}` (all trap `bounds_check` unless `len >= width && at <= len - width`; no `load_i24_le`).
- `pub fn std.bytes.store_u16_le(mut b: buf<u8>, at: u64, v: u16)` / `store_u16_be` / `store_u32_le(mut b: buf<u8>, at: u64, v: u32)` / `store_u32_be` / `store_u64_le` / `store_u64_be` - **take `mut b: buf<u8>`** (e.g. `v.into_buf()`).
- `pub fn std.bytes.store_u16_le_slice(mut dst: [u8], at: u64, v: u16)` / `store_u16_be_slice` / `store_u32_le_slice(mut dst: [u8], at: u64, v: u32)` / `store_u32_be_slice` / `store_u64_le_slice` / `store_u64_be_slice` - for `mut [u8]` (e.g. `mut v.view_of_mut()`).
- `pub fn std.bytes.find_byte(buf: [u8], from: u64, to: u64, needle: u8) -> u64 requires from <= to && to <= buf.len` / `find_byte2`, `find_byte3`, `find_non_ascii`, `find(buf, from, to, needle: [u8]) -> u64` (returns `to` on miss; whole-slice `rfind_byte(d: [u8], c: u8) -> Option<u64>`).
- `pub fn std.bytes.find_byte_opt(haystack: [u8], needle: u8) -> Option<u64>` / `find_any2(haystack, a, b) -> Option<u64>`
- `pub fn std.bytes.eq(a: [u8], b: [u8]) -> bool` / `cmp(a, b) -> Ordering` / `starts_with`, `ends_with` / `eq_ignore_ascii_case(bytes, from, to, lit: str) -> bool requires from <= to && to <= bytes.len`
- `pub fn std.bytes.parse_u64(src: [u8], radix: u8, mut at: u64) -> u64 fails { std.Malformed, std.Overflow } requires at <= src.len && radix >= 2 && radix <= 36`
- `pub fn std.bytes.validate_utf8(bytes: [u8]) fails { std.Malformed }`; `is_valid_utf8(bytes: [u8]) -> bool`; `utf8_step(bytes: [u8], i: u64) -> u64 fails { std.Malformed }`; `utf8_safe_prefix_len(bytes: [u8], at: u64) -> u64`; `utf8_rewind_incomplete(bytes: [u8], at: u64) -> u64 requires at <= bytes.len`
- Other `std.bytes` helpers: `count_byte(d: [u8], c: u8) -> u64`, `trim_ascii(d) -> [u8]`, `trim_ascii_start`, `trim_ascii_end`, `is_ascii`, `is_space(c: u8) -> bool`, `next_line(src: [u8], mut at: u64) -> u64 requires at < src.len`, `each_line(src, mut out, line: |[u8], mut std.bytes.Bytes| -> ())`, `filter_str(input: str, body) -> str fails { std.Malformed }`.

### `std.bytes.Reader` (`Copy`, zero-allocation, `std/bytes/cursor.blood`)

```text
pub struct std.bytes.Reader
pub fn std.bytes.Reader.new(bytes: [u8]) -> std.bytes.Reader
pub fn std.bytes.Reader.pos(r: std.bytes.Reader) -> u64
pub fn std.bytes.Reader.remaining(r: std.bytes.Reader) -> u64
pub fn std.bytes.Reader.is_empty(r: std.bytes.Reader) -> bool
pub fn std.bytes.Reader.peek_u8(r: std.bytes.Reader) -> Option<u8>
pub fn std.bytes.Reader.u8(mut r: std.bytes.Reader) -> Option<u8>
pub fn std.bytes.Reader.u16_le(mut r: std.bytes.Reader) -> Option<u16>
pub fn std.bytes.Reader.u16_be(mut r: std.bytes.Reader) -> Option<u16>
pub fn std.bytes.Reader.u32_le(mut r: std.bytes.Reader) -> Option<u32>
pub fn std.bytes.Reader.u32_be(mut r: std.bytes.Reader) -> Option<u32>
pub fn std.bytes.Reader.u64_le(mut r: std.bytes.Reader) -> Option<u64>
pub fn std.bytes.Reader.u64_be(mut r: std.bytes.Reader) -> Option<u64>
pub fn std.bytes.Reader.take(mut r: std.bytes.Reader, n: u64) -> Option<[u8]>
pub fn std.bytes.Reader.skip(mut r: std.bytes.Reader, n: u64) -> Option<()>
```

All reads return `Option`; `.None` leaves the cursor unchanged. `Reader` is `Copy`, so saving a copy bookmarks a position. No LEB128 methods (use `pkg/binfmt`).

### `std.bytes.Writer` (`std/bytes/cursor.blood`)

```text
pub struct std.bytes.Writer
pub fn std.bytes.Writer.new() -> std.bytes.Writer
pub fn std.bytes.Writer.with_capacity(cap: u64) -> std.bytes.Writer
pub fn std.bytes.Writer.len(w: std.bytes.Writer) -> u64
pub fn std.bytes.Writer.is_empty(w: std.bytes.Writer) -> bool
pub fn std.bytes.Writer.push_u8(mut w: std.bytes.Writer, v: u8)
pub fn std.bytes.Writer.push_u16_le(mut w: std.bytes.Writer, v: u16)
pub fn std.bytes.Writer.push_u16_be(mut w: std.bytes.Writer, v: u16)
pub fn std.bytes.Writer.push_u32_le(mut w: std.bytes.Writer, v: u32)
pub fn std.bytes.Writer.push_u32_be(mut w: std.bytes.Writer, v: u32)
pub fn std.bytes.Writer.push_u64_le(mut w: std.bytes.Writer, v: u64)
pub fn std.bytes.Writer.push_u64_be(mut w: std.bytes.Writer, v: u64)
pub fn std.bytes.Writer.push_bytes(mut w: std.bytes.Writer, xs: [u8])
pub fn std.bytes.Writer.push_hex(mut w: std.bytes.Writer, x: u64, width: u64, case: std.enc.Case)
pub fn std.bytes.Writer.view_of(w: std.bytes.Writer) -> [u8]
pub fn std.bytes.Writer.into_vec(move w: std.bytes.Writer) -> Vec<u8>
```

```blood
pub fn bytes_demo() -> u64 { // [check]
    let w: std.bytes.Writer = std.bytes.Writer.with_capacity(16)
    w.push_u8(1)
    w.push_u16_le(2)
    w.push_u32_be(3)
    w.push_u64_le(4)
    w.push_bytes(std.bytes.of_str("hi"))
    let bytes: Vec<u8> = std.bytes.Writer.into_vec(move w)
    let r: std.bytes.Reader = std.bytes.Reader.new(bytes)
    let a: Option<u8> = r.u8()
    let b: Option<u32> = r.u32_be()
    let _ = a
    let _ = b
    let v: Vec<u8> = std.Vec.zeroed_u8(8)
    std.bytes.store_u32_be_slice(mut v.view_of_mut(), 0, 7)
    let x: u32 = std.bytes.load_u32_be(v.view_of(), 0)
    let out: buf<u8> = v.into_buf()
    std.bytes.store_u32_le(mut out, 0, 9)
    let _ = x
    std.bytes.Writer.len(std.bytes.Writer.new())
}
```

## `std.num`, `std.f32`, `std.f64`

### `std.num` (parsing, generic min/max/clamp)

| Signature |
|---|
| `pub fn std.num.parse_u64(s: str) -> u64 fails { std.Malformed, std.Overflow }` / `parse_u32`, `parse_u16`, `parse_u8` |
| `pub fn std.num.parse_i64(s: str) -> i64 fails { std.Malformed, std.Overflow }` / `parse_i32`, `parse_i16`, `parse_i8` |
| `pub fn std.num.parse_f64(s: str) -> f64 fails { std.Malformed }` (accepts `inf`/`infinity`/`nan`; out-of-range rounds to infinity/zero) |
| `pub fn std.num.parse_f64_bytes(bytes: [u8]) -> f64 fails { std.Malformed }` |
| `pub fn std.num.parse_f32(s: str) -> f32 fails { std.Malformed }` / `parse_f32_bytes(bytes: [u8]) -> f32 fails { std.Malformed }` |
| `pub fn std.num.parse_u64_radix(s: str, radix: u8) -> u64 fails { std.Malformed, std.Overflow } requires radix >= 2 && radix <= 36` / `parse_i64_radix` |
| `pub fn std.num.parse_bool(s: str) -> bool fails { std.Malformed }` |
| `pub fn std.num.min<T: std.Ord>(move a: T, move b: T) -> T` / `max<T: std.Ord>(move a: T, move b: T) -> T` |
| `pub fn std.num.clamp<T: std.Ord>(move x: T, move lo: T, move hi: T) -> T` |
| `pub fn std.num.digit_value(b: u8) -> u8` |
| `pub fn std.num.by_key<T, K: std.Ord>(a: T, b: T, key: |T| -> K) -> Ordering` |

`std.num.min/max/clamp` on two bare literals need a type argument: `std.num.min<u64>(3, 4)`. On ties (including signed zeros) they return the first operand; with one NaN they return the numeric operand.

### `std.f64` / `std.f32` (pure Blood, no `needs`, zero allocation; callable as paths or methods)

```text
// std/num.blood (intrinsics):
pub fn std.f64.abs(x: f64) -> f64
pub fn std.f64.sqrt(x: f64) -> f64
pub fn std.f64.from_bits(x: u64) -> f64          // std.f32.from_bits(x: u32) -> f32
pub fn std.f64.to_bits(x: f64) -> u64            // std.f32.to_bits(x: f32) -> u32
pub fn std.f64.to_f32(x: f64) -> f32             // std.f32.to_f64(x: f32) -> f64
pub fn std.f64.to_i64(x: f64) -> i64             // to_i32/to_i16/to_i8/to_u64/to_u32/to_u16/to_u8; to_i32_sat/to_u32_sat
pub const std.f64.SIGN: u64; pub const std.f64.INF: u64      // bit patterns; f32 counterparts are u32
// std/math.blood:
pub const std.f64.PI: f64;          pub const std.f64.TAU: f64
pub const std.f64.E: f64;           pub const std.f64.EPSILON: f64
pub const std.f64.HALF_PI: f64;     pub const std.f64.INV_PI: f64
pub const std.f64.INFINITY: f64;    pub const std.f64.NEG_INFINITY: f64;  pub const std.f64.NAN: f64
pub fn std.f64.is_nan(x: f64) -> bool
pub fn std.f64.is_infinite(x: f64) -> bool
pub fn std.f64.is_finite(x: f64) -> bool
pub fn std.f64.clamp(x: f64, lo: f64, hi: f64) -> f64 requires lo <= hi
pub fn std.f64.copysign(x: f64, y: f64) -> f64
pub fn std.f64.min(a: f64, b: f64) -> f64          // -0.0 for min on opposite signed zeros
pub fn std.f64.max(a: f64, b: f64) -> f64          // +0.0 for max
pub fn std.f64.lerp(a: f64, b: f64, t: f64) -> f64
pub fn std.f64.rem_euclid(x: f64, rhs: f64) -> f64
pub fn std.f64.signum(x: f64) -> f64
pub fn std.f64.smoothstep(edge0: f64, edge1: f64, x: f64) -> f64
// std/math_trig.blood:
pub fn std.f64.sin(x: f64) -> f64
pub fn std.f64.cos(x: f64) -> f64
pub fn std.f64.tan(x: f64) -> f64
// std/math_atan.blood:
pub fn std.f64.acos(x: f64) -> f64
pub fn std.f64.asin(x: f64) -> f64
pub fn std.f64.atan(x: f64) -> f64
pub fn std.f64.atan2(y: f64, x: f64) -> f64
pub fn std.f64.hypot(x: f64, y: f64) -> f64
// std/math_exp.blood:
pub fn std.f64.exp(x: f64) -> f64
pub fn std.f64.exp2(x: f64) -> f64
pub fn std.f64.ln(x: f64) -> f64
pub fn std.f64.log2(x: f64) -> f64
pub fn std.f64.log10(x: f64) -> f64
pub fn std.f64.pow(x: f64, y: f64) -> f64
pub fn std.f64.cbrt(x: f64) -> f64
// std/math_round.blood:
pub fn std.f64.floor(x: f64) -> f64
pub fn std.f64.ceil(x: f64) -> f64
pub fn std.f64.round(x: f64) -> f64          // halfway away from zero (2.5 -> 3.0, -2.5 -> -3.0)
pub fn std.f64.trunc(x: f64) -> f64
pub fn std.f64.fract(x: f64) -> f64
```

**There is no `std.f64.log`**; use `ln`, `log2`, or `log10`. `std.f32.*` mirrors every function above with `f32` (`std.f32.hypot`, `std.f32.fma` is SIMD only, not scalar). Constants `std.f32.SIGN`/`INF` are `u32` bit patterns while `std.f32.INFINITY`/`NEG_INFINITY`/`NAN` are `f32` values. For `f64`, `std.Hash.hash(x) -> u64` canonicalizes signed zeros/NaN; `x.to_bits() -> u64` preserves exact IEEE bits.

```blood
pub fn num_demo(s: str) -> f64 { // [check]
    let u: u64 = try { std.num.parse_u64(s)? } catch { std.Malformed { .. } => 0, std.Overflow { .. } => 0 }
    let i: i64 = try { std.num.parse_i64(s)? } catch { std.Malformed { .. } => 0, std.Overflow { .. } => 0 }
    let f: f64 = try { std.num.parse_f64(s)? } catch { std.Malformed { .. } => 0.0 }
    let mn: u64 = std.num.min<u64>(u, 10)
    let mx: f64 = std.num.max<f64>(f, 1.0)
    let cl: f64 = std.num.clamp<f64>(f, 0.0, 1.0)
    let _ = mn
    let _ = cl
    let z: f64 = mx.abs()
    let sq: f64 = z.sqrt()
    let sn: f64 = sq.sin()
    let cs: f64 = sn.cos()
    let tn: f64 = cs.tan()
    let pw: f64 = tn.pow(2.0)
    let ex: f64 = pw.exp()
    let lg: f64 = ex.ln()
    let fl: f64 = lg.floor()
    let ce: f64 = fl.ceil()
    let rd: f64 = ce.round()
    let fin: bool = rd.is_finite()
    let _ = i
    if fin { rd } else { 0.0 }
}

pub fn f32_demo(x: f32) -> f32 { // [check]
    let a: f32 = std.f32.abs(x)
    let s: f32 = a.sqrt()
    let v: f32 = std.f32.sin(s) + std.f32.cos(s) + std.f32.tan(s)
    std.f32.clamp(v, 0.0, 1.0)
}
```

## `std.hash` (`std/hash.blood`, `std/hash_fast.blood`)

| Signature | Notes |
|---|---|
| `pub fn std.hash.blake3(bytes: [u8]) -> [u8; 32]` | one-shot cryptographic hash |
| `pub fn std.hash.blake3_keyed(key: [u8; 32], bytes: [u8]) -> [u8; 32]` | |
| `pub fn std.hash.blake3_derive_key(context: str, material: [u8]) -> [u8; 32]` | |
| `pub struct std.hash.Blake3` | streaming: `Blake3.new() -> Blake3`, `update(mut h, bytes: [u8])`, `finish(h: Blake3) -> [u8; 32]`, `finish_into(h: Blake3, mut out: [u8])`, `reset(mut h)`, `keyed(key: [u8; 32]) -> Blake3`, `derive_key(context: str) -> Blake3`, `volatile_zero(mut h)` |
| `pub fn std.hash.crc32(d: [u8]) -> u32` | IEEE CRC-32 (`0xEDB88320`) |
| `pub fn std.hash.crc32_from(crc: u32, d: [u8]) -> u32` | streaming |
| `pub fn std.hash.crc32c(d: [u8]) -> u32` / `crc32c_from(crc: u32, d: [u8]) -> u32` | Castagnoli CRC-32C |
| `pub fn std.hash.fnv1a(d: [u8]) -> u64` | **64-bit** FNV-1a |
| `pub fn std.hash.fnv1a_from(start: u64, d: [u8]) -> u64` | streaming |
| `pub fn std.hash.fnv1a32(d: [u8]) -> u32` / `fnv1a32_from(start: u32, d: [u8]) -> u32` | 32-bit; start from `std.hash.FNV32_BASIS` |
| `pub fn std.hash.xxh64(data: [u8], seed: u64) -> u64` | |
| `pub fn std.hash.wyhash(bytes: [u8], seed: u64) -> u64` / `wymix(a: u64, b: u64) -> u64` / `mix64(x: u64) -> u64` | |
| `std.hash.Fnv64` | `new() -> Fnv64`, `update(mut h, bytes: [u8])`, `finish(h) -> u64` |
| `std.hash.Xxh64` | `new(seed: u64)`, `update(mut h, data: [u8])`, `finish(h) -> u64` |
| `std.hash.WyHash` | `new(seed: u64)`, `update(mut h, bytes: [u8])`, `finish(h) -> u64` |
| constants | `std.hash.FNV_BASIS: u64`, `FNV_PRIME: u64`, `FNV32_BASIS: u32`, `FNV32_PRIME: u32`, `BLAKE3_CHUNK_LEN: u64` |

`std.crypto.sha256(data: [u8]) -> [u8; 32]` is in `std.crypto` (not `std.hash`).

```blood
pub fn hash_demo(d: [u8]) -> u64 { // [check]
    let h: [u8; 32] = std.hash.blake3(d)
    let c: u32 = std.hash.crc32(d)
    let c2: u32 = std.hash.crc32c(d)
    let f: u64 = std.hash.fnv1a(d)
    let f32v: u32 = std.hash.fnv1a32(d)
    let x: u64 = std.hash.xxh64(d, 0)
    let _ = h
    let _ = c
    let _ = c2
    let _ = f32v
    let _ = x
    f
}
```

## `std.compress` (namespaces `zstd`, `gzip`, `deflate`)

```text
// std/compress/zstd.blood + zstd/encode.blood + zstd/decode.blood
pub fn std.compress.zstd.compress(input: [u8]) -> Vec<u8>
pub fn std.compress.zstd.compress_into(input: [u8], mut out: Vec<u8>) -> u64