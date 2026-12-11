package examples.parallelsim

/** The example sweep: four cache hierarchies around the `rocket-config`
  * baseline. */
object ExampleSweep {
  val designs: Seq[DesignPoint] = Seq(
    // rocket-config's design: 32 KiB 8-way L1s, 512 KiB 4-way L2
    DesignPoint("baseline", CacheParams()),
    // 8 KiB 2-way L1s
    DesignPoint("small-l1", CacheParams(l1iWays = 2, l1dWays = 2)),
    // 4 KiB 2-way L1s and a 128 KiB L2
    DesignPoint("tiny", CacheParams(l1iSets = 32, l1iWays = 2, l1dSets = 32, l1dWays = 2, l2KB = 128)),
    // baseline L1s and a 1 MiB 8-way L2
    DesignPoint("big-l2", CacheParams(l2KB = 1024, l2Ways = 8))
  )

  /** Programs from examples/software. */
  val programs: Seq[String] = Seq("hello", "hello0", "hello1")
}

/** The Part 2 cache sweep: L1 I$ and D$ (kept the same size) from 4 to 32 KiB,
  * each with a 128 KiB and a 512 KiB L2. */
object PerfSweep {
  /** (name, sets, ways) for each L1 size; 64 B lines. */
  private val l1s = Seq(("4k", 32, 2), ("8k", 64, 2), ("16k", 64, 4), ("32k", 64, 8))
  private val l2s = Seq(128, 512)

  val designs: Seq[DesignPoint] = for {
    (l1Name, sets, ways) <- l1s
    l2KB <- l2s
  } yield DesignPoint(
    s"l1-$l1Name-l2-${l2KB}k",
    CacheParams(l1iSets = sets, l1iWays = ways, l1dSets = sets, l1dWays = ways, l2KB = l2KB, l2Ways = 4)
  )

  /** The design ISA tests and the speedup measurement use: rocket-config's caches. */
  val reference: DesignPoint = designs.find(_.name == "l1-32k-l2-512k").get

  /** Mid-length programs for the parallel speedup measurement. */
  val speedupPrograms: Seq[String] = Seq(
    "riscv-tests/median", "riscv-tests/qsort", "riscv-tests/rsort", "riscv-tests/towers",
    "riscv-tests/multiply", "riscv-tests/spmv", "riscv-tests/dhrystone",
    "embench/st", "embench/minver", "embench/wikisort", "embench/statemate", "embench/cubic"
  )
}

/** The chiplet sweep: two-chip designs with a 1-, 4-, 8- or 32-wire link, each
  * with 4 KiB and 32 KiB L1s (512 KiB L2). */
object ChipletSweep {
  private val l1s = Seq(("4k", 32, 2), ("32k", 64, 8))
  val linkBits: Seq[Int] = Seq(1, 4, 8, 32)

  val designs: Seq[DesignPoint] = for {
    (l1Name, sets, ways) <- l1s
    bits <- linkBits
  } yield DesignPoint(
    s"2chip-l1-$l1Name-link-$bits",
    CacheParams(l1iSets = sets, l1iWays = ways, l1dSets = sets, l1dWays = ways, l2KB = 512, l2Ways = 4),
    chips = 2,
    linkBits = bits
  )
}
