import { useState } from "react";
import { CAP_DEFS } from "../data/siteData";
import { StatusTag } from "./StatusTag";

interface FirewallLane {
  name: string;
  tier: "sandbox" | "elevated";
  scope: string;
  detail: string;
}

const FIREWALL_LANES: readonly FirewallLane[] = [
  { name: "Core", tier: "sandbox", scope: "marrow.Host", detail: "Logging, time, input, assets, and machine pools." },
  { name: "Ui", tier: "sandbox", scope: "marrow.Ui", detail: "2D HUD panels, controls, and semantic UI tree nodes." },
  { name: "WorldRead", tier: "sandbox", scope: "marrow.World", detail: "Read block state IDs and dimension metadata." },
  { name: "WorldWrite", tier: "sandbox", scope: "marrow.World", detail: "Queue block updates onto the bounded CmdRing." },
  { name: "Net", tier: "sandbox", scope: "blood:raw", detail: "Framed game packets with no raw OS socket access." },
  { name: "Save", tier: "elevated", scope: "marrow.Data", detail: "Scoped persistence inside the world save and config/marrow.bcfg." },
  { name: "Admin", tier: "elevated", scope: "--allow-host-caps", detail: "Slot inspection, hot reload, and opt-in host Fs, NetRaw, and Process." },
];

interface ModSlot {
  id: string;
  name: string;
  caps: readonly string[];
  target?: boolean;
}

const MOD_SLOTS: readonly ModSlot[] = [
  { id: "00", name: "bloodstream", caps: ["Core", "Ui"] },
  { id: "01", name: "laserio", caps: ["WorldRead", "WorldWrite", "Core"] },
  { id: "02", name: "jei", caps: ["Ui", "Core"] },
  { id: "03", name: "experimental_mod", caps: ["WorldRead", "Ui"], target: true },
  { id: "04", name: "vitals", caps: ["Ui"] },
];

const TRAP_LOG = [
  "1/3  on_hud trap: slice index out of bounds -> caught at slot 03 boundary",
  "2/3  on_hud trap: repeated fault in experimental_mod -> warning recorded",
  "3/3  threshold hit (3/3) -> slot 03 detached and marked Quarantined",
] as const;

const HOST_CAPS = CAP_DEFS.filter((c) => c.group === "host");
const TRAP_LIMIT = 3;

export function SafetyQuarantineBeat() {
  const [traps, setTraps] = useState(0);
  const quarantined = traps >= TRAP_LIMIT;

  const sandboxLanes = FIREWALL_LANES.filter((l) => l.tier === "sandbox");
  const elevatedLanes = FIREWALL_LANES.filter((l) => l.tier === "elevated");

  return (
    <div className="slot-quarantine reload-split">
      <div className="bench-card slot-quarantine-firewall" role="region" aria-label="Explicit capability firewall">
        <div className="bench-card-top bench-card-top-tight">
          <span className="bench-kicker">Capability firewall</span>
          <StatusTag tone="ok">Deny by default</StatusTag>
        </div>

        <p className="bench-card-desc" style={{ marginTop: 10, marginBottom: 16 }}>
          Every mod declares the exact capabilities it uses. Undeclared services never compile into its{" "}
          <code className="inline-code">needs</code> contract.
        </p>

        <div className="slot-quarantine-group">
          <div className="bench-mini-head" style={{ marginBottom: 6 }}>
            <span className="bench-mini-meta">Sandboxed engine capabilities</span>
            <span className="bench-mini-meta mono">Declared in marrow.blood</span>
          </div>
          <dl className="bench-kv" style={{ margin: "0 0 16px" }}>
            {sandboxLanes.map((lane) => (
              <div key={lane.name} className="bench-kv-row slot-quarantine-cap">
                <dt>
                  <StatusTag tone="ok">{lane.name}</StatusTag>
                  <span className="bench-mini-meta">{lane.detail}</span>
                </dt>
                <dd className="mono bench-mini-meta">{lane.scope}</dd>
              </div>
            ))}
          </dl>
        </div>

        <div className="slot-quarantine-group is-elevated">
          <div className="bench-mini-head" style={{ marginBottom: 6 }}>
            <span className="bench-mini-meta">Elevated and host-gated</span>
            <span className="bench-mini-meta mono">Opt-in only</span>
          </div>
          <dl className="bench-kv" style={{ margin: "0 0 14px" }}>
            {elevatedLanes.map((lane) => (
              <div key={lane.name} className="bench-kv-row slot-quarantine-cap">
                <dt>
                  <StatusTag tone="warn">{lane.name}</StatusTag>
                  <span className="bench-mini-meta">{lane.detail}</span>
                </dt>
                <dd className="mono bench-mini-meta">{lane.scope}</dd>
              </div>
            ))}
          </dl>
        </div>

        <p className="bench-card-foot" style={{ marginTop: "auto" }}>
          Raw host bits ({HOST_CAPS.map((c) => `${c.id} b${c.bit}`).join(", ")}) stay blocked unless the pack
          author passes <code className="inline-code">--allow-host-caps</code>.
        </p>
      </div>

      <div className="reload-pipe slot-quarantine-sim" role="region" aria-label="Interactive slot quarantine simulator">
        <div className="code-bar" style={{ flexWrap: "wrap" }}>
          <span className="code-lang tnum">
            {quarantined ? "4 / 5 slots active · 1 quarantined" : "5 / 5 slots active · 0 traps"}
          </span>
          <div className="slot-quarantine-actions" style={{ display: "inline-flex", alignItems: "center", gap: 8 }}>
            <button
              type="button"
              className="btn slot-quarantine-trigger"
              style={{ height: 28, padding: "0 10px", fontSize: 12 }}
              disabled={quarantined}
              onClick={() => setTraps(TRAP_LIMIT)}
            >
              Trigger fault in slot 03
            </button>
            <button
              type="button"
              className="whisper slot-quarantine-reset"
              disabled={!quarantined}
              onClick={() => setTraps(0)}
            >
              Reset
            </button>
          </div>
        </div>

        <ol className="reload-steps slot-quarantine-list" aria-label="Mod slot status">
          {MOD_SLOTS.map((slot) => {
            const isTripped = Boolean(slot.target && quarantined);
            return (
              <li
                key={slot.id}
                className={`reload-step slot-quarantine-row ${isTripped ? "is-quarantined" : ""}`}
                data-state={isTripped ? "quarantined" : "healthy"}
              >
                <span className="reload-step-num mono tnum">{slot.id}</span>
                <div
                  className="reload-step-body"
                  style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 12, flexWrap: "wrap" }}
                >
                  <div style={{ minWidth: 0 }}>
                    <strong className="reload-step-title mono">{slot.name}</strong>
                    <p className="reload-step-detail mono tnum">
                      [{slot.caps.join(", ")}]
                      {slot.target ? ` · traps ${traps}/${TRAP_LIMIT}` : ""}
                    </p>
                  </div>
                  <StatusTag tone={isTripped ? "danger" : "ok"}>
                    {isTripped ? "Quarantined" : "Healthy · 60 FPS"}
                  </StatusTag>
                </div>
              </li>
            );
          })}
        </ol>

        <div className="reload-payload slot-quarantine-log" aria-live="polite" style={{ flexDirection: "column", alignItems: "flex-start", gap: 4 }}>
          {quarantined ? (
            TRAP_LOG.map((line) => (
              <span key={line} className="mono tnum" style={{ color: "var(--danger)", fontSize: 11, lineHeight: "16px" }}>
                {line}
              </span>
            ))
          ) : (
            <span className="mono tnum" style={{ color: "var(--fg-3)", fontSize: 11, lineHeight: "16px" }}>
              0/3 traps recorded. Click Trigger fault in slot 03 to simulate 3 traps and isolate experimental_mod.
            </span>
          )}
        </div>

        <p className="reload-foot">
          {quarantined
            ? "World state preserved and zero desktop crash. Slots 00, 01, 02, and 04 keep ticking at 60 FPS."
            : "Interactive simulator showing Marrow's 3-trap slot quarantine threshold."}
        </p>
      </div>
    </div>
  );
}