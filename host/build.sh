#!/usr/bin/env bash
set -euo pipefail
HOST_DIR="$(cd "$(dirname "$0")" && pwd)"
BUILD_DIR="$HOST_DIR/build"
JAVAC="${JAVA_HOME:+$JAVA_HOME/bin/}javac"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
JAR="${JAVA_HOME:+$JAVA_HOME/bin/}jar"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/classes-bridge" "$BUILD_DIR/classes-agent/META-INF" "$BUILD_DIR/classes-test"

BRIDGE_SRC=(); while IFS= read -r f; do BRIDGE_SRC+=("$f"); done < <(find "$HOST_DIR/bridge" -name '*.java' | sort)
"$JAVAC" --release 8 -Xlint:-options -d "$BUILD_DIR/classes-bridge" "${BRIDGE_SRC[@]}"
"$JAR" --create --file "$BUILD_DIR/marrow-bridge.jar" -C "$BUILD_DIR/classes-bridge" .

AGENT_SRC=(); while IFS= read -r f; do AGENT_SRC+=("$f"); done < <(find "$HOST_DIR/agent" -name '*.java' | sort)
"$JAVAC" --release 25 -cp "$BUILD_DIR/marrow-bridge.jar" -d "$BUILD_DIR/classes-agent" "${AGENT_SRC[@]}"
cp "$BUILD_DIR/marrow-bridge.jar" "$BUILD_DIR/classes-agent/META-INF/marrow-bridge.jar"
cat > "$BUILD_DIR/MANIFEST.MF" <<'EOF'
Manifest-Version: 1.0
Premain-Class: com.marrow.host.MarrowAgent
Agent-Class: com.marrow.host.MarrowAgent
Can-Retransform-Classes: true
Can-Redefine-Classes: true
Enable-Native-Access: ALL-UNNAMED

EOF
"$JAR" --create --file "$BUILD_DIR/marrow-agent.jar" --manifest "$BUILD_DIR/MANIFEST.MF" -C "$BUILD_DIR/classes-agent" .

"$JAVAC" --release 25 -cp "$BUILD_DIR/marrow-bridge.jar:$BUILD_DIR/marrow-agent.jar" \
  -d "$BUILD_DIR/classes-test" "$HOST_DIR/test/com/marrow/host/HostSelfTest.java"

TOTAL_LOC=$(cat "${BRIDGE_SRC[@]}" "${AGENT_SRC[@]}" | wc -l | tr -d ' ')
echo "TOTAL LOC: $TOTAL_LOC (informational)"

"$JAVA" --enable-native-access=ALL-UNNAMED -ea \
  -cp "$BUILD_DIR/marrow-bridge.jar:$BUILD_DIR/marrow-agent.jar:$BUILD_DIR/classes-test" \
  com.marrow.host.HostSelfTest "$BUILD_DIR"

mkdir -p "$BUILD_DIR/smoke-game"
"$JAVA" --enable-native-access=ALL-UNNAMED "-javaagent:$BUILD_DIR/marrow-agent.jar" \
  "-Dmarrow.gamedir=$BUILD_DIR/smoke-game" -cp "$BUILD_DIR/classes-test" \
  com.marrow.host.HostSelfTest --agent-smoke

# Build and test unified multi-release host-core JARs
bash "$HOST_DIR/src/build-core.sh"

# Build and test bench-probe.jar when not already present
if [ -f "$HOST_DIR/probe/build.sh" ] && [ ! -f "$BUILD_DIR/bench-probe.jar" ]; then
  bash "$HOST_DIR/probe/build.sh"
fi

echo "[build] OK (all): $BUILD_DIR/marrow-bridge.jar, $BUILD_DIR/marrow-agent.jar, $BUILD_DIR/marrow-bridge-core.jar, $BUILD_DIR/marrow-agent-core.jar, $BUILD_DIR/bench-probe.jar"
