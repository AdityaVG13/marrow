import { useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { NBT_COMPONENT_SAMPLES } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { CopyButton } from "./Primitives";
import { StatusTag } from "./StatusTag";

export function CrossVersionNbtBeat() {
  const uid = useId();
  const [sampleId, setSampleId] = useState<string>(
    NBT_COMPONENT_SAMPLES[0]?.id ?? "diamond-pickaxe"
  );
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const activeSample =
    NBT_COMPONENT_SAMPLES.find((s) => s.id === sampleId) ?? NBT_COMPONENT_SAMPLES[0]!;

  const highlighted = useMemo(
    () =>
      NBT_COMPONENT_SAMPLES.map((sample) => ({
        id: sample.id,
        legacyHtml: highlightCode(sample.legacy1710, "java"),
        mcp1Html: highlightCode(sample.mcp1, "blood"),
        modernHtml: highlightCode(sample.modern2612, "java"),
      })),
    []
  );

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % NBT_COMPONENT_SAMPLES.length;
    else if (e.key === "ArrowLeft")
      next = (idx - 1 + NBT_COMPONENT_SAMPLES.length) % NBT_COMPONENT_SAMPLES.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = NBT_COMPONENT_SAMPLES.length - 1;
    if (next === null) return;
    e.preventDefault();
    const target = NBT_COMPONENT_SAMPLES[next];
    if (!target) return;
    setSampleId(target.id);
    tabRefs.current[next]?.focus();
  };

  return (
    <div className="stage-shell nbt-dual">
      {NBT_COMPONENT_SAMPLES.length > 1 && (
        <div className="stage-bar nbt-dual-bar">
          <div className="tabs nbt-dual-tabs" role="tablist" aria-label="Cross-version item sample">
            {NBT_COMPONENT_SAMPLES.map((sample, idx) => {
              const isActive = sample.id === activeSample.id;
              return (
                <button
                  key={sample.id}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  id={`${uid}-nbt-tab-${sample.id}`}
                  type="button"
                  role="tab"
                  className="tab"
                  aria-selected={isActive}
                  aria-controls={`${uid}-nbt-panel`}
                  tabIndex={isActive ? 0 : -1}
                  data-active={isActive}
                  onClick={() => setSampleId(sample.id)}
                  onKeyDown={(e) => onTabKeyDown(e, idx)}
                >
                  {sample.label}
                </button>
              );
            })}
          </div>

          <div className="stage-bar-cap nbt-dual-item-id">
            {NBT_COMPONENT_SAMPLES.map((sample) => {
              const isActive = sample.id === activeSample.id;
              return (
                <span
                  key={sample.id}
                  className={`mono ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                >
                  {sample.itemId}
                </span>
              );
            })}
          </div>
        </div>
      )}

      <div
        id={`${uid}-nbt-panel`}
        role="tabpanel"
        aria-labelledby={`${uid}-nbt-tab-${activeSample.id}`}
        className="nbt-dual-grid"
      >
        <div className="code-wrap nbt-dual-pane is-legacy">
          <div className="code-bar">
            <div className="pg-bar-tags">
              <span className="code-lang">1.7.10 legacy</span>
              <StatusTag>damage + NBTTagCompound</StatusTag>
            </div>
            <CopyButton text={activeSample.legacy1710} ariaLabel="Copy 1.7.10 NBT sample" />
          </div>
          <div className="code-stack">
            {highlighted.map((entry) => {
              const isActive = entry.id === activeSample.id;
              return (
                <pre
                  key={entry.id}
                  className={`code-pre ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                  tabIndex={isActive ? undefined : -1}
                >
                  <code dangerouslySetInnerHTML={{ __html: entry.legacyHtml }} />
                </pre>
              );
            })}
          </div>
        </div>

        <div className="nbt-dual-arrow" aria-hidden="true">
          <span className="mono">&lt;-&gt;</span>
        </div>

        <div className="code-wrap nbt-dual-pane is-mcp1 nbt-dual-bridge">
          <div className="code-bar">
            <div className="pg-bar-tags">
              <span className="code-lang">MCP1 · ComponentPatch</span>
              <StatusTag tone="ink">meta_id: u32</StatusTag>
            </div>
            <CopyButton text={activeSample.mcp1} ariaLabel="Copy MCP1 canonical patch sample" />
          </div>
          <div className="code-stack">
            {highlighted.map((entry) => {
              const isActive = entry.id === activeSample.id;
              return (
                <pre
                  key={entry.id}
                  className={`code-pre ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                  tabIndex={isActive ? undefined : -1}
                >
                  <code dangerouslySetInnerHTML={{ __html: entry.mcp1Html }} />
                </pre>
              );
            })}
          </div>
          <p className="stack-note mono tnum nbt-dual-bridge-meta">
            12 B header + 16 B/entry · sorted by xxh64(key_id, 0) · 0 = META_ID_EMPTY
          </p>
        </div>

        <div className="nbt-dual-arrow" aria-hidden="true">
          <span className="mono">&lt;-&gt;</span>
        </div>

        <div className="code-wrap nbt-dual-pane is-modern">
          <div className="code-bar">
            <div className="pg-bar-tags">
              <span className="code-lang">1.21.1 / 26.1.2</span>
              <StatusTag tone="ok">DataComponentPatch</StatusTag>
            </div>
            <CopyButton text={activeSample.modern2612} ariaLabel="Copy 26.1.2 DataComponentPatch sample" />
          </div>
          <div className="code-stack">
            {highlighted.map((entry) => {
              const isActive = entry.id === activeSample.id;
              return (
                <pre
                  key={entry.id}
                  className={`code-pre ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                  tabIndex={isActive ? undefined : -1}
                >
                  <code dangerouslySetInnerHTML={{ __html: entry.modernHtml }} />
                </pre>
              );
            })}
          </div>
        </div>
      </div>

      <div className="hero-caption-stack nbt-dual-sample-note" aria-live="polite">
        {NBT_COMPONENT_SAMPLES.map((sample) => {
          const isActive = sample.id === activeSample.id;
          return (
            <p
              key={sample.id}
              className={`hero-caption ${isActive ? "" : "is-hidden"}`}
              aria-hidden={!isActive || undefined}
            >
              {sample.note}
            </p>
          );
        })}
      </div>

      <p className="nbt-dual-note">
        NBT strings preserve exact Java Modified UTF-8 (JVM Spec 4.4.7) via{" "}
        <code className="inline-code">packages/core/prim</code>: <code className="inline-code">U+0000</code>{" "}
        encodes as <code className="inline-code">0xC0 0x80</code>, and supplementary code points (
        <code className="inline-code">U+10000..U+10FFFF</code>) round-trip as 6-byte CESU-8
        surrogate pairs while rejecting raw NUL, lone surrogates, and other overlong sequences.
      </p>
    </div>
  );
}
