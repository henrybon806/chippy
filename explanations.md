# Explanations

Notes on what we added to Chippy, where the files are, and how to test each part.

## Setup (once)

You need Java 17, Verilator 5, dtc, a RISC-V GCC toolchain, and spike.

```bash
git submodule update --init --recursive
./mill __.publishLocal
```

## 1. Parallel simulation sweep

Runs many chip simulations at the same time. Each simulation is one chip design paired with
one test program. Each design is built once and reused. Results (pass/fail, cycles, time) go
into one table.

- Files: examples/parallel-sim/src/Sweep.scala, SweepHarness.scala, Design.scala, ExampleSweep.scala
- Test:

```bash
./mill examples.parallel-sim.test -z "should sweep"
```

## 2. Cache sweep

Runs riscv-tests and Embench benchmarks on 8 different L1/L2 cache sizes. Small L1 caches made
some benchmarks up to about 2.6x slower. L2 size barely mattered.

- Files: examples/parallel-sim/test/src/BenchmarkSpec.scala, software/benchmarks.sh
- Results: examples/parallel-sim/results/summary.md, cycles.csv, *.png
- Test:

```bash
examples/parallel-sim/software/benchmarks.sh
./mill examples.parallel-sim.test -z "runs riscv-tests and Embench"
```

## 3. Parallel speedup

Runs the same simulations with 1 to 24 running at once. 24 at once was about 14x faster.

- Results: examples/parallel-sim/results/speedup*.csv, speedup.png
- Test (after benchmarks.sh):

```bash
./mill examples.parallel-sim.test -z "measures parallel speedup"
```

## 4. Multi-chip simulation

Two Rocket chips in one simulation, each running its own program, connected by a
chip-to-chip link. Each chip has a small mailbox memory the other chip can write to.
pingpong sends numbers back and forth; stream sends a 2 KiB block.

- Files: examples/parallel-sim/src/MultiChip.scala, software/multichip/
- Test (after benchmarks.sh):

```bash
examples/parallel-sim/software/multichip/build.sh
./mill examples.parallel-sim.test -z "Multi-chip"
```

## 5. Chiplet sweep

Tries the chip-to-chip link with 1, 4, 8 and 32 wires. 32 wires was about 6.7x faster than 1.

- Results: examples/parallel-sim/results/chiplet.csv
- Test: runs as part of the multi-chip test above.

## 6. FPGA emulation

Changes the Rocket chip so it fits on an FPGA (Arty A7-100T): block RAM for memory, UART for
output. A hello program prints "Hello world chip 0". With no board, it is checked in a
simulation of the FPGA design. Passes 174 of 175 riscv-tests (1 expected failure). Vivado built
it at 50 MHz.

- Files: examples/fpga/src/ (Scala), vsrc/ (Verilog), vivado/ (build scripts), software/ (hello)
- Test:

```bash
./mill examples.fpga.test
./mill -i examples.fpga.runMain examples.fpga.RunRiscvTests
```

## More detail

- examples/parallel-sim/README.md and examples/fpga/README.md
- paper/main.pdf
