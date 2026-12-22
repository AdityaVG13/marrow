import { useState } from "react";
import { GAMEPLAY_SWIPE_PAIRS, type GameplaySwipePair } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { SplitCompare } from "./SplitCompare";

function GameplaySwipeRow({ pair }: { pair: GameplaySwipePair }) {
  const [split, setSplit] = useState<number>(50);

  return (
    <article className="gameplay-row">
      <div className="gameplay-row-head">
        <div className="gameplay-row-copy">
          <h3 className="gameplay-row-title">{pair.label}</h3>
          <p className="gameplay-row-desc">{pair.caption}</p>
        </div>
        <Link href={`/docs/${pair.guideSlug}/`} className="text-link gameplay-row-link">
          <span>{pair.guideLabel}</span>
          <IconArrowRight size={13} />
        </Link>
      </div>

      <div className="stage-frame is-compare">
        <SplitCompare
          active
          split={split}
          onSplitChange={setSplit}
          left={{ src: pair.leftSrc, alt: pair.leftAlt }}
          right={{ src: pair.rightSrc, alt: pair.rightAlt }}
          leftLabel={pair.leftLabel}
          rightLabel={pair.rightLabel}
          width={1280}
          height={720}
          ariaLabel={`Compare ${pair.leftLabel} and ${pair.rightLabel}. Drag or press arrow keys.`}
        />
      </div>
    </article>
  );
}

export function GameplaySwipesBeat() {
  return (
    <div className="gameplay-rows">
      {GAMEPLAY_SWIPE_PAIRS.map((pair) => (
        <GameplaySwipeRow key={pair.id} pair={pair} />
      ))}
    </div>
  );
}