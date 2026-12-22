import { Fragment, useId, useRef, useState, type KeyboardEvent } from "react";
import { GLSL_PIPELINE_PHASES, GLSL_VERIFIED_PACKS } from "../data/siteData";
import { IconArrowRight } from "./Icons";
import { StatusTag } from "./StatusTag";

interface PhaseMaskTrace {
  passLabel: string;
  before: number;
  flip: number;
  after: number;
  writes: string;
  detail: string;
}

const COLORTEX_INDICES = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15] as const;

interface CoreCompatReceipt {
  shortName: string;
  stages: number;
}

// Verified against glslangValidator at strict #version 330 core and #version 410 core
// (with strip_layout_binding enabled for macOS Apple Silicon GL 4.1 Core): 208 x 2 = 416/416.
const CORE_PROFILE_COUNT = 2;
const CORE_COMPAT_BY_PACK: Readonly<Record<string, CoreCompatReceipt>> = {
  bsl: { shortName: "BSL", stages: 56 },
  "comp-reimagined": { shortName: "Complementary Reimagined", stages: 52 },
  "comp-unbound": { shortName: "Complementary Unbound", stages: 52 },
  "makeup-ultrafast": { shortName: "MakeUp-UltraFast", stages: 48 },
};
const TOTAL_STAGES_PER_PROFILE = Object.values(CORE_COMPAT_BY_PACK).reduce(
  (sum, item) => sum + item.stages,
  0
);
const TOTAL_CORE_CHECKS = TOTAL_STAGES_PER_PROFILE * CORE_PROFILE_COUNT;

// Verified reference trace from packages/core/glsl/tests.blood (lines 315-357).
const REF_USED_COLORTEX_MASK = 0x000f;
const REF_ANY_FLIPPED_MASK = 0x000f;
const REF_DECLARED_ONLY_MASK = 0x0010; // colortex4Format = RG16F, never read or written.
const REF_USED_SHADOW_MASK = 0x07; // shadowtex0 | shadowtex1 | shadowcolor0
const REF_USED_DEPTH_MASK = 0x03; // depthtex0 | depthtex1

const REF_COLORTEX_FORMATS: readonly string[] = [
  "RGBA16F",
  "R11F_G11F_B10F",
  "RGB10_A2",
  "RGBA8",
  "RG16F",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
  "RGBA8",
];

const PHASE_TRACE: Record<string, PhaseMaskTrace> = {
  shadow: {
    passLabel: "shadow",
    before: 0x0000,
    flip: 0x0000,
    after: 0x0000,
    writes: "shadowtex0, shadowtex1, shadowcolor0",
    detail: "Writes shadow depth and shadowcolor attachments. colortex0..15 parity remains 0x0000.",
  },
  shadowcomp: {
    passLabel: "shadowcomp*",
    before: 0x0000,
    flip: 0x0000,
    after: 0x0000,
    writes: "none in reference fixture",
    detail: "Optional post-shadow fullscreen compute/composite stage; skipped when a pack defines none.",
  },
  prepare: {
    passLabel: "prepare2",
    before: 0x0000,
    flip: 0x0008,
    after: 0x0008,
    writes: "colortex3 (flips bit 3)",
    detail: "prepare2 sets flip_mask 0x0008 on colortex3, moving parity from 0x0000 to 0x0008.",
  },
  gbuffers: {
    passLabel: "gbuffers_terrain",
    before: 0x0008,
    flip: 0x0000,
    after: 0x0008,
    writes: "draw_buffers [0, 1, 2]",
    detail: "Geometry pass outputs 3 MRT targets (colortex0..2) without flipping ping-pong parity.",
  },
  deferred: {
    passLabel: "deferred",
    before: 0x0008,
    flip: 0x0007,
    after: 0x000f,
    writes: "DRAWBUFFERS:012N",
    detail: "deferred flips bits 0, 1, and 2 (flip_mask 0x0007); parity XORs 0x0008 to 0x000F.",
  },
  composite: {
    passLabel: "composite1",
    before: 0x000e,
    flip: 0x0005,
    after: 0x000b,
    writes: "colortex0, force-flip colortex2",
    detail: "After composite flips bit 0 only (colortex1 pinned false -> 0x000E), composite1 flips bits 0 and 2 (0x0005 -> 0x000B).",
  },
  final: {
    passLabel: "final",
    before: 0x000b,
    flip: 0x0000,
    after: 0x000b,
    writes: "host backbuffer (0 MRT)",
    detail: "Samples final parity 0x000B and writes straight to the host backbuffer (flip_mask 0x0000).",
  },
};

function hex16(value: number): string {
  return `0x${(value & 0xffff).toString(16).toUpperCase().padStart(4, "0")}`;
}

function hex8(value: number): string {
  return `0x${(value & 0xff).toString(16).toUpperCase().padStart(2, "0")}`;
}

function nextTabIndex(e: KeyboardEvent<HTMLButtonElement>, index: number, count: number): number | null {
  if (e.key === "ArrowRight") return (index + 1) % count;
  if (e.key === "ArrowLeft") return (index - 1 + count) % count;
  if (e.key === "Home") return 0;
  if (e.key === "End") return count - 1;
  return null;
}

export function GlslCompilerBeat() {
  const uid = useId();
  const [packId, setPackId] = useState<string>(GLSL_VERIFIED_PACKS[0]?.id ?? "bsl");
  const [phaseId, setPhaseId] = useState<string>("deferred");
  const packTabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const phaseTabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const activePack = GLSL_VERIFIED_PACKS.find((p) => p.id === packId) ?? GLSL_VERIFIED_PACKS[0]!;
  const activeCompat = CORE_COMPAT_BY_PACK[activePack.id] ?? { shortName: activePack.name, stages: activePack.passes * 2 };
  const activeTrace = PHASE_TRACE[phaseId] ?? PHASE_TRACE.deferred!;

  const onPackKeyDown = (e: KeyboardEvent<HTMLButtonElement>, index: number) => {
    const next = nextTabIndex(e, index, GLSL_VERIFIED_PACKS.length);
    if (next === null) return;
    e.preventDefault();
    const target = GLSL_VERIFIED_PACKS[next];
    if (!target) return;
    setPackId(target.id);
    packTabRefs.current[next]?.focus();
  };

  const onPhaseKeyDown = (e: KeyboardEvent<HTMLButtonElement>, index: number) => {
    const next = nextTabIndex(e, index, GLSL_PIPELINE_PHASES.length);
    if (next === null) return;
    e.preventDefault();
    const target = GLSL_PIPELINE_PHASES[next];
    if (!target) return;
    setPhaseId(target.id);
    phaseTabRefs.current[next]?.focus();
  };

  return (
    <div className="stage-shell glsl-pipe">
      <div className="stage-bar glsl-pipe-bar">
        <div className="tabs glsl-pipe-packs" role="tablist" aria-label="Verified shaderpack compilations">
          {GLSL_VERIFIED_PACKS.map((pack, idx) => {
            const isActive = pack.id === activePack.id;
            return (
              <button
                key={pack.id}
                ref={(el) => {
                  packTabRefs.current[idx] = el;
                }}
                id={`${uid}-pack-tab-${pack.id}`}
                type="button"
                role="tab"
                className="tab glsl-pipe-pack-tab"
                aria-selected={isActive}
                aria-controls={`${uid}-pack-panel-${pack.id}`}
                tabIndex={isActive ? 0 : -1}
                data-active={isActive}
                onClick={() => setPackId(pack.id)}
                onKeyDown={(e) => onPackKeyDown(e, idx)}
              >
                {pack.name}
              </button>
            );
          })}
        </div>

        <div className="stage-bar-cap glsl-pipe-bar-meta" aria-live="polite">
          {GLSL_VERIFIED_PACKS.map((pack) => {
            const isActive = pack.id === activePack.id;
            return (
              <span
                key={pack.id}
                className={`mono tnum ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                {pack.passes} passes · {pack.options.toLocaleString("en-US")} opts
              </span>
            );
          })}
        </div>
      </div>

      <div className="bench glsl-pipe-card">
        <div className="bench-bar glsl-pipe-head">
          <div className="pg-bar-tags">
            <span className="pg-bar-title">CompiledPassGraph</span>
            <span className="mono pg-bar-meta">packages/core/glsl</span>
          </div>
          <div className="pg-bar-tags">
            <StatusTag tone="ok">
              {activeCompat.stages}/{activeCompat.stages} stages pass
            </StatusTag>
            <StatusTag>GLSL 330 &amp; 410 core</StatusTag>
          </div>
        </div>

        <div className="pg-sect-body glsl-pipe-body">
          <div className="pg-sect-stack glsl-pipe-pack-stack">
            {GLSL_VERIFIED_PACKS.map((pack) => {
              const isActive = pack.id === activePack.id;
              const compat = CORE_COMPAT_BY_PACK[pack.id] ?? { shortName: pack.name, stages: pack.passes * 2 };
              return (
                <div
                  key={pack.id}
                  id={`${uid}-pack-panel-${pack.id}`}
                  role="tabpanel"
                  aria-labelledby={`${uid}-pack-tab-${pack.id}`}
                  className={`pg-sect-detail glsl-pipe-pack-panel ${isActive ? "" : "is-hidden"}`}
                  aria-hidden={!isActive || undefined}
                >
                  <dl className="glsl-pipe-metrics" aria-label={`${pack.name} compiled graph metrics`}>
                    <div className="glsl-pipe-metric">
                      <dt className="glsl-pipe-metric-label">
                        <code className="inline-code">glslangValidator</code>
                      </dt>
                      <dd
                        className="glsl-pipe-metric-val mono tnum"
                        title={`${compat.stages}/${compat.stages} stages pass at both #version 330 core and #version 410 core (${compat.stages * CORE_PROFILE_COUNT}/${compat.stages * CORE_PROFILE_COUNT} total)`}
                      >
                        {compat.stages}/{compat.stages}
                      </dd>
                      <dd className="glsl-pipe-metric-sub tnum">
                        {pack.passes} passes · 330 &amp; 410 core
                      </dd>
                    </div>
                    <div className="glsl-pipe-metric">
                      <dt className="glsl-pipe-metric-label">Shader options</dt>
                      <dd className="glsl-pipe-metric-val mono tnum">
                        {pack.options.toLocaleString("en-US")}
                      </dd>
                    </div>
                    <div className="glsl-pipe-metric">
                      <dt className="glsl-pipe-metric-label">
                        <code className="inline-code">block.properties</code>
                      </dt>
                      <dd className="glsl-pipe-metric-val mono tnum">
                        {pack.blocks.toLocaleString("en-US")}
                      </dd>
                    </div>
                    <div className="glsl-pipe-metric">
                      <dt className="glsl-pipe-metric-label">
                        <code className="inline-code">shadowMapResolution</code>
                      </dt>
                      <dd
                        className="glsl-pipe-metric-val mono tnum"
                        title={`${pack.shadowResPx} x ${pack.shadowResPx} px`}
                      >
                        {pack.shadowResPx.toLocaleString("en-US")} px
                      </dd>
                    </div>
                  </dl>

                  <p className="pg-sect-desc glsl-pipe-summary">{pack.summary}</p>

                  <ul className="glsl-pipe-highlights" aria-label={`${pack.name} compiler checks`}>
                    {pack.highlights.map((item) => (
                      <li key={item} className="glsl-pipe-highlight">
                        {item}
                      </li>
                    ))}
                  </ul>
                </div>
              );
            })}
          </div>

          <div className="tray glsl-pipe-compat" role="region" aria-label="Core-profile glslangValidator verification">
            <div className="glsl-pipe-subhead">
              <span className="glsl-pipe-sublabel tnum">
                {TOTAL_CORE_CHECKS}/{TOTAL_CORE_CHECKS} real shaderpack stages pass{" "}
                <code className="inline-code">glslangValidator</code>
              </span>
              <span className="mono tnum pg-bar-meta">
                {TOTAL_STAGES_PER_PROFILE} stages x {CORE_PROFILE_COUNT} strict profiles (#version 410 &amp; 330 core) · strip_layout_binding (macOS)
              </span>
            </div>
            <div className="glsl-pipe-compat-grid">
              {GLSL_VERIFIED_PACKS.map((pack) => {
                const compat = CORE_COMPAT_BY_PACK[pack.id];
                if (!compat) return null;
                const isActive = pack.id === activePack.id;
                return (
                  <button
                    key={pack.id}
                    type="button"
                    className="glsl-pipe-compat-item"
                    data-active={isActive}
                    aria-pressed={isActive}
                    onClick={() => setPackId(pack.id)}
                  >
                    <span className="glsl-pipe-compat-name" title={pack.name}>
                      {compat.shortName}
                    </span>
                    <span className="glsl-pipe-compat-score mono tnum">
                      {compat.stages}/{compat.stages} stages
                    </span>
                    <span className="glsl-pipe-compat-detail mono tnum">
                      x{CORE_PROFILE_COUNT} profiles = {compat.stages * CORE_PROFILE_COUNT}/{
                        compat.stages * CORE_PROFILE_COUNT
                      }
                    </span>
                  </button>
                );
              })}
            </div>
          </div>

          <div className="glsl-pipe-phases-wrap">
            <div className="glsl-pipe-subhead">
              <span className="glsl-pipe-sublabel">7-phase topological order</span>
              <span className="mono pg-bar-meta">PassKind · click a phase to step flip_mask</span>
            </div>

            <div
              className="glsl-pipe-chain"
              role="tablist"
              aria-label="CompiledPassGraph execution phases"
            >
              {GLSL_PIPELINE_PHASES.map((phase, idx) => {
                const isActive = phase.id === phaseId;
                const trace = PHASE_TRACE[phase.id];
                const hasFlip = trace !== undefined && trace.flip !== 0;
                return (
                  <Fragment key={phase.id}>
                    {idx > 0 && (
                      <span className="stack-arrow glsl-pipe-arrow" aria-hidden="true">
                        <IconArrowRight size={12} />
                      </span>
                    )}
                    <button
                      ref={(el) => {
                        phaseTabRefs.current[idx] = el;
                      }}
                      id={`${uid}-phase-tab-${phase.id}`}
                      type="button"
                      role="tab"
                      className="glsl-pipe-phase"
                      aria-selected={isActive}
                      aria-controls={`${uid}-phase-panel-${phase.id}`}
                      tabIndex={isActive ? 0 : -1}
                      data-active={isActive}
                      data-flips={hasFlip || undefined}
                      onClick={() => setPhaseId(phase.id)}
                      onKeyDown={(e) => onPhaseKeyDown(e, idx)}
                    >
                      <span className="glsl-pipe-phase-num mono tnum" aria-hidden="true">
                        {String(idx + 1).padStart(2, "0")}
                      </span>
                      <span className="glsl-pipe-phase-name">{phase.label}</span>
                      <span className="glsl-pipe-phase-stage mono">{phase.stage}</span>
                    </button>
                  </Fragment>
                );
              })}
            </div>
          </div>

          <div className="tray glsl-pipe-masks">
            <div className="glsl-pipe-subhead">
              <span className="glsl-pipe-sublabel">
                16-bit <code className="inline-code">colortex0..15</code> allocation &amp; ping-pong{" "}
                <code className="inline-code">flip_mask</code>
              </span>
              <span className="mono tnum pg-bar-meta">
                used {hex16(REF_USED_COLORTEX_MASK)} · flipped {hex16(REF_ANY_FLIPPED_MASK)} ·
                shadow {hex8(REF_USED_SHADOW_MASK)} · depth {hex8(REF_USED_DEPTH_MASK)}
              </span>
            </div>

            <ol
              className="glsl-pipe-bits"
              aria-label={`colortex0 through colortex15 mask after ${activeTrace.passLabel}`}
            >
              {COLORTEX_INDICES.map((bit) => {
                const mask = 1 << bit;
                const used = (REF_USED_COLORTEX_MASK & mask) !== 0;
                const pruned = !used && (REF_DECLARED_ONLY_MASK & mask) !== 0;
                const flippedNow = (activeTrace.flip & mask) !== 0;
                const isAlt = (activeTrace.after & mask) !== 0;
                const state = used ? "used" : pruned ? "pruned" : "unused";
                const parity = isAlt ? "alt" : "main";
                const fmt = REF_COLORTEX_FORMATS[bit] ?? "RGBA8";
                const stateText = used
                  ? `${parity}${flippedNow ? ", flipped by pass" : ""}`
                  : pruned
                    ? "declared only, pruned"
                    : "unused";
                return (
                  <li
                    key={bit}
                    className="glsl-pipe-bit"
                    data-state={state}
                    data-parity={parity}
                    data-flipped={flippedNow || undefined}
                    title={`colortex${bit} (${fmt}) - ${stateText}`}
                  >
                    <span className="glsl-pipe-bit-idx mono tnum">{bit}</span>
                    <span className="glsl-pipe-bit-val mono tnum">
                      {used ? (isAlt ? "1" : "0") : pruned ? "x" : "0"}
                    </span>
                    <span className="glsl-pipe-bit-tag mono">
                      {used ? (flippedNow ? "xor" : parity) : pruned ? "pruned" : "off"}
                    </span>
                  </li>
                );
              })}
            </ol>

            <div className="pg-sect-stack glsl-pipe-trace-stack">
              {GLSL_PIPELINE_PHASES.map((phase) => {
                const trace = PHASE_TRACE[phase.id]!;
                const isActive = phase.id === phaseId;
                return (
                  <div
                    key={phase.id}
                    id={`${uid}-phase-panel-${phase.id}`}
                    role="tabpanel"
                    aria-labelledby={`${uid}-phase-tab-${phase.id}`}
                    className={`pg-sect-detail glsl-pipe-trace-row ${isActive ? "" : "is-hidden"}`}
                    aria-hidden={!isActive || undefined}
                  >
                    <div className="glsl-pipe-trace-eq mono tnum">
                      <span>{trace.passLabel}:</span>{" "}
                      <span>
                        {hex16(trace.before)} ^ {hex16(trace.flip)} = {hex16(trace.after)}
                      </span>
                      <span className="glsl-pipe-trace-writes"> · {trace.writes}</span>
                    </div>
                    <p className="pg-sect-desc glsl-pipe-trace-desc">
                      {phase.role}. {trace.detail}
                    </p>
                  </div>
                );
              })}
            </div>

            <div className="glsl-pipe-legend mono">
              <span className="glsl-pipe-legend-item" data-state="used">
                0..3 allocated (RGBA16F, R11F_G11F_B10F, RGB10_A2, RGBA8)
              </span>
              <span className="glsl-pipe-legend-item" data-state="pruned">
                4 RG16F declared only, pruned
              </span>
              <span className="glsl-pipe-legend-item" data-state="unused">
                5..15 unreferenced (0 textures created)
              </span>
              <span className="glsl-pipe-legend-ref">
                Reference fixture: packages/core/glsl/tests.blood
              </span>
            </div>
          </div>
        </div>

        <p className="stack-note glsl-pipe-note">
          Clean-room GLSL upgrader (<code className="inline-code">packages/core/glsl/compat.blood</code>)
          rewrites legacy stages to strict <code className="inline-code">#version 330 core</code> and{" "}
          <code className="inline-code">#version 410 core</code> with{" "}
          <code className="inline-code">strip_layout_binding</code> for macOS Apple Silicon (416/416
          stages passing <code className="inline-code">glslangValidator</code>). Live world shadow
          and MRT pass-graph execution is wiring into{" "}
          <code className="inline-code">gpu.PassGraphRuntime</code>. Zero third-party shaderpack
          code is copied or bundled.
        </p>
      </div>
    </div>
  );
}
