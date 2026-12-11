// hello but prints over the uart instead of htif
#include <stdint.h>
#include "uart.h"

#define CHIP_ID_ADDR 0x2000

// set when done so the testbench can see it
volatile uint64_t fpga_done;

int main(void) {
  uart_init();
  int chip_id = (int)*(volatile uint64_t *)CHIP_ID_ADDR;
  uart_puts("Hello world chip ");
  uart_putdec(chip_id);
  uart_puts("\n");
  return 0;
}

// called when main returns
void exit_loop(void) {
  fpga_done = 1;
  for (;;) __asm__ volatile("wfi");
}
