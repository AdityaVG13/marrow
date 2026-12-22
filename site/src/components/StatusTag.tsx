import type { ReactNode } from "react";

export type StatusTone =
  | "neutral"
  | "live"
  | "warn"
  | "measured"
  | "ok"
  | "ink"
  | "danger"
  | "info"
  | "modeled";

export interface StatusTagProps {
  tone?: StatusTone;
  className?: string;
  title?: string;
  children: ReactNode;
}

const TONE_CLASS: Record<StatusTone, string> = {
  neutral: "",
  live: "tag-ok",
  warn: "tag-warn",
  measured: "tag-info",
  ok: "tag-ok",
  ink: "tag-ink",
  danger: "tag-danger",
  info: "tag-info",
  modeled: "tag-modeled",
};

export function StatusTag({ tone = "neutral", className, title, children }: StatusTagProps) {
  const toneCls = TONE_CLASS[tone];
  const cls = ["tag", toneCls, className].filter(Boolean).join(" ");
  return (
    <span className={cls} data-tone={tone} title={title}>
      {children}
    </span>
  );
}
