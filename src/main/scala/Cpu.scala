import chisel3._
import chisel3.util._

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
  textStart: Long = 0L
  ) extends Module {

  val io = IO(new Bundle {

    /** true when the program is finished */
    val halted = Output(Bool())

    /** the register file, so that tests can read it. Not connected on the board. */
    val dbgRegs = Output(Vec(32, UInt(32.W)))
  })

  /*--- Pipeline phase 1: FETCH --- */
  // the program, this is your instruction memory
  val memory = VecInit(program.map(_.U(32.W)))
  val textStartWord = (textStart >> 2).U(30.W)
  val pc = RegInit(textStartWord)
  val nextPc = WireDefault(pc + 1.U)
  val instr = memory(pc - textStartWord)
  /*--- Pipeline phase 2: DECODE --- */
  // the register file
  val regs = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))
  val opcode = instr(6,0)
  val rd = instr(11,7)
  val funct3 = instr(14,12)
  val rs1 = instr(19,15)
  val rs2 = instr(24,20)
  val funct7 = instr(31,25)
  val immediate = instr(31,20).asSInt.pad(32).asUInt
  val uImmediate = Cat(instr(31,12), 0.U(12.W))
  val bImmediate = Cat(instr(31), instr(7), instr(30,25), instr(11,8), 0.U(1.W)).asSInt.pad(32).asUInt
  val jImmediate = Cat(instr(31), instr(19,12), instr(20), instr(30,21), 0.U(1.W)).asSInt.pad(32).asUInt
  val sImmediate = Cat(instr(31,25), instr(11,7)).asSInt.pad(32).asUInt

  val op1 = regs(rs1)
  val op2 = Mux(opcode === "b0010011".U, immediate, regs(rs2))
  val shamt = op2(4,0)

  /*--- Pipeline phase 3: EXECUTE --- */
  val loadAddr = op1 + immediate
  val storeAddr = op1 + sImmediate
  val result = WireDefault(0.U(32.W))
  val writeBack = WireDefault(false.B)

  /*--- Pipeline phase 4: MEMORY --- */
  val dataInitVec = VecInit(if (data.nonEmpty) data.map(_.U(32.W)) else Seq(0.U(32.W)))
  val dataStartWord = (dataStart >> 2).U(30.W)
  val dataEndWord = ((dataStart >> 2) + data.length.toLong).U(30.W)
  val inDataRange = (data.nonEmpty).B && (loadAddr(31,2) >= dataStartWord) && (loadAddr(31,2) < dataEndWord)
  val dataWordIdx = (loadAddr(31,2) - dataStartWord)

  // 4-byte RAM banks
  val mem0 = Mem(4096, UInt(8.W))
  val mem1 = Mem(4096, UInt(8.W))
  val mem2 = Mem(4096, UInt(8.W))
  val mem3 = Mem(4096, UInt(8.W))

  // track writing to RAM
  val dataWritten = RegInit(VecInit(Seq.fill(data.length.max(1))(false.B)))
  val progWritten = RegInit(VecInit(Seq.fill(program.length.max(1))(false.B)))
  val loadWordIdx = loadAddr(13,2)
  val inProgRange = (loadAddr(31,2) >= textStartWord) && (loadAddr(31,2) < (textStartWord + program.length.U))
  val progWordIdx = loadAddr(31,2) - textStartWord
  val ramWord = Cat(mem3(loadWordIdx), mem2(loadWordIdx), mem1(loadWordIdx), mem0(loadWordIdx))
  val useDataInit = inDataRange && !dataWritten(dataWordIdx)
  val useProgInit = inProgRange && !progWritten(progWordIdx)
  val loadWord = Mux(useDataInit, dataInitVec(dataWordIdx),
                 Mux(useProgInit, memory(progWordIdx), ramWord))
  val loadByte = MuxLookup(loadAddr(1,0), 0.U(8.W), Seq(
    0.U -> loadWord(7,0),
    1.U -> loadWord(15,8),
    2.U -> loadWord(23,16),
    3.U -> loadWord(31,24)
  ))
  val loadHalf = Mux(loadAddr(1) === 0.U, loadWord(15,0), loadWord(31,16))

  io.halted := instr === "h73".U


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
        result := uImmediate
      }
      is("b1100011".U) { // branch instructions
        switch(funct3) {
          is("b000".U) { when(op1 === op2) { nextPc := pc + bImmediate(31,2)} } // beq
          is("b001".U) { when(op1 =/= op2) { nextPc := pc + bImmediate(31,2)} } // bne
          is("b100".U) { when(op1.asSInt < op2.asSInt) { nextPc := pc + bImmediate(31,2)} } // blt
          is("b101".U) { when(op1.asSInt >= op2.asSInt) { nextPc := pc + bImmediate(31,2)} } // bge
          is("b110".U) { when( op1 < op2) { nextPc := pc + bImmediate(31,2)} } // bltu
          is("b111".U) { when(op1 >= op2) { nextPc := pc + bImmediate(31,2)} } // bgeu
        }
      }
      is("b0010111".U) { // auipc
        writeBack := true.B
        result := Cat(pc, 0.U(2.W)) + uImmediate // add upper immediate to pc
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
      is("b0100011".U) { // store
        val wIdx = storeAddr(13,2)
        val storeInData = (data.nonEmpty).B && (storeAddr(31,2) >= dataStartWord) && (storeAddr(31,2) < dataEndWord)
        val storeDataIdx = storeAddr(31,2) - dataStartWord
        val storeInProg = (storeAddr(31,2) >= textStartWord) && (storeAddr(31,2) < (textStartWord + program.length.U))
        val storeProgIdx = storeAddr(31,2) - textStartWord

        val baseWord = Mux(storeInData && !dataWritten(storeDataIdx), dataInitVec(storeDataIdx),
                       Mux(storeInProg && !progWritten(storeProgIdx), memory(storeProgIdx),
                           Cat(mem3(wIdx), mem2(wIdx), mem1(wIdx), mem0(wIdx))))
        when(storeInData) { dataWritten(storeDataIdx) := true.B }
        when(storeInProg) { progWritten(storeProgIdx) := true.B }

        switch(funct3) {
          is("b000".U) { // sb
            mem0(wIdx) := Mux(storeAddr(1,0) === 0.U, op2(7,0), baseWord(7,0))
            mem1(wIdx) := Mux(storeAddr(1,0) === 1.U, op2(7,0), baseWord(15,8))
            mem2(wIdx) := Mux(storeAddr(1,0) === 2.U, op2(7,0), baseWord(23,16))
            mem3(wIdx) := Mux(storeAddr(1,0) === 3.U, op2(7,0), baseWord(31,24))
          }
          is("b001".U) { // sh
            mem0(wIdx) := Mux(storeAddr(1) === 0.U, op2(7,0), baseWord(7,0))
            mem1(wIdx) := Mux(storeAddr(1) === 0.U, op2(15,8), baseWord(15,8))
            mem2(wIdx) := Mux(storeAddr(1) === 1.U, op2(7,0), baseWord(23,16))
            mem3(wIdx) := Mux(storeAddr(1) === 1.U, op2(15,8), baseWord(31,24))
          }
          is("b010".U) { // sw
            mem0(wIdx) := op2(7,0)
            mem1(wIdx) := op2(15,8)
            mem2(wIdx) := op2(23,16)
            mem3(wIdx) := op2(31,24)
          }
        }
      }
      is("b1101111".U) { // jal
        writeBack := true.B
        result := Cat(pc + 1.U, 0.U(2.W))
        nextPc := pc + jImmediate(31,2)
      }
      is("b1100111".U) { // jalr
        writeBack := true.B
        result := Cat(pc + 1.U, 0.U(2.W))
        nextPc := (op1 + immediate)(31,2)
      }
    }
    /*--- Pipeline phase 5: WRITEBACK --- */
    pc := nextPc

    when(writeBack && rd =/= 0.U) {
      regs(rd) := result
    }
  }
  io.dbgRegs := regs

}
