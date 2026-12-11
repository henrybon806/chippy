#!/bin/bash
# builds the part 2 benchmarks (riscv-tests and embench)
# usage: software/benchmarks.sh [out_dir]
set -euo pipefail

RISCV_TESTS_URL=https://github.com/riscv-software-src/riscv-tests.git
RISCV_TESTS_REV=9117a35
EMBENCH_URL=https://github.com/embench/embench-iot.git
EMBENCH_REV=embench-1.0

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT="${1:-$HOME/.cache/chippy-parallel-sim/bench}"
case "$OUT" in *" "*) echo "OUT_DIR must not contain spaces: $OUT" >&2; exit 1 ;; esac
SRC="$OUT/src"
PREFIX=riscv64-unknown-elf-
GCC=${PREFIX}gcc
JOBS=${JOBS:-8}

mkdir -p "$SRC" "$OUT/isa" "$OUT/riscv-tests" "$OUT/embench"

fetch() {
  if [ ! -d "$3/.git" ]; then git clone -q "$1" "$3"; fi
  git -C "$3" fetch -q --tags origin
  git -C "$3" checkout -q "$2"
}
fetch "$RISCV_TESTS_URL" "$RISCV_TESTS_REV" "$SRC/riscv-tests"
git -C "$SRC/riscv-tests" submodule update -q --init --depth 1 env
fetch "$EMBENCH_URL" "$EMBENCH_REV" "$SRC/embench-iot"

RT="$SRC/riscv-tests"

# riscv-tests isa tests
ISA_GROUPS="rv64ui rv64um rv64ua rv64uf rv64ud rv64uc rv64si rv64mi"
targets=""
for g in $ISA_GROUPS; do
  # get test names from the makefrag
  names=$(awk -v var="${g}_sc_tests" '
    $1 == var && $2 == "=" { on = 1; $1 = ""; $2 = "" }
    on { line = $0; cont = sub(/\\[[:space:]]*$/, "", line); printf "%s ", line; if (!cont) on = 0 }
  ' "$RT/isa/$g/Makefrag")
  for n in $names; do targets="$targets $g-p-$n"; done
done
echo "building $(echo $targets | wc -w | tr -d ' ') ISA tests"
make -s -C "$RT/isa" XLEN=64 RISCV_PREFIX=$PREFIX -j"$JOBS" $targets
for t in $targets; do cp "$RT/isa/$t" "$OUT/isa/$t.riscv"; done

# riscv-tests benchmarks
B="$RT/benchmarks"
RT_OPTS="-U_FORTIFY_SOURCE -DPREALLOCATE=1 -mcmodel=medany -static -std=gnu99 -O2 \
  -ffast-math -fno-common -fno-builtin-printf -fno-tree-loop-distribute-patterns \
  -Wno-implicit-int -Wno-implicit-function-declaration -march=rv64gc -mabi=lp64d"
RT_LINK="-static -nostdlib -nostartfiles -lm -lgcc -T $B/common/test.ld"
for b in median qsort rsort towers vvadd memcpy multiply mm dhrystone spmv; do
  echo "building riscv-tests/$b"
  $GCC -I"$RT/env" -I"$B/common" -I"$B/$b" $RT_OPTS -o "$OUT/riscv-tests/$b.riscv" \
    "$B/$b"/*.c $(ls "$B/$b"/*.S 2>/dev/null || true) "$B/common"/*.c "$B/common"/*.S $RT_LINK
done

# embench
# -std=gnu99 because wikisort uses bool
# -fno-tree-loop-distribute-patterns or memset/memcpy call themselves forever
E="$SRC/embench-iot"
OBJ="$OUT/embench-obj"
mkdir -p "$OBJ"
$GCC -I"$RT/env" -I"$B/common" -mcmodel=medany -march=rv64gc -mabi=lp64d \
  -c "$B/common/crt.S" -o "$OBJ/crt.o"
for d in "$E"/src/*/; do
  b=$(basename "$d")
  echo "building embench/$b"
  $GCC -I"$E/support" -I"$RT/env" -I"$B/common" -I"$HERE/embench" \
    -DCPU_MHZ=1 -DWARMUP_HEAT=1 -DHAVE_BOARDSUPPORT_H \
    -std=gnu99 -fno-tree-loop-distribute-patterns -mcmodel=medany -static -O2 \
    -ffunction-sections -fdata-sections \
    -fno-common -fno-builtin-printf -march=rv64gc -mabi=lp64d \
    -Wno-implicit-int -Wno-implicit-function-declaration \
    -o "$OUT/embench/$b.riscv" \
    "$d"*.c "$E/support/main.c" "$E/support/beebsc.c" "$HERE/embench/boardsupport.c" \
    "$B/common/syscalls.c" "$OBJ/crt.o" \
    -nostdlib -nostartfiles -Wl,--gc-sections -T "$HERE/embench/link.ld" -lm -lc -lgcc
  entry=$(riscv64-unknown-elf-nm "$OUT/embench/$b.riscv" | awk '$3 == "_start" {print $1}')
  [ "$entry" = "0000000080000000" ] || { echo "embench/$b: _start is at $entry, not 0x80000000" >&2; exit 1; }
done

echo "done: $(ls "$OUT"/isa | wc -l | tr -d ' ') ISA tests, $(ls "$OUT"/riscv-tests | wc -l | tr -d ' ') riscv-tests benchmarks, $(ls "$OUT"/embench | wc -l | tr -d ' ') Embench benchmarks in $OUT"