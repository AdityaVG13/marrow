import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { LogoMark } from "./LogoMark";
import { Keycap } from "./Primitives";

export function TopNav() {
  const { path } = useRoute();
  const { setDrawerOpen, setPaletteOpen, beats, bpm } = useStore();

  const isDocs = path === "/docs" || path.startsWith("/docs/");

  return (
    <header className="topnav">
      <div className="wrap topnav-inner">
        <div className="brand-group">
          <LogoMark />
          <Link href="/" className="brand-link">
            <span>Marrow</span>
          </Link>
          {beats > 0 && (
            <span className="brand-beat tnum" aria-live="polite">
              {bpm} bpm · 0 traps
            </span>
          )}
        </div>

        <nav className="nav-links" aria-label="Primary">
          <Link href="/docs" className="nav-link" data-active={isDocs || undefined}>
            Docs
          </Link>
          <Link href="/api" className="nav-link" data-active={path === "/api" || undefined}>
            API
          </Link>
          <Link href="/playground" className="nav-link" data-active={path === "/playground" || undefined}>
            Playground
          </Link>
        </nav>

        <div className="nav-actions">
          <button
            type="button"
            className="nav-drawer-btn kbd-btn"
            onClick={() => setDrawerOpen((v) => !v)}
            title="Open shader drawer (B)"
          >
            <Keycap>B</Keycap>
            <span className="nav-drawer-label">Drawer</span>
          </button>
          <button
            type="button"
            className="nav-search kbd-btn"
            onClick={() => setPaletteOpen(true)}
            aria-label="Search site"
          >
            <IconSearch size={13} />
            <span className="nav-search-text">Search</span>
            <Keycap>⌘K</Keycap>
          </button>
        </div>
      </div>
    </header>
  );
}
