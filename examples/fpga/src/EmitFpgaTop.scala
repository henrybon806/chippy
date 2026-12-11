package examples.fpga

import _root_.circt.stage.ChiselStage
import org.chipsalliance.diplomacy.lazymodule.LazyModule

// writes FpgaTop as verilog for verilator and vivado
object EmitFpgaTop {
  // firtool options so vivado is happy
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
