# test program that just exits with EXIT_CODE

#ifndef EXIT_CODE
#define EXIT_CODE 0
#endif

  .section .text.init
  .globl _start
_start:
  li t0, (EXIT_CODE << 1) | 1
  la t1, tohost
  sd t0, 0(t1)
1: j 1b

  .section .tohost, "aw", @progbits
  .align 6
  .globl tohost
tohost: .dword 0
  .align 6
  .globl fromhost
fromhost: .dword 0
