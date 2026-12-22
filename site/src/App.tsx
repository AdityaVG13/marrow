import { useEffect } from "react";
import { CommandPalette } from "./components/CommandPalette";
import { Footer } from "./components/Footer";
import { TopNav } from "./components/TopNav";
import { DOC_BY_SLUG, resolveDocSlug } from "./data/docsData";
import { RouterProvider, useRoute } from "./lib/router";
import { StoreProvider } from "./lib/store";
import { ApiPage } from "./pages/ApiPage";
import { DocsPage } from "./pages/DocsPage";
import { HomePage } from "./pages/HomePage";
import { NotFoundPage } from "./pages/NotFoundPage";
import { PlaygroundPage } from "./pages/PlaygroundPage";

function PageSwitch() {
  const { path } = useRoute();

  useEffect(() => {
    let title = "Marrow";
    if (path === "/docs") title = "Docs | Marrow";
    else if (path.startsWith("/docs/")) {
      const slug = resolveDocSlug(path.slice("/docs/".length));
      const doc = slug ? DOC_BY_SLUG[slug] : undefined;
      if (doc) title = `${doc.title} | Marrow Docs`;
    } else if (path === "/api") title = "API Reference | Marrow";
    else if (path === "/playground") title = "Playground | Marrow";
    else if (path !== "/") title = "Not Found | Marrow";
    document.title = title;
  }, [path]);

  if (path === "/") return <HomePage />;
  if (path === "/docs") return <DocsPage />;
  if (path.startsWith("/docs/")) {
    const rawSlug = path.slice("/docs/".length);
    const resolved = resolveDocSlug(rawSlug);
    return resolved ? <DocsPage slug={rawSlug} /> : <NotFoundPage />;
  }
  if (path === "/api") return <ApiPage />;
  if (path === "/playground") return <PlaygroundPage />;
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
        <CommandPalette />
      </StoreProvider>
    </RouterProvider>
  );
}
