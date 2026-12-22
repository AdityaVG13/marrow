import { useEffect, useId, useRef, useState, type KeyboardEvent } from "react";
import { LazyVideo } from "./LazyVideo";
import { StatusTag } from "./StatusTag";

type EmberViewId = "construct" | "armor" | "portal";

interface EmberView {
  id: EmberViewId;
  label: string;
  kind: "video" | "image";
  src: string;
  poster?: string;
  alt: string;
  caption: string;
}

const EMBER_VIEWS: readonly EmberView[] = [
  {
    id: "construct",
    label: "Animated construct",
    kind: "video",
    src: "/media/ember-3d-reel.webm",
    poster: "/media/ember-3d-reel-poster.webp",
    alt: "Standalone vanilla Minecraft 26.1.2 sunset courtyard with a multi-part animated 3D Ember Relic construct rotating above an Ember Pedestal beside a fluid tank and Ember Forge",
    caption:
      "Multi-part Ember Relic construct rotating above an Ember Pedestal beside a molten fluid tank on standalone vanilla 26.1.2.",
  },
  {
    id: "armor",
    label: "3D armor & tools",
    kind: "image",
    src: "/media/standalone-armor-3d.webp",
    alt: "Custom 3D Ember armor mounted on an armor stand with baked 2D item-frame icons, custom pickaxe, custom blocks, and the Ember Shield HUD on standalone vanilla 26.1.2",
    caption:
      "Custom 3D Ember armor on a stand, off-screen baked item-frame icons, custom pickaxe, and the Ember Shield HUD.",
  },
  {
    id: "portal",
    label: "Portal & fluid tank",
    kind: "image",
    src: "/media/standalone-portal-tank.webp",
    alt: "Translucent glowing Ember portal frame beside a molten fluid tank with a visible glass fill level, Ember Forge, and pedestal on standalone vanilla 26.1.2",
    caption:
      "Translucent glowing Ember portal frame and glass fluid tank with a visible fill level at sunset on standalone vanilla 26.1.2.",
  },
];

const EMBER_PILLARS = [
  {
    title: "Vertex32Builder + 47-tile CTM",
    body: "Compact 32-byte vertices with per-vertex ambient occlusion and 47-tile connected textures baked into MMDL.",
  },
  {
    title: "EQUIPPABLE armor + 88 B ItemDef",
    body: "Custom 3D armor records, tools, and fixed 88-byte item descriptors serialized straight into binary MCDF tables.",
  },
  {
    title: "MSH2 quarter-pixel compound shapes",
    body: "Multi-part voxel meshes with quarter-pixel bounds paired with off-screen IconBaker isometric GUI icons.",
  },
] as const;

export function Ember3dBeat() {
  const baseId = useId();
  const [activeId, setActiveId] = useState<EmberViewId>("construct");
  const [videoMounted, setVideoMounted] = useState(false);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  useEffect(() => {
    if (activeId === "construct") {
      setVideoMounted(true);
    }
  }, [activeId]);

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % EMBER_VIEWS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + EMBER_VIEWS.length) % EMBER_VIEWS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = EMBER_VIEWS.length - 1;
    if (next !== null) {
      e.preventDefault();
      setActiveId(EMBER_VIEWS[next].id);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell ember-3d-stage">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="Custom 3D content">
          {EMBER_VIEWS.map((view, idx) => {
            const isActive = view.id === activeId;
            return (
              <button
                key={view.id}
                ref={(el) => {
                  tabRefs.current[idx] = el;
                }}
                id={`${baseId}-tab-${view.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={isActive ? 0 : -1}
                aria-selected={isActive}
                aria-controls={`${baseId}-panel-${view.id}`}
                data-active={isActive}
                onClick={() => setActiveId(view.id)}
                onKeyDown={(e) => onTabKeyDown(e, idx)}
              >
                {view.label}
              </button>
            );
          })}
        </div>

        <StatusTag tone="live">Live 26.1.2</StatusTag>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          {EMBER_VIEWS.map((view) => {
            const isActive = view.id === activeId;
            const poster = view.poster ?? view.src;
            return (
              <div
                key={view.id}
                id={`${baseId}-panel-${view.id}`}
                role="tabpanel"
                aria-labelledby={`${baseId}-tab-${view.id}`}
                className={`media-layer ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                {view.kind === "video" && videoMounted ? (
                  <LazyVideo
                    className="stage-media"
                    src={view.src}
                    poster={poster}
                    width={1280}
                    height={720}
                    active={isActive}
                    ariaLabel={view.alt}
                  />
                ) : (
                  <img
                    className="stage-media"
                    src={poster}
                    alt={view.alt}
                    width={1280}
                    height={720}
                    loading="lazy"
                    decoding="async"
                  />
                )}
              </div>
            );
          })}
        </div>
      </div>

      <div className="hero-caption-stack" aria-live="off">
        {EMBER_VIEWS.map((view) => {
          const isActive = view.id === activeId;
          return (
            <p
              key={view.id}
              className={`hero-caption ${isActive ? "" : "is-hidden"}`}
              aria-hidden={!isActive || undefined}
            >
              {view.caption}
            </p>
          );
        })}
      </div>

      <ul className="ui-pillars" aria-label="Custom 3D pipeline primitives">
        {EMBER_PILLARS.map((item) => (
          <li key={item.title} className="ui-pillar">
            <strong className="ui-pillar-title tnum">{item.title}</strong>
            <p className="ui-pillar-body">{item.body}</p>
          </li>
        ))}
      </ul>
    </div>
  );
}
