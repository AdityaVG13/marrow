import { useId, useRef, useState, type KeyboardEvent } from "react";
import { GAMEPLAY_SWIPE_PAIRS, type GameplaySwipePair } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { SplitCompare, type SplitMedia } from "./SplitCompare";

interface PreparedSwipePair {
  pair: GameplaySwipePair;
  left: SplitMedia;
  right: SplitMedia;
}

const PREPARED_PAIRS: readonly PreparedSwipePair[] = GAMEPLAY_SWIPE_PAIRS.map((pair) => ({
  pair,
  left: { src: pair.leftSrc, alt: pair.leftAlt },
  right: { src: pair.rightSrc, alt: pair.rightAlt },
}));

export function GameplaySwipesBeat() {
  const baseId = useId();
  const [activeId, setActiveId] = useState<string>(PREPARED_PAIRS[0]?.pair.id ?? "");
  const [split, setSplit] = useState<number>(50);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const activeEntry = PREPARED_PAIRS.find((entry) => entry.pair.id === activeId) ?? PREPARED_PAIRS[0];
  if (!activeEntry) return null;

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % PREPARED_PAIRS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + PREPARED_PAIRS.length) % PREPARED_PAIRS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = PREPARED_PAIRS.length - 1;
    if (next !== null) {
      e.preventDefault();
      setActiveId(PREPARED_PAIRS[next].pair.id);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell gameplay-swipes-stage">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="Gameplay systems side by side">
          {PREPARED_PAIRS.map(({ pair }, idx) => {
            const isActive = pair.id === activeEntry.pair.id;
            return (
              <button
                key={pair.id}
                ref={(el) => {
                  tabRefs.current[idx] = el;
                }}
                id={`${baseId}-tab-${pair.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={isActive ? 0 : -1}
                aria-selected={isActive}
                aria-controls={`${baseId}-panel-${pair.id}`}
                data-active={isActive}
                onClick={() => setActiveId(pair.id)}
                onKeyDown={(e) => onTabKeyDown(e, idx)}
              >
                {pair.label}
              </button>
            );
          })}
        </div>

        <div className="stage-bar-cap mono">
          {PREPARED_PAIRS.map(({ pair }) => {
            const isActive = pair.id === activeEntry.pair.id;
            return (
              <span
                key={pair.id}
                className={isActive ? "" : "is-hidden"}
                aria-hidden={!isActive || undefined}
              >
                {pair.packages.join(" · ")}
              </span>
            );
          })}
        </div>
      </div>

      <div className="stage-frame is-compare">
        <div className="media-stack">
          {PREPARED_PAIRS.map(({ pair, left, right }) => {
            const isActive = pair.id === activeEntry.pair.id;
            return (
              <div
                key={pair.id}
                id={`${baseId}-panel-${pair.id}`}
                role="tabpanel"
                aria-labelledby={`${baseId}-tab-${pair.id}`}
                className={`media-layer ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                <SplitCompare
                  active={isActive}
                  split={split}
                  onSplitChange={setSplit}
                  left={left}
                  right={right}
                  leftLabel={pair.leftLabel}
                  rightLabel={pair.rightLabel}
                  width={1280}
                  height={720}
                  ariaLabel={`Compare ${pair.leftLabel} and ${pair.rightLabel}. Drag or press arrow keys.`}
                />
              </div>
            );
          })}
        </div>
      </div>

      <div
        className="stage-foot gameplay-foot"
        style={{
          display: "flex",
          alignItems: "baseline",
          justifyContent: "space-between",
          gap: "10px 24px",
          flexWrap: "wrap",
          marginTop: "10px",
        }}
      >
        <div
          className="hero-caption-stack"
          style={{ marginTop: 0, flex: "1 1 320px", minWidth: 0 }}
          aria-live="off"
        >
          {PREPARED_PAIRS.map(({ pair }) => {
            const isActive = pair.id === activeEntry.pair.id;
            return (
              <p
                key={pair.id}
                className={`hero-caption ${isActive ? "" : "is-hidden"}`}
                style={{ maxWidth: "62ch" }}
                aria-hidden={!isActive || undefined}
              >
                {pair.caption}
              </p>
            );
          })}
        </div>

        <Link
          href={`/docs/${activeEntry.pair.guideSlug}`}
          className="text-link gameplay-guide-link"
          style={{ fontSize: "13px", whiteSpace: "nowrap", flexShrink: 0 }}
        >
          <span>{activeEntry.pair.guideLabel}</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}
