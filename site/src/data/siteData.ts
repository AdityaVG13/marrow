export interface ShaderLook {
  id: string;
  name: string;
  short: string;
  src: string;
  fps1080?: string;
  fps1440?: string;
  mood: string;
  tint: string;
}

export const SUNSET_LOOKS: ShaderLook[] = [
  { id: "vanilla", name: "Vanilla", short: "Vanilla", src: "/media/rtx-sunset-vanilla.webp", fps1080: "1,679.5 FPS", fps1440: "2,134.9 FPS", mood: "Crisp unshaded baseline", tint: "none" },
  { id: "comp", name: "Comp. Reimagined", short: "Reimagined", src: "/media/rtx-sunset-comp.webp", fps1080: "910.3 FPS", fps1440: "473.9 FPS", mood: "Warm blocky clouds & golden bounce", tint: "sepia(0.18) saturate(1.22) brightness(1.04)" },
  { id: "unbound", name: "Comp. Unbound", short: "Unbound", src: "/media/rtx-sunset-unbound.webp", fps1080: "892.2 FPS", fps1440: "463.7 FPS", mood: "Realistic water & soft volumetric sky", tint: "sepia(0.12) saturate(1.18) contrast(1.06)" },
  { id: "bsl", name: "BSL", short: "BSL", src: "/media/rtx-sunset-bsl.webp", fps1080: "807.2 FPS", fps1440: "430.8 FPS", mood: "Clean sunlit warmth & gentle bloom", tint: "sepia(0.15) brightness(1.08) contrast(0.98)" },
  { id: "solas", name: "Solas", short: "Solas", src: "/media/rtx-sunset-solas.webp", mood: "Amber horizon & vivid crepuscular rays", tint: "sepia(0.28) saturate(1.32) contrast(1.08)" },
  { id: "insanity", name: "Insanity", short: "Insanity", src: "/media/rtx-sunset-insanity.webp", mood: "Moody mist & desaturated twilight", tint: "saturate(0.45) contrast(1.2) brightness(0.82)" },
  { id: "astralex", name: "AstraLex", short: "AstraLex", src: "/media/rtx-sunset-astralex.webp", mood: "High-contrast sunset glow & crisp stars", tint: "saturate(1.36) contrast(1.15) brightness(1.02)" },
];

export const LOOK_BY_ID = Object.fromEntries(SUNSET_LOOKS.map((l) => [l.id, l])) as Record<string, ShaderLook>;

export interface BootRaceLane {
  id: string;
  label: string;
  meta: string;
  seconds: number;
  display: string;
  isMarrow?: boolean;
  modeled?: boolean;
  phases: { at: number; text: string }[];
}

export const BOOT_RACE_LANES: BootRaceLane[] = [
  {
    id: "marrow",
    label: "Marrow",
    meta: "200 mods · .clot",
    seconds: 0.012,
    display: "< 1 ms",
    isMarrow: true,
    modeled: true,
    phases: [
      { at: 0, text: "mmap pack.clot (18.2 µs)" },
      { at: 0.4, text: "BLAKE3 verify + static table" },
      { at: 1, text: "Mounted. Waiting on you." },
    ],
  },
  {
    id: "neoforge",
    label: "NeoForge 1.21.1",
    meta: "5 JARs",
    seconds: 15.19,
    display: "15.19 s",
    phases: [
      { at: 0, text: "Scanning 5 JAR archives" },
      { at: 0.35, text: "Booting ModLauncher + ASM" },
      { at: 0.72, text: "Baking atlases (shader prewarm 39.5 ms)" },
      { at: 1, text: "Title screen (15.19 s)" },
    ],
  },
  {
    id: "fabric",
    label: "Fabric 26.1.2",
    meta: "26 JARs · 133 sub",
    seconds: 24.0,
    display: "24.0 s",
    phases: [
      { at: 0, text: "Expanding 133 nested JiJ JARs" },
      { at: 0.4, text: "Resolving Mixin refmaps" },
      { at: 0.78, text: "Compiling resource reload" },
      { at: 1, text: "Title screen (24.0 s)" },
    ],
  },
  {
    id: "gtnh",
    label: "GTNH 1.7.10",
    meta: "151 JARs",
    seconds: 46.0,
    display: "46.00 s",
    phases: [
      { at: 0, text: "LWJGL3ify J25 + FML scan" },
      { at: 0.3, text: "Transforming 151 JARs" },
      { at: 0.65, text: "PreInit / Init / PostInit" },
      { at: 1, text: "Title screen (46.00 s)" },
    ],
  },
  {
    id: "atm10",
    label: "ATM10: Sky",
    meta: "330 JARs",
    seconds: 79.36,
    display: "79.36 s",
    phases: [
      { at: 0, text: "Scanning 330 JARs + Mixins" },
      { at: 0.4, text: "Title reached at 45.80 s" },
      { at: 0.65, text: "Parsing 52,042 JSON recipes (14.77 s)" },
      { at: 0.85, text: "Indexing JEI (19.66 s)" },
      { at: 1, text: "Finally in-game (79.36 s)" },
    ],
  },
];

export interface ModPreset {
  id: string;
  label: string;
  tagline: string;
  lines: number;
  caps: string[];
  code: string;
  manifest: string;
  test: string;
  dispatch: string;
  isTrap?: boolean;
}

export const MOD_PRESETS: ModPreset[] = [
  {
    id: "hello",
    label: "Hello HUD",
    tagline: "11 lines. One service. Same binary on 1.7.10 and 26.1.2.",
    lines: 11,
    caps: ["Hud"],
    code: `namespace hello

pub fn on_hud() needs { marrow.Host, marrow.Ui } {
    let fps: f32 = 1.0f32 / marrow.Host.dt()
    let (x, y, z) = marrow.Host.pos()
    let box = marrow.Rect { x: 14.0, y: 14.0, w: 224.0, h: 48.0 }
    if marrow.Ui.panel("hello", "Marrow", box) {
        marrow.Ui.text("fps", "{fps:.0} FPS · {x:.0}, {y:.0}, {z:.0}", 24.0, 40.0, 0xF2F2EFFF)
    }
}`,
    manifest: `Mod {
    id: "hello"
    name: "Hello HUD"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    deps: []
}`,
    test: `test "hello hud emits panel without a JVM" {
    let host = marrow.SimHost.new()
    host.tick(1.0f32 / 120.0f32)
    host.run(fn() { hello.on_hud() })
    assert host.ui_node_count() == 2u32
}`,
    dispatch: `// Generated by marrow fuse — zero reflection
pub const UNION_HOOKS_MASK: u64 = wire.HOOK_HUD_2D

pub fn dispatch_hud(slot_overrides: [u64; 256]) {
    provide { marrow.Host: host_view, marrow.Ui: ui_view } {
        hello.on_hud()
    }
}`,
  },
  {
    id: "optic",
    label: "Optic Zoom",
    tagline: "Exponential-damped spyglass zoom on C + scroll wheel.",
    lines: 12,
    caps: ["Render", "Input"],
    code: `namespace optic

pub struct State { pub zoom: f32, pub target: f32 }

pub fn on_frame(mut s: State) needs { marrow.Host, marrow.Gpu } {
    let held: bool = marrow.Host.key(67u32) // C
    let (_, dy) = marrow.Host.scroll()
    if held { s.target = math.clamp(s.target + dy * 0.4, 1.5, 20.0) }
    let goal: f32 = if held { s.target } else { 1.0f32 }
    s.zoom = math.lerp(s.zoom, goal, marrow.Host.dt() * 14.0f32)
    marrow.Gpu.set_fov(1.0f32 / s.zoom)
}`,
    manifest: `Mod {
    id: "optic"
    name: "Optic Zoom & Freecam"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Render, .Input]
    deps: []
}`,
    test: `test "holding C tightens FOV smoothly" {
    let host = marrow.SimHost.new()
    let s = optic.State { zoom: 1.0, target: 4.0 }
    host.press(67u32)
    host.tick(0.1f32)
    host.run(fn() { optic.on_frame(s) })
    assert host.last_fov() < 0.5f32
}`,
    dispatch: `pub const UNION_HOOKS_MASK: u64 = wire.HOOK_FRAME_BEGIN | wire.HOOK_INPUT

pub fn dispatch_frame(mut arena: [u8]) {
    let s = wire.state_mut<optic.State>(arena, MOD_0_OFF)
    provide { marrow.Host: host_view, marrow.Gpu: gpu_view } {
        optic.on_frame(s)
    }
}`,
  },
  {
    id: "sunrise",
    label: "Sunrise Gold",
    tagline: "Nudges shader warmth & bloom during golden hour.",
    lines: 10,
    caps: ["Render"],
    code: `namespace sunrise

pub fn on_frame() needs { marrow.Gpu } {
    let t: f32 = marrow.Gpu.time01()
    let dusk: f32 = 1.0f32 - math.clamp(math.abs(t - 0.78) * 10.0, 0.0, 1.0)
    let dry: f32 = 1.0f32 - marrow.Gpu.rain()
    marrow.Gpu.set_knob("warmth", 1.0f32 + dusk * dry * 0.45f32)
    marrow.Gpu.set_knob("bloom", 0.22f32 + dusk * dry * 0.18f32)
}`,
    manifest: `Mod {
    id: "sunrise"
    name: "Sunrise Gold"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Render]
    deps: []
}`,
    test: `test "rain dampens golden hour warmth" {
    let host = marrow.SimHost.new()
    host.set_time01(0.78f32)
    host.set_rain(1.0f32)
    host.run(fn() { sunrise.on_frame() })
    assert host.knob("warmth") == 1.0f32
}`,
    dispatch: `// Zero host syscalls: only marrow.Gpu is provided
pub fn dispatch_frame() {
    provide { marrow.Gpu: gpu_view } {
        sunrise.on_frame()
    }
}`,
  },
  {
    id: "siphon",
    label: "Siphon 10k",
    tagline: "Flat SoA factory kernel stepped in native Blood.",
    lines: 12,
    caps: ["Gen", "Machine", "Hud", "Net"],
    code: `namespace siphon

pub fn on_server_tick() needs { marrow.Sim, marrow.Host } {
    let moved: u64 = marrow.Sim.node_step(1u32)
    let total: u32 = marrow.Sim.node_count()
    let tick: u64 = marrow.Host.frame_index()
    let msg = SiphonSyncMsg {
        tick: tick, node_count: total, total_energy: moved, throughput_per_s: 20u32
    }
    marrow.Host.send(CHAN_SIPHON_SYNC, wire.as_bytes(msg))
}`,
    manifest: `Mod {
    id: "siphon"
    name: "Siphon Logistics"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Gen, .Machine, .Hud, .Net]
    deps: []
}`,
    test: `test "siphon sync packet is exactly 24 bytes" {
    let host = marrow.SimHost.new()
    host.seed_machines(10000u32)
    host.run(fn() { siphon.on_server_tick() })
    assert host.last_packet_len(CHAN_SIPHON_SYNC) == 24u32
}`,
    dispatch: `// Singleplayer sync rides the zero-copy PacketArena (24 B)
pub fn dispatch_server_tick() {
    provide { marrow.Sim: sim_view, marrow.Host: host_view } {
        siphon.on_server_tick()
    }
}`,
  },
  {
    id: "crash",
    label: "Crash Safely!",
    tagline: "Deliberate out-of-bounds read. Caught at the cdylib boundary.",
    lines: 11,
    caps: ["Hud"],
    isTrap: true,
    code: `namespace oops

pub fn on_hud() needs { marrow.Host } {
    let slots: [u32; 4] = [10u32, 20u32, 30u32, 40u32]
    let bad_index: u64 = 99u64
    // Trapped by Blood's --cdylib boundary — JVM never crashes!
    let boom: u32 = slots[bad_index]
    marrow.Host.log(1u8, "unreachable: {boom}")
}`,
    manifest: `Mod {
    id: "oops"
    name: "Oops (Trap Demo)"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    deps: []
}`,
    test: `// Runtime quarantine rule (marrow/agent):
// 1st trap -> caught, logged, world ticks continue
// 2nd trap -> caught, warning raised in Probe (F8)
// 3rd trap inside 60 frames -> slot disabled (quarantined)
// Fix line 7, save -> 315 ms incremental rebuild revives it.`,
    dispatch: `// marrow/runtime wraps every dev slot call in trap inspection
let rc: i64 = sys.SysC.dyn_call(slot, BMOD_OP_DISPATCH, frame_addr, hook)
if rc < 0i64 {
    let tripped = agent.record_mod_trap(srv, slot, frame_idx, "oops", last_msg)
    if tripped { set_enabled(slot, false) }
}`,
  },
];

export interface HopNode {
  id: string;
  label: string;
  short: string;
  cost: string;
  why: string;
}

export const LEGACY_HOPS: HopNode[] = [
  { id: "zip", label: "ZIP scan", short: "ZIP", cost: "330 JARs", why: "Opens and walks hundreds of compressed ZIP central directories on every launch." },
  { id: "asm", label: "ASM", short: "ASM", cost: "Bytecode", why: "Parses and re-emits Java classfile trees into visitor chains at startup." },
  { id: "mixin", label: "Mixin", short: "Mixin", cost: "Refmaps", why: "Merges conflicting bytecode injections and remaps obfuscated names dynamically." },
  { id: "bus", label: "EventBus", short: "EventBus", cost: "Alloc/event", why: "Allocates Java event objects and dispatches through listener arrays." },
  { id: "reflect", label: "Reflection", short: "Reflect", cost: "Indirection", why: "Looks up fields and methods by string name across classloaders." },
  { id: "gson", label: "Gson JSON", short: "Gson", cost: "52k files", why: "Parses 52,042 text recipe files into ephemeral heap objects (14.77 s in ATM10)." },
  { id: "glsm", label: "GlStateManager", short: "GLSM", cost: "Shadow state", why: "Mirrors OpenGL state in Java fields that drift or break across shader passes." },
  { id: "lwjgl", label: "LWJGL wrap", short: "LWJGL", cost: "Glue layer", why: "Packs arguments across version-specific bindings (LWJGL 2 vs 3 vs 3.3)." },
  { id: "jni", label: "JNI bridge", short: "JNI", cost: "Per-call", why: "Crosses the JVM-to-native fence repeatedly for every draw, uniform, and texture." },
];

export const MARROW_BEAM: HopNode[] = [
  { id: "clot", label: "mmap .clot", short: ".clot", cost: "18.2 µs", why: "One 64-byte-aligned BLAKE3-verified image mapped once by the OS kernel. Zero parsing." },
  { id: "mask", label: "Bitmask gate", short: "0.3 ns", cost: "0.3 ns", why: "Inline (active_hooks_mask & bit) == 0 check skips unused hooks without leaving Java." },
  { id: "ffm", label: "FFM / HostFrame", short: "17 ns", cost: "17.0 ns", why: "One 4,096 B off-heap HostFrame crossed via Java 25 FFM critical(false) (JNI fallback: 22.2 ns)." },
  { id: "blood", label: "Fused Blood", short: "Blood", cost: "Static", why: "Direct branch-predicted dispatch into compiled Blood with scoped capability provides." },
  { id: "gl", label: "Direct GL", short: "Direct GL", cost: "State wall", why: "Calls OpenGL directly behind a strict C11 save/restore state firewall." },
];

export interface ShowcaseMod {
  id: string;
  name: string;
  tagline: string;
  side: "Client" | "Server" | "Both";
  keybind: string;
  caps: string[];
  versions: string[];
  image?: string;
  previewKind: "image" | "vitals" | "optic" | "probe" | "siphon";
  summary: string;
  highlights: string[];
  sample: string;
}

export const SHOWCASE_MODS: ShowcaseMod[] = [
  {
    id: "bloodstream",
    name: "Bloodstream",
    tagline: "30 shader packs. Instant hairline sweeps. One drawer.",
    side: "Client",
    keybind: "B",
    caps: ["Render", "Hud", "Input", "Assets"],
    versions: ["1.7.10", "1.21.1", "26.1.2"],
    image: "/media/rtx-drawer.webp",
    previewKind: "image",
    summary: "Universal HDR composite across 1.7.10, 1.21.1, and 26.1.2 — plus full Forward+ G-buffer terrain, cached shadows, and refractive water on 1.21.1 + Sodium 0.6.13.",
    highlights: [
      "30/30 top packs run on Apple M4 Air vs. 15/30 on Iris",
      "58.7 KiB zipped pack bundle vs. 77.8 MB (1,294× smaller)",
      "0.001–0.004 ms swap with 120 ms hover-dwell live preview",
    ],
    sample: `// Press B in-game (or right here on this page!)
pub fn on_world_post(mut s: State) needs { marrow.Gpu } {
    marrow.Gpu.set_pack(s.active_pack)
    marrow.Gpu.set_knob("exposure", s.exposure)
    marrow.Gpu.set_knob("bloom", s.bloom)
}`,
  },
  {
    id: "vitals",
    name: "Vitals",
    tagline: "Quiet telemetry strip without covering half your screen.",
    side: "Client",
    keybind: "F6",
    caps: ["Hud"],
    versions: ["1.7.10", "1.21.1", "26.1.2"],
    previewKind: "vitals",
    summary: "Top-left tabular FPS readout, 120-frame sparkline, boot_us / clot_mmap_us badge, and per-mod tick microseconds. Zero world write access, zero host access.",
    highlights: [
      "Requires only .Hud — literally cannot touch files, blocks, or network",
      "120-frame sparkline batched inside the single SDF UI draw call",
      "Exposes every figure in GET /tree for automated perf checks",
    ],
    sample: `pub fn on_hud(mut s: Vitals) needs { marrow.Host, marrow.Ui } {
    s.push_sample(marrow.Host.dt() * 1000.0f32)
    marrow.Ui.plot("ft", s.ring, marrow.Rect { x: 12.0, y: 28.0, w: 140.0, h: 24.0 }, 0xDC1F3AFF)
}`,
  },
  {
    id: "optic",
    name: "Optic",
    tagline: "Silky scroll-wheel zoom and detached freecam.",
    side: "Client",
    keybind: "C · F7",
    caps: ["Render", "Input"],
    versions: ["1.7.10", "1.21.1", "26.1.2"],
    image: "/media/rtx-day-makeup.webp",
    previewKind: "optic",
    summary: "Hold C and roll the scroll wheel from 1.5× to 20× with exponential damping, or tap F7 to detach into WASD/Space/Shift freecam.",
    highlights: [
      "Writes directly to HostFrame.out_fov_scale — no FOV Mixin conflicts",
      "Smoothly returns to 1.0× the moment you let go",
      "Works identically on 1.7.10 SDL3 and 26.1.2 GLFW",
    ],
    sample: `if marrow.Host.tapped(296u32) { // F7
    s.freecam = !s.freecam
    marrow.Gpu.set_camera(s.freecam, s.x, s.y, s.z, s.yaw, s.pitch)
}`,
  },
  {
    id: "probe",
    name: "Probe",
    tagline: "Live mod inspector, capability auditor, and hot-reload button.",
    side: "Client",
    keybind: "F8",
    caps: ["Host", "Hud", "Input"],
    versions: ["1.7.10", "1.21.1", "26.1.2"],
    previewKind: "probe",
    summary: "See every mounted mod's capability pills, trap counter, and last-frame microseconds. Toggle any mod or trigger a 315 ms hot reload mid-world.",
    highlights: [
      "Surfaces quarantined mods and their exact trap line",
      "Renders inside the B drawer's Mods tab or standalone on F8",
      "Audits host capability grants in bright amber",
    ],
    sample: `let i: u32 = 0u32
while i < marrow.Host.mod_count() {
    let info = marrow.Host.mod_info(i)
    if marrow.Ui.toggle("m", marrow.Host.mod_id(i), info.enabled, row(i)) != info.enabled {
        marrow.Host.mod_toggle(i, !info.enabled)
    }
    i = i + 1u32
}`,
  },
  {
    id: "siphon",
    name: "Siphon",
    tagline: "10,000-node SoA factory logistics & custom ore worldgen.",
    side: "Both",
    keybind: "F9",
    caps: ["Gen", "Machine", "Hud", "Net"],
    versions: ["1.7.10", "1.21.1", "26.1.2"],
    previewKind: "siphon",
    summary: "Interconnected extractors, conduits, and smelters stored in flat Structure-of-Arrays buffers, plus custom ore veins and a 24-byte zero-copy sync packet.",
    highlights: [
      "Zero block-entity pointer chasing across 10,000+ nodes",
      "24 B @repr(C) SiphonSyncMsg over PacketArena in singleplayer",
      "Deterministic HOOK_CHUNK_GEN veins seeded from Sim.seed()",
    ],
    sample: `@repr(C) @derive(Copy)
pub struct SiphonSyncMsg {
    pub tick: u64,
    pub node_count: u32,
    pub total_energy: u64,
    pub throughput_per_s: u32,
}`,
  },
];

export interface CapDef {
  id: string;
  bit: number;
  group: "engine" | "host";
  primary: boolean;
  service: string;
  desc: string;
}

export const CAP_DEFS: CapDef[] = [
  { id: "Render", bit: 0, group: "engine", primary: true, service: "marrow.Gpu", desc: "FOV, camera override, shader packs, and uniform knobs." },
  { id: "WorldRead", bit: 1, group: "engine", primary: true, service: "marrow.Sim", desc: "Read block state IDs and dimension metadata." },
  { id: "WorldWrite", bit: 2, group: "engine", primary: false, service: "marrow.Sim", desc: "Queue block updates onto the 64 KiB CmdRing." },
  { id: "Input", bit: 3, group: "engine", primary: true, service: "marrow.Host", desc: "Read keys, pointer coordinates, scroll deltas, and cursor grab." },
  { id: "Hud", bit: 4, group: "engine", primary: true, service: "marrow.Ui", desc: "Emit 2D SDF panels, controls, and semantic UI tree nodes." },
  { id: "Assets", bit: 5, group: "engine", primary: false, service: "marrow.Host", desc: "Borrow read-only slices from .clot ASSET_VFS." },
  { id: "Net", bit: 6, group: "engine", primary: true, service: "marrow.Host", desc: "Send/receive framed packets over PacketArena / blood:raw." },
  { id: "Gen", bit: 7, group: "engine", primary: true, service: "marrow.Sim", desc: "Emit chunk column heights, biomes, and ores during generation." },
  { id: "Machine", bit: 8, group: "engine", primary: true, service: "marrow.Sim", desc: "Allocate, link, and step SoA MachineWorld factory nodes." },
  { id: "Host", bit: 9, group: "engine", primary: false, service: "marrow.Host", desc: "Inspect, toggle, and hot-reload sibling mod slots (used by Probe)." },
  { id: "Fs", bit: 16, group: "host", primary: true, service: "std.sys.Fs", desc: "Direct filesystem access outside config/marrow.bcfg." },
  { id: "NetRaw", bit: 17, group: "host", primary: true, service: "std.sys.Net", desc: "Arbitrary TCP/UDP sockets outside the game channel." },
  { id: "Process", bit: 18, group: "host", primary: true, service: "std.sys.Process", desc: "Spawn external operating-system processes." },
];

export const HOOK_DEFS = [
  { id: "HOOK_INIT", bit: 0, fn: "on_init", label: "Init" },
  { id: "HOOK_SHUTDOWN", bit: 1, fn: "on_shutdown", label: "Shutdown" },
  { id: "HOOK_CLIENT_TICK", bit: 2, fn: "on_client_tick", label: "Client tick" },
  { id: "HOOK_SERVER_TICK", bit: 3, fn: "on_server_tick", label: "Server tick" },
  { id: "HOOK_FRAME_BEGIN", bit: 4, fn: "on_frame", label: "Frame begin" },
  { id: "HOOK_WORLD_POST", bit: 5, fn: "on_world_post", label: "World post" },
  { id: "HOOK_HUD_2D", bit: 6, fn: "on_hud", label: "HUD 2D" },
  { id: "HOOK_INPUT", bit: 8, fn: "on_input", label: "Input" },
  { id: "HOOK_CHUNK_GEN", bit: 10, fn: "on_chunk_gen", label: "Chunk gen" },
  { id: "HOOK_NET_S2C", bit: 14, fn: "on_packet", label: "Net S2C" },
];

export interface DagNode {
  id: string;
  path: string;
  tier: number;
  role: string;
  deps: string[];
  caps: string;
}

export const DAG_NODES: DagNode[] = [
  // Tier 0
  { id: "wire", path: "marrow/wire", tier: 0, role: "HostFrame, rings, hook bits, LE codecs", deps: [], caps: "[]" },
  { id: "pack", path: "marrow/pack", tier: 0, role: ".clot builder & zero-alloc mmap reader", deps: [], caps: "[]" },
  { id: "manifest", path: "marrow/manifest", tier: 0, role: "marrow.blood parser, caps, Kahn topo", deps: [], caps: "[]" },
  { id: "math", path: "marrow/math", tier: 0, role: "V2/V3/V4/M4, frustum, tonemaps", deps: [], caps: "[]" },
  { id: "image", path: "marrow/image", tier: 0, role: "Pure-Blood PNG decode & encode", deps: [], caps: "[]" },
  { id: "sim", path: "marrow/sim", tier: 0, role: "Registries, recipes, noise, SoA factories", deps: [], caps: "[]" },
  { id: "bshader_core", path: "compiler/core", tier: 0, role: "Shader compiler & GLSL patcher", deps: [], caps: "[]" },
  { id: "sys", path: "marrow/sys", tier: 0, role: "Tiny C11 OS/GL shim (msys_*)", deps: [], caps: "ffi" },
  // Tier 1
  { id: "sdk", path: "marrow/sdk", tier: 1, role: "Public 5-service SDK (namespace marrow)", deps: ["wire", "math", "sim"], caps: "[]" },
  // Tier 2
  { id: "gpu", path: "marrow/gpu", tier: 2, role: "GL cache, FBO/MRT, Kawase bloom, PBO", deps: ["wire", "math", "sys"], caps: "[]" },
  { id: "ui", path: "marrow/ui", tier: 2, role: "1-draw-call SDF UI + semantic tree JSON", deps: ["wire", "math", "sdk", "sys"], caps: "[]" },
  { id: "agent", path: "marrow/agent", tier: 2, role: "Loopback HTTP/1.1 driver & quarantine", deps: ["wire", "math", "image", "sdk", "sys", "gpu", "ui"], caps: "Fs, Clock" },
  // Tier 3
  { id: "runtime", path: "marrow/runtime", tier: 3, role: "marrow.dll / .dylib / .so (10-fn C ABI)", deps: ["wire", "pack", "manifest", "math", "image", "sim", "bshader_core", "sdk", "sys", "gpu", "ui", "agent"], caps: "Fs, Clock" },
  { id: "cli", path: "marrow/cli", tier: 3, role: "marrow CLI (new, dev, fuse, mcp, bench)", deps: ["wire", "pack", "manifest", "math", "sim", "sys"], caps: "Stdio, Fs, Net" },
  { id: "host", path: "marrow/host", tier: 3, role: "Thin Java host (< 1,200 LOC, 0 Mixin)", deps: ["wire", "runtime"], caps: "JVM" },
  // Tier 4
  { id: "bloodstream", path: "marrow/mods/bloodstream", tier: 4, role: "30 shader packs & B drawer", deps: ["sdk", "bshader_core"], caps: "Render, Hud" },
  { id: "vitals", path: "marrow/mods/vitals", tier: 4, role: "FPS & boot_us strip (F6)", deps: ["sdk"], caps: "Hud" },
  { id: "optic", path: "marrow/mods/optic", tier: 4, role: "Zoom & freecam (C · F7)", deps: ["sdk", "math"], caps: "Render, Input" },
  { id: "probe", path: "marrow/mods/probe", tier: 4, role: "Mod inspector & auditor (F8)", deps: ["sdk"], caps: "Host, Hud" },
  { id: "siphon", path: "marrow/mods/siphon", tier: 4, role: "10k-node factories & ore gen (F9)", deps: ["sdk", "wire"], caps: "Gen, Machine" },
];

export interface ClotSection {
  id: number;
  name: string;
  offsetHex: string;
  bytes: number;
  elems: string;
  desc: string;
  record: string;
}

export const CLOT_SECTIONS: ClotSection[] = [
  { id: 0, name: "MOD_TABLE", offsetHex: "0x000140", bytes: 6400, elems: "200 mods", desc: "Fixed 32-byte records storing ID span, side, version span, caps_mask, and hooks_mask.", record: "id_off: u32, id_len: u16, side: u8, tier_flags: u8, ver_off: u32, ver_len: u32, caps_mask: u64, hooks_mask: u64" },
  { id: 1, name: "TOPO_ORDER", offsetHex: "0x001A40", bytes: 448, elems: "200 u16", desc: "Deterministic Kahn topological execution order computed once during marrow fuse.", record: "[u16; mod_count] padded to 64 B" },
  { id: 2, name: "HOOK_TABLES", offsetHex: "0x001C00", bytes: 2048, elems: "20 hooks", desc: "Per-hook compact mod-index arrays so dispatch only touches subscribers.", record: "20 × (count: u16, indices: [u16])" },
  { id: 3, name: "CAP_BITMAP", offsetHex: "0x002400", bytes: 1600, elems: "200 u64", desc: "Engine (bits 0..9) and host (bits 16..18) capability masks per slot.", record: "[u64; mod_count]" },
  { id: 4, name: "ASSET_VFS", offsetHex: "0x002A40", bytes: 48128, elems: "1,718 files", desc: "SoA table sorted by xxh64(ns:path). O(log N) lookup returning a zero-alloc [u8] slice.", record: "hashes[N], path_offs[N], path_lens[N], data_offs[N], data_lens[N], flags[N]" },
  { id: 5, name: "BIN_TABLES", offsetHex: "0x00E640", bytes: 184320, elems: "52,042 recipes", desc: "Pre-serialized blocks, items, tags, lang strings, and trigram recipe index. Zero JSON parsing.", record: "Binary SoA + inverted trigram postings" },
  { id: 6, name: "CLASS_PATCHES", offsetHex: "0x03B640", bytes: 61440, elems: "14 classes", desc: "AOT pre-patched .class blobs indexed by xxh64(internal_name) for zero-transform warm boots.", record: "(hash: u64, off: u64, len: u32, orig_hash: u64)" },
  { id: 7, name: "TEX_ATLAS", offsetHex: "0x04A640", bytes: 262144, elems: "12 LUTs", desc: "Packed RGBA8/R8 noise, blue-noise, and color LUT textures with 16-byte headers.", record: "TexHeader { w: u32, h: u32, channels: u32, data_off: u32 }" },
  { id: 8, name: "SHADER_CACHE", offsetHex: "0x08A640", bytes: 98304, elems: "30 packs", desc: "Pre-compiled 640 B .blood pack binaries and preprocessed GLSL 330 core templates.", record: "PackDesc[30] + template slices" },
  { id: 9, name: "DATA_ARENA", offsetHex: "0x0A2640", bytes: 383488, elems: "Pool", desc: "Immutable 64-byte-padded byte pool referenced directly by offsets in sections 0..8.", record: "Raw immutable [u8] slice (0 heap copies)" },
];

export type McVersion = "1.7.10" | "1.21.1" | "26.1.2";
export type OsId = "win" | "mac" | "linux";
export type InstallMode = "prism" | "cli" | "mcp";

export function getInstallCommand(mc: McVersion, os: OsId, mode: InstallMode): { cmd: string; note: string; lang: "shell" | "json" } {
  const installer =
    os === "win"
      ? "irm https://marrowmc.com/install.ps1 | iex"
      : os === "mac"
      ? "curl -fsSL https://marrowmc.com/install.sh | sh"
      : "curl -fsSL https://marrowmc.com/install.sh | sh";

  if (mode === "prism") {
    const quirk =
      mc === "1.7.10"
        ? "Attaches marrow-agent.jar for LWJGL3ify (SDL3 input + pre-hand depth hook)."
        : mc === "1.21.1"
        ? "Works on Vanilla 1.21.1 and NeoForge 21.1.x + Sodium 0.6.13 (auto-enables Forward+)."
        : "Targets Minecraft 26.1.2 Mojmap on Java 25 with FFM critical(false).";
    return {
      cmd: `${installer}\nmarrow install --prism "${mc}"`,
      note: quirk,
      lang: "shell",
    };
  }

  if (mode === "cli") {
    const sep = os === "win" ? "\\" : "/";
    return {
      cmd: `${installer}\nmarrow new my-mod && cd my-mod\nmarrow test && marrow dev --mc ${mc}`,
      note: `Creates my-mod${sep}marrow.blood, runs SimHost tests without a JVM, and watches for 315 ms hot reloads.`,
      lang: "shell",
    };
  }

  return {
    cmd: `{
  "mcpServers": {
    "marrow": {
      "command": "${os === 'win' ? 'marrow.exe' : 'marrow'}",
      "args": ["mcp", "--mc", "${mc}"]
    }
  }
}`,
    note: "Exposes 7 stdio JSON-RPC 2.0 tools (state, tree, act, wait, screenshot, bench, logs) with zero focus stealing.",
    lang: "json",
  };
}
