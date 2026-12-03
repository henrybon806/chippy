#################################
# riscv-tests for FpgaTop
#################################
# Fetches riscv-tests at a pinned commit into ../../build/src/riscv-tests,
# patches its physical-memory environment to report over the UART
# (patch_env.py), and builds the "-p-" tests of every suite this core
# implements. Output: ../../build/riscv-tests/<suite>-p-<test>.{elf,hex}
#
#   make -C examples/fpga/software/riscv-tests          # build all
#   make -C examples/fpga/software/riscv-tests list     # print test names

FPGA_DIR   := $(abspath ../..)
SRC        := $(FPGA_DIR)/build/src/riscv-tests
OUT        := $(FPGA_DIR)/build/riscv-tests
SOFTWARE   := $(abspath ..)

RISCV_TESTS_URL    := https://github.com/riscv-software-src/riscv-tests.git
RISCV_TESTS_COMMIT := 9117a35d5a906a1380d50d4d6b87be5e6d29be82

TARGET ?= $(shell command -v riscv64-unknown-elf-gcc >/dev/null 2>&1 && echo riscv64-unknown-elf || echo riscv64-elf)
GCC     = $(TARGET)-gcc
OBJCOPY = $(TARGET)-objcopy
GCC_OPTS = -static -mcmodel=medany -fvisibility=hidden -nostdlib -nostartfiles \
           -Wl,--no-warn-rwx-segments

# Suites the "huge" Rocket core implements (RV64GC + Zba/Zbb/Zbs).
SUITES := rv64ui rv64um rv64ua rv64uc rv64uf rv64ud rv64mi rv64si \
          rv64uzba rv64uzbb rv64uzbs

.DEFAULT_GOAL := all
.SECONDARY:
.PHONY: all list fetch clean

$(SRC)/.patched:
	rm -rf $(SRC)
	git clone -q $(RISCV_TESTS_URL) $(SRC)
	git -C $(SRC) checkout -q $(RISCV_TESTS_COMMIT)
	git -C $(SRC) submodule update -q --init env
	python3 patch_env.py $(SRC)/env/p/riscv_test.h
	touch $@

fetch: $(SRC)/.patched

# Test lists come from riscv-tests' own Makefrags (rv64ui_sc_tests, ...).
ifneq ($(wildcard $(SRC)/.patched),)
src_dir := $(SRC)/isa
$(foreach s,$(SUITES),$(eval include $(SRC)/isa/$(s)/Makefrag))
TESTS := $(foreach s,$(SUITES),$(addprefix $(s)-p-,$($(s)_sc_tests)))
endif

# -march per suite, as in riscv-tests' isa/Makefile.
march = $(strip $(if $(findstring rv64uzba,$1),rv64g_zba,\
                $(if $(findstring rv64uzbb,$1),rv64g_zbb,\
                $(if $(findstring rv64uzbs,$1),rv64g_zbs,\
                $(if $(findstring rv64uc,$1),rv64gc,rv64g)))))

all: fetch
	$(MAKE) $(addprefix $(OUT)/,$(addsuffix .hex,$(TESTS)))

list: fetch
	@echo $(TESTS) | tr ' ' '\n'

$(OUT)/%.elf: $(SRC)/.patched
	@mkdir -p $(OUT)
	$(eval suite := $(word 1,$(subst -p-, ,$*)))
	$(eval test := $(word 2,$(subst -p-, ,$*)))
	$(GCC) -march=$(call march,$(suite)) -mabi=lp64d $(GCC_OPTS) \
	  -I$(SRC)/env/p -I$(SRC)/isa/macros/scalar -T$(SRC)/env/p/link.ld \
	  $(SRC)/isa/$(suite)/$(test).S -o $@

$(OUT)/%.bin: $(OUT)/%.elf
	$(OBJCOPY) -O binary $< $@

$(OUT)/%.hex: $(OUT)/%.bin
	python3 $(SOFTWARE)/bin2hex.py $< $@

clean:
	rm -rf $(OUT)
