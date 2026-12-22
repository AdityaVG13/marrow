import { useState } from "react";
import {
  BUNDLE_METRICS,
  M4_COMPAT,
  M4_PRESETS,
  MARROW_200_BOOT,
  RTX_PRESETS,
  STARTUP_ROWS,
  TOOLCHAIN_METRICS,
} from "../data/benchmarks";
import { DataBar, ShareBar, StatusTag } from "./Primitives";

type BenchTab = "rtx" | "m4" | "startup" | "bundle";

export function BenchPanel() {
  const [tab, setTab] = useState<BenchTab>("rtx");
  const [rtxId, setRtxId] = useState(RTX_PRESETS[0].id);
  const [m4Id, setM4Id] = useState(M4_PRESETS[0].id);

  const rtx = RTX_PRESETS.find((p) => p.id === rtxId) ?? RTX_PRESETS[0];
  const m4 = M4_PRESETS.find((p) => p.id === m4Id) ?? M4_PRESETS[0];
  const maxStartup = Math.max(...STARTUP_ROWS.map((r) => r.inGameSec ?? r.titleSec));

  return (
    <div className="bench">
      <div className="bench-bar">
        <div className="tabs" role="tablist" aria-label="Benchmark categories">
          {(
            [
              ["rtx", "RTX 5070 Ti"],
              ["m4", "Apple M4 Air"],
              ["startup", "Startup Logs"],
              ["bundle", "Bundle Size"],
            ] as [BenchTab, string][]
          ).map(([id, label]) => (
            <button
              key={id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={tab === id}
              data-active={tab === id}
              onClick={() => setTab(id)}
            >
              {label}
            </button>
          ))}
        </div>

        {tab === "rtx" && (
          <div className="whispers">
            {RTX_PRESETS.map((p) => (
              <button
                key={p.id}
                type="button"
                className="whisper"
                data-active={p.id === rtxId}
                onClick={() => setRtxId(p.id)}
              >
                {p.label}
              </button>
            ))}
          </div>
        )}

        {tab === "m4" && (
          <div className="whispers">
            {M4_PRESETS.map((p) => (
              <button
                key={p.id}
                type="button"
                className="whisper"
                data-active={p.id === m4Id}
                onClick={() => setM4Id(p.id)}
              >
                {p.label}
              </button>
            ))}
          </div>
        )}

        {tab === "startup" && (
          <StatusTag tone={MARROW_200_BOOT.hasReceipt ? "ok" : "modeled"}>
            {MARROW_200_BOOT.hasReceipt ? "receipt verified" : "Marrow row modeled until receipt"}
          </StatusTag>
        )}
      </div>

      <div className="bench-body">
        {(tab === "rtx" || tab === "m4") && (() => {
          const preset = tab === "rtx" ? rtx : m4;
          const scaleMax = Math.max(
            ...preset.rows.flatMap((r) => [r.marrow, r.iris ?? 0])
          );
          return (
            <>
              <div className="fps-legend">
                <div className="legend-items">
                  <span className="legend-swatch">
                    <span className="swatch-box is-ink" />
                    <span>Bloodstream (Marrow)</span>
                  </span>
                  <span className="legend-swatch">
                    <span className="swatch-box is-muted" />
                    <span>Iris</span>
                  </span>
                </div>
                <span className="mono tnum">
                  {preset.res} · {preset.rd}
                  {preset.id !== "m4-pan" ? ` · Vanilla ${preset.vanilla.toLocaleString()} FPS` : ""}
                </span>
              </div>

              <div className="fps-rows">
                {preset.rows.map((row) => (
                  <div key={row.pack} className="fps-row">
                    <div className="fps-pack">
                      <span>{row.pack}</span>
                      {row.note && <small style={{ color: "var(--warn)" }}>{row.note}</small>}
                    </div>
                    <div className="fps-bars">
                      <div className="fps-bar-line">
                        <DataBar
                          pct={(row.marrow / scaleMax) * 100}
                          tone={row.caveat ? "warn" : "ink"}
                          height={14}
                        />
                        <span className="fps-num tnum">{row.marrow.toFixed(1)}</span>
                      </div>
                      {typeof row.iris === "number" && (
                        <div className="fps-bar-line">
                          <DataBar pct={(row.iris / scaleMax) * 100} tone="muted" height={10} />
                          <span className="fps-num is-muted tnum">{row.iris.toFixed(1)}</span>
                        </div>
                      )}
                    </div>
                    <div className="fps-ratio">
                      {row.ratio ? (
                        <StatusTag tone={row.caveat ? "warn" : "ink"}>{row.ratio}</StatusTag>
                      ) : (
                        <StatusTag>solo pass</StatusTag>
                      )}
                    </div>
                  </div>
                ))}
              </div>

              {tab === "m4" && (
                <div className="compat-strip">
                  <div className="fps-legend" style={{ marginBottom: 4 }}>
                    <span style={{ color: "var(--fg-2)", fontWeight: 500 }}>
                      Top-30 shader pack compatibility on macOS OpenGL 4.1
                    </span>
                    <div className="legend-items">
                      <span className="legend-swatch"><span className="swatch-box is-hatch" /><span>4 GL 4.1 · 6 errors · 5 SIGSEGV</span></span>
                    </div>
                  </div>
                  <div className="compat-row">
                    <span>Bloodstream</span>
                    <div className="compat-dots" aria-label="30 of 30 packs run">
                      {Array.from({ length: M4_COMPAT.total }).map((_, i) => (
                        <div key={i} className="compat-cell" />
                      ))}
                    </div>
                    <span className="mono tnum">30 / 30</span>
                  </div>
                  <div className="compat-row">
                    <span style={{ color: "var(--fg-2)" }}>Iris</span>
                    <div className="compat-dots" aria-label="15 run, 4 GL 4.1, 6 errors, 5 SIGSEGV">
                      {Array.from({ length: M4_COMPAT.total }).map((_, i) => {
                        const cls =
                          i < 15
                            ? "is-iris-ok"
                            : i < 19
                            ? "is-gl41"
                            : i < 25
                            ? "is-err"
                            : "is-segv";
                        return <div key={i} className={`compat-cell ${cls}`} />;
                      })}
                    </div>
                    <span className="mono tnum" style={{ color: "var(--fg-2)" }}>15 / 30</span>
                  </div>
                </div>
              )}

              <p className="bench-foot">
                {preset.footnote ??
                  "Measured on identical 4-mod stack (Sodium 0.6.13 + ImmediatelyFast + FerriteCore + ModernFix), higher is better. Ryzen 9 9950X3D + RTX 5070 Ti."}
              </p>
            </>
          );
        })()}

        {tab === "startup" && (
          <>
            <div className="fps-legend">
              <div className="legend-items">
                <span className="legend-swatch"><span className="swatch-box is-ink" /><span>Marrow target (hatched = modeled)</span></span>
                <span className="legend-swatch"><span className="swatch-box is-muted" /><span>Title screen (real PrismLauncher logs)</span></span>
              </div>
              <span className="mono tnum">Lower is better · seconds</span>
            </div>

            <div className="fps-rows">
              {STARTUP_ROWS.map((row) => {
                const pct = (row.titleSec / maxStartup) * 100;
                return (
                  <div key={row.id} className="fps-row">
                    <div className="fps-pack">
                      <span style={{ display: "inline-flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                        <span>{row.label}</span>
                        {row.modeled && <StatusTag tone="modeled">modeled</StatusTag>}
                      </span>
                      <small>{row.stack} · {row.jars}</small>
                    </div>
                    <div className="fps-bars">
                      <DataBar
                        pct={pct}
                        tone={row.isMarrow ? (row.modeled ? "modeled" : "ink") : "muted"}
                        height={14}
                        minPx={row.isMarrow ? 4 : 2}
                      />
                      <span style={{ fontSize: 11, color: "var(--fg-3)" }}>{row.detail}</span>
                    </div>
                    <div className="fps-ratio mono tnum" style={{ fontSize: 12 }}>
                      <div style={{ color: row.isMarrow ? "var(--ink-text)" : "var(--fg)" }}>
                        {row.isMarrow ? MARROW_200_BOOT.mountLabel : `${row.titleSec.toFixed(2)} s`}
                      </div>
                      <div style={{ fontSize: 10.5, color: "var(--fg-3)" }}>
                        {row.inGameSec ? `${row.inGameSec.toFixed(2)} s world` : row.inGameLabel}
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>

            <div className="metrics-grid">
              {TOOLCHAIN_METRICS.map((m) => (
                <div key={m.label} className="metric-card">
                  <div className="metric-val tnum">{m.value}</div>
                  <div className="metric-label">{m.label}</div>
                  <div className="metric-note">{m.note}</div>
                </div>
              ))}
            </div>
          </>
        )}

        {tab === "bundle" && (
          <div style={{ display: "grid", gap: 18 }}>
            {MARROW_200_BOOT.receiptCount > 0 && (
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap", fontSize: 12, color: "var(--fg-3)" }}>
                <span>Verified against disk bytes &amp; runtime receipts</span>
                <StatusTag tone="ok">{MARROW_200_BOOT.receiptCount} receipts indexed</StatusTag>
              </div>
            )}
            {BUNDLE_METRICS.map((b) => (
              <div key={b.label} style={{ display: "grid", gap: 8 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline", gap: 12, flexWrap: "wrap" }}>
                  <span style={{ fontWeight: 500 }}>{b.label}</span>
                  <StatusTag tone="ink">{b.ratio}</StatusTag>
                </div>
                <div style={{ display: "grid", gap: 6 }}>
                  <div className="fps-bar-line">
                    <ShareBar pct={b.marrowPct} />
                    <span className="fps-num tnum" style={{ minWidth: 110 }}>{b.marrowValue}</span>
                  </div>
                  {!b.single && (
                    <div className="fps-bar-line">
                      <ShareBar pct={b.legacyPct} muted />
                      <span className="fps-num is-muted tnum" style={{ minWidth: 110 }}>{b.legacyValue}</span>
                    </div>
                  )}
                </div>
                <span style={{ fontSize: 11.5, color: "var(--fg-3)" }}>{b.note}</span>
              </div>
            ))}
            {MARROW_200_BOOT.loaders && (
              <div className="compat-strip" style={{ marginTop: 4 }}>
                <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
                  <span style={{ fontSize: 12.5, fontWeight: 500, color: "var(--fg-2)" }}>
                    Legacy loader runtime sizes on disk (bundle_sizes.json)
                  </span>
                  <StatusTag>Marrow runtime: pending build</StatusTag>
                </div>
                <div className="metrics-grid" style={{ marginTop: 4, paddingTop: 0, boxShadow: "none", gridTemplateColumns: "repeat(3, minmax(0, 1fr))" }}>
                  <div className="metric-card">
                    <div className="metric-val tnum">{(MARROW_200_BOOT.loaders.fabricBytes / 1024 / 1024).toFixed(2)} MiB</div>
                    <div className="metric-label">Fabric 0.19.3 + ASM + Mixin</div>
                    <div className="metric-note">7 runtime libraries (no Fabric API)</div>
                  </div>
                  <div className="metric-card">
                    <div className="metric-val tnum">{(MARROW_200_BOOT.loaders.cleanroomBytes / 1024 / 1024).toFixed(2)} MiB</div>
                    <div className="metric-label">Cleanroom 0.6.11-alpha</div>
                    <div className="metric-note">Core JAR (1.12.2)</div>
                  </div>
                  <div className="metric-card">
                    <div className="metric-val tnum">{(MARROW_200_BOOT.loaders.neoforgeBytes / 1024 / 1024).toFixed(2)} MiB</div>
                    <div className="metric-label">NeoForge 21.1.250</div>
                    <div className="metric-note">45 runtime libs + universal JAR</div>
                  </div>
                </div>
              </div>
            )}
          </div>
        )}
      </div>
    </div>
  );
}