package examples.parallelsim

// example sweep with 4 cache setups
object ExampleSweep {
  val designs: Seq[DesignPoint] = Seq(
    // same as rocket-config
    DesignPoint("baseline", CacheParams()),
    // 8k l1
    DesignPoint("small-l1", CacheParams(l1iWays = 2, l1dWays = 2)),
    // 4k l1, 128k l2
    DesignPoint("tiny", CacheParams(l1iSets = 32, l1iWays = 2, l1dSets = 32, l1dWays = 2, l2KB = 128)),
    // 1mb l2
    DesignPoint("big-l2", CacheParams(l2KB = 1024, l2Ways = 8))
  )

  val programs: Seq[String] = Seq("hello", "hello0", "hello1")
}

// cache sweep for part 2. l1 from 4k to 32k, l2 128k or 512k
object PerfSweep {
  // name, sets, ways
  private val l1s = Seq(("4k", 32, 2), ("8k", 64, 2), ("16k", 64, 4), ("32k", 64, 8))
  private val l2s = Seq(128, 512)

  val designs: Seq[DesignPoint] = for {
    (l1Name, sets, ways) <- l1s
    l2KB <- l2s
  } yield DesignPoint(
    s"l1-$l1Name-l2-${l2KB}k",
    CacheParams(l1iSets = sets, l1iWays = ways, l1dSets = sets, l1dWays = ways, l2KB = l2KB, l2Ways = 4)
  )

  // reference design (rocket-config caches)
  val reference: DesignPoint = designs.find(_.name == "l1-32k-l2-512k").get

  // programs for the speedup test
  val speedupPrograms: Seq[String] = Seq(
    "riscv-tests/median", "riscv-tests/qsort", "riscv-tests/rsort", "riscv-tests/towers",
    "riscv-tests/multiply", "riscv-tests/spmv", "riscv-tests/dhrystone",
    "embench/st", "embench/minver", "embench/wikisort", "embench/statemate", "embench/cubic"
  )
}

// two chip designs with 1, 4, 8, 32 wire links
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
