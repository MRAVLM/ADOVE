#!/usr/bin/env bash
# Build the ADOVE Windows installer from the packaged app folder.
# Inputs (override with env vars):
#   APP_DIR    packaged Electron app (ADOVE.exe + resources/app)   default: ../ADOVE-Desktop
#   CLI_DIR    python pipeline files (adove_cli)                   default: ../adove_cli
#   TOOLS_DIR  helper scripts + ffmpeg (Tools)                     default: ../Tools
#   NSIS_MAKENSIS  path to makensis.exe (NSIS 3.x)
# Output: ../dist/ADOVE-Setup-3.5.0.exe (with stage/ next to it)
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
APP_DIR="${APP_DIR:-$ROOT/../ADOVE-Desktop}"
CLI_DIR="${CLI_DIR:-$ROOT/../adove_cli}"
TOOLS_DIR="${TOOLS_DIR:-$ROOT/../Tools}"
DIST="${DIST:-$ROOT/../dist}"
MAKENSIS="${NSIS_MAKENSIS:-makensis}"
VERSION="3.5.0"
OUTFILE="$DIST/ADOVE-Setup-$VERSION.exe"
STAGE="$DIST/stage"

for need in "$APP_DIR/ADOVE.exe" "$CLI_DIR/app_job.py" "$TOOLS_DIR/ffmpeg.exe"; do
  [ -e "$need" ] || { echo "missing: $need" >&2; exit 1; }
done

rm -rf "$STAGE"
mkdir -p "$STAGE/resources/app" "$STAGE/adove_cli" "$STAGE/Tools"

# Electron runtime files (skip duplicate electron.exe and resources/)
for item in "$APP_DIR"/*; do
  name="$(basename "$item")"
  [ "$name" = "electron.exe" ] && continue
  [ "$name" = "resources" ] && continue
  cp -r "$item" "$STAGE/"
done
cp -r "$APP_DIR/resources/app/." "$STAGE/resources/app/"

# CLI pipeline
for item in "$CLI_DIR"/*; do
  name="$(basename "$item")"
  [ "$name" = "adove_cli" ] && continue
  [ "$name" = "output" ] && continue
  [ "$name" = "__pycache__" ] && continue
  [ "$name" = ".venv" ] && continue
  [ "${name##*.}" = "log" ] && continue
  cp -r "$item" "$STAGE/adove_cli/"
done

# Tools needed at runtime (ffmpeg, downloader, ollama launcher)
for item in "$TOOLS_DIR"/*.py "$TOOLS_DIR"/*.json "$TOOLS_DIR/ffmpeg.exe" "$TOOLS_DIR/swfrender.exe"; do
  [ -e "$item" ] || continue
  cp "$item" "$STAGE/Tools/"
done

# Guide + prerequisites helper
cp "$ROOT/docs/INSTALL_MODELS_FA.html" "$ROOT/docs/INSTALL_MODELS_FA.md" "$STAGE/"
cp "$ROOT/installer/install_prereqs.ps1" "$ROOT/installer/install_prereqs.cmd" "$STAGE/"
cp "$ROOT/assets/logo.png" "$STAGE/logo.png"

# NSIS needs UTF-8 with BOM for Persian strings
NSI_WORK="$(mktemp -d)"
python - "$ROOT/installer/adove.nsi" "$NSI_WORK/adove.nsi" <<'PY'
import sys
src, dst = sys.argv[1], sys.argv[2]
data = open(src, "rb").read()
if not data.startswith(b"\xef\xbb\xbf"):
    data = b"\xef\xbb\xbf" + data
open(dst, "wb").write(data)
PY

if command -v cygpath >/dev/null 2>&1; then
  STAGE_WIN="$(cygpath -w "$STAGE")"
  OUT_WIN="$(cygpath -w "$OUTFILE")"
  NSI_WIN="$(cygpath -w "$NSI_WORK/adove.nsi")"
else
  STAGE_WIN="$STAGE"; OUT_WIN="$OUTFILE"; NSI_WIN="$NSI_WORK/adove.nsi"
fi

mkdir -p "$DIST"
MSYS2_ARG_CONV_EXCL='*' "$MAKENSIS" /V2 "/DSTAGE=$STAGE_WIN" "/DOUTFILE=$OUT_WIN" "$NSI_WIN"
rm -rf "$NSI_WORK"
echo "Installer: $OUTFILE"
