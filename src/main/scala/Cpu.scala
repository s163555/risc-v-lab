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
  val busWait  = RegInit(false.B)
  val busStall = WireDefault(false.B)

  val instr = memory(pc - textStartWord)
  val instrReg = RegInit(0x13.U(32.W)) // 0x13 = NOP
  val pcReg    = RegInit(0.U(30.W))
  when(!busStall) {
    instrReg := Mux(flush, 0x13.U(32.W), instr)
    pcReg    := pc
  }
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
  when(!busStall) {
    deReg := Mux(flush || io.halted, deNop, deNext)
  }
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

// 4-byte memory with per-byte write enable
val banks = Seq.fill(4)(Mem(1024, UInt(8.W)))
val dataWritten = RegInit(VecInit(Seq.fill(data.length.max(1))(VecInit(Seq.fill(4)(false.B)))))
val progWritten = RegInit(VecInit(Seq.fill(program.length.max(1))(VecInit(Seq.fill(4)(false.B)))))

// Helper: reads 1 byte from bank b, falling back to preloaded ELF data with preload=true
def readBankByte(b: Int, wordAddr: UInt): UInt = {
  val idx = wordAddr(9, 0)
  val ramVal = banks(b).read(idx)
  val inProg = (wordAddr >= textStartWord) && (wordAddr < (textStartWord + program.length.U))
  val pIdx = wordAddr - textStartWord
  val progByte = memory(pIdx)(8 * b + 7, 8 * b)

  if (preload) {
    val inData = (data.nonEmpty).B && (wordAddr >= dataStartWord) && (wordAddr < dataEndWord)
    val dIdx   = wordAddr - dataStartWord
    Mux(inData && !dataWritten(dIdx)(b), dataInitVec(dIdx)(8 * b + 7, 8 * b),
    Mux(inProg && !progWritten(pIdx)(b), progByte, ramVal))
  } else {
    Mux(inProg, progByte, ramVal)
  }
}

// Above 0xF000_0000: peripherals on io.bus; below: 4 kB internal RAM
val isPeriph    = loadAddr(31, 28) === "hF".U
val memWordAddr = loadAddr(31, 2)
val byteOffset  = loadAddr(1, 0)

// Each bank b accesses either memWordAddr (b >= byteOffset) or memWordAddr + 1 (b < byteOffset)
val bankWordAddrs = (0 until 4).map(b => Mux(b.U < byteOffset, memWordAddr + 1.U, memWordAddr))
val bankBytes = VecInit((0 until 4).map(b => readBankByte(b, bankWordAddrs(b))))
// val loadWindow = Mux(isPeriph, 0.U(32.W), ((bankBytes.asUInt ## bankBytes.asUInt) >> (byteOffset << 3))(31, 0))
val loadWindow = Mux(isPeriph, io.bus.rdData, ((bankBytes.asUInt ## bankBytes.asUInt) >> (byteOffset << 3))(31, 0))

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
        when(isPeriph && !busWait) {
          io.bus.read := true.B
          io.bus.addr := loadAddr
          busWait     := true.B
          busStall    := true.B
          nextPc      := pc
        }.otherwise {
          busWait := false.B
          writeBack := true.B
          switch(funct3) {
            is("b000".U) { result := loadByte.asSInt.pad(32).asUInt } // lb (sign-extended)
            is("b001".U) { result := loadHalf.asSInt.pad(32).asUInt } // lh
            is("b010".U) { result := loadWord } // lw
            is("b100".U) { result := loadByte } // lbu (zero-extended)
            is("b101".U) { result := loadHalf } // lhu
          }
        }
      }
      is("b0100011".U) { // store (supports aligned & unaligned sb, sh, sw)
      when(isPeriph) {
        io.bus.writeRequest(loadAddr, deReg.rs2Val)
      }.otherwise {
        val numBytes = Mux(funct3 === "b000".U, 1.U(3.W),
                       Mux(funct3 === "b001".U, 2.U(3.W), 4.U(3.W)))
        val rs2Bytes = VecInit((0 until 4).map(i => deReg.rs2Val(8 * i + 7, 8 * i)))

        for (b <- 0 until 4) {
          val byteIdx = (b.U - byteOffset)(1, 0) // which byte of rs2Val lands in bank b
          when(byteIdx < numBytes) {
            val wAddr = bankWordAddrs(b)
            banks(b).write(wAddr(9, 0), rs2Bytes(byteIdx))

            if (preload) {
              when((data.nonEmpty).B && (wAddr >= dataStartWord) && (wAddr < dataEndWord)) {
                dataWritten(wAddr - dataStartWord)(b) := true.B
              }
              when((wAddr >= textStartWord) && (wAddr < (textStartWord + program.length.U))) {
                progWritten(wAddr - textStartWord)(b) := true.B
              }
            }
          }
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
