import { useState } from "react";
import { GLSL_VERIFIED_PACKS } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";

const STAGES_BY_ID: Record<string, number> = {
  bsl: 56,
  "comp-reimagined": 52,
  "comp-unbound": 52,
  "makeup-ultrafast": 48,
};

function cleanPackName(name: string): string {
  return name.replace("MakeUp - UltraFast", "MakeUp-UltraFast");
}

export function GlslCompilerBeat() {
  const [open, setOpen] = useState(false);

  return (
    <div>
      <div className="home-shader-note">
        <span>
          Also compiles standard OptiFine and Iris shaderpacks to OpenGL 3.3 and 4.1 Core for
          Windows, Linux, and macOS (<strong>416/416</strong> stages verified). Live shadow and MRT
          rendering is wiring in.
        </span>
        <span className="home-shader-note-actions">
          <button
            type="button"
            className="text-link"
            aria-expanded={open}
            onClick={() => setOpen((v) => !v)}
          >
            {open ? "Hide packs" : "View packs"}
          </button>
          <Link href="/docs/first-shaderpack-glsl" className="text-link">
            <span>Docs</span>
            <IconArrowRight size={12} />
          </Link>
        </span>
      </div>

      {open && (
        <div className="home-shader-table-wrap">
          <table className="home-shader-table">
            <thead>
              <tr>
                <th>Pack</th>
                <th className="is-num">Passes</th>
                <th className="is-num">Options</th>
                <th className="is-num">Shadow</th>
                <th className="is-num">Core 330 &amp; 410</th>
              </tr>
            </thead>
            <tbody>
              {GLSL_VERIFIED_PACKS.map((pack) => {
                const stages = STAGES_BY_ID[pack.id] ?? pack.passes * 2;
                return (
                  <tr key={pack.id}>
                    <td>{cleanPackName(pack.name)}</td>
                    <td className="is-num">{pack.passes}</td>
                    <td className="is-num">{pack.options.toLocaleString("en-US")}</td>
                    <td className="is-num">{pack.shadowResPx.toLocaleString("en-US")} px</td>
                    <td className="is-num">
                      {stages}/{stages} pass
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}