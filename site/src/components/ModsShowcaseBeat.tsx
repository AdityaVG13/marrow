import { useEffect, useId, useRef, useState, type KeyboardEvent } from "react";
import { MOD_PORTS_DETAIL } from "../data/siteData";
import { LazyVideo } from "./LazyVideo";
import { StatusTag } from "./StatusTag";

type ModsView = "beams" | "gui";

const VIEW_TABS: readonly { id: ModsView; label: string; caption: string }[] = [
  {
    id: "beams",
    label: "3D beams",
    caption: "Open-cage 3D Laser Nodes and depth-occluded dual-core beams",
  },
  {
    id: "gui",
    label: "Laser Node GUI",
    caption: "Six-face U/D/N/S/W/E card matrix, docked Holder, and 37 MIT sprites",
  },
];

const BEAMS_VIDEO_SRC = "/media/laserio-beams-loop.webm";
const BEAMS_POSTER_SRC = "/media/laserio-beams-loop-poster.webp";
const BEAMS_ALT =
  "Open-cage translucent 3D Laser Node blocks with animated red, gold, and cyan dual-core beams depth-occluded behind a stone-brick pillar";

const GUI_IMAGE_SRC = "/media/standalone-laserio-gui.webp";
const GUI_ALT =
  "Laser Node North screen with six-face U/D/N/S/W/E tabs, 3x3 card grid, and docked Holder drawer rendered with classic Minecraft 9-slice bevels";

const VERIFIED_RECIPE_COUNTS: Readonly<Record<string, number>> = {
  jei: 52042,
};

const TOTAL_FILES = MOD_PORTS_DETAIL.reduce((sum, mod) => sum + mod.files, 0);
const TOTAL_LOC = MOD_PORTS_DETAIL.reduce((sum, mod) => sum + mod.loc, 0);

function formatInt(value: number): string {
  return value.toLocaleString("en-US");
}

function moveTabIndex(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

export function ModsShowcaseBeat() {
  const baseId = useId();
  const [view, setView] = useState<ModsView>("beams");
  const [beamsMounted, setBeamsMounted] = useState(false);
  const [selectedModId, setSelectedModId] = useState<string>(
    () => MOD_PORTS_DETAIL.find((mod) => mod.active)?.id ?? MOD_PORTS_DETAIL[0]?.id ?? ""
  );
  const viewTabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const modTabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    if (view === "beams") {
      setBeamsMounted(true);
    }
  }, [view]);

  const activeModId = MOD_PORTS_DETAIL.some((mod) => mod.id === selectedModId)
    ? selectedModId
    : (MOD_PORTS_DETAIL[0]?.id ?? "");

  const onViewKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, VIEW_TABS.length);
    if (next !== null) {
      e.preventDefault();
      setView(VIEW_TABS[next].id);
      viewTabRefs.current[next]?.focus();
    }
  };

  const onModKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, MOD_PORTS_DETAIL.length);
    if (next !== null) {
      e.preventDefault();
      setSelectedModId(MOD_PORTS_DETAIL[next].id);
      modTabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell mods-showcase-stage">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="LaserIO showcase view">
          {VIEW_TABS.map((tab, idx) => {
            const isActive = view === tab.id;
            return (
              <button
                key={tab.id}
                ref={(el) => {
                  viewTabRefs.current[idx] = el;
                }}
                id={`${baseId}-view-tab-${tab.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={isActive ? 0 : -1}
                aria-selected={isActive}
                aria-controls={`${baseId}-view-panel-${tab.id}`}
                data-active={isActive}
                onClick={() => setView(tab.id)}
                onKeyDown={(e) => onViewKeyDown(e, idx)}
              >
                {tab.label}
              </button>
            );
          })}
        </div>

        <div className="stage-bar-cap">
          {VIEW_TABS.map((tab) => {
            const isActive = view === tab.id;
            return (
              <span key={tab.id} className={isActive ? "" : "is-hidden"} aria-hidden={!isActive || undefined}>
                {tab.caption}
              </span>
            );
          })}
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            id={`${baseId}-view-panel-beams`}
            role="tabpanel"
            aria-labelledby={`${baseId}-view-tab-beams`}
            className={`media-layer ${view === "beams" ? "" : "is-hidden"}`}
            aria-hidden={view !== "beams" || undefined}
          >
            {beamsMounted ? (
              <LazyVideo
                className="stage-media"
                src={BEAMS_VIDEO_SRC}
                poster={BEAMS_POSTER_SRC}
                width={1280}
                height={720}
                active={view === "beams"}
                ariaLabel={BEAMS_ALT}
              />
            ) : (
              <img
                className="stage-media"
                src={BEAMS_POSTER_SRC}
                alt={BEAMS_ALT}
                width={1280}
                height={720}
                loading="lazy"
                decoding="async"
              />
            )}
          </div>
          <div
            id={`${baseId}-view-panel-gui`}
            role="tabpanel"
            aria-labelledby={`${baseId}-view-tab-gui`}
            className={`media-layer ${view === "gui" ? "" : "is-hidden"}`}
            aria-hidden={view !== "gui" || undefined}
          >
            <img
              className="stage-media"
              src={GUI_IMAGE_SRC}
              alt={GUI_ALT}
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
        </div>
      </div>

      <div className="mods-strip" role="tablist" aria-label="Unofficial Marrow mod ports">
        {MOD_PORTS_DETAIL.map((mod, idx) => {
          const isSelected = mod.id === activeModId;
          return (
            <button
              key={mod.id}
              ref={(el) => {
                modTabRefs.current[idx] = el;
              }}
              id={`${baseId}-mod-tab-${mod.id}`}
              type="button"
              role="tab"
              tabIndex={isSelected ? 0 : -1}
              aria-selected={isSelected}
              aria-controls={`${baseId}-mod-panel-${mod.id}`}
              data-active={isSelected}
              className={isSelected ? "mod-item is-active" : "mod-item"}
              style={{
                textAlign: "left",
                padding: "8px 10px",
                borderRadius: "var(--r-2)",
                background: isSelected ? "var(--surface-1)" : "transparent",
                boxShadow: isSelected ? "inset 0 0 0 1px var(--line)" : "none",
                transition: "background 120ms var(--ease-out), box-shadow 120ms var(--ease-out)",
              }}
              onClick={() => setSelectedModId(mod.id)}
              onKeyDown={(e) => onModKeyDown(e, idx)}
            >
              <span className="mod-head">
                <i className={`mod-status-dot ${mod.active ? "is-warn" : ""}`} aria-hidden="true" />
                <span className="mod-name">{mod.name}</span>
              </span>
              <span className="mod-meta mono tnum">
                {mod.license} · {formatInt(mod.loc)} LOC
              </span>
            </button>
          );
        })}
      </div>

      <div
        className="mod-detail-stack"
        style={{
          display: "grid",
          marginTop: "14px",
          paddingTop: "16px",
          borderTop: "1px solid var(--line-weak)",
        }}
      >
        {MOD_PORTS_DETAIL.map((mod) => {
          const isSelected = mod.id === activeModId;
          const recipeCount = VERIFIED_RECIPE_COUNTS[mod.id];
          return (
            <div
              key={mod.id}
              id={`${baseId}-mod-panel-${mod.id}`}
              role="tabpanel"
              aria-labelledby={`${baseId}-mod-tab-${mod.id}`}
              className={isSelected ? "mod-detail is-active" : "mod-detail is-hidden"}
              aria-hidden={!isSelected || undefined}
              style={{
                gridArea: "1 / 1",
                minWidth: 0,
                opacity: isSelected ? 1 : 0,
                visibility: isSelected ? "visible" : "hidden",
                pointerEvents: isSelected ? "auto" : "none",
                transition: "opacity 140ms var(--ease-out)",
              }}
            >
              <div
                className="mod-detail-head"
                style={{
                  display: "flex",
                  alignItems: "center",
                  justifyContent: "space-between",
                  gap: "8px 16px",
                  flexWrap: "wrap",
                }}
              >
                <div
                  style={{
                    display: "inline-flex",
                    alignItems: "center",
                    gap: "10px",
                    flexWrap: "wrap",
                    minWidth: 0,
                  }}
                >
                  <strong style={{ fontSize: "14px", fontWeight: 500, color: "var(--fg)" }}>
                    {mod.name}
                  </strong>
                  <StatusTag tone={mod.tone}>{mod.status}</StatusTag>
                  <span className="mono" style={{ fontSize: "11.5px", color: "var(--fg-3)" }}>
                    {mod.upstream}
                  </span>
                </div>

                <span className="mono tnum" style={{ fontSize: "11.5px", color: "var(--fg-2)" }}>
                  {mod.license} · {formatInt(mod.files)} files · {formatInt(mod.loc)} LOC
                  {recipeCount !== undefined ? ` · ${formatInt(recipeCount)} recipes` : ""}
                </span>
              </div>

              <p
                style={{
                  margin: "8px 0 0",
                  fontSize: "13.5px",
                  lineHeight: "22px",
                  color: "var(--fg-2)",
                  maxWidth: "62ch",
                  textWrap: "pretty",
                }}
              >
                {mod.summary}
              </p>

              <ul
                className="ui-pillars mod-subsystems"
                aria-label={`${mod.name} key primitives`}
                style={{ marginTop: "12px", paddingTop: "12px", gap: "10px 20px" }}
              >
                {mod.subsystems.map((primitive) => (
                  <li key={primitive} className="ui-pillar">
                    <p className="ui-pillar-body" style={{ marginTop: 0, color: "var(--fg-2)" }}>
                      {primitive}
                    </p>
                  </li>
                ))}
              </ul>
            </div>
          );
        })}
      </div>

      <p className="mods-note">
        <span className="tnum">{MOD_PORTS_DETAIL.length}</span> unofficial Marrow ports,{" "}
        <span className="tnum">{formatInt(TOTAL_FILES)}</span> Blood files,{" "}
        <span className="tnum">{formatInt(TOTAL_LOC)}</span> lines verified. Upstream licenses and notices preserved.
      </p>
    </div>
  );
}
