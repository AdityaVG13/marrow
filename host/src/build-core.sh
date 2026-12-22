#!/usr/bin/env bash
set -euo pipefail

SRC_DIR="$(cd "$(dirname "$0")" && pwd)"
HOST_DIR="$(cd "$SRC_DIR/.." && pwd)"
REPO_ROOT="$(cd "$HOST_DIR/.." && pwd)"
BUILD_DIR="$HOST_DIR/build"
cd "$REPO_ROOT"

is_jdk25_bin() {
    local bin="$1"
    [ -n "$bin" ] && [ -x "$bin/javac" ] && [ -x "$bin/jar" ] && [ -x "$bin/java" ] || return 1
    "$bin/javac" -version 2>&1 | grep -Eq 'javac[[:space:]]+2[5-9]([[:space:].+-]|$)'
}

find_jdk25_bin() {
    local c
    local candidates=(
        "${MARROW_JDK25_HOME:+$MARROW_JDK25_HOME/bin}"
        "${JAVA_HOME:+$JAVA_HOME/bin}"
    )
    if [ -n "${MARROW_PRISM_DIR:-}" ]; then
        candidates+=(
            "$MARROW_PRISM_DIR/java/java-runtime-epsilon/bin"
            "$MARROW_PRISM_DIR/java/java-runtime-epsilon/java.bundle/Contents/Home/bin"
        )
    fi
    if [ "$(uname -s)" = "Darwin" ]; then
        candidates+=(
            "$HOME/Library/Application Support/PrismLauncher/java/java-runtime-epsilon/bin"
            "$HOME/Library/Application Support/PrismLauncher/java/java-runtime-epsilon/java.bundle/Contents/Home/bin"
            "/opt/homebrew/opt/openjdk@25/bin"
            "/usr/local/opt/openjdk@25/bin"
        )
        if [ -x /usr/libexec/java_home ]; then
            local mac25
            mac25="$(/usr/libexec/java_home -v 25 2>/dev/null || true)"
            [ -n "$mac25" ] && candidates+=("$mac25/bin")
        fi
    else
        candidates+=("$HOME/.local/share/PrismLauncher/java/java-runtime-epsilon/bin")
        for d in /usr/lib/jvm/*25* /opt/java/*25*; do
            [ -d "$d/bin" ] && candidates+=("$d/bin")
        done
    fi
    for c in "${candidates[@]}"; do
        if [ -n "$c" ] && is_jdk25_bin "$c"; then
            printf '%s\n' "$c"
            return 0
        fi
    done
    if command -v javac >/dev/null 2>&1; then
        c="$(dirname "$(command -v javac)")"
        if is_jdk25_bin "$c"; then
            printf '%s\n' "$c"
            return 0
        fi
    fi
    echo "JDK 25 not found. Set MARROW_JDK25_HOME or JAVA_HOME to a JDK 25 installation." >&2
    return 1
}

find_java8_bin() {
    local c
    local candidates=(
        "${MARROW_JAVA8_HOME:+$MARROW_JAVA8_HOME/bin/java}"
        "${JAVA8_HOME:+$JAVA8_HOME/bin/java}"
    )
    local tmp_base
    for tmp_base in "${TMPDIR:-/tmp}" "${TEMP:-}"; do
        if [ -n "$tmp_base" ] && [ -d "$tmp_base/opencode" ]; then
            for d in "$tmp_base/opencode"/jre8*; do
                [ -x "$d/bin/java" ] && candidates+=("$d/bin/java")
                for sub in "$d"/jre1.8*; do
                    [ -x "$sub/bin/java" ] && candidates+=("$sub/bin/java")
                done
            done
        fi
    done
    if [ "$(uname -s)" = "Darwin" ]; then
        candidates+=(
            "$HOME/Library/Application Support/PrismLauncher/java/jre-legacy/jre.bundle/Contents/Home/bin/java"
            "$HOME/Library/Application Support/PrismLauncher/java/jre-legacy/bin/java"
        )
        if [ -x /usr/libexec/java_home ]; then
            local mac8
            mac8="$(/usr/libexec/java_home -v 1.8 2>/dev/null || true)"
            [ -n "$mac8" ] && candidates+=("$mac8/bin/java")
        fi
    else
        candidates+=("$HOME/.local/share/PrismLauncher/java/jre-legacy/bin/java")
        for d in /usr/lib/jvm/*8* /opt/java/*8*; do
            [ -x "$d/bin/java" ] && candidates+=("$d/bin/java")
        done
    fi
    for c in "${candidates[@]}"; do
        if [ -n "$c" ] && [ -x "$c" ]; then
            if "$c" -version 2>&1 | grep -Eq 'version[[:space:]]+"1\.8\.'; then
                printf '%s\n' "$c"
                return 0
            fi
        fi
    done
    return 1
}

find_blood_bin() {
    local repo_root="$1"
    if [ -n "${MARROW_BLOOD:-}" ] && [ -f "$MARROW_BLOOD" ]; then
        printf '%s\n' "$MARROW_BLOOD"
        return 0
    fi
    local roots=()
    if [ -n "$repo_root" ]; then
        roots+=("$repo_root")
        if [ -f "$repo_root/.git" ]; then
            local line git_dir rel common_dir parent
            line="$(tr -d '\r\n' < "$repo_root/.git")"
            case "$line" in
                gitdir:*)
                    git_dir="${line#gitdir:}"
                    git_dir="${git_dir#"${git_dir%%[![:space:]]*}"}"
                    case "$git_dir" in
                        /*|[A-Za-z]:/*|[A-Za-z]:\\*) ;;
                        *) git_dir="$repo_root/$git_dir" ;;
                    esac
                    if [ -f "$git_dir/commondir" ]; then
                        rel="$(tr -d '\r\n' < "$git_dir/commondir")"
                        case "$rel" in
                            /*|[A-Za-z]:/*|[A-Za-z]:\\*) common_dir="$rel" ;;
                            *) common_dir="$git_dir/$rel" ;;
                        esac
                        if [ -d "$common_dir" ]; then
                            parent="$(cd "$common_dir/.." && pwd)"
                            [ -n "$parent" ] && roots+=("$parent")
                        fi
                    fi
                    ;;
            esac
        fi
    fi
    local r c
    for r in "${roots[@]}"; do
        for c in \
            "$r/.toolchain/blood/blood" \
            "$r/.toolchain/blood/bin/blood" \
            "$r/.toolchain/blood-win/bin/blood.exe"; do
            if [ -f "$c" ]; then
                printf '%s\n' "$c"
                return 0
            fi
        done
    done
    if command -v blood >/dev/null 2>&1; then
        command -v blood
        return 0
    fi
    return 1
}

JDK25_BIN="$(find_jdk25_bin)"
JAVAC="$JDK25_BIN/javac"
JAVA="$JDK25_BIN/java"
JAR="$JDK25_BIN/jar"
echo "[build-core] JDK 25: $JDK25_BIN"

# Static hygiene gate (zero LOC golf cap).
if LC_ALL=C grep -rn $'\xe2\x80\x94' "$SRC_DIR" >/dev/null 2>&1; then
    echo "Hygiene failure: U+2014 em dash found under $SRC_DIR" >&2
    exit 1
fi
if grep -rnE 'catch[[:space:]]*\([[:space:]]*Throwable[[:space:]]+[A-Za-z0-9_]+[[:space:]]*\)[[:space:]]*\{[[:space:]]*\}' "$SRC_DIR" --include='*.java' >/dev/null 2>&1; then
    echo "Hygiene failure: empty catch (Throwable) block under $SRC_DIR" >&2
    exit 1
fi
if grep -rnE '[A-Za-z]:\\Users\\' "$SRC_DIR" --include='*.java' >/dev/null 2>&1; then
    echo "Hygiene failure: hardcoded user path under $SRC_DIR" >&2
    exit 1
fi
for script in "$SRC_DIR/build-core.sh" "$SRC_DIR/build-core.ps1"; do
    if [ -f "$script" ] && LC_ALL=C grep -q $'\r' "$script"; then
        echo "Hygiene failure: CRLF line ending found in $script" >&2
        exit 1
    fi
done

# Clean only core artifacts so legacy host/build outputs remain untouched.
BRIDGE_CLASSES="$BUILD_DIR/core-classes-bridge"
AGENT_CLASSES="$BUILD_DIR/core-classes-agent"
AGENT25_CLASSES="$AGENT_CLASSES/META-INF/versions/25"
TEST_CLASSES="$BUILD_DIR/core-classes-test"
BRIDGE_JAR="$BUILD_DIR/marrow-bridge-core.jar"
AGENT_JAR="$BUILD_DIR/marrow-agent-core.jar"
MANIFEST="$BUILD_DIR/core-MANIFEST.MF"

rm -rf "$BRIDGE_CLASSES" "$AGENT_CLASSES" "$TEST_CLASSES" "$BRIDGE_JAR" "$AGENT_JAR" "$MANIFEST"
mkdir -p "$BRIDGE_CLASSES" "$AGENT25_CLASSES" "$TEST_CLASSES"

SRC_LIST_DIR="${TMPDIR:-/tmp}"
SRC_LIST_TMP="$(mktemp "${SRC_LIST_DIR%/}/marrow-build-core.XXXXXX")"
trap 'rm -f "$SRC_LIST_TMP"' EXIT

# 1. Compile marrow-bridge-core.jar (--release 8, java.base only).
BRIDGE_SRC=()
find "$SRC_DIR/bridge" -name '*.java' | sort > "$SRC_LIST_TMP"
while IFS= read -r f; do BRIDGE_SRC+=("$f"); done < "$SRC_LIST_TMP"
"$JAVAC" --release 8 -Xlint:all,-options -Werror -d "$BRIDGE_CLASSES" "${BRIDGE_SRC[@]}"
"$JAR" --create --file "$BRIDGE_JAR" -C "$BRIDGE_CLASSES" .
"$JAR" --validate --file "$BRIDGE_JAR"

# 2. Compile base hostcore classes (--release 8).
MAIN8_SRC=()
find "$SRC_DIR/main/java" -name '*.java' | sort > "$SRC_LIST_TMP"
while IFS= read -r f; do MAIN8_SRC+=("$f"); done < "$SRC_LIST_TMP"
"$JAVAC" --release 8 -Xlint:all,-options -Werror -cp "$BRIDGE_JAR" -d "$AGENT_CLASSES" "${MAIN8_SRC[@]}"

# 3. Compile Java 25 FFM overlay into META-INF/versions/25 (--release 25).
MAIN25_SRC=()
find "$SRC_DIR/main/java25" -name '*.java' | sort > "$SRC_LIST_TMP"
while IFS= read -r f; do MAIN25_SRC+=("$f"); done < "$SRC_LIST_TMP"
"$JAVAC" --release 25 -Xlint:all -Werror -cp "$BRIDGE_JAR:$AGENT_CLASSES" -d "$AGENT25_CLASSES" "${MAIN25_SRC[@]}"

# 4. Package multi-release marrow-agent-core.jar and validate it.
cp "$BRIDGE_JAR" "$AGENT_CLASSES/META-INF/marrow-bridge-core.jar"
printf 'Manifest-Version: 1.0\nMulti-Release: true\nPremain-Class: com.marrow.hostcore.HostCoreAgent\nAgent-Class: com.marrow.hostcore.HostCoreAgent\nMain-Class: com.marrow.hostcore.HostCoreAgent\nBoot-Class-Path: marrow-bridge-core.jar\nClass-Path: marrow-bridge-core.jar\nEnable-Native-Access: ALL-UNNAMED\n\n' > "$MANIFEST"
"$JAR" --create --file "$AGENT_JAR" --manifest "$MANIFEST" -C "$AGENT_CLASSES" .
"$JAR" --validate --file "$AGENT_JAR"

# 5. Compile all 41 hostcore test suites (--release 8).
TEST_SRC=()
find "$SRC_DIR/test" -name '*.java' | sort > "$SRC_LIST_TMP"
while IFS= read -r f; do TEST_SRC+=("$f"); done < "$SRC_LIST_TMP"
"$JAVAC" --release 8 -Xlint:all,-options -Werror -cp "$BRIDGE_JAR:$AGENT_JAR" -d "$TEST_CLASSES" "${TEST_SRC[@]}"

SUITES=(
    "com.marrow.hostcore.HostCoreRingTest"
    "com.marrow.hostcore.SymbolTableTest"
    "com.marrow.hostcore.PatcherV2Test"
    "com.marrow.hostcore.McptLowererTest"
    "com.marrow.hostcore.EventAndComponentTest"
    "com.marrow.hostcore.McComponentSerializersTest"
    "com.marrow.hostcore.ProxyHelpersTest"
    "com.marrow.hostcore.ProxyFactoryTest"
    "com.marrow.hostcore.ProxyEntityFactoryTest"
    "com.marrow.hostcore.InputDpiSyncTest"
    "com.marrow.hostcore.VesselAotRuntimeTest"
    "com.marrow.hostcore.VesselRuntimeTest"
    "com.marrow.hostcore.VesselPatchHooksTest"
    "com.marrow.hostcore.VesselConfigBridgeTest"
    "com.marrow.hostcore.VesselChunkIoTest"
    "com.marrow.hostcore.VesselStartupAccelTest"
    "com.marrow.hostcore.VesselCullBridgeTest"
    "com.marrow.hostcore.VesselHudCacheBridgeTest"
    "com.marrow.hostcore.VesselSimIoBridgeTest"
    "com.marrow.hostcore.VesselMmdl2ExporterTest"
    "com.marrow.hostcore.VesselChunkRenderDriverTest"
    "com.marrow.hostcore.VesselPerfBenchTest"
    "com.marrow.hostcore.VesselServerAccelTest"
    "com.marrow.hostcore.VesselLightSimTest"
    "com.marrow.hostcore.VesselSuiteTest"
    "com.marrow.hostcore.VirtualPackV2Test"
    "com.marrow.hostcore.CreativeTabBridgeTest"
    "com.marrow.hostcore.VanillaJeiTransferBridgeTest"
    "com.marrow.hostcore.VanillaPortBusBridgeTest"
    "com.marrow.hostcore.VanillaRegistryCatalogTest"
    "com.marrow.hostcore.ShaderGbufferBridgeTest"
    "com.marrow.hostcore.ShaderShadowPassDriverTest"
    "com.marrow.hostcore.NativeShaderBridgeTest"
    "com.marrow.hostcore.MinecraftAdapter17Test"
    "com.marrow.hostcore.MinecraftAdapter21Test"
    "com.marrow.hostcore.MinecraftAdapter26Test"
    "com.marrow.hostcore.HostWorldActionsTest"
    "com.marrow.hostcore.HostCoreRuntimeTest"
    "com.marrow.hostcore.HostCoreIntegrationTest"
    "com.marrow.hostcore.HostCoreLifecycleStressTest"
    "com.marrow.hostcore.CrossLangWireTest"
)

UNREGISTERED=()
HOSTCORE_TEST_DIR="$SRC_DIR/test/com/marrow/hostcore"
if [ -d "$HOSTCORE_TEST_DIR" ]; then
    find "$HOSTCORE_TEST_DIR" -maxdepth 1 -type f -name '*Test.java' | sort > "$SRC_LIST_TMP"
    while IFS= read -r f; do
        if tr '\r\n' '  ' < "$f" | grep -E '(^|[^A-Za-z0-9_])public[[:space:]]+static[[:space:]]+void[[:space:]]+main[[:space:]]*\(' >/dev/null; then
            base="$(basename "$f")"
            cls="com.marrow.hostcore.${base%.java}"
            found=0
            for s in "${SUITES[@]}"; do
                if [ "$s" = "$cls" ]; then
                    found=1
                    break
                fi
            done
            if [ "$found" -eq 0 ]; then
                UNREGISTERED+=("$base")
            fi
        fi
    done < "$SRC_LIST_TMP"
fi
if [ "${#UNREGISTERED[@]}" -gt 0 ]; then
    joined="${UNREGISTERED[0]}"
    for ((i = 1; i < ${#UNREGISTERED[@]}; i++)); do
        joined="$joined, ${UNREGISTERED[$i]}"
    done
    echo "[build-core] unregistered *Test.java: $joined"
fi

CROSS_ARGS=("--repo" "$REPO_ROOT")
if BLOOD_BIN="$(find_blood_bin "$REPO_ROOT")"; then
    echo "[build-core] Blood: $BLOOD_BIN (CrossLangWireTest --require-real)"
    CROSS_ARGS=("--require-real" "--repo" "$REPO_ROOT" "--blood" "$BLOOD_BIN")
else
    echo "[build-core] Blood not found; CrossLangWireTest will skip Blood dump"
fi

# 6. Run all 41 test suites on JDK 25 (default FFM) plus forced JNI checks and --self-test.
TEST_CP="$BRIDGE_JAR:$AGENT_JAR:$TEST_CLASSES"
for suite in "${SUITES[@]}"; do
    if [ "$suite" = "com.marrow.hostcore.CrossLangWireTest" ]; then
        "$JAVA" --enable-native-access=ALL-UNNAMED -ea -cp "$TEST_CP" "$suite" "${CROSS_ARGS[@]}"
    else
        "$JAVA" --enable-native-access=ALL-UNNAMED -ea -cp "$TEST_CP" "$suite"
    fi
done
for suite in "com.marrow.hostcore.HostCoreRingTest" "com.marrow.hostcore.HostCoreIntegrationTest" "com.marrow.hostcore.HostCoreLifecycleStressTest"; do
    "$JAVA" --enable-native-access=ALL-UNNAMED -ea -Dmarrow.backend=jni -cp "$TEST_CP" "$suite"
done
"$JAVA" --enable-native-access=ALL-UNNAMED -jar "$AGENT_JAR" --self-test

# 7. Run all 41 test suites and --self-test on JRE 8 if available.
if JAVA8="$(find_java8_bin)"; then
    echo "[build-core] JRE 8: $JAVA8"
    for suite in "${SUITES[@]}"; do
        if [ "$suite" = "com.marrow.hostcore.CrossLangWireTest" ]; then
            "$JAVA8" -ea -cp "$TEST_CP" "$suite" "${CROSS_ARGS[@]}"
        else
            "$JAVA8" -ea -cp "$TEST_CP" "$suite"
        fi
    done
    "$JAVA8" -jar "$AGENT_JAR" --self-test
elif [ "${MARROW_REQUIRE_JAVA8:-0}" = "1" ]; then
    echo "JRE 8 required (MARROW_REQUIRE_JAVA8=1) but not found. Set MARROW_JAVA8_HOME." >&2
    exit 1
else
    echo "[build-core] JRE 8 not found; skipping Java 8 runtime tests (set MARROW_JAVA8_HOME to enable)."
fi

BRIDGE_BYTES="$(wc -c < "$BRIDGE_JAR" | tr -d ' ')"
AGENT_BYTES="$(wc -c < "$AGENT_JAR" | tr -d ' ')"
echo "[build-core] OK: $BRIDGE_JAR ($BRIDGE_BYTES B), $AGENT_JAR ($AGENT_BYTES B)"
