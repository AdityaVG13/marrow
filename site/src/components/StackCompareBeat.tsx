import { Fragment } from "react";
import { PIPELINE_METRICS } from "../data/benchmarks";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";

const LEGACY_STEPS = ["Vanilla", "Loader", "Mixin", "300 nested JARs"] as const;
const MARROW_STEPS = ["Vanilla", "marrow-agent", "BLAKE3-verified .clot"] as const;

const ERAS = [
  { version: "1.21.1", status: "Live", tone: "ok" },
  { version: "26.1.2", status: "Live", tone: "ok" },
  { version: "1.7.10", status: "10/10 cold-start verified · parity in progress", tone: "ok" },
] as const;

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
          <span className="stack-metric">Runtime bytecode patching</span>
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
          <span className="stack-metric is-strong">
            <i className="stack-metric-dot" aria-hidden="true" />
            <span>Unkeyed BLAKE3-256 check</span>
          </span>
        </div>

        <p className="stack-note tnum">
          <strong className="stack-note-lead">Offline packing vs. game launch:</strong>{" "}
          <code className="inline-code">marrow fuse</code> packs manifests, dependency order, and static assets
          offline ({PIPELINE_METRICS.fuseColdMs.toFixed(3)} ms median across {PIPELINE_METRICS.modCount} synthetic
          manifests). It does not compile code, start a JVM, or replace Minecraft's full startup time.
        </p>
      </div>

      <div className="stack-foot">
        <ul className="stack-era-list" aria-label="Minecraft version status">
          {ERAS.map((era) => (
            <li key={era.version} className="stack-era-item">
              <i className={`stack-era-dot is-${era.tone}`} aria-hidden="true" />
              <span className="mono tnum stack-era-ver">{era.version}</span>
              <span className="stack-era-status">{era.status}</span>
            </li>
          ))}
        </ul>
        <Link href="/playground" className="text-link">
          <span>Inspect a .clot</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}