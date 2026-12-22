export interface NativeRow {
  metric: string;
  marrow: string;
  baseline: string;
  note: string;
}

export const NATIVE_ROWS: NativeRow[] = [
  { metric: "Native CLI binary", marrow: "1.28 MiB", baseline: "-", note: "marrow.exe (Windows x64)" },
  { metric: "Pack 200 mods", marrow: "0.57 ms", baseline: "-", note: "36.0 KiB fused image" },
  { metric: "Warm pack load", marrow: "51.2 µs", baseline: "-", note: "+21.1 µs integrity check" },
  { metric: "Asset lookup", marrow: "11.2 ns", baseline: "-", note: "Sorted hash lookup" },
  { metric: "Reload on save", marrow: "292 ms", baseline: "-", note: "Incremental dev rebuild" },
  {
    metric: "10,000-machine tick",
    marrow: "29.5 µs",
    baseline: "181.4 µs",
    note: "0 B vs 180.0 KB/tick on OpenJDK 25 (6.15x, bit-exact)",
  },
];

export interface FpsRow {
  pack: string;
  marrow: string;
  iris: string;
  ratio: string;
  caveat?: boolean;
}

export interface FpsGroup {
  id: string;
  label: string;
  detail: string;
  rows: FpsRow[];
  footnote: string;
}

// Synced from marrow/bench/receipts/rtx5070ti_fps.json and m4_air_fps.json
export const FPS_GROUPS: FpsGroup[] = [
  {
    id: "rtx-1080",
    label: "RTX 5070 Ti (1080p)",
    detail: "RTX 5070 Ti · 1920×1080 · 12 chunks",
    rows: [
      { pack: "MakeUp UltraFast", marrow: "1,212.3", iris: "750.9", ratio: "1.61×" },
      { pack: "Comp. Reimagined", marrow: "910.3", iris: "400.8", ratio: "2.27×" },
      { pack: "Comp. Unbound", marrow: "892.2", iris: "365.4", ratio: "2.44×" },
      { pack: "BSL", marrow: "807.2", iris: "441.6", ratio: "1.83×" },
    ],
    footnote:
      "Average FPS against Iris on the legacy Minecraft 1.21.1 baseline stack (Windows 11, 12 chunks). Higher is better. Vanilla baseline without shaders: 1,679.5 FPS.",
  },
  {
    id: "rtx-1440",
    label: "RTX 5070 Ti (3440×1440)",
    detail: "RTX 5070 Ti · 3440×1421 actual · 12 chunks",
    rows: [
      { pack: "MakeUp UltraFast", marrow: "665.7", iris: "271.4", ratio: "2.45×" },
      { pack: "Comp. Reimagined", marrow: "473.9", iris: "174.2", ratio: "2.72×" },
      { pack: "Comp. Unbound", marrow: "463.7", iris: "166.9", ratio: "2.78×" },
      { pack: "BSL", marrow: "430.8", iris: "196.2", ratio: "2.20×" },
    ],
    footnote:
      "Windowed ultrawide clamped to 3440×1421 on both runners. Same legacy 1.21.1 baseline stack. Vanilla baseline: 2,134.9 FPS.",
  },
  {
    id: "m4-1080",
    label: "Apple M4 Air",
    detail: "Apple M4 MacBook Air · 1920×1080 · 12 chunks",
    rows: [
      { pack: "MakeUp UltraFast", marrow: "196.4", iris: "84.9", ratio: "2.31×" },
      { pack: "Comp. Reimagined", marrow: "158.4", iris: "57.2", ratio: "2.77×" },
      { pack: "Comp. Unbound", marrow: "156.7", iris: "42.0", ratio: "3.73×" },
      { pack: "BSL", marrow: "127.8", iris: "42.7", ratio: "2.99×" },
      { pack: "Mellow (sustained 2560×1664)", marrow: "59.9", iris: "77.6", ratio: "0.77×", caveat: true },
    ],
    footnote:
      "Fanless M4 Air (cool idle for 1080p; sustained run for 2560×1664 Mellow, where Iris is faster). Across the top 30 shader packs on macOS OpenGL 4.1, Bloodstream ran 30/30 while Iris ran 15/30.",
  },
];

export interface StartupRow {
  pack: string;
  jars: string;
  time: string;
  note: string;
}

// Synced 1:1 from marrow/bench/receipts/prism_startup.json & legacy_tax_audit.json
export const STARTUP_ROWS: StartupRow[] = [
  { pack: "Bloodstream 1.21.1", jars: "5 JARs", time: "15.19 s", note: "Title screen (17.87 s in-game)" },
  { pack: "Distantly Optimized 26.1.2", jars: "24 JARs + 179 nested", time: "24.00 s", note: "Last startup atlas (Fabric)" },
  { pack: "IE-Expert-GTNH 1.7.10", jars: "146 JARs", time: "40.19 s", note: "FML loading bar" },
  { pack: "ATM10: Sky 1.21.1", jars: "329 JARs", time: "45.80 s", note: "Title screen (79.36 s in-game)" },
  { pack: "Enigmatica 2: Expert 1.12.2", jars: "271 JARs", time: "96.12 s", note: "Cleanroom launch" },
];

export interface SizeRow {
  item: string;
  size: string;
  note: string;
}

// Synced 1:1 from marrow/bench/receipts/bundle_sizes.json (1 KiB = 1,024 B, 1 MiB = 1,048,576 B)
export const SIZE_ROWS: SizeRow[] = [
  { item: "marrow-agent.jar", size: "42.2 KiB", note: "Thin Java host bridge (43,250 B)" },
  { item: "Fabric + API + Iris + Sodium", size: "10.53 MiB", note: "MC 26.1.2 stack (11,046,429 B)" },
  { item: "NeoForge + Iris + Sodium", size: "18.27 MiB", note: "MC 1.21.1 stack (19,160,227 B)" },
];
