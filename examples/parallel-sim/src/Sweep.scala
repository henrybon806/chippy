package examples.parallelsim

import java.util.concurrent.Executors
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.concurrent.duration._
import scala.util.control.NonFatal

import circt.stage.ChiselStage
import os.Path

/** The simulator a sweep compiles its designs with. */
sealed trait Backend {
  def name: String
}

object Backend {

  /** Verilator 5 (needs `--timing`). `jobs` is the number of C++ compile jobs
    * per design, on top of the sweep's own design-level parallelism.
    * `dramsim2` is a DRAMSim2 source checkout (the repo's `DRAMSim2`
    * submodule). Only `fast` sweeps need it: their `SimDRAM` links against
    * DRAMSim2, which is compiled into the simulator from these sources. */
  case class Verilator(jobs: Int = 4, dramsim2: Option[Path] = None) extends Backend {
    def name = "verilator"
  }

  /** Synopsys VCS. `repoRoot` is the chippy checkout, which holds the
    * DRAMSim2 headers and the DRAMSim ini files the original VCS flow uses. */
  case class Vcs(repoRoot: Path) extends Backend {
    def name = "vcs"
  }
}

/** How a sweep runs.
  *
  * @param outDir             everything the sweep writes goes under here
  * @param backend            simulator to compile with
  * @param buildParallelism   designs compiled at once (simulator compiles
  *                           are memory-hungry: a few GB each for Rocket)
  * @param runParallelism     simulations run at once
  * @param runTimeout         wall-clock limit for one simulation
  * @param buildTimeout       wall-clock limit for compiling one design
  * @param fast               preload the binary with `+loadmem` instead of
  *                           writing it over TSI (much faster boot)
  * @param plusArgs           extra plusargs for every simulation
  * @param buildCache         if set, designs are built under
  *                           `buildCache/<design>-<key>` instead of `outDir`,
  *                           and reused by later sweeps when the key matches.
  *                           The key covers the design's parameters and the
  *                           backend options but not the harness or chippy
  *                           sources: clear the cache after changing those.
  * @param assertions         compile the Chisel verification layer (TileLink
  *                           monitors and other `assert`s). Off by default:
  *                           it slows simulation, and testchipip's TSI RAM
  *                           buffer monitor fires as soon as a binary loads
  */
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

/** Outcome of one (design, binary) simulation. */
sealed trait RunStatus { def name: String }
object RunStatus {
  case object Passed extends RunStatus { val name = "passed" }
  case object Failed extends RunStatus { val name = "failed" }
  case object TimedOut extends RunStatus { val name = "timeout" }
  case object BuildFailed extends RunStatus { val name = "build_failed" }
}

/** One row of the results table.
  *
  * @param cycles       SoC clock cycles from reset to the program's exit,
  *                     including loading the binary; `None` unless passed
  * @param buildSeconds time to elaborate and compile this design (shared by
  *                     every run of the design)
  * @param wallSeconds  time this simulation took
  * @param log          the simulation's log, or the build log if the build failed
  * @param buildStart   when this design's build started (Unix time, seconds)
  * @param runStart     when this simulation started (Unix time, seconds)
  * @param metrics      counters the program printed as `name = N` lines, such
  *                     as the `mcycle` and `minstret` of a benchmark's timed
  *                     region (riscv-tests' setStats format)
  */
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

/** Runs every (design point, binary) pair as an independent simulation.
  *
  * {{{
  * outDir/
  *   designs/<design>/rtl/            elaborated Verilog and C++ for the design
  *   designs/<design>/sim/            compiled simulator, build.sh, build.log
  *   runs/<design>__<binary>/         one directory per simulation:
  *     program.riscv -> <binary>        the binary this run loads
  *     simulation.log                   simulator stdout and stderr
  *   results.csv, results.json
  * }}}
  *
  * Each design is elaborated and compiled once; its simulator is then run from
  * every one of its run directories, and loads whatever `program.riscv` links
  * to there. Elaboration runs one design at a time, because Chisel
  * elaboration is not guaranteed to be thread-safe. Compiles run
  * `buildParallelism` at a time and simulations `runParallelism` at a time,
  * and a design's simulations start as soon as its own compile finishes.
  * A failed build or simulation is recorded and the rest of the sweep goes on.
  */
object Sweep {

  def run(designs: Seq[DesignPoint], binaries: Seq[Path], options: SweepOptions): Seq[RunResult] = {
    require(designs.nonEmpty, "no design points")
    require(binaries.nonEmpty, "no binaries")
    val dupDesigns = designs.groupBy(_.name).collect { case (n, ds) if ds.size > 1 => n }
    require(dupDesigns.isEmpty, s"design names must be unique: ${dupDesigns.mkString(", ")}")
    val dupBinaries = binaries.groupBy(binaryName).collect { case (n, bs) if bs.size > 1 => n }
    require(dupBinaries.isEmpty, s"binary names must be unique: ${dupBinaries.mkString(", ")}")
    binaries.foreach { b =>
      require(
        os.exists(b),
        s"$b does not exist. You may have to run `make` in examples/software/ to build it first"
      )
    }
    // A multi-chip design runs workload directories (one chip<i>.riscv per
    // chip), a single-chip one runs binaries, so a sweep can't mix them.
    val chipCounts = designs.map(_.chips).distinct
    require(chipCounts.size == 1, s"all designs in a sweep must have the same number of chips, got ${chipCounts.mkString(", ")}")
    val chips = chipCounts.head
    if (chips > 1) {
      require(!options.fast, "multi-chip designs need fast = false: +loadmem would load one binary into every chip")
      binaries.foreach { b =>
        (0 until chips).map(i => b / MultiChip.programFile(i)).foreach { f =>
          require(os.isFile(f), s"$f does not exist: a $chips-chip workload is a directory with chip0.riscv to chip${chips - 1}.riscv")
        }
      }
    }
    if (sys.env.get("RISCV").forall(_.isEmpty))
      throw new IllegalStateException(
        "$RISCV is not set; it must point at a spike/fesvr install (with include/ and lib/)"
      )

    val outDir = options.outDir
    // Verilator builds with GNU make, which refuses to run in a directory whose
    // path contains a space; VCS's file lists cannot quote one either.
    require(
      !outDir.toString.exists(_.isWhitespace),
      s"outDir must not contain whitespace (GNU make, used by Verilator, cannot build there): $outDir"
    )
    os.makeDir.all(outDir)

    val buildPool = Executors.newFixedThreadPool(options.buildParallelism)
    val runPool = Executors.newFixedThreadPool(options.runParallelism)
    val buildEc = ExecutionContext.fromExecutorService(buildPool)
    // Continuations and simulations run on the run pool; builds are submitted
    // to the build pool explicitly.
    implicit val runEc: ExecutionContext = ExecutionContext.fromExecutorService(runPool)

    val sweepStart = System.nanoTime()
    try {
      val perDesign: Seq[Future[Seq[RunResult]]] = designs.map { design =>
        Future { val t = now(); (t, build(design, options)) }(buildEc).flatMap { case (buildStart, built) =>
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

  /** File-name-safe name of a binary: its file name without `.riscv`. */
  def binaryName(binary: Path): String = binary.last.stripSuffix(".riscv")

  def designDir(outDir: Path, design: DesignPoint): Path = outDir / "designs" / design.name

  def runDir(outDir: Path, design: DesignPoint, binary: Path): Path =
    outDir / "runs" / s"${design.name}__${binaryName(binary)}"

  // Chisel elaboration is not guaranteed thread-safe: one design at a time.
  private val elaborationLock = new Object

  /** Build-cache key: everything about a design's simulator that a sweep's
    * options decide. */
  def buildKey(design: DesignPoint, options: SweepOptions): String = {
    val chips = if (design.chips == 1) "" else s"|chips=${design.chips}|link=${design.linkBits}"
    val spec = s"${design.cache}$chips|${options.backend}|fast=${options.fast}|assertions=${options.assertions}"
    java.security.MessageDigest
      .getInstance("SHA-256")
      .digest(spec.getBytes("UTF-8"))
      .take(6)
      .map(b => f"${b & 0xff}%02x")
      .mkString
  }

  /** Elaborate and compile one design. Right(simulator, seconds) on success,
    * Left(build log, seconds) on failure. */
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
      // The build script only uses paths relative to simDir, so the sweep
      // works from a checkout whose path contains spaces (simulator file
      // lists and CFLAGS cannot quote them).
      val rel = (p: Path) => p.relativeTo(simDir).toString
      // Verilator links SimDRAM (fast mode only) against DRAMSim2 compiled
      // from source; VCS links a prebuilt libdramsim instead.
      val dramsimSources = options.backend match {
        case Backend.Verilator(_, dramsim2) if options.fast =>
          val dir = dramsim2.getOrElse(
            throw new IllegalArgumentException("a fast Verilator sweep needs Backend.Verilator(dramsim2 = Some(<DRAMSim2 checkout>))")
          )
          os.symlink(simDir / "DRAMSim2", dir)
          os.list(dir).filter(p => p.ext == "cpp" && p.last != "TraceBasedSim.cpp").map(p => s"DRAMSim2/${p.last}")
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

  /** Run one binary on one compiled design, in its own directory. */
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
      // 129-159: killed by a signal (e.g. 139 = SIGSEGV)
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
            case l if l.trim.startsWith(SweepHarness.cyclesTag) =>
              l.trim.stripPrefix(SweepHarness.cyclesTag).trim.toLongOption
          }
          .flatten
        val ok = code == 0 &&
          text.contains(SweepHarness.successTag) &&
          !text.contains(SweepHarness.failedTag)
        if (ok) (RunStatus.Passed, cycles) else (RunStatus.Failed, None)
    }
    log(
      f"[${design.name}] ${binaryName(binary)}: ${status.name}" +
        cycles.map(c => s", $c cycles").getOrElse("") +
        metrics.get("mcycle").map(c => s", mcycle $c").getOrElse("") + f" ($wallSeconds%.1f s)"
    )
    RunResult(design, binary, status, cycles, buildSeconds, wallSeconds, simLog, metrics, runStart = runStart)
  }

  private def log(msg: String): Unit = synchronized { println(s"[sweep] $msg") }

  private def now(): Double = System.currentTimeMillis() / 1000.0

  /** A `name = N` line, as riscv-tests' setStats prints counters. */
  private val MetricLine = """^\s*([A-Za-z_][A-Za-z0-9_]*) = (\d+)\s*$""".r

  /** Suite of a binary: the name of the directory it is in. */
  def suiteName(binary: Path): String = (binary / os.up).last

  // ---------------------------------------------------------------------------
  // Results
  // ---------------------------------------------------------------------------

  private def metricNames(results: Seq[RunResult]): Seq[String] =
    results.flatMap(_.metrics.keys).distinct.sorted

  private def rowColumns(r: RunResult, metrics: Seq[String]): Seq[(String, String)] =
    Seq("design" -> r.design.name) ++
      r.design.columns ++
      Seq(
        "suite" -> suiteName(r.binary),
        "binary" -> binaryName(r.binary),
        "status" -> r.status.name,
        "cycles" -> r.cycles.map(_.toString).getOrElse("")
      ) ++
      metrics.map(m => m -> r.metrics.get(m).map(_.toString).getOrElse("")) ++
      Seq(
        "build_seconds" -> f"${r.buildSeconds}%.2f",
        "wall_seconds" -> f"${r.wallSeconds}%.2f",
        "build_start" -> f"${r.buildStart}%.3f",
        "run_start" -> f"${r.runStart}%.3f",
        "log" -> r.log.toString
      )

  def writeCsv(path: Path, results: Seq[RunResult]): Unit = {
    def quote(s: String) =
      if (s.exists(c => c == ',' || c == '"' || c == '\n')) "\"" + s.replace("\"", "\"\"") + "\"" else s
    val metrics = metricNames(results)
    val header = rowColumns(results.head, metrics).map(_._1)
    val rows = results.map(r => rowColumns(r, metrics).map(c => quote(c._2)).mkString(","))
    os.write.over(path, (header.mkString(",") +: rows).mkString("", "\n", "\n"), createFolders = true)
  }

  private def jsonString(s: String): String = {
    val sb = new StringBuilder("\"")
    s.foreach {
      case '"'          => sb ++= "\\\""
      case '\\'         => sb ++= "\\\\"
      case '\n'         => sb ++= "\\n"
      case '\r'         => sb ++= "\\r"
      case '\t'         => sb ++= "\\t"
      case c if c < ' ' => sb ++= f"\\u${c.toInt}%04x"
      case c            => sb += c
    }
    sb += '"'
    sb.toString
  }

  def writeJson(path: Path, results: Seq[RunResult], options: SweepOptions, sweepSeconds: Double): Unit = {
    // Numeric columns are written as numbers, everything else as strings.
    val metrics = metricNames(results)
    val numeric = Set(
      "l1i_sets", "l1i_ways", "l1i_kb", "l1d_sets", "l1d_ways", "l1d_kb",
      "l2_kb", "l2_ways", "cycles", "build_seconds", "wall_seconds", "build_start", "run_start"
    ) ++ metrics
    def value(k: String, v: String) =
      if (numeric(k)) (if (v.isEmpty) "null" else v) else jsonString(v)
    val rows = results.map { r =>
      rowColumns(r, metrics).map { case (k, v) => s"${jsonString(k)}: ${value(k, v)}" }.mkString("    {", ", ", "}")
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

/** Build scripts and run arguments for each backend. The scripts are the
  * ones the `sky130-chip` (Verilator) and `rocket-config` (VCS) examples use,
  * split so that compiling and running are separate steps.
  *
  * The verification layer is controlled by which files are compiled (see
  * [[sourceFiles]]), not by defines. The original scripts pass `+define+layer$Verification$Assert$Temporal` inside
  * an unquoted bash string, so bash expands it to `+define+layer` and the
  * defines have no effect; they are left out here. With the layer compiled
  * in, the TileLink monitor on testchipip's TSI RAM buffer fires ("'A'
  * channel carries PutPartial type which is unexpected") as soon as the
  * binary loads, which is an upstream issue rather than anything specific to
  * a sweep. */
object SimScripts {

  /** Source files of an elaborated design. Without `assertions`, the
    * verification layer (`verification/`, bound in by `layers-*.sv`) is left
    * out, which disables it. */
  def sourceFiles(
      sourceDir: Path,
      assertions: Boolean,
      extensions: Seq[String] = Seq(".v", ".sv", ".cc", ".vams")
  ): Seq[Path] =
    os.walk(sourceDir)
      .filter(os.isFile)
      .filter(p => extensions.exists(p.last.endsWith))
      .filter { p =>
        val rel = p.relativeTo(sourceDir)
        assertions || !(rel.segments.headOption.contains("verification") || p.last.startsWith("layers-"))
      }

  /** Write the script that compiles a design's simulator to `simDir/simulation`.
    *
    * @param incDirs include directories, relative to `simDir`. The simulators
    *                compile their C++ from a subdirectory of `simDir`, so each
    *                is passed to the C++ compiler relative to both.
    */
  def writeBuildScript(path: Path, backend: Backend, simDir: Path, incDirs: Seq[String]): Unit = {
    val cIncludes = incDirs.flatMap(d => Seq(s" -I$d", s" -I../$d")).mkString("")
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
           |  --max-num-width 1048576 \\${incDirs.map(d => s"\n  +incdir+$d \\").mkString("")}
           |  --vpi \\
           |  +define+VERILATOR \\
           |  -Wno-fatal \\
           |  -CFLAGS "$$CXXFLAGS -O3 -DVERILATOR -I$$RISCV/include$cIncludes" \\
           |  -LDFLAGS "$$LDFLAGS -L$$RISCV/lib -Wl,-rpath,$$RISCV/lib -lriscv -lfesvr" \\
           |  -F ${sourceList}
           |""".stripMargin
      case Backend.Vcs(repoRoot) =>
        // Link DRAMSim2 into simDir so its headers have a relative path too.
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
           |  -top SimTop \\${incDirs.map(d => s"\n  +incdir+$d \\").mkString("")}
           |  +define+VCS +define+FSDB +define+RANDOMIZE_MEM_INIT +define+RANDOMIZE_REG_INIT +define+RANDOMIZE_GARBAGE_ASSIGN +define+RANDOMIZE_INVALID_ASSIGN \\
           |  -o simulation -Mdir=vcs-sources
           |""".stripMargin
    }
    os.write.over(path, "#!/bin/bash\nset -ex -o pipefail\n" + body, createFolders = true)
    path.toIO.setExecutable(true)
  }

  /** Arguments for the compiled simulator, which runs in the run directory. */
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
