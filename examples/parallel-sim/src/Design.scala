package examples.parallelsim

import org.chipsalliance.cde.config.{Config, Parameters}

/** The cache hierarchy of one design point.
  *
  * L1 sizes are `sets * ways * 64 B`. Rocket's L1s are virtually indexed, so
  * `sets * 64 B` may not exceed the 4 KiB page: `sets <= 64`. The L2 is
  * split over [[CacheParams.l2Banks]] banks, and each bank needs a power of two
  * sets.
  *
  * The defaults are the `rocket-config` example's design: a huge Rocket core
  * (32 KiB 8-way L1s) and a 512 KiB 4-way L2.
  */
case class CacheParams(
    l1iSets: Int = 64,
    l1iWays: Int = 8,
    l1dSets: Int = 64,
    l1dWays: Int = 8,
    l2KB: Int = 512,
    l2Ways: Int = 4
) {
  import CacheParams._

  private def pow2(n: Int) = n > 0 && (n & (n - 1)) == 0

  require(pow2(l1iSets) && l1iSets <= 64, s"l1iSets must be a power of 2 <= 64, got $l1iSets")
  require(pow2(l1dSets) && l1dSets <= 64, s"l1dSets must be a power of 2 <= 64, got $l1dSets")
  require(l1iWays > 0 && l1dWays > 0 && l2Ways > 0, "ways must be positive")
  require(
    l2KB * 1024 % (l2Ways * l2Banks * blockBytes) == 0 &&
      pow2(l2KB * 1024 / (l2Ways * l2Banks * blockBytes)),
    s"L2 of $l2KB KiB, $l2Ways ways and $l2Banks banks needs a power-of-two number of sets per bank"
  )

  def l1iKB: Int = l1iSets * l1iWays * blockBytes / 1024
  def l1dKB: Int = l1dSets * l1dWays * blockBytes / 1024

  /** Column names and values, in the same order, for the results table. */
  def columns: Seq[(String, String)] = Seq(
    "l1i_sets" -> l1iSets.toString,
    "l1i_ways" -> l1iWays.toString,
    "l1i_kb" -> l1iKB.toString,
    "l1d_sets" -> l1dSets.toString,
    "l1d_ways" -> l1dWays.toString,
    "l1d_kb" -> l1dKB.toString,
    "l2_kb" -> l2KB.toString,
    "l2_ways" -> l2Ways.toString
  )
}

object CacheParams {
  val blockBytes = 64
  // Fixed by `WithNBanks(4)` in RocketChipConfig.
  val l2Banks = 4
}

/** One point in a sweep: a name (used for directory names, so keep it to
  * letters, digits, `-` and `_`), the cache hierarchy to build, and how many
  * chips the simulator holds.
  *
  * With `chips > 1` every chip has this cache hierarchy and a link of
  * `linkBits` wires each way to the others ([[MultiChip]]), and each run is a
  * workload directory holding one `chip<i>.riscv` per chip instead of a
  * single binary.
  */
case class DesignPoint(name: String, cache: CacheParams, chips: Int = 1, linkBits: Int = 32) {
  require(
    name.matches("[A-Za-z0-9_-]+"),
    s"design name '$name' may only use letters, digits, '-' and '_'"
  )
  require(chips == 1 || chips == 2, s"chips must be 1 or 2, got $chips")
  require(Seq(1, 2, 4, 8, 16, 32).contains(linkBits), s"linkBits must divide 32, got $linkBits")

  /** Simulation parameters for this design point (a single chip). */
  def params: Parameters = new RocketChipConfig(cache, sim = true)

  /** Simulation parameters for chip `i` of a multi-chip design. */
  def chipParams(i: Int): Parameters =
    new Config(new WithChipLink(i, chips, linkBits) ++ new RocketChipConfig(cache, sim = true))

  /** The simulator's top module. */
  def simTop(fast: Boolean): chisel3.RawModule =
    if (chips == 1) new SimTop(fast)(params)
    else new MultiChipSimTop((0 until chips).map(chipParams))

  /** Column names and values for the results table. */
  def columns: Seq[(String, String)] =
    cache.columns ++ Seq("chips" -> chips.toString, "link_bits" -> (if (chips > 1) linkBits.toString else ""))
}
