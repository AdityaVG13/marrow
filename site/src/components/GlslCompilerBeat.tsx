import { useState } from "react";
import { GLSL_VERIFIED_PACKS } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";

export function GlslCompilerBeat() {
  const [open, setOpen] = useState(false);

  return (
    <div>
      <div className="home-shader-note">
        <span>
          External OptiFine and Iris shaderpacks (BSL, Complementary Reimagined, MakeUp-UltraFast,
          Bliss) compile and link <strong>140/140</strong> stages at GLSL 330/410 Core. Composite
          BSL is live today; full <span className="mono">gbuffers_*</span> and{" "}
          <span className="mono">shadow</span> pass parity is in
          active rollout.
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
                <th className="is-num">Shadow</th>
                <th className="is-num">Core 330 &amp; 410</th>
                <th>Runtime</th>
              </tr>
            </thead>
            <tbody>
              {GLSL_VERIFIED_PACKS.map((pack) => (
                <tr key={pack.id}>
                  <td>{pack.name}</td>
                  <td className="is-num">{pack.shadowResPx.toLocaleString("en-US")} px</td>
                  <td className="is-num">Linked</td>
                  <td>{pack.status}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
}