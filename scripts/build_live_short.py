#!/usr/bin/env python3
"""Build the live native 1920x1080 60fps Bloodstream v4 short demo video (anomaly-design graphics)."""
from __future__ import annotations

import json, shutil, subprocess, sys
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")
DEMO = WS / "bench" / "demo-v4"
VO = DEMO / "vo"
SFX = DEMO / "sfx"
OV = DEMO / "overlays"
OUT = WS / "bench" / "handover" / "bloodstream-short-1080p.mp4"
OUT_AUDIT = DEMO / "final-audit"
RENDERER = WS / "tools" / "render_slides"
COMBINED = json.loads((WS / "bench" / "combined-30.json").read_text())
BY_RANK = {int(r["rank"]): r for r in COMBINED}

W, H, FPS = 1920, 1080, 60

# Anomaly oc-2 dark palette (achromatic first, luminance step-up, sharp 2/4/6/8 radii)
BG_DEEP   = "#0c0c0c"
BG_BASE   = "#161616"
LAYER_01  = "#242424"
LAYER_02  = "#2e2e2e"
LAYER_03  = "#3a3a3a"
BORDER    = "#ffffff1f"
BORDER_W  = "#ffffff14"
TXT       = "#fafafa"
TXT_MUTED = "#aeaeae"
TXT_FAINT = "#808080"
SUCCESS   = "#6bd586"
SUCCESS_BG = "#14361d"
WARN      = "#f2cf76"
DANGER    = "#f17471"
INFO      = "#7698fd"

def run(cmd):
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        print("CMD FAILED:", " ".join(str(c) for c in cmd), file=sys.stderr)
        print(r.stdout[-3000:], file=sys.stderr)
        sys.exit(1)
    return r.stdout

def probe_dur(p: Path) -> float:
    return float(run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(p)]).strip())

def T(x, y, w, h, s, size=14, weight="regular", font="sans", color=TXT, align="left", valign="middle", tracking=None, shadow=None):
    d = {"op": "text", "x": x, "y": y, "w": w, "h": h, "s": s, "size": size,
         "weight": weight, "font": font, "color": color, "align": align, "valign": valign}
    if tracking is not None:
        d["tracking"] = tracking
    if shadow is not None:
        d["shadow"] = shadow
    return d

def R(x, y, w, h, fill=None, radius=0, stroke=None, sw=1.0, shadow=None):
    d = {"op": "rect", "x": x, "y": y, "w": w, "h": h, "radius": radius}
    if fill: d["fill"] = fill
    if stroke:
        d["stroke"] = stroke
        d["strokeWidth"] = sw
    if shadow: d["shadow"] = shadow
    return d

def hud_tag(x, y, w, dot_color, label, value, value_color=TXT, sub=None, align_right=False):
    h = 38
    if align_right:
        x = W - x - w
    ops = [
        # Outer seal + glass body (hex/oc-2: radius 6, hairline border, calm elevation)
        R(x, y, w, h, fill="#161616E0", radius=6, stroke="#ffffff29", sw=1.0,
          shadow={"blur": 14, "dx": 0, "dy": 4, "color": "#00000066"}),
        R(x + 13, y + h / 2 - 3.5, 7, 7, fill=dot_color, radius=3.5),
        T(x + 28, y, w - 130, h, label, size=15, weight="medium", color=TXT, tracking=-0.2),
        T(x + w - 165, y, 152, h, value, size=15, weight="semibold", font="mono", color=value_color, align="right", tracking=-0.3),
    ]
    if sub:
        ops.append(T(x + 2, y + h + 6, w - 4, 18, sub, size=13, weight="medium", color="#fafafaCC",
                     align="right" if align_right else "left",
                     shadow={"blur": 6, "dx": 0, "dy": 1.5, "color": "#000000CC"}))
    return ops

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
        {
            "w": W, "h": H, "transparent": True, "out": str(OV / "ov_b1_iris.png"),
            "ops": hud_tag(28, 24, 380, WARN, "Iris 1.8.12 · Comp. Reimagined", "24 fps", WARN,
                           "2560×1440 · 12 chunks · 5.8 s load"),
        },
        {
            "w": W, "h": H, "transparent": True, "out": str(OV / "ov_b2a_bs.png"),
            "ops": hud_tag(28, 24, 420, SUCCESS, "Bloodstream · Comp. Reimagined", "50 fps", SUCCESS,
                           "103 fps static · Vanilla 317 fps · 0.002 ms swap"),
        },
        {
            "w": W, "h": H, "transparent": True, "out": str(OV / "ov_b2b_split.png"),
            "ops": (
                hud_tag(28, 24, 240, WARN, "Iris 1.8.12", "24 fps", WARN, "18 fps static") +
                hud_tag(28, 24, 300, SUCCESS, "Bloodstream", "103 fps", SUCCESS,
                        "50 fps pan · 5.8× · 1.6% error", align_right=True)
            ),
        },
        {
            "w": W, "h": H, "transparent": True, "out": str(OV / "ov_b3_hint.png"),
            "ops": hud_tag(28, H - 150, 290, TXT, "Press B · Live drawer", "0.002 ms", TXT_MUTED),
        },
        {
            "w": W, "h": H, "transparent": True, "out": str(OV / "ov_b4_bsl_split.png"),
            "ops": (
                hud_tag(28, 24, 240, WARN, "Iris · BSL", "24 fps", WARN, "28 fps static") +
                hud_tag(28, 24, 300, SUCCESS, "Bloodstream · BSL", "84 fps", SUCCESS,
                        "41 fps pan · 3.0× · 1.5% error", align_right=True)
            ),
        },
    ]

    # Anomaly-design native 1920x1080 scorecard (achromatic Swiss precision, zero neon blobs)
    sc = [
        R(0, 0, W, H, fill=BG_DEEP),

        # Header spine (x=72..1848)
        T(72, 44, 720, 36, "Bloodstream vs. Iris 1.8.12", size=28, weight="semibold", color=TXT, tracking=-0.6, valign="top"),
        T(72, 82, 1100, 22, "Apple M4 MacBook Air · 2560×1440 Retina · 12 chunks · Minecraft 1.21.1 + Sodium",
          size=15, weight="regular", color=TXT_MUTED, tracking=-0.1, valign="top"),

        # Quiet sharp StatusTag (radius 4)
        R(W - 164, 48, 92, 30, fill=LAYER_01, radius=4, stroke=BORDER, sw=1.0),
        T(W - 164, 48, 92, 30, "Pause", size=13, weight="medium", color=TXT_MUTED, align="center"),
    ]

    # Section 1 label (quiet sentence case + inline tabular summary, flipped contrast)
    sc.append(T(72, 134, 600, 22, "Dedicated v4 shaders · fused Forward+", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 672, 134, 600, 22, "1.45%–1.67% morning error · 0.001–0.002 ms swap", size=13, weight="regular",
                font="mono", color=TXT_FAINT, align="right"))

    # Section 1 Panel (radius 8, bg-base #161616, hairline border #ffffff1f)
    px, py, pw, ph = 72, 164, W - 144, 336
    sc.append(R(px, py, pw, ph, fill=BG_BASE, radius=8, stroke=BORDER, sw=1.0))

    # Column header (quiet text-faint, sentence case)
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
        ("Vanilla + Sodium",        "Baseline",          "115–196 fps", "317–333 fps",    196, 333, "—",    "—",                    False),
        ("Comp. Reimagined",        "1.45%  (3.7/255)",  "17.9 fps",    "103.1 · 50 pan", 17.9, 103.1, "5.8×", "0.002 ms · 7,415 ms", True),
        ("Comp. Unbound",           "1.48%  (3.8/255)",  "18.8 fps",    "101.0 static",   18.8, 101.0, "5.4×", "0.001 ms · 7,245 ms", True),
        ("BSL Shaders",             "1.52%  (3.9/255)",  "23.6 fps",    "85.5 · 41 pan",  23.6, 85.5,  "3.6×", "0.001 ms · 3,984 ms", True),
        ("MakeUp Ultra Fast",       "1.67%  (4.3/255)",  "40.4–48.8",   "125.8–133.4",    48.8, 133.4, "2.7×", "0.001 ms · 2,675 ms", True),
    ]
    row_h = 58
    for i, (name, mae, ir_s, bs_s, ir_v, bs_v, spd, sw_s, is_v4) in enumerate(hero_rows):
        ry = py + 45 + i * row_h
        if i > 0:
            sc.append(R(px, ry, pw, 1, fill=BORDER_W))
        sc.append(T(cols[0][0], ry, cols[0][1], row_h, name, size=17, weight="medium",
                    color=TXT if is_v4 else TXT_MUTED, tracking=-0.2))
        sc.append(T(cols[1][0], ry, cols[1][1], row_h, mae, size=15, weight="regular", font="mono",
                    color=TXT_MUTED if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[2][0], ry, cols[2][1], row_h, ir_s, size=15, weight="regular", font="mono",
                    color=WARN if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[3][0], ry, cols[3][1], row_h, bs_s, size=15, weight="semibold" if is_v4 else "regular", font="mono",
                    color=TXT if is_v4 else TXT_MUTED, align="right"))

        # Twin ShareBar (333 fps = full width 290px, zero fake min-widths)
        bx, bw = cols[4][0], cols[4][1]
        by_top = ry + row_h / 2 - 6
        by_bot = ry + row_h / 2 + 2
        sc.append(R(bx, by_top, bw, 4, fill=LAYER_03, radius=2))
        sc.append(R(bx, by_top, max(2, bw * (bs_v / 333.0)), 4, fill=SUCCESS if is_v4 else "#5c5c5c", radius=2))
        sc.append(R(bx, by_bot, bw, 4, fill=LAYER_03, radius=2))
        sc.append(R(bx, by_bot, max(2, bw * (ir_v / 333.0)), 4, fill=WARN if is_v4 else "#4b4b4b", radius=2))

        sc.append(T(cols[5][0], ry, cols[5][1], row_h, spd, size=17, weight="semibold", font="mono",
                    color=SUCCESS if is_v4 else TXT_FAINT, align="right"))
        sc.append(T(cols[6][0], ry, cols[6][1], row_h, sw_s, size=14, weight="regular", font="mono",
                    color=TXT_MUTED if is_v4 else TXT_FAINT, align="right"))

    # Section 2 label (replaces 4 rainbow KPI cards — subtraction loop!)
    sc.append(T(72, 526, 620, 22, "All 30 Modrinth shaders · 30/30 run (Iris 15/30)", size=14, weight="medium", color=TXT_MUTED))
    sc.append(T(W - 972, 526, 900, 22, "58.7 KiB zipped vs. 77.8 MB · 2.02 MiB NeoForge JAR · v3 = 2560×1664 sustained",
                size=13, weight="regular", font="mono", color=TXT_FAINT, align="right"))

    # Section 2 Panel: 3 columns x 10 rows (radius 8, #161616, hairline dividers)
    gy, gh = 556, 354
    sc.append(R(px, gy, pw, gh, fill=BG_BASE, radius=8, stroke=BORDER, sw=1.0))

    col_w = pw / 3.0
    for ci in range(3):
        cx0 = px + ci * col_w
        if ci > 0:
            sc.append(R(cx0, gy, 1, gh, fill=BORDER_W))
        for ri in range(10):
            rk = ci * 10 + ri + 1
            r = BY_RANK[rk]
            ry = gy + 12 + ri * 33
            is_v4 = rk in V4_PACKS
            if is_v4:
                sc.append(R(cx0 + 10, ry + 1, col_w - 20, 30, fill=LAYER_01, radius=4))
            sc.append(T(cx0 + 20, ry, 28, 32, f"{rk:02d}", size=13, font="mono",
                        color=TXT_MUTED if is_v4 else TXT_FAINT))
            sc.append(T(cx0 + 50, ry, 210, 32, SHORT_NAMES[rk], size=14, weight="medium" if is_v4 else "regular",
                        color=TXT if is_v4 else TXT_MUTED, tracking=-0.1))
            # Tiny sharp radius-2 StatusTag (v4 highlighted quietly)
            sc.append(R(cx0 + 266, ry + 8, 24, 16, fill=SUCCESS_BG if is_v4 else LAYER_02, radius=2))
            sc.append(T(cx0 + 266, ry + 8, 24, 16, "v4" if is_v4 else "v3", size=10, weight="medium",
                        font="mono", color=SUCCESS if is_v4 else TXT_FAINT, align="center"))
            if is_v4:
                ir_t, bs_t, sp_t = f"{V4_PACKS[rk][0]:.1f}", f"{V4_PACKS[rk][1]:.1f}", V4_PACKS[rk][2]
                ir_c = WARN
                sp_c = SUCCESS
            elif rk in IRIS_FAIL_TAG:
                ir_t = IRIS_FAIL_TAG[rk]
                ir_c = DANGER if ir_t == "Crash" else WARN
                bs_t = f"{r['bs_pulse_avg_fps']:.1f}"
                sp_t = "Runs"
                sp_c = TXT_MUTED
            else:
                ir_t = f"{r['iris_fps']:.1f}"
                ir_c = TXT_FAINT
                bs_t = f"{r['bs_pulse_avg_fps']:.1f}"
                sp_t = f"{r['bs_pulse_avg_fps'] / max(r['iris_fps'], 0.1):.1f}×"
                sp_c = TXT_FAINT
            sc.append(T(cx0 + 302, ry, 76, 32, ir_t, size=13, font="mono", color=ir_c, align="right"))
            sc.append(T(cx0 + 388, ry, 78, 32, bs_t, size=13, font="mono",
                        weight="medium" if is_v4 else "regular", color=TXT if is_v4 else TXT_MUTED, align="right"))
            sc.append(T(cx0 + 476, ry, col_w - 496, 32, sp_t, size=13, font="mono",
                        weight="medium" if is_v4 else "regular", color=sp_c, align="right"))

    # Footer (142 px clear of bottom edge for player controls!)
    sc.append(T(72, 926, pw, 22,
                "32 chunks (Comp. Reimagined): 62.4 fps pulse · 100.8 fps flash vs. Iris 22.2 fps (7.9 s load)   ·   Fanless M4 Air: static peaks vs. warm pan / sustained sweep shown honestly",
                size=13, weight="regular", color=TXT_FAINT, align="center"))

    slides.append({"w": W, "h": H, "transparent": False, "out": str(OV / "scorecard.png"), "ops": sc})
    spec_p = DEMO / "short_v4_overlays.json"
    spec_p.write_text(json.dumps(slides, indent=2))
    run([str(RENDERER), str(spec_p)])
    print("Rendered anomaly-design overlays + scorecard OK")

def build_video():
    durs = {k: probe_dur(VO / f"{k}_fit.wav") for k in ("v1_iris","v2_bs","v3_watch","v4_sliders","v5_bsl","v6_pause")}
    d_b1  = round(max(3.10, durs["v1_iris"] + 0.18), 3)
    d_b2a = 1.25
    d_b2b = min(4.65, round(max(3.10, durs["v2_bs"] + 0.15 - d_b2a), 3))
    d_b3  = 10.90
    d_b4  = round(min(4.25, max(3.30, durs["v5_bsl"] + 0.25)), 3)
    d_b5  = 3.40

    t0, t1 = 0.0, d_b1
    t2a, t2b = t1 + d_b2a, t1 + d_b2a + d_b2b
    t3, t4 = t2b + d_b3, t2b + d_b3 + d_b4
    total = t4 + d_b5
    drawer_off = t2b - 0.25
    print(f"Timeline (total={total:.2f}s): B1={d_b1} B2a={d_b2a} B2b={d_b2b} B3={d_b3} B4={d_b4} B5={d_b5}")

    # Reuse existing short_v4_mix.wav if present (same timeline!)
    mix_wav = DEMO / "short_v4_mix.wav"
    if not mix_wav.exists():
        sys.exit("missing short_v4_mix.wav")

    b2_start = round(5.98 - (d_b2a + d_b2b), 3)
    b2b_start = round(b2_start + d_b2a, 3)

    seg_dir = DEMO / "segs"
    if seg_dir.exists(): shutil.rmtree(seg_dir)
    seg_dir.mkdir(parents=True)

    run(["ffmpeg", "-y", "-v", "error", "-ss", "0", "-t", f"{d_b1:.3f}", "-i", str(DEMO / "clip_iris_comp_4500.mp4"),
         "-i", str(OV / "ov_b1_iris.png"),
         "-filter_complex", "[0:v]setpts=PTS-STARTPTS,fps=60,fade=t=in:st=0:d=0.14[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s1.mp4")])

    run(["ffmpeg", "-y", "-v", "error", "-ss", f"{b2_start:.3f}", "-t", f"{d_b2a:.3f}", "-i", str(DEMO / "clip_bs_comp_4500.mp4"),
         "-i", str(OV / "ov_b2a_bs.png"),
         "-filter_complex", "[0:v]setpts=PTS-STARTPTS,fps=60[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s2a.mp4")])

    expr_b2b_T = "1920*(if(lt(T,0.50),0.50*(1-pow(1-T/0.50,3)),0.50+0.13*sin((T-0.50)*1.65)))"
    expr_b2b_t = expr_b2b_T.replace("T", "t")
    run(["ffmpeg", "-y", "-v", "error",
         "-ss", f"{b2b_start:.3f}", "-t", f"{d_b2b:.3f}", "-i", str(DEMO / "clip_bs_comp_4500.mp4"),
         "-ss", f"{b2b_start:.3f}", "-t", f"{d_b2b:.3f}", "-i", str(DEMO / "clip_iris_comp_4500.mp4"),
         "-i", str(OV / "ov_b2b_split.png"),
         "-f", "lavfi", "-i", f"color=c=black:s={W}x2:r=60:d={d_b2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=white:s=2x{H}:r=60:d={d_b2b:.3f}",
         "-f", "lavfi", "-i", f"color=c=black:s=6x{H}:r=60:d={d_b2b:.3f}",
         "-filter_complex",
         f"[0:v]setpts=PTS-STARTPTS,fps=60,format=rgba[bs];[1:v]setpts=PTS-STARTPTS,fps=60,format=rgba[ir];"
         f"[3:v]format=gray,geq=lum='if(lt(X,{expr_b2b_T}),255,0)',scale={W}:{H}:flags=neighbor[m];"
         f"[ir][m]alphamerge[irl];[bs][irl]overlay=0:0[c1];"
         f"[5:v]format=rgba,colorchannelmixer=aa=0.42[sh];[c1][sh]overlay=x='trunc({expr_b2b_t})-3':y=0[c2];"
         f"[c2][4:v]overlay=x='trunc({expr_b2b_t})-1':y=0[c3];[c3][2:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s2b.mp4")])

    run(["ffmpeg", "-y", "-v", "error", "-ss", "0.25", "-t", f"{d_b3:.3f}", "-i", str(DEMO / "clip_bs_drawer.mp4"),
         "-loop", "1", "-t", "2.6", "-i", str(OV / "ov_b3_hint.png"),
         "-filter_complex", "[0:v]setpts=PTS-STARTPTS,fps=60[v];[1:v]format=rgba,fade=t=in:st=0.05:d=0.18:alpha=1,fade=t=out:st=2.0:d=0.40:alpha=1[h];[v][h]overlay=0:0:eof_action=pass[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s3.mp4")])

    expr_b4_T = "1920*(0.28+0.40*(0.5-0.5*cos(min(T/2.9,1.0)*PI)))"
    expr_b4_t = "1920*(0.28+0.40*(0.5-0.5*cos(min(t/2.9,1.0)*PI)))"
    run(["ffmpeg", "-y", "-v", "error",
         "-ss", "0.20", "-t", f"{d_b4:.3f}", "-i", str(DEMO / "clip_bs_bsl_1500.mp4"),
         "-ss", "0.20", "-t", f"{d_b4:.3f}", "-i", str(DEMO / "clip_iris_bsl_1500.mp4"),
         "-i", str(OV / "ov_b4_bsl_split.png"),
         "-f", "lavfi", "-i", f"color=c=black:s={W}x2:r=60:d={d_b4:.3f}",
         "-f", "lavfi", "-i", f"color=c=white:s=2x{H}:r=60:d={d_b4:.3f}",
         "-f", "lavfi", "-i", f"color=c=black:s=6x{H}:r=60:d={d_b4:.3f}",
         "-filter_complex",
         f"[0:v]setpts=PTS-STARTPTS,fps=60,format=rgba[bs];[1:v]setpts=PTS-STARTPTS,fps=60,format=rgba[ir];"
         f"[3:v]format=gray,geq=lum='if(lt(X,{expr_b4_T}),255,0)',scale={W}:{H}:flags=neighbor[m];"
         f"[ir][m]alphamerge[irl];[bs][irl]overlay=0:0[c1];"
         f"[5:v]format=rgba,colorchannelmixer=aa=0.42[sh];[c1][sh]overlay=x='trunc({expr_b4_t})-3':y=0[c2];"
         f"[c2][4:v]overlay=x='trunc({expr_b4_t})-1':y=0[c3];[c3][2:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s4.mp4")])

    run(["ffmpeg", "-y", "-v", "error", "-loop", "1", "-r", "60", "-t", f"{d_b5:.3f}", "-i", str(OV / "scorecard.png"),
         "-vf", f"fade=t=in:st=0:d=0.14,fade=t=out:st={d_b5-0.30:.3f}:d=0.30",
         "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg_dir / "s5.mp4")])

    cl = seg_dir / "concat.txt"
    cl.write_text("\n".join(f"file '{seg_dir / s}'" for s in ["s1.mp4", "s2a.mp4", "s2b.mp4", "s3.mp4", "s4.mp4", "s5.mp4"]) + "\n")
    run(["ffmpeg", "-y", "-v", "error", "-f", "concat", "-safe", "0", "-i", str(cl), "-i", str(mix_wav),
         "-map", "0:v:0", "-map", "1:a:0",
         "-c:v", "libx264", "-profile:v", "high", "-level", "4.2", "-preset", "fast", "-crf", "18",
         "-pix_fmt", "yuv420p", "-colorspace", "bt709", "-color_primaries", "bt709", "-color_trc", "bt709",
         "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-movflags", "+faststart", "-shortest", str(OUT)])

    if OUT_AUDIT.exists(): shutil.rmtree(OUT_AUDIT)
    OUT_AUDIT.mkdir(parents=True)
    for name, ts in [("kf01_iris_comp.png", 1.2), ("kf03_split_comp.png", t2a + 1.4),
                     ("kf04_drawer_pulse.png", drawer_off + 1.42), ("kf09_split_bsl.png", t3 + 1.8),
                     ("kf10_scorecard.png", t4 + 1.6)]:
        run(["ffmpeg", "-y", "-v", "error", "-ss", f"{ts:.3f}", "-i", str(OUT), "-frames:v", "1", str(OUT_AUDIT / name)])
    print("FINAL:", OUT, f"({OUT.stat().st_size/1048576:.2f} MiB)", f"dur={probe_dur(OUT):.2f}s")
    shutil.rmtree(seg_dir, ignore_errors=True)

if __name__ == "__main__":
    render_overlays()
    build_video()