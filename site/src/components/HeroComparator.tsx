import { useCallback, useEffect, useRef, useState } from "react";
import { MARROW_200_BOOT } from "../data/benchmarks";
import { BOOT_RACE_LANES, LOOK_BY_ID, SUNSET_LOOKS } from "../data/siteData";
import { knobsToCssFilter, useStore, type SweepMode } from "../lib/store";
import { IconGrab, IconPlay, IconReplay } from "./Icons";
import { StatusTag } from "./Primitives";

const SWEEPS: { id: SweepMode; label: string }[] = [
  { id: "wipe", label: "Wipe" },
  { id: "diagonal", label: "Diagonal" },
  { id: "iris", label: "Iris" },
  { id: "curtain", label: "Curtain" },
];

function getPhaseText(phases: { at: number; text: string }[], progress: number): string {
  let out = phases[0]?.text ?? "";
  for (const p of phases) {
    if (progress >= p.at) out = p.text;
  }
  return out;
}

export function HeroComparator() {
  const {
    leftLook,
    rightLook,
    setLeftLook,
    setRightLook,
    sweepMode,
    sweepNonce,
    triggerSweep,
    knobs,
    stageMode,
    setStageMode,
  } = useStore();

  const [split, setSplit] = useState(52);
  const [dragging, setDragging] = useState(false);
  const [activeSweep, setActiveSweep] = useState<{ nonce: number; mode: SweepMode; prevSrc: string } | null>(null);
  const prevRightRef = useRef(rightLook);
  const stageRef = useRef<HTMLDivElement | null>(null);

  // Trigger real clip-path sweep transition when sweepNonce advances
  useEffect(() => {
    if (sweepNonce === 0) return;
    const prev = LOOK_BY_ID[prevRightRef.current] ?? SUNSET_LOOKS[0];
    prevRightRef.current = rightLook;
    setActiveSweep({ nonce: sweepNonce, mode: sweepMode, prevSrc: prev.src });
    const t = window.setTimeout(() => setActiveSweep(null), 580);
    return () => window.clearTimeout(t);
  }, [sweepNonce, sweepMode, rightLook]);

  // Keep prevRightRef in sync on quiet swaps
  useEffect(() => {
    prevRightRef.current = rightLook;
  }, [rightLook]);

  const updateSplitFromClientX = useCallback((clientX: number) => {
    const el = stageRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const pct = ((clientX - rect.left) / Math.max(1, rect.width)) * 100;
    setSplit(Math.max(4, Math.min(96, pct)));
  }, []);

  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (stageMode !== "compare") return;
    e.currentTarget.setPointerCapture(e.pointerId);
    setDragging(true);
    updateSplitFromClientX(e.clientX);
  };

  const onPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging || stageMode !== "compare") return;
    updateSplitFromClientX(e.clientX);
  };

  const onPointerUp = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging) return;
    try {
      e.currentTarget.releasePointerCapture(e.pointerId);
    } catch {
      // Already released
    }
    setDragging(false);
  };

  // Keyboard [ and ] nudge divider when stage is focused
  const onStageKey = (e: React.KeyboardEvent) => {
    if (e.key === "[" || e.key === "ArrowLeft") {
      e.preventDefault();
      setSplit((s) => Math.max(4, s - (e.shiftKey ? 10 : 3)));
    } else if (e.key === "]" || e.key === "ArrowRight") {
      e.preventDefault();
      setSplit((s) => Math.min(96, s + (e.shiftKey ? 10 : 3)));
    }
  };

  // Docked boot race state (runs in compressed 6.5 s showcase time so users feel 79.36 s without waiting 80 s)
  const [raceState, setRaceState] = useState<"idle" | "running" | "done">("idle");
  const [simSec, setSimSec] = useState(0);
  const raceMax = 79.36;
  const raceDurationMs = 6400;

  useEffect(() => {
    if (raceState !== "running") return;
    const start = performance.now();
    let raf = 0;
    const step = (now: number) => {
      const elapsed = now - start;
      const t = Math.min(1, elapsed / raceDurationMs);
      setSimSec(t * raceMax);
      if (t < 1) {
        raf = requestAnimationFrame(step);
      } else {
        setRaceState("done");
      }
    };
    raf = requestAnimationFrame(step);
    return () => cancelAnimationFrame(raf);
  }, [raceState]);

  const startRace = () => {
    setSimSec(0);
    setRaceState("running");
  };

  const left = LOOK_BY_ID[leftLook] ?? SUNSET_LOOKS[0];
  const right = LOOK_BY_ID[rightLook] ?? SUNSET_LOOKS[1];
  const filter = knobsToCssFilter(knobs);

  return (
    <div className="bench stage-bench">
      {/* Top co-located bar */}
      <div className="stage-bar">
        <div className="stage-pickers">
          <label className="sr-only" htmlFor="left-look">Left shader</label>
          <select
            id="left-look"
            className="look-select"
            value={leftLook}
            onChange={(e) => {
              setLeftLook(e.target.value);
              setStageMode("compare");
            }}
          >
            {SUNSET_LOOKS.map((l) => (
              <option key={l.id} value={l.id}>{l.name}</option>
            ))}
          </select>
          <span className="stage-vs">vs</span>
          <label className="sr-only" htmlFor="right-look">Right shader</label>
          <select
            id="right-look"
            className="look-select"
            value={rightLook}
            onChange={(e) => setRightLook(e.target.value, true)}
          >
            {SUNSET_LOOKS.map((l) => (
              <option key={l.id} value={l.id}>{l.name}</option>
            ))}
          </select>
        </div>

        <div className="whispers" role="group" aria-label="Sweep transition and demo">
          {SWEEPS.map((s) => (
            <button
              key={s.id}
              type="button"
              className="whisper"
              data-active={stageMode === "compare" && sweepMode === s.id}
              onClick={() => triggerSweep(s.id)}
            >
              {s.label}
            </button>
          ))}
          <span style={{ width: 1, height: 12, background: "var(--line)", marginInline: 4 }} aria-hidden="true" />
          <button
            type="button"
            className="whisper"
            data-active={stageMode === "video"}
            onClick={() => setStageMode(stageMode === "video" ? "compare" : "video")}
          >
            <IconPlay size={10} />
            <span>{stageMode === "video" ? "Back to compare" : "Watch demo"}</span>
          </button>
        </div>
      </div>

      {/* Main 16:9 stage */}
      <div
        ref={stageRef}
        className={`stage-viewport ${stageMode === "video" ? "is-video" : ""}`}
        tabIndex={stageMode === "compare" ? 0 : -1}
        role={stageMode === "compare" ? "slider" : undefined}
        aria-label={stageMode === "compare" ? `Shader comparison divider between ${left.name} and ${right.name}. Use [ and ] or arrow keys.` : undefined}
        aria-valuemin={stageMode === "compare" ? 4 : undefined}
        aria-valuemax={stageMode === "compare" ? 96 : undefined}
        aria-valuenow={stageMode === "compare" ? Math.round(split) : undefined}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerUp}
        onPointerCancel={onPointerUp}
        onKeyDown={onStageKey}
      >
        {stageMode === "video" ? (
          <video
            className="stage-video"
            src="/media/bloodstream-demo.mp4"
            poster="/media/bloodstream-poster.webp"
            controls
            playsInline
            preload="metadata"
          />
        ) : (
          <>
            {/* Base layer: left frame */}
            <img
              className="stage-img"
              src={left.src}
              alt={`${left.name} captured on RTX 5070 Ti`}
              decoding="async"
              fetchPriority="high"
              draggable={false}
            />

            {/* Previous right frame peeking during sweep */}
            {activeSweep && (
              <div
                className="stage-layer-right"
                style={{ clipPath: `inset(0 0 0 ${split}%)` }}
              >
                <img className="stage-img" src={activeSweep.prevSrc} alt="" draggable={false} style={{ filter }} />
              </div>
            )}

            {/* Right frame clipped to divider */}
            <div
              className="stage-layer-right"
              style={{ clipPath: `inset(0 0 0 ${split}%)` }}
            >
              <img
                key={activeSweep ? `s-${activeSweep.nonce}` : right.id}
                className={`stage-img ${activeSweep ? `sweep-anim-${activeSweep.mode}` : ""}`}
                src={right.src}
                alt={`${right.name} captured on RTX 5070 Ti`}
                decoding="async"
                fetchPriority="high"
                draggable={false}
                style={{ filter }}
              />
            </div>

            {/* Glowing sweep seam */}
            {activeSweep && activeSweep.mode === "wipe" && (
              <div key={`sl-${activeSweep.nonce}`} className="seam-line is-wipe" />
            )}
            {activeSweep && activeSweep.mode === "diagonal" && (
              <div key={`sd-${activeSweep.nonce}`} className="seam-line is-diagonal" />
            )}
            {activeSweep && activeSweep.mode === "iris" && (
              <div key={`si-${activeSweep.nonce}`} className="seam-ring" />
            )}
            {activeSweep && activeSweep.mode === "curtain" && (
              <>
                <div key={`scl-${activeSweep.nonce}`} className="seam-line is-curtain-l" />
                <div key={`scr-${activeSweep.nonce}`} className="seam-line is-curtain-r" />
              </>
            )}

            {/* Draggable 1px hairline divider */}
            <div className="stage-divider" style={{ left: `${split}%` }}>
              <div className="stage-handle" aria-hidden="true">
                <IconGrab size={12} />
              </div>
            </div>

            {/* Quiet corner captions */}
            <div className="stage-corner is-left">
              <span>{left.name}</span>
              {left.fps1080 && <span className="fps tnum">{left.fps1080}</span>}
            </div>
            <div className="stage-corner is-right">
              <span>{right.name}</span>
              {right.fps1080 && <span className="fps tnum">{right.fps1080}</span>}
            </div>
          </>
        )}
      </div>

      {/* Quick 7-look strip */}
      <div className="stage-looks">
        <div className="whispers" role="group" aria-label="Quick switch shader pack">
          {SUNSET_LOOKS.map((l) => (
            <button
              key={l.id}
              type="button"
              className="whisper"
              data-active={stageMode === "compare" && rightLook === l.id}
              onClick={() => setRightLook(l.id, true)}
            >
              {l.short}
            </button>
          ))}
        </div>
        <span className="mono" style={{ fontSize: 10.5, color: "var(--fg-3)", whiteSpace: "nowrap" }}>
          Real RTX 5070 Ti captures · drag or [ ]
        </span>
      </div>

      {/* Docked Boot Race */}
      <div className="race-dock">
        <div className="race-head">
          <div className="race-title-row">
            <span>Boot race</span>
            <span className="mono" style={{ fontSize: 11, color: "var(--fg-3)" }}>
              12× playback · Ryzen 9 9950X3D + NVMe
            </span>
          </div>
          <div style={{ display: "inline-flex", alignItems: "center", gap: 10 }}>
            <span className="race-clock tnum">
              {raceState === "idle" ? "0.00 s" : `${simSec.toFixed(2)} s`}
            </span>
            <button type="button" className="btn btn-sm btn-ink" onClick={startRace}>
              {raceState === "done" ? <IconReplay size={11} /> : <IconPlay size={10} />}
              <span>{raceState === "running" ? "Restart" : raceState === "done" ? "Replay" : "Race"}</span>
            </button>
          </div>
        </div>

        <div className="race-lanes">
          {BOOT_RACE_LANES.map((lane) => {
            const pct =
              raceState === "idle"
                ? lane.isMarrow
                  ? 100
                  : 0
                : Math.min(100, (simSec / lane.seconds) * 100);
            const done = raceState !== "idle" && simSec >= lane.seconds;
            const phase =
              raceState === "idle"
                ? lane.phases[0]?.text
                : getPhaseText(lane.phases, pct / 100);
            const barWidth =
              raceState === "idle"
                ? lane.isMarrow
                  ? "6px"
                  : `${Math.max(4, (lane.seconds / raceMax) * 100).toFixed(1)}%`
                : `${Math.max(lane.isMarrow ? 1.5 : 0, (Math.min(simSec, lane.seconds) / raceMax) * 100).toFixed(2)}%`;

            return (
              <div key={lane.id} className="race-lane">
                <div className="race-label">
                  <div className="race-name">
                    <span>{lane.label}</span>
                    {lane.modeled && !MARROW_200_BOOT.hasReceipt && <StatusTag tone="modeled">modeled</StatusTag>}
                  </div>
                  <span className="race-meta">{lane.meta}</span>
                </div>
                <div className="race-track-wrap">
                  <div className="race-track">
                    <svg className="databar-svg" aria-hidden="true" preserveAspectRatio="none">
                      <rect width="100%" height="100%" fill="url(#marrow-dm)" />
                    </svg>
                    <div
                      className={`race-fill ${lane.isMarrow ? "is-marrow" : ""}`}
                      style={{
                        width: barWidth,
                        opacity: raceState === "idle" && !lane.isMarrow ? 0.35 : 1,
                      }}
                    />
                  </div>
                  <div className="race-phase">{phase}</div>
                </div>
                <div className={`race-time tnum ${done || (raceState === "idle" && lane.isMarrow) ? "is-done" : ""}`}>
                  {raceState === "idle" || done ? (lane.isMarrow ? MARROW_200_BOOT.mountLabel : lane.display) : `${simSec.toFixed(1)} s`}
                </div>
              </div>
            );
          })}
        </div>
      </div>
    </div>
  );
}