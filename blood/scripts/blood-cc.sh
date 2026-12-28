#!/usr/bin/env bash
# Wrapper around clang-19 for Blood v0.0.22 on Linux.
# Blood (including v0.0.22, upstream #229) passes -fno-gnu-inline-asm to external FFI C compiles, which
# conflicts with its own pkg/ui/linux/ui_linux.h UI_LINUX_DEP_LIB macro
# (__asm__(".section .deplibs,...")). Stripping that single flag lets pkg/ui
# compile and link cleanly against system Wayland/XCB/FreeType/HarfBuzz/wgpu.
set -euo pipefail
filtered=()
for a in "$@"; do
  case "$a" in
    -fno-gnu-inline-asm) ;;
    -march=native|-march=x86-64-v3|-march=x86-64-v4)
      filtered+=("-march=${BLOOD_CPU:-x86-64}") ;;
    -mcpu=native|-mcpu=x86-64-v3|-mcpu=x86-64-v4)
      filtered+=("-mcpu=${BLOOD_CPU:-x86-64}") ;;
    -Wl,-mllvm,-mcpu=native|-Wl,-mllvm,-mcpu=x86-64-v3|-Wl,-mllvm,-mcpu=x86-64-v4)
      filtered+=("-Wl,-mllvm,-mcpu=${BLOOD_CPU:-x86-64}") ;;
    *)
      filtered+=("$a") ;;
  esac
done
exec clang-19 "${filtered[@]}"
