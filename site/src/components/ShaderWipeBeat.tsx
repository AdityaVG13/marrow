import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { COMPARE_LOOKS, LOOK_BY_ID, VANILLA_LOOK } from "../data/siteData";
import { useStore, type StageMode } from "../lib/store";
import { LazyVideo } from "./LazyVideo";
import { SplitCompare, type SplitLayer, type SplitMedia } from "./SplitCompare";

type ShaderMode = "compare" | "drawer";

const VANILLA_PANE: SplitMedia = {
  src: VANILLA_LOOK.src,
  alt: "Vanilla Minecraft 26.1.2 sunset courtyard",
};

const DRAWER_VIDEO_SRC = "/media/bloodstream-drawer-loop.webm";
const DRAWER_VIDEO_MP4_SRC = "/media/bloodstream-drawer-loop.mp4";
const DRAWER_POSTER_SRC = "/media/bloodstream-drawer-loop-poster.webp";
const DRAWER_ALT =
  "Bloodstream in-game drawer displaying Off plus 30 built-in grading presets beside the standalone vanilla 26.1.2 sunset courtyard";

export function ShaderWipeBeat() {
  const uid = useId();
  const { stageMode, setStageMode, compareLook, setCompareLook } = useStore();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [mode, setMode] = useState<ShaderMode>("compare");
  const [drawerMounted, setDrawerMounted] = useState(false);

  const rootRef = useRef<HTMLDivElement | null>(null);
  const prevStageModeRef = useRef<StageMode>("video");

  useEffect(() => {
    if (stageMode === "compare" && prevStageModeRef.current !== "compare") {
      setMode("compare");
      setStageMode("video");
      rootRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    }
    prevStageModeRef.current = stageMode;
  }, [stageMode, setStageMode]);

  useEffect(() => {
    if (mode === "drawer" && !drawerMounted) {
      setDrawerMounted(true);
    }
  }, [mode, drawerMounted]);

  const rightLayers = useMemo<SplitLayer[]>(
    () =>
      COMPARE_LOOKS.map((look) => ({
        id: look.id,
        src: look.src,
        alt: `Minecraft 26.1.2 sunset courtyard with the ${look.name} built-in UBO grading preset`,
      })),
    []
  );

  const isCompare = mode === "compare";
  const right = LOOK_BY_ID[compareLook] ?? COMPARE_LOOKS[0];

  const onModeKeyDown = (e: KeyboardEvent<HTMLButtonElement>) => {
    if (e.key === "ArrowRight" || e.key === "ArrowLeft" || e.key === "Home" || e.key === "End") {
      e.preventDefault();
      const nextIdx = e.key === "Home" ? 0 : e.key === "End" ? 1 : isCompare ? 1 : 0;
      setMode(nextIdx === 0 ? "compare" : "drawer");
      tabRefs.current[nextIdx]?.focus();
    }
  };

  return (
    <div ref={rootRef} className="stage-shell">
      <div className="stage-bar shader-bar">
        <div className="tabs" role="tablist" aria-label="Bloodstream preview mode">
          <button
            ref={(el) => {
              tabRefs.current[0] = el;
            }}
            id={`${uid}-tab-compare`}
            type="button"
            role="tab"
            className="tab"
            tabIndex={isCompare ? 0 : -1}
            aria-selected={isCompare}
            aria-controls={`${uid}-panel-compare`}
            data-active={isCompare}
            onClick={() => setMode("compare")}
            onKeyDown={onModeKeyDown}
          >
            Compare
          </button>
          <button
            ref={(el) => {
              tabRefs.current[1] = el;
            }}
            id={`${uid}-tab-drawer`}
            type="button"
            role="tab"
            className="tab"
            tabIndex={!isCompare ? 0 : -1}
            aria-selected={!isCompare}
            aria-controls={`${uid}-panel-drawer`}
            data-active={!isCompare}
            onClick={() => setMode("drawer")}
            onKeyDown={onModeKeyDown}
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
            id={`${uid}-panel-compare`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-compare`}
            className={`media-layer ${isCompare ? "" : "is-hidden"}`}
            aria-hidden={!isCompare || undefined}
          >
            <SplitCompare
              active={isCompare}
              left={VANILLA_PANE}
              rightLayers={rightLayers}
              activeRightId={right.id}
              leftLabel={VANILLA_LOOK.name}
              rightLabel={`${right.name} · UBO preset`}
              ariaLabel={`Compare ${VANILLA_LOOK.name} and ${right.name} built-in grading preset. Drag or press arrow keys.`}
            />
          </div>

          <div
            id={`${uid}-panel-drawer`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-drawer`}
            className={`media-layer ${isCompare ? "is-hidden" : ""}`}
            aria-hidden={isCompare || undefined}
          >
            {drawerMounted ? (
              <LazyVideo
                className="stage-media"
                src={DRAWER_VIDEO_SRC}
                mp4Src={DRAWER_VIDEO_MP4_SRC}
                poster={DRAWER_POSTER_SRC}
                width={1280}
                height={720}
                eager={!isCompare}
                active={!isCompare}
                ariaLabel={DRAWER_ALT}
              />
            ) : (
              <img
                className="stage-media"
                src={DRAWER_POSTER_SRC}
                alt={DRAWER_ALT}
                width={1280}
                height={720}
                loading="lazy"
                decoding="async"
              />
            )}
          </div>
        </div>
      </div>

      <div className="hero-caption-stack">
        <p className={`hero-caption ${isCompare ? "" : "is-hidden"}`} aria-hidden={!isCompare || undefined}>
          Instant-swap 28-float UBO color-grading presets on standalone vanilla Minecraft 26.1.2. Drag the divider or use arrow keys.
        </p>
        <p className={`hero-caption ${!isCompare ? "" : "is-hidden"}`} aria-hidden={isCompare || undefined}>
          Press B in-game to open the Bloodstream drawer and cycle Off plus 30 built-in grading presets on standalone vanilla 26.1.2.
        </p>
      </div>
    </div>
  );
}
