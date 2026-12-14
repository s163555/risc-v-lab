.text
.globl _start
_start:
    lui  t0, 0xF0002        # t0 = 0xF0002000 (UART base address)

    li   t1, 'H'
    sw   t1, 0(t0)
    li   t1, 'e'
    sw   t1, 0(t0)
    li   t1, 'l'
    sw   t1, 0(t0)
    li   t1, 'l'
    sw   t1, 0(t0)
    li   t1, 'o'
    sw   t1, 0(t0)
    li   t1, '\n'
    sw   t1, 0(t0)

done:
    j    done
