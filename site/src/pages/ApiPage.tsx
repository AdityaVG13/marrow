import { useEffect, useMemo, useRef, useState } from "react";
import { IconSearch } from "../components/Icons";
import { CopyButton, Keycap, StatusTag } from "../components/Primitives";
import { API_ITEMS, API_PACKAGES, type ApiKind } from "../generated/apiDocs";
import { highlightBlood } from "../lib/highlight";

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
          <code key={i} style={{ fontSize: "0.92em", color: "var(--fg)", background: "var(--surface-1)", padding: "1px 4px", borderRadius: 3 }}>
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
  const [query, setQuery] = useState("");
  const [kind, setKind] = useState<ApiKind | "all">("all");
  const [pkg, setPkg] = useState<string>("marrow");
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const inputRef = useRef<HTMLInputElement | null>(null);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      const typing = t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.tagName === "SELECT");
      if (!typing && e.key === "/") {
        e.preventDefault();
        inputRef.current?.focus();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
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
  }, [query, kind, pkg]);

  const activePkgMeta = API_PACKAGES.find((p) => p.pkg === pkg);
  const visible = filtered.slice(0, 120);

  return (
    <div className="wrap">
      <div className="api-head">
        <p className="sec-eyebrow">
          <span className="dot" />
          <span>Auto-generated from /// comments</span>
        </p>
        <h1 className="docs-h1">SDK &amp; package reference</h1>
        <p className="sec-sub">
          {API_ITEMS.length} symbols across {API_PACKAGES.length} packages. Every card shows whether it was parsed straight from <span className="mono">.blood</span> source or seeded from the architectural contract.
        </p>
      </div>

      <div className="api-toolbar">
        <div className="api-search-wrap">
          <IconSearch size={13} className="api-search-icon" />
          <input
            ref={inputRef}
            className="api-search-input"
            placeholder="Filter all packages, symbols, and methods…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
            aria-label="Search API symbols"
          />
          <span className="api-search-kbd">
            <Keycap>/</Keycap>
          </span>
        </div>

        <div className="tabs" role="tablist" aria-label="Symbol kind">
          {KINDS.map((k) => (
            <button
              key={k.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={kind === k.id}
              data-active={kind === k.id}
              onClick={() => setKind(k.id)}
            >
              {k.label}
            </button>
          ))}
        </div>
      </div>

      <div className="api-layout">
        <aside className="api-pkg-list" aria-label="Packages">
          <button
            type="button"
            className="api-pkg-btn"
            data-active={pkg === "all" && !query}
            onClick={() => {
              setPkg("all");
              setQuery("");
            }}
          >
            <span>All packages</span>
            <span className="mono tnum" style={{ fontSize: 11, color: "var(--fg-3)" }}>
              {API_ITEMS.length}
            </span>
          </button>
          {API_PACKAGES.map((p) => (
            <button
              key={p.pkg}
              type="button"
              className="api-pkg-btn"
              data-active={pkg === p.pkg && !query}
              onClick={() => {
                setPkg(p.pkg);
                setQuery("");
              }}
            >
              <span className="mono" style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                <span>{p.pkg}</span>
              </span>
              <span className="mono tnum" style={{ fontSize: 11, color: "var(--fg-3)" }}>
                {p.count}
              </span>
            </button>
          ))}
        </aside>

        <div className="api-cards">
          {activePkgMeta && !query && (
            <div className="bench" style={{ padding: "12px 14px", display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12, flexWrap: "wrap" }}>
              <div>
                <div style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
                  <strong className="mono" style={{ fontWeight: 500 }}>{activePkgMeta.dir}</strong>
                  <StatusTag>Tier {activePkgMeta.tier}</StatusTag>
                  <StatusTag tone={activePkgMeta.origin === "source" ? "ok" : "modeled"}>
                    {activePkgMeta.origin === "source" ? "parsed from source" : "seeded stub"}
                  </StatusTag>
                </div>
                <div style={{ fontSize: 12.5, color: "var(--fg-2)", marginTop: 4 }}>{activePkgMeta.summary}</div>
              </div>
              <span className="mono tnum" style={{ fontSize: 11.5, color: "var(--fg-3)" }}>
                {filtered.length} shown
              </span>
            </div>
          )}

          {visible.length === 0 ? (
            <div className="bench" style={{ padding: 28, textAlign: "center", color: "var(--fg-3)" }}>
              No symbols match that filter.
            </div>
          ) : (
            visible.map((item) => {
              const hasManyMethods = (item.methods?.length ?? 0) > 6;
              const isExpanded = expanded[item.id] ?? false;
              const methods = item.methods
                ? hasManyMethods && !isExpanded && !query
                  ? item.methods.slice(0, 6)
                  : item.methods
                : undefined;

              return (
                <section key={item.id} id={encodeURIComponent(item.id)} className="api-card">
                  <div className="api-card-head">
                    <div className="api-card-sig">
                      {item.attrs.length > 0 && (
                        <span style={{ color: "var(--tk-a)", marginRight: 6 }}>{item.attrs.join(" ")}</span>
                      )}
                      <code dangerouslySetInnerHTML={{ __html: highlightBlood(item.signature) }} />
                    </div>
                    <div className="api-card-tags">
                      <StatusTag>{item.pkg}</StatusTag>
                      <StatusTag tone={item.kind === "service" ? "ink" : "neutral"}>{item.kind}</StatusTag>
                      {item.origin === "seeded" && <StatusTag tone="modeled">seeded</StatusTag>}
                      {item.needs.map((n) => (
                        <StatusTag key={n} tone="info">needs {n}</StatusTag>
                      ))}
                      {item.fails.map((f) => (
                        <StatusTag key={f} tone="warn">fails {f}</StatusTag>
                      ))}
                      <CopyButton text={item.signature} label="Copy" />
                    </div>
                  </div>
                  {item.doc && <p className="api-card-doc"><InlineDoc text={item.doc} /></p>}

                  {methods && methods.length > 0 && (
                    <div className="api-members">
                      {methods.map((m) => (
                        <div key={m.name} className="api-member">
                          <div className="api-member-sig">
                            <code dangerouslySetInnerHTML={{ __html: highlightBlood(m.signature) }} />
                          </div>
                          <CopyButton text={`${item.namespace}.${item.name}.${m.name}()`} label="Copy" />
                          {m.doc && <div className="api-member-doc"><InlineDoc text={m.doc} /></div>}
                        </div>
                      ))}
                      {hasManyMethods && !query && (
                        <div style={{ padding: "6px 14px" }}>
                          <button
                            type="button"
                            className="whisper"
                            onClick={() => setExpanded((e) => ({ ...e, [item.id]: !isExpanded }))}
                          >
                            {isExpanded
                              ? "Show fewer methods"
                              : `Show all ${item.methods?.length} methods`}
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
            <div style={{ textAlign: "center", fontSize: 12, color: "var(--fg-3)", padding: 8 }}>
              Showing first {visible.length} of {filtered.length} matches. Narrow your search with <Keycap>/</Keycap>.
            </div>
          )}
        </div>
      </div>
    </div>
  );
}