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
    title: "Mojangles + Unifont UTF-8",
    body: "Reads Minecraft's default.json bitmap providers alongside the Unifont UTF-8 atlas with integer-snapped 1 px drop shadows.",
  },
  {
    title: "UiInstance48 (48 B quads)",
    body: "Packs inline per-instance scissor bounds and texture-array layers into 48 B records, lifting the 32-slot clip cap for batched 9-slice panels and fused tabs.",
  },
  {
    title: "ItemIconAtlas (1024x1024x8)",
    body: "Caches item, block, and fluid tiles in a 1024x1024x8 GL_TEXTURE_2D_ARRAY LRU atlas (2,048 64x64 slots, GL_NEAREST) with JSON Light stone and Dark slate palettes.",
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
        Drag to compare integer-snapped Light stone (<span className="mono">#C6C6C6</span>) and Dark slate (
        <span className="mono">#282B33</span>) on standalone vanilla 26.1.2. Static sample timings shown in the
        inspector drawer.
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
