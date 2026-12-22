import { useState, type ReactNode } from "react";
import { highlightCode, type CodeLang } from "../lib/highlight";
import { IconCheck, IconChevron, IconCopy } from "./Icons";

export function Keycap({ children }: { children: ReactNode }) {
  return <kbd className="kbd">{children}</kbd>;
}

export type TagTone = "neutral" | "ink" | "ok" | "warn" | "danger" | "info" | "modeled";

export function StatusTag({ tone = "neutral", children }: { tone?: TagTone; children: ReactNode }) {
  const cls = tone === "neutral" ? "tag" : `tag tag-${tone}`;
  return <span className={cls}>{children}</span>;
}

export function CopyButton({
  text,
  label = "Copy",
  ariaLabel,
}: {
  text: string;
  label?: string;
  ariaLabel?: string;
}) {
  const [copied, setCopied] = useState(false);

  const onCopy = async () => {
    let ok = false;
    try {
      if (navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
        await navigator.clipboard.writeText(text);
        ok = true;
      }
    } catch {
      ok = false;
    }
    if (!ok) {
      try {
        const ta = document.createElement("textarea");
        ta.value = text;
        ta.setAttribute("readonly", "");
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        ok = document.execCommand("copy");
        document.body.removeChild(ta);
      } catch {
        ok = false;
      }
    }
    if (ok) {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }
  };

  const buttonLabel = ariaLabel ?? label;

  return (
    <button type="button" className="copy-btn" data-copied={copied} onClick={onCopy} aria-label={copied ? "Copied" : buttonLabel}>
      {copied ? <IconCheck size={12} /> : <IconCopy size={12} />}
      <span className="copy-btn-lbl">
        <span className={copied ? "is-hidden" : undefined}>{label}</span>
        <span className={copied ? undefined : "is-hidden"} aria-hidden={!copied}>Copied</span>
      </span>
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
  disclosureCode?: { lang: CodeLang; code: string; label?: string };
  compact?: boolean;
}) {
  const [tabIdx, setTabIdx] = useState(0);
  const [open, setOpen] = useState(false);
  const hasTabs = Boolean(tabs && tabs.length > 1);
  const active = tabs && tabs.length > 0 ? tabs[tabIdx] ?? tabs[0] : { label: label ?? lang, lang, code: code ?? "" };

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
        {hasTabs && tabs ? (
          <div className="code-stack">
            {tabs.map((t, i) => (
              <pre
                key={t.label}
                className={`code-pre ${i === tabIdx ? "" : "is-hidden"}`}
                aria-hidden={i !== tabIdx || undefined}
                tabIndex={i === tabIdx ? undefined : -1}
              >
                <code dangerouslySetInnerHTML={{ __html: highlightCode(t.code, t.lang) }} />
              </pre>
            ))}
          </div>
        ) : (
          <pre className="code-pre">
            <code dangerouslySetInnerHTML={{ __html: highlightCode(active.code, active.lang) }} />
          </pre>
        )}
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
              <CodeBlock code={disclosureCode.code} lang={disclosureCode.lang} label={disclosureCode.label ?? disclosureCode.lang} />
            </div>
          )}
        </div>
      )}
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
