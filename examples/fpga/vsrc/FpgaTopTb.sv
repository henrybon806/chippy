// Board-level testbench for FpgaTop (Verilator --timing, or any SV simulator).
//
// Acts like the Arty board plus the PC on the other end of the USB-UART:
//   - drives a 100 MHz CLK100MHZ and presses/releases the reset button
//   - decodes the FPGA's UART TX pin (uart_rxd_out) at 115200-ish baud and
//     prints every received character
//   - passes when a full line containing "Hello world chip" arrives, and
//     fails on a timeout
//
// Plusargs:
//   +timeout_ms=<n>   simulated-time limit (default 20 ms)
//   +expect=<string>  line prefix that means success (default "Hello world chip")
//   +fail=<string>    line prefix that means failure (default "TEST FAIL")
`timescale 1ns / 1ps

module FpgaTopTb;
  // 50 MHz core clock / 115200 baud -> the UART's reset divisor is
  // floor(50e6 / 115200) = 434 core cycles of 20 ns per bit.
  localparam real BIT_NS = 434 * 20.0;

  reg        clk = 1'b0;
  reg        rst_n = 1'b0;
  wire       uart_tx;  // FPGA -> host
  wire [3:0] led;

  always #5 clk = ~clk;  // 100 MHz

  FpgaTop dut (
    .CLK100MHZ   (clk),
    .ck_rst      (rst_n),
    .uart_txd_in (1'b1),   // host idle
    .uart_rxd_out(uart_tx),
    .led         (led)
  );

  // ---- Cycle counter on the core clock (from reset release) ----
  longint unsigned core_cycles = 0;
  always @(posedge dut.mmcm.clk_out)
    if (led[1]) core_cycles <= core_cycles + 1;

  // ---- UART receiver ----
  string line = "";
  string expect_str;
  string fail_str;
  integer timeout_ms;

  function automatic bit starts_with(string s, string prefix);
    return s.len() >= prefix.len() && s.substr(0, prefix.len() - 1) == prefix;
  endfunction

  task automatic uart_receive_byte(output byte b);
    @(negedge uart_tx);        // start bit
    #(BIT_NS * 1.5);           // middle of data bit 0
    for (int i = 0; i < 8; i++) begin
      b[i] = uart_tx;
      #(BIT_NS);
    end
    // now in the middle of the stop bit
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
      if (b == 8'h0d) continue;  // CR
      if (b == 8'h0a) begin      // LF: end of line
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
    #1;  // let the plusargs be read
    #(timeout_ms * 1000000.0);
    $display("[tb] FAIL: timeout after %0d ms; partial line: \"%s\"; led=%b",
             timeout_ms, line, led);
    $fatal(1, "timeout");
  end
endmodule
