.text
.globl _start

_start:
li    t0, 0xF0001000   # address of the LED register
li    t1, 1            # the walking one
li    t5, 0xFFFF       # keep the pattern inside 16 bits
outer:
sw    t1, 0(t0)        # show the pattern on the LEDs
li    t2, 1000000      # delay counter
delay:
addi  t2, t2, -1
bne   t2, zero, delay
slli  t3, t1, 1        # rotate the pattern left by one bit
srli  t4, t1, 15
or    t3, t3, t4
and   t1, t3, t5
j     outer
