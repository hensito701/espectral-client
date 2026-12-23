#!/usr/bin/env bash
# Launch the native Windows x86-64 Direct3D 12 build (blood/dist/espectral-blood.exe)
# directly on the Windows desktop via WSL2 interop.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BLOOD_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
EXE="${BLOOD_DIR}/dist/espectral-blood.exe"

if [[ ! -f "$EXE" ]]; then
    echo "Building native Windows executable first..." >&2
    "${SCRIPT_DIR}/build-windows.sh"
fi

ASSETS_WIN="$(wslpath -w "${BLOOD_DIR}/assets")"
export ESPECTRAL_ASSETS_DIR="$ASSETS_WIN"
export WSLENV="${WSLENV:+${WSLENV}:}ESPECTRAL_ASSETS_DIR/u:ESPECTRAL_DATA_DIR/u:ESPECTRAL_TOTAL_RAM_MB/u"

exec "$EXE" "$@"
