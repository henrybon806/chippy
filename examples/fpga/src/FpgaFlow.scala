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

  /** FPGA replacements for generated modules: each `vsrc/<name>_fpga.v`
    * stands in for `rtl/<name>.v` or `.sv` (the clock gate, and memories
    * Vivado cannot map to block RAM as generated). */
  def fpgaReplacements(fpgaDir: os.Path): Seq[os.Path] =
    os.list(fpgaDir / "vsrc").filter(_.last.endsWith("_fpga.v")).sorted

  /** [[rtlSources]] with the FPGA replacements swapped in, so simulation
    * runs the same RTL as the FPGA. */
  def fpgaSources(rtlDir: os.Path, fpgaDir: os.Path): Seq[os.Path] = {
    val replacements = fpgaReplacements(fpgaDir)
    val replaced = replacements.map(_.last.stripSuffix("_fpga.v")).toSet
    rtlSources(rtlDir).filterNot(f => replaced(f.baseName)) ++ replacements
  }

  /** The bind file that switches on the assertion checkers (TileLink
    * monitors, core asserts). `filelist.f` lists the checker modules but not
    * this file, so without it they are compiled but never instantiated.
    * Vivado never sees it, and the checkers are empty under `SYNTHESIS`.
    */
  def assertionSources(rtlDir: os.Path): Seq[os.Path] =
    Seq(rtlDir / "verification" / "assert" / "layers-FpgaTop-Verification-Assert.sv")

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
    val files = fpgaSources(rtlDir, fpgaDir) ++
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
      expect: String = "Hello world chip",
      fail: String = "TEST FAIL"
  ): SimResult = {
    val runDir = simBinary / os.up / os.up / "run" / hex.baseName
    os.remove.all(runDir)
    os.makeDir.all(runDir)
    os.copy(hex, runDir / "bram.hex")
    val start = System.nanoTime()
    val res = os.proc(
      simBinary,
      s"+timeout_ms=$timeoutMs",
      s"+expect=$expect",
      s"+fail=$fail"
    ).call(cwd = runDir, check = false, mergeErrIntoOut = true)
    val out = res.out.text()
    os.write(runDir / "sim.log", out)
    os.write(runDir / "walltime_s", f"${(System.nanoTime() - start) / 1e9}%.3f")
    SimResult(res.exitCode == 0 && out.contains("[tb] PASS"), out, runDir)
  }

  /** Run many BRAM images on one compiled simulator, `parallelism` at a
    * time, each in its own run directory. Results come back in input order.
    */
  def runMany(
      simBinary: os.Path,
      hexes: Seq[os.Path],
      parallelism: Int = Runtime.getRuntime.availableProcessors,
      timeoutMs: Int = 20,
      expect: String = "Hello world chip",
      fail: String = "TEST FAIL"
  ): Seq[(os.Path, SimResult)] = {
    import scala.concurrent._
    import scala.concurrent.duration.Duration
    val pool = java.util.concurrent.Executors.newFixedThreadPool(parallelism)
    implicit val ec: ExecutionContext = ExecutionContext.fromExecutor(pool)
    try {
      val futures = hexes.map { hex =>
        Future(hex -> runVerilatorSim(simBinary, hex, timeoutMs, expect, fail))
      }
      Await.result(Future.sequence(futures), Duration.Inf)
    } finally pool.shutdown()
  }

  /** Assemble a self-contained Vivado bundle in `build/vivado/`:
    * RTL, the BRAM image, FPGA-only Verilog, constraints and TCL scripts.
    * Copy that one directory to any Linux machine with Vivado and run
    * `vivado -mode batch -source build.tcl` inside it.
    */
  def prepareVivado(fpgaDir: os.Path, program: String): os.Path = {
    val hex = buildSoftware(fpgaDir, program)
    val bundle = fpgaDir / "build" / "vivado"
    os.remove.all(bundle)
    os.makeDir.all(bundle)
    EmitFpgaTop.emit(bundle / "rtl")
    // $readmemh("bram.hex") is relative; Vivado looks in the run directory,
    // so put the image there and next to the memory module.
    os.copy(hex, bundle / "bram.hex")
    os.copy(hex, bundle / "rtl" / "bram.hex")
    // FpgaMmcm.v, and every <name>_fpga.v, which build.tcl reads in place of
    // rtl/<name>.v or .sv.
    for (f <- (fpgaDir / "vsrc" / "FpgaMmcm.v") +: fpgaReplacements(fpgaDir))
      os.copy(f, bundle / f.last)
    for (f <- os.list(fpgaDir / "vivado"))
      os.copy(f, bundle / f.last)
    bundle
  }

  /** The whole Part 1 simulation flow: software -> RTL -> Verilator -> run. */
  def simulate(fpgaDir: os.Path, program: String, timeoutMs: Int = 20): SimResult = {
    val hex = buildSoftware(fpgaDir, program)
    val rtlDir = emitRtl(fpgaDir)
    val sim = buildVerilatorSim(fpgaDir, rtlDir)
    runVerilatorSim(sim, hex, timeoutMs)
  }
}

/** `./mill -i examples.fpga.runMain examples.fpga.PrepareVivado [program]` */
object PrepareVivado {
  def main(args: Array[String]): Unit = {
    val program = args.headOption.getOrElse("hello")
    val bundle = FpgaFlow.prepareVivado(FpgaFlow.defaultFpgaDir, program)
    println(s"Vivado bundle ready: $bundle")
    println(s"  cd $bundle && vivado -mode batch -source build.tcl")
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
