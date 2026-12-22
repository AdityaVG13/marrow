import { useMemo, useState } from "react";
import { CodeBlock, ShareBar, StatusTag } from "../components/Primitives";
import { CAP_DEFS, CLOT_SECTIONS, HOOK_DEFS } from "../data/siteData";

const INITIAL_MANIFEST = `Mod {
    id: "compass"
    name: "Compass & Waypoints"
    version: "0.2.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Hud, .Input, .Render]
    deps: []
}`;

function parseManifestClient(src: string) {
  const idMatch = /\bid\s*:\s*"([^"]+)"/.exec(src);
  const sideMatch = /\bside\s*:\s*\.(Client|Server|Both)/.exec(src);
  const capsMatch = /\bcaps\s*:\s*\[([^\]]*)\]/.exec(src);
  const id = (idMatch?.[1] ?? "mod").replace(/[^a-zA-Z0-9_]/g, "_");
  const side = sideMatch?.[1] ?? "Client";
  const rawCaps = capsMatch
    ? capsMatch[1]
        .split(",")
        .map((s) => s.trim().replace(/^\./, ""))
        .filter(Boolean)
    : [];

  let mask = 0;
  const knownCaps: typeof CAP_DEFS = [];
  const unknownCaps: string[] = [];
  for (const c of rawCaps) {
    const def = CAP_DEFS.find((d) => d.id === c);
    if (def) {
      knownCaps.push(def);
      mask |= 1 << def.bit;
    } else {
      unknownCaps.push(c);
    }
  }
  const hasHost = knownCaps.some((c) => c.group === "host");
  return { id, side, knownCaps, unknownCaps, mask: mask >>> 0, hasHost };
}

export function PlaygroundPage() {
  const [sectId, setSectId] = useState<number>(4); // ASSET_VFS default
  const [manifest, setManifest] = useState(INITIAL_MANIFEST);
  const [hooks, setHooks] = useState<string[]>(["HOOK_INIT", "HOOK_FRAME_BEGIN", "HOOK_HUD_2D"]);

  const totalBytes = 64 + 256 + CLOT_SECTIONS.reduce((acc, s) => acc + s.bytes, 0);
  const activeSect = CLOT_SECTIONS.find((s) => s.id === sectId) ?? CLOT_SECTIONS[0];

  const toggleHook = (id: string) => {
    setHooks((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  const parsed = useMemo(() => parseManifestClient(manifest), [manifest]);
  const hooksMask = useMemo(() => {
    let m = 0;
    for (const h of HOOK_DEFS) {
      if (hooks.includes(h.id)) m |= 1 << h.bit;
    }
    return m >>> 0;
  }, [hooks]);

  const generated = useMemo(() => {
    const services = Array.from(
      new Set(["marrow.Host", ...parsed.knownCaps.filter((c) => c.group === "engine").map((c) => c.service)])
    );
    const provideList = services.map((s) => `${s}: ${s.split(".")[1].toLowerCase()}_view`).join(", ");
    const selectedHooks = HOOK_DEFS.filter((h) => hooks.includes(h.id));
    const hookExpr = selectedHooks.length ? selectedHooks.map((h) => `wire.${h.id}`).join(" | ") : "0u64";
    const arms = selectedHooks.length
      ? selectedHooks
          .map(
            (h) => `        wire.${h.id} => provide { ${provideList} } {
            ${parsed.id}.${h.fn}()
        }`
          )
          .join("\n")
      : "        _ => {}";

    return `// Auto-emitted by marrow fuse (marrow/manifest)
// side: .${parsed.side} · caps_mask: 0x${parsed.mask.toString(16).toUpperCase().padStart(8, "0")}u64
${parsed.hasHost ? "// WARNING: requires --allow-host-caps flag at fuse time!" : "// Pure sandbox: 0 host syscalls linked."}

pub const UNION_HOOKS_MASK: u64 = ${hookExpr}
pub const MOD_0_CAPS: u64 = 0x${parsed.mask.toString(16).toUpperCase().padStart(8, "0")}u64
pub const STATE_ARENA_BYTES: u64 = 64u64

pub fn dispatch_hook(hook_bit: u64, hot_slots: [u64; 256]) {
    if hot_slots[0] != 0u64 {
        runtime.call_hot_slot(0u64, hook_bit)
        return
    }
    match hook_bit {
${arms}
        _ => {}
    }
}`;
  }, [parsed, hooks]);

  return (
    <div className="wrap">
      <div className="pg-head">
        <p className="sec-eyebrow">
          <span className="dot" />
          <span>Interactive sandbox</span>
        </p>
        <h1 className="docs-h1">.clot &amp; manifest playground</h1>
        <p className="sec-sub">
          Inspect the 10 aligned sections of a fused <span className="mono">.clot</span> image, then edit a <span className="mono">marrow.blood</span> manifest to watch its exact bitmasks and dispatch code update live.
        </p>
      </div>

      <div className="pg-stack">
        {/* 1. .clot section inspector */}
        <section className="bench">
          <div className="bench-bar">
            <span style={{ fontWeight: 500, fontSize: 13 }}>
              pack.clot layout <span className="mono" style={{ color: "var(--fg-3)", fontWeight: 400 }}>(example 200-mod image · {(totalBytes / 1024).toFixed(1)} KiB)</span>
            </span>
            <div style={{ display: "inline-flex", gap: 6 }}>
              <StatusTag>magic CLOTIMG1</StatusTag>
              <StatusTag>BLAKE3-256</StatusTag>
              <StatusTag tone="ink">64 B aligned</StatusTag>
            </div>
          </div>

          <div style={{ padding: 16, display: "grid", gap: 14 }}>
            <div className="clot-map" role="tablist" aria-label=".clot sections">
              <div className="clot-seg is-header" style={{ width: "2.2%" }} title="Header 64 B + Directory 256 B" />
              {CLOT_SECTIONS.map((s) => (
                <button
                  key={s.id}
                  type="button"
                  role="tab"
                  className="clot-seg"
                  aria-selected={sectId === s.id}
                  data-active={sectId === s.id}
                  style={{ flexGrow: Math.max(12, Math.sqrt(s.bytes)) }}
                  title={`${s.name} (${(s.bytes / 1024).toFixed(1)} KiB)`}
                  aria-label={`Section ${s.id}: ${s.name}`}
                  onClick={() => setSectId(s.id)}
                />
              ))}
            </div>

            <div className="whispers">
              {CLOT_SECTIONS.map((s) => (
                <button
                  key={s.id}
                  type="button"
                  className="whisper mono"
                  data-active={sectId === s.id}
                  onClick={() => setSectId(s.id)}
                >
                  {s.id} {s.name}
                </button>
              ))}
            </div>

            <div className="tray" style={{ padding: 14, display: "grid", gap: 10 }}>
              <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline", flexWrap: "wrap", gap: 8 }}>
                <div style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
                  <strong className="mono" style={{ fontSize: 14 }}>SECT_{activeSect.name}</strong>
                  <StatusTag>{activeSect.offsetHex}</StatusTag>
                  <StatusTag tone="ink">{activeSect.elems}</StatusTag>
                </div>
                <span className="mono tnum" style={{ fontSize: 12, color: "var(--fg-2)" }}>
                  {activeSect.bytes.toLocaleString()} B ({((activeSect.bytes / totalBytes) * 100).toFixed(1)}%)
                </span>
              </div>
              <ShareBar pct={(activeSect.bytes / totalBytes) * 100} />
              <p style={{ margin: 0, fontSize: 13, color: "var(--fg-2)" }}>{activeSect.desc}</p>
              <div className="mono" style={{ fontSize: 11.5, color: "var(--fg-3)", background: "var(--code-bg)", padding: "8px 10px", borderRadius: 4 }}>
                {activeSect.record}
              </div>
            </div>
          </div>
        </section>

        {/* 2. Live marrow.blood editor + generated_dispatch.blood */}
        <section className="bench">
          <div className="bench-bar">
            <span style={{ fontWeight: 500, fontSize: 13 }}>Live manifest &amp; dispatch emitter</span>
            <div style={{ display: "inline-flex", gap: 6, flexWrap: "wrap" }}>
              <StatusTag>caps 0x{parsed.mask.toString(16).toUpperCase().padStart(8, "0")}</StatusTag>
              <StatusTag>hooks 0x{hooksMask.toString(16).toUpperCase().padStart(5, "0")}</StatusTag>
              <StatusTag tone={parsed.unknownCaps.length ? "danger" : parsed.hasHost ? "warn" : "ok"}>
                {parsed.unknownCaps.length
                  ? `unknown: ${parsed.unknownCaps.join(", ")}`
                  : parsed.hasHost
                  ? "host grant required"
                  : "pure sandbox"}
              </StatusTag>
            </div>
          </div>

          <div className="pg-editor-grid">
            <div className="toy-left">
              <div className="code-bar">
                <span className="code-lang">marrow.blood (editable)</span>
                <button type="button" className="whisper" onClick={() => setManifest(INITIAL_MANIFEST)}>
                  Reset
                </button>
              </div>
              <textarea
                className="pg-textarea"
                value={manifest}
                spellCheck={false}
                onChange={(e) => setManifest(e.target.value)}
                aria-label="Editable marrow.blood manifest"
              />
              <div style={{ padding: "10px 12px", background: "var(--tray)", boxShadow: "inset 0 1px 0 var(--line-weak)" }}>
                <div className="mono" style={{ fontSize: 10.5, color: "var(--fg-3)", marginBottom: 6 }}>
                  Subscribed hooks (sets UNION_HOOKS_MASK)
                </div>
                <div className="whispers">
                  {HOOK_DEFS.map((h) => (
                    <button
                      key={h.id}
                      type="button"
                      className="whisper"
                      data-active={hooks.includes(h.id)}
                      onClick={() => toggleHook(h.id)}
                    >
                      {h.label}
                    </button>
                  ))}
                </div>
              </div>
            </div>

            <div style={{ padding: 0, background: "var(--code-bg)" }}>
              <CodeBlock code={generated} lang="blood" label="generated_dispatch.blood" />
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}