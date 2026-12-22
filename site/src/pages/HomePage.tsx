import { AgentTreeBeat } from "../components/AgentTreeBeat";
import { ArchitectureTierBeat } from "../components/ArchitectureTierBeat";
import { AssetImporterBeat } from "../components/AssetImporterBeat";
import { BenchPanel } from "../components/BenchPanel";
import { ClotAnatomyBeat } from "../components/ClotAnatomyBeat";
import { ComingFromCodeBeat } from "../components/ComingFromCodeBeat";
import { CrossVersionNbtBeat } from "../components/CrossVersionNbtBeat";
import { Ember3dBeat } from "../components/Ember3dBeat";
import { ErasBeat } from "../components/ErasBeat";
import { GameplaySwipesBeat } from "../components/GameplaySwipesBeat";
import { GlslCompilerBeat } from "../components/GlslCompilerBeat";
import { HeroComparator } from "../components/HeroComparator";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { LiveReloadBeat } from "../components/LiveReloadBeat";
import { ModsShowcaseBeat } from "../components/ModsShowcaseBeat";
import { NativeUiBeat } from "../components/NativeUiBeat";
import { SafetyQuarantineBeat } from "../components/SafetyQuarantineBeat";
import { ShaderWipeBeat } from "../components/ShaderWipeBeat";
import { StatusTag } from "../components/StatusTag";
import { DOC_PAGES } from "../data/docsData";
import { COMING_FROM_LINKS, SITE_COUNTS } from "../data/siteData";
import { Link } from "../lib/router";

const GUIDE_COUNT = DOC_PAGES.filter((d) => d.slug !== "coming-from").length;
const COMING_FROM_COUNT = DOC_PAGES.filter(
  (d) => d.group === "Coming from" && d.slug !== "coming-from"
).length;

export function HomePage() {
  return (
    <>
      <section className="hero">
        <div className="wrap">
          <div className="hero-copy">
            <div className="hero-lead">
              <h1 className="hero-title">One mod loader. Built in Blood.</h1>
              <p className="hero-sub">
                Standalone on unmodified vanilla Minecraft with no Forge, Fabric, or Mixin.
                Write once with explicit capabilities and pack into one BLAKE3-verified{" "}
                <code className="inline-code">.clot</code>.
              </p>
            </div>
            <div className="hero-actions">
              <Link href="/docs/first-mod" className="btn btn-primary">
                Your first mod
              </Link>
              <a href="#install" className="btn">
                Install
              </a>
            </div>
          </div>

          <HeroComparator />
        </div>
      </section>

      <section className="cf-band" aria-label="Migration guides">
        <div className="wrap">
          <div className="cf-strip">
            <span className="cf-label">Coming from Forge, Fabric, or NeoForge?</span>
            <nav className="cf-links" aria-label="Popular migration guides">
              {COMING_FROM_LINKS.map((item) => (
                <Link key={item.slug} href={`/docs/${item.slug}`} className="cf-chip">
                  {item.label}
                </Link>
              ))}
              <Link href="/docs/coming-from" className="cf-all">
                <span>All {COMING_FROM_COUNT} guides</span>
                <IconArrowRight size={12} />
              </Link>
            </nav>
            <span className="cf-meta mono tnum">
              {GUIDE_COUNT} guides · {SITE_COUNTS.cliCommands} CLI cmds ·{" "}
              {SITE_COUNTS.workspacePackages} pkgs
            </span>
          </div>
        </div>
      </section>

      <section className="sec" id="ember-3d">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Custom 3D blocks, armor, and portals.</h2>
              <StatusTag tone="live">Live 26.1.2</StatusTag>
            </div>
            <p className="sec-sub">
              Animated voxel constructs, wearable 3D armor, translucent portals, and molten fluid
              tanks rendered directly inside the vanilla world pass.
            </p>
          </div>
          <Ember3dBeat />
        </div>
      </section>

      <section className="sec" id="native-ui">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Looks and feels like Minecraft.</h2>
              <StatusTag tone="neutral">Prototype UI</StatusTag>
            </div>
            <p className="sec-sub">
              Integer-snapped 9-slice stone and dark-slate panels rendered in one HUD draw call
              using the game&apos;s own Mojangles font and Unicode Unifont pages.
            </p>
          </div>
          <NativeUiBeat />
        </div>
      </section>

      <section className="sec" id="shaders">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Instant live shader presets.</h2>
              <StatusTag tone="live">Live · 30 presets</StatusTag>
            </div>
            <p className="sec-sub">
              Off plus 30 built-in 28-float UBO color-grading presets on Windows, macOS Apple
              Silicon, and Linux with a live in-game drawer and wipe transitions.
            </p>
          </div>
          <ShaderWipeBeat />
        </div>
      </section>

      <section className="sec" id="glsl">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Clean-room shaderpack compiler.</h2>
              <StatusTag tone="measured">416/416 glslang</StatusTag>
            </div>
            <p className="sec-sub">
              <code className="inline-code">packages/core/glsl</code> parses real OptiFine and
              Iris <code className="inline-code">.zip</code> archives, schedules ping-pong{" "}
              <code className="inline-code">PassGraph</code> masks, and upgrades stages to strict{" "}
              <code className="inline-code">#version 330 core</code> and{" "}
              <code className="inline-code">#version 410 core</code> with{" "}
              <code className="inline-code">strip_layout_binding</code> for macOS Apple Silicon.
            </p>
          </div>
          <GlslCompilerBeat />
        </div>
      </section>

      <section className="sec" id="gameplay">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Systems built into the engine.</h2>
              <StatusTag tone="live">4 A/B swipes</StatusTag>
            </div>
            <p className="sec-sub">
              Drag any divider to inspect GPU particle tint commands, 3x3x3 multiblock formation,
              custom dimensions, and redstone networks running on standalone vanilla 26.1.2.
            </p>
          </div>
          <GameplaySwipesBeat />
        </div>
      </section>

      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Five classic mods, rebuilt natively.</h2>
              <StatusTag tone="neutral">Prototype slice</StatusTag>
            </div>
            <p className="sec-sub">
              Open-cage 3D Laser Nodes, conduits, storage grids, machines, and recipe lookup
              rebuilt in Blood with upstream permissive licenses preserved.
            </p>
          </div>
          <ModsShowcaseBeat />
        </div>
      </section>

      <section className="sec" id="eras">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">1.7.10 to 26.1.2. One codebase.</h2>
              <StatusTag tone="live">10/10 on 1.7.10</StatusTag>
            </div>
            <p className="sec-sub">
              One unified multi-release <code className="inline-code">host-core</code> JAR bridges{" "}
              <code className="inline-code">--release 8</code> JNI on vanilla 1.7.10 and{" "}
              <code className="inline-code">META-INF/versions/25</code> FFM on 1.21.1 and 26.1.2
              using verified <code className="inline-code">MVMAP</code> tables and zero Forge or
              LWJGL3ify.
            </p>
          </div>
          <ErasBeat />
        </div>
      </section>

      <section className="sec" id="clot">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">One archive. Sixteen binary sections.</h2>
              <StatusTag tone="measured">0.631 ms fuse</StatusTag>
            </div>
            <p className="sec-sub">
              <code className="inline-code">marrow fuse</code> resolves dependency order,
              capability bitmasks, and sorted <code className="inline-code">xxh64</code> tables
              into one 64-byte-aligned, BLAKE3-verified <code className="inline-code">.clot</code>{" "}
              file instead of 300 nested JARs.
            </p>
          </div>
          <ClotAnatomyBeat />
        </div>
      </section>

      <section className="sec" id="nbt">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Zero enchantment wipes.</h2>
              <StatusTag tone="neutral">MCP1 · MUTF-8</StatusTag>
            </div>
            <p className="sec-sub">
              Canonical <code className="inline-code">MCP1</code> patches intern every enchantment,
              damage value, custom name, and energy charge across 1.7.10 NBT and 26.1.2 data
              components using exact Java Modified UTF-8.
            </p>
          </div>
          <CrossVersionNbtBeat />
        </div>
      </section>

      <section className="sec" id="compare-code">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Less boilerplate. Zero Mixins.</h2>
              <StatusTag tone="neutral">5 ecosystems</StatusTag>
            </div>
            <p className="sec-sub">
              Compare common NeoForge, Fabric, Forge 1.7.10, Mixin, and ModularUI2 patterns side by
              side with flat, reflection-free Blood.
            </p>
          </div>
          <ComingFromCodeBeat />
        </div>
      </section>

      <section className="sec" id="live-reload">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Test in milliseconds. Reload in place.</h2>
              <StatusTag tone="measured">Hot-slot reload</StatusTag>
            </div>
            <p className="sec-sub">
              Run pure mod tests against <code className="inline-code">marrow.SimHost</code> with{" "}
              <code className="inline-code">@budget(max_heap_allocs: 0)</code> before launching
              Minecraft, then swap logic-only libraries with{" "}
              <code className="inline-code">marrow dev</code>.
            </p>
          </div>
          <LiveReloadBeat />
        </div>
      </section>

      <section className="sec" id="safety">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Explicit capabilities. Isolated crashes.</h2>
              <StatusTag tone="neutral">11 v2 services</StatusTag>
            </div>
            <p className="sec-sub">
              Every mod runs inside a narrow lexical capability sandbox. If one mod traps, Marrow
              quarantines its slot alone so your world stays running.
            </p>
          </div>
          <SafetyQuarantineBeat />
        </div>
      </section>

      <section className="sec" id="agents">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Built for AI agents and CI.</h2>
              <StatusTag tone="measured">5x diff-png</StatusTag>
            </div>
            <p className="sec-sub">
              Inspect the live semantic UI tree, click controls, step deterministic frames, and
              diff PNG snapshots directly with <code className="inline-code">marrow mcp</code>,{" "}
              <code className="inline-code">marrow drive</code>, and{" "}
              <code className="inline-code">marrow diff-png</code>.
            </p>
          </div>
          <AgentTreeBeat />
        </div>
      </section>

      <section className="sec" id="importer">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Import open-source assets safely.</h2>
              <StatusTag tone="measured">36,114 in 420 ms</StatusTag>
            </div>
            <p className="sec-sub">
              Declarative <code className="inline-code">import.bcfg</code> manifests enforce a
              permissive SPDX firewall, synthesize 26.1 item models, normalize recipes, and compile
              296 conventional tags into CSR tables.
            </p>
          </div>
          <AssetImporterBeat />
        </div>
      </section>

      <section className="sec" id="architecture">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">
                {SITE_COUNTS.workspacePackages} packages. Eight strict tiers.
              </h2>
              <StatusTag tone="measured">0 cycles</StatusTag>
            </div>
            <p className="sec-sub">
              A verified acyclic DAG from zero-dependency <code className="inline-code">prim</code>{" "}
              at Tier 0 to the generic <code className="inline-code">runtime</code> loader at Tier
              7, enforced by <code className="inline-code">marrow check</code>.
            </p>
          </div>
          <ArchitectureTierBeat />
        </div>
      </section>

      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Measured receipts. Zero guesswork.</h2>
              <StatusTag tone="measured">Verified</StatusTag>
            </div>
            <p className="sec-sub">
              10,000-machine CSR transfer tick in 35.56 µs with 0 B heap allocation, 1.42 MiB core
              runtime, and 0.631 ms 200-mod offline fuse. Unmeasured Vessel FPS is pending hardware run below.
            </p>
          </div>
          <BenchPanel />
        </div>
      </section>

      <section className="sec sec-end" id="install">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Get started.</h2>
            <p className="sec-sub">
              Install the CLI, SDK store, and native agent alongside a Blood toolchain, then
              scaffold and test your first mod.
            </p>
          </div>
          <InstallMatrix />
          <nav className="install-links" aria-label="Next steps">
            <Link href="/docs/first-mod" className="text-link">
              <span>Your first mod</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/docs" className="text-link">
              <span>Browse {GUIDE_COUNT} guides</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/docs/coming-from" className="text-link">
              <span>Coming from another ecosystem</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/api" className="text-link">
              <span>API reference</span>
              <IconArrowRight size={13} />
            </Link>
          </nav>
        </div>
      </section>
    </>
  );
}