.text
.globl _start

_start:
    lui t0, 0xF0002     # UART base address (0xF0002000)

wait_rx:
    lw t1, 4(t0)        # Read UART status register
    andi t1, t1, 2      # Check bit 1 (receiver has data)
    beqz t1, wait_rx    # Loop until a character arrives

    lbu t2, 0(t0)       # Read received byte from RX buffer

wait_tx:
    lw t1, 4(t0)        # Read UART status register
    andi t1, t1, 1      # Check bit 0 (transmitter ready)
    beqz t1, wait_tx    # Loop until TX buffer can accept data

    sw t2, 0(t0)        # Write byte to TX buffer to echo it back
    j wait_rx           # Repeat forever
