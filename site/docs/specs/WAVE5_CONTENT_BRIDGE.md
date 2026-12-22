# Wave 5 Specification: Content, World, Interop & Rendering Bridge (`BLK-004`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Goal:** Run massive content and tech mods (**Mekanism**, **Ender IO**, **Refined Storage**, **JEI**) natively on Marrow across Minecraft **`1.7.10`**, **`1.21.1`**, and **`26.1.2`** with zero per-tile Java ticking, zero capability boxing, zero runtime JSON/model parsing, zero Mixins, and `< 10 ms` zero-JVM `SimHost` tests.

---

## 1. The 7 Java/Minecraft Pitfalls Refused and Their Marrow Invariants

| # | Legacy Forge / NeoForge / Fabric Pitfall | Marrow First-Principles Invariant |
|---|---|---|
| **1** | **Per-tile Java `BlockEntity` ticking** (`10,000+` polymorphic `tick()` vtable calls across fragmented heap objects). | **Zero `BlockEntityTicker` registrations.** Minecraft stores integer `BlockState` IDs only; all active machines, pipes, and drives step in one cache-linear `@budget(max_heap_allocs: 0)` Blood SoA pass on `HOOK_SERVER_TICK`. |
| **2** | **`HashMap<BlockPos, TileEntity>` pointer chasing & chunk-border splits** (boxing `BlockPos` on every neighbor query; unloading 1 chunk severs multi-chunk cable networks). | **Two-level flat spatial index (`ChunkMap` + packed `u64` `BlockPos` -> dense `node_id: u32`) + CSR `PortGraph`.** Chunk unload flips a `chunk_awake` bit in `O(1)` without destroying graph topology or force-loading neighbors. |
| **3** | **`IItemHandler` / `IFluidHandler` / `IEnergyStorage` capability boxing** (per-face wrapper allocations, `ItemStack.copy()` parcels, `FE <-> EU <-> J` adapter bridges). | **One 16-byte `Copy` `ResourceStack { key: ResourceKey, amount: i64 }`** across all 6 `ResourceKind`s (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`) over one shared `StoragePool` + `PortTable` contract. |
| **4** | **32-bit `int` overflow (`2.14B` cap) & deep-NBT `ItemStack` heap bloat** (GC spikes, `BigInteger` forks, `2 MB` NBT packet/chunk-ban crashes). | **Signed `i64` amounts (`9.22 × 10^18` units; exact `81,000 units/Bucket` fluids)** + `ResourceKey` (`kind:4 \| def_id:28 \| meta_id:32`) interning immutable metadata blobs once in `MetaPool` (`meta_id == 0` -> single `u64` compare). |
| **5** | **50,000-JSON runtime `ModelBakery`, recipe, tag & locale parsing** (`15–96 s` startup tax and multi-GB `BakedModel` heap retention). | **Offline compilation in `marrow fuse` (100% pure Blood, zero JS/Python tooling) into `.clot` sections `10..13`.** Runtime boot is a single `mmap` (`< 0.5 ms` JEI/recipe mount, zero runtime JSON parsing). |
| **6** | **500+ generated Java `Block`/`Item` subclasses & Mixin surgery** (fragile bytecode hooks into `LevelChunk`, `RecipeManager`, and `ItemRenderer`). | **Exactly two generic Java classes (`MarrowProxyBlock`, `MarrowProxyItem`)** parameterized by `def_id: u32`, zero Mixins, and fixed Java 25 `ClassFile` hooks at stable registry/lifecycle boundaries. |
| **7** | **Per-chunk NBT tag-tree saves & `TESR` / `BlockEntityRenderer` draw-call starvation** (string-keyed `CompoundTag` soup; 1 matrix + draw call per pipe/rotor). | **Compact binary WAL snapshot (`<world>/data/marrow_<mod>.bin` + `CRC32C` on `HOOK_WORLD_SAVE`)** + **static `.clot` chunk quads paired with one GPU-instanced pass (`HOOK_WORLD_RENDER_INSTANCED`, 1 `glDrawElementsInstanced` per mesh archetype)**. |

---

## 2. Offline `.clot` Content Sections (`10..15` in the Existing 16-Slot Directory)

`.clot` already allocates a fixed 16-slot directory (`0x040..0x13F`, `MAX_SECTIONS = 16`, `HEADER_AND_DIR_BYTES = 320` unchanged). Wave 5 populates slots `10..13` (keeping `14..15` zeroed), relaxes `verify_header` to accept `sect_count in 10..=16` (preserving 100% backward compatibility with Wave 1–4 `.clot` images), and reads `SECT_HOOK_TABLES` entry count dynamically from `DirSlot.elem_count` (`28` hooks vs `20`). Variable-length strings, quad meshes, and VBO/IBO payloads live in `SECT_DATA_ARENA` (`9`). Every struct below places `8 B` fields at offset `0x00` for zero implicit C padding.

### 2.1 `SECT_CONTENT_DEFS` (`10`) - Magic `"MCDF"` (`0x4644434D`)

32-byte section header (`magic: u32`, `ver: u32 = 1`, `block_n: u32`, `item_n: u32`, `fluid_n: u32`, `chem_n: u32`, `tag_n: u32`, `tag_member_n: u32`), followed by four `32 B`-stride definition arrays, `16 B`-stride `TagDef`, and sorted `tag_members: [u32; tag_member_n]`:

```blood
/// Fixed 32-byte block definition baked into `SECT_CONTENT_DEFS`.
@repr(C) @derive(Copy, Eq)
pub struct BlockDef {
    /// `xxh64("modid:name", 0)` identifier hash.
    pub ns_id_hash: u64
    /// Deterministic global block definition index (`0..block_n`).
    pub def_id: u32
    /// UTF-8 `"modid:name"` byte offset inside `SECT_DATA_ARENA`.
    pub id_off: u32
    /// UTF-8 byte length inside `SECT_DATA_ARENA`.
    pub id_len: u16
    /// Owning mod topological slot index.
    pub mod_slot: u16
    /// Bitmask: `SOLID=1, OPAQUE=2, ORIENT6=4, ORIENT4=8, ACTIVE=16, GUI=32, PORT=64, INSTANCED=128, REDSTONE=256, TRANSLUCENT=512`.
    pub flags: u16
    /// Fixed-point `u8.8` block hardness (`0xFFFF` = unbreakable).
    pub hardness_q8: u16
    /// Fixed-point `u8.8` explosion resistance.
    pub resist_q8: u16
    /// Emitted block light (`0..15`).
    pub light: u8
    /// Harvest tier (`bits 0..3`) and tool class (`bits 4..7`).
    pub tool_packed: u8
    /// Base `ModelEntry` index in `SECT_MODELS_PACK` (`1..12` `(facing, active)` state variants).
    pub model_base_id: u32
}
```

- **`ItemDef` (`32 B`):** `ns_id_hash: u64`, `def_id: u32`, `id_off: u32`, `id_len: u16`, `mod_slot: u16`, `block_def_id: u32` (`0xFFFFFFFF` if standalone), `model_id: u32`, `max_durability: u16`, `max_stack: u8`, `flags: u8` (`BLOCK_ITEM=1, ENERGY=2, FLUID=4, CHEM=8, TOOL=16`).
- **`FluidDef` (`32 B`):** `ns_id_hash: u64`, `def_id: u32`, `id_off: u32`, `id_len: u16`, `mod_slot: u16`, `tint_rgba: u32`, `temp_kelvin: u16`, `viscosity: u16`, `still_tex_id: u16`, `flow_tex_id: u16`.
- **`ChemicalDef` (`32 B`):** `ns_id_hash: u64`, `def_id: u32`, `id_off: u32`, `id_len: u16`, `mod_slot: u16`, `tint_rgba: u32`, `kind_flags: u32` (`GAS=1, INFUSE=2, PIGMENT=4, SLURRY=8, RADIOACTIVE=16`), `icon_tex_id: u32`.
- **`TagDef` (`16 B`, sorted ascending by `tag_hash`):** `tag_hash: u64` (`xxh64("c:ingots/osmium", 0)`), `member_off: u32`, `member_len: u32` slicing `tag_members: [u32]` (`kind:4 | def_id:28` sorted ascending -> `O(log T + log M)` zero-alloc `has_tag`).

### 2.2 `SECT_RECIPE_GRAPH` (`11`) - Magic `"MRCP"` (`0x5043524D`, `ver = 2`)

Extends the Wave-1 `MRCP` format (originally in retired `packages/game/sim`; now in `packages/game/craft`) into a unified multi-resource recipe DAG powering vanilla crafting, Mekanism PRC/Infuser, Ender IO chanced Sag Mill, Refined Storage autocrafting, and JEI `< 0.5 ms` cold start:

- **Header (`64 B`):** `magic`, `ver = 2`, `recipe_n`, `ing_n`, `out_n`, `unique_key_n`, plus 64-byte-aligned sub-offsets to `recipes`, `ing_slots`, `out_slots`, `csr_by_output`, `csr_by_input`, and `trigram_blob`.
- **`RecipeNode` (`32 B`):** `cat_hash: u64` (e.g. `xxh64("mekanism:prc", 0)`), `recipe_id: u32`, `ing_off: u32`, `out_off: u32`, `duration_ticks: u32`, `priority: i32`, `ing_len: u8`, `out_len: u8`, `grid_wh: u8` (`w:4 | h:4`, `0` = machine/shapeless), `flags: u8`.
- **`IngredientSlot` (`16 B`):** `amount: i64`, `key32_or_tag_idx: u32`, `consume_prob_q8: u16` (`256` = 100%, `0` = catalyst), `is_tag: u8`, `slot_idx: u8`. *(Items, Fluids, Chemicals, Energy, and Heat all use `IngredientSlot`: zero per-domain recipe schemas!)*
- **`OutputSlot` (`16 B`):** `amount: i64`, `kind_id32: u32` (`kind:4 | def_id:28`), `chance_q16: u16` (`65535` = 100%), `slot_idx: u8`, `flags: u8`.
- **Tag-Expanded Reverse CSR (`csr_by_output`, `csr_by_input`):** Sorted `key32: [u32]` -> CSR `offsets: [u32]` + `recipe_ids: [u32]` giving `O(1)` slice lookup for JEI `R` ("craft X"), JEI `U` ("uses of X"), and RS crafting tree expansion.
- **Frozen `TrigramIndex`:** Direct serialized image of `text.TrigramIndex` (`packages/core/text`) over localized names + `@modid` + `#tag` tokens (`< 50 µs` zero-alloc substring query).

### 2.3 `SECT_MODELS_PACK` (`12`) & `SECT_LOCALIZATION` (`13`)

- **`SECT_MODELS_PACK` (`12`, `"MMDL"` `0x4C444D4D`):** `marrow fuse` compiles blockstate/block/item JSONs and Wavefront `.obj` meshes offline against `SECT_TEX_ATLAS` (`7`):
  - **`ModelEntry` (`24 B`):** `model_hash: u64`, `quad_off: u32`, `aabb_q4: u32` (`6 × 4-bit` voxel bounds), `quad_count: u16`, `dyn_mesh_id: u16` (`0xFFFF` if static), `particle_tex_id: u16`, `layer_flags: u8` (`0=solid, 1=cutout, 2=translucent, bit4=ao, bit5=gui3d`), `cull_mask: u8`.
  - **`BakedQuad` (`32 B`, 2 per cache line):** `v_packed: [u32; 4]` (`x:10 | y:10 | z:10 | corner:2` in `[-0.5, +1.5]` at `1/512`-block precision), `uv_unorm16: [u16; 4]`, `oct_normal: u16`, `tex_id: u16`, `cull_face: u8`, `tint_idx: u8`, `emissive: u8` (`0..15` fullbright LEDs), `uv_rot_flags: u8`.
  - **`DynMeshSlice` (`16 B`):** `vbo_arena_off: u32`, `vert_count: u32`, `ibo_arena_off: u32`, `idx_count: u32` (`20 B` vertices in `SECT_DATA_ARENA`, uploaded once into one shared GPU VBO/IBO).
- **`SECT_LOCALIZATION` (`13`, `"MLOC"` `0x434F4C4D`):** `16 B` header (`magic`, `ver = 1`, `locale_count: u16`, `default_idx: u16`, `pad: u32`) + `16 B` `LocaleDir` (`tag: [u8; 8]` e.g. `"en_us\0\0\0"`, `off: u32`, `count: u32`) + per-locale sorted `key_hashes: [u64; N]` (`xxh64(key, 0)`) and `spans: [(arena_off: u32, len: u16, flags: u16); N]`. Binary search runs in `< 40 ns` with zero heap allocations.
- **Slots `14..15`:** Reserved zeroed (`SECT_AUDIO_BANK = 14`, `SECT_RESERVED_15 = 15`).

---

## 3. Zero-Parcel Cross-Mod Resource Interop & Spatial Persistence

### 3.1 Package Placement Decision *(Superseded: `packages/game/sim` Retired, `BLK-012`)*

| Option | Simplicity | Progressive Disclosure | Co-located Controls | Fewest Primitives | Hierarchy & DAG | Verdict |
|---|---|---|---|---|---|---|
| **A. Original draft: extend Tier 0 `packages/game/sim`** (`resource.blood`, `spatial.blood`, `storage.blood`, `persist.blood`) | ✅ | ✅ | ✅ | ✅ | ✅ (`Tier 0`, `caps: []`) | **Superseded (`BLK-012`)** |
| **B. New Tier 1.5 `packages/game/world` package** | ❌ | ❌ | ❌ | ❌ | ❌ (Violates `Tier(dep) < Tier(sdk)`) | Rejected |

**Historical note & current contract (`BLK-012`):** This early draft proposed extending `packages/game/sim` so `marrow fuse`, `packages/runtime`, and mods shared one Tier-0 package. `packages/game/sim` was since retired and deleted in favor of `packages/core/text` (`text.TrigramIndex`), `packages/game/graph` (`ChunkSpatialIndex` and CSR routing), `packages/game/resource` (`ResourceKey`, `ResourceStack`, `Inventory`) and `packages/game/component` (`ComponentInternTable` / `"MCP1"`, replacing retired `packages/game/resource/meta.blood`), `packages/game/craft`, `packages/game/storage`, `packages/game/noise`, and `packages/core/save` (WAL persistence). See `WAVE5_MASTER_ABI.md` Section 6 for the canonical DAG.

### 3.2 Unified 8-Byte `ResourceKey` & 16-Byte `ResourceStack`

```blood
/// Canonical resource domain shared across all Marrow content and logistics mods.
@derive(Copy, Eq)
pub enum ResourceKind {
    Item
    Fluid
    Chemical
    Energy
    Heat
    Redstone
}

/// Packed 64-bit resource key: `kind:4 (63..60) | def_id:28 (59..32) | meta_id:32 (31..0)`.
/// `meta_id == 0` is a pure stackable resource (zero heap, single `u64` equality test).
/// Non-zero `meta_id` references an immutable content-addressed entry in `MetaPool`.
@derive(Copy, Eq)
pub struct ResourceKey {
    /// Packed `kind | def_id | meta_id` bitfield (`0` = empty).
    pub raw: u64
}

/// Universal 16-byte transfer and storage stack (`max 9.22e18` units, zero Java boxing).
@repr(C) @derive(Copy, Eq)
pub struct ResourceStack {
    /// Resource identity and interned metadata handle (`0` when `amount == 0`).
    pub key: ResourceKey
    /// Signed 64-bit quantity (resting storage enforces `amount >= 0`; transfers use `+/-` deltas).
    pub amount: i64
}
```

- **Exact unit invariants (zero fraction loss, zero converter mods):**
  - **`Item` (`0`):** `1` discrete item (`def_id` `1..4095` canonical vanilla table; `4096+` deterministic `.clot` `SECT_CONTENT_DEFS` offset).
  - **`Fluid` (`1`) & `Chemical` (`2`):** `81,000` units = `1 Bucket`, **`81` units = `1 mB`**, `27,000` units = `1 Bottle (1/3 B)`, `11,664` units = `1 Ingot (144 mB)`. Every `mB` recipe (`n * 81`) and vanilla bottle third is an exact integer (`1.13 × 10^14` Buckets capacity per `i64`).
  - **`Energy` (`3`):** `1` unit = `1 FE` (`= 1 RF = 1 µI`; Mekanism renders `2.5 J/FE` in UI text only).
  - **`Heat` (`4`):** `1` unit = `1 mK` thermal quantum.
  - **`Redstone` (`5`):** `def_id` `0..15` selects color channel (giving Ender IO 16-channel bundled redstone conduits natively); `amount` `0..15` = signal level.

### 3.3 Shared `StoragePool`, CSR `PortGraph` & Vanilla Hopper Compatibility

- **One `StoragePool` SoA:** Mekanism machines, Ender IO buffers, and Refined Storage disks allocate contiguous `[slot_base..slot_base + len]` spans inside `StoragePool` (implemented via `packages/game/resource` `Inventory` and `packages/game/storage` `StorageNetwork`; `key: Vec<u64>`, `amt: Vec<i64>`, `cap: Vec<i64>`, `filter_tag: Vec<u32>`, `gen: Vec<u32>`). RS network views maintain a sorted index over attached spans using `gen` counters for `O(1)` idle checks.
- **One CSR `PortGraph` (Multi-Conduit Native):** Machines configure 6 faces × 6 `ResourceKind` modes (`None`, `In`, `Out`, `Both`, `Push`, `Pull`). Conduit blocks carry a `conduit_mask: u8` on a single `node_id` so **Ender IO packs Item + Fluid + Energy + Redstone + Chemical conduits inside one block** with zero multipart bytecode hacks. Graph edits re-solve only the touched component into CSR endpoint slices; `HOOK_SERVER_TICK` transfers across active networks with `@budget(max_heap_allocs: 0)`.
- **100% Vanilla Chest & Hopper Interop:**
  1. *Marrow -> Vanilla container:* Adjacent vanilla inventories map to shadow `StoragePool` spans seeded via `EV_INVENTORY_DELTA` and flushed once per tick via `CMD_INVENTORY_DELTA` for dirty slots only.
  2. *Vanilla hopper -> Marrow machine:* On `1.21.1` & `26.1.2`, `MarrowProxyBlock` implements vanilla `WorldlyContainerHolder` (`ComposterBlock` pattern: **zero `BlockEntity` instances in `LevelChunk`**). On `1.7.10`, `PORT`-flagged blocks attach a passive `MarrowPassiveTile implements ISidedInventory` with `canUpdate() { return false; }` (never added to Forge's tick list). Both read/mutate a compact Java dirty-slot mirror flushed once per tick.

### 3.4 Chunk-Keyed Dense Spatial Index & Crash-Safe WAL Persistence

- **Packed spatial keys (`Copy`, 8 bytes):**
  - `BlockPos` (`u64`): `((x & 0x3FFFFFF) << 38) | ((z & 0x3FFFFFF) << 12) | (y & 0xFFF)` (`x, z in ±33.5M`, `y in -2048..2047`).
  - `ChunkKey` (`u64`): `(dim_idx:16 << 48) | ((cx & 0xFFFFFF) << 24) | (cz & 0xFFFFFF)`.
  - `ChunkMap`: Robin-Hood open-addressed `(ChunkKey -> bucket_id: u32)` table. Each `ChunkBucket` holds `awake: bool` + dense `(local_pos: u32 -> node_id: u32)` pairs. `HOOK_CHUNK_UNLOAD` sets `awake = false` in `O(1)` without severing cross-chunk `PortGraph` state.
- **World Save (`<world>/data/marrow_sim.bin` + `<world>/data/marrow_<mod>.bin`):**
  - **64-byte header:** `magic: "MRWSAVE1"`, `ver: u32 = 1`, `mod_hash: u64`, `seed: u64`, `server_tick: u64`, `sect_count: u32`, `payload_len: u64`, `payload_crc32c: u32`, `header_crc32c: u32`, `pad: u64`.
  - **Sections:** `0 = DefIdRemap` (`ns_id_hash: u64 -> saved_def_id: u32`, remapping IDs safely on `HOOK_WORLD_LOAD` if mods change), `1 = ChunkBuckets & NodeSoA`, `2 = StoragePool & MetaPool`, `3 = PortGraph & Multiblocks`, `4 = ModCustomBlob`.
  - **WAL commit:** `HOOK_WORLD_SAVE` writes `<file>.wal` sequentially (`< 2 ms` for `50k` machines), checks `CRC32C`, `fsync`s, and atomically renames over `.bin` (retaining `.bak`). Zero per-chunk NBT tag soup, zero `2 MB` chunk-ban crashes.

---

## 4. Minimal `packages/sdk` & `wire` ABI Additions

Engine capabilities stay **`10` (`0..9`, zero new `CAP_*` bits)**, C ABI exports stay **`10` (`marrow_*`)**, and SDK services stay **`4` (`Host`, `Ui`, `Gpu`, `Sim` + `SimHost`)**.

### 4.1 New `HOOK_*` Bits (`19..27`, `HOOK_COUNT = 28`)

| Bit | Constant & Mod Callback | Cap | Trigger & Contract |
|---|---|---|---|
| `19` | `HOOK_REGISTER_CONTENT` (`on_register_content`) | `WorldWrite` | Once before registry freeze (`.clot` `SECT_CONTENT_DEFS` auto-registers without code). |
| `20` | `HOOK_BLOCK_PLACE` (`on_block_place`) | `WorldWrite` | Block placed (`OUT_CANCEL_EVENT` vetoes placement). |
| `21` | `HOOK_BLOCK_BREAK` (`on_block_break`) | `WorldWrite` | Block broken (`OUT_CANCEL_EVENT` vetoes break; drops emit via `CMD_DROP_ITEMS`). |
| `22` | `HOOK_BLOCK_INTERACT` (`on_block_interact`) | `WorldRead` | Right-click / wrench / bucket / GUI open on block (`OUT_CANCEL_EVENT` consumes click). |
| `23` | `HOOK_CHUNK_LOAD` (`on_chunk_load`) | `WorldRead` | Chunk `(dim, cx, cz)` loaded; wakes `ChunkMap` bucket. |
| `24` | `HOOK_CHUNK_UNLOAD` (`on_chunk_unload`) | `WorldRead` | Chunk `(dim, cx, cz)` unloaded; sleeps `ChunkMap` bucket in `O(1)`. |
| `25` | `HOOK_WORLD_LOAD` (`on_world_load`) | `WorldRead` | Server world opened; mounts and `DefIdRemap`s `marrow_*.bin`. |
| `26` | `HOOK_WORLD_SAVE` (`on_world_save`) | `WorldWrite` | Server save/stop; commits `.wal` -> `.bin` with `CRC32C`. |
| `27` | `HOOK_WORLD_RENDER_INSTANCED` (`on_world_render_instanced`) | `Render` | Post-opaque terrain pass (scene FBO + depth + `gbuffer_mv`/`proj` bound); draws instanced meshes. |

### 4.2 Ring-Buffered `EV_*`, `CMD_*` & `QUERY_*` Opcodes (Zero Per-Block JNI)

- **`EventRing` (`16 B` `EventRecord`; `a: i32, b: i32` hold full 64-bit `pos64`):**
  - Standardize `EV_BLOCK_BREAK (5)` & `EV_BLOCK_PLACE (6)` on `(pos64, c = def_id:24 | state:8, mods = player:8 | face:3 | hand:1 | sneak:1 | dim:3)`, and `EV_CHUNK_LOAD (9)` + **`EV_CHUNK_UNLOAD (10)`** on `(a = cx, b = cz, c = dim)`.
  - **`EV_BLOCK_INTERACT (11)`:** `(pos64, c = held_def_id:24 | hit_subvoxel:8, mods = player:8 | face:3 | hand:1 | sneak:1 | dim:3)`.
  - **`EV_NEIGHBOR_CHANGED (12)`:** `(pos64, c = redstone:4 | face:4 | neighbor_def_id:24, mods = dim)`.
  - **`EV_INVENTORY_DELTA (13)`:** doorbell for dirty vanilla/hopper container slots streamed in `PacketArena` system channel `0`.
- **`CmdRing` (`8 B` `CmdHeader` + 8-byte-aligned payload; reuses existing `CMD_SOUND = 3`):**
  - **`CMD_BLOCK_BATCH (8)`:** `count: u32, flags: u32` (`0` = set block, `1` = fast visual state/facing/LED sync) + `count × 16 B (pos64: u64, def_id: u32, state_meta: u16, light: u16)`.
  - **`CMD_INVENTORY_DELTA (9)`:** `(target: u8, dim_or_player: u8, count: u16, pad: u32, pos64: u64)` + `count × 24 B (slot: u32, pad: u32, stack: ResourceStack)`.
  - **`CMD_DROP_ITEMS (10)`:** `(dim: i16, count: u16, vel_packed: u32, pos64: u64)` + `count × 16 B ResourceStack`.
  - **`CMD_OPEN_SCREEN (11)`:** `(player_slot: u16, screen_id: u16, pad: u32, pos64: u64)`: opens cursor-ungrabbed blank host `Screen` while `marrow.Ui` renders 60+ FPS machine/RS/JEI UIs and populates `GET /ui` automatically.
  - **`CMD_PARTICLE_BATCH (12)`:** `(particle_id: u32, count: u32)` + `count × 16 B (x: f32, y: f32, z: f32, dir_rgba: u32)`.
  - **`CMD_INSTANCED_DRAW_BATCH (13)`:** `(mesh_id: u16, tex_id: u16, blend: u8, pad: [u8; 3], off: u32, count: u32)` over `64 B` `InstanceTransform` records (`mat3x4: [f32; 12], tint_rgba: u32, uv_emissive: [u32; 3]`); captured in `SimHost` for zero-GL unit assertions and executed directly in `packages/engine/gpu` (`glDrawElementsInstanced`) with zero JVM copies.
- **`marrow_query` additions:** `QUERY_CONTENT_DEFS = 7`, `QUERY_MODELS_PACK = 8`, `QUERY_LOCALIZATION = 9`.

### 4.3 Minimal `marrow.Sim` (+14 Methods) & `marrow.Gpu` (+1 Method) Surface

```blood
/// Batched block mutation or state/light update passed to `Sim.set_blocks`.
@repr(C) @derive(Copy, Eq)
pub struct BlockEdit {
    /// Packed 64-bit `(x, y, z)` block coordinate.
    pub pos: u64
    /// Target `.clot` block definition ID (`0` = air).
    pub def_id: u32
    /// Packed `(facing:3 | active:1 | notify_flags:4)`.
    pub state_meta: u16
    /// Dynamic light emission (`0..15`).
    pub light: u16
}

/// Decoded world lifecycle or interaction event drained via `Sim.poll_world_event`.
@repr(C) @derive(Copy, Eq)
pub struct WorldEvent {
    /// Packed 64-bit `(x, y, z)` block coordinate, or `(cx: i32, cz: i32)` for chunk events.
    pub pos: u64
    /// Event discriminant (`EV_BLOCK_PLACE`, `EV_BLOCK_BREAK`, `EV_BLOCK_INTERACT`, `EV_CHUNK_LOAD`, `EV_CHUNK_UNLOAD`, `EV_NEIGHBOR_CHANGED`).
    pub kind: u16
    /// Packed `(player_slot:8 | face:3 | hand:1 | sneak:1 | dim_idx:3)`.
    pub mods: u16
    /// Packed `(def_id:24 | aux_state_or_redstone:8)`.
    pub payload: u32
}

/// Fixed 64-byte per-instance transform and material record for `Gpu.draw_instanced`.
@repr(C) @derive(Copy)
pub struct InstanceTransform {
    /// Row-major `3x4` world-relative affine transform matrix (`48 B`).
    pub mat3x4: [f32; 12]
    /// Packed `0xRRGGBBAA` vertex/fluid tint multiplier (`4 B`).
    pub tint_rgba: u32
    /// Packed `(u_bias_q16, v_bias_q16, emissive_and_flags)` (`12 B`).
    pub uv_emissive: [u32; 3]
}

// Added to `pub service Gpu` (gated by `CAP_RENDER`):
/// Submits `instances` of `.clot` dynamic mesh `mesh_id` for GPU-instanced world rendering.
fn draw_instanced(mesh_id: u32, tex_id: u32, instances: [InstanceTransform])

// Added to `pub service Sim` (collapsing 16 legacy Forge handler methods into `slot_transfer`):
/// Resolves `xxh64("modid:name", 0)` in `kind` to its `.clot` definition ID (`0` if absent).
fn def_id(kind: resource.ResourceKind, ns_id_hash: u64) -> u32
/// Returns `true` if `key` belongs to `.clot` tag `tag_hash` (`O(log T + log M)`, zero allocs).
fn has_tag(tag_hash: u64, key: resource.ResourceKey) -> bool
/// Copies localized UTF-8 text for `key_hash` into `out`, returning byte length (`0` if missing).
fn localize(key_hash: u64, mut out: [u8]) -> u32
/// Searches `SECT_RECIPE_GRAPH` by substring `query` and optional `cat_hash` (`0` = all).
fn recipe_search(query: str, cat_hash: u64, mut out_ids: [u32]) -> u32
/// Pops the next queued world lifecycle or block interaction event for the current tick.
fn poll_world_event() -> Option<WorldEvent>
/// Enqueues a coalesced batch of block placements or active/facing/light state updates.
fn set_blocks(edits: [BlockEdit])
/// Spawns an in-world dropped item entity at packed `pos` from `stack`.
fn drop_stack(pos: u64, stack: resource.ResourceStack)
/// Opens a cursor-ungrabbed Marrow UI screen context `(screen_id, pos)` for `player_id`.
fn open_screen(player_id: u32, screen_id: u16, pos: u64)
/// Emits a batch of world particles of `particle_id` around `origin`.
fn spawn_particles(particle_id: u32, origin: Vec3d, count: u16, spread: f32)
/// Binds a multi-slot storage port at `(pos, face_mask, kind)` and returns its `storage_handle`.
fn port_bind(pos: u64, face_mask: u8, kind: resource.ResourceKind, mode: u8, slots: u16, cap: i64, rate: i64) -> u32
/// Reads the current `ResourceStack` in `(handle, slot)` without allocation.
fn slot_read(handle: u32, slot: u16) -> resource.ResourceStack
/// Inserts (`delta.amount > 0`) or extracts (`< 0`) on `(handle, slot)`; dry-runs when `simulate`.
fn slot_transfer(handle: u32, slot: u16, delta: resource.ResourceStack, simulate: bool) -> i64
/// Reads persisted custom mod world bytes for `mod_key` into `out` during `HOOK_WORLD_LOAD`.
fn world_blob_read(mod_key: u64, mut out: [u8]) -> i64
/// Commits custom mod world bytes `data` under `mod_key` during `HOOK_WORLD_SAVE`.
fn world_blob_write(mod_key: u64, data: [u8]) -> bool
```

---

## 5. Cross-Version `host` Registration, Rendering & E2E Strategy (`+540–640` Java LOC)

| Target | Exact Registration Hook (`MarrowAgent` Java 25 `ClassFile`) | Proxy Block / Vanilla Hopper Contract | Static Models + `HOOK_WORLD_RENDER_INSTANCED` |
|---|---|---|---|
| **`1.21.1`** (Vanilla & NeoForge `21.1.x`) | `atHead` of `BuiltInRegistries.freeze()V` (vanilla) / `GameData.postRegisterEvents` window before freeze (NeoForge). Reads `QUERY_CONTENT_DEFS` once and registers `MarrowProxyBlock` + `MarrowProxyItem` into `BLOCK`/`ITEM`. | `MarrowProxyBlock implements WorldlyContainerHolder` (`ComposterBlock` pattern): **0 `BlockEntity` instances**, native hopper/comparator support. | In-memory `MarrowPackResources` serves `SECT_TEX_ATLAS` + `SECT_LOCALIZATION`; post-bake `ModelBakery` hook injects `SECT_MODELS_PACK` `BakedQuad`s directly. `LevelRenderer.renderLevel` fires `HOOK_WORLD_RENDER_INSTANCED` post-opaque terrain. |
| **`26.1.2`** (Java 25, Unobf / Fabric) | `atHead` of `BuiltInRegistries.freeze()V`. Builds `ResourceKey.create(Registries.BLOCK/ITEM, Identifier.parse(id))` and calls mandatory `Properties.setId(key)` prior to constructing `MarrowProxyBlock` / `MarrowProxyItem`. | Same `WorldlyContainerHolder` contract (**0 `BlockEntity` instances**, 0 tickers). | Same `MarrowPackResources` + direct `BakedQuad` injection; Core-GL 4.1/4.6 instanced VAO pass in `LevelRenderer.renderLevel` before translucent geometry. |
| **`1.7.10`** (Forge `1614` + LWJGL3ify + SDL3) | `atRet` of `cpw/mods/fml/common/Loader.preinitializeMods()V`. Calls `GameRegistry.registerBlock(proxyBlock, MarrowProxyItemBlock.class, name)` & `registerItem`. | `PORT`-flagged blocks attach passive `MarrowPassiveTile implements ISidedInventory` with `canUpdate() { return false; }` (**0 ticking tiles**). | `IResourcePack` in `defaultResourcePacks` + one `ISimpleBlockRenderingHandler` streaming `SECT_MODELS_PACK` quads to `Tessellator`; `EntityRenderer.renderWorld` fires `HOOK_WORLD_RENDER_INSTANCED` before `ldc "hand"`. |

- **State cardinality cap:** `MarrowProxyBlock` exposes at most `(facing: 1|4|6) × (active: 1|2) <= 12` `BlockState`s per `def_id`. High-cardinality conduit arms, fluid levels, spinning rotors, laser beams, and RS drive LEDs render in **`HOOK_WORLD_RENDER_INSTANCED`** via 1 `glDrawElementsInstanced` call per mesh archetype (`< 0.15 ms` for `10,000` instances).
- **Pure-Blood Headless E2E & Benchmarks (`packages/agent/agent` + `cli`, zero JS/TS scripts):**
  - `POST /act` adds `place_block` (`x, y, z, id, facing`), `break_block`, `interact_block` (`x, y, z, face, hand, sneak`), and `give_item` (`id, count`), executed deterministically on the server tick thread.
  - `POST /bench` adds `bench_world` (`ticks, warmup`) under `VirtualClock`, reporting `{p50_us, p99_us, max_us, heap_allocs_per_tick, active_nodes, active_edges, instanced_batches}` paired with `/screenshot` golden PNG keyframes + `5x` diff artifacts in `marrow drive`.

---

## 6. Phased Wave 5A Parallel Builder Split

**Phase 5A-0 (15-min Header Lock):** Land `wire` hook/opcode constants + `pack` section IDs (`10..13`) first so all 5 builders execute in parallel with zero file overlap.

| Builder | Exclusive File Ownership | Deliverables & Definition-of-Done Acceptance Criteria |
|---|---|---|
| **5A-1: `.clot` Content Compiler** | `packages/core/pack/`, `cli/cmd_fuse_inspect.blood` | `SECT_CONTENT_DEFS`, `SECT_RECIPE_GRAPH` (`MRCP v2` + reverse CSR + `text.TrigramIndex`), `SECT_MODELS_PACK` (JSON/OBJ -> `BakedQuad`/`DynMeshSlice`), `SECT_LOCALIZATION`, 28-hook table reader, `@budget(max_heap_allocs: 0)` `ClotView` readers + round-trip/fuzz `blood test`. |
| **5A-2: Resource, Spatial & Save Kernel** | `packages/game/resource/`, `packages/game/graph/`, `packages/game/storage/`, `packages/core/save/` *(replaces retired `packages/game/sim/`)* | `ResourceKey`/`ResourceStack` (`81k/B` fluids, `i64`), `ChunkMap` (`u64` `BlockPos` + sleep/wake), `StoragePool` + multi-conduit CSR `PortGraph`, `.wal`/`.bin` `CRC32C` + `DefIdRemap` persistence, 10k-node `@budget(max_heap_allocs: 0)` conservation & chunk-unload property tests. |
| **5A-3: Wire, SDK & `SimHost` Runtime** | `packages/core/wire/lib.blood`, `packages/core/manifest/caps.blood`, `packages/core/manifest/codegen.blood`, `packages/sdk/`, `packages/runtime/lib.blood` | `HOOK_*` `19..27`, `EV_*` `10..13`, `CMD_*` `8..13`, `QUERY_*` `7..9`, `Sim` (+14 fns) & `Gpu.draw_instanced`, `.clot` content mounting in `runtime`, `< 10 ms` zero-JVM `SimHost` tests covering place/break/interact, `slot_transfer`, recipe search, save/load, and instanced batch capture. |
| **5A-4: Instanced GPU & Pure-Blood Driver** | `packages/engine/gpu/`, `packages/agent/agent/`, `cli/cmd_drive_mcp_dev_install.blood` | Shared `.clot` `DynMesh` VBO/IBO + packed atlas uploader, Core-GL depth-tested `glDrawElementsInstanced` pass on `HOOK_WORLD_RENDER_INSTANCED`, pure-Blood `POST /act` (`place_block`, `break_block`, `interact_block`, `give_item`), `POST /bench` (`bench_world`), and `marrow drive` CLI + quarantine tests. |
| **5A-5: 3-Version Java Host & Snapshots** | `host/`, `tests/e2e/NativeE2eTest.java` | `MarrowProxyBlock` (`WorldlyContainerHolder` on `1.21.1`/`26.1.2`; `canUpdate()==false` `ISidedInventory` on `1.7.10`), `MarrowProxyItem`, `ContentRegistrar`, `MarrowVirtualPack`, hopper dirty-slot sync, and real headless `/screenshot` golden PNG keyframes across `1.7.10`, `1.21.1`, and `26.1.2`. |

---

## 7. Blood Language Features That Would Dramatically Simplify Wave 5 (`BLOOD_FEEDBACK.md` Candidates)

1. **Typed packed bitfield structs (`@bitfield(u64)`):** First-class bit-width fields for `ResourceKey` (`kind: u4, def_id: u28, meta_id: u32`), `BlockPos` (`x: i26, z: i26, y: i12`), and `EventRecord.mods`, eliminating manual shift/mask sign-extension boilerplate on signed `i26`/`i12` extraction.
2. **Compile-time `@assert_size` & `@repr(C)` zero-copy slice casts (`std.bytes.view_slice<T>([u8]) -> Option<[T]>`):** Safely casting 64-byte-aligned `.clot` `mmap` tables (`[BlockDef]`, `[BakedQuad]`, `[RecipeNode]`) on little-endian hosts without hand-written `load_u32_le` offset math.
3. **Compile-time `@no_alloc` static effect verification:** Rejecting heap allocations inside `PortGraph.step` and `ClotView` lookups at `blood check` time instead of relying solely on runtime `@budget(max_heap_allocs: 0)` traps.
4. **Stdlib `std.hash.crc32c` & `u32x8` SIMD sorted-set intersection:** Hardware SSE4.2/ARMv8 `CRC32C` for sub-millisecond `marrow_*.bin` WAL commits and SIMD galloping intersection for `text.TrigramIndex` / `TagDef` posting lists.