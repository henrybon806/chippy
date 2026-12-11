# parallel sim

Runs a bunch of chip simulations at the same time, each one a different cache setup or program. It also has a two chip version where two rocket chips talk over a link.

How to run it is in explanations.md at the top of the repo.

## speedup

![speedup](results/speedup.png)

## cache sweep

![l1 sweep](results/l1_sweep.png)

![per benchmark](results/per_benchmark.png)

full table: results/summary.md

## two chips (link width)

| link wires | round trip (cycles) | 2kb + reply (cycles) |
|---:|---:|---:|
| 1 | 784 | 111298 |
| 4 | 231 | 36619 |
| 8 | 159 | 25024 |
| 32 | 117 | 17306 |
