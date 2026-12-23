#!/usr/bin/env bash
# Launch the personal Espectral Client Blood fork cleanly on Linux / WSLg.
# On WSLg, unsetting WAYLAND_DISPLAY lets XWayland / Weston XWM provide a
# native draggable & resizable Windows 11 titlebar (WSLg's Weston lacks
# xdg-decoration server-side titlebars on raw Wayland surfaces).
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BLOOD_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BIN="$BLOOD_DIR/dist/espectral-blood"

if [ ! -x "$BIN" ]; then
  "$SCRIPT_DIR/build.sh"
fi

# Prefer X11 on WSLg when DISPLAY is available so the window has native chrome & drag.
if [ -n "${WSL_DISTRO_NAME:-}" ] && [ -n "${DISPLAY:-}" ] && [ "${ESPECTRAL_FORCE_WAYLAND:-0}" != "1" ]; then
  exec env WAYLAND_DISPLAY="" "$BIN" "$@"
fi
exec "$BIN" "$@"
