import type { CodeLang } from "../lib/highlight";

export interface DocCodeTab {
  label: string;
  lang: CodeLang;
  code: string;
}

export interface DocBlock {
  type: "p" | "h2" | "h3" | "code" | "callout" | "list" | "table";
  text?: string;
  id?: string;
  lang?: CodeLang;
  code?: string;
  tabs?: DocCodeTab[];
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string };
  tone?: "info" | "warn";
  title?: string;
  items?: string[];
  headers?: string[];
  rows?: string[][];
}

export interface DocPage {
  slug: string;
  group: string;
  title: string;
  short: string;
  readTime: string;
  summary: string;
  blocks: DocBlock[];
}

export const DOC_PAGES: DocPage[] = [
  {
    slug: "quickstart",
    group: "Start",
    title: "Quickstart in 60 seconds",
    short: "Quickstart",
    readTime: "2 min",
    summary: "Install the single native CLI, patch a PrismLauncher instance, and press B in-game without touching Mixin.",
    blocks: [
      { type: "p", text: "You don't need Gradle wrappers, 400 MB of cached mappings, or an afternoon to write a Minecraft mod. Marrow ships as one native CLI plus a tiny Java host adapter (< 1,200 LOC total across 1.7.10, 1.21.1, and 26.1.2)." },
      { type: "h2", id: "install", text: "1. Install the CLI" },
      {
        type: "code",
        tabs: [
          { label: "Windows", lang: "shell", code: "irm https://marrowmc.com/install.ps1 | iex" },
          { label: "macOS / Linux", lang: "shell", code: "curl -fsSL https://marrowmc.com/install.sh | sh" },
        ],
      },
      { type: "h2", id: "attach", text: "2. Attach to PrismLauncher" },
      { type: "p", text: "Pick any existing instance running Minecraft 1.7.10 (LWJGL3ify), 1.21.1 (Vanilla or NeoForge + Sodium), or 26.1.2. Marrow drops a fused pack.clot alongside the JVM agent flag — leaving your vanilla JAR untouched." },
      {
        type: "code",
        lang: "shell",
        code: `marrow install --prism "1.21.1"
# Launches with Bloodstream (B), Vitals (F6), Optic (C/F7), Probe (F8), Siphon (F9)`,
      },
      { type: "h2", id: "scaffold", text: "3. Scaffold and test a mod" },
      { type: "p", text: "Every new mod starts with a single 11-line Blood file, a declarative marrow.blood manifest, and a deterministic SimHost test that runs with zero JVM." },
      {
        type: "code",
        lang: "shell",
        code: `marrow new compass-hud
cd compass-hud
marrow test
marrow dev --mc 1.21.1`,
        disclosureLabel: "Peek at what marrow new creates",
        disclosureCode: {
          lang: "text",
          code: `compass-hud/
├── marrow.blood     # manifest (id, side, mc versions, caps: [])
├── package.blood    # Blood package descriptor (depends on marrow)
└── src/
    ├── lib.blood    # your 11-line mod + SimHost tests
    └── ...          # optional modules`,
        },
      },
      { type: "callout", tone: "info", title: "Try pressing B right now", text: "Tap the B key anywhere on this website to preview Marrow's in-game shader drawer. In Minecraft, the exact same 1-draw-call panel opens over 1.7.10, 1.21.1, and 26.1.2." },
      { type: "h2", id: "commands", text: "The 12 CLI subcommands" },
      {
        type: "table",
        headers: ["Command", "What it does"],
        rows: [
          ["marrow new <mod>", "Creates a starter mod with marrow.blood and a SimHost test."],
          ["marrow check", "Typechecks and enforces the strict Tier-DAG across packages."],
          ["marrow test", "Runs Blood tests inside SimHost with zero JVM."],
          ["marrow build", "Compiles a single .marrow artifact."],
          ["marrow fuse", "Builds pack.clot, generated_dispatch.blood, and marrow.dll/.dylib/.so."],
          ["marrow dev", "Watches files for ~315 ms incremental builds and live hot reloads."],
          ["marrow install --prism", "Configures a 1.7.10, 1.21.1, or 26.1.2 PrismLauncher instance."],
          ["marrow drive <cmd>", "Calls state, tree, act, wait, shot, bench, or logs over loopback."],
          ["marrow mcp", "Runs the 7-tool stdio JSON-RPC 2.0 MCP server for agents."],
          ["marrow skill", "Prints the embedded agent SKILL.md guide."],
          ["marrow bench", "Runs the 200-mod synthetic boot & SoA benchmark harness."],
          ["marrow audit-legacy <dir>", "Inspects a legacy mods/ folder for JAR/JSON/Mixin startup weight."],
        ],
      },
    ],
  },
  {
    slug: "first-mod",
    group: "Start",
    title: "Your first 12-line mod",
    short: "First mod",
    readTime: "3 min",
    summary: "Start with marrow.Host alone. Unlock Ui, Gpu, Sim, and SimHost tests only when you actually need them.",
    blocks: [
      { type: "p", text: "Marrow's public SDK (namespace marrow) deliberately exposes only five orthogonal services: Host, Ui, Gpu, Sim, and SimHost. If a function reads time or keys, it lives on Host. If it draws a box, it lives on Ui. There is zero overlap to memorize." },
      { type: "h2", id: "step-1", text: "Step 1 — Host only" },
      { type: "p", text: "Blood tracks every effect in a function's needs { ... } clause. To greet yourself in the runtime log whenever you join, ask for marrow.Host and nothing else." },
      {
        type: "code",
        lang: "blood",
        code: `namespace greet

pub fn on_init() needs { marrow.Host } {
    let ver: u32 = marrow.Host.mc_version()
    marrow.Host.log(1u8, "hello from Blood on MC {ver}!")
}`,
      },
      { type: "h2", id: "step-2", text: "Step 2 — Add a HUD card (marrow.Ui)" },
      { type: "p", text: "Ui gives you eight immediate-mode primitives: panel, tab, button, slider, toggle, text, input, and plot. Every widget draws in one batched SDF draw call and automatically emits a semantic node to GET /tree." },
      {
        type: "code",
        lang: "blood",
        code: `namespace greet

pub fn on_hud() needs { marrow.Host, marrow.Ui } {
    let (x, y, z) = marrow.Host.pos()
    let box = marrow.Rect { x: 16.0, y: 16.0, w: 200.0, h: 46.0 }
    if marrow.Ui.panel("coords", "Where am I?", box) {
        marrow.Ui.text("xyz", "{x:.0}, {y:.0}, {z:.0}", 26.0, 42.0, 0xF2F2EFFF)
    }
}`,
        disclosureLabel: "Show marrow.blood manifest",
        disclosureCode: {
          lang: "blood",
          code: `Mod {
    id: "greet"
    name: "Greet & Coords"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    deps: []
}`,
        },
      },
      { type: "h2", id: "step-3", text: "Step 3 — Touch the camera or shader (marrow.Gpu)" },
      { type: "p", text: "Notice that in Blood, let is mutable by default, comments use //, and every top-level item writes pub or priv explicitly. To toggle a gentle spyglass zoom on C, add .Render and .Input to caps." },
      {
        type: "code",
        lang: "blood",
        code: `pub fn on_frame() needs { marrow.Host, marrow.Gpu } {
    let scale: f32 = if marrow.Host.key(67u32) { 0.35f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
}`,
      },
      { type: "h2", id: "step-4", text: "Step 4 — Test in SimHost (zero JVM)" },
      { type: "p", text: "SimHost implements Host, Ui, Gpu, and Sim inside deterministic in-memory state. You can press keys, advance ticks, and assert UI trees before Minecraft ever opens." },
      {
        type: "code",
        lang: "blood",
        code: `test "coords panel renders cleanly" {
    let host = marrow.SimHost.new()
    host.tick(1.0f32 / 60.0f32)
    host.run(fn() { greet.on_hud() })
    assert host.ui_node_count() == 2u32
}`,
      },
    ],
  },
  {
    slug: "hot-reload",
    group: "Build",
    title: "Sub-second hot reload & the trap firewall",
    short: "Hot reload",
    readTime: "3 min",
    summary: "Save a file, wait ~315 ms, keep every tick and block in your world. Even if your edit panics, Minecraft stays alive.",
    blocks: [
      { type: "p", text: "In a traditional 300-mod pack, changing one line in a HUD mod can cost you 45 to 80 seconds just to stare at the title screen again. Under marrow dev, your edited mod compiles as a tiny isolated shared library (--dev --cdylib --rt-prefix bmod) and swaps into one of 256 hot-reload override slots while you stand inside your world." },
      { type: "h2", id: "how-swap-works", text: "How a live swap keeps your state" },
      {
        type: "list",
        items: [
          "marrow dev rebuilds only the changed mod (measured at 315 ms incremental on blood 0.0.12 Windows).",
          "The runtime copies the new library into a versioned shadow directory and calls BMOD_OP_SERIALIZE on the old instance.",
          "It loads the new library, replays BMOD_OP_DESERIALIZE, swaps the slot pointer atomically, and resumes dispatching.",
          "On Windows, retired Blood shared libraries are never passed to FreeLibrary (which would tear down TLS slots); their handles stay parked and stale shadow files sweep cleanly on next launch.",
        ],
      },
      {
        type: "code",
        lang: "c",
        code: `// Single 7-opcode entry exported by every dev-mode mod
int64_t bmod_entry(uint64_t op, uint64_t a0, uint64_t a1);
// 0=ABI_VER  1=INIT  2=SHUTDOWN  3=DISPATCH
// 4=SERIALIZE  5=DESERIALIZE  6=HOOKS_MASK`,
      },
      { type: "h2", id: "firewall", text: "The 3-strike trap firewall" },
      { type: "p", text: "Every native export arms Blood's automatic --cdylib trap boundary. An out-of-bounds slice read or failed assert never crashes the JVM or corrupts your save file." },
      {
        type: "callout",
        tone: "warn",
        title: "3 traps in 60 frames = quarantine",
        text: "When a mod traps once, Marrow catches the code and message, logs it to GET /logs, and finishes the frame. If it traps 3 times within 60 frames, Marrow flips enabled = false on that slot and increments quarantined_count so your framerate never stalls in a panic loop. Save a fix and the next hot reload revives it.",
      },
    ],
  },
  {
    slug: "agents",
    group: "Build",
    title: "Agent-first headless driving & MCP",
    short: "Agents & MCP",
    readTime: "3 min",
    summary: "Drive a real Minecraft client with zero focus stealing, virtual cursors, deterministic frame stepping, and 7 MCP tools.",
    blocks: [
      { type: "p", text: "Automating Minecraft usually meant hijacking your mouse, praying a window stayed focused, and scraping blurry screenshots. Marrow embeds a tiny loopback HTTP/1.1 control server right inside the native runtime — enabled with --agent (and --headless to hide the window via GLFW_VISIBLE = false)." },
      { type: "h2", id: "security", text: "Locked to localhost by default" },
      { type: "p", text: "On startup, the runtime writes <gameDir>/.marrow/control.json (mode 0600 on POSIX) holding a bound port and a fresh 256-bit CSPRNG Bearer token. Any request missing the Bearer token, carrying a wrong Host header, or presenting a browser Origin / Sec-Fetch-Site header is rejected with 403." },
      { type: "h2", id: "endpoints", text: "The 7 canonical endpoints" },
      {
        type: "table",
        headers: ["Endpoint", "Purpose"],
        rows: [
          ["GET /state", "Version, frame index, camera pose, tick, clock mode, and trap counts."],
          ["GET /tree", "Full semantic UI tree emitted by every marrow.Ui call this frame."],
          ["POST /act", "Injects clicks, keys, or slider changes into the virtual cursor — never warps your OS mouse."],
          ["GET /screenshot", "Captures raw PNG from a PBO (?stage=final|world|ui&region=x,y,w,h)."],
          ["POST /wait", "Pauses wall time and steps an exact number of frames via VirtualClock."],
          ["GET /bench", "Returns boot_us, clot_mmap_us, dispatch_ns, and per-mod timings."],
          ["GET /logs?since=<seq>", "Streams structured logs and caught trap details since a sequence ID."],
        ],
      },
      { type: "h2", id: "drive-cli", text: "Driving from the CLI or MCP" },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `# Inspect the open B drawer, switch to Solas, grab a clean frame
marrow drive act '{"key":"B"}'
marrow drive tree
marrow drive act '{"click":"pack:solas"}'
marrow drive wait --frames 40
marrow drive shot --stage final -o solas.png`,
          },
          {
            label: "MCP config",
            lang: "json",
            code: `{
  "mcpServers": {
    "marrow": {
      "command": "marrow",
      "args": ["mcp", "--mc", "1.21.1"]
    }
  }
}`,
          },
        ],
      },
    ],
  },
  {
    slug: "worldgen-and-factories",
    group: "Build",
    title: "Worldgen & 10,000-machine factories",
    short: "Worldgen & factories",
    readTime: "3 min",
    summary: "Drop object-per-pipe pointer chasing. Pack factories into flat Structure-of-Arrays buffers and sync them in 24 bytes.",
    blocks: [
      { type: "p", text: "Late-game tech packs bog down because ten thousand pipes each allocate a JVM block entity, scatter across gigabytes of heap, and serialize bloated NBT blobs every tick. marrow/sim replaces that graph with MachineWorld — a flat Structure-of-Arrays kernel compiled straight to native machine code." },
      { type: "h2", id: "soa", text: "Wiring a factory network" },
      {
        type: "code",
        lang: "blood",
        code: `namespace factory

pub fn build_line() needs { marrow.Sim } {
    let src: u32 = marrow.Sim.node_add(.Extractor, 0, 64, 0, 40u16)
    let pipe: u32 = marrow.Sim.node_add(.Conduit, 1, 64, 0, 40u16)
    let dst: u32 = marrow.Sim.node_add(.Smelter, 2, 64, 0, 20u16)
    marrow.Sim.node_link(src, pipe, 40u16)
    marrow.Sim.node_link(pipe, dst, 40u16)
}

pub fn on_server_tick() needs { marrow.Sim } {
    let _moved: u64 = marrow.Sim.node_step(1u32)
}`,
      },
      { type: "h2", id: "sync", text: "Zero-copy singleplayer channels" },
      { type: "p", text: "Mods with side: .Both talk between server and client using marrow.Host.send and recv. In singleplayer, PacketArena (two 128 KiB lock-free SPSC rings) hands your @repr(C) struct across with zero heap allocation or JSON encoding. In multiplayer, the exact same bytes bridge over one blood:raw payload channel." },
      {
        type: "code",
        lang: "blood",
        code: `@repr(C) @derive(Copy)
pub struct SiphonSyncMsg {
    pub tick: u64,
    pub node_count: u32,
    pub total_energy: u64,
    pub throughput_per_s: u32,
} // exactly 24 bytes`,
      },
      { type: "h2", id: "worldgen", text: "Custom noise and ore veins" },
      { type: "p", text: "Subscribe to HOOK_CHUNK_GEN with caps: [.Gen]. marrow/sim includes deterministic integer-hashed 2D value noise so chunk terrain matches across Windows, macOS, and Linux without floating-point drift." },
      {
        type: "code",
        lang: "blood",
        code: `pub fn on_chunk_gen(cx: i32, cz: i32) needs { marrow.Sim } {
    let seed: u64 = marrow.Sim.seed()
    let wx: f32 = (cx * 16).to_f32()
    let wz: f32 = (cz * 16).to_f32()
    let n: f32 = sim.value_noise_2d(seed, wx * 0.02f32, wz * 0.02f32)
    let h: i32 = 64 + (n * 18.0f32).to_i32()
    marrow.Sim.emit_column(cx, cz, 0u32, 0u32, h, 1u16)
}`,
      },
    ],
  },
  {
    slug: "architecture",
    group: "Deep dive",
    title: "Why it's so fast (.clot, HostFrame & 1.7.10→26.1.2)",
    short: "Architecture",
    readTime: "4 min",
    summary: "One 64-byte-aligned mmap image, one 4,096-byte shared frame, a 0.3 ns bitmask gate, and ten C ABI functions.",
    blocks: [
      { type: "p", text: "Most mod loaders do the exact same work on every launch: unzip 300 JARs, run ASM and Mixin over half of Minecraft, and parse 52,042 JSON recipes into garbage-collected objects. In a real ATM10: To the Sky launch on a Ryzen 9 9950X3D with NVMe, that adds up to 45.80 s to the title screen plus 33.56 s entering a world (79.36 s total)." },
      { type: "h2", id: "clot", text: "1. Everything fused into one .clot" },
      { type: "p", text: "marrow fuse compiles all of your mods, topological order, hook tables, sorted xxh64 asset index, trigram recipe tables, pre-patched .class blobs, textures, and shader descriptors into a single pack.clot file." },
      {
        type: "list",
        items: [
          "64-byte header starting with CLOTIMG1 and a BLAKE3-256 integrity digest.",
          "256-byte section directory (16 × 16 B entries; 10 canonical sections, 64-byte aligned, addressing up to 256 GiB).",
          "Mapped directly into virtual memory (1 MiB MapViewOfFile measured at 18.2 µs).",
          "Every reader function runs with 0 heap allocations, checked by a compile-time @budget(max_heap_allocs: 0) test.",
        ],
      },
      { type: "h2", id: "hostframe", text: "2. One 4,096-byte HostFrame" },
      { type: "p", text: "Instead of passing dozens of arguments across JNI on every call, the Java host allocates one 128-byte-aligned 4,096 B struct in off-heap memory (Arena.global() on Java 25; MemoryUtil on Java 8/21) plus three lock-free rings (64 KiB EventRing, 64 KiB CmdRing, 256 KiB PacketArena)." },
      {
        type: "table",
        headers: ["Offset", "Size", "Contents"],
        rows: [
          ["0x000..0x07F", "128 B", "Control granule 0: magic MRW1, mc_version_id, active_hooks_mask, dt, viewport, ring pointers."],
          ["0x080..0x0FF", "128 B", "Control granule 1: optional Tier B Sodium G-buffer & shadow FBO handles."],
          ["0x100..0x1FF", "256 B", "World, camera, player health/food, pointer, scroll, and 512-bit key bitmap."],
          ["0x200..0x3FF", "512 B", "Model-view / projection matrices, frustum planes, FOV & freecam overrides."],
          ["0x400..0x5FF", "512 B", "Telemetry (boot_us, clot_mmap_us, dispatch_ns) and VirtualClock controls."],
          ["0x600..0xCFF", "1,792 B", "Embedded std140 BloodUbo (448 floats) for zero-copy shader uniforms."],
          ["0xD00..0xFFF", "768 B", "UTF-8 status and overlay scratch exchange."],
        ],
      },
      { type: "h2", id: "versions", text: "3. Three Minecraft eras, one binary" },
      { type: "p", text: "Your compiled Blood mod never mentions a single Minecraft class name. All version quirks live inside tiny host adapters under marrow/host (< 1,200 LOC combined, zero ASM JAR, zero Mixin)." },
      {
        type: "table",
        headers: ["Target", "Adapter size", "Key quirk handled for you"],
        rows: [
          ["MC 26.1.2 (Java 25)", "~160 LOC", "FFM critical(false) (13.3 ns/call) + GlCommandEncoder sampler unbinding."],
          ["MC 1.21.1 (Java 21)", "~200 LOC", "Vanilla & NeoForge + optional Sodium 0.6.13 Forward+ pass hooks."],
          ["MC 1.7.10 (LWJGL3ify)", "~210 LOC", "Hooks before ldc \"hand\" depth clear, depth RBO blit, and SDL3 input."],
          ["Dedicated Server", "~80 LOC", "Zero-GL tick, player join/leave, and blood:raw plugin channel."],
        ],
      },
    ],
  },
];

export const DOC_BY_SLUG = Object.fromEntries(DOC_PAGES.map((d) => [d.slug, d])) as Record<string, DocPage>;
