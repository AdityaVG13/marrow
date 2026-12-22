import { useCallback, useEffect, useId, useMemo, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from "react";
import { DOC_PAGES } from "../data/docsData";
import { API_ITEMS } from "../generated/apiDocs";
import { useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { Keycap, StatusTag } from "./Primitives";

const DEFAULT_LIMIT = 10;
const MAX_RESULTS = 16;
const LIST_HEIGHT = "min(392px, calc(68vh - 52px))";
const FOCUSABLE_SELECTOR =
  'button:not([disabled]):not([tabindex="-1"]), [href]:not([tabindex="-1"]), input:not([disabled]):not([tabindex="-1"]), select:not([disabled]):not([tabindex="-1"]), textarea:not([disabled]):not([tabindex="-1"]), [tabindex]:not([tabindex="-1"])';

type CmdAction =
  | { kind: "route"; to: string }
  | { kind: "external"; href: string }
  | { kind: "play-demo" }
  | { kind: "compare-shaders" };

interface IndexedItem {
  id: string;
  label: string;
  group: string;
  hint?: string;
  action: CmdAction;
  labelLow: string;
  nameLow: string;
  metaLow: string;
  search: string;
}

interface SearchIndex {
  defaultItems: readonly IndexedItem[];
  navItems: readonly IndexedItem[];
  apiItems: readonly IndexedItem[];
}

const EMPTY_RESULTS: readonly IndexedItem[] = [];
let cachedIndex: SearchIndex | null = null;

function makeNavItem(item: {
  id: string;
  label: string;
  group: string;
  hint?: string;
  altName?: string;
  keywords?: string;
  action: CmdAction;
}): IndexedItem {
  const labelLow = item.label.toLowerCase();
  const nameLow = item.altName && item.altName.toLowerCase() !== labelLow ? item.altName.toLowerCase() : "";
  const metaLow = `${labelLow} ${item.hint ? item.hint.toLowerCase() : ""} ${item.group.toLowerCase()}`;
  const search = item.keywords ? `${metaLow} ${item.keywords.toLowerCase()}` : metaLow;
  return {
    id: item.id,
    label: item.label,
    group: item.group,
    hint: item.hint,
    action: item.action,
    labelLow,
    nameLow,
    metaLow,
    search,
  };
}

function getSearchIndex(): SearchIndex {
  if (cachedIndex) return cachedIndex;

  const quickstart = DOC_PAGES.find((d) => d.slug === "quickstart");
  const navItems: IndexedItem[] = [
    makeNavItem({ id: "go-home", label: "Home", group: "Pages", hint: "/", action: { kind: "route", to: "/" } }),
    makeNavItem({
      id: "go-docs",
      label: "Quickstart",
      group: "Docs",
      hint: "/docs/quickstart",
      keywords: quickstart ? `${quickstart.group} ${quickstart.slug} ${quickstart.short} ${quickstart.summary}` : "start docs",
      action: { kind: "route", to: "/docs/quickstart" },
    }),
    makeNavItem({ id: "go-api", label: "API reference", group: "Pages", hint: "/api", action: { kind: "route", to: "/api" } }),
    makeNavItem({ id: "go-pg", label: "Playground", group: "Pages", hint: "/playground", action: { kind: "route", to: "/playground" } }),
    makeNavItem({ id: "go-bench", label: "Benchmarks", group: "Home", hint: "#benchmarks", action: { kind: "route", to: "/#benchmarks" } }),
    makeNavItem({ id: "go-install", label: "Install", group: "Home", hint: "#install", action: { kind: "route", to: "/#install" } }),
    makeNavItem({ id: "act-video", label: "View showcase", group: "Actions", action: { kind: "play-demo" } }),
    makeNavItem({ id: "act-compare", label: "Compare grading presets", group: "Actions", action: { kind: "compare-shaders" } }),
    makeNavItem({
      id: "go-gh",
      label: "GitHub repository",
      group: "External",
      action: { kind: "external", href: "https://github.com/Hona/marrow" },
    }),
    ...DOC_PAGES.filter((d) => d.slug !== "quickstart").map((d) =>
      makeNavItem({
        id: `doc-${d.slug}`,
        label: d.title,
        group: "Docs",
        hint: d.group,
        altName: d.short,
        keywords: `${d.slug} ${d.short} ${d.summary}`,
        action: { kind: "route", to: `/docs/${d.slug}` },
      })
    ),
  ];

  const apiItems: IndexedItem[] = new Array(API_ITEMS.length);
  for (let i = 0; i < API_ITEMS.length; i++) {
    const a = API_ITEMS[i];
    const label = `${a.namespace}.${a.name}`;
    const labelLow = label.toLowerCase();
    const nameLow = a.name.toLowerCase();
    const search =
      a.pkg === a.namespace
        ? `${labelLow} ${a.kind} api`
        : `${labelLow} ${a.pkg.toLowerCase()} ${a.kind} api`;
    apiItems[i] = {
      id: `api-${a.id}`,
      label,
      group: "API",
      hint: a.kind,
      action: { kind: "route", to: `/api#${encodeURIComponent(a.id)}` },
      labelLow,
      nameLow,
      metaLow: "",
      search,
    };
  }

  cachedIndex = {
    defaultItems: navItems.slice(0, DEFAULT_LIMIT),
    navItems,
    apiItems,
  };
  return cachedIndex;
}

function matchesAll(text: string, tokens: readonly string[]): boolean {
  for (let i = 0; i < tokens.length; i++) {
    if (!text.includes(tokens[i])) return false;
  }
  return true;
}

function searchIndex(index: SearchIndex, rawQuery: string): readonly IndexedItem[] {
  const q = rawQuery.trim().toLowerCase();
  if (!q) return index.defaultItems;

  const tokens = /\s/.test(q) ? q.split(/\s+/) : null;
  const exact: IndexedItem[] = [];
  const navLabel: IndexedItem[] = [];
  const apiPrefix: IndexedItem[] = [];
  const navRest: IndexedItem[] = [];
  const apiRest: IndexedItem[] = [];

  for (let i = 0; i < index.navItems.length; i++) {
    const it = index.navItems[i];
    if (!tokens) {
      if (it.labelLow === q || it.nameLow === q) {
        exact.push(it);
      } else if (it.metaLow.includes(q)) {
        navLabel.push(it);
      } else if (it.search.includes(q)) {
        navRest.push(it);
      }
    } else if (it.labelLow === q || it.nameLow === q) {
      exact.push(it);
    } else if (matchesAll(it.metaLow, tokens)) {
      navLabel.push(it);
    } else if (matchesAll(it.search, tokens)) {
      navRest.push(it);
    }
  }

  if (exact.length < MAX_RESULTS) {
    const api = index.apiItems;
    for (let i = 0; i < api.length; i++) {
      const it = api[i];
      if (!tokens) {
        if (it.nameLow === q || it.labelLow === q) {
          exact.push(it);
          if (exact.length >= MAX_RESULTS) break;
        } else if (
          exact.length + navLabel.length + apiPrefix.length < MAX_RESULTS &&
          (it.nameLow.startsWith(q) || it.labelLow.startsWith(q))
        ) {
          apiPrefix.push(it);
        } else if (
          exact.length + navLabel.length + apiPrefix.length + navRest.length + apiRest.length < MAX_RESULTS &&
          it.search.includes(q)
        ) {
          apiRest.push(it);
        }
      } else if (it.labelLow === q) {
        exact.push(it);
        if (exact.length >= MAX_RESULTS) break;
      } else if (
        exact.length + navLabel.length + apiPrefix.length < MAX_RESULTS &&
        it.labelLow.startsWith(q)
      ) {
        apiPrefix.push(it);
      } else if (
        exact.length + navLabel.length + apiPrefix.length + navRest.length + apiRest.length < MAX_RESULTS &&
        matchesAll(it.search, tokens)
      ) {
        apiRest.push(it);
      }
    }
  }

  const out: IndexedItem[] = [];
  const buckets = [exact, navLabel, apiPrefix, navRest, apiRest];
  for (let b = 0; b < buckets.length && out.length < MAX_RESULTS; b++) {
    const bucket = buckets[b];
    for (let i = 0; i < bucket.length && out.length < MAX_RESULTS; i++) {
      out.push(bucket[i]);
    }
  }
  return out;
}

export function CommandPalette() {
  const { paletteOpen, setPaletteOpen, setStageMode, requestPlayDemo } = useStore();
  const { navigate } = useRoute();
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState(0);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const listRef = useRef<HTMLDivElement | null>(null);
  const prevFocusRef = useRef<HTMLElement | null>(null);
  const wasOpenRef = useRef(false);
  const scrollOnSelectRef = useRef(false);
  const listId = useId();

  const close = useCallback(() => {
    setPaletteOpen(false);
  }, [setPaletteOpen]);

  const runItem = useCallback(
    (item: IndexedItem) => {
      switch (item.action.kind) {
        case "route":
          navigate(item.action.to);
          break;
        case "external":
          window.open(item.action.href, "_blank", "noopener,noreferrer");
          break;
        case "play-demo":
          navigate("/");
          requestPlayDemo();
          break;
        case "compare-shaders":
          setStageMode("compare");
          navigate("/");
          break;
      }
      close();
    },
    [close, navigate, requestPlayDemo, setStageMode]
  );

  useEffect(() => {
    if (paletteOpen) {
      wasOpenRef.current = true;
      prevFocusRef.current =
        document.activeElement instanceof HTMLElement ? document.activeElement : null;
      setQuery("");
      setSelected(0);
      scrollOnSelectRef.current = false;

      const raf = requestAnimationFrame(() => {
        inputRef.current?.focus();
        if (listRef.current) listRef.current.scrollTop = 0;
      });

      const onFocusIn = (e: FocusEvent) => {
        const dialog = dialogRef.current;
        if (!dialog) return;
        if (e.target instanceof Node && !dialog.contains(e.target)) {
          inputRef.current?.focus();
        }
      };

      document.addEventListener("focusin", onFocusIn);
      return () => {
        cancelAnimationFrame(raf);
        document.removeEventListener("focusin", onFocusIn);
      };
    }

    if (wasOpenRef.current) {
      wasOpenRef.current = false;
      const prev = prevFocusRef.current;
      prevFocusRef.current = null;
      if (prev && prev.isConnected) {
        prev.focus({ preventScroll: true });
      }
    }
  }, [paletteOpen]);

  const filtered = useMemo(() => {
    if (!paletteOpen) return EMPTY_RESULTS;
    return searchIndex(getSearchIndex(), query);
  }, [paletteOpen, query]);

  const safeSelected = filtered.length === 0 ? -1 : Math.min(selected, filtered.length - 1);
  const activeItem = safeSelected >= 0 ? filtered[safeSelected] : undefined;

  useEffect(() => {
    if (!paletteOpen || !scrollOnSelectRef.current || safeSelected < 0) return;
    scrollOnSelectRef.current = false;
    const el = document.getElementById(`${listId}-opt-${safeSelected}`);
    el?.scrollIntoView({ block: "nearest" });
  }, [paletteOpen, safeSelected, listId]);

  if (!paletteOpen) return null;

  const onKeyDown = (e: ReactKeyboardEvent<HTMLDivElement>) => {
    if (e.key === "Escape") {
      e.preventDefault();
      e.stopPropagation();
      e.nativeEvent.stopPropagation();
      close();
      return;
    }

    if (e.key === "Tab") {
      const dialog = dialogRef.current;
      if (!dialog) return;
      const focusables = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));
      if (focusables.length === 0) {
        e.preventDefault();
        inputRef.current?.focus();
        return;
      }
      const first = focusables[0];
      const last = focusables[focusables.length - 1];
      const active = document.activeElement;
      if (focusables.length === 1) {
        e.preventDefault();
        first.focus();
      } else if (e.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          e.preventDefault();
          last.focus();
        }
      } else if (active === last || !dialog.contains(active)) {
        e.preventDefault();
        first.focus();
      }
      return;
    }

    if (e.key === "ArrowDown") {
      e.preventDefault();
      if (filtered.length === 0) return;
      scrollOnSelectRef.current = true;
      setSelected((s) => (s + 1) % filtered.length);
    } else if (e.key === "ArrowUp") {
      e.preventDefault();
      if (filtered.length === 0) return;
      scrollOnSelectRef.current = true;
      setSelected((s) => (s - 1 + filtered.length) % filtered.length);
    } else if (e.key === "Enter" && e.target === inputRef.current) {
      if (e.nativeEvent.isComposing || !activeItem) return;
      e.preventDefault();
      runItem(activeItem);
    }
  };

  return (
    <div
      className="cmd-scrim"
      onClick={(e) => {
        if (e.target === e.currentTarget) close();
      }}
      role="presentation"
    >
      <div
        ref={dialogRef}
        className="cmd-dialog"
        role="dialog"
        aria-modal="true"
        aria-label="Search"
        onClick={(e) => e.stopPropagation()}
        onKeyDown={onKeyDown}
      >
        <div className="cmd-input-row" style={{ flexShrink: 0 }}>
          <IconSearch size={14} className="cmd-search-icon" />
          <input
            ref={inputRef}
            type="text"
            role="combobox"
            aria-expanded={true}
            aria-controls={listId}
            aria-autocomplete="list"
            aria-activedescendant={activeItem ? `${listId}-opt-${safeSelected}` : undefined}
            aria-label="Search docs, API symbols, or actions"
            autoComplete="off"
            spellCheck={false}
            className="cmd-input"
            placeholder="Search docs, API symbols, or actions…"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setSelected(0);
              scrollOnSelectRef.current = false;
              if (listRef.current) listRef.current.scrollTop = 0;
            }}
          />
          <button
            type="button"
            onClick={close}
            aria-label="Close search"
            style={{ display: "inline-flex", flexShrink: 0, borderRadius: "var(--r-2)" }}
          >
            <Keycap>Esc</Keycap>
          </button>
        </div>
        <div
          ref={listRef}
          id={listId}
          className="cmd-list"
          role="listbox"
          aria-label="Search results"
          style={{
            minHeight: LIST_HEIGHT,
            maxHeight: LIST_HEIGHT,
            gridTemplateColumns: "minmax(0, 1fr)",
            alignContent: filtered.length === 0 ? "center" : "start",
            gridAutoRows: "max-content",
            scrollbarGutter: "stable",
            overflowX: "hidden",
            overscrollBehavior: "contain",
          }}
        >
          {filtered.length === 0 ? (
            <div className="cmd-empty" role="status" style={{ overflowWrap: "anywhere" }}>
              No matches for “{query.trim()}”.
            </div>
          ) : (
            filtered.map((it, idx) => (
              <button
                key={it.id}
                id={`${listId}-opt-${idx}`}
                type="button"
                role="option"
                tabIndex={-1}
                className="cmd-item"
                aria-selected={idx === safeSelected}
                data-selected={idx === safeSelected}
                onMouseMove={() => {
                  if (selected !== idx) {
                    scrollOnSelectRef.current = false;
                    setSelected(idx);
                  }
                }}
                onClick={() => runItem(it)}
                style={{ width: "100%" }}
              >
                <span className="cmd-item-label" style={{ minWidth: 0, flex: "1 1 auto" }}>
                  {it.label}
                </span>
                <span className="cmd-item-meta">
                  {it.hint && (
                    <span
                      className="mono cmd-item-hint"
                      style={{ maxWidth: 160, overflow: "hidden", textOverflow: "ellipsis", whiteSpace: "nowrap" }}
                    >
                      {it.hint}
                    </span>
                  )}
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
