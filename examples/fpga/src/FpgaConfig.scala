package examples.fpga

import org.chipsalliance.cde.config.{Config, Parameters}
import freechips.rocketchip.subsystem._
import freechips.rocketchip.devices.debug._
import freechips.rocketchip.devices.tilelink.BootROMLocated
import freechips.rocketchip.util._
import sifive.blocks.devices.uart._
import edu.berkeley.cs.chippy.clocking._

/** FPGA version of `examples.rocketconfig.RocketChipConfig`.
  *
  * Same Rocket core (one "huge" core: RV64GC + FPU, 32 KiB L1 I$/D$), with
  * these changes so it fits and runs on an FPGA such as the Arty A7-100T:
  *
  *   - Main memory is [[FpgaBram]] at 0x8000_0000 (256 KiB, preloaded with
  *     the program) instead of the off-chip serial-TileLink memory.
  *   - The core starts executing at 0x8000_0000 directly (the boot ROM's
  *     reset vector, `hang`, points there), so no host has to load the
  *     program or wake the core over TSI.
  *   - L2 shrinks from 512 KiB to 64 KiB and the two extra scratchpads are
  *     removed, to stay well inside the FPGA's ~600 KiB of BRAM.
  *   - Every bus runs at the real core clock (default 50 MHz), so the
  *     UART's reset-time baud divisor is correct for 115200 baud.
  *   - Tile clock gating is off: gating clocks through latches is unsafe on
  *     FPGAs.
  *
  * @param coreFreqMHz must match the MMCM output frequency.
  * @param bram        main-memory parameters, including the init file.
  */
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

        // ==================================
        // FPGA-specific
        // ==================================
        new WithFpgaBram(bram) ++
        new Config((site, here, up) => { case ChippyPRCIControlKey =>
          up(ChippyPRCIControlKey).copy(enableTileClockGating = false)
        }) ++

        // ==================================
        // Rocket (same core as rocket-config)
        // ==================================
        new freechips.rocketchip.rocket.WithNHugeCores(1) ++

        // Chip ID register at 0x2000, read by hello
        new testchipip.soc.WithChipIdPin ++

        // No AXI4 memory port: main memory is the BRAM above
        new freechips.rocketchip.subsystem.WithNoMemPort ++

        // ==================================
        // Memory
        // ==================================
        new freechips.rocketchip.subsystem.WithInclusiveCache(
          nWays = 4,
          capacityKB = 64,
          outerLatencyCycles = 4
        ) ++
        new freechips.rocketchip.subsystem.WithNBanks(1) ++

        // ==================================
        // Clock/reset: a single clock domain
        // ==================================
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
        // Boot ROM stays (it holds the device tree), but the reset vector
        // (`hang`) points straight at main memory.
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
