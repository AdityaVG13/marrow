import { useEffect } from "react";
import { CommandPalette } from "./components/CommandPalette";
import { Footer } from "./components/Footer";
import { SvgPatterns } from "./components/Primitives";
import { ShaderDrawer } from "./components/ShaderDrawer";
import { TopNav } from "./components/TopNav";
import { DOC_BY_SLUG } from "./data/docsData";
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
    let title = "Marrow — Stop staring at loading bars.";
    if (path === "/docs") title = "Docs — Marrow";
    else if (path.startsWith("/docs/")) {
      const slug = path.slice("/docs/".length);
      const doc = DOC_BY_SLUG[slug];
      if (doc) title = `${doc.title} — Marrow Docs`;
    } else if (path === "/api") title = "SDK Reference — Marrow";
    else if (path === "/playground") title = "Playground — Marrow";
    else if (path !== "/") title = "Not Found — Marrow";
    document.title = title;
  }, [path]);

  if (path === "/") return <HomePage />;
  if (path === "/docs") return <DocsPage />;
  if (path.startsWith("/docs/")) {
    const slug = path.slice("/docs/".length);
    return DOC_BY_SLUG[slug] ? <DocsPage slug={slug} /> : <NotFoundPage />;
  }
  if (path === "/api") return <ApiPage />;
  if (path === "/playground") return <PlaygroundPage />;
  return <NotFoundPage />;
}

export function App({ initialUrl }: { initialUrl?: string }) {
  return (
    <RouterProvider initialUrl={initialUrl}>
      <StoreProvider>
        <SvgPatterns />
        <TopNav />
        <main>
          <PageSwitch />
        </main>
        <Footer />
        <ShaderDrawer />
        <CommandPalette />
      </StoreProvider>
    </RouterProvider>
  );
}