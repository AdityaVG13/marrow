import type { VesselParityRow } from "../data/benchmarks";

function isFiniteNum(v: number | null): v is number {
  return v !== null && Number.isFinite(v);
}

function fmtParityFps(v: number | null): string {
  if (!isFiniteNum(v)) return "Pending";
  const decimals = Number.isInteger(v) ? 0 : 1;
  return v.toLocaleString("en-US", {
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  });
}

function fmtDelta(marrowFps: number | null, neoforgeFps: number | null): { text: string; tone: string } {
  if (!isFiniteNum(marrowFps) || !isFiniteNum(neoforgeFps) || neoforgeFps <= 0) {
    return { text: "Pending", tone: "is-pending" };
  }
  const rounded = Math.round(((marrowFps - neoforgeFps) / neoforgeFps) * 1000) / 10;
  if (rounded === 0) return { text: "0.0%", tone: "is-muted" };
  const sign = rounded > 0 ? "+" : "-";
  const tone = rounded > 0 ? "is-ok" : rounded >= -5 ? "is-muted" : "is-warn";
  return { text: `${sign}${Math.abs(rounded).toFixed(1)}%`, tone };
}

export function VesselParityStrip({ rows }: { rows: VesselParityRow[] }) {
  const anyMeasured = rows.some(
    (r) => isFiniteNum(r.vanillaFps) || isFiniteNum(r.neoforgePerfFps) || isFiniteNum(r.marrowVesselFps)
  );

  return (
    <div className="bench-parity" role="region" aria-label="Same-hardware Vessel parity across three machines">
      <div className="bench-parity-head">
        <span className="bench-kicker">Same-hardware parity</span>
        <span className="bench-parity-meta">{anyMeasured ? "blood_bench · FPS" : "blood_bench · Pending"}</span>
      </div>
      <div className="bench-parity-grid">
        {rows.map((row) => {
          const delta = fmtDelta(row.marrowVesselFps, row.neoforgePerfFps);
          return (
            <div key={row.machine} className="bench-parity-item">
              <div className="bench-parity-row">
                <span className="bench-parity-hw">
                  <span className="bench-parity-name">{row.machine}</span>
                  <span className="bench-parity-sep" aria-hidden="true">·</span>
                  <span className="bench-parity-spec">{row.spec}</span>
                </span>
                <span
                  className={`bench-parity-delta tnum ${delta.tone}`}
                  title="Marrow + Vessel vs NeoForge + Sodium"
                >
                  {delta.text}
                </span>
              </div>
              <dl className="bench-parity-vals tnum">
                <div className="bench-parity-cell">
                  <dt>Vanilla</dt>
                  <dd className={isFiniteNum(row.vanillaFps) ? "is-muted" : "is-pending"}>
                    {fmtParityFps(row.vanillaFps)}
                  </dd>
                </div>
                <div className="bench-parity-cell">
                  <dt>NeoForge + Sodium</dt>
                  <dd className={isFiniteNum(row.neoforgePerfFps) ? "is-muted" : "is-pending"}>
                    {fmtParityFps(row.neoforgePerfFps)}
                  </dd>
                </div>
                <div className="bench-parity-cell">
                  <dt>Marrow + Vessel</dt>
                  <dd className={isFiniteNum(row.marrowVesselFps) ? "is-strong" : "is-pending"}>
                    {fmtParityFps(row.marrowVesselFps)}
                  </dd>
                </div>
              </dl>
            </div>
          );
        })}
      </div>
    </div>
  );
}