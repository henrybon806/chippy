#!/bin/bash
# builds the two chip programs (pingpong and stream)
# run software/benchmarks.sh first
# usage: software/multichip/build.sh [out_dir]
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
for w in pingpong stream; do
  mkdir -p "$OUT/multichip/$w"
  for c in chip0 chip1; do
    $GCC -I"$RT/env" -I"$B/common" $OPTS -o "$OUT/multichip/$w/$c.riscv" \
      "$HERE/$w/$c.c" "$B/common"/*.c "$B/common"/*.S $LINK
  done
  echo "built $OUT/multichip/$w/{chip0,chip1}.riscv"
done
