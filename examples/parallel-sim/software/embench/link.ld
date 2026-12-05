/* Linker script for the Embench binaries.
 *
 * Based on riscv-tests' benchmarks/common/test.ld, with two changes needed
 * because Embench is built with -ffunction-sections -fdata-sections:
 *
 *  - Only crt.o's .text.init goes at 0x80000000, where Rocket's boot ROM jumps.
 *    With -ffunction-sections a benchmark function named init() also lands in
 *    a section called .text.init (statemate has one). test.ld would put it
 *    first, so the core would run init() instead of _start and trap forever.
 *    spike hides this because it starts at the ELF entry point instead.
 *  - .text.*, .rodata.*, .data.* and .bss.* input sections are placed
 *    explicitly instead of being left to the linker's orphan placement.
 */
OUTPUT_ARCH("riscv")
ENTRY(_start)

SECTIONS
{
  . = 0x80000000;
  .text.init : { KEEP(*crt.o(.text.init)) }

  . = ALIGN(0x1000);
  .tohost : { *(.tohost) }

  . = ALIGN(0x1000);
  .text : { *(.text .text.*) }
  .rodata : { *(.rodata .rodata.*) }

  .data : { *(.data .data.*) }
  .sdata : {
    __global_pointer$ = . + 0x800;
    *(.srodata.cst16) *(.srodata.cst8) *(.srodata.cst4) *(.srodata.cst2) *(.srodata*)
    *(.sdata .sdata.* .gnu.linkonce.s.*)
  }

  .sbss : {
    *(.sbss .sbss.* .gnu.linkonce.sb.*)
    *(.scommon)
  }
  .bss : { *(.bss .bss.*) *(COMMON) }

  .tdata : {
    _tdata_begin = .;
    *(.tdata .tdata.*)
    _tdata_end = .;
  }
  .tbss : {
    *(.tbss .tbss.*)
    _tbss_end = .;
  }

  _end = .;
}
