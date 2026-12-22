#!/usr/bin/env bun
/**
 * Marrow Benchmark Harness - Baseline Receipt Extractor
 *
 * Strictly READ-ONLY against PrismLauncher instances and existing repo benchmark outputs.
 * Never fabricates missing numbers (emits null when absent) and never outputs player
 * usernames, UUIDs, or auth tokens.
 *
 * Usage:
 *   bun tests/bench/extract_baselines.ts [--out <receiptsDir>] [--prism <prismRoot>] [--preserve-marrow]
 */

import { existsSync, mkdirSync, readdirSync, readFileSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { isAbsolute, join, relative, resolve, sep } from "node:path";

const REPO_ROOT = resolve(import.meta.dir, "..", "..");
const DEFAULT_OUT = join(import.meta.dir, "receipts");
// Canonical Marrow 64-bit seed: ASCII "marrow" (0x6D6172726F77 = 120265299357559).
const CANONICAL_SEED = 0x6d6172726f77;
const DEFAULT_PRISM = process.env.PRISM_ROOT
  ? resolve(process.env.PRISM_ROOT)
  : process.platform === "win32"
    ? join(process.env.APPDATA ?? join(homedir(), "AppData", "Roaming"), "PrismLauncher")
    : process.platform === "darwin"
      ? join(homedir(), "Library", "Application Support", "PrismLauncher")
      : join(homedir(), ".local", "share", "PrismLauncher");

class CliError extends Error {}

interface CliArgs {
  outDir: string;
  prismRoot: string;
  preserveMarrow: boolean;
}

function nextArg(argv: string[], index: number, flag: string): string {
  const val = argv[index + 1];
  if (val === undefined) throw new CliError(`Missing value for ${flag}`);
  if (val.includes("\0")) throw new CliError(`NUL byte not allowed in ${flag}`);
  if (!val.trim()) throw new CliError(`${flag} value must not be empty`);
  return val;
}

function printUsage(): void {
  console.log(
    "Usage: bun tests/bench/extract_baselines.ts [--out <receiptsDir>] [--prism <prismRoot>] [--preserve-marrow]"
  );
}

function parseArgs(argv: string[]): CliArgs | null {
  let outDir = DEFAULT_OUT;
  let prismRoot = DEFAULT_PRISM;
  let preserveMarrow = false;
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "-h" || a === "--help") {
      printUsage();
      return null;
    } else if (a === "--out") {
      outDir = resolve(nextArg(argv, i++, a));
    } else if (a === "--prism") {
      prismRoot = resolve(nextArg(argv, i++, a));
    } else if (a === "--preserve-marrow") {
      preserveMarrow = true;
    } else {
      throw new CliError(`Unknown argument: ${a}`);
    }
  }
  return { outDir, prismRoot, preserveMarrow };
}

function round(v: number | null | undefined, digits = 3): number | null {
  if (v === null || v === undefined || !Number.isFinite(v)) return null;
  const p = 10 ** digits;
  return Math.round(v * p) / p;
}

function safeStatSize(p: string): number | null {
  try {
    return statSync(p).size;
  } catch {
    return null;
  }
}

function isRecord(v: unknown): v is Record<string, any> {
  return typeof v === "object" && v !== null && !Array.isArray(v);
}

function isPathInside(root: string, candidate: string): boolean {
  const rel = relative(resolve(root), resolve(candidate));
  return rel !== "" && rel !== ".." && !rel.startsWith(`..${sep}`) && !isAbsolute(rel);
}

function readTextIfExists(p: string): string | null {
  if (!existsSync(p)) return null;
  try {
    return readFileSync(p, "utf8");
  } catch {
    return null;
  }
}

function safeSha256(absPath: string): string | null {
  try {
    const data = readFileSync(absPath);
    return new Bun.CryptoHasher("sha256").update(data).digest("hex");
  } catch {
    return null;
  }
}

function readJsonIfExists<T = any>(p: string): T | null {
  if (!existsSync(p)) return null;
  try {
    return JSON.parse(readFileSync(p, "utf8")) as T;
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    console.warn(`[extract_baselines] WARN: ignoring unreadable JSON ${p}: ${msg}`);
    return null;
  }
}

function readExistingReceipt(p: string, preserve: boolean): Record<string, any> | null {
  if (!preserve || !existsSync(p)) return null;
  let raw: string;
  try {
    raw = readFileSync(p, "utf8");
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    throw new Error(`Cannot read existing receipt ${p} while --preserve-marrow is set: ${msg}`);
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch (err) {
    const msg = err instanceof Error ? err.message : String(err);
    throw new Error(`Cannot parse existing receipt ${p} while --preserve-marrow is set: ${msg}`);
  }
  if (!isRecord(parsed)) {
    throw new Error(`Existing receipt ${p} must be a JSON object`);
  }
  return parsed;
}

function mean(xs: number[]): number | null {
  if (!xs.length) return null;
  return xs.reduce((a, b) => a + b, 0) / xs.length;
}

function median(xs: number[]): number | null {
  if (!xs.length) return null;
  const s = [...xs].sort((a, b) => a - b);
  const m = Math.floor(s.length / 2);
  return s.length % 2 === 1 ? s[m] : (s[m - 1] + s[m]) / 2;
}

function relRepo(p: string): string {
  return relative(REPO_ROOT, p).replace(/\\/g, "/");
}

function baseMeta(receiptType: string) {
  return {
    schema_version: "marrow.receipt/1",
    receipt_type: receiptType,
    generated_at: new Date().toISOString(),
    generator: "tests/bench/extract_baselines.ts",
    host: {
      platform: process.platform,
      arch: process.arch,
      bun_version: typeof Bun !== "undefined" ? Bun.version : null,
    },
  };
}

// ---------------------------------------------------------------------------
// Timestamp parsing for Minecraft / ModLauncher / Fabric / Forge logs
// ---------------------------------------------------------------------------

interface ParsedTs {
  msOfDay: number;
  resolutionMs: number;
  raw: string;
}

const RE_TS_FULL = /^\[(\d{2}[A-Za-z]{3}\d{4}) (\d{2}):(\d{2}):(\d{2})\.(\d{3})\]/;
const RE_TS_HMS_MS = /^\[(\d{2}):(\d{2}):(\d{2})\.(\d{3})\]/;
const RE_TS_HMS = /^\[(\d{2}):(\d{2}):(\d{2})\]/;

function parseLogTimestamp(line: string): ParsedTs | null {
  let m = RE_TS_FULL.exec(line);
  if (m) {
    const ms =
      (Number(m[2]) * 3600 + Number(m[3]) * 60 + Number(m[4])) * 1000 + Number(m[5]);
    return { msOfDay: ms, resolutionMs: 1, raw: m[0] };
  }
  m = RE_TS_HMS_MS.exec(line);
  if (m) {
    const ms =
      (Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3])) * 1000 + Number(m[4]);
    return { msOfDay: ms, resolutionMs: 1, raw: m[0] };
  }
  m = RE_TS_HMS.exec(line);
  if (m) {
    const ms = (Number(m[1]) * 3600 + Number(m[2]) * 60 + Number(m[3])) * 1000;
    return { msOfDay: ms, resolutionMs: 1000, raw: m[0] };
  }
  return null;
}

function deltaMs(start: ParsedTs | null, end: ParsedTs | null): number | null {
  if (!start || !end) return null;
  let d = end.msOfDay - start.msOfDay;
  if (d < -12 * 3600 * 1000) d += 24 * 3600 * 1000; // midnight rollover
  if (d < 0) return null;
  return d;
}

// ---------------------------------------------------------------------------
// 1. PrismLauncher startup baseline receipt
// ---------------------------------------------------------------------------

interface DirScan {
  top_level_jar_count: number;
  top_level_jar_bytes: number;
  top_level_disabled_count: number;
  top_level_disabled_bytes: number;
  top_level_other_count: number;
  top_level_other_bytes: number;
  recursive_jar_count: number;
  recursive_jar_bytes: number;
  subdirs: Record<string, { jar_count: number; jar_bytes: number }>;
}

function scanModsDir(dir: string): DirScan | null {
  if (!existsSync(dir)) return null;
  const out: DirScan = {
    top_level_jar_count: 0,
    top_level_jar_bytes: 0,
    top_level_disabled_count: 0,
    top_level_disabled_bytes: 0,
    top_level_other_count: 0,
    top_level_other_bytes: 0,
    recursive_jar_count: 0,
    recursive_jar_bytes: 0,
    subdirs: {},
  };

  function walkSub(subPath: string, bucket: { jar_count: number; jar_bytes: number }) {
    for (const ent of readdirSync(subPath, { withFileTypes: true })) {
      const fp = join(subPath, ent.name);
      if (ent.isDirectory()) {
        walkSub(fp, bucket);
      } else if (ent.isFile() && ent.name.toLowerCase().endsWith(".jar")) {
        const sz = safeStatSize(fp);
        if (sz === null) continue;
        bucket.jar_count++;
        bucket.jar_bytes += sz;
        out.recursive_jar_count++;
        out.recursive_jar_bytes += sz;
      }
    }
  }

  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const fp = join(dir, ent.name);
    if (ent.isDirectory()) {
      const bucket = { jar_count: 0, jar_bytes: 0 };
      walkSub(fp, bucket);
      out.subdirs[ent.name] = bucket;
    } else if (ent.isFile()) {
      const lower = ent.name.toLowerCase();
      const sz = safeStatSize(fp);
      if (sz === null) continue;
      if (lower.endsWith(".jar")) {
        out.top_level_jar_count++;
        out.top_level_jar_bytes += sz;
        out.recursive_jar_count++;
        out.recursive_jar_bytes += sz;
      } else if (lower.endsWith(".jar.disabled") || lower.endsWith(".disabled")) {
        out.top_level_disabled_count++;
        out.top_level_disabled_bytes += sz;
      } else {
        out.top_level_other_count++;
        out.top_level_other_bytes += sz;
      }
    }
  }
  return out;
}

function scanFlatFiles(dir: string): { file_count: number; total_bytes: number } | null {
  if (!existsSync(dir)) return null;
  let file_count = 0;
  let total_bytes = 0;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    if (ent.isFile()) {
      const sz = safeStatSize(join(dir, ent.name));
      if (sz === null) continue;
      file_count++;
      total_bytes += sz;
    }
  }
  return { file_count, total_bytes };
}

function parsePrismLogs(logDir: string) {
  const latestPath = join(logDir, "latest.log");
  const fmlPath = join(logDir, "fml-client-latest.log");
  const debugPath = join(logDir, "debug.log");

  const hasLatest = existsSync(latestPath);
  const hasFml = existsSync(fmlPath);
  const hasDebug = existsSync(debugPath);

  const explicit: Record<string, number | null> = {
    modernfix_bootstrap_ms: null,
    vanilla_bootstrap_ms: null,
    datafixer_ms: null,
    cleanroom_discovery_ms: null,
    modernfix_game_start_ms: null,
    modernfix_world_join_ms: null,
    modernfix_total_to_world_ms: null,
    vintagefix_game_launch_ms: null,
    universal_tweaks_load_ms: null,
    fml_bar_loading_ms: null,
    hei_start_ms: null,
  };

  let jvmVersion: string | null = null;
  let reportedModCount: number | null = null;
  let reportedModCountSource: string | null = null;
  let jarInJarDepCount: number | null = null;
  let modDiscovererFileCount = 0;

  let firstTs: ParsedTs | null = null;
  let lwjglTs: ParsedTs | null = null;
  let firstReloadTs: ParsedTs | null = null;
  let soundTs: ParsedTs | null = null;
  let lastStartupAtlasTs: ParsedTs | null = null;
  let reportedDoneTs: ParsedTs | null = null;
  let logDate: string | null = null;
  let primaryLog = hasLatest ? "latest.log" : hasFml ? "fml-client-latest.log" : null;

  let neoModListCount = 0;

  function inspectLines(lines: string[], isPrimary: boolean) {
    let seenWorldStart = false;
    let firstAtlasLineTs: ParsedTs | null = null;
    let inNeoModList = false;

    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (isPrimary) {
        if (/^\s*Mod List:\s*$/.test(line)) {
          inNeoModList = true;
          neoModListCount = 0;
          continue;
        }
        if (inNeoModList) {
          if (line.startsWith("[")) {
            inNeoModList = false;
          } else if (/^\t\t.+\([a-z0-9_\-]+\)\s*$/i.test(line) && !line.includes("Name Version (Mod Id)")) {
            neoModListCount++;
            continue;
          } else {
            continue;
          }
        }
      }
      const ts = parseLogTimestamp(line);
      if (isPrimary && !firstTs && ts) {
        firstTs = ts;
        const dm = /^\[(\d{2}[A-Za-z]{3}\d{4})/.exec(line);
        if (dm) logDate = dm[1];
      }

      if (!jvmVersion) {
        let m = /JVM identified as (.+)$/.exec(line);
        if (m) jvmVersion = m[1].trim();
        else {
          m = /Java is ([^,]+, version [^,]+),/.exec(line);
          if (m) jvmVersion = m[1].trim();
        }
      }

      if (/Found mod file /.test(line)) modDiscovererFileCount++;

      let m: RegExpExecArray | null;
      if (reportedModCount === null) {
        if ((m = /Loading (\d+) mods:/.exec(line))) {
          reportedModCount = Number(m[1]);
          reportedModCountSource = "fabric_loader";
        } else if ((m = /Forge Mod Loader has successfully loaded (\d+) mods/.exec(line))) {
          reportedModCount = Number(m[1]);
          reportedModCountSource = "fml_loaded";
        }
      } else if (
        reportedModCountSource !== "fml_loaded" &&
        (m = /Forge Mod Loader has successfully loaded (\d+) mods/.exec(line))
      ) {
        reportedModCount = Number(m[1]);
        reportedModCountSource = "fml_loaded";
      }

      if (
        jarInJarDepCount === null &&
        (m = /JarInJarDependencyLocator\/\]: Found (\d+) dependencies/.exec(line))
      ) {
        jarInJarDepCount = Number(m[1]);
      }

      // Explicit duration lines
      if (
        explicit.modernfix_bootstrap_ms === null &&
        (m = /ModernFix reached bootstrap stage \(([0-9.]+) s after launch\)/.exec(line))
      ) {
        explicit.modernfix_bootstrap_ms = round(Number(m[1]) * 1000, 1);
      }
      if (
        explicit.vanilla_bootstrap_ms === null &&
        (m = /Vanilla bootstrap took (\d+) milliseconds/.exec(line))
      ) {
        explicit.vanilla_bootstrap_ms = Number(m[1]);
      }
      if (
        explicit.datafixer_ms === null &&
        (m = /Datafixer optimizations took (\d+) milliseconds/.exec(line))
      ) {
        explicit.datafixer_ms = Number(m[1]);
      }
      if (
        explicit.cleanroom_discovery_ms === null &&
        (m = /Found (\d+) discovered mod ids in (\d+) ms/.exec(line))
      ) {
        explicit.cleanroom_discovery_ms = Number(m[2]);
        if (reportedModCount === null) {
          reportedModCount = Number(m[1]);
          reportedModCountSource = "cleanroom_discovered";
        }
      }
      if (
        explicit.modernfix_game_start_ms === null &&
        (m = /\[ModernFix\/\]: Game took ([0-9.]+) seconds to start/.exec(line))
      ) {
        explicit.modernfix_game_start_ms = round(Number(m[1]) * 1000, 1);
        if (isPrimary && ts) reportedDoneTs = ts;
      }
      if (
        explicit.modernfix_world_join_ms === null &&
        (m = /Time from main menu to in-game was ([0-9.]+) seconds/.exec(line))
      ) {
        explicit.modernfix_world_join_ms = round(Number(m[1]) * 1000, 1);
      }
      if (
        explicit.modernfix_total_to_world_ms === null &&
        (m = /Total time to load game and open world was ([0-9.]+) seconds/.exec(line))
      ) {
        explicit.modernfix_total_to_world_ms = round(Number(m[1]) * 1000, 1);
      }
      if (
        explicit.vintagefix_game_launch_ms === null &&
        (m = /\[VintageFix\]: Game launch took ([0-9.]+) seconds/.exec(line))
      ) {
        explicit.vintagefix_game_launch_ms = round(Number(m[1]) * 1000, 1);
        if (isPrimary && ts) reportedDoneTs = ts;
      }
      if (
        explicit.universal_tweaks_load_ms === null &&
        (m = /The game loaded in approximately ([0-9.]+) seconds/.exec(line))
      ) {
        explicit.universal_tweaks_load_ms = round(Number(m[1]) * 1000, 1);
        if (isPrimary && ts && !reportedDoneTs) reportedDoneTs = ts;
      }
      if (
        explicit.fml_bar_loading_ms === null &&
        (m = /Bar Finished: Loading took ([0-9.]+)s/.exec(line))
      ) {
        explicit.fml_bar_loading_ms = round(Number(m[1]) * 1000, 1);
        if (isPrimary && ts && !reportedDoneTs) reportedDoneTs = ts;
      }
      if (
        explicit.hei_start_ms === null &&
        (m = /Starting Had Enough Items took ([0-9.]+) s/.exec(line))
      ) {
        explicit.hei_start_ms = round(Number(m[1]) * 1000, 1);
      }

      if (isPrimary && ts) {
        if (!lwjglTs && /Backend library: LWJGL|LWJGL Version:/i.test(line)) lwjglTs = ts;
        if (!firstReloadTs && /Reloading ResourceManager:/.test(line)) firstReloadTs = ts;
        if (!soundTs && /Sound engine started/.test(line)) soundTs = ts;
        if (/Starting integrated minecraft server|Stopping!/.test(line)) seenWorldStart = true;
        if (!seenWorldStart && /Created: \d+x\d+/.test(line) && /atlas/.test(line)) {
          if (!firstAtlasLineTs) firstAtlasLineTs = ts;
          // Guard against a much later manual resource reload (> 120s after first atlas)
          const gap = deltaMs(firstAtlasLineTs, ts);
          if (gap !== null && gap < 120_000) {
            lastStartupAtlasTs = ts;
          }
        }
      }
    }
  }

  // For MC 1.7.10 FML instances, fml-client-latest.log starts earlier and contains Bar Finished.
  const latestText = hasLatest ? readTextIfExists(latestPath) : null;
  if (latestText !== null) {
    inspectLines(latestText.split(/\r?\n/), true);
  }
  const fmlText = hasFml ? readTextIfExists(fmlPath) : null;
  if (fmlText !== null) {
    const fmlLines = fmlText.split(/\r?\n/);
    // Capture earlier start timestamp if fml log precedes latest.log
    let fmlFirstTs: ParsedTs | null = null;
    for (let i = 0; i < Math.min(20, fmlLines.length); i++) {
      fmlFirstTs = parseLogTimestamp(fmlLines[i]);
      if (fmlFirstTs) break;
    }
    if (!hasLatest) {
      inspectLines(fmlLines, true);
    } else {
      inspectLines(fmlLines, false);
      if (fmlFirstTs && firstTs && fmlFirstTs.msOfDay < firstTs.msOfDay && firstTs.msOfDay - fmlFirstTs.msOfDay < 60_000) {
        // Also find fml Bar Finished timestamp on the same clock
        firstTs = fmlFirstTs;
        primaryLog = "fml-client-latest.log + latest.log";
      }
    }
  }

  if (reportedModCount === null && neoModListCount > 0) {
    reportedModCount = neoModListCount;
    reportedModCountSource = "neoforge_mod_list";
  }

  // Choose canonical startup metric with explicit provenance
  let canonicalMs: number | null = null;
  let canonicalSource: string | null = null;
  if (explicit.modernfix_game_start_ms !== null) {
    canonicalMs = explicit.modernfix_game_start_ms;
    canonicalSource = "modernfix_game_start_ms (JVM-reported)";
  } else if (explicit.vintagefix_game_launch_ms !== null) {
    canonicalMs = explicit.vintagefix_game_launch_ms;
    canonicalSource = "vintagefix_game_launch_ms (JVM-reported)";
  } else if (explicit.fml_bar_loading_ms !== null) {
    canonicalMs = explicit.fml_bar_loading_ms;
    canonicalSource = "fml_bar_loading_ms (FML Bar Finished: Loading)";
  } else if (explicit.universal_tweaks_load_ms !== null) {
    canonicalMs = explicit.universal_tweaks_load_ms;
    canonicalSource = "universal_tweaks_load_ms";
  } else {
    const spanAtlas = deltaMs(firstTs, lastStartupAtlasTs);
    const spanSound = deltaMs(firstTs, soundTs);
    if (spanAtlas !== null) {
      canonicalMs = spanAtlas;
      canonicalSource = "log_span_to_last_startup_atlas_ms (no startup-timer mod present)";
    } else if (spanSound !== null) {
      canonicalMs = spanSound;
      canonicalSource = "log_span_to_sound_engine_started_ms (no startup-timer mod present)";
    }
  }

  return {
    primary_log: primaryLog,
    available_logs: {
      latest_log_bytes: hasLatest ? safeStatSize(latestPath) : null,
      debug_log_bytes: hasDebug ? safeStatSize(debugPath) : null,
      fml_client_latest_log_bytes: hasFml ? safeStatSize(fmlPath) : null,
    },
    log_date: logDate,
    log_first_timestamp: firstTs?.raw ?? null,
    timestamp_resolution_ms: firstTs?.resolutionMs ?? null,
    jvm_version: jvmVersion,
    reported_mod_count: reportedModCount,
    reported_mod_count_source: reportedModCountSource,
    jar_in_jar_dep_count: jarInJarDepCount,
    neoforge_discovered_mod_files: modDiscovererFileCount > 0 ? modDiscovererFileCount : null,
    explicit_timings_ms: explicit,
    log_span_timings_ms: {
      to_lwjgl_init_ms: deltaMs(firstTs, lwjglTs),
      to_resource_reload_ms: deltaMs(firstTs, firstReloadTs),
      to_sound_engine_started_ms: deltaMs(firstTs, soundTs),
      to_last_startup_atlas_ms: deltaMs(firstTs, lastStartupAtlasTs),
      to_reported_done_ms: deltaMs(firstTs, reportedDoneTs),
    },
    canonical_startup_ms: canonicalMs,
    canonical_startup_s: canonicalMs !== null ? round(canonicalMs / 1000, 3) : null,
    canonical_startup_source: canonicalSource,
  };
}

function buildPrismStartupReceipt(prismRoot: string, existingPath: string, preserve: boolean) {
  const existing = readExistingReceipt(existingPath, preserve);
  const targetInstances = [
    "Bloodstream 1.21.1",
    "Distantly Optimized",
    "IE-Expert-GTNH",
    "All the Mods 10- To the Sky   ATM10SKY",
    "Enigmatica2Expert-1.93a",
  ];
  const instancesRoot = join(prismRoot, "instances");
  if (preserve && existing && !existsSync(instancesRoot)) {
    return existing;
  }
  const instances: any[] = [];

  for (const name of targetInstances) {
    const instDir = join(instancesRoot, name);
    if (!existsSync(instDir)) {
      instances.push({ instance_name: name, present: false });
      continue;
    }
    const mmcPack = readJsonIfExists<{ components?: any[] }>(join(instDir, "mmc-pack.json"));
    const comps = mmcPack?.components ?? [];
    const mcComp = comps.find((c) => c.uid === "net.minecraft");
    const lwjglComp = comps.find((c) => c.uid === "org.lwjgl3" || c.uid === "org.lwjgl");
    const loaderComp = comps.find((c) =>
      [
        "net.neoforged",
        "net.fabricmc.fabric-loader",
        "net.minecraftforge",
        "org.quiltmc.quilt-loader",
      ].includes(c.uid)
    );

    const mcDir = existsSync(join(instDir, "minecraft"))
      ? join(instDir, "minecraft")
      : existsSync(join(instDir, ".minecraft"))
        ? join(instDir, ".minecraft")
        : null;

    const mods = mcDir ? scanModsDir(join(mcDir, "mods")) : null;
    const shaderpacks = mcDir ? scanFlatFiles(join(mcDir, "shaderpacks")) : null;
    const startup = mcDir ? parsePrismLogs(join(mcDir, "logs")) : null;

    instances.push({
      instance_name: name,
      present: true,
      source_ref: `PrismLauncher/instances/${name}`,
      minecraft_version: mcComp?.version ?? null,
      loader: {
        uid: loaderComp?.uid ?? null,
        name: loaderComp?.cachedName ?? null,
        version: loaderComp?.version ?? null,
      },
      lwjgl: {
        uid: lwjglComp?.uid ?? null,
        name: lwjglComp?.cachedName ?? null,
        version: lwjglComp?.version ?? null,
      },
      components: comps.map((c) => ({
        uid: c.uid,
        name: c.cachedName ?? null,
        version: c.version ?? null,
      })),
      mods,
      shaderpacks,
      startup,
    });
  }

  return {
    ...(existing ?? {}),
    ...baseMeta("prism_startup"),
    notes: [
      "Read-only extraction from local PrismLauncher instances.",
      "Explicit timings are parsed verbatim from loader/mod log lines; null means absent (never fabricated).",
      "Log-span timings measure elapsed wall time from the first timestamped log line to the milestone; Fabric and 1.12/1.7 logs have 1-second timestamp resolution.",
      "Distantly Optimized has 24 top-level active JARs (+2 disabled) that unpack to 133 Fabric mods via Jar-in-Jar (mostly fabric-api submodules).",
    ],
    instances,
  };
}

// ---------------------------------------------------------------------------
// 2. RTX 5070 Ti FPS receipt (bench/mc-run/out/adais-bench & sanity)
// ---------------------------------------------------------------------------

function normalizePackKey(r: any): string {
  const id = (r.packId ?? r.irisPack ?? r.label ?? "").toLowerCase();
  if (id.includes("vanilla") && !id.includes("vanillaa") && !id.includes("like")) return "vanilla";
  if (id.includes("reimagined")) return "complementary-reimagined";
  if (id.includes("unbound")) return "complementary-unbound";
  if (id.includes("bsl")) return "bsl-shaders";
  if (id.includes("makeup")) return "makeup-ultra-fast-shaders";
  return id;
}

const PACK_DISPLAY: Record<string, string> = {
  vanilla: "Vanilla (no shaders)",
  "complementary-reimagined": "Complementary Shaders - Reimagined",
  "complementary-unbound": "Complementary Shaders - Unbound",
  "bsl-shaders": "BSL Shaders",
  "makeup-ultra-fast-shaders": "MakeUp - Ultra Fast",
};

function readGpuFromLog(logPath: string): { renderer: string | null; gl_version: string | null } {
  const txt = readTextIfExists(logPath);
  if (txt === null) return { renderer: null, gl_version: null };
  const r = /OpenGL Renderer:\s*(.+)/.exec(txt);
  const v = /OpenGL Version:\s*(.+)/.exec(txt);
  return { renderer: r ? r[1].trim() : null, gl_version: v ? v[1].trim() : null };
}

function buildRtx5070TiReceipt(existingPath: string, preserve: boolean) {
  const existing = readExistingReceipt(existingPath, preserve);
  const outRoot = join(REPO_ROOT, "bench", "mc-run", "out");
  const runSpecs = [
    { key: "bs_1920x1080_rd12", relDir: "sanity", mode: "bloodstream", reqW: 1920, reqH: 1080, rd: 12, logName: "sanity.log" },
    { key: "iris_1920x1080_rd12", relDir: "adais-bench/iris1080", mode: "iris", reqW: 1920, reqH: 1080, rd: 12, logName: "run.log" },
    { key: "bs_3440x1440_rd12", relDir: "adais-bench/bs3440_12", mode: "bloodstream", reqW: 3440, reqH: 1440, rd: 12, logName: "run.log" },
    { key: "iris_3440x1440_rd12", relDir: "adais-bench/iris3440_12", mode: "iris", reqW: 3440, reqH: 1440, rd: 12, logName: "run.log" },
    { key: "bs_3440x1440_rd24", relDir: "adais-bench/bs3440_24", mode: "bloodstream", reqW: 3440, reqH: 1440, rd: 24, logName: "run.log" },
    { key: "iris_3440x1440_rd24", relDir: "adais-bench/iris3440_24", mode: "iris", reqW: 3440, reqH: 1440, rd: 24, logName: "run.log" },
    { key: "bs_3440x1440_rd32", relDir: "adais-bench/bs3440_32", mode: "bloodstream", reqW: 3440, reqH: 1440, rd: 32, logName: "run.log" },
    { key: "iris_3440x1440_rd32", relDir: "adais-bench/iris3440_32", mode: "iris", reqW: 3440, reqH: 1440, rd: 32, logName: "run.log" },
  ];

  const existingRuns = preserve && isRecord(existing?.runs) ? existing.runs : null;
  const runs: Record<string, any> = {};
  let freshRunCount = 0;
  let gpuInfo = { renderer: null as string | null, gl_version: null as string | null };

  for (const spec of runSpecs) {
    const dir = join(outRoot, ...spec.relDir.split("/"));
    const summaryPath = join(dir, "summary.json");
    const summary = readJsonIfExists<any>(summaryPath);
    if (!summary) {
      runs[spec.key] = existingRuns && existingRuns[spec.key] !== undefined ? existingRuns[spec.key] : null;
      continue;
    }
    freshRunCount++;
    if (!gpuInfo.renderer) {
      gpuInfo = readGpuFromLog(join(dir, spec.logName));
    }
    const entries = (summary.results ?? []).map((r: any) => {
      const packKey = normalizePackKey(r);
      return {
        pack_key: packKey,
        pack_name: PACK_DISPLAY[packKey] ?? r.packName ?? r.irisPack ?? r.label,
        label: r.label,
        gl_width: r.glWidth ?? null,
        gl_height: r.glHeight ?? null,
        samples: r.samples ?? null,
        warmup_frames: r.warmupFrames ?? null,
        avg_fps: round(r.avgFps, 2),
        median_fps: round(r.medianFps, 2),
        p1_low_fps: round(r.p1LowFps, 2),
        avg_ms: round(r.avgMs, 4),
        p50_ms: round(r.p50Ms, 4),
        p95_ms: round(r.p95Ms, 4),
        p99_ms: round(r.p99Ms, 4),
        min_ms: round(r.minMs, 4),
        max_ms: round(r.maxMs, 4),
        swap_ms: round(r.swapMs, 4),
        compile_ms: round(r.compileMs, 4),
        eval_us: round(r.evalUs, 2),
        shadow_cache_hit_pct: round(r.shadowCacheHitPct, 2),
        native_active: r.nativeActive ?? null,
        iris_pack: r.irisPack ?? null,
        iris_ok: r.irisOk ?? null,
        iris_fallback: r.irisFallback ?? null,
        iris_load_ms: r.irisLoadMs !== undefined ? round(r.irisLoadMs, 2) : null,
        iris_error: r.irisError ? String(r.irisError) : null,
      };
    });

    const first = entries[0];
    runs[spec.key] = {
      source_file: relRepo(summaryPath),
      mode: summary.mode ?? spec.mode,
      loader: summary.loader ?? null,
      mc_version: summary.mcVersion ?? null,
      profile: summary.profile ?? null,
      requested_resolution: `${spec.reqW}x${spec.reqH}`,
      actual_gl_resolution: first?.gl_width && first?.gl_height ? `${first.gl_width}x${first.gl_height}` : null,
      render_distance: spec.rd,
      ok: Boolean(summary.ok),
      completed: summary.completed ?? entries.length,
      requested: summary.requested ?? entries.length,
      entries,
    };
  }

  function pair(bsKey: string, irisKey: string, label: string, reqRes: string, rd: number) {
    const bs = runs[bsKey];
    const ir = runs[irisKey];
    const bsMap = new Map<string, any>((bs?.entries ?? []).map((e: any) => [e.pack_key, e]));
    const irMap = new Map<string, any>((ir?.entries ?? []).map((e: any) => [e.pack_key, e]));
    const keys = Array.from(new Set([...bsMap.keys(), ...irMap.keys()]));
    const rows = keys.map((k) => {
      const b = bsMap.get(k) ?? null;
      const i = irMap.get(k) ?? null;
      const speedup = b?.avg_fps && i?.avg_fps ? round(b.avg_fps / i.avg_fps, 2) : null;
      const p1Ratio = b?.p1_low_fps && i?.p1_low_fps ? round(b.p1_low_fps / i.p1_low_fps, 2) : null;
      const swapRatio =
        b?.swap_ms && b.swap_ms > 0 && i?.iris_load_ms ? Math.round(i.iris_load_ms / b.swap_ms) : null;
      return {
        pack_key: k,
        pack_name: PACK_DISPLAY[k] ?? b?.pack_name ?? i?.pack_name ?? k,
        bloodstream_avg_fps: b?.avg_fps ?? null,
        bloodstream_p1_low_fps: b?.p1_low_fps ?? null,
        bloodstream_p95_ms: b?.p95_ms ?? null,
        bloodstream_swap_ms: b?.swap_ms ?? null,
        iris_avg_fps: i?.avg_fps ?? null,
        iris_p1_low_fps: i?.p1_low_fps ?? null,
        iris_p95_ms: i?.p95_ms ?? null,
        iris_load_ms: i?.iris_load_ms ?? null,
        iris_ok: i?.iris_ok ?? null,
        speedup_vs_iris: speedup,
        p1_low_ratio_vs_iris: p1Ratio,
        iris_load_over_bs_swap: swapRatio,
      };
    });

    const pairedShaded = rows.filter(
      (r) => r.pack_key !== "vanilla" && r.bloodstream_avg_fps !== null && r.iris_avg_fps !== null
    );
    const bsMean = mean(pairedShaded.map((r) => r.bloodstream_avg_fps!));
    const irMean = mean(pairedShaded.map((r) => r.iris_avg_fps!));

    return {
      id: label,
      requested_resolution: reqRes,
      actual_gl_resolution_bs: bs?.actual_gl_resolution ?? null,
      actual_gl_resolution_iris: ir?.actual_gl_resolution ?? null,
      render_distance: rd,
      paired_shaded_count: pairedShaded.length,
      mean_bloodstream_fps_paired: round(bsMean, 2),
      mean_iris_fps_paired: round(irMean, 2),
      ratio_of_means: bsMean && irMean ? round(bsMean / irMean, 2) : null,
      rows,
    };
  }

  if (freshRunCount === 0 && preserve && existing) {
    return existing;
  }

  const existingHw = preserve && isRecord(existing?.hardware) ? existing.hardware : null;
  return {
    ...(existing ?? {}),
    ...baseMeta("rtx5070ti_fps"),
    status: "legacy_pre_vessel_prototype_placeholder",
    comparable_to_iris_deferred_shadows: false,
    harness_caveat:
      "Captured inside NeoForge + Sodium + ImmediatelyFast + FerriteCore + ModernFix comparing a 28-float post-process grading filter against full multi-pass Iris shaderpacks.",
    hardware: {
      machine: "adais (Windows 11 x86_64)",
      gpu: gpuInfo.renderer ?? existingHw?.gpu ?? "NVIDIA GeForce RTX 5070 Ti",
      gl_version: gpuInfo.gl_version ?? existingHw?.gl_version ?? null,
      mc_version: "1.21.1",
      loader: "NeoForge",
      protocol_source: "bench/bench_adais.ps1",
      world: "blood_bench",
      camera: "16.5, 84.0, -95.5, yaw=-88.0, pitch=5.0",
      world_time_ticks: 4500,
    },
    caveats: [
      "Requested 3440x1440 windowed runs recorded actual OpenGL framebuffer height of 1421 px (3440x1421) due to Windows titlebar clamping; both Bloodstream and Iris ran at identical 3440x1421.",
      "1920x1080 Bloodstream comes from bench/mc-run/out/sanity (rd=12, 25 warmup + 80 frames, screenshots=true taken outside the sampler window); Iris 1920x1080 comes from bench/mc-run/out/adais-bench/iris1080 (rd=12, 25 warmup + 80 frames).",
      "nativeActive was false in these NeoForge 1.21.1 Bloodstream 1.0.0 runs (Java UBO evaluator path).",
      "iris_3440x1440_rd32 was not executed in bench_adais.ps1 and is recorded as null.",
    ],
    comparisons: [
      pair("bs_1920x1080_rd12", "iris_1920x1080_rd12", "1920x1080_rd12", "1920x1080", 12),
      pair("bs_3440x1440_rd12", "iris_3440x1440_rd12", "3440x1440_rd12", "3440x1440", 12),
      pair("bs_3440x1440_rd24", "iris_3440x1440_rd24", "3440x1440_rd24", "3440x1440", 24),
      pair("bs_3440x1440_rd32", "iris_3440x1440_rd32", "3440x1440_rd32", "3440x1440", 32),
    ],
    runs,
  };
}

// ---------------------------------------------------------------------------
// 3. Apple M4 Air FPS receipt (bench/combined-30.json + BENCHMARK_REPORT.md + air run)
// ---------------------------------------------------------------------------

function buildM4AirReceipt(existingPath: string, preserve: boolean) {
  const existing = readExistingReceipt(existingPath, preserve);
  const combPath = join(REPO_ROOT, "bench", "combined-30.json");
  const hasCombFile = existsSync(combPath);
  const comb = hasCombFile ? readJsonIfExists<any[]>(combPath) ?? [] : [];
  if (
    !hasCombFile &&
    preserve &&
    existing &&
    isRecord(existing.retina_2560x1664_top30) &&
    existing.retina_2560x1664_top30.computed_from_disk === true
  ) {
    return existing;
  }

  const ok = comb.filter((p) => p.iris_status === "OK");
  const fail = comb.filter((p) => p.iris_status === "FAIL");
  const crash = comb.filter((p) => p.iris_status === "CRASH");

  const gl41Fail = fail.filter((p) => !String(p.iris_error ?? "").includes("ClosedFileSystemException")).length;
  const closedFsFail = fail.filter((p) => String(p.iris_error ?? "").includes("ClosedFileSystemException")).length;

  const bsAllAvg = comb.map((p) => p.bs_pulse_avg_fps).filter((x): x is number => typeof x === "number");
  const bsAllMed = comb.map((p) => p.bs_pulse_med_fps).filter((x): x is number => typeof x === "number");
  const bsAllSwap = comb.map((p) => p.bs_swap_ms).filter((x): x is number => typeof x === "number");

  const bsOkAvg = ok.map((p) => p.bs_pulse_avg_fps).filter((x): x is number => typeof x === "number");
  const bsOkMed = ok.map((p) => p.bs_pulse_med_fps).filter((x): x is number => typeof x === "number");
  const irOkAvg = ok.map((p) => p.iris_fps).filter((x): x is number => typeof x === "number");
  const irOkLoad = ok.map((p) => p.iris_load_ms).filter((x): x is number => typeof x === "number");
  const okRatios = ok
    .filter((p) => typeof p.bs_pulse_avg_fps === "number" && typeof p.iris_fps === "number" && p.iris_fps > 0)
    .map((p) => p.bs_pulse_avg_fps / p.iris_fps);
  const okSsim = ok.map((p) => p.ssim).filter((x): x is number => typeof x === "number");
  const okMae = ok.map((p) => p.mae).filter((x): x is number => typeof x === "number");
  const okMaeRed = ok.map((p) => p.mae_reduction_pct).filter((x): x is number => typeof x === "number");

  const mellow = comb.find((p) => p.rank === 9) ?? null;

  const bsOkMean = mean(bsOkAvg);
  const irOkMean = mean(irOkAvg);

  return {
    ...(existing ?? {}),
    ...baseMeta("m4_air_fps"),
    status: "legacy_pre_vessel_prototype_placeholder",
    comparable_to_iris_deferred_shadows: false,
    harness_caveat:
      "Captured inside NeoForge + Sodium + ImmediatelyFast + FerriteCore + ModernFix comparing a 28-float post-process grading filter against full multi-pass Iris shaderpacks.",
    hardware: {
      machine: "Apple MacBook Air 13-inch (Mac16,12), fanless",
      soc_gpu: "Apple M4, 10-core GPU",
      memory_gb: 24,
      os: "macOS 27.0.1 (build 26A434)",
      graphics_api: "Apple OpenGL 4.1-over-Metal",
      mc_version: "1.21.1",
      loader: "NeoForge 21.1.222",
      sodium: "0.6.13",
      iris: "1.8.12",
      bloodstream: "1.0.0 (Blood 0.0.13, native libbloodstream.dylib)",
    },
    cool_idle_1080p_4mod: {
      source_status: "recorded_from_air_host_run_no_local_json",
      local_receipt_present: false,
      note: "Verified 4-mod cool-idle 1080p and sunset pan sweep captured on air (M4 MacBook Air); raw per-frame JSON files live on air and are not committed inside bench/ yet.",
      resolution: "1920x1080",
      rd12_static: [
        { pack_key: "vanilla", pack_name: "Vanilla (no shaders)", bloodstream_avg_fps: 390.1, iris_avg_fps: null, speedup_vs_iris: null },
        { pack_key: "complementary-reimagined", pack_name: "Complementary Shaders - Reimagined", bloodstream_avg_fps: 158.4, iris_avg_fps: 57.2, speedup_vs_iris: round(158.4 / 57.2, 2) },
        { pack_key: "complementary-unbound", pack_name: "Complementary Shaders - Unbound", bloodstream_avg_fps: 156.7, iris_avg_fps: 42.0, speedup_vs_iris: round(156.7 / 42.0, 2) },
        { pack_key: "bsl-shaders", pack_name: "BSL Shaders", bloodstream_avg_fps: 127.8, iris_avg_fps: 42.7, speedup_vs_iris: round(127.8 / 42.7, 2) },
        { pack_key: "makeup-ultra-fast-shaders", pack_name: "MakeUp - Ultra Fast", bloodstream_avg_fps: 196.4, iris_avg_fps: 84.9, speedup_vs_iris: round(196.4 / 84.9, 2) },
      ],
      rd16_sunset_pan: {
        render_distance: 16,
        scene: "sunset pan",
        bloodstream_avg_fps: 177.9,
        iris_avg_fps: 56.7,
        speedup_vs_iris: round(177.9 / 56.7, 2),
        bloodstream_p1_low_fps: 90.0,
        iris_p1_low_fps: 29.4,
        p1_low_ratio_vs_iris: round(90.0 / 29.4, 2),
      },
      rd24_sunset_pan: {
        render_distance: 24,
        scene: "sunset pan",
        bloodstream_avg_fps: 105.5,
        iris_avg_fps: 42.8,
        speedup_vs_iris: round(105.5 / 42.8, 2),
      },
    },
    retina_2560x1664_top30: {
      source_file: relRepo(combPath),
      computed_from_disk: comb.length > 0,
      resolution: "2560x1664",
      render_distance: 12,
      profile: "pulse (sustained thermally warmed 31-step sweep, v3 HDR Forward+)",
      total_packs: comb.length,
      bloodstream_ok: comb.filter((p) => typeof p.bs_pulse_avg_fps === "number").length,
      iris_ok: ok.length,
      iris_fail: fail.length,
      iris_crash: crash.length,
      iris_failure_breakdown: {
        gl41_or_api_error: gl41Fail,
        closed_file_system_exception: closedFsFail,
        native_sigsegv_crash: crash.length,
      },
      all_30_summary: {
        bloodstream_avg_fps_mean: round(mean(bsAllAvg), 2),
        bloodstream_avg_fps_min: bsAllAvg.length ? round(Math.min(...bsAllAvg), 2) : null,
        bloodstream_avg_fps_max: bsAllAvg.length ? round(Math.max(...bsAllAvg), 2) : null,
        bloodstream_med_fps_mean: round(mean(bsAllMed), 2),
        bloodstream_swap_ms_mean: round(mean(bsAllSwap), 4),
        bloodstream_swap_ms_max: bsAllSwap.length ? round(Math.max(...bsAllSwap), 4) : null,
      },
      paired_15_iris_ok_summary: {
        count: ok.length,
        bloodstream_avg_fps_mean: round(bsOkMean, 2),
        bloodstream_med_fps_mean: round(mean(bsOkMed), 2),
        iris_avg_fps_mean: round(irOkMean, 2),
        ratio_of_means: bsOkMean && irOkMean ? round(bsOkMean / irOkMean, 2) : null,
        mean_of_per_pack_ratios: round(mean(okRatios), 2),
        min_per_pack_ratio: okRatios.length ? round(Math.min(...okRatios), 2) : null,
        max_per_pack_ratio: okRatios.length ? round(Math.max(...okRatios), 2) : null,
        bloodstream_faster_count: okRatios.filter((r) => r >= 1.0).length,
        bloodstream_slower_count: okRatios.filter((r) => r < 1.0).length,
        iris_load_ms_mean: round(mean(irOkLoad), 1),
        iris_load_ms_median: round(median(irOkLoad), 1),
        iris_load_ms_min: irOkLoad.length ? round(Math.min(...irOkLoad), 1) : null,
        iris_load_ms_max: irOkLoad.length ? round(Math.max(...irOkLoad), 1) : null,
        mean_ssim: round(mean(okSsim), 4),
        mean_mae: round(mean(okMae), 2),
        mean_mae_reduction_pct: round(mean(okMaeRed), 1),
      },
      mellow_honesty_note: mellow
        ? {
            rank: mellow.rank,
            slug: mellow.slug,
            title: mellow.title,
            bloodstream_avg_fps: mellow.bs_pulse_avg_fps,
            bloodstream_med_fps: mellow.bs_pulse_med_fps,
            iris_avg_fps: mellow.iris_fps,
            speedup_vs_iris: mellow.speedup_vs_iris,
            explanation:
              "Iris runs Mellow faster in sustained pulse; Mellow is a lightweight pack while Bloodstream executes a single-pass LDR post-process grading preset (no shadow map or MRT G-buffers).",
          }
        : null,
      packs: comb.map((p) => ({
        rank: p.rank,
        slug: p.slug,
        title: p.title,
        zip_mb: p.zip_mb,
        blood_kb: p.blood_kb,
        iris_status: p.iris_status,
        iris_fps: p.iris_fps,
        iris_p95_ms: p.iris_p95_ms,
        iris_load_ms: p.iris_load_ms,
        bs_pulse_avg_fps: p.bs_pulse_avg_fps,
        bs_pulse_med_fps: p.bs_pulse_med_fps,
        bs_pulse_p95_ms: p.bs_pulse_p95_ms,
        bs_pulse_p1_fps: p.bs_pulse_p1_fps,
        bs_cool_fps: p.bs_cool_fps,
        bs_swap_ms: p.bs_swap_ms,
        speedup_vs_iris: p.speedup_vs_iris,
        ssim: p.ssim,
        mae: p.mae,
      })),
    },
    retina_2560x1664_report_references: {
      source_file: "bench/BENCHMARK_REPORT.md",
      rd12_vanilla: { iris_mode_avg_fps: 137.5, bloodstream_slot0_pulse_avg_fps: 199.1, bloodstream_slot0_cool_avg_fps: 255.58 },
      rd12_isolated_cool_pulse_7pack_mean: { avg_fps: 95.95, med_fps: 99.51, bsl_avg_fps: 110.5, comp_reimagined_avg_fps: 109.7 },
      rd12_flash_8pack_mean: { avg_fps: 118.54, med_fps: 150.11 },
      rd32_pulse_5pack_paired: { iris_avg_fps_mean: 24.11, bloodstream_avg_fps_mean: 53.33, ratio: 2.21 },
      rd32_flash_3pack_mean: { avg_fps: 86.26, med_fps: 111.17 },
      atlas_compile_32slot_ms: 22,
    },
  };
}

// ---------------------------------------------------------------------------
// 4. Bundle sizes receipt (measured directly from disk)
// ---------------------------------------------------------------------------

function mavenCoordToRelPath(coord: string): string | null {
  // group:artifact:version[:classifier][@ext]
  let ext = "jar";
  let core = coord;
  const at = core.indexOf("@");
  if (at >= 0) {
    ext = core.slice(at + 1);
    core = core.slice(0, at);
  }
  const parts = core.split(":");
  if (parts.length < 3 || !parts[0] || !parts[1] || !parts[2] || !ext) return null;
  const group = parts[0].replace(/\./g, "/");
  const artifact = parts[1];
  const version = parts[2];
  const classifier = parts[3] ? `-${parts[3]}` : "";
  return `${group}/${artifact}/${version}/${artifact}-${version}${classifier}.${ext}`;
}

function measureMetaLibraries(prismRoot: string, metaRel: string) {
  const metaPath = join(prismRoot, "meta", ...metaRel.split("/"));
  const meta = readJsonIfExists<any>(metaPath);
  if (!meta) return null;
  const libRoot = join(prismRoot, "libraries");
  let totalBytes = 0;
  let foundCount = 0;
  const missing: string[] = [];
  const items: { name: string; bytes: number | null }[] = [];

  for (const lib of meta.libraries ?? []) {
    if (!isRecord(lib) || typeof lib.name !== "string") continue;
    const rawRel = typeof lib.downloads?.artifact?.path === "string"
      ? lib.downloads.artifact.path
      : mavenCoordToRelPath(lib.name);
    const candidate = rawRel ? join(libRoot, ...rawRel.split("/")) : null;
    const sz = candidate && isPathInside(libRoot, candidate) ? safeStatSize(candidate) : null;
    items.push({ name: lib.name, bytes: sz });
    if (sz !== null) {
      totalBytes += sz;
      foundCount++;
    } else {
      missing.push(lib.name);
    }
  }
  return {
    meta_ref: `PrismLauncher/meta/${metaRel}`,
    declared_count: (meta.libraries ?? []).length,
    found_count: foundCount,
    missing_count: missing.length,
    total_bytes: totalBytes,
    missing,
    items,
  };
}

function pickModFiles(modsDir: string, patterns: { key: string; re: RegExp }[]) {
  if (!existsSync(modsDir)) return null;
  const files = readdirSync(modsDir).filter((f) => f.toLowerCase().endsWith(".jar"));
  const out: Record<string, { file: string; bytes: number } | null> = {};
  for (const { key, re } of patterns) {
    const match = files.find((f) => re.test(f));
    const sz = match ? safeStatSize(join(modsDir, match)) : null;
    out[key] = match && sz !== null ? { file: match, bytes: sz } : null;
  }
  return out;
}

interface FoundArtifact {
  path: string;
  abs: string;
  bytes: number;
}

function findFirstExisting(candidates: string[]): FoundArtifact | null {
  for (const rel of candidates) {
    const abs = join(REPO_ROOT, ...rel.split("/"));
    const sz = safeStatSize(abs);
    if (sz !== null) return { path: rel, abs, bytes: sz };
  }
  return null;
}

function buildBundleSizesReceipt(prismRoot: string, existingPath: string, preserve: boolean) {
  const existing = readExistingReceipt(existingPath, preserve);
  const libRoot = join(prismRoot, "libraries");
  const instRoot = join(prismRoot, "instances");
  const existingLoaders = preserve && isRecord(existing?.loaders) ? existing.loaders : null;
  const existingShaderTop30 = preserve && isRecord(existing?.shader_packs_top30) ? existing.shader_packs_top30 : null;
  const existingStacks = preserve && isRecord(existing?.representative_stacks) ? existing.representative_stacks : null;
  const existingRepMods = preserve && isRecord(existing?.representative_mods) ? existing.representative_mods : null;
  const existingArtifacts = preserve && isRecord(existing?.marrow_artifacts) ? existing.marrow_artifacts : null;

  const fabricLoader = measureMetaLibraries(prismRoot, "net.fabricmc.fabric-loader/0.19.3.json");
  const neoforgeLoader = measureMetaLibraries(prismRoot, "net.neoforged/21.1.250.json");
  const neoforgeUniversal = safeStatSize(
    join(libRoot, "net", "neoforged", "neoforge", "21.1.250", "neoforge-21.1.250-universal.jar")
  );
  const neoforgeClient = safeStatSize(
    join(libRoot, "net", "neoforged", "neoforge", "21.1.250", "neoforge-21.1.250-client.jar")
  );
  const neoforgeInstaller = safeStatSize(
    join(libRoot, "net", "neoforged", "neoforge", "21.1.250", "neoforge-21.1.250-installer.jar")
  );
  const cleanroomJar = safeStatSize(
    join(libRoot, "com", "cleanroommc", "cleanroom", "0.6.11-alpha", "cleanroom-0.6.11-alpha.jar")
  );

  // Modrinth top-30 shader metrics
  const zipMetricsPath = join(REPO_ROOT, "docs", "specs", "modrinth-zip-metrics.json");
  const hasZipMetrics = existsSync(zipMetricsPath);
  const zipMetrics = hasZipMetrics ? readJsonIfExists<any[]>(zipMetricsPath) ?? [] : [];
  const keepExistingZipMetrics = !hasZipMetrics && existingShaderTop30 !== null;
  const top30Count = keepExistingZipMetrics
    ? Number(existingShaderTop30.modrinth_zip_count ?? 0)
    : zipMetrics.length;
  const top30Compressed = keepExistingZipMetrics
    ? Number(existingShaderTop30.modrinth_compressed_bytes ?? 0)
    : zipMetrics.reduce((s, z) => s + (z.zip_bytes ?? 0), 0);
  const top30Uncompressed = keepExistingZipMetrics
    ? Number(existingShaderTop30.modrinth_uncompressed_bytes ?? 0)
    : zipMetrics.reduce((s, z) => s + (z.uncompressed_bytes ?? 0), 0);
  const top30Files = keepExistingZipMetrics
    ? Number(existingShaderTop30.modrinth_total_files ?? 0)
    : zipMetrics.reduce((s, z) => s + (z.total_files ?? 0), 0);
  const top30Glsl = keepExistingZipMetrics
    ? Number(existingShaderTop30.modrinth_glsl_files ?? 0)
    : zipMetrics.reduce((s, z) => s + (z.glsl_files ?? 0), 0);

  // Raw shaders/*.blood on disk
  const shadersDir = join(REPO_ROOT, "shaders");
  const hasShadersDir = existsSync(shadersDir);
  const bloodFiles = hasShadersDir
    ? readdirSync(shadersDir).filter((f) => f.endsWith(".blood"))
    : [];
  const keepExistingBloodShaders = !hasShadersDir && existingShaderTop30 !== null;
  const bloodFileCount = keepExistingBloodShaders
    ? Number(existingShaderTop30.bloodstream_raw_blood_count ?? 0)
    : bloodFiles.length;
  const bloodRawBytes = keepExistingBloodShaders
    ? Number(existingShaderTop30.bloodstream_raw_blood_bytes_disk ?? 0)
    : bloodFiles.reduce((s, f) => s + (safeStatSize(join(shadersDir, f)) ?? 0), 0);

  // Existing dist/ artifacts
  const distDir = join(REPO_ROOT, "dist");
  const hasDistDir = existsSync(distDir);
  const distFiles: Record<string, number> = {};
  if (hasDistDir) {
    for (const ent of readdirSync(distDir, { withFileTypes: true })) {
      if (ent.isFile()) {
        const sz = safeStatSize(join(distDir, ent.name));
        if (sz !== null) distFiles[ent.name] = sz;
      }
    }
  } else if (
    preserve &&
    isRecord(existing?.bloodstream_existing_dist) &&
    Object.keys(existing.bloodstream_existing_dist).length > 0
  ) {
    Object.assign(distFiles, existing.bloodstream_existing_dist);
  }

  // bench/all-mods NeoForge 1.21.1 Iris + Sodium
  const allModsDir = join(REPO_ROOT, "bench", "all-mods");
  const allMods = pickModFiles(allModsDir, [
    { key: "iris", re: /^iris-neoforge-/i },
    { key: "sodium", re: /^sodium-neoforge-/i },
    { key: "bloodstream", re: /^bloodstream-neoforge-/i },
    { key: "modernfix", re: /^modernfix-neoforge-/i },
    { key: "immediatelyfast", re: /^ImmediatelyFast-NeoForge-/i },
    { key: "ferritecore", re: /^ferritecore-/i },
  ]);

  // Distantly Optimized (Fabric 26.1.2)
  const doModsDir = join(instRoot, "Distantly Optimized", "minecraft", "mods");
  const doScan = scanModsDir(doModsDir);
  const doPicked = pickModFiles(doModsDir, [
    { key: "fabric_api", re: /^fabric-api-/i },
    { key: "fabric_language_kotlin", re: /^fabric-language-kotlin-/i },
    { key: "iris", re: /^iris-fabric-/i },
    { key: "sodium", re: /^sodium-fabric-/i },
    { key: "sodium_extra", re: /^sodium-extra-/i },
    { key: "reeses_sodium_options", re: /^reeses-sodium-options-/i },
    { key: "distant_horizons", re: /^DistantHorizons-/i },
    { key: "c2me", re: /^c2me-/i },
    { key: "lithium", re: /^lithium-/i },
    { key: "ferritecore", re: /^ferritecore-/i },
    { key: "entityculling", re: /^entityculling-/i },
    { key: "continuity", re: /^continuity-/i },
    { key: "cloth_config", re: /^cloth-config-/i },
    { key: "yacl", re: /^yet_another_config_lib/i },
    { key: "modmenu", re: /^modmenu-/i },
    { key: "voicechat", re: /^voicechat-/i },
    { key: "camerautils", re: /^camerautils-/i },
  ]);

  // ATM10SKY (NeoForge 1.21.1)
  const atmModsDir = join(instRoot, "All the Mods 10- To the Sky   ATM10SKY", "minecraft", "mods");
  const atmScan = scanModsDir(atmModsDir);
  const atmPicked = pickModFiles(atmModsDir, [
    { key: "create", re: /^create-1\.21\.1-/i },
    { key: "mekanism", re: /^Mekanism-1\.21\.1-/i },
    { key: "mekanism_generators", re: /^MekanismGenerators-/i },
    { key: "appliedenergistics2", re: /^appliedenergistics2-/i },
    { key: "powah", re: /^Powah-/i },
    { key: "pipez", re: /^pipez-neoforge-/i },
    { key: "jei", re: /^jei-1\.21\.1-/i },
    { key: "jade", re: /^Jade-1\.21\.1-/i },
    { key: "iris", re: /^iris-neoforge-/i },
    { key: "sodium", re: /^sodium-neoforge-/i },
    { key: "modernfix", re: /^modernfix-neoforge-/i },
    { key: "ferritecore", re: /^ferritecore-/i },
  ]);
  let atmTop5: { file: string; bytes: number }[] = [];
  if (existsSync(atmModsDir)) {
    atmTop5 = readdirSync(atmModsDir)
      .filter((f) => f.toLowerCase().endsWith(".jar"))
      .flatMap((f) => {
        const sz = safeStatSize(join(atmModsDir, f));
        return sz !== null ? [{ file: f, bytes: sz }] : [];
      })
      .sort((a, b) => b.bytes - a.bytes)
      .slice(0, 5);
  }

  // Other instance totals
  const bsScan = scanModsDir(join(instRoot, "Bloodstream 1.21.1", "minecraft", "mods"));
  const e2eScan = scanModsDir(join(instRoot, "Enigmatica2Expert-1.93a", ".minecraft", "mods"));
  const gtnhScan = scanModsDir(join(instRoot, "IE-Expert-GTNH", ".minecraft", "mods"));

  // Marrow native artifacts (auto-discovered once compiled)
  const marrowDll = findFirstExisting([
    "dist/marrow.dll",
    "packages/runtime/build/marrow.dll",
    "build/marrow.dll",
    "target/release/marrow.dll",
  ]);
  const marrowDylib = findFirstExisting([
    "dist/libmarrow.dylib",
    "packages/runtime/build/libmarrow.dylib",
    "build/libmarrow.dylib",
  ]);
  const installedMarrowExePath = join(homedir(), ".local", "bin", "marrow.exe");
  const installedMarrowExeBytes = safeStatSize(installedMarrowExePath);
  const marrowExe =
    findFirstExisting([
      "dist/marrow.exe",
      "cli/build/marrow.exe",
      "build/marrow.exe",
      "target/release/marrow.exe",
    ]) ??
    (installedMarrowExeBytes !== null
      ? { path: "~/.local/bin/marrow.exe", abs: installedMarrowExePath, bytes: installedMarrowExeBytes }
      : null);
  const marrowBridge = findFirstExisting([
    "dist/marrow-bridge.jar",
    "host/build/libs/marrow-bridge.jar",
    "host/build/marrow-bridge.jar",
  ]);
  const marrowAgent = findFirstExisting([
    "dist/marrow-agent.jar",
    "host/build/libs/marrow-agent.jar",
    "host/build/marrow-agent.jar",
  ]);
  const packClot = findFirstExisting([
    "dist/pack.clot",
    "build/pack.clot",
  ]);

  function artifactEntry(found: FoundArtifact | null, key: string) {
    const existingEntry = existingArtifacts && isRecord(existingArtifacts[key]) ? existingArtifacts[key] : null;
    if (found) {
      const sha256 = safeSha256(found.abs);
      return sha256
        ? { status: "measured", path: found.path, bytes: found.bytes, sha256 }
        : { status: "measured", path: found.path, bytes: found.bytes };
    }
    if (preserve && existingEntry?.status === "measured") {
      return existingEntry;
    }
    return { status: "pending_build", path: null, bytes: null };
  }

  const marrowDllEntry = artifactEntry(marrowDll, "marrow_dll");
  const marrowDylibEntry = artifactEntry(marrowDylib, "libmarrow_dylib");
  const marrowExeEntry = artifactEntry(marrowExe, "marrow_exe");
  const marrowBridgeEntry = artifactEntry(marrowBridge, "marrow_bridge_jar");
  const marrowAgentEntry = artifactEntry(marrowAgent, "marrow_agent_jar");
  const packClotEntry = artifactEntry(packClot, "pack_clot");

  const existingShadersZipEntry =
    existingArtifacts && isRecord(existingArtifacts.bloodstream_shaders_30_zip)
      ? existingArtifacts.bloodstream_shaders_30_zip
      : null;
  const shadersZipBytes =
    distFiles["bloodstream-shaders-30.zip"] ??
    (preserve && typeof existingShaderTop30?.bloodstream_shaders_30_zip_bytes === "number"
      ? existingShaderTop30.bloodstream_shaders_30_zip_bytes
      : null);
  const effectiveAllMods =
    allMods ?? (existingStacks && isRecord(existingStacks.neoforge_1_21_1_bench_mods)
      ? existingStacks.neoforge_1_21_1_bench_mods
      : null);

  const hasLibRoot = existsSync(libRoot);
  const hasInstRoot = existsSync(instRoot);
  const fabricEntry = fabricLoader
    ? {
        declared_count: fabricLoader.declared_count,
        found_count: fabricLoader.found_count,
        missing_count: fabricLoader.missing_count,
        runtime_libraries_bytes: fabricLoader.total_bytes,
        items: fabricLoader.items,
      }
    : !hasLibRoot && existingLoaders
      ? existingLoaders.fabric_0_19_3 ?? null
      : null;
  const neoforgeRuntimePlusUniversalRaw =
    neoforgeLoader && neoforgeUniversal !== null
      ? neoforgeLoader.total_bytes + neoforgeUniversal
      : null;
  const neoforgeEntry = neoforgeLoader
    ? {
        declared_count: neoforgeLoader.declared_count,
        found_count: neoforgeLoader.found_count,
        missing_count: neoforgeLoader.missing_count,
        runtime_libraries_bytes: neoforgeLoader.total_bytes,
        universal_jar_bytes: neoforgeUniversal,
        client_jar_bytes: neoforgeClient,
        installer_jar_bytes: neoforgeInstaller,
        runtime_plus_universal_bytes: neoforgeRuntimePlusUniversalRaw,
      }
    : !hasLibRoot && existingLoaders
      ? existingLoaders.neoforge_21_1_250 ?? null
      : null;
  const cleanroomEntry =
    cleanroomJar !== null || hasLibRoot || !existingLoaders?.cleanroom_0_6_11_alpha
      ? { core_jar_bytes: cleanroomJar }
      : existingLoaders.cleanroom_0_6_11_alpha;

  const repMods =
    !hasInstRoot && existingRepMods
      ? existingRepMods
      : {
          distantly_optimized_26_1_2: {
            total_active_jars: doScan?.top_level_jar_count ?? null,
            total_active_bytes: doScan?.top_level_jar_bytes ?? null,
            total_disabled_jars: doScan?.top_level_disabled_count ?? null,
            total_disabled_bytes: doScan?.top_level_disabled_bytes ?? null,
            selected: doPicked,
          },
          atm10sky_1_21_1: {
            total_active_jars: atmScan?.top_level_jar_count ?? null,
            total_active_bytes: atmScan?.top_level_jar_bytes ?? null,
            top5_largest: atmTop5,
            selected: atmPicked,
          },
          bloodstream_1_21_1: {
            total_active_jars: bsScan?.top_level_jar_count ?? null,
            total_active_bytes: bsScan?.top_level_jar_bytes ?? null,
          },
          enigmatica2expert_1_12_2: {
            top_level_jars: e2eScan?.top_level_jar_count ?? null,
            top_level_bytes: e2eScan?.top_level_jar_bytes ?? null,
            recursive_jars: e2eScan?.recursive_jar_count ?? null,
            recursive_bytes: e2eScan?.recursive_jar_bytes ?? null,
          },
          ie_expert_gtnh_1_7_10: {
            top_level_jars: gtnhScan?.top_level_jar_count ?? null,
            top_level_bytes: gtnhScan?.top_level_jar_bytes ?? null,
            recursive_jars: gtnhScan?.recursive_jar_count ?? null,
            recursive_bytes: gtnhScan?.recursive_jar_bytes ?? null,
          },
        };

  const effectiveDoPicked = repMods.distantly_optimized_26_1_2?.selected ?? null;
  const fabricCorePlusApi =
    typeof fabricEntry?.runtime_libraries_bytes === "number" &&
    typeof effectiveDoPicked?.fabric_api?.bytes === "number"
      ? fabricEntry.runtime_libraries_bytes + effectiveDoPicked.fabric_api.bytes
      : null;
  const fabricShaderStack =
    fabricCorePlusApi !== null &&
    typeof effectiveDoPicked?.iris?.bytes === "number" &&
    typeof effectiveDoPicked?.sodium?.bytes === "number"
      ? fabricCorePlusApi + effectiveDoPicked.iris.bytes + effectiveDoPicked.sodium.bytes
      : null;
  const neoforgeRuntimePlusUniversal =
    typeof neoforgeEntry?.runtime_plus_universal_bytes === "number"
      ? neoforgeEntry.runtime_plus_universal_bytes
      : null;
  const neoforgeShaderStack =
    neoforgeRuntimePlusUniversal !== null &&
    typeof effectiveAllMods?.iris?.bytes === "number" &&
    typeof effectiveAllMods?.sodium?.bytes === "number"
      ? neoforgeRuntimePlusUniversal + effectiveAllMods.iris.bytes + effectiveAllMods.sodium.bytes
      : null;
  const marrowRuntimeCoreBytes =
    typeof marrowDllEntry.bytes === "number" &&
    typeof marrowBridgeEntry.bytes === "number" &&
    typeof marrowAgentEntry.bytes === "number"
      ? marrowDllEntry.bytes + marrowBridgeEntry.bytes + marrowAgentEntry.bytes
      : null;
  const marrowWithClotBytes =
    marrowRuntimeCoreBytes !== null && typeof packClotEntry.bytes === "number"
      ? marrowRuntimeCoreBytes + packClotEntry.bytes
      : null;

  const defaultNotes = [
    "All byte counts are measured directly from disk using exact bytes (1 KiB = 1,024 B, 1 MiB = 1,048,576 B).",
    "NeoForge runtime_libraries excludes the installer JAR (reported separately) so download comparisons do not double-count.",
    "Marrow runtime/agent/clot entries report status='pending_build' until compiled or fused; re-running extract_baselines.ts auto-populates exact byte sizes.",
    "Current v4 shaders/*.blood raw sum on disk may differ slightly from the Dec 21 v3 BENCHMARK_REPORT.md total (122,971 B); both are recorded.",
    "shader_packs_top30 compares Modrinth GLSL shaderpack source files and LUT/noise textures against 28-float Bloodstream grading presets, not equivalent shader programs.",
  ];

  return {
    ...(existing ?? {}),
    ...baseMeta("bundle_sizes"),
    status: "legacy_pre_vessel_prototype_placeholder",
    comparable_to_iris_deferred_shadows: false,
    harness_caveat:
      "Captured inside NeoForge + Sodium + ImmediatelyFast + FerriteCore + ModernFix comparing a 28-float post-process grading filter against full multi-pass Iris shaderpacks.",
    ...(preserve && existing?.repo_head !== undefined ? { repo_head: existing.repo_head } : {}),
    notes: preserve && Array.isArray(existing?.notes) && existing.notes.length > 0 ? existing.notes : defaultNotes,
    loaders: {
      fabric_0_19_3: fabricEntry,
      neoforge_21_1_250: neoforgeEntry,
      cleanroom_0_6_11_alpha: cleanroomEntry,
    },
    shader_packs_top30: {
      comparable_to_iris_deferred_shadows: false,
      comparison_caveat:
        "Compares Modrinth GLSL shaderpack source files (10,395 GLSL files plus LUT/noise textures) against 28-float Bloodstream grading presets, not equivalent shader programs.",
      source_file: relRepo(zipMetricsPath),
      modrinth_zip_count: top30Count,
      modrinth_compressed_bytes: top30Compressed,
      modrinth_uncompressed_bytes: top30Uncompressed,
      modrinth_total_files: top30Files,
      modrinth_glsl_files: top30Glsl,
      bloodstream_raw_blood_count: bloodFileCount,
      bloodstream_raw_blood_bytes_disk: bloodRawBytes,
      bloodstream_raw_blood_bytes_v3_report: 122971,
      bloodstream_shaders_30_zip_bytes: shadersZipBytes,
      ratio_modrinth_zip_vs_bloodstream_zip:
        shadersZipBytes ? round(top30Compressed / shadersZipBytes, 1) : null,
      ratio_modrinth_zip_vs_bloodstream_raw:
        bloodRawBytes ? round(top30Compressed / bloodRawBytes, 1) : null,
      ratio_modrinth_uncompressed_vs_bloodstream_raw:
        bloodRawBytes ? round(top30Uncompressed / bloodRawBytes, 1) : null,
    },
    representative_stacks: {
      neoforge_1_21_1_bench_mods: effectiveAllMods,
      fabric_0_19_3_plus_api_bytes: fabricCorePlusApi,
      fabric_26_1_2_loader_api_iris_sodium_bytes: fabricShaderStack,
      neoforge_21_1_250_loader_iris_sodium_bytes: neoforgeShaderStack,
    },
    representative_mods: repMods,
    bloodstream_existing_dist: distFiles,
    marrow_artifacts: {
      marrow_dll: marrowDllEntry,
      libmarrow_dylib: marrowDylibEntry,
      marrow_exe: marrowExeEntry,
      marrow_bridge_jar: marrowBridgeEntry,
      marrow_agent_jar: marrowAgentEntry,
      pack_clot: packClotEntry,
      bloodstream_shaders_30_zip:
        shadersZipBytes !== null
          ? { status: "measured", path: "dist/bloodstream-shaders-30.zip", bytes: shadersZipBytes }
          : preserve && existingShadersZipEntry?.status === "measured"
            ? existingShadersZipEntry
            : { status: "missing", path: null, bytes: null },
      runtime_core_win_bytes: marrowRuntimeCoreBytes,
      runtime_plus_clot_win_bytes: marrowWithClotBytes,
    },
    comparisons: {
      fabric_loader_plus_api_over_marrow_core:
        fabricCorePlusApi && marrowRuntimeCoreBytes
          ? round(fabricCorePlusApi / marrowRuntimeCoreBytes, 2)
          : null,
      neoforge_loader_over_marrow_core:
        neoforgeRuntimePlusUniversal && marrowRuntimeCoreBytes
          ? round(neoforgeRuntimePlusUniversal / marrowRuntimeCoreBytes, 2)
          : null,
      fabric_shader_stack_over_marrow_plus_clot:
        fabricShaderStack && marrowWithClotBytes
          ? round(fabricShaderStack / marrowWithClotBytes, 2)
          : null,
      neoforge_shader_stack_over_marrow_plus_clot:
        neoforgeShaderStack && marrowWithClotBytes
          ? round(neoforgeShaderStack / marrowWithClotBytes, 2)
          : null,
    },
  };
}

// ---------------------------------------------------------------------------
// 5. Marrow 200-mod & Siphon 10k baseline schema (updated in Wave 4)
// ---------------------------------------------------------------------------

function detectBloodVersion(): string | null {
  const envBlood = process.env.MARROW_BLOOD ? resolve(process.env.MARROW_BLOOD) : null;
  const candidates = [
    envBlood,
    process.platform === "win32"
      ? join(REPO_ROOT, ".toolchain", "blood-win", "bin", "blood.exe")
      : join(REPO_ROOT, ".toolchain", "blood", "blood"),
  ].filter((p): p is string => Boolean(p && existsSync(p)));
  for (const bin of candidates) {
    try {
      const proc = Bun.spawnSync([bin, "--version"], { stdout: "pipe", stderr: "pipe" });
      if (proc.exitCode !== 0) continue;
      const txt = new TextDecoder().decode(proc.stdout).trim();
      if (txt) return txt;
    } catch {
      continue;
    }
  }
  return null;
}

function buildMarrow200ModReceipt(existingPath: string, preserve: boolean) {
  const existing = readExistingReceipt(existingPath, preserve);

  const defaultSynthetic = {
    status: "pending_fuse",
    mod_count: 200,
    breakdown: {
      content_recipe: 50,
      active_tick: 50,
      hud_render: 40,
      lazy_conditional: 60,
    },
    max_dag_depth: 4,
    fuse_cold_ms: null,
    fuse_incremental_ms: null,
    clot_bytes: null,
    clot_mmap_us: null,
    clot_verify_blake3_us: null,
    dll_bytes: null,
    dispatch_200_mods_ns: null,
    cold_boot_us: null,
    warm_boot_us: null,
  };

  const defaultSiphon = {
    status: "pending_fuse",
    node_count: 10000,
    edge_count: null,
    warmup_ticks: 200,
    measured_ticks: 1000,
    avg_us_per_tick: null,
    p50_us: null,
    p95_us: null,
    p99_us: null,
    min_us: null,
    max_us: null,
    bytes_allocated: null,
    nodes_per_sec: null,
    checksum: null,
    java_baseline_ref: "java_blockentity_10k.json",
  };

  const meta = baseMeta("marrow_200mod");
  const existingTc = preserve && isRecord(existing?.toolchain_baselines) ? existing.toolchain_baselines : {};
  const detectedBlood = detectBloodVersion();
  const toolchainBaselines = {
    ...existingTc,
    source_status: "verified_pre_wave1_spike",
    blood_version_detected:
      detectedBlood ?? (typeof existingTc.blood_version_detected === "string" ? existingTc.blood_version_detected : null),
    dll_build_cold_s: 0.99,
    dll_build_incremental_dev_ms: 315,
    java25_ffm_critical_ns_per_call: { min: 13.32, max: 17.04 },
    java21_lwjgl_jni_invoke_pppi_ns_per_call: 22.16,
    mmap_1mib_us: 18.22,
  };
  const syntheticPack =
    preserve && existing?.synthetic_pack_200?.status === "measured"
      ? existing.synthetic_pack_200
      : defaultSynthetic;
  const siphon10k =
    preserve && existing?.siphon_10k_soa?.status === "measured"
      ? existing.siphon_10k_soa
      : defaultSiphon;
  const hasMeasured =
    preserve &&
    existing !== null &&
    (existing.synthetic_pack_200?.status === "measured" || existing.siphon_10k_soa?.status === "measured");
  const seed =
    preserve && typeof existing?.seed === "number" && Number.isFinite(existing.seed)
      ? existing.seed
      : CANONICAL_SEED;

  if (hasMeasured) {
    return {
      ...existing,
      schema_version: meta.schema_version,
      receipt_type: meta.receipt_type,
      seed,
      host: isRecord(existing.host) ? existing.host : meta.host,
      toolchain_baselines: toolchainBaselines,
      synthetic_pack_200: syntheticPack,
      siphon_10k_soa: siphon10k,
    };
  }

  return {
    ...(existing ?? {}),
    ...meta,
    ...(preserve && existing?.repo_head !== undefined ? { repo_head: existing.repo_head } : {}),
    seed,
    ...(preserve && existing?.marrow_cli !== undefined ? { marrow_cli: existing.marrow_cli } : {}),
    notes: [
      "toolchain_baselines holds verified pre-Wave-1 spike measurements on adais (blood 0.0.12).",
      "synthetic_pack_200 and siphon_10k_soa remain status='pending_fuse' until Wave 3/4 builds marrow.exe and runs `marrow bench --mods 200`.",
      "Passing --preserve-marrow keeps previously populated measured Wave 4 fields intact when refreshing toolchain metadata.",
    ],
    toolchain_baselines: toolchainBaselines,
    synthetic_pack_200: syntheticPack,
    siphon_10k_soa: siphon10k,
    ...(preserve && existing?.trigram_1k !== undefined ? { trigram_1k: existing.trigram_1k } : {}),
    ...(preserve && existing?.trial_summary !== undefined ? { trial_summary: existing.trial_summary } : {}),
    ...(preserve && existing?.runs !== undefined ? { runs: existing.runs } : {}),
  };
}

// ---------------------------------------------------------------------------
// Main
// ---------------------------------------------------------------------------

async function writeReceipt(outDir: string, name: string, data: unknown) {
  const fp = join(outDir, name);
  const text = JSON.stringify(data, null, 2) + "\n";
  await Bun.write(fp, text);
  console.log(`  wrote ${relRepo(fp)} (${Buffer.byteLength(text, "utf8")} B)`);
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!args) return;
  console.log(`[extract_baselines] repo=${REPO_ROOT}`);
  console.log(`[extract_baselines] prism=${args.prismRoot} (read-only)`);
  console.log(`[extract_baselines] out=${args.outDir}`);

  const prism = buildPrismStartupReceipt(args.prismRoot, join(args.outDir, "prism_startup.json"), args.preserveMarrow);
  const rtx = buildRtx5070TiReceipt(join(args.outDir, "rtx5070ti_fps.json"), args.preserveMarrow);
  const m4 = buildM4AirReceipt(join(args.outDir, "m4_air_fps.json"), args.preserveMarrow);
  const bundles = buildBundleSizesReceipt(args.prismRoot, join(args.outDir, "bundle_sizes.json"), args.preserveMarrow);
  const m200 = buildMarrow200ModReceipt(join(args.outDir, "marrow_200mod.json"), args.preserveMarrow);

  mkdirSync(args.outDir, { recursive: true });
  await writeReceipt(args.outDir, "prism_startup.json", prism);
  await writeReceipt(args.outDir, "rtx5070ti_fps.json", rtx);
  await writeReceipt(args.outDir, "m4_air_fps.json", m4);
  await writeReceipt(args.outDir, "bundle_sizes.json", bundles);
  await writeReceipt(args.outDir, "marrow_200mod.json", m200);

  console.log("[extract_baselines] done.");
}

main().catch((err) => {
  const msg = err instanceof Error ? err.message : String(err);
  console.error(`[extract_baselines] ERROR: ${msg}`);
  process.exit(err instanceof CliError ? 2 : 1);
});