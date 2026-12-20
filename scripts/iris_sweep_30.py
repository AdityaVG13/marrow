#!/usr/bin/env python3
"""Crash-isolated, auto-resuming Iris 1.8.12 + Modrinth Top-30 benchmark runner.
Runs packs in batches via mc_launch.py; if a pack SIGSEGVs (e.g. Apple's
libGLProgrammability.dylib on 27_bloop), records the exact crash JSON, skips it,
and automatically resumes from the next pack until all 30 are accounted for!
"""
import argparse, json, os, re, subprocess, sys, time
from pathlib import Path

WS = Path("/Users/hona/repos/blood-shaders")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--list", default=str(WS / "bench/iris-top30.txt"))
    ap.add_argument("--out-dir", default=str(WS / "bench/iris-full30"))
    ap.add_argument("--helper-jar", default=str(WS / "bench/iris-bench-helper.jar"))
    ap.add_argument("--rd", type=int, default=12)
    ap.add_argument("--warmup", type=int, default=25)
    ap.add_argument("--frames", type=int, default=60)
    ap.add_argument("--batch-size", type=int, default=6)
    ap.add_argument("--timeout", type=int, default=260)
    ap.add_argument("--world", default="blood_bench")
    ap.add_argument("--time", type=int, default=1500)
    ap.add_argument("--pos", default="16.5,84.0,-95.5,-88.0,5.0")
    ap.add_argument("--shots", default="true")
    args = ap.parse_args()

    out = Path(args.out_dir)
    out.mkdir(parents=True, exist_ok=True)
    packs = [l.strip() for l in Path(args.list).read_text().splitlines() if l.strip()]

    # Run pure vanilla (Iris shaders off) once if missing
    if not (out / "vanilla.json").exists():
        print(f"=== [vanilla] rd={args.rd} ===", flush=True)
        cmd = [
            "python3", str(WS / "scripts/mc_launch.py"),
            "--offline", "--timeout", "180",
            "--width", "1280", "--height", "832",
            "--extra-mod", args.helper_jar,
            "-D" if False else "--jvm-arg=-Dbloodstream.bench=true",
            "--jvm-arg=-Dbloodstream.bench.mode=vanilla",
            f"--jvm-arg=-Dbloodstream.bench.renderDistance={args.rd}",
            f"--jvm-arg=-Dbloodstream.bench.warmup={args.warmup}",
            f"--jvm-arg=-Dbloodstream.bench.frames={args.frames}",
            f"--jvm-arg=-Dbloodstream.bench.world={args.world}",
            f"--jvm-arg=-Dbloodstream.bench.time={args.time}",
            f"--jvm-arg=-Dbloodstream.bench.pos={args.pos}",
            f"--jvm-arg=-Dbloodstream.bench.screenshots={args.shots}",
            "--jvm-arg=-Dbloodstream.bench.quit=true",
            f"--jvm-arg=-Dbloodstream.bench.outDir={out}",
            "--log", str(out / "mc-vanilla.log"),
        ]
        subprocess.run(cmd)

    def step_json(zip_name):
        stem = zip_name[:-4] if zip_name.endswith(".zip") else zip_name
        return out / f"iris_{stem}.json", f"iris_{stem}"

    def is_done(zip_name):
        p, _ = step_json(zip_name)
        if not p.exists():
            return False
        try:
            d = json.loads(p.read_text())
            if d.get("crashed") or d.get("irisFallback") or d.get("samples", 0) >= 10:
                return True
        except Exception:
            pass
        return False

    crashed = set()
    round_idx = 0
    while True:
        remaining = [z for z in packs if not is_done(z) and z not in crashed]
        if not remaining:
            break
        round_idx += 1
        batch = remaining[:args.batch_size]
        list_file = out / f"_batch_{round_idx}.txt"
        list_file.write_text("\n".join(batch) + "\n")
        log_file = out / f"mc-batch-{round_idx}.log"
        print(f"=== [batch {round_idx}] {len(batch)} packs: {batch[0]} .. {batch[-1]} ===", flush=True)
        # Ensure Iris starts disabled on launch so a previous crash doesn't crash boot
        iris_cfg = WS / "bench/mc-run/config/iris.properties"
        if iris_cfg.exists():
            txt = iris_cfg.read_text()
            txt = re.sub(r"enableShaders=.*", "enableShaders=false", txt)
            txt = re.sub(r"shaderPack=.*", "shaderPack=", txt)
            iris_cfg.write_text(txt)
        cmd = [
            "python3", str(WS / "scripts/mc_launch.py"),
            "--offline", "--timeout", str(args.timeout),
            "--width", "1280", "--height", "832",
            "--extra-mod", args.helper_jar,
            "--jvm-arg=-Dbloodstream.bench=true",
            "--jvm-arg=-Dbloodstream.bench.mode=iris",
            f"--jvm-arg=-Dbloodstream.bench.irisList={list_file}",
            "--jvm-arg=-Dbloodstream.bench.resume=true",
            f"--jvm-arg=-Dbloodstream.bench.renderDistance={args.rd}",
            f"--jvm-arg=-Dbloodstream.bench.warmup={args.warmup}",
            f"--jvm-arg=-Dbloodstream.bench.frames={args.frames}",
            f"--jvm-arg=-Dbloodstream.bench.world={args.world}",
            f"--jvm-arg=-Dbloodstream.bench.time={args.time}",
            f"--jvm-arg=-Dbloodstream.bench.pos={args.pos}",
            f"--jvm-arg=-Dbloodstream.bench.screenshots={args.shots}",
            "--jvm-arg=-Dbloodstream.bench.quit=true",
            f"--jvm-arg=-Dbloodstream.bench.outDir={out}",
            "--log", str(log_file),
        ]
        t0 = time.time()
        rc = subprocess.run(cmd).returncode
        dt = time.time() - t0
        # Find the first pack in batch that didn't produce a JSON -> culprit if rc != 0
        made_progress = False
        for z in batch:
            if is_done(z):
                made_progress = True
                continue
            # Check if log mentions this pack and a crash/SIGSEGV/timeout
            log_txt = log_file.read_text(errors="replace") if log_file.exists() else ""
            if rc != 0:
                culprit = z
                # Find the last "Using shaderpack:" in batch
                last_used = None
                for m in re.finditer(r"Using shaderpack:\s+(\S+)", log_txt):
                    if m.group(1) in batch and not is_done(m.group(1)):
                        last_used = m.group(1)
                if last_used:
                    culprit = last_used
                sig = "SIGSEGV" if "SIGSEGV" in log_txt else (f"TIMEOUT({args.timeout}s)" if rc in (124, 143, -15) else f"EXIT({rc})")
                frame = ""
                mf = re.search(r"Problematic frame:\s*\n#\s*(.+)", log_txt)
                if mf:
                    frame = mf.group(1).strip()
                err_msg = f"{sig} {frame}".strip()
                p, step = step_json(culprit)
                p.write_text(json.dumps({
                    "step": step, "irisPack": culprit, "crashed": True,
                    "irisOk": False, "irisFallback": True, "irisError": err_msg,
                    "exitCode": rc, "elapsedSec": round(dt, 1),
                    "avgFps": 0.0, "avgMs": 0.0, "p95Ms": 0.0, "p99Ms": 0.0,
                    "irisLoadMs": 0.0, "samples": 0, "rd": args.rd,
                }, indent=2))
                print(f"  !! CRASH recorded for {culprit}: {err_msg}", flush=True)
                crashed.add(culprit)
                made_progress = True
            break
        if not made_progress:
            # Mark first unfinished pack as stalled so loop can't spin forever
            z = next(z for z in batch if not is_done(z))
            p, step = step_json(z)
            p.write_text(json.dumps({
                "step": step, "irisPack": z, "crashed": True,
                "irisOk": False, "irisFallback": True, "irisError": "STALLED/NO_OUTPUT",
                "avgFps": 0.0, "avgMs": 0.0, "irisLoadMs": 0.0, "samples": 0, "rd": args.rd,
            }, indent=2))
            crashed.add(z)
            print(f"  !! STALL recorded for {z}", flush=True)

    # Print final summary table
    rows = []
    for z in packs:
        p, step = step_json(z)
        if p.exists():
            rows.append(json.loads(p.read_text()))
    (out / "iris-all-summary.json").write_text(json.dumps(rows, indent=2))
    ok = sum(1 for r in rows if not r.get("crashed") and not r.get("irisFallback"))
    fb = sum(1 for r in rows if r.get("irisFallback") and not r.get("crashed"))
    cr = sum(1 for r in rows if r.get("crashed"))
    print(f"\n=== IRIS SWEEP DONE (rd={args.rd}): {ok} OK, {fb} FALLBACK, {cr} CRASH / {len(packs)} ===")
    for r in rows:
        st = "CRASH" if r.get("crashed") else ("FAIL" if r.get("irisFallback") else "OK")
        print(f"  [{st:5s}] {r.get('irisPack','?'):38s} fps={r.get('avgFps',0):6.2f} p95={r.get('p95Ms',0):6.1f}ms load={r.get('irisLoadMs',0):7.1f}ms {str(r.get('irisError',''))[:45]}")

if __name__ == "__main__":
    main()