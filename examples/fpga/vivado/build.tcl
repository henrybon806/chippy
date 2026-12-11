# Batch (non-project) Vivado build for FpgaTop: synth -> place -> route -> bitstream.
#
# Run it inside a bundle made by `examples.fpga.PrepareVivado` (see README):
#
#   cd examples/fpga/build/vivado
#   vivado -mode batch -source build.tcl
#
# Optional environment variables:
#   FPGA_PART  target part        (default xc7a100tcsg324-1, Arty A7-100T)
#   JOBS       parallel threads   (default 8)
#
# Bundle layout expected next to this script:
#   rtl/filelist.f, rtl/*.sv, rtl/*.v   design from EmitFpgaTop
#   bram.hex                           BRAM image (the program)
#   FpgaMmcm.v, EICG_wrapper_fpga.v    FPGA-only Verilog
#   *.xdc                              board constraints
#
# Outputs go to out/: FpgaTop.bit, checkpoints, and reports.

set bundle [file dirname [file normalize [info script]]]
cd $bundle

set part [expr {[info exists ::env(FPGA_PART)] ? $::env(FPGA_PART) : "xc7a100tcsg324-1"}]
set jobs [expr {[info exists ::env(JOBS)] ? $::env(JOBS) : 8}]
set_param general.maxThreads $jobs

file mkdir out
set rpt out/reports
file mkdir $rpt

if {![file exists bram.hex]} {
  error "bram.hex is missing: build the bundle with examples.fpga.PrepareVivado"
}

# ---- Sources ----
set fl [open rtl/filelist.f r]
foreach line [split [read $fl] "\n"] {
  set f [string trim $line]
  if {$f eq ""} continue
  # A <name>_fpga.v next to this script replaces rtl/<name>.v or .sv for the
  # FPGA: the latch-based clock gate (EICG_wrapper_fpga.v) and memories
  # Vivado cannot map to block RAM as generated.
  if {[file exists "[file rootname [file tail $f]]_fpga.v"]} continue
  # Simulation-only assertion checkers: they reference signals by hierarchical
  # name and only make sense when bound in by the simulator.
  if {[string match "verification/*" [string trimleft $f "./"]]} continue
  set path [file join rtl $f]
  if {[file extension $path] eq ".sv"} {
    read_verilog -sv $path
  } else {
    read_verilog $path
  }
}
close $fl
read_verilog FpgaMmcm.v
foreach v [glob *_fpga.v] { read_verilog $v }
foreach xdc [glob *.xdc] { read_xdc $xdc }

# ---- Synthesis ----
# ENABLE_INITIAL_MEM_ turns on the BRAM's $readmemh("bram.hex"), which Vivado
# resolves relative to this directory and bakes into the bitstream.
synth_design -top FpgaTop -part $part \
  -verilog_define ENABLE_INITIAL_MEM_ \
  -flatten_hierarchy rebuilt
write_checkpoint -force out/post_synth.dcp
report_utilization -file $rpt/post_synth_utilization.rpt
report_timing_summary -file $rpt/post_synth_timing.rpt

# ---- Implementation ----
opt_design
place_design
phys_opt_design
route_design
write_checkpoint -force out/post_route.dcp

report_utilization                 -file $rpt/utilization.rpt
report_utilization -hierarchical   -file $rpt/utilization_hier.rpt
report_timing_summary -max_paths 20 -file $rpt/timing_summary.rpt
report_clock_utilization           -file $rpt/clock_utilization.rpt
report_drc                         -file $rpt/drc.rpt
report_power                       -file $rpt/power.rpt

# ---- Timing check ----
set wns [get_property SLACK [get_timing_paths -max_paths 1 -nworst 1 -setup]]
puts "INFO: worst setup slack (WNS) = $wns ns"
if {$wns < 0} {
  puts "WARNING: timing not met. Lower the core clock (MMCM CLKOUT0_DIVIDE_F and"
  puts "         FpgaRocketConfig coreFreqMHz together) and rebuild."
}

# ---- Bitstream ----
write_bitstream -force out/FpgaTop.bit
puts "INFO: wrote [file normalize out/FpgaTop.bit]"
