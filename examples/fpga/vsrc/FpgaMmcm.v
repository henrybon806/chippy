// Xilinx 7-series MMCM: 100 MHz board clock -> 50 MHz core clock.
// VCO = 100 MHz * 10 = 1000 MHz (valid range for -1 speed grade: 600-1200 MHz).
// Used only in the Vivado build; Verilator uses FpgaMmcm_sim.v instead.
module FpgaMmcm (
  input  clk_in,
  input  reset,
  output clk_out,
  output locked
);
  wire clkfb, clkfb_buf;
  wire clk_out_unbuf;

  MMCME2_BASE #(
    .BANDWIDTH        ("OPTIMIZED"),
    .CLKIN1_PERIOD    (10.0),
    .DIVCLK_DIVIDE    (1),
    .CLKFBOUT_MULT_F  (10.0),
    .CLKOUT0_DIVIDE_F (20.0),
    .CLKOUT0_DUTY_CYCLE(0.5),
    .CLKOUT0_PHASE    (0.0)
  ) mmcm (
    .CLKIN1   (clk_in),  // Vivado inserts the input IBUF itself
    .CLKFBIN  (clkfb_buf),
    .CLKFBOUT (clkfb),
    .CLKOUT0  (clk_out_unbuf),
    .LOCKED   (locked),
    .RST      (reset),
    .PWRDWN   (1'b0),
    .CLKFBOUTB(), .CLKOUT0B(),
    .CLKOUT1(), .CLKOUT1B(), .CLKOUT2(), .CLKOUT2B(),
    .CLKOUT3(), .CLKOUT3B(), .CLKOUT4(), .CLKOUT5(), .CLKOUT6()
  );

  BUFG bufg_fb  (.I(clkfb),         .O(clkfb_buf));
  BUFG bufg_out (.I(clk_out_unbuf), .O(clk_out));
endmodule
