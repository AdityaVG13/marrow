import { BeamDiagram } from "../components/BeamDiagram";
import { BenchPanel } from "../components/BenchPanel";
import { CapFirewall } from "../components/CapFirewall";
import { DagMap } from "../components/DagMap";
import { HeroComparator } from "../components/HeroComparator";
import { HeroDots } from "../components/HeroDots";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { ModToy } from "../components/ModToy";
import { Keycap } from "../components/Primitives";
import { Showcase } from "../components/Showcase";
import { Link } from "../lib/router";
import { useStore } from "../lib/store";

export function HomePage() {
  const { setDrawerOpen } = useStore();

  return (
    <>
      {/* 1. Hero + Real-Frame Hairline Comparator + Docked Boot Race */}
      <section className="hero">
        <HeroDots />
        <div className="wrap">
          <div className="hero-head">
            <h1 className="hero-title">
              Stop staring at loading bars<span className="accent-dot">.</span>
            </h1>
            <p className="hero-sub">
              Marrow fuses your Blood mods into one memory-mapped <span className="mono">.clot</span> — one binary, zero Mixin, Minecraft{" "}
              <span className="tnum">1.7.10</span> to <span className="tnum">26.1.2</span>.
            </p>
            <div className="hero-ctas">
              <a href="#install" className="btn btn-primary">
                Install
              </a>
              <Link href="/docs/quickstart" className="btn">
                <span>Read the 60s guide</span>
                <IconArrowRight size={13} />
              </Link>
              <button
                type="button"
                className="hero-hint kbd-btn"
                onClick={() => setDrawerOpen(true)}
              >
                <span>Press</span>
                <Keycap>B</Keycap>
                <span>for shader drawer</span>
              </button>
            </div>
          </div>

          <HeroComparator />
        </div>
      </section>

      {/* 2. Progressive-Disclosure Mod + Hot-Reload & Trap Firewall Toy */}
      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>01 · 5-service SDK</span>
              </p>
              <h2 className="sec-title">
                Wait, how tiny is a <em>real</em> mod?
              </h2>
              <p className="sec-sub">
                Start with eleven lines of Blood. Switch a preset to watch a 315 ms incremental reload — or trip the trap firewall without crashing the world.
              </p>
            </div>
          </div>
          <ModToy />
        </div>
      </section>

      {/* 3. 9-Hop vs 1-Beam Diagram */}
      <section className="sec" id="architecture">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>02 · Zero pass-the-parcel</span>
              </p>
              <h2 className="sec-title">Stop passing the parcel.</h2>
              <p className="sec-sub">
                Legacy loaders unpack, rewrite, reflect, and re-parse on every boot. Marrow maps one image once and shoots straight across a 17 ns off-heap frame.
              </p>
            </div>
          </div>
          <BeamDiagram />
        </div>
      </section>

      {/* 4. Built with Marrow Showcase */}
      <section className="sec" id="showcase">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>03 · Built with Marrow</span>
              </p>
              <h2 className="sec-title">Five first-party mods, one binary.</h2>
              <p className="sec-sub">
                Shaders, telemetry, zoom, live inspection, and 10,000-node factories — all compiled from the exact same public SDK.
              </p>
            </div>
          </div>
          <Showcase />
        </div>
      </section>

      {/* 5. Capability Firewall Playground */}
      <section className="sec" id="security">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>04 · Deny by default</span>
              </p>
              <h2 className="sec-title">A HUD mod can&apos;t read your disk.</h2>
              <p className="sec-sub">
                Every mod starts with <span className="mono">caps: []</span>. Host syscalls are refused at compile time unless you explicitly grant them.
              </p>
            </div>
            <Link href="/playground" className="btn btn-sm btn-ghost">
              <span>Full playground</span>
              <IconArrowRight size={12} />
            </Link>
          </div>
          <CapFirewall />
        </div>
      </section>

      {/* 6. Honest Benchmarks */}
      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>05 · Measurements</span>
              </p>
              <h2 className="sec-title">Honest numbers, caveats included.</h2>
              <p className="sec-sub">
                Captured on real hardware logs. Unmeasured targets are hatched and labeled <span className="mono">modeled</span> until backed by a JSON receipt.
              </p>
            </div>
          </div>
          <BenchPanel />
        </div>
      </section>

      {/* 7. Install & Version Matrix */}
      <section className="sec" id="install">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>06 · Install</span>
              </p>
              <h2 className="sec-title">Pick your era. Paste one line.</h2>
              <p className="sec-sub">
                One native CLI plus a thin Java host adapter. Zero ASM JAR, zero Mixin, zero edits to your vanilla files.
              </p>
            </div>
          </div>
          <InstallMatrix />
        </div>
      </section>

      {/* 8. Strict-DAG Package Map */}
      <section className="sec sec-tight" id="packages">
        <div className="wrap">
          <div className="sec-head">
            <div>
              <p className="sec-eyebrow">
                <span className="dot" />
                <span>07 · Strict DAG</span>
              </p>
              <h2 className="sec-title">Zero circular dependencies.</h2>
              <p className="sec-sub">
                Plain one-word packages arranged in five tiers. Dependencies only ever point downward.
              </p>
            </div>
            <Link href="/api" className="btn btn-sm btn-ghost">
              <span>Browse API reference</span>
              <IconArrowRight size={12} />
            </Link>
          </div>
          <DagMap />
        </div>
      </section>
    </>
  );
}