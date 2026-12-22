import { useCallback, useEffect, useRef, useState, type KeyboardEvent, type PointerEvent, type RefObject } from "react";
import type { DemoPane, DemoSpec } from "../data/docsTypes";
import { IconCamera, IconFilm, IconGrab, IconPause, IconPlay, IconVolume, IconVolumeOff } from "./Icons";
import { CopyButton } from "./Primitives";

function resolveSrc(item?: { src?: string; videoSrc?: string; imgSrc?: string }): string | undefined {
  if (!item) return undefined;
  return item.src || item.videoSrc || item.imgSrc || undefined;
}

function formatTime(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return "0:00";
  const mins = Math.floor(seconds / 60);
  const secs = Math.floor(seconds % 60);
  return `${mins}:${secs < 10 ? "0" : ""}${secs}`;
}

const MARROW_SEED = 0x6d6172726f77;
const TOUCH_DRAG_THRESHOLD_PX = 8;

function formatSeed(seed: number): string {
  return seed === MARROW_SEED ? "0x6D6172726F77" : String(seed);
}

function seedTitle(seed: number): string | undefined {
  return seed === MARROW_SEED ? 'ASCII "marrow" (120265299357559)' : undefined;
}

function PendingSlot({ kind, label }: { kind: "video" | "image"; label: string }) {
  return (
    <div className="demo-pending" role="img" aria-label={`${label}: capture in progress`}>
      <span className="demo-pending-icon" aria-hidden="true">
        {kind === "video" ? <IconFilm size={16} /> : <IconCamera size={16} />}
      </span>
      <span className="demo-pending-title">{kind === "video" ? "Clip in progress" : "Capture in progress"}</span>
    </div>
  );
}

function CommandStrip({ command }: { command: string }) {
  return (
    <div className="demo-cmd-strip">
      <code className="mono">{command}</code>
      <CopyButton text={command} label="Copy" />
    </div>
  );
}

/**
 * Self-contained pointer and keyboard wipe comparator keeping a strict 16:9 aspect lock.
 * Shaped so it can delegate directly to the shared SplitCompare primitive once merged.
 */
function DemoWipeViewport({
  kind,
  before,
  after,
  beforeSrc,
  afterSrc,
  muted,
  leftRef,
  rightRef,
}: {
  kind: "video" | "image";
  before: DemoPane;
  after: DemoPane;
  beforeSrc: string;
  afterSrc: string;
  muted: boolean;
  leftRef: RefObject<HTMLVideoElement | null>;
  rightRef: RefObject<HTMLVideoElement | null>;
}) {
  const [split, setSplit] = useState(50);
  const draggingRef = useRef(false);
  const activePointerIdRef = useRef<number | null>(null);
  const pendingTouchRef = useRef<{ id: number; startX: number; startY: number } | null>(null);
  const wipeRef = useRef<HTMLDivElement | null>(null);

  const updateSplit = useCallback((clientX: number) => {
    const el = wipeRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const pct = ((clientX - rect.left) / Math.max(1, rect.width)) * 100;
    setSplit(Math.max(4, Math.min(96, pct)));
  }, []);

  const startDrag = (target: HTMLDivElement, pointerId: number, clientX: number) => {
    activePointerIdRef.current = pointerId;
    try {
      target.setPointerCapture(pointerId);
    } catch {
      // Ignore synthetic events without an active pointer ID.
    }
    draggingRef.current = true;
    updateSplit(clientX);
  };

  const endDrag = (target: HTMLDivElement, pointerId: number) => {
    if (!draggingRef.current) return;
    if (activePointerIdRef.current !== null && activePointerIdRef.current !== pointerId) return;
    draggingRef.current = false;
    activePointerIdRef.current = null;
    try {
      target.releasePointerCapture(pointerId);
    } catch {
      // Already released.
    }
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if (e.pointerType === "mouse" && e.button !== 0) return;
    if (e.pointerType === "touch") {
      if (
        draggingRef.current ||
        (pendingTouchRef.current !== null && pendingTouchRef.current.id !== e.pointerId) ||
        (!e.isPrimary && e.isTrusted)
      ) {
        pendingTouchRef.current = null;
        return;
      }
      pendingTouchRef.current = { id: e.pointerId, startX: e.clientX, startY: e.clientY };
      return;
    }
    pendingTouchRef.current = null;
    startDrag(e.currentTarget, e.pointerId, e.clientX);
  };

  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const pending = pendingTouchRef.current;
    if (pending && pending.id === e.pointerId) {
      const dx = Math.abs(e.clientX - pending.startX);
      const dy = Math.abs(e.clientY - pending.startY);
      if (dx < TOUCH_DRAG_THRESHOLD_PX && dy < TOUCH_DRAG_THRESHOLD_PX) return;
      pendingTouchRef.current = null;
      if (dy >= dx) return;
      startDrag(e.currentTarget, e.pointerId, e.clientX);
      return;
    }
    if (!draggingRef.current) return;
    if (activePointerIdRef.current !== null && activePointerIdRef.current !== e.pointerId) return;
    updateSplit(e.clientX);
  };

  const onPointerUp = (e: PointerEvent<HTMLDivElement>) => {
    const pending = pendingTouchRef.current;
    if (pending && pending.id === e.pointerId) {
      pendingTouchRef.current = null;
      updateSplit(e.clientX);
      return;
    }
    endDrag(e.currentTarget, e.pointerId);
  };

  const onPointerCancel = (e: PointerEvent<HTMLDivElement>) => {
    if (pendingTouchRef.current?.id === e.pointerId) {
      pendingTouchRef.current = null;
    }
    endDrag(e.currentTarget, e.pointerId);
  };

  const onLostPointerCapture = (e: PointerEvent<HTMLDivElement>) => {
    if (e.target !== e.currentTarget) return;
    onPointerCancel(e);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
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

  return (
    <>
      <div
        ref={wipeRef}
        className="demo-viewport demo-wipe-viewport shader-wipe"
        role="slider"
        tabIndex={0}
        aria-label={`Compare ${before.label} and ${after.label}. Drag or press arrow keys.`}
        aria-orientation="horizontal"
        aria-valuemin={4}
        aria-valuemax={96}
        aria-valuenow={Math.round(split)}
        aria-valuetext={`${Math.round(split)}% ${before.label}, ${100 - Math.round(split)}% ${after.label}`}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={onPointerUp}
        onPointerCancel={onPointerCancel}
        onLostPointerCapture={onLostPointerCapture}
        onKeyDown={onKeyDown}
      >
        {kind === "video" ? (
          <video
            ref={leftRef}
            className="stage-media"
            src={beforeSrc}
            poster={before.poster}
            aria-label={before.alt ?? before.label}
            width={1280}
            height={720}
            playsInline
            muted={muted}
            loop
            preload="metadata"
            draggable={false}
          />
        ) : (
          <img
            className="stage-media"
            src={beforeSrc}
            alt={before.alt ?? before.label}
            width={1280}
            height={720}
            loading="lazy"
            decoding="async"
            draggable={false}
          />
        )}

        <div className="stage-overlay" style={{ clipPath: `inset(0 0 0 ${split}%)` }}>
          {kind === "video" ? (
            <video
              ref={rightRef}
              className="stage-media"
              src={afterSrc}
              poster={after.poster}
              aria-label={after.alt ?? after.label}
              width={1280}
              height={720}
              playsInline
              muted={muted}
              loop
              preload="metadata"
              draggable={false}
            />
          ) : (
            <img
              className="stage-media"
              src={afterSrc}
              alt={after.alt ?? after.label}
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
              draggable={false}
            />
          )}
        </div>

        <div className="stage-divider" style={{ left: `${split}%` }} aria-hidden="true">
          <div className="stage-handle">
            <IconGrab size={12} />
          </div>
        </div>

        <span className="stage-label is-left">{before.label}</span>
        <span className="stage-label is-right">{after.label}</span>
      </div>

      {(before.note || after.note) && (
        <div className="demo-wipe-foot">
          <span className="demo-pane-note tnum">{before.note ? `${before.label}: ${before.note}` : ""}</span>
          <span className="demo-pane-note tnum">{after.note ? `${after.label}: ${after.note}` : ""}</span>
        </div>
      )}
    </>
  );
}

function CompareStage({ demo }: { demo: DemoSpec }) {
  const before: DemoPane = demo.before ?? { label: "Before" };
  const after: DemoPane = demo.after ?? { label: "After" };
  const beforeSrc = resolveSrc(before);
  const afterSrc = resolveSrc(after);
  const isPending = Boolean(demo.pending || before.pending || after.pending || !beforeSrc || !afterSrc);
  const isVideo = demo.kind === "video" && !isPending;

  const defaultView = demo.defaultCompareView ?? (demo.kind === "image" ? "wipe" : "grid");
  const [view, setView] = useState<"wipe" | "grid">(defaultView);
  const leftRef = useRef<HTMLVideoElement | null>(null);
  const rightRef = useRef<HTMLVideoElement | null>(null);
  const [playing, setPlaying] = useState(false);
  const [muted, setMuted] = useState(true);
  const [elapsed, setElapsed] = useState(0);

  const badge =
    demo.badge ??
    (demo.kind === "video"
      ? `seed ${formatSeed(demo.seed)} · fixed-step · identical frames`
      : `seed ${formatSeed(demo.seed)} · identical camera`);

  useEffect(() => {
    setPlaying(false);
    if (!isVideo) return;
    const a = leftRef.current;
    const b = rightRef.current;
    if (!a || !b) return;
    const onTime = () => {
      setElapsed(a.currentTime);
      if (Math.abs(a.currentTime - b.currentTime) > 0.05 && !a.paused && !b.paused) {
        try {
          b.currentTime = a.currentTime;
        } catch {
          // Ignore seek errors before metadata is ready.
        }
      }
    };
    const onPause = () => setPlaying(!a.paused && !b.paused);
    a.addEventListener("timeupdate", onTime);
    a.addEventListener("pause", onPause);
    a.addEventListener("play", onPause);
    return () => {
      a.removeEventListener("timeupdate", onTime);
      a.removeEventListener("pause", onPause);
      a.removeEventListener("play", onPause);
    };
  }, [isVideo, view]);

  const toggleBoth = useCallback(() => {
    const a = leftRef.current;
    const b = rightRef.current;
    if (!a || !b) return;
    if (a.paused || b.paused) {
      try {
        if (a.ended || b.ended) {
          a.currentTime = 0;
          b.currentTime = 0;
        } else {
          b.currentTime = a.currentTime;
        }
      } catch {
        // Ignore seek errors while loading.
      }
      Promise.all([a.play(), b.play()])
        .then(() => setPlaying(true))
        .catch(() => {
          a.pause();
          b.pause();
          setPlaying(false);
        });
    } else {
      a.pause();
      b.pause();
      setPlaying(false);
    }
  }, []);

  const showWipe = !isPending && view === "wipe" && Boolean(beforeSrc) && Boolean(afterSrc);

  return (
    <figure className={`demo-stage is-compare ${isPending ? "is-pending" : ""}`}>
      <div className="demo-frame">
        <div className="demo-bar">
          <div className="demo-bar-left">
            {isVideo ? (
              <button
                type="button"
                className="demo-play-btn"
                onClick={toggleBoth}
                aria-label={playing ? "Pause both clips" : "Play both clips"}
              >
                {playing ? <IconPause size={11} /> : <IconPlay size={11} />}
                <span>{playing ? "Pause" : "Play both"}</span>
              </button>
            ) : (
              <span className="demo-bar-title">{demo.label ?? "Before & after"}</span>
            )}
            {isVideo && demo.hasAudio && (
              <button
                type="button"
                className="demo-play-btn"
                onClick={() => {
                  const next = !muted;
                  setMuted(next);
                  if (leftRef.current) leftRef.current.muted = next;
                  if (rightRef.current) rightRef.current.muted = next;
                }}
                aria-label={muted ? "Unmute clips" : "Mute clips"}
              >
                {muted ? <IconVolumeOff size={12} /> : <IconVolume size={12} />}
              </button>
            )}
            {isVideo && <span className="demo-time tnum">{formatTime(elapsed)}</span>}
          </div>

          <div className="demo-bar-right">
            {!isPending && (
              <div className="whispers demo-view-toggle" role="group" aria-label="Comparison view">
                <button
                  type="button"
                  className="whisper"
                  aria-pressed={view === "wipe"}
                  data-active={view === "wipe"}
                  onClick={() => setView("wipe")}
                >
                  Wipe
                </button>
                <button
                  type="button"
                  className="whisper"
                  aria-pressed={view === "grid"}
                  data-active={view === "grid"}
                  onClick={() => setView("grid")}
                >
                  Side-by-side
                </button>
              </div>
            )}
            <span className="demo-badge tnum" title={seedTitle(demo.seed)}>
              {badge}
            </span>
          </div>
        </div>

        {showWipe && beforeSrc && afterSrc ? (
          <DemoWipeViewport
            kind={demo.kind}
            before={before}
            after={after}
            beforeSrc={beforeSrc}
            afterSrc={afterSrc}
            muted={muted}
            leftRef={leftRef}
            rightRef={rightRef}
          />
        ) : (
          <div className="demo-grid">
            <div className="demo-pane">
              <div className="demo-viewport">
                {isPending ? (
                  <PendingSlot kind={demo.kind} label={before.label} />
                ) : demo.kind === "video" ? (
                  <video
                    ref={leftRef}
                    src={beforeSrc}
                    poster={before.poster}
                    aria-label={before.alt ?? before.label}
                    width={1280}
                    height={720}
                    playsInline
                    muted={muted}
                    loop
                    preload="metadata"
                  />
                ) : (
                  <img src={beforeSrc} alt={before.alt ?? before.label} width={1280} height={720} loading="lazy" />
                )}
              </div>
              <div className="demo-pane-foot">
                <span className="demo-pane-lbl">{before.label}</span>
                {before.note && <span className="demo-pane-note tnum">{before.note}</span>}
              </div>
            </div>

            <div className="demo-pane">
              <div className="demo-viewport">
                {isPending ? (
                  <PendingSlot kind={demo.kind} label={after.label} />
                ) : demo.kind === "video" ? (
                  <video
                    ref={rightRef}
                    src={afterSrc}
                    poster={after.poster}
                    aria-label={after.alt ?? after.label}
                    width={1280}
                    height={720}
                    playsInline
                    muted={muted}
                    loop
                    preload="metadata"
                  />
                ) : (
                  <img src={afterSrc} alt={after.alt ?? after.label} width={1280} height={720} loading="lazy" />
                )}
              </div>
              <div className="demo-pane-foot">
                <span className="demo-pane-lbl">{after.label}</span>
                {after.note && <span className="demo-pane-note tnum">{after.note}</span>}
              </div>
            </div>
          </div>
        )}

        {isPending && demo.command && <CommandStrip command={demo.command} />}
      </div>

      {demo.caption && <figcaption className="demo-caption">{demo.caption}</figcaption>}
    </figure>
  );
}

export function DemoStage({ demo }: { demo: DemoSpec }) {
  if (demo.mode === "compare") {
    return <CompareStage demo={demo} />;
  }

  const mediaSrc = resolveSrc(demo);
  const isPending = Boolean(demo.pending || !mediaSrc);
  const label = demo.label ?? (demo.kind === "video" ? "Recorded clip" : "Captured frame");
  const badge = demo.badge ?? `seed ${formatSeed(demo.seed)}`;

  return (
    <figure className={`demo-stage is-single ${isPending ? "is-pending" : ""}`}>
      <div className="demo-frame">
        <div className="demo-bar">
          <span className="demo-bar-title">{label}</span>
          <span className="demo-badge tnum" title={seedTitle(demo.seed)}>
            {badge}
          </span>
        </div>

        <div className="demo-viewport">
          {isPending ? (
            <PendingSlot kind={demo.kind} label={label} />
          ) : demo.kind === "video" ? (
            <video src={mediaSrc} poster={demo.poster} aria-label={demo.alt ?? label} width={1280} height={720} controls playsInline muted loop preload="metadata" />
          ) : (
            <img src={mediaSrc} alt={demo.alt ?? label} width={1280} height={720} loading="lazy" />
          )}
        </div>

        {isPending && demo.command && <CommandStrip command={demo.command} />}
      </div>

      {demo.caption && <figcaption className="demo-caption">{demo.caption}</figcaption>}
    </figure>
  );
}
