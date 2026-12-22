import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { LogoMark } from "./LogoMark";
import { Keycap } from "./Primitives";

export function TopNav() {
  const { path } = useRoute();
  const { setPaletteOpen } = useStore();

  const isDocs = path === "/docs" || path.startsWith("/docs/");

  return (
    <header className="topnav">
      <div className="wrap topnav-inner">
        <Link href="/" className="brand-link" aria-label="Marrow home">
          <LogoMark size={18} />
          <span>Marrow</span>
        </Link>

        <div className="nav-right">
          <nav className="nav-links" aria-label="Primary">
            <Link href="/docs" className="nav-link" data-active={isDocs || undefined}>
              Docs
            </Link>
            <Link href="/api" className="nav-link" data-active={path === "/api" || undefined}>
              API
            </Link>
            <a
              href="https://github.com/Hona/marrow"
              target="_blank"
              rel="noreferrer"
              className="nav-link"
            >
              GitHub
            </a>
          </nav>

          <button
            type="button"
            className="nav-search"
            onClick={() => setPaletteOpen(true)}
            aria-label="Search (Cmd+K)"
            title="Search (⌘K)"
          >
            <IconSearch size={13} />
            <Keycap>⌘K</Keycap>
          </button>
        </div>
      </div>
    </header>
  );
}
