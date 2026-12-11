// Shared by the two-chip ping-pong programs. Each chip has a small mailbox
// RAM (MultiChip.scala: mailboxBase), and the chip-to-chip link maps the other
// chip's mailbox into this chip's address space, so a plain store to
// MAILBOX(peer) lands in the other chip's RAM.
#include <stdint.h>

#define MAILBOX(chip) ((volatile uint64_t *)(0x40000000UL + (uint64_t)(chip) * 0x01000000UL))

// A message is one 64-bit store, so it arrives whole: a tag and a round number
// in the top half, the payload in the bottom half. The tag means stale RAM
// contents at power-on can't be mistaken for a message.
#define PING_TAG 0xC0DE0000u
#define PONG_TAG 0xF00D0000u
#define ROUNDS 16

static inline uint64_t msg(uint32_t tag, uint32_t round, uint32_t payload) {
  return ((uint64_t)(tag | round) << 32) | payload;
}

static inline uint32_t payload_of(uint64_t m) { return (uint32_t)m; }

// What chip 1 computes on each payload, so chip 0 can check the reply.
static inline uint32_t work(uint32_t x) { return x * 3u + 1u; }

static inline uint64_t read_mcycle(void) {
  uint64_t c;
  asm volatile("csrr %0, mcycle" : "=r"(c));
  return c;
}
