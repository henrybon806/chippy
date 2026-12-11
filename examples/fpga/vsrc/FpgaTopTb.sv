// testbench for FpgaTop. drives the clock and reset, reads the uart
// passes when it sees "Hello world chip", fails on timeout
`timescale 1ns / 1ps

module FpgaTopTb;
  // 434 cycles per bit at 50mhz and 115200 baud
  localparam real BIT_NS = 434 * 20.0;

  reg        clk = 1'b0;
  reg        rst_n = 1'b0;
  wire       uart_tx;
  wire [3:0] led;

  always #5 clk = ~clk; // 100mhz

  FpgaTop dut (
    .CLK100MHZ   (clk),
    .ck_rst      (rst_n),
    .uart_txd_in (1'b1),
    .uart_rxd_out(uart_tx),
    .led         (led)
  );

  // cycle counter
  longint unsigned core_cycles = 0;
  always @(posedge dut.mmcm.clk_out)
    if (led[1]) core_cycles <= core_cycles + 1;

  // uart receiver
  string line = "";
  string expect_str;
  string fail_str;
  integer timeout_ms;

  function automatic bit starts_with(string s, string prefix);
    return s.len() >= prefix.len() && s.substr(0, prefix.len() - 1) == prefix;
  endfunction

  task automatic uart_receive_byte(output byte b);
    @(negedge uart_tx); // start bit
    #(BIT_NS * 1.5); // middle of bit 0
    for (int i = 0; i < 8; i++) begin
      b[i] = uart_tx;
      #(BIT_NS);
    end
    // middle of stop bit
    if (uart_tx !== 1'b1) $display("[tb] warning: bad stop bit");
  endtask

  initial begin
    if (!$value$plusargs("timeout_ms=%d", timeout_ms)) timeout_ms = 20;
    if (!$value$plusargs("expect=%s", expect_str)) expect_str = "Hello world chip";
    if (!$value$plusargs("fail=%s", fail_str)) fail_str = "TEST FAIL";

    $display("[tb] holding reset");
    #200 rst_n = 1'b1;
    $display("[tb] reset button released at %0t ns", $time);
  end

  initial begin : rx
    byte b;
    forever begin
      uart_receive_byte(b);
      if (b == 8'h0d) continue;
      if (b == 8'h0a) begin // end of line
        $display("[uart] %s", line);
        if (starts_with(line, expect_str)) begin
          $display("[tb] PASS: got \"%s\" after %0d core cycles (%0t ns)",
                   line, core_cycles, $time);
          $finish;
        end
        if (starts_with(line, fail_str)) begin
          $display("[tb] FAIL: got \"%s\" after %0d core cycles", line, core_cycles);
          $fatal(1, "program reported failure");
        end
        line = "";
      end else begin
        line = {line, string'(b)};
      end
    end
  end

  initial begin : watchdog
    #1;
    #(timeout_ms * 1000000.0);
    $display("[tb] FAIL: timeout after %0d ms; partial line: \"%s\"; led=%b",
             timeout_ms, line, led);
    $fatal(1, "timeout");
  end
endmodule
