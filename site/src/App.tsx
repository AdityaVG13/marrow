import { lazy, Suspense, useEffect, useState } from "react";
import { Footer } from "./components/Footer";
import { TopNav } from "./components/TopNav";
import { DOC_BY_SLUG, resolveDocSlug } from "./data/docsData";
import { RouterProvider, useRoute } from "./lib/router";
import { StoreProvider, useStore } from "./lib/store";
// Synchronous in SSR; wrapped behind React.lazy on the client via vite.config.ts.
import { ApiPage } from "./pages/ApiPage";
import { DocsPage } from "./pages/DocsPage";
import { HomePage } from "./pages/HomePage";
import { NotFoundPage } from "./pages/NotFoundPage";
import { PlaygroundPage } from "./pages/PlaygroundPage";

const LazyCommandPalette = lazy(() =>
  import("./components/CommandPalette").then((m) => ({ default: m.CommandPalette }))
);

function ApiPageFallback() {
  return (
    <div className="wrap">
      <div className="api-head">
        <h1 className="docs-h1">API reference</h1>
        <p className="sec-sub">Loading package index...</p>
      </div>
    </div>
  );
}

function PaletteHost() {
  const { paletteOpen } = useStore();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    if (paletteOpen) setMounted(true);
  }, [paletteOpen]);

  if (!mounted && !paletteOpen) return null;
  return (
    <Suspense fallback={null}>
      <LazyCommandPalette />
    </Suspense>
  );
}

function PageSwitch() {
  const { path } = useRoute();
  const cleanPath = path.split("?", 1)[0];

  useEffect(() => {
    let title = "Marrow";
    if (cleanPath === "/docs") title = "Docs | Marrow";
    else if (cleanPath.startsWith("/docs/")) {
      const slug = resolveDocSlug(cleanPath.slice("/docs/".length));
      const doc = slug ? DOC_BY_SLUG[slug] : undefined;
      title = doc ? `${doc.title} | Marrow Docs` : "Not Found | Marrow";
    } else if (cleanPath === "/api") title = "API Reference | Marrow";
    else if (cleanPath === "/playground") title = "Playground | Marrow";
    else if (cleanPath !== "/") title = "Not Found | Marrow";
    document.title = title;
  }, [cleanPath]);

  if (cleanPath === "/") return <HomePage />;
  if (cleanPath === "/docs") return <DocsPage />;
  if (cleanPath.startsWith("/docs/")) {
    const rawSlug = cleanPath.slice("/docs/".length);
    const resolved = resolveDocSlug(rawSlug);
    return resolved ? <DocsPage slug={rawSlug} /> : <NotFoundPage />;
  }
  if (cleanPath === "/api") {
    return (
      <Suspense fallback={<ApiPageFallback />}>
        <ApiPage />
      </Suspense>
    );
  }
  if (cleanPath === "/playground") return <PlaygroundPage />;
  return <NotFoundPage />;
}

export function App({ initialUrl }: { initialUrl?: string }) {
  return (
    <RouterProvider initialUrl={initialUrl}>
      <StoreProvider>
        <TopNav />
        <main>
          <PageSwitch />
        </main>
        <Footer />
        <PaletteHost />
      </StoreProvider>
    </RouterProvider>
  );
}
