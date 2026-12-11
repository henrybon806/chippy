// chip 1: gets each number and sends back work(x). doesnt print anything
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
