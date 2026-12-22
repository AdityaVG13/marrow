import { useMemo, useState } from "react";
import { PIPELINE_METRICS } from "../data/benchmarks";
import { SLASH_CODE_CRIMSON_LINES, SLASH_CODE_ICE_LINES } from "../data/siteData";
import { highlightBlood } from "../lib/highlight";

type SlashTone = "crimson" | "ice";

const CHANGED_LINE_INDEX = 3;

const PIPELINE_STEPS = [
  {
    num: "01",
    title: "Watch sources",
    detail: "marrow dev hashes .blood files on a 200 ms default poll loop.",
  },
  {
    num: "02",
    title: "Build dev library",
    detail: `blood build --dev --cdylib (${PIPELINE_METRICS.dllIncrementalSpikeMs} ms compile-only prototype spike).`,
  },
  {
    num: "03",
    title: "Shadow copy",
    detail: "Loads the fresh binary path; prior handles retire safely on Windows.",
  },
  {
    num: "04",
    title: "Swap mod slot",
    detail: "POST /act sends mod_reload over localhost to swap hooks on slot 0.",
  },
] as const;

function highlightLines(lines: readonly string[]): string[] {
  return lines.map((line) => (line.length > 0 ? highlightBlood(line) : " "));
}

export function LiveReloadBeat() {
  const [tone, setTone] = useState<SlashTone>("crimson");

  const crimsonHtml = useMemo(() => highlightLines(SLASH_CODE_CRIMSON_LINES), []);
  const iceHtml = useMemo(() => highlightLines(SLASH_CODE_ICE_LINES), []);

  const isCrimson = tone === "crimson";
  const hexValue = isCrimson ? "0xDC1F3AFFu32" : "0x38BDF8FFu32";

  return (
    <div className="reload-split">
      <div className="code-wrap reload-code">
        <div className="code-bar">
          <span className="code-lang">examples/ember/blade.blood</span>
          <div className="reload-switch" role="tablist" aria-label="Toggle slash color constant">
            <button
              type="button"
              role="tab"
              className="reload-tab is-crimson"
              aria-selected={isCrimson}
              data-active={isCrimson}
              title="Set DEFAULT_SLASH_RGBA to 0xDC1F3AFFu32"
              onClick={() => setTone("crimson")}
            >
              <i className="reload-dot is-crimson" aria-hidden="true" />
              <span>Crimson</span>
            </button>
            <button
              type="button"
              role="tab"
              className="reload-tab is-ice"
              aria-selected={!isCrimson}
              data-active={!isCrimson}
              title="Set DEFAULT_SLASH_RGBA to 0x38BDF8FFu32"
              onClick={() => setTone("ice")}
            >
              <i className="reload-dot is-ice" aria-hidden="true" />
              <span>Ice blue</span>
            </button>
          </div>
        </div>

        <div className="code-stack reload-stack">
          <pre
            className={`code-pre ${isCrimson ? "" : "is-hidden"}`}
            aria-hidden={!isCrimson || undefined}
          >
            <code>
              {crimsonHtml.map((html, idx) => (
                <span
                  key={idx}
                  className={idx === CHANGED_LINE_INDEX ? "code-line is-diff is-crimson" : "code-line"}
                  dangerouslySetInnerHTML={{ __html: html }}
                />
              ))}
            </code>
          </pre>
          <pre
            className={`code-pre ${!isCrimson ? "" : "is-hidden"}`}
            aria-hidden={isCrimson || undefined}
          >
            <code>
              {iceHtml.map((html, idx) => (
                <span
                  key={idx}
                  className={idx === CHANGED_LINE_INDEX ? "code-line is-diff is-ice" : "code-line"}
                  dangerouslySetInnerHTML={{ __html: html }}
                />
              ))}
            </code>
          </pre>
        </div>

        <p className="reload-foot tnum">
          {PIPELINE_METRICS.dllIncrementalSpikeMs} ms compile-only prototype spike · Live E2E reload benchmark in progress
        </p>
      </div>

      <div className="reload-pipe" role="region" aria-label="Live-reload pipeline">
        <div className="code-bar">
          <span className="code-lang">marrow dev examples/ember</span>
          <span className="reload-pipe-tag">Architecture flow</span>
        </div>

        <ol className="reload-steps">
          {PIPELINE_STEPS.map((step) => (
            <li key={step.num} className="reload-step">
              <span className="reload-step-num mono tnum" aria-hidden="true">
                {step.num}
              </span>
              <div className="reload-step-body">
                <strong className="reload-step-title">{step.title}</strong>
                <p className="reload-step-detail">{step.detail}</p>
              </div>
            </li>
          ))}
        </ol>

        <div className="reload-payload">
          <span className="reload-payload-row mono">
            <i className={`reload-dot ${isCrimson ? "is-crimson" : "is-ice"}`} aria-hidden="true" />
            <span className="reload-payload-key">DEFAULT_SLASH_RGBA</span>
            <span className="reload-payload-val">{hexValue}</span>
          </span>
          <span className="reload-payload-cmd mono">
            {"POST /act {\"type\":\"mod_reload\",\"slot\":0}"}
          </span>
        </div>

        <p className="reload-foot">
          Live in-game reload capture lands once the dynamic loader cutover completes.
        </p>
      </div>
    </div>
  );
}