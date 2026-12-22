import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { IconChevron, IconMenu, IconSearch } from "../components/Icons";
import { CopyButton, Keycap, StatusTag } from "../components/Primitives";
import { API_ITEMS, API_PACKAGES, type ApiKind } from "../generated/apiDocs";
import { highlightBlood } from "../lib/highlight";
import { useRoute } from "../lib/router";

const DEFAULT_VISIBLE = 120;
const API_ITEM_BY_ID = new Map(API_ITEMS.map((item) => [item.id, item]));

function decodeHashId(rawHash: string): string {
  const fragment = rawHash.startsWith("#") ? rawHash.slice(1) : rawHash;
  if (!fragment) return "";
  try {
    return decodeURIComponent(fragment);
  } catch {
    return "";
  }
}

const KINDS: { id: ApiKind | "all"; label: string }[] = [
  { id: "all", label: "All" },
  { id: "service", label: "Services" },
  { id: "fn", label: "Functions" },
  { id: "struct", label: "Structs" },
  { id: "enum", label: "Enums" },
  { id: "const", label: "Constants" },
];

function InlineDoc({ text }: { text: string }) {
  const parts = text.split(/(`[^`]+`)/g);
  return (
    <>
      {parts.map((part, i) =>
        part.startsWith("`") && part.endsWith("`") ? (
          <code key={i} className="inline-code">
            {part.slice(1, -1)}
          </code>
        ) : (
          <span key={i}>{part}</span>
        )
      )}
    </>
  );
}

export function ApiPage() {
  const { hash: routeHash } = useRoute();
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<ApiKind | "all">("all");
  const [pkg, setPkg] = useState<string>("marrow");
  const [visibleLimit, setVisibleLimit] = useState(DEFAULT_VISIBLE);
  const [pendingTargetId, setPendingTargetId] = useState<string | null>(null);
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [pkgOpen, setPkgOpen] = useState(false);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const kindRef = useRef<ApiKind | "all">(kind);

  useEffect(() => {
    kindRef.current = kind;
  }, [kind]);

  const syncFromHash = useCallback((rawHash: string) => {
    const targetId = decodeHashId(rawHash);
    if (!targetId) {
      setPendingTargetId(null);
      return;
    }
    const target = API_ITEM_BY_ID.get(targetId);
    if (!target) {
      setPendingTargetId(null);
      return;
    }
    const nextKind: ApiKind | "all" =
      kindRef.current === "all" || kindRef.current === target.kind ? kindRef.current : "all";
    let targetIndex = 0;
    for (let i = 0; i < API_ITEMS.length; i++) {
      const item = API_ITEMS[i];
      if (item.id === target.id) break;
      if (item.pkg === target.pkg && (nextKind === "all" || item.kind === nextKind)) {
        targetIndex++;
      }
    }
    setPkg(target.pkg);
    setKind(nextKind);
    setQuery((prev) => (prev ? "" : prev));
    setVisibleLimit(Math.max(DEFAULT_VISIBLE, targetIndex + 1));
    setPendingTargetId(target.id);
    setPkgOpen(false);
  }, []);

  useEffect(() => {
    syncFromHash(routeHash || window.location.hash);
  }, [routeHash, syncFromHash]);

  useEffect(() => {
    const onHashChange = () => syncFromHash(window.location.hash);
    window.addEventListener("hashchange", onHashChange);
    return () => window.removeEventListener("hashchange", onHashChange);
  }, [syncFromHash]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      const typing = t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.tagName === "SELECT" || t.isContentEditable);
      if (!typing && !e.ctrlKey && !e.metaKey && !e.altKey && e.key === "/") {
        e.preventDefault();
        inputRef.current?.focus();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  useEffect(() => {
    if (!pkgOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setPkgOpen(false);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [pkgOpen]);

  const trimmedQuery = query.trim();
  const hasQuery = trimmedQuery.length > 0;

  const filtered = useMemo(() => {
    const q = trimmedQuery.toLowerCase();
    return API_ITEMS.filter((item) => {
      if (pkg !== "all" && !q && item.pkg !== pkg) return false;
      if (kind !== "all" && item.kind !== kind) return false;
      if (!q) return true;
      if (
        item.name.toLowerCase().includes(q) ||
        item.pkg.toLowerCase().includes(q) ||
        item.signature.toLowerCase().includes(q) ||
        item.doc.toLowerCase().includes(q)
      ) {
        return true;
      }
      if (item.methods?.some((m) => m.name.toLowerCase().includes(q) || m.doc.toLowerCase().includes(q))) {
        return true;
      }
      return false;
    });
  }, [trimmedQuery, kind, pkg]);

  const activePkgMeta = API_PACKAGES.find((p) => p.pkg === pkg);
  const activePkgLabel = hasQuery || pkg === "all" ? "All packages" : pkg;
  const visible = useMemo(() => filtered.slice(0, visibleLimit), [filtered, visibleLimit]);
  const banner = hasQuery
    ? {
        title: "Search results",
        mono: false,
        tag: "All packages",
        desc: `Matching "${trimmedQuery}" across ${API_PACKAGES.length} packages.`,
      }
    : activePkgMeta
      ? {
          title: activePkgMeta.dir,
          mono: true,
          tag: `Tier ${activePkgMeta.tier}`,
          desc: activePkgMeta.summary,
        }
      : {
          title: "All packages",
          mono: false,
          tag: `${API_PACKAGES.length} packages`,
          desc: `Browse all ${API_ITEMS.length} symbols across ${API_PACKAGES.length} packages.`,
        };

  useEffect(() => {
    if (!pendingTargetId) return;
    const cardId = encodeURIComponent(pendingTargetId);
    const raf = requestAnimationFrame(() => {
      const el = document.getElementById(cardId);
      if (!el) return;
      el.scrollIntoView({ block: "start" });
      setPendingTargetId((cur) => (cur === pendingTargetId ? null : cur));
    });
    return () => cancelAnimationFrame(raf);
  }, [pendingTargetId, visible]);

  return (
    <div className="wrap">
      <div className="api-head">
        <h1 className="docs-h1">API reference</h1>
        <p className="sec-sub">
          {API_ITEMS.length} symbols across {API_PACKAGES.length} packages, parsed directly from{" "}
          <span className="mono">.blood</span> source.
        </p>
      </div>

      <div className="api-toolbar">
        <div className="api-search-wrap">
          <IconSearch size={13} className="api-search-icon" />
          <input
            ref={inputRef}
            className="api-search-input"
            placeholder="Filter packages and symbols…"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setVisibleLimit(DEFAULT_VISIBLE);
              setPendingTargetId(null);
            }}
            aria-label="Search API symbols"
          />
          <span className="api-search-kbd" aria-hidden="true">
            <Keycap>/</Keycap>
          </span>
        </div>

        <div className="tabs" role="tablist" aria-label="Filter by symbol kind">
          {KINDS.map((k) => (
            <button
              key={k.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={kind === k.id}
              data-active={kind === k.id}
              onClick={() => {
                setKind(k.id);
                setVisibleLimit(DEFAULT_VISIBLE);
                setPendingTargetId(null);
              }}
            >
              {k.label}
            </button>
          ))}
        </div>
      </div>

      <div className="api-layout">
        <aside className="api-rail" data-open={pkgOpen || undefined} aria-label="Packages">
          <button
            type="button"
            className="mobile-rail-toggle"
            aria-expanded={pkgOpen}
            aria-controls="api-pkg-nav"
            aria-label={
              hasQuery
                ? "Package menu, searching all packages"
                : `Package menu, selected ${activePkgLabel}`
            }
            onClick={() => setPkgOpen((v) => !v)}
          >
            <span className="mobile-rail-left">
              <IconMenu size={15} />
              <span className="mobile-rail-group">Package</span>
              <span className="mobile-rail-sep" aria-hidden="true">/</span>
              <span className="mobile-rail-cur mono">{activePkgLabel}</span>
            </span>
            <IconChevron size={13} className="mobile-rail-chev" />
          </button>
          <div id="api-pkg-nav" className="api-pkg-list" role="group" aria-label="Filter by package">
            <button
              type="button"
              className="api-pkg-btn"
              data-active={pkg === "all" && !hasQuery}
              aria-pressed={pkg === "all" && !hasQuery}
              aria-label={`All packages, ${API_ITEMS.length} symbols`}
              onClick={() => {
                setPkg("all");
                setQuery("");
                setVisibleLimit(DEFAULT_VISIBLE);
                setPendingTargetId(null);
                setPkgOpen(false);
              }}
            >
              <span>All packages</span>
              <span className="mono tnum api-pkg-count">{API_ITEMS.length}</span>
            </button>
            {API_PACKAGES.map((p) => {
              const isSelected = pkg === p.pkg && !hasQuery;
              return (
                <button
                  key={p.pkg}
                  type="button"
                  className="api-pkg-btn"
                  data-active={isSelected}
                  aria-pressed={isSelected}
                  aria-label={`${p.pkg}, ${p.count} ${p.count === 1 ? "symbol" : "symbols"}`}
                  onClick={() => {
                    setPkg(p.pkg);
                    setQuery("");
                    setVisibleLimit(DEFAULT_VISIBLE);
                    setPendingTargetId(null);
                    setPkgOpen(false);
                  }}
                >
                  <span className="mono">{p.pkg}</span>
                  <span className="mono tnum api-pkg-count">{p.count}</span>
                </button>
              );
            })}
          </div>
        </aside>

        <div className="api-cards">
          <div className="bench api-pkg-banner">
            <div className="api-pkg-banner-main">
              <div className="api-pkg-banner-row">
                <strong className={banner.mono ? "mono" : undefined}>{banner.title}</strong>
                <StatusTag>{banner.tag}</StatusTag>
              </div>
              <div className="api-pkg-banner-desc">{banner.desc}</div>
            </div>
            <span className="mono tnum api-pkg-count">
              {visible.length < filtered.length
                ? `${visible.length} of ${filtered.length} shown`
                : `${filtered.length} shown`}
            </span>
          </div>

          {visible.length === 0 ? (
            <div className="bench api-empty">No symbols match that filter.</div>
          ) : (
            visible.map((item) => {
              const totalMethods = item.methods?.length ?? 0;
              const hasManyMethods = totalMethods > 6;
              const isExpanded = expanded[item.id] ?? false;
              const cardId = encodeURIComponent(item.id);
              const methodsId = `${cardId}-methods`;
              const methods = item.methods
                ? hasManyMethods && !isExpanded && !hasQuery
                  ? item.methods.slice(0, 6)
                  : item.methods
                : undefined;

              return (
                <section key={item.id} id={cardId} className="api-card">
                  <div className="api-card-head">
                    <div className="api-card-sig">
                      {item.attrs.length > 0 && (
                        <span className="tk-a" style={{ marginRight: 6 }}>{item.attrs.join(" ")}</span>
                      )}
                      <code dangerouslySetInnerHTML={{ __html: highlightBlood(item.signature) }} />
                    </div>
                    <div className="api-card-tags">
                      <StatusTag>{item.pkg}</StatusTag>
                      <StatusTag tone={item.kind === "service" ? "ink" : "neutral"}>{item.kind}</StatusTag>
                      {item.needs.map((n) => (
                        <StatusTag key={n} tone="info">needs {n}</StatusTag>
                      ))}
                      {item.fails.map((f) => (
                        <StatusTag key={f} tone="warn">fails {f}</StatusTag>
                      ))}
                      <CopyButton text={item.signature} label="Copy" ariaLabel={`Copy ${item.name} signature`} />
                    </div>
                  </div>
                  {item.doc && <p className="api-card-doc"><InlineDoc text={item.doc} /></p>}

                  {methods && methods.length > 0 && (
                    <div id={methodsId} className="api-members">
                      {methods.map((m) => (
                        <div key={m.name} className="api-member">
                          <div className="api-member-sig">
                            <code dangerouslySetInnerHTML={{ __html: highlightBlood(m.signature) }} />
                          </div>
                          <CopyButton
                            text={`${item.namespace}.${item.name}.${m.name}()`}
                            label="Copy"
                            ariaLabel={`Copy ${item.name}.${m.name} call`}
                          />
                          {m.doc && <div className="api-member-doc"><InlineDoc text={m.doc} /></div>}
                        </div>
                      ))}
                      {hasManyMethods && !hasQuery && (
                        <div className="api-more-row">
                          <button
                            type="button"
                            className="whisper"
                            aria-expanded={isExpanded}
                            aria-controls={methodsId}
                            aria-label={
                              isExpanded
                                ? `Show fewer methods for ${item.name}`
                                : `Show all ${totalMethods} methods for ${item.name}`
                            }
                            onClick={() => setExpanded((e) => ({ ...e, [item.id]: !isExpanded }))}
                          >
                            {isExpanded
                              ? "Show fewer methods"
                              : `Show all ${totalMethods} methods`}
                          </button>
                        </div>
                      )}
                    </div>
                  )}

                  {item.fields && item.fields.length > 0 && (
                    <div className="api-members">
                      {item.fields.map((f) => (
                        <div key={f.name} className="api-member">
                          <div className="api-member-sig">
                            <span className="tk-k">pub</span> {f.name}<span className="tk-p">:</span>{" "}
                            <span className="tk-t">{f.type}</span>
                          </div>
                          {f.doc && <div className="api-member-doc"><InlineDoc text={f.doc} /></div>}
                        </div>
                      ))}
                    </div>
                  )}

                  {item.variants && item.variants.length > 0 && (
                    <div className="api-members">
                      {item.variants.map((v) => (
                        <div key={v.name} className="api-member">
                          <div className="api-member-sig">
                            <span className="tk-a">.{v.name}</span>
                          </div>
                          {v.doc && <div className="api-member-doc"><InlineDoc text={v.doc} /></div>}
                        </div>
                      ))}
                    </div>
                  )}
                </section>
              );
            })
          )}
          {filtered.length > visible.length && (
            <div className="api-trunc-note">
              Showing first {visible.length} of {filtered.length} matches. Narrow your search with <Keycap>/</Keycap>.
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
