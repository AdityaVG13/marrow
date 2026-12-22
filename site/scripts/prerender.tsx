#!/usr/bin/env bun
/**
 * Prerenders static HTML routes from dist-ssr/entry-server.js into dist/,
 * emits dist/llms.txt and dist/sitemap.xml, cleans up dist-ssr/,
 * and enforces the Cloudflare Workers Assets < 25 MiB per-file limit.
 */
import { rm } from "node:fs/promises";
import { join, resolve } from "node:path";
import { DOC_ALIASES, DOC_BY_SLUG, DOC_PAGES } from "../src/data/docsData";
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
  canonicalPath?: string;
  noSitemap?: boolean;
}

const ROUTES: RouteSpec[] = [
  {
    url: "/",
    outFile: "index.html",
    title: "Marrow",
    description:
      "Instant startup, higher frame rates, and live reload on save. Built in Blood. Write a mod once and run it on vanilla 1.21.1 and 26.1.2 (1.7.10 planned).",
    ogImage: "/media/bloodstream-poster.webp",
  },
  {
    url: "/docs",
    outFile: "docs/index.html",
    title: "Docs | Marrow",
    description: "Build, test, and run fast Minecraft mods written in Blood.",
    ogImage: "/media/bloodstream-poster.webp",
  },
  ...DOC_PAGES.map((doc) => ({
    url: `/docs/${doc.slug}`,
    outFile: `docs/${doc.slug}/index.html`,
    title: `${doc.title} | Marrow Docs`,
    description: doc.summary,
    ogImage: "/media/bloodstream-poster.webp",
  })),
  ...Object.entries(DOC_ALIASES).map(([alias, target]) => {
    const doc = DOC_BY_SLUG[target] ?? DOC_PAGES[0];
    return {
      url: `/docs/${target}`,
      outFile: `docs/${alias}/index.html`,
      title: `${doc.title} | Marrow Docs`,
      description: doc.summary,
      ogImage: "/media/bloodstream-poster.webp",
      canonicalPath: `/docs/${target}`,
      noSitemap: true,
    };
  }),
  {
    url: "/api",
    outFile: "api/index.html",
    title: "API Reference | Marrow",
    description: "Searchable API reference for Marrow's Blood SDK and runtime packages.",
    ogImage: "/media/standalone-drawer.webp",
  },
  {
    url: "/playground",
    outFile: "playground/index.html",
    title: "Playground | Marrow",
    description: "Inspect .clot sections and edit marrow.blood manifests.",
    ogImage: "/media/standalone-sunset-comp.webp",
  },
  {
    url: "/404",
    outFile: "404.html",
    title: "Not Found | Marrow",
    description: "Page not found.",
    ogImage: "/media/standalone-laserio-beams.webp",
  },
];

function escapeAttr(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function buildLlmsTxt(): string {
  const docGroups = [...new Set(DOC_PAGES.map((d) => d.group))];
  const docsList = DOC_PAGES.map((d) => `- [${d.title}](${ORIGIN}/docs/${d.slug}): ${d.summary}`).join("\n");
  const pkgList = API_PACKAGES.map((p) => `- \`${p.dir}\` (Tier ${p.tier}, ${p.count} symbols): ${p.summary}`).join("\n");
  return `# Marrow (${ORIGIN})

> Standalone mod loader for vanilla Minecraft 26.1.2 and 1.21.1 (1.7.10 planned). No other mod loaders required. Instant startup, higher frame rates, and native live reload on save (292 ms with \`marrow dev\`; neither Fabric nor NeoForge ships live reload on save natively, relying on IDE hotswapping and manual reloads).

## Public SDK (\`marrow/sdk\`)
Four runtime services plus the \`SimHost\` test layer:
1. \`Host\`, frame, time, position (\`Vec3d\`), input, commands, messaging, assets, config, logging, mod lifecycle.
2. \`Ui\`. 8 immediate-mode widgets (panel, tab, button, slider, toggle, text, input, plot) emitting a semantic UI tree.
3. \`Gpu\`, viewport, FOV, camera override, shader pack switching, uniform knobs, rain, time01.
4. \`Sim\`, seed, block read/write, and chunk column & ore emission (pair with domain-neutral \`marrow/resource\`, \`marrow/craft\`, and \`marrow/graph\` for machines and networks).
5. \`SimHost\`, deterministic in-memory test layer implementing Host, Ui, Gpu, and Sim without a JVM.

## Guides (${DOC_PAGES.length} guides across ${docGroups.length} groups: ${docGroups.join(", ")})
All 45/45 standalone 26.1.2 docs captures (30 WebP stills and 15 VP9 WebM videos, with Opus audio on \`first-effects\`) use canonical seed \`0x6D6172726F77\` (\`120265299357559\`, ASCII "marrow").
${docsList}

## Packages (${API_ITEMS.length} documented items)
${pkgList}

## Verified Measurements
- Native CLI (\`marrow.exe\`, 1.79 MiB, Windows x64): 200-mod fuse 0.57 ms (36.0 KiB \`.clot\`), warm \`.clot\` load 51.2 us (+21.3 us BLAKE3), native live reload on save 292 ms (\`marrow dev\`; neither Fabric nor NeoForge ships it natively), 10k-node SoA tick 29.48 us (0 B alloc, 7,500 edges, checksum 62670352) vs OpenJDK 25 HashMap<Long, BlockEntity> 181.44 us (180.0 KB/tick, 6.15x faster; direct-ref OOP 80.03 us, 2.71x faster).
- RTX 5070 Ti 1080p rd=12 (prior Bloodstream vs Iris baseline on NeoForge 1.21.1 + Sodium, ImmediatelyFast, FerriteCore, and ModernFix; blood_bench): MakeUp UltraFast 1,212.3 vs 750.9 FPS (1.61x), Complementary Reimagined 910.3 vs 400.8 FPS (2.27x), Complementary Unbound 892.2 vs 365.4 FPS (2.44x), BSL 807.2 vs 441.6 FPS (1.83x).
- RTX 5070 Ti 3440x1440 rd=12 (3440x1421 actual framebuffer, same NeoForge 1.21.1 + Sodium stack): MakeUp UltraFast 665.7 vs 271.4 FPS (2.45x), Complementary Reimagined 473.9 vs 174.2 FPS (2.72x), Complementary Unbound 463.7 vs 166.9 FPS (2.78x), BSL 430.8 vs 196.2 FPS (2.20x).
- Apple M4 Air 1080p rd=12 (fanless, cool idle, same NeoForge 1.21.1 + Sodium stack): Complementary Reimagined 158.4 vs 57.2 FPS (2.77x); 30/30 top packs run vs Iris 15/30 on macOS OpenGL 4.1. Caveat: on sustained 2560x1664 Mellow, Iris led 77.6 vs 59.9 FPS (0.77x).
- PrismLauncher startup logs: Bloodstream 1.21.1 (5 JARs) 15.19 s title; Distantly Optimized 26.1.2 (24 JARs + 179 nested) 24.00 s; IE-Expert-GTNH 1.7.10 (146 JARs) 40.19 s FML; ATM10: Sky 1.21.1 (329 JARs) 45.80 s title / 79.36 s in-game; Enigmatica 2: Expert 1.12.2 (271 JARs) 96.12 s.
- Windows runtime core (\`marrow.dll\` + \`marrow-agent.jar\` + \`marrow-bridge.jar\`): 1.42 MiB (1,487,993 B) vs Fabric + API 6.10 MiB (4.30x smaller) vs NeoForge 14.84 MiB (10.46x smaller).

## Routes
- ${ORIGIN}/
- ${ORIGIN}/docs
- ${ORIGIN}/api
- ${ORIGIN}/playground
- ${ORIGIN}/llms.txt
`;
}

function buildSitemap(): string {
  const urls = ROUTES.filter((r) => r.url !== "/404" && !r.noSitemap)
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
    const canonical = route.url === "/404" ? ORIGIN + "/" : ORIGIN + (route.canonicalPath ?? route.url);
    const ogImg = ORIGIN + (route.ogImage ?? "/media/bloodstream-poster.webp");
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
