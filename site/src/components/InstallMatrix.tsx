import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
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
  const fuseCmd = `marrow fuse --compile my-mod -o pack.clot --mc ${mc}`;
  return {
    mc,
    os,
    label: base.label,
    cmd: `${base.cmd}\n${fuseCmd}`,
  };
}

function moveTabIndex(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

export function InstallMatrix() {
  const uid = useId();
  const [mc, setMc] = useState<McVersion>("1.21.1");
  const [os, setOs] = useState<OsId>("win");
  const mcRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const osRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const onMcKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, VERSIONS.length);
    if (next === null) return;
    e.preventDefault();
    setMc(VERSIONS[next].id);
    mcRefs.current[next]?.focus();
  };

  const onOsKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, OSES.length);
    if (next === null) return;
    e.preventDefault();
    setOs(OSES[next].id);
    osRefs.current[next]?.focus();
  };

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
          {VERSIONS.map((v, idx) => {
            const selected = mc === v.id;
            return (
              <button
                key={v.id}
                ref={(el) => {
                  mcRefs.current[idx] = el;
                }}
                id={`${uid}-mc-${v.id}`}
                type="button"
                role="tab"
                className="tab mono tnum"
                tabIndex={selected ? 0 : -1}
                aria-selected={selected}
                aria-controls={`${uid}-cmd`}
                data-active={selected}
                onClick={() => setMc(v.id)}
                onKeyDown={(e) => onMcKeyDown(e, idx)}
              >
                {v.label}
              </button>
            );
          })}
        </div>

        <div className="tabs" role="tablist" aria-label="Operating system">
          {OSES.map((o, idx) => {
            const selected = os === o.id;
            return (
              <button
                key={o.id}
                ref={(el) => {
                  osRefs.current[idx] = el;
                }}
                id={`${uid}-os-${o.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={selected ? 0 : -1}
                aria-selected={selected}
                aria-controls={`${uid}-cmd`}
                data-active={selected}
                onClick={() => setOs(o.id)}
                onKeyDown={(e) => onOsKeyDown(e, idx)}
              >
                {o.label}
              </button>
            );
          })}
        </div>
      </div>

      <div className="code-wrap">
        <div className="code-bar">
          <span className="code-lang">{active.label}</span>
          <CopyButton text={active.cmd} />
        </div>
        <div id={`${uid}-cmd`} className="code-stack" role="tabpanel" aria-labelledby={`${uid}-mc-${mc} ${uid}-os-${os}`}>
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
              10/10 cold-start 200 OK PNG captures verified (Java 8, fboEnable:true, zero Forge, clean exit 0 in
              6.16 s). Writes Java 8 <code className="inline-code">-javaagent</code> flags only; full world parity
              in progress.
            </span>
            <span
              className={`install-note install-note-status ${!isLegacy ? "" : "is-hidden"}`}
              aria-hidden={isLegacy || undefined}
            >
              Standalone runtime live (Java 25, ARM64 Apple Silicon verified). Requires git, the Blood compiler,
              and JDK 25 on PATH.
            </span>
          </div>

          <span className="install-note">
            Out-of-tree <code className="inline-code">marrow test</code> and{" "}
            <code className="inline-code">marrow fuse</code> resolve the SDK via{" "}
            <code className="inline-code">--sdk &lt;dir&gt;</code>,{" "}
            <code className="inline-code">MARROW_SDK</code>, or the default path above. Add{" "}
            <code className="inline-code">--include-c-tags</code> to embed conventional tags.
          </span>
        </div>

        <Link href="/docs/quickstart" className="text-link">
          <span>Read the quickstart</span>
          <IconArrowRight size={13} />
        </Link>
      </div>
    </div>
  );
}