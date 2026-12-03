#!/usr/bin/env python3
"""Convert a flat binary into a $readmemh file for the FPGA BRAM.

Each output line is one 64-bit word, least significant byte first in memory
(RISC-V is little-endian), so byte 0 of the binary is bits [7:0] of line 0.
The file is padded with zeros to the full BRAM depth so that every BRAM word
has a defined initial value.

Usage: bin2hex.py <input.bin> <output.hex> [bram_bytes]
"""
import sys


def main() -> None:
    if len(sys.argv) not in (3, 4):
        sys.exit(__doc__)
    src, dst = sys.argv[1], sys.argv[2]
    bram_bytes = int(sys.argv[3], 0) if len(sys.argv) == 4 else 256 * 1024

    data = open(src, "rb").read()
    if len(data) > bram_bytes:
        sys.exit(f"{src} is {len(data)} bytes; BRAM is only {bram_bytes}")
    data += b"\0" * (bram_bytes - len(data))

    with open(dst, "w") as out:
        for i in range(0, len(data), 8):
            word = int.from_bytes(data[i : i + 8], "little")
            out.write(f"{word:016x}\n")


if __name__ == "__main__":
    main()
