// dcache data array split into 8 smaller rams so vivado puts it in block ram
// (the generated one used way too many luts and didnt fit)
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

// block ram with a write enable per byte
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
