import {
  copyFileSync,
  existsSync,
  mkdirSync,
  readdirSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { createConnection } from "node:net";
import { tmpdir } from "node:os";
import { basename, dirname, isAbsolute, join, resolve } from "node:path";
import { inflateRawSync } from "node:zlib";
import {
  buildAudioEnv,
  buildJvmArgs,
  buildLaunchPlan,
  buildOptionsTxt,
  findJava25,
  findMarrowDll,
  isAgentCoreEnabled,
  resolveAgentJar,
  type DriverOptions,
} from "./mc_driver.ts";

// Reproducible marrowmc.com image and VP9 WebM video capture pipeline.
// Reads declarative specs from tests/e2e/site_media_plan.json so editing a single
// entry (camera pose, pack, duration, segments, codec CRF, crop) and running
// `--only <id>` or `--all` deterministically rebuilds that exact asset.

const REPO_ROOT = resolve(import.meta.dir, "..", "..");
const DEFAULT_PLAN_PATH = join(REPO_ROOT, "tests", "e2e", "site_media_plan.json");
const DEFAULT_STAGING_BIN = join(REPO_ROOT, ".marrow", "site-media-bin");
const CROP_RE = /^\d+:\d+:\d+:\d+$/;
const EM_DASH = "\u2014";
const MAX_ACT_TEXT_BYTES = 4096;

export type SessionName = "ember" | "laserio";

export interface CameraPose {
  eye: [number, number, number];
  target: [number, number, number];
}

export interface PrimeTransition {
  from_pack: number;
  to_pack: number;
  mode: number;
  prime_ms: number;
  ms: number;
}

export type PlanAction =
  | { type: "cfg"; key: string; value: string }
  | { type: "act"; body: Record<string, unknown> }
  | { type: "cmd"; text: string }
  | { type: "wait"; ms: number; frames?: number }
  | { type: "drawer"; open: boolean }
  | { type: "vitals"; visible: boolean }
  | { type: "expand_vitals"; expanded: boolean }
  | { type: "pack"; index: number; instant?: boolean }
  | { type: "time"; ticks: number }
  | { type: "click_if_contains"; needle: string; ids: string[]; wait_ms?: number; wait_frames?: number }
  | { type: "wait_until_match"; pattern: string; step_frames?: number; max_attempts?: number };

export interface VideoCue {
  at_frame: number;
  label: string;
  parallel?: boolean;
  actions: PlanAction[];
}

export interface VideoSegment {
  id: string;
  session: SessionName;
  stage: string;
  time: number;
  pack: number;
  camera: CameraPose;
  frames: number;
  prime_transition?: PrimeTransition;
  setup?: PlanAction[];
  cues?: VideoCue[];
  teardown?: PlanAction[];
}

export interface StillItem {
  id: string;
  kind: "still";
  doc_only?: boolean;
  session: SessionName;
  out: string;
  stage: string;
  time: number;
  pack: number;
  camera: CameraPose;
  crop?: string | null;
  webp_quality?: number;
  webp_compression_level?: number;
  max_bytes?: number;
  setup?: PlanAction[];
  teardown?: PlanAction[];
}

export interface VideoItem {
  id: string;
  kind: "video";
  doc_only?: boolean;
  out: string;
  poster: string;
  poster_frame: number;
  fps?: number;
  crf?: number;
  fallback_crf?: number;
  crf_max_bytes?: number;
  max_bytes?: number;
  crop?: string | null;
  strip_frames?: number[];
  segments: VideoSegment[];
}

export type PlanItem = StillItem | VideoItem;

export interface StageSpec {
  floor_block: string;
  wait_ms: number;
  wait_frames: number;
  commands: string[];
}

export interface DocsCopySpec {
  source_id: string;
  from: string;
  to: string;
}

export interface CodecConfig {
  video: string;
  crf: number;
  hero_crf: number;
  hero_crf_max_bytes: number;
  deadline: string;
  pix_fmt: string;
  gop: number;
  row_mt: number;
  audio: boolean;
  webp_quality: number;
  webp_compression_level: number;
}

export interface SiteMediaPlan {
  version: number;
  seed: string;
  mc_version: "26.1.2" | "1.21.1";
  width: number;
  height: number;
  gui_scale: number;
  render_distance: number;
  max_fps: number;
  fps: number;
  pace: "fixed_step";
  default_out_dir: string;
  max_webm_bytes: number;
  max_webp_bytes: number;
  codec: CodecConfig;
  sessions: Record<SessionName, { clot: string; courtyard: string }>;
  stages: Record<string, StageSpec>;
  items: PlanItem[];
  docs_copies: DocsCopySpec[];
}

export interface CliArgs {
  planPath: string;
  binDir: string | null;
  outDir: string | null;
  workDir: string | null;
  stripsDir: string | null;
  reportPath: string | null;
  only: string[] | null;
  all: boolean;
  list: boolean;
  verifyPlan: boolean;
  dryRun: boolean;
  skipDocs: boolean;
  keepRaw: boolean;
  rebuildClots: boolean;
  agentCore: boolean | undefined;
  mvmapPath: string | null;
  mcptPath: string | null;
  recordAudio: string | boolean | null;
  selfTest: boolean;
  help: boolean;
}

export function parseArgs(argv: string[]): CliArgs {
  const out: CliArgs = {
    planPath: DEFAULT_PLAN_PATH,
    binDir: null,
    outDir: null,
    workDir: null,
    stripsDir: null,
    reportPath: null,
    only: null,
    all: false,
    list: false,
    verifyPlan: false,
    dryRun: false,
    skipDocs: false,
    keepRaw: false,
    rebuildClots: false,
    agentCore: undefined,
    mvmapPath: null,
    mcptPath: null,
    recordAudio: null,
    selfTest: false,
    help: false,
  };
  const take = (flag: string, i: number): { val: string; next: number } => {
    const v = argv[i + 1];
    if (!v || v.startsWith("--")) throw new Error(`Missing value after ${flag}`);
    return { val: v, next: i + 1 };
  };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i]!;
    if (a === "--plan") {
      const r = take(a, i); out.planPath = resolve(r.val); i = r.next;
    } else if (a.startsWith("--plan=")) {
      out.planPath = resolve(a.slice("--plan=".length));
    } else if (a === "--bin-dir") {
      const r = take(a, i); out.binDir = resolve(r.val); i = r.next;
    } else if (a.startsWith("--bin-dir=")) {
      out.binDir = resolve(a.slice("--bin-dir=".length));
    } else if (a === "--out-dir") {
      const r = take(a, i); out.outDir = resolve(r.val); i = r.next;
    } else if (a.startsWith("--out-dir=")) {
      out.outDir = resolve(a.slice("--out-dir=".length));
    } else if (a === "--work-dir") {
      const r = take(a, i); out.workDir = resolve(r.val); i = r.next;
    } else if (a.startsWith("--work-dir=")) {
      out.workDir = resolve(a.slice("--work-dir=".length));
    } else if (a === "--strips-dir") {
      const r = take(a, i); out.stripsDir = resolve(r.val); i = r.next;
    } else if (a.startsWith("--strips-dir=")) {
      out.stripsDir = resolve(a.slice("--strips-dir=".length));
    } else if (a === "--report") {
      const r = take(a, i); out.reportPath = resolve(r.val); i = r.next;
    } else if (a.startsWith("--report=")) {
      out.reportPath = resolve(a.slice("--report=".length));
    } else if (a === "--only") {
      const r = take(a, i);
      out.only = r.val.split(",").map((s) => s.trim()).filter(Boolean);
      i = r.next;
    } else if (a.startsWith("--only=")) {
      out.only = a.slice("--only=".length).split(",").map((s) => s.trim()).filter(Boolean);
    } else if (a === "--all") {
      out.all = true;
    } else if (a === "--list") {
      out.list = true;
    } else if (a === "--verify-plan") {
      out.verifyPlan = true;
    } else if (a === "--dry-run") {
      out.dryRun = true;
    } else if (a === "--skip-docs") {
      out.skipDocs = true;
    } else if (a === "--keep-raw") {
      out.keepRaw = true;
    } else if (a === "--rebuild-clots") {
      out.rebuildClots = true;
    } else if (a === "--agent-core") {
      out.agentCore = true;
    } else if (a === "--no-agent-core") {
      out.agentCore = false;
    } else if (a === "--mvmap") {
      const r = take(a, i); out.mvmapPath = resolve(r.val); i = r.next;
    } else if (a.startsWith("--mvmap=")) {
      out.mvmapPath = resolve(a.slice("--mvmap=".length));
    } else if (a === "--mcpt") {
      const r = take(a, i); out.mcptPath = resolve(r.val); i = r.next;
    } else if (a.startsWith("--mcpt=")) {
      out.mcptPath = resolve(a.slice("--mcpt=".length));
    } else if (a === "--record-audio") {
      const next = argv[i + 1];
      if (next && !next.startsWith("--")) {
        out.recordAudio = resolve(next);
        i++;
      } else {
        out.recordAudio = true;
      }
    } else if (a.startsWith("--record-audio=")) {
      const wav = a.slice("--record-audio=".length).trim();
      if (!wav) throw new Error("Missing path after --record-audio=");
      out.recordAudio = resolve(wav);
    } else if (a === "--self-test") {
      out.selfTest = true;
    } else if (a === "-h" || a === "--help") {
      out.help = true;
    } else {
      throw new Error(`Unknown argument: ${a}`);
    }
  }
  return out;
}

function printHelp() {
  console.log([
    "Usage: bun tests/e2e/capture_site.ts [options]",
    "",
    "Options:",
    "  --all                 Capture and encode every item in the plan",
    "  --only <id1,id2,...>  Capture and encode only the listed item IDs",
    "  --list                List all item IDs, kinds, outputs, and docs copies",
    "  --verify-plan         Validate site_media_plan.json (commands, safe relative paths) and exit",
    "  --dry-run             Validate plan and print the execution schedule without launching Minecraft",
    "  --bin-dir <dir>       Directory holding marrow.dll, marrow-agent.jar, and .clot bundles",
    "  --agent-core          Launch unified host/build/marrow-agent-core.jar (or MARROW_AGENT_CORE=1)",
    "  --mvmap <path>        Optional MVMAP mapping table passed as -Dmarrow.mvmap=<path>",
    "  --mcpt <path>         Optional MCPT patch table passed as -Dmarrow.mcpt=<path>",
    "  --record-audio [wav]  Capture silent WAV via ALSOFT_DRIVERS=wave (default: ALSOFT_DRIVERS=null)",
    "  --rebuild-clots       Rebuild ember_full.clot (and laserio_mcnt.clot if assets present) before running",
    "  --out-dir <dir>       Output directory (default: site/public/media)",
    "  --plan <path>         Path to site_media_plan.json",
    "  --work-dir <dir>      Scratch directory for temp --gameDir and .mvid/.mkv files",
    "  --strips-dir <dir>    Optional directory for contact-sheet PNG strips of captured videos",
    "  --report <path>       Optional JSON summary report path",
    "  --skip-docs           Skip doc_only stills and docs/ copy outputs",
    "  --keep-raw            Preserve temp --gameDir, raw .mvid, lossless .mkv, and .png files",
    "  --self-test           Run offline schema, HTTP/1.1, MVID, and ffmpeg self-tests and exit",
    "  -h, --help            Show this help message",
  ].join("\n"));
}

function runCmd(argv: string[], opts?: { cwd?: string; env?: Record<string, string | undefined> }) {
  const r = Bun.spawnSync(argv, { stdout: "pipe", stderr: "pipe", cwd: opts?.cwd, env: opts?.env });
  return {
    exitCode: r.exitCode ?? -1,
    stdout: new TextDecoder().decode(r.stdout),
    stderr: new TextDecoder().decode(r.stderr),
  };
}

function findMarrowExe(): string {
  const home = process.env.USERPROFILE ?? process.env.HOME ?? "";
  const exeName = process.platform === "win32" ? "marrow.exe" : "marrow";
  const localBin = home ? join(home, ".local", "bin", exeName) : "";
  if (localBin && existsSync(localBin)) return localBin;
  const repoCli = join(REPO_ROOT, "cli", "build", exeName);
  if (existsSync(repoCli)) return repoCli;
  return exeName;
}

function defaultPrismDir(): string {
  if (process.platform === "win32") {
    return join(process.env.APPDATA ?? join(process.env.USERPROFILE ?? "", "AppData", "Roaming"), "PrismLauncher");
  }
  if (process.platform === "darwin") {
    return join(process.env.HOME ?? "", "Library", "Application Support", "PrismLauncher");
  }
  return join(process.env.XDG_DATA_HOME ?? join(process.env.HOME ?? "", ".local", "share"), "PrismLauncher");
}

function isVec3(v: unknown): v is [number, number, number] {
  return Array.isArray(v) && v.length === 3 && v.every((n) => typeof n === "number" && Number.isFinite(n));
}

export function validateCrop(crop: string | null | undefined, label: string): { w: number; h: number } | null {
  if (crop === null || crop === undefined) return null;
  if (typeof crop !== "string" || !CROP_RE.test(crop)) {
    throw new Error(`${label}: invalid crop '${String(crop)}' (expected W:H:X:Y)`);
  }
  const [w, h] = crop.split(":").map((n) => Number.parseInt(n, 10));
  if (!w || !h || w <= 0 || h <= 0) {
    throw new Error(`${label}: crop width and height must be positive`);
  }
  return { w, h };
}

/**
 * Mirrors `has_cmd_forbidden_bytes` and `is_safe_exec_cmd` in
 * `packages/runtime/bridge.blood:333-362`.
 * Returns an error reason if `text` would be rejected over `CMD_EXEC`, or `null` when safe.
 */
export function findForbiddenCmdReason(text: string): string | null {
  const bytes = Buffer.from(text, "utf8");
  if (bytes.length === 0) return "empty command";
  if (bytes.length > MAX_ACT_TEXT_BYTES) {
    return `command exceeds ${MAX_ACT_TEXT_BYTES} bytes (${bytes.length} B)`;
  }
  const isSummon = text.trimStart().startsWith("/summon");
  for (let i = 0; i < bytes.length; i++) {
    const c = bytes[i]!;
    if (c === 0x22 || c === 0x27) {
      const ch = c === 0x22 ? 'double quote (")' : "single quote (')";
      return isSummon
        ? `quoted /summon contains forbidden ${ch} (use quote-free Tags:[...] + /item replace)`
        : `contains forbidden ${ch}`;
    }
    if (c < 0x20 || c === 0x7f) {
      return `contains forbidden ASCII control byte 0x${c.toString(16).padStart(2, "0")}`;
    }
    if (c === 0x3b) return "contains forbidden semicolon (;)";
    if (c === 0x5c) return "contains forbidden backslash (\\)";
    if (c === 0xc2 && i + 1 < bytes.length) {
      const next = bytes[i + 1]!;
      if (next >= 0x80 && next <= 0x9f) {
        return `contains forbidden C1 control byte U+00${next.toString(16).toUpperCase()}`;
      }
    }
    if (c === 0x2e && i + 1 < bytes.length && bytes[i + 1] === 0x2e) {
      return "contains forbidden '..' sequence";
    }
  }
  return null;
}

/**
 * Validates that `relPath` is a safe forward-slash relative path with no drive prefix,
 * leading slash or tilde, backslash, control byte, empty segment, `.`, or `..`.
 */
export function validateSafeRelativePath(relPath: unknown, label: string): string | null {
  if (typeof relPath !== "string" || relPath.length === 0) {
    return `${label}: missing or empty relative path`;
  }
  if (relPath.trim() !== relPath) {
    return `${label}: path '${relPath}' has leading or trailing whitespace`;
  }
  for (let i = 0; i < relPath.length; i++) {
    const c = relPath.charCodeAt(i);
    if (c < 0x20 || c === 0x7f) {
      return `${label}: path contains control character`;
    }
  }
  if (relPath.includes("\\")) {
    return `${label}: path '${relPath}' must use forward slashes (no backslashes)`;
  }
  if (relPath.startsWith("/") || relPath.startsWith("~") || /^[A-Za-z]:/.test(relPath) || isAbsolute(relPath)) {
    return `${label}: path '${relPath}' must be relative`;
  }
  for (const seg of relPath.split("/")) {
    if (seg === "" || seg === "." || seg === "..") {
      return `${label}: path '${relPath}' contains unsafe segment '${seg}'`;
    }
  }
  return null;
}

export interface PlanCommandRef {
  where: string;
  text: string;
}

export function collectPlanCommands(plan: SiteMediaPlan): PlanCommandRef[] {
  const out: PlanCommandRef[] = [];
  for (const [name, spec] of Object.entries(plan.stages ?? {})) {
    for (let i = 0; i < (spec.commands?.length ?? 0); i++) {
      out.push({ where: `stages.${name}.commands[${i}]`, text: spec.commands[i]! });
    }
  }
  const collectActions = (acts: PlanAction[] | undefined, prefix: string) => {
    for (let i = 0; i < (acts?.length ?? 0); i++) {
      const a = acts![i]!;
      if (a.type === "cmd") {
        out.push({ where: `${prefix}[${i}]`, text: a.text });
      } else if (a.type === "act" && a.body && a.body.type === "cmd" && typeof a.body.text === "string") {
        out.push({ where: `${prefix}[${i}].body.text`, text: a.body.text });
      }
    }
  };
  for (const item of plan.items ?? []) {
    if (item.kind === "still") {
      collectActions(item.setup, `${item.id}.setup`);
      collectActions(item.teardown, `${item.id}.teardown`);
    } else if (item.kind === "video") {
      for (const seg of item.segments ?? []) {
        collectActions(seg.setup, `${item.id}.${seg.id}.setup`);
        collectActions(seg.teardown, `${item.id}.${seg.id}.teardown`);
        for (const cue of seg.cues ?? []) {
          collectActions(cue.actions, `${item.id}.${seg.id}.cue(${cue.label})`);
        }
      }
    }
  }
  return out;
}

export function validatePlan(plan: SiteMediaPlan): string[] {
  const errors: string[] = [];
  const checkRel = (val: unknown, label: string) => {
    const err = validateSafeRelativePath(val, label);
    if (err) errors.push(err);
  };
  if (plan.version !== 1) errors.push(`Unsupported plan version: ${plan.version}`);
  if (!plan.seed || typeof plan.seed !== "string") errors.push("Missing seed");
  if (plan.mc_version !== "26.1.2" && plan.mc_version !== "1.21.1") {
    errors.push(`Unsupported mc_version: ${String(plan.mc_version)}`);
  }
  if (plan.width <= 0 || plan.height <= 0) errors.push("Invalid dimensions");
  if (plan.fps <= 0) errors.push("Invalid fps");
  if (plan.pace !== "fixed_step") errors.push(`Expected pace 'fixed_step', got '${plan.pace}'`);
  checkRel(plan.default_out_dir, "default_out_dir");
  if (!plan.sessions?.ember || !plan.sessions?.laserio) {
    errors.push("Missing ember/laserio session entries");
  } else {
    checkRel(plan.sessions.ember.clot, "sessions.ember.clot");
    checkRel(plan.sessions.laserio.clot, "sessions.laserio.clot");
  }
  if (plan.codec.video !== "libvpx-vp9") errors.push(`Expected libvpx-vp9 codec, got '${plan.codec.video}'`);
  if (plan.codec.crf < 0 || plan.codec.crf > 63) errors.push(`Invalid default CRF: ${plan.codec.crf}`);

  for (const [name, spec] of Object.entries(plan.stages ?? {})) {
    const fbErr = findForbiddenCmdReason(`/fill -9 -61 -9 9 -61 9 ${spec.floor_block} replace`);
    if (fbErr) errors.push(`stages.${name}.floor_block: ${fbErr}`);
    if (!Array.isArray(spec.commands)) errors.push(`stages.${name}: missing commands array`);
  }
  for (const ref of collectPlanCommands(plan)) {
    const reason = findForbiddenCmdReason(ref.text);
    if (reason) errors.push(`${ref.where}: ${reason}`);
  }

  const ids = new Set<string>();
  const outs = new Set<string>();
  for (const item of plan.items) {
    if (!item.id) { errors.push("Item missing id"); continue; }
    if (ids.has(item.id)) errors.push(`Duplicate item id: ${item.id}`);
    ids.add(item.id);
    if (!item.out) errors.push(`${item.id}: missing out`);
    else checkRel(item.out, `${item.id}.out`);
    if (outs.has(item.out)) errors.push(`Duplicate output path: ${item.out}`);
    outs.add(item.out);
    try { validateCrop(item.crop, item.id); } catch (e) { errors.push(String(e)); }

    if (item.kind === "still") {
      if (!plan.sessions[item.session]) errors.push(`${item.id}: unknown session '${item.session}'`);
      if (!plan.stages[item.stage]) errors.push(`${item.id}: unknown stage '${item.stage}'`);
      if (!isVec3(item.camera?.eye) || !isVec3(item.camera?.target)) {
        errors.push(`${item.id}: invalid camera pose`);
      }
      if (!Number.isInteger(item.pack) || item.pack < 0) errors.push(`${item.id}: invalid pack`);
    } else if (item.kind === "video") {
      if (!item.poster) errors.push(`${item.id}: missing poster`);
      else checkRel(item.poster, `${item.id}.poster`);
      if (outs.has(item.poster)) errors.push(`Duplicate output path: ${item.poster}`);
      outs.add(item.poster);
      if (!Array.isArray(item.segments) || item.segments.length === 0) {
        errors.push(`${item.id}: video requires at least one segment`);
        continue;
      }
      const crf = item.crf ?? plan.codec.crf;
      if (crf < 0 || crf > 63) errors.push(`${item.id}: invalid crf ${crf}`);
      if (item.fallback_crf !== undefined && (item.fallback_crf < 0 || item.fallback_crf > 63)) {
        errors.push(`${item.id}: invalid fallback_crf ${item.fallback_crf}`);
      }
      const segIds = new Set<string>();
      let totalFrames = 0;
      for (const seg of item.segments) {
        if (!seg.id || segIds.has(seg.id)) errors.push(`${item.id}: invalid or duplicate segment id '${seg.id}'`);
        segIds.add(seg.id);
        if (!plan.sessions[seg.session]) errors.push(`${item.id}.${seg.id}: unknown session '${seg.session}'`);
        if (!plan.stages[seg.stage]) errors.push(`${item.id}.${seg.id}: unknown stage '${seg.stage}'`);
        if (!isVec3(seg.camera?.eye) || !isVec3(seg.camera?.target)) {
          errors.push(`${item.id}.${seg.id}: invalid camera pose`);
        }
        if (!Number.isInteger(seg.frames) || seg.frames <= 0) {
          errors.push(`${item.id}.${seg.id}: invalid frames ${seg.frames}`);
        }
        for (const cue of seg.cues ?? []) {
          if (!Number.isInteger(cue.at_frame) || cue.at_frame < 0 || cue.at_frame >= seg.frames) {
            errors.push(`${item.id}.${seg.id}: cue '${cue.label}' at_frame ${cue.at_frame} out of range 0..${seg.frames - 1}`);
          }
        }
        totalFrames += seg.frames;
      }
      if (!Number.isInteger(item.poster_frame) || item.poster_frame < 0 || item.poster_frame >= totalFrames) {
        errors.push(`${item.id}: poster_frame ${item.poster_frame} out of range 0..${totalFrames - 1}`);
      }
    } else {
      errors.push(`Unknown item kind on ${(item as { id?: string }).id}`);
    }
  }

  for (const dc of plan.docs_copies) {
    checkRel(dc.from, `docs_copy '${dc.to}'.from`);
    checkRel(dc.to, `docs_copy '${dc.to}'.to`);
    if (!ids.has(dc.source_id)) errors.push(`docs_copy '${dc.to}': unknown source_id '${dc.source_id}'`);
    if (!outs.has(dc.from)) errors.push(`docs_copy '${dc.to}': unknown source output '${dc.from}'`);
    if (outs.has(dc.to)) errors.push(`Duplicate output path: ${dc.to}`);
    outs.add(dc.to);
  }
  return errors;
}

export function loadPlan(planPath: string): SiteMediaPlan {
  const raw = readFileSync(planPath, "utf8");
  if (raw.includes(EM_DASH)) {
    throw new Error(`Plan contains forbidden em dash (U+2014): ${planPath}`);
  }
  const plan = JSON.parse(raw) as SiteMediaPlan;
  const errs = validatePlan(plan);
  if (errs.length > 0) {
    throw new Error(`Invalid plan ${planPath}:\n  - ${errs.join("\n  - ")}`);
  }
  return plan;
}

export function filterPlanItems(plan: SiteMediaPlan, only: string[] | null, skipDocs: boolean): PlanItem[] {
  let items = plan.items;
  if (only !== null) {
    const byId = new Map(plan.items.map((it) => [it.id, it]));
    const unknown = only.filter((id) => !byId.has(id));
    if (unknown.length > 0) {
      throw new Error(`Unknown item ID(s): ${unknown.join(", ")}. Run --list to view valid IDs.`);
    }
    const want = new Set(only);
    items = items.filter((it) => want.has(it.id));
  }
  if (skipDocs) {
    items = items.filter((it) => !it.doc_only);
  }
  return items;
}

export function resolveOutDir(plan: SiteMediaPlan, explicit: string | null): string {
  if (explicit) return resolve(explicit);
  return isAbsolute(plan.default_out_dir) ? plan.default_out_dir : join(REPO_ROOT, plan.default_out_dir);
}

export function aim(ex: number, ey: number, ez: number, tx: number, ty: number, tz: number) {
  const dx = tx - ex;
  const dy = ty - ey;
  const dz = tz - ez;
  return {
    yaw: (Math.atan2(-dx, dz) * 180) / Math.PI,
    pitch: (-Math.atan2(dy, Math.hypot(dx, dz)) * 180) / Math.PI,
  };
}

export function decodeChunked(raw: Uint8Array): Uint8Array {
  const parts: Uint8Array[] = [];
  let pos = 0;
  let total = 0;
  while (pos < raw.length) {
    let le = -1;
    for (let i = pos; i + 1 < raw.length; i++) {
      if (raw[i] === 13 && raw[i + 1] === 10) { le = i; break; }
    }
    if (le < 0) break;
    const sz = Number.parseInt(Buffer.from(raw.subarray(pos, le)).toString("ascii").split(";")[0]!.trim(), 16);
    if (!Number.isFinite(sz) || sz <= 0) break;
    const s = le + 2;
    const e = Math.min(raw.length, s + sz);
    parts.push(raw.subarray(s, e));
    total += e - s;
    pos = e + 2;
  }
  const out = new Uint8Array(total);
  let off = 0;
  for (const p of parts) { out.set(p, off); off += p.length; }
  return out;
}

export function buildHttpRequest(
  port: number,
  token: string,
  method: "GET" | "POST",
  path: string,
  bodyObj?: unknown,
): { head: Buffer; payload: Buffer } {
  const payload = bodyObj !== undefined ? Buffer.from(JSON.stringify(bodyObj), "utf8") : Buffer.alloc(0);
  const headers = [
    `${method} ${path} HTTP/1.1`,
    `Host: 127.0.0.1:${port}`,
    `Authorization: Bearer ${token}`,
    "Connection: close",
  ];
  if (bodyObj !== undefined) {
    headers.push("Content-Type: application/json", `Content-Length: ${payload.length}`);
  }
  headers.push("", "");
  return { head: Buffer.from(headers.join("\r\n"), "latin1"), payload };
}

// Strict HTTP/1.1 client over raw TCP with explicit CRLF and exact UTF-8 Content-Length.
function http(
  port: number,
  token: string,
  method: "GET" | "POST",
  path: string,
  bodyObj?: unknown,
  timeoutMs = 25_000,
) {
  const { head, payload } = buildHttpRequest(port, token, method, path, bodyObj);
  return new Promise<{ status: number; body: Uint8Array; text: string }>((res, rej) => {
    const sock = createConnection({ host: "127.0.0.1", port });
    const chunks: Buffer[] = [];
    let done = false;
    const t = setTimeout(() => {
      if (!done) {
        done = true;
        sock.destroy();
        rej(new Error(`timeout ${method} ${path}`));
      }
    }, timeoutMs);
    sock.on("error", (e) => {
      if (!done) { done = true; clearTimeout(t); rej(e); }
    });
    sock.on("data", (d) => chunks.push(Buffer.isBuffer(d) ? d : Buffer.from(d)));
    sock.on("connect", () => {
      sock.write(head);
      if (payload.length > 0) sock.write(payload);
    });
    sock.on("end", () => {
      if (done) return;
      done = true;
      clearTimeout(t);
      const all = Buffer.concat(chunks);
      const sep = all.indexOf("\r\n\r\n");
      if (sep < 0) { rej(new Error(`malformed http ${method} ${path}`)); return; }
      const respHead = all.subarray(0, sep).toString("latin1").split("\r\n");
      const status = Number.parseInt((respHead[0] ?? "").split(" ")[1] ?? "0", 10);
      let chunked = false;
      let isPng = false;
      for (let i = 1; i < respHead.length; i++) {
        const l = respHead[i]!.toLowerCase();
        if (l.startsWith("transfer-encoding:") && l.includes("chunked")) chunked = true;
        if (l.startsWith("content-type:") && l.includes("png")) isPng = true;
      }
      let rb = new Uint8Array(all.subarray(sep + 4));
      if (chunked) rb = decodeChunked(rb);
      res({ status, body: rb, text: isPng ? `<png ${rb.length}>` : new TextDecoder().decode(rb) });
    });
  });
}

function extractNatives(zipPath: string, outDir: string) {
  const buf = readFileSync(zipPath);
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 65557); i--) {
    if (dv.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) return;
  const n = dv.getUint16(eocd + 10, true);
  let off = dv.getUint32(eocd + 16, true);
  const nativeExt = process.platform === "win32" ? ".dll" : process.platform === "darwin" ? ".dylib" : ".so";
  for (let i = 0; i < n; i++) {
    if (off + 46 > buf.length || dv.getUint32(off, true) !== 0x02014b50) break;
    const method = dv.getUint16(off + 10, true);
    const compSize = dv.getUint32(off + 20, true);
    const nl = dv.getUint16(off + 28, true);
    const el = dv.getUint16(off + 30, true);
    const cl = dv.getUint16(off + 32, true);
    const lo = dv.getUint32(off + 42, true);
    const name = buf.subarray(off + 46, off + 46 + nl).toString("utf8");
    off += 46 + nl + el + cl;
    if (!name.toLowerCase().endsWith(nativeExt) || name.includes("..")) continue;
    const lnl = dv.getUint16(lo + 26, true);
    const lel = dv.getUint16(lo + 28, true);
    const comp = buf.subarray(lo + 30 + lnl + lel, lo + 30 + lnl + lel + compSize);
    const data = method === 0 ? comp : method === 8 ? new Uint8Array(inflateRawSync(comp)) : null;
    if (data) writeFileSync(join(outDir, basename(name)), data);
  }
}

function killOwnPid(pid: number) {
  console.log(`Killing ONLY own spawned PID ${pid}`);
  try {
    if (process.platform === "win32") {
      Bun.spawnSync(["taskkill", "/F", "/T", "/PID", String(pid)], { stdout: "ignore", stderr: "ignore" });
    } else {
      process.kill(pid, "SIGTERM");
    }
  } catch {}
}

// Build a layered scenic spruce-and-moss courtyard around (-32..32, -61..-44, -32..32),
// leaving (-9..9, -60..-44, -9..9) clear for individual stage setups, an open west vista
// for sunset shots, and a north reflecting pond for translucent portal shots.
export function buildScenicRingCommands(): string[] {
  const cmds: string[] = [];
  const f = (x0: number, y0: number, z0: number, x1: number, y1: number, z1: number, id: string) =>
    cmds.push(`/fill ${x0} ${y0} ${z0} ${x1} ${y1} ${z1} ${id} replace`);
  const s = (x: number, y: number, z: number, id: string) =>
    cmds.push(`/setblock ${x} ${y} ${z} ${id} replace`);

  const spruce = (tx: number, ty: number, tz: number, h: number) => {
    f(tx, ty, tz, tx, ty + h - 2, tz, "minecraft:spruce_log");
    const l = "minecraft:spruce_leaves[persistent=true]";
    f(tx - 2, ty + 2, tz - 2, tx + 2, ty + 2, tz + 2, l);
    f(tx - 2, ty + 4, tz - 2, tx + 2, ty + 4, tz + 2, l);
    f(tx - 1, ty + 3, tz - 1, tx + 1, ty + 3, tz + 1, l);
    f(tx - 1, ty + 5, tz - 1, tx + 1, ty + 6, tz + 1, l);
    if (h >= 10) {
      f(tx - 2, ty + 6, tz - 2, tx + 2, ty + 6, tz + 2, l);
      f(tx - 1, ty + 7, tz - 1, tx + 1, ty + h - 3, tz + 1, l);
    }
    s(tx, ty + h - 1, tz, l);
    s(tx + 1, ty + h - 2, tz, l);
    s(tx - 1, ty + h - 2, tz, l);
    s(tx, ty + h - 2, tz + 1, l);
    s(tx, ty + h - 2, tz - 1, l);
    s(tx, ty + h, tz, l);
    f(tx, ty, tz, tx, ty + h - 3, tz, "minecraft:spruce_log");
  };

  f(-34, -61, -34, 34, -61, -10, "minecraft:podzol");
  f(-34, -61, 10, 34, -61, 34, "minecraft:podzol");
  f(-34, -61, -10, -10, -61, 10, "minecraft:moss_block");
  f(10, -61, -10, 34, -61, 10, "minecraft:coarse_dirt");

  f(-12, -61, -12, 12, -61, 12, "minecraft:moss_block");
  f(-10, -61, -10, 10, -61, 10, "minecraft:mossy_cobblestone");
  f(-9, -61, -9, 9, -61, 9, "minecraft:stone_bricks");

  f(-12, -60, -12, 12, -60, -12, "minecraft:mossy_stone_bricks");
  f(-12, -59, -12, 12, -59, -12, "minecraft:stone_brick_wall");
  f(-12, -60, 12, 12, -60, 12, "minecraft:mossy_stone_bricks");
  f(-12, -59, 12, 12, -59, 12, "minecraft:stone_brick_wall");
  f(12, -60, -12, 12, -60, 12, "minecraft:mossy_stone_bricks");
  f(12, -59, -12, 12, -59, 12, "minecraft:stone_brick_wall");
  f(-12, -60, -12, -12, -60, -6, "minecraft:mossy_stone_bricks");
  f(-12, -59, -12, -12, -59, -6, "minecraft:stone_brick_wall");
  f(-12, -60, 6, -12, -60, 12, "minecraft:mossy_stone_bricks");
  f(-12, -59, 6, -12, -59, 12, "minecraft:stone_brick_wall");

  for (const [px, pz] of [
    [-12, -12], [12, -12], [-12, 12], [12, 12],
    [-12, -6], [-12, 6], [-5, -12], [5, -12],
    [0, 12], [12, 0],
  ] as Array<[number, number]>) {
    f(px, -60, pz, px, -58, pz, "minecraft:deepslate_bricks");
    s(px, -57, pz, "minecraft:stone_brick_wall");
    s(px, -56, pz, "minecraft:lantern");
  }

  // West-facing sunset reflecting pool (x=-25..-12, z=-6..6).
  f(-26, -62, -7, -12, -62, 7, "minecraft:deepslate_tiles");
  f(-25, -61, -6, -12, -61, 6, "minecraft:water");
  f(-26, -61, -7, -12, -61, -7, "minecraft:mossy_stone_bricks");
  f(-26, -61, 7, -12, -61, 7, "minecraft:mossy_stone_bricks");
  f(-26, -61, -6, -26, -61, 6, "minecraft:mossy_cobblestone");
  s(-18, -62, -2, "minecraft:sea_lantern");
  s(-18, -62, 2, "minecraft:sea_lantern");
  s(-22, -62, 0, "minecraft:sea_lantern");
  s(-14, -60, -7, "minecraft:lantern");
  s(-14, -60, 7, "minecraft:lantern");
  s(-21, -60, -7, "minecraft:lantern");
  s(-21, -60, 7, "minecraft:lantern");
  s(-26, -61, -5, "minecraft:moss_block");
  s(-26, -60, -5, "minecraft:fern");
  s(-26, -61, 5, "minecraft:moss_block");
  s(-26, -60, 5, "minecraft:fern");

  // Open narrow arch gap on north wall so north pond shines through portal pane.
  f(-3, -60, -12, 3, -59, -12, "minecraft:air");
  f(-3, -61, -12, 3, -61, -12, "minecraft:polished_deepslate");

  // North-facing reflecting pond.
  f(-8, -62, -19, 8, -62, -13, "minecraft:deepslate_tiles");
  f(-7, -61, -18, 7, -61, -13, "minecraft:water");
  s(-3, -62, -15, "minecraft:sea_lantern");
  s(3, -62, -15, "minecraft:sea_lantern");
  s(0, -61, -17, "minecraft:mossy_stone_bricks");
  s(0, -60, -17, "minecraft:stone_brick_wall");
  s(0, -59, -17, "minecraft:lantern");
  s(-6, -60, -18, "minecraft:lantern");
  s(6, -60, -18, "minecraft:lantern");

  // Stepped mossy forest hills hiding the flat horizon.
  f(-30, -60, -32, 30, -60, -21, "minecraft:moss_block");
  f(-28, -59, -32, 28, -59, -24, "minecraft:coarse_dirt");
  f(-24, -58, -32, 24, -58, -26, "minecraft:moss_block");
  f(-18, -57, -32, 18, -57, -28, "minecraft:stone");
  f(-12, -56, -32, 12, -56, -30, "minecraft:mossy_cobblestone");

  f(-34, -60, -30, -16, -60, -9, "minecraft:moss_block");
  f(-34, -59, -30, -20, -59, -11, "minecraft:coarse_dirt");
  f(-34, -58, -30, -24, -58, -14, "minecraft:moss_block");
  f(-34, -57, -30, -28, -57, -17, "minecraft:mossy_cobblestone");

  f(-34, -60, 9, -16, -60, 30, "minecraft:moss_block");
  f(-34, -59, 11, -20, -59, 30, "minecraft:coarse_dirt");
  f(-34, -58, 14, -24, -58, 30, "minecraft:moss_block");
  f(-34, -57, 17, -28, -57, 30, "minecraft:mossy_cobblestone");

  f(-34, -60, -8, -29, -60, 8, "minecraft:moss_block");
  f(-34, -59, -8, -32, -59, -5, "minecraft:mossy_cobblestone");
  f(-34, -59, 5, -32, -59, 8, "minecraft:mossy_cobblestone");

  f(-30, -60, 17, 30, -60, 32, "minecraft:moss_block");
  f(-26, -59, 21, 26, -59, 32, "minecraft:coarse_dirt");
  f(-20, -58, 25, 20, -58, 32, "minecraft:moss_block");
  f(17, -60, -22, 32, -60, 22, "minecraft:moss_block");
  f(21, -59, -20, 32, -59, 20, "minecraft:coarse_dirt");
  f(25, -58, -16, 32, -58, 16, "minecraft:moss_block");

  const trees: Array<[number, number, number, number]> = [
    [-22, -59, -24, 11], [-14, -60, -21, 10], [-8, -59, -25, 12], [-2, -58, -28, 11],
    [4, -59, -25, 10], [10, -60, -22, 12], [17, -59, -25, 11], [24, -59, -24, 10],
    [-11, -61, -16, 9], [11, -61, -16, 9],
    [-17, -60, -10, 10], [-23, -59, -12, 12], [-29, -58, -15, 11], [-19, -59, -18, 9],
    [-17, -60, 10, 10], [-23, -59, 12, 12], [-29, -58, 15, 11], [-19, -59, 18, 9],
    [-14, -61, -14, 9], [-14, -61, 14, 9],
    [-12, -60, 19, 11], [-4, -59, 22, 10], [5, -59, 22, 12], [14, -60, 19, 10],
    [19, -60, -10, 10], [21, -59, -2, 12], [19, -60, 7, 11], [24, -58, 12, 10],
  ];
  for (const [tx, ty, tz, h] of trees) spruce(tx, ty, tz, h);

  for (const [fx, fz] of [
    [-10, -10], [10, -10], [-10, 10], [10, 10],
    [-8, -11], [8, -11], [-11, -7], [-11, 7],
    [-10, -3], [-10, 3], [11, -5], [11, 5],
  ] as Array<[number, number]>) {
    s(fx, -60, fz, ((fx + fz) & 1) === 0 ? "minecraft:fern" : "minecraft:short_grass");
  }
  s(-10, -60, -8, "minecraft:flowering_azalea");
  s(10, -60, -8, "minecraft:azalea");
  s(-10, -60, 8, "minecraft:poppy");
  s(10, -60, 8, "minecraft:flowering_azalea");

  return cmds;
}

export async function decodeMvidToLosslessMkv(mvidPath: string, mkvPath: string) {
  const data = new Uint8Array(readFileSync(mvidPath));
  if (data.length < 32) throw new Error(`mvid too small: ${data.length}`);
  const magic = Buffer.from(data.subarray(0, 5)).toString("ascii");
  if (magic !== "MVID1") throw new Error(`bad mvid magic: ${magic}`);
  const dv = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const w = dv.getUint32(8, true);
  const h = dv.getUint32(12, true);
  const fps = dv.getUint32(16, true);
  const flags = dv.getUint32(20, true);
  const frameCount = dv.getUint32(24, true);
  const flipY = (flags & 1) !== 0;
  const isRle = (flags & 2) !== 0;

  const ff = Bun.spawn(
    [
      "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
      "-f", "rawvideo", "-pixel_format", "rgba", "-video_size", `${w}x${h}`, "-framerate", String(fps),
      "-i", "pipe:0",
      "-vf", flipY ? "vflip,format=rgb24" : "format=rgb24",
      "-c:v", "libx264rgb", "-preset", "ultrafast", "-qp", "0",
      mkvPath,
    ],
    { stdin: "pipe", stdout: "pipe", stderr: "pipe" },
  );

  const frameBuf = new Uint8Array(w * h * 4);
  const u32Frame = new Uint32Array(frameBuf.buffer);
  const u32Src = new Uint32Array(1);
  const u8Src = new Uint8Array(u32Src.buffer);
  let pos = 32;
  let decoded = 0;

  for (let f = 0; f < frameCount; f++) {
    if (pos + 24 > data.length) throw new Error(`mvid truncated at frame ${f}`);
    const compLen = dv.getUint32(pos + 16, true);
    pos += 24;
    const end = pos + compLen;
    if (end > data.length) throw new Error(`mvid payload truncated at frame ${f}`);
    if (!isRle) {
      ff.stdin.write(data.subarray(pos, end));
    } else {
      let p = pos;
      let outPx = 0;
      const totalPx = w * h;
      while (p < end && outPx < totalPx) {
        const tag = data[p++]!;
        if (tag <= 127) {
          const cnt = tag + 1;
          const bytes = cnt * 4;
          frameBuf.set(data.subarray(p, p + bytes), outPx * 4);
          p += bytes;
          outPx += cnt;
        } else {
          const cnt = 257 - tag;
          u8Src[0] = data[p++]!;
          u8Src[1] = data[p++]!;
          u8Src[2] = data[p++]!;
          u8Src[3] = data[p++]!;
          u32Frame.fill(u32Src[0]!, outPx, outPx + cnt);
          outPx += cnt;
        }
      }
      ff.stdin.write(frameBuf);
    }
    pos = end;
    decoded++;
  }
  await ff.stdin.end();
  const ec = await ff.exited;
  if (ec !== 0) {
    throw new Error(`ffmpeg decode failed (${ec}): ${await new Response(ff.stderr).text()}`);
  }
  return { w, h, fps, frameCount, decoded };
}

export function buildVp9Args(
  inputArgs: string[],
  outWebm: string,
  fps: number,
  crf: number,
  codec: CodecConfig,
  crop: string | null | undefined,
): string[] {
  const args = [
    "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
    ...inputArgs,
  ];
  if (crop) args.push("-vf", `crop=${crop}`);
  args.push(
    "-c:v", codec.video,
    "-crf", String(crf),
    "-b:v", "0",
    "-row-mt", String(codec.row_mt),
    "-deadline", codec.deadline,
    "-pix_fmt", codec.pix_fmt,
    "-g", String(codec.gop),
    "-r", String(fps),
    "-an",
    outWebm,
  );
  return args;
}

export function buildWebpArgs(
  inPath: string,
  outWebp: string,
  quality: number,
  compressionLevel: number,
  crop: string | null | undefined,
  selectFrame?: number,
): string[] {
  const filters: string[] = [];
  if (selectFrame !== undefined) filters.push(`select='eq(n\\,${selectFrame})'`);
  if (crop) filters.push(`crop=${crop}`);
  const args = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-i", inPath];
  if (filters.length > 0) args.push("-vf", filters.join(","));
  if (selectFrame !== undefined) args.push("-fps_mode", "vfr");
  args.push(
    "-frames:v", "1",
    "-c:v", "libwebp",
    "-quality", String(quality),
    "-compression_level", String(compressionLevel),
    outWebp,
  );
  return args;
}

function encodeWebpBounded(
  inPath: string,
  outWebp: string,
  baseQuality: number,
  compressionLevel: number,
  crop: string | null | undefined,
  maxBytes: number,
  selectFrame?: number,
): { bytes: number; quality: number } {
  mkdirSync(dirname(outWebp), { recursive: true });
  const qualities = [baseQuality, 82, 78, 74, 68].filter((q, idx, arr) => q <= baseQuality && arr.indexOf(q) === idx);
  let lastBytes = 0;
  let lastQ = baseQuality;
  for (const q of qualities) {
    const r = runCmd(buildWebpArgs(inPath, outWebp, q, compressionLevel, crop, selectFrame));
    if (r.exitCode !== 0) {
      throw new Error(`ffmpeg libwebp failed (${inPath} -> ${outWebp}): ${r.stderr}`);
    }
    lastBytes = statSync(outWebp).size;
    lastQ = q;
    if (lastBytes <= maxBytes) return { bytes: lastBytes, quality: q };
  }
  throw new Error(`WebP ${outWebp} is ${lastBytes} B at q=${lastQ}, exceeding limit ${maxBytes} B`);
}

function makeContactStrip(videoPath: string, frames: number[], outPng: string, cols = 4) {
  if (frames.length === 0) return;
  mkdirSync(dirname(outPng), { recursive: true });
  const c = Math.min(cols, frames.length);
  const rows = Math.ceil(frames.length / c);
  const sel = frames.map((f) => `eq(n\\,${f})`).join("+");
  const r = runCmd([
    "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
    "-i", videoPath,
    "-vf", `select='${sel}',setpts=N/FRAME_RATE/TB,scale=320:-1,tile=${c}x${rows}`,
    "-frames:v", "1",
    outPng,
  ]);
  if (r.exitCode !== 0) {
    console.warn(`WARN contact strip ${outPng} failed: ${r.stderr.trim()}`);
  }
}

export interface ProbeSummary {
  bytes: number;
  width: number;
  height: number;
  codec: string;
  pixFmt: string;
  fps: string;
  frames: number;
  audioStreams: number;
}

export function probeMedia(filePath: string, isVideo: boolean): ProbeSummary {
  const args = [
    "ffprobe", "-v", "error",
    ...(isVideo ? ["-count_frames"] : []),
    "-show_entries", "stream=codec_type,codec_name,width,height,pix_fmt,r_frame_rate,avg_frame_rate,nb_read_frames",
    "-of", "json",
    filePath,
  ];
  const r = runCmd(args);
  if (r.exitCode !== 0) throw new Error(`ffprobe failed on ${filePath}: ${r.stderr}`);
  const parsed = JSON.parse(r.stdout || "{}") as { streams?: Array<Record<string, unknown>> };
  const streams = parsed.streams ?? [];
  const vs = streams.find((s) => s.codec_type === "video");
  if (!vs) throw new Error(`No video/image stream found in ${filePath}`);
  const audioStreams = streams.filter((s) => s.codec_type === "audio").length;
  return {
    bytes: statSync(filePath).size,
    width: Number(vs.width ?? 0),
    height: Number(vs.height ?? 0),
    codec: String(vs.codec_name ?? ""),
    pixFmt: String(vs.pix_fmt ?? ""),
    fps: String(vs.r_frame_rate ?? vs.avg_frame_rate ?? ""),
    frames: isVideo ? Number(vs.nb_read_frames ?? 0) : 1,
    audioStreams,
  };
}

function buildEmberFullClot(outPath: string, workDir: string) {
  const bloodBin = join(REPO_ROOT, ".toolchain", "blood-win", "bin");
  const bloodExe = join(bloodBin, process.platform === "win32" ? "blood.exe" : "blood");
  const stdStore = join(REPO_ROOT, ".toolchain", "blood-win", "share", "blood", "std-store");
  if (!existsSync(bloodExe)) {
    throw new Error(`--rebuild-clots: blood compiler not found at ${bloodExe}`);
  }
  const ws = join(workDir, "gen-ember-ws");
  const db = join(workDir, `db-ember-${process.pid}-${Date.now()}`);
  rmSync(ws, { recursive: true, force: true });
  mkdirSync(ws, { recursive: true });
  mkdirSync(dirname(outPath), { recursive: true });

  const wsText = readFileSync(join(REPO_ROOT, "workspace.blood"), "utf8");
  const members = [...wsText.matchAll(/"([^"]+)"/g)].map((m) => m[1]!);
  const byName = new Map<string, { name: string; rel: string; deps: string[] }>();
  for (const rel of members) {
    const pf = join(REPO_ROOT, rel, "package.blood");
    if (!existsSync(pf)) continue;
    const txt = readFileSync(pf, "utf8");
    const nm = txt.match(/name:\s*"([^"]+)"/)?.[1];
    if (!nm) continue;
    const deps = [...txt.matchAll(/Dep\s*\{\s*name:\s*"([^"]+)"/g)].map((m) => m[1]!);
    byName.set(nm, { name: nm, rel, deps });
  }
  const needed = new Set<string>();
  const visit = (name: string) => {
    if (needed.has(name)) return;
    const info = byName.get(name);
    if (!info) throw new Error(`Unknown Blood package: ${name}`);
    needed.add(name);
    for (const d of info.deps) visit(d);
  };
  visit("ember");

  const copyPkg = (src: string, dst: string) => {
    mkdirSync(dst, { recursive: true });
    for (const ent of readdirSync(src, { withFileTypes: true })) {
      if (ent.name === "build" || ent.name === "target" || ent.name.startsWith(".")) continue;
      const sp = join(src, ent.name);
      const dp = join(dst, ent.name);
      if (ent.isDirectory()) copyPkg(sp, dp);
      else if (ent.isFile() && (ent.name.endsWith(".blood") || ent.name.endsWith(".c") || ent.name.endsWith(".h"))) {
        copyFileSync(sp, dp);
      }
    }
  };
  const wsMembers: string[] = [];
  for (const nm of [...needed].sort()) {
    const info = byName.get(nm)!;
    copyPkg(join(REPO_ROOT, info.rel), join(ws, info.rel));
    wsMembers.push(info.rel);
  }
  wsMembers.push("gen_ember");
  writeFileSync(
    join(ws, "workspace.blood"),
    `Workspace {\n    members: [\n${wsMembers.map((m) => `        "${m}"`).join(",\n")}\n    ]\n}\n`,
    "utf8",
  );
  const genDir = join(ws, "gen_ember");
  mkdirSync(genDir, { recursive: true });
  writeFileSync(
    join(genDir, "package.blood"),
    `Package {\n    name: "gen_ember"\n    caps: [.Stdio, .Fs]\n    deps: [\n        Dep { name: "ember", caps: [] },\n    ]\n}\n`,
    "utf8",
  );
  const outFwd = outPath.replace(/\\/g, "/");
  writeFileSync(
    join(genDir, "main.blood"),
    [
      "namespace gen_ember",
      "",
      "priv fn run() -> u8 needs { std.sys.Fs, std.sys.Stdio } {",
      "    let clot: Vec<u8> = ember.build_ember_full_clot(ember.DEFAULT_BLADE_GLOW_RGBA, ember.DEFAULT_FLUID_TINT_RGBA)",
      `    let path: str = "${outFwd}"`,
      "    try {",
      "        std.sys.Fs.write_atomic(path, clot.view_of())?",
      "        let _ = path",
      "        0u8",
      "    } catch {",
      "        std.sys.IoError { .. } => {",
      "            let _ = path",
      "            1u8",
      "        },",
      "    }",
      "}",
      "",
      "pub fn main() -> u8 {",
      "    provide { std.sys.SystemStdio, std.sys.SystemFs } { run() }",
      "}",
      "",
    ].join("\n"),
    "utf8",
  );

  const outExe = join(workDir, process.platform === "win32" ? "gen_ember.exe" : "gen_ember");
  const env = {
    ...process.env,
    BLOOD_STD_STORE: stdStore,
    PATH: `${bloodBin}${process.platform === "win32" ? ";" : ":"}${process.env.PATH ?? ""}`,
  };
  console.log(`Rebuilding ember_full.clot via ${bloodExe}...`);
  const b = runCmd([bloodExe, "--db", db, "build", "gen_ember.main", "--dev", "-o", outExe], { cwd: ws, env });
  if (b.exitCode !== 0) {
    throw new Error(`ember_full.clot build failed (${b.exitCode}):\n${b.stdout}\n${b.stderr}`);
  }
  const r = runCmd([outExe], { cwd: workDir, env });
  if (r.exitCode !== 0) {
    throw new Error(`gen_ember failed (${r.exitCode}):\n${r.stdout}\n${r.stderr}`);
  }
  rmSync(ws, { recursive: true, force: true });
  rmSync(db, { recursive: true, force: true });
  rmSync(outExe, { force: true });
}

interface ResolvedBins {
  binDir: string;
  marrowDll: string;
  agentJar: string;
  clots: Partial<Record<SessionName, string>>;
}

function resolveBins(
  plan: SiteMediaPlan,
  neededSessions: Set<SessionName>,
  explicitBinDir: string | null,
  rebuildClots: boolean,
  workDir: string,
  agentCore: boolean,
): ResolvedBins {
  const binDir = explicitBinDir ?? DEFAULT_STAGING_BIN;
  const dllName = process.platform === "win32" ? "marrow.dll" : process.platform === "darwin" ? "libmarrow.dylib" : "libmarrow.so";
  const dllCandidate = join(binDir, dllName);
  const marrowDll = existsSync(dllCandidate) ? dllCandidate : (findMarrowDll(null) ?? "");
  if (!marrowDll || !existsSync(marrowDll)) {
    throw new Error(`Missing ${dllName} in ${binDir} (or standard build outputs). Pass --bin-dir <dir>.`);
  }
  const agentJarName = agentCore ? "marrow-agent-core.jar" : "marrow-agent.jar";
  const agentCandidate = join(binDir, agentJarName);
  const agentJar = existsSync(agentCandidate)
    ? agentCandidate
    : join(REPO_ROOT, "host", "build", agentJarName);
  if (!existsSync(agentJar)) {
    throw new Error(`Missing ${agentJarName} in ${binDir} (or host/build/). Pass --bin-dir <dir>.`);
  }

  const clots: Partial<Record<SessionName, string>> = {};
  for (const sess of neededSessions) {
    const fileName = plan.sessions[sess].clot;
    const p = join(binDir, fileName);
    if (sess === "ember" && rebuildClots) {
      buildEmberFullClot(p, workDir);
    } else if (sess === "laserio" && rebuildClots && !existsSync(p)) {
      throw new Error(
        `--rebuild-clots: ${fileName} requires upstream MIT LaserIO assets (import via 'marrow import-assets' first) or pass an existing --bin-dir containing ${fileName}.`,
      );
    }
    if (!existsSync(p)) {
      throw new Error(
        `Missing required .clot bundle for session '${sess}': ${p}. Stage it in --bin-dir or pass --rebuild-clots.`,
      );
    }
    clots[sess] = p;
  }
  return { binDir, marrowDll, agentJar, clots };
}

type SessionTask =
  | { kind: "still"; item: StillItem; rawPng: string }
  | { kind: "segment"; item: VideoItem; seg: VideoSegment; rawMkv: string };

interface SessionLaunchOpts {
  agentCore: boolean;
  mvmapPath: string | null;
  mcptPath: string | null;
  audioWav: string | null;
}

interface SessionResult {
  session: SessionName;
  pid: number;
  bootClot: string;
  bootClotBytes: number;
  audioWav: string | null;
  exitCode: number;
  traps: number;
  fps: number;
  errorLines: string[];
  tasks: Record<string, Record<string, unknown>>;
}

async function runSession(
  plan: SiteMediaPlan,
  session: SessionName,
  bins: ResolvedBins,
  tasks: SessionTask[],
  workDir: string,
  keepRaw: boolean,
  launchOpts: SessionLaunchOpts,
): Promise<SessionResult> {
  const bootClot = bins.clots[session]!;
  const bootClotBytes = statSync(bootClot).size;
  const gd = join(workDir, `gd-${session}`);
  const stdoutLog = join(workDir, `stdout-${session}.log`);
  const stderrLog = join(workDir, `stderr-${session}.log`);
  const rawDir = join(workDir, "raw");
  mkdirSync(rawDir, { recursive: true });
  rmSync(gd, { recursive: true, force: true });
  mkdirSync(gd, { recursive: true });

  console.log(`\n=== [${session}] start (${tasks.length} task(s), clot=${basename(bootClot)}, ${bootClotBytes} B) ===`);

  const marrowExe = findMarrowExe();
  const init = runCmd([
    marrowExe, "arena-init",
    "--version", plan.mc_version,
    "--game-dir", gd,
    "--seed", plan.seed,
    "--write-options", "--json",
  ]);
  if (init.exitCode !== 0) {
    throw new Error(`[${session}] arena-init failed: ${init.stderr} ${init.stdout}`);
  }

  const { audioWav } = launchOpts;
  if (audioWav) {
    mkdirSync(dirname(audioWav), { recursive: true });
    console.log(`[${session}] Recording silent audio to ${audioWav}`);
  }
  writeFileSync(
    join(gd, "options.txt"),
    buildOptionsTxt({
      version: plan.mc_version,
      recordAudio: audioWav !== null,
      guiScale: plan.gui_scale,
      renderDistance: plan.render_distance,
      maxFps: plan.max_fps,
      extra: ["fovEffectScale:0.0", "hideMatchedNames:true"],
    }),
    "ascii",
  );
  mkdirSync(join(gd, "config"), { recursive: true });
  writeFileSync(join(gd, "config", "marrow.bcfg"), "hover_preview=false\n", "ascii");

  const prismDir = defaultPrismDir();
  const javaExe = findJava25(prismDir);
  if (!javaExe) throw new Error(`Java 25 not found via findJava25(${prismDir})`);

  const opts: DriverOptions = {
    versions: [plan.mc_version],
    headless: true,
    updateSnapshots: false,
    threshold: 0.015,
    width: plan.width,
    height: plan.height,
    timeoutSec: 120,
    dryRun: false,
    marrowDll: bins.marrowDll,
    clotPath: bootClot,
    agentJar: bins.agentJar,
    agentCore: launchOpts.agentCore,
    mvmapPath: launchOpts.mvmapPath,
    mcptPath: launchOpts.mcptPath,
    recordAudio: audioWav ?? false,
    javaExe,
    prismDir,
    requireRuntime: true,
    keepTemp: true,
  };
  const basePlan = buildLaunchPlan(plan.mc_version, opts);
  if (basePlan.missingJars.length > 0) {
    throw new Error(`[${session}] Missing jars: ${basePlan.missingJars.join(", ")}`);
  }
  const oldGd = basePlan.gameDir;
  const oldNat = basePlan.nativesDir;
  const newNat = join(gd, "natives");
  const rw = (s: string) => s.replaceAll(oldNat, newNat).replaceAll(oldGd, gd);
  mkdirSync(newNat, { recursive: true });
  for (const nj of basePlan.nativeJars) extractNatives(nj, newNat);

  const env = buildAudioEnv(audioWav, process.env);

  const cpSep = process.platform === "win32" ? ";" : ":";
  const proc = Bun.spawn(
    [
      basePlan.javaExe,
      ...basePlan.jvmArgs.map(rw),
      "-cp",
      basePlan.classpath.join(cpSep),
      basePlan.mainClass,
      ...basePlan.gameArgs.map(rw),
      "--quickPlaySingleplayer",
      "marrow_arena",
    ],
    { env, cwd: gd, stdout: Bun.file(stdoutLog), stderr: Bun.file(stderrLog) },
  );
  const ownPid = proc.pid;
  console.log(`[${session}] Spawned MC ${plan.mc_version} PID=${ownPid}`);

  const result: SessionResult = {
    session,
    pid: ownPid,
    bootClot,
    bootClotBytes,
    audioWav,
    exitCode: -1,
    traps: 0,
    fps: 0,
    errorLines: [],
    tasks: {},
  };

  try {
    const controlPath = join(gd, ".marrow", "control.json");
    const dl = Date.now() + 90_000;
    let port = 0;
    let token = "";
    while (Date.now() < dl) {
      if (proc.exitCode !== null) throw new Error(`[${session}] early exit ${proc.exitCode}`);
      if (existsSync(controlPath)) {
        try {
          const j = JSON.parse(readFileSync(controlPath, "utf8")) as { port?: number; token?: string };
          if (j.port && j.token) { port = j.port; token = j.token; break; }
        } catch {}
      }
      await Bun.sleep(100);
    }
    if (!port) throw new Error(`[${session}] Timed out waiting for control.json`);

    while (Date.now() < dl) {
      if (proc.exitCode !== null) throw new Error(`[${session}] exit before join ${proc.exitCode}`);
      if (existsSync(stdoutLog) && /joined the game/i.test(readFileSync(stdoutLog, "utf8"))) break;
      await Bun.sleep(100);
    }
    console.log(`[${session}] Joined world on port=${port}`);

    const state = async () => JSON.parse((await http(port, token, "GET", "/state")).text) as Record<string, unknown>;
    const tree = async () => (await http(port, token, "GET", "/tree")).text;
    const wait = async (ms: number, frames = 12) => {
      if (ms > 0) await Bun.sleep(ms);
      if (frames > 0) await http(port, token, "POST", "/wait", { frames }, 30_000);
    };
    const act = async (body: unknown) => {
      const r = await http(port, token, "POST", "/act", body);
      if (r.status !== 200) console.log(`[${session}] ACT ERR`, JSON.stringify(body), r.status, r.text);
      return r;
    };
    const cfg = async (key: string, value: string) => {
      const r = await http(port, token, "POST", "/config", { key, value });
      if (r.status !== 200) console.log(`[${session}] CFG ERR ${key}=${value} -> ${r.status} ${r.text}`);
      return r;
    };
    const cmd = (text: string) => act({ type: "cmd", text });
    const batch = async (cmds: string[]) => {
      for (let i = 0; i < cmds.length; i++) {
        await cmd(cmds[i]!);
        if (i % 14 === 13) await Bun.sleep(30);
      }
    };
    const setTime = async (ticks: number) => {
      await cmd(`/time set ${ticks}`);
      await wait(240, 10);
    };
    const setPack = async (index: number, instant = true) => {
      await act({ type: "pack", index, instant });
      await wait(220, 12);
    };
    const setCam = async (pose: CameraPose) => {
      const [ex, ey, ez] = pose.eye;
      const [tx, ty, tz] = pose.target;
      const { yaw, pitch } = aim(ex, ey, ez, tx, ty, tz);
      await act({ type: "teleport", pos: [ex, ey - 1.62, ez], yaw, pitch, dim: 0 });
      await act({ type: "look", at: [tx, ty, tz] });
      await wait(240, 12);
    };
    const setDrawer = async (wantOpen: boolean) => {
      for (let i = 0; i < 4; i++) {
        const tr = await tree();
        if (tr.includes("bloodstream.drawer") === wantOpen) return;
        await act({ type: "key", key: "KeyB", action: "tap" });
        await wait(200, 10);
      }
    };
    const setVitals = async (wantVis: boolean) => {
      for (let i = 0; i < 4; i++) {
        const tr = await tree();
        if (tr.includes("vitals.capsule") === wantVis) return;
        await act({ type: "key", key: "F6", action: "tap" });
        await wait(180, 10);
      }
    };
    const setVitalsExpanded = async (wantExpanded: boolean) => {
      for (let i = 0; i < 3; i++) {
        const tr = await tree();
        const isExpanded = tr.includes("vitals.card");
        if (isExpanded === wantExpanded) return;
        const id = tr.includes("mod:vitals/vitals.more") ? "mod:vitals/vitals.more" : "vitals.more";
        await act({ type: "click", id });
        await wait(300, 18);
      }
    };
    const resetOverlays = async () => {
      await cfg("demo.hud", "none");
      await cfg("showcase.enabled", "0");
      await cfg("laserio.screen", "none");
      await cfg("laserio.demo", "0");
      await cfg("laserio.enabled", "0");
      await cfg("ember.scene", "none");
      await cfg("ember.scene_t", "");
      await setDrawer(false);
      await setVitals(false);
      await wait(140, 8);
    };

    const runAction = async (a: PlanAction) => {
      switch (a.type) {
        case "cfg": await cfg(a.key, a.value); break;
        case "act": await act(a.body); break;
        case "cmd": await cmd(a.text); break;
        case "wait": await wait(a.ms, a.frames ?? 0); break;
        case "drawer": await setDrawer(a.open); break;
        case "vitals": await setVitals(a.visible); break;
        case "expand_vitals": await setVitalsExpanded(a.expanded); break;
        case "pack": await setPack(a.index, a.instant ?? true); break;
        case "time": await setTime(a.ticks); break;
        case "click_if_contains": {
          const tr = await tree();
          if (tr.includes(a.needle)) {
            const targetId = a.ids.find((id) => tr.includes(id)) ?? a.ids[0]!;
            await act({ type: "click", id: targetId });
            await wait(a.wait_ms ?? 200, a.wait_frames ?? 10);
          }
          break;
        }
        case "wait_until_match": {
          const re = new RegExp(a.pattern);
          const step = a.step_frames ?? 60;
          const maxA = a.max_attempts ?? 8;
          for (let attempt = 0; attempt < maxA; attempt++) {
            const tr = await tree();
            if (re.test(tr)) {
              console.log(`[${session}] wait_until_match /${a.pattern}/ matched on attempt ${attempt + 1}`);
              break;
            }
            await wait(0, step);
          }
          break;
        }
      }
    };

    let currentStage: string | null = null;
    const ensureStage = async (stageName: string) => {
      if (currentStage === stageName) return;
      const spec = plan.stages[stageName]!;
      await batch([
        "/fill -9 -60 -9 9 -47 9 minecraft:air replace",
        `/fill -9 -61 -9 9 -61 9 ${spec.floor_block} replace`,
        "/fill -8 -61 -8 8 -61 8 minecraft:mossy_stone_bricks replace",
        "/fill -6 -61 -6 6 -61 6 minecraft:polished_deepslate replace",
        "/fill -5 -61 -5 5 -61 5 minecraft:deepslate_tiles replace",
        "/tp @e[type=!player] 0 -200 0",
        "/kill @e[type=!player]",
      ]);
      await wait(200, 8);
      await batch(spec.commands);
      await wait(spec.wait_ms, spec.wait_frames);
      currentStage = stageName;
    };

    const recordSegment = async (segKey: string, fps: number, maxFrames: number, cues: VideoCue[]) => {
      const mvidPath = join(rawDir, `${segKey}.mvid`);
      rmSync(mvidPath, { force: true });
      const fired = new Array<boolean>(cues.length).fill(false);
      const t0 = performance.now();
      const rs = await http(port, token, "POST", "/record/start", {
        codec: "mvid",
        pace: plan.pace,
        fps,
        stage: "final",
        out_path: mvidPath,
        max_frames: maxFrames,
      });
      if (rs.status !== 200) {
        throw new Error(`[${session}] /record/start ${segKey} failed: ${rs.status} ${rs.text}`);
      }
      let last: Record<string, unknown> = {};
      const cueLog: string[] = [];
      const rdl = Date.now() + 60_000;
      while (Date.now() < rdl) {
        const sr = await http(port, token, "GET", "/record/status");
        if (sr.status === 200) {
          last = JSON.parse(sr.text) as Record<string, unknown>;
          const enc = Number(last.encoded_frames ?? 0);
          for (let i = 0; i < cues.length; i++) {
            const c = cues[i]!;
            if (!fired[i] && enc >= c.at_frame) {
              fired[i] = true;
              const line = `cue "${c.label}" at frame=${enc} (${Math.round(performance.now() - t0)} ms)`;
              cueLog.push(line);
              console.log(`  [${segKey}] ${line}`);
              if (c.parallel && c.actions.length > 1) {
                await Promise.all(c.actions.map((a) => runAction(a)));
              } else {
                for (const a of c.actions) await runAction(a);
              }
            }
          }
          if (last.state === "idle" || last.recording === false) break;
        }
        await Bun.sleep(8);
      }
      if (last.state !== "idle" && last.recording !== false) {
        await http(port, token, "POST", "/record/stop", {});
        await wait(200, 6);
      }
      if (!existsSync(mvidPath)) throw new Error(`[${session}] missing mvid: ${mvidPath}`);
      const mvidBytes = statSync(mvidPath).size;
      const elapsedMs = Math.round(performance.now() - t0);
      console.log(
        `[${session}] REC ${segKey}: ${last.encoded_frames}/${maxFrames} dropped=${last.dropped_frames ?? 0} ${(mvidBytes / 1048576).toFixed(1)} MiB (${elapsedMs} ms)`,
      );
      return { mvidPath, mvidBytes, elapsedMs, cueLog, encoded: Number(last.encoded_frames ?? 0) };
    };

    // Lock deterministic gamerules and clear player HUD state.
    await wait(1500, 28);
    await batch([
      "/gamerule send_command_feedback false",
      "/gamerule command_block_output false",
      "/gamerule block_drops false",
      "/gamerule mob_drops false",
      "/gamerule entity_drops false",
      "/gamerule advance_time false",
      "/gamerule advance_weather false",
      "/gamerule spawn_mobs false",
      "/gamerule show_advancement_messages false",
      "/weather clear",
      "/gamemode spectator @p",
      "/clear @p",
    ]);
    await wait(400, 16);

    if (plan.sessions[session].courtyard === "scenic_spruce") {
      console.log(`[${session}] Building scenic spruce courtyard...`);
      await batch(buildScenicRingCommands());
      await wait(1100, 32);
    }

    for (const task of tasks) {
      await resetOverlays();
      if (task.kind === "still") {
        const it = task.item;
        await ensureStage(it.stage);
        await setPack(it.pack, true);
        await setTime(it.time);
        await setCam(it.camera);
        for (const a of it.setup ?? []) await runAction(a);
        const r = await http(port, token, "GET", "/screenshot?stage=final", undefined, 30_000);
        if (r.status !== 200) throw new Error(`[${session}] shot ${it.id} HTTP ${r.status}: ${r.text}`);
        mkdirSync(dirname(task.rawPng), { recursive: true });
        writeFileSync(task.rawPng, r.body);
        const st = await state();
        const fps = Number(st.fps ?? 0);
        const traps = Number(st.trap_count ?? 0);
        result.tasks[it.id] = {
          kind: "still",
          rawBytes: r.body.length,
          fps: Number(fps.toFixed(1)),
          traps,
          time: Number(st.world_time ?? 0),
          pack: Number(st.active_pack ?? -1),
        };
        console.log(`[${session}] SHOT ${it.id} | ${r.body.length} B fps=${fps.toFixed(0)} traps=${traps}`);
        for (const a of it.teardown ?? []) await runAction(a);
      } else {
        const { item, seg, rawMkv } = task;
        const segKey = `${item.id}_${seg.id}`;
        await ensureStage(seg.stage);
        await setTime(seg.time);
        await setCam(seg.camera);
        if (seg.prime_transition) {
          const pt = seg.prime_transition;
          await act({ type: "knob", name: "transition_mode", value: pt.mode });
          await act({ type: "knob", name: "transition_ms", value: pt.prime_ms });
          await act({ type: "pack", index: pt.from_pack, instant: true });
          await wait(240, 12);
          await act({ type: "pack", index: pt.to_pack, instant: false });
          await wait(460, 22);
          await act({ type: "knob", name: "transition_ms", value: pt.ms });
          await wait(160, 8);
        } else {
          await setPack(seg.pack, true);
        }
        for (const a of seg.setup ?? []) await runAction(a);
        const fps = item.fps ?? plan.fps;
        const rec = await recordSegment(segKey, fps, seg.frames, seg.cues ?? []);
        mkdirSync(dirname(rawMkv), { recursive: true });
        const dec = await decodeMvidToLosslessMkv(rec.mvidPath, rawMkv);
        if (!keepRaw) rmSync(rec.mvidPath, { force: true });
        if (dec.decoded !== seg.frames) {
          throw new Error(`[${session}] ${segKey}: expected ${seg.frames} decoded frames, got ${dec.decoded}`);
        }
        result.tasks[segKey] = {
          kind: "segment",
          frames: dec.decoded,
          fps: dec.fps,
          mvidBytes: rec.mvidBytes,
          mkvBytes: statSync(rawMkv).size,
          elapsedMs: rec.elapsedMs,
          cueLog: rec.cueLog,
        };
        for (const a of seg.teardown ?? []) await runAction(a);
      }
    }

    const fin = await state();
    result.traps = Number(fin.trap_count ?? 0);
    result.fps = Number(Number(fin.fps ?? 0).toFixed(1));

    const outTxt = existsSync(stdoutLog) ? readFileSync(stdoutLog, "utf8") : "";
    const errTxt = existsSync(stderrLog) ? readFileSync(stderrLog, "utf8") : "";
    result.errorLines = [...outTxt.split("\n"), ...errTxt.split("\n")]
      .filter((l) => /ERROR|Exception|Missing model|Missing texture|Unknown block|Couldn't load/i.test(l))
      .map((l) => l.trim())
      .slice(0, 60);

    console.log(`[${session}] Sending clean quit (traps=${result.traps}, fps=${result.fps})...`);
    await act({ type: "quit" }).catch(() => {});
    const ec = await Promise.race([proc.exited, Bun.sleep(15_000).then(() => -999)]);
    result.exitCode = ec;
    console.log(`[${session}] Exited code=${ec}`);
    if (ec === -999) killOwnPid(ownPid);
  } catch (e) {
    if (proc.exitCode === null) killOwnPid(ownPid);
    throw e;
  } finally {
    if (proc.exitCode === null) killOwnPid(ownPid);
    if (!keepRaw) {
      rmSync(gd, { recursive: true, force: true });
      // Also remove empty auto-created mc_driver temp dir if distinct.
      if (oldGd !== gd && oldGd.startsWith(tmpdir())) {
        rmSync(oldGd, { recursive: true, force: true });
      }
    }
  }
  return result;
}

function locatePosterSegment(item: VideoItem): { seg: VideoSegment; localFrame: number } {
  let offset = 0;
  for (const seg of item.segments) {
    if (item.poster_frame < offset + seg.frames) {
      return { seg, localFrame: item.poster_frame - offset };
    }
    offset += seg.frames;
  }
  throw new Error(`${item.id}: poster_frame ${item.poster_frame} out of range`);
}

function writeSyntheticMvid(path: string, w: number, h: number, fps: number, frames: number, rle: boolean) {
  const chunks: Uint8Array[] = [];
  const hdr = new Uint8Array(32);
  hdr.set(Buffer.from("MVID1", "ascii"), 0);
  const hdv = new DataView(hdr.buffer);
  hdv.setUint32(8, w, true);
  hdv.setUint32(12, h, true);
  hdv.setUint32(16, fps, true);
  hdv.setUint32(20, (rle ? 2 : 0) | 1, true);
  hdv.setUint32(24, frames, true);
  chunks.push(hdr);

  for (let f = 0; f < frames; f++) {
    let payload: Uint8Array;
    if (!rle) {
      payload = new Uint8Array(w * h * 4);
      for (let i = 0; i < w * h; i++) {
        payload[i * 4] = (f * 60 + 20) & 255;
        payload[i * 4 + 1] = 80;
        payload[i * 4 + 2] = 160;
        payload[i * 4 + 3] = 255;
      }
    } else {
      // Single solid run per row (w <= 128).
      const out: number[] = [];
      let rem = w * h;
      while (rem > 0) {
        const cnt = Math.min(128, rem);
        out.push(257 - cnt, (f * 40 + 40) & 255, 140, 200, 255);
        rem -= cnt;
      }
      payload = new Uint8Array(out);
    }
    const fh = new Uint8Array(24);
    new DataView(fh.buffer).setUint32(16, payload.length, true);
    chunks.push(fh, payload);
  }
  writeFileSync(path, Buffer.concat(chunks));
}

async function runSelfTest(planPath: string) {
  const assert = (cond: boolean, msg: string) => {
    if (!cond) throw new Error(`SELF-TEST FAILED: ${msg}`);
  };
  console.log("Running capture_site.ts --self-test...");

  // 1. No em dashes in plan or script.
  const scriptSrc = readFileSync(join(import.meta.dir, "capture_site.ts"), "utf8");
  assert(!scriptSrc.includes(EM_DASH), "capture_site.ts contains em dash");
  const plan = loadPlan(planPath);
  assert(plan.items.length >= 20, `expected >= 20 items, got ${plan.items.length}`);
  assert(plan.docs_copies.length === 7, `expected 7 docs_copies, got ${plan.docs_copies.length}`);

  // 2. CLI parsing and filtering.
  const parsed = parseArgs(["--only", "hero-reel,standalone-vitals", "--skip-docs", "--keep-raw", "--dry-run"]);
  assert(parsed.only?.length === 2 && parsed.skipDocs && parsed.keepRaw && parsed.dryRun, "parseArgs mismatch");
  const eqParsed = parseArgs(["--only=reload-crimson", "--bin-dir=/tmp/b", "--out-dir=/tmp/o"]);
  assert(eqParsed.only?.[0] === "reload-crimson", "parseArgs --only= mismatch");
  const flagParsed = parseArgs(["--verify-plan", "--agent-core", "--mvmap=a.mvmap", "--mcpt=b.mcpt", "--record-audio"]);
  assert(
    flagParsed.verifyPlan &&
      flagParsed.agentCore === true &&
      flagParsed.mvmapPath?.endsWith("a.mvmap") &&
      flagParsed.mcptPath?.endsWith("b.mcpt") &&
      flagParsed.recordAudio === true,
    "parseArgs new flags mismatch",
  );
  const wavParsed = parseArgs(["--record-audio", "clip.wav"]);
  assert(typeof wavParsed.recordAudio === "string" && wavParsed.recordAudio.endsWith("clip.wav"), "parseArgs --record-audio path mismatch");

  // 2b. Command safety and safe relative path validators.
  assert(
    findForbiddenCmdReason('/summon minecraft:armor_stand 0 0 0 {equipment:{chest:{id:"ember:x"}}}')?.includes("quoted /summon"),
    "findForbiddenCmdReason must reject quoted /summon",
  );
  assert(findForbiddenCmdReason("/summon minecraft:armor_stand 0 0 0 {Tags:[tastand]}") === null, "quote-free /summon should pass");
  assert(findForbiddenCmdReason("/item replace entity @e[tag=tastand,limit=1] armor.chest with ember:x") === null, "/item replace should pass");
  assert(findForbiddenCmdReason("say hi; kill @a") !== null, "semicolon must be rejected");
  assert(findForbiddenCmdReason("say a..b") !== null, "'..' must be rejected");
  assert(validateSafeRelativePath("docs/out.webp", "t") === null, "safe relative path should pass");
  assert(validateSafeRelativePath("../escape.webp", "t") !== null, "traversal path must be rejected");
  assert(validateSafeRelativePath("/abs/out.webp", "t") !== null, "leading slash must be rejected");
  assert(validateSafeRelativePath("C:/abs/out.webp", "t") !== null, "drive path must be rejected");
  assert(validateSafeRelativePath("docs\\out.webp", "t") !== null, "backslash path must be rejected");
  const badPlan = structuredClone(plan);
  badPlan.stages.armor!.commands.push('/summon minecraft:item 0 0 0 {Item:{id:"minecraft:stone"}}');
  badPlan.items[0]!.out = "../bad.webp";
  const badErrs = validatePlan(badPlan);
  assert(badErrs.some((e) => e.includes("quoted /summon")), "validatePlan must catch quoted /summon");
  assert(badErrs.some((e) => e.includes("unsafe segment '..'")), "validatePlan must catch unsafe output path");

  // 2c. Headless options.txt, OpenAL Soft env, and unified host-core JVM args.
  const opts26 = buildOptionsTxt({ version: "26.1.2" });
  for (const req of [
    "onboardAccessibility:false",
    'inactivityFpsLimit:"minimized"',
    "soundCategory_master:0.0",
    "soundCategory_music:0.0",
    "narrator:0",
    "tutorialStep:none",
    "fboEnable:true",
  ]) {
    assert(opts26.includes(req + "\n"), `options.txt (26.1.2) missing ${req}`);
  }
  const opts121 = buildOptionsTxt({ version: "1.21.1", recordAudio: true });
  assert(opts121.includes('inactivityFpsLimit:"minimized"\n'), "options.txt (1.21.1) missing inactivityFpsLimit");
  assert(opts121.includes("soundCategory_master:1.0\n"), "options.txt recordAudio should set master 1.0");
  assert(opts121.includes("soundCategory_music:0.0\n"), "options.txt recordAudio should keep music 0.0");
  const opts17 = buildOptionsTxt({ version: "1.7.10" });
  assert(!opts17.includes("inactivityFpsLimit:"), "options.txt (1.7.10) should omit inactivityFpsLimit");
  assert(opts17.includes("fboEnable:true\n"), "options.txt (1.7.10) missing fboEnable:true");

  const silentEnv = buildAudioEnv(null, { ALSOFT_DRIVERS: "wasapi", ALSOFT_WAVE_OUT: "leak.wav", MARROW_CAPTURE_AUDIO: "leak2.wav", KEEP: "1" });
  assert(silentEnv.ALSOFT_DRIVERS === "null" && silentEnv.ALSOFT_WAVE_OUT === undefined && silentEnv.MARROW_CAPTURE_AUDIO === undefined && silentEnv.KEEP === "1", "silent buildAudioEnv mismatch");
  const waveEnv = buildAudioEnv("out.wav", { ALSOFT_DRIVERS: "null" });
  assert(waveEnv.ALSOFT_DRIVERS === "wave" && waveEnv.ALSOFT_WAVE_OUT === resolve("out.wav"), "wave buildAudioEnv mismatch");

  const coreJar = resolveAgentJar({ agentJar: join(REPO_ROOT, "host", "build", "marrow-agent.jar"), agentCore: true });
  assert(coreJar.endsWith("marrow-agent-core.jar"), "resolveAgentJar should select marrow-agent-core.jar");
  const jvm26 = buildJvmArgs("26.1.2", "gd", "nat", {
    agentJar: coreJar,
    agentCore: true,
    mvmapPath: "m.mvmap",
    mcptPath: "p.mcpt",
    marrowDll: null,
    clotPath: null,
    headless: true,
  });
  assert(jvm26.includes("--enable-native-access=ALL-UNNAMED"), "26.1.2 must pass --enable-native-access=ALL-UNNAMED");
  assert(jvm26.includes("-Dmarrow.mc=26.1.2"), "agent-core must pass -Dmarrow.mc=26.1.2");
  assert(jvm26.some((x) => x.startsWith("-Dmarrow.mvmap=")), "must pass -Dmarrow.mvmap");
  assert(jvm26.some((x) => x.startsWith("-Dmarrow.mcpt=")), "must pass -Dmarrow.mcpt");
  const jvm17 = buildJvmArgs("1.7.10", "gd", "nat", {
    agentJar: coreJar,
    agentCore: true,
    mvmapPath: null,
    mcptPath: null,
    marrowDll: null,
    clotPath: null,
    headless: true,
  });
  assert(!jvm17.includes("--enable-native-access=ALL-UNNAMED"), "1.7.10 must omit --enable-native-access=ALL-UNNAMED");
  assert(jvm17.includes("-Dmarrow.mc=1.7.10"), "1.7.10 agent-core must pass -Dmarrow.mc=1.7.10");
  const filtered = filterPlanItems(plan, ["hero-reel", "standalone-vitals"], true);
  assert(filtered.length === 2, "filterPlanItems --only mismatch");
  const noDocs = filterPlanItems(plan, null, true);
  assert(noDocs.every((it) => !it.doc_only) && noDocs.length < plan.items.length, "filterPlanItems --skip-docs mismatch");
  let threwUnknown = false;
  try { filterPlanItems(plan, ["does-not-exist"], false); } catch { threwUnknown = true; }
  assert(threwUnknown, "filterPlanItems must reject unknown IDs");

  // 3. Camera aim math.
  const aSouth = aim(0, 0, 0, 0, 0, 10);
  assert(Math.abs(aSouth.yaw) < 1e-6 && Math.abs(aSouth.pitch) < 1e-6, "aim south mismatch");
  const aWest = aim(0, 0, 0, -10, 0, 0);
  assert(Math.abs(aWest.yaw - 90) < 1e-6, "aim west mismatch");

  // 4. Strict HTTP/1.1 framing and exact UTF-8 byte Content-Length.
  const req = buildHttpRequest(9999, "tok", "POST", "/config", { key: "k", value: "a\u00b5s" });
  const headStr = req.head.toString("latin1");
  assert(headStr.includes("POST /config HTTP/1.1\r\n"), "missing HTTP/1.1 CRLF request line");
  assert(headStr.includes(`Content-Length: ${req.payload.length}\r\n`), "Content-Length byte mismatch");
  assert(req.payload.length > JSON.stringify({ key: "k", value: "a\u00b5s" }).length, "UTF-8 byte length check");
  assert(headStr.endsWith("\r\n\r\n"), "missing CRLF terminator");

  // 5. Chunked decoder.
  const chunked = Buffer.from("5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n", "ascii");
  assert(new TextDecoder().decode(decodeChunked(chunked)) === "hello world", "decodeChunked mismatch");

  // 6. Crop and ffmpeg arg builders.
  assert(validateCrop("640:360:100:50", "t")?.w === 640, "validateCrop valid mismatch");
  let threwCrop = false;
  try { validateCrop("bad", "t"); } catch { threwCrop = true; }
  assert(threwCrop, "validateCrop must reject invalid crop");
  const vp9 = buildVp9Args(["-i", "in.mkv"], "out.webm", 30, 29, plan.codec, "640:360:0:0");
  assert(vp9.includes("libvpx-vp9") && vp9.includes("-an") && vp9.includes("crop=640:360:0:0"), "buildVp9Args mismatch");

  // 7. Synthetic MVID1 (raw + RLE) -> lossless MKV -> VP9 WebM + WebP -> ffprobe roundtrip.
  const ffVer = runCmd(["ffmpeg", "-version"]);
  if (ffVer.exitCode === 0) {
    const td = join(tmpdir(), `marrow-site-media-selftest-${process.pid}-${Date.now()}`);
    mkdirSync(td, { recursive: true });
    try {
      for (const rle of [false, true]) {
        const tag = rle ? "rle" : "raw";
        const mvid = join(td, `${tag}.mvid`);
        const mkv = join(td, `${tag}.mkv`);
        const webm = join(td, `${tag}.webm`);
        const webp = join(td, `${tag}.webp`);
        writeSyntheticMvid(mvid, 32, 16, 30, 4, rle);
        const dec = await decodeMvidToLosslessMkv(mvid, mkv);
        assert(dec.decoded === 4 && dec.w === 32 && dec.h === 16, `mvid ${tag} decode mismatch`);
        const enc = runCmd(buildVp9Args(["-i", mkv], webm, 30, 29, plan.codec, null));
        assert(enc.exitCode === 0, `vp9 ${tag} encode failed: ${enc.stderr}`);
        const vp = probeMedia(webm, true);
        assert(
          vp.codec === "vp9" && vp.pixFmt === "yuv420p" && vp.width === 32 && vp.height === 16 &&
          vp.frames === 4 && vp.audioStreams === 0,
          `vp9 ${tag} probe mismatch: ${JSON.stringify(vp)}`,
        );
        const wp = encodeWebpBounded(mkv, webp, 86, 6, null, 204800, 2);
        assert(wp.bytes > 0, `webp ${tag} empty`);
        const ip = probeMedia(webp, false);
        assert(ip.codec === "webp" && ip.width === 32 && ip.height === 16, `webp ${tag} probe mismatch`);
      }
      console.log("  ffmpeg + MVID1 (raw + RLE) + VP9 + WebP + ffprobe roundtrip: OK");
    } finally {
      rmSync(td, { recursive: true, force: true });
    }
  } else {
    console.log("  ffmpeg not found on PATH; skipped binary MVID/VP9 roundtrip");
  }

  console.log(`SELF-TEST PASSED (${plan.items.length} items, ${Object.keys(plan.stages).length} stages, ${plan.docs_copies.length} docs copies)`);
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) { printHelp(); return; }
  if (args.selfTest) { await runSelfTest(args.planPath); return; }

  const plan = loadPlan(args.planPath);

  if (args.verifyPlan) {
    const cmds = collectPlanCommands(plan);
    const outputCount =
      plan.items.reduce((n, it) => n + (it.kind === "video" ? 2 : 1), 0) + plan.docs_copies.length;
    console.log(
      `PLAN OK: ${plan.items.length} items, ${Object.keys(plan.stages).length} stages, ` +
        `${cmds.length} commands verified (0 forbidden / quoted /summon), ` +
        `${outputCount} output paths verified (all safe relative), ` +
        `${plan.docs_copies.length} docs copies`,
    );
    return;
  }

  if (args.list) {
    for (const it of plan.items) {
      if (it.kind === "still") {
        console.log(`${it.id.padEnd(30)} still  ${it.session.padEnd(8)} ${it.out}${it.doc_only ? "  [doc]" : ""}`);
      } else {
        const tf = it.segments.reduce((s, g) => s + g.frames, 0);
        const sess = [...new Set(it.segments.map((g) => g.session))].join("+");
        console.log(`${it.id.padEnd(30)} video  ${sess.padEnd(8)} ${it.out} (${tf}f @ ${it.fps ?? plan.fps}fps) + ${it.poster}`);
      }
    }
    console.log(`\nDocs copies (${plan.docs_copies.length}):`);
    for (const dc of plan.docs_copies) console.log(`  ${dc.from} -> ${dc.to} (${dc.source_id})`);
    return;
  }

  if (!args.all && args.only === null && !args.dryRun) {
    throw new Error("Specify --all, --only <ids>, --list, --verify-plan, --dry-run, or --self-test.");
  }

  const selected = filterPlanItems(plan, args.only, args.skipDocs);
  if (selected.length === 0) throw new Error("No items selected.");

  const outDir = resolveOutDir(plan, args.outDir);
  const workDir = args.workDir ?? join(tmpdir(), `marrow-site-media-${process.pid}-${Date.now()}`);
  const rawDir = join(workDir, "raw");

  // Schedule stills first (so vitals runs before any ffmpeg video decode), then video segments.
  const tasksBySession: Record<SessionName, SessionTask[]> = { ember: [], laserio: [] };
  const rawStillMap = new Map<string, string>();
  const rawSegMap = new Map<string, string>();

  for (const it of selected) {
    if (it.kind === "still") {
      const rawPng = join(rawDir, `${it.id}.png`);
      rawStillMap.set(it.id, rawPng);
      tasksBySession[it.session].push({ kind: "still", item: it, rawPng });
    }
  }
  for (const it of selected) {
    if (it.kind === "video") {
      for (const seg of it.segments) {
        const key = `${it.id}::${seg.id}`;
        const rawMkv = join(rawDir, `${it.id}_${seg.id}.mkv`);
        rawSegMap.set(key, rawMkv);
        tasksBySession[seg.session].push({ kind: "segment", item: it, seg, rawMkv });
      }
    }
  }

  const neededSessions = new Set<SessionName>();
  if (tasksBySession.ember.length > 0) neededSessions.add("ember");
  if (tasksBySession.laserio.length > 0) neededSessions.add("laserio");

  const activeDocsCopies = args.skipDocs
    ? []
    : plan.docs_copies.filter((dc) => selected.some((it) => it.id === dc.source_id));

  if (args.dryRun) {
    console.log(`DRY RUN: ${selected.length} item(s), outDir=${outDir}`);
    for (const s of ["ember", "laserio"] as SessionName[]) {
      if (tasksBySession[s].length === 0) continue;
      console.log(`  session ${s} (${plan.sessions[s].clot}):`);
      for (const t of tasksBySession[s]) {
        if (t.kind === "still") console.log(`    still   ${t.item.id} -> ${t.item.out}`);
        else console.log(`    segment ${t.item.id}.${t.seg.id} (${t.seg.frames}f)`);
      }
    }
    if (activeDocsCopies.length > 0) {
      console.log(`  docs copies: ${activeDocsCopies.length}`);
      for (const dc of activeDocsCopies) console.log(`    ${dc.from} -> ${dc.to}`);
    }
    return;
  }

  mkdirSync(outDir, { recursive: true });
  mkdirSync(rawDir, { recursive: true });

  const agentCore = isAgentCoreEnabled({ agentCore: args.agentCore });
  const bins = resolveBins(plan, neededSessions, args.binDir, args.rebuildClots, workDir, agentCore);
  const sessionReports: SessionResult[] = [];
  const resolveSessionAudioWav = (sess: SessionName): string | null => {
    if (args.recordAudio === true) return join(workDir, `audio-${sess}.wav`);
    if (typeof args.recordAudio === "string" && args.recordAudio.length > 0) {
      if (neededSessions.size <= 1) return args.recordAudio;
      return args.recordAudio.endsWith(".wav")
        ? `${args.recordAudio.slice(0, -4)}-${sess}.wav`
        : `${args.recordAudio}-${sess}.wav`;
    }
    return null;
  };

  try {
    for (const sess of ["ember", "laserio"] as SessionName[]) {
      if (tasksBySession[sess].length === 0) continue;
      sessionReports.push(
        await runSession(plan, sess, bins, tasksBySession[sess], workDir, args.keepRaw, {
          agentCore,
          mvmapPath: args.mvmapPath,
          mcptPath: args.mcptPath,
          audioWav: resolveSessionAudioWav(sess),
        }),
      );
    }

    // Encode stills and videos after Minecraft exits so CPU encoding never affects frame pacing.
    const outputs: Array<{ rel: string; kind: string; probe: ProbeSummary; note: string }> = [];

    console.log("\n=== Encoding WebP stills ===");
    for (const it of selected) {
      if (it.kind !== "still") continue;
      const rawPng = rawStillMap.get(it.id)!;
      const dst = join(outDir, it.out);
      const q = it.webp_quality ?? plan.codec.webp_quality;
      const cl = it.webp_compression_level ?? plan.codec.webp_compression_level;
      const maxB = it.max_bytes ?? plan.max_webp_bytes;
      const enc = encodeWebpBounded(rawPng, dst, q, cl, it.crop, maxB);
      const cropDim = validateCrop(it.crop, it.id);
      const expW = cropDim?.w ?? plan.width;
      const expH = cropDim?.h ?? plan.height;
      const probe = probeMedia(dst, false);
      if (probe.codec !== "webp" || probe.width !== expW || probe.height !== expH) {
        throw new Error(`Probe mismatch on ${it.out}: ${JSON.stringify(probe)}`);
      }
      outputs.push({ rel: it.out, kind: "webp", probe, note: `q=${enc.quality}` });
      console.log(`  WEBP ${it.out.padEnd(48)} ${(probe.bytes / 1024).toFixed(1).padStart(6)} KiB  ${probe.width}x${probe.height}  q=${enc.quality}`);
      if (!args.keepRaw) rmSync(rawPng, { force: true });
    }

    console.log("\n=== Encoding VP9 WebM videos & posters ===");
    for (const it of selected) {
      if (it.kind !== "video") continue;
      const dstWebm = join(outDir, it.out);
      const dstPoster = join(outDir, it.poster);
      mkdirSync(dirname(dstWebm), { recursive: true });
      mkdirSync(dirname(dstPoster), { recursive: true });
      const fps = it.fps ?? plan.fps;
      const totalFrames = it.segments.reduce((s, g) => s + g.frames, 0);
      const cropDim = validateCrop(it.crop, it.id);
      const expW = cropDim?.w ?? plan.width;
      const expH = cropDim?.h ?? plan.height;

      let inputArgs: string[];
      if (it.segments.length === 1) {
        const mkv = rawSegMap.get(`${it.id}::${it.segments[0]!.id}`)!;
        inputArgs = ["-i", mkv];
      } else {
        const listPath = join(rawDir, `${it.id}_concat.txt`);
        const lines = it.segments.map((seg) => {
          const mkv = rawSegMap.get(`${it.id}::${seg.id}`)!.replace(/\\/g, "/");
          return `file '${mkv}'`;
        });
        writeFileSync(listPath, lines.join("\n") + "\n", "utf8");
        inputArgs = ["-f", "concat", "-safe", "0", "-i", listPath];
      }

      let usedCrf = it.crf ?? plan.codec.crf;
      let r = runCmd(buildVp9Args(inputArgs, dstWebm, fps, usedCrf, plan.codec, it.crop));
      if (r.exitCode !== 0) throw new Error(`VP9 encode failed for ${it.out}: ${r.stderr}`);
      let sz = statSync(dstWebm).size;
      if (it.fallback_crf !== undefined && it.crf_max_bytes !== undefined && sz >= it.crf_max_bytes) {
        console.log(`  ${it.out} at crf=${usedCrf} is ${(sz / 1024).toFixed(1)} KiB (>= ${(it.crf_max_bytes / 1024).toFixed(0)} KiB); retrying crf=${it.fallback_crf}`);
        usedCrf = it.fallback_crf;
        r = runCmd(buildVp9Args(inputArgs, dstWebm, fps, usedCrf, plan.codec, it.crop));
        if (r.exitCode !== 0) throw new Error(`VP9 retry encode failed for ${it.out}: ${r.stderr}`);
        sz = statSync(dstWebm).size;
      }
      const maxB = it.max_bytes ?? plan.max_webm_bytes;
      if (sz >= maxB) {
        throw new Error(`WebM ${it.out} is ${sz} B, exceeding limit ${maxB} B`);
      }

      const vp = probeMedia(dstWebm, true);
      if (
        vp.codec !== "vp9" ||
        vp.pixFmt !== plan.codec.pix_fmt ||
        vp.width !== expW ||
        vp.height !== expH ||
        vp.frames !== totalFrames ||
        vp.audioStreams !== 0 ||
        !vp.fps.startsWith(`${fps}/`)
      ) {
        throw new Error(`Probe mismatch on ${it.out}: ${JSON.stringify(vp)} (expected ${expW}x${expH} ${totalFrames}f @ ${fps}fps)`);
      }
      outputs.push({ rel: it.out, kind: "webm", probe: vp, note: `crf=${usedCrf}` });
      console.log(
        `  WEBM ${it.out.padEnd(48)} ${(vp.bytes / 1024).toFixed(1).padStart(6)} KiB  ${vp.width}x${vp.height}  ${vp.frames}f  ${vp.fps}  crf=${usedCrf}`,
      );

      // Extract crisp poster directly from the matching lossless segment MKV.
      const { seg, localFrame } = locatePosterSegment(it);
      const posterMkv = rawSegMap.get(`${it.id}::${seg.id}`)!;
      const pEnc = encodeWebpBounded(
        posterMkv,
        dstPoster,
        plan.codec.webp_quality,
        plan.codec.webp_compression_level,
        it.crop,
        plan.max_webp_bytes,
        localFrame,
      );
      const pp = probeMedia(dstPoster, false);
      if (pp.codec !== "webp" || pp.width !== expW || pp.height !== expH) {
        throw new Error(`Probe mismatch on ${it.poster}: ${JSON.stringify(pp)}`);
      }
      outputs.push({ rel: it.poster, kind: "webp", probe: pp, note: `poster f=${it.poster_frame} q=${pEnc.quality}` });
      console.log(
        `  WEBP ${it.poster.padEnd(48)} ${(pp.bytes / 1024).toFixed(1).padStart(6)} KiB  ${pp.width}x${pp.height}  f=${it.poster_frame} q=${pEnc.quality}`,
      );

      if (args.stripsDir && it.strip_frames && it.strip_frames.length > 0) {
        makeContactStrip(dstWebm, it.strip_frames, join(args.stripsDir, `${it.id}_strip.png`), 4);
      }

      if (!args.keepRaw) {
        for (const s of it.segments) rmSync(rawSegMap.get(`${it.id}::${s.id}`)!, { force: true });
      }
    }

    if (activeDocsCopies.length > 0) {
      console.log("\n=== Writing docs copies ===");
      for (const dc of activeDocsCopies) {
        const src = join(outDir, dc.from);
        const dst = join(outDir, dc.to);
        if (!existsSync(src)) throw new Error(`Missing docs copy source: ${src}`);
        mkdirSync(dirname(dst), { recursive: true });
        copyFileSync(src, dst);
        console.log(`  COPY ${dc.from} -> ${dc.to} (${statSync(dst).size} B)`);
      }
    }

    if (args.reportPath) {
      mkdirSync(dirname(args.reportPath), { recursive: true });
      writeFileSync(
        args.reportPath,
        JSON.stringify({ outDir, bins, sessions: sessionReports, outputs, docsCopies: activeDocsCopies }, null, 2),
        "utf8",
      );
      console.log(`\nWrote report: ${args.reportPath}`);
    }

    console.log(`\nDone. Generated ${outputs.length} primary file(s) and ${activeDocsCopies.length} docs copy/copies in ${outDir}`);
  } finally {
    if (!args.keepRaw) {
      rmSync(rawDir, { recursive: true, force: true });
      if (!args.workDir && args.recordAudio !== true) {
        rmSync(workDir, { recursive: true, force: true });
      }
    }
  }
}

if (import.meta.main) {
  main().catch((e) => {
    console.error("FATAL:", e);
    process.exit(1);
  });
}
