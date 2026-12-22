import { SplitCompare, type SplitMedia } from "./SplitCompare";

const LIGHT_STONE_PANE: SplitMedia = {
  src: "/media/standalone-showcase-light.webp",
  alt: "Classic light stone Minecraft-native UI running on standalone vanilla 26.1.2",
};

const DARK_SLATE_PANE: SplitMedia = {
  src: "/media/standalone-showcase-dark.webp",
  alt: "Dark slate Minecraft-native UI running on standalone vanilla 26.1.2",
};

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
        ariaLabel="Compare light stone and dark slate native Minecraft UI themes. Drag or press arrow keys."
      />

      <p className="hero-caption">
        Integer-snapped light stone and dark slate panels using Minecraft&apos;s own
        ascii.png, nonlatin_european.png, and default.json from the active ResourceManager or
        running JAR (no fake fallback font). Static sample timings are shown inside the inspector
        drawer.
      </p>
    </div>
  );
}