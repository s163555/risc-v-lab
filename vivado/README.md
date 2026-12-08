# Nexys 4 DDR / Nexys A7-100T flow

**New here? Follow [QUICKSTART.md](QUICKSTART.md) first.** This file is the reference behind it.

This directory holds the Vivado side of the project:

| file | purpose |
|------|---------|
| `QUICKSTART.md` | step by step runbook, start here |
| `Nexys4DDR.xdc` | pin assignments and the 100 MHz clock constraint for the board top level |
| `build.tcl` | batch flow: synthesis, place and route, reports, bitstream |
| `check_xdc.py` | checks that the XDC and the generated Verilog still agree |
| `uartmon.py` | serial monitor over libftdi, works on macOS without the FTDI VCP driver |

The top level is `src/main/scala/Nexys4Top.scala`. It is a board bring-up design: a rotating
heartbeat on `LED[7:0]`, `SW[15:8]` mirrored to `LED[15:8]`, and a string sent over the UART.
Build it before you build a processor, so that a broken toolchain and a broken pipeline are
never two open questions at the same time.

## Prerequisites on macOS

Vivado does not run on macOS, and there is no ARM build, so on Apple Silicon the Linux/amd64
container runs under emulation (Rosetta 2 in Docker Desktop and OrbStack, qemu elsewhere).
Enable it in your Docker settings and expect synthesis and place and route to be several times
slower than on native x86. Time a first run with this small design before you try a full
processor.

Docker on macOS cannot pass the USB JTAG cable through to the container, so the container is
only used to produce the bitstream. Programming happens on the macOS host with
[openFPGALoader](https://github.com/trabucayre/openFPGALoader):

```bash
brew install open-fpga-loader
```

## Build and program

```bash
# 1. generate the Verilog and check the pin assignments
make nexys

# 2. synthesize, place and route, write the bitstream in the container
#    set VIVADO_IMAGE to the image that contains your Vivado installation
make bit VIVADO_IMAGE=your-vivado-image:tag

# 3. program the board, on the macOS host, not in the container
make prog
```

The container mounts the repository at `/work`, so `build.tcl` and all paths are relative to
the repository root. If you prefer a long running container, the same command works with
`docker exec`:

```bash
docker exec -w /work your-container vivado -mode batch -source vivado/build.tcl
```

## Checking the result

```bash
# see the greeting, the FTDI chip on the board is the serial port
screen /dev/tty.usbserial-* 115200      # quit with Ctrl-A then K

# the numbers for the course abstract, performance and area
grep -A5 'Design Timing Summary' build/vivado/timing_summary.rpt
grep -A12 'Slice Logic' build/vivado/utilization_route.rpt
```

WNS (worst negative slack) has to be positive. The maximum clock frequency is the inverse of
the minimum period in the timing report. With the 10.00 ns constraint in `Nexys4DDR.xdc` the
tools aim for 100 MHz.

## Notes

* The pinout is taken from the MIT licensed
  [Digilent master XDC](https://github.com/Digilent/digilent-xdc/blob/master/Nexys-4-DDR-Master.xdc),
  renamed to the port names that Chisel generates for `Nexys4Top`. Chisel prefixes the IO
  bundle with `io_` and flattens bundles with `_`, so `io.uartTx` becomes the Verilog port
  `io_uartTx`.
* Every port of the top level has to be constrained. Missing constraints make
  `write_bitstream` fail with the NSTD-1 and UCIO-1 DRC errors, wrong names make Vivado fail
  on the XDC. Run `python3 vivado/check_xdc.py` after renaming anything.
* `reset` is wired to the center button BTNC, which is active high like the Chisel reset. The
  onboard `CPU_RESETN` key is active low, using it needs an inverting Verilog wrapper:

  ```verilog
  module TopWrapper(input CLK100MHZ, input CPU_RESETN, /* board pins */);
    Nexys4Top dut(.clock(CLK100MHZ), .reset(~CPU_RESETN) /*, ... */);
  endmodule
  ```

* Chisel 3.5 initializes registers only while `reset` is asserted, and nothing asserts reset
  after the FPGA is configured. `Nexys4Top` therefore generates a power-on reset. Keep that
  idea when you add your processor, otherwise the register file and the pipeline registers
  start up in a random state.
* The Nexys 4 DDR was rebranded as the Nexys A7, the pinout is identical. The original
  (non-DDR) Nexys 4 from 2013 uses the same FPGA but a **different pinout**, for that board use
  [Nexys-4-Master.xdc](https://github.com/Digilent/digilent-xdc/blob/master/Nexys-4-Master.xdc)
  instead. For a Nexys A7-50T set `part` in `build.tcl` to `xc7a50tcsg324-1`.
