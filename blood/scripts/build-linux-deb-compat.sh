#!/usr/bin/env bash
# ==========================================================================
# build-linux-deb-compat.sh — build a reproducible Debian 12 (glibc 2.36)
# or Ubuntu 22.04 (glibc 2.35) amd64 .deb package for Espectral Client
# inside an isolated Docker/Podman container.
#
# Why:
#   Linux binaries built on Ubuntu 24.04 (glibc 2.39) will not start on
#   Debian 12 (glibc 2.36) or Ubuntu 22.04 (glibc 2.35). This script builds
#   the native release binary and .deb inside a reproducible container with
#   pinned, SHA-256-verified Blood 0.0.30 and wgpu-native v29.0.1.1, enforces
#   --max-glibc inside the container, and copies the .deb out to the host.
#
# Security:
#   - NEVER mounts .keys/, .env, .git/, or the repository root into the
#     container. Only blood/ and assets/branding/ are mounted read-only.
#   - NEVER passes TAURI_SIGNING_PRIVATE_KEY* into the container.
#   - Host-side signing runs AFTER the container exits via
#     scripts/sign-update.sh whenever a key is present and --unsigned is off.
#
# Output paths:
#   Default:          blood/dist/espectral-client_<ver>_amd64.deb (+ .sig)
#   --release-layout: build/linux/espectral-client_<ver>_amd64.deb (+ .sig)
#
# Usage:
#   blood/scripts/build-linux-deb-compat.sh
#   blood/scripts/build-linux-deb-compat.sh --release-layout
#   blood/scripts/build-linux-deb-compat.sh --image ubuntu:22.04 --release-layout
#   blood/scripts/build-linux-deb-compat.sh --dry-run --release-layout
#
# Options / Environment:
#   --image <img_name>    base image: debian:bookworm (default, glibc 2.36)
#                         or ubuntu:22.04 (glibc 2.35)
#   --release-layout      output to build/linux/espectral-client_<ver>_amd64.deb
#   --unsigned            skip host updater .sig signing after container exits
#   --version <ver>       package version (default: paths.blood, package.json, or 1.17.4)
#   --max-glibc <ver>     override glibc ceiling (default: 2.36 for bookworm,
#                         2.35 for ubuntu:22.04)
#   --dry-run             print Dockerfile and exact container/host commands
#                         without invoking Docker/Podman
#   -h, --help            show this help and exit
#   CONTAINER_RT=<bin>    override container runtime (default: auto-detect docker/podman)
# ==========================================================================
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ROOT="$(cd "${BLOOD_DIR}/.." && pwd)"

BLOOD_VERSION="0.0.30"
BLOOD_SHA256="634709a5df3dcea0b6922ad6d48c426cfe92987f1457c4a13e678ab4915cf1ab"
WGPU_NATIVE_VERSION="v29.0.1.1"
WGPU_NATIVE_SHA256="95a4d90c071005a98d03eab348beaa6b07e16eb00d1dcdb9f8348f75eb97ec5a"

BASE_IMAGE="debian:bookworm"
RELEASE_LAYOUT=0
ALLOW_UNSIGNED=0
DRY_RUN=0
VERSION="${VERSION:-}"
MAX_GLIBC=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --image)
      [[ $# -ge 2 ]] || { echo "ERROR: --image requires a value (debian:bookworm|ubuntu:22.04)" >&2; exit 1; }
      BASE_IMAGE="$2"; shift ;;
    --image=*)        BASE_IMAGE="${1#--image=}" ;;
    --release-layout) RELEASE_LAYOUT=1 ;;
    --unsigned)       ALLOW_UNSIGNED=1 ;;
    --dry-run)        DRY_RUN=1 ;;
    --version)
      [[ $# -ge 2 ]] || { echo "ERROR: --version requires a value" >&2; exit 1; }
      VERSION="$2"; shift ;;
    --version=*)      VERSION="${1#--version=}" ;;
    --max-glibc)
      [[ $# -ge 2 ]] || { echo "ERROR: --max-glibc requires a value (e.g. 2.36)" >&2; exit 1; }
      MAX_GLIBC="$2"; shift ;;
    --max-glibc=*)    MAX_GLIBC="${1#--max-glibc=}" ;;
    -h|--help)        sed -n '2,43p' "$0"; exit 0 ;;
    *) echo "ERROR: unknown argument: $1" >&2; exit 1 ;;
  esac
  shift
done

case "$BASE_IMAGE" in
  debian:bookworm)
    LLVM_DISTRO="bookworm"
    DEFAULT_MAX_GLIBC="2.36"
    ;;
  ubuntu:22.04)
    LLVM_DISTRO="jammy"
    DEFAULT_MAX_GLIBC="2.35"
    ;;
  *)
    echo "ERROR: unsupported --image '$BASE_IMAGE' (supported: debian:bookworm, ubuntu:22.04)" >&2
    exit 1
    ;;
esac

MAX_GLIBC="${MAX_GLIBC:-$DEFAULT_MAX_GLIBC}"
if ! [[ "$MAX_GLIBC" =~ ^[0-9]+(\.[0-9]+)*$ ]]; then
  echo "ERROR: invalid --max-glibc version: '$MAX_GLIBC' (expected e.g. 2.36)" >&2
  exit 1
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

PKG="espectral-client"
DEB_NAME="${PKG}_${VERSION}_amd64.deb"
if [[ "$RELEASE_LAYOUT" == "1" ]]; then
  HOST_OUT_DIR="$ROOT/build/linux"
  CONTAINER_DEB_PATH="/work/build/linux/$DEB_NAME"
  DEB_LAYOUT_FLAG="--release-layout"
else
  HOST_OUT_DIR="$BLOOD_DIR/dist"
  CONTAINER_DEB_PATH="/work/blood/dist/$DEB_NAME"
  DEB_LAYOUT_FLAG=""
fi
HOST_DEB="$HOST_OUT_DIR/$DEB_NAME"

IMAGE_TAG="espectral-blood-deb-compat:${LLVM_DISTRO}-blood${BLOOD_VERSION}-wgpu${WGPU_NATIVE_VERSION}"

# ---- detect container runtime (docker or podman, overridable via CONTAINER_RT) ----
RT="${CONTAINER_RT:-}"
if [[ -z "$RT" ]]; then
  if command -v docker >/dev/null 2>&1; then
    RT="docker"
  elif command -v podman >/dev/null 2>&1; then
    RT="podman"
  fi
fi

# ---- generate reproducible Dockerfile ----
WORK_TMP="$(mktemp -d "${TMPDIR:-/tmp}/espectral-deb-compat.XXXXXX")"
trap 'rm -rf "$WORK_TMP"' EXIT
DOCKERFILE="$WORK_TMP/Dockerfile"
OUT_STAGE="$WORK_TMP/out"
mkdir -p "$OUT_STAGE"

cat > "$DOCKERFILE" <<EOF
FROM ${BASE_IMAGE}

ENV DEBIAN_FRONTEND=noninteractive
ENV BLOOD_VERSION=${BLOOD_VERSION}
ENV BLOOD_SHA256=${BLOOD_SHA256}
ENV WGPU_NATIVE_VERSION=${WGPU_NATIVE_VERSION}
ENV WGPU_NATIVE_SHA256=${WGPU_NATIVE_SHA256}

RUN apt-get update && apt-get install -y --no-install-recommends \\
      ca-certificates curl git gnupg unzip tar python3 patchelf \\
      build-essential dpkg-dev binutils pkg-config \\
      libwayland-dev libxkbcommon-dev libxcb1-dev libx11-dev \\
      libfreetype-dev libharfbuzz-dev libfontconfig1-dev \\
      libvulkan-dev mesa-vulkan-drivers \\
      libcurl4 libssl3 openssl \\
    && curl -fsSL https://apt.llvm.org/llvm-snapshot.gpg.key \\
      | gpg --dearmor -o /usr/share/keyrings/llvm-archive-keyring.gpg \\
    && printf 'deb [signed-by=/usr/share/keyrings/llvm-archive-keyring.gpg] https://apt.llvm.org/%s/ llvm-toolchain-%s-19 main\\n' \\
      '${LLVM_DISTRO}' '${LLVM_DISTRO}' > /etc/apt/sources.list.d/llvm-19.list \\
    && apt-get update && apt-get install -y --no-install-recommends \\
      clang-19 lld-19 llvm-19 \\
    && rm -rf /var/lib/apt/lists/*

RUN set -eu; \\
    archive="blood-\${BLOOD_VERSION}-linux-x86_64.tar.gz"; \\
    base="https://github.com/anomalyco/blood/releases/download/v\${BLOOD_VERSION}"; \\
    tmp="\$(mktemp -d)"; \\
    curl -fsSL "\${base}/\${archive}" -o "\${tmp}/\${archive}"; \\
    curl -fsSL "\${base}/SHA256SUMS.txt" -o "\${tmp}/SHA256SUMS.txt"; \\
    printf '%s  %s\\n' "\${BLOOD_SHA256}" "\${archive}" | (cd "\${tmp}" && sha256sum -c -); \\
    (cd "\${tmp}" && awk -v f="\${archive}" '\$2 == f { found=1; print } END { exit !found }' SHA256SUMS.txt | sha256sum -c -); \\
    mkdir -p /opt/blood /opt/blood/bin; \\
    tar -xzf "\${tmp}/\${archive}" -C /opt/blood; \\
    if [ -x /opt/blood/blood ] && [ ! -e /opt/blood/bin/blood ]; then \\
      ln -s /opt/blood/blood /opt/blood/bin/blood; \\
    fi; \\
    rm -rf "\${tmp}"; \\
    /opt/blood/bin/blood --version

RUN set -eu; \\
    tmp="\$(mktemp -d)"; \\
    curl -fsSL "https://github.com/gfx-rs/wgpu-native/releases/download/\${WGPU_NATIVE_VERSION}/wgpu-linux-x86_64-release.zip" \\
      -o "\${tmp}/wgpu.zip"; \\
    printf '%s  wgpu.zip\\n' "\${WGPU_NATIVE_SHA256}" | (cd "\${tmp}" && sha256sum -c -); \\
    unzip -q "\${tmp}/wgpu.zip" -d "\${tmp}/wgpu"; \\
    install -d -m 0755 /usr/local/include/webgpu; \\
    install -m 0644 "\${tmp}/wgpu/include/webgpu/webgpu.h" /usr/local/include/webgpu/webgpu.h; \\
    install -m 0644 "\${tmp}/wgpu/include/webgpu/wgpu.h" /usr/local/include/webgpu/wgpu.h; \\
    install -m 0755 "\${tmp}/wgpu/lib/libwgpu_native.so" /usr/local/lib/libwgpu_native.so; \\
    if [ -f "\${tmp}/wgpu/lib/libwgpu_native.a" ]; then \\
      install -m 0644 "\${tmp}/wgpu/lib/libwgpu_native.a" /usr/local/lib/libwgpu_native.a; \\
    fi; \\
    patchelf --set-soname libwgpu_native.so /usr/local/lib/libwgpu_native.so; \\
    ldconfig; \\
    rm -rf "\${tmp}"

ENV PATH="/opt/blood/bin:\${PATH}"
WORKDIR /work
EOF

# Build command executed inside the container (never mounts .keys/ or repo root).
CONTAINER_SCRIPT=$(cat <<EOF
set -euo pipefail
mkdir -p /work/blood /work/assets
tar -C /src/blood --exclude='./.blood' --exclude='./dist' -cf - . | tar -C /work/blood -xf -
cp -a /src/assets/branding /work/assets/branding
find /work/blood -type d -exec chmod 0755 {} +
find /work/blood -type f -exec chmod 0644 {} +
chmod 0755 /work/blood/scripts/*.sh

/work/blood/scripts/blood-run.sh pkg fetch
/work/blood/scripts/build.sh
/work/blood/scripts/build-linux-deb.sh \
  --skip-build \
  --unsigned \
  --version "${VERSION}" \
  --max-glibc "${MAX_GLIBC}" \
  ${DEB_LAYOUT_FLAG}

install -m 0644 "${CONTAINER_DEB_PATH}" "/out/${DEB_NAME}"
EOF
)

# ---- dry-run mode (works with zero container daemon) ----
if [[ "$DRY_RUN" == "1" ]]; then
  DISPLAY_RT="${RT:-docker}"
  echo "[deb-compat] --dry-run (runtime=${DISPLAY_RT}${RT:+, detected}${RT:-, not installed locally})"
  echo "[deb-compat] base-image=${BASE_IMAGE} max-glibc=${MAX_GLIBC} version=${VERSION}"
  echo "[deb-compat] host-output=${HOST_DEB}"
  echo "[deb-compat] security: mounts ONLY blood/ (:ro) and assets/branding/ (:ro); NEVER mounts .keys/ or repo root"
  echo
  echo "=== Generated Dockerfile ==="
  cat "$DOCKERFILE"
  echo
  echo "=== Step 1: Build compat toolchain image ==="
  printf '%q ' "$DISPLAY_RT" build -t "$IMAGE_TAG" -f "$DOCKERFILE" "$WORK_TMP"
  printf '\n'
  echo
  echo "=== Step 2: Compile & package inside container (unsigned, no .keys/ mounted) ==="
  printf '%q ' "$DISPLAY_RT" run --rm \
    -v "$ROOT/blood:/src/blood:ro" \
    -v "$ROOT/assets/branding:/src/assets/branding:ro" \
    -v "$OUT_STAGE:/out:rw" \
    "$IMAGE_TAG" \
    bash -euo pipefail -c "$CONTAINER_SCRIPT"
  printf '\n'
  echo
  echo "=== Step 3: Copy .deb to host & sign on HOST ==="
  printf 'install -d %q && install -m 0644 %q %q\n' "$HOST_OUT_DIR" "$OUT_STAGE/$DEB_NAME" "$HOST_DEB"
  if [[ "$ALLOW_UNSIGNED" == "1" ]]; then
    echo "# --unsigned: host signing skipped"
  else
    printf '# If TAURI_SIGNING_PRIVATE_KEY is set or .keys/espectral.key exists on host:\n'
    printf '%q %q\n' "$ROOT/scripts/sign-update.sh" "$HOST_DEB"
  fi
  exit 0
fi

# ---- validate host inputs and container runtime ----
[[ -f "$ROOT/assets/branding/branding.json" ]] || {
  echo "ERROR: $ROOT/assets/branding/branding.json missing" >&2
  exit 1
}

if [[ -z "$RT" ]] || ! command -v "$RT" >/dev/null 2>&1; then
  echo "ERROR: neither docker nor podman found in PATH (set CONTAINER_RT=<bin> or install docker/podman)" >&2
  exit 1
fi
if ! "$RT" info >/dev/null 2>&1; then
  echo "ERROR: container runtime '$RT' is not running or not accessible by this user" >&2
  exit 1
fi

echo "[deb-compat] runtime=$RT base=$BASE_IMAGE max-glibc=$MAX_GLIBC version=$VERSION"
echo "[deb-compat] building/reusing compat image: $IMAGE_TAG"
"$RT" build -t "$IMAGE_TAG" -f "$DOCKERFILE" "$WORK_TMP"

echo "[deb-compat] compiling and packaging inside container (blood/ & assets/branding/ mounted :ro; .keys/ NOT mounted)"
"$RT" run --rm \
  -v "$ROOT/blood:/src/blood:ro" \
  -v "$ROOT/assets/branding:/src/assets/branding:ro" \
  -v "$OUT_STAGE:/out:rw" \
  "$IMAGE_TAG" \
  bash -euo pipefail -c "$CONTAINER_SCRIPT"

[[ -f "$OUT_STAGE/$DEB_NAME" ]] || {
  echo "ERROR: container did not produce /out/$DEB_NAME" >&2
  exit 1
}

mkdir -p "$HOST_OUT_DIR"
rm -f "$HOST_DEB" "$HOST_DEB.sig"
install -m 0644 "$OUT_STAGE/$DEB_NAME" "$HOST_DEB"
echo "[deb-compat] copied to host: $HOST_DEB ($(stat -c %s "$HOST_DEB") bytes, $(du -h "$HOST_DEB" | cut -f1))"

# ---- host-side signing (keys NEVER enter container) ----
if [[ "$ALLOW_UNSIGNED" != "1" ]]; then
  if [[ -n "${TAURI_SIGNING_PRIVATE_KEY:-}" ]] || [[ -f "$ROOT/.keys/espectral.key" ]]; then
    if [[ -x "$ROOT/scripts/sign-update.sh" ]]; then
      "$ROOT/scripts/sign-update.sh" "$HOST_DEB"
    elif [[ -f "$ROOT/scripts/sign-update.sh" ]]; then
      bash "$ROOT/scripts/sign-update.sh" "$HOST_DEB"
    else
      echo "ERROR: $ROOT/scripts/sign-update.sh not found" >&2
      exit 1
    fi
  else
    echo "ERROR: no signing key (set TAURI_SIGNING_PRIVATE_KEY or provide $ROOT/.keys/espectral.key); pass --unsigned for an unsigned build" >&2
    exit 1
  fi
else
  echo "[deb-compat] --unsigned: host signing skipped"
fi

echo "[deb-compat] sha256:"
sha256sum "$HOST_DEB"
[[ -f "$HOST_DEB.sig" ]] && sha256sum "$HOST_DEB.sig"
echo "[deb-compat] done."
