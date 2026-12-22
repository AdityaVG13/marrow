import { useState } from "react";
import { NATIVE_UI_STRIP } from "../data/siteData";
import { LazyVideo } from "./LazyVideo";

type UiTab = "dark" | "light" | "3d";

const UI_TABS: readonly { id: UiTab; label: string; caption: string }[] = [
  { id: "dark", label: "Dark UI", caption: "Dark-slate panels, gauges, and side-config grids" },
  { id: "light", label: "Light UI", caption: "Classic stone panels with crisp integer pixel scaling" },
  { id: "3d", label: "3D & particles", caption: "Custom blocks, armor, and additive particle bursts" },
];

export function NativeUiBeat() {
  const [tab, setTab] = useState<UiTab>("dark");

  return (
    <div className="stage-shell">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="Native UI and 3D view">
          {UI_TABS.map((item) => (
            <button
              key={item.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={tab === item.id}
              data-active={tab === item.id}
              onClick={() => setTab(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>

        <div className="stage-bar-cap">
          {UI_TABS.map((item) => (
            <span
              key={item.id}
              className={tab === item.id ? "" : "is-hidden"}
              aria-hidden={tab !== item.id || undefined}
            >
              {item.caption}
            </span>
          ))}
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            className={`media-layer ${tab === "dark" ? "" : "is-hidden"}`}
            aria-hidden={tab !== "dark" || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-showcase-dark.webp"
              alt="Dark-slate Minecraft-native machine screen with gauges and side I/O grid"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <div
            className={`media-layer ${tab === "light" ? "" : "is-hidden"}`}
            aria-hidden={tab !== "light" || undefined}
          >
            <img
              className="stage-media"
              src="/media/standalone-showcase-light.webp"
              alt="Light stone Minecraft-native UI showcase with sharp beveled panels and slots"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <div
            className={`media-layer ${tab === "3d" ? "" : "is-hidden"}`}
            aria-hidden={tab !== "3d" || undefined}
          >
            <LazyVideo
              src="/media/ember-3d-reel.webm"
              poster="/media/ember-3d-reel-poster.webp"
              width={1280}
              height={720}
              active={tab === "3d"}
              ariaLabel="Custom 3D blocks, armor, and particles rendered natively in Minecraft"
            />
          </div>
        </div>
      </div>

      <div className="ui-strip">
        {NATIVE_UI_STRIP.map((item) => (
          <figure key={item.id} className="ui-strip-item">
            <div className="ui-strip-frame">
              <img
                src={item.src}
                alt={item.alt}
                width={1280}
                height={720}
                loading="lazy"
                decoding="async"
              />
            </div>
            <figcaption className="ui-strip-cap">{item.title}</figcaption>
          </figure>
        ))}
      </div>
    </div>
  );
}
