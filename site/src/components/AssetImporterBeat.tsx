import { useMemo } from "react";
import { PIPELINE_METRICS } from "../data/benchmarks";
import { SITE_COUNTS } from "../data/siteData";
import { highlightCode } from "../lib/highlight";
import { CopyButton } from "./Primitives";
import { StatusTag } from "./StatusTag";

const LASERIO_IMPORT_BCFG = `# Declarative upstream asset import policy for LaserIO (unofficial Marrow port).
mod_id = laserio
display_name = LaserIO
license = MIT
upstream_repo = Direwolf20-MC/LaserIO
upstream_sha = 4d278a6351a434d343fbf70d942baeeaf2607536
upstream_mc = 1.21.1
authors = Copyright (c) 2022 Direwolf20-MC
allowed_asset_ns = laserio
allowed_data_ns = laserio, minecraft
# denied_prefixes trims books, particles, advancements, and unused GUI sheets
denied_exts = .old
include_c_tags = false
normalize_recipes_26 = true
synthesize_26_items = true

[mc_sha_overrides]
26.1.2 = 3ec81b9e2ee88ba779144fa45ea249b7d54aeb70`;

const ALLOWED_LICENSES = ["MIT", "BSD", "Apache-2.0", "CC0", "Unlicense"] as const;
const REJECTED_LICENSES = ["GPL", "LGPL", "ARR"] as const;

const IMPORT_ARCHIVES = [
  { name: "Mekanism", included: "11,452" },
  { name: "Ender IO", included: "6,700" },
  { name: "Refined Storage", included: "3,039" },
  { name: "LaserIO", included: "141" },
  { name: "JEI", included: "103" },
] as const;

export function AssetImporterBeat() {
  const bcfgHtml = useMemo(() => highlightCode(LASERIO_IMPORT_BCFG, "toml"), []);

  return (
    <div className="asset-import reload-split">
      <div className="code-wrap reload-code asset-import-code">
        <div className="code-bar">
          <span className="code-lang">mods/laserio/import.bcfg</span>
          <CopyButton text={LASERIO_IMPORT_BCFG} ariaLabel="Copy mods/laserio/import.bcfg" />
        </div>

        <pre className="code-pre" style={{ flex: "1 1 auto" }}>
          <code dangerouslySetInnerHTML={{ __html: bcfgHtml }} />
        </pre>

        <div
          className="reload-foot asset-import-firewall"
          role="region"
          aria-label="SPDX license firewall"
          style={{ display: "flex", flexDirection: "column", gap: 8 }}
        >
          <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
            <span className="bench-mini-meta" style={{ minWidth: 56 }}>Allowed</span>
            {ALLOWED_LICENSES.map((spdx) => (
              <StatusTag key={spdx} tone="ok">{spdx}</StatusTag>
            ))}
          </div>
          <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
            <span className="bench-mini-meta" style={{ minWidth: 56 }}>Rejected</span>
            {REJECTED_LICENSES.map((spdx) => (
              <StatusTag key={spdx} tone="danger">{spdx}</StatusTag>
            ))}
          </div>
        </div>
      </div>

      <article className="bench-card asset-import-receipt" aria-label="Verified asset importer receipt">
        <div className="bench-card-top bench-card-top-tight">
          <span className="bench-kicker">Verified import receipt</span>
          <StatusTag tone="ok">{PIPELINE_METRICS.assetImportFailedPngs} failed PNGs</StatusTag>
        </div>

        <div className="bench-stat tnum">
          <span>{PIPELINE_METRICS.assetImportEntries.toLocaleString("en-US")}</span>
          <span className="bench-stat-unit">
            entries in {PIPELINE_METRICS.assetImportMs.toFixed(2)} ms
          </span>
        </div>

        <p className="bench-card-desc">
          Reads pinned upstream ZIP archives without extracting to disk, compiles tags, recipes, models, and
          locales into <code className="inline-code">.clot</code> sections 10..13, and emits{" "}
          <code className="inline-code">THIRD_PARTY_LICENSES.md</code> attributions.
        </p>

        <dl className="bench-kv">
          <div className="bench-kv-row">
            <dt>
              <span>Archives verified</span>
              <span className="bench-mini-meta">21,435 included · 10,428 excluded</span>
            </dt>
            <dd className="tnum">{PIPELINE_METRICS.assetImportArchives} ZIPs</dd>
          </div>
          <div className="bench-kv-row">
            <dt>
              <span>PNG textures validated</span>
              <span className="bench-mini-meta">atlas + standalone sprites</span>
            </dt>
            <dd className="tnum">2,788 · 0 failed PNGs</dd>
          </div>
          <div className="bench-kv-row">
            <dt>
              <span>Synthesized 26.1 items</span>
              <span className="bench-mini-meta">items/*.json generated</span>
            </dt>
            <dd className="tnum">1,145</dd>
          </div>
          <div className="bench-kv-row">
            <dt>
              <span>Conventional #c: tags</span>
              <span className="bench-mini-meta">compiled into MTAG CSR</span>
            </dt>
            <dd className="tnum">{SITE_COUNTS.conventionalTags}</dd>
          </div>
          <div className="bench-kv-row">
            <dt>
              <span>Packed output</span>
              <span className="bench-mini-meta">53.47 MiB raw ZIPs -&gt; .clot</span>
            </dt>
            <dd className="tnum">26.95 MiB (0.50x)</dd>
          </div>
        </dl>

        <div className="asset-import-mods" style={{ display: "flex", flexWrap: "wrap", gap: 6, marginBottom: 14 }}>
          {IMPORT_ARCHIVES.map((mod) => (
            <span key={mod.name} className="cf-chip tnum" style={{ gap: 6 }}>
              <span>{mod.name}</span>
              <span className="mono" style={{ color: "var(--fg-3)", fontSize: 11 }}>{mod.included}</span>
            </span>
          ))}
        </div>

        <p className="bench-card-foot">
          asset_import.json · Win 11 x64 · All SHA-256 digests and 16 .clot sections verified
        </p>
      </article>
    </div>
  );
}