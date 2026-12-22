#!/usr/bin/env python3
"""Build Cut 5: final cool-idle 1920x1080 60fps Bloodstream v4 showcase.

- Identical 4-mod baseline (Sodium 0.6.13 + ImmediatelyFast 1.6.10 + FerriteCore 7.0.3 + ModernFix 5.26.1)
- Native 1920x1080 60fps capture throughout (no framestep=2, zero double-hairline ghosting)
- Live in-game B drawer genuinely reads 100-125 FPS (Comp. 114-128, BSL 101-113, OFF 94-116)
- Single untouched 1.00x ElevenLabs Charlie VO (flat +9.5 dB linear gain + gentle limiter,
  zero atempo, zero silenceremove, zero dynamic loudnorm pumping, sliced only inside -52 dB silence)
- anomaly-design oc-2 dark charcoal overlays, symmetric split tags, snug quiet chips, crisp scorecard
"""
from __future__ import annotations

import json, shutil, subprocess, sys
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")
C4 = WS / "bench" / "demo-cut4"
C5 = WS / "bench" / "demo-cut5"
OV = C5 / "overlays"
VO = C5 / "vo"
SFX = WS / "bench" / "demo-v4" / "sfx"
OUT = WS / "bench" / "handover" / "bloodstream-short-1080p.mp4"
RENDERER = WS / "tools" / "render_slides"
COMBINED = json.loads((WS / "bench" / "combined-30.json").read_text())
BY_RANK = {int(r["rank"]): r for r in COMBINED}

W, H = 1920, 1080

BG_DEEP    = "#0c0c0c"
BG_BASE    = "#161616"
LAYER_01   = "#242424"
LAYER_02   = "#2e2e2e"
LAYER_03   = "#3a3a3a"
BORDER     = "#ffffff1f"
BORDER_W   = "#ffffff14"
TXT        = "#fafafa"
TXT_MUTED  = "#aeaeae"
TXT_FAINT  = "#808080"
SUCCESS    = "#6bd586"
SUCCESS_BG = "#14361d"
WARN       = "#f2cf76"
DANGER     = "#f17471"

def run(cmd):
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        print("CMD FAILED:", " ".join(str(c) for c in cmd), file=sys.stderr)
        print(r.stdout[-3000:], file=sys.stderr)
        sys.exit(1)
    return r.stdout

def T(x, y, w, h, s, size=14, weight="regular", font="sans", color=TXT, align="left", valign="middle", tracking=None, shadow=None):
    d = {"op": "text", "x": x, "y": y, "w": w, "h": h, "s": s, "size": size,
         "weight": weight, "font": font, "color": color, "align": align, "valign": valign}
    if tracking is not None: d["tracking"] = tracking
    if shadow is not None: d["shadow"] = shadow
    return d

def R(x, y, w, h, fill=None, radius=0, stroke=None, sw=1.0, shadow=None):
    d = {"op": "rect", "x": x, "y": y, "w": w, "h": h, "radius": radius}
    if fill: d["fill"] = fill
    if stroke:
        d["stroke"] = stroke
        d["strokeWidth"] = sw
    if shadow: d["shadow"] = shadow
    return d

def hud_tag(x, y, w, dot_color, label, value="", value_color=TXT, sub=None, align_right=False):
    h = 38
    if align_right:
        x = W - x - w
    ops = [
        R(x, y, w, h, fill="#161616E6", radius=6, stroke="#ffffff2B", sw=1.0,
          shadow={"blur": 14, "dx": 0, "dy": 4, "color": "#00000066"}),
        R(x + 13, y + h / 2 - 3.5, 7, 7, fill=dot_color, radius=3.5),
        T(x + 28, y, w - (124 if value else 42), h, label, size=15, weight="medium", color=TXT, tracking=-0.2),
    ]
    if value:
        ops.append(T(x + w - 134, y, 121, h, value, size=15, weight="semibold", font="mono",
                     color=value_color, align="right", tracking=-0.3))
    if sub:
        ops.append(T(x + 2, y + h + 6, w - 4, 18, sub, size=13, weight="medium", color="#fafafaD9",
                     align="right" if align_right else "left",
                     shadow={"blur": 6, "dx": 0, "dy": 1.5, "color": "#000000D9"}))
    return ops

def loc_tag(label):
    w = max(160, int(len(label) * 6.85 + 30))
    x, y, h = 28, H - 148, 32
    return [
        R(x, y, w, h, fill="#161616D4", radius=5, stroke="#ffffff26", sw=1.0),
        T(x + 14, y, w - 28, h, label, size=13, weight="medium", color="#fafafaE8", tracking=-0.1),
    ]

SHORT_NAMES = {
    1: "Comp. Reimagined", 2: "Comp. Unbound", 3: "BSL Shaders", 4: "Photon",
    5: "Solas", 6: "Bliss", 7: "MakeUp Ultra Fast", 8: "Rethinking Voxels",
    9: "Mellow", 10: "Super Duper Vanilla", 11: "Insanity", 12: "AstraLex",
    13: "Miniature", 14: "Pastel", 15: "Nostalgia", 16: "Hysteria",
    17: "Potato", 18: "Kappa", 19: "Spooklementary", 20: "VanillAA",
    21: "I Like Vanilla", 22: "Vanilla Plus", 23: "Visual Vibrance", 24: "Noble",
    25: "BSL Classic", 26: "Shrimple", 27: "Bloop", 28: "FastPBR",
    29: "E-LITE", 30: "Clarity",
}
IRIS_FAIL_TAG = {
    4: "GL 4.1", 5: "GL 4.4", 8: "Error", 12: "Crash", 14: "Crash",
    15: "GL 430", 18: "GL 430", 22: "Crash", 23: "Error", 24: "Error",
    26: "Error", 27: "Crash", 28: "Error", 29: "Crash", 30: "Error",
}
# Exact cool, idle, 4-mod 1920x1080 rd=12 static averages (bench/demo-cut5/cool-rd12/)
V4_PACKS = {
    1: (57.2, 158.4, "2.8×"),
    2: (42.0, 156.7, "3.7×"),
    3: (42.7, 127.8, "3.0×"),
    7: (84.9, 196.4, "2.3×"),
}

def render_overlays():
    OV.mkdir(parents=True, exist_ok=True)
    slides = [
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_iris_sav.png"),
         "ops": hud_tag(28, 24, 392, WARN, "Iris 1.8.12 · Comp. Reimagined", "57 fps", WARN,
                        "1080p · 16 chunks · 4-mod · 3.3 s load")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_bs_sav.png"),
         "ops": hud_tag(28, 24, 412, SUCCESS, "Bloodstream · Comp. Reimagined", "178 fps", SUCCESS,
                        "3.1× · 16 chunks · 90 fps 1% low · 0.001 ms")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_split_sav.png"),
         "ops": (
             hud_tag(28, 24, 252, WARN, "Iris 1.8.12", "57 fps", WARN, "16 chunks · 4-mod · 3.3 s load") +
             hud_tag(28, 24, 276, SUCCESS, "Bloodstream", "178 fps", SUCCESS,
                     "3.1× · 16 chunks · 0.001 ms swap", align_right=True)
         )},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_sav.png"),
         "ops": loc_tag("Real-time in-game · 16 chunks · 5 shaders")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_moon.png"),
         "ops": loc_tag("Real-time in-game · Moonlit ruins · Live bloom")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_snow.png"),
         "ops": loc_tag("Real-time in-game · Snowy grove · 16 chunks")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_coral.png"),
         "ops": loc_tag("Underwater reef · 20 chunks")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_nether.png"),
         "ops": loc_tag("The Nether · 20 chunks")},
    ]

    # Native 1920x1080 anomaly-design scorecard
    sc = [
        R(0, 0, W, H, fill=BG_DEEP),
        T(72, 42, 760, 36, "Bloodstream vs. Iris 1.8.12", size=28, weight="semibold", color=TXT, tracking=-0.6, valign="top"),
        T(72, 80, 1400, 22, "Apple M4 MacBook Air · 1920×1080 · MC 1.21.1 · Sodium + ImmediatelyFast + FerriteCore + ModernFix",
          size=15, weight="regular", color=TXT_MUTED, tracking=-0.1, valign="top"),
        R(W - 164, 46, 92, 30, fill=LAYER_01, radius=4, stroke=BORDER, sw=1.0),
        T(W - 164, 46, 92, 30, "Pause", size=13, weight="medium", color=TXT_MUTED, align="center"),
    ]

    sc.append(T(72, 130, 620, 22, "Dedicated v4 shaders · 12 chunks static (cool idle)", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 822, 130, 750, 22, "1.45%–1.67% morning MAE (1440p) · 0.001–0.002 ms swap", size=13,
                font="mono", color=TXT_FAINT, align="right"))

    px, py, pw, ph = 72, 160, W - 144, 330
    sc.append(R(px, py, pw, ph, fill=BG_BASE, radius=8, stroke=BORDER, sw=1.0))

    hy = py + 12
    cols = [
        (px + 28,   340, "Shader", "left"),
        (px + 390,  190, "Pixel error (MAE)", "right"),
        (px + 610,  150, "Iris", "right"),
        (px + 790,  220, "Bloodstream", "right"),
        (px + 1045, 290, "Relative frame rate", "left"),
        (px + 1365, 110, "Speedup", "right"),
        (px + 1505, 243, "Swap vs. Iris load", "right"),
    ]
    for cx, cw, cl, al in cols:
        sc.append(T(cx, hy, cw, 22, cl, size=13, weight="medium", color=TXT_FAINT, align=al))
    sc.append(R(px, py + 44, pw, 1, fill=BORDER_W))

    hero_rows = [
        ("Vanilla (4-mod)",   "Baseline",         "—",        "390.1 · 438 med", 0.0,  390.1, "—",    "—",                   False),
        ("Comp. Reimagined",  "1.45%  (3.7/255)", "57.2 fps", "158.4 · 177 med", 57.2, 158.4, "2.8×", "0.002 ms · 3,114 ms", True),
        ("Comp. Unbound",     "1.48%  (3.8/255)", "42.0 fps", "156.7 · 169 med", 42.0, 156.7, "3.7×", "0.001 ms · 3,787 ms", True),
        ("BSL Shaders",       "1.52%  (3.9/255)", "42.7 fps", "127.8 · 130 med", 42.7, 127.8, "3.0×", "0.001 ms · 2,166 ms", True),
        ("MakeUp Ultra Fast", "1.67%  (4.3/255)", "84.9 fps", "196.4 · 219 med", 84.9, 196.4, "2.3×", "0.001 ms · 1,779 ms", True),
    ]
    row_h = 57
    max_fps = 390.1
    for i, (name, mae, ir_s, bs_s, ir_v, bs_v, spd, sw_s, is_v4) in enumerate(hero_rows):
        ry = py + 45 + i * row_h
        if i > 0:
            sc.append(R(px, ry, pw, 1, fill=BORDER_W))
        sc.append(T(cols[0][0], ry, cols[0][1], row_h, name, size=17, weight="medium",
                    color=TXT if is_v4 else TXT_MUTED, tracking=-0.2))
        sc.append(T(cols[1][0], ry, cols[1][1], row_h, mae, size=15, font="mono",
                    color=TXT_MUTED if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[2][0], ry, cols[2][1], row_h, ir_s, size=15, font="mono",
                    color=WARN if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[3][0], ry, cols[3][1], row_h, bs_s, size=15, weight="semibold" if is_v4 else "regular", font="mono",
                    color=TXT if is_v4 else TXT_MUTED, align="right"))
        bx, bw = cols[4][0], cols[4][1]
        by_top, by_bot = ry + row_h / 2 - 6, ry + row_h / 2 + 2
        sc.append(R(bx, by_top, bw, 4, fill=LAYER_03, radius=2))
        sc.append(R(bx, by_top, max(2, bw * (bs_v / max_fps)), 4, fill=SUCCESS if is_v4 else "#5c5c5c", radius=2))
        if ir_v > 0:
            sc.append(R(bx, by_bot, bw, 4, fill=LAYER_03, radius=2))
            sc.append(R(bx, by_bot, max(2, bw * (ir_v / max_fps)), 4, fill=WARN, radius=2))
        else:
            sc.append(R(bx, by_bot, bw, 4, fill=LAYER_02, radius=2))
        sc.append(T(cols[5][0], ry, cols[5][1], row_h, spd, size=17, weight="semibold", font="mono",
                    color=SUCCESS if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[6][0], ry, cols[6][1], row_h, sw_s, size=14, font="mono",
                    color=TXT_MUTED if is_v4 else TXT_FAINT, align="right"))

    sc.append(T(72, 514, 620, 22, "All 30 Modrinth shaders · 30/30 run (Iris 15/30)", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 972, 514, 900, 22, "58.7 KiB zipped vs. 77.8 MB · v4 = 1080p 4-mod · v3 = 2560×1664 sustained",
                size=13, font="mono", color=TXT_FAINT, align="right"))

    gy, gh = 544, 366
    sc.append(R(px, gy, pw, gh, fill=BG_BASE, radius=8, stroke=BORDER, sw=1.0))

    col_w = pw / 3.0
    for ci in range(3):
        cx0 = px + ci * col_w
        if ci > 0:
            sc.append(R(cx0, gy, 1, gh, fill=BORDER_W))
        sc.append(T(cx0 + 50,  gy + 8, 120, 18, "Pack", size=11, weight="medium", color=TXT_FAINT))
        sc.append(T(cx0 + 302, gy + 8, 76,  18, "Iris", size=11, weight="medium", color=TXT_FAINT, align="right"))
        sc.append(T(cx0 + 388, gy + 8, 78,  18, "BS",   size=11, weight="medium", color=TXT_FAINT, align="right"))
        sc.append(T(cx0 + 476, gy + 8, col_w - 496, 18, "Gain", size=11, weight="medium", color=TXT_FAINT, align="right"))
        sc.append(R(cx0 + 16, gy + 30, col_w - 32, 1, fill=BORDER_W))
        for ri in range(10):
            rk = ci * 10 + ri + 1
            r = BY_RANK[rk]
            ry = gy + 36 + ri * 32
            is_v4 = rk in V4_PACKS
            if is_v4:
                sc.append(R(cx0 + 10, ry + 1, col_w - 20, 29, fill=LAYER_01, radius=4))
            sc.append(T(cx0 + 20, ry, 28, 31, f"{rk:02d}", size=13, font="mono",
                        color=TXT_MUTED if is_v4 else TXT_FAINT))
            sc.append(T(cx0 + 50, ry, 210, 31, SHORT_NAMES[rk], size=14, weight="medium" if is_v4 else "regular",
                        color=TXT if is_v4 else TXT_MUTED, tracking=-0.1))
            sc.append(R(cx0 + 266, ry + 7.5, 24, 16, fill=SUCCESS_BG if is_v4 else LAYER_02, radius=2))
            sc.append(T(cx0 + 266, ry + 7.5, 24, 16, "v4" if is_v4 else "v3", size=10, weight="medium",
                        font="mono", color=SUCCESS if is_v4 else TXT_FAINT, align="center"))
            if is_v4:
                ir_t, bs_t, sp_t = f"{V4_PACKS[rk][0]:.1f}", f"{V4_PACKS[rk][1]:.1f}", V4_PACKS[rk][2]
                ir_c, sp_c = WARN, SUCCESS
            elif rk in IRIS_FAIL_TAG:
                ir_t = IRIS_FAIL_TAG[rk]
                ir_c = DANGER if ir_t == "Crash" else WARN
                bs_t = f"{r['bs_pulse_avg_fps']:.1f}"
                sp_t, sp_c = "Runs", TXT_MUTED
            else:
                ir_t, ir_c = f"{r['iris_fps']:.1f}", TXT_FAINT
                bs_t = f"{r['bs_pulse_avg_fps']:.1f}"
                sp_t = f"{r['bs_pulse_avg_fps'] / max(r['iris_fps'], 0.1):.1f}×"
                sp_c = TXT_FAINT
            sc.append(T(cx0 + 302, ry, 76, 31, ir_t, size=13, font="mono", color=ir_c, align="right"))
            sc.append(T(cx0 + 388, ry, 78, 31, bs_t, size=13, font="mono",
                        weight="medium" if is_v4 else "regular", color=TXT if is_v4 else TXT_MUTED, align="right"))
            sc.append(T(cx0 + 476, ry, col_w - 496, 31, sp_t, size=13, font="mono",
                        weight="medium" if is_v4 else "regular", color=sp_c, align="right"))

    sc.append(T(72, 926, pw, 22,
                "16 chunks sunset pan: 177.9 vs. 56.7 fps (3.1× · 90 vs. 29 1% low · 108–199 live)   ·   24 chunks: 105.5 vs. 42.8 fps (2.5×)   ·   Fanless M4 Air",
                size=13, color=TXT_FAINT, align="center"))

    slides.append({"w": W, "h": H, "transparent": False, "out": str(OV / "scorecard.png"), "ops": sc})
    sp = C5 / "overlays_spec.json"
    sp.write_text(json.dumps(slides, indent=2))
    run([str(RENDERER), str(sp)])
    print("Overlays + scorecard OK")

def prep_vo():
    VO.mkdir(parents=True, exist_ok=True)
    raw_mp3 = C5 / "vo_cut5_raw.mp3"
    norm_wav = VO / "cut5_linear.wav"
    # Input Integrated: -27.4 LUFS, True Peak: -8.1 dBTP -> flat +9.5 dB + gentle limiter (zero pumping, zero atempo, zero silenceremove!)
    run(["ffmpeg", "-y", "-v", "error", "-i", str(raw_mp3),
         "-af", "volume=9.5dB,alimiter=limit=0.89:attack=5:release=60",
         "-ar", "48000", "-ac", "1", str(norm_wav)])

    def sl(name: str, ss: float, ee: float):
        dur = ee - ss
        p = VO / f"{name}.wav"
        run(["ffmpeg", "-y", "-v", "error", "-i", str(norm_wav),
             "-af", f"atrim=start={ss:.3f}:end={ee:.3f},asetpts=PTS-STARTPTS,afade=t=in:st=0:d=0.025,afade=t=out:st={max(0,dur-0.025):.3f}:d=0.025",
             str(p)])
        return p, dur

    # Exact midpoints of deep -52 dB silences on vo_cut5_raw.mp3 (31.20s):
    #   0.00 -> 17.60 : "Iris at 16 chunks... 57 FPS. Now Bloodstream... written in Blood, no Iris. Same pixels... 178 FPS, over 3x faster. Zero reloads. These swaps are real-time in-game... not a video edit."
    #  20.92 -> 24.25 : "Even packs that crash Iris... with live sliders."
    #  24.25 -> 29.35 : "Snow, underwater reefs, and the Nether. Thirty packs, zero crashes."
    #  29.35 -> 31.20 : "Pause here for the full numbers." (ends at 30.984, 0.216s clean tail)
    return {
        "123": sl("ot_123", 0.00, 17.60),
        "4":   sl("ot_4",   20.92, 24.25),
        "5":   sl("ot_5",   24.25, 29.35),
        "6":   sl("ot_6",   29.35, 31.20),
    }

def build():
    render_overlays()
    vos = prep_vo()
    p123, d123 = vos["123"]
    p4,   d4   = vos["4"]
    p5,   d5   = vos["5"]
    p6,   d6   = vos["6"]

    # Timeline (all clips native 60fps 1920x1080!)
    d_s1  = 3.85   # Iris sunset cool (57 fps unrecorded, 60.3 recorded realtime CFR)
    d_s2a = 1.45   # BS sunset solo (178 fps unrecorded)
    d_s2b = 3.15   # BS vs Iris live hairline split
    d_s3  = 6.25   # Savanna drawer (t=0.10..6.35; 125 -> 108 -> 100 -> 105 FPS live!)
    d_s4  = 6.60   # Moon ruins drawer + FX bloom drag (t=0.15..6.75; 94 -> 100 -> 91 -> 108 FPS!)
    d_s5  = 3.80   # Snow grove drawer (t=0.15..3.95; 75 FPS!)
    d_s6  = 2.35   # Coral reef underwater (t=0.20..2.55)
    d_s7  = 2.80   # Nether bridge (t=0.10..2.90)
    d_s8  = 4.00   # Pause scorecard

    t_s2a = d_s1
    t_s2b = t_s2a + d_s2a
    t_s3  = t_s2b + d_s2b
    t_s4  = t_s3  + d_s3
    t_s5  = t_s4  + d_s4
    t_s6  = t_s5  + d_s5
    t_s7  = t_s6  + d_s6
    t_s8  = t_s7  + d_s7
    total = t_s8  + d_s8

    off3 = t_s3 - 0.10
    off4 = t_s4 - 0.15
    off5 = t_s5 - 0.15

    # Audio cues
    # ot_123: 0.04..17.64 (completely unbroken!)
    # ot_4:   17.85..21.18 (lands right on Solas/AstraLex + FX bloom slider drag at 20.5..21.2!)
    # ot_5:   24.55..29.65 ("Snow" @ 24.65 end of snow, "underwater reefs" @ 25.5..26.5 coral, "the Nether" @ 27.0..27.4, "30 packs, 0 crashes" @ 27.7..29.6 Nether!)
    # ot_6:   30.55..32.40 (scorecard 30.25..34.25 -> 1.85s clean silent pause tail!)
    print(f"Total={total:.2f}s | s1=0..{t_s2a:.2f} s2a={t_s2a:.2f}..{t_s2b:.2f} s2b={t_s2b:.2f}..{t_s3:.2f} s3={t_s3:.2f}..{t_s4:.2f} s4={t_s4:.2f}..{t_s5:.2f} s5={t_s5:.2f}..{t_s6:.2f} s6={t_s6:.2f}..{t_s7:.2f} s7={t_s7:.2f}..{t_s8:.2f} s8={t_s8:.2f}..{total:.2f}")
    print(f"VO cues: ot_123=0.04..{0.04+d123:.2f} | ot_4=17.85..{17.85+d4:.2f} | ot_5=24.55..{24.55+d5:.2f} | ot_6={t_s8+0.30:.2f}..{t_s8+0.30+d6:.2f}")

    audio_items = [
        (p123, 0.04, 1.00),
        (p4,   17.85, 1.00),
        (p5,   24.55, 1.00),
        (p6,   t_s8 + 0.30, 1.00),
        (SFX / "subdrop.wav", t_s2a, 0.24),
        (SFX / "click.wav",  off3 + 0.80, 0.42), (SFX / "whoosh.wav", off3 + 0.81, 0.16),
        (SFX / "click.wav",  off3 + 2.30, 0.42), (SFX / "whoosh.wav", off3 + 2.31, 0.16),
        (SFX / "click.wav",  off3 + 3.80, 0.42), (SFX / "whoosh.wav", off3 + 3.81, 0.16),
        (SFX / "click.wav",  off3 + 5.30, 0.42), (SFX / "whoosh.wav", off3 + 5.31, 0.16),
        (SFX / "click.wav",  off4 + 0.80, 0.40), (SFX / "whoosh.wav", off4 + 0.81, 0.15),
        (SFX / "click.wav",  off4 + 2.15, 0.40), (SFX / "whoosh.wav", off4 + 2.16, 0.15),
        (SFX / "click.wav",  off4 + 3.48, 0.40), (SFX / "whoosh.wav", off4 + 3.49, 0.15),
        (SFX / "click.wav",  off4 + 4.75, 0.40), (SFX / "whoosh.wav", off4 + 4.76, 0.15),
        (SFX / "click.wav",  off4 + 5.65, 0.36),
        (SFX / "click.wav",  off4 + 5.96, 0.26),
        (SFX / "click.wav",  off5 + 1.05, 0.40), (SFX / "whoosh.wav", off5 + 1.06, 0.15),
        (SFX / "click.wav",  off5 + 2.60, 0.40), (SFX / "whoosh.wav", off5 + 2.61, 0.15),
        (SFX / "whoosh.wav", t_s6 + 0.85, 0.15),
        (SFX / "whoosh.wav", t_s7 + 0.85, 0.15),
        (SFX / "whoosh.wav", t_s7 + 1.85, 0.15),
    ]
    acmd = ["ffmpeg", "-y", "-v", "error"]
    for p, _, _ in audio_items:
        acmd += ["-i", str(p)]
    afs, tags = [], []
    for i, (_, ts, vol) in enumerate(audio_items):
        ms = max(0, int(round(ts * 1000)))
        afs.append(f"[{i}:a]volume={vol:.2f},adelay={ms}|{ms}[a{i}]")
        tags.append(f"[a{i}]")
    afs.append(f"{''.join(tags)}amix=inputs={len(audio_items)}:duration=longest:normalize=0,apad=whole_dur={total:.3f},alimiter=limit=0.95[aout]")
    mix_wav = C5 / "cut5_mix.wav"
    run(acmd + ["-filter_complex", ";".join(afs), "-map", "[aout]", "-t", f"{total:.3f}", "-ar", "48000", "-ac", "2", str(mix_wav)])

    SB = "setpts=PTS-STARTPTS,fps=60"  # native 60fps 1:1 (no framestep=2!)
    seg = C5 / "segs5"
    if seg.exists(): shutil.rmtree(seg)
    seg.mkdir(parents=True)

    # Start immediately on full-brightness frame 0 (no black fade-in) so social/chat previews show a crisp
    # full-bleed shader shot; fade the Iris tag in smoothly from t=0.08..0.24s once playback begins.
    run(["ffmpeg", "-y", "-v", "error", "-ss", "0", "-t", f"{d_s1:.3f}", "-i", str(C5 / "c1_iris_sav.mp4"),
         "-loop", "1", "-r", "60", "-t", f"{d_s1:.3f}", "-i", str(OV / "ov_iris_sav.png"),
         "-filter_complex", f"[0:v]{SB}[v];[1:v]format=rgba,fade=t=in:st=0.08:d=0.16:alpha=1[ov];[v][ov]overlay=0:0:shortest=1[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s1.mp4")])

    run(["ffmpeg", "-y", "-v", "error", "-ss", "0", "-t", f"{d_s2a:.3f}", "-i", str(C5 / "c1_bs_sav.mp4"),
         "-i", str(OV / "ov_bs_sav.png"),
         "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s2a.mp4")])

    expr_T = "1920*(if(lt(T,0.42),0.44*(1-pow(1-T/0.42,3)),0.44+0.10*sin((T-0.42)*1.9)))"
    expr_t = expr_T.replace("T", "t")
    run(["ffmpeg", "-y", "-v", "error",
         "-ss", f"{d_s2a:.3f}", "-t", f"{d_s2b:.3f}", "-i", str(C5 / "c1_bs_sav.mp4"),
         "-ss", f"{d_s2a:.3f}", "-t", f"{d_s2b:.3f}", "-i", str(C5 / "c1_iris_sav.mp4"),
         "-i", str(OV / "ov_split_sav.png"),
         "-f", "lavfi", "-i", f"color=c=black:s={W}x2:r=60:d={d_s2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=white:s=2x{H}:r=60:d={d_s2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=black:s=5x{H}:r=60:d={d_s2b:.3f}",
         "-filter_complex",
         f"[0:v]{SB},format=rgba[bs];[1:v]{SB},format=rgba[ir];"
         f"[3:v]format=gray,geq=lum='if(lt(X,{expr_T}),255,0)',scale={W}:{H}:flags=neighbor[m];"
         f"[ir][m]alphamerge[irl];[bs][irl]overlay=0:0[c1];"
         f"[5:v]format=rgba,colorchannelmixer=aa=0.38[sh];[c1][sh]overlay=x='trunc({expr_t})-2':y=0[c2];"
         f"[c2][4:v]overlay=x='trunc({expr_t})-1':y=0[c3];[c3][2:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s2b.mp4")])

    def enc(name, inp_path: Path, ss: float, dur: float, ov: str):
        run(["ffmpeg", "-y", "-v", "error", "-ss", f"{ss:.3f}", "-t", f"{dur:.3f}", "-i", str(inp_path),
             "-i", str(OV / ov),
             "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
             "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / f"{name}.mp4")])

    enc("s3", C5 / "c2_bs_sav_drawer_rt.mp4",  0.15, d_s3, "ov_loc_sav.png")
    enc("s4", C5 / "c3_bs_moon_drawer_rt.mp4", 0.15, d_s4, "ov_loc_moon.png")
    enc("s5", C5 / "c4_bs_snow_drawer_rt.mp4", 0.15, d_s5, "ov_loc_snow.png")
    enc("s6", C4 / "c5_bs_coral.mp4",       0.20, d_s6, "ov_loc_coral.png")
    enc("s7", C4 / "c6_bs_nether.mp4",      0.10, d_s7, "ov_loc_nether.png")

    run(["ffmpeg", "-y", "-v", "error", "-loop", "1", "-r", "60", "-t", f"{d_s8:.3f}", "-i", str(OV / "scorecard.png"),
         "-vf", f"fade=t=in:st=0:d=0.14,fade=t=out:st={d_s8-0.28:.3f}:d=0.28",
         "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s8.mp4")])

    order = ["s1","s2a","s2b","s3","s4","s5","s6","s7","s8"]
    cl = seg / "concat.txt"
    cl.write_text("\n".join(f"file '{seg / f'{sn}.mp4'}'" for sn in order) + "\n")
    run(["ffmpeg", "-y", "-v", "error", "-f", "concat", "-safe", "0", "-i", str(cl), "-i", str(mix_wav),
         "-map", "0:v:0", "-map", "1:a:0",
         "-c:v", "h264_videotoolbox", "-profile:v", "high", "-b:v", "10000k", "-maxrate", "12500k", "-g", "60", "-bf", "0",
         "-allow_sw", "1", "-pix_fmt", "yuv420p",
         "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-movflags", "+faststart", "-shortest", str(OUT)])

    pr = run(["ffprobe", "-v", "error",
              "-show_entries", "format=duration,size,bit_rate:stream=codec_type,codec_name,width,height,r_frame_rate,has_b_frames,nb_frames",
              "-of", "compact=p=0:nk=1", str(OUT)])
    print("FINAL:", OUT, f"({OUT.stat().st_size/1048576:.2f} MiB)")
    print(pr.strip())
    shutil.rmtree(seg, ignore_errors=True)

if __name__ == "__main__":
    build()