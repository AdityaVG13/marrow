#!/usr/bin/env sh
set -eu

BIN_DIR="${MARROW_BIN_DIR:-$HOME/.local/bin}"
SDK_DIR="${MARROW_SDK_DIR:-$HOME/.local/share/marrow/sdk}"
LIB_DIR="${MARROW_LIB_DIR:-$HOME/.local/share/marrow/lib}"
DEST="$BIN_DIR/marrow"

if [ -z "$SDK_DIR" ] || [ "$SDK_DIR" = "/" ]; then
  echo "error: refusing to install SDK into unsafe directory: $SDK_DIR" >&2
  exit 1
fi

if ! command -v git >/dev/null 2>&1; then
  echo "error: git was not found on PATH. Install Git first, then re-run this installer." >&2
  exit 1
fi

if ! command -v blood >/dev/null 2>&1; then
  echo "error: the Blood compiler was not found on PATH. Install Blood first, then re-run this installer." >&2
  exit 1
fi

case "$(uname -s)" in
  Darwin) RT_LIB_NAME="libmarrow.dylib" ;;
  *) RT_LIB_NAME="libmarrow.so" ;;
esac

mkdir -p "$BIN_DIR" "$LIB_DIR"

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/marrow-install.XXXXXX")"
REPO_DIR="$TMP_DIR/marrow"
DB_DIR="$TMP_DIR/db"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "Cloning https://github.com/Hona/marrow.git..."
git clone --quiet --depth 1 https://github.com/Hona/marrow.git "$REPO_DIR"

echo "Building marrow CLI..."
(cd "$REPO_DIR" && blood --no-color --db "$DB_DIR" build cli.main --opt=2 -o "$DEST")
chmod +x "$DEST"

echo "Installing SDK and workspace store to $SDK_DIR..."
rm -rf "$SDK_DIR"
mkdir -p "$SDK_DIR"
for f in workspace.blood LICENSE; do
  if [ -f "$REPO_DIR/$f" ]; then
    cp "$REPO_DIR/$f" "$SDK_DIR/$f"
  fi
done
for d in packages kits mods examples cli host; do
  if [ -d "$REPO_DIR/$d" ]; then
    cp -R "$REPO_DIR/$d" "$SDK_DIR/$d"
  fi
done
find "$SDK_DIR" -type d -name build -prune -exec rm -rf {} +

RT_INSTALLED="skipped"
RT_TMP="$TMP_DIR/$RT_LIB_NAME"
echo "Building native runtime ($RT_LIB_NAME)..."
if (cd "$REPO_DIR" && blood --no-color --db "$DB_DIR" build runtime --cdylib --opt=2 -o "$RT_TMP") && [ -f "$RT_TMP" ]; then
  cp "$RT_TMP" "$LIB_DIR/$RT_LIB_NAME"
  RT_INSTALLED="installed"
else
  echo "warning: could not build $RT_LIB_NAME (check C11 toolchain). Build it later from $SDK_DIR with:" >&2
  echo "  blood build runtime --cdylib --opt=2 -o \"$LIB_DIR/$RT_LIB_NAME\"" >&2
fi

AGENT_INSTALLED="skipped"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
  JAVAC_BIN="$JAVA_HOME/bin/javac"
elif command -v javac >/dev/null 2>&1; then
  JAVAC_BIN="$(command -v javac)"
else
  JAVAC_BIN=""
fi

JAVA_MAJOR=0
if [ -n "$JAVAC_BIN" ]; then
  PARSED_MAJOR="$("$JAVAC_BIN" -version 2>&1 | sed -n '1s/.* \([0-9][0-9]*\).*/\1/p')"
  if [ -n "$PARSED_MAJOR" ]; then
    JAVA_MAJOR="$PARSED_MAJOR"
  fi
fi

if [ "$JAVA_MAJOR" -ge 25 ] && command -v bash >/dev/null 2>&1; then
  echo "Building Java host agent (marrow-agent.jar)..."
  if bash "$REPO_DIR/host/build.sh" && [ -f "$REPO_DIR/host/build/marrow-agent.jar" ]; then
    cp "$REPO_DIR/host/build/marrow-agent.jar" "$LIB_DIR/marrow-agent.jar"
    if [ -f "$REPO_DIR/host/build/marrow-bridge.jar" ]; then
      cp "$REPO_DIR/host/build/marrow-bridge.jar" "$LIB_DIR/marrow-bridge.jar"
    fi
    AGENT_INSTALLED="installed"
  else
    echo "warning: could not build marrow-agent.jar. Build it later with \"$SDK_DIR/host/build.sh\" and copy host/build/marrow-agent.jar to \"$LIB_DIR\"." >&2
  fi
else
  if [ "$JAVA_MAJOR" -gt 0 ]; then
    FOUND_DESC="JDK $JAVA_MAJOR"
  else
    FOUND_DESC="none"
  fi
  echo "warning: JDK 25 (with bash) not found (detected: $FOUND_DESC); skipped marrow-agent.jar. Install JDK 25, run \"$SDK_DIR/host/build.sh\", and copy host/build/marrow-agent.jar to \"$LIB_DIR\"." >&2
fi

case ":${PATH:-}:" in
  *":$BIN_DIR:"*) ;;
  *)
    for rc in "$HOME/.zshrc" "$HOME/.bashrc" "$HOME/.profile"; do
      if [ -f "$rc" ]; then
        if ! grep -Fq "$BIN_DIR" "$rc"; then
          printf '\nexport PATH="%s:$PATH"\n' "$BIN_DIR" >> "$rc"
          echo "Added $BIN_DIR to $rc"
        fi
        break
      fi
    done
    export PATH="$BIN_DIR:$PATH"
    ;;
esac

echo "Installed $("$DEST" --version)"
echo "  CLI: $DEST"
echo "  SDK: $SDK_DIR"
echo "  Lib: $LIB_DIR ($RT_LIB_NAME: $RT_INSTALLED, marrow-agent.jar: $AGENT_INSTALLED)"
echo "Run 'marrow doctor' to verify your environment."
