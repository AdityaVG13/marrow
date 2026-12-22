import { createContext, useCallback, useContext, useEffect, useState, type ReactNode } from "react";

export type SweepMode = "wipe" | "diagonal" | "iris" | "curtain";
export type AccentId = "crimson" | "amber" | "indigo" | "bone";
export type DrawerTab = "packs" | "knobs" | "fx" | "mods";

export interface ShaderKnobs {
  exposure: number; // 0.7..1.4
  warmth: number;   // -20..25
  saturation: number; // 0.6..1.5
  contrast: number; // 0.8..1.35
}

interface SiteStore {
  leftLook: string;
  rightLook: string;
  setLeftLook: (id: string) => void;
  setRightLook: (id: string, withSweep?: boolean) => void;
  sweepMode: SweepMode;
  setSweepMode: (m: SweepMode) => void;
  sweepNonce: number;
  triggerSweep: (mode?: SweepMode) => void;
  knobs: ShaderKnobs;
  setKnob: <K extends keyof ShaderKnobs>(k: K, v: ShaderKnobs[K]) => void;
  resetKnobs: () => void;
  accent: AccentId;
  setAccent: (a: AccentId) => void;
  drawerOpen: boolean;
  setDrawerOpen: (open: boolean | ((v: boolean) => boolean)) => void;
  drawerTab: DrawerTab;
  setDrawerTab: (t: DrawerTab) => void;
  paletteOpen: boolean;
  setPaletteOpen: (open: boolean | ((v: boolean) => boolean)) => void;
  enabledMods: Record<string, boolean>;
  toggleMod: (id: string) => void;
  beats: number;
  bpm: number;
  pulseLogo: () => void;
  stageMode: "compare" | "video";
  setStageMode: (m: "compare" | "video") => void;
}

const DEFAULT_KNOBS: ShaderKnobs = {
  exposure: 1,
  warmth: 0,
  saturation: 1,
  contrast: 1,
};

const StoreCtx = createContext<SiteStore | null>(null);

export function StoreProvider({ children }: { children: ReactNode }) {
  const [leftLook, setLeftLook] = useState("vanilla");
  const [rightLook, setRightLookState] = useState("comp");
  const [sweepMode, setSweepMode] = useState<SweepMode>("wipe");
  const [sweepNonce, setSweepNonce] = useState(0);
  const [knobs, setKnobs] = useState<ShaderKnobs>(DEFAULT_KNOBS);
  const [accent, setAccent] = useState<AccentId>("crimson");
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [drawerTab, setDrawerTab] = useState<DrawerTab>("packs");
  const [paletteOpen, setPaletteOpen] = useState(false);
  const [stageMode, setStageMode] = useState<"compare" | "video">("compare");
  const [enabledMods, setEnabledMods] = useState<Record<string, boolean>>({
    bloodstream: true,
    vitals: true,
    optic: true,
    probe: true,
    siphon: true,
  });
  const [beats, setBeats] = useState(0);
  const [bpm, setBpm] = useState(72);
  const [beatTimes, setBeatTimes] = useState<number[]>([]);

  useEffect(() => {
    if (typeof document !== "undefined") {
      document.documentElement.dataset.accent = accent;
    }
  }, [accent]);

  const setRightLook = useCallback((id: string, withSweep = true) => {
    setRightLookState(id);
    setStageMode("compare");
    if (withSweep) setSweepNonce((n) => n + 1);
  }, []);

  const triggerSweep = useCallback((mode?: SweepMode) => {
    if (mode) setSweepMode(mode);
    setStageMode("compare");
    setSweepNonce((n) => n + 1);
  }, []);

  const setKnob = useCallback(<K extends keyof ShaderKnobs>(k: K, v: ShaderKnobs[K]) => {
    setKnobs((prev) => ({ ...prev, [k]: v }));
  }, []);

  const resetKnobs = useCallback(() => setKnobs(DEFAULT_KNOBS), []);

  const toggleMod = useCallback((id: string) => {
    setEnabledMods((prev) => ({ ...prev, [id]: !prev[id] }));
  }, []);

  const pulseLogo = useCallback(() => {
    const now = Date.now();
    setBeats((b) => b + 1);
    setBeatTimes((prev) => {
      const next = [...prev.filter((t) => now - t < 4000), now];
      if (next.length >= 2) {
        const span = (next[next.length - 1] - next[0]) / (next.length - 1);
        setBpm(Math.max(58, Math.min(220, Math.round(60000 / Math.max(250, span)))));
      } else {
        setBpm(72);
      }
      return next;
    });
    if (typeof window !== "undefined") {
      window.dispatchEvent(new CustomEvent("marrow:pulse"));
    }
  }, []);

  // Global keyboard shortcuts: B opens mini shader drawer, Cmd/Ctrl+K opens palette
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const typing =
        target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.tagName === "SELECT" ||
          target.isContentEditable);

      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setPaletteOpen((v) => !v);
        setDrawerOpen(false);
        return;
      }

      if (e.key === "Escape") {
        setPaletteOpen(false);
        setDrawerOpen(false);
        return;
      }

      if (!typing && !e.metaKey && !e.ctrlKey && !e.altKey && e.key.toLowerCase() === "b") {
        e.preventDefault();
        setDrawerOpen((v) => !v);
        setPaletteOpen(false);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  return (
    <StoreCtx.Provider
      value={{
        leftLook,
        rightLook,
        setLeftLook,
        setRightLook,
        sweepMode,
        setSweepMode,
        sweepNonce,
        triggerSweep,
        knobs,
        setKnob,
        resetKnobs,
        accent,
        setAccent,
        drawerOpen,
        setDrawerOpen,
        drawerTab,
        setDrawerTab,
        paletteOpen,
        setPaletteOpen,
        enabledMods,
        toggleMod,
        beats,
        bpm,
        pulseLogo,
        stageMode,
        setStageMode,
      }}
    >
      {children}
    </StoreCtx.Provider>
  );
}

export function useStore(): SiteStore {
  const ctx = useContext(StoreCtx);
  if (!ctx) throw new Error("useStore must be used inside StoreProvider");
  return ctx;
}

export function knobsToCssFilter(k: ShaderKnobs): string {
  const parts: string[] = [];
  if (Math.abs(k.exposure - 1) > 0.005) parts.push(`brightness(${k.exposure.toFixed(2)})`);
  if (Math.abs(k.contrast - 1) > 0.005) parts.push(`contrast(${k.contrast.toFixed(2)})`);
  if (Math.abs(k.saturation - 1) > 0.005) parts.push(`saturate(${k.saturation.toFixed(2)})`);
  if (k.warmth > 0.5) parts.push(`sepia(${(k.warmth / 100).toFixed(2)})`);
  else if (k.warmth < -0.5) parts.push(`hue-rotate(${k.warmth.toFixed(0)}deg)`);
  return parts.length ? parts.join(" ") : "none";
}
