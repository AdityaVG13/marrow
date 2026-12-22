import { useEffect, useRef, useState, type KeyboardEvent } from "react";
import { HERO_SLIDES } from "../data/siteData";
import { useStore } from "../lib/store";

export function HeroComparator() {
  const { playNonce } = useStore();
  const shellRef = useRef<HTMLDivElement | null>(null);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const lastNonceRef = useRef(playNonce);
  const [activeIdx, setActiveIdx] = useState(0);

  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    shellRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [playNonce]);

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % HERO_SLIDES.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + HERO_SLIDES.length) % HERO_SLIDES.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = HERO_SLIDES.length - 1;
    if (next !== null) {
      e.preventDefault();
      setActiveIdx(next);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div ref={shellRef} className="stage-shell hero-stage-shell" id="demo">
      <div className="stage-frame hero-stage-frame">
        <div className="media-stack">
          {HERO_SLIDES.map((slide, idx) => {
            const isActive = idx === activeIdx;
            return (
              <div
                key={slide.id}
                className={`media-layer ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                <img
                  className="stage-media"
                  src={slide.src}
                  alt={slide.alt}
                  width={1280}
                  height={720}
                  loading={idx === 0 ? "eager" : "lazy"}
                  fetchPriority={idx === 0 ? "high" : undefined}
                  decoding={idx === 0 ? "sync" : "async"}
                />
              </div>
            );
          })}
        </div>
      </div>

      <div className="hero-chapters" role="tablist" aria-label="Standalone capture previews">
        {HERO_SLIDES.map((slide, idx) => {
          const isActive = idx === activeIdx;
          return (
            <button
              key={slide.id}
              ref={(el) => {
                tabRefs.current[idx] = el;
              }}
              type="button"
              role="tab"
              tabIndex={isActive ? 0 : -1}
              className="hero-chapter"
              aria-selected={isActive}
              data-active={isActive || undefined}
              onClick={() => setActiveIdx(idx)}
              onKeyDown={(e) => onTabKeyDown(e, idx)}
            >
              <span className="hero-chapter-track" aria-hidden="true">
                <span className="hero-chapter-fill" />
              </span>
              <span className="hero-chapter-row">
                <span className="hero-chapter-label">{slide.label}</span>
                <span className="hero-chapter-time mono">{slide.tag}</span>
              </span>
            </button>
          );
        })}
      </div>

      <div className="hero-caption-stack" aria-live="polite">
        {HERO_SLIDES.map((slide, idx) => {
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