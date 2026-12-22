# Wave 7 Spec: GTNH-Grade NEI Feature Parity for `mods/jei`

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Clean-Room Behavioral Audit, Package Mapping & Parallel Builder Plan (`Wave 7`)
> **Target Package:** `mods/jei` (`1.7.10` · `1.21.1` · `26.1.2` across Windows `x86_64`, macOS `arm64`, Linux `x86_64`)
> **Behavioral Reference:** `GTNewHorizons/NotEnoughItems` (user-facing UX only) + `mezz/JustEnoughItems` (`MIT`, full functional parity target)

---

## 1. Clean-Room Licensing Boundary & Feature Audit

### 1.1 Mandatory Clean-Room & Full-Parity Rule

- **`GTNewHorizons/NotEnoughItems` is `LGPL-3.0` (CodeChicken derivative):** Zero source code, shaders, textures, sprite sheets, ANTLR grammars, or config files from `GTNewHorizons/NotEnoughItems` may ever be copied, translated, or baked into `.clot` archives.
- **Strictly clean-room pure-Blood implementation:** Every data structure, query parser, solver bridge, layered-DAG layout pass, and procedural 9-slice widget in `mods/jei` is written from scratch in Blood against `mezz/JustEnoughItems` (`MIT`) and user-facing modpack gameplay expectations.
- **Third-party layout exclusion:** As established in `WAVE5_REFINED_STORAGE.md`, BSD-3-Clause `abego/treelayout` remains strictly excluded; the recipe-tree graph modal uses a clean-room pure-Blood 4-pass Sugiyama layered-DAG layout.
- **100% functional replacement (zero toy demos):** `mods/jei` must ship complete modpack-grade recipe browsing, bookmark autocrafting chains, collapsible catalogs, subsets, world overlays, and utility workflows across `1.7.10`, `1.21.1`, and `26.1.2`.

### 1.2 Feature-by-Feature Matrix (GTNH NEI vs Vanilla JEI vs `mods/jei` Today)

| Capability Area | GTNH NEI (`1.7.10` Enhanced) | Vanilla JEI (`mezz`) | `mods/jei` Today (`catalog.blood`, `state.blood`) | Wave 7 Clean-Room Target in Marrow |
|---|---|---|---|---|
| **Bookmark Groups & Namespaces** | Named global or per-world namespaces, `B` pane toggle, left-gutter `LMB`/`RMB` drag grouping, horizontal row vs vertical list toggle, `Shift+drag` reorder, text backup. | Flat single-list bookmark grid (`A`), basic paging, no named namespaces or collapsible folders. | Deduplicated flat `BookmarkList` (`Vec<u64>`), `A` toggle, `MSAV1` blob codec (`JEIBMK01`), paged left rail. | `BookmarkWorkspace` (`JEIBMK02` `MSAV1` + portable SNBT import/export): named namespaces (global or per-world), `B` rail toggle, collapsible `BookmarkGroup` folders, `Shift+drag` reorder, row/column toggle. |
| **Recipe-Chain Bookmark Mode** | `A` pins item; `Ctrl+A` pins item + quota (`Ctrl+Wheel` scales); `Shift+A` pins full recipe with inputs/outputs into a linked crafting group. | Bookmarks store bare ingredients without linked recipe-chain dependency math. | `A` toggles bare `u64` `ResourceKey` only; zero quota or attached `recipe_id`. | `BookmarkEntry` stores `(key, target_count, pinned_recipe_id, group_id, flags)`. `A` pins item, `Ctrl+A` pins quota (`Ctrl+Wheel` / `Ctrl+Alt+Wheel`), `Shift+A` pins recipe + expands linked group. |
| **Built-in Recipe-Tree & Autocraft Calculator** | Linked bookmark chains expand to configurable depth, unify tags/OreDict via favorited recipes, color-code outputs (blue) / base inputs (green) / intermediates, subtract stock, scale multipliers, `Shift+C` / `Ctrl+Shift+C` craft. | No built-in multi-step dependency calculator or recursive inventory crafter (delegated to AE2/RS). | Single-recipe `plan_recipe_transfer_def` (`1..=64` batches); does not invoke `craft.AutocraftSolver`. | Direct UI frontend over `craft.AutocraftSolver`: expands multi-step `CraftPlan`, applies `x1`/`x16`/`x64`/custom multipliers, subtracts live stock from player `Inventory` + Refined Storage `StorageNetwork` + Mekanism QIO `StorageLedger`, runs 1-click recursive craft (`Shift+C` / `Ctrl+Shift+C`). |
| **Collapsible Item Groups** | Folds variant families (16 dyed wool, 500 microblocks/covers, 40 potions) into one `[N]` expandable cell; persists open/closed state. | Static wildcard hiding via API plugins; no inline click-to-expand variant folders in the catalog grid. | Flat `entries: Vec<CatalogEntry>` with per-entry `hidden: bool`; zero variant folding. | `CollapsibleGroup` CSR table in `JeiCatalog`: folds matching base IDs, tag families, or meta variants into one `[N]` cell; click toggles inline expansion; persisted in `JEICFG01`. |
| **Item Subsets & Hide Manager** | Top `Subsets` dropdown tree (Mods, Creative tabs, OreDict, Categories); `LMB` show, `RMB` hide (GUID-persisted), double-click isolate, `Shift+LMB` filter `@set`, visibility presets. | Edit-mode click-to-hide (`Ctrl+Click` in wrench mode); no hierarchical Subsets dropdown bar. | `JeiCatalog.set_hidden(idx, bool)` flag in memory only; no dropdown UI or persisted hide set. | `SubsetsBar` bevel dropdown tree (`mod_id`, `ResourceKind`, `#tag`, creative category) + `ResourceKey`-GUID persistent hide set and named visibility presets. |
| **Advanced Search Syntax** | `Extended+`: `@mod`, `#tooltip`, `$ore`/`%tag`, `^color`, `r/regex/`, `&` AND, `\|` OR, `-` NOT, `=` exact, `{...}` brackets, NBT predicates, item aliases, recipe I/O filter. | `@mod`, `#tooltip` (or `$`), `$tag`/`#tag`, `^color`, `%creative`, `\|` OR, `-` negate, `"phrase"`. | Delegates to `storage.parse_query`: `@mod`, `#tag`, `$tooltip`, `-negate`, `\|` OR, `"phrase"` over `text.TrigramIndex` (`packages/core/text`). | Upgrade shared `storage.parse_query` with `=` exact, `&` explicit AND, `{...}` grouping, `%tag`/`$tag` aliases, `^color`, linear-time `r/.../` regex, `~nbt` (`"MCP1"` `ComponentInternTable`/`NbtDoc`), item aliases, and syntax-tinted input. |
| **Double-Click Inventory Highlight & Nearby Search** | Double-click search bar turns border gold and dims non-matching container slots; `T` highlights nearby chests holding hovered item in 3D. | Lacks built-in open-container slot dimming and 3D nearby-container search in base JEI. | Not implemented. | Double-click search bar toggles `highlight_mode`: gold `1px` frame (`#F2CF76FF`) on matching slots, `0x000000A8` dim veil on non-matches. `T` renders 3D container cages via `gpu.WireframeBuilder`. |
| **Utility & Cheat Toolbar + 7 Save States** | Wrapping top-left icons: Dawn/Noon/Dusk/Midnight (forward-only), Rain, Survival/Creative/Adventure, Heal, Magnet (depressed active bevel), Trash mode, 7 global full-inventory Save States. | Cheat-mode give stack and drop-to-delete only; no time/weather/magnet bar or inventory save slots. | `JeiState.cheat_mode: bool` flag only; no utility toolbar or inventory snapshots. | Server-authorized `UtilityBar` (`kit_vanilla.mc_button`): monotonic time steps, rain, gamemode, heal, magnet toggle, trash cursor/`Shift` clear, and **7 named Inventory Save States** (`JEISAV01`). |
| **World Overlays (`F7` & `F9`)** | `F7` mob-spawn `X` markers (yellow night-only, red anytime); `F9` 3-mode chunk borders, `16x16x16` sub-chunk band, and `3x3` ore-vein centers. | Not included in JEI (requires external MoreOverlays / MiniHUD mods). | Not implemented in `mods/jei` (`gpu.WireframeBuilder` and `gpu.push_chunk_border` already exist in engine). | `mods/jei/overlays.blood` driving `gpu.WireframeBuilder`: `F7` version-aware light threshold (`<= 7` on `1.7.10`, `0` on `1.21.1`/`26.1.2`) yellow/red ground `X` grid; `F9` chunk, `16x16x16` sub-chunk, and `3x3` vein grid. |
| **Recipe Tabs (Fluid, Chemical, Fuel, Loot, Mob)** | Handlers for Fluids (`mB`), machines, Fuels, Potions, Enchanting, Mob drops, Loot, `NC` catalyst badges, `%` output chances. | Categories for Crafting, Smelting, Fuel, Brewing, Smithing, Anvil; separate addons for Loot/Drops. | Modal stub renders tab title + count; `craft.Output` already stores `chance_bps` and `Ingredient.reusable`. | `kit_vanilla` category views for Crafting, Smelting/Fuel, Brewing, Enchanting, Smithing, Fluids (`mc_tank_gauge`), Mekanism Chemicals, Mob Drops, Loot Tables, and Ore Veins with `NC` and `%` badges. |
| **Preset `[+]` Transfer & Ghost Patterns** | Transfers 1, stack, all, or fills crafting/AE ghost patterns (`Shift+S`); shows per-slot check/missing tooltip. | `[+]` transfers 1 or `Shift` max stack; highlights missing slots in red. | `plan_recipe_transfer_def` plans `1` or `1..=64` batches + `missing_mask: u64` over `"marrow:recipe_transfer"`. | 4 `[+]` modes: `Click` (`x1`), `Shift+Click` (`x64` stack), `Ctrl+Click` (craft-all stock), `Right-Click` (fill ghost pattern for RS Pattern Grid), plus red missing-slot overlay & tooltip. |
| **Favorite Recipe Pinning** | Favorite toggle inside recipe cards pins preferred recipe per output and drives bookmark chain autocrafting. | Not in base JEI. | `craft.RecipeDef.priority: i16` exists, but players cannot pin favorites in UI. | `Ctrl+Click` (or `F`) toggles `[★]` favorite pin per `(output_key, recipe_id)`, persisted in `JEIBMK02` and fed into `AutocraftSolver` as top-priority override. |
| **Recipe-Tree Graph View** | `T` on bookmark chain (or `Shift+T` on favorite) opens interactive dependency tree with machine icons, run counts, and stats bar. | Not in base JEI. | Not implemented. | `T` / `Shift+T` opens pannable, integer-snapped layered-DAG graph modal showing `CraftStep` nodes, run counts, `total_energy`, `reserved_base`, and `missing` totals. |
| **Navigation, Keybind Hints & Search Focus** | Back/forward history, persistent viewed-item strip, keybind hints in tooltips, search auto-focus, right-click/double-click clear. | `Backspace` back, `Alt` forward, right-click clear search, config auto-focus. | `HistoryStack` (`cap = 32`, `go_back` / `go_forward`), `KeyFocus.TextInput` suppression. | Bind `Backspace`/`Alt+Left` (back) and `Alt+Right` (forward), show compact keybind hint legend, optional recent-item strip, search auto-focus option, and right-click clear. |

### 1.3 Unified Search Grammar (`storage.parse_query`) & Default Keybind Map

| Token / Chord | Scope | Clean-Room Behavior |
|---|---|---|
| `@mod` · `#tag` / `%tag` · `#tooltip` / `$tooltip` | `storage.parse_query` | Substring match against `mod_id`, `tags` pool, or tooltip/lore (`%tag`/`$tag` tag aliases and `#tooltip`/`$tooltip` tooltip sigils supported). |
| `=term` · `^color` · `~key=val` · `r/pat/` | `storage.parse_query` | Exact full-field match (`=`), dominant icon/tooltip color (`^`), canonical `packages/game/component` (`ComponentInternTable` / `"MCP1"`) / `NbtDoc` field query (`~`), and bounded Thompson-NFA regex (`r/.../`). |
| `&` · `\|` · `-term` · `{ a \| b } c` | `storage.parse_query` | Explicit/implicit AND (`&`/space), OR (`\|`), prefix negation (`-`), and nested brace grouping lowered to bounded disjunctive clauses. |
| `Double-Click Search` · `Right-Click Search` | Search bar (`Gui`) | Double-click toggles gold Inventory Highlight Mode across open container slots; right-click clears query text and focuses input. |
| `R` · `U` · `Backspace` / `Alt+Left` · `Alt+Right` | Hovered slot (`Gui`) | Open producing recipes (`R`), open consuming uses (`U`), step backward or forward in `HistoryStack` (`cap = 32`). |
| `A` · `Ctrl+A` · `Shift+A` · `B` · `Ctrl+O` | Hovered slot / Panel | Toggle item bookmark (`A`), quota bookmark (`Ctrl+A` + `Ctrl+Wheel`), linked recipe-chain bookmark (`Shift+A`), bookmark rail (`B`), full overlay (`Ctrl+O`). |
| `F` / `Ctrl+Click [★]` · `T` · `Shift+T` | Recipe / Bookmark | Pin favorite recipe for output (`F`), open layered-DAG Recipe-Tree Graph Modal (`T`, or `Shift+T` to bookmark + open graph), or 3D nearby-container search outside chains. |
| `Shift+C` · `Ctrl+Shift+C` · `F7` · `F9` | Chain / World (`Any`) | Execute 1-click recursive batch craft (`Shift+C`) or craft-missing-to-quota (`Ctrl+Shift+C`); toggle `F7` light-level spawn `X` overlay; cycle `F9` 3-mode chunk/sub-chunk/vein cages. |

---

## 2. Ranked Roadmap, Data Schemas & Zero-Duplicate Package Mapping

### 2.1 Strict Package DAG Reuse (`Tier(dep) < Tier(jei)`)

`mods/jei/package.blood` remains `caps: []` and adds only lower-tier `kit_vanilla`, `ui`, `gpu`, `theme`, and `nbt` dependencies (zero sibling mod imports):

| Marrow Package (Tier) | Existing Primitives Reused Directly | Wave 7 Clean Addition |
|---|---|---|
| `packages/game/resource` + `packages/game/component` | `ResourceKey` (`Item`, `Fluid`, `Chemical`), `Inventory`, `Inventory.serialize_bin`, `StorageLedger`, and `ComponentInternTable` / `"MCP1"` *(replacing retired `packages/game/resource/meta.blood`)*. | `StockSource` slice helper aggregating `Inventory` + `StorageLedger` snapshots without coupling `jei` to `refinedstorage` or `mekanism`. |
| `packages/game/craft` (Tier 0) | `RecipeIndex`, `Ingredient` (`reusable` = `NC`), `Output` (`chance_bps`), `TagStore`, `AutocraftSolver`, `CraftPlan`, `CraftTask`. | `AutocraftSolver.plan_with_favorites(..., favorites: [(u64, u32)])` trying pinned `(output_key, recipe_id)` before fallback priority order. |
| `packages/game/storage` (Tier 0) | `parse_query`, `GridQuery`, `SortKey`, `StorageNetwork.available`, `page_count`. | Extended AST/clause lowering (`=`, `&`, `{...}`, `%tag`, `^color`, non-backtracking `r/.../`, `~nbt`) shared automatically by JEI, RS, and QIO. |
| `packages/core/save` + `nbt` (Tier 0) | `save.encode_blob` / `decode_blob` (`MSAV1` CRC-32 + BLAKE3-256 + DEFLATE), `nbt.to_snbt` / `parse_snbt`. | Authenticated persistence for `JEIBMK02` (bookmarks/chains/favorites), `JEICFG01` (GUID hides/collapsible states), `JEISAV01` (7 inventory save states), plus SNBT bookmark import/export. |
| `packages/engine/gpu` (Tier 2) | `WireframeBuilder`, `push_line_box`, `push_chunk_border`, `ItemIconAtlas`. | `mods/jei/overlays.blood` emits `48 B` camera-relative `BeamSegment` records directly into `WireframeBuilder` (zero `glLineWidth` calls). |
| `kits/vanilla` + `ui` + `layout` (Tier 2) | `container_panel`, `mc_button`, `mc_tab`, `mc_checkbox`, `mc_slot`, `mc_tank_gauge`, `mc_list_well`, `mc_scrollbar`, `mc_tooltip`, `carve_left_panel`, `carve_right_panel`. | Replace raw `marrow.Ui` placeholder calls in `mods/jei/state.blood` with integer-snapped (`GL_NEAREST`, `radius_px = 0`) `VanillaTheme` light (`#C6C6C6`) and dark-slate (`#2D2F33`) widgets. |

### 2.2 Portable Pure-Blood Core Types & Entry Points (`blood 0.0.12` + `0.0.13` Compliant)

```blood
/// Transfer execution preset carried in `"marrow:recipe_transfer"` flags.
@derive(Copy, Eq)
pub enum TransferMode {
    CraftOne
    CraftStack
    CraftAllAvailable
    FillGhostPattern
}

/// Single bookmarked item, quota, or recipe-chain node inside a `BookmarkNamespace`.
@derive(Copy, Eq)
pub struct BookmarkEntry {
    pub key: u64
    pub target_count: i64
    pub pinned_recipe_id: u32
    pub group_id: u16
    pub flags: u16
}

/// Collapsible catalog variant family (`[N]` badge) backed by a flat CSR member slice.
@derive(Copy, Eq)
pub struct CollapsibleGroup {
    pub group_key: u64
    pub title_off: u32
    pub member_off: u32
    pub member_len: u16
    pub expanded: bool
}

/// Positioned node in the clean-room 4-pass Sugiyama layered-DAG recipe-tree modal.
@derive(Copy, Eq)
pub struct DagNode {
    pub key: u64
    pub recipe_id: u32
    pub runs: i64
    pub have_stock: i64
    pub missing_stock: i64
    pub layer: u16
    pub order: u16
    pub x_px: i32
    pub y_px: i32
}

/// Resolves a bookmark group's dependency tree against combined player + network stock.
pub fn solve_bookmark_group(
    solver: craft.AutocraftSolver,
    recipes: craft.RecipeIndex,
    tags: craft.TagStore,
    stock: [(u64, i64)],
    favorites: [(u64, u32)],
    goal_key: u64,
    target_count: i64,
    multiplier: u32,
    missing_only: bool,
) -> craft.CraftPlan

/// Emits frustum-culled `F7` yellow/red mob-spawn `X` segments with zero heap allocations.
@budget(max_heap_allocs: 0)
pub fn emit_f7_spawn_overlay(
    mut wf: gpu.WireframeBuilder,
    center_block: [i32; 3],
    radius_blocks: i32,
    night_threshold: u8,
    block_light: [u8],
    sky_light: [u8],
    spawnable_mask: [u64],
)
```

### 2.3 `MSAV1` Persistence Blobs, Wire Channels & Multi-Source Stock Flow

| Schema / Channel | Magic / Fingerprint | Payload & Backward-Compatibility Contract |
|---|---|---|
| `JEIBMK02` (`save.encode_blob`) | `0x4A45_4942_4D4B_3032u64` (`v2`) | Stores named namespaces, `BookmarkGroup` layout mode (row/column, collapsed), `BookmarkEntry` records, and `(output_key, recipe_id)` favorites. Auto-migrates `JEIBMK01` via `save.SchemaMigrator`; exports/imports human-readable SNBT via `nbt.to_snbt` / `nbt.parse_snbt_limited`. |
| `JEICFG01` (`save.encode_blob`) | `0x4A45_4943_4647_3031u64` (`v1`) | Stores `ResourceKey`-GUID hidden bitset/sorted vector, named `SubsetFilter` presets, `CollapsibleGroup` open/closed flags, search auto-focus preference, and persistent recent-item history ring. |
| `JEISAV01` (`save.encode_blob`) | `0x4A45_4953_4156_3031u64` (`v1`) | Stores 7 named full-inventory snapshots (`36` main/hotbar + `4` armor + `1` offhand + `"MCP1"` `ComponentInternTable` payload slice via `Inventory.serialize_bin`), capped at `1 MiB` total. |
| `"marrow:recipe_transfer"` | `JRT1` (`0x4A525431u32`) | Extends existing `flags: u16` bitmask backward-compatibly with `TRANSFER_FLAG_CRAFT_ALL` (`1 << 2`) and `TRANSFER_FLAG_GHOST_PATTERN` (`1 << 3`, routed to RS `encode_pattern` when a Pattern Grid is active). |
| `"marrow:jei_utility"` | `JUT1` (`0x4A555431u32`) | Fixed `24 B` client-to-server utility request (`TimeStep`, `ToggleRain`, `SetGamemode`, `Heal`, `SetMagnet`, `TrashAction`, `LoadSaveSlot` + payload stream). Server validates op/cheat permission before mutating world state, returning explicit `403` denial on unauthorized clients. |

**Multi-source stock subtraction & recursive craft chain (`Shift+C` / `Ctrl+Shift+C`):**
1. Build an arena-reused `available: Vec<(u64, i64)>` summing player `Inventory`, open container `Inventory`, linked Refined Storage `StorageNetwork.available`, and active Mekanism QIO `StorageLedger.available` (deduplicated by `ResourceKey`).
2. Compute requested output `need = target_count * multiplier` for `Shift+C`, or `max(0, target_count * multiplier - have_stock)` for `Ctrl+Shift+C` (craft-missing-only).
3. Run `AutocraftSolver.plan_with_favorites` to obtain `CraftPlan` (`steps`, `reserved_base`, `missing`, `total_energy`). Non-consumed tools/catalysts (`Ingredient.reusable == true`) stay at single-batch minimum requirement and are never consumed across chained steps.
4. Execute container transfers with a ramp-up crafting throttle (`1 -> 4 -> 16 -> 64` steps/tick) via `craft.CraftTask`, halting cleanly on inventory-full or missing tool durability.

### 2.4 Clean-Room 4-Pass Sugiyama Layered-DAG Layout & Native Minecraft UI Rules

- **4-Pass Pure-Blood DAG Layout (`mods/jei/ui_tree.blood`):**
  1. **Cycle removal:** DFS post-order reverses any back-edge in cyclic byproduct graphs (marking loop badges without infinite recursion).
  2. **Layer assignment:** Longest-path topological sink-to-source ranking places goal outputs at `layer = 0` and raw base ingredients at leaf layers.
  3. **Crossing minimization:** 4 top-down/bottom-up barycenter sweeps order sibling `DagNode` slots per layer deterministically.
  4. **Integer pixel placement:** Assigns `x_px`, `y_px` snapped via `kit_vanilla.snap_px` with `28px` orthogonal Manhattan bevel connectors.
- **Native Minecraft art form (mandatory):** Zero web-style rounded cards (`radius_px = 0` everywhere), zero smooth SDF pill switches, crisp `GL_NEAREST` 9-slice stone (`#C6C6C6`) and dark-slate (`#2D2F33`) panels, one recessed `mc_list_well` for Subsets and recipe rows, depressed bevel sprites for active Magnet/Trash/Bookmark buttons, and `1px` hard-shadow pixel typography.

### 2.5 Ranked Delivery Tiers (`P0` -> `P1` -> `P2`)

1. **`P0` (Core Crafting Powerhouse & Native Minecraft UI):**
   - `kit_vanilla` 9-slice overhaul of right catalog panel, left bookmark panel (`B` toggle), and recipe modal (`VanillaTheme` light/dark parity).
   - Named bookmark namespaces, collapsible `BookmarkGroup` folders, recipe-chain bookmarks (`A`, `Ctrl+A`, `Shift+A`), favorite recipe pinning (`Ctrl+Click` / `F`), and batch multipliers (`x1`, `x16`, `x64`, `Ctrl+Wheel`).
   - Live `AutocraftSolver` chain calculator subtracting combined stock (`Inventory` + RS + QIO), color-coded group subtotal tooltip (blue outputs, green base inputs, neutral intermediates), 4-mode `[+]` transfer, and 1-click recursive craft (`Shift+C` / `Ctrl+Shift+C`).
   - Extended `storage.parse_query` syntax + double-click search bar **Inventory Highlight Mode** + right-click clear + `Backspace`/`Alt+Left`/`Alt+Right` history navigation.
2. **`P1` (Modpack-Scale Organization, All Recipe Categories & Visual DAG):**
   - `CollapsibleGroup` inline `[N]` variant folding (16 dyed wool/terracotta, microblocks/covers, 40 potion/enchanted-book variants) with `JEICFG01`-persisted expand state.
   - `Subsets` hierarchical dropdown & `ResourceKey`-GUID hide manager with named visibility presets.
   - Fluid (`mB` tank gauges), Mekanism Chemical, Furnace Fuel (`mc_burn_flame`), Brewing, Enchanting, Smithing, Mob-Drop, Loot-Table, and Ore-Vein recipe tabs with `NC` catalyst and `chance_bps` `%` badges.
   - Clean-room 4-pass Sugiyama layered-DAG **Recipe-Tree Graph View** (`T` / `Shift+T`) with pan, integer zoom (`1x`/`2x`), run counts, and `total_energy` / base-material summary bar.
3. **`P2` (World Diagnostics & Pack-Dev Utility Suite):**
   - Server-authorized `UtilityBar` (`"marrow:jei_utility"`: forward-only Dawn/Noon/Dusk/Midnight time steps, Rain, Gamemode, Heal, depressed-bevel Magnet toggle, Trash cursor/`Shift` clear) + **7 named full-inventory Save States** (`JEISAV01`).
   - `F7` Mob-Spawn Light-Level `X` overlay (version-aware light rules, frustum/radius culled) and `F9` 3-mode Chunk / `16x16x16` Sub-Chunk / `3x3` Ore-Vein wireframe cages + `T` 3D nearby-container search via `gpu.WireframeBuilder`.

---

## 3. Parallel Builder Tracks & Acceptance Criteria

All three builder tracks compile concurrently using private `--db` directories (`%TEMP%\opencode\db-jei-7a`, `-7b`, `-7c`) and touch strictly disjoint source files prior to final `mods/jei/lib.blood` wiring.

### Track 7A: Shared Query Upgrade, Variant Folding & Recipe-Chain Solver Bridge (`P0` + `P1` Data)
- **Owned files:** `packages/game/storage/query.blood`, `packages/game/craft/autocraft.blood`, `mods/jei/catalog.blood`, `mods/jei/bookmarks.blood`.
- **Implementation contract:**
  - Extend `storage.parse_query` with `=`, `&`, `{...}`, `%tag`/`$tag`, `^color`, linear Thompson-NFA `r/.../` regex (capped at `256` NFA states, zero backtracking), `~nbt`, and item alias indexing; guard steady-state `entry_matches_query` with `@budget(max_heap_allocs: 0)`.
  - Implement `AutocraftSolver.plan_with_favorites` honoring pinned `(output_key, recipe_id)` entries while preserving `CRAFT_ERR_CYCLE`, `CRAFT_ERR_BUDGET`, and `CRAFT_ERR_OVERFLOW` safety bounds.
  - Implement `CollapsibleGroup`, GUID-keyed `SubsetFilter`, `BookmarkWorkspace` (named namespaces, `BookmarkGroup` folders, `Shift+A` chain expansion, `x1`/`x16`/`x64` multipliers, live stock subtraction across `Inventory` + RS + QIO), and `JEIBMK02` / `JEICFG01` `MSAV1` + SNBT import/export codecs (migrating `JEIBMK01` cleanly via `save.SchemaMigrator`).
- **Verification:** `blood test` + 10,000-case property fuzzing over malformed queries/regexes/SNBT/truncated `MSAV1` blobs, plus 15-tier multi-tag recipe-chain stock-subtraction tests in `marrow.SimHost`.

### Track 7B: Authentic `kit_vanilla` UI, Recipe Tabs, Layered-DAG Modal & Highlight Mode (`P0` + `P1` UI)
- **Owned files:** `mods/jei/state.blood`, `mods/jei/ui_overlay.blood`, `mods/jei/ui_tree.blood`, `mods/jei/tabs.blood`.
- **Implementation contract:**
  - Upgrade all panels, tabs, slots, scrollbars, and tooltips to `kit_vanilla` 9-slice stone/slate widgets snapped via `kit_vanilla.snap_rect`, emitting full semantic `UiNode` IDs for `packages/agent/agent`.
  - Render `[N]` collapsible cells, `Subsets` `mc_list_well` dropdown, `[★]` favorite toggle, keybind hint footer, Fluid (`mc_tank_gauge`) / Chemical / Fuel / Brewing / Enchanting / Loot / Mob-Drop tabs with `NC` and `%` badges, and 4-mode `[+]` transfer (`TransferMode`, including RS ghost-pattern encoding).
  - Implement double-click search bar **Inventory Highlight Mode** (`0x000000A8` dim veil + `1px` `#F2CF76FF` match border) and the clean-room 4-pass Sugiyama layered-DAG **Recipe-Tree Graph Modal** (`T` / `Shift+T`).
- **Verification:** `@budget(max_heap_allocs: 0)` assertions on `compute_panel_rects`, `compute_visible_range`, and highlight slot classification; property tests proving zero overlapping `DagNode` rectangles across 500 random DAGs; `SimHost` UI interaction tests.

### Track 7C: Utility Toolbar, 7 Save States & `F7`/`F9`/`T` World Wireframes (`P2`)
- **Owned files:** `mods/jei/utility.blood`, `mods/jei/overlays.blood`, `mods/jei/tests.blood`, `mods/jei/lib.blood`.
- **Implementation contract:**
  - Build responsive `UtilityBar` and `"marrow:jei_utility"` wire codec: forward-only world-time steps, rain, gamemode, heal, depressed-bevel magnet toggle, trash cursor/`Shift` bulk clear, and **7 renamable `JEISAV01` full-inventory save states**. Unauthorized client packets on non-op multiplayer return deterministic `403` rejection with zero world mutation or trap leak.
  - Build `overlays.blood` feeding `gpu.WireframeBuilder` at `@budget(max_heap_allocs: 0)` per frame after warm-up: `F7` yellow (`#F2CF76FF`) / red (`#F17471FF`) spawn `X` quads (`<= 7` block light on `1.7.10`, `0` on `1.21.1`/`26.1.2`, culled to active radius and blindness), `F9` 3-state chunk / `16x16x16` sub-chunk / `3x3` vein cages via `gpu.push_chunk_border`, and `T` nearby-container highlight cages.
- **Verification:** `401`/`403` unauthorized packet and malformed wire fuzz tests, 7-slot inventory + nested NBT round-trip tests, trap-isolation checks, and `WireframeBuilder` segment-count tests across `1.7.10` and `1.21.1` light rules.

### 3.1 Mandatory Headless E2E & Golden Screenshot Matrix (`tests/e2e`)

All tracks must pass end-to-end through compiled `marrow.dll`/`.dylib`/`.so`, `marrow-agent-core.jar`, and `pack.clot` via `packages/agent/agent` across `1.7.10`, `1.21.1`, and `26.1.2` (clean exit `0`, inspecting the `5x` diff PNG on every snapshot change, zero HTML/synthetic mockups):

| Golden PNG (`tests/e2e/snapshots/<ver>/`) | Required Real In-Game Keyframe Verification |
|---|---|
| `jei_bookmarks_chain.png` | Container screen open showing `kit_vanilla` right catalog with folded `[16]` wool badge, left `BookmarkGroup` recipe chain at `x16` multiplier subtracting live RS + player stock, and `[★]` pinned recipe modal. |
| `jei_recipe_dag_tree.png` | `T` layered-DAG Recipe-Tree Graph Modal open over a 4-tier processing + crafting chain displaying `NC` catalyst badge, `%` byproduct chance, `mB` `mc_tank_gauge`, `total_energy`, and missing-base summary. |
| `jei_highlight_subsets.png` | Double-click gold search highlight (`@mekanism \| #ingots -tin`) dimming non-matching chest/inventory slots, `Subsets` dropdown open with hidden-group indicator, and top-left `UtilityBar` + 7 save-state buttons. |
| `jei_world_f7_f9.png` | Night torch-lit terrain transition rendering `F7` yellow/red mob-spawn `X` markers alongside `F9` mode-2 chunk + `16x16x16` sub-chunk `WireframeBuilder` cages on vanilla Minecraft. |