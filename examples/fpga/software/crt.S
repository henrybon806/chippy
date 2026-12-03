// Minimal bare-metal startup for FpgaTop.
// The core resets straight to 0x80000000 (start of BRAM), which is _start.
  .section .text.init
  .globl _start
_start:
  // Only hart 0 runs the program; any other hart parks.
  csrr  t0, mhartid
  bnez  t0, park

  // Catch traps in a tight loop instead of running off into garbage.
  la    t0, trap
  csrw  mtvec, t0

  .option push
  .option norelax
  la    gp, __global_pointer$
  .option pop
  la    sp, __stack_top

  // Zero .bss
  la    t0, __bss_start
  la    t1, __bss_end
1:
  bgeu  t0, t1, 2f
  sd    zero, 0(t0)
  addi  t0, t0, 8
  j     1b
2:
  call  main
  call  exit_loop

park:
  wfi
  j     park

  .align 2
trap:
  j     trap
