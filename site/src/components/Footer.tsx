import { Link } from "../lib/router";

export function Footer() {
  return (
    <footer className="footer">
      <div className="wrap footer-inner">
        <div className="footer-left">
          <span style={{ color: "var(--fg)", fontWeight: 500 }}>marrowmc.com</span>
          <span>·</span>
          <span>MIT</span>
          <span>·</span>
          <span>Built in Blood</span>
          <span>·</span>
          <span>MC 1.7.10 · 1.21.1 · 26.1.2</span>
        </div>
        <div className="footer-links">
          <Link href="/docs">Docs</Link>
          <Link href="/api">API</Link>
          <Link href="/playground">Playground</Link>
          <a href="/llms.txt">llms.txt</a>
        </div>
      </div>
    </footer>
  );
}
