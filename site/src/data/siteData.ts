export interface CompareLook {
  id: string;
  name: string;
  short: string;
  src: string;
}

export const VANILLA_LOOK: CompareLook = {
  id: "vanilla",
  name: "Vanilla",
  short: "Vanilla",
  src: "/media/standalone-sunset-vanilla.webp",
};

// Built-in single-pass LDR post-process grading presets (not OptiFine or Iris .zip shaderpacks).
export const COMPARE_LOOKS: CompareLook[] = [
  { id: "comp", name: "Comp-inspired", short: "Comp-inspired", src: "/media/standalone-sunset-comp.webp" },
  { id: "unbound", name: "Unbound-inspired", short: "Unbound-inspired", src: "/media/standalone-sunset-unbound.webp" },
  { id: "bsl", name: "BSL-inspired", short: "BSL-inspired", src: "/media/standalone-sunset-bsl.webp" },
  { id: "solas", name: "Solas-inspired", short: "Solas-inspired", src: "/media/standalone-sunset-solas.webp" },
];

export const LOOK_BY_ID = Object.fromEntries(
  COMPARE_LOOKS.map((l) => [l.id, l])
) as Record<string, CompareLook>;

export interface HeroSlide {
  id: string;
  label: string;
  tag: string;
  src: string;
  alt: string;
  caption: string;
}

export const HERO_SLIDES: readonly HeroSlide[] = [
  {
    id: "bloodstream",
    label: "Bloodstream presets",
    tag: "LDR preset",
    src: "/media/standalone-sunset-comp.webp",
    alt: "Minecraft 26.1.2 sunset courtyard with Bloodstream built-in warm LDR grading preset",
    caption: "Built-in single-pass LDR grading preset over standalone vanilla Minecraft 26.1.2.",
  },
  {
    id: "laserio",
    label: "3D beam prototype",
    tag: "Prototype",
    src: "/media/standalone-laserio-beams.webp",
    alt: "Static prototype scene of dual-core red, gold, and cyan laser beams occluded behind a stone-brick pillar",
    caption: "Static prototype scene showing depth-occluded dual-core beams; live node wiring is in active build.",
  },
  {
    id: "native-ui",
    label: "Native pixel UI",
    tag: "Prototype",
    src: "/media/standalone-showcase-dark.webp",
    alt: "Static dark-slate Minecraft-native UI showcase with machine panel, probe plate, and inspector drawer",
    caption: "Static UI showcase prototype; live profiler and keyboard input are in active build.",
  },
];

// Counts verified against cli/main.blood, workspace.blood, packages/core/wire, and packages/core/pack.
export const SITE_COUNTS = {
  cliCommands: 25,
  workspacePackages: 75,
  hooks: 45,
  clotSections: 16,
  gradingPresets: 30,
  modPorts: 5,
} as const;

export interface ComingFromLink {
  label: string;
  slug: string;
}

export const COMING_FROM_LINKS: readonly ComingFromLink[] = [
  { label: "NeoForge", slug: "coming-from-neoforge" },
  { label: "Fabric", slug: "coming-from-fabric" },
  { label: "Forge 1.7.10", slug: "coming-from-forge-1710" },
  { label: "Mixin", slug: "coming-from-mixin" },
  { label: "Sodium & Iris", slug: "coming-from-sodium-iris" },
];

export const SAMPLE_MOD_CODE = `namespace coords

/// Draws the player's current block coordinates on the HUD.
pub fn on_hud(label: Option<str>) needs { marrow.Host, marrow.Ui } {
    let title: str = match label {
        .Some(v) => v,
        .None => "Position",
    }
    let p: marrow.Vec3d = marrow.Host.pos()
    let r: marrow.Rect = marrow.rect(16.0f32, 16.0f32, 196.0f32, 48.0f32)
    if marrow.Ui.panel("coords", title, r) {
        let s: str = "\${p.x.to_i64()}, \${p.y.to_i64()}, \${p.z.to_i64()}"
        marrow.Ui.text("xyz", s, 26.0f32, 44.0f32, 0xF2F2EFFFu32)
    }
}`;

export const SAMPLE_PACKAGE_CODE = `Package {
    name: "coords"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
    ]
}`;

export const SAMPLE_TEST_CODE = `namespace coords

test "draws coordinates" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        on_hud(.None)
    }
    let ok: bool = std.sync.Shared.with_mutex<marrow.SimState, bool>(
        sim,
        |mut st: marrow.SimState| -> bool {
            st.tree.len() == 2u64
        },
    )
    assert ok
    marrow.sim_close(move sim)
}`;

export const SAMPLE_MCP_CODE = `# Start the stdio MCP server (7 JSON-RPC tools)
marrow mcp --game-dir .marrow/run

# Or drive a running instance via CLI (uses MARROW_GAME_DIR)
marrow drive state --json
marrow drive tree
marrow drive act click coords
marrow drive wait 5
marrow drive shot --stage final after.png
marrow diff-png before.png after.png`;

// Mirrors examples/ember/blade.blood using Blood 0.0.12 + 0.0.13 syntax.
export const SLASH_CODE_CRIMSON_LINES = [
  "namespace ember",
  "",
  "/// Default Ember Blade slash arc color (0xRRGGBBAA).",
  "pub const DEFAULT_SLASH_RGBA: u32 = 0xDC1F3AFFu32",
  "",
  "/// Returns the default blade configuration for swings.",
  "pub fn blade_config() -> BladeConfig {",
  "    BladeConfig {",
  "        slash_rgba: DEFAULT_SLASH_RGBA,",
  "    }",
  "}",
] as const;

export const SLASH_CODE_ICE_LINES = [
  "namespace ember",
  "",
  "/// Default Ember Blade slash arc color (0xRRGGBBAA).",
  "pub const DEFAULT_SLASH_RGBA: u32 = 0x38BDF8FFu32",
  "",
  "/// Returns the default blade configuration for swings.",
  "pub fn blade_config() -> BladeConfig {",
  "    BladeConfig {",
  "        slash_rgba: DEFAULT_SLASH_RGBA,",
  "    }",
  "}",
] as const;

export interface ModPortEntry {
  name: string;
  license: string;
  status: string;
  active?: boolean;
}

export const MOD_PORTS: readonly ModPortEntry[] = [
  { name: "LaserIO", license: "MIT", status: "Prototype slice", active: true },
  { name: "Ender IO", license: "Unlicense / CC0", status: "Sim & assets" },
  { name: "Refined Storage", license: "MIT", status: "Sim & assets" },
  { name: "Mekanism", license: "MIT", status: "Sim & assets" },
  { name: "JEI", license: "MIT", status: "Sim & assets" },
];

export type McVersion = "1.7.10" | "1.21.1" | "26.1.2";
export type OsId = "win" | "mac" | "linux";

export function getInstallCommand(mc: McVersion, os: OsId): { cmd: string; label: string } {
  const bootstrap =
    os === "win"
      ? "irm https://marrowmc.com/install.ps1 | iex"
      : "curl -fsSL https://marrowmc.com/install.sh | sh";
  return {
    label: os === "win" ? "PowerShell" : os === "mac" ? "macOS" : "Linux",
    cmd: `${bootstrap}
marrow install --prism ${mc}
marrow new my-mod && marrow test my-mod`,
  };
}

// Metadata consumed by /playground
export interface CapDef {
  id: string;
  bit: number;
  group: "engine" | "host";
  service: string;
  desc: string;
}

export const CAP_DEFS: CapDef[] = [
  { id: "Render", bit: 0, group: "engine", service: "marrow.Gpu", desc: "FOV, camera override, textures, instanced meshes, and lines." },
  { id: "WorldRead", bit: 1, group: "engine", service: "marrow.World", desc: "Read block state IDs and dimension metadata." },
  { id: "WorldWrite", bit: 2, group: "engine", service: "marrow.World", desc: "Queue block updates onto the 64 KiB CmdRing." },
  { id: "Input", bit: 3, group: "engine", service: "marrow.Host", desc: "Read keys, pointer coordinates, scroll deltas, and cursor grab." },
  { id: "Hud", bit: 4, group: "engine", service: "marrow.Ui", desc: "Emit 2D HUD panels, controls, and semantic UI tree nodes." },
  { id: "Assets", bit: 5, group: "engine", service: "marrow.Host", desc: "Borrow read-only slices from .clot ASSET_VFS." },
  { id: "Net", bit: 6, group: "engine", service: "marrow.Host", desc: "Send and receive framed packets over PacketArena / blood:raw." },
  { id: "Gen", bit: 7, group: "engine", service: "marrow.World", desc: "Emit chunk column heights, biomes, and ores during generation." },
  { id: "Machine", bit: 8, group: "engine", service: "marrow.World", desc: "Register data-driven machine pools, storage ports, and transport graphs." },
  { id: "Host", bit: 9, group: "engine", service: "marrow.Host", desc: "Inspect, toggle, and hot-reload sibling mod slots." },
  { id: "Fs", bit: 16, group: "host", service: "std.sys.Fs", desc: "Direct filesystem access outside config/marrow.bcfg." },
  { id: "NetRaw", bit: 17, group: "host", service: "std.sys.Net", desc: "Arbitrary TCP/UDP sockets outside the game channel." },
  { id: "Process", bit: 18, group: "host", service: "std.sys.Process", desc: "Spawn external operating-system processes." },
];

// Core hook subset displayed in /playground (45 active hooks total in packages/core/wire).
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

export interface ClotSection {
  id: number;
  name: string;
  offsetHex: string;
  bytes: number;
  elems: string;
  desc: string;
  record: string;
}

// First 10 sections shown in /playground layout inspector (16 sections total in packages/core/pack).
export const CLOT_SECTIONS: ClotSection[] = [
  { id: 0, name: "MOD_TABLE", offsetHex: "0x000140", bytes: 6400, elems: "200 mods", desc: "Fixed 32-byte records storing ID span, side, version span, caps_mask, and hooks_mask.", record: "id_off: u32, id_len: u16, side: u8, tier_flags: u8, ver_off: u32, ver_len: u32, caps_mask: u64, hooks_mask: u64" },
  { id: 1, name: "TOPO_ORDER", offsetHex: "0x001A40", bytes: 448, elems: "200 u16", desc: "Deterministic Kahn topological execution order computed once during marrow fuse.", record: "[u16; mod_count] padded to 64 B" },
  { id: 2, name: "HOOK_TABLES", offsetHex: "0x001C00", bytes: 2048, elems: "64 hooks", desc: "Per-hook compact mod-index arrays so dispatch only touches subscribers.", record: "64 x (offset_bytes: u32, count: u32)" },
  { id: 3, name: "CAP_BITMAP", offsetHex: "0x002400", bytes: 1600, elems: "200 u64", desc: "Engine (bits 0..9) and host (bits 16..18) capability masks per slot.", record: "[u64; mod_count]" },
  { id: 4, name: "ASSET_VFS", offsetHex: "0x002A40", bytes: 48128, elems: "1,718 files", desc: "SoA table sorted by xxh64(ns:path). O(log N) lookup returning a zero-alloc [u8] slice.", record: "hashes[N], path_offs[N], path_lens[N], data_offs[N], data_lens[N], flags[N]" },
  { id: 5, name: "BIN_TABLES", offsetHex: "0x00E640", bytes: 184320, elems: "52,042 recipes", desc: "Pre-serialized blocks, items, tags, lang strings, and trigram recipe index.", record: "Binary SoA + inverted trigram postings" },
  { id: 6, name: "CLASS_PATCHES", offsetHex: "0x03B640", bytes: 61440, elems: "14 classes", desc: "AOT pre-patched .class blobs indexed by xxh64(internal_name) for zero-transform warm boots.", record: "(hash: u64, off: u64, len: u32, orig_hash: u64)" },
  { id: 7, name: "TEX_ATLAS", offsetHex: "0x04A640", bytes: 262144, elems: "12 LUTs", desc: "Packed RGBA8/R8 noise, blue-noise, and color LUT textures with 16-byte headers.", record: "TexHeader { w: u32, h: u32, channels: u32, data_off: u32 }" },
  { id: 8, name: "SHADER_CACHE", offsetHex: "0x08A640", bytes: 98304, elems: "30 presets", desc: "Pre-compiled Bloodstream built-in grading preset parameters and GLSL 330 core templates.", record: "PresetDesc[30] + template slices" },
  { id: 9, name: "DATA_ARENA", offsetHex: "0x0A2640", bytes: 383488, elems: "Pool", desc: "Immutable 64-byte-padded byte pool referenced directly by offsets in sections 0..8.", record: "Raw immutable [u8] slice (0 heap copies)" },
];