#!/usr/bin/env bun
/**
 * Parameterized real headless vanilla Minecraft E2E runner & keyframe snapshot driver.
 *
 * Launches unmodified vanilla Minecraft `26.1.2` and `1.21.1` from PrismLauncher's
 * cached `libraries/`, `assets/`, and `meta/` strictly READ-ONLY into isolated
 * temporary `--gameDir` folders under `Temp\opencode\marrow-e2e-<ver>\`.
 * (`1.7.10` reports `pending_standalone_1_7_10` per `BLK-009`.)
 *
 * Drives the live game exclusively through Marrow's own `packages/agent/agent` loopback
 * HTTP/1.1 API (`Authorization: Bearer <token>`, exact `Host: 127.0.0.1:<port>`,
 * zero `Origin` / `Sec-Fetch-Site` headers); zero duplicate automation stack.
 */

import {
  existsSync,
  mkdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { createConnection } from "node:net";
import { homedir, tmpdir } from "node:os";
import { basename, delimiter, dirname, join, resolve } from "node:path";
import { inflateRawSync } from "node:zlib";

export type McVersion = "26.1.2" | "1.21.1" | "1.7.10";
export type ScenarioStatus =
  | "pass"
  | "fail"
  | "pending_runtime"
  | "pending_baseline"
  | "pending_standalone_1_7_10"
  | "dry_run"
  | "skipped";

export interface McScenarioRow {
  version: McVersion;
  scenario: string;
  status: ScenarioStatus;
  boot_ms: number | null;
  fps: number | null;
  traps: number | null;
  mae_pct: number | null;
  diff_path: string | null;
  elapsed_ms: number;
  detail: string;
}

export interface LaunchPlan {
  version: McVersion;
  javaExe: string;
  gameDir: string;
  nativesDir: string;
  classpath: string[];
  nativeJars: string[];
  missingJars: string[];
  jvmArgs: string[];
  mainClass: string;
  gameArgs: string[];
  assetsDir: string;
  assetIndex: string;
}

export interface DriverOptions {
  versions: McVersion[];
  headless: boolean;
  updateSnapshots: boolean;
  threshold: number;
  width: number;
  height: number;
  timeoutSec: number;
  dryRun: boolean;
  marrowDll: string | null;
  marrowExe?: string | null;
  clotPath: string | null;
  agentJar: string;
  javaExe: string | null;
  prismDir: string;
  requireRuntime: boolean;
  keepTemp: boolean;
  agentCore?: boolean;
  mvmapPath?: string | null;
  mcptPath?: string | null;
  recordAudio?: string | boolean | null;
}

export const DEFAULT_VERSIONS: McVersion[] = ["26.1.2", "1.21.1"];

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
const SNAPSHOTS_DIR = join(E2E_DIR, "snapshots");
const TEMP_BASE = join(
  process.env.TEMP || process.env.TMP || process.env.TMPDIR || tmpdir(),
  "opencode"
);
export const DEFAULT_THRESHOLD = 0.015;
export const DEFAULT_DIFF_DIR = join(TEMP_BASE, "marrow-e2e-diffs");

const DEFAULT_PRISM_DIR =
  process.env.MARROW_PRISM_DIR ||
  (process.platform === "win32"
    ? join(process.env.APPDATA ?? join(homedir(), "AppData", "Roaming"), "PrismLauncher")
    : process.platform === "darwin"
      ? join(process.env.HOME ?? homedir(), "Library", "Application Support", "PrismLauncher")
      : join(process.env.HOME ?? homedir(), ".local", "share", "PrismLauncher"));

const VERSION_IDS: Record<McVersion, number> = {
  "1.7.10": 10710,
  "1.21.1": 12101,
  "26.1.2": 260102,
};

export function findJava25(prismDir = DEFAULT_PRISM_DIR, explicit?: string | null): string | null {
  const exe = process.platform === "win32" ? "java.exe" : "java";
  const candidates = [
    explicit ?? "",
    join(prismDir, "java", "java-runtime-epsilon", "bin", exe),
    join(prismDir, "java", "java-runtime-epsilon", "jre.bundle", "Contents", "Home", "bin", exe),
    process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin", exe) : "",
  ].filter(Boolean);
  for (const c of candidates) {
    if (existsSync(c)) return resolve(c);
  }
  return null;
}

function isRegularFile(filePath: string): boolean {
  try {
    return statSync(filePath).isFile();
  } catch {
    return false;
  }
}

export function findMarrowExe(explicit?: string | null): string | null {
  const name = process.platform === "win32" ? "marrow.exe" : "marrow";
  const direct = [
    explicit ?? "",
    process.env.MARROW_BIN ?? "",
    process.env.MARROW_EXE ?? "",
    join(REPO_ROOT, "dist", name),
    join(REPO_ROOT, "cli", "build", name),
    join(REPO_ROOT, "cli", name),
    join(REPO_ROOT, "build", name),
    join(REPO_ROOT, "target", "release", name),
  ].filter(Boolean);
  for (const c of direct) {
    const resolved = resolve(c);
    if (isRegularFile(resolved)) return resolved;
  }
  const pathEnv = process.env.PATH ?? process.env.Path ?? "";
  if (pathEnv.length > 0) {
    const hit =
      Bun.which(name, { PATH: pathEnv }) ??
      (name !== "marrow" ? Bun.which("marrow", { PATH: pathEnv }) : null);
    if (hit && isRegularFile(hit)) return resolve(hit);
    for (const rawEntry of pathEnv.split(delimiter)) {
      const entry = rawEntry.trim().replace(/^"(.*)"$/, "$1");
      if (!entry) continue;
      const candidate = join(entry, name);
      if (isRegularFile(candidate)) return resolve(candidate);
    }
  }
  const home =
    process.platform === "win32"
      ? process.env.USERPROFILE || process.env.HOME || homedir()
      : process.env.HOME || homedir();
  if (home) {
    const localBin = join(home, ".local", "bin", name);
    if (isRegularFile(localBin)) return resolve(localBin);
  }
  return null;
}

interface SnapshotDiffResult {
  passed: boolean;
  maePct: number;
  rmse255: number;
  maxChannelDelta: number;
  diffPath: string | null;
}

function diffPngViaMarrow(
  actualPath: string,
  goldenPath: string,
  opts: { threshold: number; diffOutPath: string; marrowExe?: string | null }
): SnapshotDiffResult {
  const marrowExe = findMarrowExe(opts.marrowExe);
  if (!marrowExe) {
    throw new Error(
      "marrow CLI binary not found for diff-png (set MARROW_BIN, pass --marrow-exe, or build cli)"
    );
  }
  mkdirSync(dirname(opts.diffOutPath), { recursive: true });
  rmSync(opts.diffOutPath, { force: true });
  const proc = Bun.spawnSync(
    [
      marrowExe,
      "diff-png",
      actualPath,
      goldenPath,
      "--max-mae",
      String(opts.threshold),
      "--diff-out",
      opts.diffOutPath,
      "--json",
    ],
    {
      env: { ...process.env, ALSOFT_DRIVERS: "null" },
      stdout: "pipe",
      stderr: "pipe",
    }
  );
  const stdout = Buffer.from(proc.stdout).toString("utf8").trim();
  const stderr = Buffer.from(proc.stderr).toString("utf8").trim();
  let parsed: Record<string, unknown> | null = null;
  if (stdout.length > 0) {
    try {
      parsed = JSON.parse(stdout) as Record<string, unknown>;
    } catch {
      parsed = null;
    }
  }
  if (!parsed) {
    throw new Error(
      `marrow diff-png returned invalid JSON (exit ${proc.exitCode}): ${stderr || stdout || "empty output"}`
    );
  }
  if (parsed.dimension_mismatch === true) {
    return {
      passed: false,
      maePct: 100,
      rmse255: 255,
      maxChannelDelta: 255,
      diffPath: null,
    };
  }
  if (proc.exitCode !== 0 && proc.exitCode !== 1) {
    throw new Error(
      `marrow diff-png failed (exit ${proc.exitCode}): ${String(parsed.error ?? (stderr || stdout))}`
    );
  }
  const passed = parsed.passed === true;
  let diffPath =
    typeof parsed.diff_path === "string" && parsed.diff_path.length > 0 ? parsed.diff_path : null;
  if (passed && existsSync(opts.diffOutPath)) {
    rmSync(opts.diffOutPath, { force: true });
    diffPath = null;
  }
  return {
    passed,
    maePct: Number(parsed.mae_pct ?? 0),
    rmse255: Number(parsed.rmse ?? 0),
    maxChannelDelta: Number(parsed.max_channel_delta ?? parsed.max_channel_diff ?? 0),
    diffPath,
  };
}

export function findMarrowDll(explicit?: string | null): string | null {
  const name =
    process.platform === "win32"
      ? "marrow.dll"
      : process.platform === "darwin"
        ? "libmarrow.dylib"
        : "libmarrow.so";
  const candidates = [
    explicit ?? "",
    join(REPO_ROOT, "dist", name),
    join(REPO_ROOT, "packages", "runtime", "build", name),
    join(REPO_ROOT, "packages", "runtime", name),
    join(REPO_ROOT, "host", "build", name),
    join(REPO_ROOT, "build", name),
  ].filter(Boolean);
  for (const c of candidates) {
    if (existsSync(c)) return resolve(c);
  }
  return null;
}

export function findJava8(prismDir = DEFAULT_PRISM_DIR, explicit?: string | null): string | null {
  const exe = process.platform === "win32" ? "java.exe" : "java";
  const candidates = [
    explicit ?? "",
    join(prismDir, "java", "jre-legacy", "bin", exe),
    join(prismDir, "java", "jre-legacy", "jre.bundle", "Contents", "Home", "bin", exe),
    join(prismDir, "java", "java-runtime-alpha", "bin", exe),
    join(prismDir, "java", "java-runtime-alpha", "jre.bundle", "Contents", "Home", "bin", exe),
    process.env.JAVA8_HOME ? join(process.env.JAVA8_HOME, "bin", exe) : "",
    process.env.JAVA_HOME_8 ? join(process.env.JAVA_HOME_8, "bin", exe) : "",
  ].filter(Boolean);
  for (const c of candidates) {
    if (existsSync(c)) return resolve(c);
  }
  return null;
}

export function isAgentCoreEnabled(opts?: Pick<DriverOptions, "agentCore">): boolean {
  if (opts?.agentCore !== undefined) return opts.agentCore;
  const raw = process.env.MARROW_AGENT_CORE?.trim().toLowerCase();
  return raw === "1" || raw === "true";
}

export function defaultAgentJar(agentCore = false): string {
  return join(REPO_ROOT, "host", "build", agentCore ? "marrow-agent-core.jar" : "marrow-agent.jar");
}

export function resolveAgentJar(opts: Pick<DriverOptions, "agentJar" | "agentCore">): string {
  if (!isAgentCoreEnabled(opts)) return opts.agentJar;
  const legacyDefault = resolve(defaultAgentJar(false)).toLowerCase();
  if (!opts.agentJar || resolve(opts.agentJar).toLowerCase() === legacyDefault) {
    return defaultAgentJar(true);
  }
  return opts.agentJar;
}

export interface OptionsTxtParams {
  version: McVersion;
  recordAudio?: boolean;
  guiScale?: number;
  renderDistance?: number;
  maxFps?: number;
  extra?: string[];
}

/**
 * Builds deterministic LF-terminated Minecraft `options.txt` content for headless runs.
 * Always emits `onboardAccessibility:false`, `fboEnable:true`, `narrator:0`,
 * `tutorialStep:none`, and `soundCategory_music:0.0`. Emits
 * `inactivityFpsLimit:"minimized"` (quoted enum syntax verified on 26.1.2)
 * on `1.21.1` and `26.1.2`.
 */
export function buildOptionsTxt(params: OptionsTxtParams): string {
  const {
    version,
    recordAudio = false,
    guiScale = 2,
    renderDistance = 8,
    maxFps = 260,
    extra = [],
  } = params;
  const lines = [
    "pauseOnLostFocus:false",
    "enableVsync:false",
    `maxFps:${maxFps}`,
    `soundCategory_master:${recordAudio ? "1.0" : "0.0"}`,
    "soundCategory_music:0.0",
    "narrator:0",
    "skipMultiplayerWarning:true",
    "onboardAccessibility:false",
    "tutorialStep:none",
    "fboEnable:true",
  ];
  if (version === "1.21.1" || version === "26.1.2") {
    lines.push('inactivityFpsLimit:"minimized"');
  }
  lines.push(
    `renderDistance:${renderDistance}`,
    `guiScale:${guiScale}`,
    ...extra,
    "",
  );
  return lines.join("\n");
}

/**
 * Builds the process environment for launching Minecraft with OpenAL Soft audio control.
 * Always sets `ALSOFT_DRIVERS=null` and clears `ALSOFT_WAVE_OUT` and `MARROW_CAPTURE_AUDIO`
 * unless `recordAudioPath` is explicitly provided, in which case it sets
 * `ALSOFT_DRIVERS=wave` and `ALSOFT_WAVE_OUT=<resolved path>`.
 */
export function buildAudioEnv(
  recordAudioPath: string | null | undefined,
  baseEnv: Record<string, string | undefined> = process.env,
): Record<string, string> {
  const env: Record<string, string> = {};
  for (const [k, v] of Object.entries(baseEnv)) {
    if (v !== undefined) env[k] = v;
  }
  delete env.MARROW_CAPTURE_AUDIO;
  delete env.ALSOFT_WAVE_OUT;
  if (recordAudioPath && recordAudioPath.trim().length > 0) {
    env.ALSOFT_DRIVERS = "wave";
    env.ALSOFT_WAVE_OUT = resolve(recordAudioPath);
  } else {
    env.ALSOFT_DRIVERS = "null";
  }
  return env;
}

export function buildJvmArgs(
  ver: McVersion,
  gameDir: string,
  nativesDir: string,
  opts: Pick<DriverOptions, "agentJar" | "agentCore" | "mvmapPath" | "mcptPath" | "marrowDll" | "clotPath" | "headless">,
): string[] {
  const agentCore = isAgentCoreEnabled(opts);
  const agentJar = resolveAgentJar(opts);
  const jvmArgs: string[] = [
    "-Xms1G",
    "-Xmx4G",
    `-Djava.library.path=${nativesDir}`,
    `-Dorg.lwjgl.librarypath=${nativesDir}`,
    `-javaagent:${resolve(agentJar)}`,
  ];
  if (ver !== "1.7.10") {
    jvmArgs.push("--enable-native-access=ALL-UNNAMED");
  }
  jvmArgs.push(
    `-Dmarrow.gamedir=${gameDir}`,
    "-Dmarrow.agent=true",
  );
  if (agentCore) {
    jvmArgs.push(`-Dmarrow.mc=${ver}`);
  }
  if (opts.mvmapPath) jvmArgs.push(`-Dmarrow.mvmap=${resolve(opts.mvmapPath)}`);
  if (opts.mcptPath) jvmArgs.push(`-Dmarrow.mcpt=${resolve(opts.mcptPath)}`);
  if (opts.marrowDll) jvmArgs.push(`-Dmarrow.dll=${resolve(opts.marrowDll)}`);
  if (opts.clotPath) jvmArgs.push(`-Dmarrow.clot=${resolve(opts.clotPath)}`);
  if (opts.headless) jvmArgs.push("-Dmarrow.headless=true");
  return jvmArgs;
}

interface PrismRule {
  action?: string;
  os?: { name?: string; arch?: string };
}

interface PrismLibrary {
  name?: string;
  rules?: PrismRule[];
  natives?: Record<string, string>;
  downloads?: {
    artifact?: { path?: string };
    classifiers?: Record<string, { path?: string }>;
  };
}

interface PrismMeta {
  version?: string;
  mainClass?: string;
  assetIndex?: { id?: string };
  requires?: Array<{ uid?: string; suggests?: string }>;
  mainJar?: PrismLibrary;
  libraries?: PrismLibrary[];
}

function hostOsName(): "windows" | "osx" | "linux" {
  return process.platform === "win32" ? "windows" : process.platform === "darwin" ? "osx" : "linux";
}

function ruleAllowsHost(rules?: PrismRule[]): boolean {
  if (!rules || rules.length === 0) return true;
  const os = hostOsName();
  const isArm = process.arch === "arm64";
  let allowed = false;
  for (const r of rules) {
    let match = true;
    if (r.os?.name) {
      if (isArm && r.os.name === `${os}-arm64`) match = true;
      else if (!isArm && r.os.name === os) match = true;
      else match = false;
    }
    if (match && r.os?.arch) {
      if (isArm) match = r.os.arch === "arm64" || r.os.arch === "aarch64";
      else match = r.os.arch === "x86_64" || r.os.arch === "amd64";
    }
    if (match) allowed = r.action === "allow";
  }
  return allowed;
}

function isWrongArchNative(text: string): boolean {
  const os = hostOsName();
  if (os === "windows") {
    if (process.arch === "arm64") {
      return /natives-windows(?!-arm64)|natives-windows-x86/.test(text);
    }
    return /natives-windows-x86|natives-windows-arm64/.test(text);
  }
  if (os === "osx") {
    return process.arch === "arm64"
      ? /natives-macos(?!-arm64)|natives-osx(?!-arm64)/.test(text)
      : /natives-macos-arm64|natives-osx-arm64/.test(text);
  }
  return process.arch === "arm64"
    ? /natives-linux(?!-arm64)/.test(text)
    : /natives-linux-(arm64|arm32|ppc64le|riscv64)/.test(text);
}

function isNativeJar(text: string): boolean {
  const os = hostOsName();
  if (os === "windows") return /natives-windows/.test(text) && !isWrongArchNative(text);
  if (os === "osx") return /natives-(macos|osx)/.test(text) && !isWrongArchNative(text);
  return /natives-linux/.test(text) && !isWrongArchNative(text);
}

function mavenRelPath(coord: string): string {
  const at = coord.indexOf("@");
  const ext = at >= 0 ? coord.slice(at + 1) : "jar";
  const clean = at >= 0 ? coord.slice(0, at) : coord;
  const parts = clean.split(":");
  const grp = (parts[0] ?? "").replace(/\./g, "/");
  const art = parts[1] ?? "";
  const ver = parts[2] ?? "";
  const cls = parts[3];
  return cls ? `${grp}/${art}/${ver}/${art}-${ver}-${cls}.${ext}` : `${grp}/${art}/${ver}/${art}-${ver}.${ext}`;
}

function dedupeKey(lib: PrismLibrary): string | null {
  if (!lib.name) return null;
  const parts = lib.name.split("@")[0]!.split(":");
  if (parts.length < 3) return null;
  return parts[3] ? `${parts[0]}:${parts[1]}:${parts[3]}` : `${parts[0]}:${parts[1]}`;
}

function readJson<T>(p: string): T {
  if (!existsSync(p)) throw new Error(`Required PrismLauncher metadata missing: ${p}`);
  return JSON.parse(readFileSync(p, "utf8")) as T;
}

function buildClasspathCollector(libsDir: string) {
  const cp: string[] = [];
  const nativeJars: string[] = [];
  const missing: string[] = [];
  const seenPaths = new Set<string>();
  const seenKeys = new Set<string>();

  function addPath(full: string, isNative: boolean) {
    const norm = full.toLowerCase();
    if (seenPaths.has(norm)) return;
    seenPaths.add(norm);
    if (existsSync(full)) {
      cp.push(full);
      if (isNative) nativeJars.push(full);
    } else {
      missing.push(full);
    }
  }

  function nativeClassifierKey(natives: Record<string, string>): string | null {
    const os = hostOsName();
    const isArm = process.arch === "arm64";
    const is32 = process.arch === "ia32" || process.arch === "x32" || process.arch === "arm";
    const keys = isArm
      ? [`${os}-arm64`, os]
      : is32
        ? [`${os}-32`, `${os}-x86`, os]
        : [`${os}-64`, os];
    for (const k of keys) {
      const raw = natives[k];
      if (raw) return raw.replace(/\$\{arch\}/g, is32 ? "32" : "64");
    }
    return null;
  }

  function addLib(lib: PrismLibrary) {
    if (!ruleAllowsHost(lib.rules)) return;
    if (lib.natives && lib.name) {
      const cls = nativeClassifierKey(lib.natives);
      if (cls) {
        const cleanCoord = lib.name.split("@")[0]!;
        const parts = cleanCoord.split(":");
        const baseCoord = parts.length >= 3 ? `${parts[0]}:${parts[1]}:${parts[2]}` : cleanCoord;
        const clsRel = lib.downloads?.classifiers?.[cls]?.path ?? mavenRelPath(`${baseCoord}:${cls}`);
        const clsKey = parts.length >= 2 ? `${parts[0]}:${parts[1]}:${cls}` : null;
        if (!clsKey || !seenKeys.has(clsKey)) {
          if (clsKey) seenKeys.add(clsKey);
          addPath(join(libsDir, ...clsRel.split("/")), true);
        }
      }
      return;
    }
    const rel = lib.downloads?.artifact?.path ?? (lib.name ? mavenRelPath(lib.name) : null);
    if (!rel) return;
    const label = `${rel} ${lib.name ?? ""}`;
    if (isWrongArchNative(label)) return;
    const k = dedupeKey(lib);
    if (k && seenKeys.has(k)) return;
    if (k) seenKeys.add(k);
    addPath(join(libsDir, ...rel.split("/")), isNativeJar(label));
  }

  return { cp, nativeJars, missing, addLib, addPath };
}

function resolveMainJar(meta: PrismMeta, libsDir: string): string | null {
  const mj = meta.mainJar;
  if (!mj) return null;
  const rel = mj.downloads?.artifact?.path ?? (mj.name ? mavenRelPath(mj.name) : null);
  return rel ? join(libsDir, ...rel.split("/")) : null;
}

export function buildLaunchPlan(ver: McVersion, opts: DriverOptions): LaunchPlan {
  const prism = opts.prismDir;
  const libsDir = join(prism, "libraries");
  const assetsDir = join(prism, "assets");
  const metaDir = join(prism, "meta");
  const is1710 = ver === "1.7.10";
  const javaExe = is1710
    ? (findJava8(prism, opts.javaExe) ?? "java")
    : (findJava25(prism, opts.javaExe) ?? "java");
  const gameDir = join(TEMP_BASE, `marrow-e2e-${ver}`);
  const nativesDir = join(gameDir, "natives");

  const jvmArgs = buildJvmArgs(ver, gameDir, nativesDir, opts);

  const col = buildClasspathCollector(libsDir);
  const mc = readJson<PrismMeta>(join(metaDir, "net.minecraft", `${ver}.json`));
  if (is1710) {
    const lwVer = mc.requires?.find((r) => r.uid === "org.lwjgl")?.suggests ?? "2.9.4-nightly-20150209";
    const lwPath = join(metaDir, "org.lwjgl", `${lwVer}.json`);
    if (existsSync(lwPath)) {
      const lw = readJson<PrismMeta>(lwPath);
      for (const l of lw.libraries ?? []) col.addLib(l);
    }
  } else {
    // Both 26.1.2 and 1.21.1 run under Java 25 LTS with unmodified LWJGL 3.4.1
    // (LWJGL 3.3.3's ThreadLocalUtil predates JNI_VERSION_24 and crashes on Java 25; BLK-008).
    const lw = readJson<PrismMeta>(join(metaDir, "org.lwjgl3", "3.4.1.json"));
    for (const l of lw.libraries ?? []) col.addLib(l);
  }
  for (const l of mc.libraries ?? []) col.addLib(l);
  const mainJar = resolveMainJar(mc, libsDir);
  if (mainJar) col.addPath(mainJar, false);
  const assetIndex = mc.assetIndex?.id ?? (ver === "26.1.2" ? "30" : ver === "1.21.1" ? "17" : "1.7.10");

  return {
    version: ver,
    javaExe,
    gameDir,
    nativesDir,
    classpath: col.cp,
    nativeJars: col.nativeJars,
    missingJars: col.missing,
    jvmArgs,
    mainClass: mc.mainClass ?? "net.minecraft.client.main.Main",
    gameArgs: [
      "--username", "MarrowE2E",
      "--version", ver,
      "--gameDir", gameDir,
      "--assetsDir", assetsDir,
      "--assetIndex", assetIndex,
      "--uuid", "00000000000030008000000000000001",
      "--accessToken", "0",
      "--userType", "msa",
      "--versionType", "release",
      "--width", String(opts.width),
      "--height", String(opts.height),
    ],
    assetsDir,
    assetIndex,
  };
}

/** Pure-JS ZIP Central Directory extractor for native shared libraries (zero external unzip). */
function extractNativesFromZip(zipPath: string, outDir: string): number {
  const buf = readFileSync(zipPath);
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  const minEocd = 22;
  if (buf.length < minEocd) return 0;
  let eocd = -1;
  const searchStart = Math.max(0, buf.length - 65557);
  for (let i = buf.length - minEocd; i >= searchStart; i--) {
    if (dv.getUint32(i, true) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) return 0;
  const cdEntries = dv.getUint16(eocd + 10, true);
  let cdOff = dv.getUint32(eocd + 16, true);
  const ext = process.platform === "win32" ? ".dll" : process.platform === "darwin" ? ".dylib" : ".so";
  let extracted = 0;

  for (let i = 0; i < cdEntries; i++) {
    if (cdOff + 46 > buf.length || dv.getUint32(cdOff, true) !== 0x02014b50) break;
    const method = dv.getUint16(cdOff + 10, true);
    const compSize = dv.getUint32(cdOff + 20, true);
    const nameLen = dv.getUint16(cdOff + 28, true);
    const extraLen = dv.getUint16(cdOff + 30, true);
    const commentLen = dv.getUint16(cdOff + 32, true);
    const localOff = dv.getUint32(cdOff + 42, true);
    const entryName = buf.subarray(cdOff + 46, cdOff + 46 + nameLen).toString("utf8");
    cdOff += 46 + nameLen + extraLen + commentLen;

    const lower = entryName.toLowerCase();
    if (!lower.endsWith(ext) || lower.includes("..")) continue;
    const lNameLen = dv.getUint16(localOff + 26, true);
    const lExtraLen = dv.getUint16(localOff + 28, true);
    const dataStart = localOff + 30 + lNameLen + lExtraLen;
    if (dataStart + compSize > buf.length) continue;
    const comp = buf.subarray(dataStart, dataStart + compSize);
    let data: Uint8Array;
    if (method === 0) data = comp;
    else if (method === 8) data = new Uint8Array(inflateRawSync(comp));
    else continue;

    writeFileSync(join(outDir, basename(entryName)), data);
    extracted++;
  }
  return extracted;
}

interface HttpResponse {
  status: number;
  headers: Record<string, string>;
  body: Uint8Array;
}

function decodeChunked(raw: Uint8Array): Uint8Array {
  const parts: Uint8Array[] = [];
  let pos = 0;
  let total = 0;
  while (pos < raw.length) {
    let lineEnd = -1;
    for (let i = pos; i + 1 < raw.length; i++) {
      if (raw[i] === 13 && raw[i + 1] === 10) { lineEnd = i; break; }
    }
    if (lineEnd < 0) break;
    const sizeHex = Buffer.from(raw.subarray(pos, lineEnd)).toString("ascii").split(";")[0]!.trim();
    const size = Number.parseInt(sizeHex, 16);
    if (!Number.isFinite(size) || size <= 0) break;
    const start = lineEnd + 2;
    const end = Math.min(raw.length, start + size);
    parts.push(raw.subarray(start, end));
    total += end - start;
    pos = end + 2;
  }
  const out = new Uint8Array(total);
  let off = 0;
  for (const p of parts) { out.set(p, off); off += p.length; }
  return out;
}

/**
 * Formats a strict HTTP/1.1 loopback request matching `packages/agent/agent`:
 * CRLF terminators, exact `Host: 127.0.0.1:<port>`, exact UTF-8 byte
 * `Content-Length`, and no `Transfer-Encoding`, `Origin`, or `Sec-Fetch-Site`.
 */
export function buildAgentHttpRequest(
  port: number,
  token: string,
  method: "GET" | "POST",
  path: string,
  body?: string
): Buffer {
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`Invalid HTTP loopback port: ${port}`);
  }
  if (!path.startsWith("/") || path.includes("#") || /[^\x21-\x7e]/.test(path)) {
    throw new Error(`Invalid HTTP request target: ${JSON.stringify(path)}`);
  }
  const qIdx = path.indexOf("?");
  const pathname = qIdx >= 0 ? path.slice(0, qIdx) : path;
  if (pathname.split(/[\\/]/).some((seg) => /^(?:\.|%2e){2}$/i.test(seg))) {
    throw new Error(`Path traversal rejected in HTTP request target: ${JSON.stringify(path)}`);
  }
  if (token.length === 0 || /[^\x21-\x7e]/.test(token)) {
    throw new Error("Invalid bearer token for HTTP loopback request");
  }

  const contentLength = body !== undefined ? Buffer.byteLength(body, "utf8") : 0;
  const payload = body !== undefined ? Buffer.from(body, "utf8") : Buffer.alloc(0);
  const lines = [
    `${method} ${path} HTTP/1.1`,
    `Host: 127.0.0.1:${port}`,
    `Authorization: Bearer ${token}`,
    "Connection: close",
  ];
  if (body !== undefined) {
    lines.push("Content-Type: application/json");
    lines.push(`Content-Length: ${contentLength}`);
  } else if (method === "POST") {
    lines.push("Content-Length: 0");
  }
  lines.push("", "");
  const head = Buffer.from(lines.join("\r\n"), "ascii");
  return payload.byteLength > 0 ? Buffer.concat([head, payload]) : head;
}

/** Raw HTTP/1.1 loopback request (exact `Host: 127.0.0.1:<port>`, zero `Origin` header). */
function agentHttp(
  port: number,
  token: string,
  method: "GET" | "POST",
  path: string,
  body?: string,
  timeoutMs = 15_000
): Promise<HttpResponse> {
  return new Promise((res, rej) => {
    let request: Buffer;
    try {
      request = buildAgentHttpRequest(port, token, method, path, body);
    } catch (err) {
      rej(err);
      return;
    }

    const sock = createConnection({ host: "127.0.0.1", port });
    const chunks: Buffer[] = [];
    let settled = false;
    const timer = setTimeout(() => {
      if (!settled) {
        settled = true;
        sock.destroy();
        rej(new Error(`HTTP timeout after ${timeoutMs}ms: ${method} ${path}`));
      }
    }, timeoutMs);

    sock.on("error", (err) => {
      if (!settled) { settled = true; clearTimeout(timer); rej(err); }
    });
    sock.on("close", (hadError) => {
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        rej(new Error(`Connection closed before response from ${method} ${path}${hadError ? " (socket error)" : ""}`));
      }
    });
    sock.on("data", (d) => chunks.push(Buffer.isBuffer(d) ? d : Buffer.from(d)));
    sock.on("connect", () => {
      sock.write(request);
    });
    sock.on("end", () => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      const all = Buffer.concat(chunks);
      const sep = all.indexOf("\r\n\r\n");
      if (sep < 0) {
        rej(new Error(`Malformed HTTP response from ${method} ${path}`));
        return;
      }
      const head = all.subarray(0, sep).toString("latin1");
      const rawLines = head.split("\r\n");
      const statusParts = (rawLines[0] ?? "").split(" ");
      const status = Number.parseInt(statusParts[1] ?? "0", 10);
      if (!Number.isInteger(status) || status < 100 || status > 999) {
        rej(new Error(`Malformed HTTP status line from ${method} ${path}: ${rawLines[0] ?? ""}`));
        return;
      }
      const headers: Record<string, string> = {};
      for (let i = 1; i < rawLines.length; i++) {
        const idx = rawLines[i]!.indexOf(":");
        if (idx > 0) {
          headers[rawLines[i]!.slice(0, idx).trim().toLowerCase()] = rawLines[i]!.slice(idx + 1).trim();
        }
      }
      let respBody = new Uint8Array(all.subarray(sep + 4));
      if (headers["transfer-encoding"]?.toLowerCase().includes("chunked")) {
        respBody = decodeChunked(respBody);
      } else if (headers["content-length"] !== undefined) {
        const clRaw = headers["content-length"];
        if (!/^\d+$/.test(clRaw)) {
          rej(new Error(`Malformed Content-Length from ${method} ${path}: ${clRaw}`));
          return;
        }
        const expectedLen = Number.parseInt(clRaw, 10);
        if (respBody.byteLength < expectedLen) {
          rej(new Error(`Truncated HTTP response from ${method} ${path}: got ${respBody.byteLength}/${expectedLen} B`));
          return;
        }
        if (respBody.byteLength > expectedLen) {
          respBody = respBody.subarray(0, expectedLen);
        }
      }
      res({ status, headers, body: respBody });
    });
  });
}

function killProcessTree(pid: number): void {
  if (!Number.isInteger(pid) || pid <= 0) return;
  try {
    if (process.platform === "win32") {
      Bun.spawnSync(["taskkill", "/F", "/T", "/PID", String(pid)], { stdout: "ignore", stderr: "ignore" });
    } else {
      process.kill(-pid, "SIGKILL");
    }
  } catch {
    try { process.kill(pid, "SIGKILL"); } catch {}
  }
}

async function waitForControlJson(
  gameDir: string,
  proc: Bun.Subprocess,
  timeoutMs: number
): Promise<{ port: number; token: string }> {
  const ctrlPath = join(gameDir, ".marrow", "control.json");
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`Minecraft exited early with code ${proc.exitCode} before creating control.json`);
    }
    if (existsSync(ctrlPath)) {
      try {
        const parsed = JSON.parse(readFileSync(ctrlPath, "utf8")) as { port?: number; token?: string };
        if (
          typeof parsed.port === "number" &&
          Number.isInteger(parsed.port) &&
          parsed.port >= 1 &&
          parsed.port <= 65535 &&
          typeof parsed.token === "string" &&
          parsed.token.length >= 16 &&
          /^[\x21-\x7e]+$/.test(parsed.token)
        ) {
          return { port: parsed.port, token: parsed.token };
        }
      } catch {
        // File might still be mid-write; retry next tick.
      }
    }
    await Bun.sleep(100);
  }
  throw new Error(`Timed out after ${Math.round(timeoutMs / 1000)}s waiting for ${ctrlPath}`);
}

async function waitForSplashDone(
  stdoutLog: string,
  proc: Bun.Subprocess,
  timeoutMs: number
): Promise<string> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (proc.exitCode !== null) {
      throw new Error(`Minecraft exited early with code ${proc.exitCode} while waiting for splash_done`);
    }
    if (existsSync(stdoutLog)) {
      try {
        const text = readFileSync(stdoutLog, "utf8");
        const m = text.match(/\[Marrow\] splash_done([^\r\n]*)/);
        if (m) return m[1]!.trim();
      } catch {}
    }
    await Bun.sleep(100);
  }
  throw new Error(`Timed out after ${Math.round(timeoutMs / 1000)}s waiting for [Marrow] splash_done`);
}

function containsDrawerNode(tree: unknown): boolean {
  const text = JSON.stringify(tree).toLowerCase();
  return text.includes("drawer") || text.includes("marrow") || text.includes("packs") || text.includes("knobs");
}

function readNum(obj: Record<string, unknown>, ...keys: string[]): number | null {
  for (const k of keys) {
    const v = obj[k];
    if (typeof v === "number" && Number.isFinite(v)) return v;
  }
  return null;
}

async function captureKeyframe(
  ver: McVersion,
  keyframe: string,
  port: number,
  token: string,
  plan: LaunchPlan,
  opts: DriverOptions,
  fps: number | null,
  traps: number | null
): Promise<McScenarioRow> {
  const t0 = performance.now();
  const shot = await agentHttp(port, token, "GET", "/screenshot?stage=final");
  if (shot.status !== 200 || shot.body.length < 33) {
    return {
      version: ver,
      scenario: `snapshot_${keyframe}`,
      status: "fail",
      boot_ms: null,
      fps,
      traps,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: Math.round(performance.now() - t0),
      detail: `GET /screenshot -> ${shot.status} (${shot.body.length} B)`,
    };
  }
  const actualPath = join(plan.gameDir, `${keyframe}.png`);
  writeFileSync(actualPath, shot.body);
  const goldenPath = join(SNAPSHOTS_DIR, ver, `${keyframe}.png`);
  if (opts.updateSnapshots) {
    mkdirSync(dirname(goldenPath), { recursive: true });
    writeFileSync(goldenPath, shot.body);
    return {
      version: ver,
      scenario: `snapshot_${keyframe}`,
      status: "pass",
      boot_ms: null,
      fps,
      traps,
      mae_pct: 0,
      diff_path: null,
      elapsed_ms: Math.round(performance.now() - t0),
      detail: `updated golden ${goldenPath} (${shot.body.length} B)`,
    };
  }
  if (!existsSync(goldenPath)) {
    return {
      version: ver,
      scenario: `snapshot_${keyframe}`,
      status: "pending_baseline",
      boot_ms: null,
      fps,
      traps,
      mae_pct: null,
      diff_path: actualPath,
      elapsed_ms: Math.round(performance.now() - t0),
      detail: `no golden at ${goldenPath}; rerun with --update-snapshots to record`,
    };
  }
  const diffOut = join(DEFAULT_DIFF_DIR, `${ver}-${keyframe}-diff.png`);
  const diff = diffPngViaMarrow(actualPath, goldenPath, {
    threshold: opts.threshold,
    diffOutPath: diffOut,
    marrowExe: opts.marrowExe,
  });
  return {
    version: ver,
    scenario: `snapshot_${keyframe}`,
    status: diff.passed ? "pass" : "fail",
    boot_ms: null,
    fps,
    traps,
    mae_pct: Number(diff.maePct.toFixed(4)),
    diff_path: diff.diffPath,
    elapsed_ms: Math.round(performance.now() - t0),
    detail: `MAE=${diff.maePct.toFixed(4)}% RMSE=${diff.rmse255.toFixed(3)} max=${diff.maxChannelDelta}`,
  };
}

async function runSingleVersion(ver: McVersion, opts: DriverOptions): Promise<McScenarioRow[]> {
  const agentCore = isAgentCoreEnabled(opts);
  const resolvedAgentJar = resolveAgentJar(opts);
  if (ver === "1.7.10" && !agentCore) {
    return [{
      version: ver,
      scenario: "standalone",
      status: "pending_standalone_1_7_10",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: "Pure vanilla 1.7.10 requires --agent-core (BLK-009)",
    }];
  }

  const rows: McScenarioRow[] = [];
  let plan: LaunchPlan;
  try {
    plan = buildLaunchPlan(ver, opts);
  } catch (e) {
    return [{
      version: ver,
      scenario: "plan",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: String(e),
    }];
  }

  if (opts.dryRun) {
    const hasProblems =
      plan.missingJars.length > 0 ||
      !existsSync(resolvedAgentJar) ||
      !existsSync(plan.javaExe);
    const notes = [
      `cp=${plan.classpath.length}`,
      `native_jars=${plan.nativeJars.length}`,
      `main=${plan.mainClass.split(".").pop()}`,
      `agent=${basename(resolvedAgentJar)}`,
      `dll=${opts.marrowDll ? basename(opts.marrowDll) : "pending"}`,
    ];
    if (!existsSync(plan.javaExe)) notes.push(`missing_java=${plan.javaExe}`);
    if (!existsSync(resolvedAgentJar)) notes.push(`missing_agent=${resolvedAgentJar}`);
    if (plan.missingJars.length > 0) notes.push(`missing_jars=${plan.missingJars.length} (${basename(plan.missingJars[0]!)})`);
    return [{
      version: ver,
      scenario: "launch_plan",
      status: hasProblems ? "fail" : "dry_run",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: notes.join(", "),
    }];
  }

  if (!opts.marrowDll || !existsSync(opts.marrowDll)) {
    return [{
      version: ver,
      scenario: "live_e2e",
      status: opts.requireRuntime ? "fail" : "pending_runtime",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: "marrow.dll not built yet (build packages/runtime or pass --dll)",
    }];
  }

  if (plan.missingJars.length > 0) {
    return [{
      version: ver,
      scenario: "live_e2e",
      status: "fail",
      boot_ms: null,
      fps: null,
      traps: null,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: 0,
      detail: `missing ${plan.missingJars.length} jars (${basename(plan.missingJars[0]!)})`,
    }];
  }

  const explicitAudio = opts.recordAudio;
  const envAudio = explicitAudio === undefined ? process.env.MARROW_CAPTURE_AUDIO?.trim() : undefined;
  const audioWav =
    explicitAudio === true
      ? join(TEMP_BASE, `marrow-e2e-${ver}-audio.wav`)
      : typeof explicitAudio === "string" && explicitAudio.trim().length > 0
        ? resolve(explicitAudio)
        : explicitAudio === false
          ? null
          : envAudio && envAudio.length > 0
            ? resolve(envAudio)
            : null;
  if (audioWav) {
    mkdirSync(dirname(audioWav), { recursive: true });
  }

  // Prepare isolated temp gameDir (PrismLauncher stays strictly read-only)
  rmSync(plan.gameDir, { recursive: true, force: true });
  mkdirSync(plan.nativesDir, { recursive: true });
  for (const nj of plan.nativeJars) extractNativesFromZip(nj, plan.nativesDir);
  writeFileSync(
    join(plan.gameDir, "options.txt"),
    buildOptionsTxt({
      version: ver,
      recordAudio: audioWav !== null,
      guiScale: 2,
      renderDistance: 8,
      maxFps: 260,
    }),
    "ascii"
  );

  const cpSep = process.platform === "win32" ? ";" : ":";
  const stdoutLog = join(plan.gameDir, "stdout.log");
  const stderrLog = join(plan.gameDir, "stderr.log");
  const cmd = [
    plan.javaExe,
    ...plan.jvmArgs,
    "-cp",
    plan.classpath.join(cpSep),
    plan.mainClass,
    ...plan.gameArgs,
  ];

  const tLaunch = performance.now();
  const proc = Bun.spawn(cmd, {
    env: buildAudioEnv(audioWav, process.env),
    cwd: plan.gameDir,
    stdout: Bun.file(stdoutLog),
    stderr: Bun.file(stderrLog),
  });

  let bootMs: number | null = null;
  let traps: number | null = null;
  let fps: number | null = null;

  try {
    const ctrl = await waitForControlJson(plan.gameDir, proc, opts.timeoutSec * 1000);
    const { port, token } = ctrl;

    // 1. GET /state
    {
      const t0 = performance.now();
      const resp = await agentHttp(port, token, "GET", "/state");
      const text = new TextDecoder().decode(resp.body);
      if (resp.status !== 200) throw new Error(`GET /state -> ${resp.status}: ${text.slice(0, 200)}`);
      const st = JSON.parse(text) as Record<string, unknown>;
      const mcVer = st.mc_version ?? st.mc_version_id;
      const verOk = mcVer === ver || mcVer === VERSION_IDS[ver] || String(mcVer ?? "").includes(ver);
      const trapCount = readNum(st, "trap_count", "traps") ?? 0;
      const bootUs = readNum(st, "boot_us") ?? 0;
      traps = trapCount;
      bootMs = bootUs > 0 ? Number((bootUs / 1000).toFixed(2)) : Math.round(performance.now() - tLaunch);
      fps = readNum(st, "fps", "fps_ewma");
      const ok = verOk && trapCount === 0 && bootUs > 0;
      rows.push({
        version: ver,
        scenario: "state",
        status: ok ? "pass" : "fail",
        boot_ms: bootMs,
        fps,
        traps,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(performance.now() - t0),
        detail: `port=${port} mc_version=${String(mcVer)} boot_us=${bootUs} traps=${trapCount}`,
      });
    }

    // 2. Wait past Mojang Studios loading splash to the real title screen
    {
      const t0 = performance.now();
      const info = await waitForSplashDone(stdoutLog, proc, opts.timeoutSec * 1000);
      await Bun.sleep(1500);
      await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 5 }));
      rows.push({
        version: ver,
        scenario: "splash_done",
        status: "pass",
        boot_ms: null,
        fps: null,
        traps,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(performance.now() - t0),
        detail: info || "overlay cleared",
      });
    }

    // 3. GET /tree (baseline title screen with Vitals HUD)
    {
      const t0 = performance.now();
      const resp = await agentHttp(port, token, "GET", "/tree");
      const text = new TextDecoder().decode(resp.body);
      const parsed = resp.status === 200 ? JSON.parse(text) : null;
      const ok = resp.status === 200 && parsed !== null;
      rows.push({
        version: ver,
        scenario: "tree",
        status: ok ? "pass" : "fail",
        boot_ms: null,
        fps: null,
        traps,
        mae_pct: null,
        diff_path: null,
        elapsed_ms: Math.round(performance.now() - t0),
        detail: ok ? `valid JSON (${resp.body.byteLength} B)` : `HTTP ${resp.status}`,
      });
    }

    // 4. Refresh post-splash telemetry
    try {
      const sr = await agentHttp(port, token, "GET", "/state");
      if (sr.status === 200) {
        const st = JSON.parse(new TextDecoder().decode(sr.body)) as Record<string, unknown>;
        fps = readNum(st, "fps", "fps_ewma") ?? fps;
        traps = readNum(st, "trap_count", "traps") ?? traps;
      }
      const br = await agentHttp(port, token, "GET", "/bench");
      if (br.status === 200) {
        const b = JSON.parse(new TextDecoder().decode(br.body)) as Record<string, unknown>;
        fps = readNum(b, "fps", "fps_ewma", "avg_fps") ?? fps;
      }
    } catch {}

    // 5. Capture title.png before pressing B (real title screen + Vitals capsule)
    rows.push(await captureKeyframe(ver, "title", port, token, plan, opts, fps, traps));

    // 6. POST /act (KeyB tap) -> wait for client tick + drawer node in /tree
    {
      const t0 = performance.now();
      const act = await agentHttp(
        port,
        token,
        "POST",
        "/act",
        JSON.stringify({ type: "key", key: "KeyB", action: "tap" })
      );
      if (act.status !== 200) {
        rows.push({
          version: ver,
          scenario: "drawer_key_b",
          status: "fail",
          boot_ms: null,
          fps: null,
          traps,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: `POST /act -> ${act.status}`,
        });
      } else {
        let hasDrawer = false;
        const deadline = Date.now() + 4000;
        while (Date.now() < deadline) {
          await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 2 }));
          const tr = await agentHttp(port, token, "GET", "/tree");
          if (tr.status === 200 && containsDrawerNode(JSON.parse(new TextDecoder().decode(tr.body)))) {
            hasDrawer = true;
            break;
          }
          await Bun.sleep(50);
        }
        if (hasDrawer) await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 3 }));
        rows.push({
          version: ver,
          scenario: "drawer_key_b",
          status: hasDrawer ? "pass" : "fail",
          boot_ms: null,
          fps: null,
          traps,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: hasDrawer ? "drawer/B UI nodes visible in /tree" : "no drawer UI node found after KeyB tap",
        });
      }
    }

    // 7. Capture drawer.png with B drawer open on top of real title screen
    rows.push(await captureKeyframe(ver, "drawer", port, token, plan, opts, fps, traps));

    // 8. POST /act (quit) -> verify clean exit 0 within 10 s
    {
      const t0 = performance.now();
      try {
        await agentHttp(port, token, "POST", "/act", JSON.stringify({ type: "quit" }), 5000);
      } catch {
        // Server may close immediately upon quit.
      }
      const exitCode = await Promise.race<number | null>([
        proc.exited,
        Bun.sleep(10_000).then(() => null),
      ]);
      if (exitCode === null) {
        killProcessTree(proc.pid);
        rows.push({
          version: ver,
          scenario: "quit",
          status: "fail",
          boot_ms: null,
          fps: null,
          traps,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: "did not exit within 10s after quit; killed process tree",
        });
      } else {
        rows.push({
          version: ver,
          scenario: "quit",
          status: exitCode === 0 ? "pass" : "fail",
          boot_ms: null,
          fps: null,
          traps,
          mae_pct: null,
          diff_path: null,
          elapsed_ms: Math.round(performance.now() - t0),
          detail: `exit_code=${exitCode}`,
        });
      }
    }
  } catch (e) {
    if (proc.exitCode === null) killProcessTree(proc.pid);
    rows.push({
      version: ver,
      scenario: "live_e2e",
      status: "fail",
      boot_ms: bootMs,
      fps,
      traps,
      mae_pct: null,
      diff_path: null,
      elapsed_ms: Math.round(performance.now() - tLaunch),
      detail: `${String(e)} (logs: ${stdoutLog}, ${stderrLog})`,
    });
  } finally {
    if (proc.exitCode === null) killProcessTree(proc.pid);
    const hasFail = rows.some((r) => r.status === "fail" || r.status === "pending_baseline");
    if (!opts.keepTemp && !hasFail) {
      rmSync(plan.gameDir, { recursive: true, force: true });
    }
  }

  return rows;
}

export async function runMcDriver(opts: DriverOptions): Promise<McScenarioRow[]> {
  const all: McScenarioRow[] = [];
  for (const ver of opts.versions) {
    const res = await runSingleVersion(ver, opts);
    all.push(...res);
  }
  return all;
}

export function parseVersions(raw: string): McVersion[] {
  const valid = new Set<McVersion>(["26.1.2", "1.21.1", "1.7.10"]);
  const out: McVersion[] = [];
  for (const part of raw.split(",").map((s) => s.trim()).filter(Boolean)) {
    if (!valid.has(part as McVersion)) {
      throw new Error(`Unsupported Minecraft version: ${part} (expected 26.1.2, 1.21.1, or 1.7.10)`);
    }
    out.push(part as McVersion);
  }
  return out.length > 0 ? out : [...DEFAULT_VERSIONS];
}

if (import.meta.main) {
  const args = process.argv.slice(2);
  let versions: McVersion[] = [...DEFAULT_VERSIONS];
  let headless = true;
  let updateSnapshots = false;
  let threshold = DEFAULT_THRESHOLD;
  let width = 1280;
  let height = 720;
  let timeoutSec = 120;
  let dryRun = false;
  let marrowDll: string | null = null;
  let clotPath: string | null = null;
  let agentCore: boolean | undefined = undefined;
  let agentJarExplicit = false;
  let agentJar = defaultAgentJar(isAgentCoreEnabled());
  let mvmapPath: string | null = null;
  let mcptPath: string | null = null;
  let recordAudio: string | boolean | undefined = undefined;
  let javaExe: string | null = null;
  let prismDir = DEFAULT_PRISM_DIR;
  let requireRuntime = false;
  let keepTemp = false;
  let asJson = false;
  let jsonOut: string | null = null;

  for (let i = 0; i < args.length; i++) {
    const a = args[i]!;
    if (a === "--versions" && args[i + 1]) versions = parseVersions(args[++i]!);
    else if (a === "--headless") headless = true;
    else if (a === "--no-headless") headless = false;
    else if (a === "--update-snapshots") updateSnapshots = true;
    else if (a === "--threshold" && args[i + 1]) threshold = Number(args[++i]!);
    else if (a === "--width" && args[i + 1]) width = Number.parseInt(args[++i]!, 10);
    else if (a === "--height" && args[i + 1]) height = Number.parseInt(args[++i]!, 10);
    else if (a === "--timeout" && args[i + 1]) timeoutSec = Number.parseInt(args[++i]!, 10);
    else if (a === "--dry-run") dryRun = true;
    else if ((a === "--marrow-dll" || a === "--dll") && args[i + 1]) marrowDll = args[++i]!;
    else if (a === "--clot" && args[i + 1]) clotPath = args[++i]!;
    else if (a === "--agent-core") {
      agentCore = true;
      if (!agentJarExplicit) agentJar = defaultAgentJar(true);
    } else if (a === "--no-agent-core") {
      agentCore = false;
      if (!agentJarExplicit) agentJar = defaultAgentJar(false);
    } else if (a === "--agent-jar" && args[i + 1]) {
      agentJar = args[++i]!;
      agentJarExplicit = true;
    } else if (a.startsWith("--agent-jar=")) {
      agentJar = a.slice("--agent-jar=".length);
      agentJarExplicit = true;
    } else if (a === "--mvmap" && args[i + 1]) mvmapPath = args[++i]!;
    else if (a.startsWith("--mvmap=")) mvmapPath = a.slice("--mvmap=".length);
    else if (a === "--mcpt" && args[i + 1]) mcptPath = args[++i]!;
    else if (a.startsWith("--mcpt=")) mcptPath = a.slice("--mcpt=".length);
    else if (a === "--record-audio") {
      const next = args[i + 1];
      if (next && !next.startsWith("--")) {
        recordAudio = resolve(next);
        i++;
      } else {
        recordAudio = true;
      }
    } else if (a.startsWith("--record-audio=")) {
      const wav = a.slice("--record-audio=".length).trim();
      if (!wav) throw new Error("Missing path after --record-audio=");
      recordAudio = resolve(wav);
    } else if (a === "--no-record-audio") {
      recordAudio = false;
    } else if (a === "--java" && args[i + 1]) javaExe = args[++i]!;
    else if (a === "--prism" && args[i + 1]) prismDir = args[++i]!;
    else if (a === "--require-runtime") requireRuntime = true;
    else if (a === "--keep-temp") keepTemp = true;
    else if (a === "--json") asJson = true;
    else if (a === "--json-out" && args[i + 1]) jsonOut = resolve(args[++i]!);
  }

  const resolvedDll = findMarrowDll(marrowDll);
  const rows = await runMcDriver({
    versions,
    headless,
    updateSnapshots,
    threshold,
    width,
    height,
    timeoutSec,
    dryRun,
    marrowDll: resolvedDll,
    clotPath,
    agentJar,
    agentCore,
    mvmapPath,
    mcptPath,
    recordAudio,
    javaExe,
    prismDir,
    requireRuntime,
    keepTemp,
  });

  if (jsonOut) {
    mkdirSync(dirname(jsonOut), { recursive: true });
    writeFileSync(jsonOut, JSON.stringify({ rows }, null, 2));
  }
  if (asJson) {
    console.log(JSON.stringify({ rows }, null, 2));
  } else {
    for (const r of rows) {
      console.log(`[mc ${r.version}] ${r.scenario.padEnd(16)} ${r.status.padEnd(25)} - ${r.detail}`);
    }
  }
  const hasFail = rows.some((r) => r.status === "fail");
  process.exit(hasFail ? (requireRuntime && !resolvedDll ? 2 : 1) : 0);
}
