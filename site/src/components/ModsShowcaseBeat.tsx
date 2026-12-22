import { useEffect, useState } from "react";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { LazyVideo } from "./LazyVideo";

const OTHER_PORTS = [
  {
    name: "JEI",
    pkg: "jei",
    license: "MIT",
    desc: "Item index, recipe and use lookup across 58 data-driven categories, and transfer.",
  },
  {
    name: "Refined Storage 2",
    pkg: "refinedstorage",
    license: "MIT",
    desc: "20 interactive storage, crafting, pattern, fluid, and wireless screens across 28 node kinds.",
  },
  {
    name: "Ender IO",
    pkg: "enderio",
    license: "CC0",
    desc: "4-in-1 conduits, painted facades, 26 interactive screens, Soul Vial, and Dark Steel gear.",
  },
  {
    name: "Mekanism",
    pkg: "mekanism",
    license: "MIT",
    desc: "7-metal 5x ore chains, 8 multiblocks, 34 screens, Robit, and modular MekaSuit.",
  },
] as const;

export function ModsShowcaseBeat() {
  const [videoMounted, setVideoMounted] = useState(false);

  useEffect(() => {
    setVideoMounted(true);
  }, []);

  return (
    <div className="stage-shell">
      <div className="home-media-grid-2" style={{ marginTop: 0 }}>
        <figure className="home-media-fig">
          <div className="stage-frame">
            {videoMounted ? (
              <LazyVideo
                className="stage-media"
                src="/media/laserio-beams-loop.webm"
                poster="/media/laserio-beams-loop-poster.webp"
                width={1280}
                height={720}
                active
                ariaLabel="LaserIO open-cage 3D laser nodes and dual-core beams running on standalone vanilla Minecraft 26.1.2"
              />
            ) : (
              <img
                className="stage-media"
                src="/media/laserio-beams-loop-poster.webp"
                alt="LaserIO open-cage 3D laser nodes and dual-core beams"
                width={1280}
                height={720}
                loading="lazy"
                decoding="async"
              />
            )}
          </div>
          <figcaption>LaserIO 3D nodes and beams (MIT, unofficial port).</figcaption>
        </figure>

        <figure className="home-media-fig">
          <div className="stage-frame">
            <img
              className="stage-media"
              src="/media/standalone-laserio-gui.webp"
              alt="LaserIO six-face node configuration screen rendered with Marrow native Minecraft UI"
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
            />
          </div>
          <figcaption>Six-face card configuration UI and docked card holder.</figcaption>
        </figure>
      </div>

      <ul className="home-mods-list" aria-label="Additional unofficial mod ports in progress">
        {OTHER_PORTS.map((mod) => (
          <li key={mod.pkg} className="home-mods-row">
            <span className="home-mods-name">{mod.name}</span>
            <span className="home-mods-desc">{mod.desc}</span>
            <span className="home-mods-meta">
              <span>{mod.license}</span>
              <Link href={`/api/?pkg=${mod.pkg}`} className="text-link">
                <span>API</span>
                <IconArrowRight size={12} />
              </Link>
            </span>
          </li>
        ))}
      </ul>

      <p className="hero-caption">
        All five are unofficial Blood ports preserving upstream permissive licenses. Live in-game
        parity captures for the remaining four are in progress.
      </p>
    </div>
  );
}