#!/usr/bin/env python3
"""makes riscv-tests print TEST PASS or TEST FAIL on the uart instead of writing tohost

usage: patch_env.py <riscv-tests>/env/p/riscv_test.h
"""
import sys

OLD = """  write_tohost:                                                         \\
        sw TESTNUM, tohost, t5;                                         \\
        sw zero, tohost + 4, t5;                                        \\
        j write_tohost;                                                 \\
"""

LINES = [
    "  write_tohost:",
    "        li t5, 0x10020000;", # uart
    "        li t6, 1;",
    "        sw t6, 8(t5);", # turn on tx
    "        la a1, fpga_msg_pass;",
    "        li t6, 1;",
    "        beq TESTNUM, t6, 82f;",
    "        la a1, fpga_msg_fail;",
    "82:     lbu a2, 0(a1);", # print the message
    "        beqz a2, 84f;",
    "83:     lw t6, 0(t5);",
    "        bltz t6, 83b;", # wait if fifo is full
    "        sw a2, 0(t5);",
    "        addi a1, a1, 1;",
    "        j 82b;",
    "84:     li t6, 1;",
    "        beq TESTNUM, t6, 87f;",
    "        li a3, 60;", # on fail print test number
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
    "87:     lw t6, 0(t5);", # newline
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
        return
    if OLD not in src:
        sys.exit(f"{path}: write_tohost block not found; riscv-tests changed?")
    open(path, "w").write(src.replace(OLD, NEW))


if __name__ == "__main__":
    main()
