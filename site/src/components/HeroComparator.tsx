import { useCallback, useEffect, useId, useRef, useState, type KeyboardEvent } from "react";
import { HERO_SLIDES, type HeroSlide } from "../data/siteData";
import { useStore } from "../lib/store";
import { LazyVideo } from "./LazyVideo";

const SLIDE_DURATION_MS = 4500;

function formatSlideCopy(slide: HeroSlide): { label: string; tag: string; caption: string } {
  let label = slide.label;
  let tag = slide.tag;
  let caption = slide.caption;

  if (slide.id === "native-ui") {
    if (/prototype/i.test(tag)) tag = "Vanilla 26.1.2";
    caption = caption
      .replace(/;\s*inspector microsecond timings are static layout placeholders\.?/i, ".")
      .replace(/\s*static layout fixtures[^.]*\.?/i, "")
      .trim();
    if (slide.src.includes("standalone-showcase-") && !/static|sample/i.test(caption)) {
      caption = `${caption.replace(/\.?$/, ".")} Static sample timings shown in the inspector.`;
    }
  } else if (slide.id === "laserio") {
    if (/prototype/i.test(label)) label = "LaserIO 3D beams";
    if (/prototype/i.test(tag)) tag = "Preview clip";
  }

  return { label, tag, caption };
}

const RESOLVED_SLIDES = HERO_SLIDES.map((slide) => ({
  ...slide,
  ...formatSlideCopy(slide),
}));

export function HeroComparator() {
  const uid = useId();
  const { playNonce } = useStore();
  const shellRef = useRef<HTMLDivElement | null>(null);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const fillRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const lastNonceRef = useRef(playNonce);
  const hoveredRef = useRef(false);
  const focusedRef = useRef(false);
  const hiddenRef = useRef(false);
  const elapsedRef = useRef(0);
  const lastTickRef = useRef<number | null>(null);
  const [activeIdx, setActiveIdx] = useState(0);
  const [activatedIds, setActivatedIds] = useState<Record<string, boolean>>({});
  const [reducedMotion, setReducedMotion] = useState(false);

  const selectSlide = useCallback((idx: number) => {
    elapsedRef.current = 0;
    lastTickRef.current = null;
    setActiveIdx(idx);
  }, []);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    setReducedMotion(mq.matches);
    const onChange = (e: MediaQueryListEvent) => setReducedMotion(e.matches);
    if (typeof mq.addEventListener === "function") {
      mq.addEventListener("change", onChange);
      return () => mq.removeEventListener("change", onChange);
    }
    mq.addListener(onChange);
    return () => mq.removeListener(onChange);
  }, []);

  useEffect(() => {
    const slide = HERO_SLIDES[activeIdx];
    if (!slide?.videoSrc) return;
    setActivatedIds((prev) => (prev[slide.id] ? prev : { ...prev, [slide.id]: true }));
  }, [activeIdx]);

  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    shellRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [playNonce]);

  useEffect(() => {
    for (let i = 0; i < HERO_SLIDES.length; i++) {
      const el = fillRefs.current[i];
      if (!el) continue;
      el.style.transform = i === activeIdx ? (reducedMotion ? "scaleX(1)" : "scaleX(0)") : "scaleX(0)";
    }

    if (reducedMotion || HERO_SLIDES.length <= 1) return;

    elapsedRef.current = 0;
    lastTickRef.current = null;
    let rafId = 0;
    let cancelled = false;

    const onVis = () => {
      hiddenRef.current = document.visibilityState === "hidden";
      if (hiddenRef.current) lastTickRef.current = null;
    };
    hiddenRef.current = typeof document !== "undefined" && document.visibilityState === "hidden";
    document.addEventListener("visibilitychange", onVis);

    const step = (now: number) => {
      if (cancelled) return;
      const paused = hoveredRef.current || focusedRef.current || hiddenRef.current;
      if (paused) {
        lastTickRef.current = null;
      } else {
        if (lastTickRef.current !== null) {
          elapsedRef.current += Math.min(now - lastTickRef.current, 100);
        }
        lastTickRef.current = now;
        const progress = Math.min(1, elapsedRef.current / SLIDE_DURATION_MS);
        const fill = fillRefs.current[activeIdx];
        if (fill) {
          fill.style.transform = `scaleX(${progress.toFixed(4)})`;
        }
        if (elapsedRef.current >= SLIDE_DURATION_MS) {
          elapsedRef.current = 0;
          lastTickRef.current = null;
          setActiveIdx((cur) => (cur + 1) % HERO_SLIDES.length);
          return;
        }
      }
      rafId = window.requestAnimationFrame(step);
    };

    rafId = window.requestAnimationFrame(step);
    return () => {
      cancelled = true;
      window.cancelAnimationFrame(rafId);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [activeIdx, reducedMotion]);

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % HERO_SLIDES.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + HERO_SLIDES.length) % HERO_SLIDES.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = HERO_SLIDES.length - 1;
    if (next !== null) {
      e.preventDefault();
      selectSlide(next);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div
      ref={shellRef}
      className="stage-shell hero-stage-shell"
      id="demo"
      onMouseEnter={() => {
        hoveredRef.current = true;
      }}
      onMouseLeave={() => {
        hoveredRef.current = false;
      }}
      onFocusCapture={() => {
        focusedRef.current = true;
      }}
      onBlurCapture={(e) => {
        if (!shellRef.current?.contains(e.relatedTarget as Node | null)) {
          focusedRef.current = false;
        }
      }}
    >
      <div className="stage-frame hero-stage-frame">
        <div className="media-stack">
          {HERO_SLIDES.map((slide, idx) => {
            const isActive = idx === activeIdx;
            const mountVideo = Boolean(slide.videoSrc && activatedIds[slide.id]);
            return (
              <div
                key={slide.id}
                id={`${uid}-slide-${slide.id}`}
                role="tabpanel"
                aria-labelledby={`${uid}-tab-${slide.id}`}
                className={`media-layer ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                <img
                  className="stage-media"
                  src={slide.src}
                  alt={slide.alt}
                  width={1280}
                  height={720}
                  loading="eager"
                  fetchPriority={idx === 0 ? "high" : "low"}
                  decoding={idx === 0 ? "sync" : "async"}
                />
                {mountVideo && slide.videoSrc && (
                  <LazyVideo
                    className="stage-media"
                    src={slide.videoSrc}
                    mp4Src={slide.videoMp4Src}
                    poster={slide.src}
                    width={1280}
                    height={720}
                    eager={isActive}
                    active={isActive}
                    ariaLabel={slide.alt}
                  />
                )}
              </div>
            );
          })}
        </div>
      </div>

      <div className="hero-chapters" role="tablist" aria-label="Standalone capture previews">
        {RESOLVED_SLIDES.map((slide, idx) => {
          const isActive = idx === activeIdx;
          return (
            <button
              key={slide.id}
              ref={(el) => {
                tabRefs.current[idx] = el;
              }}
              id={`${uid}-tab-${slide.id}`}
              type="button"
              role="tab"
              tabIndex={isActive ? 0 : -1}
              className="hero-chapter"
              aria-selected={isActive}
              aria-controls={`${uid}-slide-${slide.id}`}
              data-active={isActive || undefined}
              onClick={() => selectSlide(idx)}
              onKeyDown={(e) => onTabKeyDown(e, idx)}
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
                <span className="hero-chapter-label">{slide.label}</span>
                <span className="hero-chapter-time mono">{slide.tag}</span>
              </span>
            </button>
          );
        })}
      </div>

      <div className="hero-caption-stack" aria-live="off">
        {RESOLVED_SLIDES.map((slide, idx) => {
          const isActive = idx === activeIdx;
          return (
            <p
              key={slide.id}
              className={`hero-caption ${isActive ? "" : "is-hidden"}`}
              aria-hidden={!isActive || undefined}
            >
              {slide.caption}
            </p>
          );
        })}
      </div>
    </div>
  );
}
