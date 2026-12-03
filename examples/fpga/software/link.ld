/* Everything lives in the 256 KiB BRAM at 0x80000000. */
OUTPUT_ARCH("riscv")
ENTRY(_start)

MEMORY
{
  bram (rwx) : ORIGIN = 0x80000000, LENGTH = 256K
}

SECTIONS
{
  .text : {
    *(.text.init)
    *(.text .text.*)
  } > bram

  .rodata : { *(.rodata .rodata.* .srodata .srodata.*) } > bram

  .data : {
    __global_pointer$ = . + 0x800;
    *(.sdata .sdata.* .data .data.*)
  } > bram

  .bss (NOLOAD) : {
    . = ALIGN(8);
    __bss_start = .;
    *(.sbss .sbss.* .bss .bss.* COMMON)
    . = ALIGN(8);
    __bss_end = .;
  } > bram

  __stack_top = ORIGIN(bram) + LENGTH(bram);
}
