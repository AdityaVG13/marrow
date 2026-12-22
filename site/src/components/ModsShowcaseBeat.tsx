import { useEffect, useId, useRef, useState, type KeyboardEvent } from "react";
import { MOD_PORTS_DETAIL, type ModPortDetail } from "../data/siteData";
import { Link } from "../lib/router";
import { IconArrowRight, IconCamera } from "./Icons";
import { LazyVideo } from "./LazyVideo";
import { StatusTag } from "./StatusTag";

type ModsView = "beams" | "gui";

interface ModMetric {
  label: string;
  value: string;
  sub: string;
}

interface ModSpecRow {
  label: string;
  detail: string;
}

interface ParityCaseItem {
  title: string;
  kind: "3D" | "GUI";
}

interface ModShowcaseSpec {
  id: string;
  fallbackName: string;
  fallbackUpstream: string;
  licenseLabel: string;
  stripMeta: string;
  hasCapture: boolean;
  summary: string;
  metrics: readonly [ModMetric, ModMetric, ModMetric, ModMetric];
  specs: readonly ModSpecRow[];
  formats: readonly string[];
  parityCases: readonly ParityCaseItem[];
  guideHref: string;
  guideLabel: string;
}

const VIEW_TABS: readonly { id: ModsView; label: string; caption: string }[] = [
  {
    id: "beams",
    label: "3D beams",
    caption: "Open-cage 3D Laser Nodes and depth-occluded dual-core beams",
  },
  {
    id: "gui",
    label: "Laser Node GUI",
    caption: "Six-face U/D/N/S/W/E card matrix, docked Holder, and 37 MIT sprites",
  },
];

const BEAMS_VIDEO_SRC = "/media/laserio-beams-loop.webm";
const BEAMS_POSTER_SRC = "/media/laserio-beams-loop-poster.webp";
const BEAMS_ALT =
  "Open-cage translucent 3D Laser Node blocks with animated red, gold, and cyan dual-core beams depth-occluded behind a stone-brick pillar";

const GUI_IMAGE_SRC = "/media/standalone-laserio-gui.webp";
const GUI_ALT =
  "Laser Node North screen with six-face U/D/N/S/W/E tabs, 3x3 card grid, and docked Holder drawer rendered with classic Minecraft 9-slice bevels";

const MOD_SPECS: readonly ModShowcaseSpec[] = [
  {
    id: "laserio",
    fallbackName: "LaserIO",
    fallbackUpstream: "Direwolf20-MC/LaserIO",
    licenseLabel: "MIT",
    stripMeta: "2 views · MIT",
    hasCapture: true,
    summary:
      "9-channel item, fluid, energy, and redstone routing with open-cage 3D nodes, dual-core beams, and six-face card screens.",
    metrics: [
      { label: "Channels", value: "9", sub: "Item, fluid, energy, redstone" },
      { label: "Container screens", value: "4", sub: "Node, Card, Filter, Holder" },
      { label: "Imported assets", value: "65", sub: "Textures · 37 MIT button sprites" },
      { label: "Parity cases", value: "7 queued", sub: "30 imported upstream recipes" },
    ],
    specs: [
      {
        label: "Transfer solver",
        detail: "9-channel item, fluid, energy, and redstone routing with overclocker and filter cards.",
      },
      {
        label: "3D nodes & beams",
        detail: "Open-cage Laser Node meshes with 64-arm-mask MSH2 shapes and depth-occluded dual-core beams.",
      },
      {
        label: "Six-face GUI",
        detail: "U/D/N/S/W/E 3x3 card matrix, docked Holder drawer, and 37 imported MIT button sprites.",
      },
    ],
    formats: ["MCNT", "MSH2", "MRCP v2", "MCP1"],
    parityCases: [
      { title: "Laser Node 3D close-up (angle 1)", kind: "3D" },
      { title: "Laser Node 3D close-up (angle 2)", kind: "3D" },
      { title: "Laser Connector 3D close-up", kind: "3D" },
      { title: "Advanced Laser Connector 3D close-up", kind: "3D" },
      { title: "Laser Node GUI (North face + Holder drawer)", kind: "GUI" },
      { title: "Laser Item Card GUI", kind: "GUI" },
      { title: "Laser beams depth occlusion", kind: "3D" },
    ],
    guideHref: "/docs/first-machine",
    guideLabel: "Machine guide",
  },
  {
    id: "jei",
    fallbackName: "JEI",
    fallbackUpstream: "mezz/JustEnoughItems",
    licenseLabel: "MIT",
    stripMeta: "4 readers · MIT",
    hasCapture: false,
    summary:
      "Clean-room ingredient browser backed by MCNT, MRC2, MTAG, and MLC2 binary readers with trigram search, [+] recipe transfer, and ghost-filter drag.",
    metrics: [
      { label: "Pack readers", value: "4", sub: "MCNT · MRC2 · MTAG · MLC2" },
      { label: "[+] transfer", value: "4-mode", sub: "JRT1 recipe_transfer packets" },
      { label: "Imported textures", value: "51", sub: "MIT sprites · 5 MCNT keybinds" },
      { label: "Parity cases", value: "2 queued", sub: "Overlay + lookup GUI" },
    ],
    specs: [
      {
        label: "Binary catalog reader",
        detail: "Loads signed MCNT content defs, MRC2 recipe graphs, MTAG CSR tags, and MLC2 localization.",
      },
      {
        label: "Search & lookup",
        detail: "Case-insensitive TrigramIndex over entry names, R/U lookup, 32-entry history, and 65,536-key bookmarks.",
      },
      {
        label: "Transfer & ghost drag",
        detail: "4-mode [+] recipe-transfer planner (marrow:recipe_transfer) and GhostSetC2s filter drag (marrow:ghost_set).",
      },
    ],
    formats: ["MCNT", "MRC2", "MTAG", "MLC2"],
    parityCases: [
      { title: "JEI Ingredient Overlay Grid", kind: "GUI" },
      { title: "JEI Recipe Lookup GUI", kind: "GUI" },
    ],
    guideHref: "/docs/coming-from-jei",
    guideLabel: "Coming from JEI",
  },
  {
    id: "refinedstorage",
    fallbackName: "Refined Storage 2",
    fallbackUpstream: "refinedmods/refinedstorage2",
    licenseLabel: "MIT",
    stripMeta: "20/20 screens · MIT",
    hasCapture: false,
    summary:
      "Graph-based item and fluid storage networks with 20/20 interactive screens, 28 node families, wireless/security cards, and compound cable shapes.",
    metrics: [
      { label: "Interactive screens", value: "20/20", sub: "Incl. wireless, security, config" },
      { label: "Node families", value: "28", sub: "Cables, buses, drives, grids" },
      { label: "MSH2 shapes", value: "6,054", sub: "357 MBSP-linked blocks" },
      { label: "Parity cases", value: "5 queued", sub: "3D blocks + Grid GUI" },
    ],
    specs: [
      {
        label: "Content & dyeing",
        detail: "368 blocks (22 dyed families + 16 uncolored) and 425 items registered with 357 MBSP state-linked blocks.",
      },
      {
        label: "Autocrafting & sync",
        detail: "Exact and Fuzzy graph autocrafting solver, ContainerSession screens, and ComponentInternTable (MCP1) items.",
      },
      {
        label: "Cables & covers",
        detail: "Vertex32 cable, bus, and cover meshes (solid 6-quad, hollow 20-quad) backed by 6,054 quarter-pixel MSH2 shapes.",
      },
    ],
    formats: ["MSH2", "MBSP", "MCP1", "Vertex32"],
    parityCases: [
      { title: "Refined Storage Controller 3D", kind: "3D" },
      { title: "Refined Storage Grid 3D", kind: "3D" },
      { title: "Refined Storage Grid GUI", kind: "GUI" },
      { title: "Refined Storage Disk Drive 3D", kind: "3D" },
      { title: "Refined Storage 6-way Cable Junction 3D", kind: "3D" },
    ],
    guideHref: "/docs/first-ui",
    guideLabel: "UI & screens guide",
  },
  {
    id: "enderio",
    fallbackName: "Ender IO",
    fallbackUpstream: "Team-EnderIO/EnderIO",
    licenseLabel: "CC0 / Unlicense",
    stripMeta: "26/26 screens · CC0",
    hasCapture: false,
    summary:
      "4-in-1 single-block CC0 conduit bundles, 26/26 interactive screens including modal filter and 5 obelisks, 47-tile CTM CapBanks, and 1,249 imported upstream recipes.",
    metrics: [
      { label: "Interactive screens", value: "26/26", sub: "Modal filter + 5 obelisks" },
      { label: "Upstream recipes", value: "1,249", sub: "MRCP v2 · 1,238 core + 11" },
      { label: "CTM CapBanks", value: "47-tile", sub: "12x4 connected sheet" },
      { label: "Parity cases", value: "6 queued", sub: "Conduits, machines, obelisk" },
    ],
    specs: [
      {
        label: "Conduit bundles",
        detail: "4-in-1 single-block Vertex32 conduit bundles with CC0 UV atlas sprites and Yeta Wrench mask filtering.",
      },
      {
        label: "Screens & hooks",
        detail: "12 core and 14 extended screens (ConduitFilter modal, 5 obelisks, Crafter, Painter) across 17 wired SDK v2 hooks.",
      },
      {
        label: "World & soul data",
        detail: "46 blocks, 124 items, 30 MBSP-linked blocks, 11 tinted fluid buckets, 91 eio_soul mobs, SoulVial, and DarkSteel.",
      },
    ],
    formats: ["MRCP v2", "MSH2", "MBSP", "CTM-47"],
    parityCases: [
      { title: "Ender IO Alloy Smelter 3D", kind: "3D" },
      { title: "Ender IO Alloy Smelter GUI", kind: "GUI" },
      { title: "Ender IO SAG Mill GUI", kind: "GUI" },
      { title: "Ender IO Conduit Bundle 3D", kind: "3D" },
      { title: "Ender IO XP Obelisk 3D", kind: "3D" },
      { title: "Ender IO Travel Anchor 3D", kind: "3D" },
    ],
    guideHref: "/docs/coming-from-mekanism-enderio-apis",
    guideLabel: "Tech mod APIs guide",
  },
  {
    id: "mekanism",
    fallbackName: "Mekanism",
    fallbackUpstream: "mekanism/Mekanism",
    licenseLabel: "MIT",
    stripMeta: "34 screens · MIT",
    hasCapture: false,
    summary:
      "34 interactive screens including the 5-tab Robit, 8 multiblock families, 7-metal 5x ore processing in MRCP v2, 48 chemicals, and 22 tinted fluid buckets.",
    metrics: [
      { label: "Interactive screens", value: "34", sub: "Incl. Robit 5-tab UI" },
      { label: "Multiblocks", value: "8", sub: "graph.MultiblockSolver" },
      { label: "MSH2 shapes", value: "4,794", sub: "22 tinted fluid buckets" },
      { label: "Parity cases", value: "5 queued", sub: "Machines, cube, cable" },
    ],
    specs: [
      {
        label: "Ore & chemical chain",
        detail: "7-metal 5x ore processing in MRCP v2, 48 MCHM chemicals (gas, infuse, slurry, pigment), and 5-ore worldgen.",
      },
      {
        label: "Factories & gear",
        detail: "36 factory blocks, 20 tiered transmitters, MekaSuit, MekaTool, Configurator, CardboardBox, and GaugeDropper.",
      },
      {
        label: "Import & meshes",
        detail: "3,244 imported upstream recipes, 1,317 textures, 171 MBSP-linked blocks, and Vertex32 Energy Cube and Robit meshes.",
      },
    ],
    formats: ["MRCP v2", "MCHM", "MSH2", "MBSP"],
    parityCases: [
      { title: "Mekanism Enrichment Chamber 3D", kind: "3D" },
      { title: "Mekanism Enrichment Chamber GUI", kind: "GUI" },
      { title: "Mekanism Metallurgic Infuser GUI", kind: "GUI" },
      { title: "Mekanism Energy Cube 3D", kind: "3D" },
      { title: "Mekanism Universal Cable 3D", kind: "3D" },
    ],
    guideHref: "/docs/coming-from-mekanism-enderio-apis",
    guideLabel: "Tech mod APIs guide",
  },
];

const TOTAL_PARITY_CASES = MOD_SPECS.reduce((sum, mod) => sum + mod.parityCases.length, 0);
const VANILLA_BASELINE_CASES = 4;

const DETAIL_BY_ID: Readonly<Record<string, ModPortDetail>> = Object.fromEntries(
  MOD_PORTS_DETAIL.map((mod) => [mod.id, mod])
);

const ORDERED_MODS = MOD_SPECS.map((spec) => {
  const detail = DETAIL_BY_ID[spec.id];
  return {
    spec,
    name: detail?.name ?? spec.fallbackName,
    upstream: detail?.upstream ?? spec.fallbackUpstream,
  };
});

function moveTabIndex(key: string, idx: number, len: number): number | null {
  if (key === "ArrowRight") return (idx + 1) % len;
  if (key === "ArrowLeft") return (idx - 1 + len) % len;
  if (key === "Home") return 0;
  if (key === "End") return len - 1;
  return null;
}

export function ModsShowcaseBeat() {
  const baseId = useId();
  const [view, setView] = useState<ModsView>("beams");
  const [beamsMounted, setBeamsMounted] = useState(false);
  const [selectedModId, setSelectedModId] = useState<string>("laserio");
  const viewTabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const modTabRefs = useRef<(HTMLButtonElement | null)[]>([]);

  const isLaserIo = selectedModId === "laserio";

  useEffect(() => {
    if (isLaserIo && view === "beams") {
      setBeamsMounted(true);
    }
  }, [isLaserIo, view]);

  const onViewKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, VIEW_TABS.length);
    if (next !== null) {
      e.preventDefault();
      setView(VIEW_TABS[next].id);
      viewTabRefs.current[next]?.focus();
    }
  };

  const onModKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    const next = moveTabIndex(e.key, idx, ORDERED_MODS.length);
    if (next !== null) {
      e.preventDefault();
      setSelectedModId(ORDERED_MODS[next].spec.id);
      modTabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell mods-showcase-stage">
      <div className="mods-strip" role="tablist" aria-label="Unofficial Marrow mod ports">
        {ORDERED_MODS.map(({ spec, name }, idx) => {
          const isSelected = spec.id === selectedModId;
          return (
            <button
              key={spec.id}
              ref={(el) => {
                modTabRefs.current[idx] = el;
              }}
              id={`${baseId}-mod-tab-${spec.id}`}
              type="button"
              role="tab"
              tabIndex={isSelected ? 0 : -1}
              aria-selected={isSelected}
              aria-controls={`${baseId}-mod-panel-${spec.id}`}
              data-active={isSelected}
              data-mod={spec.id}
              className={isSelected ? "mod-item is-active" : "mod-item"}
              onClick={() => setSelectedModId(spec.id)}
              onKeyDown={(e) => onModKeyDown(e, idx)}
            >
              <span className="mod-head">
                <i
                  className={`mod-status-dot ${spec.hasCapture ? "is-captured" : ""}`}
                  aria-hidden="true"
                />
                <span className="mod-name">{name}</span>
              </span>
              <span className="mod-meta mono tnum">{spec.stripMeta}</span>
            </button>
          );
        })}
      </div>

      {ORDERED_MODS.map(({ spec, name, upstream }) => {
        const isSelected = spec.id === selectedModId;
        return (
          <div
            key={spec.id}
            id={`${baseId}-mod-panel-${spec.id}`}
            role="tabpanel"
            aria-labelledby={`${baseId}-mod-tab-${spec.id}`}
            hidden={!isSelected}
            className="mod-panel"
          >
            {isSelected && spec.id === "laserio" ? (
              <>
                <div className="stage-bar">
                  <div className="tabs" role="tablist" aria-label="LaserIO showcase view">
                    {VIEW_TABS.map((tab, idx) => {
                      const isActive = view === tab.id;
                      return (
                        <button
                          key={tab.id}
                          ref={(el) => {
                            viewTabRefs.current[idx] = el;
                          }}
                          id={`${baseId}-view-tab-${tab.id}`}
                          type="button"
                          role="tab"
                          className="tab"
                          tabIndex={isActive ? 0 : -1}
                          aria-selected={isActive}
                          aria-controls={`${baseId}-view-panel-${tab.id}`}
                          data-active={isActive}
                          onClick={() => setView(tab.id)}
                          onKeyDown={(e) => onViewKeyDown(e, idx)}
                        >
                          {tab.label}
                        </button>
                      );
                    })}
                  </div>

                  <div className="stage-bar-cap">
                    {VIEW_TABS.map((tab) => {
                      const isActive = view === tab.id;
                      return (
                        <span
                          key={tab.id}
                          className={isActive ? "" : "is-hidden"}
                          aria-hidden={!isActive || undefined}
                        >
                          {tab.caption}
                        </span>
                      );
                    })}
                  </div>
                </div>

                <div className="stage-frame">
                  <div className="media-stack">
                    <div
                      id={`${baseId}-view-panel-beams`}
                      role="tabpanel"
                      aria-labelledby={`${baseId}-view-tab-beams`}
                      className={`media-layer ${view === "beams" ? "" : "is-hidden"}`}
                      aria-hidden={view !== "beams" || undefined}
                    >
                      {beamsMounted ? (
                        <LazyVideo
                          className="stage-media"
                          src={BEAMS_VIDEO_SRC}
                          poster={BEAMS_POSTER_SRC}
                          width={1280}
                          height={720}
                          active={view === "beams"}
                          ariaLabel={BEAMS_ALT}
                        />
                      ) : (
                        <img
                          className="stage-media"
                          src={BEAMS_POSTER_SRC}
                          alt={BEAMS_ALT}
                          width={1280}
                          height={720}
                          loading="lazy"
                          decoding="async"
                        />
                      )}
                    </div>
                    <div
                      id={`${baseId}-view-panel-gui`}
                      role="tabpanel"
                      aria-labelledby={`${baseId}-view-tab-gui`}
                      className={`media-layer ${view === "gui" ? "" : "is-hidden"}`}
                      aria-hidden={view !== "gui" || undefined}
                    >
                      <img
                        className="stage-media"
                        src={GUI_IMAGE_SRC}
                        alt={GUI_ALT}
                        width={1280}
                        height={720}
                        loading="lazy"
                        decoding="async"
                      />
                    </div>
                  </div>
                </div>

                <div className="mod-detail-band">
                  <div className="mod-detail-head">
                    <div className="mod-card-title-row">
                      <strong className="mod-card-name">{name}</strong>
                      <StatusTag tone="neutral">Unofficial Marrow port</StatusTag>
                      <StatusTag tone="info">Preview captures</StatusTag>
                      <span className="mono mod-upstream">{upstream}</span>
                    </div>
                    <span className="mono tnum mod-license">
                      {spec.licenseLabel} · {spec.parityCases.length} parity cases queued
                    </span>
                  </div>

                  <p className="mod-summary">{spec.summary}</p>

                  <ul className="ui-pillars mod-subsystems" aria-label={`${name} key primitives`}>
                    {spec.specs.map((item) => (
                      <li key={item.label} className="ui-pillar">
                        <strong className="ui-pillar-title">{item.label}</strong>
                        <p className="ui-pillar-body">{item.detail}</p>
                      </li>
                    ))}
                  </ul>

                  <div className="mod-detail-foot">
                    <span className="mono mod-card-path">mods/{spec.id}</span>
                    <nav className="mod-links" aria-label={`${name} links`}>
                      <Link href={spec.guideHref} className="text-link">
                        <span>{spec.guideLabel}</span>
                        <IconArrowRight size={13} />
                      </Link>
                      <Link href={`/api?pkg=${spec.id}`} className="text-link">
                        <span>API: {spec.id}</span>
                        <IconArrowRight size={13} />
                      </Link>
                    </nav>
                  </div>
                </div>
              </>
            ) : isSelected ? (
              <div className="stage-frame is-mod-card mod-card" data-mod={spec.id}>
                <div className="mod-card-head">
                  <div className="mod-card-title-row">
                    <strong className="mod-card-name">{name}</strong>
                    <StatusTag tone="neutral">Unofficial Marrow port</StatusTag>
                    <span className="mono mod-upstream">{upstream}</span>
                  </div>
                  <div className="mod-card-tags">
                    <StatusTag tone="neutral">{spec.licenseLabel}</StatusTag>
                    <StatusTag tone="modeled">
                      <IconCamera size={11} aria-hidden="true" />
                      <span>In-game parity capture queued</span>
                    </StatusTag>
                  </div>
                </div>

                <dl className="mod-card-metrics" aria-label={`${name} verified counts`}>
                  {spec.metrics.map((metric) => (
                    <div key={metric.label} className="mod-card-metric">
                      <dt className="mod-card-metric-label">{metric.label}</dt>
                      <dd className="mod-card-metric-val tnum">{metric.value}</dd>
                      <dd className="mod-card-metric-sub">{metric.sub}</dd>
                    </div>
                  ))}
                </dl>

                <div className="mod-card-body">
                  <div className="mod-card-col">
                    <p className="mod-card-summary">{spec.summary}</p>

                    <ul className="mod-card-specs" aria-label={`${name} wired subsystems`}>
                      {spec.specs.map((row) => (
                        <li key={row.label} className="mod-card-spec">
                          <strong className="mod-card-spec-label">{row.label}</strong>
                          <span className="mod-card-spec-detail">{row.detail}</span>
                        </li>
                      ))}
                    </ul>

                    <div className="mod-card-chips" aria-label="Binary sections and formats">
                      {spec.formats.map((fmt) => (
                        <code key={fmt} className="inline-code">
                          {fmt}
                        </code>
                      ))}
                    </div>
                  </div>

                  <div className="mod-card-col mod-card-parity">
                    <div className="mod-card-parity-head">
                      <span className="mod-card-parity-title">In-game parity capture queued</span>
                      <span className="mono tnum mod-card-parity-count">
                        {spec.parityCases.length} cases
                      </span>
                    </div>
                    <p className="mod-card-parity-note">
                      No live screenshot captured yet. Cases run against unmodified vanilla from{" "}
                      <code className="inline-code">parity_cases.json</code>.
                    </p>
                    <ol className="mod-card-cases">
                      {spec.parityCases.map((item) => (
                        <li key={item.title} className="mod-card-case">
                          <span className="mod-card-case-title">{item.title}</span>
                          <span className="mono mod-card-case-kind">{item.kind}</span>
                        </li>
                      ))}
                    </ol>
                    <code className="mod-card-cmd mono">marrow parity --mod {spec.id}</code>
                  </div>
                </div>

                <div className="mod-card-foot">
                  <span className="mono mod-card-path">
                    mods/{spec.id} · {spec.licenseLabel}
                  </span>
                  <nav className="mod-links" aria-label={`${name} links`}>
                    <Link href={spec.guideHref} className="text-link">
                      <span>{spec.guideLabel}</span>
                      <IconArrowRight size={13} />
                    </Link>
                    <Link href={`/api?pkg=${spec.id}`} className="text-link">
                      <span>API: {spec.id}</span>
                      <IconArrowRight size={13} />
                    </Link>
                  </nav>
                </div>
              </div>
            ) : null}
          </div>
        );
      })}

      <p className="mods-note">
        <span className="tnum">{ORDERED_MODS.length}</span> unofficial Marrow ports,{" "}
        <span className="tnum">{TOTAL_PARITY_CASES}</span> mod parity cases queued (
        <span className="tnum">{TOTAL_PARITY_CASES + VANILLA_BASELINE_CASES}</span> total with{" "}
        <span className="tnum">{VANILLA_BASELINE_CASES}</span> vanilla baselines). Upstream
        licenses and notices preserved.
      </p>
    </div>
  );
}
