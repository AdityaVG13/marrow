# Wave 5 Architecture - Entities, Weapons, Armor, Combat, Loot & Progression

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Builder-Ready Principal Architecture Spec (`1.7.10` · `1.21.1` · `26.1.2`)
> **Design Mandate:** Fewest orthogonal primitives (`anomaly-design`), zero per-entity/per-item Java subclass explosion, `@budget(max_heap_allocs: 0)` SoA hot paths, strict package DAG (`Tier(dep) < Tier(pkg)`), and locked 10-function `marrow_*` C ABI.

---

## 0. First-Principles Subtraction Summary

Legacy mod loaders turn every mob, projectile, modular tool, enchantment, potion, and loot rule into Java class hierarchies, `SynchedEntityData` reflection keys, per-tick `DataComponentMap` / `NBTTagCompound` clones, and Mixin priority roulette. Marrow collapses all nine subsystems into **four orthogonal primitives**:

1. **Five fixed Java proxy classes (`MarrowProxyEntity`, `MarrowProxyProjectile`, `MarrowProxyItem`, `MarrowProxyArmor`, `MarrowProxyEffect`):** Zero per-content Java subclasses; `.clot` `SECT_BIN_TABLES` drives cross-version registration at boot.
2. **100% SoA `EntityWorld` + bytecode `AiBrain` in `packages/game/ai`** *(originally drafted in retired `packages/game/sim`)*: Generational `EntityId(u64)` handles, flat intrusive mount trees, dirty-bit batched `CMD_ENTITY_SYNC`, and zero-allocation utility/behavior-tree ticking.
3. **Two-plane `packages/game/component` (`ComponentInternTable` / `"MCP1"`) item state (`meta_id: u32` + `aux_val: u64`):** Content-addressed immutable part/module archetypes (`O(1)` Tinkers'/MekaSuit stat & trait lookup) separated from high-frequency mutable scalars (FE energy, heat, charge, durability).
4. **Virtual `.clot` datapack synthesis (`1.21.1` / `26.1.2`) + direct registry synthesis (`1.7.10`):** One declarative Blood table compiles AOT during `marrow fuse` into both compact binary runtime tables (`SECT_BIN_TABLES`) and `1.21+` registry JSONs (`SECT_ASSET_VFS`), requiring zero `MappedRegistry` unfreezing reflection.

---

## 1. Entities: One Java Proxy, 100% SoA in Blood (`packages/game/ai/world.blood`)

### 1.1 Generational `EntityId(u64)` & Declarative `EntityDef` (`MENT` `0x544E454D`)

`EntityId.bits` packs `[bit 63: is_vanilla_bridge | bits 32..62: 31-bit generation | bits 0..31: dense SoA slot]`. Despawning increments `gen[slot]` and pushes `slot` onto a flat free-list; stale handles fail `is_alive` in one `u64` comparison (`0` ABA bugs). Vanilla entities and players lazily receive bridged slots (`bit 63 = 1`) mapped via an open-addressed `mc_entity_id: i32 <-> slot: u32` table.

```blood
namespace ai

/// Null entity sentinel (`slot = 0xFFFFFFFF`, `gen = 0`).
pub const ENTITY_NONE: EntityId = EntityId { bits: 0x0000_0000_FFFF_FFFFu64 }
/// `EntityDef.flags` bit: immune to fire and lava damage.
pub const ENT_FIRE_IMMUNE: u16 = 1u16 << 0u16
/// `EntityDef.flags` bit: pushed by fluid flow and entity collisions.
pub const ENT_PUSHABLE: u16 = 1u16 << 1u16
/// `EntityDef.flags` bit: accepts rider entities via `World.mount`.
pub const ENT_RIDEABLE: u16 = 1u16 << 2u16
/// `EntityDef.flags` bit: supports owner UUID binding and sit/follow AI.
pub const ENT_TAMEABLE: u16 = 1u16 << 3u16
/// `EntityDef.flags` bit: supports love timer, mate pairing, and baby age ticks.
pub const ENT_BREEDABLE: u16 = 1u16 << 4u16
/// `EntityDef.flags` bit: uses lightweight `MarrowProxyProjectile` ballistic sweep.
pub const ENT_PROJECTILE: u16 = 1u16 << 5u16
/// `EntityDef.flags` bit: skips downward gravity integration.
pub const ENT_NO_GRAVITY: u16 = 1u16 << 6u16
/// `EntityDef.flags` bit: renders server-synced boss health bar to tracking players.
pub const ENT_BOSS_BAR: u16 = 1u16 << 7u16

/// Generational 64-bit entity handle indexing `EntityWorld` SoA columns in `O(1)`.
@repr(C) @derive(Copy, Eq)
pub struct EntityId {
    /// Packed `[is_vanilla:1 | generation:31 | slot:32]` identifier.
    pub bits: u64
}

/// Vanilla spawn cap bucket mapped across `1.7.10` `EnumCreatureType` and `1.21+` `MobCategory`.
@derive(Copy, Eq)
pub enum SpawnCategory {
    Monster
    Creature
    Ambient
    WaterCreature
    Projectile
    Misc
}

/// Fixed 64-byte declarative entity archetype serialized into `.clot` `SECT_BIN_TABLES` (`MENT`).
@repr(C) @derive(Copy)
pub struct EntityDef {
    /// `xxh64("namespace:id", 0)` stable registry hash.
    pub id_hash: u64
    /// Baked bone/box rig + texture asset hash in `SECT_ASSET_VFS` (`0` for invisible/particle projectile).
    pub model_hash: u64
    /// Default death `LootTableDef` hash (`0` for none).
    pub loot_table_hash: u64
    /// Item or tag hash accepted for breeding and taming (`0` if disabled).
    pub breed_item_tag: u32
    /// Offset and node count into the flat `AiNode` bytecode arena (`0` for passive/projectile).
    pub ai_root_off: u16
    /// Number of contiguous `AiNode` instructions for this archetype.
    pub ai_node_len: u16
    /// Horizontal AABB width in blocks.
    pub width: f32
    /// Vertical AABB height in blocks.
    pub height: f32
    /// Eye offset from feet in blocks.
    pub eye_height: f32
    /// Maximum auto-step climb height in blocks (`0.6` standard, `1.0+` mounts/mechs).
    pub step_height: f32
    /// Base `generic.max_health` attribute.
    pub max_hp: f32
    /// Base `generic.movement_speed` attribute.
    pub move_speed: f32
    /// Base `generic.attack_damage` attribute.
    pub attack_damage: f32
    /// Base armor points (`0.0..30.0`).
    pub base_armor: f32
    /// Client tracking radius in blocks (converted to chunks on `1.21+`).
    pub tracking_range: u16
    /// Network sync cadence in ticks (`1` for projectiles, `3` for mobs).
    pub update_interval: u8
    /// `SpawnCategory` discriminant (`0..5`).
    pub category: u8
    /// Bitmask of `ENT_*` capability flags.
    pub flags: u16
    /// Dense runtime archetype index assigned by `marrow fuse`.
    pub type_id: u16
}
```

### 1.2 `EntityWorld` SoA Columns, AI Bytecode VM, Projectiles, Mounts & Breeding

- **SoA Layout (`EntityWorld`):** Pre-allocated `Vec<T>` columns split by cache temperature:
  - *Hot kinematics:* `pos_x/y/z: Vec<f64>`, `vel_x/y/z: Vec<f32>`, `yaw/pitch/head_yaw: Vec<f32>`, `dim: Vec<i16>`, `state_flags: Vec<u32>`.
  - *Vitals & attributes:* `hp: Vec<f32>`, `eff_max_hp: Vec<f32>`, `eff_speed: Vec<f32>`, `eff_armor: Vec<f32>`, `eff_toughness: Vec<f32>`, `eff_atk: Vec<f32>`, `eff_kb_resist: Vec<f32>`, `hurt_cd: Vec<u16>`. Effective attributes aggregate base `EntityDef` + equipped `ComponentInternTable` (`"MCP1"` in `packages/game/component`) + active `EffectDef` modifiers (`ADD_VALUE`, `ADD_MULT_BASE`, `ADD_MULT_TOTAL`) only when `DIRTY_ATTRS` is set.
  - *Flat AI Brain (`16 B` `AiNode` VM):* `@repr(C) @derive(Copy) pub struct AiNode { pub op: u8, pub mutex_mask: u8, pub fail_jump: u16, pub arg_u32: u32, pub arg_f0: f32, pub arg_f1: f32 }`. Ops: `AI_SEL`, `AI_SEQ`, `AI_UTILITY`, `AI_COND_TARGET_IN_RANGE`, `AI_COND_HP_RATIO`, `AI_COND_SITTING`, `AI_COND_IN_LOVE`, `AI_ACT_NAV_TO_TARGET`, `AI_ACT_MELEE_STRIKE`, `AI_ACT_SHOOT_PROJ`, `AI_ACT_FLEE`, `AI_ACT_FOLLOW_OWNER`, `AI_ACT_BREED`, `AI_ACT_WANDER`, `AI_ACT_MOD_HOOK` (calls mod's pure-Blood boss/custom behavior handler). Per-entity state uses `20 B` (`ai_pc: u16`, `ai_timer: u16`, `target: EntityId`, `nav_x/y/z: f32`).
  - *Projectiles:* Swept segment-vs-block + spatial-grid AABB raycast in Blood (`owner: Vec<EntityId>`, `pierce_rem: Vec<u8>`, `gravity: Vec<f32>`, `ttl: Vec<u16>`), supporting 4,000+ active projectiles at `0` heap allocations per tick.
  - *Intrusive Mounts & Multi-Seat Vehicles:* `vehicle: Vec<EntityId>`, `first_rider: Vec<u32>`, `next_rider: Vec<u32>`, `seat_off_xyz: Vec<[f32; 3]>`. `EV_ENTITY_INTERACT` mounts riders; rider `yaw/forward/strafe` inputs steer `ENT_RIDEABLE` mounts in Blood before host kinematic commit.
  - *Breeding & Taming:* `owner_uuid: Vec<[u64; 2]>`, `age_ticks: Vec<i32>` (`-24000..0` baby scale `0.5`, `0` adult, `>0` cooldown), `love_ticks: Vec<u16>`. Matching `breed_item_tag` sets `love_ticks = 600` (or claims `owner_uuid` for `ENT_TAMEABLE`); two adjacent `in_love` adults of equal `type_id` spawn a baby slot and emit `XP` + `EV_ENTITY_SPAWN`.

### 1.3 Cross-Version Registration & Batched `CMD_ENTITY_SYNC` (Zero Per-Entity Reflection)

| Version | Boot Registration from `QUERY_BIN_TABLE` (`MENT`) | Client Render & Spawn Handshake |
|---|---|---|
| **`1.7.10`** | `EntityRegistry.registerModEntity(MarrowProxyEntity.class, ...)` + `MarrowProxyProjectile.class`; implements `IEntityAdditionalSpawnData` writing `(type_id: u16, slot: u32, meta_id: u32)` and calling `setSize(def.width, def.height)` on spawn. | Single `MarrowEntityRenderer` reads baked box/UV quads from `SECT_ASSET_VFS` via `Tessellator`. |
| **`1.21.1`** | Registers one `EntityType<MarrowProxyEntity>` per `EntityDef` into `BuiltInRegistries.ENTITY_TYPE` (`NeoForge` `RegisterEvent` or early vanilla bootstrap) + `DefaultAttributes` supplier. | Single `MarrowEntityRenderer` emits `VertexConsumer` quads into `RenderType.entityCutoutNoCull`. |
| **`26.1.2`** | Same `BuiltInRegistries.ENTITY_TYPE` loop passing mandatory `ResourceKey<EntityType<?>>` to `EntityType.Builder.build(key)` and binding GL 3.3 Core `RenderType`. | Same single `MarrowEntityRenderer`; zero per-entity `SynchedEntityData` descriptors. |

- **Batched `CMD_ENTITY_SYNC`:** `EntityWorld` maintains a 2-level dirty bitset (`dirty_summary: Vec<u64>` over `dirty_mask: Vec<u16>`). At the end of `HOOK_SERVER_TICK`, only dirty entities serialize `[mc_id: i32, mask: u16, <changed fields only>]` (`DIRTY_POS=1`, `DIRTY_VEL=2`, `DIRTY_ROT=4`, `DIRTY_HP=8`, `DIRTY_ANIM=16`, `DIRTY_MOUNT=32`, `DIRTY_META=64`, `DIRTY_ATTRS=128`, `DIRTY_NAV=256`, `DIRTY_DESPAWN=32768`) into one `CmdRing` `CMD_ENTITY_SYNC` command and one `PacketArena` `S2C` frame, eliminating `1.7.10`'s 31-key `DataWatcher` ceiling and `1.21+` per-entity packet churn.

---

## 2. Weapons, Tools, Armor & `ComponentInternTable` (`"MCP1"`, `Tinkers' Construct` & `MekaSuit` Ready)

### 2.1 Declarative `ItemDef`, `ToolStats` & `ArmorStats` (`MITM` `0x4D54494D`)

```blood
namespace combat

/// `ItemDef.flags` bits controlling dynamic combat, mining, HUD bars, and locomotion.
pub const ITEM_MODULAR_META: u32 = 1u32 << 0u32
/// Renders a custom primary (and optional dual energy) durability bar without FFM calls.
pub const ITEM_CUSTOM_BAR: u32 = 1u32 << 1u32
/// Routes incoming wearer damage through Stage 1 energy-shield absorption.
pub const ITEM_ENERGY_SHIELD: u32 = 1u32 << 2u32
/// Grants creative-style flight while equipped and powered (`aux_val > 0`).
pub const ITEM_GRANT_FLIGHT: u32 = 1u32 << 3u32
/// Applies directional jetpack thrust vector while jump/hover keys are held.
pub const ITEM_JETPACK: u32 = 1u32 << 4u32
/// Applies walk-speed and step-height overrides while worn.
pub const ITEM_LOCOMOTION: u32 = 1u32 << 5u32
/// Subscribes continuous right-click hold ticks (`bows`, `crossbows`, `shields`, `lasers`).
pub const ITEM_USE_TICK: u32 = 1u32 << 6u32
/// Prevents lava/fire item entity destruction (Netherite / Manyullyn / MekaSuit).
pub const ITEM_FIREPROOF: u32 = 1u32 << 7u32

/// Tool harvest class bitmask (`pickaxe=1, axe=2, shovel=4, hoe=8, sword=16, shears=32`).
@repr(C) @derive(Copy)
pub struct ToolStats {
    /// Bitmask of harvestable tool classes (`0` for non-tools).
    pub class_mask: u8
    /// Harvest tier (`0` Wood .. `4` Netherite, `5..255` modded Ardite/Manyullyn/Atomic).
    pub harvest_tier: u8
    /// Vanilla enchanting table affinity.
    pub enchantability: u8
    /// Planar AOE mining radius (`0` = 1x1, `1` = 3x3 Hammer/Excavator).
    pub aoe_radius: u8
    /// Base mining efficiency speed on matching blocks.
    pub dig_speed: f32
    /// Base melee attack damage bonus.
    pub attack_damage: f32
    /// Attack recovery speed (`1.6` sword, `1.0` hammer; mapped across `1.7.10` and `1.21+`).
    pub attack_speed: f32
}

/// Armor & energy-shield mitigation profile (`slot`: `0=Head, 1=Chest, 2=Legs, 3=Feet, 4=Body`).
@repr(C) @derive(Copy)
pub struct ArmorStats {
    /// Equipment slot index (`0..4`).
    pub slot: u8
    /// Deterministic shield absorption priority (`255` = MekaSuit outer field, `128` = Dark Steel).
    pub shield_priority: u8
    /// Vanilla armor points.
    pub defense: u16
    /// Armor toughness scalar (`0.0` on `1.7.10` or emulated identically inside `DamagePipeline`).
    pub toughness: f32
    /// Knockback resistance in `[0.0, 1.0]`.
    pub kb_resist: f32
    /// Fraction of pre-armor damage redirected to energy (`1.0` = 100% MekaSuit absorption).
    pub absorb_ratio: f32
    /// Energy units (`FE`/`µI`) consumed per `1.0` point of absorbed damage.
    pub energy_per_dmg: u32
    /// Maximum internal energy buffer stored in `aux_val`.
    pub max_energy: u64
}
```

### 2.2 Two-Plane `ComponentInternTable` (`"MCP1"`): Zero-NBT Modular Part Composition

Every item stack crosses the boundary as `@repr(C) @derive(Copy, Eq) pub struct StackHandle { pub item_id: u16, pub count: u16, pub meta_id: u32, pub aux_val: u64 }` (`16 B`):
- **Plane 1 - Interned Structural Archetype (`meta_id: u32`):** When a player assembles a Tinkers' Broadsword (`Manyullyn Blade + Paper Guard + Ardite Handle + Quartz III`) or installs MekaSuit units (`Jetpack + Gravitational Modulating + Radiation Shielding`), `packages/game/component` (`ComponentInternTable` / canonical sorted `"MCP1"` binary patches, replacing the retired `packages/game/resource/meta.blood` TLV store) interns the canonical patch bytes, precomputes derived `ToolStats` / `ArmorStats` / `trait_mask: u64` / `bar_rgb: u32`, and returns a permanent `u32` `meta_id`. Every swing, block-break speed check, and tooltip/layer tint resolves in **`O(1)` (`meta_table[meta_id]`) with `0` heap allocations**.
- **Plane 2 - Fast Mutable Scalar (`aux_val: u64`):** Energy (`FE`/`µI`), durability wear, bow draw ticks, or fluid `mB` mutate `aux_val` in place without re-interning `meta_id`. Synced to MC via one `long` tag (`stackTagCompound.setLong("mrw_aux", aux)` on `1.7.10`; single registered `DataComponentType<Long>` `marrow:aux` + `DataComponentType<Integer>` `marrow:meta` on `1.21.1` / `26.1.2`).
- **Zero-FFM Custom Durability & Dual Bars:** `MarrowProxyItem` computes bar width and `0xRRGGBB` directly on the Java render thread from `(aux_val, item_def.max_energy_or_dmg, meta_bar_rgb)` cached in an off-heap LUT, so rendering 108 modded items in a container screen incurs **0 native crossings per frame**.

### 2.3 Tool/Weapon Hooks, 5-Stage `DamagePipeline` & Locomotion Overrides

- **Zero-Crossing Break Speed + Dynamic Action Hooks (`@budget(max_heap_allocs: 0)`):**
  - `on_block_break_speed(stack: StackHandle, block_state: u32, flags: u8) -> f32` - evaluated for `HF_TARGET_BLOCK_ID` into `HF_OUT_BREAK_SPEED` (`0x3B0`, `OUT_BREAK_SPEED_OVERRIDE`).
  - `on_mine_block(actor: EntityId, stack: StackHandle, x: i32, y: i32, z: i32, block_state: u32) -> StackHandle` - deducts energy/durability and drives 3x3 hammer / vein-miner breaks.
  - `on_attack_entity(attacker: EntityId, target: EntityId, stack: StackHandle, base_dmg: f32) -> (f32, StackHandle)` - custom cleave, armor-pierce, bleed/radiation procs, and energy drain.
  - `on_use_item(actor: EntityId, stack: StackHandle, hand: u8) -> (u8, StackHandle)` & `on_use_tick(actor: EntityId, stack: StackHandle, ticks_held: u16, released: bool) -> StackHandle` - bows, crossbows, directional shields, and plasma/laser chargers via `HOOK_ITEM_ACTION` (`HostFrame` `0x540` mailbox).
- **Deterministic 5-Stage `DamagePipeline` (`HOOK_COMBAT_DAMAGE`):** Replaces Mixin order guesswork with a fixed pipeline:
  1. **`STAGE_IMMUNITY`:** Checks `DamageTypeDef` vs entity flags/effects/modules (e.g. MekaSuit Hazmat module cancels `mekanism:radiation` with `OUT_CANCEL_EVENT`).
  2. **`STAGE_ENERGY_SHIELD`:** Iterates equipped `ITEM_ENERGY_SHIELD` slots ordered by `(shield_priority DESC, mod_topo_order ASC, slot ASC)` unless `DMG_BYPASS_ENERGY_SHIELD` is set; deducts `aux_val` energy atomically and subtracts absorbed damage.
  3. **`STAGE_ARMOR`:** Applies effective `defense` and `toughness` unless `DMG_BYPASS_ARMOR` is set.
  4. **`STAGE_MAGIC_ENCHANT`:** Applies `EnchantmentDef` protection EPF (`<= 20`) and `EffectDef` Resistance/Vulnerability unless `DMG_BYPASS_MAGIC` is set.
  5. **`STAGE_LETHAL_CLAMP`:** Fires mod last-stand/totem hooks when `rem_dmg >= hp` unless `DMG_BYPASS_INVULN` is set.
- **Flight, Jetpack & Walk-Speed Hooks:** Mods call `World.set_player_movement(player, flags, fly_speed, walk_mult, step_height, thrust_xyz)`. Written to `HostFrame` `0x388..0x3AF` (`OUT_MOVEMENT_OVERRIDE`) for local client prediction and `CMD_ENTITY_SYNC` on server, driving `PlayerCapabilities` (`1.7.10`) and `Abilities` + `STEP_HEIGHT` (`1.21.1` / `26.1.2`) without rubber-banding.

---

## 3. Enchantments, Status Effects & Damage Types (`MENC`, `MEFF`, `MDMG`)

| Table Magic | Blood Declarative Record (`packages/game/content`) | `1.7.10` Host Mapping | `1.21.1` & `26.1.2` Host Mapping |
|---|---|---|---|
| **`MENC`** (`0x434E454D`) | `EnchantmentDef { id_hash: u64, max_lvl: u8, weight: u8, min_cost: u8, span_cost: u8, slots_mask: u8, item_tag: u32, excl_group: u16, flags: u16, bonus_kind: u8, bonus_per_lvl: f32 }` | Allocates free slot in `Enchantment.enchantmentsList[0..255]` via one `MarrowProxyEnchantment(enchIdx)`. | `marrow fuse` emits `data/<ns>/enchantment/<id>.json` + vanilla table/curse tags into `.clot` `SECT_ASSET_VFS` virtual datapack; Blood executes `on_enchant_hit`/`mine`. |
| **`MEFF`** (`0x4646454D`) | `EffectDef { id_hash: u64, icon_hash: u64, rgb: u32, tick_interval: u16, category: u8, flags: u8, mods: [AttrModSpec; 4] }` + optional `PotionRecipeDef` | Expands `Potion.potionTypes` if `< 256`; binds one `MarrowProxyEffect` drawing `icon_hash` from `SECT_TEX_ATLAS`. | Registers `MarrowProxyEffect` in `BuiltInRegistries.MOB_EFFECT` + `PotionBrewing`; `EFF_PERSIST_DEATH` keeps radiation/curses across respawn in `EntityWorld`. |
| **`MDMG`** (`0x474D444D`) | `DamageTypeDef { id_hash: u64, exhaustion: f32, scaling: u8, flags: u16, msg_off: u32, msg_len: u16 }` (`DMG_BYPASS_ARMOR`, `INVULN`, `MAGIC`, `SHIELD`, `ENERGY_SHIELD`) | Constructs cached `DamageSource(msg_key)` with `.setDamageBypassesArmor()` / `.setMagicDamage()` / `.setFireDamage()`. | Emits `data/<ns>/damage_type/<id>.json` + `data/minecraft/tags/damage_type/bypasses_*.json` into `SECT_ASSET_VFS`; resolves `Holder<DamageType>` by `ResourceKey`. |

---

## 4. Loot Tables, Non-Invasive Loot Modifiers, Advancements & Stats (`MLOT`, `MADV`)

1. **Zero-Allocation `LootTableDef` & `HOOK_LOOT_MODIFY` (`packages/game/content/loot.blood`):**
   - `MLOT` compiles weighted `LootPool`s, `LootEntry`s, fixed-point `Q16` conditions (`SURVIVES_EXPLOSION`, `SILK_TOUCH`, `NO_SILK_TOUCH`, `KILLED_BY_PLAYER`, `RANDOM_CHANCE`, `LOOTING_CHANCE`, `MATCH_TOOL_TAG`), and functions (`ORE_FORTUNE`, `UNIFORM_FORTUNE`, `LOOTING_BONUS`, `FURNACE_SMELT` via `O(1)` `craft.RecipeIndex` LUT (`packages/game/craft`), `COPY_META` for wrenchable energy/fluid blocks) into flat binary arrays.
   - **Replacing NeoForge GLM without Reflection:** Declarative cross-mod injections compile as static `LootInjectorDef` rows (`target_table_hash: u64`, `cond_mask: u32`, `entry: LootEntry`) merged in `SECT_TOPO_ORDER` at `marrow fuse` time (`0` runtime JSON codecs!). Dynamic procedural modifiers subscribe `HOOK_LOOT_MODIFY`, mutating a fixed 32-slot `LootDropBuf` (`512 B`, `@budget(max_heap_allocs: 0)`) in `HostFrame` `0x540` across `1.7.10` (`HarvestDropsEvent` / `LivingDropsEvent`), `1.21.1`, and `26.1.2` (`LootTable.getRandomItemsRaw` tail hook).
2. **`AdvancementDef` DAG & `StatDef` (`MADV` `0x5644414D`):**
   - `AdvancementDef { id_hash: u64, parent_hash: u64, icon_item: u16, icon_meta: u32, frame: u8, flags: u8, reward_xp: u16, reward_loot: u32, criteria_off: u32, criteria_len: u8 }`. `marrow check` validates an acyclic parent DAG across all mods in the pack.
   - On `1.21.1` / `26.1.2`, `marrow fuse` emits virtual `data/<ns>/advancement/<id>.json` in `SECT_ASSET_VFS`. On `1.7.10`, `host` auto-lays out the exact same DAG onto an `AchievementPage` Sugiyama `(col * 2, row * 2)` grid of `Achievement` nodes. Custom triggers fire via `CMD_GRANT_ADVANCEMENT` and `CMD_ADD_STAT`.

---

## 5. Exact Minimal Surface Additions (`sdk`, `wire`, `host`, `agent` & Blood Wishlist)

### 5.1 `packages/sdk` - Minimal `World` & `Data` Services (`///`-Documented, `SimHost`-Backed)

Gated by existing `CAP_WORLD_READ` (`World` queries, `Data` reads) and `CAP_WORLD_WRITE` (`World` mutations, `Data` progression); **zero new capability bits** required.

```blood
namespace marrow

/// Live entity, combat, status-effect, mount, and player-equipment runtime service.
pub service World {
    /// Spawns archetype `type_hash` at `pos` in `dim` with `meta_id` and returns its generational `EntityId`.
    fn spawn(type_hash: u64, dim: i32, pos: Vec3d, yaw: f32, meta_id: u32) -> ai.EntityId
    /// Despawns `id` if alive and increments its slot generation counter; returns `true` if removed.
    fn despawn(id: ai.EntityId) -> bool
    /// Returns `true` when `id` refers to a live, non-recycled entity slot.
    fn is_alive(id: ai.EntityId) -> bool
    /// Returns world-space position of `id`, or `(0, 0, 0)` if stale.
    fn entity_pos(id: ai.EntityId) -> Vec3d
    /// Sets world-space position and velocity of `id` and marks `DIRTY_POS | DIRTY_VEL`.
    fn set_kinematics(id: ai.EntityId, pos: Vec3d, vel_x: f32, vel_y: f32, vel_z: f32)
    /// Writes up to `out.len()` live entities intersecting AABB `[min_p, max_p]` in `dim`; returns count written.
    fn query_aabb(dim: i32, min_p: Vec3d, max_p: Vec3d, mut out: [ai.EntityId]) -> u32
    /// Casts a segment from `origin` along `dir` up to `max_dist`, returning hit `(EntityId, hit_pos)` if any.
    fn raycast_entity(dim: i32, origin: Vec3d, dir: Vec3d, max_dist: f32, ignore: ai.EntityId) -> Option<(ai.EntityId, Vec3d)>
    /// Returns `(current_hp, effective_max_hp)` for `id`.
    fn entity_hp(id: ai.EntityId) -> (f32, f32)
    /// Applies `amount` damage of `dmg_type_hash` from `attacker` to `target` through the 5-stage `DamagePipeline`.
    fn damage(target: ai.EntityId, dmg_type_hash: u64, amount: f32, attacker: ai.EntityId) -> f32
    /// Applies or refreshes status effect `effect_hash` (`amplifier`, `duration_ticks`) on `target`.
    fn apply_effect(target: ai.EntityId, effect_hash: u64, amplifier: u8, duration_ticks: u32)
    /// Removes status effect `effect_hash` from `target`; returns `true` if present.
    fn clear_effect(target: ai.EntityId, effect_hash: u64) -> bool
    /// Mounts `rider` onto `vehicle` at `seat_idx`; returns `true` if accepted.
    fn mount(rider: ai.EntityId, vehicle: ai.EntityId, seat_idx: u8) -> bool
    /// Dismounts `rider` from its current vehicle.
    fn dismount(rider: ai.EntityId)
    /// Binds tameable entity `pet` to player `owner` and sets `sitting` order.
    fn set_tame(pet: ai.EntityId, owner: ai.EntityId, sitting: bool)
    /// Reads equipped `StackHandle` in `slot` (`0=mainhand, 1=offhand, 2..5=head..feet`) for `entity`.
    fn equipped_stack(entity: ai.EntityId, slot: u8) -> StackHandle
    /// Atomically updates `meta_id` and `aux_val` (energy/durability/charge) on `entity` equipment `slot`.
    fn set_equipped_state(entity: ai.EntityId, slot: u8, meta_id: u32, aux_val: u64)
    /// Sets locomotion overrides (`flags`, `fly_speed`, `walk_mult`, `step_h`, `thrust`) for `player`.
    fn set_movement(player: ai.EntityId, flags: u32, fly_speed: f32, walk_mult: f32, step_h: f32, thrust_x: f32, thrust_y: f32, thrust_z: f32)
}

/// Declarative registry queries, canonical `ComponentInternTable` (`"MCP1"`, `packages/game/component`) modular item interning, loot evaluation, and progression service.
pub service Data {
    /// Interns a canonical `"MCP1"` component patch via `packages/game/component` (`ComponentInternTable`) and returns stable `meta_id`.
    fn intern_meta(patch_mcp1: [u8], bar_rgb: u32) -> u32
    /// Looks up `key` inside interned `meta_id` in `O(log K)`, returning `.Some(val)` if present.
    fn meta_get(meta_id: u32, key: u16) -> Option<u64>
    /// Returns `true` if `entry_hash` belongs to `tag_hash` in `.clot` `SECT_BIN_TABLES`.
    fn has_tag(tag_hash: u64, entry_hash: u64) -> bool
    /// Returns effective level of enchantment `ench_hash` on `stack` (`0` if absent).
    fn ench_level(stack: StackHandle, ench_hash: u64) -> u8
    /// Evaluates `table_hash` with `(seed, looting, fortune, silk)` into `out_drops` and returns drop count.
    fn roll_loot(table_hash: u64, seed: u64, looting: u8, fortune: u8, silk: bool, mut out_drops: [StackHandle]) -> u32
    /// Grants criterion `crit_idx` of advancement `adv_hash` to `player`.
    fn grant_criterion(player: ai.EntityId, adv_hash: u64, crit_idx: u8)
    /// Increments custom statistic `stat_hash` for `player` by `delta`.
    fn add_stat(player: ai.EntityId, stat_hash: u64, delta: u32)
}
```

### 5.2 `packages/core/wire`, `host` & `packages/agent/agent` Delta Matrix

- **`packages/core/wire` Constants (Zero C ABI Expansion; `HOST_FRAME_BYTES` Stays `4,096 B`):**
  - *Canonical hook bits (`33..37`, per `WAVE5_MASTER_ABI.md` Section 2.1 and `packages/core/manifest/caps.blood`):* `HOOK_ENTITY_TICK = 1u64 << 33u64`, `HOOK_COMBAT_DAMAGE = 1u64 << 34u64`, `HOOK_ITEM_ACTION = 1u64 << 35u64`, `HOOK_EFFECT_TICK = 1u64 << 36u64`, `HOOK_LOOT_MODIFY = 1u64 << 37u64` (`pack.HOOK_TABLE_COUNT = 64`, `caps.HOOK_COUNT = 40`). *(Replaces obsolete pre-master-ABI draft bits `24..28` and count `32`; bits `24..28` now belong to chunk/world lifecycle, instanced render, and `HOOK_CHUNK_NOISE`.)*
  - *Output flags & `HostFrame` previously-unused pad offsets:* `OUT_MOVEMENT_OVERRIDE = 1u32 << 7u32`, `OUT_BREAK_SPEED_OVERRIDE = 1u32 << 8u32`; `HF_OUT_MOVE_BLOCK = 0x388u64` (`40 B`), `HF_OUT_BREAK_SPEED = 0x3B0u64` (`4 B`), `HF_HELD_STACK = 0x3B4u64` (`16 B`), `HF_COMBAT_LOOT_MAILBOX = 0x540u64` (`192 B` synchronous exchange for `HOOK_COMBAT_DAMAGE`, `HOOK_ITEM_ACTION`, and `HOOK_LOOT_MODIFY`).
  - *`EventRing` (`16..23`):* `EV_ENTITY_SPAWN = 16u16`, `EV_ENTITY_DESPAWN = 17u16`, `EV_ENTITY_INTERACT = 18u16`, `EV_ENTITY_ATTACK = 19u16`, `EV_ENTITY_DAMAGE = 20u16`, `EV_ITEM_USE = 21u16`, `EV_ITEM_MINE = 22u16`, `EV_LOOT_ROLL = 23u16`.
  - *`CmdRing` (`16..23`):* `CMD_ENTITY_SPAWN = 16u16`, `CMD_ENTITY_DESPAWN = 17u16`, `CMD_ENTITY_SYNC = 18u16`, `CMD_APPLY_DAMAGE = 19u16`, `CMD_EFFECT_SYNC = 20u16`, `CMD_STACK_MUTATE = 21u16`, `CMD_GRANT_ADVANCEMENT = 22u16`, `CMD_ADD_STAT = 23u16`.
  - *`marrow_query`:* `QUERY_BIN_TABLE = 7u64` (`arg` = `MENT`/`MITM`/`MENC`/`MEFF`/`MDMG`/`MLOT`/`MADV` magic `u32`).
- **`host` (`~320` LOC Java total across `1.7.10`, `1.21.1`, `26.1.2`):**
  - `ProxyContentBridge.java` (`~160` LOC): Registers the 5 proxy classes from `QUERY_BIN_TABLE`, maintains `Int2Int` `mcEntityId <-> slot` lookup, drains `CMD_ENTITY_SYNC` / `CMD_STACK_MUTATE` / `CMD_EFFECT_SYNC` / `CMD_GRANT_ADVANCEMENT`, and populates `HF_COMBAT_LOOT_MAILBOX` on hurt/mine/use/loot callbacks.
  - `ClotPackResources.java` (`~55` LOC, `1.21.1` & `26.1.2`): Zero-copy `PackResources` backed by `QUERY_ASSET_BYTES` feeding synthesized enchantment, damage-type, loot-table, tag, and advancement JSONs to `PackRepository`.
  - `Legacy1710ContentAdapter.java` (`~105` LOC, `1.7.10`): Binds `EntityRegistry`, `Enchantment.enchantmentsList`, `Potion.potionTypes` expansion, `AchievementPage` Sugiyama grid, and `EntityLivingBase.func_70097_a` (`attackEntityFrom`) + `Block.func_149690_a` (`dropBlockAsItemWithChance`) 2-instruction `ClassFile` hooks.
- **`packages/agent/agent` Headless E2E Verbs (`POST /act` & `GET /state`):**
  - Six new `AgentAction` variants: `spawn_entity`, `equip_item`, `attack_entity`, `use_item` (`start|hold|release`, `ticks`), `damage_entity` (`damage_type`, `amount`), and `roll_loot` (`table`, `seed`, `looting`, `fortune`, `silk`).
  - Seven new `GET /state` scalar keys (`entity_count`, `last_spawned_entity`, `player_hp`, `player_shield_energy`, `active_effects_count`, `last_loot_count`, `advancements_granted`) usable directly in `POST /wait` (`WaitKind.StateEq`).

### 5.3 One-Sentence Blood Language Wishlist Items (For `site/docs/ledgers/BLOOD_FEEDBACK.md`)

1. **`BLD-017` (`@bitflags`):** Add a `@bitflags` attribute on `u8`/`u16`/`u32`/`u64` enums for type-safe `|`/`&`/`.has()` flag masks without manual `1u32 << N` constant boilerplate.
2. **`BLD-018` (`const xxh64`):** Support compile-time string hashing (`const ID: u64 = std.hash.xxh64("mod:item", 0u64)`) so `match` arms can dispatch directly on registry hashes at zero startup cost.
3. **`BLD-019` (`soa struct`):** Add first-class `soa struct` layout sugar that lowers one row definition into cache-aligned parallel `Vec<T>` columns with generated swap-remove and slice views.
4. **`BLD-020` (`const_assert_size`):** Add compile-time `@repr(C)` size and offset assertions (`const_assert!(sizeof(EntityDef) == 64)`) to lock wire and `BIN_TABLES` binary ABI layouts statically.

---

## 6. Wave 6 Disjoint Parallel Builder Split & E2E Acceptance Gates

**Zero-Overlap Law:** Every Wave 6 builder owns strictly disjoint files and runs `blood --db <temp>/db-w6-<track> test`.

| Track | Exclusive File Ownership | Scope & `@budget(max_heap_allocs: 0)` Unit/Property Acceptance Criteria |
|---|---|---|
| **W6-A (`wire` + `pack` + `manifest`)** | `packages/core/wire/lib.blood`, `packages/core/pack/lib.blood`, `packages/core/manifest/caps.blood`, `packages/core/manifest/codegen.blood` | Add `HOOK_*` (`33..37` canonical per `WAVE5_MASTER_ABI.md`; draft `24..28` obsolete), `EV_*`/`CMD_*` (`16..23`), `OUT_*` (`7..8`), `HF_COMBAT_LOOT_MAILBOX`, `QUERY_BIN_TABLE`, and `HOOK_TABLE_COUNT = 64` (draft `32` obsolete). Gate: round-trip codec property tests + `0`-alloc `CmdRing` `CMD_ENTITY_SYNC` batching test. |
| **W6-B (`ai` Entities & AI VM)** | `packages/game/ai/{world,goals,physics,tests}.blood` *(replaces retired `packages/game/sim/`)* | `EntityDef` (`MENT`), generational `EntityId`, `EntityWorld` SoA, `AiBrain` VM, swept projectiles, intrusive multi-seat mounts, breeding/taming, and 2-level dirty sync packer. Gate: `0`-alloc tick of `2,000` mobs + `4,000` projectiles in `< 500 µs`; generation-wrap ABA fuzz test (`50,000` spawn/despawn ops). |
| **W6-C (`resource`/`component`/`combat`/`content` Gear, Combat & Loot)** | `packages/game/component/` *(replacing retired `packages/game/resource/meta.blood`)*, `packages/game/combat/`, `packages/game/content/loot.blood` *(replaces retired `packages/game/sim/`)* | `MITM`/`MENC`/`MEFF`/`MDMG`/`MLOT`/`MADV` codecs, `ComponentInternTable` (`"MCP1"`) interner, 5-stage `DamagePipeline`, `LootTableDef` evaluator + topo-ordered `LootDropBuf` modifiers, and advancement DAG validator. Gate: `0`-alloc damage/loot fuzz (`10,000` hits verifying exact energy conservation `pre_fe - post_fe == absorbed * fe_per_dmg` and Fortune/Looting monotonicity). |
| **W6-D (`sdk` + `runtime` + `cli` + `agent`)** | `packages/sdk/world_data.blood`, `packages/sdk/sim_host.blood`, `packages/runtime/combat_bridge.blood`, `cli/cmd_fuse_inspect.blood`, `packages/agent/agent/lib.blood` | `World` + `Data` SDK services, deterministic `< 10 ms` `SimHost` implementations, `marrow fuse` `1.21+` `SECT_ASSET_VFS` JSON synthesizer (`enchantment`, `damage_type`, `loot_table`, `advancement`), and 6 `POST /act` combat/entity verbs. Gate: full `SimHost` boss + Tinkers' hammer + MekaSuit shield test + `/act` HTTP parser tests (`401`/`403` preserved). |
| **W6-E (`host` Cross-Version Java Proxies)** | `host/agent/com/marrow/host/ProxyContentBridge.java`, `ClotPackResources.java`, `Legacy1710ContentAdapter.java`, `AdapterRegistry.java`, `HostAbi.java` *(historical; unified into `host/src/` in `8cb914b`)* | 5 Java proxy classes, zero-FFM inventory dual-bar renderer, `ClotPackResources` (`1.21.1`/`26.1.2`), `1.7.10` `EntityRegistry`/`Potion`/`AchievementPage` bridge, and `HF_COMBAT_LOOT_MAILBOX` wiring (`<= 350` new Java LOC). Gate: `HostSelfTest` + clean `--release` builds. |
| **W6-F (Showcase Mod & Live 3-Version E2E + Golden Keyframes)** | `mods/arsenal/**`, `tests/e2e/**` | Reference combat/entity mod (`arsenal`: custom ranged+mount sentinel mob, modular 3x3 autosmelt hammer, energy-shield chestplate + jetpack, bleed/radiation effects, custom enchant, loot injector, advancement tree) + automated `marrow e2e` suite across **`1.7.10`**, **`1.21.1`**, and **`26.1.2`**. |

### Mandatory Headless E2E & Golden Keyframe Gates (`W6-F`, `1.7.10` · `1.21.1` · `26.1.2`)
1. **Entity + Mount + Projectile Keyframe (`/screenshot?stage=final`):** `POST /act` `spawn_entity` sentinel + mount + fire projectile burst under `ClockMode.Step`; verify `entity_count` via `POST /wait`, capture world keyframe showing rendered rig + boss bar, and inspect `5x` diff PNG against golden snapshot.
2. **Modular Gear, 3x3 Hammer & Dual Energy Bar Keyframe (`/screenshot?stage=ui`):** `equip_item` modular hammer (`"MCP1"` Ardite+Manyullyn+Autosmelt via `ComponentInternTable`) and charged shield chestplate; mine stone wall (`3x3` smelted fortune drops verified), open inventory, and snapshot dual durability+energy bar (`0` FFM render crossings).
3. **5-Stage Shield, Radiation & Trap Quarantine E2E:** Inject `12.0` `arsenal:radiation` (`DMG_BYPASS_ARMOR`) via `damage_entity`; verify `player_hp == 20.0` while `player_shield_energy` drops by exact `12 * energy_per_dmg`, deplete energy to `0`, verify bleed/radiation `EffectDef` ticks + HUD icon, roll modified loot (`roll_loot`), unlock kill advancement (`advancements_granted == 1`), trigger 3 deliberate mod traps in 60 frames to verify clean quarantine without JVM crash, and exit `0`.