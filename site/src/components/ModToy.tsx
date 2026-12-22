import { useEffect, useRef, useState } from "react";
import { MOD_PRESETS } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { IconSpark } from "./Icons";
import { CopyButton, Keycap, StatusTag } from "./Primitives";

type ViewTab = "code" | "manifest" | "test" | "dispatch";

function SiphonCanvas() {
  const ref = useRef<HTMLCanvasElement | null>(null);
  useEffect(() => {
    const canvas = ref.current;
    if (!canvas) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;
    const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    let raf = 0;

    const cols = 100;
    const rows = 50; // 5,000 crisp dots representing 2 nodes each = 10,000 nodes
    const draw = (now: number) => {
      const rect = canvas.getBoundingClientRect();
      const dpr = Math.min(window.devicePixelRatio || 1, 2);
      const w = Math.max(1, Math.floor(rect.width * dpr));
      const h = Math.max(1, Math.floor(rect.height * dpr));
      if (canvas.width !== w || canvas.height !== h) {
        canvas.width = w;
        canvas.height = h;
      }
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.fillStyle = "#161618";
      ctx.fillRect(0, 0, rect.width, rect.height);

      const ink = getComputedStyle(document.documentElement).getPropertyValue("--ink").trim() || "#dc1f3a";
      const t = reduced ? 1.4 : now * 0.0024;
      const sx = rect.width / (cols + 2);
      const sy = rect.height / (rows + 2);
      const sz = Math.max(1.2, Math.min(sx, sy) * 0.56);

      for (let r = 0; r < rows; r++) {
        for (let c = 0; c < cols; c++) {
          const wave = Math.sin(c * 0.22 - t * 2.2) * 0.5 + Math.cos(r * 0.28 + t * 1.3) * 0.5;
          const active = wave > 0.35;
          if (active) {
            ctx.fillStyle = ink;
            ctx.globalAlpha = 0.45 + (wave - 0.35) * 0.85;
          } else {
            ctx.fillStyle = "#f2f2ef";
            ctx.globalAlpha = 0.12 + (wave + 1) * 0.06;
          }
          ctx.fillRect((c + 1) * sx, (r + 1) * sy, sz, sz);
        }
      }
      ctx.globalAlpha = 1;
      if (!reduced) raf = requestAnimationFrame(draw);
    };
    raf = requestAnimationFrame(draw);
    return () => cancelAnimationFrame(raf);
  }, []);

  return <canvas ref={ref} className="toy-siphon-canvas" aria-label="Animated 10,000-node Siphon factory lattice" />;
}

export function ModToy() {
  const [presetId, setPresetId] = useState(MOD_PRESETS[0].id);
  const [tab, setTab] = useState<ViewTab>("code");
  const [rebuilding, setRebuilding] = useState(false);
  const [ticks, setTicks] = useState(14820);
  const [zoomed, setZoomed] = useState(false);
  const [time01, setTime01] = useState(0.78);
  const [strikes, setStrikes] = useState(0);
  const [healed, setHealed] = useState(false);
  const rebuildTimer = useRef<number | null>(null);

  // World ticks keep running (20 TPS) even during hot reload or traps!
  useEffect(() => {
    const id = window.setInterval(() => {
      setTicks((t) => t + 1);
    }, 50);
    return () => window.clearInterval(id);
  }, []);

  const triggerRebuild = (nextId: string) => {
    setPresetId(nextId);
    setTab("code");
    setHealed(false);
    setRebuilding(true);
    if (rebuildTimer.current) window.clearTimeout(rebuildTimer.current);
    rebuildTimer.current = window.setTimeout(() => setRebuilding(false), 315);
    if (nextId === "crash") {
      setStrikes(3);
    } else {
      setStrikes(0);
    }
  };

  const healCrash = () => {
    setRebuilding(true);
    if (rebuildTimer.current) window.clearTimeout(rebuildTimer.current);
    rebuildTimer.current = window.setTimeout(() => {
      setRebuilding(false);
      setStrikes(0);
      setHealed(true);
    }, 315);
  };

  const preset = MOD_PRESETS.find((p) => p.id === presetId) ?? MOD_PRESETS[0];
  const rawText =
    tab === "code"
      ? preset.isTrap && healed
        ? preset.code.replace("let bad_index: u64 = 99u64", "let safe_index: u64 = 2u64").replace("slots[bad_index]", "slots[safe_index]")
        : preset.code
      : tab === "manifest"
      ? preset.manifest
      : tab === "test"
      ? preset.test
      : preset.dispatch;

  const dusk = 1 - Math.min(1, Math.abs(time01 - 0.78) * 10);

  return (
    <div className="bench">
      {/* Preset bar */}
      <div className="toy-bar">
        <div className="tabs" role="tablist" aria-label="Sample mods">
          {MOD_PRESETS.map((p) => (
            <button
              key={p.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={presetId === p.id}
              data-active={presetId === p.id}
              onClick={() => triggerRebuild(p.id)}
            >
              <span>{p.label}</span>
              {p.isTrap && <StatusTag tone="danger">trap</StatusTag>}
            </button>
          ))}
        </div>
        <span className="mono" style={{ fontSize: 11, color: "var(--fg-3)" }}>
          {preset.lines} lines · {preset.caps.map((c) => `.${c}`).join(" ")}
        </span>
      </div>

      <div className="toy-split">
        {/* Left: code + progressive disclosure tabs */}
        <div className="toy-left">
          <div className="code-bar">
            <div className="whispers" role="tablist" aria-label="File view">
              {(
                [
                  ["code", "Mod"],
                  ["manifest", "marrow.blood"],
                  ["test", "SimHost test"],
                  ["dispatch", "Generated dispatch"],
                ] as [ViewTab, string][]
              ).map(([id, label]) => (
                <button
                  key={id}
                  type="button"
                  role="tab"
                  className="whisper"
                  aria-selected={tab === id}
                  data-active={tab === id}
                  onClick={() => setTab(id)}
                >
                  {label}
                </button>
              ))}
            </div>
            <CopyButton text={rawText} />
          </div>
          <div className="toy-code-body">
            <pre className="code-pre">
              <code dangerouslySetInnerHTML={{ __html: highlightCode(rawText, "blood") }} />
            </pre>
          </div>
        </div>

        {/* Right: live interactive mini preview */}
        <div className="toy-right">
          <div className="toy-viewport">
            {preset.id === "siphon" ? (
              <SiphonCanvas />
            ) : (
              <img
                className="toy-bg-img"
                src={
                  preset.id === "optic"
                    ? "/media/rtx-day-makeup.webp"
                    : preset.id === "sunrise"
                    ? "/media/rtx-sunset-solas.webp"
                    : "/media/rtx-sunset-comp.webp"
                }
                alt="Live mod preview backdrop"
                style={{
                  transform: preset.id === "optic" && zoomed ? "scale(2.4)" : "scale(1)",
                  filter:
                    preset.id === "sunrise"
                      ? `sepia(${(dusk * 0.45).toFixed(2)}) brightness(${(0.88 + dusk * 0.24).toFixed(2)}) saturate(${(0.95 + dusk * 0.35).toFixed(2)})`
                      : undefined,
                }}
              />
            )}

            {preset.id === "hello" && (
              <div className="toy-hud-card">
                <div className="toy-hud-head">
                  <span>Marrow</span>
                  <StatusTag tone="ink">1 draw call</StatusTag>
                </div>
                <div className="toy-hud-val tnum">910 FPS · 142, 71, -88</div>
              </div>
            )}

            {preset.id === "optic" && (
              <>
                {zoomed && (
                  <div className="toy-reticle">
                    <div className="toy-reticle-ring" />
                  </div>
                )}
                <div className="toy-ctrl-bar">
                  <button
                    type="button"
                    className="btn btn-sm kbd-btn"
                    onPointerDown={() => setZoomed(true)}
                    onPointerUp={() => setZoomed(false)}
                    onPointerLeave={() => setZoomed(false)}
                    onClick={() => setZoomed((z) => !z)}
                  >
                    <Keycap pressed={zoomed}>C</Keycap>
                    <span>{zoomed ? "4.0× zoom" : "Hold or click to zoom"}</span>
                  </button>
                  <span className="mono tnum" style={{ color: "var(--fg-2)" }}>
                    fov_scale {zoomed ? "0.25" : "1.00"}
                  </span>
                </div>
              </>
            )}

            {preset.id === "sunrise" && (
              <div className="toy-ctrl-bar">
                <span className="mono tnum" style={{ color: "var(--fg-2)", whiteSpace: "nowrap" }}>
                  time {time01.toFixed(2)}
                </span>
                <input
                  type="range"
                  className="slider-input"
                  min={0.5}
                  max={0.95}
                  step={0.01}
                  value={time01}
                  aria-label="Time of day"
                  onChange={(e) => setTime01(parseFloat(e.target.value))}
                />
                <span className="mono tnum" style={{ color: "var(--ink-text)", whiteSpace: "nowrap" }}>
                  warmth {(1 + dusk * 0.45).toFixed(2)}
                </span>
              </div>
            )}

            {preset.id === "siphon" && (
              <div className="toy-ctrl-bar">
                <span className="mono tnum">10,000 SoA nodes</span>
                <span className="mono tnum" style={{ color: "var(--ink-text)" }}>
                  sync packet: 24 B · tick {ticks.toLocaleString()}
                </span>
              </div>
            )}

            {preset.id === "crash" && strikes > 0 && !healed && (
              <div className="toy-trap-banner" role="alert">
                <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
                  <StatusTag tone="danger">quarantined · 3/3 in 60 frames</StatusTag>
                  <StatusTag tone="ok">world alive</StatusTag>
                </div>
                <div className="toy-trap-msg">
                  trap: bounds_check at oops/lib.blood:7
                  <br />
                  index 99 out of bounds for [u32; 4]
                  <br />
                  World kept running · 0 JVM crashes
                </div>
                <div>
                  <button type="button" className="btn btn-sm btn-primary" onClick={healCrash}>
                    <IconSpark size={11} />
                    <span>Heal (315 ms)</span>
                  </button>
                </div>
              </div>
            )}

            {preset.id === "crash" && healed && (
              <div className="toy-hud-card">
                <div className="toy-hud-head">
                  <span>oops</span>
                  <StatusTag tone="ok">revived · 315 ms</StatusTag>
                </div>
                <div className="toy-hud-val tnum">slots[2] = 30 · 0 traps</div>
              </div>
            )}

            {rebuilding && (
              <div className="toy-rebuild-flash">
                <StatusTag tone="ink">rebuilding --dev · 315 ms</StatusTag>
              </div>
            )}
          </div>

          <div className="toy-status tnum">
            <span>World ticks: {ticks.toLocaleString()}</span>
            <span>Lost state: 0</span>
          </div>
        </div>
      </div>

      <div className="toy-foot">
        <span>{preset.tagline}</span>
        <span className="mono" style={{ fontSize: 11 }}>
          Measured incremental build: 315 ms (blood 0.0.12 Windows .dll)
        </span>
      </div>
    </div>
  );
}