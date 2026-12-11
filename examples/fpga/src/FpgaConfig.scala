package examples.fpga

import org.chipsalliance.cde.config.{Config, Parameters}
import freechips.rocketchip.subsystem._
import freechips.rocketchip.devices.debug._
import freechips.rocketchip.devices.tilelink.BootROMLocated
import freechips.rocketchip.util._
import sifive.blocks.devices.uart._
import edu.berkeley.cs.chippy.clocking._

// rocket-config but changed to fit on the fpga
// block ram for memory, boots straight from 0x80000000, smaller l2,
// one clock for everything, no clock gating
class FpgaRocketConfig(
    coreFreqMHz: Double = 50.0,
    bram: FpgaBramParams = FpgaBramParams()
) extends Config(
      new Config((site, here, up) => {
        case SystemBusKey    => up(SystemBusKey).copy(errorDevice = None)
        case ControlBusKey   => up(ControlBusKey).copy(errorDevice = None)
        case PeripheryBusKey => up(PeripheryBusKey).copy(errorDevice = None)
        case MemoryBusKey    => up(MemoryBusKey).copy(errorDevice = None)
        case FrontBusKey     => up(FrontBusKey).copy(errorDevice = None)
      }) ++

        // fpga stuff
        new WithFpgaBram(bram) ++
        new Config((site, here, up) => { case ChippyPRCIControlKey =>
          up(ChippyPRCIControlKey).copy(enableTileClockGating = false)
        }) ++

        // rocket
        new freechips.rocketchip.rocket.WithNHugeCores(1) ++

        // chip id, hello reads it
        new testchipip.soc.WithChipIdPin ++

        // no axi4 port, memory is the bram
        new freechips.rocketchip.subsystem.WithNoMemPort ++

        // memory
        new freechips.rocketchip.subsystem.WithInclusiveCache(
          nWays = 4,
          capacityKB = 64,
          outerLatencyCycles = 4
        ) ++
        new freechips.rocketchip.subsystem.WithNBanks(1) ++

        // one clock
        new WithClockGroupsCombinedByName(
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
        new Config((site, here, up) => { case PeripheryUARTKey =>
          Seq(UARTParams(address = 0x10020000))
        }) ++
        new freechips.rocketchip.subsystem.WithDebugSBA ++
        new Config((site, here, up) => { case DebugModuleKey =>
          up(DebugModuleKey).map(_.copy(nAbstractDataWords = 8))
        }) ++
        new freechips.rocketchip.subsystem.WithJtagDTM ++
        new freechips.rocketchip.subsystem.WithNExtTopInterrupts(0) ++
        new freechips.rocketchip.subsystem.WithDTS("ucb-bar,chipyard", Nil) ++
        // keep the bootrom but jump right to main memory
        new Config((site, here, up) => { case BootROMLocated(x) =>
          up(BootROMLocated(x), site)
            .map(
              _.copy(
                address = 0x10000,
                size = 0x10000,
                hang = bram.base,
                contentFileName = ResourceFileName(
                  s"/testchipip/bootrom/bootrom.rv${site(MaxXLen)}.img"
                )
              )
            )
        }) ++
        new freechips.rocketchip.subsystem.WithCoherentBusTopology ++
        new freechips.rocketchip.subsystem.WithDontDriveBusClocksFromSBus ++
        new freechips.rocketchip.subsystem.WithClockGateModel ++
        new edu.berkeley.cs.chippy.clocking.WithPeripheryBusFrequency(coreFreqMHz) ++
        new edu.berkeley.cs.chippy.clocking.WithMemoryBusFrequency(coreFreqMHz) ++
        new edu.berkeley.cs.chippy.clocking.WithControlBusFrequency(coreFreqMHz) ++
        new edu.berkeley.cs.chippy.clocking.WithSystemBusFrequency(coreFreqMHz) ++
        new edu.berkeley.cs.chippy.clocking.WithFrontBusFrequency(coreFreqMHz) ++
        new WithInheritBusFrequencyAssignments ++
        new WithNoSubsystemClockIO ++
        new freechips.rocketchip.system.BaseConfig
    )
