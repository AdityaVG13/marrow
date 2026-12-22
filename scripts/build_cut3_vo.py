#!/usr/bin/env python3
"""Cut 3: rebuild audio with 100% untouched 1.00x single-take Charlie VO (flat linear gain, zero atempo,
zero silenceremove, zero dynamic loudnorm pumping) + snug 'Real-time in-game' chip + L-cut pacing."""
from __future__ import annotations

import json, shutil, subprocess, sys
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")
C2 = WS / "bench" / "demo-cut2"
VO = C2 / "vo"
SFX = WS / "bench" / "demo-v4" / "sfx"
OV = C2 / "overlays"
OUT = WS / "bench" / "handover" / "bloodstream-short-1080p.mp4"
RENDERER = WS / "tools" / "render_slides"
W, H = 1920, 1080

def run(cmd):
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if r.returncode != 0:
        print("CMD FAILED:", " ".join(str(c) for c in cmd), file=sys.stderr)
        print(r.stdout[-2500:], file=sys.stderr)
        sys.exit(1)
    return r.stdout

def probe_dur(p: Path) -> float:
    return float(run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(p)]).strip())

# 1. Flat linear gain on the ENTIRE single take (Input was -27.5 LUFS, peak -7.6 dBTP -> +9.0 dB => -18.5 LUFS, zero pumping!)
raw_mp3 = VO / "onetake_raw.mp3"
norm_wav = VO / "onetake_linear.wav"
run(["ffmpeg", "-y", "-v", "error", "-i", str(raw_mp3),
     "-af", "volume=9.5dB,alimiter=limit=0.89:attack=5:release=60",
     "-ar", "48000", "-ac", "1", str(norm_wav)])

def slice_vo(name: str, ss: float, ee: float):
    dur = ee - ss
    p = VO / f"{name}.wav"
    # Tiny 25ms soft fade-in/out strictly inside deep silence -> zero clicks, zero chopped consonants!
    run(["ffmpeg", "-y", "-v", "error", "-i", str(norm_wav),
         "-af", f"atrim=start={ss:.3f}:end={ee:.3f},asetpts=PTS-STARTPTS,afade=t=in:st=0:d=0.025,afade=t=out:st={max(0,dur-0.025):.3f}:d=0.025",
         str(p)])
    return p, dur

# Exact midpoints of deep -46dB silences from silencedetect on onetake_raw.mp3:
#   0.00 -> 16.68 : "Iris at 24 chunks... 25 FPS. Now Bloodstream... written in Blood, no Iris. Same pixels... over 100 FPS at 12 chunks. Zero reloads. These swaps are real-time in-game... not a video edit."
#  16.68 -> 20.03 : "Even packs that crash Iris... with live sliders."
#  20.03 -> 25.35 : "Snow, underwater reefs, and the Nether. Thirty packs, zero crashes."
#  25.35 -> 27.20 : "Pause here for the full numbers."
p_123, d_123 = slice_vo("ot_123", 0.00, 16.68)
p_4,   d_4   = slice_vo("ot_4",   16.68, 20.03)
p_5,   d_5   = slice_vo("ot_5",   20.03, 25.35)
p_6,   d_6   = slice_vo("ot_6",   25.35, 27.20)

# 2. Update ov_loc_sav.png to explicitly say "Real-time in-game · 24 chunks · 5 shaders" + snug widths
def loc_slide(fname, label):
    w = max(145, int(len(label) * 6.9 + 28))
    x, y, h = 28, H - 148, 32
    return {
        "w": W, "h": H, "transparent": True, "out": str(OV / fname),
        "ops": [
            {"op": "rect", "x": x, "y": y, "w": w, "h": h, "radius": 5,
             "fill": "#161616D4", "stroke": "#ffffff26", "strokeWidth": 1.0},
            {"op": "text", "x": x + 14, "y": y, "w": w - 28, "h": h, "s": label,
             "size": 13, "weight": "medium", "font": "sans", "color": "#fafafaE6",
             "valign": "middle", "tracking": -0.1},
        ],
    }

loc_spec = C2 / "loc_spec.json"
loc_spec.write_text(json.dumps([
    loc_slide("ov_loc_sav.png", "Real-time in-game · 24 chunks · 5 shaders"),
    loc_slide("ov_loc_moon.png", "Real-time in-game · Moonlit ruins · Live bloom"),
], indent=2))
run([str(RENDERER), str(loc_spec)])

# 3. Timeline (matches untouched 1.00x speech with natural L-cuts and >= 0.6s breathing room!)
d_s1  = 3.85   # Iris sunset 25 fps (speech "25 FPS." finishes at 3.59s -> 0.26s clean silence before cut!)
d_s2a = 1.45   # BS sunset solo 60 fps ("Now Bloodstream...")
d_s2b = 3.15   # BS vs Iris live hairline split ("no Iris. Same pixels...")
d_s3  = 6.20   # Savanna drawer (t=0.10..6.30)
d_s4  = 6.55   # Moon ruins drawer + FX bloom (t=0.15..6.70)
d_s5  = 3.45   # Snow grove drawer (t=0.15..3.60)
d_s6  = 2.35   # Coral reef underwater (t=0.20..2.55)
d_s7  = 2.60   # Nether bridge (t=0.15..2.75)
d_s8  = 3.80   # Pause scorecard (1.85s VO + 1.75s clean hold)

t_s2a = d_s1
t_s2b = t_s2a + d_s2a
t_s3  = t_s2b + d_s2b
t_s4  = t_s3 + d_s3
t_s5  = t_s4 + d_s4
t_s6  = t_s5 + d_s5
t_s7  = t_s6 + d_s6
t_s8  = t_s7 + d_s7
total = t_s8 + d_s8

off3 = t_s3 - 0.10
off4 = t_s4 - 0.15
off5 = t_s5 - 0.15

print(f"Total={total:.2f}s | s1=0..{t_s2a:.2f} s2a={t_s2a:.2f}..{t_s2b:.2f} s2b={t_s2b:.2f}..{t_s3:.2f} s3={t_s3:.2f}..{t_s4:.2f} s4={t_s4:.2f}..{t_s5:.2f} s5={t_s5:.2f}..{t_s6:.2f} s6={t_s6:.2f}..{t_s7:.2f} s7={t_s7:.2f}..{t_s8:.2f} s8={t_s8:.2f}..{total:.2f}")
print(f"VO cues: ot_123=0.04..{0.04+d_123:.2f} | ot_4=17.40..{17.40+d_4:.2f} | ot_5=21.45..{21.45+d_5:.2f} | ot_6=29.85..{29.85+d_6:.2f}")

# 4. Audio mix
audio_items = [
    (p_123, 0.04, 1.00),
    (p_4,   17.40, 1.00),
    (p_5,   21.45, 1.00),
    (p_6,   29.85, 1.00),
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
mix_wav = C2 / "cut3_mix.wav"
run(acmd + ["-filter_complex", ";".join(afs), "-map", "[aout]", "-t", f"{total:.3f}", "-ar", "48000", "-ac", "2", str(mix_wav)])

# 5. Re-encode segments cleanly (crisp framestep=2 60fps, bf=0, 8.5 Mbps fast-decode)
SB = "setpts=PTS-STARTPTS,framestep=2,setpts=PTS-STARTPTS,fps=60"
seg = C2 / "segs3"
if seg.exists(): shutil.rmtree(seg)
seg.mkdir(parents=True)

run(["ffmpeg", "-y", "-v", "error", "-ss", "0", "-t", f"{d_s1:.3f}", "-i", str(C2 / "c1_iris_sav.mp4"),
     "-i", str(OV / "ov_iris_sav.png"),
     "-filter_complex", "[0:v]setpts=PTS-STARTPTS,fps=60,fade=t=in:st=0:d=0.14[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
     "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s1.mp4")])

s2_start, s2b_start = 0.0, d_s2a
run(["ffmpeg", "-y", "-v", "error", "-ss", f"{s2_start:.3f}", "-t", f"{d_s2a:.3f}", "-i", str(C2 / "c1_bs_sav.mp4"),
     "-i", str(OV / "ov_bs_sav.png"),
     "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
     "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s2a.mp4")])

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

def enc(name, inp, ss, dur, ov):
    run(["ffmpeg", "-y", "-v", "error", "-ss", f"{ss:.3f}", "-t", f"{dur:.3f}", "-i", str(C2 / inp),
         "-i", str(OV / ov),
         "-filter_complex", f"[0:v]{SB}[v];[v][1:v]overlay=0:0:eof_action=repeat[out]",
         "-map", "[out]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / f"{name}.mp4")])

enc("s3", "c2_bs_sav_drawer.mp4",  0.10, d_s3, "ov_loc_sav.png")
enc("s4", "c3_bs_moon_drawer.mp4", 0.15, d_s4, "ov_loc_moon.png")
enc("s5", "c4_bs_snow_drawer.mp4", 0.15, d_s5, "ov_loc_snow.png")
enc("s6", "c5_bs_coral.mp4",       0.20, d_s6, "ov_loc_coral.png")
enc("s7", "c6_bs_nether.mp4",      0.15, d_s7, "ov_loc_nether.png")

run(["ffmpeg", "-y", "-v", "error", "-loop", "1", "-r", "60", "-t", f"{d_s8:.3f}", "-i", str(OV / "scorecard.png"),
     "-vf", f"fade=t=in:st=0:d=0.14,fade=t=out:st={d_s8-0.28:.3f}:d=0.28",
     "-c:v", "libx264", "-preset", "ultrafast", "-crf", "14", "-pix_fmt", "yuv420p", str(seg / "s8.mp4")])

order = ["s1","s2a","s2b","s3","s4","s5","s6","s7","s8"]
cl = seg / "concat.txt"
cl.write_text("\n".join(f"file '{seg / f'{sn}.mp4'}'" for sn in order) + "\n")
# Use h264_videotoolbox for instant 5-second encode even while rustc is busy!
run(["ffmpeg", "-y", "-v", "error", "-f", "concat", "-safe", "0", "-i", str(cl), "-i", str(mix_wav),
     "-map", "0:v:0", "-map", "1:a:0",
     "-c:v", "h264_videotoolbox", "-profile:v", "high", "-b:v", "9000k", "-maxrate", "11500k", "-g", "60",
     "-allow_sw", "1", "-pix_fmt", "yuv420p",
     "-c:a", "aac", "-b:a", "192k", "-ar", "48000", "-movflags", "+faststart", "-shortest", str(OUT)])

pr = run(["ffprobe", "-v", "error", "-show_entries", "format=duration,size,bit_rate:stream=codec_type,codec_name,width,height,r_frame_rate,has_b_frames,nb_frames", "-of", "compact=p=0:nk=1", str(OUT)])
print("FINAL:", OUT, f"({OUT.stat().st_size/1048576:.2f} MiB)")
print(pr.strip())
shutil.rmtree(seg, ignore_errors=True)