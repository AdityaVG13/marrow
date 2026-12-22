import { useEffect, useState } from "react";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { LazyVideo } from "./LazyVideo";

const OTHER_PORTS = [
  {
    name: "JEI",
    pkg: "jei",
    license: "MIT",
    desc: "40 keybinds, DAG recipe tree and BOM calculator (1x/16x/64x), bookmark groups, ^color search, and JUT2 cheat give.",
  },
  {
    name: "Refined Storage 2",
    pkg: "refinedstorage",
    license: "MIT",
    desc: "352/352 upstream blocks (368 total), 423 items, lossless 64-bit inventory hashes, and 6 keybinds.",
  },
  {
    name: "Ender IO",
    pkg: "enderio",
    license: "CC0",
    desc: "825/825 blocks (838 total), 939/939 real items (982 total), conduits, painted facades, and Modded Conduits.",
  },
  {
    name: "Mekanism",
    pkg: "mekanism",
    license: "MIT",
    desc: "Mekanism + Generators: 228/228 registered blocks, 414/414 items, 22 fluids, 67 chemicals, 2 entities, 10 keybinds, 11 vanilla worldgen features.",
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
                mp4Src="/media/laserio-beams-loop.mp4"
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
          <figcaption>LaserIO 3D nodes and beams: 3/3 blocks, 20/20 items, inline LIOM1 metadata (MIT, unofficial port).</figcaption>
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
        All five are unofficial Blood ports under permissive licenses (MIT, BSD, Apache-2.0, CC0,
        Unlicense) with standalone LICENSE and THIRD_PARTY_NOTICES.md files. All five reach 100%
        registered block and item catalog parity with unit tests; live end-to-end gameplay
        verification is finishing.
      </p>
    </div>
  );
}