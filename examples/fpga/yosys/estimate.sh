#!/usr/bin/env bash
# Open-source resource ESTIMATE for FpgaTop on Xilinx 7-series, using Yosys.
#
# This is not Vivado: LUT/FF/BRAM/DSP counts are typically within a few tens
# of percent of Vivado's, and there is no place-and-route or timing. Use it to
# check that the design plausibly fits before a Vivado run is available.
#
# Usage (after `examples.fpga.PrepareVivado` has made build/vivado):
#   examples/fpga/yosys/estimate.sh [bundle_dir]
# Writes <bundle_dir>/yosys/{synth.log,utilization.txt}.
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
bundle="${1:-$here/../build/vivado}"
bundle="$(cd "$bundle" && pwd)"
out="$bundle/yosys"
mkdir -p "$out"

# Same source list as vivado/build.tcl: filelist.f minus the latch clock gate,
# plus the FPGA-only Verilog.
srcs=()
while IFS= read -r f; do
  f="${f#./}"
  [[ -z "$f" || "$(basename "$f")" == "EICG_wrapper.v" ]] && continue
  [[ "$f" == verification/* ]] && continue   # simulation-only checkers
  srcs+=("$bundle/rtl/$f")
done < "$bundle/rtl/filelist.f"
srcs+=("$bundle/FpgaMmcm.v" "$bundle/EICG_wrapper_fpga.v")

# $readmemh("bram.hex") resolves against the working directory.
cd "$bundle"
yosys -q -l "$out/synth.log" -p "
  read_verilog -sv -DSYNTHESIS -DENABLE_INITIAL_MEM_ ${srcs[*]}
  synth_xilinx -family xc7 -top FpgaTop -flatten
  tee -o $out/utilization.txt stat
"
echo "Estimate written to $out/utilization.txt"
