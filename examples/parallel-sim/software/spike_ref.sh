#!/bin/bash
# Run every Part 2 benchmark on spike (the RISC-V ISA reference simulator) and
# write suite,binary,exit,mcycle,minstret to a CSV. Instruction counts
# (minstret) depend only on the program, so the RTL must match them exactly;
# cycle counts differ because spike does not model the pipeline or caches.
#
# Usage: software/spike_ref.sh [BENCH_DIR] > spike_ref.csv
set -uo pipefail
BENCH="${1:-$HOME/.cache/chippy-parallel-sim/bench}"
SPIKE="${SPIKE:-$RISCV/bin/spike}"
echo "suite,binary,exit,mcycle,minstret"
for suite in riscv-tests embench; do
  for f in "$BENCH/$suite"/*.riscv; do
    out=$(perl -e 'alarm 120; exec @ARGV' "$SPIKE" --isa=rv64gc "$f" 2>&1)
    rc=$?
    mc=$(echo "$out" | awk '$1 == "mcycle" && $2 == "=" {print $3; exit}')
    mi=$(echo "$out" | awk '$1 == "minstret" && $2 == "=" {print $3; exit}')
    echo "$suite,$(basename "$f" .riscv),$rc,$mc,$mi"
  done
done
