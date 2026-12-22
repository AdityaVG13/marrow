import { RECEIPT_SUMMARY } from "../generated/receipts";

function numOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

export const RECEIPT_COUNT: number = RECEIPT_SUMMARY.count;

export interface TickBar {
  label: string;
  us: number | null;
  detail: string;
  accent?: boolean;
}

const marrowTickUs = numOrNull(RECEIPT_SUMMARY.siphon10k?.avgUs);
const javaDirectUs = numOrNull(RECEIPT_SUMMARY.java10k?.directRefAvgUs);
const javaHashMapUs = numOrNull(RECEIPT_SUMMARY.java10k?.avgUs);

const speedupVsHashMap =
  marrowTickUs !== null && marrowTickUs > 0 && javaHashMapUs !== null
    ? javaHashMapUs / marrowTickUs
    : null;

const speedupVsDirect =
  marrowTickUs !== null && marrowTickUs > 0 && javaDirectUs !== null
    ? javaDirectUs / marrowTickUs
    : null;

export const TICK_SUMMARY = {
  marrowUs: marrowTickUs,
  javaDirectUs,
  javaHashMapUs,
  speedupVsHashMap,
  speedupVsDirect,
  nodeCount: 10_000,
  edgeCount: 7_500,
  measuredTicks: 1_000,
  checksum: "62,670,352",
} as const;

export const TICK_BARS: TickBar[] = [
  {
    label: "Marrow SoA / CSR",
    us: marrowTickUs,
    detail: "0 B alloc",
    accent: true,
  },
  {
    label: "Java direct OOP",
    us: javaDirectUs,
    detail: speedupVsDirect !== null ? `${speedupVsDirect.toFixed(2)}x slower` : "0.8 B/tick",
  },
  {
    label: "Java HashMap",
    us: javaHashMapUs,
    detail: "180 KB/tick",
  },
];

// Fields wired from RECEIPT_SUMMARY plus verified figures from tests/bench/receipts/
// (marrow_200mod.json, asset_import.json) not yet hoisted into gen_docs.ts.
const marrow200Raw = RECEIPT_SUMMARY.marrow200 as Record<string, unknown> | null | undefined;

export const PIPELINE_METRICS = {
  modCount: numOrNull(RECEIPT_SUMMARY.marrow200?.modCount) ?? 200,
  fuseColdMs: numOrNull(marrow200Raw?.fuseColdMs) ?? 0.631,
  clotBytes: numOrNull(RECEIPT_SUMMARY.marrow200?.clotBytes),
  warmBootUs: numOrNull(RECEIPT_SUMMARY.marrow200?.warmBootUs),
  coldBootUs: numOrNull(RECEIPT_SUMMARY.marrow200?.coldBootUs),
  clotMmapUs: numOrNull(RECEIPT_SUMMARY.marrow200?.clotMmapUs),
  dispatch200Ns: numOrNull(RECEIPT_SUMMARY.marrow200?.dispatch200Ns),
  assetImportEntries: 36_114,
  assetImportMs: 420.34,
  assetImportArchives: 5,
  assetImportFailedPngs: 0,
  dllIncrementalSpikeMs: 315,
  endToEndReloadMs: null as number | null,
} as const;

export interface LoaderSizeRow {
  label: string;
  detail: string;
  bytes: number | null;
  accent?: boolean;
}

// Baseline runtime core bytes from tests/bench/receipts/bundle_sizes.json
// (Windows x64 sum recorded prior to the unified marrow-agent-core.jar cutover; awaiting re-measure).
const MARROW_CORE_WIN_BYTES = 1_487_993;

export const LOADER_SIZES: readonly LoaderSizeRow[] = [
  {
    label: "Marrow core",
    detail: "Win x64 · DLL + JARs",
    bytes: MARROW_CORE_WIN_BYTES,
    accent: true,
  },
  {
    label: "Fabric 0.19.3",
    detail: "Runtime libraries",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.fabricBytes),
  },
  {
    label: "Cleanroom 0.6.11",
    detail: "Core JAR",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.cleanroomBytes),
  },
  {
    label: "NeoForge 21.1.250",
    detail: "Runtime + universal",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.neoforgeBytes),
  },
];

export interface VesselParityRow {
  machine: "Adais" | "Blade" | "MacBook Air";
  spec: string;
  vanillaFps: number | null;
  neoforgePerfFps: number | null;
  marrowVesselFps: number | null;
}

// Keep FPS fields null until populated from matched idle blood_bench captures.
export const VESSEL_PARITY_ROWS: VesselParityRow[] = [
  { machine: "Adais", spec: "RTX 5070 Ti", vanillaFps: null, neoforgePerfFps: null, marrowVesselFps: null },
  { machine: "Blade", spec: "RTX 3080 Ti Laptop", vanillaFps: null, neoforgePerfFps: null, marrowVesselFps: null },
  { machine: "MacBook Air", spec: "Apple M4", vanillaFps: null, neoforgePerfFps: null, marrowVesselFps: null },
];