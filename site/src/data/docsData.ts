import type { DocGroup, DocPage } from "./docsTypes";
import { BUILD_GUIDES } from "./guides/build";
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
  ...CONTENT_EXTRA_GUIDES,
  ...WORLD_EXTRA_GUIDES,
  ...SYSTEMS_EXTRA_GUIDES,
  ...TEST_SHIP_GUIDES,
  ...DEEP_DIVE_GUIDES,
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
  ]),
  ...pick("Content", [
    "first-tool-armor",
    "first-fluid-gas",
    "first-enchant-effect",
    "first-recipe-loot",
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
  ]),
  ...pick("Test & ship", [
    "resources-and-units",
    "agents",
    "sharing-and-kits",
    "architecture",
  ]),
];

export const DOC_BY_SLUG: Record<string, DocPage> = Object.fromEntries(
  DOC_PAGES.map((d) => [d.slug, d])
);

/** Legacy guide slugs mapped cleanly to their canonical successor. */
export const DOC_ALIASES: Record<string, string> = {
  "worldgen-and-factories": "first-machine",
};

/** Resolves a slug (or legacy alias) to its canonical slug, or undefined if unknown. */
export function resolveDocSlug(slug?: string): string | undefined {
  if (!slug) return undefined;
  if (DOC_BY_SLUG[slug]) return slug;
  const aliased = DOC_ALIASES[slug];
  return aliased && DOC_BY_SLUG[aliased] ? aliased : undefined;
}