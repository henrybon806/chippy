// FPGA replacement for the D-cache data array (512 entries x 512 bits, one
// write-mask bit per byte).
//
// firtool emits this memory as one 512-bit-wide array with 64 byte enables.
// Vivado cannot map that onto block RAM, so it builds it from ~262k flip-flops
// and ~107k LUTs, which alone overflows an Artix-7 100T. This version splits it
// into eight 512 x 64-bit lanes with 8 byte enables each: Xilinx's byte-write
// RAM template, one RAMB36 per lane.
//
// Behavior matches the generated module wherever that one is defined: reads
// return the data at the address registered on the previous enabled read
// cycle. The generated module returns X after a write or a disabled cycle;
// this one returns the old contents (read-first) or holds its output.
//
// vivado/build.tcl and the Verilator simulation use this file instead of
// rtl/rockettile_dcache_data_arrays_0_512x512.sv.
module rockettile_dcache_data_arrays_0_512x512(
  input  [8:0]   RW0_addr,
  input          RW0_en,
  input          RW0_clk,
  input          RW0_wmode,
  input  [511:0] RW0_wdata,
  output [511:0] RW0_rdata,
  input  [63:0]  RW0_wmask
);
  genvar g;
  generate
    for (g = 0; g < 8; g = g + 1) begin : lane
      FpgaByteWriteRam #(.ADDR_BITS(9), .BYTES(8)) ram (
        .clk(RW0_clk),
        .en(RW0_en),
        .we(RW0_wmode ? RW0_wmask[g*8 +: 8] : 8'h00),
        .addr(RW0_addr),
        .wdata(RW0_wdata[g*64 +: 64]),
        .rdata(RW0_rdata[g*64 +: 64])
      );
    end
  endgenerate
endmodule

// Single-port, read-first block RAM with one write enable per byte.
module FpgaByteWriteRam #(
  parameter ADDR_BITS = 9,
  parameter BYTES = 8
) (
  input                      clk,
  input                      en,
  input      [BYTES-1:0]     we,
  input      [ADDR_BITS-1:0] addr,
  input      [8*BYTES-1:0]   wdata,
  output reg [8*BYTES-1:0]   rdata
);
  (* ram_style = "block" *) reg [8*BYTES-1:0] mem [0:(1<<ADDR_BITS)-1];
  integer i;
  always @(posedge clk) begin
    if (en) begin
      for (i = 0; i < BYTES; i = i + 1)
        if (we[i]) mem[addr][i*8 +: 8] <= wdata[i*8 +: 8];
      rdata <= mem[addr];
    end
  end
endmodule
