import type { DocGroup, DocPage } from "./docsTypes";
import { ARCHITECTURE_EXTRA_GUIDES } from "./guides/architectureExtra";
import { BUILD_GUIDES } from "./guides/build";
import { COMING_FROM_ECOSYSTEM } from "./guides/comingFromEcosystem";
import { COMING_FROM_LIBS } from "./guides/comingFromLibs";
import { COMING_FROM_LOADERS } from "./guides/comingFromLoaders";
import { CONTENT_EXTRA_GUIDES } from "./guides/contentExtra";
import { DEEP_DIVE_GUIDES } from "./guides/deepDive";
import { START_GUIDES } from "./guides/start";
import { SYSTEMS_EXTRA_GUIDES } from "./guides/systemsExtra";
import { TEST_SHIP_GUIDES } from "./guides/testShip";
import { WORLD_EXTRA_GUIDES } from "./guides/worldExtra";

export type {
  DemoPane,
  DemoSpec,
  DocBlock,
  DocCodeTab,
  DocFileEntry,
  DocGroup,
  DocPage,
  DocStep,
} from "./docsTypes";

const bySlug = new Map<string, DocPage>();
for (const page of [
  ...START_GUIDES,
  ...BUILD_GUIDES,
  ...COMING_FROM_LOADERS,
  ...COMING_FROM_LIBS,
  ...COMING_FROM_ECOSYSTEM,
  ...CONTENT_EXTRA_GUIDES,
  ...WORLD_EXTRA_GUIDES,
  ...SYSTEMS_EXTRA_GUIDES,
  ...TEST_SHIP_GUIDES,
  ...DEEP_DIVE_GUIDES,
  ...ARCHITECTURE_EXTRA_GUIDES,
]) {
  bySlug.set(page.slug, page);
}

function pick(group: DocGroup, slugs: string[]): DocPage[] {
  return slugs
    .map((s) => bySlug.get(s))
    .filter((p): p is DocPage => Boolean(p))
    .map((p) => ({ ...p, group }));
}

export const DOC_PAGES: DocPage[] = [
  ...pick("Start", ["quickstart", "hot-reload"]),
  ...pick("Tutorials", [
    "first-mod",
    "first-block",
    "first-weapon",
    "first-entity",
    "first-machine",
    "first-ui",
    "first-command",
    "first-shaderpack-glsl",
  ]),
  {
    slug: "coming-from",
    title: "Coming from another ecosystem",
    short: "Overview & hub",
    group: "Coming from",
    summary: "Rosetta-stone concept search and side-by-side comparison across 16 Minecraft modding loaders, libraries, and server APIs.",
    readTime: "Hub",
    blocks: [{ type: "coming-from-matrix" }],
  },
  ...pick("Coming from", [
    "coming-from-neoforge",
    "coming-from-fabric",
    "coming-from-forge-1710",
    "coming-from-mixin",
    "coming-from-architectury",
    "coming-from-kubejs-datapacks",
    "coming-from-modularui",
    "coming-from-geckolib",
    "coming-from-jei",
    "coming-from-sodium-iris",
    "coming-from-cloth-config",
    "coming-from-registrate-datagen",
    "coming-from-curios-trinkets",
    "coming-from-patchouli",
    "coming-from-mekanism-enderio-apis",
    "coming-from-bukkit-paper",
  ]),
  ...pick("Content", [
    "first-tool-armor",
    "first-fluid-gas",
    "first-enchant-effect",
    "first-recipe-loot",
    "data-components-and-nbt",
  ]),
  ...pick("World", [
    "first-worldgen",
    "first-structure",
    "first-dimension",
    "first-animation",
    "first-effects",
  ]),
  ...pick("Systems", [
    "first-multiblock",
    "first-redstone",
    "first-keybind-config",
    "first-advancement",
    "first-save-data",
    "first-multiplayer-sync",
    "vessel-and-aot-patching",
    "multi-tier-packages",
  ]),
  ...pick("Test & ship", [
    "resources-and-units",
    "agents",
    "sharing-and-kits",
    "architecture",
  ]),
];

export const DOC_BY_SLUG: Record<string, DocPage> = Object.assign(
  Object.create(null) as Record<string, DocPage>,
  Object.fromEntries(DOC_PAGES.map((d) => [d.slug, d]))
);

/** Legacy guide slugs mapped cleanly to their canonical successor. */
export const DOC_ALIASES: Record<string, string> = Object.assign(
  Object.create(null) as Record<string, string>,
  {
    "worldgen-and-factories": "first-machine",
    "start": "quickstart",
    "bloodstream-shaders": "first-shaderpack-glsl",
  }
);

/** Resolves a slug (or legacy alias) to its canonical slug, or undefined if unknown. */
export function resolveDocSlug(slug?: string): string | undefined {
  if (!slug) return undefined;
  if (Object.hasOwn(DOC_BY_SLUG, slug) && DOC_BY_SLUG[slug]) return slug;
  if (!Object.hasOwn(DOC_ALIASES, slug)) return undefined;
  const aliased = DOC_ALIASES[slug];
  return aliased && Object.hasOwn(DOC_BY_SLUG, aliased) && DOC_BY_SLUG[aliased]
    ? aliased
    : undefined;
}