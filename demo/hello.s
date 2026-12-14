.text
.globl _start

_start:
    lui t0, 0xF0002 # uart base address
    la t1, msg

loop:
    lbu t2, 0(t1)
    beqz t2, done

wait:
    lw t3, 4(t0)
    andi t3, t3, 1
    beqz t3, wait
    sw t2, 0(t0)
    addi t1, t1, 1
    j loop

done:
    j done

msg:
    .asciz "This is a longer message, and hopefully you receive it.\r\n"