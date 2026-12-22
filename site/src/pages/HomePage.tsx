import { useState } from "react";
import { BenchPanel } from "../components/BenchPanel";
import { HeroComparator } from "../components/HeroComparator";
import { IconArrowRight } from "../components/Icons";
import { InstallMatrix } from "../components/InstallMatrix";
import { CopyButton } from "../components/Primitives";
import { GALLERY_SHOTS, SAMPLE_MOD_CODE, SAMPLE_TEST_CODE } from "../data/siteData";
import { highlightBlood } from "../lib/highlight";
import { Link } from "../lib/router";
import { useStore } from "../lib/store";

export function HomePage() {
  const { requestPlayDemo } = useStore();
  const [codeTab, setCodeTab] = useState<"mod" | "test">("mod");

  const activeCode = codeTab === "mod" ? SAMPLE_MOD_CODE : SAMPLE_TEST_CODE;

  const onWatchDemo = () => {
    requestPlayDemo();
    const el = document.getElementById("demo");
    if (el) el.scrollIntoView({ behavior: "smooth", block: "center" });
  };

  return (
    <>
      <section className="hero">
        <div className="wrap">
          <div className="hero-copy">
            <h1 className="hero-title">The modern mod loader for Minecraft.</h1>
            <p className="hero-sub">
              Higher frame rates, faster ticks, and native live reload on save. Unlike Fabric and NeoForge, no IDE debugger or game restart is required. Built in Blood for 1.21.1 and 26.1.2.
            </p>
            <div className="hero-actions">
              <Link href="/docs/first-mod" className="btn btn-primary">
                Your first mod
              </Link>
              <button type="button" className="btn" onClick={onWatchDemo}>
                Watch demo
              </button>
            </div>
          </div>

          <HeroComparator />
        </div>
      </section>

      <section className="sec" id="gallery">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">In game.</h2>
            <p className="sec-sub">Temporary placeholder captures from the archived pre-Marrow prototype. Every image and video will be replaced with live standalone Marrow captures before release.</p>
          </div>

          <div className="gallery-grid">
            {GALLERY_SHOTS.map((shot) => (
              <figure key={shot.id} className="gallery-item">
                <div className="gallery-frame" data-card={shot.id}>
                  <img
                    src={shot.src}
                    alt={shot.alt}
                    width={1280}
                    height={720}
                    decoding="async"
                    className={shot.cropToast ? "is-toast-cropped" : undefined}
                  />
                </div>
                <figcaption className="gallery-cap">
                  <strong>{shot.title}</strong>
                  <span>{shot.caption}</span>
                </figcaption>
              </figure>
            ))}
          </div>
        </div>
      </section>

      <section className="sec" id="code">
        <div className="wrap code-split">
          <div className="code-copy">
            <h2 className="sec-title">A real mod in twelve lines.</h2>
            <p className="sec-sub">
              Only ask for the services you use. Save to reload live instead of restarting Minecraft, and run tests without opening the game.
            </p>
            <Link href="/docs/first-mod" className="text-link">
              <span>Write your first mod</span>
              <IconArrowRight size={13} />
            </Link>
          </div>

          <div className="code-wrap">
            <div className="code-bar">
              <div className="whispers" role="tablist" aria-label="Code example">
                <button
                  type="button"
                  role="tab"
                  className="whisper"
                  aria-selected={codeTab === "mod"}
                  data-active={codeTab === "mod"}
                  onClick={() => setCodeTab("mod")}
                >
                  Mod
                </button>
                <button
                  type="button"
                  role="tab"
                  className="whisper"
                  aria-selected={codeTab === "test"}
                  data-active={codeTab === "test"}
                  onClick={() => setCodeTab("test")}
                >
                  Test
                </button>
              </div>
              <CopyButton text={activeCode} />
            </div>
            <div className="code-stack">
              <pre className={`code-pre ${codeTab === "mod" ? "" : "is-hidden"}`} aria-hidden={codeTab !== "mod" || undefined}>
                <code dangerouslySetInnerHTML={{ __html: highlightBlood(SAMPLE_MOD_CODE) }} />
              </pre>
              <pre className={`code-pre ${codeTab === "test" ? "" : "is-hidden"}`} aria-hidden={codeTab !== "test" || undefined}>
                <code dangerouslySetInnerHTML={{ __html: highlightBlood(SAMPLE_TEST_CODE) }} />
              </pre>
            </div>
          </div>
        </div>
      </section>

      <section className="sec" id="benchmarks">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Measured on real hardware.</h2>
            <p className="sec-sub">Same settings, side by side. Click any shader or GPU to compare.</p>
          </div>
          <BenchPanel />
        </div>
      </section>

      <section className="sec sec-end" id="install">
        <div className="wrap">
          <div className="sec-head">
            <h2 className="sec-title">Start in one minute.</h2>
            <p className="sec-sub">Standalone mod loader for vanilla Minecraft 1.21.1 and 26.1.2. No Forge, NeoForge, Fabric, or Mixin required.</p>
          </div>
          <InstallMatrix />
        </div>
      </section>
    </>
  );
}
