import { Fragment, useId, useRef, useState, type KeyboardEvent } from "react";
import { PIPELINE_METRICS } from "../data/benchmarks";
import { CLOT_SECTIONS } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { ShareBar } from "./Primitives";
import { StatusTag } from "./StatusTag";

const LEGACY_STEPS = ["Vanilla", "Loader", "Mixin", "300 nested JARs"] as const;
const MARROW_STEPS = ["Vanilla", "marrow-agent", "1 BLAKE3-verified .clot"] as const;

const HEADER_BYTES = 64;
const DIR_BYTES = 256;
const FIXED_PREAMBLE_BYTES = HEADER_BYTES + DIR_BYTES;
const ALIGN_BYTES = 64;
const TOTAL_EXAMPLE_BYTES =
  FIXED_PREAMBLE_BYTES + CLOT_SECTIONS.reduce((sum, s) => sum + s.bytes, 0);

function padIndex(id: number): string {
  return String(id).padStart(2, "0");
}

function formatSize(bytes: number): string {
  if (bytes >= 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`;
  }
  return `${bytes} B`;
}

export function ClotAnatomyBeat() {
  const uid = useId();
  const [sectId, setSectId] = useState<number>(0);
  const segRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const activeSect = CLOT_SECTIONS.find((s) => s.id === sectId) ?? CLOT_SECTIONS[0]!;

  const onSegKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % CLOT_SECTIONS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + CLOT_SECTIONS.length) % CLOT_SECTIONS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = CLOT_SECTIONS.length - 1;
    if (next === null) return;
    e.preventDefault();
    const target = CLOT_SECTIONS[next];
    if (!target) return;
    setSectId(target.id);
    segRefs.current[next]?.focus();
  };

  return (
    <div className="stack-wrap clot-16">
      <div
        className="stack-diagram clot-16-chain"
        role="region"
        aria-label="Legacy loader launch chain compared with Marrow"
      >
        <div className="stack-row is-legacy">
          <span className="stack-label">Legacy stack</span>
          <ol className="stack-chain" aria-label="Legacy launch layers">
            {LEGACY_STEPS.map((step, i) => (
              <Fragment key={step}>
                {i > 0 && (
                  <li className="stack-arrow" aria-hidden="true">
                    <IconArrowRight size={12} />
                  </li>
                )}
                <li className="stack-node">{step}</li>
              </Fragment>
            ))}
          </ol>
          <span className="stack-metric">Runtime bytecode patching</span>
        </div>

        <div className="stack-row is-marrow">
          <span className="stack-label">Marrow</span>
          <ol className="stack-chain" aria-label="Marrow launch layers">
            {MARROW_STEPS.map((step, i) => (
              <Fragment key={step}>
                {i > 0 && (
                  <li className="stack-arrow" aria-hidden="true">
                    <IconArrowRight size={12} />
                  </li>
                )}
                <li className={i === MARROW_STEPS.length - 1 ? "stack-node is-peak" : "stack-node"}>
                  {step}
                </li>
              </Fragment>
            ))}
          </ol>
          <span className="stack-metric is-strong tnum">
            <i className="stack-metric-dot" aria-hidden="true" />
            <span>
              {PIPELINE_METRICS.warmBootUs !== null
                ? `${PIPELINE_METRICS.warmBootUs.toFixed(1)} µs warm map + header`
                : "Unkeyed BLAKE3-256 check"}
            </span>
          </span>
        </div>

        <p className="stack-note tnum">
          <strong className="stack-note-lead">Offline packing receipt:</strong>{" "}
          <code className="inline-code">marrow fuse</code> builds a single{" "}
          <code className="inline-code">CLOTIMG1</code> image in{" "}
          {PIPELINE_METRICS.fuseColdMs.toFixed(3)} ms median across {PIPELINE_METRICS.modCount}{" "}
          synthetic manifests
          {PIPELINE_METRICS.clotBytes !== null
            ? ` (${(PIPELINE_METRICS.clotBytes / 1024).toFixed(0)} KiB)`
            : ""}
          . It does not compile Blood code or replace Minecraft's full JVM startup.
        </p>
      </div>

      <div className="bench clot-16-panel" role="region" aria-label="CLOTIMG1 16-section memory map">
        <div className="bench-bar clot-16-bar">
          <span className="pg-bar-title">
            pack.clot memory map{" "}
            <span className="mono tnum pg-bar-meta">
              (00..15 · {(TOTAL_EXAMPLE_BYTES / 1024).toFixed(1)} KiB example layout)
            </span>
          </span>
          <div className="pg-bar-tags">
            <StatusTag>CLOTIMG1</StatusTag>
            <StatusTag>BLAKE3-256</StatusTag>
            <StatusTag tone="ink">{ALIGN_BYTES} B aligned</StatusTag>
          </div>
        </div>

        <div className="pg-sect-body clot-16-body">
          <div
            className="clot-map clot-16-map"
            role="tablist"
            aria-label="CLOTIMG1 binary sections 00 through 15"
          >
            <div
              className="clot-seg is-header clot-16-seg-hdr"
              style={{ flexGrow: 18 }}
              title={`Header ${HEADER_BYTES} B (0x000..0x03F) + Directory ${DIR_BYTES} B (0x040..0x13F)`}
              aria-hidden="true"
            />
            {CLOT_SECTIONS.map((s, idx) => {
              const isActive = s.id === activeSect.id;
              return (
                <button
                  key={s.id}
                  ref={(el) => {
                    segRefs.current[idx] = el;
                  }}
                  id={`${uid}-clot-tab-${s.id}`}
                  type="button"
                  role="tab"
                  className={`clot-seg clot-16-seg ${s.group === "content" ? "is-content" : "is-core"}`}
                  aria-selected={isActive}
                  aria-controls={`${uid}-clot-panel-${s.id}`}
                  tabIndex={isActive ? 0 : -1}
                  data-active={isActive}
                  data-group={s.group}
                  style={{ flexGrow: Math.max(12, Math.sqrt(s.bytes)) }}
                  title={`${padIndex(s.id)} ${s.name}${s.magic ? ` (${s.magic})` : ""} · ${formatSize(s.bytes)}`}
                  aria-label={`Section ${padIndex(s.id)}: ${s.name}, ${s.bytes.toLocaleString("en-US")} bytes`}
                  onClick={() => setSectId(s.id)}
                  onKeyDown={(e) => onSegKeyDown(e, idx)}
                />
              );
            })}
          </div>

          <div className="whispers clot-16-chips" role="group" aria-label="Section index shortcuts">
            {CLOT_SECTIONS.map((s) => {
              const isActive = s.id === activeSect.id;
              return (
                <button
                  key={s.id}
                  type="button"
                  className="whisper mono tnum clot-16-chip"
                  data-group={s.group}
                  data-active={isActive}
                  aria-pressed={isActive}
                  onClick={() => setSectId(s.id)}
                >
                  <span className="clot-16-chip-idx">{padIndex(s.id)}</span>{" "}
                  <span>{s.name}</span>
                </button>
              );
            })}
          </div>

          <div className="tray pg-sect-stack clot-16-stack">
            {CLOT_SECTIONS.map((s) => {
              const isActive = s.id === activeSect.id;
              const pct = (s.bytes / TOTAL_EXAMPLE_BYTES) * 100;
              return (
                <div
                  key={s.id}
                  id={`${uid}-clot-panel-${s.id}`}
                  role="tabpanel"
                  aria-labelledby={`${uid}-clot-tab-${s.id}`}
                  className={`pg-sect-detail clot-16-detail ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                >
                  <div className="pg-sect-row clot-16-detail-head">
                    <div className="pg-bar-tags">
                      <span className="mono tnum clot-16-detail-idx">{padIndex(s.id)}</span>
                      <strong className="mono">SECT_{s.name}</strong>
                      {s.magic ? (
                        <StatusTag tone="ink">{s.magic}</StatusTag>
                      ) : (
                        <StatusTag>core</StatusTag>
                      )}
                      <StatusTag tone="info">{s.lookup}</StatusTag>
                    </div>
                    <span className="mono tnum pg-bar-meta">
                      {s.bytes.toLocaleString("en-US")} B ({formatSize(s.bytes)} · {pct.toFixed(1)}%)
                    </span>
                  </div>

                  <ShareBar pct={pct} />

                  <dl className="clot-16-meta">
                    <div className="clot-16-meta-item">
                      <dt>Index</dt>
                      <dd className="mono tnum">
                        {padIndex(s.id)} / {CLOT_SECTIONS.length - 1}
                      </dd>
                    </div>
                    <div className="clot-16-meta-item">
                      <dt>FourCC / magic</dt>
                      <dd className="mono">{s.magic ?? "None (fixed-stride)"}</dd>
                    </div>
                    <div className="clot-16-meta-item">
                      <dt>Offset / align</dt>
                      <dd className="mono tnum">
                        {s.offsetHex} · {ALIGN_BYTES} B
                      </dd>
                    </div>
                    <div className="clot-16-meta-item">
                      <dt>Example count</dt>
                      <dd className="mono tnum">{s.elems}</dd>
                    </div>
                  </dl>

                  <p className="pg-sect-desc clot-16-desc">{s.desc}</p>
                  <div className="mono pg-sect-rec clot-16-rec">{s.record}</div>
                </div>
              );
            })}
          </div>
        </div>
      </div>

      <div className="stack-foot clot-16-foot">
        <span className="mono tnum pg-bar-meta">
          Preamble: {HEADER_BYTES} B header + {DIR_BYTES} B directory ({CLOT_SECTIONS.length} x 16 B
          entries) · 00..09 core · 10..15 content
        </span>
        <Link href="/playground" className="text-link">
          <span>Open interactive .clot playground</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}
