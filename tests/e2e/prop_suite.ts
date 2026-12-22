#!/usr/bin/env bun
/**
 * Deterministic seeded property-based test runner for Marrow.
 *
 * 1. Copies `packages/core/{wire,pack,semver,zip,manifest,math,image,text}` and `packages/game/{noise,graph,resource}` `.blood` files into an
 *    isolated temp workspace under `Temp\opencode\e2e-prop-<seed>-<pid>`, injects
 *    the requested `--seed` and `--cases` into `prop_test.blood`, and executes
 *    `blood --db <temp>/db test e2e_prop` (zero edits to root `workspace.blood`).
 * 2. Audits the strict package DAG (`Tier(dep) < Tier(pkg)`) across every
 *    `package.blood` under `packages/`, `kits/`, `mods/`, `examples/`, and `cli` and verifies Tier-5 mods declare `caps: []`.
 * 3. When `marrow.exe` (or `marrow`) is compiled, exercises randomized
 *    `marrow fuse` + `marrow inspect --json` cases: byte-identical `.clot`
 *    determinism, single-bit-flip corruption rejection, cycle rejection, and
 *    host-capability denial (`.Fs`, `.NetRaw`, `.Process`) unless
 *    `--allow-host-caps` is passed. Reports `status: "pending_cli"` when
 *    `marrow` is not yet built (fails loudly with `--require-cli`).
 */

import { createHash } from "node:crypto";
import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";

export type CheckStatus = "pass" | "fail" | "pending_cli" | "skipped";

export interface PropCheckResult {
  name: string;
  status: CheckStatus;
  cases: number;
  elapsedMs: number;
  detail: string;
}

export interface PropSuiteReport {
  seed: number;
  cases: number;
  ok: boolean;
  marrowExe: string | null;
  checks: PropCheckResult[];
}

export interface PropSuiteOptions {
  seed: number;
  cases: number;
  requireCli: boolean;
  marrowExe?: string | null;
  keepTemp: boolean;
}

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
const TEMP_BASE = join(
  process.env.TEMP || process.env.TMP || process.env.TMPDIR || tmpdir(),
  "opencode"
);

// Canonical Marrow 64-bit seed: ASCII "marrow" (0x6D6172726F77 = 120265299357559).
const CANONICAL_SEED = 0x6d6172726f77;

function normalizeSeed(raw: number): number {
  if (!Number.isFinite(raw) || raw < 0) return CANONICAL_SEED;
  return Math.floor(raw);
}

function foldSeed32(seed: number): number {
  const s = normalizeSeed(seed);
  return (Math.floor(s / 0x100000000) ^ s) >>> 0;
}

function formatSeedHex(seed: number): string {
  return "0x" + normalizeSeed(seed).toString(16).toUpperCase();
}

const PROP_CORE_PKGS: readonly { name: string; rel: string }[] = [
  { name: "wire", rel: "packages/core/wire" },
  { name: "pack", rel: "packages/core/pack" },
  { name: "semver", rel: "packages/core/semver" },
  { name: "zip", rel: "packages/core/zip" },
  { name: "manifest", rel: "packages/core/manifest" },
  { name: "math", rel: "packages/core/math" },
  { name: "image", rel: "packages/core/image" },
  { name: "text", rel: "packages/core/text" },
  { name: "noise", rel: "packages/game/noise" },
  { name: "graph", rel: "packages/game/graph" },
  { name: "resource", rel: "packages/game/resource" },
];

const PACKAGE_TIERS: Record<string, number> = {
  // Tier 0: universal zero-dep bedrock
  prim: 0,
  // Tier 1: core codecs, FFI shim, domain algebra, GL dispatch service
  wire: 1, pack: 1, math: 1, image: 1, sys: 1, resource: 1, graph: 1, thermo: 1,
  nbt: 1, text: 1, cmd: 1, semver: 1, audio: 1, font: 1, zip: 1, input: 1,
  expr: 1, theme: 1, http: 1, bcfg: 1, gl_api: 1,
  // Tier 2: depends on Tier <= 1
  manifest: 2, save: 2, craft: 2, layout: 2, mesh: 2, content: 2, combat: 2,
  ai: 2, net: 2, noise: 2, anim: 2, schematic: 2, particle: 2, diag: 2,
  portal: 2, chunk: 2, video: 2, launcher: 2,
  mappings: 2, abi_vtable: 2, patch: 2, glsl: 2, component: 2, datapack: 2,
  // Tier 3: depends on Tier <= 2
  marrow: 3, storage: 3, progress: 3, worldgen: 3, bot: 3, importer: 3, gpu: 3,
  world_mirror: 3, world_pool: 3,
  // Tier 4: depends on Tier <= 3
  ui: 4,
  // Tier 5: depends on Tier <= 4
  agent: 5, kit_studio: 5, kit_vanilla: 5, cli: 5,
  // Tier 7: native runtime (Tier 6 mods/examples are derived directly from workspace.blood)
  runtime: 7,
};

function makeRng(seed: number): () => number {
  let s = foldSeed32(seed);
  return () => {
    s = (s + 0x6d2b79f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), 1 | s);
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function randInt(rng: () => number, lo: number, hiExcl: number): number {
  return lo + Math.floor(rng() * Math.max(1, hiExcl - lo));
}

function sha256Hex(buf: Uint8Array): string {
  return createHash("sha256").update(buf).digest("hex");
}

function findBloodToolchain(): { exe: string; stdStore: string } {
  const isWin = process.platform === "win32";
  const exe =
    process.env.MARROW_BLOOD ||
    (isWin
      ? join(REPO_ROOT, ".toolchain", "blood-win", "bin", "blood.exe")
      : join(REPO_ROOT, ".toolchain", "blood", "blood"));
  const stdStore =
    process.env.BLOOD_STD_STORE ||
    (isWin
      ? join(REPO_ROOT, ".toolchain", "blood-win", "share", "blood", "std-store")
      : join(REPO_ROOT, ".toolchain", "blood", "share", "blood", "std-store"));
  if (!existsSync(exe)) {
    throw new Error(`blood compiler not found at ${exe}`);
  }
  return { exe, stdStore };
}

export function findMarrowExe(explicit?: string | null): string | null {
  const name = process.platform === "win32" ? "marrow.exe" : "marrow";
  const candidates = [
    explicit ?? "",
    join(REPO_ROOT, "dist", name),
    join(REPO_ROOT, "cli", "build", name),
    join(REPO_ROOT, "cli", name),
    join(REPO_ROOT, "build", name),
    join(REPO_ROOT, "target", "release", name),
  ].filter(Boolean);
  for (const c of candidates) {
    if (existsSync(c)) return resolve(c);
  }
  return null;
}

function copyBloodDir(src: string, dst: string): void {
  mkdirSync(dst, { recursive: true });
  for (const ent of readdirSync(src, { withFileTypes: true })) {
    if (ent.name === "build" || ent.name === "target" || ent.name.startsWith(".")) continue;
    const sp = join(src, ent.name);
    const dp = join(dst, ent.name);
    if (ent.isDirectory()) {
      copyBloodDir(sp, dp);
    } else if (ent.isFile() && ent.name.endsWith(".blood")) {
      copyFileSync(sp, dp);
    }
  }
}

function runCmd(
  cmd: string[],
  opts?: { cwd?: string; env?: Record<string, string | undefined>; timeoutMs?: number }
): { code: number; stdout: string; stderr: string } {
  const proc = Bun.spawnSync(cmd, {
    cwd: opts?.cwd,
    env: {
      ...process.env,
      ...opts?.env,
      ALSOFT_DRIVERS: opts?.env?.ALSOFT_DRIVERS || "null",
    },
    stdout: "pipe",
    stderr: "pipe",
    timeout: opts?.timeoutMs ?? 120_000,
  });
  return {
    code: proc.exitCode ?? (proc.signalCode ? 128 : 1),
    stdout: new TextDecoder().decode(proc.stdout),
    stderr: new TextDecoder().decode(proc.stderr),
  };
}

function scaleCases(total: number): {
  wire: number;
  pack: number;
  manifest: number;
  math: number;
  image: number;
  textNoise: number;
  graph: number;
  sum: number;
} {
  const base = { wire: 60, pack: 60, manifest: 50, math: 40, image: 25, textNoise: 25, graph: 25 };
  const baseSum = 285;
  const target = Math.max(12, total);
  const f = target / baseSum;
  const wire = Math.max(2, Math.round(base.wire * f));
  const pack = Math.max(2, Math.round(base.pack * f));
  const manifest = Math.max(2, Math.round(base.manifest * f));
  const math = Math.max(2, Math.round(base.math * f));
  const image = Math.max(2, Math.round(base.image * f));
  const textNoise = Math.max(2, Math.round(base.textNoise * f));
  const graph = Math.max(2, Math.round(base.graph * f));
  return { wire, pack, manifest, math, image, textNoise, graph, sum: wire + pack + manifest + math + image + textNoise + graph };
}

function runBloodPropTests(workDir: string, seed: number, cases: number): PropCheckResult {
  const t0 = performance.now();
  const { exe, stdStore } = findBloodToolchain();
  const counts = scaleCases(cases);

  for (const pkg of PROP_CORE_PKGS) {
    copyBloodDir(join(REPO_ROOT, pkg.rel), join(workDir, pkg.rel));
  }

  const members = [...PROP_CORE_PKGS.map((p) => `"${p.rel}"`), `"e2e_prop"`];
  writeFileSync(
    join(workDir, "workspace.blood"),
    `Workspace {\n    members: [\n        ${members.join(",\n        ")}\n    ]\n}\n`,
    "utf8"
  );

  const propDir = join(workDir, "e2e_prop");
  mkdirSync(propDir, { recursive: true });
  writeFileSync(
    join(propDir, "package.blood"),
    [
      "Package {",
      '    name: "e2e_prop"',
      "    caps: []",
      "    deps: [",
      ...PROP_CORE_PKGS.map((p) => `        Dep { name: "${p.name}", caps: [] },`),
      "    ]",
      "}",
      "",
    ].join("\n"),
    "utf8"
  );

  const seedLit = formatSeedHex(seed);
  let src = readFileSync(join(E2E_DIR, "prop_test.blood"), "utf8");
  src = src
    .replace(/priv const PROP_SEED: u64 = (?:0x[0-9a-fA-F_]+|\d+)u64/, `priv const PROP_SEED: u64 = ${seedLit}u64`)
    .replace(/priv const PROP_CASES_WIRE: u64 = \d+u64/, `priv const PROP_CASES_WIRE: u64 = ${counts.wire}u64`)
    .replace(/priv const PROP_CASES_PACK: u64 = \d+u64/, `priv const PROP_CASES_PACK: u64 = ${counts.pack}u64`)
    .replace(/priv const PROP_CASES_MANIFEST: u64 = \d+u64/, `priv const PROP_CASES_MANIFEST: u64 = ${counts.manifest}u64`)
    .replace(/priv const PROP_CASES_MATH: u64 = \d+u64/, `priv const PROP_CASES_MATH: u64 = ${counts.math}u64`)
    .replace(/priv const PROP_CASES_IMAGE: u64 = \d+u64/, `priv const PROP_CASES_IMAGE: u64 = ${counts.image}u64`)
    .replace(/priv const PROP_CASES_TEXT_NOISE: u64 = \d+u64/, `priv const PROP_CASES_TEXT_NOISE: u64 = ${counts.textNoise}u64`)
    .replace(/priv const PROP_CASES_GRAPH: u64 = \d+u64/, `priv const PROP_CASES_GRAPH: u64 = ${counts.graph}u64`);
  writeFileSync(join(propDir, "prop_test.blood"), src, "utf8");

  const dbDir = join(workDir, "db-prop");
  const res = runCmd([exe, "--db", dbDir, "test", "e2e_prop"], {
    cwd: workDir,
    env: { BLOOD_STD_STORE: stdStore },
    timeoutMs: 180_000,
  });
  const elapsedMs = Math.round(performance.now() - t0);
  const combined = `${res.stdout}\n${res.stderr}`.trim();
  const okMatch = combined.match(/ok .*?passed=(\d+).*?failed=(\d+)/);
  if (res.code === 0 && okMatch && Number(okMatch[2]) === 0) {
    return {
      name: "blood_tier0_props",
      status: "pass",
      cases: counts.sum,
      elapsedMs,
      detail: `${okMatch[1]} tests passed, ${counts.sum} randomized cases (seed=${seedLit}, wire=${counts.wire} pack=${counts.pack} manifest=${counts.manifest} math=${counts.math} image=${counts.image} text_noise=${counts.textNoise} graph=${counts.graph})`,
    };
  }
  const snippet = combined.split(/\r?\n/).slice(0, 12).join(" | ");
  return {
    name: "blood_tier0_props",
    status: "fail",
    cases: counts.sum,
    elapsedMs,
    detail: `exit=${res.code}: ${snippet}`,
  };
}

function isMarrowWorkspaceRel(rel: string): boolean {
  return (
    rel === "cli" ||
    rel.startsWith("packages/") ||
    rel.startsWith("kits/") ||
    rel.startsWith("mods/") ||
    rel.startsWith("examples/")
  );
}

function runWorkspaceDagAudit(): PropCheckResult {
  const t0 = performance.now();
  const wsPath = join(REPO_ROOT, "workspace.blood");
  const wsSrc = readFileSync(wsPath, "utf8");
  const memberMatches = [...wsSrc.matchAll(/"([^"]+)"/g)].map((m) => m[1]!);
  const violations: string[] = [];
  const modNodes = new Set<string>();
  const modAdj = new Map<string, string[]>();
  const memberTiers = new Map<string, number>();
  const parsed: { rel: string; pkgName: string; isMod: boolean; pkgTier: number; depNames: string[] }[] = [];

  // Pass 1: parse all workspace.blood members and classify their tier before checking edges.
  for (const rel of memberMatches) {
    if (!isMarrowWorkspaceRel(rel)) continue;
    const pkgPath = join(REPO_ROOT, rel, "package.blood");
    if (!existsSync(pkgPath)) {
      violations.push(`missing ${rel}/package.blood`);
      continue;
    }
    const src = readFileSync(pkgPath, "utf8");
    const nameMatch = src.match(/Package\s*\{[\s\S]*?name\s*:\s*"([^"]+)"/);
    const pkgName = nameMatch ? nameMatch[1]! : rel.split("/").pop()!;
    const isMod = rel.startsWith("mods/") || rel.startsWith("examples/");
    const pkgTier = isMod ? 6 : rel.startsWith("kits/") ? 5 : PACKAGE_TIERS[pkgName];
    if (pkgTier === undefined) {
      violations.push(`unclassified tier for ${rel} (${pkgName})`);
      continue;
    }
    if (memberTiers.has(pkgName)) {
      violations.push(`duplicate workspace package name: ${pkgName} (${rel})`);
      continue;
    }
    memberTiers.set(pkgName, pkgTier);
    if (isMod) {
      modNodes.add(pkgName);
    }

    // Tier-5 mods and examples must declare empty OS caps: []
    if (isMod) {
      const capsMatch = src.match(/Package\s*\{[\s\S]*?caps\s*:\s*\[([^\]]*)\]/);
      if (capsMatch && capsMatch[1]!.trim().length > 0) {
        violations.push(`${rel} declares non-empty OS caps: [${capsMatch[1]!.trim()}]`);
      }
    }

    const depNames = [...src.matchAll(/Dep\s*\{[^}]*name\s*:\s*"([^"]+)"/g)].map((m) => m[1]!);
    parsed.push({ rel, pkgName, isMod, pkgTier, depNames });
  }

  // Pass 2: validate every dependency edge against the full workspace member tier map.
  let checked = 0;
  for (const { pkgName, isMod, pkgTier, depNames } of parsed) {
    for (const dep of depNames) {
      const depTier = memberTiers.get(dep);
      if (depTier === undefined) {
        violations.push(`unknown or external dep in ${pkgName}: ${dep}`);
        continue;
      }
      if (pkgTier === 6 && depTier === 6 && isMod) {
        const list = modAdj.get(pkgName) ?? [];
        list.push(dep);
        modAdj.set(pkgName, list);
        continue;
      }
      // Tiers 0..4 and 6 require strict depTier < pkgTier.
      if (pkgTier === 0 || depTier >= pkgTier) {
        violations.push(`DAG violation: ${pkgName}(T${pkgTier}) -> ${dep}(T${depTier})`);
      }
    }
    checked++;
  }

  // 3-color DFS on intra-Tier-5 mod edges (0 = unvisited, 1 = visiting, 2 = done).
  const color = new Map<string, number>();
  for (const start of modNodes) {
    if ((color.get(start) ?? 0) !== 0) continue;
    const stack: { node: string; next: number }[] = [{ node: start, next: 0 }];
    color.set(start, 1);
    while (stack.length > 0) {
      const top = stack[stack.length - 1]!;
      const nbrs = modAdj.get(top.node) ?? [];
      if (top.next >= nbrs.length) {
        color.set(top.node, 2);
        stack.pop();
        continue;
      }
      const nxt = nbrs[top.next++]!;
      const c = color.get(nxt) ?? 0;
      if (c === 1) {
        violations.push(`DAG cycle in Tier-5 mods: ${top.node} -> ${nxt}`);
        break;
      } else if (c === 0) {
        color.set(nxt, 1);
        stack.push({ node: nxt, next: 0 });
      }
    }
  }

  const elapsedMs = Math.round(performance.now() - t0);
  if (violations.length === 0) {
    return {
      name: "workspace_dag_and_mod_caps",
      status: "pass",
      cases: checked,
      elapsedMs,
      detail: `verified ${checked} Marrow packages (strict Tier(dep) < Tier(pkg), Tier-5 caps: [])`,
    };
  }
  return {
    name: "workspace_dag_and_mod_caps",
    status: "fail",
    cases: checked,
    elapsedMs,
    detail: violations.slice(0, 6).join("; "),
  };
}

function writeModManifest(
  modDir: string,
  id: string,
  deps: string[],
  caps: string[],
  assets?: Record<string, Uint8Array>
): void {
  mkdirSync(modDir, { recursive: true });
  const depStr = deps.map((d) => `Dep { id: "${d}", req: "*" }`).join(", ");
  const capStr = caps.map((c) => `.${c}`).join(", ");
  const src = [
    "Mod {",
    `    id: "${id}"`,
    `    name: "${id}"`,
    '    version: "0.1.0"',
    "    side: .Both",
    '    mc: ["1.7.10", "1.21.1", "26.1.2"]',
    `    caps: [${capStr}]`,
    "    hooks: [.ClientTick]",
    `    deps: [${depStr}]`,
    "}",
    "",
  ].join("\n");
  writeFileSync(join(modDir, "marrow.blood"), src, "utf8");
  if (assets) {
    for (const [rel, data] of Object.entries(assets)) {
      const dst = join(modDir, "assets", rel);
      mkdirSync(dirname(dst), { recursive: true });
      writeFileSync(dst, data);
    }
  }
}

function runCliPropTests(
  marrowExe: string,
  workDir: string,
  seed: number,
  trials: number
): PropCheckResult[] {
  const rng = makeRng((foldSeed32(seed) ^ 0x517cc1b7) >>> 0);
  const cliDir = join(workDir, "cli-props");
  mkdirSync(cliDir, { recursive: true });

  const results: PropCheckResult[] = [];

  // 1. Determinism + inspect + bit-flip corruption
  {
    const t0 = performance.now();
    let passedCases = 0;
    let err = "";
    const engineCaps = ["Render", "WorldRead", "Input", "Hud", "Assets", "Net", "Gen", "Machine"];

    for (let t = 0; t < trials; t++) {
      const packDir = join(cliDir, `dag_${t}`);
      const nMods = randInt(rng, 2, 10);
      for (let i = 0; i < nMods; i++) {
        const id = `mod_${String(i).padStart(3, "0")}`;
        const deps: string[] = [];
        for (let j = 0; j < i; j++) {
          if (rng() < 0.3) deps.push(`mod_${String(j).padStart(3, "0")}`);
        }
        const caps = [engineCaps[randInt(rng, 0, engineCaps.length)]!];
        const assets: Record<string, Uint8Array> = {};
        if (rng() < 0.5) {
          const payload = new Uint8Array(randInt(rng, 16, 128));
          for (let k = 0; k < payload.length; k++) payload[k] = randInt(rng, 0, 256);
          assets[`${id}/data/blob_${i}.bin`] = payload;
        }
        writeModManifest(join(packDir, id), id, deps, caps, assets);
      }

      const outA = join(cliDir, `out_${t}_a.clot`);
      const outB = join(cliDir, `out_${t}_b.clot`);
      const lockA = join(cliDir, `out_${t}_a.lock`);
      const lockB = join(cliDir, `out_${t}_b.lock`);
      const dispA = join(cliDir, `out_${t}_a.blood`);
      const dispB = join(cliDir, `out_${t}_b.blood`);

      const rA = runCmd([marrowExe, "fuse", packDir, "-o", outA, "--lock", lockA, "--dispatch", dispA, "--json"]);
      const rB = runCmd([marrowExe, "fuse", packDir, "-o", outB, "--lock", lockB, "--dispatch", dispB, "--json"]);
      if (rA.code !== 0 || rB.code !== 0) {
        err = `trial ${t} fuse failed: rcA=${rA.code} rcB=${rB.code} ${(rA.stderr || rA.stdout).slice(0, 200)}`;
        break;
      }
      const bytesA = new Uint8Array(readFileSync(outA));
      const bytesB = new Uint8Array(readFileSync(outB));
      if (sha256Hex(bytesA) !== sha256Hex(bytesB)) {
        err = `trial ${t} non-deterministic .clot output`;
        break;
      }
      if (readFileSync(lockA, "utf8") !== readFileSync(lockB, "utf8")) {
        err = `trial ${t} non-deterministic marrow.lock`;
        break;
      }

      const insp = runCmd([marrowExe, "inspect", outA, "--json"]);
      if (insp.code !== 0) {
        err = `trial ${t} inspect failed: ${(insp.stderr || insp.stdout).slice(0, 200)}`;
        break;
      }
      try {
        const parsed = JSON.parse(insp.stdout.trim());
        if (!parsed.ok || !parsed.digest_ok || parsed.mod_count !== nMods) {
          err = `trial ${t} inspect mismatch: ${insp.stdout.trim().slice(0, 200)}`;
          break;
        }
      } catch (e) {
        err = `trial ${t} inspect invalid JSON: ${String(e)}`;
        break;
      }

      // Single-bit flip corruption rejection (2 offsets per trial: header/digest + body)
      const flipPositions = [
        randInt(rng, 0, Math.min(64, bytesA.length)),
        randInt(rng, 64, Math.max(65, bytesA.length)),
      ];
      for (const pos of flipPositions) {
        if (pos >= bytesA.length) continue;
        const bad = new Uint8Array(bytesA);
        bad[pos] = bad[pos]! ^ (1 << randInt(rng, 0, 8));
        const badPath = join(cliDir, `bad_${t}_${pos}.clot`);
        writeFileSync(badPath, bad);
        const badInsp = runCmd([marrowExe, "inspect", badPath, "--json"]);
        if (badInsp.code === 0) {
          err = `trial ${t} bit-flip at offset ${pos} was NOT rejected`;
          break;
        }
      }
      if (err) break;
      passedCases++;
    }

    results.push({
      name: "cli_fuse_determinism_and_bitflip",
      status: err ? "fail" : "pass",
      cases: passedCases,
      elapsedMs: Math.round(performance.now() - t0),
      detail: err || `${passedCases} randomized DAG packs fused deterministically, inspected, and rejected bit flips`,
    });
  }

  // 2. Cycle injection rejection
  {
    const t0 = performance.now();
    let passedCases = 0;
    let err = "";
    const cycleTrials = Math.max(3, Math.min(6, trials));
    for (let t = 0; t < cycleTrials; t++) {
      const packDir = join(cliDir, `cyc_${t}`);
      const n = 2 + (t % 4);
      for (let i = 0; i < n; i++) {
        const next = (i + 1) % n;
        writeModManifest(join(packDir, `c_${i}`), `c_${i}`, [`c_${next}`], ["Hud"]);
      }
      const out = join(cliDir, `cyc_${t}.clot`);
      const r = runCmd([marrowExe, "fuse", packDir, "-o", out]);
      if (r.code === 0) {
        err = `cycle of length ${n} was NOT rejected`;
        break;
      }
      passedCases++;
    }
    results.push({
      name: "cli_cycle_rejection",
      status: err ? "fail" : "pass",
      cases: passedCases,
      elapsedMs: Math.round(performance.now() - t0),
      detail: err || `rejected ${passedCases}/${cycleTrials} cyclic modpacks`,
    });
  }

  // 3. Privileged host-cap denial (.Fs, .NetRaw, .Process)
  {
    const t0 = performance.now();
    const hostCaps = ["Fs", "NetRaw", "Process"];
    let passedCases = 0;
    let err = "";
    for (const cap of hostCaps) {
      const packDir = join(cliDir, `hcap_${cap}`);
      writeModManifest(join(packDir, "priv_mod"), "priv_mod", [], ["Hud", cap]);
      const out = join(cliDir, `hcap_${cap}.clot`);
      const denied = runCmd([marrowExe, "fuse", packDir, "-o", out]);
      if (denied.code === 0) {
        err = `host cap .${cap} was NOT denied without --allow-host-caps`;
        break;
      }
      const allowed = runCmd([marrowExe, "fuse", packDir, "-o", out, "--allow-host-caps"]);
      if (allowed.code !== 0) {
        err = `host cap .${cap} failed even with --allow-host-caps: ${(allowed.stderr || allowed.stdout).slice(0, 160)}`;
        break;
      }
      passedCases++;
    }
    results.push({
      name: "cli_host_cap_denial",
      status: err ? "fail" : "pass",
      cases: passedCases,
      elapsedMs: Math.round(performance.now() - t0),
      detail: err || `denied & explicitly allowed ${hostCaps.map((c) => "." + c).join(", ")}`,
    });
  }

  return results;
}

export function runPropSuite(opts: PropSuiteOptions): PropSuiteReport {
  const seed = normalizeSeed(opts.seed);
  mkdirSync(TEMP_BASE, { recursive: true });
  const workDir = join(TEMP_BASE, `e2e-prop-${formatSeedHex(seed)}-${process.pid}`);
  rmSync(workDir, { recursive: true, force: true });
  mkdirSync(workDir, { recursive: true });

  const checks: PropCheckResult[] = [];
  const marrowExe = findMarrowExe(opts.marrowExe);

  try {
    checks.push(runWorkspaceDagAudit());
    checks.push(runBloodPropTests(workDir, seed, opts.cases));
    if (marrowExe) {
      const cliTrials = Math.max(4, Math.min(12, Math.round(opts.cases / 30)));
      checks.push(...runCliPropTests(marrowExe, workDir, seed, cliTrials));
    } else {
      checks.push({
        name: "cli_fuse_inspect_props",
        status: opts.requireCli ? "fail" : "pending_cli",
        cases: 0,
        elapsedMs: 0,
        detail: "marrow CLI binary not built yet (pass --marrow-exe or build cli first)",
      });
    }
  } finally {
    if (!opts.keepTemp) {
      rmSync(workDir, { recursive: true, force: true });
    }
  }

  const ok = checks.every((c) => c.status !== "fail");
  return {
    seed,
    cases: opts.cases,
    ok,
    marrowExe,
    checks,
  };
}

if (import.meta.main) {
  const args = process.argv.slice(2);
  let seed = CANONICAL_SEED;
  let cases = 285;
  let requireCli = false;
  let marrowExe: string | null = null;
  let keepTemp = false;
  let asJson = false;

  for (let i = 0; i < args.length; i++) {
    const a = args[i]!;
    if (a === "--seed" && args[i + 1]) {
      const raw = args[++i]!.trim();
      const parsed = /^0x/i.test(raw) ? Number.parseInt(raw, 16) : Number.parseInt(raw, 10);
      seed = normalizeSeed(parsed);
    }
    else if (a === "--cases" && args[i + 1]) cases = Math.max(12, Number.parseInt(args[++i]!, 10) || 285);
    else if (a === "--require-cli") requireCli = true;
    else if (a === "--marrow-exe" && args[i + 1]) marrowExe = args[++i]!;
    else if (a === "--keep-temp") keepTemp = true;
    else if (a === "--json") asJson = true;
  }

  const report = runPropSuite({ seed, cases, requireCli, marrowExe, keepTemp });
  if (asJson) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(`[prop] seed=${report.seed} target_cases=${report.cases} cli=${report.marrowExe ?? "pending"}`);
    for (const c of report.checks) {
      console.log(`  [${c.status.toUpperCase().padEnd(11)}] ${c.name} (${c.elapsedMs} ms) - ${c.detail}`);
    }
  }
  process.exit(report.ok ? 0 : 1);
}