import { useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { PIPELINE_METRICS } from "../data/benchmarks";
import { SAMPLE_TEST_CODE } from "../data/siteData";
import { highlightCode, type CodeLang } from "../lib/highlight";
import { CopyButton } from "./Primitives";
import { StatusTag } from "./StatusTag";

type DevTab = "simhost" | "budget" | "manifest";

const BUDGET_CODE = `namespace siphon

/// Advances one transport edge with zero heap allocations.
@budget(max_heap_allocs: 0)
pub fn transfer_step(avail: u32, space: u32, rate: u32) -> u32 {
    let want: u32 = if avail < rate { avail } else { rate }
    if want < space { want } else { space }
}

test "transfer respects capacity and rate" {
    assert transfer_step(64u32, 12u32, 16u32) == 12u32
    assert transfer_step(4u32, 32u32, 16u32) == 4u32
}`;

const MANIFEST_CODE = `Mod {
    id: "coords"
    name: "Coordinates HUD"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud]
    hooks: [.Hud2d]
}`;

const DEV_TABS: readonly { id: DevTab; label: string; lang: CodeLang; code: string }[] = [
  { id: "simhost", label: "SimHost test", lang: "blood", code: SAMPLE_TEST_CODE },
  { id: "budget", label: "@budget(0)", lang: "blood", code: BUDGET_CODE },
  { id: "manifest", label: "marrow.blood", lang: "blood", code: MANIFEST_CODE },
];

const PIPELINE_STEPS = [
  {
    num: "01",
    title: "Watch",
    detail: "marrow dev hashes .blood files on a 200 ms poll loop and rebuilds only changed packages.",
  },
  {
    num: "02",
    title: "Build --cdylib",
    detail: `blood build --dev --cdylib (${PIPELINE_METRICS.dllIncrementalSpikeMs} ms compile-only spike) emits a fresh .bmod library.`,
  },
  {
    num: "03",
    title: "Shadow copy",
    detail: "Writes a versioned binary path and retires prior Arena.global() handles safely on Windows.",
  },
  {
    num: "04",
    title: "Swap slot",
    detail: "POST /act sends mod_reload to swap the slot abi_vtable (.bmod) in place without rebooting.",
  },
] as const;

const FUSE_CMD = "marrow fuse --compile my-mod -o pack.clot --mc 26.1.2";

export function LiveReloadBeat() {
  const uid = useId();
  const [tab, setTab] = useState<DevTab>("simhost");
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % DEV_TABS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + DEV_TABS.length) % DEV_TABS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = DEV_TABS.length - 1;
    if (next === null) return;
    e.preventDefault();
    setTab(DEV_TABS[next].id);
    tabRefs.current[next]?.focus();
  };

  const highlighted = useMemo(
    () => DEV_TABS.map((entry) => ({ id: entry.id, html: highlightCode(entry.code, entry.lang) })),
    []
  );

  const active = DEV_TABS.find((entry) => entry.id === tab) ?? DEV_TABS[0];

  return (
    <div className="reload-split">
      <div className="code-wrap reload-code">
        <div className="code-bar">
          <div className="whispers" role="tablist" aria-label="In-memory test examples">
            {DEV_TABS.map((entry, idx) => {
              const selected = entry.id === active.id;
              return (
                <button
                  key={entry.id}
                  ref={(el) => {
                    tabRefs.current[idx] = el;
                  }}
                  id={`${uid}-tab-${entry.id}`}
                  type="button"
                  role="tab"
                  className="whisper"
                  tabIndex={selected ? 0 : -1}
                  aria-selected={selected}
                  aria-controls={`${uid}-panel-${entry.id}`}
                  data-active={selected}
                  onClick={() => setTab(entry.id)}
                  onKeyDown={(e) => onTabKeyDown(e, idx)}
                >
                  {entry.label}
                </button>
              );
            })}
          </div>
          <div style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
            <StatusTag tone="ok">&lt; 10 ms</StatusTag>
            <CopyButton text={active.code} ariaLabel={`Copy ${active.label}`} />
          </div>
        </div>

        <div className="code-stack reload-stack">
          {highlighted.map((entry) => {
            const selected = entry.id === active.id;
            return (
              <pre
                key={entry.id}
                id={`${uid}-panel-${entry.id}`}
                role="tabpanel"
                aria-labelledby={`${uid}-tab-${entry.id}`}
                className={`code-pre ${selected ? "" : "is-hidden"}`}
                aria-hidden={!selected || undefined}
                tabIndex={selected ? undefined : -1}
              >
                <code dangerouslySetInnerHTML={{ __html: entry.html }} />
              </pre>
            );
          })}
        </div>

        <p className="reload-foot tnum">
          Run <code className="inline-code">marrow test my-mod</code> against{" "}
          <code className="inline-code">marrow.SimHost</code> with{" "}
          <code className="inline-code">@budget(max_heap_allocs: 0)</code> (auto-stages SDK via{" "}
          <code className="inline-code">--sdk</code> or <code className="inline-code">MARROW_SDK</code>). No
          Minecraft boot required.
        </p>
      </div>

      <div className="reload-pipe" role="region" aria-label="marrow dev hot-slot reload pipeline">
        <div className="code-bar">
          <span className="code-lang">marrow dev</span>
          <span className="reload-pipe-tag tnum">
            {PIPELINE_METRICS.dllIncrementalSpikeMs} ms compile-only spike
          </span>
        </div>

        <ol className="reload-steps">
          {PIPELINE_STEPS.map((step) => (
            <li key={step.num} className="reload-step">
              <span className="reload-step-num mono tnum" aria-hidden="true">
                {step.num}
              </span>
              <div className="reload-step-body">
                <strong className="reload-step-title">{step.title}</strong>
                <p className="reload-step-detail">{step.detail}</p>
              </div>
            </li>
          ))}
        </ol>

        <div className="reload-payload">
          <div className="reload-payload-head">
            <span className="reload-payload-row mono">
              <span className="reload-payload-key">Ship</span>
              <code className="reload-payload-val">{FUSE_CMD}</code>
            </span>
            <CopyButton text={FUSE_CMD} ariaLabel="Copy marrow fuse command" />
          </div>
          <span className="reload-payload-cmd">
            Supports --mc 1.7.10 | 1.21.1 | 26.1.2, --sdk &lt;dir&gt; (or MARROW_SDK), and --include-c-tags.
          </span>
        </div>

        <p className="reload-foot">
          Logic edits swap hooks in place through <code className="inline-code">abi_vtable</code>; adding new
          block or item registry IDs restarts cleanly.
        </p>
      </div>
    </div>
  );
}