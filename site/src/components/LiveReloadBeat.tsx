import { useMemo, useState } from "react";
import { SLASH_CODE_CRIMSON_LINES, SLASH_CODE_ICE_LINES } from "../data/siteData";
import { highlightBlood } from "../lib/highlight";
import { LazyVideo } from "./LazyVideo";

type SlashTone = "crimson" | "ice";

const CHANGED_LINE_INDEX = 2;

function highlightLines(lines: readonly string[]): string[] {
  return lines.map((line) => (line.length > 0 ? highlightBlood(line) : " "));
}

export function LiveReloadBeat() {
  const [tone, setTone] = useState<SlashTone>("crimson");

  const crimsonHtml = useMemo(() => highlightLines(SLASH_CODE_CRIMSON_LINES), []);
  const iceHtml = useMemo(() => highlightLines(SLASH_CODE_ICE_LINES), []);

  return (
    <div className="reload-split">
      <div className="code-wrap reload-code">
        <div className="code-bar">
          <span className="code-lang">ember/slash.blood</span>
          <div className="reload-switch" role="tablist" aria-label="Edit slash color constant">
            <button
              type="button"
              role="tab"
              className="reload-tab is-crimson"
              aria-selected={tone === "crimson"}
              data-active={tone === "crimson"}
              title="Set SLASH_COLOR to 0xDC1F3AFFu32"
              onClick={() => setTone("crimson")}
            >
              <i className="reload-dot is-crimson" aria-hidden="true" />
              <span>Crimson</span>
            </button>
            <button
              type="button"
              role="tab"
              className="reload-tab is-ice"
              aria-selected={tone === "ice"}
              data-active={tone === "ice"}
              title="Set SLASH_COLOR to 0x38BDF8FFu32"
              onClick={() => setTone("ice")}
            >
              <i className="reload-dot is-ice" aria-hidden="true" />
              <span>Ice blue</span>
            </button>
          </div>
        </div>

        <div className="code-stack reload-stack">
          <pre
            className={`code-pre ${tone === "crimson" ? "" : "is-hidden"}`}
            aria-hidden={tone !== "crimson" || undefined}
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
            className={`code-pre ${tone === "ice" ? "" : "is-hidden"}`}
            aria-hidden={tone !== "ice" || undefined}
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

        <p className="reload-foot tnum">292 ms live reload · Fabric and NeoForge require a restart</p>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            className={`media-layer ${tone === "crimson" ? "" : "is-hidden"}`}
            aria-hidden={tone !== "crimson" || undefined}
          >
            <LazyVideo
              src="/media/reload-crimson.webm"
              poster="/media/reload-crimson-poster.webp"
              width={1280}
              height={720}
              active={tone === "crimson"}
              ariaLabel="Ember Blade crimson slash burst after saving"
            />
          </div>
          <div
            className={`media-layer ${tone === "ice" ? "" : "is-hidden"}`}
            aria-hidden={tone !== "ice" || undefined}
          >
            <LazyVideo
              src="/media/reload-ice.webm"
              poster="/media/reload-ice-poster.webp"
              width={1280}
              height={720}
              active={tone === "ice"}
              ariaLabel="Ember Blade ice blue slash burst after saving"
            />
          </div>
        </div>
      </div>
    </div>
  );
}
