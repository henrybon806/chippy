# Explanations

Notes on what we added to Chippy, where the files are, and how to test each part.

## Setup

You need java 17, verilator 5, dtc, a riscv gcc toolchain, and spike (with $RISCV pointing to it). Then run:

```bash
git submodule update --init --recursive
./mill __.publishLocal
```

## Parallel simulation

Normally you run one chip simulation at a time, which is slow if you want to try a lot of designs. This lets you give it a list of chip designs and a list of programs, and it runs all of them at once. Each design only gets built once and then every program runs on it. At the end everything goes into one results file.

We used it to try 8 different cache sizes on a bunch of benchmarks (riscv-tests and embench). Smaller L1 caches made some programs a lot slower, and the L2 size barely mattered. Running 24 sims at once was about 14x faster than running them one by one.

Code is in examples/parallel-sim/src (Sweep.scala is the main part). Results and graphs are in examples/parallel-sim/results.

```bash
./mill examples.parallel-sim.test -z "should sweep"

examples/parallel-sim/software/benchmarks.sh
./mill examples.parallel-sim.test -z "runs riscv-tests and Embench"
./mill examples.parallel-sim.test -z "measures parallel speedup"
```

## Multi-chip simulation

This puts two rocket chips in the same simulation and connects them with a link, so they can send data to each other. Each chip runs its own program. There are two test programs, one that sends small numbers back and forth and one that sends a bigger chunk of data.

We also tried different link widths (1, 4, 8 and 32 wires). Wider links are faster, 32 wires was about 6.7x faster than 1.

Code is in examples/parallel-sim/src/MultiChip.scala and the programs are in examples/parallel-sim/software/multichip.

```bash
examples/parallel-sim/software/benchmarks.sh
examples/parallel-sim/software/multichip/build.sh
./mill examples.parallel-sim.test -z "Multi-chip"
```

## FPGA

This changes the rocket chip so it can go on an fpga (arty a7-100t). It uses the fpga's block ram as memory and prints over the uart. We didnt have a board, so it gets tested in a simulation of the fpga design. It passes 174 of 175 riscv-tests (the one that fails is expected), and vivado was able to build it at 50mhz.

Code is in examples/fpga (src for the chisel, vsrc for verilog, vivado for the build scripts, software for the programs).

```bash
./mill examples.fpga.test
./mill -i examples.fpga.runMain examples.fpga.RunRiscvTests
```

## More

Graphs and results are in the README in each example folder. The paper is in paper/main.pdf.
