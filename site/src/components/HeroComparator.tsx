import { useCallback, useEffect, useRef, useState } from "react";
import { useStore } from "../lib/store";
import { LazyVideo } from "./LazyVideo";

const HERO_CHAPTERS = [
  { id: "shaders", label: "Shaders", start: 0, end: 2 },
  { id: "mods", label: "3D mods", start: 2, end: 4 },
  { id: "live-ui", label: "Live 3D & UI", start: 4, end: 6 },
] as const;

function chapterIndexFor(time: number): number {
  if (time >= HERO_CHAPTERS[2].start) return 2;
  if (time >= HERO_CHAPTERS[1].start) return 1;
  return 0;
}

export function HeroComparator() {
  const { playNonce } = useStore();
  const shellRef = useRef<HTMLDivElement | null>(null);
  const fillRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const lastNonceRef = useRef(playNonce);
  const activeIdxRef = useRef(0);
  const pendingSeekRef = useRef<number | null>(null);
  const [activeIdx, setActiveIdx] = useState(0);

  const syncProgress = useCallback((time: number, duration: number) => {
    const safeTime = Number.isFinite(time) && time > 0 ? time : 0;
    const total = Number.isFinite(duration) && duration > HERO_CHAPTERS[2].start ? duration : HERO_CHAPTERS[2].end;
    const idx = chapterIndexFor(safeTime);

    if (idx !== activeIdxRef.current) {
      activeIdxRef.current = idx;
      setActiveIdx(idx);
    }

    for (let i = 0; i < HERO_CHAPTERS.length; i++) {
      const el = fillRefs.current[i];
      if (!el) continue;
      let ratio = 0;
      if (i < idx) {
        ratio = 1;
      } else if (i === idx) {
        const ch = HERO_CHAPTERS[i];
        const segEnd = i === HERO_CHAPTERS.length - 1 ? total : ch.end;
        ratio = Math.max(0, Math.min(1, (safeTime - ch.start) / Math.max(0.05, segEnd - ch.start)));
      }
      el.style.transform = `scaleX(${ratio.toFixed(4)})`;
    }
  }, []);

  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    shellRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [playNonce]);

  useEffect(() => {
    const video = shellRef.current?.querySelector("video");
    if (!video) return;

    let rafId = 0;
    const stopLoop = () => {
      if (rafId !== 0) {
        cancelAnimationFrame(rafId);
        rafId = 0;
      }
    };

    const tick = () => {
      syncProgress(video.currentTime, video.duration);
      if (!video.paused && !video.ended) {
        rafId = requestAnimationFrame(tick);
      } else {
        rafId = 0;
      }
    };

    const startLoop = () => {
      stopLoop();
      if (!video.paused && !video.ended) {
        rafId = requestAnimationFrame(tick);
      }
    };

    const onSync = () => syncProgress(video.currentTime, video.duration);
    const onMetadata = () => {
      if (pendingSeekRef.current !== null) {
        const target = pendingSeekRef.current;
        pendingSeekRef.current = null;
        try {
          video.currentTime = target;
        } catch {
          // Ignore seek errors on unavailable media
        }
      }
      onSync();
    };

    video.addEventListener("timeupdate", onSync);
    video.addEventListener("seeked", onSync);
    video.addEventListener("loadedmetadata", onMetadata);
    video.addEventListener("play", startLoop);
    video.addEventListener("pause", stopLoop);
    video.addEventListener("ended", stopLoop);

    onSync();
    startLoop();

    return () => {
      stopLoop();
      video.removeEventListener("timeupdate", onSync);
      video.removeEventListener("seeked", onSync);
      video.removeEventListener("loadedmetadata", onMetadata);
      video.removeEventListener("play", startLoop);
      video.removeEventListener("pause", stopLoop);
      video.removeEventListener("ended", stopLoop);
    };
  }, [syncProgress]);

  const onSelectChapter = (idx: number) => {
    const ch = HERO_CHAPTERS[idx];
    const video = shellRef.current?.querySelector("video");
    const duration = video?.duration ?? HERO_CHAPTERS[2].end;
    syncProgress(ch.start, duration);

    if (!video) return;
    if (video.readyState === 0) {
      pendingSeekRef.current = ch.start;
    } else {
      try {
        video.currentTime = ch.start;
      } catch {
        pendingSeekRef.current = ch.start;
      }
    }

    const reduced =
      typeof window !== "undefined" &&
      typeof window.matchMedia === "function" &&
      window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    if (!reduced && video.paused) {
      video.muted = true;
      const promise = video.play();
      if (promise && typeof promise.catch === "function") {
        promise.catch(() => {});
      }
    }
  };

  return (
    <div ref={shellRef} className="stage-shell hero-stage-shell" id="demo">
      <div className="stage-frame hero-stage-frame">
        <LazyVideo
          src="/media/hero-reel.webm"
          poster="/media/hero-reel-poster.webp"
          width={1280}
          height={720}
          eager
          playNonce={playNonce}
          ariaLabel="Marrow showcase reel of shaders, 3D mods, and live 3D UI"
        />
      </div>

      <div className="hero-chapters" role="group" aria-label="Showcase chapters">
        {HERO_CHAPTERS.map((ch, idx) => {
          const isActive = idx === activeIdx;
          const isDone = idx < activeIdx;
          return (
            <button
              key={ch.id}
              type="button"
              className="hero-chapter"
              aria-pressed={isActive}
              data-active={isActive || undefined}
              data-done={isDone || undefined}
              aria-label={`Jump to ${ch.label} at ${ch.start} seconds`}
              onClick={() => onSelectChapter(idx)}
            >
              <span className="hero-chapter-track" aria-hidden="true">
                <span
                  ref={(el) => {
                    fillRefs.current[idx] = el;
                  }}
                  className="hero-chapter-fill"
                />
              </span>
              <span className="hero-chapter-row">
                <span className="hero-chapter-label">{ch.label}</span>
                <span className="hero-chapter-time mono tnum">{ch.start}s</span>
              </span>
            </button>
          );
        })}
      </div>
    </div>
  );
}
