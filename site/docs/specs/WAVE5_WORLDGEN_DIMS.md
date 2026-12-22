# Wave 5 Spec - Bare-Metal Worldgen, Biomes, Structures & Custom Dimensions

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Feature-complete world generation, 6D multi-noise biomes, conflict-free biome modifiers, 3D density functions, caves/carvers, ores/trees/features, `.nbt` Jigsaw structures, mob spawns, custom dimensions, declarative portals, and `packages/engine/gpu` + `bloodstream` atmosphere hooks across **Minecraft `1.7.10`, `1.21.1`, and `26.1.2`**.
> **Tier-DAG Packages (`Tier(dep) < Tier(pkg)`):**
> - **Tier 0 (`caps: []`):** `packages/game/noise` (`noise`) and `packages/core/nbt` (`nbt`): pure deterministic math/codecs, zero OS/GL/FFI/JVM.
> - **Tier 1 (`caps: []`):** `packages/game/content` (`content`, depends on `wire`, `math`, `noise`, `nbt`) and `packages/sdk` (`marrow.Sim` bulk `ChunkView` extensions, gated by `caps: [.Gen]`).
> - **`.clot` Fusion (`marrow fuse`):** `packages/game/noise` compiles `DensityExpr` trees into flat postfix `DensityOp` bytecode; `packages/core/nbt` normalizes `.nbt` structure templates into palette-indexed `MNBT` blobs in `SECT_DATA_ARENA`; `packages/game/content` emits both native `"MWGN"` execution tables (`SECT_BIN_TABLES`) and pre-baked synthetic datapack JSONs (`SECT_ASSET_VFS`, `data/<ns>/worldgen/...` & `data/<ns>/dimension*`), mounted zero-copy via `mmap`.

---

## 1. Why Blood Destroys Vanilla & Modded Java Worldgen Speed

A single modern Minecraft chunk (`16 x 16 x 384`, `Y in -64..319`) contains **`98,304` voxels**, **`1,536` `4x4x4` biome quarts**, and **`1,225` `4x8x4` trilinear density corners** (`5 x 49 x 5`). Vanilla and modded Java worldgen bottleneck on three structural taxes that Blood eliminates by construction:

| Bottleneck | Vanilla / NeoForge / Fabric Java (`1.21.1` / `26.1.2`) | Marrow Native Blood (`packages/game/noise` + `ChunkBuf`) |
|---|---|---|
| **3D Density Evaluation** | Deep megamorphic `DensityFunction.compute(FunctionContext)` object graphs (`Interpolated`, `FlatCache`, `Spline`, `BlendDensity`); hundreds of virtual calls + pointer-chasing heap reads per cell. | Flat `16 B` postfix `DensityOp` tape evaluated over contiguous stack `f32` lanes (`[f32; 1225]`); zero virtual dispatch, zero heap nodes, LLVM AVX2 / ARM64 `AdvSIMD` vectorization (`@budget(max_heap_allocs: 0)`). |
| **Voxel Write Boundary** | `98,304` virtual `LevelAccessor.setBlock` / `PalettedContainer.getAndSet` calls per chunk (or `98,304` FFI crossings in naive native bridges, burning `> 1 ms` in boundary + palette-lock overhead alone). | **1 FFM/JNI crossing per stage** over one thread-local `256 KiB` off-heap `ChunkBuf`. Blood writes flat `[u16; 98304]` YZX section slices + incremental heightmaps in L2 cache; Java bulk-packs `24` `LevelChunkSection`s in one loop and skips empty air sections in `O(1)`. |
| **Mod Composition & GC** | `BiomeModifications` clone boxed `Holder<PlacedFeature>` lists, allocate `BlockPos` / `StructurePlaceSettings` per feature, and spike young-gen GC under concurrent chunk streaming. | `BiomePatch` modifiers merge at `marrow fuse` in Kahn `SECT_TOPO_ORDER` into flat CSR index tables in `.clot`. Worker threads allocate **`0 B`** on the Blood and Java heaps during steady-state generation. |

---

## 2. Chunk-Generation Pipeline & Shared `ChunkBuf` Wire ABI

### 2.1 Multi-Threaded Worker Lifecycle & Hook Bitmask (`packages/core/wire` + `packages/runtime`)
Minecraft `1.21.1` and `26.1.2` run chunk stages concurrently across background worker pools (`Worker-Main-1..N`), while `1.7.10` runs synchronously on the server thread. Marrow keeps concurrent chunk dispatch lock-free and independent of the main-thread `HostFrame`:

1. **Worker TLS Registration:** `packages/runtime` exports `@export("marrow_thread_enter") pub fn c_thread_enter() -> u32` and `@export("marrow_thread_leave") pub fn c_thread_leave(slot: u32)`. Each JVM worker thread attaches lazily via a `ThreadLocal<WorkerChunkSlot>`, calls `marrow_thread_enter()` once to initialize Blood TLS (`blood_thread_enter`) and claim a slot `0..63` backed by a 128-byte-aligned `256 KiB` `ChunkBuf` in `Arena.global()`, and detaches cleanly on pool shutdown (**never** calling `FreeLibrary` on Windows per `BLD-001`).
2. **Stage Hook Bits (`wire.HOOK_CHUNK_*`, canonical per `WAVE5_MASTER_ABI.md` Section 2.1 and `packages/core/manifest/caps.blood`):** *(Obsolete pre-master-ABI draft bits `19..23` were reassigned to content/block/chunk-load hooks.)*
   - `HOOK_CHUNK_GEN = 1u64 << 10` - Backwards-compatible single-pass decoration alias (invoked at tail of Stage 4 for simple mods such as `siphon`).
   - `HOOK_CHUNK_NOISE = 1u64 << 28` *(draft `<< 19` obsolete; now `HOOK_REGISTER_CONTENT`)* - **Stage 1:** Evaluate 6D multi-noise `4x4x4` biome quarts, beardifier terrain weights, 3D `DensityProgram` trilinear grid, stone/fluid aquifer fill, and base `WORLD_SURFACE_WG` / `OCEAN_FLOOR_WG` heightmaps.
   - `HOOK_CHUNK_SURFACE = 1u64 << 29` *(draft `<< 20` obsolete; now `HOOK_BLOCK_PLACE`)* - **Stage 2:** Run compiled `SurfaceRule` column state machine (top soil, under-surface strata, badlands bands, steep-cliff exposure, bedrock floor/ceiling).
   - `HOOK_CHUNK_CARVE = 1u64 << 30` *(draft `<< 21` obsolete; now `HOOK_BLOCK_BREAK`)* - **Stage 3:** Analytic `+-8`-chunk worm caves, ravines, and lava-aquifer floor sealing.
   - `HOOK_CHUNK_DECORATE = 1u64 << 31` *(draft `<< 22` obsolete; now `HOOK_BLOCK_INTERACT`)* - **Stage 4:** Read-only `3x3` chunk halo bound; executes `11` vanilla-ordered `DecorationStep`s (ores, trees, vegetation, `.nbt` Jigsaw structures, and initial chunk mob spawns).
   - `HOOK_PORTAL_IGNITE = 1u64 << 32` *(draft `<< 23` obsolete; now `HOOK_CHUNK_LOAD`)* - **Portal Validation:** Planar frame matcher and custom dimension transition gate.
3. **Lock-Free Dispatch & Progressive-Disclosure `marrow.Sim`:** Calling `marrow_dispatch(chunk_buf_addr, HOOK_CHUNK_*)` inspects the `u32` magic word (`0x4D43484B` `"MCHK"` vs `0x4D525731` `"MRW1"`), binding `marrow.Sim` to that worker's `ChunkBuf` with zero mutex contention. Following `anomaly-design` progressive disclosure, `Host`/`Ui`/`Gpu` stay untouched; starter mods keep `Sim.emit_column` / `Sim.emit_ore`, while full generators (`caps: [.Gen]`) use bulk `Sim.chunk_bounds() -> (i32, i32, i32, u32)`, `Sim.chunk_set_voxel(lx, y, lz, pal_id)`, `Sim.chunk_fill_section(sec, pal_id)`, `Sim.chunk_set_quart_biome(qx, qy, qz, biome_pal)`, `Sim.chunk_halo_block(dx, y, dz) -> u16`, `Sim.chunk_stamp_nbt(x, y, z, nbt_off, nbt_len, pal_id)`, and `Sim.chunk_add_spawn(entity_id, x, y, z)`.

### 2.2 Exact `ChunkBuf` Layout (`262,144 B` = `256 KiB` Exact, 128-Byte Aligned)

| Byte Offset | Size | Alignment | Region & Exact Fields (Little-Endian) |
|---|---|---|---|
| `0x00000..0x000FF` | `256 B` | `128 B` | **Header:** `0x000` `magic: u32` (`0x4D43484B`), `0x004` `abi_ver: u32` (`1`), `0x008` `mc_version_id: u32`, `0x00C` `worker_slot: u32`, `0x010` `world_seed: u64`, `0x018` `dim_hash: u64` (`xxh64("ns:id")`), `0x020` `chunk_x: i32`, `0x024` `chunk_z: i32`, `0x028` `min_y: i32` (`-64` or `0`), `0x02C` `height: u32` (`384` or `256`), `0x030` `sea_level: i32`, `0x034` `flags: u32` (`1=OWNS_GEN, 2=HAS_HALO, 4=DIRTY_VOXELS, 8=DIRTY_BIOMES`), `0x038` `block_pal_len: u16`, `0x03A` `biome_pal_len: u16`, `0x03C` `overflow_count: u16`, `0x03E` `be_count: u16`, `0x040` `spawn_count: u16`, `0x042` `stone_pal: u16` (`1`), `0x044` `fluid_pal: u16` (`2`), `0x046` `bedrock_pal: u16` (`3`), `0x048` `halo_fn_addr: u64`, `0x050..0x07F` `section_non_empty: [u16; 24]`, `0x080..0x0FF` `stage_ns: [u64; 4]` + pad |
| `0x00100..0x020FF` | `8,192 B` | `256 B` | **Local Block Palette (`[u32; 2048]`):** Maps chunk-local `u16` (`0` = Air) <-> host global `state_id: u32` (`Block.BLOCK_STATE_REGISTRY` ID on `1.21.1`/`26.1.2`; `(block_id << 4) \| meta` on `1.7.10`). Pre-seeded from `.clot` state-ID table at world load. |
| `0x02100..0x024FF` | `1,024 B` | `256 B` | **Local Biome Palette (`[u32; 256]`):** Maps chunk-local `u16` biome index <-> host `Registry<Biome>` raw ID (or `1.7.10` `BiomeGenBase.biomeID`). |
| `0x02500..0x02CFF` | `2,048 B` | `256 B` | **4 Heightmaps (`4 x [i16; 256]`, `lz * 16 + lx`):** `0` `WORLD_SURFACE_WG`, `1` `OCEAN_FLOOR_WG`, `2` `MOTION_BLOCKING`, `3` `MOTION_BLOCKING_NO_LEAVES`. |
| `0x02D00..0x038FF` | `3,072 B` | `256 B` | **Quart Biome Grid (`[u16; 1536]`, `4 x 4 x 96`):** Indexed `((qy * 4 + qz) * 4 + qx)`. Collapsed at surface `qy` into `byte[256]` on `1.7.10`. |
| `0x03900..0x338FF` | `196,608 B` | `256 B` | **Voxel Sections (`24 x [u16; 4096]`):** Exact Minecraft YZX section layout `(sec * 4096) + (ly * 256) + (lz * 16) + lx`. Sections `0..15` used on `1.7.10` (`height = 256`); `0..23` on `1.21.1`/`26.1.2` (`height = 384`). |
| `0x33900..0x3FFFF` | `50,944 B` | `256 B` | **Sideband Arena:** `0x33900..0x398FF` `2,048 x 12 B` `OverflowVoxel` (`dx: i16, y: i16, dz: i16, state_pal: u16, flags: u32` for `+-16`-block cross-chunk canopies/structures); `0x39900..0x3C8FF` `512 x 24 B` `BlockEntityStamp` (`x: i32, y: i32, z: i32, clot_nbt_off: u32, clot_nbt_len: u32, state_pal: u16, pad: u16`); `0x3C900..0x3FFFF` `880 x 16 B` `SpawnStamp` (`entity_key_id: u32, x: f32, y: f32, z: f32`). |

### 2.3 Deterministic `SplitMix64` -> `Xoroshiro128++` Seeding (`packages/game/noise`)

Every chunk stage and feature derives an isolated PRNG purely from coordinates and `xxh64` feature salts, guaranteeing bit-identical chunks regardless of worker thread scheduling order:

```blood
namespace noise

/// Zero-allocation deterministic `Xoroshiro128++` PRNG state.
@derive(Copy, Eq)
pub struct Xoroshiro128pp {
    /// Lower 64 bits of state (never simultaneously zero with `s1`).
    pub s0: u64
    /// Upper 64 bits of state.
    pub s1: u64
}

/// Mixes a 64-bit word with SplitMix64 Stafford Mix13 constants.
@overflow(wrap)
pub fn splitmix64(x: u64) -> u64 {
    let z: u64 = (x ^ (x >> 30u64)) * 0xBF58476D1CE4E5B9u64
    let z2: u64 = (z ^ (z >> 27u64)) * 0x94D049BB133111EBu64
    z2 ^ (z2 >> 31u64)
}

/// Forks a coordinate- and feature-scoped `Xoroshiro128pp` stream with zero thread-order dependence.
@overflow(wrap)
pub fn fork_chunk_rng(world_seed: u64, dim_hash: u64, cx: i32, cz: i32, step_salt: u64) -> Xoroshiro128pp {
    let coord_mix: u64 = (cx.to_i64().to_u64() * 0x9E3779B185EBCA87u64) ^ (cz.to_i64().to_u64() * 0xC2B2AE3D27D4EB4Fu64)
    let base: u64 = world_seed ^ dim_hash ^ coord_mix ^ step_salt
    let lo: u64 = splitmix64(base + 0x9E3779B97F4A7C15u64)
    let hi: u64 = splitmix64(base + 0x3C6EF372FE94F82Bu64)
    if lo == 0u64 && hi == 0u64 {
        Xoroshiro128pp { s0: 0x9E3779B97F4A7C15u64, s1: 0x6A09E667F3BCC908u64 }
    } else {
        Xoroshiro128pp { s0: lo, s1: hi }
    }
}

/// Advances `rng` by one step and returns the next 64-bit random output.
@overflow(wrap)
pub fn next_u64(mut rng: Xoroshiro128pp) -> (Xoroshiro128pp, u64) {
    let s0: u64 = rng.s0
    let s1: u64 = rng.s1
    let sum: u64 = s0 + s1
    let rot_sum: u64 = (sum << 17u64) | (sum >> 47u64)
    let out: u64 = rot_sum + s0
    let x1: u64 = s1 ^ s0
    let ns0: u64 = ((s0 << 49u64) | (s0 >> 15u64)) ^ x1 ^ (x1 << 21u64)
    let ns1: u64 = (x1 << 28u64) | (x1 >> 36u64)
    (Xoroshiro128pp { s0: ns0, s1: ns1 }, out)
}
```

---

## 3. Biomes, Surface Rules, Features, Structures & Spawns (`packages/game/content`)

### 3.1 Height-Agnostic `YAnchor` & Flat Postfix `DensityOp` Bytecode
Because `1.7.10` spans `Y in 0..255` while `1.21.1` / `26.1.2` span `Y in -64..319` (and custom dimensions choose arbitrary `min_y` / `height`), every elevation rule uses `YAnchor`:
- `YAnchor.Absolute(y)` (clamped to `[min_y, min_y + height - 1]`), `YAnchor.AboveBottom(dy)` (`min_y + dy`, placing deep Bloodstone at `Y = -48` on `1.21.1+` and `Y = +16` on `1.7.10` automatically!), and `YAnchor.BelowTop(dy)` (`min_y + height - 1 - dy`).
- `DensityProgram` compiles `Constant`, `YClampedGradient`, `Noise3D` (DoublePerlin / Simplex / Worley), `ShiftA/B`, `Spline` (hermite cubic tables), `Blend`, `Add`, `Mul`, `Min`, `Max`, `Clamp`, `Abs`, `Square`, and `Squeeze` into `16 B` `DensityOp` records evaluated over the `5 x 49 x 5` chunk corner grid and trilinearly interpolated into `4 x 8 x 4` sub-blocks, folding **cheese, spaghetti, and noodle noise caves** plus structure **beardifier** weights into a single pass.

### 3.2 Declarative `BiomeDef` & Conflict-Free `BiomePatch` Modifiers

```blood
namespace content

/// Quantized `1e-4` climate interval (`-10000` = `-1.0`, `+10000` = `+1.0`) for zero-float R-tree lookup.
@derive(Copy, Eq)
pub struct ClimateRange {
    /// Minimum quantized climate value.
    pub min_q: i16
    /// Maximum quantized climate value.
    pub max_q: i16
}

/// 6D multi-noise biome placement hyper-box matching vanilla `Climate.ParameterPoint`.
@derive(Copy, Eq)
pub struct ClimatePoint6D {
    /// Temperature parameter interval.
    pub temperature: ClimateRange
    /// Humidity / vegetation parameter interval.
    pub humidity: ClimateRange
    /// Coast-to-inland continentalness interval.
    pub continentalness: ClimateRange
    /// Flat-to-mountainous erosion interval.
    pub erosion: ClimateRange
    /// Vertical depth parameter interval (`0` surface, `> 0` cave biomes).
    pub depth: ClimateRange
    /// Ridge weirdness / PV interval.
    pub weirdness: ClimateRange
    /// Quantized tie-breaker fitness offset.
    pub offset_q: i16
}

/// Weighted entity spawn entry within one vanilla `MobCategory` ordinal (`0..6`).
@derive(Copy, Eq)
pub struct SpawnRule {
    /// Spawn category (`0=Monster, 1=Creature, 2=Ambient, 3=WaterCreature, 4=UndergroundWater, 5=Axolotls, 6=Misc`).
    pub category: u8
    /// Minimum pack size per spawn attempt.
    pub min_group: u8
    /// Maximum pack size per spawn attempt.
    pub max_group: u8
    /// Relative selection weight within `category`.
    pub weight: u16
    /// String-table ID of the entity key (for example `"siphon:ichor_wisp"`).
    pub entity_str_id: u32
}

/// Declarative biome definition compiled into `.clot` `SECT_BIN_TABLES` and synthetic datapack JSON.
pub struct BiomeDef {
    /// Canonical namespaced biome ID (for example `"siphon:crimson_highlands"`).
    pub id: str
    /// 6D multi-noise climate hyper-box.
    pub climate: ClimatePoint6D
    /// Whether rain or snow falls in this biome.
    pub has_precipitation: bool
    /// Nominal temperature scalar (`0.8` temperate, `2.0` desert, `< 0.15` snow).
    pub temp_scalar: f32
    /// Nominal downfall scalar in `[0.0, 1.0]`.
    pub downfall: f32
    /// Packed `0xRRGGBB` sky, fog, water, water-fog, optional grass (`0xFFFFFFFF` = auto), and foliage tint colors.
    pub colors_rgb: [u32; 6]
    /// Ambient loop sound event key (`""` if none).
    pub ambient_sound: str
    /// Periodic cave/mood sound event key (`""` if none).
    pub mood_sound: str
    /// Ambient particle ID rendered inside the biome (`""` if none).
    pub particle_id: str
    /// Per-tick ambient particle spawn probability.
    pub particle_prob: f32
    /// Compiled `SurfaceRule` program index in `SECT_BIN_TABLES`.
    pub surface_rule_idx: u32
    /// Carver IDs (`HOOK_CHUNK_CARVE`) active in this biome.
    pub carvers: Vec<str>
    /// Placed feature IDs bucketed across vanilla's `11` `DecorationStep` phases (`0..10`).
    pub features_by_step: Vec<Vec<str>>
    /// Weighted mob spawn rules.
    pub spawns: Vec<SpawnRule>
}
```

- **Additive `BiomePatch` Composition (Zero Vanilla Overwrites):** Mods never replace `data/minecraft/worldgen/biome/plains.json`. Instead, a mod declares `BiomePatch { selector: .Tag("minecraft:is_overworld") | .Id("minecraft:plains"), add_features: [(STEP_UNDERGROUND_ORES, "siphon:bloodstone_ore")], add_carvers: [...], add_spawns: [...], add_structures: [...] }`.
  - At `marrow fuse`, `content` sorts all `BiomePatch` entries by Kahn `SECT_TOPO_ORDER`, deduplicates `(step, feature_id)` pairs, folds them into `.clot`'s native CSR dispatch tables, and records a compact `BiomeInjectionTable` applied once at `RegistryAccess` freeze (`1.21.1`/`26.1.2`) or `BiomeGenBase` post-init (`1.7.10`). Two hundred mods can inject ores, trees, structures, and mob spawns into `minecraft:plains` simultaneously with **zero conflicts**.

### 3.3 Surface Rules, Carvers, Ores, Trees & `.nbt` Jigsaw Structures
1. **Surface Rules (`HOOK_CHUNK_SURFACE`):** Flat decision opcodes (`CondPrelimSurface`, `CondYAnchor`, `CondSteepness`, `CondWaterDepth`, `CondBiome`, `CondNoise2D`, `EmitState`) scan downward from `WORLD_SURFACE_WG[lz * 16 + lx]` once per column, placing grass/podzol/crimson-crust caps, sub-surface dirt/basalt layers, and `5`-block bedrock gradients.
2. **Carvers (`HOOK_CHUNK_CARVE`):** Deterministic `+-8`-chunk grid searches launch quadratic-Bezier tunnel worms and vertical canyons; carving checks a 1-voxel lookahead mask against ocean/aquifer fluid IDs to prevent raw water walls at chunk boundaries and fills `Y < lava_anchor` with `minecraft:lava`.
3. **Features (`HOOK_CHUNK_DECORATE`):**
   - **`OreVeinDef`:** Supports both vanilla-style scatter clusters (`Uniform` / `Triangle` `YAnchor` distribution, target replaceable-block mask, `discard_on_air_exposure: f32`) and multi-chunk 3D ridge-noise veins (`siphon` Bloodstone/Ichor).
   - **`TreeDef`:** Composes `TrunkKind` (`Straight`, `Forking`, `Giant2x2`, `Twisting`) + `FoliageKind` (`Blob`, `SpruceConical`, `CanopyFlat`, `Weeping`) + root/vine decorators. Voxels inside `(cx, cz)` write directly to `ChunkBuf.voxels`; leaves/branches crossing chunk borders (`+-16` blocks) push `OverflowVoxel` records.
4. **`StructureDef` & Jigsaw Engine (`packages/core/nbt` + `packages/game/content`):**
   - **Compile-Time `.nbt` Normalization:** `packages/core/nbt` parses vanilla Structure Block `.nbt` files (and upgrades legacy `1.7.10` schematic byte arrays), maps palette strings into `.clot` global state keys, precomputes all 4 rotations (`0°/90°/180°/270°`) of directional block properties (`facing`, `axis`, `half`, `stairs shape`), extracts `minecraft:jigsaw` socket blocks into fixed `32 B` `JigsawSocket` headers, and stores block-entity NBT payloads (`Chest` loot tables, `Spawner` data) as `64 B`-aligned `MNBT` slices in `SECT_DATA_ARENA`.
   - **Declarative `StructureDef` & Jigsaw Solver:**
```blood
/// Terrain beardifier adaptation mode around structure piece bounding boxes.
@derive(Copy, Eq)
pub enum TerrainAdapt { None, Bury, BeardThin, BeardBox, Encapsulate }

/// Grid-jittered structure set + Jigsaw template root compiled into `.clot`.
pub struct StructureDef {
    /// Canonical structure ID (for example `"siphon:ichor_shrine"`).
    pub id: str
    /// Root `JigsawPoolDef` ID for piece expansion (or single `.nbt` asset path).
    pub start_pool: str
    /// Maximum Jigsaw connector recursion depth (`1..16`).
    pub max_depth: u8
    /// Average grid spacing in chunks (`spacing > separation`).
    pub spacing_chunks: i32
    /// Minimum separation in chunks within each spacing cell.
    pub separation_chunks: i32
    /// Unique 32-bit placement salt mixed with `world_seed`.
    pub salt: u32
    /// Allowed biome selector tag (for example `"#siphon:has_ichor_shrine"`).
    pub biome_tag: str
    /// Stage 1 density adaptation mode around placed pieces.
    pub terrain_adapt: TerrainAdapt
}
```
   - **Assembly:** Analytic `O(1)` `StructureSet` start check launches a bounded-depth Jigsaw BFS over weighted `JigsawPoolDef` templates (`fallback_pool`, `Rigid` / `TerrainMatching` projection, moss/crack `StructureProcessor` decay) against a stack-allocated 64-piece AABB table, feeding `TerrainAdapt` weights into Stage 1 `HOOK_CHUNK_NOISE` and stamping `MNBT` voxels + `BlockEntityStamp` loot chests in Stage 4.

---

## 4. Custom Dimensions, Portals & `packages/engine/gpu` / `bloodstream` Effects

### 4.1 `DimensionTypeDef`, `DimensionDef` & Declarative `PortalDef`

```blood
namespace content

/// Dimension physics, height envelope, and rule flags (compiled to `dimension_type/<id>.json` + `"MWGN"`).
pub struct DimensionTypeDef {
    /// Namespaced dimension type ID (for example `"siphon:abyss_type"`).
    pub id: str
    /// Minimum block Y (multiple of `16`; clamped to `0` on `1.7.10`).
    pub min_y: i32
    /// Total vertical block span (`256` or `384` inline).
    pub height: u32
    /// Safe portal/chorus-fruit ceiling height (`<= height`).
    pub logical_height: u32
    /// Packed boolean rule bits (`bit0=skylight, 1=ceiling, 2=ultrawarm, 3=natural, 4=bed_works, 5=anchor_works, 6=piglin_safe, 7=raids`).
    pub rule_bits: u16
    /// Overworld travel multiplier (`8.0` Nether-like, `1.0` 1:1).
    pub coordinate_scale: f64
    /// Base block/sky light floor in `[0.0, 1.0]`.
    pub ambient_light: f32
    /// Locked celestial tick (`-1` = normal day/night cycle; `0..24000` = fixed sun/moon angle).
    pub fixed_time_ticks: i64
    /// Atmosphere & shader preset ID linking into `DimensionEffectsDef`.
    pub effects_id: str
}

/// Binds a `DimensionTypeDef` to either a native Blood `ChunkBuf` pipeline or an augmented vanilla preset.
pub struct DimensionDef {
    /// Namespaced dimension ID (for example `"siphon:crimson_abyss"`).
    pub id: str
    /// Referenced `DimensionTypeDef.id`.
    pub dim_type_id: str
    /// Native Blood generator pipeline ID (`""` = use `vanilla_preset` + Marrow decoration hooks).
    pub marrow_pipeline_id: str
    /// Deterministic `1.7.10` `DimensionManager` integer ID (`200..30000`, collision-checked at `marrow fuse`).
    pub legacy_num_id: i32
}

/// Declarative planar portal frame matcher and cross-dimension teleporter.
pub struct PortalDef {
    /// Namespaced portal ID (for example `"siphon:abyss_gate"`).
    pub id: str
    /// Frame block or tag key (for example `"siphon:bloodstone_bricks"`).
    pub frame_block: str
    /// Translucent interior portal block key.
    pub portal_block: str
    /// Igniter item or fluid key (`"minecraft:flint_and_steel"`, `"siphon:ichor_spark"`, etc.).
    pub igniter_key: str
    /// Bounds `(min_w, max_w, min_h, max_h)` of the hollow interior rectangle (`2..21`).
    pub inner_bounds: [u8; 4]
    /// Destination dimension ID when stepped into from the Overworld (returns to `source_dim` when inside `target_dim`).
    pub target_dim: str
    /// Packed `0xRRGGBBAA` portal membrane & particle tint.
    pub tint_rgba: u32
}
```

- **Zero-Allocation Frame Matcher (`HOOK_PORTAL_IGNITE`):** When an `igniter_key` interacts with `frame_block`, `content.match_portal_frame` scans both `X` and `Z` planes (`<= 21 x 21` bounded flood) verifying all interior air cells and complete frame borders, invokes any mod `on_portal_ignite` guard (`caps: [.Gen]`), fills the interior with `portal_block`, and on entity entry applies `coordinate_scale`, searches a `128`-block radius in `target_dim` via a persistent spatial portal-POI index, or stamps a safe arrival frame above void/lava.

### 4.2 Custom Sky, Fog, Clouds & Lightmap -> `packages/engine/gpu` & `bloodstream`
Each `DimensionEffectsDef` configures `zenith_rgb: V3`, `horizon_rgb: V3`, `fog_density: f32`, `cloud_height: f32`, `cloud_rgba: u32`, `sun_tint_rgb: V3`, `star_brightness: f32`, and `lightmap_tint_rgb: V3`:
- **Direct `BloodUbo` Coupling (Zero Extra Passes):** `packages/runtime` writes the active dimension's `xxh32` ID to `HostFrame` `0x150` and packs `DimensionEffectsDef` into `BloodUbo.extra[16..19]` (`0x680..0x6BF` inside `BloodUbo`, `0xC80..0xCBF` inside `HostFrame`):
  - `extra[16]`: `(zenith.r, zenith.g, zenith.b, fog_density)`
  - `extra[17]`: `(horizon.r, horizon.g, horizon.b, cloud_height)`
  - `extra[18]`: `(sun_tint.r, sun_tint.g, sun_tint.b, star_brightness)`
  - `extra[19]`: `(lightmap_tint.r, lightmap_tint.g, lightmap_tint.b, effects_flags)`
- When **`bloodstream`** (Tier A HDR composite + `clouds_half`, or Tier B `1.21.1` Sodium Forward+) is active, its GLSL sky, volumetric cloud, aerial-perspective fog, and torch/sky lightmap shaders blend directly from `extra[16..19]`. When `bloodstream` is disabled, `host` reads those exact 16 floats from `HostFrame` inside `DimensionSpecialEffects` (`1.21.1`/`26.1.2`) or `WorldProvider` + `IRenderHandler` (`1.7.10`) for 1:1 visual parity.

---

## 5. Cross-Version Razor-Thin `host` Strategy (`< 230` LOC Java Added)

Java holds **zero** noise math, **zero** NBT parsing logic, and **zero** Mixins. All three hosts bind one native `.clot` source of truth through two small primitives:

1. **In-Memory `.clot` Datapack (`MarrowPackResources.java`, `~55` LOC, shared by `1.21.1` & `26.1.2`):**
   - Implements `PackResources` injected into `PackRepository` as built-in `SERVER_DATA` + `CLIENT_RESOURCES` pack `"marrow:clot"`.
   - `getResource(type, loc)` hashes `"data/<ns>/<path>"` with `xxh64` and streams bytes straight from `mmap` via `marrow_query(QUERY_ASSET_BYTES, hash, ...)`. Mojang's native `RegistryDataLoader` freezes every custom `DimensionType`, `LevelStem`, `Biome`, biome tag, and `marrow:chunk_gen` world preset cleanly at world load with **zero disk extraction** and **zero reflection on frozen registries**.
2. **Single `MarrowChunkGenerator` + Vanilla Stage Hook (`~95` LOC across `host-1.21.1` & `host-26.1.2`):**
   - Registers `MapCodec<MarrowChunkGenerator>` (`"marrow:chunk_gen"`). Each stage (`fillFromNoise`, `buildSurface`, `applyCarvers`, `applyBiomeDecoration`) grabs the worker thread's `ChunkBuf` (`marrow_thread_enter()`), fires `marrow_dispatch(chunkBufAddr, HOOK_CHUNK_*)`, and bulk-transfers non-empty `LevelChunkSection` `PalettedContainer`s + `OverflowVoxel` / `BlockEntityStamp` / `SpawnStamp` sidebands.
   - `getBaseHeight` / `getBaseColumn` (`/locate` & structure height probes) call `marrow_query(QUERY_COLUMN_HEIGHT, packed_dim_x_z, out)` in `< 2 us` without allocating a `ChunkBuf`.
   - For vanilla `NoiseBasedChunkGenerator` dimensions, a 2-instruction `java.lang.classfile.ClassFile` tail hook on `applyCarvers` and `applyBiomeDecoration` runs `BiomePatch` carvers, ores, trees, and structures when `(activeHooksMask & HOOK_CHUNK_DECORATE) != 0L`.
   - **Version-specific delta:** `host-1.21.1` bridges both Vanilla `AppClassLoader` and NeoForge `21.1.x` `RegisterEvent`; `host-26.1.2` uses Java 25 FFM `Linker.Option.critical(false)` and `26.1.2` Mojmap `PalettedContainer` descriptors.
3. **`1.7.10` Imperative Adapter (`host-1.7.10`, `~75` LOC, LWJGL3ify SRG):**
   - At `HOOK_INIT`, reads `.clot`'s `"MWGN"` binary table (`QUERY_WORLDGEN_TABLE`), instantiating `MarrowBiomeGenBase extends BiomeGenBase` (`0..255` IDs, colors, `spawnable*List`s) and registering custom dimensions via `DimensionManager.registerProviderType` / `registerDimension(legacy_num_id, ...)` backed by `MarrowWorldProvider` + `MarrowChunkProvider`.
   - `provideChunk(cx, cz)` invokes `HOOK_CHUNK_NOISE | HOOK_CHUNK_SURFACE | HOOK_CHUNK_CARVE` in one fused call (`min_y = 0, height = 256`) and bulk-populates `ExtendedBlockStorage[16]` (`byte[4096]` + metadata `NibbleArray`) + `byte[256]` biomes; `populate(prov, cx, cz)` runs `HOOK_CHUNK_DECORATE` with `+8, +8` offset (plus a 2-instruction `ClassFile` tail hook on `ChunkProviderServer.func_73153_a` for vanilla dimensions).

---

## 6. E2E Verification, Benchmarks, Golden Snapshots & Blood Wishlist

### 6.1 Unit, Property & Zero-Allocation Gates (`blood test`)
- **Cross-OS Seed-Determinism Digest (`marrow.SimHost`, `< 10 ms`):** Generate a `4 x 4` chunk grid (`16` chunks, seed `0x51F02026CAFEBEEFu64`) in forward, reverse, and shuffled chunk orders; assert bit-identical `BLAKE3-256` over `(voxels, quart_biomes, heightmaps, overflow_voxels)` across Windows `x86_64` (`0.0.12`) and macOS `arm64` (`0.0.13`).
- **Hot-Path Allocation Gate:** Wrap `noise.eval_density_chunk`, `content.apply_surface_rules`, `content.carve_chunk`, `content.decorate_chunk`, and `content.match_portal_frame` in `priv fn` tests carrying `@budget(max_heap_allocs: 0)`.
- **Property & Quarantine Fuzzing:** Verify `MNBT` 4-way block-state rotation round-trips, Jigsaw bounded-depth AABB non-overlap, `YAnchor.AboveBottom` parity across `(-64, 384)` vs `(0, 256)`, 200-mod `BiomePatch` Kahn-order determinism, and 3-in-60 worker-thread trap quarantine (a trapping mod in `HOOK_CHUNK_DECORATE` is disabled cleanly without corrupting `ChunkBuf` or crashing worker threads).

### 6.2 `ms/chunk` Benchmark & Real Multi-Version Golden Keyframes
1. **Benchmark (`marrow bench --worldgen`):** Measures cold `1,024`-chunk (`32 x 32` spiral) `p50`/`p95`/`p99` `ms/chunk` and heap `B/chunk` across **(a)** pure-Blood `ChunkBuf`, **(b)** in-JVM `MarrowChunkGenerator` (FFM/JNI + `PalettedContainer` upload), and **(c)** vanilla Java `NoiseBasedChunkGenerator` (`1.21.1` / `26.1.2`) & `ChunkProviderGenerate` (`1.7.10`), writing hardware receipts to `tests/bench/receipts/worldgen_<host>_<mc>.json` (`null` until measured on hardware).
2. **Headless Live-Game Snapshots (`marrow e2e` + `packages/agent/agent` `/screenshot?stage=final` across `1.7.10`, `1.21.1`, `26.1.2`):**
   - `worldgen_crimson_biome_<ver>.png`: Fixed-seed teleport overlooking `siphon:crimson_highlands`, custom trees, and a spawned `.nbt` Jigsaw `siphon:ichor_shrine`.
   - `worldgen_ore_cutaway_<ver>.png`: Underground carved cavern face exposing a `YAnchor.AboveBottom(16)` `siphon:bloodstone_ore` vein (`Y = -48` on `1.21.1`/`26.1.2`; `Y = +16` on `1.7.10`).
   - `worldgen_portal_abyss_<ver>.png`: Build and ignite a `4 x 5` Bloodstone portal via `POST /act`, assert `GET /state` transition into `siphon:crimson_abyss`, and capture custom `BloodUbo.extra[16..19]` crimson sky/fog/volumetric cloud & lightmap grading (diffed via `marrow diff-png` with `5x` diff inspection).

### 6.3 Blood Language & Runtime Wishlist (`site/docs/ledgers/BLOOD_FEEDBACK.md`)
- **`BLD-W5-1` - Portable `f32x4` / `f32x8` SIMD with non-contracted IEEE-754 FMA mode (extends `BLD-014`):** Explicit SIMD lanes for 3D Simplex/Perlin `DensityOp` kernels with strict non-contracted `mul`+`add` rounding so `x86_64` AVX2 and `arm64` `AdvSIMD` emit bit-identical `f32` terrain densities.
- **`BLD-W5-2` - Idempotent 1-load foreign worker-thread TLS attach & zero-retention slabs (extends `BLD-016`):** Fast `blood_thread_ensure_attached()` for JVM `ForkJoinPool` / background worker threads with configurable `0 B` idle slab retention across 32+ threads.
- **`BLD-W5-3` - Unreserve `region` keyword or support raw identifiers `r#region` (extends `BLD-011`):** Eliminates awkward identifier renaming around Minecraft `.mca` regions, `WorldGenRegion` halos, and `StructureSet` placement regions.
- **`BLD-W5-4` - `std.meta.embed_bytes` & `const fn` LUT generation (extends `BLD-013`):** Compile-time embedding for Perlin gradient tables and builtin `.nbt` test fixtures without hex-array boilerplate.