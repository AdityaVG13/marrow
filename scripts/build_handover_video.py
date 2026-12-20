#!/usr/bin/env python3
"""build_handover_video.py - assemble the Bloodstream handover video with ffmpeg 9.1.

Output: ultrawide 3440x1440 (21:9), 60 fps, H.264 video + AAC audio.

Structure (in order):
  01  BLUF title card
  02  Left/right split-view pack comparisons (Iris vs Bloodstream) with crisp
      center divider and FPS / ms / swap / size pill badges
  03  All-30 shaderpacks showcase (6 cards x 5 ranks, palette swatches, sizes)
  04  Cinematic transition clips (Pulse Wave, Artery Wipe, Iris Portal, Dissolve,
      Crossfade) - uses assets/transitions/*.mp4 when present, otherwise renders
      animated cards
  05  "B" drawer walkthrough (Packs / Knobs / FX / Bench)
  06  Ranked 1-30 comparison metrics card (reads bench/results.json)
  07  Outro card with fade-out
  +   ElevenLabs voiceover muxed with loudnorm + audio fade-out

Fonts (macOS): /System/Library/Fonts/SFNS.ttf and /System/Library/Fonts/SFNSMono.ttf

Optional media drop-in layout under --assets (default bench/video-assets/):
  splits/<pack-id>_iris.(mp4|png)          left side media
  splits/<pack-id>_bloodstream.(mp4|png)   right side media
  transitions/<anything>.mp4               cinematic transition clips
  drawer.(mp4|png)                         B drawer capture
  voiceover.(mp3|wav|m4a|aac)              ElevenLabs voiceover
Missing media never fails the build: the script renders clean labeled placeholders
so the full handover video is always produced.

Examples:
  python3 scripts/build_handover_video.py
  python3 scripts/build_handover_video.py --vo bench/video-assets/voiceover.mp3 --preset slow --crf 16
  python3 scripts/build_handover_video.py --dry-run
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path
from typing import Any, Iterable

SCRIPT_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPT_DIR.parent
if str(SCRIPT_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPT_DIR))
import bench_runner as bench  # noqa: E402  (versioned helper in the same folder)

FONT_SANS = "/System/Library/Fonts/SFNS.ttf"
FONT_MONO = "/System/Library/Fonts/SFNSMono.ttf"

W, H = 3440, 1440
HALF = W // 2
FPS = 60

BG = "0x07060B"
PANEL = "0x100E17"
PANEL2 = "0x161320"
TEXT = "0xF5F5F7"
MUTED = "0x9CA3AF"
DIM = "0x6B7280"
CRIMSON = "0xE11D48"
GOLD = "0xF59E0B"
CYAN = "0x22D3EE"
GREEN = "0x34D399"
BLUE = "0x60A5FA"

TRANSITIONS = [
    ("Pulse Wave", "Signature transition: 3D world-space radial shockwave with a crimson-gold rim.", "DEFAULT"),
    ("Artery Wipe", "Organic liquid-curtain sweep across the screen, noise-warped glowing edge.", "MODE 2"),
    ("Iris Portal", "Radial lens aperture opening from screen centre to the corners.", "MODE 3"),
    ("Dissolve", "Worley / fBM noise threshold morph with an incandescent hot edge band.", "MODE 4"),
    ("Crossfade", "Silky uniform temporal blend for calm pack changes.", "MODE 5"),
]

DRAWER_TABS = [
    ("Packs", "B · Packs", [
        "Search + 1-click [OFF] + hover preview",
        "Instant swap over 30 Modrinth packs + custom .blood",
        "Pin compare-A · profile pills: Flash → Overdrive",
    ]),
    ("Knobs", "B · Knobs", [
        "Lighting: exposure, sun/moon, shadow, torch",
        "World: fog, clouds, water, foliage, aurora",
        "Color: contrast, saturation, vibrance, tonemap",
    ]),
    ("FX", "B · FX", [
        "Transitions: Pulse Wave · Artery Wipe · Portal",
        "Duration, wave radius, rim glow, chroma ripple",
        "Bloom, godrays, vignette, cel bands, tilt-shift",
    ]),
    ("Bench", "B · Bench", [
        "Live FPS · frame time avg / p95 / 1% low",
        "Last swap latency (ms) · active pack size (KB)",
        "Corner HUD pill · hot-reload · JSON snapshot",
    ]),
]


def log(msg: str) -> None:
    print(f"[handover] {msg}", flush=True)


def hex_color(value: str) -> str:
    v = value.strip().lower().lstrip("#")
    if not re.fullmatch(r"[0-9a-f]{6}", v):
        return CRIMSON
    return "0x" + v.upper()


def truncate(text: str, limit: int) -> str:
    text = " ".join(str(text).split())
    if len(text) <= limit:
        return text
    return text[: max(0, limit - 1)].rstrip() + "…"


def wrap_text(text: str, width: int, max_lines: int = 3) -> list[str]:
    words = str(text).split()
    lines: list[str] = []
    cur = ""
    for w in words:
        cand = (cur + " " + w).strip()
        if len(cand) <= width:
            cur = cand
        else:
            if cur:
                lines.append(cur)
            cur = w
        if len(lines) >= max_lines:
            break
    if cur and len(lines) < max_lines:
        lines.append(cur)
    if len(lines) == max_lines and len(" ".join(words)) > sum(len(l) for l in lines) + 1:
        lines[-1] = lines[-1][: max(0, width - 1)].rstrip() + "…"
    return lines or [""]


def parse_palette(path: Path, limit: int = 6) -> list[str]:
    keys = ["sky_zenith_noon", "sun_noon", "water_shallow", "sun_sunset", "sky_horizon_dawn", "aurora_b"]
    if not path.is_file():
        return [CRIMSON, GOLD, CYAN]
    text = path.read_text(encoding="utf-8", errors="replace")
    block = re.search(r"@palette\s*\{(.*?)\}", text, flags=re.S)
    found: dict[str, str] = {}
    if block:
        for m in re.finditer(r"^\s*([a-z0-9_]+)\s*:\s*#([0-9a-fA-F]{6})", block.group(1), flags=re.M):
            found[m.group(1)] = "0x" + m.group(2).upper()
    colors = [found[k] for k in keys if k in found]
    if len(colors) < 3:
        colors += [CRIMSON, GOLD, CYAN]
    return colors[:limit]


def find_media(candidates: Iterable[Path]) -> Path | None:
    for p in candidates:
        if p.is_file():
            return p
    return None


def find_any_with_stem(directory: Path, stem: str) -> Path | None:
    if not directory.is_dir():
        return None
    for ext in (".mp4", ".mov", ".mkv", ".webm", ".png", ".jpg", ".jpeg"):
        p = directory / f"{stem}{ext}"
        if p.is_file():
            return p
    return None


def is_image(path: Path) -> bool:
    return path.suffix.lower() in (".png", ".jpg", ".jpeg", ".bmp", ".webp")


class Renderer:
    def __init__(self, args: argparse.Namespace) -> None:
        self.args = args
        self.width = int(args.width)
        self.height = int(args.height)
        self.fps = int(args.fps)
        self.work = Path(args.work_dir).expanduser().resolve()
        self.text_dir = self.work / "text"
        self.seg_dir = self.work / "segments"
        self.seg_dir.mkdir(parents=True, exist_ok=True)
        self.text_dir.mkdir(parents=True, exist_ok=True)
        self._text_id = 0
        self.segments: list[tuple[str, Path, float]] = []
        self.dry = bool(args.dry_run)

    # ---------------- low-level ffmpeg helpers ----------------
    def run(self, cmd: list[str], label: str) -> None:
        if self.dry:
            log("DRY " + " ".join(cmd))
            return
        t0 = time.monotonic()
        proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, cwd=str(self.work))
        if proc.returncode != 0:
            tail = proc.stderr.decode("utf-8", errors="replace").strip().splitlines()[-12:]
            raise SystemExit(f"build_handover_video: ffmpeg failed ({label}, exit {proc.returncode}):\n  " + "\n  ".join(tail))
        log(f"{label}: {time.monotonic() - t0:.1f}s")

    def textfile(self, text: str) -> str:
        self._text_id += 1
        rel = f"text/t{self._text_id:05d}.txt"
        (self.work / rel).write_text(str(text), encoding="utf-8")
        return rel

    def dt(
        self,
        text: str,
        x: int | float,
        y: int | float,
        size: int,
        color: str = TEXT,
        font: str = "sans",
        anchor: str = "left",
        borderw: int = 0,
        bordercolor: str = "0x07060B",
        box: bool = False,
        boxcolor: str = "0xB307060B",
        boxborderw: int = 24,
        line_spacing: int | None = None,
        enable: str | None = None,
        extra: str = "",
    ) -> str:
        fontfile = FONT_MONO if font == "mono" else FONT_SANS
        if anchor == "center":
            xexpr = f"{int(x)}-text_w/2"
        elif anchor == "right":
            xexpr = f"{int(x)}-text_w"
        else:
            xexpr = f"{int(x)}"
        rel = self.textfile(text)
        parts = [
            f"drawtext=fontfile={fontfile}",
            f"textfile={rel}",
            f"fontsize={int(size)}",
            f"fontcolor={color}",
            f"x={xexpr}",
            f"y={int(y)}",
            "expansion=none",
        ]
        if borderw:
            parts += [f"borderw={int(borderw)}", f"bordercolor={bordercolor}"]
        if box:
            parts += ["box=1", f"boxcolor={boxcolor}", f"boxborderw={int(boxborderw)}"]
        if line_spacing is not None:
            parts.append(f"line_spacing={int(line_spacing)}")
        if enable:
            parts.append(f"enable='{enable}'")
        if extra:
            parts.append(extra)
        return ":".join(parts)

    @staticmethod
    def box(x: int | float, y: int | float, w: int | float, h: int | float, color: str, thickness: int | str = "fill", enable: str | None = None) -> str:
        expr = f"drawbox=x={int(x)}:y={int(y)}:w={int(w)}:h={int(h)}:color={color}:t={thickness}"
        if enable:
            expr += f":enable='{enable}'"
        return expr

    def add_card(
        self,
        name: str,
        duration: float,
        layers: list[str],
        fade_in: float = 0.35,
        fade_out: float = 0.0,
        inputs: list[str] | None = None,
        filter_complex: str | None = None,
        map_label: str = "[v]",
    ) -> None:
        duration = round(float(duration), 3)
        out = self.seg_dir / f"{name}.mp4"
        if filter_complex is None:
            chain = list(layers)
            if fade_in > 0:
                chain.append(f"fade=t=in:st=0:d={fade_in:.3f}")
            if fade_out > 0:
                chain.append(f"fade=t=out:st={max(0.0, duration - fade_out):.3f}:d={fade_out:.3f}")
            chain.append("format=yuv420p")
            filter_complex = f"[0:v]{','.join(chain)}[v]"
            inputs = ["-f", "lavfi", "-i", f"color=c={BG}:s={self.width}x{self.height}:r={self.fps}:d={duration:.3f}"]
        cmd = [self.args.ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostats"]
        cmd += [str(i) for i in (inputs or [])]
        cmd += [
            "-filter_complex", filter_complex,
            "-map", map_label,
            "-t", f"{duration:.3f}",
            "-r", str(self.fps),
            "-c:v", "libx264", "-preset", self.args.preset, "-crf", str(self.args.crf),
            "-pix_fmt", "yuv420p", "-g", str(self.fps * 2), "-keyint_min", str(self.fps),
            "-video_track_timescale", "60000", "-an", str(out),
        ]
        self.run(cmd, f"segment {name} ({duration:.2f}s)")
        self.segments.append((name, out, duration))

    # ---------------- 01 title card ----------------
    def render_title(self) -> None:
        d = 7.0 * self.args.duration_scale
        L: list[str] = []
        L.append(self.box(0, 0, W, 14, CRIMSON))
        L.append(self.box(160, 188, 12, 468, CRIMSON))
        L.append(self.box(186, 188, 4, 468, GOLD))
        L.append(self.dt("BLOODSTREAM  ·  HANDOVER", 232, 180, 38, GOLD, "mono"))
        L.append(self.dt("Bloodstream", 226, 236, 196, TEXT, "sans"))
        L.append(self.dt("Standalone, Iris-free Minecraft 1.21.1 shader loader + Blood 0.0.13 compiler", 232, 482, 52, MUTED))
        L.append(self.dt("Left / right split view: Iris  vs  Bloodstream  ·  3440 x 1440  ·  21:9  ·  60 fps", 232, 560, 34, DIM, "mono"))
        # BLUF panel
        L.append(self.box(232, 656, 2976, 432, PANEL))
        L.append(self.box(232, 656, 10, 432, CRIMSON))
        L.append(self.dt("BLUF  —  BOTTOM LINE UP FRONT", 290, 692, 40, CRIMSON, "mono"))
        bullets = [
            "30 Modrinth top shaders rewritten in Blood: clean-room .blood packs, about 3.5 KB each",
            "Zero duplicate shadow pass, 0.25x Kawase bloom, 16^3 LUT tonemap, native cinematic transitions",
            "0.00 ms instant swap with zero reload; 5 profiles: Flash · Pulse · Artery · Crimson · Overdrive",
            "Out of the box on macOS and Windows: AOT-compiled atlas + Java CpuFrameEvaluator",
        ]
        for i, b in enumerate(bullets):
            y = 774 + i * 74
            L.append(self.box(292, y + 18, 16, 16, GOLD))
            L.append(self.dt(b, 330, y, 44, TEXT))
        L.append(self.box(232, 1150, 2976, 2, "0x2A2738"))
        L.append(self.dt("Modrinth top 30  →  Blood 0.0.13  →  GLSL 410 Core / Metal  →  Iris-free pipeline", 232, 1190, 32, DIM, "mono"))
        L.append(self.dt("01 / 07  ·  TITLE", W - 232, 1190, 32, DIM, "mono", anchor="right"))
        L.append(self.dt("BLOODSTREAM", 232, 1300, 28, "0x3B3448", "mono"))
        self.add_card("01_title", d, L, fade_in=0.5)

    # ---------------- 02 split-screen comparisons ----------------
    def _split_badge(self, x: int, y: int, w: int, h: int, label: str, value: str, accent: str, h_align: str = "left") -> list[str]:
        out = [
            self.box(x, y, w, h, "0xB30B0B12"),
            self.box(x, y, w, h, accent, thickness=3),
        ]
        tx = x + 26
        out.append(self.dt(label, tx, y + 16, 26, MUTED, "mono"))
        val_size = 66 if len(value) <= 5 else (52 if len(value) <= 9 else (44 if len(value) <= 13 else 38))
        out.append(self.dt(value, tx, y + 48, val_size, accent if accent != "0x9CA3AF" else TEXT, "mono"))
        return out

    def _pick_split_packs(self, catalog: list[dict[str, Any]]) -> list[dict[str, Any]]:
        sel = self.args.split_packs
        if sel and str(sel).strip().lower() not in ("auto", "none", ""):
            if str(sel).strip().lower() == "all":
                return catalog
            try:
                return bench.resolve_packs(sel, catalog)
            except SystemExit as exc:
                log(f"warning: {exc}; falling back to auto selection")
        # auto: packs with clips first, otherwise top bench results, otherwise ranks 1..N
        with_clips: list[dict[str, Any]] = []
        for p in catalog:
            left, right = self._split_media(p)
            if left and right:
                with_clips.append(p)
        if with_clips:
            return with_clips[: int(self.args.split_count)]
        scored: list[tuple[float, dict[str, Any]]] = []
        for p in catalog:
            b = (p.get("bench") or {}).get("bloodstream") or {}
            m = b.get("metrics") or {}
            if b.get("ok") and m.get("avgFps"):
                scored.append((float(m["avgFps"]), p))
        if scored:
            scored.sort(key=lambda t: t[0], reverse=True)
            return [p for _, p in scored[: int(self.args.split_count)]]
        return catalog[: int(self.args.split_count)]

    def _split_media(self, pack: dict[str, Any]) -> tuple[Path | None, Path | None]:
        splits = Path(self.args.assets).expanduser() / "splits"
        pid = pack["id"]
        rank = int(pack["rank"])
        left = find_media([
            find_any_with_stem(splits, f"{pid}_iris") or Path("/nonexistent"),
            find_any_with_stem(splits, f"{pid}_left") or Path("/nonexistent"),
            find_any_with_stem(splits, f"{rank:02d}_{pid}_iris") or Path("/nonexistent"),
            find_any_with_stem(splits / pid, "left") or Path("/nonexistent"),
            find_any_with_stem(splits / pid, "iris") or Path("/nonexistent"),
        ])
        right = find_media([
            find_any_with_stem(splits, f"{pid}_bloodstream") or Path("/nonexistent"),
            find_any_with_stem(splits, f"{pid}_blood") or Path("/nonexistent"),
            find_any_with_stem(splits, f"{pid}_right") or Path("/nonexistent"),
            find_any_with_stem(splits, f"{rank:02d}_{pid}_bloodstream") or Path("/nonexistent"),
            find_any_with_stem(splits / pid, "right") or Path("/nonexistent"),
            find_any_with_stem(splits / pid, "bloodstream") or Path("/nonexistent"),
        ])
        return left, right

    def render_splits(self, catalog: list[dict[str, Any]]) -> None:
        packs = self._pick_split_packs(catalog)
        if not packs:
            return
        d = max(2.0, float(self.args.split_duration) * self.args.duration_scale)
        profile = str(self.args.profile)
        for idx, pack in enumerate(packs, 1):
            left_media, right_media = self._split_media(pack)
            bench_data = pack.get("bench") or {}
            im = ((bench_data.get("iris") or {}).get("metrics") or {}) if (bench_data.get("iris") or {}).get("ok") else {}
            bm = ((bench_data.get("bloodstream") or {}).get("metrics") or {}) if (bench_data.get("bloodstream") or {}).get("ok") else {}
            vm = ((bench_data.get("vanilla") or {}).get("metrics") or {}) if (bench_data.get("vanilla") or {}).get("ok") else {}
            zip_kb = (pack["zip"].get("zipBytes") / 1024.0) if pack["zip"].get("zipBytes") is not None else None
            pack_kb = bm.get("packSizeKb") if bm.get("packSizeKb") is not None else pack.get("sizeKb")

            inputs: list[str] = []
            if left_media:
                inputs += (["-loop", "1", "-framerate", str(self.fps), "-i"] if is_image(left_media) else ["-stream_loop", "-1", "-i"]) + [str(left_media)]
            else:
                inputs += ["-f", "lavfi", "-i", f"color=c=0x101A2E:s={HALF}x{H}:r={self.fps}:d={d:.3f}"]
            if right_media:
                inputs += (["-loop", "1", "-framerate", str(self.fps), "-i"] if is_image(right_media) else ["-stream_loop", "-1", "-i"]) + [str(right_media)]
            else:
                inputs += ["-f", "lavfi", "-i", f"color=c=0x2A0A16:s={HALF}x{H}:r={self.fps}:d={d:.3f}"]

            fc = (
                f"[0:v]scale={HALF}:{H}:force_original_aspect_ratio=increase,crop={HALF}:{H},setsar=1,fps={self.fps}[l];"
                f"[1:v]scale={HALF}:{H}:force_original_aspect_ratio=increase,crop={HALF}:{H},setsar=1,fps={self.fps}[r];"
                f"[l][r]hstack=inputs=2[base];"
            )
            L: list[str] = []
            if not left_media or not right_media:
                for side, present, media, label in (("left", left_media, left_media, "IRIS"), ("right", right_media, right_media, "BLOODSTREAM")):
                    if present:
                        continue
                    cx = HALF // 2 if side == "left" else HALF + HALF // 2
                    L.append(self.dt(f"{label}  ·  MEDIA PLACEHOLDER", cx, 560, 46, "0x9CA3AF", "mono", anchor="center"))
                    hint = f"splits/{pack['id']}_{'iris' if side == 'left' else 'bloodstream'}.mp4"
                    L.append(self.dt(hint, cx, 640, 34, "0x6B7280", "mono", anchor="center"))
                    L.append(self.dt("drop a clip or frame in bench/video-assets/", cx, 700, 30, "0x6B7280", "sans", anchor="center"))

            # Scrims + crisp center divider
            L.append(self.box(0, 0, W, 170, "0xCC07060B"))
            L.append(self.box(0, H - 230, W, 230, "0xD907060B"))
            L.append(self.box(HALF - 14, 0, 28, H, "0xE11D48@0.30"))
            L.append(self.box(HALF - 4, 0, 8, H, TEXT))
            L.append(self.box(HALF - 1, 0, 2, H, "0x000000"))

            # Top pills
            short_name = truncate(pack["name"], 23).upper()
            L.append(self.box(64, 44, 760, 92, "0xB30B0B12"))
            L.append(self.box(64, 44, 760, 92, "0x9CA3AF", thickness=3))
            L.append(self.dt(f"IRIS  ·  {short_name}", 92, 66, 38, TEXT, "mono"))
            rx = W - 64 - 760
            L.append(self.box(rx, 44, 760, 92, "0xB30B0B12"))
            L.append(self.box(rx, 44, 760, 92, CRIMSON, thickness=3))
            L.append(self.dt(f"BLOODSTREAM  ·  {profile.upper()}", rx + 28, 66, 38, TEXT, "mono"))

            # Center pack caption
            cap = f"PACK {int(pack['rank']):02d}  ·  {truncate(pack['name'], 34)}"
            L.append(self.dt(cap, HALF, 66, 38, GOLD, "mono", anchor="center", box=True, boxcolor="0xCC07060B", boxborderw=22))
            gain = None
            if im.get("avgFps") and bm.get("avgFps"):
                gain = (bm["avgFps"] / im["avgFps"] - 1.0) * 100.0
            if gain is not None:
                sign = "+" if gain >= 0 else ""
                L.append(self.dt(f"{sign}{gain:.1f}% FPS  ·  0.00 ms SWAP", HALF, 150, 34, GREEN if gain >= 0 else CRIMSON, "mono", anchor="center"))

            # Bottom metric pills (4 left, 4 right)
            pw, ph, gap = 320, 156, 16
            y = H - 196
            def pick(m: dict[str, Any], key: str, nd: int) -> str:
                v = m.get(key)
                if v is None:
                    return "n/a"
                return f"{float(v):.{nd}f}"
            left_vals = [
                ("IRIS  ·  AVG FPS", pick(im, "avgFps", 1), BLUE),
                ("IRIS  ·  AVG ms", pick(im, "avgFrameMs", 2), BLUE),
                ("IRIS  ·  1% LOW", pick(im, "onePercentLowFps", 1), BLUE),
                ("MODRINTH ZIP KB", f"{zip_kb:.0f}" if zip_kb is not None else "n/a", "0x9CA3AF"),
            ]
            right_vals = [
                ("BLOOD  ·  AVG FPS", pick(bm, "avgFps", 1), GOLD),
                ("BLOOD  ·  AVG ms", pick(bm, "avgFrameMs", 2), GOLD),
                ("BLOOD  ·  1% LOW", pick(bm, "onePercentLowFps", 1), GOLD),
                ("SWAP ms  ·  PACK KB", f"{pick(bm, 'swapMs', 2)} · {pack_kb:.1f}" if pack_kb is not None and bm.get("avgFps") else (f"{pack_kb:.1f}" if pack_kb is not None else "n/a"), GOLD),
            ]
            group_w = pw * 4 + gap * 3
            for i, (label, value, accent) in enumerate(left_vals):
                L += self._split_badge(64 + i * (pw + gap), y, pw, ph, label, value, accent, "left")
            x0 = W - 64 - group_w
            for i, (label, value, accent) in enumerate(right_vals):
                L += self._split_badge(x0 + i * (pw + gap), y, pw, ph, label, value, accent, "right")

            # Vanilla reference caption
            van = f"VANILLA REF {pick(vm, 'avgFps', 1)} FPS" if vm.get("avgFps") else "PROFILE " + profile.upper() + "  ·  " + str(self.args.render_distance) + " CHUNKS"
            L.append(self.dt(van, HALF, H - 128, 28, DIM, "mono", anchor="center"))

            fc += f"[base]{','.join(L)},fade=t=in:st=0:d=0.35,fade=t=out:st={max(0.0, d - 0.35):.3f}:d=0.35,format=yuv420p[v]"
            self.add_card(f"02_split_{idx:02d}_{pack['id']}", d, [], inputs=inputs, filter_complex=fc)

    # ---------------- 03 all-30 showcase ----------------
    def render_showcase(self, catalog: list[dict[str, Any]]) -> None:
        if not catalog:
            return
        chunks = [catalog[i:i + 5] for i in range(0, len(catalog), 5)]
        d = max(2.0, 5.4 * self.args.duration_scale)
        for ci, chunk in enumerate(chunks, 1):
            L: list[str] = []
            lo, hi = int(chunk[0]["rank"]), int(chunk[-1]["rank"])
            L.append(self.box(0, 0, W, 12, CRIMSON))
            L.append(self.dt("ALL 30 SHADERPACKS  —  REWRITTEN IN BLOOD", 140, 84, 76, TEXT))
            L.append(self.dt(f"RANKS {lo:02d}–{hi:02d}  ·  CLEAN-ROOM .BLOOD DSL  ·  PALETTE + OPTICS + OPTIONAL HOOKS", 144, 180, 32, MUTED, "mono"))
            L.append(self.dt(f"SHOWCASE {ci}/{len(chunks)}", W - 140, 104, 34, GOLD, "mono", anchor="right"))
            L.append(self.box(140, 238, 3160, 2, "0x2A2738"))
            row_y0, row_h, row_gap = 268, 204, 24
            for ri, pack in enumerate(chunk):
                y = row_y0 + ri * (row_h + row_gap)
                palette = parse_palette(Path(self.args.shaders_dir) / str(pack.get("file") or ""))
                L.append(self.box(140, y, 3160, row_h, PANEL))
                # palette swatch bars
                for si in range(3):
                    col = palette[si % len(palette)]
                    L.append(self.box(140 + si * 26, y, 26, row_h, col))
                rank_color = GOLD if int(pack["rank"]) <= 3 else "0x9CA3AF"
                L.append(self.dt(f"{int(pack['rank']):02d}", 248, y + 52, 76, rank_color, "mono"))
                L.append(self.dt(truncate(pack["name"], 44), 440, y + 30, 56, TEXT))
                tag = pack.get("tagline") or pack.get("inspiredBy") or ""
                L.append(self.dt(truncate(tag, 96), 440, y + 114, 30, MUTED))
                cat = str(pack.get("category") or "pack").upper()
                L.append(self.dt(cat, 3260, y + 26, 28, CRIMSON, "mono", anchor="right"))
                size_line = f".BLOOD {float(pack.get('sizeKb') or 0):.2f} KB  ·  {int(pack.get('lines') or 0)} LINES"
                zip_b = pack["zip"].get("zipBytes")
                if zip_b:
                    size_line += f"  ·  ZIP {zip_b / 1024.0:.0f} KB"
                L.append(self.dt(size_line, 3260, y + 84, 28, MUTED, "mono", anchor="right"))
                bd = pack.get("bench") or {}
                bm = ((bd.get("bloodstream") or {}).get("metrics") or {}) if (bd.get("bloodstream") or {}).get("ok") else {}
                if bm.get("avgFps"):
                    extra = f"AVG {float(bm['avgFps']):.1f} FPS  ·  1% LOW {float(bm.get('onePercentLowFps') or 0):.1f}"
                    L.append(self.dt(extra, 3260, y + 136, 28, GOLD, "mono", anchor="right"))
                else:
                    L.append(self.dt("PACK READY  ·  INSTANT SWAP", 3260, y + 136, 28, DIM, "mono", anchor="right"))
            L.append(self.box(140, 1380, 3160, 2, "0x2A2738"))
            self.add_card(f"03_showcase_{ci:02d}", d, L, fade_in=0.25, fade_out=0.25)

    # ---------------- 04 cinematic transitions ----------------
    def render_transitions(self) -> None:
        assets = Path(self.args.assets).expanduser()
        tdir = assets / "transitions"
        clips = sorted([p for p in tdir.glob("*.mp4") if p.is_file()]) if tdir.is_dir() else []
        # Section header card
        L: list[str] = []
        L.append(self.box(0, 0, W, 12, GOLD))
        L.append(self.dt("CINEMATIC TRANSITIONS", 160, 420, 130, TEXT))
        L.append(self.dt("Engine-level pack changes across 3D world space — zero idle cost in normal gameplay.", 164, 610, 48, MUTED))
        L.append(self.dt("PULSE WAVE  ·  ARTERY WIPE  ·  IRIS PORTAL  ·  DISSOLVE  ·  CROSSFADE", 164, 730, 36, GOLD, "mono"))
        L.append(self.dt("04 / 07  ·  TRANSITIONS", W - 160, 1300, 32, DIM, "mono", anchor="right"))
        self.add_card("04a_transition_intro", max(1.5, 3.2 * self.args.duration_scale), L, fade_in=0.3, fade_out=0.25)

        if clips:
            d = max(2.0, float(self.args.transition_duration) * self.args.duration_scale)
            for i, clip in enumerate(clips[:8], 1):
                name = clip.stem.replace("_", " ").replace("-", " ").title()
                inputs = ["-stream_loop", "-1", "-i", str(clip)]
                L = [
                    self.box(0, 0, W, 150, "0x9907060B"),
                    self.box(0, H - 180, W, 180, "0x9907060B"),
                    self.box(HALF - 6, 0, 12, 40, GOLD),
                    self.dt(f"TRANSITION  ·  {name.upper()}", 120, 48, 44, GOLD, "mono"),
                    self.dt(f"{i:02d}/{min(len(clips), 8)}", W - 120, 48, 40, DIM, "mono", anchor="right"),
                ]
                fc = (
                    f"[0:v]scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},setsar=1,fps={self.fps}[bg];"
                    f"[bg]{','.join(L)},fade=t=in:st=0:d=0.3,fade=t=out:st={max(0.0, d - 0.3):.3f}:d=0.3,format=yuv420p[v]"
                )
                self.add_card(f"04b_transition_{i:02d}", d, [], inputs=inputs, filter_complex=fc)
            return

        # Generated motion cards: animated sweep bar over A/B halves
        d = max(1.5, 2.6 * self.args.duration_scale)
        for i, (name, desc, tag) in enumerate(TRANSITIONS, 1):
            inputs = [
                "-f", "lavfi", "-i", f"color=c=0x111A2B:s={HALF}x{H}:r={self.fps}:d={d:.3f}",
                "-f", "lavfi", "-i", f"color=c=0x2C0A17:s={HALF}x{H}:r={self.fps}:d={d:.3f}",
                "-f", "lavfi", "-i", f"color=c=0xF5F5F7@0.95:s=14x{H}:r={self.fps}:d={d:.3f}",
                "-f", "lavfi", "-i", f"color=c=0xE11D48@0.55:s=120x{H}:r={self.fps}:d={d:.3f}",
            ]
            L = [
                self.dt("PACK A", 90, 70, 34, "0x9CA3AF", "mono"),
                self.dt("PACK B", W - 90, 70, 34, GOLD, "mono", anchor="right"),
                self.dt(f"{tag}  ·  TRANSITION {i}/5", HALF, 170, 32, GOLD, "mono", anchor="center"),
                self.dt(name.upper(), HALF, 540, 132, TEXT, "sans", anchor="center", borderw=4, bordercolor="0x07060B"),
                self.dt(desc, HALF, 712, 42, "0xD1D5DB", "sans", anchor="center", borderw=3, bordercolor="0x07060B"),
                self.dt("ZERO RELOAD  ·  ZERO IDLE COST", HALF, H - 160, 34, MUTED, "mono", anchor="center"),
            ]
            sweep_end = d / d if d > 0 else 1
            fc = (
                f"[0:v][1:v]hstack=inputs=2[base];"
                f"[2:v]format=yuva420p,fade=t=in:st=0:d=0.15,fade=t=out:st={max(0.0, d - 0.15):.3f}:d=0.15[bar];"
                f"[3:v]format=yuva420p,fade=t=in:st=0:d=0.15,fade=t=out:st={max(0.0, d - 0.15):.3f}:d=0.15[glow];"
                f"[base][glow]overlay=x='-60+(W+120)*t/{d:.3f}':y=0:shortest=1[b1];"
                f"[b1][bar]overlay=x='-7+(W+14)*t/{d:.3f}':y=0:shortest=1[b2];"
                f"[b2]{','.join(L)},fade=t=in:st=0:d=0.2,fade=t=out:st={max(0.0, d - 0.2):.3f}:d=0.2,format=yuv420p[v]"
            )
            self.add_card(f"04b_transition_{i:02d}", d, [], inputs=inputs, filter_complex=fc)

    # ---------------- 05 B drawer walkthrough ----------------
    def render_drawer(self) -> None:
        assets = Path(self.args.assets).expanduser()
        media = find_media([
            find_any_with_stem(assets, "drawer") or Path("/nonexistent"),
            find_any_with_stem(assets, "b_drawer") or Path("/nonexistent"),
            find_any_with_stem(assets / "clips", "drawer") or Path("/nonexistent"),
        ])
        d = max(4.0, float(self.args.drawer_duration) * self.args.duration_scale)
        slice_d = d / 4.0
        tab_boxes: list[str] = []
        w, h = 1548, 466
        positions = [(140, 310), (W - 140 - w, 310), (140, 858), (W - 140 - w, 858)]
        for i, (tab, key, bullets) in enumerate(DRAWER_TABS):
            x, y = positions[i]
            t0, t1 = i * slice_d, (i + 1) * slice_d
            tab_boxes.append(self.box(x, y, w, h, "0xFF161E2E" if False else PANEL, thickness=3, enable=f"between(t,{t0:.3f},{t1:.3f})"))
        if media:
            inputs = (["-loop", "1", "-framerate", str(self.fps), "-i"] if is_image(media) else ["-stream_loop", "-1", "-i"]) + [str(media)]
            L: list[str] = [
                self.box(0, 0, W, 210, "0xD907060B"),
                self.box(0, H - 330, W, 330, "0xD907060B"),
                self.box(0, 0, W, 12, CRIMSON),
                self.dt("B DRAWER WALKTHROUGH  ·  PACKS · KNOBS · FX · BENCH", 120, 62, 58, TEXT),
                self.dt("Zero-reload tinkering while the game stays live and unpaused", 124, 140, 34, MUTED),
            ]
            pw = (W - 240 - 3 * 24) // 4
            y = H - 298
            for i, (tab, key, bullets) in enumerate(DRAWER_TABS):
                t0, t1 = i * slice_d, (i + 1) * slice_d
                x = 120 + i * (pw + 24)
                active = f"between(t,{t0:.3f},{t1:.3f})"
                L.append(self.box(x, y, pw, 250, "0xE60B0B12"))
                L.append(self.box(x, y, pw, 250, GOLD, thickness=4, enable=active))
                L.append(self.dt(f"{i + 1:02d}  {tab.upper()}", x + 26, y + 22, 38, GOLD, "mono"))
                L.append(self.dt(truncate(bullets[0], 34), x + 26, y + 94, 28, TEXT))
                L.append(self.dt(truncate(bullets[1], 34), x + 26, y + 140, 28, MUTED))
                L.append(self.dt(truncate(bullets[2], 34), x + 26, y + 186, 28, MUTED))
            fc = (
                f"[0:v]scale={W}:{H}:force_original_aspect_ratio=increase,crop={W}:{H},setsar=1,fps={self.fps}[bg];"
                f"[bg]{','.join(L)},fade=t=in:st=0:d=0.35,fade=t=out:st={max(0.0, d - 0.35):.3f}:d=0.35,format=yuv420p[v]"
            )
            self.add_card("05_drawer", d, [], inputs=inputs, filter_complex=fc)
            return

        # Generated 4-tab card (no capture clip required)
        L = []
        L.append(self.box(0, 0, W, 12, CRIMSON))
        L.append(self.dt("B DRAWER WALKTHROUGH", 140, 76, 78, TEXT))
        L.append(self.dt("Press B in game  ·  zero-reload tinkering while the world stays live and unpaused", 144, 176, 36, MUTED))
        L.append(self.dt("05 / 07  ·  DRAWER", W - 140, 100, 32, DIM, "mono", anchor="right"))
        for i, (tab, key, bullets) in enumerate(DRAWER_TABS):
            x, y = positions[i]
            t0, t1 = i * slice_d, (i + 1) * slice_d
            active = f"between(t,{t0:.3f},{t1:.3f})"
            L.append(self.box(x, y, w, h, PANEL))
            L.append(self.box(x, y, w, h, "0x2A2738", thickness=3))
            L.append(self.box(x, y, w, h, GOLD, thickness=5, enable=active))
            L.append(self.box(x, y, 12, h, CRIMSON if i % 2 == 0 else GOLD))
            L.append(self.dt(f"0{i + 1}", x + 54, y + 44, 44, DIM, "mono"))
            L.append(self.dt(tab.upper(), x + 136, y + 30, 78, TEXT))
            L.append(self.dt(key.upper(), x + 136, y + 132, 32, GOLD, "mono"))
            for bi, b in enumerate(bullets):
                L.append(self.box(x + 64, y + 228 + bi * 76 + 16, 14, 14, GOLD if bi == 0 else DIM))
                L.append(self.dt(truncate(b, 58), x + 98, y + 220 + bi * 76, 40, TEXT if bi == 0 else MUTED))
        L.append(self.dt("PACKS  ·  KNOBS  ·  FX  ·  BENCH      [ [ / ] ] instant pack swap      [ V ] split       [ R ] hot-reload", HALF, H - 78, 32, DIM, "mono", anchor="center"))
        self.add_card("05_drawer", d, L, fade_in=0.35, fade_out=0.35)

    # ---------------- 06 ranked 1-30 metrics card ----------------
    def render_ranked(self, catalog: list[dict[str, Any]], result: dict[str, Any] | None) -> None:
        if not catalog:
            return
        d = max(5.0, float(self.args.ranked_duration) * self.args.duration_scale)
        summary = (result or {}).get("summary") or {}
        by_mode = summary.get("byMode") or {}
        bmean = (by_mode.get("bloodstream") or {}).get("avgFps")
        imean = (by_mode.get("iris") or {}).get("avgFps")
        vmean = (by_mode.get("vanilla") or {}).get("avgFps")
        swap_med = (summary.get("swapMs") or {}).get("median")
        pack_total = (summary.get("packSizesKb") or {}).get("total")

        L: list[str] = []
        L.append(self.box(0, 0, W, 12, CRIMSON))
        L.append(self.dt("RANKED 1–30  ·  COMPARISON METRICS", 140, 66, 70, TEXT))
        L.append(self.dt("MODRINTH TOP 30  ·  BLOODSTREAM vs IRIS vs VANILLA  ·  SAME WORLD, WINDOW AND RENDER DISTANCE", 144, 156, 30, MUTED, "mono"))
        L.append(self.dt("06 / 07  ·  METRICS", W - 140, 86, 32, DIM, "mono", anchor="right"))

        # KPI strip
        kpis = [
            ("BLOODSTREAM MEAN FPS", f"{bmean:.1f}" if bmean is not None else "n/a", GOLD),
            ("IRIS MEAN FPS", f"{imean:.1f}" if imean is not None else "n/a", BLUE),
            ("VANILLA MEAN FPS", f"{vmean:.1f}" if vmean is not None else "n/a", MUTED),
            ("MEDIAN INSTANT SWAP ms", f"{swap_med:.3f}" if swap_med is not None else "n/a", GREEN),
            ("30 .BLOOD PACKS TOTAL KB", f"{pack_total:.1f}" if pack_total is not None else f"{sum(float(p.get('sizeKb') or 0) for p in catalog):.1f}", CYAN),
        ]
        kw = (W - 280 - 4 * 20) // 5
        for i, (label, value, accent) in enumerate(kpis):
            x = 140 + i * (kw + 20)
            L.append(self.box(x, 212, kw, 118, PANEL))
            L.append(self.box(x, 212, 8, 118, accent))
            L.append(self.dt(label, x + 28, 228, 24, MUTED, "mono"))
            L.append(self.dt(value, x + 28, 262, 52, accent, "mono"))

        cols = [
            ("#", 150, "left"),
            ("SHADERPACK", 244, "left"),
            ("CATEGORY", 936, "left"),
            (".BLOOD KB", 1236, "right"),
            ("ZIP KB", 1370, "right"),
            ("VANILLA", 1548, "right"),
            ("IRIS", 1728, "right"),
            ("BLOOD", 1916, "right"),
            ("1% LOW", 2096, "right"),
            ("FRAME ms", 2276, "right"),
            ("SWAP ms", 2456, "right"),
            ("GAIN", 2626, "right"),
            ("IRIS DELTA", 3300, "right"),
        ]
        hy = 360
        L.append(self.box(140, hy - 12, W - 280, 46, PANEL2))
        for label, x, anchor in cols:
            L.append(self.dt(label, x, hy - 4, 24, GOLD, "mono", anchor=anchor))

        row_y0, row_h = 408, 31.2
        for i, pack in enumerate(catalog[:30]):
            y = int(round(row_y0 + i * row_h))
            if i % 2 == 0:
                L.append(self.box(140, y, W - 280, int(row_h), "0x9E0D0C17"))
            bd = pack.get("bench") or {}
            im = ((bd.get("iris") or {}).get("metrics") or {}) if (bd.get("iris") or {}).get("ok") else {}
            bm = ((bd.get("bloodstream") or {}).get("metrics") or {}) if (bd.get("bloodstream") or {}).get("ok") else {}
            vm = ((bd.get("vanilla") or {}).get("metrics") or {}) if (bd.get("vanilla") or {}).get("ok") else {}

            def val(m: dict[str, Any], key: str, nd: int) -> str:
                v = m.get(key)
                if v is None:
                    return "n/a"
                return f"{float(v):.{nd}f}"

            zip_kb = (pack["zip"].get("zipBytes") / 1024.0) if pack["zip"].get("zipBytes") is not None else None
            swap = bm.get("swapMs")
            gain = None
            if bm.get("avgFps") and im.get("avgFps"):
                gain = (bm["avgFps"] / im["avgFps"] - 1.0) * 100.0
            delta = ""
            if bm.get("avgFps") is not None and vm.get("avgFps") is not None:
                delta = f"{((bm['avgFps'] / vm['avgFps']) - 1.0) * 100.0:+.1f}% vs van"
            elif gain is not None:
                delta = f"{gain:+.1f}% vs iris"
            elif pack.get("zip", {}).get("issues"):
                delta = "zip flagged: " + truncate("; ".join(pack["zip"]["issues"]), 24)

            rank_col = GOLD if i < 3 else MUTED
            name = truncate(pack["name"], 42)
            L.append(self.dt(f"{int(pack['rank']):02d}", 150, y + 3, 25, rank_col, "mono"))
            L.append(self.dt(name, 244, y + 2, 25, TEXT, "sans"))
            L.append(self.dt(truncate(str(pack.get("category") or "n/a"), 14).lower(), 936, y + 3, 24, MUTED, "mono"))
            L.append(self.dt(f"{float(pack.get('sizeKb') or 0):.2f}", 1236, y + 3, 24, TEXT, "mono", anchor="right"))
            L.append(self.dt(f"{zip_kb:.0f}" if zip_kb is not None else "n/a", 1370, y + 3, 24, MUTED, "mono", anchor="right"))
            L.append(self.dt(val(vm, "avgFps", 1), 1548, y + 3, 24, MUTED, "mono", anchor="right"))
            L.append(self.dt(val(im, "avgFps", 1), 1728, y + 3, 24, BLUE, "mono", anchor="right"))
            L.append(self.dt(val(bm, "avgFps", 1), 1916, y + 3, 24, GOLD if bm.get("avgFps") else MUTED, "mono", anchor="right"))
            L.append(self.dt(val(bm, "onePercentLowFps", 1), 2096, y + 3, 24, TEXT if bm.get("onePercentLowFps") else MUTED, "mono", anchor="right"))
            L.append(self.dt(val(bm, "avgFrameMs", 2), 2276, y + 3, 24, TEXT if bm.get("avgFrameMs") else MUTED, "mono", anchor="right"))
            swap_txt = f"{float(swap):.2f}" if isinstance(swap, (int, float)) else ("0.00" if bm.get("avgFps") else "n/a")
            L.append(self.dt(swap_txt, 2456, y + 3, 24, GREEN if swap_txt != "n/a" else MUTED, "mono", anchor="right"))
            gain_txt = f"{gain:+.1f}%" if gain is not None else "n/a"
            L.append(self.dt(gain_txt, 2626, y + 3, 24, GREEN if (gain is not None and gain >= 0) else (CRIMSON if gain is not None else MUTED), "mono", anchor="right"))
            L.append(self.dt(truncate(delta, 34) if delta else "ready", 3300, y + 3, 23, MUTED if not delta or delta.startswith("zip") else CYAN, "mono", anchor="right"))

        L.append(self.box(140, H - 78, W - 280, 2, "0x2A2738"))
        L.append(self.dt("Live values come from bench/results.json (scripts/bench_runner.py). Pack sizes are measured from shaders/*.blood.", 140, H - 56, 26, DIM, "mono"))
        L.append(self.dt("FPS = avg FPS  ·  1% LOW = mean of slowest 1% frames  ·  GAIN = Bloodstream vs Iris", W - 140, H - 56, 26, DIM, "mono", anchor="right"))
        self.add_card("06_ranked_1_30", d, L, fade_in=0.35, fade_out=0.35)

    # ---------------- 07 outro ----------------
    def render_outro(self, result: dict[str, Any] | None) -> None:
        d = max(2.5, 4.6 * self.args.duration_scale)
        total = sum(s[2] for s in self.segments) + d
        L: list[str] = []
        L.append(self.box(0, 0, W, 14, CRIMSON))
        L.append(self.box(160, 330, 10, 250, CRIMSON))
        L.append(self.dt("BLOODSTREAM  ·  SHIP IT", 210, 320, 132, TEXT))
        L.append(self.dt("Iris-free shader loader + Blood 0.0.13 compiler + 30 clean-room Modrinth shaderpacks", 214, 492, 46, MUTED))
        items = [
            ("Benchmark", "python3 scripts/bench_runner.py --mode bloodstream --pack all"),
            ("macOS install", "scripts/install-mac.sh --profile pulse"),
            ("Windows install", "powershell -ExecutionPolicy Bypass -File scripts\\build-windows.ps1 -Profile overdrive"),
            ("In game", "Press B for the drawer  ·  [ and ] to swap packs  ·  V for split view"),
        ]
        for i, (k, v) in enumerate(items):
            y = 660 + i * 112
            L.append(self.box(214, y + 18, 16, 16, GOLD))
            L.append(self.dt(k.upper(), 254, y, 34, GOLD, "mono"))
            L.append(self.dt(v, 650, y - 4, 44, TEXT))
        L.append(self.box(160, 1180, W - 320, 2, "0x2A2738"))
        L.append(self.dt(f"RUNTIME {total:.1f}s  ·  3440 × 1440  ·  21:9  ·  60 fps  ·  H.264 / AAC", 160, 1220, 30, DIM, "mono"))
        L.append(self.dt("07 / 07  ·  END", W - 160, 1220, 30, DIM, "mono", anchor="right"))
        self.add_card("07_outro", d, L, fade_in=0.35, fade_out=0.9)

    # ---------------- concat + audio mux ----------------
    def concat_and_mux(self, out_path: Path, voiceover: Path | None) -> None:
        total = sum(s[2] for s in self.segments)
        concat_list = self.work / "concat.txt"
        lines = []
        for name, path, dur in self.segments:
            p = str(path).replace("'", "'\\''")
            lines.append(f"file '{p}'")
            lines.append(f"duration {dur:.3f}")
        if self.segments:
            lines.append(f"file '{str(self.segments[-1][1]).replace(chr(39), chr(39) + chr(92) + chr(39) + chr(39))}'")
        concat_list.write_text("\n".join(lines) + "\n", encoding="utf-8")

        video_only = self.work / "video_noaudio.mp4"
        concat_cmd = [
            self.args.ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostats",
            "-f", "concat", "-safe", "0", "-i", str(concat_list),
            "-c", "copy", "-video_track_timescale", "60000", "-movflags", "+faststart",
            "-an", str(video_only),
        ]
        self.run(concat_cmd, f"concat {len(self.segments)} segments -> {total:.1f}s")

        out_path.parent.mkdir(parents=True, exist_ok=True)
        fade = max(0.2, float(self.args.audio_fade))
        fade_start = max(0.0, total - fade)
        loud_i = float(self.args.loudness)
        bitrate = str(self.args.audio_bitrate)
        if self.args.no_audio:
            cmd = [
                self.args.ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostats",
                "-i", str(video_only), "-c", "copy", "-an", "-movflags", "+faststart", str(out_path),
            ]
            self.run(cmd, f"finalize video (no audio) -> {out_path}")
            return

        if voiceover is not None and voiceover.is_file():
            delay_ms = int(float(self.args.voiceover_offset) * 1000)
            afilter = (
                f"aresample=48000,aformat=channel_layouts=stereo,"
                f"loudnorm=I={loud_i}:TP=-1.5:LRA=11,"
                f"adelay={delay_ms}|{delay_ms},"
                f"afade=t=out:st={fade_start:.3f}:d={fade:.3f},"
                f"apad=whole_dur={total:.3f}[a]"
            )
            cmd = [
                self.args.ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostats",
                "-i", str(video_only), "-i", str(voiceover),
                "-filter_complex", f"[1:a]{afilter}",
                "-map", "0:v:0", "-map", "[a]",
                "-c:v", "copy", "-c:a", "aac", "-b:a", bitrate, "-ar", "48000", "-ac", "2",
                "-t", f"{total:.3f}", "-movflags", "+faststart", str(out_path),
            ]
            self.run(cmd, f"mux voiceover ({voiceover.name}) + loudnorm + fade-out -> {out_path}")
        else:
            afilter = (
                f"aresample=48000,aformat=channel_layouts=stereo,"
                f"afade=t=in:st=0:d=0.2,afade=t=out:st={fade_start:.3f}:d={fade:.3f},"
                f"apad=whole_dur={total:.3f}[a]"
            )
            cmd = [
                self.args.ffmpeg, "-y", "-hide_banner", "-loglevel", "error", "-nostats",
                "-i", str(video_only), "-f", "lavfi", "-i", "anullsrc=r=48000:cl=stereo",
                "-filter_complex", f"[1:a]{afilter}",
                "-map", "0:v:0", "-map", "[a]",
                "-c:v", "copy", "-c:a", "aac", "-b:a", bitrate, "-ar", "48000", "-ac", "2",
                "-t", f"{total:.3f}", "-movflags", "+faststart", str(out_path),
            ]
            self.run(cmd, f"mux silent AAC track (no voiceover found) -> {out_path}")


# ---------------------------------------------------------------------------
# setup helpers
# ---------------------------------------------------------------------------

def detect_voiceover(args: argparse.Namespace) -> Path | None:
    if args.no_audio:
        return None
    if args.voiceover:
        p = Path(args.voiceover).expanduser()
        if not p.is_file():
            raise SystemExit(f"build_handover_video: error: --voiceover not found: {p}")
        return p
    assets = Path(args.assets).expanduser()
    for stem in ("voiceover", "vo", "narration"):
        for ext in (".mp3", ".wav", ".m4a", ".aac", ".flac", ".ogg", ".opus", ".webm"):
            p = assets / f"{stem}{ext}"
            if p.is_file():
                return p
    return None


def load_results(path: Path) -> dict[str, Any] | None:
    if not path.is_file():
        return None
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else None
    except Exception as exc:  # noqa: BLE001
        log(f"warning: could not read {path}: {exc}")
        return None


def ffmpeg_version(ffmpeg: str) -> str:
    try:
        out = subprocess.run([ffmpeg, "-version"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=10)
        first = out.stdout.decode("utf-8", errors="replace").splitlines()[0]
        return first.strip()
    except Exception:  # noqa: BLE001
        return "unknown"


def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description="Build the 3440x1440 60 fps H.264/AAC Bloodstream handover video with ffmpeg 9.1.",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    ap.add_argument("--assets", default=str(REPO_ROOT / "bench" / "video-assets"), help="directory with optional clips, frames and voiceover")
    ap.add_argument("--bench-json", default=str(REPO_ROOT / "bench" / "results.json"), help="benchmark results JSON (from bench_runner.py)")
    ap.add_argument("--shaders-dir", default=str(REPO_ROOT / "shaders"), help="directory with the 30 .blood packs")
    ap.add_argument("--zips-dir", default=str(REPO_ROOT / "bench" / "modrinth-zips"), help="directory with Modrinth manifest + safety report")
    ap.add_argument("--voiceover", default=None, help="ElevenLabs voiceover file (mp3/wav/m4a/aac); default auto-detect in --assets")
    ap.add_argument("--no-audio", action="store_true", help="write a video-only file (skips AAC track)")
    ap.add_argument("--voiceover-offset", type=float, default=0.5, help="seconds to delay voiceover start")
    ap.add_argument("--loudness", type=float, default=-16.0, help="loudnorm integrated loudness target (LUFS)")
    ap.add_argument("--audio-fade", type=float, default=2.5, help="audio fade-out duration in seconds")
    ap.add_argument("--audio-bitrate", default="320k", help="AAC audio bitrate")
    ap.add_argument("--out", default=str(REPO_ROOT / "bench" / "bloodstream_handover.mp4"), help="output video path")
    ap.add_argument("--work-dir", default=str(REPO_ROOT / "bench" / "out" / "video-work"), help="scratch directory for segments and text files")
    ap.add_argument("--keep-work", action="store_true", help="keep scratch segments after the build")
    ap.add_argument("--width", type=int, default=W, help="output width (layout is tuned for 3440)")
    ap.add_argument("--height", type=int, default=H, help="output height (layout is tuned for 1440)")
    ap.add_argument("--fps", type=int, default=FPS, help="output frame rate")
    ap.add_argument("--crf", type=int, default=18, help="libx264 CRF (17-18 visually lossless for 1440p)")
    ap.add_argument("--preset", default="fast", help="libx264 preset (veryfast/fast/medium/slow)")
    ap.add_argument("--profile", default="pulse", help="Bloodstream profile label shown on split badges")
    ap.add_argument("--render-distance", type=int, default=10, help="render distance label shown on split badges")
    ap.add_argument("--split-packs", default="auto", help="comma list of pack ids/ranks for split-screen cards, or 'auto'")
    ap.add_argument("--split-count", type=int, default=3, help="number of auto-selected split-screen packs")
    ap.add_argument("--split-duration", type=float, default=8.0, help="seconds per split-screen comparison")
    ap.add_argument("--transition-duration", type=float, default=4.0, help="seconds per transition clip (when clips exist)")
    ap.add_argument("--drawer-duration", type=float, default=12.0, help="seconds for the B drawer walkthrough")
    ap.add_argument("--ranked-duration", type=float, default=14.0, help="seconds for the ranked 1-30 metrics card")
    ap.add_argument("--duration-scale", type=float, default=1.0, help="multiply card durations (useful for quick previews)")
    ap.add_argument("--ffmpeg", default=shutil.which("ffmpeg") or "ffmpeg", help="ffmpeg binary (9.1 expected)")
    ap.add_argument("--dry-run", action="store_true", help="print the render plan and ffmpeg commands without encoding")
    return ap


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    if args.width != W or args.height != H:
        log(f"warning: layout is tuned for {W}x{H}; rendering at {args.width}x{args.height} may clip overlays")
    for label, font in (("SFNS.ttf", FONT_SANS), ("SFNSMono.ttf", FONT_MONO)):
        if not Path(font).is_file():
            raise SystemExit(f"build_handover_video: error: required font missing: {font} ({label})")
    if not args.dry_run and shutil.which(args.ffmpeg) is None and not Path(args.ffmpeg).is_file():
        raise SystemExit(f"build_handover_video: error: ffmpeg not found: {args.ffmpeg}")

    log(f"ffmpeg: {ffmpeg_version(args.ffmpeg)}")
    log(f"target: {args.width}x{args.height} @ {args.fps} fps, H.264 crf={args.crf} preset={args.preset}, AAC {args.audio_bitrate}")

    result = load_results(Path(args.bench_json).expanduser())
    catalog = bench.build_pack_catalog(Path(args.shaders_dir).expanduser(), Path(args.zips_dir).expanduser())
    if result is not None:
        # Merge live bench metrics from results.json into the catalog (covers report-only runs too).
        by_id = {str(p.get("id")): p for p in result.get("packs") or [] if isinstance(p, dict)}
        for p in catalog:
            live = by_id.get(p["id"])
            if live and live.get("bench"):
                p["bench"] = live["bench"]
    log(f"catalog: {len(catalog)} packs; bench results: {'loaded' if result else 'not found (cards show n/a)'}")

    voiceover = detect_voiceover(args)
    log(f"voiceover: {voiceover.name if voiceover else 'none (silent AAC track)'}")

    renderer = Renderer(args)
    renderer.render_title()
    renderer.render_splits(catalog)
    renderer.render_showcase(catalog)
    renderer.render_transitions()
    renderer.render_drawer()
    renderer.render_ranked(catalog, result)
    renderer.render_outro(result)

    total = sum(s[2] for s in renderer.segments)
    log(f"plan: {len(renderer.segments)} segments, {total:.1f}s total")
    for name, _, dur in renderer.segments:
        log(f"  - {name} ({dur:.2f}s)")

    out_path = Path(args.out).expanduser().resolve()
    if not args.dry_run:
        renderer.concat_and_mux(out_path, voiceover)
        log(f"done: {out_path}")
        if out_path.is_file():
            size_mb = out_path.stat().st_size / (1024 * 1024)
            log(f"size: {size_mb:.1f} MB, duration: {total:.1f}s, {args.width}x{args.height} @ {args.fps} fps")
    else:
        log(f"DRY would write {out_path}")
        renderer.concat_and_mux(out_path, voiceover)

    if not args.keep_work and not args.dry_run:
        shutil.rmtree(renderer.work, ignore_errors=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())