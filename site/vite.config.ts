import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig(({ isSsrBuild }) => ({
  plugins: [react()],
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
                { name: "data-api", test: /src[\\/]generated[\\/]apiDocs\.ts/, priority: 15 },
                { name: "data-docs", test: /src[\\/]data[\\/]docsData\.ts/, priority: 12 },
              ],
            },
          },
        },
  },
}));
