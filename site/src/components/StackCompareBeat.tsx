import { Fragment } from "react";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";

const LEGACY_STEPS = ["Vanilla", "Loader", "Mixin", "300 nested JARs"] as const;
const MARROW_STEPS = ["Vanilla", "marrow", "One signed .clot"] as const;
const ERAS = ["1.7.10", "1.21.1", "26.1.2"] as const;

export function StackCompareBeat() {
  return (
    <div className="stack-wrap">
      <div className="stack-diagram" role="region" aria-label="Legacy loader stack compared with Marrow">
        <div className="stack-row is-legacy">
          <span className="stack-label">Legacy stack</span>
          <ol className="stack-chain" aria-label="Legacy launch layers">
            {LEGACY_STEPS.map((step, i) => (
              <Fragment key={step}>
                {i > 0 && (
                  <li className="stack-arrow" aria-hidden="true">
                    <IconArrowRight size={12} />
                  </li>
                )}
                <li className="stack-node">{step}</li>
              </Fragment>
            ))}
          </ol>
          <span className="stack-metric tnum">45–96 s launch</span>
        </div>

        <div className="stack-row is-marrow">
          <span className="stack-label">Marrow</span>
          <ol className="stack-chain" aria-label="Marrow launch layers">
            {MARROW_STEPS.map((step, i) => (
              <Fragment key={step}>
                {i > 0 && (
                  <li className="stack-arrow" aria-hidden="true">
                    <IconArrowRight size={12} />
                  </li>
                )}
                <li className={i === MARROW_STEPS.length - 1 ? "stack-node is-peak" : "stack-node"}>
                  {step}
                </li>
              </Fragment>
            ))}
          </ol>
          <span className="stack-metric is-strong tnum">
            <i className="stack-metric-dot" aria-hidden="true" />
            <span>0.57 ms fuse</span>
          </span>
        </div>
      </div>

      <div className="stack-foot">
        <span className="stack-eras mono tnum" aria-label="Supported Minecraft eras">
          {ERAS.map((era, i) => (
            <Fragment key={era}>
              {i > 0 && (
                <span className="stack-sep" aria-hidden="true">
                  ·
                </span>
              )}
              <span>{era}</span>
            </Fragment>
          ))}
        </span>
        <Link href="/playground" className="text-link">
          <span>Inspect a .clot</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}
