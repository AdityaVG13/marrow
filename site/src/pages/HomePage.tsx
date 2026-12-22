import { AgentTreeBeat } from "../components/AgentTreeBeat";
import { ComingFromCodeBeat } from "../components/ComingFromCodeBeat";
import { Ember3dBeat } from "../components/Ember3dBeat";
import { ErasBeat } from "../components/ErasBeat";
import { GameplaySwipesBeat } from "../components/GameplaySwipesBeat";
import { GlslCompilerBeat } from "../components/GlslCompilerBeat";
import { HeroComparator } from "../components/HeroComparator";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { ModsShowcaseBeat } from "../components/ModsShowcaseBeat";
import { NativeUiBeat } from "../components/NativeUiBeat";
import { ShaderWipeBeat } from "../components/ShaderWipeBeat";
import { formatMiB, formatMs, LOADER_SIZES, PIPELINE_METRICS } from "../data/benchmarks";
import { DOC_PAGES } from "../data/docsData";
import { COMING_FROM_LINKS } from "../data/siteData";
import { RECEIPT_SUMMARY } from "../generated/receipts";
import { Link } from "../lib/router";
import "../styles/home-clean.css";

const COMING_FROM_COUNT = DOC_PAGES.filter(
  (d) => d.group === "Coming from" && d.slug !== "coming-from"
).length;

const CORE_PILLARS = [
  {
    title: "One verified archive",
    body: "Pack an entire modpack into one BLAKE3-verified .clot file instead of hundreds of nested JARs.",
    href: "/playground/",
    linkLabel: "Inspect .clot layout",
  },
  {
    title: "Lossless item data",
    body: "Enchantments, damage, names, and energy survive across 1.7.10 NBT and 26.1.2 components.",
    href: "/docs/data-components-and-nbt/",
    linkLabel: "Read how it works",
  },
  {
    title: "Isolated crashes",
    body: "Every mod declares its capabilities at compile time across 118 SDK v2 opcodes. A failing mod is quarantined to its own slot.",
    href: "/docs/architecture/",
    linkLabel: "Architecture docs",
  },
  {
    title: "Fast tests and reload",
    body: "Test pure mod logic before launching Minecraft, then reload compiled changes in place.",
    href: "/docs/hot-reload/",
    linkLabel: "Testing and reload",
  },
] as const;

export function HomePage() {
  return (
    <div className="home-root">
      <section className="hero">
        <div className="wrap">
          <div className="hero-copy">
            <div className="hero-lead">
              <h1 className="hero-title">One mod loader. Built in Blood.</h1>
              <p className="hero-sub">
                Standalone on unmodified vanilla Minecraft. No Forge, Fabric, or Mixin.
              </p>
            </div>
            <div className="hero-actions">
              <Link href="/docs/first-mod/" className="btn btn-primary">
                Your first mod
              </Link>
              <a href="#install" className="btn">
                Install
              </a>
            </div>
          </div>

          <HeroComparator />

          <div className="cf-band" aria-label="Migration guides">
            <div className="cf-strip">
              <span className="cf-label">Coming from</span>
              <nav className="cf-links" aria-label="Popular migration guides">
                {COMING_FROM_LINKS.map((item) => (
                  <Link key={item.slug} href={`/docs/${item.slug}/`} className="cf-chip">
                    {item.label}
                  </Link>
                ))}
                <Link href="/docs/coming-from/" className="cf-all">
                  <span>All {COMING_FROM_COUNT}</span>
                  <IconArrowRight size={12} />
                </Link>
              </nav>
            </div>
          </div>
        </div>
      </section>

      <section className="sec" id="agents">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Built for AI agents and CI.</h2>
            <p className="sec-sub">
              Inspect the live UI tree, click controls, step frames, and diff screenshots from one
              CLI or MCP server.
            </p>
          </div>
          <AgentTreeBeat />
        </div>
      </section>

      <section className="sec" id="ember-3d">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Custom 3D blocks, armor, and portals.</h2>
            <p className="sec-sub">
              Animated constructs, wearable armor, translucent portals, and fluid tanks rendered
              straight inside the vanilla world.
            </p>
          </div>
          <Ember3dBeat />
        </div>
      </section>

      <section className="sec" id="native-ui">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Looks like Minecraft.</h2>
            <p className="sec-sub">
              Crisp pixel-grid panels rendered with Minecraft&apos;s own font assets and built-in
              light and dark themes.
            </p>
          </div>
          <NativeUiBeat />
        </div>
      </section>

      <section className="sec" id="shaders">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Instant shader presets.</h2>
            <p className="sec-sub">
              Built-in LDR grading presets render live with no reload pause. External shaderpack
              v9 runs passed 4/4 on vanilla 1.21.1 with 0 GL errors; v10 live verification
              for the remaining visual defects is running now.
            </p>
          </div>
          <ShaderWipeBeat />
          <GlslCompilerBeat />
        </div>
      </section>

      <section className="sec" id="gameplay">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Built-in gameplay systems.</h2>
            <p className="sec-sub">
              Drag any divider to compare live captures on standalone vanilla 26.1.2.
            </p>
          </div>
          <GameplaySwipesBeat />
        </div>
      </section>

      <section className="sec" id="eras">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">1.7.10 to 26.1.2. One codebase.</h2>
            <p className="sec-sub">
              One multi-release host JAR and 2,920 MVMAP entries. All 3 vanilla versions enter a real world live with all 17 mods and 0 traps.
            </p>
          </div>
          <ErasBeat />
        </div>
      </section>

      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Classic mods, rebuilt in Blood.</h2>
            <p className="sec-sub">
              Five unofficial ports with 100% registered block and item catalog parity; live end-to-end verification is finishing.
            </p>
          </div>
          <ModsShowcaseBeat />
        </div>
      </section>

      <section className="sec" id="compare-code">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Less code. No Mixins.</h2>
            <p className="sec-sub">
              Compare common NeoForge, Fabric, Forge 1.7.10, and Mixin patterns side by side with
              Blood.
            </p>
          </div>
          <ComingFromCodeBeat />
        </div>
      </section>

      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Built to stay simple.</h2>
          </div>

          <div className="home-pillars">
            {CORE_PILLARS.map((item) => (
              <article key={item.title} className="home-pillar">
                <h3 className="home-pillar-title">{item.title}</h3>
                <p className="home-pillar-body">{item.body}</p>
                <Link href={item.href} className="text-link home-pillar-link">
                  <span>{item.linkLabel}</span>
                  <IconArrowRight size={12} />
                </Link>
              </article>
            ))}
          </div>

          <dl className="home-stats" aria-label="Measured offline benchmarks">
            <div className="home-stat">
              <dd className="home-stat-val">35.56 µs</dd>
              <dt className="home-stat-label">10,000-machine transfer tick, 0 B allocated</dt>
            </div>
            <div className="home-stat">
              <dd className="home-stat-val">{formatMs(PIPELINE_METRICS.fuseColdMs)}</dd>
              <dt className="home-stat-label">200-mod offline archive pack</dt>
            </div>
            <div className="home-stat">
              <dd className="home-stat-val">
                {formatMiB(RECEIPT_SUMMARY.marrowArtifacts?.marrowDllBytes ?? null)}
              </dd>
              <dt className="home-stat-label">
                Win x64 DLL ({formatMiB(LOADER_SIZES[0]?.bytes ?? null)} core with JARs;{" "}
                {formatMiB(RECEIPT_SUMMARY.marrowArtifacts?.libmarrowDylibBytes ?? null)} macOS)
              </dt>
            </div>
          </dl>

          <div className="home-stats-note">
            <span>
              Offline measurements on Windows 11 and macOS ARM64 (fused pack.clot size pending).
              Full 3-trial idle bench-ab runs are in progress across three machines.
            </span>
            <Link href="/docs/vessel-and-aot-patching/" className="text-link">
              <span>Performance docs</span>
              <IconArrowRight size={12} />
            </Link>
          </div>
        </div>
      </section>

      <section className="sec sec-end" id="install">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Get started.</h2>
            <p className="sec-sub">Install Marrow and attach it to unmodified vanilla Minecraft.</p>
          </div>
          <InstallMatrix />
        </div>
      </section>
    </div>
  );
}