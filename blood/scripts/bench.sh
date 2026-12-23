#!/usr/bin/env bash
# Reproducible, apples-to-apples benchmark: Espectral Client Rust+Slint v1.14.2 vs Blood fork.
#
# Usage:
#   blood/scripts/bench.sh [options]
#
# Options:
#   --rust-bin PATH     Path to shipped Rust+Slint v1.14.2 binary
#   --blood-bin PATH    Path to built Blood binary (default: blood/dist/espectral-blood)
#   --runs N            Boot benchmark iterations per config (default: 5)
#   --idle-secs S       Idle settle & CPU sampling window in seconds (default: 5)
#   --skip-iteration    Skip Blood check/test/build iteration measurements
#   --with-cold         Also measure a cold Blood release build (fresh temp workspace copy)
#   --skip-skin3d       Skip 300x400 3D skin rasterizer microbenchmark
#   --json PATH         Write raw measured metrics JSON to PATH
#   -h, --help          Show this help
#
# Safety:
# - Uses fresh temp ESPECTRAL_DATA_DIR / --data-dir directories; never touches user data.
# - Kills any spawned GUI processes cleanly in an EXIT trap.
# - Saves & restores blood/app/pages_home.blood byte-identically during the 1-line edit test.
# - Never runs cargo release builds of espectral-client-ui (11.5-13.9 GB peak RAM).

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
BLOOD_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
REPO_ROOT="$(cd "$BLOOD_DIR/.." && pwd)"

DEFAULT_RUST_BIN="/home/hen/.gemini/antigravity/brain/63631249-4df6-44bf-8c81-b49660da889e/scratch/rust-baseline/deb/usr/bin/espectral-client"
RUST_BIN="$DEFAULT_RUST_BIN"
BLOOD_BIN="$BLOOD_DIR/dist/espectral-blood"
WGPU_SO="/usr/local/lib/libwgpu_native.so"
RUNS=5
IDLE_SECS=5
SKIP_ITERATION=0
WITH_COLD=0
SKIP_SKIN3D=0
JSON_OUT=""

while [ $# -gt 0 ]; do
  case "$1" in
    --rust-bin) RUST_BIN="$2"; shift 2 ;;
    --blood-bin) BLOOD_BIN="$2"; shift 2 ;;
    --runs) RUNS="$2"; shift 2 ;;
    --idle-secs) IDLE_SECS="$2"; shift 2 ;;
    --skip-iteration) SKIP_ITERATION=1; shift ;;
    --with-cold) WITH_COLD=1; shift ;;
    --skip-skin3d) SKIP_SKIN3D=1; shift ;;
    --json) JSON_OUT="$2"; shift 2 ;;
    -h|--help) sed -n '2,23p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "Unknown flag: $1" >&2; exit 2 ;;
  esac
done

if [ ! -x "$RUST_BIN" ]; then
  if [ -x "$REPO_ROOT/native/target/release/espectral-client" ]; then
    RUST_BIN="$REPO_ROOT/native/target/release/espectral-client"
  elif command -v espectral-client >/dev/null 2>&1; then
    RUST_BIN="$(command -v espectral-client)"
  else
    echo "ERROR: Rust baseline binary not found or not executable: $RUST_BIN" >&2
    exit 1
  fi
fi

if [ ! -x "$BLOOD_BIN" ]; then
  echo "Blood binary missing at $BLOOD_BIN — building release via blood/scripts/build.sh..." >&2
  "$SCRIPT_DIR/build.sh"
fi

if [ ! -f "$WGPU_SO" ]; then
  echo "WARNING: $WGPU_SO not found; Blood+wgpu combined size will be omitted." >&2
fi

for tool in python3 gzip size /usr/bin/time xvfb-run; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "ERROR: required tool missing: $tool" >&2
    exit 1
  fi
done

WORK_TMP="$(mktemp -d -t espectral-bench.XXXXXX)"
PAGES_HOME="$BLOOD_DIR/app/pages_home.blood"
PAGES_HOME_BACKUP=""
SPAWNED_PIDS=()

cleanup() {
  local rc=$?
  for pid in "${SPAWNED_PIDS[@]:-}"; do
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      for _ in 1 2 3 4 5 6 7 8 9 10; do
        kill -0 "$pid" 2>/dev/null || break
        sleep 0.1
      done
      kill -9 "$pid" 2>/dev/null || true
    fi
  done
  if [ -n "$PAGES_HOME_BACKUP" ] && [ -f "$PAGES_HOME_BACKUP" ]; then
    cp -p "$PAGES_HOME_BACKUP" "$PAGES_HOME"
  fi
  rm -rf "$WORK_TMP"
  exit "$rc"
}
trap cleanup EXIT INT TERM

# Resolve shared helper for Blood commands on ext4/NTFS
run_blood() {
  "$SCRIPT_DIR/blood-run.sh" "$@"
}

# Parse /usr/bin/time -v output file -> "elapsed_s max_rss_kb rc"
parse_time_v() {
  python3 - "$1" <<'PY'
import re, sys
txt = re.sub(r"\x1b\[[0-9;]*m", "", open(sys.argv[1], errors="replace").read())
m_el = re.search(r"Elapsed \(wall clock\) time \(h:mm:ss or m:ss\):\s*(?:(\d+):)?(\d+):(\d+(?:\.\d+)?)", txt)
if not m_el:
    m_el = re.search(r"Elapsed \(wall clock\) time[^\n]*?:\s+(\d+):(\d+(?:\.\d+)?)", txt)
    elapsed = int(m_el.group(1)) * 60 + float(m_el.group(2)) if m_el else -1.0
else:
    elapsed = int(m_el.group(1) or 0) * 3600 + int(m_el.group(2)) * 60 + float(m_el.group(3))
m_rss = re.search(r"Maximum resident set size \(kbytes\):\s*(\d+)", txt)
rss = int(m_rss.group(1)) if m_rss else -1
m_rc = re.search(r"Exit status:\s*(\d+)", txt)
rc = int(m_rc.group(1)) if m_rc else -1
print(f"{elapsed:.3f} {rss} {rc}")
PY
}

# Print min / median / max from newline-separated numbers
stats_line() {
  python3 -c '
import statistics, sys
vals = [float(line.strip()) for line in sys.stdin if line.strip()]
if not vals:
    print("n/a")
else:
    print(f"min={min(vals):.1f} med={statistics.median(vals):.1f} max={max(vals):.1f} (n={len(vals)})")
'
}

# Measure PSS/RSS/Private_Anon/idle CPU ticks for a live GUI process
# Args: label mode(xvfb|wayland) command...
measure_live_mem() {
  local label="$1"
  local mode="$2"
  shift 2
  local ddir
  ddir="$(mktemp -d -p "$WORK_TMP" mem.XXXXXX)"
  local out_file="$WORK_TMP/mem_result.txt"
  local log_file="$WORK_TMP/mem_stderr.log"

  local inner
  inner="$(mktemp -p "$WORK_TMP" mem_inner.XXXXXX.sh)"
  cat > "$inner" <<'INNER'
#!/usr/bin/env bash
set -euo pipefail
IDLE_SECS="$1"
OUT_FILE="$2"
LOG_FILE="$3"
shift 3
"$@" >"$LOG_FILE" 2>&1 &
PID=$!
trap 'kill "$PID" 2>/dev/null || true; wait "$PID" 2>/dev/null || true' EXIT
sleep "$IDLE_SECS"
if ! kill -0 "$PID" 2>/dev/null; then
  echo "EXITED_EARLY" > "$OUT_FILE"
  exit 0
fi
read_smaps() {
  awk '
    /^Rss:/ { rss=$2 }
    /^Pss:/ { pss=$2 }
    /^Pss_Anon:/ { panon=$2 }
    /^Private_Dirty:/ { pdirty=$2 }
    END { printf "%d %d %d %d\n", rss+0, pss+0, panon+0, pdirty+0 }
  ' "/proc/$1/smaps_rollup"
}
read_cpu_ticks() {
  awk '{ print $14 + $15 }' "/proc/$1/stat"
}
T0="$(read_cpu_ticks "$PID")"
SMAPS="$(read_smaps "$PID")"
sleep "$IDLE_SECS"
if ! kill -0 "$PID" 2>/dev/null; then
  echo "EXITED_AFTER_SAMPLE $SMAPS -1" > "$OUT_FILE"
  exit 0
fi
T1="$(read_cpu_ticks "$PID")"
DT=$((T1 - T0))
echo "OK $SMAPS $DT" > "$OUT_FILE"
INNER
  chmod +x "$inner"

  local -a env_prefix=()
  if [ "$mode" = "xvfb" ]; then
    env -u WAYLAND_DISPLAY xvfb-run -a -s "-screen 0 1280x800x24" \
      env ESPECTRAL_DATA_DIR="$ddir" bash "$inner" "$IDLE_SECS" "$out_file" "$log_file" "$@" || true
  else
    env ESPECTRAL_DATA_DIR="$ddir" bash "$inner" "$IDLE_SECS" "$out_file" "$log_file" "$@" || true
  fi

  local res
  res="$(cat "$out_file" 2>/dev/null || echo "FAILED")"
  if [[ "$res" == OK* ]]; then
    read -r _ rss_kb pss_kb panon_kb pdirty_kb dt <<< "$res"
    local clk_tck
    clk_tck="$(getconf CLK_TCK 2>/dev/null || echo 100)"
    local cpu_pct
    cpu_pct="$(python3 -c "print(f'{($dt / ($IDLE_SECS * $clk_tck)) * 100.0:.2f}')")"
    local rss_mb pss_mb panon_mb pdirty_mb
    rss_mb="$(python3 -c "print(f'{$rss_kb / 1024.0:.1f}')")"
    pss_mb="$(python3 -c "print(f'{$pss_kb / 1024.0:.1f}')")"
    panon_mb="$(python3 -c "print(f'{$panon_kb / 1024.0:.1f}')")"
    pdirty_mb="$(python3 -c "print(f'{$pdirty_kb / 1024.0:.1f}')")"
    printf "| %-42s | %7s MiB | %7s MiB | %7s MiB | %4s ticks (%s%%) |\n" \
      "$label" "$pss_mb" "$rss_mb" "$panon_mb" "$dt" "$cpu_pct"
    MEM_RECORDS+=("{\"label\":\"$label\",\"mode\":\"$mode\",\"pss_kb\":$pss_kb,\"rss_kb\":$rss_kb,\"pss_anon_kb\":$panon_kb,\"private_dirty_kb\":$pdirty_kb,\"idle_cpu_ticks\":$dt,\"idle_window_s\":$IDLE_SECS,\"idle_cpu_pct\":$cpu_pct}")
  else
    printf "| %-42s | %s |\n" "$label" "FAILED ($res)"
    MEM_RECORDS+=("{\"label\":\"$label\",\"mode\":\"$mode\",\"error\":\"$res\"}")
  fi
}

MEM_RECORDS=()
BOOT_RECORDS=()
ITER_RECORDS=()
SKIN_RECORDS=()

echo "================================================================================"
echo "Espectral Client Benchmark: Rust + Slint v1.14.2 vs Blood Fork"
echo "================================================================================"
echo "Host:      $(uname -srm)"
echo "CPU:       $(nproc) logical cores ($(awk -F: '/model name/{gsub(/^ +/,"",$2); print $2; exit}' /proc/cpuinfo 2>/dev/null || echo unknown))"
echo "RAM:       $(free -h | awk '/^Mem:/{print $2 " total, " $7 " available"}')"
echo "Blood:     $(blood --version 2>/dev/null || echo unknown)"
echo "Rust bin:  $RUST_BIN"
echo "Blood bin: $BLOOD_BIN"
echo "Display:   DISPLAY=${DISPLAY:-<unset>} WAYLAND_DISPLAY=${WAYLAND_DISPLAY:-<unset>}"
echo "Runs:      boot=$RUNS, idle=${IDLE_SECS}s+5s"
echo

# ------------------------------------------------------------------------------
# 1. Binary Size & Compressed Footprint
# ------------------------------------------------------------------------------
echo "## 1. Binary Size & Compressed Footprint"
echo
RUST_BYTES="$(stat -c '%s' "$RUST_BIN")"
BLOOD_BYTES="$(stat -c '%s' "$BLOOD_BIN")"
RUST_GZ="$(gzip -9 -c "$RUST_BIN" | wc -c)"
BLOOD_GZ="$(gzip -9 -c "$BLOOD_BIN" | wc -c)"
HAS_ZSTD=0
RUST_ZSTD=0
BLOOD_ZSTD=0
if command -v zstd >/dev/null 2>&1; then
  HAS_ZSTD=1
  RUST_ZSTD="$(zstd -19 -q -c "$RUST_BIN" | wc -c)"
  BLOOD_ZSTD="$(zstd -19 -q -c "$BLOOD_BIN" | wc -c)"
fi
HAS_XZ=0
RUST_XZ=0
BLOOD_XZ=0
if command -v xz >/dev/null 2>&1; then
  HAS_XZ=1
  RUST_XZ="$(xz -1 -T0 -c "$RUST_BIN" | wc -c)"
  BLOOD_XZ="$(xz -1 -T0 -c "$BLOOD_BIN" | wc -c)"
fi

WGPU_BYTES=0
WGPU_GZ=0
WGPU_ZSTD=0
WGPU_XZ=0
if [ -f "$WGPU_SO" ]; then
  WGPU_BYTES="$(stat -c '%s' "$WGPU_SO")"
  WGPU_GZ="$(gzip -9 -c "$WGPU_SO" | wc -c)"
  [ "$HAS_ZSTD" -eq 1 ] && WGPU_ZSTD="$(zstd -19 -q -c "$WGPU_SO" | wc -c)"
  [ "$HAS_XZ" -eq 1 ] && WGPU_XZ="$(xz -1 -T0 -c "$WGPU_SO" | wc -c)"
fi
COMBO_BYTES=$((BLOOD_BYTES + WGPU_BYTES))
COMBO_GZ=$((BLOOD_GZ + WGPU_GZ))
COMBO_ZSTD=$((BLOOD_ZSTD + WGPU_ZSTD))
COMBO_XZ=$((BLOOD_XZ + WGPU_XZ))

RUST_LDD_COUNT="$(ldd "$RUST_BIN" 2>/dev/null | grep -c '=>' || true)"
BLOOD_LDD_COUNT="$(ldd "$BLOOD_BIN" 2>/dev/null | grep -c '=>' || true)"

fmt_mib() { python3 -c "print(f'{$1 / (1024*1024):.2f}')"; }

printf "| %-30s | %12s | %9s | %12s | %9s | %12s |\n" \
  "Artifact" "Raw (bytes)" "Raw (MiB)" "gzip -9 (B)" "gzip MiB" "$([ "$HAS_ZSTD" -eq 1 ] && echo "zstd -19 (B)" || echo "xz -1 (B)")"
printf "|-%-30s-|-%12s:|-%9s:|-%12s:|-%9s:|-%12s:|\n" \
  "------------------------------" "------------" "---------" "------------" "---------" "------------"
if [ "$HAS_ZSTD" -eq 1 ]; then
  printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Rust v1.14.2 espectral-client" "$RUST_BYTES" "$(fmt_mib "$RUST_BYTES")" "$RUST_GZ" "$(fmt_mib "$RUST_GZ")" "$RUST_ZSTD"
  printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Blood espectral-blood (alone)" "$BLOOD_BYTES" "$(fmt_mib "$BLOOD_BYTES")" "$BLOOD_GZ" "$(fmt_mib "$BLOOD_GZ")" "$BLOOD_ZSTD"
  if [ "$WGPU_BYTES" -gt 0 ]; then
    printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "libwgpu_native.so" "$WGPU_BYTES" "$(fmt_mib "$WGPU_BYTES")" "$WGPU_GZ" "$(fmt_mib "$WGPU_GZ")" "$WGPU_ZSTD"
    printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Blood + libwgpu_native.so" "$COMBO_BYTES" "$(fmt_mib "$COMBO_BYTES")" "$COMBO_GZ" "$(fmt_mib "$COMBO_GZ")" "$COMBO_ZSTD"
  fi
else
  printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Rust v1.14.2 espectral-client" "$RUST_BYTES" "$(fmt_mib "$RUST_BYTES")" "$RUST_GZ" "$(fmt_mib "$RUST_GZ")" "$RUST_XZ"
  printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Blood espectral-blood (alone)" "$BLOOD_BYTES" "$(fmt_mib "$BLOOD_BYTES")" "$BLOOD_GZ" "$(fmt_mib "$BLOOD_GZ")" "$BLOOD_XZ"
  if [ "$WGPU_BYTES" -gt 0 ]; then
    printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "libwgpu_native.so" "$WGPU_BYTES" "$(fmt_mib "$WGPU_BYTES")" "$WGPU_GZ" "$(fmt_mib "$WGPU_GZ")" "$WGPU_XZ"
    printf "| %-30s | %12d | %9s | %12d | %9s | %12d |\n" "Blood + libwgpu_native.so" "$COMBO_BYTES" "$(fmt_mib "$COMBO_BYTES")" "$COMBO_GZ" "$(fmt_mib "$COMBO_GZ")" "$COMBO_XZ"
  fi
fi

echo
echo "Ratios (raw): standalone=$(python3 -c "print(f'{$RUST_BYTES/$BLOOD_BYTES:.2f}x')") smaller; combined (+libwgpu_native.so)=$(python3 -c "print(f'{$RUST_BYTES/$COMBO_BYTES:.2f}x')") smaller"
echo "Shared libs (ldd =>): Rust=$RUST_LDD_COUNT, Blood=$BLOOD_LDD_COUNT"
echo
echo "Section breakdown (\`size -A\`):"
sec_bytes() {
  size -A "$1" 2>/dev/null | awk -v s="$2" '$1 == s { print $2+0; found=1 } END { if (!found) print 0 }'
}
printf "| %-20s | %12s | %12s |\n" "Section" "Rust (bytes)" "Blood (bytes)"
printf "|-%-20s-|-%12s:|-%12s:|\n" "--------------------" "------------" "------------"
for sec in .text .rodata .eh_frame .gcc_except_table .rela.dyn .blood_blame .data.rel.ro .data .bss; do
  printf "| %-20s | %12d | %12d |\n" "$sec" "$(sec_bytes "$RUST_BIN" "$sec")" "$(sec_bytes "$BLOOD_BIN" "$sec")"
done
echo
echo "\`size\` Berkeley summary:"
size "$RUST_BIN" "$BLOOD_BIN"
echo

# ------------------------------------------------------------------------------
# 2. Memory (RAM — PSS / RSS) & Idle CPU
# ------------------------------------------------------------------------------
echo "## 2. Memory (PSS & RSS via /proc/<pid>/smaps_rollup) & Idle CPU (${IDLE_SECS}s settle + ${IDLE_SECS}s sample)"
echo
printf "| %-42s | %11s | %11s | %11s | %19s |\n" "Config (Backend / Display)" "PSS" "RSS" "Pss_Anon" "Idle CPU (${IDLE_SECS}s)"
printf "|-%-42s-|-%11s:|-%11s:|-%11s:|-%19s:|\n" "------------------------------------------" "-----------" "-----------" "-----------" "-------------------"

measure_live_mem "Rust v1.14.2 (winit-software, Xvfb)" "xvfb" \
  env SLINT_BACKEND=winit-software "$RUST_BIN"
measure_live_mem "Rust v1.14.2 (femtovg/llvmpipe, Xvfb)" "xvfb" \
  "$RUST_BIN"

BLOOD_MEM_DDIR_X="$(mktemp -d -p "$WORK_TMP" blood_mem_x.XXXXXX)"
measure_live_mem "Blood (wgpu/Lavapipe, Xvfb X11)" "xvfb" \
  "$BLOOD_BIN" --data-dir "$BLOOD_MEM_DDIR_X" --seed-demo --route home

if [ -n "${WAYLAND_DISPLAY:-}" ] && [ -S "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/$WAYLAND_DISPLAY" ]; then
  BLOOD_MEM_DDIR_W="$(mktemp -d -p "$WORK_TMP" blood_mem_w.XXXXXX)"
  measure_live_mem "Blood (wgpu/Lavapipe, Wayland/WSLg)" "wayland" \
    "$BLOOD_BIN" --data-dir "$BLOOD_MEM_DDIR_W" --seed-demo --route home
fi

echo
echo "Peak RSS during headless single-frame render (\`/usr/bin/time -v\`):"
RUST_SHOT_DIR="$(mktemp -d -p "$WORK_TMP" rshot.XXXXXX)"
/usr/bin/time -v env ESPECTRAL_DATA_DIR="$RUST_SHOT_DIR" "$RUST_BIN" --screenshot '#/' "$RUST_SHOT_DIR/home.png" --wait 0 >"$WORK_TMP/rshot.time" 2>&1 || true
read -r RSHOT_S RSHOT_RSS RSHOT_RC <<< "$(parse_time_v "$WORK_TMP/rshot.time")"
echo "  Rust --screenshot '#/' --wait 0:  elapsed=${RSHOT_S}s  peak_rss=${RSHOT_RSS} KiB ($(python3 -c "print(f'{$RSHOT_RSS/1024:.1f}')") MiB)  rc=$RSHOT_RC"

BLOOD_SHOT_DIR="$(mktemp -d -p "$WORK_TMP" bshot.XXXXXX)"
/usr/bin/time -v "$BLOOD_BIN" --data-dir "$BLOOD_SHOT_DIR" --seed-demo --route home --headless-render "$BLOOD_SHOT_DIR/home.png" --frames 1 >"$WORK_TMP/bshot1.time" 2>&1 || true
read -r BSHOT1_S BSHOT1_RSS BSHOT1_RC <<< "$(parse_time_v "$WORK_TMP/bshot1.time")"
echo "  Blood --headless-render --frames 1: elapsed=${BSHOT1_S}s  peak_rss=${BSHOT1_RSS} KiB ($(python3 -c "print(f'{$BSHOT1_RSS/1024:.1f}')") MiB)  rc=$BSHOT1_RC"

BLOOD_SHOT_DIR2="$(mktemp -d -p "$WORK_TMP" bshot2.XXXXXX)"
/usr/bin/time -v "$BLOOD_BIN" --data-dir "$BLOOD_SHOT_DIR2" --seed-demo --route home --headless-render "$BLOOD_SHOT_DIR2/home.png" --frames 2 >"$WORK_TMP/bshot2.time" 2>&1 || true
read -r BSHOT2_S BSHOT2_RSS BSHOT2_RC <<< "$(parse_time_v "$WORK_TMP/bshot2.time")"
echo "  Blood --headless-render --frames 2: elapsed=${BSHOT2_S}s  peak_rss=${BSHOT2_RSS} KiB ($(python3 -c "print(f'{$BSHOT2_RSS/1024:.1f}')") MiB)  rc=$BSHOT2_RC"
echo

# ------------------------------------------------------------------------------
# 3. Boot Speed (process launch -> first rendered frame)
# ------------------------------------------------------------------------------
echo "## 3. Boot Speed ($RUNS runs each — min / median / max in ms)"
echo

run_blood_boot() {
  local label="$1"
  local mode="$2"
  local icd="$3"
  local init_vals="" ff_vals="" tot_vals="" wall_vals=""
  for i in $(seq 1 "$RUNS"); do
    local ddir
    ddir="$(mktemp -d -p "$WORK_TMP" bboot.XXXXXX)"
    local t0 t1 out wall_ms
    t0="$(python3 -c 'import time; print(time.monotonic_ns())')"
    if [ "$mode" = "xvfb" ]; then
      if [ -n "$icd" ]; then
        out="$(env -u WAYLAND_DISPLAY VK_ICD_FILENAMES="$icd" xvfb-run -a -s "-screen 0 1280x800x24" \
          "$BLOOD_BIN" --data-dir "$ddir" --seed-demo --bench-boot 2>/dev/null)"
      else
        out="$(env -u WAYLAND_DISPLAY xvfb-run -a -s "-screen 0 1280x800x24" \
          "$BLOOD_BIN" --data-dir "$ddir" --seed-demo --bench-boot 2>/dev/null)"
      fi
    else
      if [ -n "$icd" ]; then
        out="$(VK_ICD_FILENAMES="$icd" "$BLOOD_BIN" --data-dir "$ddir" --seed-demo --bench-boot 2>/dev/null)"
      else
        out="$("$BLOOD_BIN" --data-dir "$ddir" --seed-demo --bench-boot 2>/dev/null)"
      fi
    fi
    t1="$(python3 -c 'import time; print(time.monotonic_ns())')"
    wall_ms="$(python3 -c "print(f'{($t1 - $t0)/1e6:.1f}')")"
    local im fm tm
    im="$(echo "$out" | sed -n 's/.*init_ms=\([0-9]*\).*/\1/p' | head -n1)"
    fm="$(echo "$out" | sed -n 's/.*first_frame_ms=\([0-9]*\).*/\1/p' | head -n1)"
    tm="$(echo "$out" | sed -n 's/.*total_ms=\([0-9]*\).*/\1/p' | head -n1)"
    init_vals+="${im}"$'\n'
    ff_vals+="${fm}"$'\n'
    tot_vals+="${tm}"$'\n'
    wall_vals+="${wall_ms}"$'\n'
    rm -rf "$ddir"
  done
  echo "$label:"
  echo "  init_ms:        $(printf '%s' "$init_vals" | stats_line)"
  echo "  first_frame_ms: $(printf '%s' "$ff_vals" | stats_line)"
  echo "  total_ms:       $(printf '%s' "$tot_vals" | stats_line)"
  echo "  wall_exit_ms:   $(printf '%s' "$wall_vals" | stats_line)"
  BOOT_RECORDS+=("{\"label\":\"$label\",\"init_ms\":[$(echo $init_vals | tr ' ' ',')],\"first_frame_ms\":[$(echo $ff_vals | tr ' ' ',')],\"total_ms\":[$(echo $tot_vals | tr ' ' ',')],\"wall_exit_ms\":[$(echo $wall_vals | tr ' ' ',')]}")
}

if [ -n "${WAYLAND_DISPLAY:-}" ] && [ -S "${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/$WAYLAND_DISPLAY" ]; then
  run_blood_boot "Blood --bench-boot (Wayland/WSLg, default ICD scan)" "wayland" ""
  if [ -f /usr/share/vulkan/icd.d/lvp_icd.json ]; then
    run_blood_boot "Blood --bench-boot (Wayland/WSLg, pinned lvp_icd.json)" "wayland" "/usr/share/vulkan/icd.d/lvp_icd.json"
  fi
fi
run_blood_boot "Blood --bench-boot (Xvfb X11, default ICD scan)" "xvfb" ""
if [ -f /usr/share/vulkan/icd.d/lvp_icd.json ]; then
  run_blood_boot "Blood --bench-boot (Xvfb X11, pinned lvp_icd.json)" "xvfb" "/usr/share/vulkan/icd.d/lvp_icd.json"
fi

# Rust v1.14.2 femtovg (Xvfb): measure log timestamp delta from "starting" -> "first OpenGL frame drawn"
RUST_GL_LOG_MS=""
RUST_GL_WALL_MS=""
for i in $(seq 1 "$RUNS"); do
  ddir="$(mktemp -d -p "$WORK_TMP" rbootgl.XXXXXX)"
  logf="$WORK_TMP/rbootgl_$i.log"
  env -u WAYLAND_DISPLAY xvfb-run -a -s "-screen 0 1280x800x24" \
    env ESPECTRAL_DATA_DIR="$ddir" python3 - "$RUST_BIN" "$logf" <<'PY' >"$WORK_TMP/rbootgl_$i.res"
import datetime, re, signal, subprocess, sys, time
bin_path, log_path = sys.argv[1], sys.argv[2]
t0 = time.monotonic_ns()
proc = subprocess.Popen([bin_path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
start_ts = None
first_ts = None
wall_ms = None
lines = []
try:
    deadline = time.monotonic() + 20.0
    for line in proc.stdout:
        lines.append(line)
        clean = re.sub(r"\x1b\[[0-9;]*m", "", line)
        m = re.match(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d+Z)\s+(.*)", clean)
        if m:
            ts = datetime.datetime.fromisoformat(m.group(1).replace("Z", "+00:00"))
            msg = m.group(2)
            if "starting (pid" in msg and start_ts is None:
                start_ts = ts
            if "first OpenGL frame drawn" in msg:
                first_ts = ts
                wall_ms = (time.monotonic_ns() - t0) / 1e6
                break
        if time.monotonic() > deadline:
            break
finally:
    proc.terminate()
    try:
        proc.wait(timeout=3)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait(timeout=3)
open(log_path, "w").writelines(lines)
if start_ts and first_ts:
    log_ms = (first_ts - start_ts).total_seconds() * 1000.0
    print(f"{log_ms:.1f} {wall_ms:.1f}")
else:
    print("FAIL FAIL")
PY
  read -r lms wms < "$WORK_TMP/rbootgl_$i.res"
  if [ "$lms" != "FAIL" ]; then
    RUST_GL_LOG_MS+="${lms}"$'\n'
    RUST_GL_WALL_MS+="${wms}"$'\n'
  fi
  rm -rf "$ddir"
done
echo "Rust v1.14.2 (femtovg/llvmpipe, Xvfb — starting -> first OpenGL frame drawn):"
echo "  log_delta_ms:   $(printf '%s' "$RUST_GL_LOG_MS" | stats_line)"
echo "  wall_spawn_ms:  $(printf '%s' "$RUST_GL_WALL_MS" | stats_line)"
BOOT_RECORDS+=("{\"label\":\"Rust v1.14.2 femtovg/llvmpipe Xvfb\",\"log_delta_ms\":[$(echo $RUST_GL_LOG_MS | tr ' ' ',')],\"wall_spawn_ms\":[$(echo $RUST_GL_WALL_MS | tr ' ' ',')]}")

# Rust v1.14.2 software headless --screenshot '#/' --wait 0 (process start -> PNG written)
RUST_SW_WALL_MS=""
for i in $(seq 1 "$RUNS"); do
  ddir="$(mktemp -d -p "$WORK_TMP" rbootsw.XXXXXX)"
  t0="$(python3 -c 'import time; print(time.monotonic_ns())')"
  env ESPECTRAL_DATA_DIR="$ddir" "$RUST_BIN" --screenshot '#/' "$ddir/home.png" --wait 0 >/dev/null 2>&1
  t1="$(python3 -c 'import time; print(time.monotonic_ns())')"
  wall_ms="$(python3 -c "print(f'{($t1 - $t0)/1e6:.1f}')")"
  RUST_SW_WALL_MS+="${wall_ms}"$'\n'
  rm -rf "$ddir"
done
echo "Rust v1.14.2 (--screenshot '#/' --wait 0, software headless — start -> PNG exit):"
echo "  wall_exit_ms:   $(printf '%s' "$RUST_SW_WALL_MS" | stats_line)"
BOOT_RECORDS+=("{\"label\":\"Rust v1.14.2 software --screenshot --wait 0\",\"wall_exit_ms\":[$(echo $RUST_SW_WALL_MS | tr ' ' ',')]}")
echo

# ------------------------------------------------------------------------------
# 4. Iteration Speed (1-line edit -> check, test, dev build, release build)
# ------------------------------------------------------------------------------
echo "## 4. Iteration Speed (Blood 1-line edit in pages_home.blood vs Rust documented)"
echo
if [ "$SKIP_ITERATION" -eq 0 ]; then
  # Warm cache first if needed
  if [ ! -d "$BLOOD_DIR/.blood" ]; then
    echo "  (Note: warming Blood cache via initial check before 1-line edit timing...)"
    run_blood check >/dev/null 2>&1 || true
  fi

  PAGES_HOME_BACKUP="$WORK_TMP/pages_home.blood.orig"
  cp -p "$PAGES_HOME" "$PAGES_HOME_BACKUP"

  apply_1line_edit() {
    local tag="$1"
    cp -p "$PAGES_HOME_BACKUP" "$PAGES_HOME"
    printf '\n// bench iteration probe %s\n' "$tag" >> "$PAGES_HOME"
  }

  run_iter_step() {
    local label="$1"
    local tag="$2"
    shift 2
    apply_1line_edit "$tag"
    local tf="$WORK_TMP/iter_${tag}.time"
    /usr/bin/time -v "$@" >"$tf" 2>&1 || true
    read -r el rss rc <<< "$(parse_time_v "$tf")"
    local rss_mb
    rss_mb="$(python3 -c "print(f'{$rss / 1024.0:.1f}')")"
    printf "| %-44s | %9s s | %9s MiB | rc=%d |\n" "$label" "$el" "$rss_mb" "$rc"
    ITER_RECORDS+=("{\"label\":\"$label\",\"elapsed_s\":$el,\"peak_rss_kb\":$rss,\"rc\":$rc}")
  }

  printf "| %-44s | %11s | %13s | %4s |\n" "Blood Step (warm cache, 1-line edit)" "Wall Time" "Peak RSS" "RC"
  printf "|-%-44s-|-%11s:|-%13s:|-%4s-|\n" "--------------------------------------------" "-----------" "-------------" "----"

  # Ensure baseline dev & release exist before timing 1-line incremental edits
  run_blood build espectral.app.main --dev -o dist/espectral-blood-dev >/dev/null 2>&1 || true
  run_blood build espectral.app.main --release -o dist/espectral-blood >/dev/null 2>&1 || true

  run_iter_step "blood check (1-line UI edit)" "check" "$SCRIPT_DIR/blood-run.sh" check
  run_iter_step "blood test --release (all tests)" "testrel" "$SCRIPT_DIR/blood-run.sh" test --release
  run_iter_step "blood build --dev (1-line UI edit)" "builddev" "$SCRIPT_DIR/blood-run.sh" build espectral.app.main --dev -o dist/espectral-blood-dev
  run_iter_step "blood build --release (1-line UI edit)" "buildrel" "$SCRIPT_DIR/blood-run.sh" build espectral.app.main --release -o dist/espectral-blood

  # Capture test count from testrel output
  TEST_SUMMARY="$(grep -E '^ok ' "$WORK_TMP/iter_testrel.time" | tail -n1 || true)"

  # Restore original file immediately and verify byte-exactness
  cp -p "$PAGES_HOME_BACKUP" "$PAGES_HOME"
  cmp -s "$PAGES_HOME_BACKUP" "$PAGES_HOME"
  PAGES_HOME_BACKUP=""

  if [ "$WITH_COLD" -eq 1 ]; then
    COLD_WS="$(mktemp -d -p "$WORK_TMP" blood_cold.XXXXXX)"
    mkdir -p "$COLD_WS/blood"
    for item in workspace.blood package.lock .gitignore core skin3d resolve launch app scripts; do
      [ -e "$BLOOD_DIR/$item" ] && cp -r "$BLOOD_DIR/$item" "$COLD_WS/blood/"
    done
    chmod +x "$COLD_WS/blood/scripts/"*.sh 2>/dev/null || true
    /usr/bin/time -v "$COLD_WS/blood/scripts/build.sh" >"$WORK_TMP/iter_cold.time" 2>&1 || true
    read -r el rss rc <<< "$(parse_time_v "$WORK_TMP/iter_cold.time")"
    rss_mb="$(python3 -c "print(f'{$rss / 1024.0:.1f}')")"
    printf "| %-44s | %9s s | %9s MiB | rc=%d |\n" "blood build --release (COLD workspace)" "$el" "$rss_mb" "$rc"
    ITER_RECORDS+=("{\"label\":\"blood build --release (COLD workspace)\",\"elapsed_s\":$el,\"peak_rss_kb\":$rss,\"rc\":$rc}")
  fi

  [ -n "${TEST_SUMMARY:-}" ] && echo "  Test summary: $TEST_SUMMARY"
  echo
  echo "  Documented Rust + Slint v1.14.2 reference (native/app/UI-PORTING.md §11-12):"
  echo "    - Full release build (-j 2): ~14m52s, peak ~12.9 GB system-wide (11.5-13.9 GB per rustc)"
  echo "    - App-only release edit (Rust file, UI crate cached): ~10s, ~1.8 GB (pre-split: ~5 min, ~12 GB)"
  echo "    - .slint live preview (SLINT_LIVE_PREVIEW=1, dev): ~10s cargo + ~6s shot, ~3 GB first build"
  echo "    - cargo check/clippy on UI crate: ~7.7 GB peak RAM"
else
  echo "  (skipped via --skip-iteration)"
fi
echo

# ------------------------------------------------------------------------------
# 5. 3D Skin Renderer Microbenchmark (300x400, 400 rotating idle frames)
# ------------------------------------------------------------------------------
echo "## 5. 3D Skin Renderer Microbenchmark (300x400, 400 frames, Classic Steve, single core)"
echo
if [ "$SKIP_SKIN3D" -eq 0 ]; then
  # Blood espectral_skin3d standalone release driver in temp workspace
  SKIN_WS="$(mktemp -d -p "$WORK_TMP" bskin.XXXXXX)"
  mkdir -p "$SKIN_WS/skin3d" "$SKIN_WS/driver"
  cp "$BLOOD_DIR"/skin3d/*.blood "$SKIN_WS/skin3d/"
  cat > "$SKIN_WS/workspace.blood" <<'EOF'
Workspace {
    members: ["skin3d", "driver"]
}
EOF
  cat > "$SKIN_WS/driver/package.blood" <<'EOF'
Package {
    name: "skin3d_bench"
    version: "0.1.0"
    entry: "skin3d.bench.main"
    caps: [.Clock, .Stdio]
    deps: [
        Dep { name: "espectral_skin3d" }
    ]
}
EOF
  cat > "$SKIN_WS/driver/main.blood" <<'EOF'
namespace skin3d.bench

priv fn out_line(s: str) needs { std.sys.Stdio } {
    let bytes = std.bytes.of_str("${s}\n")
    let _ = try { std.sys.Stdio.write_out(bytes.view_of())?; true } catch { std.sys.IoError { .. } => false }
}

pub fn main() -> u8 needs { std.sys.Clock, std.sys.Stdio } {
    let steve = espectral.skin3d.steve_skin()
    let buf = std.Vec.zeroed_u8(300u64 * 400u64 * 4u64)
    let r = espectral.skin3d.Rasterizer.new()
    let iters: u64 = 400u64
    let wp = espectral.skin3d.Pose.idle(0.0, 8.0, 0.0)
    r.render_into(steve, espectral.skin3d.Scene.new(300u32, 400u32, .Classic, wp), mut buf)

    let t0 = std.time.Timer.start()
    for i in 0..iters {
        let fi = i.to_f32()
        let pose = espectral.skin3d.Pose.idle(fi * 3.0, 8.0, fi / 30.0)
        r.render_into(steve, espectral.skin3d.Scene.new(300u32, 400u32, .Classic, pose), mut buf)
    }
    let us_std = t0.elapsed_ns() / (iters * 1000u64)

    let t1 = std.time.Timer.start()
    for i in 0..iters {
        let fi = i.to_f32()
        let pose = espectral.skin3d.Pose.idle(fi * 3.0, 8.0, fi / 30.0)
        let sc = espectral.skin3d.Scene {
            width: 300u32,
            height: 400u32,
            zoom: 1.0,
            supersample: true,
            show_overlay: true,
            arm_model: .Classic,
            pose: pose,
            shading: true,
        }
        r.render_into(steve, sc, mut buf)
    }
    let us_ssaa = t1.elapsed_ns() / (iters * 1000u64)
    out_line("std_us=${us_std} ssaa_us=${us_ssaa}")
    0u8
}
EOF
  BSKIN_OUT="$(cd "$SKIN_WS" && BLOOD_CC="$SCRIPT_DIR/blood-cc.sh" blood build skin3d.bench.main --release -o skin3d-bench >/dev/null 2>&1 && ./skin3d-bench)"
  B_STD_US="$(echo "$BSKIN_OUT" | sed -n 's/.*std_us=\([0-9]*\).*/\1/p')"
  B_SSAA_US="$(echo "$BSKIN_OUT" | sed -n 's/.*ssaa_us=\([0-9]*\).*/\1/p')"
  B_STD_MS="$(python3 -c "print(f'{$B_STD_US/1000.0:.3f}')")"
  B_SSAA_MS="$(python3 -c "print(f'{$B_SSAA_US/1000.0:.3f}')")"
  echo "  Blood espectral_skin3d (release):  std=${B_STD_MS} ms/frame   2x2_ssaa=${B_SSAA_MS} ms/frame"
  SKIN_RECORDS+=("{\"impl\":\"blood\",\"std_ms\":$B_STD_MS,\"ssaa_ms\":$B_SSAA_MS}")

  if [ -f "$REPO_ROOT/native/Cargo.toml" ] && command -v cargo >/dev/null 2>&1; then
    RSKIN_TARGET="$(mktemp -d -p "$WORK_TMP" rskin_target.XXXXXX)"
    RSKIN_OUT="$(mktemp -d -p "$WORK_TMP" rskin_out.XXXXXX)"
    RSKIN_TXT="$(CARGO_TARGET_DIR="$RSKIN_TARGET" cargo run --offline --release \
      --manifest-path "$REPO_ROOT/native/Cargo.toml" -p espectral-skin3d --example render_skins \
      -- "$RSKIN_OUT" 2>/dev/null || true)"
    R_STD_MS="$(echo "$RSKIN_TXT" | sed -n 's/^300x400 frame: \([0-9.]*\) ms.*/\1/p' | head -n1)"
    R_SSAA_MS="$(echo "$RSKIN_TXT" | sed -n 's/^300x400 frame (2x2 antialias): \([0-9.]*\) ms.*/\1/p' | head -n1)"
    if [ -n "$R_STD_MS" ]; then
      echo "  Rust  espectral-skin3d (release):  std=${R_STD_MS} ms/frame   2x2_ssaa=${R_SSAA_MS} ms/frame"
      SKIN_RECORDS+=("{\"impl\":\"rust\",\"std_ms\":$R_STD_MS,\"ssaa_ms\":$R_SSAA_MS}")
    else
      echo "  Rust  espectral-skin3d (release):  skipped/failed (offline crates missing?)"
    fi
  fi
else
  echo "  (skipped via --skip-skin3d)"
fi
echo

if [ -n "$JSON_OUT" ]; then
  python3 - "$JSON_OUT" <<PY
import json, sys
data = {
    "size": {
        "rust_bytes": $RUST_BYTES,
        "blood_bytes": $BLOOD_BYTES,
        "wgpu_so_bytes": $WGPU_BYTES,
        "combo_bytes": $COMBO_BYTES,
        "rust_gzip9_bytes": $RUST_GZ,
        "blood_gzip9_bytes": $BLOOD_GZ,
        "wgpu_so_gzip9_bytes": $WGPU_GZ,
        "combo_gzip9_bytes": $COMBO_GZ,
        "rust_ldd_libs": $RUST_LDD_COUNT,
        "blood_ldd_libs": $BLOOD_LDD_COUNT,
    },
    "headless_peak_rss": {
        "rust_screenshot_wait0": {"elapsed_s": $RSHOT_S, "peak_rss_kb": $RSHOT_RSS, "rc": $RSHOT_RC},
        "blood_headless_f1": {"elapsed_s": $BSHOT1_S, "peak_rss_kb": $BSHOT1_RSS, "rc": $BSHOT1_RC},
        "blood_headless_f2": {"elapsed_s": $BSHOT2_S, "peak_rss_kb": $BSHOT2_RSS, "rc": $BSHOT2_RC},
    },
    "memory": [$(IFS=,; echo "${MEM_RECORDS[*]:-}")],
    "boot": [$(IFS=,; echo "${BOOT_RECORDS[*]:-}")],
    "iteration": [$(IFS=,; echo "${ITER_RECORDS[*]:-}")],
    "skin3d": [$(IFS=,; echo "${SKIN_RECORDS[*]:-}")],
}
with open(sys.argv[1], "w") as f:
    json.dump(data, f, indent=2)
print(f"Wrote JSON metrics to {sys.argv[1]}")
PY
fi

echo "Done (zero temp dirs or orphan GUI processes left behind)."
