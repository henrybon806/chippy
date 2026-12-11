package examples.parallelsim

import chisel3._
import chisel3.util._
import org.chipsalliance.cde.config.{Config, Parameters}
import freechips.rocketchip.diplomacy._
import freechips.rocketchip.subsystem._
import freechips.rocketchip.prci._
import freechips.rocketchip.devices.debug._
import freechips.rocketchip.devices.tilelink.BootROMLocated
import freechips.rocketchip.tilelink._
import freechips.rocketchip.util._
import sifive.blocks.devices.uart._
import testchipip._
import testchipip.serdes._
import testchipip.boot._
import testchipip.soc._

// jtag io without the oe signal
class JTAGChipIO(hasReset: Boolean) extends Bundle {
  val TCK = Input(Clock())
  val TMS = Input(Bool())
  val TDI = Input(Bool())
  val TDO = Output(Bool())
  val reset = Option.when(hasReset)(Input(Bool()))
}

class RocketSystem(implicit p: Parameters)
    extends edu.berkeley.cs.chippy.ChippySystem
    with testchipip.soc.CanHavePeripheryChipIdPin
    with testchipip.soc.CanHaveSubsystemInjectors // needed for WithBootAddrReg
    with testchipip.serdes.CanHavePeripheryTLSerial
    with sifive.blocks.devices.uart.HasPeripheryUART
    with edu.berkeley.cs.chippy.clocking.HasChippyPRCI

// helpers to wire up the chip top
object RocketChipTopConnections {
  def driveClocks(
      node: ClockGroupSourceNode,
      clock: Clock,
      reset: AsyncReset
  ): Unit = {
    node.out.foreach { case (bundle, _) =>
      bundle.member.data.foreach { b =>
        b.clock := clock
        b.reset := reset
      }
    }
  }

  // tie off debug stuff and hook up jtag
  def connectDebugAndJtag(
      system: RocketSystem,
      debugClockBundle: ClockBundle
  )(implicit p: Parameters): JTAGChipIO = {
    val debug_io = system.debug.get
    Debug.connectDebugClockAndReset(Some(debug_io), debugClockBundle.clock)

    // psd not used
    system.psd.psd.foreach { _ <> 0.U.asTypeOf(new PSDTestMode) }
    system.resetctrl.map { rcio =>
      rcio.hartIsInReset.map { _ := debugClockBundle.reset.asBool }
    }
    debug_io.extTrigger.foreach { t =>
      { t.in.req := false.B; t.out.ack := t.out.req; }
    }
    debug_io.disableDebug.foreach { d => d := false.B }
    debug_io.systemjtag.map { j =>
      j.reset := ResetCatchAndSync(j.jtag.TCK, debugClockBundle.reset.asBool)
      j.mfr_id := p(JtagDTMKey).idcodeManufId.U(11.W)
      j.part_number := p(JtagDTMKey).idcodePartNum.U(16.W)
      j.version := p(JtagDTMKey).idcodeVersion.U(4.W)
    }

    val jtag = IO(new JTAGChipIO(false))
    debug_io.systemjtag.get.jtag.TCK := jtag.TCK
    debug_io.systemjtag.get.jtag.TMS := jtag.TMS
    debug_io.systemjtag.get.jtag.TDI := jtag.TDI
    jtag.TDO := debug_io.systemjtag.get.jtag.TDO.data
    jtag
  }

  def connectSerialTl(
      system: RocketSystem
  )(implicit p: Parameters): DecoupledExternalSyncPhitIO = {
    val serial_tl = IO(
      new DecoupledExternalSyncPhitIO(p(SerialTLKey)(0).phyParams.phitWidth)
    )
    serial_tl <> system.serial_tls(0)
    serial_tl
  }

  def connectUart(system: RocketSystem): UARTPortIO = {
    val uart = IO(chiselTypeOf(system.uart(0)))
    uart <> system.uart(0)
    uart
  }

  def connectChipId(system: RocketSystem)(implicit p: Parameters): UInt = {
    val chip_id_pin = system.chip_id_pin.get
    val chip_id = IO(Input(UInt(p(ChipIdPinKey).get.width.W)))
    chip_id_pin := chip_id
    chip_id
  }
}

class RocketChipTop(implicit p: Parameters)
    extends LazyModule
    with BindingScope {

  val system = LazyModule(new RocketSystem)
  val clockGroupsSourceNode = ClockGroupSourceNode(
    Seq(ClockGroupSourceParameters())
  )
  system.chiptopClockGroupsNode := clockGroupsSourceNode
  val debugClockSinkNode = ClockSinkNode(Seq(ClockSinkParameters()))
  debugClockSinkNode := system
    .locateTLBusWrapper(p(ExportDebug).slaveWhere)
    .fixedClockNode
  def debugClockBundle = debugClockSinkNode.in.head._1

  override lazy val module = new RocketChipTopImpl
  class RocketChipTopImpl extends LazyRawModuleImp(this) with DontTouch {
    val io = IO(new Bundle {
      val clock = Input(Clock())
      val reset = Input(AsyncReset())
    })

    RocketChipTopConnections.driveClocks(clockGroupsSourceNode, io.clock, io.reset)
    val jtag = RocketChipTopConnections.connectDebugAndJtag(system, debugClockBundle)
    system.module.interrupts := DontCare
    val serial_tl = RocketChipTopConnections.connectSerialTl(system)
    val uart = RocketChipTopConnections.connectUart(system)
    val chip_id = RocketChipTopConnections.connectChipId(system)
    // extra serial tl ports are the chip to chip links
    val links = system.serial_tls.drop(1).zipWithIndex.map { case (port, i) =>
      val link = IO(chiselTypeOf(port.getWrappedValue)).suggestName(s"link_$i")
      link <> port.getWrappedValue
      link
    }
  }
}

// rocket config copied from rocket-config but with the caches as params
class RocketChipConfig(cache: CacheParams = CacheParams(), sim: Boolean = false)
    extends Config(
      // buses
      new Config((site, here, up) => {
        case SystemBusKey    => up(SystemBusKey).copy(errorDevice = None)
        case ControlBusKey   => up(ControlBusKey).copy(errorDevice = None)
        case PeripheryBusKey => up(PeripheryBusKey).copy(errorDevice = None)
        case MemoryBusKey    => up(MemoryBusKey).copy(errorDevice = None)
        case FrontBusKey     => up(FrontBusKey).copy(errorDevice = None)
      }) ++

        // rocket. cache settings have to go left of WithNHugeCores
        new freechips.rocketchip.rocket.WithL1ICacheSets(cache.l1iSets) ++
        new freechips.rocketchip.rocket.WithL1ICacheWays(cache.l1iWays) ++
        new freechips.rocketchip.rocket.WithL1DCacheSets(cache.l1dSets) ++
        new freechips.rocketchip.rocket.WithL1DCacheWays(cache.l1dWays) ++
        new freechips.rocketchip.rocket.WithNHugeCores(1) ++

        // chip id pin
        new testchipip.soc.WithChipIdPin ++

        // serial tl port
        new testchipip.serdes.WithSerialTL(
          Seq(
            testchipip.serdes.SerialTLParams(
              // offchip memory
              manager = Some(
                testchipip.serdes.SerialTLManagerParams(
                  memParams = Seq(
                    testchipip.serdes.ManagerRAMParams(
                      address = BigInt("80000000", 16),
                      size = BigInt("100000000", 16)
                    )
                  ),
                  isMemoryDevice = true,
                  slaveWhere = MBUS
                )
              ),
              // lets the other side talk to this chip
              client = Some(
                testchipip.serdes.SerialTLClientParams(totalIdBits = 4)
              ),
              // 4 bit link
              phyParams = {
                val (phitWidth, flitWidth) = if (sim) {
                  (32, 32)
                } else {
                  (1, 16)
                }
                testchipip.serdes.DecoupledExternalSyncSerialPhyParams(
                  phitWidth = phitWidth,
                  flitWidth = flitWidth
                )
              }
            )
          )
        ) ++
        // no axi4 mem port
        new freechips.rocketchip.subsystem.WithNoMemPort ++

        // memory
        new freechips.rocketchip.subsystem.WithInclusiveCache(
          nWays = cache.l2Ways,
          capacityKB = cache.l2KB,
          outerLatencyCycles = 4
        ) ++
        new freechips.rocketchip.subsystem.WithNBanks(4) ++
        new testchipip.soc.WithNoScratchpadMonitors ++
        new testchipip.soc.WithScratchpad(
          base = 0x580000000L,
          size = (1L << 17), // 128kb
          banks = 2,
          partitions = 1,
          buffer = BufferParams.default,
          outerBuffer = BufferParams.default
        ) ++

        // clocks
        new edu.berkeley.cs.chippy.clocking.WithClockGroupsCombinedByName(
          (
            "uncore",
            Seq(
              "implicit",
              "sbus",
              "mbus",
              "cbus",
              "system_bus",
              "fbus",
              "pbus"
            ),
            Nil
          )
        ) ++
        new freechips.rocketchip.subsystem.WithNoMMIOPort ++
        new freechips.rocketchip.subsystem.WithNoSlavePort ++
        // uart
        new Config((site, here, up) => { case PeripheryUARTKey =>
          Seq(UARTParams(address = 0x10020000))
        }) ++

        // debug bus access
        new freechips.rocketchip.subsystem.WithDebugSBA ++
        // bigger debug data
        new Config((site, here, up) => { case DebugModuleKey =>
          up(DebugModuleKey).map(_.copy(nAbstractDataWords = 8))
        }) ++

        // jtag
        new freechips.rocketchip.subsystem.WithJtagDTM ++

        // boot address reg
        new testchipip.boot.WithBootAddrReg ++
        // no external interrupts
        new freechips.rocketchip.subsystem.WithNExtTopInterrupts(0) ++

        // dts name
        new freechips.rocketchip.subsystem.WithDTS("ucb-bar,chipyard", Nil) ++
        // default bootrom
        new Config((site, here, up) => { case BootROMLocated(x) =>
          up(BootROMLocated(x), site)
            .map(
              _.copy(
                address = 0x10000,
                size = 0x10000,
                hang = 0x10000,
                contentFileName = ResourceFileName(
                  s"/testchipip/bootrom/bootrom.rv${site(MaxXLen)}.img"
                )
              )
            )
        }) ++
        // 64kb scratchpad
        new testchipip.soc.WithMbusScratchpad(
          base = 0x08000000,
          size = 64 * 1024
        ) ++
        // bus setup
        new freechips.rocketchip.subsystem.WithCoherentBusTopology ++
        new freechips.rocketchip.subsystem.WithDontDriveBusClocksFromSBus ++
        // clock gate model
        new freechips.rocketchip.subsystem.WithClockGateModel ++
        new edu.berkeley.cs.chippy.clocking.WithPeripheryBusFrequency(500.0) ++
        new edu.berkeley.cs.chippy.clocking.WithMemoryBusFrequency(500.0) ++
        new edu.berkeley.cs.chippy.clocking.WithControlBusFrequency(500.0) ++
        new edu.berkeley.cs.chippy.clocking.WithSystemBusFrequency(500.0) ++
        new edu.berkeley.cs.chippy.clocking.WithFrontBusFrequency(500.0) ++

        // clocks inherit bus freq
        new edu.berkeley.cs.chippy.clocking.WithInheritBusFrequencyAssignments ++
        // clocks come from ChipTop
        new edu.berkeley.cs.chippy.clocking.WithNoSubsystemClockIO ++
        new freechips.rocketchip.system.BaseConfig
    )
