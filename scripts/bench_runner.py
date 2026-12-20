#!/usr/bin/env python3
"""bench_runner.py - orchestrate live Minecraft 1.21.1 benchmarks for Bloodstream.

Launches Minecraft 1.21.1 through scripts/mc_launch.py with the automated bench
driver enabled (-Dbloodstream.bench=true and the spec alias
-Dbloodshaders.bench.*), then merges the per-run JSON files with the Modrinth
zip safety report and the 30 clean-room shaders/*.blood pack sizes.

Outputs:
  bench/BENCHMARK_REPORT.md   human-readable report (Markdown)
  bench/results.json          merged machine-readable results
  <out-dir>/bench-<mode>-<pack>-<profile>.json   raw driver JSON per run

Modes:
  vanilla      Iris present but shaders disabled (--shader none)
  iris         upstream Iris shaderpack zip from bench/modrinth-zips/
  bloodstream  Iris-free Bloodstream standalone pass using the .blood pack

Examples:
  python3 scripts/bench_runner.py --mode bloodstream --pack bsl-shaders \\
      --profile pulse --render-distance 10 --warmup 120 --frames 600

  python3 scripts/bench_runner.py --mode vanilla --pack all --dry-run
  python3 scripts/bench_runner.py --mode iris --pack 1,3,4 --timeout 480
  python3 scripts/bench_runner.py --report-only
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import platform
import re
import shlex
import signal
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
DEFAULT_MC_LAUNCH = REPO_ROOT / "scripts" / "mc_launch.py"
DEFAULT_GAME_DIR = REPO_ROOT / "bench" / "mc-run"
DEFAULT_SHADERS_DIR = REPO_ROOT / "shaders"
DEFAULT_ZIPS_DIR = REPO_ROOT / "bench" / "modrinth-zips"
DEFAULT_OUT_DIR = REPO_ROOT / "bench" / "out"
DEFAULT_RESULTS_JSON = REPO_ROOT / "bench" / "results.json"
DEFAULT_REPORT_MD = REPO_ROOT / "bench" / "BENCHMARK_REPORT.md"
BENCH_SCHEMA = "bloodstream.bench-report/1"
RAW_SCHEMA = "bloodshaders.bench/1"
MODES = ("vanilla", "iris", "bloodstream")
BENCH_PREFIXES = ("bloodshaders.bench", "bloodstream.bench")
DEFAULT_PROFILES = ("flash", "pulse", "artery", "crimson", "overdrive")


# ---------------------------------------------------------------------------
# small utilities
# ---------------------------------------------------------------------------

def now_iso() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def safe_slug(text: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "_", text.strip())


def fmt_num(value: Any, nd: int = 1) -> str:
    if value is None:
        return "n/a"
    try:
        f = float(value)
    except (TypeError, ValueError):
        return "n/a"
    if f != f or f in (float("inf"), float("-inf")):
        return "n/a"
    if nd == 0:
        return f"{f:.0f}"
    return f"{f:.{nd}f}"


def read_json(path: Path) -> Any:
    return json.loads(path.read_text(encoding="utf-8"))


def write_json(path: Path, data: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(path)


def write_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(path.suffix + ".tmp")
    tmp.write_text(text, encoding="utf-8")
    tmp.replace(path)


def median(values: list[float]) -> float | None:
    vals = sorted(v for v in values if v is not None)
    if not vals:
        return None
    mid = len(vals) // 2
    if len(vals) % 2:
        return vals[mid]
    return (vals[mid - 1] + vals[mid]) / 2.0


# ---------------------------------------------------------------------------
# pack catalog: shaders/*.blood + modrinth manifest + safety report
# ---------------------------------------------------------------------------

def parse_blood_header(path: Path) -> dict[str, Any]:
    text = path.read_text(encoding="utf-8", errors="replace")
    header: dict[str, Any] = {}
    block = re.search(r"@pack\s*\{(.*?)\}", text, flags=re.S)
    if block:
        body = block.group(1)
        for key in ("rank", "id", "name", "inspired_by", "tagline", "category"):
            m = re.search(rf"^\s*{key}\s*:\s*(.+?)\s*$", body, flags=re.M)
            if not m:
                continue
            raw = m.group(1).strip()
            if raw.startswith('"') and raw.endswith('"') and len(raw) >= 2:
                raw = raw[1:-1]
                raw = raw.replace('\\"', '"').replace("\\\\", "\\")
            header[key] = raw
    m = re.match(r"^(\d+)_", path.name)
    if m and "rank" not in header:
        header["rank"] = int(m.group(1))
    if isinstance(header.get("rank"), str) and header["rank"].isdigit():
        header["rank"] = int(header["rank"])
    header["_text"] = text
    return header


def load_manifest(zips_dir: Path) -> dict[int, dict[str, Any]]:
    path = zips_dir / "manifest.json"
    out: dict[int, dict[str, Any]] = {}
    if not path.is_file():
        return out
    try:
        data = read_json(path)
    except Exception:
        return out
    if isinstance(data, dict):
        data = data.get("packs") or data.get("entries") or []
    for entry in data if isinstance(data, list) else []:
        if not isinstance(entry, dict):
            continue
        rank = entry.get("rank")
        if rank is None:
            local = str(entry.get("local_zip") or "")
            m = re.match(r"^(\d+)_", local)
            if not m:
                continue
            rank = int(m.group(1))
        try:
            out[int(rank)] = entry
        except (TypeError, ValueError):
            continue
    return out


def load_safety_report(zips_dir: Path) -> dict[str, dict[str, Any]]:
    path = zips_dir / "safety-report.json"
    if not path.is_file():
        return {}
    try:
        data = read_json(path)
    except Exception:
        return {}
    return data if isinstance(data, dict) else {}


def build_pack_catalog(shaders_dir: Path, zips_dir: Path) -> list[dict[str, Any]]:
    manifest = load_manifest(zips_dir)
    safety = load_safety_report(zips_dir)
    packs: list[dict[str, Any]] = []
    if shaders_dir.is_dir():
        for path in sorted(shaders_dir.glob("*.blood")):
            header = parse_blood_header(path)
            text = header.pop("_text", "")
            rank = header.get("rank")
            try:
                rank = int(rank) if rank is not None else None
            except (TypeError, ValueError):
                rank = None
            stem = path.stem
            m = re.match(r"^(\d+)_(.+)$", stem)
            if rank is None and m:
                rank = int(m.group(1))
            slug = m.group(2) if m else stem
            entry = manifest.get(rank, {}) if rank is not None else {}
            local_zip = str(entry.get("local_zip") or (f"{rank:02d}_{slug}.zip" if rank is not None else ""))
            zip_path = zips_dir / local_zip if local_zip else None
            zip_bytes_actual = zip_path.stat().st_size if zip_path is not None and zip_path.is_file() else None
            sr = safety.get(local_zip, {})
            packs.append({
                "rank": rank if rank is not None else 999,
                "id": str(header.get("id") or slug),
                "slug": slug,
                "name": str(header.get("name") or entry.get("title") or slug),
                "inspiredBy": str(header.get("inspired_by") or entry.get("title") or ""),
                "category": str(header.get("category") or ""),
                "tagline": str(header.get("tagline") or ""),
                "file": path.name,
                "sizeBytes": path.stat().st_size,
                "sizeKb": round(path.stat().st_size / 1024.0, 2),
                "lines": text.count("\n") + (1 if text and not text.endswith("\n") else 0),
                "zip": {
                    "localZip": local_zip,
                    "present": bool(zip_path and zip_path.is_file()),
                    "zipBytes": zip_bytes_actual if zip_bytes_actual is not None else sr.get("zip_bytes"),
                    "safetyZipBytes": sr.get("zip_bytes"),
                    "files": sr.get("files"),
                    "glslFiles": sr.get("glsl_files"),
                    "uncompressedBytes": sr.get("uncompressed_bytes"),
                    "issues": list(sr.get("issues") or []),
                },
                "modrinth": {
                    "title": entry.get("title"),
                    "downloads": entry.get("downloads"),
                    "license": entry.get("license"),
                    "version": entry.get("version_number"),
                },
            })
    if not packs:
        # Fallback: build catalog from the manifest when shaders/ is empty.
        for rank in sorted(manifest):
            entry = manifest[rank]
            slug = str(entry.get("slug") or f"pack-{rank}")
            local_zip = str(entry.get("local_zip") or "")
            sr = safety.get(local_zip, {})
            zip_path = zips_dir / local_zip if local_zip else None
            zip_bytes_actual = zip_path.stat().st_size if zip_path is not None and zip_path.is_file() else None
            packs.append({
                "rank": rank,
                "id": slug,
                "slug": slug,
                "name": str(entry.get("title") or slug),
                "inspiredBy": str(entry.get("title") or ""),
                "category": "",
                "tagline": "",
                "file": "",
                "sizeBytes": 0,
                "sizeKb": 0.0,
                "lines": 0,
                "zip": {
                    "localZip": local_zip,
                    "present": bool(zip_path and zip_path.is_file()),
                    "zipBytes": zip_bytes_actual if zip_bytes_actual is not None else sr.get("zip_bytes"),
                    "safetyZipBytes": sr.get("zip_bytes"),
                    "files": sr.get("files"),
                    "glslFiles": sr.get("glsl_files"),
                    "uncompressedBytes": sr.get("uncompressed_bytes"),
                    "issues": list(sr.get("issues") or []),
                },
                "modrinth": {
                    "title": entry.get("title"),
                    "downloads": entry.get("downloads"),
                    "license": entry.get("license"),
                    "version": entry.get("version_number"),
                },
            })
    packs.sort(key=lambda p: (p["rank"], p["id"]))
    return packs


def resolve_packs(selector: str | None, catalog: list[dict[str, Any]]) -> list[dict[str, Any]]:
    if not catalog:
        raise SystemExit("bench_runner: error: no packs found (shaders/*.blood and modrinth manifest are empty)")
    if selector is None or not selector.strip():
        selector = "bsl-shaders"
    tokens = [t.strip() for t in selector.split(",") if t.strip()]
    selected: list[dict[str, Any]] = []
    seen: set[str] = set()
    for token in tokens:
        low = token.lower()
        if low in ("all", "*", "30"):
            for p in catalog:
                if p["id"] not in seen:
                    seen.add(p["id"])
                    selected.append(p)
            continue
        if low.isdigit():
            rank = int(low)
            matches = [p for p in catalog if p.get("rank") == rank]
        else:
            want = re.sub(r"^(\d+)_", r"\1_", low)
            matches = []
            for p in catalog:
                keys = {
                    str(p["id"]).lower(),
                    str(p["slug"]).lower(),
                    str(p["file"]).lower(),
                    Path(str(p["file"])).stem.lower() if p["file"] else "",
                    f"{p['rank']:02d}_{p['slug']}".lower(),
                    f"{p['rank']:02d}_{p['id']}".lower(),
                }
                if low in keys or low == str(p["rank"]):
                    matches.append(p)
            if not matches:
                # substring match as a friendly last resort (exactly one hit only)
                sub = [p for p in catalog if low in str(p["id"]).lower() or low in str(p["slug"]).lower()]
                if len(sub) == 1:
                    matches = sub
        if not matches:
            valid = ", ".join(f"{p['rank']:02d}:{p['id']}" for p in catalog[:5])
            raise SystemExit(f"bench_runner: error: pack '{token}' not found (examples: {valid}, 'all', or 1..30)")
        for p in matches:
            if p["id"] not in seen:
                seen.add(p["id"])
                selected.append(p)
    if not selected:
        raise SystemExit("bench_runner: error: --pack selected no packs")
    return selected


# ---------------------------------------------------------------------------
# launch command construction
# ---------------------------------------------------------------------------

def find_bloodstream_jar(repo_root: Path) -> Path | None:
    patterns = [
        repo_root / "mod" / "neoforge" / "build" / "libs" / "bloodshaders-neoforge-*.jar",
        repo_root / "mod" / "dist" / "bloodshaders-*.jar",
        repo_root / "dist" / "bloodshaders-*.jar",
    ]
    bad = ("-sources.jar", "-javadoc.jar", "-dev.jar", "-plain.jar", "-slim.jar")
    cands: list[Path] = []
    for pat in patterns:
        for path in pat.parent.glob(pat.name) if pat.parent.is_dir() else []:
            name = path.name.lower()
            if any(name.endswith(b) for b in bad) or name.startswith("original-"):
                continue
            cands.append(path)
    if not cands:
        return None
    cands.sort(key=lambda p: p.stat().st_mtime, reverse=True)
    return cands[0]


def apply_render_distance(game_dir: Path, render_distance: int) -> bool:
    opts = game_dir / "options.txt"
    if not opts.is_file():
        return False
    lines = opts.read_text(encoding="utf-8").splitlines()
    changed = False
    out: list[str] = []
    found = False
    for line in lines:
        if line.startswith("renderDistance:"):
            found = True
            new_line = f"renderDistance:{render_distance}"
            if line != new_line:
                changed = True
            out.append(new_line)
        else:
            out.append(line)
    if not found:
        out.append(f"renderDistance:{render_distance}")
        changed = True
    if changed:
        opts.write_text("\n".join(out) + "\n", encoding="utf-8")
    return changed


def bench_property_args(props: dict[str, str]) -> list[str]:
    args: list[str] = []
    for prefix in BENCH_PREFIXES:
        for key, value in props.items():
            prop = f"-D{prefix}={value}" if key == "" else f"-D{prefix}.{key}={value}"
            args += ["--jvm-arg", prop]
    return args


def build_command(
    args: argparse.Namespace,
    mode: str,
    pack: dict[str, Any],
    raw_out: Path,
    log_path: Path,
    jar: Path | None,
    repo_root: Path,
) -> tuple[list[str], list[str]]:
    """Return (command, warnings)."""
    warnings: list[str] = []
    cmd: list[str] = [sys.executable, str(args.mc_launch), "--game-dir", str(args.game_dir)]
    cmd += ["--width", str(args.width), "--height", str(args.height)]
    cmd += ["--timeout", str(int(args.timeout) + 60)]
    cmd += ["--log", str(log_path)]
    if args.world:
        cmd += ["--world", str(args.world)]

    # mc_launch timeout is a kill switch; the mod driver has its own watchdog.
    props: dict[str, str] = {
        "": "true",
        "pack": "none",
        "profile": str(args.profile),
        "irisPack": "none",
        "autoWorld": "true",
        "quit": "true",
        "frames": str(args.frames),
        "warmup": str(args.warmup),
        "settleFrames": "40",
        "out": str(raw_out.resolve()),
        "timeoutSeconds": str(max(30, int(args.timeout))),
        "worldName": "BloodShadersBench",
    }
    if args.screenshot:
        props["screenshot"] = str(raw_out.with_suffix(".png").resolve())

    if mode == "vanilla":
        cmd += ["--shader", "none"]
        props["profile"] = "vanilla"
    elif mode == "iris":
        local_zip = pack["zip"].get("localZip") or f"{pack['rank']:02d}_{pack['slug']}.zip"
        zip_candidates = [
            args.zips_dir / local_zip,
            args.game_dir / "shaderpacks" / local_zip,
        ]
        zip_path = next((p for p in zip_candidates if p.is_file()), None)
        if zip_path is None:
            warnings.append(f"iris zip not found for {pack['id']}: looked in {zip_candidates[0]} and {zip_candidates[1]}")
            props["irisPack"] = local_zip
            cmd += ["--shader", local_zip]
        else:
            cmd += ["--shader", str(zip_path.resolve())]
            props["irisPack"] = local_zip
    elif mode == "bloodstream":
        cmd += ["--shader", "none"]
        props["pack"] = str(pack["id"])
        if jar is not None:
            cmd += ["--extra-mod", str(jar.resolve())]
        else:
            installed = sorted((args.game_dir / "mods").glob("bloodshaders-neoforge-*.jar")) if (args.game_dir / "mods").is_dir() else []
            if not installed:
                warnings.append("bloodstream mod jar not found: build mod/neoforge or pass --mod-jar; run will likely fail")
    else:
        raise ValueError(f"unknown mode: {mode}")

    cmd += bench_property_args(props)
    for extra in args.extra_jvm_arg or []:
        cmd += ["--jvm-arg", extra]
    if args.dry_run:
        cmd += ["--dry-run"]
    return cmd, warnings


# ---------------------------------------------------------------------------
# metric extraction
# ---------------------------------------------------------------------------

def to_float(value: Any) -> float | None:
    if isinstance(value, bool) or value is None:
        return None
    try:
        f = float(value)
    except (TypeError, ValueError):
        return None
    if f != f or f in (float("inf"), float("-inf")):
        return None
    return f


def extract_metrics(raw: dict[str, Any]) -> dict[str, Any]:
    def pick_float(*names: str) -> float | None:
        for n in names:
            if n in raw:
                v = to_float(raw.get(n))
                if v is not None:
                    return v
        return None

    size_bytes = pick_float("packSizeBytes", "activePackSizeBytes", "packBytes")
    size_kb = pick_float("packSizeKb", "activePackSizeKb")
    if size_kb is None and size_bytes is not None:
        size_kb = size_bytes / 1024.0
    m: dict[str, Any] = {
        "avgFps": pick_float("avgFps"),
        "p50Fps": pick_float("p50Fps"),
        "p95Fps": pick_float("p95Fps"),
        "p99Fps": pick_float("p99Fps"),
        "onePercentLowFps": pick_float("onePercentLowFps"),
        "avgFrameMs": pick_float("avgFrameMs"),
        "p50FrameMs": pick_float("p50FrameMs"),
        "p95FrameMs": pick_float("p95FrameMs"),
        "p99FrameMs": pick_float("p99FrameMs"),
        "onePercentLowFrameMs": pick_float("onePercentLowFrameMs"),
        "minFrameMs": pick_float("minFrameMs"),
        "maxFrameMs": pick_float("maxFrameMs"),
        "frames": raw.get("frames") if isinstance(raw.get("frames"), int) else (int(pick_float("frames")) if pick_float("frames") is not None else None),
        "warmupFrames": raw.get("warmupFrames") if isinstance(raw.get("warmupFrames"), int) else (int(pick_float("warmupFrames")) if pick_float("warmupFrames") is not None else None),
        "durationSeconds": pick_float("durationSeconds"),
        "swapMs": pick_float("swapMs", "swapLatencyMs", "lastSwapMs", "avgSwapMs"),
        "swapSamples": pick_float("swapSamples", "swapCount"),
        "packSizeBytes": size_bytes,
        "packSizeKb": round(size_kb, 2) if size_kb is not None else None,
        "backend": raw.get("backend"),
        "irisActive": raw.get("irisActive"),
        "standaloneActive": raw.get("standaloneActive"),
        "irisPack": raw.get("irisPack"),
        "loader": raw.get("loader"),
        "mcVersion": raw.get("mcVersion"),
        "modVersion": raw.get("modVersion"),
        "windowWidth": raw.get("windowWidth"),
        "windowHeight": raw.get("windowHeight"),
        "screenshotPath": raw.get("screenshotPath"),
        "timestamp": raw.get("timestamp"),
        "error": raw.get("error") if isinstance(raw.get("error"), str) else None,
    }
    return m


# ---------------------------------------------------------------------------
# execution
# ---------------------------------------------------------------------------

def parse_modes(raw: str) -> list[str]:
    modes: list[str] = []
    for tok in str(raw).split(","):
        t = tok.strip().lower()
        if not t:
            continue
        if t == "all":
            candidates = list(MODES)
        elif t in MODES:
            candidates = [t]
        else:
            raise SystemExit(f"bench_runner: error: invalid --mode '{tok}' (choose vanilla|iris|bloodstream, comma-separated, or all)")
        for c in candidates:
            if c not in modes:
                modes.append(c)
    if not modes:
        raise SystemExit("bench_runner: error: no --mode selected")
    return modes


def run_launch(cmd: list[str], log_path: Path, timeout: float, cwd: Path) -> tuple[int | None, bool, float]:
    log_path.parent.mkdir(parents=True, exist_ok=True)
    t0 = time.monotonic()
    timed_out = False
    rc: int | None = None
    with log_path.open("wb") as logf:
        logf.write(("$ " + " ".join(shlex.quote(c) for c in cmd) + "\n").encode("utf-8"))
        logf.flush()
        proc = subprocess.Popen(cmd, stdout=logf, stderr=subprocess.STDOUT, cwd=str(cwd), start_new_session=True)
        try:
            rc = proc.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            timed_out = True
            try:
                os.killpg(proc.pid, signal.SIGTERM)
            except OSError:
                pass
            try:
                rc = proc.wait(timeout=15)
            except subprocess.TimeoutExpired:
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except OSError:
                    pass
                try:
                    rc = proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    rc = None
    return rc, timed_out, time.monotonic() - t0


def make_run_record(
    args: argparse.Namespace,
    mode: str,
    pack: dict[str, Any],
    raw_out: Path,
    log_path: Path,
    jar: Path | None,
) -> tuple[dict[str, Any], list[str]]:
    cmd, warnings = build_command(args, mode, pack, raw_out, log_path, jar, REPO_ROOT)
    record: dict[str, Any] = {
        "mode": mode,
        "packRank": pack.get("rank"),
        "packId": pack.get("id"),
        "packSlug": pack.get("slug"),
        "packName": pack.get("name"),
        "profile": "vanilla" if mode == "vanilla" else args.profile,
        "renderDistance": args.render_distance,
        "warmupFrames": args.warmup,
        "frames": args.frames,
        "world": args.world,
        "timeoutSeconds": args.timeout,
        "status": "pending",
        "ok": False,
        "exitCode": None,
        "timedOut": False,
        "wallSeconds": None,
        "jsonPath": str(raw_out),
        "logPath": str(log_path),
        "screenshotPath": str(raw_out.with_suffix(".png")) if args.screenshot else None,
        "command": " ".join(shlex.quote(c) for c in cmd),
        "warnings": warnings,
        "metrics": {},
        "error": None,
        "raw": None,
    }
    return record, warnings


def execute_run(args: argparse.Namespace, record: dict[str, Any], cmd: list[str], raw_out: Path, log_path: Path) -> dict[str, Any]:
    if raw_out.exists():
        raw_out.unlink()
    rc, timed_out, wall = run_launch(cmd, log_path, timeout=float(args.timeout) + 60.0, cwd=REPO_ROOT)
    record["exitCode"] = rc
    record["timedOut"] = timed_out
    record["wallSeconds"] = round(wall, 2)
    if raw_out.is_file():
        try:
            raw = read_json(raw_out)
            if not isinstance(raw, dict):
                raise ValueError("driver JSON is not an object")
            record["raw"] = raw
            record["metrics"] = extract_metrics(raw)
            ok = bool(raw.get("ok", False))
            record["ok"] = ok and not timed_out
            if timed_out:
                record["status"] = "timeout"
                record["error"] = f"process timed out after {args.timeout + 60:.0f}s (driver JSON was written)"
            elif ok:
                record["status"] = "ok"
            else:
                record["status"] = "failed"
                record["error"] = str(raw.get("error") or "driver reported ok=false")
        except Exception as exc:  # noqa: BLE001
            record["status"] = "error"
            record["error"] = f"could not parse {raw_out.name}: {exc}"
    else:
        record["status"] = "timeout" if timed_out else "missing"
        hint = "process timed out before writing bench JSON" if timed_out else f"no bench JSON written (exit code {rc}); see log"
        record["error"] = hint
    return record


def load_sidecar(out_dir: Path) -> list[dict[str, Any]]:
    path = out_dir / "runs.json"
    if not path.is_file():
        return []
    try:
        data = read_json(path)
    except Exception:
        return []
    runs = data.get("runs") if isinstance(data, dict) else data
    return [r for r in runs if isinstance(r, dict)] if isinstance(runs, list) else []


def save_sidecar(out_dir: Path, runs: list[dict[str, Any]]) -> None:
    write_json(out_dir / "runs.json", {"schema": "bloodstream.bench-runs/1", "updatedAt": now_iso(), "runs": runs})


def refresh_record_from_json(record: dict[str, Any]) -> dict[str, Any]:
    raw_path = Path(str(record.get("jsonPath") or ""))
    if raw_path.is_file():
        try:
            raw = read_json(raw_path)
            if isinstance(raw, dict):
                rec = dict(record)
                rec["raw"] = raw
                rec["metrics"] = extract_metrics(raw)
                ok = bool(raw.get("ok", False))
                rec["ok"] = ok
                err = raw.get("error") if isinstance(raw.get("error"), str) else ""
                if ok:
                    rec["status"] = "ok"
                else:
                    rec["status"] = "failed"
                    rec["error"] = err or rec.get("error") or "driver reported ok=false"
                return rec
        except Exception as exc:  # noqa: BLE001
            rec = dict(record)
            rec["status"] = "error"
            rec["error"] = f"could not parse {raw_path.name}: {exc}"
            return rec
    return record


def scan_raw_jsons(out_dir: Path, catalog: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Fallback for --report-only when runs.json sidecar is missing."""
    runs: list[dict[str, Any]] = []
    known_profiles = sorted(set(DEFAULT_PROFILES) | {"vanilla", "default"})
    prof_pat = "|".join(re.escape(p) for p in known_profiles)
    pat = re.compile(rf"^bench-(vanilla|iris|bloodstream)-(.+)-({prof_pat})\.json$")
    for path in sorted(out_dir.glob("bench-*.json")):
        m = pat.match(path.name)
        if not m:
            continue
        mode, pack_id, profile = m.group(1), m.group(2), m.group(3)
        pack = next((p for p in catalog if p["id"] == pack_id or p["slug"] == pack_id), None)
        rec: dict[str, Any] = {
            "mode": mode,
            "packRank": pack.get("rank") if pack else None,
            "packId": pack["id"] if pack else pack_id,
            "packSlug": pack.get("slug") if pack else pack_id,
            "packName": pack.get("name") if pack else pack_id,
            "profile": profile,
            "status": "pending",
            "ok": False,
            "exitCode": None,
            "timedOut": False,
            "wallSeconds": None,
            "jsonPath": str(path),
            "logPath": None,
            "screenshotPath": str(path.with_suffix(".png")) if path.with_suffix(".png").is_file() else None,
            "command": None,
            "warnings": [],
            "metrics": {},
            "error": None,
            "raw": None,
        }
        runs.append(refresh_record_from_json(rec))
    return runs


# ---------------------------------------------------------------------------
# report assembly
# ---------------------------------------------------------------------------

def run_is_better(new: dict[str, Any], old: dict[str, Any] | None) -> bool:
    if old is None:
        return True
    order = {"ok": 3, "failed": 2, "timeout": 2, "missing": 1, "error": 1, "pending": 0}
    return order.get(str(new.get("status")), 0) >= order.get(str(old.get("status")), 0)


def aggregate(runs: list[dict[str, Any]], packs: list[dict[str, Any]], args: argparse.Namespace) -> dict[str, Any]:
    runs_sorted = sorted(runs, key=lambda r: (MODES.index(r["mode"]) if r.get("mode") in MODES else 9, r.get("packRank") or 999, r.get("packId") or ""))
    latest: dict[tuple[str, str], dict[str, Any]] = {}
    for r in runs_sorted:
        key = (str(r.get("mode")), str(r.get("packId")))
        if run_is_better(r, latest.get(key)):
            latest[key] = r

    pack_rows: list[dict[str, Any]] = []
    for p in packs:
        per_mode: dict[str, Any] = {}
        for mode in MODES:
            r = latest.get((mode, p["id"]))
            if r is None:
                per_mode[mode] = None
                continue
            per_mode[mode] = {
                "status": r.get("status"),
                "ok": bool(r.get("ok")),
                "profile": r.get("profile"),
                "renderDistance": r.get("renderDistance"),
                "wallSeconds": r.get("wallSeconds"),
                "jsonPath": r.get("jsonPath"),
                "logPath": r.get("logPath"),
                "error": r.get("error"),
                "metrics": r.get("metrics") or {},
            }
        # derived comparisons
        b = per_mode["bloodstream"]["metrics"] if per_mode["bloodstream"] else {}
        i = per_mode["iris"]["metrics"] if per_mode["iris"] else {}
        v = per_mode["vanilla"]["metrics"] if per_mode["vanilla"] else {}
        derived: dict[str, Any] = {
            "fpsGainVsIrisPct": None,
            "fpsGainVsVanillaPct": None,
            "frameMsSavedVsIris": None,
            "swapMs": b.get("swapMs"),
            "packSizeKb": b.get("packSizeKb") if b.get("packSizeKb") is not None else p.get("sizeKb"),
        }
        if b.get("avgFps") and i.get("avgFps"):
            derived["fpsGainVsIrisPct"] = round((b["avgFps"] / i["avgFps"] - 1.0) * 100.0, 1)
        if b.get("avgFps") and v.get("avgFps"):
            derived["fpsGainVsVanillaPct"] = round((b["avgFps"] / v["avgFps"] - 1.0) * 100.0, 1)
        if b.get("avgFrameMs") is not None and i.get("avgFrameMs") is not None:
            derived["frameMsSavedVsIris"] = round(i["avgFrameMs"] - b["avgFrameMs"], 2)
        row = dict(p)
        row["bench"] = per_mode
        row["derived"] = derived
        pack_rows.append(row)

    by_mode: dict[str, Any] = {}
    for mode in MODES:
        mode_runs = [latest[(m, pid)] for (m, pid) in latest if m == mode]
        ok_runs = [r for r in mode_runs if r.get("ok")]
        fps_vals = [r["metrics"].get("avgFps") for r in ok_runs if (r.get("metrics") or {}).get("avgFps") is not None]
        low_vals = [r["metrics"].get("onePercentLowFps") for r in ok_runs if (r.get("metrics") or {}).get("onePercentLowFps") is not None]
        ms_vals = [r["metrics"].get("avgFrameMs") for r in ok_runs if (r.get("metrics") or {}).get("avgFrameMs") is not None]
        by_mode[mode] = {
            "runs": len(mode_runs),
            "okRuns": len(ok_runs),
            "avgFps": round(sum(fps_vals) / len(fps_vals), 2) if fps_vals else None,
            "medianFps": round(median(fps_vals), 2) if fps_vals else None,
            "avgOnePercentLowFps": round(sum(low_vals) / len(low_vals), 2) if low_vals else None,
            "avgFrameMs": round(sum(ms_vals) / len(ms_vals), 3) if ms_vals else None,
        }

    paired_iris = [row for row in pack_rows if row["bench"]["bloodstream"] and row["bench"]["iris"]
                   and row["bench"]["bloodstream"]["ok"] and row["bench"]["iris"]["ok"]
                   and row["bench"]["bloodstream"]["metrics"].get("avgFps") and row["bench"]["iris"]["metrics"].get("avgFps")]
    paired_vanilla = [row for row in pack_rows if row["bench"]["bloodstream"] and row["bench"]["vanilla"]
                      and row["bench"]["bloodstream"]["ok"] and row["bench"]["vanilla"]["ok"]
                      and row["bench"]["bloodstream"]["metrics"].get("avgFps") and row["bench"]["vanilla"]["metrics"].get("avgFps")]

    def paired_gain(rows: list[dict[str, Any]], other_mode: str) -> float | None:
        if not rows:
            return None
        gains = []
        for row in rows:
            b = row["bench"]["bloodstream"]["metrics"]["avgFps"]
            o = row["bench"][other_mode]["metrics"]["avgFps"]
            if not o:
                continue
            gains.append(b / o - 1.0)
        if not gains:
            return None
        return round(sum(gains) / len(gains) * 100.0, 1)

    swap_vals = [r["metrics"].get("swapMs") for r in latest.values() if r.get("mode") == "bloodstream" and r.get("ok") and (r.get("metrics") or {}).get("swapMs") is not None]
    speed_vals = [r["metrics"].get("avgFps") for r in latest.values() if r.get("mode") == "bloodstream" and r.get("ok") and (r.get("metrics") or {}).get("avgFps") is not None]
    top_rows = sorted(
        [row for row in pack_rows if row["bench"]["bloodstream"] and row["bench"]["bloodstream"]["ok"] and row["bench"]["bloodstream"]["metrics"].get("avgFps") is not None],
        key=lambda r: r["bench"]["bloodstream"]["metrics"]["avgFps"], reverse=True,
    )[:5]
    size_vals = [p["sizeKb"] for p in packs if p.get("sizeKb")]
    zip_vals = [p["zip"]["zipBytes"] / 1024.0 for p in packs if p["zip"].get("zipBytes")]
    safety_issues = []
    for p in packs:
        for issue in p["zip"].get("issues") or []:
            safety_issues.append({"rank": p["rank"], "id": p["id"], "localZip": p["zip"].get("localZip"), "issue": issue})

    summary = {
        "totalRuns": len(runs),
        "okRuns": sum(1 for r in runs if r.get("ok")),
        "failedRuns": sum(1 for r in runs if not r.get("ok")),
        "byMode": by_mode,
        "speedup": {
            "pairedPacksVsIris": len(paired_iris),
            "pairedPacksVsVanilla": len(paired_vanilla),
            "avgGainVsIrisPct": paired_gain(paired_iris, "iris"),
            "avgGainVsVanillaPct": paired_gain(paired_vanilla, "vanilla"),
        },
        "swapMs": {
            "samples": len(swap_vals),
            "median": round(median(swap_vals), 3) if swap_vals else None,
            "max": round(max(swap_vals), 3) if swap_vals else None,
        },
        "bloodstreamFps": {
            "samples": len(speed_vals),
            "median": round(median(speed_vals), 2) if speed_vals else None,
            "max": round(max(speed_vals), 2) if speed_vals else None,
        },
        "packSizesKb": {
            "count": len(size_vals),
            "total": round(sum(size_vals), 1) if size_vals else 0.0,
            "median": round(median(size_vals), 2) if size_vals else None,
            "max": round(max(size_vals), 2) if size_vals else None,
        },
        "zipSizesKb": {
            "count": len(zip_vals),
            "total": round(sum(zip_vals), 1) if zip_vals else 0.0,
            "median": round(median(zip_vals), 1) if zip_vals else None,
            "max": round(max(zip_vals), 1) if zip_vals else None,
        },
        "topByBloodstreamFps": [
            {
                "rank": r["rank"],
                "id": r["id"],
                "name": r["name"],
                "avgFps": r["bench"]["bloodstream"]["metrics"].get("avgFps"),
                "onePercentLowFps": r["bench"]["bloodstream"]["metrics"].get("onePercentLowFps"),
                "swapMs": r["bench"]["bloodstream"]["metrics"].get("swapMs"),
            }
            for r in top_rows
        ],
        "safetyIssues": safety_issues,
    }

    return {
        "schema": BENCH_SCHEMA,
        "generatedAt": now_iso(),
        "host": {
            "platform": platform.platform(),
            "machine": platform.machine(),
            "python": platform.python_version(),
            "processor": platform.processor(),
        },
        "config": {
            "modes": list(args.modes),
            "packsSelected": [p["id"] for p in packs],
            "profile": args.profile,
            "renderDistance": args.render_distance,
            "warmupFrames": args.warmup,
            "frames": args.frames,
            "world": args.world,
            "timeoutSeconds": args.timeout,
            "gameDir": str(args.game_dir),
            "outDir": str(args.out_dir),
            "mcVersion": "1.21.1",
            "rawSchema": RAW_SCHEMA,
        },
        "packs": pack_rows,
        "runs": runs_sorted,
        "summary": summary,
    }


def render_markdown(result: dict[str, Any]) -> str:
    s = result["summary"]
    cfg = result["config"]
    packs = result["packs"]
    lines: list[str] = []
    add = lines.append

    add("# Bloodstream Benchmark Report")
    add("")
    add(f"_Generated {result['generatedAt']} on {result['host']['platform']} ({result['host']['machine']})._")
    add("")
    add("## Bottom line")
    add("")
    bm = s["byMode"]["bloodstream"]
    im = s["byMode"]["iris"]
    vm = s["byMode"]["vanilla"]
    ok_any = s["okRuns"] > 0
    if ok_any:
        add(f"- **Bloodstream runs:** {bm['okRuns']}/{bm['runs']} succeeded at profile `{cfg['profile']}`, render distance {cfg['renderDistance']}.")
        if bm["avgFps"] is not None:
            add(f"- **Bloodstream mean FPS:** {fmt_num(bm['avgFps'])} (1% low {fmt_num(bm['avgOnePercentLowFps'])} FPS, mean frame {fmt_num(bm['avgFrameMs'], 2)} ms).")
        if im["avgFps"] is not None:
            add(f"- **Iris mean FPS:** {fmt_num(im['avgFps'])} across {im['okRuns']}/{im['runs']} runs (mean frame {fmt_num(im['avgFrameMs'], 2)} ms).")
        if vm["avgFps"] is not None:
            add(f"- **Vanilla mean FPS:** {fmt_num(vm['avgFps'])} across {vm['okRuns']}/{vm['runs']} runs (mean frame {fmt_num(vm['avgFrameMs'], 2)} ms).")
        sp = s["speedup"]
        if sp["pairedPacksVsIris"]:
            add(f"- **Bloodstream vs Iris (paired, n={sp['pairedPacksVsIris']}):** {fmt_num(sp['avgGainVsIrisPct'], 1)}% mean FPS change.")
        if sp["pairedPacksVsVanilla"]:
            add(f"- **Bloodstream vs Vanilla (paired, n={sp['pairedPacksVsVanilla']}):** {fmt_num(sp['avgGainVsVanillaPct'], 1)}% mean FPS change.")
        sw = s["swapMs"]
        add(f"- **Instant swap:** median {fmt_num(sw['median'], 3)} ms, max {fmt_num(sw['max'], 3)} ms over {sw['samples']} swap sample(s).")
    else:
        add("- **No live runs recorded yet.** Raw driver JSON files (`ok=true`) are required to populate FPS, frame time, and swap metrics; the catalog tables below are already complete.")
    ps = s["packSizesKb"]
    add(f"- **Pack footprint:** {ps['count']} `.blood` packs, {fmt_num(ps['total'], 1)} KB total (median {fmt_num(ps['median'], 2)} KB, max {fmt_num(ps['max'], 2)} KB).")
    if s["safetyIssues"]:
        add(f"- **Zip safety flags:** {len(s['safetyIssues'])} item(s) across {len(set(i['rank'] for i in s['safetyIssues']))} Modrinth archive(s); details under [Zip safety](#zip-safety).")
    add("")

    add("## Method")
    add("")
    add(f"- **Launch path:** `scripts/mc_launch.py` (Minecraft {cfg['mcVersion']} + NeoForge 21.1.222, isolated game dir `{cfg['gameDir']}`).")
    add("- **Bench properties:** `-Dbloodstream.bench=true` and `-Dbloodshaders.bench.*` (alias) with `autoWorld=true`, `settleFrames=40`, `quit=true`.")
    add(f"- **Sampling:** {cfg['warmupFrames']} warmup frames discarded, {cfg['frames']} measured frames per run, timeout {cfg['timeoutSeconds']} s, render distance {cfg['renderDistance']} chunks.")
    add(f"- **Profiles:** Bloodstream `{cfg['profile']}`; vanilla uses the same world/window with shaders off; Iris uses the unmodified Modrinth zip.")
    add("- **Metrics:** avg / p50 / p95 / p99 FPS, 1% low FPS, avg / p95 frame ms, swap latency (ms), active pack size (KB).")
    add("- **Mode results:** " + ", ".join(f"`{m}` ({s['byMode'][m]['okRuns']}/{s['byMode'][m]['runs']} ok)" for m in MODES) + ".")
    add("")

    add("## Ranked 1-30 comparison")
    add("")
    add("Ranks follow the Modrinth top-30 order. FPS columns show `n/a` until the matching live run exists.")
    add("")
    add("| Rank | Bloodstream pack | Category | .blood KB | Modrinth zip KB | Vanilla FPS | Iris FPS | Blood FPS | Blood 1% low | Frame ms | Swap ms | Gain vs Iris |")
    add("|---:|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for row in packs:
        b = row["bench"]["bloodstream"] or {}
        i = row["bench"]["iris"] or {}
        v = row["bench"]["vanilla"] or {}
        bm_m = b.get("metrics") or {}
        im_m = i.get("metrics") or {}
        vm_m = v.get("metrics") or {}
        zip_kb = (row["zip"]["zipBytes"] / 1024.0) if row["zip"].get("zipBytes") is not None else None
        gain = row["derived"].get("fpsGainVsIrisPct")
        gain_txt = f"{gain:+.1f}%" if gain is not None else "n/a"
        add(
            "| {rank:02d} | {name} (`{pid}`) | {cat} | {kb:.2f} | {zkb} | {vf} | {ir} | {bf} | {bl} | {ms} | {swap} | {gain} |".format(
                rank=row["rank"],
                name=str(row["name"]).replace("|", "/"),
                pid=row["id"],
                cat=(row.get("category") or "n/a").replace("|", "/"),
                kb=row["sizeKb"],
                zkb=fmt_num(zip_kb, 1),
                vf=fmt_num(vm_m.get("avgFps") if v.get("ok") else None, 1),
                ir=fmt_num(im_m.get("avgFps") if i.get("ok") else None, 1),
                bf=fmt_num(bm_m.get("avgFps") if b.get("ok") else None, 1),
                bl=fmt_num(bm_m.get("onePercentLowFps") if b.get("ok") else None, 1),
                ms=fmt_num(bm_m.get("avgFrameMs") if b.get("ok") else None, 2),
                swap=fmt_num(bm_m.get("swapMs") if b.get("ok") else None, 3),
                gain=gain_txt,
            )
        )
    add("")

    add("## Pack sizes and Modrinth archive safety")
    add("")
    add("| Rank | Pack id | .blood file | Size (KB) | Lines | Zip files | GLSL files | Zip KB | Safety issues |")
    add("|---:|---|---|---:|---:|---:|---:|---:|---|")
    for row in packs:
        z = row["zip"]
        issues = "; ".join(f"`{x}`" for x in z.get("issues") or []) or "none"
        zip_kb = (z["zipBytes"] / 1024.0) if z.get("zipBytes") is not None else None
        add(f"| {row['rank']:02d} | `{row['id']}` | `{row['file'] or 'n/a'}` | {row['sizeKb']:.2f} | {row['lines']} | {z.get('files') if z.get('files') is not None else 'n/a'} | {z.get('glslFiles') if z.get('glslFiles') is not None else 'n/a'} | {fmt_num(zip_kb, 1)} | {issues} |")
    add("")

    add("## Run log")
    add("")
    runs = result.get("runs") or []
    if not runs:
        add("No runs recorded in this report pass.")
    else:
        add("| Mode | Pack | Status | Avg FPS | 1% low FPS | Avg ms | Swap ms | Pack KB | Wall s | Notes |")
        add("|---|---|---|---:|---:|---:|---:|---:|---:|---|")
        for r in runs:
            m = r.get("metrics") or {}
            note = (r.get("error") or "").replace("|", "/").replace("\n", " ")
            add(
                f"| {r.get('mode')} | {r.get('packId')} | {r.get('status')} | "
                f"{fmt_num(m.get('avgFps') if r.get('ok') else None, 1)} | "
                f"{fmt_num(m.get('onePercentLowFps') if r.get('ok') else None, 1)} | "
                f"{fmt_num(m.get('avgFrameMs') if r.get('ok') else None, 2)} | "
                f"{fmt_num(m.get('swapMs') if r.get('ok') else None, 3)} | "
                f"{fmt_num(m.get('packSizeKb') if r.get('ok') else None, 1)} | "
                f"{fmt_num(r.get('wallSeconds'), 1)} | {note} |"
            )
    add("")

    if s["safetyIssues"]:
        add("## Zip safety")
        add("")
        add("Modrinth archives were inspected statically before use (no archive code was executed). Flagged entries:")
        add("")
        for item in s["safetyIssues"]:
            add(f"- rank {item['rank']:02d} `{item['id']}` (`{item['localZip']}`): `{item['issue']}`")
        add("")

    if s["topByBloodstreamFps"]:
        add("## Top 5 by Bloodstream FPS")
        add("")
        add("| # | Rank | Pack | Avg FPS | 1% low FPS | Swap ms |")
        add("|---:|---:|---|---:|---:|---:|")
        for idx, item in enumerate(s["topByBloodstreamFps"], 1):
            add(f"| {idx} | {item['rank']:02d} | {item['name']} (`{item['id']}`) | {fmt_num(item['avgFps'])} | {fmt_num(item['onePercentLowFps'])} | {fmt_num(item['swapMs'], 3)} |")
        add("")

    add("## Artifacts")
    add("")
    add("- `bench/results.json` - merged machine-readable results (packs, runs, summary).")
    add("- `bench/BENCHMARK_REPORT.md` - this report.")
    add("- `bench/out/bench-<mode>-<pack>-<profile>.json` - raw driver JSON per run (`schema: bloodshaders.bench/1`).")
    add("- `bench/out/runs.json` - run index used by `--report-only`.")
    add("")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def build_parser() -> argparse.ArgumentParser:
    ap = argparse.ArgumentParser(
        description="Run live Minecraft 1.21.1 benchmarks for Bloodstream (vanilla / iris / bloodstream) and build the merged report.",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    ap.add_argument("--mode", default="bloodstream", help="vanilla|iris|bloodstream (comma-separated list or 'all')")
    ap.add_argument("--pack", default=None, help="pack id, slug, rank (1..30), comma list, or 'all' (default: bsl-shaders or rank 1)")
    ap.add_argument("--profile", default="pulse", help="Bloodstream profile name (flash|pulse|artery|crimson|overdrive)")
    ap.add_argument("--render-distance", type=int, default=10, help="Minecraft render distance in chunks")
    ap.add_argument("--warmup", type=int, default=120, help="warmup frames discarded per run")
    ap.add_argument("--frames", type=int, default=600, help="measured frames per run")
    ap.add_argument("--world", default=None, help="singleplayer world folder name or path (default: driver autoWorld)")
    ap.add_argument("--out-dir", default=str(DEFAULT_OUT_DIR), help="directory for raw bench JSON files, logs and runs.json")
    ap.add_argument("--timeout", type=float, default=420.0, help="seconds allowed per live run")
    ap.add_argument("--game-dir", default=str(DEFAULT_GAME_DIR), help="isolated Minecraft game dir for mc_launch.py")
    ap.add_argument("--mc-launch", default=str(DEFAULT_MC_LAUNCH), help="path to mc_launch.py")
    ap.add_argument("--mod-jar", default=None, help="Bloodstream loader JAR to stage (default: auto-detect NeoForge build)")
    ap.add_argument("--shaders-dir", default=str(DEFAULT_SHADERS_DIR), help="directory with the 30 .blood packs")
    ap.add_argument("--zips-dir", default=str(DEFAULT_ZIPS_DIR), help="directory with Modrinth zips, manifest.json and safety-report.json")
    ap.add_argument("--results-json", default=str(DEFAULT_RESULTS_JSON), help="output path for merged results JSON")
    ap.add_argument("--report-md", default=str(DEFAULT_REPORT_MD), help="output path for Markdown report")
    ap.add_argument("--width", type=int, default=1280, help="Minecraft window width")
    ap.add_argument("--height", type=int, default=832, help="Minecraft window height")
    ap.add_argument("--screenshot", action="store_true", help="ask the driver for a PNG screenshot per run")
    ap.add_argument("--extra-jvm-arg", action="append", default=[], help="extra JVM arg passed to mc_launch.py (repeatable)")
    ap.add_argument("--dry-run", action="store_true", help="print launch commands without running Minecraft or writing reports")
    ap.add_argument("--report-only", action="store_true", help="do not launch anything; rebuild results/report from existing raw JSONs")
    ap.add_argument("--fail-fast", action="store_true", help="stop the run list after the first failed run")
    return ap


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    args.modes = parse_modes(args.mode)
    args.out_dir = Path(args.out_dir).expanduser()
    args.game_dir = Path(args.game_dir).expanduser()
    args.mc_launch = Path(args.mc_launch).expanduser()
    args.shaders_dir = Path(args.shaders_dir).expanduser()
    args.zips_dir = Path(args.zips_dir).expanduser()
    results_json = Path(args.results_json).expanduser()
    report_md = Path(args.report_md).expanduser()
    args.profile = str(args.profile).strip().lower() or "pulse"

    if args.frames < 1 or args.warmup < 0:
        print("bench_runner: error: --frames must be >= 1 and --warmup >= 0", file=sys.stderr)
        return 2
    if args.render_distance < 2:
        print("bench_runner: error: --render-distance must be >= 2", file=sys.stderr)
        return 2
    if args.timeout < 30:
        print("bench_runner: error: --timeout must be >= 30 seconds", file=sys.stderr)
        return 2

    catalog = build_pack_catalog(args.shaders_dir, args.zips_dir)
    selected = resolve_packs(args.pack, catalog)
    jar: Path | None = None
    if args.mod_jar:
        jar = Path(args.mod_jar).expanduser()
        if not jar.is_file():
            print(f"bench_runner: error: --mod-jar not found: {jar}", file=sys.stderr)
            return 2
    else:
        jar = find_bloodstream_jar(REPO_ROOT)

    runs: list[dict[str, Any]] = []
    if args.report_only:
        runs = load_sidecar(args.out_dir)
        if not runs:
            runs = scan_raw_jsons(args.out_dir, catalog)
        runs = [refresh_record_from_json(r) for r in runs]
        # Refresh pack metadata from the catalog while keeping run fields.
        known = {p["id"]: p for p in catalog}
        for r in runs:
            p = known.get(str(r.get("packId")))
            if p:
                r["packRank"] = p["rank"]
                r["packName"] = p["name"]
                r["packSlug"] = p["slug"]
    else:
        args.out_dir.mkdir(parents=True, exist_ok=True)
        existing = load_sidecar(args.out_dir)
        plan: list[tuple[str, dict[str, Any]]] = []
        for mode in args.modes:
            for pack in selected:
                plan.append((mode, pack))

        if args.dry_run:
            print(f"bench_runner: dry run, {len(plan)} launch(es), repo={REPO_ROOT}")
            print(f"  game_dir={args.game_dir} mc_launch={args.mc_launch} mod_jar={jar}")
            for idx, (mode, pack) in enumerate(plan, 1):
                raw_out = args.out_dir / f"bench-{mode}-{safe_slug(pack['id'])}-{safe_slug(args.profile if mode != 'vanilla' else 'vanilla')}.json"
                log_path = args.out_dir / f"bench-{mode}-{safe_slug(pack['id'])}-{safe_slug(args.profile if mode != 'vanilla' else 'vanilla')}.log"
                cmd, warnings = build_command(args, mode, pack, raw_out, log_path, jar, REPO_ROOT)
                for w in warnings:
                    print(f"  warning: {w}")
                print(f"[{idx}/{len(plan)}] {mode} pack={pack['id']} (rank {pack['rank']})")
                print("  " + " ".join(shlex.quote(c) for c in cmd))
            return 0

        if not args.game_dir.is_dir():
            print(f"bench_runner: error: game dir does not exist: {args.game_dir} (run scripts/mc_setup_clean.py first)", file=sys.stderr)
            return 2
        if not args.mc_launch.is_file():
            print(f"bench_runner: error: mc_launch.py not found: {args.mc_launch}", file=sys.stderr)
            return 2

        # Render distance is a Minecraft option, not a bench property.
        try:
            changed = apply_render_distance(args.game_dir, args.render_distance)
            if changed:
                print(f"bench_runner: renderDistance set to {args.render_distance} in {args.game_dir / 'options.txt'}")
        except OSError as exc:
            print(f"bench_runner: warning: could not update options.txt render distance: {exc}", file=sys.stderr)

        total = len(plan)
        stopped_early = False
        for idx, (mode, pack) in enumerate(plan, 1):
            profile_tag = "vanilla" if mode == "vanilla" else args.profile
            stem = f"bench-{mode}-{safe_slug(pack['id'])}-{safe_slug(profile_tag)}"
            raw_out = args.out_dir / f"{stem}.json"
            log_path = args.out_dir / f"{stem}.log"
            record, warnings = make_run_record(args, mode, pack, raw_out, log_path, jar)
            cmd, _ = build_command(args, mode, pack, raw_out, log_path, jar, REPO_ROOT)
            for w in warnings:
                print(f"bench_runner: warning: {w}", file=sys.stderr)
            print(f"[{idx}/{total}] {mode} pack={pack['id']} profile={profile_tag} rd={args.render_distance} frames={args.frames} (timeout {args.timeout:.0f}s)")
            record = execute_run(args, record, cmd, raw_out, log_path)
            m = record.get("metrics") or {}
            if record["ok"]:
                print(f"  ok: avgFps={fmt_num(m.get('avgFps'))} 1%low={fmt_num(m.get('onePercentLowFps'))} avgMs={fmt_num(m.get('avgFrameMs'), 2)} swapMs={fmt_num(m.get('swapMs'), 3)} wall={record['wallSeconds']}s")
            else:
                print(f"  {record['status']}: {record.get('error')} (log: {log_path})", file=sys.stderr)
            runs.append(record)
            # Merge into sidecar by (mode, packId, profile); keep newest.
            existing = [r for r in existing if not (r.get("mode") == record["mode"] and r.get("packId") == record["packId"] and r.get("profile") == record["profile"])]
            existing.append(record)
            save_sidecar(args.out_dir, existing)
            if not record["ok"] and args.fail_fast:
                stopped_early = True
                break
        if stopped_early:
            runs = existing

    # Keep sidecar in sync when rebuilding from report-only.
    if args.report_only and runs:
        save_sidecar(args.out_dir, runs)

    # Report covers the full 30-pack catalog plus any pack referenced by runs.
    known_ids = {p["id"] for p in catalog}
    for r in runs:
        pid = str(r.get("packId"))
        if pid and pid not in known_ids:
            match = next((p for p in catalog if str(r.get("packRank")) == str(p["rank"])), None)
            if match:
                r["packId"] = match["id"]
    result = aggregate(runs, catalog, args)
    write_json(results_json, result)
    write_text(report_md, render_markdown(result))

    s = result["summary"]
    print("")
    print(f"bench_runner: wrote {results_json} and {report_md}")
    print(f"  runs: {s['totalRuns']} total, {s['okRuns']} ok, {s['failedRuns']} failed")
    for mode in MODES:
        b = s["byMode"][mode]
        print(f"  {mode:11s}: {b['okRuns']}/{b['runs']} ok, meanFps={fmt_num(b['avgFps'])}")
    print(f"  packs: {s['packSizesKb']['count']} .blood files, {fmt_num(s['packSizesKb']['total'], 1)} KB total")
    if s["safetyIssues"]:
        print(f"  safety flags: {len(s['safetyIssues'])}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())