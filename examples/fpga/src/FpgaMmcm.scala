package examples.fpga

import chisel3._

// mmcm, 100mhz in and 50mhz out. FpgaMmcm.v for vivado, FpgaMmcm_sim.v for sim
class FpgaMmcm extends BlackBox {
  val io = IO(new Bundle {
    val clk_in = Input(Clock())
    val reset = Input(Bool())
    val clk_out = Output(Clock())
    val locked = Output(Bool())
  })
}
