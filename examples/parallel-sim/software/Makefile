# test binaries. exit0 passes, exit3 fails

GCC = riscv64-unknown-elf-gcc
FLAGS = -march=rv64imac -mabi=lp64 -nostdlib -nostartfiles -static -T link.ld

.PHONY: default clean
default: exit0.riscv exit3.riscv

exit%.riscv: exit.S link.ld
	$(GCC) $(FLAGS) -DEXIT_CODE=$* exit.S -o $@

clean:
	rm -f *.riscv
