#!/usr/bin/env python3
"""Bloodstream v2 shaderpack calibrator (Python 3 stdlib only).

Reads a pixel_diff JSON report (tools/pixel_diff), computes bounded,
physically sane adjustments to a .blood pack's @palette hex colors and
@optics scalars, prints a before/after diff table, and optionally writes the
calibrated pack.

Usage:
  calibrate_pack.py <pixel_diff.json> <pack.blood> [--out <pack.blood>]
                    [--strength 0.55] [--tod dawn|noon|sunset|all]
                    [--json <adjustments.json>]

Model
-----
pixel_diff reports deltas as test - ref (Bloodstream v2 minus Iris).
A positive dR means the test render is too red, so @palette colours tied to
that region are darkened in red; a positive dLuma lowers exposure, etc.
Every correction is scaled by --strength (default 0.55) and hard-clamped:

  * @palette channel gain : 1 +/- strength * clamp(dC / testLuma, -0.45, 0.45)
                            linear light, gain clamped to [0.55, 1.60]
  * @palette saturation   : around Rec.709 luma, factor in [0.65, 1.45]
  * @palette cyan nudge   : per-key weight from refCyanPct-testCyanPct, |d| <= 0.22
  * per-channel 8-bit step: bounded to +/-40 levels (never wraps)
  * @optics ranges        : exposure [0.55, 1.90], saturation [0.55, 1.60],
                            contrast [0.80, 1.35], vibrance [0.00, 0.85],
                            water_clarity [0.10, 1.00],
                            water_reflect [0.05, 1.00],
                            fog_density [0.03, 0.95]

Region -> key mapping:
  sky_zenith_{dawn,noon,sunset}, sky_horizon_{dawn,noon,sunset} <- sky (100%)
  fog_day     <- sky 60% / terrain 40%
  fog_sunset  <- sky 70% / terrain 30%
  water_shallow, water_deep <- mid_water 85% / all 15%
  ambient_day, shadow_tint  <- terrain 75% / all 25%

The palette keys absorb the full per-channel residual while @optics takes a
partial share of luma/saturation/contrast error, so a single step at
strength <= 1.0 converges without oscillating. Formatting, comments, key
order, hex case, and decimal precision of the source pack are preserved.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import re
import sys
import tempfile
from pathlib import Path

# ---------------------------------------------------------------------------
# Constants
# ---------------------------------------------------------------------------

DELTA_FIELDS = (
    "dR", "dG", "dB", "dLuma",
    "refLuma", "testLuma", "refSat", "testSat",
    "refCyanPct", "testCyanPct",
    "refBlackPct", "testBlackPct", "refWhitePct", "testWhitePct",
)

# (key, region weights, cyan responsiveness 0..1)
PALETTE_KEYS = (
    ("sky_zenith_dawn",    {"sky": 1.0}, 0.15),
    ("sky_zenith_noon",    {"sky": 1.0}, 0.15),
    ("sky_zenith_sunset",  {"sky": 1.0}, 0.15),
    ("sky_horizon_dawn",   {"sky": 0.85, "all": 0.15}, 0.45),
    ("sky_horizon_noon",   {"sky": 0.85, "all": 0.15}, 0.45),
    ("sky_horizon_sunset", {"sky": 0.85, "all": 0.15}, 0.45),
    ("fog_day",            {"sky": 0.60, "terrain": 0.40}, 0.35),
    ("fog_sunset",         {"sky": 0.70, "terrain": 0.30}, 0.35),
    ("water_shallow",      {"mid_water": 0.85, "all": 0.15}, 1.00),
    ("water_deep",         {"mid_water": 0.85, "all": 0.15}, 0.85),
    ("ambient_day",        {"terrain": 0.75, "all": 0.25}, 0.00),
    ("shadow_tint",        {"terrain": 0.75, "all": 0.25}, 0.00),
)

OPTICS_KEYS = (
    "exposure", "saturation", "contrast", "vibrance",
    "water_clarity", "water_reflect", "fog_density",
)

# Hard bounds (min, max) applied after the strength-scaled step.
OPTICS_BOUNDS = {
    "exposure": (0.55, 1.90),
    "saturation": (0.55, 1.60),
    "contrast": (0.80, 1.35),
    "vibrance": (0.00, 0.85),
    "water_clarity": (0.10, 1.00),
    "water_reflect": (0.05, 1.00),
    "fog_density": (0.03, 0.95),
}

PALETTE_CHANNEL_STEP_BOUND = 40  # max 8-bit change per channel
MAX_STRENGTH = 1.0

BLOCK_OPEN_RE = re.compile(r"^\s*@([A-Za-z_]\w*)\s*\{")
PALETTE_LINE_RE = re.compile(
    r"^(\s*)([A-Za-z_]\w*)(\s*:\s*)(#[0-9a-fA-F]{6})(\s*(?://.*)?)$"
)
OPTICS_LINE_RE = re.compile(
    r"^(\s*)([A-Za-z_]\w*)(\s*:\s*)(-?(?:\d+\.\d*|\.\d+|\d+))(\s*(?://.*)?)$"
)


# ---------------------------------------------------------------------------
# Small helpers
# ---------------------------------------------------------------------------

def clamp(value: float, lo: float, hi: float) -> float:
    return lo if value < lo else hi if value > hi else value


def hex_to_rgb8(hex_color: str):
    body = hex_color[1:]
    return (int(body[0:2], 16), int(body[2:4], 16), int(body[4:6], 16))


def rgb8_to_hex(rgb, lower: bool = True) -> str:
    r, g, b = (int(clamp(int(round(v)), 0, 255)) for v in rgb)
    text = "#%02x%02x%02x" % (r, g, b)
    return text if lower else text.upper()


def srgb_to_linear(c: float) -> float:
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def linear_to_srgb(c: float) -> float:
    c = clamp(c, 0.0, 1.0)
    return 12.92 * c if c <= 0.0031308 else 1.055 * (c ** (1.0 / 2.4)) - 0.055


def luma709(r: float, g: float, b: float) -> float:
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def decimals_of(text: str) -> int:
    if "." not in text:
        return 0
    return len(text.split(".", 1)[1])


# ---------------------------------------------------------------------------
# pixel_diff loading
# ---------------------------------------------------------------------------

def load_diff(path: Path):
    try:
        raw = path.read_text(encoding="utf-8")
        data = json.loads(raw)
    except FileNotFoundError:
        raise SystemExit("error: pixel_diff JSON not found: %s" % path)
    except json.JSONDecodeError as exc:
        raise SystemExit("error: invalid JSON in %s: %s" % (path, exc))
    if not isinstance(data, dict):
        raise SystemExit("error: pixel_diff JSON must be an object: %s" % path)

    def norm_region(obj):
        out = {}
        for k in DELTA_FIELDS:
            v = obj.get(k, 0.0)
            try:
                out[k] = float(v)
            except (TypeError, ValueError):
                raise SystemExit("error: non-numeric %r in region data" % k)
        for k in ("mae", "rmse", "psnr", "ssim"):
            if k in obj:
                try:
                    out[k] = float(obj[k])
                except (TypeError, ValueError):
                    pass
        return out

    warnings = []
    if "all" not in data or not isinstance(data["all"], dict):
        raise SystemExit("error: pixel_diff JSON is missing the 'all' region")
    regions = {"all": norm_region(data["all"])}
    for name in ("sky", "mid_water", "terrain"):
        obj = data.get(name)
        if isinstance(obj, dict):
            regions[name] = norm_region(obj)
        else:
            warnings.append("region %r missing; using 'all' stats" % name)
            regions[name] = dict(regions["all"])
    meta = {
        "label": str(data.get("label", path.stem)),
        "width": data.get("width"),
        "height": data.get("height"),
    }
    return regions, meta, warnings


def weighted_stats(regions, weights):
    total = sum(w for name, w in weights.items() if name in regions and w > 0.0)
    if total <= 0.0:
        regions_all = regions["all"]
        return {k: regions_all[k] for k in DELTA_FIELDS}
    out = {}
    for k in DELTA_FIELDS:
        acc = 0.0
        for name, w in weights.items():
            if w > 0.0 and name in regions:
                acc += w * regions[name][k]
        out[k] = acc / total
    return out


# ---------------------------------------------------------------------------
# Pack parsing / editing
# ---------------------------------------------------------------------------

def read_pack_lines(path: Path):
    # Read raw bytes so CRLF/LF line endings survive untouched (no universal newlines).
    raw = path.read_bytes().decode("utf-8")
    return raw.splitlines(keepends=True)


def split_eol(line: str):
    if line.endswith("\r\n"):
        return line[:-2], "\r\n"
    if line.endswith("\n") or line.endswith("\r"):
        return line[:-1], line[-1]
    return line, ""


def find_blocks(lines):
    """Return {block_name: (open_idx, close_idx)} for @name { ... } blocks."""
    blocks = {}
    plain = [split_eol(l)[0] for l in lines]
    i = 0
    while i < len(plain):
        m = BLOCK_OPEN_RE.match(plain[i])
        if not m:
            i += 1
            continue
        name = m.group(1)
        depth = 0
        j = i
        while j < len(plain):
            code = plain[j].split("//", 1)[0]
            depth += code.count("{") - code.count("}")
            if depth <= 0 and (j > i or "{" in code):
                break
            j += 1
        if j < len(plain) and depth <= 0:
            blocks.setdefault(name, (i, j))
            i = j + 1
        else:
            warnings_note = "unclosed block @%s" % name
            raise SystemExit("error: %s in pack file" % warnings_note)
    return blocks


def scan_pack(lines, blocks):
    """Collect palette and optics key locations.

    Returns (palette, optics) where each is {key: {"line": idx, "old": token,
    "lower": bool, "match": regex_match}}.
    """
    palette = {}
    optics = {}
    if "palette" in blocks:
        lo, hi = blocks["palette"]
        for idx in range(lo + 1, hi):
            content, _eol = split_eol(lines[idx])
            m = PALETTE_LINE_RE.match(content)
            if m and m.group(2) not in palette:
                token = m.group(4)
                palette[m.group(2)] = {
                    "line": idx,
                    "old": token,
                    "lower": token[1:].islower() or not any(c.isupper() for c in token),
                    "match": m,
                }
    if "optics" in blocks:
        lo, hi = blocks["optics"]
        for idx in range(lo + 1, hi):
            content, _eol = split_eol(lines[idx])
            m = OPTICS_LINE_RE.match(content)
            if m and m.group(2) not in optics:
                optics[m.group(2)] = {
                    "line": idx,
                    "old": m.group(4),
                    "match": m,
                }
    return palette, optics


# ---------------------------------------------------------------------------
# Adjustment maths
# ---------------------------------------------------------------------------

def adjust_palette_key(key, old_hex, stats, cyan_weight, strength):
    """Return (new_hex, info dict) for one @palette colour."""
    orig_lower = not any(c.isupper() for c in old_hex[1:])
    r8, g8, b8 = hex_to_rgb8(old_hex)
    lin = [srgb_to_linear(v / 255.0) for v in (r8, g8, b8)]

    dR, dG, dB = stats["dR"], stats["dG"], stats["dB"]
    test_luma = max(stats["testLuma"], 12.0)
    raw_gains = [
        1.0 - strength * clamp(d / test_luma, -0.45, 0.45)
        for d in (dR, dG, dB)
    ]
    gains = [clamp(g, 0.55, 1.60) for g in raw_gains]
    lin2 = [clamp(lin[i] * gains[i], 0.0, 1.0) for i in range(3)]
    rgb = [linear_to_srgb(v) for v in lin2]

    # Saturation correction around Rec.709 luma (display-referred).
    ref_sat = max(stats["refSat"], 0.08)
    d_sat = (stats["testSat"] - stats["refSat"]) / ref_sat
    raw_sat_gain = 1.0 - strength * 0.80 * clamp(d_sat, -0.50, 0.50)
    sat_gain = clamp(raw_sat_gain, 0.65, 1.45)
    y = luma709(rgb[0], rgb[1], rgb[2])
    rgb = [y + (c - y) * sat_gain for c in rgb]

    # Cyan-presence nudge (refCyanPct - testCyanPct, percentage points).
    d_cyan = (stats["refCyanPct"] - stats["testCyanPct"]) / 100.0
    cy = strength * clamp(d_cyan * 2.2, -0.22, 0.22) * cyan_weight
    if cy != 0.0:
        rgb[0] = rgb[0] - 0.45 * cy
        rgb[1] = rgb[1] + 1.00 * cy
        rgb[2] = rgb[2] + 1.00 * cy

    cand = [
        int(round(clamp(rgb[0], 0.0, 1.0) * 255.0)),
        int(round(clamp(rgb[1], 0.0, 1.0) * 255.0)),
        int(round(clamp(rgb[2], 0.0, 1.0) * 255.0)),
    ]
    orig8 = (r8, g8, b8)
    bounded = []
    was_limited = False
    for i in range(3):
        delta = cand[i] - orig8[i]
        if abs(delta) > PALETTE_CHANNEL_STEP_BOUND:
            was_limited = True
            delta = max(-PALETTE_CHANNEL_STEP_BOUND, min(PALETTE_CHANNEL_STEP_BOUND, delta))
        bounded.append(clamp(orig8[i] + delta, 0, 255))

    new_hex = rgb8_to_hex(bounded, lower=orig_lower)
    if new_hex.lower() == old_hex.lower():
        new_hex = old_hex  # preserve exact original token/case if nothing changed

    note_bits = []
    note_bits.append("dR%+.0f dG%+.0f dB%+.0f dLuma%+.0f" % (dR, dG, dB, stats["dLuma"]))
    note_bits.append("dSat%+.2f dCyan%+.1fpp" % (
        stats["testSat"] - stats["refSat"],
        stats["refCyanPct"] - stats["testCyanPct"],
    ))
    if was_limited:
        note_bits.append("bounded")
    info = {
        "before": old_hex,
        "after": new_hex,
        "delta": [bounded[i] - orig8[i] for i in range(3)],
        "changed": new_hex.lower() != old_hex.lower(),
        "gains": [round(g, 4) for g in gains],
        "sat_gain": round(sat_gain, 4),
        "cyan_nudge": round(cy, 4),
        "note": ", ".join(note_bits),
    }
    return new_hex, info


def compute_optics(regions, opt_values, strength):
    """Compute new values for the seven @optics scalars.

    opt_values: {key: (float_value, text)}
    Returns {key: info dict}.
    """
    all_r = regions["all"]
    sky = regions["sky"]
    mw = regions["mid_water"]
    terrain = regions["terrain"]

    ref_luma_all = max(all_r["refLuma"], 12.0)
    results = {}

    def add(key, raw_value, note):
        if key not in opt_values:
            results[key] = {"present": False, "changed": False, "note": "absent from pack"}
            return
        before, text = opt_values[key]
        lo, hi = OPTICS_BOUNDS[key]
        bounded = clamp(raw_value, lo, hi)
        was_limited = abs(bounded - raw_value) > 1e-12
        dec = decimals_of(text)
        if dec == 0:
            fmt_dec = 1
        else:
            fmt_dec = min(dec, 4)
        after_text = ("%." + str(fmt_dec) + "f") % bounded
        if after_text.startswith("-0.") and float(after_text) == 0.0:
            after_text = after_text[1:]
        after_val = float(after_text)
        changed = after_text != text
        if not changed:
            after_text = text
            after_val = before
        full_note = note + (" [clamped]" if was_limited else "")
        results[key] = {
            "present": True,
            "before": before,
            "after": after_val,
            "before_text": text,
            "after_text": after_text,
            "delta": round(after_val - before, 6),
            "changed": changed,
            "clamped": was_limited,
            "note": full_note,
        }

    def before_of(key):
        return opt_values[key][0] if key in opt_values else 0.0

    # exposure: 45% share of overall luma error.
    rel_luma = clamp(all_r["dLuma"] / ref_luma_all, -0.40, 0.40)
    add("exposure",
        before_of("exposure") * (1.0 - strength * 0.45 * rel_luma),
        "all dLuma %+.1f / refLuma %.1f (%+.1f%%)" % (
            all_r["dLuma"], all_r["refLuma"], 100.0 * rel_luma))

    # saturation: 55% share of relative saturation error.
    ref_sat = max(all_r["refSat"], 0.05)
    d_sat_rel = clamp((all_r["testSat"] - all_r["refSat"]) / ref_sat, -0.45, 0.45)
    add("saturation",
        before_of("saturation") * (1.0 - strength * 0.55 * d_sat_rel),
        "all dSat %+.3f (ref %.3f, test %.3f)" % (
            all_r["testSat"] - all_r["refSat"], all_r["refSat"], all_r["testSat"]))

    # vibrance: 35% share of absolute saturation error.
    d_sat_abs = clamp((all_r["testSat"] - all_r["refSat"]) * 1.5, -0.40, 0.40)
    add("vibrance",
        before_of("vibrance") - strength * 0.35 * d_sat_abs,
        "all dSat %+.3f" % (all_r["testSat"] - all_r["refSat"]))

    # contrast: clipping spread + sky-vs-terrain luminance gradient.
    clip_err = ((all_r["testWhitePct"] - all_r["refWhitePct"]) +
                (all_r["testBlackPct"] - all_r["refBlackPct"])) / 100.0
    sky_luma_err = sky["dLuma"] / max(sky["refLuma"], 12.0)
    terrain_luma_err = terrain["dLuma"] / max(terrain["refLuma"], 12.0)
    grad = sky_luma_err - terrain_luma_err
    contrast_err = clamp(0.60 * clip_err + 0.45 * grad, -0.30, 0.30)
    add("contrast",
        before_of("contrast") * (1.0 - strength * contrast_err),
        "clip %+.2f%% grad %+.3f" % (100.0 * clip_err, grad))

    # water_clarity: brighter or less saturated test water -> clearer water.
    mw_luma_rel = clamp(mw["dLuma"] / max(mw["refLuma"], 10.0), -0.50, 0.50)
    mw_sat_deficit = clamp((mw["refSat"] - mw["testSat"]) / max(mw["refSat"], 0.05), -0.50, 0.50)
    clarity_step = strength * 0.25 * (0.65 * mw_luma_rel + 0.35 * mw_sat_deficit)
    add("water_clarity", before_of("water_clarity") + clarity_step,
        "mid_water dLuma %+.1f, sat deficit %+.3f" % (
            mw["dLuma"], mw["refSat"] - mw["testSat"]))

    # water_reflect: water-specific luma error relative to sky error.
    refl_err = clamp(mw_luma_rel - 0.5 * clamp(sky_luma_err, -0.40, 0.40), -0.45, 0.45)
    add("water_reflect",
        before_of("water_reflect") * (1.0 - strength * 0.45 * refl_err),
        "mid_water-vs-sky luma err %+.3f" % refl_err)

    # fog_density: shrinking sky-to-terrain contrast gap means fog is too thick.
    ref_gap = sky["refLuma"] - terrain["refLuma"]
    test_gap = sky["testLuma"] - terrain["testLuma"]
    gap_err = clamp((test_gap - ref_gap) / max(sky["refLuma"], 12.0), -0.50, 0.50)
    add("fog_density",
        before_of("fog_density") * (1.0 + strength * 0.50 * gap_err),
        "sky-terrain gap err %+.1f" % (test_gap - ref_gap))

    return results


# ---------------------------------------------------------------------------
# Reporting
# ---------------------------------------------------------------------------

def fmt_region_row(name, r):
    return "  %-10s %6.2f %6.2f %6.4f %+6.1f %+6.1f %+6.1f %+6.1f %7.3f %7.3f %7.2f %7.2f" % (
        name,
        r.get("mae", 0.0), r.get("rmse", 0.0), r.get("ssim", 0.0),
        r.get("dR", 0.0), r.get("dG", 0.0), r.get("dB", 0.0), r.get("dLuma", 0.0),
        r.get("refSat", 0.0), r.get("testSat", 0.0),
        r.get("refCyanPct", 0.0), r.get("testCyanPct", 0.0),
    )


def build_table(headers, rows, aligns=None):
    """Return list of formatted lines for a simple aligned text table."""
    widths = [len(h) for h in headers]
    for row in rows:
        for i, cell in enumerate(row):
            widths[i] = max(widths[i], len(str(cell)))
    aligns = aligns or ["<"] * len(headers)

    def fmt_row(row):
        cells = []
        for i, cell in enumerate(row):
            spec = "{:" + aligns[i] + str(widths[i]) + "}"
            cells.append(spec.format(str(cell)))
        return "  " + "  ".join(cells).rstrip()

    lines = [fmt_row(headers), "  " + "  ".join("-" * w for w in widths)]
    for row in rows:
        lines.append(fmt_row(row))
    return lines


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main(argv=None):
    parser = argparse.ArgumentParser(
        prog="calibrate_pack.py",
        description="Calibrate a .blood shaderpack's @palette and @optics from a tools/pixel_diff JSON report.",
    )
    parser.add_argument("pixel_diff_json", help="path to pixel_diff JSON output")
    parser.add_argument("pack", help="path to source .blood shaderpack")
    parser.add_argument("--out", default=None, help="write calibrated pack to this path (omit for dry-run)")
    parser.add_argument("--strength", type=float, default=0.55,
                        help="correction strength scale in (0, 1] (default: 0.55)")
    parser.add_argument("--tod", choices=("all", "dawn", "noon", "sunset"), default="all",
                        help="restrict time-of-day palette keys (default: all)")
    parser.add_argument("--json", dest="json_out", default=None,
                        help="optional path to write machine-readable adjustments")
    args = parser.parse_args(argv)

    if not math.isfinite(args.strength) or args.strength <= 0.0 or args.strength > MAX_STRENGTH:
        parser.error("--strength must be in (0, %.1f]" % MAX_STRENGTH)
    strength = float(args.strength)

    diff_path = Path(args.pixel_diff_json)
    pack_path = Path(args.pack)
    if not pack_path.is_file():
        raise SystemExit("error: pack file not found: %s" % pack_path)

    regions, meta, warnings = load_diff(diff_path)
    lines = read_pack_lines(pack_path)
    blocks = find_blocks(lines)
    palette_loc, optics_loc = scan_pack(lines, blocks)

    if "palette" not in blocks and "optics" not in blocks:
        raise SystemExit("error: %s has neither @palette nor @optics block" % pack_path)

    for w in warnings:
        print("warning: %s" % w, file=sys.stderr)

    # ----- palette adjustments -----
    palette_results = []
    edits = {}  # line_idx -> new content (without EOL)
    changed_count = 0
    for key, weights, cyan_weight in PALETTE_KEYS:
        loc = palette_loc.get(key)
        if loc is None:
            palette_results.append({
                "key": key, "present": False, "changed": False,
                "before": None, "after": None, "delta": [0, 0, 0],
                "note": "absent from @palette",
            })
            continue
        if args.tod != "all" and not key.endswith("_" + args.tod):
            palette_results.append({
                "key": key, "present": True, "changed": False,
                "before": loc["old"], "after": loc["old"], "delta": [0, 0, 0],
                "note": "skipped (--tod %s)" % args.tod,
            })
            continue
        stats = weighted_stats(regions, weights)
        new_hex, info = adjust_palette_key(key, loc["old"], stats, cyan_weight, strength)
        info.update({"key": key, "present": True})
        palette_results.append(info)
        if info["changed"]:
            changed_count += 1
            m = loc["match"]
            content, _eol = split_eol(lines[loc["line"]])
            new_content = content[:m.start(4)] + new_hex + content[m.end(4):]
            edits[loc["line"]] = new_content

    # ----- optics adjustments -----
    opt_values = {}
    for key in OPTICS_KEYS:
        loc = optics_loc.get(key)
        if loc is not None:
            text = loc["old"]
            opt_values[key] = (float(text), text)
    optics_results_map = compute_optics(regions, opt_values, strength)
    for key in OPTICS_KEYS:
        info = optics_results_map[key]
        info["key"] = key
        if info.get("changed") and key in optics_loc:
            changed_count += 1
            loc = optics_loc[key]
            m = loc["match"]
            content, _eol = split_eol(lines[loc["line"]])
            new_content = content[:m.start(4)] + info["after_text"] + content[m.end(4):]
            edits[loc["line"]] = new_content

    # ----- apply edits & write output -----
    new_lines = list(lines)
    for idx, new_content in edits.items():
        _old_content, eol = split_eol(lines[idx])
        new_lines[idx] = new_content + eol
    new_text = "".join(new_lines)

    written_path = None
    if args.out:
        out_path = Path(args.out)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        fd, tmp_name = tempfile.mkstemp(prefix=".calibrate-", suffix=".blood", dir=str(out_path.parent))
        try:
            with os.fdopen(fd, "w", encoding="utf-8", newline="") as fh:
                fh.write(new_text)
            os.replace(tmp_name, str(out_path))
        except Exception:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise
        written_path = str(out_path)

        # Self-check: re-parse written pack and verify edited values.
        verify_lines = read_pack_lines(out_path)
        verify_blocks = find_blocks(verify_lines)
        vp, vo = scan_pack(verify_lines, verify_blocks)
        for res in palette_results:
            if res.get("changed"):
                got = vp.get(res["key"], {}).get("old")
                if got is None or got.lower() != res["after"].lower():
                    raise SystemExit("error: verification failed for @palette.%s" % res["key"])
        for key in OPTICS_KEYS:
            res = optics_results_map[key]
            if res.get("changed"):
                got = vo.get(key, {}).get("old")
                if got != res["after_text"]:
                    raise SystemExit("error: verification failed for @optics.%s" % key)

    # ----- print report -----
    out = []
    out.append("Bloodstream v2 calibrator")
    out.append("  diff : %s (label=%s, %sx%s)" % (
        diff_path, meta["label"],
        meta["width"] if meta["width"] is not None else "?",
        meta["height"] if meta["height"] is not None else "?"))
    out.append("  pack : %s" % pack_path)
    out.append("  mode : strength=%.2f  tod=%s  %s" % (
        strength, args.tod, ("write -> " + written_path) if written_path else "dry-run (no --out)"))
    out.append("")
    out.append("Region deltas (test - ref):")
    out.append("  %-10s %6s %6s %6s %6s %6s %6s %6s %7s %7s %7s %7s" % (
        "region", "MAE", "RMSE", "SSIM", "dR", "dG", "dB", "dLuma", "refSat", "testSat", "refCyan", "testCyan"))
    for rname in ("all", "sky", "mid_water", "terrain"):
        out.append(fmt_region_row(rname, regions[rname]))
    out.append("")

    out.append("@palette")
    pal_rows = []
    for res in palette_results:
        if not res.get("present"):
            pal_rows.append([res["key"], "-", "-", "-", "-", "-", res["note"]])
            continue
        if res["changed"]:
            d = res["delta"]
            d_text = "%+d,%+d,%+d" % (d[0], d[1], d[2])
        else:
            d_text = "unchanged"
        pal_rows.append([res["key"], res["before"], res["after"], d_text,
                         "%+.2f" % res.get("sat_gain", 0.0),
                         "%+.3f" % res.get("cyan_nudge", 0.0), res["note"]])
    out.extend(build_table(["key", "before", "after", "dRGB", "sat", "cyan", "note"], pal_rows,
                           ["<", "<", "<", ">", ">", ">", "<"]))
    out.append("")

    out.append("@optics")
    opt_rows = []
    for key in OPTICS_KEYS:
        res = optics_results_map[key]
        if not res.get("present"):
            opt_rows.append([key, "-", "-", "-", "-", res["note"]])
            continue
        if res["changed"]:
            opt_rows.append([key, res["before_text"], res["after_text"], "%+.4f" % res["delta"], "yes", res["note"]])
        else:
            opt_rows.append([key, res["before_text"], res["after_text"], "0.0000", "no", res["note"]])
    out.extend(build_table(["key", "before", "after", "delta", "changed", "note"], opt_rows,
                           ["<", ">", ">", ">", ">", "<"]))
    out.append("")

    n_pal = sum(1 for r in palette_results if r.get("changed"))
    n_opt = sum(1 for k in OPTICS_KEYS if optics_results_map[k].get("changed"))
    if changed_count == 0:
        out.append("Summary: no adjustments (deltas within dead-band or keys absent).")
    else:
        out.append("Summary: %d @palette key(s) + %d @optics key(s) adjusted." % (n_pal, n_opt))
    if written_path:
        out.append("Wrote calibrated pack: %s" % written_path)
    else:
        out.append("Dry-run: pass --out <pack.blood> to write the calibrated pack.")
    print("\n".join(out))

    if args.json_out:
        payload = {
            "pack": str(pack_path),
            "diff": str(diff_path),
            "label": meta["label"],
            "strength": strength,
            "tod": args.tod,
            "written": written_path,
            "deltas": {r: regions[r] for r in ("all", "sky", "mid_water", "terrain")},
            "palette": palette_results,
            "optics": [optics_results_map[k] for k in OPTICS_KEYS],
            "changed": changed_count,
        }
        jp = Path(args.json_out)
        jp.parent.mkdir(parents=True, exist_ok=True)
        jp.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")

    return 0


if __name__ == "__main__":
    sys.exit(main())
