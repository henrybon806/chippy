#!/bin/bash
# runs every benchmark on spike to get the expected instruction counts
# usage: software/spike_ref.sh [bench_dir] > spike_ref.csv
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
