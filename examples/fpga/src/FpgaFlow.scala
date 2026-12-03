package examples.fpga

/** Command-line flow for the FPGA example. Each step is a plain function, so
  * the tests, `runMain`, and future benchmark sweeps share the same code.
  *
  * Directory layout under `examples/fpga/build/` (never committed):
  * {{{
  *   rtl/        Verilog from EmitFpgaTop (+ filelist.f)
  *   sim/        Verilator testbench build (obj/FpgaTopTb) and run dirs
  *   vivado/     Vivado project outputs (see vivado/build.tcl)
  * }}}
  */
object FpgaFlow {

  /** `examples/fpga`, found from the repo root (Mill's working directory). */
  def defaultFpgaDir: os.Path = os.pwd / "examples" / "fpga"

  /** Build `software/<program>.hex` with the Makefile there. */
  def buildSoftware(fpgaDir: os.Path, program: String): os.Path = {
    os.proc("make", "-C", fpgaDir / "software", s"$program.hex")
      .call(stdout = os.Inherit, stderr = os.Inherit)
    fpgaDir / "software" / s"$program.hex"
  }

  /** Emit the RTL into `build/rtl`. */
  def emitRtl(fpgaDir: os.Path): os.Path = {
    val rtlDir = fpgaDir / "build" / "rtl"
    EmitFpgaTop.emit(rtlDir)
    rtlDir
  }

  /** Design sources from firtool's `filelist.f`, as absolute paths. */
  def rtlSources(rtlDir: os.Path): Seq[os.Path] =
    os.read
      .lines(rtlDir / "filelist.f")
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(l => rtlDir / os.RelPath(l.stripPrefix("./")))

  /** Assertion checkers (TileLink monitors, core asserts) that firtool puts
    * in `verification/` and leaves out of `filelist.f`. Including the
    * top-level bind file switches them on in simulation; Vivado never sees
    * them.
    */
  def assertionSources(rtlDir: os.Path): Seq[os.Path] = {
    val vdir = rtlDir / "verification"
    val checkers = os
      .walk(vdir / "assert")
      .filter(f => f.ext == "sv" && !f.last.startsWith("layers-"))
    checkers :+ (vdir / "assert" / "layers-FpgaTop-Verification-Assert.sv")
  }

  /** Compile the board-level testbench with Verilator. Returns the binary.
    *
    * @param assertions also compile in the RTL assertions, so any TileLink
    *                   protocol violation or core assertion stops the sim.
    */
  def buildVerilatorSim(
      fpgaDir: os.Path,
      rtlDir: os.Path,
      assertions: Boolean = true
  ): os.Path = {
    val simDir = fpgaDir / "build" / "sim"
    os.remove.all(simDir)
    os.makeDir.all(simDir)
    val files = rtlSources(rtlDir) ++
      (if (assertions) assertionSources(rtlDir) else Nil) ++ Seq(
        fpgaDir / "vsrc" / "FpgaMmcm_sim.v",
        fpgaDir / "vsrc" / "FpgaTopTb.sv"
      )
    val incDirs = Seq(rtlDir / "verification", rtlDir / "verification" / "assert")
    os.write(
      simDir / "files.f",
      (incDirs.map(d => s"+incdir+$d") ++ files.map(_.toString)).mkString("\n")
    )
    os.proc(
      "verilator",
      "--binary",
      "--timing",
      "-j", "0",
      "-O3",
      "--top-module", "FpgaTopTb",
      "-f", "files.f",
      "+define+ENABLE_INITIAL_MEM_",
      "-Wno-fatal", "-Wno-lint", "-Wno-style",
      "-Wno-MULTIDRIVEN", "-Wno-TIMESCALEMOD",
      "--Mdir", "obj",
      "-o", "FpgaTopTb"
    ).call(cwd = simDir, stdout = simDir / "verilator.log", mergeErrIntoOut = true)
    simDir / "obj" / "FpgaTopTb"
  }

  case class SimResult(passed: Boolean, output: String, runDir: os.Path) {
    /** Core cycles from reset release to the expected UART line. */
    def coreCycles: Option[Long] =
      """after (\d+) core cycles""".r.findFirstMatchIn(output).map(_.group(1).toLong)
  }

  /** Run the testbench on one BRAM image in its own run directory. */
  def runVerilatorSim(
      simBinary: os.Path,
      hex: os.Path,
      timeoutMs: Int = 20,
      expect: String = "Hello world chip"
  ): SimResult = {
    val runDir = simBinary / os.up / os.up / "run" / hex.baseName
    os.remove.all(runDir)
    os.makeDir.all(runDir)
    os.copy(hex, runDir / "bram.hex")
    val res = os.proc(
      simBinary,
      s"+timeout_ms=$timeoutMs",
      s"+expect=$expect"
    ).call(cwd = runDir, check = false, mergeErrIntoOut = true)
    val out = res.out.text()
    os.write(runDir / "sim.log", out)
    SimResult(res.exitCode == 0 && out.contains("[tb] PASS"), out, runDir)
  }

  /** The whole Part 1 simulation flow: software -> RTL -> Verilator -> run. */
  def simulate(fpgaDir: os.Path, program: String, timeoutMs: Int = 20): SimResult = {
    val hex = buildSoftware(fpgaDir, program)
    val rtlDir = emitRtl(fpgaDir)
    val sim = buildVerilatorSim(fpgaDir, rtlDir)
    runVerilatorSim(sim, hex, timeoutMs)
  }
}

/** `./mill -i examples.fpga.runMain examples.fpga.SimulateFpgaTop [program]` */
object SimulateFpgaTop {
  def main(args: Array[String]): Unit = {
    val program = args.headOption.getOrElse("hello")
    val result = FpgaFlow.simulate(FpgaFlow.defaultFpgaDir, program)
    print(result.output)
    println(s"Run directory: ${result.runDir}")
    if (!result.passed) sys.exit(1)
  }
}
