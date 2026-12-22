import { useEffect, useRef, useState } from "react";
import { CodeBlock, StatusTag } from "../components/Primitives";
import { DOC_BY_SLUG, DOC_PAGES, type DocBlock } from "../data/docsData";
import { Link } from "../lib/router";

function renderBlock(block: DocBlock, idx: number) {
  switch (block.type) {
    case "p":
      return <p key={idx}>{block.text}</p>;
    case "h2":
      return <h2 key={idx} id={block.id}>{block.text}</h2>;
    case "h3":
      return <h3 key={idx} id={block.id}>{block.text}</h3>;
    case "code":
      return (
        <CodeBlock
          key={idx}
          code={block.code}
          lang={block.lang ?? "blood"}
          tabs={block.tabs}
          disclosureLabel={block.disclosureLabel}
          disclosureCode={block.disclosureCode}
        />
      );
    case "callout":
      return (
        <div key={idx} className={`callout ${block.tone === "warn" ? "is-warn" : ""}`}>
          {block.title && <strong>{block.title}</strong>}
          <p>{block.text}</p>
        </div>
      );
    case "list":
      return (
        <ul key={idx}>
          {(block.items ?? []).map((it, i) => (
            <li key={i}>{it}</li>
          ))}
        </ul>
      );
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
                    <td key={ci}>{cell}</td>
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
  const activeSlug = slug && DOC_BY_SLUG[slug] ? slug : DOC_PAGES[0].slug;
  const doc = DOC_BY_SLUG[activeSlug] ?? DOC_PAGES[0];
  const curIdx = DOC_PAGES.findIndex((d) => d.slug === doc.slug);
  const prev = curIdx > 0 ? DOC_PAGES[curIdx - 1] : null;
  const next = curIdx < DOC_PAGES.length - 1 ? DOC_PAGES[curIdx + 1] : null;

  const navRef = useRef<HTMLElement | null>(null);
  const linkRefs = useRef<Record<string, HTMLAnchorElement | null>>({});
  const [indicatorY, setIndicatorY] = useState<number | null>(null);

  useEffect(() => {
    const el = linkRefs.current[doc.slug];
    const nav = navRef.current;
    if (el && nav) {
      setIndicatorY(el.offsetTop);
    }
  }, [doc.slug]);

  const groups = Array.from(new Set(DOC_PAGES.map((d) => d.group)));

  return (
    <div className="wrap docs-frame">
      <aside className="docs-rail" aria-label="Documentation">
        <nav className="docs-nav" ref={navRef}>
          {indicatorY !== null && (
            <div
              className="docs-rail-indicator"
              style={{ transform: `translateY(${indicatorY}px)` }}
              aria-hidden="true"
            />
          )}
          {groups.map((group) => (
            <div key={group} style={{ display: "contents" }}>
              <div className="docs-group-lbl">{group}</div>
              {DOC_PAGES.filter((d) => d.group === group).map((page) => (
                <Link
                  key={page.slug}
                  href={`/docs/${page.slug}`}
                  className="docs-link"
                  data-active={page.slug === doc.slug}
                  ref={(el) => {
                    linkRefs.current[page.slug] = el;
                  }}
                >
                  {page.short}
                </Link>
              ))}
            </div>
          ))}
        </nav>
      </aside>

      <article className="docs-article">
        <div className="docs-meta">
          <StatusTag>{doc.group}</StatusTag>
          <StatusTag tone="ink">{doc.readTime} read</StatusTag>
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