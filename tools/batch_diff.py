#!/usr/bin/env python3
"""Batch pixel-diff harness for Bloodstream v2 vs Iris reference screenshots.

Python 3 stdlib only (plus external tools/pixel_diff and ffmpeg).

Usage:
  batch_diff.py --ref-dir <iris-shots> --test-dir <bs-shots> --out-dir <diffs>
                [--heatmaps] [--pixel-diff PATH] [--ffmpeg PATH]
                [--allow-errors] [--no-triptych]

For every matching shaderpack screenshot pair (matched by exact filename,
normalised stem, or unambiguous prefix / rank prefix), it:
  1. runs tools/pixel_diff <ref.png> <test.png> --json <out>/<pack>.json
     [--heatmap <out>/<pack>.heatmap.png] --label <pack>
  2. renders a 3-panel triptych PNG via ffmpeg:
       Iris Reference | Bloodstream v2 | 3x Diff Heatmap
     -> <out>/<pack>.triptych.png
  3. writes <out>/diff-summary.json (packs sorted by rank, each with its SSIM
     order; plus a leaderboard sorted by SSIM) and <out>/DIFF_REPORT.md with
     leaderboards sorted by SSIM and by pack rank.

--heatmaps keeps the standalone <pack>.heatmap.png files (otherwise the
heatmap is a temp file used only for the triptych and deleted afterwards).
"""

from __future__ import annotations

import argparse
import datetime as _dt
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

IMAGE_EXTS = {".png", ".jpg", ".jpeg", ".webp", ".bmp", ".tif", ".tiff"}
REGION_NAMES = ("all", "sky", "mid_water", "terrain")
PANEL_LABELS = ("Iris Reference", "Bloodstream v2", "3x Diff Heatmap")
SEP_COLOR = "0x2A3340"
TEXT_COLOR = "0xE6EDF3"

FONT_CANDIDATES = (
    "/System/Library/Fonts/Supplemental/Arial.ttf",
    "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
    "/System/Library/Fonts/SFNSMono.ttf",
    "/System/Library/Fonts/Helvetica.ttc",
    "/Library/Fonts/Arial.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
)


# ---------------------------------------------------------------------------
# Paths and catalog
# ---------------------------------------------------------------------------

def script_dir() -> Path:
    return Path(__file__).resolve().parent


def find_default_pixel_diff() -> str:
    candidates = [
        script_dir() / "pixel_diff",
        Path("/Users/hona/repos/blood-shaders/tools/pixel_diff"),
    ]
    for cand in candidates:
        if cand.is_file() and os.access(str(cand), os.X_OK):
            return str(cand)
    found = shutil.which("pixel_diff")
    return found or str(candidates[0])


def norm_alpha(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", text.lower())


def norm_path_key(rel_stem: str) -> str:
    return re.sub(r"[^a-z0-9]+", "", rel_stem.lower().replace("\\", "/"))


def load_catalog():
    """Best-effort load of docs/specs/modrinth-top30.json for rank/slug lookup."""
    cands = [
        script_dir().parent / "docs" / "specs" / "modrinth-top30.json",
        Path("/Users/hona/repos/blood-shaders/docs/specs/modrinth-top30.json"),
    ]
    for cand in cands:
        try:
            data = json.loads(cand.read_text(encoding="utf-8"))
        except Exception:
            continue
        if isinstance(data, dict):
            data = data.get("packs") or data.get("items") or []
        if not isinstance(data, list):
            continue
        entries = []
        for item in data:
            if not isinstance(item, dict):
                continue
            rank = item.get("rank")
            slug = item.get("slug") or item.get("id") or ""
            title = item.get("title") or item.get("name") or ""
            try:
                rank = int(rank) if rank is not None else None
            except (TypeError, ValueError):
                rank = None
            entries.append({
                "rank": rank,
                "slug": str(slug),
                "title": str(title),
                "norm_slug": norm_alpha(str(slug)),
                "norm_title": norm_alpha(str(title)),
            })
        if entries:
            return entries
    return []


# ---------------------------------------------------------------------------
# Matching / ranking
# ---------------------------------------------------------------------------

def rank_prefix(stem: str):
    m = re.match(r"^\s*(?:rank[\s_-]*)?(\d{1,3})(?=[\s_\-.])", stem, flags=re.I)
    if not m:
        m = re.match(r"^\s*(\d{1,3})_", stem)
    return int(m.group(1)) if m else None


def strip_rank_prefix(stem: str) -> str:
    stripped = re.sub(r"^\s*(?:rank[\s_-]*)?\d{1,3}[\s_\-.]+", "", stem, flags=re.I)
    return stripped or stem


def list_images(root: Path, exclude_dir: Path | None = None):
    if not root.is_dir():
        raise SystemExit("error: directory not found: %s" % root)
    out = []
    excl = exclude_dir.resolve() if exclude_dir else None
    for p in sorted(root.rglob("*")):
        if not p.is_file() or p.suffix.lower() not in IMAGE_EXTS:
            continue
        if p.name.startswith("."):
            continue
        if excl:
            try:
                p.resolve().relative_to(excl)
                continue  # skip files inside --out-dir (e.g. triptychs)
            except ValueError:
                pass
        out.append(p)
    return out


def match_pairs(ref_files, test_files):
    """Return (pairs, unmatched_ref, unmatched_test, warnings).

    pairs: list of (ref_path, test_path, match_reason)
    """
    used = set()
    pairs = []
    unmatched_ref = []
    warnings = []
    match_reasons = {}

    for ref_path in sorted(ref_files, key=lambda p: p.name.lower()):
        r_stem = ref_path.stem
        r_norm = norm_alpha(r_stem)
        r_norm_rel = norm_alpha(str(ref_path.parent.name) + "_" + r_stem)
        r_rank = rank_prefix(r_stem)
        tests = [t for t in test_files if str(t) not in used]

        cands, how = [], ""
        # 1. exact (case-insensitive) full filename
        cands = [t for t in tests if t.name.lower() == ref_path.name.lower()]
        how = "exact filename"
        # 2. exact (case-insensitive) stem
        if not cands:
            cands = [t for t in tests if t.stem.lower() == r_stem.lower()]
            how = "exact stem"
        # 3. normalised stem
        if not cands:
            cands = [t for t in tests if norm_alpha(t.stem) == r_norm]
            how = "normalised stem"
        # 3b. normalised parent-dir + stem (nested layouts)
        if not cands:
            cands = [t for t in tests
                     if norm_alpha(t.parent.name + "_" + t.stem) == r_norm_rel]
            how = "normalised path"
        # 4. unambiguous prefix on normalised stems (e.g. pack_noon vs pack)
        if not cands and len(r_norm) >= 4:
            pref = []
            for t in tests:
                t_norm = norm_alpha(t.stem)
                if len(t_norm) >= 4 and (t_norm.startswith(r_norm) or r_norm.startswith(t_norm)):
                    pref.append(t)
            if len(pref) == 1:
                cands = pref
                how = "normalised prefix"
        # 5. rank-prefix match if unambiguous
        if not cands and r_rank is not None:
            rank_c = [t for t in tests if rank_prefix(t.stem) == r_rank]
            if len(rank_c) == 1:
                cands = rank_c
                how = "rank prefix"

        if len(cands) == 1:
            chosen = cands[0]
            used.add(str(chosen))
            pairs.append((ref_path, chosen, how))
            match_reasons[str(ref_path)] = how
        elif len(cands) > 1:
            warnings.append("ambiguous match for %s (%d candidates) - skipped" % (
                ref_path.name, len(cands)))
            unmatched_ref.append(ref_path)
        else:
            unmatched_ref.append(ref_path)

    unmatched_test = [t for t in test_files if str(t) not in used]
    return pairs, unmatched_ref, unmatched_test, warnings


def resolve_catalog(stem: str, catalog):
    """Return catalog entry matching stem (slug/title), or None."""
    n = norm_alpha(stem)
    n_stripped = norm_alpha(strip_rank_prefix(stem))
    if not n:
        return None
    for entry in catalog:
        for cand in (n, n_stripped):
            if not cand:
                continue
            if entry["norm_slug"] and (cand == entry["norm_slug"] or entry["norm_slug"] in cand):
                return entry
            if entry["norm_title"] and len(entry["norm_title"]) >= 4 and entry["norm_title"] in cand:
                return entry
    return None


def resolve_rank_and_slug(ref_path: Path, test_path: Path, catalog):
    stem = ref_path.stem
    rank = rank_prefix(stem)
    if rank is None:
        rank = rank_prefix(test_path.stem)
    entry = resolve_catalog(stem, catalog) or resolve_catalog(test_path.stem, catalog)
    slug = None
    title = None
    if entry:
        slug = entry["slug"] or None
        title = entry["title"] or None
        if rank is None and entry["rank"] is not None:
            rank = entry["rank"]
    if slug is None:
        slug = strip_rank_prefix(stem).strip() or stem
    return rank, slug, title


def safe_stem(stem: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9._-]+", "_", stem).strip("._-")
    return cleaned or "pack"


def display_pack_name(stem: str) -> str:
    s = strip_rank_prefix(stem)
    s = re.sub(r"[_\s]+", " ", s).strip()
    return s or stem


# ---------------------------------------------------------------------------
# External tools
# ---------------------------------------------------------------------------

def run_pixel_diff(pixel_diff: str, ref_img: Path, test_img: Path, json_path: Path,
                   heat_path: Path | None, label: str):
    cmd = [
        pixel_diff, str(ref_img), str(test_img),
        "--json", str(json_path), "--label", label,
    ]
    if heat_path is not None:
        cmd += ["--heatmap", str(heat_path)]
    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        err = (proc.stderr or proc.stdout or "").strip().splitlines()
        msg = err[-1] if err else "exit %d" % proc.returncode
        raise RuntimeError("pixel_diff failed (%d): %s" % (proc.returncode, msg))
    try:
        data = json.loads(json_path.read_text(encoding="utf-8"))
    except Exception as exc:
        raise RuntimeError("cannot parse pixel_diff JSON: %s" % exc)
    for region in REGION_NAMES:
        if not isinstance(data.get(region), dict):
            raise RuntimeError("pixel_diff JSON missing region '%s'" % region)
    return data


def pick_font():
    for p in FONT_CANDIDATES:
        if os.path.isfile(p):
            return p
    return None


def sanitize_drawtext(text: str) -> str:
    # Keep drawtext filter syntax safe: no quotes, colons, backslashes, %, commas.
    cleaned = re.sub(r"[^A-Za-z0-9 .,_+=/|#()\-]", " ", text)
    cleaned = re.sub(r"\s+", " ", cleaned).strip()
    return cleaned[:140]


def build_triptych(ffmpeg: str, ref_img: Path, test_img: Path, heat_img: Path,
                   out_img: Path, width: int, height: int, header_text: str, font: str | None):
    """Render 3-panel triptych. Returns (ok, mode, error_message)."""
    w = max(2, int(width))
    h = max(2, int(height))
    sep = 4
    header = max(30, min(56, int(h * 0.06)))
    label_fs = max(14, min(28, int(h * 0.032)))
    header_fs = max(14, min(26, int(header * 0.48)))
    label_y = h + header - label_fs - 22
    panel_w = w + sep
    total_h = h + header

    base_scale = (
        "scale=%d:%d:force_original_aspect_ratio=decrease,"
        "pad=%d:%d:(ow-iw)/2:(oh-ih)/2:color=black,format=rgb24"
    ) % (w, h, w, h)

    def run(use_text: bool):
        parts = []
        for idx, src in enumerate((ref_img, test_img, heat_img)):
            chain = "[%d:v]%s,pad=%d:%d:0:%d:color=%s" % (
                idx, base_scale, panel_w, total_h, header, SEP_COLOR)
            if use_text and font:
                font_esc = font.replace("'", "\\'")
                if idx == 0:
                    hdr = sanitize_drawtext(header_text)
                    chain += (
                        ",drawtext=fontfile='%s':text='%s':x=14:y=(%d-text_h)/2:"
                        "fontsize=%d:fontcolor=%s"
                    ) % (font_esc, hdr, header, header_fs, TEXT_COLOR)
                lbl = sanitize_drawtext(PANEL_LABELS[idx])
                chain += (
                    ",drawtext=fontfile='%s':text='%s':x=(w-text_w)/2:y=%d:"
                    "fontsize=%d:fontcolor=%s:box=1:boxcolor=black@0.62:boxborderw=10"
                ) % (font_esc, lbl, label_y, label_fs, TEXT_COLOR)
            chain += "[p%d]" % idx
            parts.append(chain)
        graph = ";".join(parts) + ";[p0][p1][p2]hstack=inputs=3[out]"
        cmd = [
            ffmpeg, "-y", "-hide_banner", "-loglevel", "error",
            "-i", str(ref_img), "-i", str(test_img), "-i", str(heat_img),
            "-filter_complex", graph, "-map", "[out]",
            "-frames:v", "1", "-update", "1", str(out_img),
        ]
        proc = subprocess.run(cmd, capture_output=True, text=True)
        if proc.returncode == 0 and out_img.is_file() and out_img.stat().st_size > 0:
            return True, None
        err_lines = (proc.stderr or proc.stdout or "").strip().splitlines()
        return False, (err_lines[-1] if err_lines else "ffmpeg exit %d" % proc.returncode)

    attempts = [True, False] if font else [False]
    last_err = None
    for use_text in attempts:
        if out_img.exists():
            try:
                out_img.unlink()
            except OSError:
                pass
        ok, err = run(use_text)
        if ok:
            return True, ("labeled" if use_text else "plain"), None
        last_err = err
    return False, "none", last_err


# ---------------------------------------------------------------------------
# Report generation
# ---------------------------------------------------------------------------

def fmt_num(v, spec=".4f", dash="-"):
    if v is None:
        return dash
    try:
        if isinstance(v, float) and v != v:  # NaN
            return dash
        return format(v, spec)
    except (TypeError, ValueError):
        return dash


def build_report(summary):
    packs = summary["packs"]
    ok_packs = [p for p in packs if p["status"] == "ok"]
    leaderboard = summary["leaderboard"]
    avgs = summary["averages"]
    L = []
    L.append("# Bloodstream v2 — Iris vs Bloodstream v2 Diff Report")
    L.append("")
    L.append("- Generated: %s" % summary["generated_at"])
    L.append("- Iris reference dir: `%s`" % summary["ref_dir"])
    L.append("- Bloodstream v2 test dir: `%s`" % summary["test_dir"])
    L.append("- Output dir: `%s`" % summary["out_dir"])
    L.append("- Matched pairs: **%d** (ok: %d, failed: %d), unmatched ref: %d, unmatched test: %d" % (
        summary["matched"], len(ok_packs), summary["failed"],
        len(summary["unmatched_ref"]), len(summary["unmatched_test"])))
    L.append("")

    L.append("## Summary")
    L.append("")
    if leaderboard:
        best = leaderboard[0]
        worst = leaderboard[-1]
        L.append("| Metric | Average | Best | Worst |")
        L.append("|---|---:|---:|---:|")
        for key, label, spec in (
            ("ssim", "SSIM", ".4f"),
            ("mae", "MAE", ".2f"),
            ("rmse", "RMSE", ".2f"),
            ("psnr", "PSNR (dB)", ".2f"),
        ):
            L.append("| %s | %s | %s (%s) | %s (%s) |" % (
                label,
                fmt_num(avgs.get(key), spec),
                fmt_num(best.get(key), spec), best["pack"],
                fmt_num(worst.get(key), spec), worst["pack"],
            ))
    else:
        L.append("_No successful comparisons._")
    L.append("")

    L.append("## Leaderboard — sorted by SSIM (best first)")
    L.append("")
    if leaderboard:
        L.append("| SSIM # | Rank | Shaderpack | SSIM | MAE | RMSE | PSNR | dLuma | dSat | dCyan pp | Sky SSIM | Water SSIM | Terrain SSIM | Diff JSON | Triptych |")
        L.append("|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---|")
        for p in leaderboard:
            triptych_cell = "[PNG](%s)" % p["triptych"] if p.get("triptych") else "—"
            diff_cell = "[JSON](%s)" % p["json"] if p.get("json") else "—"
            regions = p.get("regions") or {}
            L.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
                p.get("ssim_rank", "—"),
                p.get("rank") if p.get("rank") is not None else "—",
                p.get("pack", "?"),
                fmt_num(p.get("ssim")),
                fmt_num(p.get("mae"), ".2f"),
                fmt_num(p.get("rmse"), ".2f"),
                fmt_num(p.get("psnr"), ".2f"),
                fmt_num(p.get("dLuma"), "+.1f"),
                fmt_num(p.get("deltaSat"), "+.3f"),
                fmt_num(p.get("deltaCyanPct"), "+.2f"),
                fmt_num((regions.get("sky") or {}).get("ssim")),
                fmt_num((regions.get("mid_water") or {}).get("ssim")),
                fmt_num((regions.get("terrain") or {}).get("ssim")),
                diff_cell, triptych_cell,
            ))
    else:
        L.append("_No successful comparisons._")
    L.append("")

    L.append("## By Pack Rank")
    L.append("")
    if packs:
        L.append("| Rank | Shaderpack | SSIM | SSIM # | MAE | PSNR | dLuma | Status |")
        L.append("|---:|---|---:|---:|---:|---:|---:|---|")
        for p in packs:
            status = p["status"]
            if p["status"] != "ok" and p.get("error"):
                status = "error: %s" % str(p["error"]).replace("|", "/")[:90]
            L.append("| %s | %s | %s | %s | %s | %s | %s | %s |" % (
                p.get("rank") if p.get("rank") is not None else "—",
                p.get("pack", "?"),
                fmt_num(p.get("ssim")),
                p.get("ssim_rank", "—") if p.get("ssim_rank") is not None else "—",
                fmt_num(p.get("mae"), ".2f"),
                fmt_num(p.get("psnr"), ".2f"),
                fmt_num(p.get("dLuma"), "+.1f"),
                status,
            ))
    else:
        L.append("_No pairs processed._")
    L.append("")

    L.append("## Region Breakdown (by pack rank)")
    L.append("")
    if packs:
        L.append("| Rank | Shaderpack | All SSIM/MAE | Sky SSIM/MAE | Mid-water SSIM/MAE | Terrain SSIM/MAE |")
        L.append("|---:|---|---|---|---|---|")
        for p in packs:
            regions = p.get("regions") or {}

            def rc(name):
                r = regions.get(name) or {}
                if not r:
                    return "—"
                return "%s / %s" % (fmt_num(r.get("ssim")), fmt_num(r.get("mae"), ".2f"))
            L.append("| %s | %s | %s | %s | %s | %s |" % (
                p.get("rank") if p.get("rank") is not None else "—",
                p.get("pack", "?"),
                rc("all"), rc("sky"), rc("mid_water"), rc("terrain"),
            ))
    L.append("")

    if summary["unmatched_ref"] or summary["unmatched_test"]:
        L.append("## Unmatched Screenshots")
        L.append("")
        if summary["unmatched_ref"]:
            L.append("Reference-only (no Bloodstream v2 counterpart):")
            for name in summary["unmatched_ref"]:
                L.append("- `%s`" % name)
            L.append("")
        if summary["unmatched_test"]:
            L.append("Test-only (no Iris reference counterpart):")
            for name in summary["unmatched_test"]:
                L.append("- `%s`" % name)
            L.append("")

    if summary.get("warnings"):
        L.append("## Warnings")
        L.append("")
        for w in summary["warnings"]:
            L.append("- %s" % w)
        L.append("")

    if leaderboard:
        worst = leaderboard[-1]
        L.append("## Next Step")
        L.append("")
        L.append("Worst SSIM: **%s** (%s). Calibrate its pack with:" % (
            worst["pack"], fmt_num(worst.get("ssim"))))
        L.append("")
        L.append("```sh")
        L.append("python3 tools/calibrate_pack.py %s <pack.blood> --out <pack.blood> --strength 0.55" % (
            worst.get("json") or ("%s.json" % worst["pack"])))
        L.append("```")
        L.append("")

    return "\n".join(L)


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="batch_diff.py",
        description="Run tools/pixel_diff over matching Iris-reference and Bloodstream v2 screenshots, build triptychs, and write diff-summary.json + DIFF_REPORT.md.",
    )
    parser.add_argument("--ref-dir", required=True, help="directory with Iris reference screenshots")
    parser.add_argument("--test-dir", required=True, help="directory with Bloodstream v2 screenshots")
    parser.add_argument("--out-dir", required=True, help="directory for per-pack JSON, heatmaps, triptychs, summary, report")
    parser.add_argument("--heatmaps", action="store_true",
                        help="keep standalone <pack>.heatmap.png files alongside triptychs")
    parser.add_argument("--pixel-diff", default=None, help="path to tools/pixel_diff binary (default: adjacent/path)")
    parser.add_argument("--ffmpeg", default=None, help="path to ffmpeg binary (default: from PATH)")
    parser.add_argument("--allow-errors", action="store_true",
                        help="exit 0 even if some pairs fail to process")
    parser.add_argument("--no-triptych", action="store_true", help="skip ffmpeg triptych rendering")
    args = parser.parse_args(argv)

    ref_dir = Path(args.ref_dir).resolve()
    test_dir = Path(args.test_dir).resolve()
    out_dir = Path(args.out_dir).resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    ref_files = list_images(ref_dir, exclude_dir=out_dir)
    test_files = list_images(test_dir, exclude_dir=out_dir)
    if not ref_files:
        raise SystemExit("error: no images found in --ref-dir %s" % ref_dir)
    if not test_files:
        raise SystemExit("error: no images found in --test-dir %s" % test_dir)

    pairs, unmatched_ref, unmatched_test, warnings = match_pairs(ref_files, test_files)

    pixel_diff = args.pixel_diff or find_default_pixel_diff()
    if not (os.path.isfile(pixel_diff) and os.access(pixel_diff, os.X_OK)):
        raise SystemExit("error: pixel_diff binary not found or not executable: %s" % pixel_diff)
    ffmpeg = args.ffmpeg or shutil.which("ffmpeg")
    if ffmpeg is None and not args.no_triptych:
        raise SystemExit("error: ffmpeg not found in PATH (install ffmpeg or pass --no-triptych)")
    font = pick_font()
    catalog = load_catalog()

    entries = []
    used_names = {}
    for ref_img, test_img, how in pairs:
        rank, slug, title = resolve_rank_and_slug(ref_img, test_img, catalog)
        base = safe_stem(ref_img.stem)
        if base in used_names:
            used_names[base] += 1
            base = "%s_%d" % (base, used_names[base])
        else:
            used_names[base] = 1

        json_path = out_dir / ("%s.json" % base)
        if args.heatmaps:
            heat_path = out_dir / ("%s.heatmap.png" % base)
            keep_heat = True
        else:
            heat_path = out_dir / (".%s.heatmap.tmp.png" % base)
            keep_heat = False
        triptych_path = None if args.no_triptych else out_dir / ("%s.triptych.png" % base)

        entry = {
            "pack": ref_img.stem,
            "display_name": display_pack_name(ref_img.stem),
            "slug": slug,
            "title": title,
            "rank": rank,
            "ref_image": str(ref_img),
            "test_image": str(test_img),
            "match": how,
            "json": None,
            "heatmap": None,
            "triptych": None,
            "triptych_labels": None,
            "status": "ok",
            "error": None,
            "ssim": None,
            "ssim_rank": None,
            "mae": None,
            "rmse": None,
            "psnr": None,
            "dR": None, "dG": None, "dB": None, "dLuma": None,
            "refLuma": None, "testLuma": None,
            "refSat": None, "testSat": None, "deltaSat": None,
            "refCyanPct": None, "testCyanPct": None, "deltaCyanPct": None,
            "regions": {},
            "width": None, "height": None,
        }
        try:
            data = run_pixel_diff(pixel_diff, ref_img, test_img, json_path, heat_path, base)
            entry["json"] = json_path.name
            if keep_heat and heat_path.is_file():
                entry["heatmap"] = heat_path.name

            all_r = data["all"]
            entry["ssim"] = float(all_r.get("ssim", 0.0))
            entry["mae"] = float(all_r.get("mae", 0.0))
            entry["rmse"] = float(all_r.get("rmse", 0.0))
            entry["psnr"] = float(all_r.get("psnr", 0.0))
            entry["dR"] = float(all_r.get("dR", 0.0))
            entry["dG"] = float(all_r.get("dG", 0.0))
            entry["dB"] = float(all_r.get("dB", 0.0))
            entry["dLuma"] = float(all_r.get("dLuma", 0.0))
            entry["refLuma"] = float(all_r.get("refLuma", 0.0))
            entry["testLuma"] = float(all_r.get("testLuma", 0.0))
            entry["refSat"] = float(all_r.get("refSat", 0.0))
            entry["testSat"] = float(all_r.get("testSat", 0.0))
            entry["deltaSat"] = entry["testSat"] - entry["refSat"]
            entry["refCyanPct"] = float(all_r.get("refCyanPct", 0.0))
            entry["testCyanPct"] = float(all_r.get("testCyanPct", 0.0))
            entry["deltaCyanPct"] = entry["testCyanPct"] - entry["refCyanPct"]
            entry["width"] = data.get("width")
            entry["height"] = data.get("height")
            for region in REGION_NAMES:
                entry["regions"][region] = {
                    k: data[region].get(k) for k in (
                        "mae", "rmse", "psnr", "ssim",
                        "dR", "dG", "dB", "dLuma",
                        "refLuma", "testLuma", "refSat", "testSat",
                        "refBlackPct", "testBlackPct", "refWhitePct", "testWhitePct",
                        "refCyanPct", "testCyanPct",
                    ) if k in data[region]
                }

            if triptych_path is not None:
                w = data.get("width")
                h = data.get("height")
                if not heat_path.is_file():
                    raise RuntimeError("heatmap was not produced by pixel_diff")
                if not (isinstance(w, int) and isinstance(h, int) and w > 0 and h > 0):
                    raise RuntimeError("invalid width/height in pixel_diff JSON")
                rank_tag = ("#%d " % rank) if rank is not None else ""
                header_text = "%s%s  |  SSIM %.4f  |  MAE %.2f  |  PSNR %.1f dB" % (
                    rank_tag, ref_img.stem, entry["ssim"], entry["mae"], entry["psnr"])
                ok, mode, err = build_triptych(
                    ffmpeg, ref_img, test_img, heat_path, triptych_path,
                    w, h, header_text, font)
                if ok:
                    entry["triptych"] = triptych_path.name
                    entry["triptych_labels"] = mode
                else:
                    raise RuntimeError("triptych ffmpeg failed: %s" % (err or "unknown"))
        except Exception as exc:
            entry["status"] = "error"
            entry["error"] = str(exc)
            if entry["json"] and not json_path.is_file():
                entry["json"] = None
            if entry["triptych"] and not (out_dir / entry["triptych"]).is_file():
                entry["triptych"] = None
        finally:
            if not keep_heat and heat_path.exists() and heat_path.name.startswith("."):
                try:
                    heat_path.unlink()
                except OSError:
                    pass

        entries.append(entry)

    # ----- ranks and sorting -----
    ok_entries = [e for e in entries if e["status"] == "ok" and e["ssim"] is not None]

    def rank_sort_key(e):
        r = e.get("rank")
        return (0, r, e["pack"].lower()) if r is not None else (1, 0, e["pack"].lower())

    entries.sort(key=rank_sort_key)

    by_ssim = sorted(ok_entries, key=lambda e: (-e["ssim"], rank_sort_key(e)))
    for idx, e in enumerate(by_ssim, start=1):
        e["ssim_rank"] = idx

    def metric_avg(key):
        vals = [e[key] for e in ok_entries if isinstance(e.get(key), (int, float))]
        return round(sum(vals) / len(vals), 4) if vals else None

    leaderboard = []
    for e in by_ssim:
        leaderboard.append({
            "ssim_rank": e["ssim_rank"],
            "rank": e["rank"],
            "pack": e["pack"],
            "slug": e["slug"],
            "ssim": e["ssim"],
            "mae": e["mae"],
            "rmse": e["rmse"],
            "psnr": e["psnr"],
            "dLuma": e["dLuma"],
            "deltaSat": e["deltaSat"],
            "deltaCyanPct": e["deltaCyanPct"],
            "regions": e["regions"],
            "json": e["json"],
            "triptych": e["triptych"],
        })

    failed = sum(1 for e in entries if e["status"] != "ok")
    summary = {
        "schema": "bloodstream.v2.batch_diff/1",
        "generated_at": _dt.datetime.now(_dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "ref_dir": str(ref_dir),
        "test_dir": str(test_dir),
        "out_dir": str(out_dir),
        "heatmaps": bool(args.heatmaps),
        "matched": len(pairs),
        "ok": len(ok_entries),
        "failed": failed,
        "unmatched_ref": [str(p.relative_to(ref_dir)) for p in unmatched_ref],
        "unmatched_test": [str(p.relative_to(test_dir)) for p in unmatched_test],
        "warnings": warnings,
        "averages": {
            "ssim": metric_avg("ssim"),
            "mae": metric_avg("mae"),
            "rmse": metric_avg("rmse"),
            "psnr": metric_avg("psnr"),
        },
        "packs": entries,
        "leaderboard": leaderboard,
    }
    summary_path = out_dir / "diff-summary.json"
    summary_path.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    report_path = out_dir / "DIFF_REPORT.md"
    report_path.write_text(build_report(summary) + "\n", encoding="utf-8")

    print("batch_diff: %d matched, %d ok, %d failed, %d ref-only, %d test-only" % (
        len(pairs), len(ok_entries), failed, len(unmatched_ref), len(unmatched_test)))
    if leaderboard:
        top = leaderboard[0]
        worst = leaderboard[-1]
        print("  best  SSIM %.4f  #%s %s" % (
            top["ssim"], top["rank"] if top["rank"] is not None else "?", top["pack"]))
        print("  worst SSIM %.4f  #%s %s" % (
            worst["ssim"], worst["rank"] if worst["rank"] is not None else "?", worst["pack"]))
    for e in entries:
        if e["status"] != "ok":
            print("  ERROR %s: %s" % (e["pack"], e["error"]), file=sys.stderr)
    for w in warnings:
        print("  warning: %s" % w, file=sys.stderr)
    print("  wrote %s" % summary_path)
    print("  wrote %s" % report_path)

    if failed and not args.allow_errors:
        return 1
    if len(pairs) == 0:
        print("error: no matching screenshot pairs found", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
