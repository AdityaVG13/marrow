import { useId, useMemo, useState, type KeyboardEvent } from "react";
import { SITE_COUNTS, TIER_DAG_LAYERS } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight } from "./Icons";
import { StatusTag } from "./StatusTag";

const DAG_EDGE_COUNT = 295;
const TIER_COUNT_SUMMARY = TIER_DAG_LAYERS.map((layer) => layer.packages.length).join(" · ");

export function ArchitectureTierBeat() {
  const baseId = useId();
  const [activeTier, setActiveTier] = useState<number>(3);

  const totalPackages = useMemo(
    () => TIER_DAG_LAYERS.reduce((sum, layer) => sum + layer.packages.length, 0),
    []
  );
  const maxPackages = useMemo(
    () => Math.max(1, ...TIER_DAG_LAYERS.map((layer) => layer.packages.length)),
    []
  );

  const selected = TIER_DAG_LAYERS.find((layer) => layer.tier === activeTier) ?? TIER_DAG_LAYERS[0];

  const upstreamPackages = useMemo(() => {
    if (!selected) return 0;
    return TIER_DAG_LAYERS.filter((layer) => layer.tier < selected.tier).reduce(
      (sum, layer) => sum + layer.packages.length,
      0
    );
  }, [selected]);

  if (!selected) return null;

  const onTierKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const total = TIER_DAG_LAYERS.length;
    let nextIdx = -1;
    if (e.key === "ArrowDown" || e.key === "ArrowRight") nextIdx = (idx + 1) % total;
    else if (e.key === "ArrowUp" || e.key === "ArrowLeft") nextIdx = (idx - 1 + total) % total;
    else if (e.key === "Home") nextIdx = 0;
    else if (e.key === "End") nextIdx = total - 1;
    if (nextIdx >= 0) {
      e.preventDefault();
      const target = TIER_DAG_LAYERS[nextIdx];
      if (target) {
        setActiveTier(target.tier);
        document.getElementById(`${baseId}-tier-${target.tier}`)?.focus();
      }
    }
  };

  return (
    <div className="stage-shell tier-dag">
      <div className="stage-bar tier-dag-bar" style={{ flexWrap: "wrap" }}>
        <div className="tier-dag-stats" style={{ display: "inline-flex", alignItems: "center", gap: 8, flexWrap: "wrap" }}>
          <StatusTag tone="ok">{totalPackages} packages</StatusTag>
          <StatusTag tone="neutral">{DAG_EDGE_COUNT} edges</StatusTag>
          <StatusTag tone="ok">0 upward deps</StatusTag>
          <span className="bench-parity-meta mono">Tier(dep) &lt; Tier(pkg)</span>
        </div>

        <Link href="/api" className="text-link">
          <span>Browse API reference</span>
          <IconArrowRight size={13} />
        </Link>
      </div>

      <div className="tier-dag-layout reload-split">
        <div className="reload-pipe tier-dag-spine">
          <div className="code-bar">
            <span className="code-lang">T0 prim -&gt; T7 runtime</span>
            <span className="reload-pipe-tag tnum">8 strict tiers</span>
          </div>

          <div
            className="tier-dag-list"
            role="tablist"
            aria-label="Workspace DAG tiers 0 through 7"
            aria-orientation="vertical"
            style={{ display: "flex", flexDirection: "column", flex: "1 1 auto" }}
          >
            {TIER_DAG_LAYERS.map((layer, idx) => {
              const isActive = layer.tier === selected.tier;
              const relation = isActive ? "active" : layer.tier < selected.tier ? "allowed" : "above";
              const widthPct = Math.max(4, (layer.packages.length / maxPackages) * 100);

              return (
                <button
                  key={layer.tier}
                  id={`${baseId}-tier-${layer.tier}`}
                  type="button"
                  role="tab"
                  aria-selected={isActive}
                  aria-controls={`${baseId}-detail`}
                  tabIndex={isActive ? 0 : -1}
                  className={`tier-dag-row is-${relation}`}
                  data-active={isActive}
                  data-relation={relation}
                  onClick={() => setActiveTier(layer.tier)}
                  onKeyDown={(e) => onTierKeyDown(e, idx)}
                  style={{
                    display: "grid",
                    gridTemplateColumns: "28px minmax(0, 1.35fr) minmax(28px, 0.75fr) auto auto",
                    alignItems: "center",
                    gap: 8,
                    width: "100%",
                    padding: "10px 14px",
                    borderBottom: idx < TIER_DAG_LAYERS.length - 1 ? "1px solid var(--line-weak)" : 0,
                    textAlign: "left",
                    cursor: "pointer",
                    background: isActive ? "var(--surface-1)" : "transparent",
                    boxShadow: isActive ? "inset 2px 0 0 var(--ink)" : "none",
                  }}
                >
                  <span
                    className="mono tnum"
                    style={{
                      fontSize: 12,
                      fontWeight: 500,
                      color: isActive ? "var(--ink-text)" : relation === "allowed" ? "var(--ok)" : "var(--fg-3)",
                    }}
                  >
                    T{layer.tier}
                  </span>
                  <span
                    style={{
                      fontSize: 12.5,
                      fontWeight: isActive ? 500 : 440,
                      color: isActive ? "var(--fg)" : "var(--fg-2)",
                      whiteSpace: "nowrap",
                      overflow: "hidden",
                      textOverflow: "ellipsis",
                    }}
                  >
                    {layer.name}
                  </span>
                  <span className="bench-rail" aria-hidden="true">
                    <span
                      className={`bench-fill ${isActive ? "is-accent" : "is-base"}`}
                      style={{
                        display: "block",
                        width: `${widthPct.toFixed(1)}%`,
                        background:
                          isActive
                            ? "var(--ink)"
                            : relation === "allowed"
                              ? "rgba(107, 213, 134, 0.48)"
                              : "rgba(242, 242, 239, 0.2)",
                      }}
                    />
                  </span>
                  <span className="mono tnum" style={{ fontSize: 11.5, textAlign: "right", color: isActive ? "var(--fg)" : "var(--fg-3)" }}>
                    {layer.packages.length} {layer.packages.length === 1 ? "pkg" : "pkgs"}
                  </span>
                  <span
                    className="mono"
                    style={{
                      fontSize: 10.5,
                      textAlign: "right",
                      color: isActive ? "var(--ink-text)" : relation === "allowed" ? "var(--ok)" : "var(--fg-4)",
                    }}
                  >
                    {isActive ? "Active" : relation === "allowed" ? "Dep OK" : "Above"}
                  </span>
                </button>
              );
            })}
          </div>
        </div>

        <article
          id={`${baseId}-detail`}
          className="bench-card tier-dag-detail"
          role="tabpanel"
          aria-labelledby={`${baseId}-tier-${selected.tier}`}
        >
          <div className="bench-card-top bench-card-top-tight">
            <span className="bench-kicker mono tnum">Tier {selected.tier} of 7</span>
            <StatusTag tone="info">
              {selected.packages.length} {selected.packages.length === 1 ? "package" : "packages"}
            </StatusTag>
          </div>

          <h3 className="bench-subhead" style={{ marginTop: 12, fontSize: 18, lineHeight: "24px" }}>
            T{selected.tier} · {selected.name}
          </h3>
          <p className="bench-card-desc" style={{ marginTop: 6, marginBottom: 16 }}>
            {selected.tier === 5
              ? selected.role.replace("(25 commands)", `(${SITE_COUNTS.cliCommands} commands)`)
              : selected.role}
          </p>

          <dl className="bench-kv" style={{ margin: "0 0 18px" }}>
            <div className="bench-kv-row">
              <dt>Dependency rule</dt>
              <dd className="mono">Tier(dep) &lt; Tier(pkg)</dd>
            </div>
            <div className="bench-kv-row">
              <dt>Capability ceiling</dt>
              <dd className="bench-mini-meta" style={{ fontWeight: 450, color: "var(--fg-2)" }}>
                {selected.ceiling}
              </dd>
            </div>
            <div className="bench-kv-row">
              <dt>Allowed imports</dt>
              <dd className="mono tnum">
                {selected.tier === 0
                  ? "None (leaf tier)"
                  : `T0..T${selected.tier - 1} (${upstreamPackages} pkgs)`}
              </dd>
            </div>
          </dl>

          <div className="tier-dag-pkgs-wrap" style={{ marginBottom: 18 }}>
            <span className="bench-mini-meta" style={{ display: "block", marginBottom: 8 }}>
              Packages in Tier {selected.tier}
            </span>
            <ul
              className="tier-dag-pkgs"
              style={{ display: "flex", flexWrap: "wrap", gap: 6, listStyle: "none", margin: 0, padding: 0 }}
            >
              {selected.packages.map((pkg) => (
                <li key={pkg}>
                  <Link href={`/api?pkg=${encodeURIComponent(pkg)}`} className="cf-chip mono">
                    {pkg}
                  </Link>
                </li>
              ))}
            </ul>
          </div>

          <div className="stack-foot" style={{ marginTop: "auto", paddingTop: 12, borderTop: "1px solid var(--line-weak)" }}>
            <span className="bench-card-foot tnum">
              {TIER_COUNT_SUMMARY} = {totalPackages} pkgs
            </span>
            <Link href={`/api?tier=${selected.tier}`} className="text-link">
              <span>Inspect Tier {selected.tier} in /api</span>
              <IconArrowRight size={13} />
            </Link>
          </div>
        </article>
      </div>
    </div>
  );
}