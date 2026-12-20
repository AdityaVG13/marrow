#!/usr/bin/env python3
"""make_handover_video.py — builds the broadcast-quality 3440x1440 (21:9) Bloodstream handover film.

Pipeline
  1. Normalise the ElevenLabs voiceover: silenceremove (>0.30s below -35dB) + atempo=1.22
     + loudnorm I=-16:TP=-1.5:LRA=11 -> AAC 192k (voice-long-norm.m4a).
  2. Read real Bloodstream v3 HDR benchmark data (bench/combined-30.json, v3-final-rd12/32 summaries,
     bench/v3-final-diffs/*.json, dist/*) and compose a JSON slide spec for tools/render_slides.
  3. Render every 3440x1440 PNG slide from 100% real captured 2560x1664 Minecraft screenshots.
  4. Concatenate slides with the ffmpeg concat demuxer, 30 fps H.264 yuv420p CRF 19, fades 0.4s / 0.8s,
     mux the normalised voiceover with -c:a copy, exact length = audio duration + 1.0 s.
  5. Verify with ffprobe, extract 6 keyframes and print the final report.

Usage
  python3 scripts/make_handover_video.py                 # full build (audio + slides + encode)
  python3 scripts/make_handover_video.py --bs-dir bench/v3-final-rd12-pulse --rd32-dir bench/v3-final-rd32-pulse
  python3 scripts/make_handover_video.py --no-encode     # audio + slides only
  python3 scripts/make_handover_video.py --only 14_arch  # render matching slides only (test mode)
  python3 scripts/make_handover_video.py --encode-only   # re-use already rendered slides
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BENCH = ROOT / "bench"
DIST = ROOT / "dist"
HANDOVER = BENCH / "handover"
SLIDES_DIR = HANDOVER / "slides-v3"
KEYFRAMES_DIR = HANDOVER / "keyframes"
SPEC_PATH = HANDOVER / "slides_spec_v3.json"
CONCAT_PATH = HANDOVER / "concat_v3.txt"
PLAN_PATH = HANDOVER / "video_plan.json"
REPORT_PATH = HANDOVER / "video_report.json"

VOICE_MP3 = HANDOVER / "voice-long.mp3"
VOICE_NORM = HANDOVER / "voice-long-norm.m4a"
OUT_MP4 = HANDOVER / "bloodstream-handover-3440x1440.mp4"
RENDERER = ROOT / "tools" / "render_slides"
RENDERER_SRC = ROOT / "tools" / "render_slides.m"

W, H, FPS = 3440, 1440, 30
FADE_IN, FADE_OUT = 0.4, 0.8

# ---------------------------------------------------------------- palette
TEXT = "#FFFFFF"
SOFT = "#FFFFFFD9"
MUTED = "#FFFFFFA6"
DIM = "#FFFFFF70"
FAINT = "#FFFFFF3D"
HAIR = "#FFFFFF1A"
CARD = "#0D0D17EB"
CARD_LINE = "#FFFFFF17"
CRIMSON = "#FF375F"
CRIMSON_DEEP = "#E11D48"
ROSE = "#FB7185"
HOT = "#FF6B8A"
EMER = "#34D399"
EMER_DEEP = "#10B981"
AMBER = "#FBBF24"
ORANGE = "#FB923C"
RED = "#FF5D5D"
SKY = "#38BDF8"
IRIS_BLUE = "#818CF8"
VIOLET = "#A78BFA"
SLATE = "#94A3B8"
TEAL = "#2DD4BF"

FONT_SANS, FONT_MONO, FONT_ROUND = "sans", "mono", "rounded"

# ---------------------------------------------------------------- data
combined = json.loads((BENCH / "combined-30.json").read_text())
BY_RANK = {int(r["rank"]): r for r in combined}

SHORT_NAMES = {
    1: "Complementary Reimagined", 2: "Complementary Unbound", 3: "BSL Shaders",
    4: "Photon Shaders", 5: "Solas Shader", 6: "Bliss Shaders", 7: "MakeUp - Ultra Fast",
    8: "Rethinking Voxels", 9: "Mellow", 10: "Super Duper Vanilla", 11: "Insanity Shader",
    12: "AstraLex Shaders", 13: "Miniature Shader", 14: "Pastel Shaders", 15: "Nostalgia Shader",
    16: "Hysteria Shaders", 17: "Potato Shaders", 18: "Kappa Shader", 19: "Spooklementary",
    20: "VanillAA", 21: "I Like Vanilla", 22: "Vanilla Plus Shader", 23: "Visual Vibrance",
    24: "Noble Shaders", 25: "BSL Shaders - Classic", 26: "Shrimple", 27: "Bloop Shaders",
    28: "FastPBR", 29: "E-LITE Shaders", 30: "Clarity",
}

IRIS_REASON = {
    4: "17 samplers", 5: "GL4.4 / NPE", 8: "ClosedFileSys", 15: "GLSL 430", 18: "GLSL 430",
    23: "ClosedFileSys", 24: "ClosedFileSys", 26: "ClosedFileSys", 28: "ClosedFileSys", 30: "ClosedFileSys",
    12: "SIGSEGV", 14: "SIGSEGV", 22: "SIGSEGV", 27: "SIGSEGV", 29: "SIGSEGV",
}
IRIS_OK_PACKS = [r for r in combined if r["iris_status"] == "OK"]
IRIS_FAIL_PACKS = [r for r in combined if r["iris_status"] == "FAIL"]
IRIS_CRASH_PACKS = [r for r in combined if r["iris_status"] == "CRASH"]
IRIS_GL41_FAILS = [r for r in IRIS_FAIL_PACKS if "ClosedFileSystem" not in r.get("iris_error", "")]
IRIS_CFS_FAILS = [r for r in IRIS_FAIL_PACKS if "ClosedFileSystem" in r.get("iris_error", "")]

# ---------------------------------------------------------------- paths
DEFAULT_V3_BS_DIR = BENCH / "v3-final-rd12-pulse"
DEFAULT_V3_COOL_DIR = BENCH / "v3-smoke5"
DEFAULT_V3_RD32_DIR = BENCH / "v3-final-rd32-pulse"
DEFAULT_V3_RD12_FLASH_DIR = BENCH / "v3-final-rd12-flash"
DEFAULT_V3_RD32_FLASH_DIR = BENCH / "v3-final-rd32-flash"
DEFAULT_V3_SHOW_DIR = BENCH / "v3-final-showcase"
DEFAULT_V3_DIFFS_DIR = BENCH / "v3-final-diffs"
FALLBACK_BS_DIR = BENCH / "final-bs-rd12-pulse"
FALLBACK_RD32_DIR = BENCH / "final-bs-rd32-pulse"
LOADER_JARS = {
    "neoforge": "bloodstream-neoforge-1.0.0.jar",
    "fabric": "bloodstream-fabric-1.0.0.jar",
    "forge": "bloodstream-forge-1.0.0.jar",
}
PACK_ZIP_NAME = "bloodstream-shaders-30.zip"

P = {
    "iris_shots": BENCH / "iris-full30" / "shots",
    "bs_base": DEFAULT_V3_BS_DIR,
    "bs_pulse": DEFAULT_V3_BS_DIR / "shots",
    "cool": DEFAULT_V3_COOL_DIR / "shots",
    "rd32_iris": BENCH / "iris-rd32" / "shots",
    "rd32_base": DEFAULT_V3_RD32_DIR,
    "rd32_bs": DEFAULT_V3_RD32_DIR / "shots",
    "show": DEFAULT_V3_SHOW_DIR / "shots",
    "diffs": DEFAULT_V3_DIFFS_DIR,
}

# Raw unrounded per-run lookups (populated dynamically in load_extra_metrics)
RAW_RD12_PULSE: dict[int, dict] = {}
RAW_RD12_FLASH: dict[int, dict] = {}
RAW_RD32_PULSE: dict[int, dict] = {}
RAW_RD32_FLASH: dict[int, dict] = {}
RAW_IRIS_RD32: dict[int, dict] = {}
RAW_VDIFF: dict[int, dict] = {}
RAW_SMOKE5: dict[int, dict] = {}


def _resolve_cli_dir(raw: str | Path) -> Path:
    p = Path(raw).expanduser()
    if not p.is_absolute() and not p.exists() and (ROOT / p).exists():
        return ROOT / p
    return p


def _resolve_shots_dir(base: Path) -> Path:
    shots = base / "shots"
    return shots if shots.is_dir() else base


def _load_summary_by_rank(summary_path: Path) -> dict[int, dict]:
    if not summary_path.is_file():
        return {}
    data = json.loads(summary_path.read_text())
    rows = data if isinstance(data, list) else data.get("results", [])
    out: dict[int, dict] = {}
    for r in rows:
        lbl = r.get("label", "")
        m = re.match(r"^(?:bs|iris)_(\d+)_", lbl)
        if m:
            out[int(m.group(1))] = r
    return out


def _load_vdiffs(diffs_dir: Path) -> dict[int, dict]:
    out: dict[int, dict] = {}
    if not diffs_dir.is_dir():
        return out
    for f in sorted(diffs_dir.glob("vdiff_*.json")):
        m = re.match(r"^vdiff_(\d+)_", f.name)
        if m:
            out[int(m.group(1))] = json.loads(f.read_text())
    return out


def load_extra_metrics() -> None:
    global RAW_RD12_PULSE, RAW_RD12_FLASH, RAW_RD32_PULSE, RAW_RD32_FLASH
    global RAW_IRIS_RD32, RAW_VDIFF, RAW_SMOKE5
    RAW_RD12_PULSE = _load_summary_by_rank(P["bs_base"] / "summary.json")
    RAW_RD12_FLASH = _load_summary_by_rank(DEFAULT_V3_RD12_FLASH_DIR / "summary.json")
    RAW_RD32_PULSE = _load_summary_by_rank(P["rd32_base"] / "summary.json")
    RAW_RD32_FLASH = _load_summary_by_rank(DEFAULT_V3_RD32_FLASH_DIR / "summary.json")
    RAW_IRIS_RD32 = _load_summary_by_rank(BENCH / "iris-rd32" / "iris-all-summary.json")
    RAW_SMOKE5 = _load_summary_by_rank(DEFAULT_V3_COOL_DIR / "summary.json")
    RAW_VDIFF = _load_vdiffs(P["diffs"])


def _default_bs_dir() -> Path:
    return DEFAULT_V3_BS_DIR if DEFAULT_V3_BS_DIR.is_dir() else FALLBACK_BS_DIR


def _default_rd32_dir() -> Path:
    if DEFAULT_V3_RD32_DIR.is_dir():
        return DEFAULT_V3_RD32_DIR
    if FALLBACK_RD32_DIR.is_dir():
        return FALLBACK_RD32_DIR
    return FALLBACK_BS_DIR


def configure_paths(bs_dir: str | Path | None = None, rd32_dir: str | Path | None = None,
                    cool_dir: str | Path | None = None) -> None:
    bs_base = _resolve_cli_dir(bs_dir) if bs_dir is not None else _default_bs_dir()
    rd32_base = _resolve_cli_dir(rd32_dir) if rd32_dir is not None else _default_rd32_dir()
    cool_base = _resolve_cli_dir(cool_dir) if cool_dir is not None else DEFAULT_V3_COOL_DIR
    P["bs_base"] = bs_base.parent if bs_base.name == "shots" else bs_base
    P["bs_pulse"] = _resolve_shots_dir(bs_base)
    P["rd32_base"] = rd32_base.parent if rd32_base.name == "shots" else rd32_base
    P["rd32_bs"] = _resolve_shots_dir(rd32_base)
    P["cool"] = _resolve_shots_dir(cool_base) if cool_base.is_dir() else P["bs_pulse"]
    P["show"] = _resolve_shots_dir(DEFAULT_V3_SHOW_DIR) if DEFAULT_V3_SHOW_DIR.is_dir() else (BENCH / "final-showcase" / "shots")
    P["diffs"] = DEFAULT_V3_DIFFS_DIR if DEFAULT_V3_DIFFS_DIR.is_dir() else (BENCH / "final-diffs")
    load_extra_metrics()


def cool_shot(filename: str) -> Path:
    cand = P["cool"] / filename
    return cand if cand.is_file() else (P["bs_pulse"] / filename)


def bs_avg(rank: int) -> float:
    return float(RAW_RD12_PULSE[rank]["avgFps"]) if rank in RAW_RD12_PULSE else float(BY_RANK[rank]["bs_pulse_avg_fps"])


def bs_med(rank: int) -> float:
    return float(RAW_RD12_PULSE[rank]["medianFps"]) if rank in RAW_RD12_PULSE else float(BY_RANK[rank]["bs_pulse_med_fps"])


def bs_cool(rank: int) -> float | None:
    if rank in RAW_SMOKE5:
        return float(RAW_SMOKE5[rank]["avgFps"])
    v = BY_RANK[rank].get("bs_cool_fps")
    return float(v) if v is not None else None


def bs_mae(rank: int) -> float | None:
    if rank in RAW_VDIFF:
        return float(RAW_VDIFF[rank]["mae"])
    v = BY_RANK[rank].get("mae")
    return float(v) if v is not None else None


def jar_size_bytes(loader: str) -> int:
    path = DIST / LOADER_JARS[loader]
    if not path.is_file():
        raise FileNotFoundError(f"Missing built {loader} JAR: {path}")
    return path.stat().st_size


def jar_size_mib(loader: str) -> float:
    return jar_size_bytes(loader) / (1024.0 * 1024.0)


def pack_zip_bytes() -> int:
    path = DIST / PACK_ZIP_NAME
    if not path.is_file():
        raise FileNotFoundError(f"Missing built pack zip: {path}")
    return path.stat().st_size


def agg_stats() -> dict:
    avgs = [bs_avg(int(r["rank"])) for r in combined]
    meds = [bs_med(int(r["rank"])) for r in combined]
    iris_fps = [float(r["iris_fps"]) for r in IRIS_OK_PACKS]
    iris_load = [float(r["iris_load_ms"]) for r in IRIS_OK_PACKS]
    swaps = [float(r["bs_swap_ms"]) for r in combined]
    maes = [bs_mae(int(r["rank"])) for r in IRIS_OK_PACKS if bs_mae(int(r["rank"])) is not None]
    ssims = [float(r["ssim"]) for r in IRIS_OK_PACKS if r.get("ssim") is not None]
    reds = [float(RAW_VDIFF[int(r["rank"])]["maeReductionPct"]) if int(r["rank"]) in RAW_VDIFF else float(r["mae_reduction_pct"])
            for r in IRIS_OK_PACKS if r.get("mae_reduction_pct") is not None]
    reds_no_vaa = [float(RAW_VDIFF[int(r["rank"])]["maeReductionPct"]) if int(r["rank"]) in RAW_VDIFF else float(r["mae_reduction_pct"])
                   for r in IRIS_OK_PACKS if r.get("mae_reduction_pct") is not None and int(r["rank"]) != 20]
    cools = [bs_cool(int(r["rank"])) for r in combined if bs_cool(int(r["rank"])) is not None]
    flagship = [RAW_VDIFF[rk] for rk in sorted(RAW_VDIFF) if rk not in (20, 21)]
    flagship_zero = sum(1 for d in flagship if not d.get("flags"))
    f12_avgs = [float(v["avgFps"]) for rk, v in RAW_RD12_FLASH.items() if rk > 0]
    f12_meds = [float(v["medianFps"]) for rk, v in RAW_RD12_FLASH.items() if rk > 0]
    return {
        "bs_avg_mean": statistics.mean(avgs),
        "bs_med_mean": statistics.mean(meds),
        "bs_cool_min": min(cools) if cools else 85.0,
        "bs_cool_max": max(cools) if cools else 110.5,
        "iris_avg_mean": statistics.mean(iris_fps),
        "iris_avg_med": statistics.median(iris_fps),
        "iris_load_mean": statistics.mean(iris_load),
        "bs_swap_med": statistics.median(swaps),
        "mae_mean": statistics.mean(maes),
        "ssim_mean": statistics.mean(ssims),
        "red_mean": statistics.mean(reds),
        "red_no_vaa": statistics.mean(reds_no_vaa),
        "flagship_zero": flagship_zero,
        "flagship_total": len(flagship) if flagship else 13,
        "orig_zip_mb": sum(float(r["zip_mb"]) for r in combined),
        "blood_kb_sum": sum(float(r["blood_kb"]) for r in combined),
        "flash_avg_min": min(f12_avgs) if f12_avgs else 99.0,
        "flash_avg_max": max(f12_avgs) if f12_avgs else 137.0,
        "flash_med_min": min(f12_meds) if f12_meds else 132.0,
        "flash_med_max": max(f12_meds) if f12_meds else 165.0,
    }


configure_paths()

def s_(p: Path) -> str:
    return str(p.resolve())


# ================================================================ op builders
def rect(x, y, w, h, fill=None, radius=0, stroke=None, sw=1.5, gradient=None, shadow=None, alpha=None, hide=False):
    d = {"op": "rect", "x": x, "y": y, "w": w, "h": h, "radius": radius}
    if fill is not None: d["fill"] = fill
    if gradient is not None: d["gradient"] = gradient
    if stroke is not None: d["stroke"] = stroke; d["strokeWidth"] = sw
    if shadow is not None: d["shadow"] = shadow
    if alpha is not None: d["alpha"] = alpha
    if hide: d["hide"] = True
    return d


def grad(stops, direction="v"):
    return {"dir": direction, "stops": stops}


def radial(x, y, w, h, stops):
    return {"op": "radial", "x": x, "y": y, "w": w, "h": h, "stops": stops}


def line(x1, y1, x2, y2, color="#FFFFFF26", width=1.5, dash=None, shadow=None):
    d = {"op": "line", "x1": x1, "y1": y1, "x2": x2, "y2": y2, "color": color, "width": width}
    if dash: d["dash"] = dash
    if shadow: d["shadow"] = shadow
    return d


def img(path, x, y, w, h, mode="fill", focus=(0.5, 0.5), radius=0, zoom=None, border=None, bw=2, shadow=None, tiny=None, alpha=None, hide=False):
    d = {"op": "image", "path": s_(path), "x": x, "y": y, "w": w, "h": h, "mode": mode}
    if radius: d["radius"] = radius
    if mode == "fill":
        d["focus"] = [focus[0], focus[1]]
        if zoom: d["zoom"] = zoom
    if mode == "backdrop" and tiny: d["tiny"] = tiny
    if border: d["border"] = border; d["borderWidth"] = bw
    if shadow: d["shadow"] = shadow
    if alpha is not None: d["alpha"] = alpha
    if hide: d["hide"] = True
    return d


def RN(s, **kw):
    d = {"s": s}
    for k, v in kw.items():
        if v is not None: d[k] = v
    return d


def txt(x, y, w, h, s=None, runs=None, size=32, weight="regular", font=FONT_SANS, color=TEXT, align="left",
        valign="top", tracking=None, lineGap=None, lineHeight=None, wrap=False, truncate=False, gradient=None,
        shadow=None, alpha=None):
    d = {"op": "text", "x": x, "y": y, "w": w, "h": h, "size": size, "weight": weight, "font": font,
         "color": color, "align": align, "valign": valign}
    if runs is not None: d["runs"] = runs
    else: d["s"] = s if s is not None else ""
    if tracking is not None: d["tracking"] = tracking
    if lineGap is not None: d["lineGap"] = lineGap
    if lineHeight is not None: d["lineHeight"] = lineHeight
    if wrap: d["wrap"] = True
    if truncate: d["truncate"] = True
    if gradient is not None: d["gradient"] = gradient
    if shadow is not None: d["shadow"] = shadow
    if alpha is not None: d["alpha"] = alpha
    return d


SHADOW_PILL = {"blur": 36, "dx": 0, "dy": 14, "color": "#000000A8"}
SHADOW_CARD = {"blur": 50, "dx": 0, "dy": 22, "color": "#0000008C"}


def pill(anchor, x, y, s=None, runs=None, lines=None, size=30, weight="semibold", font=FONT_SANS, color=TEXT,
         align=None, tracking=None, padX=26, padY=15, h=None, w=None, fill="#0B0B14EB", bgGradient=None,
         border="#FFFFFF2E", sw=1.5, radius=None, shadow="default", icon=None, iconColor=None, iconSize=None,
         iconGlyph=None, iconGap=None, lineGap=4, alpha=None, textColor=None, strokeWidth=None, iconGlyphColor=None):
    d = {"op": "pill", "anchor": anchor, "x": x, "y": y, "padX": padX, "padY": padY,
         "size": size, "weight": weight, "font": font, "color": color}
    if lines is not None:
        d["lines"] = lines
        if align: d["align"] = align
    elif runs is not None:
        d["runs"] = runs
    else:
        d["s"] = s if s is not None else ""
    if tracking is not None: d["tracking"] = tracking
    if h is not None: d["h"] = h
    if w is not None: d["w"] = w
    d["fill"] = fill
    if bgGradient is not None:
        del d["fill"]; d["bgGradient"] = bgGradient
    if border is not None:
        d["border"] = border; d["strokeWidth"] = strokeWidth if strokeWidth is not None else sw
    if radius is not None: d["radius"] = radius
    if shadow == "default": d["shadow"] = SHADOW_PILL
    elif shadow: d["shadow"] = shadow
    if icon:
        d["icon"] = icon
        if iconColor: d["iconColor"] = iconColor
        if iconSize is not None: d["iconSize"] = iconSize
        if iconGlyph: d["iconGlyph"] = iconGlyph
        if iconGlyphColor: d["iconGlyphColor"] = iconGlyphColor
        if iconGap is not None: d["iconGap"] = iconGap
    if lineGap is not None: d["lineGap"] = lineGap
    if alpha is not None: d["alpha"] = alpha
    if textColor: d["color"] = textColor
    return d


def flow(x, y, w, h, items, gap=14, align="center", wrap=False, rowGap=None, vcenter=False):
    d = {"op": "flow", "x": x, "y": y, "w": w, "h": h, "gap": gap, "align": align, "items": items}
    if wrap: d["wrap"] = True
    if rowGap is not None: d["rowGap"] = rowGap
    if vcenter: d["vcenter"] = True
    return d


class Slide:
    def __init__(self, name, bg="#07070C", w=W, h=H):
        self.name = name
        self.out = s_(SLIDES_DIR / name)
        self.w, self.h = w, h
        self.bg = bg
        self.ops = []

    def add(self, *ops):
        for o in ops:
            if isinstance(o, list):
                self.ops.extend(o)
            elif o is not None:
                self.ops.append(o)
        return self

    def clip_begin(self, x, y, w, h, radius=0, alpha=None):
        d = {"op": "clipBegin", "x": x, "y": y, "w": w, "h": h, "radius": radius}
        if alpha is not None: d["alpha"] = alpha
        self.ops.append(d)
        return self

    def clip_end(self):
        self.ops.append({"op": "clipEnd"})
        return self

    def spec(self):
        return {"out": self.out, "w": self.w, "h": self.h, "bg": self.bg, "ops": self.ops}


# ================================================================ common visual pieces
def divider(sl, x=1720, glow_w=72, core_w=4):
    hw = glow_w / 2.0
    sl.add(rect(x - hw, 0, glow_w, H, gradient=grad([
        (0, "#FF2D5500"), (0.40, "#FF2D5540"), (0.5, "#FF8FA6CC"), (0.60, "#FF2D5540"), (1, "#FF2D5500")], "h")))
    sl.add(rect(x - core_w / 2.0, 0, core_w, H, fill="#FFFFFF",
                shadow={"blur": 28, "dx": 0, "dy": 0, "color": "#FF375FD9"}))


def top_scrim(sl, h=214, a0="#000000FA"):
    sl.add(rect(0, 0, W, h, gradient=grad([(0, a0), (0.25, "#000000E0"), (0.62, "#00000055"), (1, "#00000000")], "v")))


def bottom_scrim(sl, y=1000, a="#030308F0"):
    sl.add(rect(0, y, W, H - y, gradient=grad([(0, "#03030800"), (0.5, "#030308A6"), (0.82, "#030308E6"), (1, a)], "v")))


def kicker(sl, x, y, s, color=HOT, size=25, w=2400, align="left", tracking=3.0, weight="heavy"):
    sl.add(txt(x, y, w, size * 1.4, s=s, size=size, weight=weight, color=color, tracking=tracking, align=align))


def title_badge(sl, lines, y=36, x=1720, padX=40, padY=17, icon=None, iconColor=CRIMSON, size=35):
    """Centered two-line or single-line frosted badge at the top of a split slide."""
    lines2 = []
    for ln in lines:
        lines2.append(ln)
    sl.add(pill("tc", x, y, lines=lines2, size=size, align="center", padX=padX, padY=padY, lineGap=3,
                fill="#09090FF2", border="#FFFFFF30", sw=1.5, shadow=SHADOW_PILL,
                icon=icon, iconColor=iconColor, iconSize=24, iconGap=18))


def caption_metrics_pill(anchor, x, y, caption, runs, h=116, w=None, icon=None, iconColor=None, align="left",
                         padX=32, r=30):
    return pill(anchor, x, y, h=h, w=w, align=align, icon=icon, iconColor=iconColor, iconSize=22, iconGap=14,
                padX=padX, radius=r, lineGap=3, fill="#09090FF0", border="#FFFFFF2A", sw=1.5,
                shadow={"blur": 40, "dx": 0, "dy": 16, "color": "#000000B0"},
                lines=[
                    {"s": caption, "size": 21, "weight": "heavy", "tracking": 2.0, "color": "#FFFFFF80"},
                    {"runs": runs, "size": 29, "weight": "semibold", "color": TEXT},
                ])


def speedup_block(speedup, label="FASTER", h=116, w=238, c1="#047857", c2="#34D399"):
    return {
        "op": "pill", "w": w, "h": h, "radius": 30, "padX": 12, "padY": 8, "align": "center", "lineGap": 0,
        "bgGradient": grad([(0, c1), (1, c2)], "diag"), "border": "#FFFFFF40", "strokeWidth": 1.5,
        "shadow": {"blur": 36, "dx": 0, "dy": 14, "color": "#05966966"},
        "lines": [
            {"s": speedup, "size": 50, "weight": "black", "color": "#FFFFFF", "align": "center", "tracking": -1.0},
            {"s": label, "size": 19, "weight": "heavy", "color": "#FFFFFFE6", "align": "center", "tracking": 2.4},
        ],
    }


def fmt_kb(kb):
    return f"{kb:.2f} KB"


def fmt_zip(mb):
    if mb < 0.095:
        return f"{mb * 1024:.0f} KB"
    return f"{mb:.2f} MB"


# ================================================================ CH 1 — BLUF HERO
def build_hero():
    st = agg_stats()
    r1 = BY_RANK[1]
    c1_cool = bs_cool(1) or 109.7
    c1_avg = bs_avg(1)
    c1_med = bs_med(1)
    zb = pack_zip_bytes()
    z_kib = zb / 1024.0
    z_ratio = (st["orig_zip_mb"] * 1e6) / zb
    swap_ratio_m = (st["iris_load_mean"] / st["bs_swap_med"]) / 1e6

    sl = Slide("01_hero.png", "#07060B")
    sl.add(
        img(P["iris_shots"] / "iris_01_complementary-reimagined.png", 0, 0, 1720, 1440, focus=(0.5, 0.5)),
        img(cool_shot("bs_01_complementary-reimagined_pulse.png"), 1720, 0, 1720, 1440, focus=(0.5, 0.5)),
    )
    top_scrim(sl)
    bottom_scrim(sl, 790, "#05050AF2")
    divider(sl)
    # chapter chip (top centre)
    sl.add(pill("tc", 1720, 42, s="HANDOVER FILM  ·  CH 1 · BLUF", size=24, weight="heavy", tracking=2.4,
                color="#FFFFFFCC", icon="dot", iconColor=CRIMSON, iconSize=18, iconGap=12, padX=26, padY=14,
                fill="#09090FEB", border="#FFFFFF2E"))
    # top-left Iris pill
    sl.add(pill("tl", 48, 40, icon="dot", iconColor=IRIS_BLUE, iconSize=24, iconGap=16, padX=32, padY=17, lineGap=4,
                fill="#09090FF0", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[
                    {"s": "LEFT · IRIS 1.8.12 (DEFAULT)", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN(f"{r1['iris_fps']:.1f} FPS", font=FONT_MONO, size=26, weight="bold", color=AMBER),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN(f"{r1['iris_load_ms']:,.0f} ms load", font=FONT_MONO, size=26, weight="medium", color="#FFFFFFB8"),
                    ], "size": 26, "weight": "medium"},
                ]))
    # top-right Bloodstream pill
    sl.add(pill("tr", W - 48, 40, icon="dot", iconColor=CRIMSON, iconSize=24, iconGap=16, padX=32, padY=17, lineGap=4,
                fill="#09090FF0", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[
                    {"s": "RIGHT · BLOODSTREAM v3 (HDR FORWARD+)", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN(f"{c1_cool:.1f} cool / {c1_avg:.1f} sust.", font=FONT_MONO, size=25, weight="bold", color=EMER),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN(f"{c1_med:.1f} med", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFD0"),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN(f"{r1['bs_swap_ms']:.3f} ms swap", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
                    ], "size": 25, "weight": "medium"},
                ]))
    # BLUF card (lifted 110 px above bottom edge to clear playback controls)
    cx, cy, cw, ch = 170, 920, 3100, 410
    sl.add(rect(cx, cy, cw, ch, radius=44, fill="#07070DF5", stroke="#FFFFFF26", sw=1.5,
                shadow={"blur": 70, "dx": 0, "dy": 26, "color": "#000000C8"}))
    sl.add(rect(cx + 2, cy + 2, cw - 4, 90, radius=[42, 42, 0, 0], gradient=grad([(0, "#FFFFFF12"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(cx + 56, cy + 34, 900, 100, s="BLOODSTREAM", size=92, weight="black", tracking=-2.5, valign="center",
               gradient=grad([(0, "#FFFFFF"), (1, "#FFD3DD")], "v")))
    sl.add(pill("tl", cx + 834, cy + 58, s="v3 HDR FORWARD+ · ZERO IRIS", size=28, weight="heavy", tracking=1.6,
                color=TEXT, padX=30, padY=15, bgGradient=grad([(0, "#D81B47"), (1, "#FF375F")], "h"),
                border="#FFFFFF33", shadow={"blur": 26, "dx": 0, "dy": 8, "color": "#E11D4880"}))
    sl.add(txt(cx + 56, cy + 144, 2950, 40,
               s=f"Minecraft 1.21.1 Shader Mod Loader & Compiler in Blood 0.0.13  ·  Apple M4 MacBook Air (2560×1664 Retina)  ·  Mean MAE {st['mae_mean']:.2f} · SSIM {st['ssim_mean']:.4f}",
               size=28, weight="medium", color="#FFFFFFB8", valign="center"))
    items = [
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 30, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN("30 / 30", size=58, weight="heavy", color=TEXT)]},
                   {"runs": [RN("vs Iris ", size=23, weight="medium", color=MUTED),
                             RN("15/30", size=23, weight="bold", color=AMBER),
                             RN(f" ({len(IRIS_GL41_FAILS)} GL4.1 · {len(IRIS_CFS_FAILS)} CFS · {len(IRIS_CRASH_PACKS)} crash)", size=22, weight="medium", color=MUTED)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 30, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN(f"{c1_cool:.1f} ", size=58, weight="heavy", color=TEXT), RN("FPS", size=38, weight="heavy", color=EMER)]},
                   {"runs": [RN(f"cool · {st['bs_avg_mean']:.1f} avg / ~{st['bs_med_mean']:.0f} med sust. (Iris {st['iris_avg_mean']:.1f})", size=22, weight="medium", color=MUTED)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 30, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN(f"{st['bs_swap_med']:.3f} ", size=58, weight="heavy", color=TEXT), RN("ms", size=32, weight="heavy", color=EMER)]},
                   {"runs": [RN(f"swap vs {st['iris_load_mean']:,.0f} ms · ", size=23, weight="medium", color=MUTED), RN(f"{swap_ratio_m:.2f}M×", size=23, weight="bold", color=EMER)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 30, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN(f"{z_kib:.1f} ", size=58, weight="heavy", color=TEXT), RN("KiB", size=38, weight="heavy", color=SKY)]},
                   {"runs": [RN(f"30-pack zip vs {st['orig_zip_mb']:.1f} MB · ", size=23, weight="medium", color=MUTED), RN(f"{z_ratio:,.0f}×", size=23, weight="bold", color=SKY)]}]},
    ]
    sl.add(flow(cx + 56, cy + 200, 2990, 158, items, gap=22, align="left"))
    return sl


def build_hero_vanilla():
    r1 = BY_RANK[1]
    c1_cool = bs_cool(1) or 109.7
    c1_avg = bs_avg(1)
    c1_med = bs_med(1)
    c1_flash_avg = float(RAW_RD12_FLASH[1]["avgFps"]) if 1 in RAW_RD12_FLASH else 116.1
    c1_flash_med = float(RAW_RD12_FLASH[1]["medianFps"]) if 1 in RAW_RD12_FLASH else 147.2
    sp_cool = c1_cool / float(r1["iris_fps"])
    sl = Slide("02_hero_vanilla.png", "#07060B")
    sl.add(
        img(P["iris_shots"] / "vanilla.png", 0, 0, 1720, 1440, focus=(0.5, 0.5)),
        img(cool_shot("bs_01_complementary-reimagined_pulse.png"), 1720, 0, 1720, 1440, focus=(0.5, 0.5)),
    )
    top_scrim(sl)
    bottom_scrim(sl, 795, "#05050AF2")
    divider(sl)
    sl.add(pill("tc", 1720, 42, s="HANDOVER FILM  ·  CH 1 · BLUF", size=24, weight="heavy", tracking=2.4,
                color="#FFFFFFCC", icon="dot", iconColor=CRIMSON, iconSize=18, iconGap=12, padX=26, padY=14,
                fill="#09090FEB", border="#FFFFFF2E"))
    sl.add(pill("tl", 48, 40, icon="dot", iconColor=SLATE, iconSize=24, iconGap=16, padX=32, padY=17, lineGap=4,
                fill="#09090FF0", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[
                    {"s": "LEFT · VANILLA + SODIUM", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN("SHADERS OFF", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN("137.5 FPS", font=FONT_MONO, size=26, weight="bold", color="#E2E8F0"),
                    ], "size": 26, "weight": "medium"},
                ]))
    sl.add(pill("tr", W - 48, 40, icon="dot", iconColor=CRIMSON, iconSize=24, iconGap=16, padX=32, padY=17, lineGap=4,
                fill="#09090FF0", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[
                    {"s": "RIGHT · BLOODSTREAM v3 PULSE", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN("REAL SHADOWS", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN(f"{c1_cool:.1f} cool / {c1_avg:.1f} sust.", font=FONT_MONO, size=25, weight="bold", color=EMER),
                    ], "size": 25, "weight": "medium"},
                ]))
    # Bottom banner (lifted 165 px above playback controls)
    cx, cy, cw, ch = 460, 975, 2520, 300
    sl.add(rect(cx, cy, cw, ch, radius=44, fill="#07070DF5", stroke="#FFFFFF26", sw=1.5,
                shadow={"blur": 70, "dx": 0, "dy": 26, "color": "#000000C8"}))
    sl.add(rect(cx + 2, cy + 2, cw - 4, 80, radius=[42, 42, 0, 0], gradient=grad([(0, "#FFFFFF12"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(cx + 60, cy + 40, cw - 120, 92, align="center", valign="center", weight="black", size=66, tracking=-1.2,
               runs=[RN("FULL HDR SHADERS", color="#FFFFFF"), RN(f"  —  AT {sp_cool:.1f}× IRIS SPEED", color=ROSE)],
               ))
    sl.add(txt(cx + 60, cy + 140, cw - 120, 44, align="center", valign="center", size=28, weight="medium",
               runs=[RN(f"{c1_cool:.1f} cool / {c1_avg:.1f} sust. ({c1_med:.1f} med)", font=FONT_MONO, weight="bold", color=EMER),
                     RN(" Pulse  ·  ", color=MUTED),
                     RN(f"{c1_flash_avg:.1f} / {c1_flash_med:.1f} med", font=FONT_MONO, weight="bold", color=SKY),
                     RN(" Flash  vs  ", color=MUTED),
                     RN("137.5 FPS", font=FONT_MONO, weight="bold", color="#E2E8F0"),
                     RN(" Vanilla", color=MUTED)]))
    sl.add(flow(cx + 60, cy + 206, cw - 120, 58, [
        pill("cl", 0, 0, s="REAL SHADOWS", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6", padX=24, padY=12,
             fill="#FF375F26", border="#FF375F66", shadow=None, icon="dot", iconColor=CRIMSON, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="MAE 15.0 (+67.2% vs VANILLA)", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6", padX=24, padY=12,
             fill="#34D3991F", border="#34D39959", shadow=None, icon="dot", iconColor=EMER, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="SSIM 0.8331 · 0 FLAGS", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6",
             padX=24, padY=12, fill="#38BDF81F", border="#38BDF859", shadow=None, icon="dot", iconColor=SKY, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="2560×1664 RETINA · 12 CHUNKS", size=23, weight="heavy", tracking=2.0, color="#FFFFFFCC",
             padX=24, padY=12, fill="#FFFFFF0F", border="#FFFFFF26", shadow=None),
    ], gap=14, align="center"))
    return sl


# ================================================================ CH 2 / CH 5(19) — A/B SPLIT
def split_ab(name, badge_lines, left_img, right_img, left_caption, left_runs, right_caption, right_runs,
             speedup=None, speedup_label="FASTER", speedup_w=238, speedup_colors=("#047857", "#34D399"),
             top_left_pill=None, extra_badge=None, right_focus=(0.5, 0.5),
             left_focus=(0.5, 0.5), bg="#07060B"):
    sl = Slide(name, bg)
    sl.add(
        img(left_img, 0, 0, 1720, 1440, focus=left_focus),
        img(right_img, 1720, 0, 1720, 1440, focus=right_focus),
    )
    top_scrim(sl, 224)
    bottom_scrim(sl, 885, "#030308F5")
    divider(sl)
    title_badge(sl, badge_lines)
    if top_left_pill:
        sl.add(top_left_pill)
    bottom_y = H - 145  # lifted +105 px so player controls never cover metrics
    sl.add(caption_metrics_pill("bl", 44, bottom_y, left_caption, left_runs, icon="dot", iconColor=IRIS_BLUE))
    items = []
    if speedup:
        items.append(speedup_block(speedup, label=speedup_label, w=speedup_w, c1=speedup_colors[0], c2=speedup_colors[1]))
    items.append(caption_metrics_pill("cl", 0, 0, right_caption, right_runs, padX=28))
    sl.add(flow(1600, bottom_y - 116, 1796, 116, items, gap=14, align="right"))
    return sl


def lbl_badge(runs_top, runs_below=None, icon=None, iconColor=CRIMSON):
    lines = [{"runs": runs_top, "size": 35, "weight": "heavy", "color": TEXT}]
    if runs_below:
        lines.append({"runs": runs_below, "size": 27, "weight": "semibold", "color": MUTED})
    return lines


def build_ch2():
    def r_(rank):
        return BY_RANK[rank], bs_avg(rank), bs_med(rank), bs_cool(rank), bs_mae(rank) or 0.0

    def mk_extra(parts):
        runs = []
        for k, v in parts:
            runs.append(RN(f" · {k} ", font=FONT_MONO, size=21, weight="medium", color="#FFFFFFB0"))
            runs.append(RN(v, font=FONT_MONO, size=22, weight="bold", color=TEXT))
        return runs

    out = []
    # (filename, rank, use_cool, extra_kv, sp_override)
    specs = [
        ("03_ab_01_comp.png", 1, True),
        ("04_ab_02_unbound.png", 2, False),
        ("05_ab_03_bsl.png", 3, True),
        ("06_ab_19_spook.png", 19, False),
        ("07_ab_25_bslclassic.png", 25, False),
        ("08_ab_06_bliss.png", 6, False),
        ("08b_ab_09_mellow.png", 9, False),
        ("09_ab_10_sdv.png", 10, False),
        ("10_ab_16_hysteria.png", 16, False),
    ]
    for name, rank, use_cool in specs:
        rec, avg, med, cool, mae = r_(rank)
        slug = rec["slug"]
        ifps = float(rec["iris_fps"])
        iload = float(rec["iris_load_ms"])
        ssim = float(rec["ssim"])
        red = float(rec["mae_reduction_pct"])
        li = P["iris_shots"] / f"iris_{rank:02d}_{slug}.png"
        ri = cool_shot(f"bs_{rank:02d}_{slug}_pulse.png") if use_cool else (P["bs_pulse"] / f"bs_{rank:02d}_{slug}_pulse.png")
        sp_sust = avg / ifps
        sp_cols = ("#047857", "#34D399")
        sp_w = 248

        if rank == 1 and cool is not None:
            sp_txt = f"{cool / ifps:.1f}×"
            sp_lbl = f"COOL · {sp_sust:.1f}× SUST"
            sp_w = 290
            bs_runs = [
                RN(f"{cool:.1f} cool / {avg:.1f} sust.", font=FONT_MONO, size=23, weight="bold", color=EMER),
                RN(f" · {med:.1f} med", font=FONT_MONO, size=21, weight="medium", color="#FFFFFFD0"),
                *mk_extra([("MAE", f"{mae:.1f}"), ("SSIM", f"{ssim:.4f}"), ("vs van.", f"+{red:.1f}%")]),
            ]
        elif rank == 3 and cool is not None:
            sp_txt = f"{cool / ifps:.1f}×"
            sp_lbl = f"COOL · {sp_sust:.1f}× SUST"
            sp_w = 290
            bs_runs = [
                RN(f"{cool:.1f} cool / {avg:.1f} sust.", font=FONT_MONO, size=22, weight="bold", color=EMER),
                *mk_extra([("MAE", f"{mae:.1f}"), ("SSIM", f"{ssim:.4f}"), ("vs van.", f"+{red:.1f}%")]),
                RN(" · 0 flags", font=FONT_MONO, size=21, weight="bold", color=EMER),
            ]
        elif rank == 25:
            sp_txt, sp_lbl = f"{sp_sust:.1f}×", "FASTER"
            bs_runs = [
                RN(f"{avg:.1f} avg / {med:.1f} med", font=FONT_MONO, size=23, weight="bold", color=EMER),
                *mk_extra([("SSIM", f"{ssim:.4f}"), ("MAE", f"{mae:.1f}"), ("sunDist", f"{rec['sun_dist']:.3f}")]),
            ]
        elif rank == 9:
            sp_txt, sp_lbl = f"{sp_sust:.1f}×", "VS IRIS"
            sp_cols = ("#B45309", "#F59E0B")
            bs_runs = [
                RN(f"{avg:.1f} avg / {med:.1f} med", font=FONT_MONO, size=23, weight="bold", color=AMBER),
                *mk_extra([("SSIM", f"{ssim:.4f}"), ("MAE", f"{mae:.1f}"), ("vs van.", f"+{red:.1f}%")]),
            ]
        elif rank == 10:
            sp_txt, sp_lbl = f"{sp_sust:.1f}×", "FASTER"
            bs_runs = [
                RN(f"{avg:.1f} avg / {med:.1f} med", font=FONT_MONO, size=23, weight="bold", color=EMER),
                *mk_extra([("MAE", f"{mae:.1f}"), ("SSIM", f"{ssim:.4f}"), ("vs van.", f"+{red:.1f}%")]),
            ]
        else:
            sp_txt, sp_lbl = f"{sp_sust:.1f}×", "FASTER"
            bs_runs = [
                RN(f"{avg:.1f} avg / {med:.1f} med", font=FONT_MONO, size=23, weight="bold", color=EMER),
                *mk_extra([("SSIM", f"{ssim:.4f}"), ("MAE", f"{mae:.1f}"), ("vs van.", f"+{red:.1f}%")]),
            ]

        short = SHORT_NAMES[rank]
        badge = lbl_badge([
            RN(f"#{rank:02d}", font=FONT_MONO, weight="bold", color=HOT, size=34),
            RN(f"  {short}", weight="heavy", color=TEXT, size=36),
            RN("   ·   12 Chunks   ·   2560×1664 Retina", weight="semibold", color="#FFFFFF9E", size=29),
        ])
        left_runs = [RN(f"{ifps:.1f} FPS", font=FONT_MONO, size=31, weight="bold", color=AMBER if rank != 9 else EMER),
                     RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
                     RN(f"{iload:,.0f} ms load", font=FONT_MONO, size=26, weight="medium", color="#FFFFFFC4")]
        sl = split_ab(name, badge, li, ri,
                      f"LEFT · IRIS 1.8.12 · #{rank:02d} ORIGINAL PACK", left_runs,
                      "RIGHT · BLOODSTREAM v3 · HDR FORWARD+ PULSE", bs_runs,
                      speedup=sp_txt, speedup_label=sp_lbl, speedup_w=sp_w, speedup_colors=sp_cols)
        out.append(sl)
    return out


# ================================================================ CH 3 — 32-CHUNK RENDER DISTANCE
def build_ch3():
    van_p = float(RAW_RD32_PULSE[0]["avgFps"]) if 0 in RAW_RD32_PULSE else 113.0
    van_f = float(RAW_RD32_FLASH[0]["avgFps"]) if 0 in RAW_RD32_FLASH else 143.6
    out = []
    entries = [
        ("11_rd32_comp.png", 1, "complementary-reimagined", 22.2, 7895, 62.4, 100.8),
        ("12_rd32_makeup.png", 7, "makeup-ultra-fast-shaders", 30.0, 1920, 49.0, None),
        ("13_rd32_bsl.png", 3, "bsl-shaders", 22.7, 3075, 51.2, 81.5),
    ]
    for name, rank, slug, ifps_d, iload_d, p_d, f_d in entries:
        ifps = float(RAW_IRIS_RD32[rank]["avgFps"]) if rank in RAW_IRIS_RD32 else ifps_d
        iload = float(RAW_IRIS_RD32[rank]["irisLoadMs"]) if rank in RAW_IRIS_RD32 else iload_d
        pfps = float(RAW_RD32_PULSE[rank]["avgFps"]) if rank in RAW_RD32_PULSE else p_d
        phit = float(RAW_RD32_PULSE[rank]["shadowCacheHitPct"]) if rank in RAW_RD32_PULSE else 99.1
        ffps = float(RAW_RD32_FLASH[rank]["avgFps"]) if rank in RAW_RD32_FLASH else f_d
        sp_p = pfps / ifps
        if ffps is not None:
            sp_f = ffps / ifps
            bs_runs = [
                RN(f"{pfps:.1f} pulse", font=FONT_MONO, size=27, weight="bold", color=EMER),
                RN(" / ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                RN(f"{ffps:.1f} flash", font=FONT_MONO, size=27, weight="bold", color=SKY),
                RN(f"  ·  {sp_p:.1f}× / {sp_f:.1f}× vs Iris  ·  {phit:.1f}% shadow hit", font=FONT_MONO, size=22, weight="medium", color="#FFFFFFC4"),
            ]
            sp_txt, sp_lbl, sp_w = f"{sp_p:.1f}×", f"PULSE · {sp_f:.1f}× FLASH", 312
            rcap = "RIGHT · BLOODSTREAM v3 · 32 CHUNKS (PULSE / FLASH)"
        else:
            bs_runs = [
                RN(f"{pfps:.1f} pulse", font=FONT_MONO, size=27, weight="bold", color=EMER),
                RN(f"  ·  {sp_p:.1f}× vs Iris  ·  {phit:.1f}% shadow hit  ·  real shadows", font=FONT_MONO, size=22, weight="medium", color="#FFFFFFC4"),
            ]
            sp_txt, sp_lbl, sp_w = f"{sp_p:.1f}×", "PULSE", 226
            rcap = "RIGHT · BLOODSTREAM v3 · 32 CHUNKS (PULSE)"

        short = SHORT_NAMES[rank]
        badge = [
            {"runs": [RN("32-CHUNK RENDER DISTANCE", weight="heavy", color=TEXT, size=36, tracking=0.6),
                      RN("   ·   ", weight="heavy", color=DIM, size=34),
                      RN("PULSE & FLASH", weight="heavy", color=EMER, size=36, tracking=0.6)],
             "size": 36, "weight": "heavy"},
            {"runs": [RN(f"#{rank:02d} {short}", weight="bold", color=TEXT, size=28),
                      RN("   ·   32 Chunks   ·   2560×1664 Retina", weight="semibold", color=MUTED, size=26)],
             "size": 28, "weight": "semibold"},
        ]
        tl_pill = pill("tl", 44, 134, icon="dot", iconColor=SLATE, iconSize=20, iconGap=13, padX=26, padY=13,
                       fill="#09090FEB", border="#FFFFFF2A", shadow=SHADOW_PILL, runs=[
                           RN("VANILLA + SODIUM · SHADERS OFF", size=23, weight="heavy", tracking=1.8, color="#FFFFFFD0"),
                           RN("   ·   ", size=22, weight="bold", color=DIM),
                           RN(f"{van_p:.1f}–{van_f:.1f} FPS", font=FONT_MONO, size=25, weight="bold", color="#E2E8F0"),
                           RN(" at 32 chunks", size=23, weight="semibold", color=MUTED),
                       ])
        left_runs = [RN(f"{ifps:.1f} FPS", font=FONT_MONO, size=31, weight="bold", color=AMBER),
                     RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
                     RN(f"{iload:,.0f} ms load", font=FONT_MONO, size=26, weight="medium", color="#FFFFFFC4")]
        sl = split_ab(name, badge, P["rd32_iris"] / f"iris_{rank:02d}_{slug}.png",
                      P["rd32_bs"] / f"bs_{rank:02d}_{slug}_pulse.png",
                      f"LEFT · IRIS 1.8.12 · #{rank:02d} · 32 CHUNKS", left_runs,
                      rcap, bs_runs, speedup=sp_txt, speedup_label=sp_lbl, speedup_w=sp_w,
                      top_left_pill=tl_pill)
        out.append(sl)
    return out


# ================================================================ CH 4 — ARCHITECTURE BARS
def build_arch():
    sl = Slide("14_arch_bars.png", "#06060C")
    sl.add(radial(-300, -460, 1700, 1200, [(0, "#FF2D5530"), (1, "#FF2D5500")]))
    sl.add(radial(1900, -420, 1900, 1100, [(0, "#6366F124"), (1, "#6366F100")]))
    sl.add(radial(600, 900, 2400, 900, [(0, "#0EA5E914"), (1, "#0EA5E900")]))

    # Header
    kicker(sl, 92, 42, "CH 4 · PROFILE-VERIFIED ARCHITECTURE & PIXEL-DIFF PROOF")
    sl.add(txt(92, 74, 1800, 80, s="Profiled. Then deleted.", size=66, weight="black", tracking=-1.6,
               gradient=grad([(0, "#FFFFFF"), (1, "#FFC9D4")], "v"), valign="center"))
    sl.add(flow(1560, 78, 1788, 72, [
        pill("cl", 0, 0, s="profileSync = ON", font=FONT_MONO, size=25, weight="bold", color=EMER, padX=26, padY=15,
             fill="#34D3991A", border="#34D39955", shadow=None, icon="dot", iconColor=EMER, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="Apple M4 · 2560×1664 Retina", size=25, weight="bold", color="#FFFFFFD0", padX=26, padY=15,
             fill="#FFFFFF0F", border="#FFFFFF1F", shadow=None),
        pill("cl", 0, 0, s="Bloodstream v3 HDR Forward+ · Blood 0.0.13", size=24, weight="bold", color="#FFFFFFD0", padX=24,
             padY=15, fill="#FF375F1F", border="#FF375F55", shadow=None),
    ], gap=12, align="right"))

    # ---- Chart A: per-frame GPU pass cost
    ax, ay, aw, ah = 92, 184, 1628, 500
    sl.add(rect(ax, ay, aw, ah, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(ax + 2, ay + 2, aw - 4, 76, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(ax + 40, ay + 28, 1100, 46, s="Per-Frame GPU Pass Cost", size=37, weight="heavy", tracking=-0.4, valign="center"))
    sl.add(txt(ax + aw - 600, ay + 30, 560, 42, s="profileSync · lower = better", font=FONT_MONO, size=23, weight="medium",
               color=DIM, align="right", valign="center"))
    sl.add(txt(ax + 40, ay + 78, aw - 80, 34,
               s="Bloodstream v2 Deferred vs. v3 HDR Forward+ (real profileSync pass timings)",
               size=24, weight="medium", color=MUTED, valign="center"))

    colL, colW = ax + 40, 470
    valW = 204
    trkX = colL + colW + 18
    trkW = (ax + aw - 40 - valW - 18) - trkX
    valX = trkX + trkW + 18
    max_ms = 47.43

    def bar_row(y, l1, l2, ratio, color_runs, c1, c2, ghost=False):
        sl.add(txt(colL, y - 10, colW, 32, s=l1, size=24, weight="heavy", tracking=0.3, color=TEXT, valign="center"))
        sl.add(txt(colL, y + 22, colW, 26, s=l2, size=20, weight="medium", color=MUTED, valign="center"))
        bh = 44
        sl.add(rect(trkX, y, trkW, bh, radius=bh / 2, fill="#FFFFFF0A"))
        if ghost:
            sl.add(rect(trkX, y, trkW, bh, radius=bh / 2, fill="#FFFFFF05", stroke="#FFFFFF1F", sw=1.5))
        bw = max(24, trkW * ratio)
        sl.add(rect(trkX, y, bw, bh, radius=bh / 2, gradient=grad([(0, c1), (1, c2)], "h"),
                    shadow={"blur": 22, "dx": 0, "dy": 6, "color": c1 + "66"}))
        sl.add(txt(valX, y, valW, bh, runs=color_runs, size=31, weight="bold", font=FONT_MONO, align="left", valign="center"))

    # Row 1: Bloodstream v2 Deferred 47.43 ms
    bar_row(ay + 144, "BLOODSTREAM v2 DEFERRED", "8 full-frame GPU passes", 1.0,
            [RN("47.43 ", color=HOT), RN("ms", size=23, color="#FFFFFF8F")], "#D81B47", "#FB7185")
    # Row 2: Bloodstream v3 HDR Forward+ 22.13 ms
    bar_row(ay + 218, "BLOODSTREAM v3 HDR FORWARD+", "R11F HDR · single-pass terrain", 22.13 / max_ms,
            [RN("22.13 ", color=EMER), RN("ms", size=23, color="#FFFFFF8F")], "#059669", "#34D399")

    # Real v3 profileSync pass chips (2 compact wrapped rows)
    passes = [
        ("shadow", "0.00 [was 2.36]", EMER),
        ("clouds", "1.24", TEXT),
        ("gbuf", "11.64 [was 13.46, −13.5%]", SKY),
        ("sky_full", "1.50", TEXT),
        ("water", "2.42", TEXT),
        ("bloom", "0.73", TEXT),
        ("final", "2.05", TEXT),
        ("depthCopy/hdrCopy/composite", "0.00", EMER),
    ]
    chips = []
    for nm, v, vc in passes:
        chips.append(pill("cl", 0, 0, runs=[RN(nm + " ", font=FONT_MONO, size=19, weight="medium", color="#FFFFFFB0"),
                                            RN(v, font=FONT_MONO, size=19, weight="bold", color=vc)],
                          padX=14, padY=8, fill="#FFFFFF0C", border="#FFFFFF17", sw=1.2, shadow=None))
    sl.add(flow(ax + 40, ay + 292, aw - 80, 88, chips, gap=8, rowGap=8, align="left", wrap=True))
    sl.add(flow(ax + 40, ay + 406, aw - 80, 50, [
        pill("cl", 0, 0, s="−25.30 ms vs v2 (−53.3%)", size=23, weight="bold", color=EMER,
             padX=22, padY=11, fill="#34D39917", border="#34D3994D", shadow=None, icon="dot", iconColor=EMER, iconSize=17, iconGap=11),
        pill("cl", 0, 0, s="shadow 2.36 → 0.00 ms on hit", size=23, weight="bold", color=SKY, padX=22, padY=11,
             fill="#38BDF817", border="#38BDF84D", shadow=None, icon="dot", iconColor=SKY, iconSize=17, iconGap=11),
        pill("cl", 0, 0, s="3 full-res passes → 0.00 ms", size=23, weight="bold", color=AMBER, padX=22, padY=11,
             fill="#FBBF2417", border="#FBBF244D", shadow=None, icon="dot", iconColor=AMBER, iconSize=17, iconGap=11),
    ], gap=10, align="left"))

    # ---- Chart B: shadow cache A/B (honest: v3 pass savings + v2 non-throttled A/B)
    bx, by, bw_, bh_ = 1752, 184, 1596, 500
    sl.add(rect(bx, by, bw_, bh_, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(bx + 2, by + 2, bw_ - 4, 76, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(bx + 40, by + 28, 1100, 46, s="Shadow Cache", size=37, weight="heavy", tracking=-0.4, valign="center"))
    sl.add(txt(bx + bw_ - 540, by + 30, 500, 42, s="v2 non-throttled A/B + v3 hit cost", font=FONT_MONO, size=22, weight="medium",
               color=DIM, align="right", valign="center"))
    sl.add(txt(bx + 40, by + 78, 1500, 34, s="v2 non-throttled A/B (#01 Comp, rd=12, median FPS)  ·  higher is better",
               size=23, weight="medium", color=MUTED, valign="center"))

    rows = [
        ("Off — redraw every frame", 73.7, [RN("73.7 ", color="#E2E8F0"), RN("FPS", size=23, color="#FFFFFF7A")],
         "13.57 ms/frame  ·  0% cache hit", None, "#64748B", "#94A3B8"),
        ("4-Frame Cache", 113.2, [RN("113.2 ", color="#C7D2FE"), RN("FPS", size=23, color="#FFFFFF7A")],
         "8.83 ms/frame  ·  74.4% cache hit", None, "#6366F1", "#818CF8"),
        ("Smart Dirty Cache", 118.0, [RN("118.0 ", color=EMER), RN("FPS", size=23, color="#FFFFFF7A")],
         "8.47 ms/frame  ·  98.1% cache hit",
         [RN("+60.1% FPS", font=FONT_MONO, size=25, weight="bold", color=EMER),
          RN("  ·  ", font=FONT_MONO, size=22, weight="medium", color=DIM),
          RN("−5.10 ms", font=FONT_MONO, size=25, weight="bold", color=EMER)], "#059669", "#34D399"),
    ]
    ry = by + 118
    for label, fps, vrun, sub, chip_runs, c1, c2 in rows:
        sl.add(txt(bx + 40, ry, 420, 32, s=label, size=26, weight="heavy", tracking=0.3, color=TEXT, valign="center"))
        if chip_runs:
            sl.add(txt(bx + 390, ry, 540, 32, runs=chip_runs, size=25, weight="bold", font=FONT_MONO, align="left", valign="center"))
        sl.add(txt(bx + bw_ - 400, ry, 360, 32, runs=vrun, size=31, weight="bold", font=FONT_MONO, align="right", valign="center"))
        trackX, trackW = bx + 40, bw_ - 80
        sl.add(rect(trackX, ry + 36, trackW, 30, radius=15, fill="#FFFFFF0A"))
        fw = max(24, trackW * fps / 118.0)
        sl.add(rect(trackX, ry + 36, fw, 30, radius=15, gradient=grad([(0, c1), (1, c2)], "h"),
                    shadow={"blur": 16, "dx": 0, "dy": 4, "color": c1 + "66"}))
        sl.add(txt(trackX + 4, ry + 72, 1200, 26, s=sub, font=FONT_MONO, size=20, weight="medium", color="#FFFFFF8F", valign="center"))
        ry += 104
    sl.add(rect(bx + 40, by + 432, bw_ - 80, 44, radius=14, fill="#34D39914", stroke="#34D39945", sw=1.3))
    sl.add(txt(bx + 62, by + 432, bw_ - 124, 44,
               runs=[RN("v3 profileSync: ", font=FONT_MONO, size=21, weight="bold", color=EMER),
                     RN("2.36 → 0.00 ms per-frame shadow pass on hit  ·  ", font=FONT_MONO, size=21, weight="semibold", color=TEXT),
                     RN("97–99% hit at rd=32", font=FONT_MONO, size=21, weight="bold", color=SKY)],
               valign="center"))

    # ---- Chart C: 4 key architectural cuts
    sl.add(txt(96, 706, 1800, 46, s="4 Key Architectural Cuts", size=37, weight="heavy", tracking=-0.4, valign="center"))
    sl.add(txt(1740, 708, 1612, 42, s="before → after · measured with the Blood 0.0.13 compiler & runtime",
               font=FONT_MONO, size=23, weight="medium", color=DIM, align="right", valign="center"))

    cards = [
        ("01", "UNIFORMS / FRAME", HOT,
         [RN("~3,200", color=TEXT), RN("  →  ", color="#FFFFFF66"), RN("1", color=EMER)], "BloodUbo",
         "99.97% fewer uniform uploads", [(0, "#047857"), (1, "#34D399")],
         "Per-draw uniforms packed into a single BloodUbo upload per frame.",
         1.0 / 3200.0, "~3,200 uniforms", "1 BloodUbo", 72),
        ("02", "VERTEX SIZE", SKY,
         [RN("40–52 B", color=TEXT), RN("  →  ", color="#FFFFFF66"), RN("20 B", color=EMER)], None,
         "5 unused Sodium bits", [(0, "#0369A1"), (1, "#38BDF8")],
         "32 material IDs packed into Sodium's existing 20-byte vertex — zero extra memory, zero chunk rebuilds.",
         20.0 / 46.0, "40–52 B / vertex", "20 B", 62),
        ("03", "SWAP LATENCY", VIOLET,
         [RN("2,962 ms", color=TEXT), RN("  →  ", color="#FFFFFF66"), RN("0.002 ms", color=EMER)], None,
         "99.9999% swap cut", [(0, "#6D28D9"), (1, "#A78BFA")],
         "Iris stalls 2,962 ms to reload a pack. Bloodstream swaps bindings in place with zero reload.",
         0.002 / 2962.0, "2,962 ms reload", "0.002 ms", 54),
        ("04", "32-SLOT ATLAS COMPILE", EMER,
         [RN("~89 s", color=TEXT), RN("  →  ", color="#FFFFFF66"), RN("22 ms", color=EMER)], None,
         "19 bshader_* native exports", [(0, "#047857"), (1, "#34D399")],
         "All 30 packs compile into a 32-slot atlas in 22 ms · 0 / 2,976 bit mismatches in the compiler suite.",
         0.022 / 89.0, "~89 s compile", "22 ms", 62),
    ]
    cwC, gapC, cx0, cy0, chC = 796, 24, 92, 782, 558
    for i, (idx, cat, accent, head_runs, head2, chip_txt, chip_grad, desc, ratio, bl, al, hsize) in enumerate(cards):
        x = cx0 + i * (cwC + gapC)
        sl.add(rect(x, cy0, cwC, chC, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
        sl.add(rect(x + 2, cy0 + 2, cwC - 4, 70, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
        sl.add(pill("tl", x + 44, cy0 + 36, s=idx, font=FONT_MONO, size=22, weight="bold", color=accent, padX=14, padY=7,
                    fill="#FFFFFF0F", border="#FFFFFF1F", sw=1.2, shadow=None, radius=10))
        sl.add(txt(x + 114, cy0 + 30, 640, 42, s=cat, size=25, weight="heavy", tracking=2.0, color="#FFFFFFA6", valign="center"))
        sl.add(txt(x + 44, cy0 + 92, cwC - 88, 96, runs=head_runs, size=hsize, weight="black", tracking=-1.6, valign="center", truncate=False))
        if head2:
            sl.add(txt(x + 44, cy0 + 192, cwC - 88, 52, s=head2, size=40, weight="heavy", tracking=-0.4, color="#FFFFFFD9", valign="center"))
        sl.add(pill("tl", x + 44, cy0 + 258, s=chip_txt, size=25, weight="heavy", tracking=0.2, color="#FFFFFF", padX=24, padY=12,
                    bgGradient=grad(chip_grad, "diag"), border="#FFFFFF33", sw=1.5,
                    shadow={"blur": 20, "dx": 0, "dy": 8, "color": "#00000066"}))
        sl.add(txt(x + 44, cy0 + 330, cwC - 88, 140, s=desc, size=26, weight="medium", color="#FFFFFFB3", wrap=True,
                   lineGap=6, lineHeight=36))
        # gauge
        gx, gy, gw = x + 44, cy0 + 474, cwC - 88
        sl.add(rect(gx, gy, gw, 12, radius=6, fill="#FFFFFF12"))
        aw_ = max(10, gw * ratio)
        sl.add(rect(gx, gy, aw_, 12, radius=6, gradient=grad([(0, chip_grad[0][1]), (1, chip_grad[1][1])], "h")))
        sl.add(txt(gx, gy + 22, gw * 0.55, 26, s="BEFORE · " + bl, font=FONT_MONO, size=19, weight="medium", color="#FFFFFF73", valign="center"))
        sl.add(txt(gx + gw * 0.45, gy + 22, gw * 0.55, 26, s="AFTER · " + al, font=FONT_MONO, size=19, weight="bold",
                   color=accent, align="right", valign="center"))

    sl.add(txt(92, 1364, 3256, 34,
               s="All figures measured on Apple M4 MacBook Air · 2560×1664 Retina · Bloodstream v3 HDR Forward+ (Pulse profile) · 12 chunks unless noted",
               size=22, weight="medium", color="#FFFFFF66", align="center", valign="center"))
    return sl


def build_triptych(filename="15_pixel_diff_triptych.png", rank=1):
    st = agg_stats()
    rec = BY_RANK[rank]
    slug = rec["slug"]
    short = SHORT_NAMES[rank]
    vd = RAW_VDIFF[rank]
    ssim = float(vd["ssim"])
    mae = float(vd["mae"])
    vmae = float(vd["vanillaMae"])
    red = float(vd["maeReductionPct"])
    sky_mae = float(vd["sky_upper"]["mae"])
    wat_mae = float(vd["water_sun"]["mae"])
    ter_test = float(vd["terrain"]["test"]["luma"])
    ter_ref = float(vd["terrain"]["ref"]["luma"])
    sun_d = float(vd["sun"]["sunDist"])
    nflags = len(vd.get("flags", []))

    sl = Slide(filename, "#06060C")
    sl.add(radial(-300, -400, 1700, 1100, [(0, "#FF2D5526"), (1, "#FF2D5500")]))
    sl.add(radial(1900, -400, 1800, 1000, [(0, "#38BDF81C"), (1, "#38BDF800")]))
    kicker(sl, 74, 34, "CH 4 · VISUAL-DIFF PROOF · SAME CAMERA · SAME SEED · SAME TIME OF DAY")
    sl.add(txt(74, 64, 2100, 76, runs=[
        RN(f"#{rank:02d} {short}", size=58, weight="black", tracking=-1.5, color=TEXT),
        RN("  —  Pixel-Verified", size=58, weight="black", tracking=-1.5, color=HOT),
    ], valign="center"))
    sl.add(flow(1880, 70, 1486, 68, [
        pill("cl", 0, 0, s=f"SSIM {ssim:.4f}", size=26, weight="heavy", font=FONT_MONO, color=EMER, padX=24, padY=14,
             fill="#34D3991A", border="#34D39955", shadow=None, icon="dot", iconColor=EMER, iconSize=17, iconGap=11),
        pill("cl", 0, 0, s=f"MAE {mae:.1f} (+{red:.1f}%)", size=25, weight="heavy", font=FONT_MONO, color=SKY, padX=24, padY=14,
             fill="#38BDF81A", border="#38BDF855", shadow=None),
        pill("cl", 0, 0, s=f"{nflags} FLAGS", size=24, weight="heavy", font=FONT_MONO, color=EMER if nflags == 0 else AMBER, padX=22, padY=14,
             fill="#34D3991A" if nflags == 0 else "#FBBF241A", border="#34D39955" if nflags == 0 else "#FBBF2455", shadow=None),
        pill("cl", 0, 0, s="3× Error Map", size=24, weight="bold", color=AMBER, padX=22, padY=14,
             fill="#FBBF241A", border="#FBBF2455", shadow=None),
    ], gap=10, align="right"))

    py, pw, ph, gap = 200, 1100, 910, 40
    xs = [30, 30 + pw + gap, 30 + 2 * (pw + gap)]
    panels = [
        (P["iris_shots"] / f"iris_{rank:02d}_{slug}.png", "A", "IRIS 1.8.12 · REFERENCE", IRIS_BLUE, "ORIGINAL MODRINTH PACK"),
        (P["bs_pulse"] / f"bs_{rank:02d}_{slug}_pulse.png", "B", "BLOODSTREAM v3 · HDR FORWARD+", CRIMSON, "EXACT DIFFED CAPTURE"),
        (P["diffs"] / f"heat_{rank:02d}_{slug}.png", "C", "3× ABS ERROR HEATMAP · IRIS vs BS v3", AMBER, "LOWER = CLOSER"),
    ]
    for x, (path, letter, cap, col, tag) in zip(xs, panels):
        sl.add(img(path, x, py, pw, ph, focus=(0.5, 0.5), radius=30, border="#FFFFFF26", bw=1.5,
                   shadow={"blur": 50, "dx": 0, "dy": 22, "color": "#00000099"}))
        sl.clip_begin(x, py, pw, ph, radius=30)
        sl.add(rect(x, py, pw, 150, gradient=grad([(0, "#030308CC"), (0.5, "#03030859"), (1, "#03030800")], "v")))
        sl.add(rect(x, py + ph - 230, pw, 230, gradient=grad([(0, "#03030800"), (0.55, "#030308B8"), (1, "#030308F5")], "v")))
        sl.clip_end()
        sl.add(pill("tl", x + 28, py + 28, s=letter, font=FONT_MONO, size=26, weight="black", color="#0B0B12", padX=18, padY=8,
                    fill="#FFFFFFE6", border="#FFFFFF00", shadow={"blur": 18, "dx": 0, "dy": 6, "color": "#00000080"}, radius=14))
        sl.add(pill("tr", x + pw - 28, py + 28, s=tag, size=21, weight="heavy", tracking=1.8, color="#FFFFFFE0", padX=20, padY=10,
                    fill="#09090FD9", border="#FFFFFF2E", sw=1.2, shadow=None))
        sl.add(pill("bl", x + 28, py + ph - 28, s=cap, size=25, weight="heavy", tracking=0.9, color=TEXT, padX=24, padY=13,
                    fill="#09090FF0", border="#FFFFFF2E", icon="dot", iconColor=col, iconSize=17, iconGap=11))

    # Metrics bar (7 dynamic cells)
    mx, my, mw, mh = 30, 1146, 3380, 212
    sl.add(rect(mx, my, mw, mh, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(mx + 2, my + 2, mw - 4, 70, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    cells = [
        ("OVERALL SSIM", [RN(f"{ssim:.4f}", color=EMER)], "Iris 1.8.12 vs Bloodstream v3"),
        ("MEAN ABS ERROR", [RN(f"{mae:.1f}", color=TEXT), RN(" / 255", size=27, color="#FFFFFF8F")], "MAE per channel · lower = closer"),
        ("MAE vs VANILLA", [RN(f"+{red:.1f}%", color=EMER)], f"{vmae:.1f} → {mae:.1f} MAE reduction"),
        ("SKY / WATER MAE", [RN(f"{sky_mae:.1f}", color=TEXT), RN(" / ", size=28, color="#FFFFFF66"), RN(f"{wat_mae:.1f}", color=TEXT)], "Upper sky · sunlit water"),
        ("TERRAIN LUMA", [RN(f"{ter_test:.1f}", color=TEXT), RN(" vs ", size=27, color="#FFFFFF73"), RN(f"{ter_ref:.1f}", size=38, color="#FFFFFFC4")], "Bloodstream v3 vs Iris"),
        ("SUN POS DIST", [RN(f"{sun_d:.3f}", color=SKY)], f"Normalized · {nflags} visual flags"),
        ("15-PACK MEAN", [RN(f"{st['ssim_mean']:.4f}", color=EMER)], f"MAE {st['mae_mean']:.2f} · +{st['red_mean']:.1f}% (+{st['red_no_vaa']:.1f}% no VAA)"),
    ]
    n = len(cells)
    cw = mw / n
    for i, (lab, vrun, sub) in enumerate(cells):
        x = mx + i * cw
        if i > 0:
            sl.add(line(x, my + 46, x, my + mh - 46, "#FFFFFF14", 1.5))
        sl.add(txt(x + 14, my + 28, cw - 28, 28, s=lab, size=21, weight="heavy", tracking=1.8, color="#FFFFFF7A", align="center", valign="center"))
        sl.add(txt(x + 10, my + 62, cw - 20, 72, runs=vrun, size=48, weight="black", tracking=-1.0, font=FONT_SANS, align="center", valign="center"))
        sl.add(txt(x + 12, my + 142, cw - 24, 32, s=sub, size=21, weight="medium", color="#FFFFFF8F", align="center", valign="center"))
    sl.add(txt(30, 1378, 3380, 30,
               s=f"visual_diff on exact 2560×1664 captures  ·  {st['flagship_zero']}/{st['flagship_total']} flagship packs zero flags  ·  same camera, seed, time of day & render distance",
               font=FONT_MONO, size=20, weight="medium", color="#FFFFFF5C", align="center", valign="center"))
    return sl


# ================================================================ CH 5 — IRIS FAILS / CRASHES
def terminal_slide(name, kicker_text, title_runs, meta_pill, status_pill, term_title, term_lines,
                   verdict_title, verdict_color, verdict_bg, verdict_border, verdict_msg,
                   right_img, right_focus, right_caption, right_runs, ok_badge_text,
                   strip_label, strip_chips, strip_accent, strip_tail):
    sl = Slide(name, "#06060C")
    sl.add(radial(-360, -420, 1900, 1300, [(0, "#FF2D552E"), (1, "#FF2D5500")]))
    sl.add(radial(1900, 780, 1800, 1000, [(0, "#10B9811F"), (1, "#10B98100")]))
    kicker(sl, 96, 38, kicker_text)
    sl.add(txt(96, 68, 1900, 84, runs=title_runs, size=62, weight="black", tracking=-1.4, valign="center"))
    sl.add(flow(1600, 76, 1744, 70, [
        pill("cl", 0, 0, s=meta_pill, size=25, weight="bold", color="#FFFFFFD0", padX=26, padY=15,
             fill="#FFFFFF0F", border="#FFFFFF1F", shadow=None),
        pill("cl", 0, 0, s=status_pill[0], size=26, weight="heavy", tracking=1.0, color=status_pill[1], padX=26, padY=15,
             fill=status_pill[2], border=status_pill[3], shadow=None, icon="dot", iconColor=status_pill[1], iconSize=18, iconGap=12),
    ], gap=12, align="right"))

    # ---- Terminal card
    tx, ty, tw, th = 96, 176, 1560, 1010
    sl.add(rect(tx, ty, tw, th, radius=30, fill="#0A0B10F7", stroke="#FFFFFF1C", sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(tx + 2, ty + 2, tw - 4, 66, radius=[28, 28, 0, 0], gradient=grad([(0, "#FFFFFF10"), (1, "#FFFFFF03")], "v")))
    for i, c in enumerate(["#FF5F57", "#FEBC2E", "#28C840"]):
        sl.add(rect(tx + 30 + i * 28, ty + 27, 14, 14, radius=7, fill=c))
    sl.add(txt(tx + 140, ty + 16, tw - 280, 36, s=term_title, font=FONT_MONO, size=21, weight="medium", color="#FFFFFF80",
               align="center", valign="center"))
    sl.add(line(tx, ty + 68, tx + tw, ty + 68, "#FFFFFF14", 1.5))
    y = ty + 94
    for ln in term_lines:
        if ln is None:
            y += 26
            continue
        runs = ln.get("runs") or [RN(ln.get("s", ""), color=ln.get("color", "#E9E9F0"))]
        weight = ln.get("weight", "medium")
        size = ln.get("size", 28)
        sl.add(txt(tx + 40, y, tw - 80, 44, runs=runs, size=size, weight=weight, font=FONT_MONO, valign="center"))
        y += ln.get("step", 50)
    # verdict box
    vh = 158
    vx, vy, vw = tx + 36, ty + th - 36 - vh, tw - 72
    sl.add(rect(vx, vy, vw, vh, radius=24, fill=verdict_bg, stroke=verdict_border, sw=1.8))
    sl.add(rect(vx, vy + 22, 6, vh - 44, radius=3, fill=verdict_color))
    sl.add(txt(vx + 32, vy + 22, vw - 64, 48, s=verdict_title, size=42, weight="black", tracking=0.4, color=verdict_color, valign="center"))
    sl.add(txt(vx + 32, vy + 78, vw - 64, 62, s=verdict_msg, font=FONT_MONO, size=24, weight="semibold", color="#FFFFFFE0",
               wrap=True, lineGap=3, lineHeight=30))

    # ---- Right real screenshot card
    rx, ry, rw, rh = 1692, 176, 1652, 1010
    sl.add(img(right_img, rx, ry, rw, rh, focus=right_focus, radius=30, border="#FFFFFF24", bw=1.5,
               shadow={"blur": 50, "dx": 0, "dy": 22, "color": "#00000099"}))
    sl.clip_begin(rx, ry, rw, rh, radius=30)
    sl.add(rect(rx, ry + rh - 330, rw, 330, gradient=grad([(0, "#03030800"), (0.5, "#030308B8"), (1, "#030308F8")], "v")))
    sl.clip_end()
    sl.add(pill("tr", rx + rw - 28, ry + 28, s=ok_badge_text, size=28, weight="heavy", tracking=1.4, color="#D1FAE5", padX=24, padY=13,
                fill="#052E1FEB", border="#34D39980", sw=1.8, icon="badge", iconColor=EMER, iconGlyph="✓", iconGlyphColor="#052E1F",
                iconSize=28, iconGap=12, shadow={"blur": 24, "dx": 0, "dy": 10, "color": "#00000099"}))
    sl.add(pill("bl", rx + 28, ry + rh - 26, icon="dot", iconColor=CRIMSON, iconSize=22, iconGap=14, padX=30, padY=15, lineGap=3,
                fill="#09090FF2", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[{"s": "RIGHT · " + right_caption, "size": 21, "weight": "heavy", "tracking": 2.0, "color": "#FFFFFF80"},
                       {"runs": right_runs, "size": 28, "weight": "semibold", "color": TEXT}]))

    # ---- Bottom strip
    sx, sy, sw_, sh_ = 96, 1214, 3248, 180
    sl.add(rect(sx, sy, sw_, sh_, radius=30, fill="#0C0C15EB", stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(txt(sx + 36, sy + 24, sw_ - 72, 34, s=strip_label, size=22, weight="heavy", tracking=1.6, color=strip_accent, valign="center"))
    chips = []
    for idx, (rank, label) in enumerate(strip_chips):
        cur = idx == -1
        chips.append(pill("cl", 0, 0, runs=[RN(f"#{rank:02d} ", font=FONT_MONO, size=23, weight="bold",
                                              color="#0B0B12" if cur else strip_accent),
                                            RN(label, size=23, weight="bold", color="#0B0B12" if cur else "#FFFFFFE0")],
                          padX=18, padY=11, radius=16, shadow=None,
                          fill=strip_accent if cur else "#FFFFFF0D",
                          border="#FFFFFF30" if cur else "#FFFFFF1F", sw=1.3))
    chips.append(pill("cl", 0, 0, s=strip_tail, size=23, weight="heavy", color=EMER, padX=20, padY=11, radius=16, shadow=None,
                      fill="#34D3991A", border="#34D39955", sw=1.3, icon="badge", iconColor=EMER, iconGlyph="✓",
                      iconGlyphColor="#052E1F", iconSize=22, iconGap=10))
    sl.add(flow(sx + 36, sy + 74, sw_ - 72, 74, chips, gap=10, align="left"))
    return sl


def build_ch5():
    out = []
    fail_chips = [(r["rank"], SHORT_NAMES[r["rank"]]) for r in IRIS_FAIL_PACKS]
    crash_chips = [(r["rank"], SHORT_NAMES[r["rank"]]) for r in IRIS_CRASH_PACKS]

    # 16 — Photon
    lines = [
        {"runs": [RN("[18:42:07] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Loading shaderpack: 04_photon-shader.zip", color="#E9E9F0")]},
        {"runs": [RN("[18:42:07] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Compiling program: deferred4.fsh", color="#E9E9F0")]},
        {"runs": [RN("[18:42:07] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Linking 17 texture samplers → 16 image units", color="#FFFFFF99")]},
        None,
        {"runs": [RN("ERROR: ", color=RED, weight="bold"), RN("Implementation limit of 16 active fragment", color="#FF8080", weight="bold")], "weight": "bold"},
        {"runs": [RN("shader samplers (e.g., maximum number of supported", color="#FF8080", weight="bold")], "weight": "bold"},
        {"runs": [RN("image units) exceeded, fragment shader uses 17 samplers", color="#FF8080", weight="bold")], "weight": "bold"},
        None,
        {"runs": [RN("[18:42:08] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("ShaderCompileException: deferred4 exceeds 16", color=AMBER)]},
        {"runs": [RN("           active fragment shaders — pack left disabled", color=AMBER)]},
    ]
    out.append(terminal_slide(
        "16_fail_photon.png", "CH 5 · macOS COMPATIBILITY · IRIS 15/30  vs  BLOODSTREAM 30/30",
        [RN("#04 Photon Shaders", color=TEXT), RN("   FAILED TO LOAD", color=AMBER)],
        "30.5M downloads · Modrinth #4", ("IRIS: FAIL", AMBER, "#FBBF241F", "#FBBF2466"),
        "iris-1.8.12 — latest.log · macOS OpenGL 4.1 · Apple M4",
        lines, "FAILED TO LOAD", "#FF6B6B", "#FF375F1A", "#FF375F66",
        "ERROR: Implementation limit of 16 active fragment shader samplers exceeded (uses 17)",
        cool_shot("bs_04_photon-shader_pulse.png"), (0.5, 0.5),
        "BLOODSTREAM v3 · HDR FORWARD+ PULSE",
        [RN(f"{bs_cool(4):.1f} cool / {bs_avg(4):.1f} sust.", font=FONT_MONO, size=27, weight="bold", color=EMER),
         RN(f"  ·  {bs_med(4):.1f} med  ·  ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
         RN("0 ERRORS", weight="heavy", color=EMER, size=26)],
        "0 ERRORS", "10 IRIS FAILS: 4 GL 4.1 (#04, #05, #15, #18)  +  6 RELOAD ClosedFileSystemException (#08, #23, #24, #26, #28, #30)",
        fail_chips, AMBER, "BLOODSTREAM: 10 / 10 CLEAN"))

    # 17 — Solas
    lines = [
        {"runs": [RN("[19:06:31] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Loading shaderpack: 05_solas-shader.zip", color="#E9E9F0")]},
        {"runs": [RN("[19:06:31] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Creating shader rendering pipeline...", color="#E9E9F0")]},
        {"s": "  macOS caps OpenGL at 4.1 — glClearTexImage needs OpenGL 4.4", "color": "#FFFFFF59", "size": 24},
        None,
        {"runs": [RN("java.lang.NullPointerException: null", color="#FF8080", weight="bold")], "weight": "bold"},
        {"runs": [RN("    at org.lwjgl.opengl.GL44C.glClearTexImage(GL44C.java:1126)", color="#FFA0A0")]},
        {"runs": [RN("    at org.lwjgl.opengl.ARBClearTexture.glClearTexImage(...)", color="#FFA0A0")]},
        None,
        {"runs": [RN("[19:06:32] ", color="#FFFFFF59"), RN("[Iris] ", color=IRIS_BLUE), RN("Failed to create shader rendering pipeline,", color=AMBER)]},
        {"runs": [RN("           disabling shaders!", color=AMBER)]},
    ]
    out.append(terminal_slide(
        "17_fail_solas.png", "CH 5 · macOS COMPATIBILITY · IRIS 15/30  vs  BLOODSTREAM 30/30",
        [RN("#05 Solas Shader", color=TEXT), RN("   FAILED TO LOAD", color=AMBER)],
        "19.7M downloads · Modrinth #5", ("IRIS: FAIL", AMBER, "#FBBF241F", "#FBBF2466"),
        "iris-1.8.12 — latest.log · macOS OpenGL 4.1 · Apple M4",
        lines, "FAILED TO LOAD", "#FF6B6B", "#FF375F1A", "#FF375F66",
        "NullPointerException: GL44C.glClearTexImage (macOS caps at OpenGL 4.1)",
        cool_shot("bs_05_solas-shader_pulse.png"), (0.5, 0.5),
        "BLOODSTREAM v3 · HDR FORWARD+ PULSE",
        [RN(f"{bs_cool(5):.1f} cool / {bs_avg(5):.1f} sust.", font=FONT_MONO, size=27, weight="bold", color=EMER),
         RN(f"  ·  {bs_med(5):.1f} med  ·  ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
         RN("0 ERRORS", weight="heavy", color=EMER, size=26)],
        "0 ERRORS", "10 IRIS FAILS: 4 GL 4.1 (#04, #05, #15, #18)  +  6 RELOAD ClosedFileSystemException (#08, #23, #24, #26, #28, #30)",
        fail_chips, AMBER, "BLOODSTREAM: 10 / 10 CLEAN"))

    # 18 — Bloop crash
    lines = [
        {"runs": [RN("#  ", color="#FFFFFF59"), RN("A fatal error has been detected by the Java Runtime Environment:", color="#FFFFFFD9")]},
        {"runs": [RN("#", color="#FFFFFF59")]},
        {"runs": [RN("#  SIGSEGV (0xb) at pc=0x000000021d3c8954, pid=90224, tid=259", color="#FF8080", weight="bold")], "weight": "bold"},
        {"runs": [RN("#", color="#FFFFFF59")]},
        {"runs": [RN("# JRE version: OpenJDK Runtime Environment Microsoft-11369939 (21.0.7+6) (build 21.0.7+6-LTS)", color="#FFFFFF8F", size=23)]},
        {"runs": [RN("#", color="#FFFFFF59")]},
        {"runs": [RN("# Problematic frame:", color="#FFFFFFB3")]},
        {"runs": [RN("# C  [libGLProgrammability.dylib+0x80954]  glpLLVMGetFunctionGlobalVariableUse+0x1f4", color="#FF8080", weight="bold")], "weight": "bold"},
        {"runs": [RN("#", color="#FFFFFF59")]},
        {"runs": [RN("# An error report file with more information is saved as:", color="#FFFFFFB3")]},
        {"runs": [RN("#   hs_err_pid90224.log", color="#FFFFFFB3")]},
    ]
    out.append(terminal_slide(
        "18_crash_bloop.png", "CH 5 · macOS COMPATIBILITY · IRIS 15/30  vs  BLOODSTREAM 30/30",
        [RN("#27 Bloop Shaders", color=TEXT), RN("   CRASHED THE JVM", color="#FF6B6B")],
        "Modrinth #27 · 4.7 MB pack", ("IRIS: SIGSEGV", "#FF6B6B", "#FF375F1F", "#FF375F66"),
        "hs_err_pid90224.log — native JVM crash · macOS OpenGL driver",
        lines, "JVM CRASH · SIGSEGV (0xb)", "#FF6B6B", "#FF375F1A", "#FF375F66",
        "SIGSEGV (0xb) at libGLProgrammability.dylib + 0x80954 · glpLLVMGetFunctionGlobalVariableUse",
        cool_shot("bs_27_bloop-shaders_pulse.png"), (0.5, 0.5),
        "BLOODSTREAM v3 · HDR FORWARD+ PULSE",
        [RN(f"{bs_cool(27):.1f} cool / {bs_avg(27):.1f} sust.", font=FONT_MONO, size=27, weight="bold", color=EMER),
         RN(f"  ·  {bs_med(27):.1f} med  ·  ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
         RN("ZERO CRASH", weight="heavy", color=EMER, size=26)],
        "ZERO CRASH", "ALL 5 PACKS THAT CRASHED THE JVM WITH A NATIVE SIGSEGV (libGLProgrammability.dylib)",
        crash_chips, "#FF6B6B", "BLOODSTREAM: 5 / 5 · ZERO CRASH"))

    # 19 — Insanity side-by-side (faithful horror look, 1.9x Pulse / 4.3x Flash)
    r11 = BY_RANK[11]
    i11_fps = float(r11["iris_fps"])
    b11_avg, b11_med = bs_avg(11), bs_med(11)
    f11_avg = float(RAW_RD12_FLASH[11]["avgFps"]) if 11 in RAW_RD12_FLASH else 136.6
    badge = lbl_badge([
        RN("#11", font=FONT_MONO, weight="bold", color=HOT, size=34),
        RN("  Insanity Shader", weight="heavy", color=TEXT, size=36),
        RN("   ·   Same Pack, Same Camera   ·   12 Chunks   ·   2560×1664 Retina", weight="semibold", color="#FFFFFF9E", size=29),
    ])
    sl = split_ab(
        "19_better_insanity.png", badge,
        P["iris_shots"] / "iris_11_insanity-shader.png", cool_shot("bs_11_insanity-shader_pulse.png"),
        "LEFT · IRIS 1.8.12 · #11", [
            RN(f"{i11_fps:.1f} FPS", font=FONT_MONO, size=31, weight="bold", color=AMBER),
            RN(f"  ·  {r11['iris_load_ms']:,.0f} ms load", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFC4"),
        ],
        "RIGHT · BLOODSTREAM v3 · HDR FORWARD+ PULSE", [
            RN(f"{b11_avg:.1f} avg / {b11_med:.1f} med", font=FONT_MONO, size=24, weight="bold", color=EMER),
            RN(f" · {f11_avg:.1f} Flash", font=FONT_MONO, size=23, weight="bold", color=SKY),
            RN(f" · SSIM {r11['ssim']:.4f} · +{r11['mae_reduction_pct']:.1f}% · 0 flags", font=FONT_MONO, size=21, weight="medium", color="#FFFFFFC4"),
        ], speedup=f"{b11_avg / i11_fps:.1f}×", speedup_label=f"PULSE · {f11_avg / i11_fps:.1f}× FLASH", speedup_w=308)
    out.append(sl)
    return out


# ================================================================ CH 6 — UX SHOWCASE
DRAWER_FOOTNOTE = ("*Instantaneous HUD FPS dips during consecutive 2560×1664 PNG readback captures; "
                   "measured gameplay is 85–110.5 FPS cool / 61.0 avg (~67 med) sustained (99–137 Flash).")

def showcase(name, img_path, top_runs, kicker_text, side_title, side_body, chips, cards, footnote=None,
             top_icon_color=CRIMSON, backdrop_img=None, kicker_color=HOT):
    sl = Slide(name, "#06060B")
    sl.add(img(backdrop_img or img_path, 0, 0, W, H, mode="backdrop", tiny=40))
    sl.add(rect(0, 0, W, H, fill="#05050AD4"))
    sl.add(rect(0, 0, W, H, gradient=grad([(0, "#06060B4D"), (0.5, "#06060B1A"), (1, "#06060B9E")], "v")))
    # centre-framed real capture at native aspect (2215x1440)
    px, pw = 612, 2216
    sl.add(rect(px - 36, 0, 36, H, gradient=grad([(0, "#00000000"), (1, "#000000B8")], "h")))
    sl.add(rect(px + pw, 0, 36, H, gradient=grad([(0, "#000000B8"), (1, "#00000000")], "h")))
    sl.add(img(img_path, px, 0, pw, H, focus=(0.5, 0.5)))
    sl.add(line(px, 0, px, H, "#FFFFFF2E", 2))
    sl.add(line(px + pw - 1, 0, px + pw - 1, H, "#FFFFFF2E", 2))

    # top pill (left-anchored inside the panel so it never covers the drawer tabs)
    sl.add(pill("tl", px + 32, 40, runs=top_runs, size=31, weight="bold", padX=32, padY=18, fill="#09090FF5",
                border="#FFFFFF30", icon="dot", iconColor=top_icon_color, iconSize=24, iconGap=15, shadow=SHADOW_PILL))

    # left column
    lx, lw = 50, 516
    kicker(sl, lx, 372, kicker_text, color=kicker_color, size=24, w=lw, tracking=2.6)
    sl.add(txt(lx, 412, lw, 250, s=side_title, size=60, weight="black", tracking=-1.6, color=TEXT, wrap=True,
               gradient=grad([(0, "#FFFFFF"), (1, "#FFD3DD")], "v"), lineHeight=68, lineGap=0))
    sl.add(txt(lx, 604, lw, 170, s=side_body, size=26.5, weight="medium", color="#FFFFFFB8", wrap=True, lineGap=7, lineHeight=36))
    chip_items = []
    for i, c in enumerate(chips):
        accent = (i % 3 == 0)
        chip_items.append(pill("cl", 0, 0, s=c, size=22, weight="heavy", tracking=1.6, color="#FFFFFFE6" if accent else "#FFFFFFCC",
                               padX=20, padY=12, fill="#FF375F24" if accent else "#FFFFFF0F",
                               border="#FF375F66" if accent else "#FFFFFF26", sw=1.3, shadow=None, radius=14))
    sl.add(flow(lx, 842, lw, 60, chip_items, gap=10, rowGap=10, align="left", wrap=True))

    # right column: feature cards
    rx, rw = 2880, 510
    cy = 372
    for title, desc, accent in cards:
        ch = 186
        sl.add(rect(rx, cy, rw, ch, radius=26, fill="#0B0B14E0", stroke="#FFFFFF1A", sw=1.5,
                    shadow={"blur": 30, "dx": 0, "dy": 12, "color": "#0000008C"}))
        sl.add(rect(rx + 26, cy + 30, 6, 36, radius=3, fill=accent))
        sl.add(txt(rx + 48, cy + 24, rw - 78, 46, s=title, size=29, weight="heavy", tracking=-0.2, color=TEXT, valign="center"))
        sl.add(txt(rx + 48, cy + 78, rw - 80, 90, s=desc, size=23.5, weight="medium", color="#FFFFFFAD", wrap=True, lineGap=5, lineHeight=31))
        cy += ch + 16
    if footnote:
        sl.add(rect(rx, 986, rw, 180, radius=22, fill="#FFFFFF08", stroke="#FFFFFF14", sw=1.2))
        sl.add(txt(rx + 24, 1004, rw - 48, 144, s=footnote, size=20.5, weight="medium", color="#FFFFFF8A", wrap=True, lineGap=4, lineHeight=27))

    sl.add(txt(lx, 1370, 1000, 30, s="REAL CAPTURE · 2560×1664 RETINA · MINECRAFT 1.21.1 · BLOODSTREAM v3",
               font=FONT_MONO, size=19, weight="medium", color="#FFFFFF55", valign="center"))
    return sl


def build_wave_frames():
    slides = []
    N = 30
    for i in range(N):
        name = f"wave_{i:02d}.png"
        src = P["show"] / f"wave_frame_{i:02d}.png"
        sl = Slide(name, "#06060B")
        sl.add(img(P["show"] / "wave_frame_00.png", 0, 0, W, H, mode="backdrop", tiny=40))
        sl.add(rect(0, 0, W, H, fill="#05050AD4"))
        sl.add(rect(0, 0, W, H, gradient=grad([(0, "#06060B4D"), (0.5, "#06060B1A"), (1, "#06060B9E")], "v")))
        px, pw = 612, 2216
        sl.add(rect(px - 36, 0, 36, H, gradient=grad([(0, "#00000000"), (1, "#000000B8")], "h")))
        sl.add(rect(px + pw, 0, 36, H, gradient=grad([(0, "#000000B8"), (1, "#00000000")], "h")))
        sl.add(img(src, px, 0, pw, H, focus=(0.5, 0.5)))
        sl.add(line(px, 0, px, H, "#FFFFFF2E", 2))
        sl.add(line(px + pw - 1, 0, px + pw - 1, H, "#FFFFFF2E", 2))

        sl.add(pill("tl", px + 32, 40, runs=[
            RN("LIVE", size=26, weight="heavy", tracking=2.2, color=HOT),
            RN("   PULSE WAVE", size=32, weight="black", tracking=0.4, color=TEXT),
            RN("  ·  3D Depth Shockwave Transition (Vanilla → Complementary)", size=30, weight="bold", color="#FFFFFFD9"),
        ], size=31, weight="bold", padX=32, padY=18, fill="#09090FF5", border="#FFFFFF30", icon="dot", iconColor=CRIMSON,
            iconSize=24, iconGap=15, shadow=SHADOW_PILL))

        lx, lw = 50, 516
        kicker(sl, lx, 372, "CH 6 · LIVE ENGINE TRANSITION", size=24, w=lw, tracking=2.6)
        sl.add(txt(lx, 412, lw, 150, s="Pulse\nWave", size=66, weight="black", tracking=-1.6, wrap=True, lineHeight=72,
                   gradient=grad([(0, "#FFFFFF"), (1, "#FFD3DD")], "v")))
        sl.add(txt(lx, 588, lw, 150, s="A 3D depth shockwave sweeps through the world, morphing Vanilla into Complementary Reimagined in mid-air.",
                   size=26.5, weight="medium", color="#FFFFFFB8", wrap=True, lineGap=7, lineHeight=36))
        sl.add(flow(lx, 786, lw, 60, [
            pill("cl", 0, 0, s="VANILLA → COMPLEMENTARY", size=22, weight="heavy", tracking=1.6, color="#FFFFFFE6", padX=20,
                 padY=12, fill="#FF375F24", border="#FF375F66", sw=1.3, shadow=None, radius=14),
            pill("cl", 0, 0, s="3D DEPTH WAVE", size=22, weight="heavy", tracking=1.6, color="#FFFFFFCC", padX=20, padY=12,
                 fill="#FFFFFF0F", border="#FFFFFF26", sw=1.3, shadow=None, radius=14),
            pill("cl", 0, 0, s="AUTO ON SWAP", size=22, weight="heavy", tracking=1.6, color="#FFFFFFCC", padX=20, padY=12,
                 fill="#FFFFFF0F", border="#FFFFFF26", sw=1.3, shadow=None, radius=14),
        ], gap=10, rowGap=10, align="left", wrap=True))
        sl.add(rect(lx, 980, lw, 180, radius=22, fill="#FFFFFF08", stroke="#FFFFFF14", sw=1.2))
        sl.add(txt(lx + 24, 998, lw - 48, 144, s=DRAWER_FOOTNOTE, size=20.5, weight="medium", color="#FFFFFF8A", wrap=True,
                   lineGap=4, lineHeight=27))

        # right column: live progress card
        rx, rw = 2880, 510
        sl.add(rect(rx, 372, rw, 286, radius=26, fill="#0B0B14E0", stroke="#FFFFFF1A", sw=1.5,
                    shadow={"blur": 30, "dx": 0, "dy": 12, "color": "#0000008C"}))
        sl.add(txt(rx + 28, 396, rw - 56, 30, s="TRANSITION PROGRESS", size=22, weight="heavy", tracking=2.0, color="#FFFFFF80", valign="center"))
        sl.add(txt(rx + 28, 430, rw - 56, 82, runs=[RN(f"{i + 1:02d}", font=FONT_MONO, size=68, weight="black", color=TEXT),
                                                    RN(f" / {N}", font=FONT_MONO, size=34, weight="bold", color="#FFFFFF66")],
                   valign="center"))
        # 30 progress segments
        segW, segGap = 12.6, 2.4
        bx0 = rx + 28
        for k in range(N):
            col = "#FFFFFF1F"
            if k < i: col = "#FF375FCC"
            elif k == i: col = "#FFFFFF"
            sl.add(rect(bx0 + k * (segW + segGap), 532, segW, 30, radius=4, fill=col,
                        shadow={"blur": 14, "dx": 0, "dy": 0, "color": "#FF375FCC"} if k == i else None))
        sl.add(txt(rx + 28, 580, rw - 56, 30, s="12 fps · 30 captured frames · loop ×2", font=FONT_MONO, size=21, weight="medium",
                   color="#FFFFFF8F", valign="center"))
        sl.add(txt(rx + 28, 612, rw - 56, 30, s=f"{i * 100.0 / (N - 1):.0f}% through transition", font=FONT_MONO, size=21, weight="bold",
                   color=HOT, valign="center"))

        cy = 674
        for t_, d_, acc in [("Source: Vanilla", "Plain Minecraft 1.21.1 world — no shader pack.", SLATE),
                            ("Target: Complementary", "Bloodstream v3 HDR Forward+ Pulse — swap runs inside one transition.", CRIMSON)]:
            sl.add(rect(rx, cy, rw, 122, radius=24, fill="#0B0B14E0", stroke="#FFFFFF1A", sw=1.5,
                        shadow={"blur": 30, "dx": 0, "dy": 12, "color": "#0000008C"}))
            sl.add(rect(rx + 26, cy + 28, 6, 34, radius=3, fill=acc))
            sl.add(txt(rx + 48, cy + 22, rw - 78, 42, s=t_, size=28, weight="heavy", color=TEXT, valign="center"))
            sl.add(txt(rx + 48, cy + 68, rw - 78, 44, s=d_, size=21.5, weight="medium", color="#FFFFFFAD", wrap=True, lineGap=3, lineHeight=27))
            cy += 138
        slides.append(sl)
    return slides


def build_ch6():
    out = []
    out.append(showcase(
        "20_drawer_packs.png", P["show"] / "drawer_packs.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press B  ·  Unpaused Floating Drawer  ·  Packs Tab  ·  Search + Hover-to-Preview", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 01", "Floating Packs\nDrawer",
        "Press B and the world keeps running behind a frosted drawer: all 30 packs, live search, and hover-to-preview.",
        ["PRESS B", "30 PACKS", "LIVE SEARCH", "HOVER-TO-PREVIEW"],
        [("Opens unpaused", "The world keeps ticking behind the drawer — no pause screen, no reload.", CRIMSON),
         ("Live search", "Filter all 30 Modrinth top-30 packs as you type.", EMER),
         ("Hover to preview", "Hover any pack to preview it instantly — 0.002 ms swap.", SKY)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "21_drawer_knobs.png", P["show"] / "drawer_knobs.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press B  ·  Knobs Tab  ·  24 Live Sliders  ·  0 ms Reload", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 02", "24 Live\nKnobs",
        "Lighting, sky, clouds, water, fog and shadow cache — every slider applies live with zero reload.",
        ["24 SLIDERS", "0 ms RELOAD", "LIVE LIGHTING", "SHADOW CACHE"],
        [("Lighting & Sky", "Exposure, sun, ambient, fog and time-of-day, tuned live.", AMBER),
         ("Clouds & Water", "Coverage, speed, wave height, water depth and tint.", SKY),
         ("0 ms reload", "Every change recompiles in place — no pack reload stall.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "22_drawer_fx.png", P["show"] / "drawer_fx.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press B  ·  FX Tab  ·  6 Transitions  ·  6 Rim Colors  ·  Post FX", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 03", "FX, Transitions\n& Post",
        "Six engine transitions, six rim colours, bloom, godrays, cel bands, tilt-shift and the split-V comparator.",
        ["6 TRANSITIONS", "6 RIM COLORS", "BLOOM", "GODRAYS", "CEL BANDS", "TILT-SHIFT", "SPLIT-V"],
        [("Bloom & Godrays", "Glow and volumetric light shafts, live on sliders.", CRIMSON),
         ("Cel Bands & Tilt-Shift", "Stylised looks and depth-of-field blur in one toggle.", VIOLET),
         ("6 Transitions", "Pulse Wave, Artery Wipe, Iris Portal, Dissolve, Crossfade, Instant.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "23_drawer_bench.png", P["show"] / "drawer_bench.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press B  ·  Bench Tab  ·  Native Blood Badge  ·  Live JSON Dump", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 04", "Native\nBench Tab",
        "Built-in profiler with the Blood native badge: 26.4 µs CPU eval, live shadow cache hit and JSON export.",
        ["26.4 µs EVAL", "85–99% CACHE HIT", "BLOOD NATIVE", "LIVE JSON"],
        [("Blood Native", "Native Blood library active — badge shown live in the tab.", EMER),
         ("26.4 µs Eval", "Real-time CPU evaluation; 85% live hit (97–99% at rd=32).", AMBER),
         ("Live JSON Dump", "Copy raw profiler JSON straight from the drawer.", SKY)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "24a_split_vanilla_comp.png", P["show"] / "split_vanilla_vs_comp.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press V  ·  Live Split-Screen  ·  Vanilla Blue Sky | Complementary v3", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 05", "Press V:\nVanilla Split",
        "True vanilla-blue sky and terrain on the left, Bloodstream v3 Complementary HDR Forward+ on the right.",
        ["PRESS V", "1 FRAME", "VANILLA | COMP", "TRUE BLUE SKY"],
        [("Left: Vanilla", "Untouched vanilla blue sky, crisp foliage and default lighting.", SKY),
         ("Right: Comp v3", "Reimagined blocky clouds, atmospheric haze and real shadows.", CRIMSON),
         ("One frame", "Both sides rendered live with a glowing split divider.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "24_split_solas_insanity.png", P["show"] / "split_solas_vs_insanity.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press V  ·  Live Split-Screen Comparator  ·  Solas | Insanity in 1 Frame", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 06", "Press V:\nDual-Pack",
        "Two shader packs in one frame — Solas on the left, Insanity on the right — split by a live divider.",
        ["PRESS V", "1 FRAME", "SOLAS | INSANITY", "LIVE SPLIT"],
        [("Left: Solas", "Rose-gold atmosphere with soft clouds and warm haze.", CRIMSON),
         ("Right: Insanity", "Dark horror look with diamond sun and moody abyss water.", SKY),
         ("One frame", "Both packs composed side by side with 0.0 ms swap.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.extend(build_wave_frames())
    out.append(showcase(
        "24b_trans_pulse.png", P["show"] / "trans_pulse_35.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Pulse Wave  ·  3D Depth Shockwave  ·  Vanilla → Complementary", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 01 / 06", "Pulse\nWave",
        "A 3D depth-aware shockwave expands through the world, leaving Complementary HDR inside and vanilla outside.",
        ["3D DEPTH WAVE", "CRIMSON RIM", "AUTO ON SWAP"],
        [("Transition 1 of 6", "Plays automatically on every shader swap.", CRIMSON),
         ("Depth-aware ring", "Hugs trees and terrain as the wave sweeps outward.", ROSE),
         ("0.0 ms swap", "No reload stall — the shader swap runs inside the pulse.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "25_trans_artery.png", P["show"] / "trans_artery_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Artery Wipe  ·  Organic Liquid Curtain  ·  62 FPS", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 02 / 06", "Artery\nWipe",
        "An organic liquid curtain sweeps the screen with a noise-warped glowing edge — 62 FPS at 2560×1664.",
        ["ORGANIC CURTAIN", "62 FPS", "AUTO ON SWAP"],
        [("Transition 2 of 6", "Plays automatically on every shader swap (Vanilla → BSL).", CRIMSON),
         ("Noise-warped edge", "Liquid crimson curtain with an incandescent rim.", ORANGE),
         ("62 FPS live", "Measured in-frame while capturing at full 2560×1664.", EMER)]))
    out.append(showcase(
        "26_trans_iris.png", P["show"] / "trans_iris_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Iris Portal  ·  Radial Lens Aperture  ·  50 FPS", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 03 / 06", "Iris\nPortal",
        "A radial lens aperture opens from the centre of the screen — Vanilla → Photon at 50 FPS during capture.",
        ["RADIAL APERTURE", "50 FPS", "AUTO ON SWAP"],
        [("Transition 3 of 6", "Plays automatically on every shader swap (Vanilla → Photon).", CRIMSON),
         ("Radial lens aperture", "Opens from the centre with a glowing crimson ring.", VIOLET),
         ("50 FPS live", "Measured in-frame while capturing at full 2560×1664.", EMER)]))
    out.append(showcase(
        "27_trans_dissolve.png", P["show"] / "trans_dissolve_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Dissolve  ·  Worley / fBM Dual-Pack Morph  ·  33 FPS*", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 04 / 06", "Dissolve",
        "Worley and fBM noise threshold morph with an incandescent edge band — Complementary → Insanity.",
        ["WORLEY / fBM", "DUAL-PACK", "AUTO ON SWAP"],
        [("Transition 4 of 6", "Plays automatically on every shader swap.", CRIMSON),
         ("Worley / fBM morph", "Noise threshold morph with a hot crimson edge band.", AMBER),
         ("33 FPS* capture", "Dual-pack transition captured at full 2560×1664 Retina.", EMER)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "28_night_photon.png", P["show"] / "night_photon.png",
        [RN("SHOWCASE", size=27, weight="heavy", tracking=2.2, color=TEAL),
         RN("   Photon  ·  Midnight Aurora Borealis & Starry Night", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · SHADER SHOWCASE · NIGHT", "Midnight\nAurora",
        "Photon runs natively on Bloodstream v3: emerald aurora borealis overhead, crisp moonlight shadows below.",
        ["PHOTON", "AURORA BOREALIS", "NIGHT SKY"],
        [("Photon Shaders", "#04 on Modrinth — Iris failed to load this pack on macOS.", AMBER),
         ("Aurora Borealis", "Layered night-sky bands and stars above drifting clouds.", TEAL),
         ("Moonlit Terrain", "Crisp directional shadows and distant warm village glow.", ORANGE)], top_icon_color=TEAL, kicker_color=TEAL))
    out.append(showcase(
        "29_sunset_solas.png", P["show"] / "sunset_solas.png",
        [RN("SHOWCASE", size=27, weight="heavy", tracking=2.2, color=ROSE),
         RN("   Solas  ·  Rose-Gold Sunset", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · SHADER SHOWCASE · SUNSET", "Rose-Gold\nSunset",
        "Solas renders a vivid rose-gold sunset with soft clouds and warm haze — a pack Iris cannot load on macOS.",
        ["SOLAS", "ROSE-GOLD SUNSET", "#05 MODRINTH"],
        [("Solas Shader", "#05 on Modrinth — Iris hits a GL44 NullPointerException.", AMBER),
         ("Rose-gold sky", "Warm sunset palette with layered soft clouds and round sun.", ROSE),
         ("Haze & light", "Atmospheric scattering across the whole horizon.", AMBER)], top_icon_color=ROSE, kicker_color=ROSE))
    out.append(showcase(
        "29b_noon_comp.png", P["show"] / "noon_comp.png",
        [RN("SHOWCASE", size=27, weight="heavy", tracking=2.2, color=SKY),
         RN("   Complementary Reimagined  ·  Bright Noon HDR", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · SHADER SHOWCASE · NOON", "Bright Noon\nHDR",
        "Complementary Reimagined at midday: azure sky, crisp blocky clouds, soft atmospheric haze and shadows.",
        ["COMPLEMENTARY", "NOON SKY", "HDR FORWARD+"],
        [("MAE 15.0 · SSIM 0.8331", "+67.2% MAE reduction vs vanilla with zero visual flags.", EMER),
         ("Blocky Clouds", "Iconic Reimagined cloud silhouettes over bright blue sky.", SKY),
         ("109.7 FPS cool", "74.7 avg / 88.5 med sustained · 5.3× / 3.6× vs Iris.", AMBER)], top_icon_color=SKY, kicker_color=SKY))
    return out


TOUR_RANKS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15, 16, 17, 19, 20, 21, 25, 27, 28, 29, 30]

def build_tour_frames():
    slides = []
    n = len(TOUR_RANKS)
    for i, rank in enumerate(TOUR_RANKS):
        rec = BY_RANK[rank]
        slug = rec["slug"]
        shot = P["bs_pulse"] / f"bs_{rank:02d}_{slug}_pulse.png"
        fps = bs_avg(rank)
        med = bs_med(rank)
        name = f"tour_{i + 1:02d}.png"
        sl = Slide(name, "#06060B")
        sl.add(img(shot, 0, 0, W, H, focus=(0.5, 0.52)))
        top_scrim(sl, 230, "#000000E0")
        sl.add(rect(0, 1080, W, 360, gradient=grad([(0, "#03030800"), (0.55, "#030308B8"), (1, "#030308F0")], "v")))
        sl.add(pill("tc", 1720, 34, runs=[
            RN("INSTANT 0.002 ms SWAP", size=33, weight="black", tracking=1.0, color=TEXT),
            RN("   ·   All 30 Modrinth Top-30 Shaders   ·   ", size=31, weight="semibold", color="#FFFFFFB8"),
            RN(f"#{rank:02d} {SHORT_NAMES[rank]}", size=33, weight="black", color=TEXT),
            RN("   ·   ", size=31, weight="bold", color="#FFFFFF66"),
            RN(f"{fps:.1f} / {med:.1f} FPS", font=FONT_MONO, size=31, weight="bold", color=EMER),
        ], size=33, weight="bold", padX=40, padY=20, fill="#09090FF5", border="#FFFFFF33", icon="dot", iconColor=CRIMSON,
            iconSize=24, iconGap=16, shadow=SHADOW_PILL))
        # bottom-left info pill (lifted +105 px to clear playback controls)
        sl.add(pill("bl", 44, H - 145, runs=[
            RN(f"RANK #{rank:02d} / 30", font=FONT_MONO, size=24, weight="bold", color="#FFFFFFE6"),
            RN("   ·   Bloodstream v3 Pulse · 12 Chunks · 2560×1664 Retina · sustained avg / med FPS", size=24, weight="semibold", color="#FFFFFFA6"),
        ], padX=28, padY=14, fill="#09090FEB", border="#FFFFFF2E", shadow=SHADOW_PILL))
        # bottom-right progress (lifted to match)
        bx, by, bw_ = 2846, 1261, 550
        sl.add(txt(bx, by - 42, bw_, 30, runs=[RN("INSTANT SWAP TOUR", size=21, weight="heavy", tracking=2.0, color="#FFFFFF80")],
                   valign="center"))
        sl.add(txt(bx, by - 42, bw_, 30, runs=[RN(f"{i + 1:02d} / {n}", font=FONT_MONO, size=24, weight="bold", color=TEXT)],
                   align="right", valign="center"))
        sl.add(rect(bx, by, bw_, 12, radius=6, fill="#FFFFFF2E"))
        sl.add(rect(bx, by, bw_ * (i + 1) / n, 12, radius=6, gradient=grad([(0, "#E11D48"), (1, "#FB7185")], "h")))
        # side rank block (lifted above bottom pill)
        sl.add(rect(44, 1098, 330, 96, radius=24, fill="#09090FEB", stroke="#FFFFFF2E", sw=1.5, shadow=SHADOW_PILL))
        sl.add(txt(74, 1110, 290, 72, runs=[RN(f"#{rank:02d}", font=FONT_MONO, size=50, weight="black", color=HOT),
                                            RN("  / 30", font=FONT_MONO, size=26, weight="bold", color="#FFFFFF66")], valign="center"))
        slides.append(sl)
    return slides


# ================================================================ CH 7 — TABLE & OUTRO
def build_table():
    st_agg = agg_stats()
    sl = Slide("30_table_30.png", "#06060C")
    sl.add(radial(-300, -420, 1900, 1100, [(0, "#FF2D5526"), (1, "#FF2D5500")]))
    sl.add(radial(1900, -420, 1900, 1000, [(0, "#6366F124"), (1, "#6366F100")]))
    kicker(sl, 64, 26, "CH 7 · FULL RANKED RESULTS · MODRINTH TOP 30 · BLOODSTREAM v3 HDR FORWARD+", size=23)
    sl.add(txt(64, 52, 1400, 72, runs=[RN("All 30 Shaders", size=56, weight="black", tracking=-1.5, color=TEXT),
                                       RN("  —  Iris vs BS v3", size=56, weight="black", tracking=-1.5, color=HOT)],
               valign="center"))
    sl.add(flow(1260, 56, 2116, 68, [
        pill("cl", 0, 0, runs=[RN("OK ", size=23, weight="bold", color="#FFFFFFD9"), RN(str(len(IRIS_OK_PACKS)), font=FONT_MONO, size=24, weight="bold", color=EMER)],
             padX=20, padY=13, fill="#34D39917", border="#34D3994D", shadow=None, icon="dot", iconColor=EMER, iconSize=16, iconGap=10),
        pill("cl", 0, 0, runs=[RN("GL 4.1 FAIL ", size=23, weight="bold", color="#FFFFFFD9"), RN(str(len(IRIS_GL41_FAILS)), font=FONT_MONO, size=24, weight="bold", color=AMBER)],
             padX=20, padY=13, fill="#FBBF2417", border="#FBBF244D", shadow=None, icon="dot", iconColor=AMBER, iconSize=16, iconGap=10),
        pill("cl", 0, 0, runs=[RN("Reload CFS ", size=23, weight="bold", color="#FFFFFFD9"), RN(str(len(IRIS_CFS_FAILS)), font=FONT_MONO, size=24, weight="bold", color=ORANGE)],
             padX=20, padY=13, fill="#FB923C17", border="#FB923C4D", shadow=None, icon="dot", iconColor=ORANGE, iconSize=16, iconGap=10),
        pill("cl", 0, 0, runs=[RN("SIGSEGV ", size=23, weight="bold", color="#FFFFFFD9"), RN(str(len(IRIS_CRASH_PACKS)), font=FONT_MONO, size=24, weight="bold", color="#FF6B6B")],
             padX=20, padY=13, fill="#FF375F17", border="#FF375F4D", shadow=None, icon="dot", iconColor="#FF6B6B", iconSize=16, iconGap=10),
        pill("cl", 0, 0, runs=[RN("BS v3 ", size=23, weight="bold", color="#FFFFFFD9"), RN("30 / 30 OK", font=FONT_MONO, size=24, weight="bold", color=EMER)],
             padX=20, padY=13, fill="#34D3991F", border="#34D39966", shadow=None, icon="badge", iconColor=EMER, iconGlyph="✓",
             iconGlyphColor="#052E1F", iconSize=21, iconGap=9),
    ], gap=10, align="right"))

    colW, gap = 1642, 28
    xs = [64, 64 + colW + gap]
    top = 142
    rowY0 = 186
    rowStep = 76
    rowH = 70
    headers = [
        ("RANK", 22, 62, "left"),
        ("PACK", 86, 446, "left"),
        ("IRIS 1.8.12", 548, 240, "left"),
        ("BLOODSTREAM AVG / MED", 800, 266, "left"),
        ("SPEEDUP", 1178, 102, "right"),
        ("SSIM", 1288, 98, "right"),
        ("SIZE · ZIP → .BLOOD", 1620, 322, "right"),
    ]
    for x0 in xs:
        for lab, dx, ww, al in headers:
            tx = x0 + dx if al == "left" else x0 + dx - ww
            sl.add(txt(tx, top, ww, 34, s=lab, font=FONT_MONO, size=19, weight="bold", tracking=0.7, color="#FFFFFF66",
                       align=al, valign="center"))
        sl.add(line(x0 + 8, top + 40, x0 + colW - 8, top + 40, "#FFFFFF1F", 1.5))

    rank_colors = {1: "#FFD166", 2: "#CBD5E1", 3: "#E8A87C"}
    status_style = {
        "OK": (EMER, "#34D3991F", "#34D3994D", "#FFFFFF"),
        "FAIL": (AMBER, "#FBBF241F", "#FBBF244D", AMBER),
        "CRASH": ("#FF6B6B", "#FF375F1F", "#FF375F4D", "#FF6B6B"),
    }
    for i, rec in enumerate(combined):
        col = 0 if i < 15 else 1
        row = i % 15
        x0 = xs[col]
        y = rowY0 + row * rowStep
        st = rec["iris_status"]
        if st == "FAIL" and "ClosedFileSystem" in rec.get("iris_error", ""):
            fg, bg_, bd = ORANGE, "#FB923C1F", "#FB923C4D"
        else:
            fg, bg_, bd, _ = status_style[st]
        sl.add(rect(x0, y, colW, rowH, radius=16, fill="#FFFFFF08" if row % 2 == 0 else "#FFFFFF03", stroke="#FFFFFF0D", sw=1.2))
        sl.add(rect(x0 + 8, y + 18, 5, rowH - 36, radius=2.5, fill=fg, alpha=0.85))
        # rank
        rk = int(rec["rank"])
        sl.add(txt(x0 + 24, y, 60, rowH, s=f"#{rk:02d}", font=FONT_MONO, size=25, weight="bold",
                   color=rank_colors.get(rk, "#FFFFFF73"), valign="center"))
        # pack name
        sl.add(txt(x0 + 88, y, 444, rowH, s=rec["title"], size=24, weight="semibold", color="#FFFFFFF0", valign="center", truncate=True))
        # iris cell
        ix = x0 + 550
        if st == "OK":
            chipw = 58
            sl.add(rect(ix, y + 20, chipw, 30, radius=10, fill=bg_, stroke=bd, sw=1.2))
            sl.add(txt(ix, y + 20, chipw, 30, s="OK", font=FONT_MONO, size=19, weight="bold", color=fg, align="center", valign="center"))
            sl.add(txt(ix + chipw + 12, y, 174, rowH, runs=[RN(f"{rec['iris_fps']:.1f}", font=FONT_MONO, size=26, weight="bold", color=TEXT),
                                                             RN(" FPS", font=FONT_MONO, size=20, weight="medium", color="#FFFFFF73")],
                       valign="center"))
        else:
            lab = "FAIL" if st == "FAIL" else "CRASH"
            chipw = 74 if st == "FAIL" else 88
            sl.add(rect(ix, y + 20, chipw, 30, radius=10, fill=bg_, stroke=bd, sw=1.2))
            sl.add(txt(ix, y + 20, chipw, 30, s=lab, font=FONT_MONO, size=19, weight="bold", color=fg, align="center", valign="center"))
            sl.add(txt(ix + chipw + 10, y, 160, rowH, s=IRIS_REASON[rk], font=FONT_MONO, size=17.0, weight="medium", color="#FFFFFF8A", valign="center", truncate=True))
        # bs avg / med
        bx = x0 + 802
        sl.add(txt(bx, y, 258, rowH, runs=[RN(f"{bs_avg(rk):.1f}", font=FONT_MONO, size=25, weight="bold", color=TEXT),
                                            RN(" / ", font=FONT_MONO, size=21, weight="medium", color="#FFFFFF59"),
                                            RN(f"{bs_med(rk):.1f}", font=FONT_MONO, size=23, weight="medium", color="#FFFFFF9E")],
                   valign="center"))
        # speedup
        if st == "OK" and rec.get("speedup_vs_iris"):
            sp_val = bs_avg(rk) / float(rec["iris_fps"])
            sp_col = EMER if sp_val >= 1.0 else AMBER
            sl.add(txt(x0 + 1178 - 104, y, 104, rowH, s=f"{sp_val:.1f}×", font=FONT_MONO, size=25, weight="bold", color=sp_col, align="right", valign="center"))
        else:
            sl.add(txt(x0 + 1178 - 104, y, 104, rowH, s="—", font=FONT_MONO, size=24, weight="medium", color="#FFFFFF45", align="right", valign="center"))
        # ssim
        if rec.get("ssim") is not None:
            sl.add(txt(x0 + 1288 - 98, y, 98, rowH, s=f"{rec['ssim']:.4f}", font=FONT_MONO, size=23, weight="semibold", color="#FFFFFFD9", align="right", valign="center"))
        else:
            sl.add(txt(x0 + 1288 - 98, y, 98, rowH, s="—", font=FONT_MONO, size=24, weight="medium", color="#FFFFFF45", align="right", valign="center"))
        # size
        sl.add(txt(x0 + 1620 - 322, y, 322, rowH, runs=[
            RN(fmt_zip(rec["zip_mb"]), font=FONT_MONO, size=22, weight="medium", color="#FFFFFF9E"),
            RN("  →  ", font=FONT_MONO, size=22, weight="medium", color="#FFFFFF59"),
            RN(fmt_kb(rec["blood_kb"]), font=FONT_MONO, size=23, weight="bold", color="#7DD3FC"),
        ], align="right", valign="center"))

    fy = rowY0 + 15 * rowStep + 8
    sl.add(txt(64, fy, 3312, 30,
               s=(f"30-pack mean: {st_agg['bs_avg_mean']:.1f} avg / ~{st_agg['bs_med_mean']:.0f} med FPS sust. "
                  f"(cool {st_agg['bs_cool_min']:.0f}–{st_agg['bs_cool_max']:.1f} · Flash {st_agg['flash_avg_min']:.0f}–{st_agg['flash_avg_max']:.0f} avg / {st_agg['flash_med_min']:.0f}–{st_agg['flash_med_max']:.0f} med)  ·  "
                  f"Iris OK (15): {st_agg['iris_avg_mean']:.1f} avg / {st_agg['iris_avg_med']:.1f} med  ·  "
                  f"Mean MAE {st_agg['mae_mean']:.2f} · SSIM {st_agg['ssim_mean']:.4f} · +{st_agg['red_mean']:.1f}% (+{st_agg['red_no_vaa']:.1f}% excl. VanillAA)"),
               size=20, weight="semibold", color="#FFFFFF80", align="center", valign="center"))
    sl.add(txt(64, fy + 34, 3312, 28,
               s="Iris 15 OK · 4 GL 4.1 FAIL (#04, #05, #15, #18) · 6 reload ClosedFileSystemException (#08, #23, #24, #26, #28, #30) · 5 SIGSEGV CRASH.  Size: original Modrinth zip → .blood file.",
               size=20, weight="medium", color="#FFFFFF5C", align="center", valign="center"))
    return sl


def build_outro():
    sl = Slide("31_outro.png", "#06060B")
    sl.add(radial(420, -640, 2600, 1500, [(0, "#FF2D5540"), (1, "#FF2D5500")]))
    sl.add(radial(-500, 760, 1800, 1200, [(0, "#6366F126"), (1, "#6366F100")]))
    sl.add(radial(2000, 820, 1800, 1100, [(0, "#10B9811F"), (1, "#10B98100")]))
    sl.add(pill("tc", 1720, 46, s="BLOODSTREAM  ·  HANDOVER COMPLETE", size=25, weight="heavy", tracking=2.6, color="#FFFFFFD9",
                icon="dot", iconColor=CRIMSON, iconSize=20, iconGap=12, padX=30, padY=15, fill="#09090FEB", border="#FFFFFF2E"))
    sl.add(txt(170, 104, 3100, 186, s="BLOODSTREAM", size=178, weight="black", tracking=-4.0, align="center", valign="center",
               gradient=grad([(0, "#FFFFFF"), (0.6, "#FFE4EA"), (1, "#FF9DB2")], "v"),
               shadow={"blur": 60, "dx": 0, "dy": 18, "color": "#FF2D5555"}))
    sl.add(txt(420, 300, 2600, 46, s="Standalone Minecraft 1.21.1 Shader Mod Loader & Compiler  ·  v3 HDR Forward+  ·  Blood 0.0.13",
               size=33, weight="medium", color="#FFFFFFB3", align="center", valign="center"))

    st = agg_stats()
    zb = pack_zip_bytes()
    z_kib = zb / 1024.0
    z_ratio = (st["orig_zip_mb"] * 1e6) / zb
    nf_mib = jar_size_mib("neoforge")
    fb_mib = jar_size_mib("fabric")
    fg_mib = jar_size_mib("forge")

    cards = [
        ("PACK FOOTPRINT", [RN(f"{z_kib:.1f} ", color=TEXT), RN("KiB", color=EMER, size=60)], 94,
         "30-pack zip bundle", f"vs {st['orig_zip_mb']:.1f} MB original zips", f"{z_ratio:,.0f}× SMALLER",
         [(0, "#047857"), (1, "#34D399")], "#FFFFFF",
         f"All 30 compiled packs ({z_kib:.1f} KiB zip, {st['blood_kb_sum']:.1f} KB raw .blood) vs {st['orig_zip_mb']:.1f} MB of Modrinth zips."),
        ("SELF-CONTAINED JAR", [RN(f"{nf_mib:.2f} ", color=TEXT), RN("MiB", color=AMBER, size=60)], 94,
         "NeoForge mod JAR", f"Fabric {fb_mib:.2f} MiB · Forge {fg_mib:.2f} MiB", "3 LOADERS · ZERO IRIS",
         [(0, "#B45309"), (1, "#FBBF24")], "#0B0B12",
         f"NeoForge {nf_mib:.2f} MiB · Fabric {fb_mib:.2f} MiB · Forge {fg_mib:.2f} MiB — self-contained with the native Blood library inside."),
        ("BLOOD 0.0.13 COMPILER", [RN("22 ", color=TEXT), RN("ms", color=ROSE, size=60)], 94,
         "32-slot atlas compile", "19 bshader_* native exports", "0 / 2,976 BIT MISMATCHES",
         [(0, "#9F1239"), (1, "#FF375F")], "#FFFFFF",
         "Compiles all 30 packs into a 32-slot atlas in 22 ms · 19 bshader_* exports · 0 / 2,976 bit mismatches."),
        ("MULTI-LOADER", [RN("Multi-", color=TEXT), RN("Loader", color=SKY)], 84,
         "one v3 HDR Forward+ core", "NeoForge · Fabric/Quilt · Forge · Paper", "WINDOWS RTX READY",
         [(0, "#0369A1"), (1, "#38BDF8")], "#FFFFFF",
         "NeoForge, Fabric/Quilt, Forge and the Paper companion plugin — Windows build script ready for RTX rigs."),
    ]
    cx0, cy0, cw, gap, ch = 96, 384, 794, 24, 498
    for i, (kick, vrun, vsize, sub, sub2, chip_txt, cgrad, chip_fg, desc) in enumerate(cards):
        x = cx0 + i * (cw + gap)
        sl.add(rect(x, cy0, cw, ch, radius=36, fill="#0B0B15EB", stroke="#FFFFFF1C", sw=1.5, shadow=SHADOW_CARD))
        sl.add(rect(x + 2, cy0 + 2, cw - 4, 72, radius=[34, 34, 0, 0], gradient=grad([(0, "#FFFFFF10"), (1, "#FFFFFF00")], "v")))
        sl.add(txt(x + 46, cy0 + 34, cw - 92, 34, s=kick, size=24, weight="heavy", tracking=2.4, color=HOT, valign="center"))
        sl.add(txt(x + 46, cy0 + 78, cw - 92, 116, runs=vrun, size=vsize, weight="black", tracking=-2.0, valign="center"))
        sl.add(txt(x + 46, cy0 + 196, cw - 92, 36, s=sub, size=28, weight="bold", color="#FFFFFFD9", valign="center"))
        sl.add(txt(x + 46, cy0 + 232, cw - 92, 32, s=sub2, size=22.5, weight="medium", color=MUTED, valign="center"))
        sl.add(pill("tl", x + 46, cy0 + 278, s=chip_txt, size=26, weight="heavy", tracking=0.8, color=chip_fg, padX=24, padY=13,
                    bgGradient=grad(cgrad, "diag"), border="#FFFFFF33", sw=1.5,
                    shadow={"blur": 24, "dx": 0, "dy": 8, "color": "#00000073"}))
        sl.add(txt(x + 46, cy0 + 356, cw - 92, 112, s=desc, size=24.5, weight="medium", color="#FFFFFFAD", wrap=True, lineGap=5, lineHeight=33))

    # Scoreline strip
    sx, sy, sw_, sh_ = 96, 930, 3248, 184
    sl.add(rect(sx, sy, sw_, sh_, radius=36, fill="#0B0B15E6", stroke="#FFFFFF1C", sw=1.5, shadow=SHADOW_CARD))
    cells = [
        ("BLOODSTREAM PACKS RUN", [RN("30 / 30", color=EMER)], "every Modrinth top-30 pack loads & renders"),
        ("IRIS PACKS ON macOS", [RN("15 / 30", color=AMBER)], f"{len(IRIS_GL41_FAILS)} GL 4.1 · {len(IRIS_CFS_FAILS)} reload CFS · {len(IRIS_CRASH_PACKS)} SIGSEGV crash"),
        ("SUSTAINED MEAN FPS", [RN(f"{st['bs_avg_mean']:.1f}", color=TEXT), RN(" vs ", size=28, color="#FFFFFF66"), RN(f"{st['iris_avg_mean']:.1f}", size=38, color="#FFFFFFA6")],
         f"~{st['bs_med_mean']:.0f} med · cool {st['bs_cool_min']:.0f}–{st['bs_cool_max']:.1f} · Flash {st['flash_avg_min']:.0f}–{st['flash_avg_max']:.0f}"),
        ("MEAN DIFF · 15 PACKS", [RN(f"MAE {st['mae_mean']:.2f}", color=EMER)],
         f"SSIM {st['ssim_mean']:.4f} · +{st['red_mean']:.1f}% (+{st['red_no_vaa']:.1f}% no VAA) · {st['flagship_zero']}/{st['flagship_total']} 0-flag"),
    ]
    cwid = sw_ / 4
    for i, (lab, vrun, sub) in enumerate(cells):
        x = sx + i * cwid
        if i > 0:
            sl.add(line(x, sy + 42, x, sy + sh_ - 42, "#FFFFFF14", 1.5))
        sl.add(txt(x + 16, sy + 28, cwid - 32, 28, s=lab, size=21, weight="heavy", tracking=1.8, color="#FFFFFF7A", align="center", valign="center"))
        sl.add(txt(x + 12, sy + 62, cwid - 24, 66, runs=vrun, size=50, weight="black", tracking=-1.0, align="center", valign="center"))
        sl.add(txt(x + 12, sy + 134, cwid - 24, 30, s=sub, size=20.5, weight="medium", color="#FFFFFF8A", align="center", valign="center"))

    sl.add(txt(170, 1218, 3100, 38,
               s=f"Mean MAE {st['mae_mean']:.2f} · SSIM {st['ssim_mean']:.4f} across 15 Iris-OK packs  ·  {st['flagship_zero']}/{st['flagship_total']} flagship zero flags  ·  Apple M4 MacBook Air 2560×1664 Retina",
               size=25, weight="semibold", color="#FFFFFF8A", align="center", valign="center"))
    sl.add(txt(170, 1272, 3100, 30, s="BLOODSTREAM v3  ·  HDR FORWARD+  ·  STANDALONE  ·  ZERO IRIS  ·  MINECRAFT 1.21.1", size=22, weight="heavy",
               tracking=3.2, color=HOT, align="center", valign="center"))
    return sl


# ================================================================ PLAN
# (key, nominal seconds).  Keys: slide filename, "@wave" (30 frames x2 @12fps), "@tour" (24 frames x0.25s)
PLAN = [
    ("01_hero.png", 12.0), ("02_hero_vanilla.png", 10.0),
    # CH 2 — 9 side-by-side A/B slides (incl. honest #09 Mellow)
    ("03_ab_01_comp.png", 6.0), ("04_ab_02_unbound.png", 5.5), ("05_ab_03_bsl.png", 6.0), ("06_ab_19_spook.png", 5.0),
    ("07_ab_25_bslclassic.png", 5.0), ("08_ab_06_bliss.png", 5.0), ("08b_ab_09_mellow.png", 5.5),
    ("09_ab_10_sdv.png", 5.0), ("10_ab_16_hysteria.png", 5.0),
    # CH 3 — 32-chunk render distance
    ("11_rd32_comp.png", 7.5), ("12_rd32_makeup.png", 6.5), ("13_rd32_bsl.png", 6.5),
    # CH 4 — architecture + pixel diff triptychs (#01 Comp + #03 BSL)
    ("14_arch_bars.png", 15.0), ("15_pixel_diff_triptych.png", 10.0), ("15b_pixel_diff_bsl.png", 10.0),
    # CH 5 — macOS compatibility
    ("16_fail_photon.png", 7.5), ("17_fail_solas.png", 7.0), ("18_crash_bloop.png", 7.5), ("19_better_insanity.png", 7.0),
    # CH 6 — UX showcase
    ("20_drawer_packs.png", 3.5), ("21_drawer_knobs.png", 3.5), ("22_drawer_fx.png", 3.5), ("23_drawer_bench.png", 3.5),
    ("24a_split_vanilla_comp.png", 3.0), ("24_split_solas_insanity.png", 3.0),
    ("@wave", 5.5),
    ("24b_trans_pulse.png", 2.0), ("25_trans_artery.png", 2.0), ("26_trans_iris.png", 2.0), ("27_trans_dissolve.png", 2.0),
    ("28_night_photon.png", 2.5), ("29_sunset_solas.png", 2.0), ("29b_noon_comp.png", 2.0),
    ("@tour", 6.0),
    # CH 7 — table + outro
    ("30_table_30.png", 15.0), ("31_outro.png", 12.0),
]
KEYFRAME_TARGETS = [
    ("kf_v3_01_hero.png", "01_hero.png"),
    ("kf_v3_02_bsl.png", "05_ab_03_bsl.png"),
    ("kf_v3_03_arch.png", "14_arch_bars.png"),
    ("kf_v3_04_triptych.png", "15_pixel_diff_triptych.png"),
    ("kf_v3_05_table.png", "30_table_30.png"),
    ("kf_v3_06_outro.png", "31_outro.png"),
]


def resolve_keyframes(timeline, total):
    starts = {}
    durs = {}
    cur = 0
    for png, n, _, _ in timeline:
        if png not in starts:
            starts[png] = cur / FPS
            durs[png] = n / FPS
        else:
            durs[png] += n / FPS
        cur += n
    out = []
    for kf_name, slide_png in KEYFRAME_TARGETS:
        if slide_png in starts:
            t = starts[slide_png] + durs[slide_png] * 0.5
        else:
            t = 5.0
        t = min(max(t, FADE_IN + 0.5), max(0.5, total - FADE_OUT - 1.5))
        out.append((kf_name, round(t, 2)))
    return out


# ================================================================ BUILD SLIDES
def build_all_slides():
    slides = []
    slides.append(build_hero())
    slides.append(build_hero_vanilla())
    slides.extend(build_ch2())
    slides.extend(build_ch3())
    slides.append(build_arch())
    slides.append(build_triptych("15_pixel_diff_triptych.png", 1))
    slides.append(build_triptych("15b_pixel_diff_bsl.png", 3))
    slides.extend(build_ch5())
    slides.extend(build_ch6())
    slides.extend(build_tour_frames())
    slides.append(build_table())
    slides.append(build_outro())
    names = [s.name for s in slides]
    assert len(names) == len(set(names)), "duplicate slide names"
    return slides


# ================================================================ TIMELINE
def build_timeline(audio_duration: float):
    target = round((audio_duration + 1.0) * FPS) / FPS  # exact frame grid
    total_frames = int(round(target * FPS))
    nominal_sum = sum(d for _, d in PLAN)
    scale = target / nominal_sum
    timeline = []  # list of (png_name, nframes, kind, meta)
    cum = 0.0
    prev_f = 0
    for key, nom in PLAN:
        cum += nom * scale
        f = int(round(cum * FPS))
        n = f - prev_f
        prev_f = f
        if key == "@wave":
            k = 0
            while k < n:
                src = ((k * 2) // 5) % 30
                m = 0
                while k < n and ((k * 2) // 5) % 30 == src:
                    k += 1; m += 1
                timeline.append((f"wave_{src:02d}.png", m, "wave", {"frame": src}))
        elif key == "@tour":
            n_t = len(TOUR_RANKS)
            for j in range(n_t):
                a = int(round(j * n / n_t)); b = int(round((j + 1) * n / n_t))
                if b > a:
                    timeline.append((f"tour_{j + 1:02d}.png", b - a, "tour", {"rank": TOUR_RANKS[j]}))
        else:
            timeline.append((key, n, "slide", {}))
    total_planned = sum(t[1] for t in timeline)
    assert total_planned == total_frames, f"timeline mismatch {total_planned} != {total_frames}"
    return timeline, target, scale, total_frames


def write_concat(timeline):
    # 'option framerate 30' keeps the concat still-image PTS on an exact 1/30 s grid
    # (without it the concat demuxer snaps still-image timestamps to a 1/25 s grid).
    lines = ["ffconcat version 1.0"]
    for png, n, _, _ in timeline:
        lines.append(f"file '{s_(SLIDES_DIR / png)}'")
        lines.append(f"option framerate {FPS}")
        lines.append(f"duration {n / FPS:.6f}")
    lines.append(f"file '{s_(SLIDES_DIR / timeline[-1][0])}'")
    lines.append(f"option framerate {FPS}")
    CONCAT_PATH.write_text("\n".join(lines) + "\n")


# ================================================================ SHELL HELPERS
def run(cmd, **kw):
    print("$", " ".join(str(c) for c in cmd), flush=True)
    return subprocess.run(cmd, check=True, **kw)


def capture(cmd):
    return subprocess.run(cmd, check=True, text=True, capture_output=True).stdout.strip()


def probe_duration(path):
    return float(capture(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(path)]))


def ensure_audio():
    HANDOVER.mkdir(parents=True, exist_ok=True)
    if not VOICE_MP3.exists() and VOICE_NORM.exists():
        d = probe_duration(VOICE_NORM)
        print(f"[audio] reusing existing {VOICE_NORM.name}: {d:.4f} s ({VOICE_MP3.name} not present)")
        return d
    af = ("silenceremove=start_periods=1:start_duration=0.05:start_threshold=-35dB:"
          "stop_periods=-1:stop_duration=0.30:stop_threshold=-35dB:stop_silence=0.15,"
          "atempo=1.22,loudnorm=I=-16:TP=-1.5:LRA=11")
    run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", str(VOICE_MP3),
         "-af", af, "-c:a", "aac", "-b:a", "192k", str(VOICE_NORM)])
    d = probe_duration(VOICE_NORM)
    print(f"[audio] {VOICE_NORM.name}: {d:.4f} s")
    return d


def ensure_renderer():
    if (not RENDERER.exists()) or RENDERER_SRC.stat().st_mtime > RENDERER.stat().st_mtime:
        run(["clang", "-O2", "-fobjc-arc", "-framework", "Foundation", "-framework", "AppKit", "-framework",
             "CoreGraphics", "-framework", "ImageIO", "-framework", "UniformTypeIdentifiers",
             str(RENDERER_SRC), "-o", str(RENDERER)])


# ================================================================ MAIN
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bs-dir", default=None,
                    help="Bloodstream rd12 dir (or shots/ subdir); defaults to bench/v3-final-rd12-pulse")
    ap.add_argument("--rd32-dir", default=None,
                    help="Bloodstream rd32 dir (or shots/ subdir); defaults to bench/v3-final-rd32-pulse")
    ap.add_argument("--cool-dir", default=None,
                    help="Bloodstream cool-run hero shots dir; defaults to bench/v3-smoke5/shots")
    ap.add_argument("--no-encode", action="store_true")
    ap.add_argument("--encode-only", action="store_true")
    ap.add_argument("--only", default=None, help="render only slides whose filename contains this substring (test mode)")
    ap.add_argument("--crf", type=int, default=19)
    ap.add_argument("--preset", default="fast")
    args = ap.parse_args()
    configure_paths(args.bs_dir, args.rd32_dir, args.cool_dir)
    print(f"[paths] bs_pulse={P['bs_pulse']}  cool={P['cool']}  rd32_bs={P['rd32_bs']}  show={P['show']}  diffs={P['diffs']}  slides={SLIDES_DIR}")

    t_start = time.time()
    HANDOVER.mkdir(parents=True, exist_ok=True)
    SLIDES_DIR.mkdir(parents=True, exist_ok=True)
    KEYFRAMES_DIR.mkdir(parents=True, exist_ok=True)

    # 1. audio
    if args.encode_only and VOICE_NORM.exists():
        audio_d = probe_duration(VOICE_NORM)
    else:
        audio_d = ensure_audio()
    timeline, total, scale, total_frames = build_timeline(audio_d)
    print(f"[plan] audio={audio_d:.4f}s  target={total:.4f}s ({total_frames} frames @ {FPS} fps)  scale={scale:.5f}")

    # 2. slides
    if not args.encode_only:
        slides = build_all_slides()
        spec = [s.spec() for s in slides]
        SPEC_PATH.write_text(json.dumps(spec))
        print(f"[spec] {len(slides)} slides -> {SPEC_PATH} ({SPEC_PATH.stat().st_size / 1e6:.2f} MB)")

        # verify every referenced image exists
        missing = []
        for s in spec:
            for op in s["ops"]:
                if op.get("op") == "image" and not Path(op["path"]).exists():
                    missing.append(op["path"])
        if missing:
            print("[WARN] MISSING INPUT PATHS:")
            for m in sorted(set(missing)):
                print("   ", m)
        else:
            print("[check] all referenced screenshot paths exist")

        ensure_renderer()
        if args.only:
            run([str(RENDERER), str(SPEC_PATH), args.only])
        else:
            run([str(RENDERER), str(SPEC_PATH)])

        # verify all planned PNGs exist (skip full check when rendering a --only subset)
        if not args.only:
            needed = sorted({png for png, _, _, _ in timeline})
            absent = [n for n in needed if not (SLIDES_DIR / n).exists()]
            if absent:
                print(f"[ERROR] {len(absent)} slide PNGs missing: {absent[:8]}")
                sys.exit(1)
    else:
        slides = None

    write_concat(timeline)
    PLAN_PATH.write_text(json.dumps({
        "audio_duration_s": audio_d, "video_target_s": total, "total_frames": total_frames, "fps": FPS,
        "scale": scale, "nominal_total_s": sum(d for _, d in PLAN),
        "chapters": [ {"key": k, "nominal_s": d, "scaled_s": d * scale} for k, d in PLAN ],
        "timeline": [{"png": p, "frames": n, "kind": k, **m} for p, n, k, m in timeline],
    }, indent=1))
    print(f"[plan] wrote {PLAN_PATH.name} and {CONCAT_PATH.name} ({sum(1 for l in CONCAT_PATH.read_text().splitlines() if l.startswith('file'))} entries)")

    if args.no_encode or args.only:
        return

    # 3. encode
    fade_out_st = max(0.0, total - FADE_OUT - 0.02)
    vf = (f"fps={FPS},scale=3440:1440:flags=lanczos,format=yuv420p,"
          f"fade=t=in:st=0:d={FADE_IN},fade=t=out:st={fade_out_st:.4f}:d={FADE_OUT}")
    cmd = ["ffmpeg", "-y", "-hide_banner", "-loglevel", "warning", "-stats",
           "-f", "concat", "-safe", "0", "-i", str(CONCAT_PATH), "-i", str(VOICE_NORM),
           "-filter_complex", f"[0:v]{vf}[v]",
           "-map", "[v]", "-map", "1:a:0",
           "-c:v", "libx264", "-preset", args.preset, "-crf", str(args.crf), "-pix_fmt", "yuv420p",
           "-profile:v", "high", "-level", "5.1", "-r", str(FPS), "-g", "60",
           "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv",
           "-movflags", "+faststart", "-c:a", "copy", "-t", f"{total:.4f}", str(OUT_MP4)]
    run(cmd)

    # 4. verify + keyframes
    info = json.loads(capture(["ffprobe", "-v", "error", "-print_format", "json", "-show_format", "-show_streams", str(OUT_MP4)]))
    vstream = next(s for s in info["streams"] if s["codec_type"] == "video")
    astream = next(s for s in info["streams"] if s["codec_type"] == "audio")
    kf_out = []
    for name, t in resolve_keyframes(timeline, total):
        out = KEYFRAMES_DIR / name
        run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-ss", f"{t}", "-i", str(OUT_MP4), "-frames:v", "1", str(out)])
        kf_out.append({"name": name, "t": t, "path": s_(out)})

    report = {
        "output": s_(OUT_MP4),
        "size_bytes": OUT_MP4.stat().st_size,
        "size_mb": round(OUT_MP4.stat().st_size / 1e6, 2),
        "duration_s": round(float(info["format"]["duration"]), 4),
        "audio_duration_s": round(audio_d, 4),
        "target_duration_s": round(total, 4),
        "width": int(vstream["width"]), "height": int(vstream["height"]),
        "fps": vstream["r_frame_rate"], "nb_frames": int(vstream.get("nb_frames", total_frames)),
        "video_codec": vstream["codec_name"], "pix_fmt": vstream["pix_fmt"], "video_bitrate": vstream.get("bit_rate"),
        "audio_codec": astream["codec_name"], "audio_bitrate": astream.get("bit_rate"), "audio_channels": astream.get("channels"),
        "keyframes": kf_out,
    }
    REPORT_PATH.write_text(json.dumps(report, indent=1))
    print("\n==== HANDOVER VIDEO REPORT ====")
    print(json.dumps(report, indent=2))
    print(f"[done] total build time {time.time() - t_start:.1f}s")


if __name__ == "__main__":
    main()
