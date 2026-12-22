import { useState } from "react";
import { MOD_PORTS } from "../data/siteData";

type ModsView = "beams" | "gui";

export function ModsShowcaseBeat() {
  const [view, setView] = useState<ModsView>("beams");

  return (
    <div className="stage-shell">
      <div className="stage-bar">
        <div className="whispers" role="tablist" aria-label="LaserIO prototype view">
          <button
            type="button"
            role="tab"
            className="whisper"
            aria-selected={view === "beams"}
            data-active={view === "beams"}
            onClick={() => setView("beams")}
          >
            3D beams
          </button>
          <button
            type="button"
            role="tab"
            className="whisper"
            aria-selected={view === "gui"}
            data-active={view === "gui"}
            onClick={() => setView("gui")}
          >
            Node screen
          </button>
        </div>

        <div className="stage-bar-cap">
          <span className={view === "beams" ? "" : "is-hidden"} aria-hidden={view !== "beams" || undefined}>
            Static prototype scene · Depth-occluded dual-core beams (live node wiring in progress)
          </span>
          <span className={view === "gui" ? "" : "is-hidden"} aria-hidden={view !== "gui" || undefined}>
            Static prototype screen · Classic 9-slice layout (live item icons and slots in progress)
          </span>
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            className={`media-layer ${view === "beams" ? "" : "is-hidden"}`}
            aria-hidden={view !== "beams" || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-laserio-beams.webp"
              alt="Static prototype scene of LaserIO dual-core red, gold, and cyan laser beams occluded behind a stone-brick pillar"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <div
            className={`media-layer ${view === "gui" ? "" : "is-hidden"}`}
            aria-hidden={view !== "gui" || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-laserio-gui.webp"
              alt="Static prototype of Laser Node North screen with six-face tabs, card grid, and docked holder drawer"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
        </div>
      </div>

      <ul className="mods-strip" aria-label="Unofficial Marrow mod port status">
        {MOD_PORTS.map((mod) => (
          <li key={mod.name} className={mod.active ? "mod-item is-active" : "mod-item"}>
            <span className="mod-head">
              <i className={`mod-status-dot ${mod.active ? "is-warn" : ""}`} aria-hidden="true" />
              <span className="mod-name">{mod.name}</span>
            </span>
            <span className="mod-meta">{mod.license} · {mod.status}</span>
          </li>
        ))}
      </ul>
      <p className="mods-note">
        Simulation &amp; assets built; live end-to-end vertical slice in active build. Unofficial Marrow ports with upstream licenses preserved.
      </p>
    </div>
  );
}