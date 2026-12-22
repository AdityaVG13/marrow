import { useEffect, useState } from "react";
import { Link, useRoute } from "../lib/router";
import { useStore } from "../lib/store";
import { IconSearch } from "./Icons";
import { LogoMark } from "./LogoMark";

const NARROW_NAV_CSS =
  "@media (max-width:380px){" +
  ".topnav .topnav-inner{padding-inline:12px;gap:8px;min-width:0}" +
  ".topnav .brand-link{gap:6px;font-size:13.5px;flex-shrink:0}" +
  ".topnav .nav-right{gap:4px;min-width:0}" +
  ".topnav .nav-links{gap:0;min-width:0}" +
  ".topnav .nav-link{padding:0 6px;font-size:12px}" +
  ".topnav .nav-search{padding:0 6px;flex-shrink:0}" +
  "}" +
  "@media (max-width:310px){" +
  ".topnav .brand-link span{display:none}" +
  "}";

export function TopNav() {
  const { path } = useRoute();
  const { paletteOpen, setPaletteOpen } = useStore();
  const [shortcut, setShortcut] = useState("Ctrl K");

  useEffect(() => {
    if (typeof navigator !== "undefined" && /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      setShortcut("⌘ K");
    }
  }, []);

  const isHome = path === "/";
  const isDocs = path === "/docs" || path.startsWith("/docs/");
  const isApi = path === "/api";

  return (
    <header className="topnav">
      <style>{NARROW_NAV_CSS}</style>
      <div className="wrap topnav-inner">
        <Link
          href="/"
          className="brand-link"
          aria-label="Marrow home"
          aria-current={isHome ? "page" : undefined}
        >
          <LogoMark size={18} />
          <span>Marrow</span>
        </Link>

        <div className="nav-right" style={{ minWidth: 0 }}>
          <nav className="nav-links" aria-label="Primary" style={{ minWidth: 0 }}>
            <Link
              href="/docs"
              className="nav-link"
              data-active={isDocs || undefined}
              aria-current={isDocs ? "page" : undefined}
            >
              Docs
            </Link>
            <Link
              href="/api"
              className="nav-link"
              data-active={isApi || undefined}
              aria-current={isApi ? "page" : undefined}
            >
              API
            </Link>
            <a
              href="https://github.com/Hona/marrow"
              target="_blank"
              rel="noopener noreferrer"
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
            aria-keyshortcuts="Control+K Meta+K"
            aria-haspopup="dialog"
            aria-expanded={paletteOpen}
            title={`Search (${shortcut})`}
            style={{ flexShrink: 0 }}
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
