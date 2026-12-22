#!/usr/bin/env bun
/**
 * Strict 1:1 upstream pixel-diff A/B parity harness for Marrow.
 *
 * Compares Marrow screenshots against canonical upstream NeoForge (1.21.1) or
 * vanilla golden baselines defined in `tests/e2e/parity_cases.json`. Checks
 * both full-frame normalized RGBA MAE (default 0.002) and exact cropped GUI or
 * 3D-model region MAE (default 0.001, plus changed-pixel percentage <= 0.5%).
 *
 * Uses `marrow diff-png` when a compiled CLI binary is available (writing
 * exact pure-TypeScript PNG crop pairs into a temporary folder deleted in
 * `finally`), and otherwise uses Marrow's pure-Bun PNG codec and 5x diff
 * comparator in `tests/e2e/snapshot.ts`.
 *
 * Usage:
 *   bun tests/e2e/mod_parity.ts --list [--mod <name>] [--case <id>] [--ref-dir <dir>] [--json]
 *   bun tests/e2e/mod_parity.ts --compare <ref-dir> <marrow-dir> [options]
 *   bun tests/e2e/mod_parity.ts --crop-only <in.png> <x,y,w,h> <out.png> [--json]
 *   bun tests/e2e/mod_parity.ts --check-missing <ref-dir> [--mod <name>] [--case <id>] [--strict] [--json]
 *   bun tests/e2e/mod_parity.ts --self-test [--json]
 */

import { randomBytes } from "node:crypto";
import {
  existsSync,
  lstatSync,
  mkdirSync,
  readFileSync,
  realpathSync,
  rmSync,
  statSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, isAbsolute, join, resolve } from "node:path";
import { findMarrowExe } from "./prop_suite.ts";
import {
  compareRgba,
  DEFAULT_AMPLIFY,
  decodePng,
  encodePng,
  type RgbaImage,
  resolveSafeReadPath,
  resolveSafeWritePath,
} from "./snapshot.ts";

export type CropRect = [number, number, number, number];
export type ReferenceMode = "upstream_neoforge" | "golden";
export type DiffEngineOption = "auto" | "marrow" | "ts";
export type ResolvedDiffEngine = "marrow" | "ts";
export type CaseStatus = "PASS" | "FAIL" | "MISSING_REF" | "MISSING_ACTUAL";

export interface ParityCamera {
  x: number;
  y: number;
  z: number;
  yaw: number;
  pitch: number;
}

export interface ParityDefaults {
  seed: number;
  seed_hex?: string;
  width: number;
  height: number;
  guiScale: number;
  time: number;
  weather: string;
  env?: Record<string, string>;
  max_mae_full: number;
  max_mae_crop: number;
  max_changed_pixel_pct: number;
}

export interface ParityCase {
  id: string;
  mod: string;
  kind?: string;
  title?: string;
  description?: string;
  reference_mode: ReferenceMode;
  golden_path?: string;
  mc_version: string;
  camera: ParityCamera;
  crop?: CropRect;
  max_mae_full: number;
  max_mae_crop: number;
  max_changed_pixel_pct: number;
  setup?: string;
}

export interface ParityManifest {
  version: number;
  defaults: ParityDefaults;
  cases: ParityCase[];
}

export interface ParityCaseResult {
  id: string;
  mod: string;
  mc_version: string;
  reference_mode: ReferenceMode;
  full_mae: number | null;
  crop_mae: number | null;
  full_changed_pct: number | null;
  crop_changed_pct: number | null;
  changed_pct: number | null;
  full_max_channel_delta: number | null;
  crop_max_channel_delta: number | null;
  max_mae_full: number;
  max_mae_crop: number;
  max_changed_pixel_pct: number;
  crop: CropRect | null;
  full_passed: boolean | null;
  crop_passed: boolean | null;
  status: CaseStatus;
  diff_path: string | null;
  full_diff_path: string | null;
  crop_diff_path: string | null;
  ref_path: string | null;
  actual_path: string | null;
  engine: ResolvedDiffEngine | null;
  failure_reasons: string[];
}

export interface ParityReportSummary {
  total: number;
  pass: number;
  fail: number;
  missing_ref: number;
  missing_actual: number;
  ok: boolean;
}

export interface ParityReport {
  version: 1;
  generated_at: string;
  manifest: string;
  ref_dir: string;
  marrow_dir: string;
  diff_dir: string;
  engine: ResolvedDiffEngine;
  strict: boolean;
  summary: ParityReportSummary;
  results: ParityCaseResult[];
}

interface RegionDiffResult {
  dimensionMismatch: boolean;
  actualWidth: number;
  actualHeight: number;
  expectedWidth: number;
  expectedHeight: number;
  mae: number;
  changedPixels: number;
  totalPixels: number;
  changedPct: number;
  maxChannelDelta: number;
  maePassed: boolean;
  changedPassed: boolean;
  diffPath: string | null;
}

interface CompareOptions {
  manifest: ParityManifest;
  manifestPath: string;
  cases: ParityCase[];
  refDir: string;
  marrowDir: string;
  outDiffsDir?: string;
  strict?: boolean;
  engine?: DiffEngineOption;
  marrowExe?: string | null;
  alwaysDiff?: boolean;
}

const E2E_DIR = dirname(resolve(import.meta.path));
const REPO_ROOT = resolve(E2E_DIR, "..", "..");
export const DEFAULT_CASES_PATH = join(E2E_DIR, "parity_cases.json");
const TEMP_BASE =
  process.platform === "win32"
    ? "C:\\Users\\Lukem\\AppData\\Local\\Temp\\opencode"
    : join(tmpdir(), "opencode");
export const DEFAULT_DIFF_DIR = join(TEMP_BASE, "marrow-parity-diffs");
export const CANONICAL_SEED = 0x6d6172726f77;
const CASE_ID_RE = /^[a-z0-9][a-z0-9_-]*$/;
const MOD_NAME_RE = /^[a-z0-9][a-z0-9_-]*$/;

export function assertSafePathSyntax(rawPath: string, label: string): string {
  if (typeof rawPath !== "string" || rawPath.trim().length === 0) {
    throw new Error(`Invalid ${label}: path must be a non-empty string`);
  }
  if (/[\x00-\x1f\x7f]/.test(rawPath)) {
    throw new Error(`Invalid ${label}: path contains control or NUL characters`);
  }
  const trimmed = rawPath.trim();
  if (/^(?:\\\\|\/\/)/.test(trimmed)) {
    throw new Error(`Invalid ${label}: UNC and device paths are not allowed ('${trimmed}')`);
  }
  const hasDrivePrefix = /^[A-Za-z]:/.test(trimmed);
  if (hasDrivePrefix && !/^[A-Za-z]:[\\/]/.test(trimmed)) {
    throw new Error(`Invalid ${label}: drive-relative paths are not allowed ('${trimmed}')`);
  }
  if (trimmed.indexOf(":", hasDrivePrefix ? 2 : 0) !== -1) {
    throw new Error(`Invalid ${label}: unexpected ':' in path ('${trimmed}')`);
  }
  const withoutDrive = hasDrivePrefix ? trimmed.slice(2) : trimmed;
  for (const seg of withoutDrive.split(/[\\/]+/)) {
    if (seg === "..") {
      throw new Error(`Path traversal rejected in ${label}: '${trimmed}' contains '..'`);
    }
  }
  return trimmed;
}

function canonicalizeNoDangling(target: string, label: string): string {
  const resolved = resolve(target);
  const tail: string[] = [];
  let cur = resolved;
  while (true) {
    try {
      lstatSync(cur);
      const real = realpathSync(cur);
      return tail.length === 0 ? real : join(real, ...tail.reverse());
    } catch (err) {
      const code = (err as NodeJS.ErrnoException | null)?.code;
      if (code === "ENOENT") {
        let isDangling = false;
        try {
          isDangling = lstatSync(cur).isSymbolicLink();
        } catch {
          isDangling = false;
        }
        if (isDangling) {
          throw new Error(`Dangling symlink rejected in ${label}: '${target}'`);
        }
        const parent = dirname(cur);
        if (parent === cur) return resolved;
        tail.push(basename(cur));
        cur = parent;
        continue;
      }
      throw new Error(
        `Cannot resolve ${label} '${target}': ${code ?? (err instanceof Error ? err.message : String(err))}`
      );
    }
  }
}

export function resolveSafeInputDir(rawDir: string, label: string): string {
  const cleaned = assertSafePathSyntax(rawDir, label);
  const resolved = resolve(process.cwd(), cleaned);
  let st: ReturnType<typeof statSync>;
  try {
    st = statSync(resolved);
  } catch (err) {
    const e = err as NodeJS.ErrnoException;
    throw new Error(`Cannot access ${label} '${resolved}': ${e.code ?? e.message}`);
  }
  if (!st.isDirectory()) {
    throw new Error(`Invalid ${label} '${resolved}': not a directory`);
  }
  return realpathSync(resolved);
}

export function resolveSafeOutputDir(rawDir: string, label: string): string {
  const cleaned = assertSafePathSyntax(rawDir, label);
  const resolved = resolve(process.cwd(), cleaned);
  try {
    const st = lstatSync(resolved);
    if (st.isSymbolicLink()) {
      throw new Error(`Symlink target rejected in ${label}: '${rawDir}'`);
    }
    if (!st.isDirectory()) {
      throw new Error(`Invalid ${label} '${resolved}': existing path is not a directory`);
    }
    return realpathSync(resolved);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | null)?.code;
    if (code !== "ENOENT") throw err;
  }
  return canonicalizeNoDangling(resolved, label);
}

export function resolveSafeInputFile(rawFile: string, label: string, allowedRoot?: string): string {
  const cleaned = assertSafePathSyntax(rawFile, label);
  if (allowedRoot !== undefined) {
    if (isAbsolute(cleaned)) {
      throw new Error(`Invalid ${label}: expected relative path inside '${allowedRoot}'`);
    }
    return resolveSafeReadPath(cleaned, label, allowedRoot);
  }
  const resolved = canonicalizeNoDangling(resolve(process.cwd(), cleaned), label);
  let st: ReturnType<typeof statSync>;
  try {
    st = statSync(resolved);
  } catch (err) {
    const e = err as NodeJS.ErrnoException;
    throw new Error(`Cannot read ${label} '${resolved}': ${e.code ?? e.message}`);
  }
  if (!st.isFile()) {
    throw new Error(`Invalid ${label} '${resolved}': not a regular file`);
  }
  return resolved;
}

export function resolveSafeOutputFile(rawFile: string, label: string, allowedRoot?: string): string {
  const cleaned = assertSafePathSyntax(rawFile, label);
  if (/[\\/]$/.test(cleaned)) {
    throw new Error(`Invalid ${label}: output path must name a file, not a directory ('${cleaned}')`);
  }
  if (allowedRoot !== undefined) {
    return resolveSafeWritePath(cleaned, label, allowedRoot);
  }
  const resolved = resolve(process.cwd(), cleaned);
  try {
    const st = lstatSync(resolved);
    if (st.isSymbolicLink()) {
      throw new Error(`Symlink target rejected in ${label}: '${rawFile}'`);
    }
    if (st.isDirectory()) {
      throw new Error(`Invalid ${label}: output path is an existing directory ('${rawFile}')`);
    }
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | null)?.code;
    if (code !== "ENOENT") throw err;
  }
  return canonicalizeNoDangling(resolved, label);
}

function assertSafeCaseId(id: string): string {
  if (typeof id !== "string" || !CASE_ID_RE.test(id)) {
    throw new Error(`Invalid case id '${id}': expected ${CASE_ID_RE.source}`);
  }
  return id;
}

function assertSafeModName(mod: string): string {
  if (typeof mod !== "string" || !MOD_NAME_RE.test(mod)) {
    throw new Error(`Invalid mod name '${mod}': expected ${MOD_NAME_RE.source}`);
  }
  return mod;
}

function buildSubprocessEnv(): Record<string, string | undefined> {
  return {
    ...process.env,
    ALSOFT_DRIVERS: "null",
  };
}

function makeTempDir(prefix: string): string {
  const dir = join(TEMP_BASE, `${prefix}-${process.pid}-${randomBytes(6).toString("hex")}`);
  mkdirSync(dir, { recursive: true });
  return dir;
}

export function parseCropRect(raw: string): CropRect {
  const parts = raw.split(",").map((s) => s.trim());
  if (parts.length !== 4 || parts.some((p) => !/^\d+$/.test(p))) {
    throw new Error(`Invalid crop rect '${raw}': expected four non-negative integers x,y,w,h`);
  }
  const nums = parts.map((p) => Number.parseInt(p, 10));
  const [x, y, w, h] = nums as [number, number, number, number];
  if (!nums.every(Number.isSafeInteger) || w <= 0 || h <= 0) {
    throw new Error(`Invalid crop rect '${raw}': width and height must be positive integers`);
  }
  return [x, y, w, h];
}

export function validateCropInBounds(width: number, height: number, crop: CropRect): string | null {
  const [x, y, w, h] = crop;
  if (!Number.isInteger(x) || !Number.isInteger(y) || !Number.isInteger(w) || !Number.isInteger(h)) {
    return `crop [${crop.join(",")}] must contain integers`;
  }
  if (x < 0 || y < 0 || w <= 0 || h <= 0) {
    return `crop [${crop.join(",")}] must have non-negative x,y and positive w,h`;
  }
  if (x + w > width || y + h > height) {
    return `crop [${crop.join(",")}] exceeds image bounds ${width}x${height}`;
  }
  return null;
}

export function cropRgba(img: RgbaImage, crop: CropRect): RgbaImage {
  const boundsErr = validateCropInBounds(img.width, img.height, crop);
  if (boundsErr !== null) {
    throw new Error(`Cannot crop image: ${boundsErr}`);
  }
  const [x, y, w, h] = crop;
  const out = new Uint8Array(w * h * 4);
  const srcStride = img.width * 4;
  const dstStride = w * 4;
  for (let row = 0; row < h; row++) {
    const srcOff = (y + row) * srcStride + x * 4;
    out.set(img.data.subarray(srcOff, srcOff + dstStride), row * dstStride);
  }
  return { width: w, height: h, data: out };
}

export function cropPngFile(
  inPath: string,
  crop: CropRect,
  outPath: string,
  opts?: { inRoot?: string; outRoot?: string }
): { input: string; output: string; sourceWidth: number; sourceHeight: number; crop: CropRect } {
  const safeIn = resolveSafeInputFile(inPath, "input PNG", opts?.inRoot);
  const safeOut = resolveSafeOutputFile(outPath, "output PNG", opts?.outRoot);
  const raw = new Uint8Array(readFileSync(safeIn));
  const img = decodePng(raw);
  const cropped = cropRgba(img, crop);
  const encoded = encodePng(cropped, { filter: 0, colorType: 6, bitDepth: 8, level: 6 });
  mkdirSync(dirname(safeOut), { recursive: true });
  writeFileSync(safeOut, encoded);
  return {
    input: safeIn,
    output: safeOut,
    sourceWidth: img.width,
    sourceHeight: img.height,
    crop,
  };
}

function validateNumberInRange(val: unknown, min: number, max: number, label: string): number {
  if (typeof val !== "number" || !Number.isFinite(val) || val < min || val > max) {
    throw new Error(`Invalid ${label}: expected finite number in [${min}, ${max}]`);
  }
  return val;
}

export function loadManifest(manifestPath = DEFAULT_CASES_PATH): {
  path: string;
  manifest: ParityManifest;
} {
  const safePath = resolveSafeInputFile(manifestPath, "parity manifest");
  let parsed: unknown;
  try {
    parsed = JSON.parse(readFileSync(safePath, "utf8"));
  } catch (err) {
    throw new Error(
      `Failed to parse parity manifest '${safePath}': ${err instanceof Error ? err.message : String(err)}`
    );
  }
  if (!parsed || typeof parsed !== "object") {
    throw new Error(`Invalid parity manifest '${safePath}': root must be an object`);
  }
  const obj = parsed as Record<string, unknown>;
  if (obj.version !== 1) {
    throw new Error(`Unsupported parity manifest version: ${String(obj.version)}`);
  }
  if (!obj.defaults || typeof obj.defaults !== "object") {
    throw new Error("Invalid parity manifest: missing defaults object");
  }
  const def = obj.defaults as Record<string, unknown>;
  const width = validateNumberInRange(def.width, 1, 16384, "defaults.width");
  const height = validateNumberInRange(def.height, 1, 16384, "defaults.height");
  validateNumberInRange(def.seed, 0, Number.MAX_SAFE_INTEGER, "defaults.seed");
  validateNumberInRange(def.guiScale, 1, 16, "defaults.guiScale");
  validateNumberInRange(def.time, 0, 24000, "defaults.time");
  if (typeof def.weather !== "string" || def.weather.length === 0) {
    throw new Error("Invalid defaults.weather");
  }
  validateNumberInRange(def.max_mae_full, 0, 1, "defaults.max_mae_full");
  validateNumberInRange(def.max_mae_crop, 0, 1, "defaults.max_mae_crop");
  validateNumberInRange(def.max_changed_pixel_pct, 0, 100, "defaults.max_changed_pixel_pct");

  if (!Array.isArray(obj.cases) || obj.cases.length === 0) {
    throw new Error("Invalid parity manifest: cases must be a non-empty array");
  }
  const seen = new Set<string>();
  const cases: ParityCase[] = [];
  for (let i = 0; i < obj.cases.length; i++) {
    const raw = obj.cases[i] as Record<string, unknown> | null;
    if (!raw || typeof raw !== "object") {
      throw new Error(`Invalid parity case at index ${i}`);
    }
    const id = assertSafeCaseId(String(raw.id ?? ""));
    if (seen.has(id)) {
      throw new Error(`Duplicate parity case id '${id}'`);
    }
    seen.add(id);
    const mod = assertSafeModName(String(raw.mod ?? ""));
    const refMode = raw.reference_mode;
    if (refMode !== "upstream_neoforge" && refMode !== "golden") {
      throw new Error(`Invalid reference_mode on '${id}': ${String(refMode)}`);
    }
    if (typeof raw.mc_version !== "string" || raw.mc_version.trim().length === 0) {
      throw new Error(`Invalid mc_version on '${id}'`);
    }
    const cam = raw.camera as Record<string, unknown> | null;
    if (!cam || typeof cam !== "object") {
      throw new Error(`Missing camera object on '${id}'`);
    }
    for (const k of ["x", "y", "z", "yaw", "pitch"] as const) {
      if (typeof cam[k] !== "number" || !Number.isFinite(cam[k])) {
        throw new Error(`Invalid camera.${k} on '${id}'`);
      }
    }
    const maxMaeFull = validateNumberInRange(raw.max_mae_full, 0, 1, `${id}.max_mae_full`);
    const maxMaeCrop = validateNumberInRange(raw.max_mae_crop, 0, 1, `${id}.max_mae_crop`);
    const maxChangedPct = validateNumberInRange(
      raw.max_changed_pixel_pct,
      0,
      100,
      `${id}.max_changed_pixel_pct`
    );
    let crop: CropRect | undefined;
    if (raw.crop !== undefined && raw.crop !== null) {
      if (!Array.isArray(raw.crop) || raw.crop.length !== 4) {
        throw new Error(`Invalid crop on '${id}': expected [x, y, w, h]`);
      }
      crop = raw.crop as CropRect;
      const err = validateCropInBounds(width, height, crop);
      if (err !== null) {
        throw new Error(`Invalid crop on '${id}': ${err}`);
      }
    }
    let goldenPath: string | undefined;
    if (raw.golden_path !== undefined && raw.golden_path !== null) {
      if (typeof raw.golden_path !== "string" || isAbsolute(raw.golden_path.trim())) {
        throw new Error(`Invalid golden_path on '${id}': expected relative path`);
      }
      resolveSafeReadPath(raw.golden_path, `${id}.golden_path`, REPO_ROOT);
      goldenPath = raw.golden_path.trim();
    }
    cases.push({
      id,
      mod,
      kind: typeof raw.kind === "string" ? raw.kind : undefined,
      title: typeof raw.title === "string" ? raw.title : undefined,
      description: typeof raw.description === "string" ? raw.description : undefined,
      reference_mode: refMode,
      golden_path: goldenPath,
      mc_version: raw.mc_version,
      camera: {
        x: cam.x as number,
        y: cam.y as number,
        z: cam.z as number,
        yaw: cam.yaw as number,
        pitch: cam.pitch as number,
      },
      crop,
      max_mae_full: maxMaeFull,
      max_mae_crop: maxMaeCrop,
      max_changed_pixel_pct: maxChangedPct,
      setup: typeof raw.setup === "string" ? raw.setup : undefined,
    });
  }
  return {
    path: safePath,
    manifest: {
      version: 1,
      defaults: def as unknown as ParityDefaults,
      cases,
    },
  };
}

export function selectCases(
  allCases: ParityCase[],
  filters: { caseIds?: string[]; mods?: string[]; all?: boolean }
): ParityCase[] {
  const caseIds = filters.caseIds ?? [];
  const mods = filters.mods ?? [];
  if (filters.all || (caseIds.length === 0 && mods.length === 0)) {
    return [...allCases];
  }
  const knownIds = new Set(allCases.map((c) => c.id));
  const knownMods = new Set(allCases.map((c) => c.mod));
  for (const id of caseIds) {
    if (!knownIds.has(id)) {
      throw new Error(`Unknown --case id '${id}'. Run --list to view valid cases.`);
    }
  }
  for (const mod of mods) {
    if (!knownMods.has(mod)) {
      throw new Error(
        `Unknown --mod '${mod}'. Valid mods: ${[...knownMods].sort().join(", ")}`
      );
    }
  }
  const idSet = new Set(caseIds);
  const modSet = new Set(mods);
  return allCases.filter((c) => idSet.has(c.id) || modSet.has(c.mod));
}

function resolveDiffEngine(
  requested: DiffEngineOption,
  explicitExe?: string | null
): { engine: ResolvedDiffEngine; marrowExe: string | null } {
  if (explicitExe !== undefined && explicitExe !== null) {
    const safeExe = resolveSafeInputFile(explicitExe, "marrow binary");
    if (requested === "ts") {
      return { engine: "ts", marrowExe: null };
    }
    return { engine: "marrow", marrowExe: safeExe };
  }
  if (requested === "ts") {
    return { engine: "ts", marrowExe: null };
  }
  const envExe = process.env.MARROW_EXE ? assertSafePathSyntax(process.env.MARROW_EXE, "MARROW_EXE") : null;
  const found = findMarrowExe(envExe);
  if (requested === "marrow") {
    if (!found) {
      throw new Error("Requested --engine marrow, but marrow CLI binary was not found. Pass --marrow-exe <path> or use --engine auto.");
    }
    return { engine: "marrow", marrowExe: found };
  }
  if (found) {
    return { engine: "marrow", marrowExe: found };
  }
  return { engine: "ts", marrowExe: null };
}

function findCasePng(rootDir: string, c: ParityCase, label: string): string | null {
  const candidates = [`${c.id}.png`, join(c.mod, `${c.id}.png`)];
  for (const rel of candidates) {
    const safe = resolveSafeReadPath(rel, `${label} for '${c.id}'`, rootDir);
    try {
      const st = statSync(safe);
      if (st.isFile()) return safe;
    } catch (err) {
      const code = (err as NodeJS.ErrnoException | null)?.code;
      if (code !== "ENOENT") throw err;
    }
  }
  return null;
}

function writePngFile(img: RgbaImage, outPath: string): string {
  const encoded = encodePng(img, { filter: 0, colorType: 6, bitDepth: 8, level: 6 });
  mkdirSync(dirname(outPath), { recursive: true });
  writeFileSync(outPath, encoded);
  return outPath;
}

function diffViaTs(
  actualImg: RgbaImage,
  refImg: RgbaImage,
  maxMae: number,
  maxChangedPct: number,
  diffOutPath: string | null,
  alwaysDiff: boolean
): RegionDiffResult {
  const { diff, diffImage } = compareRgba(actualImg, refImg, {
    threshold: maxMae,
    amplify: DEFAULT_AMPLIFY,
  });
  const maePassed = !diff.dimensionMismatch && diff.passed;
  const changedPassed = !diff.dimensionMismatch && diff.changedPixelPct <= maxChangedPct;
  const failed = !maePassed || !changedPassed;
  let written: string | null = null;
  if (diffOutPath !== null && (failed || (alwaysDiff && diff.changedPixels > 0))) {
    written = writePngFile(diffImage, diffOutPath);
  }
  return {
    dimensionMismatch: diff.dimensionMismatch,
    actualWidth: diff.width,
    actualHeight: diff.height,
    expectedWidth: diff.expectedWidth,
    expectedHeight: diff.expectedHeight,
    mae: diff.mae,
    changedPixels: diff.changedPixels,
    totalPixels: diff.totalPixels,
    changedPct: diff.changedPixelPct,
    maxChannelDelta: diff.maxChannelDelta,
    maePassed,
    changedPassed,
    diffPath: written,
  };
}

function diffViaMarrow(
  marrowExe: string,
  actualPath: string,
  refPath: string,
  maxMae: number,
  maxChangedPct: number,
  diffOutPath: string | null,
  alwaysDiff: boolean
): RegionDiffResult {
  if (diffOutPath !== null) {
    mkdirSync(dirname(diffOutPath), { recursive: true });
    rmSync(diffOutPath, { force: true });
  }
  const args = [
    marrowExe,
    "diff-png",
    actualPath,
    refPath,
    "--json",
    "--threshold",
    String(maxMae),
  ];
  if (diffOutPath !== null) {
    args.push("--out-diff", diffOutPath);
    if (alwaysDiff) args.push("--always-diff");
  }
  const proc = Bun.spawnSync(args, {
    env: buildSubprocessEnv(),
    stdout: "pipe",
    stderr: "pipe",
  });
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
    const actualImg = decodePng(new Uint8Array(readFileSync(actualPath)));
    const refImg = decodePng(new Uint8Array(readFileSync(refPath)));
    return diffViaTs(actualImg, refImg, maxMae, maxChangedPct, diffOutPath, alwaysDiff);
  }
  if (proc.exitCode !== 0 && proc.exitCode !== 1) {
    throw new Error(
      `marrow diff-png failed (exit ${proc.exitCode}): ${String(parsed.error ?? (stderr || stdout))}`
    );
  }
  const changedPixels = Number(parsed.changed_pixels ?? 0);
  const totalPixels = Number(parsed.total_pixels ?? 0);
  const exactChangedPct = totalPixels > 0 ? (changedPixels / totalPixels) * 100 : 0;
  const mae = Number(parsed.mae ?? 0);
  const maePassed = parsed.passed === true;
  const changedPassed = exactChangedPct <= maxChangedPct;
  const failed = !maePassed || !changedPassed;
  let finalDiffPath: string | null =
    typeof parsed.diff_path === "string" && parsed.diff_path.length > 0 ? parsed.diff_path : null;
  if (!failed && !alwaysDiff && diffOutPath !== null && existsSync(diffOutPath)) {
    rmSync(diffOutPath, { force: true });
    finalDiffPath = null;
  }
  return {
    dimensionMismatch: false,
    actualWidth: Number(parsed.width ?? 0),
    actualHeight: Number(parsed.height ?? 0),
    expectedWidth: Number(parsed.width ?? 0),
    expectedHeight: Number(parsed.height ?? 0),
    mae,
    changedPixels,
    totalPixels,
    changedPct: exactChangedPct,
    maxChannelDelta: Number(parsed.max_channel_delta ?? 0),
    maePassed,
    changedPassed,
    diffPath: finalDiffPath,
  };
}

function recordRegionFailures(
  scope: "full" | "crop",
  res: RegionDiffResult,
  maxMae: number,
  maxChangedPct: number,
  reasons: string[]
): void {
  if (res.dimensionMismatch) {
    reasons.push(
      `${scope}: dimension mismatch (${res.actualWidth}x${res.actualHeight} vs ${res.expectedWidth}x${res.expectedHeight})`
    );
    return;
  }
  if (!res.maePassed) {
    reasons.push(`${scope}: MAE ${res.mae.toFixed(6)} > ${maxMae}`);
  }
  if (!res.changedPassed) {
    reasons.push(`${scope}: changed ${res.changedPct.toFixed(4)}% > ${maxChangedPct}%`);
  }
}

export function compareCases(opts: CompareOptions): ParityReport {
  const refDir = resolveSafeInputDir(opts.refDir, "reference directory");
  const marrowDir = resolveSafeInputDir(opts.marrowDir, "Marrow screenshot directory");
  const diffDir = resolveSafeOutputDir(opts.outDiffsDir ?? DEFAULT_DIFF_DIR, "diff output directory");
  const strict = opts.strict ?? false;
  const alwaysDiff = opts.alwaysDiff ?? false;
  const { engine, marrowExe } = resolveDiffEngine(opts.engine ?? "auto", opts.marrowExe);

  const results: ParityCaseResult[] = [];
  let tempCropDir: string | null = null;

  try {
    for (const c of opts.cases) {
      const refPath = findCasePng(refDir, c, "reference PNG");
      const actualPath = findCasePng(marrowDir, c, "Marrow PNG");
      const base: Omit<
        ParityCaseResult,
        | "full_mae"
        | "crop_mae"
        | "full_changed_pct"
        | "crop_changed_pct"
        | "changed_pct"
        | "full_max_channel_delta"
        | "crop_max_channel_delta"
        | "full_passed"
        | "crop_passed"
        | "status"
        | "diff_path"
        | "full_diff_path"
        | "crop_diff_path"
        | "engine"
        | "failure_reasons"
      > = {
        id: c.id,
        mod: c.mod,
        mc_version: c.mc_version,
        reference_mode: c.reference_mode,
        max_mae_full: c.max_mae_full,
        max_mae_crop: c.max_mae_crop,
        max_changed_pixel_pct: c.max_changed_pixel_pct,
        crop: c.crop ?? null,
        ref_path: refPath,
        actual_path: actualPath,
      };

      if (refPath === null) {
        results.push({
          ...base,
          full_mae: null,
          crop_mae: null,
          full_changed_pct: null,
          crop_changed_pct: null,
          changed_pct: null,
          full_max_channel_delta: null,
          crop_max_channel_delta: null,
          full_passed: null,
          crop_passed: null,
          status: "MISSING_REF",
          diff_path: null,
          full_diff_path: null,
          crop_diff_path: null,
          engine: null,
          failure_reasons:
            actualPath === null
              ? [`missing reference PNG (${c.id}.png) and Marrow PNG`]
              : [`missing reference PNG (${c.id}.png)`],
        });
        continue;
      }
      if (actualPath === null) {
        results.push({
          ...base,
          full_mae: null,
          crop_mae: null,
          full_changed_pct: null,
          crop_changed_pct: null,
          changed_pct: null,
          full_max_channel_delta: null,
          crop_max_channel_delta: null,
          full_passed: null,
          crop_passed: null,
          status: "MISSING_ACTUAL",
          diff_path: null,
          full_diff_path: null,
          crop_diff_path: null,
          engine: null,
          failure_reasons: [`missing Marrow PNG (${c.id}.png)`],
        });
        continue;
      }

      const fullDiffCandidate = resolveSafeWritePath(`${c.id}-full-diff.png`, "full diff PNG", diffDir);
      const cropDiffCandidate = resolveSafeWritePath(`${c.id}-crop-diff.png`, "crop diff PNG", diffDir);
      const reasons: string[] = [];

      let refImg: RgbaImage | null = null;
      let actualImg: RgbaImage | null = null;
      const loadDecoded = (): { ref: RgbaImage; actual: RgbaImage } => {
        if (!refImg) refImg = decodePng(new Uint8Array(readFileSync(refPath)));
        if (!actualImg) actualImg = decodePng(new Uint8Array(readFileSync(actualPath)));
        return { ref: refImg, actual: actualImg };
      };

      try {
        let fullRes: RegionDiffResult;
        if (engine === "marrow" && marrowExe !== null) {
          fullRes = diffViaMarrow(
            marrowExe,
            actualPath,
            refPath,
            c.max_mae_full,
            c.max_changed_pixel_pct,
            fullDiffCandidate,
            alwaysDiff
          );
        } else {
          const { ref, actual } = loadDecoded();
          fullRes = diffViaTs(
            actual,
            ref,
            c.max_mae_full,
            c.max_changed_pixel_pct,
            fullDiffCandidate,
            alwaysDiff
          );
        }
        recordRegionFailures("full", fullRes, c.max_mae_full, c.max_changed_pixel_pct, reasons);
        const fullPassed = !fullRes.dimensionMismatch && fullRes.maePassed && fullRes.changedPassed;

        let cropRes: RegionDiffResult | null = null;
        let cropPassed: boolean | null = null;
        if (c.crop !== undefined) {
          const { ref, actual } = loadDecoded();
          const refBoundsErr = validateCropInBounds(ref.width, ref.height, c.crop);
          const actualBoundsErr = validateCropInBounds(actual.width, actual.height, c.crop);
          if (refBoundsErr !== null || actualBoundsErr !== null) {
            cropPassed = false;
            if (refBoundsErr !== null) reasons.push(`crop(ref): ${refBoundsErr}`);
            if (actualBoundsErr !== null) reasons.push(`crop(actual): ${actualBoundsErr}`);
          } else {
            const refCrop = cropRgba(ref, c.crop);
            const actualCrop = cropRgba(actual, c.crop);
            if (engine === "marrow" && marrowExe !== null) {
              if (tempCropDir === null) tempCropDir = makeTempDir("marrow-parity-crops");
              const tmpRef = resolveSafeWritePath(`${c.id}-ref.png`, "temp ref crop", tempCropDir);
              const tmpAct = resolveSafeWritePath(`${c.id}-actual.png`, "temp actual crop", tempCropDir);
              try {
                writePngFile(refCrop, tmpRef);
                writePngFile(actualCrop, tmpAct);
                cropRes = diffViaMarrow(
                  marrowExe,
                  tmpAct,
                  tmpRef,
                  c.max_mae_crop,
                  c.max_changed_pixel_pct,
                  cropDiffCandidate,
                  alwaysDiff
                );
              } finally {
                rmSync(tmpRef, { force: true });
                rmSync(tmpAct, { force: true });
              }
            } else {
              cropRes = diffViaTs(
                actualCrop,
                refCrop,
                c.max_mae_crop,
                c.max_changed_pixel_pct,
                cropDiffCandidate,
                alwaysDiff
              );
            }
            recordRegionFailures("crop", cropRes, c.max_mae_crop, c.max_changed_pixel_pct, reasons);
            cropPassed = !cropRes.dimensionMismatch && cropRes.maePassed && cropRes.changedPassed;
          }
        }

        const passed = fullPassed && (cropPassed === null || cropPassed);
        const primaryDiff =
          cropRes?.diffPath && cropPassed === false
            ? cropRes.diffPath
            : fullRes.diffPath ?? cropRes?.diffPath ?? null;

        results.push({
          ...base,
          full_mae: fullRes.mae,
          crop_mae: cropRes ? cropRes.mae : null,
          full_changed_pct: fullRes.changedPct,
          crop_changed_pct: cropRes ? cropRes.changedPct : null,
          changed_pct: cropRes ? cropRes.changedPct : fullRes.changedPct,
          full_max_channel_delta: fullRes.maxChannelDelta,
          crop_max_channel_delta: cropRes ? cropRes.maxChannelDelta : null,
          full_passed: fullPassed,
          crop_passed: cropPassed,
          status: passed ? "PASS" : "FAIL",
          diff_path: primaryDiff,
          full_diff_path: fullRes.diffPath,
          crop_diff_path: cropRes ? cropRes.diffPath : null,
          engine,
          failure_reasons: reasons,
        });
      } catch (err) {
        results.push({
          ...base,
          full_mae: null,
          crop_mae: null,
          full_changed_pct: null,
          crop_changed_pct: null,
          changed_pct: null,
          full_max_channel_delta: null,
          crop_max_channel_delta: null,
          full_passed: false,
          crop_passed: c.crop ? false : null,
          status: "FAIL",
          diff_path: null,
          full_diff_path: null,
          crop_diff_path: null,
          engine,
          failure_reasons: [err instanceof Error ? err.message : String(err)],
        });
      }
    }
  } finally {
    if (tempCropDir !== null) {
      rmSync(tempCropDir, { recursive: true, force: true });
    }
  }

  let pass = 0;
  let fail = 0;
  let missingRef = 0;
  let missingActual = 0;
  for (const r of results) {
    if (r.status === "PASS") pass++;
    else if (r.status === "FAIL") fail++;
    else if (r.status === "MISSING_REF") missingRef++;
    else missingActual++;
  }

  return {
    version: 1,
    generated_at: new Date().toISOString(),
    manifest: opts.manifestPath,
    ref_dir: refDir,
    marrow_dir: marrowDir,
    diff_dir: diffDir,
    engine,
    strict,
    summary: {
      total: results.length,
      pass,
      fail,
      missing_ref: missingRef,
      missing_actual: missingActual,
      ok: results.length > 0 && pass === results.length,
    },
    results,
  };
}

export function computeCompareExitCode(report: ParityReport): number {
  if (report.summary.total === 0) return 2;
  if (report.summary.fail > 0) return 1;
  if (report.summary.missing_ref > 0 || report.summary.missing_actual > 0) {
    return report.strict ? 2 : 1;
  }
  return 0;
}

function fmtOpt(val: number | null, digits: number, suffix = ""): string {
  if (val === null || !Number.isFinite(val)) return "-";
  return `${val.toFixed(digits)}${suffix}`;
}

export function formatMarkdownReport(report: ParityReport): string {
  const s = report.summary;
  const lines: string[] = [
    "# Marrow 1:1 Pixel-Diff Parity Report",
    "",
    `- Status: **${s.ok ? "PASS" : "FAIL"}** (${s.pass}/${s.total} pass, ${s.fail} fail, ${s.missing_ref} missing ref, ${s.missing_actual} missing actual)`,
    `- Engine: \`${report.engine}\` | Strict: \`${report.strict}\``,
    `- Reference dir: \`${report.ref_dir}\``,
    `- Marrow dir: \`${report.marrow_dir}\``,
    "",
    "| Case | Mod | MC | Full MAE | Crop MAE | Changed % | Max Crop | Status | Diff |",
    "|---|---|---|---:|---:|---:|---:|---|---|",
  ];
  for (const r of report.results) {
    const diffCell = r.diff_path ? `\`${basename(r.diff_path)}\`` : "-";
    lines.push(
      `| \`${r.id}\` | ${r.mod} | ${r.mc_version} | ${fmtOpt(r.full_mae, 6)} | ${fmtOpt(r.crop_mae, 6)} | ${fmtOpt(r.changed_pct, 4, "%")} | ${r.max_mae_crop.toFixed(4)} | ${r.status} | ${diffCell} |`
    );
  }
  const failing = report.results.filter((r) => r.status !== "PASS");
  if (failing.length > 0) {
    lines.push("", "## Details", "");
    for (const r of failing) {
      lines.push(`- \`${r.id}\` (${r.status}): ${r.failure_reasons.join("; ")}`);
    }
  }
  lines.push("");
  return lines.join("\n");
}

function formatListMarkdown(
  cases: ParityCase[],
  manifest: ParityManifest,
  refDir: string | null
): string {
  const lines: string[] = [
    `Parity cases (${cases.length}) | seed ${manifest.defaults.seed_hex ?? CANONICAL_SEED} | ${manifest.defaults.width}x${manifest.defaults.height} | guiScale ${manifest.defaults.guiScale}`,
    "",
    "| Case | Mod | MC | Ref Mode | Crop [x,y,w,h] | Full / Crop / Chg% | Status |",
    "|---|---|---|---|---|---|---|",
  ];
  for (const c of cases) {
    let status: string;
    if (refDir !== null) {
      status = findCasePng(refDir, c, "reference PNG") ? "PRESENT" : "MISSING_REF";
    } else if (c.reference_mode === "golden") {
      status = c.golden_path && existsSync(resolveSafeReadPath(c.golden_path, "golden_path", REPO_ROOT))
        ? "GOLDEN_OK"
        : "GOLDEN_MISSING";
    } else {
      status = "UNSET_REF_DIR";
    }
    const cropStr = c.crop ? `[${c.crop.join(",")}]` : "full";
    const tolStr = `${c.max_mae_full} / ${c.max_mae_crop} / ${c.max_changed_pixel_pct}%`;
    lines.push(`| \`${c.id}\` | ${c.mod} | ${c.mc_version} | ${c.reference_mode} | ${cropStr} | ${tolStr} | ${status} |`);
  }
  return lines.join("\n");
}

function assert(cond: unknown, msg: string): void {
  if (!cond) throw new Error(`self-test assertion failed: ${msg}`);
}

function makePatternImage(width: number, height: number): RgbaImage {
  const data = new Uint8Array(width * height * 4);
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const o = (y * width + x) * 4;
      data[o] = (x * 7 + y * 3 + 20) & 0x7f;
      data[o + 1] = (x * 5 + y * 11 + 40) & 0x7f;
      data[o + 2] = (x * 3 + y * 13 + 60) & 0x7f;
      data[o + 3] = 255;
    }
  }
  return { width, height, data };
}

function cloneImage(img: RgbaImage): RgbaImage {
  return { width: img.width, height: img.height, data: new Uint8Array(img.data) };
}

function drawBox(
  img: RgbaImage,
  x0: number,
  y0: number,
  w: number,
  h: number,
  r: number,
  g: number,
  b: number
): void {
  for (let y = y0; y < y0 + h; y++) {
    for (let x = x0; x < x0 + w; x++) {
      const o = (y * img.width + x) * 4;
      img.data[o] = r;
      img.data[o + 1] = g;
      img.data[o + 2] = b;
      img.data[o + 3] = 255;
    }
  }
}

export function runSelfTest(): {
  ok: boolean;
  checks: number;
  manifestCases: number;
  testedMarrowCli: boolean;
} {
  let checks = 0;
  const loaded = loadManifest(DEFAULT_CASES_PATH);
  const rawManifestText = readFileSync(loaded.path, "utf8");
  assert(!rawManifestText.includes("\u2014"), "parity_cases.json must contain zero em dashes");
  assert(loaded.manifest.defaults.seed === CANONICAL_SEED, "manifest seed must be 0x6D6172726F77");
  assert(loaded.manifest.defaults.width === 1280 && loaded.manifest.defaults.height === 720, "manifest must be 1280x720");
  assert(loaded.manifest.defaults.guiScale === 2, "manifest guiScale must be 2");
  assert(loaded.manifest.defaults.time === 6000 && loaded.manifest.defaults.weather === "clear", "manifest time/weather mismatch");
  assert(loaded.manifest.defaults.env?.ALSOFT_DRIVERS === "null", "manifest must set ALSOFT_DRIVERS=null");
  const requiredIds = [
    "laser_node_3d",
    "laser_connector_3d",
    "laser_connector_adv_3d",
    "laser_node_gui_north",
    "laser_card_item_gui",
    "laser_beams_occluded",
    "alloy_smelter_3d",
    "alloy_smelter_gui",
    "sag_mill_gui",
    "conduit_bundle_3d",
    "xp_obelisk_3d",
    "travel_anchor_3d",
    "controller_3d",
    "grid_3d",
    "grid_gui",
    "disk_drive_3d",
    "cable_6way_3d",
    "enrichment_chamber_3d",
    "enrichment_chamber_gui",
    "metallurgic_infuser_gui",
    "energy_cube_3d",
    "universal_cable_3d",
    "jei_overlay_grid",
    "jei_recipe_lookup_gui",
  ];
  const manifestIds = new Set(loaded.manifest.cases.map((c) => c.id));
  for (const id of requiredIds) {
    assert(manifestIds.has(id), `manifest missing required case '${id}'`);
  }
  assert(
    loaded.manifest.cases.some((c) => c.mod === "vanilla"),
    "manifest must include vanilla font/title/HUD cases"
  );
  checks += 8;

  const workDir = makeTempDir("marrow-parity-selftest");
  let testedMarrowCli = false;
  try {
    const refDir = join(workDir, "ref");
    const actDir = join(workDir, "act");
    const diffDir = join(workDir, "diffs");
    mkdirSync(refDir, { recursive: true });
    mkdirSync(actDir, { recursive: true });

    const base = makePatternImage(64, 64);
    const cam: ParityCamera = { x: 0, y: 64, z: 0, yaw: 0, pitch: 0 };
    const mkCase = (id: string, overrides: Partial<ParityCase>): ParityCase => ({
      id,
      mod: "selftest",
      reference_mode: "golden",
      mc_version: "1.21.1",
      camera: cam,
      crop: [16, 16, 32, 32],
      max_mae_full: 0.002,
      max_mae_crop: 0.001,
      max_changed_pixel_pct: 0.5,
      ...overrides,
    });

    // 1. Identical PNG -> PASS, mae=0.0
    writePngFile(base, join(refDir, "identical.png"));
    writePngFile(base, join(actDir, "identical.png"));

    // 2a. 1-pixel R+5 inside 32x32 crop -> mae = 5 / (1024 * 1020) = 4.787e-6 <= 0.001 -> PASS
    const pxBelow = cloneImage(base);
    pxBelow.data[(20 * 64 + 20) * 4]! += 5;
    writePngFile(base, join(refDir, "px1_below.png"));
    writePngFile(pxBelow, join(actDir, "px1_below.png"));

    // 2b. 1-pixel R+5 inside 2x2 crop -> mae = 5 / (4 * 1020) = 0.001225 > 0.001 -> FAIL
    const pxAbove = cloneImage(base);
    pxAbove.data[(16 * 64 + 16) * 4]! += 5;
    writePngFile(base, join(refDir, "px1_above.png"));
    writePngFile(pxAbove, join(actDir, "px1_above.png"));

    // 3. 5-pixel shift in GUI box -> FAIL with 5x diff PNG generated
    const guiRef = cloneImage(base);
    const guiAct = cloneImage(base);
    drawBox(guiRef, 20, 22, 10, 10, 210, 210, 210);
    drawBox(guiAct, 25, 22, 10, 10, 210, 210, 210);
    writePngFile(guiRef, join(refDir, "gui_shift_5px.png"));
    writePngFile(guiAct, join(actDir, "gui_shift_5px.png"));

    // 4a. Large outside-crop change -> crop_mae === 0.0 (ignored by crop check), full fails
    const outBig = cloneImage(base);
    drawBox(outBig, 0, 0, 12, 12, 240, 10, 10);
    writePngFile(base, join(refDir, "outside_big.png"));
    writePngFile(outBig, join(actDir, "outside_big.png"));

    // 4b. Tiny outside-crop change (1px R+5 at (0,0)) -> crop_mae === 0.0, full passes -> PASS
    const outSmall = cloneImage(base);
    outSmall.data[0]! += 5;
    writePngFile(base, join(refDir, "outside_small.png"));
    writePngFile(outSmall, join(actDir, "outside_small.png"));

    // 5. Dimension mismatch
    const smallImg = makePatternImage(32, 32);
    writePngFile(base, join(refDir, "dim_mismatch.png"));
    writePngFile(smallImg, join(actDir, "dim_mismatch.png"));

    // 6. Crop out of bounds
    writePngFile(base, join(refDir, "crop_oob.png"));
    writePngFile(base, join(actDir, "crop_oob.png"));

    // 7. Missing actual
    writePngFile(base, join(refDir, "missing_actual.png"));

    const synthCases: ParityCase[] = [
      mkCase("identical", {}),
      mkCase("px1_below", {}),
      mkCase("px1_above", { crop: [16, 16, 2, 2], max_changed_pixel_pct: 100 }),
      mkCase("gui_shift_5px", {}),
      mkCase("outside_big", {}),
      mkCase("outside_small", {}),
      mkCase("dim_mismatch", {}),
      mkCase("crop_oob", { crop: [50, 50, 32, 32] }),
      mkCase("missing_ref", {}),
      mkCase("missing_actual", {}),
    ];
    const synthManifest: ParityManifest = {
      version: 1,
      defaults: {
        ...loaded.manifest.defaults,
        width: 64,
        height: 64,
      },
      cases: synthCases,
    };

    const report = compareCases({
      manifest: synthManifest,
      manifestPath: join(workDir, "manifest.json"),
      cases: synthCases,
      refDir,
      marrowDir: actDir,
      outDiffsDir: diffDir,
      strict: true,
      engine: "ts",
    });

    const byId = new Map(report.results.map((r) => [r.id, r]));

    const rId = byId.get("identical")!;
    assert(rId.status === "PASS", "identical must PASS");
    assert(rId.full_mae === 0 && rId.crop_mae === 0 && rId.changed_pct === 0, "identical MAE must be 0");
    assert(rId.diff_path === null, "identical must not emit diff PNG");
    checks += 3;

    const rBelow = byId.get("px1_below")!;
    const expectedBelowMae = 5 / (32 * 32 * 4 * 255);
    assert(rBelow.status === "PASS", `px1_below must PASS, got ${rBelow.status}: ${rBelow.failure_reasons.join("; ")}`);
    assert(rBelow.crop_mae !== null && Math.abs(rBelow.crop_mae - expectedBelowMae) < 1e-12, "px1_below crop MAE mismatch");
    checks += 2;

    const rAbove = byId.get("px1_above")!;
    const expectedAboveMae = 5 / (2 * 2 * 4 * 255);
    assert(rAbove.status === "FAIL", "px1_above must FAIL (crop MAE > 0.001)");
    assert(rAbove.crop_mae !== null && Math.abs(rAbove.crop_mae - expectedAboveMae) < 1e-12, "px1_above crop MAE mismatch");
    assert(rAbove.crop_diff_path !== null && existsSync(rAbove.crop_diff_path), "px1_above must emit crop diff PNG");
    const aboveDiff = decodePng(new Uint8Array(readFileSync(rAbove.crop_diff_path!)));
    assert(aboveDiff.width === 2 && aboveDiff.height === 2, "px1_above diff dimensions must be 2x2");
    assert(aboveDiff.data[0] === 25 && aboveDiff.data[1] === 0 && aboveDiff.data[2] === 0, `expected 5x R=25, got ${aboveDiff.data[0]}`);
    checks += 5;

    const rShift = byId.get("gui_shift_5px")!;
    assert(rShift.status === "FAIL", "gui_shift_5px must FAIL");
    assert(rShift.crop_diff_path !== null && existsSync(rShift.crop_diff_path), "gui_shift_5px must generate 5x diff PNG");
    const shiftDiff = decodePng(new Uint8Array(readFileSync(rShift.crop_diff_path!)));
    assert(shiftDiff.width === 32 && shiftDiff.height === 32, "gui_shift_5px crop diff dimensions must be 32x32");
    let nonzero = 0;
    for (let i = 0; i < shiftDiff.width * shiftDiff.height; i++) {
      const o = i * 4;
      if (shiftDiff.data[o]! > 0 || shiftDiff.data[o + 1]! > 0 || shiftDiff.data[o + 2]! > 0) nonzero++;
    }
    assert(nonzero > 0, "gui_shift_5px diff PNG must contain amplified pixels");
    checks += 4;

    const rOutBig = byId.get("outside_big")!;
    assert(rOutBig.crop_mae === 0 && rOutBig.crop_changed_pct === 0, "outside-crop change must produce crop_mae=0");
    assert(rOutBig.crop_passed === true, "crop check must ignore outside-crop change");
    assert(rOutBig.full_passed === false && rOutBig.status === "FAIL", "large outside-crop change must still fail full-frame check");
    checks += 3;

    const rOutSmall = byId.get("outside_small")!;
    assert(rOutSmall.crop_mae === 0 && rOutSmall.crop_passed === true && rOutSmall.status === "PASS", "small outside-crop change must PASS with crop_mae=0");
    checks++;

    const rDim = byId.get("dim_mismatch")!;
    assert(rDim.status === "FAIL" && rDim.full_mae === 1, "dim_mismatch must FAIL with full_mae=1");
    assert(rDim.full_diff_path !== null && existsSync(rDim.full_diff_path), "dim_mismatch must emit diff PNG");
    checks += 2;

    const rOob = byId.get("crop_oob")!;
    assert(rOob.status === "FAIL" && rOob.crop_passed === false, "crop_oob must FAIL cleanly");
    checks++;

    assert(byId.get("missing_ref")!.status === "MISSING_REF", "missing_ref status mismatch");
    assert(byId.get("missing_actual")!.status === "MISSING_ACTUAL", "missing_actual status mismatch");
    assert(report.summary.pass === 3 && report.summary.fail === 5 && report.summary.missing_ref === 1 && report.summary.missing_actual === 1, "summary counts mismatch");
    assert(computeCompareExitCode(report) === 1, "exit code must be 1 when any FAIL exists");
    checks += 4;

    // Exit code checks for all-PASS and MISSING under --strict vs non-strict
    const passOnly = compareCases({
      manifest: synthManifest,
      manifestPath: join(workDir, "manifest.json"),
      cases: [mkCase("identical", {})],
      refDir,
      marrowDir: actDir,
      outDiffsDir: diffDir,
      strict: true,
      engine: "ts",
    });
    assert(computeCompareExitCode(passOnly) === 0, "all-PASS must exit 0");

    const missStrict = compareCases({
      manifest: synthManifest,
      manifestPath: join(workDir, "manifest.json"),
      cases: [mkCase("missing_ref", {})],
      refDir,
      marrowDir: actDir,
      outDiffsDir: diffDir,
      strict: true,
      engine: "ts",
    });
    assert(computeCompareExitCode(missStrict) === 2, "MISSING under --strict must exit 2");
    const missNonStrict = { ...missStrict, strict: false };
    assert(computeCompareExitCode(missNonStrict) === 1, "MISSING without --strict must exit non-zero (1)");
    checks += 3;

    // cropPngFile helper check
    const croppedOut = join(workDir, "cropped.png");
    const cropInfo = cropPngFile(join(refDir, "identical.png"), [10, 12, 8, 6], croppedOut);
    assert(cropInfo.sourceWidth === 64 && cropInfo.sourceHeight === 64, "cropPngFile source dims mismatch");
    const croppedDec = decodePng(new Uint8Array(readFileSync(croppedOut)));
    assert(croppedDec.width === 8 && croppedDec.height === 6, "cropPngFile output dims mismatch");
    const refPxOff = (12 * 64 + 10) * 4;
    assert(
      croppedDec.data[0] === base.data[refPxOff] &&
        croppedDec.data[1] === base.data[refPxOff + 1] &&
        croppedDec.data[2] === base.data[refPxOff + 2],
      "cropPngFile origin pixel mismatch"
    );
    checks += 3;

    // Markdown report sanity
    const md = formatMarkdownReport(report);
    assert(md.includes("`identical`") && md.includes("`gui_shift_5px`") && md.includes("MISSING_REF"), "markdown report missing rows");
    assert(!md.includes("\u2014"), "markdown report must not contain em dashes");
    checks += 2;

    // Path safety checks
    const expectThrow = (fn: () => void, needle: string, label: string): void => {
      let msg: string | null = null;
      try {
        fn();
      } catch (err) {
        msg = err instanceof Error ? err.message : String(err);
      }
      assert(msg !== null, `${label}: expected error`);
      assert(msg!.toLowerCase().includes(needle.toLowerCase()), `${label}: expected '${needle}' in '${msg}'`);
      checks++;
    };
    expectThrow(() => assertSafePathSyntax("../escape.png", "p"), "traversal", "relative ..");
    expectThrow(() => assertSafePathSyntax("a/b/../../c.png", "p"), "traversal", "embedded ..");
    expectThrow(() => assertSafePathSyntax("a\0b.png", "p"), "nul", "NUL byte");
    expectThrow(() => assertSafePathSyntax("", "p"), "non-empty", "empty path");
    expectThrow(() => assertSafePathSyntax("\\\\server\\share\\a.png", "p"), "unc", "UNC path");
    expectThrow(() => assertSafePathSyntax("C:rel.png", "p"), "drive-relative", "drive-relative");
    expectThrow(() => assertSafePathSyntax("C:\\tmp\\a.png:ads", "p"), "unexpected ':'", "ADS colon");
    expectThrow(() => parseCropRect("0,0,0,10"), "positive", "zero crop width");
    expectThrow(() => parseCropRect("-1,0,10,10"), "non-negative", "negative crop x");

    // Symlink escape test (best effort on Windows without Developer Mode privilege)
    const outsideFile = join(workDir, "outside.png");
    writePngFile(base, outsideFile);
    const linkPath = join(refDir, "symlink_escape.png");
    let linkCreated = false;
    try {
      symlinkSync(outsideFile, linkPath);
      linkCreated = true;
    } catch {
      linkCreated = false;
    }
    if (linkCreated) {
      expectThrow(
        () => resolveSafeReadPath("symlink_escape.png", "ref", refDir),
        "symlink escape",
        "symlink escape outside refDir"
      );
    }

    // If marrow CLI binary is present, cross-check engine parity
    const marrowExe = findMarrowExe(process.env.MARROW_EXE ?? null);
    if (marrowExe) {
      const cliReport = compareCases({
        manifest: synthManifest,
        manifestPath: join(workDir, "manifest.json"),
        cases: [mkCase("identical", {}), mkCase("gui_shift_5px", {})],
        refDir,
        marrowDir: actDir,
        outDiffsDir: join(workDir, "diffs-cli"),
        strict: true,
        engine: "marrow",
        marrowExe,
      });
      const cliById = new Map(cliReport.results.map((r) => [r.id, r]));
      assert(cliById.get("identical")!.status === "PASS", "marrow diff-png identical must PASS");
      assert(cliById.get("gui_shift_5px")!.status === "FAIL", "marrow diff-png shift must FAIL");
      testedMarrowCli = true;
      checks += 2;
    }

    return { ok: true, checks, manifestCases: loaded.manifest.cases.length, testedMarrowCli };
  } finally {
    rmSync(workDir, { recursive: true, force: true });
  }
}

const USAGE = [
  "usage:",
  "  bun tests/e2e/mod_parity.ts --list [--mod <name>] [--case <id>] [--all] [--ref-dir <dir>] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --compare <ref-dir> <marrow-dir> [--out-report <json>] [--out-md <md>] [--out-diffs <dir>] [--strict] [--mod <name>] [--case <id>] [--all] [--engine auto|marrow|ts] [--marrow-exe <path>] [--always-diff] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --crop-only <in.png> <x,y,w,h> <out.png> [--json]",
  "  bun tests/e2e/mod_parity.ts --check-missing <ref-dir> [--mod <name>] [--case <id>] [--all] [--strict] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --self-test [--json]",
].join("\n");

function cliError(asJson: boolean, message: string, code = 2): never {
  if (asJson) {
    console.log(JSON.stringify({ ok: false, error: message }));
  } else {
    console.error(`[mod_parity] ERROR: ${message}`);
  }
  process.exit(code);
}

function splitCsv(raw: string): string[] {
  return raw
    .split(",")
    .map((s) => s.trim())
    .filter((s) => s.length > 0);
}

function takeValue(args: string[], idx: number, flag: string, asJson: boolean): string {
  const val = args[idx];
  if (val === undefined) {
    cliError(asJson, `missing value for ${flag}`);
  }
  return val;
}

if (import.meta.main) {
  const args = process.argv.slice(2);
  const asJson = args.includes("--json");

  if (args.length === 0) {
    console.error(USAGE);
    process.exit(2);
  }
  if (args.includes("-h") || args.includes("--help")) {
    console.log(USAGE);
    process.exit(0);
  }

  let mode: "list" | "compare" | "crop-only" | "check-missing" | "self-test" | null = null;
  const setMode = (next: NonNullable<typeof mode>) => {
    if (mode !== null) {
      cliError(asJson, `conflicting modes: --${mode} and --${next}`);
    }
    mode = next;
  };

  let compareRefDir: string | null = null;
  let compareMarrowDir: string | null = null;
  let cropIn: string | null = null;
  let cropRectRaw: string | null = null;
  let cropOut: string | null = null;
  let checkMissingDir: string | null = null;
  let listRefDir: string | null = null;
  let outReport: string | null = null;
  let outMd: string | null = null;
  let outDiffs: string | undefined;
  let casesPath = DEFAULT_CASES_PATH;
  let strict = false;
  let selectAll = false;
  let alwaysDiff = false;
  let engine: DiffEngineOption = "auto";
  let marrowExe: string | null = null;
  const caseIds: string[] = [];
  const mods: string[] = [];

  for (let i = 0; i < args.length; i++) {
    const a = args[i]!;
    if (a === "--list") {
      setMode("list");
    } else if (a === "--self-test") {
      setMode("self-test");
    } else if (a === "--compare") {
      setMode("compare");
      compareRefDir = takeValue(args, ++i, "--compare <ref-dir>", asJson);
      compareMarrowDir = takeValue(args, ++i, "--compare <marrow-dir>", asJson);
    } else if (a === "--crop-only") {
      setMode("crop-only");
      cropIn = takeValue(args, ++i, "--crop-only <in.png>", asJson);
      cropRectRaw = takeValue(args, ++i, "--crop-only <x,y,w,h>", asJson);
      cropOut = takeValue(args, ++i, "--crop-only <out.png>", asJson);
    } else if (a === "--check-missing") {
      setMode("check-missing");
      checkMissingDir = takeValue(args, ++i, "--check-missing <ref-dir>", asJson);
    } else if (a === "--case") {
      caseIds.push(...splitCsv(takeValue(args, ++i, "--case", asJson)));
    } else if (a === "--mod") {
      mods.push(...splitCsv(takeValue(args, ++i, "--mod", asJson)));
    } else if (a === "--all") {
      selectAll = true;
    } else if (a === "--out-report") {
      outReport = takeValue(args, ++i, "--out-report", asJson);
    } else if (a === "--out-md") {
      outMd = takeValue(args, ++i, "--out-md", asJson);
    } else if (a === "--out-diffs") {
      outDiffs = takeValue(args, ++i, "--out-diffs", asJson);
    } else if (a === "--ref-dir") {
      listRefDir = takeValue(args, ++i, "--ref-dir", asJson);
    } else if (a === "--cases") {
      casesPath = takeValue(args, ++i, "--cases", asJson);
    } else if (a === "--strict") {
      strict = true;
    } else if (a === "--always-diff") {
      alwaysDiff = true;
    } else if (a === "--engine") {
      const val = takeValue(args, ++i, "--engine", asJson);
      if (val !== "auto" && val !== "marrow" && val !== "ts") {
        cliError(asJson, `invalid --engine '${val}': expected auto, marrow, or ts`);
      }
      engine = val;
    } else if (a === "--marrow-exe") {
      marrowExe = takeValue(args, ++i, "--marrow-exe", asJson);
    } else if (a === "--json") {
      continue;
    } else {
      cliError(asJson, `unknown argument: ${a}`);
    }
  }

  if (mode === null) {
    cliError(asJson, "one of --list, --compare, --crop-only, --check-missing, or --self-test is required");
  }

  try {
    if (mode === "self-test") {
      const res = runSelfTest();
      if (asJson) {
        console.log(JSON.stringify(res));
      } else {
        console.log(
          `[mod_parity] self-test PASS (${res.checks} checks, ${res.manifestCases} manifest cases, marrow_cli=${res.testedMarrowCli})`
        );
      }
      process.exit(0);
    }

    if (mode === "crop-only") {
      const rect = parseCropRect(cropRectRaw!);
      const res = cropPngFile(cropIn!, rect, cropOut!);
      if (asJson) {
        console.log(JSON.stringify({ ok: true, ...res }));
      } else {
        console.log(
          `[mod_parity] cropped ${res.sourceWidth}x${res.sourceHeight} [${rect.join(",")}] -> ${res.output}`
        );
      }
      process.exit(0);
    }

    const loaded = loadManifest(casesPath);
    const chosen = selectCases(loaded.manifest.cases, { caseIds, mods, all: selectAll });

    if (mode === "list") {
      const refDir = listRefDir !== null ? resolveSafeInputDir(listRefDir, "reference directory") : null;
      if (asJson) {
        console.log(
          JSON.stringify(
            {
              ok: true,
              manifest: loaded.path,
              defaults: loaded.manifest.defaults,
              count: chosen.length,
              cases: chosen.map((c) => ({
                ...c,
                status:
                  refDir !== null
                    ? findCasePng(refDir, c, "reference PNG")
                      ? "PRESENT"
                      : "MISSING_REF"
                    : c.reference_mode === "golden"
                      ? c.golden_path && existsSync(resolveSafeReadPath(c.golden_path, "golden_path", REPO_ROOT))
                        ? "GOLDEN_OK"
                        : "GOLDEN_MISSING"
                      : "UNSET_REF_DIR",
              })),
            },
            null,
            2
          )
        );
      } else {
        console.log(formatListMarkdown(chosen, loaded.manifest, refDir));
      }
      process.exit(0);
    }

    if (mode === "check-missing") {
      const refDir = resolveSafeInputDir(checkMissingDir!, "reference directory");
      const missing: { id: string; mod: string; mc_version: string; reference_mode: ReferenceMode; expected: string }[] = [];
      let present = 0;
      for (const c of chosen) {
        if (findCasePng(refDir, c, "reference PNG") !== null) {
          present++;
        } else {
          missing.push({
            id: c.id,
            mod: c.mod,
            mc_version: c.mc_version,
            reference_mode: c.reference_mode,
            expected: `${c.id}.png`,
          });
        }
      }
      if (asJson) {
        console.log(
          JSON.stringify(
            {
              ok: missing.length === 0,
              ref_dir: refDir,
              total: chosen.length,
              present,
              missing_count: missing.length,
              missing,
            },
            null,
            2
          )
        );
      } else if (missing.length === 0) {
        console.log(`[mod_parity] OK: all ${chosen.length} reference PNGs present in ${refDir}`);
      } else {
        console.log(
          `[mod_parity] missing ${missing.length}/${chosen.length} reference PNGs in ${refDir}:`
        );
        for (const m of missing) {
          console.log(`  - ${m.expected} (${m.mod}, ${m.mc_version}, ${m.reference_mode})`);
        }
      }
      process.exit(missing.length === 0 ? 0 : strict ? 2 : 1);
    }

    // mode === "compare"
    const report = compareCases({
      manifest: loaded.manifest,
      manifestPath: loaded.path,
      cases: chosen,
      refDir: compareRefDir!,
      marrowDir: compareMarrowDir!,
      outDiffsDir: outDiffs,
      strict,
      engine,
      marrowExe,
      alwaysDiff,
    });
    const markdown = formatMarkdownReport(report);
    if (outReport !== null) {
      const safeReport = resolveSafeOutputFile(outReport, "--out-report");
      mkdirSync(dirname(safeReport), { recursive: true });
      writeFileSync(safeReport, JSON.stringify(report, null, 2) + "\n");
    }
    if (outMd !== null) {
      const safeMd = resolveSafeOutputFile(outMd, "--out-md");
      mkdirSync(dirname(safeMd), { recursive: true });
      writeFileSync(safeMd, markdown);
    }
    if (asJson) {
      console.log(JSON.stringify(report, null, 2));
    } else {
      process.stdout.write(markdown);
    }
    process.exit(computeCompareExitCode(report));
  } catch (err) {
    const message = err instanceof Error ? err.message : String(err);
    cliError(asJson, message, mode === "self-test" ? 1 : 2);
  }
}
