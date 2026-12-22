import type { DocPage } from "../docsTypes";

export const TEST_SHIP_GUIDES: DocPage[] = [
  {
    slug: "resources-and-units",
    group: "Test & ship",
    title: "Resources & canonical units",
    short: "Resources & units",
    readTime: "3 min",
    summary: "Store items, fluids, chemicals, energy, and heat in one 16-byte stack using exact i64 base units and zero lossy conversions.",
    blocks: [
      {
        type: "p",
        text: "Instead of inventing separate incompatible slot APIs for items, liquids, gases, and power, Marrow gives every mod one 16-byte `resource.ResourceStack`: an 8-byte packed `ResourceKey` (domain + ID + metadata hash) paired with an exact `i64` `amount`.",
      },
      { type: "h2", id: "units", text: "Canonical base units" },
      {
        type: "p",
        text: "Simulation math always runs in integer base units so nothing ever drifts or loses rounding residue between mods. Conversion to player-facing units happens **only at display time** inside `marrow/text`.",
      },
      {
        type: "table",
        headers: ["Quantity", "Internal base unit (i64)", "Display options (marrow/text)"],
        rows: [
          ["Items", "1 item (no 2.1B `i32` cap)", "Exact or compact `K / M / B / T`"],
          ["Fluids & chemicals", "81,000 units = 1 Bucket (`1 mB = 81`)", "`mB`, `B`, compact `K B`"],
          ["Energy", "1 E (1:1 FE / RF semantics)", "`E`, `FE`, `RF`, `J` (2.5x display)"],
          ["Heat", "1 mK (milli-Kelvin, zero NaN)", "`K`, `°C`, `°F`"],
          ["Redstone, mana, XP", "1 canonical unit", "Compact integer badges"],
        ],
      },
      {
        type: "callout",
        tone: "info",
        title: "Why 81,000 units per bucket?",
        text: "`81,000` divides evenly by `1,000` (1 mB = 81), `9` (ingots to nuggets = 9,000 / 1,000), `3` (bottles = 27,000), and `2`, so melting nuggets or splitting potions never drops a fraction of a millibucket.",
      },
      { type: "h2", id: "keys", text: "Create keys and stacks" },
      {
        type: "p",
        text: "`resource.ResourceKind` covers all eight domains (`Item`, `Fluid`, `Chemical`, `Energy`, `Heat`, `Redstone`, `Mana`, `Experience`). Use `checked_add_i64` and `sat_sub_i64` whenever adding or draining stacks so overflow is impossible.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/units.blood",
        code: `namespace ember

/// Builds canonical resource stacks for one ember ingot, one bucket, and 4,000 E.
pub fn sample_stacks() -> (resource.ResourceStack, resource.ResourceStack, resource.ResourceStack) {
    let ingot_key = resource.key_new(resource.ResourceKind.Item, 101u32, 0u32)
    let lava_key = resource.key_new(resource.ResourceKind.Fluid, 10u32, 0u32)
    let energy_key = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)

    let ingots = resource.stack_new(ingot_key, 16i64)
    let one_bucket = resource.stack_new(lava_key, 81_000i64)
    let charge = resource.stack_new(energy_key, 4_000i64)
    (ingots, one_bucket, charge)
}`,
        disclosureLabel: "Show Inventory, StorageLedger & display formatting",
        disclosureCode: {
          lang: "blood",
          label: "ember/storage_demo.blood",
          code: `namespace ember

/// Inserts items into a slot inventory and formats display strings with zero drift.
pub fn format_summary() -> (str, str, str) {
    let inv = resource.Inventory.new(4u64, 64i64)
    let ingot = resource.key_new(resource.ResourceKind.Item, 101u32, 0u32)
    let _accepted = inv.insert(ingot, 12i64, false)

    let ledger = resource.StorageLedger.new()
    let energy = resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
    let _stored = ledger.insert(energy, 15_500i64)

    let a = text.format_compact_count(inv.count_of(ingot, false))
    let b = text.format_energy_fe(ledger.available(energy))
    let c = text.format_fluid_mb(81_000i64 / 81i64)
    (a, b, c)
}`,
        },
      },
      { type: "h2", id: "ledger", text: "Inventory vs. StorageLedger" },
      {
        type: "list",
        items: [
          "Use `resource.Inventory` for fixed-slot chests, hoppers, and machine input/output slots. It tracks dirty slots with a bitset and supports binary `serialize_bin` / `deserialize_bin`.",
          "Use `resource.StorageLedger` for large bulk networks and autocrafting systems. It supports atomic `reserve`, `reserve_all`, `commit_reserved`, and `drain_deltas` so concurrent jobs never double-spend an ingredient.",
        ],
      },
    ],
  },
  {
    slug: "agents",
    group: "Test & ship",
    title: "Headless scripting, video & MCP",
    short: "Scripting, video & MCP",
    readTime: "4 min",
    summary: "Drive a real Minecraft client headlessly with deterministic seeds, record frame-locked .mp4 or .mvid clips, diff PNGs, and connect MCP agents.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Status",
        text: "Headless control, PNG diffing, and MCP work today. The in-game block/entity proxy and live video recorder land in Wave 6 (`BLK-004`).",
      },
      {
        type: "p",
        text: "Every guide in these docs can be run headlessly without touching your mouse or keyboard. Create a clean flat world with `marrow arena-init` (default seed `0x6D6172726F77`, ASCII \"marrow\", `120265299357559`), then launch Minecraft with `--agent --headless --seed 0x6D6172726F77` to start Marrow's loopback server on `127.0.0.1` and drive it from the terminal, CI, or an MCP client.",
      },
      { type: "h2", id: "security", text: "Locked to localhost" },
      {
        type: "p",
        text: "At startup the agent generates a fresh 256-bit Bearer token and writes the bound port to `<gameDir>/.marrow/control.json`. Any request missing the Bearer token, carrying an unexpected `Host` header, or sending a browser `Origin` or `Sec-Fetch-Site` header gets rejected with `403`.",
      },
      { type: "h2", id: "verbs", text: "marrow drive verbs" },
      {
        type: "p",
        text: "Under the hood, `marrow/bot` queues structured jobs onto a `BotController` and emits `VirtualInput` frames so your real OS cursor stays free.",
      },
      {
        type: "table",
        headers: ["Verb", "What it does"],
        rows: [
          ["goto <x,y,z>", "Pathfinds to a block coordinate using `ai.AStar3D` with stuck detection."],
          ["look at <x,y,z>", "Turns smoothly toward a world point or target entity."],
          ["dig <x,y,z>", "Breaks the block at the given coordinates."],
          ["place <x,y,z>", "Places the held block onto the target face."],
          ["interact <x,y,z>", "Right-clicks a block or entity (opens screens, toggles switches)."],
          ["attack [ticks]", "Swings the active weapon (or attacks toward target coordinates)."],
          ["inspect <x,y,z>", "Returns block state, inventory contents, and network metadata."],
          ["wait --frames <n>", "Pauses wall time and advances an exact number of rendered frames."],
          ["events --since <seq>", "Streams structured bot events (job done, chat, damage, stuck)."],
          ["shot -o <file.png>", "Captures a PNG (`--stage final|world|ui`)."],
          ["record start|stop", "Records `.mp4` or lossless `.mvid` in `realtime` or `--fixed-step` mode."],
          ["trace -o <file.json>", "Exports a Perfetto-compatible timing trace for profiling."],
        ],
      },
      { type: "h2", id: "recording", text: "Realtime vs. fixed-step video" },
      {
        type: "p",
        text: "`marrow/video` manages a zero-stall PBO ring (`PboRing`) and deterministic frame pacer (`RecordPacer`). Pick the pacing mode and container that fit your task:",
      },
      {
        type: "list",
        items: [
          "`--realtime` drops or skips frames if the GPU falls behind, matching what a live player sees.",
          "`--fixed-step` locks simulation time to the recording framerate (for example 60 fps = 1 frame per step) so two runs with the same `--seed` produce frame-identical video even on different machines.",
          "`.mp4` streams to `ffmpeg` for compact shareable clips; `.mvid` is Marrow's built-in pure-Blood RLE RGBA8 container with zero external encoder dependency. Convert PNG, MP4, or `.mvid` outputs to WebP or VP9 WebM with `marrow encode-web`, or run the full docs manifest with `marrow capture-docs`.",
        ],
      },
      { type: "h2", id: "example", text: "Script a capture and diff two frames" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow drive goto 0,64,0
marrow drive look at 0,65,3
marrow drive record start clip.mp4 --fixed-step --fps 60
marrow drive attack
marrow drive wait --frames 30
marrow drive record stop
marrow drive shot --stage final -o after.png
marrow diff-png before.png after.png --out-diff diff.png --json`,
      },
      { type: "h2", id: "mcp", text: "Connect an MCP client" },
      {
        type: "p",
        text: "Run `marrow mcp` over stdio JSON-RPC 2.0 so coding agents can inspect the semantic UI tree, click widgets, step frames, read logs, and capture screenshots without scraping pixels.",
      },
      {
        type: "code",
        lang: "json",
        label: "mcp.json",
        code: `{
  "mcpServers": {
    "marrow": {
      "command": "marrow",
      "args": ["mcp", "--game-dir", "/path/to/minecraft"]
    }
  }
}`,
      },
    ],
  },
  {
    slug: "sharing-and-kits",
    group: "Test & ship",
    title: "Bundling & sharing UI kits",
    short: "Bundling & kits",
    readTime: "3 min",
    summary: "Publish mods, reusable libraries, UI kits, and modpacks as source-only .marrow archives with SemVer ranges and a non-transitive capability firewall.",
    blocks: [
      {
        type: "p",
        text: "Every shareable package uses one `marrow.blood` manifest tagged with a `manifest.PkgKind`. Packs never ship precompiled binaries. They ship as source-only `.marrow` archives and compile locally into one `.clot` image.",
      },
      { type: "h2", id: "kinds", text: "Four package kinds" },
      {
        type: "table",
        headers: ["Kind", "Manifest header", "When to use it"],
        rows: [
          [".Mod", "`Mod { ... }`", "Stateful runtime mod with its own slot in the fused mod table."],
          [".Library", "`Library { ... }`", "Reusable logic, math, or codecs with zero hook-slot overhead."],
          [".Kit", "`Kit { ... }`", "Composable UI, network, or gameplay kit consumed by other mods."],
          [".Pack", "`Pack { ... }`", "Root modpack pinning dependency versions and explicit capability grants."],
        ],
      },
      { type: "h2", id: "manifests", text: "Authoring a Kit and a Pack" },
      {
        type: "p",
        text: "Dependencies use standard SemVer ranges (`^0.1.0`, `>=0.1.0, <0.3.0`, or bare strings for `*`) resolved by `marrow/semver`. You can also declare virtual `provides` tokens, `optional_deps`, and `breaks` constraints.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "Kit manifest",
            lang: "blood",
            code: `Kit {
    id: "ember-kit"
    name: "Ember UI Kit"
    version: "0.2.0"
    license: "MIT"
    authors: ["Your Name"]
    provides: ["ui.forge-theme@1"]
    exports: ["ember_kit.panel", "ember_kit.gauge"]
    deps: []
}`,
          },
          {
            label: "Pack manifest",
            lang: "blood",
            code: `Pack {
    id: "ember-pack"
    name: "Ember Pack"
    version: "1.0.0"
    license: "MIT"
    mc: ["26.1.2"]
    deps: [
        Dep { id: "ember", req: "^0.2.0" },
        Dep { id: "ember-kit", req: ">=0.2.0, <0.4.0" },
    ]
    optional_deps: ["coords"]
    breaks: [Dep { id: "legacy-ember", req: "<1.0.0" }]
    // Only the root Pack can approve privileged host caps.
    allow_caps: []
}`,
          },
        ],
      },
      { type: "h2", id: "firewall", text: "Non-transitive capability firewall" },
      {
        type: "p",
        text: "Capabilities never leak across dependencies. If a library asks for `.Fs`, `.NetRaw`, or `.Process`, a downstream mod cannot silently inherit or approve it. Only the user's root `.Pack` can grant privileged caps via `allow_caps`. Nested `Pack` entries are rejected.",
      },
      { type: "h2", id: "archives", text: "Source-only .marrow archives" },
      {
        type: "list",
        items: [
          "Every archive begins with the `MRWPKG01` magic header and is bounded to 4,096 entries, 64 MiB uncompressed, and a 100:1 expansion ratio (rejecting zip bombs and path traversal).",
          "`manifest.validate_marrow_archive` rejects forbidden precompiled binary extensions (`.dll`, `.so`, `.dylib`, `.exe`, `.class`, `.jar`, `.wasm`).",
          "Because only Blood source and static assets are distributed, every mod compiles natively for the player's OS and CPU during `marrow fuse`.",
        ],
      },
      { type: "h2", id: "inspect-tree", text: "Fuse, inspect the tree, and lock" },
      {
        type: "p",
        text: "Use `marrow tree` to review the resolved dependency graph, `marrow fuse` to build the immutable `pack.clot`, and `marrow inspect` to verify the BLAKE3-256 digest.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow tree ./mods
marrow fuse ./mods -o pack.clot
marrow inspect pack.clot`,
      },
      {
        type: "p",
        text: "The deterministic v2 lockfile format already lives in `packages/core/manifest/lockfile_v2.blood`; the matching `marrow lock` CLI subcommand is wiring up next.",
      },
    ],
  },
];