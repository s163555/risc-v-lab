import sys
import serial
import serial.tools.list_ports

def find_digilent_port():
    ports = list(serial.tools.list_ports.comports())
    # Look for FTDI (VID 0x0403) or Digilent description
    digilent_ports = [
        p.device for p in ports 
        if p.vid == 0x0403 or (p.description and "Digilent" in p.description)
    ]
    if not digilent_ports:
        return None
    # On dual-channel FTDI chips (like Nexys/Basys), UART is typically the second interface
    digilent_ports.sort()
    return digilent_ports[-1]

def main():
    port = sys.argv[1] if len(sys.argv) > 1 and sys.argv[1] else find_digilent_port()
    baud = int(sys.argv[2]) if len(sys.argv) > 2 else 9600

    if not port:
        print("ERROR: No Digilent UART port found. Specify manually with PORT=...")
        sys.exit(1)

    print(f"Listening on {port} at {baud} baud (Press Ctrl+C to exit)...")
    try:
        with serial.Serial(port, baud, timeout=0.1) as ser:
            while True:
                data = ser.read(64)
                if data:
                    sys.stdout.buffer.write(data)
                    sys.stdout.buffer.flush()
    except KeyboardInterrupt:
        print("\nDisconnected.")
    except serial.SerialException as e:
        print(f"\nSerial error: {e}")
        sys.exit(1)

if __name__ == "__main__":
    main()
