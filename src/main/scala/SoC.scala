import chisel3._
import chisel3.util._

import lib.peripherals.MemoryMappedLeds

/** The processor plus the LEDs behind it.
  *
  * The Cpu puts every access to 0xF000_0000 and above out on io.bus, and the LED
  * controller answers it. The demo program writes to 0xF000_1000.
  *
  * @param program  the instructions to run, from an .elf file
  * @param ledCount how many LEDs the board has, 16 on both the Nexys 4 DDR and the Basys 3
  */
class SoC(program: Seq[Long], ledCount: Int = 16) extends Module {

  val io = IO(new Bundle {

    /** true when the program executed an ecall, the demo never does */
    val halted = Output(Bool())

    /** the LED pins */
    val led = Output(UInt(ledCount.W))
  })

  // preload = false: on the FPGA there is no elf file, the RAM simply starts empty
  val cpu = Module(new Cpu(program, preload = false))
  val leds = Module(new MemoryMappedLeds(ledCount))

  cpu.io.bus <> leds.io.port

  io.halted := cpu.io.halted
  io.led := leds.io.pins

}
