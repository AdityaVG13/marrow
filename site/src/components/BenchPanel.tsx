import { useState } from "react";
import { FPS_GROUPS, TICK_BARS, VESSEL_PARITY_ROWS } from "../data/benchmarks";
import { VesselParityStrip } from "./VesselParityStrip";

function fmtFps(v: number): string {
  return v.toLocaleString("en-US", { minimumFractionDigits: 1, maximumFractionDigits: 1 });
}

function fmtRatio(v: number): string {
  return `${v.toFixed(2)}×`;
}

export function BenchPanel() {
  const [groupId, setGroupId] = useState(FPS_GROUPS[0].id);
  const [selectedPack, setSelectedPack] = useState("Complementary Reimagined");

  const group = FPS_GROUPS.find((g) => g.id === groupId) ?? FPS_GROUPS[0];
  const activeRow = group.rows.find((r) => r.pack === selectedPack) ?? group.rows[0];
  const maxFps = Math.max(...group.rows.flatMap((r) => [r.marrow, r.iris]));
  const maxTickUs = Math.max(...TICK_BARS.map((b) => b.us));
  const maxRows = Math.max(...FPS_GROUPS.map((g) => g.rows.length));
  const padCount = Math.max(0, maxRows - group.rows.length);

  const onSelectGroup = (id: string) => {
    setGroupId(id);
    const next = FPS_GROUPS.find((g) => g.id === id);
    if (next && !next.rows.some((r) => r.pack === selectedPack)) {
      setSelectedPack(next.rows[0].pack);
    }
  };

  return (
    <div className="bench-layout">
      <article className="bench-card bench-hero">
        <div className="bench-card-top">
          <span className="bench-kicker">Frame rate · Prior Bloodstream 1.21.1 baseline</span>
          <div className="whispers bench-hw-tabs" role="group" aria-label="Hardware">
            {FPS_GROUPS.map((g) => (
              <button
                key={g.id}
                type="button"
                className="whisper"
                aria-pressed={group.id === g.id}
                data-active={group.id === g.id}
                onClick={() => onSelectGroup(g.id)}
              >
                {g.shortLabel}
              </button>
            ))}
          </div>
        </div>

        <div className="bench-hero-body">
          <div className="bench-hero-lead">
            <div className="bench-hero-stack">
              <div className={`bench-big tnum ${activeRow.caveat ? "is-warn" : ""}`}>
                <span>{fmtRatio(activeRow.ratio)}</span>
                <span className="bench-big-unit">{activeRow.caveat ? "vs Iris" : "faster"}</span>
              </div>

              <div className="bench-hero-pack">
                <strong className="bench-pack-title">{activeRow.pack}</strong>
                <p className="bench-fps-line tnum">
                  <span className="is-strong">{fmtFps(activeRow.marrow)} FPS</span>
                  <span className="bench-fps-sep">vs</span>
                  <span className="is-muted">{fmtFps(activeRow.iris)} FPS</span>
                  <span className="bench-fps-sep">on Iris</span>
                </p>
                <p className={`bench-pack-note ${activeRow.note ? "" : "is-empty"}`} aria-hidden={!activeRow.note || undefined}>
                  {activeRow.note ?? "\u00A0"}
                </p>
              </div>
            </div>

            <div style={{ display: "grid", minWidth: 0 }}>
              {FPS_GROUPS.map((g) => {
                const isActive = g.id === group.id;
                return (
                  <p
                    key={g.id}
                    className="bench-card-foot"
                    aria-hidden={!isActive || undefined}
                    style={{
                      gridArea: "1 / 1",
                      minWidth: 0,
                      alignSelf: "end",
                      visibility: isActive ? "visible" : "hidden",
                      pointerEvents: isActive ? undefined : "none",
                      userSelect: isActive ? undefined : "none",
                    }}
                  >
                    {g.meta}
                    <br />
                    {g.sourceNote}
                  </p>
                );
              })}
            </div>
          </div>

          <div className="bench-bars-col">
            <div className="bench-legend" aria-hidden="true">
              <span className="bench-legend-item">
                <i className="bench-dot is-accent" />
                Bloodstream
              </span>
              <span className="bench-legend-item">
                <i className="bench-dot" />
                Iris
              </span>
            </div>

            <div className="bench-bar-list" role="listbox" aria-label="Shader packs (Bloodstream vs Iris)">
              {group.rows.map((row) => {
                const isSelected = row.pack === activeRow.pack;
                const marrowPct = Math.max(3, (row.marrow / maxFps) * 100);
                const irisPct = Math.max(3, (row.iris / maxFps) * 100);
                return (
                  <button
                    key={row.pack}
                    type="button"
                    role="option"
                    aria-selected={isSelected}
                    className={`bench-bar-row ${isSelected ? "is-selected" : ""} ${row.caveat ? "is-caveat" : ""}`}
                    onClick={() => setSelectedPack(row.pack)}
                  >
                    <div className="bench-bar-head">
                      <span className="bench-bar-name">
                        {row.pack}
                        {row.caveat && <span className="bench-bar-sub">2560×1664</span>}
                      </span>
                      <span className="bench-bar-vals tnum">
                        <span className={`bench-col-num ${row.caveat ? "is-warn" : "is-strong"}`}>
                          {fmtFps(row.marrow)}
                        </span>
                        <span className="bench-col-slash">/</span>
                        <span className="bench-col-num is-muted">{fmtFps(row.iris)}</span>
                        <span className={`bench-col-ratio ${row.caveat ? "is-warn" : "is-accent"}`}>
                          {fmtRatio(row.ratio)}
                        </span>
                      </span>
                    </div>
                    <div className="bench-tracks" aria-hidden="true">
                      <div className="bench-rail">
                        <div
                          className={`bench-fill ${row.caveat ? "is-warn" : "is-accent"}`}
                          style={{ width: `${marrowPct.toFixed(1)}%` }}
                        />
                      </div>
                      <div className="bench-rail">
                        <div className="bench-fill is-base" style={{ width: `${irisPct.toFixed(1)}%` }} />
                      </div>
                    </div>
                  </button>
                );
              })}
              {Array.from({ length: padCount }, (_, i) => (
                <div key={`pad-${i}`} className="bench-bar-row bench-bar-spacer" aria-hidden="true">
                  <div className="bench-bar-head"><span>\u00A0</span></div>
                  <div className="bench-tracks"><div className="bench-rail" /><div className="bench-rail" /></div>
                </div>
              ))}
            </div>
          </div>
        </div>
      </article>

      <div className="bench-grid">
        <article className="bench-card">
          <span className="bench-kicker">10,000-machine tick</span>
          <div className="bench-stat tnum">
            <span>6.15×</span>
            <span className="bench-stat-unit">faster</span>
          </div>
          <p className="bench-card-desc">
            Same 7,500-edge graph, bit-exact results. Zero heap allocations and zero GC pauses.
          </p>

          <div className="bench-viz bench-mini-bars">
            {TICK_BARS.map((bar) => (
              <div key={bar.label} className="bench-mini-row">
                <div className="bench-mini-head">
                  <span className="bench-mini-label">
                    <span className={bar.accent ? "is-strong" : "is-muted"}>{bar.label}</span>
                    <span className="bench-mini-meta">{bar.detail}</span>
                  </span>
                  <span className={`tnum ${bar.accent ? "is-strong" : "is-muted"}`}>{bar.us.toFixed(1)} µs</span>
                </div>
                <div className="bench-rail" aria-hidden="true">
                  <div
                    className={`bench-fill ${bar.accent ? "is-accent" : "is-base"}`}
                    style={{ width: `${Math.max(4, (bar.us / maxTickUs) * 100).toFixed(1)}%` }}
                  />
                </div>
              </div>
            ))}
          </div>

          <p className="bench-card-foot">OpenJDK 25 · Lower is better · Measured on Marrow</p>
        </article>

        <article className="bench-card">
          <span className="bench-kicker">macOS shader support</span>
          <div className="bench-stat bench-stat-tight tnum">
            <span>30</span>
            <span className="bench-stat-unit">/ 30</span>
          </div>
          <p className="bench-card-desc">
            All 30 top shader packs ran on Bloodstream (Apple Silicon OpenGL 4.1), vs 15 of 30 on Iris.
          </p>

          <div className="bench-viz bench-slots" aria-label="30 of 30 packs run on Bloodstream versus 15 of 30 on Iris">
            <div className="bench-slot-group">
              <div className="bench-mini-head">
                <span className="is-strong">Bloodstream</span>
                <span className="tnum is-strong">30 / 30</span>
              </div>
              <div className="bench-pips" aria-hidden="true">
                {Array.from({ length: 30 }, (_, i) => (
                  <span key={i} className="bench-pip is-accent" />
                ))}
              </div>
            </div>
            <div className="bench-slot-group">
              <div className="bench-mini-head">
                <span className="is-muted">Iris</span>
                <span className="tnum is-muted">15 / 30</span>
              </div>
              <div className="bench-pips" aria-hidden="true">
                {Array.from({ length: 30 }, (_, i) => (
                  <span key={i} className={`bench-pip ${i < 15 ? "is-base" : ""}`} />
                ))}
              </div>
            </div>
          </div>

          <p className="bench-card-foot">Apple M4 MacBook Air · Prior Bloodstream 1.21.1 baseline</p>
        </article>

        <article className="bench-card">
          <span className="bench-kicker">Live reload on save</span>
          <div className="bench-stat bench-stat-tight tnum">
            <span>292</span>
            <span className="bench-stat-unit">ms</span>
          </div>
          <p className="bench-card-desc">
            Built straight into Marrow. Fabric and NeoForge rely on IDE hotswapping and manual reloads.
          </p>

          <dl className="bench-viz bench-kv">
            <div className="bench-kv-row">
              <dt>
                <span className="is-strong">Marrow</span>
                <span className="bench-mini-meta">marrow dev</span>
              </dt>
              <dd className="is-ok tnum">Native · 292 ms</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>Fabric</span>
                <span className="bench-mini-meta">IDE hotswap</span>
              </dt>
              <dd className="is-muted">Not built in</dd>
            </div>
            <div className="bench-kv-row">
              <dt>
                <span>NeoForge</span>
                <span className="bench-mini-meta">IDE hotswap</span>
              </dt>
              <dd className="is-muted">Not built in</dd>
            </div>
          </dl>

          <p className="bench-card-foot">Windows x64 · No debugger or restart · Measured on Marrow</p>
        </article>
      </div>

      <VesselParityStrip rows={VESSEL_PARITY_ROWS} />

      <p className="bench-footnote">
        Frame rate numbers are from the prior Bloodstream 1.21.1 baseline (same NeoForge 1.21.1 + Sodium,
        ImmediatelyFast, FerriteCore, and ModernFix stack; blood_bench, rd=12), not standalone Marrow without Sodium.
        The 30-pack macOS test is from that same prior Bloodstream 1.21.1 stack. Standalone Marrow + native
        performance-mod A/B parity benchmarks are next. Startup and reload comparisons stay hidden until measured
        side by side on the same modpack.
      </p>
    </div>
  );
}