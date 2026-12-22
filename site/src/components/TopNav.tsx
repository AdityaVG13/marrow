import { useEffect, useState } from "react";
import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { LogoMark } from "./LogoMark";

export function TopNav() {
  const { path } = useRoute();
  const { setPaletteOpen } = useStore();
  const [shortcut, setShortcut] = useState("Ctrl K");

  useEffect(() => {
    if (typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      setShortcut("⌘ K");
    }
  }, []);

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
            aria-label={`Search (${shortcut})`}
            title={`Search (${shortcut})`}
          >
            <IconSearch size={14} />
            <span className="nav-search-label">Search</span>
            <span className="nav-search-key" aria-hidden="true">{shortcut}</span>
          </button>
        </div>
      </div>
    </header>
  );
}