#!/usr/bin/env bash
# Build the personal Espectral Client Blood fork.
# Usage:
#   blood/scripts/build.sh              # release build -> blood/dist/espectral-blood
#   blood/scripts/build.sh --dev        # dev build     -> blood/dist/espectral-blood-dev
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
export BLOOD_CPU="${BLOOD_CPU:-x86-64}"
if [ "${1:-}" = "--dev" ]; then
  exec "$SCRIPT_DIR/blood-run.sh" build espectral.app.main --dev -o dist/espectral-blood-dev
else
  exec "$SCRIPT_DIR/blood-run.sh" build espectral.app.main --release -o dist/espectral-blood
fi
