package examples.parallelsim

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

import scala.concurrent.duration._
import org.scalatest.funspec.AnyFunSpec
import os.Path

/** Part 2: correctness and performance sweeps over real workloads.
  *
  * Needs the workloads from `software/benchmarks.sh` (in PARSIM_BENCH_DIR,
  * default ~/.cache/chippy-parallel-sim/bench), Verilator, and $RISCV. Each
  * test writes its results under PARSIM_PART2_DIR (default
  * ~/.cache/chippy-parallel-sim/part2). Simulators are cached in
  * `<that>/builds`, so later tests reuse earlier builds.
  */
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
      PerfSweep.designs.filter(d => names(d.name))
    case None => PerfSweep.designs
  }

  /** riscv-tests benchmarks that report their own way instead of setStats'
    * `mcycle = N` (mm prints per-core "C0: N cycles" lines). */
  private val noCounters = Set("mm")

  /** Instructions the binary's timed region retires on spike, the ISA reference
    * simulator. Spike is `$SPIKE`, else `$RISCV/bin/spike`, else on the PATH. */
  private def spikeMinstret(binary: Path): Long = {
    val spike = env("SPIKE").orElse(env("RISCV").map(_ + "/bin/spike")).getOrElse("spike")
    val out = os.proc(spike, "--isa=rv64gc", binary).call(check = false, mergeErrIntoOut = true, timeout = 5.minutes.toMillis).out.text()
    """(?m)^minstret = (\d+)\s*$""".r.findFirstMatchIn(out).map(_.group(1).toLong)
      .getOrElse(fail(s"spike printed no minstret for $binary:\n$out"))
  }

  private def failures(results: Seq[RunResult]) =
    results.filterNot(_.passed).map(r => s"${r.design.name}/${Sweep.binaryName(r.binary)}: ${r.status.name} (${r.log})")

  describe("Part 2") {
    it("passes the riscv-tests ISA tests on every design") {
      val results = Sweep.run(designs, binaries("isa"), options("isa"))
      // rv64ui-p-ma_data expects misaligned loads and stores to work. Rocket
      // traps on them (which the ISA allows) and the bare -p- environment has
      // no handler to emulate them, so this test fails on every design.
      val expectedFailures = Set("rv64ui-p-ma_data")
      val (xfail, unexpected) = results.filter(_.status != RunStatus.Passed)
        .partition(r => expectedFailures(Sweep.binaryName(r.binary)))
      assert(unexpected.isEmpty, failures(unexpected).mkString("\n"))
      val xpass = results.filter(r => expectedFailures(Sweep.binaryName(r.binary)) && r.status == RunStatus.Passed)
      assert(xpass.isEmpty, s"expected failures now pass: ${xpass.map(r => s"${r.design.name}/${Sweep.binaryName(r.binary)}").mkString(", ")}")
      println(s"[isa] ${results.count(_.status == RunStatus.Passed)} passed, ${xfail.size} expected failures (${expectedFailures.mkString(", ")})")
    }

    it("runs riscv-tests and Embench over the cache sweep") {
      val programs = binaries("riscv-tests") ++ binaries("embench")
      val results = Sweep.run(designs, programs, options("bench"))
      assert(failures(results).isEmpty, failures(results).mkString("\n"))
      // A passing exit code is not enough: every benchmark must also print its
      // timed region's counters, and retire exactly as many instructions there
      // as on spike (instruction counts do not depend on the caches).
      val reference = programs.filterNot(p => noCounters(Sweep.binaryName(p))).map(p => p -> spikeMinstret(p)).toMap
      val wrong = results.flatMap { r =>
        reference.get(r.binary).flatMap { expected =>
          r.metrics.get("minstret") match {
            case None                        => Some(s"${r.design.name}/${Sweep.binaryName(r.binary)}: printed no counters (${r.log})")
            case Some(n) if n != expected    => Some(s"${r.design.name}/${Sweep.binaryName(r.binary)}: minstret $n, spike $expected (${r.log})")
            case _                           => None
          }
        }
      }
      assert(wrong.isEmpty, wrong.mkString("\n"))
      println(s"[bench] ${results.size} runs passed; minstret matches spike on all ${reference.size} benchmarks that print counters")
    }

    it("measures parallel speedup") {
      // PARSIM_SPEEDUP_PROGRAMS (suite/name, comma-separated) and
      // PARSIM_SPEEDUP_DESIGNS (all, or design names) change the run set.
      val programs = env("PARSIM_SPEEDUP_PROGRAMS").map(_.split(",").toSeq.map(_.trim))
        .getOrElse(PerfSweep.speedupPrograms).map(p => benchDir / os.RelPath(s"$p.riscv"))
      val speedupDesigns = env("PARSIM_SPEEDUP_DESIGNS") match {
        case Some("all") => PerfSweep.designs
        case Some(list)  => val names = list.split(",").map(_.trim).toSet; PerfSweep.designs.filter(d => names(d.name))
        case None        => Seq(PerfSweep.reference)
      }
      programs.foreach(p => assume(os.exists(p), s"$p is missing: run software/benchmarks.sh"))
      val levels = env("PARSIM_SPEEDUP_LEVELS").map(_.split(",").toSeq.map(_.trim.toInt))
        .getOrElse(Seq(1, 2, 4, 6, 8, 10, 12))
      val base = options("speedup")
      // Build (or reuse) the simulators first so every level times runs only.
      Sweep.run(speedupDesigns, programs.take(1), base.copy(outDir = base.outDir / "warmup"))
      val rows = levels.map { p =>
        val start = System.nanoTime()
        val results = Sweep.run(speedupDesigns, programs, base.copy(outDir = base.outDir / s"p$p", runParallelism = p))
        val wall = (System.nanoTime() - start) / 1e9
        assert(failures(results).isEmpty, failures(results).mkString("\n"))
        (p, wall, results.map(_.wallSeconds).sum)
      }
      val t1 = rows.head._2
      val csv = "parallelism,wall_seconds,sum_run_seconds,speedup\n" +
        rows.map { case (p, wall, sum) => f"$p,$wall%.2f,$sum%.2f,${t1 / wall}%.3f" }.mkString("\n") + "\n"
      os.write.over(base.outDir / "speedup.csv", csv, createFolders = true)
      println(s"[speedup]\n$csv")
    }
  }
}
