#!/usr/bin/env bash
# Runs `blood` against a fast, POSIX-permission-preserving ext4 mirror of this
# Blood workspace (keyed by worktree path hash so parallel worktrees never
# collide). Needed on WSL2 NTFS mounts (/mnt/e) where NTFS marks every file +x,
# which trips Blood's package.lock POSIX-mode integrity hash.
#
# Usage (from repo root or blood/):
#   blood/scripts/blood-run.sh check
#   blood/scripts/blood-run.sh test
#   blood/scripts/blood-run.sh lint
#   blood/scripts/blood-run.sh pkg lock
#   blood/scripts/blood-run.sh build espectral.app.main --release -o dist/espectral-blood
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BLOOD_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

# If we are already on native Linux filesystem (ext4/tmpfs/btrfs/xfs), run directly.
FS_TYPE="$(stat -f -c '%T' "$BLOOD_DIR" 2>/dev/null || echo unknown)"
if [ "$FS_TYPE" = "ext2/ext3" ] || [ "$FS_TYPE" = "tmpfs" ] || [ "$FS_TYPE" = "btrfs" ] || [ "$FS_TYPE" = "xfs" ]; then
  export BLOOD_CC="$SCRIPT_DIR/blood-cc.sh"
  cd "$BLOOD_DIR"
  exec blood "$@"
fi

WS_HASH="$(printf '%s' "$BLOOD_DIR" | sha256sum | cut -c1-16)"
MIRROR="${ESPECTRAL_BLOOD_MIRROR:-$HOME/.cache/espectral-blood-ws/$WS_HASH}"
mkdir -p "$MIRROR"

# Sync source files (never touching .blood/ or dist/ in the mirror).
# Use --no-perms --chmod=Du=rwx,Dg=rx,Do=rx,Fu=rw,Fg=r,Fo=r so NTFS 0777 bits become clean 0644/0755.
if command -v rsync >/dev/null 2>&1; then
  rsync -a --delete \
    --exclude '.blood/' \
    --exclude 'dist/' \
    --include 'assets/images/*.png' \
    --exclude '*.png' \
    --exclude '*.profdata' \
    --no-perms --chmod=Du=rwx,Dg=rx,Do=rx,Fu=rw,Fg=r,Fo=r \
    "$BLOOD_DIR/" "$MIRROR/"
else
  # Fallback copy without rsync
  rm -rf "$MIRROR/core" "$MIRROR/skin3d" "$MIRROR/resolve" "$MIRROR/launch" "$MIRROR/app" "$MIRROR/scripts"
  for item in workspace.blood package.lock .gitignore core skin3d resolve launch app scripts; do
    if [ -e "$BLOOD_DIR/$item" ]; then
      cp -r "$BLOOD_DIR/$item" "$MIRROR/$item"
    fi
  done
  find "$MIRROR" -maxdepth 4 -not -path "$MIRROR/.blood*" -type f -exec chmod 0644 {} +
fi
chmod 0755 "$MIRROR/scripts/"*.sh 2>/dev/null || true

export BLOOD_CC="$MIRROR/scripts/blood-cc.sh"

# Track if `-o <relpath>` was passed so we copy the built binary back to $BLOOD_DIR.
OUT_REL=""
prev=""
for arg in "$@"; do
  if [ "$prev" = "-o" ]; then
    OUT_REL="$arg"
  elif [[ "$arg" == -o=* ]]; then
    OUT_REL="${arg#-o=}"
  fi
  prev="$arg"
done

if [ -n "$OUT_REL" ] && [[ "$OUT_REL" != /* ]]; then
  mkdir -p "$MIRROR/$(dirname "$OUT_REL")" "$BLOOD_DIR/$(dirname "$OUT_REL")"
fi

cd "$MIRROR"
set +e
blood "$@"
RC=$?
set -e

# Copy package.lock back if created/updated
if [ -f "$MIRROR/package.lock" ]; then
  if [ ! -f "$BLOOD_DIR/package.lock" ] || ! cmp -s "$MIRROR/package.lock" "$BLOOD_DIR/package.lock"; then
    cp "$MIRROR/package.lock" "$BLOOD_DIR/package.lock"
  fi
fi

# Copy relative `-o` build artifact back to $BLOOD_DIR
if [ "$RC" -eq 0 ] && [ -n "$OUT_REL" ] && [[ "$OUT_REL" != /* ]] && [ -f "$MIRROR/$OUT_REL" ]; then
  cp "$MIRROR/$OUT_REL" "$BLOOD_DIR/$OUT_REL"
  chmod 0755 "$BLOOD_DIR/$OUT_REL" 2>/dev/null || true
fi

exit "$RC"
