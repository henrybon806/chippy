package examples.fpga

import chisel3._
import chisel3.util._
import chisel3.util.experimental.loadMemoryFromFileInline
import org.chipsalliance.cde.config.{Field, Config, Parameters}
import freechips.rocketchip.diplomacy._
import freechips.rocketchip.resources.MemoryDevice
import freechips.rocketchip.prci.{ClockSinkDomain, ClockSinkParameters}
import freechips.rocketchip.subsystem._
import freechips.rocketchip.tilelink._

// block ram main memory. initFile gets loaded at startup
case class FpgaBramParams(
    base: BigInt = BigInt("80000000", 16),
    size: BigInt = 256 * 1024,
    initFile: Option[String] = Some("bram.hex")
)

case object FpgaBramKey extends Field[Option[FpgaBramParams]](None)

class WithFpgaBram(params: FpgaBramParams = FpgaBramParams())
    extends Config((site, here, up) => { case FpgaBramKey => Some(params) })

// simple tilelink ram, one request at a time so vivado uses block ram
class FpgaBram(address: AddressSet, beatBytes: Int, initFile: Option[String])(
    implicit p: Parameters
) extends LazyModule {
  val device = new MemoryDevice
  val node = TLManagerNode(
    Seq(
      TLSlavePortParameters.v1(
        managers = Seq(
          TLSlaveParameters.v1(
            address = Seq(address),
            resources = device.reg("mem"),
            regionType = RegionType.UNCACHED,
            executable = true,
            supportsGet = TransferSizes(1, beatBytes),
            supportsPutFull = TransferSizes(1, beatBytes),
            supportsPutPartial = TransferSizes(1, beatBytes),
            fifoId = Some(0)
          )
        ),
        beatBytes = beatBytes,
        minLatency = 1
      )
    )
  )

  lazy val module = new Impl
  class Impl extends LazyModuleImp(this) {
    val (in, edge) = node.in(0)

    val words = ((address.mask + 1) / beatBytes).toInt
    val mem = SyncReadMem(words, Vec(beatBytes, UInt(8.W)))
    initFile.foreach(f => loadMemoryFromFileInline(mem, f))

    val index = (in.a.bits.address & address.mask.U)(
      log2Ceil(address.mask + 1) - 1,
      log2Ceil(beatBytes)
    )
    val isGet = in.a.bits.opcode === TLMessages.Get

    // one response at a time
    val dValid = RegInit(false.B)
    val dIsGet = Reg(Bool())
    val dSource = Reg(chiselTypeOf(in.a.bits.source))
    val dSize = Reg(chiselTypeOf(in.a.bits.size))

    in.a.ready := !dValid || in.d.ready
    val aFire = in.a.fire

    val rdata = mem.read(index, aFire && isGet)
    when(aFire && !isGet) {
      mem.write(
        index,
        in.a.bits.data.asTypeOf(Vec(beatBytes, UInt(8.W))),
        in.a.bits.mask.asBools
      )
    }

    // read data is only there for one cycle so hold it
    val readJustDone = RegNext(aFire && isGet, false.B)
    val rdataHeld = Reg(Vec(beatBytes, UInt(8.W)))
    when(readJustDone) { rdataHeld := rdata }
    val dData = Mux(readJustDone, rdata, rdataHeld).asUInt

    when(in.d.fire) { dValid := false.B }
    when(aFire) {
      dValid := true.B
      dIsGet := isGet
      dSource := in.a.bits.source
      dSize := in.a.bits.size
    }

    in.d.valid := dValid
    in.d.bits := Mux(
      dIsGet,
      edge.AccessAck(dSource, dSize, dData),
      edge.AccessAck(dSource, dSize)
    )

    // not tl-c
    in.b.valid := false.B
    in.c.ready := true.B
    in.e.ready := true.B
  }
}

// puts the bram on the memory bus
trait CanHaveFpgaBram { this: BaseSubsystem =>
  val fpgaBram = p(FpgaBramKey).map { params =>
    val mbus = locateTLBusWrapper(MBUS)
    val domain = LazyModule(new ClockSinkDomain(ClockSinkParameters()) {
      override lazy val desiredName = "FpgaBramDomain"
    })
    domain.clockNode := mbus.fixedClockNode
    val bram = domain {
      LazyModule(
        new FpgaBram(
          AddressSet(params.base, params.size - 1),
          mbus.beatBytes,
          params.initFile
        )
      )
    }
    mbus.coupleTo("fpga_bram") {
      bram.node := TLFragmenter(mbus.beatBytes, mbus.blockBytes) := _
    }
    bram
  }
}
