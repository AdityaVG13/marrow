import type { CodeLang } from "../lib/highlight";

export type { CodeLang };

export interface DocCodeTab {
  label: string;
  lang: CodeLang;
  code: string;
  highlightLines?: number[];
}

export interface DocCodePane {
  badge?: string;
  label: string;
  lang: CodeLang;
  code: string;
  filename?: string;
  highlightLines?: number[];
}

export interface DocCodeCompare {
  left: DocCodePane;
  right: DocCodePane;
  defaultMode?: "split" | "tabs";
}

export interface DocCompareCodeBlock {
  kind: "code-compare";
  type?: "code-compare";
  left: DocCodePane;
  right: DocCodePane;
  defaultMode?: "split" | "tabs";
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
  /** Real media URL (for example `/media/docs/first-weapon-crimson.webm`). */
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
  /** Default view when `mode === "compare"` (defaults to `"wipe"` for images, `"grid"` for video). */
  defaultCompareView?: "wipe" | "grid";
  /** Quiet human caption rendered beneath the stage. */
  caption?: string;
}

export interface DocBaseBlock {
  kind?: never;
  type:
    | "p"
    | "h2"
    | "h3"
    | "code"
    | "code-compare"
    | "callout"
    | "list"
    | "table"
    | "demo"
    | "files"
    | "steps"
    | "coming-from-matrix";
  text?: string;
  id?: string;
  lang?: CodeLang;
  label?: string;
  code?: string;
  tabs?: DocCodeTab[];
  compare?: DocCodeCompare;
  left?: DocCodePane;
  right?: DocCodePane;
  defaultMode?: "split" | "tabs";
  highlightLines?: number[];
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

export type DocBlock = DocBaseBlock | DocCompareCodeBlock;

export type DocGroup = "Start" | "Tutorials" | "Coming from" | "Content" | "World" | "Systems" | "Test & ship";

export interface DocPage {
  slug: string;
  group: DocGroup | "Build one thing" | "Deep dive";
  title: string;
  short: string;
  readTime: string;
  summary: string;
  blocks: DocBlock[];
}
