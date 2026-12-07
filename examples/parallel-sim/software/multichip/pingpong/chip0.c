// Chip 0 of the two-chip ping-pong: sends ROUNDS numbers to chip 1, checks
// each reply, and prints the average round-trip time over the link.
#include <stdio.h>
#include "../mailbox.h"

int main(void) {
  volatile uint64_t *mine = MAILBOX(0), *peer = MAILBOX(1);
  uint64_t start = read_mcycle();
  for (uint32_t r = 1; r <= ROUNDS; r++) {
    uint32_t x = r * 1000u + 7u;
    peer[0] = msg(PING_TAG, r, x);
    uint64_t m;
    while (((m = mine[0]) >> 32) != (PONG_TAG | r))
      ;
    if (payload_of(m) != work(x)) {
      printf("chip0: round %u: got %u, expected %u\n", r, payload_of(m), work(x));
      return 1;
    }
  }
  uint64_t cycles = read_mcycle() - start;
  printf("chip0: %d round trips over the chip-to-chip link\n", ROUNDS);
  printf("roundtrip_cycles = %lu\n", (unsigned long)(cycles / ROUNDS));
  return 0;
}
