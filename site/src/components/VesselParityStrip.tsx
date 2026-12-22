import type { VesselParityRow } from "../data/benchmarks";

function isFiniteNum(v: number | null): v is number {
  return v !== null && Number.isFinite(v);
}

function fmtFps(v: number | null): string {
  if (!isFiniteNum(v)) return "Pending";
  return Number.isInteger(v) ? `${v}` : v.toFixed(1);
}

function fmtDelta(marrowFps: number | null, neoforgeFps: number | null): { text: string; tone: string } | null {
  if (!isFiniteNum(marrowFps) || !isFiniteNum(neoforgeFps) || neoforgeFps <= 0) return null;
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

  const machineList = rows.map((r) => `${r.machine} (${r.spec})`).join(", ");

  return (
    <div
      id="vessel"
      className="bench-parity bench-parity-line"
      role="region"
      aria-label="Three-machine Vessel FPS parity"
    >
      {!anyMeasured ? (
        <p
          className="bench-parity-text"
          style={{ margin: 0, fontSize: 12, lineHeight: "18px", color: "var(--fg-3)" }}
        >
          3-machine blood_bench FPS (Vanilla · NeoForge + Sodium · Marrow + Vessel): Pending hardware run on {machineList}
        </p>
      ) : (
        <div
          className="bench-parity-measured tnum"
          style={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            gap: "6px 18px",
            flexWrap: "wrap",
            fontSize: 12,
            lineHeight: "18px",
            color: "var(--fg-2)",
          }}
        >
          <span className="bench-parity-meta">blood_bench FPS (Vanilla / NeoForge + Sodium / Marrow + Vessel)</span>
          <div style={{ display: "inline-flex", alignItems: "center", gap: "4px 16px", flexWrap: "wrap" }}>
            {rows.map((row) => {
              const delta = fmtDelta(row.marrowVesselFps, row.neoforgePerfFps);
              return (
                <span key={row.machine} className="bench-parity-entry">
                  <strong style={{ color: "var(--fg)", fontWeight: 500 }}>{row.machine}</strong>{" "}
                  <span style={{ color: "var(--fg-3)" }}>({row.spec})</span>:{" "}
                  <span>
                    {fmtFps(row.vanillaFps)} / {fmtFps(row.neoforgePerfFps)} /{" "}
                    <strong style={{ color: "var(--fg)", fontWeight: 500 }}>{fmtFps(row.marrowVesselFps)}</strong>
                  </span>
                  {delta && (
                    <>
                      {" "}
                      <span className={delta.tone} title="Marrow + Vessel vs NeoForge + Sodium">
                        ({delta.text})
                      </span>
                    </>
                  )}
                </span>
              );
            })}
          </div>
        </div>
      )}
    </div>
  );
}