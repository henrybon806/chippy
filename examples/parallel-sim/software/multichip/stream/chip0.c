// Chip 0 of the two-chip stream: each round writes WORDS 64-bit words into
// chip 1's mailbox over the link, then a message saying how many. Chip 1
// replies with their sum. Prints the cycles per round, to compare link widths.
#include <stdio.h>
#include "../mailbox.h"

#define WORDS 256 // 2 KiB, half the mailbox
#define STREAM_ROUNDS 4

int main(void) {
  volatile uint64_t *mine = MAILBOX(0), *peer = MAILBOX(1);
  uint64_t start = read_mcycle();
  for (uint32_t r = 1; r <= STREAM_ROUNDS; r++) {
    uint32_t sum = 0;
    for (uint32_t i = 0; i < WORDS; i++) {
      uint64_t v = (uint64_t)r * 1000003u + i;
      peer[1 + i] = v;
      sum += (uint32_t)v;
    }
    peer[0] = msg(PING_TAG, r, WORDS);
    uint64_t m;
    while (((m = mine[0]) >> 32) != (PONG_TAG | r))
      ;
    if (payload_of(m) != sum) {
      printf("chip0: round %u: chip 1 summed %u, expected %u\n", r, payload_of(m), sum);
      return 1;
    }
  }
  uint64_t cycles = read_mcycle() - start;
  printf("chip0: sent %d bytes %d times over the chip-to-chip link\n", WORDS * 8, STREAM_ROUNDS);
  printf("stream_bytes = %d\n", WORDS * 8);
  printf("stream_cycles = %lu\n", (unsigned long)(cycles / STREAM_ROUNDS));
  return 0;
}
