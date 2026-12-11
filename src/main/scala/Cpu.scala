import chisel3._
import chisel3.util._
import lib.Bus

/** The RISC-V processor.
  *
  * This is the file you build up step by step. In the beginning, it contains the three things every step needs:
  *  - `memory`, the program to execute, loaded from an .elf file by the test
  *  - `regs`, the register file
  *  - `pc`, the program counter, as a word address (byte address / 4)
  *
  * @param program the instructions of the program to run
  */
class Cpu(
  program: Seq[Long],
  data: Seq[Long] = Seq.empty,
  dataStart: Long = 0L,
  textStart: Long = 0L,
  preload: Boolean = true
  ) extends Module {

  class DeBundle extends Bundle {
    val pc = UInt(30.W)
    val rs1 = UInt(5.W)
    val rs2 = UInt(5.W)
    val rd = UInt(5.W)
    val op1 = UInt(32.W)
    val op2 = UInt(32.W)
    val rs2Val = UInt(32.W) // store sb, sh, sw
    val immediate = UInt(32.W) // load, store, jalr
    val bImmediate = UInt(32.W)
    val jImmediate = UInt(32.W)
    val opcode = UInt(7.W)
    val funct3 = UInt(3.W)
    val funct7 = UInt(7.W)
    val isEcall = Bool()
  }

  val io = IO(new Bundle {

    /** true when the program is finished */
    val halted = Output(Bool())

    /** the register file, so that tests can read it. Not connected on the board. */
    val dbgRegs = Output(Vec(32, UInt(32.W)))

    /* peripherals here, LEDs, uart, etc */
    val bus = Bus.RequestPort()
  })

  // no bus request unless memory asks
  io.bus.init()

  /*--- Pipeline stage 1: FETCH --- */
  // the program, this is your instruction memory
  val memory = VecInit(program.map(_.U(32.W)))
  val textStartWord = (textStart >> 2).U(30.W)
  val pc = RegInit(textStartWord)
  val nextPc = WireDefault(pc + 1.U)
  val flush = WireDefault(false.B)
  val instr = memory(pc - textStartWord)
  val instrReg = RegNext(Mux(flush, 0x13.U(32.W), instr), 0x13.U(32.W)) // 0x13 = NOP
  val pcReg = RegNext(pc, 0.U(30.W))
  /*--- Pipeline stage 2: DECODE --- */
  // the register file
  val regs = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))
  val decOpcode = instrReg(6,0)
  val decRd = instrReg(11,7)
  val decFunct3 = instrReg(14,12)
  val decRs1 = instrReg(19,15)
  val decRs2 = instrReg(24,20)
  val decFunct7 = instrReg(31,25)
  val decImmediate = instrReg(31,20).asSInt.pad(32).asUInt
  val decUImmediate = Cat(instrReg(31,12), 0.U(12.W))
  val decBImmediate = Cat(instrReg(31), instrReg(7), instrReg(30,25), instrReg(11,8), 0.U(1.W)).asSInt.pad(32).asUInt
  val decJImmediate = Cat(instrReg(31), instrReg(19,12), instrReg(20), instrReg(30,21), 0.U(1.W)).asSInt.pad(32).asUInt
  val decSImmediate = Cat(instrReg(31,25), instrReg(11,7)).asSInt.pad(32).asUInt

  val decSelectedImm = MuxLookup(decOpcode, decImmediate, Seq(
    "b0110111".U -> decUImmediate, // lui
    "b0010111".U -> decUImmediate, // auipc
    "b0100011".U -> decSImmediate // store
  ))

  // nop used on reset and when flushing pc
  val deNop = 0.U.asTypeOf(new DeBundle)
  deNop.opcode := "b0010011".U // addi x0, x0, 0
  val deReg = RegInit(deNop)
  val result = WireDefault(0.U(32.W))
  val writeBack = WireDefault(false.B)
  // Forward from Stage 3 (Writeback) if Stage 3 is writing to decRs1 or decRs2 right now
  val fwdOp1 = Mux(writeBack && (deReg.rd =/= 0.U) && (deReg.rd === decRs1), result, regs(decRs1))
  val fwdOp2 = Mux(writeBack && (deReg.rd =/= 0.U) && (deReg.rd === decRs2), result, regs(decRs2))

  val deNext = Wire(new DeBundle)
  deNext.pc := pcReg
  deNext.rs1 := decRs1
  deNext.rs2 := decRs2
  deNext.rd := decRd
  deNext.op1 := fwdOp1
  deNext.op2 := Mux(decOpcode === "b0010011".U || decOpcode === "b0110111".U || decOpcode === "b0010111".U, decSelectedImm, fwdOp2)
  deNext.rs2Val := fwdOp2
  deNext.immediate := decSelectedImm
  deNext.bImmediate := decBImmediate
  deNext.jImmediate := decJImmediate
  deNext.opcode := decOpcode
  deNext.funct3 := decFunct3
  deNext.funct7 := decFunct7
  deNext.isEcall := (instrReg === "h73".U)
  deReg := Mux(flush || io.halted, deNop, deNext)

  /*--- Pipeline stage 3: EXECUTE --- */
  val op1 = deReg.op1
  val op2 = deReg.op2
  val shamt = op2(4,0)
  val opcode = deReg.opcode
  val rd = deReg.rd
  val funct3 = deReg.funct3
  val funct7 = deReg.funct7
  val immediate = deReg.immediate
  val bImmediate = deReg.bImmediate
  val jImmediate = deReg.jImmediate
  val loadAddr = op1 + immediate


  /*--- Pipeline stage 4: MEMORY --- */
  val dataInitVec = VecInit(if (data.nonEmpty) data.map(_.U(32.W)) else Seq(0.U(32.W)))
  val dataStartWord = (dataStart >> 2).U(30.W)
  val dataEndWord = ((dataStart >> 2) + data.length.toLong).U(30.W)

  // 4-byte RAM banks
  val mem0 = Mem(1024, UInt(8.W))
  val mem1 = Mem(1024, UInt(8.W))
  val mem2 = Mem(1024, UInt(8.W))
  val mem3 = Mem(1024, UInt(8.W))

  // track writing to RAM
  val dataWritten = RegInit(VecInit(Seq.fill(data.length.max(1))(false.B)))
  val progWritten = RegInit(VecInit(Seq.fill(program.length.max(1))(false.B)))

  // Helper: reads 32-bit word from ram, falling back to initialized data rom
  def readWord(wordAddr: UInt): UInt = {
    val idx    = wordAddr(9, 0)
    val inData = (data.nonEmpty).B && (wordAddr >= dataStartWord) && (wordAddr < dataEndWord)
    val dIdx   = wordAddr - dataStartWord
    val inProg = (wordAddr >= textStartWord) && (wordAddr < (textStartWord + program.length.U))
    val pIdx   = wordAddr - textStartWord
    val ram = Cat(mem3(idx), mem2(idx), mem1(idx), mem0(idx))
    if (preload)
      Mux(inData && !dataWritten(dIdx), dataInitVec(dIdx),
      Mux(inProg && !progWritten(pIdx), memory(pIdx), ram))
    else
      ram
  }

  // memory:
  // above 0xF000_0000: peripherals that go on io.bus
  // below: 4 kB data internal to the core
  val isPeriph = loadAddr(31, 28) === "hF".U

  val memWordAddr = loadAddr(31, 2)
  val word0 = readWord(memWordAddr)
  val word1 = readWord(memWordAddr + 1.U)
  val loadWindow = Mux(isPeriph, 0.U(64.W), Cat(word1, word0) >> (loadAddr(1, 0) << 3))
  val loadWord   = loadWindow(31, 0)
  val loadByte   = loadWindow(7, 0)
  val loadHalf   = loadWindow(15, 0)

  val halted = RegInit(false.B)
  when(deReg.isEcall) {
    halted := true.B
  }

  io.halted := halted
  when(!io.halted) {
    switch(opcode) {
      is("b0010011".U, "b0110011".U) { // alu operations (r-type and i-type)
        writeBack := true.B
        switch(funct3) {
          is("b000".U) {// addi, add, sub
            when(opcode === "b0110011".U && funct7 === "b0100000".U) {
              result := op1 - op2 // sub
            }.otherwise {
              result := op1 + op2 // add / addi
            }
          }
          is("b100".U) { // xor, xori
            result := op1 ^ op2
          }
          is("b110".U) { // or, ori
            result := op1 | op2
          }
          is("b111".U) { // and, andi
            result := op1 & op2
          }
          is("b010".U) { // slt, slti (signed int comparison)
            result := (op1.asSInt < op2.asSInt).asUInt
          }
          is("b011".U) { // sltu, sltiu (unsigned int comparison)
            result := (op1 < op2).asUInt
          }
          is("b001".U) { // sll, slli
            result := (op1 << shamt)(31,0)
          }
          is("b101".U) { // srl, srli, sra, srai 
            when(funct7 === "b0100000".U) {
              result := (op1.asSInt >> shamt).asUInt // arithmetic right shift
            }.otherwise {
              result := op1 >> shamt // logical right shift
            }
          }
        }
      }
      is("b0110111".U) { // load upper immediate
        writeBack := true.B
        result := immediate
      }
      is("b1100011".U) { // branch instructions
        switch(funct3) {
          is("b000".U) { when(op1 === op2) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // beq
          is("b001".U) { when(op1 =/= op2) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // bne
          is("b100".U) { when(op1.asSInt < op2.asSInt) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // blt
          is("b101".U) { when(op1.asSInt >= op2.asSInt) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // bge
          is("b110".U) { when( op1 < op2) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // bltu
          is("b111".U) { when(op1 >= op2) { nextPc := deReg.pc + bImmediate(31,2); flush := true.B } } // bgeu
        }
      }
      is("b0010111".U) { // auipc
        writeBack := true.B
        result := Cat(deReg.pc, 0.U(2.W)) + immediate // add upper immediate to pc
      }
      is("b0000011".U) { // load
        writeBack := true.B
        switch(funct3) {
          is("b000".U) { result := loadByte.asSInt.pad(32).asUInt } // lb (sign-extended)
          is("b001".U) { result := loadHalf.asSInt.pad(32).asUInt } // lh
          is("b010".U) { result := loadWord } // lw
          is("b100".U) { result := loadByte } // lbu (zero-extended)
          is("b101".U) { result := loadHalf } // lhu
        }
      }
      is("b0100011".U) { // store (supports aligned & unaligned sb, sh, sw)
        val wAddr0 = memWordAddr
        val wAddr1 = memWordAddr + 1.U
        val off    = loadAddr(1,0)

        val old0 = word0
        val old1 = word1

        val crossesWord = (funct3 === "b001".U && off === 3.U) || (funct3 === "b010".U && off =/= 0.U)

        // Mark initialized data/prog words as written
        when((data.nonEmpty).B && (wAddr0 >= dataStartWord) && (wAddr0 < dataEndWord)) { dataWritten(wAddr0 - dataStartWord) := true.B }
        when((wAddr0 >= textStartWord) && (wAddr0 < (textStartWord + program.length.U))) { progWritten(wAddr0 - textStartWord) := true.B }
        when(crossesWord) {
          when((data.nonEmpty).B && (wAddr1 >= dataStartWord) && (wAddr1 < dataEndWord)) { dataWritten(wAddr1 - dataStartWord) := true.B }
          when((wAddr1 >= textStartWord) && (wAddr1 < (textStartWord + program.length.U))) { progWritten(wAddr1 - textStartWord) := true.B }
        }

        // Merge new store bytes into the 64-bit window [old1, old0]
        val mask64  = Mux(funct3 === "b000".U, "hff".U(64.W),
                      Mux(funct3 === "b001".U, "hffff".U(64.W), "hffffffff".U(64.W))) << (off << 3)
        val data64  = deReg.rs2Val.pad(64) << (off << 3)
        val new64   = (Cat(old1, old0) & ~mask64) | (data64 & mask64)


        when(isPeriph) {
          // send word to peripherals
          io.bus.writeRequest(loadAddr, deReg.rs2Val)
        }.otherwise {        
          val idx0 = wAddr0(9, 0)
          mem0(idx0) := new64(7, 0)
          mem1(idx0) := new64(15, 8)
          mem2(idx0) := new64(23, 16)
          mem3(idx0) := new64(31, 24)

          when(crossesWord) {
            val idx1 = wAddr1(9, 0)
            mem0(idx1) := new64(39, 32)
            mem1(idx1) := new64(47, 40)
            mem2(idx1) := new64(55, 48)
            mem3(idx1) := new64(63, 56)
          }
        }
      }

      is("b1101111".U) { // jal
        writeBack := true.B
        result := Cat(deReg.pc + 1.U, 0.U(2.W))
        nextPc := deReg.pc + jImmediate(31,2)
        flush := true.B
      }
      is("b1100111".U) { // jalr
        writeBack := true.B
        result := Cat(deReg.pc + 1.U, 0.U(2.W))
        nextPc := (op1 + immediate)(31,2)
        flush := true.B
      }
    }
    /*--- Pipeline stage 5: WRITEBACK --- */
    when(writeBack && rd =/= 0.U) {
      regs(rd) := result
    }
  }
  pc := nextPc
  io.dbgRegs := regs

}
