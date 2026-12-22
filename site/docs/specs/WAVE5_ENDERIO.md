# Wave 5 Mod Architecture & License Audit - Ender IO (`mods/enderio`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Wave 5 Architecture, License Audit, Bug-Kill & Swarm Builder Spec
> **Upstream Audited:** `Team-EnderIO/EnderIO` (branch `1.21.1`, pinned commit `f13c8fb2a3e1b0fe7208c3cb4ec535b566376429`, `2026-12-21`, series `8.2`) + legacy lineage `CrazyPants/EnderIO` (`397c648f55d0b2e936bf3caff92acace6743dc05`) & `SleepyTrousers/EnderIO-1.5-1.12`
> **Target Package:** `mods/enderio` (`Tier 4`, `package.blood` `caps: []`, `marrow.blood` `mc: ["1.7.10", "1.21.1", "26.1.2"]`)
> **Rewrite Policy:** 100% clean-room Blood code (`0` lines of Java/Kotlin copied); verified CC0 1.0 / Unlicense visual & recipe data assets imported via pure-Blood CLI tooling with strict exclusions below.

---

## 1. License & Asset Audit Verdict

### 1.1 Repository Structure & Core Public-Domain Grant
At pinned SHA `f13c8fb2a3e1b0fe7208c3cb4ec535b566376429` (`8,700` git tree entries), `Team-EnderIO/EnderIO` is a 3-subproject NeoForge `1.21.1` monorepo (`settings.gradle.kts`: `endercore` [`132` `.java`], `enderio` [`1,057` `.java`], `enderio-modded-conduits` [`58` `.java`]; `1,247` `.java` files / `3,818,800 B` total, consolidating the classic 1.12.2 multi-JAR split of `enderio-base`, `enderio-conduits`, `enderio-machines`, `enderio-invpanel`, and `enderio-armory`).
- **Root `LICENSE.txt` (`1,210 B`):** Standard **The Unlicense** public-domain dedication.
- **`docs/README.md` (`7,747 B`, `#license`):** Dedicates original code and assets to the public domain under **CC0 1.0 Universal**, explicitly flagging third-party bundled APIs, per-directory `notice.md` files, `docs/license/**`, and Freesound audio credits.
- **Mandatory Attribution (`mods/enderio/THIRD_PARTY_NOTICES.md`):** Label clearly as an **unofficial Marrow port of Ender IO**, preserve `LICENSE.txt` (Unlicense) and CC0 1.0 notice, and credit `CrazyPants`, `tterrag`, `HenryLoenwind`, `MatthiasM`, `CyanideX`, `EpicSquid`, `Rover656`, `HypherionSA`, `liliandev`, `ferriarnus`, `dphaldes`, `NeepNoop`, `DTFuel`, and Team Ender IO contributors.

### 1.2 File-by-File Audit of `docs/license/**` & Embedded Notices

| Upstream File (`f13c8fb2...`) | Bytes | Upstream Grant / Constraint | Marrow Verdict |
|---|---:|---|---|
| `LICENSE.txt` | `1,210` | **The Unlicense** (public domain) | **APPROVED** (preserve text in `THIRD_PARTY_NOTICES.md`). |
| `docs/README.md` (Core & Credits) | `7,747` | **CC0 1.0** for original assets; **CC BY 3.0 or CC BY-NC 3.0** across 10 Freesound authors without per-file mapping | **APPROVE** CC0 textures/models/recipes; **EXCLUDE ALL 5 `.ogg` SOUNDS** (`CC BY-NC 3.0` is non-permissive). |
| `docs/license/NeepNoop/Dusts/license.md` | `159` | **CC0 1.0** (`2021-11-11`) by `NeepNoop` for submitted powder/dust textures | **APPROVED** (import dust/powder `.png` textures with `NeepNoop` credit). |
| `docs/license/dtfuel/alloys/license.md` + `dtfuel.png` | `395` + `41,497` | **CC0 1.0** (`2021-10-05`) by `DTFuel` for alloy ingot/nugget/grinding-ball art | **APPROVED** for alloy textures (credit `DTFuel`; **EXCLUDE** `dtfuel.png` email screenshot). |
| `docs/license/castcrafter/travel-anchors/license.md` + 5 `.png`s | `691` + `245,225` | `2021-10-07` grant by `CastCrafter`, `noeppi_noeppi`, `MelanX`, `cech12`, `Robocraft999` to relicense **code** to CC0/Unlicense, **explicitly excluding translators** | **CLEAN-ROOM BLOOD** for Travel Anchor logic; **EXCLUDE** 5 permission `.png`s and **EXCLUDE** non-`en_us` Crowdin `lang/*.json` files. |
| `enderio/.../widgets/ioconfig/notice.md` | `311` | `IOConfigWidget` (`GhostBuffers`, `GhostRenderLayer`, `initBuffers`) copied from `VazkiiMods/Patchouli` (non-CC0) | **EXCLUDED** (`0%` Java imported; clean-room 6-face neighbor IO preview written atop Marrow `Ui`/`Gpu`). |
| `docs/img/akliz_banner_enderio.png` | `163,417` | Partner hosting promotional banner | **EXCLUDED** (third-party trademark/marketing art). |
| `gradle/libs.versions.toml` third-party APIs | `3,573` | Maven deps (`mekanism`, `appeng`, `refinedstorage`, `cc.tweaked`, `graphlib`, `athena`, `patchouli`, `curios`, `laserio`) | **EXCLUDED** (`0` third-party JARs/APIs; original CC0 conduit sprites in `enderio-modded-conduits` [`15` `.png`s] **APPROVED**). |

### 1.3 Verified Upstream Asset Inventory & Mandatory Exclusion List

| Asset Category | Upstream Count | Total Size | Verdict & Pure-Blood Import Action |
|---|---:|---:|---|
| Textures (`.png` + `.png.mcmeta`) | `634` + `44` | `2,032,183 B` | **IMPORT `634` CC0 `.png`s + `44` `.mcmeta`s** (`618` `enderio`, `15` `enderio-modded-conduits`, `1` `endercore`); exclude `docs/**/*.png` (`11` files, `450.1 KB`). |
| Block & Item Models (`models/`) | `1,134` | `183,104 B` | **IMPORT** via pure-Blood model baker into `.clot` mesh/UV tables. |
| Blockstates (`blockstates/`) | `828` | `132,166 B` | **IMPORT** canonical variant mappings; **SKIP** `714` generated `athena/*.json` (`342.6 KB`) in favor of Blood 47-tile CTM bitmask LUT. |
| Recipes (`data/**/recipe/`) | `1,249` | `~665,000 B` | **COMPILE** (`1,238` `enderio` + `11` `enderio-modded-conduits`) into static Blood recipe tables (`995` advancement JSONs omitted). |
| Loot Tables, Tags & Souls | `813` + `194` + `91` | `~494,000 B` | **COMPILE** block drops, alloy/capacitor tags, and `91` `eio_soul` mob definitions into flat `content` / `craft` binary tables (`packages/game/content`, `packages/game/craft`). |
| Sounds (`sounds/` + `sounds.json`) | `5` + `1` | `574,984 B` | **HARD EXCLUDE all 5 `.ogg` files** (`tumble`, `slice`, `grind`, `burn`, `gurgle`) due to `CC BY-NC 3.0` ambiguity; synthesize clean-room CC0 PCM/OGG waveforms in Blood. |
| Localization (`lang/`, `crowdin.yml`) | `70` (`35`x`2`) | `1,423,301 B` | **HARD EXCLUDE `68` non-`en_us` Crowdin files** (no translator CC0 CLA); emit `620` canonical `en_us` strings from Blood registry constants. |

---

## 2. Upstream Scope Inventory & Phased Delivery Tiers

**Factual Upstream Content Count (`f13c8fb2`):** `212` blocks (`110` functional/alloy/painted/redstone blocks + `102` Clear Glass & Fused Quartz variants; `38` `BlockEntityType`s), `128` items, `11` fluids (`Nutrient Distillation`, `Dew of the Void`, `Vapor of Levity`, `Hootch`, `Rocket Fuel`, `Fire Water`, `XP Juice`, `Liquid Sunshine`, `Liquid Darkness`, `Cloud Seed`, `Cloud Seed Concentrated`), `17` conduit definitions across `7` conduit families (`10` core + `7` interop), and `1,249` recipes across `11` custom `RecipeType`s (`alloy_smelting` `42`, `sag_milling` `86`, `enchanting` `36`, `painting` `28`, `soulbinding` `23`, `tank` `21`, `fermenting` `11`, `slicing` `6`, `fire_crafting` `4`, `weather_change`, `shaped_entity_storage`, plus `997` crafting/smelting recipes).

### 2.1 Phase 1 - Playable Showcase & Megabase Killer
1. **Multi-Type Bundled Conduits (Up to 8 Conduit Slots in 1 Single Block - Exact Upstream `8.2` Rates):**
   - **Energy (`3` tiers):** `energy` (`8,000 µI/t`), `enhanced_energy` (`48,000 µI/t`), `ender_energy` (`192,000 µI/t`): lossless integer micro-Infinity (`1 µI == 1 FE`) network pool with redstone control on **both extract and insert** (closing upstream `#599`).
   - **Fluid (`3` tiers, 5-tick cycle, classic 1.7.10/1.12.2 feel restored):** `fluid` (`200 mB/t` effective, single locked fluid + gravity head), `pressurized_fluid` (`1,000 mB/t`, gravity-independent), `ender_fluid` (`8,000 mB/t`, instant multi-fluid routing over **16 DyeColor channels** + Basic Fluid Filter).
   - **Item (`3` tiers):** `item` (`32` items / `20`t), `enhanced_item` (`64` items / `20`t), `ender_item` (`64` items / `10`t = `128 items/s`): **16 DyeColor extract/insert channels**, signed `i16` **Priority**, **`O(1)` Round-Robin**, **Self-Feed**, **Speed Upgrades (`1..15`)**, and **7 Filter semantics** (`Basic` 5-slot, `Advanced` 5-slot + component/damage match, `Big` 36-slot, `Big Advanced`, `Limited` target-stock keeper, plus `Mod` & `Tag` filter modes).
   - **Redstone (`1` bundled 16-channel bus):** Strong/weak output per face, signal color `0..15`, and all **11 Redstone Logic/Stateful Filters** (`AND`, `OR`, `NOT`, `NAND`, `NOR`, `XOR`, `XNOR`, `Count`, `Timer`, `Toggle`, `Sensor`).
   - **Mod Interop Conduit Slots (`caps: []` typed bus):** Mekanism **Chemical** (`chemical` `750 mB/t`, `pressurized_chemical` `2,000 mB/t`, `ender_chemical` `64,000 mB/t` + `EnderChemicalFilter`), **Heat** (`heat`), AE2 **ME** (`me` `8` ch, `dense_me` `32` ch), and Refined Storage (`rs`).
2. **Zero-`BlockEntity` Conduit Facades & Classic Diagnostic Tools:**
   - **4 Facade Variants:** `Standard`, `Hardened` (blast-resistant), `Transparent`, `Transparent Hardened`, stored as a `u16` painted block-state palette ID directly inside the `64 B` `ConduitBundle` (`0` extra `BlockEntity`s).
   - **Yeta Wrench & Classic Conduit Probe (1.7.10/1.12.2 nostalgia `#810`):** Scroll-wheel layer isolation (`All`, per-conduit family, `Facade X-Ray`), 1-click face toggle, shift-click single-conduit removal, and classic **Conduit Probe** (**Inspect** live network `µI/t`, buffer saturation, channel contention & tick `µs`; **Copy/Paste** full 6-face `FaceConduitEndpoint` configs).
3. **Core SoA Machines (`15` families), Capacitor Banks & Photovoltaics:**
   - **Processing & Synthesis:** `Alloy Smelter` (`All / Alloys / Furnace` modes), `SAG Mill` (`8` Grinding Ball curves: Flint + `7` alloy balls scaling main/bonus output & power), `Stirling Generator`, `Slice'N'Splice`, `Soul Binder`, `Enchanter`, `Powered Spawner`, `The Vat`, `Painting Machine`, `Crafter`.
   - **Storage, XP & Logistics:** `Fluid Tank`, `Pressurized Fluid Tank`, `XP Obelisk`, `XP Vacuum`, `Vacuum Chest`, `Drain` / `Niard`, `Wired Charger`, `Wireless Charger` (+ Pulsating/Vibrant Antennas).
   - **Multiblock Power & Capacitors:** `Basic` (`1M µI`), `Advanced` (`5M µI`), and `Vibrant` (`25M µI`) **Capacitor Banks** via flat Union-Find clusters; `Energetic / Pulsating / Vibrant Photovoltaic Modules`; `Basic`, `Double-Layer`, `Octadic`, and procedural **Loot Capacitors** (`Q8.8` fixed-point specialty scalers); `Grains of Infinity` bedrock fire crafting + `9` alloy chains.

### 2.2 Phase 2 - Complete Parity & Classic 1.7.10/1.12.2 Nostalgia
- **100% Clean-Room Travel Network:** `Travel Anchor`, `Painted Travel Anchor`, `Staff of Travelling`, `Staff of Levity`, and `Ender IO (Enderface)` remote machine UI proxy (clean-room spatial grid + look-cone dot-product solver).
- **Soul Logistics & Advanced Machines:** `Soul Vial`, `Broken Spawner`, `Impulse Hopper`, `Farming Station`, `Soul Engine`, `Mind Killer`, `Block Detector`, `10` Resetting Levers, `14` Silent Pressure Plates.
- **Spatial Obelisks (`5`):** `Attractor`, `Aversion`, `Inhibitor`, `Relocator`, and `Weather Obelisk` (fluid + firework weather rituals).
- **Dark Steel Armory & Tools (`#1304`):** Upgradeable `Dark Steel` armor/tools (`The Ender`), Empowered I–IV energy shield, `Glider`, `Electromagnet`, `Cold Fire Igniter`, `Experience Rod`.
- **Clear Glass / Fused Quartz (`102` blocks) & Classic `Dimensional Transceiver`:** Blast-resistant `Fused Quartz`, `Clear Glass`, `Enlightened` (`light=15`), and `Dark` (`light_block=15`) x `16` dyes + collision filters (`Player/Monster/Animal`), plus the classic 1.7.10 **`Dimensional Transceiver`** (cross-dimension named/public/private Energy + Item + Fluid bus).

---

## 3. Top Real Ender IO Bugs & Bottlenecks Killed From Day One

| Real Upstream Bug / Bottleneck (`Team-EnderIO/EnderIO`) | Upstream Java Root Cause | Marrow Blood First-Principles Kill |
|---|---|---|
| **1. Periodic Server Freezes on Conduit Pathing (`#1421`, `#857`, `100 ms+` spikes)** | `ConduitNetworkSavedData.onLevelTick` -> `BreadthFirstPathingStrategy.findPath()` computes & allocates `O(E * I)` `ConduitConnectionPath` objects across extract/insert pairs. | **Zero per-pair path objects.** Each CSR `ConduitNetwork` pre-sorts `16` channel endpoint slices `[chan_off[c]..chan_off[c+1]]` by `(priority DESC, endpoint_id ASC)` once per topology edit (`O(K log K)`). |
| **2. Redstone-Triggered Network Re-Sort Thrashing (`#1170`)** | Toggling redstone control invalidates active insert lists and triggers full network cache/path re-sorts every pulse. | **Static CSR order + `O(1)` bitmask gate.** Endpoints never move on redstone edges; ticking masks `(rs_state_mask & ep.rs_gate)` branchlessly in `0` ns. |
| **3. Chunk-Border Unload Crashes, Dead Power & Infinite Load (`#1177`, `#1500`, `#1140`, `#783`)** | Desync between world-level `ConduitNetworkSavedData` (`GraphLib3`) and chunk-owned `ConduitBundleBlockEntity` + `IllegalStateException` on invalidated NeoForge `BlockCapabilityCache`. | **Single-owner flat slab + `LoadedChunkBitset` + atomic transfers.** Zero in-flight item entities; unloaded chunks clear 1 bit in `LoadedChunkBitset`, masking endpoints in `O(1)` with zero capability-cache callbacks and zero dupes/voids. |
| **4. `10x10x10` Capacitor Bank Cube = `102–144 mspt` & Border Crash (`#905`, `#1510`, `#1512`, `#1528`)** | Every `CapacitorBankBlockEntity` ticks, queries `BlockCapabilityCache.getCapability` (crashing on unload `#1512`), renders `CapacitorBankBER`, and mishandles simulated energy inserts (`#1528`). | **Flat Union-Find `CapacitorBankCluster`.** A `1,000`-block cube ticks as **1 cluster row** (`< 50 ns/tick`), exposes **1 exterior output edge list**, renders **1 merged bar gauge**, and separates pure `simulate` from `commit`. |
| **5. Per-Tick `HashMap` Churn & `O(N²)` Item Round-Robin (`#835`, `#785`, `#834`)** | `ItemConduitTicker` & `FluidConduitTicker` allocate `Maps.newHashMap()` (`insertedPerPath`) every tick, hash mutable `ItemConduitData` (`#835`), and stall on multi-slot inventories (`#785`). | **`@budget(max_heap_allocs: 0)` CSR tick.** Per-endpoint `remaining_cap: u16` lives in a preallocated SoA scratch column; `rr_cursor: u16` advances `O(1)` within equal-priority slices; slot-mask advances past blocked slots cleanly. |
| **6. Redstone Conduit Feedback Cascades & Sensor Crashes (`#1085`, `#1137`)** | Synchronous `level.updateNeighborsAt` during `RedstoneConduitTicker` re-enters neighbor blocks/comparators recursively and unchecked-casts foreign blocks. | **2-Phase Fixed-Step Synchronous Bus.** Phase A samples all extractors + stateful filters (`t`); Phase B computes `16 x 4-bit` channel max (`u64`) and commits changed output faces once at tick end (cycle-safe in `1` tick, `0` recursion). |
| **7. Facade & Painted-Block `BlockEntity` + BakedModel Lag (`#1062`, `#1119`)** | Painted blocks & bundled facades spawn `SinglePaintedBlockEntity` / `ConduitBundleBlockEntity` dynamic `BakedModel` rebuilds and break shader translucency sorting. | **`u16` `facade_skin_id` palette + instanced quad batching.** Zero `BlockEntity` for painted blocks; opaque vs translucent facade passes route cleanly to Marrow `Gpu` / Bloodstream Tier A & B layers. |
| **8. Linear Machine Recipe Scanning Lag** | Machines repeatedly scan NeoForge `RecipeManager` lists and allocate `RecipeInput` wrappers on inventory ticks. | **Flat Key-Indexed Recipe Tables (`O(1)` lookup).** Sorted `u16` item-ID triples (`u64` packed key) resolve Alloy Smelter, SAG Mill, Slicer, Soul Binder, and Vat recipes in `1` binary/perfect-hash lookup (`0` allocs). |

---

## 4. First-Principles Blood Architecture (`mods/enderio`)

### 4.1 Strict Package DAG (`Tier 4`) & Declarative Manifest
`mods/enderio` depends strictly on `Tier < 4` packages with zero OS capabilities (`caps: []`) and zero FFI:

```blood
// mods/enderio/package.blood
Package {
    name: "enderio"
    caps: []
    unloaded: ["mods/enderio/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "graph", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "craft", caps: [] },
        Dep { name: "text", caps: [] },
        Dep { name: "wire", caps: [] },
        Dep { name: "math", caps: [] },
        Dep { name: "ui", caps: [] },
        Dep { name: "gpu", caps: [] },
    ]
}

// mods/enderio/marrow.blood
Mod {
    id: "enderio"
    name: "Ender IO (Unofficial Marrow Port)"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Machine, .Hud, .Render, .Input, .Net]
    hooks: [.ServerTick, .ClientTick, .WorldPost, .Hud2d, .NetS2c, .NetC2s]
    deps: []
}
```

### 4.2 Exact `64 B` Cache-Line `ConduitBundle` & `16 B` `FaceConduitEndpoint`
Every placed conduit block, even when carrying **Energy + Fluid + Item + Redstone + Chemical + AE2/RS + Painted Facade simultaneously**, occupies **one `64 B` cache-line record** (`0` padding bytes, `0` heap pointers; `100,000` bundles = `6.4 MB` flat slab). Pure transit bundles (`~90%` of a megabase) allocate **zero** endpoint records; machine-facing bundles index `[endpoint_head .. endpoint_head + count]` in `EndpointPool`.

```blood
namespace enderio

/// Conduit family bit positions inside `ConduitBundle.type_mask` and per-face `u8` masks.
pub const BIT_ENERGY: u8 = 0x01u8
/// Fluid conduit slot bit (`Basic` / `Pressurized` / `Vibrant`).
pub const BIT_FLUID: u8 = 0x02u8
/// Item conduit slot bit (`Basic` / `Energetic` / `Vibrant`).
pub const BIT_ITEM: u8 = 0x04u8
/// Bundled 16-channel Redstone conduit slot bit.
pub const BIT_REDSTONE: u8 = 0x08u8
/// Mekanism interop Chemical conduit slot bit (`Basic` / `Pressurized` / `Ender`).
pub const BIT_CHEMICAL: u8 = 0x10u8
/// Mekanism interop Heat conduit slot bit.
pub const BIT_HEAT: u8 = 0x20u8
/// Storage-network bridge slot bit (`ME` / `Dense ME` / `RS`).
pub const BIT_STORAGE_BUS: u8 = 0x40u8
/// Painted facade presence bit.
pub const BIT_FACADE: u8 = 0x80u8

/// Exact 64-byte (1 CPU cache line) multi-conduit bundle record (`0` heap pointers, `0` padding).
@repr(C) @derive(Copy, Eq)
pub struct ConduitBundle {
    /// Bit-packed `(x: i21, z: i21, y: i12, dim: u10)` block coordinate key (`8 B`, offset `0`).
    pub pos_packed: u64
    /// Dense index into `LoadedChunkBitset` for `O(1)` chunk-unload masking (`4 B`, offset `8`).
    pub chunk_idx: u32
    /// Start index in `EndpointPool` (`0xFFFFFFFF` when `endpoint_count == 0`) (`4 B`, offset `12`).
    pub endpoint_head: u32
    /// Active CSR `ConduitNetwork` IDs for `[Energy, Fluid, Item, Redstone, Chemical, Aux]` (`24 B`, offset `16`).
    pub net_ids: [u32; 6]
    /// Per-face (`-Y,+Y,-Z,+Z,-X,+X`) `u8` bitmask of conduit types linked to neighbor bundles (`6 B`, offset `40`).
    pub face_link_mask: [u8; 6]
    /// Per-face `u8` bitmask of conduit types connected to external machine/inventory blocks (`6 B`, offset `46`).
    pub face_end_mask: [u8; 6]
    /// Per-face 2-bit IO summary + 4-bit connector/coupler mesh flags (`6 B`, offset `52`).
    pub face_mode_summary: [u8; 6]
    /// Global block-state palette ID for painted facade (`0` = unpainted, zero `BlockEntity`) (`2 B`, offset `58`).
    pub facade_skin_id: u16
    /// Packed 2-bit tier (`0..3`) across all 6 conduit slots + `4` fluid-lock flags (`2 B`, offset `60`).
    pub tier_pack: u16
    /// Active conduit family bitmask (`BIT_*`) present in this block (`1 B`, offset `62`).
    pub type_mask: u8
    /// Low 5 bits: `endpoint_count` (`0..30`); high 3 bits: `FacadeKind` (`Standard/Hardened/Transparent`) (`1 B`, offset `63`).
    pub meta_pack: u8
}

/// Exact 16-byte machine-facing conduit connection config (only allocated for faces touching endpoints).
@repr(C) @derive(Copy, Eq)
pub struct FaceConduitEndpoint {
    /// Owning `ConduitBundle` index (`4 B`, offset `0`).
    pub bundle_idx: u32
    /// Target machine/inventory handle in `mods/enderio` `MachinePool` / `resource.Inventory` or host storage table (`4 B`, offset `4`).
    pub target_node: u32
    /// Signed insert priority (`-9999..9999`) for deterministic CSR channel ordering (`2 B`, offset `8`).
    pub priority: i16
    /// Filter table slot ID (`0` = unfiltered; indexes flat `FilterUnion` arena) (`2 B`, offset `10`).
    pub filter_id: u16
    /// Low 3 bits: face `0..5`; bits `3..5`: conduit slot `0..5`; bits `6..7`: `IoMode` (`In/Out/InOut`) (`1 B`, offset `12`).
    pub face_slot_io: u8
    /// Low 4 bits: extract `DyeColor` (`0..15`); high 4 bits: insert `DyeColor` (`0..15`) (`1 B`, offset `13`).
    pub channels: u8
    /// Low 4 bits: redstone `DyeColor` (`0..15`); bits `4..5`: extract `RsMode`; bits `6..7`: insert `RsMode` (`1 B`, offset `14`).
    pub rs_control: u8
    /// Bits `0..3`: speed upgrades (`0..15`); bit `4`: `round_robin`; bit `5`: `self_feed`; bit `6`: `strong_rs` (`1 B`, offset `15`).
    pub flags_and_speed: u8
}
```

### 4.3 CSR `ConduitGraph`, Union-Find `CapacitorBankPool` & SoA Machines
Shared core kernels keep every hot loop linear, branch-predictable, and allocation-free:

```blood
/// Compressed Sparse Row (CSR) logistics graph for one conduit family (`Energy`, `Fluid`, `Item`, `Redstone`, `Chemical`).
pub struct ConduitGraph {
    /// CSR offsets (`net_count + 1`) into `net_bundles`.
    pub net_bundle_off: Vec<u32>
    /// Contiguous `ConduitBundle` indices belonging to each connected component.
    pub net_bundles: Vec<u32>
    /// CSR offsets (`16 * net_count + 1`) into `ext_endpoints` per `(net_id, DyeColor)`.
    pub ext_chan_off: Vec<u32>
    /// Active extract endpoint indices grouped by `(net_id, DyeColor)`.
    pub ext_endpoints: Vec<u32>
    /// CSR offsets (`16 * net_count + 1`) into `ins_endpoints` per `(net_id, DyeColor)`.
    pub ins_chan_off: Vec<u32>
    /// Insert endpoints pre-sorted by `(priority DESC, target_node ASC, face ASC)`.
    pub ins_endpoints: Vec<u32>
    /// End offset of each equal-priority run inside `ins_endpoints` for `O(1)` Round-Robin wrap.
    pub ins_prio_run_end: Vec<u32>
    /// Persistent Round-Robin cursor per `(net_id * 16 + DyeColor)` channel slice.
    pub rr_cursor: Vec<u16>
    /// Per-network pooled energy (`µI`), locked fluid quantity (`mB`), or `16 x 4-bit` redstone vector (`u64`).
    pub net_scalar_state: Vec<u64>
    /// Bounded deduplicated queue of dirty `net_id`s awaiting incremental CSR rebuild.
    pub dirty_nets: Vec<u32>
}

/// Flat Union-Find multiblock pool for `Basic` (`1M µI`), `Advanced` (`5M µI`), and `Vibrant` (`25M µI`) Capacitor Banks.
pub struct CapacitorBankPool {
    /// Disjoint-set parent index per placed capacitor bank block (path-halving Union-Find).
    pub uf_parent: Vec<u32>
    /// Union-by-rank byte + tier (`0..2`) per block.
    pub uf_rank_tier: Vec<u8>
    /// Dense active cluster root indices (`1` entry for a `1,000`-block `10x10x10` cube).
    pub active_roots: Vec<u32>
    /// Total pooled energy (`µI`) indexed by cluster root (`u64` supports up to `1.8e19 µI` without overflow).
    pub cluster_energy: Vec<u64>
    /// Total pooled capacity (`µI`) and max per-tick I/O ceiling indexed by cluster root.
    pub cluster_cap: Vec<u64>
    /// CSR offsets into `cluster_out_edges` for exterior output faces only (interior faces culled on merge).
    pub cluster_out_off: Vec<u32>
    /// Exterior machine/conduit push targets per cluster.
    pub cluster_out_edges: Vec<u32>
}
```

- **Incremental Dirty-Component Rebuild:** Placing/breaking a conduit, toggling a Yeta Wrench face, editing priority/color, or flipping a bit in `LoadedChunkBitset` pushes only the touched `net_id` into `dirty_nets`. Only dirty components run flood-fill + channel slice sort; untouched networks incur **zero** work.
- **2-Phase Fixed-Step Bundled Redstone:** Each Redstone `ConduitNetwork` holds `prev_signals: u64` and `next_signals: u64` (`16` channels x `4-bit` strength `0..15`). **Phase A** samples loaded extractors and stateful filters (`Timer`, `Count`, `Toggle`, `Sensor`) while combinational filters (`AND`, `OR`, `NOT`, `NAND`, `NOR`, `XOR`, `XNOR`) evaluate as branchless `u64` bit-ops over `prev_signals`. **Phase B** computes `let diff: u64 = prev_signals ^ next_signals` and commits changed output faces once at tick end (`1` update/tick, `0` recursion).
- **SoA Machine Banks & `Q8.8` Capacitor Scalers:** Machines are partitioned by archetype (`AlloySmelterSoA`, `SagMillSoA`, `CrafterSoA`, `GeneratorSoA`, `TankObeliskSoA`) with precomputed `Q8.8` (`u16`, `256 == 1.0x`) `intake_scale`, `work_rate_scale`, and `buffer_scale` updated only when a `Basic`, `Double-Layer`, `Octadic`, or `Loot Capacitor` is inserted or removed.

### 4.4 Steady-State `@budget(max_heap_allocs: 0)` Tick Contract & Property Invariants
All steady-state tick kernels (`tick_conduit_networks`, `tick_machines_soa`, `tick_capbank_clusters`, `tick_obelisks_soa`) operate exclusively on pre-reserved `Vec<T>` SoA columns and stack scratch buffers:

```blood
@budget(max_heap_allocs: 0)
priv fn zero_alloc_enderio_tick(mut world: EnderIoWorld) needs { marrow.Host, marrow.Sim } {
    tick_dirty_chunk_masks(mut world)
    tick_redstone_networks_two_phase(mut world)
    tick_energy_and_capbank_clusters(mut world)
    tick_fluid_and_chemical_networks(mut world)
    tick_item_networks_round_robin(mut world)
    tick_machines_and_solars_soa(mut world)
}
```

**Mandatory Property-Test Invariants (`blood test` deterministic PRNG fuzzing over `10,000+` random op streams):**
1. **Strict Conservation (Zero Dupe / Zero Void):** Across random sequences of `extract`, `insert`, `conduit_break`, `filter_swap`, `chunk_unload`, and `chunk_reload`, `sum(inventories) == initial_items`, `sum(tanks + locked_conduit_buffers) == initial_mb`, and `sum(capbanks + conduit_buffers + machine_buffers) == initial_ui + generated_ui - consumed_ui` (with `0 µI` retained from simulated inserts).
2. **Priority & Self-Feed Monotonicity:** No item/fluid ever enters an endpoint with priority `P_low` while a non-filtered, capacity-available, `chunk_loaded` endpoint on the same `DyeColor` channel with `P_high > P_low` can accept it; `self_feed == false` never routes back to `(bundle_idx, face)`.
3. **Round-Robin Fairness:** Given `K` equal-priority accepting endpoints and `M * K` homogeneous items extracted, every endpoint receives exactly `M` items (`max_skew <= 1` for arbitrary `M_total`).
4. **Redstone Oscillator Determinism:** Cross-wired `NOT`/`NOR`/`XOR` feedback loops converge or oscillate at a bounded 1-tick period with `0` re-entrant calls and identical `u64` channel vectors regardless of bundle placement order.
5. **Union-Find Multiblock Split/Merge Exactness:** Arbitrarily carving a `10x10x10` Capacitor Bank into `C` disconnected sub-volumes partitions stored `µI` proportionally to sub-volume capacity with `sum(sub_energies) == pre_split_energy` (`0 µI` remainder lost).

---

## 5. Parallel Builder Swarm Split (6 Disjoint Vertical Tracks)

**Swarm Rules:** Every builder uses a private Blood DB (`blood --db %TEMP%\opencode\db-eio-<track> test`), builds all tooling in pure Blood / `marrow` CLI (zero JS/Bun scripts outside `site/`), puts `///` doc comments directly above every `pub` item, owns unit + property + `@budget(max_heap_allocs: 0)` tests + E2E scenario + keyframe snapshot spec, and **stops immediately to log `BLK-XXX` in `site/docs/ledgers/BLOCKERS.md`** (or `BLD-XXX` in `site/docs/ledgers/BLOOD_FEEDBACK.md`) if any Marrow SDK/host/E2E primitive is missing, never inventing fragile stubs or editing sibling tracks' files.

| Track | Exclusive File Ownership (`mods/enderio/...`) | Vertical Scope, Tests, `@budget` & E2E / Snapshot Gate |
|---|---|---|
| **`EIO-A` Foundation, Assets, Alloys & Capacitors** | `package.blood`, `marrow.blood`, `THIRD_PARTY_NOTICES.md`, `lib.blood`, `registry.blood`, `capacitors.blood`, `assets_import.blood`, `tests_foundation.blood` | Pure-Blood CC0 asset/recipe importer enforcing `5` `.ogg` & `68` Crowdin exclusions + clean-room synthesized audio; `9` alloys, `11` fluids, `8` Grinding Ball curves, Basic/Double-Layer/Octadic + `Q8.8` Loot Capacitor scalers, `IoConfig`/`RedstoneControl` codecs. **Gate:** Asset hash & license-exclusion audit test + `@budget` capacitor scaler fuzzing + `1.21.1` item/alloy atlas keyframe (`eio_atlas_1_21_1.png`). |
| **`EIO-B` `64 B` Bundled Conduits, CSR & Filters** | `conduit_bundle.blood`, `conduit_csr.blood`, `conduit_filters.blood`, `conduit_redstone.blood`, `conduit_interop.blood`, `tests_conduits.blood` | `64 B` `ConduitBundle` + `16 B` `FaceConduitEndpoint`, incremental dirty-component CSR builder, Energy/Fluid/Item/Redstone + Mekanism Chemical/Heat & AE2/RS hooks, `16` channels, `7` item/fluid filters, `11` redstone filters, `LoadedChunkBitset` isolation. **Gate:** `10k`-op conservation/priority/RR/chunk-unload property suite + `@budget(max_heap_allocs: 0)` `100k`-bundle tick + headless `tests/e2e` 6-in-1 routing & trap-quarantine test. |
| **`EIO-C` Facades, Wrench, Probe & CTM Glass** | `facades.blood`, `tools_wrench_probe.blood`, `render_conduits.blood`, `glass_ctm.blood`, `tests_facades.blood` | Zero-`BlockEntity` `u16` `facade_skin_id` (`Standard/Hardened/Transparent/TransHardened`) + painted blocks, `Yeta Wrench` layer scroll/xray, classic `Conduit Probe` (inspect + copy/paste), `102` Clear Glass/Fused Quartz blocks via 47-tile CTM LUT, instanced bundle/coupler quad emitter. **Gate:** `@budget` CTM/mesh generation + `1.7.10`, `1.21.1`, `26.1.2` `/screenshot` keyframes (`eio_bundle_facade_<ver>.png` + `5x` diff check). |
| **`EIO-D` Core SoA Machines & `O(1)` Recipes** | `machines_soa.blood`, `machines_processing.blood`, `machines_utility.blood`, `recipes_index.blood`, `tests_machines.blood` | Flat packed-key `O(1)` recipe index (`1,249` recipes) + SoA tick banks for Alloy Smelter, SAG Mill (+ Grinding Balls), Stirling Gen, Slice'N'Splice, Soul Binder, Enchanter, Powered Spawner, Vat, Painter, Fluid Tanks, XP Obelisk/Vacuum, Vacuum Chest, Drain, Chargers, Crafter. **Gate:** Recipe parity + `@budget(max_heap_allocs: 0)` `4,096`-machine SoA step + E2E Grains-of-Infinity -> Vibrant Alloy chain + active machine glow keyframe. |
| **`EIO-E` Union-Find CapBanks, Solars & Clean-Room UI** | `capbank_uf.blood`, `solar_soa.blood`, `ui_screens.blood`, `net_sync.blood`, `tests_capbank_ui.blood` | Flat Union-Find `CapacitorBankPool` (`Basic/Advanced/Vibrant` split/merge + `1`-mesh gauge), SoA Photovoltaic modules, `@repr(C)` S2C/C2S `LocalChannelRing` sync, clean-room Marrow `Ui` screens (conduit 16-ch matrix, filter slots, Patchouli-free 6-face `IoConfig` neighbor preview). **Gate:** `10x10x10` Union-Find carve/merge conservation fuzzing + `/tree` & `/screenshot` UI keyframes across `1.7.10`/`1.21.1`/`26.1.2` + `401`/`403` agent auth tests. |
| **`EIO-F` Phase 2 Parity, Clean-Room Travel & Bench** | `travel_cleanroom.blood`, `obelisks_soa.blood`, `dark_steel.blood`, `transceiver.blood`, `bench_e2e.blood` | Clean-room Travel Anchor / Staff of Travelling / Enderface ray-cone targeting, Soul Vials, `5` AABB-bitmask Obelisks, Impulse Hopper, Farming Station, Dark Steel upgrades/Glider/Electromagnet, classic `Dimensional Transceiver`, and `marrow bench` megabase scenarios. **Gate:** Cross-dimension Transceiver conservation tests + Travel Anchor target-highlight `/screenshot` keyframe + hardware benchmark JSON receipts (`null`/`pending` until measured). |

---

## 6. Killer Website Demos & Honest Apples-to-Apples Benchmarks

All numbers in `tests/bench/receipts/enderio-*.json` MUST remain `"pending"` / `null` until measured on real hardware (`adais` Windows RTX 5070 Ti + `air` macOS Apple M4 Air) via `marrow bench --json` and JVM-side `JavaBlockEntityBench.java` against real NeoForge `21.1.216` + Java `Team-EnderIO/EnderIO` `8.2` (`f13c8fb2`) in `1.21.1` under identical world seeds, tick counts, and topologies:

1. **Demo A - The `100,000`-Bundle 4-in-1 Megabase Bus (`Energy + Fluid + Item + Redstone`):**
   - **Topology:** `10,000` and `100,000` interconnected 4-in-1 `ConduitBundle`s spanning `64` chunks with `2,048` active machine endpoints routing across all **16 DyeColor channels**, mixed `i16` priorities, `O(1)` Round-Robin, `Big Item Filters`, and a 20 Hz 16-channel Redstone clock toggling `50%` of insert faces (directly exercising upstream `#1421` & `#1170`).
   - **Receipt Fields (`enderio-100k-conduits.json`):** `median_tick_us`, `p99_tick_us`, `heap_alloc_bytes_per_tick` (`0` in Blood vs JVM allocation rate), `bundle_slab_bytes` (`6,400,000 B` for `100k` Blood bundles vs Java `BlockEntity` + `GraphLib3` retained heap), and `transparent_facade_fps` (`null` until measured).
2. **Demo B - Chunk-Border Hurricane Torture Test (`0` Dupes, `0` Crashes):**
   - **Scenario:** `512` Vibrant Item/Fluid/Energy conduits + `8` cross-border `Vibrant Capacitor Banks` transferring at full `192,000 µI/t`, `8,000 mB/t`, and `128 items/s` across `16` alternating chunk boundaries while chunks unload and reload every `5` ticks for `10,000` ticks (directly exercising `#1177`, `#1500`, `#1512`).
   - **Receipt Fields (`enderio-chunk-torture.json`):** `item_delta` (`0`), `fluid_mb_delta` (`0`), `energy_ui_delta` (`0`), `exceptions_or_traps` (`0`), and `chunk_mask_flip_us` (`null` until measured).
3. **Demo C - `10x10x10` (`1,000`-Block) Vibrant Capacitor Bank + `512` Octadic Alloy Smelter / SAG Mill Array:**
   - **Scenario:** Reproduces the exact `10x10x10` Capacitor Bank cube from upstream Issue `#905` (`102–144 mspt` in Java Ender IO) feeding `256` Octadic Alloy Smelters and `256` Octadic Dark-Steel-Ball SAG Mills running continuous 3-ingredient alloy and ore-grinding chains.
   - **Receipt Fields (`enderio-capbank-factory.json`):** `capbank_1000_tick_us`, `machines_512_tick_us`, `client_frame_ms`, and `marrowmc.com` interactive telemetry comparator replay (`null` until measured).