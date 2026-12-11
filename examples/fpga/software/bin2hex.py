#!/usr/bin/env python3
"""turns a .bin into a hex file for the bram, one 64 bit word per line

usage: bin2hex.py <input.bin> <output.hex> [bram_bytes]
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
