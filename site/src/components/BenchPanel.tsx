import {
  LOADER_SIZES,
  PIPELINE_METRICS,
  RECEIPT_COUNT,
  TICK_BARS,
  TICK_SUMMARY,
  VESSEL_PARITY_ROWS,
} from "../data/benchmarks";
import { StatusTag } from "./Primitives";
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

  return (
    <div className="bench-layout">
      <div className="bench-grid">
        <article className="bench-card">
          <div className="bench-card-top bench-card-top-tight">
            <span className="bench-kicker">10,000-machine tick</span>
            <StatusTag tone="ok">Measured</StatusTag>
          </div>
          <div className="bench-stat tnum">
            {TICK_SUMMARY.speedupVsHashMap !== null ? (
              <>
                <span>{TICK_SUMMARY.speedupVsHashMap.toFixed(2)}×</span>
                <span className="bench-stat-unit">vs Java HashMap</span>
              </>
            ) : (
              <span className="is-pending">Pending</span>
            )}
          </div>
          <p className="bench-card-desc">
            Same {TICK_SUMMARY.edgeCount.toLocaleString("en-US")}-edge graph, bit-exact checksum (
            {TICK_SUMMARY.checksum}) over {TICK_SUMMARY.measuredTicks.toLocaleString("en-US")} ticks.
            Zero heap allocations. Standalone microbenchmark, not full-world FPS.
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
            <span className="bench-stat-unit">ms cold fuse median</span>
          </div>
          <p className="bench-card-desc">
            Packs {PIPELINE_METRICS.modCount} synthetic manifests into one BLAKE3-verified .clot offline.
            Does not compile code, boot a JVM, or measure Minecraft launch time.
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
                <span>Warm .clot load</span>
                <span className="bench-mini-meta">mmap + header</span>
              </dt>
              <dd className="tnum">{fmtUsAsMs(PIPELINE_METRICS.warmBootUs)}</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Cold .clot load</span>
                <span className="bench-mini-meta">mmap + BLAKE3</span>
              </dt>
              <dd className="tnum">{fmtUsAsMs(PIPELINE_METRICS.coldBootUs)}</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Asset import</span>
                <span className="bench-mini-meta">{PIPELINE_METRICS.assetImportArchives} ZIPs · {PIPELINE_METRICS.assetImportFailedPngs} failed PNGs</span>
              </dt>
              <dd className="tnum">
                {PIPELINE_METRICS.assetImportEntries.toLocaleString("en-US")} in {PIPELINE_METRICS.assetImportMs.toFixed(2)} ms
              </dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Incremental --cdylib</span>
                <span className="bench-mini-meta">compile-only spike</span>
              </dt>
              <dd className="tnum">{PIPELINE_METRICS.dllIncrementalSpikeMs} ms</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>End-to-end reload</span>
                <span className="bench-mini-meta">watch to live swap</span>
              </dt>
              <dd className="is-pending">Pending</dd>
            </div>
          </dl>

          <p className="bench-card-foot">
            RECEIPT_SUMMARY ({RECEIPT_COUNT} receipts) · asset_import.json · Win 11 x64
          </p>
        </article>
      </div>

      <article className="bench-card bench-compact-card">
        <div className="bench-card-top bench-card-top-tight">
          <span className="bench-kicker">Core runtime size</span>
          <span className="bench-parity-meta">Bytes on disk · Excludes Minecraft and modpacks</span>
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
                  style={{ width: row.bytes !== null ? `${Math.max(4, (row.bytes / maxLoaderBytes) * 100).toFixed(1)}%` : "0%" }}
                />
              </div>
              <span className="bench-mini-meta">{row.detail}</span>
            </div>
          ))}
        </div>
      </article>

      <article className="bench-card bench-vessel-card" id="vessel">
        <div className="bench-card-top bench-card-top-tight">
          <div className="bench-vessel-title">
            <h3 className="bench-subhead">Vessel performance suite</h3>
            <StatusTag tone="warn">In active build</StatusTag>
          </div>
          <span className="bench-parity-meta">Separate from Bloodstream</span>
        </div>
        <p className="bench-card-desc bench-vessel-desc">
          Planned native performance modules for terrain meshing, draw batching, HUD caching, occlusion culling,
          and memory deduplication. Standalone 3-machine benchmarks across Adais, Blade, and MacBook Air are pending.
        </p>
        <VesselParityStrip rows={VESSEL_PARITY_ROWS} />
      </article>

      <p className="bench-footnote">
        Platform receipts: 1.21.1 and 26.1.2 standalone runtimes are live; 1.7.10 vanilla title-screen boot is
        verified live (GL and full parity in progress); macOS arm64 native library size receipt is pending.
        Legacy NeoForge + Sodium Bloodstream vs. Iris FPS figures are excluded because Bloodstream's built-in
        presets are single-pass LDR post-process filters, not deferred shaderpacks or Vessel measurements.
      </p>
    </div>
  );
}