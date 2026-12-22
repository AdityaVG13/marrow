#!/usr/bin/env bun
/**
 * Strict 1:1 upstream pixel-diff A/B parity harness for Marrow.
 *
 * Compares Marrow screenshots against canonical upstream NeoForge (1.21.1) or
 * vanilla golden baselines defined in `tests/e2e/parity_cases.json`. Checks
 * both full-frame normalized RGBA MAE (default 0.002) and exact cropped GUI or
 * 3D-model region MAE (default 0.001, plus changed-pixel percentage <= 0.5%).
 *
 * Delegates full-frame and cropped PNG MAE diffing directly to
 * `marrow diff-png --crop x,y,w,h --max-mae <val> --diff-out <path> --json`
 * (resolving `MARROW_BIN`, `MARROW_EXE`, repo-local binaries, `PATH`, and
 * `~/.local/bin`) with zero JS PNG decoding or temporary crop files on the
 * `marrow` engine path. Enforces `ALSOFT_DRIVERS=null` and muted `options.txt`
 * (`soundCategory_master:0.0`, `narrator:0`, `tutorialStep:none`) on every
 * capture session.
 *
 * Usage:
 *   bun tests/e2e/mod_parity.ts --list [--mod <name>] [--case <id>] [--ref-dir <dir>] [--json]
 *   bun tests/e2e/mod_parity.ts --compare <ref-dir> <marrow-dir> [options]
 *   bun tests/e2e/mod_parity.ts --check-missing <ref-dir> [--mod <name>] [--case <id>] [--strict] [--json]
 *   bun tests/e2e/mod_parity.ts --prepare-capture <game-dir> [--cases <file>] [--json]
 *   bun tests/e2e/mod_parity.ts --self-test [--json]
 */

import { randomBytes } from "node:crypto";
import {
  accessSync,
  constants as fsConstants,
  copyFileSync,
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
import { homedir, tmpdir } from "node:os";
import { basename, delimiter, dirname, isAbsolute, join, relative, resolve } from "node:path";
import { deflateSync } from "node:zlib";

export type CropRect = [number, number, number, number];
export interface RgbaImage {
  width: number;
  height: number;
  data: Uint8Array;
}
export type ReferenceMode = "upstream_neoforge" | "golden";
export type RefStatus =
  | "jar_present"
  | "missing_upstream_jar"
  | "golden_present"
  | "missing_golden";
export type DiffEngineOption = "auto" | "marrow";
export type ResolvedDiffEngine = "marrow";
export type CaseStatus = "PASS" | "FAIL" | "MISSING_REF" | "MISSING_ACTUAL";
export type ParityStepMethod = "GET" | "POST";

export interface ParityStep {
  method: ParityStepMethod;
  path: string;
  body?: Record<string, unknown>;
  save?: string;
  requires?: string;
}

export type ParityAssertion =
  | { type: "state_eq"; field: string; value: string | number | boolean }
  | { type: "tree_node"; id: string; role?: string; nonzero_bounds: boolean }
  | { type: "pixel_bounds_nonzero"; region: "crop" | "full" };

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
  options?: Record<string, string | number | boolean>;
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
  ref_status?: RefStatus;
  golden_path?: string;
  mc_version: string;
  mc_versions?: string[];
  seed?: string;
  viewport?: [number, number];
  gui_scale?: number;
  camera: ParityCamera;
  crop?: CropRect;
  max_mae_full: number;
  max_mae_crop: number;
  max_changed_pixel_pct: number;
  setup?: string;
  steps?: ParityStep[];
  assertions?: ParityAssertion[];
}

export interface ParityManifest {
  version: number;
  defaults: ParityDefaults;
  preamble?: ParityStep[];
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
const TEMP_BASE = join(
  process.env.TEMP || process.env.TMP || process.env.TMPDIR || tmpdir(),
  "opencode"
);
export const DEFAULT_DIFF_DIR = join(TEMP_BASE, "marrow-parity-diffs");
export const CANONICAL_SEED = 0x6d6172726f77;
export const CANONICAL_SEED_HEX = "0x6D6172726F77";
export const CANONICAL_VIEWPORT: readonly [number, number] = [1280, 720];
export const CANONICAL_GUI_SCALE = 2;
export const REQUIRED_MUTED_OPTIONS: Readonly<Record<string, string>> = Object.freeze({
  soundCategory_master: "0.0",
  narrator: "0",
  tutorialStep: "none",
});
export const VALID_REF_STATUSES: ReadonlySet<RefStatus> = new Set<RefStatus>([
  "jar_present",
  "missing_upstream_jar",
  "golden_present",
  "missing_golden",
]);
export const VALID_AGENT_GET_ROUTES: ReadonlySet<string> = new Set([
  "/state",
  "/tree",
  "/screenshot",
  "/bench",
  "/logs",
  "/events",
  "/record/status",
  "/trace/last",
  "/trace/export",
]);
export const VALID_AGENT_POST_ROUTES: ReadonlySet<string> = new Set([
  "/act",
  "/wait",
  "/config",
  "/record/start",
  "/record/stop",
  "/trace/start",
  "/trace/stop",
]);
/** Core 12 POST /act verbs from parse_action_bytes in packages/agent/agent/lib.blood. */
export const VALID_AGENT_CORE_ACT_VERBS: ReadonlySet<string> = new Set([
  "key",
  "click",
  "slider",
  "text",
  "toggle",
  "pack",
  "knob",
  "cmd",
  "clock",
  "mod_reload",
  "mod_toggle",
  "quit",
]);
/** Wave 6 POST /act verbs from handle_bot_media_action and dispatch_world_act in packages/agent/agent/bot_media.blood. */
export const VALID_AGENT_BOT_ACT_VERBS: ReadonlySet<string> = new Set([
  "move",
  "look",
  "goto",
  "stop",
  "dig",
  "place",
  "interact",
  "use_item",
  "attack",
  "teleport",
  "give",
  "spawn_entity",
  "fill_blocks",
  "load_schematic",
  "load_chunk",
  "unload_chunk",
  "save_world",
  "reload_world",
  "set_time",
  "set_weather",
  "chat",
  "click_slot",
  "select_hotbar",
  "type_text",
  "set_pack",
  "set_knob",
]);
export const VALID_AGENT_ACT_VERBS: ReadonlySet<string> = new Set([
  ...VALID_AGENT_CORE_ACT_VERBS,
  ...VALID_AGENT_BOT_ACT_VERBS,
]);
/** Wait predicate keys from handle_wait_request in packages/agent/agent/lib.blood. */
export const VALID_WAIT_PREDICATES: ReadonlySet<string> = new Set([
  "frames",
  "tree_has",
  "state_eq",
  "idle",
  "splash_done",
  "job_done",
]);
/** State field names from state_field_equals in packages/agent/agent/lib.blood. */
export const VALID_STATE_FIELDS: ReadonlySet<string> = new Set([
  "clock_mode",
  "quit_requested",
  "splash_done",
  "recording",
  "tracing",
  "in_world",
  "abi_schema_hash",
  "mc_version",
  "active_pack",
  "dim",
  "mod_count",
  "quarantined_count",
  "trap_count",
  "frame",
  "active_job_id",
  "dropped_commands",
]);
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

function isWithinDir(candidate: string, root: string): boolean {
  const norm = (p: string) => (process.platform === "win32" ? resolve(p).toLowerCase() : resolve(p));
  const c = norm(candidate);
  const r = norm(root);
  if (c === r) return false;
  const rel = relative(r, c);
  return rel.length > 0 && !rel.startsWith("..") && !isAbsolute(rel);
}

function resolveSafeReadPath(rawPath: string, label: string, allowedRoot: string): string {
  const cleaned = assertSafePathSyntax(rawPath, label);
  const root = resolve(allowedRoot);
  const resolved = resolve(root, cleaned);
  if (!isWithinDir(resolved, root)) {
    throw new Error(`Path traversal rejected in ${label}: '${rawPath}' escapes '${root}'`);
  }
  if (!isWithinDir(canonicalizeNoDangling(resolved, label), canonicalizeNoDangling(root, label))) {
    throw new Error(`Symlink escape rejected in ${label}: '${rawPath}' resolves outside '${root}'`);
  }
  return resolved;
}

function resolveSafeWritePath(rawPath: string, label: string, allowedRoot: string): string {
  const cleaned = assertSafePathSyntax(rawPath, label);
  if (/[\\/]$/.test(cleaned)) {
    throw new Error(`Invalid ${label}: output path must name a file, not a directory ('${cleaned}')`);
  }
  const root = resolve(allowedRoot);
  const resolved = resolve(root, cleaned);
  if (!isWithinDir(resolved, root)) {
    throw new Error(`Path traversal rejected in ${label}: '${rawPath}' escapes '${root}'`);
  }
  try {
    const st = lstatSync(resolved);
    if (st.isSymbolicLink()) {
      throw new Error(`Symlink target rejected in ${label}: '${rawPath}'`);
    }
    if (st.isDirectory()) {
      throw new Error(`Invalid ${label}: output path is an existing directory ('${rawPath}')`);
    }
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | null)?.code;
    if (code !== "ENOENT") throw err;
  }
  if (!isWithinDir(canonicalizeNoDangling(resolved, label), canonicalizeNoDangling(root, label))) {
    throw new Error(`Symlink escape rejected in ${label}: '${rawPath}' resolves outside '${root}'`);
  }
  return resolved;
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

export function buildCaptureEnv(
  extra?: Record<string, string | undefined>
): Record<string, string | undefined> {
  const env: Record<string, string | undefined> = {
    ...process.env,
    ...extra,
  };
  // Always silence OpenAL Soft on every parity capture or subprocess.
  delete env.ALSOFT_WAVE_OUT;
  env.ALSOFT_DRIVERS = "null";
  return env;
}

function buildSubprocessEnv(): Record<string, string | undefined> {
  return buildCaptureEnv();
}

function formatOptionValue(key: string, val: string | number | boolean): string {
  if (key in REQUIRED_MUTED_OPTIONS) {
    return REQUIRED_MUTED_OPTIONS[key]!;
  }
  if (typeof val === "boolean") return val ? "true" : "false";
  return String(val);
}

export function formatOptionsTxt(
  defaults: ParityDefaults,
  overrides?: Record<string, string | number | boolean>,
  existingContent?: string
): string {
  const map = new Map<string, string>();
  if (existingContent) {
    for (const rawLine of existingContent.split(/\r?\n/)) {
      const line = rawLine.trim();
      if (!line || line.startsWith("#")) continue;
      const sep = line.indexOf(":");
      if (sep <= 0) continue;
      const k = line.slice(0, sep).trim();
      const v = line.slice(sep + 1).trim();
      if (k.length > 0) map.set(k, v);
    }
  }
  if (defaults.options) {
    for (const [k, v] of Object.entries(defaults.options)) {
      map.set(k, formatOptionValue(k, v));
    }
  }
  if (!map.has("guiScale")) map.set("guiScale", String(defaults.guiScale));
  if (!map.has("overrideWidth")) map.set("overrideWidth", String(defaults.width));
  if (!map.has("overrideHeight")) map.set("overrideHeight", String(defaults.height));
  if (overrides) {
    for (const [k, v] of Object.entries(overrides)) {
      map.set(k, formatOptionValue(k, v));
    }
  }
  for (const [k, v] of Object.entries(REQUIRED_MUTED_OPTIONS)) {
    map.set(k, v);
  }
  const keys = [...map.keys()].sort();
  return keys.map((k) => `${k}:${map.get(k)!}`).join("\n") + "\n";
}

export function verifyMutedOptionsTxt(content: string): string[] {
  const map = new Map<string, string>();
  for (const rawLine of content.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const sep = line.indexOf(":");
    if (sep <= 0) continue;
    map.set(line.slice(0, sep).trim(), line.slice(sep + 1).trim());
  }
  const errors: string[] = [];
  for (const [k, expected] of Object.entries(REQUIRED_MUTED_OPTIONS)) {
    const actual = map.get(k);
    if (actual !== expected) {
      errors.push(`options.txt must set ${k}:${expected} (got ${actual ?? "<missing>"})`);
    }
  }
  return errors;
}

export function prepareCaptureSessionDir(
  gameDir: string,
  defaults: ParityDefaults,
  overrides?: Record<string, string | number | boolean>
): { gameDir: string; optionsPath: string; env: Record<string, string | undefined> } {
  const safeDir = resolveSafeOutputDir(gameDir, "capture game directory");
  mkdirSync(safeDir, { recursive: true });
  const optionsPath = resolveSafeOutputFile("options.txt", "options.txt", safeDir);
  let existing: string | undefined;
  if (existsSync(optionsPath)) {
    existing = readFileSync(optionsPath, "utf8");
  }
  const rendered = formatOptionsTxt(defaults, overrides, existing);
  const errs = verifyMutedOptionsTxt(rendered);
  if (errs.length > 0) {
    throw new Error(`Refusing unmuted capture options.txt: ${errs.join("; ")}`);
  }
  writeFileSync(optionsPath, rendered, "utf8");
  return {
    gameDir: safeDir,
    optionsPath,
    env: buildCaptureEnv(),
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

const ACT_TYPE_RE = /^[a-z][a-z0-9_]*$/;

function isPlainObject(val: unknown): val is Record<string, unknown> {
  return typeof val === "object" && val !== null && !Array.isArray(val);
}

function validateNumberInRange(val: unknown, min: number, max: number, label: string): number {
  if (typeof val !== "number" || !Number.isFinite(val) || val < min || val > max) {
    throw new Error(`Invalid ${label}: expected finite number in [${min}, ${max}]`);
  }
  return val;
}

function validateStep(raw: unknown, label: string): ParityStep {
  if (!isPlainObject(raw)) {
    throw new Error(`Invalid ${label}: expected step object`);
  }
  const method = raw.method;
  if (method !== "GET" && method !== "POST") {
    throw new Error(`Invalid ${label}.method: expected 'GET' or 'POST'`);
  }
  const stepPath = raw.path;
  if (
    typeof stepPath !== "string" ||
    !stepPath.startsWith("/") ||
    /[\x00-\x20\x7f]/.test(stepPath)
  ) {
    throw new Error(`Invalid ${label}.path: expected agent route starting with '/'`);
  }
  const qIdx = stepPath.indexOf("?");
  const route = qIdx === -1 ? stepPath : stepPath.slice(0, qIdx);
  const query = qIdx === -1 ? "" : stepPath.slice(qIdx + 1);
  if (route.split("/").some((seg) => seg === "..")) {
    throw new Error(`Invalid ${label}.path: path traversal segment rejected`);
  }
  const allowedRoutes = method === "GET" ? VALID_AGENT_GET_ROUTES : VALID_AGENT_POST_ROUTES;
  if (!allowedRoutes.has(route)) {
    throw new Error(`Invalid ${label}: unsupported ${method} agent route '${route}'`);
  }

  let body: Record<string, unknown> | undefined;
  if (raw.body !== undefined && raw.body !== null) {
    if (method === "GET") {
      throw new Error(`Invalid ${label}.body: GET steps must not include a body`);
    }
    if (!isPlainObject(raw.body)) {
      throw new Error(`Invalid ${label}.body: expected JSON object`);
    }
    body = raw.body;
  }

  if (route === "/act") {
    if (method !== "POST" || !body) {
      throw new Error(`Invalid ${label}: /act requires POST with a JSON body`);
    }
    if (typeof body.type !== "string" || !ACT_TYPE_RE.test(body.type)) {
      throw new Error(`Invalid ${label}.body.type: expected lowercase action name`);
    }
    if (!VALID_AGENT_ACT_VERBS.has(body.type)) {
      throw new Error(
        `Invalid ${label}.body.type: unknown agent action verb '${body.type}' (must match packages/agent/agent/lib.blood)`
      );
    }
    if (body.type === "cmd" && (typeof body.text !== "string" || body.text.length === 0)) {
      throw new Error(`Invalid ${label}.body.text: cmd requires non-empty string`);
    }
    if (
      body.type === "select_hotbar" &&
      (typeof body.slot !== "number" || !Number.isSafeInteger(body.slot) || body.slot < 0 || body.slot > 8)
    ) {
      throw new Error(`Invalid ${label}.body.slot: select_hotbar requires integer in [0, 8]`);
    }
    if (body.type === "key" && body.key === undefined && body.code === undefined) {
      throw new Error(`Invalid ${label}.body: key requires 'key' or 'code'`);
    }
    if (body.type === "click" && (typeof body.id !== "string" || body.id.length === 0)) {
      throw new Error(`Invalid ${label}.body.id: click requires non-empty string`);
    }
    if (
      (body.type === "teleport" || body.type === "interact" || body.type === "place") &&
      body.pos === undefined &&
      body.x === undefined
    ) {
      throw new Error(`Invalid ${label}.body: ${body.type} requires 'pos' or 'x/y/z'`);
    }
  } else if (route === "/wait") {
    if (method !== "POST" || !body) {
      throw new Error(`Invalid ${label}: /wait requires POST with a JSON body`);
    }
    const predicateKeys = Object.keys(body).filter((k) => k !== "timeout_ms");
    if (predicateKeys.length === 0) {
      throw new Error(`Invalid ${label}.body: /wait requires at least one predicate field`);
    }
    for (const pk of predicateKeys) {
      if (!VALID_WAIT_PREDICATES.has(pk)) {
        throw new Error(`Invalid ${label}.body.${pk}: unknown /wait predicate`);
      }
    }
    if (
      body.frames !== undefined &&
      (typeof body.frames !== "number" || !Number.isSafeInteger(body.frames) || body.frames < 0)
    ) {
      throw new Error(`Invalid ${label}.body.frames: expected non-negative integer`);
    }
    if (
      body.tree_has !== undefined &&
      (typeof body.tree_has !== "string" || body.tree_has.length === 0)
    ) {
      throw new Error(`Invalid ${label}.body.tree_has: expected non-empty string`);
    }
    if (body.splash_done !== undefined && body.splash_done !== true) {
      throw new Error(`Invalid ${label}.body.splash_done: expected true`);
    }
    if (
      body.timeout_ms !== undefined &&
      (typeof body.timeout_ms !== "number" || !Number.isSafeInteger(body.timeout_ms) || body.timeout_ms <= 0)
    ) {
      throw new Error(`Invalid ${label}.body.timeout_ms: expected positive integer`);
    }
  } else if (route === "/config") {
    if (method !== "POST" || !body) {
      throw new Error(`Invalid ${label}: /config requires POST with a JSON body`);
    }
    if (typeof body.key !== "string" || body.key.length === 0) {
      throw new Error(`Invalid ${label}.body.key: expected non-empty string`);
    }
    if (typeof body.value !== "string") {
      throw new Error(`Invalid ${label}.body.value: expected string`);
    }
  } else if (route === "/screenshot") {
    if (query.length > 0) {
      for (const pair of query.split("&")) {
        const [k, v = ""] = pair.split("=", 2);
        if (k === "path") {
          throw new Error(`Invalid ${label}.path: /screenshot must not pass disallowed 'path' query param`);
        }
        if (k === "stage" && v !== "final" && v !== "world" && v !== "ui") {
          throw new Error(`Invalid ${label}.path: /screenshot stage must be final, world, or ui`);
        }
      }
    }
  } else if (method === "POST" && !body && route !== "/record/stop" && route !== "/trace/stop") {
    throw new Error(`Invalid ${label}: POST step requires a JSON body`);
  }

  let save: string | undefined;
  if (raw.save !== undefined && raw.save !== null) {
    if (typeof raw.save !== "string") {
      throw new Error(`Invalid ${label}.save: expected filename string`);
    }
    const cleaned = assertSafePathSyntax(raw.save, `${label}.save`);
    if (isAbsolute(cleaned) || cleaned.includes("/") || cleaned.includes("\\") || cleaned === ".") {
      throw new Error(`Invalid ${label}.save: expected plain filename without path separators`);
    }
    save = cleaned;
  }

  let requires: string | undefined;
  if (raw.requires !== undefined && raw.requires !== null) {
    if (typeof raw.requires !== "string" || raw.requires.trim().length === 0) {
      throw new Error(`Invalid ${label}.requires: expected non-empty string`);
    }
    requires = raw.requires.trim();
  }

  const step: ParityStep = { method, path: stepPath };
  if (body !== undefined) step.body = body;
  if (save !== undefined) step.save = save;
  if (requires !== undefined) step.requires = requires;
  return step;
}

function validateSteps(raw: unknown, label: string): ParityStep[] {
  if (!Array.isArray(raw) || raw.length === 0) {
    throw new Error(`Invalid ${label}: expected non-empty array of steps`);
  }
  return raw.map((item, idx) => validateStep(item, `${label}[${idx}]`));
}

function validateAssertion(raw: unknown, label: string): ParityAssertion {
  if (!isPlainObject(raw)) {
    throw new Error(`Invalid ${label}: expected assertion object`);
  }
  const kind = raw.type;
  if (kind === "state_eq") {
    if (typeof raw.field !== "string" || !VALID_STATE_FIELDS.has(raw.field)) {
      throw new Error(`Invalid ${label}.field: unknown state field '${String(raw.field)}'`);
    }
    const v = raw.value;
    if (
      typeof v !== "string" &&
      typeof v !== "boolean" &&
      !(typeof v === "number" && Number.isFinite(v))
    ) {
      throw new Error(`Invalid ${label}.value: expected string, boolean, or finite number`);
    }
    return { type: "state_eq", field: raw.field, value: v };
  }
  if (kind === "tree_node") {
    if (typeof raw.id !== "string" || raw.id.trim().length === 0) {
      throw new Error(`Invalid ${label}.id: expected non-empty string`);
    }
    if (typeof raw.nonzero_bounds !== "boolean") {
      throw new Error(`Invalid ${label}.nonzero_bounds: expected boolean`);
    }
    if (raw.role !== undefined && (typeof raw.role !== "string" || raw.role.trim().length === 0)) {
      throw new Error(`Invalid ${label}.role: expected non-empty string`);
    }
    return raw.role !== undefined
      ? { type: "tree_node", id: raw.id, role: raw.role, nonzero_bounds: raw.nonzero_bounds }
      : { type: "tree_node", id: raw.id, nonzero_bounds: raw.nonzero_bounds };
  }
  if (kind === "pixel_bounds_nonzero") {
    if (raw.region !== "crop" && raw.region !== "full") {
      throw new Error(`Invalid ${label}.region: expected 'crop' or 'full'`);
    }
    return { type: "pixel_bounds_nonzero", region: raw.region };
  }
  throw new Error(`Invalid ${label}.type: unknown assertion type '${String(kind)}'`);
}

function validateAssertions(raw: unknown, label: string): ParityAssertion[] {
  if (!Array.isArray(raw) || raw.length === 0) {
    throw new Error(`Invalid ${label}: expected non-empty array of assertions`);
  }
  return raw.map((item, idx) => validateAssertion(item, `${label}[${idx}]`));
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

  let preamble: ParityStep[] | undefined;
  if (obj.preamble !== undefined && obj.preamble !== null) {
    preamble = validateSteps(obj.preamble, "preamble");
  }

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
    let refStatus: RefStatus | undefined;
    if (raw.ref_status !== undefined && raw.ref_status !== null) {
      if (typeof raw.ref_status !== "string" || !VALID_REF_STATUSES.has(raw.ref_status as RefStatus)) {
        throw new Error(`Invalid ref_status on '${id}': ${String(raw.ref_status)}`);
      }
      refStatus = raw.ref_status as RefStatus;
      if (refMode === "golden" && refStatus !== "golden_present" && refStatus !== "missing_golden") {
        throw new Error(`Invalid ref_status '${refStatus}' on golden case '${id}'`);
      }
      if (
        refMode === "upstream_neoforge" &&
        refStatus !== "jar_present" &&
        refStatus !== "missing_upstream_jar"
      ) {
        throw new Error(`Invalid ref_status '${refStatus}' on upstream_neoforge case '${id}'`);
      }
    }
    let mcVersions: string[] | undefined;
    if (raw.mc_versions !== undefined && raw.mc_versions !== null) {
      if (
        !Array.isArray(raw.mc_versions) ||
        raw.mc_versions.length === 0 ||
        raw.mc_versions.some((v) => typeof v !== "string" || v.trim().length === 0)
      ) {
        throw new Error(`Invalid mc_versions on '${id}': expected non-empty string array`);
      }
      mcVersions = raw.mc_versions as string[];
      if (!mcVersions.includes(raw.mc_version)) {
        throw new Error(`Invalid mc_versions on '${id}': must include mc_version '${raw.mc_version}'`);
      }
    }
    let seedStr: string | undefined;
    if (raw.seed !== undefined && raw.seed !== null) {
      if (typeof raw.seed !== "string" || !/^0x[0-9a-fA-F]+$/.test(raw.seed)) {
        throw new Error(`Invalid seed on '${id}': expected hex string like ${CANONICAL_SEED_HEX}`);
      }
      seedStr = raw.seed;
    }
    let viewport: [number, number] | undefined;
    if (raw.viewport !== undefined && raw.viewport !== null) {
      if (
        !Array.isArray(raw.viewport) ||
        raw.viewport.length !== 2 ||
        !Number.isSafeInteger(raw.viewport[0]) ||
        !Number.isSafeInteger(raw.viewport[1]) ||
        raw.viewport[0] <= 0 ||
        raw.viewport[1] <= 0
      ) {
        throw new Error(`Invalid viewport on '${id}': expected [width, height] positive integers`);
      }
      viewport = [raw.viewport[0] as number, raw.viewport[1] as number];
    }
    let guiScale: number | undefined;
    if (raw.gui_scale !== undefined && raw.gui_scale !== null) {
      if (
        typeof raw.gui_scale !== "number" ||
        !Number.isSafeInteger(raw.gui_scale) ||
        raw.gui_scale < 1 ||
        raw.gui_scale > 16
      ) {
        throw new Error(`Invalid gui_scale on '${id}': expected integer in [1, 16]`);
      }
      guiScale = raw.gui_scale;
    }
    cases.push({
      id,
      mod,
      kind: typeof raw.kind === "string" ? raw.kind : undefined,
      title: typeof raw.title === "string" ? raw.title : undefined,
      description: typeof raw.description === "string" ? raw.description : undefined,
      reference_mode: refMode,
      ...(refStatus !== undefined ? { ref_status: refStatus } : {}),
      golden_path: goldenPath,
      mc_version: raw.mc_version,
      ...(mcVersions !== undefined ? { mc_versions: mcVersions } : {}),
      ...(seedStr !== undefined ? { seed: seedStr } : {}),
      ...(viewport !== undefined ? { viewport } : {}),
      ...(guiScale !== undefined ? { gui_scale: guiScale } : {}),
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
      setup: (() => {
        if (raw.setup === undefined || raw.setup === null) return undefined;
        if (typeof raw.setup !== "string" || raw.setup.trim().length === 0) {
          throw new Error(`Invalid setup on '${id}': expected non-empty string`);
        }
        return raw.setup;
      })(),
      steps:
        raw.steps !== undefined && raw.steps !== null
          ? validateSteps(raw.steps, `${id}.steps`)
          : undefined,
      assertions:
        raw.assertions !== undefined && raw.assertions !== null
          ? validateAssertions(raw.assertions, `${id}.assertions`)
          : undefined,
    });
  }
  return {
    path: safePath,
    manifest: {
      version: 1,
      defaults: def as unknown as ParityDefaults,
      ...(preamble !== undefined ? { preamble } : {}),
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

function isExecutableFile(filePath: string): boolean {
  try {
    if (!statSync(filePath).isFile()) return false;
    if (process.platform !== "win32") {
      accessSync(filePath, fsConstants.X_OK);
    }
    return true;
  } catch {
    return false;
  }
}

function findRepoMarrowExe(): string | null {
  const name = process.platform === "win32" ? "marrow.exe" : "marrow";
  const candidates = [
    join(REPO_ROOT, "dist", name),
    join(REPO_ROOT, "cli", "build", name),
    join(REPO_ROOT, "cli", name),
    join(REPO_ROOT, "build", name),
    join(REPO_ROOT, "target", "release", name),
  ];
  for (const candidate of candidates) {
    if (isExecutableFile(candidate)) return resolve(candidate);
  }
  return null;
}

export function findMarrowExe(explicit?: string | null): string | null {
  const prioritized: Array<[string | undefined | null, string]> = [
    [explicit, "marrow binary"],
    [process.env.MARROW_BIN, "MARROW_BIN"],
    [process.env.MARROW_EXE, "MARROW_EXE"],
  ];
  for (const [raw, label] of prioritized) {
    if (!raw || raw.trim().length === 0) continue;
    const cleaned = assertSafePathSyntax(raw, label);
    const resolved = resolve(process.cwd(), cleaned);
    if (isExecutableFile(resolved)) return resolved;
  }
  const repoFound = findRepoMarrowExe();
  if (repoFound) {
    return repoFound;
  }
  const name = process.platform === "win32" ? "marrow.exe" : "marrow";
  const pathEnv = process.env.PATH ?? process.env.Path ?? "";
  if (pathEnv.length > 0) {
    const whichHit =
      Bun.which(name, { PATH: pathEnv }) ??
      (name !== "marrow" ? Bun.which("marrow", { PATH: pathEnv }) : null);
    if (whichHit && isExecutableFile(whichHit)) {
      return resolve(whichHit);
    }
    for (const rawEntry of pathEnv.split(delimiter)) {
      const entry = rawEntry.trim().replace(/^"(.*)"$/, "$1");
      if (!entry) continue;
      const candidate = join(entry, name);
      if (isExecutableFile(candidate)) return resolve(candidate);
    }
  }
  const home =
    process.platform === "win32"
      ? process.env.USERPROFILE || process.env.HOME || homedir()
      : process.env.HOME || homedir();
  if (home) {
    const localBin = join(home, ".local", "bin", name);
    if (isExecutableFile(localBin)) return resolve(localBin);
  }
  return null;
}

function resolveDiffEngine(
  _requested: DiffEngineOption,
  explicitExe?: string | null
): { engine: ResolvedDiffEngine; marrowExe: string } {
  if (explicitExe !== undefined && explicitExe !== null) {
    const safeExe = resolveSafeInputFile(explicitExe, "marrow binary");
    return { engine: "marrow", marrowExe: safeExe };
  }
  const found = findMarrowExe(null);
  if (!found) {
    throw new Error(
      "marrow CLI binary was not found. Set MARROW_BIN, pass --marrow-exe <path>, or build cli."
    );
  }
  return { engine: "marrow", marrowExe: found };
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

export function resolveGoldenPng(c: ParityCase, repoRoot = REPO_ROOT): string | null {
  if (c.reference_mode !== "golden" || !c.golden_path) return null;
  const cleaned = assertSafePathSyntax(c.golden_path, `golden_path for '${c.id}'`);
  if (isAbsolute(cleaned)) {
    throw new Error(`Invalid golden_path on '${c.id}': expected relative path`);
  }
  const safe = resolveSafeReadPath(cleaned, `golden_path for '${c.id}'`, repoRoot);
  try {
    const st = statSync(safe);
    if (st.isFile()) return realpathSync(safe);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | null)?.code;
    if (code !== "ENOENT") throw err;
  }
  return null;
}

function findReferencePng(refDir: string, c: ParityCase, repoRoot = REPO_ROOT): string | null {
  const fromRefDir = findCasePng(refDir, c, "reference PNG");
  if (fromRefDir !== null) return fromRefDir;
  return resolveGoldenPng(c, repoRoot);
}

const PNG_SIGNATURE = new Uint8Array([137, 80, 78, 71, 13, 10, 26, 10]);

function makePngChunk(type: string, payload: Uint8Array): Uint8Array {
  const out = new Uint8Array(12 + payload.length);
  const view = new DataView(out.buffer);
  view.setUint32(0, payload.length, false);
  for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i);
  out.set(payload, 8);
  view.setUint32(8 + payload.length, Number(Bun.hash.crc32(out.subarray(4, 8 + payload.length))) >>> 0, false);
  return out;
}

/** Minimal uncompressed-filter-0 RGBA8 PNG encoder used solely to synthesize self-test fixtures. */
function encodeRgba8Png(img: RgbaImage): Uint8Array {
  const { width, height, data } = img;
  if (width <= 0 || height <= 0 || data.length !== width * height * 4) {
    throw new Error(`Invalid RGBA8 fixture image: ${width}x${height} (${data.length} B)`);
  }
  const ihdr = new Uint8Array(13);
  const iv = new DataView(ihdr.buffer);
  iv.setUint32(0, width, false);
  iv.setUint32(4, height, false);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  const stride = width * 4;
  const raw = new Uint8Array(height * (stride + 1));
  for (let y = 0; y < height; y++) {
    raw[y * (stride + 1)] = 0; // filter None
    raw.set(data.subarray(y * stride, (y + 1) * stride), y * (stride + 1) + 1);
  }
  const idat = new Uint8Array(deflateSync(raw, { level: 1 }));
  const cIhdr = makePngChunk("IHDR", ihdr);
  const cIdat = makePngChunk("IDAT", idat);
  const cIend = makePngChunk("IEND", new Uint8Array(0));
  const out = new Uint8Array(PNG_SIGNATURE.length + cIhdr.length + cIdat.length + cIend.length);
  let off = 0;
  for (const part of [PNG_SIGNATURE, cIhdr, cIdat, cIend]) {
    out.set(part, off);
    off += part.length;
  }
  return out;
}

function writePngFile(img: RgbaImage, outPath: string): string {
  mkdirSync(dirname(outPath), { recursive: true });
  writeFileSync(outPath, encodeRgba8Png(img));
  return outPath;
}

function readPngInfoViaMarrow(
  marrowExe: string,
  pngPath: string
): { width: number; height: number; bitDepth: number; colorType: number; interlace: number; bytes: number } {
  const proc = Bun.spawnSync([marrowExe, "diff-png", "--info", pngPath, "--json"], {
    env: buildSubprocessEnv(),
    stdout: "pipe",
    stderr: "pipe",
  });
  const stdout = Buffer.from(proc.stdout).toString("utf8").trim();
  const stderr = Buffer.from(proc.stderr).toString("utf8").trim();
  const parsed = stdout.length > 0 ? (JSON.parse(stdout) as Record<string, unknown>) : null;
  if (proc.exitCode !== 0 || !parsed || parsed.ok !== true) {
    throw new Error(
      `marrow diff-png --info failed (exit ${proc.exitCode}): ${String(parsed?.error ?? (stderr || stdout))}`
    );
  }
  return {
    width: Number(parsed.width ?? 0),
    height: Number(parsed.height ?? 0),
    bitDepth: Number(parsed.bit_depth ?? 0),
    colorType: Number(parsed.color_type ?? 0),
    interlace: Number(parsed.interlace ?? 0),
    bytes: Number(parsed.bytes ?? 0),
  };
}

function diffViaMarrow(
  marrowExe: string,
  actualPath: string,
  refPath: string,
  maxMae: number,
  maxChangedPct: number,
  diffOutPath: string | null,
  alwaysDiff: boolean,
  crop: CropRect | null = null
): RegionDiffResult {
  if (diffOutPath !== null) {
    mkdirSync(dirname(diffOutPath), { recursive: true });
    rmSync(diffOutPath, { force: true });
  }
  const args = [marrowExe, "diff-png", actualPath, refPath];
  if (crop !== null) {
    args.push("--crop", `${crop[0]},${crop[1]},${crop[2]},${crop[3]}`);
  }
  args.push("--max-mae", String(maxMae));
  if (diffOutPath !== null) {
    args.push("--diff-out", diffOutPath);
    if (alwaysDiff) args.push("--always-diff");
  }
  args.push("--json");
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
    return {
      dimensionMismatch: true,
      actualWidth: Number(parsed.width ?? 0),
      actualHeight: Number(parsed.height ?? 0),
      expectedWidth: Number(parsed.expected_width ?? 0),
      expectedHeight: Number(parsed.expected_height ?? 0),
      mae: 1,
      changedPixels: 0,
      totalPixels: 0,
      changedPct: 100,
      maxChannelDelta: 255,
      maePassed: false,
      changedPassed: false,
      diffPath: null,
    };
  }
  if (proc.exitCode !== 0 && proc.exitCode !== 1) {
    throw new Error(
      `marrow diff-png failed (exit ${proc.exitCode}): ${String(parsed.error ?? (stderr || stdout))}`
    );
  }
  if (crop !== null && isPlainObject(parsed.crop)) {
    const effW = Number(parsed.crop.w ?? 0);
    const effH = Number(parsed.crop.h ?? 0);
    if (effW !== crop[2] || effH !== crop[3]) {
      throw new Error(
        `crop [${crop.join(",")}] was clamped to [${crop[0]},${crop[1]},${effW},${effH}] (exceeds image bounds)`
      );
    }
  }
  const changedPixels = Number(parsed.changed_pixels ?? 0);
  const totalPixels = Number(parsed.total_pixels ?? parsed.pixels_compared ?? 0);
  const exactChangedPct = totalPixels > 0 ? (changedPixels / totalPixels) * 100 : 0;
  // Reconstruct full-precision IEEE-754 MAE from exact integer sum_abs when emitted.
  const mae =
    typeof parsed.sum_abs === "number" && Number.isFinite(parsed.sum_abs) && totalPixels > 0
      ? parsed.sum_abs / (totalPixels * 4 * 255)
      : Number(parsed.mae ?? 0);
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
    maxChannelDelta: Number(parsed.max_channel_delta ?? parsed.max_channel_diff ?? 0),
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

  {
    for (const c of opts.cases) {
      const refPath = findReferencePng(refDir, c);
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
          failure_reasons: (() => {
            const expectedRef =
              c.reference_mode === "golden" && c.golden_path
                ? `${c.id}.png or ${c.golden_path}`
                : `${c.id}.png`;
            return actualPath === null
              ? [`missing reference PNG (${expectedRef}) and Marrow PNG`]
              : [`missing reference PNG (${expectedRef})`];
          })(),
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

      try {
        const fullRes = diffViaMarrow(
          marrowExe,
          actualPath,
          refPath,
          c.max_mae_full,
          c.max_changed_pixel_pct,
          fullDiffCandidate,
          alwaysDiff
        );
        recordRegionFailures("full", fullRes, c.max_mae_full, c.max_changed_pixel_pct, reasons);
        const fullPassed = !fullRes.dimensionMismatch && fullRes.maePassed && fullRes.changedPassed;

        let cropRes: RegionDiffResult | null = null;
        let cropPassed: boolean | null = null;
        if (c.crop !== undefined) {
          if (fullRes.dimensionMismatch) {
            cropPassed = false;
            const refBoundsErr = validateCropInBounds(fullRes.expectedWidth, fullRes.expectedHeight, c.crop);
            const actualBoundsErr = validateCropInBounds(fullRes.actualWidth, fullRes.actualHeight, c.crop);
            if (refBoundsErr !== null) reasons.push(`crop(ref): ${refBoundsErr}`);
            if (actualBoundsErr !== null) reasons.push(`crop(actual): ${actualBoundsErr}`);
            if (refBoundsErr === null && actualBoundsErr === null) {
              reasons.push("crop: skipped due to full-frame dimension mismatch");
            }
          } else {
            const refBoundsErr = validateCropInBounds(fullRes.expectedWidth, fullRes.expectedHeight, c.crop);
            const actualBoundsErr = validateCropInBounds(fullRes.actualWidth, fullRes.actualHeight, c.crop);
            if (refBoundsErr !== null || actualBoundsErr !== null) {
              cropPassed = false;
              if (refBoundsErr !== null) reasons.push(`crop(ref): ${refBoundsErr}`);
              if (actualBoundsErr !== null) reasons.push(`crop(actual): ${actualBoundsErr}`);
            } else {
              cropRes = diffViaMarrow(
                marrowExe,
                actualPath,
                refPath,
                c.max_mae_crop,
                c.max_changed_pixel_pct,
                cropDiffCandidate,
                alwaysDiff,
                c.crop
              );
              recordRegionFailures("crop", cropRes, c.max_mae_crop, c.max_changed_pixel_pct, reasons);
              cropPassed = !cropRes.dimensionMismatch && cropRes.maePassed && cropRes.changedPassed;
            }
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
      status = findReferencePng(refDir, c) ? "PRESENT" : "MISSING_REF";
    } else if (c.reference_mode === "golden") {
      status = resolveGoldenPng(c) ? "GOLDEN_OK" : "GOLDEN_MISSING";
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
  assert(!/\btodo\b|\bfixme\b|\bplaceholder\b/i.test(rawManifestText), "parity_cases.json must contain zero TODO/FIXME/placeholder markers");
  assert(!/[A-Za-z]:[\\/]Users[\\/]/i.test(rawManifestText), "parity_cases.json must contain zero hardcoded user paths");
  assert(loaded.manifest.defaults.seed === CANONICAL_SEED, "manifest seed must be 0x6D6172726F77");
  assert(loaded.manifest.defaults.width === 1280 && loaded.manifest.defaults.height === 720, "manifest must be 1280x720");
  assert(loaded.manifest.defaults.guiScale === 2, "manifest guiScale must be 2");
  assert(loaded.manifest.defaults.time === 6000 && loaded.manifest.defaults.weather === "clear", "manifest time/weather mismatch");
  assert(loaded.manifest.defaults.env?.ALSOFT_DRIVERS === "null", "manifest must set ALSOFT_DRIVERS=null");
  const defOpts = loaded.manifest.defaults.options;
  assert(defOpts !== undefined, "manifest defaults.options must be defined");
  assert(
    defOpts!.soundCategory_master === 0 || defOpts!.soundCategory_master === "0.0",
    "manifest defaults.options must set soundCategory_master:0.0"
  );
  assert(defOpts!.narrator === 0 || defOpts!.narrator === "0", "manifest defaults.options must set narrator:0");
  assert(defOpts!.tutorialStep === "none", "manifest defaults.options must set tutorialStep:none");
  assert(loaded.manifest.cases.length === 29, `manifest must contain exactly 29 cases, got ${loaded.manifest.cases.length}`);

  // Cross-check action verbs and state_eq fields directly against packages/agent/agent/{lib,bot_media}.blood
  const agentLibPath = join(REPO_ROOT, "packages", "agent", "agent", "lib.blood");
  const botMediaPath = join(REPO_ROOT, "packages", "agent", "agent", "bot_media.blood");
  if (existsSync(agentLibPath) && existsSync(botMediaPath)) {
    const libSrc = readFileSync(agentLibPath, "utf8");
    const bmSrc = readFileSync(botMediaPath, "utf8");
    const paStart = libSrc.indexOf("fn parse_action_bytes");
    const paEnd = libSrc.indexOf("fn apply_action");
    assert(paStart >= 0 && paEnd > paStart, "failed to locate parse_action_bytes in packages/agent/agent/lib.blood");
    const coreFromBlood = new Set(
      [...libSrc.slice(paStart, paEnd).matchAll(/if kind == "([a-z0-9_]+)"/g)].map((m) => m[1]!)
    );
    const bmStart = bmSrc.indexOf("fn dispatch_world_act");
    const bmEnd = bmSrc.indexOf("fn encode_events_json");
    assert(bmStart >= 0 && bmEnd > bmStart, "failed to locate dispatch_world_act in packages/agent/agent/bot_media.blood");
    const botFromBlood = new Set(
      [...bmSrc.slice(bmStart, bmEnd).matchAll(/if kind == "([a-z0-9_]+)"/g)].map((m) => m[1]!)
    );
    const allFromBlood = new Set([...coreFromBlood, ...botFromBlood]);
    assert(allFromBlood.size === VALID_AGENT_ACT_VERBS.size, `VALID_AGENT_ACT_VERBS count mismatch: ts=${VALID_AGENT_ACT_VERBS.size}, blood=${allFromBlood.size}`);
    for (const v of VALID_AGENT_ACT_VERBS) {
      assert(allFromBlood.has(v), `VALID_AGENT_ACT_VERBS contains '${v}' missing from packages/agent/agent/`);
    }
    const sfStart = libSrc.indexOf("fn state_field_equals");
    const sfEnd = libSrc.indexOf("fn is_server_idle");
    assert(sfStart >= 0 && sfEnd > sfStart, "failed to locate state_field_equals in packages/agent/agent/lib.blood");
    const fieldsFromBlood = new Set(
      [...libSrc.slice(sfStart, sfEnd).matchAll(/field == "([a-z0-9_]+)"/g)].map((m) => m[1]!)
    );
    assert(fieldsFromBlood.size === VALID_STATE_FIELDS.size, `VALID_STATE_FIELDS count mismatch: ts=${VALID_STATE_FIELDS.size}, blood=${fieldsFromBlood.size}`);
    for (const f of VALID_STATE_FIELDS) {
      assert(fieldsFromBlood.has(f), `VALID_STATE_FIELDS contains '${f}' missing from packages/agent/agent/lib.blood`);
    }
    checks += 4;
  }

  const requiredIds = [
    "vanilla_title_26_1_2",
    "vanilla_title_1_21_1",
    "vanilla_hud_26_1_2",
    "vanilla_hud_1_21_1",
    "laser_node_3d",
    "laser_node_3d_angle2",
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
  assert(manifestIds.size === 29, "manifest must have 29 unique case IDs");
  for (const id of requiredIds) {
    assert(manifestIds.has(id), `manifest missing required case '${id}'`);
  }
  const modCounts = new Map<string, number>();
  for (const c of loaded.manifest.cases) {
    modCounts.set(c.mod, (modCounts.get(c.mod) ?? 0) + 1);
  }
  assert(
    modCounts.get("vanilla") === 4 &&
      modCounts.get("laserio") === 7 &&
      modCounts.get("enderio") === 6 &&
      modCounts.get("refinedstorage") === 5 &&
      modCounts.get("mekanism") === 5 &&
      modCounts.get("jei") === 2,
    `unexpected per-mod case counts: ${JSON.stringify(Object.fromEntries(modCounts))}`
  );
  assert(
    Array.isArray(loaded.manifest.preamble) && loaded.manifest.preamble.length > 0,
    "manifest must define non-empty shared preamble"
  );
  const preambleHasFloor = loaded.manifest.preamble!.some(
    (s) =>
      s.method === "POST" &&
      s.path === "/act" &&
      s.body?.type === "cmd" &&
      typeof s.body.text === "string" &&
      s.body.text.includes("/fill -16 63 -16 16 63 16")
  );
  assert(preambleHasFloor, "shared preamble must build y=63 arena floor");
  const manifestById = new Map(loaded.manifest.cases.map((c) => [c.id, c]));
  let steppedCount = 0;
  let setupCount = 0;
  for (const c of loaded.manifest.cases) {
    assert(c.max_mae_full <= 0.002, `${c.id}: max_mae_full must be <= 0.002`);
    assert(c.max_mae_crop <= 0.001, `${c.id}: max_mae_crop must be <= 0.001`);
    assert(c.max_changed_pixel_pct <= 0.5, `${c.id}: max_changed_pixel_pct must be <= 0.5`);
    assert(
      Array.isArray(c.mc_versions) && c.mc_versions.includes(c.mc_version),
      `${c.id}: mc_versions must include mc_version '${c.mc_version}'`
    );
    assert(c.seed === CANONICAL_SEED_HEX, `${c.id}: seed must be ${CANONICAL_SEED_HEX}`);
    assert(
      Array.isArray(c.viewport) && c.viewport[0] === 1280 && c.viewport[1] === 720,
      `${c.id}: viewport must be [1280, 720]`
    );
    assert(c.gui_scale === CANONICAL_GUI_SCALE, `${c.id}: gui_scale must be 2`);
    assert(c.crop !== undefined, `${c.id}: crop must be defined`);
    assert(
      validateCropInBounds(1280, 720, c.crop!) === null,
      `${c.id}: crop [${c.crop!.join(",")}] must fit within 1280x720`
    );
    const expectedRefStatus: RefStatus =
      c.reference_mode === "golden"
        ? c.golden_path
          ? "golden_present"
          : "missing_golden"
        : c.mod === "refinedstorage"
          ? "missing_upstream_jar"
          : "jar_present";
    assert(
      c.ref_status === expectedRefStatus,
      `${c.id}: expected ref_status '${expectedRefStatus}', got '${String(c.ref_status)}'`
    );
    assert(Array.isArray(c.steps) && c.steps.length > 0, `${c.id}: expected non-empty executable steps array`);
    assert(c.setup === undefined, `${c.id}: prose setup must be replaced by executable steps`);
    steppedCount++;
    const shotIdx = c.steps!.findIndex(
      (s) => s.method === "GET" && s.path.startsWith("/screenshot") && s.save === `${c.id}.png`
    );
    assert(shotIdx >= 0, `${c.id}: steps must include GET /screenshot saving '${c.id}.png'`);

    // Verify all interact/place steps have a preceding teleport within 4.5-block reach
    let curPos: [number, number, number] | null = null;
    for (const s of c.steps!) {
      if (s.path === "/act" && s.body?.type === "teleport" && Array.isArray(s.body.pos) && s.body.pos.length === 3) {
        curPos = s.body.pos as [number, number, number];
      } else if (
        s.path === "/act" &&
        (s.body?.type === "interact" || s.body?.type === "place") &&
        Array.isArray(s.body.pos) &&
        s.body.pos.length === 3
      ) {
        assert(curPos !== null, `${c.id}: ${String(s.body.type)} must follow a teleport`);
        const [bx, by, bz] = s.body.pos as [number, number, number];
        const dist = Math.hypot(bx + 0.5 - curPos![0], by + 0.5 - (curPos![1] + 1.62), bz + 0.5 - curPos![2]);
        assert(dist < 4.5, `${c.id}: ${String(s.body.type)} reach ${dist.toFixed(2)} exceeds 4.5 blocks`);
      }
    }

    // Verify non-vanilla GUI cases wait for a /tree node and close with Escape after screenshot
    if (c.kind === "gui" && c.mod !== "vanilla") {
      assert(
        c.steps!.some((s, idx) => idx < shotIdx && s.path === "/wait" && typeof s.body?.tree_has === "string"),
        `${c.id}: GUI case must wait for tree_has node before screenshot`
      );
      assert(
        c.steps!.some((s, idx) => idx > shotIdx && s.path === "/act" && s.body?.type === "key" && s.body.key === "Escape"),
        `${c.id}: GUI case must press Escape after screenshot`
      );
    }

    // Verify semantic assertions (traps == 0, pixel bounds, /tree node for mod GUIs)
    assert(Array.isArray(c.assertions) && c.assertions.length > 0, `${c.id}: assertions must be non-empty`);
    assert(
      c.assertions!.some((a) => a.type === "state_eq" && a.field === "trap_count" && a.value === 0),
      `${c.id}: assertions must check trap_count == 0`
    );
    assert(
      c.assertions!.some((a) => a.type === "pixel_bounds_nonzero"),
      `${c.id}: assertions must check pixel_bounds_nonzero`
    );
    if (c.kind === "gui" && c.mod !== "vanilla") {
      assert(
        c.assertions!.some((a) => a.type === "tree_node" && a.id.startsWith(`mod:${c.mod}/`) && a.nonzero_bounds),
        `${c.id}: GUI case assertions must include mod:${c.mod}/* tree_node with nonzero_bounds`
      );
    }
    if (c.setup !== undefined) setupCount++;
    checks++;
  }
  assert(steppedCount === 29 && setupCount === 0, `expected 29/29 stepped cases and 0 setup cases, got ${steppedCount} + ${setupCount}`);
  const cmdTexts = (id: string): string[] =>
    (manifestById.get(id)?.steps ?? [])
      .filter((s) => s.path === "/act" && s.body?.type === "cmd" && typeof s.body.text === "string")
      .map((s) => String(s.body!.text));
  assert(
    cmdTexts("laser_connector_3d").some((t) => t.includes("laserio:laser_connector[facing=down]")) &&
      !cmdTexts("laser_connector_3d").some((t) => t.includes("facing=up")),
    "laser_connector_3d must use facing=down"
  );
  assert(
    cmdTexts("laser_connector_adv_3d").some((t) => t.includes("laserio:laser_connector_advanced[facing=down]")) &&
      !cmdTexts("laser_connector_adv_3d").some((t) => t.includes("facing=up")),
    "laser_connector_adv_3d must use facing=down"
  );
  const angle2Steps = manifestById.get("laser_node_3d_angle2")!.steps!;
  const gravZeroIdx = angle2Steps.findIndex(
    (s) => s.body?.type === "cmd" && String(s.body.text).includes("generic.gravity base set 0") && !String(s.body.text).includes("0.08")
  );
  const angle2ShotIdx = angle2Steps.findIndex((s) => s.method === "GET" && s.path.startsWith("/screenshot"));
  const gravRestoreIdx = angle2Steps.findIndex(
    (s) => s.body?.type === "cmd" && String(s.body.text).includes("generic.gravity base set 0.08")
  );
  assert(gravZeroIdx >= 0 && gravZeroIdx < angle2ShotIdx && gravRestoreIdx > angle2ShotIdx, "laser_node_3d_angle2 must disable gravity for shot and restore 0.08");
  const beamSteps = manifestById.get("laser_beams_occluded")!.steps!;
  let lastPos: [number, number, number] | null = null;
  let interactCount = 0;
  for (const s of beamSteps) {
    if (s.body?.type === "teleport" && Array.isArray(s.body.pos) && s.body.pos.length === 3) {
      lastPos = s.body.pos as [number, number, number];
    } else if (s.body?.type === "interact" && Array.isArray(s.body.pos) && s.body.pos.length === 3) {
      assert(lastPos !== null, "laser_beams_occluded must teleport before interact");
      const [bx, by, bz] = s.body.pos as [number, number, number];
      const dist = Math.hypot(bx + 0.5 - lastPos![0], by + 0.5 - (lastPos![1] + 1.62), bz + 0.5 - lastPos![2]);
      assert(dist < 4.5, `laser_beams_occluded interact reach too far: ${dist.toFixed(2)}`);
      interactCount++;
    }
  }
  assert(interactCount === 2, "laser_beams_occluded must perform 2 wrench-link interacts");
  assert(JSON.stringify(manifestById.get("laser_node_gui_north")!.crop) === "[264,140,552,404]", "laser_node_gui_north crop mismatch");
  assert(JSON.stringify(manifestById.get("laser_card_item_gui")!.crop) === "[414,178,402,364]", "laser_card_item_gui crop mismatch");
  assert(JSON.stringify(manifestById.get("jei_overlay_grid")!.crop) === "[916,8,356,704]", "jei_overlay_grid crop mismatch");
  assert(JSON.stringify(manifestById.get("jei_recipe_lookup_gui")!.crop) === "[398,48,440,646]", "jei_recipe_lookup_gui crop mismatch");
  // Wave 4B & vanilla specific step invariants
  const cableSteps = manifestById.get("cable_6way_3d")!.steps!;
  const cableShotIdx = cableSteps.findIndex((s) => s.method === "GET" && s.path.startsWith("/screenshot"));
  const cablePlacements = cableSteps.filter(
    (s, idx) => idx < cableShotIdx && s.body?.type === "cmd" && String(s.body.text).includes("refinedstorage:cable replace")
  );
  assert(cablePlacements.length === 7, `cable_6way_3d must place 7 cables, got ${cablePlacements.length}`);
  const floorRestored = cableSteps.some(
    (s, idx) =>
      idx > cableShotIdx &&
      s.body?.type === "cmd" &&
      String(s.body.text).includes("/setblock 0 63 2 minecraft:grass_block replace")
  );
  assert(floorRestored, "cable_6way_3d must restore y=63 arena floor after screenshot");
  const conduitCmds = cmdTexts("conduit_bundle_3d");
  assert(
    conduitCmds.some((t) => t.includes("minecraft:chest")) &&
      conduitCmds.some((t) => t.includes("enderio:item_conduit")) &&
      conduitCmds.some((t) => t.includes("enderio:energy_conduit")) &&
      conduitCmds.some((t) => t.includes("enderio:fluid_conduit")) &&
      conduitCmds.some((t) => t.includes("enderio:redstone_conduit")),
    "conduit_bundle_3d must set up chest and all 4 conduit items"
  );
  for (const hudId of ["vanilla_hud_26_1_2", "vanilla_hud_1_21_1"]) {
    const hSteps = manifestById.get(hudId)!.steps!;
    const hShot = hSteps.findIndex((s) => s.method === "GET" && s.path.startsWith("/screenshot"));
    assert(
      hSteps.some((s, i) => i < hShot && s.body?.type === "cmd" && String(s.body.text).includes("/gamemode survival")),
      `${hudId} must enter survival mode before screenshot`
    );
    assert(
      hSteps.some((s, i) => i < hShot && s.body?.type === "cmd" && String(s.body.text).includes("/xp set @p 12 levels")),
      `${hudId} must set XP level 12`
    );
    assert(
      hSteps.some((s, i) => i > hShot && s.body?.type === "cmd" && String(s.body.text).includes("/gamemode creative")),
      `${hudId} must restore creative mode after screenshot`
    );
  }
  checks += 26;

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

    // Minimal fixture PNG header sanity (runs even when marrow CLI is not installed)
    const idBytes = new Uint8Array(readFileSync(join(refDir, "identical.png")));
    assert(idBytes.length > 33 && PNG_SIGNATURE.every((b, i) => idBytes[i] === b), "fixture PNG signature mismatch");
    const idView = new DataView(idBytes.buffer, idBytes.byteOffset, idBytes.byteLength);
    assert(idView.getUint32(16, false) === 64 && idView.getUint32(20, false) === 64, "fixture PNG IHDR dims mismatch");
    assert(idBytes[24] === 8 && idBytes[25] === 6, "fixture PNG must be 8-bit RGBA");
    checks += 3;

    const expectedBelowMae = 5 / (32 * 32 * 4 * 255);
    const expectedAboveMae = 5 / (2 * 2 * 4 * 255);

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
    expectThrow(() => resolveSafeWritePath("../escape.png", "out", diffDir), "traversal", "write traversal");
    expectThrow(() => resolveSafeWritePath("subdir/", "out", diffDir), "not a directory", "write trailing slash");
    mkdirSync(diffDir, { recursive: true });
    const existingSub = join(diffDir, "existing-dir");
    mkdirSync(existingSub, { recursive: true });
    expectThrow(() => resolveSafeWritePath("existing-dir", "out", diffDir), "existing directory", "write existing dir");
    assert(resolveSafeWritePath("ok-diff.png", "out", diffDir) === resolve(diffDir, "ok-diff.png"), "valid write path mismatch");
    checks++;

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

    // Schema validation for executable steps and backward-compatible setup strings
    const writeTmpManifest = (name: string, payload: unknown): string => {
      const p = join(workDir, name);
      writeFileSync(p, JSON.stringify(payload));
      return p;
    };
    const validDualPath = writeTmpManifest("dual.json", {
      version: 1,
      defaults: loaded.manifest.defaults,
      preamble: [{ method: "POST", path: "/act", body: { type: "cmd", text: "/time set 6000" } }],
      cases: [
        {
          id: "c_steps",
          mod: "laserio",
          reference_mode: "upstream_neoforge",
          mc_version: "1.21.1",
          camera: cam,
          max_mae_full: 0.002,
          max_mae_crop: 0.001,
          max_changed_pixel_pct: 0.5,
          steps: [
            { method: "POST", path: "/config", body: { key: "laserio.enabled", value: "1" } },
            { method: "POST", path: "/wait", body: { frames: 2 } },
            { method: "GET", path: "/screenshot?stage=final", save: "c_steps.png" },
          ],
        },
        {
          id: "c_setup",
          mod: "enderio",
          reference_mode: "upstream_neoforge",
          mc_version: "1.21.1",
          camera: cam,
          max_mae_full: 0.002,
          max_mae_crop: 0.001,
          max_changed_pixel_pct: 0.5,
          setup: "Legacy prose setup",
        },
      ],
    });
    const dual = loadManifest(validDualPath);
    assert(dual.manifest.preamble?.length === 1 && dual.manifest.cases[0]!.steps?.length === 3 && dual.manifest.cases[1]!.setup === "Legacy prose setup", "dual manifest load failed");
    checks++;
    const badManifestCases: [string, unknown, string][] = [
      ["empty steps", { steps: [] }, "non-empty array"],
      ["bad method", { steps: [{ method: "DELETE", path: "/act", body: { type: "quit" } }] }, "method"],
      ["missing act type", { steps: [{ method: "POST", path: "/act", body: {} }] }, "body.type"],
      ["empty wait", { steps: [{ method: "POST", path: "/wait", body: { timeout_ms: 1000 } }] }, "predicate"],
      ["bad config value", { steps: [{ method: "POST", path: "/config", body: { key: "k", value: 1 } }] }, "body.value"],
      ["get with body", { steps: [{ method: "GET", path: "/screenshot", body: {} }] }, "must not include"],
      ["save traversal", { steps: [{ method: "GET", path: "/screenshot", save: "../a.png" }] }, "traversal"],
      ["save slash", { steps: [{ method: "GET", path: "/screenshot", save: "sub/a.png" }] }, "plain filename"],
      ["non-string setup", { setup: 123 }, "non-empty string"],
      ["unknown act verb", { steps: [{ method: "POST", path: "/act", body: { type: "bogus_verb" } }] }, "unknown agent action verb"],
      ["unknown wait predicate", { steps: [{ method: "POST", path: "/wait", body: { bogus_pred: true } }] }, "unknown /wait predicate"],
      ["invalid route", { steps: [{ method: "POST", path: "/nope", body: {} }] }, "unsupported POST agent route"],
      ["invalid ref_status", { ref_status: "invalid_status" }, "Invalid ref_status"],
      ["mismatched ref_status", { reference_mode: "golden", ref_status: "jar_present" }, "Invalid ref_status"],
      ["invalid assertion type", { assertions: [{ type: "magic" }] }, "unknown assertion type"],
      ["invalid assertion field", { assertions: [{ type: "state_eq", field: "nope", value: 0 }] }, "unknown state field"],
      ["empty assertions", { assertions: [] }, "non-empty array"],
      ["oob crop", { crop: [1200, 700, 200, 200] }, "exceeds image bounds"],
    ];
    for (let i = 0; i < badManifestCases.length; i++) {
      const [label, extra, needle] = badManifestCases[i]!;
      const p = writeTmpManifest(`bad_${i}.json`, {
        version: 1,
        defaults: loaded.manifest.defaults,
        cases: [
          {
            id: "bad_case",
            mod: "laserio",
            reference_mode: "upstream_neoforge",
            mc_version: "1.21.1",
            camera: cam,
            max_mae_full: 0.002,
            max_mae_crop: 0.001,
            max_changed_pixel_pct: 0.5,
            ...(extra as Record<string, unknown>),
          },
        ],
      });
      expectThrow(() => loadManifest(p), needle, `manifest schema: ${label}`);
    }

    // golden_path resolution (with empty refDir, override in refDir, missing golden, non-golden)
    const emptyRefDir = join(workDir, "empty-ref");
    mkdirSync(emptyRefDir, { recursive: true });
    const sampleGoldenRel = "tests/e2e/snapshots/1.21.1/title.png";
    const sampleGoldenAbs = resolve(REPO_ROOT, sampleGoldenRel);
    const goldenMarrowExe = findMarrowExe(null);
    if (existsSync(sampleGoldenAbs)) {
      const goldenActDir = join(workDir, "golden-act");
      mkdirSync(goldenActDir, { recursive: true });
      copyFileSync(sampleGoldenAbs, join(goldenActDir, "golden_hit.png"));
      writePngFile(base, join(goldenActDir, "golden_override.png"));
      writePngFile(base, join(refDir, "golden_override.png"));
      const goldenCases = [
        mkCase("golden_hit", {
          reference_mode: "golden",
          golden_path: sampleGoldenRel,
          crop: [0, 0, 16, 16],
        }),
        mkCase("golden_missing", {
          reference_mode: "golden",
          golden_path: "tests/e2e/snapshots/1.21.1/does_not_exist.png",
        }),
        mkCase("upstream_ignores_golden", {
          reference_mode: "upstream_neoforge",
          golden_path: sampleGoldenRel,
        }),
      ];
      const overrideCase = mkCase("golden_override", {
        reference_mode: "golden",
        golden_path: sampleGoldenRel,
        crop: [0, 0, 16, 16],
      });
      if (goldenMarrowExe) {
        const goldenReport = compareCases({
          manifest: loaded.manifest,
          manifestPath: loaded.path,
          cases: goldenCases,
          refDir: emptyRefDir,
          marrowDir: goldenActDir,
          outDiffsDir: join(workDir, "diffs-golden"),
          strict: true,
          engine: "marrow",
          marrowExe: goldenMarrowExe,
        });
        const gById = new Map(goldenReport.results.map((r) => [r.id, r]));
        assert(gById.get("golden_hit")!.status === "PASS", "golden_path must be honored during --compare");
        assert(gById.get("golden_hit")!.ref_path === realpathSync(sampleGoldenAbs), "golden_hit ref_path mismatch");
        assert(gById.get("golden_missing")!.status === "MISSING_REF", "missing golden_path must be MISSING_REF");
        assert(gById.get("upstream_ignores_golden")!.status === "MISSING_REF", "upstream_neoforge must ignore golden_path");
        const overrideReport = compareCases({
          manifest: synthManifest,
          manifestPath: join(workDir, "manifest.json"),
          cases: [overrideCase],
          refDir,
          marrowDir: goldenActDir,
          outDiffsDir: join(workDir, "diffs-golden-ovr"),
          strict: true,
          engine: "marrow",
          marrowExe: goldenMarrowExe,
        });
        assert(overrideReport.results[0]!.status === "PASS", "explicit refDir file must override golden_path");
      } else {
        assert(findReferencePng(emptyRefDir, goldenCases[0]!) === realpathSync(sampleGoldenAbs), "golden_hit ref resolution mismatch");
        assert(findReferencePng(emptyRefDir, goldenCases[1]!) === null, "missing golden_path must resolve to null");
        assert(findReferencePng(emptyRefDir, goldenCases[2]!) === null, "upstream_neoforge must ignore golden_path");
        assert(findReferencePng(refDir, overrideCase) === resolve(refDir, "golden_override.png"), "explicit refDir must override golden_path");
        assert(resolveGoldenPng(overrideCase) === realpathSync(sampleGoldenAbs), "resolveGoldenPng mismatch");
      }
      checks += 5;
    }

    // Duplicate case ID rejection
    const dupPath = writeTmpManifest("dup.json", {
      version: 1,
      defaults: loaded.manifest.defaults,
      cases: [
        { ...mkCase("dup_id", {}), steps: [{ method: "POST", path: "/wait", body: { frames: 1 } }] },
        { ...mkCase("dup_id", {}), steps: [{ method: "POST", path: "/wait", body: { frames: 1 } }] },
      ],
    });
    expectThrow(() => loadManifest(dupPath), "Duplicate parity case id", "manifest schema: duplicate id");

    // Silent audio & muted options.txt enforcement for every capture session
    const forcedEnv = buildCaptureEnv({ ALSOFT_DRIVERS: "wave", ALSOFT_WAVE_OUT: "loud.wav" });
    assert(forcedEnv.ALSOFT_DRIVERS === "null", "buildCaptureEnv must force ALSOFT_DRIVERS=null");
    assert(forcedEnv.ALSOFT_WAVE_OUT === undefined, "buildCaptureEnv must strip ALSOFT_WAVE_OUT");
    const capDir = join(workDir, "cap-session");
    mkdirSync(capDir, { recursive: true });
    writeFileSync(
      join(capDir, "options.txt"),
      "soundCategory_master:1.0\nnarrator:2\ntutorialStep:movement\ncustomKey:keep\n",
      "utf8"
    );
    const staged = prepareCaptureSessionDir(capDir, loaded.manifest.defaults, {
      soundCategory_master: 0.9,
      narrator: 1,
      tutorialStep: "find_tree",
    });
    assert(staged.env.ALSOFT_DRIVERS === "null", "prepareCaptureSessionDir env must force ALSOFT_DRIVERS=null");
    const stagedTxt = readFileSync(staged.optionsPath, "utf8");
    assert(verifyMutedOptionsTxt(stagedTxt).length === 0, "staged options.txt must satisfy muted audio rules");
    assert(stagedTxt.includes("soundCategory_master:0.0"), "staged options.txt must contain soundCategory_master:0.0");
    assert(stagedTxt.includes("narrator:0"), "staged options.txt must contain narrator:0");
    assert(stagedTxt.includes("tutorialStep:none"), "staged options.txt must contain tutorialStep:none");
    assert(stagedTxt.includes("customKey:keep"), "staged options.txt must preserve unrelated keys");
    assert(verifyMutedOptionsTxt("soundCategory_master:0.5\nnarrator:0\ntutorialStep:none\n").length === 1, "verifyMutedOptionsTxt must reject non-zero master volume");
    checks += 9;

    // findMarrowExe MARROW_BIN, PATH, and ~/.local/bin discovery
    {
      const exeName = process.platform === "win32" ? "marrow.exe" : "marrow";
      const fakeEnvDir = join(workDir, "fake-env-bin");
      mkdirSync(fakeEnvDir, { recursive: true });
      const fakeEnvBin = join(fakeEnvDir, exeName);
      writeFileSync(fakeEnvBin, "", { mode: 0o755 });
      const savedBin = process.env.MARROW_BIN;
      const savedExe = process.env.MARROW_EXE;
      const savedPath = process.env.PATH;
      const savedHome = process.env.HOME;
      const savedProfile = process.env.USERPROFILE;
      try {
        process.env.MARROW_BIN = fakeEnvBin;
        delete process.env.MARROW_EXE;
        assert(findMarrowExe(null) === resolve(fakeEnvBin), "findMarrowExe must honor MARROW_BIN");
        checks++;
        if (!findRepoMarrowExe()) {
          const fakePathDir = join(workDir, "fake-path");
          const fakeHomeDir = join(workDir, "fake-home");
          const fakeLocalBin = join(fakeHomeDir, ".local", "bin");
          mkdirSync(fakePathDir, { recursive: true });
          mkdirSync(fakeLocalBin, { recursive: true });
          const fakePathBin = join(fakePathDir, exeName);
          const fakeHomeBin = join(fakeLocalBin, exeName);
          writeFileSync(fakePathBin, "", { mode: 0o755 });
          writeFileSync(fakeHomeBin, "", { mode: 0o755 });
          delete process.env.MARROW_BIN;
          delete process.env.MARROW_EXE;
          process.env.PATH = fakePathDir;
          process.env.HOME = fakeHomeDir;
          process.env.USERPROFILE = fakeHomeDir;
          assert(findMarrowExe(null) === resolve(fakePathBin), "findMarrowExe must find binary on PATH");
          process.env.PATH = "";
          assert(findMarrowExe(null) === resolve(fakeHomeBin), "findMarrowExe must find binary in ~/.local/bin");
          checks += 2;
        }
      } finally {
        if (savedBin === undefined) delete process.env.MARROW_BIN;
        else process.env.MARROW_BIN = savedBin;
        if (savedExe === undefined) delete process.env.MARROW_EXE;
        else process.env.MARROW_EXE = savedExe;
        if (savedPath === undefined) delete process.env.PATH;
        else process.env.PATH = savedPath;
        if (savedHome === undefined) delete process.env.HOME;
        else process.env.HOME = savedHome;
        if (savedProfile === undefined) delete process.env.USERPROFILE;
        else process.env.USERPROFILE = savedProfile;
      }
    }

    // When marrow CLI is present, verify direct --crop / --max-mae / --diff-out / --info / --json parity across all 10 synthetic cases.
    // On Bun-only CI jobs without a compiled marrow binary, verify missing-CLI error handling and report helpers cleanly.
    const marrowExe = findMarrowExe(null);
    if (marrowExe) {
      const idInfo = readPngInfoViaMarrow(marrowExe, join(refDir, "identical.png"));
      assert(idInfo.width === 64 && idInfo.height === 64, "diff-png --info identical dims mismatch");
      assert(idInfo.bitDepth === 8 && idInfo.colorType === 6 && idInfo.interlace === 0, "diff-png --info identical format mismatch");
      checks += 2;

      const cliReport = compareCases({
        manifest: synthManifest,
        manifestPath: join(workDir, "manifest.json"),
        cases: synthCases,
        refDir,
        marrowDir: actDir,
        outDiffsDir: join(workDir, "diffs-cli"),
        strict: true,
        engine: "marrow",
        marrowExe,
      });
      const cliById = new Map(cliReport.results.map((r) => [r.id, r]));

      const rId = cliById.get("identical")!;
      assert(rId.status === "PASS", "identical must PASS");
      assert(rId.full_mae === 0 && rId.crop_mae === 0 && rId.changed_pct === 0, "identical MAE must be 0");
      assert(rId.diff_path === null && rId.full_diff_path === null && rId.crop_diff_path === null, "identical must not emit diff PNG");
      assert(rId.engine === "marrow", "identical engine must be marrow");
      checks += 4;

      const rBelow = cliById.get("px1_below")!;
      assert(rBelow.status === "PASS", `px1_below must PASS, got ${rBelow.status}: ${rBelow.failure_reasons.join("; ")}`);
      assert(rBelow.crop_mae !== null && Math.abs(rBelow.crop_mae - expectedBelowMae) < 1e-12, "px1_below crop MAE mismatch");
      assert(rBelow.crop_passed === true && rBelow.full_passed === true, "px1_below full/crop flags mismatch");
      assert(rBelow.crop_max_channel_delta === 5, `px1_below max delta expected 5, got ${rBelow.crop_max_channel_delta}`);
      checks += 4;

      const rAbove = cliById.get("px1_above")!;
      assert(rAbove.status === "FAIL", "px1_above must FAIL (crop MAE > 0.001)");
      assert(rAbove.crop_mae !== null && Math.abs(rAbove.crop_mae - expectedAboveMae) < 1e-12, "px1_above crop MAE mismatch");
      assert(rAbove.crop_passed === false && rAbove.crop_max_channel_delta === 5, "px1_above crop flag/delta mismatch");
      assert(rAbove.crop_diff_path !== null && existsSync(rAbove.crop_diff_path), "px1_above must emit crop diff PNG");
      const aboveInfo = readPngInfoViaMarrow(marrowExe, rAbove.crop_diff_path!);
      assert(aboveInfo.width === 2 && aboveInfo.height === 2 && aboveInfo.colorType === 6, "px1_above diff dimensions must be 2x2 RGBA8");
      const idAlwaysDiffPath = join(workDir, "diffs-cli", "identical-always-2x2.png");
      const idAlways = diffViaMarrow(
        marrowExe,
        join(actDir, "identical.png"),
        join(refDir, "identical.png"),
        0.001,
        100,
        idAlwaysDiffPath,
        true,
        [16, 16, 2, 2]
      );
      assert(idAlways.diffPath !== null && existsSync(idAlways.diffPath), "alwaysDiff must emit 2x2 baseline diff PNG");
      const overlayDelta = diffViaMarrow(marrowExe, rAbove.crop_diff_path!, idAlways.diffPath!, 0, 0, null, false);
      assert(overlayDelta.changedPixels === 1 && overlayDelta.maxChannelDelta > 0, `expected 1 amplified crimson pixel in 2x2 diff, got ${overlayDelta.changedPixels}`);
      checks += 7;

      const rShift = cliById.get("gui_shift_5px")!;
      assert(rShift.status === "FAIL", "gui_shift_5px must FAIL");
      assert(rShift.crop_diff_path !== null && existsSync(rShift.crop_diff_path), "gui_shift_5px must emit crop diff PNG");
      const shiftCropInfo = readPngInfoViaMarrow(marrowExe, rShift.crop_diff_path!);
      assert(shiftCropInfo.width === 32 && shiftCropInfo.height === 32, "gui_shift_5px crop diff dimensions must be 32x32");
      assert(rShift.crop_changed_pct !== null && rShift.crop_changed_pct > 0, "gui_shift_5px must report changed crop pixels");
      assert(rShift.full_diff_path !== null && existsSync(rShift.full_diff_path), "gui_shift_5px must emit full diff PNG");
      const shiftFullInfo = readPngInfoViaMarrow(marrowExe, rShift.full_diff_path!);
      assert(shiftFullInfo.width === 64 && shiftFullInfo.height === 64, "gui_shift_5px full diff dimensions must be 64x64");
      checks += 6;

      const rOutBig = cliById.get("outside_big")!;
      assert(rOutBig.crop_mae === 0 && rOutBig.crop_changed_pct === 0, "outside-crop change must produce crop_mae=0");
      assert(rOutBig.crop_passed === true && rOutBig.crop_diff_path === null, "crop check must ignore outside-crop change");
      assert(rOutBig.full_passed === false && rOutBig.status === "FAIL", "large outside-crop change must still fail full-frame check");
      checks += 3;

      const rOutSmall = cliById.get("outside_small")!;
      assert(rOutSmall.crop_mae === 0 && rOutSmall.crop_passed === true && rOutSmall.status === "PASS", "small outside-crop change must PASS with crop_mae=0");
      checks++;

      const rDim = cliById.get("dim_mismatch")!;
      assert(rDim.status === "FAIL" && rDim.full_mae === 1, "dim_mismatch must FAIL with full_mae=1");
      assert(rDim.full_passed === false && rDim.crop_passed === false, "dim_mismatch flags mismatch");
      assert(rDim.failure_reasons.some((msg) => msg.includes("dimension mismatch")), "dim_mismatch must report reason");
      checks += 3;

      const rOob = cliById.get("crop_oob")!;
      assert(rOob.status === "FAIL" && rOob.crop_passed === false && rOob.full_passed === true, "crop_oob must FAIL cleanly on crop only");
      checks++;

      assert(cliById.get("missing_ref")!.status === "MISSING_REF", "missing_ref status mismatch");
      assert(cliById.get("missing_actual")!.status === "MISSING_ACTUAL", "missing_actual status mismatch");
      assert(
        cliReport.summary.pass === 3 &&
          cliReport.summary.fail === 5 &&
          cliReport.summary.missing_ref === 1 &&
          cliReport.summary.missing_actual === 1,
        "summary counts mismatch"
      );
      assert(computeCompareExitCode(cliReport) === 1, "exit code must be 1 when any FAIL exists");
      checks += 4;

      const passOnly = compareCases({
        manifest: synthManifest,
        manifestPath: join(workDir, "manifest.json"),
        cases: [mkCase("identical", {})],
        refDir,
        marrowDir: actDir,
        outDiffsDir: join(workDir, "diffs-cli"),
        strict: true,
        engine: "marrow",
        marrowExe,
      });
      assert(computeCompareExitCode(passOnly) === 0, "all-PASS must exit 0");

      const missStrict = compareCases({
        manifest: synthManifest,
        manifestPath: join(workDir, "manifest.json"),
        cases: [mkCase("missing_ref", {})],
        refDir,
        marrowDir: actDir,
        outDiffsDir: join(workDir, "diffs-cli"),
        strict: true,
        engine: "marrow",
        marrowExe,
      });
      assert(computeCompareExitCode(missStrict) === 2, "MISSING under --strict must exit 2");
      assert(computeCompareExitCode({ ...missStrict, strict: false }) === 1, "MISSING without --strict must exit non-zero (1)");
      checks += 3;

      const md = formatMarkdownReport(cliReport);
      assert(md.includes("`identical`") && md.includes("`gui_shift_5px`") && md.includes("MISSING_REF"), "markdown report missing rows");
      assert(!md.includes("\u2014"), "markdown report must not contain em dashes");
      checks += 2;
      testedMarrowCli = true;
    } else {
      expectThrow(() => resolveDiffEngine("auto"), "marrow CLI binary was not found", "missing marrow CLI error");
      const synthReport: ParityReport = {
        version: 1,
        generated_at: new Date().toISOString(),
        manifest: join(workDir, "manifest.json"),
        ref_dir: refDir,
        marrow_dir: actDir,
        diff_dir: diffDir,
        engine: "marrow",
        strict: true,
        summary: { total: 1, pass: 0, fail: 0, missing_ref: 1, missing_actual: 0, ok: false },
        results: [],
      };
      assert(computeCompareExitCode(synthReport) === 2, "strict missing must exit 2");
      assert(computeCompareExitCode({ ...synthReport, strict: false }) === 1, "non-strict missing must exit 1");
      assert(!formatMarkdownReport(synthReport).includes("\u2014"), "markdown report must not contain em dashes");
      checks += 3;
    }

    return { ok: true, checks, manifestCases: loaded.manifest.cases.length, testedMarrowCli };
  } finally {
    rmSync(workDir, { recursive: true, force: true });
  }
}

const USAGE = [
  "usage:",
  "  bun tests/e2e/mod_parity.ts --list [--mod <name>] [--case <id>] [--all] [--ref-dir <dir>] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --compare <ref-dir> <marrow-dir> [--out-report <json>] [--out-md <md>] [--out-diffs <dir>] [--strict] [--mod <name>] [--case <id>] [--all] [--engine auto|marrow] [--marrow-exe <path>] [--always-diff] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --check-missing <ref-dir> [--mod <name>] [--case <id>] [--all] [--strict] [--cases <file>] [--json]",
  "  bun tests/e2e/mod_parity.ts --prepare-capture <game-dir> [--cases <file>] [--json]",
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

  let mode: "list" | "compare" | "check-missing" | "prepare-capture" | "self-test" | null = null;
  const setMode = (next: NonNullable<typeof mode>) => {
    if (mode !== null) {
      cliError(asJson, `conflicting modes: --${mode} and --${next}`);
    }
    mode = next;
  };

  let compareRefDir: string | null = null;
  let compareMarrowDir: string | null = null;
  let checkMissingDir: string | null = null;
  let prepareCaptureDir: string | null = null;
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
      cliError(asJson, "--crop-only was retired with tests/e2e/snapshot.ts; pass --crop x,y,w,h directly to marrow diff-png");
    } else if (a === "--check-missing") {
      setMode("check-missing");
      checkMissingDir = takeValue(args, ++i, "--check-missing <ref-dir>", asJson);
    } else if (a === "--prepare-capture") {
      setMode("prepare-capture");
      prepareCaptureDir = takeValue(args, ++i, "--prepare-capture <game-dir>", asJson);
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
      if (val === "ts") {
        cliError(asJson, "--engine ts was retired with tests/e2e/snapshot.ts; use --engine auto or marrow");
      }
      if (val !== "auto" && val !== "marrow") {
        cliError(asJson, `invalid --engine '${val}': expected auto or marrow`);
      }
      engine = val;
    } else if (a === "--marrow-exe" || a === "--marrow-bin") {
      marrowExe = takeValue(args, ++i, a, asJson);
    } else if (a === "--json") {
      continue;
    } else {
      cliError(asJson, `unknown argument: ${a}`);
    }
  }

  if (mode === null) {
    cliError(asJson, "one of --list, --compare, --check-missing, --prepare-capture, or --self-test is required");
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

    const loaded = loadManifest(casesPath);
    if (mode === "prepare-capture") {
      const staged = prepareCaptureSessionDir(prepareCaptureDir!, loaded.manifest.defaults);
      if (asJson) {
        console.log(
          JSON.stringify(
            {
              ok: true,
              game_dir: staged.gameDir,
              options_path: staged.optionsPath,
              env: { ALSOFT_DRIVERS: staged.env.ALSOFT_DRIVERS },
            },
            null,
            2
          )
        );
      } else {
        console.log(
          `[mod_parity] prepared silent capture session in ${staged.gameDir} (ALSOFT_DRIVERS=null, options=${staged.optionsPath})`
        );
      }
      process.exit(0);
    }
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
              ...(loaded.manifest.preamble !== undefined ? { preamble: loaded.manifest.preamble } : {}),
              count: chosen.length,
              cases: chosen.map((c) => ({
                ...c,
                status:
                  refDir !== null
                    ? findReferencePng(refDir, c)
                      ? "PRESENT"
                      : "MISSING_REF"
                    : c.reference_mode === "golden"
                      ? resolveGoldenPng(c)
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
        if (findReferencePng(refDir, c) !== null) {
          present++;
        } else {
          missing.push({
            id: c.id,
            mod: c.mod,
            mc_version: c.mc_version,
            reference_mode: c.reference_mode,
            expected: c.reference_mode === "golden" && c.golden_path ? c.golden_path : `${c.id}.png`,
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
