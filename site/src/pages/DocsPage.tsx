import { Fragment, useEffect, useState, type ReactNode } from "react";
import { DemoStage } from "../components/DemoStage";
import { IconChevron, IconFile, IconFolder, IconMenu } from "../components/Icons";
import { CodeBlock } from "../components/Primitives";
import { DOC_ALIASES, DOC_BY_SLUG, DOC_PAGES, resolveDocSlug, type DocBlock } from "../data/docsData";
import { Link, useRoute } from "../lib/router";

/** Safely renders inline `code` and **bold** spans without raw HTML injection. */
function renderInline(text?: string): ReactNode {
  if (!text) return null;
  const parts = text.split(/(`[^`]+`|\*\*[^*]+\*\*)/g);
  if (parts.length === 1) return text;
  return parts.map((part, i) => {
    if (part.startsWith("`") && part.endsWith("`") && part.length > 2) {
      return (
        <code key={i} className="inline-code">
          {part.slice(1, -1)}
        </code>
      );
    }
    if (part.startsWith("**") && part.endsWith("**") && part.length > 4) {
      return <strong key={i}>{part.slice(2, -2)}</strong>;
    }
    return <Fragment key={i}>{part}</Fragment>;
  });
}

function renderBlock(block: DocBlock, idx: number) {
  switch (block.type) {
    case "p":
      return <p key={idx}>{renderInline(block.text)}</p>;
    case "h2":
      return (
        <h2 key={idx} id={block.id}>
          {block.text}
        </h2>
      );
    case "h3":
      return (
        <h3 key={idx} id={block.id}>
          {block.text}
        </h3>
      );
    case "code":
      return (
        <CodeBlock
          key={idx}
          code={block.code}
          lang={block.lang ?? "blood"}
          label={block.label}
          tabs={block.tabs}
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
      navigate(`/docs/${DOC_ALIASES[slug]}`, { replace: true });
    }
  }, [slug, navigate]);

  const [navOpen, setNavOpen] = useState(false);

  useEffect(() => {
    setNavOpen(false);
  }, [doc.slug]);

  useEffect(() => {
    if (!navOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setNavOpen(false);
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [navOpen]);

  const groups = Array.from(new Set(DOC_PAGES.map((d) => d.group)));

  return (
    <div className="wrap docs-frame">
      <aside className="docs-rail" data-open={navOpen || undefined} aria-label="Documentation">
        <button
          type="button"
          className="mobile-rail-toggle"
          aria-expanded={navOpen}
          aria-controls="docs-sidebar-nav"
          aria-label={`Documentation menu, current page ${doc.group} ${doc.short}`}
          onClick={() => setNavOpen((v) => !v)}
        >
          <span className="mobile-rail-left">
            <IconMenu size={15} />
            <span className="mobile-rail-group">{doc.group}</span>
            <span className="mobile-rail-sep" aria-hidden="true">/</span>
            <span className="mobile-rail-cur">{doc.short}</span>
          </span>
          <IconChevron size={13} className="mobile-rail-chev" />
        </button>
        <nav id="docs-sidebar-nav" className="docs-nav" aria-label="Documentation guides">
          {groups.map((group) => (
            <div key={group} className="docs-group">
              <div className="docs-group-lbl">{group}</div>
              {DOC_PAGES.filter((d) => d.group === group).map((page) => {
                const isActive = page.slug === doc.slug;
                return (
                  <Link
                    key={page.slug}
                    href={`/docs/${page.slug}`}
                    className="docs-link"
                    data-active={isActive}
                    aria-current={isActive ? "page" : undefined}
                    onClick={() => setNavOpen(false)}
                  >
                    {page.short}
                  </Link>
                );
              })}
            </div>
          ))}
        </nav>
      </aside>

      <article className="docs-article">
        <div className="docs-meta">
          <span>{doc.group}</span>
          <span className="docs-meta-sep" aria-hidden="true">·</span>
          <span className="tnum">{doc.readTime} read</span>
        </div>
        <h1 className="docs-h1">{doc.title}</h1>
        <p className="docs-lead">{doc.summary}</p>

        {doc.blocks.map(renderBlock)}

        <nav className="docs-pager" aria-label="Adjacent guides">
          {prev ? (
            <Link href={`/docs/${prev.slug}`} className="pager-link">
              <small>← Previous</small>
              <span>{prev.short}</span>
            </Link>
          ) : (
            <span />
          )}
          {next ? (
            <Link href={`/docs/${next.slug}`} className="pager-link" style={{ textAlign: "right" }}>
              <small>Next →</small>
              <span>{next.short}</span>
            </Link>
          ) : (
            <Link href="/api" className="pager-link" style={{ textAlign: "right" }}>
              <small>Next →</small>
              <span>SDK Reference</span>
            </Link>
          )}
        </nav>
      </article>
    </div>
  );
}