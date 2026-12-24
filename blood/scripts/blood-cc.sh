#!/usr/bin/env bash
# Wrapper around clang-19 for Blood v0.0.22 on Linux.
# Blood (including v0.0.22, upstream #229) passes -fno-gnu-inline-asm to external FFI C compiles, which
# conflicts with its own pkg/ui/linux/ui_linux.h UI_LINUX_DEP_LIB macro
# (__asm__(".section .deplibs,...")). Stripping that single flag lets pkg/ui
# compile and link cleanly against system Wayland/XCB/FreeType/HarfBuzz/wgpu.
set -euo pipefail
filtered=()
for a in "$@"; do
  if [ "$a" != "-fno-gnu-inline-asm" ]; then
    filtered+=("$a")
  fi
done
exec clang-19 "${filtered[@]}"
