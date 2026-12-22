import type { DocPage } from "./docsTypes";
import { BUILD_GUIDES } from "./guides/build";
import { DEEP_DIVE_GUIDES } from "./guides/deepDive";
import { START_GUIDES } from "./guides/start";
import { TEST_SHIP_GUIDES } from "./guides/testShip";

export type {
  DemoPane,
  DemoSpec,
  DocBlock,
  DocCodeTab,
  DocFileEntry,
  DocPage,
  DocStep,
} from "./docsTypes";

export const DOC_PAGES: DocPage[] = [
  ...START_GUIDES,
  ...BUILD_GUIDES,
  ...TEST_SHIP_GUIDES,
  ...DEEP_DIVE_GUIDES,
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