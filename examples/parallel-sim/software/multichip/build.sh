#!/bin/bash
# Build the two-chip ping-pong workload: OUT_DIR/multichip/pingpong/chip0.riscv
# and chip1.riscv. A multi-chip sweep runs a workload directory: chip i runs
# its chip<i>.riscv. Uses riscv-tests' crt.S/syscalls.c (printf and exit over
# HTIF), from the checkout software/benchmarks.sh makes.
#
# Usage: software/multichip/build.sh [OUT_DIR]   (default ~/.cache/chippy-parallel-sim/bench)
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="${1:-$HOME/.cache/chippy-parallel-sim/bench}"
RT="$OUT/src/riscv-tests"
[ -d "$RT/benchmarks/common" ] || { echo "$RT is missing: run software/benchmarks.sh first" >&2; exit 1; }
B="$RT/benchmarks"
GCC=riscv64-unknown-elf-gcc
OPTS="-DPREALLOCATE=1 -mcmodel=medany -static -std=gnu99 -O2 -fno-common -fno-builtin-printf \
  -fno-tree-loop-distribute-patterns -march=rv64gc -mabi=lp64d"
LINK="-static -nostdlib -nostartfiles -lgcc -T $B/common/test.ld"
mkdir -p "$OUT/multichip/pingpong"
for c in chip0 chip1; do
  $GCC -I"$RT/env" -I"$B/common" -I"$HERE" $OPTS -o "$OUT/multichip/pingpong/$c.riscv" \
    "$HERE/$c.c" "$B/common"/*.c "$B/common"/*.S $LINK
done
echo "built $OUT/multichip/pingpong/{chip0,chip1}.riscv"
