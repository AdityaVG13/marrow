#!/usr/bin/env bun
/**
 * Unified Marrow E2E test orchestrator.
 *
 * Runs (according to `--tier`):
 *   - All `blood test` suites across `packages/**`, `kits/*`, `mods/*`, `examples/*`, and `cli` with an isolated `--db`
 *   - Deterministic seeded property-based suite (`marrow prop --json`) and workspace DAG check (`marrow check . --json`)
 *   - `host` `HostSelfTest` (unit + `-javaagent` bootstrap smoke)
 *   - Native CLI golden snapshot validation (`marrow snapshot --json`)
 *   - Java 25 FFM native integration test (`NativeE2eTest.java`)
 *   - Parameterized real headless Minecraft E2E + keyframe snapshots (`mc_driver.ts`)
 *
 * Writes `tests/e2e/report.json` and prints a Markdown summary table.
 */

import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { homedir, tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import {
  DEFAULT_THRESHOLD,
  DEFAULT_VERSIONS,
  findJava25,
  findMarrowDll,
  findMarrowExe,
  type McVersion,
  parseVersions,
  runMcDriver,
} from "./mc_driver.ts";

type Tier = "fast" | "full" | "unit" | "props" | "host" | "native" | "mc";

interface ReportRow {
  version: string;
  scenario: string;
  status: string;
  boot_ms: number | null;
  fps: number | null;
  traps: number | null;
  mae_pct: number | null;
  diff_path: string | null;
  elapsed_ms: number;
  detail: string;
}

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
const HOST_DIR = join(REPO_ROOT, "host");
const HOST_BUILD = join(HOST_DIR, "build");
const REPORT_PATH = join(E2E_DIR, "report.json");
const SNAPSHOTS_DIR = join(E2E_DIR, "snapshots");
// Canonical Marrow 64-bit seed: ASCII "marrow" (0x6D6172726F77 = 120265299357559).
const CANONICAL_SEED = 0x6d6172726f77;
const DEFAULT_PROP_CASES = 100;
const TEMP_BASE = join(
  process.env.TEMP || process.env.TMP || process.env.TMPDIR || tmpdir(),
  "opencode"
);

const DEFAULT_PRISM_DIR =
  process.env.MARROW_PRISM_DIR ||
  (process.platform === "win32"
    ? join(process.env.APPDATA ?? join(homedir(), "AppData", "Roaming"), "PrismLauncher")
    : process.platform === "darwin"
      ? join(process.env.HOME ?? homedir(), "Library", "Application Support", "PrismLauncher")
      : join(process.env.HOME ?? homedir(), ".local", "share", "PrismLauncher"));

function findBlood(): { exe: string; stdStore: string } {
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
  return { exe, stdStore };
}

function findJavac(javaExe: string | null): string | null {
  if (!javaExe) return null;
  const jc = join(dirname(javaExe), process.platform === "win32" ? "javac.exe" : "javac");
  return existsSync(jc) ? jc : null;
}

function buildSubprocessEnv(
  extra?: Record<string, string | undefined>
): Record<string, string | undefined> {
  return {
    ...process.env,
    ...extra,
    ALSOFT_DRIVERS: extra?.ALSOFT_DRIVERS || "null",
  };
}

function parseSeed(raw: string): number {
  const cleaned = raw.trim().replace(/_/g, "");
  let parsed: number;
  if (/^0x[0-9a-f]+$/i.test(cleaned)) {
    parsed = Number.parseInt(cleaned.slice(2), 16);
  } else if (/^\d+$/.test(cleaned)) {
    parsed = Number.parseInt(cleaned, 10);
  } else {
    throw new Error(`Invalid --seed value: ${raw}`);
  }
  if (!Number.isSafeInteger(parsed) || parsed < 0) {
    throw new Error(
      `Seed out of safe integer range [0, ${Number.MAX_SAFE_INTEGER}]: ${raw}`
    );
  }
  return parsed;
}

function formatSeedHex(seed: number): string {
  return `0x${seed.toString(16).toUpperCase()}`;
}

function nextArg(args: string[], index: number, flag: string): string {
  const val = args[index + 1];
  if (val === undefined) {
    throw new Error(`Missing value for ${flag}`);
  }
  return val;
}

function printUsage(): void {
  console.log(
    [
      "usage: bun tests/e2e/run.ts [options]",
      "",
      "options:",
      "  --tier <tier>           fast | full | unit | props | host | native | mc (default: fast)",
      "  --versions <list>       comma-separated MC versions (default: 26.1.2,1.21.1)",
      "  --headless              run Minecraft headlessly (default)",
      "  --no-headless           run Minecraft with a visible window",
      "  --update-snapshots      record new golden PNGs under tests/e2e/snapshots/",
      "  --threshold <mae>       max normalized RGBA MAE in [0, 1] (default: 0.015)",
      `  --seed <N|0xHEX>        PRNG/world seed (default: ${formatSeedHex(CANONICAL_SEED)} / ${CANONICAL_SEED})`,
      "  --cases <n>             property test cases per suite (1..1000000, default: 100)",
      "  --require-runtime       fail instead of reporting pending_runtime",
      "  --require-cli           fail instead of reporting pending_cli",
      "  --strict-workspace      fail on check-refused Blood tests (default: on; refused tests always fail)",
      "  --marrow-dll <path>     override marrow native library path (alias: --dll)",
      "  --marrow-exe <path>     override marrow CLI executable path",
      "  --clot <path>           override fused .clot pack path",
      "  --keep-temp             retain isolated temp directories",
      "  --dry-run               resolve MC launch plan without launching (default: off)",
      "  --json                  print JSON report to stdout",
      "  -h, --help              show this help",
    ].join("\n")
  );
}

function runCmd(
  cmd: string[],
  opts?: { cwd?: string; env?: Record<string, string | undefined>; timeoutMs?: number }
): { code: number; stdout: string; stderr: string; elapsedMs: number } {
  const t0 = performance.now();
  const proc = Bun.spawnSync(cmd, {
    cwd: opts?.cwd,
    env: buildSubprocessEnv(opts?.env),
    stdout: "pipe",
    stderr: "pipe",
    timeout: opts?.timeoutMs ?? 180_000,
  });
  return {
    code: proc.exitCode ?? (proc.signalCode ? 128 : 1),
    stdout: new TextDecoder().decode(proc.stdout),
    stderr: new TextDecoder().decode(proc.stderr),
    elapsedMs: Math.round(performance.now() - t0),
  };
}

interface PkgMeta {
  rel: string;
  name: string;
  deps: string[];
  hasTests: boolean;
}

function readWorkspacePackages(): PkgMeta[] {
  const ws = readFileSync(join(REPO_ROOT, "workspace.blood"), "utf8");
  const rels = [...ws.matchAll(/"([^"]+)"/g)].map((m) => m[1]!);
  const out: PkgMeta[] = [];
  for (const rel of rels) {
    const dir = join(REPO_ROOT, rel);
    const pkgFile = join(dir, "package.blood");
    if (!existsSync(pkgFile)) continue;
    const src = readFileSync(pkgFile, "utf8");
    const name = src.match(/Package\s*\{[\s\S]*?name\s*:\s*"([^"]+)"/)?.[1] ?? rel.split("/").pop()!;
    const deps = [...src.matchAll(/Dep\s*\{[^}]*name\s*:\s*"([^"]+)"/g)].map((m) => m[1]!);
    let hasTests = false;
    for (const ent of readdirSync(dir, { withFileTypes: true })) {
      if (ent.isFile() && ent.name.endsWith(".blood")) {
        const txt = readFileSync(join(dir, ent.name), "utf8");
        if (/^test\s+"[^"]+"/m.test(txt)) { hasTests = true; break; }
      }
    }
    out.push({ rel, name, deps, hasTests });
  }
  return out;
}

function copyPkgDir(src: string, dst: string): void {
  mkdirSync(dst, { recursive: true });
  for (const ent of readdirSync(src, { withFileTypes: true })) {
    if (ent.name === "build" || ent.name === "target" || ent.name.startsWith(".")) continue;
    const sp = join(src, ent.name);
    const dp = join(dst, ent.name);
    if (ent.isDirectory()) copyPkgDir(sp, dp);
    else if (ent.isFile()) copyFileSync(sp, dp);
  }
}

function closureFor(target: PkgMeta, byName: Map<string, PkgMeta>): PkgMeta[] {
  const seen = new Set<string>();
  const list: PkgMeta[] = [];
  const visit = (p: PkgMeta) => {
    if (seen.has(p.rel)) return;
    seen.add(p.rel);
    for (const d of p.deps) {
      const dp = byName.get(d);
      if (dp) visit(dp);
    }
    list.push(p);
  };
  visit(target);
  return list;
}

interface BloodTestSummary {
  picked: number;
  executed: number;
  passed: number;
  failed: number;
  skipped: number;
  refused: number;
}

function parseBloodTestSummary(output: string): BloodTestSummary | null {
  const m = output.match(/picked=(\d+)\s+executed=(\d+)\s+passed=(\d+)\s+failed=(\d+)\s+skipped=(\d+)\s+refused=(\d+)/);
  if (!m) return null;
  return {
    picked: Number(m[1]),
    executed: Number(m[2]),
    passed: Number(m[3]),
    failed: Number(m[4]),
    skipped: Number(m[5]),
    refused: Number(m[6]),
  };
}

function isUnrelatedLoadRefusal(output: string, pkgRel: string): string | null {
  if (!output.includes("refused request: [load]")) return null;
  const cites = [...output.matchAll(/at ([^\s:]+\.blood):\d+:\d+/g)].map((m) => m[1]!.replace(/\\/g, "/"));
  if (cites.length === 0) return null;
  const ownHit = cites.some((c) => c.startsWith(`${pkgRel}/`) || c === pkgRel);
  if (ownHit) return null;
  const parts = cites[0]!.split("/");
  if (parts[0] === "packages" && parts[1] !== "sdk" && parts[1] !== "runtime" && parts.length >= 3) {
    return parts.slice(0, 3).join("/");
  }
  return parts.slice(0, 2).join("/");
}

function runUnitSuites(_strictWorkspace = true): ReportRow[] {
  const { exe, stdStore } = findBlood();
  if (!existsSync(exe)) {
    return [{
      version: "core",
      scenario: "unit:blood",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: `blood compiler not found at ${exe}`,
    }];
  }

  const allPkgs = readWorkspacePackages();
  const byName = new Map(allPkgs.map((p) => [p.name, p]));
  const marrowPkgs = allPkgs.filter(
    (p) =>
      p.rel === "cli" ||
      p.rel.startsWith("packages/") ||
      p.rel.startsWith("kits/") ||
      p.rel.startsWith("mods/") ||
      p.rel.startsWith("examples/")
  );
  const sharedDb = join(TEMP_BASE, `db-e2e-unit-${process.pid}`);
  rmSync(sharedDb, { recursive: true, force: true });
  const rows: ReportRow[] = [];

  try {
    for (const pkg of marrowPkgs) {
      const label = `unit:${pkg.rel.replace(/^packages\//, "")}`;
      if (!pkg.hasTests) {
        rows.push({
          version: "core",
          scenario: label,
          status: "skipped",
          boot_ms: null,
          fps: null,
          traps: null,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: 0,
          detail: "0 tests defined (stub/pending)",
        });
        continue;
      }

      // Target the package path directly so FFI tests are resolved against its own manifest (BLK-001).
      let res = runCmd([exe, "--db", sharedDb, "test", pkg.rel], {
        cwd: REPO_ROOT,
        env: { BLOOD_STD_STORE: stdStore },
      });
      let combined = `${res.stdout}\n${res.stderr}`.trim();
      let isolatedNote = "";

      if (res.code !== 0) {
        const blocker = isUnrelatedLoadRefusal(combined, pkg.rel);
        if (blocker) {
          const isoDir = join(TEMP_BASE, `e2e-iso-${pkg.rel.replace(/\//g, "_")}-${process.pid}`);
          rmSync(isoDir, { recursive: true, force: true });
          mkdirSync(isoDir, { recursive: true });
          try {
            const members = closureFor(pkg, byName);
            for (const m of members) copyPkgDir(join(REPO_ROOT, m.rel), join(isoDir, m.rel));
            writeFileSync(
              join(isoDir, "workspace.blood"),
              `Workspace {\n    members: [${members.map((m) => `"${m.rel}"`).join(", ")}]\n}\n`
            );
            const isoRes = runCmd([exe, "--db", join(isoDir, "db"), "test", pkg.rel], {
              cwd: isoDir,
              env: { BLOOD_STD_STORE: stdStore },
            });
            res = isoRes;
            combined = `${isoRes.stdout}\n${isoRes.stderr}`.trim();
            isolatedNote = ` [isolated; sibling ${blocker} refused load]`;
          } finally {
            rmSync(isoDir, { recursive: true, force: true });
          }
        }
      }

      const summary = parseBloodTestSummary(combined);
      if (res.code === 0 && (!summary || (summary.failed === 0 && summary.refused === 0))) {
        const total = summary ? summary.picked : 0;
        const passed = summary ? summary.passed : 0;
        rows.push({
          version: "core",
          scenario: label,
          status: total === 0 ? "skipped" : "pass",
          boot_ms: null,
          fps: null,
          traps: 0,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: res.elapsedMs,
          detail: `${passed}/${total} passed${isolatedNote}`,
        });
      } else if (summary && summary.failed === 0 && summary.refused > 0) {
        const firstRef = combined.split(/\r?\n/).find((l) => /refused |rejected /i.test(l)) ?? "";
        rows.push({
          version: "core",
          scenario: label,
          status: "refused",
          boot_ms: null,
          fps: null,
          traps: null,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: res.elapsedMs,
          detail: `${summary.passed}/${summary.picked} passed, ${summary.refused} refused (never downgraded to pending_wave): ${firstRef.slice(0, 140)}${isolatedNote}`,
        });
      } else {
        const firstErr =
          combined
            .split(/\r?\n/)
            .find((l) => /error|rejected|FAIL|assert|panicked|refused /i.test(l)) ??
          combined.split(/\r?\n/)[0] ??
          `exit=${res.code}`;
        rows.push({
          version: "core",
          scenario: label,
          status: "fail",
          boot_ms: null,
          fps: null,
          traps: null,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: res.elapsedMs,
          detail: `${summary ? `${summary.passed}/${summary.picked} passed, failed=${summary.failed}, refused=${summary.refused}: ` : ""}${firstErr.slice(0, 180)}${isolatedNote}`,
        });
      }
    }
  } finally {
    rmSync(sharedDb, { recursive: true, force: true });
  }
  return rows;
}

function runHostSelfTest(javaExe: string | null): ReportRow[] {
  const bridgeJar = join(HOST_BUILD, "marrow-bridge.jar");
  const agentJar = join(HOST_BUILD, "marrow-agent.jar");
  const testClasses = join(HOST_BUILD, "classes-test");
  const rows: ReportRow[] = [];

  if (!javaExe) {
    return [{
      version: "host",
      scenario: "host_selftest",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: "java-runtime-epsilon (Java 25) not found",
    }];
  }

  if (!existsSync(bridgeJar) || !existsSync(agentJar) || !existsSync(testClasses)) {
    const buildScript = join(HOST_DIR, process.platform === "win32" ? "build.ps1" : "build.sh");
    if (!existsSync(buildScript)) {
      return [{
        version: "host",
        scenario: "host_selftest",
        status: "fail",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: 0,
        detail: "host build artifacts and build script missing",
      }];
    }
    const buildCmd =
      process.platform === "win32"
        ? ["pwsh", "-NoProfile", "-File", buildScript]
        : ["bash", buildScript];
    const br = runCmd(buildCmd, { cwd: HOST_DIR });
    if (br.code !== 0) {
      return [{
        version: "host",
        scenario: "host_build",
        status: "fail",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: br.elapsedMs,
        detail: (br.stderr || br.stdout).trim().slice(0, 200),
      }];
    }
  }

  const sep = process.platform === "win32" ? ";" : ":";
  const r1 = runCmd([
    javaExe,
    "--enable-native-access=ALL-UNNAMED",
    "-ea",
    "-cp",
    [bridgeJar, agentJar, testClasses].join(sep),
    "com.marrow.host.HostSelfTest",
    HOST_BUILD,
  ]);
  const out1 = `${r1.stdout}\n${r1.stderr}`.trim();
  const summaryLine = out1.split(/\r?\n/).find((l) => l.includes("HostSelfTest")) ?? out1.split(/\r?\n/).pop() ?? "";
  rows.push({
    version: "host",
    scenario: "host_selftest",
    status: r1.code === 0 ? "pass" : "fail",
    boot_ms: null,
    fps: null,
    traps: 0,
    mae_pct: null,
    diff_path: null,
    elapsed_ms: r1.elapsedMs,
    detail: summaryLine || `exit=${r1.code}`,
  });

  const smokeDir = join(TEMP_BASE, `marrow-host-smoke-${process.pid}`);
  mkdirSync(smokeDir, { recursive: true });
  try {
    const r2 = runCmd([
      javaExe,
      "--enable-native-access=ALL-UNNAMED",
      `-javaagent:${agentJar}`,
      `-Dmarrow.gamedir=${smokeDir}`,
      "-cp",
      testClasses,
      "com.marrow.host.HostSelfTest",
      "--agent-smoke",
    ]);
    const out2 = `${r2.stdout}\n${r2.stderr}`.trim();
    const s2 = out2.split(/\r?\n/).find((l) => /smoke|pass|ok|fail/i.test(l)) ?? out2.split(/\r?\n/).pop() ?? "";
    rows.push({
      version: "host",
      scenario: "host_agent_smoke",
      status: r2.code === 0 ? "pass" : "fail",
      boot_ms: null,
      fps: null,
      traps: 0,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: r2.elapsedMs,
      detail: s2 || `exit=${r2.code}`,
    });
  } finally {
    rmSync(smokeDir, { recursive: true, force: true });
  }

  return rows;
}

function runNativeFfi(opts: {
  javaExe: string | null;
  marrowDll: string | null;
  marrowExe: string | null;
  clotPath: string | null;
  requireRuntime: boolean;
  keepTemp: boolean;
}): ReportRow[] {
  const javac = findJavac(opts.javaExe);
  if (!opts.javaExe || !javac) {
    return [{
      version: "native",
      scenario: "native_ffi",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: "Java 25 javac/java (java-runtime-epsilon) not found",
    }];
  }

  const classesDir = join(TEMP_BASE, `marrow-native-e2e-cls-${process.pid}`);
  const workDir = join(TEMP_BASE, `marrow-native-e2e-${process.pid}`);
  rmSync(classesDir, { recursive: true, force: true });
  mkdirSync(classesDir, { recursive: true });

  const sep = process.platform === "win32" ? ";" : ":";
  const agentJar = join(HOST_BUILD, "marrow-agent.jar");
  const bridgeJar = join(HOST_BUILD, "marrow-bridge.jar");
  const cpParts = [classesDir];
  if (existsSync(bridgeJar)) cpParts.push(bridgeJar);
  if (existsSync(agentJar)) cpParts.push(agentJar);

  try {
    const cr = runCmd([
      javac,
      "--release",
      "25",
      "-d",
      classesDir,
      join(E2E_DIR, "NativeE2eTest.java"),
    ]);
    if (cr.code !== 0) {
      return [{
        version: "native",
        scenario: "native_ffi_compile",
        status: "fail",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: cr.elapsedMs,
        detail: (cr.stderr || cr.stdout).trim().slice(0, 240),
      }];
    }

    const { exe: bloodExe, stdStore } = findBlood();
    const runArgs = [
      opts.javaExe,
      "--enable-native-access=ALL-UNNAMED",
      "-cp",
      cpParts.join(sep),
      "NativeE2eTest",
      "--work-dir",
      workDir,
      "--json",
    ];
    if (opts.marrowDll) runArgs.push("--dll", opts.marrowDll);
    if (opts.clotPath) runArgs.push("--clot", opts.clotPath);
    if (opts.marrowExe) runArgs.push("--marrow-exe", opts.marrowExe);
    if (existsSync(bloodExe)) {
      runArgs.push("--blood", bloodExe, "--std-store", stdStore);
    }
    const sampleModsDir = join(REPO_ROOT, "mods");
    if (existsSync(sampleModsDir)) runArgs.push("--mods-dir", sampleModsDir);
    if (opts.requireRuntime) runArgs.push("--require-runtime");

    const rr = runCmd(runArgs, { cwd: REPO_ROOT });
    const text = rr.stdout.trim();
    try {
      const parsed = JSON.parse(text) as {
        status: string;
        ok: boolean;
        checks: { name: string; status: string; elapsedMs: number; detail: string }[];
      };
      if (parsed.status === "pending_runtime") {
        const parity = parsed.checks.find((c) => c.name === "host_abi_parity");
        return [{
          version: "native",
          scenario: "native_ffi",
          status: opts.requireRuntime ? "fail" : "pending_runtime",
          boot_ms: null,
          fps: null,
          traps: null,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: cr.elapsedMs + rr.elapsedMs,
          detail: `compiled OK (${cr.elapsedMs} ms), ${parity?.status === "pass" ? "HostAbi parity OK, " : ""}marrow.dll not built yet`,
        }];
      }
      return parsed.checks.map((c) => ({
        version: "native",
        scenario: `ffi:${c.name}`,
        status: c.status,
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: c.elapsedMs,
        detail: c.detail,
      }));
    } catch {
      return [{
        version: "native",
        scenario: "native_ffi",
        status: "fail",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: rr.elapsedMs,
        detail: `exit=${rr.code}: ${(rr.stderr || text).slice(0, 220)}`,
      }];
    }
  } finally {
    rmSync(classesDir, { recursive: true, force: true });
    if (!opts.keepTemp) {
      rmSync(workDir, { recursive: true, force: true });
    }
  }
}

function parseJsonRecord(raw: string): Record<string, unknown> | null {
  const trimmed = raw.trim();
  if (trimmed.length === 0) return null;
  try {
    const parsed: unknown = JSON.parse(trimmed);
    return parsed !== null && typeof parsed === "object" && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

function summarizeCliError(res: { stdout: string; stderr: string }): string {
  return (res.stderr.trim() || res.stdout.trim() || "empty output")
    .split(/\r?\n/)
    .slice(0, 6)
    .join(" | ")
    .slice(0, 260);
}

function runNativePropSuite(
  marrowExe: string | null,
  seed: number,
  cases: number,
  requireCli: boolean
): ReportRow[] {
  const seedHex = formatSeedHex(seed);
  if (!marrowExe) {
    const status = requireCli ? "fail" : "pending_cli";
    const detail = "marrow CLI binary not found (set --marrow-exe, MARROW_BIN, or build cli)";
    return ["prop:workspace_dag", "prop:marrow_prop"].map((scenario) => ({
      version: "core",
      scenario,
      status,
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail,
    }));
  }

  const rows: ReportRow[] = [];

  const checkRes = runCmd([marrowExe, "check", ".", "--json"], { cwd: REPO_ROOT });
  const checkJson = parseJsonRecord(checkRes.stdout);
  if (checkRes.code === 0 && checkJson?.ok === true) {
    const pkgs = Number(checkJson.packages ?? 0);
    const edges = Number(checkJson.edges ?? 0);
    const cycles = Number(checkJson.cycles ?? 0);
    const upward = Number(checkJson.upward_deps ?? 0);
    rows.push({
      version: "core",
      scenario: "prop:workspace_dag",
      status: "pass",
      boot_ms: null,
      fps: null,
      traps: 0,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: checkRes.elapsedMs,
      detail: `marrow check verified ${pkgs} packages, ${edges} edges (${cycles} cycles, ${upward} upward deps)`,
    });
  } else {
    const violation =
      checkJson?.violation && typeof checkJson.violation === "object"
        ? (checkJson.violation as Record<string, unknown>)
        : null;
    rows.push({
      version: "core",
      scenario: "prop:workspace_dag",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: 0,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: checkRes.elapsedMs,
      detail: violation
        ? `marrow check DAG ${String(violation.kind ?? "violation")}: ${String(violation.pkg ?? "?")} (tier ${String(violation.pkg_tier ?? "?")}) -> ${String(violation.dep ?? "?")} (tier ${String(violation.dep_tier ?? "?")})`
        : `marrow check failed (exit ${checkRes.code}): ${summarizeCliError(checkRes)}`,
    });
  }

  const propRes = runCmd(
    [marrowExe, "prop", "--seed", seedHex, "--cases", String(cases), "--json"],
    { cwd: REPO_ROOT }
  );
  const propJson = parseJsonRecord(propRes.stdout);
  const suites = Array.isArray(propJson?.suites) ? propJson.suites : null;
  if (suites && suites.length > 0) {
    let anySuiteFailed = false;
    for (const rawSuite of suites) {
      const s =
        rawSuite && typeof rawSuite === "object" ? (rawSuite as Record<string, unknown>) : {};
      const name = String(s.name ?? "unknown");
      const total = Number(s.cases ?? 0);
      const passed = Number(s.passed ?? 0);
      const failed = Number(s.failed ?? 0);
      const ok = s.ok === true && failed === 0;
      if (!ok) anySuiteFailed = true;
      rows.push({
        version: "core",
        scenario: `prop:${name}`,
        status: ok ? "pass" : "fail",
        boot_ms: null,
        fps: null,
        traps: 0,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(Number(s.elapsed_ms ?? 0)),
        detail: ok
          ? `${passed}/${total} cases passed (seed=${seedHex})`
          : `${passed}/${total} passed, ${failed} failed (seed=${seedHex}): ${String(s.first_failure ?? "unknown failure")}`,
      });
    }
    if ((propRes.code !== 0 || propJson?.ok !== true) && !anySuiteFailed) {
      rows.push({
        version: "core",
        scenario: "prop:marrow_prop",
        status: "fail",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: propRes.elapsedMs,
        detail: `marrow prop exited ${propRes.code} with ok=${String(propJson?.ok)}: ${summarizeCliError(propRes)}`,
      });
    }
  } else {
    rows.push({
      version: "core",
      scenario: "prop:marrow_prop",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: propRes.elapsedMs,
      detail: `marrow prop returned invalid JSON or failed (exit ${propRes.code}): ${summarizeCliError(propRes)}`,
    });
  }

  return rows;
}

function fmtCell(v: number | null, suffix = ""): string {
  return v === null ? "-" : `${v}${suffix}`;
}

function printMarkdown(rows: ReportRow[]): void {
  console.log("| version | scenario | status | boot_ms | fps | traps | mae_pct | diff_path |");
  console.log("|---|---|---|---:|---:|---:|---:|---|");
  for (const r of rows) {
    console.log(
      `| ${r.version} | ${r.scenario} | ${r.status} | ${fmtCell(r.boot_ms)} | ${fmtCell(r.fps)} | ${fmtCell(r.traps)} | ${r.mae_pct === null ? "-" : `${r.mae_pct.toFixed(4)}%`} | ${r.diff_path ?? "-"} |`
    );
  }
  console.log("");
  for (const r of rows) {
    if (r.detail) console.log(`- **${r.version} / ${r.scenario}** (${r.status}, ${r.elapsed_ms} ms): ${r.detail}`);
  }
}

async function main(): Promise<void> {
  const args = process.argv.slice(2);
  let tier: Tier = "fast";
  let versions: McVersion[] = [...DEFAULT_VERSIONS];
  let headless = true;
  let updateSnapshots = false;
  let threshold = DEFAULT_THRESHOLD;
  let seed = CANONICAL_SEED;
  let cases = DEFAULT_PROP_CASES;
  let requireRuntime = false;
  let requireCli = false;
  let strictWorkspace = true;
  let marrowDllArg: string | null = null;
  let marrowExeArg: string | null = null;
  let clotArg: string | null = null;
  let keepTemp = false;
  let asJson = false;
  let dryRun = false;

  for (let i = 0; i < args.length; i++) {
    const a = args[i]!;
    if (a === "-h" || a === "--help") {
      printUsage();
      process.exit(0);
    } else if (a === "--tier") {
      const t = nextArg(args, i++, a) as Tier;
      if (["fast", "full", "unit", "props", "host", "native", "mc"].includes(t)) tier = t;
      else throw new Error(`Unknown tier: ${t}`);
    } else if (a === "--versions") versions = parseVersions(nextArg(args, i++, a));
    else if (a === "--headless") headless = true;
    else if (a === "--no-headless") headless = false;
    else if (a === "--update-snapshots") updateSnapshots = true;
    else if (a === "--threshold") {
      const raw = nextArg(args, i++, a);
      const parsed = Number(raw);
      if (!Number.isFinite(parsed) || parsed < 0 || parsed > 1) {
        throw new Error(`Invalid --threshold value (expected [0, 1]): ${raw}`);
      }
      threshold = parsed;
    } else if (a === "--seed") seed = parseSeed(nextArg(args, i++, a));
    else if (a === "--cases") {
      const raw = nextArg(args, i++, a);
      if (!/^\d+$/.test(raw.trim())) {
        throw new Error(`Invalid --cases value: ${raw}`);
      }
      const parsed = Number.parseInt(raw.trim(), 10);
      if (!Number.isSafeInteger(parsed) || parsed < 1 || parsed > 1_000_000) {
        throw new Error(`Invalid --cases value (expected 1..1000000): ${raw}`);
      }
      cases = parsed;
    } else if (a === "--require-runtime") requireRuntime = true;
    else if (a === "--require-cli") requireCli = true;
    else if (a === "--strict-workspace") strictWorkspace = true;
    else if (a === "--marrow-dll" || a === "--dll") marrowDllArg = nextArg(args, i++, a);
    else if (a === "--marrow-exe") marrowExeArg = nextArg(args, i++, a);
    else if (a === "--clot") clotArg = nextArg(args, i++, a);
    else if (a === "--keep-temp") keepTemp = true;
    else if (a === "--dry-run") dryRun = true;
    else if (a === "--json") asJson = true;
    else throw new Error(`Unknown argument: ${a}`);
  }

  mkdirSync(TEMP_BASE, { recursive: true });
  const javaExe = findJava25(DEFAULT_PRISM_DIR);
  const marrowDll = findMarrowDll(marrowDllArg);
  const marrowExe = findMarrowExe(marrowExeArg);
  const agentJar = join(HOST_BUILD, "marrow-agent.jar");
  const rows: ReportRow[] = [];

  const want = (section: "unit" | "props" | "host" | "snapshot" | "native" | "mc"): boolean => {
    if (tier === "fast" || tier === "full") return true;
    if (tier === "mc") return section === "mc";
    return tier === section;
  };

  if (want("unit")) {
    rows.push(...runUnitSuites(strictWorkspace));
  }

  if (headless && !process.env.MARROW_CAPTURE_AUDIO) {
    process.env.ALSOFT_DRIVERS = "null";
  }

  if (want("props")) {
    rows.push(...runNativePropSuite(marrowExe, seed, cases, requireCli));
  }

  if (want("host")) {
    rows.push(...runHostSelfTest(javaExe));
  }

  if (want("snapshot")) {
    const t0 = performance.now();
    const snapExe = marrowExe;
    if (!snapExe) {
      rows.push({
        version: "core",
        scenario: "snapshot_selftest",
        status: requireCli ? "fail" : "pending_cli",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(performance.now() - t0),
        detail: "marrow CLI binary not found (set --marrow-exe, MARROW_BIN, or build cli)",
      });
    } else if (!existsSync(SNAPSHOTS_DIR)) {
      rows.push({
        version: "core",
        scenario: "snapshot_selftest",
        status: "pending_baseline",
        boot_ms: null,
        fps: null,
        traps: null,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(performance.now() - t0),
        detail: `no golden snapshot directory at ${SNAPSHOTS_DIR}`,
      });
    } else {
      try {
        const proc = Bun.spawnSync(
          [
            snapExe,
            "snapshot",
            "--actual",
            SNAPSHOTS_DIR,
            "--golden",
            SNAPSHOTS_DIR,
            "--max-mae",
            String(threshold),
            "--json",
          ],
          { env: buildSubprocessEnv(), stdout: "pipe", stderr: "pipe" }
        );
        const stdout = Buffer.from(proc.stdout).toString("utf8").trim();
        const stderr = Buffer.from(proc.stderr).toString("utf8").trim();
        const parsed = stdout.length > 0 ? (JSON.parse(stdout) as Record<string, unknown>) : null;
        if (!parsed) {
          throw new Error(`marrow snapshot returned invalid JSON (exit ${proc.exitCode}): ${stderr || "empty output"}`);
        }
        const total = Number(parsed.total ?? 0);
        const passed = Number(parsed.passed ?? 0);
        const failed = Number(parsed.failed ?? 0);
        const ok = proc.exitCode === 0 && parsed.ok === true && failed === 0;
        rows.push({
          version: "core",
          scenario: "snapshot_selftest",
          status: ok ? "pass" : "fail",
          boot_ms: null,
          fps: null,
          traps: 0,
          mae_pct: ok ? 0 : null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: ok
            ? `marrow snapshot verified ${passed}/${total} golden PNG(s) (max_mae=${threshold})`
            : `marrow snapshot failed (${passed}/${total} passed, ${failed} failed, exit ${proc.exitCode}): ${String(parsed.error ?? stderr)}`,
        });
      } catch (e) {
        rows.push({
          version: "core",
          scenario: "snapshot_selftest",
          status: "fail",
          boot_ms: null,
          fps: null,
          traps: null,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: String(e),
        });
      }
    }
  }

  if (want("native")) {
    rows.push(
      ...runNativeFfi({
        javaExe,
        marrowDll,
        marrowExe,
        clotPath: clotArg,
        requireRuntime,
        keepTemp,
      })
    );
  }

  if (want("mc")) {
    const mcRows = await runMcDriver({
      versions,
      headless,
      updateSnapshots,
      threshold,
      width: 1280,
      height: 720,
      timeoutSec: 120,
      dryRun,
      marrowDll,
      marrowExe,
      clotPath: clotArg,
      agentJar,
      javaExe,
      prismDir: DEFAULT_PRISM_DIR,
      requireRuntime: requireRuntime && !dryRun,
      keepTemp,
    });
    rows.push(...mcRows);
  }

  const summary = {
    total: rows.length,
    pass: rows.filter((r) => r.status === "pass").length,
    fail: rows.filter((r) => r.status === "fail").length,
    refused: rows.filter((r) => r.status === "refused").length,
    pending_runtime: rows.filter((r) => r.status === "pending_runtime").length,
    pending_cli: rows.filter((r) => r.status === "pending_cli").length,
    pending_baseline: rows.filter((r) => r.status === "pending_baseline").length,
    pending_standalone_1_7_10: rows.filter((r) => r.status === "pending_standalone_1_7_10").length,
    dry_run: rows.filter((r) => r.status === "dry_run").length,
    skipped: rows.filter((r) => r.status === "skipped").length,
  };

  const seedHex = formatSeedHex(seed);
  const report = {
    schema_version: 1,
    timestamp: new Date().toISOString(),
    tier,
    seed,
    seed_hex: seedHex,
    cases,
    platform: process.platform,
    arch: process.arch,
    bun_version: Bun.version,
    artifacts: {
      marrow_dll: marrowDll,
      marrow_exe: marrowExe,
      agent_jar: existsSync(agentJar) ? agentJar : null,
      clot: clotArg,
      java: javaExe,
    },
    summary,
    rows,
  };

  writeFileSync(REPORT_PATH, JSON.stringify(report, null, 2) + "\n", "utf8");

  if (asJson) {
    console.log(JSON.stringify(report, null, 2));
  } else {
    console.log(`## Marrow E2E Report (tier: ${tier}, seed: ${seedHex})`);
    console.log(
      `pass=${summary.pass} fail=${summary.fail} refused=${summary.refused} dry_run=${summary.dry_run} pending_runtime=${summary.pending_runtime} pending_cli=${summary.pending_cli} skipped=${summary.skipped} | report=${basename(REPORT_PATH)}\n`
    );
    printMarkdown(rows);
  }

  process.exit(summary.fail === 0 && summary.refused === 0 ? 0 : 1);
}

main().catch((err) => {
  const message = err instanceof Error ? err.message : String(err);
  if (process.argv.includes("--json")) {
    console.log(JSON.stringify({ ok: false, error: message }));
  } else {
    console.error(`[e2e] ERROR: ${message}`);
  }
  process.exit(2);
});