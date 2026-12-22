import { useState, type ReactNode } from "react";
import { highlightCode, type CodeLang } from "../lib/highlight";
import { IconCheck, IconChevron, IconCopy } from "./Icons";

export function SvgPatterns() {
  return (
    <svg className="svg-defs" aria-hidden="true">
      <defs>
        <pattern id="marrow-dm" width="6" height="6" patternUnits="userSpaceOnUse">
          <rect x="2" y="2" width="1.5" height="1.5" fill="rgba(242,242,239,0.22)" />
        </pattern>
        <pattern id="marrow-hatch" width="6" height="6" patternUnits="userSpaceOnUse">
          <path d="M-1,1 l2,-2 M0,6 l6,-6 M5,7 l2,-2" stroke="rgba(242,242,239,0.28)" strokeWidth="0.9" />
        </pattern>
      </defs>
    </svg>
  );
}

export function Keycap({ children, pressed }: { children: ReactNode; pressed?: boolean }) {
  return (
    <kbd className="kbd" data-pressed={pressed || undefined}>
      {children}
    </kbd>
  );
}

export type TagTone = "neutral" | "ink" | "ok" | "warn" | "danger" | "info" | "modeled";

export function StatusTag({ tone = "neutral", children }: { tone?: TagTone; children: ReactNode }) {
  const cls = tone === "neutral" ? "tag" : `tag tag-${tone}`;
  return <span className={cls}>{children}</span>;
}

export function CopyButton({ text, label = "Copy" }: { text: string; label?: string }) {
  const [copied, setCopied] = useState(false);

  const onCopy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      // Clipboard blocked in non-HTTPS contexts
    }
  };

  return (
    <button type="button" className="copy-btn" data-copied={copied} onClick={onCopy} aria-label={label}>
      {copied ? <IconCheck size={12} /> : <IconCopy size={12} />}
      <span>{copied ? "Copied" : label}</span>
    </button>
  );
}

export function CodeBlock({
  code,
  lang = "blood",
  label,
  tabs,
  disclosureLabel,
  disclosureCode,
  compact,
}: {
  code?: string;
  lang?: CodeLang;
  label?: string;
  tabs?: { label: string; lang: CodeLang; code: string }[];
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string };
  compact?: boolean;
}) {
  const [tabIdx, setTabIdx] = useState(0);
  const [open, setOpen] = useState(false);
  const active = tabs && tabs.length > 0 ? tabs[tabIdx] ?? tabs[0] : { label: label ?? lang, lang, code: code ?? "" };
  const html = highlightCode(active.code, active.lang);

  return (
    <div className="code-block-outer">
      <div className="code-wrap">
        {!compact && (
          <div className="code-bar">
            {tabs && tabs.length > 1 ? (
              <div className="whispers" role="tablist">
                {tabs.map((t, i) => (
                  <button
                    key={t.label}
                    type="button"
                    role="tab"
                    className="whisper"
                    aria-selected={i === tabIdx}
                    data-active={i === tabIdx}
                    onClick={() => setTabIdx(i)}
                  >
                    {t.label}
                  </button>
                ))}
              </div>
            ) : (
              <span className="code-lang">{active.label}</span>
            )}
            <CopyButton text={active.code} />
          </div>
        )}
        <pre className="code-pre">
          <code dangerouslySetInnerHTML={{ __html: html }} />
        </pre>
      </div>
      {disclosureLabel && disclosureCode && (
        <div>
          <button
            type="button"
            className="disclose-btn"
            aria-expanded={open}
            onClick={() => setOpen((v) => !v)}
          >
            <IconChevron size={12} />
            <span>{disclosureLabel}</span>
          </button>
          {open && (
            <div className="disclose-body">
              <CodeBlock code={disclosureCode.code} lang={disclosureCode.lang} label={disclosureCode.lang} />
            </div>
          )}
        </div>
      )}
    </div>
  );
}

export function DataBar({
  pct,
  tone = "ink",
  height = 14,
  dotHeadroom = true,
  hatch = false,
  minPx = 2,
}: {
  pct: number;
  tone?: "ink" | "muted" | "warn" | "modeled" | "hatched";
  height?: number;
  dotHeadroom?: boolean;
  hatch?: boolean;
  minPx?: number;
}) {
  const clamped = Math.max(0, Math.min(100, pct));
  const widthStyle = clamped === 0 ? "0%" : `max(${minPx}px, ${clamped.toFixed(2)}%)`;
  return (
    <div className="databar" style={{ height }}>
      {(dotHeadroom || hatch) && (
        <svg className="databar-svg" aria-hidden="true" preserveAspectRatio="none">
          <rect width="100%" height="100%" fill={hatch ? "url(#marrow-hatch)" : "url(#marrow-dm)"} />
        </svg>
      )}
      <div className={`databar-fill is-${tone}`} style={{ width: widthStyle }} />
    </div>
  );
}

export function ShareBar({ pct, muted }: { pct: number; muted?: boolean }) {
  const clamped = Math.max(0, Math.min(100, pct));
  return (
    <div className="sharebar">
      <div
        className="sharebar-fill"
        style={{
          width: clamped > 0 ? `max(2px, ${clamped.toFixed(2)}%)` : "0%",
          background: muted ? "var(--surface-4)" : "var(--ink)",
        }}
      />
    </div>
  );
}
