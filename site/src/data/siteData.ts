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
  src: "/media/rtx-sunset-vanilla.webp",
};

export const COMPARE_LOOKS: CompareLook[] = [
  { id: "comp", name: "Comp. Reimagined", short: "Reimagined", src: "/media/rtx-sunset-comp.webp" },
  { id: "unbound", name: "Comp. Unbound", short: "Unbound", src: "/media/rtx-sunset-unbound.webp" },
  { id: "bsl", name: "BSL", short: "BSL", src: "/media/rtx-sunset-bsl.webp" },
  { id: "solas", name: "Solas", short: "Solas", src: "/media/rtx-sunset-solas.webp" },
];

export const LOOK_BY_ID = Object.fromEntries(
  COMPARE_LOOKS.map((l) => [l.id, l])
) as Record<string, CompareLook>;

export interface GalleryShot {
  id: string;
  title: string;
  caption: string;
  src: string;
  alt: string;
  cropToast?: boolean;
}

export const GALLERY_SHOTS: GalleryShot[] = [
  {
    id: "bloodstream",
    title: "Bloodstream",
    caption: "Switch between 30 shader packs without reloading the world.",
    src: "/media/rtx-drawer.webp",
    alt: "Bloodstream in-game shader picker drawer showing 30 packs over a Minecraft sunset",
    cropToast: false,
  },
  {
    id: "vitals",
    title: "Vitals",
    caption: "Quiet frame-time and FPS tracking under every sky.",
    src: "/media/rtx-night-solas.webp",
    alt: "Solas shader rendering an aurora over a Minecraft biome at night",
    cropToast: true,
  },
  {
    id: "optic",
    title: "Optic",
    caption: "Smooth zoom and detached camera for exploring and building.",
    src: "/media/rtx-sunset-bsl.webp",
    alt: "BSL shader rendering golden sunset sunlight across savanna trees and mesa cliffs",
    cropToast: true,
  },
  {
    id: "siphon",
    title: "Siphon",
    caption: "Keep big worlds and dense automation running smoothly.",
    src: "/media/rtx-sunset-unbound.webp",
    alt: "Complementary Unbound shader rendering warm sunset clouds over Minecraft terrain",
    cropToast: true,
  },
];

export const SAMPLE_MOD_CODE = `namespace coords

pub fn on_hud() needs { marrow.Host, marrow.Ui } {
    let p = marrow.Host.pos()
    let r = marrow.rect(16.0f32, 16.0f32, 196.0f32, 48.0f32)
    let ink = 0xF2F2EFFFu32
    if marrow.Ui.panel("coords", "Position", r) {
        let s = "\${p.x.to_i64()}, \${p.y.to_i64()}, \${p.z.to_i64()}"
        marrow.Ui.text("xyz", s, 26.0f32, 44.0f32, ink)
    }
}`;

export const SAMPLE_TEST_CODE = `test "draws coordinates" {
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
}`;

export type McVersion = "1.7.10" | "1.21.1" | "26.1.2";
export type OsId = "win" | "mac" | "linux";

export function getInstallCommand(mc: McVersion, os: OsId): { cmd: string; label: string } {
  if (os === "win") {
    return {
      label: "PowerShell",
      cmd: `git clone https://github.com/Hona/marrow.git
cd marrow
blood build cli.main -o marrow.exe --release
.\\marrow.exe install --prism ${mc}
.\\marrow.exe new my-mod && .\\marrow.exe test my-mod`,
    };
  }
  return {
    label: os === "mac" ? "macOS" : "Linux",
    cmd: `git clone https://github.com/Hona/marrow.git
cd marrow
blood build cli.main -o marrow --release
./marrow install --prism ${mc}
./marrow new my-mod && ./marrow test my-mod`,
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
  { id: "Render", bit: 0, group: "engine", service: "marrow.Gpu", desc: "FOV, camera override, shader packs, and uniform knobs." },
  { id: "WorldRead", bit: 1, group: "engine", service: "marrow.Sim", desc: "Read block state IDs and dimension metadata." },
  { id: "WorldWrite", bit: 2, group: "engine", service: "marrow.Sim", desc: "Queue block updates onto the 64 KiB CmdRing." },
  { id: "Input", bit: 3, group: "engine", service: "marrow.Host", desc: "Read keys, pointer coordinates, scroll deltas, and cursor grab." },
  { id: "Hud", bit: 4, group: "engine", service: "marrow.Ui", desc: "Emit 2D HUD panels, controls, and semantic UI tree nodes." },
  { id: "Assets", bit: 5, group: "engine", service: "marrow.Host", desc: "Borrow read-only slices from .clot ASSET_VFS." },
  { id: "Net", bit: 6, group: "engine", service: "marrow.Host", desc: "Send and receive framed packets over PacketArena / blood:raw." },
  { id: "Gen", bit: 7, group: "engine", service: "marrow.Sim", desc: "Emit chunk column heights, biomes, and ores during generation." },
  { id: "Machine", bit: 8, group: "engine", service: "marrow.Sim", desc: "Allocate, link, and step SoA MachineWorld factory nodes." },
  { id: "Host", bit: 9, group: "engine", service: "marrow.Host", desc: "Inspect, toggle, and hot-reload sibling mod slots." },
  { id: "Fs", bit: 16, group: "host", service: "std.sys.Fs", desc: "Direct filesystem access outside config/marrow.bcfg." },
  { id: "NetRaw", bit: 17, group: "host", service: "std.sys.Net", desc: "Arbitrary TCP/UDP sockets outside the game channel." },
  { id: "Process", bit: 18, group: "host", service: "std.sys.Process", desc: "Spawn external operating-system processes." },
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
  { id: 5, name: "BIN_TABLES", offsetHex: "0x00E640", bytes: 184320, elems: "52,042 recipes", desc: "Pre-serialized blocks, items, tags, lang strings, and trigram recipe index.", record: "Binary SoA + inverted trigram postings" },
  { id: 6, name: "CLASS_PATCHES", offsetHex: "0x03B640", bytes: 61440, elems: "14 classes", desc: "AOT pre-patched .class blobs indexed by xxh64(internal_name) for zero-transform warm boots.", record: "(hash: u64, off: u64, len: u32, orig_hash: u64)" },
  { id: 7, name: "TEX_ATLAS", offsetHex: "0x04A640", bytes: 262144, elems: "12 LUTs", desc: "Packed RGBA8/R8 noise, blue-noise, and color LUT textures with 16-byte headers.", record: "TexHeader { w: u32, h: u32, channels: u32, data_off: u32 }" },
  { id: 8, name: "SHADER_CACHE", offsetHex: "0x08A640", bytes: 98304, elems: "30 packs", desc: "Pre-compiled 640 B .blood pack binaries and preprocessed GLSL 330 core templates.", record: "PackDesc[30] + template slices" },
  { id: 9, name: "DATA_ARENA", offsetHex: "0x0A2640", bytes: 383488, elems: "Pool", desc: "Immutable 64-byte-padded byte pool referenced directly by offsets in sections 0..8.", record: "Raw immutable [u8] slice (0 heap copies)" },
];
