package examples.fpga

// steps for the fpga flow. output goes in examples/fpga/build/
object FpgaFlow {

  def defaultFpgaDir: os.Path = os.pwd / "examples" / "fpga"

  // build software/<program>.hex
  def buildSoftware(fpgaDir: os.Path, program: String): os.Path = {
    os.proc("make", "-C", fpgaDir / "software", s"$program.hex")
      .call(stdout = os.Inherit, stderr = os.Inherit)
    fpgaDir / "software" / s"$program.hex"
  }

  // write the rtl to build/rtl
  def emitRtl(fpgaDir: os.Path): os.Path = {
    val rtlDir = fpgaDir / "build" / "rtl"
    EmitFpgaTop.emit(rtlDir)
    rtlDir
  }

  // rtl files from filelist.f
  def rtlSources(rtlDir: os.Path): Seq[os.Path] =
    os.read
      .lines(rtlDir / "filelist.f")
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(l => rtlDir / os.RelPath(l.stripPrefix("./")))

  // vsrc/<name>_fpga.v files replace the generated ones
  def fpgaReplacements(fpgaDir: os.Path): Seq[os.Path] =
    os.list(fpgaDir / "vsrc").filter(_.last.endsWith("_fpga.v")).sorted

  // rtl files with the fpga replacements
  def fpgaSources(rtlDir: os.Path, fpgaDir: os.Path): Seq[os.Path] = {
    val replacements = fpgaReplacements(fpgaDir)
    val replaced = replacements.map(_.last.stripSuffix("_fpga.v")).toSet
    rtlSources(rtlDir).filterNot(f => replaced(f.baseName)) ++ replacements
  }

  // bind file that turns on the asserts (sim only)
  def assertionSources(rtlDir: os.Path): Seq[os.Path] =
    Seq(rtlDir / "verification" / "assert" / "layers-FpgaTop-Verification-Assert.sv")

  // build the testbench with verilator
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
    // cycles until the uart line
    def coreCycles: Option[Long] =
      """after (\d+) core cycles""".r.findFirstMatchIn(output).map(_.group(1).toLong)
  }

  // run one program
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

  // run many programs on one sim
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

  // puts everything vivado needs in build/vivado/
  def prepareVivado(fpgaDir: os.Path, program: String): os.Path = {
    val hex = buildSoftware(fpgaDir, program)
    val bundle = fpgaDir / "build" / "vivado"
    os.remove.all(bundle)
    os.makeDir.all(bundle)
    EmitFpgaTop.emit(bundle / "rtl")
    // vivado looks for bram.hex in the run folder
    os.copy(hex, bundle / "bram.hex")
    os.copy(hex, bundle / "rtl" / "bram.hex")
    // copy the mmcm and the _fpga.v files
    for (f <- (fpgaDir / "vsrc" / "FpgaMmcm.v") +: fpgaReplacements(fpgaDir))
      os.copy(f, bundle / f.last)
    for (f <- os.list(fpgaDir / "vivado"))
      os.copy(f, bundle / f.last)
    bundle
  }

  // whole sim flow: software, rtl, verilator, run
  def simulate(fpgaDir: os.Path, program: String, timeoutMs: Int = 20): SimResult = {
    val hex = buildSoftware(fpgaDir, program)
    val rtlDir = emitRtl(fpgaDir)
    val sim = buildVerilatorSim(fpgaDir, rtlDir)
    runVerilatorSim(sim, hex, timeoutMs)
  }
}

object PrepareVivado {
  def main(args: Array[String]): Unit = {
    val program = args.headOption.getOrElse("hello")
    val bundle = FpgaFlow.prepareVivado(FpgaFlow.defaultFpgaDir, program)
    println(s"Vivado bundle ready: $bundle")
    println(s"  cd $bundle && vivado -mode batch -source build.tcl")
  }
}

object SimulateFpgaTop {
  def main(args: Array[String]): Unit = {
    val program = args.headOption.getOrElse("hello")
    val result = FpgaFlow.simulate(FpgaFlow.defaultFpgaDir, program)
    print(result.output)
    println(s"Run directory: ${result.runDir}")
    if (!result.passed) sys.exit(1)
  }
}
