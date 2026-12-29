# Generate Verilog code
doit:
	sbt run

# RISC-V toolchain prefix, override it if yours is named differently, e.g.
#   make test CC=riscv-none-elf     xPack toolchain
#   make test CC=riscv64-elf        Homebrew toolchain
CC = riscv-none-elf
#CC = riscv64-elf

# Run the test
test: build/blinkfast.out build/hellofast.out build/blink.out build/hello.out build/echo.out build/echoline.out
	$(MAKE) CC=$(CC) -C tests
	sbt test

slides:
	marp --allow-local-files --pdf README.md
	open README.pdf

clean:
	@rm -rf build generated
	git clean -fd

# Assemble demo programs
build/%.out: demo/%.s
	@mkdir -p build
	$(CC)-as -march=rv32i -mabi=ilp32 -o build/$*.o $<
	$(CC)-ld -m elf32lriscv -Ttext=0x0 -o $@ build/$*.o

# Generate Verilog for the Nexys 4 DDR board top level and check the pin assignments
PROG ?= blink
export PROG

nexys: build/$(PROG).out
	PROG=$(PROG) sbt "runMain cpu.Nexys4Top $(PROG)"
	python3 scripts/check_xdc.py nexys4

basys: build/$(PROG).out
	PROG=$(PROG) sbt "runMain cpu.Basys3Top $(PROG)"
	python3 scripts/check_xdc.py basys3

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
	openocd -c "set BITSTREAM build/vivado/Nexys4Top.bit" -f scripts/prog.cfg

basys_prog:
	openocd -c "set BITSTREAM build/vivado/Basys3Top.bit" -f scripts/prog.cfg

# Serial monitor settings (override with: make monitor BAUD=9600 PORT=/dev/cu.usbserial-...)
BAUD ?= 9600
PORT ?= $(firstword $(wildcard /dev/cu.usbserial-*1))

monitor:
	@python3 scripts/monitor.py "$(PORT)" "$(BAUD)"

upload: build/$(PROG).out
	@test -n "$(PORT)" || { echo "ERROR: No Digilent UART (/dev/cu.usbserial-*1) found."; exit 1; }
	CC=$(CC) python3 scripts/upload.py build/$(PROG).out $(PORT) $(BAUD)

# Open Vivado GUI on macOS with all outputs contained inside build/vivado/
nexys_vivado_gui: nexys
	@mkdir -p build/vivado
	@command -v docker >/dev/null || { echo "ERROR: docker not found."; exit 1; }
	@test -n "$(VIVADO_IMAGE)" || { echo "ERROR: no Vivado image found."; exit 1; }
	@if command -v xhost >/dev/null 2>&1; then xhost +localhost >/dev/null 2>&1 || true; fi
	@printf '%s\n' \
		'create_project -force nexys4_gui gui_proj -part xc7a100tcsg324-1' \
		'add_files [glob ../../generated/nexys4/*.v]' \
		'set_property file_type SystemVerilog [get_files [glob ../../generated/nexys4/*.v]]' \
		'add_files -fileset constrs_1 ../../synthesis/Nexys4DDR.xdc' \
		'set_property top Nexys4Top [current_fileset]' \
		'update_compile_order -fileset sources_1' \
		'start_gui' > build/vivado/nexys_open_gui.tcl
	docker run --rm -it --platform linux/amd64 --mac-address="ba:a5:c4:cc:a0:72" \
		-e DISPLAY=host.docker.internal:0 \
		-v "$(PWD)":/work -w /work/build/vivado $(VIVADO_IMAGE) \
		vivado -mode tcl -source nexys_open_gui.tcl -journal nexys_gui.jou -log nexys_gui.log

basys_vivado_gui: basys
	@mkdir -p build/vivado
	@command -v docker >/dev/null || { echo "ERROR: docker not found."; exit 1; }
	@test -n "$(VIVADO_IMAGE)" || { echo "ERROR: no Vivado image found."; exit 1; }
	@if command -v xhost >/dev/null 2>&1; then xhost +localhost >/dev/null 2>&1 || true; fi
	@printf '%s\n' \
		'create_project -force basys3_gui gui_proj_basys3 -part xc7a35tcpg236-1' \
		'add_files [glob ../../generated/basys3/*.v]' \
		'set_property file_type SystemVerilog [get_files [glob ../../generated/basys3/*.v]]' \
		'add_files -fileset constrs_1 ../../synthesis/Basys3.xdc' \
		'set_property top Basys3Top [current_fileset]' \
		'update_compile_order -fileset sources_1' \
		'start_gui' > build/vivado/basys_open_gui.tcl
	docker run --rm -it --platform linux/amd64 --mac-address="ba:a5:c4:cc:a0:72" \
		-e DISPLAY=host.docker.internal:0 \
		-v "$(PWD)":/work -w /work/build/vivado $(VIVADO_IMAGE) \
		vivado -mode tcl -source basys_open_gui.tcl -journal basys_gui.jou -log basys_gui.log

OSS_DIR ?= $(HOME)/oss-fpga
XRAY_DB ?= $(OSS_DIR)/prjxray-db/artix7
NEXTPNR ?= $(OSS_DIR)/install/bin/nextpnr-himbaechel

nexys_oss: nexys
	@mkdir -p build/vivado build/oss
	sv2v generated/nexys4/*.v > build/oss/Nexys4Top_v2005.v
	yosys -l build/oss/nexys_yosys.log -p "read_verilog build/oss/Nexys4Top_v2005.v; synth_xilinx -flatten -abc9 -dff -arch xc7 -top Nexys4Top; delete t:\$$scopeinfo; write_json build/oss/Nexys4Top.json"
	$(NEXTPNR) \
		--device xc7a100tcsg324-1 \
		-o xdc=synthesis/Nexys4DDR_nextpnr.xdc \
		--json build/oss/Nexys4Top.json \
		-o fasm=build/oss/Nexys4Top.fasm \
		--log build/oss/nexys_nextpnr.log \
		--router router2 \
		--freq 50 \
		--timing-allow-fail
	PYTHONPATH=$(OSS_DIR)/prjxray $(OSS_DIR)/venv/bin/python3 $(OSS_DIR)/prjxray/utils/fasm2frames.py \
		--part xc7a100tcsg324-1 \
		--db-root $(XRAY_DB) \
		build/oss/Nexys4Top.fasm build/oss/Nexys4Top.frames
	$(OSS_DIR)/prjxray/build/tools/xc7frames2bit \
		--part_file $(XRAY_DB)/xc7a100tcsg324-1/part.yaml \
		--part_name xc7a100tcsg324-1 \
		--frm_file build/oss/Nexys4Top.frames \
		--output_file build/vivado/Nexys4Top.bit

basys_oss: basys
	@mkdir -p build/vivado build/oss
	sv2v generated/basys3/*.v > build/oss/Basys3Top_v2005.v
	yosys -l build/oss/basys_yosys.log -p "read_verilog build/oss/Basys3Top_v2005.v; synth_xilinx -flatten -abc9 -dff -arch xc7 -top Basys3Top; delete t:\$$scopeinfo; write_json build/oss/Basys3Top.json"
	$(NEXTPNR) \
		--device xc7a35tcpg236-1 \
		-o xdc=synthesis/Basys3_nextpnr.xdc \
		-o bram-place=force \
		--json build/oss/Basys3Top.json \
		-o fasm=build/oss/Basys3Top.fasm \
		--log build/oss/basys_nextpnr.log \
		--router router2 \
		--tmg-ripup \
		--placer-heap-alpha 0.25 \
		--placer-heap-timingweight 20 \
		--placer-heap-critexp 3 \
		--freq 50
	PYTHONPATH=$(OSS_DIR)/prjxray $(OSS_DIR)/venv/bin/python3 $(OSS_DIR)/prjxray/utils/fasm2frames.py \
		--part xc7a35tcpg236-1 \
		--db-root $(XRAY_DB) \
		build/oss/Basys3Top.fasm build/oss/Basys3Top.frames
	$(OSS_DIR)/prjxray/build/tools/xc7frames2bit \
		--part_file $(XRAY_DB)/xc7a35tcpg236-1/part.yaml \
		--part_name xc7a35tcpg236-1 \
		--frm_file build/oss/Basys3Top.frames \
		--output_file build/vivado/Basys3Top.bit