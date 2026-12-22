#!/usr/bin/env python3
"""Check that the board XDC matches the generated Verilog of the board top level.

An XDC that references a port which does not exist makes Vivado fail, and a top level
port that is not constrained makes write_bitstream fail with the NSTD-1 / UCIO-1 DRC
errors. Run this after generating the Verilog:

    sbt "runMain Basys3Top"
    or
    sbt "runMain Nexys4Top"
    python3 vivado/check_xdc.py basys3
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

BOARDS = {
    "nexys4": {
        "verilog": ROOT / "generated" / "nexys4" / "Nexys4Top.v",
        "xdc": ROOT / "synthesis" / "Nexys4DDR.xdc",
        "top": "Nexys4Top",
    },
    "basys3": {
        "verilog": ROOT / "generated" / "basys3" / "Basys3Top.v",
        "xdc": ROOT / "synthesis" / "Basys3.xdc",
        "top": "Basys3Top",
    },
}

PORT = re.compile(r"^\s*(?:(input|output|inout)\s+)?(?:\[\s*(\d+)\s*:\s*(\d+)\s*\]\s*)?(\w+)\s*,?\s*$")
XDC_PORT = re.compile(r"get_ports\s*\{?\s*(\w+(?:\[\d+\])?)\s*\}?")
XDC_PIN = re.compile(r"PACKAGE_PIN\s+([A-Z]+\d+)")

def verilog_ports(path, top):
    """Return {port name: width} of the top module."""
    ports = {}
    in_header = False
    cur_width = 1
    for line in path.read_text().splitlines():
        if not in_header:
            if re.match(r"^\s*module\s+%s\b" % top, line):
                in_header = True
            continue
        if line.strip().startswith(");"):
            break
        m = PORT.match(line)
        if m:
            direction, msb, lsb, name = m.group(1), m.group(2), m.group(3), m.group(4)
            if direction is not None:
                cur_width = abs(int(msb) - int(lsb)) + 1 if msb is not None else 1
            ports[name] = cur_width
    return ports


def xdc_entries(path):
    """Return ([(port reference, pin)], ) of all active, non commented lines."""
    entries = []
    for line in path.read_text().splitlines():
        stripped = line.strip()
        if stripped.startswith("#") or not stripped:
            continue
        port = XDC_PORT.search(line)
        pin = XDC_PIN.search(line)
        if port:
            entries.append((port.group(1), pin.group(1) if pin else None))
    return entries


def main():
    board = sys.argv[1] if len(sys.argv) > 1 else "nexys4"
    if board not in BOARDS:
        print("Unknown board '%s'. Expected one of: %s" % (board, ", ".join(BOARDS)))
        return 1

    cfg = BOARDS[board]
    verilog = cfg["verilog"]
    xdc = cfg["xdc"]
    top = cfg["top"]

    errors = []

    if not verilog.exists():
        print("%s not found, run: sbt \"runMain %s\"" % (verilog, top))
        return 1

    if not xdc.exists():
        print("%s not found" % xdc)
        return 1

    ports = verilog_ports(verilog, top)
    if not ports:
        print("no ports found for module %s in %s" % (top, verilog))
        return 1

    entries = xdc_entries(xdc)
    constrained = set()
    pins = {}

    for ref, pin in entries:
        base, _, index = ref.partition("[")
        index = int(index.rstrip("]")) if index else None

        if base not in ports:
            errors.append("XDC port %s: no such port in %s.v" % (ref, top))
            continue
        if index is not None and index >= ports[base]:
            errors.append(
                "XDC port %s: index out of range, %s is %d bits wide"
                % (ref, base, ports[base])
            )
        constrained.add(ref)

        if pin:
            if pin in pins:
                errors.append("pin %s used twice: %s and %s" % (pin, pins[pin], ref))
            pins[pin] = ref

    # every port bit has to be constrained
    for name, width in ports.items():
        for bit in range(width):
            ref = name if width == 1 else "%s[%d]" % (name, bit)
            if ref not in constrained:
                errors.append("%s port %s is not constrained in %s" % (top, ref, xdc.name))

    print("%s: %d ports, %d constrained references, %d pins" % (top, len(ports), len(entries), len(pins)))
    for e in errors:
        print("ERROR: %s" % e)
    if not errors:
        print("OK: XDC and generated Verilog match")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
