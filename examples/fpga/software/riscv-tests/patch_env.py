#!/usr/bin/env python3
"""Make riscv-tests report over the FpgaTop UART instead of HTIF `tohost`.

riscv-tests' physical-memory environment (env/p/riscv_test.h) ends every test
by spinning on writes to `tohost`, which only a simulator host (HTIF) reads.
A real FPGA has no such host, so this rewrites that one spot to print the
result on the UART at 0x10020000:

    TEST PASS
    TEST FAIL <TESTNUM as 16 hex digits>

TESTNUM uses riscv-tests' own encoding: (failing test case << 1) | 1, with
1337 or'ed in for an unexpected exception. Everything else in the
environment is left as is.

Usage: patch_env.py <riscv-tests>/env/p/riscv_test.h   (edits in place)
"""
import sys

OLD = """  write_tohost:                                                         \\
        sw TESTNUM, tohost, t5;                                         \\
        sw zero, tohost + 4, t5;                                        \\
        j write_tohost;                                                 \\
"""

LINES = [
    "  write_tohost:",
    "        li t5, 0x10020000;",          # UART base
    "        li t6, 1;",
    "        sw t6, 8(t5);",               # txctrl.txen = 1
    "        la a1, fpga_msg_pass;",
    "        li t6, 1;",
    "        beq TESTNUM, t6, 82f;",
    "        la a1, fpga_msg_fail;",
    "82:     lbu a2, 0(a1);",              # print the message string
    "        beqz a2, 84f;",
    "83:     lw t6, 0(t5);",
    "        bltz t6, 83b;",               # wait while TX FIFO full
    "        sw a2, 0(t5);",
    "        addi a1, a1, 1;",
    "        j 82b;",
    "84:     li t6, 1;",
    "        beq TESTNUM, t6, 87f;",
    "        li a3, 60;",                  # on failure: TESTNUM in hex
    "85:     srl a2, TESTNUM, a3;",
    "        andi a2, a2, 15;",
    "        addi a2, a2, 48;",
    "        li t6, 58;",
    "        blt a2, t6, 86f;",
    "        addi a2, a2, 39;",
    "86:     lw t6, 0(t5);",
    "        bltz t6, 86b;",
    "        sw a2, 0(t5);",
    "        addi a3, a3, -4;",
    "        bgez a3, 85b;",
    "87:     lw t6, 0(t5);",               # newline
    "        bltz t6, 87b;",
    "        li a2, 10;",
    "        sw a2, 0(t5);",
    "88:     j 88b;",
    "        .pushsection .rodata;",
    "fpga_msg_pass: .asciz \"TEST PASS\";",
    "fpga_msg_fail: .asciz \"TEST FAIL \";",
    "        .popsection;",
]
NEW = "".join(f"{line:<72}\\\n" for line in LINES)


def main() -> None:
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    path = sys.argv[1]
    src = open(path).read()
    if "fpga_msg_pass" in src:
        return  # already patched
    if OLD not in src:
        sys.exit(f"{path}: write_tohost block not found; riscv-tests changed?")
    open(path, "w").write(src.replace(OLD, NEW))


if __name__ == "__main__":
    main()
