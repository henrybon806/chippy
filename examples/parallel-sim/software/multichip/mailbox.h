// shared by the two chip programs. writing to MAILBOX(peer) goes to the other chip
#include <stdint.h>

#define MAILBOX(chip) ((volatile uint64_t *)(0x40000000UL + (uint64_t)(chip) * 0x01000000UL))

// a message is one 64 bit write: tag and round on top, data on the bottom
#define PING_TAG 0xC0DE0000u
#define PONG_TAG 0xF00D0000u
#define ROUNDS 16

static inline uint64_t msg(uint32_t tag, uint32_t round, uint32_t payload) {
  return ((uint64_t)(tag | round) << 32) | payload;
}

static inline uint32_t payload_of(uint64_t m) { return (uint32_t)m; }

// what chip 1 does to each number
static inline uint32_t work(uint32_t x) { return x * 3u + 1u; }

static inline uint64_t read_mcycle(void) {
  uint64_t c;
  asm volatile("csrr %0, mcycle" : "=r"(c));
  return c;
}
