package examples.parallelsim

import chisel3._
import chisel3.util.PriorityMux
import org.chipsalliance.cde.config.{Config, Parameters}
import org.chipsalliance.diplomacy.lazymodule._
import freechips.rocketchip.diplomacy.BufferParams
import freechips.rocketchip.subsystem.{FBUS, SBUS}
import testchipip.serdes._
import testchipip.soc.{BankedScratchpadKey, BankedScratchpadParams}

/** Multi-chip simulation: several Rocket chips in one simulator, each running
  * its own binary, joined by chip-to-chip links.
  *
  * Every chip is the sweep's usual [[RocketChipConfig]] (its own serial-TL
  * memory and TSI loader in the harness) plus:
  *
  *  - a small mailbox RAM at [[MultiChip.mailboxBase]]`(chipId)`, and
  *  - a second serial-TL port, the link. It is a manager for the other chips'
  *    mailbox addresses, so this chip's loads and stores there go out over the
  *    link, and a client on the front bus, so the other chip's requests come
  *    in and reach this chip's mailbox.
  *
  * Mailbox addresses differ per chip, so an address names the same RAM on
  * every chip and nothing is translated on the way. Two chips for now: each
  * has one link, wired straight to the other's.
  */
object MultiChip {
  val mailboxBytes = 0x1000

  /** Address of chip `chipId`'s mailbox, on every chip. Matches
    * `software/multichip/mailbox.h`. */
  def mailboxBase(chipId: Int): BigInt = BigInt(0x40000000L) + BigInt(chipId) * 0x01000000

  /** Name of the binary chip `chipId` runs, inside a workload directory. */
  def programFile(chipId: Int): String = s"chip$chipId.riscv"
}

/** Adds chip `chipId`'s mailbox and its link to the other `nChips - 1` chips.
  * The link carries `linkBits` wires each way (its phit width); its flits
  * are 32 bits, so `linkBits` must divide 32. */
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
              memParams = (0 until nChips).filter(_ != chipId).map { c =>
                ManagerRAMParams(address = MultiChip.mailboxBase(c), size = MultiChip.mailboxBytes)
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
  // The build scripts compile the module named SimTop.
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
      // No debugger: hold JTAG idle.
      top.jtag.TCK := false.B.asClock
      top.jtag.TMS := false.B
      top.jtag.TDI := false.B
      // Programs print over HTIF (TSI), not the UART: hold its input idle.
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

    // Both ends of the link are clocked by the harness clock, so the two
    // decoupled channels connect directly.
    val Seq(a, b) = tops.map(_._1.links.head.asInstanceOf[DecoupledExternalSyncPhitIO])
    a.clock_in := clock
    b.clock_in := clock
    a.in <> b.out
    b.in <> a.out

    // Exit status as for one chip (0 running, 1 passed, code << 1 | 1 failed):
    // the first failure, else passed once every chip has.
    val exits = tops.map(_._2)
    val failed = exits.map(e => e(0) && e =/= 1.U)
    val allPassed = exits.map(_ === 1.U).reduce(_ && _)
    io.exit := Mux(failed.reduce(_ || _), PriorityMux(failed, exits), Mux(allPassed, 1.U, 0.U))
    io.success := allPassed
  }
}
