import { useCallback, useEffect, useRef, useState } from "react";
import type { DemoPane, DemoSpec } from "../data/docsTypes";
import { IconCamera, IconFilm, IconPause, IconPlay, IconVolume, IconVolumeOff } from "./Icons";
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

function CompareStage({ demo }: { demo: DemoSpec }) {
  const before: DemoPane = demo.before ?? { label: "Before", pending: true };
  const after: DemoPane = demo.after ?? { label: "After", pending: true };
  const beforeSrc = resolveSrc(before);
  const afterSrc = resolveSrc(after);
  const isPending = Boolean(demo.pending || before.pending || after.pending || !beforeSrc || !afterSrc);
  const isVideo = demo.kind === "video" && !isPending;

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
    if (!isVideo) return;
    const a = leftRef.current;
    const b = rightRef.current;
    if (!a || !b) return;
    const onTime = () => {
      setElapsed(a.currentTime);
      if (Math.abs(a.currentTime - b.currentTime) > 0.08 && !a.paused && !b.paused) {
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
  }, [isVideo]);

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
        .catch(() => setPlaying(false));
    } else {
      a.pause();
      b.pause();
      setPlaying(false);
    }
  }, []);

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
          <span className="demo-badge tnum" title={seedTitle(demo.seed)}>
            {badge}
          </span>
        </div>

        <div className="demo-grid">
          <div className="demo-pane">
            <div className="demo-viewport">
              {isPending ? (
                <PendingSlot kind={demo.kind} label={before.label} />
              ) : demo.kind === "video" ? (
                <video ref={leftRef} src={beforeSrc} poster={before.poster} width={1280} height={720} playsInline muted={muted} loop preload="metadata" />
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
                <video ref={rightRef} src={afterSrc} poster={after.poster} width={1280} height={720} playsInline muted={muted} loop preload="metadata" />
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
            <video src={mediaSrc} poster={demo.poster} width={1280} height={720} controls playsInline muted={muted} loop preload="metadata" />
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