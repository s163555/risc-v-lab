#!/usr/bin/env python3
"""Serial monitor for the Nexys 4 DDR that does not need a macOS driver.

The board talks to the host through one FTDI FT2232H, USB id 0403:6010. Channel A
is the JTAG cable that openFPGALoader uses, channel B is the UART wired to the
FPGA. macOS only creates /dev/tty.usbserial-* when the FTDI VCP driver is
installed, so this script talks to libftdi directly instead, the same library
openFPGALoader is already linked against.

    python3 vivado/uartmon.py                 # listen at 115200 8N1
    python3 vivado/uartmon.py --baud 9600
    python3 vivado/uartmon.py --send hello    # transmit, then keep listening

Press BTNC on the board to make Nexys4Top send its greeting again.
"""

import argparse
import ctypes
import ctypes.util
import os
import sys
import time

VID = 0x0403
PID = 0x6010

INTERFACE_ANY, INTERFACE_A, INTERFACE_B = 0, 1, 2
BITMODE_RESET = 0xFF
SIO_DISABLE_FLOW_CTRL = 0
BITS_8, STOP_BIT_1, PARITY_NONE, BREAK_OFF = 8, 0, 0, 0

CANDIDATES = [
    os.environ.get("LIBFTDI"),
    ctypes.util.find_library("ftdi1"),
    "/opt/homebrew/lib/libftdi1.dylib",  # Homebrew on Apple Silicon
    "/usr/local/lib/libftdi1.dylib",  # Homebrew on Intel
    "libftdi1.so",  # Linux
]


def load_libftdi():
    for name in CANDIDATES:
        if not name:
            continue
        try:
            return name, ctypes.CDLL(name)
        except OSError:
            continue
    sys.exit(
        "libftdi1 not found. Install it with: brew install libftdi\n"
        "It is also a dependency of openFPGALoader, so it may already be there."
    )


def declare(lib):
    """Declare the signatures we use, otherwise pointers get truncated."""
    c = ctypes.c_void_p
    lib.ftdi_new.restype = c
    lib.ftdi_free.argtypes = [c]
    lib.ftdi_get_error_string.restype = ctypes.c_char_p
    lib.ftdi_get_error_string.argtypes = [c]
    lib.ftdi_set_interface.argtypes = [c, ctypes.c_int]
    lib.ftdi_usb_open.argtypes = [c, ctypes.c_int, ctypes.c_int]
    lib.ftdi_usb_close.argtypes = [c]
    lib.ftdi_set_baudrate.argtypes = [c, ctypes.c_int]
    lib.ftdi_set_line_property.argtypes = [c] + [ctypes.c_int] * 4
    lib.ftdi_setflowctrl.argtypes = [c, ctypes.c_int]
    lib.ftdi_set_bitmode.argtypes = [c, ctypes.c_ubyte, ctypes.c_ubyte]
    lib.ftdi_tcioflush.argtypes = [c]
    lib.ftdi_read_data.argtypes = [c, ctypes.c_char_p, ctypes.c_int]
    lib.ftdi_write_data.argtypes = [c, ctypes.c_char_p, ctypes.c_int]


def open_uart(lib, ctx, interface):
    """Open one channel of the FT2232H as a plain UART, return True on success."""
    if lib.ftdi_set_interface(ctx, interface) < 0:
        return False
    if lib.ftdi_usb_open(ctx, VID, PID) < 0:
        return False
    # a previous JTAG run may have left this chip in bitbang or MPSSE mode
    lib.ftdi_set_bitmode(ctx, 0x00, BITMODE_RESET)
    return True


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--baud", type=int, default=115200)
    ap.add_argument("--send", help="string to transmit before listening")
    ap.add_argument("--interface", choices=["any", "a", "b"], default="b",
                    help="channel of the FT2232H, the UART is b")
    args = ap.parse_args()

    libname, lib = load_libftdi()
    declare(lib)

    ctx = lib.ftdi_new()
    if not ctx:
        sys.exit("ftdi_new failed, out of memory")

    wanted = {"any": [INTERFACE_ANY], "a": [INTERFACE_A], "b": [INTERFACE_B]}[args.interface]
    # b first, then fall back so a single channel FTDI cable also works
    order = wanted + [i for i in (INTERFACE_B, INTERFACE_ANY, INTERFACE_A) if i not in wanted]

    opened = None
    for interface in order:
        if open_uart(lib, ctx, interface):
            opened = interface
            break
        lib.ftdi_free(ctx)
        ctx = lib.ftdi_new()

    if opened is None:
        sys.exit(
            "cannot open the FTDI device 0403:6010 (%s)\n"
            "Is the board powered and plugged in? On macOS this usually needs root,\n"
            "try: sudo python3 vivado/uartmon.py\n"
            "Otherwise another program is holding the cable, for example a second\n"
            "openFPGALoader, Digilent Adept, or screen."
            % lib.ftdi_get_error_string(ctx).decode(errors="replace")
        )

    if lib.ftdi_set_baudrate(ctx, args.baud) < 0:
        sys.exit("cannot set %d baud: %s" % (args.baud, lib.ftdi_get_error_string(ctx).decode(errors="replace")))
    lib.ftdi_set_line_property(ctx, BITS_8, STOP_BIT_1, PARITY_NONE, BREAK_OFF)
    lib.ftdi_setflowctrl(ctx, SIO_DISABLE_FLOW_CTRL)
    lib.ftdi_tcioflush(ctx)

    name = {INTERFACE_ANY: "any", INTERFACE_A: "a", INTERFACE_B: "b"}[opened]
    print("libftdi: %s" % libname)
    print("opened channel %s at %d baud, waiting for the board" % (name, args.baud))
    print("press BTNC on the board to send the greeting again, Ctrl-C to stop")
    sys.stdout.flush()

    if args.send:
        payload = (args.send + "\n").encode()
        written = lib.ftdi_write_data(ctx, payload, len(payload))
        if written < 0:
            print("sending failed: %s" % lib.ftdi_get_error_string(ctx).decode(errors="replace"))
        else:
            print("sent %d bytes" % written)

    buf = ctypes.create_string_buffer(512)
    try:
        while True:
            count = lib.ftdi_read_data(ctx, buf, 512)
            if count > 0:
                sys.stdout.write(buf.raw[:count].decode(errors="replace"))
                sys.stdout.flush()
            elif count < 0:
                print("\nread error: %s" % lib.ftdi_get_error_string(ctx).decode(errors="replace"))
                break
            else:
                time.sleep(0.01)  # nothing received, do not burn CPU
    except KeyboardInterrupt:
        print()
    finally:
        lib.ftdi_usb_close(ctx)
        lib.ftdi_free(ctx)


if __name__ == "__main__":
    main()
