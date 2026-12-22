#!/usr/bin/env bun
// Generates src/generated/apiDocs.ts via `marrow docs --root . --json --site-schema`
// (plus workspace package metadata parsed directly from ../workspace.blood)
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
const WORKSPACE_FILE = join(REPO_DIR, "workspace.blood");
const MARROW_BIN = process.env.MARROW_BIN || "marrow";

function numOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function strOrNull(value: unknown): string | null {
  return typeof value === "string" ? value : null;
}

function boolOrNull(value: unknown): boolean | null {
  return typeof value === "boolean" ? value : null;
}

function parseWorkspaceMembers(raw: string): string[] {
  const withoutComments = raw.replace(/\/\/[^\n]*/g, "");
  const block = withoutComments.match(/members\s*:\s*\[([\s\S]*?)\]/);
  if (!block) {
    throw new Error(`Could not find \`members: [...]\` in ${WORKSPACE_FILE}.`);
  }
  const members = [...block[1].matchAll(/"([^"]+)"/g)].map((m) => m[1]);
  if (members.length === 0) {
    throw new Error(`No workspace members found in ${WORKSPACE_FILE}.`);
  }
  return members;
}

async function loadWorkspaceMembers(): Promise<string[]> {
  const file = Bun.file(WORKSPACE_FILE);
  if (!(await file.exists())) {
    throw new Error(`Missing workspace manifest: ${WORKSPACE_FILE}`);
  }
  return parseWorkspaceMembers(await file.text());
}

async function loadDocsFromCli(): Promise<DocsPayload> {
  let proc: ReturnType<typeof Bun.spawn>;
  try {
    proc = Bun.spawn([MARROW_BIN, "docs", "--root", ".", "--json", "--site-schema"], {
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
    throw new Error(`Unexpected JSON payload from \`${MARROW_BIN} docs --root . --json --site-schema\`.`);
  }
  return {
    count: parsed.items.length,
    packages: parsed.packages,
    items: parsed.items,
  };
}

function artifactBytes(entry: Record<string, any> | undefined): number | null {
  if (!entry) return null;
  if (entry.status && entry.status !== "measured") return null;
  return numOrNull(entry.bytes);
}

async function main() {
  const [workspaceMembers, payload] = await Promise.all([loadWorkspaceMembers(), loadDocsFromCli()]);
  const packageCount = workspaceMembers.length;
  const pkgStats = payload.packages;
  const allItems = payload.items;

  // Scan optional hardware benchmark receipts and emit a compact summary.
  // Missing or unmeasured entries stay `null` or `"pending"` (never fabricated as 0).
  const receiptIndex: { file: string; type: string; generatedAt: string; status: string | null }[] = [];
  const byFile = new Map<string, Record<string, any>>();
  const receiptsDir = join(REPO_DIR, "tests", "bench", "receipts");
  try {
    const glob = new Bun.Glob("*.json");
    for await (const file of glob.scan({ cwd: receiptsDir })) {
      const raw = await Bun.file(join(receiptsDir, file)).text();
      const parsed = JSON.parse(raw) as Record<string, any>;
      byFile.set(file, parsed);
      receiptIndex.push({
        file,
        type: String(parsed?.receipt_type ?? parsed?.schema_version ?? "unknown"),
        generatedAt: String(parsed?.generated_at ?? ""),
        status: strOrNull(parsed?.status),
      });
    }
    receiptIndex.sort((a, b) => a.file.localeCompare(b.file));
  } catch {
    // No receipts directory yet.
  }

  const m200 = byFile.get("marrow_200mod.json");
  const bs = byFile.get("bundle_sizes.json");
  const j10k = byFile.get("java_blockentity_10k.json");
  const ai = byFile.get("asset_import.json");
  const vp = byFile.get("vessel_ab_parity.json");

  const pack200 = m200?.synthetic_pack_200 as Record<string, any> | undefined;
  const pack200Measured = pack200?.status === "measured";
  const siphon = m200?.siphon_10k_soa as Record<string, any> | undefined;
  const siphonMeasured = siphon?.status === "measured";
  const toolchain = m200?.toolchain_baselines as Record<string, any> | undefined;
  const vpArms = Array.isArray(vp?.arms) ? (vp.arms as Record<string, any>[]) : [];

  const receiptSummary = {
    count: receiptIndex.length,
    packageCount,
    files: receiptIndex,
    marrow200: pack200
      ? {
          status: String(pack200.status ?? "pending"),
          modCount: numOrNull(pack200.mod_count),
          fuseColdMs: pack200Measured ? numOrNull(pack200.fuse_cold_ms) : null,
          fuseIncrementalMs: pack200Measured ? numOrNull(pack200.fuse_incremental_ms) : null,
          warmBootUs: pack200Measured ? numOrNull(pack200.warm_boot_us) : null,
          coldBootUs: pack200Measured ? numOrNull(pack200.cold_boot_us) : null,
          clotMmapUs: pack200Measured ? numOrNull(pack200.clot_mmap_us) : null,
          clotMmapWarmUs: pack200Measured ? numOrNull(pack200.clot_mmap_warm_us) : null,
          clotVerifyHeaderUs: pack200Measured ? numOrNull(pack200.clot_verify_header_us) : null,
          clotVerifyBlake3Us: pack200Measured ? numOrNull(pack200.clot_verify_blake3_us) : null,
          clotBytes: pack200Measured ? numOrNull(pack200.clot_bytes) : null,
          assetLookupNs: pack200Measured ? numOrNull(pack200.asset_lookup_ns) : null,
          dllBytes: pack200Measured ? numOrNull(pack200.dll_bytes) : null,
          dispatch200Ns: pack200Measured ? numOrNull(pack200.dispatch_200_mods_ns) : null,
        }
      : null,
    toolchainBaselines: toolchain
      ? {
          sourceStatus: strOrNull(toolchain.source_status) ?? "pending",
          dllBuildColdS: numOrNull(toolchain.dll_build_cold_s),
          dllBuildIncrementalDevMs: numOrNull(toolchain.dll_build_incremental_dev_ms),
        }
      : null,
    loaders: bs?.loaders
      ? {
          fabricBytes: numOrNull(bs.loaders.fabric_0_19_3?.runtime_libraries_bytes),
          fabricPlusApiBytes: numOrNull(bs.representative_stacks?.fabric_0_19_3_plus_api_bytes),
          cleanroomBytes: numOrNull(bs.loaders.cleanroom_0_6_11_alpha?.core_jar_bytes),
          neoforgeBytes: numOrNull(bs.loaders.neoforge_21_1_250?.runtime_plus_universal_bytes),
        }
      : null,
    marrowArtifacts: bs?.marrow_artifacts
      ? {
          marrowExeBytes: artifactBytes(bs.marrow_artifacts.marrow_exe),
          marrowDllBytes: artifactBytes(bs.marrow_artifacts.marrow_dll),
          marrowBridgeJarBytes: artifactBytes(bs.marrow_artifacts.marrow_bridge_jar),
          marrowAgentJarBytes: artifactBytes(bs.marrow_artifacts.marrow_agent_jar),
          libmarrowDylibStatus: strOrNull(bs.marrow_artifacts.libmarrow_dylib?.status) ?? "pending_build",
          libmarrowDylibBytes: artifactBytes(bs.marrow_artifacts.libmarrow_dylib),
          packClotStatus: strOrNull(bs.marrow_artifacts.pack_clot?.status) ?? "pending_build",
          packClotBytes: artifactBytes(bs.marrow_artifacts.pack_clot),
          runtimeCoreWinBytes: numOrNull(bs.marrow_artifacts.runtime_core_win_bytes),
          runtimePlusClotWinBytes: numOrNull(bs.marrow_artifacts.runtime_plus_clot_win_bytes),
        }
      : null,
    comparisons: bs?.comparisons
      ? {
          fabricLoaderPlusApiOverMarrowCore: numOrNull(bs.comparisons.fabric_loader_plus_api_over_marrow_core),
          neoforgeLoaderOverMarrowCore: numOrNull(bs.comparisons.neoforge_loader_over_marrow_core),
          fabricShaderStackOverMarrowPlusClot: numOrNull(bs.comparisons.fabric_shader_stack_over_marrow_plus_clot),
          neoforgeShaderStackOverMarrowPlusClot: numOrNull(bs.comparisons.neoforge_shader_stack_over_marrow_plus_clot),
        }
      : null,
    java10k: j10k
      ? {
          avgUs: numOrNull(j10k.avg_us_per_tick),
          p95Us: numOrNull(j10k.p95_us),
          directRefAvgUs: numOrNull(j10k.modes?.direct_ref_oop?.avg_us_per_tick),
          bytesAllocatedPerTick: numOrNull(j10k.modes?.hashmap_blockentity?.bytes_allocated_per_tick),
        }
      : null,
    siphon10k: siphon
      ? {
          status: String(siphon.status ?? "pending"),
          nodeCount: numOrNull(siphon.node_count),
          edgeCount: numOrNull(siphon.edge_count),
          avgUs: siphonMeasured ? numOrNull(siphon.avg_us_per_tick) : null,
          bytesAllocated: siphonMeasured ? numOrNull(siphon.bytes_allocated) : null,
          nodesPerSec: siphonMeasured ? numOrNull(siphon.nodes_per_sec) : null,
          checksum: siphonMeasured ? numOrNull(siphon.checksum) : null,
        }
      : null,
    assetImport: ai?.totals
      ? {
          archiveCount: numOrNull(ai.totals.archive_count),
          includedTextures: numOrNull(ai.totals.import_included_textures),
          failedPngs: numOrNull(ai.totals.failed_pngs),
          includedTotal: numOrNull(ai.totals.included_total),
          totalEntries: numOrNull(ai.totals.total_entries),
          importMs: numOrNull(ai.totals.import_ms),
          clotBytes: numOrNull(ai.totals.clot_bytes),
          zipBytes: numOrNull(ai.totals.zip_bytes),
          allDigestsOk: boolOrNull(ai.totals.all_digests_ok),
        }
      : null,
    vesselParity: vp
      ? {
          status: strOrNull(vp.status) ?? "pending",
          armCount: vpArms.length,
          measuredArmCount: vpArms.filter((a) => a?.status === "measured").length,
          pendingArmCount: vpArms.filter((a) => a?.status !== "measured").length,
        }
      : {
          status: "pending",
          armCount: 0,
          measuredArmCount: 0,
          pendingArmCount: 0,
        },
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
export const WORKSPACE_PACKAGE_COUNT = ${packageCount};
export const WORKSPACE_PACKAGES: readonly string[] = ${JSON.stringify(workspaceMembers, null, 2)};
export const API_METADATA = {
  generatedAt: ${JSON.stringify(generatedAt)},
  packageCount: ${packageCount},
  documentedPackageCount: ${pkgStats.length},
  itemCount: ${allItems.length},
} as const;
export const API_PACKAGES: PkgStat[] = ${JSON.stringify(pkgStats, null, 2)};
export const API_ITEMS: ApiItem[] = ${JSON.stringify(allItems)};
`;

  const receiptsOut = `// Auto-generated compact summary by site/scripts/gen_docs.ts on ${generatedAt}
export const RECEIPT_SUMMARY = ${JSON.stringify(receiptSummary, null, 2)} as const;
`;

  await Bun.write(join(OUT_DIR, "apiDocs.ts"), apiOut);
  await Bun.write(join(OUT_DIR, "receipts.ts"), receiptsOut);

  console.log(
    `[gen:docs] wrote ${allItems.length} API items across ${pkgStats.length} packages (${packageCount} in workspace.blood) and ${receiptIndex.length} benchmark receipts.`
  );
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
