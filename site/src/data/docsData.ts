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
    title: "Quickstart",
    short: "Quickstart",
    readTime: "2 min",
    summary: "Build the Marrow CLI from source, attach it to a PrismLauncher instance, and run your first mod test.",
    blocks: [
      {
        type: "p",
        text: "Marrow is a standalone mod loader for vanilla Minecraft 1.7.10, 1.21.1, and 26.1.2. No Forge, NeoForge, Fabric, or Mixin required. It needs no Gradle wrapper or mapping cache — just Git and the Blood compiler (0.0.12 or 0.0.13).",
      },
      { type: "h2", id: "build", text: "Build the CLI" },
      {
        type: "code",
        tabs: [
          {
            label: "Windows",
            lang: "shell",
            code: `git clone https://github.com/Hona/marrow.git
cd marrow
blood build cli.main -o marrow.exe --opt=2`,
          },
          {
            label: "macOS / Linux",
            lang: "shell",
            code: `git clone https://github.com/Hona/marrow.git
cd marrow
blood build cli.main -o marrow --opt=2`,
          },
        ],
      },
      { type: "h2", id: "attach", text: "Attach to PrismLauncher" },
      {
        type: "p",
        text: "Attach Marrow to a vanilla PrismLauncher instance for 1.7.10, 1.21.1, or 26.1.2 without modifying your game files or existing saves. Pass --dry-run to preview the patch first.",
      },
      {
        type: "code",
        lang: "shell",
        code: `marrow install --prism 1.21.1`,
      },
      { type: "h2", id: "scaffold", text: "Create and test a mod" },
      {
        type: "p",
        text: "Scaffold a starter Blood mod and run its tests directly in memory using SimHost — no Minecraft launch required.",
      },
      {
        type: "code",
        lang: "shell",
        code: `marrow new compass-hud --ui
marrow test compass-hud
marrow dev compass-hud`,
        disclosureLabel: "Show generated files",
        disclosureCode: {
          lang: "text",
          code: `compass-hud/
├── marrow.blood     # manifest (id, side, mc versions, caps)
├── package.blood    # Blood package descriptor
├── lib.blood        # mod entry hooks
└── tests.blood      # in-memory SimHost test`,
        },
      },
      { type: "h2", id: "commands", text: "CLI commands" },
      {
        type: "table",
        headers: ["Command", "Purpose"],
        rows: [
          ["marrow new <mod>", "Scaffolds a starter mod (add --ui, --gpu, or --sim)."],
          ["marrow check", "Verifies the strict downward package dependency order."],
          ["marrow test [dir]", "Runs Blood tests with an isolated compiler database."],
          ["marrow build <dir>", "Compiles a hot-reloadable shared library for one mod."],
          ["marrow fuse <dir>", "Packs manifests and assets into one .clot image."],
          ["marrow inspect <file>", "Verifies the BLAKE3 digest and prints .clot sections."],
          ["marrow dev <dir>", "Watches source files, rebuilds, and reloads in place."],
          ["marrow install --prism", "Writes a PrismLauncher patch for 1.7.10, 1.21.1, or 26.1.2."],
          ["marrow drive <cmd>", "Controls a running --agent instance over localhost."],
          ["marrow mcp", "Starts the 7-tool stdio JSON-RPC 2.0 MCP server."],
          ["marrow skill", "Prints the self-contained SKILL.md guide for agents."],
          ["marrow bench", "Runs the native fuse, load, and factory tick benchmarks."],
          ["marrow audit-legacy <dir>", "Scans a legacy mods/ folder for JAR and Mixin weight."],
        ],
      },
    ],
  },
  {
    slug: "first-mod",
    group: "Start",
    title: "Your first mod",
    short: "First mod",
    readTime: "3 min",
    summary: "Start with marrow.Host alone. Add Ui, Gpu, Sim, and SimHost tests only when you need them.",
    blocks: [
      {
        type: "p",
        text: "The public SDK (namespace marrow) provides four runtime services — Host, Ui, Gpu, and Sim — plus the SimHost layer for testing without a JVM. Functions declare exactly which services they need.",
      },
      { type: "h2", id: "host", text: "Read game state with Host" },
      {
        type: "p",
        text: "In Blood, a function lists every effect in needs { ... }. Request only marrow.Host to inspect the Minecraft version and write a log line.",
      },
      {
        type: "code",
        lang: "blood",
        code: `namespace greet

pub fn on_init() needs { marrow.Host } {
    let ver: u32 = marrow.Host.mc_version()
    marrow.Host.log(marrow.LogLevel.Info, "ready on MC \${ver}")
}`,
      },
      { type: "h2", id: "ui", text: "Draw a HUD panel with Ui" },
      {
        type: "p",
        text: "Host.pos() returns a Vec3d struct with x, y, and z fields. Ui gives you eight immediate-mode widgets (panel, tab, button, slider, toggle, text, input, and plot) rendered in one batch and mirrored to the UI tree.",
      },
      {
        type: "code",
        lang: "blood",
        code: `namespace coords

pub fn on_hud() needs { marrow.Host, marrow.Ui } {
    let p = marrow.Host.pos()
    let r = marrow.rect(16.0f32, 16.0f32, 196.0f32, 48.0f32)
    let ink = 0xF2F2EFFFu32
    if marrow.Ui.panel("coords", "Position", r) {
        let s = "\${p.x.to_i64()}, \${p.y.to_i64()}, \${p.z.to_i64()}"
        marrow.Ui.text("xyz", s, 26.0f32, 44.0f32, ink)
    }
}`,
        disclosureLabel: "Show marrow.blood manifest",
        disclosureCode: {
          lang: "blood",
          code: `Mod {
    id: "coords"
    name: "Coordinates"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    hooks: [.Hud2d]
    deps: []
}`,
        },
      },
      { type: "h2", id: "gpu", text: "Adjust the camera with Gpu" },
      {
        type: "p",
        text: "In Blood, let bindings are mutable by default (no let mut), comments use //, casts use methods like .to_i64(), and top-level items require pub or priv. Add .Render and .Input to caps for a hold-to-zoom key.",
      },
      {
        type: "code",
        lang: "blood",
        code: `pub fn on_frame() needs { marrow.Host, marrow.Gpu } {
    let held = marrow.Host.key(marrow.KEY_C)
    let scale: f32 = if held { 0.35f32 } else { 1.0f32 }
    marrow.Gpu.set_fov(scale)
}`,
      },
      { type: "h2", id: "test", text: "Test in memory with SimHost" },
      {
        type: "p",
        text: "SimHost implements Host, Ui, Gpu, and Sim inside deterministic in-memory state. Create a session with marrow.sim_new(), wrap calls in provide, inspect st.tree, and close it with marrow.sim_close(move sim).",
      },
      {
        type: "code",
        lang: "blood",
        code: `test "draws coordinates" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        coords.on_hud()
    }
    let ok = std.sync.Shared.with_mutex<marrow.SimState, bool>(
        sim,
        |mut st: marrow.SimState| -> bool {
            st.tree.len() == 2u64
        },
    )
    assert ok
    marrow.sim_close(move sim)
}`,
      },
    ],
  },
  {
    slug: "hot-reload",
    group: "Build",
    title: "Hot reload and crash isolation",
    short: "Hot reload",
    readTime: "2 min",
    summary: "Save a file, wait under a third of a second, and keep playing. If an edit traps, the game stays alive.",
    blocks: [
      {
        type: "p",
        text: "Under marrow dev, only the mod you edited recompiles into a tiny isolated shared library (--dev --cdylib --rt-prefix bmod) and swaps into an active override slot while your world stays open.",
      },
      { type: "h2", id: "swap", text: "How a live swap works" },
      {
        type: "list",
        items: [
          "marrow dev rebuilds only the changed mod (292 ms incremental on Windows).",
          "The runtime copies the new library into a versioned shadow path and asks the old instance to serialize its state.",
          "It loads the new library, restores state, swaps the slot pointer atomically, and resumes.",
          "On Windows, retired Blood shared libraries are never unloaded with FreeLibrary; old shadow files clean up on the next launch.",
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
      { type: "h2", id: "firewall", text: "The 3-strike quarantine" },
      {
        type: "p",
        text: "Every native export runs behind Blood's automatic trap boundary. An out-of-bounds read or failed assertion cannot crash the JVM or corrupt your save.",
      },
      {
        type: "callout",
        tone: "warn",
        title: "3 traps in 60 frames disables the mod slot",
        text: "If a mod traps once, Marrow logs the error to GET /logs and finishes the frame. Three traps within 60 frames pause that slot so your framerate stays steady. Save a fix and the next hot reload restores it.",
      },
    ],
  },
  {
    slug: "agents",
    group: "Build",
    title: "Headless driving and MCP",
    short: "Agents & MCP",
    readTime: "3 min",
    summary: "Drive a real Minecraft client without stealing focus, using virtual input, frame stepping, and 7 MCP tools.",
    blocks: [
      {
        type: "p",
        text: "Launch with --agent to enable Marrow's built-in loopback HTTP/1.1 server (add --headless to hide the window). It binds strictly to 127.0.0.1 and reads a fresh 256-bit Bearer token from <gameDir>/.marrow/control.json.",
      },
      { type: "h2", id: "security", text: "Locked to localhost" },
      {
        type: "p",
        text: "Requests missing the Bearer token, using an unexpected Host header, or carrying a browser Origin or Sec-Fetch-Site header are rejected with 403.",
      },
      { type: "h2", id: "endpoints", text: "Endpoints" },
      {
        type: "table",
        headers: ["Endpoint", "Purpose"],
        rows: [
          ["GET /state", "Version, frame index, camera pose, tick, clock mode, and traps."],
          ["GET /tree", "Semantic UI tree emitted by every marrow.Ui call this frame."],
          ["POST /act", "Injects clicks, keys, or slider changes without moving your OS mouse."],
          ["GET /screenshot", "Captures a PNG (?stage=final|world|ui&region=x,y,w,h)."],
          ["POST /wait", "Pauses wall time and advances an exact number of frames."],
          ["GET /bench", "Returns startup, load, and per-mod timing counters."],
          ["GET /logs?since=<seq>", "Streams structured logs and trap reports since a sequence ID."],
        ],
      },
      { type: "h2", id: "drive-cli", text: "CLI and MCP usage" },
      {
        type: "code",
        tabs: [
          {
            label: "CLI",
            lang: "shell",
            code: `marrow drive act '{"key":"B"}'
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
      "args": ["mcp", "--game-dir", "/path/to/minecraft"]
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
    title: "Worldgen and factories",
    short: "Worldgen & factories",
    readTime: "3 min",
    summary: "Compose domain-neutral flat arrays, resource ledgers, and deterministic noise — zero hardcoded machine enums or per-pipe Java objects.",
    blocks: [
      {
        type: "p",
        text: "Marrow never hardcodes machine names like Extractor, Conduit, or Smelter. Instead, you name and style your own blocks and compose four domain-neutral, zero-allocation Blood libraries: marrow/resource (one 16-byte stack for items, fluids, chemicals, and energy), marrow/graph (chunk-safe CSR transport networks and multiblock validation), marrow/craft (recipes and iterative autocrafting), and marrow/thermo (fixed-point milli-Kelvin heat and fluids).",
      },
      {
        type: "table",
        headers: ["Quantity", "Internal base unit (i64)", "Display options"],
        rows: [
          ["Energy", "1 E (1:1 FE / RF semantics)", "E, FE, RF, J (2.5x display)"],
          ["Fluids & chemicals", "81,000 units = 1 Bucket (1 mB = 81)", "mB, B, ingots"],
          ["Heat", "1 mK (milli-Kelvin, zero NaN)", "K, °C, °F"],
          ["Items", "1 item (no 2.1B i32 cap)", "Exact or K / M / B / T"],
        ],
      },
      { type: "h2", id: "graph", text: "Connect a custom transport network" },
      {
        type: "p",
        text: "Every node lives in a flat chunk-bucketed GridManager keyed by packed 64-bit coordinates. When a chunk unloads, its subgraph sleeps without losing data or splitting networks.",
      },
      {
        type: "code",
        lang: "blood",
        code: `namespace transport

pub fn wire_two_nodes() -> graph.GridManager {
    let grid = graph.GridManager.new(64u64)
    let a = graph.pack_pos(0i32, 64i32, 0i32)
    let b = graph.pack_pos(1i32, 64i32, 0i32)
    let na = grid.add_node(0i32, a, 1u32)
    let nb = grid.add_node(0i32, b, 2u32)
    let _ok = grid.add_edge(na, nb, 100u32, 0u16)
    grid
}

pub fn make_energy_key() -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Energy, 1u32, 0u32)
}`,
      },
      { type: "h2", id: "worldgen", text: "Deterministic noise & biomes" },
      {
        type: "p",
        text: "marrow/noise provides Minecraft-compatible Xoroshiro128++ seeding, Perlin, Simplex, Worley, double-Perlin NormalNoise, flat iterative DensityGraph evaluation (zero recursion), and 6D multi-noise biomes so chunks match bit-for-bit across Windows, macOS, and Linux.",
      },
      {
        type: "code",
        lang: "blood",
        code: `pub fn sample_height(seed: u64, wx: f64, wz: f64) -> i32 {
    let rng = noise.Xoroshiro128pp.from_seed(seed)
    let perlin = noise.PerlinNoise.new(rng)
    let n = perlin.sample2(wx * 0.01f64, wz * 0.01f64)
    64i32 + (n * 24.0f64).to_i32()
}`,
      },
      {
        type: "callout",
        title: "Full standalone content bridge in progress",
        text: "The domain-neutral packages (resource, graph, craft, storage, noise, combat, ai, content, mesh, chunk) are built and unit-tested today. The standalone Java host bridge that registers custom placeable blocks and batched 256 KiB chunk buffers is landing next.",
      },
    ],
  },
  {
    slug: "architecture",
    group: "Deep dive",
    title: "Architecture",
    short: "Architecture",
    readTime: "4 min",
    summary: "How Marrow keeps startup and frame overhead tiny using .clot images, HostFrame, and thin Java bridges.",
    blocks: [
      {
        type: "p",
        text: "Traditional mod loaders repeat the same work on every launch: unzipping hundreds of JARs, rewriting bytecode at load time, and parsing thousands of JSON recipes into heap objects. On a real ATM10: Sky instance (329 JARs), that took 45.80 s to the title screen and 79.36 s to enter a world.",
      },
      { type: "h2", id: "clot", text: "Packed .clot images" },
      {
        type: "p",
        text: "marrow fuse combines your mod manifests, dependency order, hook tables, sorted asset index, and binary data into one immutable pack.clot file verified with BLAKE3-256 and mapped directly into memory (mmap).",
      },
      {
        type: "list",
        items: [
          "64-byte header starting with CLOTIMG1 and a BLAKE3-256 digest.",
          "256-byte section directory covering 10 canonical 64-byte-aligned sections.",
          "Zero-allocation readers verified with @budget(max_heap_allocs: 0).",
          "Warm 200-mod pack load measured at 32.6 µs (+21.1 µs BLAKE3 verification).",
        ],
      },
      { type: "h2", id: "hostframe", text: "Shared 4,096-byte HostFrame" },
      {
        type: "p",
        text: "Instead of passing dozens of fields across JNI on every call, the Java host allocates one off-heap 4,096-byte struct (Java 25 Arena.global() — one clean canonical path, zero fallbacks) plus lock-free event, command, and packet rings.",
      },
      {
        type: "table",
        headers: ["Offset", "Size", "Contents"],
        rows: [
          ["0x000..0x07F", "128 B", "Control: magic MRW1, version ID, hook mask, dt, viewport, ring pointers."],
          ["0x080..0x0FF", "128 B", "Optional renderer G-buffer and shadow framebuffer handles."],
          ["0x100..0x1FF", "256 B", "World, camera, player state, pointer, scroll, and 512-bit key bitmap."],
          ["0x200..0x3FF", "512 B", "Matrices, frustum planes, FOV, and camera overrides."],
          ["0x400..0x5FF", "512 B", "Timing telemetry and VirtualClock controls."],
          ["0x600..0xCFF", "1,792 B", "Embedded std140 shader uniform block."],
          ["0xD00..0xFFF", "768 B", "UTF-8 status and overlay scratch exchange."],
        ],
      },
      { type: "h2", id: "versions", text: "Three Minecraft eras, one binary" },
      {
        type: "p",
        text: "Your compiled Blood mod never references a Minecraft class name directly. Version-specific glue stays inside the thin marrow/host adapter.",
      },
      {
        type: "table",
        headers: ["Target", "Key bridge detail"],
        rows: [
          ["MC 26.1.2 (Java 25)", "Verified standalone vanilla client bridge (direct Mojang JAR, zero other loaders)."],
          ["MC 1.21.1 (Java 25)", "Verified standalone vanilla client bridge (Java 25 + official LWJGL 3.4.1, zero other loaders)."],
          ["MC 1.7.10", "Planned: pending a clean Forge-free standalone shim (BLK-009)."],
          ["Dedicated Server", "Headless tick, player lifecycle, and binary mod messaging channel."],
        ],
      },
    ],
  },
];

export const DOC_BY_SLUG = Object.fromEntries(DOC_PAGES.map((d) => [d.slug, d])) as Record<string, DocPage>;
