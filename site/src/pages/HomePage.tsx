import { useMemo, useState } from "react";
import { BenchPanel } from "../components/BenchPanel";
import { HeroComparator } from "../components/HeroComparator";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { LiveReloadBeat } from "../components/LiveReloadBeat";
import { ModsShowcaseBeat } from "../components/ModsShowcaseBeat";
import { NativeUiBeat } from "../components/NativeUiBeat";
import { CopyButton, StatusTag } from "../components/Primitives";
import { ShaderWipeBeat } from "../components/ShaderWipeBeat";
import { StackCompareBeat } from "../components/StackCompareBeat";
import { DOC_PAGES } from "../data/docsData";
import {
  COMING_FROM_LINKS,
  SAMPLE_MCP_CODE,
  SAMPLE_MOD_CODE,
  SAMPLE_PACKAGE_CODE,
  SAMPLE_TEST_CODE,
  SITE_COUNTS,
} from "../data/siteData";
import { highlightCode, type CodeLang } from "../lib/highlight";
import { Link } from "../lib/router";

type CodeTab = "mod" | "pkg" | "test" | "mcp";

const CODE_TABS: readonly { id: CodeTab; label: string; lang: CodeLang; code: string }[] = [
  { id: "mod", label: "Mod", lang: "blood", code: SAMPLE_MOD_CODE },
  { id: "pkg", label: "Package", lang: "blood", code: SAMPLE_PACKAGE_CODE },
  { id: "test", label: "Test", lang: "blood", code: SAMPLE_TEST_CODE },
  { id: "mcp", label: "CLI / MCP", lang: "shell", code: SAMPLE_MCP_CODE },
];

const GUIDE_COUNT = DOC_PAGES.length;
const COMING_FROM_COUNT = DOC_PAGES.filter((d) => d.group === "Coming from").length;

export function HomePage() {
  const [codeTab, setCodeTab] = useState<CodeTab>("mod");

  const highlighted = useMemo(
    () => CODE_TABS.map((t) => ({ id: t.id, html: highlightCode(t.code, t.lang) })),
    []
  );
  const activeEntry = CODE_TABS.find((t) => t.id === codeTab) ?? CODE_TABS[0];

  return (
    <>
      <section className="hero">
        <div className="wrap">
          <div className="hero-copy">
            <div className="hero-lead">
              <h1 className="hero-title">One mod loader. Built in Blood.</h1>
              <p className="hero-sub">
                Standalone on unmodified vanilla Minecraft with no Forge, Fabric, or Mixin.
                Write once with explicit capabilities and pack into one BLAKE3-verified .clot.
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

      <section className="cf-band" aria-label="Migration guides and repository scope">
        <div className="wrap">
          <div className="cf-strip">
            <div className="cf-left">
              <span className="cf-label">Coming from Forge, Fabric, or NeoForge?</span>
              <nav className="cf-links" aria-label="Loader migration guides">
                {COMING_FROM_LINKS.map((item) => (
                  <Link key={item.slug} href={`/docs/${item.slug}`} className="cf-chip">
                    {item.label}
                  </Link>
                ))}
                <Link href="/docs/coming-from-neoforge" className="cf-more">
                  <span className="tnum">All {COMING_FROM_COUNT} guides</span>
                  <IconArrowRight size={12} />
                </Link>
              </nav>
            </div>
            <span className="cf-counts mono tnum">
              {GUIDE_COUNT} guides · {SITE_COUNTS.cliCommands} CLI cmds · {SITE_COUNTS.workspacePackages} pkgs
            </span>
          </div>
        </div>
      </section>

      <section className="sec" id="live-reload">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Edit logic. Reload in place.</h2>
            <p className="sec-sub">
              Sub-second reload for logic-only edits (live E2E benchmark in progress).{" "}
              <code className="inline-code">marrow dev</code> rebuilds a dev library and swaps the slot over localhost;
              adding new blocks, items, or registries still requires a restart.
            </p>
          </div>
          <LiveReloadBeat />
        </div>
      </section>

      <section className="sec" id="standalone">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">No Forge. No Fabric. No Mixin.</h2>
            <p className="sec-sub">
              Marrow attaches directly to vanilla Minecraft through a thin Java agent and maps one
              BLAKE3-verified .clot archive into memory. Standalone runtime is live on 1.21.1 and 26.1.2;
              1.7.10 vanilla title-screen boot is verified live, with GL and full parity in progress.
            </p>
          </div>
          <StackCompareBeat />
        </div>
      </section>

      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head">
            <div className="sec-head-row">
              <h2 className="sec-title">Five classic mods, rebuilt from first principles.</h2>
              <StatusTag tone="warn">In active build</StatusTag>
            </div>
            <p className="sec-sub">
              Permissively licensed classics rebuilt natively in Blood with a clean multi-tier SDK.
              Simulation &amp; assets built; live end-to-end vertical slice in active build.
            </p>
          </div>
          <ModsShowcaseBeat />
        </div>
      </section>

      <section className="sec" id="shaders">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Bloodstream grading presets.</h2>
            <p className="sec-sub">
              Off + {SITE_COUNTS.gradingPresets} grading presets; all {SITE_COUNTS.gradingPresets} run on Apple Silicon.
              These are {SITE_COUNTS.gradingPresets} built-in native grading presets (single-pass LDR post-process
              approximations, not OptiFine or Iris .zip shaderpacks). A clean-room .zip GLSL PassGraph compiler is in
              active development.
            </p>
          </div>
          <ShaderWipeBeat />
        </div>
      </section>

      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Measured receipts. Zero guesswork.</h2>
            <p className="sec-sub">
              Only verified native measurements appear here. Bloodstream preset captures and Vessel's
              planned 3-machine performance parity stay strictly separate, with unmeasured cells marked Pending.
            </p>
          </div>
          <BenchPanel />
        </div>
      </section>

      <section className="sec" id="native-ui">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Looks and feels like Minecraft.</h2>
            <p className="sec-sub">
              Integer-snapped 9-slice stone and dark-slate panels, gauges, and side-config grids built
              for Minecraft's pixel grid with zero web components.
            </p>
          </div>
          <NativeUiBeat />
        </div>
      </section>

      <section className="sec" id="safety">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Test in milliseconds. Ship with confidence.</h2>
            <p className="sec-sub">
              Mods declare only the services they touch, stay isolated by slot on trap, and run headlessly
              in <code className="inline-code">marrow.SimHost</code> without booting a JVM.
            </p>
          </div>

          <div className="safety-split">
            <ul className="proof-list">
              <li className="proof-item">
                <strong className="proof-lead">Explicit capabilities.</strong>{" "}
                Every function lists the exact services it uses, like{" "}
                <code className="inline-code">needs &#123; marrow.Host, marrow.Ui &#125;</code>.
              </li>
              <li className="proof-item">
                <strong className="proof-lead">Crash isolation.</strong>{" "}
                If one mod traps, Marrow isolates that slot so the rest of your world can keep running.
              </li>
              <li className="proof-item">
                <strong className="proof-lead">Agent-native CLI.</strong>{" "}
                Inspect state and the semantic UI tree, click controls, capture frames, and pixel-diff PNGs with{" "}
                <code className="inline-code">marrow drive</code> or{" "}
                <code className="inline-code">marrow mcp</code>.
              </li>
            </ul>

            <div className="code-wrap">
              <div className="code-bar">
                <div className="whispers" role="tablist" aria-label="Code example">
                  {CODE_TABS.map((t) => (
                    <button
                      key={t.id}
                      type="button"
                      role="tab"
                      className="whisper"
                      aria-selected={codeTab === t.id}
                      data-active={codeTab === t.id}
                      onClick={() => setCodeTab(t.id)}
                    >
                      {t.label}
                    </button>
                  ))}
                </div>
                <CopyButton text={activeEntry.code} />
              </div>
              <div className="code-stack">
                {highlighted.map((entry) => (
                  <pre
                    key={entry.id}
                    className={`code-pre ${codeTab === entry.id ? "" : "is-hidden"}`}
                    aria-hidden={codeTab !== entry.id || undefined}
                  >
                    <code dangerouslySetInnerHTML={{ __html: entry.html }} />
                  </pre>
                ))}
              </div>
            </div>
          </div>
        </div>
      </section>

      <section className="sec sec-end" id="install">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Get started.</h2>
            <p className="sec-sub">
              Install the CLI alongside an existing Blood toolchain, scaffold a mod inside a workspace,
              and run its tests with <code className="inline-code">marrow.SimHost</code>.
            </p>
          </div>
          <InstallMatrix />
          <nav className="install-links" aria-label="Next steps">
            <Link href="/docs/first-mod" className="text-link">
              <span>Your first mod</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/docs" className="text-link">
              <span className="tnum">Browse {GUIDE_COUNT} guides</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/docs/coming-from-neoforge" className="text-link">
              <span>Coming from NeoForge</span>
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