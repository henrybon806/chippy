package examples.parallelsim

import chisel3._
import chisel3.util.PriorityMux
import org.chipsalliance.cde.config.{Config, Parameters}
import org.chipsalliance.diplomacy.lazymodule._
import freechips.rocketchip.diplomacy.BufferParams
import freechips.rocketchip.subsystem.{FBUS, SBUS}
import testchipip.serdes._
import testchipip.soc.{BankedScratchpadKey, BankedScratchpadParams}

// two rocket chips in one sim, connected by a link.
// each chip has a mailbox ram the other chip can write to
object MultiChip {
  val mailboxBytes = 0x1000

  // mailbox address for each chip (same as mailbox.h)
  def mailboxBase(chipId: Int): BigInt = BigInt(0x40000000L) + BigInt(chipId) * 0x01000000

  def programFile(chipId: Int): String = s"chip$chipId.riscv"
}

// adds the mailbox and the link to a chip
class WithChipLink(chipId: Int, nChips: Int, linkBits: Int = 32)
    extends Config((site, here, up) => {
      case BankedScratchpadKey =>
        up(BankedScratchpadKey) :+ BankedScratchpadParams(
          base = MultiChip.mailboxBase(chipId),
          size = MultiChip.mailboxBytes,
          busWhere = SBUS,
          banks = 1,
          subBanks = 1,
          name = "mailbox",
          disableMonitors = true,
          buffer = BufferParams.default,
          outerBuffer = BufferParams.default
        )
      case SerialTLKey =>
        up(SerialTLKey) :+ SerialTLParams(
          manager = Some(
            SerialTLManagerParams(
              memParams = (0 until nChips).filter(_ != chipId).map { otherChip =>
                ManagerRAMParams(address = MultiChip.mailboxBase(otherChip), size = MultiChip.mailboxBytes)
              },
              totalIdBits = 4,
              slaveWhere = SBUS
            )
          ),
          client = Some(SerialTLClientParams(totalIdBits = 4, masterWhere = FBUS)),
          phyParams = DecoupledExternalSyncSerialPhyParams(phitWidth = linkBits, flitWidth = 32)
        )
    })

/** Top of a multi-chip simulation. Chip `i` runs [[MultiChip.programFile]]`(i)`;
  * the run passes when every chip's program exits 0. */
class MultiChipSimTop(chips: Seq[Parameters]) extends RawModule {
  // build scripts look for SimTop
  override def desiredName = "SimTop"
  val driver = Module(new SweepTestDriver)
  val harness = Module(new MultiChipTestHarness(chips))
  harness.io.reset := driver.reset
  driver.success := harness.io.success
  driver.cycles := harness.io.cycles
  driver.exit := harness.io.exit
}

class MultiChipTestHarness(chips: Seq[Parameters]) extends RawModule {
  require(chips.size == 2, s"only two chips are supported, got ${chips.size}")

  val io = IO(new Bundle {
    val success = Output(Bool())
    val cycles = Output(UInt(64.W))
    val exit = Output(UInt(32.W))
    val reset = Input(Bool())
  })

  val source = Module(new ClockSourceAtFreqMHz(SweepHarness.digitalFreqMHz))
  source.io.power := true.B
  source.io.gate := false.B
  val clock = source.io.clk

  withClockAndReset(clock, io.reset) {
    val cycles = RegInit(0.U(64.W))
    cycles := cycles + 1.U
    io.cycles := cycles

    val tops = chips.zipWithIndex.map { case (p, i) =>
      val lazyTop = LazyModule(new RocketChipTop()(p))
      val top = Module(lazyTop.module).suggestName(s"chip$i")
      top.io.clock := clock
      top.io.reset := io.reset.asAsyncReset
      top.serial_tl.clock_in := clock
      top.chip_id := i.U
      // no jtag
      top.jtag.TCK := false.B.asClock
      top.jtag.TMS := false.B
      top.jtag.TDI := false.B
      // no uart input
      top.uart.rxd := true.B
      val exit = SweepHarnessConnections.connectSerialTLAndBoot(
        top.serial_tl,
        lazyTop.system.serdessers(0),
        clock,
        io.reset,
        fast = false,
        program = MultiChip.programFile(i)
      )(p)
      (top, exit)
    }

    // same clock on both sides so just connect them
    val Seq(a, b) = tops.map(_._1.links.head.asInstanceOf[DecoupledExternalSyncPhitIO])
    a.clock_in := clock
    b.clock_in := clock
    a.in <> b.out
    b.in <> a.out

    // pass when both chips pass, fail on the first failure
    val exits = tops.map(_._2)
    val failed = exits.map(exit => exit(0) && exit =/= 1.U)
    val allPassed = exits.map(_ === 1.U).reduce(_ && _)
    io.exit := Mux(failed.reduce(_ || _), PriorityMux(failed, exits), Mux(allPassed, 1.U, 0.U))
    io.success := allPassed
  }
}
