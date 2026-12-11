// clock gate replacement for the fpga, just leaves the clock on
module EICG_wrapper(
  output out,
  input  en,
  input  test_en,
  input  in
);
  assign out = in;
endmodule
