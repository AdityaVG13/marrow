#!/usr/bin/env bun
/**
 * Marrow Benchmark Harness - Standalone Legacy JAR / Mixin / JSON Tax Auditor
 *
 * Matches `marrow audit-legacy` semantics: scans any PrismLauncher `mods/` directory
 * strictly read-only, parses ZIP Central Directories directly (zero external deps,
 * only inflates tiny metadata JSON/TOML/MF entries), and reports class, JSON, asset,
 * Mixin, access-widener/transformer, and Jar-in-Jar overhead.
 *
 * Usage:
 *   bun tests/bench/audit_mods_dir.ts [--dir <label>=<path> | <path>]... [--all-prism] [--recursive] [--out <jsonPath>]
 */

import { existsSync, mkdirSync, readdirSync, readFileSync, statSync } from "node:fs";
import { homedir } from "node:os";
import { basename, dirname, isAbsolute, join, relative, resolve, sep } from "node:path";
import { inflateRawSync } from "node:zlib";

const REPO_ROOT = resolve(import.meta.dir, "..", "..");
const DEFAULT_OUT = join(import.meta.dir, "receipts", "legacy_tax_audit.json");
const DEFAULT_PRISM = process.env.PRISM_ROOT
  ? resolve(process.env.PRISM_ROOT)
  : process.platform === "win32"
    ? join(process.env.APPDATA ?? join(homedir(), "AppData", "Roaming"), "PrismLauncher")
    : process.platform === "darwin"
      ? join(homedir(), "Library", "Application Support", "PrismLauncher")
      : join(homedir(), ".local", "share", "PrismLauncher");

const MAX_INFLATE_BYTES = 4 * 1024 * 1024;
const MAX_WALK_DEPTH = 32;
const td = new TextDecoder("utf-8", { fatal: false });

class CliError extends Error {}

interface TargetDir {
  label: string;
  dir: string;
  sourceRef: string;
}

interface CliArgs {
  targets: TargetDir[];
  allPrism: boolean;
  recursive: boolean;
  outPath: string;
}

function nextArg(argv: string[], index: number, flag: string): string {
  const val = argv[index + 1];
  if (val === undefined) throw new CliError(`Missing value for ${flag}`);
  if (val.includes("\0")) throw new CliError(`NUL byte not allowed in ${flag}`);
  return val;
}

function formatPortableRef(p: string): string {
  const abs = resolve(p);
  const relRepo = relative(REPO_ROOT, abs);
  if (relRepo !== "" && relRepo !== ".." && !relRepo.startsWith(`..${sep}`) && !isAbsolute(relRepo)) {
    return relRepo.replace(/\\/g, "/");
  }
  const relHome = relative(homedir(), abs);
  if (relHome !== "" && relHome !== ".." && !relHome.startsWith(`..${sep}`) && !isAbsolute(relHome)) {
    return `~/${relHome.replace(/\\/g, "/")}`;
  }
  return basename(abs) || abs.replace(/\\/g, "/");
}

function parseDirTarget(val: string): TargetDir {
  if (!val.trim()) throw new CliError("--dir value must not be empty");
  const eq = val.indexOf("=");
  const prefix = eq > 0 ? val.slice(0, eq) : "";
  if (eq > 0 && !prefix.includes("\\") && !prefix.includes("/") && !prefix.includes(":")) {
    const rawDir = val.slice(eq + 1);
    if (!rawDir.trim()) throw new CliError(`Missing directory path after '=' in --dir ${val}`);
    const dir = resolve(rawDir);
    return { label: prefix, dir, sourceRef: prefix };
  }
  const dir = resolve(val);
  return {
    label: basename(resolve(dir, "..")) || basename(dir),
    dir,
    sourceRef: formatPortableRef(dir),
  };
}

function printUsage(): void {
  console.log(
    "Usage: bun tests/bench/audit_mods_dir.ts [--dir <label>=<path> | <path>]... [--all-prism] [--recursive] [--out <jsonPath>]"
  );
}

function parseArgs(argv: string[]): CliArgs | null {
  const targets: TargetDir[] = [];
  let allPrism = false;
  let recursive = false;
  let outPath = DEFAULT_OUT;

  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "-h" || a === "--help") {
      printUsage();
      return null;
    } else if (a === "--dir") {
      targets.push(parseDirTarget(nextArg(argv, i++, a)));
    } else if (a === "--all-prism") {
      allPrism = true;
    } else if (a === "--recursive") {
      recursive = true;
    } else if (a === "--out") {
      const raw = nextArg(argv, i++, a);
      if (!raw.trim()) throw new CliError("--out path must not be empty");
      outPath = resolve(raw);
    } else {
      throw new CliError(`Unknown argument: ${a}`);
    }
  }
  return { targets, allPrism, recursive, outPath };
}

function defaultPrismTargets(all: boolean): TargetDir[] {
  const names = all
    ? [
        "Bloodstream 1.21.1",
        "Distantly Optimized",
        "All the Mods 10- To the Sky   ATM10SKY",
        "Enigmatica2Expert-1.93a",
        "IE-Expert-GTNH",
      ]
    : ["Bloodstream 1.21.1", "Distantly Optimized"];

  const out: TargetDir[] = [];
  for (const name of names) {
    const base = join(DEFAULT_PRISM, "instances", name);
    const mc = existsSync(join(base, "minecraft"))
      ? join(base, "minecraft")
      : join(base, ".minecraft");
    out.push({
      label: name,
      dir: join(mc, "mods"),
      sourceRef: `PrismLauncher/instances/${name}/mods`,
    });
  }
  return out;
}

// ---------------------------------------------------------------------------
// Minimal ZIP Central Directory parser (supports ZIP32 + ZIP64 EOCD)
// ---------------------------------------------------------------------------

interface ZipEntry {
  name: string;
  method: number;
  compressedSize: number;
  uncompressedSize: number;
  localHeaderOffset: number;
}

function readU64(dv: DataView, off: number): number {
  const lo = dv.getUint32(off, true);
  const hi = dv.getUint32(off + 4, true);
  return hi * 4294967296 + lo;
}

function parseZipEntries(buf: Uint8Array): { entries: ZipEntry[]; error?: string } {
  const len = buf.byteLength;
  if (len < 22) return { entries: [], error: "file_too_small_for_zip" };
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);

  // Locate EOCD signature 0x06054b50 scanning backwards up to 65557 bytes
  const minOff = Math.max(0, len - 65557);
  let eocdOff = -1;
  for (let i = len - 22; i >= minOff; i--) {
    if (
      buf[i] === 0x50 &&
      buf[i + 1] === 0x4b &&
      buf[i + 2] === 0x05 &&
      buf[i + 3] === 0x06
    ) {
      const commentLen = dv.getUint16(i + 20, true);
      if (i + 22 + commentLen === len) {
        eocdOff = i;
        break;
      }
    }
  }
  if (eocdOff < 0) return { entries: [], error: "eocd_not_found" };

  let totalEntries = dv.getUint16(eocdOff + 10, true);
  let cdSize = dv.getUint32(eocdOff + 12, true);
  let cdOffset = dv.getUint32(eocdOff + 16, true);

  // Handle ZIP64 EOCD locator (20 bytes before EOCD)
  if (
    (totalEntries === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff) &&
    eocdOff >= 20 &&
    dv.getUint32(eocdOff - 20, true) === 0x07064b50
  ) {
    const z64Off = readU64(dv, eocdOff - 12);
    if (
      Number.isSafeInteger(z64Off) &&
      z64Off >= 0 &&
      z64Off <= len - 56 &&
      dv.getUint32(z64Off, true) === 0x06064b50
    ) {
      totalEntries = readU64(dv, z64Off + 32);
      cdSize = readU64(dv, z64Off + 40);
      cdOffset = readU64(dv, z64Off + 48);
    }
  }

  if (
    !Number.isSafeInteger(totalEntries) ||
    !Number.isSafeInteger(cdOffset) ||
    !Number.isSafeInteger(cdSize) ||
    totalEntries < 0 ||
    cdOffset < 0 ||
    cdSize < 0 ||
    cdOffset > len ||
    cdSize > len - cdOffset
  ) {
    return { entries: [], error: "central_dir_out_of_bounds" };
  }

  const entries: ZipEntry[] = [];
  let pos = cdOffset;
  const cdEnd = cdOffset + cdSize;
  while (pos + 46 <= cdEnd && entries.length < totalEntries) {
    if (dv.getUint32(pos, true) !== 0x02014b50) {
      return { entries, error: `bad_cd_header_at_${pos}` };
    }
    const method = dv.getUint16(pos + 10, true);
    let compSize = dv.getUint32(pos + 20, true);
    let uncompSize = dv.getUint32(pos + 24, true);
    const nameLen = dv.getUint16(pos + 28, true);
    const extraLen = dv.getUint16(pos + 30, true);
    const commentLen = dv.getUint16(pos + 32, true);
    let localOff = dv.getUint32(pos + 42, true);

    const nameStart = pos + 46;
    const nextPos = nameStart + nameLen + extraLen + commentLen;
    if (nextPos > cdEnd) {
      return { entries, error: `truncated_cd_entry_at_${pos}` };
    }
    const name = td.decode(buf.subarray(nameStart, nameStart + nameLen));

    // Parse ZIP64 extra field (tag 0x0001) if needed
    if (compSize === 0xffffffff || uncompSize === 0xffffffff || localOff === 0xffffffff) {
      let ex = nameStart + nameLen;
      const exEnd = ex + extraLen;
      while (ex + 4 <= exEnd) {
        const tag = dv.getUint16(ex, true);
        const sz = dv.getUint16(ex + 2, true);
        if (sz > exEnd - (ex + 4)) break;
        let cur = ex + 4;
        if (tag === 0x0001) {
          if (uncompSize === 0xffffffff && cur + 8 <= ex + 4 + sz) {
            uncompSize = readU64(dv, cur);
            cur += 8;
          }
          if (compSize === 0xffffffff && cur + 8 <= ex + 4 + sz) {
            compSize = readU64(dv, cur);
            cur += 8;
          }
          if (localOff === 0xffffffff && cur + 8 <= ex + 4 + sz) {
            localOff = readU64(dv, cur);
            cur += 8;
          }
          break;
        }
        ex += 4 + sz;
      }
    }

    entries.push({
      name,
      method,
      compressedSize: compSize,
      uncompressedSize: uncompSize,
      localHeaderOffset: localOff,
    });
    pos = nextPos;
  }

  return { entries };
}

function readZipEntryBytes(buf: Uint8Array, entry: ZipEntry): Uint8Array | null {
  if (
    !Number.isSafeInteger(entry.uncompressedSize) ||
    !Number.isSafeInteger(entry.compressedSize) ||
    !Number.isSafeInteger(entry.localHeaderOffset) ||
    entry.uncompressedSize < 0 ||
    entry.compressedSize < 0 ||
    entry.uncompressedSize > MAX_INFLATE_BYTES
  ) {
    return null;
  }
  const off = entry.localHeaderOffset;
  if (off < 0 || off > buf.byteLength - 30) return null;
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  if (dv.getUint32(off, true) !== 0x04034b50) return null;
  const nameLen = dv.getUint16(off + 26, true);
  const extraLen = dv.getUint16(off + 28, true);
  const dataStart = off + 30 + nameLen + extraLen;
  if (dataStart > buf.byteLength || entry.compressedSize > buf.byteLength - dataStart) return null;
  const slice = buf.subarray(dataStart, dataStart + entry.compressedSize);
  if (entry.method === 0) return slice.byteLength <= MAX_INFLATE_BYTES ? slice : null;
  if (entry.method === 8) {
    try {
      const out = inflateRawSync(slice, { maxOutputLength: MAX_INFLATE_BYTES });
      return new Uint8Array(out.buffer, out.byteOffset, out.byteLength);
    } catch {
      return null;
    }
  }
  return null;
}

function readZipEntryText(buf: Uint8Array, entry: ZipEntry): string | null {
  const bytes = readZipEntryBytes(buf, entry);
  return bytes ? td.decode(bytes) : null;
}

// ---------------------------------------------------------------------------
// Per-JAR metadata & tax analysis
// ---------------------------------------------------------------------------

function stripJsonComments(src: string): string {
  // Handle occasional trailing commas or // comments in mod metadata JSONs
  return src
    .replace(/^\uFEFF/, "")
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/^\s*\/\/.*$/gm, "")
    .replace(/,\s*([}\]])/g, "$1");
}

function parseManifest(text: string): Record<string, string> {
  // Unfold RFC822/JAR continuation lines (leading single space)
  const unfolded = text.replace(/\r?\n /g, "");
  const out: Record<string, string> = {};
  for (const line of unfolded.split(/\r?\n/)) {
    const idx = line.indexOf(":");
    if (idx > 0) {
      out[line.slice(0, idx).trim()] = line.slice(idx + 1).trim();
    }
  }
  return out;
}

function parseTomlMods(text: string): { modId: string | null; version: string | null; mixins: string[] } {
  const mixins: string[] = [];
  let modId: string | null = null;
  let version: string | null = null;
  let inMods = false;
  let inMixins = false;

  for (const raw of text.split(/\r?\n/)) {
    const line = raw.replace(/#.*$/, "").trim();
    if (!line) continue;
    if (line.startsWith("[[")) {
      inMods = /^\[\[mods\]\]$/i.test(line);
      inMixins = /^\[\[mixins\]\]$/i.test(line);
      continue;
    }
    if (line.startsWith("[")) {
      inMods = false;
      inMixins = false;
      continue;
    }
    let m: RegExpExecArray | null;
    if (inMods) {
      if (!modId && (m = /^modId\s*=\s*["']([^"']+)["']/.exec(line))) modId = m[1];
      if (!version && (m = /^version\s*=\s*["']([^"']+)["']/.exec(line))) version = m[1];
    } else if (inMixins) {
      if ((m = /^config\s*=\s*["']([^"']+)["']/.exec(line))) mixins.push(m[1]);
    }
  }
  return { modId, version, mixins };
}

function auditJar(filePath: string) {
  const fileName = basename(filePath);
  let jarBytes = 0;
  let buf: Uint8Array = new Uint8Array(0);
  let readError: string | undefined;
  try {
    jarBytes = statSync(filePath).size;
    const raw = readFileSync(filePath);
    buf = new Uint8Array(raw.buffer, raw.byteOffset, raw.byteLength);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException)?.code;
    readError = code ? `read_failed:${code}` : "read_failed";
  }

  const { entries, error } = readError
    ? { entries: [] as ZipEntry[], error: readError }
    : parseZipEntries(buf);
  const byName = new Map<string, ZipEntry>();
  for (const e of entries) byName.set(e.name, e);

  let uncompressedBytes = 0;
  let totalFiles = 0;
  let classFiles = 0;
  let classBytes = 0;
  let jsonFiles = 0;
  let jsonBytes = 0;
  let recipeJsonFiles = 0;
  let langJsonFiles = 0;
  let modelJsonFiles = 0;
  let textureFiles = 0;
  let textureBytes = 0;
  let audioFiles = 0;
  let audioBytes = 0;
  let shaderFiles = 0;
  let shaderBytes = 0;
  let nativeLibs = 0;
  let nativeBytes = 0;
  let nestedJars = 0;
  let nestedJarBytes = 0;
  let accessWideners = 0;
  let accessTransformers = 0;
  let refmaps = 0;
  let kotlinBundled = false;
  let asmBundled = false;

  const heuristicMixins = new Set<string>();
  const parseWarnings: string[] = [];
  if (error) parseWarnings.push(error);

  for (const e of entries) {
    if (e.name.endsWith("/")) continue;
    totalFiles++;
    uncompressedBytes += e.uncompressedSize;
    const lower = e.name.toLowerCase();

    if (lower.endsWith(".class")) {
      classFiles++;
      classBytes += e.uncompressedSize;
      if (lower.startsWith("kotlin/") || lower.startsWith("kotlinx/")) kotlinBundled = true;
      if (lower.startsWith("org/objectweb/asm/")) asmBundled = true;
    } else if (lower.endsWith(".json")) {
      jsonFiles++;
      jsonBytes += e.uncompressedSize;
      if (lower.includes("/recipe/") || lower.includes("/recipes/")) recipeJsonFiles++;
      else if (lower.includes("/lang/")) langJsonFiles++;
      else if (lower.includes("/models/")) modelJsonFiles++;
      if (lower.endsWith("refmap.json") || lower.includes(".refmap.json")) refmaps++;
      else if (
        (lower.endsWith(".mixins.json") ||
          lower.endsWith("-mixins.json") ||
          /^mixins\.[^/]+\.json$/.test(lower)) &&
        !lower.includes("refmap")
      ) {
        heuristicMixins.add(e.name);
      }
    } else if (lower.endsWith(".png") || lower.endsWith(".png.mcmeta")) {
      textureFiles++;
      textureBytes += e.uncompressedSize;
    } else if (lower.endsWith(".ogg") || lower.endsWith(".wav")) {
      audioFiles++;
      audioBytes += e.uncompressedSize;
    } else if (
      lower.endsWith(".glsl") ||
      lower.endsWith(".vsh") ||
      lower.endsWith(".fsh") ||
      lower.endsWith(".gsh") ||
      lower.endsWith(".csh")
    ) {
      shaderFiles++;
      shaderBytes += e.uncompressedSize;
    } else if (lower.endsWith(".dll") || lower.endsWith(".so") || lower.endsWith(".dylib")) {
      nativeLibs++;
      nativeBytes += e.uncompressedSize;
    } else if (lower.endsWith(".jar")) {
      nestedJars++;
      nestedJarBytes += e.uncompressedSize;
      const base = lower.slice(lower.lastIndexOf("/") + 1);
      if (base.startsWith("kotlin-stdlib") || base.startsWith("kotlin-reflect") || base.startsWith("kotlinx-")) {
        kotlinBundled = true;
      }
      if (/^asm(-[a-z]+)?-\d/.test(base)) {
        asmBundled = true;
      }
    } else if (lower.endsWith(".accesswidener")) {
      accessWideners++;
    } else if (lower.endsWith("accesstransformer.cfg") || lower.endsWith("_at.cfg")) {
      accessTransformers++;
    }
  }

  let loaderFormat = "unknown";
  let modId: string | null = null;
  let modVersion: string | null = null;
  const declaredMixins = new Set<string>();

  // Fabric metadata
  const fabricEnt = byName.get("fabric.mod.json");
  if (fabricEnt) {
    loaderFormat = "fabric";
    const txt = readZipEntryText(buf, fabricEnt);
    if (txt) {
      try {
        const j = JSON.parse(stripJsonComments(txt));
        if (typeof j.id === "string") modId = j.id;
        if (typeof j.version === "string") modVersion = j.version;
        if (Array.isArray(j.mixins)) {
          for (const mx of j.mixins) {
            if (typeof mx === "string") declaredMixins.add(mx);
            else if (mx && typeof mx.config === "string") declaredMixins.add(mx.config);
          }
        }
      } catch {
        parseWarnings.push("fabric_mod_json_parse_failed");
      }
    }
  }

  // NeoForge metadata
  const neoEnt = byName.get("META-INF/neoforge.mods.toml");
  if (neoEnt) {
    loaderFormat = loaderFormat === "fabric" ? "fabric+neoforge" : "neoforge";
    const txt = readZipEntryText(buf, neoEnt);
    if (txt) {
      const parsed = parseTomlMods(txt);
      if (!modId && parsed.modId) modId = parsed.modId;
      if (!modVersion && parsed.version) modVersion = parsed.version;
      for (const mx of parsed.mixins) declaredMixins.add(mx);
    }
  }

  // Forge metadata (1.13+)
  const forgeEnt = byName.get("META-INF/mods.toml");
  if (forgeEnt) {
    if (loaderFormat === "unknown") loaderFormat = "forge";
    const txt = readZipEntryText(buf, forgeEnt);
    if (txt) {
      const parsed = parseTomlMods(txt);
      if (!modId && parsed.modId) modId = parsed.modId;
      if (!modVersion && parsed.version) modVersion = parsed.version;
      for (const mx of parsed.mixins) declaredMixins.add(mx);
    }
  }

  // Legacy mcmod.info (1.7.10 / 1.12.2)
  const legacyEnt = byName.get("mcmod.info");
  if (legacyEnt && loaderFormat === "unknown") {
    loaderFormat = "forge_legacy";
    const txt = readZipEntryText(buf, legacyEnt);
    if (txt) {
      try {
        const j = JSON.parse(stripJsonComments(txt));
        const arr = Array.isArray(j) ? j : Array.isArray(j.modList) ? j.modList : [];
        if (arr[0]?.modid) modId = String(arr[0].modid);
        if (arr[0]?.version) modVersion = String(arr[0].version);
      } catch {
        parseWarnings.push("mcmod_info_parse_failed");
      }
    }
  }

  // MANIFEST.MF MixinConfigs
  const mfEnt = byName.get("META-INF/MANIFEST.MF");
  if (mfEnt) {
    const txt = readZipEntryText(buf, mfEnt);
    if (txt) {
      const mf = parseManifest(txt);
      if (mf.MixinConfigs) {
        for (const part of mf.MixinConfigs.split(",")) {
          const c = part.trim();
          if (c) declaredMixins.add(c);
        }
      }
      if (modVersion === "${file.jarVersion}" && mf["Implementation-Version"]) {
        modVersion = mf["Implementation-Version"];
      }
      if (loaderFormat === "unknown" && mf.FMLModType === "LIBRARY") loaderFormat = "library";
    }
  }

  // Merge declared + heuristic mixin configs and count mixin classes
  const allMixinConfigs = new Set<string>([...declaredMixins, ...heuristicMixins]);
  let mixinTargetClasses = 0;
  let mixinInjectorsClient = 0;
  let mixinInjectorsServer = 0;
  let mixinInjectorsCommon = 0;
  const mixinConfigList: string[] = [];

  for (const cfgName of allMixinConfigs) {
    const ent = byName.get(cfgName);
    if (!ent) continue;
    mixinConfigList.push(cfgName);
    const txt = readZipEntryText(buf, ent);
    if (!txt) continue;
    try {
      const j = JSON.parse(stripJsonComments(txt));
      const c = Array.isArray(j.mixins) ? j.mixins.length : 0;
      const cl = Array.isArray(j.client) ? j.client.length : 0;
      const sv = Array.isArray(j.server) ? j.server.length : 0;
      mixinInjectorsCommon += c;
      mixinInjectorsClient += cl;
      mixinInjectorsServer += sv;
      mixinTargetClasses += c + cl + sv;
    } catch {
      parseWarnings.push(`mixin_json_parse_failed:${cfgName}`);
    }
  }

  return {
    file: fileName,
    mod_id: modId,
    mod_version: modVersion,
    loader_format: loaderFormat,
    jar_bytes: jarBytes,
    uncompressed_bytes: uncompressedBytes,
    total_files: totalFiles,
    class_files: classFiles,
    class_bytes: classBytes,
    json_files: jsonFiles,
    json_bytes: jsonBytes,
    recipe_json_files: recipeJsonFiles,
    lang_json_files: langJsonFiles,
    model_json_files: modelJsonFiles,
    texture_files: textureFiles,
    texture_bytes: textureBytes,
    audio_files: audioFiles,
    audio_bytes: audioBytes,
    shader_files: shaderFiles,
    shader_bytes: shaderBytes,
    native_libs: nativeLibs,
    native_bytes: nativeBytes,
    nested_jars: nestedJars,
    nested_jar_bytes: nestedJarBytes,
    mixin_config_count: mixinConfigList.length,
    mixin_configs: mixinConfigList.sort(),
    mixin_class_count: mixinTargetClasses,
    mixin_breakdown: {
      common: mixinInjectorsCommon,
      client: mixinInjectorsClient,
      server: mixinInjectorsServer,
    },
    access_wideners: accessWideners,
    access_transformers: accessTransformers,
    refmaps,
    kotlin_runtime_bundled: kotlinBundled,
    asm_bundled: asmBundled,
    parse_warnings: parseWarnings,
  };
}

function collectJars(dir: string, recursive: boolean): { jars: string[]; disabled: number } {
  const jars: string[] = [];
  let disabled = 0;
  function walk(cur: string, depth: number) {
    if (depth > MAX_WALK_DEPTH) return;
    for (const ent of readdirSync(cur, { withFileTypes: true })) {
      const fp = join(cur, ent.name);
      if (ent.isDirectory() && recursive) {
        walk(fp, depth + 1);
      } else if (ent.isFile()) {
        const lower = ent.name.toLowerCase();
        if (lower.endsWith(".jar")) jars.push(fp);
        else if (lower.endsWith(".jar.disabled") || lower.endsWith(".disabled")) disabled++;
      }
    }
  }
  walk(dir, 0);
  jars.sort();
  return { jars, disabled };
}

function auditDirectory(target: TargetDir, recursive: boolean) {
  let isDir = false;
  try {
    isDir = statSync(target.dir).isDirectory();
  } catch {
    isDir = false;
  }
  if (!isDir) {
    return { label: target.label, source_ref: target.sourceRef, present: false };
  }
  const t0 = performance.now();
  const { jars, disabled } = collectJars(target.dir, recursive);
  const perJar = jars.map((p) => auditJar(p));
  const scanMs = Math.round((performance.now() - t0) * 10) / 10;

  const sum = (fn: (j: ReturnType<typeof auditJar>) => number) =>
    perJar.reduce((acc, j) => acc + fn(j), 0);

  const jarBytes = sum((j) => j.jar_bytes);
  const uncompressedBytes = sum((j) => j.uncompressed_bytes);
  const totals = {
    active_jar_count: perJar.length,
    disabled_jar_count: disabled,
    jar_bytes: jarBytes,
    uncompressed_bytes: uncompressedBytes,
    compression_ratio: jarBytes > 0 ? Math.round((uncompressedBytes / jarBytes) * 100) / 100 : null,
    total_files: sum((j) => j.total_files),
    class_files: sum((j) => j.class_files),
    class_bytes: sum((j) => j.class_bytes),
    json_files: sum((j) => j.json_files),
    json_bytes: sum((j) => j.json_bytes),
    recipe_json_files: sum((j) => j.recipe_json_files),
    lang_json_files: sum((j) => j.lang_json_files),
    model_json_files: sum((j) => j.model_json_files),
    texture_files: sum((j) => j.texture_files),
    texture_bytes: sum((j) => j.texture_bytes),
    audio_files: sum((j) => j.audio_files),
    audio_bytes: sum((j) => j.audio_bytes),
    shader_files: sum((j) => j.shader_files),
    shader_bytes: sum((j) => j.shader_bytes),
    native_libs: sum((j) => j.native_libs),
    native_bytes: sum((j) => j.native_bytes),
    nested_jars: sum((j) => j.nested_jars),
    nested_jar_bytes: sum((j) => j.nested_jar_bytes),
    mixin_config_count: sum((j) => j.mixin_config_count),
    mixin_class_count: sum((j) => j.mixin_class_count),
    mods_with_mixins: perJar.filter((j) => j.mixin_config_count > 0).length,
    access_wideners: sum((j) => j.access_wideners),
    access_transformers: sum((j) => j.access_transformers),
    refmaps: sum((j) => j.refmaps),
    jars_bundling_kotlin: perJar.filter((j) => j.kotlin_runtime_bundled).length,
    jars_bundling_asm: perJar.filter((j) => j.asm_bundled).length,
    parse_warning_count: sum((j) => j.parse_warnings.length),
  };

  const topBy = (fn: (j: ReturnType<typeof auditJar>) => number, n = 5) =>
    [...perJar]
      .sort((a, b) => fn(b) - fn(a))
      .slice(0, n)
      .filter((j) => fn(j) > 0)
      .map((j) => ({ file: j.file, mod_id: j.mod_id, value: fn(j) }));

  return {
    label: target.label,
    source_ref: target.sourceRef,
    present: true,
    recursive,
    scan_ms: scanMs,
    totals,
    top_5: {
      by_jar_bytes: topBy((j) => j.jar_bytes),
      by_class_files: topBy((j) => j.class_files),
      by_json_files: topBy((j) => j.json_files),
      by_mixin_classes: topBy((j) => j.mixin_class_count),
      by_nested_jars: topBy((j) => j.nested_jars),
    },
    jars: perJar,
  };
}

function fmtMiB(b: number): string {
  return `${(b / (1024 * 1024)).toFixed(2)} MiB`;
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!args) return;
  const targets = args.targets.length > 0 ? args.targets : defaultPrismTargets(args.allPrism);

  const audits = targets.map((t) => auditDirectory(t, args.recursive));

  const receipt = {
    schema_version: "marrow.receipt/1",
    receipt_type: "legacy_tax_audit",
    generated_at: new Date().toISOString(),
    generator: "tests/bench/audit_mods_dir.ts",
    host: { platform: process.platform, arch: process.arch, bun_version: Bun.version },
    notes: [
      "Read-only ZIP Central Directory scan matching `marrow audit-legacy` semantics.",
      "Only top-level JAR entries are counted in class/json/asset totals; embedded Jar-in-Jar archives are counted under nested_jars / nested_jar_bytes without double-counting.",
      "mixin_class_count sums the entries in mixins[], client[], and server[] inside every declared or heuristic mixin config JSON in each JAR.",
    ],
    audits,
  };

  mkdirSync(dirname(args.outPath), { recursive: true });
  await Bun.write(args.outPath, JSON.stringify(receipt, null, 2) + "\n");
  console.log(`[audit_mods_dir] wrote ${relative(REPO_ROOT, args.outPath).replace(/\\/g, "/")}`);
  for (const a of audits) {
    if (!a.present || !("totals" in a)) {
      console.log(`  - ${a.label}: MISSING`);
      continue;
    }
    const t = a.totals;
    console.log(
      `  - ${a.label}: ${t.active_jar_count} JARs (+${t.nested_jars} JiJ, ${t.disabled_jar_count} disabled) | ` +
        `${fmtMiB(t.jar_bytes)} zip / ${fmtMiB(t.uncompressed_bytes)} raw | ` +
        `${t.class_files} .class | ${t.json_files} .json | ` +
        `${t.mixin_config_count} mixin cfgs (${t.mixin_class_count} mixin classes) | ${a.scan_ms} ms`
    );
  }
}

main().catch((err) => {
  const msg = err instanceof Error ? err.message : String(err);
  console.error(`[audit_mods_dir] ERROR: ${msg}`);
  process.exit(err instanceof CliError ? 2 : 1);
});