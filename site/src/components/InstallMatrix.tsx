import { useEffect, useState } from "react";
import { getInstallCommand, type McVersion, type OsId } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { CodeBlock } from "./Primitives";

const VERSIONS: McVersion[] = ["1.21.1", "26.1.2"];
const OSES: { id: OsId; label: string }[] = [
  { id: "win", label: "Windows" },
  { id: "mac", label: "macOS" },
  { id: "linux", label: "Linux" },
];

export function InstallMatrix() {
  const [mc, setMc] = useState<McVersion>("1.21.1");
  const [os, setOs] = useState<OsId>("win");

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const { cmd, label } = getInstallCommand(mc, os);

  return (
    <div className="install-block">
      <div className="install-controls">
        <div className="tabs" role="tablist" aria-label="Minecraft version">
          {VERSIONS.map((v) => (
            <button
              key={v}
              type="button"
              role="tab"
              className="tab mono tnum"
              aria-selected={mc === v}
              data-active={mc === v}
              onClick={() => setMc(v)}
            >
              {v}
            </button>
          ))}
        </div>

        <div className="tabs" role="tablist" aria-label="Operating system">
          {OSES.map((o) => (
            <button
              key={o.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={os === o.id}
              data-active={os === o.id}
              onClick={() => setOs(o.id)}
            >
              {o.label}
            </button>
          ))}
        </div>
      </div>

      <CodeBlock code={cmd} lang="shell" label={label} />

      <div className="install-foot">
        <span>Installs <code>marrow</code> to <code>~/.local/bin</code> on your PATH. Requires Blood. Standalone 1.7.10 is planned.</span>
        <Link href="/docs/quickstart" className="text-link">
          <span>Read the quickstart</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}
