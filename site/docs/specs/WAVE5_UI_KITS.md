# Wave 5 Specification: Composable UI Primitives & Shareable UI Kits

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).

Marrow separates **mechanism** (deterministic layout, rich text, single-draw-call GPU canvas, input routing, and agent telemetry) from **aesthetic policy** (shareable, SemVer-versioned Blood UI kits). Core runtime code never hardcodes a single visual theme into mod containers: a 10-line HUD mod stays effortless, while storage networks, multi-block tech machines, recipe browsers, and precision developer tools compose game-grade interfaces at zero per-frame heap allocation.

---

## 1. Three-Layer Architecture & Strict Package DAG

```
Tier 4 Mods      bloodstream · vitals · probe · siphon · showcase · third-party mods
                        │                       │
Tier 2/3 Kits    kits/vanilla            kits/studio            community .Kit packages
                 (9-slice MC containers) (oc-2 precision tools) (RPG, sci-fi, minimaps)
                        └───────────┬───────────┘
Tier 1 SDK                     marrow.Ui  (8 quick widgets + 12 orthogonal primitives)
                        ┌───────────┴───────────┐
Tier 2 Engine       packages/engine/ui (40 B instanced SDF/9-slice/item GPU canvas, 5 Z-layers)
                        │
Tier 0 Pure Blood   packages/engine/layout (flex/grid/virtual/anchors) · packages/core/text (rich §/UTF-8)
```

| Layer | Workspace Package(s) | Tier | `caps` | Responsibility |
|---|---|---|---|---|
| **1. Layout & Text** | `packages/engine/layout` (`layout`), `packages/core/text` (`text`) | **0** | `[]` | Pure-Blood flex/grid solver, O(1) virtual scroll, 9-point HUD anchors, exclusion-zone collision solver, critically-damped springs, `§`/hex rich text parser, word-wrap, UTF-8 cursor/selection state |
| **2. GPU & Input Runtime** | `packages/sdk` (`marrow.Ui`), `packages/engine/ui` (`ui`), `packages/engine/sys` (`gl_dispatch.c`) | **1–2** | `[]` | `40 B` `UiInstance` single-draw-call renderer, 3-unit multi-atlas (`uFontAtlas`, `uKitAtlas`, `uItemSheet`), 5 Z-layers, 32 scissor slots, focus/drag/slot mechanics, hovered-slot hotkey bus, semantic `UiNode` + screenshot region tree |
| **3. Shareable UI Kits** | `kits/vanilla`, `kits/studio`, external `kind: .Kit` | **2–3** | `[]` (`package.blood`) | Reusable, SemVer-resolved pure-Blood widget libraries compiled strictly against `marrow.Ui` + `layout` + `text`, with `.clot`-packed sprite sheets and user theme overrides (`auto` / `light` / `dark` / `high-contrast`) |

---

## 2. Layer 1 - Tier 0 Pure-Blood Layout & Typography (`packages/engine/layout`, `packages/core/text`)

Both packages have **zero OS/OpenGL/JVM dependencies** (`caps: []`) and enforce `@budget(max_heap_allocs: 0)` on per-frame solve and wrap paths via caller-owned scratch slices.

### 2.1 `packages/engine/layout` - Flex, Grid, Virtual Scroll, Springs & Exclusion Zones

- **Flex & 2D Grid Solver (`layout.FlexNode`, `layout.GridSpec`):**
  - `Axis.Row` / `Axis.Col` containers with `pad: Edges`, `gap: f32`, `align: Align`, `justify: Justify`, `grow: f32`, `shrink: f32`, `min_size`, and `max_size` (`4pt` base grid; `18pt` slot grid pitch for Minecraft containers).
  - `grid_cell(origin: (f32, f32), cols: u32, pitch_x: f32, pitch_y: f32, idx: u32) -> marrow.Rect` computes exact `9x3` inventories, `3x3` crafting matrices, and responsive multi-column card grids in O(1).
- **O(1) Virtual Scroll (`layout.VirtualWindow`):**
  - `virtual_slice(total_items: u32, row_pitch: f32, cols: u32, view_h: f32, scroll_y: f32) -> VirtualSlice` returns `(first_idx, end_idx, content_h, first_row_y)`. A 100,000-entry storage or recipe grid emits only the visible `~60–110` slots per frame (`< 15 us`, `0` heap allocs).
- **Critically-Damped Motion (`layout.Spring`):**
  - `spring_step(mut pos: f32, mut vel: f32, target: f32, omega: f32, dt: f32) -> f32` integrates an exact `dt`-independent critically-damped (`zeta = 1.0`) spring for drawer slides, tab indicator glides, and accordions. Snaps immediately when `Host.cfg("ui.reduced_motion", "false") == "true"`.
- **9-Point HUD Anchors & Screen Exclusion Zones (`layout.ExclusionTable`):**
  - **9-Point `Anchor` enum:** `.TopLeft`, `.TopCenter`, `.TopRight`, `.CenterLeft`, `.Center`, `.CenterRight`, `.BottomLeft`, `.BottomCenter`, `.BottomRight`.
  - Container screens (vanilla `GuiContainer` bounds reported by `host` plus any open Marrow container/drawer calling `Ui.region(id, rect, true)`) register up to **32 exclusion rects** per frame with priority tiers (`0 = ModalContainer`, `1 = SideDrawer`, `2 =PinnedOverlay`).
  - `solve_hud_rect(viewport: (f32, f32), anchor: Anchor, size: (f32, f32), margin: f32, excl: [ExclusionRect]) -> Option<marrow.Rect>` places HUD overlays (`Vitals`, WAILA/Jade top hover bar, recipe sidebars, minimaps) cleanly around open containers, nudging inward along the primary axis or returning `.None` (auto-fold) when occluded below `min_visible_w`.

### 2.2 `packages/core/text` - Rich Minecraft Spans, Word-Wrap & UTF-8 Editor

- **Rich Span Parser (`text.parse_rich`):** Zero-alloc iterator decoding legacy Minecraft `§0..§f` (16 canonical foreground colors + exact `(rgb & 0xFCFCFC) >> 2` shadow tones), `§l` (bold), `§o` (italic), `§n` (underline), `§m` (strikethrough), `§k` (deterministic frame-seeded obfuscated glyph scramble), `§r` (reset), and inline 24-bit `<#RRGGBB>` tags into `@derive(Copy)` `TextSpan` slices.
- **Proportional Word-Wrap & Fade (`text.wrap_spans`):** Greedy UTF-8 code-point line breaker using a `512`-entry `u8` glyph-advance table; supports crisp pixel wrapping for tooltips and **`16pt` linear trailing alpha fade** on single-line `studio` rows (never mid-word `Cata...` truncation inside narrow tiles).
- **UTF-8 Single-Line Editor (`text.EditState`):** Code-point-safe `cursor: u32` and `anchor: u32` byte offsets supporting `Left`/`Right`, `Ctrl+Left`/`Ctrl+Right` word jumps, `Home`/`End`, `Backspace`/`Delete`, `Ctrl+A`/`C`/`V`/`X` (via `CmdRing` `CMD_CLIPBOARD`), and optional numeric/hex validation predicates.

---

## 3. Layer 2 - Tier 2 GPU Canvas, Native Item Icons & Input Runtime (`packages/engine/ui`)

### 3.1 `40 B` `UiInstance` & `msys_gl_create_ui_vao` Delta (`+8 B` over Wave 2)

Upgrading `UiInstance` from `32 B` to **`40 B`** (all 6 vertex attributes 4-byte aligned) unlocks vertical/horizontal gradients, analytical drop shadows, single-quad GPU 9-slice sprites, scrolling tiled fluids, radial cooldowns, and 32 clip slots while keeping **one single `glDrawArraysInstanced` draw call** across the entire UI frame:

```blood
/// Exact serialized byte stride of one Wave 5 `UiInstance` record.
pub const UI_INSTANCE_BYTES: u64 = 40u64
/// Per-frame monotonic scissor clip table capacity (`uClips[32]`).
pub const MAX_CLIPS: u64 = 32u64

/// 40-byte GPU instanced quad record matching `msys_gl_create_ui_vao` 1:1.
@repr(C) @derive(Copy)
pub struct UiInstance {
    /// Logical GUI bounds `(x, y, w, h)` in top-left pixels (loc 0, offset 0..16).
    pub x: f32
    pub y: f32
    pub w: f32
    pub h: f32
    /// Normalized `0..65535` atlas UVs `(u0, v0, u1, v1)` (loc 1, offset 16..24).
    pub u0: u16
    pub v0: u16
    pub u1: u16
    pub v1: u16
    /// Primary / top-left packed LE `u8[4]` color (loc 2, offset 24..28).
    pub rgba0: u32
    /// Secondary / bottom-right gradient or glint tint LE `u8[4]` (loc 3, offset 28..32).
    pub rgba1: u32
    /// Corner radius in logical pixels (loc 4.x, offset 32).
    pub radius_px: u8
    /// Border thickness in `0.5px` units (`1 = 0.5px` hairline, `2 = 1.0px` bevel; loc 4.y, offset 33).
    pub border_px: u8
    /// Scissor slot index `0..31` in `uClips[32]` (loc 4.z, offset 34).
    pub clip_idx: u8
    /// Bits `0..2`: `RenderMode` (`0..6`); bits `3..7`: style flags (loc 4.w, offset 35).
    pub flags: u8
    /// Mode-specific parameters (9-slice insets, tile pitch/phase, shadow sigma, sweep; loc 5, offset 36..40).
    pub aux0: u8
    pub aux1: u8
    pub aux2: u8
    pub aux3: u8
}
```

- **`packages/engine/sys/c/gl_dispatch.c` exact 12-line delta:**
  - `msys_gl_create_ui_vao`: change stride `32 -> 40` on `loc 0..5`:
    - `loc 0`: `4 x GL_FLOAT` (`GL_FALSE`, stride `40`, offset `0`)
    - `loc 1`: `4 x GL_UNSIGNED_SHORT` (`GL_TRUE`, stride `40`, offset `16`)
    - `loc 2`: `4 x GL_UNSIGNED_BYTE` (`GL_TRUE`, stride `40`, offset `24`)
    - `loc 3`: `4 x GL_UNSIGNED_BYTE` (`GL_TRUE`, stride `40`, offset `28`)
    - `loc 4`: `4 x GL_UNSIGNED_BYTE` (`GL_FALSE`, stride `40`, offset `32`)
    - `loc 5`: `4 x GL_UNSIGNED_BYTE` (`GL_FALSE`, stride `40`, offset `36`)
  - `msys_gl_draw_ui_instanced`: change `instances_len / 32u -> instances_len / 40u` and `draw_count * 32u -> draw_count * 40u`.

### 3.2 Unified 3-Unit Multi-Atlas & 7 Fragment Modes (`UI_FSH`)

`flush_gpu` binds **three persistent textures** simultaneously (`unit 0 = uFontAtlas`, `unit 1 = uKitAtlas`, `unit 2 = uItemSheet`) so switching between panels, text, 9-slice sprites, fluid tanks, and 3D blocks never breaks instanced batching:

| `flags & 7` | Mode | `aux0..aux3` Meaning | Fragment Shader Behavior |
|---|---|---|---|
| `0` | `SDF_RECT` | `aux0`: fade-right `px` | Analytical rounded box SDF; interpolates `rgba0 -> rgba1` vertically (or horizontally if `FLAG_GRAD_H`); `FLAG_BORDER` strokes `0.5 * border_px` crisp ring |
| `1` | `GLYPH` | `aux0`: MSDF px-range (`0` = crisp nearest bitmap) | Samples `uFontAtlas` (unit `0`): Page 0 (`v < 0.5`) nearest pixel glyphs; Page 1 (`v >= 0.5`) `median(r,g,b)` MSDF anti-aliased `Inter`-metric glyphs; `FLAG_ITALIC` shears `x` in `UI_VSH` |
| `2` | `SPRITE_9SLICE` | `(slice_l, slice_t, slice_r, slice_b)` in logical `px` | Single-quad GPU 9-slice over `uKitAtlas` (unit `1`): maps corners `1:1` in texels via `uKitAtlasSize`, stretches edges 1D, stretches center 2D (`FLAG_TILE_CENTER` tiles center) |
| `3` | `SPRITE_TILED` | `(tile_w, tile_h, scroll_y, atlas_sel)` | Wraps `fract((vLocal + vec2(0, scroll_y)) / vec2(tile_w, tile_h))` inside `[u0..u1, v0..v1]` on `uKitAtlas` or `uItemSheet` for animated lava/water/chemical gauges |
| `4` | `ITEM_ICON` | `(glint_phase, alpha_mul, 0, 0)` | Samples `64x64` supersampled cell from `uItemSheet` (unit `2`); when `FLAG_GLINT` (`bit 4`) is set, composites dual-diagonal scrolling purple enchantment foil (`rgba1`) masked by icon alpha |
| `5` | `SDF_SHADOW` | `(sigma_px, spread_px, 0, 0)` | Analytical outer box-shadow `erfc`-approximated smoothstep falloff outside `sdRoundedBox` (zero multi-pass blur FBOs) |
| `6` | `COOLDOWN_SWEEP` | `(progress_0_255, 0, 0, 0)` | Clockwise `atan(p.x, -p.y)` pie-sector mask for native item cooldown overlays (`#FFFFFF80`) |

### 3.3 Crisp Dual-Page Typography (`uFontAtlas`, `512×512` `RGBA8`)

- **Page 0 (`y: 0..255`, Minecraft Pixel UI):** `32×16` grid of `16×16` cells (512 glyphs: ASCII, Latin-1, arrows, currency, and status glyphs). Ships with a built-in crisp `8×16` pixel bitmap so headless/`SimHost` boots with zero external files, and **automatically ingests Mojang's active resource-pack `textures/font/ascii.png`** (`host` uploads resource-pack changes on boot and `F3+T`), scanning per-glyph non-empty alpha columns for authentic variable-width kerning. `FLAG_TEXT_SHADOW` emits a paired background glyph at `(+1, +1)` tinted with `(rgb & 0xFCFCFC) >> 2`.
- **Page 1 (`y: 256..511`, Studio MSDF & Custom TTF UI):** Ahead-of-time pure-Blood TrueType (`cmap` / `hmtx` / `glyf`) SDF/MSDF baker in `packages/core/text` compiles the default `32px` `Inter`-metric UI font (or any kit's bundled `assets/<kit>/font.ttf` during `marrow fuse`) directly into `pack.clot` `SECT_TEX_ATLAS` (zero C FreeType dependency, with embedded fallback), supporting crisp `10..21pt` labels, `tabular-nums` right-aligned numeric columns, and constant `440` selection weight (zero horizontal glyph-width jitter on hover or active state).

### 3.4 Zero-Flicker Native Minecraft 3D Item, Block & Fluid Sheet (`uItemSheet`)

Capturing raw block atlas PNGs makes 3D blocks (Crafting Tables, Stairs, Chests, Mekanism Fission Casings) look like flat unlit wall textures. Marrow renders **100% authentic Minecraft items and 3D isometric blocks** with zero JNI/FFM upcalls and zero frame-0 flicker:

1. **Shared `1024×1024` FBO Sheet (`256` slots × `64×64` px = `2×` supersampled `32×32` icons):** `host` allocates `uItemSheet` once and publishes its GL texture ID and resource-pack generation counter in `HostFrame` Control Granule 1 reserved bytes (`0x0A8` `item_sheet_tex: u32`, `0x0AC` `item_sheet_gen: u32`).
2. **O(1) Open-Addressed LRU in `packages/engine/ui`:** `Ui.item` / `Ui.slot` hashes `(registry_id, meta_or_components_hash)` via `xxh64`.
   - **Cache hit (`>99.9%` of frames):** Emits one `ITEM_ICON` quad referencing the cached `(col, row)` cell + pure-Blood GPU overlays (enchant glint `FLAG_GLINT`, `2px` black-backed HSV durability bar, right-aligned stack count `"64"` / `"1.2k"`, radial cooldown sweep). **Zero JVM cost.**
   - **Cache miss (first sighting or `item_sheet_gen` bump on `F3+T`):** Allocates an LRU cell, queues `CMD_BAKE_ICON` (`slot_idx: u16`, `kind: u8` `[0 = Item3D, 1 = FluidStillSprite]`, `id_utf8`) onto `CmdRing`, sets `OUT_BAKE_ICONS` (`1u32 << 7`) in `HostFrame.out_flags`, and defers `flush_gpu` from `HOOK_HUD_2D` to `HOOK_FRAME_END`.
3. **Same-Frame Synchronous Bake in `host`:** Upon returning from `marrow_dispatch(..., HOOK_HUD_2D)`, if `(out_flags & OUT_BAKE_ICONS) != 0`, `host` binds `uItemSheet` FBO, invokes Minecraft's native `RenderItem` (`1.7.10`), `ItemRenderer.renderGuiItem` (`1.21.1`), or `GuiGraphicsExtractor` (`26.1.2`) (or blits the fluid's `TextureAtlasSprite`) into the target `64×64` viewport cell, restores the main FBO, and dispatches `HOOK_FRAME_END` where `flush_gpu` draws the complete UI. **Icons appear on frame 0 with zero pop-in.** Custom Blood items/fluids declared in `pack.clot` `SECT_TEX_ATLAS` blit directly in Blood without touching Java.

### 3.5 Five Z-Layers, Full Input/Focus Model & Hovered-Slot Hotkey Bus

- **5 Z-Order Buckets, 1 Draw Call:** `UiContext` buffers instances into 5 per-layer `Bytes` streams: `0 Bg`, `1 Base`, `2 Popover` (resets clip to full screen `uClips[0]`), `3 Drag` (cursor-held item stack), and `4 Tooltip` (deferred, clamped to `[4, 4, width - 8, height - 8]`, auto-flipped left of cursor near the right edge, `clip_idx = 0` so **tooltips are never clipped**). `flush_gpu` concatenates buckets `0..4` into one streaming VBO upload and executes **one** `msys_gl_draw_ui_instanced` call. Pointer hit-testing resolves top-down (`Popover -> Base`) so open dropdowns cleanly occlude underlying slots.
- **Keyboard Focus, Modifiers & Container Gestures:**
  - Drains `EventRing` (`EV_KEY`, `EV_CHAR`, `EV_MOUSE_BTN`, `EV_SCROLL`) with modifier mask (`MOD_SHIFT`, `MOD_CTRL`, `MOD_ALT`), `Tab` / `Shift+Tab` focus ring, 2D arrow-key grid traversal, and hover-dwell timers (`hover_secs: f32`).
  - Sets `OUT_CANCEL_EVENT` whenever `want_capture_mouse` or `want_capture_keyboard` (active `input` focus or open modal) is true, preventing `E` or `T` from leaking into Minecraft while typing in a search box.
  - Built-in container state tracks `cursor_stack: ItemView` and visited drag slots for **left-click pickup/swap**, **right-click half-split / place-one**, **`Shift+Click` quick-move**, **left-drag even split**, **right-drag paint-one**, **double-click gather**, **`1..9` hotbar swap**, and **`Q` / `Ctrl+Q` drop**.
- **Universal Hovered-Slot Hotkey Interception:** Every hovered `Ui.slot` records `ctx.hovered_ingredient: Option<HoveredItem>`. Any recipe or inspector mod calls `Ui.hovered_ingredient()` to intercept `R` (Recipes), `U` (Uses), or `A` (Bookmark) over **any** mod's container, machine tank, or sidebar slot with zero cross-mod imports.
- **100% Automatic Semantic UI Tree & Screenshot Regions:** `encode_tree_json` emits `gui_size`, `gui_scale`, `focused_id`, `hovered_ingredient`, `exclusions`, named `regions`, and all `UiNode` records (`id`, `role`, `owner_mod`, `layer`, `label`, `item_id`, `count`, `value`, `checked`, `enabled`, `focused`, `visible`, `bounds`). `packages/agent/agent` `GET /screenshot?region=<id>` crops PBO readback to the exact physical bounds of any panel or widget, and `POST /act` drives `click`, `slot_click` (`btn`, `shift`), `type_text`, `key`, and `hover` by `id`.

---

## 4. Exact Minimal `marrow.Ui` SDK Contract (`packages/sdk`)

All 8 Wave 1–4 convenience widgets remain **100% unchanged** for 10-line starter mods. Twelve orthogonal low-level composition primitives let Layer 3 UI kits build any game or studio interface in pure Blood with zero privileged hooks:

```blood
/// Extended semantic widget roles (appending `Slot`, `Popover`, `Tooltip`, `Region` to Wave 1–4 roles).
@derive(Copy, Eq)
pub enum UiRole { Panel, Tab, Button, Slider, Toggle, Text, Input, Plot, Slot, Popover, Tooltip, Region }

/// Z-ordered rendering and hit-testing layer within a single UI frame.
@derive(Copy, Eq)
pub enum UiLayer { Bg, Base, Popover, Drag, Tooltip }

/// Visual fill, border, 9-slice, tile, or shadow descriptor for `Ui.surface`.
@derive(Copy)
pub struct SurfaceStyle {
    pub mode: u8
    pub rgba0: u32
    pub rgba1: u32
    pub radius_px: u8
    pub border_half_px: u8
    pub uv: (u16, u16, u16, u16)
    pub aux: (u8, u8, u8, u8)
    pub flags: u8
}

/// Compact view of a Minecraft or Marrow item/fluid stack for `Ui.item` and `Ui.slot`.
@derive(Copy)
pub struct ItemView {
    pub id: str
    pub nbt_hash: u64
    pub count: u32
    pub max_damage: u32
    pub damage: u32
    pub cooldown01: f32
    pub glint: bool
    pub is_fluid: bool
}

/// Per-frame pointer and keyboard interaction snapshot returned by `Ui.sense`.
@derive(Copy, Eq)
pub struct Interaction {
    pub hovered: bool
    pub held: bool
    pub clicked: bool
    pub right_clicked: bool
    pub double_clicked: bool
    pub focused: bool
    pub hover_ms: u32
}

/// High-level container action emitted by `Ui.slot`.
@derive(Copy, Eq)
pub enum SlotAction {
    None
    PickupAll
    PickupHalf
    PlaceAll
    PlaceOne
    QuickMove
    HotbarSwap { bar_slot: u8 }
    Drop { full_stack: bool }
    Clone
}

/// Immediate-mode 2D UI service: 8 starter widgets + 12 orthogonal kit primitives.
pub service Ui {
    /// Draws a starter titled panel at `r` and returns `true` while open.
    fn panel(id: str, title: str, r: Rect) -> bool
    /// Draws a starter selectable tab at `r` and returns `true` when clicked.
    fn tab(id: str, label: str, active: bool, r: Rect) -> bool
    /// Draws a starter push button at `r` and returns `true` when clicked.
    fn button(id: str, label: str, r: Rect) -> bool
    /// Draws a starter numeric slider in `[lo, hi]` and returns its updated value.
    fn slider(id: str, label: str, val: f32, lo: f32, hi: f32, r: Rect) -> f32
    /// Draws a starter boolean toggle at `r` and returns its updated state.
    fn toggle(id: str, label: str, on: bool, r: Rect) -> bool
    /// Draws a starter text label at `(x, y)` with `0xRRGGBBAA` color `rgba`.
    fn text(id: str, content: str, x: f32, y: f32, rgba: u32)
    /// Draws a starter single-line UTF-8 text input at `r` and returns its string.
    fn input(id: str, val: str, r: Rect) -> str
    /// Draws a starter sparkline plot of `samples` inside `r`.
    fn plot(id: str, samples: [f32], r: Rect, rgba: u32)
    /// Emits a styled SDF box, border, drop shadow, 9-slice sprite, or tiled quad.
    fn surface(r: Rect, style: SurfaceStyle)
    /// Emits a styled glyph run on `font_page` (`0` pixel/`ascii.png`, `1` MSDF/TTF) and records `UiRole.Text`.
    fn glyph_run(id: str, content: str, x: f32, y: f32, font_page: u8, scale: f32, rgba: u32, flags: u8)
    /// Renders a cached 3D isometric item/block or fluid icon with glint, durability, count, and cooldown.
    fn item(id: str, stack: ItemView, r: Rect)
    /// Tags a named screenshot/semantic region and optionally registers a HUD exclusion rect.
    fn region(id: str, r: Rect, exclude_hud: bool)
    /// Pushes `layer` onto the per-frame Z-layer stack (`Popover` and `Tooltip` reset active clip to root).
    fn push_layer(layer: UiLayer)
    /// Pops the current Z-layer (including `begin_tooltip`) and restores the previous layer and clip.
    fn pop_layer()
    /// Intersects `r` with the active clip and activates one of the 32 monotonic GPU scissor slots.
    fn push_clip(r: Rect)
    /// Restores the previous scissor clip slot.
    fn pop_clip()
    /// Performs layer-aware hit-testing, focus traversal, and `UiNode` emission for custom kit widgets.
    fn sense(id: str, role: UiRole, label: str, r: Rect) -> Interaction
    /// Runs full Minecraft container slot gestures, registers hovered ingredient hotkeys, and emits `UiRole.Slot`.
    fn slot(id: str, stack: ItemView, r: Rect) -> SlotAction
    /// Returns the item or fluid currently hovered in any mod's `Ui.slot` this frame (for `R`/`U`/`A` hotkeys).
    fn hovered_ingredient() -> Option<ItemView>
    /// Pushes `UiLayer.Tooltip` (unclipped) and returns screen-clamped bounds anchored to the pointer; close with `pop_layer()`.
    fn begin_tooltip(id: str, w: f32, h: f32) -> Rect
}
```

---

## 5. Layer 3 - Shareable UI Kit Ecosystem (`kind: .Kit`)

### 5.1 Authoring, SemVer Resolution & Zero-Duplication Fusion

UI kits are ordinary Blood packages declared with `kind: .Kit` (or `kind: .Library` for headless utilities) in `marrow.blood`:

```blood
Mod {
    id: "marrow/kits/vanilla"
    name: "Marrow Vanilla UI Kit"
    version: "1.0.0"
    kind: .Kit
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud, .Assets]
    deps: []
}
```

- **Consuming a kit:** Any mod adds `deps: [Dep { id: "marrow/kits/vanilla", req: "^1.0" }]` in `marrow.blood` and imports `kit_vanilla`.
- **Zero-duplication `marrow fuse`:** `packages/core/manifest` resolves SemVer `^` / `~` / `>=` constraints across all mods in the pack, deduplicating shared `.Kit` dependencies into **one compiled module** (emitting no redundant `dispatch_hook` entry when `hooks` is empty) and packing every kit's `assets/<kit>/sprites.png` rects into the shared `512×512` `uKitAtlas` inside `pack.clot` (`SECT_TEX_ATLAS`), recording `marrow.lock` BLAKE3 digests. Incompatible major requirements fail fast at `marrow check` with `ManifestError.VersionConflict`.
- **Player Theme Token Overrides:** Kits resolve surfaces through a `@derive(Copy)` `ThemeMode` (`Host.cfg("ui.theme", "auto")` -> `.Light`, `.Dark`, `.HighContrast`). Baseline authored colors never silently mutate; `.HighContrast` activates only on explicit player or OS accessibility opt-in.

### 5.2 Official Kit 1: `kits/vanilla` (Modern Minecraft-Native Kit)

Built for inventories, crafting/tech machines, recipe browsers, and world-hover HUDs that feel **100% native alongside modern AE2, Refined Storage 2, JEI, Jade, and Mekanism**:

- **Dual Native Palettes:**
  - **Classic Light (`.Light`):** `#C6C6C6` beveled 9-slice panel (`4px` corner/bevel insets: `2px` `#FFFFFF` top-left highlight, `2px` `#555555` bottom-right shadow, `1px` `#000000` outer border), crisp `#404040` unshadowed header ink (Page 0 pixel font).
  - **Modern Dark Slate (`.Dark`):** `#2D2F33` panel body, `#454950` top-left highlight, `#17181B` bottom-right shadow, `#0A0B0D` outer border, `#E6E8EC` header ink.
- **Signature Widgets (`namespace kit_vanilla`):**
  - `window(id, title, w, h)` - centered 9-slice container panel registering an automatic HUD exclusion zone.
  - `item_slot(id, stack, x, y)` & `output_slot(id, stack, x, y)` - `18×18` (`26×26` large output) recessed `#8B8B8B` (`#1F2024` dark) slot with `1px` `#373737` top-left shadow, `1px` `#FFFFFF` (`#4A4D54` dark) bottom-right rim, `#FFFFFF80` hover veil, and full `SlotAction` handling.
  - `player_inventory(id, stacks: [ItemView; 36], x, y)` - single-call `162×76` (`9×3` storage + `4px` gap + `9×1` hotbar) inventory block.
  - `progress_arrow(id, pct, x, y)` & `flame_gauge(id, fuel01, x, y)` - masked directional crafting arrow and 14px fuel burn flame.
  - `fluid_tank(id, fluid: ItemView, mb: u32, cap_mb: u32, r)` / `energy_bar` / `chemical_gauge` - recessed gauge with animated `SPRITE_TILED` fluid/gas fill, crisp pixel graduation ticks, and comma-formatted `"12,400 / 16,000 mB"` rich tooltip on hover.
  - `side_config_cube(id, faces: [IoMode; 6], x, y) -> Option<(u8, IoMode)>` - unfolded 6-face (`Top`, `Left`, `Front`, `Right`, `Bottom`, `Back`) machine I/O configurator (`None`, `In` `#3B82F6`, `Out` `#F97316`, `Both` `#A855F7`, `Energy` `#22C55E`; left/right-click cycle, `Shift+Click` reset).
  - `vertical_tabs(id, labels: [str], active: u32, panel_r)` - attached left/right 9-slice machine tabs (`Main`, `Sides`, `Upgrades`, `Redstone`).
  - `rich_tooltip(id, lines: [str])` - authentic `#100010F0` tooltip box with `1px` inset `#5000FF50 -> #28007F50` vertical gradient frame on `UiLayer.Tooltip`.
  - `target_hud_bar(id, block: ItemView, title: str, subtitle: str, progress01: f32)` - **WAILA / Jade-style `Anchor.TopCenter` world-hover bar** showing the 3D isometric target block, harvest badge, live machine progress/tank mini-bar, and mod attribution, automatically shifting clear of open containers.

### 5.3 Official Kit 2: `kits/studio` (`oc-2` Precision Tooling Kit)

Built for `Bloodstream` (`B` shader drawer), `Vitals` (`F6`), `Probe` (`F8`), profilers, and creative authoring tools following `anomaly-design` `oc-2` rules:

- **Achromatic Luminance Ladder (Zero `#000000` Voids Inside Panels):** `bg-deep #080808`, `bg-base #161616F2`, `surface-1 #242424`, `surface-2 #2E2E2E`, `surface-3 #3A3A3A`; `0.5px` (`border_half_px: 1`) `#FFFFFF1A` panel borders and `#FFFFFF14` flush dividers; concentric `8 / 6 / 3 px` sharp-editorial radii; crimson `#DC1F3A` active marks, indigo `#3B5CF6` focus rings; Page 1 MSDF typography (`13pt` / `440` constant weight, `tabular-nums`, `16pt` linear row fade, 1-word labels, co-located icon-only triggers with tooltips).
- **Signature Widgets (`namespace kit_studio`):**
  - `edge_drawer(id, title, side, width, open)` - spring-animated left/right inspector drawer with automatic HUD exclusion registration and co-located `sliders` options trigger.
  - `recessed_tray(id, r)` - `surface-1` `3px`-padded tray (`radius: 6`) framing concentric `radius: 3` tiles with `2px` knockout gaps.
  - `inline_tabs(id, labels: [str], active: u32, r)` & `ghost_modes(id, modes: [str], active: u32, r)` - flat bare-row tab triggers (`h: 28`, no outer pill box) and whisper-ghost chart toggles (`h: 18`).
  - `metric_row(id, label: str, rest_val: str, hover_detail: str, r)` - calm compact figure at rest (`Cached 74.39%`), exact comma-formatted breakdown tooltip on hover.
  - `column_sparkline(id, samples: [f32], r)` & `share_bar(id, segments: [ShareSeg], r)` - zero-gridline `2px`-gap vertical bar strip (`1.0` peak vs `0.72` rest, dot-matrix headroom track) and semantic share bar (`largest -> smallest` | `45°` hatched unattributed | dot-matrix free).
  - `inspector_list(id, rows: [InspectorRow], scroll_y: f32, r)` - virtualized `28pt` list with **one priority-multiplexed `18pt` trailing slot** (status dot -> metric -> hover quick actions `Reload` / `Hide`).
  - `command_palette(id, mut query: str, items: [PaletteItem], open: bool)` - centered `UiLayer.Popover` `Ctrl+K` modal with instant trigram filtering, `↑/↓/Enter/Esc` traversal, and soft `SDF_SHADOW` elevation.

---

## 6. Wave 6 Parallel Builder Split & Real-Minecraft Visual Showcase Plan

Every Wave 6 track owns disjoint files, runs `blood --db <temp>/db-<track> test` in `< 10 ms` via `SimHost`, and merges cleanly without cross-track lock contention:

| Track | Exclusive Package / File Ownership | Key Verification & `@budget(max_heap_allocs: 0)` Gates |
|---|---|---|
| **W6-A: Layout & Text** | `packages/engine/layout/*`, `packages/core/text/*`, `workspace.blood` | Zero-alloc flex/grid/virtual-scroll property tests (100k rows), spring convergence, exclusion-zone collision non-overlap invariants, `§`/hex span parser + UTF-8 cursor fuzz tests |
| **W6-B: GPU Canvas & SDK** | `packages/sdk/lib.blood`, `packages/sdk/sim_host.blood`, `packages/engine/sys/c/gl_dispatch.c`, `packages/engine/ui/*`, `packages/core/wire/lib.blood` (`0x0A8..0x0AF`, `OUT_BAKE_ICONS`, `CMD_BAKE_ICON`) | `40 B` `UiInstance` binary layout tests, 5-layer single-draw-call concatenation, 32-slot clip intersection, tooltip screen-clamping, `SlotAction` drag-split state machine, `SimHost` parity |
| **W6-C: Host Icon Baker & Font Ingestion** | `host/*` (`ItemSheetBaker` across `1.7.10`, `1.21.1`, `26.1.2` + `ascii.png` resource listener), `packages/agent/agent/*` (`?region=` crop + `slot_click`) | Frame-0 zero-flicker `64×64` FBO bake of 3D `crafting_table` + enchanted pickaxe + `lava` sprite; `F3+T` generation invalidation; `/screenshot?region=` pixel-exact crop test |
| **W6-D: Manifest `.Kit` & `vanilla` Kit** | `packages/core/manifest/*` (`kind: .Kit`, SemVer solver), `kits/vanilla/*` | SemVer deduplication & conflict rejection tests; `SimHost` tests for `player_inventory`, `fluid_tank`, `side_config_cube`, `target_hud_bar`, and hovered-slot `R`/`U` hotkey capture |
| **W6-E: `studio` Kit & Mod Upgrades** | `kits/studio/*`, `examples/{vitals,probe,showcase}/*`, `mods/bloodstream/*` | `oc-2` token contrast/no-`#000`-void assertions; side-by-side `examples/showcase` screen (`F9`) exercising both kits simultaneously |

### Headless Keyframe Snapshot Matrix (`examples/showcase` via `tests/e2e`)

`examples/showcase` (`caps: [.Hud, .Input, .Assets]`, toggled via `F9` or `POST /act`) renders a deterministic split-screen showcase inside **real headless Minecraft (`1.7.10`, `1.21.1`, `26.1.2`)**:
1. **Left Pane (`kits/vanilla`):** Classic `#C6C6C6` + Dark-Slate `#2D2F33` machine container showing a 3D isometric `minecraft:crafting_table`, enchanted diamond pickaxe (`FLAG_GLINT` + durability bar), `64` iron ingots, animated tiled `lava` tank (`12,400 / 16,000 mB`), flame + arrow progress, unfolded 6-face `side_config_cube`, `9×3 + 9×1` player inventory, top-center Jade-style `target_hud_bar` shifted clear of the container exclusion rect, and an unclipped `#100010F0` rich tooltip.
2. **Right Pane (`kits/studio`):** `oc-2` `#161616` precision drawer (`recessed_tray`, `inline_tabs`, `column_sparkline` with dot-matrix headroom, `share_bar` with `45°` hatch, virtualized `inspector_list`, and open `command_palette` popover), captured as full-frame and `?region=` golden PNG snapshots with `5x` diff verification across all three Minecraft versions.