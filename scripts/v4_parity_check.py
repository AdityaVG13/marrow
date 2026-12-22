#!/usr/bin/env python3
"""Run Bloodstream v4 dedicated packs at t=1500 and t=4500 and diff strictly against Iris 1.8.12 refs."""
import argparse, json, re, subprocess, sys
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")
REFS = WS / "bench" / "v4-refs"
DIFF = WS / "tools" / "strict_diff"
LAUNCH = WS / "scripts" / "mc_launch.py"

PACKS = [
    ("01", "comp-reimagined", "complementary-reimagined", "iris_ComplementaryReimagined_r5.7.1"),
    ("02", "comp-unbound", "complementary-unbound", "iris_ComplementaryUnbound_r5.7.1"),
    ("03", "bsl", "bsl-shaders", "iris_BSL_v10.1.1"),
    ("07", "makeup", "makeup-ultra-fast-shaders", "iris_MakeUp-UltraFast-9.4c"),
]

def run_time(out_root: Path, time_ticks: int, packs_csv: str, rd: int, frames: int, warmup: int, profile: str, fixed_t: float | None):
    out_dir = out_root / f"bs-t{time_ticks}"
    out_dir.mkdir(parents=True, exist_ok=True)
    cmd = [
        "python3", str(LAUNCH),
        "--offline", "--no-iris", "--timeout", "240",
        "--width", "1280", "--height", "720",
        "--extra-mod", str(WS / "dist" / "bloodstream-neoforge-1.0.0.jar"),
        "--jvm-arg=-Dbloodstream.bench=true",
        "--jvm-arg=-Dbloodstream.bench.mode=bloodstream",
        f"--jvm-arg=-Dbloodstream.bench.packs={packs_csv}",
        f"--jvm-arg=-Dbloodstream.bench.profile={profile}",
        f"--jvm-arg=-Dbloodstream.bench.renderDistance={rd}",
        f"--jvm-arg=-Dbloodstream.bench.warmup={warmup}",
        f"--jvm-arg=-Dbloodstream.bench.frames={frames}",
        "--jvm-arg=-Dbloodstream.bench.world=blood_bench",
        f"--jvm-arg=-Dbloodstream.bench.time={time_ticks}",
        "--jvm-arg=-Dbloodstream.bench.pos=16.5,84.0,-95.5,-88.0,5.0",
        "--jvm-arg=-Dbloodstream.bench.screenshots=true",
        "--jvm-arg=-Dbloodstream.bench.hideHand=true",
        "--jvm-arg=-Dbloodstream.bench.hideHud=true",
        "--jvm-arg=-Dbloodstream.bench.quit=true",
        "--jvm-arg=-Dbloodstream.v4packs=true",
        f"--jvm-arg=-Dbloodstream.bench.outDir={out_dir}",
        "--log", str(out_dir / "mc.log"),
    ]
    if fixed_t is not None:
        cmd.append(f"--jvm-arg=-Dbloodstream.bench.fixedTimeCounter={fixed_t}")
    # Ensure Iris disabled in mods? Note mc_launch puts mods in mc-run/mods; disable iris jar via --no-iris if supported!
    print(f"\n=== Running Bloodstream v4 t={time_ticks} packs={packs_csv} profile={profile} ===", flush=True)
    r = subprocess.run(cmd)
    log_p = out_dir / "mc.log"
    if log_p.exists():
        txt = log_p.read_text(errors="replace")
        errs = [l for l in txt.splitlines() if re.search(r"(ERROR|Shader compile|fallback|pack-noise|shaders-packs|v4|incomplete|glError|Exception)", l) and "Mixin" not in l]
        if errs:
            print(f"--- Log highlights ({len(errs)} lines, showing first 25) ---")
            for l in errs[:25]:
                print(" ", l[-180:])
    return out_dir, r.returncode

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(WS / "bench" / "v4-iter1"))
    ap.add_argument("--times", default="1500,4500")
    ap.add_argument("--packs", default="0,1,2,3,7")
    ap.add_argument("--rd", type=int, default=12)
    ap.add_argument("--frames", type=int, default=60)
    ap.add_argument("--warmup", type=int, default=30)
    ap.add_argument("--profile", default="pulse")
    ap.add_argument("--fixed-t", type=float, default=None)
    ap.add_argument("--diff-only", action="store_true")
    args = ap.parse_args()

    out_root = Path(args.out)
    out_root.mkdir(parents=True, exist_ok=True)
    times = [int(x) for x in args.times.split(",") if x.strip()]
    want_ranks = {int(x) for x in args.packs.split(",") if x.strip()}

    for t in times:
        if not args.diff_only:
            run_time(out_root, t, args.packs, args.rd, args.frames, args.warmup, args.profile, args.fixed_t)

    print("\n" + "=" * 112)
    print(f"{'TIME':>5} {'PACK':16s} {'MAE':>6} {'MAE%':>6} {'NONCLD%':>8} {'SSIM':>7} {'>12%':>6} {'dR':>6} {'dG':>6} {'dB':>6} {'BS_FPS':>7} {'IRIS':>6} {'X':>5}")
    print("-" * 112)
    summary = []
    for t in times:
        bs_dir = out_root / f"bs-t{t}"
        ref_dir = REFS / f"iris-t{t}"
        diff_dir = out_root / f"diffs-t{t}"
        diff_dir.mkdir(parents=True, exist_ok=True)
        van_p = bs_dir / f"bs_00_vanilla_{args.profile}.json"
        if van_p.exists():
            vj = json.load(open(van_p))
            print(f"{t:5d} {'vanilla':16s} {'—':>6} {'—':>6} {'—':>8} {'—':>7} {'—':>6} {'—':>6} {'—':>6} {'—':>6} {vj.get('avgFps',0):7.1f} {'—':>6} {'—':>5}")
        for nn, slug, id_slug, iris_stem in PACKS:
            if int(nn) not in want_ranks:
                continue
            ref_png = ref_dir / "shots" / f"{iris_stem}.png"
            test_png = bs_dir / "shots" / f"bs_{nn}_{id_slug}_{args.profile}.png"
            if not test_png.exists():
                cands = list((bs_dir / "shots").glob(f"bs_{nn}_*_{args.profile}.png"))
                if cands:
                    test_png = cands[0]
            if not ref_png.exists() or not test_png.exists():
                print(f"{t:5d} {slug:16s} MISSING ref={ref_png.exists()} test={test_png.exists()} ({test_png.name})")
                continue
            res = subprocess.run([str(DIFF), str(ref_png), str(test_png), str(diff_dir), slug], capture_output=True, text=True)
            dj_p = diff_dir / f"{slug}.json"
            if not dj_p.exists():
                print(f"{t:5d} {slug:16s} DIFF_ERR: {res.stderr.strip()[:120]}")
                continue
            dj = json.load(open(dj_p))
            bs_json = test_png.parent.parent / (test_png.stem + ".json")
            bs_fps = json.load(open(bs_json)).get("avgFps", 0) if bs_json.exists() else 0
            iris_json = ref_dir / f"{iris_stem}.json"
            iris_fps = json.load(open(iris_json)).get("avgFps", 0) if iris_json.exists() else 0
            spd = bs_fps / iris_fps if iris_fps > 0 else 0
            mae = dj.get("mae", 0)
            nc = dj.get("non_cloud_mae", dj.get("nonCloudMae", 0))
            print(f"{t:5d} {slug:16s} {mae:6.2f} {mae/2.55:5.2f}% {nc/2.55:7.2f}% {dj.get('ssim',0):7.4f} {dj.get('pctOver12',0):5.1f}% {dj.get('dR',0):+6.1f} {dj.get('dG',0):+6.1f} {dj.get('dB',0):+6.1f} {bs_fps:7.1f} {iris_fps:6.1f} {spd:4.2f}x")
            summary.append({"time": t, "slug": slug, "bs_fps": bs_fps, "iris_fps": iris_fps, "diff": dj})
    (out_root / "summary.json").write_text(json.dumps(summary, indent=2))
    print("=" * 112)

if __name__ == "__main__":
    main()