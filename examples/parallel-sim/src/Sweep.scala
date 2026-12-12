package examples.parallelsim

import java.util.concurrent.Executors
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._
import scala.util.control.NonFatal

import circt.stage.ChiselStage
import os.Path

// which simulator to use
sealed trait Backend {
  def name: String
}

object Backend {

  // verilator. dramsim2 is only needed for fast mode
  case class Verilator(jobs: Int = 4, dramsim2: Option[Path] = None) extends Backend {
    def name = "verilator"
  }

  // vcs
  case class Vcs(repoRoot: Path) extends Backend {
    def name = "vcs"
  }
}

// settings for a sweep
case class SweepOptions(
    outDir: Path,
    backend: Backend = Backend.Verilator(),
    buildParallelism: Int = math.max(1, Runtime.getRuntime.availableProcessors / 4),
    runParallelism: Int = math.max(1, Runtime.getRuntime.availableProcessors / 2),
    runTimeout: FiniteDuration = 30.minutes,
    buildTimeout: FiniteDuration = 2.hours,
    fast: Boolean = false,
    plusArgs: Seq[String] = Seq.empty,
    buildCache: Option[Path] = None,
    assertions: Boolean = false
) {
  require(buildParallelism > 0 && runParallelism > 0, "parallelism must be positive")
}

// result of one run
sealed trait RunStatus { def name: String }
object RunStatus {
  case object Passed extends RunStatus { val name = "passed" }
  case object Failed extends RunStatus { val name = "failed" }
  case object TimedOut extends RunStatus { val name = "timeout" }
  case object BuildFailed extends RunStatus { val name = "build_failed" }
}

// one row of the results table
case class RunResult(
    design: DesignPoint,
    binary: Path,
    status: RunStatus,
    cycles: Option[Long],
    buildSeconds: Double,
    wallSeconds: Double,
    log: Path,
    metrics: Map[String, Long] = Map.empty,
    buildStart: Double = 0.0,
    runStart: Double = 0.0
) {
  def passed: Boolean = status == RunStatus.Passed
}

// runs every design with every binary, each in its own folder
object Sweep {

  def run(designs: Seq[DesignPoint], binaries: Seq[Path], options: SweepOptions): Seq[RunResult] = {
    require(designs.nonEmpty, "no design points")
    require(binaries.nonEmpty, "no binaries")
    val dupDesigns = designs.groupBy(_.name).collect { case (n, ds) if ds.size > 1 => n }
    require(dupDesigns.isEmpty, s"design names must be unique: ${dupDesigns.mkString(", ")}")
    val dupBinaries = binaries.groupBy(binaryName).collect { case (name, copies) if copies.size > 1 => name }
    require(dupBinaries.isEmpty, s"binary names must be unique: ${dupBinaries.mkString(", ")}")
    binaries.foreach { binary =>
      require(
        os.exists(binary),
        s"$binary does not exist. You may have to run `make` in examples/software/ to build it first"
      )
    }
    // multi chip designs take folders not binaries so dont mix them
    val chipCounts = designs.map(_.chips).distinct
    require(chipCounts.size == 1, s"all designs in a sweep must have the same number of chips, got ${chipCounts.mkString(", ")}")
    val chips = chipCounts.head
    if (chips > 1) {
      require(!options.fast, "multi-chip designs need fast = false: +loadmem would load one binary into every chip")
      binaries.foreach { folder =>
        (0 until chips).map(i => folder / MultiChip.programFile(i)).foreach { file =>
          require(os.isFile(file), s"$file does not exist: a $chips-chip workload is a directory with chip0.riscv to chip${chips - 1}.riscv")
        }
      }
    }
    if (sys.env.get("RISCV").forall(_.isEmpty))
      throw new IllegalStateException(
        "$RISCV is not set; it must point at a spike/fesvr install (with include/ and lib/)"
      )

    val outDir = options.outDir
    // make breaks on paths with spaces
    require(
      !outDir.toString.exists(_.isWhitespace),
      s"outDir must not contain whitespace (GNU make, used by Verilator, cannot build there): $outDir"
    )
    os.makeDir.all(outDir)

    val buildPool = Executors.newFixedThreadPool(options.buildParallelism)
    val runPool = Executors.newFixedThreadPool(options.runParallelism)
    val buildEc = ExecutionContext.fromExecutorService(buildPool)
    // runs go on the run pool, builds on the build pool
    implicit val runEc: ExecutionContext = ExecutionContext.fromExecutorService(runPool)

    val sweepStart = System.nanoTime()
    try {
      val perDesign: Seq[Future[Seq[RunResult]]] = designs.map { design =>
        Future { val startTime = now(); (startTime, build(design, options)) }(buildEc).flatMap { case (buildStart, built) =>
          val runs = binaries.map { binary =>
            built match {
              case Right((sim, buildSeconds)) =>
                Future(simulate(design, sim, binary, buildSeconds, options).copy(buildStart = buildStart))
              case Left((buildLog, buildSeconds)) =>
                Future.successful(
                  RunResult(design, binary, RunStatus.BuildFailed, None, buildSeconds, 0.0, buildLog, buildStart = buildStart)
                )
            }
          }
          Future.sequence(runs)
        }
      }
      val results =
        Await.result(Future.sequence(perDesign), Duration.Inf).flatten
      val sweepSeconds = (System.nanoTime() - sweepStart) / 1e9

      writeCsv(outDir / "results.csv", results)
      writeJson(outDir / "results.json", results, options, sweepSeconds)
      println(summary(results, sweepSeconds, outDir))
      results
    } finally {
      buildPool.shutdownNow()
      runPool.shutdownNow()
    }
  }

  // binary file name without .riscv
  def binaryName(binary: Path): String = binary.last.stripSuffix(".riscv")

  def designDir(outDir: Path, design: DesignPoint): Path = outDir / "designs" / design.name

  def runDir(outDir: Path, design: DesignPoint, binary: Path): Path =
    outDir / "runs" / s"${design.name}__${binaryName(binary)}"

  // chisel isnt thread safe so elaborate one at a time
  private val elaborationLock = new Object

  // hash of the design settings for the build cache
  def buildKey(design: DesignPoint, options: SweepOptions): String = {
    val chips = if (design.chips == 1) "" else s"|chips=${design.chips}|link=${design.linkBits}"
    val spec = s"${design.cache}$chips|${options.backend}|fast=${options.fast}|assertions=${options.assertions}"
    java.security.MessageDigest
      .getInstance("SHA-256")
      .digest(spec.getBytes("UTF-8"))
      .take(6)
      .map(byte => f"${byte & 0xff}%02x")
      .mkString
  }

  // elaborate and compile one design
  private def build(design: DesignPoint, options: SweepOptions): Either[(Path, Double), (Path, Double)] = {
    val start = System.nanoTime()
    def elapsed = (System.nanoTime() - start) / 1e9
    val dir = options.buildCache match {
      case Some(cache) => cache / s"${design.name}-${buildKey(design, options)}"
      case None        => designDir(options.outDir, design)
    }
    val rtlDir = dir / "rtl"
    val simDir = dir / "sim"
    val buildLog = simDir / "build.log"
    if (options.buildCache.isDefined && os.exists(simDir / "simulation")) {
      log(s"[${design.name}] reusing $simDir")
      return Right((simDir / "simulation", 0.0))
    }
    os.remove.all(dir)
    os.makeDir.all(rtlDir)
    os.makeDir.all(simDir)

    try {
      log(s"[${design.name}] elaborating")
      elaborationLock.synchronized {
        ChiselStage.emitSystemVerilogFile(
          design.simTop(options.fast),
          args = Array("--target-dir", rtlDir.toString)
        )
      }

      val sources = SimScripts.sourceFiles(rtlDir, options.assertions)
      // use relative paths so spaces in the path dont break the build
      val rel = (path: Path) => path.relativeTo(simDir).toString
      // dramsim2 only needed in fast mode
      val dramsimSources = options.backend match {
        case Backend.Verilator(_, dramsim2) if options.fast =>
          val dir = dramsim2.getOrElse(
            throw new IllegalArgumentException("a fast Verilator sweep needs Backend.Verilator(dramsim2 = Some(<DRAMSim2 checkout>))")
          )
          os.symlink(simDir / "DRAMSim2", dir)
          os.list(dir).filter(file => file.ext == "cpp" && file.last != "TraceBasedSim.cpp").map(file => s"DRAMSim2/${file.last}")
        case _ => Nil
      }
      os.write.over(simDir / "sourceFiles.F", (sources.map(rel) ++ dramsimSources).mkString("\n"))
      val incDirs = (os.walk(rtlDir).filter(os.isDir) :+ rtlDir).map(rel)
      val script = simDir / "build.sh"
      SimScripts.writeBuildScript(script, options.backend, simDir, incDirs ++ (if (dramsimSources.nonEmpty) Seq("DRAMSim2") else Nil))

      log(s"[${design.name}] compiling with ${options.backend.name}")
      val res = os
        .proc("/bin/bash", script)
        .call(
          cwd = simDir,
          stdout = buildLog,
          mergeErrIntoOut = true,
          check = false,
          timeout = options.buildTimeout.toMillis
        )
      val sim = simDir / "simulation"
      if (res.exitCode == 0 && os.exists(sim)) {
        log(f"[${design.name}] built in $elapsed%.0f s")
        Right((sim, elapsed))
      } else {
        log(s"[${design.name}] BUILD FAILED (exit ${res.exitCode}), see $buildLog")
        Left((buildLog, elapsed))
      }
    } catch {
      case NonFatal(e) =>
        os.write.append(buildLog, s"\n${e.toString}\n${e.getStackTrace.mkString("\n")}\n", createFolders = true)
        log(s"[${design.name}] BUILD FAILED: $e, see $buildLog")
        Left((buildLog, elapsed))
    }
  }

  // run one binary on one design
  private def simulate(
      design: DesignPoint,
      sim: Path,
      binary: Path,
      buildSeconds: Double,
      options: SweepOptions
  ): RunResult = {
    val dir = runDir(options.outDir, design, binary)
    val simLog = dir / "simulation.log"
    os.remove.all(dir)
    os.makeDir.all(dir)
    if (design.chips == 1) os.symlink(dir / SweepHarness.programFile, binary)
    else (0 until design.chips).foreach(i => os.symlink(dir / MultiChip.programFile(i), binary / MultiChip.programFile(i)))

    val args = SimScripts.runArgs(options.backend, options.fast) ++ options.plusArgs
    val runStart = now()
    val start = System.nanoTime()
    val exitCode =
      try {
        Some(
          os.proc(sim, args)
            .call(
              cwd = dir,
              stdout = simLog,
              mergeErrIntoOut = true,
              check = false,
              timeout = options.runTimeout.toMillis
            )
            .exitCode
        )
      } catch {
        case NonFatal(e) =>
          os.write.append(simLog, s"\nsweep: ${e.toString}\n")
          None
      }
    val wallSeconds = (System.nanoTime() - start) / 1e9
    exitCode.filter(_ != 0).foreach { code =>
      // codes over 128 mean it was killed by a signal
      val signal = if (code > 128 && code < 160) s" (signal ${code - 128})" else ""
      os.write.append(simLog, s"\nsweep: simulator exited with code $code$signal\n")
    }

    val timedOut = exitCode.isEmpty || wallSeconds >= options.runTimeout.toSeconds
    val text = if (os.exists(simLog)) os.read(simLog) else ""
    val metrics = text.linesIterator.flatMap {
      case Sweep.MetricLine(name, value) => value.toLongOption.map(name -> _)
      case _                             => None
    }.toMap
    val (status, cycles) = exitCode match {
      case _ if timedOut => (RunStatus.TimedOut, None)
      case None          => (RunStatus.Failed, None)
      case Some(code) =>
        val cycles = text.linesIterator
          .collectFirst {
            case line if line.trim.startsWith(SweepHarness.cyclesTag) =>
              line.trim.stripPrefix(SweepHarness.cyclesTag).trim.toLongOption
          }
          .flatten
        val passed = code == 0 &&
          text.contains(SweepHarness.successTag) &&
          !text.contains(SweepHarness.failedTag)
        if (passed) (RunStatus.Passed, cycles) else (RunStatus.Failed, None)
    }
    log(
      f"[${design.name}] ${binaryName(binary)}: ${status.name}" +
        cycles.map(count => s", $count cycles").getOrElse("") +
        metrics.get("mcycle").map(count => s", mcycle $count").getOrElse("") + f" ($wallSeconds%.1f s)"
    )
    RunResult(design, binary, status, cycles, buildSeconds, wallSeconds, simLog, metrics, runStart = runStart)
  }

  private def log(msg: String): Unit = synchronized { println(s"[sweep] $msg") }

  private def now(): Double = System.currentTimeMillis() / 1000.0

  // parses lines like "mcycle = 123"
  private val MetricLine = """^\s*([A-Za-z_][A-Za-z0-9_]*) = (\d+)\s*$""".r

  // suite name is the folder the binary is in
  def suiteName(binary: Path): String = (binary / os.up).last

  // results

  private def metricNames(results: Seq[RunResult]): Seq[String] =
    results.flatMap(_.metrics.keys).distinct.sorted

  private def rowColumns(result: RunResult, metrics: Seq[String]): Seq[(String, String)] =
    Seq("design" -> result.design.name) ++
      result.design.columns ++
      Seq(
        "suite" -> suiteName(result.binary),
        "binary" -> binaryName(result.binary),
        "status" -> result.status.name,
        "cycles" -> result.cycles.map(_.toString).getOrElse("")
      ) ++
      metrics.map(metric => metric -> result.metrics.get(metric).map(_.toString).getOrElse("")) ++
      Seq(
        "build_seconds" -> f"${result.buildSeconds}%.2f",
        "wall_seconds" -> f"${result.wallSeconds}%.2f",
        "build_start" -> f"${result.buildStart}%.3f",
        "run_start" -> f"${result.runStart}%.3f",
        "log" -> result.log.toString
      )

  def writeCsv(path: Path, results: Seq[RunResult]): Unit = {
    def quote(s: String) =
      if (s.exists(char => char == ',' || char == '"' || char == '\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s
    val metrics = metricNames(results)
    val header = rowColumns(results.head, metrics).map(_._1)
    val rows = results.map(result => rowColumns(result, metrics).map(column => quote(column._2)).mkString(","))
    os.write.over(path, (header.mkString(",") +: rows).mkString("", "\n", "\n"), createFolders = true)
  }

  private def jsonString(s: String): String = {
    val builder = new StringBuilder("\"")
    s.foreach {
      case '"'          => builder ++= "\\\""
      case '\\'         => builder ++= "\\\\"
      case '\n'         => builder ++= "\\n"
      case '\r'         => builder ++= "\\r"
      case '\t'         => builder ++= "\\t"
      case char if char < ' ' => builder ++= f"\\u${char.toInt}%04x"
      case char         => builder += char
    }
    builder += '"'
    builder.toString
  }

  def writeJson(path: Path, results: Seq[RunResult], options: SweepOptions, sweepSeconds: Double): Unit = {
    // numbers stay numbers, rest are strings
    val metrics = metricNames(results)
    val numeric = Set(
      "l1i_sets", "l1i_ways", "l1i_kb", "l1d_sets", "l1d_ways", "l1d_kb",
      "l2_kb", "l2_ways", "cycles", "build_seconds", "wall_seconds", "build_start", "run_start"
    ) ++ metrics
    def jsonValue(key: String, value: String) =
      if (numeric(key)) (if (value.isEmpty) "null" else value) else jsonString(value)
    val rows = results.map { result =>
      rowColumns(result, metrics).map { case (key, value) => s"${jsonString(key)}: ${jsonValue(key, value)}" }.mkString("    {", ", ", "}")
    }
    val json =
      s"""{
         |  "backend": ${jsonString(options.backend.name)},
         |  "build_parallelism": ${options.buildParallelism},
         |  "run_parallelism": ${options.runParallelism},
         |  "fast": ${options.fast},
         |  "sweep_seconds": ${f"$sweepSeconds%.2f"},
         |  "results": [
         |${rows.mkString(",\n")}
         |  ]
         |}
         |""".stripMargin
    os.write.over(path, json, createFolders = true)
  }

  def summary(results: Seq[RunResult], sweepSeconds: Double, outDir: Path): String = {
    val passed = results.count(_.passed)
    val table = results.map { r =>
      f"  ${r.design.name}%-16s ${binaryName(r.binary)}%-16s ${r.status.name}%-12s ${r.cycles.map(_.toString).getOrElse("-")}%12s ${r.wallSeconds}%8.1f s"
    }
    (Seq(
      f"[sweep] $passed/${results.size} passed in $sweepSeconds%.0f s",
      f"  ${"design"}%-16s ${"binary"}%-16s ${"status"}%-12s ${"cycles"}%12s ${"wall"}%10s"
    ) ++ table ++ Seq(s"[sweep] results: ${outDir / "results.csv"}, ${outDir / "results.json"}"))
      .mkString("\n")
  }
}

// build and run scripts for verilator and vcs
object SimScripts {

  // rtl files for a design. leaves out the assert files unless asked
  def sourceFiles(
      sourceDir: Path,
      assertions: Boolean,
      extensions: Seq[String] = Seq(".v", ".sv", ".cc", ".vams")
  ): Seq[Path] =
    os.walk(sourceDir)
      .filter(os.isFile)
      .filter(file => extensions.exists(file.last.endsWith))
      .filter { p =>
        val rel = p.relativeTo(sourceDir)
        assertions || !(rel.segments.headOption.contains("verification") || p.last.startsWith("layers-"))
      }

  // writes the script that compiles the simulator
  def writeBuildScript(path: Path, backend: Backend, simDir: Path, incDirs: Seq[String]): Unit = {
    val cIncludes = incDirs.flatMap(incDir => Seq(s" -I$incDir", s" -I../$incDir")).mkString("")
    val sourceList = "sourceFiles.F"
    val body = backend match {
      case Backend.Verilator(jobs, _) =>
        s"""verilator \\
           |  --cc \\
           |  --exe \\
           |  --build \\
           |  -j $jobs \\
           |  --main \\
           |  -o ../simulation \\
           |  --top-module SimTop \\
           |  --Mdir verilated-sources \\
           |  --assert \\
           |  --timing \\
           |  --timescale 1ns/10ps \\
           |  --max-num-width 1048576 \\${incDirs.map(incDir => s"\n  +incdir+$incDir \\").mkString("")}
           |  --vpi \\
           |  +define+VERILATOR \\
           |  -Wno-fatal \\
           |  -CFLAGS "$$CXXFLAGS -O3 -DVERILATOR -I$$RISCV/include$cIncludes" \\
           |  -LDFLAGS "$$LDFLAGS -L$$RISCV/lib -Wl,-rpath,$$RISCV/lib -lriscv -lfesvr" \\
           |  -F ${sourceList}
           |""".stripMargin
      case Backend.Vcs(repoRoot) =>
        // link dramsim2 here so paths stay relative
        os.remove(simDir / "DRAMSim2", checkExists = false)
        os.symlink(simDir / "DRAMSim2", repoRoot / "DRAMSim2")
        s"""vcs \\
           |  -full64 \\
           |  -CFLAGS "$$CXXFLAGS -O3 -std=c++17 -I$$RISCV/include -IDRAMSim2 -I../DRAMSim2$cIncludes" \\
           |  -LDFLAGS "$$LDFLAGS -L$$RISCV/lib -Wl,-rpath,$$RISCV/lib" \\
           |  -lriscv -lfesvr -ldramsim \\
           |  -notice -line +lint=all,noVCDE,noONGS,noUI -error=PCWM-L -error=noZMMCM \\
           |  -timescale=1ns/10ps -quiet -q +rad +vcs+lic+wait +vc+list \\
           |  -f ${sourceList} -sverilog +systemverilogext+.sv+.svi+.svh+.svt -assert svaext +libext+.sv +v2k +verilog2001ext+.v95+.vt+.vp +libext+.v \\
           |  -debug_pp \\
           |  -top SimTop \\${incDirs.map(incDir => s"\n  +incdir+$incDir \\").mkString("")}
           |  +define+VCS +define+FSDB +define+RANDOMIZE_MEM_INIT +define+RANDOMIZE_REG_INIT +define+RANDOMIZE_GARBAGE_ASSIGN +define+RANDOMIZE_INVALID_ASSIGN \\
           |  -o simulation -Mdir=vcs-sources
           |""".stripMargin
    }
    os.write.over(path, "#!/bin/bash\nset -ex -o pipefail\n" + body, createFolders = true)
    path.toIO.setExecutable(true)
  }

  // args for the simulator
  def runArgs(backend: Backend, fast: Boolean): Seq[String] = {
    val loadmem = if (fast) Seq(s"+loadmem=${SweepHarness.programFile}") else Nil
    backend match {
      case Backend.Verilator(_, _) => loadmem
      case Backend.Vcs(repoRoot) =>
        Seq(
          "+permissive",
          "+dramsim",
          s"+dramsim_ini_dir=${repoRoot / "testchipip" / "src" / "main" / "resources" / "dramsim2_ini"}"
        ) ++ loadmem ++ Seq("+permissive-off", "placeholder-binary")
    }
  }
}
