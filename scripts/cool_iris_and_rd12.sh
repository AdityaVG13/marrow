set -eu
WS="/Users/hona/repos/blood-shaders"
OUT="$WS/bench/demo-cut5"
SC="$OUT/scripts"
PM="$WS/bench/perf-mods"
PMODS=(--extra-mod "$PM/ImmediatelyFast-NeoForge-1.6.10+1.21.1.jar" --extra-mod "$PM/ferritecore-7.0.3-neoforge.jar" --extra-mod "$PM/modernfix-neoforge-5.26.1+mc1.21.1.jar")
COOL="$OUT/cool-rd12"
rm -rf "$COOL" && mkdir -p "$COOL/bs" "$COOL/iris"

echo "=== Wait briefly for load1 < 3.0 (max 5 min) + 60s cool ==="
waited=0
while true; do
  load1=$(sysctl -n vm.loadavg | awk '{print $2}')
  busy=$(pgrep -x "rustc|cargo|java|ffmpeg" 2>/dev/null || true)
  ok=$(awk -v l="$load1" 'BEGIN { print (l < 3.0) ? 1 : 0 }')
  if [ -z "$busy" ] && [ "$ok" -eq 1 ]; then
    echo "  [${waited}s] quiet (load1=${load1})"
    break
  fi
  if [ "$waited" -ge 300 ]; then
    echo "  [${waited}s] proceeding (load1=${load1})"
    break
  fi
  sleep 10
  waited=$((waited + 10))
done
sleep 45
uptime
ps -Ao pcpu,comm -r | head -n 4

# 1. Cool c1_iris_sav (rd=16, 1920x1080, VideoToolbox, realtime CFR) for 100% apples-to-apples opening clip
echo "=== 1. COOL c1_iris_sav (rd=16, 1920x1080) ==="
sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$WS/bench/mc-run/config/iris.properties" 2>/dev/null || true
rm -f "$OUT/c1_iris_sav.mp4" "$OUT/c1_iris_sav.json" "$OUT/c1_iris_sav.jsonl"
python3 "$WS/scripts/mc_launch.py" --offline --timeout 260 --width 960 --height 540 \
  --extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}" \
  --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=demo \
  --jvm-arg=-Dbloodstream.bench.demoScript="$SC/c1_iris_sav.json" \
  --jvm-arg=-Dbloodstream.bench.hideHand=true --jvm-arg=-Dbloodstream.bench.hideHud=true \
  --jvm-arg=-Dbloodstream.bench.quit=true --log "$OUT/c1_iris_sav.log" > /dev/null 2>&1 || true
python3 -c "import json; d=json.load(open('$OUT/c1_iris_sav.json')); print('  c1_iris_sav:', {k: round(v,2) if isinstance(v,float) else v for k,v in d.items() if k in ('avgFps','medianFps','p1LowFps','writtenFrames','uniqueCaptures','irisLoadMs')})"
sleep 20

# 2. Cool rd=12 4-mod 1080p Bloodstream (0,1,2,3,7)
echo "=== 2. COOL RD=12 4-MOD 1080p BLOODSTREAM (0,1,2,3,7) ==="
python3 "$WS/scripts/mc_launch.py" --offline --no-iris --timeout 220 --width 960 --height 540 \
  --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}" \
  --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=bloodstream \
  --jvm-arg=-Dbloodstream.bench.packs=0,1,2,3,7 --jvm-arg=-Dbloodstream.bench.profile=pulse \
  --jvm-arg=-Dbloodstream.bench.renderDistance=12 --jvm-arg=-Dbloodstream.bench.warmup=30 --jvm-arg=-Dbloodstream.bench.frames=90 \
  --jvm-arg=-Dbloodstream.bench.world=blood_bench --jvm-arg=-Dbloodstream.bench.time=4500 \
  --jvm-arg=-Dbloodstream.bench.pos=16.5,84.0,-95.5,-88.0,5.0 \
  --jvm-arg=-Dbloodstream.bench.screenshots=false --jvm-arg=-Dbloodstream.bench.quit=true \
  --jvm-arg=-Dbloodstream.v4packs=true --jvm-arg=-Dbloodstream.bench.outDir="$COOL/bs" \
  --log "$COOL/bs.log" > /dev/null 2>&1 || true
for p in "$COOL/bs"/bs_*.json; do
  [ -f "$p" ] && python3 -c "import json; d=json.load(open('$p')); print('  BS  1080 rd12', '$p'.split('/')[-1], f'avg={d[\"avgFps\"]:.1f} med={d[\"medianFps\"]:.1f}')"
done
sleep 20

# 3. Cool rd=12 4-mod 1080p Iris (4 packs)
echo "=== 3. COOL RD=12 4-MOD 1080p IRIS ==="
for pair in \
  "ComplementaryReimagined_r5.7.1.zip:ComplementaryReimagined_r5.7.1" \
  "ComplementaryUnbound_r5.7.1.zip:ComplementaryUnbound_r5.7.1" \
  "BSL_v10.1.1.zip:BSL_v10.1.1" \
  "MakeUp-UltraFast-9.4c.zip:MakeUp-UltraFast-9.4c"; do
  zip="${pair%%:*}"; stem="${pair##*:}"
  sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$WS/bench/mc-run/config/iris.properties" 2>/dev/null || true
  echo "$zip" > "$COOL/iris/_one.txt"
  python3 "$WS/scripts/mc_launch.py" --offline --timeout 220 --width 960 --height 540 \
    --extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}" \
    --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=iris \
    --jvm-arg=-Dbloodstream.bench.irisList="$COOL/iris/_one.txt" \
    --jvm-arg=-Dbloodstream.bench.renderDistance=12 --jvm-arg=-Dbloodstream.bench.warmup=25 --jvm-arg=-Dbloodstream.bench.frames=60 \
    --jvm-arg=-Dbloodstream.bench.world=blood_bench --jvm-arg=-Dbloodstream.bench.time=4500 \
    --jvm-arg=-Dbloodstream.bench.pos=16.5,84.0,-95.5,-88.0,5.0 \
    --jvm-arg=-Dbloodstream.bench.screenshots=false --jvm-arg=-Dbloodstream.bench.quit=true \
    --jvm-arg=-Dbloodstream.bench.outDir="$COOL/iris" \
    --log "$COOL/iris/${stem}.log" > /dev/null 2>&1 || true
  jp="$COOL/iris/iris_${stem}.json"
  [ -f "$jp" ] && python3 -c "import json; d=json.load(open('$jp')); print('  IRIS 1080 rd12', '$stem', f'avg={d[\"avgFps\"]:.1f} med={d[\"medianFps\"]:.1f} load={d.get(\"irisLoadMs\",0):.0f}ms')"
  sleep 10
done

# 4. Cool rd=24 4-mod 1080p moving sunset unrecorded (BS vs Iris vs Vanilla)
echo "=== 4. COOL RD=24 4-MOD 1080p MOVING SUNSET (unrecorded) ==="
sleep 15
for nm in fps_bs_1080_rd24 fps_van_1080_rd24 fps_iris_1080_rd24; do
  mode="bs"; [ "$nm" = "fps_iris_1080_rd24" ] && mode="iris"
  sed -i '' 's/^enableShaders=.*/enableShaders=false/' "$WS/bench/mc-run/config/iris.properties" 2>/dev/null || true
  flags=(--no-iris --extra-mod "$WS/dist/bloodstream-neoforge-1.0.0.jar" "${PMODS[@]}")
  [ "$mode" = "iris" ] && flags=(--extra-mod "$WS/bench/iris-bench-helper.jar" "${PMODS[@]}")
  python3 "$WS/scripts/mc_launch.py" --offline --timeout 220 --width 960 --height 540 "${flags[@]}" \
    --jvm-arg=-Dbloodstream.bench=true --jvm-arg=-Dbloodstream.bench.mode=demo \
    --jvm-arg=-Dbloodstream.bench.demoScript="$WS/bench/demo-cut4/scripts/${nm}.json" \
    --jvm-arg=-Dbloodstream.bench.quit=true --jvm-arg=-Dbloodstream.v4packs=true \
    --log "$COOL/${nm}.log" > /dev/null 2>&1 || true
  cp -f "$WS/bench/demo-cut4/${nm}.json" "$COOL/${nm}.json"
  python3 -c "import json; d=json.load(open('$COOL/${nm}.json')); print('  1080 rd24 $nm:', f'avg={d[\"avgFps\"]:.1f} med={d[\"medianFps\"]:.1f} p1={d[\"p1LowFps\"]:.1f}')"
  sleep 10
done

# 5. Also grab 1 audit frame from c5_coral, c6_nether, and new c1_iris_sav + c1_bs_sav
ffmpeg -y -v error -ss 1.5 -i "$OUT/c1_iris_sav.mp4" -frames:v 1 "$OUT/audit-quiet/c1_iris_cool.png" || true
ffmpeg -y -v error -ss 1.5 -i "$OUT/c1_bs_sav.mp4" -frames:v 1 "$OUT/audit-quiet/c1_bs_cool.png" || true
ffmpeg -y -v error -ss 1.0 -i "$WS/bench/demo-cut4/c5_bs_coral.mp4" -frames:v 1 "$OUT/audit-quiet/c5_coral.png" || true
ffmpeg -y -v error -ss 1.0 -i "$WS/bench/demo-cut4/c6_bs_nether.mp4" -frames:v 1 "$OUT/audit-quiet/c6_nether.png" || true

echo "=== COOL IRIS + RD12/RD24 COMPLETE ==="
uptime