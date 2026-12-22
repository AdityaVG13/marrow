import { Fragment, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type ReactNode } from "react";
import {
  COMING_FROM_CATEGORIES,
  COMING_FROM_ECOSYSTEMS,
  ROSETTA_CONCEPTS,
  ROSETTA_EXAMPLES,
  type ComingFromEcosystem,
  type ComingFromTab,
} from "../data/comingFromMatrix";
import { Link } from "../lib/router";
import { IconArrowRight, IconSearch } from "./Icons";
import { Keycap } from "./Primitives";
import "../styles/coming-from.css";

const ROSETTA_PREVIEW_LIMIT = 10;

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}

function highlightMatch(text: string, query: string): ReactNode {
  const q = query.trim();
  if (!q) return text;
  const parts = text.split(new RegExp(`(${escapeRegExp(q)})`, "gi"));
  if (parts.length === 1) return text;
  return parts.map((part, i) =>
    part.toLowerCase() === q.toLowerCase() ? (
      <mark key={i} className="cf-mark">
        {part}
      </mark>
    ) : (
      <Fragment key={i}>{part}</Fragment>
    )
  );
}

function statusKind(status: string): "live" | "wip" | "neutral" {
  const lower = status.toLowerCase();
  if (lower.includes("wip") || lower.includes("active build")) return "wip";
  if (lower.includes("live")) return "live";
  return "neutral";
}

function matchesEcosystem(eco: ComingFromEcosystem, q: string, matchedSlugs: Set<string>): boolean {
  if (matchedSlugs.has(eco.slug)) return true;
  return (
    eco.name.toLowerCase().includes(q) ||
    eco.tagline.toLowerCase().includes(q) ||
    eco.category.toLowerCase().includes(q) ||
    eco.replaces.toLowerCase().includes(q) ||
    eco.marrowEquivalent.toLowerCase().includes(q) ||
    eco.mcEras.toLowerCase().includes(q) ||
    eco.status.toLowerCase().includes(q)
  );
}

const TAB_COUNTS: Record<ComingFromTab, number> = {
  All: COMING_FROM_ECOSYSTEMS.length,
  Loaders: COMING_FROM_ECOSYSTEMS.filter((e) => e.category === "Loaders").length,
  "UI & Content": COMING_FROM_ECOSYSTEMS.filter((e) => e.category === "UI & Content").length,
  "Rendering & Perf": COMING_FROM_ECOSYSTEMS.filter((e) => e.category === "Rendering & Perf").length,
  "Servers & APIs": COMING_FROM_ECOSYSTEMS.filter((e) => e.category === "Servers & APIs").length,
};

/** Interactive 16-ecosystem migration hub and concept Rosetta translator. */
export function ComingFromHub() {
  const [activeTab, setActiveTab] = useState<ComingFromTab>("All");
  const [query, setQuery] = useState("");
  const [showAllRosetta, setShowAllRosetta] = useState(false);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const titleId = useId();
  const inputId = useId();
  const panelId = useId();

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const typing =
        target !== null &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable);
      if (!typing && !e.ctrlKey && !e.metaKey && !e.altKey && e.key === "/") {
        e.preventDefault();
        inputRef.current?.focus();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const trimmed = query.trim();
  const normalized = trimmed.toLowerCase();
  const hasQuery = normalized.length > 0;

  const rosettaMatches = useMemo(() => {
    if (!hasQuery) return [];
    const exactOrPrefix: typeof ROSETTA_CONCEPTS[number][] = [];
    const substring: typeof ROSETTA_CONCEPTS[number][] = [];
    for (const item of ROSETTA_CONCEPTS) {
      const fromLower = item.from.toLowerCase();
      if (fromLower.startsWith(normalized)) {
        exactOrPrefix.push(item);
      } else if (
        fromLower.includes(normalized) ||
        item.to.toLowerCase().includes(normalized) ||
        item.ecosystem.toLowerCase().includes(normalized) ||
        item.pkg.toLowerCase().includes(normalized)
      ) {
        substring.push(item);
      }
    }
    return [...exactOrPrefix, ...substring];
  }, [hasQuery, normalized]);

  const rosettaSlugs = useMemo(() => new Set(rosettaMatches.map((r) => r.slug)), [rosettaMatches]);

  const visibleRosetta = showAllRosetta
    ? rosettaMatches
    : rosettaMatches.slice(0, ROSETTA_PREVIEW_LIMIT);

  const queryMatchedEcosystems = useMemo(() => {
    if (!hasQuery) return COMING_FROM_ECOSYSTEMS;
    return COMING_FROM_ECOSYSTEMS.filter((eco) => matchesEcosystem(eco, normalized, rosettaSlugs));
  }, [hasQuery, normalized, rosettaSlugs]);

  const visibleEcosystems = useMemo(() => {
    if (activeTab === "All") return queryMatchedEcosystems;
    return queryMatchedEcosystems.filter((eco) => eco.category === activeTab);
  }, [activeTab, queryMatchedEcosystems]);

  const handleQueryChange = (next: string) => {
    setQuery(next);
    setShowAllRosetta(false);
  };

  const handleInputKeyDown = (e: ReactKeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Escape") {
      if (query.length > 0) {
        e.preventDefault();
        handleQueryChange("");
      } else {
        inputRef.current?.blur();
      }
    }
  };

  const applyExample = (example: string) => {
    handleQueryChange(example);
    inputRef.current?.focus();
  };

  return (
    <section className="cf-hub" aria-labelledby={titleId}>
      <header className="cf-hero">
        <div className="cf-eyebrow">
          <span>Coming from</span>
          <span className="cf-sep" aria-hidden="true">·</span>
          <span className="tnum">{COMING_FROM_ECOSYSTEMS.length} guides</span>
          <span className="cf-sep" aria-hidden="true">·</span>
          <span className="tnum">{ROSETTA_CONCEPTS.length} concepts</span>
        </div>
        <h1 id={titleId} className="cf-title">
          Translate your Minecraft stack to Marrow
        </h1>
        <p className="cf-lead">
          Look up any loader, mixin, UI, or shader API to jump straight to its Blood package and migration guide.
        </p>

        <div className="cf-rosetta">
          <label htmlFor={inputId} className="cf-sr-only">
            Translate a concept
          </label>
          <div className="cf-search-wrap">
            <IconSearch size={14} className="cf-search-icon" />
            <input
              ref={inputRef}
              id={inputId}
              type="search"
              className="cf-search-input"
              value={query}
              onChange={(e) => handleQueryChange(e.target.value)}
              onKeyDown={handleInputKeyDown}
              placeholder="Translate a concept (DeferredRegister, @Mixin, BlockEntity, JavaPlugin...)"
              autoComplete="off"
              spellCheck={false}
              aria-label="Translate a concept"
            />
            {hasQuery ? (
              <button
                type="button"
                className="cf-clear-btn"
                onClick={() => {
                  handleQueryChange("");
                  inputRef.current?.focus();
                }}
              >
                Clear
              </button>
            ) : (
              <span className="cf-search-kbd" aria-hidden="true">
                <Keycap>/</Keycap>
              </span>
            )}
          </div>

          {hasQuery ? (
            <div className="cf-rosetta-results" aria-live="polite">
              <div className="cf-rosetta-head">
                <span className="cf-rosetta-count tnum">
                  {rosettaMatches.length === 1
                    ? "1 concept match"
                    : `${rosettaMatches.length} concept matches`}
                </span>
                {rosettaMatches.length > ROSETTA_PREVIEW_LIMIT && (
                  <button
                    type="button"
                    className="cf-inline-action"
                    onClick={() => setShowAllRosetta((v) => !v)}
                  >
                    {showAllRosetta
                      ? `Show top ${ROSETTA_PREVIEW_LIMIT}`
                      : `Show all ${rosettaMatches.length}`}
                  </button>
                )}
              </div>

              {visibleRosetta.length > 0 ? (
                <ul className="cf-rosetta-list">
                  {visibleRosetta.map((item) => (
                    <li key={`${item.slug}:${item.from}`}>
                      <Link href={`/docs/${item.slug}/`} className="cf-rosetta-row">
                        <span className="cf-rosetta-from mono">
                          {highlightMatch(item.from, trimmed)}
                        </span>
                        <span className="cf-rosetta-arrow" aria-hidden="true">
                          →
                        </span>
                        <span className="cf-rosetta-to mono">
                          {highlightMatch(item.to, trimmed)}
                        </span>
                        <span className="cf-rosetta-meta">
                          <span>{item.ecosystem}</span>
                          <span className="cf-sep" aria-hidden="true">·</span>
                          <span className="mono">{item.pkg}</span>
                        </span>
                        <IconArrowRight size={12} className="cf-row-chevron" />
                      </Link>
                    </li>
                  ))}
                </ul>
              ) : (
                <p className="cf-rosetta-empty">
                  No direct concept match for "{trimmed}".
                </p>
              )}
            </div>
          ) : (
            <div className="cf-examples" aria-label="Example concepts">
              <span className="cf-examples-lbl">Try</span>
              {ROSETTA_EXAMPLES.map((example) => (
                <button
                  key={example}
                  type="button"
                  className="cf-example-btn mono"
                  onClick={() => applyExample(example)}
                >
                  {example}
                </button>
              ))}
            </div>
          )}
        </div>
      </header>

      <div className="cf-controls">
        <div className="cf-tabs" role="tablist" aria-label="Ecosystem category">
          {COMING_FROM_CATEGORIES.map((tab) => {
            const active = tab === activeTab;
            return (
              <button
                key={tab}
                type="button"
                role="tab"
                className="cf-tab"
                aria-selected={active}
                aria-controls={panelId}
                data-active={active}
                onClick={() => setActiveTab(tab)}
              >
                <span>{tab}</span>
                <span className="cf-tab-count tnum">{TAB_COUNTS[tab]}</span>
              </button>
            );
          })}
        </div>
        <span className="cf-showing tnum" aria-live="polite">
          {visibleEcosystems.length} of {COMING_FROM_ECOSYSTEMS.length}
        </span>
      </div>

      <div id={panelId} role="tabpanel" className="cf-matrix">
        <div className="cf-matrix-head" aria-hidden="true">
          <span>Ecosystem</span>
          <span>Replaces</span>
          <span>Marrow equivalent</span>
          <span>Eras</span>
          <span />
        </div>

        {visibleEcosystems.length > 0 ? (
          <ul className="cf-rows">
            {visibleEcosystems.map((eco) => {
              const kind = statusKind(eco.status);
              return (
                <li key={eco.slug} className="cf-row-item">
                  <Link href={`/docs/${eco.slug}/`} className="cf-row">
                    <span className="cf-cell cf-cell-eco">
                      <span className="cf-eco-name">{eco.name}</span>
                      <span className="cf-eco-tagline">{eco.tagline}</span>
                      <span className="cf-eco-read tnum">{eco.readMinutes} min read</span>
                    </span>

                    <span className="cf-cell cf-cell-replaces">
                      <span className="cf-cell-lbl">Replaces</span>
                      <span className="cf-mono-val mono">{eco.replaces}</span>
                    </span>

                    <span className="cf-cell cf-cell-marrow">
                      <span className="cf-cell-lbl">Marrow</span>
                      <span className="cf-mono-val cf-mono-strong mono">
                        {eco.marrowEquivalent}
                      </span>
                    </span>

                    <span className="cf-cell cf-cell-eras">
                      <span className="cf-cell-lbl">Eras</span>
                      <span className="cf-eras-val mono tnum" aria-label={eco.mcEras}>
                        {eco.mcEras.split(" · ").map((era) => (
                          <span key={era} className="cf-era-token">
                            {era}
                          </span>
                        ))}
                      </span>
                      <span className="cf-status" data-kind={kind}>
                        <span className="cf-status-dot" aria-hidden="true" />
                        <span>{eco.status}</span>
                      </span>
                    </span>

                    <span className="cf-cell cf-cell-go" aria-hidden="true">
                      <IconArrowRight size={13} className="cf-row-chevron" />
                    </span>
                  </Link>
                </li>
              );
            })}
          </ul>
        ) : (
          <div className="cf-empty">
            <p>
              No guides match "{trimmed}"
              {activeTab !== "All" ? ` in ${activeTab}` : ""}.
            </p>
            <div className="cf-empty-actions">
              {activeTab !== "All" && queryMatchedEcosystems.length > 0 && (
                <button
                  type="button"
                  className="cf-inline-action"
                  onClick={() => setActiveTab("All")}
                >
                  Show all {queryMatchedEcosystems.length} matches
                </button>
              )}
              {hasQuery && (
                <button
                  type="button"
                  className="cf-inline-action"
                  onClick={() => handleQueryChange("")}
                >
                  Clear filter
                </button>
              )}
            </div>
          </div>
        )}
      </div>
    </section>
  );
}
