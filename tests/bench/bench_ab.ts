#!/usr/bin/env bun
/**
 * Marrow Strict 3-Machine (adais, blade, air) A/B Performance-Parity Runner
 *
 * Implements the Section 4 & Section 6 benchmark protocol from
 * `site/docs/specs/PERF_PARITY_PLAN.md` across:
 *   - Minecraft 1.21.1: Arms A-F (Vanilla, Marrow bare, Marrow + Vessel,
 *     NeoForge + 4 perf mods, plus shaded Bloodstream vs Iris)
 *   - Minecraft 26.1.2: Arms G-H (Marrow + Vessel vs Fabric + Distantly Optimized subset)
 *   - Minecraft 1.7.10: Arms I-K (Vanilla, Marrow + Vessel [BLK-009], GTNH Angelica)
 *
 * Honesty & safety guarantees:
 *   - Strictly read-only on PrismLauncher and `bench/`.
 *   - Copies `blood_bench` into a fresh isolated temp `--gameDir` per trial.
 *   - Always forces `ALSOFT_DRIVERS=null` plus silent `options.txt` keys.
 *   - Kills ONLY its own spawned `proc.pid` and deletes the temp `--gameDir` in `finally`.
 *   - Never fabricates benchmark numbers: unmeasured cells remain strictly `null`.
 *
 * Usage:
 *   bun tests/bench/bench_ab.ts --list-arms [--json]
 *   bun tests/bench/bench_ab.ts --dry-run --arm <A..K> --machine <adais|blade|air> [--width 1920 --height 1080] [--json]
 *   bun tests/bench/bench_ab.ts --check-idle [--sample-ms 5000] [--max-cpu 10] [--max-gpu 5] [--strict] [--json]
 *   bun tests/bench/bench_ab.ts --summarize <receipt.json> [--all]
 *   bun tests/bench/bench_ab.ts --self-test
 *   bun tests/bench/bench_ab.ts --run --arms A,B,C,D --runs 3 --out <receipt.json> [options]
 */

import {
  copyFileSync,
  existsSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  realpathSync,
  renameSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { createConnection } from "node:net";
import { cpus, freemem, homedir, hostname, tmpdir, totalmem } from "node:os";
import path, { basename, delimiter, dirname, isAbsolute, join, relative, resolve } from "node:path";
import { deflateSync, inflateRawSync, inflateSync } from "node:zlib";

export const SCHEMA_VERSION = "marrow.ab_receipt/1" as const;

export type MachineId = "adais" | "blade" | "air";
export type ArmId = "A" | "B" | "C" | "D" | "E" | "F" | "G" | "H" | "I" | "J" | "K";
export type McVersion = "1.21.1" | "26.1.2" | "1.7.10";
export type GcMode = "g1" | "zgc";
export type ReceiptStatus = "pending" | "complete" | "invalid" | "blocked";

export const ALL_MACHINES: readonly MachineId[] = ["adais", "blade", "air"] as const;
export const ALL_ARMS: readonly ArmId[] = ["A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K"] as const;

export const PROTOCOL_DEFAULTS = {
  world: "blood_bench",
  camera: [16.5, 84.0, -95.5, -88.0, 5.0] as const,
  world_time_ticks: 4500,
  render_distance: 12,
  simulation_distance: 12,
  warmup_frames: 120,
  measured_frames: 300,
  runs_per_cell: 3,
  interleaved: true,
  audio_driver: "null" as const,
  hide_hud: true,
  hide_hand: true,
  heap_mb: 4096,
  gc: "g1" as GcMode,
} as const;

// Matches mods/vessel/marrow.blood deps (10 real Vessel modules).
export const VESSEL_PERF_SUITE: readonly string[] = [
  "ferrite",
  "dynamicfps",
  "badopt",
  "c2me",
  "perf_terrain",
  "perf_batch",
  "hudcache",
  "entitycull",
  "perf_startup",
  "perf_sim",
] as const;

export const SHADER_PACKS_BLOODSTREAM: readonly string[] = [
  "Complementary Reimagined",
  "BSL",
  "MakeUp Ultra Fast",
] as const;

export const SHADER_PACKS_IRIS: readonly string[] = [
  "ComplementaryReimagined_r5.7.1.zip",
  "BSL_v10.1.1.zip",
  "MakeUp-UltraFast-9.4c.zip",
] as const;

export const EXPECTED_MOD_SHA256_PREFIXES: Readonly<Record<string, string>> = {
  "sodium-neoforge-0.6.13+mc1.21.1.jar": "7acd7af2ef75ec88",
  "ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar": "9fbb8dce1bb72fea",
  "ferritecore-7.0.3-neoforge.jar": "d87ea28262715ebf",
  "modernfix-neoforge-5.26.1+mc1.21.1.jar": "4b0b0f3681325559",
  "iris-neoforge-1.8.12+mc1.21.1.jar": "3e3f94d2d5cdcb81",
  "sodium-fabric-0.8.12+mc26.1.2.jar": "e084c5c3c520dc07",
  "ferritecore-9.0.0-fabric.jar": "213966c72ed967ac",
  "lithium-fabric-0.24.5+mc26.1.2.jar": "54a52c4e6a47ee29",
  "entityculling-fabric-1.10.2-mc26.1.jar": "0ef04e1e2468128c",
  "c2me-fabric-mc26.1.2-0.4.0-alpha.0.4.jar": "6f5cd09738ffcb9b",
  "sodium-extra-fabric-0.8.7+mc26.1.1.jar": "ba7787879e9154a1",
  "zfastnoise-1.0.34+26.1.2.jar": "318c1f6771bfcf98",
  "lwjgl3ify-3.0.39.jar": "c120ef93dfda5bd5",
  "gtnhlib-0.11.54.jar": "61340948f200ce52",
  "angelica-2.2.36.jar": "003748117bc1100b",
  "archaicfix-0.8.0.jar": "15d0de52361ab200",
  "hodgepodge-2.7.219.jar": "0bf958115463c984",
};

export const DATA_VERSIONS: Readonly<Record<McVersion, number | null>> = {
  "1.21.1": 3955,
  "26.1.2": 4790,
  "1.7.10": null,
};

export const ASSET_INDEXES: Readonly<Record<McVersion, string>> = {
  "1.21.1": "17",
  "26.1.2": "30",
  "1.7.10": "1.7.10",
};

export const CANONICAL_OPTIONS_REQUIRED_KEYS: readonly string[] = [
  "version",
  "enableVsync",
  "maxFps",
  "fullscreen",
  "overrideWidth",
  "overrideHeight",
  "renderDistance",
  "simulationDistance",
  "entityDistanceScaling",
  "guiScale",
  "fov",
  "graphicsMode",
  "ao",
  "clouds",
  "particles",
  "mipmapLevels",
  "biomeBlendRadius",
  "entityShadows",
  "pauseOnLostFocus",
  "fboEnable",
  "soundCategory_master",
  "soundCategory_music",
  "tutorialStep",
  "narrator",
  "onboardAccessibility",
  "inactivityFpsLimit",
] as const;

export const MEDIAN_METRIC_KEYS = [
  "avg_fps",
  "median_fps",
  "p1_low_fps",
  "p5_low_fps",
  "p95_low_fps",
  "p1_ms",
  "p5_ms",
  "p50_ms",
  "p95_ms",
  "p99_ms",
  "rss_mb_steady",
  "rss_mb_peak",
  "cold_startup_ms",
  "world_join_ms",
  "draw_calls_per_frame",
  "native_active",
  "verify_mae_vs_arm_a",
] as const;

const REQUIRED_SCHEMA_MEDIAN_KEYS = MEDIAN_METRIC_KEYS.filter((k) => k !== "draw_calls_per_frame");

const SCRIPT_DIR = resolve(import.meta.dir ?? dirname(resolve(import.meta.path)));
const REPO_ROOT = resolve(SCRIPT_DIR, "..", "..");
export const DEFAULT_RECEIPT_PATH = join(SCRIPT_DIR, "receipts", "vessel_ab_parity.json");

const IS_WIN = process.platform === "win32";
const IS_DARWIN = process.platform === "darwin";
const ENV_PRISM_OVERRIDE = process.env.MARROW_PRISM_DIR || process.env.PRISM_ROOT || "";
const WIN_APPDATA = IS_WIN
  ? process.env.APPDATA || path.win32.join(homedir(), "AppData", "Roaming")
  : "C:\\Users\\Default\\AppData\\Roaming";
const WIN_TEMP = IS_WIN ? process.env.TEMP || process.env.TMP || tmpdir() : "C:\\Windows\\Temp";
const WIN_REPO = IS_WIN ? process.env.MARROW_REPO_ROOT || REPO_ROOT : "C:\\src\\blood-shaders";
const WIN_PRISM = IS_WIN && ENV_PRISM_OVERRIDE ? ENV_PRISM_OVERRIDE : path.win32.join(WIN_APPDATA, "PrismLauncher");
const MAC_HOME = IS_DARWIN ? process.env.HOME || homedir() : "/Users/hona";
const MAC_TEMP = (IS_DARWIN ? process.env.TMPDIR || tmpdir() : "/tmp").replace(/\/+$/, "") || "/tmp";
const MAC_REPO = IS_DARWIN
  ? process.env.MARROW_REPO_ROOT || REPO_ROOT
  : process.env.MARROW_AIR_REPO_ROOT || path.posix.join(MAC_HOME, "repos", "blood-shaders");
const MAC_PRISM =
  IS_DARWIN && ENV_PRISM_OVERRIDE
    ? ENV_PRISM_OVERRIDE
    : path.posix.join(MAC_HOME, "Library", "Application Support", "PrismLauncher");

export const HOMEBREW_JAVA25_MAC = "/opt/homebrew/opt/openjdk@25/bin/java";

export interface MachineProfile {
  machine: MachineId;
  platform: "win32" | "darwin";
  arch: "x64" | "arm64";
  osLabel: string;
  gpuLabel: string;
  glVersion: string | null;
  javaVersion: string | null;
  prismRoot: string;
  tempRoot: string;
  benchRoot: string;
  repoRoot: string;
  defaultResolutions: readonly string[];
  cooldownSec: number;
  fanless: boolean;
  nativeLibName: string;
  javaExeName: string;
  cpSep: ";" | ":";
  notes: string;
}

export const MACHINE_PROFILES: Readonly<Record<MachineId, MachineProfile>> = {
  adais: {
    machine: "adais",
    platform: "win32",
    arch: "x64",
    osLabel: "Windows 11 x86_64",
    gpuLabel: "NVIDIA GeForce RTX 5070 Ti",
    glVersion: "4.6.0 NVIDIA 617.42",
    javaVersion: "25.0.1+8-LTS",
    prismRoot: WIN_PRISM,
    tempRoot: path.win32.join(WIN_TEMP, "opencode", "marrow-ab"),
    benchRoot: path.win32.join(WIN_REPO, "bench"),
    repoRoot: WIN_REPO,
    defaultResolutions: ["1920x1080", "3440x1440"],
    cooldownSec: 0,
    fanless: false,
    nativeLibName: "marrow.dll",
    javaExeName: "java.exe",
    cpSep: ";",
    notes: "Primary desktop GPU host; use fullscreen or exact borderless at 3440x1440 to avoid titlebar clamp.",
  },
  blade: {
    machine: "blade",
    platform: "win32",
    arch: "x64",
    osLabel: "Windows 11 x86_64",
    gpuLabel: "NVIDIA GeForce RTX 3080 Ti Laptop",
    glVersion: null,
    javaVersion: null,
    prismRoot: WIN_PRISM,
    tempRoot: path.win32.join(WIN_TEMP, "opencode", "marrow-ab"),
    benchRoot: path.win32.join(WIN_REPO, "bench"),
    repoRoot: WIN_REPO,
    defaultResolutions: ["1920x1080"],
    cooldownSec: 0,
    fanless: false,
    nativeLibName: "marrow.dll",
    javaExeName: "java.exe",
    cpSep: ";",
    notes: "Headless Windows laptop worker (RTX 3080 Ti Laptop); keep chat/notification apps stopped during runs.",
  },
  air: {
    machine: "air",
    platform: "darwin",
    arch: "arm64",
    osLabel: "macOS 27.0.1 arm64",
    gpuLabel: "Apple M4 (10-core GPU, fanless)",
    glVersion: "Apple OpenGL 4.1-over-Metal",
    javaVersion: null,
    prismRoot: MAC_PRISM,
    tempRoot: path.posix.join(MAC_TEMP, "opencode", "marrow-ab"),
    benchRoot: path.posix.join(MAC_REPO, "bench"),
    repoRoot: MAC_REPO,
    defaultResolutions: ["1920x1080"],
    cooldownSec: 180,
    fanless: true,
    nativeLibName: "libmarrow.dylib",
    javaExeName: "java",
    cpSep: ":",
    notes: "Fanless Apple Silicon host; requires >= 180 s cooldown and Nominal thermal pressure between trials.",
  },
};

export interface ModPatternReq {
  label: string;
  pattern: RegExp;
}

export interface ArmSpec {
  id: ArmId;
  mcVersion: McVersion;
  label: string;
  shortLabel: string;
  loader: string;
  gc: GcMode;
  world: string;
  driver: "marrow" | "probe";
  requiresNativeActive: boolean;
  marrowPerfEnabled: boolean;
  marrowBloodstream: boolean;
  lwjglVersion: string;
  javaSlot: "java25" | "java21" | "java8";
  shaderPacks: readonly string[];
  modSourceSubdir: string | null;
  requiredMods: readonly string[];
  requiredModPatterns: readonly ModPatternReq[];
  forbiddenModPatterns: readonly RegExp[];
  perfSuite: readonly string[];
  targetMachines: readonly MachineId[];
  blocker: string | null;
  purpose: string;
}

const NEOFORGE_4_MODS = [
  "sodium-neoforge-0.6.13+mc1.21.1.jar",
  "ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar",
  "ferritecore-7.0.3-neoforge.jar",
  "modernfix-neoforge-5.26.1+mc1.21.1.jar",
] as const;

export const ARMS: Readonly<Record<ArmId, ArmSpec>> = {
  A: {
    id: "A",
    mcVersion: "1.21.1",
    label: "Vanilla",
    shortLabel: "Vanilla",
    loader: "vanilla",
    gc: "g1",
    world: "blood_bench",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^marrow.*\.jar$/i, /^bloodstream.*\.jar$/i],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "True zero-mod 1.21.1 vanilla floor (+ bench-probe.jar timer only).",
  },
  B: {
    id: "B",
    mcVersion: "1.21.1",
    label: "Marrow (bare)",
    shortLabel: "Marrow (bare)",
    loader: "marrow-standalone",
    gc: "g1",
    world: "blood_bench",
    driver: "marrow",
    requiresNativeActive: true,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^sodium.*\.jar$/i, /^bloodstream.*\.jar$/i],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Proves standalone Marrow loader overhead vs Arm A (target: within <= 2%).",
  },
  C: {
    id: "C",
    mcVersion: "1.21.1",
    label: "Marrow + Vessel",
    shortLabel: "Marrow + Vessel",
    loader: "marrow-standalone",
    gc: "g1",
    world: "blood_bench",
    driver: "marrow",
    requiresNativeActive: true,
    marrowPerfEnabled: true,
    marrowBloodstream: false,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^sodium.*\.jar$/i, /^neoforge.*\.jar$/i],
    perfSuite: VESSEL_PERF_SUITE,
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Standalone Marrow 1.21.1 + 10-mod Vessel perf suite (target: >= 0.95x Arm D FPS).",
  },
  D: {
    id: "D",
    mcVersion: "1.21.1",
    label: "NeoForge + Sodium + ImmediatelyFast + FerriteCore + ModernFix",
    shortLabel: "NeoForge + Sodium",
    loader: "neoforge-21.1.250",
    gc: "g1",
    world: "blood_bench",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.3.3",
    javaSlot: "java21",
    shaderPacks: [],
    modSourceSubdir: "instances/Bloodstream 1.21.1/minecraft/mods",
    requiredMods: NEOFORGE_4_MODS,
    requiredModPatterns: [],
    forbiddenModPatterns: [/^bloodstream.*\.jar$/i, /^iris.*\.jar$/i],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Competitor 4-mod 1.21.1 baseline (no Bloodstream, no Iris).",
  },
  E: {
    id: "E",
    mcVersion: "1.21.1",
    label: "Marrow + Vessel + Bloodstream",
    shortLabel: "Marrow + Vessel + BS",
    loader: "marrow-standalone",
    gc: "g1",
    world: "blood_bench",
    driver: "marrow",
    requiresNativeActive: true,
    marrowPerfEnabled: true,
    marrowBloodstream: true,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: SHADER_PACKS_BLOODSTREAM,
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^iris.*\.jar$/i, /^sodium.*\.jar$/i],
    perfSuite: VESSEL_PERF_SUITE,
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Standalone Marrow 1.21.1 + Vessel + Bloodstream across 3 shader packs (target: >= 1.5x Arm F).",
  },
  F: {
    id: "F",
    mcVersion: "1.21.1",
    label: "NeoForge + Sodium + ImmediatelyFast + FerriteCore + ModernFix + Iris",
    shortLabel: "NeoForge + Sodium + Iris",
    loader: "neoforge-21.1.250",
    gc: "g1",
    world: "blood_bench",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.3.3",
    javaSlot: "java21",
    shaderPacks: SHADER_PACKS_IRIS,
    modSourceSubdir: "instances/Bloodstream 1.21.1/minecraft/mods",
    requiredMods: [...NEOFORGE_4_MODS, "iris-neoforge-1.8.12+mc1.21.1.jar"],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^bloodstream.*\.jar$/i],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Competitor 1.21.1 shaded baseline with Iris 1.8.12 (no Bloodstream).",
  },
  G: {
    id: "G",
    mcVersion: "26.1.2",
    label: "Marrow + Vessel",
    shortLabel: "Marrow + Vessel",
    loader: "marrow-standalone",
    gc: "zgc",
    world: "blood_bench_26_1_2",
    driver: "marrow",
    requiresNativeActive: true,
    marrowPerfEnabled: true,
    marrowBloodstream: false,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^fabric.*\.jar$/i, /^sodium.*\.jar$/i],
    perfSuite: VESSEL_PERF_SUITE,
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Standalone Marrow 26.1.2 + Vessel perf suite baseline (ZGC).",
  },
  H: {
    id: "H",
    mcVersion: "26.1.2",
    label: "Fabric + Distantly Optimized perf subset",
    shortLabel: "Fabric + Sodium",
    loader: "fabric-0.19.3",
    gc: "zgc",
    world: "blood_bench_26_1_2",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.4.1",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: "instances/Distantly Optimized/minecraft/mods",
    requiredMods: [
      "sodium-fabric-0.8.12+mc26.1.2.jar",
      "ferritecore-9.0.0-fabric.jar",
      "lithium-fabric-0.24.5+mc26.1.2.jar",
      "entityculling-fabric-1.10.2-mc26.1.jar",
      "c2me-fabric-mc26.1.2-0.4.0-alpha.0.4.jar",
      "sodium-extra-fabric-0.8.7+mc26.1.1.jar",
      "zfastnoise-1.0.34+26.1.2.jar",
    ],
    requiredModPatterns: [{ label: "fabric-api", pattern: /^fabric-api.*\.jar$/i }],
    forbiddenModPatterns: [
      /^distanthorizons.*\.jar$/i,
      /^dynamic-fps.*\.jar$/i,
      /^voicechat.*\.jar$/i,
      /^continuity.*\.jar$/i,
    ],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Competitor 26.1.2 Fabric perf subset (excludes Distant Horizons, Dynamic FPS, voicechat, continuity).",
  },
  I: {
    id: "I",
    mcVersion: "1.7.10",
    label: "Vanilla",
    shortLabel: "Vanilla",
    loader: "vanilla",
    gc: "g1",
    world: "blood_bench_1_7_10",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "2.9.4-nightly-20150209",
    javaSlot: "java8",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^forge.*\.jar$/i, /^lwjgl3ify.*\.jar$/i],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "True zero-mod 1.7.10 vanilla display-list floor (+ minimal Java 8 bench-probe.jar).",
  },
  J: {
    id: "J",
    mcVersion: "1.7.10",
    label: "Marrow + Vessel",
    shortLabel: "Marrow + Vessel",
    loader: "marrow-standalone",
    gc: "g1",
    world: "blood_bench_1_7_10",
    driver: "marrow",
    requiresNativeActive: true,
    marrowPerfEnabled: true,
    marrowBloodstream: false,
    lwjglVersion: "2.9.4-nightly-20150209",
    javaSlot: "java8",
    shaderPacks: [],
    modSourceSubdir: null,
    requiredMods: [],
    requiredModPatterns: [],
    forbiddenModPatterns: [/^forge.*\.jar$/i, /^lwjgl3ify.*\.jar$/i, /^.*unimixins.*\.jar$/i, /^angelica.*\.jar$/i],
    perfSuite: VESSEL_PERF_SUITE,
    targetMachines: ALL_MACHINES,
    blocker: "BLK-009",
    purpose: "Standalone Marrow 1.7.10 + Vessel perf suite (zero Forge, zero LWJGL3ify; gated on BLK-009).",
  },
  K: {
    id: "K",
    mcVersion: "1.7.10",
    label: "GTNH Angelica",
    shortLabel: "GTNH Angelica",
    loader: "forge-10.13.4.1614",
    gc: "g1",
    world: "blood_bench_1_7_10",
    driver: "probe",
    requiresNativeActive: false,
    marrowPerfEnabled: false,
    marrowBloodstream: false,
    lwjglVersion: "3.4.3",
    javaSlot: "java25",
    shaderPacks: [],
    modSourceSubdir: "instances/IE-Expert-GTNH/.minecraft/mods",
    requiredMods: [
      "lwjgl3ify-3.0.39.jar",
      "gtnhlib-0.11.54.jar",
      "angelica-2.2.36.jar",
      "archaicfix-0.8.0.jar",
      "hodgepodge-2.7.219.jar",
    ],
    requiredModPatterns: [{ label: "UniMixins 0.3.1", pattern: /^.*unimixins.*\.jar$/i }],
    forbiddenModPatterns: [],
    perfSuite: [],
    targetMachines: ALL_MACHINES,
    blocker: null,
    purpose: "Competitor 1.7.10 GTNH Angelica 2.2.36 minimal perf subset (hudCachingActive=false).",
  },
};

export interface ProtocolSpec {
  world: string;
  camera: [number, number, number, number, number];
  world_time_ticks: number;
  render_distance: number;
  simulation_distance: number;
  warmup_frames: number;
  measured_frames: number;
  runs_per_cell: number;
  interleaved: boolean;
  audio_driver: string;
  hide_hud: boolean;
  hide_hand: boolean;
  heap_mb: number;
  gc: GcMode;
}

export interface HostInfo {
  machine: string;
  os: string | null;
  gpu: string | null;
  gl_version: string | null;
  java_version: string | null;
  cpu?: string | null;
  logical_cores?: number | null;
  memory_mb?: number | null;
  blood_version?: string | null;
  fanless?: boolean;
  cooldown_sec?: number;
  probed?: boolean;
}

export interface MedianMetrics {
  avg_fps: number | null;
  median_fps: number | null;
  p1_low_fps: number | null;
  p5_low_fps: number | null;
  p95_low_fps: number | null;
  p1_ms: number | null;
  p5_ms: number | null;
  p50_ms: number | null;
  p95_ms: number | null;
  p99_ms: number | null;
  rss_mb_steady: number | null;
  rss_mb_peak: number | null;
  cold_startup_ms: number | null;
  world_join_ms: number | null;
  draw_calls_per_frame?: number | null;
  native_active: boolean | null;
  verify_mae_vs_arm_a: number | null;
}

export interface TrialRecord {
  trial_index: number;
  schedule_index: number;
  status: "ok" | "invalid" | "error";
  error?: string | null;
  actual_gl_res: string | null;
  frame_count: number;
  avg_fps: number | null;
  median_fps: number | null;
  p1_low_fps: number | null;
  p5_low_fps: number | null;
  p95_low_fps: number | null;
  p1_ms: number | null;
  p5_ms: number | null;
  p50_ms: number | null;
  p95_ms: number | null;
  p99_ms: number | null;
  rss_mb_steady: number | null;
  rss_mb_peak: number | null;
  cold_startup_ms: number | null;
  world_join_ms: number | null;
  draw_calls_per_frame: number | null;
  native_active: boolean | null;
  gl_vendor?: string | null;
  gl_renderer?: string | null;
  gl_version?: string | null;
  verify_png_written?: boolean;
  verify_png_sha256: string | null;
  verify_png_path?: string | null;
  verify_mae_vs_arm_a: number | null;
  verify_rgb_mae_vs_arm_a?: number | null;
  verify_rgba_mae_vs_arm_a?: number | null;
  arm_java_version?: string | null;
  arm_lwjgl_version?: string | null;
  hud_hidden?: boolean | null;
  hand_hidden?: boolean | null;
  idle_cpu_pct: number | null;
  idle_gpu_pct: number | null;
  thermal_pressure: string | null;
  elapsed_ms: number;
}

export interface ArmReceiptEntry {
  arm: ArmId;
  machine: MachineId;
  label: string;
  short_label?: string;
  mc_version: McVersion;
  loader: string;
  world?: string;
  gc?: GcMode;
  heap_mb?: number;
  shader_pack: string | null;
  requested_res: string;
  actual_gl_res: string | null;
  status: ReceiptStatus;
  blocker?: string | null;
  mods_sha256: Record<string, string>;
  expected_mods?: string[];
  median: MedianMetrics;
  trials: TrialRecord[];
}

export interface AbReceipt {
  schema_version: typeof SCHEMA_VERSION;
  generated_at: string;
  repo_head: string;
  repo_dirty: boolean;
  status: ReceiptStatus;
  notes?: string[];
  protocol: ProtocolSpec;
  host: HostInfo;
  hosts?: Record<string, HostInfo>;
  arms: ArmReceiptEntry[];
}

export interface TrialScheduleItem {
  scheduleIndex: number;
  trialIndex: number;
  arm: ArmId;
  resolution: string;
  width: number;
  height: number;
  shaderPack: string | null;
  tag: string;
}

export interface FrameStats {
  count: number;
  avg_fps: number;
  median_fps: number;
  p1_low_fps: number;
  p5_low_fps: number;
  p95_low_fps: number;
  p1_ms: number;
  p5_ms: number;
  p50_ms: number;
  p95_ms: number;
  p99_ms: number;
}

export interface IdleSample {
  sample_ms: number;
  cpu_busy_pct: number;
  max_cpu_pct: number;
  ram_total_mb: number;
  ram_used_mb: number;
  ram_free_mb: number;
  ram_used_pct: number;
  gpu_util_pct: number | null;
  gpu_temp_c: number | null;
  gpu_clock_mhz: number | null;
  max_gpu_pct: number;
  thermal_pressure: string | null;
  conflicting_processes: string[];
  warnings: string[];
  ok: boolean;
}

export interface LaunchPlan {
  machine: MachineId;
  arm: ArmId;
  mcVersion: McVersion;
  label: string;
  loader: string;
  shaderPack: string | null;
  width: number;
  height: number;
  logicalWidth: number;
  logicalHeight: number;
  displayScale: number;
  fullscreen: boolean;
  renderDistance: number;
  simulationDistance: number;
  warmupFrames: number;
  measuredFrames: number;
  heapMb: number;
  gc: GcMode;
  worldName: string;
  worldSource: string;
  shaderpacksDir: string;
  prismRoot: string;
  tempRoot: string;
  gameDir: string;
  nativesDir: string;
  assetsDir: string;
  assetIndex: string;
  javaSlot: ArmSpec["javaSlot"];
  lwjglVersion: string;
  javaExe: string;
  jvmArgs: string[];
  classpath: string[];
  nativeJars: string[];
  missingJars: string[];
  mainClass: string;
  gameArgs: string[];
  env: Record<string, string>;
  optionsTxt: string;
  fmlToml: string | null;
  bloodstreamPackIndex: number;
  marrowBcfg: string;
  stagedMods: { name: string; sourcePath: string | null; expectedSha256Prefix: string | null }[];
  forbiddenModPatterns: string[];
  command: string[];
  commandString: string;
  cooldownSec: number;
  requiresNativeActive: boolean;
  remotePlan: boolean;
  warnings: string[];
}

export function emptyMedian(): MedianMetrics {
  return {
    avg_fps: null,
    median_fps: null,
    p1_low_fps: null,
    p5_low_fps: null,
    p95_low_fps: null,
    p1_ms: null,
    p5_ms: null,
    p50_ms: null,
    p95_ms: null,
    p99_ms: null,
    rss_mb_steady: null,
    rss_mb_peak: null,
    cold_startup_ms: null,
    world_join_ms: null,
    draw_calls_per_frame: null,
    native_active: null,
    verify_mae_vs_arm_a: null,
  };
}

export function parseResolution(raw: string): { width: number; height: number; key: string } {
  const m = /^(\d{2,5})x(\d{2,5})$/i.exec(raw.trim());
  if (!m) throw new Error(`Invalid resolution "${raw}" (expected WxH, e.g. 1920x1080)`);
  const width = Number(m[1]);
  const height = Number(m[2]);
  if (!Number.isInteger(width) || !Number.isInteger(height) || width < 320 || height < 240 || width > 15360 || height > 8640) {
    throw new Error(`Resolution out of supported range: ${raw}`);
  }
  return { width, height, key: `${width}x${height}` };
}

export function parseArmId(raw: string): ArmId {
  const up = raw.trim().toUpperCase();
  if ((ALL_ARMS as readonly string[]).includes(up)) return up as ArmId;
  throw new Error(`Unknown arm "${raw}" (expected one of: ${ALL_ARMS.join(", ")})`);
}

export function parseMachineId(raw: string): MachineId {
  const low = raw.trim().toLowerCase();
  if ((ALL_MACHINES as readonly string[]).includes(low)) return low as MachineId;
  throw new Error(`Unknown machine "${raw}" (expected one of: ${ALL_MACHINES.join(", ")})`);
}

export function detectLocalMachine(rawHostname: string = hostname()): MachineId | null {
  const h = rawHostname
    .trim()
    .toLowerCase()
    .replace(/\.$/, "")
    .replace(/\.(localdomain|local)$/, "");
  if (h.includes("adais")) return "adais";
  if (h.includes("blade")) return "blade";
  if (h === "air" || h.includes("macbook-air") || h.endsWith("-air")) return "air";
  return null;
}

/** Exact nearest-rank percentile on a pre-sorted ascending array of finite numbers. */
export function nearestRank(sorted: readonly number[], pct: number): number {
  if (sorted.length === 0) throw new Error("Cannot compute percentile of empty sample");
  if (!Number.isFinite(pct) || pct < 0 || pct > 100) throw new Error(`Invalid percentile: ${pct}`);
  if (pct === 0) return sorted[0]!;
  const rank = Math.ceil((pct / 100) * sorted.length);
  const idx = Math.min(sorted.length - 1, Math.max(0, rank - 1));
  return sorted[idx]!;
}

/** Exact median of finite numbers (average of middle two for even length, exact middle for odd). */
export function medianOf(values: readonly number[]): number {
  if (values.length === 0) throw new Error("Cannot compute median of empty array");
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  if (sorted.length % 2 === 1) return sorted[mid]!;
  return (sorted[mid - 1]! + sorted[mid]!) / 2;
}

/** Compute Section 4.1.6 exact nearest-rank frame statistics from raw nanosecond deltas. */
export function computeFrameStats(frameDeltasNs: readonly number[]): FrameStats {
  if (frameDeltasNs.length === 0) throw new Error("frameDeltasNs must be non-empty");
  const sorted = [...frameDeltasNs];
  let sumNs = 0;
  for (let i = 0; i < sorted.length; i++) {
    const v = sorted[i]!;
    if (!Number.isFinite(v) || v <= 0) {
      throw new Error(`Invalid frame delta at index ${i}: ${v}`);
    }
    sumNs += v;
  }
  sorted.sort((a, b) => a - b);

  const p1Ns = nearestRank(sorted, 1);
  const p5Ns = nearestRank(sorted, 5);
  const p50Ns = nearestRank(sorted, 50);
  const p95Ns = nearestRank(sorted, 95);
  const p99Ns = nearestRank(sorted, 99);
  const meanNs = sumNs / sorted.length;

  return {
    count: sorted.length,
    avg_fps: 1e9 / meanNs,
    median_fps: 1e9 / p50Ns,
    p1_low_fps: 1e9 / p99Ns,
    p5_low_fps: 1e9 / p95Ns,
    p95_low_fps: 1e9 / p5Ns,
    p1_ms: p1Ns / 1e6,
    p5_ms: p5Ns / 1e6,
    p50_ms: p50Ns / 1e6,
    p95_ms: p95Ns / 1e6,
    p99_ms: p99Ns / 1e6,
  };
}

/** Aggregate valid trials into a per-arm MedianMetrics record. */
export function aggregateTrials(trials: readonly TrialRecord[], requiresNativeActive: boolean): MedianMetrics {
  const ok = trials.filter((t) => t.status === "ok");
  if (ok.length === 0) return emptyMedian();

  const medField = (pick: (t: TrialRecord) => number | null): number | null => {
    const vals = ok.map(pick).filter((v): v is number => typeof v === "number" && Number.isFinite(v));
    if (vals.length === 0) return null;
    return Number(medianOf(vals).toFixed(4));
  };

  let nativeActive: boolean | null = null;
  if (requiresNativeActive) {
    nativeActive = ok.every((t) => t.native_active === true);
  }

  return {
    avg_fps: medField((t) => t.avg_fps),
    median_fps: medField((t) => t.median_fps),
    p1_low_fps: medField((t) => t.p1_low_fps),
    p5_low_fps: medField((t) => t.p5_low_fps),
    p95_low_fps: medField((t) => t.p95_low_fps),
    p1_ms: medField((t) => t.p1_ms),
    p5_ms: medField((t) => t.p5_ms),
    p50_ms: medField((t) => t.p50_ms),
    p95_ms: medField((t) => t.p95_ms),
    p99_ms: medField((t) => t.p99_ms),
    rss_mb_steady: medField((t) => t.rss_mb_steady),
    rss_mb_peak: medField((t) => t.rss_mb_peak),
    cold_startup_ms: medField((t) => t.cold_startup_ms),
    world_join_ms: medField((t) => t.world_join_ms),
    draw_calls_per_frame: medField((t) => t.draw_calls_per_frame),
    native_active: nativeActive,
    verify_mae_vs_arm_a: medField((t) => t.verify_mae_vs_arm_a),
  };
}

/** Build the interleaved trial schedule: for trial in 0..runs, for res, for arm, for pack. */
export function buildInterleavedSchedule(
  arms: readonly ArmId[],
  resolutions: readonly string[],
  runs: number,
  packFilter?: string | null
): TrialScheduleItem[] {
  if (!Number.isInteger(runs) || runs < 1 || runs > 100) {
    throw new Error(`Invalid runs count: ${runs} (expected integer 1..100)`);
  }
  const parsedRes = resolutions.map(parseResolution);
  const schedule: TrialScheduleItem[] = [];
  let scheduleIndex = 0;

  for (let trialIndex = 0; trialIndex < runs; trialIndex++) {
    for (const res of parsedRes) {
      for (const arm of arms) {
        const spec = ARMS[arm];
        const packs: (string | null)[] =
          spec.shaderPacks.length === 0
            ? [null]
            : packFilter
              ? spec.shaderPacks.filter((p) => p.toLowerCase().includes(packFilter.toLowerCase()))
              : [...spec.shaderPacks];
        if (spec.shaderPacks.length > 0 && packs.length === 0) {
          throw new Error(`Shader pack filter "${packFilter}" matched no packs for Arm ${arm}`);
        }
        for (const pack of packs) {
          const packSlug = pack ? `-${pack.toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^_|_$/g, "")}` : "";
          schedule.push({
            scheduleIndex: scheduleIndex++,
            trialIndex,
            arm,
            resolution: res.key,
            width: res.width,
            height: res.height,
            shaderPack: pack,
            tag: `t${trialIndex}-${arm}-${res.key}${packSlug}`,
          });
        }
      }
    }
  }
  return schedule;
}

/** Render the canonical Section 6.2 `options.txt` file for a single isolated `--gameDir`. */
export function renderOptionsTxt(opts: {
  mcVersion: McVersion;
  width: number;
  height: number;
  fullscreen: boolean;
  renderDistance?: number;
  simulationDistance?: number;
}): string {
  const rd = opts.renderDistance ?? PROTOCOL_DEFAULTS.render_distance;
  const sd = opts.simulationDistance ?? PROTOCOL_DEFAULTS.simulation_distance;
  const dataVer = DATA_VERSIONS[opts.mcVersion];
  const lines: string[] = [];
  if (dataVer !== null) {
    lines.push(`version:${dataVer}`);
  }
  lines.push(
    "enableVsync:false",
    "maxFps:260",
    `fullscreen:${opts.fullscreen ? "true" : "false"}`,
    `overrideWidth:${opts.width}`,
    `overrideHeight:${opts.height}`,
    `renderDistance:${rd}`,
    `simulationDistance:${sd}`,
    "entityDistanceScaling:1.0",
    "guiScale:2",
    "fov:0.0",
    "graphicsMode:1",
    "ao:true",
    'clouds:"true"',
    "particles:0",
    "mipmapLevels:4",
    "biomeBlendRadius:2",
    "entityShadows:true",
    "pauseOnLostFocus:false",
    "fboEnable:true",
    "soundCategory_master:0.0",
    "soundCategory_music:0.0",
    "tutorialStep:none",
    "narrator:0"
  );
  if (opts.mcVersion !== "1.7.10") {
    lines.push("onboardAccessibility:false", 'inactivityFpsLimit:"minimized"');
  }
  lines.push("");
  return lines.join("\n");
}

export const WINDOWS_DGPU_SHIM_MCCOMPAT = "0x800000001" as const;

export interface BuildTrialEnvOptions {
  platform?: NodeJS.Platform;
  noDgpu?: boolean;
}

/**
 * Build the trial environment, unconditionally forcing `ALSOFT_DRIVERS=null`.
 * On `win32`, sets `SHIM_MCCOMPAT=0x800000001` when unset (unless `noDgpu` is true)
 * so Optimus laptops bind the discrete GPU without registry edits.
 */
export function buildTrialEnv(
  baseEnv: Record<string, string | undefined> = {},
  opts: BuildTrialEnvOptions = {}
): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [k, v] of Object.entries(baseEnv)) {
    if (typeof v === "string") out[k] = v;
  }
  out.ALSOFT_DRIVERS = "null";
  out.MARROW_BENCH_AB = "1";
  const plat = opts.platform ?? process.platform;
  if (plat === "win32" && !opts.noDgpu) {
    const existingKey = Object.keys(out).find((k) => k.toLowerCase() === "shim_mccompat");
    if (!existingKey || out[existingKey] === "") {
      out[existingKey ?? "SHIM_MCCOMPAT"] = WINDOWS_DGPU_SHIM_MCCOMPAT;
    }
  }
  return out;
}

function normPath(raw: string, platform: "win32" | "darwin" | "linux"): string {
  if (raw.includes("\0")) throw new Error("Path contains NUL byte");
  const mod = platform === "win32" ? path.win32 : path.posix;
  const resolved = mod.resolve(raw);
  return platform === "win32" ? resolved.toLowerCase() : resolved;
}

function isSameOrInside(
  candidate: string,
  root: string,
  platform: "win32" | "darwin" | "linux"
): boolean {
  const mod = platform === "win32" ? path.win32 : path.posix;
  const c = normPath(candidate, platform);
  const r = normPath(root, platform);
  if (c === r) return true;
  const rel = mod.relative(r, c);
  return rel !== "" && !rel.startsWith("..") && !mod.isAbsolute(rel);
}

/** Validate that a staged `--gameDir` is strictly inside `tempRoot` and never inside protected trees. */
export function assertSafeIsolatedGameDir(
  gameDir: string,
  tempRoot: string,
  protectedRoots: readonly string[],
  platform: "win32" | "darwin" | "linux" = process.platform === "win32" ? "win32" : "darwin"
): void {
  if (!gameDir || !tempRoot) throw new Error("gameDir and tempRoot must be non-empty");
  if (gameDir.includes("\0") || tempRoot.includes("\0")) {
    throw new Error("Path contains NUL byte");
  }
  const mod = platform === "win32" ? path.win32 : path.posix;
  const normTemp = normPath(tempRoot, platform);
  const tempParsed = mod.parse(normTemp);
  if (tempParsed.root === normTemp) {
    throw new Error(`Refusing to use filesystem root as tempRoot: ${tempRoot}`);
  }
  const normGame = normPath(gameDir, platform);
  const gameParsed = mod.parse(normGame);
  if (gameParsed.root === normGame) {
    throw new Error(`Refusing to use filesystem root as gameDir: ${gameDir}`);
  }
  if (normGame === normTemp || !isSameOrInside(normGame, normTemp, platform)) {
    throw new Error(`Unsafe gameDir "${gameDir}": must be strictly inside tempRoot "${tempRoot}"`);
  }
  for (const prot of protectedRoots) {
    if (!prot) continue;
    if (isSameOrInside(normGame, prot, platform)) {
      throw new Error(`Unsafe gameDir "${gameDir}": overlaps protected directory "${prot}"`);
    }
  }
}

export function assertSafeWorldName(name: string): void {
  if (!name || name.length > 128) throw new Error(`Invalid world name length: "${name}"`);
  if (!/^[A-Za-z0-9._-]+$/.test(name) || name === "." || name === "..") {
    throw new Error(`Unsafe world name: "${name}"`);
  }
}

export function assertNoForbiddenMods(arm: ArmId, filenames: readonly string[]): void {
  const spec = ARMS[arm];
  for (const file of filenames) {
    const name = basename(file);
    for (const pat of spec.forbiddenModPatterns) {
      if (pat.test(name)) {
        throw new Error(`Arm ${arm} forbids mod "${name}" (matched ${pat.toString()})`);
      }
    }
  }
}

function pJoin(platform: "win32" | "darwin", ...parts: string[]): string {
  return platform === "win32" ? path.win32.join(...parts) : path.posix.join(...parts);
}

function quoteArg(arg: string, platform: "win32" | "darwin"): string {
  if (/^[A-Za-z0-9_./:=+\\-]+$/.test(arg)) return arg;
  if (platform === "win32") {
    return `"${arg.replace(/"/g, '\\"')}"`;
  }
  return `'${arg.replace(/'/g, "'\\''")}'`;
}

const BLOODSTREAM_PACK_INDICES: Readonly<Record<string, number>> = {
  off: 0,
  "0": 0,
  "complementary reimagined": 1,
  "complementary shaders - reimagined": 1,
  "complementary-reimagined": 1,
  "complementary unbound": 2,
  "complementary shaders - unbound": 2,
  "complementary-unbound": 2,
  bsl: 3,
  "bsl shaders": 3,
  "bsl-shaders": 3,
  "makeup ultra fast": 7,
  "makeup - ultra fast": 7,
  "makeup-ultra-fast": 7,
};

export function resolveBloodstreamPackIndex(packName: string | null): number {
  if (!packName) return 0;
  const trimmed = packName.trim();
  if (!trimmed) return 0;
  const lower = trimmed.toLowerCase();
  const mapped = BLOODSTREAM_PACK_INDICES[lower];
  if (mapped !== undefined) return mapped;
  if (/^\d+$/.test(trimmed)) {
    const n = Number.parseInt(trimmed, 10);
    if (n >= 0 && n <= 30) return n;
  }
  throw new Error(`Unknown Bloodstream pack name/index: "${packName}"`);
}

/**
 * Render `<gameDir>/config/marrow.bcfg` consumed by `packages/runtime/state.blood`
 * (`bloodstream.decode_config`). Routes `-Dmarrow.perf.enabled`,
 * `-Dmarrow.bloodstream.enabled`, and `-Dmarrow.bloodstream.pack` into `marrow.bcfg`
 * until `marrow_set_config` system-property forwarding lands.
 * Unshaded arms explicitly write `active_pack=0` and `bloodstream.pack=0` (off)
 * because `mods/bloodstream` defaults to preset 1 when no config file exists.
 */
export function renderMarrowBcfg(opts: {
  perfEnabled: boolean;
  bloodstreamEnabled: boolean;
  shaderPack: string | null;
}): string {
  const packIdx = opts.bloodstreamEnabled ? resolveBloodstreamPackIndex(opts.shaderPack) : 0;
  const packLabel = opts.bloodstreamEnabled && opts.shaderPack ? opts.shaderPack : "off";
  return [
    "# Generated by tests/bench/bench_ab.ts for <gameDir>/config/marrow.bcfg.",
    "# Runtime reads active_pack via bloodstream.decode_config; -Dmarrow.* JVM properties",
    "# are not yet forwarded via marrow_set_config. active_pack=0 disables Bloodstream.",
    `# requested_pack=${packLabel}`,
    `active_pack=${packIdx}`,
    `bloodstream.enabled=${opts.bloodstreamEnabled ? "true" : "false"}`,
    `bloodstream.pack=${packIdx}`,
    `marrow.perf.enabled=${opts.perfEnabled ? "true" : "false"}`,
    "marrow.perf.idle=false",
    "",
  ].join("\n");
}

/** Ensure NeoForge `config/fml.toml` sets top-level `earlyWindowControl = false`. */
export function ensureFmlEarlyWindowDisabled(existing: string | null | undefined): string {
  const target = "earlyWindowControl = false";
  if (!existing || existing.trim().length === 0) {
    return `${target}\n`;
  }
  const eol = existing.includes("\r\n") ? "\r\n" : "\n";
  const lines = existing.split(/\r?\n/);
  while (lines.length > 0 && lines[lines.length - 1] === "") {
    lines.pop();
  }
  let replaced = false;
  let firstTableIdx = lines.length;
  let inTopLevel = true;
  for (let i = 0; i < lines.length; i++) {
    const trimmed = lines[i]!.trim();
    if (inTopLevel && trimmed.startsWith("[")) {
      inTopLevel = false;
      firstTableIdx = i;
    }
    if (inTopLevel && /^earlyWindowControl\s*=/.test(trimmed)) {
      lines[i] = target;
      replaced = true;
    }
  }
  if (!replaced) {
    lines.splice(firstTableIdx, 0, target);
  }
  return lines.join(eol) + eol;
}

export interface RuntimeOverride {
  javaSlot?: ArmSpec["javaSlot"];
  lwjglVersion?: string;
}

/**
 * Align Arm A (vanilla 1.21.1) with NeoForge 1.21.1 (Arm D/F: Java 21 + LWJGL 3.3.3)
 * when paired without Marrow 1.21.1 arms (B/C/E) and when the runtime is available locally.
 */
export function resolvePairedRuntimeOverrides(
  arms: readonly ArmId[],
  available: { hasJava21: boolean; hasLwjgl333: boolean },
  explicitJava: boolean
): { overrides: Partial<Record<ArmId, RuntimeOverride>>; notes: string[] } {
  const set = new Set(arms);
  if (!set.has("A") || (!set.has("D") && !set.has("F")) || set.has("B") || set.has("C") || set.has("E")) {
    return { overrides: {}, notes: [] };
  }
  const ov: RuntimeOverride = {};
  const notes: string[] = [];
  if (explicitJava) {
    notes.push("Explicit --java supplied; skipped automatic Java 21 pairing between Arm A and Arm D/F.");
  } else if (available.hasJava21) {
    ov.javaSlot = "java21";
  } else {
    notes.push("Could not auto-match Arm A to Java 21 (java-runtime-delta not installed).");
  }
  if (available.hasLwjgl333) {
    ov.lwjglVersion = "3.3.3";
  } else {
    notes.push("Could not auto-match Arm A to LWJGL 3.3.3 (org.lwjgl3/3.3.3.json not installed).");
  }
  if (ov.javaSlot || ov.lwjglVersion) {
    const parts: string[] = [];
    if (ov.javaSlot) parts.push("Java 21 (java-runtime-delta)");
    if (ov.lwjglVersion) parts.push(`LWJGL ${ov.lwjglVersion}`);
    notes.push(`Matched Arm A (vanilla 1.21.1) to ${parts.join(" and ")} to align with paired NeoForge 21.1.250 arm(s) D/F.`);
    return { overrides: { A: ov }, notes };
  }
  return { overrides: {}, notes };
}

/** Detect same-machine, same-MC-version Java or LWJGL version mismatches across arm entries. */
export function detectRuntimeMismatches(entries: readonly ArmReceiptEntry[]): string[] {
  const groups = new Map<string, ArmReceiptEntry[]>();
  for (const e of entries) {
    const key = `${e.machine}|${e.mc_version}`;
    const list = groups.get(key) ?? [];
    list.push(e);
    groups.set(key, list);
  }
  const warnings: string[] = [];
  for (const [key, list] of groups.entries()) {
    if (list.length < 2) continue;
    const [machine, mcVersion] = key.split("|");
    const javaByArm = new Map<string, Set<string>>();
    const lwjglByArm = new Map<string, Set<string>>();
    const allJava = new Set<string>();
    const allLwjgl = new Set<string>();
    for (const e of list) {
      for (const t of e.trials) {
        if (typeof t.arm_java_version === "string" && t.arm_java_version.length > 0) {
          const s = javaByArm.get(e.arm) ?? new Set<string>();
          s.add(t.arm_java_version);
          javaByArm.set(e.arm, s);
          allJava.add(t.arm_java_version);
        }
        if (typeof t.arm_lwjgl_version === "string" && t.arm_lwjgl_version.length > 0) {
          const s = lwjglByArm.get(e.arm) ?? new Set<string>();
          s.add(t.arm_lwjgl_version);
          lwjglByArm.set(e.arm, s);
          allLwjgl.add(t.arm_lwjgl_version);
        }
      }
    }
    const diffs: string[] = [];
    if (allJava.size > 1) {
      const desc = [...javaByArm.entries()]
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([arm, vals]) => `Arm ${arm}: ${[...vals].sort().join("/")}`)
        .join(", ");
      diffs.push(`Java differs (${desc})`);
    }
    if (allLwjgl.size > 1) {
      const desc = [...lwjglByArm.entries()]
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([arm, vals]) => `Arm ${arm}: ${[...vals].sort().join("/")}`)
        .join(", ");
      diffs.push(`LWJGL differs (${desc})`);
    }
    if (diffs.length > 0) {
      warnings.push(`Runtime mismatch on ${mcVersion} (${machine}): ${diffs.join("; ")}.`);
    }
  }
  return warnings;
}

export interface ProbeTrialMetadata {
  gl_vendor: string | null;
  gl_renderer: string | null;
  gl_version: string | null;
  verify_png_written: boolean;
  verify_png_sha256: string | null;
  hud_hidden: boolean | null;
  hand_hidden: boolean | null;
}

/** Extract preserved GL, verify-PNG, and HUD/hand metadata from a BenchProbe `trial.json` object. */
export function extractProbeTrialMetadata(probe: Record<string, unknown>): ProbeTrialMetadata {
  const optStr = (v: unknown): string | null => (typeof v === "string" ? v : null);
  const optBool = (v: unknown): boolean | null => (typeof v === "boolean" ? v : null);
  return {
    gl_vendor: optStr(probe.gl_vendor),
    gl_renderer: optStr(probe.gl_renderer),
    gl_version: optStr(probe.gl_version),
    verify_png_written: probe.verify_png_written === true,
    verify_png_sha256: optStr(probe.verify_png_sha256),
    hud_hidden: optBool(probe.hud_hidden),
    hand_hidden: optBool(probe.hand_hidden),
  };
}

const javaVersionCache = new Map<string, string | null>();

function probeJavaVersion(javaExe: string): string | null {
  if (javaVersionCache.has(javaExe)) return javaVersionCache.get(javaExe) ?? null;
  let version: string | null = null;
  try {
    const r = Bun.spawnSync([javaExe, "-version"], { stdout: "pipe", stderr: "pipe" });
    const out = (r.stderr.toString("utf8") || r.stdout.toString("utf8")).trim();
    const m = /version\s+"([^"]+)"/.exec(out);
    if (m) version = m[1]!;
  } catch (err) {
    console.warn(`[bench-ab] WARN: Failed to probe java version for ${javaExe}: ${err instanceof Error ? err.message : String(err)}`);
  }
  javaVersionCache.set(javaExe, version);
  return version;
}

function javaPathForSlot(
  profile: MachineProfile,
  slot: "java25" | "java21" | "java8",
  explicit?: string | null,
  prismRootOverride?: string
): string {
  if (explicit) return explicit;
  const prismRoot = prismRootOverride ?? profile.prismRoot;
  const runtimeDir =
    slot === "java25" ? "java-runtime-epsilon" : slot === "java21" ? "java-runtime-delta" : "java-runtime-alpha";
  if (profile.platform === "darwin") {
    const prismJava = pJoin("darwin", prismRoot, "java", runtimeDir, "jre.bundle", "Contents", "Home", "bin", "java");
    if (process.platform === "darwin") {
      if (existsSync(prismJava)) return prismJava;
      if (slot === "java25") {
        if (existsSync(HOMEBREW_JAVA25_MAC)) return HOMEBREW_JAVA25_MAC;
        if (process.env.JAVA_HOME) {
          const homeJava = pJoin("darwin", process.env.JAVA_HOME, "bin", "java");
          if (existsSync(homeJava)) return homeJava;
        }
      }
    }
    return prismJava;
  }
  return pJoin("win32", prismRoot, "java", runtimeDir, "bin", "java.exe");
}

export interface PrismRule {
  action?: string;
  os?: { name?: string; arch?: string };
}

interface PrismLibrary {
  name?: string;
  rules?: PrismRule[];
  downloads?: {
    artifact?: { path?: string; size?: number; url?: string };
    classifiers?: Record<string, { path?: string; size?: number; url?: string }>;
  };
  natives?: Record<string, string>;
}

interface PrismMeta {
  version?: string;
  mainClass?: string;
  assetIndex?: { id?: string };
  mainJar?: PrismLibrary;
  libraries?: PrismLibrary[];
}

function profileOsNames(profile: Pick<MachineProfile, "platform" | "arch">): readonly string[] {
  if (profile.platform === "darwin") {
    return profile.arch === "arm64" ? ["osx", "osx-arm64"] : ["osx", "osx-x64"];
  }
  return profile.arch === "arm64" ? ["windows", "windows-arm64"] : ["windows", "windows-x64"];
}

export function ruleAllowsProfile(
  rules: PrismRule[] | undefined,
  profile: Pick<MachineProfile, "platform" | "arch">
): boolean {
  if (!rules || rules.length === 0) return true;
  const osNames = profileOsNames(profile);
  const archNames = profile.arch === "arm64" ? ["arm64", "aarch64"] : ["x86_64", "amd64", "x64"];
  let allowed = false;
  for (const r of rules) {
    let matches = true;
    if (r.os?.name && !osNames.includes(r.os.name.toLowerCase())) matches = false;
    if (matches && r.os?.arch && !archNames.includes(r.os.arch.toLowerCase())) matches = false;
    if (matches) allowed = r.action === "allow";
  }
  return allowed;
}

function isWrongArchNative(text: string, profile: Pick<MachineProfile, "platform" | "arch">): boolean {
  const low = text.toLowerCase();
  if (profile.platform === "win32") {
    if (low.includes("natives-linux") || low.includes("natives-macos") || low.includes("natives-osx")) return true;
    if (profile.arch === "arm64") {
      if (low.includes("natives-windows") && !low.includes("arm64")) return true;
    } else if (low.includes("natives-windows-x86") || low.includes("natives-windows-arm64")) {
      return true;
    }
  } else {
    if (low.includes("natives-linux") || low.includes("natives-windows")) return true;
    if (profile.arch === "arm64") {
      if ((low.includes("natives-macos") || low.includes("natives-osx")) && !low.includes("arm64")) return true;
    } else if (low.includes("natives-macos-arm64") || low.includes("natives-osx-arm64")) {
      return true;
    }
  }
  return false;
}

function isNativeJar(text: string): boolean {
  return /natives-(windows|macos|osx|linux)/i.test(text);
}

function mavenRelPath(coord: string): string {
  let clean = coord;
  let ext = "jar";
  const atIdx = clean.lastIndexOf("@");
  if (atIdx >= 0) {
    ext = clean.slice(atIdx + 1);
    clean = clean.slice(0, atIdx);
  }
  const parts = clean.split(":");
  const grp = (parts[0] ?? "").replace(/\./g, "/");
  const art = parts[1] ?? "";
  const ver = parts[2] ?? "";
  if (parts.length >= 4 && parts[3]) {
    return `${grp}/${art}/${ver}/${art}-${ver}-${parts[3]}.${ext}`;
  }
  return `${grp}/${art}/${ver}/${art}-${ver}.${ext}`;
}

function dedupeKey(lib: PrismLibrary): string | null {
  if (!lib.name) return null;
  const parts = lib.name.split("@")[0]!.split(":");
  if (parts.length < 2) return null;
  return parts.length >= 4 && parts[3] ? `${parts[0]}:${parts[1]}:${parts[3]}` : `${parts[0]}:${parts[1]}`;
}

function readJsonReadOnly<T>(filePath: string): T {
  return JSON.parse(readFileSync(filePath, "utf8")) as T;
}

function mavenRelPathWithClassifier(coord: string, classifier: string): string {
  const atIdx = coord.lastIndexOf("@");
  const clean = atIdx >= 0 ? coord.slice(0, atIdx) : coord;
  const ext = atIdx >= 0 ? coord.slice(atIdx) : "";
  const parts = clean.split(":");
  const base = parts.slice(0, 3).join(":");
  return mavenRelPath(`${base}:${classifier}${ext}`);
}

function collectClasspathLocal(
  prismRoot: string,
  metaFiles: string[],
  profile: Pick<MachineProfile, "platform" | "arch">,
  includeMainJar: boolean
): { classpath: string[]; nativeJars: string[]; missingJars: string[]; mainClass: string | null; assetIndex: string | null } {
  const libsDir = join(prismRoot, "libraries");
  const metaDir = join(prismRoot, "meta");
  const cp: string[] = [];
  const nativeJars: string[] = [];
  const missing: string[] = [];
  const seenKeys = new Set<string>();
  const seenPaths = new Set<string>();
  let mainClass: string | null = null;
  let assetIndex: string | null = null;

  const addFile = (fullPath: string, key: string | null) => {
    const low = fullPath.toLowerCase();
    if (seenPaths.has(low)) return;
    if (key && seenKeys.has(key)) return;
    seenPaths.add(low);
    if (key) seenKeys.add(key);
    if (existsSync(fullPath)) {
      cp.push(fullPath);
      if (isNativeJar(fullPath)) nativeJars.push(fullPath);
    } else {
      missing.push(fullPath);
    }
  };

  for (const relMeta of metaFiles) {
    const metaPath = join(metaDir, ...relMeta.split("/"));
    if (!existsSync(metaPath)) {
      missing.push(metaPath);
      continue;
    }
    const meta = readJsonReadOnly<PrismMeta>(metaPath);
    if (!mainClass && meta.mainClass) mainClass = meta.mainClass;
    if (!assetIndex && meta.assetIndex?.id) assetIndex = meta.assetIndex.id;

    for (const lib of meta.libraries ?? []) {
      if (!ruleAllowsProfile(lib.rules, profile)) continue;
      const ident = lib.downloads?.artifact?.path ?? lib.name ?? "";
      if (isWrongArchNative(ident, profile)) continue;
      const hasNatives = Boolean(lib.natives && Object.keys(lib.natives).length > 0);
      const classifiers = lib.downloads?.classifiers;
      const hasClassifiers = Boolean(classifiers && Object.keys(classifiers).length > 0);
      // PrismLauncher 1.7.10/LWJGL 2 native-only entries omit downloads.artifact (e.g. jinput-platform,
      // twitch-platform) or list only a 22-byte empty zip without .path (lwjgl-platform); do not count
      // the un-classified coordinate as a missing classpath JAR.
      const isNativeOnly = hasNatives
        ? !lib.downloads?.artifact?.path && (lib.downloads?.artifact?.size === undefined || lib.downloads.artifact.size <= 22)
        : hasClassifiers && !lib.downloads?.artifact;
      if (!isNativeOnly) {
        const rel = lib.downloads?.artifact?.path ?? (lib.name ? mavenRelPath(lib.name) : null);
        if (rel) {
          addFile(join(libsDir, ...rel.split("/")), dedupeKey(lib));
        }
      }
      const osKeyOrder =
        profile.platform === "darwin"
          ? profile.arch === "arm64"
            ? ["osx-arm64", "osx"]
            : ["osx-x64", "osx"]
          : profile.arch === "arm64"
            ? ["windows-arm64", "windows"]
            : ["windows-x64", "windows"];
      let classifier: string | undefined;
      for (const k of osKeyOrder) {
        const raw = lib.natives?.[k];
        if (raw) {
          classifier = raw.replace("${arch}", "64");
          break;
        }
      }
      if (classifier) {
        const clsEntry = classifiers?.[classifier];
        const clsPath =
          clsEntry?.path ??
          (lib.name && (clsEntry !== undefined || !classifiers)
            ? mavenRelPathWithClassifier(lib.name, classifier)
            : undefined);
        if (clsPath) {
          addFile(join(libsDir, ...clsPath.split("/")), `${dedupeKey(lib) ?? clsPath}:${classifier}`);
        }
      }
    }

    if (includeMainJar && meta.mainJar) {
      const mjRel = meta.mainJar.downloads?.artifact?.path ?? (meta.mainJar.name ? mavenRelPath(meta.mainJar.name) : null);
      if (mjRel) addFile(join(libsDir, ...mjRel.split("/")), "mainJar");
    }
  }

  return { classpath: cp, nativeJars, missingJars: missing, mainClass, assetIndex };
}

export interface BuildPlanOptions {
  machine: MachineId;
  arm: ArmId;
  width: number;
  height: number;
  displayScale?: number;
  noDgpu?: boolean;
  renderDistance?: number;
  simulationDistance?: number;
  warmupFrames?: number;
  measuredFrames?: number;
  heapMb?: number;
  fullscreen?: boolean;
  shaderPack?: string | null;
  shaderpacksDir?: string | null;
  prismRoot?: string | null;
  tempRoot?: string | null;
  worldSource?: string | null;
  gameDir?: string | null;
  javaSlot?: ArmSpec["javaSlot"] | null;
  lwjglVersion?: string | null;
  javaExe?: string | null;
  marrowDll?: string | null;
  clotPath?: string | null;
  agentJar?: string | null;
  probeJar?: string | null;
}

export function defaultDisplayScale(machine: MachineId): number {
  return machine === "air" ? 2 : 1;
}

function assertSafeShaderPackName(name: string): void {
  if (!name || name.includes("\0") || name.includes("/") || name.includes("\\") || name === "." || name === ".." || name.includes("..")) {
    throw new Error(`Unsafe shader pack filename: ${JSON.stringify(name)}`);
  }
}

export function stageShaderPackIfNeeded(opts: {
  armId: ArmId;
  shaderPack: string | null;
  shaderpacksDir: string;
  gameDir: string;
}): { staged: string | null; warning: string | null } {
  const { armId, shaderPack, shaderpacksDir, gameDir } = opts;
  if (armId !== "F" && armId !== "E") return { staged: null, warning: null };
  if (!shaderPack || !shaderPack.toLowerCase().endsWith(".zip")) {
    return { staged: null, warning: null };
  }
  assertSafeShaderPackName(shaderPack);
  const src = join(shaderpacksDir, shaderPack);
  if (!existsSync(src)) {
    return {
      staged: null,
      warning: `Shader pack archive not found for Arm ${armId}: ${src} (pass --shaderpacks-dir to override)`,
    };
  }
  const dstDir = join(gameDir, "shaderpacks");
  mkdirSync(dstDir, { recursive: true });
  const dst = join(dstDir, shaderPack);
  copyFileSync(src, dst);
  return { staged: dst, warning: null };
}

function defaultMainClassForArm(arm: ArmSpec): string {
  if (arm.loader.startsWith("neoforge")) return "io.github.zekerzhayard.forgewrapper.installer.Main";
  if (arm.loader.startsWith("fabric")) return "net.fabricmc.loader.impl.launch.knot.KnotClient";
  if (arm.loader.startsWith("forge-")) return "io.github.zekerzhayard.forgewrapper.installer.Main";
  return "net.minecraft.client.main.Main";
}

function resolveModSource(
  arm: ArmSpec,
  modName: string,
  prismRoot: string,
  benchRoot: string,
  platform: "win32" | "darwin",
  localCheck: boolean
): string | null {
  const candidates: string[] = [];
  if (arm.modSourceSubdir) {
    candidates.push(pJoin(platform, prismRoot, ...arm.modSourceSubdir.split("/"), modName));
  }
  if (arm.mcVersion === "1.21.1") {
    candidates.push(pJoin(platform, benchRoot, "all-mods", modName));
  }
  if (!localCheck) return candidates[0] ?? null;
  for (const c of candidates) {
    if (existsSync(c)) return c;
  }
  return candidates[0] ?? null;
}

function resolveModPatternSource(
  arm: ArmSpec,
  pat: RegExp,
  prismRoot: string,
  localCheck: boolean
): { name: string; sourcePath: string | null } {
  if (!arm.modSourceSubdir || !localCheck) {
    return { name: `<match:${pat.source}>`, sourcePath: null };
  }
  const dir = join(prismRoot, ...arm.modSourceSubdir.split("/"));
  if (!existsSync(dir)) return { name: `<match:${pat.source}>`, sourcePath: null };
  const matches = readdirSync(dir).filter((f) => pat.test(f)).sort();
  if (matches.length === 0) return { name: `<match:${pat.source}>`, sourcePath: null };
  return { name: matches[0]!, sourcePath: join(dir, matches[0]!) };
}

export function buildLaunchPlan(opts: BuildPlanOptions): LaunchPlan {
  const profile = MACHINE_PROFILES[opts.machine];
  const arm = ARMS[opts.arm];
  const plat = profile.platform;
  const isLocalOs =
    (plat === "win32" && process.platform === "win32") ||
    (plat === "darwin" && process.platform === "darwin");

  const envPrism = process.env.MARROW_PRISM_DIR || process.env.PRISM_ROOT;
  const prismRoot = opts.prismRoot ?? (isLocalOs && envPrism ? envPrism : profile.prismRoot);
  const tempRoot = opts.tempRoot ?? profile.tempRoot;
  const repoRoot = isLocalOs && process.env.MARROW_REPO_ROOT ? process.env.MARROW_REPO_ROOT : profile.repoRoot;
  const benchRoot = isLocalOs && process.env.MARROW_REPO_ROOT ? pJoin(plat, repoRoot, "bench") : profile.benchRoot;
  const detectedLocal = detectLocalMachine();
  const isSameMachine =
    opts.prismRoot !== null && opts.prismRoot !== undefined
      ? isLocalOs
      : isLocalOs && (detectedLocal === null || detectedLocal === opts.machine);
  const localBenchRoot = isSameMachine ? join(REPO_ROOT, "bench") : "";

  const displayScale = opts.displayScale ?? defaultDisplayScale(opts.machine);
  if (!Number.isFinite(displayScale) || displayScale <= 0) {
    throw new Error(`Invalid display scale: ${String(opts.displayScale)} (expected positive number)`);
  }
  const logicalWidth = Math.max(1, Math.round(opts.width / displayScale));
  const logicalHeight = Math.max(1, Math.round(opts.height / displayScale));

  const rd = opts.renderDistance ?? PROTOCOL_DEFAULTS.render_distance;
  const sd = opts.simulationDistance ?? PROTOCOL_DEFAULTS.simulation_distance;
  const warmup = opts.warmupFrames ?? PROTOCOL_DEFAULTS.warmup_frames;
  const frames = opts.measuredFrames ?? PROTOCOL_DEFAULTS.measured_frames;
  const heapMb = opts.heapMb ?? PROTOCOL_DEFAULTS.heap_mb;
  const fullscreen =
    opts.fullscreen !== undefined
      ? opts.fullscreen
      : plat === "win32" && opts.width === 3440 && opts.height === 1440;

  const shaderPack =
    opts.shaderPack !== undefined
      ? opts.shaderPack
      : arm.shaderPacks.length > 0
        ? arm.shaderPacks[0]!
        : null;
  const shaderpacksDir = opts.shaderpacksDir ?? pJoin(plat, benchRoot, "mc-run", "shaderpacks");

  const worldName = arm.world;
  assertSafeWorldName(worldName);

  const defaultWorld = pJoin(plat, benchRoot, "mc-run", "saves", worldName);
  const worldSource = opts.worldSource ?? defaultWorld;

  const runDir = pJoin(plat, tempRoot, "dry-run");
  const gameDir = opts.gameDir ?? pJoin(plat, runDir, `${opts.machine}-${arm.id}-${opts.width}x${opts.height}`);

  const protectedRoots = [prismRoot, benchRoot, profile.repoRoot];
  if (isLocalOs) {
    protectedRoots.push(REPO_ROOT);
    if (localBenchRoot) protectedRoots.push(localBenchRoot);
  }
  assertSafeIsolatedGameDir(gameDir, tempRoot, protectedRoots, plat);

  const nativesDir = pJoin(plat, gameDir, "natives");
  const assetsDir = pJoin(plat, prismRoot, "assets");
  const libsDir = pJoin(plat, prismRoot, "libraries");
  const effectiveJavaSlot = opts.javaSlot ?? arm.javaSlot;
  const effectiveLwjglVersion = opts.lwjglVersion ?? arm.lwjglVersion;
  const javaExe = javaPathForSlot(profile, effectiveJavaSlot, opts.javaExe, prismRoot);

  const defaultAgentJar = pJoin(plat, isSameMachine && existsSync(join(REPO_ROOT, "host", "build", "marrow-agent.jar")) ? REPO_ROOT : repoRoot, "host", "build", "marrow-agent.jar");
  const agentJar = opts.agentJar ?? defaultAgentJar;
  const defaultProbeJar = pJoin(plat, isSameMachine && existsSync(join(REPO_ROOT, "host", "build", "bench-probe.jar")) ? REPO_ROOT : repoRoot, "host", "build", "bench-probe.jar");
  const probeJar = opts.probeJar ?? defaultProbeJar;
  const defaultDll = pJoin(plat, isSameMachine && existsSync(join(REPO_ROOT, "dist", profile.nativeLibName)) ? REPO_ROOT : repoRoot, "dist", profile.nativeLibName);
  const marrowDll = opts.marrowDll ?? defaultDll;
  const defaultClot = pJoin(plat, isSameMachine && existsSync(join(REPO_ROOT, "dist", "pack.clot")) ? REPO_ROOT : repoRoot, "dist", "pack.clot");
  const clotPath = opts.clotPath ?? defaultClot;

  const warnings: string[] = [];
  if (Math.round(logicalWidth * displayScale) !== opts.width || Math.round(logicalHeight * displayScale) !== opts.height) {
    warnings.push(
      `Requested ${opts.width}x${opts.height} is not evenly divisible by display-scale ${displayScale}; rounded logical size to ${logicalWidth}x${logicalHeight}.`
    );
  }
  if (arm.blocker) {
    warnings.push(`Arm ${arm.id} is gated on ${arm.blocker} (pure vanilla 1.7.10 standalone host without Forge/LWJGL3ify).`);
  }
  if (arm.mcVersion === "1.21.1" && arm.loader.startsWith("neoforge")) {
    warnings.push("Arm D/F use Java 21 (java-runtime-delta) for NeoForge 21.1.250; pair with a Java 21 Arm A cross-check if NeoForge does not boot on Java 25.");
  }

  let metaFiles: string[];
  let includeMainJar = true;
  if (arm.loader.startsWith("neoforge")) {
    metaFiles = [`org.lwjgl3/${effectiveLwjglVersion}.json`, "net.neoforged/21.1.250.json", "net.minecraft/1.21.1.json"];
    includeMainJar = false;
  } else if (arm.loader.startsWith("fabric")) {
    metaFiles = [
      `org.lwjgl3/${effectiveLwjglVersion}.json`,
      "net.fabricmc.fabric-loader/0.19.3.json",
      "net.fabricmc.intermediary/26.1.2.json",
      "net.minecraft/26.1.2.json",
    ];
  } else if (arm.loader.startsWith("forge-")) {
    metaFiles = [`org.lwjgl3/${effectiveLwjglVersion}.json`, "net.minecraftforge/10.13.4.1614.json", "net.minecraft/1.7.10.json"];
    includeMainJar = false;
  } else if (arm.mcVersion === "1.7.10") {
    metaFiles = [`org.lwjgl/${effectiveLwjglVersion}.json`, "net.minecraft/1.7.10.json"];
  } else {
    metaFiles = [`org.lwjgl3/${effectiveLwjglVersion}.json`, `net.minecraft/${arm.mcVersion}.json`];
  }

  const localHostMatchesMachine = isSameMachine && existsSync(join(prismRoot, "meta"));
  let classpath: string[] = [];
  let nativeJars: string[] = [];
  let missingJars: string[] = [];
  let mainClass = defaultMainClassForArm(arm);
  let assetIndex = ASSET_INDEXES[arm.mcVersion];

  if (localHostMatchesMachine) {
    const collected = collectClasspathLocal(prismRoot, metaFiles, profile, includeMainJar);
    classpath = collected.classpath;
    nativeJars = collected.nativeJars;
    missingJars = collected.missingJars;
    if (arm.loader === "vanilla" || arm.loader === "marrow-standalone" || arm.loader.startsWith("fabric")) {
      mainClass = collected.mainClass ?? mainClass;
    }
    assetIndex = collected.assetIndex ?? assetIndex;
  } else {
    classpath = metaFiles.map((m) => pJoin(plat, prismRoot, "libraries", `<resolved-from:${m}>`));
    warnings.push(`Remote/offline plan for "${opts.machine}": classpath entries reflect PrismLauncher meta files without local filesystem access.`);
  }

  const gcFlag = arm.gc === "zgc" ? "-XX:+UseZGC" : "-XX:+UseG1GC";
  const jvmArgs: string[] = [
    `-Xms${heapMb}M`,
    `-Xmx${heapMb}M`,
    gcFlag,
    `-Djava.library.path=${nativesDir}`,
    `-Dorg.lwjgl.librarypath=${nativesDir}`,
  ];
  if (plat === "darwin") {
    jvmArgs.push("-XstartOnFirstThread");
  }

  const bloodstreamPackIndex = arm.marrowBloodstream ? resolveBloodstreamPackIndex(shaderPack) : 0;
  const marrowBcfg = renderMarrowBcfg({
    perfEnabled: arm.marrowPerfEnabled,
    bloodstreamEnabled: arm.marrowBloodstream,
    shaderPack,
  });

  if (arm.driver === "marrow") {
    jvmArgs.push(`-javaagent:${agentJar}`);
    if (effectiveJavaSlot !== "java8") {
      jvmArgs.push("--enable-native-access=ALL-UNNAMED");
    }
    // Note: -Dmarrow.perf.enabled, -Dmarrow.bloodstream.enabled, and -Dmarrow.bloodstream.pack
    // are not yet forwarded by host via marrow_set_config; bench_ab writes the equivalent
    // settings into <gameDir>/config/marrow.bcfg (which runtime reads at boot).
    jvmArgs.push(
      `-Dmarrow.gamedir=${gameDir}`,
      "-Dmarrow.agent=true",
      `-Dmarrow.perf.enabled=${arm.marrowPerfEnabled ? "true" : "false"}`,
      "-Dmarrow.perf.idle=false",
      `-Dmarrow.bloodstream.enabled=${arm.marrowBloodstream ? "true" : "false"}`,
      `-Dmarrow.bloodstream.pack=${arm.marrowBloodstream && shaderPack ? shaderPack : "0"}`,
      `-Dmarrow.dll=${marrowDll}`,
      `-Dmarrow.clot=${clotPath}`
    );
    warnings.push(
      "-Dmarrow.perf.enabled, -Dmarrow.bloodstream.enabled, and -Dmarrow.bloodstream.pack are not yet forwarded via marrow_set_config; staging <gameDir>/config/marrow.bcfg instead."
    );
  } else {
    const trialJsonPath = pJoin(plat, gameDir, "trial.json");
    const verifyPngPath = pJoin(plat, gameDir, "verify.png");
    jvmArgs.push(
      `-javaagent:${probeJar}`,
      `-Dbench.probe.world=${worldName}`,
      `-Dbench.probe.camera=${PROTOCOL_DEFAULTS.camera.map((v) => v.toFixed(1)).join(",")}`,
      `-Dbench.probe.time=${PROTOCOL_DEFAULTS.world_time_ticks}`,
      `-Dbench.probe.rd=${rd}`,
      `-Dbench.probe.warmup=${warmup}`,
      `-Dbench.probe.frames=${frames}`,
      "-Dbench.probe.hideHud=true",
      "-Dbench.probe.hideHand=true",
      `-Dbench.probe.width=${opts.width}`,
      `-Dbench.probe.height=${opts.height}`,
      `-Dbench.probe.out=${trialJsonPath}`,
      `-Dbench.probe.verifyPng=${verifyPngPath}`,
      "-Dbench.probe.quit=true",
      "-Dmarrow.perf.idle=false"
    );
  }

  if (arm.loader.startsWith("neoforge")) {
    const installer = pJoin(plat, libsDir, "net", "neoforged", "neoforge", "21.1.250", "neoforge-21.1.250-installer.jar");
    const mcJar = pJoin(plat, libsDir, "com", "mojang", "minecraft", "1.21.1", "minecraft-1.21.1-client.jar");
    jvmArgs.push(
      `-Dforgewrapper.librariesDir=${libsDir}`,
      `-Dforgewrapper.installer=${installer}`,
      `-Dforgewrapper.minecraft=${mcJar}`,
      "-Dforgewrapper.skipHashCheck=false",
      // NeoForge 21.1 reads config/fml.toml earlyWindowControl (staged below); keep flag for older FML builds.
      "-Dfml.earlyprogresswindow=false"
    );
  } else if (arm.loader.startsWith("forge-")) {
    const installer = pJoin(plat, libsDir, "net", "minecraftforge", "forge", "1.7.10-10.13.4.1614-1.7.10", "forge-1.7.10-10.13.4.1614-1.7.10-universal.jar");
    const mcJar = pJoin(plat, libsDir, "com", "mojang", "minecraft", "1.7.10", "minecraft-1.7.10-client.jar");
    jvmArgs.push(
      `-Dforgewrapper.librariesDir=${libsDir}`,
      `-Dforgewrapper.installer=${installer}`,
      `-Dforgewrapper.minecraft=${mcJar}`,
      "-Dforgewrapper.skipHashCheck=false"
    );
  }

  const gameArgs: string[] = [
    "--username", "MarrowBench",
    "--version", arm.mcVersion,
    "--gameDir", gameDir,
    "--assetsDir", assetsDir,
    "--assetIndex", assetIndex,
    "--uuid", "00000000000030008000000000000001",
    "--accessToken", "0",
    "--userType", "msa",
    "--versionType", "release",
    "--width", String(logicalWidth),
    "--height", String(logicalHeight),
  ];

  if (arm.mcVersion !== "1.7.10") {
    gameArgs.push("--quickPlaySingleplayer", worldName);
  }
  if (fullscreen) {
    gameArgs.push("--fullscreen");
  }

  if (arm.loader.startsWith("neoforge")) {
    gameArgs.push(
      "--fml.neoForgeVersion", "21.1.250",
      "--fml.fmlVersion", "4.0.44",
      "--fml.mcVersion", "1.21.1",
      "--fml.neoFormVersion", "20240808.144430",
      "--launchTarget", "forgeclient"
    );
  }

  const stagedMods: LaunchPlan["stagedMods"] = [];
  for (const modName of arm.requiredMods) {
    const src = resolveModSource(arm, modName, prismRoot, benchRoot, plat, localHostMatchesMachine);
    stagedMods.push({
      name: modName,
      sourcePath: src,
      expectedSha256Prefix: EXPECTED_MOD_SHA256_PREFIXES[modName] ?? null,
    });
  }
  for (const reqPat of arm.requiredModPatterns) {
    const matched = resolveModPatternSource(arm, reqPat.pattern, prismRoot, localHostMatchesMachine);
    stagedMods.push({
      name: matched.name,
      sourcePath: matched.sourcePath,
      expectedSha256Prefix: null,
    });
  }

  if (localHostMatchesMachine) {
    if (!existsSync(javaExe)) warnings.push(`Java binary not found: ${javaExe}`);
    if (!existsSync(worldSource)) warnings.push(`World save not found: ${worldSource}`);
    if (arm.driver === "marrow") {
      if (!existsSync(agentJar)) warnings.push(`marrow-agent.jar not found: ${agentJar}`);
      if (!existsSync(marrowDll)) warnings.push(`${profile.nativeLibName} not found: ${marrowDll}`);
      if (!existsSync(clotPath)) warnings.push(`pack.clot not found: ${clotPath}`);
    } else {
      if (!existsSync(probeJar)) warnings.push(`bench-probe.jar not found: ${probeJar}`);
    }
    if (missingJars.length > 0) {
      warnings.push(`Missing ${missingJars.length} classpath/meta entry(s), first: ${basename(missingJars[0]!)}`);
    }
    if ((arm.id === "F" || arm.id === "E") && shaderPack && shaderPack.toLowerCase().endsWith(".zip")) {
      assertSafeShaderPackName(shaderPack);
      const spSrc = pJoin(plat, shaderpacksDir, shaderPack);
      if (!existsSync(spSrc)) {
        warnings.push(`Shader pack archive not found for Arm ${arm.id}: ${spSrc} (pass --shaderpacks-dir to override)`);
      }
    }
  }

  const optionsTxt = renderOptionsTxt({
    mcVersion: arm.mcVersion,
    width: logicalWidth,
    height: logicalHeight,
    fullscreen,
    renderDistance: rd,
    simulationDistance: sd,
  });

  const env = buildTrialEnv({}, { platform: plat, noDgpu: opts.noDgpu });
  const command = [javaExe, ...jvmArgs, "-cp", classpath.join(profile.cpSep), mainClass, ...gameArgs];
  const envPrefix =
    plat === "win32"
      ? env.SHIM_MCCOMPAT
        ? `$env:ALSOFT_DRIVERS="null"; $env:SHIM_MCCOMPAT="${env.SHIM_MCCOMPAT}"; & `
        : '$env:ALSOFT_DRIVERS="null"; & '
      : "ALSOFT_DRIVERS=null ";
  const commandString = envPrefix + command.map((a) => quoteArg(a, plat)).join(" ");

  return {
    machine: opts.machine,
    arm: arm.id,
    mcVersion: arm.mcVersion,
    label: arm.label,
    loader: arm.loader,
    shaderPack,
    width: opts.width,
    height: opts.height,
    logicalWidth,
    logicalHeight,
    displayScale,
    fullscreen,
    renderDistance: rd,
    simulationDistance: sd,
    warmupFrames: warmup,
    measuredFrames: frames,
    heapMb,
    gc: arm.gc,
    worldName,
    worldSource,
    shaderpacksDir,
    prismRoot,
    tempRoot,
    gameDir,
    nativesDir,
    assetsDir,
    assetIndex,
    javaSlot: effectiveJavaSlot,
    lwjglVersion: effectiveLwjglVersion,
    javaExe,
    jvmArgs,
    classpath,
    nativeJars,
    missingJars,
    mainClass,
    gameArgs,
    env,
    optionsTxt,
    fmlToml: arm.loader.startsWith("neoforge") ? ensureFmlEarlyWindowDisabled(null) : null,
    bloodstreamPackIndex,
    marrowBcfg,
    stagedMods,
    forbiddenModPatterns: arm.forbiddenModPatterns.map((p) => p.source),
    command,
    commandString,
    cooldownSec: profile.cooldownSec,
    requiresNativeActive: arm.requiresNativeActive,
    remotePlan: !localHostMatchesMachine,
    warnings,
  };
}

function sampleCpuTotals(): { idle: number; total: number } {
  let idle = 0;
  let total = 0;
  for (const c of cpus()) {
    idle += c.times.idle;
    total += c.times.user + c.times.nice + c.times.sys + c.times.idle + c.times.irq;
  }
  return { idle, total };
}

function probeNvidiaGpu(): { util: number | null; temp: number | null; clock: number | null } {
  try {
    const r = Bun.spawnSync(
      ["nvidia-smi", "--query-gpu=utilization.gpu,temperature.gpu,clocks.gr", "--format=csv,noheader,nounits"],
      { stdout: "pipe", stderr: "ignore" }
    );
    if (r.exitCode !== 0) return { util: null, temp: null, clock: null };
    const line = r.stdout.toString("utf8").trim().split(/\r?\n/)[0] ?? "";
    const parts = line.split(",").map((s) => Number(s.trim()));
    if (parts.length >= 3 && parts.every((n) => Number.isFinite(n))) {
      return { util: parts[0]!, temp: parts[1]!, clock: parts[2]! };
    }
  } catch {
    // nvidia-smi unavailable
  }
  return { util: null, temp: null, clock: null };
}

function probeMacThermalPressure(): string | null {
  if (process.platform !== "darwin") return null;
  try {
    const r = Bun.spawnSync(["pmset", "-g", "therm"], { stdout: "pipe", stderr: "ignore" });
    if (r.exitCode !== 0) return null;
    const text = r.stdout.toString("utf8");
    const m = /Thermal\s+warning\s+level[^\r\n]*:\s*(\S+)|CPU_Speed_Limit\s*=\s*(\d+)/i.exec(text);
    if (m?.[1]) return m[1];
    if (m?.[2]) return Number(m[2]) >= 100 ? "Nominal" : `Throttled(${m[2]}%)`;
    return text.toLowerCase().includes("no thermal warning level has been recorded") ? "Nominal" : "Unknown";
  } catch {
    return null;
  }
}

export const CONFLICTING_PROCESS_NAMES: ReadonlySet<string> = new Set([
  "java",
  "javaw",
  "minecraft",
  "blood",
  "cargo",
  "rustc",
  "rustup",
  "cl",
  "clang",
  "clang-cl",
  "lld",
  "lld-link",
  "link",
  "msbuild",
  "ninja",
  "cmake",
  "javac",
  "cc1",
  "ld",
]);

export function normalizeProcessName(raw: string): string {
  return raw.trim().replace(/^.*[/\\]/, "").toLowerCase().replace(/\.exe$/, "");
}

export function findConflictingProcessesInList(
  entries: readonly { name: string; pid: number }[],
  selfPid = process.pid
): string[] {
  const found: string[] = [];
  for (const entry of entries) {
    if (entry.pid === selfPid) continue;
    const norm = normalizeProcessName(entry.name);
    if (CONFLICTING_PROCESS_NAMES.has(norm)) {
      found.push(`${entry.name} (pid ${entry.pid})`);
    }
  }
  return found;
}

function probeConflictingProcesses(): string[] {
  const entries: { name: string; pid: number }[] = [];
  try {
    if (process.platform === "win32") {
      const r = Bun.spawnSync(["tasklist", "/FO", "CSV", "/NH"], { stdout: "pipe", stderr: "ignore" });
      if (r.exitCode !== 0) return [];
      for (const line of r.stdout.toString("utf8").split(/\r?\n/)) {
        const m = /^"([^"]+)","(\d+)"/.exec(line.trim());
        if (!m) continue;
        entries.push({ name: m[1]!, pid: Number(m[2]) });
      }
    } else {
      const r = Bun.spawnSync(["ps", "-eo", "pid=,comm="], { stdout: "pipe", stderr: "ignore" });
      if (r.exitCode !== 0) return [];
      for (const line of r.stdout.toString("utf8").split(/\r?\n/)) {
        const m = /^\s*(\d+)\s+(.+)$/.exec(line);
        if (!m) continue;
        entries.push({ name: basename(m[2]!.trim()).toLowerCase(), pid: Number(m[1]) });
      }
    }
  } catch {
    // Ignore probe errors
  }
  return findConflictingProcessesInList(entries, process.pid);
}

function isRegularFile(filePath: string): boolean {
  try {
    return statSync(filePath).isFile();
  } catch {
    return false;
  }
}

function findMarrowExe(): string | null {
  const name = process.platform === "win32" ? "marrow.exe" : "marrow";
  const direct = [
    process.env.MARROW_BIN,
    process.env.MARROW_EXE,
    join(REPO_ROOT, "dist", name),
    join(REPO_ROOT, "cli", "build", name),
    join(REPO_ROOT, "cli", name),
    join(REPO_ROOT, "build", name),
    join(REPO_ROOT, "target", "release", name),
  ];
  for (const raw of direct) {
    if (!raw || raw.trim().length === 0) continue;
    const candidate = resolve(raw.trim());
    if (isRegularFile(candidate)) return candidate;
  }
  const pathEnv = process.env.PATH ?? process.env.Path ?? "";
  if (pathEnv.length > 0) {
    const hit = Bun.which(name, { PATH: pathEnv }) ?? (name !== "marrow" ? Bun.which("marrow", { PATH: pathEnv }) : null);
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

function assertWithinDir(filePath: string, rootDir: string, label: string): string {
  if (/\x00/.test(filePath)) {
    throw new Error(`Invalid ${label}: path contains NUL byte`);
  }
  const norm = (p: string) => (process.platform === "win32" ? resolve(p).toLowerCase() : resolve(p));
  const realRoot = realpathSync(resolve(rootDir));
  const realFile = realpathSync(resolve(filePath));
  const rel = relative(norm(realRoot), norm(realFile));
  if (!rel || rel.startsWith("..") || isAbsolute(rel)) {
    throw new Error(`Path escape rejected in ${label}: '${filePath}' escapes '${rootDir}'`);
  }
  return realFile;
}

export interface PngDiffResult {
  mae: number | null;
  rgb_mae: number | null;
  rgba_mae: number | null;
  skippedReason: string | null;
  warning?: string | null;
}

function paethPredictor(a: number, b: number, c: number): number {
  const p = a + b - c;
  const pa = Math.abs(p - a);
  const pb = Math.abs(p - b);
  const pc = Math.abs(p - c);
  if (pa <= pb && pa <= pc) return a;
  if (pb <= pc) return b;
  return c;
}

/** Decode a non-interlaced 8-bit RGB or RGBA PNG into top-down RGBA8 bytes. */
function decodePngRgba(buf: Uint8Array): { width: number; height: number; pixels: Uint8Array } {
  const sig = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (buf.length < 33) throw new Error("PNG too short");
  for (let i = 0; i < 8; i++) {
    if (buf[i] !== sig[i]) throw new Error("Invalid PNG signature");
  }
  const view = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let pos = 8;
  let width = 0;
  let height = 0;
  let colorType = -1;
  let sawIhdr = false;
  let sawIend = false;
  const idat: Uint8Array[] = [];
  while (pos + 12 <= buf.length) {
    const len = view.getUint32(pos, false);
    const type = String.fromCharCode(buf[pos + 4]!, buf[pos + 5]!, buf[pos + 6]!, buf[pos + 7]!);
    const dataStart = pos + 8;
    const dataEnd = dataStart + len;
    if (dataEnd + 4 > buf.length) throw new Error(`PNG chunk ${type} exceeds file length`);
    if (type === "IHDR") {
      if (len !== 13) throw new Error(`Invalid IHDR length ${len}`);
      width = view.getUint32(dataStart, false);
      height = view.getUint32(dataStart + 4, false);
      const bitDepth = buf[dataStart + 8]!;
      colorType = buf[dataStart + 9]!;
      const comp = buf[dataStart + 10]!;
      const filt = buf[dataStart + 11]!;
      const interlace = buf[dataStart + 12]!;
      if (width <= 0 || height <= 0 || width > 32768 || height > 32768 || width * height > 64_000_000) {
        throw new Error(`Unsupported PNG dimensions ${width}x${height}`);
      }
      if (bitDepth !== 8 || (colorType !== 6 && colorType !== 2) || comp !== 0 || filt !== 0 || interlace !== 0) {
        throw new Error(`Unsupported PNG format (bitDepth=${bitDepth}, colorType=${colorType}, interlace=${interlace})`);
      }
      sawIhdr = true;
    } else if (type === "IDAT") {
      idat.push(buf.subarray(dataStart, dataEnd));
    } else if (type === "IEND") {
      sawIend = true;
      break;
    }
    pos = dataEnd + 4;
  }
  if (!sawIhdr || !sawIend || idat.length === 0) throw new Error("Incomplete PNG chunks");
  const bpp = colorType === 6 ? 4 : 3;
  const stride = width * bpp;
  const expectedRaw = height * (stride + 1);
  const inflated = inflateSync(Buffer.concat(idat), { maxOutputLength: expectedRaw });
  if (inflated.length !== expectedRaw) {
    throw new Error(`Unexpected inflated PNG length: ${inflated.length} != ${expectedRaw}`);
  }
  const recon = new Uint8Array(height * stride);
  for (let y = 0; y < height; y++) {
    const ftype = inflated[y * (stride + 1)]!;
    const srcRow = y * (stride + 1) + 1;
    const dstRow = y * stride;
    for (let x = 0; x < stride; x++) {
      const raw = inflated[srcRow + x]!;
      const a = x >= bpp ? recon[dstRow + x - bpp]! : 0;
      const b = y > 0 ? recon[dstRow - stride + x]! : 0;
      const c = x >= bpp && y > 0 ? recon[dstRow - stride + x - bpp]! : 0;
      let val = raw;
      if (ftype === 1) val = (raw + a) & 0xff;
      else if (ftype === 2) val = (raw + b) & 0xff;
      else if (ftype === 3) val = (raw + ((a + b) >>> 1)) & 0xff;
      else if (ftype === 4) val = (raw + paethPredictor(a, b, c)) & 0xff;
      else if (ftype !== 0) throw new Error(`Unsupported PNG scanline filter ${ftype}`);
      recon[dstRow + x] = val;
    }
  }
  if (colorType === 6) return { width, height, pixels: recon };
  const rgba = new Uint8Array(width * height * 4);
  for (let i = 0, j = 0; i < recon.length; i += 3, j += 4) {
    rgba[j] = recon[i]!;
    rgba[j + 1] = recon[i + 1]!;
    rgba[j + 2] = recon[i + 2]!;
    rgba[j + 3] = 255;
  }
  return { width, height, pixels: rgba };
}

/** Compute normalized RGB (3-channel) and RGBA (4-channel) MAE in [0, 1] for two 8-bit PNG files. */
export function computePngRgbRgbaMae(
  actualPath: string,
  refPath: string
): { rgb_mae: number; rgba_mae: number; dimension_mismatch: boolean } {
  const a = decodePngRgba(readFileSync(actualPath));
  const b = decodePngRgba(readFileSync(refPath));
  if (a.width !== b.width || a.height !== b.height) {
    return { rgb_mae: 1, rgba_mae: 1, dimension_mismatch: true };
  }
  const totalPixels = a.width * a.height;
  let sumRgb = 0;
  let sumAlpha = 0;
  for (let i = 0; i < totalPixels * 4; i += 4) {
    sumRgb +=
      Math.abs(a.pixels[i]! - b.pixels[i]!) +
      Math.abs(a.pixels[i + 1]! - b.pixels[i + 1]!) +
      Math.abs(a.pixels[i + 2]! - b.pixels[i + 2]!);
    sumAlpha += Math.abs(a.pixels[i + 3]! - b.pixels[i + 3]!);
  }
  return {
    rgb_mae: sumRgb / (totalPixels * 3 * 255),
    rgba_mae: (sumRgb + sumAlpha) / (totalPixels * 4 * 255),
    dimension_mismatch: false,
  };
}

function diffPngMaeViaMarrow(
  actualPath: string,
  refPath: string,
  threshold: number,
  archiveDir: string
): PngDiffResult {
  const safeActual = assertWithinDir(actualPath, archiveDir, "verify PNG");
  const safeRef = assertWithinDir(refPath, archiveDir, "reference PNG");
  const marrowExe = findMarrowExe();
  if (!marrowExe) {
    return {
      mae: null,
      rgb_mae: null,
      rgba_mae: null,
      skippedReason: "marrow CLI binary not found (set MARROW_BIN or build cli)",
    };
  }
  const proc = Bun.spawnSync(
    [marrowExe, "diff-png", safeActual, safeRef, "--max-mae", String(threshold), "--json"],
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
    throw new Error(`marrow diff-png returned invalid JSON (exit ${proc.exitCode}): ${stderr || stdout || "empty output"}`);
  }
  if (parsed.dimension_mismatch === true) {
    return { mae: 1, rgb_mae: 1, rgba_mae: 1, skippedReason: null };
  }
  if (proc.exitCode !== 0 && proc.exitCode !== 1) {
    throw new Error(`marrow diff-png failed (exit ${proc.exitCode}): ${String(parsed.error ?? (stderr || stdout))}`);
  }
  const totalPixels = Number(parsed.total_pixels ?? parsed.pixels_compared ?? 0);
  const rgbaMae =
    typeof parsed.rgba_mae === "number" && Number.isFinite(parsed.rgba_mae)
      ? parsed.rgba_mae
      : typeof parsed.sum_abs === "number" && Number.isFinite(parsed.sum_abs) && totalPixels > 0
        ? parsed.sum_abs / (totalPixels * 4 * 255)
        : Number(parsed.mae ?? 0);
  let rgbMae: number | null =
    typeof parsed.rgb_mae === "number" && Number.isFinite(parsed.rgb_mae) ? parsed.rgb_mae : null;
  let warning: string | null = null;
  if (rgbMae === null) {
    try {
      const ch = computePngRgbRgbaMae(safeActual, safeRef);
      rgbMae = ch.rgb_mae;
    } catch (err) {
      warning = `Could not compute separate rgb_mae (using rgba_mae only): ${err instanceof Error ? err.message : String(err)}`;
    }
  }
  return { mae: rgbaMae, rgb_mae: rgbMae, rgba_mae: rgbaMae, skippedReason: null, warning };
}

/** Compare two verified PNG files under `allowedRoot`, returning both `rgb_mae` and `rgba_mae`. */
export function comparePngFiles(
  actualPath: string,
  refPath: string,
  opts: { threshold?: number; allowedRoot: string }
): PngDiffResult {
  return diffPngMaeViaMarrow(actualPath, refPath, opts.threshold ?? 0.001, opts.allowedRoot);
}

export async function sampleIdleState(opts: {
  sampleMs?: number;
  maxCpuPct?: number;
  maxGpuPct?: number;
} = {}): Promise<IdleSample> {
  const sampleMs = Math.max(50, Math.min(30000, opts.sampleMs ?? 5000));
  const maxCpuPct = opts.maxCpuPct ?? 10;
  const maxGpuPct = opts.maxGpuPct ?? 5;

  const t0 = sampleCpuTotals();
  await Bun.sleep(sampleMs);
  const t1 = sampleCpuTotals();

  const dIdle = Math.max(0, t1.idle - t0.idle);
  const dTotal = Math.max(0, t1.total - t0.total);
  const cpuBusyPct = dTotal > 0 ? Math.min(100, Math.max(0, ((dTotal - dIdle) / dTotal) * 100)) : 0;

  const totalMb = totalmem() / (1024 * 1024);
  const freeMb = freemem() / (1024 * 1024);
  const usedMb = Math.max(0, totalMb - freeMb);
  const usedPct = totalMb > 0 ? (usedMb / totalMb) * 100 : 0;

  const gpu = probeNvidiaGpu();
  const thermal = probeMacThermalPressure();
  const conflicts = probeConflictingProcesses();
  const warnings: string[] = [];

  if (cpuBusyPct > maxCpuPct) {
    warnings.push(`Host CPU utilization ${cpuBusyPct.toFixed(1)}% exceeds ${maxCpuPct}% idle threshold.`);
  }
  if (gpu.util !== null && gpu.util > maxGpuPct) {
    warnings.push(`GPU utilization ${gpu.util.toFixed(0)}% exceeds ${maxGpuPct}% idle threshold.`);
  }
  if (thermal !== null && thermal !== "Nominal") {
    warnings.push(`macOS thermal pressure is "${thermal}" (expected "Nominal").`);
  }
  if (conflicts.length > 0) {
    warnings.push(`Conflicting process(es) detected: ${conflicts.join(", ")}.`);
  }

  return {
    sample_ms: sampleMs,
    cpu_busy_pct: Number(cpuBusyPct.toFixed(2)),
    max_cpu_pct: maxCpuPct,
    ram_total_mb: Number(totalMb.toFixed(1)),
    ram_used_mb: Number(usedMb.toFixed(1)),
    ram_free_mb: Number(freeMb.toFixed(1)),
    ram_used_pct: Number(usedPct.toFixed(1)),
    gpu_util_pct: gpu.util,
    gpu_temp_c: gpu.temp,
    gpu_clock_mhz: gpu.clock,
    max_gpu_pct: maxGpuPct,
    thermal_pressure: thermal,
    conflicting_processes: conflicts,
    warnings,
    ok: warnings.length === 0,
  };
}

/** Validate a `marrow.ab_receipt/1` object and reject fabricated numbers on pending/blocked entries. */
export function validateReceipt(data: unknown): string[] {
  const errors: string[] = [];
  if (!data || typeof data !== "object" || Array.isArray(data)) {
    return ["Receipt root must be a JSON object."];
  }
  const r = data as Record<string, unknown>;

  if (r.schema_version !== SCHEMA_VERSION) {
    errors.push(`schema_version must be "${SCHEMA_VERSION}", got ${JSON.stringify(r.schema_version)}.`);
  }
  if (typeof r.generated_at !== "string" || Number.isNaN(Date.parse(r.generated_at))) {
    errors.push(`generated_at must be a valid ISO-8601 timestamp string.`);
  }
  if (typeof r.repo_head !== "string" || r.repo_head.trim().length < 4) {
    errors.push(`repo_head must be a non-empty commit SHA string.`);
  }
  if (typeof r.repo_dirty !== "boolean") {
    errors.push(`repo_dirty must be a boolean.`);
  }

  const validStatuses = new Set(["pending", "complete", "invalid", "blocked"]);
  const topStatus = typeof r.status === "string" ? r.status : null;
  if (topStatus !== null && !validStatuses.has(topStatus)) {
    errors.push(`Top-level status must be one of pending|complete|invalid|blocked.`);
  }

  if (!r.protocol || typeof r.protocol !== "object" || Array.isArray(r.protocol)) {
    errors.push(`protocol must be an object.`);
  } else {
    const p = r.protocol as Record<string, unknown>;
    if (typeof p.world !== "string" || !p.world) errors.push(`protocol.world must be a non-empty string.`);
    if (
      !Array.isArray(p.camera) ||
      p.camera.length !== 5 ||
      !p.camera.every((v) => typeof v === "number" && Number.isFinite(v))
    ) {
      errors.push(`protocol.camera must be a 5-element finite number array [x, y, z, yaw, pitch].`);
    }
    const numKeys = [
      "world_time_ticks",
      "render_distance",
      "simulation_distance",
      "warmup_frames",
      "measured_frames",
      "runs_per_cell",
      "heap_mb",
    ];
    for (const k of numKeys) {
      if (typeof p[k] !== "number" || !Number.isFinite(p[k])) {
        errors.push(`protocol.${k} must be a finite number.`);
      }
    }
    for (const k of ["interleaved", "hide_hud", "hide_hand"]) {
      if (typeof p[k] !== "boolean") errors.push(`protocol.${k} must be a boolean.`);
    }
    if (p.audio_driver !== "null") {
      errors.push(`protocol.audio_driver must be "null" (silent headless policy).`);
    }
    if (p.gc !== "g1" && p.gc !== "zgc") {
      errors.push(`protocol.gc must be "g1" or "zgc".`);
    }
  }

  if (!r.host || typeof r.host !== "object" || Array.isArray(r.host)) {
    errors.push(`host must be an object.`);
  } else {
    const h = r.host as Record<string, unknown>;
    if (typeof h.machine !== "string" || !h.machine) errors.push(`host.machine must be a non-empty string.`);
    for (const k of ["os", "gpu", "gl_version", "java_version"]) {
      if (h[k] !== null && typeof h[k] !== "string") {
        errors.push(`host.${k} must be a string or null.`);
      }
    }
  }

  if (!Array.isArray(r.arms) || r.arms.length === 0) {
    errors.push(`arms must be a non-empty array.`);
    return errors;
  }

  const expectedRuns =
    r.protocol && typeof r.protocol === "object" && typeof (r.protocol as Record<string, unknown>).runs_per_cell === "number"
      ? ((r.protocol as Record<string, unknown>).runs_per_cell as number)
      : null;

  for (let i = 0; i < r.arms.length; i++) {
    const entry = r.arms[i];
    const prefix = `arms[${i}]`;
    if (!entry || typeof entry !== "object" || Array.isArray(entry)) {
      errors.push(`${prefix} must be an object.`);
      continue;
    }
    const a = entry as Record<string, unknown>;
    if (typeof a.arm !== "string" || !(ALL_ARMS as readonly string[]).includes(a.arm)) {
      errors.push(`${prefix}.arm must be A..K, got ${JSON.stringify(a.arm)}.`);
    }
    if (a.machine !== undefined && (typeof a.machine !== "string" || !(ALL_MACHINES as readonly string[]).includes(a.machine))) {
      errors.push(`${prefix}.machine must be adais|blade|air when present.`);
    }
    if (typeof a.mc_version !== "string" || !["1.21.1", "26.1.2", "1.7.10"].includes(a.mc_version)) {
      errors.push(`${prefix}.mc_version must be 1.21.1, 26.1.2, or 1.7.10.`);
    }
    if (typeof a.loader !== "string" || !a.loader) errors.push(`${prefix}.loader must be a non-empty string.`);
    if (a.shader_pack !== null && typeof a.shader_pack !== "string") {
      errors.push(`${prefix}.shader_pack must be string or null.`);
    }
    if (typeof a.requested_res !== "string" || !/^\d+x\d+$/.test(a.requested_res)) {
      errors.push(`${prefix}.requested_res must match WxH.`);
    }
    if (a.actual_gl_res !== null && (typeof a.actual_gl_res !== "string" || !/^\d+x\d+$/.test(a.actual_gl_res))) {
      errors.push(`${prefix}.actual_gl_res must match WxH or be null.`);
    }
    if (!a.mods_sha256 || typeof a.mods_sha256 !== "object" || Array.isArray(a.mods_sha256)) {
      errors.push(`${prefix}.mods_sha256 must be an object.`);
    }

    const armStatus = typeof a.status === "string" ? a.status : topStatus ?? "pending";
    if (!validStatuses.has(armStatus)) {
      errors.push(`${prefix}.status must be pending|complete|invalid|blocked.`);
    }

    if (!Array.isArray(a.trials)) {
      errors.push(`${prefix}.trials must be an array.`);
    } else {
      for (let ti = 0; ti < a.trials.length; ti++) {
        const tr = a.trials[ti] as Record<string, unknown> | null;
        if (!tr || typeof tr !== "object" || Array.isArray(tr)) {
          errors.push(`${prefix}.trials[${ti}] must be an object.`);
          continue;
        }
        for (const sk of ["gl_vendor", "gl_renderer", "gl_version", "verify_png_path", "arm_java_version", "arm_lwjgl_version"]) {
          if (tr[sk] !== undefined && tr[sk] !== null && typeof tr[sk] !== "string") {
            errors.push(`${prefix}.trials[${ti}].${sk} must be a string or null.`);
          }
        }
        if (tr.verify_png_written !== undefined && typeof tr.verify_png_written !== "boolean") {
          errors.push(`${prefix}.trials[${ti}].verify_png_written must be a boolean.`);
        }
        for (const bk of ["hud_hidden", "hand_hidden"]) {
          if (tr[bk] !== undefined && tr[bk] !== null && typeof tr[bk] !== "boolean") {
            errors.push(`${prefix}.trials[${ti}].${bk} must be a boolean or null.`);
          }
        }
        for (const nk of ["verify_rgb_mae_vs_arm_a", "verify_rgba_mae_vs_arm_a"]) {
          if (tr[nk] !== undefined && tr[nk] !== null && (typeof tr[nk] !== "number" || !Number.isFinite(tr[nk]))) {
            errors.push(`${prefix}.trials[${ti}].${nk} must be a finite number or null.`);
          }
        }
      }
    }

    if (!a.median || typeof a.median !== "object" || Array.isArray(a.median)) {
      errors.push(`${prefix}.median must be an object.`);
      continue;
    }
    const med = a.median as Record<string, unknown>;
    for (const key of REQUIRED_SCHEMA_MEDIAN_KEYS) {
      if (!(key in med)) {
        errors.push(`${prefix}.median missing required key "${key}".`);
      }
    }

    const isUnmeasured = armStatus === "pending" || armStatus === "blocked" || topStatus === "pending";
    if (isUnmeasured) {
      for (const [k, v] of Object.entries(med)) {
        if (v !== null) {
          errors.push(`${prefix}.median.${k} must be null when status is "${armStatus}" (got ${JSON.stringify(v)}).`);
        }
      }
      if (a.actual_gl_res !== null) {
        errors.push(`${prefix}.actual_gl_res must be null when status is "${armStatus}".`);
      }
      if (Array.isArray(a.trials) && a.trials.length !== 0) {
        errors.push(`${prefix}.trials must be empty when status is "${armStatus}".`);
      }
    } else if (armStatus === "complete") {
      if (a.actual_gl_res !== a.requested_res) {
        errors.push(
          `${prefix}.actual_gl_res (${String(a.actual_gl_res)}) must equal requested_res (${String(a.requested_res)}) for complete entries.`
        );
      }
      if (expectedRuns !== null && Array.isArray(a.trials) && a.trials.length !== expectedRuns) {
        errors.push(`${prefix}.trials length (${a.trials.length}) must match protocol.runs_per_cell (${expectedRuns}).`);
      }
      const armId = a.arm as ArmId;
      if (ARMS[armId]?.requiresNativeActive && med.native_active !== true) {
        errors.push(`${prefix}.median.native_active must be true for Marrow arm ${armId}.`);
      }
    }
  }

  return errors;
}

function fmtCell(v: number | null | undefined, digits: number): string {
  if (v === null || v === undefined || !Number.isFinite(v)) return "pending";
  return v.toFixed(digits);
}

/** Format a compact 3-row-per-machine Markdown summary table for a receipt. */
export function formatSummaryMarkdown(receipt: AbReceipt, showAll = false): string {
  const lines: string[] = [];
  const p = receipt.protocol;
  lines.push(`# Marrow A/B Performance Parity Summary`);
  lines.push("");
  lines.push(
    `- Schema: \`${receipt.schema_version}\` | Status: \`${receipt.status}\` | Head: \`${receipt.repo_head}\`${receipt.repo_dirty ? " (dirty)" : ""}`
  );
  lines.push(
    `- Protocol: world=\`${p.world}\`, camera=\`[${p.camera.map((v) => v.toFixed(1)).join(", ")}]\`, time=\`${p.world_time_ticks}\`, rd=\`${p.render_distance}\`, warmup=\`${p.warmup_frames}\`, frames=\`${p.measured_frames}\` x \`${p.runs_per_cell}\` ${p.interleaved ? "interleaved" : "blocked"}, \`ALSOFT_DRIVERS=${p.audio_driver}\``
  );
  lines.push("");

  const renderGroup = (
    title: string,
    armOrder: readonly ArmId[],
    displayNames: Partial<Record<ArmId, string>>
  ) => {
    const relevant = receipt.arms.filter((a) => armOrder.includes(a.arm) && a.shader_pack === null);
    if (relevant.length === 0) return;

    const buckets = new Map<string, ArmReceiptEntry[]>();
    for (const entry of relevant) {
      const m = entry.machine ?? (receipt.host.machine as MachineId);
      const key = `${m}|${entry.requested_res}`;
      const list = buckets.get(key) ?? [];
      list.push(entry);
      buckets.set(key, list);
    }

    const sortedKeys = [...buckets.keys()].sort((a, b) => {
      const [ma, ra] = a.split("|");
      const [mb, rb] = b.split("|");
      const ia = ALL_MACHINES.indexOf(ma as MachineId);
      const ib = ALL_MACHINES.indexOf(mb as MachineId);
      if (ia !== ib) return (ia === -1 ? 99 : ia) - (ib === -1 ? 99 : ib);
      return (ra ?? "").localeCompare(rb ?? "");
    });

    lines.push(`## ${title}`);
    lines.push("");
    lines.push("| Machine | Res | Stack | Arm | Median FPS | p1 Low FPS | p5 Low FPS | p50 ms | p95 ms | RSS (MB) | Cold Start (ms) | Status |");
    lines.push("|---|---|---|---|---:|---:|---:|---:|---:|---:|---:|---|");

    for (const key of sortedKeys) {
      const [machine, res] = key.split("|");
      const list = buckets.get(key) ?? [];
      for (const armId of armOrder) {
        const entry = list.find((e) => e.arm === armId);
        if (!entry) continue;
        const m = entry.median;
        const stackName = displayNames[armId] ?? entry.short_label ?? ARMS[armId].shortLabel;
        const statusText = entry.blocker ? `${entry.status} (${entry.blocker})` : entry.status;
        lines.push(
          `| \`${machine}\` | \`${res}\` | ${stackName} | ${armId} | ${fmtCell(m.median_fps, 1)} | ${fmtCell(m.p1_low_fps, 1)} | ${fmtCell(m.p5_low_fps, 1)} | ${fmtCell(m.p50_ms, 2)} | ${fmtCell(m.p95_ms, 2)} | ${fmtCell(m.rss_mb_steady, 1)} | ${fmtCell(m.cold_startup_ms, 0)} | ${statusText} |`
        );
      }
    }
    lines.push("");
  };

  renderGroup("Minecraft 1.21.1 (Vanilla vs NeoForge + Sodium vs Marrow + Vessel)", ["A", "D", "C"], {
    A: "Vanilla",
    D: "NeoForge + Sodium",
    C: "Marrow + Vessel",
  });

  renderGroup("Minecraft 1.7.10 (Vanilla vs GTNH Angelica vs Marrow + Vessel)", ["I", "K", "J"], {
    I: "Vanilla",
    K: "GTNH Angelica",
    J: "Marrow + Vessel",
  });

  if (showAll) {
    const extra = receipt.arms.filter(
      (a) => !["A", "C", "D", "I", "J", "K"].includes(a.arm) || a.shader_pack !== null
    );
    if (extra.length > 0) {
      lines.push("## Additional Arms (B, E, F, G, H)");
      lines.push("");
      lines.push("| Machine | Res | MC | Arm | Stack | Shader Pack | Median FPS | p1 Low FPS | p50 ms | RSS (MB) | Status |");
      lines.push("|---|---|---|---|---|---|---:|---:|---:|---:|---|");
      for (const e of extra) {
        const m = e.median;
        lines.push(
          `| \`${e.machine}\` | \`${e.requested_res}\` | \`${e.mc_version}\` | ${e.arm} | ${e.short_label ?? ARMS[e.arm].shortLabel} | ${e.shader_pack ?? "none"} | ${fmtCell(m.median_fps, 1)} | ${fmtCell(m.p1_low_fps, 1)} | ${fmtCell(m.p50_ms, 2)} | ${fmtCell(m.rss_mb_steady, 1)} | ${e.status} |`
        );
      }
      lines.push("");
    }
  }

  return lines.join("\n").trimEnd() + "\n";
}

/** Generate the initial `marrow.ab_receipt/1` pending parity receipt for adais, blade, and air. */
export function buildInitialParityReceipt(repoHead = "5eef7cf", generatedAt = "2026-12-22T00:00:00Z"): AbReceipt {
  const hosts: Record<string, HostInfo> = {};
  for (const id of ALL_MACHINES) {
    const p = MACHINE_PROFILES[id];
    hosts[id] = {
      machine: p.machine,
      os: p.osLabel,
      gpu: p.gpuLabel,
      gl_version: p.glVersion,
      java_version: p.javaVersion,
      fanless: p.fanless,
      cooldown_sec: p.cooldownSec,
      probed: false,
    };
  }

  const arms: ArmReceiptEntry[] = [];
  for (const machine of ALL_MACHINES) {
    const profile = MACHINE_PROFILES[machine];
    for (const res of profile.defaultResolutions) {
      for (const armId of ALL_ARMS) {
        const spec = ARMS[armId];
        const packs: (string | null)[] = spec.shaderPacks.length === 0 ? [null] : [...spec.shaderPacks];
        for (const pack of packs) {
          arms.push({
            arm: spec.id,
            machine,
            label: spec.label,
            short_label: spec.shortLabel,
            mc_version: spec.mcVersion,
            loader: spec.loader,
            world: spec.world,
            gc: spec.gc,
            heap_mb: PROTOCOL_DEFAULTS.heap_mb,
            shader_pack: pack,
            requested_res: res,
            actual_gl_res: null,
            status: "pending",
            blocker: spec.blocker,
            mods_sha256: {},
            expected_mods: [
              ...spec.requiredMods,
              ...spec.requiredModPatterns.map((rp) => rp.label),
            ],
            median: emptyMedian(),
            trials: [],
          });
        }
      }
    }
  }

  return {
    schema_version: SCHEMA_VERSION,
    generated_at: generatedAt,
    repo_head: repoHead,
    repo_dirty: false,
    status: "pending",
    notes: [
      "All metrics are null until measured on idle hardware under the strict Section 4 protocol in site/docs/specs/PERF_PARITY_PLAN.md.",
      "Do not populate cells from legacy NeoForge + 4 perf mods receipts (rtx5070ti_fps.json, m4_air_fps.json).",
      "Arm J (standalone Marrow 1.7.10) is gated on BLK-009 (pure vanilla 1.7.10 host without Forge or LWJGL3ify).",
      "On air (fanless Apple M4), enforce >= 180 s cooldown and Nominal thermal pressure between trials.",
    ],
    protocol: {
      world: PROTOCOL_DEFAULTS.world,
      camera: [...PROTOCOL_DEFAULTS.camera],
      world_time_ticks: PROTOCOL_DEFAULTS.world_time_ticks,
      render_distance: PROTOCOL_DEFAULTS.render_distance,
      simulation_distance: PROTOCOL_DEFAULTS.simulation_distance,
      warmup_frames: PROTOCOL_DEFAULTS.warmup_frames,
      measured_frames: PROTOCOL_DEFAULTS.measured_frames,
      runs_per_cell: PROTOCOL_DEFAULTS.runs_per_cell,
      interleaved: PROTOCOL_DEFAULTS.interleaved,
      audio_driver: PROTOCOL_DEFAULTS.audio_driver,
      hide_hud: PROTOCOL_DEFAULTS.hide_hud,
      hide_hand: PROTOCOL_DEFAULTS.hide_hand,
      heap_mb: PROTOCOL_DEFAULTS.heap_mb,
      gc: PROTOCOL_DEFAULTS.gc,
    },
    host: {
      machine: "multi",
      os: null,
      gpu: null,
      gl_version: null,
      java_version: null,
      probed: false,
    },
    hosts,
    arms,
  };
}

function sha256FileHex(filePath: string): string {
  const hasher = new Bun.CryptoHasher("sha256");
  hasher.update(readFileSync(filePath));
  return hasher.digest("hex");
}

function copyWorldReadOnly(srcDir: string, dstDir: string): void {
  mkdirSync(dstDir, { recursive: true });
  for (const entry of readdirSync(srcDir)) {
    if (entry === "session.lock") continue;
    const src = join(srcDir, entry);
    const dst = join(dstDir, entry);
    const st = lstatSync(src);
    if (st.isSymbolicLink()) continue;
    if (st.isDirectory()) {
      copyWorldReadOnly(src, dst);
    } else if (st.isFile()) {
      copyFileSync(src, dst);
    }
  }
}

function writeEmptyServersDat(dstPath: string): void {
  // Minimal valid uncompressed NBT: TAG_Compound("") { TAG_List("servers", TAG_Compound, 0) } TAG_End
  const bytes = new Uint8Array([
    0x0a, 0x00, 0x00,
    0x09, 0x00, 0x07, 0x73, 0x65, 0x72, 0x76, 0x65, 0x72, 0x73,
    0x0a, 0x00, 0x00, 0x00, 0x00,
    0x00,
  ]);
  writeFileSync(dstPath, bytes);
}

function extractNativesFromZip(zipPath: string, outDir: string): number {
  const buf = readFileSync(zipPath);
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  if (buf.length < 22) return 0;
  let eocd = -1;
  const searchStart = Math.max(0, buf.length - 65557);
  for (let i = buf.length - 22; i >= searchStart; i--) {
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
    if (!lower.endsWith(ext) || lower.includes("..") || entryName.startsWith("/") || entryName.startsWith("\\")) {
      continue;
    }
    const lNameLen = dv.getUint16(localOff + 26, true);
    const lExtraLen = dv.getUint16(localOff + 28, true);
    const dataStart = localOff + 30 + lNameLen + lExtraLen;
    if (dataStart + compSize > buf.length) continue;
    const comp = buf.subarray(dataStart, dataStart + compSize);
    const data = method === 0 ? comp : method === 8 ? new Uint8Array(inflateRawSync(comp)) : null;
    if (!data) continue;
    writeFileSync(join(outDir, basename(entryName)), data);
    extracted++;
  }
  return extracted;
}

/** Kill ONLY the exact child `pid` spawned by this trial (never unrelated java processes or groups). */
async function killOwnPid(proc: Bun.Subprocess, pid: number): Promise<void> {
  if (!Number.isInteger(pid) || pid <= 0 || pid === process.pid) return;
  if (proc.exitCode !== null) return;
  try {
    proc.kill("SIGTERM");
  } catch {
    // Process may already have exited
  }
  for (let i = 0; i < 10; i++) {
    if (proc.exitCode !== null) return;
    await Bun.sleep(100);
  }
  try {
    if (process.platform === "win32") {
      Bun.spawnSync(["taskkill", "/F", "/PID", String(pid)], { stdout: "ignore", stderr: "ignore" });
    } else {
      process.kill(pid, "SIGKILL");
    }
  } catch {
    try {
      proc.kill("SIGKILL");
    } catch {
      // Already exited
    }
  }
  try {
    await Promise.race([proc.exited, Bun.sleep(3000)]);
  } catch {
    // Ignore wait timeout
  }
}

function sampleProcessRssMb(pid: number): number | null {
  if (!Number.isInteger(pid) || pid <= 0) return null;
  try {
    if (process.platform === "win32") {
      const r = Bun.spawnSync(["tasklist", "/FI", `PID eq ${pid}`, "/FO", "CSV", "/NH"], {
        stdout: "pipe",
        stderr: "ignore",
      });
      if (r.exitCode !== 0) return null;
      const line = r.stdout.toString("utf8").trim().split(/\r?\n/)[0] ?? "";
      const cols = line.match(/"([^"]*)"/g)?.map((s) => s.slice(1, -1)) ?? [];
      if (cols.length < 5) return null;
      const digits = cols[4]!.replace(/[^0-9]/g, "");
      if (!digits) return null;
      return Number(digits) / 1024;
    } else {
      const r = Bun.spawnSync(["ps", "-o", "rss=", "-p", String(pid)], { stdout: "pipe", stderr: "ignore" });
      if (r.exitCode !== 0) return null;
      const kb = Number(r.stdout.toString("utf8").trim());
      return Number.isFinite(kb) && kb > 0 ? kb / 1024 : null;
    }
  } catch {
    return null;
  }
}

interface HttpResp {
  status: number;
  body: Uint8Array;
}

function agentHttp(port: number, token: string, method: "GET" | "POST", reqPath: string, body = "", timeoutMs = 15000): Promise<HttpResp> {
  return new Promise((res, rej) => {
    const bodyBytes = new TextEncoder().encode(body);
    const hdrs = [
      `${method} ${reqPath} HTTP/1.1`,
      `Host: 127.0.0.1:${port}`,
      `Authorization: Bearer ${token}`,
      "Connection: close",
    ];
    if (method === "POST") {
      hdrs.push("Content-Type: application/json", `Content-Length: ${bodyBytes.byteLength}`);
    }
    const req = Buffer.concat([Buffer.from(hdrs.join("\r\n") + "\r\n\r\n", "utf8"), Buffer.from(bodyBytes)]);
    const chunks: Buffer[] = [];
    const sock = createConnection({ host: "127.0.0.1", port });
    const timer = setTimeout(() => {
      sock.destroy();
      rej(new Error(`Agent HTTP ${method} ${reqPath} timed out after ${timeoutMs}ms`));
    }, timeoutMs);
    sock.on("connect", () => sock.write(req));
    sock.on("data", (d) => chunks.push(typeof d === "string" ? Buffer.from(d) : d));
    sock.on("error", (err) => {
      clearTimeout(timer);
      rej(err);
    });
    sock.on("end", () => {
      clearTimeout(timer);
      const raw = Buffer.concat(chunks);
      const sep = raw.indexOf("\r\n\r\n");
      if (sep < 0) {
        rej(new Error("Malformed HTTP response from agent"));
        return;
      }
      const head = raw.subarray(0, sep).toString("latin1");
      const statusMatch = /^HTTP\/1\.[01]\s+(\d{3})/.exec(head);
      const status = statusMatch ? Number(statusMatch[1]) : 0;
      res({ status, body: new Uint8Array(raw.subarray(sep + 4)) });
    });
  });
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
      throw new Error(`Minecraft exited early (code ${proc.exitCode}) before creating control.json`);
    }
    if (existsSync(ctrlPath)) {
      try {
        const parsed = JSON.parse(readFileSync(ctrlPath, "utf8")) as { port?: unknown; token?: unknown };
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
        // Mid-write; retry
      }
    }
    await Bun.sleep(100);
  }
  throw new Error(`Timed out waiting for ${ctrlPath}`);
}

function readLocalGitHead(): { head: string; dirty: boolean } {
  try {
    const h = Bun.spawnSync(["git", "rev-parse", "--short", "HEAD"], { cwd: REPO_ROOT, stdout: "pipe", stderr: "ignore" });
    const s = Bun.spawnSync(["git", "status", "--porcelain"], { cwd: REPO_ROOT, stdout: "pipe", stderr: "ignore" });
    return {
      head: h.exitCode === 0 ? h.stdout.toString("utf8").trim() || "unknown" : "unknown",
      dirty: s.exitCode === 0 ? s.stdout.toString("utf8").trim().length > 0 : true,
    };
  } catch {
    return { head: "unknown", dirty: true };
  }
}

function probeLocalHost(machine: MachineId, javaExe: string): HostInfo {
  const profile = MACHINE_PROFILES[machine];
  const javaVersion = probeJavaVersion(javaExe) ?? profile.javaVersion;
  let bloodVersion: string | null = null;
  try {
    const r = Bun.spawnSync(["blood", "--version"], { stdout: "pipe", stderr: "ignore" });
    if (r.exitCode === 0) bloodVersion = r.stdout.toString("utf8").trim().split(/\r?\n/)[0] ?? null;
  } catch {
    // Keep null
  }
  const cpuList = cpus();
  return {
    machine,
    os: profile.osLabel,
    gpu: profile.gpuLabel,
    gl_version: profile.glVersion,
    java_version: javaVersion,
    cpu: cpuList[0]?.model?.trim() ?? null,
    logical_cores: cpuList.length,
    memory_mb: Math.round(totalmem() / (1024 * 1024)),
    blood_version: bloodVersion,
    fanless: profile.fanless,
    cooldown_sec: profile.cooldownSec,
    probed: true,
  };
}

interface RunOptions {
  machine: MachineId;
  arms: ArmId[];
  resolutions: string[];
  runs: number;
  warmupFrames: number;
  measuredFrames: number;
  displayScale?: number;
  noDgpu: boolean;
  renderDistance: number;
  heapMb: number;
  timeoutSec: number;
  outPath: string;
  force: boolean;
  allowBusy: boolean;
  cleanVerify: boolean;
  idleSampleMs: number;
  prismRoot: string | null;
  tempRoot: string | null;
  worldSource: string | null;
  shaderpacksDir: string | null;
  javaExe: string | null;
  marrowDll: string | null;
  clotPath: string | null;
  agentJar: string | null;
  probeJar: string | null;
  packFilter: string | null;
  asJson: boolean;
}

async function runSingleTrial(
  item: TrialScheduleItem,
  opts: RunOptions,
  runId: string,
  armAVerifyPngByRes: Map<string, string>,
  archiveDir: string,
  idle: IdleSample,
  runtimeOverride?: RuntimeOverride
): Promise<{ trial: TrialRecord; modsSha256: Record<string, string>; verifyPngArchive: string | null; warnings: string[] }> {
  const profile = MACHINE_PROFILES[opts.machine];
  const arm = ARMS[item.arm];
  const tempRoot = opts.tempRoot ?? profile.tempRoot;
  const runParent = join(tempRoot, runId);
  mkdirSync(runParent, { recursive: true });
  const gameDir = mkdtempSync(join(runParent, `${item.tag}-`));

  const plan = buildLaunchPlan({
    machine: opts.machine,
    arm: item.arm,
    width: item.width,
    height: item.height,
    displayScale: opts.displayScale,
    noDgpu: opts.noDgpu,
    renderDistance: opts.renderDistance,
    simulationDistance: opts.renderDistance,
    warmupFrames: opts.warmupFrames,
    measuredFrames: opts.measuredFrames,
    heapMb: opts.heapMb,
    shaderPack: item.shaderPack,
    shaderpacksDir: opts.shaderpacksDir,
    prismRoot: opts.prismRoot,
    tempRoot,
    worldSource: opts.worldSource,
    gameDir,
    javaSlot: runtimeOverride?.javaSlot ?? null,
    lwjglVersion: runtimeOverride?.lwjglVersion ?? null,
    javaExe: opts.javaExe,
    marrowDll: opts.marrowDll,
    clotPath: opts.clotPath,
    agentJar: opts.agentJar,
    probeJar: opts.probeJar,
  });

  const protectedRoots = [plan.prismRoot, profile.benchRoot, profile.repoRoot, REPO_ROOT, join(REPO_ROOT, "bench")];
  const plat: "win32" | "darwin" = process.platform === "win32" ? "win32" : "darwin";
  assertSafeIsolatedGameDir(gameDir, tempRoot, protectedRoots, plat);

  const tStartMs = performance.now();
  const modsSha256: Record<string, string> = {};
  const trialWarnings: string[] = [];
  let proc: Bun.Subprocess | null = null;
  let verifyPngArchive: string | null = null;
  const verifyPngLocal = join(gameDir, "verify.png");
  let actualGlRes: string | null = null;
  let glVendor: string | null = null;
  let glRenderer: string | null = null;
  let glVersion: string | null = null;
  let verifyPngWritten = false;
  let verifySha: string | null = null;
  let verifyMae: number | null = null;
  let verifyRgbMae: number | null = null;
  let verifyRgbaMae: number | null = null;
  let hudHidden: boolean | null = null;
  let handHidden: boolean | null = null;
  const armLwjglVersion: string = plan.lwjglVersion;
  const armJavaVersion: string | null = existsSync(plan.javaExe) ? probeJavaVersion(plan.javaExe) : null;

  try {
    if (arm.blocker) {
      throw new Error(`Arm ${arm.id} is blocked by ${arm.blocker}.`);
    }
    if (plan.missingJars.length > 0) {
      throw new Error(`Missing ${plan.missingJars.length} classpath JAR(s), first: ${plan.missingJars[0]}`);
    }
    if (!existsSync(plan.javaExe)) throw new Error(`Java executable missing: ${plan.javaExe}`);
    if (!existsSync(plan.worldSource)) throw new Error(`Read-only world save missing: ${plan.worldSource}`);
    if (arm.driver === "marrow") {
      const agentArg = plan.jvmArgs.find((a) => a.startsWith("-javaagent:"))?.slice("-javaagent:".length) ?? "";
      if (!existsSync(agentArg)) throw new Error(`marrow-agent.jar missing: ${agentArg}`);
      const dllArg = plan.jvmArgs.find((a) => a.startsWith("-Dmarrow.dll="))?.slice("-Dmarrow.dll=".length) ?? "";
      if (!existsSync(dllArg)) throw new Error(`${profile.nativeLibName} missing: ${dllArg}`);
    } else {
      const probeArg = plan.jvmArgs.find((a) => a.startsWith("-javaagent:"))?.slice("-javaagent:".length) ?? "";
      if (!existsSync(probeArg)) throw new Error(`bench-probe.jar missing: ${probeArg}`);
    }

    mkdirSync(plan.nativesDir, { recursive: true });
    for (const nj of plan.nativeJars) {
      extractNativesFromZip(nj, plan.nativesDir);
    }

    const dstWorld = join(gameDir, "saves", plan.worldName);
    copyWorldReadOnly(plan.worldSource, dstWorld);
    writeFileSync(join(gameDir, "options.txt"), plan.optionsTxt, "ascii");
    writeEmptyServersDat(join(gameDir, "servers.dat"));
    if (arm.driver === "marrow") {
      const cfgDir = join(gameDir, "config");
      mkdirSync(cfgDir, { recursive: true });
      writeFileSync(join(cfgDir, "marrow.bcfg"), plan.marrowBcfg, "ascii");
    }
    if (arm.loader.startsWith("neoforge")) {
      const cfgDir = join(gameDir, "config");
      mkdirSync(cfgDir, { recursive: true });
      const fmlTomlPath = join(cfgDir, "fml.toml");
      const prevFml = existsSync(fmlTomlPath) ? readFileSync(fmlTomlPath, "utf8") : null;
      writeFileSync(fmlTomlPath, ensureFmlEarlyWindowDisabled(prevFml), "utf8");
    }

    if (plan.stagedMods.length > 0) {
      const modsDir = join(gameDir, "mods");
      mkdirSync(modsDir, { recursive: true });
      const stagedNames: string[] = [];
      for (const m of plan.stagedMods) {
        if (!m.sourcePath || !existsSync(m.sourcePath)) {
          throw new Error(`Required mod JAR missing for Arm ${arm.id}: ${m.name}`);
        }
        const digest = sha256FileHex(m.sourcePath);
        if (m.expectedSha256Prefix && !digest.startsWith(m.expectedSha256Prefix.toLowerCase())) {
          throw new Error(
            `SHA-256 mismatch for ${m.name}: got ${digest.slice(0, 16)}, expected prefix ${m.expectedSha256Prefix}`
          );
        }
        copyFileSync(m.sourcePath, join(modsDir, m.name));
        modsSha256[m.name] = digest;
        stagedNames.push(m.name);
      }
      assertNoForbiddenMods(arm.id, stagedNames);
    }

    if (arm.id === "K") {
      const cfgDir = join(gameDir, "config");
      mkdirSync(cfgDir, { recursive: true });
      writeFileSync(join(cfgDir, "angelica-modules.cfg"), "general {\n    B:hudCachingActive=false\n}\n", "ascii");
    }
    if (arm.id === "F") {
      const cfgDir = join(gameDir, "config");
      mkdirSync(cfgDir, { recursive: true });
      writeFileSync(
        join(cfgDir, "iris.properties"),
        `enableShaders=${item.shaderPack ? "true" : "false"}\nshaderPack=${item.shaderPack ?? "(internal)"}\n`,
        "ascii"
      );
    }
    if (arm.id === "F" || arm.id === "E") {
      const spRes = stageShaderPackIfNeeded({
        armId: arm.id,
        shaderPack: item.shaderPack,
        shaderpacksDir: plan.shaderpacksDir,
        gameDir,
      });
      if (spRes.warning) {
        trialWarnings.push(spRes.warning);
        console.warn(`[bench-ab] WARN: ${spRes.warning}`);
      }
    }

    const stdoutLog = join(gameDir, "stdout.log");
    const stderrLog = join(gameDir, "stderr.log");
    const env = buildTrialEnv(process.env, { platform: plat, noDgpu: opts.noDgpu });
    const tSpawnNs = Bun.nanoseconds();
    proc = Bun.spawn(plan.command, {
      cwd: gameDir,
      env,
      stdout: Bun.file(stdoutLog),
      stderr: Bun.file(stderrLog),
    });
    const childPid = proc.pid;
    const deadlineMs = Date.now() + opts.timeoutSec * 1000;

    let coldStartupMs: number | null = null;
    let worldJoinMs: number | null = null;
    let rssPeakMb: number | null = null;
    let rssSteadyMb: number | null = null;
    let drawCalls: number | null = null;
    let nativeActive: boolean | null = arm.requiresNativeActive ? false : null;
    let frameDeltasNs: number[] = [];

    const recordRss = () => {
      const rss = sampleProcessRssMb(childPid);
      if (rss !== null) {
        rssSteadyMb = Number(rss.toFixed(1));
        rssPeakMb = rssPeakMb === null ? rssSteadyMb : Math.max(rssPeakMb, rssSteadyMb);
      }
    };

    if (arm.driver === "marrow") {
      const { port, token } = await waitForControlJson(gameDir, proc, Math.max(5000, deadlineMs - Date.now()));
      // Wait for splash_done
      while (Date.now() < deadlineMs) {
        if (proc.exitCode !== null) throw new Error(`Minecraft exited early (code ${proc.exitCode})`);
        recordRss();
        if (existsSync(stdoutLog)) {
          const text = readFileSync(stdoutLog, "utf8");
          if (text.includes("[Marrow] splash_done")) {
            coldStartupMs = Number(((Bun.nanoseconds() - tSpawnNs) / 1e6).toFixed(2));
            break;
          }
        }
        const stResp = await agentHttp(port, token, "GET", "/state");
        if (stResp.status === 200) {
          const st = JSON.parse(new TextDecoder().decode(stResp.body)) as Record<string, unknown>;
          if (st.splash_done === true) {
            coldStartupMs = Number(((Bun.nanoseconds() - tSpawnNs) / 1e6).toFixed(2));
            break;
          }
        }
        await Bun.sleep(100);
      }
      if (coldStartupMs === null) throw new Error("Timed out waiting for splash_done");

      const tJoinNs = Bun.nanoseconds();
      const [cx, cy, cz, yaw, pitch] = PROTOCOL_DEFAULTS.camera;
      await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 10, timeout_ms: 30000 }), 35000);
      await agentHttp(port, token, "POST", "/act", JSON.stringify({ type: "teleport", pos: [cx, cy, cz], yaw, pitch }));
      await agentHttp(port, token, "POST", "/act", JSON.stringify({ type: "set_time", ticks: PROTOCOL_DEFAULTS.world_time_ticks, lock: true }));
      await agentHttp(port, token, "POST", "/act", JSON.stringify({ type: "set_weather", kind: "clear", ticks: 1200000 }));
      await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 60, timeout_ms: 30000 }), 35000);
      worldJoinMs = Number(((Bun.nanoseconds() - tJoinNs) / 1e6).toFixed(2));

      const stResp = await agentHttp(port, token, "GET", "/state");
      if (stResp.status === 200) {
        const st = JSON.parse(new TextDecoder().decode(stResp.body)) as Record<string, unknown>;
        if (Array.isArray(st.viewport) && st.viewport.length === 2) {
          actualGlRes = `${st.viewport[0]}x${st.viewport[1]}`;
        }
        if (typeof st.gl_vendor === "string") glVendor = st.gl_vendor;
        if (typeof st.gl_renderer === "string") glRenderer = st.gl_renderer;
        if (typeof st.gl_version === "string") glVersion = st.gl_version;
        const bootUs = typeof st.boot_us === "number" ? st.boot_us : 0;
        const traps = typeof st.trap_count === "number" ? st.trap_count : 0;
        nativeActive = bootUs > 0 && traps === 0 && st.native_active !== false;
      }
      if (actualGlRes !== item.resolution) {
        const scaleHint =
          plan.displayScale !== 1
            ? ` (logical ${plan.logicalWidth}x${plan.logicalHeight} @ display-scale ${plan.displayScale}; adjust with --display-scale)`
            : "";
        throw new Error(`invalid_resolution: actual ${actualGlRes} != requested ${item.resolution}${scaleHint}`);
      }

      // Warmup
      await agentHttp(
        port,
        token,
        "POST",
        "/wait",
        JSON.stringify({ frames: opts.warmupFrames, timeout_ms: 60000 }),
        65000
      );

      // Measure consecutive frame deltas
      for (let f = 0; f < opts.measuredFrames; f++) {
        await agentHttp(port, token, "POST", "/wait", JSON.stringify({ frames: 1, timeout_ms: 15000 }), 20000);
        const br = await agentHttp(port, token, "GET", "/bench");
        if (br.status === 200) {
          const b = JSON.parse(new TextDecoder().decode(br.body)) as Record<string, unknown>;
          const fm = typeof b.frame_ms === "number" && Number.isFinite(b.frame_ms) && b.frame_ms > 0 ? b.frame_ms : null;
          if (fm !== null) frameDeltasNs.push(fm * 1e6);
          if (typeof b.draw_calls === "number" && Number.isFinite(b.draw_calls)) drawCalls = b.draw_calls;
        }
        if (f % 30 === 0) recordRss();
      }
      recordRss();

      // 1 post-window verification screenshot
      try {
        const shot = await agentHttp(port, token, "GET", "/screenshot?stage=final", "", 20000);
        if (shot.status === 200 && shot.body.byteLength > 8) {
          writeFileSync(verifyPngLocal, shot.body);
        }
      } catch {
        // Leave verify PNG absent if GPU readback unavailable
      }

      // Clean quit
      try {
        await agentHttp(port, token, "POST", "/act", JSON.stringify({ type: "quit" }), 5000);
      } catch {
        // Ignore if already shutting down
      }
      await Promise.race([proc.exited, Bun.sleep(15000)]);
      await killOwnPid(proc, childPid);
    } else {
      // Probe arm: wait for process exit and parse trial.json
      const trialJsonPath = join(gameDir, "trial.json");
      while (Date.now() < deadlineMs) {
        recordRss();
        if (coldStartupMs === null && existsSync(stdoutLog)) {
          const text = readFileSync(stdoutLog, "utf8");
          if (text.includes("[BenchProbe] splash_done")) {
            coldStartupMs = Number(((Bun.nanoseconds() - tSpawnNs) / 1e6).toFixed(2));
          }
        }
        if (proc.exitCode !== null) break;
        await Bun.sleep(250);
      }
      if (proc.exitCode === null) {
        await killOwnPid(proc, childPid);
        throw new Error(`Probe trial timed out after ${opts.timeoutSec}s`);
      }
      if (!existsSync(trialJsonPath)) {
        throw new Error(`bench-probe.jar exited with code ${proc.exitCode} without writing trial.json`);
      }
      const probe = readJsonReadOnly<Record<string, unknown>>(trialJsonPath);
      const probeMeta = extractProbeTrialMetadata(probe);
      glVendor = probeMeta.gl_vendor;
      glRenderer = probeMeta.gl_renderer;
      glVersion = probeMeta.gl_version;
      verifyPngWritten = probeMeta.verify_png_written;
      verifySha = probeMeta.verify_png_sha256;
      hudHidden = probeMeta.hud_hidden;
      handHidden = probeMeta.hand_hidden;
      if (typeof probe.gl_width === "number" && typeof probe.gl_height === "number") {
        actualGlRes = `${probe.gl_width}x${probe.gl_height}`;
      }
      if (actualGlRes !== item.resolution) {
        const scaleHint =
          plan.displayScale !== 1
            ? ` (logical ${plan.logicalWidth}x${plan.logicalHeight} @ display-scale ${plan.displayScale}; adjust with --display-scale)`
            : "";
        throw new Error(`invalid_resolution: actual ${actualGlRes} != requested ${item.resolution}${scaleHint}`);
      }
      if (typeof probe.cold_startup_ms === "number" && Number.isFinite(probe.cold_startup_ms)) {
        coldStartupMs = probe.cold_startup_ms;
      }
      if (typeof probe.world_join_ms === "number" && Number.isFinite(probe.world_join_ms)) {
        worldJoinMs = probe.world_join_ms;
      }
      if (typeof probe.draw_calls_per_frame === "number" && Number.isFinite(probe.draw_calls_per_frame)) {
        drawCalls = probe.draw_calls_per_frame;
      }
      if (!Array.isArray(probe.frame_ns)) {
        throw new Error(`trial.json missing numeric frame_ns array`);
      }
      frameDeltasNs = probe.frame_ns.filter((v): v is number => typeof v === "number" && Number.isFinite(v) && v > 0);
    }

    if (frameDeltasNs.length === 0) {
      throw new Error("No valid frame deltas captured");
    }
    const stats = computeFrameStats(frameDeltasNs);

    if (existsSync(verifyPngLocal)) {
      verifyPngWritten = true;
      verifySha = sha256FileHex(verifyPngLocal);
      mkdirSync(archiveDir, { recursive: true });
      verifyPngArchive = join(archiveDir, `${item.tag}-verify.png`);
      copyFileSync(verifyPngLocal, verifyPngArchive);
      if (arm.id === "A" && item.shaderPack === null && !armAVerifyPngByRes.has(item.resolution)) {
        armAVerifyPngByRes.set(item.resolution, verifyPngArchive);
      } else if (["B", "C", "D"].includes(arm.id) && item.shaderPack === null) {
        const refPng = armAVerifyPngByRes.get(item.resolution);
        if (refPng && existsSync(refPng)) {
          const diff = comparePngFiles(verifyPngArchive, refPng, { threshold: 0.001, allowedRoot: archiveDir });
          if (diff.warning) {
            trialWarnings.push(diff.warning);
          }
          if (diff.skippedReason !== null) {
            trialWarnings.push(`Skipped verify_mae_vs_arm_a: ${diff.skippedReason}`);
          } else {
            if (diff.rgba_mae !== null) {
              verifyRgbaMae = Number(diff.rgba_mae.toFixed(6));
              verifyMae = verifyRgbaMae;
            } else if (diff.mae !== null) {
              verifyMae = Number(diff.mae.toFixed(6));
            }
            if (diff.rgb_mae !== null) {
              verifyRgbMae = Number(diff.rgb_mae.toFixed(6));
            }
            if (!opts.asJson) {
              console.log(
                `[bench-ab]   verify diff vs Arm A: rgb_mae=${fmtCell(verifyRgbMae, 6)} rgba_mae=${fmtCell(verifyRgbaMae, 6)}`
              );
            }
          }
        }
      }
    }

    const valid =
      actualGlRes === item.resolution &&
      (!arm.requiresNativeActive || nativeActive === true) &&
      frameDeltasNs.length >= opts.measuredFrames;

    return {
      trial: {
        trial_index: item.trialIndex,
        schedule_index: item.scheduleIndex,
        status: valid ? "ok" : "invalid",
        error: valid ? null : `Validation failed (res=${actualGlRes}, native=${String(nativeActive)}, frames=${frameDeltasNs.length})`,
        actual_gl_res: actualGlRes,
        frame_count: frameDeltasNs.length,
        avg_fps: Number(stats.avg_fps.toFixed(3)),
        median_fps: Number(stats.median_fps.toFixed(3)),
        p1_low_fps: Number(stats.p1_low_fps.toFixed(3)),
        p5_low_fps: Number(stats.p5_low_fps.toFixed(3)),
        p95_low_fps: Number(stats.p95_low_fps.toFixed(3)),
        p1_ms: Number(stats.p1_ms.toFixed(4)),
        p5_ms: Number(stats.p5_ms.toFixed(4)),
        p50_ms: Number(stats.p50_ms.toFixed(4)),
        p95_ms: Number(stats.p95_ms.toFixed(4)),
        p99_ms: Number(stats.p99_ms.toFixed(4)),
        rss_mb_steady: rssSteadyMb,
        rss_mb_peak: rssPeakMb,
        cold_startup_ms: coldStartupMs,
        world_join_ms: worldJoinMs,
        draw_calls_per_frame: drawCalls,
        native_active: nativeActive,
        gl_vendor: glVendor,
        gl_renderer: glRenderer,
        gl_version: glVersion,
        verify_png_written: verifyPngWritten,
        verify_png_sha256: verifySha,
        verify_png_path: verifyPngArchive,
        verify_mae_vs_arm_a: verifyMae,
        verify_rgb_mae_vs_arm_a: verifyRgbMae,
        verify_rgba_mae_vs_arm_a: verifyRgbaMae,
        arm_java_version: armJavaVersion,
        arm_lwjgl_version: armLwjglVersion,
        hud_hidden: hudHidden,
        hand_hidden: handHidden,
        idle_cpu_pct: idle.cpu_busy_pct,
        idle_gpu_pct: idle.gpu_util_pct,
        thermal_pressure: idle.thermal_pressure,
        elapsed_ms: Math.round(performance.now() - tStartMs),
      },
      modsSha256,
      verifyPngArchive,
      warnings: trialWarnings,
    };
  } catch (err) {
    if (verifyPngArchive === null && existsSync(verifyPngLocal)) {
      try {
        verifyPngWritten = true;
        if (verifySha === null) verifySha = sha256FileHex(verifyPngLocal);
        mkdirSync(archiveDir, { recursive: true });
        verifyPngArchive = join(archiveDir, `${item.tag}-verify.png`);
        copyFileSync(verifyPngLocal, verifyPngArchive);
      } catch (archErr) {
        trialWarnings.push(
          `Failed to archive verify.png on error for ${item.tag}: ${archErr instanceof Error ? archErr.message : String(archErr)}`
        );
      }
    }
    return {
      trial: {
        trial_index: item.trialIndex,
        schedule_index: item.scheduleIndex,
        status: "error",
        error: err instanceof Error ? err.message : String(err),
        actual_gl_res: actualGlRes,
        frame_count: 0,
        avg_fps: null,
        median_fps: null,
        p1_low_fps: null,
        p5_low_fps: null,
        p95_low_fps: null,
        p1_ms: null,
        p5_ms: null,
        p50_ms: null,
        p95_ms: null,
        p99_ms: null,
        rss_mb_steady: null,
        rss_mb_peak: null,
        cold_startup_ms: null,
        world_join_ms: null,
        draw_calls_per_frame: null,
        native_active: null,
        gl_vendor: glVendor,
        gl_renderer: glRenderer,
        gl_version: glVersion,
        verify_png_written: verifyPngWritten,
        verify_png_sha256: verifySha,
        verify_png_path: verifyPngArchive,
        verify_mae_vs_arm_a: verifyMae,
        verify_rgb_mae_vs_arm_a: verifyRgbMae,
        verify_rgba_mae_vs_arm_a: verifyRgbaMae,
        arm_java_version: armJavaVersion,
        arm_lwjgl_version: armLwjglVersion,
        hud_hidden: hudHidden,
        hand_hidden: handHidden,
        idle_cpu_pct: idle.cpu_busy_pct,
        idle_gpu_pct: idle.gpu_util_pct,
        thermal_pressure: idle.thermal_pressure,
        elapsed_ms: Math.round(performance.now() - tStartMs),
      },
      modsSha256,
      verifyPngArchive,
      warnings: trialWarnings,
    };
  } finally {
    if (proc !== null) {
      await killOwnPid(proc, proc.pid);
    }
    try {
      assertSafeIsolatedGameDir(gameDir, tempRoot, protectedRoots, plat);
      rmSync(gameDir, { recursive: true, force: true });
    } catch {
      // Never delete outside tempRoot; ignore transient OS lock after kill
    }
  }
}

async function executeRun(opts: RunOptions): Promise<number> {
  const outAbs = resolve(opts.outPath);
  if (existsSync(outAbs) && !opts.force) {
    console.error(`Refusing to overwrite existing receipt "${outAbs}" without --force.`);
    return 2;
  }

  const profile = MACHINE_PROFILES[opts.machine];
  const schedule = buildInterleavedSchedule(opts.arms, opts.resolutions, opts.runs, opts.packFilter);
  const runId = `run-${new Date().toISOString().replace(/[:.]/g, "-")}-${process.pid}`;
  const tempRoot = opts.tempRoot ?? profile.tempRoot;
  const archiveDir = join(tempRoot, runId, "verify");
  const armAVerifyPngByRes = new Map<string, string>();
  const cellMap = new Map<string, { item: TrialScheduleItem; trials: TrialRecord[]; modsSha256: Record<string, string> }>();
  const runWarnings = new Set<string>();
  const envPrism = process.env.MARROW_PRISM_DIR || process.env.PRISM_ROOT;
  const effectivePrismRoot = opts.prismRoot ?? (envPrism || profile.prismRoot);
  const java21Candidate = javaPathForSlot(profile, "java21", null, effectivePrismRoot);
  const lwjgl333Meta = join(effectivePrismRoot, "meta", "org.lwjgl3", "3.3.3.json");
  const pairedRuntime = resolvePairedRuntimeOverrides(
    opts.arms,
    { hasJava21: existsSync(java21Candidate), hasLwjgl333: existsSync(lwjgl333Meta) },
    Boolean(opts.javaExe)
  );
  for (const n of pairedRuntime.notes) {
    runWarnings.add(n);
    if (!opts.asJson) console.log(`[bench-ab] NOTE: ${n}`);
  }

  let lastTrialEndMs = 0;
  for (const item of schedule) {
    if (profile.cooldownSec > 0 && lastTrialEndMs > 0) {
      const elapsedSec = (Date.now() - lastTrialEndMs) / 1000;
      const waitSec = profile.cooldownSec - elapsedSec;
      if (waitSec > 0) {
        console.log(`[bench-ab] Cooldown on ${opts.machine}: waiting ${Math.ceil(waitSec)}s...`);
        await Bun.sleep(Math.ceil(waitSec * 1000));
      }
    }

    const idle = await sampleIdleState({ sampleMs: opts.idleSampleMs });
    if (!idle.ok && !opts.allowBusy) {
      console.error(`[bench-ab] Idle gate failed before ${item.tag}:`);
      for (const w of idle.warnings) console.error(`  - ${w}`);
      console.error(`Pass --allow-busy to override (not valid for official parity receipts).`);
      return 1;
    }

    console.log(`[bench-ab] [${item.scheduleIndex + 1}/${schedule.length}] Running ${item.tag}...`);
    const res = await runSingleTrial(item, opts, runId, armAVerifyPngByRes, archiveDir, idle, pairedRuntime.overrides[item.arm]);
    lastTrialEndMs = Date.now();
    for (const w of res.warnings) runWarnings.add(w);

    const cellKey = `${item.arm}|${item.resolution}|${item.shaderPack ?? ""}`;
    const existing = cellMap.get(cellKey) ?? { item, trials: [], modsSha256: {} };
    existing.trials.push(res.trial);
    if (Object.keys(res.modsSha256).length > 0) existing.modsSha256 = res.modsSha256;
    cellMap.set(cellKey, existing);

    const maeNote =
      res.trial.verify_rgb_mae_vs_arm_a !== null && res.trial.verify_rgb_mae_vs_arm_a !== undefined
        ? ` rgb_mae=${fmtCell(res.trial.verify_rgb_mae_vs_arm_a, 6)} rgba_mae=${fmtCell(res.trial.verify_rgba_mae_vs_arm_a, 6)}`
        : res.trial.verify_mae_vs_arm_a !== null
          ? ` rgba_mae=${fmtCell(res.trial.verify_mae_vs_arm_a, 6)}`
          : "";
    console.log(
      `[bench-ab]   status=${res.trial.status} med_fps=${fmtCell(res.trial.median_fps, 1)} p1=${fmtCell(res.trial.p1_low_fps, 1)} rss=${fmtCell(res.trial.rss_mb_steady, 1)}MB${maeNote}${res.trial.error ? ` err="${res.trial.error}"` : ""}`
    );
  }

  const armEntries: ArmReceiptEntry[] = [];
  for (const { item, trials, modsSha256 } of cellMap.values()) {
    const spec = ARMS[item.arm];
    const allOk = trials.length === opts.runs && trials.every((t) => t.status === "ok");
    const median = allOk ? aggregateTrials(trials, spec.requiresNativeActive) : emptyMedian();
    armEntries.push({
      arm: spec.id,
      machine: opts.machine,
      label: spec.label,
      short_label: spec.shortLabel,
      mc_version: spec.mcVersion,
      loader: spec.loader,
      world: spec.world,
      gc: spec.gc,
      heap_mb: opts.heapMb,
      shader_pack: item.shaderPack,
      requested_res: item.resolution,
      actual_gl_res: allOk ? item.resolution : null,
      status: allOk ? "complete" : "invalid",
      blocker: spec.blocker,
      mods_sha256: modsSha256,
      median,
      trials,
    });
  }

  if (opts.cleanVerify) {
    for (const entry of armEntries) {
      for (const t of entry.trials) {
        t.verify_png_path = null;
      }
    }
  }
  for (const mw of detectRuntimeMismatches(armEntries)) {
    runWarnings.add(mw);
    console.warn(`[bench-ab] WARN: ${mw}`);
  }

  const git = readLocalGitHead();
  const java25Candidate = javaPathForSlot(profile, "java25", opts.javaExe, effectivePrismRoot);
  const sampleJava = existsSync(java25Candidate) ? java25Candidate : java21Candidate;
  const hostInfo = probeLocalHost(opts.machine, sampleJava);
  if (hostInfo.gl_version === null) {
    for (const entry of armEntries) {
      const hit = entry.trials.find((t) => typeof t.gl_version === "string" && t.gl_version.length > 0);
      if (hit?.gl_version) {
        hostInfo.gl_version = hit.gl_version;
        break;
      }
    }
  }
  const allComplete = armEntries.every((e) => e.status === "complete");
  const primaryGc: GcMode = opts.arms.every((a) => ARMS[a].gc === "zgc") ? "zgc" : "g1";

  const receipt: AbReceipt = {
    schema_version: SCHEMA_VERSION,
    generated_at: new Date().toISOString(),
    repo_head: git.head,
    repo_dirty: git.dirty,
    status: allComplete ? "complete" : "invalid",
    ...(runWarnings.size > 0 ? { notes: [...runWarnings] } : {}),
    protocol: {
      world: opts.arms.length === 1 ? ARMS[opts.arms[0]!].world : PROTOCOL_DEFAULTS.world,
      camera: [...PROTOCOL_DEFAULTS.camera],
      world_time_ticks: PROTOCOL_DEFAULTS.world_time_ticks,
      render_distance: opts.renderDistance,
      simulation_distance: opts.renderDistance,
      warmup_frames: opts.warmupFrames,
      measured_frames: opts.measuredFrames,
      runs_per_cell: opts.runs,
      interleaved: true,
      audio_driver: "null",
      hide_hud: true,
      hide_hand: true,
      heap_mb: opts.heapMb,
      gc: primaryGc,
    },
    host: hostInfo,
    arms: armEntries,
  };

  const errs = validateReceipt(receipt);
  if (errs.length > 0) {
    console.error(`[bench-ab] Generated receipt failed schema validation:\n${errs.map((e) => `  - ${e}`).join("\n")}`);
    return 1;
  }

  mkdirSync(dirname(outAbs), { recursive: true });
  const tmpOut = `${outAbs}.${process.pid}.tmp`;
  writeFileSync(tmpOut, JSON.stringify(receipt, null, 2) + "\n", "utf8");
  renameSync(tmpOut, outAbs);

  const runDir = join(tempRoot, runId);
  if (opts.cleanVerify) {
    try {
      rmSync(runDir, { recursive: true, force: true });
    } catch (err) {
      console.warn(`[bench-ab] WARN: Failed to remove run temp directory ${runDir}: ${err instanceof Error ? err.message : String(err)}`);
    }
  } else {
    let archivedCount = 0;
    try {
      if (existsSync(archiveDir)) {
        archivedCount = readdirSync(archiveDir).filter((f) => f.endsWith(".png")).length;
      }
    } catch {
      archivedCount = 0;
    }
    if (archivedCount === 0) {
      try {
        rmSync(runDir, { recursive: true, force: true });
      } catch (err) {
        console.warn(`[bench-ab] WARN: Failed to remove empty run temp directory ${runDir}: ${err instanceof Error ? err.message : String(err)}`);
      }
    } else if (!opts.asJson) {
      console.log(`[bench-ab] Preserved ${archivedCount} verification PNG(s) in: ${archiveDir} (pass --clean-verify to delete)`);
    }
  }

  if (opts.asJson) {
    console.log(JSON.stringify(receipt, null, 2));
  } else {
    console.log(`\nWrote receipt: ${outAbs}\n`);
    console.log(formatSummaryMarkdown(receipt, true));
  }
  return allComplete ? 0 : 1;
}

function runSelfTest(): number {
  const results: { name: string; ok: boolean; detail: string }[] = [];
  const check = (name: string, fn: () => string | void) => {
    try {
      const detail = fn() ?? "ok";
      results.push({ name, ok: true, detail });
    } catch (err) {
      results.push({ name, ok: false, detail: err instanceof Error ? err.message : String(err) });
    }
  };
  function assert(cond: unknown, msg: string): asserts cond {
    if (!cond) throw new Error(msg);
  }
  const assertClose = (a: number, b: number, eps: number, label: string) => {
    if (Math.abs(a - b) > eps) throw new Error(`${label}: got ${a}, expected ${b} (+/- ${eps})`);
  };

  check("receipt_schema_and_coverage", () => {
    assert(existsSync(DEFAULT_RECEIPT_PATH), `Missing receipt file: ${DEFAULT_RECEIPT_PATH}`);
    const raw = readFileSync(DEFAULT_RECEIPT_PATH, "utf8");
    const parsed = JSON.parse(raw) as AbReceipt;
    const errs = validateReceipt(parsed);
    assert(errs.length === 0, `Schema errors:\n${errs.join("\n")}`);
    assert(parsed.status === "pending", `Expected top-level status "pending", got "${parsed.status}"`);
    assert(parsed.protocol.world === "blood_bench", "Expected world=blood_bench");
    assert(JSON.stringify(parsed.protocol.camera) === JSON.stringify([16.5, 84.0, -95.5, -88.0, 5.0]), "Camera mismatch");
    assert(parsed.protocol.world_time_ticks === 4500, "world_time_ticks must be 4500");
    assert(parsed.protocol.render_distance === 12, "render_distance must be 12");
    assert(parsed.protocol.simulation_distance === 12, "simulation_distance must be 12");
    assert(parsed.protocol.warmup_frames === 120, "warmup_frames must be 120");
    assert(parsed.protocol.measured_frames === 300, "measured_frames must be 300");
    assert(parsed.protocol.runs_per_cell === 3, "runs_per_cell must be 3");
    assert(parsed.protocol.interleaved === true, "interleaved must be true");
    assert(parsed.protocol.audio_driver === "null", "audio_driver must be null");
    assert(parsed.hosts && ALL_MACHINES.every((m) => Boolean(parsed.hosts?.[m])), "All 3 machines missing in hosts");

    for (const m of ALL_MACHINES) {
      for (const reqArm of ["A", "C", "D", "I", "J", "K"] as ArmId[]) {
        const hit = parsed.arms.find((e) => e.machine === m && e.arm === reqArm && e.requested_res === "1920x1080");
        assert(Boolean(hit), `Missing ${m} 1920x1080 Arm ${reqArm}`);
      }
    }
    const adaisUltra = parsed.arms.find((e) => e.machine === "adais" && e.arm === "C" && e.requested_res === "3440x1440");
    assert(Boolean(adaisUltra), "Missing adais 3440x1440 Arm C");
    return `${parsed.arms.length} arm entries across 3 machines valid`;
  });

  check("zero_fabrication_guard", () => {
    const parsed = JSON.parse(readFileSync(DEFAULT_RECEIPT_PATH, "utf8")) as AbReceipt;
    let nullCount = 0;
    for (const entry of parsed.arms) {
      assert(entry.status === "pending", `Arm ${entry.machine}/${entry.arm} is not pending`);
      assert(entry.actual_gl_res === null, `Arm ${entry.machine}/${entry.arm} actual_gl_res must be null`);
      assert(entry.trials.length === 0, `Arm ${entry.machine}/${entry.arm} trials must be empty`);
      for (const [k, v] of Object.entries(entry.median)) {
        assert(v === null, `Arm ${entry.machine}/${entry.arm} median.${k} is non-null: ${String(v)}`);
        nullCount++;
      }
    }

    // Negative tests: fabricated metric, actual_gl_res, trials on pending, res clamp, native_active=false
    const fake1 = structuredClone(parsed);
    fake1.arms[0]!.median.median_fps = 999.9;
    assert(validateReceipt(fake1).length > 0, "Validator failed to reject fabricated median_fps on pending arm");

    const fake2 = structuredClone(parsed);
    fake2.arms[0]!.actual_gl_res = "1920x1080";
    assert(validateReceipt(fake2).length > 0, "Validator failed to reject non-null actual_gl_res on pending arm");

    const fake3 = structuredClone(parsed);
    fake3.status = "complete";
    fake3.arms[0]!.status = "complete";
    fake3.arms[0]!.requested_res = "3440x1440";
    fake3.arms[0]!.actual_gl_res = "3440x1421";
    assert(validateReceipt(fake3).some((e) => e.includes("actual_gl_res")), "Validator failed to reject clamped resolution");

    const fake4 = structuredClone(parsed);
    fake4.status = "complete";
    const armC = fake4.arms.find((e) => e.arm === "C")!;
    armC.status = "complete";
    armC.actual_gl_res = armC.requested_res;
    armC.median.native_active = false;
    assert(validateReceipt(fake4).some((e) => e.includes("native_active")), "Validator failed to reject native_active=false on Arm C");

    return `${nullCount} metric slots strictly null; 4/4 negative guards caught`;
  });

  check("zero_em_dashes", () => {
    const receiptRaw = readFileSync(DEFAULT_RECEIPT_PATH, "utf8");
    const scriptRaw = readFileSync(resolve(import.meta.path), "utf8");
    assert(!receiptRaw.includes("\u2014"), "Found em dash (U+2014) in vessel_ab_parity.json");
    assert(!scriptRaw.includes("\u2014"), "Found em dash (U+2014) in bench_ab.ts");
    return "0 em dashes in runner and receipt";
  });

  check("interleaved_arm_ordering", () => {
    const sched = buildInterleavedSchedule(["A", "B", "C", "D"], ["1920x1080"], 3);
    assert(sched.length === 12, `Expected 12 scheduled trials, got ${sched.length}`);
    const order = sched.map((s) => s.arm).join(",");
    assert(order === "A,B,C,D,A,B,C,D,A,B,C,D", `Expected interleaved A,B,C,D x3, got ${order}`);
    const trials = sched.map((s) => s.trialIndex).join(",");
    assert(trials === "0,0,0,0,1,1,1,1,2,2,2,2", `Expected trial indices 0..0,1..1,2..2, got ${trials}`);

    const shaded = buildInterleavedSchedule(["E", "F"], ["1920x1080"], 2);
    assert(shaded.length === 12, `Expected 12 shaded trials (2 arms * 3 packs * 2 runs), got ${shaded.length}`);
    return "A,B,C,D x3 interleaved + E/F 3-pack expansion verified";
  });

  check("options_txt_and_silent_audio_env", () => {
    const opt121 = renderOptionsTxt({ mcVersion: "1.21.1", width: 1920, height: 1080, fullscreen: false });
    const lines121 = opt121.trim().split("\n");
    assert(CANONICAL_OPTIONS_REQUIRED_KEYS.length === 26, `Expected 26 canonical keys, got ${CANONICAL_OPTIONS_REQUIRED_KEYS.length}`);
    assert(lines121.length === CANONICAL_OPTIONS_REQUIRED_KEYS.length, `Expected ${CANONICAL_OPTIONS_REQUIRED_KEYS.length} lines, got ${lines121.length}`);
    const map121 = new Map(lines121.map((l) => {
      const i = l.indexOf(":");
      return [l.slice(0, i), l.slice(i + 1)];
    }));
    for (const k of CANONICAL_OPTIONS_REQUIRED_KEYS) {
      assert(map121.has(k), `Missing canonical options.txt key: ${k}`);
    }
    assert(map121.get("version") === "3955", "1.21.1 version must be 3955");
    assert(map121.get("enableVsync") === "false", "enableVsync must be false");
    assert(map121.get("maxFps") === "260", "maxFps must be 260");
    assert(map121.get("renderDistance") === "12", "renderDistance must be 12");
    assert(map121.get("simulationDistance") === "12", "simulationDistance must be 12");
    assert(map121.get("pauseOnLostFocus") === "false", "pauseOnLostFocus must be false");
    assert(map121.get("fboEnable") === "true", "fboEnable must be true");
    assert(map121.get("soundCategory_master") === "0.0", "soundCategory_master must be 0.0");
    assert(map121.get("soundCategory_music") === "0.0", "soundCategory_music must be 0.0");
    assert(map121.get("tutorialStep") === "none", "tutorialStep must be none");
    assert(map121.get("narrator") === "0", "narrator must be 0");
    assert(map121.get("onboardAccessibility") === "false", "onboardAccessibility must be false");
    assert(map121.get("inactivityFpsLimit") === '"minimized"', 'inactivityFpsLimit must be "minimized"');

    const opt26 = renderOptionsTxt({ mcVersion: "26.1.2", width: 3440, height: 1440, fullscreen: true });
    assert(opt26.trim().split("\n").length === CANONICAL_OPTIONS_REQUIRED_KEYS.length, "26.1.2 options.txt line count mismatch");
    assert(opt26.includes("version:4790\n"), "26.1.2 version must be 4790");
    assert(opt26.includes("fullscreen:true\n"), "fullscreen:true expected for 3440x1440");
    assert(opt26.includes("onboardAccessibility:false\n"), "26.1.2 missing onboardAccessibility:false");
    assert(opt26.includes('inactivityFpsLimit:"minimized"\n'), '26.1.2 missing inactivityFpsLimit:"minimized"');

    const opt17 = renderOptionsTxt({ mcVersion: "1.7.10", width: 1920, height: 1080, fullscreen: false });
    const lines17 = opt17.trim().split("\n");
    assert(lines17.length === 23, `Expected 23 lines for 1.7.10 options.txt, got ${lines17.length}`);
    assert(opt17.includes("fboEnable:true\n"), "1.7.10 missing fboEnable:true");
    assert(opt17.includes("soundCategory_music:0.0\n"), "1.7.10 missing soundCategory_music:0.0");
    assert(!opt17.includes("version:"), "1.7.10 should omit version key");
    assert(!opt17.includes("onboardAccessibility:"), "1.7.10 should omit onboardAccessibility");
    assert(!opt17.includes("inactivityFpsLimit:"), "1.7.10 should omit inactivityFpsLimit");

    const envWin = buildTrialEnv({ ALSOFT_DRIVERS: "wasapi", FOO: "bar" }, { platform: "win32" });
    assert(envWin.ALSOFT_DRIVERS === "null", "buildTrialEnv must override ALSOFT_DRIVERS to null");
    assert(envWin.SHIM_MCCOMPAT === WINDOWS_DGPU_SHIM_MCCOMPAT, "buildTrialEnv must default SHIM_MCCOMPAT=0x800000001 on win32");
    const envWinCustom = buildTrialEnv({ SHIM_MCCOMPAT: "0x0" }, { platform: "win32" });
    assert(envWinCustom.SHIM_MCCOMPAT === "0x0", "buildTrialEnv must preserve explicit SHIM_MCCOMPAT on win32");
    const envWinNoDgpu = buildTrialEnv({}, { platform: "win32", noDgpu: true });
    assert(envWinNoDgpu.SHIM_MCCOMPAT === undefined, "buildTrialEnv must omit SHIM_MCCOMPAT when noDgpu is true");
    assert(envWinNoDgpu.ALSOFT_DRIVERS === "null", "buildTrialEnv must keep ALSOFT_DRIVERS=null when noDgpu is true");
    const envMac = buildTrialEnv({ ALSOFT_DRIVERS: "coreaudio" }, { platform: "darwin" });
    assert(envMac.ALSOFT_DRIVERS === "null", "buildTrialEnv must override ALSOFT_DRIVERS on darwin");
    assert(envMac.SHIM_MCCOMPAT === undefined, "buildTrialEnv must not set SHIM_MCCOMPAT on darwin");

    return `${lines121.length} pinned keys (1.21.1/26.1.2) + ${lines17.length} (1.7.10) + ALSOFT_DRIVERS/SHIM_MCCOMPAT verified`;
  });

  check("hostname_rules_retina_classifiers_and_shaderpacks", () => {
    // Hostname normalization (.localdomain and .local)
    assert(detectLocalMachine("Lukes-Air.localdomain") === "air", "Lukes-Air.localdomain must map to air");
    assert(detectLocalMachine("Lukes-Air.local") === "air", "Lukes-Air.local must map to air");
    assert(detectLocalMachine("Lukes-Air.localdomain.") === "air", "Lukes-Air.localdomain. must map to air");
    assert(detectLocalMachine("MacBook-Air") === "air", "MacBook-Air must map to air");
    assert(detectLocalMachine("BLADE.localdomain") === "blade", "BLADE.localdomain must map to blade");
    assert(detectLocalMachine("adais.local") === "adais", "adais.local must map to adais");
    assert(detectLocalMachine("unknown-host.localdomain") === null, "unknown host must map to null");

    // Prism OS/arch rule matching (LWJGL 3.4.1 osx-arm64, osx-x64, windows-arm64, windows-x64)
    const macArm = { platform: "darwin" as const, arch: "arm64" as const };
    const macX64 = { platform: "darwin" as const, arch: "x64" as const };
    const winArm = { platform: "win32" as const, arch: "arm64" as const };
    const winX64 = { platform: "win32" as const, arch: "x64" as const };
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "osx-arm64" } }], macArm), "darwin/arm64 must allow osx-arm64");
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "osx" } }], macArm), "darwin/arm64 must allow osx");
    assert(!ruleAllowsProfile([{ action: "allow", os: { name: "osx-x64" } }], macArm), "darwin/arm64 must reject osx-x64");
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "osx-x64" } }], macX64), "darwin/x64 must allow osx-x64");
    assert(!ruleAllowsProfile([{ action: "allow", os: { name: "osx-arm64" } }], macX64), "darwin/x64 must reject osx-arm64");
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "windows-arm64" } }], winArm), "win32/arm64 must allow windows-arm64");
    assert(!ruleAllowsProfile([{ action: "allow", os: { name: "windows-x64" } }], winArm), "win32/arm64 must reject windows-x64");
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "windows-x64" } }], winX64), "win32/x64 must allow windows-x64");
    assert(ruleAllowsProfile([{ action: "allow", os: { name: "windows" } }], winX64), "win32/x64 must allow windows");
    assert(!ruleAllowsProfile([{ action: "allow", os: { name: "windows-arm64" } }], winX64), "win32/x64 must reject windows-arm64");

    // Retina scaleFactor = 2 on air (1920x1080 physical -> 960x540 logical)
    const airPlan = buildLaunchPlan({ machine: "air", arm: "A", width: 1920, height: 1080 });
    assert(airPlan.displayScale === 2, `air default displayScale must be 2, got ${airPlan.displayScale}`);
    assert(airPlan.width === 1920 && airPlan.height === 1080, "air physical plan width/height must remain 1920x1080");
    assert(airPlan.logicalWidth === 960 && airPlan.logicalHeight === 540, `air logical size must be 960x540, got ${airPlan.logicalWidth}x${airPlan.logicalHeight}`);
    const wIdx = airPlan.gameArgs.indexOf("--width");
    const hIdx = airPlan.gameArgs.indexOf("--height");
    assert(wIdx >= 0 && airPlan.gameArgs[wIdx + 1] === "960", `air --width must be 960, got ${airPlan.gameArgs[wIdx + 1]}`);
    assert(hIdx >= 0 && airPlan.gameArgs[hIdx + 1] === "540", `air --height must be 540, got ${airPlan.gameArgs[hIdx + 1]}`);
    assert(airPlan.optionsTxt.includes("overrideWidth:960\n"), "air options.txt must set overrideWidth:960");
    assert(airPlan.optionsTxt.includes("overrideHeight:540\n"), "air options.txt must set overrideHeight:540");
    assert(airPlan.env.SHIM_MCCOMPAT === undefined, "air plan must not set SHIM_MCCOMPAT");

    const air1x = buildLaunchPlan({ machine: "air", arm: "A", width: 1920, height: 1080, displayScale: 1 });
    assert(air1x.logicalWidth === 1920 && air1x.logicalHeight === 1080, "air displayScale=1 must keep 1920x1080 logical");
    assert(air1x.gameArgs[air1x.gameArgs.indexOf("--width") + 1] === "1920", "air displayScale=1 --width must be 1920");

    const bladePlan = buildLaunchPlan({ machine: "blade", arm: "A", width: 1920, height: 1080 });
    assert(bladePlan.displayScale === 1 && bladePlan.logicalWidth === 1920 && bladePlan.logicalHeight === 1080, "blade default displayScale must be 1");
    assert(bladePlan.env.SHIM_MCCOMPAT === WINDOWS_DGPU_SHIM_MCCOMPAT, "blade plan must default SHIM_MCCOMPAT=0x800000001");
    const bladeNoDgpu = buildLaunchPlan({ machine: "blade", arm: "A", width: 1920, height: 1080, noDgpu: true });
    assert(bladeNoDgpu.env.SHIM_MCCOMPAT === undefined, "blade noDgpu plan must omit SHIM_MCCOMPAT");

    // 1.7.10 native-only classifier libraries (no .downloads.artifact.path) + Arm F/E shaderpack staging
    const scratch = mkdtempSync(join(tmpdir(), "marrow-bench-selftest-"));
    try {
      const metaDir = join(scratch, "meta", "org.lwjgl");
      const libsDir = join(scratch, "libraries");
      mkdirSync(metaDir, { recursive: true });
      const jarRel = "org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar";
      const lwjglNatRel = "org/lwjgl/lwjgl/lwjgl-platform/2.9.4-nightly-20150209/lwjgl-platform-2.9.4-nightly-20150209-natives-windows.jar";
      const jinputNatRel = "net/java/jinput/jinput-platform/2.0.5/jinput-platform-2.0.5-natives-windows.jar";
      for (const rel of [jarRel, lwjglNatRel, jinputNatRel]) {
        const full = join(libsDir, ...rel.split("/"));
        mkdirSync(dirname(full), { recursive: true });
        writeFileSync(full, "PK\x05\x06" + "\x00".repeat(18), "binary");
      }
      writeFileSync(
        join(metaDir, "2.9.4-nightly-20150209.json"),
        JSON.stringify({
          libraries: [
            { name: "org.lwjgl.lwjgl:lwjgl:2.9.4-nightly-20150209", downloads: { artifact: { size: 1000, url: "https://example.invalid/lwjgl.jar" } } },
            {
              name: "org.lwjgl.lwjgl:lwjgl-platform:2.9.4-nightly-20150209",
              natives: { windows: "natives-windows", "osx-arm64": "natives-osx-arm64" },
              downloads: {
                artifact: { size: 22, url: "https://example.invalid/empty.jar" },
                classifiers: { "natives-windows": { size: 100 }, "natives-osx-arm64": { size: 100 } },
              },
            },
            {
              name: "net.java.jinput:jinput-platform:2.0.5",
              natives: { windows: "natives-windows", "osx-arm64": "natives-osx-arm64" },
              downloads: { classifiers: { "natives-windows": { size: 100 }, "natives-osx-arm64": { size: 100 } } },
            },
          ],
        }),
        "utf8"
      );
      const col = collectClasspathLocal(scratch, ["org.lwjgl/2.9.4-nightly-20150209.json"], winX64, false);
      assert(col.missingJars.length === 0, `1.7.10 native-only classifiers falsely missing: ${col.missingJars.join(", ")}`);
      assert(col.nativeJars.length === 2, `Expected 2 resolved 1.7.10 native JARs, got ${col.nativeJars.length}`);
      assert(col.classpath.length === 3, `Expected 3 classpath entries, got ${col.classpath.length}`);

      const spSrcDir = join(scratch, "sp-src");
      const spGameDir = join(scratch, "game");
      mkdirSync(spSrcDir, { recursive: true });
      mkdirSync(spGameDir, { recursive: true });
      writeFileSync(join(spSrcDir, "BSL_v10.1.1.zip"), "zip-bytes", "utf8");
      const stagedF = stageShaderPackIfNeeded({ armId: "F", shaderPack: "BSL_v10.1.1.zip", shaderpacksDir: spSrcDir, gameDir: spGameDir });
      assert(stagedF.warning === null && stagedF.staged !== null && existsSync(join(spGameDir, "shaderpacks", "BSL_v10.1.1.zip")), "Arm F shaderpack zip was not staged");
      const missingF = stageShaderPackIfNeeded({ armId: "F", shaderPack: "Missing_v1.zip", shaderpacksDir: spSrcDir, gameDir: spGameDir });
      assert(missingF.staged === null && Boolean(missingF.warning?.includes("Missing_v1.zip")), "Missing Arm F shaderpack must produce a warning");
      const stagedEZip = stageShaderPackIfNeeded({ armId: "E", shaderPack: "BSL_v10.1.1.zip", shaderpacksDir: spSrcDir, gameDir: spGameDir });
      assert(stagedEZip.warning === null && stagedEZip.staged !== null, "Arm E external zip shaderpack was not staged");
      const presetE = stageShaderPackIfNeeded({ armId: "E", shaderPack: "BSL", shaderpacksDir: spSrcDir, gameDir: spGameDir });
      assert(presetE.staged === null && presetE.warning === null, "Arm E built-in preset must not warn or copy");
    } finally {
      rmSync(scratch, { recursive: true, force: true });
    }

    return "hostname, osx-arm64 rules, Retina 2x scaling, 1.7.10 classifiers, and shaderpack staging verified";
  });

  check("path_safety_and_mod_isolation", () => {
    const tempWin = "C:\\Users\\example\\AppData\\Local\\Temp\\opencode\\marrow-ab";
    const protWin = [
      "C:\\Users\\example\\AppData\\Roaming\\PrismLauncher",
      "C:\\Users\\example\\code\\blood-shaders\\bench",
      "C:\\Users\\example\\code\\blood-shaders",
    ];
    assertSafeIsolatedGameDir(`${tempWin}\\run-1\\trial-a`, tempWin, protWin, "win32");

    const mustRejectWin = [
      tempWin,
      "C:\\",
      "C:\\Users\\example\\AppData\\Roaming\\PrismLauncher\\instances\\Bloodstream 1.21.1\\minecraft",
      "c:\\users\\example\\appdata\\roaming\\prismlauncher\\x",
      "C:\\Users\\example\\code\\blood-shaders\\bench\\mc-run",
      `${tempWin}\\..\\..\\escaped`,
      `${tempWin}\\bad\0dir`,
    ];
    for (const bad of mustRejectWin) {
      let threw = false;
      try {
        assertSafeIsolatedGameDir(bad, tempWin, protWin, "win32");
      } catch {
        threw = true;
      }
      assert(threw, `Failed to reject unsafe Windows path: ${JSON.stringify(bad)}`);
    }

    const tempPosix = "/tmp/opencode/marrow-ab";
    const protPosix = ["/Users/example/Library/Application Support/PrismLauncher", "/Users/example/repos/blood-shaders/bench"];
    assertSafeIsolatedGameDir("/tmp/opencode/marrow-ab/run-1/t0", tempPosix, protPosix, "darwin");
    let threwPosix = false;
    try {
      assertSafeIsolatedGameDir("/Users/example/Library/Application Support/PrismLauncher/x", tempPosix, protPosix, "darwin");
    } catch {
      threwPosix = true;
    }
    assert(threwPosix, "Failed to reject PrismLauncher path on darwin");

    let threwWorld = false;
    try {
      assertSafeWorldName("../escape");
    } catch {
      threwWorld = true;
    }
    assert(threwWorld, "Failed to reject traversal world name");

    let threwMod = false;
    try {
      assertNoForbiddenMods("D", ["sodium-neoforge-0.6.13+mc1.21.1.jar", "bloodstream-neoforge-1.0.0.jar"]);
    } catch {
      threwMod = true;
    }
    assert(threwMod, "Failed to reject bloodstream JAR in Arm D");

    return `${mustRejectWin.length + 3} unsafe path/mod cases rejected`;
  });

  check("stats_math_nearest_rank_and_median", () => {
    const seq100 = Array.from({ length: 100 }, (_, i) => (i + 1) * 1_000_000);
    const reversed = [...seq100].reverse();
    const s100 = computeFrameStats(reversed);
    assert(reversed[0] === 100_000_000, "computeFrameStats must not mutate input array");
    assertClose(s100.p1_ms, 1, 1e-9, "100-seq p1_ms");
    assertClose(s100.p5_ms, 5, 1e-9, "100-seq p5_ms");
    assertClose(s100.p50_ms, 50, 1e-9, "100-seq p50_ms");
    assertClose(s100.p95_ms, 95, 1e-9, "100-seq p95_ms");
    assertClose(s100.p99_ms, 99, 1e-9, "100-seq p99_ms");
    assertClose(s100.median_fps, 20, 1e-9, "100-seq median_fps");
    assertClose(s100.p1_low_fps, 1000 / 99, 1e-9, "100-seq p1_low_fps");
    assertClose(s100.p5_low_fps, 1000 / 95, 1e-9, "100-seq p5_low_fps");
    assertClose(s100.p95_low_fps, 200, 1e-9, "100-seq p95_low_fps");
    assertClose(s100.avg_fps, 1000 / 50.5, 1e-9, "100-seq avg_fps");

    const seq300 = Array.from({ length: 300 }, (_, i) => (i + 1) * 1_000_000);
    const s300 = computeFrameStats(seq300);
    assertClose(s300.p1_ms, 3, 1e-9, "300-seq p1_ms");
    assertClose(s300.p5_ms, 15, 1e-9, "300-seq p5_ms");
    assertClose(s300.p50_ms, 150, 1e-9, "300-seq p50_ms");
    assertClose(s300.p95_ms, 285, 1e-9, "300-seq p95_ms");
    assertClose(s300.p99_ms, 297, 1e-9, "300-seq p99_ms");

    assertClose(medianOf([100, 120, 110]), 110, 1e-9, "odd median");
    assertClose(medianOf([10, 20, 30, 40]), 25, 1e-9, "even median");

    let threwEmpty = false;
    try {
      computeFrameStats([]);
    } catch {
      threwEmpty = true;
    }
    assert(threwEmpty, "computeFrameStats must reject empty array");

    return "nearest-rank p1/p5/p50/p95/p99 + FPS + median verified";
  });

  check("dry_run_matrix_all_arms_and_machines", () => {
    let count = 0;
    for (const machine of ALL_MACHINES) {
      for (const arm of ALL_ARMS) {
        const plan = buildLaunchPlan({ machine, arm, width: 1920, height: 1080 });
        assert(plan.env.ALSOFT_DRIVERS === "null", `${machine}/${arm} missing ALSOFT_DRIVERS=null`);
        assert(plan.optionsTxt.includes("soundCategory_master:0.0"), `${machine}/${arm} missing silent master`);
        assert(plan.optionsTxt.includes("renderDistance:12"), `${machine}/${arm} missing rd=12`);
        if (machine === "air") {
          assert(plan.jvmArgs.includes("-XstartOnFirstThread"), `air/${arm} missing -XstartOnFirstThread`);
          assert(plan.cooldownSec === 180, `air/${arm} cooldown must be 180s`);
        } else {
          assert(!plan.jvmArgs.includes("-XstartOnFirstThread"), `${machine}/${arm} must not pass -XstartOnFirstThread`);
        }
        const expectedGc = ARMS[arm].gc === "zgc" ? "-XX:+UseZGC" : "-XX:+UseG1GC";
        assert(plan.jvmArgs.includes(expectedGc), `${machine}/${arm} missing ${expectedGc}`);
        count++;
      }
    }
    // Verify unshaded Arms A/B/C/D explicitly set bloodstream.pack=0 (off) and active_pack=0.
    for (const unshaded of ["A", "B", "C", "D"] as ArmId[]) {
      const p = buildLaunchPlan({ machine: "adais", arm: unshaded, width: 1920, height: 1080 });
      assert(p.bloodstreamPackIndex === 0, `Arm ${unshaded} bloodstreamPackIndex must be 0`);
      assert(p.marrowBcfg.includes("active_pack=0\n"), `Arm ${unshaded} marrow.bcfg must set active_pack=0`);
      assert(p.marrowBcfg.includes("bloodstream.pack=0\n"), `Arm ${unshaded} marrow.bcfg must set bloodstream.pack=0`);
    }
    assert(resolveBloodstreamPackIndex("Complementary Reimagined") === 1, "Complementary Reimagined must map to 1");
    assert(resolveBloodstreamPackIndex("BSL") === 3, "BSL must map to 3");
    assert(resolveBloodstreamPackIndex("MakeUp Ultra Fast") === 7, "MakeUp Ultra Fast must map to 7");
    assert(VESSEL_PERF_SUITE.includes("ferrite") && VESSEL_PERF_SUITE.includes("entitycull"), "VESSEL_PERF_SUITE must include ferrite and entitycull");
    assert(!VESSEL_PERF_SUITE.includes("perf_memory") && !VESSEL_PERF_SUITE.includes("perf_cull"), "VESSEL_PERF_SUITE must not include nonexistent perf_memory/perf_cull");
    assert(VESSEL_PERF_SUITE.length === 10, `VESSEL_PERF_SUITE must match 10 Vessel modules, got ${VESSEL_PERF_SUITE.length}`);
    assert(MACHINE_PROFILES.blade.gpuLabel.includes("RTX 3080 Ti Laptop"), "blade GPU label must be RTX 3080 Ti Laptop");
    assert(!MACHINE_PROFILES.air.repoRoot.includes("/code/blood-shaders"), "air repoRoot must not point to /code/blood-shaders");
    assert(HOMEBREW_JAVA25_MAC === "/opt/homebrew/opt/openjdk@25/bin/java", "Homebrew Java 25 fallback path mismatch");
    return `${count}/33 machine x arm dry-run plans + marrow.bcfg + Vessel 10-mod wiring valid`;
  });

  check("summarize_markdown_render", () => {
    const parsed = JSON.parse(readFileSync(DEFAULT_RECEIPT_PATH, "utf8")) as AbReceipt;
    const md = formatSummaryMarkdown(parsed);
    for (const tok of ["Vanilla", "NeoForge + Sodium", "Marrow + Vessel", "GTNH Angelica", "adais", "blade", "air", "pending"]) {
      assert(md.includes(tok), `Summary missing expected token: ${tok}`);
    }
    return "Markdown summary table contains all expected stacks and pending cells";
  });

  check("conflicting_process_detection", () => {
    const expected = [
      "java",
      "javaw",
      "minecraft",
      "blood",
      "cargo",
      "rustc",
      "rustup",
      "cl",
      "clang",
      "clang-cl",
      "lld",
      "lld-link",
      "link",
      "msbuild",
      "ninja",
      "cmake",
      "javac",
      "cc1",
      "ld",
    ];
    for (const name of expected) {
      assert(CONFLICTING_PROCESS_NAMES.has(name), `Missing conflicting process target: ${name}`);
      const variants = [name, name.toUpperCase(), `${name}.exe`, `${name.toUpperCase()}.EXE`];
      for (const v of variants) {
        const hits = findConflictingProcessesInList([{ name: v, pid: 4242 }], 1);
        assert(hits.length === 1 && hits[0] === `${v} (pid 4242)`, `Expected conflict for ${v}, got ${JSON.stringify(hits)}`);
      }
    }
    const pathHits = findConflictingProcessesInList(
      [
        { name: "C:\\toolchain\\bin\\RUSTC.EXE", pid: 10 },
        { name: "/usr/bin/clang-cl", pid: 11 },
        { name: "cargo.exe", pid: 99 },
        { name: "bun.exe", pid: 12 },
        { name: "explorer.exe", pid: 13 },
        { name: "linker.exe", pid: 14 },
        { name: "clippy", pid: 15 },
      ],
      99
    );
    assert(pathHits.length === 2, `Expected 2 path hits (excluding selfPid and benign names), got ${JSON.stringify(pathHits)}`);
    return `${expected.length} conflicting process targets verified (case-insensitive, .exe stripped, selfPid excluded)`;
  });

  check("fml_toml_early_window_and_probe_metadata", () => {
    assert(ensureFmlEarlyWindowDisabled(null) === "earlyWindowControl = false\n", "null fml.toml");
    assert(ensureFmlEarlyWindowDisabled("") === "earlyWindowControl = false\n", "empty fml.toml");
    assert(ensureFmlEarlyWindowDisabled("earlyWindowControl = false\n") === "earlyWindowControl = false\n", "already false");
    assert(
      ensureFmlEarlyWindowDisabled("maxThreads = -1\nearlyWindowControl = true\nversionCheck = true\n") ===
        "maxThreads = -1\nearlyWindowControl = false\nversionCheck = true\n",
      "replaces top-level true"
    );
    assert(
      ensureFmlEarlyWindowDisabled("#earlyWindowControl = false\nmaxThreads = -1\n") ===
        "#earlyWindowControl = false\nmaxThreads = -1\nearlyWindowControl = false\n",
      "ignores commented line and appends cleanly"
    );
    assert(
      ensureFmlEarlyWindowDisabled("[section]\nearlyWindowControl = true\n") ===
        "earlyWindowControl = false\n[section]\nearlyWindowControl = true\n",
      "inserts at top-level before table header without altering section key"
    );
    assert(
      ensureFmlEarlyWindowDisabled("a = 1\r\nearlyWindowControl = true\r\n") ===
        "a = 1\r\nearlyWindowControl = false\r\n",
      "preserves CRLF endings"
    );
    const planD = buildLaunchPlan({ machine: "air", arm: "D", width: 1920, height: 1080 });
    const planF = buildLaunchPlan({ machine: "air", arm: "F", width: 1920, height: 1080 });
    const planA = buildLaunchPlan({ machine: "air", arm: "A", width: 1920, height: 1080 });
    assert(planD.fmlToml === "earlyWindowControl = false\n", "Arm D launch plan must include fmlToml");
    assert(planF.fmlToml === "earlyWindowControl = false\n", "Arm F launch plan must include fmlToml");
    assert(planA.fmlToml === null, "Arm A launch plan must not include fmlToml");
    assert(planD.lwjglVersion === "3.3.3" && planD.javaSlot === "java21", "Arm D defaults to LWJGL 3.3.3 / java21");
    assert(planA.lwjglVersion === "3.4.1" && planA.javaSlot === "java25", "Arm A defaults to LWJGL 3.4.1 / java25");

    const meta = extractProbeTrialMetadata({
      gl_vendor: "Apple",
      gl_renderer: "Apple M4",
      gl_version: "4.1 Metal - 90",
      verify_png_written: true,
      verify_png_sha256: "abc123",
      hud_hidden: true,
      hand_hidden: false,
    });
    assert(meta.gl_vendor === "Apple" && meta.gl_renderer === "Apple M4" && meta.gl_version === "4.1 Metal - 90", "GL strings extracted");
    assert(meta.verify_png_written === true && meta.verify_png_sha256 === "abc123", "verify_png fields extracted");
    assert(meta.hud_hidden === true && meta.hand_hidden === false, "hud/hand flags extracted");

    const emptyMeta = extractProbeTrialMetadata({ gl_vendor: 42 });
    assert(emptyMeta.gl_vendor === null && emptyMeta.verify_png_written === false && emptyMeta.hud_hidden === null, "invalid/missing metadata defaults safely");

    // validateReceipt accepts new optional trial metadata and rejects bad types
    const base = JSON.parse(readFileSync(DEFAULT_RECEIPT_PATH, "utf8")) as AbReceipt;
    const withMeta = structuredClone(base);
    withMeta.status = "invalid";
    withMeta.protocol.runs_per_cell = 1;
    withMeta.arms = [withMeta.arms[0]!];
    withMeta.arms[0]!.status = "invalid";
    withMeta.arms[0]!.trials = [
      {
        trial_index: 0,
        schedule_index: 0,
        status: "ok",
        actual_gl_res: "1920x1080",
        frame_count: 300,
        avg_fps: 100,
        median_fps: 100,
        p1_low_fps: 90,
        p5_low_fps: 95,
        p95_low_fps: 110,
        p1_ms: 9,
        p5_ms: 9.5,
        p50_ms: 10,
        p95_ms: 10.5,
        p99_ms: 11,
        rss_mb_steady: 512,
        rss_mb_peak: 600,
        cold_startup_ms: 2000,
        world_join_ms: 1000,
        draw_calls_per_frame: null,
        native_active: null,
        gl_vendor: "Apple",
        gl_renderer: "Apple M4",
        gl_version: "4.1",
        verify_png_written: true,
        verify_png_sha256: "deadbeef",
        verify_png_path: null,
        verify_mae_vs_arm_a: 0.01,
        verify_rgb_mae_vs_arm_a: 0.013333,
        verify_rgba_mae_vs_arm_a: 0.01,
        arm_java_version: "21.0.7",
        arm_lwjgl_version: "3.3.3",
        hud_hidden: true,
        hand_hidden: true,
        idle_cpu_pct: 1,
        idle_gpu_pct: null,
        thermal_pressure: "Nominal",
        elapsed_ms: 5000,
      },
    ];
    const okErrs = validateReceipt(withMeta);
    assert(okErrs.length === 0, `validateReceipt rejected valid trial metadata: ${okErrs.join("; ")}`);
    const badMeta = structuredClone(withMeta);
    (badMeta.arms[0]!.trials[0] as unknown as Record<string, unknown>).verify_png_written = "yes";
    assert(validateReceipt(badMeta).some((e) => e.includes("verify_png_written")), "validateReceipt must reject non-boolean verify_png_written");
    return "fml.toml staging, LaunchPlan fields, probe metadata extraction, and receipt validation verified";
  });

  check("paired_runtime_overrides_and_mismatch_warnings", () => {
    const ad = resolvePairedRuntimeOverrides(["A", "D"], { hasJava21: true, hasLwjgl333: true }, false);
    assert(ad.overrides.A?.javaSlot === "java21" && ad.overrides.A?.lwjglVersion === "3.3.3", "A+D should auto-match Arm A to java21 + 3.3.3");
    assert(ad.notes.length >= 1, "A+D pairing must emit a note");
    const matchedA = buildLaunchPlan({ machine: "air", arm: "A", width: 1920, height: 1080, ...ad.overrides.A });
    assert(matchedA.javaSlot === "java21" && matchedA.lwjglVersion === "3.3.3", "buildLaunchPlan applies runtime override");

    const abcd = resolvePairedRuntimeOverrides(["A", "B", "C", "D"], { hasJava21: true, hasLwjgl333: true }, false);
    assert(Object.keys(abcd.overrides).length === 0, "A+B+C+D must not downgrade Arm A away from Marrow B/C");

    const adExp = resolvePairedRuntimeOverrides(["A", "D"], { hasJava21: true, hasLwjgl333: true }, true);
    assert(adExp.overrides.A?.javaSlot === undefined && adExp.overrides.A?.lwjglVersion === "3.3.3", "explicit --java keeps java slot and matches LWJGL");

    const adMiss = resolvePairedRuntimeOverrides(["A", "D"], { hasJava21: false, hasLwjgl333: false }, false);
    assert(Object.keys(adMiss.overrides).length === 0 && adMiss.notes.length === 2, "missing runtimes produce notes without overriding");

    const makeEntry = (arm: ArmId, javaVer: string, lwjglVer: string): ArmReceiptEntry => ({
      arm,
      machine: "air",
      label: ARMS[arm].label,
      mc_version: "1.21.1",
      loader: ARMS[arm].loader,
      shader_pack: null,
      requested_res: "1920x1080",
      actual_gl_res: "1920x1080",
      status: "complete",
      mods_sha256: {},
      median: emptyMedian(),
      trials: [
        {
          trial_index: 0,
          schedule_index: 0,
          status: "ok",
          actual_gl_res: "1920x1080",
          frame_count: 1,
          avg_fps: 60,
          median_fps: 60,
          p1_low_fps: 60,
          p5_low_fps: 60,
          p95_low_fps: 60,
          p1_ms: 16,
          p5_ms: 16,
          p50_ms: 16,
          p95_ms: 16,
          p99_ms: 16,
          rss_mb_steady: 100,
          rss_mb_peak: 100,
          cold_startup_ms: 100,
          world_join_ms: 100,
          draw_calls_per_frame: null,
          native_active: null,
          verify_png_sha256: null,
          verify_mae_vs_arm_a: null,
          arm_java_version: javaVer,
          arm_lwjgl_version: lwjglVer,
          idle_cpu_pct: 1,
          idle_gpu_pct: null,
          thermal_pressure: "Nominal",
          elapsed_ms: 100,
        },
      ],
    });
    const matchedWarnings = detectRuntimeMismatches([makeEntry("A", "21.0.7", "3.3.3"), makeEntry("D", "21.0.7", "3.3.3")]);
    assert(matchedWarnings.length === 0, `Matched runtimes must emit 0 warnings, got ${matchedWarnings.join("; ")}`);
    const mismatchWarnings = detectRuntimeMismatches([makeEntry("A", "25.0.1", "3.4.1"), makeEntry("D", "21.0.7", "3.3.3")]);
    assert(
      mismatchWarnings.length === 1 &&
        mismatchWarnings[0]!.includes("Java differs") &&
        mismatchWarnings[0]!.includes("LWJGL differs"),
      `Expected Java+LWJGL mismatch warning, got ${JSON.stringify(mismatchWarnings)}`
    );
    return "paired runtime matching (A+D) and mismatch detection (A+B+C+D) verified";
  });

  check("png_rgb_and_rgba_mae", () => {
    const crcTable = new Uint32Array(256);
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      crcTable[n] = c >>> 0;
    }
    const crc32 = (bytes: Uint8Array): number => {
      let c = 0xffffffff;
      for (let i = 0; i < bytes.length; i++) c = crcTable[(c ^ bytes[i]!) & 0xff]! ^ (c >>> 8);
      return (c ^ 0xffffffff) >>> 0;
    };
    const chunk = (type: string, data: Uint8Array): Uint8Array => {
      const out = new Uint8Array(12 + data.length);
      const dv = new DataView(out.buffer);
      dv.setUint32(0, data.length, false);
      for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i);
      out.set(data, 8);
      dv.setUint32(8 + data.length, crc32(out.subarray(4, 8 + data.length)), false);
      return out;
    };
    const makePng = (w: number, h: number, pixels: Uint8Array, colorType: 2 | 6 = 6, filter: 0 | 1 | 2 | 3 | 4 = 0): Uint8Array => {
      const bpp = colorType === 6 ? 4 : 3;
      const stride = w * bpp;
      const raw = new Uint8Array(h * (stride + 1));
      for (let y = 0; y < h; y++) {
        raw[y * (stride + 1)] = filter;
        for (let x = 0; x < stride; x++) {
          const cur = pixels[y * stride + x]!;
          const a = x >= bpp ? pixels[y * stride + x - bpp]! : 0;
          const b = y > 0 ? pixels[(y - 1) * stride + x]! : 0;
          const c = x >= bpp && y > 0 ? pixels[(y - 1) * stride + x - bpp]! : 0;
          let enc = cur;
          if (filter === 1) enc = (cur - a) & 0xff;
          else if (filter === 2) enc = (cur - b) & 0xff;
          else if (filter === 3) enc = (cur - ((a + b) >>> 1)) & 0xff;
          else if (filter === 4) enc = (cur - paethPredictor(a, b, c)) & 0xff;
          raw[y * (stride + 1) + 1 + x] = enc;
        }
      }
      const ihdr = new Uint8Array(13);
      const idv = new DataView(ihdr.buffer);
      idv.setUint32(0, w, false);
      idv.setUint32(4, h, false);
      ihdr[8] = 8;
      ihdr[9] = colorType;
      const sig = Uint8Array.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
      return Buffer.concat([sig, chunk("IHDR", ihdr), chunk("IDAT", deflateSync(raw)), chunk("IEND", new Uint8Array(0))]);
    };

    const scratch = mkdtempSync(join(tmpdir(), "marrow-bench-png-"));
    try {
      const aPx = Uint8Array.from([
        10, 20, 30, 0,
        40, 50, 60, 0,
        70, 80, 90, 0,
        100, 110, 120, 0,
      ]);
      const bPx = Uint8Array.from([
        10, 20, 30, 255,
        40, 50, 60, 255,
        70, 80, 90, 255,
        100, 110, 120, 255,
      ]);
      const cPx = Uint8Array.from([
        20, 20, 30, 255,
        40, 50, 60, 255,
        70, 80, 90, 255,
        100, 110, 120, 255,
      ]);
      const rgbPx = Uint8Array.from([
        10, 20, 30,
        40, 50, 60,
        70, 80, 90,
        100, 110, 120,
      ]);
      const pA = join(scratch, "a.png");
      const pB = join(scratch, "b.png");
      const pC = join(scratch, "c.png");
      const pRgb = join(scratch, "rgb.png");
      const pSmall = join(scratch, "small.png");
      writeFileSync(pA, makePng(2, 2, aPx, 6, 0));
      writeFileSync(pB, makePng(2, 2, bPx, 6, 4));
      writeFileSync(pC, makePng(2, 2, cPx, 6, 3));
      writeFileSync(pRgb, makePng(2, 2, rgbPx, 2, 1));
      writeFileSync(pSmall, makePng(1, 1, Uint8Array.from([1, 2, 3, 255]), 6, 0));

      const alphaOnly = computePngRgbRgbaMae(pA, pB);
      assertClose(alphaOnly.rgb_mae, 0, 1e-12, "alpha-only diff rgb_mae");
      assertClose(alphaOnly.rgba_mae, 0.25, 1e-12, "alpha-only diff rgba_mae");

      const rgbDiff = computePngRgbRgbaMae(pB, pC);
      assertClose(rgbDiff.rgb_mae, 10 / (4 * 3 * 255), 1e-12, "rgb diff rgb_mae");
      assertClose(rgbDiff.rgba_mae, 10 / (4 * 4 * 255), 1e-12, "rgb diff rgba_mae");

      const rgbVsRgba = computePngRgbRgbaMae(pRgb, pB);
      assertClose(rgbVsRgba.rgb_mae, 0, 1e-12, "colorType 2 vs 6 rgb_mae");
      assertClose(rgbVsRgba.rgba_mae, 0, 1e-12, "colorType 2 vs 6 rgba_mae");

      const dimDiff = computePngRgbRgbaMae(pA, pSmall);
      assert(dimDiff.dimension_mismatch && dimDiff.rgb_mae === 1 && dimDiff.rgba_mae === 1, "dimension mismatch returns 1");

      // Cross-check comparePngFiles against marrow diff-png when installed
      const viaMarrow = comparePngFiles(pA, pB, { allowedRoot: scratch, threshold: 0.001 });
      if (viaMarrow.skippedReason === null) {
        assertClose(viaMarrow.rgb_mae!, 0, 1e-9, "comparePngFiles alpha-only rgb_mae");
        assertClose(viaMarrow.rgba_mae!, 0.25, 1e-6, "comparePngFiles alpha-only rgba_mae");
        assertClose(viaMarrow.mae!, 0.25, 1e-6, "comparePngFiles mae matches rgba_mae");
      }
      return viaMarrow.skippedReason === null
        ? "rgb_mae + rgba_mae verified (filters 0/1/3/4, colorType 2/6, cross-checked with marrow diff-png)"
        : "rgb_mae + rgba_mae verified (filters 0/1/3/4, colorType 2/6; marrow CLI not present)";
    } finally {
      rmSync(scratch, { recursive: true, force: true });
    }
  });

  let failed = 0;
  for (const r of results) {
    console.log(`[${r.ok ? "PASS" : "FAIL"}] ${r.name}: ${r.detail}`);
    if (!r.ok) failed++;
  }
  console.log(`\nSelf-test: ${results.length - failed}/${results.length} passed.`);
  return failed === 0 ? 0 : 1;
}

function printListArms(asJson: boolean): void {
  const rows = ALL_ARMS.map((id) => {
    const a = ARMS[id];
    return {
      arm: a.id,
      mc_version: a.mcVersion,
      label: a.label,
      loader: a.loader,
      gc: a.gc,
      world: a.world,
      shaders: a.shaderPacks.length === 0 ? "none" : `${a.shaderPacks.length} packs`,
      target_machines: a.targetMachines.join(", "),
      blocker: a.blocker,
      requires_native_active: a.requiresNativeActive,
      purpose: a.purpose,
    };
  });
  if (asJson) {
    console.log(JSON.stringify(rows, null, 2));
    return;
  }
  console.log("| Arm | MC | Stack | Loader | GC | World | Shaders | Machines | Gate |");
  console.log("|---|---|---|---|---|---|---|---|---|");
  for (const r of rows) {
    console.log(
      `| ${r.arm} | ${r.mc_version} | ${r.label} | ${r.loader} | ${r.gc} | ${r.world} | ${r.shaders} | ${r.target_machines} | ${r.blocker ?? "ready"} |`
    );
  }
  console.log("\nMachine defaults:");
  for (const m of ALL_MACHINES) {
    const p = MACHINE_PROFILES[m];
    console.log(
      `  - ${p.machine}: ${p.osLabel}, ${p.gpuLabel}, res=[${p.defaultResolutions.join(", ")}], cooldown=${p.cooldownSec}s`
    );
  }
}

function printDryRun(plan: LaunchPlan, asJson: boolean): void {
  if (asJson) {
    console.log(JSON.stringify(plan, null, 2));
    return;
  }
  console.log(`=== Dry Run: Arm ${plan.arm} (${plan.label}) on ${plan.machine} ===`);
  console.log(`MC Version:     ${plan.mcVersion} (assetIndex=${plan.assetIndex})`);
  console.log(`Loader:         ${plan.loader} (LWJGL ${plan.lwjglVersion}, Java slot ${plan.javaSlot})`);
  console.log(
    `Resolution:     ${plan.width}x${plan.height}${plan.displayScale !== 1 ? ` (logical ${plan.logicalWidth}x${plan.logicalHeight} @ ${plan.displayScale}x)` : ""} (fullscreen=${plan.fullscreen})`
  );
  console.log(`Heap / GC:      -Xms${plan.heapMb}M -Xmx${plan.heapMb}M (${plan.gc})`);
  console.log(`Protocol:       rd=${plan.renderDistance}, sd=${plan.simulationDistance}, warmup=${plan.warmupFrames}, frames=${plan.measuredFrames}, runs=${PROTOCOL_DEFAULTS.runs_per_cell} (interleaved)`);
  console.log(`Camera / Time:  [${PROTOCOL_DEFAULTS.camera.map((v) => v.toFixed(1)).join(", ")}], time=${PROTOCOL_DEFAULTS.world_time_ticks}`);
  console.log(`Shader Pack:    ${plan.shaderPack ?? "none"}`);
  console.log(`Native Active:  ${plan.requiresNativeActive ? "required (true)" : "not applicable"}`);
  console.log(`Cooldown:       ${plan.cooldownSec}s`);
  console.log(`World (RO):     ${plan.worldSource}`);
  console.log(`Temp gameDir:   ${plan.gameDir}`);
  console.log(`Classpath:      ${plan.classpath.length} entry(s), ${plan.nativeJars.length} native jar(s), ${plan.missingJars.length} missing`);
  console.log(
    `Env:            ALSOFT_DRIVERS=${plan.env.ALSOFT_DRIVERS}${plan.env.SHIM_MCCOMPAT ? ` SHIM_MCCOMPAT=${plan.env.SHIM_MCCOMPAT}` : ""}`
  );
  if (plan.stagedMods.length > 0) {
    console.log(`Staged Mods (${plan.stagedMods.length}):`);
    for (const m of plan.stagedMods) {
      console.log(`  - ${m.name}${m.expectedSha256Prefix ? ` (sha256 prefix ${m.expectedSha256Prefix})` : ""}`);
    }
  }
  if (plan.forbiddenModPatterns.length > 0) {
    console.log(`Forbidden Mods: ${plan.forbiddenModPatterns.join(", ")}`);
  }
  if (plan.warnings.length > 0) {
    console.log("Warnings:");
    for (const w of plan.warnings) console.log(`  - ${w}`);
  }
  console.log("\n--- Command ---");
  console.log(plan.commandString);
  console.log("\n--- Pinned options.txt ---");
  process.stdout.write(plan.optionsTxt);
  if (plan.fmlToml !== null) {
    console.log("\n--- Staged config/fml.toml ---");
    process.stdout.write(plan.fmlToml);
  }
  console.log("\n--- Staged config/marrow.bcfg ---");
  process.stdout.write(plan.marrowBcfg);
}

function nextArg(argv: string[], idx: number, flag: string): string {
  const v = argv[idx + 1];
  if (v === undefined || v.startsWith("--")) throw new Error(`Flag ${flag} requires a value`);
  return v;
}

function printUsage(): void {
  console.log(`Usage:
  bun tests/bench/bench_ab.ts --list-arms [--json]
  bun tests/bench/bench_ab.ts --dry-run --arm <A..K> --machine <adais|blade|air> [--width 1920 --height 1080] [--display-scale <n>] [--rd 12] [--pack <name>] [--shaderpacks-dir <dir>] [--no-dgpu] [--fullscreen] [--json]
  bun tests/bench/bench_ab.ts --check-idle [--sample-ms 5000] [--max-cpu 10] [--max-gpu 5] [--strict] [--json]
  bun tests/bench/bench_ab.ts --summarize <receipt.json> [--all]
  bun tests/bench/bench_ab.ts --self-test
  bun tests/bench/bench_ab.ts --run --arms A,B,C,D --runs 3 --out <receipt.json> [--machine <adais|blade|air>] [--res 1920x1080] [--display-scale <n>] [--warmup 120] [--frames 300] [--rd 12] [--shaderpacks-dir <dir>] [--no-dgpu] [--clean-verify] [--force] [--allow-busy]`);
}

async function main(argv: string[]): Promise<number> {
  if (argv.length === 0 || argv.includes("--help") || argv.includes("-h")) {
    printUsage();
    return 0;
  }

  let mode: "list" | "dry-run" | "check-idle" | "summarize" | "self-test" | "run" | null = null;
  let armRaw: string | null = null;
  let armsRaw: string | null = null;
  let machineRaw: string | null = null;
  let width = 1920;
  let height = 1080;
  let displayScale: number | undefined = undefined;
  let noDgpu = false;
  let resRaw: string | null = null;
  let rd: number = PROTOCOL_DEFAULTS.render_distance;
  let warmup: number = PROTOCOL_DEFAULTS.warmup_frames;
  let frames: number = PROTOCOL_DEFAULTS.measured_frames;
  let runs: number = PROTOCOL_DEFAULTS.runs_per_cell;
  let heapMb: number = PROTOCOL_DEFAULTS.heap_mb;
  let fullscreen: boolean | undefined = undefined;
  let packFilter: string | null = null;
  let outPath: string | null = null;
  let summarizePath: string | null = null;
  let prismRoot: string | null = null;
  let tempRoot: string | null = null;
  let worldSource: string | null = null;
  let shaderpacksDir: string | null = null;
  let javaExe: string | null = null;
  let marrowDll: string | null = null;
  let clotPath: string | null = null;
  let agentJar: string | null = null;
  let probeJar: string | null = null;
  let sampleMs = 5000;
  let maxCpu = 10;
  let maxGpu = 5;
  let timeoutSec = 240;
  let strict = false;
  let force = false;
  let allowBusy = false;
  let cleanVerify = false;
  let showAll = false;
  let asJson = false;

  const setMode = (m: NonNullable<typeof mode>) => {
    if (mode !== null && mode !== m) throw new Error(`Conflicting modes: --${mode} and --${m}`);
    mode = m;
  };

  for (let i = 0; i < argv.length; i++) {
    const a = argv[i]!;
    if (a === "--list-arms") setMode("list");
    else if (a === "--dry-run") setMode("dry-run");
    else if (a === "--check-idle") setMode("check-idle");
    else if (a === "--self-test") setMode("self-test");
    else if (a === "--run") setMode("run");
    else if (a === "--summarize") {
      setMode("summarize");
      summarizePath = nextArg(argv, i++, a);
    } else if (a === "--arm") armRaw = nextArg(argv, i++, a);
    else if (a === "--arms") armsRaw = nextArg(argv, i++, a);
    else if (a === "--machine") machineRaw = nextArg(argv, i++, a);
    else if (a === "--width") width = Number(nextArg(argv, i++, a));
    else if (a === "--height") height = Number(nextArg(argv, i++, a));
    else if (a === "--display-scale") displayScale = Number(nextArg(argv, i++, a));
    else if (a === "--no-dgpu") noDgpu = true;
    else if (a === "--res") resRaw = nextArg(argv, i++, a);
    else if (a === "--rd") rd = Number(nextArg(argv, i++, a));
    else if (a === "--warmup") warmup = Number(nextArg(argv, i++, a));
    else if (a === "--frames") frames = Number(nextArg(argv, i++, a));
    else if (a === "--runs") runs = Number(nextArg(argv, i++, a));
    else if (a === "--heap-mb") heapMb = Number(nextArg(argv, i++, a));
    else if (a === "--fullscreen") fullscreen = true;
    else if (a === "--windowed") fullscreen = false;
    else if (a === "--pack") packFilter = nextArg(argv, i++, a);
    else if (a === "--out") outPath = nextArg(argv, i++, a);
    else if (a === "--prism") prismRoot = nextArg(argv, i++, a);
    else if (a === "--temp-root") tempRoot = nextArg(argv, i++, a);
    else if (a === "--world") worldSource = nextArg(argv, i++, a);
    else if (a === "--shaderpacks-dir") shaderpacksDir = nextArg(argv, i++, a);
    else if (a === "--java") javaExe = nextArg(argv, i++, a);
    else if (a === "--dll") marrowDll = nextArg(argv, i++, a);
    else if (a === "--clot") clotPath = nextArg(argv, i++, a);
    else if (a === "--agent-jar") agentJar = nextArg(argv, i++, a);
    else if (a === "--probe-jar") probeJar = nextArg(argv, i++, a);
    else if (a === "--sample-ms") sampleMs = Number(nextArg(argv, i++, a));
    else if (a === "--max-cpu") maxCpu = Number(nextArg(argv, i++, a));
    else if (a === "--max-gpu") maxGpu = Number(nextArg(argv, i++, a));
    else if (a === "--timeout-sec") timeoutSec = Number(nextArg(argv, i++, a));
    else if (a === "--strict") strict = true;
    else if (a === "--force") force = true;
    else if (a === "--allow-busy") allowBusy = true;
    else if (a === "--clean-verify") cleanVerify = true;
    else if (a === "--all") showAll = true;
    else if (a === "--json") asJson = true;
    else if (a === "--interleave") {
      // Interleaving is always enabled per Section 4 protocol.
    } else throw new Error(`Unknown flag: ${a}`);
  }

  if (!mode) {
    printUsage();
    return 2;
  }

  if (mode === "list") {
    printListArms(asJson);
    return 0;
  }

  if (mode === "self-test") {
    return runSelfTest();
  }

  if (mode === "check-idle") {
    const sample = await sampleIdleState({ sampleMs, maxCpuPct: maxCpu, maxGpuPct: maxGpu });
    if (asJson) {
      console.log(JSON.stringify(sample, null, 2));
    } else {
      console.log(`Idle check (${sample.sample_ms} ms sample):`);
      console.log(`  CPU busy:  ${sample.cpu_busy_pct.toFixed(2)}% (limit ${sample.max_cpu_pct}%)`);
      console.log(
        `  RAM used:  ${sample.ram_used_mb.toFixed(0)} / ${sample.ram_total_mb.toFixed(0)} MB (${sample.ram_used_pct.toFixed(1)}%, free ${sample.ram_free_mb.toFixed(0)} MB)`
      );
      if (sample.gpu_util_pct !== null) {
        console.log(
          `  GPU util:  ${sample.gpu_util_pct}% (limit ${sample.max_gpu_pct}%), temp=${sample.gpu_temp_c}C, clock=${sample.gpu_clock_mhz} MHz`
        );
      }
      if (sample.thermal_pressure !== null) {
        console.log(`  Thermal:   ${sample.thermal_pressure}`);
      }
      if (sample.ok) {
        console.log(`  Status:    OK (machine is idle)`);
      } else {
        console.log(`  Status:    WARNING`);
        for (const w of sample.warnings) console.log(`  WARN: ${w}`);
      }
    }
    return strict && !sample.ok ? 1 : 0;
  }

  if (mode === "summarize") {
    if (!summarizePath) throw new Error("--summarize requires a receipt JSON path");
    if (!existsSync(summarizePath)) throw new Error(`Receipt file not found: ${summarizePath}`);
    const receipt = readJsonReadOnly<AbReceipt>(summarizePath);
    const errs = validateReceipt(receipt);
    if (errs.length > 0) {
      console.error(`Warning: receipt has ${errs.length} schema issue(s):`);
      for (const e of errs.slice(0, 10)) console.error(`  - ${e}`);
    }
    process.stdout.write(formatSummaryMarkdown(receipt, showAll));
    return 0;
  }

  if (mode === "dry-run") {
    if (!armRaw && !armsRaw) throw new Error("--dry-run requires --arm <A..K>");
    const machine = parseMachineId(machineRaw ?? detectLocalMachine() ?? "adais");
    const arms = armsRaw ? armsRaw.split(",").map(parseArmId) : [parseArmId(armRaw!)];
    const resolutions = resRaw ? resRaw.split(",").map((s) => parseResolution(s).key) : [parseResolution(`${width}x${height}`).key];
    for (const arm of arms) {
      for (const res of resolutions) {
        const parsed = parseResolution(res);
        const plan = buildLaunchPlan({
          machine,
          arm,
          width: parsed.width,
          height: parsed.height,
          displayScale,
          noDgpu,
          renderDistance: rd,
          simulationDistance: rd,
          warmupFrames: warmup,
          measuredFrames: frames,
          heapMb,
          fullscreen,
          shaderPack: packFilter ?? undefined,
          shaderpacksDir,
          prismRoot,
          tempRoot,
          worldSource,
          javaExe,
          marrowDll,
          clotPath,
          agentJar,
          probeJar,
        });
        printDryRun(plan, asJson);
      }
    }
    return 0;
  }

  // mode === "run"
  if (!armsRaw && !armRaw) throw new Error("--run requires --arms <A,B,C,D>");
  if (!outPath) throw new Error("--run requires --out <receipt.json>");
  const detected = detectLocalMachine();
  if (!machineRaw && !detected) {
    throw new Error(`Could not detect machine from hostname "${hostname()}"; pass --machine <adais|blade|air>`);
  }
  const machine = parseMachineId(machineRaw ?? detected!);
  const arms = armsRaw ? armsRaw.split(",").map(parseArmId) : [parseArmId(armRaw!)];
  const resolutions = resRaw ? resRaw.split(",").map((s) => parseResolution(s).key) : [parseResolution(`${width}x${height}`).key];

  return executeRun({
    machine,
    arms,
    resolutions,
    runs,
    warmupFrames: warmup,
    measuredFrames: frames,
    displayScale,
    noDgpu,
    renderDistance: rd,
    heapMb,
    timeoutSec,
    outPath,
    force,
    allowBusy,
    cleanVerify,
    idleSampleMs: sampleMs,
    prismRoot,
    tempRoot,
    worldSource,
    shaderpacksDir,
    javaExe,
    marrowDll,
    clotPath,
    agentJar,
    probeJar,
    packFilter,
    asJson,
  });
}

if (import.meta.main) {
  main(process.argv.slice(2))
    .then((code) => process.exit(code))
    .catch((err) => {
      console.error(`Error: ${err instanceof Error ? err.message : String(err)}`);
      process.exit(2);
    });
}
