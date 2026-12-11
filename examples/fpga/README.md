# fpga

The rocket chip changed so it can run on an fpga (arty a7-100t). We didnt have a board so it was tested in simulation, and vivado built it at 50mhz.

How to run it is in explanations.md at the top of the repo.

| | |
|---|---|
| riscv-tests | 174 / 175 pass (1 expected fail) |
| luts | 35024 / 63400 (55%) |
| block ram | 104.5 / 135 (77%) |
| clock | 50 mhz, timing met |
