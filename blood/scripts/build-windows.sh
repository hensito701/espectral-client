#!/usr/bin/env bash
# Cross-compile & link a native Windows x86-64 Direct3D 12 executable
# (blood/dist/espectral-blood.exe) directly from Linux/WSL2 using:
#   1. Linux `blood build --emit ir --target x86_64-pc-windows-msvc`
#   2. `clang-19` compiling the Win64 LLVM IR shards + `pkg/ui/win/*.c`
#   3. `llvm-rc-19` embedding PerMonitorV2 DPI + UTF-8 + longPathAware manifest & app icon
#   4. `lld-link-19` linking against xwin-cached static MSVC CRT (`libcmt` +
#      `libvcruntime` + `libucrt`) & Windows 11 SDK — zero MinGW DLLs and zero
#      `VCRUNTIME140.dll` / VC++ Redistributable dependency (fixes upstream
#      Blood issue #1470 on fresh Windows 10/11 installs).
#
# Usage:
#   ./blood/scripts/build-windows.sh            # GUI subsystem (no console window)
#   ./blood/scripts/build-windows.sh --console  # CONSOLE subsystem (for CLI stdout)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
ROOT="$(cd "${BLOOD_DIR}/.." && pwd)"
XWIN_DIR="${ESPECTRAL_XWIN_DIR:-${HOME}/.cache/espectral-xwin}"
WS_HASH="$(printf '%s' "$BLOOD_DIR" | sha256sum | cut -c1-12)"
CACHE_ROOT="${ESPECTRAL_WIN64_CACHE_DIR:-${HOME}/.cache/espectral-blood-win64-${WS_HASH}}"
IR_DIR="${CACHE_ROOT}/ir"
OBJ_DIR="${CACHE_ROOT}/obj"
OUT_DIR="${BLOOD_DIR}/dist"
OUT_EXE="${OUT_EXE:-${OUT_DIR}/espectral-blood.exe}"

CLANG="${WIN_CLANG:-clang-19}"
LLD_LINK="${WIN_LLD_LINK:-lld-link-19}"
LLVM_RC="${WIN_LLVM_RC:-llvm-rc-19}"
JOBS="${WIN_JOBS:-$(nproc)}"

SUBSYSTEM="/SUBSYSTEM:WINDOWS"
ENTRY_FLAG="/ENTRY:mainCRTStartup"
if [[ "${1:-}" == "--console" ]]; then
    SUBSYSTEM="/SUBSYSTEM:CONSOLE"
    ENTRY_FLAG=""
fi

for tool in "$CLANG" "$LLD_LINK" "$LLVM_RC"; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "error: required tool '$tool' not found in PATH" >&2
        exit 1
    fi
done

if [[ ! -d "${XWIN_DIR}/crt/lib/x86_64" || ! -d "${XWIN_DIR}/sdk/lib/um/x86_64" ]]; then
    echo "error: xwin Windows SDK/CRT cache not found at ${XWIN_DIR}" >&2
    echo "hint: xwin --accept-license --arch x86_64 splat --output ${XWIN_DIR}" >&2
    exit 1
fi

mkdir -p "$OUT_DIR" "$(dirname "$OUT_EXE")" "$CACHE_ROOT"
rm -rf "$IR_DIR" "$OBJ_DIR"
mkdir -p "$OBJ_DIR"

t0=$(date +%s%3N)
export BLOOD_CPU="${BLOOD_CPU:-x86-64}"
echo "[1/4] Emitting x86_64-pc-windows-msvc LLVM IR + pkg/ui/win C sources (cpu=${BLOOD_CPU})..."
"${SCRIPT_DIR}/blood-run.sh" build espectral.app.main --emit ir --target x86_64-pc-windows-msvc -o "$IR_DIR"

t1=$(date +%s%3N)
echo "[2/4] Compiling LLVM IR shards (${JOBS} parallel jobs)..."
export WIN_CLANG_BIN="$CLANG"
export WIN_OBJ_DIR="$OBJ_DIR"
find "$IR_DIR" -maxdepth 1 -name '*.ll' -print0 \
  | xargs -0 -n 1 -P "$JOBS" bash -c '
      ll="$1"
      base="$(basename "$ll" .ll)"
      exec "$WIN_CLANG_BIN" -c -O3 -march=x86-64 -ffp-contract=off -Wno-override-module \
        -ffunction-sections -fdata-sections -faddrsig -fms-runtime-lib=static \
        -ffile-compilation-dir=. -fdebug-compilation-dir=. \
        --target=x86_64-pc-windows-msvc "$ll" -o "${WIN_OBJ_DIR}/${base}.obj"
    ' _

t2=$(date +%s%3N)
echo "[3/4] Compiling pkg/ui/win native Direct3D 12 / DirectWrite / Win32 / UIA C sources..."
NATIVE_CFLAGS=(
    -c -O3 -std=c23
    -DWIN32_LEAN_AND_MEAN -DNOMINMAX -DUNICODE -D_UNICODE -DCOBJMACROS
    -march=x86-64 -fms-runtime-lib=static -fms-extensions
    -ffile-compilation-dir=. -fdebug-compilation-dir=.
    --target=x86_64-pc-windows-msvc
    -Wno-pragma-pack -Wno-microsoft-anon-tag -Wno-ignored-attributes
    -I "${IR_DIR}/native/p0000"
    -I "${IR_DIR}/native/p0000/win"
    -I "${IR_DIR}/native/p0000/mac"
    -isystem "${XWIN_DIR}/crt/include"
    -isystem "${XWIN_DIR}/sdk/include/ucrt"
    -isystem "${XWIN_DIR}/sdk/include/um"
    -isystem "${XWIN_DIR}/sdk/include/shared"
)

mapfile -t NATIVE_SRCS < <(awk '/^native-src: / { print $2 }' "${IR_DIR}/MANIFEST.txt")
native_pids=()
for rel in "${NATIVE_SRCS[@]}"; do
    src="${IR_DIR}/${rel}"
    cname="${rel//\//_}"
    "$CLANG" "${NATIVE_CFLAGS[@]}" -I "$(dirname "$src")" "$src" -o "${OBJ_DIR}/native_${cname}.obj" &
    native_pids+=($!)
done
for pid in "${native_pids[@]}"; do
    wait "$pid"
done

# Compile Windows CRT initializer that applies resource ID 1 (icon.ico) to top-level HWNDs
"$CLANG" "${NATIVE_CFLAGS[@]}" -Wall -Wextra -Werror "${SCRIPT_DIR}/win_icon.c" -o "${OBJ_DIR}/win_icon.obj"

# Compile Windows RT_MANIFEST (PerMonitorV2 DPI + UTF-8 + longPathAware + asInvoker) + optional app icon
RES_DIR="${CACHE_ROOT}/res"
mkdir -p "$RES_DIR"
cat > "${RES_DIR}/espectral.manifest" <<'EOF'
<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
  <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3">
    <security>
      <requestedPrivileges>
        <requestedExecutionLevel level="asInvoker" uiAccess="false"/>
      </requestedPrivileges>
    </security>
  </trustInfo>
  <compatibility xmlns="urn:schemas-microsoft-com:compatibility.v1">
    <application>
      <supportedOS Id="{8e0f7a12-bfb3-4fe8-b9a5-48fd50a15a9a}"/>
    </application>
  </compatibility>
  <application xmlns="urn:schemas-microsoft-com:asm.v3">
    <windowsSettings>
      <activeCodePage xmlns="http://schemas.microsoft.com/SMI/2019/WindowsSettings">UTF-8</activeCodePage>
      <longPathAware xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">true</longPathAware>
      <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true/pm</dpiAware>
      <dpiAwareness xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">PerMonitorV2</dpiAwareness>
    </windowsSettings>
  </application>
</assembly>
EOF

# Resolve PE VERSIONINFO version from package.json -> paths.blood -> 1.17.4.
APP_VERSION="${VERSION:-}"
if [[ -z "$APP_VERSION" && -f "${ROOT}/package.json" ]]; then
    if command -v python3 >/dev/null 2>&1; then
        APP_VERSION="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1], encoding="utf-8")).get("version",""))' "${ROOT}/package.json" 2>/dev/null || true)"
    elif command -v node >/dev/null 2>&1; then
        APP_VERSION="$(node -e 'console.log(JSON.parse(require("fs").readFileSync(process.argv[1],"utf8")).version||"")' "${ROOT}/package.json" 2>/dev/null || true)"
    fi
fi
if [[ -z "$APP_VERSION" && -f "${BLOOD_DIR}/core/paths.blood" ]]; then
    APP_VERSION="$(sed -nE 's/^[[:space:]]*pub[[:space:]]+const[[:space:]]+VERSION[[:space:]]*:[[:space:]]*str[[:space:]]*=[[:space:]]*"([^"]+)".*/\1/p' "${BLOOD_DIR}/core/paths.blood" | head -1)"
fi
APP_VERSION="${APP_VERSION:-1.17.4}"
APP_VERSION_RC="${APP_VERSION//[\"\\]/}"
VI_BASE="${APP_VERSION_RC%%[-+]*}"
IFS='.' read -r v1 v2 v3 v4 <<< "$VI_BASE"
v1="${v1//[^0-9]/}"; v2="${v2//[^0-9]/}"; v3="${v3//[^0-9]/}"; v4="${v4//[^0-9]/}"
VI_COMMA="${v1:-0},${v2:-0},${v3:-0},${v4:-0}"

cat > "${RES_DIR}/espectral.rc" <<EOF
1 24 "espectral.manifest"
1 VERSIONINFO
FILEVERSION ${VI_COMMA}
PRODUCTVERSION ${VI_COMMA}
FILEFLAGSMASK 0x3fL
FILEFLAGS 0x0L
FILEOS 0x40004L
FILETYPE 0x1L
FILESUBTYPE 0x0L
BEGIN
  BLOCK "StringFileInfo"
  BEGIN
    BLOCK "040904b0"
    BEGIN
      VALUE "CompanyName", "Espectral\0"
      VALUE "FileDescription", "Espectral Client\0"
      VALUE "FileVersion", "${APP_VERSION_RC}\0"
      VALUE "InternalName", "espectral-client\0"
      VALUE "LegalCopyright", "GPL-3.0-only\0"
      VALUE "OriginalFilename", "espectral-client.exe\0"
      VALUE "ProductName", "Espectral Client\0"
      VALUE "ProductVersion", "${APP_VERSION_RC}\0"
    END
  END
  BLOCK "VarFileInfo"
  BEGIN
    VALUE "Translation", 0x0409, 1200
  END
END
EOF
if [[ -f "${BLOOD_DIR}/assets/images/icon.ico" ]]; then
    cp "${BLOOD_DIR}/assets/images/icon.ico" "${RES_DIR}/icon.ico"
    printf '1 ICON "icon.ico"\n' >> "${RES_DIR}/espectral.rc"
fi
(cd "$RES_DIR" && "$LLVM_RC" /fo "${OBJ_DIR}/espectral.res" espectral.rc)

t3=$(date +%s%3N)
echo "[4/4] Linking ${OUT_EXE} via ${LLD_LINK} (${SUBSYSTEM})..."
RSP="${OBJ_DIR}/link.rsp"
find "$OBJ_DIR" -maxdepth 1 \( -name '*.obj' -o -name '*.res' \) -print | sort | sed 's/.*/"&"/' > "$RSP"

LINK_ARGS=(
    /NOLOGO
    /Brepro
    /MACHINE:X64
    "$SUBSYSTEM"
    /STACK:8388608
    /NODEFAULTLIB:msvcrt
    /NODEFAULTLIB:vcruntime
    /NODEFAULTLIB:ucrt
    /OPT:REF
    /OPT:ICF
    /INCLUDE:espectral_win_icon_init_ptr
    /DEBUG:NONE
    /MANIFEST:NO
    "/LIBPATH:${XWIN_DIR}/crt/lib/x86_64"
    "/LIBPATH:${XWIN_DIR}/sdk/lib/ucrt/x86_64"
    "/LIBPATH:${XWIN_DIR}/sdk/lib/um/x86_64"
    "/OUT:${OUT_EXE}"
    "@${RSP}"
    kernel32.lib synchronization.lib bcrypt.lib ws2_32.lib
    legacy_stdio_definitions.lib libcmt.lib libvcruntime.lib libucrt.lib
    d3d12.lib dxgi.lib dwrite.lib dcomp.lib dwmapi.lib
    imm32.lib ole32.lib oleaut32.lib dxguid.lib user32.lib gdi32.lib winhttp.lib comdlg32.lib shell32.lib
)
if [[ -n "$ENTRY_FLAG" ]]; then
    LINK_ARGS=("$ENTRY_FLAG" "${LINK_ARGS[@]}")
fi

"$LLD_LINK" "${LINK_ARGS[@]}"

# Verify PE32+ x64, zero MinGW DLLs, and zero VCRUNTIME140 / VC++ Redist / dynamic CRT DLLs
READOBJ="${WIN_LLVM_READOBJ:-llvm-readobj-19}"
if ! command -v "$READOBJ" >/dev/null 2>&1; then
    READOBJ="$(command -v llvm-readobj || true)"
fi
if [[ -n "$READOBJ" ]]; then
    IMPORT_DLLS="$("$READOBJ" --coff-imports "$OUT_EXE" | awk '/Name:/ { print $2 }' | sort -u)"
    if [[ -z "$IMPORT_DLLS" ]]; then
        echo "error: failed to read PE32+ import table from ${OUT_EXE}" >&2
        exit 1
    fi
    BAD_DLLS="$(printf '%s\n' "$IMPORT_DLLS" | grep -iE '^(libgcc|libstdc|libwinpthread|msys|mingwm|zlib1|libssp|libc\+\+|vcruntime140|msvcp140|concrt140|vccorlib140|vcomp140|mfc140|msvcr[0-9]|msvcrt|ucrtbase|api-ms-win-crt-)' || true)"
    if [[ -n "$BAD_DLLS" ]]; then
        echo "error: forbidden MinGW or VC++ Redistributable / dynamic CRT DLL imports found: ${BAD_DLLS}" >&2
        exit 1
    fi
    DLL_COUNT="$(printf '%s\n' "$IMPORT_DLLS" | grep -c . || true)"
    echo "Audit: ${DLL_COUNT} PE import DLLs (0 MinGW, 0 VCRUNTIME140, 0 MSVCP140, static CRT verified)"
fi

t4=$(date +%s%3N)
size=$(stat -c %s "$OUT_EXE")
echo "OK: built ${OUT_EXE} (${size} bytes) — emit=$((t1-t0))ms ir=$((t2-t1))ms win-c=$((t3-t2))ms link=$((t4-t3))ms total=$((t4-t0))ms"
