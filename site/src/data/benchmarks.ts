import { RECEIPT_SUMMARY } from "../generated/receipts";

export interface FpsRow {
  pack: string;
  marrow: number;
  iris?: number;
  ratio?: string;
  note?: string;
  caveat?: boolean;
}

export interface FpsPreset {
  id: string;
  label: string;
  res: string;
  rd: string;
  vanilla: number;
  rows: FpsRow[];
  footnote?: string;
}

export const RTX_PRESETS: FpsPreset[] = [
  {
    id: "1080-12",
    label: "1080p · rd=12",
    res: "1920×1080",
    rd: "rd=12",
    vanilla: 1679.5,
    rows: [
      { pack: "MakeUp UltraFast", marrow: 1212.3, iris: 750.9, ratio: "1.61×" },
      { pack: "Comp. Reimagined", marrow: 910.3, iris: 400.8, ratio: "2.27×" },
      { pack: "Comp. Unbound", marrow: 892.2, iris: 365.4, ratio: "2.44×" },
      { pack: "BSL", marrow: 807.2, iris: 441.6, ratio: "1.83×" },
    ],
  },
  {
    id: "1440uw-12",
    label: "3440×1440 · rd=12",
    res: "3440×1440",
    rd: "rd=12",
    vanilla: 2134.9,
    rows: [
      { pack: "MakeUp UltraFast", marrow: 665.7, iris: 271.4, ratio: "2.45×" },
      { pack: "Comp. Reimagined", marrow: 473.9, iris: 174.2, ratio: "2.72×" },
      { pack: "Comp. Unbound", marrow: 463.7, iris: 166.9, ratio: "2.78×" },
      { pack: "BSL", marrow: 430.8, iris: 196.2, ratio: "2.20×" },
    ],
  },
  {
    id: "1440uw-24",
    label: "3440×1440 · rd=24",
    res: "3440×1440",
    rd: "rd=24",
    vanilla: 936.3,
    rows: [
      { pack: "MakeUp UltraFast", marrow: 480.5, iris: 301.9, ratio: "1.59×" },
      { pack: "Comp. Reimagined", marrow: 351.7, iris: 167.9, ratio: "2.09×" },
      { pack: "BSL", marrow: 293.3, iris: 182.0, ratio: "1.61×" },
    ],
  },
  {
    id: "1440uw-32",
    label: "3440×1440 · rd=32",
    res: "3440×1440",
    rd: "rd=32",
    vanilla: 806.4,
    rows: [
      { pack: "MakeUp UltraFast", marrow: 395.3 },
      { pack: "Comp. Reimagined", marrow: 312.6 },
      { pack: "BSL", marrow: 248.3 },
    ],
    footnote: "Iris column omitted where no matching rd=32 pass was recorded on the same run.",
  },
];

export const M4_PRESETS: FpsPreset[] = [
  {
    id: "m4-12",
    label: "1080p · rd=12",
    res: "1920×1080",
    rd: "rd=12",
    vanilla: 390.1,
    rows: [
      { pack: "MakeUp UltraFast", marrow: 196.4, iris: 84.9, ratio: "2.3×" },
      { pack: "Comp. Reimagined", marrow: 158.4, iris: 57.2, ratio: "2.8×" },
      { pack: "Comp. Unbound", marrow: 156.7, iris: 42.0, ratio: "3.7×" },
      { pack: "BSL", marrow: 127.8, iris: 42.7, ratio: "3.0×" },
    ],
    footnote: "Fanless Apple M4 MacBook Air, cool idle, identical 4-mod stack (Sodium 0.6.13 + ImmediatelyFast + FerriteCore + ModernFix). Sustained loads throttle on fanless silicon.",
  },
  {
    id: "m4-pan",
    label: "Sunset pan · rd=16/24",
    res: "1920×1080",
    rd: "rd=16 & rd=24",
    vanilla: 220,
    rows: [
      { pack: "Sunset pan rd=16 (avg)", marrow: 177.9, iris: 56.7, ratio: "3.1×" },
      { pack: "Sunset pan rd=16 (1% low)", marrow: 90.0, iris: 29.4, ratio: "3.1×" },
      { pack: "Sunset pan rd=24 (avg)", marrow: 105.5, iris: 42.8, ratio: "2.5×" },
      { pack: "#09 Mellow (sustained v3)", marrow: 59.9, iris: 77.6, ratio: "0.77×", caveat: true, note: "Honest loss: Iris led sustained v3 on Mellow." },
    ],
    footnote: "Every honest comparison includes losses. On #09 Mellow sustained v3 on M4, Iris finished at 77.6 FPS vs 59.9 FPS (0.77×).",
  },
];

export const M4_COMPAT = {
  total: 30,
  marrow: { run: 30, gl41: 0, error: 0, sigsegv: 0 },
  iris: { run: 15, gl41: 4, error: 6, sigsegv: 5 },
};

export interface StartupRow {
  id: string;
  label: string;
  stack: string;
  jars: string;
  titleSec: number;
  inGameSec?: number;
  inGameLabel?: string;
  detail: string;
  modeled?: boolean;
  isMarrow?: boolean;
}

const r200 = RECEIPT_SUMMARY.marrow200;
const has200Receipt = Boolean(r200 && r200.status !== "pending_fuse" && typeof r200.warmBootUs === "number");
const warmMountMs = has200Receipt && r200 && typeof r200.warmBootUs === "number" ? r200.warmBootUs / 1000 : 0.9;

export const MARROW_200_BOOT = {
  hasReceipt: has200Receipt,
  mountMs: warmMountMs,
  mountLabel: has200Receipt ? `${warmMountMs.toFixed(2)} ms` : "< 1 ms",
  withGpuLabel: "~3.8–12 ms",
  receiptCount: RECEIPT_SUMMARY.count,
  loaders: RECEIPT_SUMMARY.loaders,
  java10k: RECEIPT_SUMMARY.java10k,
  siphon10k: RECEIPT_SUMMARY.siphon10k,
};

export const STARTUP_ROWS: StartupRow[] = [
  {
    id: "marrow-200",
    label: "Marrow (200 mods)",
    stack: "1 .clot mmap + fused lib",
    jars: "0 ASM / 0 Mixin",
    titleSec: MARROW_200_BOOT.mountMs / 1000,
    inGameLabel: `${MARROW_200_BOOT.withGpuLabel} w/ GPU upload`,
    detail: MARROW_200_BOOT.hasReceipt
      ? "Measured from marrow/bench/receipts/marrow_200mod.json."
      : "Warm loader mount target (18.2 µs 1 MiB mmap + static fused dispatch). Modeled until hardware receipt.",
    modeled: !MARROW_200_BOOT.hasReceipt,
    isMarrow: true,
  },
  {
    id: "bloodstream-1211",
    label: "Bloodstream 1.21.1",
    stack: "NeoForge",
    jars: "5 JARs",
    titleSec: 15.19,
    inGameSec: 17.87,
    detail: "Bloodstream v4 shader prewarm took 39.5 ms (< 0.3% of the 15.19 s title boot).",
  },
  {
    id: "distantly-2612",
    label: "Distantly Optimized",
    stack: "26.1.2 Fabric",
    jars: "26 JARs · 133 sub-mods",
    titleSec: 24.0,
    inGameLabel: "~33.0 s w/ GLProxy",
    detail: "Modern Fabric stack with performance mods enabled on NVMe.",
  },
  {
    id: "gtnh-1710",
    label: "IE-Expert-GTNH",
    stack: "1.7.10 Forge + LWJGL3ify J25",
    jars: "151 JARs",
    titleSec: 46.0,
    inGameLabel: "~52.5 s in-game",
    detail: "Classic 1.7.10 on Java 25 with LWJGL3ify.",
  },
  {
    id: "atm10-1211",
    label: "ATM10: To the Sky",
    stack: "1.21.1 NeoForge",
    jars: "330 JARs",
    titleSec: 45.8,
    inGameSec: 79.36,
    detail: "45.80 s title + 33.56 s world = 79.36 s. 52,042 recipes took 14.77 s; JEI took 19.66 s.",
  },
  {
    id: "e2e-1122",
    label: "Enigmatica 2: Expert",
    stack: "1.12.2 Cleanroom J21",
    jars: "273 JARs",
    titleSec: 95.0,
    inGameLabel: "~125 s+ in-game",
    detail: "Measured on Ryzen 9 9950X3D + NVMe with Cleanroom J21.",
  },
];

export const TOOLCHAIN_METRICS = [
  { label: "Incremental --dev hot-reload", value: "315 ms", note: "blood 0.0.12 Windows .dll" },
  { label: "Cold .dll build (--opt=2)", value: "0.99 s", note: "Full optimization" },
  { label: "Full bshader_core (10,923 LOC)", value: "1.42 s", note: "796.5 KiB binary" },
  { label: "Java 25 FFM critical(false)", value: "13.3 ns", note: "1M calls in 13.32 ms" },
  { label: "3-pointer HostFrame crossing", value: "17.0 ns", note: "Zero-copy off-heap frame" },
  { label: "Java 21 LWJGL JNI.invokePPPI", value: "22.2 ns", note: "Fallback without FFM" },
  { label: "1 MiB .clot mmap (MapViewOfFile)", value: "18.2 µs", note: "0.018 ms kernel map" },
  { label: "Warm 200-mod mount target", value: MARROW_200_BOOT.mountLabel, note: MARROW_200_BOOT.hasReceipt ? "Receipt verified" : "Modeled until receipt", modeled: !MARROW_200_BOOT.hasReceipt },
];

export const BUNDLE_METRICS = [
  {
    label: "30 shader packs (zipped)",
    marrowValue: "58.7 KiB",
    marrowPct: 0.08,
    legacyValue: "77.8 MB",
    legacyPct: 100,
    ratio: "1,294× smaller",
    note: "Compiled .blood pack descriptors vs. raw GLSL + texture zips.",
  },
  {
    label: "Shader pack swap latency",
    marrowValue: "0.001–0.004 ms",
    marrowPct: 0.05,
    legacyValue: "2,140–9,874 ms",
    legacyPct: 100,
    ratio: "Instant retarget",
    note: "UBO swap + mid-sweep transition vs. Iris full pack reload.",
  },
  {
    label: "bshader_core native binary",
    marrowValue: "796.5 KiB",
    marrowPct: 12,
    legacyValue: "10,923 LOC",
    legacyPct: 100,
    ratio: "1.42 s build",
    note: "Compiles compiler, pack evaluator, GLSL patcher, and shadow math into one slice.",
    single: true,
  },
];
