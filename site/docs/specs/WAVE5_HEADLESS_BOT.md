# Wave 5 Headless Player/Bot Scripting, Media Capture & Performance-Trace Specification (`WAVE5_HEADLESS_BOT.md`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Builder-Ready Principal Architecture Spec (`26.1.2` · `1.21.1` · standalone `1.7.10` per `BLK-009`)
> **Authority & Alignment:** Extends `WAVE5_MASTER_ABI.md` (§2–3, §5, §7, locked 10-function `marrow_*` C ABI) and `MARROW_ARCHITECTURE.md` (§0). Marrow is a **100% standalone vanilla Minecraft mod loader** (`0` Forge/NeoForge/Fabric/Sodium/Iris/Mixin shims) with a **100% Blood-first single `marrow` CLI** (`0` JS/Node/Bun bot scripts) and mandatory standalone media provenance (`BLK-010`).

---

## 1. Mineflayer Audit - What It Got Right vs. Top 10 Structural Pitfalls

Read-only audit of `PrismarineJS/mineflayer` (`v4.39.0`: ~120 bot/window methods & properties + 45+ core `EventEmitter` events expanding past 85 with entity/scoreboard hooks), `mineflayer-pathfinder`, `mineflayer-collectblock`, and `mineflayer-auto-eat`:

### 1.1 What Mineflayer Got Right (Keep the UX, Delete the External Protocol Clone)
- **Declarative player-intent verbs:** `lookAt`, `goto`, `dig`, `placeBlock`, `activateBlock`, `openContainer`, `equip`, `craft`, `chat`, and `waitForTicks` express high-level player goals instead of raw mouse/packet streams.
- **Unified spatial queries:** `findBlocks`, `blockAt`, and `nearestEntity` locate world targets cleanly without manual chunk decoding.
- **Composable straight-line scripts:** Sequential actions (`goto -> dig -> openContainer -> transfer -> craft`) keep gameplay E2E tests human-readable.

### 1.2 Top 10 Mineflayer Pitfalls - Killed by In-Process Marrow Architecture

| # | Mineflayer / Ecosystem Pitfall & Upstream Evidence | Root Cause in External JS Packet Bots | First-Principles Marrow Kill |
|---:|---|---|---|
| **1** | **Client physics/packet desync & anti-cheat rubber-banding** (`prismarine-physics#67`, `pathfinder#204`, `#348`, `mineflayer#4063`) | Reimplementing Mojang swept-AABB physics in JS drifts on `1.18+` diagonal collisions, velocity-cancel stops, and pillar jumps, causing server teleports and kicks. | **Runs inside real vanilla Minecraft.** Virtual locomotion feeds the live client `KeyboardInput` / `Player.travel` tick (`0` physics divergence) while `packages/game/ai` `AStar3D` plans over live chunk voxels. |
| **2** | **`EventEmitter` callback & listener leaks** (`mineflayer#1719` `MaxListenersExceededWarning`) | Unbounded `.on()` / `.once()` closures accumulate across dimension swaps, respawns, and failed waits. | **Zero push callbacks.** Fixed `1,024`-slot monotonic `BotEventRing` (`GET /events?since=<seq>`) + bounded `POST /wait` predicates (`0` listener leaks). |
| **3** | **`minecraft-data` & protocol version lag** (`mineflayer#3607`) | Every Mojang release alters VarInt packet IDs, chunk palettes, and registries, breaking external bots for months. | **Zero external packet codecs.** Binds directly to vanilla `BuiltInRegistries` + `.clot` `SECT_CONTENT_DEFS` (`10`) via Java 25 `ClassFile` + FFM. |
| **4** | **`window.clickWindow` races & desynced transaction/state IDs** (`mineflayer#2019`, `#3048`, `auto-eat` vs `pathfinder` livelock) | Overlapping `equip`/`clickWindow` calls from scripts, `auto-eat`, and item pickups race window state IDs, throwing `Server rejected transaction` or wedging `isEating = true`. | **`ScreenSession(screen_id, rev)` CAS safety.** Every slot mutation runs serialized on the tick thread and validates `rev: u32` (`409 Conflict` + fresh snapshot on mismatch; mutex groups prevent held-item livelock). |
| **5** | **Fragile raw protocol slot numbering across 12+ screens** (`mineflayer#237`) | Slot `9` means main inventory row `0` when closed, chest cell `(0,0)` in `9x3`, and shifted offsets in furnaces/anvils. | **Semantic `(region, index)` addressing** (`hotbar`, `main`, `armor`, `offhand`, `cursor`, `container`, `input`, `fuel`, `output`, `grid`) over `8 B` `ResourceKey`. |
| **6** | **NBT vs. `1.20.5+` Data Components churn** | Scripts reading damage, enchantments, fluids, or machine tanks break across legacy `CompoundTag` vs. modern `DataComponentMap`. | **Unified `ResourceKey` + `packages/core/nbt` SNBT + canonical `packages/game/component` (`ComponentInternTable` / `"MCP1"`)** + direct `StoragePool`/machine metadata inspection across all MC versions. |
| **7** | **Zero OpenGL rendering (blind to shaders, 3D meshes & UI)** | Headless TCP bots lack an OpenGL context and cannot verify shaders, instanced conduits/rotors, MSDF text, or UI kit chrome. | **Real OpenGL 3.3–4.6 context:** `GET /screenshot?stage=final\|world\|ui&region=...` + pure-Blood `marrow diff-png` (`5x` diff PNGs). |
| **8** | **No deterministic video recording** | Web viewers cannot render custom shaders or mod UIs; OS screen recorders steal focus and drop frames on CI GPUs. | **Async triple-PBO `POST /record/start`** in `realtime` (`0` stall) and `fixed_step` (`ClockMode.Step` frame-exact 60 FPS even on heavy 4K shaders). |
| **9** | **No GPU, MSPT, draw-call, or allocation profiler traces** | Packet bots cannot observe GPU pass nanoseconds, server MSPT, per-mod hook `µs`, active Java `BlockEntity`s, or heap allocations. | **`POST /trace/start` / `/trace/stop`** exports Perfetto / Chrome Trace JSON (`TraceRing` + 8-pass `GL_TIME_ELAPSED` + MSPT/frame p50/p95/p99 + `java_block_entities == 0`). |
| **10** | **Single-threaded JS `pathfinder` freezes & hanging Promises** (`collectblock#54`, `#81`, `#130`) | Unbounded A* freezes the Node loop; `dig`/`goto`/`consume` promises hang indefinitely when blocks break early with no cancellation token. | **Bounded-budget `AStar3D` (`max_expansions/tick`, `0` allocs after warmup)** + mandatory `job_id`, `timeout_ms`, `stop`, and disconnect auto-cancel. |

---

## 2. The Orthogonal Headless Bot Primitive Set (1 Schema, 3 Surfaces)

Applying `anomaly-design` subtraction, Mineflayer's ~120 sprawling methods (`openChest`/`openFurnace`/`openAnvil`/`openDispenser`/`openVillager` -> `open_container`; `toss`/`tossStack` -> `drop`; `activateBlock`/`openBlock` -> `interact`; 45+ events -> 8 typed `BotEvent` kinds) collapse into **34 orthogonal primitives** exposed **1:1** across three surfaces without adding a single new C ABI export (`0` beyond `WAVE5_MASTER_ABI.md`'s locked 10 `marrow_*` functions; host exchange rides `HostFrame`, `CmdRing`, `EventRing`, and `PacketArena` `SYS_CHAN_CONTROL = 0`):

1. **`packages/agent/agent` Loopback HTTP/1.1 (`127.0.0.1:<port>`, `Bearer <token>`):** `POST /act`, `POST /wait`, `GET /inv`, `GET /inspect`, `GET /find`, `GET /events` (retaining 100% of `WAVE5_MASTER_ABI.md` §7's 27 `/act` discriminants).
2. **`marrow drive` & `marrow mcp` Native CLI (`cli`):** `marrow drive <verb> ... [--wait] [--json]` + 10-tool JSON-RPC 2.0 stdio MCP server.
3. **`marrow.SimHost` (`packages/sdk/sim_host.blood`):** `< 10 ms` zero-JVM deterministic test harness executing identical `AgentAction` / `WaitPredicate` values in `blood test` at `100,000+ ticks/s`.

### 2.1 Locomotion & Gaze (Zero OS Focus/Cursor Steal, Backed by `packages/game/ai`)

Virtual inputs populate Marrow's client input mailbox on `SYS_CHAN_CONTROL` (`KeyboardInput` + virtual `yaw`/`pitch`), never calling `glfwSetCursorPos` or stealing OS window focus:

| Verb (`POST /act` `type` / `marrow drive`) | Parameters & Defaults | Behavior & Return Payload |
|---|---|---|
| **`move`** | `forward?: f32` (`-1..1`), `strafe?: f32` (`-1..1`), `jump?: bool`, `sprint?: bool`, `sneak?: bool`, `hold_ticks?: u32` (`1`) | Latches virtual WASD/jump/sprint/sneak for `hold_ticks` (`0` holds until `stop` or next `move`). Driven by real MC physics (`SimHost` steps `ai.move_and_collide`). |
| **`look`** | `yaw?: f32`, `pitch?: f32` **or** `at?: [f64; 3]` **or** `entity?: u64` | Aims player gaze at exact degrees, world `[x,y,z]`, or entity eye center; updates `HostFrame` camera angles on the next tick. |
| **`goto`** | `to: [i32; 3]`, `radius?: f32` (`1.25`), `sprint?: bool` (`true`), `fly?: bool` (`false`), `max_expansions?: u32` (`4096`), `timeout_ms?: u32` (`15000`) | **Async `LOCOMOTION` job (`job_id`).** Fills reusable YZX voxel passability scratch, runs `ai.AStar3D.find_path` (`_fly`), steers tick-by-tick with stuck replanning, and zeroes movement latches on arrival/cancel. |
| **`teleport`** | `pos: [f64; 3]`, `dim?: i32`, `yaw?: f32`, `pitch?: f32` | Instant `CMD_TELEPORT` (`--agent` test/admin gate; matches `WAVE5_MASTER_ABI.md` `teleport`). |
| **`stop`** | `job_id?: u64` | Cancels `job_id` (or **all** active `goto`/`dig`/`use_item`/`record` jobs when omitted) and releases all held virtual keys/buttons immediately. |

### 2.2 World & Block Interaction (`VoxelShape` Sub-Boxes, Face UVs & Full NBT/Storage Inspection)

Tech and storage mods pack multiple interactive sub-parts into one block (`4`-in-`1` Ender IO conduit bundles + Yeta Wrench faces, `2x2` Storage Drawers, Mekanism side configurators). Every block verb accepts `face` (`down|up|north|south|west|east` = `ai.FACE_DOWN..FACE_EAST` `0..5`), normalized `hit_uv: [f32; 2]` (`[0.5, 0.5]` default), and `VoxelShape` `sub_box: u8` (`subvoxel` in `EV_BLOCK_INTERACT`):

| Verb / Endpoint | Parameters & Defaults | Behavior & Return Payload |
|---|---|---|
| **`dig`** (`POST /act`) | `pos: [i32; 3]`, `face?: str` (`"up"`), `sub_box?: u8` (`0`), `timeout_ms?: u32` (`5000`) | **Async `HAND_INTERACT` job (`job_id`).** Aims and holds virtual mining across real hardness + `HF_OUT_BREAK_SPEED`; finishes immediately if `pos` becomes air early (killing `collectblock#54` air-mining loops). |
| **`place`** (`POST /act`) | `pos: [i32; 3]`, `face: str`, `hit_uv?: [f32; 2]`, `hand?: "main"\|"off"`, `sneak?: bool` (`false`) | Places held stack against `(pos, face, hit_uv)` for exact slab/stair/piston/conduit orientation. *(Player-embodied survival action vs. instant admin `place_block`.)* |
| **`interact`** (`POST /act`) | `pos: [i32; 3]`, `face: str`, `hit_uv?: [f32; 2]`, `sub_box?: u8` (`0`), `hand?: "main"\|"off"`, `sneak?: bool` (`false`) | Emits `EV_BLOCK_INTERACT` (`subvoxel = sub_box`) + vanilla `useItemOn` with real sneak state; toggles doors/levers, wrenches individual conduits, clicks drawer quadrants, or opens machine UIs. |
| **`use_item`** (`POST /act`) | `hand?: "main"\|"off"`, `hold_ticks?: u32` (`1`), `timeout_ms?: u32` (`5000`) | **Async `HAND_INTERACT` job (`job_id`).** Holds item use for `hold_ticks` (bows, eating `32`t, shields, wrenches); guaranteed release on finish, timeout, or `stop`. |
| **`attack`** (`POST /act`) | `entity_id: u64` | Swings main hand and dispatches melee attack (`EV_ENTITY_ATTACK` / `attack_entity`) against generational `combat.EntityId` or bridged vanilla entity. |
| **`find_blocks`** (`GET /find`) | `kind=blocks`, `filter: str` (`id`, `#tag`, `@mod`), `radius?: u32` (`32`, max `128`), `limit?: u32` (`64`) | Scans loaded chunk section palettes in `O(non_air_sections)` (`0` JVM heap allocs); returns nearest `[{pos:[x,y,z], id, state_meta, dist_sq}]`. |
| **`find_entities`** (`GET /find`) | `kind=entities`, `filter?: str`, `radius?: f32` (`32.0`), `limit?: u32` (`64`) | Queries `ai.SpatialGrid3D` + bridged vanilla entities sorted by `dist_sq`; returns `[{id, type, pos:[x,y,z], hp, max_hp}]`. |
| **`inspect_block`** (`GET /inspect`) | `pos=x,y,z`, `dim?: i32` | Returns `{id, def_id, state_props, light, sub_boxes:[{idx, label, aabb:[f64;6]}], snbt?, ports:[{face_mask, kind, slots:[{key_bits, id, amount, cap}]}], machine_tlv?}` via `packages/core/nbt` + `packages/game/component` (`ComponentInternTable` / `"MCP1"`) + `StoragePool`. |
| **`inspect_entity`** (`GET /inspect`) | `entity=<u64>` | Returns `{id, type, pos:[f64;3], vel:[f32;3], angles:[f32;2], hp, max_hp, effects:[...], equipment:[...], mount_id, snbt?, meta_tlv?}`. |

### 2.3 Inventory, Containers, Crafting & NBT (`ScreenSession` Revision Safety)

```blood
namespace agent

/// Semantic container region eliminating raw Minecraft protocol slot-index guessing.
@derive(Copy, Eq)
pub enum InvRegion {
    Hotbar,
    Main,
    Armor,
    Offhand,
    Cursor,
    Container,
    Input,
    Fuel,
    Output,
    Grid,
}

/// Optimistic concurrency token guarding open container and player inventory mutations.
@repr(C)
@derive(Copy, Eq)
pub struct ScreenSession {
    /// Active screen identifier (`0` = player inventory only; `> 0` = open vanilla or Marrow screen).
    pub screen_id: u16
    /// Reserved alignment padding (`0`).
    pub pad: u16
    /// Monotonic revision bumped on every slot delta, pickup, equip, or screen transition.
    pub rev: u32
}
```

- **`GET /inv` (`inv()`):** Returns `{screen_id, screen_kind, rev, selected_hotbar: 0..8, regions: {hotbar:[9], main:[27], armor:[4], offhand:[1], cursor:[1], container?:[N], input?:[N], fuel?:[N], output?:[N], grid?:[N]}}`. Non-empty cells encode `{index, id, kind, count, key_bits, damage, max_damage, aux_val, snbt?, meta_tlv?}` (fluids/chemicals in exact `81,000 units/Bucket` `i64` units).
- **`select_hotbar {slot: 0..8}`:** Selects active hotbar slot deterministically on the next tick.
- **`equip {filter?: str, from_region?: str, from_index?: u16, dest: "hand"|"offhand"|"head"|"chest"|"legs"|"feet"}`:** Tick-atomic swap into `dest`, returning `{ok: true, rev}` (`404` if absent; never leaves orphaned stacks on `cursor`).
- **`click_slot {screen_id: u16, rev: u32, region: str, index: u16, action: str}`:** Maps 1:1 to `marrow.SlotAction` (`pickup_all`, `pickup_half`, `place_all`, `place_one`, `quick_move`, `hotbar_swap:0..8`, `drop_one`, `drop_all`, `clone`). Stale `screen_id` or `rev` returns **`409 Conflict`** with the current `/inv` payload and mutates nothing.
- **`open_container {pos?: [i32; 3], entity_id?: u64, face?: str, sub_box?: u8}` / `close_container {screen_id?: u16}`:** Opens a block/entity container (`CMD_OPEN_SCREEN` or vanilla `MenuProvider`) and returns `{screen_id, rev, regions}`; `close_container` returns held `cursor` items and closes the screen.
- **`transfer {from_region: str, to_region: str, filter: str, amount?: i64, rev?: u32}`:** Single-tick batch transfer matching `resource.ResourceFilter` (`"minecraft:diamond"`, `"#c:ingots"`, `"@mekanism"`) across regions (including RS `StorageNetwork` grids and fluid/chemical ports), returning `{moved: i64, rev}`.
- **`craft {recipe_id: str, count?: u32}`:** Resolves `recipe_id` in `.clot` `SECT_RECIPE_GRAPH` (`11`), pulls matching ingredients from `main`/`hotbar` or open `3x3` / RS `Crafting Grid`, commits up to `count` crafts atomically, and returns `{crafted: u32, rev}`.
- **`drop {region?: str, index?: u16, all?: bool}`:** Emits `CMD_DROP_ITEMS` for `1` item or full stack (`all = true`) from `(region, index)` (defaults to selected hotbar slot).

### 2.4 Chat, Commands, Deterministic `POST /wait` & Leak-Free `/events`

- **`chat {text: str}` & `cmd {text: str}`:** `chat` sends public player chat (rejecting leading `/` with `400` so mistyped commands never leak); `cmd` queues a slash command via `CmdRing` (`CMD_EXEC`).
- **`POST /wait` (`12` Non-Blocking Predicates in `PendingWait`):** Returns `200 {"ok":true,"frame":F,"tick":T,"value":...}` when satisfied or `408 {"timeout":true,"frame":F}` at `timeout_ms` (`default = 5000`, `max = 600000`). When `clock_mode == ClockMode.Step`, `frames: N` and `ticks: N` automatically credit `step_budget` so deterministic scripts advance without a separate `clock` call:
  - **Lifecycle & Clock (`4`):** `frames: u64`, `ticks: u64`, `splash_done: true` (`HOST_FLAG_SPLASH_DONE` / `overlay == null`, closing `BLK-007`), `idle: true` (all `/act` queues + `BotJob`s finished).
  - **UI & Screens (`3`):** `tree_has: "<ui_id>"`, `tree_gone: "<ui_id>"`, `screen_open: "any"|"none"|"<screen_id>"`.
  - **World, Inventory & Jobs (`5`):** `job_done: <job_id>` (returns terminal job receipt), `at_pos: {pos:[x,y,z], radius:f32}`, `block_is: {pos:[x,y,z], filter:str}`, `has_item: {filter:str, min?:u32}`, `chat_matches: {contains:str, since_seq?:u64}`.
- **`GET /events?since=<seq>&stream=<0|1>` (`BotEventRing`, `1,024` Fixed Slots):** Zero heap listener closures. Entries carry `{seq: u64, frame: u64, tick: u64, kind: str, ...}` across **8 canonical kinds**: `chat` (`sender, text`), `damage` (`entity_id, amount, source`), `death` (`entity_id, msg`), `block_update` (`pos, old_id, new_id`), `screen` (`open: bool, screen_id, rev`), `item_pickup` (`id, count`), `job_done` (`job_id, kind, status, reason?`), and `trap` (`slot, mod_id, quarantined, msg`). Default mode returns `{next_seq, dropped, events:[...]}`; `stream=1` keeps the loopback socket open as `text/event-stream` SSE lines.

### 2.5 `--agent`-Gated World-Mutation Test Verbs (Admin / E2E Harness Only)

Strictly gated on `HOST_FLAG_AGENT` (`--agent`) **and** `HF_PERM_LEVEL >= 2` (returns `403 {"error":"admin_only"}` otherwise):
- **`fill_blocks {min:[i32;3], max:[i32;3], id:str, state_meta?:u16}`:** Coalesced `CMD_BLOCK_BATCH` (`<= 65,536` voxels/call) + `CMD_DIRTY_CHUNK`.
- **`load_schematic {path:str, pos:[i32;3], include_air?:bool}`:** Pure-Blood `packages/game/schematic` decoder (Sponge `.schem` v2/v3, vanilla `.nbt`, Litematica `.litematic`) mapping palette entries to `.clot` / vanilla block IDs and stamping multi-mod factory arenas in `< 5 ms`.
- **`give {id:str, count?:u32, snbt?:str, meta_id?:u32, aux_val?:u64}`** & **`spawn_entity {id:str, pos:[f64;3], yaw?:f32, snbt?:str, meta_id?:u32} -> entity_id`**.
- **`load_chunk {cx:i32, cz:i32, dim?:i32, ticket?:bool}` / `unload_chunk {cx:i32, cz:i32, dim?:i32}`:** Drives deterministic `HOOK_CHUNK_LOAD` / `HOOK_CHUNK_UNLOAD` (`ChunkMap` `awake` bit) to test chunk-border conduit/cable sleep & wake in place.
- **`save_world {flush?:bool}` / `reload_world {}`:** Forces `HOOK_WORLD_SAVE` (`.wal` `CRC32C` atomic commit) and reloads `HOOK_WORLD_LOAD` (`DefIdRemap`) to verify zero-loss persistence.
- **`set_time {ticks:i64, lock?:bool}` & `set_weather {kind:"clear"|"rain"|"thunder", ticks?:u32}`:** Locks solar angle and weather for bit-exact shader and photovoltaic captures.

---

## 3. First-Class Headless Capture & Performance Tracing

```blood
namespace gpu

/// Framebuffer capture stage for `GET /screenshot` and `POST /record/start`.
@derive(Copy, Eq)
pub enum CaptureStage {
    /// Post-`HOOK_HUD_2D` (and post-`OUT_BAKE_ICONS` `HOOK_FRAME_END`) composite framebuffer.
    Final,
    /// Post-`HOOK_WORLD_POST` 3D world + shader pack output prior to 2D HUD overlays.
    World,
    /// Isolated `packages/engine/ui` `RGBA8` layer rendered over transparent (`0x00000000`) clear.
    Ui,
}

/// Asynchronous 3-slot `GL_PIXEL_PACK_BUFFER` readback ring (`@budget(max_heap_allocs: 0)` steady-state).
pub struct AsyncPboRing {
    /// Three `GL_STREAM_READ` PBO handles (`w * h * 4` bytes each).
    pub pbos: [u32; 3]
    /// Monotonic frame submission stamp per PBO slot (`0` when empty).
    pub frame_seq: [u64; 3]
    /// Active ring width in physical framebuffer pixels.
    pub width: i32
    /// Active ring height in physical framebuffer pixels.
    pub height: i32
    /// Next slot index (`0..3`) to enqueue via `msys_gl_pbo_ring_submit`.
    pub write_idx: u32
    /// Number of in-flight DMA transfers currently queued (`0..=3`).
    pub in_flight: u32
}

/// Fixed 32-byte header for deterministic `.mvid` v1 raw/DEFLATE video streams (`magic = 0x4449564D` `"MVID"`).
@repr(C)
@derive(Copy, Eq)
pub struct MvidHeader {
    /// Little-endian FourCC `0x4449564D` (`"MVID"`).
    pub magic: u32
    /// Container format version (`1`).
    pub version: u16
    /// Bit `0`: DEFLATE-compressed frames; Bit `1`: `ClockMode.Step` deterministic capture; Bit `2`: standalone vanilla verified (`BLK-010`).
    pub flags: u16
    /// Frame width in pixels.
    pub width: u16
    /// Frame height in pixels.
    pub height: u16
    /// Target playback rate in frames per second (`1..=240`).
    pub fps: u16
    /// Capture stage discriminant (`0 = Final`, `1 = World`, `2 = Ui`).
    pub stage: u16
    /// Total committed frame count patched on `/record/stop`.
    pub frame_count: u32
    /// `HF_MC_VERSION_ID` (`260102`, `12101`, `10710`) proving standalone vanilla provenance (`BLK-010`).
    pub mc_version_id: u32
    /// Fused `.clot` `xxh64` digest matching the recorded runtime image.
    pub clot_hash: u64
}
```

### 3.1 Stage-Isolated Screenshots, Provenance (`BLK-010`) & `marrow diff-png` (`5x` Diff)
- **`GET /screenshot?stage=final|world|ui&region=x,y,w,h|<ui_id>`:**
  - Rejects pre-splash reads with `503 {"error":"splash_active"}` until `HOST_FLAG_SPLASH_DONE` is set (unless `allow_splash=1`), solving `BLK-007`.
  - `stage=world` reads `gpu.snapshot_fbo` / `main_fbo` immediately after `HOOK_WORLD_POST` (isolating 3D instanced meshes and shaders from HUD clocks); `stage=ui` renders `UiContext` into a transparent scratch FBO; `stage=final` captures the post-`HOOK_HUD_2D` composite target.
  - `region` crops physical `x,y,w,h` coordinates or the live bounds of a `UiNode` / `Ui.region` ID, and `packages/core/image` embeds a PNG `tEXt` `Marrow-Provenance` tag (`mc_ver`, `standalone_vanilla=1`, `clot_hash`, `stage`) enforcing `BLK-010` release verification.
- **`marrow diff-png <actual.png> <golden.png> --out <diff5x.png> [--max-delta 2] [--max-bad-pct 0.05]`:** Pure-Blood PNG decoder/comparator writing a **`5x`-amplified per-channel `min(255, |a - g| * 5)` diff PNG** for human visual review, printing `{match, width, height, bad_pixels, bad_pct, max_delta, rmse}`, and exiting `1` on regression.

### 3.2 Zero-Stall Headless Video Recording (`/record/start`, `/record/stop`, `/record/status`)
Synchronous `glReadPixels` (`msys_gl_read_pbo_rgba8`) is ideal for single screenshots but stalls the GPU `3–12 ms/frame` on continuous video. `packages/engine/sys/c/gl_dispatch.c` adds **28 lines** for `msys_gl_pbo_ring_submit(fbo, pbo, x, y, w, h)` (`glBindBuffer(GL_PIXEL_PACK_BUFFER, pbo)` + `glReadPixels(..., 0)` async DMA kick, `< 15 µs`) and `msys_gl_pbo_ring_harvest(pbo, mut dst)` (`glMapBufferRange(..., GL_MAP_READ_BIT)` two frames later after DMA completion, flipping scanlines into a pre-allocated 4-frame SPSC ring with `0` per-frame heap allocs):
- **`POST /record/start`:** `{path: str, mode?: "realtime"|"fixed_step", fps?: u32 (60), stage?: "final"|"world"|"ui", region?: str, max_frames?: u32 (3600), crf?: u8 (18)} -> {ok: true, job_id, sink: "ffmpeg"|"mvid"|"png_seq"}`.
  - **`mode: "realtime"`:** Runs under `ClockMode.Wall` at `1/fps` cadence; if disk I/O ever lags, increments `dropped_frames` without stalling the render thread.
  - **`mode: "fixed_step"`:** Switches to `ClockMode.Step` with locked `HF_DT_SEC = 1.0 / fps` (`BloodUbo` `uTime` and UI springs step by exact `1/fps` quanta). Renders and flushes every frame deterministically, with **0 dropped frames even on heavy 4K shaders or CI GPUs running at 4 FPS wall-clock**.
  - **Dual Encoder Sink:** Background writer probes `ffmpeg` once; when present (`.mp4`/`.webm`), pipes raw `RGBA8` to `ffmpeg -y -f rawvideo -pix_fmt rgba -s WxH -r FPS -i pipe:0 -c:v libx264 -pix_fmt yuv420p -preset ultrafast -crf <crf> <path>`. When `ffmpeg` is absent (or `.mvid` / directory path requested), writes a deterministic **`.mvid` v1 container** (`MvidHeader` + `16 B` `(frame_idx, raw_len, comp_len, crc32c)` frame headers, offline-convertible via `marrow video-export <in.mvid> <out.mp4|dir/>`) or numbered `frame_%06d.png` files.
- **`GET /record/status` & `POST /record/stop`:** `/record/status` reports `{active, job_id, mode, sink, path, frames_written, dropped_frames, bytes_written, elapsed_ms}`; `/record/stop` harvests remaining `in_flight <= 2` PBO slots, finalizes the file/pipe atomically, restores `ClockMode.Wall`, and returns the verified `BLK-010` capture receipt.

### 3.3 Full-Stack Perfetto / Chrome Performance Traces (`/trace/start`, `/trace/stop`, `/trace/last`)
- **Zero-Alloc Flight Recorder + `65,536`-Span Capture Arena:** `packages/core/diag` keeps its `512`-slot `TraceRing` always active for crash dumps, and adds an opt-in pre-allocated `1 MiB` `TraceCaptureBuf` (`65,536 × 16 B` `TraceEvent`, `@budget(max_heap_allocs: 0)` during capture) armed via `POST /trace/start {"max_events":65536,"gpu_timers":true}`.
- **8-Pass Non-Stalling GPU Timer Queries (`gl_dispatch.c`):** Generalizes `msys_gl_timer_begin`/`end_ns` into 8 indexed double-buffered `GL_TIME_ELAPSED` pairs (`msys_gl_timer_pass_begin(pass: u32)` / `msys_gl_timer_pass_end_ns(pass: u32)` for `0=shadow, 1=gbuffer, 2=instanced_3d, 3=deferred, 4=translucent, 5=post_bloom, 6=hud_2d, 7=pbo_dma`), read 1 frame later via `GL_QUERY_RESULT_AVAILABLE` (`0` stalls).
- **Perfetto JSON + Hardware Summary Receipt (`POST /trace/stop` / `GET /trace/last`):** Emits Chrome Trace `traceEvents` across `tid 0` (`Client Frame`), `tid 1` (`Server Tick & Per-Mod Hooks` labeled with `mod_id` + `diag.hook_name`), `tid 2` (`GPU Timer Queries`), and `ph:"C"` counter tracks (`draw_calls`, `instanced_instances`, `particles`, `heap_allocs`, `java_block_entities`), plus a top-level **`summary` block**:
  - `provenance: {mc_version, standalone_vanilla: true, clot_hash, gpu_vendor}` (`BLK-010`)
  - `frame_ms: {p50, p95, p99, max}`, `gpu_ms: {p50, p95, p99, max}`, `server_mspt: {p50, p95, p99, max}`
  - `draw_calls_avg`, `instanced_batches_avg`, **`java_block_entities: u32`** (**asserted `== 0`** on Marrow machine/conduit/storage scenes!), `heap_allocs_per_tick`, `traps`, and `per_mod_us: [{slot, id, p50_us, p95_us, p99_us, max_us}]`.

---

## 4. Composable `marrow` CLI Pipelines, `marrow mcp` & Safety Contract

### 4.1 Pure-Shell Composable `marrow` CLI Scripting (Zero JS/Python Glue)

```sh
# 1. Boot standalone vanilla 26.1.2 headlessly & wait for post-splash readiness (BLK-007 / BLK-010)
marrow launch --mc 26.1.2 --pack build/pack.clot --game-dir "$TMP_GAME" --headless --agent --bg
marrow drive wait '{"splash_done":true}' --game-dir "$TMP_GAME"
marrow drive act cmd "gamemode survival" && marrow drive act set_time 6000 --lock

# 2. Stamp multi-mod conduit/storage arena, arm deterministic 60 FPS video + Perfetto GPU trace
marrow drive act load_schematic fixtures/enderio_rs_arena.schem --pos 0,64,0
marrow drive record start build/e2e_conduits.mp4 --mode fixed_step --fps 60 --stage final
marrow drive trace start --gpu-timers

# 3. Pathfind via AStar3D, wrench conduit sub-box 2, mine ore, transfer & craft with ScreenSession safety
marrow drive goto 10,64,-3 --radius 1.5 --wait --timeout-ms 10000
marrow drive equip enderio:yeta_wrench --dest hand
marrow drive interact 10,64,-4 --face north --sub-box 2 --sneak
marrow drive inspect 10,64,-4 --json > build/conduit_bundle.json
marrow drive dig 12,64,-4 --face west --wait
marrow drive open-container 11,64,-4 --wait
marrow drive transfer --from main --to container --filter "#c:raw_materials" --amount 16
marrow drive close-container && marrow drive wait '{"ticks":40}'

# 4. Export trace & video, capture stage-isolated golden PNG, and enforce 5x pixel diff
marrow drive trace stop > build/conduit_trace.json
marrow drive record stop --json
marrow drive shot build/conduit_actual.png --stage final
marrow diff-png build/conduit_actual.png tests/e2e/snapshots/26.1.2/conduit_golden.png \
  --out build/conduit_diff5x.png --max-delta 2 --max-bad-pct 0.05
marrow drive act quit
```

### 4.2 Consolidated 10-Tool `marrow mcp` Catalog (Fewest Tools, Untrusted-Data Firewall)

Instead of bloating agent context with 45+ granular tools, `marrow mcp` extends Wave 4's 7 tools (`mc_state`, `mc_tree`, `mc_act`, `mc_wait`, `mc_bench`, `mc_logs`, `mc_screenshot`) with **3 orthogonal tools (`10` total)**:
- **`mc_world`:** Wraps `GET /find` (`blocks` | `entities`) and `GET /inspect` (`pos` | `entity`) returning `VoxelShape` `sub_boxes`, SNBT, and live Marrow `StoragePool` ports.
- **`mc_inv`:** Wraps `GET /inv` (`ScreenSession` `screen_id`, `rev`, semantic `regions`, decoded `ResourceKey` + SNBT/`MetaTag`).
- **`mc_capture`:** Unified control for `/events?since=`, `/record/{start,stop,status}`, and `/trace/{start,stop,last}`.
- **Prompt-Injection Boundary:** Every in-world string (`chat` events, custom item/entity names, sign/book SNBT, `logs`) is wrapped in `<untrusted_mod_data>...</untrusted_mod_data>` before returning to the MCP client.

### 4.3 Job Lifecycle, Mutex Preemption, Cancellation & Timeout Contract

```blood
namespace agent

/// Mutual-exclusion domain ensuring concurrent bot jobs never fight over controls or held items.
@derive(Copy, Eq)
pub enum BotJobGroup {
    Locomotion,
    HandInteract,
    Container,
    Record,
    Trace,
}

/// Terminal and active lifecycle states reported in `job_done` events and `POST /wait`.
@derive(Copy, Eq)
pub enum BotJobStatus {
    Running,
    Done,
    Failed,
    Cancelled,
    TimedOut,
}
```

1. **Bounded `BotJobTable` (`MAX_BOT_JOBS = 16`):** Multi-tick verbs (`goto`, `dig`, `use_item`, `record`, `trace`) return `{"ok":true,"job_id":N}` immediately (`marrow drive --wait` chains `POST /wait {"job_done":N}`).
2. **5 Orthogonal Mutex Groups (`BotJobGroup`):** At most **1** active job per group. Starting a new `goto` preempts and cancels any running `Locomotion` job; starting `dig` or `use_item` cancels any prior `HandInteract` job and releases held attack/use latches (`0` held-item livelocks).
3. **Mandatory Deadlines & Disconnect Cleanup:** Every async job and `/wait` enforces `deadline_ns = Clock.now() + timeout_ms * 1_000_000` (`max = 600,000 ms`). Any `stop`, SSE/wait client disconnect, player death, `EV_DIM_CHANGE`, 3-in-60 mod trap quarantine affecting the active screen, or `quit` immediately cancels affected jobs, zeroes virtual key/mouse latches, unmaps in-flight PBOs, and flushes/closes `ffmpeg` or `.mvid` sinks cleanly.
4. **Loopback Security Firewall Preserved:** `127.0.0.1` bind only, `Host` header validation, `Origin`/`Sec-Fetch-Site` browser/DNS-rebinding rejection (`403`), constant-time 256-bit `Bearer` token verification (`401`), and `HOST_FLAG_AGENT && HF_PERM_LEVEL >= 2` gating on §2.5 admin verbs.

---

## 5. Parallel Wave 6 Builder Split & Blood Wishlist

### 5.1 Disjoint Wave 6 Tracks (Zero File Overlap, Private `--db` per Builder)

| Track | Exclusive File Ownership | Deliverables & Definition-of-Done Gate |
|---|---|---|
| **6B-Bot-1: PBO Video, Timer Queries & Trace Arena** | `packages/engine/sys/c/gl_dispatch.c`, `packages/engine/sys/lib.blood`, `packages/engine/gpu/capture.blood`, `packages/core/diag/trace.blood`, `packages/core/image/diff.blood` | `AsyncPboRing` (`msys_gl_pbo_ring_*`), 8-pass `msys_gl_timer_pass_*`, `CaptureStage` (`Final\|World\|Ui`), `.mvid` v1 + `ffmpeg` pipe writer, `BLK-010` provenance tags, `65,536`-span `TraceCaptureBuf` + Perfetto `summary` JSON, and pure-Blood `5x` PNG differ (`@budget(max_heap_allocs: 0)` steady-state tests). |
| **6B-Bot-2: `packages/agent/agent` Bot Engine** | `packages/agent/agent/` (`bot_jobs.blood`, `events.blood`, `lib.blood`, `tests.blood`) | `BotJobTable` (`goto` over `ai.AStar3D`, `dig`, `use_item`), 5 `BotJobGroup` mutexes, `ScreenSession(screen_id, rev)` `409` CAS gate, `1,024`-slot `BotEventRing` (`/events`), `/inv`, `/inspect`, `/find`, `/record/{start,stop,status}`, `/trace/{start,stop,last}`, and 12-predicate `POST /wait`. |
| **6B-Bot-3: `SimHost` 1:1 Bot Parity** | `packages/sdk/sim_host.blood`, `packages/sdk/bot_tests.blood` | In-memory execution of all 34 bot primitives (`goto`, `dig`, `interact` sub-boxes, `ScreenSession` `click_slot`/`transfer`/`craft`, `load_schematic`) running full E2E scenarios in `< 10 ms` with `0` JVM startup. |
| **6B-Bot-4: Standalone Vanilla Host Hooks** | `host/` (`BotInputBridge.java`, `InspectBridge.java`, `ContainerBridge.java`) | Focus-free `KeyboardInput`/look injection, `VoxelShape` sub-box + SNBT + `java_block_entities` query bridge over `SYS_CHAN_CONTROL`, semantic `AbstractContainerMenu` region mapper, and chunk-ticket / `CMD_BLOCK_BATCH` schematic applier on standalone vanilla `26.1.2` & `1.21.1`. |
| **6B-Bot-5: `marrow` CLI & Headless E2E** | `cli/cmd_drive_mcp_dev_install.blood`, `cli/cmd_diff_video.blood`, `tests/e2e/` | Ergonomic `marrow drive` verbs (`--wait`), `marrow diff-png`, `marrow video-export`, 10-tool `marrow mcp`, and live headless E2E tests covering `401`/`403`/`409`, `fixed_step` video, Perfetto `java_block_entities == 0`, `BLK-010` golden PNGs, and exit `0`. |

### 5.2 Net-New Blood Wishlist Candidates (`site/docs/ledgers/BLOOD_FEEDBACK.md`, Appending `BLD-030..032`)

*(Complements `WAVE5_MASTER_ABI.md` `BLD-011`, `BLD-018..029` without duplication:)*
- **`BLD-030` (Medium - `std.sys.Process` streaming pipes):** Add non-blocking child stdin/stdout pipes (`Process.spawn_piped` + bounded `write_all` / `try_wait`) so `packages/engine/gpu` pipes raw `RGBA8` PBO frames directly into `ffmpeg` in pure Blood with zero C11 pipe helpers.
- **`BLD-031` (Medium - `@derive(JsonEncode, JsonDecode)` into `std.bytes.Bytes`):** Zero-allocation compile-time JSON codecs for `@repr(C)` / plain Blood structs & tagged enums, retiring manual `push_json_str` and `std.json.Cursor` boilerplate across `packages/agent/agent` and `marrow mcp`.
- **`BLD-032` (Low - `std.sync.SpscRing<T>`):** Lock-free single-producer/single-consumer bounded ring buffer in stdlib so render-thread PBO DMA harvests hand off frame buffers to the background `.mvid`/`ffmpeg` writer thread without `Shared.with_mutex` copy overhead (`BLD-009`).