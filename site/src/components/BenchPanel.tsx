import {
  LOADER_SIZES,
  PIPELINE_METRICS,
  RECEIPT_COUNT,
  TICK_BARS,
  TICK_SUMMARY,
  VESSEL_PARITY_ROWS,
} from "../data/benchmarks";
import { RECEIPT_SUMMARY } from "../generated/receipts";
import { StatusTag } from "./StatusTag";
import { VesselParityStrip } from "./VesselParityStrip";

function fmtUs(v: number | null): string {
  if (v === null) return "Pending";
  return `${v.toFixed(2)} µs`;
}

function fmtUsAsMs(v: number | null): string {
  if (v === null) return "Pending";
  if (v >= 1000) return `${(v / 1000).toFixed(2)} ms`;
  return `${v.toFixed(1)} µs`;
}

function fmtKib(bytes: number | null): string {
  if (bytes === null) return "Pending";
  return `${(bytes / 1024).toFixed(1)} KiB`;
}

function fmtMib(bytes: number | null): string {
  if (bytes === null) return "Pending";
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

export function BenchPanel() {
  const numericTicks = TICK_BARS.map((b) => b.us ?? 0);
  const maxTickUs = Math.max(1, ...numericTicks);
  const numericSizes = LOADER_SIZES.map((s) => s.bytes ?? 0);
  const maxLoaderBytes = Math.max(1, ...numericSizes);

  const marrowSize = LOADER_SIZES.find((row) => row.accent)?.bytes ?? null;
  const neoforgeSize = LOADER_SIZES.find((row) => row.label.startsWith("NeoForge"))?.bytes ?? null;
  const neoforgeRatio =
    marrowSize !== null && marrowSize > 0 && neoforgeSize !== null
      ? neoforgeSize / marrowSize
      : RECEIPT_SUMMARY.comparisons?.neoforgeLoaderOverMarrowCore ?? null;

  const warmMmapUs =
    typeof RECEIPT_SUMMARY.marrow200?.clotMmapWarmUs === "number"
      ? RECEIPT_SUMMARY.marrow200.clotMmapWarmUs
      : PIPELINE_METRICS.warmBootUs;
  const assetLookupNs =
    typeof RECEIPT_SUMMARY.marrow200?.assetLookupNs === "number"
      ? RECEIPT_SUMMARY.marrow200.assetLookupNs
      : null;

  return (
    <div className="bench-layout">
      <div className="bench-grid">
        <article className="bench-card">
          <div className="bench-card-top bench-card-top-tight">
            <span className="bench-kicker">10,000-machine Siphon CSR tick</span>
            <StatusTag tone="ok">Measured</StatusTag>
          </div>
          <div className="bench-stat tnum">
            {TICK_SUMMARY.speedupVsHashMap !== null ? (
              <>
                <span>{TICK_SUMMARY.speedupVsHashMap.toFixed(2)}x</span>
                <span className="bench-stat-unit">vs Java HashMap</span>
              </>
            ) : (
              <span className="is-pending">Pending</span>
            )}
          </div>
          <p className="bench-card-desc">
            Same {TICK_SUMMARY.edgeCount.toLocaleString("en-US")}-edge graph, bit-exact checksum (
            {TICK_SUMMARY.checksum}) over {TICK_SUMMARY.measuredTicks.toLocaleString("en-US")} ticks.
            Zero heap allocations on Marrow SoA / CSR.
          </p>

          <div className="bench-viz bench-mini-bars">
            {TICK_BARS.map((bar) => (
              <div key={bar.label} className="bench-mini-row">
                <div className="bench-mini-head">
                  <span className="bench-mini-label">
                    <span className={bar.accent ? "is-strong" : "is-muted"}>{bar.label}</span>
                    <span className="bench-mini-meta">{bar.detail}</span>
                  </span>
                  <span className={`tnum ${bar.us === null ? "is-pending" : bar.accent ? "is-strong" : "is-muted"}`}>
                    {fmtUs(bar.us)}
                  </span>
                </div>
                <div className="bench-rail" aria-hidden="true">
                  <div
                    className={`bench-fill ${bar.accent ? "is-accent" : "is-base"}`}
                    style={{ width: bar.us !== null ? `${Math.max(4, (bar.us / maxTickUs) * 100).toFixed(1)}%` : "0%" }}
                  />
                </div>
              </div>
            ))}
          </div>

          <p className="bench-card-foot">marrow_200mod.json · java_blockentity_10k.json · OpenJDK 25 · Lower is better</p>
        </article>

        <article className="bench-card">
          <div className="bench-card-top bench-card-top-tight">
            <span className="bench-kicker">Offline fuse &amp; asset import</span>
            <StatusTag tone="ok">Measured</StatusTag>
          </div>
          <div className="bench-stat tnum">
            <span>{PIPELINE_METRICS.fuseColdMs.toFixed(3)}</span>
            <span className="bench-stat-unit">ms cold fuse ({PIPELINE_METRICS.modCount} mods)</span>
          </div>
          <p className="bench-card-desc">
            Packs {PIPELINE_METRICS.modCount} manifests into one BLAKE3-verified .clot offline and verifies{" "}
            {PIPELINE_METRICS.assetImportEntries.toLocaleString("en-US")} upstream ZIP entries with zero failed PNGs.
          </p>

          <dl className="bench-kv">
            <div className="bench-kv-row">
              <dt>
                <span>Packed .clot</span>
                <span className="bench-mini-meta">{PIPELINE_METRICS.modCount} synthetic mods</span>
              </dt>
              <dd className="tnum">{fmtKib(PIPELINE_METRICS.clotBytes)}</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Warm .clot mmap</span>
                <span className="bench-mini-meta">header + map</span>
              </dt>
              <dd className="tnum">{fmtUsAsMs(warmMmapUs)}</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Cold .clot load</span>
                <span className="bench-mini-meta">mmap + BLAKE3</span>
              </dt>
              <dd className="tnum">{fmtUsAsMs(PIPELINE_METRICS.coldBootUs)}</dd>
            </div>
            {assetLookupNs !== null && (
              <div className="bench-kv-row">
                <dt>
                  <span>Asset lookup</span>
                  <span className="bench-mini-meta">xxh64 VFS index</span>
                </dt>
                <dd className="tnum">{assetLookupNs.toFixed(2)} ns</dd>
              </div>
            )}
            <div className="bench-kv-row">
              <dt>
                <span>Asset import</span>
                <span className="bench-mini-meta">
                  {PIPELINE_METRICS.assetImportArchives} ZIPs · {PIPELINE_METRICS.assetImportFailedPngs} failed PNGs
                </span>
              </dt>
              <dd className="tnum">
                {PIPELINE_METRICS.assetImportEntries.toLocaleString("en-US")} in{" "}
                {PIPELINE_METRICS.assetImportMs.toFixed(2)} ms
              </dd>
            </div>
          </dl>

          <p className="bench-card-foot">
            marrow_200mod.json · asset_import.json · {RECEIPT_COUNT} receipts · Win 11 x64
          </p>
        </article>
      </div>

      <article className="bench-card bench-compact-card">
        <div className="bench-card-top bench-card-top-tight">
          <div className="bench-vessel-title">
            <span className="bench-kicker">Core runtime size</span>
            {neoforgeRatio !== null && (
              <StatusTag tone="ok">{neoforgeRatio.toFixed(2)}x smaller than NeoForge</StatusTag>
            )}
          </div>
          <span className="bench-parity-meta tnum">
            {fmtMib(marrowSize)} vs {fmtMib(neoforgeSize)} · Bytes on disk
          </span>
        </div>
        <div className="bench-size-grid">
          {LOADER_SIZES.map((row) => (
            <div key={row.label} className="bench-mini-row">
              <div className="bench-mini-head">
                <span className={row.accent ? "is-strong" : "is-muted"}>{row.label}</span>
                <span className={`tnum ${row.bytes === null ? "is-pending" : row.accent ? "is-strong" : "is-muted"}`}>
                  {fmtMib(row.bytes)}
                </span>
              </div>
              <div className="bench-rail" aria-hidden="true">
                <div
                  className={`bench-fill ${row.accent ? "is-accent" : "is-base"}`}
                  style={{
                    width: row.bytes !== null ? `${Math.max(4, (row.bytes / maxLoaderBytes) * 100).toFixed(1)}%` : "0%",
                  }}
                />
              </div>
              <span className="bench-mini-meta">{row.detail}</span>
            </div>
          ))}
        </div>
      </article>

      <VesselParityStrip rows={VESSEL_PARITY_ROWS} />

      <p className="bench-footnote">
        Standalone runtime is live on 1.21.1 and 26.1.2; 1.7.10 is verified at 10/10 cold-start 200 OK PNG
        captures (fboEnable:true, zero Forge, zero traps, clean exit 0 in 6.16 s). Vessel ships 10 native
        performance modules (109/109 unit tests), measured separately from Bloodstream grading presets.
      </p>
    </div>
  );
}