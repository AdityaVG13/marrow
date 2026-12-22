import { Fragment, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { DemoStage } from "../components/DemoStage";
import { collectDocHeadings, DocsToc, useActiveHeading } from "../components/DocsToc";
import { IconChevron, IconFile, IconFolder, IconMenu } from "../components/Icons";
import { CodeBlock, CodeCompareBlock } from "../components/Primitives";
import { ComingFromHub } from "../components/ComingFromHub";
import { DOC_ALIASES, DOC_BY_SLUG, DOC_PAGES, resolveDocSlug, type DocBlock } from "../data/docsData";
import { Link, useRoute } from "../lib/router";
import "../styles/docs-v2.css";

const GROUPS_STORAGE_KEY = "marrow:docs-groups";
const COMING_FROM_GROUP = "Coming from";
const EMPTY_GROUP_OVERRIDES: Record<string, boolean> = Object.freeze(Object.create(null) as Record<string, boolean>);
const useIsomorphicLayoutEffect = typeof window !== "undefined" ? useLayoutEffect : useEffect;

// Runs synchronously during HTML parsing (before first paint and before deferred
// module hydration) so persisted sidebar expansion from sessionStorage never
// shifts lower .docs-group rows on reload or same-tab document navigation.
const SIDEBAR_GROUPS_SYNC_SCRIPT = [
  "(function(){try{",
  `var r=window.sessionStorage.getItem(${JSON.stringify(GROUPS_STORAGE_KEY)});`,
  "if(!r)return;",
  "var o=JSON.parse(r);",
  'if(!o||typeof o!=="object"||Array.isArray(o))return;',
  'var n=document.getElementById("docs-sidebar-nav");',
  "if(!n)return;",
  'var gs=n.querySelectorAll(".docs-group[data-group]");',
  "for(var i=0;i<gs.length;i++){",
  'var g=gs[i],k=g.getAttribute("data-group");',
  'if(!k||!Object.prototype.hasOwnProperty.call(o,k)||typeof o[k]!=="boolean")continue;',
  'var b=g.querySelector(".docs-group-btn");',
  'var a=!!(b&&b.getAttribute("data-has-active")==="true");',
  "var e=a?true:o[k];",
  'if(e)g.setAttribute("data-expanded","true");else g.removeAttribute("data-expanded");',
  'if(b)b.setAttribute("aria-expanded",e?"true":"false");',
  'var c=g.querySelector(".docs-group-count");',
  'if(c){c.hidden=e;c.style.display=e?"none":"";}',
  'var l=g.querySelector(".docs-group-items");',
  'if(l){l.hidden=!e;l.style.display=e?"":"none";}',
  "}",
  "}catch(_e){}})();",
].join("");

function readStoredGroupOverrides(): Record<string, boolean> {
  const clean = Object.create(null) as Record<string, boolean>;
  try {
    const raw = window.sessionStorage.getItem(GROUPS_STORAGE_KEY);
    if (!raw) return clean;
    const parsed = JSON.parse(raw) as unknown;
    if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
      for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
        if (typeof v === "boolean") clean[k] = v;
      }
    }
  } catch {
    // Ignore storage read errors.
  }
  return clean;
}

function writeStoredGroupOverrides(map: Record<string, boolean>): void {
  try {
    window.sessionStorage.setItem(GROUPS_STORAGE_KEY, JSON.stringify(map));
  } catch {
    // Ignore storage write errors.
  }
}

type SheetMode = "nav" | "toc" | null;

function groupAnchorKey(group: string): string {
  return group.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "") || "group";
}

function classifyInlineHref(raw: string): "internal" | "external" | null {
  if (!raw || /[\u0000-\u001f\u007f]/.test(raw)) return null;
  if (raw.startsWith("/") && !raw.startsWith("//") && !raw.startsWith("/\\")) {
    return "internal";
  }
  if (raw.startsWith("https://")) {
    try {
      const parsed = new URL(raw);
      return parsed.protocol === "https:" && parsed.hostname.length > 0 ? "external" : null;
    } catch {
      return null;
    }
  }
  return null;
}

function normalizeInternalHref(raw: string): string {
  const splitIdx = raw.search(/[?#]/);
  const path = splitIdx >= 0 ? raw.slice(0, splitIdx) : raw;
  const suffix = splitIdx >= 0 ? raw.slice(splitIdx) : "";
  if (
    /^\/(?:docs(?:\/.*)?|api|playground)$/.test(path) &&
    !path.endsWith("/") &&
    !/\/[^/]+\.[a-z0-9]+$/i.test(path)
  ) {
    return `${path}/${suffix}`;
  }
  return raw;
}

function DocInlineLink({ href, children }: { href: string; children: ReactNode }) {
  return (
    <Link href={href} className="doc-inline-link">
      {children}
    </Link>
  );
}

/**
 * Scans an inline Markdown link starting at `start` (`text[start] === "["`).
 * Handles balanced `[...]` and backtick code spans inside labels, rejects
 * newlines or empty/whitespace-only labels, and reads balanced `(...)` URLs.
 */
function parseInlineLink(text: string, start: number): { label: string; url: string; end: number } | null {
  let i = start + 1;
  let bracketDepth = 1;
  while (i < text.length && bracketDepth > 0) {
    const ch = text[i];
    if (ch === "\n") return null;
    if (ch === "`") {
      const closeTick = text.indexOf("`", i + 1);
      if (closeTick > i + 1) {
        if (text.slice(i + 1, closeTick).includes("\n")) return null;
        i = closeTick + 1;
        continue;
      }
    } else if (ch === "[") {
      bracketDepth++;
    } else if (ch === "]") {
      bracketDepth--;
      if (bracketDepth === 0) break;
    }
    i++;
  }
  if (bracketDepth !== 0) return null;
  const label = text.slice(start + 1, i);
  if (label.trim().length === 0) return null;
  if (text[i + 1] !== "(") return null;

  let j = i + 2;
  let parenDepth = 1;
  while (j < text.length && parenDepth > 0) {
    const ch = text[j];
    if (/\s/.test(ch)) return null;
    if (ch === "(") parenDepth++;
    else if (ch === ")") {
      parenDepth--;
      if (parenDepth === 0) break;
    }
    j++;
  }
  if (parenDepth !== 0) return null;
  const url = text.slice(i + 2, j);
  if (!url) return null;
  return { label, url, end: j + 1 };
}

/** Safely renders inline `code`, **bold**, and internal/HTTPS links without raw HTML injection. */
function renderInline(text?: string, allowLinks = true): ReactNode {
  if (!text) return null;
  const nodes: ReactNode[] = [];
  let plain = "";
  let key = 0;
  const flushPlain = () => {
    if (plain) {
      nodes.push(<Fragment key={key++}>{plain}</Fragment>);
      plain = "";
    }
  };

  let i = 0;
  while (i < text.length) {
    const ch = text[i];
    if (ch === "`") {
      const close = text.indexOf("`", i + 1);
      if (close > i + 1) {
        flushPlain();
        nodes.push(
          <code key={key++} className="inline-code">
            {text.slice(i + 1, close)}
          </code>
        );
        i = close + 1;
        continue;
      }
    } else if (ch === "*" && text[i + 1] === "*" && text[i + 2] !== "*") {
      const close = text.indexOf("**", i + 2);
      if (close > i + 2 && !text.slice(i + 2, close).includes("*")) {
        flushPlain();
        nodes.push(<strong key={key++}>{renderInline(text.slice(i + 2, close), allowLinks)}</strong>);
        i = close + 2;
        continue;
      }
    } else if (allowLinks && ch === "[") {
      const link = parseInlineLink(text, i);
      if (link) {
        const kind = classifyInlineHref(link.url);
        if (kind === "internal") {
          flushPlain();
          nodes.push(
            <DocInlineLink key={key++} href={normalizeInternalHref(link.url)}>
              {renderInline(link.label, false)}
            </DocInlineLink>
          );
          i = link.end;
          continue;
        }
        if (kind === "external") {
          flushPlain();
          nodes.push(
            <a
              key={key++}
              href={link.url}
              target="_blank"
              rel="noreferrer"
              className="doc-inline-link"
            >
              {renderInline(link.label, false)}
            </a>
          );
          i = link.end;
          continue;
        }
        plain += text.slice(i, link.end);
        i = link.end;
        continue;
      }
    }
    plain += ch;
    i++;
  }

  if (nodes.length === 0) return plain;
  flushPlain();
  return nodes;
}

function renderBlock(block: DocBlock, idx: number, headingIds: Map<number, string>): ReactNode {
  if (block.kind === "code-compare") {
    return (
      <CodeCompareBlock
        key={idx}
        left={block.left}
        right={block.right}
        defaultMode={block.defaultMode}
      />
    );
  }

  switch (block.type) {
    case "p":
      return <p key={idx}>{renderInline(block.text)}</p>;
    case "h2":
      return (
        <h2 key={idx} id={headingIds.get(idx) ?? block.id}>
          {block.text}
        </h2>
      );
    case "h3":
      return (
        <h3 key={idx} id={headingIds.get(idx) ?? block.id}>
          {block.text}
        </h3>
      );
    case "code-compare":
      if (!block.left || !block.right) return null;
      return (
        <CodeCompareBlock
          key={idx}
          left={block.left}
          right={block.right}
          defaultMode={block.defaultMode}
          disclosureLabel={block.disclosureLabel}
          disclosureCode={block.disclosureCode}
        />
      );
    case "code":
      return (
        <CodeBlock
          key={idx}
          code={block.code}
          lang={block.lang ?? "blood"}
          label={block.label}
          tabs={block.tabs}
          compare={block.compare}
          highlightLines={block.highlightLines}
          disclosureLabel={block.disclosureLabel}
          disclosureCode={block.disclosureCode}
        />
      );
    case "callout":
      return (
        <div key={idx} className={`callout ${block.tone === "warn" ? "is-warn" : ""}`}>
          {block.title && <strong>{block.title}</strong>}
          <p>{renderInline(block.text)}</p>
        </div>
      );
    case "list":
      return (
        <ul key={idx}>
          {(block.items ?? []).map((it, i) => (
            <li key={i}>{renderInline(it)}</li>
          ))}
        </ul>
      );
    case "steps":
      return (
        <ol key={idx} className="doc-steps">
          {(block.steps ?? []).map((step, i) => (
            <li key={i} className="doc-step">
              <span className="doc-step-num mono" aria-hidden="true">
                {i + 1}
              </span>
              <div className="doc-step-body">
                <strong>{step.title}</strong>
                <p>{renderInline(step.text)}</p>
              </div>
            </li>
          ))}
        </ol>
      );
    case "files":
      return (
        <div key={idx} className="doc-files" role="group" aria-label={block.filesTitle ? `Files in ${block.filesTitle}` : "File layout"}>
          {block.filesTitle && <div className="doc-files-bar mono">{block.filesTitle}</div>}
          <ul className="doc-files-list">
            {(block.files ?? []).map((entry, i) => (
              <li
                key={i}
                className={`doc-file-row ${entry.dir ? "is-dir" : ""}`}
                style={entry.depth ? { paddingLeft: `${14 + entry.depth * 18}px` } : undefined}
              >
                <span className="doc-file-name mono">
                  {entry.dir ? <IconFolder size={13} /> : <IconFile size={13} />}
                  <span>{entry.path}</span>
                </span>
                {entry.note && <span className="doc-file-note">{renderInline(entry.note)}</span>}
              </li>
            ))}
          </ul>
        </div>
      );
    case "demo":
      return block.demo ? <DemoStage key={idx} demo={block.demo} /> : null;
    case "table":
      return (
        <div key={idx} className="doc-table-wrap">
          <table className="doc-table">
            {block.headers && (
              <thead>
                <tr>
                  {block.headers.map((h) => (
                    <th key={h}>{h}</th>
                  ))}
                </tr>
              </thead>
            )}
            <tbody>
              {(block.rows ?? []).map((row, ri) => (
                <tr key={ri}>
                  {row.map((cell, ci) => (
                    <td key={ci}>{ci === 0 ? cell : renderInline(cell)}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      );
    case "coming-from-matrix":
      return <ComingFromHub key={idx} />;
  }
}

export function DocsPage({ slug }: { slug?: string }) {
  const { navigate } = useRoute();
  const activeSlug = resolveDocSlug(slug) ?? DOC_PAGES[0].slug;
  const doc = DOC_BY_SLUG[activeSlug] ?? DOC_PAGES[0];
  const curIdx = DOC_PAGES.findIndex((d) => d.slug === doc.slug);
  const prev = curIdx > 0 ? DOC_PAGES[curIdx - 1] : null;
  const next = curIdx < DOC_PAGES.length - 1 ? DOC_PAGES[curIdx + 1] : null;

  useEffect(() => {
    if (slug && DOC_ALIASES[slug]) {
      const suffix = typeof window !== "undefined" ? `${window.location.search}${window.location.hash}` : "";
      navigate(`/docs/${DOC_ALIASES[slug]}/${suffix}`, { replace: true });
    }
  }, [slug, navigate]);

  const { headings, idsByIndex } = useMemo(() => collectDocHeadings(doc.blocks), [doc.blocks]);
  const hasToc = headings.length >= 2;
  const activeHeadingId = useActiveHeading(hasToc ? headings : []);

  const activeTocLabel = useMemo(() => {
    if (!hasToc) return "";
    const firstId = headings[0]?.id;
    if (!activeHeadingId || activeHeadingId === firstId) return "On this page";
    const match = headings.find((h) => h.id === activeHeadingId);
    return match ? match.text : "On this page";
  }, [activeHeadingId, hasToc, headings]);

  const groupedPages = useMemo(() => {
    const groups = Array.from(new Set(DOC_PAGES.map((d) => d.group)));
    return groups.map((group) => ({
      group,
      pages: DOC_PAGES.filter((d) => d.group === group),
    }));
  }, []);

  const [groupOverrides, setGroupOverrides] = useState<Record<string, boolean>>(EMPTY_GROUP_OVERRIDES);
  const [sheetMode, setSheetMode] = useState<SheetMode>(null);
  const sheetRef = useRef<HTMLDivElement | null>(null);
  const hasSyncedGroupsRef = useRef(false);

  // Sync persisted accordion overrides and force the active guide's group open
  // before paint so hydration and client-side mounts never shift the sidebar.
  useIsomorphicLayoutEffect(() => {
    setSheetMode(null);
    if (!hasSyncedGroupsRef.current) {
      hasSyncedGroupsRef.current = true;
      const stored = readStoredGroupOverrides();
      let changed = false;
      if (doc.group && stored[doc.group] === false) {
        stored[doc.group] = true;
        changed = true;
      }
      if (changed) writeStoredGroupOverrides(stored);
      if (Object.keys(stored).length > 0) {
        setGroupOverrides(stored);
      }
      return;
    }
    if (doc.group) {
      setGroupOverrides((prevMap) => {
        if (prevMap[doc.group] === false) {
          const updated = Object.assign(Object.create(null) as Record<string, boolean>, prevMap);
          updated[doc.group] = true;
          writeStoredGroupOverrides(updated);
          return updated;
        }
        return prevMap;
      });
    }
  }, [doc.slug, doc.group]);

  useEffect(() => {
    if (!sheetMode) return;
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";

    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setSheetMode(null);
    };
    window.addEventListener("keydown", onKey);

    const mq = typeof window.matchMedia === "function" ? window.matchMedia("(min-width: 961px)") : null;
    const onResize = () => {
      if (mq?.matches) setSheetMode(null);
    };
    mq?.addEventListener("change", onResize);

    const rafId = requestAnimationFrame(() => {
      const activeEl = sheetRef.current?.querySelector<HTMLElement>('[data-active="true"]');
      activeEl?.scrollIntoView({ block: "nearest" });
    });

    return () => {
      cancelAnimationFrame(rafId);
      document.body.style.overflow = prevOverflow;
      window.removeEventListener("keydown", onKey);
      mq?.removeEventListener("change", onResize);
    };
  }, [sheetMode]);

  const isGroupExpanded = (group: string): boolean => {
    if (Object.prototype.hasOwnProperty.call(groupOverrides, group)) {
      return Boolean(groupOverrides[group]);
    }
    if (group === COMING_FROM_GROUP) {
      return doc.group === COMING_FROM_GROUP;
    }
    return true;
  };

  const toggleGroup = (group: string) => {
    const nextExpanded = !isGroupExpanded(group);
    setGroupOverrides((prevMap) => {
      const updated = Object.assign(Object.create(null) as Record<string, boolean>, prevMap);
      updated[group] = nextExpanded;
      writeStoredGroupOverrides(updated);
      return updated;
    });
  };

  const renderSidebarNav = (idPrefix: string) => (
    <nav id={`${idPrefix}-nav`} className="docs-nav" aria-label="Documentation guides">
      {groupedPages.map(({ group, pages }) => {
        const expanded = isGroupExpanded(group);
        const listId = `${idPrefix}-group-${groupAnchorKey(group)}`;
        const hasActiveChild = pages.some((p) => p.slug === doc.slug);
        return (
          <div
            key={group}
            className="docs-group"
            data-group={group}
            data-expanded={expanded || undefined}
            suppressHydrationWarning
          >
            <button
              type="button"
              className="docs-group-btn"
              aria-expanded={expanded}
              aria-controls={listId}
              data-has-active={hasActiveChild || undefined}
              onClick={() => toggleGroup(group)}
              suppressHydrationWarning
            >
              <span className="docs-group-left">
                <IconChevron size={11} className="docs-group-chev" />
                <span className="docs-group-lbl">{group}</span>
              </span>
              <span
                className="docs-group-count tnum"
                hidden={expanded}
                style={expanded ? { display: "none" } : undefined}
                suppressHydrationWarning
              >
                {group === COMING_FROM_GROUP ? pages.filter((p) => p.slug !== "coming-from").length : pages.length}
              </span>
            </button>
            <div
              id={listId}
              className="docs-group-items"
              hidden={!expanded}
              style={expanded ? undefined : { display: "none" }}
              suppressHydrationWarning
            >
              {pages.map((page) => {
                const isActive = page.slug === doc.slug;
                return (
                  <Link
                    key={page.slug}
                    href={`/docs/${page.slug}/`}
                    className="docs-link"
                    data-active={isActive}
                    aria-current={isActive ? "page" : undefined}
                    onClick={() => setSheetMode(null)}
                  >
                    <span className="docs-link-text">{page.short}</span>
                  </Link>
                );
              })}
            </div>
          </div>
        );
      })}
    </nav>
  );

  return (
    <div className="wrap docs-frame" data-has-toc={hasToc ? "true" : "false"}>
      <div className="docs-mobile-bar" role="region" aria-label="Guide navigation">
        <button
          type="button"
          className="docs-mobile-btn is-guides"
          aria-expanded={sheetMode === "nav"}
          aria-controls="docs-mobile-sheet"
          aria-label={`Guides, current page ${doc.short}`}
          data-open={sheetMode === "nav" || undefined}
          onClick={() => setSheetMode((m) => (m === "nav" ? null : "nav"))}
        >
          <IconMenu size={14} className="docs-mobile-icon" />
          <span className="docs-mobile-fade">
            <span className="docs-mobile-kicker">Guides</span>
            <span className="docs-mobile-sep" aria-hidden="true">
              /
            </span>
            <span className="docs-mobile-cur">{doc.short}</span>
          </span>
        </button>

        {hasToc && (
          <button
            type="button"
            className="docs-mobile-btn is-toc"
            aria-expanded={sheetMode === "toc"}
            aria-controls="docs-mobile-sheet"
            aria-label="On this page"
            data-open={sheetMode === "toc" || undefined}
            onClick={() => setSheetMode((m) => (m === "toc" ? null : "toc"))}
          >
            <span className="docs-mobile-fade">{activeTocLabel}</span>
            <IconChevron size={12} className="docs-mobile-chev" />
          </button>
        )}
      </div>

      {sheetMode !== null && (
        <>
          <div className="docs-sheet-backdrop" aria-hidden="true" onClick={() => setSheetMode(null)} />
          <div
            ref={sheetRef}
            id="docs-mobile-sheet"
            className="docs-sheet"
            role="dialog"
            aria-modal="true"
            aria-label={sheetMode === "nav" ? "Documentation guides" : "On this page"}
          >
            {sheetMode === "nav" ? (
              renderSidebarNav("docs-sheet")
            ) : (
              <DocsToc
                headings={headings}
                activeId={activeHeadingId}
                variant="sheet"
                onNavigate={() => setSheetMode(null)}
              />
            )}
          </div>
        </>
      )}

      <aside className="docs-rail" aria-label="Documentation">
        {renderSidebarNav("docs-sidebar")}
        <script dangerouslySetInnerHTML={{ __html: SIDEBAR_GROUPS_SYNC_SCRIPT }} />
      </aside>

      <article className="docs-article" data-slug={doc.slug}>
        <div className="docs-meta">
          <span>{doc.group}</span>
          <span className="docs-meta-sep" aria-hidden="true">
            ·
          </span>
          <span className="tnum">{doc.readTime.includes("min") ? `${doc.readTime} read` : doc.readTime}</span>
        </div>
        <h1 className="docs-h1">{doc.title}</h1>
        <p className="docs-lead">{doc.summary}</p>

        {hasToc && <DocsToc headings={headings} activeId={activeHeadingId} variant="inline" />}

        {doc.blocks.map((block, idx) => renderBlock(block, idx, idsByIndex))}

        <nav className="docs-pager" aria-label="Adjacent guides">
          {prev ? (
            <Link href={`/docs/${prev.slug}/`} className="pager-link">
              <small>← Previous</small>
              <span>{prev.short}</span>
            </Link>
          ) : (
            <span />
          )}
          {next ? (
            <Link href={`/docs/${next.slug}/`} className="pager-link" style={{ textAlign: "right" }}>
              <small>Next →</small>
              <span>{next.short}</span>
            </Link>
          ) : (
            <Link href="/api/" className="pager-link" style={{ textAlign: "right" }}>
              <small>Next →</small>
              <span>SDK Reference</span>
            </Link>
          )}
        </nav>
      </article>

      {hasToc && <DocsToc headings={headings} activeId={activeHeadingId} variant="rail" />}
    </div>
  );
}
