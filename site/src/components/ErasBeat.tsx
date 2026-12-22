import { SplitCompare, type SplitMedia } from "./SplitCompare";

const LEFT_PANE: SplitMedia = {
  src: "/media/standalone-1710-title.webp",
  alt: "Unmodified vanilla Minecraft 1.7.10 title screen running Marrow on Java 8 with no Forge",
};

const RIGHT_PANE: SplitMedia = {
  src: "/media/docs/quickstart-title.webp",
  alt: "Unmodified vanilla Minecraft 26.1.2 title screen running Marrow on Java 25",
};

export function ErasBeat() {
  return (
    <div className="stage-shell era-beat">
      <SplitCompare
        framed
        left={LEFT_PANE}
        right={RIGHT_PANE}
        leftLabel="1.7.10 · Java 8"
        rightLabel="26.1.2 · Java 25"
        defaultSplit={50}
        width={1280}
        height={720}
        ariaLabel="Compare unmodified vanilla Minecraft 1.7.10 and 26.1.2 running Marrow. Drag or press arrow keys."
      />

      <p className="hero-caption">
        Unmodified vanilla 1.7.10 (Java 8, no Forge) and 26.1.2 (Java 25, FFM) running the same
        loader and HUD.
      </p>
    </div>
  );
}