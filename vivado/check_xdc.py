#!/usr/bin/env python3
"""Check that vivado/Nexys4DDR.xdc matches the generated Verilog of the board top level.

An XDC that references a port which does not exist makes Vivado fail, and a top level
port that is not constrained makes write_bitstream fail with the NSTD-1 / UCIO-1 DRC
errors. Run this after generating the Verilog:

    sbt "runMain Nexys4Top"
    python3 vivado/check_xdc.py
"""

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
VERILOG = ROOT / "generated" / "nexys4" / "Nexys4Top.v"
XDC = ROOT / "vivado" / "Nexys4DDR.xdc"
TOP = "Nexys4Top"

PORT = re.compile(r"^\s*(input|output|inout)\s+(?:\[\s*(\d+)\s*:\s*(\d+)\s*\]\s*)?(\w+)")
XDC_PORT = re.compile(r"get_ports\s*{\s*([\w\[\]]+)\s*}")
XDC_PIN = re.compile(r"PACKAGE_PIN\s+([A-Z]+\d+)")


def verilog_ports(path):
    """Return {port name: width} of the top module."""
    ports = {}
    in_header = False
    for line in path.read_text().splitlines():
        if not in_header:
            if re.match(r"^\s*module\s+%s\b" % TOP, line):
                in_header = True
            continue
        if line.strip().startswith(");"):
            break
        m = PORT.match(line)
        if m:
            msb, lsb, name = m.group(2), m.group(3), m.group(4)
            ports[name] = abs(int(msb) - int(lsb)) + 1 if msb is not None else 1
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
    errors = []

    if not VERILOG.exists():
        print("%s not found, run: sbt \"runMain Nexys4Top\"" % VERILOG)
        return 1

    ports = verilog_ports(VERILOG)
    if not ports:
        print("no ports found for module %s in %s" % (TOP, VERILOG))
        return 1

    entries = xdc_entries(XDC)
    constrained = set()
    pins = {}

    for ref, pin in entries:
        base, _, index = ref.partition("[")
        index = int(index.rstrip("]")) if index else None

        if base not in ports:
            errors.append("XDC port %s: no such port in %s.v" % (ref, TOP))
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
                errors.append("%s port %s is not constrained in %s" % (TOP, ref, XDC.name))

    print("%s: %d ports, %d constrained references, %d pins" % (TOP, len(ports), len(entries), len(pins)))
    for e in errors:
        print("ERROR: %s" % e)
    if not errors:
        print("OK: XDC and generated Verilog match")
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
