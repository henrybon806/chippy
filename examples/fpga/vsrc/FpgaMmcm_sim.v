// Behavioral stand-in for FpgaMmcm.v, for RTL simulation only.
// Divides the input clock by two (100 MHz -> 50 MHz) and asserts `locked`
// 16 output cycles after reset is released, like a real MMCM locking.
module FpgaMmcm (
  input      clk_in,
  input      reset,
  output reg clk_out,
  output     locked
);
  reg [4:0] lock_count;

  initial begin
    clk_out    = 1'b0;
    lock_count = 5'd0;
  end

  always @(posedge clk_in) clk_out <= ~clk_out;

  always @(posedge clk_out or posedge reset) begin
    if (reset)
      lock_count <= 5'd0;
    else if (!lock_count[4])
      lock_count <= lock_count + 5'd1;
  end

  assign locked = lock_count[4];
endmodule
