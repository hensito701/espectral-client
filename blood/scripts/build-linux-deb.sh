#!/usr/bin/env bash
# ==========================================================================
# build-linux-deb.sh — build the Debian/Ubuntu amd64 .deb package for
# Espectral Client.
#
# Bundles libwgpu_native.so alongside the native ELF binary and adds
# software Vulkan fallback support (--software -> Mesa lavapipe) with zero
# patchelf or /usr/local/lib requirement on end-user machines:
#
#   Package:      espectral-client          Architecture: amd64
#   /usr/bin/espectral-client               (POSIX wrapper: LD_LIBRARY_PATH + --software)
#   /usr/lib/Espectral Client/espectral-client.bin
#   /usr/lib/Espectral Client/libwgpu_native.so
#   /usr/lib/Espectral Client/branding/     (mod jars + branding.json)
#   /usr/lib/Espectral Client/assets/       (fonts, backgrounds, images)
#   /usr/share/applications/Espectral Client.desktop
#   /usr/share/mime/packages/espectral-client.xml
#   /usr/share/icons/hicolor/{32x32,256x256}/apps/espectral-client.png
#   /usr/share/doc/espectral-client/copyright
#
# Output paths:
#   Default:          blood/dist/espectral-client_<ver>_amd64.deb (+ .sig)
#   --release-layout: build/linux/espectral-client_<ver>_amd64.deb (+ .sig)
#                     (matches scripts/publish-linux-deb.mjs layout byte-for-byte)
#
# Usage:
#   blood/scripts/build-linux-deb.sh --release-layout
#   blood/scripts/build-linux-deb.sh --skip-build --unsigned --max-glibc 2.36 --release-layout
#   BIN=/path/to/espectral-blood VERSION=1.15.0 \
#     blood/scripts/build-linux-deb.sh --skip-build --unsigned
#
# Options / Environment:
#   --release-layout      output to build/linux/espectral-client_<ver>_amd64.deb
#   --skip-build          reuse existing BIN without running blood/scripts/build.sh
#   --unsigned            skip updater .sig signing even if key exists
#   --max-glibc <ver>     fail if computed glibc floor exceeds <ver> (e.g. 2.36)
#   --bin <path>          input Linux binary (default: blood/dist/espectral-blood)
#   --version <ver>       package version (default: paths.blood, package.json, or 1.17.4)
#   BIN=<path>            same as --bin
#   VERSION=<ver>         same as --version
#   WGPU_NATIVE_SO=<path> libwgpu_native.so to bundle (default: /usr/local/lib/libwgpu_native.so)
# ==========================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ROOT="$(cd "${BLOOD_DIR}/.." && pwd)"

SKIP_BUILD=0
ALLOW_UNSIGNED=0
RELEASE_LAYOUT=0
MAX_GLIBC=""
BIN="${BIN:-}"
VERSION="${VERSION:-}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --skip-build)     SKIP_BUILD=1 ;;
    --unsigned)       ALLOW_UNSIGNED=1 ;;
    --release-layout) RELEASE_LAYOUT=1 ;;
    --max-glibc)
      [[ $# -ge 2 ]] || { echo "ERROR: --max-glibc requires a version (e.g. 2.36)" >&2; exit 1; }
      MAX_GLIBC="$2"; shift ;;
    --max-glibc=*)    MAX_GLIBC="${1#--max-glibc=}" ;;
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
    -h|--help)        sed -n '2,42p' "$0"; exit 0 ;;
    *) echo "ERROR: unknown argument: $1" >&2; exit 1 ;;
  esac
  shift
done

if [[ -n "$MAX_GLIBC" ]] && ! [[ "$MAX_GLIBC" =~ ^[0-9]+(\.[0-9]+)*$ ]]; then
  echo "ERROR: invalid --max-glibc version: '$MAX_GLIBC' (expected e.g. 2.36)" >&2
  exit 1
fi

PKG="espectral-client"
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

BIN="${BIN:-$BLOOD_DIR/dist/espectral-blood}"
if [[ "$RELEASE_LAYOUT" == "1" ]]; then
  OUT_DIR="$ROOT/build/linux"
else
  OUT_DIR="$BLOOD_DIR/dist"
fi
DEB="$OUT_DIR/${PKG}_${VERSION}_amd64.deb"

need() { command -v "$1" >/dev/null 2>&1 || { echo "ERROR: $1 not found ($2)" >&2; exit 1; }; }
need dpkg-deb "apt install dpkg-dev"
need objdump "apt install binutils"

# ---- build binary ----
if [[ "$SKIP_BUILD" == "1" ]]; then
  [[ -f "$BIN" ]] || { echo "ERROR: $BIN missing and --skip-build was given" >&2; exit 1; }
  echo "[blood-deb] --skip-build: using $BIN"
else
  echo "[blood-deb] building Linux release binary via blood/scripts/build.sh"
  "$SCRIPT_DIR/build.sh"
  [[ -f "$BIN" ]] || { echo "ERROR: build did not produce $BIN" >&2; exit 1; }
fi

# ---- locate libwgpu_native.so to bundle (upstream Blood #180) ----
WGPU_SO="${WGPU_NATIVE_SO:-}"
if [[ -z "$WGPU_SO" ]]; then
  if [[ -f "/usr/local/lib/libwgpu_native.so" ]]; then
    WGPU_SO="/usr/local/lib/libwgpu_native.so"
  else
    WGPU_SO="$(ldd "$BIN" 2>/dev/null | sed -n 's/^[[:space:]]*libwgpu_native\.so => \(\/.*\) (0x[0-9a-fA-F]*)$/\1/p' | head -1 || true)"
  fi
fi
if [[ -z "$WGPU_SO" || ! -f "$WGPU_SO" ]]; then
  echo "ERROR: libwgpu_native.so not found (checked WGPU_NATIVE_SO, /usr/local/lib/libwgpu_native.so, ldd)." >&2
  echo "       Set WGPU_NATIVE_SO=/path/to/libwgpu_native.so before running." >&2
  exit 1
fi
echo "[blood-deb] bundling libwgpu_native.so from $WGPU_SO ($(stat -c %s "$WGPU_SO") bytes)"

# ---- compute exact glibc floor across binary + bundled libwgpu_native.so ----
glibc_floor() {
  local v=""
  v="$({ objdump -T "$@" 2>/dev/null || true; } | grep -o 'GLIBC_[0-9.]*' | sed 's/GLIBC_//' | sort -uV | tail -1)"
  if [[ -z "$v" ]]; then
    v="$(strings -a "$@" 2>/dev/null | grep -o 'GLIBC_[0-9.]*' | sed 's/GLIBC_//' | sort -uV | tail -1 || true)"
  fi
  printf '%s' "$v"
}
GLIBC="$(glibc_floor "$BIN" "$WGPU_SO")"
echo "[blood-deb] required glibc >= ${GLIBC:-unknown} (Debian 12 ships 2.36, Ubuntu 22.04 ships 2.35, Ubuntu 24.04 ships 2.39)"
if [[ -n "$MAX_GLIBC" ]]; then
  if [[ -z "$GLIBC" ]]; then
    echo "ERROR: could not determine glibc floor while --max-glibc $MAX_GLIBC is enforced" >&2
    exit 1
  fi
  highest="$(printf '%s\n%s\n' "$GLIBC" "$MAX_GLIBC" | sort -V | tail -1)"
  if [[ "$highest" != "$MAX_GLIBC" ]]; then
    echo "ERROR: required glibc $GLIBC exceeds --max-glibc $MAX_GLIBC" >&2
    echo "       Use blood/scripts/build-linux-deb-compat.sh (debian:bookworm / ubuntu:22.04) for portable release .debs." >&2
    exit 1
  fi
  echo "[blood-deb] glibc ceiling verified: $GLIBC <= $MAX_GLIBC"
elif [[ -n "$GLIBC" ]]; then
  newest_ok="$(printf '%s\n%s\n' "$GLIBC" "2.36" | sort -V | tail -1)"
  if [[ "$newest_ok" != "2.36" ]]; then
    echo "[blood-deb] WARNING: glibc $GLIBC is newer than Debian 12 (2.36) / Ubuntu 22.04 (2.35)." >&2
    echo "[blood-deb] WARNING: build release .debs via blood/scripts/build-linux-deb-compat.sh for maximum compatibility." >&2
  fi
fi

# ---- stage tree on Linux tmpfs/ext4 (safe modes even when repo is on NTFS) ----
STAGE_PARENT="$(mktemp -d "${TMPDIR:-/tmp}/espectral-deb.XXXXXX")"
trap 'rm -rf "$STAGE_PARENT"' EXIT
STAGE="$STAGE_PARENT/stage"
APP_LIB="usr/lib/Espectral Client"

install -d \
  "$STAGE/DEBIAN" \
  "$STAGE/usr/bin" \
  "$STAGE/$APP_LIB/branding" \
  "$STAGE/$APP_LIB/assets" \
  "$STAGE/usr/share/applications" \
  "$STAGE/usr/share/icons/hicolor/32x32/apps" \
  "$STAGE/usr/share/icons/hicolor/256x256/apps" \
  "$STAGE/usr/share/mime/packages" \
  "$STAGE/usr/share/doc/$PKG"

# Real ELF binary + bundled libwgpu_native.so live together in /usr/lib/Espectral Client/
install -m 0755 "$BIN" "$STAGE/$APP_LIB/espectral-client.bin"
install -m 0644 "$WGPU_SO" "$STAGE/$APP_LIB/libwgpu_native.so"

# POSIX launcher wrapper at /usr/bin/espectral-client:
#   - Prepends bundled /usr/lib/Espectral Client to LD_LIBRARY_PATH so glibc ld.so
#     always resolves bundled libwgpu_native.so before DT_RUNPATH (/usr/local/lib)
#     with zero patchelf or system ldconfig setup.
#   - Supports --software (or ESPECTRAL_SOFTWARE=1) to force Mesa lavapipe Vulkan
#     software rendering when hardware Vulkan drivers are unavailable/broken.
cat > "$STAGE/usr/bin/$PKG" <<'EOF'
#!/bin/sh
set -eu

SELF_DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
if [ -n "${ESPECTRAL_APP_DIR:-}" ] && [ -x "$ESPECTRAL_APP_DIR/espectral-client.bin" ]; then
  APP_DIR="$ESPECTRAL_APP_DIR"
elif [ -x "$SELF_DIR/../lib/Espectral Client/espectral-client.bin" ]; then
  APP_DIR="$(CDPATH= cd -- "$SELF_DIR/../lib/Espectral Client" && pwd)"
else
  APP_DIR="/usr/lib/Espectral Client"
fi

LD_LIBRARY_PATH="$APP_DIR${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
export LD_LIBRARY_PATH

SOFTWARE="${ESPECTRAL_SOFTWARE:-0}"
SHOW_HELP=0
for arg in "$@"; do
  case "$arg" in
    --help|-h) SHOW_HELP=1 ;;
    --software) SOFTWARE=1 ;;
  esac
done

if [ "$SHOW_HELP" = "1" ]; then
  cat <<'USAGE'
Espectral Client

Usage: espectral-client [OPTIONS]

Options:
  --software              Force Mesa lavapipe software Vulkan rendering
  --data-dir <DIR>        Override launcher data directory
  --launch <INSTANCE>     Launch an instance immediately on startup
  --dry-run <INSTANCE>    Resolve classpath & JVM args and print preview
  --route <ROUTE>         Open directly to a UI route
  --theme <dark|light>    Override UI theme
  --lang <es|en>          Override UI language
  --allow-multi           Allow multiple launcher windows simultaneously
  --mcp                   Run the stdio MCP server
  -h, --help              Show this help and exit

Environment:
  ESPECTRAL_SOFTWARE=1      Same as --software
  ESPECTRAL_FORCE_WAYLAND=1 Keep Wayland on WSLg instead of XWayland fallback
USAGE
  exit 0
fi

# Strip --software before forwarding remaining arguments to the native binary.
if [ "$SOFTWARE" = "1" ]; then
  LVP_ICD=""
  for cand in \
    /usr/share/vulkan/icd.d/lvp_icd.x86_64.json \
    /usr/share/vulkan/icd.d/lvp_icd.json \
    /etc/vulkan/icd.d/lvp_icd.x86_64.json \
    /etc/vulkan/icd.d/lvp_icd.json
  do
    if [ -r "$cand" ]; then
      LVP_ICD="$cand"
      break
    fi
  done
  if [ -n "$LVP_ICD" ]; then
    VK_DRIVER_FILES="$LVP_ICD"
    VK_ICD_FILENAMES="$LVP_ICD"
    LIBGL_ALWAYS_SOFTWARE=1
    export VK_DRIVER_FILES VK_ICD_FILENAMES LIBGL_ALWAYS_SOFTWARE
  else
    printf 'espectral-client: warning: --software requested but Mesa lavapipe ICD not found; install mesa-vulkan-drivers\n' >&2
  fi
fi

# On WSLg, prefer X11/XWayland when DISPLAY is set so windows have native chrome.
if [ -n "${WSL_DISTRO_NAME:-}" ] && [ -n "${DISPLAY:-}" ] && [ "${ESPECTRAL_FORCE_WAYLAND:-0}" != "1" ]; then
  WAYLAND_DISPLAY=""
  export WAYLAND_DISPLAY
fi

# Rebuild positional args without --software (POSIX-safe, preserves spaces).
if [ "$SOFTWARE" = "1" ]; then
  count=$#
  i=0
  while [ "$i" -lt "$count" ]; do
    arg="$1"
    shift
    if [ "$arg" != "--software" ]; then
      set -- "$@" "$arg"
    fi
    i=$((i + 1))
  done
fi

exec "$APP_DIR/espectral-client.bin" "$@"
EOF
chmod 0755 "$STAGE/usr/bin/$PKG"

# ---- branding (mod jars + branding.json) ----
BRANDING_SRC="$ROOT/assets/branding"
[[ -f "$BRANDING_SRC/branding.json" ]] || {
  echo "ERROR: $BRANDING_SRC/branding.json missing" >&2
  exit 1
}
cp -a "$BRANDING_SRC/." "$STAGE/$APP_LIB/branding/"
find "$STAGE/$APP_LIB/branding" -name '.DS_Store' -delete 2>/dev/null || true
find "$STAGE/$APP_LIB/branding" -type d -exec chmod 0755 {} +
find "$STAGE/$APP_LIB/branding" -type f -exec chmod 0644 {} +

# ---- UI assets (blood/assets: fonts, backgrounds, images) ----
if [[ -d "$BLOOD_DIR/assets" ]]; then
  cp -a "$BLOOD_DIR/assets/." "$STAGE/$APP_LIB/assets/"
  find "$STAGE/$APP_LIB/assets" -name '.DS_Store' -delete 2>/dev/null || true
  find "$STAGE/$APP_LIB/assets" -type d -exec chmod 0755 {} +
  find "$STAGE/$APP_LIB/assets" -type f -exec chmod 0644 {} +
fi

# ---- icons ----
ICON_32="$BLOOD_DIR/assets/images/favicon.png"
ICON_256="$BLOOD_DIR/assets/images/logo_circle.png"
[[ -f "$ICON_32" ]]  || { echo "ERROR: $ICON_32 missing" >&2; exit 1; }
[[ -f "$ICON_256" ]] || { echo "ERROR: $ICON_256 missing" >&2; exit 1; }
install -m 0644 "$ICON_32"  "$STAGE/usr/share/icons/hicolor/32x32/apps/$PKG.png"
install -m 0644 "$ICON_256" "$STAGE/usr/share/icons/hicolor/256x256/apps/$PKG.png"

# ---- desktop entry, MIME type, copyright, maintainer scripts (strict LF) ----
cat > "$STAGE/usr/share/applications/Espectral Client.desktop" <<'EOF'
[Desktop Entry]
Type=Application
Name=Espectral Client
Name[es]=Espectral Client
GenericName=Minecraft launcher
GenericName[es]=Lanzador de Minecraft
Comment=Espectral Client launcher
Comment[es]=Lanzador de Espectral Client
Exec=espectral-client %u
TryExec=espectral-client
Icon=espectral-client
Terminal=false
Categories=Game;
Keywords=minecraft;launcher;modpack;
Keywords[es]=minecraft;lanzador;modpack;
StartupNotify=true
StartupWMClass=espectral-client
MimeType=application/x-modrinth-modpack;x-scheme-handler/espectral;
Actions=Software;

[Desktop Action Software]
Name=Launch in Software GPU Mode
Name[es]=Iniciar en modo GPU por software
Exec=espectral-client --software %u
EOF
chmod 0644 "$STAGE/usr/share/applications/Espectral Client.desktop"

cat > "$STAGE/usr/share/mime/packages/$PKG.xml" <<'EOF'
<?xml version="1.0" encoding="UTF-8"?>
<mime-info xmlns="http://www.freedesktop.org/standards/shared-mime-info">
  <mime-type type="application/x-modrinth-modpack">
    <comment>Modrinth modpack</comment>
    <comment xml:lang="es">Modpack de Modrinth</comment>
    <acronym>MRPACK</acronym>
    <expanded-acronym>Modrinth Modpack</expanded-acronym>
    <sub-class-of type="application/zip"/>
    <glob pattern="*.mrpack" weight="80"/>
    <magic priority="60">
      <match type="string" value="PK\003\004" offset="0"/>
    </magic>
    <icon name="espectral-client"/>
  </mime-type>
</mime-info>
EOF
chmod 0644 "$STAGE/usr/share/mime/packages/$PKG.xml"

cat > "$STAGE/usr/share/doc/$PKG/copyright" <<'EOF'
Espectral Client — Minecraft launcher.

Un lanzador de Minecraft centrado en un arranque rápido (JDK gestionado y
compilación AOT) para las instancias de Espectral.

Minecraft is a trademark of Mojang Synergies AB. This launcher is not
affiliated with or endorsed by Mojang or Microsoft.

Espectral Client se distribuye bajo la licencia GPL-3.0-only; el código fuente
está en <https://github.com/hensito701/espectral-client>.

On Debian systems the full text of the GNU General Public License version 3
can be found in /usr/share/common-licenses/GPL-3.
EOF
chmod 0644 "$STAGE/usr/share/doc/$PKG/copyright"

cat > "$STAGE/DEBIAN/postinst" <<'EOF'
#!/bin/sh
set -e

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q /usr/share/applications || true
fi

if command -v update-mime-database >/dev/null 2>&1; then
  update-mime-database /usr/share/mime || true
fi

if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi

exit 0
EOF
chmod 0755 "$STAGE/DEBIAN/postinst"

cat > "$STAGE/DEBIAN/postrm" <<'EOF'
#!/bin/sh
set -e

case "${1:-}" in
  remove|purge)
    if command -v update-desktop-database >/dev/null 2>&1; then
      update-desktop-database -q /usr/share/applications || true
    fi
    if command -v update-mime-database >/dev/null 2>&1; then
      update-mime-database /usr/share/mime || true
    fi
    if command -v gtk-update-icon-cache >/dev/null 2>&1; then
      gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
    fi
    ;;
esac

exit 0
EOF
chmod 0755 "$STAGE/DEBIAN/postrm"

for s in postinst postrm; do
  head -n1 "$STAGE/DEBIAN/$s" | grep -qx '#!/bin/sh' || { echo "ERROR: DEBIAN/$s has invalid shebang" >&2; exit 1; }
done

# ---- DEBIAN/control + md5sums ----
INSTALLED_KB="$(du -sk --exclude=DEBIAN "$STAGE" | cut -f1)"
DEPENDS="libc6 (>= ${GLIBC:-2.35}), libcurl4 | libcurl3-gnutls, libvulkan1, libfreetype6, libharfbuzz0b, libfontconfig1, libx11-6, libxcb1, libxkbcommon0, libwayland-client0"
RECOMMENDS="mesa-vulkan-drivers, fonts-dejavu-core, xdg-utils, pkexec | policykit-1, ca-certificates"

cat > "$STAGE/DEBIAN/control" <<EOF
Package: $PKG
Version: $VERSION
Architecture: amd64
Installed-Size: $INSTALLED_KB
Maintainer: EspectralClient
Priority: optional
Section: games
Depends: $DEPENDS
Recommends: $RECOMMENDS
Homepage: https://espectral.uhce.top
Description: Espectral Client launcher
 Lanzador de Minecraft de Espectral con JDK gestionado y arranque AOT.
 .
 Espectral Client is an open source Minecraft launcher with a managed
 JDK and AOT-accelerated startup, built for the Espectral instances.
 Bundled with libwgpu_native.so and optional Mesa lavapipe --software mode.
 .
 Minecraft is a trademark of Mojang Synergies AB. This launcher is not
 affiliated with or endorsed by Mojang or Microsoft.
EOF

( cd "$STAGE" && find usr -type f -print0 | sort -z | xargs -0 md5sum > DEBIAN/md5sums )

# ---- build .deb ----
mkdir -p "$OUT_DIR"
rm -f "$DEB" "$DEB.sig"

DEB_OPTS=(--root-owner-group -Zxz)
DPKG_DEB_HELP="$(dpkg-deb --help 2>/dev/null || true)"
case "$DPKG_DEB_HELP" in
  *--threads-max*) DEB_OPTS+=(--threads-max=0) ;;
esac
dpkg-deb "${DEB_OPTS[@]}" --build "$STAGE" "$DEB" >/dev/null

echo "[blood-deb] built: $DEB ($(stat -c %s "$DEB") bytes, $(du -h "$DEB" | cut -f1))"

# ---- updater signing (never prints or copies signing keys) ----
if [[ "$ALLOW_UNSIGNED" != "1" ]]; then
  if [[ -n "${TAURI_SIGNING_PRIVATE_KEY:-}" ]] || [[ -f "$ROOT/.keys/espectral.key" ]]; then
    if [[ -x "$ROOT/scripts/sign-update.sh" ]]; then
      "$ROOT/scripts/sign-update.sh" "$DEB"
    elif [[ -f "$ROOT/scripts/sign-update.sh" ]]; then
      bash "$ROOT/scripts/sign-update.sh" "$DEB"
    else
      echo "ERROR: $ROOT/scripts/sign-update.sh not found" >&2
      exit 1
    fi
  else
    echo "ERROR: no signing key (set TAURI_SIGNING_PRIVATE_KEY or provide $ROOT/.keys/espectral.key); pass --unsigned for an unsigned build" >&2
    exit 1
  fi
else
  echo "[blood-deb] --unsigned: signing skipped"
fi

echo
echo "[blood-deb] control summary:"
dpkg-deb -f "$DEB" Package Version Architecture Maintainer Installed-Size Depends Recommends
echo "[blood-deb] sha256:"
sha256sum "$DEB"
[[ -f "$DEB.sig" ]] && sha256sum "$DEB.sig"
echo "[blood-deb] done."
