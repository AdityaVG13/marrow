import { ERA_COMPARISONS } from "../data/siteData";
import { SplitCompare, type SplitMedia } from "./SplitCompare";
import { StatusTag } from "./StatusTag";

const ERA_1710 = ERA_COMPARISONS.find((e) => e.version === "1.7.10");
const ERA_2612 = ERA_COMPARISONS.find((e) => e.version === "26.1.2");

const LEFT_PANE: SplitMedia = {
  src: ERA_1710?.imageSrc ?? "/media/standalone-1710-title.webp",
  alt:
    ERA_1710?.imageAlt ??
    "Unmodified vanilla Minecraft 1.7.10 title screen running Marrow on Java 8 with zero Forge",
};

const RIGHT_PANE: SplitMedia = {
  src: ERA_2612?.imageSrc ?? "/media/docs/quickstart-title.webp",
  alt:
    ERA_2612?.imageAlt ??
    "Unmodified vanilla Minecraft 26.1.2 title screen running Marrow on Java 25 FFM",
};

type EraVersion = (typeof ERA_COMPARISONS)[number]["version"];

const MCPT_MODE_BY_VERSION: Record<EraVersion, string> = {
  "1.7.10": "Obfuscated names via MVMAP · ClassFilePatcherV2 (Java 8)",
  "1.21.1": "Official Mojang mappings via MVMAP · ClassFilePatcherV2 + ClassFile API",
  "26.1.2": "Unobfuscated symbols via MVMAP · ClassFilePatcherV2 + ClassFile API",
};

const ERA_OVERRIDES: Record<
  EraVersion,
  { status?: string; adapter: string; proof: string; note?: string }
> = {
  "1.7.10": {
    status: "10/10 captures live",
    adapter: "host-core (--release 8)",
    proof: "10/10 cold-start 200 OK PNGs (6.16 s)",
    note: "10/10 cold-start 200 OK PNG captures (fboEnable:true, zero Forge, zero traps, clean exit 0 in 6.16 s) on unified host-core with Java 8 JNI and LWJGL 2.",
  },
  "1.21.1": {
    adapter: "host-core (versions/25)",
    proof: "4,153+ MR-JAR checks (JDK 25 & JRE 8)",
  },
  "26.1.2": {
    adapter: "host-core (versions/25)",
    proof: "JDK 25 + ARM64 Apple Silicon verified",
  },
};

export function ErasBeat() {
  return (
    <div className="stage-shell era-beat">
      <SplitCompare
        framed
        left={LEFT_PANE}
        right={RIGHT_PANE}
        leftLabel="1.7.10 · Java 8 · Zero Forge"
        rightLabel="26.1.2 · Java 25 · FFM"
        defaultSplit={50}
        width={1280}
        height={720}
        ariaLabel="Compare live unmodified vanilla Minecraft 1.7.10 and Minecraft 26.1.2 running Marrow. Drag or press arrow keys."
      />

      <p className="hero-caption era-caption">
        Live captures of unmodified vanilla Minecraft 1.7.10 (Java 8, LWJGL 2, zero Forge) and
        26.1.2 (Java 25, FFM, LWJGL 3.4.1) running Marrow's vitals HUD. Drag the divider or use
        arrow keys.
      </p>

      <div className="bench era-matrix" role="region" aria-label="Three-era MVMAP and MCPT1 matrix">
        <div className="bench-bar era-matrix-bar">
          <div className="pg-bar-tags">
            <span className="pg-bar-title">MVMAP, MCPT1 &amp; unified host-core matrix</span>
            <span className="mono pg-bar-meta">host-core MR-JAR · mappings · patch</span>
          </div>
          <div className="pg-bar-tags">
            <StatusTag tone="ok">4,153+ checks</StatusTag>
            <StatusTag tone="info">MVMAP v1</StatusTag>
            <StatusTag>MCPT1 v1 · 8 ops</StatusTag>
          </div>
        </div>

        <ul className="ui-pillars era-matrix-grid" aria-label="Supported Minecraft eras">
          {ERA_COMPARISONS.map((era) => {
            const { classes, fields, methods } = era.mappings;
            const total = classes + fields + methods;
            const info = ERA_OVERRIDES[era.version];
            return (
              <li key={era.version} className="ui-pillar era-card">
                <div className="era-card-head">
                  <div className="era-card-title-row">
                    <strong className="ui-pillar-title mono tnum era-card-ver">
                      {era.version}
                    </strong>
                    <StatusTag tone={era.tone}>{info.status ?? era.status}</StatusTag>
                  </div>
                  <span className="era-card-runtime">{era.runtime}</span>
                </div>

                <dl className="era-card-specs">
                  <div className="era-card-spec">
                    <dt>Host JAR</dt>
                    <dd className="mono">{info.adapter}</dd>
                  </div>
                  <div className="era-card-spec">
                    <dt>Verification</dt>
                    <dd className="tnum">{info.proof}</dd>
                  </div>
                  <div className="era-card-spec">
                    <dt>MVMAP table</dt>
                    <dd
                      className="mono tnum"
                      title={`${classes} classes, ${fields} fields, ${methods} methods (${total} symbols)`}
                    >
                      {classes}c / {fields}f / {methods}m
                    </dd>
                  </div>
                  <div className="era-card-spec">
                    <dt>MCPT1 surgery</dt>
                    <dd>{MCPT_MODE_BY_VERSION[era.version]}</dd>
                  </div>
                </dl>

                <p className="ui-pillar-body era-card-note">{info.note ?? era.note}</p>
              </li>
            );
          })}
        </ul>

        <p className="stack-note tnum era-matrix-foot">
          <strong className="stack-note-lead">Unified multi-release host-core:</strong> Ships one
          JAR compiled with <code className="inline-code">--release 8</code> plus{" "}
          <code className="inline-code">META-INF/versions/25</code> FFM (4,153+ checks on JDK 25
          and JRE 8; ARM64 Apple Silicon verified). <code className="inline-code">MCPT1</code> v1
          (24 B header, 64 B entries, 8 typed <code className="inline-code">PatchKind</code> ops,
          CRC-32 checked) resolves official targets against{" "}
          <code className="inline-code">MVMAP</code> with BLAKE3-keyed bytecode caching. Zero Mixin
          and zero ASM.
        </p>
      </div>
    </div>
  );
}
