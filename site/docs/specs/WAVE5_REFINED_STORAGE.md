# Wave 5 Spec: Refined Storage + JEI Companion Slice in Blood

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Architecture, License Audit & Disjoint Builder Swarm Plan (`Wave 5B`, layered on `WAVE5_CONTENT_BRIDGE.md` `Wave 5A`)
> **Targets:** `mods/refinedstorage` + `mods/jei` (`1.7.10` · `1.21.1` · `26.1.2` across Windows `x86_64`, macOS `arm64`, Linux `x86_64`)
> **Upstream Asset Baselines (Unofficial Marrow Ports):** `refinedmods/refinedstorage2` (`MIT`) and `mezz/JustEnoughItems` (`MIT`) - **100% clean-room Blood rewrite, zero upstream Java/Gradle copied.**

---

## 1. Upstream License & Asset Audit Verdict

All upstream inspection was performed read-only against immutable Git trees via the GitHub API. Both repositories carry permissive **MIT** root licenses and are **APPROVED** for static asset, localization, and recipe-data baking into `.clot` sections `7` and `10..13` under the attribution and exclusion rules below.

### 1.1 Pinned Upstream Commits & Gradle Module Topologies

| Upstream Repository | Branch | Pinned Commit SHA (`CommitDate`) | Root License | Gradle Subprojects Audited |
|---|---|---|---|---|
| `refinedmods/refinedstorage2` | `develop` | `2cc9de770b9bdfce58c0260efd5a474f5b675fe9` (`2026-12-21T22:21:07Z`) | `MIT` (`LICENSE.md`, `1,095 B`: `Copyright © 2020 - 2026 Refined Mods`) | `14`: `core-api`, `resource-api`, `storage-api`, `query-parser`, `autocrafting-api`, `network-api`, `network`, `common-api`, `common`, `fabric`, `fabric-api`, `neoforge`, `neoforge-api`, `network-test` |
| `refinedmods/refinedstorage` *(v1 cross-check)* | `develop` | `60ce906c1699b0230d3736d30ecec0894c5ea5d5` (`2025-04-05T09:24:03Z`) | `MIT` (`LICENSE.md`: `Copyright © 2015 - 2025 Refined Mods`) | Cross-checked for v1 legacy device names (`Crafter`, `Disk Manipulator`, `64k..4096k` mB fluid disks) and historical NBT/chunk-ban bug reports |
| `mezz/JustEnoughItems` | `26.4` (`1.21.1` ref) | `80ccd3ea0d95f27da234a6a7fc11299d97bb35e1` (`2026-12-20T02:58:53Z`)<br>`1.21.1`: `ad3a87fe797cffc502fd3cb7ee97734f45adbc37` | `MIT` (`LICENSE.txt`, `1,076 B`: `Copyright (c) 2014-2015 mezz`) | `8`: `Changelog`, `Common`, `Fabric`, `NeoForge`, `VanillaServer`, `Library`, `Debug`, `Gui` (`0` nested third-party `LICENSE*`/`NOTICE*` files in `1,866`-entry tree) |

### 1.2 Mandatory Exclusion List (Never Import, Bake, or Commit)

1. **Nested BSD-3-Clause `abego/treelayout` (`19` files, `103,660 B`):** `refinedstorage-common/src/main/java/com/refinedmods/refinedstorage/common/repackage/org/abego/treelayout/` carries a nested `BSD 3-Clause License` (`Copyright (c) 2011, abego Software GmbH, Germany`). **Strictly excluded:** zero files under `repackage/org/abego/` may be read by asset tooling or copied; Marrow's autocrafting tree preview uses a clean-room 40-line pure-Blood layered-DAG layout in `ui_autocraft.blood`.
2. **Documentation, Fan-Art & Third-Party Addon Captures (`141` PNGs outside `src/main/resources`):** `docs/assets/` (contains community fan art `cyanide-art.png`, `gustonia-art.png`, `gustonia-art-2.png`, `anniversary-cape.png`, and third-party mod screenshots `emi-*.png`, `rei-*.png`, `curios.png`, `trinkets.png`, `addons/mekanism/*.png`), `images/carousel-*.png`, `images/logo*.png`, `.idea/icon.png`, and `.agents/`. **Strictly excluded.**
3. **All Upstream Source & Build Scripts:** Zero `.java`, `.gradle.kts`, `.accesswidener`, or `accesstransformer.cfg` files.

### 1.3 Verified MIT Runtime Asset & Data Inventory Eligible for Offline `.clot` Baking

| Source Path Prefix | Category | Exact File Count | Exact Byte Size | Offline `.clot` Section Target (`WAVE5_CONTENT_BRIDGE.md`) |
|---|---|---:|---:|---|
| `refinedstorage-common/.../assets/refinedstorage/textures/` | Block/item/GUI `.png` (`721`) + `icon.png` (`1`) + `.mcmeta` (`27`) | `749` | `1,742,203 B` | `SECT_TEX_ATLAS` (`7`) + `SECT_ASSET_VFS` (`4`) via pure-Blood `marrow import-rs` |
| `refinedstorage-common/.../assets/refinedstorage/models/` | Block & item geometry `.json` | `529` | `253,869 B` | `SECT_MODELS_PACK` (`12`, `"MMDL"` `BakedQuad` + `DynMeshSlice` LED/cable quads) |
| `refinedstorage-common/.../assets/refinedstorage/blockstates/` | Blockstate variant/multipart `.json` | `368` | `461,321 B` | `SECT_CONTENT_DEFS` (`10`, `"MCDF"` `368` `BlockDef` records) |
| `refinedstorage-common/.../assets/refinedstorage/items/` | `1.21.4+` / `26.x` item model definitions | `423` | `68,795 B` | `SECT_CONTENT_DEFS` (`10`, `"MCDF"` `423` `ItemDef` records) |
| `refinedstorage-common/.../assets/refinedstorage/sounds*` | `sounds/wrench.ogg` (`7,779 B`) + `sounds.json` (`124 B`) | `2` | `7,903 B` | `SECT_ASSET_VFS` (`4`) |
| `refinedstorage-common/.../assets/refinedstorage/lang/` | `19` locale JSONs (`en_us.json` = `84,514 B`) | `19` | `1,511,137 B` | `SECT_LOCALIZATION` (`13`, `"MLOC"`) + frozen `text.TrigramIndex` (`packages/core/text`) |
| `refinedstorage-common/.../data/{refinedstorage,c}/` | Recipes (`524`), loot tables (`368`), advancements (`114`), tags (`30`) | `1,036` | `458,487 B` | `SECT_RECIPE_GRAPH` (`11`, `"MRCP"` v2) + `TagDef` CSR in `SECT_CONTENT_DEFS` |
| `Common/src/main/resources/assets/jei/` | GUI sprite `.png` (`51`), `.mcmeta` (`21`), `lang/*.json` (`34`) | `106` | `610,022 B` | `packages/engine/ui` draws vector SDF chrome; optional icon glyphs + `en_us` keys baked |

Both mod directories (`mods/refinedstorage/LICENSE-UPSTREAM.md`, `mods/jei/LICENSE-UPSTREAM.md`) MUST preserve verbatim upstream MIT copyright notices, credit **Refined Mods** (RaoulVDberge and contributors) and **mezz**, and label both mods prominently as **unofficial clean-room Blood ports for Marrow**.

---

## 2. Upstream Content Inventory & Phased Priority Tiers

### 2.1 Exact Upstream Registry Reconciliation (`refinedstorage2` @ `2cc9de77`)

- **`38` Functional Block Families -> `368` Registered Block IDs (`368` `blockstates/*.json`):**
  - **`22` Sixteen-Color Dyed Families (`22 x 16 = 352` block IDs):** `cable` and the `5` bus families (`importer`, `exporter`, `external_storage`, `constructor`, `destructor`) default to unprefixed `gray` (`6` families, matching upstream `refinedstorage2` @ `2cc9de77`); the remaining `16` network device families (`controller`, `creative_controller`, `grid`, `crafting_grid`, `pattern_grid`, `detector`, `wireless_transmitter`, `network_receiver`, `network_transmitter`, `security_manager`, `relay`, `disk_interface`, `autocrafter`, `autocrafter_manager`, `autocrafting_monitor`, `network_monitor`) default to unprefixed `light_blue`.
  - **`16` Uncolored Block IDs:** `machine_casing`, `disk_drive`, `interface`, `storage_monitor`, `portable_grid`, `creative_portable_grid`, `5` Item Storage Blocks (`1k`, `4k`, `16k`, `64k`, `creative`), and `5` Fluid Storage Blocks (`64b`, `256b`, `1024b`, `4096b`, `creative`).
- **`55` Pure Non-Block Items (`368 + 55 = 423` Total Item IDs; `524` Recipes = `336` Coloring + `188` Crafting/Smelting/Upgrade):**
  - **Storage Disks (`10`) & Housing (`1`):** Item disks `1k` (`1,024`), `4k` (`4,096`), `16k` (`16,384`), `64k` (`65,536`), `creative`; Fluid disks `64b` (`64` B = `64k` mB), `256b` (`256` B = `256k` mB), `1024b` (`1,024` B = `1024k` mB), `4096b` (`4,096` B = `4096k` mB), `creative` *(stored in `resource.ResourceStack` (`packages/game/resource`) exact `81,000` units/Bucket = `81` units/mB so bucket/bottle/ingot math is remainder-free)*; `storage_housing`.
  - **Storage Parts (`8`):** `1k/4k/16k/64k_storage_part` + `64b/256b/1024b/4096b_fluid_storage_part`.
  - **Upgrades (`11` = `1` Blank + `10` Functional):** `upgrade`, `speed_upgrade`, `stack_upgrade`, `fortune_1_upgrade`, `fortune_2_upgrade`, `fortune_3_upgrade`, `silk_touch_upgrade`, `regulator_upgrade`, `autocrafting_upgrade`, `range_upgrade`, `creative_range_upgrade`.
  - **Processors & Crafting Cores (`13`):** `silicon`, `processor_binding`, `quartz_enriched_iron`, `quartz_enriched_copper`, `raw_{basic,improved,advanced}_processor`, `{basic,improved,advanced}_processor`, `construction_core`, `destruction_core`, `pattern`.
  - **Tools, Cards & Handheld Wireless Terminals (`12`):** `wrench`, `configuration_card`, `network_card`, `security_card`, `fallback_security_card`, `{,creative_}wireless_grid`, `{,creative_}wireless_autocrafting_monitor`, `{,creative_}wireless_network_monitor`, `debug_stick`.

### 2.2 Phased Delivery Scope

1. **Phase 1 - Playable Showcase & Megabase Killer (Mandatory Wave 5 Gate):**
   - **Controller, 16-Color Cables & Energy:** `Controller` (`1,000 FE` base buffer, exact `DefaultEnergyUsage` per-node drain: `Cable=0`, `Importer/Exporter=2`, `Interface=4`, `ExternalStorage=6`, `Grid=10`, `Crafting/PatternGrid=14`, `DiskDrive=10+4/disk`, `Autocrafter=4+2/pattern`, `AutocrafterManager/Monitor=16`), `Creative Controller`, 16-color `Cable` (same-color & default-gray connectivity, wrench recolor/disconnect), `Machine Casing`, processors/parts/housing recipes.
   - **Disk Drive, Disks, Storage Blocks & Event-Driven External Storage:** `Disk Drive` (`8` slots with GPU-instanced LED status quads via `HOOK_WORLD_RENDER_INSTANCED`), all `10` Item/Fluid/Creative Disks & `10` Storage Blocks, and **`External Storage`** reading vanilla chests/barrels/hoppers (`EV_INVENTORY_DELTA`), Mekanism tanks/bins, Ender IO banks, and Storage Drawers over `resource.Inventory` / `storage.StorageNetwork` *(draft: `StoragePool`)* via **`gen: u32` dirty-change notifications** (zero blind per-tick slot polling).
   - **1-Draw-Call Grids (`packages/engine/ui`):** `Grid`, `Crafting Grid` (`3x3` persistent matrix with live network refill), and `Pattern Grid` (crafting, processing, stonecutter, smithing modes), rendered via Marrow's 1-draw-call SDF `Ui` service (`CMD_OPEN_SCREEN`) with `< 50 us` `text.TrigramIndex` search, `@mod`, `#tag`, `$tooltip`, boolean `|` OR / `-` negation filters, and sort by **Count**, **Name**, **ID**, or **Last Modified**.
   - **Logistics & Upgrades:** `Importer`, `Exporter`, `Interface` (stock-keeping export/import buffer), plus `Speed`, `Stack`, `Fortune 1–3`, `Silk Touch`, `Regulator`, `Autocrafting`, `Range`, and `Creative Range` upgrades.
   - **First-Principles Autocrafting:** `Pattern`, `Autocrafter` (`9` pattern slots, lock-until-outputs / pulse modes, chained crafter sharing), `Autocrafter Manager`, `Autocrafting Monitor`, iterative flat-DAG `AutocraftSolver`, cyclic-recipe detection, fuzzy/tag/fluid-substitute matching, reusable catalysts/buckets, multi-crafter parallel wave dispatch, live tree/list preview, and atomic partial/full cancel rollback.
2. **Phase 2 - Full Parity Expansion:**
   - **Wireless & Cross-Dimension Links:** `Wireless Transmitter`, `Wireless Grid` / `Crafting Grid` / `Autocrafting Monitor` / `Network Monitor`, `Network Transmitter` + `Network Receiver` + `Network Card` (cross-dimension `PortGraph` bridge).
   - **World Actors, Sub-Networks & Security:** `Constructor` & `Destructor` (Fortune/Silk Touch block breaking & block/fluid placement), `Detector`, `Disk Interface` *(RS2 successor to RS1 `Disk Manipulator`)*, `Portable Grid`, `Relay` *(covering RS1 `Switcher` redstone power/filter/access sub-network gating)*, `Security Manager` + `Security Card` / `Fallback Security Card`, `Storage Monitor` (GPU-instanced front-face stack icon + count), `Network Monitor`, `Configuration Card`, `Wrench`.
3. **Companion Slice - `mods/jei` (`< 1 ms` Recipe & Ingredient Index):**
   - Eliminates the **`19.66 s` JEI runtime startup tax** observed in `352`-mod ATM10-class packs (`45.80 s` total client boot in `tests/bench/receipts/prism_startup.json`, where legacy JEI plugin discovery, `RecipeManager` cartesian tag expansion, tooltip baking, and suffix-tree construction burn `~19.66 s`).
   - Mounts pre-baked `.clot` `SECT_RECIPE_GRAPH` (`11`, `"MRCP"` v2 reverse CSR `by_output` / `by_input` + frozen `text.TrigramIndex`) in **`< 1 ms`** via `mmap` (`0` runtime JSON parses), providing right-docked paginated ingredient overlay, left bookmark rail (`A`), `R` (Recipes) & `U` (Uses/Catalysts) modal views, bidirectional Grid search sync, and **1-click `[+]` shift-fill** into RS `Crafting Grid`, RS `Pattern Grid` (crafting & processing), and Mekanism / Ender IO machine slots.

---

## 3. Seven Real Refined Storage Bugs & Bottlenecks Killed From Day One

| # | Upstream Failure Class & Issue IDs | Root Cause in Java RS1 / RS2 | First-Principles Blood Fix in `mods/refinedstorage` |
|---|---|---|---|
| **1** | **Autocrafting freezes & 5-second timeouts** on deep parts (`RS2 #1100`, `#1271`, `#987`; `RS1 #838`, `#523`) | `CraftingCalculatorImpl` + `CraftingTree` recursively expands branches without DAG batch folding; `TimeoutableCancellationToken` aborts after `5,000 ms` even on `64k`/`4096k` parts. | **Iterative flat-DAG `AutocraftSolver`:** Topological demand folding computes `batches = ceil(deficit / out_yield)` once per shared intermediate in `O(V + E)` (`< 250 us` for `5,000`-step chains, zero recursion). |
| **2** | **NBT disk corruption, chunk-bans & `1 MiB` Netty disconnects** (`RS1 #996`, `#3070`, `#986`) | Storing thousands of item stacks inside chunk/player NBT or sending monolithic Grid packets breaches Netty's `1,048,576 B` frame limit. | **Out-of-chunk binary disk files** (`<world>/data/marrow_rs_disks/<uuid>.bin`, CRC-32C + `.wal` atomic rename + `DefIdRemap`). Disk items carry only `32 B` (`uuid` + summary); Grids stream `64`-row paginated deltas. |
| **3** | **External Storage TPS & GC spikes** (`RS2 #1233`, `#1428`; `RS1 #2636`) | External Storage polls & diffs full `Map<ResourceKey, Long>` snapshots across attached chests/drawers every tick, thrashing heap memory under farm automation. | **Unified `StorageView` over `resource.Inventory` / `storage.ExternalSource` `gen: u32` + `EV_INVENTORY_DELTA`:** Idle External Storages perform a single `O(1)` `last_seen_gen == span_gen` integer check (`0` slot reads when unchanged). |
| **4** | **`100k+`-stack Grid open freeze & JEI sync frame drops** (`RS2 #1190`, `#1401`, `#990`) | Opening or typing in a Grid streams/sorts boxed `GridResource` objects and re-evaluates tooltip strings on the render thread. | **Append-only `DeltaRing` + `text.TrigramIndex` + virtualized SDF viewport:** Client maintains a warm SoA table, intersects CSR trigram postings in `< 50 us`, and draws only the `~72` visible cells in 1 draw call. |
| **5** | **Cyclic pattern deadlocks & `0%` stuck processing tasks** (`RS2 #1414`, `#1432`; `RS1 #935`, `#1024`) | Mutual pattern cycles (`Ingot <-> Block`, catalyst loops) stall recursive branches; processing tasks stay at `0%` until final output completion. | **3-color iterative cycle detector (`Unvisited`/`Visiting`/`Resolved`)** prunes back-edges in `O(1)` and tries alternate non-cyclic patterns; `PendingOutputLedger` updates task `%` on every intermediate machine deposit. |
| **6** | **Priority tie bugs, cable tick overhead & chunk-unload splits** (`RS2 #1276`, `#1206`; `RS1 #1255`) | Per-cable BlockEntity ticking, unstable priority ties across filtered buses, and severing graph edges when a middle chunk unloads. | **Zero-BlockEntity passive cables** + **`graph.ChunkSpatialIndex` `awake` bit** *(draft: `ChunkMap`)* (`HOOK_CHUNK_UNLOAD` sleeps local buses without severing network edges!) + deterministic `(priority DESC, mount_seq ASC)` CSR buckets. |
| **7** | **Fluid/item extraction dupes, voiding & `<= 0` crashes** (`RS2 #1317`, `#1230`; `RS1 #3684`, `#3751`) | Unreserved window between calculation and extraction allows concurrent tasks/exporters to double-claim stock or crash on `0`-amount requests. | **Two-phase `reserve -> commit / rollback` ledger:** Checked positive `i64` arithmetic; task launch atomically increments `reserved[row]` so buses/players only observe `totals[row] - reserved[row]`. |

---

## 4. First-Principles Blood Package & Data-Model Architecture

Both packages live at the **Mod tier** (`caps: []` in `package.blood`, zero OS/FFI capabilities in mod code), comply with `MARROW_ARCHITECTURE.md` Section 0 (`blood 0.0.12` + `0.0.13` portable subset), and depend strictly on lower tiers (`marrow`, `text`, `resource`, `storage`, `craft`, `save`, `wire`, `pack`, `content`, `net`; legacy `packages/game/sim` was retired and deleted in `BLK-012`). **`refinedstorage` and `jei` have zero horizontal dependency on each other**; recipe transfer exchanges a fixed `64 B` `@repr(C)` `RecipeTransferMsg` over `marrow.channel_hash("marrow:recipe_transfer")`.

### 4.1 Package & Engine Manifests (`package.blood` + `marrow.blood`)

```blood
// mods/refinedstorage/package.blood
Package {
    name: "refinedstorage"
    caps: []
    unloaded: ["mods/refinedstorage/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "text", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "storage", caps: [] },
        Dep { name: "craft", caps: [] },
        Dep { name: "save", caps: [] },
        Dep { name: "wire", caps: [] },
        Dep { name: "pack", caps: [] },
    ]
}
```

```blood
// mods/refinedstorage/marrow.blood
Mod {
    id: "refinedstorage"
    name: "Refined Storage"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.WorldRead, .WorldWrite, .Machine, .Render, .Hud, .Input, .Net]
    hooks: [
        .ServerTick, .ClientTick, .Hud2d, .Input, .NetC2s, .NetS2c,
        .BlockPlace, .BlockBreak, .BlockInteract, .ChunkLoad, .ChunkUnload,
        .WorldLoad, .WorldSave, .WorldRenderInstanced
    ]
    deps: []
}
```

- **`mods/jei`** uses the exact same `caps: []` `package.blood` (deps include `marrow`, `text`, `resource`, `storage`, `craft`, `save`; see `mods/jei/package.blood`) and declares `side: .Client`, `caps: [.Hud, .Input, .Net]`, `hooks: [.ClientTick, .Hud2d, .Input]` in `mods/jei/marrow.blood`.

### 4.2 `StorageLedger`, Priority Buckets & Incremental `DeltaRing` (`ledger.blood`)

Refined Storage reuses `resource.ResourceKey` (`u64`: `kind:4 | def_id:28 | meta_id:32`, where `meta_id == 0` is a single `u64` integer compare and non-zero `meta_id` indexes canonical `packages/game/component` `ComponentInternTable` / `"MCP1"`, replacing retired `packages/game/resource/meta.blood`) and `resource.ResourceStack` (`16 B`, exact `81,000` units/Bucket for fluids and chemicals):

```blood
namespace refinedstorage

/// Single 24-byte mutation record appended to `StorageLedger.delta_ring` for zero-rescan Grid sync.
@repr(C) @derive(Copy, Eq)
pub struct DeltaEntry {
    /// Monotonic network mutation sequence number (`> 0`).
    pub seq: u64
    /// Dense row index inside `StorageLedger` SoA arrays.
    pub row_id: u32
    /// Packed actor kind (`0` player, `1` importer/interface, `2` autocrafter, `3` external view).
    pub actor_kind: u32
    /// Updated physical total (`0` removes the row from uncraftable Grid display).
    pub new_total: i64
}

/// Mounted disk or external-storage descriptor sorted into deterministic priority buckets.
@derive(Copy, Eq)
pub struct StorageBackend {
    /// Handle into `DiskStore` (`is_external == false`) or `storage.ExternalSource` / `resource.Inventory` (`is_external == true`).
    pub handle: u32
    /// User-configured priority (`i32`; ties broken by monotonic `mount_seq: u32`).
    pub priority: i32
    /// Monotonic attachment order for deterministic tie-breaking.
    pub mount_seq: u32
    /// Last observed `storage.ExternalSource` / `resource.Inventory` generation (`O(1)` dirty gate for External Storage).
    pub last_seen_gen: u32
    /// Access & filter flags (`bit 0` insert, `bit 1` extract, `bit 2` whitelist, `bit 3` fuzzy, `bit 4` void_excess, `bit 5` is_external).
    pub mode_flags: u8
    /// Resource domain mask (`1` Item, `2` Fluid, `4` Chemical).
    pub domain_mask: u8
    /// Filter slice offset inside `NetworkFilterArena`.
    pub filter_off: u16
}

/// SoA mass-storage ledger indexing millions of items/fluids with `O(1)` lookup and incremental delta sync.
pub struct StorageLedger {
    /// Power-of-two Robin-Hood hash slots storing `row_id + 1` (`0u32` = empty, `0xFFFFFFFFu32` = tombstone).
    pub hash_slots: Vec<u32>
    /// Dense `resource.ResourceKey` (`u64`) per `row_id`.
    pub keys: Vec<resource.ResourceKey>
    /// Total physical units across all awake mounted disks and external views (`>= reserved[row_id]`).
    pub totals: Vec<i64>
    /// Units locked by active `AutocraftTask` reservations (invisible to Exporters and manual extraction).
    pub reserved: Vec<i64>
    /// Server tick of most recent mutation for `$last_modified` sorting.
    pub last_tick: Vec<u64>
    /// Row state bitmask (`bit 0` craftable pattern exists, `bit 1` pinned).
    pub row_flags: Vec<u8>
    /// Backend indices ordered `(priority DESC, mount_seq ASC)` for `insert`.
    pub insert_order: Vec<u32>
    /// Backend indices ordered `(priority ASC, mount_seq DESC)` so `extract` drains lower-priority buffers first.
    pub extract_order: Vec<u32>
    /// Monotonic ledger sequence incremented on every net row change.
    pub head_seq: u64
    /// Fixed `4,096`-slot circular delta buffer (`seq & 4095u64`) feeding subscribed open Grids.
    pub delta_ring: Vec<DeltaEntry>
}
```

- **Zero-Resend Grid Sync:** Open Grid sessions store `acked_seq: u64`. When `acked_seq == ledger.head_seq`, **0 bytes** cross `PacketArena`. When `1 <= ledger.head_seq - acked_seq <= 4096`, the server sends coalesced `DeltaEntry` frames (`<= 64` rows/packet, `< 1.6 KiB`). Initial Grid open or `> 4,096`-row lag bursts stream a non-blocking `64`-row/tick cursor snapshot so `100,000`-item networks never stall FPS or exceed `2 KiB`/packet.

### 4.3 Iterative Flat-DAG `AutocraftSolver` & Parallel `TaskExecutor` (`autocraft.blood`)

```blood
/// Bounded result code returned by `AutocraftSolver.solve`.
@derive(Copy, Eq)
pub enum SolveStatus {
    /// Complete plan ready; all leaf requirements satisfied from `totals - reserved`.
    Ready
    /// Plan computed with missing leaf ingredients listed for red preview highlighting.
    MissingInputs
    /// Directed cycle detected along the active `Visiting` pattern chain.
    CycleDetected
    /// Iteration budget (`max_steps`) exceeded or checked `i64` batch count overflowed.
    BudgetOrOverflow
}

/// Explicit stack frame for non-recursive topological demand folding.
@derive(Copy, Eq)
pub struct SolveFrame {
    /// Target `StorageLedger` row or `TagDef` index being satisfied.
    pub target_id: u32
    /// Selected pattern index inside `PatternRepo`.
    pub pattern_idx: u32
    /// Current ingredient cursor (`0..ing_len`).
    pub ing_cursor: u16
    /// State-machine phase (`0u8` DeductStock, `1u8` PushChildren, `2u8` CommitWave).
    pub phase: u8
    /// Pattern execution class (`0u8` InternalCraft, `1u8` ExternalMachine, `2u8` Stonecut, `3u8` Smithing).
    pub kind: u8
    /// Net output quantity demanded from this frame.
    pub requested_qty: i64
}

/// Reusable, zero-recursion autocrafting solver workspace.
pub struct AutocraftSolver {
    /// Hard step budget per request (default `65,536u32` steps; `< 2 ms` worst-case ceiling).
    pub max_steps: u32
    /// Explicit DFS/topological work stack (zero call-stack recursion).
    pub stack: Vec<SolveFrame>
    /// Per-pattern 3-color cycle marker (`0u8` Unvisited, `1u8` Visiting, `2u8` Resolved).
    pub visit_color: Vec<u8>
    /// Virtual copy-on-write balance (`totals[r] - reserved[r] - virtual_used[r] + virtual_byproducts[r]`).
    pub virtual_avail: Vec<i64>
    /// Aggregated batch count per `pattern_idx` folded across all convergent DAG branches.
    pub scheduled_batches: Vec<i64>
    /// Bottom-up topological wave order for parallel multi-crafter dispatch.
    pub topo_order: Vec<u32>
}
```

1. **Convergent DAG Batch Folding (`O(V + E)`):** Deducts available stock `take = min(requested_qty, virtual_avail[row])`, folds remaining deficit via checked ceiling division `batches = (deficit + yield_qty - 1) / yield_qty`, reserves `1` reusable catalyst/bucket unit while crediting `batches` returned remainders/byproducts back to `virtual_avail` for sibling branches, and pushes child demands in bulk.
2. **Fuzzy, Tag & Fluid Substitution:** Ingredient slots marked `is_tag` or `fuzzy` scan pre-sorted `TagDef` / base-`def_id` row slices in `StorageLedger` (highest available count first), enabling seamless damaged-tool, wood/ingot-tag, and bucket-vs-fluid-tank substitution.
3. **Parallel Multi-Crafter Dispatch & Atomic Cancel:** On task start, leaf quantities move atomically into `ledger.reserved[row]`. `TaskExecutor` stripes ready batches across all unlocked `Autocrafter` blocks holding matching patterns, tracks external processing machines via `PendingOutput { task_id, sink_node_id, key, expected, received }` (updating monitor `%` on every partial return, fixing `RS2 #1414`), and refunds all unconsumed `reserved` + in-flight arrivals cleanly on cancel.

### 4.4 Out-of-Chunk Binary Disk Files (`<world>/data/marrow_rs_disks/<uuid>.bin`)

- **Zero Chunk-NBT Footprint:** Disk items in world/player slots store only `(uuid_lo: u64, uuid_hi: u64, cached_used: i64, capacity: i64)` (`32 B`).
- **Atomic `MRSD` Binary Format (`disk_io.blood`):**
  - `64 B` Header: `magic: "MRSD1\0\0\0"`, `version: u32 = 1`, `uuid_lo: u64`, `uuid_hi: u64`, `entry_count: u32`, `remap_count: u32`, `meta_arena_bytes: u32`, `payload_crc32c: u32`, `header_crc32c: u32`, `last_save_tick: u64`, `pad: u64`.
  - Section 0: `DefIdRemap` (`ns_id_hash: u64 -> local_def_id: u32`) so adding/removing mods never scrambles stored disk IDs on `HOOK_WORLD_LOAD`.
  - Section 1: `entry_count x 16 B` `resource.ResourceStack` records + Section 2 deduplicated `packages/game/component` (`ComponentInternTable` / `"MCP1"`) component blobs.
  - Committed on `HOOK_WORLD_SAVE` only for `disk.dirty == true` via write-to-`.bin.tmp` -> verify `CRC32C` -> atomic rename over `.bin` (retaining `.bak`).

### 4.5 Steady-State `@budget(max_heap_allocs: 0)` Tick & Property Invariants

All steady-state server ticks reuse pre-allocated SoA scratch buffers inside `RsWorldState`, enforced by a `priv` test wrapper (`BLD-010`):

```blood
@budget(max_heap_allocs: 0)
priv fn step_rs_megabase_no_alloc(mut state: RsWorldState) {
    step_networks(mut state, 1u32)
}
```

**Five Mandatory Property-Test Suites (`10,000` randomized ops/seed x `64` seeds):**
1. **Total Resource Conservation:** `sum(disks) + sum(external_pools) + sum(crafter_in_flight) + sum(actor_hands)` per `ResourceKey` is strictly invariant across interleaved `insert`, `extract`, `autocraft_start`, `autocraft_step`, `autocraft_cancel`, `disk_swap`, `chunk_unload`, and `cable_split` (`0` dupes, `0` silent loss unless `void_excess` is enabled).
2. **Strict Priority Order:** `insert` never touches priority `P_lo` while a matching unfiltered/whitelisted `P_hi > P_lo` has capacity; `extract` drains `P_lo` before `P_hi`.
3. **Cycle & Overflow Termination:** Arbitrary random pattern graphs (`1..256` patterns, self-loops, 2/3-cycles, catalyst loops, `i64::MAX` quantities) terminate in `<= max_steps` iterations with zero recursion and zero panics.
4. **Search Oracle Equivalence:** `text.TrigramIndex` + `@mod`/`#tag`/`$tooltip`/`|`/`-` query evaluation matches a naive linear substring/tag scan bit-for-bit across `100,000` items and `1,000` random keystroke sequences.
5. **CRC-32C Crash Rollback:** Random bit-flips or truncation in `<uuid>.bin.tmp` fail `CRC32C` 100% of the time and roll back to the last valid `<uuid>.bin` / `.bak` generation with zero ledger corruption.

---

## 5. Disjoint Parallel Swarm Split (6 Autonomous Vertical Builders)

**Hard Swarm Rules:**
- **Zero-Overlap Law:** Disjoint file ownership across all 6 tracks (and disjoint from `WAVE5_CONTENT_BRIDGE.md` Wave 5A files). Only Track `W5-RS-A` edits `workspace.blood`.
- **Private Blood DB:** Pass `--db %TEMP%\opencode\db-w5-<track>` on Windows (`/tmp/opencode-db-w5-<track>` on POSIX).
- **Blood-First Tooling:** Zero JS/TS/Bun scripts outside `site/`; asset/recipe baking, headless E2E, PNG snapshot diffing, and benchmarks are 100% pure Blood.
- **Stop-and-Log Contract:** Log any Marrow SDK/host gap in `site/docs/ledgers/BLOCKERS.md` (`BLK-XXX`) and any Blood toolchain quirk in `site/docs/ledgers/BLOOD_FEEDBACK.md` (`BLD-XXX`) immediately without fragile workarounds.

| Track | Exclusive File Ownership (Disjoint) | Vertical Deliverable (Code + Unit/Property/`@budget` Tests + E2E/Keyframe Contract) |
|---|---|---|
| **`W5-RS-A`**<br>*Storage Ledger, Binary Disks & External Views* | `workspace.blood`,<br>`mods/refinedstorage/{package.blood,marrow.blood,ledger.blood,disk_io.blood,external.blood,tests_ledger.blood}` | `StorageLedger` (Robin-Hood hash, SoA columns, priority CSR buckets, `4,096`-slot `DeltaRing`), all `10` Item/Fluid/Creative Disks & `10` Storage Blocks (`81,000` units/B), `MRSD1` CRC-32C + `DefIdRemap` binary persistence, `storage.ExternalSource` `gen`-gated `External Storage`, `@budget(max_heap_allocs: 0)` ledger ops, Conservation + Priority + Crash-Rollback property suites. |
| **`W5-RS-B`**<br>*Network Graph, Energy, 16-Color Cables, Logistics & Phase 2* | `mods/refinedstorage/{network.blood,logistics.blood,upgrades.blood,phase2_devices.blood,tests_network.blood}` | Epoch-batched connected-component graph (`graph.ChunkSpatialIndex` `awake` sleep/wake + 16-color dye isolation), `Controller` `FE` budget (`DefaultEnergyUsage`), `Importer`/`Exporter`/`Interface`, all `10` `Upgrades`, Phase 2 state machines (`Detector`, `Relay`/`Switcher`, `Constructor`/`Destructor`, `Disk Interface`, `Wireless` & cross-dim `Network Transmitter/Receiver`, `Security Manager` ACL), `@budget(max_heap_allocs: 0)` `1,000`-bus tick test. |
| **`W5-RS-C`**<br>*Iterative Flat-DAG Autocrafting & Parallel Executor* | `mods/refinedstorage/{pattern.blood,autocraft.blood,executor.blood,tests_autocraft.blood}` | `Pattern` codec (crafting, processing, stonecutter, smithing), iterative flat-DAG `AutocraftSolver` (`O(V+E)` batch folding, 3-color cycle detection, fuzzy/tag/fluid substitutes, reusable catalysts/buckets), parallel multi-`Autocrafter` wave dispatch, external-machine `PendingOutput` `%` tracker, atomic reservation & cancel rollback, `5,000`-step deep tree + adversarial cycle property suite. |
| **`W5-RS-D`**<br>*1-Draw-Call Grids, Query Parser, Instanced LEDs & Mod Entry* | `mods/refinedstorage/{lib.blood,query.blood,ui_grid.blood,ui_autocraft.blood,render_leds.blood,tests_ui.blood}` | `@mod`/`#tag`/`$tooltip`/`\|`/`-` query parser, client `DeltaRing` consumer + `text.TrigramIndex`, virtualized 1-draw-call `packages/engine/ui` screens (`Grid`, `Crafting Grid`, `Pattern Grid`, `Autocrafter Manager`, `Autocrafting Monitor` + pure-Blood layered-DAG tree layout replacing `abego/treelayout`), `HOOK_WORLD_RENDER_INSTANCED` Disk Drive 8-LED / Controller energy / Storage Monitor quads, `"marrow:recipe_transfer"` receiver, `SimHost` tests. |
| **`W5-RS-E`**<br>*Companion `mods/jei` `< 1 ms` Overlay & 1-Click Transfer* | `mods/jei/{package.blood,marrow.blood,graph.blood,overlay.blood,transfer.blood,lib.blood,tests.blood}` | Zero-alloc `.clot` `SECT_RECIPE_GRAPH` (`11`) `by_output`/`by_input` CSR & frozen `text.TrigramIndex` reader (`< 1 ms` mount), right-docked paginated ingredient grid, left `A` bookmark rail, `R`/`U` recipe & catalyst modal cards, Grid search sync, 1-click `[+]` shift-transfer sender (`Crafting Grid`, `Pattern Grid`, Mekanism/Ender IO machines), `@budget(max_heap_allocs: 0)` `R`/`U`/search tests + `SimHost` tests. |
| **`W5-RS-F`**<br>*Pure-Blood Asset Baker, Headless E2E, Keyframes & Receipts* | `cli/cmd_import_rs.blood`,<br>`tests/e2e/rs_jei_suite.blood`,<br>`tests/bench/rs_jei_bench.blood`,<br>`mods/refinedstorage/LICENSE-UPSTREAM.md`,<br>`mods/jei/LICENSE-UPSTREAM.md` | Pure-Blood `marrow import-rs` asset/recipe baker (verifies pinned SHAs, writes `LICENSE-UPSTREAM.md`, blocks `abego/` & `docs/assets/`, compiles `524` RS2 + vanilla recipes into `SECT_RECIPE_GRAPH`), headless `packages/agent/agent` E2E suite (happy path: place Controller + Disk Drive + Grid -> JEI `R` -> `[+]` Pattern Grid -> `4096b` autocraft preview/run/complete; failure paths: `401`/`403` auth rejection, corrupt `.bin.tmp` CRC rollback, 3-in-60 trap quarantine, clean exit `0`), real `/screenshot` golden PNG keyframes across `1.7.10`, `1.21.1`, `26.1.2` (`5x` diff verified), and benchmark receipt emitter. |

---

## 6. `marrowmc.com` Interactive Demos & Honest Apples-to-Apples Benchmarks

All Marrow measurements in `tests/bench/receipts/wave5_rs_jei.json` remain `null` (`status: "pending"`) until executed on real hardware (`adais` Windows RTX 5070 Ti + `air` macOS Apple M4 Air) by Track `W5-RS-F`. **Never fabricate benchmark numbers.**

### 6.1 Apples-to-Apples Hardware Receipt Schema (`wave5_rs_jei.json`)

| Benchmark Workload | Legacy Java Baseline (Protocol & Source) | Marrow Blood Architecture | Measured Java Baseline | Measured Marrow (`adais` / `air`) |
|---|---|---|---:|---:|
| **1. `100,000`-Unique-Stack Grid Keystroke Search** (`"ench"` -> `"encha"` + sort by Count) | Java RS2 `GridSearchBox` stream filter + `Comparator` sort over `100,000` distinct `ResourceKey` entries (`RS2 #1190` / `#1401`) | Frozen `text.TrigramIndex` CSR posting-list intersection + warm SoA index + 1-draw-call `72`-cell virtualized `packages/engine/ui` | `pending` *(JMH harness on `adais`)* | `null` (`pending`, gate `< 50 us`) |
| **2. `5,000`-Step Deep Nested Autocraft Calculation** (`4096b` Fluid Disk + multi-tier processor/alloy chain from raw ores) | Java RS2 `CraftingCalculatorImpl` + recursive `CraftingTree` (`5,000 ms` `TimeoutableCancellationToken`, `RS2 #1100` / `#1271`) | Iterative flat-DAG `AutocraftSolver` (`O(V+E)` batch-multiplier folding, zero recursion, zero steady-state heap allocs) | `> 5,000,000 us` *(times out in `#1100`/`#1271`; record exact cutoff)* | `null` (`pending`, gate `< 500 us`) |
| **3. Megabase Logistics Tick** (`1,000` Importers/Exporters + `256` External Storages on `54`-slot chests, `1,000` ticks) | Java RS2 network node ticking + External Storage snapshot diff (`RS2 #1233`; compare `java_blockentity_10k.json` `393.27 us/tick`, `246.2 KB/tick` alloc) | `@budget(max_heap_allocs: 0)` SoA `logistics.blood` + `O(1)` `gen`-gated `StoragePool` view (`0` slot reads on idle chests, `0 B/tick` alloc) | `pending` *(measure on `adais`)* | `null` (`pending`, `0 B/tick` alloc) |
| **4. JEI Cold-Boot Index & `R`/`U` Lookup** (`352`-mod ATM10-scale `50,000`-recipe graph) | Legacy JEI plugin discovery + `RecipeManager` tag expansion + suffix tree (`19.66 s` startup tax inside `45.80 s` ATM10 boot) | Pre-baked `.clot` `SECT_RECIPE_GRAPH` (`11`) reverse CSR + frozen `text.TrigramIndex` (`mmap` slice mount, zero runtime JSON parse) | `19,660 ms` startup tax | `null` (`pending`, gate `< 1.0 ms` mount / `< 50 us` `R`/`U`) |

### 6.2 Two Interactive `marrowmc.com` Showcase Surfaces (Fed by `wave5_rs_jei.json`)

1. **Live `100,000`-Item Trigram Grid + Docked JEI `[+]` Transfer Toy:** Interactive `100k`-stack Grid and JEI overlay running the exact CSR trigram intersection, `@mod`/`#tag` filter parser, `R`/`U` catalyst cards, and 1-click `[+]` shift-transfer into a `Pattern Grid`, badged with real `adais` / `air` microsecond receipts.
2. **Flat-DAG Batch Folding vs Recursive `CraftingTree` Race:** Interactive `4096b` Disk / Fusion Core crafting-DAG visualizer contrasting Java RS2's exponential branch expansion hitting the `5,000 ms` timeout wall (`RS2 #1100`) against Marrow's bottom-up topological batch wave finishing in sub-millisecond time.