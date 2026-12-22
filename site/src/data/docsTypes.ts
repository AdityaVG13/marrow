import type { CodeLang } from "../lib/highlight";

export interface DocCodeTab {
  label: string;
  lang: CodeLang;
  code: string;
}

export interface DocFileEntry {
  path: string;
  note?: string;
  dir?: boolean;
  depth?: number;
}

export interface DocStep {
  title: string;
  text: string;
}

export interface DemoPane {
  label: string;
  /** Real media URL (for example `/media/docs/first-weapon-crimson.mp4`). */
  src?: string;
  /** Optional convenience aliases mapped cleanly to `src`. */
  videoSrc?: string;
  imgSrc?: string;
  poster?: string;
  alt?: string;
  /** Short muted note under the pane label (for example `0xDC1F3AFF`). */
  note?: string;
  /** Exact CLI command that generates this capture. */
  command?: string;
  /** When true (or when no `src` is provided), renders an honest pending capture slot. */
  pending?: boolean;
}

export interface DemoSpec {
  mode: "single" | "compare";
  kind: "video" | "image";
  seed: number;
  /** Optional override for the top-right meta badge. */
  badge?: string;
  /** Single-mode properties. */
  label?: string;
  src?: string;
  videoSrc?: string;
  imgSrc?: string;
  poster?: string;
  alt?: string;
  pending?: boolean;
  /** When true, exposes a sound toggle for clips containing an audio track. */
  hasAudio?: boolean;
  /** Exact CLI command shown in the pending slot or copy bar. */
  command: string;
  /** Compare-mode properties. */
  before?: DemoPane;
  after?: DemoPane;
  /** Quiet human caption rendered beneath the stage. */
  caption?: string;
  /** Optional target asset path under `site/public/media/docs/`. */
  targetPath?: string;
}

export interface DocBlock {
  type: "p" | "h2" | "h3" | "code" | "callout" | "list" | "table" | "demo" | "files" | "steps";
  text?: string;
  id?: string;
  lang?: CodeLang;
  label?: string;
  code?: string;
  tabs?: DocCodeTab[];
  disclosureLabel?: string;
  disclosureCode?: { lang: CodeLang; code: string; label?: string };
  tone?: "info" | "warn" | "status";
  title?: string;
  items?: string[];
  headers?: string[];
  rows?: string[][];
  demo?: DemoSpec;
  filesTitle?: string;
  files?: DocFileEntry[];
  steps?: DocStep[];
}

export type DocGroup = "Start" | "Tutorials" | "Content" | "World" | "Systems" | "Test & ship";

export interface DocPage {
  slug: string;
  group: DocGroup | "Build one thing" | "Deep dive";
  title: string;
  short: string;
  readTime: string;
  summary: string;
  blocks: DocBlock[];
}