# Generate Verilog code
doit:
	sbt run

# RISC-V toolchain prefix, override it if yours is named differently, e.g.
#   make test CC=riscv-none-elf     xPack toolchain
#   make test CC=riscv64-elf        Homebrew toolchain
CC = riscv-none-elf

# Run the test
test:
	$(MAKE) CC=$(CC) -C tests
	sbt test

slides:
	marp --allow-local-files --pdf README.md
	open README.pdf

clean:
	@rm -rf build generated
	git clean -fd


# Generate Verilog for the Nexys 4 DDR board top level and check the pin assignments
nexys:
	sbt "runMain Nexys4Top"
	python3 vivado/check_xdc.py

basys:
	sbt "runMain Basys3Top"
	python3 vivado/check_xdc.py


# Synthesize, place and route, and write a bitstream with Vivado in Docker
# The image is detected automatically, override with: make bit VIVADO_IMAGE=repo:tag
VIVADO_IMAGE ?= $(shell docker images --format '{{.Repository}}:{{.Tag}}' 2>/dev/null | grep -i -m1 vivado)

nexys_bit: nexys
	@mkdir -p build/vivado
	@command -v docker >/dev/null || { echo "ERROR: docker not found. Install Docker Desktop or OrbStack."; exit 1; }
	@test -n "$(VIVADO_IMAGE)" || { echo "ERROR: no Vivado image found. Run 'docker images', then: make bit VIVADO_IMAGE=repository:tag"; exit 1; }
	@echo "Building with $(VIVADO_IMAGE), this is slow the first time"
	docker run --rm --platform linux/amd64 --mac-address="ba:a5:c4:cc:a0:72" -v "$(PWD)":/work -w /work $(VIVADO_IMAGE) \
		vivado -mode batch -source vivado/nexys4.tcl -journal build/vivado/vivado.jou -log build/vivado/vivado.log

basys_bit: basys
	@mkdir -p build/vivado
	@command -v docker >/dev/null || { echo "ERROR: docker not found. Install Docker Desktop or OrbStack."; exit 1; }
	@test -n "$(VIVADO_IMAGE)" || { echo "ERROR: no Vivado image found. Run 'docker images', then: make bit VIVADO_IMAGE=repository:tag"; exit 1; }
	@echo "Building with $(VIVADO_IMAGE), this is slow the first time"
	docker run --rm --platform linux/amd64 --mac-address="ba:a5:c4:cc:a0:72" -v "$(PWD)":/work -w /work $(VIVADO_IMAGE) \
		vivado -mode batch -source vivado/basys3.tcl -journal build/vivado/vivado.jou -log build/vivado/vivado.log

# Program the board, this has to run on the macOS host because Docker has no USB access (needs sudo)
nexys_prog:
	sudo openFPGALoader -b nexys_a7_100 build/vivado/Nexys4Top.bit

basys_prog:
	sudo openFPGALoader -b basys3 build/vivado/Basys3Top.bit