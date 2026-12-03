# FPGA Emulation Example

Owner: Evan · Branch: `feat/fpga` · See `project.md` §3.

This example ports the Chippy Rocket SoC from `examples/rocket-config` to an FPGA top and runs a
"hello world" program on it, printing over UART.

## Target

| | |
| --- | --- |
| Board | **None yet.** Paper target: Digilent Arty A7-100T (`xc7a100tcsg324-1`) |
| Vivado version | **None yet.** Scripts are written for Vivado 2023.2+ in batch mode (Linux). |
| Verification | Verilator RTL simulation of the full FPGA top on macOS/Linux |
| Later options | AWS EC2 F2 instance, or a borrowed physical board |

We have no FPGA board and no Vivado install yet, so Part 1 is verified in simulation: the exact
design that would go on the FPGA (MMCM, reset, BRAM, UART pins) is simulated cycle by cycle in
Verilator, and a testbench decodes the UART TX pin. The Vivado scripts are included so the same
design can go to a board or AWS later without changes to the RTL.

The rest of this README is filled in as the pieces land.
