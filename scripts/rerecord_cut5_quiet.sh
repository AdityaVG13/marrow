set -eu
WS="/Users/hona/repos/blood-shaders"
OUT="$WS/bench/demo-cut5"
SC="$OUT/scripts"
PM="$WS/bench/perf-mods"
PMODS=(--extra-mod "$PM/ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar" --extra-mod "$PM/ferritecore-7.0.3-neoforge.jar" --extra-mod "$PM/modernfix-neoforge-5.26.1+mc1.21.1.jar")
mkdir -p "$OUT/audit-quiet"

# 1. Wait for 60s of SUSTAINED quiet (6 consecutive 10s samples: no compilers/java/ffmpeg + load1 < 3.0)
echo "=== Waiting for 60s of sustained quiet (load1 < 3.0, no rustc/cargo/clang/java/ffmpeg) ==="
streak=0
waited=0
while [ "$streak" -lt 6 ]; do
  busy=$(pgrep -x "rustc|cargo|clang|cc1|ld|lld|swiftc|xcodebuild|java|ffmpeg" 2>/dev/null || true)
  load1=$(sysctl -n vm.loadavg | awk '{print $2}')
  load_ok=$(awk -v l="$load1" 'BEGIN { print (l < 3.0) ? 1 : 0 }')
  if [ -z "$busy" ] && [ "$load_ok" -eq 1 ]; then
    streak=$((streak + 1))
    echo "  [${waited}s] quiet ${streak}/6 (load1=${load1})"
  else
    if [ "$streak" -gt 0 ] || [ $((waited % 30)) -eq 0 ]; then
      echo "  [${waited}s] busy (load1=${load1}, procs='$(echo "$busy" | tr '\n' ',' | sed 's/,$//')') — streak reset"
    fi
    streak=0
  fi
  if [ "$streak" -lt 6 ]; then
    if [ "$waited" -ge 1200 ]; then
      echo "TIMEOUT waiting for quiet after ${waited}s (load1=${load1})"
      ps -Ao pcpu,comm -r | head -n 8
      break
    fi
    sleep 10
    waited=$((waited + 10))
  fi
done

# 2. Fanless M4 Air thermal cooldown (120s completely idle)
echo "=== Quiet confirmed! Cooling fanless M4 Air for 120s... ==="
sleep 120
echo "=== Post-cooldown state ==="
uptime
pmset -g therm 2>&1 || true
ps -Ao pcpu,comm -r | head -n 5

# 3. Also prepare a quick rd=12 fallback script trio (only used if rd=16 pack=1 HUD med < 98)
python3 - <<'PY'
import json
from pathlib import Path
SC = Path("/Users/hona/repos/blood-shaders/bench/demo-cut5/scripts")
OUT = Path("/Users/hona/repos/blood-shaders/bench/demo-cut5")
for name in ("c2_bs_sav_drawer", "c3_bs_moon_drawer", "c4_bs_snow_drawer"):
    d = json.loads((SC / f"{name}.json").read_text())
    d["renderDistance"] = 12
    if name == "c2_bs_sav_drawer" and 0 not in d.get("warmupPacks", []):
        d["warmupPacks"] = [0] + d.get("warmupPacks", [])
    d["outMp4"] = str(OUT / f"{name}_rd12.mp4")
    d["outMeta"] = str(OUT / f"{name}_rd12.jsonl")
    d["outSummary"] = str(OUT / f"{name}_rd12.json")
    (SC / f"{name}_rd12.json").write_text(json.dumps(d, indent=2))
PY

run_mc() {
  local name="$1" mode="$2"
  local load_now=$(sysctl -n vm.loadavg | awk '{print $2}')
  echo "=== RUN $name ($mode, load1=${load_now}) ==="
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
    python3 - <<PY
import json
from collections import defaultdict
d = json.load(open("$OUT/${name}.json"))
print("  SUMMARY:", {k: round(v,2) if isinstance(v,float) else v for k,v in d.items() if k in ("avgFps","medianFps","p1LowFps","writtenFrames","droppedFrames","irisLoadMs")})
try:
    rows = [json.loads(l) for l in open("$OUT/${name}.jsonl")]
    by = defaultdict(list)
    for r in rows:
        if r.get("t",0) >= 0.25 and r.get("liveFps",0) > 0:
            by[r.get("pack",-1)].append(r["liveFps"])
    if by:
        parts = []
        for pk, vs in by.items():
            s = sorted(vs)
            parts.append(f"p{pk}:{s[0]:.0f}/{s[len(s)//2]:.0f}/{s[-1]:.0f}")
        print("  HUD(min/med/max):", " ".join(parts))
except FileNotFoundError:
    pass
PY
  else
    echo "  MISSING SUMMARY"
    grep -iE "ERROR|Exception" "$OUT/${name}.log" | tail -n 5 || true
  fi
}

# 4. Cool unrecorded 4-mod rd=16 verification (no disk write)
echo "=== COOL UNRECORDED 4-MOD RD=16 ==="
run_mc "fps_bs_rd16"   "bs"
sleep 15
run_mc "fps_van_rd16"  "bs"
sleep 15
run_mc "fps_iris_rd16" "iris"
sleep 25

# 5. Cool VideoToolbox recording of the 3 drawer clips at rd=16 (25s cool pause between clips!)
echo "=== COOL VIDEOTOOLBOX DRAWER CLIPS RD=16 ==="
run_mc "c2_bs_sav_drawer" "bs"
sleep 25
run_mc "c3_bs_moon_drawer" "bs"
sleep 25
run_mc "c4_bs_snow_drawer" "bs"

# Check if c2 pack=1 HUD median hit >= 98; if not, capture cool rd=12 trio too!
p1_med=$(python3 - <<'PY'
import json
rows = [json.loads(l) for l in open("/Users/hona/repos/blood-shaders/bench/demo-cut5/c2_bs_sav_drawer.jsonl")]
vs = sorted(r["liveFps"] for r in rows if r.get("t",0) >= 0.25 and r.get("pack") == 1 and r.get("liveFps",0) > 0)
print(f"{vs[len(vs)//2]:.1f}" if vs else "0.0")
PY
)
echo "c2 rd=16 pack=1 HUD median: ${p1_med} FPS"
need_rd12=$(awk -v m="$p1_med" 'BEGIN { print (m < 98.0) ? 1 : 0 }')
if [ "$need_rd12" -eq 1 ]; then
  echo "=== rd=16 pack=1 HUD < 98 during capture; cooling 40s & recording rd=12 drawer trio ==="
  sleep 40
  run_mc "c2_bs_sav_drawer_rd12" "bs"
  sleep 25
  run_mc "c3_bs_moon_drawer_rd12" "bs"
  sleep 25
  run_mc "c4_bs_snow_drawer_rd12" "bs"
  ffmpeg -y -v error -ss 0.45 -i "$OUT/c2_bs_sav_drawer_rd12.mp4" -frames:v 1 "$OUT/audit-quiet/c2_rd12_start.png" || true
  ffmpeg -y -v error -ss 2.55 -i "$OUT/c2_bs_sav_drawer_rd12.mp4" -frames:v 1 "$OUT/audit-quiet/c2_rd12_diag.png" || true
  ffmpeg -y -v error -ss 5.80 -i "$OUT/c2_bs_sav_drawer_rd12.mp4" -frames:v 1 "$OUT/audit-quiet/c2_rd12_van.png" || true
fi

# Extract audit frames for rd=16
ffmpeg -y -v error -ss 0.45 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c2_start.png" || true
ffmpeg -y -v error -ss 2.55 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c2_diag.png" || true
ffmpeg -y -v error -ss 5.80 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c2_van.png" || true
ffmpeg -y -v error -ss 0.45 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c3_start.png" || true
ffmpeg -y -v error -ss 3.72 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c3_moon.png" || true
ffmpeg -y -v error -ss 0.45 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c4_start.png" || true
ffmpeg -y -v error -ss 1.30 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit-quiet/c4_mid.png" || true

echo "=== QUIET RERECORD COMPLETE ==="
uptime
pmset -g therm 2>&1 || true