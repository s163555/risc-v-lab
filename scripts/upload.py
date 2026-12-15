#!/usr/bin/env python3
import os, struct, subprocess, sys, termios, time

elf_path, port, baud = sys.argv[1], sys.argv[2], int(sys.argv[3])
bin_path = elf_path + ".bin"

# Extract raw .text binary using objcopy
cc = os.environ.get("CC", "riscv-none-elf")
subprocess.run([f"{cc}-objcopy", "-O", "binary", "-j", ".text", elf_path, bin_path], check=True)

with open(bin_path, "rb") as f:
    code = f.read()

assert len(code) % 4 == 0, "Binary size must be a multiple of 4 bytes"
num_words = len(code) // 4
packet = b"\xAA\x55" + struct.pack("<H", num_words) + code

fd = os.open(port, os.O_RDWR | os.O_NOCTTY)
attrs = termios.tcgetattr(fd)
attrs[0] = attrs[1] = attrs[3] = 0
attrs[2] = termios.CS8 | termios.CREAD | termios.CLOCAL
attrs[4] = attrs[5] = getattr(termios, f"B{baud}")
termios.tcsetattr(fd, termios.TCSANOW, attrs)

print(f"Uploading {num_words} words ({len(code)} bytes) to {port} at {baud} baud...")
for b in packet:
    os.write(fd, bytes([b]))
    time.sleep(12.0 / baud) # Pace slightly so 8-byte RX FIFO never overflows
os.close(fd)
print("Done!")
