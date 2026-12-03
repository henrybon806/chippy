package examples.fpga

import chisel3._

/** Board-clock to core-clock MMCM.
  *
  * This is a black box with two implementations, chosen by which Verilog file
  * goes into the build:
  *   - `vsrc/FpgaMmcm.v`: the real Xilinx MMCME2_BASE primitive (Vivado).
  *   - `vsrc/FpgaMmcm_sim.v`: a behavioral model that divides the input clock
  *     by two and raises `locked` after a short delay (Verilator).
  *
  * Both are fixed at 100 MHz in -> 50 MHz out; change `CLKFBOUT_MULT_F` and
  * `CLKOUT0_DIVIDE_F` in the Vivado file (and `coreFreqMHz` in the config)
  * together to retarget.
  */
class FpgaMmcm extends BlackBox {
  val io = IO(new Bundle {
    val clk_in = Input(Clock())
    val reset = Input(Bool())
    val clk_out = Output(Clock())
    val locked = Output(Bool())
  })
}
