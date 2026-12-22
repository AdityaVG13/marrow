import { useState } from "react";
import { MOD_PORTS } from "../data/siteData";
import { LazyVideo } from "./LazyVideo";

type ModsView = "beams" | "gui";

export function ModsShowcaseBeat() {
  const [view, setView] = useState<ModsView>("beams");

  return (
    <div className="stage-shell">
      <div className="stage-bar">
        <div className="whispers" role="tablist" aria-label="LaserIO view">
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
            1:1 interface
          </button>
        </div>

        <div className="stage-bar-cap">
          <span className={view === "beams" ? "" : "is-hidden"} aria-hidden={view !== "beams" || undefined}>
            LaserIO dual-core beams routed in Blood
          </span>
          <span className={view === "gui" ? "" : "is-hidden"} aria-hidden={view !== "gui" || undefined}>
            Laser Node screen with six-face tabs and MIT sprites
          </span>
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            className={`media-layer ${view === "beams" ? "" : "is-hidden"}`}
            aria-hidden={view !== "beams" || undefined}
          >
            <LazyVideo
              src="/media/laserio-beams-loop.webm"
              poster="/media/laserio-beams-loop-poster.webp"
              width={1280}
              height={720}
              active={view === "beams"}
              ariaLabel="LaserIO 3D dual-core laser beams routed cleanly in Minecraft"
            />
          </div>
          <div
            className={`media-layer ${view === "gui" ? "" : "is-hidden"}`}
            aria-hidden={view !== "gui" || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-laserio-gui.webp"
              alt="LaserIO node screen with six-face tabs, card grid, and docked holder drawer"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
        </div>
      </div>

      <ul className="mods-strip" aria-label="Verified open-source mod ports">
        {MOD_PORTS.map((mod) => (
          <li key={mod.name} className={mod.live ? "mod-item is-live" : "mod-item"}>
            {mod.live && <i className="mod-live-dot" aria-hidden="true" />}
            <span className="mod-name">{mod.name}</span>
            <span className="mod-meta">{mod.meta}</span>
          </li>
        ))}
      </ul>
    </div>
  );
}
