import { useCallback, useEffect, useRef, useState } from "react";
import { COMPARE_LOOKS, LOOK_BY_ID, VANILLA_LOOK } from "../data/siteData";
import { useStore } from "../lib/store";
import { IconGrab } from "./Icons";

type ShaderMode = "compare" | "drawer";

export function ShaderWipeBeat() {
  const { stageMode, setStageMode, compareLook, setCompareLook } = useStore();
  const [mode, setMode] = useState<ShaderMode>("compare");
  const [split, setSplit] = useState(50);
  const [dragging, setDragging] = useState(false);

  const rootRef = useRef<HTMLDivElement | null>(null);
  const wipeRef = useRef<HTMLDivElement | null>(null);
  const prevStageModeRef = useRef(stageMode);

  useEffect(() => {
    if (stageMode === "compare" && prevStageModeRef.current !== "compare") {
      setMode("compare");
      setStageMode("video");
      rootRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    }
    prevStageModeRef.current = stageMode;
  }, [stageMode, setStageMode]);

  const updateSplit = useCallback((clientX: number) => {
    const el = wipeRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const pct = ((clientX - rect.left) / Math.max(1, rect.width)) * 100;
    setSplit(Math.max(4, Math.min(96, pct)));
  }, []);

  const onPointerDown = (e: React.PointerEvent<HTMLDivElement>) => {
    if (mode !== "compare") return;
    e.currentTarget.setPointerCapture(e.pointerId);
    setDragging(true);
    updateSplit(e.clientX);
  };

  const onPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging || mode !== "compare") return;
    updateSplit(e.clientX);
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

  const onKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (mode !== "compare") return;
    if (e.key === "ArrowLeft" || e.key === "[") {
      e.preventDefault();
      setSplit((s) => Math.max(4, s - (e.shiftKey ? 10 : 4)));
    } else if (e.key === "ArrowRight" || e.key === "]") {
      e.preventDefault();
      setSplit((s) => Math.min(96, s + (e.shiftKey ? 10 : 4)));
    } else if (e.key === "Home") {
      e.preventDefault();
      setSplit(4);
    } else if (e.key === "End") {
      e.preventDefault();
      setSplit(96);
    }
  };

  const isCompare = mode === "compare";
  const right = LOOK_BY_ID[compareLook] ?? COMPARE_LOOKS[0];

  return (
    <div ref={rootRef} className="stage-shell">
      <div className="stage-bar shader-bar">
        <div className="tabs" role="tablist" aria-label="Bloodstream preview mode">
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={isCompare}
            data-active={isCompare}
            onClick={() => setMode("compare")}
          >
            Compare
          </button>
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={!isCompare}
            data-active={!isCompare}
            onClick={() => setMode("drawer")}
          >
            Drawer
          </button>
        </div>

        <div
          className={`whispers shader-looks ${isCompare ? "" : "is-invisible"}`}
          role="group"
          aria-label="Built-in grading preset"
          aria-hidden={!isCompare || undefined}
        >
          {COMPARE_LOOKS.map((look) => (
            <button
              key={look.id}
              type="button"
              className="whisper"
              tabIndex={isCompare ? 0 : -1}
              aria-pressed={compareLook === look.id}
              data-active={compareLook === look.id}
              onClick={() => setCompareLook(look.id)}
            >
              {look.name}
            </button>
          ))}
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            ref={wipeRef}
            className={`media-layer shader-wipe ${isCompare ? "" : "is-hidden"}`}
            role="slider"
            tabIndex={isCompare ? 0 : -1}
            aria-hidden={!isCompare || undefined}
            aria-label={`Compare ${VANILLA_LOOK.name} and ${right.name} grading preset. Drag or press arrow keys.`}
            aria-valuemin={4}
            aria-valuemax={96}
            aria-valuenow={Math.round(split)}
            onPointerDown={onPointerDown}
            onPointerMove={onPointerMove}
            onPointerUp={onPointerUp}
            onPointerCancel={onPointerUp}
            onKeyDown={onKeyDown}
          >
            <img
              className="stage-media"
              src={VANILLA_LOOK.src}
              alt="Vanilla Minecraft 26.1.2 sunset courtyard"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
              draggable={false}
            />
            <div className="stage-overlay" style={{ clipPath: `inset(0 0 0 ${split}%)` }}>
              {COMPARE_LOOKS.map((look) => {
                const isActive = look.id === right.id;
                return (
                  <img
                    key={look.id}
                    className={`stage-media shader-layer ${isActive ? "is-active" : ""}`}
                    src={look.src}
                    alt={`Minecraft 26.1.2 sunset courtyard with ${look.name} built-in LDR grading preset`}
                    aria-hidden={!isActive || undefined}
                    width={1280}
                    height={720}
                    loading="lazy"
                    decoding="async"
                    draggable={false}
                  />
                );
              })}
            </div>

            <div className="stage-divider" style={{ left: `${split}%` }} aria-hidden="true">
              <div className="stage-handle">
                <IconGrab size={12} />
              </div>
            </div>

            <span className="stage-label is-left">{VANILLA_LOOK.name}</span>
            <span className="stage-label is-right">{right.name} (preset)</span>
          </div>

          <div
            className={`media-layer ${isCompare ? "is-hidden" : ""}`}
            aria-hidden={isCompare || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-drawer.webp"
              alt="Bloodstream in-game drawer displaying Off plus 30 built-in grading presets beside the sunset courtyard"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
        </div>
      </div>

      <div className="hero-caption-stack">
        <p className={`hero-caption ${isCompare ? "" : "is-hidden"}`} aria-hidden={!isCompare || undefined}>
          Single-pass LDR post-process grading presets on standalone vanilla Minecraft 26.1.2. Drag divider or use arrow keys.
        </p>
        <p className={`hero-caption ${!isCompare ? "" : "is-hidden"}`} aria-hidden={isCompare || undefined}>
          In-game drawer prototype listing Off plus 30 built-in grading presets (not loaded third-party .zip shaderpacks).
        </p>
      </div>
    </div>
  );
}