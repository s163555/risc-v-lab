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
class Cpu(program: Seq[Long]) extends Module {

  val io = IO(new Bundle {

    /** true when the program is finished */
    val halted = Output(Bool())

    /** the register file, so that tests can read it. Not connected on the board. */
    val dbgRegs = Output(Vec(32, UInt(32.W)))
  })

  // the program, this is your instruction memory
  val memory = VecInit(program.map(_.U(32.W)))

  // the register file. A Reg makes it easy to debug, a SyncReadMem is smaller later on.
  val regs = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))

  // the program counter, counts words, not bytes, so it is 2 bits narrower
  val pc = RegInit(0.U(30.W))

  // the instruction that is being executed right now
  val instr = memory(pc)

  // The instruction `ecall` has the value 0x73 and is the last instruction of every
  // test program, so the real halt condition is: instr === "h73".U
  val opcode = instr(6,0)
  val rd = instr(11,7)
  val funct3 = instr(14,12)
  val rs1 = instr(19,15)
  val rs2 = instr(24,20)
  val funct7 = instr(31,25)
  val immediate = instr(31,20).asSInt.pad(32).asUInt
  val uImmediate = Cat(instr(31,12), 0.U(12.W))
  val bImmediate = Cat(instr(31), instr(7), instr(30,25), instr(11,8), 0.U(1.W)).asSInt.pad(32).asUInt
  val op1 = regs(rs1)
  val op2 = Mux(opcode === "b0010011".U, immediate, regs(rs2))
  val shamt = op2(4,0)

  val result = WireDefault(0.U(32.W))
  val writeBack = WireDefault(false.B)
  val branchTaken = WireDefault(false.B)

  io.halted := instr === "h73".U

  when(!io.halted) {
    switch(opcode) {
      is("b0010011".U, "b0110011".U) { // addi and add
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
          is("b000".U) { branchTaken := op1 === op2 } // beq
          is("b001".U) { branchTaken := op1 =/= op2 } // bne
          is("b100".U) { branchTaken := op1.asSInt < op2.asSInt} // blt
          is("b101".U) { branchTaken := op1.asSInt >= op2.asSInt} // bge
          is("b110".U) { branchTaken := op1 < op2 } // bltu
          is("b111".U) { branchTaken := op1 >= op2} // bgeu
        }
      }
    }
    when(branchTaken) {
      pc := pc + bImmediate(31,2)
    }.otherwise {
      pc := pc + 1.U
    }
    when(writeBack && rd =/= 0.U) {
      regs(rd) := result
    }
  }
  io.dbgRegs := regs

}
