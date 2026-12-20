#!/usr/bin/env python3
"""Build crisp 1600x520 side-by-side PNGs (Iris | Bloodstream) using ffmpeg.

Converts inputs with format=rgb24 before scaling so PNGs with alpha=0
(such as raw Iris captures) preserve their RGB values instead of turning black.

Usage:
  make_sbs.py <iris.png> <bloodstream.png> <out.png>
              [--left-label Iris] [--right-label Bloodstream]
              [--title TEXT] [--no-labels]
              [--width 1600] [--height 520] [--ffmpeg PATH]
"""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

FONT_CANDIDATES = (
    "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
    "/System/Library/Fonts/Supplemental/Arial.ttf",
    "/System/Library/Fonts/SFNSMono.ttf",
    "/System/Library/Fonts/Helvetica.ttc",
    "/Library/Fonts/Arial.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
)

BG_COLOR = "0x11161D"
DIV_COLOR = "0x2A3340"
TEXT_COLOR = "0xF0F6FC"


def pick_font() -> str | None:
    for path in FONT_CANDIDATES:
        if os.path.isfile(path):
            return path
    return None


def escape_ff_path(path: str) -> str:
    return path.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\\\'")


def write_label_file(tmp_dir: Path, name: str, text: str) -> str:
    clean = text.replace("\r", " ").replace("\n", " ")
    p = tmp_dir / name
    p.write_text(clean, encoding="utf-8")
    return escape_ff_path(str(p))


def build_filter_graph(
    panel_w: int,
    height: int,
    left_label: str,
    right_label: str,
    title: str | None,
    font: str | None,
    tmp_dir: Path | None,
) -> str:
    scale_chain = (
        f"format=rgb24,"
        f"scale={panel_w}:{height}:force_original_aspect_ratio=decrease:"
        f"flags=lanczos+accurate_rnd+full_chroma_int,"
        f"pad={panel_w}:{height}:(ow-iw)/2:(oh-ih)/2:color={BG_COLOR}"
    )

    fontsize = max(13, min(20, int(height * 0.032)))
    title_fs = max(13, min(19, int(height * 0.030)))
    pad_x = 12
    pad_y = 12

    left = f"[0:v]{scale_chain}"
    right = f"[1:v]{scale_chain}"

    if font and tmp_dir is not None:
        font_esc = escape_ff_path(font)
        if left_label:
            tf = write_label_file(tmp_dir, "left.txt", left_label)
            left += (
                f",drawtext=fontfile='{font_esc}':textfile='{tf}':expansion=none:"
                f"x={pad_x}:y=h-text_h-{pad_y}:fontsize={fontsize}:"
                f"fontcolor={TEXT_COLOR}:box=1:boxcolor=black@0.68:boxborderw=6"
            )
        if right_label:
            tf = write_label_file(tmp_dir, "right.txt", right_label)
            right += (
                f",drawtext=fontfile='{font_esc}':textfile='{tf}':expansion=none:"
                f"x={pad_x}:y=h-text_h-{pad_y}:fontsize={fontsize}:"
                f"fontcolor={TEXT_COLOR}:box=1:boxcolor=black@0.68:boxborderw=6"
            )

    left += "[p0]"
    right += "[p1]"

    post = (
        f"[p0][p1]hstack=inputs=2,"
        f"drawbox=x={panel_w - 1}:y=0:w=2:h={height}:color={DIV_COLOR}:t=fill"
    )
    if font and tmp_dir is not None and title:
        font_esc = escape_ff_path(font)
        tf = write_label_file(tmp_dir, "title.txt", title)
        post += (
            f",drawtext=fontfile='{font_esc}':textfile='{tf}':expansion=none:"
            f"x=(w-text_w)/2:y=h-text_h-{pad_y}:fontsize={title_fs}:"
            f"fontcolor={TEXT_COLOR}:box=1:boxcolor=black@0.72:boxborderw=6"
        )
    post += ",format=rgb24[out]"
    return f"{left};{right};{post}"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        prog="make_sbs.py",
        description="Build a crisp 1600x520 side-by-side PNG (Iris | Bloodstream) using ffmpeg.",
    )
    parser.add_argument("left", help="left image path (Iris reference PNG)")
    parser.add_argument("right", help="right image path (Bloodstream test PNG)")
    parser.add_argument("out_pos", nargs="?", default=None, help="output PNG path")
    parser.add_argument("-o", "--out", dest="out_opt", default=None, help="output PNG path")
    parser.add_argument("--left-label", default="Iris", help="label overlay for left panel (default: Iris)")
    parser.add_argument("--right-label", default="Bloodstream", help="label overlay for right panel (default: Bloodstream)")
    parser.add_argument("--title", default=None, help="optional centered bottom title overlay")
    parser.add_argument("--no-labels", action="store_true", help="omit all text labels")
    parser.add_argument("--width", type=int, default=1600, help="total output width (even, default: 1600)")
    parser.add_argument("--height", type=int, default=520, help="total output height (default: 520)")
    parser.add_argument("--ffmpeg", default=None, help="path to ffmpeg binary (default: from PATH)")
    args = parser.parse_args(argv)

    out_str = args.out_opt or args.out_pos
    if not out_str:
        parser.error("output PNG path is required (positional or -o/--out)")

    left_path = Path(args.left)
    right_path = Path(args.right)
    out_path = Path(out_str)

    if not left_path.is_file():
        print(f"error: left image not found: {left_path}", file=sys.stderr)
        return 1
    if not right_path.is_file():
        print(f"error: right image not found: {right_path}", file=sys.stderr)
        return 1
    if args.width < 4 or args.width % 2 != 0 or args.height < 2:
        print(f"error: width must be even >= 4 and height >= 2 (got {args.width}x{args.height})", file=sys.stderr)
        return 2

    ffmpeg = args.ffmpeg or shutil.which("ffmpeg")
    if not ffmpeg:
        print("error: ffmpeg not found in PATH", file=sys.stderr)
        return 1

    out_path.parent.mkdir(parents=True, exist_ok=True)
    panel_w = args.width // 2
    font = None if args.no_labels else pick_font()
    want_labels = (not args.no_labels) and (font is not None)

    attempts = [True, False] if want_labels else [False]
    last_err = ""
    with tempfile.TemporaryDirectory(prefix="make_sbs_") as td:
        tmp_dir = Path(td)
        for with_text in attempts:
            graph = build_filter_graph(
                panel_w=panel_w,
                height=args.height,
                left_label=args.left_label,
                right_label=args.right_label,
                title=args.title,
                font=font if with_text else None,
                tmp_dir=tmp_dir if with_text else None,
            )
            cmd = [
                ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
                "-i", str(left_path),
                "-i", str(right_path),
                "-filter_complex", graph,
                "-map", "[out]",
                "-frames:v", "1",
                "-update", "1",
                "-compression_level", "6",
                str(out_path),
            ]
            proc = subprocess.run(cmd, capture_output=True, text=True)
            if proc.returncode == 0 and out_path.is_file() and out_path.stat().st_size > 0:
                if not with_text and want_labels and last_err:
                    print(f"warning: drawtext unavailable, wrote unlabeled SBS ({last_err})", file=sys.stderr)
                return 0
            lines = (proc.stderr or proc.stdout or "").strip().splitlines()
            last_err = "\n".join(lines) if lines else f"ffmpeg exited {proc.returncode}"

    print(f"error: ffmpeg failed: {last_err}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main())