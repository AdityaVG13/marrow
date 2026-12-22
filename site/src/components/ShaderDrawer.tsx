import { LOOK_BY_ID, SHOWCASE_MODS, SUNSET_LOOKS } from "../data/siteData";
import { useRoute } from "../lib/router";
import { knobsToCssFilter, useStore, type AccentId, type DrawerTab, type SweepMode } from "../lib/store";
import { IconClose } from "./Icons";
import { Keycap, StatusTag } from "./Primitives";

const TABS: { id: DrawerTab; label: string }[] = [
  { id: "packs", label: "Packs" },
  { id: "knobs", label: "Knobs" },
  { id: "fx", label: "FX" },
  { id: "mods", label: "Mods" },
];

const SWEEPS: { id: SweepMode; label: string }[] = [
  { id: "wipe", label: "Wipe" },
  { id: "diagonal", label: "Diagonal" },
  { id: "iris", label: "Iris" },
  { id: "curtain", label: "Curtain" },
];

const ACCENTS: { id: AccentId; label: string; hex: string }[] = [
  { id: "crimson", label: "Crimson", hex: "#dc1f3a" },
  { id: "amber", label: "Amber", hex: "#d98e1c" },
  { id: "indigo", label: "Indigo", hex: "#3b5cf6" },
  { id: "bone", label: "Bone", hex: "#e8e8e2" },
];

export function ShaderDrawer() {
  const {
    drawerOpen,
    setDrawerOpen,
    drawerTab,
    setDrawerTab,
    rightLook,
    setRightLook,
    sweepMode,
    setSweepMode,
    triggerSweep,
    knobs,
    setKnob,
    resetKnobs,
    accent,
    setAccent,
    enabledMods,
    toggleMod,
  } = useStore();
  const { path, navigate } = useRoute();

  if (!drawerOpen) return null;

  const active = LOOK_BY_ID[rightLook] ?? SUNSET_LOOKS[1];

  return (
    <aside className="bdrawer" role="dialog" aria-label="Bloodstream in-game shader drawer preview">
      <div className="bdrawer-head">
        <div className="bdrawer-title">
          <Keycap>B</Keycap>
          <span>Bloodstream</span>
          <StatusTag tone="ink">mini replica</StatusTag>
        </div>
        <button
          type="button"
          className="btn-ghost"
          style={{ width: 24, height: 24, display: "grid", placeItems: "center", borderRadius: 4, padding: 0 }}
          onClick={() => setDrawerOpen(false)}
          aria-label="Close drawer"
        >
          <IconClose size={13} />
        </button>
      </div>

      <div className="bdrawer-preview">
        <img src={active.src} alt={active.name} style={{ filter: knobsToCssFilter(knobs) }} />
        <div className="bdrawer-preview-cap">
          <span>{active.name}</span>
          {path !== "/" ? (
            <button
              type="button"
              style={{ color: "var(--ink-text)", fontSize: 11 }}
              onClick={() => {
                navigate("/");
              }}
            >
              Open stage →
            </button>
          ) : (
            <span className="mono tnum" style={{ color: "var(--fg-2)", fontSize: 10.5 }}>
              {active.fps1080 ?? "RTX 5070 Ti"}
            </span>
          )}
        </div>
      </div>

      <div className="bdrawer-tabs" role="tablist">
        {TABS.map((t) => (
          <button
            key={t.id}
            type="button"
            role="tab"
            className="bdrawer-tab"
            aria-selected={drawerTab === t.id}
            data-active={drawerTab === t.id}
            onClick={() => setDrawerTab(t.id)}
          >
            {t.label}
          </button>
        ))}
      </div>

      <div className="bdrawer-body">
        {drawerTab === "packs" && (
          <>
            {SUNSET_LOOKS.map((look) => (
              <button
                key={look.id}
                type="button"
                className="bdrawer-row"
                data-active={rightLook === look.id}
                onClick={() => setRightLook(look.id, true)}
              >
                <span>{look.name}</span>
                <span className="mono tnum" style={{ fontSize: 10.5, color: "var(--fg-3)" }}>
                  {look.fps1080 ?? "RTX"}
                </span>
              </button>
            ))}
          </>
        )}

        {drawerTab === "knobs" && (
          <>
            <div className="slider-row">
              <div className="slider-head">
                <span>Exposure</span>
                <span className="mono tnum">{knobs.exposure.toFixed(2)}×</span>
              </div>
              <input
                type="range"
                className="slider-input"
                min={0.7}
                max={1.4}
                step={0.02}
                value={knobs.exposure}
                onChange={(e) => setKnob("exposure", parseFloat(e.target.value))}
              />
            </div>
            <div className="slider-row">
              <div className="slider-head">
                <span>Warmth</span>
                <span className="mono tnum">{knobs.warmth > 0 ? `+${knobs.warmth}` : knobs.warmth}</span>
              </div>
              <input
                type="range"
                className="slider-input"
                min={-20}
                max={28}
                step={1}
                value={knobs.warmth}
                onChange={(e) => setKnob("warmth", parseFloat(e.target.value))}
              />
            </div>
            <div className="slider-row">
              <div className="slider-head">
                <span>Saturation</span>
                <span className="mono tnum">{knobs.saturation.toFixed(2)}×</span>
              </div>
              <input
                type="range"
                className="slider-input"
                min={0.5}
                max={1.5}
                step={0.02}
                value={knobs.saturation}
                onChange={(e) => setKnob("saturation", parseFloat(e.target.value))}
              />
            </div>
            <div className="slider-row">
              <div className="slider-head">
                <span>Contrast</span>
                <span className="mono tnum">{knobs.contrast.toFixed(2)}×</span>
              </div>
              <input
                type="range"
                className="slider-input"
                min={0.8}
                max={1.35}
                step={0.02}
                value={knobs.contrast}
                onChange={(e) => setKnob("contrast", parseFloat(e.target.value))}
              />
            </div>
            <button type="button" className="btn btn-sm" onClick={resetKnobs} style={{ marginTop: 4 }}>
              Reset knobs
            </button>
          </>
        )}

        {drawerTab === "fx" && (
          <>
            <div style={{ fontSize: 11, color: "var(--fg-3)", fontFamily: "var(--font-mono)", padding: "2px 4px" }}>
              Sweep transition
            </div>
            {SWEEPS.map((s) => (
              <button
                key={s.id}
                type="button"
                className="bdrawer-row"
                data-active={sweepMode === s.id}
                onClick={() => {
                  setSweepMode(s.id);
                  triggerSweep(s.id);
                }}
              >
                <span>{s.label}</span>
                <span className="mono" style={{ fontSize: 10.5, color: "var(--fg-3)" }}>
                  0.55 s
                </span>
              </button>
            ))}
            <div style={{ fontSize: 11, color: "var(--fg-3)", fontFamily: "var(--font-mono)", padding: "10px 4px 2px" }}>
              Site accent ink
            </div>
            <div style={{ display: "grid", gridTemplateColumns: "repeat(2, 1fr)", gap: 4 }}>
              {ACCENTS.map((a) => (
                <button
                  key={a.id}
                  type="button"
                  className="bdrawer-row"
                  data-active={accent === a.id}
                  onClick={() => setAccent(a.id)}
                >
                  <span style={{ display: "inline-flex", alignItems: "center", gap: 6 }}>
                    <span style={{ width: 8, height: 8, borderRadius: 2, background: a.hex }} />
                    {a.label}
                  </span>
                </button>
              ))}
            </div>
          </>
        )}

        {drawerTab === "mods" && (
          <>
            {SHOWCASE_MODS.map((m) => {
              const on = enabledMods[m.id] ?? true;
              return (
                <button
                  key={m.id}
                  type="button"
                  className="bdrawer-row"
                  data-active={on}
                  onClick={() => toggleMod(m.id)}
                >
                  <span style={{ display: "flex", flexDirection: "column", gap: 2 }}>
                    <span>{m.name}</span>
                    <span style={{ display: "inline-flex", gap: 3, flexWrap: "wrap" }}>
                      {m.caps.slice(0, 3).map((c) => (
                        <StatusTag key={c}>.{c}</StatusTag>
                      ))}
                    </span>
                  </span>
                  <StatusTag tone={on ? "ok" : "neutral"}>{on ? "on" : "off"}</StatusTag>
                </button>
              );
            })}
          </>
        )}
      </div>
    </aside>
  );
}
