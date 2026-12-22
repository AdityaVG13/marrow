import { useState } from "react";
import { SHOWCASE_MODS, type ShowcaseMod } from "../data/siteData";
import { IconChevron } from "./Icons";
import { CodeBlock, Keycap, StatusTag } from "./Primitives";

function ModPreview({ mod }: { mod: ShowcaseMod }) {
  if (mod.previewKind === "image" && mod.image) {
    return <img src={mod.image} alt={`${mod.name} running in Minecraft`} loading="lazy" />;
  }
  if (mod.previewKind === "optic" && mod.image) {
    return (
      <>
        <img src={mod.image} alt="Optic zoom backdrop" loading="lazy" style={{ transform: "scale(1.45)" }} />
        <div className="toy-reticle">
          <div className="toy-reticle-ring" style={{ width: 96, height: 96 }} />
        </div>
      </>
    );
  }
  if (mod.previewKind === "vitals") {
    const bars = [22, 24, 21, 23, 25, 22, 20, 22, 28, 23, 21, 22, 24, 22, 21, 23, 22, 20, 22, 21, 24, 22, 21, 23];
    return (
      <div className="mod-preview-pad">
        <div style={{ display: "flex", justifyContent: "space-between", alignItems: "baseline" }}>
          <span className="mono tnum" style={{ fontSize: 22, fontWeight: 500 }}>910.3 FPS</span>
          <StatusTag tone="ok">clot 18.2 µs</StatusTag>
        </div>
        <div style={{ display: "grid", gridTemplateColumns: `repeat(${bars.length}, 1fr)`, gap: 2, alignItems: "end", height: 74, marginTop: "auto" }}>
          {bars.map((h, i) => (
            <div
              key={i}
              style={{
                height: `${h * 2.2}px`,
                background: i === 8 ? "var(--ink)" : "var(--surface-4)",
                borderRadius: 1,
              }}
            />
          ))}
        </div>
        <div className="mono tnum" style={{ display: "flex", justifyContent: "space-between", fontSize: 11, color: "var(--fg-3)" }}>
          <span>1.10 ms frame</span>
          <span>120-frame ring · 1 SDF draw</span>
        </div>
      </div>
    );
  }
  if (mod.previewKind === "probe") {
    return (
      <div className="mod-preview-pad">
        <div className="mono" style={{ fontSize: 11, color: "var(--fg-3)" }}>
          Mounted slots · 0 traps
        </div>
        <div style={{ display: "grid", gap: 6 }}>
          {SHOWCASE_MODS.map((m, i) => (
            <div
              key={m.id}
              style={{
                display: "flex",
                justifyContent: "space-between",
                alignItems: "center",
                padding: "6px 8px",
                borderRadius: 4,
                background: "var(--tray)",
                fontSize: 12,
              }}
            >
              <span className="mono">#{i} {m.id}</span>
              <span style={{ display: "inline-flex", gap: 4 }}>
                <StatusTag>{m.caps.length} caps</StatusTag>
                <StatusTag tone="ok">on</StatusTag>
              </span>
            </div>
          ))}
        </div>
      </div>
    );
  }
  // siphon
  return (
    <div className="mod-preview-pad">
      <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
        <span className="mono tnum" style={{ fontSize: 14, fontWeight: 500 }}>MachineWorld (SoA)</span>
        <StatusTag tone="ink">24 B sync</StatusTag>
      </div>
      <div style={{ display: "grid", gridTemplateColumns: "repeat(12, 1fr)", gap: 3, marginBlock: "auto" }}>
        {Array.from({ length: 48 }).map((_, i) => (
          <div
            key={i}
            style={{
              height: 12,
              borderRadius: 1,
              background: i % 5 === 0 || i % 7 === 0 ? "var(--ink)" : "var(--surface-3)",
              opacity: i % 5 === 0 ? 0.92 : 0.65,
            }}
          />
        ))}
      </div>
      <div className="mono tnum" style={{ display: "flex", justifyContent: "space-between", fontSize: 11, color: "var(--fg-3)" }}>
        <span>10,000+ nodes</span>
        <span>side: .Both · PacketArena</span>
      </div>
    </div>
  );
}

export function Showcase() {
  const [openId, setOpenId] = useState<string>("bloodstream");

  return (
    <div className="bench mod-list">
      {SHOWCASE_MODS.map((mod) => {
        const isOpen = openId === mod.id;
        return (
          <div key={mod.id} className="mod-row" data-open={isOpen}>
            <button
              type="button"
              className="mod-row-btn"
              aria-expanded={isOpen}
              onClick={() => setOpenId(isOpen ? "" : mod.id)}
            >
              <span className="mod-row-name">
                <span>{mod.name}</span>
                {mod.side === "Both" && <StatusTag tone="info">both</StatusTag>}
              </span>
              <span className="mod-row-tag">{mod.tagline}</span>
              <span className="mod-row-caps">
                {mod.caps.map((c) => (
                  <StatusTag key={c}>.{c}</StatusTag>
                ))}
              </span>
              <span className="mod-row-key" style={{ justifySelf: "end" }}>
                <Keycap>{mod.keybind}</Keycap>
              </span>
              <IconChevron className="mod-row-chev" size={14} />
            </button>

            {isOpen && (
              <div className="mod-drawer">
                <div className="mod-preview">
                  <ModPreview mod={mod} />
                </div>
                <div className="mod-info">
                  <p>{mod.summary}</p>
                  <ul className="mod-bullets">
                    {mod.highlights.map((h) => (
                      <li key={h}>{h}</li>
                    ))}
                  </ul>
                  <div style={{ display: "flex", gap: 6, marginBottom: 10, flexWrap: "wrap" }}>
                    {mod.versions.map((v) => (
                      <StatusTag key={v}>MC {v}</StatusTag>
                    ))}
                    <StatusTag>marrow/mods/{mod.id}</StatusTag>
                  </div>
                  <CodeBlock code={mod.sample} lang="blood" label={`marrow/mods/${mod.id}/lib.blood`} />
                </div>
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}