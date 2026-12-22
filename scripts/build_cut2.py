#!/usr/bin/env python3
"""Build Cut 2: live 1920x1080 60fps Bloodstream v4 atmospheric showcase (anomaly-design graphics).

- 120 fps -> 60 fps true 180-deg cinema shutter blur (tblend=average,framestep=2) on all Bloodstream clips
- Real-time 25 fps CFR preserved on Iris hook + split so stutter contrast is 100% genuine
- 8.5 Mbps fast-decode H.264 (bf=0, g=60) for silky playback in embedded Chromium preview & web
- anomaly-design oc-2 dark charcoal overlays, symmetric split tags, quiet location tags, crisp scorecard
"""
from __future__ import annotations

import json, shutil, subprocess, sys
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")
C2 = WS / "bench" / "demo-cut2"
VO = C2 / "vo"
SFX = WS / "bench" / "demo-v4" / "sfx"
OV = C2 / "overlays"
OUT = WS / "bench" / "handover" / "bloodstream-short-1080p.mp4"
AUDIT = C2 / "final-audit"
RENDERER = WS / "tools" / "render_slides"
COMBINED = json.loads((WS / "bench" / "combined-30.json").read_text())
BY_RANK = {int(r["rank"]): r for r in COMBINED}

W, H = 1920, 1080

# Anomaly oc-2 dark charcoal tokens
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

def probe_dur(p: Path) -> float:
    return float(run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(p)]).strip())

def prep_vo():
    specs = {
        "v2_1": "silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB:stop_periods=-1:stop_duration=0.25:stop_threshold=-38dB:stop_silence=0.10,areverse,silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB,areverse,atempo=1.12,loudnorm=I=-15:TP=-1.5:LRA=10",
        "v2_2": "silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB:stop_periods=-1:stop_duration=0.25:stop_threshold=-38dB:stop_silence=0.12,areverse,silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB,areverse,atempo=1.22,loudnorm=I=-15:TP=-1.5:LRA=10",
        "v2_3": "silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB:stop_periods=-1:stop_duration=0.25:stop_threshold=-38dB:stop_silence=0.10,areverse,silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB,areverse,atempo=1.08,loudnorm=I=-15:TP=-1.5:LRA=10",
        "v2_4": "silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB:stop_periods=-1:stop_duration=0.25:stop_threshold=-38dB:stop_silence=0.12,areverse,silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB,areverse,atempo=1.10,loudnorm=I=-15:TP=-1.5:LRA=10",
        "v2_5": "silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB:stop_periods=-1:stop_duration=0.25:stop_threshold=-38dB:stop_silence=0.12,areverse,silenceremove=start_periods=1:start_duration=0.02:start_threshold=-42dB,areverse,atempo=1.12,loudnorm=I=-15:TP=-1.5:LRA=10",
    }
    durs = {}
    for k, af in specs.items():
        inp = VO / f"{k}_raw.mp3"
        outp = VO / f"{k}_fit.wav"
        run(["ffmpeg", "-y", "-v", "error", "-i", str(inp), "-af", af, "-ar", "48000", "-ac", "1", str(outp)])
        durs[k] = probe_dur(outp)
    durs["v2_6"] = probe_dur(VO / "v2_6_fit.wav")
    return durs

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
        R(x, y, w, h, fill="#161616E2", radius=6, stroke="#ffffff29", sw=1.0,
          shadow={"blur": 14, "dx": 0, "dy": 4, "color": "#00000066"}),
        R(x + 13, y + h / 2 - 3.5, 7, 7, fill=dot_color, radius=3.5),
        T(x + 28, y, w - (120 if value else 42), h, label, size=15, weight="medium", color=TXT, tracking=-0.2),
    ]
    if value:
        ops.append(T(x + w - 140, y, 127, h, value, size=15, weight="semibold", font="mono",
                     color=value_color, align="right", tracking=-0.3))
    if sub:
        ops.append(T(x + 2, y + h + 6, w - 4, 18, sub, size=13, weight="medium", color="#fafafaCC",
                     align="right" if align_right else "left",
                     shadow={"blur": 6, "dx": 0, "dy": 1.5, "color": "#000000CC"}))
    return ops

def loc_tag(label):
    # Quiet anomaly-design bottom-left location chip (130 px clear of bottom edge!)
    w = max(145, int(len(label) * 6.8 + 28))
    x, y, h = 28, H - 148, 32
    return [
        R(x, y, w, h, fill="#161616CC", radius=5, stroke="#ffffff22", sw=1.0),
        T(x + 14, y, w - 28, h, label, size=13, weight="medium", color="#fafafaDE", tracking=-0.1),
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
V4_PACKS = {
    1: (17.9, 103.1, "5.8×"),
    2: (18.8, 101.0, "5.4×"),
    3: (23.6, 85.5,  "3.6×"),
    7: (48.8, 133.4, "2.7×"),
}

def render_overlays():
    OV.mkdir(parents=True, exist_ok=True)
    slides = [
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_iris_sav.png"),
         "ops": hud_tag(28, 24, 385, WARN, "Iris 1.8.12 · Comp. Reimagined", "25 fps", WARN,
                        "2560×1440 · 24 chunks · 7.5 s load")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_bs_sav.png"),
         "ops": hud_tag(28, 24, 410, SUCCESS, "Bloodstream · Comp. Reimagined", "49 fps", SUCCESS,
                        "2.0× · 24 chunks · 103 fps at 12 chunks")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_split_sav.png"),
         "ops": (
             hud_tag(28, 24, 245, WARN, "Iris 1.8.12", "25 fps", WARN, "24 chunks · 7.5 s load") +
             hud_tag(28, 24, 275, SUCCESS, "Bloodstream", "49 fps", SUCCESS,
                     "2.0× · 0.7% sky error · 0.002 ms", align_right=True)
         )},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_sav.png"),    "ops": loc_tag("Sunset · 24 chunks · 5 looks")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_moon.png"),   "ops": loc_tag("Moonlit ruins · 20 chunks · Live bloom")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_snow.png"),   "ops": loc_tag("Snowy grove · 24 chunks · Aurora")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_coral.png"),  "ops": loc_tag("Underwater reef · 20 chunks")},
        {"w": W, "h": H, "transparent": True, "out": str(OV / "ov_loc_nether.png"), "ops": loc_tag("The Nether · 20 chunks")},
    ]

    # Anomaly-design native 1920x1080 scorecard (with quiet Iris/BS/Gain column headers + 24-chunk footnote)
    sc = [
        R(0, 0, W, H, fill=BG_DEEP),
        T(72, 42, 720, 36, "Bloodstream vs. Iris 1.8.12", size=28, weight="semibold", color=TXT, tracking=-0.6, valign="top"),
        T(72, 80, 1180, 22, "Apple M4 MacBook Air · 2560×1440 Retina · Minecraft 1.21.1 + Sodium · Zero Iris",
          size=15, weight="regular", color=TXT_MUTED, tracking=-0.1, valign="top"),
        R(W - 164, 46, 92, 30, fill=LAYER_01, radius=4, stroke=BORDER, sw=1.0),
        T(W - 164, 46, 92, 30, "Pause", size=13, weight="medium", color=TXT_MUTED, align="center"),
    ]

    sc.append(T(72, 130, 620, 22, "Dedicated v4 shaders · 12 chunks static", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 772, 130, 700, 22, "1.45%–1.67% morning error · 0.001–0.002 ms swap", size=13,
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
        ("Vanilla + Sodium",  "Baseline",         "115–196 fps", "317–333 fps",    196, 333, "—",    "—",                   False),
        ("Comp. Reimagined",  "1.45%  (3.7/255)", "17.9 fps",    "103.1 · 50 pan", 17.9, 103.1, "5.8×", "0.002 ms · 7,415 ms", True),
        ("Comp. Unbound",     "1.48%  (3.8/255)", "18.8 fps",    "101.0 fps",      18.8, 101.0, "5.4×", "0.001 ms · 7,245 ms", True),
        ("BSL Shaders",       "1.52%  (3.9/255)", "23.6 fps",    "85.5 · 41 pan",  23.6, 85.5,  "3.6×", "0.001 ms · 3,984 ms", True),
        ("MakeUp Ultra Fast", "1.67%  (4.3/255)", "48.8 fps",    "133.4 fps",      48.8, 133.4, "2.7×", "0.001 ms · 2,675 ms", True),
    ]
    row_h = 57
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
        sc.append(R(bx, by_top, max(2, bw * (bs_v / 333.0)), 4, fill=SUCCESS if is_v4 else "#5c5c5c", radius=2))
        sc.append(R(bx, by_bot, bw, 4, fill=LAYER_03, radius=2))
        sc.append(R(bx, by_bot, max(2, bw * (ir_v / 333.0)), 4, fill=WARN if is_v4 else "#4b4b4b", radius=2))
        sc.append(T(cols[5][0], ry, cols[5][1], row_h, spd, size=17, weight="semibold", font="mono",
                    color=SUCCESS if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[6][0], ry, cols[6][1], row_h, sw_s, size=14, font="mono",
                    color=TXT_MUTED if is_v4 else TXT_FAINT, align="right"))

    sc.append(T(72, 514, 620, 22, "All 30 Modrinth shaders · 30/30 run (Iris 15/30)", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 972, 514, 900, 22, "58.7 KiB zipped vs. 77.8 MB · 2.02 MiB NeoForge JAR · v3 = 2560×1664 sustained",
                size=13, font="mono", color=TXT_FAINT, align="right"))

    gy, gh = 544, 366
    sc.append(R(px, gy, pw, gh, fill=BG_BASE, radius=8, stroke=BORDER, sw=1.0))

    col_w = pw / 3.0
    for ci in range(3):
        cx0 = px + ci * col_w
        if ci > 0:
            sc.append(R(cx0, gy, 1, gh, fill=BORDER_W))
        # Quiet column micro-headers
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
                "24 chunks sunset pan: 49.0 vs. 25.1 fps (2.0× · 0.74% sky error)   ·   32 chunks: 62.4 pulse / 100.8 flash vs. 22.2 fps   ·   Fanless M4 Air",
                size=13, color=TXT_FAINT, align="center"))

    slides.append({"w": W, "h": H, "transparent": False, "out": str(OV / "scorecard.png"), "ops": sc})
    sp = C2 / "overlays_spec.json"
    sp.write_text(json.dumps(slides, indent=2))
    run([str(RENDERER), str(sp)])
    print("Overlays + scorecard OK")

def build_video(vo_durs):
    print("VO durations:", {k: round(v, 3) for k, v in vo_durs.items()})
    # Shutter-blur filter for 120fps -> 60fps Bloodstream clips (true 180-deg cinema shutter!)
    SB = "setpts=PTS-STARTPTS,framestep=2,setpts=PTS-STARTPTS,fps=60"  # crisp 60fps, zero double-hairline ghosting

    d_s1  = round(min(3.30, max(2.15, vo_durs["v2_1"] + 0.14)), 3)  # Iris sunset 25 fps hook
    d_s2a = 1.45                                                    # BS sunset solo (velvet 60 fps)
    d_s2b = 2.95                                                    # BS vs Iris live hairline split
    d_s3  = 6.20                                                    # Savanna drawer (t=0.10..6.30)
    d_s4  = 6.55                                                    # Moon ruins drawer + FX bloom (t=0.15..6.70)
    d_s5  = 3.45                                                    # Snow grove drawer (t=0.15..3.60)
    d_s6  = 2.35                                                    # Coral reef underwater (t=0.20..2.55)
    d_s7  = 2.60                                                    # Nether bridge (t=0.15..2.75)
    d_s8  = 3.40                                                    # Pause scorecard

    # Ensure s2a+s2b covers v2_2 cleanly
    # Keep d_s2a + d_s2b <= 4.55 (clip is 4.60s)
    if d_s2a + d_s2b < vo_durs["v2_2"] + 0.14:
        d_s2b = round(min(3.15, vo_durs["v2_2"] + 0.14 - d_s2a), 3)

    t0 = 0.0
    t_s2a = d_s1
    t_s2b = t_s2a + d_s2a
    t_s3  = t_s2b + d_s2b
    t_s4  = t_s3 + d_s3
    t_s5  = t_s4 + d_s4
    t_s6  = t_s5 + d_s5
    t_s7  = t_s6 + d_s6
    t_s8  = t_s7 + d_s7
    total = t_s8 + d_s8
    print(f"Total={total:.2f}s | s1={d_s1} s2a={d_s2a} s2b={d_s2b} s3={d_s3} s4={d_s4} s5={d_s5} s6={d_s6} s7={d_s7} s8={d_s8}")

    # Audio mix (VO at exact beat starts + quiet tactile clicks & soft whooshes at exact click times!)
    off3 = t_s3 - 0.10
    off4 = t_s4 - 0.15
    off5 = t_s5 - 0.15
    audio_items = [
        (VO / "v2_1_fit.wav", t0 + 0.05, 1.00),
        (VO / "v2_2_fit.wav", t_s2a + 0.02, 1.00),
        (VO / "v2_3_fit.wav", t_s3 + 0.08, 1.00),
        (VO / "v2_4_fit.wav", t_s4 + 0.10, 1.00),
        (VO / "v2_5_fit.wav", t_s5 + 0.12, 1.00),
        (VO / "v2_6_fit.wav", t_s8 + 0.12, 1.00),
        (SFX / "subdrop.wav", t_s2a, 0.30),
        # Savanna drawer clicks (0.80, 2.30, 3.80, 5.30)
        (SFX / "click.wav",  off3 + 0.80, 0.48), (SFX / "whoosh.wav", off3 + 0.81, 0.22),
        (SFX / "click.wav",  off3 + 2.30, 0.48), (SFX / "whoosh.wav", off3 + 2.31, 0.22),
        (SFX / "click.wav",  off3 + 3.80, 0.48), (SFX / "whoosh.wav", off3 + 3.81, 0.22),
        (SFX / "click.wav",  off3 + 5.30, 0.48), (SFX / "whoosh.wav", off3 + 5.31, 0.22),
        # Moon ruins drawer clicks (0.80, 2.15, 3.48, 4.75, tab 5.65, slider 5.96)
        (SFX / "click.wav",  off4 + 0.80, 0.45), (SFX / "whoosh.wav", off4 + 0.81, 0.20),
        (SFX / "click.wav",  off4 + 2.15, 0.45), (SFX / "whoosh.wav", off4 + 2.16, 0.20),
        (SFX / "click.wav",  off4 + 3.48, 0.45), (SFX / "whoosh.wav", off4 + 3.49, 0.20),
        (SFX / "click.wav",  off4 + 4.75, 0.45), (SFX / "whoosh.wav", off4 + 4.76, 0.20),
        (SFX / "click.wav",  off4 + 5.65, 0.42),
        (SFX / "click.wav",  off4 + 5.96, 0.30),
        # Snow grove drawer clicks (1.05, 2.60)
        (SFX / "click.wav",  off5 + 1.05, 0.45), (SFX / "whoosh.wav", off5 + 1.06, 0.20),
        (SFX / "click.wav",  off5 + 2.60, 0.45), (SFX / "whoosh.wav", off5 + 2.61, 0.20),
        # Underwater & Nether subtle whooshes
        (SFX / "whoosh.wav", t_s6 + 0.85, 0.20),
        (SFX / "whoosh.wav", t_s7 + 0.85, 0.20),
        (SFX / "whoosh.wav", t_s7 + 1.85, 0.20),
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
    mix_wav = C2 / "cut2_mix.wav"
    run(acmd + ["-filter_complex", ";".join(afs), "-map", "[aout]", "-t", f"{total:.3f}", "-ar", "48000", "-ac", "2", str(mix_wav)])

    seg = C2 / "segs"
    if seg.exists(): shutil.rmtree(seg)
    seg.mkdir(parents=True)

    # S1: Iris sunset real-time 25 fps (brief punchy hook!)
    run(["ffmpeg", "-y", "-v", "error", "-ss", "0", "-t", f"{d_s1:.3f}", "-i", str(C2 / "c1_iris_sav.mp4"),
         "-i", str(OV / "ov_iris_sav.png"),
         "-filter_complex", "[0:v]setpts=PTS-STARTPTS,fps=60,fade=t=in:st=0:d=0.14[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s1.mp4")])

    s2_start = round(max(0.0, 4.58 - (d_s2a + d_s2b)), 3)
    s2b_start = round(s2_start + d_s2a, 3)

    # S2a: Bloodstream sunset solo (120 -> 60 fps shutter-blurred!)
    run(["ffmpeg", "-y", "-v", "error", "-ss", f"{s2_start:.3f}", "-t", f"{d_s2a:.3f}", "-i", str(C2 / "c1_bs_sav.mp4"),
         "-i", str(OV / "ov_bs_sav.png"),
         "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s2a.mp4")])

    # S2b: Bloodstream vs Iris live hairline split (keep Bloodstream on the BIGGER right 65%->50% so smoothness shines!)
    expr_T = "1920*(if(lt(T,0.42),0.44*(1-pow(1-T/0.42,3)),0.44+0.10*sin((T-0.42)*1.9)))"
    expr_t = expr_T.replace("T", "t")
    run(["ffmpeg", "-y", "-v", "error",
         "-ss", f"{s2b_start:.3f}", "-t", f"{d_s2b:.3f}", "-i", str(C2 / "c1_bs_sav.mp4"),
         "-ss", f"{s2b_start:.3f}", "-t", f"{d_s2b:.3f}", "-i", str(C2 / "c1_iris_sav.mp4"),
         "-i", str(OV / "ov_split_sav.png"),
         "-f", "lavfi", "-i", f"color=c=black:s={W}x2:r=60:d={d_s2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=white:s=2x{H}:r=60:d={d_s2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=black:s=5x{H}:r=60:d={d_s2b:.3f}",
         "-filter_complex",
         f"[0:v]{SB},format=rgba[bs];[1:v]setpts=PTS-STARTPTS,fps=60,format=rgba[ir];"
         f"[3:v]format=gray,geq=lum='if(lt(X,{expr_T}),255,0)',scale={W}:{H}:flags=neighbor[m];"
         f"[ir][m]alphamerge[irl];[bs][irl]overlay=0:0[c1];"
         f"[5:v]format=rgba,colorchannelmixer=aa=0.38[sh];[c1][sh]overlay=x='trunc({expr_t})-2':y=0[c2];"
         f"[c2][4:v]overlay=x='trunc({expr_t})-1':y=0[c3];[c3][2:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s2b.mp4")])

    def enc_sb(name, inp, ss, dur, ov):
        run(["ffmpeg", "-y", "-v", "error", "-ss", f"{ss:.3f}", "-t", f"{dur:.3f}", "-i", str(C2 / inp),
             "-i", str(OV / ov),
             "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
             "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / f"{name}.mp4")])

    enc_sb("s3", "c2_bs_sav_drawer.mp4",  0.10, d_s3, "ov_loc_sav.png")
    enc_sb("s4", "c3_bs_moon_drawer.mp4", 0.15, d_s4, "ov_loc_moon.png")
    enc_sb("s5", "c4_bs_snow_drawer.mp4", 0.15, d_s5, "ov_loc_snow.png")
    enc_sb("s6", "c5_bs_coral.mp4",       0.20, d_s6, "ov_loc_coral.png")
    enc_sb("s7", "c6_bs_nether.mp4",      0.15, d_s7, "ov_loc_nether.png")

    run(["ffmpeg", "-y", "-v", "error", "-loop", "1", "-r", "60", "-t", f"{d_s8:.3f}", "-i", str(OV / "scorecard.png"),
         "-vf", f"fade=t=in:st=0:d=0.14,fade=t=out:st={d_s8-0.28:.3f}:d=0.28",
         "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s8.mp4")])

    order = ["s1","s2a","s2b","s3","s4","s5","s6","s7","s8"]
    for sn in order:
        print(f"  {sn}: {probe_dur(seg / f'{sn}.mp4'):.3f}s")
    cl = seg / "concat.txt"
    cl.write_text("\n".join(f"file '{seg / f'{sn}.mp4'}'" for sn in order) + "\n")

    # Fast-decode 8.5 Mbps H.264 High@4.2 (bf=0, g=60) for butter-smooth playback inside embedded Chromium & web!
    run(["ffmpeg", "-y", "-v", "error", "-f", "concat", "-safe", "0", "-i", str(cl), "-i", str(mix_wav),
         "-map", "0:v:0", "-map", "1:a:0",
         "-c:v", "libx264", "-profile:v", "high", "-level", "4.2", "-preset", "fast",
         "-b:v", "8500k", "-maxrate", "11M", "-bufsize", "22M", "-g", "60", "-bf", "0",
         "-pix_fmt", "yuv420p", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
         "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-movflags", "+faststart", "-shortest", str(OUT)])

    if AUDIT.exists(): shutil.rmtree(AUDIT)
    AUDIT.mkdir(parents=True)
    for name, ts in [
        ("kf01_iris_sav.png", 0.9),
        ("kf02_split_sav.png", t_s2b + 1.1),
        ("kf03_sav_diag.png", off3 + 2.55),
        ("kf04_sav_solas.png", off3 + 4.05),
        ("kf05_sav_van.png", off3 + 5.80),
        ("kf06_moon_bsl.png", off4 + 0.40),
        ("kf07_moon_bloom.png", off4 + 6.38),
        ("kf08_snow.png", off5 + 1.30),
        ("kf09_coral.png", t_s6 + 1.12),
        ("kf10_nether.png", t_s7 + 1.09),
        ("kf11_scorecard.png", t_s8 + 1.60),
    ]:
        run(["ffmpeg", "-y", "-v", "error", "-ss", f"{ts:.3f}", "-i", str(OUT), "-frames:v", "1", str(AUDIT / name)])

    pr = run(["ffprobe", "-v", "error", "-show_entries", "format=duration,size,bit_rate:stream=codec_type,codec_name,width,height,r_frame_rate,has_b_frames,nb_frames", "-of", "compact=p=0:nk=1", str(OUT)])
    print("FINAL:", OUT, f"({OUT.stat().st_size/1048576:.2f} MiB)")
    print(pr.strip())
    shutil.rmtree(seg, ignore_errors=True)

if __name__ == "__main__":
    durs = prep_vo()
    render_overlays()
    build_video(durs)