# builds programs for FpgaTop (.elf, .hex, .dump)
# uses riscv64-unknown-elf or riscv64-elf, whichever is installed

TARGET ?= $(shell command -v riscv64-unknown-elf-gcc >/dev/null 2>&1 && echo riscv64-unknown-elf || echo riscv64-elf)

GCC     = $(TARGET)-gcc
OBJCOPY = $(TARGET)-objcopy
OBJDUMP = $(TARGET)-objdump

# no fpu or libc needed
ARCHFLAGS = -march=rv64imac_zicsr -mabi=lp64 -mcmodel=medany
CFLAGS    = $(ARCHFLAGS) -std=gnu99 -O2 -Wall -ffreestanding -fno-builtin -nostdlib -nostartfiles
LDFLAGS   = $(ARCHFLAGS) -nostdlib -nostartfiles -T link.ld -Wl,--no-warn-rwx-segments

BRAM_BYTES = 262144

PROGRAMS = hello

.DEFAULT_GOAL := default
.PHONY: default clean dumps
.SECONDARY:

default: $(addsuffix .hex, $(PROGRAMS))
dumps: $(addsuffix .dump, $(PROGRAMS))

%.elf: crt.S %.c uart.h link.ld
	$(GCC) $(CFLAGS) $(LDFLAGS) crt.S $*.c -o $@

%.bin: %.elf
	$(OBJCOPY) -O binary $< $@

%.hex: %.bin bin2hex.py
	python3 bin2hex.py $< $@ $(BRAM_BYTES)

%.dump: %.elf
	$(OBJDUMP) -D $< > $@

clean:
	rm -f *.elf *.bin *.hex *.dump
