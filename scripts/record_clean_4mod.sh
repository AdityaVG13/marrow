set -eu
WS="/Users/hona/repos/blood-shaders"
OUT="$WS/bench/demo-cut4"
SC="$OUT/scripts"
PM="$WS/bench/perf-mods"
PMODS=(--extra-mod "$PM/ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar" --extra-mod "$PM/ferritecore-7.0.3-neoforge.jar" --extra-mod "$PM/modernfix-neoforge-5.26.1+mc1.21.1.jar")
mkdir -p "$OUT" "$SC" "$OUT/audit" "$OUT/bench"

# 1. Wait politely for the user's background rustc builds (rune_runtime / etc.) to finish (max 12 min)
echo "=== Waiting for external rustc builds to finish (won't kill them) ==="
waited=0
while pgrep -x rustc >/dev/null 2>&1 || pgrep -x cargo >/dev/null 2>&1; do
  if [ "$waited" -ge 720 ]; then
    echo "TIMEOUT_RUSTC_STILL_RUNNING after ${waited}s"
    ps -Ao pid,pcpu,comm -r | head -n 6
    exit 0
  fi
  if [ $((waited % 60)) -eq 0 ]; then
    echo "  [${waited}s] rustc/cargo still active: $(ps -Ao pcpu,comm -r | grep -E 'rustc|cargo' | tr '\n' ' ' | cut -c1-120)"
  fi
  sleep 10
  waited=$((waited + 10))
done
echo "Machine CPU free after ${waited}s! Cooling fanless M4 Air for 20s..."
sleep 20
uptime

# Helper: run Bloodstream / Iris / Vanilla with IDENTICAL 4-mod baseline stack:
#   Sodium 0.6.13 + ImmediatelyFast 1.6.10 + FerriteCore 7.0.3 + ModernFix 5.26.1
run_mc() {
  local name="$1" mode="$2" w="$3" h="$4"
  echo "=== RUN $name ($mode, ${w}x${h} logical) ==="
  local iris_cfg="$WS/bench/mc-run/config/iris.properties"
  if [ -f "$iris_cfg" ]; then sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$iris_cfg" || true; fi
  local flags=()
  if [ "$mode" = "iris" ]; then
    flags=(--extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}")
  else
    flags=(--no-iris --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}")
  fi
  rm -f "$OUT/${name}.mp4" "$OUT/${name}.json" "$OUT/${name}.jsonl"
  python3 "$WS/scripts/mc_launch.py" \
    --offline --timeout 340 \
    --width "$w" --height "$h" \
    "${flags[@]}" \
    --jvm-arg=-Dbloodstream.bench=true \
    --jvm-arg=-Dbloodstream.bench.mode=demo \
    --jvm-arg=-Dbloodstream.bench.demoScript="$SC/${name}.json" \
    --jvm-arg=-Dbloodstream.bench.hideHand=true \
    --jvm-arg=-Dbloodstream.bench.hideHud=true \
    --jvm-arg=-Dbloodstream.bench.quit=true \
    --jvm-arg=-Dbloodstream.v4packs=true \
    --jvm-arg=-Dbloodstream.v4trans=true \
    --log "$OUT/${name}.log" > /dev/null 2>&1 || true
  if [ -f "$OUT/${name}.json" ]; then
    python3 -c "import json; d=json.load(open('$OUT/${name}.json')); print(' ', {k: round(v,2) if isinstance(v,float) else v for k,v in d.items() if k in ('avgFps','medianFps','p1LowFps','srcW','srcH','writtenFrames','droppedFrames','durationSec','irisLoadMs','irisOk')})"
  else
    echo "  MISSING SUMMARY!"
    grep -iE "ERROR|Exception|DEMO " "$OUT/${name}.log" | tail -n 8 || true
  fi
}

# 2. Generate demo scripts at NATIVE 1920x1080 physical (960x540 logical on 2x Retina, guiScale=2!)
python3 - <<'PY'
import json
from pathlib import Path
OUT = Path("/Users/hona/repos/blood-shaders/bench/demo-cut4")
SC = OUT / "scripts"
C2_SC = Path("/Users/hona/repos/blood-shaders/bench/demo-cut2/scripts")

# A. Clean unrecorded 4-mod FPS measurements (rd=24 moving sunset, 1920x1080 native!)
base_sav = json.loads((C2_SC / "c1_bs_sav_fps.json").read_text())
for tag, kw in [
    ("fps_van_1080_rd24",  {"irisZip": "VANILLA", "initialPack": 0, "warmupPacks": []}),
    ("fps_iris_1080_rd24", {"irisZip": "ComplementaryReimagined_r5.7.1.zip", "initialPack": -1, "warmupPacks": []}),
    ("fps_bs_1080_rd24",   {"initialPack": 1, "warmupPacks": [1]}),
    ("fps_bsl_1080_rd24",  {"initialPack": 3, "warmupPacks": [3]}),
    ("fps_van_1080_rd12",  {"renderDistance": 12, "irisZip": "VANILLA", "initialPack": 0, "warmupPacks": [], "camera": [base_sav["camera"][0]]}),
    ("fps_iris_1080_rd12", {"renderDistance": 12, "irisZip": "ComplementaryReimagined_r5.7.1.zip", "initialPack": -1, "warmupPacks": [], "camera": [base_sav["camera"][0]]}),
    ("fps_bs_1080_rd12",   {"renderDistance": 12, "initialPack": 1, "warmupPacks": [1], "camera": [base_sav["camera"][0]]}),
    ("fps_bs_1440_rd24",   {"initialPack": 1, "warmupPacks": [1]}),
]:
    d = dict(base_sav)
    d.update(kw)
    d["durationSec"] = 4.0
    d["noRecord"] = True
    d["captureMode"] = "realtime"
    d["guiScale"] = 2
    d["outMp4"] = str(OUT / f"{tag}.mp4")
    d["outMeta"] = str(OUT / f"{tag}.jsonl")
    d["outSummary"] = str(OUT / f"{tag}.json")
    (SC / f"{tag}.json").write_text(json.dumps(d, indent=2))

# B. Copy the 7 scenic video scripts, targeting 60fps fixed (crisp single hairline, 2x faster record -> cooler M4!)
#    and add 15 extra warmup settle frames by bumping initial warmupPacks so live drawer FPS starts cleanly high!
for name in ("c1_bs_sav", "c2_bs_sav_drawer", "c3_bs_moon_drawer", "c4_bs_snow_drawer", "c5_bs_coral", "c6_bs_nether", "c1_iris_sav"):
    d = json.loads((C2_SC / f"{name}.json").read_text())
    d["guiScale"] = 2
    if name != "c1_iris_sav":
        d["fps"] = 60
        d["captureMode"] = "fixed"
        d["warmupPacks"] = d.get("warmupPacks", [1]) + [d.get("initialPack", 1)] * 3
    else:
        d["fps"] = 60
        d["captureMode"] = "realtime"
    d["outMp4"] = str(OUT / f"{name}.mp4")
    d["outMeta"] = str(OUT / f"{name}.jsonl")
    d["outSummary"] = str(OUT / f"{name}.json")
    (SC / f"{name}.json").write_text(json.dumps(d, indent=2))
PY

# First run the fast 4-mod unrecorded FPS table (1920x1080 = 960x540 logical, plus 1440p check!)
echo "=== 4-MOD UNRECORDED IDLE BENCHMARKS ==="
run_mc "fps_van_1080_rd24"  "bs"   960 540
run_mc "fps_bs_1080_rd24"   "bs"   960 540
run_mc "fps_bsl_1080_rd24"  "bs"   960 540
run_mc "fps_iris_1080_rd24" "iris" 960 540
run_mc "fps_bs_1080_rd12"   "bs"   960 540
run_mc "fps_iris_1080_rd12" "iris" 960 540
run_mc "fps_van_1080_rd12"  "bs"   960 540
run_mc "fps_bs_1440_rd24"   "bs"   1280 720

# Also capture clean idle 4-mod v4-iter5 static rd=12 (2560x1440) parity & FPS for all 4 v4 packs!
echo "=== 4-MOD IDLE 2560x1440 RD=12 (Comp/Unbound/BSL/MakeUp) ==="
python3 "$WS/scripts/mc_launch.py" --offline --no-iris --timeout 240 --width 1280 --height 720 \
  --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}" \
  --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=bloodstream \
  --jvm-arg=-Dbloodstream.bench.packs=0,1,2,3,7 --jvm-arg=-Dbloodstream.bench.profile=pulse \
  --jvm-arg=-Dbloodstream.bench.renderDistance=12 --jvm-arg=-Dbloodstream.bench.warmup=30 --jvm-arg=-Dbloodstream.bench.frames=80 \
  --jvm-arg=-Dbloodstream.bench.world=blood_bench --jvm-arg=-Dbloodstream.bench.time=4500 \
  --jvm-arg=-Dbloodstream.bench.pos=16.5,84.0,-95.5,-88.0,5.0 \
  --jvm-arg=-Dbloodstream.bench.screenshots=false --jvm-arg=-Dbloodstream.bench.quit=true \
  --jvm-arg=-Dbloodstream.v4packs=true --jvm-arg=-Dbloodstream.bench.outDir="$OUT/bench/bs1440" \
  --log "$OUT/bench/bs1440.log" > /dev/null 2>&1 || true
for p in "$OUT/bench/bs1440"/bs_*.json; do
  [ -f "$p" ] && python3 -c "import json; d=json.load(open('$p')); print('  1440p rd12', '$p'.split('/')[-1], f'avg={d[\"avgFps\"]:.1f} med={d[\"medianFps\"]:.1f}')"
done

# Now record all 7 crisp native 1920x1080 60fps clips with the 4-mod stack (brief 10s cool pause between heavy clips!)
echo "=== RECORDING 7 NATIVE 1920x1080 60FPS 4-MOD CLIPS ==="
sleep 12
run_mc "c1_bs_sav"         "bs"   960 540
run_mc "c2_bs_sav_drawer"  "bs"   960 540
sleep 8
run_mc "c3_bs_moon_drawer" "bs"   960 540
run_mc "c4_bs_snow_drawer" "bs"   960 540
run_mc "c5_bs_coral"       "bs"   960 540
run_mc "c6_bs_nether"      "bs"   960 540
run_mc "c1_iris_sav"       "iris" 960 540

# Extract key audit frames (check drawer HUD FPS, layout at 960x540 guiScale=2, FX Bloom slider!)
ffmpeg -y -v error -ss 1.05 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit/c2_wipe.png" || true
ffmpeg -y -v error -ss 2.55 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit/c2_diag.png" || true
ffmpeg -y -v error -ss 5.80 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit/c2_van.png" || true
ffmpeg -y -v error -ss 3.72 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit/c3_moon.png" || true
ffmpeg -y -v error -ss 6.38 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit/c3_fx.png" || true
ffmpeg -y -v error -ss 1.30 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit/c4_snow.png" || true
echo "=== CUT 4 RECORDING COMPLETE ==="