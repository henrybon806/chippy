package examples.fpga

import _root_.circt.stage.ChiselStage
import org.chipsalliance.diplomacy.lazymodule.LazyModule

/** Emit `FpgaTop` as Verilog that both Verilator and Vivado accept.
  *
  * Usage (from the repo root):
  * {{{
  * ./mill -i examples.fpga.runMain examples.fpga.EmitFpgaTop [outDir]
  * }}}
  * `outDir` defaults to `examples/fpga/build/rtl`. The BRAM loads `bram.hex`
  * relative to the directory the simulator or Vivado runs in.
  */
object EmitFpgaTop {
  /** firtool options for FPGA-friendly Verilog: no randomization `ifdef`s or
    * debug info, and no constructs older Vivado versions trip over.
    */
  val firtoolOpts = Array(
    "-disable-all-randomization",
    "-strip-debug-info",
    "--lowering-options=disallowLocalVariables,disallowPackedArrays,locationInfoStyle=none"
  )

  def emit(outDir: os.Path, config: FpgaRocketConfig = new FpgaRocketConfig): Seq[os.Path] = {
    os.remove.all(outDir)
    os.makeDir.all(outDir)
    implicit val p: org.chipsalliance.cde.config.Parameters = config
    ChiselStage.emitSystemVerilogFile(
      LazyModule(new FpgaTop).module,
      args = Array("--target-dir", outDir.toString),
      firtoolOpts = firtoolOpts
    )
    os.walk(outDir)
      .filter(os.isFile)
      .filter(f => f.ext == "v" || f.ext == "sv")
      .toSeq
  }

  def main(args: Array[String]): Unit = {
    val outDir = args.headOption
      .map(os.Path(_, os.pwd))
      .getOrElse(os.pwd / "examples" / "fpga" / "build" / "rtl")
    val files = emit(outDir)
    println(s"Wrote ${files.size} Verilog files to $outDir")
  }
}
