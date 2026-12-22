import { useEffect, useMemo, useRef, useState } from "react";
import { DOC_PAGES } from "../data/docsData";
import { API_ITEMS } from "../generated/apiDocs";
import { useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { Keycap, StatusTag } from "./Primitives";

interface CmdItem {
  id: string;
  label: string;
  group: string;
  hint?: string;
  keywords?: string;
  run: () => void;
}

export function CommandPalette() {
  const { paletteOpen, setPaletteOpen, setStageMode, requestPlayDemo } = useStore();
  const { navigate } = useRoute();
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState(0);
  const inputRef = useRef<HTMLInputElement | null>(null);

  useEffect(() => {
    if (paletteOpen) {
      setQuery("");
      setSelected(0);
      requestAnimationFrame(() => inputRef.current?.focus());
    }
  }, [paletteOpen]);

  const items = useMemo<CmdItem[]>(() => {
    const close = () => setPaletteOpen(false);
    return [
      { id: "go-home", label: "Home", group: "Pages", hint: "/", run: () => { navigate("/"); close(); } },
      { id: "go-docs", label: "Quickstart", group: "Docs", hint: "/docs/quickstart", run: () => { navigate("/docs/quickstart"); close(); } },
      { id: "go-api", label: "API reference", group: "Pages", hint: "/api", run: () => { navigate("/api"); close(); } },
      { id: "go-pg", label: "Playground", group: "Pages", hint: "/playground", run: () => { navigate("/playground"); close(); } },
      { id: "go-bench", label: "Benchmarks", group: "Home", hint: "#benchmarks", run: () => { navigate("/#benchmarks"); close(); } },
      { id: "go-install", label: "Install", group: "Home", hint: "#install", run: () => { navigate("/#install"); close(); } },
      { id: "act-video", label: "Watch demo video", group: "Actions", run: () => { navigate("/"); requestPlayDemo(); close(); } },
      { id: "act-compare", label: "Compare shaders", group: "Actions", run: () => { setStageMode("compare"); navigate("/"); close(); } },
      { id: "go-gh", label: "GitHub repository", group: "External", run: () => { window.open("https://github.com/Hona/marrow", "_blank", "noopener,noreferrer"); close(); } },
      ...DOC_PAGES.filter((d) => d.slug !== "quickstart").map((d) => ({
        id: `doc-${d.slug}`,
        label: d.title,
        group: "Docs",
        hint: d.group,
        keywords: `${d.slug} ${d.short} ${d.summary}`,
        run: () => { navigate(`/docs/${d.slug}`); close(); },
      })),
      ...API_ITEMS.map((a) => ({
        id: `api-${a.id}`,
        label: `${a.namespace}.${a.name}`,
        group: "API",
        hint: a.kind,
        run: () => { navigate(`/api#${encodeURIComponent(a.id)}`); close(); },
      })),
    ];
  }, [navigate, requestPlayDemo, setPaletteOpen, setStageMode]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return items.slice(0, 10);
    return items
      .filter((it) => (it.label + " " + it.group + " " + (it.hint ?? "") + " " + (it.keywords ?? "")).toLowerCase().includes(q))
      .slice(0, 16);
  }, [items, query]);

  useEffect(() => {
    setSelected(0);
  }, [query]);

  if (!paletteOpen) return null;

  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === "ArrowDown") {
      e.preventDefault();
      setSelected((s) => Math.min(filtered.length - 1, s + 1));
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      setSelected((s) => Math.max(0, s - 1));
    } else if (e.key === "Enter" && filtered[selected]) {
      e.preventDefault();
      filtered[selected].run();
    }
  };

  return (
    <div className="cmd-scrim" onClick={() => setPaletteOpen(false)} role="presentation">
      <div
        className="cmd-dialog"
        role="dialog"
        aria-modal="true"
        aria-label="Search"
        onClick={(e) => e.stopPropagation()}
        onKeyDown={onKeyDown}
      >
        <div className="cmd-input-row">
          <IconSearch size={14} className="cmd-search-icon" />
          <input
            ref={inputRef}
            className="cmd-input"
            placeholder="Search docs, API symbols, or actions…"
            value={query}
            onChange={(e) => setQuery(e.target.value)}
          />
          <Keycap>Esc</Keycap>
        </div>
        <div className="cmd-list" role="listbox">
          {filtered.length === 0 ? (
            <div className="cmd-empty">No matches for “{query}”.</div>
          ) : (
            filtered.map((it, idx) => (
              <button
                key={it.id}
                type="button"
                role="option"
                className="cmd-item"
                aria-selected={idx === selected}
                data-selected={idx === selected}
                onMouseEnter={() => setSelected(idx)}
                onClick={it.run}
              >
                <span className="cmd-item-label">{it.label}</span>
                <span className="cmd-item-meta">
                  {it.hint && <span className="mono cmd-item-hint">{it.hint}</span>}
                  <StatusTag>{it.group}</StatusTag>
                </span>
              </button>
            ))
          )}
        </div>
      </div>
    </div>
  );
}
