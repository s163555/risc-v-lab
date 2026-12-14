OUTDIR=.
CC=riscv64-unknown-elf

ASRCS:=$(wildcard *.s)
CSRCS:=$(wildcard *.c)
AOBJ:=$(ASRCS:%.s=$(OUTDIR)/%.out)
COBJ:=$(CSRCS:%.c=$(OUTDIR)/%.out)
BINS:=$(AOBJ:%.out=%.bin) $(COBJ:%.out=%.bin)



all: ${AOBJ} ${COBJ} ${BINS}

$(OUTDIR)/%.out: %.c
	$(CC)-gcc -march=rv32i -mabi=ilp32 -ffreestanding -nostartfiles -nostdlib -nodefaultlibs -Wl,-T,linker.ld -o $@ $<  

$(OUTDIR)/%.out: %.s
	$(CC)-as -march=rv32i -mabi=ilp32 -o $(OUTDIR)/$*.o $<
	$(CC)-ld -m elf32lriscv -T linker.ld -o $@ $(OUTDIR)/$*.o


$(OUTDIR)/%.bin: $(OUTDIR)/%.out
	$(CC)-objcopy -O binary $< $@

clean:
	@rm $(OUTDIR)/*.bin $(OUTDIR)/*.out
