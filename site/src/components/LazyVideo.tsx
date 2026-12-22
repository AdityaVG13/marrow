import { useCallback, useEffect, useRef, useState } from "react";
import { IconPause, IconPlay } from "./Icons";

export interface LazyVideoProps {
  src: string;
  poster: string;
  width?: number;
  height?: number;
  eager?: boolean;
  active?: boolean;
  playNonce?: number;
  ariaLabel: string;
  showControls?: boolean;
  className?: string;
}

export function LazyVideo({
  src,
  poster,
  width = 1280,
  height = 720,
  eager = false,
  active = true,
  playNonce = 0,
  ariaLabel,
  showControls = true,
  className,
}: LazyVideoProps) {
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const inViewRef = useRef(eager);
  const reducedMotionRef = useRef(false);
  const userPausedRef = useRef(false);
  const activeRef = useRef(active);
  const lastNonceRef = useRef(playNonce);
  const [playing, setPlaying] = useState(false);

  activeRef.current = active;

  const syncPlayback = useCallback(() => {
    const v = videoRef.current;
    if (!v) return;
    const shouldPlay =
      activeRef.current &&
      inViewRef.current &&
      !reducedMotionRef.current &&
      !userPausedRef.current;
    if (shouldPlay) {
      v.muted = true;
      const promise = v.play();
      if (promise && typeof promise.catch === "function") {
        promise.catch(() => {
          setPlaying(false);
        });
      }
    } else if (!v.paused) {
      v.pause();
    }
  }, []);

  useEffect(() => {
    const v = videoRef.current;
    if (!v) return;
    v.muted = true;
    const onPlay = () => setPlaying(true);
    const onPause = () => setPlaying(false);
    v.addEventListener("play", onPlay);
    v.addEventListener("pause", onPause);
    setPlaying(!v.paused);
    return () => {
      v.removeEventListener("play", onPlay);
      v.removeEventListener("pause", onPause);
    };
  }, []);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    reducedMotionRef.current = mq.matches;
    const onChange = (e: MediaQueryListEvent) => {
      reducedMotionRef.current = e.matches;
      syncPlayback();
    };
    if (typeof mq.addEventListener === "function") {
      mq.addEventListener("change", onChange);
      return () => mq.removeEventListener("change", onChange);
    }
    mq.addListener(onChange);
    return () => mq.removeListener(onChange);
  }, [syncPlayback]);

  useEffect(() => {
    const el = wrapRef.current;
    if (!el || typeof IntersectionObserver === "undefined") {
      inViewRef.current = true;
      syncPlayback();
      return;
    }
    const observer = new IntersectionObserver(
      (entries) => {
        const entry = entries[0];
        if (!entry) return;
        inViewRef.current = entry.isIntersecting;
        syncPlayback();
      },
      { rootMargin: "200px 0px", threshold: 0.15 }
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [syncPlayback]);

  useEffect(() => {
    syncPlayback();
  }, [active, syncPlayback]);

  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    userPausedRef.current = false;
    const v = videoRef.current;
    if (!v) return;
    v.muted = true;
    const promise = v.play();
    if (promise && typeof promise.catch === "function") {
      promise.catch(() => setPlaying(false));
    }
  }, [playNonce]);

  const togglePlay = () => {
    const v = videoRef.current;
    if (!v) return;
    if (v.paused) {
      userPausedRef.current = false;
      v.muted = true;
      const promise = v.play();
      if (promise && typeof promise.catch === "function") {
        promise.catch(() => setPlaying(false));
      }
    } else {
      userPausedRef.current = true;
      v.pause();
    }
  };

  return (
    <div ref={wrapRef} className={className ? `lazy-video ${className}` : "lazy-video"}>
      <video
        ref={videoRef}
        className="lazy-video-el"
        src={src}
        poster={poster}
        width={width}
        height={height}
        autoPlay={eager}
        loop
        muted
        playsInline
        preload={eager ? "auto" : "metadata"}
        aria-label={ariaLabel}
      />
      {showControls && (
        <button
          type="button"
          className="lazy-video-toggle"
          onClick={togglePlay}
          tabIndex={active ? 0 : -1}
          aria-label={playing ? `Pause: ${ariaLabel}` : `Play: ${ariaLabel}`}
          title={playing ? "Pause" : "Play"}
        >
          {playing ? <IconPause size={11} /> : <IconPlay size={11} />}
        </button>
      )}
    </div>
  );
}
