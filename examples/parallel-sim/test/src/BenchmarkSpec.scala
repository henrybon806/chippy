package examples.parallelsim

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

import scala.concurrent.duration._
import org.scalatest.funspec.AnyFunSpec
import os.Path

// part 2 benchmark tests. run software/benchmarks.sh first
class BenchmarkSpec extends AnyFunSpec {
  import SpecPaths._

  private def env(name: String): Option[String] = sys.env.get(name).filter(_.nonEmpty)
  private def envInt(name: String): Option[Int] = env(name).flatMap(_.toIntOption)

  private val cacheRoot = os.home / ".cache" / "chippy-parallel-sim"
  private val benchDir = env("PARSIM_BENCH_DIR").map(os.Path(_)).getOrElse(cacheRoot / "bench")
  private val part2Dir = env("PARSIM_PART2_DIR").map(os.Path(_)).getOrElse(cacheRoot / "part2")
  private def stamp = LocalDateTime.now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))

  private def options(name: String) = SweepOptions(
    outDir = part2Dir / s"$name-$stamp",
    backend = Backend.Verilator(jobs = envInt("PARSIM_VERILATOR_JOBS").getOrElse(4), dramsim2 = Some(repoRoot / "DRAMSim2")),
    buildParallelism = envInt("PARSIM_BUILD_JOBS").getOrElse(2),
    runParallelism = envInt("PARSIM_RUN_JOBS").getOrElse(10),
    runTimeout = 60.minutes,
    fast = true,
    buildCache = Some(part2Dir / "builds")
  )

  private def binaries(suite: String): Seq[Path] = {
    val dir = benchDir / suite
    assume(os.exists(dir), s"$dir is missing: run examples/parallel-sim/software/benchmarks.sh")
    os.list(dir).filter(_.ext == "riscv").sorted
  }

  private def designs: Seq[DesignPoint] = env("PARSIM_DESIGNS") match {
    case Some(list) =>
      val names = list.split(",").map(_.trim).toSet
      PerfSweep.designs.filter(design => names(design.name))
    case None => PerfSweep.designs
  }

  // mm prints its cycles differently
  private val noCounters = Set("mm")

  // instruction count from spike, to check against
  private def spikeMinstret(binary: Path): Long = {
    val spike = env("SPIKE").orElse(env("RISCV").map(_ + "/bin/spike")).getOrElse("spike")
    val spikeOutput = os.proc(spike, "--isa=rv64gc", binary).call(check = false, mergeErrIntoOut = true, timeout = 5.minutes.toMillis).out.text()
    """(?m)^minstret = (\d+)\s*$""".r.findFirstMatchIn(spikeOutput).map(_.group(1).toLong)
      .getOrElse(fail(s"spike printed no minstret for $binary:\n$spikeOutput"))
  }

  private def failures(results: Seq[RunResult]) =
    results.filterNot(_.passed).map(result => s"${result.design.name}/${Sweep.binaryName(result.binary)}: ${result.status.name} (${result.log})")

  describe("Part 2") {
    it("passes the riscv-tests ISA tests on every design") {
      val results = Sweep.run(designs, binaries("isa"), options("isa"))
      // rocket traps on misaligned loads so this one always fails
      val expectedFailures = Set("rv64ui-p-ma_data")
      val (xfail, unexpected) = results.filter(_.status != RunStatus.Passed)
        .partition(result => expectedFailures(Sweep.binaryName(result.binary)))
      assert(unexpected.isEmpty, failures(unexpected).mkString("\n"))
      val unexpectedPasses = results.filter(result => expectedFailures(Sweep.binaryName(result.binary)) && result.status == RunStatus.Passed)
      assert(unexpectedPasses.isEmpty, s"expected failures now pass: ${unexpectedPasses.map(result => s"${result.design.name}/${Sweep.binaryName(result.binary)}").mkString(", ")}")
      println(s"[isa] ${results.count(_.status == RunStatus.Passed)} passed, ${xfail.size} expected failures (${expectedFailures.mkString(", ")})")
    }

    it("runs riscv-tests and Embench over the cache sweep") {
      val programs = binaries("riscv-tests") ++ binaries("embench")
      val results = Sweep.run(designs, programs, options("bench"))
      assert(failures(results).isEmpty, failures(results).mkString("\n"))
      // also check the counters printed and the instruction count matches spike
      val reference = programs.filterNot(program => noCounters(Sweep.binaryName(program))).map(program => program -> spikeMinstret(program)).toMap
      val wrong = results.flatMap { result =>
        reference.get(result.binary).flatMap { expected =>
          result.metrics.get("minstret") match {
            case None                        => Some(s"${result.design.name}/${Sweep.binaryName(result.binary)}: printed no counters (${result.log})")
            case Some(n) if n != expected    => Some(s"${result.design.name}/${Sweep.binaryName(result.binary)}: minstret $n, spike $expected (${result.log})")
            case _                           => None
          }
        }
      }
      assert(wrong.isEmpty, wrong.mkString("\n"))
      println(s"[bench] ${results.size} runs passed; minstret matches spike on all ${reference.size} benchmarks that print counters")
    }

    it("measures parallel speedup") {
      // PARSIM_SPEEDUP_PROGRAMS and PARSIM_SPEEDUP_DESIGNS change what runs
      val programs = env("PARSIM_SPEEDUP_PROGRAMS").map(_.split(",").toSeq.map(_.trim))
        .getOrElse(PerfSweep.speedupPrograms).map(program => benchDir / os.RelPath(s"$program.riscv"))
      val speedupDesigns = env("PARSIM_SPEEDUP_DESIGNS") match {
        case Some("all") => PerfSweep.designs
        case Some(list)  => val names = list.split(",").map(_.trim).toSet; PerfSweep.designs.filter(design => names(design.name))
        case None        => Seq(PerfSweep.reference)
      }
      programs.foreach(program => assume(os.exists(program), s"$program is missing: run software/benchmarks.sh"))
      val levels = env("PARSIM_SPEEDUP_LEVELS").map(_.split(",").toSeq.map(_.trim.toInt))
        .getOrElse(Seq(1, 2, 4, 6, 8, 10, 12))
      val base = options("speedup")
      // build first so only the runs get timed
      Sweep.run(speedupDesigns, programs.take(1), base.copy(outDir = base.outDir / "warmup"))
      val rows = levels.map { parallelism =>
        val start = System.nanoTime()
        val results = Sweep.run(speedupDesigns, programs, base.copy(outDir = base.outDir / s"p$parallelism", runParallelism = parallelism))
        val wall = (System.nanoTime() - start) / 1e9
        assert(failures(results).isEmpty, failures(results).mkString("\n"))
        (parallelism, wall, results.map(_.wallSeconds).sum)
      }
      val oneAtATime = rows.head._2
      val csv = "parallelism,wall_seconds,sum_run_seconds,speedup\n" +
        rows.map { case (parallelism, wall, sum) => f"$parallelism,$wall%.2f,$sum%.2f,${oneAtATime / wall}%.3f" }.mkString("\n") + "\n"
      os.write.over(base.outDir / "speedup.csv", csv, createFolders = true)
      println(s"[speedup]\n$csv")
    }
  }
}
