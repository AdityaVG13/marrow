const UI_PILLARS = [
  {
    title: "Integer pixel grid",
    body: "GL_NEAREST scaling snapped to Minecraft's GUI scale. Zero blurry sub-pixel borders or rounded web pills.",
  },
  {
    title: "Tactile 9-slice bevels",
    body: "Classic stone and dark-slate kits with recessed inset wells, fused tabs, and chunky beveled controls.",
  },
  {
    title: "Active build status",
    body: "Static layout prototype shown here. Live profiler data, keyboard typing, and baked 3D item icons are in progress.",
  },
] as const;

export function NativeUiBeat() {
  return (
    <div className="stage-shell">
      <div className="stage-frame">
        <img
          className="stage-media"
          src="/media/standalone-showcase-dark.webp"
          alt="Static dark-slate Minecraft-native UI showcase showing Ember Forge machine panel, top probe plate, and right inspector drawer"
          width={1280}
          height={720}
          loading="lazy"
          decoding="async"
        />
      </div>

      <p className="hero-caption">
        Static UI showcase prototype - live profiler and keyboard input in active build.
      </p>

      <ul className="ui-pillars" aria-label="Native UI principles">
        {UI_PILLARS.map((item) => (
          <li key={item.title} className="ui-pillar">
            <strong className="ui-pillar-title">{item.title}</strong>
            <p className="ui-pillar-body">{item.body}</p>
          </li>
        ))}
      </ul>
    </div>
  );
}