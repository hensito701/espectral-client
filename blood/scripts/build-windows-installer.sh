#!/usr/bin/env bash
# ==========================================================================
# build-windows-installer.sh — build the Windows NSIS installer for
# Espectral Client (cross-compiled from Linux/WSL2).
#
# Builds and packages the native x64 Direct3D 12 binary:
#   - Builds blood/dist/espectral-blood.exe via blood/scripts/build-windows.sh
#     unless --skip-build is passed
#   - Strictly audits PE32+ imports via llvm-readobj-19 (or llvm-readobj):
#     static CRT (/MT) is mandatory — fails immediately if ANY VCRUNTIME140*,
#     MSVCP140*, dynamic CRT, or MinGW DLL is imported (0 extra runtime DLLs)
#   - Stages espectral-client.exe, branding/ (from assets/branding/), and
#     assets/ (from blood/assets/: fonts, backgrounds, images)
#   - Compiles an NSIS 3.x per-user installer (%LOCALAPPDATA%\Espectral Client)
#     with /SOLID lzma (or zlib under --fast)
#   - Signs via scripts/sign-update.sh when not --unsigned/--fast (fails if
#     TAURI_SIGNING_PRIVATE_KEY / .keys/espectral.key is missing)
#
# Output paths:
#   Default:          blood/dist/espectral-client_<ver>_x64-setup.exe (+ .sig)
#   --release-layout: build/windows/EspectralClient_<ver>_x64-setup.exe (+ .sig)
#                     (matches scripts/publish-release.mjs layout byte-for-byte)
#
# Usage:
#   blood/scripts/build-windows-installer.sh --release-layout
#   blood/scripts/build-windows-installer.sh --skip-build --unsigned --release-layout
#   blood/scripts/build-windows-installer.sh --fast --unsigned --skip-build
#   BIN=/path/to/espectral-blood.exe VERSION=1.15.0 \
#     blood/scripts/build-windows-installer.sh --skip-build --unsigned
#
# Options / Environment:
#   --release-layout  output to build/windows/EspectralClient_<ver>_x64-setup.exe
#   --fast            zlib compression instead of /SOLID lzma (dev-only, never signed)
#   --unsigned        skip updater / Authenticode signing
#   --skip-build      reuse existing BIN without running build-windows.sh
#   --bin <path>      input Windows executable (default: blood/dist/espectral-blood.exe)
#   --version <ver>   installer version (default: paths.blood, package.json, or 1.17.4)
#   BIN=<path>        same as --bin
#   VERSION=<ver>     same as --version
# ==========================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ROOT="$(cd "${BLOOD_DIR}/.." && pwd)"

SKIP_BUILD=0
ALLOW_UNSIGNED=0
FAST_COMPRESS=0
RELEASE_LAYOUT=0
BIN="${BIN:-}"
VERSION="${VERSION:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build)     SKIP_BUILD=1 ;;
    --unsigned)       ALLOW_UNSIGNED=1 ;;
    --fast)           FAST_COMPRESS=1 ;;
    --release-layout) RELEASE_LAYOUT=1 ;;
    --bin)
      [[ $# -ge 2 ]] || { echo "ERROR: --bin requires a path" >&2; exit 1; }
      BIN="$2"; shift ;;
    --bin=*)          BIN="${1#--bin=}" ;;
    --version)
      [[ $# -ge 2 ]] || { echo "ERROR: --version requires a value" >&2; exit 1; }
      VERSION="$2"; shift ;;
    --version=*)      VERSION="${1#--version=}" ;;
    BIN=*)            BIN="${1#BIN=}" ;;
    VERSION=*)        VERSION="${1#VERSION=}" ;;
    -h|--help)        sed -n '2,40p' "$0"; exit 0 ;;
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
  if [[ -f "$BLOOD_DIR/core/paths.blood" ]]; then
    VERSION="$(sed -nE 's/^[[:space:]]*pub[[:space:]]+const[[:space:]]+VERSION[[:space:]]*:[[:space:]]*str[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "$BLOOD_DIR/core/paths.blood" | head -1)"
  fi
  if [[ -z "$VERSION" && -f "$ROOT/package.json" ]]; then
    if command -v python3 >/dev/null 2>&1; then
      VERSION="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("version",""))' "$ROOT/package.json" 2>/dev/null || true)"
    elif command -v node >/dev/null 2>&1; then
      VERSION="$(node -e 'console.log(JSON.parse(require("fs").readFileSync(process.argv[1],"utf8")).version||"")' "$ROOT/package.json" 2>/dev/null || true)"
    fi
  fi
  VERSION="${VERSION:-1.17.4}"
fi

# NSIS VIProductVersion strictly requires 4 numeric dot-separated fields (X.Y.Z.W).
VI_BASE="${VERSION%%[-+]*}"
IFS='.' read -r v1 v2 v3 v4 <<< "$VI_BASE"
VI_VERSION="${v1:-0}.${v2:-0}.${v3:-0}.${v4:-0}"

BIN="${BIN:-$BLOOD_DIR/dist/espectral-blood.exe}"
if [[ "$RELEASE_LAYOUT" == "1" ]]; then
  OUT_DIR="$ROOT/build/windows"
  OUT="$OUT_DIR/EspectralClient_${VERSION}_x64-setup.exe"
else
  OUT_DIR="$BLOOD_DIR/dist"
  OUT="$OUT_DIR/espectral-client_${VERSION}_x64-setup.exe"
fi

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

READOBJ="${WIN_LLVM_READOBJ:-llvm-readobj-19}"
if ! command -v "$READOBJ" >/dev/null 2>&1; then
  READOBJ="$(command -v llvm-readobj || true)"
fi
if [[ -z "$READOBJ" ]]; then
  echo "ERROR: llvm-readobj-19 (or llvm-readobj) not found; required for strict static-CRT PE import audit (apt install llvm-19)" >&2
  exit 1
fi

# ---- inputs ----
BRANDING_SRC="$ROOT/assets/branding"
[[ -f "$BRANDING_SRC/branding.json" ]] || {
  echo "ERROR: $BRANDING_SRC/branding.json missing" >&2
  exit 1
}

ICON="$BLOOD_DIR/assets/images/icon.ico"
[[ -f "$ICON" ]] || { echo "ERROR: icon.ico not found at $ICON" >&2; exit 1; }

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
STAGE="$(mktemp -d "${TMPDIR:-/tmp}/espectral-win-nsis.XXXXXX")"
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

# ---- strict static CRT PE32+ import audit (0 VC++ redist, 0 MinGW, 0 extra DLLs) ----
IMPORT_DLLS="$("$READOBJ" --coff-imports "$STAGE/espectral-client.exe" | awk '/Name:/ { print $2 }' | sort -u)"
if [[ -z "$IMPORT_DLLS" ]]; then
  echo "ERROR: failed to read PE32+ imports from $STAGE/espectral-client.exe via $READOBJ" >&2
  exit 1
fi

BAD_IMPORTS="$(printf '%s\n' "$IMPORT_DLLS" | grep -iE '^(libgcc|libstdc|libwinpthread|msys|mingwm|zlib1|libssp|libc\+\+|vcruntime140|msvcp140|concrt140|vccorlib140|vcomp140|mfc140|msvcr[0-9]|msvcrt|ucrtbase|api-ms-win-crt-)' || true)"
if [[ -n "$BAD_IMPORTS" ]]; then
  echo "ERROR: static CRT audit failed — forbidden MinGW / VC++ Redistributable / dynamic CRT DLL imports detected:" >&2
  printf '  %s\n' "$BAD_IMPORTS" >&2
  echo "       Static CRT (/MT: libcmt + libvcruntime + libucrt) is mandatory; refusing to package." >&2
  exit 1
fi

DLL_COUNT="$(printf '%s\n' "$IMPORT_DLLS" | grep -c . || true)"
echo "[win-installer] static CRT audit passed: ${DLL_COUNT} Windows system DLL imports (0 VCRUNTIME140*, 0 MSVCP140*, 0 MinGW, 0 extra runtime DLLs)"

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

# ---- signing (never prints or copies signing keys) ----
if [[ "$SIGNABLE" == "1" && "$ALLOW_UNSIGNED" != "1" ]]; then
  # 1. Optional Authenticode PE signing via explicit env vars only (never reads .keys/espectral.key)
  if command -v osslsigncode >/dev/null 2>&1; then
    if [[ -n "${ESPECTRAL_CODESIGN_PKCS12:-}" && -f "${ESPECTRAL_CODESIGN_PKCS12}" ]]; then
      SIGNED_TMP="$STAGE/signed-setup.exe"
      osslsigncode sign \
        -pkcs12 "$ESPECTRAL_CODESIGN_PKCS12" \
        ${ESPECTRAL_CODESIGN_PASS:+-pass "$ESPECTRAL_CODESIGN_PASS"} \
        -n "Espectral Client" \
        -i "https://espectral.uhce.top" \
        -t "${ESPECTRAL_CODESIGN_TSA:-http://timestamp.digicert.com}" \
        -in "$OUT" -out "$SIGNED_TMP"
      mv "$SIGNED_TMP" "$OUT"
      echo "[win-installer] Authenticode signed via osslsigncode (PKCS#12)"
    elif [[ -n "${ESPECTRAL_CODESIGN_KEY:-}" && -f "${ESPECTRAL_CODESIGN_KEY}" \
         && -n "${ESPECTRAL_CODESIGN_CERT:-}" && -f "${ESPECTRAL_CODESIGN_CERT}" ]]; then
      SIGNED_TMP="$STAGE/signed-setup.exe"
      osslsigncode sign \
        -certs "$ESPECTRAL_CODESIGN_CERT" \
        -key "$ESPECTRAL_CODESIGN_KEY" \
        -n "Espectral Client" \
        -i "https://espectral.uhce.top" \
        -t "${ESPECTRAL_CODESIGN_TSA:-http://timestamp.digicert.com}" \
        -in "$OUT" -out "$SIGNED_TMP"
      mv "$SIGNED_TMP" "$OUT"
      echo "[win-installer] Authenticode signed via osslsigncode"
    fi
  fi

  # 2. Updater minisign .sig via scripts/sign-update.sh (required unless --unsigned)
  if [[ -n "${TAURI_SIGNING_PRIVATE_KEY:-}" ]] || [[ -f "$ROOT/.keys/espectral.key" ]]; then
    if [[ -x "$ROOT/scripts/sign-update.sh" ]]; then
      "$ROOT/scripts/sign-update.sh" "$OUT"
    elif [[ -f "$ROOT/scripts/sign-update.sh" ]]; then
      bash "$ROOT/scripts/sign-update.sh" "$OUT"
    else
      echo "ERROR: $ROOT/scripts/sign-update.sh not found" >&2
      exit 1
    fi
  else
    echo "ERROR: no signing key (set TAURI_SIGNING_PRIVATE_KEY or provide $ROOT/.keys/espectral.key); pass --unsigned for an unsigned build" >&2
    exit 1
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
