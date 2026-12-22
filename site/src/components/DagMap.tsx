import { useMemo, useState } from "react";
import { DAG_NODES, type DagNode } from "../data/siteData";
import { StatusTag } from "./Primitives";

const TIER_LABELS = ["Tier 0", "Tier 1", "Tier 2", "Tier 3", "Tier 4"];

function getTransitiveDeps(id: string, byId: Map<string, DagNode>): Set<string> {
  const seen = new Set<string>();
  const stack = [...(byId.get(id)?.deps ?? [])];
  while (stack.length > 0) {
    const cur = stack.pop()!;
    if (seen.has(cur)) continue;
    seen.add(cur);
    const node = byId.get(cur);
    if (node) stack.push(...node.deps);
  }
  return seen;
}

export function DagMap() {
  const [hovered, setHovered] = useState<string | null>(null);
  const byId = useMemo(() => new Map(DAG_NODES.map((n) => [n.id, n])), []);
  const deps = useMemo(() => (hovered ? getTransitiveDeps(hovered, byId) : null), [hovered, byId]);
  const activeNode = hovered ? byId.get(hovered) ?? null : null;

  return (
    <div className="bench" onMouseLeave={() => setHovered(null)}>
      <div className="dag-grid">
        {[0, 1, 2, 3, 4].map((tier) => {
          const nodes = DAG_NODES.filter((n) => n.tier === tier);
          return (
            <div key={tier} className="dag-tier">
              <span className="dag-tier-lbl">{TIER_LABELS[tier]}</span>
              <div className="dag-nodes">
                {nodes.map((node) => {
                  let state: "self" | "dep" | "dim" | undefined;
                  if (hovered) {
                    if (node.id === hovered) state = "self";
                    else if (deps?.has(node.id)) state = "dep";
                    else state = "dim";
                  }
                  return (
                    <button
                      key={node.id}
                      type="button"
                      className="dag-node"
                      data-state={state}
                      onMouseEnter={() => setHovered(node.id)}
                      onFocus={() => setHovered(node.id)}
                    >
                      <span>{node.id}</span>
                      {node.tier === 0 && <StatusTag>pure</StatusTag>}
                    </button>
                  );
                })}
              </div>
            </div>
          );
        })}
      </div>

      <div className="dag-info">
        {activeNode ? (
          <>
            <span>
              <strong className="mono" style={{ color: "var(--fg)", fontWeight: 500 }}>
                {activeNode.path}
              </strong>
              {" — "}
              {activeNode.role}
            </span>
            <span style={{ display: "inline-flex", gap: 6, alignItems: "center" }}>
              <StatusTag>caps: {activeNode.caps}</StatusTag>
              <StatusTag tone="ink">
                {deps?.size ?? 0} transitive dep{deps?.size === 1 ? "" : "s"}
              </StatusTag>
            </span>
          </>
        ) : (
          <>
            <span>Hover or focus any package to highlight its transitive dependencies.</span>
            <span className="mono" style={{ fontSize: 11, color: "var(--fg-3)" }}>
              Tier(dep) &lt; Tier(pkg) · checked by marrow check
            </span>
          </>
        )}
      </div>
    </div>
  );
}