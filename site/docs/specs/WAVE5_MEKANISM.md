# Wave 5 Specification - Mekanism (`mods/mekanism`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Architecture, License Audit & Parallel Builder Contract (`Wave 5`)
> **Target Package:** `mods/mekanism` (Tier 4 Mod, `caps: []` package, runtime `caps: [.Gen, .Machine, .Hud, .Net]`)
> **Supported Minecraft Hosts:** `1.7.10` · `1.21.1` · `26.1.2` (`Windows x86_64`, `macOS arm64`, `Linux x86_64`)
> **Upstream Reference:** [`mekanism/Mekanism`](https://github.com/mekanism/Mekanism) - branch `26.4` (`mod_version=10.8.0`), pinned commit `e5545c9cf056563590287e6e4f6e0ee1d2c10919` (`2026-12-22T01:14:12Z`)

---

## 1. License & Asset Audit Verdict

### 1.1 Verdict: **APPROVED (Permissive MIT - Assets Reusable With Mandatory Exclusions)**
A read-only audit of the full 18,885-entry recursive git tree of `mekanism/Mekanism` at `e5545c9cf056563590287e6e4f6e0ee1d2c10919` confirms:
- **Single permissive root `LICENSE` (`1,076 B`, SPDX `MIT`):** `Copyright (c) 2017-2025 Aidan C. Brady`. Zero secondary `LICENSE*`, `COPYING*`, or restrictive `NOTICE*` files exist anywhere in the repository.
- **Module declarations agree:** All four shipping `META-INF/neoforge.mods.toml` descriptors (`src/main`, `src/generators`, `src/tools`, `src/additions`) explicitly declare `license="MIT"`, `authors="Aidancbrady, Thommy101, Thiakil, pupnewfster, dizzyd"`, and `credits="unpairedbracket, CyanideX, Ridanisaurus and many others"` (`README.md` additionally credits artwork contributors `CyanideX`, `Ridanisaurus`, `Cheapshot`, and `Archadia`, plus code contributors `micdoodle`, `Bluexin`, and `JaSpr`).
- **Gradle & module topology:** `settings.gradle` includes only `annotation-processor` (plus `buildSrc`); `build.gradle` compiles `src/api`, `src/main` (`mekanism`), `secondaryModules = ['additions', 'generators', 'tools']`, `src/datagen` (committed output under `src/datagen/generated/<modid>/`), `src/integration`, `src/test`, and `src/gameTest`. **`MekanismDefense` (`src/defense`) has zero files** across `26.4`, `1.21.x`, and the `mekanism` GitHub organization.
- **Zero bundled fonts or third-party runtime JARs:** Zero `.ttf`/`.otf`/`.woff` files exist in the tree; the sole `.jar` is `gradle/wrapper/gradle-wrapper.jar` (`49,154 B`, excluded). All `3,009` Java source files (`12,609,863 B`) are excluded by design; 100% of simulation, networking, rendering, and UI logic is rewritten from scratch in Blood.

### 1.2 Exact Upstream Asset & Datagen Inventory (`e5545c9cf056563590287e6e4f6e0ee1d2c10919`)

Counts combine hand-authored `src/<module>/resources/` (`2,493` files, `14,708,824 B`) and committed `src/datagen/generated/<modid>/` (`10,846` non-cache files, `7,114,672 B`):

| Upstream Module (`modId`) | Textures (`.png`/`.mcmeta`) | Models & Item Defs (`.json`/`.obj`/`.mtl`/`.mek`) | Blockstates (`.json`) | Sounds (`.ogg` + `sounds.json`) | Lang (`78` + `5` `.json`) | Core Recipes (`.json`) | Datapack Chemicals (`.json`) | Module Total (`resources` + `datagen`) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `src/main` (`mekanism`) | `1,223` (`736,133 B`) | `896` (`1,181,131 B`) | `200` (`95,188 B`) | `48` (`2,032,936 B`) | `83` (`5,527,483 B`) | `1,988` (`651,698 B`) | `65` (`5,962 B`) | `8,520` (`15,198,573 B`) |
| `src/generators` (`mekanismgenerators`) | `68` (`52,601 B`) | `77` (`111,454 B`) | `29` (`5,514 B`) | `8` (`271,422 B`) | `83` (`924,603 B`) | `35` (`11,002 B`) | `3` (`279 B`) | `439` (`1,492,539 B`) |
| `src/tools` (`mekanismtools`) | `128` (`85,946 B`) | `200` (`37,821 B`) | `0` (`0 B`) | `0` (`0 B`) | `83` (`1,501,973 B`) | `107` (`32,627 B`) | `0` (`0 B`) | `680` (`1,782,305 B`) |
| `src/additions` (`mekanismadditions`) | `43` (`18,358 B`) | `362` (`144,320 B`) | `271` (`446,439 B`) | `2` (`7,206 B`) | `83` (`1,027,609 B`) | `1,114` (`446,292 B`) | `0` (`0 B`) | `3,700` (`3,350,079 B`) |
| **Combined Total** | **`1,462` (`893,038 B`)** | **`1,535` (`1,474,726 B`)** | **`500` (`547,141 B`)** | **`58` (`2,311,564 B`)** | **`332` (`8,981,668 B`)** | **`3,244` (`1,141,619 B`)** | **`68` (`6,241 B`)** | **`13,339` (`21,823,496 B`)** |

### 1.3 Mandatory Exclusions & Clean-Room Replacements (Hard Importer Deny-List)

| Excluded Path Pattern | Files (`Bytes`) | Audit Finding & Mandatory Action |
|---|---:|---|
| `src/main/resources/assets/mekanism/shaders/core/*.{vsh,fsh}` | `4` (`8,664 B`) | **Mojang shader derivation taint:** `mekasuit.vsh` (`//Like core/entity.vsh...`) and `sps.fsh` (`//Merge of position_tex_color and rendertype_lightning`) `#include <minecraft:fog.glsl>` and `<minecraft:oit.glsl>`. **Never import.** Write clean-room `#version 330 core` GLSL shaders in Blood. |
| `src/main/resources/assets/mekanism/{banner,icon,pride_icon}.png` | `3` (`95,604 B`) | **Upstream brand marks:** Official Mekanism logos/banners. **Exclude** and supply a distinct Marrow unofficial-port icon so zero endorsement is implied. |
| `src/*/resources/**/*.{blend,bbmodel,psd,py}` | `15` (`2,348,497 B`) | **Authoring sources & scripts:** `3` Blender `.blend` (`2.03 MB`), `9` Blockbench `.bbmodel` (`309 KB`), `2` `.psd` (`9 KB`), and `convert_uv.py` (`511 B`). **Exclude** from runtime assets and `.clot`. |
| `src/*/resources/META-INF/**` | `23` (`21,034 B`) | **NeoForge loader descriptors, access transformers & SPI files:** Irrelevant to Marrow. **Exclude.** |
| `**/*-compat/**`, `**/assets/emi/**`, `**/data/{create,framedblocks,projecte,per-viam-invenire,neoforge}/**`, `**/computer_help/**`, `**/scripts/*.zs`, `**/pe_custom_conversions/**` | `1,430` (`1,214,914 B`) | **Third-party mod integration data** (`Athena`, `AE2`, `BoP`, `BWG`, `Farmer's Delight`, `EMI`, `ProjectE`, `CC:Tweaked`, `CraftTweaker`). **Exclude** from base pack. |
| `MekanismFluids.HEAVY_WATER` vanilla water texture ref | `0` (identifier ref) | Upstream references `minecraft:block/water_still` / `water_flow` by ID at runtime (no Mojang PNG in repo). Resolve against the live Minecraft host atlas at runtime; never bundle vanilla PNGs. |

### 1.4 Unofficial-Port Naming, Disclaimer & Required MIT Notice
- **Public Name & Mod Manifest:** Display name **`Marrow Mekanism (Unofficial Blood Port)`** (`id: "mekanism"` solely for deterministic blockstate/texture/recipe namespace compatibility). Every README, UI header, and `THIRD_PARTY_LICENSES.md` entry MUST carry:
  > *"Unofficial clean-room Blood simulation and rendering rewrite built for Marrow. Not affiliated with, sponsored by, or endorsed by Aidan C. Brady or the Mekanism development team. Visual models, textures, sounds, localization strings, and recipe definitions are adapted from `mekanism/Mekanism` (`e5545c9cf056563590287e6e4f6e0ee1d2c10919`) under the MIT License."*
- **Embedded MIT Attribution (`mods/mekanism/THIRD_PARTY_LICENSES.md` & `.clot` `SECT_ASSET_VFS`):** Preserve `Copyright (c) 2017-2025 Aidan C. Brady`, the verbatim MIT permission and warranty text, and full credits to `Aidancbrady, Thommy101, Thiakil, pupnewfster, dizzyd, unpairedbracket, CyanideX, Ridanisaurus, Cheapshot, Archadia, micdoodle, Bluexin, JaSpr`.

---

## 2. Upstream Scope Inventory & Phased Priority Tiers

### 2.1 Grounded Upstream Registry Counts (`26.4` @ `e5545c9c`)

| Module | Blocks | Items | `TileEntityType`s | Fluids | Chemicals (`10.8` Unified Registry) | Multiblocks | Gear Modules | Entities | Core Recipes |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `src/main` (`mekanism`) | `200` | `344` | `119` fields (`60` reg groups) | `18` | `65` (`1` empty, `8` infuse, `14` clean/dirty slurries, `18` pigments, `24` gases/nuclear) | `5` (`TANK`, `MATRIX`, `BOILER`, `EVAPORATION`, `SPS`) | `32` | `2` (`flame`, `robit`) | `1,988` (`26` machine types + `5` special) |
| `src/generators` | `29` | `31` | `24` | `4` | `3` (`deuterium`, `tritium`, `fusion_fuel`) | `3` (`TURBINE`, `FISSION_REACTOR`, `FUSION_REACTOR`) | `2` | `0` | `35` |
| `src/tools` | `0` | `91` | `0` | `0` | `0` | `0` | `0` | `0` | `107` |
| `src/additions` | `271` | `297` | `0` | `0` | `0` | `0` | `0` | `9` (`7` baby mobs, `balloon`, `obsidian_tnt`) | `1,114` |
| `src/defense` | `0` | `0` | `0` | `0` | `0` | `0` | `0` | `0` | `0` *(absent upstream)* |
| **Total** | **`500`** | **`763`** | **`143`** | **`22`** | **`68`** | **`8`** | **`34`** | **`11`** | **`3,244`** |

### 2.2 Phase 1 - Playable Showcase & Megabase Killer (Wave 5 Primary Target)
1. **All 5 Transmitter Families × 4 Tiers (`Basic` / `Advanced` / `Elite` / `Ultimate`):** `UniversalCable` (Joules), `MechanicalPipe` (mB fluid), `PressurizedTube` (mB unified chemical), `LogisticalTransporter` + `Diversion`/`Restrictive` + `LogisticalSorter` (routed item packets), and `ThermodynamicConductor` (`i64` milli-Kelvin heat).
2. **Core Processing Machines, Tier 1–4 Factories (`3 / 5 / 7 / 9` Lanes + Auto-Sort) & Full 1×–5× Ore Chain:** `MetallurgicInfuser`, `EnrichmentChamber`, `Crusher`, `EnergizedSmelter`, `OsmiumCompressor`, `Combiner`, `PrecisionSawmill`, `PurificationChamber` (`3×`), `ChemicalInjectionChamber` (`4×`), `ChemicalDissolutionChamber` + `ChemicalWasher` + `ChemicalCrystallizer` (`5×`), plus the chemical support plant (`ElectrolyticSeparator`, `ChemicalOxidizer`, `ChemicalInfuser`, `RotaryCondensentrator`, `PressurizedReactionChamber`, `IsotopicCentrifuge`, `SolarNeutronActivator`, `ElectricPump`, `ResistiveHeater`, `FuelwoodHeater`) and all 8 machine upgrades (`Speed`, `Energy`, `Chemical`, `Filter`, `Muffling`, `Anchor`, `StoneGenerator`, `XpContainment`) + `Configurator` 6-face IO.
3. **Tiered Storage & Worldgen Ores:** `EnergyCube` (`4` tiers + Creative), `FluidTank` (`4` tiers), `ChemicalTank` (`4` tiers), `Bin` (`4` tiers), `RadioactiveWasteBarrel`, and deterministic `HOOK_CHUNK_GEN` veins (`Osmium`, `Tin`, `Lead`, `Uranium`, `Fluorite`).
4. **6 Core Multiblocks (`main` + `generators`):** `DynamicTank`, `ThermalEvaporationPlant` (Water -> Brine -> Lithium), `InductionMatrix` (tiered Cells/Providers), `ThermoelectricBoiler` (`SuperheatingElement` -> Steam), `IndustrialTurbine` (rotors/blades/coils/vents/condensers water recovery), and **`FissionReactor`** (`3×4×3` to `18×18×18`, Water & Sodium -> Superheated Sodium cooling, `ControlRodAssembly`, `FissionReactorLogicAdapter` SCRAM, meltdown explosion + chunk radiation decay).
5. **Full `MekanismGenerators` Suite:** `HeatGenerator`, `SolarGenerator`, `AdvancedSolarGenerator`, `WindGenerator`, `BioGenerator`, `GasBurningGenerator` (Ethene), `FissionReactor`, and **`FusionReactor`** (`Hohlraum` + `Laser` ignition, D-T / D+T injection, air & water/steam modes).
6. **`DigitalMiner` & Essential Field Gear:** Amortized palette-bitmask `DigitalMiner` (`0..64` block radius, silk-touch, inverse, replacement block enforcement) plus `Jetpack` / `ArmoredJetpack`, `ScubaTank` + `FreeRunners`, `HazmatSuit`, `AtomicDisassembler`, and `GeigerCounter` / `Dosimeter`. *(Defer modular `MekaSuit`/`MekaTool` armor-shader & 34-module system cleanly to Phase 2.)*

### 2.3 Phase 2 - Complete Upstream Parity
- **Endgame Antimatter & QIO Logistics:** `SPS` (`Supercritical Phase Shifter` -> Polonium-to-Antimatter + clean-room `#version 330 core` orbit shader) + `AntiprotonicNucleosynthesizer`; `QIO` (`QIODriveArray`, tiered QIO Drives, `QIODashboard`, `QIOImporter`/`Exporter`/`RedstoneAdapter` backed directly by `text.TrigramIndex` (`packages/core/text`) for `< 50 µs` million-item substring search).
- **Modular Endgame Gear & Remaining Utilities:** `MekaSuit` (4 pieces) + `MekaTool` + all `34` `MekanismModules`/`GeneratorsModules` (with clean-room `#version 330 core` HSV-tint/dissolve shader), `Teleporter` & `QuantumEntangloporter`, `Laser` / `LaserAmplifier` / `LaserTractorBeam`, `Robit` entity + `Chargepad`, `FormulaicAssemblicator`, `CardboardBox`, `PaintingMachine` / `PigmentExtractor` / `PigmentMixer`, `DimensionalStabilizer`, `NutritionalLiquifier` + `Canteen`, `SeismicVibrator` + `SeismicReader`, `SecurityDesk`, `IndustrialAlarm`, `Oredictionificator`.
- **Secondary Content Modules:** Table-driven registration of all `91` `MekanismTools` items (`Bronze`, `Lapis`, `Osmium`, `Refined Glowstone`, `Refined Obsidian`, `Steel` tools/paxels/shields/armor) and `271` `MekanismAdditions` plastic/glow blocks + `9` entity types.

---

## 3. Top Real Mekanism Bugs & Bottlenecks Killed From Day One

| # | Upstream Java Failure Mode & Verified Issue Refs | Root Cause in Java / NeoForge | First-Principles Blood SoA / CSR Fix & Invariant |
|---|---|---|---|
| **1** | **`DynamicNetwork` O(N) flood-fill & leaked networks on chunk load/unload** (`DynamicNetwork.java`, `TransmitterNetworkRegistry.java`, `#4676`, `#7062`) | Unloading/loading 1 chunk traverses entire object graphs to split/merge `DynamicNetwork` instances and leaks dead sets in `TransmitterNetworkRegistry`. | **Chunk-Section Supernode CSR (`TransmitterGrid`):** Each `16×16×16` section precomputes `1..6` boundary supernodes; chunk load/unload re-unions only `B <= 24` border ports via flat `uf_parent: Vec<u32>` with generation-stamped free-list recycling (`0` leaked networks). |
| **2** | **Transmitter `BlockEntity` tick & `AcceptorCache` pointer-chasing storm** (`TileEntityTransmitter.java`, `AcceptorCache.java`, legacy `FloatingLong`) | `100,000` cables allocate `100,000` JVM `BlockEntity` objects, `EnumMap` capability caches, and boxed math wrappers. | **Zero-`BlockEntity` Conduits:** Cables/pipes/tubes are pure blockstate IDs. `100,000` connected cables collapse into **one `64 B` `ConduitNet` row** + contiguous CSR acceptor slice `acc_node_side[off..off+len]`, ticked in `O(nets + acceptors)`. |
| **3** | **`LogisticalTransporter` item duplication on pipe break, broken upgrades & render lag** (`LogisticalTransporterBase.java`, `#8683`, `#6660`, `#7983`, `#5274`) | Heap `TransporterStack` objects duplicate when broken mid-transit (`#8683`), orphan links on in-place tier upgrade (`#6660`), and still render inside opaque pipes (`#5274`). | **Single-Authority `TransitPacket` Ring:** Items move into a dense SoA slot (`transit_item`, `transit_qty`, `transit_net`, `transit_rem_ticks`) via atomic extract; breaking/upgrading splices or spills that exact slot once (`inv + transit + drops == const`), and opaque pipes set `SYNC_VISUAL_NONE`. |
| **4** | **Floating-point `double` heat runaway, negative-Kelvin glitch & `NaN` poison** (`HeatAPI.java`, `TileEntityResistiveHeater`, `#8594`) | Explicit Euler `double` heat transfer overshoots equilibrium across disparate capacities, driving temperatures negative (`#8594`) or `NaN`. | **Fixed-Point `i64` milli-Kelvin (`1 K = 1,000 mK`) + `i128` Equilibrium Clamp:** Two-pass symmetric flux clamps `\|dq\| <= \|T_a - T_b\| * C_a * C_b / (C_a + C_b)` in `i128` pico-Joules. Nodes **cannot** cross equilibrium, drop `< 0 mK`, or emit `NaN`. |
| **5** | **Multiblock rebuild spikes, chunk-border splits, Matrix data loss & Fusion flameout on restart** (`MultiblockManager.java`, `#3537`, `#7303`, `#7970`, `#7957`, `#8435`) | `HashSet<BlockPos>` 3D flood-fills stall server ticks; editing Induction Matrix cells drops stored energy (`#7970`); Fusion loses ignition state on restart (`#7957`). | **Canonical `min_corner` Controller Record (`MultiblockPool`):** Energy, plasma `temp_mk`, fuel, and `IGNITED` bit live in a flat controller row keyed by canonical AABB `min_corner`, persisted atomically. Unloaded member chunks set `FROZEN_UNLOADED` instead of splitting. |
| **6** | **`DigitalMiner` 64-radius scan spikes, idle power drain & locale-broken inputs** (`TileEntityDigitalMiner.java`, `#4174`, `#7185`, `#8608`) | Boxed `BlockPos` scans over `6.39M` blocks spike tick time; missing replacement blocks still drain power (`#7185`); localized number formatting breaks GUI fields (`#8608`). | **Chunk-Palette Bitmask Sweep (`MinerState`):** Matches filter bitset against each `16×16×16` section palette in `O(palette_len)` (`<= 4` sections/tick into flat `u64` bitsets), gates energy draw on replacement item presence, and parses raw ASCII digits in `Ui.input`. |
| **7** | **`FluidTank` / `ChemicalTank` sync packet storms & unauthenticated C2S mutations** (`PacketFluidNetworkContents`, `#8600`) | Continuous minor mB changes broadcast redundant packets every tick; C2S packets lacked strict server-side auth/range checks (`#8600`). | **Quantized `1/256` 5-Tick Delta Frames & Capability-Checked C2S:** S2C visual fills quantize to `u8` (`0..=255`) and send at most every `5` ticks on `\|dl\| >= 1`; every C2S command verifies sender distance `<= 8.0` blocks, frequency ownership, and bounds. |
| **8** | **Custom dimension height crashes** (`TileEntityWindGenerator`, `#8668`, `#8676`) | `Math.clamp(y, minY, maxY)` throws `IllegalArgumentException` when custom dimension `minY > logicalMaxY`, crashing the server. | **Total Branchless Integer Helpers:** All world-height and coordinate scaling uses total `clamp_i32(v, lo, max_i32(lo, hi))`; zero throwing paths exist in Blood tick code, backed by Marrow's 3-strike trap firewall. |

---

## 4. First-Principles Blood Architecture (`mods/mekanism`)

### 4.1 Strict Workspace DAG & Capability Firewall
- **`mods/mekanism/package.blood` (Tier 4, `caps: []`):** Depends strictly downward on lower-tier packages including `text`, `graph`, `resource`, `craft`, `storage`, `thermo`, `content`, `wire`, `pack`, and `marrow` *(replacing retired `packages/game/sim`, `BLK-012`; see `mods/mekanism/package.blood` and `WAVE5_MASTER_ABI.md` Section 6)*, with `unloaded: ["mods/mekanism/marrow.blood"]`. Zero OS, filesystem, network-socket, or FFI capabilities (`marrow check --blood` passes with `Tier(dep) < Tier(mekanism)`).
- **`mods/mekanism/marrow.blood`:** `id: "mekanism"`, `name: "Marrow Mekanism (Unofficial)"`, `version: "0.1.0"`, `side: .Both`, `mc: ["1.7.10", "1.21.1", "26.1.2"]`, `caps: [.Gen, .Machine, .Hud, .Net]`, hooks `[.ServerTick, .ClientTick, .ChunkGen, .Hud2d, .NetS2c, .NetC2s]` (extending cleanly with Wave 5 `BLK-004` block/chunk/instanced-mesh hooks).

```text
Tier 4:  mods/mekanism (caps: [], namespace mekanism)
            │
            ├──► Tier 1: packages/sdk (marrow.{Host, Ui, Gpu, Sim, SimHost})
            └──► Lower tiers: packages/core/{wire, pack, text, save}, packages/game/{graph, resource, craft, storage, thermo, content, combat, ai}  [+ cli `import-assets` at build time; retired `packages/game/sim`]
```

### 4.2 Portable SoA / CSR Data Model (`blood 0.0.12` + `0.0.13` Contract)
All files inside `mods/mekanism/` share `namespace mekanism` and strictly obey Section 0 of `site/docs/specs/MARROW_ARCHITECTURE.md` (explicit `pub`/`priv` on every item and field, attached `///` docs, no `let mut`, no `/* */`, no `as` casts, `.len()`, `@derive(Copy, Eq)`):

```blood
namespace mekanism

/// Unified chemical table (`0 = EMPTY`, `1..=68` upstream gases, infuse types, pigments, and slurries).
pub struct ChemicalTable {
    /// Category and hazard bitflags (`GAS | INFUSE | PIGMENT | SLURRY | RADIOACTIVE | FUEL`).
    pub flags: Vec<u8>
    /// Packed `0xAARRGGBB` tint used by tanks, tubes, and gauge widgets.
    pub tint_argb: Vec<u32>
    /// Reference temperature in fixed-point milli-Kelvin (`300_000` = `300.000 K`).
    pub temp_mk: Vec<i64>
    /// Combustion energy density in Joules per millibucket (`0` for non-fuels).
    pub fuel_j_per_mb: Vec<u64>
    /// Specific radioactivity in micro-Sieverts per millibucket-tick (`0` for stable chemicals).
    pub rad_usv: Vec<u32>
}

/// Chunk-section supernode CSR and incremental Union-Find network solver for all 5 conduit kinds.
pub struct TransmitterGrid {
    /// Packed conduit kind (`bits 0..2`), tier (`bits 3..4`), and redstone/diversion mode (`bits 5..7`).
    pub kind_tier: Vec<u8>
    /// 6-bit connection mask (`N/S/E/W/U/D`) plus 2-bit pull/push override flag per supernode.
    pub side_mask: Vec<u8>
    /// Disjoint-set parent index per supernode for `O(alpha(N))` split/merge on chunk borders.
    pub uf_parent: Vec<u32>
    /// Dense active `ConduitNet` index per supernode.
    pub net_id: Vec<u32>
    /// Dirty chunk-section indices queued for pre-tick boundary re-linking.
    pub dirty_sections: Vec<u32>
    /// Total buffered electrical energy (Joules) per active `ConduitNet`.
    pub net_energy_j: Vec<u64>
    /// Aggregate electrical capacity (Joules) across all cables in each `ConduitNet`.
    pub net_cap_j: Vec<u64>
    /// Active fluid or chemical ID (`0` when empty) buffered in each pipe/tube `ConduitNet`.
    pub net_res_id: Vec<u16>
    /// Buffered fluid or chemical volume (mB) per `ConduitNet`.
    pub net_res_mb: Vec<u64>
    /// Aggregate fluid or chemical capacity (mB) per `ConduitNet`.
    pub net_res_cap_mb: Vec<u64>
    /// CSR row offsets (`net_count + 1`) into `acc_target` for connected machine/multiblock ports.
    pub acc_csr_off: Vec<u32>
    /// Packed `(pool_kind: 2b, face: 3b, node_idx: 27b)` acceptor descriptors.
    pub acc_target: Vec<u32>
    /// Single-authority in-flight `LogisticalTransporter` packet item IDs (`0` = free slot).
    pub transit_item: Vec<u16>
    /// Stack quantity for each in-flight `TransitPacket`.
    pub transit_qty: Vec<u16>
    /// Owning transporter `ConduitNet` ID for each in-flight packet.
    pub transit_net: Vec<u32>
    /// Remaining ticks before delivery to `transit_dst_acc`.
    pub transit_rem_ticks: Vec<u16>
    /// Destination acceptor index for each in-flight packet.
    pub transit_dst_acc: Vec<u32>
}

/// Contiguous SoA pool for single-block processing machines, storage blocks, and 1..9-lane Factories.
pub struct MachinePool {
    /// Machine archetype ID (`Enricher`, `Crusher`, `Infuser`, `Dissolution`, `Washer`, `Crystallizer`, ...).
    pub kind: Vec<u8>
    /// Tier index (`0 = Base`, `1 = Basic 3-lane`, `2 = Advanced 5-lane`, `3 = Elite 7-lane`, `4 = Ultimate 9-lane`).
    pub tier: Vec<u8>
    /// Installed Speed (`bits 0..3`) and Energy (`bits 4..7`) upgrade counts (`0..=8` each).
    pub upgrades_se: Vec<u8>
    /// Installed Chemical/Muffling/Filter/Anchor/AutoSort bitflags.
    pub upgrade_flags: Vec<u8>
    /// Six 4-bit face IO modes (`None`, `Input`, `Output`, `Energy`, `Chemical`, `Extra`) packed into `24` bits.
    pub side_cfg: Vec<u32>
    /// Stored electrical energy in Joules.
    pub energy_j: Vec<u64>
    /// Effective electrical capacity in Joules (recomputed from `upgrades_se` LUT on upgrade change).
    pub energy_cap_j: Vec<u64>
    /// Auxiliary fluid ID and volume (mB) for Washers, Separators, Pumps, and PRC.
    pub fluid_id: Vec<u16>
    /// Stored auxiliary fluid volume in millibuckets.
    pub fluid_mb: Vec<u32>
    /// Primary input chemical ID and volume (mB).
    pub chem_in_id: Vec<u16>
    /// Stored input chemical volume in millibuckets.
    pub chem_in_mb: Vec<u32>
    /// Primary output chemical ID and volume (mB).
    pub chem_out_id: Vec<u16>
    /// Stored output chemical volume in millibuckets.
    pub chem_out_mb: Vec<u32>
    /// World coordinates `(x, y, z)` per machine.
    pub pos_x: Vec<i32>
    /// World Y coordinate per machine.
    pub pos_y: Vec<i32>
    /// World Z coordinate per machine.
    pub pos_z: Vec<i32>
    /// Flat `9`-lane stride arrays (`machine_idx * 9 + lane`) for input/output items, progress, and cached recipe ID.
    pub lane_in_item: Vec<u16>
    /// Buffered input item count per factory lane.
    pub lane_in_qty: Vec<u16>
    /// Buffered primary output item ID per factory lane.
    pub lane_out_item: Vec<u16>
    /// Buffered primary output item count per factory lane.
    pub lane_out_qty: Vec<u16>
    /// Accumulated recipe work ticks per factory lane.
    pub lane_progress: Vec<u16>
    /// Cached `MRCPv2` recipe row index (`0xFFFF` = uncached/idle) per factory lane.
    pub lane_recipe: Vec<u16>
}

/// Symmetric two-pass fixed-point `i64` milli-Kelvin thermal solver (`0` `NaN`, Second-Law monotone).
pub struct HeatSolver {
    /// Node temperature in milli-Kelvin (`>= 0`, standard ambient `300_000`).
    pub temp_mk: Vec<i64>
    /// Heat capacity (`J / K`, scaled integer `>= 1`) per thermal node.
    pub heat_cap: Vec<i64>
    /// Inverse conduction and insulation coefficients (`>= 1`).
    pub inv_conduction: Vec<i64>
    /// Inverse insulation coefficient against biome ambient temperature.
    pub inv_insulation: Vec<i64>
    /// Local biome ambient temperature in milli-Kelvin per thermal node.
    pub ambient_mk: Vec<i64>
    /// Pre-allocated per-tick temperature delta accumulator (zero heap alloc in steady state).
    pub delta_scratch_mk: Vec<i64>
    /// Undirected thermal conduction edge endpoints (`edge_a[e] <-> edge_b[e]`).
    pub edge_a: Vec<u32>
    /// Second endpoint index per undirected thermal conduction edge.
    pub edge_b: Vec<u32>
}

/// Canonical `min_corner`-keyed SoA pool for all 8 multiblock structures.
pub struct MultiblockPool {
    /// Archetype tag (`Tank`, `Evap`, `Matrix`, `Boiler`, `Turbine`, `Fission`, `Fusion`, `SPS`).
    pub kind: Vec<u8>
    /// Lifecycle flags (`FORMED | ACTIVE | IGNITED | FROZEN_UNLOADED | SCRAM | SODIUM_COOLED`).
    pub flags: Vec<u8>
    /// Canonical exterior AABB bounds `(min_x, min_y, min_z)` and `(max_x, max_y, max_z)`.
    pub min_x: Vec<i32>
    /// Exterior minimum Y coordinate.
    pub min_y: Vec<i32>
    /// Exterior minimum Z coordinate.
    pub min_z: Vec<i32>
    /// Exterior maximum X coordinate.
    pub max_x: Vec<i32>
    /// Exterior maximum Y coordinate.
    pub max_y: Vec<i32>
    /// Exterior maximum Z coordinate.
    pub max_z: Vec<i32>
    /// Fuel assembly count (Fission), blade count (Turbine), or superheater count (Boiler).
    pub part_count: Vec<u32>
    /// Configured burn or injection rate in `mB/tick` (clamped by `ControlRodAssembly`).
    pub rate_mb_t: Vec<u32>
    /// Core or plasma temperature in fixed-point milli-Kelvin (`HeatSolver` linked).
    pub core_temp_mk: Vec<i64>
    /// Structural damage in basis points (`0..=10_000`; `10_000` triggers deterministic meltdown).
    pub damage_bp: Vec<u32>
    /// Stored electrical energy (Matrix, Turbine, Fusion) in Joules.
    pub energy_j: Vec<u64>
    /// Maximum electrical capacity in Joules.
    pub energy_cap_j: Vec<u64>
    /// Primary input fluid/coolant ID and volume (mB) (Water, Sodium, Brine).
    pub coolant_id: Vec<u16>
    /// Stored coolant volume in millibuckets.
    pub coolant_mb: Vec<u64>
    /// Heated output chemical ID and volume (mB) (Steam, Superheated Sodium, Lithium).
    pub hot_out_id: Vec<u16>
    /// Stored heated output volume in millibuckets.
    pub hot_out_mb: Vec<u64>
    /// Fissile or D-T fuel volume (mB) and nuclear waste volume (mB).
    pub fuel_mb: Vec<u64>
    /// Accumulated nuclear waste volume in millibuckets.
    pub waste_mb: Vec<u64>
}

/// Amortized chunk-palette bitmask scanner for `DigitalMiner` instances.
pub struct MinerState {
    /// Miner world origin `(x, y, z)`, horizontal radius (`0..=64`), and vertical `[min_y, max_y]` bounds.
    pub origin_x: Vec<i32>
    /// Miner world Y coordinate.
    pub origin_y: Vec<i32>
    /// Miner world Z coordinate.
    pub origin_z: Vec<i32>
    /// Configured horizontal chunk-scan radius (`0..=64` blocks).
    pub radius: Vec<u8>
    /// Configured minimum Y mining elevation.
    pub min_y: Vec<i16>
    /// Configured maximum Y mining elevation.
    pub max_y: Vec<i16>
    /// Mode flags (`RUNNING | SILK_TOUCH | INVERSE | REQUIRE_REPLACE | AUTO_EJECT`).
    pub flags: Vec<u8>
    /// Replacement block item ID (`0` when replacement is disabled).
    pub replace_item: Vec<u16>
    /// Cursor of the next `16x16x16` section to palette-scan (`<= 4` sections scanned per tick).
    pub scan_cursor: Vec<u32>
    /// Offset and bit cursor into flat pre-allocated `mine_queue_bits: Vec<u64>` target bitset.
    pub queue_off: Vec<u32>
    /// Remaining target blocks discovered in the current scan pass.
    pub remaining: Vec<u32>
    /// Shared flat bitset storage (`64` block targets per `u64` word).
    pub mine_queue_bits: Vec<u64>
}

/// Immutable `.clot` `xxh64` asset and binary-table handles mapped at mod boot.
@derive(Copy, Eq)
pub struct AssetManifest {
    /// `xxh64("mekanism:tables/recipes.mrcp2", 0)` (`32 B` stride multi-input recipe records).
    pub recipes_hash: u64
    /// `xxh64("mekanism:tables/chemicals.mchm", 0)` (`24 B` stride chemical descriptors).
    pub chemicals_hash: u64
    /// `xxh64("mekanism:tables/models.mmdl", 0)` (`32 B` stride baked quad meshes).
    pub models_hash: u64
    /// `xxh64("mekanism:lang/en_us.bin", 0)` (sorted string-table key/value blob).
    pub lang_en_hash: u64
}
```

### 4.3 Zero-Allocation Steady-State Tick (`@budget(max_heap_allocs: 0)`) & Invariants
1. **Six-Phase Fixed-Order Server Tick (`step_mek_world`):**
   - **Phase 1 (`relink_dirty_conduits`):** Returns immediately (`0` branches over nodes) when `dirty_sections.len() == 0u64`; otherwise runs in-place Union-Find over pre-reserved scratch slices.
   - **Phase 2 (`step_passive_and_fuel_generators`):** Updates Solar, Wind (`clamp_i32`), Heat, Bio, and Gas-Burning outputs into local `energy_j` / `temp_mk`.
   - **Phase 3 (`step_transmitter_grids`):** Distributes energy, fluid, and chemicals across CSR acceptors using integer `quotient + remainder_cursor` fairness (zero floating-point drift, zero lost Joules/mB) and decrements `transit_rem_ticks`.
   - **Phase 4 (`step_machines_and_factories`):** Evaluates `1..9` lanes linearly using cached `lane_recipe` (`MRCPv2` O(1) index) and a `9`-entry `const` upgrade multiplier LUT (`0..=8` upgrades). Auto-Sort redistributes input stacks across active lanes in place.
   - **Phase 5 (`step_heat_and_multiblocks`):** Accumulates symmetric `i128`-clamped fluxes into `delta_scratch_mk`, applies deltas, then steps Evaporation, Boiler, Fission (`burn -> cool -> damage_bp -> LogicAdapter SCRAM -> meltdown`), Turbine (`steam -> energy_j + condenser water return`), Fusion (`D-T burn -> plasma_mk -> steam/energy`), and Matrix.
   - **Phase 6 (`step_miners_and_quantized_sync`):** Scans `<= 4` chunk-section palettes, mines `1` queued set bit when energy and replacement block checks pass, and encodes `1/256`-quantized delta frames every `5` ticks into a fixed `sync_buf: [u8; 4096]` over `marrow.Host.send`.
2. **Mandatory `@budget` & `SimHost` Property-Test Invariants:**
   - `@budget(max_heap_allocs: 0) priv fn zero_alloc_mek_tick(mut w: MekWorld) needs { marrow.Host }` verified over `200` ticks (including `5`-tick S2C sync bursts) with `10,000` conduits, `100` Ultimate Factories, and an active Fission+Boiler+Turbine loop.
   - **Property 1 (Exact Mass & Energy Conservation):** In closed graphs (generators/voids off), `sum(energy_j)`, `sum(fluid_mb)`, `sum(chem_mb)`, and `sum(items_inv + items_transit + items_dropped)` remain invariant across arbitrary pipe breaks (`#8683`), tier upgrades (`#6660`), Matrix edits (`#7970`), and chunk unload/reload permutations (`#4676`).
   - **Property 2 (Adiabatic Second-Law Monotonicity):** With `inv_insulation = I64_MAX`, `min_0 <= temp_mk[i] <= max_0`, `temp_mk[i] >= 0`, and total enthalpy `sum(temp_mk[i] * heat_cap[i])` drifts by `0` pico-Joules over `100,000` randomized conduction steps.
   - **Property 3 (Bit-Exact Cross-Platform Meltdown & SCRAM):** Identical initial reactor state produces identical `core_temp_mk`, `damage_bp`, SCRAM tick, or meltdown tick on Windows `x86_64` and macOS `arm64`.

### 4.4 Pure-Blood Asset Importer CLI (`marrow import-assets mekanism` - Zero JS/Bun)
Per `AGENTS.md` (*Blood-First & Single CLI*) and `BLK-006`, asset ingestion lives inside `cli/cmd_import_assets.blood` (invoked as `marrow import-assets mekanism --zip <temp>/mekanism-e5545c9c.zip --sha e5545c9cf056563590287e6e4f6e0ee1d2c10919 -o mods/mekanism/assets`):
1. **Untrusted-Archive Firewall:** Inspects the ZIP Central Directory *before* inflating any entry: rejects path traversal (`..`), symlinks, executable entries, or expansion ratios `> 32x` (zip-bomb guard), verifies pinned commit tree prefix, and hard-fails if any Section 1.3 deny-listed pattern matches.
2. **Deterministic Binary Compilation:** Packs the `1,462` MIT PNGs into `atlas.png` + UV/animation LUT (`SECT_TEX_ATLAS`), compiles `models`/`blockstates`/`.obj`/`.obj.mek` into `32 B`-stride `models.mmdl`, compiles the `68` unified chemicals into `24 B`-stride `chemicals.mchm`, compiles all `3,244` core recipes across `26` processing types into `32 B`-stride `MRCPv2` (`recipes.mrcp2` in `SECT_BIN_TABLES`), packs `54` `.ogg` files + `en_us.bin` (`--all-locales` optional) into `SECT_ASSET_VFS`, and generates `mods/mekanism/THIRD_PARTY_LICENSES.md`.

---

## 5. Parallel Swarm Builder Plan (7 Autonomous Vertical Tracks, Disjoint Files)

**Pre-Flight Seed (Orchestrator Gate Before Fan-Out):** Confirm Wave 5 host primitive `BLK-004` (`RegisterBlock`, `BlockPlaced`, `BlockInteract`, `ChunkUnload`, instanced mesh submit) is landed in `packages/sdk` + `host`, then commit the frozen 70-line seed (`mods/mekanism/{package.blood, marrow.blood, ids.blood}`) so all 7 builders run concurrently with **zero shared file edits** and isolated `--db %TEMP%\opencode\db-mek-b<N>`:

| Builder | Subsystem Scope (End-to-End Vertical Ownership) | Exclusive File Ownership (Zero Overlap) | Required `@budget`, `SimHost` Property Tests, E2E & Keyframe Deliverable |
|---|---|---|---|
| **`B1`** | **Pure-Blood Importer & Binary Codecs:** `marrow import-assets mekanism` CLI, ZIP CD security/license firewall, `MRCPv2` (`32 B`), `MCHM` (`24 B`), `MMDL` (`32 B`) encoders/decoders, `THIRD_PARTY_LICENSES.md`. | `cli/cmd_import_assets.blood`, `mods/mekanism/assets_codec.blood`, `mods/mekanism/assets_test.blood`, `mods/mekanism/THIRD_PARTY_LICENSES.md` *(+1 line dispatch in `cli/main.blood`)* | `@budget(max_heap_allocs: 0)` on `decode_mrcp2_at` / `decode_mchm_at`; truncated/corrupt byte fuzz tests; CLI test asserting `.vsh`/`.fsh`/`.blend`/`*-compat` rejection; `marrow fuse` + `marrow inspect` verification of `pack.clot`. |
| **`B2`** | **`TransmitterGrid` Logistics Engine:** All 5 transmitter kinds × 4 tiers, `Diversion`/`Restrictive`, `LogisticalSorter`, chunk-supernode CSR + Union-Find, `TransitPacket` ring. | `mods/mekanism/transmitters.blood`, `mods/mekanism/transmitters_test.blood` | `@budget(max_heap_allocs: 0)` on 100k-conduit tick; property tests proving zero item dupe on mid-transit break (`#8683`), lossless tier upgrade (`#6660`), and chunk split/merge commutativity (`#4676`, `#7062`). |
| **`B3`** | **`MachinePool` & 5× Ore Chain:** All 22 processing machines, Tier 1–4 Factories (`3..9` lanes + Auto-Sort), 1×–5× ore chemistry, Cubes/Tanks/Bins/WasteBarrel, 6-face packed `u32` IO & upgrades LUT. | `mods/mekanism/machines.blood`, `mods/mekanism/machines_test.blood` | `@budget(max_heap_allocs: 0)` on 100× Ultimate 9-lane Factories (`900` lanes); full `1 raw uranium/osmium -> 5 ingots` stoichiometric conservation property test across Acid/HCl/Oxygen loops. |
| **`B4`** | **`HeatSolver` & Core Multiblocks:** Fixed-point `i64` milli-Kelvin solver, `CuboidValidator` (`min_corner` controller + `FROZEN_UNLOADED`), `DynamicTank`, `ThermalEvaporationPlant`, `InductionMatrix`, `ThermoelectricBoiler`. | `mods/mekanism/heat_multiblocks.blood`, `mods/mekanism/heat_multiblocks_test.blood` | `@budget(max_heap_allocs: 0)` thermal + multiblock step; adiabatic Second-Law fuzz test (`0` `NaN`, `0` negative Kelvin `#8594`); Induction Matrix live cell add/remove energy conservation test (`#7970`). |
| **`B5`** | **Generators, Reactors, Turbine & Radiation:** `Heat`/`Solar`/`AdvSolar`/`Wind`/`Bio`/`GasBurning` generators, `FissionReactor` (Water & Sodium + SCRAM + meltdown), `IndustrialTurbine`, `FusionReactor`, chunk radiation grid. | `mods/mekanism/generators_reactors.blood`, `mods/mekanism/generators_reactors_test.blood` | `@budget(max_heap_allocs: 0)` closed Fission->Boiler->Turbine loop; `WindGenerator` inverted-dimension `minY > maxY` fuzz (`#8668`); Fusion restart ignition persistence (`#7957`); bit-exact SCRAM/meltdown tick test. |
| **`B6`** | **`DigitalMiner`, Worldgen, Gear & Phase-2 Parity:** 5 worldgen ores, palette-bitmask `DigitalMiner`, Phase-1 gear (`Jetpack`/`Scuba`/`Hazmat`/`Disassembler`), Phase-2 `QIO` (`text.TrigramIndex`), `SPS`, clean-room GLSL, `Tools` & `Additions` tables. | `mods/mekanism/miner_world_gear.blood`, `mods/mekanism/miner_world_gear_test.blood` | `@budget(max_heap_allocs: 0)` miner palette scan + `QIO` search; `DigitalMiner` missing-replacement zero-drain test (`#7185`) & raw digit parser (`#8608`); deterministic multi-chunk ore-vein seed test. |
| **`B7`** | **Root Mod Wiring, Auth Net, `Ui` Drawers, Keyframes & Bench:** `MekWorld` hooks, `1/256` 5-tick S2C delta sync + authenticated C2S (`#8600`), semantic `marrow.Ui` machine/reactor/miner panels, instanced render submit, live multi-MC E2E & golden PNGs. | `mods/mekanism/lib.blood`, `mods/mekanism/net_ui.blood`, `mods/mekanism/e2e_bench_test.blood` | Full compiled `marrow.dll`/`.dylib` + `marrow-agent-core.jar` + `pack.clot` E2E across `1.7.10`, `1.21.1`, `26.1.2` (happy path + `401`/`403` + forged C2S rejection + trap isolation + exit `0`), golden PNGs + `5x` diff review. |

**Mandatory Stop-and-Log Contract (All 7 Builders):** Never invent fragile Java/Mixin workarounds or fake stubs. If any Marrow SDK/host/CLI primitive is missing or broken (including `BLK-004` edge cases), append the next `BLK-XXX` entry to `site/docs/ledgers/BLOCKERS.md` and stop cleanly; log any Blood compiler/stdlib quirk under `BLD-XXX` in `site/docs/ledgers/BLOOD_FEEDBACK.md`.

---

## 6. Killer Website Demos & Apples-to-Apples Benchmarks

Every benchmark scene is generated from identical deterministic block coordinates and world seed in both **Marrow (`pack.clot` + `mods/mekanism`)** and **upstream Java NeoForge Mekanism** (`10.7.15+` on `1.21.1` / `10.8.0` on `26.4`), captured headlessly via `marrow drive shot` / `marrow drive bench` and Java JFR/Spark:

| Scene ID & Identical World Topology | What Viewers See on `marrowmc.com` (Real-App Keyframes & Video) | Recorded Hardware Metrics (`tests/bench/receipts/mekanism_vs_java.json`) |
|---|---|---|
| **Scene A - `10k / 50k / 100k` Mixed Conduit Megagrid** (`UniversalCable` + `MechanicalPipe` + `PressurizedTube` + `LogisticalTransporter` spanning `64` chunks with scripted border chunk unload/reload every `100` ticks) | Wide-angle freecam (`optic`) flyover of glowing energy cables, pressurized chemical tubes, and routed transporter stacks with live `vitals` microsecond sparkline (`F6`). | Server tick `p50` / `p99` (`µs`), chunk-unload/reload spike (`µs`), heap allocations/tick (`0 B` in Marrow vs JVM MB/s), and process RSS (`MB`). |
| **Scene B - `100×` Ultimate `5×` Ore-Processing Plant** (`100` Ultimate 9-lane Factories = `900` active lanes + full Sulfuric Acid, HCl, Dissolution, Washer, and Crystallizer chemical backbone) | Cutaway glass factory floor running at full `5×` saturation, interactive `marrow.Ui` Factory lane inspector drawer, and real-time ingot/sec throughput counter. | Full-plant server tick `p50` / `p99` (`µs`), steady-state throughput (`ingots/s`), and S2C network bandwidth (`KB/s`). |
| **Scene C - Live `18×18×18` Sodium-Cooled Fission Reactor -> Boiler -> `17×18×17` Industrial Turbine** (with interactive Logic-Adapter SCRAM vs coolant-cut Meltdown comparator) | Translucent reactor glass showing glowing fuel rods, boiling superheated sodium, spinning 14-blade turbine rotor, and hairline before/after meltdown crater + Geiger HUD overlay. | Combined thermal + 3-multiblock server tick (`µs`), rendered client FPS (`1.7.10`, `1.21.1`, `26.1.2` at `2560×1440`), and `.clot` cold-boot `mmap` time (`µs`). |
| **Scene D - `64`-Block-Radius `DigitalMiner` Full-Depth Sweep** (`129×129×384 = 6,389,376` world blocks scanned and mined with stone replacement enabled) | Split-screen tick-time plot (`Ui.plot`) showing flat frame/tick pacing during scan initiation while ores stream into sorted `Bin` banks. | Scan-start `p99.9` worst-case server tick spike (`µs`), memory delta (`KB`), and blocks scanned per millisecond. |

> **Honest Receipt Policy (Hard Rule):** Zero benchmark numbers may be estimated, extrapolated, or back-of-the-envelope calculated. Until executed on real hardware (`RTX 5070 Ti` Windows `adais` and `Apple M4 Air` macOS `air`), every numeric cell in `tests/bench/receipts/mekanism_vs_java.json` MUST remain `null` with `"status": "pending"`.