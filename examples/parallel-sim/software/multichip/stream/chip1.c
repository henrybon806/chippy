// chip 1: adds up the data from chip 0 and sends back the sum
#include "../mailbox.h"

#define STREAM_ROUNDS 4

int main(void) {
  volatile uint64_t *mine = MAILBOX(1), *peer = MAILBOX(0);
  for (uint32_t r = 1; r <= STREAM_ROUNDS; r++) {
    uint64_t m;
    while (((m = mine[0]) >> 32) != (PING_TAG | r))
      ;
    uint32_t sum = 0;
    for (uint32_t i = 0; i < payload_of(m); i++) sum += (uint32_t)mine[1 + i];
    peer[0] = msg(PONG_TAG, r, sum);
  }
  return 0;
}
