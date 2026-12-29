package cpu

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
class Core(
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

  class EmBundle extends Bundle {
    val rd        = UInt(5.W)
    val aluResult = UInt(32.W)
    val bankAddrs = Vec(4, UInt(12.W))
    val rs2Val    = UInt(32.W)
    val opcode    = UInt(7.W)
    val funct3    = UInt(3.W)
    val writeBack = Bool()
    val isEcall   = Bool()
  }

  val io = IO(new Bundle {

    /** true when the program is finished */
    val halted = Output(Bool())

    /** the register file, so that tests can read it. Not connected on the board. */
    val dbgRegs = Output(Vec(32, UInt(32.W)))

    /* peripherals here, LEDs, uart, etc */
    val bus = Bus.RequestPort()

    /* write port for hardware bootloader */
    val memWrite = Input(Valid(new Bundle {
      val addr = UInt(12.W) // 4096 words = 16 KB unified RAM
      val data = UInt(32.W)
    }))
  })

  // no bus request unless memory asks
  io.bus.init()

  /*--- Pipeline stage 1: FETCH --- */
  // the program, this is your instruction memory
  val imem  = SyncReadMem(4096, UInt(32.W))
  val banks = Seq.fill(4)(Mem(4096, UInt(8.W)))
  val bankWrEn = WireDefault(VecInit(Seq.fill(4)(false.B)))
  val bankWrAddr = WireDefault(VecInit(Seq.fill(4)(0.U(12.W))))
  val bankWrData = WireDefault(VecInit(Seq.fill(4)(0.U(8.W))))
  for (b <- 0 until 4) {
    when(bankWrEn(b)) {
      banks(b).write(bankWrAddr(b), bankWrData(b))
    }
  }
  val textStartWord = (textStart >> 2).U(30.W)
  val pc = RegInit(textStartWord)
  val nextPc = WireDefault(pc + 1.U)
  val flush = WireDefault(false.B)
  val busWait = RegInit(false.B)
  val busStall = WireDefault(false.B)
  val loadStall = WireDefault(false.B)
  val stall = busStall || loadStall
  val pcReg = RegInit(0.U(30.W))
  val fetchAddr = Mux(stall, pcReg(10, 0), Mux(flush, nextPc(10, 0), pc(10, 0)))
  val imemData = imem.read(fetchAddr, true.B)
  val resetDone = RegNext(true.B, false.B)
  val instrReg = Mux(resetDone, imemData, 0x13.U(32.W))
  when(!stall) {
    pcReg := Mux(flush, nextPc, pc)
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

  val decSelectedImm = MuxLookup(decOpcode, decImmediate)(Seq(
    "b0110111".U -> decUImmediate, // lui
    "b0010111".U -> decUImmediate, // auipc
    "b0100011".U -> decSImmediate // store
  ))

  // nop used on reset and when flushing pc
  val deNop = WireDefault(0.U.asTypeOf(new DeBundle))
  deNop.opcode := "b0010011".U // addi x0, x0, 0
  val deReg = RegInit(deNop)
  val emNop = 0.U.asTypeOf(new EmBundle)
  val emReg = RegInit(emNop)
  val exResult    = WireDefault(0.U(32.W))
  val exWriteBack = WireDefault(false.B)
  val wbResult    = WireDefault(0.U(32.W))
  val wbWriteBack = WireDefault(false.B)

  // Priority: Stage 3 (newest) > Stage 4 (older) > Register File
  val fwdOp1 = Mux(exWriteBack && (deReg.rd =/= 0.U) && (deReg.rd === decRs1), exResult,
              Mux(wbWriteBack && (emReg.rd =/= 0.U) && (emReg.rd === decRs1), wbResult, regs(decRs1)))
  val fwdOp2 = Mux(exWriteBack && (deReg.rd =/= 0.U) && (deReg.rd === decRs2), exResult,
              Mux(wbWriteBack && (emReg.rd =/= 0.U) && (emReg.rd === decRs2), wbResult, regs(decRs2)))

  // Load-use hazard detection (Load in Stage 3 whose rd matches Stage 2 rs1 or rs2)
  val decUsesRs1 = decOpcode =/= "b0110111".U && decOpcode =/= "b0010111".U && decOpcode =/= "b1101111".U
  val decUsesRs2 = decOpcode === "b0110011".U || decOpcode === "b0100011".U || decOpcode === "b1100011".U
  val exIsLoad   = deReg.opcode === "b0000011".U
  when(exIsLoad && (deReg.rd =/= 0.U) && ((decUsesRs1 && deReg.rd === decRs1) || (decUsesRs2 && deReg.rd === decRs2))) {
    loadStall := true.B
  }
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
  deNext.isEcall := (instrReg === "h00000073".U) || (instrReg === "h00100073".U) // edge-case: ecall or ebreak
  when(!busStall) {
    deReg := Mux(flush || loadStall || io.halted, deNop, deNext)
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
  val exWordAddr   = loadAddr(13, 2)
  val exByteOffset = loadAddr(1, 0)

  when(!io.halted && !busStall) {
    switch(opcode) {
      is("b0010011".U, "b0110011".U) { // alu operations (r-type and i-type)
        exWriteBack := true.B
        switch(funct3) { 
          is("b000".U) { exResult := Mux(opcode === "b0110011".U && funct7 === "b0100000".U, op1 - op2, op1 + op2) } // addi, add, sub
          is("b100".U) { exResult := op1 ^ op2 } // xor, xori
          is("b110".U) { exResult := op1 | op2 } // or, ori
          is("b111".U) { exResult := op1 & op2 } // and, andi
          is("b010".U) { exResult := (op1.asSInt < op2.asSInt).asUInt } // slt, slti (signed int comparison)
          is("b011".U) { exResult := (op1 < op2).asUInt } // sltu, sltiu (unsigned int comparison)
          is("b001".U) { exResult := (op1 << shamt)(31,0) } // sll, slli
          is("b101".U) { exResult := Mux(funct7 === "b0100000".U, (op1.asSInt >> shamt).asUInt, op1 >> shamt) } // srl, srli, sra, srai 
        }
      }
      is("b0110111".U) { // load upper immediate
        exWriteBack := true.B
        exResult := immediate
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
        exWriteBack := true.B
        exResult := Cat(deReg.pc, 0.U(2.W)) + immediate // add upper immediate to pc
      }
      is("b0000011".U, "b0100011".U) { // load and store
        exResult := loadAddr
      }
      is("b1101111".U) { // jal
        exWriteBack := true.B
        exResult := Cat(deReg.pc + 1.U, 0.U(2.W))
        nextPc := deReg.pc + jImmediate(31,2)
        flush := true.B
      }
      is("b1100111".U) { // jalr
        exWriteBack := true.B
        exResult := Cat(deReg.pc + 1.U, 0.U(2.W))
        nextPc := (op1 + immediate)(31,2)
        flush := true.B
      }
      is("b0001111".U) { // fence
      }

    }
  }
  val emNext = Wire(new EmBundle)
  emNext.rd := rd
  emNext.aluResult := exResult
  for (b <- 0 until 4) {
    emNext.bankAddrs(b) := Mux(b.U < exByteOffset, exWordAddr + 1.U, exWordAddr)
  }
  emNext.rs2Val := deReg.rs2Val
  emNext.opcode := opcode
  emNext.funct3 := funct3
  emNext.writeBack := exWriteBack
  emNext.isEcall := deReg.isEcall

  when(!busStall) {
    emReg := Mux(io.halted, emNop, emNext)
  }

/*--- Pipeline stage 4: MEMORY --- */
  val memAddr = emReg.aluResult
  val isPeriph = memAddr(31, 28) === "hF".U
  val byteOffset = memAddr(1, 0)
  val bankBytes  = VecInit((0 until 4).map(b => banks(b).read(emReg.bankAddrs(b))))
  val rawWord = Mux(isPeriph, io.bus.rdData, bankBytes.asUInt)
  val loadWindow = ((rawWord ## rawWord) >> (byteOffset << 3))(31, 0)

  val loadWord = loadWindow
  val loadByte = loadWindow(7, 0)
  val loadHalf = loadWindow(15, 0)

  val halted = RegInit(false.B)
  when(emReg.isEcall && !busStall) {
    halted := true.B
  }

  io.halted := halted
  wbResult := emReg.aluResult
  wbWriteBack := emReg.writeBack
  
  when(!io.halted) {
    switch(emReg.opcode) {
      is("b0000011".U) { // Load
        when(isPeriph && !busWait) {
          io.bus.read := true.B
          io.bus.addr := memAddr
          busWait := true.B
          busStall := true.B
          wbWriteBack := false.B
        }.otherwise {
          busWait := false.B
          wbWriteBack := true.B
          switch(emReg.funct3) {
            is("b000".U) { wbResult := loadByte.asSInt.pad(32).asUInt }
            is("b001".U) { wbResult := loadHalf.asSInt.pad(32).asUInt }
            is("b010".U) { wbResult := loadWord }
            is("b100".U) { wbResult := loadByte }
            is("b101".U) { wbResult := loadHalf }
          }
        }
      }
      is("b0100011".U) { // Store
        when(isPeriph) {
          val shiftedWrData = emReg.rs2Val << (byteOffset << 3)
          io.bus.writeRequest(memAddr, shiftedWrData)
        }.otherwise {
          val numBytes = Mux(emReg.funct3 === "b000".U, 1.U(3.W),
                         Mux(emReg.funct3 === "b001".U, 2.U(3.W), 4.U(3.W)))
          val rs2Bytes = VecInit((0 until 4).map(i => emReg.rs2Val(8 * i + 7, 8 * i)))
          for (b <- 0 until 4) {
            val byteIdx = (b.U - byteOffset)(1, 0)
            when(byteIdx < numBytes) {
              bankWrEn(b)   := true.B
              bankWrAddr(b) := emReg.bankAddrs(b)
              bankWrData(b) := rs2Bytes(byteIdx)
            }
          }
        }
      }
    }

    when(wbWriteBack && emReg.rd =/= 0.U) {
      regs(emReg.rd) := wbResult
    }
  }

  when(io.memWrite.valid) {
    imem.write(io.memWrite.bits.addr(10, 0), io.memWrite.bits.data)
    for (b <- 0 until 4) {
      bankWrEn(b)   := true.B
      bankWrAddr(b) := io.memWrite.bits.addr(10, 0)
      bankWrData(b) := io.memWrite.bits.data(8 * b + 7, 8 * b)
    }
  }
  pc := Mux(stall, pc, Mux(flush, nextPc + 1.U, nextPc))

  io.dbgRegs := regs

}
