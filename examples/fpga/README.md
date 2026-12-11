# FPGA Emulation Example

Owner: Evan · Branch: `feat/fpga` · See `project.md` §3.

This example ports the Chippy Rocket SoC from `examples/rocket-config` to an FPGA. `FpgaTop` is
the whole chip as it would sit on a board: board clock through an MMCM, a reset button, BRAM as main
memory, and the SoC's UART on the board's USB-UART pins. A bare-metal `hello` program is baked into
the BRAM and prints `Hello world chip 0` over UART.

## Target and status

| | |
| --- | --- |
| Board | **None yet.** Paper target: Digilent Arty A7-100T (`xc7a100tcsg324-1`) |
| Vivado version | **2025.2**, batch mode on a Linux lab server (scripts need 2023.2 or newer) |
| Core clock | 50 MHz (100 MHz board clock → MMCM) |
| Later options | AWS EC2 F2 instance, or a borrowed physical board |

| Step | Status |
| --- | --- |
| Verilog for the FPGA top | ✅ emitted by Mill |
| `hello` on the FPGA top in Verilator RTL simulation | ✅ passes: `Hello world chip 0` after 87,257 core cycles |
| RTL assertions (TileLink monitors, core) during that run | ✅ enabled, none fire |
| Vivado synth → place and route → bitstream | ✅ `FpgaTop.bit` built; timing met at 50 MHz (see [Implementation results](#implementation-results)) |
| `hello` on a real board | ⏳ needs a board |

We have no FPGA board, so the design is verified in simulation: Verilator runs the exact RTL that
goes on the FPGA (MMCM model, reset, BRAM, UART pins, and the `_fpga.v` replacements) cycle by
cycle, and a testbench decodes the UART pin the way the PC on the other end of the USB cable would.
Vivado then implements that RTL for the Arty's part.

## Implementation results

Vivado 2025.2, `xc7a100tcsg324-1`, `build.tcl` defaults (post-route):

| Resource | Used | Available | Utilization |
| --- | ---: | ---: | ---: |
| Slice LUTs | 35,024 | 63,400 | 55.2% |
| Slice registers | 16,084 | 126,800 | 12.7% |
| Block RAM tiles | 104.5 | 135 | 77.4% |
| DSPs | 25 | 240 | 10.4% |

- **Timing:** met at 50 MHz. Worst setup slack 0.226 ns, worst hold slack 0.026 ns, no failing
  endpoints.
- **Power estimate:** 0.50 W (0.40 W dynamic, 0.10 W static).
- **DRC:** no errors; only DSP pipelining warnings.
- **Where it goes:** the FPU is the largest block (13.9k LUTs, 40% of the design), then the core
  (6.4k), the frontend with the I$ (4.6k), the L2 controller (3.6k) and the D$ (2.9k). Block RAM
  holds the 256 KiB main memory (64 RAMB36), the 32 KiB L1s (16) and the 64 KiB L2 (16).

The first run did not fit: 143k LUTs (226%) and 278k registers (220%). firtool emits the D$ data
array as one 512 x 512-bit memory with 64 byte enables, which Vivado cannot map to block RAM, so it
built it from 262k flip-flops and 107k LUTs. `vsrc/rockettile_dcache_data_arrays_0_512x512_fpga.v`
splits it into eight 512 x 64-bit lanes with 8 byte enables each, Xilinx's byte-write template (one
RAMB36 per lane). A random Verilator comparison against the generated module found no mismatches
over 149k reads, and `hello` still passes in 87,257 cycles with it.

## Prerequisites

| Tool | Needed for | macOS | Linux |
| --- | --- | --- | --- |
| Java 17+ | Mill / Chisel | `brew install openjdk` | distro package |
| Verilator 5.x | simulation | `brew install verilator` | distro package or source |
| RISC-V GCC (bare metal) | building `hello` | `brew install riscv64-elf-gcc` | `riscv64-unknown-elf-gcc` (Chipyard toolchain) |
| `dtc` | Rocket elaboration (device tree) | `brew install dtc` | `device-tree-compiler` |
| Vivado 2023.2+ | bitstream | not available on macOS | AMD installer (Artix-7 is in the free Standard edition) |

The software Makefile picks whichever of `riscv64-unknown-elf-gcc` or `riscv64-elf-gcc` it finds.

## Quick start (simulation, any OS)

From the repo root:

```sh
git submodule update --init --recursive   # once
./mill examples.fpga.test
```

This builds `software/hello.hex`, emits the RTL, compiles the Verilator testbench, and runs it. It
takes about 30 s on an M-series Mac. Expected output includes:

```
[uart] Hello world chip 0
[tb] PASS: got "Hello world chip 0" after 87257 core cycles (1745725000 ns)
Tests: succeeded 2, failed 0
```

## Step by step

Each step can be run on its own. Outputs go to `examples/fpga/build/` (git-ignored).

### 1. Build the program

```sh
make -C examples/fpga/software            # -> hello.elf, hello.hex
make -C examples/fpga/software dumps      # optional: disassembly
```

`hello.hex` is the BRAM's initial contents: one 64-bit little-endian word per line, padded to the
full 256 KiB.

### 2. Emit the Verilog

```sh
./mill -i examples.fpga.runMain examples.fpga.EmitFpgaTop        # -> build/rtl/
```

### 3. Simulate the FPGA top

```sh
./mill -i examples.fpga.runMain examples.fpga.SimulateFpgaTop hello
```

This runs steps 1 and 2, builds `build/sim/obj/FpgaTopTb`, and runs it in `build/sim/run/hello/`
with that program as `bram.hex`. The log is `build/sim/run/hello/sim.log`. To rerun with another
image without rebuilding:

```sh
cd examples/fpga/build/sim/run/hello
../../obj/FpgaTopTb +timeout_ms=20 +expect="Hello world chip"
```

### 4. Build the bitstream (Linux + Vivado)

On any machine, make a self-contained bundle:

```sh
./mill -i examples.fpga.runMain examples.fpga.PrepareVivado hello   # -> build/vivado/
```

Copy `examples/fpga/build/vivado/` to the Linux machine with Vivado (a lab server, a VM, or an AWS
FPGA developer instance), then:

```sh
cd vivado
vivado -mode batch -source build.tcl          # FPGA_PART=... JOBS=... to override
```

This writes `out/FpgaTop.bit` and, in `out/reports/`, the numbers Part 2 needs:

| Report | Contents |
| --- | --- |
| `utilization.rpt`, `utilization_hier.rpt` | LUT / FF / BRAM / DSP use, total and per module |
| `timing_summary.rpt` | whether 50 MHz is met (the script also prints the worst slack, WNS) |
| `clock_utilization.rpt`, `power.rpt`, `drc.rpt` | clocking, power estimate, design-rule checks |

If timing fails, lower the core clock: change `CLKOUT0_DIVIDE_F` in `vsrc/FpgaMmcm.v` **and**
`coreFreqMHz` in `FpgaRocketConfig` together (the UART's baud divisor depends on the latter), then
rebuild.

### 5. Program the board and watch the UART

On the machine the board is plugged into:

```sh
vivado -mode batch -source program.tcl        # or: -tclargs path/to/FpgaTop.bit
```

Open the board's USB serial port at **115200 baud, 8N1**, for example
`screen /dev/ttyUSB1 115200` on Linux (the Arty shows up as two ports; the UART is usually the
second) or `screen /dev/tty.usbserial-* 115200` on macOS. Press the red **RESET** button. You
should see `Hello world chip 0`. LEDs: LD4 = MMCM locked, LD5 = SoC out of reset, LD6 blinks
(heartbeat).

## How the design works

```
            FpgaTop (board pins)
 CLK100MHZ ──► FpgaMmcm ──► 50 MHz core clock ───────────────────────────┐
 ck_rst ─────► reset sync (held until MMCM locked) ──► SoC reset         │
                                                                         ▼
               ┌──────────────── FpgaRocketSystem ──────────────────────────┐
               │ Rocket core (RV64GC, 32 KiB L1 I$ + D$)                    │
               │   │                                                        │
               │ system bus ─► 64 KiB L2 ─► memory bus ─► FpgaBram 256 KiB  │
               │   │                                    @ 0x8000_0000       │
               │ periphery: UART @ 0x1002_0000 ──────────────────────────────┼─► uart_rxd_out (to PC)
               │            chip ID @ 0x2000, boot ROM @ 0x1_0000,          │◄─ uart_txd_in
               │            CLINT, PLIC, debug (JTAG tied off)              │
               └────────────────────────────────────────────────────────────┘
```

### Files

| Path | What it is |
| --- | --- |
| `src/FpgaConfig.scala` | `FpgaRocketConfig`: rocket-config's SoC with the FPGA changes below |
| `src/FpgaBram.scala` | `FpgaBram`: a simple TileLink RAM on the memory bus, preloaded from `bram.hex` |
| `src/FpgaTop.scala` | `FpgaRocketSystem` and `FpgaTop`, the board-level top |
| `src/FpgaMmcm.scala` | MMCM black box |
| `src/EmitFpgaTop.scala` | Verilog emission with FPGA-friendly firtool options |
| `src/FpgaFlow.scala` | the flow as Scala functions (software, emit, Verilator, Vivado bundle) |
| `vsrc/FpgaMmcm.v` | real MMCM (Xilinx `MMCME2_BASE`), for Vivado |
| `vsrc/FpgaMmcm_sim.v` | divide-by-2 MMCM model, for simulation |
| `vsrc/<name>_fpga.v` | FPGA replacements for generated `rtl/<name>` files, used by both Vivado and the Verilator sim: |
| `vsrc/EICG_wrapper_fpga.v` | latch-free replacement for rocket-chip's clock gate |
| `vsrc/rockettile_dcache_data_arrays_0_512x512_fpga.v` | D$ data array as eight byte-write block RAMs |
| `vsrc/FpgaTopTb.sv` | testbench: board clock, reset button, UART receiver, pass/timeout |
| `software/` | bare-metal `hello` that prints over UART, linker script, `.hex` converter |
| `vivado/` | `build.tcl`, `program.tcl`, `arty_a7_100t.xdc` |
| `test/src/FpgaTopSpec.scala` | Mill tests: emit Verilog; run `hello` in Verilator |

### What differs from `examples/rocket-config`

| | rocket-config (ASIC-style) | fpga |
| --- | --- | --- |
| Main memory | off-chip, over serial TileLink (TSI) | on-chip BRAM, 256 KiB |
| Program loading | host writes memory over TSI, then wakes the core | baked into the BRAM; the core starts at `0x8000_0000` |
| Printing | HTIF (simulator only) | UART pins |
| L2 | 512 KiB, 4 banks | 64 KiB, 1 bank |
| Scratchpads | 128 KiB + 64 KiB | none |
| Bus clocks | 500 MHz (nominal) | 50 MHz (real) |
| Tile clock gating | on | off (latch-gated clocks are unsafe on FPGAs) |
| Debug / JTAG | top-level JTAG port | present but tied off |
| Core | 1 huge Rocket core | same |

The core is unchanged, so cycle counts can be compared against RTL simulation in Part 2. BRAM
budget on the Arty A7-100T (about 600 KiB in total): 256 KiB main memory + 64 KiB L2 + 64 KiB L1s +
tags ≈ 400 KiB. **Utilization has not been checked yet**, because that needs a Vivado run.

### Why a new `hello`?

`examples/software/hello.c` prints through HTIF, a host/simulator protocol that has no counterpart
on a real board. `software/hello.c` prints the same line by writing to the SoC's UART. It builds
without libc (`-march=rv64imac`), so any bare-metal RISC-V GCC works. To add another program, drop
`foo.c` in `software/`, add it to `PROGRAMS` in the Makefile, and pass `foo` to `SimulateFpgaTop` or
`PrepareVivado`.

## Troubleshooting

| Symptom | Likely cause |
| --- | --- |
| `[tb] FAIL: timeout ... led=0011` | MMCM locked and reset released, but the program printed nothing: check `bram.hex` exists in the run directory and the program writes to the UART |
| `led=0000` in sim | MMCM model never locked; check `FpgaMmcm_sim.v` is in the source list |
| `%Error: ... Assertion failed ... TLMonitor` | a TileLink protocol bug; the message names the source line |
| `ClassNotFoundException: xsbt.CompilerInterface` from Mill | stale Mill server: `./mill shutdown` and retry |
| Garbled characters on a real board | baud mismatch: the core clock and `coreFreqMHz` disagree |
| Vivado: `UTLZ-1` over-utilized registers or LUTs | a generated memory was built from flip-flops instead of block RAM: look for it in `utilization_hier.rpt` and add a `vsrc/<name>_fpga.v` (as for the D$ data array). A config change that renames a memory needs a new replacement |
| Nothing on a real board | try the other USB serial port; press RESET after opening it; check LD4 and LD5 are on |

## Part 2: benchmarks

Everything here runs on `FpgaTop` in Verilator. With no board, "FPGA" numbers are emulated. Because
the FPGA runs the same RTL cycle for cycle, cycle counts on a real board would be identical; only
wall-clock time changes (cycles ÷ 50 MHz).

### riscv-tests (correctness)

```sh
./mill -i examples.fpga.runMain examples.fpga.RunRiscvTests [name-filter]
```

`software/riscv-tests/Makefile` fetches riscv-tests at a pinned commit into `build/src/` and patches
its bare-metal environment (`patch_env.py`) so each test prints `TEST PASS` or `TEST FAIL <n>` on
the UART instead of writing HTIF's `tohost`. It then builds the `-p-` tests of every suite this core
implements. The runner runs all of them on one compiled simulator, one per CPU core at a time, and
writes `build/results/riscv-tests.csv`.

| Suites | Tests | Result |
| --- | --- | --- |
| rv64ui, um, ua, uc, uf, ud, mi, si, Zba, Zbb, Zbs | 175 | **174 pass, 1 expected failure** |

The expected failure is `rv64ui-p-ma_data`. Rocket traps on misaligned loads and stores, which the
ISA allows, and the bare `-p-` environment has no handler to emulate them, so the test reports an
unexpected exception (`TEST FAIL 0x539` = 1337). It is reported as `XFAIL`; the run fails if it
ever starts passing or if any other test doesn't pass. The full suite takes about 1 minute on
8 cores.

### Resource utilization (estimate)

Without Vivado, `yosys/estimate.sh` synthesizes the same source set as `vivado/build.tcl` for
Xilinx 7-series with Yosys (`synth_xilinx`). It takes about 2.5 minutes:

```sh
./mill -i examples.fpga.runMain examples.fpga.PrepareVivado hello
examples/fpga/yosys/estimate.sh            # -> build/vivado/yosys/utilization.txt
```

| Resource | FpgaTop (Yosys 0.71) | Arty A7-100T | Use |
| --- | --- | --- | --- |
| LUTs (logic) | 41,577 | 63,400 | 66% |
| LUTs as RAM (RAM32M/RAM64M/RAM64X1S) | ~1,660 | (part of the above) | ~3% |
| Flip-flops | 16,784 | 126,800 | 13% |
| Block RAM (RAMB36 equivalent) | 96.5 | 135 | 71% |
| DSP48E1 | 19 | 240 | 8% |

**It should fit.** This is an estimate: Vivado usually maps to somewhat different counts, and there
is no place and route or timing here, so **the achieved clock is still unknown** until a Vivado run.
BRAM accounts for 256 KiB of main memory (64 RAMB36), the 64 KiB L2, the 2 × 32 KiB L1s, and tags.

### Cycle counts: FPGA vs RTL simulation

Here, the "FPGA" *is* RTL simulation of the FPGA top, so the two match exactly by construction. On a
real board the counts would also match, because the FPGA runs the same RTL cycle for cycle, with
the caveat that BRAM starts initialized while simulated registers start at zero. Comparing
against `examples/rocket-config`'s ASIC-style configuration (512 KiB L2, serial-TL memory) is
still to do. Its simulation needs VCS or a Verilator harness with `libfesvr`, which isn't set up
here.

### Embench

**Pending.** Embench needs a newlib C/math library, and the Homebrew `riscv64-elf-gcc` used so far
has none. Next step: a RISC-V toolchain with newlib.

## Next steps

- **Run on hardware** once a board is available, or port the top to an AWS F2 shell.
- **UART bootloader**, so new programs load without rebuilding the bitstream (needed for Part 2's
  many benchmarks).
- **Part 2**: riscv-tests and Embench on this top, compared against RTL simulation cycle counts.
