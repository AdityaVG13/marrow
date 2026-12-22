import { useEffect, useState } from "react";
import { LEGACY_HOPS, MARROW_BEAM, type HopNode } from "../data/siteData";
import { IconPause, IconPlay, IconReplay } from "./Icons";
import { StatusTag } from "./Primitives";

export function BeamDiagram() {
  const [playing, setPlaying] = useState(true);
  const [phase, setPhase] = useState(0); // 0..1 loop
  const [selected, setSelected] = useState<{ side: "legacy" | "marrow"; node: HopNode }>({
    side: "marrow",
    node: MARROW_BEAM[0],
  });

  useEffect(() => {
    if (!playing) return;
    if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    let raf = 0;
    let last = performance.now();
    const tick = (now: number) => {
      const dt = (now - last) / 1000;
      last = now;
      setPhase((p) => (p + dt * 0.24) % 1);
      raf = requestAnimationFrame(tick);
    };
    raf = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(raf);
  }, [playing]);

  // Legacy parcel stalls & hops across 9 stations over the full 0..1 cycle
  const legacyIdx = Math.min(LEGACY_HOPS.length - 1, Math.floor(phase * LEGACY_HOPS.length));
  const legacyPct = ((legacyIdx + 0.5) / LEGACY_HOPS.length) * 100;

  // Marrow beam fires cleanly in the first 28% of the cycle and settles ready
  const marrowT = Math.min(1, phase / 0.28);
  const marrowIdx = Math.min(MARROW_BEAM.length - 1, Math.floor(marrowT * MARROW_BEAM.length));
  const marrowPct = 6 + marrowT * 88;

  return (
    <div className="bench">
      <div className="bench-bar">
        <span className="mono" style={{ fontSize: 11.5, color: "var(--fg-2)" }}>
          Click any box to inspect what happens to a frame
        </span>
        <div className="whispers">
          <button type="button" className="whisper" onClick={() => setPlaying((p) => !p)}>
            {playing ? <IconPause size={10} /> : <IconPlay size={10} />}
            <span>{playing ? "Pause" : "Play"}</span>
          </button>
          <button
            type="button"
            className="whisper"
            onClick={() => {
              setPhase(0);
              setPlaying(true);
            }}
          >
            <IconReplay size={11} />
            <span>Replay</span>
          </button>
        </div>
      </div>

      <div className="beam-body">
        {/* Legacy 9-hop chain */}
        <div>
          <div className="beam-row-head">
            <span style={{ color: "var(--fg-2)", fontWeight: 500 }}>Legacy mod loader</span>
            <StatusTag>9 hops · allocates &amp; reparses</StatusTag>
          </div>
          <div className="beam-nodes is-legacy">
            <div className="beam-wire is-legacy" aria-hidden="true" />
            <div className="beam-pulse is-legacy" style={{ left: `${legacyPct}%` }} aria-hidden="true" />
            {LEGACY_HOPS.map((hop, i) => (
              <button
                key={hop.id}
                type="button"
                className="hop-card"
                data-active={selected.side === "legacy" && selected.node.id === hop.id}
                data-hit={playing && i === legacyIdx}
                onClick={() => setSelected({ side: "legacy", node: hop })}
              >
                <span className="hop-name">{hop.short}</span>
                <span className="hop-cost tnum">{hop.cost}</span>
              </button>
            ))}
          </div>
        </div>

        {/* Marrow 1-beam */}
        <div>
          <div className="beam-row-head">
            <span style={{ color: "var(--fg)", fontWeight: 500 }}>Marrow</span>
            <StatusTag tone="ink">1 straight beam · 0 copies</StatusTag>
          </div>
          <div className="beam-nodes is-marrow">
            <div className="beam-wire is-marrow" aria-hidden="true" />
            <div className="beam-pulse is-marrow" style={{ left: `${marrowPct}%` }} aria-hidden="true" />
            {MARROW_BEAM.map((hop, i) => (
              <button
                key={hop.id}
                type="button"
                className="hop-card is-marrow"
                data-active={selected.side === "marrow" && selected.node.id === hop.id}
                data-hit={playing && marrowT < 1 && i === marrowIdx}
                onClick={() => setSelected({ side: "marrow", node: hop })}
              >
                <span className="hop-name">{hop.label}</span>
                <span className="hop-cost tnum">{hop.cost}</span>
              </button>
            ))}
          </div>
        </div>

        {/* Inspector detail */}
        <div className="beam-detail" aria-live="polite">
          <div>
            <div style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
              <strong style={{ fontWeight: 500, fontSize: 13.5 }}>{selected.node.label}</strong>
              <StatusTag tone={selected.side === "marrow" ? "ink" : "neutral"}>
                {selected.side === "marrow" ? "Marrow" : "Eliminated"}
              </StatusTag>
            </div>
            <p>{selected.node.why}</p>
          </div>
          <span className="mono tnum" style={{ fontSize: 12, color: "var(--fg-2)" }}>
            {selected.node.cost}
          </span>
        </div>
      </div>
    </div>
  );
}