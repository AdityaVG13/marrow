import { SplitCompare, type SplitMedia } from "./SplitCompare";

const LIGHT_STONE_PANE: SplitMedia = {
  src: "/media/standalone-showcase-light.webp",
  alt: "Classic Light stone (#C6C6C6) Minecraft-native Ember Forge machine panel, top probe plate, and Marrow Inspector drawer on standalone vanilla 26.1.2",
};

const DARK_SLATE_PANE: SplitMedia = {
  src: "/media/standalone-showcase-dark.webp",
  alt: "Dark slate (#282B33) Minecraft-native Ember Forge machine panel, top probe plate, and Marrow Inspector drawer on standalone vanilla 26.1.2",
};

const UI_PILLARS = [
  {
    title: "Mojangles + Unicode",
    body: "Reads Minecraft's default.json bitmap providers alongside Unifont glyph pages with crisp 1 px drop shadows.",
  },
  {
    title: "One HUD draw call",
    body: "Batches panels, recessed slot wells, and fused tabs with 0 px integer-snapped bevels locked to Minecraft's GUI scale.",
  },
  {
    title: "JSON theme skins + HudFbo",
    body: "Swaps Light stone and Dark slate palettes from JSON and composites the entire UI cleanly over vanilla through HudFbo.",
  },
] as const;

export function NativeUiBeat() {
  return (
    <div className="stage-shell native-ui-stage">
      <SplitCompare
        framed
        left={LIGHT_STONE_PANE}
        right={DARK_SLATE_PANE}
        leftLabel="Light stone"
        rightLabel="Dark slate"
        defaultSplit={50}
        width={1280}
        height={720}
        ariaLabel="Compare Light stone and Dark slate native Minecraft UI themes. Drag or press arrow keys."
      />

      <p className="hero-caption">
        Drag to compare pixel-locked Light stone (<span className="mono">#C6C6C6</span>) and Dark slate (
        <span className="mono">#282B33</span>) on standalone vanilla 26.1.2. Inspector timings in this capture are
        static layout fixtures; live profiler hooks and keyboard editing build in parallel.
      </p>

      <ul className="ui-pillars" aria-label="Native Minecraft UI primitives">
        {UI_PILLARS.map((item) => (
          <li key={item.title} className="ui-pillar">
            <strong className="ui-pillar-title tnum">{item.title}</strong>
            <p className="ui-pillar-body">{item.body}</p>
          </li>
        ))}
      </ul>
    </div>
  );
}
