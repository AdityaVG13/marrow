import type { VesselParityRow } from "../data/benchmarks";

type MeasuredParityRow = {
  machine: VesselParityRow["machine"];
  spec: string;
  vanillaFps: number;
  neoforgePerfFps: number;
  marrowVesselFps: number;
};

function isMeasured(row: VesselParityRow): row is MeasuredParityRow {
  return (
    row.vanillaFps !== null &&
    row.neoforgePerfFps !== null &&
    row.marrowVesselFps !== null &&
    Number.isFinite(row.vanillaFps) &&
    Number.isFinite(row.neoforgePerfFps) &&
    Number.isFinite(row.marrowVesselFps)
  );
}

function fmtParityFps(v: number): string {
  const decimals = Number.isInteger(v) ? 0 : 1;
  return v.toLocaleString("en-US", {
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  });
}

function fmtDelta(marrowFps: number, neoforgeFps: number): { text: string; tone: string } {
  if (neoforgeFps <= 0) return { text: "", tone: "" };
  const rounded = Math.round(((marrowFps - neoforgeFps) / neoforgeFps) * 1000) / 10;
  if (rounded === 0) return { text: "0.0%", tone: "is-muted" };
  const sign = rounded > 0 ? "+" : "-";
  const tone = rounded > 0 ? "is-ok" : rounded >= -5 ? "is-muted" : "is-warn";
  return { text: `${sign}${Math.abs(rounded).toFixed(1)}%`, tone };
}

export function VesselParityStrip({ rows }: { rows: VesselParityRow[] }) {
  const measured = rows.filter(isMeasured);

  if (measured.length === 0) {
    return (
      <p className="bench-parity-pending">
        Same-hardware baseline parity (Vanilla vs NeoForge + Sodium vs Marrow + Vessel) across Adais, Blade, and MacBook
        Air is pending idle capture on blood_bench.
      </p>
    );
  }

  return (
    <div className="bench-parity" role="region" aria-label="Same-hardware baseline parity on blood_bench">
      <div className="bench-parity-head">
        <span className="bench-kicker">Same-hardware parity</span>
        <span className="bench-parity-meta">blood_bench · FPS</span>
      </div>
      <div className="bench-parity-grid">
        {measured.map((row) => {
          const delta = fmtDelta(row.marrowVesselFps, row.neoforgePerfFps);
          return (
            <div key={row.machine} className="bench-parity-item">
              <div className="bench-parity-row">
                <span className="bench-parity-hw">
                  <span className="bench-parity-name">{row.machine}</span>
                  <span className="bench-parity-sep" aria-hidden="true">·</span>
                  <span className="bench-parity-spec">{row.spec}</span>
                </span>
                {delta.text && (
                  <span
                    className={`bench-parity-delta tnum ${delta.tone}`}
                    title="Marrow + Vessel vs NeoForge + Sodium"
                  >
                    {delta.text}
                  </span>
                )}
              </div>
              <dl className="bench-parity-vals tnum">
                <div className="bench-parity-cell">
                  <dt>Vanilla</dt>
                  <dd className="is-muted">{fmtParityFps(row.vanillaFps)}</dd>
                </div>
                <div className="bench-parity-cell">
                  <dt>NeoForge + Sodium</dt>
                  <dd className="is-muted">{fmtParityFps(row.neoforgePerfFps)}</dd>
                </div>
                <div className="bench-parity-cell">
                  <dt>Marrow + Vessel</dt>
                  <dd className="is-strong">{fmtParityFps(row.marrowVesselFps)}</dd>
                </div>
              </dl>
            </div>
          );
        })}
      </div>
    </div>
  );
}
