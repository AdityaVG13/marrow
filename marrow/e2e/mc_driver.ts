#!/usr/bin/env bun
/**
 * Parameterized real headless Minecraft E2E runner & keyframe snapshot driver.
 *
 * Launches Minecraft `26.1.2`, `1.21.1`, and `1.7.10` (LWJGL3ify + SDL3 + RFB)
 * from PrismLauncher's cached `libraries/`, `assets/`, and `meta/` strictly
 * READ-ONLY into isolated temporary `--gameDir` folders under
 * `Temp\opencode\marrow-e2e-<ver>\`.
 *
 * Drives the live game exclusively through Marrow's own `marrow/agent` loopback
 * HTTP/1.1 API (`Authorization: Bearer <token>`, exact `Host: 127.0.0.1:<port>`,
 * zero `Origin` / `Sec-Fetch-Site` headers) — zero duplicate automation stack.
 */

import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { createConnection } from "node:net";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { inflateRawSync } from "node:zlib";
import {
  comparePngFiles,
  DEFAULT_DIFF_DIR,
  DEFAULT_THRESHOLD,
} from "./snapshot.ts";

export type McVersion = "26.1.2" | "1.21.1" | "1.7.10";
export type Mode121 = "vanilla" | "neoforge";
export type ScenarioStatus =
  | "pass"
  | "fail"
  | "pending_runtime"
  | "pending_baseline"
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
  stagedMods: { src: string; name: string }[];
  missingMods: string[];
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
  mode121: Mode121;
  marrowDll: string | null;
  clotPath: string | null;
  agentJar: string;
  javaExe: string | null;
  prismDir: string;
  requireRuntime: boolean;
  keepTemp: boolean;
}

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
const SNAPSHOTS_DIR = join(E2E_DIR, "snapshots");
const TEMP_BASE =
  process.platform === "win32"
    ? "C:\\Users\\Lukem\\AppData\\Local\\Temp\\opencode"
    : join(tmpdir(), "opencode");

const DEFAULT_PRISM_DIR =
  process.platform === "win32"
    ? join(process.env.APPDATA ?? "C:\\Users\\Lukem\\AppData\\Roaming", "PrismLauncher")
    : process.platform === "darwin"
      ? join(process.env.HOME ?? "", "Library", "Application Support", "PrismLauncher")
      : join(process.env.HOME ?? "", ".local", "share", "PrismLauncher");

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
    join(REPO_ROOT, "marrow", "dist", name),
    join(REPO_ROOT, "marrow", "runtime", "build", name),
    join(REPO_ROOT, "marrow", "host", "build", name),
    join(REPO_ROOT, "build", name),
  ].filter(Boolean);
  for (const c of candidates) {
    if (existsSync(c)) return resolve(c);
  }
  return null;
}

function defaultAgentJar(): string {
  return join(REPO_ROOT, "marrow", "host", "build", "marrow-agent.jar");
}

interface PrismRule {
  action?: string;
  os?: { name?: string; arch?: string };
}

interface PrismLibrary {
  name?: string;
  rules?: PrismRule[];
  downloads?: {
    artifact?: { path?: string };
    classifiers?: Record<string, { path?: string }>;
  };
  natives?: Record<string, string>;
  "MMC-hint"?: string;
}

interface PrismMeta {
  version?: string;
  mainClass?: string;
  assetIndex?: { id?: string };
  mainJar?: PrismLibrary;
  libraries?: PrismLibrary[];
  "+jvmArgs"?: string[];
  "+tweakers"?: string[];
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
  let ext = "jar";
  let clean = coord;
  const at = coord.indexOf("@");
  if (at >= 0) {
    ext = coord.slice(at + 1);
    clean = coord.slice(0, at);
  }
  const parts = clean.split(":");
  const grp = (parts[0] ?? "").replace(/\./g, "/");
  const art = parts[1] ?? "";
  const ver = parts[2] ?? "";
  const cls = parts[3];
  return cls ? `${grp}/${art}/${ver}/${art}-${ver}-${cls}.${ext}` : `${grp}/${art}/${ver}/${art}-${ver}.${ext}`;
}

function mavenLocalFileName(coord: string): string {
  let ext = "jar";
  let clean = coord;
  const at = coord.indexOf("@");
  if (at >= 0) {
    ext = coord.slice(at + 1);
    clean = coord.slice(0, at);
  }
  const parts = clean.split(":");
  const art = parts[1] ?? "";
  const ver = parts[2] ?? "";
  const cls = parts[3];
  return cls ? `${art}-${ver}-${cls}.${ext}` : `${art}-${ver}.${ext}`;
}

function dedupeKey(lib: PrismLibrary): string | null {
  if (!lib.name) return null;
  const clean = lib.name.split("@")[0]!;
  const parts = clean.split(":");
  if (parts.length < 3) return null;
  return parts[3] ? `${parts[0]}:${parts[1]}:${parts[3]}` : `${parts[0]}:${parts[1]}`;
}

function readJson<T>(p: string): T {
  if (!existsSync(p)) throw new Error(`Required PrismLauncher metadata missing: ${p}`);
  return JSON.parse(readFileSync(p, "utf8")) as T;
}

function buildClasspathCollector(libsDir: string, localLibDirs: string[] = []) {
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

  function addLib(lib: PrismLibrary, skipIfKeySeen = true) {
    if (!ruleAllowsHost(lib.rules)) return;
    const os = hostOsName();

    if (lib["MMC-hint"] === "local" && lib.name) {
      const fname = mavenLocalFileName(lib.name);
      for (const dir of localLibDirs) {
        const cand = join(dir, fname);
        if (existsSync(cand)) {
          addPath(cand, false);
          const k = dedupeKey(lib);
          if (k) seenKeys.add(k);
          return;
        }
      }
      missing.push(join(localLibDirs[0] ?? libsDir, fname));
      return;
    }

    const isClassifierOnlyNative = Boolean(lib.natives && !lib.downloads?.artifact?.path);
    const rel = lib.downloads?.artifact?.path ?? (!isClassifierOnlyNative && lib.name ? mavenRelPath(lib.name) : null);
    if (rel) {
      const label = `${rel} ${lib.name ?? ""}`;
      if (!isWrongArchNative(label)) {
        const k = dedupeKey(lib);
        if (!skipIfKeySeen || !k || !seenKeys.has(k)) {
          if (k) seenKeys.add(k);
          addPath(join(libsDir, ...rel.split("/")), isNativeJar(label));
        }
      }
    }

    // Legacy classifier natives entry
    const natKey = lib.natives?.[os]?.replace("${arch}", process.arch === "arm64" ? "64" : "64");
    if (natKey && lib.downloads?.classifiers?.[natKey]?.path) {
      const cRel = lib.downloads.classifiers[natKey]!.path!;
      addPath(join(libsDir, ...cRel.split("/")), true);
    }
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
  const javaExe = findJava25(prism, opts.javaExe) ?? "java";
  const gameDir = join(TEMP_BASE, `marrow-e2e-${ver}`);
  const nativesDir = join(gameDir, "natives");

  const commonMarrowJvm: string[] = [
    "-Xms1G",
    "-Xmx4G",
    `-Djava.library.path=${nativesDir}`,
    `-Dorg.lwjgl.librarypath=${nativesDir}`,
    `-javaagent:${resolve(opts.agentJar)}`,
    "--enable-native-access=ALL-UNNAMED",
    `-Dmarrow.gamedir=${gameDir}`,
    "-Dmarrow.agent=true",
  ];
  if (opts.marrowDll) commonMarrowJvm.push(`-Dmarrow.dll=${resolve(opts.marrowDll)}`);
  if (opts.clotPath) commonMarrowJvm.push(`-Dmarrow.clot=${resolve(opts.clotPath)}`);
  if (opts.headless) commonMarrowJvm.push("-Dmarrow.headless=true");

  if (ver === "26.1.2") {
    const col = buildClasspathCollector(libsDir);
    const lw = readJson<PrismMeta>(join(metaDir, "org.lwjgl3", "3.4.1.json"));
    const mc = readJson<PrismMeta>(join(metaDir, "net.minecraft", "26.1.2.json"));
    for (const l of lw.libraries ?? []) col.addLib(l);
    for (const l of mc.libraries ?? []) col.addLib(l);
    const mainJar = resolveMainJar(mc, libsDir);
    if (mainJar) col.addPath(mainJar, false);
    const assetIndex = mc.assetIndex?.id ?? "30";

    return {
      version: ver,
      javaExe,
      gameDir,
      nativesDir,
      classpath: col.cp,
      nativeJars: col.nativeJars,
      missingJars: col.missing,
      stagedMods: [],
      missingMods: [],
      jvmArgs: commonMarrowJvm,
      mainClass: mc.mainClass ?? "net.minecraft.client.main.Main",
      gameArgs: [
        "--username", "MarrowE2E",
        "--version", "26.1.2",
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

  if (ver === "1.21.1") {
    const col = buildClasspathCollector(libsDir);
    const lw = readJson<PrismMeta>(join(metaDir, "org.lwjgl3", "3.3.3.json"));
    const mc = readJson<PrismMeta>(join(metaDir, "net.minecraft", "1.21.1.json"));
    const assetIndex = mc.assetIndex?.id ?? "17";

    if (opts.mode121 === "neoforge") {
      const nf = readJson<PrismMeta>(join(metaDir, "net.neoforged", "21.1.250.json"));
      for (const l of lw.libraries ?? []) col.addLib(l);
      for (const l of nf.libraries ?? []) col.addLib(l, false);
      for (const l of mc.libraries ?? []) col.addLib(l, true);
      const installer = join(libsDir, "net", "neoforged", "neoforge", "21.1.250", "neoforge-21.1.250-installer.jar");
      const mcJar = resolveMainJar(mc, libsDir) ?? "";
      return {
        version: ver,
        javaExe,
        gameDir,
        nativesDir,
        classpath: col.cp,
        nativeJars: col.nativeJars,
        missingJars: col.missing,
        stagedMods: [],
        missingMods: [],
        jvmArgs: [
          ...commonMarrowJvm,
          `-Dforgewrapper.librariesDir=${libsDir}`,
          `-Dforgewrapper.installer=${installer}`,
          `-Dforgewrapper.minecraft=${mcJar}`,
          "-Dforgewrapper.skipHashCheck=false",
          "-Dfml.earlyprogresswindow=false",
        ],
        mainClass: "io.github.zekerzhayard.forgewrapper.installer.Main",
        gameArgs: [
          "--username", "MarrowE2E",
          "--version", "1.21.1",
          "--gameDir", gameDir,
          "--assetsDir", assetsDir,
          "--assetIndex", assetIndex,
          "--uuid", "00000000000030008000000000000001",
          "--accessToken", "0",
          "--userType", "msa",
          "--versionType", "release",
          "--width", String(opts.width),
          "--height", String(opts.height),
          "--fml.neoForgeVersion", "21.1.250",
          "--fml.fmlVersion", "4.0.44",
          "--fml.mcVersion", "1.21.1",
          "--fml.neoFormVersion", "20240808.144430",
          "--launchTarget", "forgeclient",
        ],
        assetsDir,
        assetIndex,
      };
    }

    for (const l of lw.libraries ?? []) col.addLib(l);
    for (const l of mc.libraries ?? []) col.addLib(l);
    const mainJar = resolveMainJar(mc, libsDir);
    if (mainJar) col.addPath(mainJar, false);
    return {
      version: ver,
      javaExe,
      gameDir,
      nativesDir,
      classpath: col.cp,
      nativeJars: col.nativeJars,
      missingJars: col.missing,
      stagedMods: [],
      missingMods: [],
      jvmArgs: commonMarrowJvm,
      mainClass: mc.mainClass ?? "net.minecraft.client.main.Main",
      gameArgs: [
        "--username", "MarrowE2E",
        "--version", "1.21.1",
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

  // 1.7.10: read-only LWJGL3ify + SDL3 + RFB from IE-Expert-GTNH patches
  const gtnhDir = join(prism, "instances", "IE-Expert-GTNH");
  const patchesDir = join(gtnhDir, "patches");
  const mmcPackPath = join(gtnhDir, "mmc-pack.json");
  if (!existsSync(mmcPackPath)) {
    throw new Error(`IE-Expert-GTNH mmc-pack.json missing at ${mmcPackPath}`);
  }
  const forgePatches = readJson<PrismMeta>(join(patchesDir, "me.eigenraven.lwjgl3ify.forgepatches.json"));
  const launchArgs = readJson<PrismMeta>(join(patchesDir, "me.eigenraven.lwjgl3ify.launchargs.json"));
  const lw = readJson<PrismMeta>(join(patchesDir, "org.lwjgl3.json"));
  const forge = readJson<PrismMeta>(join(patchesDir, "net.minecraftforge.json"));
  const mc = readJson<PrismMeta>(join(patchesDir, "net.minecraft.json"));

  const col = buildClasspathCollector(libsDir, [join(gtnhDir, "libraries")]);
  // Order: early forgePatches first, then forge, LWJGL3 (incl. SDL3), MC libs, MC client jar
  for (const l of forgePatches.libraries ?? []) col.addLib(l, false);
  for (const l of forge.libraries ?? []) col.addLib(l, false);
  for (const l of lw.libraries ?? []) col.addLib(l, true);
  for (const l of mc.libraries ?? []) col.addLib(l, true);
  const mainJar = resolveMainJar(mc, libsDir);
  if (mainJar) col.addPath(mainJar, false);

  const patchJvm = forgePatches["+jvmArgs"] ?? [];
  const filteredJvm: string[] = [];
  for (let i = 0; i < patchJvm.length; i++) {
    const a = patchJvm[i]!;
    if (a === "--enable-native-access" && patchJvm[i + 1] === "ALL-UNNAMED") {
      i++;
      continue;
    }
    filteredJvm.push(a);
  }

  const requiredMods = ["+unimixins-all-1.7.10-0.3.1.jar", "lwjgl3ify-3.0.39.jar"];
  const modsRoot = existsSync(join(gtnhDir, ".minecraft", "mods"))
    ? join(gtnhDir, ".minecraft", "mods")
    : join(gtnhDir, "minecraft", "mods");
  const stagedMods: { src: string; name: string }[] = [];
  const missingMods: string[] = [];
  for (const name of requiredMods) {
    const src = join(modsRoot, name);
    if (existsSync(src)) stagedMods.push({ src, name });
    else missingMods.push(src);
  }

  const assetIndex = mc.assetIndex?.id ?? "1.7.10";
  const tweakers = forge["+tweakers"] ?? ["cpw.mods.fml.common.launcher.FMLTweaker"];
  const gameArgs = [
    "--username", "MarrowE2E",
    "--version", "1.7.10",
    "--gameDir", gameDir,
    "--assetsDir", assetsDir,
    "--assetIndex", assetIndex,
    "--uuid", "00000000000030008000000000000001",
    "--accessToken", "0",
    "--userProperties", "{}",
    "--userType", "msa",
    "--versionType", "release",
    "--width", String(opts.width),
    "--height", String(opts.height),
  ];
  for (const tw of tweakers) gameArgs.push("--tweakClass", tw);

  return {
    version: ver,
    javaExe,
    gameDir,
    nativesDir,
    classpath: col.cp,
    nativeJars: col.nativeJars,
    missingJars: col.missing,
    stagedMods,
    missingMods,
    jvmArgs: [...filteredJvm, ...commonMarrowJvm],
    mainClass: launchArgs.mainClass ?? "com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread",
    gameArgs,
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
    sock.on("data", (d) => chunks.push(Buffer.isBuffer(d) ? d : Buffer.from(d)));
    sock.on("connect", () => {
      const payload = body !== undefined ? Buffer.from(body, "utf8") : Buffer.alloc(0);
      const lines = [
        `${method} ${path} HTTP/1.1`,
        `Host: 127.0.0.1:${port}`,
        `Authorization: Bearer ${token}`,
        "Connection: close",
      ];
      if (body !== undefined) {
        lines.push("Content-Type: application/json");
        lines.push(`Content-Length: ${payload.length}`);
      }
      lines.push("", "");
      sock.write(lines.join("\r\n"), "latin1");
      if (payload.length > 0) sock.write(payload);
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
      }
      res({ status, headers, body: respBody });
    });
  });
}

function killProcessTree(pid: number): void {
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
        if (parsed.port && parsed.port > 0 && parsed.token && parsed.token.length >= 16) {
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

async function runSingleVersion(ver: McVersion, opts: DriverOptions): Promise<McScenarioRow[]> {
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
      plan.missingMods.length > 0 ||
      !existsSync(opts.agentJar) ||
      !existsSync(plan.javaExe);
    const notes = [
      `cp=${plan.classpath.length}`,
      `native_jars=${plan.nativeJars.length}`,
      `staged_mods=${plan.stagedMods.length}`,
      `main=${plan.mainClass.split(".").pop()}`,
      `dll=${opts.marrowDll ? basename(opts.marrowDll) : "pending"}`,
    ];
    if (!existsSync(plan.javaExe)) notes.push(`missing_java=${plan.javaExe}`);
    if (!existsSync(opts.agentJar)) notes.push(`missing_agent=${opts.agentJar}`);
    if (plan.missingJars.length > 0) notes.push(`missing_jars=${plan.missingJars.length} (${basename(plan.missingJars[0]!)})`);
    if (plan.missingMods.length > 0) notes.push(`missing_mods=${plan.missingMods.join(",")}`);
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
      detail: "marrow.dll not built yet (build marrow/runtime or pass --marrow-dll)",
    }];
  }

  if (plan.missingJars.length > 0 || plan.missingMods.length > 0) {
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
      detail: `missing ${plan.missingJars.length} jars, ${plan.missingMods.length} mods`,
    }];
  }

  // Prepare isolated temp gameDir (PrismLauncher stays strictly read-only)
  rmSync(plan.gameDir, { recursive: true, force: true });
  mkdirSync(plan.nativesDir, { recursive: true });
  for (const nj of plan.nativeJars) extractNativesFromZip(nj, plan.nativesDir);
  if (plan.stagedMods.length > 0) {
    const modsDir = join(plan.gameDir, "mods");
    mkdirSync(modsDir, { recursive: true });
    for (const m of plan.stagedMods) copyFileSync(m.src, join(modsDir, m.name));
  }
  writeFileSync(
    join(plan.gameDir, "options.txt"),
    [
      "pauseOnLostFocus:false",
      "enableVsync:false",
      "maxFps:260",
      "soundCategory_master:0.0",
      "skipMultiplayerWarning:true",
      "onboardAccessibility:false",
      "tutorialStep:none",
      "renderDistance:8",
      "guiScale:2",
      "",
    ].join("\n"),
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
      const verOk =
        mcVer === ver ||
        mcVer === VERSION_IDS[ver] ||
        String(mcVer ?? "").includes(ver);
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

    // 2. GET /tree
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
        detail: ok ? `valid JSON (${text.length} B)` : `HTTP ${resp.status}`,
      });
    }

    // 3. POST /act (key KeyB tap) + wait 3 frames + verify drawer node in /tree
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
        await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 3 }));
        const tr = await agentHttp(port, token, "GET", "/tree");
        const parsed = tr.status === 200 ? JSON.parse(new TextDecoder().decode(tr.body)) : null;
        const hasDrawer = parsed !== null && containsDrawerNode(parsed);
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

    // 4. GET /bench (best-effort telemetry for report)
    try {
      const br = await agentHttp(port, token, "GET", "/bench");
      if (br.status === 200) {
        const b = JSON.parse(new TextDecoder().decode(br.body)) as Record<string, unknown>;
        fps = readNum(b, "fps", "fps_ewma", "avg_fps") ?? fps;
      }
    } catch {}

    // 5. GET /screenshot?stage=final -> compare against golden baseline
    {
      const keyframe = "drawer";
      const t0 = performance.now();
      const shot = await agentHttp(port, token, "GET", "/screenshot?stage=final");
      if (shot.status !== 200 || shot.body.length < 33) {
        rows.push({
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
        });
      } else {
        const actualPath = join(plan.gameDir, `${keyframe}.png`);
        writeFileSync(actualPath, shot.body);
        const goldenPath = join(SNAPSHOTS_DIR, ver, `${keyframe}.png`);
        if (opts.updateSnapshots) {
          mkdirSync(dirname(goldenPath), { recursive: true });
          writeFileSync(goldenPath, shot.body);
          rows.push({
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
          });
        } else if (!existsSync(goldenPath)) {
          rows.push({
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
          });
        } else {
          const diffOut = join(DEFAULT_DIFF_DIR, `${ver}-${keyframe}-diff.png`);
          const diff = comparePngFiles(actualPath, goldenPath, {
            threshold: opts.threshold,
            diffOutPath: diffOut,
          });
          rows.push({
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
          });
        }
      }
    }

    // 6. POST /act (quit) -> verify clean exit 0 within 10 s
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
      detail: `${String(e)} (logs: ${stdoutLog})`,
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
  return out.length > 0 ? out : ["26.1.2", "1.21.1", "1.7.10"];
}

if (import.meta.main) {
  const args = process.argv.slice(2);
  let versions: McVersion[] = ["26.1.2", "1.21.1", "1.7.10"];
  let headless = true;
  let updateSnapshots = false;
  let threshold = DEFAULT_THRESHOLD;
  let width = 1280;
  let height = 720;
  let timeoutSec = 120;
  let dryRun = false;
  let mode121: Mode121 = "vanilla";
  let marrowDll: string | null = null;
  let clotPath: string | null = null;
  let agentJar = defaultAgentJar();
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
    else if (a === "--121-mode" && args[i + 1]) {
      const m = args[++i]!;
      if (m === "vanilla" || m === "neoforge") mode121 = m;
    } else if (a === "--marrow-dll" && args[i + 1]) marrowDll = args[++i]!;
    else if (a === "--clot" && args[i + 1]) clotPath = args[++i]!;
    else if (a === "--agent-jar" && args[i + 1]) agentJar = args[++i]!;
    else if (a === "--java" && args[i + 1]) javaExe = args[++i]!;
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
    mode121,
    marrowDll: resolvedDll,
    clotPath,
    agentJar,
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
      console.log(`[mc ${r.version}] ${r.scenario.padEnd(16)} ${r.status.padEnd(16)} — ${r.detail}`);
    }
  }
  const hasFail = rows.some((r) => r.status === "fail");
  process.exit(hasFail ? (requireRuntime && !resolvedDll ? 2 : 1) : 0);
}