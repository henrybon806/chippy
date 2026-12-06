// FPGA version of examples/software/hello.c.
//
// The original prints through HTIF (a simulator-only channel); this one
// prints the same line over the SoC's UART so it works on real hardware.
#include <stdint.h>
#include "uart.h"

#define CHIP_ID_ADDR 0x2000

// Written once hello is done; the testbench and Part 2 benchmarks can watch
// for it. Not read by anything on the board itself.
volatile uint64_t fpga_done;

int main(void) {
  uart_init();
  int chip_id = (int)*(volatile uint64_t *)CHIP_ID_ADDR;
  uart_puts("Hello world chip ");
  uart_putdec(chip_id);
  uart_puts("\n");
  return 0;
}

// Called by crt.S when main returns: flag completion, then idle.
void exit_loop(void) {
  fpga_done = 1;
  for (;;) __asm__ volatile("wfi");
}
