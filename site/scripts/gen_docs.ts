#!/usr/bin/env bun
// Generates src/generated/apiDocs.ts and src/generated/receipts.ts
// by scanning ../marrow/<pkg>/**/*.blood and ../tests/bench/receipts/*.json.
// When a package only contains a placeholder stub, curated contract entries are emitted as origin: "seeded".
import { join, relative, resolve } from "node:path";

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

const SITE_DIR = resolve(import.meta.dir, "..");
const REPO_DIR = resolve(SITE_DIR, "..");
const MARROW_DIR = REPO_DIR;
const OUT_DIR = join(SITE_DIR, "src", "generated");

const PACKAGES: { dir: string; pkg: string; namespace: string; tier: number; summary: string }[] = [
  { dir: "packages/sdk", pkg: "marrow", namespace: "marrow", tier: 1, summary: "Public 5-service mod SDK v2 (Host, Ui, Gpu, World, Data) and unified SimHost test layer." },
  { dir: "packages/core/wire", pkg: "wire", namespace: "wire", tier: 0, summary: "Zero-copy HostFrame (4,096 B), SPSC rings, hook bits, and little-endian codecs." },
  { dir: "packages/core/pack", pkg: "pack", namespace: "pack", tier: 0, summary: "Deterministic .clot fused pack builder (BLAKE3-256) and zero-alloc mmap reader." },
  { dir: "packages/core/manifest", pkg: "manifest", namespace: "manifest", tier: 1, summary: "marrow.blood parser (Mod/Library/Kit/Pack), SemVer validation, capability firewall, lockfile v2, and dispatch emitter." },
  { dir: "packages/game/resource", pkg: "resource", namespace: "resource", tier: 0, summary: "Unified 16-byte ResourceStack, binary TLV MetaStore, filters, Inventory, and StorageLedger." },
  { dir: "packages/game/thermo", pkg: "thermo", namespace: "thermo", tier: 0, summary: "Zero-float fixed-point milli-Kelvin heat, fluid, chemical mix, radiation, and reactor solvers." },
  { dir: "packages/game/graph", pkg: "graph", namespace: "graph", tier: 0, summary: "ChunkSpatialIndex, CSR transport graphs, Union-Find, MultiblockSolver, 16-channel router, and RedstoneNet." },
  { dir: "packages/game/storage", pkg: "storage", namespace: "storage", tier: 1, summary: "Multi-disk priority-bucketed StorageNetwork, MRSD1 binary codec, query parser, and delta ring." },
  { dir: "packages/game/craft", pkg: "craft", namespace: "craft", tier: 1, summary: "TagStore, RecipeIndex, iterative flat-DAG AutocraftSolver, and fixed-point EmcSolver." },
  { dir: "packages/game/content", pkg: "content", namespace: "content", tier: 1, summary: "Declarative binary definitions for blocks, items, tools, armor, fluids, chemicals, entities, loot, and configs." },
  { dir: "packages/game/combat", pkg: "combat", namespace: "combat", tier: 1, summary: "Mining, weapon, armor, energy-shield, durability, enchantments, status effects, and modular tool math." },
  { dir: "packages/game/ai", pkg: "ai", namespace: "ai", tier: 1, summary: "Generational SoA EntityWorld, SpatialGrid3D, swept AABB physics, bounded A* pathfinding, and GoalRunner." },
  { dir: "packages/game/noise", pkg: "noise", namespace: "noise", tier: 1, summary: "Xoroshiro128++, Perlin/Normal/Worley noise, iterative DensityGraph, 6D biomes, surface rules, and structures." },
  { dir: "packages/engine/chunk", pkg: "chunk", namespace: "chunk", tier: 1, summary: "Standalone native 16x16x16 culled & greedy chunk mesher, smooth AO, 47-tile CTM LUT, and frustum culler." },
  { dir: "packages/engine/mesh", pkg: "mesh", namespace: "mesh", tier: 1, summary: "MaxRects atlas packer, Minecraft JSON model & multipart blockstate baker, OBJ parser, and VoxelShape raycast." },
  { dir: "packages/engine/anim", pkg: "anim", namespace: "anim", tier: 1, summary: "Skeletal rigs, quaternions, Bedrock animation JSON parser, blending, and 256-bone mat3x4 palette solver." },
  { dir: "packages/engine/particle", pkg: "particle", namespace: "particle", tier: 1, summary: "131,072-slot SoA GPU particle pool, emitters, and 32-byte instanced packer." },
  { dir: "packages/engine/layout", pkg: "layout", namespace: "layout", tier: 1, summary: "Iterative flexbox, O(1) virtual-scroll grid, 9-point HUD anchors, exclusion zones, and springs." },
  { dir: "packages/core/text", pkg: "text", namespace: "text", tier: 0, summary: "Rich formatted text, compact binary LocaleTable, word-wrap, and UTF-8 TextEditor with undo/redo." },
  { dir: "packages/engine/theme", pkg: "theme", namespace: "theme", tier: 0, summary: "Theme tokens (vanilla light/dark & studio dark/high-contrast), 9-slice tessellator, and procedural 256x256 atlas." },
  { dir: "packages/engine/font", pkg: "font", namespace: "font", tier: 0, summary: "Proportional pixel font scanner and pure-Blood TrueType parser + SDF/AA rasterizer." },
  { dir: "packages/engine/input", pkg: "input", namespace: "input", tier: 0, summary: "Keybind & chord registry, conflict detection, repeat/double-tap tracking, and slot drag-split gestures." },
  { dir: "packages/game/cmd", pkg: "cmd", namespace: "cmd", tier: 0, summary: "Declarative Brigadier-style command parser, selectors, relative coords, permissions, and tab completion." },
  { dir: "packages/game/net", pkg: "net", namespace: "net", tier: 1, summary: "Bit-packed codecs, rate-limited PacketRouter, ChunkTracker, login handshake, and anti-dupe ScreenTable." },
  { dir: "packages/core/save", pkg: "save", namespace: "save", tier: 1, summary: "Crash-safe BLAKE3 BlobFrame, torn-write WalLog, RegionStore, and SchemaPlan migrations." },
  { dir: "packages/core/nbt", pkg: "nbt", namespace: "nbt", tier: 0, summary: "Arena-backed Minecraft NBT (BE/gzip/zlib/rootless), SNBT, and Anvil .mca reader with bomb guards." },
  { dir: "packages/game/schematic", pkg: "schematic", namespace: "schematic", tier: 1, summary: "Sponge .schem v2/v3, vanilla structure .nbt, and Litematica .litematic codecs." },
  { dir: "packages/game/portal", pkg: "portal", namespace: "portal", tier: 1, summary: "Planar portal frame matcher, linked-portal cache with coordinate scaling, and safe exit search." },
  { dir: "packages/game/progress", pkg: "progress", namespace: "progress", tier: 1, summary: "Advancement/quest DAG, trigger matching, idempotent rewards, toasts, and player statistics." },
  { dir: "packages/engine/audio", pkg: "audio", namespace: "audio", tier: 0, summary: "Procedural DSP synthesizer, biquad filters, clean-room presets, and WAV PCM16 codec." },
  { dir: "packages/core/expr", pkg: "expr", namespace: "expr", tier: 0, summary: "Zero-alloc sandboxed Molang & bytecode expression compiler and stack VM." },
  { dir: "packages/core/semver", pkg: "semver", namespace: "semver", tier: 0, summary: "SemVer 2.0.0 parser, Cargo-style ranges, and backtracking dependency resolver." },
  { dir: "packages/core/zip", pkg: "zip", namespace: "zip", tier: 0, summary: "Safe pure-Blood ZIP reader/writer with traversal, symlink, and zip-bomb defenses." },
  { dir: "packages/core/bcfg", pkg: "bcfg", namespace: "bcfg", tier: 0, summary: "Canonical .bcfg, .properties, and options.txt parser and encoder." },
  { dir: "packages/core/http", pkg: "http", namespace: "http", tier: 0, summary: "Zero-copy HTTP/1.1 framing, URL percent-encoding, MIME lookup, Base64, and JSON-RPC 2.0." },
  { dir: "packages/core/diag", pkg: "diag", namespace: "diag", tier: 1, summary: "Per-mod timing histograms, secret scrubber, crash report builder, and Chrome-trace ring." },
  { dir: "packages/agent/bot", pkg: "bot", namespace: "bot", tier: 1, summary: "Cancellable, timeout-bounded headless player controller (goto, look, dig, interact, events)." },
  { dir: "packages/agent/video", pkg: "video", namespace: "video", tier: 1, summary: "Async PBO ring, realtime/fixed-step pacing, lossless .mvid RLE codec, and ffmpeg argv builder." },
  { dir: "packages/agent/launcher", pkg: "launcher", namespace: "launcher", tier: 1, summary: "Standalone vanilla Minecraft metadata parser, safe native extractor, and PNG snapshot diff." },
  { dir: "packages/agent/importer", pkg: "importer", namespace: "importer", tier: 1, summary: "License-audited upstream asset compiler (Mekanism, Ender IO, Refined Storage, JEI -> .clot)." },
  { dir: "packages/core/math", pkg: "math", namespace: "math", tier: 0, summary: "V2/V3/V4/M4 math, frustum culling, and HDR tonemap helpers." },
  { dir: "packages/core/image", pkg: "image", namespace: "image", tier: 0, summary: "Pure-Blood 5-filter PNG decoder and stored-DEFLATE PNG encoder." },
  { dir: "packages/engine/gpu", pkg: "gpu", namespace: "gpu", tier: 2, summary: "OpenGL program cache, FBO/MRT routing, 6-mip Kawase bloom, and PBO screenshots." },
  { dir: "packages/engine/ui", pkg: "ui", namespace: "ui", tier: 2, summary: "Immediate-mode 1-draw-call SDF UI with live semantic tree emission." },
  { dir: "packages/agent/agent", pkg: "agent", namespace: "agent", tier: 3, summary: "Loopback HTTP/1.1 control server, VirtualClock, and 3-in-60 trap quarantine." },
];

function parseListClause(sig: string, keyword: "needs" | "fails"): string[] {
  const re = new RegExp(`\\b${keyword}\\s*\\{([^}]*)\\}`);
  const m = re.exec(sig);
  if (!m) return [];
  return m[1]
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
}

function parseBloodFile(
  src: string,
  relFile: string,
  meta: { pkg: string; namespace: string; tier: number }
): { items: ApiItem[]; isPlaceholderOnly: boolean } {
  const lines = src.split(/\r?\n/);
  const items: ApiItem[] = [];
  let ns = meta.namespace;
  let pendingDocs: string[] = [];
  let pendingAttrs: string[] = [];

  for (let i = 0; i < lines.length; i++) {
    const raw = lines[i];
    const trimmed = raw.trim();

    if (trimmed === "") {
      pendingDocs = [];
      pendingAttrs = [];
      continue;
    }

    if (trimmed.startsWith("namespace ")) {
      ns = trimmed.slice("namespace ".length).trim().split(/\s+/)[0] || ns;
      pendingDocs = [];
      pendingAttrs = [];
      continue;
    }

    if (trimmed.startsWith("///")) {
      pendingDocs.push(trimmed.slice(3).trim());
      continue;
    }

    if (trimmed.startsWith("//")) {
      continue;
    }

    // Collect leading attributes on their own line or inline
    let lineBody = trimmed;
    const inlineAttrs: string[] = [];
    while (lineBody.startsWith("@")) {
      const m = /^@[a-zA-Z_][a-zA-Z0-9_]*(?:\([^)]*\))?/.exec(lineBody);
      if (!m) break;
      inlineAttrs.push(m[0]);
      lineBody = lineBody.slice(m[0].length).trim();
    }
    if (lineBody === "") {
      pendingAttrs.push(...inlineAttrs);
      continue;
    }

    const attrs = [...pendingAttrs, ...inlineAttrs];
    const doc = pendingDocs.join(" ").trim();
    const startLine = i + 1;

    const svcMatch = /^pub\s+(?:shareable\s+)?(?:extern\s+)?service\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(lineBody);
    const fnMatch = /^pub\s+fn\s+([A-Za-z_][A-Za-z0-9_.]*)/.exec(lineBody);
    const structMatch = /^pub\s+struct\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(lineBody);
    const enumMatch = /^pub\s+enum\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(lineBody);
    const constMatch = /^pub\s+const\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(lineBody);

    if (svcMatch) {
      const name = svcMatch[1];
      const methods: ApiMethod[] = [];
      let depth = (lineBody.match(/\{/g)?.length ?? 0) - (lineBody.match(/\}/g)?.length ?? 0);
      let mDocs: string[] = [];
      while (depth > 0 && i + 1 < lines.length) {
        i++;
        const ml = lines[i].trim();
        depth += (ml.match(/\{/g)?.length ?? 0) - (ml.match(/\}/g)?.length ?? 0);
        if (ml.startsWith("///")) {
          mDocs.push(ml.slice(3).trim());
        } else if (ml.startsWith("fn ")) {
          const mm = /^fn\s+([A-Za-z_][A-Za-z0-9_]*)/.exec(ml);
          if (mm) {
            methods.push({
              name: mm[1],
              signature: ml.replace(/\{\s*$/, "").trim(),
              doc: mDocs.join(" ").trim(),
              needs: parseListClause(ml, "needs"),
              fails: parseListClause(ml, "fails"),
            });
          }
          mDocs = [];
        } else if (ml === "" || ml === "}") {
          mDocs = [];
        }
      }
      items.push({
        id: `${meta.pkg}:service:${name}`,
        pkg: meta.pkg,
        namespace: ns,
        tier: meta.tier,
        kind: "service",
        name,
        signature: lineBody.replace(/\{.*$/, "").trim(),
        doc,
        attrs,
        needs: parseListClause(lineBody, "needs"),
        fails: parseListClause(lineBody, "fails"),
        methods,
        file: relFile,
        line: startLine,
        origin: "source",
      });
    } else if (fnMatch) {
      const name = fnMatch[1];
      let sig = lineBody;
      let braceIdx = sig.indexOf("{");
      while (braceIdx === -1 && i + 1 < lines.length && !sig.endsWith(")")) {
        const next = lines[i + 1].trim();
        if (next.startsWith("pub ") || next.startsWith("priv ") || next.startsWith("///") || next === "") break;
        i++;
        sig += " " + next;
        braceIdx = sig.indexOf("{");
      }
      // Keep needs { ... } and fails { ... } clauses while stripping body {
      const cleaned = sig
        .replace(/\s*\{\s*(?:\/\/.*)?$/, "")
        .replace(/\s+\{\s*[^}]*$/, (m) => (m.includes("needs") || m.includes("fails") ? m : ""))
        .trim();
      items.push({
        id: `${meta.pkg}:fn:${name}`,
        pkg: meta.pkg,
        namespace: ns,
        tier: meta.tier,
        kind: "fn",
        name,
        signature: cleaned,
        doc,
        attrs,
        needs: parseListClause(cleaned, "needs"),
        fails: parseListClause(cleaned, "fails"),
        file: relFile,
        line: startLine,
        origin: "source",
      });
    } else if (structMatch) {
      const name = structMatch[1];
      const fields: { name: string; type: string; doc?: string }[] = [];
      let block = lineBody;
      if (lineBody.includes("{") && !lineBody.includes("}")) {
        let depth = 1;
        let fDoc = "";
        while (depth > 0 && i + 1 < lines.length) {
          i++;
          const fl = lines[i].trim();
          depth += (fl.match(/\{/g)?.length ?? 0) - (fl.match(/\}/g)?.length ?? 0);
          block += "\n" + lines[i];
          if (fl.startsWith("///")) {
            fDoc = (fDoc ? fDoc + " " : "") + fl.slice(3).trim();
          } else if (fl.startsWith("pub ")) {
            const fm = /^pub\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*([^,}]+)/.exec(fl);
            if (fm) fields.push({ name: fm[1], type: fm[2].trim(), doc: fDoc || undefined });
            fDoc = "";
          } else {
            fDoc = "";
          }
        }
      } else if (lineBody.includes("{") && lineBody.includes("}")) {
        const inner = lineBody.slice(lineBody.indexOf("{") + 1, lineBody.lastIndexOf("}"));
        for (const part of inner.split(",")) {
          const fm = /^pub\s+([A-Za-z_][A-Za-z0-9_]*)\s*:\s*(.+)$/.exec(part.trim());
          if (fm) fields.push({ name: fm[1], type: fm[2].trim() });
        }
      }
      items.push({
        id: `${meta.pkg}:struct:${name}`,
        pkg: meta.pkg,
        namespace: ns,
        tier: meta.tier,
        kind: "struct",
        name,
        signature: block.length > 260 ? `pub struct ${name}` : lineBody,
        doc,
        attrs,
        needs: [],
        fails: [],
        fields: fields.length ? fields : undefined,
        file: relFile,
        line: startLine,
        origin: "source",
      });
    } else if (enumMatch) {
      const name = enumMatch[1];
      const variants: { name: string; doc?: string }[] = [];
      if (lineBody.includes("{") && lineBody.includes("}")) {
        const inner = lineBody.slice(lineBody.indexOf("{") + 1, lineBody.lastIndexOf("}"));
        for (const part of inner.split(",")) {
          const v = part.trim();
          if (v) variants.push({ name: v });
        }
      } else if (lineBody.includes("{")) {
        let depth = 1;
        let vDoc = "";
        while (depth > 0 && i + 1 < lines.length) {
          i++;
          const vl = lines[i].trim();
          depth += (vl.match(/\{/g)?.length ?? 0) - (vl.match(/\}/g)?.length ?? 0);
          if (vl.startsWith("///")) vDoc = (vDoc ? vDoc + " " : "") + vl.slice(3).trim();
          else if (vl && vl !== "}") {
            variants.push({ name: vl.replace(/,$/, ""), doc: vDoc || undefined });
            vDoc = "";
          }
        }
      }
      items.push({
        id: `${meta.pkg}:enum:${name}`,
        pkg: meta.pkg,
        namespace: ns,
        tier: meta.tier,
        kind: "enum",
        name,
        signature: lineBody.includes("}") ? lineBody : `pub enum ${name} { ... }`,
        doc,
        attrs,
        needs: [],
        fails: [],
        variants: variants.length ? variants : undefined,
        file: relFile,
        line: startLine,
        origin: "source",
      });
    } else if (constMatch) {
      const name = constMatch[1];
      items.push({
        id: `${meta.pkg}:const:${name}`,
        pkg: meta.pkg,
        namespace: ns,
        tier: meta.tier,
        kind: "const",
        name,
        signature: lineBody,
        doc,
        attrs,
        needs: [],
        fails: [],
        file: relFile,
        line: startLine,
        origin: "source",
      });
    }

    pendingDocs = [];
    pendingAttrs = [];
  }

  const realItems = items.filter((it) => it.name !== "PLACEHOLDER_VERSION");
  return { items: realItems, isPlaceholderOnly: realItems.length === 0 };
}

function makeSeeded(): ApiItem[] {
  const s = (
    pkg: string,
    tier: number,
    kind: ApiKind,
    name: string,
    signature: string,
    doc: string,
    extra: Partial<ApiItem> = {}
  ): ApiItem => ({
    id: `${pkg}:${kind}:${name}`,
    pkg,
    namespace: pkg === "marrow" ? "marrow" : pkg,
    tier,
    kind,
    name,
    signature,
    doc,
    attrs: [],
    needs: [],
    fails: [],
    file: pkg === "marrow" ? "marrow/sdk/lib.blood" : `marrow/${pkg}/lib.blood`,
    line: 1,
    origin: "seeded",
    ...extra,
  });

  return [
    // Tier 1: marrow (5 orthogonal services + core types)
    s(
      "marrow",
      1,
      "service",
      "Host",
      "pub service Host",
      "Core runtime frame, input, messaging, asset, config, logging, and mod lifecycle service. A starter 12-line mod only imports marrow and declares needs { marrow.Host }.",
      {
        needs: ["marrow.Host"],
        methods: [
          { name: "mc_version", signature: "fn mc_version() -> u32", doc: "Packed Minecraft version integer (10710, 12101, or 260102).", needs: [], fails: [] },
          { name: "frame_index", signature: "fn frame_index() -> u64", doc: "Monotonic rendered frame counter since boot.", needs: [], fails: [] },
          { name: "dt", signature: "fn dt() -> f32", doc: "Elapsed seconds since the previous frame.", needs: [], fails: [] },
          { name: "time_ns", signature: "fn time_ns() -> u64", doc: "Wall or deterministic VirtualClock nanoseconds.", needs: [], fails: [] },
          { name: "world_time", signature: "fn world_time() -> i64", doc: "Current Minecraft world time in ticks (24,000 per day).", needs: [], fails: [] },
          { name: "pos", signature: "fn pos() -> (f64, f64, f64)", doc: "Camera or player world position (x, y, z).", needs: [], fails: [] },
          { name: "angles", signature: "fn angles() -> (f32, f32, f32)", doc: "Camera orientation in degrees (yaw, pitch, roll).", needs: [], fails: [] },
          { name: "dim", signature: "fn dim() -> i32", doc: "Active dimension ID (0 overworld, -1 nether, 1 end).", needs: [], fails: [] },
          { name: "key", signature: "fn key(code: u32) -> bool", doc: "True while the given key code is held down.", needs: [], fails: [] },
          { name: "tapped", signature: "fn tapped(code: u32) -> bool", doc: "True on the single frame the key transitioned up to down.", needs: [], fails: [] },
          { name: "pointer", signature: "fn pointer() -> (f32, f32, u32)", doc: "Pointer position (x, y) in logical GUI coordinates and button mask.", needs: [], fails: [] },
          { name: "scroll", signature: "fn scroll() -> (f32, f32)", doc: "Frame scroll wheel delta (dx, dy).", needs: [], fails: [] },
          { name: "cursor", signature: "fn cursor(grabbed: bool)", doc: "Requests cursor grab or release for interactive mod drawers.", needs: [], fails: [] },
          { name: "cmd", signature: "fn cmd(opcode: u16, payload: [u8]) -> bool", doc: "Enqueues an 8-byte-aligned command onto the 64 KiB CmdRing.", needs: [], fails: [] },
          { name: "send", signature: "fn send(chan_hash: u64, payload: [u8]) -> bool", doc: "Writes a framed message into the zero-copy PacketArena (or blood:raw in MP).", needs: [], fails: [] },
          { name: "recv", signature: "fn recv(chan_hash: u64, mut out: [u8]) -> Option<(u32, u32)>", doc: "Polls the next framed message, returning .Some((sender_id, byte_len)).", needs: [], fails: [] },
          { name: "asset", signature: "fn asset(ns_path: str) -> Option<[u8]>", doc: "Zero-alloc slice view into the .clot ASSET_VFS via O(log N) xxh64 lookup.", needs: [], fails: [] },
          { name: "cfg", signature: "fn cfg(key: str, fallback: str) -> str", doc: "Reads a typed string entry from config/marrow.bcfg.", needs: [], fails: [] },
          { name: "set_cfg", signature: "fn set_cfg(key: str, val: str)", doc: "Updates a config entry in memory and queues persistence.", needs: [], fails: [] },
          { name: "log", signature: "fn log(level: u8, msg: str)", doc: "Appends a structured line to the runtime log ring.", needs: [], fails: [] },
          { name: "mod_count", signature: "fn mod_count() -> u32", doc: "Number of mods mounted in the active .clot image.", needs: [], fails: [] },
          { name: "mod_info", signature: "fn mod_info(slot: u32) -> ModInfo", doc: "Reads caps mask, hook mask, trap count, and last runtime microseconds.", needs: [], fails: [] },
          { name: "mod_id", signature: "fn mod_id(slot: u32) -> str", doc: "Returns the canonical mod ID string for a slot.", needs: [], fails: [] },
          { name: "mod_toggle", signature: "fn mod_toggle(slot: u32, on: bool)", doc: "Enables or disables a mod slot without restarting Minecraft.", needs: [], fails: [] },
          { name: "mod_reload", signature: "fn mod_reload(slot: u32) -> bool", doc: "Triggers an incremental hot-reload for a dev-mode mod slot.", needs: [], fails: [] },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "service",
      "Ui",
      "pub service Ui",
      "Immediate-mode 8-primitive UI rendered in a single instanced SDF draw call. Every call emits a semantic UI tree node so agents can read GET /tree and click via POST /act automatically.",
      {
        needs: ["marrow.Ui"],
        methods: [
          { name: "panel", signature: "fn panel(id: str, title: str, rect: Rect) -> bool", doc: "Opens a bordered panel surface and registers a Panel node.", needs: [], fails: [] },
          { name: "tab", signature: "fn tab(id: str, label: str, active: bool, rect: Rect) -> bool", doc: "Draws a flat inline tab trigger; returns true when clicked.", needs: [], fails: [] },
          { name: "button", signature: "fn button(id: str, label: str, rect: Rect) -> bool", doc: "Draws a tactile button; returns true on release inside bounds.", needs: [], fails: [] },
          { name: "slider", signature: "fn slider(id: str, label: str, val: f32, lo: f32, hi: f32, rect: Rect) -> f32", doc: "Horizontal scalar slider with tabular value readout.", needs: [], fails: [] },
          { name: "toggle", signature: "fn toggle(id: str, label: str, on: bool, rect: Rect) -> bool", doc: "Boolean switch returning the updated state.", needs: [], fails: [] },
          { name: "text", signature: "fn text(id: str, content: str, x: f32, y: f32, rgba: u32)", doc: "Renders crisp bitpacked-atlas text at logical coordinates.", needs: [], fails: [] },
          { name: "input", signature: "fn input(id: str, val: str, rect: Rect) -> str", doc: "Single-line text field driven by the EventRing character stream.", needs: [], fails: [] },
          { name: "plot", signature: "fn plot(id: str, samples: [f32], rect: Rect, rgba: u32)", doc: "Compact sparkline/frame-time strip (used by Vitals).", needs: [], fails: [] },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "service",
      "Gpu",
      "pub service Gpu",
      "Render, camera, and shader-pack controls. Imported only by graphics, shader, zoom, or freecam mods.",
      {
        needs: ["marrow.Gpu"],
        methods: [
          { name: "viewport", signature: "fn viewport() -> (i32, i32)", doc: "Current framebuffer dimensions in physical pixels.", needs: [], fails: [] },
          { name: "set_fov", signature: "fn set_fov(scale: f32)", doc: "Applies a smooth multiplicative FOV scale (1.0 default).", needs: [], fails: [] },
          { name: "set_camera", signature: "fn set_camera(active: bool, x: f64, y: f64, z: f64, yaw: f32, pitch: f32)", doc: "Detaches the camera for freecam or cinematic pans.", needs: [], fails: [] },
          { name: "set_pack", signature: "fn set_pack(pack_idx: u32)", doc: "Switches the active Bloodstream shader pack (supports mid-sweep retargeting).", needs: [], fails: [] },
          { name: "set_knob", signature: "fn set_knob(name: str, val: f32)", doc: "Writes a named shader uniform knob into BloodUbo.", needs: [], fails: [] },
          { name: "rain", signature: "fn rain() -> f32", doc: "Current rain strength in [0.0, 1.0].", needs: [], fails: [] },
          { name: "time01", signature: "fn time01() -> f32", doc: "Normalized time of day in [0.0, 1.0).", needs: [], fails: [] },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "service",
      "Sim",
      "pub service Sim",
      "Deterministic world, chunk generation, and SoA factory-network service. Imported only by content, worldgen, and tech mods.",
      {
        needs: ["marrow.Sim"],
        methods: [
          { name: "seed", signature: "fn seed() -> u64", doc: "Deterministic world seed for chunk and ore generation.", needs: [], fails: [] },
          { name: "get_block", signature: "fn get_block(x: i32, y: i32, z: i32) -> u32", doc: "Reads the packed block state ID at world coordinates.", needs: [], fails: [] },
          { name: "set_block", signature: "fn set_block(x: i32, y: i32, z: i32, state_id: u32)", doc: "Queues a block placement on the CmdRing.", needs: [], fails: [] },
          { name: "emit_column", signature: "fn emit_column(cx: i32, cz: i32, lx: u32, lz: u32, height: i32, biome_id: u16)", doc: "Writes a terrain column height and biome inside HOOK_CHUNK_GEN.", needs: [], fails: [] },
          { name: "emit_ore", signature: "fn emit_ore(bx: i32, by: i32, bz: i32, block_id: u16)", doc: "Emits a custom ore block into the generating chunk.", needs: [], fails: [] },
          { name: "node_add", signature: "fn node_add(kind: MachineKind, x: i32, y: i32, z: i32, rate: u16) -> u32", doc: "Appends an extractor, conduit, or smelter to the SoA MachineWorld.", needs: [], fails: [] },
          { name: "node_link", signature: "fn node_link(src: u32, dst: u32, rate: u16)", doc: "Connects two factory nodes with a bounded transfer rate.", needs: [], fails: [] },
          { name: "node_step", signature: "fn node_step(ticks: u32) -> u64", doc: "Advances the flat SoA factory network and returns total transferred units.", needs: [], fails: [] },
          { name: "node_count", signature: "fn node_count() -> u32", doc: "Returns total active machine nodes in the simulation.", needs: [], fails: [] },
          { name: "node_energy", signature: "fn node_energy(id: u32) -> u32", doc: "Reads buffered energy stored in a single node.", needs: [], fails: [] },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "struct",
      "SimHost",
      "pub struct SimHost",
      "Single deterministic in-memory test layer providing Host, Ui, Gpu, and Sim via Shared<Mutex<SimState>>. Runs blood test suites in milliseconds with zero JVM and zero OpenGL context.",
      {
        file: "marrow/sdk/sim_host.blood",
        methods: [
          { name: "new", signature: "fn SimHost.new() -> SimHost", doc: "Creates a fresh deterministic test world pinned to tick 0 and MC 1.21.1.", needs: [], fails: [] },
          { name: "press", signature: "fn press(mut h: SimHost, key_code: u32)", doc: "Marks a key as held and tapped for the next frame.", needs: [], fails: [] },
          { name: "tick", signature: "fn tick(mut h: SimHost, dt_sec: f32)", doc: "Advances frame_index, wall time, and clears edge-triggered input flags.", needs: [], fails: [] },
          { name: "run", signature: "fn run<T>(h: SimHost, f: fn() -> T needs { Host, Ui, Gpu, Sim }) -> T", doc: "Executes a mod hook inside all four mocked services.", needs: [], fails: [] },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "enum",
      "Side",
      "@derive(Copy, Eq) pub enum Side { Client, Server, Both }",
      "Declares where a mod's hooks are allowed to execute.",
      {
        attrs: ["@derive(Copy, Eq)"],
        variants: [
          { name: "Client", doc: "Render, HUD, and local input hooks only." },
          { name: "Server", doc: "Server tick, worldgen, and headless logic only." },
          { name: "Both", doc: "Client and server via zero-copy LocalChannelRing in singleplayer." },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "enum",
      "UiRole",
      "@derive(Copy, Eq) pub enum UiRole { Window, Panel, Tab, Button, Slider, Toggle, Text, Input }",
      "Semantic node roles exported by GET /tree for agent-first UI driving.",
      {
        attrs: ["@derive(Copy, Eq)"],
        variants: ["Window", "Panel", "Tab", "Button", "Slider", "Toggle", "Text", "Input"].map((name) => ({ name })),
      }
    ),
    s(
      "marrow",
      1,
      "struct",
      "Rect",
      "@derive(Copy) pub struct Rect { pub x: f32, pub y: f32, pub w: f32, pub h: f32 }",
      "Axis-aligned logical GUI rectangle in scaled pixels.",
      {
        attrs: ["@derive(Copy)"],
        fields: [
          { name: "x", type: "f32" },
          { name: "y", type: "f32" },
          { name: "w", type: "f32" },
          { name: "h", type: "f32" },
        ],
      }
    ),
    s(
      "marrow",
      1,
      "struct",
      "ModInfo",
      "@derive(Copy, Eq) pub struct ModInfo",
      "Live runtime snapshot for a single loaded mod slot, rendered by Probe.",
      {
        attrs: ["@derive(Copy, Eq)"],
        fields: [
          { name: "slot", type: "u32", doc: "Zero-based topological slot index." },
          { name: "caps_mask", type: "u64", doc: "Granted engine and host capability bitmap." },
          { name: "hooks_mask", type: "u64", doc: "Subscribed HOOK_* bitmask." },
          { name: "traps", type: "u32", doc: "Traps caught inside the current 60-frame window." },
          { name: "enabled", type: "bool", doc: "False when toggled off or quarantined." },
          { name: "last_us", type: "u32", doc: "Last frame dispatch time in microseconds." },
        ],
      }
    ),

    // Tier 0: wire
    s("wire", 0, "const", "FRAME_MAGIC", "pub const FRAME_MAGIC: u32 = 0x4D525731u32", "Little-endian ASCII magic bytes \"MRW1\" at offset 0x000 of HostFrame."),
    s("wire", 0, "const", "HOST_FRAME_BYTES", "pub const HOST_FRAME_BYTES: u64 = 4096u64", "Fixed size of the 128-byte coherence-granule-aligned HostFrame."),
    s("wire", 0, "struct", "HostFrame", "@repr(C) @derive(Copy) pub struct HostFrame { pub bytes: [u8; 4096] }", "Off-heap 4,096-byte shared frame shared between Java and Blood with zero copies.", {
      attrs: ["@repr(C)", "@derive(Copy)"],
      fields: [{ name: "bytes", type: "[u8; 4096]" }],
    }),
    s("wire", 0, "fn", "event_push", "pub fn event_push(mut ring: [u8], ev: EventRecord) -> bool", "Appends a 16-byte input or world event into the 64 KiB SPSC EventRing."),
    s("wire", 0, "fn", "cmd_push", "pub fn cmd_push(mut ring: [u8], opcode: u16, flags: u16, payload: [u8]) -> bool", "Appends an 8-byte-aligned host command into the 64 KiB SPSC CmdRing."),
    s("wire", 0, "fn", "packet_push", "pub fn packet_push(mut half_ring: [u8], chan_hash: u64, sender: u32, payload: [u8]) -> bool", "Writes a framed C2S or S2C message into the 256 KiB PacketArena."),

    // Tier 0: pack
    s("pack", 0, "const", "CLOT_MAGIC", "pub const CLOT_MAGIC: [u8; 8] = b\"CLOTIMG1\"", "8-byte header signature at byte 0 of every .clot fused pack image."),
    s("pack", 0, "fn", "verify_digest", "pub fn verify_digest(raw: [u8]) -> bool", "Verifies the header BLAKE3-256 digest over header[0..32] + image[64..total_bytes] with 0 heap allocations."),
    s("pack", 0, "fn", "section_slice", "pub fn section_slice(raw: [u8], sect_id: u64) -> Option<[u8]>", "Returns a 64-byte-aligned zero-copy slice view into one of the 10 canonical .clot sections."),
    s("pack", 0, "fn", "lookup_asset_hash", "pub fn lookup_asset_hash(raw: [u8], xxh: u64) -> Option<[u8]>", "Binary-searches ASSET_VFS in O(log N) with zero heap allocations."),
    s("pack", 0, "fn", "build_clot", "pub fn build_clot(mods: [ModBlob], assets: [AssetBlob]) -> Vec<u8>", "Packs mods, topological order, hook tables, assets, and caches into one deterministic .clot image."),

    // Tier 0: manifest
    s("manifest", 0, "fn", "parse_manifest", "pub fn parse_manifest(src: str) -> ModManifest fails { ParseErr }", "Parses a canonical marrow.blood data-literal manifest into a typed struct.", {
      fails: ["ParseErr"],
    }),
    s("manifest", 0, "fn", "resolve_order", "pub fn resolve_order(mods: [ModManifest]) -> Vec<u16> fails { CycleErr, MissingDep }", "Runs deterministic Kahn topological sorting over mod dependencies.", {
      fails: ["CycleErr", "MissingDep"],
    }),
    s("manifest", 0, "fn", "emit_fused_dispatch", "pub fn emit_fused_dispatch(mods: [ModManifest], order: [u16]) -> str", "Emits generated_dispatch.blood with UNION_HOOKS_MASK and scoped provide { ... } blocks."),

    // Tier 0: math & image
    s("math", 0, "struct", "V3", "@repr(C) @derive(Copy) pub struct V3 { pub x: f32, pub y: f32, pub z: f32 }", "Single-precision 3D vector for camera, sun direction, and frustum math.", {
      attrs: ["@repr(C)", "@derive(Copy)"],
      fields: [{ name: "x", type: "f32" }, { name: "y", type: "f32" }, { name: "z", type: "f32" }],
    }),
    s("math", 0, "fn", "aces_film", "pub fn aces_film(x: f32) -> f32", "Scalar ACES filmic tonemap approximation used by HDR shader packs."),
    s("image", 0, "fn", "decode_png", "pub fn decode_png(raw: [u8]) -> RgbaImage fails { PngErr }", "Pure-Blood 5-filter PNG decoder with zero C dependencies.", { fails: ["PngErr"] }),
    s("image", 0, "fn", "encode_png", "pub fn encode_png(w: u32, h: u32, rgba: [u8]) -> Vec<u8>", "Pure-Blood stored-DEFLATE PNG encoder used by agent PBO screenshots."),

    // Tier 0: sim
    s("sim", 0, "struct", "MachineWorld", "pub struct MachineWorld", "Cache-friendly Structure-of-Arrays (SoA) factory network designed for 10,000+ nodes per tick."),
    s("sim", 0, "enum", "MachineKind", "@derive(Copy, Eq) pub enum MachineKind { Extractor, Conduit, Smelter, Battery }", "Built-in node roles for the Siphon-style SoA factory kernel.", {
      attrs: ["@derive(Copy, Eq)"],
      variants: ["Extractor", "Conduit", "Smelter", "Battery"].map((name) => ({ name })),
    }),
    s("sim", 0, "fn", "recipe_search", "pub fn recipe_search(idx: RecipeIndex, query: str) -> Vec<u32>", "Sub-millisecond trigram-indexed recipe lookup stored directly in BIN_TABLES."),
    s("sim", 0, "fn", "value_noise_2d", "pub fn value_noise_2d(seed: u64, x: f32, z: f32) -> f32", "Deterministic integer-hashed 2D value noise for chunk heightmaps."),

    // Tier 2: gpu, ui, agent
    s("gpu", 2, "struct", "GpuPipeline", "pub struct GpuPipeline", "Manages GL program caching (GL_ARB_get_program_binary), 1.7.10 depth RBO blits, 6-mip Kawase bloom, and UBO rings."),
    s("ui", 2, "struct", "UiContext", "pub struct UiContext", "Batches 32-byte UiInstance quads into one draw call and serializes the semantic UI tree JSON."),
    s("ui", 2, "fn", "encode_tree_json", "pub fn encode_tree_json(ctx: UiContext) -> str", "Serializes every active widget drawn this frame into JSON for GET /tree."),
    s("agent", 2, "struct", "AgentServer", "pub struct AgentServer", "Loopback HTTP/1.1 control server authenticated with a 256-bit CSPRNG Bearer token and zero-Origin firewall."),
    s("agent", 2, "fn", "record_mod_trap", "pub fn record_mod_trap(mut srv: AgentServer, slot: u32, frame_idx: u64, mod_id: str, trap_msg: str) -> bool", "Records a caught trap and returns true when the 3-in-60-frame quarantine firewall trips."),
  ];
}

async function main() {
  const allItems: ApiItem[] = [];
  const seeded = makeSeeded();
  const pkgStats: {
    pkg: string;
    dir: string;
    tier: number;
    summary: string;
    count: number;
    origin: "source" | "seeded";
  }[] = [];

  for (const meta of PACKAGES) {
    const dirPath = join(MARROW_DIR, meta.dir);
    const parsedForPkg: ApiItem[] = [];
    try {
      const glob = new Bun.Glob("**/*.blood");
      for await (const file of glob.scan({ cwd: dirPath })) {
        if (file === "package.blood" || file === "marrow.blood") continue;
        const abs = join(dirPath, file);
        const rel = relative(REPO_DIR, abs).replace(/\\/g, "/");
        const src = await Bun.file(abs).text();
        const { items } = parseBloodFile(src, rel, meta);
        parsedForPkg.push(...items);
      }
    } catch {
      // Directory missing -> fall through to seeded
    }

    if (parsedForPkg.length > 0) {
      allItems.push(...parsedForPkg);
      pkgStats.push({
        pkg: meta.pkg,
        dir: `marrow/${meta.dir}`,
        tier: meta.tier,
        summary: meta.summary,
        count: parsedForPkg.length,
        origin: "source",
      });
    } else {
      const fallback = seeded.filter((it) => it.pkg === meta.pkg);
      allItems.push(...fallback);
      pkgStats.push({
        pkg: meta.pkg,
        dir: `marrow/${meta.dir}`,
        tier: meta.tier,
        summary: meta.summary,
        count: fallback.length,
        origin: "seeded",
      });
    }
  }

  // Sort within each package: services first, then structs, enums, functions, constants
  const kindRank: Record<ApiKind, number> = { service: 0, struct: 1, enum: 2, fn: 3, const: 4 };
  allItems.sort((a, b) => {
    if (a.pkg !== b.pkg) return 0;
    const kr = kindRank[a.kind] - kindRank[b.kind];
    if (kr !== 0) return kr;
    if (a.pkg === "marrow") {
      const order = ["Host", "Ui", "Gpu", "Sim", "SimHost"];
      const ia = order.indexOf(a.name);
      const ib = order.indexOf(b.name);
      if (ia !== -1 || ib !== -1) return (ia === -1 ? 99 : ia) - (ib === -1 ? 99 : ib);
    }
    return a.name.localeCompare(b.name);
  });

  // Deduplicate IDs if a package exports same-named helpers in multiple files
  const seenIds = new Map<string, number>();
  for (const item of allItems) {
    const n = seenIds.get(item.id) ?? 0;
    if (n > 0) item.id = `${item.id}:${item.line}`;
    seenIds.set(item.id, n + 1);
  }

  // Scan optional hardware benchmark receipts and emit a compact summary
  const receiptIndex: { file: string; type: string; generatedAt: string }[] = [];
  const byFile = new Map<string, Record<string, any>>();
  const receiptsDir = join(REPO_DIR, "tests", "bench", "receipts");
  try {
    const glob = new Bun.Glob("*.json");
    for await (const file of glob.scan({ cwd: receiptsDir })) {
      const raw = await Bun.file(join(receiptsDir, file)).text();
      const parsed = JSON.parse(raw);
      byFile.set(file, parsed);
      receiptIndex.push({
        file,
        type: String(parsed?.receipt_type ?? "unknown"),
        generatedAt: String(parsed?.generated_at ?? ""),
      });
    }
    receiptIndex.sort((a, b) => a.file.localeCompare(b.file));
  } catch {
    // No receipts directory yet
  }

  const m200 = byFile.get("marrow_200mod.json");
  const bs = byFile.get("bundle_sizes.json");
  const j10k = byFile.get("java_blockentity_10k.json");
  const receiptSummary = {
    count: receiptIndex.length,
    files: receiptIndex,
    marrow200: m200?.synthetic_pack_200
      ? {
          status: String(m200.synthetic_pack_200.status ?? "pending_fuse"),
          modCount: Number(m200.synthetic_pack_200.mod_count ?? 200),
          warmBootUs: typeof m200.synthetic_pack_200.warm_boot_us === "number" ? m200.synthetic_pack_200.warm_boot_us : null,
          coldBootUs: typeof m200.synthetic_pack_200.cold_boot_us === "number" ? m200.synthetic_pack_200.cold_boot_us : null,
          clotMmapUs: typeof m200.synthetic_pack_200.clot_mmap_us === "number" ? m200.synthetic_pack_200.clot_mmap_us : null,
          clotBytes: typeof m200.synthetic_pack_200.clot_bytes === "number" ? m200.synthetic_pack_200.clot_bytes : null,
          dispatch200Ns: typeof m200.synthetic_pack_200.dispatch_200_mods_ns === "number" ? m200.synthetic_pack_200.dispatch_200_mods_ns : null,
        }
      : null,
    loaders: bs?.loaders
      ? {
          fabricBytes: Number(bs.loaders.fabric_0_19_3?.runtime_libraries_bytes ?? 0),
          cleanroomBytes: Number(bs.loaders.cleanroom_0_6_11_alpha?.core_jar_bytes ?? 0),
          neoforgeBytes: Number(bs.loaders.neoforge_21_1_250?.runtime_plus_universal_bytes ?? 0),
        }
      : null,
    java10k: typeof j10k?.avg_us_per_tick === "number"
      ? {
          avgUs: j10k.avg_us_per_tick,
          p95Us: Number(j10k.p95_us ?? 0),
          directRefAvgUs: Number(j10k.modes?.direct_ref_oop?.avg_us_per_tick ?? 0),
        }
      : null,
    siphon10k: m200?.siphon_10k_soa
      ? {
          status: String(m200.siphon_10k_soa.status ?? "pending_fuse"),
          avgUs: typeof m200.siphon_10k_soa.avg_us_per_tick === "number" ? m200.siphon_10k_soa.avg_us_per_tick : null,
        }
      : null,
  };

  const generatedAt = new Date().toISOString();
  const apiOut = `// Auto-generated by site/scripts/gen_docs.ts on ${generatedAt}
// Do not edit by hand; run \`bun run gen:docs\`.

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

export interface PkgStat {
  pkg: string;
  dir: string;
  tier: number;
  summary: string;
  count: number;
  origin: "source" | "seeded";
}

export const API_GENERATED_AT = ${JSON.stringify(generatedAt)};
export const API_PACKAGES: PkgStat[] = ${JSON.stringify(pkgStats, null, 2)};
export const API_ITEMS: ApiItem[] = ${JSON.stringify(allItems)};
`;

  const receiptsOut = `// Auto-generated compact summary by site/scripts/gen_docs.ts on ${generatedAt}
export const RECEIPT_SUMMARY = ${JSON.stringify(receiptSummary, null, 2)} as const;
`;

  await Bun.write(join(OUT_DIR, "apiDocs.ts"), apiOut);
  await Bun.write(join(OUT_DIR, "receipts.ts"), receiptsOut);

  const srcCount = allItems.filter((i) => i.origin === "source").length;
  const seedCount = allItems.filter((i) => i.origin === "seeded").length;
  console.log(`[gen:docs] wrote ${allItems.length} API items (${srcCount} source, ${seedCount} seeded) and ${receiptIndex.length} benchmark receipts.`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
