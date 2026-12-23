import { useId, useRef, useState, type KeyboardEvent } from "react";
import { M4_SHADED_BENCH, M4_UNSHADED_BENCH } from "../data/benchmarks";
import { SplitCompare, type SplitMedia } from "./SplitCompare";

type BenchTab = "unshaded" | "shaders";
type ShaderPackId = "bsl" | "makeup";

const BENCH_TABS: readonly { id: BenchTab; label: string }[] = [
  { id: "unshaded", label: "Unshaded" },
  { id: "shaders", label: "Shaders" },
];

const SHADER_PACK_TABS: readonly { id: ShaderPackId; label: string; note: string }[] = [
  { id: "bsl", label: "BSL v10.1.1", note: "Volumetric clouds · MAE 0.0372 vs Iris" },
  { id: "makeup", label: "MakeUp 9.6b", note: "Shadows and clouds · MAE 0.0424 vs Iris" },
];

const UNSHADED_MAX_FPS = 450.4;
const SHADED_MAX_FPS = Math.max(...M4_SHADED_BENCH.map((p) => Math.max(p.irisFps, p.marrowFps)));

const VANILLA_PANE: SplitMedia = {
  src: "/media/bench-vanilla.webp",
  alt: "Unmodified vanilla Minecraft 1.21.1 forest and ocean benchmark scene at 154.7 median FPS",
};

const MARROW_MDI_PANE: SplitMedia = {
  src: "/media/bench-marrow-mdi.webp",
  alt: "Standalone Marrow with Vessel MDI on vanilla Minecraft 1.21.1 at 450.4 median FPS settled (MAE 0.0137 vs vanilla)",
};

const BSL_IRIS_PANE: SplitMedia = {
  src: "/media/shader-bsl-iris.webp",
  alt: "BSL v10.1.1 volumetric clouds and shadows running on Iris and Sodium in Minecraft 1.21.1",
};

const BSL_MARROW_PANE: SplitMedia = {
  src: "/media/shader-bsl-marrow.webp",
  alt: "BSL v10.1.1 volumetric clouds and shadows running on standalone Marrow and Bloodstream in Minecraft 1.21.1",
};

const MAKEUP_IRIS_PANE: SplitMedia = {
  src: "/media/shader-makeup-iris.webp",
  alt: "MakeUp-UltraFast 9.6b running on Iris and Sodium in Minecraft 1.21.1",
};

const MAKEUP_MARROW_PANE: SplitMedia = {
  src: "/media/shader-makeup-marrow.webp",
  alt: "MakeUp-UltraFast 9.6b running on standalone Marrow and Bloodstream in Minecraft 1.21.1",
};

function formatGb(mb: number): string {
  return `${(mb / 1000).toFixed(1)} GB`;
}

function pctWidth(value: number, max: number): string {
  return `${Math.max(2, Math.min(100, (value / max) * 100)).toFixed(2)}%`;
}

export function LiveBenchBeat() {
  const uid = useId();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [tab, setTab] = useState<BenchTab>("unshaded");
  const [shaderPack, setShaderPack] = useState<ShaderPackId>("bsl");

  const isUnshaded = tab === "unshaded";
  const isBsl = shaderPack === "bsl";
  const activeShaderPack = SHADER_PACK_TABS.find((p) => p.id === shaderPack) ?? SHADER_PACK_TABS[0];

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % BENCH_TABS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + BENCH_TABS.length) % BENCH_TABS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = BENCH_TABS.length - 1;
    if (next !== null) {
      e.preventDefault();
      setTab(BENCH_TABS[next].id);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell bench-live">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="Benchmark suite">
          {BENCH_TABS.map((item, idx) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                ref={(el) => {
                  tabRefs.current[idx] = el;
                }}
                id={`${uid}-tab-${item.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={active ? 0 : -1}
                aria-selected={active}
                aria-controls={`${uid}-panel-${item.id}`}
                data-active={active}
                onClick={() => setTab(item.id)}
                onKeyDown={(e) => onTabKeyDown(e, idx)}
              >
                {item.label}
              </button>
            );
          })}
        </div>
        <span className="stage-meta-quiet">
          {isUnshaded
            ? "Higher is better · 3/3 settled · delta vs Vanilla"
            : "Higher is better · 3/3 cool trials · delta vs Iris"}
        </span>
      </div>

      <div
        id={`${uid}-panel-unshaded`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-unshaded`}
        hidden={!isUnshaded}
      >
        <div className="bench-rows">
          {M4_UNSHADED_BENCH.map((row) => {
            const peak = Boolean(row.highlight);
            const delta = row.deltaVsVanilla ?? "base";
            return (
              <div key={row.id} className={`bench-row${peak ? " is-peak" : ""}`}>
                <div className="bench-row-head">
                  <span className="bench-row-label">{row.label}</span>
                  <span className="bench-row-meta">
                    P1 {Math.round(row.p1LowFps)} · {formatGb(row.rssPeakMb)}
                    {row.deltaVsSodium ? ` · ${row.deltaVsSodium} vs Sodium` : ""}
                  </span>
                </div>
                <div className="bench-track" aria-hidden="true">
                  <span
                    className={`bench-fill${peak ? " is-peak" : ""}`}
                    style={{ width: pctWidth(row.medianFps, UNSHADED_MAX_FPS) }}
                  />
                </div>
                <div className="bench-row-val">
                  <span className="bench-fps">{row.medianFps.toFixed(1)} FPS</span>
                  <span className="bench-delta">{delta}</span>
                </div>
              </div>
            );
          })}
        </div>

        <SplitCompare
          framed
          active={isUnshaded}
          left={VANILLA_PANE}
          right={MARROW_MDI_PANE}
          leftLabel="Vanilla · 154.7 FPS"
          rightLabel="Marrow + Vessel · 450.4 FPS"
          ariaLabel="Compare Vanilla Minecraft at 154.7 FPS and Marrow with Vessel MDI at 450.4 FPS. Drag or press arrow keys."
        />

        <p className="hero-caption">
          Apple M4 · 1280x720 · RD 12 · Java 21 · MAE 0.0137 vs vanilla (aada413c) · 450.4 FPS
          settled (1b71f437; aada413c 16 s smoke 465.0 FPS, 12 s 3-trial median 398.5 FPS) · Sodium
          stack = Sodium + ImmediatelyFast + FerriteCore + ModernFix.
        </p>
      </div>

      <div
        id={`${uid}-panel-shaders`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-shaders`}
        hidden={isUnshaded}
      >
        <div className="bench-groups">
          {M4_SHADED_BENCH.map((pair) => (
            <div key={pair.id} className="bench-group">
              <div className="bench-group-label">{pair.pack}</div>
              <div className="bench-rows">
                <div className="bench-row is-peak">
                  <div className="bench-row-head">
                    <span className="bench-row-label">Iris + Sodium</span>
                    <span className="bench-row-meta">
                      P1 {pair.irisP1.toFixed(1)} · avg {pair.irisAvgFps.toFixed(1)}
                    </span>
                  </div>
                  <div className="bench-track" aria-hidden="true">
                    <span
                      className="bench-fill is-peak"
                      style={{ width: pctWidth(pair.irisFps, SHADED_MAX_FPS) }}
                    />
                  </div>
                  <div className="bench-row-val">
                    <span className="bench-fps">{pair.irisFps.toFixed(1)} FPS</span>
                    <span className="bench-delta">base</span>
                  </div>
                </div>

                <div className="bench-row">
                  <div className="bench-row-head">
                    <span className="bench-row-label">Marrow + Bloodstream</span>
                    <span className="bench-row-meta">
                      P1 {pair.marrowP1.toFixed(1)} · avg {pair.marrowAvgFps.toFixed(1)} · MAE{" "}
                      {pair.maeVsIris.toFixed(4)}
                    </span>
                  </div>
                  <div className="bench-track" aria-hidden="true">
                    <span
                      className="bench-fill"
                      style={{ width: pctWidth(pair.marrowFps, SHADED_MAX_FPS) }}
                    />
                  </div>
                  <div className="bench-row-val">
                    <span className="bench-fps">{pair.marrowFps.toFixed(1)} FPS</span>
                    <span className="bench-delta">{pair.delta}</span>
                  </div>
                </div>
              </div>
            </div>
          ))}
        </div>

        <div className="bench-compare-bar">
          <div className="whispers" role="group" aria-label="Shader pack comparison">
            {SHADER_PACK_TABS.map((item) => {
              const active = shaderPack === item.id;
              return (
                <button
                  key={item.id}
                  type="button"
                  className="whisper"
                  aria-pressed={active}
                  data-active={active}
                  onClick={() => setShaderPack(item.id)}
                >
                  {item.label}
                </button>
              );
            })}
          </div>
          <span className="stage-meta-quiet">{activeShaderPack.note}</span>
        </div>

        <div className="stage-frame">
          <div className="media-stack">
            <div
              className={`media-layer ${isBsl ? "" : "is-hidden"}`}
              aria-hidden={!isBsl || undefined}
            >
              <SplitCompare
                active={!isUnshaded && isBsl}
                left={BSL_IRIS_PANE}
                right={BSL_MARROW_PANE}
                leftLabel="Iris + Sodium · 117.1 FPS"
                rightLabel="Marrow · 63.8 FPS"
                ariaLabel="Compare BSL v10.1.1 on Iris and Sodium versus Marrow and Bloodstream. Drag or press arrow keys."
              />
            </div>
            <div
              className={`media-layer ${!isBsl ? "" : "is-hidden"}`}
              aria-hidden={isBsl || undefined}
            >
              <SplitCompare
                active={!isUnshaded && !isBsl}
                left={MAKEUP_IRIS_PANE}
                right={MAKEUP_MARROW_PANE}
                leftLabel="Iris + Sodium · 160.5 FPS"
                rightLabel="Marrow · 82.7 FPS"
                ariaLabel="Compare MakeUp 9.6b on Iris and Sodium versus Marrow and Bloodstream. Drag or press arrow keys."
              />
            </div>
          </div>
        </div>

        <p className="hero-caption">
          Apple M4 · 1280x720 · RD 12 · Java 21 · cool-chassis median of 3 idle trials · commit
          aada413c (+33.7% MakeUp, +8.4% BSL with volumetric clouds restored vs. 1b71f437;
          shadow-pass optimization underway).
        </p>
      </div>
    </div>
  );
}
