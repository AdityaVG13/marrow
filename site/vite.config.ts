import { resolve } from "node:path";
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

const APP_ABS = resolve(import.meta.dirname, "src", "App.tsx").replace(/\\/g, "/");
const API_PAGE_ABS = resolve(import.meta.dirname, "src", "pages", "ApiPage.tsx").replace(/\\/g, "/");
const LAZY_API_ID = "\0marrow:lazy-api-page";

function toPosix(p: string): string {
  return p.replace(/\\/g, "/").split("?", 1)[0];
}

/**
 * Keeps ApiPage synchronous during SSR (so entry-server.tsx renderToString emits full HTML)
 * while code-splitting it behind React.lazy on the client so `/` and `/docs` load 0 bytes
 * of the API browser or manifest on initial paint.
 */
function clientLazyApiPagePlugin(isSsrBuild: boolean): Plugin {
  return {
    name: "marrow-client-lazy-api-page",
    enforce: "pre",
    resolveId(source, importer, options) {
      if (isSsrBuild || options?.ssr) return null;
      if (!importer) return null;
      if (source === "./pages/ApiPage" && toPosix(importer) === APP_ABS) {
        return LAZY_API_ID;
      }
      return null;
    },
    load(id) {
      if (id !== LAZY_API_ID) return null;
      return [
        'import { lazy } from "react";',
        `export const ApiPage = lazy(() => import(${JSON.stringify(API_PAGE_ABS)}).then((m) => ({ default: m.ApiPage })));`,
      ].join("\n");
    },
  };
}

export default defineConfig(({ isSsrBuild }) => ({
  plugins: [clientLazyApiPagePlugin(Boolean(isSsrBuild)), react()],
  build: {
    target: "es2022",
    outDir: isSsrBuild ? "dist-ssr" : "dist",
    emptyOutDir: true,
    assetsInlineLimit: 4096,
    rolldownOptions: isSsrBuild
      ? undefined
      : {
          output: {
            codeSplitting: {
              groups: [
                { name: "vendor-react", test: /node_modules[\\/]react(-dom)?[\\/]/, priority: 20 },
                { name: "data-api-manifest", test: /src[\\/]generated[\\/]apiManifest\.ts/, priority: 15 },
                { name: "data-docs", test: /src[\\/]data[\\/]docsData\.ts/, priority: 12 },
              ],
            },
          },
        },
  },
}));
