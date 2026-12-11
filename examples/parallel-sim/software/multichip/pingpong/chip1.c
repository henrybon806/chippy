// Chip 1 of the two-chip ping-pong: waits for each number from chip 0 and
// sends back work(x). It prints nothing: both chips' output goes to the same
// stdout, and chip 0 prints at the same moment. The run only passes if this
// program also exits 0.
#include "../mailbox.h"

int main(void) {
  volatile uint64_t *mine = MAILBOX(1), *peer = MAILBOX(0);
  for (uint32_t r = 1; r <= ROUNDS; r++) {
    uint64_t m;
    while (((m = mine[0]) >> 32) != (PING_TAG | r))
      ;
    peer[0] = msg(PONG_TAG, r, work(payload_of(m)));
  }
  return 0;
}
