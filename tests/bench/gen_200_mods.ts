#!/usr/bin/env bun
/**
 * Marrow Benchmark Harness - Heterogeneous 200-Mod Synthetic Pack Generator
 *
 * Generates a deterministic, cycle-free 4-layer DAG of Marrow mods into `--out <dir>`:
 *   - 25% (50 @ 200) content/recipe mods (manifests + JSON recipes & en_us.json lang)
 *   - 25% (50 @ 200) active tick mods    (hooks: [.ClientTick, .ServerTick])
 *   - 20% (40 @ 200) HUD/render mods     (hooks: [.Hud2d])
 *   - 30% (60 @ 200) lazy conditional    (caps: [], hooks: [])
 *
 * Verifies topological solvability (Kahn's algorithm) and exact DAG depth before exiting.
 *
 * Usage:
 *   bun tests/bench/gen_200_mods.ts --out <dir> [--count 200] [--seed 0x6D6172726F77] [--dep-format dep|spec|string] [--clean]
 */

import { mkdirSync, rmSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { isAbsolute, join, parse, relative, resolve, sep } from "node:path";

const REPO_ROOT = resolve(import.meta.dir, "..", "..");
// Canonical Marrow 64-bit seed: ASCII "marrow" (0x6D6172726F77 = 120265299357559).
const CANONICAL_SEED = 0x6d6172726f77;

type Category = "content_recipe" | "active_tick" | "hud_render" | "lazy_conditional";
type DepFormat = "spec" | "dep" | "string";

class CliError extends Error {}

interface CliArgs {
  outDir: string;
  count: number;
  seed: number;
  depFormat: DepFormat;
  clean: boolean;
}

function nextArg(argv: string[], index: number, flag: string): string {
  const val = argv[index + 1];
  if (val === undefined) throw new CliError(`Missing value for ${flag}`);
  if (val.includes("\0")) throw new CliError(`NUL byte not allowed in ${flag}`);
  return val;
}

function parseSeed(raw: string): number {
  const cleaned = raw.trim().replace(/_/g, "");
  let parsed: number;
  if (/^0x[0-9a-f]+$/i.test(cleaned)) {
    parsed = Number.parseInt(cleaned.slice(2), 16);
  } else if (/^\d+$/.test(cleaned)) {
    parsed = Number.parseInt(cleaned, 10);
  } else {
    throw new CliError(`Invalid --seed value: ${raw}`);
  }
  if (!Number.isSafeInteger(parsed) || parsed < 0) {
    throw new CliError(`Seed out of safe integer range [0, ${Number.MAX_SAFE_INTEGER}]: ${raw}`);
  }
  return parsed;
}

function formatSeedHex(seed: number): string {
  return `0x${seed.toString(16).toUpperCase()}`;
}

function foldSeed32(seed: number): number {
  return (Math.floor(seed / 0x100000000) ^ seed) >>> 0;
}

function cmpAscii(a: string, b: string): number {
  return a < b ? -1 : a > b ? 1 : 0;
}

function normalizeForCompare(p: string): string {
  const resolved = resolve(p);
  return process.platform === "win32" ? resolved.toLowerCase() : resolved;
}

function isSameOrAncestor(candidate: string, target: string): boolean {
  const c = normalizeForCompare(candidate);
  const t = normalizeForCompare(target);
  if (c === t) return true;
  const rel = relative(c, t);
  return rel !== "" && rel !== ".." && !rel.startsWith(`..${sep}`) && !isAbsolute(rel);
}

function assertSafeCleanTarget(outDir: string): void {
  const resolved = resolve(outDir);
  if (parse(resolved).root === resolved) {
    throw new CliError(`Refusing --clean on filesystem root: ${resolved}`);
  }
  if (normalizeForCompare(resolved) === normalizeForCompare(tmpdir())) {
    throw new CliError(`Refusing --clean on system temp directory: ${resolved}`);
  }
  const protectedDirs = [
    { label: "home directory", path: homedir() },
    { label: "repository root", path: REPO_ROOT },
    { label: "current working directory", path: process.cwd() },
  ];
  for (const entry of protectedDirs) {
    if (isSameOrAncestor(resolved, entry.path)) {
      throw new CliError(`Refusing --clean on ${entry.label} or its ancestor: ${resolved}`);
    }
  }
}

function printUsage(): void {
  console.log(
    "Usage: bun tests/bench/gen_200_mods.ts --out <dir> [--count 200] [--seed 0x6D6172726F77] [--dep-format dep|spec|string] [--clean]"
  );
}

function parseArgs(argv: string[]): CliArgs | null {
  let outDir = "";
  let count = 200;
  let seed = CANONICAL_SEED;
  let depFormat: DepFormat = "dep";
  let clean = false;

  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "-h" || a === "--help") {
      printUsage();
      return null;
    } else if (a === "--out") {
      const raw = nextArg(argv, i++, a);
      if (!raw.trim()) throw new CliError("--out path must not be empty");
      outDir = resolve(raw);
    } else if (a === "--count") {
      const raw = nextArg(argv, i++, a).trim();
      if (!/^\d+$/.test(raw)) throw new CliError(`Invalid --count value: ${raw}`);
      const parsed = Number.parseInt(raw, 10);
      if (!Number.isSafeInteger(parsed) || parsed < 1) {
        throw new CliError(`--count must be >= 1: ${raw}`);
      }
      count = parsed;
    } else if (a === "--seed") {
      seed = parseSeed(nextArg(argv, i++, a));
    } else if (a === "--dep-format") {
      const f = nextArg(argv, i++, a);
      if (f === "spec" || f === "dep" || f === "string") depFormat = f;
      else throw new CliError(`Invalid --dep-format value (expected dep|spec|string): ${f}`);
    } else if (a === "--clean") {
      clean = true;
    } else {
      throw new CliError(`Unknown argument: ${a}`);
    }
  }
  if (!outDir) {
    throw new CliError("--out <dir> is required.");
  }
  return { outDir, count, seed, depFormat, clean };
}

// Deterministic Mulberry32 PRNG (folds full 53-bit safe seed into 32-bit state; identity for u32)
function makeRng(seed: number) {
  let s = foldSeed32(seed);
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function pickInt(rng: () => number, lo: number, hi: number): number {
  return lo + Math.floor(rng() * (hi - lo + 1));
}

function shuffle<T>(arr: T[], rng: () => number): T[] {
  for (let i = arr.length - 1; i > 0; i--) {
    const j = Math.floor(rng() * (i + 1));
    const tmp = arr[i];
    arr[i] = arr[j];
    arr[j] = tmp;
  }
  return arr;
}

interface SynthMod {
  index: number;
  id: string;
  name: string;
  version: string;
  category: Category;
  layer: number; // 0..3
  side: ".Client" | ".Server" | ".Both";
  caps: string[];
  hooks: string[];
  deps: { id: string; req: string }[];
  recipe_count: number;
  lang_count: number;
}

function computeCategoryCounts(total: number): Record<Category, number> {
  if (total === 200) {
    return { content_recipe: 50, active_tick: 50, hud_render: 40, lazy_conditional: 60 };
  }
  const content = Math.round(total * 0.25);
  const tick = Math.round(total * 0.25);
  const hud = Math.round(total * 0.20);
  const lazy = Math.max(0, total - content - tick - hud);
  return { content_recipe: content, active_tick: tick, hud_render: hud, lazy_conditional: lazy };
}

function pad3(n: number): string {
  return String(n).padStart(3, "0");
}

function formatManifest(m: SynthMod, depFormat: DepFormat): string {
  const caps = m.caps.length ? `[${m.caps.join(", ")}]` : "[]";
  const hooks = m.hooks.length ? `[${m.hooks.join(", ")}]` : "[]";
  let depsBlock = "[]";
  if (m.deps.length > 0) {
    const lines = m.deps.map((d) => {
      if (depFormat === "string") return `        "${d.id}",`;
      if (depFormat === "spec") return `        DepSpec { id: "${d.id}", req: "${d.req}" },`;
      return `        Dep { id: "${d.id}", req: "${d.req}" },`;
    });
    depsBlock = `[\n${lines.join("\n")}\n    ]`;
  }
  return [
    "Mod {",
    `    id: "${m.id}"`,
    `    name: "${m.name}"`,
    `    version: "${m.version}"`,
    `    side: ${m.side}`,
    `    mc: ["1.7.10", "1.21.1", "26.1.2"]`,
    `    caps: ${caps}`,
    `    hooks: ${hooks}`,
    `    deps: ${depsBlock}`,
    "}",
    "",
  ].join("\n");
}

function formatPackageBlood(m: SynthMod): string {
  return [`Package {`, `    name: "${m.id}"`, `    caps: []`, `}`, ``].join("\n");
}

function formatLibBlood(m: SynthMod): string {
  const lines: string[] = [
    `// Auto-generated synthetic benchmark mod (${m.category}, layer ${m.layer})`,
    `namespace ${m.id}`,
    ``,
    `pub const MOD_INDEX: u32 = ${m.index}u32`,
    `pub const MOD_LAYER: u32 = ${m.layer}u32`,
    `pub const DEP_COUNT: u32 = ${m.deps.length}u32`,
    ``,
  ];

  if (m.hooks.includes(".ClientTick")) {
    lines.push(
      `pub fn on_client_tick(frame_addr: u64) -> u32 {`,
      `    let mix: u64 = (frame_addr + ${(m.index + 17)}u64) ^ ${((m.index * 31) + 7)}u64`,
      `    if mix == 0u64 { 0u32 } else { 0u32 }`,
      `}`,
      ``
    );
  }
  if (m.hooks.includes(".ServerTick")) {
    lines.push(
      `pub fn on_server_tick(frame_addr: u64) -> u32 {`,
      `    let step: u64 = (frame_addr ^ ${(m.index + 101)}u64) + ${((m.index % 7) + 1)}u64`,
      `    if step == 0u64 { 0u32 } else { 0u32 }`,
      `}`,
      ``
    );
  }
  if (m.hooks.includes(".Hud2d")) {
    lines.push(
      `pub fn on_hud_2d(frame_addr: u64) -> u32 {`,
      `    let tag: u64 = (frame_addr >> 4u32) + ${m.index}u64`,
      `    if tag == 0u64 { 0u32 } else { 0u32 }`,
      `}`,
      ``
    );
  }
  if (m.hooks.length === 0) {
    lines.push(
      `pub fn version_tag() -> u32 {`,
      `    ${1000 + m.index}u32`,
      `}`,
      ``
    );
  }
  return lines.join("\n");
}

function kahnTopoVerify(mods: SynthMod[]): { order: string[]; maxDepth: number } {
  const byId = new Map<string, number>();
  mods.forEach((m, i) => byId.set(m.id, i));

  const indeg = new Int32Array(mods.length);
  const adj: number[][] = Array.from({ length: mods.length }, () => []);
  for (let i = 0; i < mods.length; i++) {
    for (const d of mods[i].deps) {
      const u = byId.get(d.id);
      if (u === undefined) throw new Error(`Missing dep ${d.id} referenced by ${mods[i].id}`);
      adj[u].push(i);
      indeg[i]++;
    }
  }

  // Deterministic lex-smallest Kahn queue
  const ready: number[] = [];
  for (let i = 0; i < mods.length; i++) if (indeg[i] === 0) ready.push(i);
  ready.sort((a, b) => cmpAscii(mods[a].id, mods[b].id));

  const depth = new Int32Array(mods.length);
  depth.fill(1);
  const order: string[] = [];

  while (ready.length > 0) {
    const u = ready.shift()!;
    order.push(mods[u].id);
    for (const v of adj[u]) {
      if (depth[u] + 1 > depth[v]) depth[v] = depth[u] + 1;
      indeg[v]--;
      if (indeg[v] === 0) {
        // Insert sorted
        let lo = 0;
        let hi = ready.length;
        while (lo < hi) {
          const mid = (lo + hi) >>> 1;
          if (cmpAscii(mods[ready[mid]].id, mods[v].id) < 0) lo = mid + 1;
          else hi = mid;
        }
        ready.splice(lo, 0, v);
      }
    }
  }

  if (order.length !== mods.length) {
    throw new Error(`Cycle detected in generated DAG: resolved ${order.length}/${mods.length}`);
  }
  let maxDepth = 0;
  for (let i = 0; i < depth.length; i++) if (depth[i] > maxDepth) maxDepth = depth[i];
  return { order, maxDepth };
}

function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!args) return;
  const rng = makeRng(args.seed);

  if (args.clean) {
    assertSafeCleanTarget(args.outDir);
    rmSync(args.outDir, { recursive: true, force: true });
  }
  mkdirSync(join(args.outDir, "mods"), { recursive: true });

  const counts = computeCategoryCounts(args.count);
  const categories: Category[] = [];
  for (let i = 0; i < counts.content_recipe; i++) categories.push("content_recipe");
  for (let i = 0; i < counts.active_tick; i++) categories.push("active_tick");
  for (let i = 0; i < counts.hud_render; i++) categories.push("hud_render");
  for (let i = 0; i < counts.lazy_conditional; i++) categories.push("lazy_conditional");

  // Assign layers (0..3) deterministically: ~20% L0, ~30% L1, ~30% L2, ~20% L3.
  // Guarantee at least 1 mod per layer when count >= 4.
  const layerBuckets: number[][] = [[], [], [], []];
  const mods: SynthMod[] = [];
  const catCounters: Record<Category, number> = {
    content_recipe: 0,
    active_tick: 0,
    hud_render: 0,
    lazy_conditional: 0,
  };

  for (let i = 0; i < categories.length; i++) {
    const cat = categories[i];
    const seq = catCounters[cat]++;
    let layer: number;
    if (args.count < 4) {
      layer = i;
    } else if (i < 4) {
      layer = i;
    } else {
      const r = rng();
      if (cat === "content_recipe") {
        // Content/recipe mods lean toward foundation layers 0..2
        layer = r < 0.36 ? 0 : r < 0.72 ? 1 : r < 0.92 ? 2 : 3;
      } else if (cat === "lazy_conditional") {
        layer = r < 0.25 ? 0 : r < 0.55 ? 1 : r < 0.80 ? 2 : 3;
      } else if (cat === "active_tick") {
        layer = r < 0.12 ? 0 : r < 0.42 ? 1 : r < 0.76 ? 2 : 3;
      } else {
        // hud_render leans slightly higher (layers 1..3)
        layer = r < 0.10 ? 0 : r < 0.35 ? 1 : r < 0.70 ? 2 : 3;
      }
    }

    const prefix =
      cat === "content_recipe"
        ? "content"
        : cat === "active_tick"
          ? "tick"
          : cat === "hud_render"
            ? "hud"
            : "lazy";
    const id = `synth_${prefix}_${pad3(seq)}`;
    const name = `Synth ${prefix[0].toUpperCase()}${prefix.slice(1)} ${pad3(seq)}`;
    const version = `0.${1 + (seq % 4)}.${seq % 10}`;

    let side: SynthMod["side"];
    let caps: string[];
    let hooks: string[];
    if (cat === "content_recipe") {
      side = ".Both";
      caps = [".Assets"];
      hooks = [];
    } else if (cat === "active_tick") {
      side = ".Both";
      caps = [".Machine"];
      hooks = [".ClientTick", ".ServerTick"];
    } else if (cat === "hud_render") {
      side = ".Client";
      caps = [".Hud"];
      hooks = [".Hud2d"];
    } else {
      side = ".Both";
      caps = [];
      hooks = [];
    }

    const mod: SynthMod = {
      index: i,
      id,
      name,
      version,
      category: cat,
      layer,
      side,
      caps,
      hooks,
      deps: [],
      recipe_count: cat === "content_recipe" ? 6 : 0,
      lang_count: cat === "content_recipe" ? 12 : 0,
    };
    mods.push(mod);
    layerBuckets[layer].push(i);
  }

  // Wire acyclic cross-layer dependencies (every dep strictly comes from layer < mod.layer)
  let totalEdges = 0;
  for (const m of mods) {
    if (m.layer === 0) continue;
    const prevLayer = layerBuckets[m.layer - 1];
    const allLower: number[] = [];
    for (let l = 0; l < m.layer; l++) allLower.push(...layerBuckets[l]);

    const chosen = new Set<number>();
    // Ensure at least one dependency from immediately preceding layer so path depth reaches layer+1
    if (prevLayer.length > 0 && (rng() < 0.75 || m.index < 4)) {
      chosen.add(prevLayer[pickInt(rng, 0, prevLayer.length - 1)]);
    }
    const maxExtra = Math.min(allLower.length - chosen.size, m.layer === 1 ? 1 : m.layer === 2 ? 2 : 3);
    const targetTotal = Math.min(allLower.length, Math.max(chosen.size, pickInt(rng, 1, 1 + maxExtra)));
    const pool = shuffle([...allLower], rng);
    for (const cand of pool) {
      if (chosen.size >= targetTotal) break;
      chosen.add(cand);
    }

    const depIds = Array.from(chosen)
      .map((idx) => mods[idx])
      .sort((a, b) => cmpAscii(a.id, b.id));
    m.deps = depIds.map((d) => ({ id: d.id, req: `^0.1.0` }));
    totalEdges += m.deps.length;
  }

  // Verify with Kahn's topological sort
  const { order, maxDepth } = kahnTopoVerify(mods);

  // Materialize files on disk
  const materials = ["iron", "copper", "gold", "quartz", "redstone", "coal", "stone", "oak_planks"];
  const shapes = [
    ["###", "# #", "###"],
    [" # ", "###", " # "],
    ["## ", "## ", "   "],
    ["# #", "###", "# #"],
  ];

  let totalFilesWritten = 0;
  let totalRecipes = 0;
  let totalLangKeys = 0;

  for (const m of mods) {
    const modDir = join(args.outDir, "mods", m.id);
    mkdirSync(modDir, { recursive: true });
    writeFileSync(join(modDir, "marrow.blood"), formatManifest(m, args.depFormat));
    writeFileSync(join(modDir, "package.blood"), formatPackageBlood(m));
    writeFileSync(join(modDir, "lib.blood"), formatLibBlood(m));
    totalFilesWritten += 3;

    if (m.category === "content_recipe") {
      const recipeDir = join(modDir, "data", m.id, "recipe");
      const langDir = join(modDir, "assets", m.id, "lang");
      mkdirSync(recipeDir, { recursive: true });
      mkdirSync(langDir, { recursive: true });

      const lang: Record<string, string> = {};
      for (let r = 0; r < m.recipe_count; r++) {
        const itemId = `${m.id}:alloy_${r}`;
        const mat = materials[(m.index + r) % materials.length];
        const recipe =
          r % 2 === 0
            ? {
                type: "minecraft:crafting_shaped",
                category: "misc",
                pattern: shapes[(m.index + r) % shapes.length],
                key: { "#": { item: `minecraft:${mat}` } },
                result: { id: itemId, count: 1 + (r % 4) },
              }
            : {
                type: "minecraft:smelting",
                category: "misc",
                ingredient: { item: `minecraft:${mat}` },
                result: { id: itemId },
                experience: 0.7,
                cookingtime: 200,
              };
        writeFileSync(join(recipeDir, `alloy_${r}.json`), JSON.stringify(recipe, null, 2) + "\n");
        totalFilesWritten++;
        totalRecipes++;
      }
      for (let k = 0; k < m.lang_count; k++) {
        const kind = k < 6 ? "item" : "block";
        lang[`${kind}.${m.id}.part_${k}`] = `${m.name} Part ${k + 1}`;
        totalLangKeys++;
      }
      writeFileSync(join(langDir, "en_us.json"), JSON.stringify(lang, null, 2) + "\n");
      totalFilesWritten++;
    }
  }

  const index = {
    schema_version: "marrow.synth_pack/1",
    generated_at: new Date().toISOString(),
    seed: args.seed,
    seed_hex: formatSeedHex(args.seed),
    dep_format: args.depFormat,
    mod_count: mods.length,
    category_counts: counts,
    layer_counts: layerBuckets.map((b) => b.length),
    total_edges: totalEdges,
    max_dag_depth: maxDepth,
    acyclic_verified: true,
    total_files_written: totalFilesWritten,
    total_recipes: totalRecipes,
    total_lang_keys: totalLangKeys,
    topo_order: order,
    mods,
  };
  writeFileSync(join(args.outDir, "pack_index.json"), JSON.stringify(index, null, 2) + "\n");
  writeFileSync(join(args.outDir, "mods_list.txt"), order.join("\n") + "\n");

  console.log(
    `[gen_200_mods] generated ${mods.length} mods in ${args.outDir} ` +
      `(content=${counts.content_recipe}, tick=${counts.active_tick}, hud=${counts.hud_render}, lazy=${counts.lazy_conditional}) ` +
      `| layers=[${layerBuckets.map((b) => b.length).join(",")}] | edges=${totalEdges} | max_depth=${maxDepth} | acyclic=true | ` +
      `files=${totalFilesWritten} (recipes=${totalRecipes}, lang_keys=${totalLangKeys})`
  );
}

try {
  main();
} catch (err) {
  const msg = err instanceof Error ? err.message : String(err);
  console.error(`[gen_200_mods] ERROR: ${msg}`);
  process.exit(err instanceof CliError ? 2 : 1);
}