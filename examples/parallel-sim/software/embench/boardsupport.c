/* embench board support. prints mcycle and minstret around the timed part */

#include "support.h"

int printf (const char *fmt, ...);

static unsigned long start_cycle, start_instret;

static inline unsigned long read_mcycle (void)
{
  unsigned long v;
  __asm__ volatile ("csrr %0, mcycle" : "=r"(v));
  return v;
}

static inline unsigned long read_minstret (void)
{
  unsigned long v;
  __asm__ volatile ("csrr %0, minstret" : "=r"(v));
  return v;
}

void initialise_board (void) {}

void __attribute__ ((noinline)) start_trigger (void)
{
  start_instret = read_minstret ();
  start_cycle = read_mcycle ();
}

void __attribute__ ((noinline)) stop_trigger (void)
{
  unsigned long cycles = read_mcycle () - start_cycle;
  unsigned long instret = read_minstret () - start_instret;
  printf ("mcycle = %lu\nminstret = %lu\n", cycles, instret);
}
