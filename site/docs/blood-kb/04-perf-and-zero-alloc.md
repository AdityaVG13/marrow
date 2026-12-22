# Performance and zero-allocation patterns in Blood

This page collects the fast path for Blood programs on native hosts: proving zero heap allocations, shaping code for inlining, sizing buffers up front, building large outputs without quadratic work, reading and writing bytes without copies, and choosing build flags and `check`/`test` switches for a tight edit loop. Sources: `docs/ref/references/{perf,bytes,cookbook,traps,language,std}.md`, `docs/ref/blood-defaults.md`, `docs/ref/SKILL.md`. Where a claim was exercised with the `0.0.13` compiler it is marked **verified**.

## Zero-allocation budgets: `@budget(max_heap_allocs: 0)`

`@budget` attaches to a function or test and enforces runtime counters on the native backend:

| Key | Trap on native | Notes |
|---|---|---|
| `max_steps` | `step_budget_exceeded` | Also suppresses automatic inlining; VM default `50M` |
| `max_heap_allocs` | `heap_budget_exceeded` | Counts heap allocations only; `provide { std.mem.Arena }` region memory does not charge the heap budget |
| `max_buffer_copies` | `buffer_copy_budget_exceeded` | Counts writes that copy a heap block (for example a write through a shared/aliased owner) |

Rules and syntax:

- **Colon syntax is canonical:** `@budget(max_heap_allocs: 0)`. Legacy `=` is still accepted (for example `@budget(max_heap_allocs = 0)`).
- **Put runtime budgets on a private test wrapper, not on a production hot leaf.** A budget frame emits a thread-local deadline save/restore. A statically heap-clean single-unit leaf whose callees are all clean emits no frame and stays eligible for automatic inline hints. Calling an external or cross-unit helper forces a TLS/TLV frame and suppresses automatic `inlinehint`/`alwaysinline` on the budgeted function. Keep the hot function unannotated and wrap it in a private `@budget(...)` helper called by the test.
- **A trap is not a failure.** `try { ... } catch { ... }` cannot catch a budget trap. In `blood test` a budget trap shows as `fail cases=1: blood trap: heap_budget_exceeded in <std.rt>` (native binary exit `101`).
- **Cloning inline or static text does not allocate.** A `str` literal or an SSO `str` (up to 23 bytes) cloned inside a zero-alloc budget passes; cloning a heap-backed `str` traps. **verified** with a budgeted `s.clone()`: static literal passed, heap string (built with `s.push(...)`) trapped `heap_budget_exceeded`.
- **`@export` / `@c_fn(..., signal_safe: true)` forbid `@budget`** (`extern_signature`).

Layout facts that make zero-alloc writing possible: on 64-bit hosts `buf<T>` is a 24-byte `{ ptr, len, cap }`, `Vec<T>` wraps one buffer, `Map` holds five plus a growth counter, and `str` is 24 bytes with up to 23 bytes stored inline. Memory is Zero-RC: one owner, no refcount; a read parameter borrows, `.clone()` makes a second owner.

## Shaping with `@inline`, `@inline(always)`, and `@cold`

- **`@inline`** (or `@inline()`) emits LLVM `inlinehint` (soft hint). **`@inline(always)`** emits `alwaysinline`. Only those two forms are accepted; other arguments, duplicate `@inline`, and pairing either with `@cold` are rejected at resolve.
- **`@cold`** outlines rarely taken slow or error paths (`cold noinline`). It cannot combine with `@inline`.
- **Split fast and slow paths.** Never put `@inline` on a whole compare-and-swap, map `put`, or slow probe. Make a tiny `@inline` fast path and a separate `@cold` outlined slow path (for example `seek` / `seek_slow` in `std/map.blood`).
- **Release inlining tiers (compiler behavior):** in release builds only eligible `@inline(always)` leaves and soft `@inline` bodies of ≤ 14 weighted ops join the uncapped pool; larger soft `@inline` hints outrank unmarked leaves in the Tier-1 pool (≤ 40 weighted ops) and bypass the minimum call-site gate with a 2× benefit multiplier in Tier 2. Adding soft `@inline` to a small leaf selects `inlinehint` instead of automatic Tier-0 or array-place `alwaysinline`.
- **Flat derives beat manual methods for most types:** `@derive(Eq, Ord)` is tag-first (distinct tags decide in constant time, narrowest unsigned tag scalar, zero indirect jumps). Hand-written `@inline(always)` `Eq`/`Hash` is only needed for tiny (≤ 64 B) hot leaves evicted across shards.
- **Never annotate a budgeted function with `@inline` and expect automatic inlining of its callees** - a heap-charging budget frame suppresses automatic `inlinehint`/`alwaysinline`.
- **Verify with `blood profile ENTRY --fn SUBSTR --asm`** rather than assuming a hint won.

## Pre-allocation and buffer reuse

| API | What it does |
|---|---|
| `Vec.with_capacity<T>(n)` | Allocates room for at least `n` items, `len() == 0`; write `Vec.with_capacity<Line>(8)` when nothing else fixes `T` |
| `v.reserve(spare)` | Reserves additional capacity without changing `len()` |
| `std.VecDeque.with_capacity(n)` | Same for the deque; still grows on push |
| `std.bytes.Bytes.with_capacity(cap)` | Pre-sized byte buffer; `0` allocates nothing; regular file reads already preallocate, pipes/sockets should reserve explicitly |
| `Bytes.zeroed(n)` / `Vec.zeroed_u8(n)` | Initialized `0..n` storage for FFI destinations; `with_capacity` alone leaves `len == 0`, so `slice_mut(0, n)` traps `bounds_check` |
| `v.clear()` / `v.truncate(0)` / `b.clear()` | Drop elements/bytes and keep capacity for the next round |
| `b.resize(new_len, fill)` / `v.resize_u8(new_len, fill)` | Grow initializes the new suffix with `fill`; shrink keeps capacity |
| `Bytes.write_spare(max_add, \|mut w: std.bytes.SpareWriter\| { ... })` | Reserves up to `max_add` bytes without zero-filling. Commit happens on `()` return; an error or exit before commit restores the prior length. Exceeding `max_add` traps `bounds_check`. Writer ops: `push_bytes` (inline), `push` (single byte), `fill`, `remaining`, overlap-safe `copy_within` (supports LZ77-style repeat when `dist < count`) |
| `Vec.write_spare_u8(max_add, \|mut w\| -> u64 ...)` | Same idea for `Vec<u8>` |
| `v.write_zeroed_u8(max_add, \|mut dst\| -> u64)` | Zeroed append slice, commits returned prefix `n`, restores length on failure, traps if `n > max_add` |
| `Bytes.into_vec(move b)` / `Bytes.from_vec(move v)` | Transfer backing storage with zero copy |
| `b.consume(count)` | Removes a prefix in place; full consume is O(1) and keeps capacity |
| `b.put_u32_be(at, v)` / `copy_from_slice(at, xs, from, count)` | In-place backpatching **within** `0..len` (capacity alone is not enough; traps `bounds_check`) |

**verified:** `@budget(max_heap_allocs: 0)` wrapper calling `Bytes.push_str`/`push_u64`/`push_byte` into a `Bytes.with_capacity` buffer passed; `Bytes.write_spare(5, |mut w| { w.push_bytes(b"abc"); w.push('d') })` committed 4 bytes (`"abcd"`) with `SpareWriter.push` taking the byte/char directly (there is no `SpareWriter.push_byte`).

Rules:

- **Reuse one buffer; do not replace a working `Vec`/`Bytes` with `T.new()` each iteration** (`loop_transient_buffer` lint) - that discards reserved capacity.
- **Borrow before cloning:** `v[i]` or `v.get_view(i)` instead of `v.get(i)` (clones on a hit); `m.get_view(k)` / `m.get_view_str(key)` instead of `m.get(k)`; `v.retain` instead of `v.filter`; `m.into_entries()` instead of `m.keys()`; `Vec.append_move(move more)` steals in O(1) when the target is empty (skip `with_capacity` on the target), `Vec.append_copy` bulk-copies `std.Copy` items, and plain `Vec.append` clones each item.
- **Preallocate state and output buffers, warm up, then `rewind()`/`reset()`** before snapshotting `std.perf.heap_allocs()`, `heap_bytes()`, and `buffer_copies()` across the hot pass.

## Building large strings and buffers without O(N²) work

- **Use `std.bytes.Bytes` as the output builder.** `push_byte`, `push_bytes(d[a..b])`, `push_str(s)`, `push_u64`, `push_hex(n, width, std.enc.Case.Lower)` append in place and amortize growth (zero temporary strings).
- **Avoid `std.text.push_u64` / format literals in hot loops.** `str.push` appends in place when uniquely owned (`StrPush`, O(log n) allocations), but `push_u64` can copy through a temporary inline string and format literals allocate; `push_char` appends ASCII directly. Build hot output in `Bytes` and convert once at the boundary (`to_str` validates and copies; `into_str(move b)` validates and transfers nonempty storage without copying). `std.text.fmt_hex_u64` returns an owned `str`; `Bytes.push_hex` writes directly into the buffer.
- **Compute exact encoded lengths before `write_spare`** (for example 2 vs 6 bytes per JSON escape) and check `w.remaining()` before writing an opening quote or switching to a fallback chunk, so a partial token is never committed.
- **Frame length-prefixed writes** by saving `let at = out.len()`, appending placeholder `out.push_u32_be(0)`, writing payload, then `out.put_u32_be(at, length)`.
- **Copy in bulk:** `push_bytes(d[a..b])` instead of per-byte loops; `std.slice.copy_bytes(mut dst, src)` copies `min(len)` bytes between non-overlapping slices; `v.copy_within(at, from, count)` / `std.slice.copy_within` / `Bytes.copy_within` handle overlapping ranges.
- **Key low-cardinality byte data without per-line `str` allocation:** `Map<Vec<u8>, V>` with `m.index_of_slice_opt(data[a..b])`, update hits with `m.with_value_mut(idx, |mut v| ...)`, copy the key only on a miss (`skills/blood/examples/byte_keys.blood`). For `Map<str, V>`, use `lookup_str`, `get_view_str`, and `insert_str_view` (copies only on a miss).

Quadratic-work checklist:

- Do not sort or insertion-sort a growing index after every insert; accumulate unsorted or index with a `Map`, then sort once at the ordered output boundary.
- Replace `Vec.contains` / linear membership scans over growing lists with a `Map`/`Set` (or `index_of_slice` for byte keys).
- Do not replay a full history log inside a bulk loop; replay once and apply the batch.
- Replace `Vec.remove(0)` in a loop (O(n) tail shift) with `std.VecDeque.pop_front`, a read cursor, or `v.reverse()` + `v.pop()`.
- Do not deep-clone heap buffers inside loops; move them or restructure so one owner is written in place.
- For many small frames, advance a read cursor and compact periodically instead of `consume`-ing every frame.

## `u8` byte loops versus `str` slicing

- **Coerce an owned `str` to `[u8]` once:** `let d: [u8] = s` at function entry. Repeated `s.byte(i)` (`StrByte`) emits an SSO tag decode per operation; the coercion emits `StrLen` + `SliceSub` and optimizes to a `{ ptr, i64 }` slice. Read`[u8]` parameters (or take `[u8]` / `view str` directly) in the first place.
- **A slice borrows; `to_owned()` owns.** `d[a..b]` on `[u8]` or `str`, `b.view_of()`, and `v.view_of_mut()` borrow storage; slicing an inline `str` can copy its bytes inline. `str` is UTF-8 text with no `b'x'` byte literal; byte-string literals `b"BLD2\x00\n"` are fixed `[u8; N]` arrays that borrow directly to `[u8]` (and auto-borrow to read `[u8]` parameters).
- **Use the SIMD-backed scanners:** `std.bytes.find_byte(d, from, to, b)`, `find_byte3(d, from, to, a, b, c)`, `find_non_ascii(d, from, to)`, `find(d, from, to, needle)` require `from <= to <= d.len()` and return an absolute `u64` offset or `to` (miss). `rfind_byte(d, c)` returns `Option<u64>`. `utf8_safe_prefix_len` clamps chunk boundaries; `validate_utf8(d)` validates without allocating.
- **Vectorize wide scans** with `std.simd.u8x{16,32,64}` (`load_slice`/`store_slice`, `load_tail`, `swizzle`, `bitmask()` on `boolx{16,32,64}`) and drain set bits with `trailing_zeros()` and `m = m & (m - 1)`. Prefer explicit `2× u8x32` with `boolx32.bitmask()` (`vpmovmskb`) over `u8x64` on `x86-64-v3`; `boolx64.bitmask()` is split into two 32-lane halves to avoid `<64 x i1>` scalarization. Inspect with `blood profile ENTRY --fn SUBSTR --asm`.
- **Table lookups:** `std.simd.u8x*.swizzle` does 16-byte lane-local table lookups (`index[i] < 16`, else `0`); replicate the table per 16-byte group when widening to 32/64 lanes.
- **Raw I/O stays on `[u8]`:** `std.sys.Fs.read_text` fails `Malformed` on non-UTF-8; `Fs.read_into(path, mut data)?` appends raw bytes (clear first to replace), `Stdio.write_out(out)?` / `write_err_bytes(out)?` write raw bytes without adding a newline, and `std.os.filter` gives your callback `(d: [u8], mut out: Bytes)`. Decode non-UTF-8 slices with `std.text.from_utf8_lossy(bytes)`.

## Zero-copy lexer and parser spans

- **Parse over one borrowed `[u8]` (or `str`) source buffer.** Tokens and AST nodes store `{ start: u64, end: u64 }` offsets (half-open) into that buffer, not owned `str`/`Vec<u8>` copies. `std.bytes.Span` exists for byte spans; use it or your own span struct.
- **Cursor without allocation:** `std.bytes.Reader.new(bytes)` is a `Copy` borrowed cursor with `u8()`, `u{16,32,64}_{le,be}()`, `take(n) -> Option<[u8]>`, `skip(n) -> Option<()>`, `pos()`, `remaining()`, `peek_u8()` (no `needs`/`fails`; `.None` leaves the cursor unchanged). Saving a copy bookmarks a position for speculative parsing; `take(n)` borrows a slice, so finish with it before advancing the reader again. `std.bytes.Writer.new()` / `with_capacity(cap)` is the matching encoder (`push_u8`, `push_u{16,32,64}_{le,be}`, `push_bytes`, `push_hex`, `into_vec()`).
- **`pkg/binfmt`** provides `binfmt.SpanCursor.new(bytes)` with `read_uleb128(mut c)` / `read_sleb128(mut c)` (`Option<u64>`/`Option<i64>`; may advance before returning `.None`, and `SpanCursor` is `Copy` for backtracking) plus `binfmt.ByteSink.new()` with `push_uleb128` / `push_sleb128`. `bind.Pack` uses canonical unsigned varints and ZigZag instead.
- **Lifetime and aliasing:** a `[T]` or `view T` does not extend its lender's lifetime; a slice obtained from a buffer is invalidated by a conflicting write or move (`change_under_view`, `live_view`). Keep the source buffer immutable for the whole parse, or copy out owned values at the boundary.
- **Do not hold spans across compaction:** `consume` moves the tail, so rebase or discard saved byte offsets; a streaming parser can instead keep a cursor and only compact periodically.
- **Intern or index repeated tokens:** map byte slices with `index_of_slice_opt` + `insert(word.to_vec(), id)` only on a miss, and store `u32` intern IDs in nodes rather than `str`.
- **Lexer pattern in `pkg/syntax`:** zero-C stateful line lexer; reuse one `Vec<syntax.Span>` and call `syntax.lex_line(mut lexer, line, mut spans)` per line; each call clears `spans` and emits contiguous half-open byte spans. The scanner allocates nothing; only `spans` grows.

## Arena indexing with `u32`/`u64`

- **Use `std.arena.Arena<Id, T>`** (`std/arena.blood`) instead of raw `Vec` wrappers for ASTs, symbol tables, and graph nodes. Implement `std.arena.Ordinal` (`of(value: u64) -> Self from {}`, `index(id: Self) -> u64`); `std.arena.narrow_u32` checks `u32` IDs.
- **API:** `new`, `with_capacity`, `filled`, `from_vec`, `alloc(move value) -> Id`, `get_view(id) -> Option<view T>` (no `Clone`; `get`/`at` clone), `set` (fails `NotFound`) / `set_at`, `ensure_for(id, fill)`, `clear()`, `truncate(len)`.
- **Prefer typed index newtypes over raw `u64`.** A 4-byte `u32` ID halves ID memory and cache traffic versus `u64`; keep `u64` for counts, byte offsets, and lengths. Store IDs in nodes and resolve through `arena.get_view(id)` at visit time.
- **`provide { std.mem.Arena } { ... }` (formerly `region`)** is scratch memory for slices such as `std.slice.new`. It does not charge `max_heap_allocs`. Slices allocated inside the block cannot escape (even inside a struct or through an outer `mut` parameter; `region_escape_return`): return a scalar or owned buffer instead. A helper can declare `needs { std.mem.Arena }` and lend a slice to its caller; slices borrowed from an outer lender can outlive the inner block.
- **Zero-copy `const` tables:** indexing a read-only `const TABLE: [u8; N] = ...` emits a direct `.rodata` GEP behind the bounds check.

## Bit packing and compact values

- **Integer narrowing keeps the low bits and never traps** (`x.to_u8()`, `x.to_u32()`, ...): same-width conversions preserve the bit pattern; widening sign-extends signed sources and zero-extends unsigned sources, and `to_*` between integer types is unchecked.
- **Pack fields into a `u64`** with shifts and masks, and unpack with `>>` plus narrowing (`>>` is logical on unsigned, arithmetic on signed). **verified:** `tag.to_u64() | (a.to_u64() << 8) | (b.to_u64() << 40)` round-trips a `u8` tag and two `u32` fields through `x.to_u8()` and `((x >> 8) & 0xffffffffu64).to_u32()`.
- **Extract a signed field in the low `bits` of a `u32`** (`1 <= bits <= 32`): `let sh: u32 = 32 - bits` then `(x << sh).to_i32() >> sh.to_i32()`.
- **Rotates** `x.rotate_left(n)` / `rotate_right(n)` accept the same signed/unsigned width as `x`, reduce counts modulo the bit width without trapping, and a negative signed count rotates the opposite way.
- **Use the narrowest unsigned tag scalar** for enums (what `@derive(Eq, Ord)` emits) and a payload enum rather than parallel bool flags. `size_of`/`align_of` and `@repr(C, nopad)` let you check layout explicitly.
- **Wasm slice return packing (example ABI):** an `@export` can return a 32-bit pointer and count packed in a `u64` (received in JS as `BigInt`), or return `std.ffi.Ptr<u8>` and write the count through a `mut u32`. Packing an address does not extend allocation lifetime; rebuild `TypedArray` views after `memory.grow` or any mutation that can move/free the buffer.
- **Buffer copy accounting:** `@budget(max_buffer_copies: 0)` traps at a copying write; `blood profile --alloc` lists exact cross-thread `heap_allocs`/`heap_bytes`/`buffer_copies` plus top runtime sites. `std.bytes.SpareWriter`, `copy_within`, and unique-owner writes avoid hidden copies.

## `f32` versus `f64`

- **Use `f32` for bulk numeric kernels** (audio, DSP, shaders, image processing): half the memory and cache footprint, twice the vector lanes per SIMD register (`u8x`/`f32x` width), and cheaper on Apple Silicon NEON and `x86-64-v3` AVX2. Use `f64` for accumulators, coordinate/geometry math where cancellation matters, and API boundaries that demand double precision; do not mix widths inside a loop without a deliberate cast.
- **Library functions are per-type:** `std.f32.{sqrt,abs,floor,ceil,sin,cos,hypot,min,max}` and `std.f64.*`. `std.num.min`/`max` are generic over `std.Ord` (NaN returns the other operand; for signed-zero-aware extrema use the typed `std.f32.{min,max}` / `std.f64.{min,max}`).
- **Float-to-integer casts saturate and never trap:** `to_i8()`–`to_i64()`, `to_u8()`–`to_u64()` on `f32`/`f64` truncate toward zero, clamp to the destination range, return `0` for NaN, and clamp infinities. `to_i32_sat()` / `to_u32_sat()` make saturation explicit; validate `is_nan()` and range first when the format requires an error.
- **Print at native precision:** `std.text.push_f32_shortest(mut s, x: f32)` round-trips at `f32` precision; widening to `f64` first can expose extra digits. `push_f64_shortest` / `push_f64_shortest_compact` cover `f64`; `std.text.push_f64` takes at most 18 decimals.
- **Keep floats in registers:** split tiny hot helpers that mix/scale samples into `@inline`/`@inline(always)` leaves, and check the emitted loop with `blood profile ENTRY --fn SUBSTR --asm` (`--mca` for throughput modeling).
- **Integer overflow stays checked in floats' companion code:** integer `+`, `-`, `*`, unary `-`, shifts, and division are checked in dev and release by default; use `wrapping_add`/`wrapping_mul` or `@overflow(wrap)` in hot counters and accumulation loops where wrap is intended.

## Build modes: `--dev` versus `--release --opt=3 --lto=thin`

```sh
# Fast edit loop (unoptimized, rejects non-off --lto and non-off --pgo)
blood build app.main -o app --dev

# Optimized native build with explicit codegen options
blood build app.main -o app --release --opt=3 --lto=thin

# Optimization and PGO matrix used by perf.md
blood build app.main -o app --release --opt=3 --pgo use=merged.profdata
```

| Flag | Behavior |
|---|---|
| (default) | `blood build` optimizes by default; overflow checks stay on in every mode |
| `--dev` | Unoptimized build; rejects non-off `--lto` and non-off `--pgo` |
| `--release` | Accepted by `build` and `profile`; use `--engine release` for `test` (or `blood test --release`, which compiles with `-O3`) |
| `--opt 0..3` / `--opt=N` | LLVM/Clang optimization level; space or `=` form; cannot repeat; refused with `--emit-ir` or `--std-store` |
| `--lto off\|thin\|full` | Executables default to `off`; release `--cdylib` defaults to ThinLTO on ELF and Mach-O. CLI `--lto` overrides `BLOOD_LTO` / `BLOOD_NO_LTO`. LTO is disabled without a Clang driver or, on ELF, without LLD |
| `--pgo off\|generate[=DIR]\|use=PATH` | Overrides `BLOOD_PGO_GENERATE` / `BLOOD_PGO_USE`; refused with `--dev`, `--staticlib`, Wasm targets, `--emit-ir`, `--std-store` |
| `BLOOD_JOBS=N` | Compiler query/ingest and LLVM worker count |
| `BLOOD_THREADS=N` | Native `PoolTasks` runnable-width ceiling (1–64); check with `std.tasks.Tasks.width()` |
| `BLOOD_OBJ_CACHE` | Object-file cache (default `~/.cache/blood/objs` on POSIX; `=0` disables) |

- **Measure both LTO and non-LTO** on release builds (`--lto=off` vs `--lto=thin`); LTO can change inlining and code layout.
- **Compare checked against checked** (`blood build` emits release code with overflow checks, matching `rustc -O -C overflow-checks=yes` with matched target CPU flags).
- **PGO keys by source-level `SymbolName`**, not function-body bytes, so editing a body does not reset counters via rename; re-collect `.profdata` after meaningful changes (`BLOOD_PGO_USE` passes `-Wno-profile-instr-out-of-date` and `-Wno-profile-instr-unprofiled`). Inspect matches with `blood profile --profdata PATH`.
- **Pair binaries for real numbers:** `blood bench [-k SUBSTR] [--samples N] [--save PATH|NAME] [--compare REF]` runs native `-O3` benches; `blood profile ENTRY [--static] [--release] [--alloc] [--against CMD] [--save TAG] [--compare TAG]` gates regressions. Benchmarks are public `pub fn bench_<name>(mut b: std.perf.Bencher) -> u64`, loop on `b.step()`, return a `u64` checksum that is actually computed inside the loop (driver calls `.black_box()` then `b.finish()`):

```blood
pub fn bench_sum(mut b: std.perf.Bencher) -> u64 {
    let acc: u64 = 0u64
    let i: u64 = 0u64
    while b.step() {
        i = i.wrapping_add(1u64)
        acc = acc.wrapping_add(i)
    }
    acc
}
```

## `blood check` and `blood test` tips

```sh
blood check [PATH|SYM...] [--json] [--all-errors] [--frozen] [--self-profile]
blood test  [TARGET...] [-k TEXT] [--list] [--last] [--failed] [--release]
            [--engine vm|native|release|guarded] [--trace] [--slowest N] [--show-output]
            [--seeds START:COUNT | --fuzz N|Ns | --replay TOKEN]
```

- **Keep the inner loop small:** targeted `check` + `test` on ≤ 5 files, plus `blood show` (`--sig`, `--callers`), `blood map`, `blood find`, and `blood lint --dead` answer most questions in milliseconds. `blood show` and `blood map` only resolve packages already listed in `package.blood`.
- **`blood check` re-reads the checkout and re-checks callers whose inputs changed** - a warm store makes repeated checks cheap. Pass `--frozen` to judge the stored snapshot without syncing edits, `--all-errors` to see every refusal instead of the first, and `--json` / `--format=compact|json` for scripts.
- **Use an isolated database in parallel runs:** `--db DIR` (or `$BLOOD_DB`) points the store elsewhere; the default is `.blood/store` when present, else `.blood/store-main`.
- **Test selection:** `blood test FILE.blood` runs that file's tests plus matching sibling `*_tests.blood` and 1-hop callers; `-k TEXT` filters by name; `--list` lists without running; `--last`, `--failed`, and `--replay TOKEN` rerun recent or failing cases. `blood test` exits `2` when zero tests exist or match. Wide bare runs cap at 500 tests unless `--all-reaching` is set.
- **Prefer sibling `*_tests.blood` files in a manifest package**; inline `test "what it checks" { assert <bool> }` blocks still work and print as `ns: what it checks`. Each `assert` is one check with concrete value diffs; `try { ... } catch { ... }` tests fallible code, and `blood check` rejects unreachable `catch` arms naming failures the body cannot raise.
- **Debug a failure:** `blood test --trace TEST` (or `--trace bt1_<token>`) prints the verdict, live frames innermost-first with locals, and the last 256 events; it exits 1 unless the test passed. Budget traps show the trap name and a backtrace with symbolized frames (for example `perf_probe_...test_allocates`).
- **Native versus VM:** tests run in the VM by default; `--engine native` or `--engine release` exercises real codegen and budget frames. `--guard`, `--asan`, `--tsan`, and `--ubsan` add hardened checks; `--slowest N` and `--show-output` help find slow or noisy tests.
- **Zero-allocation test recipe:** put `@budget(max_heap_allocs: 0)` (and optionally `@budget(max_buffer_copies: 0)`) on a private test helper that wraps the hot call; preallocate and warm up; for stateful kernels snapshot `std.perf.heap_allocs()`, `heap_bytes()`, and `buffer_copies()` after `rewind()`/`reset()` and assert all three deltas are `0`; also assert `std.f32.is_finite` and nonzero energy so a silent/NaN bug cannot pass, compare across uneven block sizes, and compare against a fresh instance so stale state is not hidden.
- **Self-diagnose a slow command:** append `--self-profile` (stderr stage table with RSS staircase) or `--self-profile-json` to any verb; use `--self-profile-trace FILE` for a Chrome/Perfetto trace.
