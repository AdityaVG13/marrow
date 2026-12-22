import { useCallback, useEffect, useRef, useState } from "react";
import { COMPARE_LOOKS, LOOK_BY_ID, VANILLA_LOOK } from "../data/siteData";
import { useStore } from "../lib/store";
import { IconGrab, IconPause, IconPlay, IconVolume, IconVolumeOff } from "./Icons";

export function HeroComparator() {
  const { stageMode, setStageMode, compareLook, setCompareLook, playNonce } = useStore();

  const [split, setSplit] = useState(50);
  const [dragging, setDragging] = useState(false);
  const [playing, setPlaying] = useState(true);
  const [muted, setMuted] = useState(true);

  const stageRef = useRef<HTMLDivElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);

  useEffect(() => {
    if (playNonce === 0) return;
    const v = videoRef.current;
    if (v) {
      v.play().then(() => setPlaying(true)).catch(() => setPlaying(false));
    }
  }, [playNonce, stageMode]);

  useEffect(() => {
    if (stageMode !== "video") return;
    const v = videoRef.current;
    if (!v) return;
    const onPlay = () => setPlaying(true);
    const onPause = () => setPlaying(false);
    v.addEventListener("play", onPlay);
    v.addEventListener("pause", onPause);
    setPlaying(!v.paused);
    return () => {
      v.removeEventListener("play", onPlay);
      v.removeEventListener("pause", onPause);
    };
  }, [stageMode]);

  const togglePlay = () => {
    const v = videoRef.current;
    if (!v) return;
    if (v.paused) {
      v.play().then(() => setPlaying(true)).catch(() => setPlaying(false));
    } else {
      v.pause();
      setPlaying(false);
    }
  };

  const toggleMute = () => {
    const v = videoRef.current;
    if (!v) return;
    v.muted = !v.muted;
    setMuted(v.muted);
  };

  const updateSplit = useCallback((clientX: number) => {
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
    updateSplit(e.clientX);
  };

  const onPointerMove = (e: React.PointerEvent<HTMLDivElement>) => {
    if (!dragging || stageMode !== "compare") return;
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

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (stageMode !== "compare") return;
    if (e.key === "ArrowLeft" || e.key === "[") {
      e.preventDefault();
      setSplit((s) => Math.max(4, s - (e.shiftKey ? 10 : 4)));
    } else if (e.key === "ArrowRight" || e.key === "]") {
      e.preventDefault();
      setSplit((s) => Math.min(96, s + (e.shiftKey ? 10 : 4)));
    }
  };

  const right = LOOK_BY_ID[compareLook] ?? COMPARE_LOOKS[0];

  return (
    <div className="stage-shell" id="demo">
      <div
        ref={stageRef}
        className={`stage-frame ${stageMode === "compare" ? "is-compare" : ""}`}
        tabIndex={stageMode === "compare" ? 0 : undefined}
        role={stageMode === "compare" ? "slider" : undefined}
        aria-label={
          stageMode === "compare"
            ? `Compare ${VANILLA_LOOK.name} and ${right.name}. Drag or press arrow keys.`
            : undefined
        }
        aria-valuemin={stageMode === "compare" ? 4 : undefined}
        aria-valuemax={stageMode === "compare" ? 96 : undefined}
        aria-valuenow={stageMode === "compare" ? Math.round(split) : undefined}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerUp}
        onPointerCancel={onPointerUp}
        onKeyDown={onKeyDown}
      >
        {stageMode === "video" ? (
          <>
            <video
              ref={videoRef}
              className="stage-media"
              src="/media/bloodstream-demo.mp4"
              poster="/media/bloodstream-poster.webp"
              width={1280}
              height={720}
              muted={muted}
              autoPlay
              loop
              playsInline
              preload="metadata"
              onClick={togglePlay}
            />
            <div className="video-controls">
              <button
                type="button"
                className="video-btn"
                onClick={togglePlay}
                aria-label={playing ? "Pause video" : "Play video"}
                title={playing ? "Pause" : "Play"}
              >
                {playing ? <IconPause size={12} /> : <IconPlay size={12} />}
              </button>
              <button
                type="button"
                className="video-btn"
                onClick={toggleMute}
                aria-label={muted ? "Unmute video" : "Mute video"}
                title={muted ? "Unmute" : "Mute"}
              >
                {muted ? <IconVolumeOff size={13} /> : <IconVolume size={13} />}
              </button>
            </div>
          </>
        ) : (
          <>
            <img
              className="stage-media is-toast-cropped"
              src={VANILLA_LOOK.src}
              alt="Vanilla Minecraft sunset"
              width={1280}
              height={720}
              decoding="async"
              fetchPriority="high"
              draggable={false}
            />
            <div
              className="stage-overlay"
              style={{ clipPath: `inset(0 0 0 ${split}%)` }}
            >
              <img
                className="stage-media is-toast-cropped"
                src={right.src}
                alt={`Minecraft sunset with ${right.name}`}
                width={1280}
                height={720}
                decoding="async"
                fetchPriority="high"
                draggable={false}
              />
            </div>

            <div className="stage-divider" style={{ left: `${split}%` }} aria-hidden="true">
              <div className="stage-handle">
                <IconGrab size={12} />
              </div>
            </div>

            <span className="stage-label is-left">{VANILLA_LOOK.name}</span>
            <span className="stage-label is-right">{right.name}</span>
          </>
        )}
      </div>

      <div className="stage-footer">
        <div className="tabs" role="tablist" aria-label="Preview mode">
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={stageMode === "video"}
            data-active={stageMode === "video"}
            onClick={() => setStageMode("video")}
          >
            Video
          </button>
          <button
            type="button"
            role="tab"
            className="tab"
            aria-selected={stageMode === "compare"}
            data-active={stageMode === "compare"}
            onClick={() => setStageMode("compare")}
          >
            Compare
          </button>
        </div>

        {stageMode === "compare" ? (
          <div className="whispers" role="group" aria-label="Shader look">
            {COMPARE_LOOKS.map((look) => (
              <button
                key={look.id}
                type="button"
                className="whisper"
                aria-pressed={compareLook === look.id}
                data-active={compareLook === look.id}
                onClick={() => setCompareLook(look.id)}
              >
                {look.short}
              </button>
            ))}
          </div>
        ) : (
          <span className="stage-caption">Pre-Marrow prototype capture</span>
        )}
      </div>
    </div>
  );
}
