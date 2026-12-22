#!/usr/bin/env bun
// Generates src/generated/apiDocs.ts via `marrow docs --root packages --json --site-schema`
// and src/generated/receipts.ts from ../tests/bench/receipts/*.json.
import { join, resolve } from "node:path";

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

export interface PkgStat {
  pkg: string;
  dir: string;
  tier: number;
  summary: string;
  count: number;
  origin: "source" | "seeded";
}

interface DocsPayload {
  count: number;
  packages: PkgStat[];
  items: ApiItem[];
}

const SITE_DIR = resolve(import.meta.dir, "..");
const REPO_DIR = resolve(SITE_DIR, "..");
const OUT_DIR = join(SITE_DIR, "src", "generated");
const MARROW_BIN = process.env.MARROW_BIN || "marrow";

// Exclude deprecated Wave-1 `sim` package until removal (BLK-012).
const EXCLUDED_PACKAGES = new Set<string>(["sim"]);

async function loadDocsFromCli(): Promise<DocsPayload> {
  let proc: ReturnType<typeof Bun.spawn>;
  try {
    proc = Bun.spawn([MARROW_BIN, "docs", "--root", "packages", "--json", "--site-schema"], {
      cwd: REPO_DIR,
      stdout: "pipe",
      stderr: "pipe",
    });
  } catch (err) {
    throw new Error(
      `Failed to spawn \`${MARROW_BIN}\` for API docs generation. Ensure \`marrow\` is on PATH or set MARROW_BIN. (${String(err)})`
    );
  }

  const [stdout, stderr, exitCode] = await Promise.all([
    new Response(proc.stdout as ReadableStream<Uint8Array>).text(),
    new Response(proc.stderr as ReadableStream<Uint8Array>).text(),
    proc.exited,
  ]);

  if (exitCode !== 0) {
    const detail = stderr.trim() || stdout.trim();
    throw new Error(`\`${MARROW_BIN} docs\` exited with code ${exitCode}${detail ? `: ${detail}` : ""}`);
  }

  const parsed = JSON.parse(stdout) as Partial<DocsPayload>;
  if (!Array.isArray(parsed.packages) || !Array.isArray(parsed.items)) {
    throw new Error(`Unexpected JSON payload from \`${MARROW_BIN} docs --json --site-schema\`.`);
  }
  return {
    count: parsed.items.length,
    packages: parsed.packages,
    items: parsed.items,
  };
}

async function main() {
  const payload = await loadDocsFromCli();
  const pkgStats = payload.packages.filter((p) => !EXCLUDED_PACKAGES.has(p.pkg));
  const allItems = payload.items.filter((it) => !EXCLUDED_PACKAGES.has(it.pkg));

  // Scan optional hardware benchmark receipts and emit a compact summary
  const receiptIndex: { file: string; type: string; generatedAt: string }[] = [];
  const byFile = new Map<string, Record<string, any>>();
  const receiptsDir = join(REPO_DIR, "tests", "bench", "receipts");
  try {
    const glob = new Bun.Glob("*.json");
    for await (const file of glob.scan({ cwd: receiptsDir })) {
      const raw = await Bun.file(join(receiptsDir, file)).text();
      const parsed = JSON.parse(raw);
      byFile.set(file, parsed);
      receiptIndex.push({
        file,
        type: String(parsed?.receipt_type ?? "unknown"),
        generatedAt: String(parsed?.generated_at ?? ""),
      });
    }
    receiptIndex.sort((a, b) => a.file.localeCompare(b.file));
  } catch {
    // No receipts directory yet
  }

  const m200 = byFile.get("marrow_200mod.json");
  const bs = byFile.get("bundle_sizes.json");
  const j10k = byFile.get("java_blockentity_10k.json");
  const receiptSummary = {
    count: receiptIndex.length,
    files: receiptIndex,
    marrow200: m200?.synthetic_pack_200
      ? {
          status: String(m200.synthetic_pack_200.status ?? "pending_fuse"),
          modCount: Number(m200.synthetic_pack_200.mod_count ?? 200),
          warmBootUs: typeof m200.synthetic_pack_200.warm_boot_us === "number" ? m200.synthetic_pack_200.warm_boot_us : null,
          coldBootUs: typeof m200.synthetic_pack_200.cold_boot_us === "number" ? m200.synthetic_pack_200.cold_boot_us : null,
          clotMmapUs: typeof m200.synthetic_pack_200.clot_mmap_us === "number" ? m200.synthetic_pack_200.clot_mmap_us : null,
          clotBytes: typeof m200.synthetic_pack_200.clot_bytes === "number" ? m200.synthetic_pack_200.clot_bytes : null,
          dispatch200Ns: typeof m200.synthetic_pack_200.dispatch_200_mods_ns === "number" ? m200.synthetic_pack_200.dispatch_200_mods_ns : null,
        }
      : null,
    loaders: bs?.loaders
      ? {
          fabricBytes: Number(bs.loaders.fabric_0_19_3?.runtime_libraries_bytes ?? 0),
          cleanroomBytes: Number(bs.loaders.cleanroom_0_6_11_alpha?.core_jar_bytes ?? 0),
          neoforgeBytes: Number(bs.loaders.neoforge_21_1_250?.runtime_plus_universal_bytes ?? 0),
        }
      : null,
    java10k: typeof j10k?.avg_us_per_tick === "number"
      ? {
          avgUs: j10k.avg_us_per_tick,
          p95Us: Number(j10k.p95_us ?? 0),
          directRefAvgUs: Number(j10k.modes?.direct_ref_oop?.avg_us_per_tick ?? 0),
        }
      : null,
    siphon10k: m200?.siphon_10k_soa
      ? {
          status: String(m200.siphon_10k_soa.status ?? "pending_fuse"),
          avgUs: typeof m200.siphon_10k_soa.avg_us_per_tick === "number" ? m200.siphon_10k_soa.avg_us_per_tick : null,
        }
      : null,
  };

  const generatedAt = new Date().toISOString();
  const apiOut = `// Auto-generated by site/scripts/gen_docs.ts on ${generatedAt}
// Do not edit by hand; run \`bun run gen:docs\`.

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

export interface PkgStat {
  pkg: string;
  dir: string;
  tier: number;
  summary: string;
  count: number;
  origin: "source" | "seeded";
}

export const API_GENERATED_AT = ${JSON.stringify(generatedAt)};
export const API_PACKAGES: PkgStat[] = ${JSON.stringify(pkgStats, null, 2)};
export const API_ITEMS: ApiItem[] = ${JSON.stringify(allItems)};
`;

  const receiptsOut = `// Auto-generated compact summary by site/scripts/gen_docs.ts on ${generatedAt}
export const RECEIPT_SUMMARY = ${JSON.stringify(receiptSummary, null, 2)} as const;
`;

  await Bun.write(join(OUT_DIR, "apiDocs.ts"), apiOut);
  await Bun.write(join(OUT_DIR, "receipts.ts"), receiptsOut);

  console.log(`[gen:docs] wrote ${allItems.length} API items across ${pkgStats.length} packages and ${receiptIndex.length} benchmark receipts.`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
