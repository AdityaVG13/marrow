import type { DocPage } from "../docsTypes";

export const DEEP_DIVE_GUIDES: DocPage[] = [
  {
    slug: "architecture",
    group: "Test & ship",
    title: "Architecture",
    short: "Architecture",
    readTime: "4 min",
    summary: "How Marrow keeps startup and frame overhead tiny using a 2,006-line standalone Java host, 16-slot .clot images, a 4,096-byte HostFrame, and flat zero-allocation arrays.",
    blocks: [
      {
        type: "p",
        text: "Traditional mod loaders repeat the same heavy work on every launch: unzipping hundreds of JARs, rewriting bytecode at load time, and allocating thousands of heap objects for recipes and block entities. On a real 329-JAR modpack (`ATM10: Sky`), that took **45.80 s** to reach the title screen and **79.36 s** to enter a world. Marrow moves that work to fuse time and runs simulation in flat, native Blood arrays.",
      },
      { type: "h2", id: "host", text: "Thin standalone Java host" },
      {
        type: "p",
        text: "Marrow attaches straight to vanilla Minecraft through one Java 25 path backed by `Arena.global()`. It uses zero other loaders, zero fallback shims, and `2,006` lines of non-test host Java (`marrow-agent.jar` `82.2 KiB` plus `marrow-bridge.jar` `3.7 KiB`, and `993.9 KiB` total Windows runtime core with `marrow.dll` per `bundle_sizes.json`). Compiled Blood mods never name a Minecraft class directly.",
      },
      {
        type: "table",
        headers: ["Target", "Status & bridge detail"],
        rows: [
          ["MC 26.1.2 (Java 25)", "Verified standalone vanilla client bridge (direct Mojang JAR, zero fallbacks)."],
          ["MC 1.21.1 (Java 25)", "Verified standalone vanilla client bridge (Java 25 + official LWJGL 3.4.1)."],
          ["MC 1.7.10 (Java 8)", "Vanilla 1.7.10 title-screen boot verified live; GL init and full mod parity in progress."],
          ["Dedicated Server", "Headless tick, player lifecycle, and binary mod messaging channel."],
        ],
      },
      { type: "h2", id: "clot", text: "16-slot .clot binary image" },
      {
        type: "p",
        text: "`marrow fuse` packs manifests, dependency order, hook tables, capability bitmaps, and `assets/` from a pack directory into one immutable, BLAKE3-verified `pack.clot` file (compiling external Blood mods into dynamic `.bmod`s and emitting content tables directly inside `marrow fuse` is in progress; today `pack.ClotBuilder` builds content sections). It starts with a 64-byte `CLOTIMG1` header (including a BLAKE3-256 digest) followed by a 256-byte directory pointing to **16** 64-byte-aligned section slots:",
      },
      {
        type: "table",
        headers: ["Slot", "Section constant", "Contents"],
        rows: [
          ["0", "`SECT_MOD_TABLE`", "32-byte records for every loaded mod slot."],
          ["1", "`SECT_TOPO_ORDER`", "Pre-sorted deterministic initialization order."],
          ["2", "`SECT_HOOK_TABLES`", "64-slot lifecycle and frame dispatch tables."],
          ["3", "`SECT_CAP_BITMAP`", "Resolved deny-by-default capability masks."],
          ["4", "`SECT_ASSET_VFS`", "Sorted `xxh64` asset index (`12.26 ns` lookup)."],
          ["5", "`SECT_BIN_TABLES`", "Mod-defined read-only binary lookup tables."],
          ["6", "`SECT_CLASS_PATCHES`", "Version-specific host bridge patch metadata."],
          ["7", "`SECT_TEX_ATLAS`", "Packed texture atlas pages and UV coordinates."],
          ["8", "`SECT_SHADER_CACHE`", "Pre-validated shader program cache."],
          ["9", "`SECT_DATA_ARENA`", "Shared UTF-8 strings and packed raw payloads."],
          ["10", "`SECT_CONTENT_DEFS`", "16 fixed-stride registry tables (blocks, items, entities, biomes…)."],
          ["11", "`SECT_RECIPE_GRAPH`", "Indexed crafting and processing recipes."],
          ["12", "`SECT_MODELS_PACK`", "Compiled block, item, and entity meshes."],
          ["13", "`SECT_LOCALIZATION`", "Hash-indexed binary locale strings."],
          ["14", "`SECT_ENTITIES_COMBAT`", "Entity stats, loot, and combat tables."],
          ["15", "`SECT_WORLDGEN_DIMS`", "Noise graphs, biomes, ores, and dimensions."],
        ],
      },
      {
        type: "p",
        text: "Readers are verified with `@budget(max_heap_allocs: 0)` and map directly into memory via `mmap`. Warm 200-mod synthetic pack load was measured at **56.1 µs** (55.6 µs mmap + 0.5 µs header; +22.1 µs BLAKE3 verification, median run in `marrow_200mod.json`).",
      },
      { type: "h2", id: "hostframe", text: "Shared 4,096-byte HostFrame" },
      {
        type: "p",
        text: "Rather than crossing JNI dozens of times per frame, Java populates one off-heap 4,096-byte `HostFrame` struct (allocated via `Arena.global()`) alongside lock-free event, command, and packet rings.",
      },
      {
        type: "table",
        headers: ["Offset", "Size", "Contents"],
        rows: [
          ["0x000..0x07F", "128 B", "Control: magic `MRW1`, version ID, hook mask, `dt`, viewport, ring pointers."],
          ["0x080..0x0FF", "128 B", "Optional G-buffer and shadow framebuffer handles."],
          ["0x100..0x1FF", "256 B", "World, camera, player pose, pointer, scroll, and 512-bit key bitmap."],
          ["0x200..0x3FF", "512 B", "Matrices, frustum planes, FOV, and camera overrides."],
          ["0x400..0x5FF", "512 B", "Timing telemetry and virtual-clock controls."],
          ["0x600..0xCFF", "1,792 B", "Embedded `std140` shader uniform block."],
          ["0xD00..0xFFF", "768 B", "UTF-8 status and overlay scratch exchange."],
        ],
      },
      { type: "h2", id: "dag", text: "Strict Tier 0..7 DAG & zero Java ticking" },
      {
        type: "list",
        items: [
          "All 84 workspace packages obey `Tier(dep) < Tier(pkg)` across Tiers `0..7` (verified by `marrow check`, with zero-dependency `prim` at Tier `0`). Low-level math, `resource`, `graph`, `noise`, and `wire` packages stay completely free of OS or GPU dependencies.",
          "Custom machines, cables, and chests use `BLK_TICKLESS`, so zero Java `BlockEntity` objects tick on the JVM heap. Simulation runs in flat SoA and CSR arrays inside Blood.",
          "On Windows x64, a 10,000-node flat-array tick ran in **35.56 µs** (`0 B` allocated, 7,500 edges, **5.10x** faster than OpenJDK 25 `HashMap<Long, BlockEntity>` at **181.44 µs** / `180.0 KB/tick`, and **2.25x** faster than cached direct-ref OOP at **80.03 µs**), all with the same 7,500-edge topology and bit-exact checksum `62670352`.",
        ],
      },
    ],
  },
];