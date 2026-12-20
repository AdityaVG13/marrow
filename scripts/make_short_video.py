#!/usr/bin/env python3
"""make_short_video.py — builds the punchy ~20s Bloodstream v3 short-form demo video
in both 3440x1440 (21:9 ultrawide) and 1920x1080 (letterboxed 16:9).

Uses tools/render_slides (Objective-C / CoreGraphics compositor), bench/combined-30.json,
and 100% real Bloodstream v3 / Iris 1.8.12 captured screenshots.
Writes all temporary slide PNGs to bench/handover/short-slides/ and spec/concat/plan/report
to bench/handover/short_* so it never collides with the long handover video build.
"""

from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BENCH = ROOT / "bench"
DIST = ROOT / "dist"
HANDOVER = BENCH / "handover"
SLIDES_DIR = HANDOVER / "short-slides"
KEYFRAMES_DIR = HANDOVER / "short-keyframes"
SPEC_PATH = HANDOVER / "short_slides_spec.json"
CONCAT_PATH = HANDOVER / "short_concat.txt"
PLAN_PATH = HANDOVER / "short_plan.json"
REPORT_PATH = HANDOVER / "short_report.json"

VOICE_MP3 = HANDOVER / "voice-short.mp3"
VOICE_NORM = HANDOVER / "voice-short-norm.m4a"
OUT_3440 = HANDOVER / "bloodstream-short-3440x1440.mp4"
OUT_1080 = HANDOVER / "bloodstream-short-1080p.mp4"

RENDERER = ROOT / "tools" / "render_slides"
RENDERER_SRC = ROOT / "tools" / "render_slides.m"

W, H, FPS = 3440, 1440, 30
BOTTOM_SAFE = 140  # >= 115 px above bottom edge so player controls never overlap
BOTTOM_Y = H - BOTTOM_SAFE
BG_BASE = "#07090F"
TAIL_PAD_S = 0.80
FADE_IN_S = 0.16
FADE_OUT_S = 0.34

# ---------------------------------------------------------------- palette
TEXT = "#FFFFFF"
SOFT = "#FFFFFFDE"
MUTED = "#FFFFFFA8"
DIM = "#FFFFFF70"
CRIMSON = "#FF375F"
CRIMSON_DEEP = "#E11D48"
ROSE = "#FB7185"
HOT = "#FF6B8A"
EMER = "#34D399"
EMER_DEEP = "#059669"
AMBER = "#FBBF24"
RED = "#FF5D5D"
SKY = "#38BDF8"
VIOLET = "#A78BFA"
SLATE = "#94A3B8"
IRIS_BLUE = "#818CF8"

FONT_SANS, FONT_MONO = "sans", "mono"
SHADOW_PILL = {"blur": 36, "dx": 0, "dy": 14, "color": "#000000B8"}
SHADOW_CARD = {"blur": 44, "dx": 0, "dy": 18, "color": "#00000099"}

# ---------------------------------------------------------------- paths
IRIS_SHOTS = BENCH / "iris-full30" / "shots"
SMOKE5_SHOTS = BENCH / "v3-smoke5" / "shots"
PULSE_SHOTS = BENCH / "v3-final-rd12-pulse" / "shots"
SHOW_SHOTS = BENCH / "v3-final-showcase" / "shots"

# ---------------------------------------------------------------- data
COMBINED = json.loads((BENCH / "combined-30.json").read_text())
BY_RANK = {int(r["rank"]): r for r in COMBINED}

SHORT_NAMES = {
    1: "Complementary Reimagined",
    2: "Complementary Unbound",
    3: "BSL Shaders",
    4: "Photon Shaders",
    5: "Solas Shader",
    6: "Bliss Shaders",
    7: "MakeUp - Ultra Fast",
    8: "Rethinking Voxels",
    9: "Mellow",
    10: "Super Duper Vanilla",
    11: "Insanity Shader",
    12: "AstraLex Shaders",
    13: "Miniature Shader",
    14: "Pastel Shaders",
    15: "Nostalgia Shader",
    16: "Hysteria Shaders",
    17: "Potato Shaders",
    18: "Kappa Shader",
    19: "Spooklementary",
    20: "VanillAA",
    21: "I Like Vanilla",
    22: "Vanilla Plus Shader",
    23: "Visual Vibrance",
    24: "Noble Shaders",
    25: "BSL Shaders - Classic",
    26: "Shrimple",
    27: "Bloop Shaders",
    28: "FastPBR",
    29: "E-LITE Shaders",
    30: "Clarity",
}

IRIS_REASON = {
    4: "17 samplers",
    5: "GL44 / NPE",
    8: "load error",
    15: "GLSL 430",
    18: "GLSL 430",
    23: "load error",
    24: "load error",
    26: "load error",
    28: "load error",
    30: "load error",
    12: "SIGSEGV",
    14: "SIGSEGV",
    22: "SIGSEGV",
    27: "SIGSEGV",
    29: "SIGSEGV",
}

# 18 real v3 shots for the rapid 0.20s instant-swap tour
TOUR_ITEMS = [
    ("rank", 1, None, (0.5, 0.46)),
    ("rank", 2, None, (0.5, 0.46)),
    ("rank", 3, None, (0.5, 0.46)),
    ("rank", 6, None, (0.5, 0.46)),
    ("rank", 7, None, (0.5, 0.46)),
    ("rank", 4, "FAIL IN IRIS", (0.5, 0.46)),
    ("rank", 5, "FAIL IN IRIS", (0.5, 0.46)),
    ("rank", 10, None, (0.5, 0.46)),
    ("rank", 9, None, (0.5, 0.46)),
    ("rank", 13, None, (0.5, 0.46)),
    ("rank", 11, None, (0.5, 0.46)),
    ("rank", 16, None, (0.5, 0.46)),
    ("rank", 19, None, (0.5, 0.46)),
    ("rank", 17, None, (0.5, 0.46)),
    ("rank", 25, None, (0.5, 0.46)),
    ("rank", 27, "CRASH IN IRIS", (0.5, 0.46)),
    ("show", "night_photon.png", ("NIGHT", 4, "FAIL IN IRIS"), (0.5, 0.30)),
    ("show", "sunset_solas.png", ("SUNSET", 5, "FAIL IN IRIS"), (0.5, 0.44)),
]

# Nominal durations (sum = 20.50s), scaled proportionally to Ds + 0.8s
# Beat 1: 4.00s (19.5%) | Beat 2: 4.50s (22.0%) | Beat 3: 8.50s (41.5%) | Beat 4: 3.50s (17.1%)
PLAN = [
    ("s01_iris_bsl.png", 4.00),
    ("s02a_bs_bsl.png", 2.00),
    ("s02b_bsl_split.png", 2.50),
    ("s03_split_vanilla_comp.png", 0.40),
    ("@wave", 1.50),
    ("s03_drawer_packs.png", 0.55),
    ("s03_drawer_knobs.png", 0.45),
    ("s03_drawer_fx.png", 0.45),
    ("s03_trans_artery.png", 0.35),
    ("s03_trans_iris.png", 0.35),
    ("s03_trans_dissolve.png", 0.40),
    ("s03_split_solas_insanity.png", 0.45),
    ("@tour", 3.60),
    ("s04_scorecard.png", 3.50),
]


def s_(p: Path) -> str:
    return str(p.resolve())


# ---------------------------------------------------------------- render_slides ops
def rect(x, y, w, h, fill=None, radius=0, stroke=None, sw=1.5, gradient=None, shadow=None, alpha=None):
    d = {"op": "rect", "x": x, "y": y, "w": w, "h": h, "radius": radius}
    if fill is not None:
        d["fill"] = fill
    if gradient is not None:
        d["gradient"] = gradient
    if stroke is not None:
        d["stroke"] = stroke
        d["strokeWidth"] = sw
    if shadow is not None:
        d["shadow"] = shadow
    if alpha is not None:
        d["alpha"] = alpha
    return d


def grad(stops, direction="v"):
    return {"dir": direction, "stops": stops}


def radial(x, y, w, h, stops):
    return {"op": "radial", "x": x, "y": y, "w": w, "h": h, "stops": stops}


def line(x1, y1, x2, y2, color="#FFFFFF26", width=1.5):
    return {"op": "line", "x1": x1, "y1": y1, "x2": x2, "y2": y2, "color": color, "width": width}


def img(path: Path, x, y, w, h, mode="fill", focus=(0.5, 0.5), radius=0, zoom=None, tiny=None, alpha=None):
    d = {"op": "image", "path": s_(path), "x": x, "y": y, "w": w, "h": h, "mode": mode}
    if radius:
        d["radius"] = radius
    if mode == "fill":
        d["focus"] = [focus[0], focus[1]]
        if zoom is not None:
            d["zoom"] = zoom
    if mode == "backdrop" and tiny is not None:
        d["tiny"] = tiny
    if alpha is not None:
        d["alpha"] = alpha
    return d


def RN(s, **kw):
    d = {"s": s}
    for k, v in kw.items():
        if v is not None:
            d[k] = v
    return d


def txt(
    x, y, w, h, s=None, runs=None, size=32, weight="regular", font=FONT_SANS,
    color=TEXT, align="left", valign="top", tracking=None, lineGap=None,
    lineHeight=None, wrap=False, truncate=False, gradient=None, shadow=None,
):
    d = {
        "op": "text", "x": x, "y": y, "w": w, "h": h, "size": size,
        "weight": weight, "font": font, "color": color, "align": align, "valign": valign,
    }
    if runs is not None:
        d["runs"] = runs
    else:
        d["s"] = s if s is not None else ""
    if tracking is not None:
        d["tracking"] = tracking
    if lineGap is not None:
        d["lineGap"] = lineGap
    if lineHeight is not None:
        d["lineHeight"] = lineHeight
    if wrap:
        d["wrap"] = True
    if truncate:
        d["truncate"] = True
    if gradient is not None:
        d["gradient"] = gradient
    if shadow is not None:
        d["shadow"] = shadow
    return d


def pill(
    anchor, x, y, s=None, runs=None, lines=None, size=30, weight="semibold", font=FONT_SANS,
    color=TEXT, align=None, tracking=None, padX=26, padY=15, h=None, w=None,
    fill="#090B12F2", bgGradient=None, border="#FFFFFF30", sw=1.5, radius=None,
    shadow="default", icon=None, iconColor=None, iconSize=None, iconGlyph=None,
    iconGlyphColor=None, iconGap=None, lineGap=4,
):
    d = {
        "op": "pill", "anchor": anchor, "x": x, "y": y, "padX": padX, "padY": padY,
        "size": size, "weight": weight, "font": font, "color": color, "lineGap": lineGap,
    }
    if lines is not None:
        d["lines"] = lines
        if align:
            d["align"] = align
    elif runs is not None:
        d["runs"] = runs
    else:
        d["s"] = s if s is not None else ""
    if tracking is not None:
        d["tracking"] = tracking
    if h is not None:
        d["h"] = h
    if w is not None:
        d["w"] = w
    if bgGradient is not None:
        d["bgGradient"] = bgGradient
    else:
        d["fill"] = fill
    if border is not None:
        d["border"] = border
        d["strokeWidth"] = sw
    if radius is not None:
        d["radius"] = radius
    if shadow == "default":
        d["shadow"] = SHADOW_PILL
    elif shadow:
        d["shadow"] = shadow
    if icon:
        d["icon"] = icon
        if iconColor:
            d["iconColor"] = iconColor
        if iconSize is not None:
            d["iconSize"] = iconSize
        if iconGlyph:
            d["iconGlyph"] = iconGlyph
        if iconGlyphColor:
            d["iconGlyphColor"] = iconGlyphColor
        if iconGap is not None:
            d["iconGap"] = iconGap
    return d


def flow(x, y, w, h, items, gap=14, align="center", wrap=False, rowGap=None, vcenter=False):
    d = {"op": "flow", "x": x, "y": y, "w": w, "h": h, "gap": gap, "align": align, "items": items}
    if wrap:
        d["wrap"] = True
    if rowGap is not None:
        d["rowGap"] = rowGap
    if vcenter:
        d["vcenter"] = True
    return d


class Slide:
    def __init__(self, name: str, bg: str = BG_BASE):
        self.name = name
        self.out = s_(SLIDES_DIR / name)
        self.bg = bg
        self.ops = []

    def add(self, *ops):
        for o in ops:
            if isinstance(o, list):
                self.ops.extend(o)
            elif o is not None:
                self.ops.append(o)
        return self

    def spec(self):
        return {"out": self.out, "w": W, "h": H, "bg": self.bg, "ops": self.ops}


def make_slide(name: str, bg: str = BG_BASE) -> Slide:
    return Slide(name, bg)


# ---------------------------------------------------------------- shared chrome
def top_scrim(sl: Slide, h=220, a0="#03050AFA"):
    sl.add(rect(0, 0, W, h, gradient=grad([
        (0.0, a0), (0.28, "#03050AD6"), (0.65, "#03050A4D"), (1.0, "#03050A00"),
    ], "v")))


def bottom_scrim(sl: Slide, y=940, a="#03050AF5"):
    sl.add(rect(0, y, W, H - y, gradient=grad([
        (0.0, "#03050A00"), (0.45, "#03050A94"), (0.78, "#03050AE0"), (1.0, a),
    ], "v")))


def divider(sl: Slide, x=1720, glow_w=76, core_w=4):
    hw = glow_w / 2.0
    sl.add(rect(x - hw, 0, glow_w, H, gradient=grad([
        (0.0, "#FF2D5500"), (0.40, "#FF2D5544"), (0.50, "#FF99B0D9"),
        (0.60, "#FF2D5544"), (1.0, "#FF2D5500"),
    ], "h")))
    sl.add(rect(x - core_w / 2.0, 0, core_w, H, fill="#FFFFFF",
                shadow={"blur": 28, "dx": 0, "dy": 0, "color": "#FF375FE0"}))


def metric_pill(anchor, x, y, caption, runs, h=116, icon=None, iconColor=None, padX=32, border="#FFFFFF2E", fill="#090B12F2"):
    return pill(
        anchor, x, y, h=h, align="left", icon=icon, iconColor=iconColor, iconSize=22, iconGap=16,
        padX=padX, radius=30, lineGap=3, fill=fill, border=border, sw=1.6,
        shadow={"blur": 40, "dx": 0, "dy": 16, "color": "#000000B8"},
        lines=[
            {"s": caption, "size": 21, "weight": "heavy", "tracking": 2.0, "color": "#FFFFFF88"},
            {"runs": runs, "size": 30, "weight": "semibold", "color": TEXT},
        ],
    )


def hero_block(big, label, c1, c2, h=116, w=256, shadow_col="#05966966"):
    return {
        "op": "pill", "w": w, "h": h, "radius": 30, "padX": 14, "padY": 8, "align": "center", "lineGap": 0,
        "bgGradient": grad([(0, c1), (1, c2)], "diag"),
        "border": "#FFFFFF48", "strokeWidth": 1.6,
        "shadow": {"blur": 36, "dx": 0, "dy": 14, "color": shadow_col},
        "lines": [
            {"s": big, "size": 50, "weight": "black", "color": "#FFFFFF", "align": "center", "tracking": -1.2},
            {"s": label, "size": 19, "weight": "heavy", "color": "#FFFFFFE8", "align": "center", "tracking": 2.2},
        ],
    }


def fmt_kb(kb: float) -> str:
    return f"{kb:.2f} KB"


def fmt_zip(mb: float) -> str:
    if mb < 0.095:
        return f"{mb * 1024:.0f} KB"
    return f"{mb:.2f} MB"


# ---------------------------------------------------------------- Beat 1: Iris BSL
def build_beat1() -> Slide:
    bsl = BY_RANK[3]
    sl = make_slide("s01_iris_bsl.png")
    sl.add(img(IRIS_SHOTS / "iris_03_bsl-shaders.png", 0, 0, W, H, focus=(0.5, 0.38)))
    top_scrim(sl, 230, "#04050AFA")
    bottom_scrim(sl, 920, "#04050AF5")

    sl.add(pill(
        "tc", W / 2, 42,
        runs=[
            RN("IRIS 1.8.12", size=34, weight="black", color=AMBER, tracking=0.8),
            RN("   ·   ", size=32, weight="bold", color="#FFFFFF55"),
            RN("BSL SHADERS", size=34, weight="heavy", color=TEXT),
            RN("   ·   ", size=32, weight="bold", color="#FFFFFF55"),
            RN(f"{bsl['iris_fps']:.1f} FPS", font=FONT_MONO, size=34, weight="black", color=RED),
            RN("   ·   ", size=32, weight="bold", color="#FFFFFF55"),
            RN("1.1s LOAD", font=FONT_MONO, size=34, weight="bold", color=AMBER),
            RN("   ·   ", size=32, weight="bold", color="#FFFFFF55"),
            RN("M4 AIR", size=33, weight="heavy", color=SOFT),
        ],
        padX=42, padY=22, fill="#0A0910F4", border="#FF5D5D70", sw=2.0,
        icon="dot", iconColor=RED, iconSize=24, iconGap=18,
    ))

    sl.add(metric_pill(
        "bl", 56, BOTTOM_Y,
        "THE PROBLEM  ·  REAL IRIS 1.8.12 CAPTURE",
        [
            RN(f"{bsl['iris_fps']:.1f} FPS", font=FONT_MONO, size=32, weight="black", color=AMBER),
            RN("   ·   ", color="#FFFFFF55"),
            RN(f"{bsl['iris_load_ms']:,.0f} ms load freeze", font=FONT_MONO, size=29, weight="bold", color=SOFT),
            RN("   ·   12 chunks  ·  2560×1664 Retina", size=27, weight="medium", color=MUTED),
        ],
        icon="dot", iconColor=AMBER, border="#FBBF2455",
    ))

    sl.add(flow(
        W - 880, BOTTOM_Y - 116, 824, 116,
        [hero_block("15 / 30", "FAIL OR CRASH", "#991B1B", "#EF4444", w=290, shadow_col="#EF444466")],
        align="right",
    ))
    return sl


# ---------------------------------------------------------------- Beat 2: Reveal + Split
def build_beat2() -> list[Slide]:
    bsl = BY_RANK[3]
    cool_fps = bsl["bs_cool_fps"]  # 110.54
    sust_fps = bsl["bs_pulse_avg_fps"]  # 63.35
    iris_fps = bsl["iris_fps"]  # 22.29
    speedup_cool = cool_fps / iris_fps  # 4.96 -> 5.0x

    # 2a: Full-frame Bloodstream v3 BSL
    s2a = make_slide("s02a_bs_bsl.png")
    s2a.add(img(SMOKE5_SHOTS / "bs_03_bsl-shaders_pulse.png", 0, 0, W, H, focus=(0.5, 0.38)))
    top_scrim(s2a, 230, "#03070AFA")
    bottom_scrim(s2a, 920, "#03070AF5")

    s2a.add(pill(
        "tc", W / 2, 42,
        runs=[
            RN("BLOODSTREAM v3 (BLOOD 0.0.13)", size=32, weight="black", color=EMER, tracking=0.6),
            RN("  ·  ", size=30, weight="bold", color="#FFFFFF55"),
            RN("ZERO IRIS", size=32, weight="black", color=TEXT),
            RN("  ·  ", size=30, weight="bold", color="#FFFFFF55"),
            RN(f"{cool_fps:.1f} FPS COOL", font=FONT_MONO, size=32, weight="black", color=EMER),
            RN("  ·  ", size=30, weight="bold", color="#FFFFFF55"),
            RN(f"{sust_fps:.1f} SUST.", font=FONT_MONO, size=31, weight="bold", color=SOFT),
            RN("  ·  ", size=30, weight="bold", color="#FFFFFF55"),
            RN(f"{speedup_cool:.1f}× FASTER", font=FONT_MONO, size=32, weight="black", color="#FFFFFF"),
        ],
        padX=40, padY=22,
        bgGradient=grad([(0, "#062A20F5"), (1, "#0B3D2EF5")], "h"),
        border="#34D39999", sw=2.2,
        shadow={"blur": 44, "dx": 0, "dy": 14, "color": "#10B98155"},
        icon="badge", iconColor=EMER, iconGlyph="✓", iconGlyphColor="#042419", iconSize=28, iconGap=16,
    ))

    s2a.add(metric_pill(
        "bl", 56, BOTTOM_Y,
        "SAME SCENE  ·  BLOODSTREAM v3 · FORWARD+ PULSE",
        [
            RN(f"{cool_fps:.1f} FPS cool", font=FONT_MONO, size=32, weight="black", color=EMER),
            RN(f"  ({sust_fps:.1f} sust.)", font=FONT_MONO, size=28, weight="bold", color=SOFT),
            RN("   ·   ", color="#FFFFFF55"),
            RN("0.001 ms swap", font=FONT_MONO, size=29, weight="bold", color=SKY),
            RN("   ·   Zero Iris dependency", size=27, weight="medium", color=MUTED),
        ],
        icon="dot", iconColor=EMER, border="#34D39966",
    ))

    s2a.add(flow(
        W - 880, BOTTOM_Y - 116, 824, 116,
        [hero_block(f"{speedup_cool:.1f}×", "FASTER", "#047857", "#34D399", w=260)],
        align="right",
    ))

    # 2b: Crisp side-by-side split (visual twins)
    s2b = make_slide("s02b_bsl_split.png")
    # Identical focus & slight zoom on both halves keeps them aligned while cleanly cropping HUD/hotbar
    s2b.add(
        img(IRIS_SHOTS / "iris_03_bsl-shaders.png", 0, 0, 1720, H, focus=(0.54, 0.52), zoom=1.06),
        img(SMOKE5_SHOTS / "bs_03_bsl-shaders_pulse.png", 1720, 0, 1720, H, focus=(0.54, 0.52), zoom=1.06),
    )
    top_scrim(s2b, 224, "#03050AFA")
    bottom_scrim(s2b, 910, "#03050AF6")
    divider(s2b)

    s2b.add(pill(
        "tc", W / 2, 38,
        runs=[
            RN("#03 BSL SHADERS", size=34, weight="black", color=TEXT),
            RN("   ·   ", color="#FFFFFF55", size=32),
            RN("SIDE-BY-SIDE VISUAL TWINS", size=32, weight="heavy", color=HOT, tracking=1.0),
            RN("   ·   12 Chunks · 2560×1664", size=28, weight="semibold", color=MUTED),
        ],
        padX=42, padY=20, fill="#090B12F5", border="#FFFFFF38",
        icon="dot", iconColor=CRIMSON, iconSize=22, iconGap=16,
    ))

    s2b.add(pill(
        "tl", 56, 44,
        runs=[RN("LEFT  ·  IRIS 1.8.12", size=26, weight="heavy", color=AMBER, tracking=1.4)],
        padX=26, padY=14, fill="#090B12EC", border="#FBBF2455",
        icon="dot", iconColor=AMBER, iconSize=18, iconGap=12,
    ))
    s2b.add(pill(
        "tr", W - 56, 44,
        runs=[RN("RIGHT  ·  BLOODSTREAM v3", size=26, weight="heavy", color=EMER, tracking=1.4)],
        padX=26, padY=14, fill="#06221AEC", border="#34D39966",
        icon="dot", iconColor=EMER, iconSize=18, iconGap=12,
    ))

    s2b.add(metric_pill(
        "bl", 56, BOTTOM_Y,
        "LEFT  ·  ORIGINAL IRIS 1.8.12",
        [
            RN("Iris 1.8.12", size=30, weight="heavy", color=TEXT),
            RN("  ·  ", color="#FFFFFF55"),
            RN(f"{iris_fps:.1f} FPS", font=FONT_MONO, size=32, weight="black", color=AMBER),
            RN("  ·  1.1s load", font=FONT_MONO, size=27, weight="semibold", color=MUTED),
        ],
        icon="dot", iconColor=AMBER, border="#FBBF2455",
    ))

    right_items = [
        hero_block(f"{speedup_cool:.1f}×", "FASTER", "#047857", "#34D399", w=238),
        metric_pill(
            "cl", 0, 0,
            "RIGHT  ·  BLOODSTREAM v3 · PULSE",
            [
                RN("Bloodstream v3", size=29, weight="heavy", color=TEXT),
                RN("  ·  ", color="#FFFFFF55"),
                RN(f"{cool_fps:.1f} FPS cool", font=FONT_MONO, size=30, weight="black", color=EMER),
                RN(f" ({sust_fps:.1f} sust.)", font=FONT_MONO, size=26, weight="bold", color=SOFT),
                RN("  ·  ", color="#FFFFFF55"),
                RN(f"SSIM {bsl['ssim']:.3f}", font=FONT_MONO, size=28, weight="bold", color=TEXT),
                RN("  ·  ", color="#FFFFFF55"),
                RN("0.001 ms swap", font=FONT_MONO, size=27, weight="bold", color=SKY),
            ],
            border="#34D39966",
        ),
    ]
    s2b.add(flow(1640, BOTTOM_Y - 116, W - 1640 - 56, 116, right_items, gap=14, align="right"))
    return [s2a, s2b]


# ---------------------------------------------------------------- Beat 3: Montage
def full_badge_slide(
    name: str, shot: Path, badge_runs: list, dot_color: str = CRIMSON,
    focus=(0.5, 0.48), left_tag: tuple | None = None, right_tag: tuple | None = None,
    border: str = "#FFFFFF38",
) -> Slide:
    sl = make_slide(name)
    sl.add(img(shot, 0, 0, W, H, focus=focus))
    top_scrim(sl, 210, "#03050AF5")
    if left_tag or right_tag:
        bottom_scrim(sl, 1020, "#03050AF0")
    sl.add(pill(
        "tc", W / 2, 40, runs=badge_runs,
        padX=42, padY=20, fill="#090B12F5", border=border, sw=2.0,
        icon="dot", iconColor=dot_color, iconSize=24, iconGap=16,
    ))
    if left_tag:
        lt_text, lt_col = left_tag
        sl.add(pill(
            "bl", 56, BOTTOM_Y,
            runs=[RN(lt_text, size=28, weight="heavy", color=lt_col, tracking=1.2)],
            padX=30, padY=16, fill="#090B12F0", border="#FFFFFF30",
        ))
    if right_tag:
        rt_text, rt_col = right_tag
        sl.add(pill(
            "br", W - 56, BOTTOM_Y,
            runs=[RN(rt_text, size=28, weight="heavy", color=rt_col, tracking=1.2)],
            padX=30, padY=16, fill="#090B12F0", border="#FFFFFF30",
        ))
    return sl


def drawer_slide(name: str, shot: Path, badge_runs: list, kicker_s: str, title_s: str, sub_s: str, r_big: str, r_sub: str) -> Slide:
    """Native-aspect 2216x1440 centered frame so the full-height right-hand drawer is never clipped."""
    sl = make_slide(name)
    sl.add(img(shot, 0, 0, W, H, mode="backdrop", tiny=40))
    sl.add(rect(0, 0, W, H, fill="#05070DD6"))
    px, pw = 612, 2216
    sl.add(rect(px - 40, 0, 40, H, gradient=grad([(0, "#00000000"), (1, "#000000C8")], "h")))
    sl.add(rect(px + pw, 0, 40, H, gradient=grad([(0, "#000000C8"), (1, "#00000000")], "h")))
    sl.add(img(shot, px, 0, pw, H, focus=(0.5, 0.5)))
    sl.add(line(px, 0, px, H, "#FFFFFF33", 2))
    sl.add(line(px + pw - 1, 0, px + pw - 1, H, "#FFFFFF33", 2))

    # Subtle top scrim over sky (left of drawer) + wide pill so capture HUD bar is fully hidden
    sl.add(rect(px, 0, 1730, 150, gradient=grad([
        (0.0, "#03050AF5"), (0.35, "#03050AB8"), (1.0, "#03050A00"),
    ], "v")))
    sl.add(pill(
        "tl", px + 8, 8, w=880, runs=badge_runs,
        padX=34, padY=18, fill="#090B12FA", border="#FF375F70", sw=2.0,
        icon="dot", iconColor=CRIMSON, iconSize=22, iconGap=15,
    ))

    # Left wing typography
    lx, lw = 52, 512
    sl.add(txt(lx, 440, lw, 36, s=kicker_s, size=23, weight="heavy", color=HOT, tracking=2.6))
    sl.add(txt(
        lx, 488, lw, 220, s=title_s, size=68, weight="black", tracking=-1.8,
        wrap=True, lineHeight=74,
        gradient=grad([(0, "#FFFFFF"), (1, "#FFD0DB")], "v"),
    ))
    sl.add(txt(lx, 676, lw, 160, s=sub_s, size=27, weight="medium", color=SOFT, wrap=True, lineHeight=38))

    # Right wing KPI card (above BOTTOM_Y)
    rx, rw = 2876, 512
    sl.add(rect(rx, 540, rw, 220, radius=28, fill="#090B12E8", stroke="#FFFFFF24", sw=1.6, shadow=SHADOW_CARD))
    sl.add(rect(rx + 30, 578, 8, 144, radius=4, gradient=grad([(0, CRIMSON_DEEP), (1, ROSE)], "v")))
    sl.add(txt(rx + 60, 580, rw - 90, 82, s=r_big, font=FONT_MONO, size=58, weight="black", color=TEXT, valign="center"))
    sl.add(txt(rx + 60, 668, rw - 90, 68, s=r_sub, size=25, weight="semibold", color=MUTED, wrap=True, lineHeight=32))
    return sl


def build_wave_frames() -> list[Slide]:
    slides = []
    n = 30
    for i in range(n):
        sl = make_slide(f"s03_wave_{i:02d}.png")
        sl.add(img(SHOW_SHOTS / f"wave_frame_{i:02d}.png", 0, 0, W, H, focus=(0.5, 0.48)))
        top_scrim(sl, 210, "#03050AF2")
        bottom_scrim(sl, 1080, "#03050AE8")
        sl.add(pill(
            "tc", W / 2, 40,
            runs=[
                RN("PULSE WAVE", size=35, weight="black", color=HOT, tracking=1.0),
                RN("   ·   ", size=32, color="#FFFFFF55"),
                RN("3D SHOCKWAVE", size=35, weight="black", color=TEXT),
                RN("   ·   ", size=32, color="#FFFFFF55"),
                RN("0.002 ms SWAP", font=FONT_MONO, size=34, weight="black", color=EMER),
            ],
            padX=42, padY=20, fill="#090B12F5", border="#FF375F80", sw=2.0,
            icon="dot", iconColor=CRIMSON, iconSize=24, iconGap=16,
        ))
        # Bottom-center progress bar (well above H - 115)
        pct = int(round(i * 100.0 / (n - 1)))
        bw = 900
        bx = (W - bw) / 2
        by = BOTTOM_Y - 16
        sl.add(pill(
            "bc", W / 2, by - 26,
            runs=[
                RN("VANILLA  →  COMPLEMENTARY REIMAGINED", size=24, weight="heavy", color=SOFT, tracking=1.4),
                RN("   ·   ", color="#FFFFFF55", size=24),
                RN(f"{pct:02d}%", font=FONT_MONO, size=25, weight="black", color=HOT),
            ],
            padX=30, padY=12, fill="#090B12EE", border="#FFFFFF2C",
        ))
        sl.add(rect(bx, by, bw, 12, radius=6, fill="#FFFFFF2A"))
        sl.add(rect(bx, by, max(16, bw * (i + 1) / n), 12, radius=6,
                    gradient=grad([(0, CRIMSON_DEEP), (1, "#FF99B0")], "h"),
                    shadow={"blur": 18, "dx": 0, "dy": 0, "color": "#FF375FCC"}))
        slides.append(sl)
    return slides


def build_tour_frames() -> list[Slide]:
    slides = []
    total = len(TOUR_ITEMS)
    for i, item in enumerate(TOUR_ITEMS):
        kind = item[0]
        if kind == "rank":
            _, rank, iris_tag, focus = item
            rec = BY_RANK[rank]
            shot = PULSE_SHOTS / f"bs_{rank:02d}_{rec['slug']}_pulse.png"
            label_prefix = f"#{rank:02d}"
            pack_name = SHORT_NAMES[rank]
            fps = rec["bs_pulse_avg_fps"]
            cool = rec.get("bs_cool_fps")
        else:
            _, fname, (tod, rank, iris_tag), focus = item
            rec = BY_RANK[rank]
            shot = SHOW_SHOTS / fname
            label_prefix = f"{tod} · #{rank:02d}"
            pack_name = SHORT_NAMES[rank]
            fps = rec["bs_pulse_avg_fps"]
            cool = rec.get("bs_cool_fps")

        sl = make_slide(f"s03_tour_{i + 1:02d}.png")
        sl.add(img(shot, 0, 0, W, H, focus=focus))
        top_scrim(sl, 210, "#03050AE8")
        bottom_scrim(sl, 1080, "#03050AE8")

        fps_text = f"{cool:.0f} FPS cool" if cool else f"{fps:.0f} FPS"
        runs = [
            RN(label_prefix, font=FONT_MONO, size=34, weight="black", color=HOT),
            RN(f"  {pack_name}", size=35, weight="black", color=TEXT),
            RN("   ·   ", size=32, color="#FFFFFF55"),
            RN(fps_text, font=FONT_MONO, size=34, weight="black", color=EMER),
        ]
        border_col = "#FFFFFF38"
        dot_col = CRIMSON
        if iris_tag == "FAIL IN IRIS":
            runs += [RN("   ·   ", size=30, color="#FFFFFF55"),
                     RN("FAIL IN IRIS", font=FONT_MONO, size=30, weight="black", color=AMBER)]
            border_col = "#FBBF2480"
            dot_col = AMBER
        elif iris_tag == "CRASH IN IRIS":
            runs += [RN("   ·   ", size=30, color="#FFFFFF55"),
                     RN("CRASH IN IRIS", font=FONT_MONO, size=30, weight="black", color=RED)]
            border_col = "#FF5D5D90"
            dot_col = RED

        sl.add(pill(
            "tc", W / 2, 40, runs=runs,
            padX=42, padY=20, fill="#090B12F5", border=border_col, sw=2.0,
            icon="dot", iconColor=dot_col, iconSize=24, iconGap=16,
        ))

        sl.add(pill(
            "bl", 56, BOTTOM_Y,
            runs=[
                RN("INSTANT SWAP TOUR", size=24, weight="heavy", color=TEXT, tracking=1.6),
                RN("   ·   ", color="#FFFFFF55", size=24),
                RN("0.002 ms avg swap", font=FONT_MONO, size=25, weight="bold", color=SKY),
                RN("   ·   All 30 run on Bloodstream v3", size=23, weight="medium", color=MUTED),
            ],
            padX=28, padY=15, fill="#090B12EE", border="#FFFFFF2C",
        ))

        bw = 560
        bx = W - 56 - bw
        by = BOTTOM_Y - 14
        sl.add(txt(bx, by - 42, bw, 32, s=f"PACK {i + 1:02d} / {total}", font=FONT_MONO,
                   size=24, weight="bold", color=TEXT, align="right", valign="center"))
        sl.add(rect(bx, by, bw, 12, radius=6, fill="#FFFFFF2E"))
        sl.add(rect(bx, by, bw * (i + 1) / total, 12, radius=6,
                    gradient=grad([(0, CRIMSON_DEEP), (1, ROSE)], "h")))
        slides.append(sl)
    return slides


def build_beat3() -> list[Slide]:
    slides = [
        full_badge_slide(
            "s03_split_vanilla_comp.png",
            SHOW_SHOTS / "split_vanilla_vs_comp.png",
            [
                RN("LIVE SPLIT", size=34, weight="black", color=HOT, tracking=1.0),
                RN("   ·   ", size=32, color="#FFFFFF55"),
                RN("VANILLA", size=34, weight="bold", color=SLATE),
                RN("  |  ", size=34, weight="black", color=CRIMSON),
                RN("COMPLEMENTARY", size=34, weight="black", color=TEXT),
            ],
            left_tag=("VANILLA MINECRAFT", SLATE),
            right_tag=("COMPLEMENTARY REIMAGINED", EMER),
        ),
        *build_wave_frames(),
        drawer_slide(
            "s03_drawer_packs.png",
            SHOW_SHOTS / "drawer_packs.png",
            [
                RN("PRESS B", font=FONT_MONO, size=31, weight="black", color=HOT),
                RN("  ·  UNPAUSED DRAWER  ·  ", size=30, weight="heavy", color=TEXT),
                RN("30 SHADERS", size=31, weight="black", color=EMER),
            ],
            "IN-GAME UI  ·  PRESS B",
            "30 Packs,\nZero Pause",
            "Browse and hot-swap every compiled shader pack without leaving the world.",
            "0.002 ms",
            "Mean instant swap — no reload screen",
        ),
        drawer_slide(
            "s03_drawer_knobs.png",
            SHOW_SHOTS / "drawer_knobs.png",
            [
                RN("PRESS B", font=FONT_MONO, size=31, weight="black", color=HOT),
                RN("  ·  ", size=30, color="#FFFFFF55"),
                RN("35+ LIVE", size=31, weight="black", color=SKY),
                RN("  ·  ZERO-RELOAD SLIDERS", size=30, weight="heavy", color=TEXT),
            ],
            "REAL-TIME TUNING",
            "Live\nSliders",
            "Exposure, fog, clouds, water, foliage wave, and tonemap update every frame.",
            "35+",
            "Instant sliders — zero shader recompile",
        ),
        drawer_slide(
            "s03_drawer_fx.png",
            SHOW_SHOTS / "drawer_fx.png",
            [
                RN("PRESS B", font=FONT_MONO, size=31, weight="black", color=HOT),
                RN("  ·  ", size=30, color="#FFFFFF55"),
                RN("6 TRANSITIONS", size=31, weight="black", color=HOT),
                RN("  ·  ", size=30, color="#FFFFFF55"),
                RN("6 RIM COLORS", size=31, weight="black", color=AMBER),
            ],
            "SWAP CHOREOGRAPHY",
            "6 FX &\nRim Glow",
            "Pulse Wave, Artery Wipe, Iris Portal, Dissolve, Crossfade, and split-screen.",
            "6 × 6",
            "Transitions & custom rim colors + bloom",
        ),
        full_badge_slide(
            "s03_trans_artery.png",
            SHOW_SHOTS / "trans_artery_50.png",
            [
                RN("ARTERY WIPE", size=35, weight="black", color=HOT, tracking=1.0),
                RN("   ·   LIVE TRANSITION   ·   ", size=31, color="#FFFFFF88", weight="bold"),
                RN("50%", font=FONT_MONO, size=34, weight="black", color=TEXT),
            ],
            border="#FF375F75",
        ),
        full_badge_slide(
            "s03_trans_iris.png",
            SHOW_SHOTS / "trans_iris_50.png",
            [
                RN("IRIS APERTURE", size=35, weight="black", color=SKY, tracking=1.0),
                RN("   ·   LIVE TRANSITION   ·   ", size=31, color="#FFFFFF88", weight="bold"),
                RN("50%", font=FONT_MONO, size=34, weight="black", color=TEXT),
            ],
            dot_color=SKY, border="#38BDF875",
        ),
        full_badge_slide(
            "s03_trans_dissolve.png",
            SHOW_SHOTS / "trans_dissolve_50.png",
            [
                RN("DISSOLVE", size=35, weight="black", color=VIOLET, tracking=1.0),
                RN("   ·   LIVE TRANSITION   ·   ", size=31, color="#FFFFFF88", weight="bold"),
                RN("50%", font=FONT_MONO, size=34, weight="black", color=TEXT),
            ],
            dot_color=VIOLET, border="#A78BFA75",
        ),
        full_badge_slide(
            "s03_split_solas_insanity.png",
            SHOW_SHOTS / "split_solas_vs_insanity.png",
            [
                RN("LIVE SPLIT", size=34, weight="black", color=HOT, tracking=1.0),
                RN("   ·   ", size=32, color="#FFFFFF55"),
                RN("SOLAS", size=34, weight="black", color=AMBER),
                RN("  |  ", size=34, weight="black", color=CRIMSON),
                RN("INSANITY", size=34, weight="black", color=TEXT),
            ],
            left_tag=("SOLAS SHADER  ·  FAIL IN IRIS", AMBER),
            right_tag=("INSANITY SHADER  ·  1.9× FASTER", EMER),
        ),
        *build_tour_frames(),
    ]
    return slides


# ---------------------------------------------------------------- Beat 4: Pause-to-Read Scorecard
def build_beat4() -> Slide:
    sl = make_slide("s04_scorecard.png", BG_BASE)
    sl.add(radial(-320, -440, 2000, 1100, [(0, "#FF2D5524"), (1, "#FF2D5500")]))
    sl.add(radial(1920, -440, 2000, 1000, [(0, "#10B9811F"), (1, "#10B98100")]))

    # Header bar
    sl.add(txt(
        64, 24, 2300, 30,
        s="PAUSE HERE  ·  FULL METRICS  ·  ALL 30 MODRINTH SHADERS",
        size=23, weight="heavy", color=HOT, tracking=2.8, valign="center",
    ))
    sl.add(txt(
        64, 52, 1950, 62,
        runs=[
            RN("Bloodstream v3", size=52, weight="black", tracking=-1.4, color=TEXT),
            RN("  —  Iris 1.8.12 vs All 30 Top Shaders", size=50, weight="black", tracking=-1.2, color=SOFT),
        ],
        valign="center",
    ))

    # Top-right pause pill + status chips
    sl.add(flow(
        1960, 44, 1416, 62,
        [
            pill("cl", 0, 0, runs=[RN("Iris OK ", size=22, weight="bold", color=SOFT),
                                   RN("15", font=FONT_MONO, size=23, weight="black", color=EMER)],
                 padX=18, padY=12, fill="#34D3991A", border="#34D3994D", shadow=None,
                 icon="dot", iconColor=EMER, iconSize=15, iconGap=9),
            pill("cl", 0, 0, runs=[RN("FAIL ", size=22, weight="bold", color=SOFT),
                                   RN("10", font=FONT_MONO, size=23, weight="black", color=AMBER)],
                 padX=18, padY=12, fill="#FBBF241A", border="#FBBF244D", shadow=None,
                 icon="dot", iconColor=AMBER, iconSize=15, iconGap=9),
            pill("cl", 0, 0, runs=[RN("CRASH ", size=22, weight="bold", color=SOFT),
                                   RN("5", font=FONT_MONO, size=23, weight="black", color=RED)],
                 padX=18, padY=12, fill="#FF375F1A", border="#FF375F4D", shadow=None,
                 icon="dot", iconColor=RED, iconSize=15, iconGap=9),
            pill("cl", 0, 0, runs=[RN("⏸  PAUSE HERE", size=23, weight="black", color=TEXT, tracking=1.4)],
                 padX=24, padY=12,
                 bgGradient=grad([(0, "#BE123C"), (1, "#FF375F")], "h"),
                 border="#FFFFFF44", shadow=None),
        ],
        gap=10, align="right",
    ))

    # Top 5 KPI cards
    zip_bytes = (DIST / "bloodstream-shaders-30.zip").stat().st_size if (DIST / "bloodstream-shaders-30.zip").exists() else 60133
    jar_bytes = (DIST / "bloodstream-neoforge-1.0.0.jar").stat().st_size if (DIST / "bloodstream-neoforge-1.0.0.jar").exists() else 2118954
    zip_kib = zip_bytes / 1024.0
    jar_mib = jar_bytes / (1024.0 * 1024.0)
    raw_zip_mb = sum(r["zip_mb"] for r in COMBINED)
    sust_avg = sum(r["bs_pulse_avg_fps"] for r in COMBINED) / len(COMBINED)
    ok_rows = [r for r in COMBINED if r["iris_status"] == "OK"]
    iris_load_avg = sum(r["iris_load_ms"] for r in ok_rows) / len(ok_rows)
    swap_avg = sum(r["bs_swap_ms"] for r in COMBINED) / len(COMBINED)
    bsl_cool = BY_RANK[3]["bs_cool_fps"]

    kpis = [
        ("30/30 OK", f"vs {len(ok_rows)}/30 in Iris", EMER, "#34D3991A", "#34D39955"),
        (f"{bsl_cool:.1f} FPS cool", f"{sust_avg:.1f} FPS sust. avg (30 packs)", EMER, "#34D39914", "#34D39944"),
        (f"{swap_avg:.3f} ms swap", f"vs {iris_load_avg:,.0f} ms Iris load", HOT, "#FF375F1A", "#FF375F55"),
        (f"{zip_kib:.1f} KiB zip", f"vs {raw_zip_mb:.1f} MB raw zips", SKY, "#38BDF81A", "#38BDF855"),
        (f"{jar_mib:.2f} MiB JAR", "Blood 0.0.13 · Zero Iris", VIOLET, "#A78BFA1A", "#A78BFA55"),
    ]
    kpi_y, kpi_h, kpi_gap = 124, 102, 18
    kpi_w = (W - 128 - kpi_gap * 4) / 5.0
    for idx, (val, sub, acc, bg_c, bd_c) in enumerate(kpis):
        kx = 64 + idx * (kpi_w + kpi_gap)
        sl.add(rect(kx, kpi_y, kpi_w, kpi_h, radius=22, fill=bg_c, stroke=bd_c, sw=1.6))
        sl.add(rect(kx + 20, kpi_y + 22, 6, kpi_h - 44, radius=3, fill=acc))
        sl.add(txt(kx + 42, kpi_y + 14, kpi_w - 60, 46, s=val, font=FONT_MONO,
                   size=36, weight="black", color=TEXT, valign="center"))
        sl.add(txt(kx + 42, kpi_y + 62, kpi_w - 60, 28, s=sub,
                   size=21, weight="semibold", color=SOFT, valign="center"))

    # 2-column x 15-row ranked table
    col_w, col_gap = 1642, 28
    xs = [64, 64 + col_w + col_gap]
    hdr_y = 246
    row_y0 = 286
    row_step = 65
    row_h = 59  # 286 + 15*65 = 1261 (keeps footer well above H - 115 = 1325)

    headers = [
        ("RANK", 22, 62, "left"),
        ("PACK", 88, 444, "left"),
        ("IRIS 1.8.12", 548, 240, "left"),
        ("BS v3 AVG / MED", 802, 258, "left"),
        ("SPEEDUP", 1178, 104, "right"),
        ("SSIM", 1292, 98, "right"),
        ("SIZE · ZIP → .BLOOD", 1620, 318, "right"),
    ]
    for x0 in xs:
        for lab, dx, ww, al in headers:
            tx = x0 + dx if al == "left" else x0 + dx - ww
            sl.add(txt(tx, hdr_y, ww, 30, s=lab, font=FONT_MONO, size=18, weight="bold",
                       tracking=0.7, color="#FFFFFF70", align=al, valign="center"))
        sl.add(line(x0 + 8, hdr_y + 34, x0 + col_w - 8, hdr_y + 34, "#FFFFFF22", 1.5))

    rank_colors = {1: "#FFD166", 2: "#CBD5E1", 3: "#E8A87C"}
    status_style = {
        "OK": (EMER, "#34D3991F", "#34D3994D"),
        "FAIL": (AMBER, "#FBBF241F", "#FBBF244D"),
        "CRASH": ("#FF6B6B", "#FF375F1F", "#FF375F4D"),
    }

    for i, rec in enumerate(COMBINED):
        col = 0 if i < 15 else 1
        row = i % 15
        x0 = xs[col]
        y = row_y0 + row * row_step
        st = rec["iris_status"]
        fg, bg_, bd = status_style[st]

        sl.add(rect(x0, y, col_w, row_h, radius=14,
                    fill="#FFFFFF0A" if row % 2 == 0 else "#FFFFFF04",
                    stroke="#FFFFFF10", sw=1.1))
        sl.add(rect(x0 + 8, y + 14, 5, row_h - 28, radius=2.5, fill=fg, alpha=0.88))

        rk = int(rec["rank"])
        sl.add(txt(x0 + 24, y, 60, row_h, s=f"#{rk:02d}", font=FONT_MONO, size=24, weight="bold",
                   color=rank_colors.get(rk, "#FFFFFF7A"), valign="center"))
        sl.add(txt(x0 + 88, y, 444, row_h, s=rec["title"], size=23, weight="semibold",
                   color="#FFFFFFF2", valign="center", truncate=True))

        ix = x0 + 548
        if st == "OK":
            cw = 56
            sl.add(rect(ix, y + 16, cw, 27, radius=9, fill=bg_, stroke=bd, sw=1.1))
            sl.add(txt(ix, y + 16, cw, 27, s="OK", font=FONT_MONO, size=18, weight="bold",
                       color=fg, align="center", valign="center"))
            sl.add(txt(ix + cw + 12, y, 174, row_h,
                       runs=[RN(f"{rec['iris_fps']:.1f}", font=FONT_MONO, size=24, weight="bold", color=TEXT),
                             RN(" FPS", font=FONT_MONO, size=18, weight="medium", color="#FFFFFF7A")],
                       valign="center"))
        else:
            lab = "FAIL" if st == "FAIL" else "CRASH"
            cw = 70 if st == "FAIL" else 84
            sl.add(rect(ix, y + 16, cw, 27, radius=9, fill=bg_, stroke=bd, sw=1.1))
            sl.add(txt(ix, y + 16, cw, 27, s=lab, font=FONT_MONO, size=18, weight="bold",
                       color=fg, align="center", valign="center"))
            sl.add(txt(ix + cw + 10, y, 152, row_h, s=IRIS_REASON[rk], font=FONT_MONO, size=19,
                       weight="medium", color="#FFFFFF94", valign="center"))

        bx = x0 + 802
        sl.add(txt(bx, y, 258, row_h,
                   runs=[RN(f"{rec['bs_pulse_avg_fps']:.1f}", font=FONT_MONO, size=24, weight="bold", color=TEXT),
                         RN(" / ", font=FONT_MONO, size=20, weight="medium", color="#FFFFFF59"),
                         RN(f"{rec['bs_pulse_med_fps']:.1f}", font=FONT_MONO, size=22, weight="medium", color="#FFFFFFA6")],
                   valign="center"))

        if st == "OK" and rec.get("speedup_vs_iris"):
            sp = rec["speedup_vs_iris"]
            sp_col = EMER if sp >= 1.0 else AMBER
            sl.add(txt(x0 + 1178 - 104, y, 104, row_h, s=f"{sp:.1f}×", font=FONT_MONO,
                       size=24, weight="bold", color=sp_col, align="right", valign="center"))
        else:
            sl.add(txt(x0 + 1178 - 104, y, 104, row_h, s="—", font=FONT_MONO,
                       size=22, weight="medium", color="#FFFFFF45", align="right", valign="center"))

        if rec.get("ssim") is not None:
            sl.add(txt(x0 + 1292 - 98, y, 98, row_h, s=f"{rec['ssim']:.4f}", font=FONT_MONO,
                       size=22, weight="semibold", color="#FFFFFFDC", align="right", valign="center"))
        else:
            sl.add(txt(x0 + 1292 - 98, y, 98, row_h, s="—", font=FONT_MONO,
                       size=22, weight="medium", color="#FFFFFF45", align="right", valign="center"))

        sl.add(txt(x0 + 1620 - 318, y, 318, row_h,
                   runs=[RN(fmt_zip(rec["zip_mb"]), font=FONT_MONO, size=21, weight="medium", color="#FFFFFFA0"),
                         RN(" → ", font=FONT_MONO, size=20, weight="medium", color="#FFFFFF59"),
                         RN(fmt_kb(rec["blood_kb"]), font=FONT_MONO, size=22, weight="bold", color="#7DD3FC")],
                   align="right", valign="center"))

    # Honest footer (ends at y = 1310, 130 px above bottom edge)
    fy = row_y0 + 15 * row_step + 14
    sl.add(txt(
        64, fy, W - 128, 34,
        runs=[
            RN("Apple M4 Air 2560×1664 Retina", size=23, weight="bold", color=SOFT),
            RN("   ·   ", size=22, color="#FFFFFF55"),
            RN("Flash mode: 99–137 FPS", font=FONT_MONO, size=22, weight="bold", color=EMER),
            RN("   ·   ", size=22, color="#FFFFFF55"),
            RN("32 chunks: 62.4 pulse / 100.8 flash vs Iris 22.2", font=FONT_MONO, size=22, weight="bold", color=SKY),
            RN("   ·   ", size=22, color="#FFFFFF55"),
            RN("Table: 12-chunk sustained 30-pack sweep (Speedup = BS avg ÷ Iris FPS)", size=21, weight="medium", color=MUTED),
        ],
        align="center", valign="center",
    ))
    return sl


def build_all_slides() -> list[Slide]:
    return [build_beat1(), *build_beat2(), *build_beat3(), build_beat4()]


# ---------------------------------------------------------------- timeline & concat
def build_timeline(audio_duration: float):
    target = round((audio_duration + TAIL_PAD_S) * FPS) / FPS
    total_frames = int(round(target * FPS))
    nominal_sum = sum(d for _, d in PLAN)
    scale = target / nominal_sum

    timeline = []  # (png_name, nframes, kind, meta)
    cum = 0.0
    prev_f = 0
    for key, nom in PLAN:
        cum += nom * scale
        f = int(round(cum * FPS))
        n = max(1, f - prev_f)
        prev_f = f
        if key == "@wave":
            n_wave = 30
            for j in range(n_wave):
                a = int(round(j * n / n_wave))
                b = int(round((j + 1) * n / n_wave))
                if b > a:
                    timeline.append((f"s03_wave_{j:02d}.png", b - a, "wave", {"frame": j}))
        elif key == "@tour":
            n_tour = len(TOUR_ITEMS)
            for j in range(n_tour):
                a = int(round(j * n / n_tour))
                b = int(round((j + 1) * n / n_tour))
                if b > a:
                    timeline.append((f"s03_tour_{j + 1:02d}.png", b - a, "tour", {"index": j + 1}))
        else:
            timeline.append((key, n, "slide", {}))

    # Ensure exact total frame count
    diff = total_frames - sum(t[1] for t in timeline)
    if diff != 0:
        png, nf, kind, meta = timeline[-1]
        timeline[-1] = (png, max(1, nf + diff), kind, meta)
    assert sum(t[1] for t in timeline) == total_frames
    return timeline, target, scale, total_frames


def write_concat(timeline):
    lines = ["ffconcat version 1.0"]
    for png, n, _, _ in timeline:
        lines.append(f"file '{s_(SLIDES_DIR / png)}'")
        lines.append(f"option framerate {FPS}")
        lines.append(f"duration {n / FPS:.6f}")
    lines.append(f"file '{s_(SLIDES_DIR / timeline[-1][0])}'")
    lines.append(f"option framerate {FPS}")
    CONCAT_PATH.write_text("\n".join(lines) + "\n")


# ---------------------------------------------------------------- shell helpers
def run(cmd):
    print("$", " ".join(str(c) for c in cmd), flush=True)
    subprocess.run(cmd, check=True)


def capture(cmd) -> str:
    return subprocess.run(cmd, check=True, text=True, capture_output=True).stdout.strip()


def probe_json(path: Path) -> dict:
    return json.loads(capture([
        "ffprobe", "-v", "error", "-print_format", "json",
        "-show_format", "-show_streams", str(path),
    ]))


def probe_duration(path: Path) -> float:
    return float(capture([
        "ffprobe", "-v", "error", "-show_entries", "format=duration",
        "-of", "default=nw=1:nk=1", str(path),
    ]))


def ensure_audio(atempo: float, force: bool = False) -> float:
    HANDOVER.mkdir(parents=True, exist_ok=True)
    if not (1.15 <= atempo <= 1.32):
        raise ValueError(f"atempo={atempo} must stay in [1.15, 1.32]")
    if VOICE_NORM.exists() and not force and not VOICE_MP3.exists():
        return probe_duration(VOICE_NORM)
    af = (
        "silenceremove=start_periods=1:start_duration=0.04:start_threshold=-38dB"
        ":stop_periods=-1:stop_duration=0.22:stop_threshold=-34dB:stop_silence=0.04,"
        f"atempo={atempo:.2f},"
        "loudnorm=I=-15:TP=-1.5:LRA=10"
    )
    run([
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
        "-i", str(VOICE_MP3), "-af", af,
        "-ar", "48000", "-c:a", "aac", "-b:a", "192k", str(VOICE_NORM),
    ])
    d = probe_duration(VOICE_NORM)
    print(f"[audio] {VOICE_NORM.name}: {d:.4f}s (atempo={atempo:.2f})")
    return d


def ensure_renderer():
    if (not RENDERER.exists()) or RENDERER_SRC.stat().st_mtime > RENDERER.stat().st_mtime:
        run([
            "clang", "-O2", "-fobjc-arc",
            "-framework", "Foundation", "-framework", "AppKit",
            "-framework", "CoreGraphics", "-framework", "ImageIO",
            "-framework", "UniformTypeIdentifiers",
            str(RENDERER_SRC), "-o", str(RENDERER),
        ])


def encode_both(total: float, crf: int, preset: str):
    fade_out_st = max(0.0, total - FADE_OUT_S - 0.02)
    fc = (
        f"[0:v]fps={FPS},scale={W}:{H}:flags=lanczos,split=2[va][vb];"
        f"[va]fade=t=in:st=0:d={FADE_IN_S},fade=t=out:st={fade_out_st:.4f}:d={FADE_OUT_S},format=yuv420p[v3440];"
        f"[vb]scale=1920:1080:force_original_aspect_ratio=decrease:flags=lanczos,"
        f"pad=1920:1080:(ow-iw)/2:(oh-ih)/2:color={BG_BASE},"
        f"fade=t=in:st=0:d={FADE_IN_S},fade=t=out:st={fade_out_st:.4f}:d={FADE_OUT_S},format=yuv420p[v1080]"
    )
    cmd = [
        "ffmpeg", "-y", "-hide_banner", "-loglevel", "warning", "-stats",
        "-f", "concat", "-safe", "0", "-i", str(CONCAT_PATH),
        "-i", str(VOICE_NORM),
        "-filter_complex", fc,
        # 3440x1440 master
        "-map", "[v3440]", "-map", "1:a:0",
        "-c:v", "libx264", "-preset", preset, "-crf", str(crf),
        "-pix_fmt", "yuv420p", "-profile:v", "high", "-level", "5.1",
        "-r", str(FPS), "-g", "60",
        "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv",
        "-movflags", "+faststart", "-c:a", "copy", "-t", f"{total:.4f}", str(OUT_3440),
        # 1920x1080 letterboxed ultrawide
        "-map", "[v1080]", "-map", "1:a:0",
        "-c:v", "libx264", "-preset", preset, "-crf", str(crf),
        "-pix_fmt", "yuv420p", "-profile:v", "high", "-level", "4.1",
        "-r", str(FPS), "-g", "60",
        "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-color_range", "tv",
        "-movflags", "+faststart", "-c:a", "copy", "-t", f"{total:.4f}", str(OUT_1080),
    ]
    run(cmd)


def summarize_probe(path: Path) -> dict:
    info = probe_json(path)
    vs = next(s for s in info["streams"] if s["codec_type"] == "video")
    aus = next(s for s in info["streams"] if s["codec_type"] == "audio")
    return {
        "path": s_(path),
        "size_bytes": path.stat().st_size,
        "size_mb": round(path.stat().st_size / 1e6, 2),
        "duration_s": round(float(info["format"]["duration"]), 4),
        "width": int(vs["width"]),
        "height": int(vs["height"]),
        "fps": vs["r_frame_rate"],
        "nb_frames": int(vs.get("nb_frames", 0)),
        "video_codec": vs["codec_name"],
        "video_profile": vs.get("profile"),
        "pix_fmt": vs["pix_fmt"],
        "audio_codec": aus["codec_name"],
        "audio_bitrate": int(aus.get("bit_rate", 0)),
        "audio_channels": int(aus.get("channels", 0)),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--atempo", type=float, default=1.29)
    ap.add_argument("--crf", type=int, default=18)
    ap.add_argument("--preset", default="fast")
    ap.add_argument("--clean-slides", action="store_true")
    ap.add_argument("--no-encode", action="store_true")
    args = ap.parse_args()

    t0 = time.time()
    SLIDES_DIR.mkdir(parents=True, exist_ok=True)
    KEYFRAMES_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Audio
    audio_d = ensure_audio(args.atempo, force=True)
    timeline, total, scale, total_frames = build_timeline(audio_d)
    print(f"[plan] audio={audio_d:.4f}s target={total:.4f}s ({total_frames} frames @ {FPS}fps) scale={scale:.5f}")

    # 2. Slides
    slides = build_all_slides()
    spec = [s.spec() for s in slides]
    SPEC_PATH.write_text(json.dumps(spec))
    missing = sorted({
        op["path"] for s in spec for op in s["ops"]
        if op.get("op") == "image" and not Path(op["path"]).exists()
    })
    if missing:
        print("[ERROR] missing input images:", missing, file=sys.stderr)
        sys.exit(1)

    ensure_renderer()
    run([str(RENDERER), str(SPEC_PATH)])

    write_concat(timeline)
    PLAN_PATH.write_text(json.dumps({
        "audio_duration_s": audio_d,
        "video_target_s": total,
        "total_frames": total_frames,
        "fps": FPS,
        "scale": scale,
        "atempo": args.atempo,
        "beats": [{"key": k, "nominal_s": d, "scaled_s": round(d * scale, 4)} for k, d in PLAN],
        "timeline_entries": len(timeline),
    }, indent=2))

    if args.no_encode:
        return

    # 3. Encode both
    encode_both(total, args.crf, args.preset)

    # 4. Compute exact midpoints for the 4 keyframes from timeline
    def midpoint_of(png_name: str) -> float:
        acc = 0
        for p, nf, _, _ in timeline:
            if p == png_name:
                return round((acc + nf * 0.5) / FPS, 3)
            acc += nf
        return 0.5

    kf_specs = [
        ("skf_01_iris.png", midpoint_of("s01_iris_bsl.png")),
        ("skf_02_bsl_split.png", midpoint_of("s02b_bsl_split.png")),
        ("skf_03_wave.png", midpoint_of("s03_wave_15.png")),
        ("skf_04_pause_table.png", midpoint_of("s04_scorecard.png")),
    ]
    keyframes = []
    for kname, kt in kf_specs:
        kout = KEYFRAMES_DIR / kname
        run([
            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
            "-ss", f"{kt:.3f}", "-i", str(OUT_3440), "-frames:v", "1", str(kout),
        ])
        keyframes.append({"name": kname, "t": kt, "path": s_(kout)})

    report = {
        "voice_norm": s_(VOICE_NORM),
        "audio_duration_s": round(audio_d, 4),
        "atempo": args.atempo,
        "target_duration_s": round(total, 4),
        "out_3440": summarize_probe(OUT_3440),
        "out_1080": summarize_probe(OUT_1080),
        "keyframes": keyframes,
        "elapsed_s": round(time.time() - t0, 2),
    }
    REPORT_PATH.write_text(json.dumps(report, indent=2))
    print(json.dumps(report, indent=2))

    if args.clean_slides and SLIDES_DIR.exists():
        shutil.rmtree(SLIDES_DIR)
        print(f"[clean] removed {SLIDES_DIR}")


if __name__ == "__main__":
    main()