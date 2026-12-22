import { useMemo, useState } from "react";
import { BenchPanel } from "../components/BenchPanel";
import { HeroComparator } from "../components/HeroComparator";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { LiveReloadBeat } from "../components/LiveReloadBeat";
import { ModsShowcaseBeat } from "../components/ModsShowcaseBeat";
import { NativeUiBeat } from "../components/NativeUiBeat";
import { CopyButton } from "../components/Primitives";
import { ShaderWipeBeat } from "../components/ShaderWipeBeat";
import { StackCompareBeat } from "../components/StackCompareBeat";
import { SAMPLE_MCP_CODE, SAMPLE_MOD_CODE, SAMPLE_TEST_CODE } from "../data/siteData";
import { highlightCode, type CodeLang } from "../lib/highlight";
import { Link } from "../lib/router";

type CodeTab = "mod" | "test" | "mcp";

const CODE_TABS: readonly { id: CodeTab; label: string; lang: CodeLang; code: string }[] = [
  { id: "mod", label: "Mod", lang: "blood", code: SAMPLE_MOD_CODE },
  { id: "test", label: "Test", lang: "blood", code: SAMPLE_TEST_CODE },
  { id: "mcp", label: "MCP", lang: "shell", code: SAMPLE_MCP_CODE },
];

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
              <h1 className="hero-title">One mod loader. Zero restarts.</h1>
              <p className="hero-sub">
                Save your code and watch it update live in 292 ms. Standalone on vanilla 1.7.10, 1.21.1, and 26.1.2, with no Forge, Fabric, or Mixin.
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

      <section className="sec" id="live-reload">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Save. Already live in game.</h2>
            <p className="sec-sub">
              Edit your mod and hit save. Marrow reloads it in 292 ms without closing Minecraft or attaching a debugger.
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
              Marrow attaches straight to vanilla Minecraft across three eras, fusing every mod into one signed file.
            </p>
          </div>
          <StackCompareBeat />
        </div>
      </section>

      <section className="sec" id="mods">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Real mods, ported one to one.</h2>
            <p className="sec-sub">
              Exact 3D models, sprites, and mechanics from open-source classics, rebuilt natively in Blood.
            </p>
          </div>
          <ModsShowcaseBeat />
        </div>
      </section>

      <section className="sec" id="shaders">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Switch shaders over a live world.</h2>
            <p className="sec-sub">
              Thirty-one presets, instant live switching, and no frozen loading screen. All 30 run on Apple Silicon.
            </p>
          </div>
          <ShaderWipeBeat />
        </div>
      </section>

      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Keep your frame rate.</h2>
            <p className="sec-sub">
              Vessel bundles terrain meshing, draw batching, HUD caching, occlusion culling, and memory savings into one mod.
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
              Uses the game's own font, item icons, and crisp pixel scaling in one draw call. Plus custom blocks, armor, and particles.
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
              Mods declare only the services they touch, stay isolated if they crash, and run headlessly from any test or AI agent.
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
                If one mod traps, Marrow quarantines it alone so your world keeps running.
              </li>
              <li className="proof-item">
                <strong className="proof-lead">Agent-native CLI.</strong>{" "}
                Inspect the semantic UI tree, click slots, record video, and pixel-diff frames headlessly with{" "}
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
            <h2 className="sec-title">Start in one minute.</h2>
            <p className="sec-sub">
              One command installs the CLI, creates a mod, and runs its tests.
            </p>
          </div>
          <InstallMatrix />
          <nav className="install-links" aria-label="Next steps">
            <Link href="/docs/first-mod" className="text-link">
              <span>Your first mod</span>
              <IconArrowRight size={13} />
            </Link>
            <Link href="/docs" className="text-link">
              <span>Browse 28 guides</span>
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
