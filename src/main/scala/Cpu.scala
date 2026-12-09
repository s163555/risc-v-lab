import chisel3._
import chisel3.util._

/** The RISC-V processor.
  *
  * This is the file you build up step by step. Right now it is an empty shell that
  * only contains the three things every step needs:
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

  // TODO step 2: fetch, decode, execute, write back.
  // The instruction `ecall` has the value 0x73 and is the last instruction of every
  // test program, so the real halt condition is: instr === "h73".U
  io.halted := true.B

  io.dbgRegs := regs

}
