// FPGA replacement for rocket-chip's EICG_wrapper (latch-based clock gate).
//
// Latch-gated clocks are unsafe on FPGAs. The only gate left in FpgaTop is on
// the debug module's clock, and JTAG is tied off, so the clock is simply left
// running. vivado/build.tcl and the Verilator simulation use this file instead
// of rtl/EICG_wrapper.v.
module EICG_wrapper(
  output out,
  input  en,
  input  test_en,
  input  in
);
  assign out = in;
endmodule
