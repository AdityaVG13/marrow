/**
 * Lightweight zero-dependency syntax highlighter for Blood, shell, JSON, and C.
 * Uses the Anomaly tk-* token classes (adapted from blood/site/src/highlight.ts).
 */

type Role = "k" | "s" | "n" | "t" | "f" | "a" | "c" | "p";

const BLOOD_KEYWORDS =
  "namespace import use pub fn priv struct enum const type where test let loop while recur if else match continue break region return requires ensures inout view mut move self Self true false for in is as linear trait impl service layer extern shareable needs fails fail try catch provide assert quote suspends defer scope fork all race";
const BLOOD_SCALARS = "u8 u16 u32 u64 i8 i16 i32 i64 f32 f64 bool str";

const BLOOD_RULES: [RegExp, Role | null][] = [
  [/\/\/[^\n]*/y, "c"],
  [/b?"(?:\\.|[^"\\\n])*"?/y, "s"],
  [/@[a-z_][a-z0-9_]*/y, "a"],
  [/#[0-9a-f]{6,64}\b/y, "n"],
  [/\b0x[\da-fA-F_]+(?:[ui](?:8|16|32|64))?\b|-?\b\d[\d_]*(?:\.\d+)?(?:e-?\d+)?(?:[ui](?:8|16|32|64)|f32|f64)?\b/y, "n"],
  [new RegExp(`\\b(?:${BLOOD_KEYWORDS.split(" ").join("|")})\\b`, "y"), "k"],
  [new RegExp(`\\b(?:${BLOOD_SCALARS.split(" ").join("|")})\\b`, "y"), "t"],
  [/\.[A-Z]\w*/y, "a"],
  [/[A-Z]\w*/y, "t"],
  [/[a-z_]\w*(?=\s*\()/y, "f"],
  [/[A-Za-z_]\w*/y, null],
  [/->|=>|::|<<|>>|[{}()[\];,<>=:|&.+*/%-]/y, "p"],
];

const SHELL_RULES: [RegExp, Role | null][] = [
  [/#[^\n]*/y, "c"],
  [/"(?:\\.|[^"\\\n])*"?|'(?:[^'\\\n]|\\.)*'?/y, "s"],
  [/--?[a-zA-Z0-9_-]+/y, "a"],
  [/\b(?:marrow|blood|curl|irm|iex|brew|bun|npx|java|cd|cat|mkdir|export|set)\b/y, "k"],
  [/\b\d+(?:\.\d+)*\b/y, "n"],
  [/[|&;><=()]/y, "p"],
  [/[A-Za-z0-9_./:-]+/y, null],
];

const JSON_RULES: [RegExp, Role | null][] = [
  [/"(?:\\.|[^"\\\n])*"(?=\s*:)/y, "f"],
  [/"(?:\\.|[^"\\\n])*"/y, "s"],
  [/\b(?:true|false|null)\b/y, "k"],
  [/-?\b\d+(?:\.\d+)?\b/y, "n"],
  [/[{}[\]:,]/y, "p"],
];

const C_RULES: [RegExp, Role | null][] = [
  [/\/\/[^\n]*/y, "c"],
  [/"(?:\\.|[^"\\\n])*"?/y, "s"],
  [/\b(?:void|const|return|static|struct|typedef|extern|if|else|uint8_t|uint16_t|uint32_t|uint64_t|int32_t|int64_t|size_t|float|double|bool)\b/y, "k"],
  [/\b0x[\da-fA-F]+\b|\b\d+(?:\.\d+)?\b/y, "n"],
  [/[A-Z][A-Za-z0-9_]*/y, "t"],
  [/[a-z_]\w*(?=\s*\()/y, "f"],
  [/[A-Za-z_]\w*/y, null],
  [/->|[{}()[\];,<>=:|&.+*/%-]/y, "p"],
];

const escapeHtml = (s: string) =>
  s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

function runRules(code: string, rules: [RegExp, Role | null][]): string {
  const runs: { role: Role | null; text: string }[] = [];
  const push = (role: Role | null, text: string) => {
    const last = runs.at(-1);
    if (last && (last.role === role || (last.role && /^\s+$/.test(text)))) {
      last.text += text;
    } else {
      runs.push({ role, text });
    }
  };
  let i = 0;
  outer: while (i < code.length) {
    for (const [re, role] of rules) {
      re.lastIndex = i;
      const m = re.exec(code);
      if (m && m[0].length > 0) {
        push(role, m[0]);
        i += m[0].length;
        continue outer;
      }
    }
    push(null, code[i]!);
    i++;
  }
  return runs
    .map(({ role, text }) => {
      if (!role) return escapeHtml(text);
      const body = text.trimEnd();
      return `<span class="tk-${role}">${escapeHtml(body)}</span>${escapeHtml(text.slice(body.length))}`;
    })
    .join("");
}

export type CodeLang = "blood" | "shell" | "json" | "c" | "text";

export function highlightCode(code: string, lang: CodeLang = "blood"): string {
  switch (lang) {
    case "blood":
      return runRules(code, BLOOD_RULES);
    case "shell":
      return runRules(code, SHELL_RULES);
    case "json":
      return runRules(code, JSON_RULES);
    case "c":
      return runRules(code, C_RULES);
    default:
      return escapeHtml(code);
  }
}

export function highlightBlood(code: string): string {
  return runRules(code, BLOOD_RULES);
}
