#!/usr/bin/env bash
# ==========================================================================
# build-windows-installer.sh — build the Windows NSIS installer for the
# Espectral Client Blood fork (cross-compiled from Linux/WSL2).
#
# Mirrors scripts/build-windows-exe.sh cleanly for the Blood x64 D3D12 binary:
#   - Builds blood/dist/espectral-blood.exe via blood/scripts/build-windows.sh
#     unless --skip-build is passed
#   - Audits PE32+ imports via llvm-readobj-19; bundles vcruntime140*.dll ONLY
#     if the binary still imports them (0 extra DLLs with static CRT)
#   - Stages espectral-client.exe, branding/ (from assets/branding/), and
#     assets/ (from blood/assets/: fonts, backgrounds, images)
#   - Compiles an NSIS 3.x per-user installer (%LOCALAPPDATA%\Espectral Client)
#     with /SOLID lzma (or zlib under --fast) to:
#       blood/dist/espectral-client_<ver>_x64-setup.exe
#
# Usage:
#   blood/scripts/build-windows-installer.sh                   # full release build
#   blood/scripts/build-windows-installer.sh --fast --unsigned --skip-build
#   BIN=/path/to/espectral-blood.exe VERSION=1.14.2-blood \
#     blood/scripts/build-windows-installer.sh --skip-build --unsigned
#
# Options / Environment:
#   --fast          zlib compression instead of /SOLID lzma (dev-only, never signed)
#   --unsigned      skip Authenticode / updater signing
#   --skip-build    reuse existing BIN without running build-windows.sh
#   BIN=<path>      input Windows executable (default: blood/dist/espectral-blood.exe)
#   VERSION=<ver>   installer version (default: native/Cargo.toml or 1.14.2-blood)
#   ESPECTRAL_VCRUNTIME_DIR  fallback dir for vcruntime140*.dll if needed
# ==========================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ROOT="$(cd "${BLOOD_DIR}/.." && pwd)"

SKIP_BUILD=0
ALLOW_UNSIGNED=0
FAST_COMPRESS=0
BIN="${BIN:-}"
VERSION="${VERSION:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build) SKIP_BUILD=1 ;;
    --unsigned)   ALLOW_UNSIGNED=1 ;;
    --fast)       FAST_COMPRESS=1 ;;
    --bin)
      [[ $# -ge 2 ]] || { echo "ERROR: --bin requires a path" >&2; exit 1; }
      BIN="$2"; shift ;;
    --version)
      [[ $# -ge 2 ]] || { echo "ERROR: --version requires a value" >&2; exit 1; }
      VERSION="$2"; shift ;;
    BIN=*)        BIN="${1#BIN=}" ;;
    VERSION=*)    VERSION="${1#VERSION=}" ;;
    -h|--help)    sed -n '2,29p' "$0"; exit 0 ;;
    *) echo "ERROR: unknown argument: $1" >&2; exit 1 ;;
  esac
  shift
done

if [[ "$FAST_COMPRESS" == "1" ]]; then
  if [[ "$ALLOW_UNSIGNED" != "1" ]]; then
    echo "ERROR: --fast builds are dev-only and are NEVER signed; pass --unsigned." >&2
    exit 1
  fi
  SIGNABLE=0
else
  SIGNABLE=1
fi

if [[ -z "$VERSION" ]]; then
  if [[ -f "$ROOT/native/Cargo.toml" ]]; then
    VERSION="$(sed -n '/^\[workspace.package\]/,/^\[/s/^version *= *"\(.*\)"/\1/p' "$ROOT/native/Cargo.toml" | head -1)"
  fi
  VERSION="${VERSION:-1.14.2-blood}"
fi

# NSIS VIProductVersion strictly requires 4 numeric dot-separated fields (X.Y.Z.W).
VI_BASE="${VERSION%%-*}"
IFS='.' read -r v1 v2 v3 v4 <<< "$VI_BASE"
VI_VERSION="${v1:-0}.${v2:-0}.${v3:-0}.${v4:-0}"

BIN="${BIN:-$BLOOD_DIR/dist/espectral-blood.exe}"
OUT_DIR="$BLOOD_DIR/dist"
OUT="$OUT_DIR/espectral-client_${VERSION}_x64-setup.exe"

export PATH="$HOME/bin:$HOME/nsis/usr/bin:$PATH"
if [[ -z "${NSISDIR:-}" ]]; then
  if [[ -d "$HOME/nsis/usr/share/nsis" ]]; then
    NSISDIR="$HOME/nsis/usr/share/nsis"
  else
    NSISDIR="/usr/share/nsis"
  fi
fi
export NSISDIR

need() { command -v "$1" >/dev/null 2>&1 || { echo "ERROR: $1 not found ($2)" >&2; exit 1; }; }
need makensis "install NSIS 3.x (apt install nsis)"

# ---- inputs ----
BRANDING_SRC="$ROOT/assets/branding"
[[ -f "$BRANDING_SRC/branding.json" ]] || {
  echo "ERROR: $BRANDING_SRC/branding.json missing" >&2
  exit 1
}

ICON="$BLOOD_DIR/assets/images/icon.ico"
[[ -f "$ICON" ]] || ICON="$ROOT/native/app/icons/icon.ico"
[[ -f "$ICON" ]] || { echo "ERROR: icon.ico not found in blood/assets/images/ or native/app/icons/" >&2; exit 1; }

ASSETS_SRC="$BLOOD_DIR/assets"

# ---- build executable ----
if [[ "$SKIP_BUILD" == "1" ]]; then
  [[ -f "$BIN" ]] || { echo "ERROR: $BIN missing and --skip-build was given" >&2; exit 1; }
  echo "[win-installer] --skip-build: using $BIN"
else
  echo "[win-installer] building Windows binary -> $BIN"
  OUT_EXE="$BIN" "$SCRIPT_DIR/build-windows.sh"
  [[ -f "$BIN" ]] || { echo "ERROR: build-windows.sh did not produce $BIN" >&2; exit 1; }
fi

# ---- stage clean temp tree ----
STAGE="$(mktemp -d "${TMPDIR:-/tmp}/espectral-blood-nsis.XXXXXX")"
trap 'rm -rf "$STAGE"' EXIT

cp "$BIN" "$STAGE/espectral-client.exe"
cp -a "$BRANDING_SRC" "$STAGE/branding"
find "$STAGE/branding" -name '.DS_Store' -delete 2>/dev/null || true

EXTRA_NSIS_FLAGS=()
if [[ -d "$ASSETS_SRC" ]]; then
  cp -a "$ASSETS_SRC" "$STAGE/assets"
  find "$STAGE/assets" -name '.DS_Store' -delete 2>/dev/null || true
  EXTRA_NSIS_FLAGS+=(-DSRC_ASSETS="$STAGE/assets")
fi

# ---- PE import audit + conditional VCRUNTIME140 fallback bundling ----
READOBJ="${WIN_LLVM_READOBJ:-llvm-readobj-19}"
if ! command -v "$READOBJ" >/dev/null 2>&1; then
  READOBJ="$(command -v llvm-readobj || true)"
fi

BUNDLED_VCRUNTIME=()
if [[ -n "$READOBJ" ]]; then
  IMPORT_DLLS="$("$READOBJ" --coff-imports "$STAGE/espectral-client.exe" | awk '/Name:/ { print $2 }' | sort -u)"
  BAD_MINGW="$(printf '%s\n' "$IMPORT_DLLS" | grep -iE '^(libgcc|libstdc|libwinpthread|msys|mingwm|zlib1|libssp|libc\+\+)' || true)"
  if [[ -n "$BAD_MINGW" ]]; then
    echo "ERROR: forbidden MinGW DLL imports found: ${BAD_MINGW}" >&2
    exit 1
  fi
  VCR_NEEDED="$(printf '%s\n' "$IMPORT_DLLS" | grep -iE '^vcruntime140(_1)?\.dll$' || true)"
  if [[ -n "$VCR_NEEDED" ]]; then
    echo "[win-installer] binary imports VC runtime DLLs; bundling alongside exe:"
    mkdir -p "$STAGE/extra-dlls"
    VCR_SEARCH_DIRS=()
    [[ -n "${ESPECTRAL_VCRUNTIME_DIR:-}" ]] && VCR_SEARCH_DIRS+=("$ESPECTRAL_VCRUNTIME_DIR")
    VCR_SEARCH_DIRS+=("/mnt/c/Windows/System32")
    while IFS= read -r dll; do
      [[ -z "$dll" ]] && continue
      dll_lower="$(printf '%s' "$dll" | tr '[:upper:]' '[:lower:]')"
      found=""
      for d in "${VCR_SEARCH_DIRS[@]}"; do
        if [[ -f "$d/$dll_lower" ]]; then
          found="$d/$dll_lower"
          break
        elif [[ -f "$d/$dll" ]]; then
          found="$d/$dll"
          break
        fi
      done
      if [[ -z "$found" ]]; then
        echo "ERROR: binary imports $dll but it was not found in ${VCR_SEARCH_DIRS[*]} (set ESPECTRAL_VCRUNTIME_DIR)" >&2
        exit 1
      fi
      cp "$found" "$STAGE/extra-dlls/$dll_lower"
      BUNDLED_VCRUNTIME+=("$dll_lower")
      echo "  + $dll_lower (from $found)"
    done <<< "$VCR_NEEDED"
    EXTRA_NSIS_FLAGS+=(-DSRC_EXTRA_DLLS="$STAGE/extra-dlls")
  else
    echo "[win-installer] static CRT verified: 0 VCRUNTIME140*.dll imports (0 extra DLLs bundled)"
  fi
else
  echo "[win-installer] WARNING: llvm-readobj not found; skipping PE import audit" >&2
fi

# ---- build NSIS installer ----
mkdir -p "$OUT_DIR"
rm -f "$OUT" "$OUT.sig"

MAKENSIS_FLAGS=()
if [[ "$FAST_COMPRESS" == "1" ]]; then
  MAKENSIS_FLAGS+=(-DFAST_COMPRESS)
fi

echo "[win-installer] makensis -> $OUT (version=${VERSION}, vi=${VI_VERSION})"
makensis -INPUTCHARSET UTF8 -V2 \
  "${MAKENSIS_FLAGS[@]}" \
  "${EXTRA_NSIS_FLAGS[@]}" \
  -DVERSION="$VERSION" \
  -DVI_VERSION="$VI_VERSION" \
  -DSRC_EXE="$STAGE/espectral-client.exe" \
  -DSRC_BRANDING="$STAGE/branding" \
  -DICON="$ICON" \
  -DOUTFILE="$OUT" \
  "$SCRIPT_DIR/installer-blood.nsi"

[[ -f "$OUT" ]] || { echo "ERROR: makensis produced no $OUT" >&2; exit 1; }
echo "[win-installer] installer: $OUT ($(stat -c %s "$OUT") bytes, $(du -h "$OUT" | cut -f1))"
echo "[win-installer] portable exe: $BIN ($(stat -c %s "$BIN") bytes, $(du -h "$BIN" | cut -f1))"

# ---- optional signing (never touches or copies .keys/) ----
if [[ "$SIGNABLE" == "1" && "$ALLOW_UNSIGNED" != "1" ]]; then
  # 1. Optional Authenticode PE signing via osslsigncode (only if PEM cert+key or PKCS#12 exist)
  if command -v osslsigncode >/dev/null 2>&1; then
    if [[ -n "${ESPECTRAL_CODESIGN_PKCS12:-}" && -f "${ESPECTRAL_CODESIGN_PKCS12}" ]]; then
      SIGNED_TMP="$STAGE/signed-setup.exe"
      osslsigncode sign \
        -pkcs12 "$ESPECTRAL_CODESIGN_PKCS12" \
        ${ESPECTRAL_CODESIGN_PASS:+-pass "$ESPECTRAL_CODESIGN_PASS"} \
        -n "Espectral Client" \
        -i "https://espectral.es" \
        -t "${ESPECTRAL_CODESIGN_TSA:-http://timestamp.digicert.com}" \
        -in "$OUT" -out "$SIGNED_TMP"
      mv "$SIGNED_TMP" "$OUT"
      echo "[win-installer] Authenticode signed via osslsigncode (PKCS#12)"
    elif [[ -f "$ROOT/.keys/espectral.key" && -f "${ESPECTRAL_CODESIGN_CERT:-$ROOT/.keys/espectral.crt}" ]] \
         && grep -q "BEGIN.*PRIVATE KEY" "$ROOT/.keys/espectral.key" 2>/dev/null; then
      SIGNED_TMP="$STAGE/signed-setup.exe"
      osslsigncode sign \
        -certs "${ESPECTRAL_CODESIGN_CERT:-$ROOT/.keys/espectral.crt}" \
        -key "$ROOT/.keys/espectral.key" \
        -n "Espectral Client" \
        -i "https://espectral.es" \
        -t "${ESPECTRAL_CODESIGN_TSA:-http://timestamp.digicert.com}" \
        -in "$OUT" -out "$SIGNED_TMP"
      mv "$SIGNED_TMP" "$OUT"
      echo "[win-installer] Authenticode signed via osslsigncode"
    fi
  fi

  # 2. Optional updater minisign .sig via scripts/sign-update.sh
  if [[ -x "$ROOT/scripts/sign-update.sh" ]] && { [[ -n "${TAURI_SIGNING_PRIVATE_KEY:-}" ]] || [[ -f "$ROOT/.keys/espectral.key" ]]; }; then
    if command -v minisign >/dev/null 2>&1; then
      "$ROOT/scripts/sign-update.sh" "$OUT"
    else
      echo "[win-installer] note: minisign not installed; skipping $OUT.sig" >&2
    fi
  fi
elif [[ "$FAST_COMPRESS" == "1" ]]; then
  echo "[win-installer] dev build (--fast): never signed"
else
  echo "[win-installer] --unsigned: signing skipped"
fi

echo "[win-installer] sha256:"
sha256sum "$OUT"
[[ -f "$OUT.sig" ]] && sha256sum "$OUT.sig"
echo "[win-installer] done."
