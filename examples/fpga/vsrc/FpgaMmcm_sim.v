// fake mmcm for sim. divides clock by 2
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
