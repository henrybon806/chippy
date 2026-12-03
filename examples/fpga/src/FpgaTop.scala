package examples.fpga

import chisel3._
import org.chipsalliance.cde.config.Parameters
import freechips.rocketchip.diplomacy._
import freechips.rocketchip.subsystem._
import freechips.rocketchip.prci._
import freechips.rocketchip.devices.debug._
import freechips.rocketchip.util._

/** The Rocket SoC for the FPGA: rocket-config's system, minus the serial
  * TileLink port, plus BRAM main memory.
  */
class FpgaRocketSystem(implicit p: Parameters)
    extends edu.berkeley.cs.chippy.ChippySystem
    with testchipip.soc.CanHavePeripheryChipIdPin
    with sifive.blocks.devices.uart.HasPeripheryUART
    with edu.berkeley.cs.chippy.clocking.HasChippyPRCI
    with CanHaveFpgaBram

/** Board-level top. Its ports are the physical pins on the board (names
  * follow Digilent's Arty A7 master XDC):
  *
  *   - `CLK100MHZ`    100 MHz board oscillator
  *   - `ck_rst`       reset button, active low
  *   - `uart_txd_in`  USB-UART, host -> FPGA
  *   - `uart_rxd_out` USB-UART, FPGA -> host
  *   - `led`          led(0) = MMCM locked, led(1) = SoC out of reset,
  *                    led(2) = heartbeat (~1.5 Hz at 50 MHz)
  *
  * Inside: CLK100MHZ -> MMCM -> core clock; reset is held while the button
  * is pressed or the MMCM is unlocked, then released synchronously to the
  * core clock; the SoC's UART goes to the USB-UART pins. JTAG debug is tied
  * off (unused for Part 1).
  */
class FpgaTop(implicit p: Parameters) extends LazyModule with BindingScope {
  val system = LazyModule(new FpgaRocketSystem)

  val clockGroupsSourceNode = ClockGroupSourceNode(
    Seq(ClockGroupSourceParameters())
  )
  system.chiptopClockGroupsNode := clockGroupsSourceNode

  val debugClockSinkNode = ClockSinkNode(Seq(ClockSinkParameters()))
  debugClockSinkNode := system
    .locateTLBusWrapper(p(ExportDebug).slaveWhere)
    .fixedClockNode
  def debugClockBundle = debugClockSinkNode.in.head._1

  override lazy val module = new Impl
  class Impl extends LazyRawModuleImp(this) with DontTouch {
    override def desiredName = "FpgaTop"

    val CLK100MHZ = IO(Input(Clock()))
    val ck_rst = IO(Input(Bool()))
    val uart_txd_in = IO(Input(Bool()))
    val uart_rxd_out = IO(Output(Bool()))
    val led = IO(Output(UInt(4.W)))

    // ---- Clock ----
    val mmcm = Module(new FpgaMmcm)
    mmcm.io.clk_in := CLK100MHZ
    mmcm.io.reset := !ck_rst
    val coreClock = mmcm.io.clk_out

    // ---- Reset: assert asynchronously, release on the core clock ----
    val coreReset =
      ResetCatchAndSync(coreClock, !ck_rst || !mmcm.io.locked, sync = 3)

    // Drive every clock group in the SoC from the one core clock.
    clockGroupsSourceNode.out.foreach { case (bundle, _) =>
      bundle.member.data.foreach { b =>
        b.clock := coreClock
        b.reset := coreReset.asAsyncReset
      }
    }

    // ---- Debug module: present but JTAG tied off ----
    val debug_io = system.debug.get
    Debug.connectDebugClockAndReset(Some(debug_io), debugClockBundle.clock)
    system.psd.psd.foreach { _ <> 0.U.asTypeOf(new PSDTestMode) }
    system.resetctrl.foreach { rc =>
      rc.hartIsInReset.foreach { _ := debugClockBundle.reset.asBool }
    }
    debug_io.extTrigger.foreach { t =>
      t.in.req := false.B
      t.out.ack := t.out.req
    }
    debug_io.disableDebug.foreach { _ := false.B }
    debug_io.systemjtag.foreach { j =>
      j.reset := debugClockBundle.reset.asBool
      j.mfr_id := p(JtagDTMKey).idcodeManufId.U(11.W)
      j.part_number := p(JtagDTMKey).idcodePartNum.U(16.W)
      j.version := p(JtagDTMKey).idcodeVersion.U(4.W)
      j.jtag.TCK := false.B.asClock
      j.jtag.TMS := true.B
      j.jtag.TDI := true.B
    }

    system.module.interrupts := DontCare

    // ---- Chip ID: this is chip 0 ----
    system.chip_id_pin.foreach(_ := 0.U)

    // ---- UART ----
    val uart = system.uart(0)
    uart_rxd_out := uart.txd
    uart.rxd := uart_txd_in

    // ---- LEDs ----
    val heartbeat = withClockAndReset(coreClock, coreReset) {
      val count = RegInit(0.U(25.W))
      count := count + 1.U
      count(24)
    }
    led := VecInit(
      mmcm.io.locked,
      !coreReset,
      heartbeat,
      false.B
    ).asUInt
  }
}
