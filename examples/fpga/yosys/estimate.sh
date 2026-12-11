#!/usr/bin/env bash
# rough resource estimate with yosys (not as accurate as vivado)
# usage: examples/fpga/yosys/estimate.sh [bundle_dir]
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
bundle="${1:-$here/../build/vivado}"
bundle="$(cd "$bundle" && pwd)"
out="$bundle/yosys"
mkdir -p "$out"

# same sources as build.tcl
srcs=()
while IFS= read -r f; do
  f="${f#./}"
  [[ -z "$f" || "$(basename "$f")" == "EICG_wrapper.v" ]] && continue
  [[ "$f" == verification/* ]] && continue
  srcs+=("$bundle/rtl/$f")
done < "$bundle/rtl/filelist.f"
srcs+=("$bundle/FpgaMmcm.v" "$bundle/EICG_wrapper_fpga.v")

# bram.hex is loaded from here
cd "$bundle"
yosys -q -l "$out/synth.log" -p "
  read_verilog -sv -DSYNTHESIS -DENABLE_INITIAL_MEM_ ${srcs[*]}
  synth_xilinx -family xc7 -top FpgaTop -flatten
  tee -o $out/utilization.txt stat
"
echo "Estimate written to $out/utilization.txt"
