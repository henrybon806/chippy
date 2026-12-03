# Scoping: multiple chiplets on one FPGA, and UCIe link emulation

Status: **plan only**, nothing here is built yet. It covers `project.md` §3, FPGA Part 2's last
bullet, and goal (c) in the mentor's original description. It builds on `examples/fpga` (Part 1).

## 1. Where we start from

- `FpgaTop` runs one Rocket SoC ("chiplet") from BRAM and talks over UART. It is verified in
  Verilator, with 174/175 riscv-tests passing.
- `examples/rocket-config`'s SoC already has a **serial TileLink** port (`testchipip`'s
  `TLSerdesser`). This is how Chipyard chips reach off-chip memory and **each other**.
  Chipyard's `WithMultiChipSerialTL(0, 1)` (in `chipyard/src/main/scala/harness/MultiHarnessBinders.scala`)
  connects two chips' serial-TL ports in simulation, and `TetheredChipLikeRocketConfig` uses it. So
  a working chip-to-chip link format already exists. We wire it up on the FPGA; we don't invent it.
- Iris (the Chippy-based chiplet project) has UCIe interfaces. Check there before writing our own
  UCIe model.

## 2. Multiple chiplets on one FPGA

### Design

```
 FpgaMultiTop
 ┌───────────────────────────────────────────────────────────────┐
 │  chiplet 0 (FpgaRocketSystem, chip_id=0, own BRAM, own UART)  │
 │      serial-TL ⇄ LinkModel ⇄ serial-TL                       │
 │  chiplet 1 (FpgaRocketSystem, chip_id=1, own BRAM)            │
 │      ...                                                      │
 │  chiplet N-1                                                  │
 │  UART mux: one board UART, lines tagged with chip id          │
 └───────────────────────────────────────────────────────────────┘
```

1. **N copies of the SoC** with the `chip_id` pin tied to 0..N-1 (the hook `hello` already reads).
   Each gets its own BRAM image, so **each chiplet runs its own binary**, matching the
   multi-chiplet simulation goal (component 2).
2. **Keep the serial-TL port** in the FPGA config (Part 1 removed it) and give each chiplet's
   memory map a window into its neighbour's memory, as Chipyard's tethered configs do.
3. **Links between chiplets**: start with a direct wire (as `WithMultiChipSerialTL` does), then
   swap in the UCIe link model from §3. Topologies to try: 2 chiplets, a ring, a 2D mesh.
4. **Output**: one UART per chiplet doesn't scale to the board's single USB-UART. A small
   arbiter tags each line with the chip id, or uses a per-chiplet MMIO "mailbox" that chiplet 0
   forwards.
5. **Loading**: N binaries × rebuilding bitstreams is too slow. This needs the UART (or JTAG)
   bootloader listed in Part 1's next steps, or Vivado's `updatemem` to swap BRAM contents in an
   existing bitstream without re-running place and route.

### How many chiplets fit?

One "huge" Rocket chiplet as configured in Part 1 is the unit. The Yosys estimate in `README.md`
puts it at about **43K LUTs, 17K FFs, 96.5 RAMB36 and 19 DSPs**, including 256 KiB of BRAM main
memory. **A Vivado run is needed to confirm these numbers.** Chiplet counts below are by LUTs and
BRAM, leaving about 30% headroom for links and routing:

| FPGA | LUTs | BRAM | Rough chiplet count | Notes |
| --- | --- | --- | --- | --- |
| Arty A7-100T (`xc7a100t`) | 63K | 135 × 36Kb | 1 | Part 1 target; too small for multi-chiplet |
| VCU118 (`xcvu9p`) | 1.18M | 2,160 × 36Kb | ~10+ | Chipyard-supported board; needs a paid Vivado license |
| AWS F2 (Virtex UltraScale+) | ~1M+ | thousands | ~10+ | rentable; no board to buy |

To fit more, shrink each chiplet: a "small" or "medium" Rocket (no FPU, smaller L1s), a smaller or
no L2, and less BRAM per chiplet. Each of these is one config fragment.

**Beyond what fits:** the mentor's "multiplex addressing an arbitrary number of chiplets over a
single FPGA" points at FireSim-style **time-multiplexing**. One physical chiplet copy simulates
several logical chiplets in turn, with their state swapped in and out. That's a research-scale
effort; treat it as a stretch goal after the static N-copy version works.

## 3. Emulating UCIe links

UCIe stacks a protocol layer (streaming or PCIe/CXL flits), a die-to-die adapter (link
management, CRC and retry), and a physical layer (lanes, data rate). For architecture
exploration we don't need the electrical layer. We need a link that behaves like UCIe **as seen by
the chiplets**: latency, bandwidth, flow control, and optionally errors and retry.

### Proposed `UCIeLinkModel` (Chisel, in `examples/fpga` or `chippy/src/fpga/`)

| Parameter | Models | Implementation |
| --- | --- | --- |
| `lanes`, `bitsPerLanePerCycle` | link width × data rate → bandwidth | width conversion, plus a throttle that issues at most k flits per n cycles |
| `latencyCycles` | adapter + PHY + channel latency | a fixed-depth pipeline / delay queue |
| `creditDepth` | receiver buffering and flow control | credit counter (testchipip's credited source-sync phits already do this) |
| `ber`, `retry` (later) | link errors and replay | an LFSR flips bits; CRC check plus a replay buffer |
| clock ratio | chiplets on different clocks | async FIFO between two clock domains |

It sits between two serial-TL ports, so TileLink traffic between chiplets flows through it
unchanged. Validate the model in Verilator first: the same Verilator flow as Part 1, with a
traffic test that checks bandwidth and latency against the parameters. Then run it on the FPGA,
where it is cycle-exact with the simulation.

### Experiments it enables

- Cross-chiplet memory access latency and bandwidth as functions of the UCIe parameters
  (microbenchmarks over serial-TL).
- Split workloads (for example, Embench kernels or a producer/consumer pair) across chiplets, and
  measure the slowdown against link latency.
- Combined with Henry's sweep tooling: sweep link parameters × chiplet configs × workloads, using
  Verilator for breadth and the FPGA for long runs.

## 4. Suggested order and rough effort

| # | Step | Effort | Depends on |
| --- | --- | --- | --- |
| 1 | UART bootloader (load binaries without rebuilding) | 2–3 days | Part 1 |
| 2 | Two chiplets on one FPGA top, direct serial-TL wire, different binaries; Verilator | 3–5 days | 1 |
| 3 | `UCIeLinkModel` (latency, bandwidth, credits) plus a traffic test | ~1 week | 2 |
| 4 | Vivado run on a large FPGA (VCU118 or AWS F2): fit, timing, run | 1 week | Vivado access |
| 5 | N chiplets plus topologies; integrate with the sweep tooling | 1–2 weeks | 3, Henry's sweep API |
| 6 | Errors and retry, different chiplet clocks | stretch | 3 |
| 7 | Time-multiplexed chiplets (FireSim-style) | stretch / research | 5 |

## 5. Open questions for Rohan

1. Is there a VCU118 (or other large FPGA) we can use, or AWS credits? The Arty can't hold more than
   one chiplet.
2. Should we reuse Iris's UCIe blocks, or build a standalone behavioural link model?
3. Which link metrics matter most for Iris: latency, bandwidth, or error/retry behaviour?
