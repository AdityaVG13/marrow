#!/usr/bin/env bash
# install-mac.sh - install Bloodstream into a Minecraft 1.21.1 instance on macOS (Apple Silicon M4 Air).
#
# Installs:
#   * Bloodstream CLI                  -> <game>/config/bloodshaders/bin/bloodstream
#   * libbloodstream.dylib             -> <game>/config/bloodshaders/native/libbloodstream.dylib
#   * AOT unified atlas (32 slots)     -> <game>/config/bloodshaders/atlas/
#   * all 30 .blood shaderpacks        -> <game>/config/bloodshaders/packs/
#   * chosen loader JAR                -> <game>/mods/bloodshaders-<loader>-*.jar
#   * install manifest                 -> <game>/config/bloodshaders/config.json
#
# Usage:
#   scripts/install-mac.sh [options]
#
# Options:
#   --game-dir DIR       Minecraft instance dir (default: $MINECRAFT_DIR or
#                        "$HOME/Library/Application Support/minecraft")
#   --loader NAME        neoforge (default) | fabric | forge
#   --jar PATH           explicit loader mod JAR (overrides discovery)
#   --profile NAME       flash|pulse(default)|artery|crimson|overdrive, or 0..4
#   --repo DIR           repo root (default: parent of this script)
#   --shaders-dir DIR    directory containing *.blood files (default: <repo>/shaders)
#   --atlas-out DIR      atlas build output (default: <repo>/dist/atlas)
#   --no-compile         reuse existing atlas in --atlas-out (skip compile-atlas)
#   --no-jar             skip installing the loader JAR
#   --allow-partial      do not fail when fewer than 30 .blood packs are present
#   -h, --help           show this help
#
# The script only writes inside the chosen game dir and <repo>/dist/atlas.
# It never touches PrismLauncher and never runs anything on a remote machine.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd -P)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd -P)"
GAME_DIR="${MINECRAFT_DIR:-$HOME/Library/Application Support/minecraft}"
LOADER="neoforge"
JAR_PATH=""
PROFILE_RAW="pulse"
SHADERS_DIR=""
ATLAS_OUT=""
NO_COMPILE=0
NO_JAR=0
ALLOW_PARTIAL=0

info()  { printf '  %s\n' "$*"; }
step()  { printf '== %s ==\n' "$*"; }
ok()    { printf '  OK %s\n' "$*"; }
warn()  { printf '  !! %s\n' "$*" >&2; }
die()   { printf 'install-mac: error: %s\n' "$*" >&2; exit 1; }

usage() {
  sed -n '2,32p' "$0" | sed 's/^# \{0,1\}//'
}

while [ $# -gt 0 ]; do
  case "$1" in
    --game-dir)       [ $# -ge 2 ] || die "--game-dir needs a value"; GAME_DIR="$2"; shift 2 ;;
    --game-dir=*)     GAME_DIR="${1#*=}"; shift ;;
    --loader)         [ $# -ge 2 ] || die "--loader needs a value"; LOADER="$2"; shift 2 ;;
    --loader=*)       LOADER="${1#*=}"; shift ;;
    --jar)            [ $# -ge 2 ] || die "--jar needs a value"; JAR_PATH="$2"; shift 2 ;;
    --jar=*)          JAR_PATH="${1#*=}"; shift ;;
    --profile)        [ $# -ge 2 ] || die "--profile needs a value"; PROFILE_RAW="$2"; shift 2 ;;
    --profile=*)      PROFILE_RAW="${1#*=}"; shift ;;
    --repo)           [ $# -ge 2 ] || die "--repo needs a value"; REPO_DIR="$2"; shift 2 ;;
    --repo=*)         REPO_DIR="${1#*=}"; shift ;;
    --shaders-dir)    [ $# -ge 2 ] || die "--shaders-dir needs a value"; SHADERS_DIR="$2"; shift 2 ;;
    --shaders-dir=*)  SHADERS_DIR="${1#*=}"; shift ;;
    --atlas-out)      [ $# -ge 2 ] || die "--atlas-out needs a value"; ATLAS_OUT="$2"; shift 2 ;;
    --atlas-out=*)    ATLAS_OUT="${1#*=}"; shift ;;
    --no-compile)     NO_COMPILE=1; shift ;;
    --no-jar)         NO_JAR=1; shift ;;
    --allow-partial)  ALLOW_PARTIAL=1; shift ;;
    -h|--help)        usage; exit 0 ;;
    *)                die "unknown option: $1 (try --help)" ;;
  esac
done

case "$LOADER" in
  neoforge|fabric|forge) ;;
  *) die "--loader must be neoforge, fabric or forge (got '$LOADER')" ;;
esac

PROFILE_KEY="$(printf '%s' "$PROFILE_RAW" | tr '[:upper:]' '[:lower:]')"
case "$PROFILE_KEY" in
  flash|turbo|0)         PROFILE_NAME="flash";     PROFILE_INDEX=0 ;;
  pulse|zerocost|1)      PROFILE_NAME="pulse";     PROFILE_INDEX=1 ;;
  artery|air60|2)        PROFILE_NAME="artery";    PROFILE_INDEX=2 ;;
  crimson|faithful|3)    PROFILE_NAME="crimson";   PROFILE_INDEX=3 ;;
  overdrive|4)           PROFILE_NAME="overdrive"; PROFILE_INDEX=4 ;;
  *) die "unknown --profile '$PROFILE_RAW' (use flash|pulse|artery|crimson|overdrive or 0..4)" ;;
esac

REPO_DIR="$(cd "$REPO_DIR" && pwd -P)" || die "repo dir not found: $REPO_DIR"
[ -n "$SHADERS_DIR" ] || SHADERS_DIR="$REPO_DIR/shaders"
[ -n "$ATLAS_OUT" ] || ATLAS_OUT="$REPO_DIR/dist/atlas"
GAME_DIR="${GAME_DIR/#\~/$HOME}"

CLI_SRC="$REPO_DIR/compiler/build/bloodstream"
DYLIB_SRC="$REPO_DIR/compiler/build/libbloodstream.dylib"

step "Bloodstream macOS installer"
printf '  Repo:      %s\n' "$REPO_DIR"
printf '  Instance:  %s\n' "$GAME_DIR"
printf '  Loader:    %s\n' "$LOADER"
printf '  Profile:   %s (%s)\n' "$PROFILE_NAME" "$PROFILE_INDEX"

step "1/6 Check toolchain artifacts"
[ -f "$CLI_SRC" ]   || die "missing Bloodstream CLI: $CLI_SRC (build compiler/ first with Blood 0.0.13)"
[ -x "$CLI_SRC" ]   || chmod +x "$CLI_SRC" 2>/dev/null || true
[ -f "$DYLIB_SRC" ] || die "missing native library: $DYLIB_SRC (build compiler/core as cdylib first)"
ok "CLI:   $CLI_SRC"
ok "Dylib: $DYLIB_SRC"
CLI_VER="$("$CLI_SRC" --version 2>/dev/null || "$CLI_SRC" version 2>/dev/null || true)"
if [ -n "$CLI_VER" ]; then
  info "version: $(printf '%s' "$CLI_VER" | head -n 1)"
fi

[ -d "$SHADERS_DIR" ] || die "shaders dir not found: $SHADERS_DIR"
PACK_FILES=()
while IFS= read -r f; do
  PACK_FILES+=("$f")
done < <(find "$SHADERS_DIR" -maxdepth 1 -type f -name '*.blood' | LC_ALL=C sort)
PACK_COUNT=${#PACK_FILES[@]}
[ "$PACK_COUNT" -gt 0 ] || die "no .blood packs found in $SHADERS_DIR"
if [ "$PACK_COUNT" -lt 30 ] && [ "$ALLOW_PARTIAL" -eq 0 ]; then
  die "expected 30 .blood packs, found $PACK_COUNT in $SHADERS_DIR (pass --allow-partial to continue)"
fi
[ "$PACK_COUNT" -eq 30 ] || warn "found $PACK_COUNT .blood pack(s); expected 30"
ok "Discovered $PACK_COUNT .blood pack(s)"

step "2/6 Compile unified atlas (all 30 packs -> 32 slots)"
ATLAS_READY=0
if [ "$NO_COMPILE" -eq 1 ]; then
  [ -f "$ATLAS_OUT/atlas.json" ] || die "--no-compile set but $ATLAS_OUT/atlas.json does not exist"
  ATLAS_READY=1
  info "Reusing existing atlas at $ATLAS_OUT"
else
  mkdir -p "$(dirname "$ATLAS_OUT")"
  if "$CLI_SRC" compile-atlas "$SHADERS_DIR" -o "$ATLAS_OUT"; then
    if [ -f "$ATLAS_OUT/atlas.json" ]; then
      ATLAS_READY=1
      ok "Compiled atlas -> $ATLAS_OUT"
    else
      warn "compile-atlas exited 0 but $ATLAS_OUT/atlas.json is missing"
    fi
  else
    warn "compile-atlas failed"
  fi
  if [ "$ATLAS_READY" -eq 0 ] && [ -f "$ATLAS_OUT/atlas.json" ]; then
    warn "Using previously built atlas at $ATLAS_OUT"
    ATLAS_READY=1
  fi
fi
[ "$ATLAS_READY" -eq 1 ] || die "atlas unavailable: $ATLAS_OUT/atlas.json"
for req in atlas.json textures/blood_tod_atlas.png textures/blood_grade_atlas.png textures/blood_noise.png; do
  [ -f "$ATLAS_OUT/$req" ] || warn "atlas is missing expected file: $req"
done
ATLAS_FILES=$(find "$ATLAS_OUT" -type f | wc -l | tr -d ' ')
ATLAS_SIZE=$(du -sk "$ATLAS_OUT" | awk '{print $1}')
ok "Atlas ready: $ATLAS_FILES file(s), ${ATLAS_SIZE} KB"

step "3/6 Resolve loader JAR"
RESOLVED_JAR=""
if [ "$NO_JAR" -eq 1 ]; then
  info "Skipping loader JAR install (--no-jar)"
elif [ -n "$JAR_PATH" ]; then
  [ -f "$JAR_PATH" ] || die "mod JAR not found: $JAR_PATH"
  RESOLVED_JAR="$(cd "$(dirname "$JAR_PATH")" && pwd -P)/$(basename "$JAR_PATH")"
else
  for dir in "$REPO_DIR/mod/$LOADER/build/libs" "$REPO_DIR/mod/dist" "$REPO_DIR/dist"; do
    [ -d "$dir" ] || continue
    cand="$(ls -t "$dir"/bloodshaders-"$LOADER"-*.jar "$dir"/bloodshaders-*.jar 2>/dev/null \
      | grep -Ev '(-sources|-javadoc|-dev|-plain|-slim|original-)\.jar$' | head -n 1 || true)"
    if [ -n "$cand" ] && [ -f "$cand" ]; then
      RESOLVED_JAR="$cand"
      break
    fi
  done
fi
if [ "$NO_JAR" -eq 0 ]; then
  [ -n "$RESOLVED_JAR" ] || die "no Bloodstream $LOADER JAR found (build mod/$LOADER first, pass --jar PATH, or --no-jar)"
  ok "Loader JAR: $(basename "$RESOLVED_JAR")"
fi

step "4/6 Install into Minecraft instance"
mkdir -p "$GAME_DIR" || die "cannot create game dir: $GAME_DIR"
CFG_ROOT="$GAME_DIR/config/bloodshaders"
PACKS_DST="$CFG_ROOT/packs"
ATLAS_DST="$CFG_ROOT/atlas"
NATIVE_DST="$CFG_ROOT/native"
BIN_DST="$CFG_ROOT/bin"
MODS_DST="$GAME_DIR/mods"
mkdir -p "$PACKS_DST" "$NATIVE_DST" "$BIN_DST" "$MODS_DST" "$GAME_DIR/shaderpacks"

# Packs: replace with exactly the current clean-room set.
find "$PACKS_DST" -mindepth 1 -maxdepth 1 -exec rm -rf {} +
for f in "${PACK_FILES[@]}"; do
  cp -p "$f" "$PACKS_DST/"
done
ok "Installed $PACK_COUNT pack(s) -> $PACKS_DST"

# Atlas: clean replace.
rm -rf "$ATLAS_DST"
cp -R "$ATLAS_OUT" "$ATLAS_DST"
ok "Installed atlas -> $ATLAS_DST"

# CLI + dylib.
cp -p "$CLI_SRC" "$BIN_DST/bloodstream"
chmod +x "$BIN_DST/bloodstream"
ok "Installed CLI -> $BIN_DST/bloodstream"
cp -p "$DYLIB_SRC" "$NATIVE_DST/libbloodstream.dylib"
ok "Installed libbloodstream.dylib -> $NATIVE_DST/libbloodstream.dylib"
if [ -f "$REPO_DIR/compiler/build/bloodstream.h" ]; then
  cp -p "$REPO_DIR/compiler/build/bloodstream.h" "$NATIVE_DST/bloodstream.h"
fi

step "5/6 Install loader mod JAR"
if [ "$NO_JAR" -eq 0 ]; then
  find "$MODS_DST" -maxdepth 1 -type f -name "bloodshaders-$LOADER-*.jar" -exec rm -f {} +
  cp -p "$RESOLVED_JAR" "$MODS_DST/$(basename "$RESOLVED_JAR")"
  ok "Installed $(basename "$RESOLVED_JAR") -> $MODS_DST"
else
  info "Mod JAR skipped"
fi

step "6/6 Write config and summarize"
CONFIG_PATH="$CFG_ROOT/config.json"
JAR_LEAF=""
[ -n "$RESOLVED_JAR" ] && JAR_LEAF="$(basename "$RESOLVED_JAR")"
INSTALLED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
cat > "$CONFIG_PATH" <<EOF
{
  "schema": "bloodstream.install/1",
  "loader": "$LOADER",
  "profile": "$PROFILE_NAME",
  "profileIndex": $PROFILE_INDEX,
  "enabled": true,
  "standalonePass": true,
  "atlasDir": "$ATLAS_DST",
  "atlasJson": "$ATLAS_DST/atlas.json",
  "packsDir": "$PACKS_DST",
  "nativeDir": "$NATIVE_DST",
  "modJar": "$JAR_LEAF",
  "packCount": $PACK_COUNT,
  "installedAtUtc": "$INSTALLED_AT",
  "installedBy": "scripts/install-mac.sh"
}
EOF
ok "Wrote $CONFIG_PATH"
printf '\n'
printf 'Bloodstream installed for %s (%s).\n' "$LOADER" "$PROFILE_NAME"
printf '  Launch Minecraft 1.21.1 with %s and press B to open the drawer.\n' "$LOADER"
printf '  Verify packs: %s\n' "$PACKS_DST"
printf '  Verify atlas: %s\n' "$ATLAS_DST/atlas.json"