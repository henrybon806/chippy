// Tiny driver for the SiFive UART at 0x10020000 (see FpgaRocketConfig).
#ifndef FPGA_UART_H
#define FPGA_UART_H

#include <stdint.h>

#define UART_BASE   0x10020000UL
#define UART_TXDATA (*(volatile uint32_t *)(UART_BASE + 0x00))
#define UART_TXCTRL (*(volatile uint32_t *)(UART_BASE + 0x08))
#define UART_RXCTRL (*(volatile uint32_t *)(UART_BASE + 0x0c))
#define UART_DIV    (*(volatile uint32_t *)(UART_BASE + 0x18))

#define UART_TXFULL (1u << 31)

// The hardware resets the baud divisor to (bus clock / 115200), so only the
// transmitter and receiver need enabling.
static inline void uart_init(void) {
  UART_TXCTRL = 1;  // txen, 1 stop bit
  UART_RXCTRL = 1;  // rxen
}

static inline void uart_putc(char c) {
  while (UART_TXDATA & UART_TXFULL) {}
  UART_TXDATA = (uint8_t)c;
}

static inline void uart_puts(const char *s) {
  while (*s) {
    if (*s == '\n') uart_putc('\r');
    uart_putc(*s++);
  }
}

static inline void uart_putdec(long v) {
  char buf[24];
  int i = 0;
  if (v < 0) { uart_putc('-'); v = -v; }
  do { buf[i++] = '0' + (v % 10); v /= 10; } while (v);
  while (i) uart_putc(buf[--i]);
}

#endif
