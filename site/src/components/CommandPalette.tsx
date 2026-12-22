import { useEffect, useMemo, useRef, useState } from "react";
import { DOC_PAGES } from "../data/docsData";
import { SHOWCASE_MODS, SUNSET_LOOKS } from "../data/siteData";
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
  run: () => void;
}

export function CommandPalette() {
  const { paletteOpen, setPaletteOpen, setDrawerOpen, setRightLook } = useStore();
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
    const list: CmdItem[] = [
      { id: "go-home", label: "Home", group: "Pages", hint: "/", run: () => { navigate("/"); close(); } },
      { id: "go-docs", label: "Documentation", group: "Pages", hint: "/docs", run: () => { navigate("/docs/quickstart"); close(); } },
      { id: "go-api", label: "SDK & API Reference", group: "Pages", hint: "/api", run: () => { navigate("/api"); close(); } },
      { id: "go-pg", label: "Playground (.clot & manifest)", group: "Pages", hint: "/playground", run: () => { navigate("/playground"); close(); } },
      { id: "go-install", label: "Jump to Install Matrix", group: "Actions", hint: "#install", run: () => { navigate("/#install"); close(); } },
      { id: "go-bench", label: "Jump to Benchmarks", group: "Actions", hint: "#benchmarks", run: () => { navigate("/#benchmarks"); close(); } },
      { id: "act-drawer", label: "Toggle B shader drawer", group: "Actions", hint: "B", run: () => { close(); setDrawerOpen((v) => !v); } },
      ...DOC_PAGES.map((d) => ({
        id: `doc-${d.slug}`,
        label: d.title,
        group: "Docs",
        hint: d.readTime,
        run: () => { navigate(`/docs/${d.slug}`); close(); },
      })),
      ...SUNSET_LOOKS.map((l) => ({
        id: `look-${l.id}`,
        label: `Preview shader: ${l.name}`,
        group: "Shaders",
        hint: l.fps1080 ?? "RTX",
        run: () => { setRightLook(l.id, true); navigate("/"); close(); },
      })),
      ...SHOWCASE_MODS.map((m) => ({
        id: `mod-${m.id}`,
        label: `${m.name} — ${m.tagline}`,
        group: "Mods",
        hint: m.keybind,
        run: () => { navigate("/#showcase"); close(); },
      })),
      ...API_ITEMS.map((a) => ({
        id: `api-${a.id}`,
        label: `${a.namespace}.${a.name}`,
        group: "API",
        hint: a.kind,
        run: () => { navigate(`/api#${encodeURIComponent(a.id)}`); close(); },
      })),
    ];
    return list;
  }, [navigate, setDrawerOpen, setPaletteOpen, setRightLook]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    if (!q) return items.slice(0, 12);
    return items.filter((it) => (it.label + " " + it.group + " " + (it.hint ?? "")).toLowerCase().includes(q)).slice(0, 18);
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
      <div className="cmd-dialog" role="dialog" aria-label="Command palette" onClick={(e) => e.stopPropagation()} onKeyDown={onKeyDown}>
        <div className="cmd-input-row">
          <IconSearch size={14} style={{ color: "var(--fg-3)" }} />
          <input
            ref={inputRef}
            className="cmd-input"
            placeholder="Jump to a guide, API symbol, shader, or action…"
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
                <span style={{ overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}>{it.label}</span>
                <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                  {it.hint && <span className="mono" style={{ fontSize: 11, color: "var(--fg-3)" }}>{it.hint}</span>}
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
