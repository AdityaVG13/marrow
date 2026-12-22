import { useState } from "react";
import { FPS_GROUPS, NATIVE_ROWS, SIZE_ROWS, STARTUP_ROWS } from "../data/benchmarks";

type BenchTab = "native" | "fps" | "startup";

export function BenchPanel() {
  const [tab, setTab] = useState<BenchTab>("native");
  const orderedFps = [...FPS_GROUPS].sort((a, b) => (a.id === "m4-1080" ? -1 : b.id === "m4-1080" ? 1 : 0));
  const [fpsId, setFpsId] = useState("m4-1080");

  const activeFps = orderedFps.find((g) => g.id === fpsId) ?? orderedFps[0];

  return (
    <div className="numbers">
      <div className="numbers-head">
        <div className="tabs" role="tablist" aria-label="Benchmark category">
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={tab === "native"}
            data-active={tab === "native"}
            onClick={() => setTab("native")}
          >
            Native
          </button>
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={tab === "fps"}
            data-active={tab === "fps"}
            onClick={() => setTab("fps")}
          >
            Frame rate
          </button>
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={tab === "startup"}
            data-active={tab === "startup"}
            onClick={() => setTab("startup")}
          >
            Startup &amp; Size
          </button>
        </div>

        {tab === "fps" && (
          <div className="whispers" role="group" aria-label="Hardware and resolution">
            {orderedFps.map((g) => (
              <button
                key={g.id}
                type="button"
                className="whisper"
                aria-pressed={fpsId === g.id}
                data-active={fpsId === g.id}
                onClick={() => setFpsId(g.id)}
              >
                {g.label}
              </button>
            ))}
          </div>
        )}
      </div>

      {tab === "native" && (
        <>
          <div className="num-table-wrap">
            <table className="num-table">
              <thead>
                <tr>
                  <th>Measurement</th>
                  <th className="is-num">Marrow</th>
                  <th className="is-num">Java baseline</th>
                  <th>Detail</th>
                </tr>
              </thead>
              <tbody>
                {NATIVE_ROWS.map((row) => (
                  <tr key={row.metric}>
                    <td className="is-primary">{row.metric}</td>
                    <td className="is-num is-strong tnum">{row.marrow}</td>
                    <td className="is-num is-muted tnum">{row.baseline}</td>
                    <td className="is-muted">{row.note}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="num-note">
            Measured with marrow.exe (1,340,416 B, Windows x64; core runtime dll + bridge + agent = 1,017,787 B). Warm pack load maps a 36,864 B .clot file (50.8 µs mmap + 0.4 µs header; +21.3 µs full BLAKE3). The 10,000-node tick uses the exact same 7,500-edge topology, 200 warmup + 1,000 measured ticks, and verified bit-exact checksum (62670352) against OpenJDK 25 HashMap&lt;Long, BlockEntity&gt; (181.44 µs/tick, 180.0 KB/tick, 6.15x faster) and cached direct-reference OOP Java (80.03 µs/tick, 0.8 B/tick, 2.71x faster).
          </p>
        </>
      )}

      {tab === "fps" && (
        <>
          <div className="num-sublabel">{activeFps.detail}</div>
          <div className="num-table-wrap">
            <table className="num-table">
              <thead>
                <tr>
                  <th>Shader pack</th>
                  <th className="is-num">Bloodstream (FPS)</th>
                  <th className="is-num">Iris (FPS)</th>
                  <th className="is-num">Ratio</th>
                </tr>
              </thead>
              <tbody>
                {activeFps.rows.map((row) => (
                  <tr key={row.pack}>
                    <td className="is-primary">{row.pack}</td>
                    <td className={`is-num tnum ${row.caveat ? "is-warn" : "is-strong"}`}>{row.marrow}</td>
                    <td className="is-num is-muted tnum">{row.iris}</td>
                    <td className={`is-num tnum ${row.caveat ? "is-warn" : "is-accent"}`}>{row.ratio}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <p className="num-note">{activeFps.footnote}</p>
        </>
      )}

      {tab === "startup" && (
        <>
          <div className="num-split">
            <div>
              <div className="num-sublabel">Existing loader startup logs</div>
              <div className="num-table-wrap">
                <table className="num-table">
                  <thead>
                    <tr>
                      <th>Modpack</th>
                      <th className="is-num">Mods on disk</th>
                      <th className="is-num">Time</th>
                      <th>Milestone</th>
                    </tr>
                  </thead>
                  <tbody>
                    {STARTUP_ROWS.map((row) => (
                      <tr key={row.pack}>
                        <td className="is-primary">{row.pack}</td>
                        <td className="is-num is-muted tnum">{row.jars}</td>
                        <td className="is-num is-strong tnum">{row.time}</td>
                        <td className="is-muted">{row.note}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div>
              <div className="num-sublabel">Loader size on disk</div>
              <div className="num-table-wrap">
                <table className="num-table">
                  <thead>
                    <tr>
                      <th>Package</th>
                      <th className="is-num">Size</th>
                      <th>Detail</th>
                    </tr>
                  </thead>
                  <tbody>
                    {SIZE_ROWS.map((row) => (
                      <tr key={row.item}>
                        <td className="is-primary">{row.item}</td>
                        <td className={`is-num tnum ${row.item.startsWith("marrow") ? "is-accent" : "is-muted"}`}>
                          {row.size}
                        </td>
                        <td className="is-muted">{row.note}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>
          </div>
          <p className="num-note">
            Synced from local PrismLauncher logs (prism_startup.json) and exact disk byte counts (bundle_sizes.json,
            1 KiB = 1,024 B), marrow-agent.jar is the thin Java bridge that loads the native Marrow runtime.
          </p>
        </>
      )}
    </div>
  );
}
