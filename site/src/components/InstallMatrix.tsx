import { useEffect, useMemo, useState } from "react";
import { getInstallCommand, type McVersion, type OsId } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { CopyButton } from "./Primitives";

const VERSIONS: readonly { id: McVersion; label: string }[] = [
  { id: "1.21.1", label: "1.21.1" },
  { id: "26.1.2", label: "26.1.2" },
  { id: "1.7.10", label: "1.7.10" },
];

const OSES: readonly { id: OsId; label: string }[] = [
  { id: "win", label: "Windows" },
  { id: "mac", label: "macOS" },
  { id: "linux", label: "Linux" },
];

interface InstallEntry {
  mc: McVersion;
  os: OsId;
  label: string;
  cmd: string;
}

function resolveInstallEntry(mc: McVersion, os: OsId): InstallEntry {
  const base = getInstallCommand(mc, os);
  if (mc !== "1.7.10") {
    return { mc, os, label: base.label, cmd: base.cmd };
  }
  const bootstrap =
    os === "win"
      ? "irm https://marrowmc.com/install.ps1 | iex"
      : "curl -fsSL https://marrowmc.com/install.sh | sh";
  const gameDir = os === "win" ? '"$env:TEMP\\marrow-1710"' : "/tmp/marrow-1710";
  return {
    mc,
    os,
    label: base.label,
    cmd: [
      bootstrap,
      `marrow launch-plan --version 1.7.10 --game-dir ${gameDir}`,
      `marrow arena-init --version 1.7.10 --game-dir ${gameDir}`,
    ].join("\n"),
  };
}

export function InstallMatrix() {
  const [mc, setMc] = useState<McVersion>("1.21.1");
  const [os, setOs] = useState<OsId>("win");

  useEffect(() => {
    const ua = navigator.userAgent.toLowerCase();
    if (ua.includes("mac")) setOs("mac");
    else if (ua.includes("linux")) setOs("linux");
    else setOs("win");
  }, []);

  const entries = useMemo(() => {
    const list: (InstallEntry & { key: string; html: string })[] = [];
    for (const v of VERSIONS) {
      for (const o of OSES) {
        const entry = resolveInstallEntry(v.id, o.id);
        list.push({
          ...entry,
          key: `${v.id}:${o.id}`,
          html: highlightCode(entry.cmd, "shell"),
        });
      }
    }
    return list;
  }, []);

  const active = entries.find((e) => e.mc === mc && e.os === os) ?? entries[0];
  const isWin = os === "win";
  const isLegacy = mc === "1.7.10";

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
          {entries.map((entry) => {
            const isActive = entry.mc === mc && entry.os === os;
            return (
              <pre
                key={entry.key}
                className={`code-pre ${isActive ? "" : "is-hidden"}`}
                aria-hidden={!isActive || undefined}
                tabIndex={isActive ? undefined : -1}
              >
                <code dangerouslySetInnerHTML={{ __html: entry.html }} />
              </pre>
            );
          })}
        </div>
      </div>

      <div className="install-foot">
        <div className="install-foot-notes">
          <div className="install-note-stack">
            <span className={`install-note ${isWin ? "" : "is-hidden"}`} aria-hidden={!isWin || undefined}>
              Installs <code className="inline-code">~/.local/bin/marrow.exe</code> and preserves the SDK in{" "}
              <code className="inline-code">{"$env:LOCALAPPDATA\\marrow\\sdk"}</code>.
            </span>
            <span className={`install-note ${!isWin ? "" : "is-hidden"}`} aria-hidden={isWin || undefined}>
              Installs <code className="inline-code">~/.local/bin/marrow</code> and preserves the SDK in{" "}
              <code className="inline-code">~/.local/share/marrow/sdk</code>.
            </span>
          </div>

          <div className="install-note-stack">
            <span
              className={`install-note install-note-status ${isLegacy ? "is-legacy" : "is-hidden"}`}
              aria-hidden={!isLegacy || undefined}
            >
              Title-screen boot and HUD screenshot verified live (Java 8); Prism auto-install and full mod parity in
              progress.
            </span>
            <span
              className={`install-note install-note-status ${!isLegacy ? "" : "is-hidden"}`}
              aria-hidden={isLegacy || undefined}
            >
              Standalone runtime live (Java 25). Requires git, the Blood compiler, and JDK 25 on PATH.
            </span>
          </div>
        </div>

        <Link href="/docs/quickstart" className="text-link">
          <span>Read the quickstart</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}