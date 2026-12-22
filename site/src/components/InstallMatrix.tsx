import { useEffect, useState } from "react";
import { getInstallCommand, type McVersion, type OsId } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { CopyButton } from "./Primitives";

const VERSIONS: { id: McVersion; label: string }[] = [
  { id: "1.21.1", label: "1.21.1" },
  { id: "26.1.2", label: "26.1.2" },
];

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

  const active = getInstallCommand(mc, os);

  return (
    <div className="install-block">
      <div className="install-controls">
        <div className="tabs" role="tablist" aria-label="Minecraft version">
          {VERSIONS.map((v) => (
            <button
              key={v.id}
              type="button"
              role="tab"
              className="tab mono tnum"
              aria-selected={mc === v.id}
              data-active={mc === v.id}
              onClick={() => setMc(v.id)}
            >
              {v.label}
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

      <div className="code-wrap">
        <div className="code-bar">
          <span className="code-lang">{active.label}</span>
          <CopyButton text={active.cmd} />
        </div>
        <div className="code-stack">
          {OSES.map((o) => {
            const entry = getInstallCommand(mc, o.id);
            const isActive = o.id === os;
            return (
              <pre
                key={o.id}
                className={`code-pre ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
              >
                <code dangerouslySetInnerHTML={{ __html: highlightCode(entry.cmd, "shell") }} />
              </pre>
            );
          })}
        </div>
      </div>

      <div className="install-foot">
        <span>
          Installs <code className="inline-code">marrow</code> to <code className="inline-code">~/.local/bin</code>.
          Requires the Blood compiler on PATH (1.21.1 and 26.1.2 standalone runtime live; 1.7.10 vanilla title-screen
          boot verified live, GL and full parity in progress).
        </span>
        <Link href="/docs/quickstart" className="text-link">
          <span>Read the quickstart</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}