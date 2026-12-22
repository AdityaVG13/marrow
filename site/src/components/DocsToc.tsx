import { useEffect, useState, type MouseEvent } from "react";
import type { DocBlock } from "../data/docsTypes";
import { IconChevron } from "./Icons";

export interface DocHeading {
  id: string;
  text: string;
  level: 2 | 3;
}

function slugifyHeading(text: string): string {
  const base = text
    .toLowerCase()
    .replace(/[^a-z0-9\s-]/g, "")
    .trim()
    .replace(/\s+/g, "-")
    .replace(/-+/g, "-");
  return base || "section";
}

/**
 * Extracts ordered h2/h3 headings from guide blocks and maps each heading block index
 * to its stable, deduplicated anchor ID so rendered headings and TOC links always match.
 */
export function collectDocHeadings(blocks: DocBlock[]): {
  headings: DocHeading[];
  idsByIndex: Map<number, string>;
} {
  const headings: DocHeading[] = [];
  const idsByIndex = new Map<number, string>();
  const seen = new Map<string, number>();

  for (let i = 0; i < blocks.length; i++) {
    const block = blocks[i]!;
    if (block.kind === "code-compare") continue;
    if ((block.type !== "h2" && block.type !== "h3") || !block.text) continue;
    const raw = block.id && block.id.trim().length > 0 ? block.id.trim() : slugifyHeading(block.text);
    const count = seen.get(raw) ?? 0;
    seen.set(raw, count + 1);
    const id = count === 0 ? raw : `${raw}-${count + 1}`;
    idsByIndex.set(i, id);
    headings.push({ id, text: block.text, level: block.type === "h2" ? 2 : 3 });
  }

  return { headings, idsByIndex };
}

/** Tracks the active heading ID for a guide using one IntersectionObserver. */
export function useActiveHeading(headings: DocHeading[]): string {
  const key = headings.map((h) => h.id).join("|");
  const [activeId, setActiveId] = useState<string>(() => headings[0]?.id ?? "");

  useEffect(() => {
    const firstId = headings[0]?.id ?? "";
    setActiveId(firstId);
    if (headings.length < 2 || typeof document === "undefined" || typeof IntersectionObserver === "undefined") {
      return;
    }

    const elements = headings
      .map((h) => document.getElementById(h.id))
      .filter((el): el is HTMLElement => el !== null);
    if (elements.length === 0) return;

    const visible = new Set<string>();

    const pickActive = () => {
      for (const h of headings) {
        if (visible.has(h.id)) {
          setActiveId(h.id);
          return;
        }
      }
      if (window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 4) {
        setActiveId(headings[headings.length - 1]!.id);
        return;
      }
      let current = firstId;
      for (const el of elements) {
        if (el.getBoundingClientRect().top <= 128) {
          current = el.id;
        } else {
          break;
        }
      }
      setActiveId(current);
    };

    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) visible.add(entry.target.id);
          else visible.delete(entry.target.id);
        }
        pickActive();
      },
      { rootMargin: "-84px 0px -66% 0px", threshold: 0 }
    );

    for (const el of elements) observer.observe(el);

    const onHash = () => {
      const hashId = window.location.hash.slice(1);
      if (hashId && headings.some((h) => h.id === hashId)) {
        setActiveId(hashId);
      }
    };
    window.addEventListener("hashchange", onHash);

    return () => {
      observer.disconnect();
      window.removeEventListener("hashchange", onHash);
    };
  }, [key]);

  return activeId;
}

export function DocsToc({
  headings,
  activeId: controlledActiveId,
  onNavigate,
  variant = "rail",
}: {
  headings: DocHeading[];
  activeId?: string;
  onNavigate?: () => void;
  variant?: "rail" | "sheet" | "inline";
}) {
  const internalActiveId = useActiveHeading(controlledActiveId === undefined ? headings : []);
  const activeId = controlledActiveId ?? internalActiveId;
  const [inlineOpen, setInlineOpen] = useState(false);

  useEffect(() => {
    setInlineOpen(false);
  }, [headings]);

  if (headings.length < 2) return null;

  const handleSelect = (e: MouseEvent<HTMLAnchorElement>, id: string) => {
    if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || e.button !== 0) return;
    e.preventDefault();
    onNavigate?.();
    if (variant === "inline") setInlineOpen(false);
    if (typeof window !== "undefined") {
      window.history.replaceState(null, "", `#${id}`);
      const prefersReduced =
        typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
      requestAnimationFrame(() => {
        const el = document.getElementById(id);
        if (el) {
          el.scrollIntoView({ behavior: prefersReduced ? "auto" : "smooth", block: "start" });
        }
      });
    }
  };

  const renderList = () => (
    <ul className="docs-toc-list">
      {headings.map((heading) => {
        const isActive = heading.id === activeId;
        return (
          <li key={heading.id} className={heading.level === 3 ? "docs-toc-item is-nested" : "docs-toc-item"}>
            <a
              href={`#${heading.id}`}
              className="docs-toc-link"
              data-active={isActive || undefined}
              aria-current={isActive ? "location" : undefined}
              onClick={(e) => handleSelect(e, heading.id)}
            >
              <span>{heading.text}</span>
            </a>
          </li>
        );
      })}
    </ul>
  );

  if (variant === "sheet") {
    return (
      <nav className="docs-toc docs-toc-sheet" aria-label="On this page">
        <div className="docs-toc-title">On this page</div>
        {renderList()}
      </nav>
    );
  }

  if (variant === "inline") {
    return (
      <nav className="docs-toc-inline" aria-label="On this page" data-open={inlineOpen || undefined}>
        <button
          type="button"
          className="docs-toc-inline-btn"
          aria-expanded={inlineOpen}
          onClick={() => setInlineOpen((v) => !v)}
        >
          <span>On this page</span>
          <IconChevron size={12} className="docs-toc-inline-chev" />
        </button>
        {inlineOpen && <div className="docs-toc-inline-body">{renderList()}</div>}
      </nav>
    );
  }

  return (
    <aside className="docs-toc docs-toc-rail" aria-label="On this page">
      <div className="docs-toc-title">On this page</div>
      <nav>{renderList()}</nav>
    </aside>
  );
}
