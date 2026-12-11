# Parallel Simulation Example

Owner: Henry · Branch: `feat/parallel-sim` · See `project.md` §3.

Runs a sweep: many simulations in parallel, one per (design, binary) pair, using the same Rocket
SoC as `examples/rocket-config` with different cache hierarchies. It collects pass/fail, cycle
counts and wall time into one table.

```scala
import examples.parallelsim._

val designs = Seq(
  DesignPoint("baseline", CacheParams()),                       // 32 KiB 8-way L1s, 512 KiB L2
  DesignPoint("small-l1", CacheParams(l1iWays = 2, l1dWays = 2)), // 8 KiB L1s
)
val binaries = Seq(os.pwd / "hello.riscv", os.pwd / "hello0.riscv")

val results: Seq[RunResult] = Sweep.run(
  designs,
  binaries,
  SweepOptions(outDir = os.pwd / "build" / "my-sweep", runParallelism = 8),
)
```

## How it works

Every design is **elaborated and compiled once**. The binary is not baked into the RTL:
the harness's `SimTSI` always loads `program.riscv` from the simulator's working directory.
Each simulation gets its own run directory with `program.riscv` linked to its binary, and runs
the design's shared simulator from there. Nothing is shared between concurrent runs.

```
<outDir>/
  designs/<design>/rtl/          elaborated Verilog + C++
  designs/<design>/sim/          build.sh, build.log, simulation (the compiled simulator)
  runs/<design>__<binary>/       program.riscv -> <binary>, simulation.log
  results.csv, results.json
```

- **Elaboration** runs one design at a time, because Chisel elaboration isn't guaranteed to be
  thread-safe.
- **Compiles** run `buildParallelism` at a time. A Verilator build of this SoC needs a few GB of
  RAM, so keep this small.
- **Simulations** run `runParallelism` at a time. A design's runs start as soon as its own
  compile finishes.
- **Failures** (build failures, failing runs, timeouts) are recorded in the table and the rest
  of the sweep continues.

### Results

`results.csv` and `results.json` have one row per run:

| column | meaning |
| --- | --- |
| `design` | design point name |
| `l1i_sets`, `l1i_ways`, `l1i_kb`, `l1d_*`, `l2_kb`, `l2_ways` | the design's caches |
| `binary` | program name |
| `status` | `passed`, `failed`, `timeout` or `build_failed` |
| `cycles` | SoC cycles (500 MHz) from reset release to the program's exit, **including loading the binary**; empty unless passed |
| `build_seconds` | time to elaborate and compile the design |
| `wall_seconds` | time the simulation took |
| `log` | the run's `simulation.log` (or the design's `build.log`) |

`results.json` also records the backend, the parallelism settings and the sweep's total wall time.

### Cache parameters

`CacheParams(l1iSets, l1iWays, l1dSets, l1dWays, l2KB, l2Ways)`. Each L1 is `sets × ways × 64 B`,
and `sets ≤ 64` (Rocket's L1s are virtually indexed). The L2 has 4 banks, each needing a
power-of-two number of sets. Invalid combinations are rejected when the `CacheParams` is
constructed.

## Running the example

The example sweep is `ExampleSweep`: four designs (`baseline`, `small-l1`, `tiny`, `big-l2`)
run against `hello`, `hello0` and `hello1` from `examples/software`.

### Prerequisites

- Chippy published locally, from the repo root (until the current version is on Maven Central):
  `git submodule update --init --recursive && ./mill __.publishLocal`
- `dtc` (device tree compiler) on `PATH`.
- A simulator: **Verilator ≥ 5** (default), or **VCS** (`PARSIM_BACKEND=vcs`).
- `$RISCV` pointing at a [spike](https://github.com/riscv-software-src/riscv-isa-sim) install
  (`$RISCV/include/fesvr`, `$RISCV/lib/libfesvr.*`, `libriscv.*`).
- The binaries: `make -C examples/software`. This needs `riscv64-unknown-elf-gcc` **with
  [libgloss-htif](https://github.com/ucb-bar/libgloss-htif)** installed into the toolchain (the
  programs link with `htif_nano.specs`), plus riscv-pk's headers (`riscv-pk/encoding.h`).
  Chipyard's toolchain has both; the Homebrew `riscv-software-src/riscv` toolchain has neither.

On macOS with Homebrew: `brew install verilator dtc`, then
`brew tap riscv-software-src/riscv && brew install riscv-isa-sim riscv-gnu-toolchain riscv-pk`,
and `export RISCV=$(brew --prefix riscv-isa-sim)`.

### Smoke test without libgloss-htif

`software/` has two programs that need only a bare RISC-V GCC: `exit0.riscv` passes and
`exit3.riscv` fails with exit code 3. Use them to check the sweep works end to end:

```bash
make -C examples/parallel-sim/software
PARSIM_BINARIES="$PWD/examples/parallel-sim/software/exit0.riscv" \
  ./mill examples.parallel-sim.test -z "should sweep"
```

### Commands

From the repo root:

```bash
# Elaborate every design point (needs only dtc)
./mill examples.parallel-sim.test -z "should generate valid System Verilog"

# Run the whole sweep
./mill examples.parallel-sim.test -z "should sweep"
```

Environment knobs for the sweep test:

| variable | default | meaning |
| --- | --- | --- |
| `PARSIM_BACKEND` | `verilator` | `verilator` or `vcs` |
| `PARSIM_BUILD_JOBS` | cores / 4 | designs compiled at once |
| `PARSIM_RUN_JOBS` | cores / 2 | simulations run at once |
| `PARSIM_VERILATOR_JOBS` | 4 | C++ compile jobs per Verilator build |
| `PARSIM_BINARIES` | hello, hello0, hello1 | comma-separated absolute paths of binaries to run instead |
| `PARSIM_DESIGNS` | all | comma-separated design names to run |
| `PARSIM_PLUSARGS` | none | extra plusargs for every simulation, e.g. `+heartbeat=100000` |
| `PARSIM_FAST` | off | `1` preloads the binary with `+loadmem` instead of loading it over TSI |
| `PARSIM_OUT_DIR` | see below | directory the sweeps are written under |

Output goes to `examples/parallel-sim/build/sweeps/<timestamp>/`. GNU make, which Verilator
uses, can't build in a directory whose path contains a space. So if the checkout's path has
one, the output goes to `~/.cache/chippy-parallel-sim/sweeps/<timestamp>/` instead, and
`Sweep.run` rejects an `outDir` that contains whitespace.

## Part 2: benchmarks

`test/src/BenchmarkSpec.scala` runs real workloads over an 8-point cache sweep
(`PerfSweep.designs`): L1 I$ and D$ of 4, 8, 16 and 32 KiB each, with a 128 or 512 KiB L2.
`l1-32k-l2-512k` is `rocket-config`'s caches and the reference for relative numbers.

```bash
# 1. Build the workloads: riscv-tests ISA tests and benchmarks, Embench-IoT 1.0
examples/parallel-sim/software/benchmarks.sh      # -> ~/.cache/chippy-parallel-sim/bench

# 2. Run them (needs $RISCV for fesvr and spike)
./mill examples.parallel-sim.test -z "passes the riscv-tests ISA tests"
./mill examples.parallel-sim.test -z "runs riscv-tests and Embench"
./mill examples.parallel-sim.test -z "measures parallel speedup"

# 3. Tables and plots (needs matplotlib)
python3 examples/parallel-sim/software/plot_results.py <bench results.csv> [<label>=<speedup.csv>,...]
```

Results go to `~/.cache/chippy-parallel-sim/part2/` (`PARSIM_PART2_DIR`), and simulators are cached
in its `builds/`, so each design is compiled once across all three tests. The benchmark test checks
more than the exit code: every benchmark must print its timed region's counters, and its
instruction count (`minstret`) must match spike exactly. Instruction counts don't depend on the
caches, so a mismatch means the run is broken. (An earlier sweep had runs that exited 0 after a few
thousand cycles without running the benchmark, which an exit-code check alone missed.)

### Results

Measured on a 12-core Apple Silicon laptop, Verilator 5.054, 10 simulations at once. Full table:
[`results/summary.md`](results/summary.md); raw cycle counts: [`results/cycles.csv`](results/cycles.csv).

- **Correctness.** All 135 ISA tests pass on all 8 designs except `rv64ui-p-ma_data` (it expects
  misaligned accesses to work; Rocket traps and the bare `-p-` environment has no handler). All
  232 benchmark runs (8 designs x 29 benchmarks) pass, and all 28 that print counters retire
  exactly as many instructions as on spike.
- **L1 size matters, L2 size doesn't** (for these workloads). Geomean cycles relative to the
  reference: 1.156 with 4 KiB L1s, 1.075 with 8 KiB, 1.015 with 16 KiB. Going from a 512 KiB to a
  128 KiB L2 changes no benchmark by more than 3.4%: every working set fits in 128 KiB.
- **A few benchmarks carry most of the effect.** With 4 KiB L1s, rsort is 2.65x slower and nsichneu
  2.57x, then cubic 1.47x, nettle-sha256 1.42x, spmv 1.39x, mm 1.34x, nettle-aes 1.30x. Eleven
  change by under 1%, and eight of those (dhrystone, slre, st, minver, crc32, ud, aha-mont64,
  statemate) by under 0.1%.
- **Throughput.** The 232 runs add up to 9.6 hours of simulation and finished in 58.5 minutes.
  Reusing each design's simulator across all 29 benchmarks needs 8 Verilator builds (about a
  minute each) instead of 232.

- **Parallel speedup.** On a 96-core server (AMD EPYC 9454, eda-2), 48 runs (all 8 designs x 6
  mid-length programs, `results/speedup_eda2_48runs.csv`) take 404 s one at a time and speed up
  1.96x with 2 at once, 6.5x with 8, 11.6x with 16 and **14.5x with 24**. The sum of the individual
  run times stays at 404-408 s at every level, so the runs don't slow each other down; the gap from
  ideal is the longest run (17 s), which bounds the wall time from below (ceiling 404/17 = 23x).
  On the 12-core laptop, a smaller set of 12 programs on one design (`results/speedup_12runs.csv`)
  peaks at 2.9x: its longest program is a quarter of the total (ceiling 4.4x), half the laptop's
  cores are efficiency cores, and a weak charger throttled the CPU. For a clean laptop number, run
  on full power under `caffeinate -i`.
- **Reproducible across machines.** The same designs on the server (Linux, Verilator 5.054 built
  from source) report exactly the same `mcycle` counts as on the laptop.
- **Not done: a cross-check against Chipyard.** It needs a full Chipyard install. Every run is
  instead checked against spike's instruction count.

![L1 sweep](results/l1_sweep.png)
![Per benchmark](results/per_benchmark.png)
![Speedup](results/speedup.png)

## Multi-chip simulation

A design with `chips = 2` puts two Rocket chips in one simulator, each running its own binary,
joined by a chip-to-chip link (`src/MultiChip.scala`):

```scala
val twoChips = DesignPoint("two-chips", CacheParams(), chips = 2)
Sweep.run(Seq(twoChips), Seq(workloadDir), options.copy(fast = false))
```

- **Each chip is the usual sweep chip**, with its own serial-TL memory and TSI loader in the
  harness. Chip `i` runs `chip<i>.riscv` from the workload directory, so a multi-chip run takes a
  directory instead of a binary. The run passes when both programs exit 0, and fails with the
  first nonzero exit code.
- **The link** is a second serial-TL port on each chip (`WithChipLink`). Each chip also gets a
  4 KiB mailbox RAM at `0x40000000 + chip * 0x01000000`. A chip's link is a manager for the other
  chip's mailbox address and a client on its front bus, so a plain store to the other chip's
  mailbox crosses the link and lands in that chip's RAM. The addresses differ per chip, so nothing
  is translated on the way.
- **Workloads:** `software/multichip/build.sh` builds two, each a `chip0.riscv`/`chip1.riscv`
  pair. In `pingpong`, chip 0 sends 16 numbers to chip 1, which sends back `3x + 1`; chip 0 checks
  each reply and prints the average round trip (`roundtrip_cycles`). In `stream`, chip 0 writes
  2 KiB into chip 1's mailbox, chip 1 sums it and replies, four times; chip 0 prints the cycles per
  round (`stream_cycles`). A directory of symlinks to any two benchmarks works as well.
- **The link width is a design parameter** (`DesignPoint(..., linkBits = n)`: wires each way,
  dividing 32).
- **Tests** (`test/src/MultiChipSpec.scala`, `./mill examples.parallel-sim.test -z "Multi-chip"`):
  - ping-pong passes, with a round trip of **117 cycles** (32 KiB L1s, 512 KiB L2);
  - qsort on chip 0 and rsort on chip 1 retire the same instructions in the same cycles as each
    does alone on one chip (mcycle 172437 and 178416);
  - a run with `exit3` on one chip fails with exit code 3;
  - the chiplet sweep below passes on all 16 runs.
- **Chiplet sweep** (`ChipletSweep`: 1-, 4-, 8- and 32-wire links, each with 4 KiB and 32 KiB L1s;
  `results/chiplet.csv`):

  | Link wires | Round trip (cycles) | 2 KiB + reply (cycles) |
  |---:|---:|---:|
  | 1 | 784 | 111,298 |
  | 4 | 231 | 36,619 |
  | 8 | 159 | 25,024 |
  | 32 | 117 | 17,306 |

  A 32-wire link is 6.7x faster than one wire for a round trip and 6.4x for the bulk transfer;
  the gain shrinks as the link widens, since the rest of the path (the serdes, the buses and the
  mailbox RAM) stays the same. The L1 size changes nothing: the 4 KiB and 32 KiB designs give
  identical counts, because mailbox accesses are uncached.
- **Limits:** two chips only, one link each. Multi-chip runs need `fast = false`, because
  `+loadmem` would load the same binary into both chips (SimDRAM reads a single global
  `+loadmem`). Both chips print to the same stdout, so text printed at the same moment mixes
  together; the ping-pong's chip 1 prints nothing.

## Notes

- **Verilator needs its own `SimTSI`.** chippy's `SimTSI.cc` reads the Verilog `string argv[]`
  parameter as `char*`, which only VCS passes. Verilator passes `std::string`, so it segfaults in
  `tsi_init` before the first `$display`. `ProgramSimTSI` builds the argv in C++ instead
  (`resources/csrc/ProgramSimTSI.cc`), which also lets one compiled simulator run any binary.
- **The verification layer is off by default** (`SweepOptions.assertions`). It's turned on or off
  by including `rtl/verification/` and `layers-*.sv` in the build, not by
  `+define+layer$Verification...`. The scripts this flow is copied from pass those defines in
  unquoted bash, which expands them to `+define+layer`. With the layer on, the TileLink monitor
  on testchipip's TSI RAM buffer fires (`'A' channel carries PutPartial type which is
  unexpected`) as soon as a binary loads. That's an upstream issue to look at separately. The
  harness's own failure check (`*** FAILED ***` on a nonzero exit) lives in the test driver, so
  it doesn't depend on the layer.
- **Verilator gets `--timescale 1ns/10ps`**, matching VCS's `-timescale=1ns/10ps`. Without it the
  test driver's delays run in a different time unit.
- **A binary must only load into memory the SoC maps** (DRAM at `0x80000000`, scratchpads).
  There is no error device, so a load to an unmapped address hangs the simulation instead of
  failing. Linking with just `-Ttext` can produce such a segment; see `software/link.ld`.
- `+heartbeat=N` (through `PARSIM_PLUSARGS` or `SweepOptions.plusArgs`) prints the cycle count
  every N cycles, to check a long run is making progress.

## Files

- `src/RocketChip.scala`: the `rocket-config` SoC, with `RocketChipConfig` taking a `CacheParams`.
- `src/SweepHarness.scala`: simulation harness: `SimTop`, `ProgramSimTSI` (loads
  `program.riscv`, or the file named by its `program` parameter), and a test driver that prints the cycle count and checks the exit code.
- `resources/vsrc/ProgramSimTSI.sv`, `resources/csrc/ProgramSimTSI.cc`: the Verilog and DPI C++
  for `ProgramSimTSI`.
- `src/Design.scala`: `CacheParams` and `DesignPoint` (with its chip count).
- `src/MultiChip.scala`: the chip-to-chip link (`WithChipLink`) and the two-chip harness.
- `src/Sweep.scala`: `Sweep.run`, the per-backend build scripts, and the results writers.
- `src/ExampleSweep.scala`: the four example designs, and `PerfSweep`, the 8-point Part 2 sweep.
- `test/src/ParallelSimSpec.scala`: the elaboration test and the example sweep.
- `software/`: smoke-test programs (`exit0`, `exit3`) that need no libgloss-htif;
  `benchmarks.sh` (builds the Part 2 workloads, with `embench/` board support),
  `spike_ref.sh` (spike's counters for every benchmark, as CSV) and `plot_results.py`.
- `test/src/BenchmarkSpec.scala`: the Part 2 ISA, benchmark and speedup tests.
- `test/src/MultiChipSpec.scala`: the two-chip tests; `software/multichip/`: their programs.
- `results/`: the Part 2 tables and plots.

The sweep code lives here for now because examples build against the published `chippy`
artifact. Once it settles, the generic parts (`Sweep`, `Backend`, `SweepOptions`) move to
`chippy/src/sweep/`.
