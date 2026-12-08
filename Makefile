# Generate Verilog code
doit:
	sbt run

# Run the test
test:
	$(MAKE) CC=riscv64-unknown-elf -C tests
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

# Synthesize, place and route, and write a bitstream with Vivado in Docker
# Set VIVADO_IMAGE to the image that contains your Vivado installation
VIVADO_IMAGE ?= vivado:local

bit: nexys
	@mkdir -p build/vivado
	docker run --rm --platform linux/amd64 -v "$(PWD)":/work -w /work $(VIVADO_IMAGE) \
		vivado -mode batch -source vivado/build.tcl -journal build/vivado/vivado.jou -log build/vivado/vivado.log

# Program the board, this has to run on the macOS host because Docker has no USB access
prog:
	openFPGALoader -b nexys_a7_100 build/vivado/Nexys4Top.bit
