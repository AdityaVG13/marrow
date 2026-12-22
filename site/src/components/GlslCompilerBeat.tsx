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
          Across 5 external OptiFine and Iris shaderpacks and 3 dimensions (including BSL,
          Complementary Reimagined, MakeUp-UltraFast, and Bliss),{" "}
          <strong>1,200/1,200</strong> pass pairs (<strong>2,400/2,400</strong> stages, 0 failed at
          GLSL 330/410 Core) pass <span className="mono">glslangValidator</span>. Composite BSL is
          live today; <strong>22/22</strong> opt-in geometry stages compile behind{" "}
          <span className="mono">bloodstream.gbuffers_enabled</span> while full{" "}
          <span className="mono">gbuffers_*</span> and <span className="mono">shadow</span> pass
          parity rolls out.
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
          <Link href="/docs/first-shaderpack-glsl/" className="text-link">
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