# Wave 7 Mod Architecture & License Audit: LaserIO (`marrow/mods/laserio`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original status:** Wave 7 Spec - Pre-Flight Seed, `LIO-A` (core, `15` tests), `LIO-B` (beams/shapes/GUIs/defs, `8` tests, plus `import-assets laserio` receipt) complete; `LIO-C` (root lifecycle, C2S/S2C sync, live vanilla E2E, golden snapshots) pending.
> **Upstream Audited:** `Direwolf20-MC/LaserIO` (default branch `main`, pinned commit `4d278a6351a434d343fbf70d942baeeaf2607536`, `v1.9.11`, `2024-09-16`, Minecraft `1.21.1`; plus branch `26.1`, pinned commit `3ec81b9e2ee88ba779144fa45ea249b7d54aeb70`, `v1.10.2`, `2026-05-03`, Minecraft `26.1.2`)
> **Target Package:** `mods/laserio` (`Tier 5` in `cli/cmd_new_check.blood::package_tier`, `package.blood` `caps: []`, `marrow.blood` `mc: ["1.21.1", "26.1.2"]`)
> **Standalone Contract:** 100% standalone vanilla Minecraft (`1.21.1` and `26.1.2`). Zero Forge, NeoForge, Fabric, Quilt, or Mixin hooks.
> **Rewrite Policy:** 100% clean-room Blood implementation (`0` lines of Java copied) toward a 100% functionally complete equivalent of LaserIO, paired with verified MIT original sprites/models/recipes ingested through Marrow's pure-Blood CLI after enforcing the hard exclusions in Section 1.3.

---

## 1. Upstream Repository Pin, License & Byte-Exact Asset Audit

### 1.1 Upstream Pinned Commits & Tree Totals

Read-only inspection of `Direwolf20-MC/LaserIO` via the GitHub REST API establishes two exact upstream reference points:

| Upstream Branch | Pinned Commit SHA | Commit Date (UTC) | Upstream Version | Target MC | Total Tree Entries | Total Blobs | Total Bytes |
|---|---|---|---:|---|---:|---:|---:|
| **`main` (default)** | `4d278a6351a434d343fbf70d942baeeaf2607536` | `2024-09-16T22:46:42Z` | `1.9.11` | `1.21.1` | `627` | `519` | `1,997,484` |
| **`26.1`** | `3ec81b9e2ee88ba779144fa45ea249b7d54aeb70` | `2026-05-03T02:15:19Z` | `1.10.2` | `26.1.2` | `651` | `537` | `1,995,676` |

Key upstream delta between `main` (`1.9.11`) and `26.1` (`1.10.2`):
- Commit `ed125f9` (`2026-04-26`): Removed external `ItemHandler` block capability exposure on `LaserNode` so hoppers and external pipes can no longer suck configured cards out of nodes (`#250`, `#370`).
- Commit `157c122` (`2026-05-03`): Fixed `LaserConnector` placement facing orientation.
- Commit `3ec81b9` (`2026-05-03`): Skipped drawing connecting laser beams entirely when effective beam alpha is `0`.
- Commit `7de68f2` (`2026-04-20`): Commented out `CardChemical` on `26.1` only because upstream NeoForge Mekanism had not yet shipped for `26.1.2`. Marrow's Tier-0 `packages/game/resource` defines `ResourceKind.Chemical` natively with zero Java mod-loader coupling, so `mods/laserio` ships `CardChemical` unconditionally on **both** `1.21.1` and `26.1.2`.

### 1.2 License & Notice Files Audit

Recursive scan across every path in `main` (`519` blobs) and `26.1` (`537` blobs) for `(license|copying|notice|credits|patents|authors)` (case-insensitive) returned **exactly 2 files** at the repository root and **zero** nested license files in any subdirectory:

| Path | Bytes | SHA (`main` & `26.1`) | Exact Content Summary | Audit Verdict |
|---|---:|---|---|---|
| `LICENSE.txt` | `1,082` | `6983354739bc96efb785d489f4f802cfeaf83473` | Standard **MIT License**, `Copyright (c) 2022 Direwolf20-MC` (`neoforge.mods.toml` authors: `Direwolf20, ErrorMikey`). | **APPROVED (MIT).** Preserve full copyright and permission notice in `mods/laserio/THIRD_PARTY_NOTICES.md`, credit `Direwolf20` and `ErrorMikey`, and label `marrow/mods/laserio` clearly as an **unofficial Marrow port of LaserIO**. |
| `CREDITS.txt` | `3,317` | `a70c53d5a983db5381ebdb516460d6b31b0839e2` | Leftover Minecraft Forge MDK template text (`--LexManos`, `cpw`) containing a **non-transitive Minecraft Coder Pack (MCP) redistribution notice** from Forge 1.12. | **HARD EXCLUDE.** Boilerplate from Forge MDK; never copy or bundle into Marrow. |

### 1.3 Complete File-by-File & Byte-Exact Asset Inventory (`main` @ `4d278a6351a4`)

Every single blob (`519` blobs, `1,997,484 B`) in `Direwolf20-MC/LaserIO` at `4d278a6351a434d343fbf70d942baeeaf2607536` is accounted for below:

| Category & Path Pattern | Files | Bytes | Upstream Role / Provenance | Marrow Audit Verdict |
|---|---:|---:|---|---|
| **Java source** (`src/main/java/**/*.java`) | `170` | `918,996` | NeoForge `BlockEntity`, `AbstractContainerMenu`, `RenderType`, JEI, and Mekanism Java glue. | **HARD EXCLUDE (`0` lines copied).** 100% clean-room Blood rewrite in `mods/laserio`. |
| **Approved MIT sprites** (`textures/{block,item,misc,gui/buttons}/*.png`, excl. legacy/avatar below) | `65` | `212,767` | `3` block PNGs (`laser_node.png`, `laser_connector.png`, `laser_connector_advanced.png` = `3,425 B`), `17` item PNGs (`55,125 B`), `5` `cardlayers/*.png` (`885 B`), `3` `misc/laser*.png` (`31,957 B`), `37` `gui/buttons/*.png` (`121,375 B`). | **APPROVED (MIT).** Pack into `.clot` `SECT_TEX_ATLAS` with `Direwolf20` and `ErrorMikey` attribution. |
| **GUI container background sheets** (`textures/gui/{basicfilter,cardholder,cardholder_node,energycard,filtercount,filtertag,itemcard,laser_node,laser_node_settings,redstonecard}.png`) | `10` | `10,506` | `176x166` / `176x181` / `200x254` container backgrounds spliced from Mojang's vanilla `container/generic_54.png` `#C6C6C6` frame and `18x18` slot grid. | **HARD EXCLUDE (Mojang-derived container chrome).** Replaced 100% by `kits/vanilla` procedural 9-slice stone (`#C6C6C6`) and dark-slate (`#2D2F33`) panels (`0` external texture bytes). |
| **Patchouli guidebook screenshots** (`textures/book/entries/*.png`) | `17` | `519,916` | In-game Minecraft screenshots (`basics*.png`, `laser_node*.png`, `laser_connector*.png`, `settings1.png`, etc.) capturing Mojang vanilla terrain, chests, furnaces, and font glyphs. | **HARD EXCLUDE (Mojang-derived composite screenshots + third-party Patchouli assets).** |
| **Legacy backup & avatar PNGs** (`dire.png`, `laser_node_orig.png`, `allowlistfalse_old.png`, `allowlisttrueold.png`) | `4` | `8,990` | Unused author avatar (`dire.png`, `289 B`) and superseded draft textures (`8,701 B`). | **HARD EXCLUDE.** Dead/personal assets not referenced by active models or UI. |
| **Animation & pack `.mcmeta`** (`textures/block/laser_node.png.mcmeta` [`160 B`], `pack.mcmeta` [`96 B`]) | `2` | `256` | Frame-strip animation timing for `laser_node.png` (`160 B`); NeoForge resource-pack descriptor (`96 B`). | **APPROVE** `laser_node.png.mcmeta` (`160 B`); **EXCLUDE** `pack.mcmeta` (`96 B`). |
| **Block models** (`assets/laserio/models/block/{laser_node,laser_connector,laser_connector_advanced}.json`) | `3` | `68,800` | `25`-element `laser_node.json` (`27,018 B`), `laser_connector.json` (`20,882 B`), `laser_connector_advanced.json` (`20,900 B`). | **APPROVED (MIT).** Bake offline via `packages/engine/mesh` into `MMSH` / `SECT_MODELS_PACK`. |
| **Item models** (`assets/{generated,main}/.../models/item/*.json`) | `33` | `5,480` | `15` generated single-layer item JSONs + `18` layered mode-override card item JSONs (`insert`/`extract`/`stock`/`sensor` + `channel` tint). | **APPROVED (MIT).** Compile offline into `SECT_MODELS_PACK` item icon descriptors. |
| **Blockstates** (`assets/laserio/blockstates/{laser_node,laser_connector,laser_connector_advanced}.json`) | `3` | `1,539` | `laser_node` single variant (`81 B`) + `6`-facing rotations for standard (`702 B`) and advanced (`756 B`) connectors. | **APPROVED (MIT).** Compile offline into `SECT_MODELS_PACK`. |
| **Particle JSON stubs** (`assets/laserio/particles/{item,fluid,chemical}flowparticle.json`) | `3` | `9` | Empty `{}` (`3 B` each) NeoForge particle registration stubs. | **HARD EXCLUDE.** Transit flow particles use `packages/engine/particle` + `ItemIconAtlas` directly. |
| **Sounds** (`*.ogg` and `sounds.json`) | `0` | `0` | Upstream ships zero `.ogg` audio files and zero `sounds.json` files (uses vanilla UI button click). | **NONE PRESENT (`0` files, `0 B`).** Zero audio license risk. |
| **Shaders** (`assets/**/shaders/**`) | `0` | `0` | Upstream ships zero custom GLSL shaders (uses fixed Blaze3D `POSITION_COLOR_TEX_LIGHTMAP`). | **NONE PRESENT (`0` files, `0 B`).** Marrow renders beams via `packages/engine/gpu` `#version 330 core` `BeamSegment`. |
| **English localization** (`src/generated/resources/assets/laserio/lang/en_us.json`) | `1` | `4,281` | `95` canonical English UI, item, block, and tooltip strings authored by `Direwolf20-MC` (verified against the `4,281 B` file and `SECT_LOCALIZATION` receipt: `95` entries, `5,625 B`). | **APPROVED (MIT).** Compile into `SECT_LOCALIZATION` (`en_us`). |
| **Community translations** (`assets/laserio/lang/{pt_br,zh_cn}.json`) | `2` | `6,841` | Community PR localizations (`pt_br.json` `3,645 B`, `zh_cn.json` `3,196 B`) without explicit contributor CLAs. | **HARD EXCLUDE** (unverified third-party contributor chain). |
| **Core crafting & reset recipes** (`data/laserio/recipe/*.json` excl. `my_book_recipe_shapeless.json`) | `30` | `9,921` | `20` shaped/shapeless/smelting recipes + `10` `*_nbtclear` reset recipes (`CardChemical` gated on Mekanism upstream, always enabled in Marrow). | **APPROVED (MIT).** Compile into `SECT_RECIPE_GRAPH` (translating `c:` NeoForge tags to vanilla items/tags). |
| **Patchouli book recipe** (`data/laserio/recipe/my_book_recipe_shapeless.json`) | `1` | `392` | Crafts `patchouli:guide_book` from `LogicChip` + `minecraft:book`. | **HARD EXCLUDE** (third-party `vazkii.patchouli` item output). |
| **Recipe unlock advancements** (`data/laserio/advancement/recipes/misc/*.json`) | `30` | `17,491` | NeoForge datagen recipe-book unlock triggers (including `neoforge:mod_loaded` conditions). | **HARD EXCLUDE.** Derive clean vanilla recipe-unlock triggers directly from `SECT_RECIPE_GRAPH`. |
| **Block loot tables** (`data/laserio/loot_table/blocks/*.json`) | `3` | `1,190` | Standard self-drop tables for `laser_node`, `laser_connector`, and `laser_connector_advanced`. | **APPROVED (MIT).** Compile into `packages/game/content/loot.blood`. |
| **Tags** (`data/{laserio,minecraft,c}/tags/**/*.json`) | `4` | `367` | `laserio:filters` (`154 B`) & `minecraft:mineable/pickaxe` (`117 B`); plus `2` NeoForge `c:wrenches`/`c:tools/wrench` (`96 B`). | **APPROVE** `laserio:filters` & `mineable/pickaxe` (`271 B`); **EXCLUDE** `data/c/**` (`96 B`). |
| **Patchouli guidebook JSONs** (`{assets,data}/laserio/patchouli_books/laseriobook/**`) | `110` | `117,350` | `1` `book.json` + `109` category/entry JSONs across `en_us`, `pt_br`, and `zh_cn` for `vazkii.patchouli`. | **HARD EXCLUDE** (third-party Patchouli format + unverified `pt_br`/`zh_cn` translations). |
| **Dead backups & NeoGradle `.cache`** (`textures/block/*.old*` [`4` files, `7,193 B`], `.cache/*` [`7` files, `7,821 B`]) | `11` | `15,014` | Obsolete texture drafts and NeoGradle datagen SHA-1 cache manifests. | **HARD EXCLUDE.** |
| **Root metadata, Gradle & NeoForge TOML** (`LICENSE.txt`, `CREDITS.txt`, `gradle-wrapper.jar`, `build.gradle`, `neoforge.mods.toml`, `.github/**`, etc.) | `17` | `77,378` | Build scripts, binary `gradle-wrapper.jar` (`43,462 B`), `CREDITS.txt` (`3,317 B`), `neoforge.mods.toml` (`1,294 B`). | **APPROVE ONLY** `LICENSE.txt` text inside `THIRD_PARTY_NOTICES.md`; **HARD EXCLUDE** all `16` other files (`76,296 B`). |
| **TOTAL (`main` @ `4d278a6351a4`)** | **`519`** | **`1,997,484`** | **Approved MIT assets: `138` files (`304,414 B`)** \| **Excluded files: `381` files (`1,693,070 B`)** | **100% byte-verified.** |

---

## 2. Complete 100% Functional Feature Inventory

### 2.1 Blocks (`3` Registered Blocks)

| Registry ID | Display Name | Block Properties & State | Exact Sub-Box Geometry & World Behavior |
|---|---|---|---|
| `laserio:laser_node` | **Laser Node** | `strength: 2.0`, metal sound, pickaxe-mineable, `RENDER_CUTOUT`, `BLK_SUB_BOX_SHAPE \| BLK_WATERLOGGABLE \| BLK_EMITS_REDSTONE \| BLK_TICKLESS`, non-occluding (`propagates_skylight = true`, `shade_brightness = 1.0`). | Central `10x10x10`-pixel cage (`[3, 3, 3]..[13, 13, 13]` across `25` model cuboids + animated `laser_node.png` core tinted by network `laser_color`) plus **6 dynamic face connector arms** (`tag = 1..6`, `[5, 0, 5]..[11, 3, 11]` rotated to each face holding `>= 1` card or adjacent inventory). Holds **6 independent face inventories**, each with **`9` card slots (`0..8`) + `1` `OverclockerNode` slot (`9`, max count `8`) = `60` slots/node**. Right-clicking a face with a `BaseCard` quick-inserts it into that face's first empty card slot (`0..8`); right-clicking with any non-wrench hand opens `LaserNodeScreen` on `hit.face` (or `hit.face.opposite()` while sneaking!). Breaking drops the block plus all installed cards (preserving embedded filters/overclockers) and node overclockers, and cleanly severs all laser links. |
| `laserio:laser_connector` | **Laser Connector** | `strength: 2.0`, metal sound, pickaxe-mineable, `RENDER_CUTOUT`, `STATE_FACING` (`6` directions, placed as `clicked_face.opposite()`), `BLK_SUB_BOX_SHAPE \| BLK_WATERLOGGABLE \| BLK_TICKLESS`. | `15`-cuboid directional pedestal + stem + emitter frame + focal `[7.5, 7.5, 7.5]..[8.5, 8.5, 8.5]` crystal (including mounting lip extending `2` pixels `[-2..0]` onto the attached surface). Acts as a low-cost optical relay hub linking any number of `LaserNode`, `LaserConnector`, and `LaserConnectorAdv` blocks within Euclidean distance `< 8.0` blocks (`dist_sq < 64`) in the same dimension. Right-clicking without a wrench opens `ConnectorScreen`. |
| `laserio:laser_connector_advanced` | **Advanced Laser Connector** | Same physical properties, `STATE_FACING`, and `15`-cuboid `VoxelShape` as `LaserConnector`, textured with gold/diamond/ender trim (`laser_connector_advanced.png`). | Connects locally (`< 8.0` blocks, same dimension) to any LaserIO block **and** maintains an exclusive **1-to-1 quantum link** (`partner_dim: u32`, `partner_pos: u64`) with one other `LaserConnectorAdv` at **unlimited distance across any dimension**. Pairing an already-paired connector automatically unlinks both old partners and recomputes network components on all affected subgraphs. Does **not** force-load chunks; endpoints in unloaded chunks sleep cleanly via `GridManager`'s `chunk_awake` mask. Right-clicking without a wrench opens `ConnectorScreen` with partner coordinates and an `Unlink` action. |

### 2.2 Items (`17` Registered Items) & Crafting / Reset Recipes (`30` Recipes)

| Registry ID | Display Name | Max Stack | Exact Mechanics & Recipe (`SECT_RECIPE_GRAPH`) |
|---|---|---:|---|
| `laserio:logic_chip_raw` | **Raw Logic Chip** | `64` | Intermediate wafer. **Shaped (`x4`):** `R G R / C Q C / R G R` (`R` = redstone dust, `G` = gold nugget, `C` = clay ball, `Q` = quartz block). |
| `laserio:logic_chip` | **Logic Chip** | `64` | Core circuit base. **Furnace smelting (`x1`):** `LogicChipRaw` -> `LogicChip` (`100` ticks, `1.0` XP). |
| `laserio:laser_wrench` | **Laser Wrench** | `1` | Raycasts up to `10.0` blocks (`Fluid.NONE`). **`Shift + Right-Click` Laser block:** binds `bound_dim` + `bound_pos` (or clears binding if clicking the already-bound block or sneaking into air). **`Right-Click` Laser block:** if both bound source and clicked target are `LaserConnectorAdv`, toggles their 1-to-1 cross-dimension quantum link; otherwise validates `same_dim && dist_sq(src, dst) < 64` (showing `"Connection exceeds maximum range of 8"` action-bar alert on failure) and toggles their undirected laser edge. Propagates non-default network `laser_color` on link. **Shaped (`x1`):** `I _ I / _ B _ / _ I _` (`I` = iron ingot, `B` = `LogicChip`). |
| `laserio:card_holder` | **Card Holder** | `1` | Portable `15`-slot (`5x3`) bundle storing up to **`64` identical items per slot** of any `BaseCard`, `BaseFilter`, `OverclockerCard`, or `OverclockerNode` (only unconfigured empty filters auto-merge during active pickup). **`Right-Click`:** opens `CardHolderScreen` (and supports bundle-style right-click deposit in inventory `#279`). **`Shift + Right-Click`:** toggles active vacuum mode (`active = !active`, enchanted foil glint when active) pulling qualifying items from the player's inventory into existing/empty holder slots without spinning when full (`#318`). Automatically docks as a `5x3` left drawer whenever the player opens `LaserNodeScreen` or **any** `CardScreen` (including `CardEnergy`!). **Shaped (`x1`):** `I _ I / C B C / I _ I` (`I` = iron ingot, `C` = chest, `B` = `LogicChip`). |
| `laserio:card_cloner` | **Card Cloner** | `1` | **`Left-Click` a card slot inside `LaserNodeScreen`:** snapshots the card's `CardKind`, full `48 B` `CardConfig`, installed `FilterData`, and `overclocker_count` (`Shift` tooltip displays mode, channel, sneaky face, filter type, and overclocker count without crashing on `CardEnergy` `#220`). **`Right-Click` a card of matching `CardKind` in `LaserNodeScreen`:** overwrites its settings (and swaps matching filter/overclockers from player inventory or docked `CardHolder` if needed, never duplicating items). **`Shift + Left-Click` / `Shift + Right-Click` a `LaserNode` block in world (`#315`, `#316`):** copies/pastes full 6-face configuration templates when required cards/upgrades are available in player inventory/`CardHolder`. **Shaped (`x1`):** `I _ I / P B P / I _ I` (`I` = iron ingot, `P` = paper, `B` = `LogicChip`). |
| `laserio:overclocker_card` | **Card Overclocker** | `64` | Installs in slot `1` of `CardItem`, `CardFluid`, or `CardChemical` (max **`4`** per card). Reduces minimum `tick_speed` via `max(20 - 5 * count, 1)` (`20, 15, 10, 5, 1` ticks) and raises maximum `extract_amt`. **Shaped (`x1`):** `_ G _ / R P R / G G G` (`G` = gold ingot, `R` = redstone dust, `P` = `LogicChip`). |
| `laserio:overclocker_node` | **Node Overclocker** | `64` | Installs in slot `9` of each `LaserNode` face (max **`8`** per face). Raises active Extractor/Stocker/Sensor cards serviced per face per tick from `1` (`0` installed) to `1 + count` (`9` at `8` installed). `Insert` cards never consume node overclocker budget. **Shaped (`x1`):** `_ D _ / R P R / D D D` (`D` = diamond, `R` = redstone dust, `P` = `LogicChip`). |
| `laserio:card_item` | **Item Card** | `1` | Routes `ResourceKind.Item`. Holds `1` Filter slot (`0`) + `1` `OverclockerCard` slot (`1`, max `4`). Default `extract_amt = 1`, `tick_speed = 20`; max `extract_amt = max(oc * 16, 8)` (`8, 16, 32, 48, 64` items). **Shaped (`x1`):** `R L R / Q P Q / G G G` (`R` = redstone, `L` = lapis lazuli, `Q` = nether quartz, `P` = `LogicChip`, `G` = gold nugget) + shapeless `card_item_nbtclear` reset recipe. |
| `laserio:card_fluid` | **Fluid Card** | `1` | Routes `ResourceKind.Fluid` (`1 mB = 81` Marrow fluid units; `1 Bucket = 1,000 mB = 81,000` units). Holds `1` Filter slot + `1` `OverclockerCard` slot (max `4`). Default `extract_amt = 5,000 mB`, `tick_speed = 20`; max `extract_amt = max(oc * 10,000, 5,000)` (`5,000 / 10,000 / 20,000 / 30,000 / 40,000 mB`). **Shaped (`x1`):** `R B R / Q P Q / G G G` (`B` = bucket) + shapeless `card_fluid_nbtclear` reset recipe. |
| `laserio:card_energy` | **Energy Card** | `1` | Routes `ResourceKind.Energy` (`FE`). **Tierless** (`0` overclocker slots, `0` filter slots): operates down to `1` tick and up to `1,000,000 FE/tick` out of the box (configurable via `bcfg` `max_fe_tick`). Supports `Insert Limit %` (`0..100`, default `100`) and `Extract Limit %` (`0..100`, default `0`), plus direct push-through receiving when an adjacent generator pushes FE into a node face containing an enabled `Extract` `CardEnergy`. **Shaped (`x1`):** `R B R / Q P Q / G G G` (`B` = redstone block) + shapeless `card_energy_nbtclear` reset recipe. |
| `laserio:card_redstone` | **Redstone Card** | `1` | Transmits 4-bit redstone strength (`0..15`) over the network's 16-channel `RedstoneNet`. `0` sub-slots. Modes: `Input` (`0`) and `Output` (`1`). **Shaped (`x1`):** `R R R / Q P Q / G G G` + shapeless `card_redstone_nbtclear` reset recipe. |
| `laserio:card_chemical` | **Chemical Card** | `1` | Routes `ResourceKind.Chemical` (gases, infuses, pigments, slurries across Marrow mods such as `mods/mekanism`). Holds `1` Filter slot + `1` `OverclockerCard` slot (max `4`). Default `extract_amt = 15,000 mB`, `tick_speed = 20`; max `extract_amt = max(oc * 60,000, 15,000)` (`15,000 / 60,000 / 120,000 / 180,000 / 240,000 mB`). **Shaped (`x1`):** `R C R / Q P Q / G G G` (`C` = `mekanism:basic_control_circuit` when loaded, or vanilla `minecraft:Comparator` standalone recipe so every item is craftable in pure vanilla + LaserIO!) + shapeless `card_chemical_nbtclear` reset recipe. |
| `laserio:filter_basic` | **Basic Filter** | `64` | `15` (`5x3`) ghost resource slots (dragging a bucket/tank/chemical canister resolves its contained fluid/chemical key or item key cleanly), `Allow` / `Deny` toggle, `Match Data` / `Ignore Data` toggle. **Shaped (`x4`):** `I G I / G P G / I G I` (`I` = iron bars, `G` = glass pane, `P` = `LogicChip`) + shapeless reset. |
| `laserio:filter_count` | **Counting Filter** | `64` | `15` (`5x3`) ghost resource slots, each storing an independent signed `i64` target count (`1..I64_MAX` items or **`1 mB..I64_MAX mB`** fluids/chemicals, fixing `< 1,000 mB` sub-bucket counts!), forced `Allow` list, `Match Data` / `Ignore Data` toggle. Used by `Insert` (caps destination inventory to `target`), `Stock` (pulls up to `target`, and with `Regulate` pushes excess above `target`), and `Sensor` (`current >= target`, or `current == target` when `Exact` is active). **Shapeless (`x1`):** `FilterBasic + Observer` + shapeless reset. |
| `laserio:filter_tag` | **Tag Filter** | `64` | `1` ghost inspect slot (populates all item, block `#369`, fluid, and chemical tags on the placed stack into a selectable list) + manual tag text entry (`namespace:path` or `#namespace:path`), `+` add, `-` remove, `Clear` all, pagination (`11` rows/page), and `Allow` / `Deny` toggle. **Shapeless (`x1`):** `FilterBasic + Paper` + shapeless reset. |
| `laserio:filter_mod` | **Mod Filter** | `64` | `15` (`5x3`) ghost slots matching by interned namespace `mod_id: u16` (e.g., placing any `minecraft:*` or `mekanism:*` item/fluid matches every resource from that namespace), `Allow` / `Deny` toggle. **Shapeless (`x1`):** `FilterBasic + Book` + shapeless reset. |
| `laserio:filter_nbt` | **Data Filter** | `64` | `1` ghost inspect slot enumerating all canonical `packages/game/component` (`ComponentInternTable` / `"MCP1"`) component keys and formatted `key=value` predicates on the placed stack + manual key or `key=value` predicate input (`#359`, `#366`), `+`/`-`/`Clear`, pagination (`11` rows/page), and `Allow` / `Deny` toggle. **Shapeless (`x1`):** `FilterBasic + White Wool` + shapeless reset. |

**`*_nbtclear` Crafting Remainder Rule:** Crafting any configured `BaseCard` alone in a crafting grid resets its `CardConfig` to defaults **and** returns any embedded `BaseFilter` (slot `0`) and `OverclockerCard` stack (slot `1`) in the crafting grid remainder slots so upgrades are never destroyed.

### 2.3 Complete Card Modes & Parameter Matrix

#### A. Resource Cards (`CardItem`, `CardFluid`, `CardEnergy`, `CardChemical`)

| Mode (`u8`) | Name | Active Semantics | Active Parameters |
|---:|---|---|---|
| `0` | **`Insert`** | Passive network sink on `channel` (`0..15`). Sorted per channel by descending `priority` (`i16`), breaking ties by ascending squared Euclidean distance (`dist_sq`; cross-dimension links sort after local links in deterministic `NodeId` order). | `channel`, `priority`, `sneaky`, `redstone_mode`, `redstone_channel`, `filter` (`FilterCount` caps max stocked in target inventory; none on `CardEnergy`), `insert_limit_pct` (`CardEnergy` only, default `100%`). |
| `1` | **`Extract`** | Active pull source executed every `tick_speed` ticks (subject to face `OverclockerNode` budget `1 + oc_node`). Pulls up to `extract_amt` matching `filter` (and above `extract_limit_pct` on `CardEnergy`) from target face (`sneaky` or adjacent) and routes to enabled `Insert` endpoints on `channel` (excluding identical `(target_dim, target_pos, effective_face)` self-loops). | `channel`, `extract_amt`, `tick_speed`, `round_robin` (`False`=`0`, `True`=`1`, `Enforced`=`2`), `exact`, `sneaky`, `redstone_mode`, `redstone_channel`, `filter`, `overclocker_card` (`0..4`), `extract_limit_pct` (`CardEnergy` only, default `0%`). |
| `2` | **`Stock`** | Active pull-to-target controller on `channel`. Requires an Allow-list filter on Item/Fluid/Chemical (`FilterCount` targets exact count; `FilterBasic`/`FilterTag`/`FilterMod`/`FilterNBT` fill available space; `CardEnergy` targets `insert_limit_pct` of max capacity). Pulls missing deficit (`min(deficit, extract_amt)`) from network `Insert` cards' attached inventories! When **`Regulate`** is enabled with `FilterCount` (or `CardEnergy`), any surplus **above** the target is extracted and pushed out to other network `Insert` endpoints on `channel`. | `channel`, `extract_amt`, `tick_speed`, `exact` (transfers only when `min(deficit, extract_amt)` is available in full), `regulate`, `sneaky`, `redstone_mode`, `redstone_channel`, `filter`, `overclocker_card` (`0..4`), `insert_limit_pct` (`CardEnergy` only). |
| `3` | **`Sensor`** | Non-transferring inspector executed every `tick_speed` ticks. Evaluates `filter` against the adjacent inventory/tank/chemical vessel (or `insert_limit_pct` on `CardEnergy`; when **no** filter is installed on Item/Fluid/Chemical, senses non-empty inventory `#363` when `SensorEmptyMode` toggle is enabled, defaulting to `false` for exact upstream parity). Drives `15` (match) or `0` (no match) onto `redstone_channel`. | `redstone_channel` (`0..15`), `tick_speed`, `exact` (`FilterCount` / `CardEnergy`: `had == target` vs `had >= target`), `and_mode` (`OR`=`false`: any filter entry matches; `AND`=`true`: every non-empty filter slot/tag matches), `sneaky`, `filter`, `insert_limit_pct` (`CardEnergy`). Always enabled regardless of `redstone_mode`. |

#### B. `CardRedstone` Modes & Parameters

| Parameter | Range & Default | Exact Semantics |
|---|---|---|
| `mode` | `0 = Input`, `1 = Output` (default `0`) | `Input` reads world redstone on target face (`sneaky` override supported `#346`) and drives `redstone_channel`; `Output` emits `redstone_channel` onto the adjacent block. |
| `redstone_channel` | `0..15` (default `0`) | Selects one of the 16 network-wide redstone channels (`max` aggregation across all active `Input` and `Sensor` drivers in the connected component). |
| `strong` | `false = Weak`, `true = Strong` (default `false`, `Output` mode) | `Weak` sets `getSignal` only; `Strong` sets both `getSignal` and `getDirectSignal` so solid blocks conduct power to adjacent dust/repeaters/lamps. |
| `threshold` | `0..15` (default `0`, `Input` mode) | Minimum input signal required to transmit (`signal < threshold` transmits `0`; `signal >= threshold` transmits `signal`). Default `0` reproduces vanilla LaserIO pass-through identically. |
| `comparator_read` | `bool` (default `false`, `Input` mode) | When `true`, reads vanilla container comparator analog fill level (`0..15`) directly from the target inventory/tank instead of block redstone power. |
| `output_logic` | `0 = Normal`, `1 = Complement (15 - s)`, `2 = Invert (s == 0 ? 15 : 0)` (default `0`, `Output` mode) | Zero-TPS inline signal transform (`#301`, `#326`); default `0` (`Normal`) emits raw channel strength `s`. |

### 2.4 Laser Beam Visuals, Colors, Sub-Box Hitboxes & Item Tints

1. **16 Canonical Channel Colors (`CHANNEL_RGB[16]`, exact upstream RGB):**
   - `0` White `(255, 255, 255)`, `1` Orange `(249, 128, 29)`, `2` Magenta `(198, 79, 189)`, `3` Light Blue `(58, 179, 218)`, `4` Yellow `(255, 216, 61)`, `5` Lime `(128, 199, 31)`, `6` Pink `(243, 140, 170)`, `7` Gray `(71, 79, 82)`, `8` Light Gray `(156, 157, 151)`, `9` Cyan `(22, 156, 157)`, `10` Purple `(137, 50, 183)`, `11` Blue `(60, 68, 169)`, `12` Brown `(130, 84, 50)`, `13` Green `(93, 124, 21)`, `14` Red `(176, 46, 38)`, `15` Black `(29, 28, 33)`.
2. **Network Connecting Beams (`Node <-> Node`, `Node <-> Connector`, `Connector <-> Connector`):**
   - Default color: **`RGBA = (255, 0, 0, 84)`** (`1.0f, 0.0f, 0.0f, 0.33f`), `wrench_alpha = 0`.
   - Custom per-network color: `R, G, B, A` (`0..255` each) + `wrench_alpha` (`0..255`), automatically synchronized across every node and connector in the connected component.
   - When the local player holds `LaserWrench` in mainhand or offhand, effective alpha is `min(alpha + wrench_alpha, 255)`; otherwise `alpha`. When effective `alpha == 0`, zero `BeamSegment`s are emitted (`3ec81b9`).
   - Geometry: single camera-facing `BeamSegment` (`width = 0.05` world units = `2 * 0.025` half-thickness) from `(x0 + 0.5, y0 + 0.5, z0 + 0.5)` to `(x1 + 0.5, y1 + 0.5, z1 + 0.5)`, emitted **exactly once** per undirected link (`src_id < dst_id`), with UV scroll `v = world_time * 0.04`.
3. **`LaserConnectorAdv` Cross-Dimension Beam & Pulsing Quantum Cube:**
   - When paired (`has_partner == true`), emits a short `0.25`-block `BeamSegment` (`width = 0.05`) from `(0.5, 0.5, 0.5)` to `(0.5, 0.5, 0.5) + 0.25 * normal(facing.opposite)` in the network's `laser_color`, terminating in a **pulsing 80-tick quantum cube** (`MeshInstance` oscillating symmetrically between `1/16` block `[0.46875..0.53125]` and `2/16` block `[0.4375..0.5625]` over `t = (world_time % 80 + partial_tick) / 80`, rendered with fullbright HDR portal tint).
   - Looking at a paired `LaserConnectorAdv` within `10` blocks while holding `LaserWrench` renders a crisp sharp-cornered HUD plate (`kits/vanilla`) below the crosshair showing `<dimension_path>: [x, y, z]`, plus a translucent green selection box (`scale = 0.625` on `LaserNode`, `scale = 0.375` on `LaserConnector`/`LaserConnectorAdv`) around the wrench's bound source block.
4. **Per-Card Face Sub-Beams (`3x3` Grid, up to `9` per Face / `54` per Node):**
   - Anchor grid on canonical North face: `{0.65, 0.50, 0.35} x {0.65, 0.50, 0.35}` at `0.3125` (`0.5 - 0.1875`) rotated to each face (`DOWN..EAST`), terminating smoothly against the adjacent block's actual `VoxelShape` face plane (`cauldrons`, `chests`, `slabs`, `conduits`, or full cubes).
   - Each active card emits **two** concentric `BeamSegment`s:
     - **Outer type beam (`width = 0.035` = `2 * 0.0175`, `alpha = 255`):** Green `(0, 255, 0)` for `CardItem`, Blue `(0, 0, 255)` for `CardFluid`, Yellow `(255, 255, 0)` for `CardEnergy`, Red `(255, 0, 0)` for `CardRedstone`, Magenta `(255, 0, 255)` for `CardChemical`. Dimmed to `25%` (`rgb >> 2`) when disabled by redstone.
     - **Inner channel core (`width = 0.025` = `2 * 0.0125`, `alpha = 255`):** `CHANNEL_RGB[redstone_channel]` for `CardRedstone` and `Sensor` mode cards; `CHANNEL_RGB[channel]` for `Insert`, `Extract`, and `Stock` cards.
   - UV scroll direction points **into** the node on `Extract` (and `CardRedstone` `Input`) and **out of** the node toward the target block on `Insert`, `Stock`, `Sensor`, and `CardRedstone` `Output`. When `show_particles == true`, active transfers emit lightweight GPU-instanced transit micro-sprites (`ItemIconAtlas` tile or fluid/chemical tint) along the `3x3` ray without server packet spam.
5. **Item & Block Tints:**
   - All 5 card items layer `card_<type>.png` (layer `0`) + `cardlayers/<mode>.png` (layer `1`) + `cardlayers/channel.png` tinted by `CHANNEL_RGB` (layer `2`).
   - `LaserNode` core faces (`tintindex = 1`) tint dynamically to the node's `laser_color` (default opaque red `(255, 0, 0)` in item icons).

### 2.5 All 5 Minecraft-Native GUI Screen Families (`kits/vanilla`, Zero Web Components)

Every screen snaps strictly to Minecraft's integer `gui_scale` pixel grid (`GL_NEAREST`, `radius_px = 0`), using `kits/vanilla` stepped-notch 9-slice `#C6C6C6` light stone or `#2D2F33` dark slate panels, recessed `#373737`/`#FFFFFF` wells, physical beveled buttons, notched sliders, physically fused tabs, and hard `1px` pixel-shadow text:

1. **`LaserNodeScreen` (`176x181` main panel + optional `-96px` docked `5x3` `CardHolder` drawer):**
   - **6 Physically Fused Top Face Tabs (`Up`, `Down`, `North`, `South`, `West`, `East`):** Using `kit_vanilla.mc_tab`, displaying face label + `16x16` icon of the adjacent block attached to that face (`#278`) + small active-card dot indicator.
   - **Center `3x3` Card Well (`slots 0..8`, `62, 32`, `18x18` pitch) + Face `OverclockerNode` Slot (`slot 9`, `152, 78`, max `8`):** Left/right drag-and-drop cards; **Right-Clicking** any occupied card slot opens that card's `CardScreen` directly in-place (preserving `source_node_pos` and `source_face` for the `<--` back tab); clicking with `CardCloner` copies (left-click) or pastes (right-click).
   - **Right Action Column (`x = 153`):** Beveled `Settings` gear button (`16x16`, opens `LaserNodeSettingsScreen`) and `Show/Hide Particles` toggle button (`16x16`).
   - **Bottom Standard `9x3 + 9x1` Player Inventory (`kit_vanilla.mc_player_inventory` at `8, 99`).**
2. **`LaserNodeSettingsScreen` & `ConnectorScreen` (`176x181` panel):**
   - Opened via the `Settings` button on `LaserNodeScreen`, **or** by right-clicking any `LaserConnector` or `LaserConnectorAdv` with a non-wrench hand!
   - **5 Notched Minecraft Integer Sliders (`0..255`):** `Red`, `Green`, `Blue`, `Alpha`, and `Wrench Alpha`, paired with a crisp `#RRGGBBAA` hex input box (`#355`), a live recessed preview well showing normal vs wrench-held beam appearance, `Apply` and `Default` (`255, 0, 0, 84`, `wrench_alpha = 0`) beveled buttons, and `<--` return tab (when opened from a Node face).
   - **Connector Status Footer (`LaserConnector` / `LaserConnectorAdv` only):** Shows local link count (`N` links within `8` blocks) and, on `LaserConnectorAdv`, displays paired `<dimension>: [x, y, z]` status (or `Unlinked`) plus a physical `[Unlink Partner]` beveled button.
3. **`CardScreen` (`CardItem`, `CardFluid`, `CardChemical`, `CardEnergy`, `CardRedstone`; `176x181` + docked `5x3` `CardHolder` drawer on ALL 5 cards):**
   - **Top Control Row:** `<--` Node return tab (when editing inside a node), `Mode` cycle button (`Insert`/`Extract`/`Stock`/`Sensor`, or `Input`/`Output` on `CardRedstone`), `Sneaky` face cycle button (`Default`, `Down`, `Up`, `North`, `South`, `West`, `East` - enabled on all 5 cards), `Filter` slot (`80, 5` on Item/Fluid/Chemical; right-clicking an inserted filter opens its `FilterScreen` in-place!), `Redstone Mode` (`Ignored`/`Low`/`High`), `Redstone Channel` (`0..15` dye swatch button, left-click `+1`, right-click `-1`), and `OverclockerCard` slot (`153, 5` on Item/Fluid/Chemical).
   - **Mode-Specific Second Row & Right Numeric Steppers:**
     - `Insert`: `Priority` stepper (`-4096..4096`), plus `Energy Limit (%)` (`0..100`) on `CardEnergy`.
     - `Extract`: `Round Robin` (`False`/`True`/`Enforced`), `Exact` toggle, `Transfer Amount` stepper, `Speed (Ticks)` stepper (`min..1200`), plus `Extract Limit (%)` (`0..100`) on `CardEnergy`.
     - `Stock`: `Regulate` toggle, `Exact` toggle, `Transfer Amount` stepper, `Speed (Ticks)` stepper, plus `Energy Limit (%)` (`0..100`) on `CardEnergy`.
     - `Sensor`: `And` / `Or` boolean logic toggle, `Exact` toggle (when `FilterCount` or `CardEnergy`), `Speed (Ticks)` stepper, plus `Energy Limit (%)` (`0..100`) on `CardEnergy`.
     - `CardRedstone`: `Input`/`Output` mode button, `Channel` (`0..15`), `Weak`/`Strong` toggle & `Logic` (`Normal`/`Complement`/`Invert`) in `Output` mode, and `Threshold` (`0..15`) & `Comparator Read` checkbox in `Input` mode.
   - **Inline `5x3` Filter Well (`44, 25`):** Appears automatically whenever a `FilterBasic`, `FilterCount`, or `FilterMod` is seated in the card's Filter slot, alongside inline `Allow`/`Deny` and `Match Data`/`Ignore Data` buttons! Every numeric stepper and `FilterCount` ghost slot supports identical modifier multipliers across **all** card types (`Click = +-1`, `Shift = +-10` [or `+-100 mB`], `Ctrl = +-64` [or `+-1,000 mB`], `Shift+Ctrl = +-640` [or `+-10,000 mB`], plus middle-click direct integer input `#357`).
   - **Bottom-Left `Channel` Swatch Button (`5, 65`, `0..15`, displays channel integer `#119` over dye color with contrasting `1px` drop shadow).**
4. **`FilterScreens` (`FilterBasicScreen`, `FilterCountScreen`, `FilterModScreen` at `176x166`; `FilterTagScreen` & `FilterNBTScreen` at `200x254`):**
   - `Basic` / `Count` / `Mod`: `<--` Card return tab (if opened from inside a card), `Allow`/`Deny` button (locked `Allow` on `FilterCount`), `Match Data`/`Ignore Data` button (on `Basic`/`Count`), and `5x3` ghost slot well (with crisp pixel-font count / `mB` badge + fine stepper overlay on `FilterCount`).
   - `Tag` / `Data (NBT)`: `Allow`/`Deny` button, `1` ghost inspect slot, single recessed `kit_vanilla.mc_list_well` (`11` borderless flat rows per page with rectangular selection highlight + chunky pixel `mc_scrollbar`), text input box, physical `[+]`, `[-]`, `[Clear]`, `[<]`, `[>]` beveled buttons, and standard `9x4` player inventory.
5. **`CardHolderScreen` (`176x166`):**
   - `5x3` recessed slot well (`44, 17`, up to `64` stack depth per slot), physical `[Auto-Pickup: ON/OFF]` beveled toggle button, and `9x4` player inventory (`8, 84`).

---

## 3. Top 12 Real Upstream LaserIO Bugs Killed From Day One

Every systemic crash, item dupe, lag spike, and rendering defect identified in `Direwolf20-MC/LaserIO`'s issue tracker is eliminated structurally by Marrow's SoA/CSR architecture:

| # | Upstream Issues | Upstream Root Cause in Java LaserIO | Marrow First-Principles Structural Fix |
|---:|---|---|---|
| **1** | **`#362`, `#368`** (Critical 9x `Stock` mode item duplication) | `findItemStackForStocker` runs `extractItem(..., simulate=true)` against each `InserterCardCache` independently. Putting 2 to 9 `Insert` cards on the same source chest simulates pulling the same item up to 9 times and inserts the summed phantom count. | `Stock` planner deduplicates candidate source `(target_dim, target_pos, slot)` handles before reservation and executes transfers exclusively via `Inventory.move_between` / `StorageLedger` atomic commit (`extracted_actual == inserted_actual`, property-tested for `sum_before == sum_after`). |
| **2** | **`#323`, `#314`, `#317`, `#232`** (`1,000+ ms` server hang when 0 inserters exist or scanning large storage controllers) | `sendItems` iterates every source inventory slot, allocates/hashes `new ItemStackKey(stack, isCompareNBT)`, and simulates extraction *before* checking if any `Insert` card exists on `channel`. | `ChannelRouter` checks `chan_ptr[ch] == chan_ptr[ch + 1]` in **`O(1)` (`1` array load, `0` slot reads)** before touching the source inventory, compares pre-interned 8-byte `ResourceKey`s as a single `u64`, and backs off idle extractors (`1 -> 2 -> 4 -> tick_speed` ticks, `#276`). |
| **3** | **`#372`, `#249`, `#339`, `#322`** (Dropped node links on world reopen, stalled cards, broken round-robin on chunk unload) | Transient Java `HashSet<GlobalPos>` BFS via `Level.getBlockEntity()` drops unloaded chunk branches, stalls extractors until GUI open, and loses `roundRobinMap` state. | Topology lives in `RegionStore` (`MSRG`) + `GridManager`'s `CsrGraph`. Chunk unload flips a 1-bit `chunk_awake` flag in `O(1)` without severing graph edges; `ChannelRouter.rr_cursor` persists across saves and skips sleeping endpoints fairly without losing rotation index. |
| **4** | **`#370`, `#250`** (AE2/Hoppers pumping items into or sucking cards out of `LaserNode`s) | `LaserIO.registerCapabilities` exposed `LaserNode`'s internal `NodeSideCache` card slots as a world `Capabilities.ItemHandler.BLOCK`. | Node cards live exclusively in private SoA `NodeCardPool` tables, never registered in Marrow's world `PortTable`. External blocks cannot see, insert into, or extract from card slots. |
| **5** | **`#336`, `#308`, `#356`, `#216`** (`FilterCount` cannot set `< 1,000 mB` fluids; breaks when destination > filter count; broken `Ctrl+Shift`) | `FilterCount` divided `mB / 1000` into `ItemStack.count`; values `< 1,000 mB` set `count = 0`, deleting the ghost stack! Unclamped `target - current` underflowed when `current > target`. | `FilterEntry` stores `key: ResourceKey` (`u64`) and `amount: i64` separately (`key != 0` keeps the ghost slot alive at `1 mB` or `0`), saturates `deficit = max(0i64, target - current)`, and shares one modifier-key handler across Item/Fluid/Chemical/Energy screens. |
| **6** | **`#359`, `#351`, `#338`, `#334`, `#266`** (`FilterNBT` checks key presence instead of value; mutates empty NBT tags on cold cache) | `BaseCardCache` checked `getComponentsPatch().entrySet()` key names only (`minecraft:enchantments` matched unenchanted patched items) and mutated live `ItemStack` tags. | `packages/game/component` (`ComponentInternTable`) stores immutable canonical sorted-key `"MCP1"` blobs (`meta_id: u32`, replacing retired `packages/game/resource/meta.blood`). `FilterNBT` evaluates via `"MCP1"` component lookup, supporting both exact key-path presence and `key=value` byte/integer/string predicate equality with zero stack mutation. |
| **7** | **`#312`, `#305`, `#217`, `#207`, `#345`** (Double/green/broken beams with shaders; per-BE CPU JOML matrix lag) | Custom Blaze3D `COLOR_DEPTH_WRITE` translucent `RenderType`s fight G-buffer shaders and allocate `Vector3f` objects per beam every frame on CPU. | Rendered in `HOOK_WORLD_RENDER_INSTANCED` via one instanced `#version 330 core` `BeamSegment` (`48 B`) draw call (`GL_DEPTH_TEST` ON against hardware depth, `glDepthMask(GL_FALSE)`, camera-billboarded in vertex shader, native `Bloodstream` HDR bloom compatibility). |
| **8** | **`#289`, `#265`, `#303`** (Middle-click / inventory sort on ghost filter slots deletes real player items) | Upstream implemented ghost slots by subclassing `SlotItemHandler` inside `AbstractContainerMenu`, tricking sort mods and `quickMoveStack` into voiding real stacks. | Ghost slots are pure UI widgets (`kit_vanilla.mc_slot` with `is_ghost = true`) emitting `C2sAction.SetGhostSlot { slot, key, amount }`. Real player inventory slots are never aliased or mutated by ghost clicks. |
| **9** | **`#333`, `#208`** (Redstone Input + Output on same block toggles endlessly or misses updates) | Immediate recursive neighbor updates inside `populateThisRedstoneNetwork` read stale self-emitted signal on adjacent faces. | Two-phase `RedstoneNet` tick per connected component: Phase A samples all `Input` + `Sensor` drivers (masking out self-emitted node faces on the same block); Phase B commits `chan_strength[16]` and fires neighbor updates once for changed output faces. |
| **10** | **`#240`, `#371`** (`java.awt.Color` crashes headless Linux JVMs; `blockColors` NPE on null `BlockAndTintGetter`) | Upstream imported `java.awt.Color` inside server-loaded `BaseLaserBE` and asserted `env != null` in `ClientSetup.blockColors`. | Zero Java code in `mods/laserio`; all colors are `@derive(Copy, Eq)` `u32` (`0xRRGGBBAA`) values in `caps: []` Blood structs. |
| **11** | **`#364`, `#209`, `#256`, `#204`** (Null adjacent BE crash, cutting paired `LaserConnectorAdv` crash, water washing away nodes) | Unchecked `getBlockEntity` assumptions, dangling `partnerGlobalPos` on abrupt removal, and non-waterloggable `BlockState` swept by flowing water. | `BLK_WATERLOGGABLE` set on all 3 blocks (never popped by water); world queries return `Option<PortHandle>`; `remove_node` atomically clears reciprocal `adv_partner` links in `O(1)` before freeing the dense slot. |
| **12** | **`#258`, `#220`, `#246`, `#269`, `#273`, `#354`, `#205`** (`CardCloner` / `CardHolder` broken on `CardEnergy`; `wrenchAlpha` reset; Redstone tooltip channel `0`) | Divergent container class hierarchy (`CardEnergyContainer` omitted `CardHolder` slots and shifted slot `0`/`1`), `ChangeColorPayload` dropped `wrenchAlpha`, tooltip read `channel` instead of `redstoneChannel`. | One unified `CardConfig` (`48 B`) struct, one unified `CardScreen` layout (always docking `CardHolder` when carried), atomic `(rgba, wrench_alpha)` C2S packet, and mode-aware channel tooltip formatter. |

---

## 4. First-Principles Blood Architecture (`mods/laserio`)

### 4.1 Strict Tier-5 Package DAG & Zero-Capability Manifests

`mods/laserio` obeys Section 0 of `site/docs/specs/MARROW_ARCHITECTURE.md` (no `let mut`, no `/* */` block comments, no `as` casts, no `@derive(Clone)`, explicit `pub`/`priv` on every top-level item and struct field, `.len()`, `unloaded` for `marrow.blood`) and `Tier(dep) < Tier(mods/laserio)`:

```blood
// mods/laserio/package.blood
Package {
    name: "laserio"
    caps: []
    unloaded: ["mods/laserio/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "wire", caps: [] },
        Dep { name: "math", caps: [] },
        Dep { name: "save", caps: [] },
        Dep { name: "mesh", caps: [] },
        Dep { name: "gpu", caps: [] },
        Dep { name: "ui", caps: [] },
        Dep { name: "kit_vanilla", caps: [] },
        Dep { name: "graph", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "content", caps: [] },
    ]
}
```

```blood
// mods/laserio/marrow.blood
Mod {
    id: "laserio"
    name: "LaserIO (Unofficial Marrow Port)"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Machine, .Hud, .Net]
    hooks: [.ServerTick, .ClientTick, .WorldRenderInstanced, .Hud2d]
    deps: []
}
```

**Exact Reuse of Marrow Shared Packages (Zero Reinvention):**
- `packages/game/graph`: `pos` (`64`-bit packed `BlockPos` + 6 cardinal `DIR_*`), `SpatialIndex` (chunk-bucketed `O(1)` lookup `(dim, packed_pos) -> node_id: u32`), `CsrGraph` + `GridManager` (counting-sort `O(V + E)` connected components + `chunk_awake` bitmask), `ChannelRouter` (`16`-channel descending-priority + fair `rr_cursor` route planner with `@budget(max_heap_allocs: 0)` `plan_routes`), and `RedstoneNet`.
- `packages/game/resource`: `ResourceKind` (`.Item`, `.Fluid`, `.Chemical`, `.Energy`, `.Redstone`), `8 B` `ResourceKey`, `16 B` `ResourceStack`, plus `packages/game/component` `ComponentInternTable` / `"MCP1"` (canonical value matching for `FilterNBT`, replacing retired `packages/game/resource/meta.blood`), `ResourceFilter` (`FilterBasic`, `FilterTag`, `FilterMod`), `Inventory` (`move_between`), and `StorageLedger`.
- `packages/game/content`: `BlockDef` (`48 B`, `BLK_SUB_BOX_SHAPE | BLK_WATERLOGGABLE | BLK_EMITS_REDSTONE | BLK_TICKLESS`), `ItemDef` (`88 B`), `SECT_CONTENT_DEFS` (`10`), `SECT_RECIPE_GRAPH` (`11`), `SECT_MODELS_PACK` (`12`), `SECT_LOCALIZATION` (`13`).
- `packages/core/save`: `BlobFrame` (`MSAV1` CRC-32 + BLAKE3-256), `WalLog` (torn-write-safe append log), and `RegionStore` (`MSRG` per-chunk persistence with zero NBT chunk-ban risk).
- `packages/engine/mesh`: `VoxelShape` (`[Aabb; 64]`, `aabb_pixels`, `VoxelHit { t, face, tag, hit_u, hit_v }` for per-arm sub-box raycasting).
- `packages/engine/gpu`: `BeamSegment` (`48 B`, `write_beam_segment_le`, `pack_rgba_le`, `BEAM_WORLD_WIDTH | BEAM_ADDITIVE_HDR`) and `MeshInstance` (`64 B`, pulsing `LaserConnectorAdv` quantum cube).
- `kits/vanilla`: `container_panel`, `mc_tab`, `mc_slot`, `mc_button`, `mc_checkbox`, `mc_list_well`, `mc_list_row`, `mc_scrollbar`, `mc_player_inventory`, `mc_tooltip`.

### 4.2 Cache-Linear SoA Data Layout (`48 B` `CardConfig`, Dense `NodePool`)

```blood
namespace laserio

/// Block archetype stored in `NodePool.kind`.
@derive(Copy, Eq)
pub enum LaserBlockKind {
    Node,
    Connector,
    ConnectorAdv,
}

/// Card domain discriminant (`0` = empty slot).
@derive(Copy, Eq)
pub enum CardKind {
    Empty,
    Item,
    Fluid,
    Energy,
    Redstone,
    Chemical,
}

/// Fixed 48-byte `@repr(C)` card configuration shared across all 5 card types (`54` slots per `LaserNode` = `2,592 B` flat).
@repr(C)
@derive(Copy, Eq)
pub struct CardConfig {
    /// Card domain (`0` = Empty, `1` = Item, `2` = Fluid, `3` = Energy, `4` = Redstone, `5` = Chemical).
    pub kind: u8,
    /// Transfer mode (`0` = Insert/Input, `1` = Extract/Output, `2` = Stock, `3` = Sensor).
    pub mode: u8,
    /// Resource transfer channel (`0..15`).
    pub channel: u8,
    /// Dedicated redstone network channel (`0..15`).
    pub rs_channel: u8,
    /// Redstone gating mode (`0` = Ignored, `1` = Low, `2` = High).
    pub rs_mode: u8,
    /// Sneaky target-face override (`-1` = adjacent face, `0..5` = `DOWN..EAST`).
    pub sneaky_face: i8,
    /// Round-robin mode (`0` = False, `1` = True, `2` = Enforced).
    pub round_robin: u8,
    /// Installed `OverclockerCard` count (`0..4`).
    pub overclockers: u8,
    /// Packed boolean & redstone flags:
    /// bit 0: `exact`, bit 1: `regulate`, bit 2: `and_mode`, bit 3: `rs_strong`,
    /// bit 4: `rs_comparator_read`, bits 5..6: `rs_output_logic` (`0..2`), bit 7: `sensor_match_any_when_unfiltered`.
    pub flags: u8,
    /// `CardRedstone` input threshold (`0..15`, default `0`).
    pub rs_threshold: u8,
    /// `CardEnergy` insert/stock/sensor limit percentage (`0..100`, default `100`).
    pub insert_limit_pct: u8,
    /// `CardEnergy` extract reserve percentage (`0..100`, default `0`).
    pub extract_limit_pct: u8,
    /// Insert priority (`-4096..4096`, default `0`).
    pub priority: i16,
    /// Configured tick period (`1..1200`, clamped by `overclockers`).
    pub tick_speed: u16,
    /// Remaining sleep ticks before next active evaluation (`0..1200`).
    pub sleep_rem: u16,
    /// Exponential idle backoff step (`0..4`) when no work was possible on the last wake.
    pub backoff_shift: u8,
    /// Active runtime enable bit after evaluating `rs_mode` against `rs_net[rs_channel]`.
    pub enabled: u8,
    /// Dense index into `FilterPool` (`0` = no filter installed).
    pub filter_id: u32,
    /// Router endpoint handle inside the component's `ChannelRouter` (`0xFFFFFFFF` if unindexed).
    pub router_ep: u32,
    /// Configured transfer amount per operation (items, `mB` for fluid/chemical, or `FE` for energy).
    pub extract_amt: i64,
    /// Cached last-hit source slot cursor for `Stock` / `Extract` fast-path resume (`0` default).
    pub resume_slot: u32,
    /// Reserved zero padding aligning `CardConfig` to exact `48` bytes.
    pub reserved_pad: [u8; 8],
}

/// Filter archetype stored in `FilterPool`.
@derive(Copy, Eq)
pub enum FilterKind {
    None,
    Basic,
    Count,
    Tag,
    Mod,
    DataNbt,
}

/// Single counted ghost entry inside `FilterPool` (`16 B`, `15` entries per filter = `240 B`).
@repr(C)
@derive(Copy, Eq)
pub struct FilterSlotEntry {
    /// Target resource identity (`bits == 0` means empty ghost slot, independent of `amount`!).
    pub key: resource.ResourceKey,
    /// Target item count or exact millibuckets (`1..I64_MAX`, supporting `< 1,000 mB` cleanly).
    pub amount: i64,
}

/// SoA world state for all LaserIO nodes, connectors, links, cards, and compiled network components.
pub struct LaserWorld {
    /// `(dim_id, packed_pos) -> dense node_id` spatial lookup.
    pub spatial: graph.SpatialIndex,
    /// Dense node kind (`Node`, `Connector`, `ConnectorAdv`).
    pub node_kind: Vec<LaserBlockKind>,
    /// Dimension ID per dense node.
    pub node_dim: Vec<u32>,
    /// 64-bit packed `BlockPos` per dense node.
    pub node_pos: Vec<u64>,
    /// Facing (`0..5`) for connectors + waterlogged bit (`bit 6`) + `show_particles` bit (`bit 7`).
    pub node_state_bits: Vec<u8>,
    /// Network beam color in canonical `0xRRGGBBAA` (`0xFF000054` default red @ `0.33` alpha).
    pub node_color_rgba: Vec<u32>,
    /// Wrench alpha boost (`0..255`, default `0`).
    pub node_wrench_alpha: Vec<u8>,
    /// Connected component index assigned by `CsrGraph` (`COMP_NONE` when isolated/unloaded).
    pub node_comp: Vec<u32>,
    /// `1-to-1` paired partner `node_id` for `ConnectorAdv` (`0xFFFFFFFF` when unlinked).
    pub adv_partner: Vec<u32>,
    /// Per-face `OverclockerNode` count (`[u8; 6]`, each `0..8`) for `LaserNode` entries.
    pub face_overclockers: Vec<[u8; 6]>,
    /// Per-face emitted redstone signal (`bits 0..3` = strength `0..15`, `bit 4` = `strong`).
    pub face_rs_out: Vec<[u8; 6]>,
    /// Flat `54`-card block (`6` faces x `9` slots) per `LaserNode` (`node_card_base[node_id]`).
    pub cards: Vec<CardConfig>,
    /// Undirected laser link table (`(min_id, max_id)` canonical pairs, local `< 8` blocks + `Adv<->Adv`).
    pub links: Vec<graph.CsrEdge>,
    /// Compiled `O(V + E)` CSR topology across all nodes and connectors.
    pub csr: graph.CsrGraph,
    /// Per-component 16-channel routers (`4` resource domains: Item, Fluid, Energy, Chemical) and `16`-channel `RedstoneNet`.
    pub comp_routers: Vec<[graph.ChannelRouter; 4]>,
    /// Per-component 16-channel aggregated redstone strength (`[u8; 16]`, values `0..15`).
    pub comp_rs_strength: Vec<[u8; 16]>,
    /// Dirty topology flag set only on wrench link/unlink, block break, or card insert/edit.
    pub topology_dirty: bool,
}
```

### 4.3 Five-Phase `@budget(max_heap_allocs: 0)` Server Tick (`step_laser_world`)

1. **Phase 1 (`rebuild_dirty_components`):** No-op (`1` branch) in steady state when `!w.topology_dirty`. When dirty, rebuilds `w.csr` via `CsrGraph.rebuild_with_scratch` in `O(V + E)` using pre-allocated scratch vectors, propagates network `laser_color` across newly joined components, and compiles per-component `ChannelRouter` tables (`Item`, `Fluid`, `Energy`, `Chemical`) sorted by `(channel, -priority, dist_sq, endpoint_id)`.
2. **Phase 2 (`step_sensors_and_redstone_bus`):** Zeroes per-component `next_rs: [u8; 16]` on the stack, evaluates awake `Sensor` cards whose `sleep_rem` reaches `0` (honoring per-face `1 + face_overclockers[face]` budget and `OR`/`AND` + `Exact` semantics), samples awake `CardRedstone` `Input` faces (applying `comparator_read` and `rs_threshold`, ignoring self-driven signal on the same block `#333`), commits `comp_rs_strength`, updates card `enabled` bits on channels that changed, and fires block neighbor updates **only** on faces whose `face_rs_out` byte changed.
3. **Phase 3 (`step_extractors_and_stockers`):** Iterates awake `LaserNode` faces linearly. Each face services up to `1 + face_overclockers[face]` successful `Extract` or `Stock` operations per tick:
   - **`Extract`:** Short-circuits immediately (`O(1)`) if `ChannelRouter` has `0` enabled `Insert` endpoints on `card.channel` (`#323`). Queries `ChannelRouter.plan_routes` into a stack `[u32; 64]` target slice. For `round_robin == 2` (`Enforced`), verifies the primary scheduled target can accept the transfer (halting cleanly without advancing cursor if full). For `exact == true`, verifies total extractable **and** total insertable capacity equals `extract_amt` before committing. Commits via `Inventory.move_between` / `PortTable` atomic transfer.
   - **`Stock`:** If `regulate == true`, first checks whether target inventory exceeds `FilterCount` (or `insert_limit_pct` on `CardEnergy`) and pushes surplus to channel `Insert` targets. Next computes `deficit = max(0, target - current)`, deduplicates unique source `(inv_id, face)` ports attached to channel `Insert` cards in a fixed stack `[u64; 64]` seen-set (`#362`, `#368` dupe kill!), checks `exact` against `min(deficit, extract_amt)`, and commits atomically.
4. **Phase 4 (`step_direct_energy_push`):** Flushes any zero-latency push-through FE received during the tick on faces holding enabled `Extract` `CardEnergy` cards into channel `Insert` energy targets respecting `insert_limit_pct`.
5. **Phase 5 (`flush_s2c_delta_ring`):** Packs changed node beam colors, link deltas, redstone enable bits, and quantized transit particle bursts into a fixed `[u8; 4096]` stack buffer sent over `marrow.Host.send` (zero per-item network packet floods).

### 4.4 Tagged Sub-Box `VoxelShape` & Single-Draw `48 B` `BeamSegment` Pass

- **Tagged `VoxelShape` (`mods/laserio/shapes.blood`):**
  - `LaserNode`: `box[0]` = `mesh.aabb_pixels(3.0, 3.0, 3.0, 13.0, 13.0, 13.0, 0u16)` (central frame, `tag = 0`), plus up to `6` active connector arm boxes `mesh.aabb_pixels(5.0, 0.0, 5.0, 11.0, 3.0, 11.0, 1u16 + dir)` rotated to `dir` (`tag = 1..6` for `DOWN..EAST`). Raycasting via `VoxelShape.raycast` returns `VoxelHit.tag`: if `tag in 1..=6`, clicking opens that exact arm's face (`tag - 1`) regardless of grazing angle; if `tag == 0`, clicking opens `hit.face` (or `hit.face.opposite()` when sneaking).
  - `LaserConnector` & `LaserConnectorAdv`: exact `15`-box `VoxelShape` from Section 2.1 precomputed once per `facing` (`0..5`) at init (`6` static `VoxelShape` values, `0` runtime allocations).
- **Depth-Occluded HDR `BeamSegment` Pass (`mods/laserio/render.blood`):**
  - Runs on `HOOK_WORLD_RENDER_INSTANCED` after opaque/cutout terrain has populated the host depth buffer (`main_fbo_id` / `wrap_fbo` across `1.21.1` and `26.1.2`).
  - Sets `msys_gl_set_pass_state(depth_test: 1, depth_write: 0, cull_back: 0, blend_mode: 1)` for translucent colored beams and `BEAM_ADDITIVE_HDR` (`glow_or_dash = 2.2f32`) on inner cores so solid blocks (like a stone wall placed between two linked nodes) **occlude the beam at exact per-pixel hardware depth**, while visible segments bloom naturally under `Bloodstream` and remain crisp in vanilla!
  - Serializes all visible connecting beams + `3x3` card sub-beams into one pre-allocated `Vec<u8>` (`48 B` stride via `gpu.write_beam_segment_le`) and submits **1** `glDrawElementsInstanced` call per frame (`0` heap allocations per frame).

---

## 5. Live Vertical-Slice, Full-Parity E2E & Website Media Plan

### 5.1 Deterministic `< 10 ms` `SimHost` Unit & Property Suite (`blood test`)

1. **`@budget(max_heap_allocs: 0)` Hot-Path Gate:** Asserts `0` heap allocations over `200` steady-state ticks on a `1,024`-node, `4,096`-card network simultaneously transferring Items, Fluids, Chemicals, Energy, and 16-channel Redstone, plus `0` heap allocations in `build_beam_batch`.
2. **Property 1 (Zero-Dupe Mass & Energy Conservation - Kills `#362`, `#368`):** `10,000` seeded random steps combining `1..9` `Insert` cards pointing at a single shared chest with `1..9` overclocked `Stock` (`64 items / 1 tick`, `Regulate` on/off, `Exact` on/off) and `Extract` cards. Asserts `total_items_before == total_items_after` on every single tick (`0` duped or lost items/mB/FE).
3. **Property 2 (Sub-Bucket `FilterCount` & `DataNbt` Value Accuracy - Kills `#336`, `#308`, `#359`):** Tests `FilterCount` targets of `1 mB`, `50 mB`, `250 mB`, `999 mB`, and `12,500 mB` (including when destination already holds `2,000 mB > target`) and `FilterNBT` matching `Enchantments=[sharpness:5]` vs `[sharpness:3]` vs empty patch.
4. **Property 3 (Round-Robin `False` / `True` / `Enforced` & Chunk Sleep/Wake - Kills `#339`, `#372`, `#249`):** Verifies exact `1:1:1` distribution across equal-priority chests, strict halt when `Enforced` encounters a full chest, and bit-exact continuation after unloading and reloading intermediate `LaserConnector` and `LaserConnectorAdv` chunks.
5. **Property 4 (Wire & C2S Security Fuzz):** Fuzzes `MSAV1`/`MSRG` save blobs and all C2S GUI packets (`SetCardConfig`, `SetGhostSlot`, `SetNodeColor`, `CloneCard`, `UnlinkAdv`) with out-of-range channels (`>= 16`), negative/overflow amounts, unowned container IDs, and players `> 8` blocks away (`0` traps, `0` inventory mutations on invalid packets).

### 5.2 Live Standalone Vanilla `1.21.1` & `26.1.2` E2E (`tests/e2e`)

Executed against the real compiled artifacts (`marrow.dll`/`.dylib`/`.so`, `marrow-agent-core.jar`, `pack.clot`) inside isolated temporary `--gameDir` folders (`PrismLauncher` read-only) via `packages/agent/agent`:

1. **Stage 1: Vertical-Slice Laser Link, Stone-Wall Depth Occlusion & Vanilla Chest Logistics:**
   - Boot standalone vanilla `1.21.1` and `26.1.2` headlessly (`marrow test-tiers --tier 3 --versions 26.1.2,1.21.1 --headless --require-runtime`).
   - Place `LaserNode` **A** at `(0, 65, 0)` adjacent to vanilla `minecraft:chest` `src` at `(-1, 65, 0)` (loaded with `64 x minecraft:diamond`) and `LaserNode` **B** at `(6, 65, 0)` adjacent to empty vanilla `minecraft:chest` `dst` at `(7, 65, 0)`.
   - Equip `laserio:laser_wrench`: `Shift + Right-Click` Node **A** (verify green selection box overlay on **A**), then `Right-Click` Node **B**. Capture keyframe `laserio_beam_open.png` and assert glowing red beam pixels `(R > 200, G < 40, B < 40)` along the ray midpoint `(3.5, 65.5, 0.5)`.
   - **Depth-Occlusion Proof:** Place a `3x3` opaque `minecraft:stone` wall at `x = 3, y = 64..66, z = -1..1` directly intersecting the beam between **A** and **B**. Position camera at `(1.5, 65.6, 3.5)` viewing the stone wall with both endpoints visible on the flanks; capture `laserio_beam_occluded.png` and assert **100% stone-gray occlusion across the wall center (`0` red beam bleed through opaque stone)** while both flanking beam segments remain visible!
   - Remove the center stone block (or leave the beam passing *behind* the wall!), open Node **A** West face -> insert `CardItem` configured to `Extract` (`8 items / 5 ticks`, channel `0`, `1` `OverclockerCard`), open Node **B** East face -> insert `CardItem` configured to `Insert` (channel `0`). Step `40` ticks and assert `src` holds `0` diamonds and `dst` holds `64` diamonds!
2. **Stage 2: Full Multi-Domain, GUI & Cross-Dimension Parity Sweep:**
   - **Fluids, Energy, Chemicals & Redstone:** Route `250 mB` water via `CardFluid` + `FilterCount` (`< 1 B` regression gate!), `50,000 FE/t` via `CardEnergy` (`Insert Limit = 50%`), `15,000 mB` oxygen via `CardChemical`, and a lever -> `CardRedstone` (`Input`, channel `4`) -> `CardRedstone` (`Output`, `Strong = true`, channel `4`) lighting a `minecraft:redstone_lamp` through a solid stone block.
   - **`Stock` + `Regulate` + `Sensor`:** Configure Node **B** to `Stock` (`FilterCount = 32 diamonds`, `Regulate = true`) while Node **A** holds **3 parallel `Insert` cards** on `src` (`#362` dupe reproducer!); place `48` diamonds in `dst` and `16` in `src`, step `20` ticks, and assert `dst == 32` and `src == 32` (`sum == 64` exact!). Verify `Sensor` (`FilterCount = 32`, `Exact = true`) drives `15` on redstone channel `2`.
   - **`LaserConnectorAdv` Cross-Dimension Link:** Pair an Overworld `LaserConnectorAdv` at `(0, 66, 0)` with a Nether `LaserConnectorAdv` at `(0, 66, 0)` via `LaserWrench`; verify pulsing quantum cube keyframe `laserio_adv_portal.png`, Wrench crosshair coordinate HUD (`the_nether: [0, 66, 0]`), and live Overworld -> Nether item transfer.
   - **GUI Golden Keyframes (`kits/vanilla`):** Capture `laserio_gui_node.png` (showing 6 fused face tabs, `3x3` cards, docked `5x3` `CardHolder` drawer), `laserio_gui_card_item.png`, `laserio_gui_settings_rgb.png`, and `laserio_gui_filter_tag.png`; inspect `5x` diff PNGs.
3. **Stage 3: Quarantine, Auth Firewall & Clean Exit Gate:**
   - Verify `401`/`403` rejection on unauthenticated `/cmd` agent requests, verify out-of-range wrench clicks (`9` blocks) emit the range warning without linking, verify forged C2S `SetGhostSlot` / `CloneCard` packets reject cleanly with `0` traps, and verify clean JVM + native runtime shutdown with exit code `0`.

### 5.3 Fixed-Step Website Demos (`marrowmc.com`) & Honest Benchmark Receipts

Captured directly from **standalone Marrow on unmodified vanilla Minecraft `26.1.2`** via `packages/agent/video` deterministic fixed-step (`60 FPS`, `dt = 1/60 s`):
- **Hero Video (`site/public/media/laserio-hero.webm`, VP9/AV1 `< 12 MiB`, `100%` scale + `laserio-poster.webp` `q=88`, effort `6`):** Smooth camera orbit through a clean glass-and-deepslate sorting room where `16` custom-colored HDR laser trunks and `3x3` green/blue/yellow/red card sub-beams route items, fluids, FE, and wireless redstone between vanilla chests, cauldrons/tanks, and redstone lamps, passing cleanly behind stone pillars with exact hardware depth occlusion.
- **Compact Gallery Stills (`150%` tight subject crop, WebP `q=88`, effort `6`):**
  1. `laserio-node-beams.webp`: Macro shot of a `LaserNode` showing animated core, `3x3` dual-core channel sub-beams, and depth occlusion behind cut stone.
  2. `laserio-native-gui.webp`: Crisp `GL_NEAREST` `kits/vanilla` `LaserNodeScreen` + docked `CardHolder` + `CardItemScreen` (zero smooth CSS curves or web pills).
  3. `laserio-adv-quantum.webp`: Paired `LaserConnectorAdv` pulsing quantum cube + Wrench partner coordinate HUD plate.
- **Honest Benchmark Receipt (`tests/bench/receipts/laserio_vs_java.json`):** Compares `1,000`-node / `9,000`-card active factory tick `p50`/`p99` (`us`), `0`-inserter controller stall tick (`#323`), heap bytes/tick, and rendered `1440p` beam FPS against upstream NeoForge `LaserIO 1.9.11`/`1.10.2`. All numeric cells initialize to `null` with `"status": "pending"` until measured on real hardware (`adais` / `air`).

---

## 6. Disjoint Parallel Swarm Builder Plan (`3` Autonomous Tracks)

**Implementation Milestone Status (synced against `85e14f9` / `834d186`):**
- **Pre-Flight Frozen Seed:** **Done** (`cfa25a7`) - `mods/laserio/{package,marrow,ids}.blood` and `workspace.blood` entry committed.
- **Track `LIO-A` (Core Engine, Cards, Filters, Network, Redstone, Persistence):** **Done** (`cfa25a7`) - `mods/laserio/{cards,network,tests}.blood` (`15` tests) plus `THIRD_PARTY_NOTICES.md` (filter and persistence logic resides in `cards.blood` and `network.blood`).
- **Track `LIO-B` (Beams, Shapes, GUIs, Content Defs & Asset Importer):** **Done** (`7b868f9`, importer in `85e14f9`, 5-mod receipt in `834d186`) - `mods/laserio/{beams,shapes,gui,defs,render_tests}.blood` (`8` tests; filenames `beams.blood`, `gui.blood`, `render_tests.blood` instead of `render.blood`, `ui.blood`, `ui_render_tests.blood`), plus `UpstreamKind.LaserIo` in `packages/agent/importer/policy.blood` with Section 1.3 deny-list (`65/65` PNGs, `141` included, `375` excluded, `0` warnings, `190,912 B` `.clot`, `SECT_LOCALIZATION` `95` keys / `5,625 B`).
- **Track `LIO-C` (Root Mod Lifecycle, C2S/S2C Sync, Live Vanilla E2E, Golden Keyframes & Website Media):** **Pending** - `mods/laserio/{lib,net,e2e_tests}.blood`, golden PNG snapshots, and `tests/bench/receipts/laserio_vs_java.json` remain to be implemented.

**Pre-Flight Frozen Seed (Orchestrator Commits Before Fan-Out):**
Commit `mods/laserio/package.blood`, `mods/laserio/marrow.blood`, and `mods/laserio/ids.blood` (defining canonical `BlockId`, `ItemId`, `CardConfig`, `FilterSlotEntry`, `C2sAction` wire tags, and `CHANNEL_RGB[16]` constants) plus add `"mods/laserio"` to `workspace.blood`. All 3 builders then run concurrently in isolated worktrees with private `--db %TEMP%\opencode\db-lio-<track>` and **zero overlapping file edits**:

| Track | Vertical Subsystem Scope | Exclusive File Ownership (Zero Overlap) | Mandatory Verification & Definition of Done |
|---|---|---|---|
| **`LIO-A`** *(Done)* | **Core Nodes, Cards, Filters, `CsrGraph` / `ChannelRouter` Network, `RedstoneNet` & `MSRG` Persistence:** Full `LaserWorld` SoA state, `LaserWrench` link/pair rules (`< 8` blocks + 1-to-1 cross-dim `LaserConnectorAdv`), `CardItem`/`CardFluid`/`CardEnergy`/`CardRedstone`/`CardChemical`, all 4 modes (`Insert`, `Extract`, `Stock`+`Regulate`, `Sensor`+`AND`/`OR`), all 5 filters (`Basic`, `Count` `< 1 B` `i64`, `Tag` item+block+fluid+chem, `Mod`, `DataNbt` `"MCP1"` `ComponentInternTable` key+value), `OverclockerCard` (`0..4`) & `OverclockerNode` (`0..8`), `CardHolder` (`15x64` vacuum) & `CardCloner`, `*_nbtclear` remainder logic, and `save` (`MSAV1`/`MSRG`) codecs. | `mods/laserio/network.blood`, `mods/laserio/cards.blood`, `mods/laserio/filters.blood`, `mods/laserio/persist.blood`, `mods/laserio/sim_tests.blood` | `blood test` green with `@budget(max_heap_allocs: 0)` over `200` ticks on `1,024` nodes; `10,000`-step `Stock` multi-inserter zero-dupe property test (`#362`, `#368`); `O(1)` empty-channel exit test (`#323`); sub-bucket `1 mB..999 mB` `FilterCount` test (`#336`); `RedstoneNet` same-block loop test (`#333`); chunk sleep/wake round-robin persistence test (`#372`). |
| **`LIO-B`** *(Done)* | **3D `BeamSegment` Renderer, Tagged Sub-Box `VoxelShape`s, `kits/vanilla` GUIs, Pure-Blood Asset Importer & Content Defs:** `48 B` `BeamSegment` instanced batcher (custom RGBA + `wrench_alpha`, `alpha == 0` skip, `3x3` dual-core card sub-beams clipped to neighbor `VoxelShape`, `80`-tick pulsing `LaserConnectorAdv` quantum cube, green wrench selection box, transit particles), `LaserNode` `1+6` tagged arm `VoxelShape` + `15`-box `LaserConnector` `VoxelShape`, all 5 `kits/vanilla` GUI screen families (`Node`, `Settings`/`Connector`, `Card` x5, `Filter` x5, `CardHolder` + Wrench HUD plate), `3` `BlockDef`s + `17` `ItemDef`s + `30` recipes + layered card icon tints, pure-Blood MIT asset ingestion enforcing Section 1.3 exclusions, and `THIRD_PARTY_NOTICES.md`. | `mods/laserio/shapes.blood`, `mods/laserio/render.blood`, `mods/laserio/ui.blood`, `mods/laserio/defs.blood`, `mods/laserio/ui_render_tests.blood`, `mods/laserio/THIRD_PARTY_NOTICES.md` | `blood test` green with `@budget(max_heap_allocs: 0)` on `build_beam_batch` (`10,000` beams -> `480,000 B`) and `VoxelShape.raycast` across all 6 arm tags (`tag = 0..6`); unit tests verifying `alpha == 0` emits `0` segments, Section 1.3 deny-list rejects `textures/book/**`, `textures/gui/*.png`, `patchouli_books/**`, `CREDITS.txt`, and `pt_br`/`zh_cn`, and semantic UI tree coverage for every screen/widget. |
| **`LIO-C`** *(Pending)* | **Root Mod Lifecycle, Authenticated C2S/S2C Sync, Live Vanilla `1.21.1`/`26.1.2` E2E, Golden Keyframes & Website Media:** `LaserMod` hook wiring (`ServerTick`, `ClientTick`, `WorldRenderInstanced`, `Hud2d`), bounded authenticated C2S GUI/wrench/cloner command validation + `5`-tick quantized S2C delta sync, headless standalone vanilla `1.21.1` & `26.1.2` E2E scenarios (including stone-wall laser depth-occlusion proof, chest-to-chest item/fluid/energy/redstone/cross-dim parity, `401`/`403` + bad-input quarantine, exit `0`), golden PNG snapshots + `5x` diff verification, and `tests/bench/receipts/laserio_vs_java.json` (`null`/`"pending"` schema). | `mods/laserio/lib.blood`, `mods/laserio/net.blood`, `mods/laserio/e2e_tests.blood`, `tests/e2e/snapshots/1.21.1/laserio_*.png`, `tests/e2e/snapshots/26.1.2/laserio_*.png`, `tests/bench/receipts/laserio_vs_java.json` | Full compiled `marrow.dll`/`.dylib`/`.so` + `marrow-agent-core.jar` + `pack.clot` E2E green across `1.21.1` and `26.1.2`; pixel assertion proving `0` red beam bleed through the `3x3` stone wall in `laserio_beam_occluded.png`; all 6 golden PNGs verified via `5x` diff inspection; `///` doc comments verified directly above every `pub` item. |

**Stop-and-Log Dogfooding Rule (All 3 Tracks):** Do **not** build fragile workarounds, fake UIs, or partial stubs. If any Marrow SDK, host hook, or E2E primitive is missing or broken, log `BLK-XXX` in `site/docs/ledgers/BLOCKERS.md` and stop cleanly; log any Blood compiler or stdlib issue as `BLD-XXX` in `site/docs/ledgers/BLOOD_FEEDBACK.md`.