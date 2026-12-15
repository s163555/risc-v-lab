# Generate Verilog code
doit:
	sbt run

# RISC-V toolchain prefix, override it if yours is named differently, e.g.
#   make test CC=riscv-none-elf     xPack toolchain
#   make test CC=riscv64-elf        Homebrew toolchain
CC = riscv-none-elf
#CC = riscv64-elf

# Run the test
test: build/blinkfast.out build/hellofast.out build/blink.out build/hello.out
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
	PROG=$(PROG) sbt "runMain Nexys4Top $(PROG)"
	python3 vivado/check_xdc.py nexys4

basys: build/$(PROG).out
	PROG=$(PROG) sbt "runMain Basys3Top $(PROG)"
	python3 vivado/check_xdc.py basys3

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
	openocd -c "set BITSTREAM build/vivado/Nexys4Top.bit" -f vivado/prog.cfg

basys_prog:
	openocd -c "set BITSTREAM build/vivado/Basys3Top.bit" -f vivado/prog.cfg

# Serial monitor settings (override with: make monitor BAUD=9600 PORT=/dev/cu.usbserial-...)
BAUD ?= 9600
PORT ?= $(firstword $(wildcard /dev/cu.usbserial-*1))

monitor:
	@test -n "$(PORT)" || { echo "ERROR: No Digilent UART (/dev/cu.usbserial-*1) found."; exit 1; }
	@echo "Listening on $(PORT) at $(BAUD) baud (Press Ctrl+C to exit)..."
	@python3 -c 'import fcntl, os, sys, termios; fd = os.open(sys.argv[1], os.O_RDONLY | os.O_NOCTTY | os.O_NONBLOCK); fcntl.fcntl(fd, fcntl.F_SETFL, 0); a = termios.tcgetattr(fd); a[0] &= ~(termios.IGNBRK | termios.BRKINT | termios.PARMRK | termios.ISTRIP | termios.INLCR | termios.IGNCR | termios.ICRNL | termios.IXON); a[1] &= ~termios.OPOST; a[2] = (a[2] & ~(termios.CSIZE | termios.PARENB)) | termios.CS8 | termios.CREAD | termios.CLOCAL; a[3] &= ~(termios.ECHO | termios.ECHONL | termios.ICANON | termios.ISIG | termios.IEXTEN); a[4] = a[5] = getattr(termios, "B" + sys.argv[2]); a[6][termios.VMIN] = 1; a[6][termios.VTIME] = 0; termios.tcsetattr(fd, termios.TCSANOW, a); exec("try:\n while True: os.write(1, os.read(fd, 64))\nexcept KeyboardInterrupt:\n os.close(fd)\n print(\"\\nDisconnected.\")")' $(PORT) $(BAUD)

upload: build/$(PROG).out
	@test -n "$(PORT)" || { echo "ERROR: No Digilent UART (/dev/cu.usbserial-*1) found."; exit 1; }
	CC=$(CC) python3 scripts/upload.py build/$(PROG).out $(PORT) $(BAUD)

# Open Vivado GUI on macOS with all outputs contained inside build/vivado/
vivado_gui: nexys
	@mkdir -p build/vivado
	@command -v docker >/dev/null || { echo "ERROR: docker not found."; exit 1; }
	@test -n "$(VIVADO_IMAGE)" || { echo "ERROR: no Vivado image found."; exit 1; }
	@if command -v xhost >/dev/null 2>&1; then xhost +localhost >/dev/null 2>&1 || true; fi
	@printf '%s\n' \
		'create_project -force nexys4_gui gui_proj -part xc7a100tcsg324-1' \
		'add_files [glob ../../generated/nexys4/*.v]' \
		'add_files -fileset constrs_1 ../../vivado/Nexys4DDR.xdc' \
		'set_property top Nexys4Top [current_fileset]' \
		'update_compile_order -fileset sources_1' \
		'start_gui' \
		'exit' > build/vivado/open_gui.tcl
	docker run --rm -it --platform linux/amd64 --mac-address="ba:a5:c4:cc:a0:72" \
		-e DISPLAY=host.docker.internal:0 \
		-v "$(PWD)":/work -w /work/build/vivado $(VIVADO_IMAGE) \
		vivado -mode tcl -source open_gui.tcl -journal gui.jou -log gui.log
