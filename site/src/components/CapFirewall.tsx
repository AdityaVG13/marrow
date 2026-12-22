import { useState } from "react";
import { CAP_DEFS } from "../data/siteData";
import { CodeBlock, StatusTag } from "./Primitives";

export function CapFirewall() {
  const [selected, setSelected] = useState<string[]>(["Hud", "Input"]);
  const [showAdvanced, setShowAdvanced] = useState(false);

  const toggle = (id: string) => {
    setSelected((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]));
  };

  const engineCaps = CAP_DEFS.filter((c) => c.group === "engine" && (showAdvanced || c.primary));
  const hostCaps = CAP_DEFS.filter((c) => c.group === "host");

  const activeDefs = CAP_DEFS.filter((c) => selected.includes(c.id));
  let mask = 0;
  for (const d of activeDefs) mask |= 1 << d.bit;
  const hostCount = activeDefs.filter((c) => c.group === "host").length;
  const isPure = hostCount === 0;

  const capsLiteral = activeDefs.length ? activeDefs.map((c) => `.${c.id}`).join(", ") : "";
  const manifest = `Mod {
    id: "my-mod"
    version: "0.1.0"
    side: .Client
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [${capsLiteral}]
    deps: []
}`;

  const hexMask = "0x" + (mask >>> 0).toString(16).toUpperCase().padStart(8, "0");

  return (
    <div className="bench cap-split">
      <div className="cap-left">
        <div>
          <div className="cap-group-label">
            <span>Engine capabilities (sandboxed)</span>
            <button
              type="button"
              className="whisper"
              onClick={() => setShowAdvanced((v) => !v)}
            >
              {showAdvanced ? "Fewer" : "+3 advanced"}
            </button>
          </div>
          <div className="cap-grid">
            {engineCaps.map((cap) => {
              const checked = selected.includes(cap.id);
              return (
                <label key={cap.id} className="cap-item" data-checked={checked}>
                  <input type="checkbox" checked={checked} onChange={() => toggle(cap.id)} />
                  <div>
                    <div className="cap-item-name">
                      <span>.{cap.id}</span>
                      <StatusTag>bit {cap.bit}</StatusTag>
                    </div>
                    <div className="cap-item-desc">{cap.desc}</div>
                  </div>
                </label>
              );
            })}
          </div>
        </div>

        <div>
          <div className="cap-group-label">
            <span>Host capabilities (blocked by default)</span>
            <StatusTag tone="warn">--allow-host-caps</StatusTag>
          </div>
          <div className="cap-grid">
            {hostCaps.map((cap) => {
              const checked = selected.includes(cap.id);
              return (
                <label key={cap.id} className="cap-item is-host" data-checked={checked}>
                  <input type="checkbox" checked={checked} onChange={() => toggle(cap.id)} />
                  <div>
                    <div className="cap-item-name">
                      <span>.{cap.id}</span>
                      <StatusTag tone={checked ? "warn" : "neutral"}>bit {cap.bit}</StatusTag>
                    </div>
                    <div className="cap-item-desc">{cap.desc}</div>
                  </div>
                </label>
              );
            })}
          </div>
        </div>
      </div>

      <div className="cap-right">
        <div className={`cap-verdict ${isPure ? "is-pure" : "is-host"}`} role="status">
          <span>
            {isPure
              ? "Pure sandbox · 0 host syscalls"
              : "Explicit host grant required — blocked by blood check"}
          </span>
          <StatusTag tone={isPure ? "ok" : "warn"}>
            {isPure ? "PASS" : `${hostCount} HOST`}
          </StatusTag>
        </div>

        <div className="cap-mask-row">
          <span style={{ color: "var(--fg-3)" }}>caps_mask</span>
          <span className="tnum" style={{ color: isPure ? "var(--fg)" : "var(--warn)" }}>
            {hexMask}u64
          </span>
        </div>

        <CodeBlock code={manifest} lang="blood" label="marrow.blood" />

        <div style={{ fontSize: 12, color: "var(--fg-3)", lineHeight: 1.5 }}>
          {isPure
            ? "Even if this mod had a bug, the compiler will not link std.sys.Fs, std.sys.Net, or std.sys.Process into its dispatch block."
            : "marrow fuse refuses any host capability unless you explicitly pass --allow-host-caps, and Probe highlights it in amber."}
        </div>
      </div>
    </div>
  );
}