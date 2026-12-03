package examples.fpga

/** Part 2 benchmark drivers. Results go to `examples/fpga/build/results/`.
  *
  * {{{
  * ./mill -i examples.fpga.runMain examples.fpga.RunRiscvTests [filter]
  * }}}
  */
object FpgaBench {
  def resultsDir(fpgaDir: os.Path): os.Path = fpgaDir / "build" / "results"

  /** Emit RTL and build the Verilator testbench once. */
  def buildSim(fpgaDir: os.Path): os.Path =
    FpgaFlow.buildVerilatorSim(fpgaDir, FpgaFlow.emitRtl(fpgaDir))

  def writeCsv(path: os.Path, header: Seq[String], rows: Seq[Seq[Any]]): Unit = {
    os.makeDir.all(path / os.up)
    os.write.over(
      path,
      (header +: rows.map(_.map(_.toString))).map(_.mkString(",")).mkString("", "\n", "\n")
    )
  }
}

/** Build and run riscv-tests on FpgaTop; print and save a pass/fail table. */
object RunRiscvTests {

  /** Tests that are expected to fail on this core, and why. They are still
    * run and reported (as XFAIL); the run only fails if one of them starts
    * passing or any other test does not pass.
    */
  val expectedFailures: Map[String, String] = Map(
    "rv64ui-p-ma_data" ->
      ("Rocket traps on misaligned loads/stores (allowed by the ISA spec); " +
        "the bare -p- environment has no trap handler to emulate them, so " +
        "the test reports an unexpected exception (TESTNUM 1337 = 0x539)")
  )

  def main(args: Array[String]): Unit = {
    val fpgaDir = FpgaFlow.defaultFpgaDir
    val filter = args.headOption.getOrElse("")
    val testsDir = fpgaDir / "software" / "riscv-tests"
    os.proc("make", "-C", testsDir, "-j", Runtime.getRuntime.availableProcessors.toString, "all")
      .call(stdout = os.Inherit, stderr = os.Inherit)
    val hexes = os
      .list(fpgaDir / "build" / "riscv-tests")
      .filter(_.ext == "hex")
      .filter(_.baseName.contains(filter))
      .sortBy(_.baseName)

    val sim = FpgaBench.buildSim(fpgaDir)
    val results = FpgaFlow.runMany(sim, hexes, timeoutMs = 5, expect = "TEST PASS")

    val rows = results.map { case (hex, r) =>
      val name = hex.baseName
      val failLine = r.output.linesIterator
        .find(_.startsWith("[uart] TEST FAIL"))
        .map(_.stripPrefix("[uart] "))
      val status = (r.passed, failLine, expectedFailures.contains(name)) match {
        case (true, _, false)    => "PASS"
        case (true, _, true)     => "XPASS" // expected to fail but passed
        case (false, Some(_), true) => "XFAIL"
        case (false, Some(_), false) => "FAIL"
        case (false, None, _)    => "TIMEOUT"
      }
      val detail = (failLine.toSeq ++ expectedFailures.get(name)).mkString(": ")
      Seq(name, status, r.coreCycles.getOrElse(""), "\"" + detail + "\"")
    }
    val csv = FpgaBench.resultsDir(fpgaDir) / "riscv-tests.csv"
    FpgaBench.writeCsv(csv, Seq("test", "status", "core_cycles", "detail"), rows)

    rows.foreach(r => println(f"${r(0)}%-28s ${r(1)}%-8s ${r(2)}%10s"))
    val counts = rows.groupBy(_(1)).map { case (k, v) => s"$k=${v.size}" }.toSeq.sorted
    println(s"\n${rows.size} tests: ${counts.mkString(", ")}. Results: $csv")
    val bad = rows.filterNot(r => r(1) == "PASS" || r(1) == "XFAIL")
    if (bad.nonEmpty) {
      println("Unexpected: " + bad.map(r => s"${r(0)} (${r(1)})").mkString(", "))
      sys.exit(1)
    }
  }
}
