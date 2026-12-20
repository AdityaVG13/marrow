#!/usr/bin/env python3
"""make_handover_video.py — builds the broadcast-quality 3440x1440 (21:9) Bloodstream handover film.

Pipeline
  1. Normalise the ElevenLabs 'Charlie' voiceover: atempo=1.18 + loudnorm I=-16:TP=-1.5:LRA=11 -> AAC 192k.
  2. Read real benchmark data (bench/combined-30.json + bench/final-diffs/*.json) and compose a JSON
     slide spec for tools/render_slides (Objective-C / CoreGraphics 3440x1440 compositor).
  3. Render every 3440x1440 PNG slide from 100% real captured 2560x1664 Minecraft screenshots.
  4. Concatenate slides with the ffmpeg concat demuxer, 30 fps H.264 yuv420p CRF 19, fades 0.4s / 0.8s,
     mux the normalised voiceover with -c:a copy, exact length = audio duration + 1.0 s.
  5. Verify with ffprobe, extract 5 keyframes and print the final report.

Usage
  python3 scripts/make_handover_video.py                 # full build (audio + slides + encode)
  python3 scripts/make_handover_video.py --no-encode     # audio + slides only
  python3 scripts/make_handover_video.py --only 14_arch  # render + encode a single-slide test? (audio+slides filtered)
  python3 scripts/make_handover_video.py --encode-only   # re-use already rendered slides
"""

from __future__ import annotations

import argparse
import json
import math
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BENCH = ROOT / "bench"
HANDOVER = BENCH / "handover"
SLIDES_DIR = HANDOVER / "slides"
KEYFRAMES_DIR = HANDOVER / "keyframes"
SPEC_PATH = HANDOVER / "slides_spec.json"
CONCAT_PATH = HANDOVER / "concat.txt"
PLAN_PATH = HANDOVER / "video_plan.json"
REPORT_PATH = HANDOVER / "video_report.json"

VOICE_MP3 = HANDOVER / "voiceover.mp3"
VOICE_NORM = HANDOVER / "voiceover-norm.m4a"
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
    4: "17 samplers", 5: "GL44 / NPE", 8: "load error", 15: "GLSL 430", 18: "GLSL 430",
    23: "load error", 24: "load error", 26: "load error", 28: "load error", 30: "load error",
    12: "SIGSEGV", 14: "SIGSEGV", 22: "SIGSEGV", 27: "SIGSEGV", 29: "SIGSEGV",
}
IRIS_FAIL_PACKS = [r for r in combined if r["iris_status"] == "FAIL"]
IRIS_CRASH_PACKS = [r for r in combined if r["iris_status"] == "CRASH"]

# ---------------------------------------------------------------- paths
P = {
    "iris_shots": BENCH / "iris-full30" / "shots",
    "bs_pulse": BENCH / "final-bs-rd12-pulse" / "shots",
    "cool": BENCH / "fwd-smoke2" / "shots",
    "rd32_iris": BENCH / "iris-rd32" / "shots",
    "rd32_bs": BENCH / "final-bs-rd32-pulse" / "shots",
    "show": BENCH / "final-showcase" / "shots",
    "diffs": BENCH / "final-diffs",
}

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
    sl = Slide("01_hero.png", "#07060B")
    sl.add(
        img(P["iris_shots"] / "iris_01_complementary-reimagined.png", 0, 0, 1720, 1440, focus=(0.5, 0.5)),
        img(P["cool"] / "bs_01_complementary-reimagined_pulse.png", 1720, 0, 1720, 1440, focus=(0.5, 0.5)),
    )
    top_scrim(sl)
    bottom_scrim(sl, 860, "#05050AF2")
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
                        RN("20.6 FPS", font=FONT_MONO, size=26, weight="bold", color=AMBER),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN("5,779 ms load", font=FONT_MONO, size=26, weight="medium", color="#FFFFFFB8"),
                    ], "size": 26, "weight": "medium"},
                ]))
    # top-right Bloodstream pill
    sl.add(pill("tr", W - 48, 40, icon="dot", iconColor=CRIMSON, iconSize=24, iconGap=16, padX=32, padY=17, lineGap=4,
                fill="#09090FF0", border="#FFFFFF2E", shadow=SHADOW_PILL,
                lines=[
                    {"s": "RIGHT · BLOODSTREAM (BLOOD 0.0.13)", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN("152.3 FPS cool", font=FONT_MONO, size=26, weight="bold", color=EMER),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN("0.006 ms swap", font=FONT_MONO, size=26, weight="medium", color="#FFFFFFB8"),
                    ], "size": 26, "weight": "medium"},
                ]))
    # BLUF card
    cx, cy, cw, ch = 170, 990, 3100, 410
    sl.add(rect(cx, cy, cw, ch, radius=44, fill="#07070DF5", stroke="#FFFFFF26", sw=1.5,
                shadow={"blur": 70, "dx": 0, "dy": 26, "color": "#000000C8"}))
    sl.add(rect(cx + 2, cy + 2, cw - 4, 90, radius=[42, 42, 0, 0], gradient=grad([(0, "#FFFFFF12"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(cx + 56, cy + 34, 900, 100, s="BLOODSTREAM", size=92, weight="black", tracking=-2.5, valign="center",
               gradient=grad([(0, "#FFFFFF"), (1, "#FFD3DD")], "v")))
    sl.add(pill("tl", cx + 834, cy + 58, s="STANDALONE · ZERO IRIS", size=29, weight="heavy", tracking=1.6,
                color=TEXT, padX=30, padY=15, bgGradient=grad([(0, "#D81B47"), (1, "#FF375F")], "h"),
                border="#FFFFFF33", shadow={"blur": 26, "dx": 0, "dy": 8, "color": "#E11D4880"}))
    sl.add(txt(cx + 56, cy + 144, 2950, 40,
               s="Minecraft 1.21.1 Shader Mod Loader & Compiler in Blood 0.0.13  ·  Apple M4 MacBook Air (2560×1664 Retina)",
               size=29, weight="medium", color="#FFFFFFB8", valign="center"))
    items = [
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 32, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN("30 / 30", size=58, weight="heavy", color=TEXT)]},
                   {"runs": [RN("vs Iris ", size=25, weight="medium", color=MUTED), RN("15/30", size=25, weight="bold", color=AMBER)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 32, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN("152 ", size=58, weight="heavy", color=TEXT), RN("FPS", size=40, weight="heavy", color=EMER)]},
                   {"runs": [RN("cool · 105.5 mean vs 33.3", size=25, weight="medium", color=MUTED)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 32, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN("0.002 ", size=58, weight="heavy", color=TEXT), RN("ms", size=32, weight="heavy", color=EMER)]},
                   {"runs": [RN("swap vs 2,962 ms · ", size=25, weight="medium", color=MUTED), RN("1.48M×", size=25, weight="bold", color=EMER)]}]},
        {"w": 732, "h": 158, "radius": 26, "fill": "#FFFFFF0F", "border": "#FFFFFF17", "strokeWidth": 1.5,
         "padX": 32, "align": "left", "lineGap": 4,
         "lines": [{"runs": [RN("108 ", size=58, weight="heavy", color=TEXT), RN("KB", size=40, weight="heavy", color=SKY)]},
                   {"runs": [RN("30 packs vs 112.8 MB", size=25, weight="medium", color=MUTED)]}]},
    ]
    sl.add(flow(cx + 56, cy + 200, 2990, 158, items, gap=22, align="left"))
    return sl


def build_hero_vanilla():
    sl = Slide("02_hero_vanilla.png", "#07060B")
    sl.add(
        img(P["iris_shots"] / "vanilla.png", 0, 0, 1720, 1440, focus=(0.5, 0.5)),
        img(P["cool"] / "bs_01_complementary-reimagined_pulse.png", 1720, 0, 1720, 1440, focus=(0.5, 0.5)),
    )
    top_scrim(sl)
    bottom_scrim(sl, 860, "#05050AF2")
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
                    {"s": "RIGHT · BLOODSTREAM PULSE", "size": 33, "weight": "heavy", "tracking": 1.2, "color": TEXT},
                    {"runs": [
                        RN("REAL SHADOWS", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
                        RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
                        RN("152.3 FPS", font=FONT_MONO, size=26, weight="bold", color=EMER),
                    ], "size": 26, "weight": "medium"},
                ]))
    # Bottom banner
    cx, cy, cw, ch = 520, 1030, 2400, 300
    sl.add(rect(cx, cy, cw, ch, radius=44, fill="#07070DF5", stroke="#FFFFFF26", sw=1.5,
                shadow={"blur": 70, "dx": 0, "dy": 26, "color": "#000000C8"}))
    sl.add(rect(cx + 2, cy + 2, cw - 4, 80, radius=[42, 42, 0, 0], gradient=grad([(0, "#FFFFFF12"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(cx + 60, cy + 42, cw - 120, 92, align="center", valign="center", weight="black", size=68, tracking=-1.2,
               runs=[RN("FASTER THAN VANILLA", color="#FFFFFF"), RN("  —  WITH SHADERS ON", color=ROSE)],
               ))
    sl.add(txt(cx + 60, cy + 142, cw - 120, 44, align="center", valign="center", size=31, weight="medium",
               runs=[RN("152.3 FPS", font=FONT_MONO, weight="bold", color=EMER),
                     RN(" cool run  vs  ", color=MUTED),
                     RN("137.5 FPS", font=FONT_MONO, weight="bold", color="#E2E8F0"),
                     RN(" Vanilla + Sodium (shaders off)   ·   +10.8% faster", color=MUTED)]))
    sl.add(flow(cx + 60, cy + 208, cw - 120, 58, [
        pill("cl", 0, 0, s="REAL SHADOWS", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6", padX=24, padY=12,
             fill="#FF375F26", border="#FF375F66", shadow=None, icon="dot", iconColor=CRIMSON, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="WAVING FOLIAGE", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6", padX=24, padY=12,
             fill="#34D3991F", border="#34D39959", shadow=None, icon="dot", iconColor=EMER, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="CLEAR WATER & UNDERWATER KELP", size=23, weight="heavy", tracking=2.0, color="#FFFFFFE6",
             padX=24, padY=12, fill="#38BDF81F", border="#38BDF859", shadow=None, icon="dot", iconColor=SKY, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="SAME 2560×1664 RETINA · 12 CHUNKS", size=23, weight="heavy", tracking=2.0, color="#FFFFFFCC",
             padX=24, padY=12, fill="#FFFFFF0F", border="#FFFFFF26", shadow=None),
    ], gap=14, align="center"))
    return sl


# ================================================================ CH 2 / CH 5(19) — A/B SPLIT
def split_ab(name, badge_lines, left_img, right_img, left_caption, left_runs, right_caption, right_runs,
             speedup=None, speedup_w=238, top_left_pill=None, extra_badge=None, right_focus=(0.5, 0.5),
             left_focus=(0.5, 0.5), bg="#07060B"):
    sl = Slide(name, bg)
    sl.add(
        img(left_img, 0, 0, 1720, 1440, focus=left_focus),
        img(right_img, 1720, 0, 1720, 1440, focus=right_focus),
    )
    top_scrim(sl, 224)
    bottom_scrim(sl, 990, "#030308F5")
    divider(sl)
    title_badge(sl, badge_lines)
    if top_left_pill:
        sl.add(top_left_pill)
    sl.add(caption_metrics_pill("bl", 44, H - 40, left_caption, left_runs, icon="dot", iconColor=IRIS_BLUE))
    items = []
    if speedup:
        items.append(speedup_block(speedup, w=speedup_w))
    items.append(caption_metrics_pill("cl", 0, 0, right_caption, right_runs))
    sl.add(flow(1660, H - 40 - 116, 1736, 116, items, gap=14, align="right"))
    return sl


def lbl_badge(runs_top, runs_below=None, icon=None, iconColor=CRIMSON):
    lines = [{"runs": runs_top, "size": 35, "weight": "heavy", "color": TEXT}]
    if runs_below:
        lines.append({"runs": runs_below, "size": 27, "weight": "semibold", "color": MUTED})
    return lines


def build_ch2():
    out = []
    ab = [
        # name, rank, short title, iris shot, bs shot, iris fps, iris load, bs runs, speedup
        ("03_ab_01_comp.png", 1, P["iris_shots"] / "iris_01_complementary-reimagined.png",
         P["cool"] / "bs_01_complementary-reimagined_pulse.png",
         "20.6 FPS", "5,779 ms load",
         [RN("152.3 FPS cool", font=FONT_MONO, size=28, weight="bold", color=EMER),
          RN(" (79.1 sust.)", font=FONT_MONO, size=24, weight="medium", color="#FFFFFF8F"),
          RN("  ·  0.006 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.8154", font=FONT_MONO, size=25, weight="bold", color=TEXT),
          RN("  ·  MAE ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("15.8", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "7.4×"),
        ("04_ab_02_unbound.png", 2, P["iris_shots"] / "iris_02_complementary-unbound.png",
         P["bs_pulse"] / "bs_02_complementary-unbound_pulse.png",
         "19.7 FPS", "4,240 ms load",
         [RN("72.0 avg / 87.6 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.001 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.8286", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "3.7×"),
        ("05_ab_03_bsl.png", 3, P["iris_shots"] / "iris_03_bsl-shaders.png",
         P["cool"] / "bs_03_bsl-shaders_pulse.png",
         "22.3 FPS", "1,123 ms load",
         [RN("124.7 FPS cool", font=FONT_MONO, size=28, weight="bold", color=EMER),
          RN(" (74.1 sust.)", font=FONT_MONO, size=24, weight="medium", color="#FFFFFF8F"),
          RN("  ·  0.001 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.7908", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "5.6×"),
        ("06_ab_19_spook.png", 19, P["iris_shots"] / "iris_19_spooklementary.png",
         P["bs_pulse"] / "bs_19_spooklementary_pulse.png",
         "16.8 FPS", "5,283 ms load",
         [RN("112.8 avg / 135.2 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.002 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.7308", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "6.7×"),
        ("07_ab_25_bslclassic.png", 25, P["iris_shots"] / "iris_25_bsl-shaders-classic.png",
         P["bs_pulse"] / "bs_25_bsl-shaders-classic_pulse.png",
         "18.1 FPS", "2,932 ms load",
         [RN("105.0 avg / 130.7 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.002 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.7948", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "5.8×"),
        ("08_ab_06_bliss.png", 6, P["iris_shots"] / "iris_06_bliss-shader.png",
         P["bs_pulse"] / "bs_06_bliss-shader_pulse.png",
         "17.5 FPS", "3,388 ms load",
         [RN("93.8 avg / 109.2 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.001 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.6617", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "5.4×"),
        ("09_ab_10_sdv.png", 10, P["iris_shots"] / "iris_10_super-duper-vanilla.png",
         P["bs_pulse"] / "bs_10_super-duper-vanilla_pulse.png",
         "41.0 FPS", "1,767 ms load",
         [RN("104.4 avg / 119.2 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.002 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.7533", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "2.5×"),
        ("10_ab_16_hysteria.png", 16, P["iris_shots"] / "iris_16_hysteria-shaders.png",
         P["bs_pulse"] / "bs_16_hysteria-shaders_pulse.png",
         "21.2 FPS", "4,362 ms load",
         [RN("95.8 avg / 122.5 med", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  0.002 ms swap  ·  SSIM ", font=FONT_MONO, size=24, weight="medium", color="#FFFFFFB8"),
          RN("0.7642", font=FONT_MONO, size=25, weight="bold", color=TEXT)],
         "4.5×"),
    ]
    for name, rank, li, ri, ifps, iload, bs_runs, sp in ab:
        short = SHORT_NAMES[rank]
        badge = lbl_badge([
            RN(f"#{rank:02d}", font=FONT_MONO, weight="bold", color=HOT, size=34),
            RN(f"  {short}", weight="heavy", color=TEXT, size=36),
            RN("   ·   12 Chunks   ·   2560×1664 Retina", weight="semibold", color="#FFFFFF9E", size=29),
        ])
        left_runs = [RN(ifps, font=FONT_MONO, size=31, weight="bold", color=AMBER),
                     RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
                     RN(iload, font=FONT_MONO, size=26, weight="medium", color="#FFFFFFC4")]
        sl = split_ab(name, badge, li, ri,
                      f"LEFT · IRIS 1.8.12 · #{rank:02d} ORIGINAL PACK", left_runs,
                      "RIGHT · BLOODSTREAM · FORWARD+ PULSE", bs_runs, speedup=sp)
        out.append(sl)
    return out


# ================================================================ CH 3 — 32-CHUNK RENDER DISTANCE
def build_ch3():
    out = []
    rd = [
        ("11_rd32_comp.png", 1, P["rd32_iris"] / "iris_01_complementary-reimagined.png",
         P["rd32_bs"] / "bs_01_complementary-reimagined_pulse.png",
         "22.2 FPS", "7,895 ms load",
         [RN("87.9 FPS", font=FONT_MONO, size=29, weight="bold", color=EMER),
          RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
          RN("−0.1 FPS vs Vanilla 88.0!", size=27, weight="bold", color=SKY),
          RN("  ·  real shadows", size=25, weight="medium", color=MUTED)],
         "4.0×", 226),
        ("12_rd32_makeup.png", 7, P["rd32_iris"] / "iris_07_makeup-ultra-fast-shaders.png",
         P["rd32_bs"] / "bs_07_makeup-ultra-fast-shaders_pulse.png",
         "30.0 FPS", "1,920 ms load",
         [RN("87.6 FPS", font=FONT_MONO, size=29, weight="bold", color=EMER),
          RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
          RN("−0.4 FPS vs Vanilla!", size=27, weight="bold", color=SKY),
          RN("  ·  real shadows", size=25, weight="medium", color=MUTED)],
         "2.9×", 226),
        ("13_rd32_bsl.png", 3, P["rd32_iris"] / "iris_03_bsl-shaders.png",
         P["rd32_bs"] / "bs_03_bsl-shaders_pulse.png",
         "22.7 FPS", "3,075 ms load",
         [RN("77.2 FPS", font=FONT_MONO, size=29, weight="bold", color=EMER),
          RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
          RN("3.4× faster than Iris", size=27, weight="bold", color=EMER),
          RN("  ·  at 32 chunks", size=25, weight="medium", color=MUTED)],
         "3.4×", 226),
    ]
    for name, rank, li, ri, ifps, iload, bs_runs, sp, spw in rd:
        short = SHORT_NAMES[rank]
        badge = [
            {"runs": [RN("32-CHUNK RENDER DISTANCE", weight="heavy", color=TEXT, size=36, tracking=0.6),
                      RN("   ·   ", weight="heavy", color=DIM, size=34),
                      RN("ZERO-COST SHADERS", weight="heavy", color=EMER, size=36, tracking=0.6)],
             "size": 36, "weight": "heavy"},
            {"runs": [RN(f"#{rank:02d} {short}", weight="bold", color=TEXT, size=28),
                      RN("   ·   32 Chunks   ·   2560×1664 Retina", weight="semibold", color=MUTED, size=26)],
             "size": 28, "weight": "semibold"},
        ]
        tl_pill = pill("tl", 44, 134, icon="dot", iconColor=SLATE, iconSize=20, iconGap=13, padX=26, padY=13,
                       fill="#09090FEB", border="#FFFFFF2A", shadow=SHADOW_PILL, runs=[
                           RN("VANILLA + SODIUM · SHADERS OFF", size=23, weight="heavy", tracking=1.8, color="#FFFFFFD0"),
                           RN("   ·   ", size=22, weight="bold", color=DIM),
                           RN("88.0 FPS", font=FONT_MONO, size=25, weight="bold", color="#E2E8F0"),
                           RN(" at 32 chunks", size=23, weight="semibold", color=MUTED),
                       ])
        left_runs = [RN(ifps, font=FONT_MONO, size=31, weight="bold", color=AMBER),
                     RN("  ·  ", font=FONT_MONO, size=25, weight="medium", color=DIM),
                     RN(iload, font=FONT_MONO, size=26, weight="medium", color="#FFFFFFC4")]
        sl = split_ab(name, badge, li, ri,
                      f"LEFT · IRIS 1.8.12 · #{rank:02d} · 32 CHUNKS", left_runs,
                      "RIGHT · BLOODSTREAM PULSE · 32 CHUNKS", bs_runs, speedup=sp, speedup_w=spw,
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
        pill("cl", 0, 0, s="Bloodstream Forward+ · Blood 0.0.13", size=25, weight="bold", color="#FFFFFFD0", padX=26,
             padY=15, fill="#FF375F1F", border="#FF375F55", shadow=None),
    ], gap=12, align="right"))

    # ---- Chart A: per-frame GPU pass cost
    ax, ay, aw, ah = 92, 184, 1628, 500
    sl.add(rect(ax, ay, aw, ah, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(ax + 2, ay + 2, aw - 4, 76, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(ax + 40, ay + 28, 1100, 46, s="Per-Frame GPU Pass Cost", size=37, weight="heavy", tracking=-0.4, valign="center"))
    sl.add(txt(ax + aw - 600, ay + 30, 560, 42, s="profileSync · lower = better", font=FONT_MONO, size=23, weight="medium",
               color=DIM, align="right", valign="center"))
    sl.add(txt(ax + 40, ay + 78, 1300, 34, s="Iris 1.8.12 deferred pipeline vs. Bloodstream single-pass Forward+ (2560×1664)",
               size=24, weight="medium", color=MUTED, valign="center"))

    colL, colW = ax + 40, 344
    trkX, trkW = ax + 396, 1036
    valX, valW = trkX + trkW + 18, aw - (trkW + 18) - 40 - 18
    max_ms = 47.43

    def bar_row(y, l1, l2, ms, ratio, color_runs, c1, c2, ghost=False):
        sl.add(txt(colL, y - 12, colW, 34, s=l1, size=27, weight="heavy", tracking=0.6, color=TEXT, valign="center"))
        sl.add(txt(colL, y + 22, colW, 28, s=l2, size=21, weight="medium", color=MUTED, valign="center"))
        bh = 46
        sl.add(rect(trkX, y, trkW, bh, radius=bh / 2, fill="#FFFFFF0A"))
        if ghost:
            sl.add(rect(trkX, y, trkW, bh, radius=bh / 2, fill="#FFFFFF05", stroke="#FFFFFF1F", sw=1.5))
        bw = max(24, trkW * ratio)
        sl.add(rect(trkX, y, bw, bh, radius=bh / 2, gradient=grad([(0, c1), (1, c2)], "h"),
                    shadow={"blur": 22, "dx": 0, "dy": 6, "color": c1 + "66"}))
        sl.add(txt(valX, y, valW, bh, runs=color_runs, size=34, weight="bold", font=FONT_MONO, align="left", valign="center"))

    # Row 1: Deferred 47.43 ms
    bar_row(ay + 158, "IRIS · DEFERRED", "8 full-frame GPU passes", 47.43, 1.0,
            [RN("47.43 ", color=HOT), RN("ms", size=25, color="#FFFFFF8F")], "#D81B47", "#FB7185")
    # Row 2: Forward+ deleted 31.23 ms
    bar_row(ay + 244, "DELETED IN FORWARD+", "6 full-res passes → 0.00 ms", 31.23, 31.23 / max_ms,
            [RN("−31.23 ", color=AMBER), RN("ms", size=25, color="#FFFFFF8F")], "#F59E0B", "#FBBF24", ghost=True)

    # Pass chips
    passes = [("deferred", "22.49"), ("gbuf", "6.83"), ("water", "3.39"), ("composite", "2.44"),
              ("depthCopy", "1.68"), ("final", "1.68"), ("hdrCopy", "1.59"), ("bloom", "1.35")]
    chips = []
    for nm, v in passes:
        chips.append(pill("cl", 0, 0, runs=[RN(nm + " ", font=FONT_MONO, size=20, weight="medium", color="#FFFFFFB0"),
                                            RN(v, font=FONT_MONO, size=20, weight="bold", color=TEXT)],
                          padX=15, padY=9, fill="#FFFFFF0C", border="#FFFFFF17", sw=1.2, shadow=None))
    sl.add(flow(ax + 40, ay + 322, aw - 80, 40, chips, gap=8, align="left"))
    sl.add(flow(ax + 40, ay + 388, aw - 80, 52, [
        pill("cl", 0, 0, s="6 full-resolution passes eliminated · 0.00 ms", size=24, weight="bold", color=EMER,
             padX=24, padY=12, fill="#34D39917", border="#34D3994D", shadow=None, icon="dot", iconColor=EMER, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="~110 MB VRAM saved", size=24, weight="bold", color=SKY, padX=24, padY=12,
             fill="#38BDF817", border="#38BDF84D", shadow=None, icon="dot", iconColor=SKY, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="Forward+ = 31.23 ms/frame deleted", size=24, weight="bold", color=AMBER, padX=24, padY=12,
             fill="#FBBF2417", border="#FBBF244D", shadow=None, icon="dot", iconColor=AMBER, iconSize=18, iconGap=12),
    ], gap=10, align="left"))

    # ---- Chart B: shadow cache A/B
    bx, by, bw_, bh_ = 1752, 184, 1596, 500
    sl.add(rect(bx, by, bw_, bh_, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(bx + 2, by + 2, bw_ - 4, 76, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    sl.add(txt(bx + 40, by + 28, 1100, 46, s="Shadow Cache A/B", size=37, weight="heavy", tracking=-0.4, valign="center"))
    sl.add(txt(bx + bw_ - 500, by + 30, 460, 42, s="Median FPS · higher is better", font=FONT_MONO, size=23, weight="medium",
               color=DIM, align="right", valign="center"))
    sl.add(txt(bx + 40, by + 78, 1400, 34, s="#1 Complementary Reimagined · 12 chunks · dirty-driven shadow atlas (rd=12)",
               size=24, weight="medium", color=MUTED, valign="center"))

    rows = [
        ("Off — redraw every frame", 73.7, [RN("73.7 ", color="#E2E8F0"), RN("FPS", size=24, color="#FFFFFF7A")],
         "13.57 ms/frame  ·  0% cache hit", None, "#64748B", "#94A3B8"),
        ("4-Frame Cache", 113.2, [RN("113.2 ", color="#C7D2FE"), RN("FPS", size=24, color="#FFFFFF7A")],
         "8.83 ms/frame  ·  74.4% cache hit", None, "#6366F1", "#818CF8"),
        ("Smart Dirty Cache", 118.0, [RN("118.0 ", color=EMER), RN("FPS", size=24, color="#FFFFFF7A")],
         "8.47 ms/frame  ·  98.1% cache hit",
         [RN("+60.1% FPS", font=FONT_MONO, size=27, weight="bold", color=EMER),
          RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
          RN("−5.10 ms", font=FONT_MONO, size=27, weight="bold", color=EMER)], "#059669", "#34D399"),
    ]
    ry = by + 126
    for label, fps, vrun, sub, chip_runs, c1, c2 in rows:
        sl.add(txt(bx + 40, ry, 420, 34, s=label, size=27, weight="heavy", tracking=0.4, color=TEXT, valign="center"))
        if chip_runs:
            sl.add(txt(bx + 400, ry, 540, 34, runs=chip_runs, size=27, weight="bold", font=FONT_MONO, align="left", valign="center"))
        sl.add(txt(bx + bw_ - 400, ry, 360, 34, runs=vrun, size=32, weight="bold", font=FONT_MONO, align="right", valign="center"))
        trackX, trackW = bx + 40, bw_ - 80
        sl.add(rect(trackX, ry + 40, trackW, 34, radius=17, fill="#FFFFFF0A"))
        fw = max(24, trackW * fps / 118.0)
        sl.add(rect(trackX, ry + 40, fw, 34, radius=17, gradient=grad([(0, c1), (1, c2)], "h"),
                    shadow={"blur": 18, "dx": 0, "dy": 5, "color": c1 + "66"}))
        sl.add(txt(trackX + 4, ry + 80, 1200, 28, s=sub, font=FONT_MONO, size=21, weight="medium", color="#FFFFFF8F", valign="center"))
        ry += 116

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
        ("04", "30-PACK COMPILE", EMER,
         [RN("~89 s", color=TEXT), RN("  →  ", color="#FFFFFF66"), RN("40 ms", color=EMER)], None,
         "Blood 0.0.13 · 2,225× faster", [(0, "#047857"), (1, "#34D399")],
         "All 30 packs compile into one atlas in 40 ms · 0 / 2,976 bit mismatches in the compiler suite.",
         0.040 / 89.0, "~89 s compile", "40 ms", 62),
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
               s="All figures measured on Apple M4 MacBook Air · 2560×1664 Retina · Bloodstream Forward+ (Pulse profile) · 12 chunks unless noted",
               size=22, weight="medium", color="#FFFFFF66", align="center", valign="center"))
    return sl


def build_triptych():
    sl = Slide("15_pixel_diff_triptych.png", "#06060C")
    sl.add(radial(-300, -400, 1700, 1100, [(0, "#FF2D5526"), (1, "#FF2D5500")]))
    sl.add(radial(1900, -400, 1800, 1000, [(0, "#38BDF81C"), (1, "#38BDF800")]))
    kicker(sl, 74, 34, "CH 4 · PIXEL-DIFF PROOF · SAME CAMERA · SAME SEED · SAME TIME OF DAY")
    sl.add(txt(74, 64, 2200, 76, runs=[
        RN("#01 Complementary Reimagined", size=58, weight="black", tracking=-1.5, color=TEXT),
        RN("  —  Pixel-Verified", size=58, weight="black", tracking=-1.5, color=HOT),
    ], valign="center"))
    sl.add(flow(2200, 70, 1166, 68, [
        pill("cl", 0, 0, s="SSIM 0.8154", size=28, weight="heavy", font=FONT_MONO, color=EMER, padX=26, padY=15,
             fill="#34D3991A", border="#34D39955", shadow=None, icon="dot", iconColor=EMER, iconSize=18, iconGap=12),
        pill("cl", 0, 0, s="12 Chunks · 2560×1664 Retina", size=25, weight="bold", color="#FFFFFFD0", padX=24, padY=15,
             fill="#FFFFFF0F", border="#FFFFFF1F", shadow=None),
        pill("cl", 0, 0, s="3× Error Map", size=25, weight="bold", color=AMBER, padX=24, padY=15,
             fill="#FBBF241A", border="#FBBF2455", shadow=None),
    ], gap=12, align="right"))

    py, pw, ph, gap = 204, 1100, 920, 40
    xs = [30, 30 + pw + gap, 30 + 2 * (pw + gap)]
    panels = [
        (P["iris_shots"] / "iris_01_complementary-reimagined.png", "A", "IRIS 1.8.12 · REFERENCE", IRIS_BLUE, "ORIGINAL MODRINTH PACK"),
        (P["cool"] / "bs_01_complementary-reimagined_pulse.png", "B", "BLOODSTREAM · FORWARD+ (PULSE)", CRIMSON, "OUR BLOOD REWRITE"),
        (P["diffs"] / "heat_01_complementary-reimagined.png", "C", "3× ABS ERROR HEATMAP · IRIS vs BLOODSTREAM", AMBER, "LOWER = CLOSER"),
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
        sl.add(pill("bl", x + 28, py + ph - 28, s=cap, size=27, weight="heavy", tracking=1.0, color=TEXT, padX=26, padY=14,
                    fill="#09090FF0", border="#FFFFFF2E", icon="dot", iconColor=col, iconSize=18, iconGap=12))

    # Metrics bar
    mx, my, mw, mh = 30, 1160, 3380, 212
    sl.add(rect(mx, my, mw, mh, radius=34, fill=CARD, stroke=CARD_LINE, sw=1.5, shadow=SHADOW_CARD))
    sl.add(rect(mx + 2, my + 2, mw - 4, 70, radius=[32, 32, 0, 0], gradient=grad([(0, "#FFFFFF0E"), (1, "#FFFFFF00")], "v")))
    cells = [
        ("OVERALL SSIM", [RN("0.8154", color=EMER)], "Iris reference vs Bloodstream Forward+"),
        ("SKY SSIM", [RN("0.9017", color=TEXT)], "Upper sky region · structural similarity"),
        ("WATER SSIM", [RN("0.8146", color=TEXT)], "Mid water region · structural similarity"),
        ("MEAN ABS ERROR", [RN("15.8", color=TEXT), RN(" / 255", size=27, color="#FFFFFF8F")], "MAE per channel · lower is closer"),
        ("TERRAIN LUMA", [RN("105.6", color=TEXT), RN(" vs ", size=28, color="#FFFFFF73"), RN("100.6", size=40, color="#FFFFFFC4")], "Bloodstream vs Iris"),
        ("BLACK CLIP", [RN("0.00%", color=TEXT)], "No crushed blacks in either frame"),
        ("MEAN SSIM · 15 PACKS", [RN("0.7578", color=EMER)], "Across all 15 Iris-working packs"),
    ]
    n = len(cells)
    cw = mw / n
    for i, (lab, vrun, sub) in enumerate(cells):
        x = mx + i * cw
        if i > 0:
            sl.add(line(x, my + 46, x, my + mh - 46, "#FFFFFF14", 1.5))
        sl.add(txt(x + 14, my + 28, cw - 28, 28, s=lab, size=21, weight="heavy", tracking=1.8, color="#FFFFFF7A", align="center", valign="center"))
        sl.add(txt(x + 10, my + 62, cw - 20, 72, runs=vrun, size=50, weight="black", tracking=-1.0, font=FONT_SANS, align="center", valign="center"))
        sl.add(txt(x + 12, my + 142, cw - 24, 32, s=sub, size=22, weight="medium", color="#FFFFFF8F", align="center", valign="center"))
    sl.add(txt(30, 1388, 3380, 30, s="Pixel diff computed on the exact 2560×1664 captures · same camera, seed, time of day and render distance",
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
    sl.add(txt(sx + 36, sy + 24, 2400, 34, s=strip_label, size=23, weight="heavy", tracking=2.0, color=strip_accent, valign="center"))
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
        P["cool"] / "bs_04_photon-shader_pulse.png", (0.5, 0.5),
        "BLOODSTREAM · FORWARD+ PULSE",
        [RN("129.9 FPS cool", font=FONT_MONO, size=29, weight="bold", color=EMER),
         RN("  ·  0.001 ms swap  ·  ", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
         RN("0 ERRORS", weight="heavy", color=EMER, size=27)],
        "0 ERRORS", "ALL 10 PACKS IRIS FAILED TO LOAD ON macOS",
        fail_chips, AMBER, "BLOODSTREAM RUNS 10 / 10 CLEAN"))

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
        P["cool"] / "bs_05_solas-shader_pulse.png", (0.5, 0.5),
        "BLOODSTREAM · FORWARD+ PULSE",
        [RN("124.3 FPS cool", font=FONT_MONO, size=29, weight="bold", color=EMER),
         RN("  ·  0.001 ms swap  ·  ", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
         RN("0 ERRORS", weight="heavy", color=EMER, size=27)],
        "0 ERRORS", "ALL 10 PACKS IRIS FAILED TO LOAD ON macOS",
        fail_chips, AMBER, "BLOODSTREAM RUNS 10 / 10 CLEAN"))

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
        P["cool"] / "bs_27_bloop-shaders_pulse.png", (0.5, 0.5),
        "BLOODSTREAM · FORWARD+ PULSE",
        [RN("142.0 FPS cool", font=FONT_MONO, size=29, weight="bold", color=EMER),
         RN("  ·  0.001 ms swap  ·  ", font=FONT_MONO, size=25, weight="medium", color="#FFFFFFB8"),
         RN("ZERO CRASH", weight="heavy", color=EMER, size=27)],
        "ZERO CRASH", "ALL 5 PACKS THAT CRASHED THE JVM WITH A NATIVE SIGSEGV",
        crash_chips, "#FF6B6B", "BLOODSTREAM: 5 / 5 · ZERO CRASH"))

    # 19 — Insanity side-by-side (Iris runs it — Bloodstream runs it 4.7x faster)
    badge = lbl_badge([
        RN("#11", font=FONT_MONO, weight="bold", color=HOT, size=34),
        RN("  Insanity Shader", weight="heavy", color=TEXT, size=36),
        RN("   ·   Same Pack, Same Camera   ·   12 Chunks   ·   2560×1664 Retina", weight="semibold", color="#FFFFFF9E", size=29),
    ])
    sl = split_ab(
        "19_better_insanity.png", badge,
        P["iris_shots"] / "iris_11_insanity-shader.png", P["cool"] / "bs_11_insanity-shader_pulse.png",
        "LEFT · IRIS 1.8.12 · #11", [
            RN("31.6 FPS", font=FONT_MONO, size=31, weight="bold", color=AMBER),
            RN("  ·  2,777 ms load  ·  ", font=FONT_MONO, size=25, weight="medium", color="#FFFFFF8F"),
            RN("flat black water", size=27, weight="bold", color="#FCD34D"),
        ],
        "RIGHT · BLOODSTREAM · FORWARD+ PULSE", [
            RN("146.8 FPS cool", font=FONT_MONO, size=28, weight="bold", color=EMER),
            RN(" (117.0 sust.)", font=FONT_MONO, size=24, weight="medium", color="#FFFFFF8F"),
            RN("  ·  ", font=FONT_MONO, size=24, weight="medium", color=DIM),
            RN("crisp shadows & water", size=27, weight="bold", color=TEXT),
        ], speedup="4.7×", speedup_w=226)
    out.append(sl)
    return out


# ================================================================ CH 6 — UX SHOWCASE
DRAWER_FOOTNOTE = ("*Instantaneous HUD FPS dips during consecutive 2560×1664 PNG readback captures; "
                   "measured gameplay FPS is 105–161 FPS.")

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
        sl.add(rect(rx, 986, rw, 148, radius=22, fill="#FFFFFF08", stroke="#FFFFFF14", sw=1.2))
        sl.add(txt(rx + 24, 1004, rw - 48, 116, s=footnote, size=21, weight="medium", color="#FFFFFF8A", wrap=True, lineGap=5, lineHeight=28))

    sl.add(txt(lx, 1370, 1000, 30, s="REAL CAPTURE · 2560×1664 RETINA · MINECRAFT 1.21.1 · BLOODSTREAM 0.0.13",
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
        sl.add(rect(lx, 980, lw, 154, radius=22, fill="#FFFFFF08", stroke="#FFFFFF14", sw=1.2))
        sl.add(txt(lx + 24, 998, lw - 48, 122, s=DRAWER_FOOTNOTE, size=21, weight="medium", color="#FFFFFF8A", wrap=True,
                   lineGap=5, lineHeight=28))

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
                            ("Target: Complementary", "Bloodstream Forward+ Pulse — the swap happens inside one transition.", CRIMSON)]:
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
        "Built-in profiler with the Blood native badge: 15.5 µs eval, 97% shadow cache hit and live JSON export.",
        ["15.5 µs EVAL", "97% CACHE HIT", "BLOOD NATIVE", "LIVE JSON"],
        [("Blood Native", "Native Blood library active — badge shown live in the tab.", EMER),
         ("15.5 µs Eval", "Real-time expression evaluation with 97% shadow cache hit.", AMBER),
         ("Live JSON Dump", "Copy raw profiler JSON straight from the drawer.", SKY)],
        footnote=DRAWER_FOOTNOTE))
    out.append(showcase(
        "24_split_solas_insanity.png", P["show"] / "split_solas_vs_insanity.png",
        [RN("LIVE", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Press V  ·  Live Split-Screen Comparator  ·  Solas | Insanity in 1 Frame", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · IN-GAME UX · 05", "Press V:\nSplit-Screen",
        "Two shaders in one frame — Solas on the left, Insanity on the right — split by a live draggable line.",
        ["PRESS V", "1 FRAME", "SOLAS | INSANITY", "LIVE SPLIT"],
        [("Left: Solas", "Rose-gold atmosphere with soft clouds and godrays.", CRIMSON),
         ("Right: Insanity", "Dark horror look with crisp shadows and water.", SKY),
         ("One frame", "Both render pipelines composed side by side, live.", EMER)]))
    out.extend(build_wave_frames())
    out.append(showcase(
        "25_trans_artery.png", P["show"] / "trans_artery_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Artery Wipe  ·  Organic Liquid Curtain  ·  64 FPS", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 02 / 06", "Artery\nWipe",
        "An organic liquid curtain sweeps the screen with a noise-warped glowing edge — 64 FPS at full 2560×1664.",
        ["ORGANIC CURTAIN", "64 FPS", "AUTO ON SWAP"],
        [("Transition 2 of 6", "Plays automatically on every shader swap.", CRIMSON),
         ("Noise-warped edge", "Liquid crimson curtain with an incandescent rim.", ORANGE),
         ("64 FPS", "Measured while capturing the transition at 2560×1664.", EMER)]))
    out.append(showcase(
        "26_trans_iris.png", P["show"] / "trans_iris_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Iris Portal  ·  Radial Lens Aperture  ·  70 FPS", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 03 / 06", "Iris\nPortal",
        "A radial lens aperture opens from the centre of the screen to the corners — 70 FPS at full 2560×1664.",
        ["RADIAL APERTURE", "70 FPS", "AUTO ON SWAP"],
        [("Transition 3 of 6", "Plays automatically on every shader swap.", CRIMSON),
         ("Radial lens aperture", "Opens from the centre of the screen to the corners.", VIOLET),
         ("70 FPS", "Measured while capturing the transition at 2560×1664.", EMER)]))
    out.append(showcase(
        "27_trans_dissolve.png", P["show"] / "trans_dissolve_50.png",
        [RN("TRANSITION", size=27, weight="heavy", tracking=2.2, color=HOT),
         RN("   Dissolve  ·  Worley / fBM Morph  ·  90 FPS", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · ENGINE TRANSITION · 04 / 06", "Dissolve",
        "Worley and fBM noise threshold morph with an incandescent hot edge band — 90 FPS at full 2560×1664.",
        ["WORLEY / fBM", "90 FPS", "AUTO ON SWAP"],
        [("Transition 4 of 6", "Plays automatically on every shader swap.", CRIMSON),
         ("Worley / fBM morph", "Noise threshold morph with a hot edge band.", AMBER),
         ("90 FPS", "Measured while capturing the transition at 2560×1664.", EMER)]))
    out.append(showcase(
        "28_night_photon.png", P["show"] / "night_photon.png",
        [RN("SHOWCASE", size=27, weight="heavy", tracking=2.2, color=TEAL),
         RN("   Photon  ·  Midnight Aurora Borealis & Glowing Village", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · SHADER SHOWCASE · NIGHT", "Midnight\nAurora",
        "Photon runs natively on Bloodstream: aurora borealis overhead, a lit village and clear water below.",
        ["PHOTON", "AURORA BOREALIS", "NIGHT SKY"],
        [("Photon Shaders", "#04 on Modrinth — Iris failed to load this pack on macOS.", AMBER),
         ("Aurora Borealis", "Animated night-sky bands and a glowing horizon.", TEAL),
         ("Glowing Village", "Torch-lit houses and water reflections at midnight.", ORANGE)], top_icon_color=TEAL, kicker_color=TEAL))
    out.append(showcase(
        "29_sunset_solas.png", P["show"] / "sunset_solas.png",
        [RN("SHOWCASE", size=27, weight="heavy", tracking=2.2, color=ROSE),
         RN("   Solas  ·  Rose-Gold Sunset", size=32, weight="bold", color="#FFFFFFE6")],
        "CH 6 · SHADER SHOWCASE · SUNSET", "Rose-Gold\nSunset",
        "Solas renders a rose-gold sunset with soft clouds and warm haze — a pack Iris cannot load on macOS.",
        ["SOLAS", "ROSE-GOLD SUNSET", "#05 MODRINTH"],
        [("Solas Shader", "#05 on Modrinth — Iris hits a GL44 NullPointerException.", AMBER),
         ("Rose-gold sky", "Warm sunset palette with layered soft clouds.", ROSE),
         ("Haze & light", "Atmospheric scattering across the whole horizon.", AMBER)], top_icon_color=ROSE, kicker_color=ROSE))
    return out


TOUR_RANKS = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 15, 16, 17, 19, 20, 21, 25, 27, 28, 29, 30]

def build_tour_frames():
    slides = []
    n = len(TOUR_RANKS)
    for i, rank in enumerate(TOUR_RANKS):
        rec = BY_RANK[rank]
        slug = rec["slug"]
        shot = P["bs_pulse"] / f"bs_{rank:02d}_{slug}_pulse.png"
        fps = rec["bs_pulse_avg_fps"]
        name = f"tour_{i + 1:02d}.png"
        sl = Slide(name, "#06060B")
        sl.add(img(shot, 0, 0, W, H, focus=(0.5, 0.52)))
        top_scrim(sl, 230, "#000000E0")
        sl.add(rect(0, 1210, W, 230, gradient=grad([(0, "#03030800"), (0.6, "#030308B8"), (1, "#030308F0")], "v")))
        sl.add(pill("tc", 1720, 34, runs=[
            RN("INSTANT 0.002 ms SWAP", size=33, weight="black", tracking=1.0, color=TEXT),
            RN("   ·   All 30 Modrinth Top-30 Shaders   ·   ", size=31, weight="semibold", color="#FFFFFFB8"),
            RN(f"#{rank:02d} {SHORT_NAMES[rank]}", size=33, weight="black", color=TEXT),
            RN("   ·   ", size=31, weight="bold", color="#FFFFFF66"),
            RN(f"{fps:.0f} FPS", font=FONT_MONO, size=33, weight="bold", color=EMER),
        ], size=33, weight="bold", padX=40, padY=20, fill="#09090FF5", border="#FFFFFF33", icon="dot", iconColor=CRIMSON,
            iconSize=24, iconGap=16, shadow=SHADOW_PILL))
        # bottom-left info pill
        sl.add(pill("bl", 44, H - 36, runs=[
            RN(f"RANK #{rank:02d} / 30", font=FONT_MONO, size=24, weight="bold", color="#FFFFFFE6"),
            RN("   ·   Bloodstream Pulse · 12 Chunks · 2560×1664 Retina · sustained sweep avg FPS", size=24, weight="semibold", color="#FFFFFFA6"),
        ], padX=28, padY=14, fill="#09090FEB", border="#FFFFFF2E", shadow=SHADOW_PILL))
        # bottom-right progress
        bx, by, bw_ = 2846, 1366, 550
        sl.add(txt(bx, by - 42, bw_, 30, runs=[RN("INSTANT SWAP TOUR", size=21, weight="heavy", tracking=2.0, color="#FFFFFF80")],
                   valign="center"))
        sl.add(txt(bx, by - 42, bw_, 30, runs=[RN(f"{i + 1:02d} / {n}", font=FONT_MONO, size=24, weight="bold", color=TEXT)],
                   align="right", valign="center"))
        sl.add(rect(bx, by, bw_, 12, radius=6, fill="#FFFFFF2E"))
        sl.add(rect(bx, by, bw_ * (i + 1) / n, 12, radius=6, gradient=grad([(0, "#E11D48"), (1, "#FB7185")], "h")))
        # side rank block (left-middle) for dynamism
        sl.add(rect(44, 1118, 330, 96, radius=24, fill="#09090FEB", stroke="#FFFFFF2E", sw=1.5, shadow=SHADOW_PILL))
        sl.add(txt(74, 1130, 290, 72, runs=[RN(f"#{rank:02d}", font=FONT_MONO, size=50, weight="black", color=HOT),
                                            RN("  / 30", font=FONT_MONO, size=26, weight="bold", color="#FFFFFF66")], valign="center"))
        slides.append(sl)
    return slides


# ================================================================ CH 7 — TABLE & OUTRO
def build_table():
    sl = Slide("30_table_30.png", "#06060C")
    sl.add(radial(-300, -420, 1900, 1100, [(0, "#FF2D5526"), (1, "#FF2D5500")]))
    sl.add(radial(1900, -420, 1900, 1000, [(0, "#6366F124"), (1, "#6366F100")]))
    kicker(sl, 64, 26, "CH 7 · FULL RANKED RESULTS · MODRINTH TOP 30 · REAL MEASURED DATA", size=23)
    sl.add(txt(64, 52, 1800, 72, runs=[RN("All 30 Shaders", size=58, weight="black", tracking=-1.5, color=TEXT),
                                       RN("  —  Iris vs Bloodstream", size=58, weight="black", tracking=-1.5, color=HOT)],
               valign="center"))
    sl.add(flow(1700, 56, 1676, 68, [
        pill("cl", 0, 0, runs=[RN("Iris OK ", size=24, weight="bold", color="#FFFFFFD9"), RN("15", font=FONT_MONO, size=25, weight="bold", color=EMER)],
             padX=22, padY=14, fill="#34D39917", border="#34D3994D", shadow=None, icon="dot", iconColor=EMER, iconSize=17, iconGap=11),
        pill("cl", 0, 0, runs=[RN("Iris FAIL ", size=24, weight="bold", color="#FFFFFFD9"), RN("10", font=FONT_MONO, size=25, weight="bold", color=AMBER)],
             padX=22, padY=14, fill="#FBBF2417", border="#FBBF244D", shadow=None, icon="dot", iconColor=AMBER, iconSize=17, iconGap=11),
        pill("cl", 0, 0, runs=[RN("Iris CRASH ", size=24, weight="bold", color="#FFFFFFD9"), RN("5", font=FONT_MONO, size=25, weight="bold", color="#FF6B6B")],
             padX=22, padY=14, fill="#FF375F17", border="#FF375F4D", shadow=None, icon="dot", iconColor="#FF6B6B", iconSize=17, iconGap=11),
        pill("cl", 0, 0, runs=[RN("Bloodstream ", size=24, weight="bold", color="#FFFFFFD9"), RN("30 / 30 OK", font=FONT_MONO, size=25, weight="bold", color=EMER)],
             padX=22, padY=14, fill="#34D3991F", border="#34D39966", shadow=None, icon="badge", iconColor=EMER, iconGlyph="✓",
             iconGlyphColor="#052E1F", iconSize=22, iconGap=10),
    ], gap=10, align="right"))

    colW, gap = 1642, 28
    xs = [64, 64 + colW + gap]
    top = 142
    rowY0 = 186
    rowStep = 76
    rowH = 70
    headers = [
        ("RANK", 22, 62, "left"),
        ("PACK", 86, 436, "left"),
        ("IRIS 1.8.12", 528, 260, "left"),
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
        fg, bg_, bd, _ = status_style[st]
        sl.add(rect(x0, y, colW, rowH, radius=16, fill="#FFFFFF08" if row % 2 == 0 else "#FFFFFF03", stroke="#FFFFFF0D", sw=1.2))
        sl.add(rect(x0 + 8, y + 18, 5, rowH - 36, radius=2.5, fill=fg, alpha=0.85))
        # rank
        rk = int(rec["rank"])
        sl.add(txt(x0 + 24, y, 60, rowH, s=f"#{rk:02d}", font=FONT_MONO, size=25, weight="bold",
                   color=rank_colors.get(rk, "#FFFFFF73"), valign="center"))
        # pack name
        sl.add(txt(x0 + 88, y, 436, rowH, s=rec["title"], size=24.5, weight="semibold", color="#FFFFFFF0", valign="center", truncate=True))
        # iris cell
        ix = x0 + 530
        if st == "OK":
            chipw = 58
            sl.add(rect(ix, y + 20, chipw, 30, radius=10, fill=bg_, stroke=bd, sw=1.2))
            sl.add(txt(ix, y + 20, chipw, 30, s="OK", font=FONT_MONO, size=19, weight="bold", color=fg, align="center", valign="center"))
            sl.add(txt(ix + chipw + 12, y, 190, rowH, runs=[RN(f"{rec['iris_fps']:.1f}", font=FONT_MONO, size=26, weight="bold", color=TEXT),
                                                             RN(" FPS", font=FONT_MONO, size=20, weight="medium", color="#FFFFFF73")],
                       valign="center"))
        else:
            lab = "FAIL" if st == "FAIL" else "CRASH"
            chipw = 74 if st == "FAIL" else 88
            sl.add(rect(ix, y + 20, chipw, 30, radius=10, fill=bg_, stroke=bd, sw=1.2))
            sl.add(txt(ix, y + 20, chipw, 30, s=lab, font=FONT_MONO, size=19, weight="bold", color=fg, align="center", valign="center"))
            sl.add(txt(ix + chipw + 10, y, 160, rowH, s=IRIS_REASON[rk], font=FONT_MONO, size=20, weight="medium", color="#FFFFFF8A", valign="center"))
        # bs avg / med
        bx = x0 + 802
        sl.add(txt(bx, y, 258, rowH, runs=[RN(f"{rec['bs_pulse_avg_fps']:.1f}", font=FONT_MONO, size=25, weight="bold", color=TEXT),
                                            RN(" / ", font=FONT_MONO, size=21, weight="medium", color="#FFFFFF59"),
                                            RN(f"{rec['bs_pulse_med_fps']:.1f}", font=FONT_MONO, size=23, weight="medium", color="#FFFFFF9E")],
                   valign="center"))
        # speedup
        if st == "OK" and rec.get("speedup_vs_iris"):
            sl.add(txt(x0 + 1178 - 104, y, 104, rowH, s=f"{rec['speedup_vs_iris']:.1f}×", font=FONT_MONO, size=25, weight="bold", color=EMER, align="right", valign="center"))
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
               s="Avg / Med = sustained 30-pack sweep · Bloodstream Pulse · 12 chunks · 2560×1664 Retina   ·   Speedup = sweep mean FPS ÷ Iris FPS   ·   SSIM vs Iris 1.8.12 (15 Iris-working packs)   ·   Size: original Modrinth zip → compiled .blood atlas",
               size=21, weight="medium", color="#FFFFFF6B", align="center", valign="center"))
    sl.add(txt(64, fy + 34, 3312, 28,
               s="Iris FPS is shown only when the pack loaded (OK). FAIL / CRASH rows show the real Iris failure cause; Bloodstream runs all 30.",
               size=21, weight="medium", color="#FFFFFF59", align="center", valign="center"))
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
    sl.add(txt(420, 300, 2600, 46, s="Standalone Minecraft 1.21.1 Shader Mod Loader & Compiler  ·  Blood 0.0.13",
               size=33, weight="medium", color="#FFFFFFB3", align="center", valign="center"))

    cards = [
        ("PACK FOOTPRINT", [RN("108 ", color=TEXT), RN("KB", color=EMER, size=62)], 96,
         "all 30 packs", "vs 112.8 MB original zips", "1,040× SMALLER", [(0, "#047857"), (1, "#34D399")], "#FFFFFF",
         "All 30 compiled Bloodstream packs vs the 30 original Modrinth zips (over 10,000 GLSL files)."),
        ("SELF-CONTAINED JAR", [RN("1.7 ", color=TEXT), RN("MB", color=AMBER, size=62)], 96,
         "mod JAR", "vs 80.1 MB unpacked", "47× SMALLER", [(0, "#B45309"), (1, "#FBBF24")], "#0B0B12",
         "One mod JAR with the native Blood library inside — 47× smaller than the unpacked Iris footprint."),
        ("BLOOD 0.0.13 COMPILER", [RN("40 ", color=TEXT), RN("ms", color=ROSE, size=62)], 96,
         "30-pack compile · 218.6 ns/frame", "bit-exact evaluation", "0 / 2,976 BIT MISMATCHES", [(0, "#9F1239"), (1, "#FF375F")], "#FFFFFF",
         "Compiles all 30 packs into one atlas in 40 ms; the compiler suite passes 0 / 2,976 bit mismatches."),
        ("MULTI-LOADER", [RN("Multi-", color=TEXT), RN("Loader", color=SKY)], 84,
         "one Blood shader core", "NeoForge · Fabric/Quilt · Forge · Paper", "WINDOWS RTX READY", [(0, "#0369A1"), (1, "#38BDF8")], "#FFFFFF",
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
        sl.add(txt(x + 46, cy0 + 232, cw - 92, 32, s=sub2, size=23, weight="medium", color=MUTED, valign="center"))
        sl.add(pill("tl", x + 46, cy0 + 278, s=chip_txt, size=27, weight="heavy", tracking=0.8, color=chip_fg, padX=26, padY=13,
                    bgGradient=grad(cgrad, "diag"), border="#FFFFFF33", sw=1.5,
                    shadow={"blur": 24, "dx": 0, "dy": 8, "color": "#00000073"}))
        sl.add(txt(x + 46, cy0 + 356, cw - 92, 112, s=desc, size=25, weight="medium", color="#FFFFFFAD", wrap=True, lineGap=5, lineHeight=34))

    # Scoreline strip
    sx, sy, sw_, sh_ = 96, 934, 3248, 184
    sl.add(rect(sx, sy, sw_, sh_, radius=36, fill="#0B0B15E6", stroke="#FFFFFF1C", sw=1.5, shadow=SHADOW_CARD))
    cells = [
        ("BLOODSTREAM PACKS RUN", [RN("30 / 30", color=EMER)], "every Modrinth top-30 pack loads & renders"),
        ("IRIS PACKS RUN ON macOS", [RN("15 / 30", color=AMBER)], "10 FAIL to compile · 5 CRASH the JVM"),
        ("SUSTAINED MEAN FPS", [RN("105.5", color=TEXT), RN(" vs ", size=30, color="#FFFFFF66"), RN("33.3", size=40, color="#FFFFFFA6")], "30-pack sweep · Bloodstream vs the 15 Iris-working packs"),
        ("MEAN SSIM · 15 PACKS", [RN("0.7578", color=EMER)], "pixel similarity against Iris 1.8.12 output"),
    ]
    cwid = sw_ / 4
    for i, (lab, vrun, sub) in enumerate(cells):
        x = sx + i * cwid
        if i > 0:
            sl.add(line(x, sy + 42, x, sy + sh_ - 42, "#FFFFFF14", 1.5))
        sl.add(txt(x + 16, sy + 28, cwid - 32, 28, s=lab, size=21, weight="heavy", tracking=1.8, color="#FFFFFF7A", align="center", valign="center"))
        sl.add(txt(x + 12, sy + 62, cwid - 24, 66, runs=vrun, size=52, weight="black", tracking=-1.0, align="center", valign="center"))
        sl.add(txt(x + 16, sy + 134, cwid - 32, 30, s=sub, size=22, weight="medium", color="#FFFFFF8A", align="center", valign="center"))

    sl.add(txt(170, 1300, 3100, 38,
               s="Mean SSIM 0.7578 across 15 Iris-working packs  ·  30/30 Bloodstream OK  ·  Apple M4 MacBook Air 2560×1664 Retina",
               size=26, weight="semibold", color="#FFFFFF8A", align="center", valign="center"))
    sl.add(txt(170, 1356, 3100, 30, s="BLOODSTREAM  ·  STANDALONE  ·  ZERO IRIS  ·  MINECRAFT 1.21.1", size=22, weight="heavy",
               tracking=3.2, color=HOT, align="center", valign="center"))
    return sl


# ================================================================ PLAN
# (key, nominal seconds).  Keys: slide filename, "@wave" (30 frames x2 @12fps), "@tour" (24 frames x0.25s)
PLAN = [
    ("01_hero.png", 12.0), ("02_hero_vanilla.png", 10.0),
    # CH 2 — 8 side-by-side A/B slides
    ("03_ab_01_comp.png", 5.5), ("04_ab_02_unbound.png", 5.5), ("05_ab_03_bsl.png", 5.5), ("06_ab_19_spook.png", 5.5),
    ("07_ab_25_bslclassic.png", 5.5), ("08_ab_06_bliss.png", 5.5), ("09_ab_10_sdv.png", 5.5), ("10_ab_16_hysteria.png", 5.5),
    # CH 3 — 32-chunk render distance
    ("11_rd32_comp.png", 7.0), ("12_rd32_makeup.png", 6.5), ("13_rd32_bsl.png", 6.5),
    # CH 4 — architecture + pixel diff
    ("14_arch_bars.png", 14.0), ("15_pixel_diff_triptych.png", 14.0),
    # CH 5 — macOS compatibility
    ("16_fail_photon.png", 7.0), ("17_fail_solas.png", 7.0), ("18_crash_bloop.png", 7.0), ("19_better_insanity.png", 7.0),
    # CH 6 — UX showcase
    ("20_drawer_packs.png", 3.5), ("21_drawer_knobs.png", 3.5), ("22_drawer_fx.png", 3.5), ("23_drawer_bench.png", 3.0),
    ("24_split_solas_insanity.png", 3.0),
    ("@wave", 5.0),
    ("25_trans_artery.png", 2.0), ("26_trans_iris.png", 2.0), ("27_trans_dissolve.png", 2.0),
    ("28_night_photon.png", 2.0), ("29_sunset_solas.png", 1.5),
    ("@tour", 6.0),
    # CH 7 — table + outro
    ("30_table_30.png", 13.0), ("31_outro.png", 10.0),
]
KEYFRAMES = [("kf_01_hero.png", 5.0), ("kf_02_ab.png", 25.0), ("kf_03_arch.png", 92.0),
             ("kf_04_drawer.png", 148.0), ("kf_05_table.png", 185.0)]


# ================================================================ BUILD SLIDES
def build_all_slides():
    slides = []
    slides.append(build_hero())
    slides.append(build_hero_vanilla())
    slides.extend(build_ch2())
    slides.extend(build_ch3())
    slides.append(build_arch())
    slides.append(build_triptych())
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
    run(["ffmpeg", "-y", "-hide_banner", "-loglevel", "error", "-i", str(VOICE_MP3),
         "-af", "atempo=1.18,loudnorm=I=-16:TP=-1.5:LRA=11", "-c:a", "aac", "-b:a", "192k", str(VOICE_NORM)])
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
    ap.add_argument("--no-encode", action="store_true")
    ap.add_argument("--encode-only", action="store_true")
    ap.add_argument("--only", default=None, help="render only slides whose filename contains this substring (test mode)")
    ap.add_argument("--crf", type=int, default=19)
    ap.add_argument("--preset", default="fast")
    args = ap.parse_args()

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

        # verify all planned PNGs exist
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
    for name, t in KEYFRAMES:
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
