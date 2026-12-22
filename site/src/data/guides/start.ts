import type { DocPage } from "../docsTypes";

export const START_GUIDES: DocPage[] = [
  {
    slug: "quickstart",
    group: "Start",
    title: "Quickstart",
    short: "Quickstart",
    readTime: "3 min",
    summary: "Install the Marrow CLI onto PATH, verify your setup, attach to vanilla Minecraft, and scaffold a tested mod in a minute.",
    blocks: [
      {
        type: "p",
        text: "Marrow attaches straight to vanilla Minecraft `1.21.1` and `26.1.2` (no other mod loader, Gradle wrapper, or mapping cache). Standalone `1.7.10` title-screen boot is verified live; GL init and full mod parity are in progress. You need Git, Java 25, and Blood (`0.0.12` or `0.0.13`).",
      },
      { type: "h2", id: "install-cli", text: "1. Install the CLI" },
      {
        type: "p",
        text: "Run the installer for your platform. It builds `marrow` from source with `blood build cli.main --opt=2` and places it in `~/.local/bin` on your `PATH` so you can run plain `marrow` from any folder.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "Windows",
            lang: "shell",
            code: `irm https://marrowmc.com/install.ps1 | iex`,
          },
          {
            label: "macOS / Linux",
            lang: "shell",
            code: `curl -fsSL https://marrowmc.com/install.sh | sh`,
          },
        ],
        disclosureLabel: "Build manually from source",
        disclosureCode: {
          lang: "shell",
          label: "Terminal",
          code: `git clone https://github.com/Hona/marrow.git
cd marrow
blood build cli.main -o ~/.local/bin/marrow --opt=2`,
        },
      },
      { type: "h2", id: "doctor", text: "2. Verify your environment" },
      {
        type: "p",
        text: "Run `marrow doctor` to confirm that `blood`, Java 25, compiled host artifacts, and any running `--agent` instance are healthy. Add `--json` when scripting checks in CI.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow doctor`,
      },
      { type: "h2", id: "attach", text: "3. Attach to standalone vanilla Minecraft" },
      {
        type: "p",
        text: "Point `marrow install --prism` at a vanilla PrismLauncher instance for `1.21.1` or `26.1.2`. Marrow leaves your game JARs, profiles, and saves untouched. Pass `--dry-run` to preview the patch first.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "MC 1.21.1",
            lang: "shell",
            code: `marrow install --prism 1.21.1 --dry-run
marrow install --prism 1.21.1`,
          },
          {
            label: "MC 26.1.2",
            lang: "shell",
            code: `marrow install --prism 26.1.2 --dry-run
marrow install --prism 26.1.2`,
          },
        ],
      },
      { type: "h2", id: "scaffold", text: "4. Scaffold and test a mod" },
      {
        type: "p",
        text: "Create a starter mod inside a Marrow workspace checkout with `marrow new`, run its unit tests directly in memory using `SimHost` (no Minecraft launch required), and check the workspace dependency order.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow new compass-hud --ui
marrow test compass-hud
marrow check`,
      },
      {
        type: "files",
        filesTitle: "compass-hud/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (id, side, Minecraft versions, caps)" },
          { path: "package.blood", note: "Blood package descriptor and dependencies" },
          { path: "lib.blood", note: "Mod entry hooks (12 lines by default)" },
          { path: "tests.blood", note: "Deterministic in-memory SimHost test" },
        ],
      },
      { type: "h2", id: "verify-headless", text: "5. Capture a first frame headlessly" },
      {
        type: "p",
        text: "When you launch Minecraft with `--agent --headless`, `marrow drive` can open your HUD, advance an exact number of frames, and save a PNG without stealing focus from your editor.",
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          src: "/media/docs/quickstart-title.webp",
          label: "Standalone vanilla 26.1.2 with Marrow agent attached",
          badge: "seed 0x6D6172726F77 · MC 26.1.2",
          command: "marrow drive wait --frames 20 && marrow drive shot --stage final -o title.png",
          caption: "Unmodified vanilla Minecraft 26.1.2 title screen with the standalone Marrow overlay.",
        },
      },
      { type: "h2", id: "commands", text: "All 25 CLI commands" },
      {
        type: "p",
        text: "Everything ships in one native binary. Pass `-h` or `--help` to view flags, or `-V` for the version.",
      },
      {
        type: "table",
        headers: ["Command", "What it does"],
        rows: [
          ["marrow new <mod-id>", "Scaffolds a starter Blood mod (add `--ui`, `--gpu`, or `--world`)."],
          ["marrow check [root]", "Verifies the strict `Tier(dep) < Tier(pkg)` dependency graph."],
          ["marrow test [dir]", "Runs `blood test` using an isolated temporary `--db` path."],
          ["marrow prop", "Runs deterministic property-based test suites (`--seed`, `--cases`, `--json`)."],
          ["marrow build <dir>", "Compiles one mod into a hot-reloadable `--cdylib` module."],
          ["marrow fuse <mods-dir>", "Packs mod manifests, hook tables, and `assets/` from child mod folders into one `.clot` image (optional `--include-c-tags`)."],
          ["marrow inspect <file>", "Maps a `.clot` file, verifies BLAKE3-256, and prints sections."],
          ["marrow import-assets <mod> <zip>", "Imports allowed upstream assets (`jei`, `refinedstorage`, `enderio`, `mekanism`, `laserio`) into `.clot`."],
          ["marrow dev <dir>", "Watches files, rebuilds on save, and hot-reloads via `/act`."],
          ["marrow install --prism", "Writes a standalone agent patch for `26.1.2`, `1.21.1`, or experimental `1.7.10`."],
          ["marrow drive <verb>", "Controls a running `--agent` instance over loopback HTTP."],
          ["marrow mcp", "Starts the stdio JSON-RPC 2.0 MCP server for coding agents."],
          ["marrow skill", "Prints the self-contained `SKILL.md` guide for agents."],
          ["marrow bench", "Runs the native fuse, mmap, and flat-array benchmarks."],
          ["marrow audit-legacy <dir>", "Scans a legacy `mods/` folder for JAR count and byte weight."],
          ["marrow audit-mods --dir <l>=<p>", "Audits mod JAR directories for loaders, Mixins, and jar-in-jar entries."],
          ["marrow diff-png <a> <b>", "Compares two PNGs (MAE %, RMSE, and optional 5x diff image)."],
          ["marrow docs", "Extracts `///` doc comments as plain text or JSON."],
          ["marrow arena-init", "Creates a deterministic superflat arena world (default seed `0x6D6172726F77`)."],
          ["marrow launch-plan", "Resolves the PrismLauncher, LWJGL, and audio launch plan for a version."],
          ["marrow capture-docs", "Captures docs demo frames and clips and encodes them for the web."],
          ["marrow encode-web <in> -o <out>", "Encodes PNG, MP4, or `.mvid` captures into WebP or VP9 WebM."],
          ["marrow gen-pack", "Generates a deterministic multi-layer acyclic test pack."],
          ["marrow doctor", "Checks `blood`, Java 25, host artifacts, and agent health."],
          ["marrow tree [dir]", "Prints the resolved mod and package dependency tree."],
        ],
      },
    ],
  },
  {
    slug: "first-mod",
    group: "Start",
    title: "Your first mod",
    short: "Your first mod",
    readTime: "4 min",
    summary: "Build a 12-line HUD coordinates mod, test it in under 10 ms with SimHost, fuse it into a .clot image, and capture a headless screenshot.",
    blocks: [
      {
        type: "callout",
        tone: "status",
        title: "Shipping today vs. actively finishing",
        text: "**Shipping today:** `marrow new`, `marrow test` (`SimHost` in-memory tests), `marrow check`, `marrow build`, `marrow dev`, `marrow inspect`, and `marrow drive` on vanilla `1.21.1` and `26.1.2`. **Actively finishing:** compiling external Blood mods into dynamic `.bmod` libraries inside `marrow fuse` (currently `marrow fuse` packs manifests, hook tables, and `assets/` from a parent pack folder) and full live `marrow.World` host mirroring.",
      },
      {
        type: "p",
        text: "**Goal:** Put a clean coordinates readout in the top-left corner of your Minecraft HUD. Along the way you will see where every file lives, how Blood declares capabilities, how to test without opening Minecraft, and how to grab a screenshot from the CLI.",
      },
      { type: "h2", id: "layout", text: "1. Create the folder layout" },
      {
        type: "p",
        text: "A minimal Marrow mod needs four tiny files. Start from `marrow new coords --ui` or create the folder yourself:",
      },
      {
        type: "files",
        filesTitle: "coords/",
        files: [
          { path: "marrow.blood", note: "Declares id, Minecraft versions, caps, and hooks" },
          { path: "package.blood", note: "Lists the Blood packages your mod imports" },
          { path: "lib.blood", note: "Your 12-line HUD drawing code" },
          { path: "tests.blood", note: "Fast in-memory SimHost test" },
        ],
      },
      { type: "h2", id: "code", text: "2. Write lib.blood" },
      {
        type: "p",
        text: "In Blood, every function declares the services it touches inside `needs { ... }`. Here `on_hud` reads the player's `Vec3d` position (`p.x`, `p.y`, `p.z`) from `marrow.Host` and draws a small titled panel with `marrow.Ui`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "coords/lib.blood",
        code: `namespace coords

/// Draws a live block-coordinate panel in the top-left corner of the HUD.
pub fn on_hud() needs { marrow.Host, marrow.Ui } {
    let p = marrow.Host.pos()
    let box = marrow.rect(16.0f32, 16.0f32, 196.0f32, 48.0f32)
    if marrow.Ui.panel("coords", "Position", box) {
        let line = "\${p.x.to_i64()}, \${p.y.to_i64()}, \${p.z.to_i64()}"
        marrow.Ui.text("xyz", line, 26.0f32, 44.0f32, 0xF2F2EFFFu32)
    }
}`,
        disclosureLabel: "Show marrow.blood and package.blood",
        disclosureCode: {
          lang: "blood",
          label: "coords/marrow.blood & coords/package.blood",
          code: `// coords/marrow.blood
Mod {
    id: "coords"
    name: "Coordinates"
    version: "0.1.0"
    side: .Client
    mc: ["1.21.1", "26.1.2"]
    caps: [.Hud]
    hooks: [.Hud2d]
    deps: []
}

// coords/package.blood
Package {
    name: "coords"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
    ]
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Four quick Blood syntax habits",
        text: "`let` bindings are mutable by default (never write `let mut`), comments use `//`, numeric casts are methods like `.to_i64()`, and every top-level item starts with `pub` or `priv`.",
      },
      { type: "h2", id: "test", text: "3. Test in memory (< 10 ms)" },
      {
        type: "p",
        text: "`marrow.SimHost` implements `Host`, `Ui`, `Gpu`, `World`, and `Data` in memory, with no JVM or window needed. Each `marrow.Ui` call appends a node to `st.tree`, so tests inspect real widget output.",
      },
      {
        type: "code",
        lang: "blood",
        label: "coords/tests.blood",
        code: `namespace coords

test "draws position panel and label" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        on_hud()
    }
    let count = std.sync.Shared.with_mutex<marrow.SimState, u64>(
        sim,
        |mut st: marrow.SimState| -> u64 {
            st.tree.len()
        },
    )
    assert count == 2u64
    marrow.sim_close(move sim)
}`,
      },
      { type: "h2", id: "bundle", text: "4. Test, fuse, and inspect" },
      {
        type: "p",
        text: "Run your unit test, fuse the parent `mods/` directory containing `coords/` into a single BLAKE3-verified `.clot` image, and confirm the manifest appears in the mod table. (Today `marrow fuse` expects a parent directory of mod subfolders and packs manifests, hook tables, and `assets/`; passing a single mod folder directly and compiling external Blood code into `.bmod`s are in progress.)",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test coords
# Pass the parent folder holding coords/marrow.blood (for example ./mods)
marrow fuse ./mods -o pack.clot
marrow inspect pack.clot`,
      },
      { type: "h2", id: "capture", text: "5. Capture a screenshot headlessly" },
      {
        type: "p",
        text: "Start Minecraft with `--agent --headless` using your `pack.clot`, verify the `coords` node appears in `/tree`, and capture the final frame.",
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          src: "/media/docs/first-mod-coords-hud.webp",
          label: "Coordinates HUD panel (top-left)",
          badge: "seed 0x6D6172726F77 · final frame",
          command: "marrow drive tree && marrow drive shot --stage final -o coords-hud.png",
          caption: "Live Position HUD panel rendered over unmodified vanilla Minecraft 26.1.2.",
        },
      },
    ],
  },
  {
    slug: "hot-reload",
    group: "Start",
    title: "Live reload on save",
    short: "Live reload on save",
    readTime: "3 min",
    summary: "Edit code, press save, and reload mod logic live via marrow dev without closing Minecraft. Crashing mods are quarantined automatically.",
    blocks: [
      {
        type: "p",
        text: "Neither Fabric nor NeoForge ships a built-in save-to-reload mod loader workflow: both rely on IDE debugger hotswapping for code and manual vanilla reloads for assets and data. Marrow builds it straight in. `marrow dev` watches your mod folder, rebuilds only the changed dynamic `--dev --cdylib` mod, and swaps its logic live while your world stays open. Adding new blocks, items, or registry entries still requires a client restart because vanilla registries freeze on startup.",
      },
      { type: "h2", id: "run-dev", text: "1. Start the watcher" },
      {
        type: "p",
        text: "Launch Minecraft with `--agent`, then point `marrow dev` at your mod directory and game directory for fast native reload via `marrow dev` (live E2E timing benchmark in progress).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow dev coords --game-dir ./run --slot 0`,
      },
      { type: "h2", id: "how-swap", text: "2. What happens when you save" },
      {
        type: "steps",
        steps: [
          {
            title: "Compile one isolated library",
            text: "Only the changed mod compiles with `--dev --cdylib --rt-prefix bmod`. The rest of your modpack stays untouched.",
          },
          {
            title: "Copy to a shadow path",
            text: "Marrow writes the new library to a versioned filename so the running process never hits a file lock on Windows.",
          },
          {
            title: "Save and restore state",
            text: "The old instance encodes its live state via `SERIALIZE`; the new instance receives those exact bytes via `DESERIALIZE`.",
          },
          {
            title: "Swap atomically",
            text: "Marrow flips the active slot pointer between frames and resumes. Retired handles on Windows are never unloaded with `FreeLibrary`; old shadow files are cleaned up on the next launch.",
          },
        ],
      },
      { type: "h2", id: "state", text: "3. Preserve state across reloads" },
      {
        type: "p",
        text: "Keep stateful counters, toggle flags, or cached animation timers inside a small struct and serialize them as plain bytes. Every dev-mode shared library exposes one compact 7-opcode entry point:",
      },
      {
        type: "code",
        lang: "c",
        label: "Dev-mode module ABI",
        code: `// Single 7-opcode entry exported by every --dev --cdylib mod
int64_t bmod_entry(uint64_t op, uint64_t a0, uint64_t a1);
// 0 = ABI_VER    1 = INIT         2 = SHUTDOWN   3 = DISPATCH
// 4 = SERIALIZE  5 = DESERIALIZE  6 = HOOKS_MASK`,
        disclosureLabel: "Show example serialize / deserialize helpers",
        disclosureCode: {
          lang: "blood",
          label: "coords/state.blood",
          code: `namespace coords

/// Persisted UI toggle state carried across live reloads.
pub struct HudState {
    pub visible: bool
    pub accent_rgba: u32
}

/// Encodes \`HudState\` into a compact 5-byte little-endian buffer.
pub fn serialize(st: HudState) -> Vec<u8> {
    let out = std.bytes.Bytes.with_capacity(5u64)
    out.push_byte(if st.visible { 1u8 } else { 0u8 })
    out.push_byte((st.accent_rgba & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 8u32) & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 16u32) & 0xFFu32).to_u8())
    out.push_byte(((st.accent_rgba >> 24u32) & 0xFFu32).to_u8())
    out.into_vec()
}

/// Decodes \`HudState\`, falling back to defaults on a short buffer.
pub fn deserialize(raw: [u8]) -> HudState {
    if raw.len() < 5u64 {
        return HudState { visible: true, accent_rgba: 0xF2F2EFFFu32 }
    }
    let rgba = raw[1u64].to_u32()
        | (raw[2u64].to_u32() << 8u32)
        | (raw[3u64].to_u32() << 16u32)
        | (raw[4u64].to_u32() << 24u32)
    HudState { visible: raw[0u64] != 0u8, accent_rgba: rgba }
}`,
        },
      },
      { type: "h2", id: "quarantine", text: "4. The 3-in-60 trap firewall" },
      {
        type: "p",
        text: "Every native call runs behind Blood's automatic trap boundary. An out-of-bounds index or failed `assert` never brings down the JVM or corrupts your world save.",
      },
      {
        type: "callout",
        tone: "warn",
        title: "3 traps in 60 frames pauses that mod slot",
        text: "On the first or second trap, Marrow records the report in `GET /logs` and finishes the frame normally. Three traps inside 60 frames quarantine just that mod slot so your frame rate stays smooth. Fix the bug, hit save, and the next live reload brings the slot straight back online.",
      },
    ],
  },
];