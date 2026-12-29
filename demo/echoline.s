.text
.globl _start

_start:
    lui  t0, 0xF0002        # UART base address (0xF0002000)
    li   t3, 0x100          # Base address in data RAM for the line buffer
    li   t4, 0x0A           # '\n' (LF)
    li   t5, 0x0D           # '\r' (CR)
    li   t6, 128            # Max line length in bytes (prevents buffer overflow)

reset_line:
    mv   s0, t3             # s0 = write pointer into buffer
    add  s1, t3, t6         # s1 = buffer end limit

read_loop:
    lw   t1, 4(t0)          # Read UART status register
    andi t1, t1, 2          # Check bit 1 (RX data ready)
    beqz t1, read_loop

    lbu  t2, 0(t0)          # Read received byte

    beq  t2, t4, send_line  # Terminate and echo on '\n'
    beq  t2, t5, send_line  # Terminate and echo on '\r'

    bgeu s0, s1, read_loop  # Ignore extra chars if buffer is full
    sb   t2, 0(s0)          # Store character in RAM buffer
    addi s0, s0, 1          # Advance write pointer
    j    read_loop

send_line:
    mv   a0, t3             # a0 = read pointer starting at buffer base

echo_loop:
    beq  a0, s0, send_crlf  # Done when read pointer reaches write pointer

wait_tx_char:
    lw   t1, 4(t0)          # Read UART status register
    andi t1, t1, 1          # Check bit 0 (TX ready)
    beqz t1, wait_tx_char

    lbu  t2, 0(a0)          # Load buffered byte
    sw   t2, 0(t0)          # Transmit byte
    addi a0, a0, 1
    j    echo_loop

send_crlf:
wait_tx_cr:
    lw   t1, 4(t0)
    andi t1, t1, 1
    beqz t1, wait_tx_cr
    sw   t5, 0(t0)          # Send '\r'

wait_tx_lf:
    lw   t1, 4(t0)
    andi t1, t1, 1
    beqz t1, wait_tx_lf
    sw   t4, 0(t0)          # Send '\n'

    j    reset_line         # Ready for next line
