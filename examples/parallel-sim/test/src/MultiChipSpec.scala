package examples.parallelsim

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

import scala.concurrent.duration._
import org.scalatest.funspec.AnyFunSpec
import os.Path

/** Two-chip simulation ([[MultiChip]]): each chip runs its own binary.
  *
  * Needs Verilator, $RISCV, the workloads from `software/benchmarks.sh` and
  * `software/multichip/build.sh` (in PARSIM_BENCH_DIR, default
  * ~/.cache/chippy-parallel-sim/bench), and `make` in `software/`. Results go
  * under PARSIM_MULTICHIP_DIR (default ~/.cache/chippy-parallel-sim/multichip),
  * with simulators cached in `<that>/builds`.
  */
class MultiChipSpec extends AnyFunSpec {
  import SpecPaths._

  private def env(name: String): Option[String] = sys.env.get(name).filter(_.nonEmpty)
  private def envInt(name: String): Option[Int] = env(name).flatMap(_.toIntOption)

  private val cacheRoot = os.home / ".cache" / "chippy-parallel-sim"
  private val benchDir = env("PARSIM_BENCH_DIR").map(os.Path(_)).getOrElse(cacheRoot / "bench")
  private val outRoot = env("PARSIM_MULTICHIP_DIR").map(os.Path(_)).getOrElse(cacheRoot / "multichip")
  private val stamp = LocalDateTime.now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))

  private def options(name: String) = SweepOptions(
    outDir = outRoot / s"$name-$stamp",
    backend = Backend.Verilator(jobs = envInt("PARSIM_VERILATOR_JOBS").getOrElse(4), dramsim2 = Some(repoRoot / "DRAMSim2")),
    buildParallelism = envInt("PARSIM_BUILD_JOBS").getOrElse(2),
    runParallelism = envInt("PARSIM_RUN_JOBS").getOrElse(4),
    runTimeout = 30.minutes,
    fast = false,
    buildCache = Some(outRoot / "builds")
  )

  /** This example's own `software/` (smoke-test exit programs), not examples/software. */
  private val parsimSoftware = repoRoot / "examples" / "parallel-sim" / "software"

  private val cache = PerfSweep.reference.cache
  private val twoChips = DesignPoint("two-chips", cache, chips = 2)
  private val oneChip = DesignPoint("one-chip", cache)

  private def existing(p: Path): Path = {
    assume(os.exists(p), s"$p is missing: see this spec's doc comment")
    p
  }

  /** A two-chip workload directory: chip 0 runs `chip0`, chip 1 runs `chip1`. */
  private def workload(dir: Path, chip0: Path, chip1: Path): Path = {
    os.remove.all(dir)
    os.makeDir.all(dir)
    os.symlink(dir / MultiChip.programFile(0), existing(chip0))
    os.symlink(dir / MultiChip.programFile(1), existing(chip1))
    dir
  }

  private def counters(log: Path, name: String): Seq[Long] =
    os.read.lines(log).flatMap(l => s"""^\\s*$name = (\\d+)\\s*$$""".r.findFirstMatchIn(l)).map(_.group(1).toLong)

  describe("Multi-chip simulation") {
    it("passes messages between two chips over the link") {
      val pingpong = existing(benchDir / "multichip" / "pingpong")
      val Seq(r) = Sweep.run(Seq(twoChips), Seq(pingpong), options("pingpong"))
      assert(r.passed, s"${r.status.name} (${r.log})")
      val text = os.read(r.log)
      assert(text.contains("chip0: 16 round trips"), r.log.toString)
      val roundTrip = r.metrics.get("roundtrip_cycles")
      assert(roundTrip.exists(_ > 0), s"no roundtrip_cycles in ${r.log}")
      println(s"[multichip] ping-pong round trip: ${roundTrip.get} cycles")
    }

    it("runs a different benchmark on each chip, with the same cycle counts as one chip") {
      val qsort = benchDir / "riscv-tests" / "qsort.riscv"
      val rsort = benchDir / "riscv-tests" / "rsort.riscv"
      val opts = options("pair")
      val pair = workload(opts.outDir / "workloads" / "qsort-rsort", qsort, rsort)
      val Seq(two) = Sweep.run(Seq(twoChips), Seq(pair), opts)
      assert(two.passed, s"${two.status.name} (${two.log})")
      // The chips share nothing but the idle link, so each benchmark takes as
      // many cycles as it does alone on one chip.
      val alone = Sweep.run(Seq(oneChip), Seq(qsort, rsort), opts.copy(outDir = opts.outDir / "one-chip"))
      assert(alone.forall(_.passed), alone.map(r => s"${r.status.name} (${r.log})").mkString("\n"))
      for (c <- Seq("mcycle", "minstret")) {
        val together = counters(two.log, c).sorted
        val separate = alone.flatMap(r => counters(r.log, c)).sorted
        assert(together.size == 2 && together == separate, s"$c: two chips $together, one chip $separate")
      }
      println(s"[multichip] qsort and rsort on two chips: mcycle ${counters(two.log, "mcycle").mkString(", ")}, same as alone")
    }

    it("compares chiplet designs: link width and L1 size") {
      val workloads = Seq("pingpong", "stream").map(w => existing(benchDir / "multichip" / w))
      val opts = options("chiplet")
      val results = Sweep.run(ChipletSweep.designs, workloads, opts)
      val failed = results.filterNot(_.passed)
      assert(failed.isEmpty, failed.map(r => s"${r.design.name}/${r.binary.last}: ${r.status.name} (${r.log})").mkString("\n"))
      // One row per design: the link's round-trip latency (pingpong) and the
      // cycles to send stream_bytes and get chip 1's sum back (stream).
      def metric(d: DesignPoint, workload: String, name: String) =
        results.find(r => r.design == d && r.binary.last == workload).flatMap(_.metrics.get(name))
          .getOrElse(fail(s"${d.name}/$workload printed no $name"))
      val rows = ChipletSweep.designs.map { d =>
        Seq(d.name, d.cache.l1dKB, d.linkBits, metric(d, "pingpong", "roundtrip_cycles"),
          metric(d, "stream", "stream_bytes"), metric(d, "stream", "stream_cycles")).mkString(",")
      }
      val csv = "design,l1_kb,link_bits,roundtrip_cycles,stream_bytes,stream_cycles\n" + rows.mkString("\n") + "\n"
      os.write.over(opts.outDir / "chiplet.csv", csv)
      println(s"[chiplet]\n$csv")
    }

    it("fails the run when either chip's program fails") {
      val opts = options("fail")
      val bad = workload(opts.outDir / "workloads" / "exit0-exit3", parsimSoftware / "exit0.riscv", parsimSoftware / "exit3.riscv")
      val Seq(r) = Sweep.run(Seq(twoChips), Seq(bad), opts)
      assert(r.status == RunStatus.Failed, s"${r.status.name} (${r.log})")
      assert(os.read(r.log).contains(s"${SweepHarness.failedTag} (exit code = 3)"), r.log.toString)
    }
  }
}
