#!/usr/bin/env sh
set -eu

BIN_DIR="${MARROW_BIN_DIR:-$HOME/.local/bin}"
DEST="$BIN_DIR/marrow"
mkdir -p "$BIN_DIR"

if ! command -v blood >/dev/null 2>&1; then
  echo "error: the Blood compiler was not found on PATH. Install Blood first, then re-run this installer." >&2
  exit 1
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/marrow-install.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT

echo "Cloning https://github.com/Hona/marrow.git..."
git clone --quiet --depth 1 https://github.com/Hona/marrow.git "$TMP_DIR/marrow"

echo "Building marrow..."
(cd "$TMP_DIR/marrow" && blood --no-color --db "$TMP_DIR/db" build cli.main --opt=2 -o "$DEST")
chmod +x "$DEST"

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

echo "Installed $("$DEST" --version) -> $DEST"
echo "Run 'marrow doctor' to verify your environment."