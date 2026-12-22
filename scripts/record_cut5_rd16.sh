set -eu
WS="/Users/hona/repos/blood-shaders"
OUT="$WS/bench/demo-cut5"
SC="$OUT/scripts"
PM="$WS/bench/perf-mods"
PMODS=(--extra-mod "$PM/ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar" --extra-mod "$PM/ferritecore-7.0.3-neoforge.jar" --extra-mod "$PM/modernfix-neoforge-5.26.1+mc1.21.1.jar")
rm -rf "$OUT/audit" && mkdir -p "$OUT" "$SC" "$OUT/audit" "$OUT/iris1080"

echo "=== CPU check ==="
uptime
ps -Ao pcpu,comm -r | head -n 5

# 1. Check Iris 1.8.12 4-mod @ 1920x1080 (960x540) rd=12 on all 4 v4 packs (fair apples-to-apples!)
run_iris_pack() {
  local zip="$1" stem="$2"
  sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$WS/bench/mc-run/config/iris.properties" 2>/dev/null || true
  echo "$zip" > "$OUT/iris1080/_one.txt"
  python3 "$WS/scripts/mc_launch.py" --offline --timeout 220 --width 960 --height 540 \
    --extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}" \
    --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=iris \
    --jvm-arg=-Dbloodstream.bench.irisList="$OUT/iris1080/_one.txt" \
    --jvm-arg=-Dbloodstream.bench.renderDistance=12 --jvm-arg=-Dbloodstream.bench.warmup=25 --jvm-arg=-Dbloodstream.bench.frames=60 \
    --jvm-arg=-Dbloodstream.bench.world=blood_bench --jvm-arg=-Dbloodstream.bench.time=4500 \
    --jvm-arg=-Dbloodstream.bench.pos=16.5,84.0,-95.5,-88.0,5.0 \
    --jvm-arg=-Dbloodstream.bench.screenshots=false --jvm-arg=-Dbloodstream.bench.quit=true \
    --jvm-arg=-Dbloodstream.bench.outDir="$OUT/iris1080" \
    --log "$OUT/iris1080/${stem}.log" > /dev/null 2>&1 || true
  local jp="$OUT/iris1080/iris_${stem}.json"
  if [ -f "$jp" ]; then
    python3 -c "import json; d=json.load(open('$jp')); print('  IRIS 1080 rd12', '$stem', f'avg={d[\"avgFps\"]:.1f} med={d[\"medianFps\"]:.1f} load={d.get(\"irisLoadMs\",0):.0f}ms')"
  fi
}

echo "=== Fair 4-mod Iris 1.8.12 @ 1920x1080 rd=12 ==="
run_iris_pack "ComplementaryReimagined_r5.7.1.zip" "ComplementaryReimagined_r5.7.1"
run_iris_pack "ComplementaryUnbound_r5.7.1.zip"    "ComplementaryUnbound_r5.7.1"
run_iris_pack "BSL_v10.1.1.zip"                    "BSL_v10.1.1"
run_iris_pack "MakeUp-UltraFast-9.4c.zip"          "MakeUp-UltraFast-9.4c"

# 2. Prepare rd=16 (256-block full horizon!) native 1920x1080 60fps demo scripts (gentle camera pan so live FPS stays 100+!)
python3 - <<'PY'
import json
from pathlib import Path
OUT = Path("/Users/hona/repos/blood-shaders/bench/demo-cut5")
SC = OUT / "scripts"
C2_SC = Path("/Users/hona/repos/blood-shaders/bench/demo-cut2/scripts")

# Unrecorded 4-mod rd=16 FPS on savanna sunset (Comp, BSL, Iris Comp, Vanilla)
base = json.loads((C2_SC / "c1_bs_sav_fps.json").read_text())
base["renderDistance"] = 16
base["guiScale"] = 2
base["durationSec"] = 4.6
base["noRecord"] = True
base["captureMode"] = "realtime"
# Gentle silky rotation/drift (stays well inside loaded 16-chunk zone, no chunk-gen spikes!)
base["camera"] = [
    {"t": 0.0, "x": 248.5, "y": 82.0, "z": 68.2, "yaw": 100.5, "pitch": 9.2},
    {"t": 4.6, "x": 244.5, "y": 81.4, "z": 66.8, "yaw": 95.5,  "pitch": 8.2},
]
for tag, kw in [
    ("fps_van_rd16",  {"irisZip": "VANILLA", "initialPack": 0, "warmupPacks": []}),
    ("fps_bs_rd16",   {"initialPack": 1, "warmupPacks": [1]}),
    ("fps_bsl_rd16",  {"initialPack": 3, "warmupPacks": [3]}),
    ("fps_iris_rd16", {"irisZip": "ComplementaryReimagined_r5.7.1.zip", "initialPack": -1, "warmupPacks": []}),
]:
    d = dict(base); d.update(kw)
    d["outMp4"] = str(OUT / f"{tag}.mp4")
    d["outMeta"] = str(OUT / f"{tag}.jsonl")
    d["outSummary"] = str(OUT / f"{tag}.json")
    (SC / f"{tag}.json").write_text(json.dumps(d, indent=2))

# Recorded 60fps clips at rd=16 (256-block full horizon!) native 1920x1080
for name in ("c1_bs_sav", "c2_bs_sav_drawer", "c3_bs_moon_drawer", "c4_bs_snow_drawer", "c1_iris_sav"):
    d = json.loads((C2_SC / f"{name}.json").read_text())
    d["renderDistance"] = 16
    d["guiScale"] = 2
    d["fps"] = 60
    if name in ("c1_bs_sav", "c1_iris_sav"):
        d["camera"] = base["camera"]
    if name == "c2_bs_sav_drawer":
        # Add 1.0s pause at start & keep gentle drift so FPS HUD starts cleanly at peak 100+ FPS!
        d["camera"] = [
            {"t": 0.0, "x": 247.5, "y": 81.6, "z": 67.8, "yaw": 99.0, "pitch": 8.8},
            {"t": 6.4, "x": 245.5, "y": 81.3, "z": 67.1, "yaw": 96.5, "pitch": 8.3},
        ]
    if name != "c1_iris_sav":
        d["captureMode"] = "fixed"
        init_p = d.get("initialPack", 1)
        d["warmupPacks"] = d.get("warmupPacks", [init_p]) + [init_p] * 4
    else:
        d["captureMode"] = "realtime"
    d["outMp4"] = str(OUT / f"{name}.mp4")
    d["outMeta"] = str(OUT / f"{name}.jsonl")
    d["outSummary"] = str(OUT / f"{name}.json")
    (SC / f"{name}.json").write_text(json.dumps(d, indent=2))
PY

run_mc() {
  local name="$1" mode="$2"
  echo "=== RUN $name ($mode, 1920x1080 rd=16) ==="
  sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$WS/bench/mc-run/config/iris.properties" 2>/dev/null || true
  local flags=()
  if [ "$mode" = "iris" ]; then
    flags=(--extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}")
  else
    flags=(--no-iris --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}")
  fi
  rm -f "$OUT/${name}.mp4" "$OUT/${name}.json" "$OUT/${name}.jsonl"
  python3 "$WS/scripts/mc_launch.py" --offline --timeout 300 --width 960 --height 540 \
    "${flags[@]}" \
    --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=demo \
    --jvm-arg=-Dbloodstream.bench.demoScript="$SC/${name}.json" \
    --jvm-arg=-Dbloodstream.bench.hideHand=true --jvm-arg=-Dbloodstream.bench.hideHud=true \
    --jvm-arg=-Dbloodstream.bench.quit=true --jvm-arg=-Dbloodstream.v4packs=true \
    --jvm-arg=-Dbloodstream.v4trans=true --log "$OUT/${name}.log" > /dev/null 2>&1 || true
  if [ -f "$OUT/${name}.json" ]; then
    python3 -c "import json; d=json.load(open('$OUT/${name}.json')); print(' ', {k: round(v,2) if isinstance(v,float) else v for k,v in d.items() if k in ('avgFps','medianFps','p1LowFps','writtenFrames','droppedFrames','irisLoadMs')})"
  fi
}

echo "=== Cool 15s then unrecorded rd=16 4-mod FPS ==="
sleep 15
run_mc "fps_van_rd16"  "bs"
run_mc "fps_bs_rd16"   "bs"
run_mc "fps_bsl_rd16"  "bs"
run_mc "fps_iris_rd16" "iris"

echo "=== Record rd=16 1920x1080 60fps clips ==="
sleep 10
run_mc "c1_bs_sav"         "bs"
run_mc "c2_bs_sav_drawer"  "bs"
run_mc "c3_bs_moon_drawer" "bs"
run_mc "c4_bs_snow_drawer" "bs"
run_mc "c1_iris_sav"       "iris"

# Check liveFps range in c2 & c3 & c4
for nm in c2_bs_sav_drawer c3_bs_moon_drawer c4_bs_snow_drawer; do
  python3 -c "import json; rows=[json.loads(l) for l in open('$OUT/${nm}.jsonl')]; fs=[r['liveFps'] for r in rows]; print('HUD $nm:', f'p25={sorted(fs)[len(fs)//4]:.0f} med={sorted(fs)[len(fs)//2]:.0f} p75={sorted(fs)[3*len(fs)//4]:.0f} max={max(fs):.0f}')" 2>/dev/null || true
done

# Audit keyframes (verify full endless 16-chunk horizon & HUD FPS!)
ffmpeg -y -v error -ss 2.0 -i "$OUT/c1_bs_sav.mp4" -frames:v 1 "$OUT/audit/c1_sav_rd16.png" || true
ffmpeg -y -v error -ss 2.55 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit/c2_diag.png" || true
ffmpeg -y -v error -ss 5.80 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit/c2_van.png" || true
ffmpeg -y -v error -ss 3.72 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit/c3_moon.png" || true
ffmpeg -y -v error -ss 1.30 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit/c4_snow.png" || true
echo "CUT 5 RECORD DONE"
uptime