import { Link } from "../lib/router";

export function NotFoundPage() {
  return (
    <div className="wrap notfound">
      <span className="mono" style={{ color: "var(--ink-text)", fontSize: 12 }}>404 · UNGENERATED CHUNK</span>
      <h1>Nothing over here.</h1>
      <p>The page you asked for isn&apos;t in this <span className="mono">.clot</span> image.</p>
      <div style={{ display: "flex", gap: 10, marginTop: 8 }}>
        <Link href="/" className="btn btn-primary">Back home</Link>
        <Link href="/docs" className="btn">Read docs</Link>
      </div>
    </div>
  );
}