set -eu
WS="/Users/hona/repos/blood-shaders"
OUT="$WS/bench/demo-cut5"
SC="$OUT/scripts"
PM="$WS/bench/perf-mods"
PMODS=(--extra-mod "$PM/ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar" --extra-mod "$PM/ferritecore-7.0.3-neoforge.jar" --extra-mod "$PM/modernfix-neoforge-5.26.1+mc1.21.1.jar")
mkdir -p "$OUT/audit-vt"

echo "=== Waiting for external rustc/cargo builds to finish (max 15 min) ==="
waited=0
while pgrep -x rustc >/dev/null 2>&1 || pgrep -x cargo >/dev/null 2>&1; do
  if [ "$waited" -ge 900 ]; then
    echo "TIMEOUT_RUSTC after ${waited}s"
    exit 0
  fi
  if [ $((waited % 60)) -eq 0 ]; then
    echo "  [${waited}s] waiting: $(ps -Ao pcpu,comm -r | grep -E 'rustc|cargo' | tr '\n' ' ' | cut -c1-120)"
  fi
  sleep 10
  waited=$((waited + 10))
done
echo "CPU free after ${waited}s! Cooling 20s..."
sleep 20
uptime

run_mc() {
  local name="$1"
  echo "=== RUN $name (VideoToolbox + resetLive, 1920x1080 rd=16) ==="
  rm -f "$OUT/${name}.mp4" "$OUT/${name}.json" "$OUT/${name}.jsonl"
  python3 "$WS/scripts/mc_launch.py" --offline --no-iris --timeout 300 --width 960 --height 540 \
    --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}" \
    --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=demo \
    --jvm-arg=-Dbloodstream.bench.demoScript="$SC/${name}.json" \
    --jvm-arg=-Dbloodstream.bench.hideHand=true --jvm-arg=-Dbloodstream.bench.hideHud=true \
    --jvm-arg=-Dbloodstream.bench.quit=true --jvm-arg=-Dbloodstream.v4packs=true \
    --jvm-arg=-Dbloodstream.v4trans=true --log "$OUT/${name}.log" > /dev/null 2>&1 || true
  if [ -f "$OUT/${name}.json" ]; then
    python3 -c "import json; d=json.load(open('$OUT/${name}.json')); print(' ', {k: round(v,2) if isinstance(v,float) else v for k,v in d.items() if k in ('avgFps','medianFps','p1LowFps','writtenFrames','droppedFrames')})"
    python3 -c "import json; rows=[json.loads(l) for l in open('$OUT/${name}.jsonl') if json.loads(l).get('t',0)>=0.25]; fs=sorted(r['liveFps'] for r in rows if r.get('liveFps',0)>0); print('  HUD t>=0.25:', f'min={fs[0]:.0f} p25={fs[len(fs)//4]:.0f} med={fs[len(fs)//2]:.0f} p75={fs[3*len(fs)//4]:.0f} max={fs[-1]:.0f}') if fs else print('  HUD empty')"
  else
    echo "  MISSING SUMMARY"
    grep -iE "ERROR|Exception" "$OUT/${name}.log" | tail -n 6 || true
  fi
}

run_mc "c2_bs_sav_drawer"
sleep 8
run_mc "c3_bs_moon_drawer"
sleep 8
run_mc "c4_bs_snow_drawer"

ffmpeg -y -v error -ss 0.40 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit-vt/c2_start.png" || true
ffmpeg -y -v error -ss 2.55 -i "$OUT/c2_bs_sav_drawer.mp4" -frames:v 1 "$OUT/audit-vt/c2_diag.png" || true
ffmpeg -y -v error -ss 0.40 -i "$OUT/c3_bs_moon_drawer.mp4" -frames:v 1 "$OUT/audit-vt/c3_start.png" || true
ffmpeg -y -v error -ss 0.40 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit-vt/c4_start.png" || true
ffmpeg -y -v error -ss 1.30 -i "$OUT/c4_bs_snow_drawer.mp4" -frames:v 1 "$OUT/audit-vt/c4_mid.png" || true
echo "VT RERECORD DONE"
uptime
ps -Ao pcpu,comm -r | head -n 4