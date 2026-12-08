# Quickstart: get the Nexys 4 DDR blinking

Follow the steps in order. Steps 0 to 5 need **no RISC-V toolchain and no processor code**,
they only prove that your toolchain, the pin constraints and the board work. Do not skip ahead.

Board: Digilent Nexys 4 DDR, Artix-7 `XC7A100T-CSG324`, Vivado part `xc7a100tcsg324-1`
(already set in `vivado/build.tcl`).

## Step 0, once: check the three tools

```bash
cd risc-v-lab
git pull

docker images | grep -i vivado     # write down the name, e.g. xilinx/vivado:2022.2
brew install open-fpga-loader      # programs the board from macOS
openFPGALoader --detect            # board powered, USB plugged in, MODE jumper on JTAG
```

`--detect` should print the FPGA, for example `xc7a100t`. If it finds nothing, the USB cable
is charge-only, the board is off, or the MODE jumper is not on JTAG.

Then check that Vivado itself runs under emulation. Replace `<IMAGE>` with the name from above:

```bash
docker run --rm --platform linux/amd64 <IMAGE> vivado -version
```

Expected: `Vivado v20xx.x`. If this fails, fix it before anything else. On Apple Silicon you
need amd64 emulation enabled: Docker Desktop, Settings, General, "Use Rosetta for x86_64/amd64
emulation on Apple Silicon". OrbStack and Colima enable it by default.

## Step 1: generate the Verilog and check the pins, about 30 seconds

```bash
make nexys
```

Expected last line:

```
OK: XDC and generated Verilog match
```

## Step 2: build the bitstream, slow the first time

```bash
make bit VIVADO_IMAGE=<IMAGE>
```

`make bit` tries to find the image itself, passing it explicitly avoids surprises.
Expected last line:

```
bitstream written to build/vivado/Nexys4Top.bit
```

Write down how long this took, it is your cost per FPGA build. While you develop the processor,
use `sbt test` (seconds) and only come back here at milestones.
If it fails: `tail -40 build/vivado/vivado.log`.

## Step 3: program the board, on macOS, not in the container

```bash
make prog
```

Expected: openFPGALoader reports the device `xc7a100t` and finishes with `Done`.
The bitstream goes to RAM and is lost when the board is powered off. To keep it across
power cycles, write it to the flash instead:

```bash
openFPGALoader -b nexys_a7_100 -f build/vivado/Nexys4Top.bit
```

## Step 4: look at the board

* `LED[7:0]`, the lower eight LEDs: one LED walks to the left, about six steps per second
* `LED[15:8]`, the upper eight LEDs: follow switches 8 to 15
* `BTNC`, the center button: resets the design, the walking LED starts over

Then the serial port. macOS creates `/dev/tty.usbserial-*` only if the FTDI VCP driver is
installed, so use the driver-free monitor instead:

```bash
sudo python3 vivado/uartmon.py        # sudo, for the same reason make prog needs it
```

Expected:

```
opened channel b at 115200 baud, waiting for the board
press BTNC on the board to send the greeting again, Ctrl-C to stop
```

**Now press the center button.** The greeting is sent once at start-up, so nothing appears
until you reset after opening the monitor. Expected:

```
Hello from the Nexys 4 DDR at 100000000 Hz
```

Stop with Ctrl-C.

Why not `screen`: the board uses a single FTDI FT2232H, USB id `0403:6010`. Channel A is the
JTAG cable that openFPGALoader drives, channel B is the UART. `vivado/uartmon.py` opens
channel B through libftdi, which is already installed as a dependency of openFPGALoader, so no
driver, no system extension and no reboot are needed.

If you prefer a normal terminal, install the FTDI VCP driver from
[ftdichip.com/drivers/vcp-drivers](https://ftdichip.com/drivers/vcp-drivers/), approve the
system extension in System Settings, Privacy and Security, reboot, and then use the channel B
node, which is the second of the two that appear:

```bash
ls /dev/cu.usbserial-*
screen /dev/cu.usbserial-XXXXXXXX 115200          # Ctrl-A then K to leave
```

If the monitor cannot open the device at all, check that the board enumerates:

```bash
system_profiler SPUSBDataType | grep -i -B2 -A8 -E 'ftdi|digilent|0403'
```

That has to show vendor `0x0403` and product `0x6010`. If it does not, the problem is the USB
cable or the board, not the driver.

## Step 5: read the two numbers for the abstract

```bash
grep -A8 'Design Timing Summary' build/vivado/timing_summary.rpt
grep -A12 'Slice Logic ' build/vivado/utilization_route.rpt
```

WNS (worst negative slack) has to be zero or positive, otherwise the 100 MHz constraint is not
met. The first report gives performance, the second gives area.

## Step 6: install the RISC-V toolchain

Only needed once you start on the processor. This is a native arm64 build, no emulation:

```bash
cd ~/Downloads
curl -LO https://github.com/xpack-dev-tools/riscv-none-elf-gcc-xpack/releases/download/v13.2.0-2/xpack-riscv-none-elf-gcc-13.2.0-2-darwin-arm64.tar.gz
tar xzf xpack-riscv-none-elf-gcc-13.2.0-2-darwin-arm64.tar.gz
echo 'export PATH=$HOME/Downloads/xpack-riscv-none-elf-gcc-13.2.0-2/bin:$PATH' >> ~/.zshrc
source ~/.zshrc
riscv-none-elf-gcc --version
```

Then build the test programs and run the tests. Note the `CC` value, this toolchain is not
called `riscv64-unknown-elf` like the Makefile assumes:

```bash
cd /path/to/risc-v-lab
make test CC=riscv-none-elf
```

Expected: `.out` and `.bin` files in `build/simple`, `build/ripes` and `build/riscv-tests`,
and `Tests: succeeded 7, failed 0`.

Homebrew works too (`brew install riscv64-elf-gcc riscv64-elf-binutils`), then use
`make test CC=riscv64-elf`.

## Step 7: the first processor task

One instruction, one test. Nothing else.

1. Create `src/main/scala/Processor.scala`: a module with an `io.halted` output and an
   instruction memory that is a `VecInit` of hardcoded words, the first one being
   `0x12300093.U(32.W)`, which is `addi x1, x0, 0x123`.
2. Create `src/test/scala/ProcessorTest.scala`: step the clock until `io.halted` is high,
   then check that register 1 holds `0x123`.
3. Run `sbt "testOnly ProcessorTest"`.

Only when that is green, add a second instruction, then a pipeline register, then a stage.
The work plan is in `README.md`, which is the course slide deck.

## Troubleshooting

| symptom | cause and fix |
|---------|---------------|
| `make bit` says no Vivado image found | run `docker images`, then pass `VIVADO_IMAGE=repo:tag` |
| Vivado exits immediately under Docker | amd64 emulation is off, see step 0 |
| DRC error NSTD-1 or UCIO-1 | a top level port is missing from the XDC, run `python3 vivado/check_xdc.py` |
| `cannot find port io_xyz` in Vivado | XDC and Verilog disagree, same check as above |
| `value U is not a member of Int` | a Scala file misses `import chisel3._` |
| openFPGALoader finds no cable | charge-only USB cable, board off, or MODE jumper not on JTAG |
| `no matches found: /dev/tty.usb*` | normal on macOS without the FTDI VCP driver, use `python3 vivado/uartmon.py` |
| `libftdi1 not found` | `brew install libftdi` |
| `cannot open the FTDI device` | run it with `sudo`, otherwise close whatever holds the cable and replug |
| nothing on the serial terminal | press the center button after starting the monitor |
| LEDs stay dark after programming | press the center button, and check the bitstream was built from `Nexys4Top` |
| `make clean` deleted your files | it runs `git clean -fd`, commit your work first |
