package examples.parallelsim

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

import scala.concurrent.duration._
import org.scalatest.funspec.AnyFunSpec
import os.Path

// two chip tests. run benchmarks.sh and multichip/build.sh first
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

  // exit programs in this folder
  private val parsimSoftware = repoRoot / "examples" / "parallel-sim" / "software"

  private val cache = PerfSweep.reference.cache
  private val twoChips = DesignPoint("two-chips", cache, chips = 2)
  private val oneChip = DesignPoint("one-chip", cache)

  private def existing(p: Path): Path = {
    assume(os.exists(p), s"$p is missing: see this spec's doc comment")
    p
  }

  // folder with chip0.riscv and chip1.riscv
  private def workload(dir: Path, chip0: Path, chip1: Path): Path = {
    os.remove.all(dir)
    os.makeDir.all(dir)
    os.symlink(dir / MultiChip.programFile(0), existing(chip0))
    os.symlink(dir / MultiChip.programFile(1), existing(chip1))
    dir
  }

  private def counters(log: Path, name: String): Seq[Long] =
    os.read.lines(log).flatMap(line => s"""^\\s*$name = (\\d+)\\s*$$""".r.findFirstMatchIn(line)).map(_.group(1).toLong)

  describe("Multi-chip simulation") {
    it("passes messages between two chips over the link") {
      val pingpong = existing(benchDir / "multichip" / "pingpong")
      val Seq(result) = Sweep.run(Seq(twoChips), Seq(pingpong), options("pingpong"))
      assert(result.passed, s"${result.status.name} (${result.log})")
      val text = os.read(result.log)
      assert(text.contains("chip0: 16 round trips"), result.log.toString)
      val roundTrip = result.metrics.get("roundtrip_cycles")
      assert(roundTrip.exists(_ > 0), s"no roundtrip_cycles in ${result.log}")
      println(s"[multichip] ping-pong round trip: ${roundTrip.get} cycles")
    }

    it("runs a different benchmark on each chip, with the same cycle counts as one chip") {
      val qsort = benchDir / "riscv-tests" / "qsort.riscv"
      val rsort = benchDir / "riscv-tests" / "rsort.riscv"
      val runOptions = options("pair")
      val pair = workload(runOptions.outDir / "workloads" / "qsort-rsort", qsort, rsort)
      val Seq(two) = Sweep.run(Seq(twoChips), Seq(pair), runOptions)
      assert(two.passed, s"${two.status.name} (${two.log})")
      // each benchmark should take the same cycles as on one chip
      val alone = Sweep.run(Seq(oneChip), Seq(qsort, rsort), runOptions.copy(outDir = runOptions.outDir / "one-chip"))
      assert(alone.forall(_.passed), alone.map(result => s"${result.status.name} (${result.log})").mkString("\n"))
      for (counter <- Seq("mcycle", "minstret")) {
        val together = counters(two.log, counter).sorted
        val separate = alone.flatMap(result => counters(result.log, counter)).sorted
        assert(together.size == 2 && together == separate, s"$counter: two chips $together, one chip $separate")
      }
      println(s"[multichip] qsort and rsort on two chips: mcycle ${counters(two.log, "mcycle").mkString(", ")}, same as alone")
    }

    it("compares chiplet designs: link width and L1 size") {
      val workloads = Seq("pingpong", "stream").map(name => existing(benchDir / "multichip" / name))
      val runOptions = options("chiplet")
      val results = Sweep.run(ChipletSweep.designs, workloads, runOptions)
      val failed = results.filterNot(_.passed)
      assert(failed.isEmpty, failed.map(result => s"${result.design.name}/${result.binary.last}: ${result.status.name} (${result.log})").mkString("\n"))
      // round trip and stream cycles for each design
      def metric(design: DesignPoint, workload: String, name: String) =
        results.find(result => result.design == design && result.binary.last == workload).flatMap(_.metrics.get(name))
          .getOrElse(fail(s"${design.name}/$workload printed no $name"))
      val rows = ChipletSweep.designs.map { design =>
        Seq(design.name, design.cache.l1dKB, design.linkBits, metric(design, "pingpong", "roundtrip_cycles"),
          metric(design, "stream", "stream_bytes"), metric(design, "stream", "stream_cycles")).mkString(",")
      }
      val csv = "design,l1_kb,link_bits,roundtrip_cycles,stream_bytes,stream_cycles\n" + rows.mkString("\n") + "\n"
      os.write.over(runOptions.outDir / "chiplet.csv", csv)
      println(s"[chiplet]\n$csv")
    }

    it("fails the run when either chip's program fails") {
      val runOptions = options("fail")
      val failingPair = workload(runOptions.outDir / "workloads" / "exit0-exit3", parsimSoftware / "exit0.riscv", parsimSoftware / "exit3.riscv")
      val Seq(result) = Sweep.run(Seq(twoChips), Seq(failingPair), runOptions)
      assert(result.status == RunStatus.Failed, s"${result.status.name} (${result.log})")
      assert(os.read(result.log).contains(s"${SweepHarness.failedTag} (exit code = 3)"), result.log.toString)
    }
  }
}
