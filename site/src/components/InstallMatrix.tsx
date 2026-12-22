import { useEffect, useState } from "react";
import { getInstallCommand, type InstallMode, type McVersion, type OsId } from "../data/siteData";
import { CodeBlock } from "./Primitives";

const VERSIONS: McVersion[] = ["1.7.10", "1.21.1", "26.1.2"];
const OSES: { id: OsId; label: string }[] = [
  { id: "win", label: "Windows" },
  { id: "mac", label: "macOS" },
  { id: "linux", label: "Linux" },
];
const MODES: { id: InstallMode; label: string }[] = [
  { id: "prism", label: "PrismLauncher" },
  { id: "cli", label: "CLI" },
  { id: "mcp", label: "Agent MCP" },
];

export function InstallMatrix() {
  const [mc, setMc] = useState<McVersion>("1.21.1");
  const [os, setOs] = useState<OsId>("win");
  const [mode, setMode] = useState<InstallMode>("prism");

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const result = getInstallCommand(mc, os, mode);

  return (
    <div className="bench install-body">
      <div className="install-controls">
        <div className="install-group">
          <span className="install-group-lbl">MC</span>
          <div className="tabs" role="tablist" aria-label="Minecraft version">
            {VERSIONS.map((v) => (
              <button
                key={v}
                type="button"
                role="tab"
                className="tab mono"
                aria-selected={mc === v}
                data-active={mc === v}
                onClick={() => setMc(v)}
              >
                {v}
              </button>
            ))}
          </div>
        </div>

        <div className="install-group">
          <span className="install-group-lbl">OS</span>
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

        <div className="install-group">
          <span className="install-group-lbl">Mode</span>
          <div className="tabs" role="tablist" aria-label="Install mode">
            {MODES.map((m) => (
              <button
                key={m.id}
                type="button"
                role="tab"
                className="tab"
                aria-selected={mode === m.id}
                data-active={mode === m.id}
                onClick={() => setMode(m.id)}
              >
                {m.label}
              </button>
            ))}
          </div>
        </div>
      </div>

      <CodeBlock
        code={result.cmd}
        lang={result.lang}
        label={mode === "mcp" ? "mcp.json" : os === "win" ? "PowerShell" : "Shell"}
      />

      <div className="install-note">{result.note}</div>
    </div>
  );
}