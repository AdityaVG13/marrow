#!/usr/bin/env bun
/**
 * Prerenders static HTML routes from dist-ssr/entry-server.js into dist/,
 * emits dist/llms.txt and dist/sitemap.xml, cleans up dist-ssr/,
 * and enforces the Cloudflare Workers Assets < 25 MiB per-file limit.
 */
import { rm } from "node:fs/promises";
import { join, resolve } from "node:path";
import { DOC_PAGES } from "../src/data/docsData";
import { API_ITEMS, API_PACKAGES } from "../src/generated/apiDocs";

const SITE_DIR = resolve(import.meta.dir, "..");
const DIST_DIR = join(SITE_DIR, "dist");
const SSR_DIR = join(SITE_DIR, "dist-ssr");
const ORIGIN = "https://marrowmc.com";
const MAX_CF_ASSET_BYTES = 25 * 1024 * 1024;

interface RouteSpec {
  url: string;
  outFile: string;
  title: string;
  description: string;
  ogImage?: string;
}

const ROUTES: RouteSpec[] = [
  {
    url: "/",
    outFile: "index.html",
    title: "Marrow — Stop staring at loading bars.",
    description: "Marrow fuses your Blood mods into one memory-mapped .clot — one binary, zero Mixin, Minecraft 1.7.10 to 26.1.2.",
    ogImage: "/media/rtx-sunset-comp.webp",
  },
  {
    url: "/docs",
    outFile: "docs/index.html",
    title: "Docs — Marrow",
    description: "Quickstart guides for building capability-safe, sub-second hot-reloading Minecraft mods in Blood.",
    ogImage: "/media/rtx-sunset-solas.webp",
  },
  ...DOC_PAGES.map((doc) => ({
    url: `/docs/${doc.slug}`,
    outFile: `docs/${doc.slug}/index.html`,
    title: `${doc.title} — Marrow Docs`,
    description: doc.summary,
    ogImage: "/media/rtx-sunset-comp.webp",
  })),
  {
    url: "/api",
    outFile: "api/index.html",
    title: "SDK Reference — Marrow",
    description: "Searchable API reference for Marrow's 5-service Blood SDK (Host, Ui, Gpu, Sim, SimHost) and Tier 0–2 packages.",
    ogImage: "/media/rtx-drawer.webp",
  },
  {
    url: "/playground",
    outFile: "playground/index.html",
    title: "Playground — Marrow",
    description: "Interactive .clot section inspector, marrow.blood manifest editor, and live generated_dispatch.blood emitter.",
    ogImage: "/media/rtx-sweep-diagonal.webp",
  },
  {
    url: "/404",
    outFile: "404.html",
    title: "Not Found — Marrow",
    description: "This chunk hasn't generated yet.",
    ogImage: "/media/rtx-night-solas.webp",
  },
];

function escapeAttr(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function buildLlmsTxt(): string {
  const docsList = DOC_PAGES.map((d) => `- [${d.title}](${ORIGIN}/docs/${d.slug}): ${d.summary}`).join("\n");
  const pkgList = API_PACKAGES.map((p) => `- \`${p.dir}\` (Tier ${p.tier}, ${p.count} symbols, ${p.origin}): ${p.summary}`).join("\n");
  return `# Marrow (${ORIGIN})

> Bare-metal, capability-safe Minecraft mod loader, fused pack compiler, and agent-first headless driver written in Blood. One native core and a thin Java host run the same Blood mods across Minecraft 1.7.10, 1.21.1, and 26.1.2 on Windows, macOS, and Linux.

## Public Vocabulary
- **Marrow**: The loader, CLI (\`marrow\`), public Blood SDK (\`namespace marrow\`), and 10-function C ABI (\`marrow_*\`).
- **Bloodstream**: Flagship shader mod delivering 30 \`.blood\` shader packs across 1.7.10, 1.21.1, and 26.1.2.
- **\`.clot\`**: Immutable, BLAKE3-256 verified, 64-byte-aligned, \`mmap\`-mounted fused pack image.
- **\`.marrow\` / \`marrow.blood\` / \`marrow.lock\`**: Single mod artifact, declarative manifest, and deterministic lockfile.

## 5-Service Public SDK (\`marrow/sdk\`)
1. \`Host\` — frame, time, position, input, command ring, zero-copy messaging, assets, config, logging, mod lifecycle.
2. \`Ui\` — 8 immediate-mode SDF primitives (panel, tab, button, slider, toggle, text, input, plot); every call emits a semantic UI tree node.
3. \`Gpu\` — viewport, FOV, detached camera, shader pack switching, uniform knobs, rain, time01.
4. \`Sim\` — seed, block read/write, chunk column & ore emission, SoA MachineWorld factory nodes.
5. \`SimHost\` — deterministic in-memory test host implementing Host, Ui, Gpu, and Sim with zero JVM.

## Guides
${docsList}

## Packages (${API_ITEMS.length} documented items)
${pkgList}

## Verified Measurements (Ryzen 9 9950X3D + RTX 5070 Ti, Apple M4 Air)
- Blood incremental \`--dev\` hot-reload build: 315 ms (cold \`--opt=2\`: 0.99 s; full \`bshader_core\` 10,923 LOC: 1.42 s, 796.5 KiB).
- Java 25 FFM \`critical(false)\`: 13.3 ns/call (3-pointer HostFrame crossing: 17.0 ns/call). Java 21 LWJGL \`JNI.invokePPPI\`: 22.2 ns/call.
- 1 MiB \`.clot\` \`mmap\` (\`MapViewOfFile\`): 18.2 us (0.018 ms).
- Warm 200-mod Marrow boot target (modeled until receipt): < 1 ms loader mount / ~3.8-12 ms with GPU upload.
- Real PrismLauncher startup baselines: Bloodstream 1.21.1 (5 JARs) 15.19 s title (shader prewarm 39.5 ms); Distantly Optimized 26.1.2 (26 JARs) 24.0 s; IE-Expert-GTNH 1.7.10 (151 JARs) 46.00 s; ATM10: To the Sky 1.21.1 (330 JARs) 45.80 s title + 33.56 s world = 79.36 s; Enigmatica 2: Expert 1.12.2 (273 JARs) 95.00 s.
- RTX 5070 Ti 1080p rd=12 (4-mod stack): Comp. Reimagined 910.3 vs Iris 400.8 FPS (2.27x); 3440x1440 rd=12: 473.9 vs 174.2 FPS (2.72x).
- Apple M4 Air 1080p rd=12 (fanless, cool idle): Comp. Reimagined 158.4 vs Iris 57.2 FPS (2.8x); 30/30 top packs run vs Iris 15/30; 58.7 KiB zipped vs 77.8 MB (1,294x smaller). Caveat: on #09 Mellow sustained v3 M4, Iris was 77.6 vs 59.9 FPS (0.77x).

## Routes
- ${ORIGIN}/
- ${ORIGIN}/docs
- ${ORIGIN}/api
- ${ORIGIN}/playground
- ${ORIGIN}/llms.txt
`;
}

function buildSitemap(): string {
  const urls = ROUTES.filter((r) => r.url !== "/404")
    .map((r) => `  <url><loc>${ORIGIN}${r.url}</loc></url>`)
    .join("\n");
  return `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${urls}
</urlset>
`;
}

async function main() {
  const template = await Bun.file(join(DIST_DIR, "index.html")).text();
  const ssrEntry = await import(join(SSR_DIR, "entry-server.js"));
  const render: (url: string) => string = ssrEntry.render;

  for (const route of ROUTES) {
    const appHtml = render(route.url);
    const canonical = route.url === "/404" ? ORIGIN + "/" : ORIGIN + route.url;
    const ogImg = ORIGIN + (route.ogImage ?? "/media/rtx-sunset-comp.webp");
    const metaTags = [
      `<link rel="canonical" href="${escapeAttr(canonical)}" />`,
      `<meta property="og:type" content="website" />`,
      `<meta property="og:site_name" content="Marrow" />`,
      `<meta property="og:title" content="${escapeAttr(route.title)}" />`,
      `<meta property="og:description" content="${escapeAttr(route.description)}" />`,
      `<meta property="og:url" content="${escapeAttr(canonical)}" />`,
      `<meta property="og:image" content="${escapeAttr(ogImg)}" />`,
      `<meta name="twitter:card" content="summary_large_image" />`,
      `<meta name="twitter:title" content="${escapeAttr(route.title)}" />`,
      `<meta name="twitter:description" content="${escapeAttr(route.description)}" />`,
      `<meta name="twitter:image" content="${escapeAttr(ogImg)}" />`,
    ].join("\n    ");

    const html = template
      .replace(/<!--title-->[\s\S]*?<!--\/title-->/, escapeAttr(route.title))
      .replace(/<meta name="description" content="[^"]*"\s*\/>/, `<meta name="description" content="${escapeAttr(route.description)}" />`)
      .replace("<!--meta-->", metaTags)
      .replace("<!--app-html-->", appHtml);

    await Bun.write(join(DIST_DIR, route.outFile), html);
  }

  await Bun.write(join(DIST_DIR, "llms.txt"), buildLlmsTxt());
  await Bun.write(join(DIST_DIR, "sitemap.xml"), buildSitemap());

  await rm(SSR_DIR, { recursive: true, force: true });

  // Verify dist assets
  const demo = Bun.file(join(DIST_DIR, "media", "bloodstream-demo.mp4"));
  if (!(await demo.exists())) {
    throw new Error("Missing required dist/media/bloodstream-demo.mp4!");
  }

  let totalBytes = 0;
  let fileCount = 0;
  const oversized: string[] = [];
  const glob = new Bun.Glob("**/*");
  for await (const rel of glob.scan({ cwd: DIST_DIR })) {
    const f = Bun.file(join(DIST_DIR, rel));
    const size = f.size;
    totalBytes += size;
    fileCount++;
    if (size >= MAX_CF_ASSET_BYTES) {
      oversized.push(`${rel} (${(size / 1024 / 1024).toFixed(2)} MiB)`);
    }
  }

  if (oversized.length > 0) {
    throw new Error(`Cloudflare Workers Assets 25 MiB limit exceeded: ${oversized.join(", ")}`);
  }

  console.log(`[prerender] rendered ${ROUTES.length} routes + llms.txt + sitemap.xml.`);
  console.log(`[prerender] dist/: ${fileCount} files, ${(totalBytes / 1024 / 1024).toFixed(2)} MiB total. All files < 25 MiB.`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
