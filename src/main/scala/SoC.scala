import chisel3._
import chisel3.util._

import lib.peripherals.{MemoryMappedLeds, MemoryMappedUart}

/** The processor plus the LEDs behind it.
  *
  * The Cpu puts every access to 0xF000_0000 and above out on io.bus, and the LED
  * controller answers it. The demo program writes to 0xF000_1000.
  *
  * @param program  the instructions to run, from an .elf file
  * @param freq     clock frequency in Hz, needed by the UART baud generator
  * @param baud     baud rate of the UART
  * @param ledCount how many LEDs the board has, 16 on both the Nexys 4 DDR and the Basys 3
  */
class SoC(
    program: Seq[Long],
    freq: Int = 100000000,
    baud: Int = 9600,
    ledCount: Int = 16
    ) extends Module {

  val io = IO(new Bundle {

    /** true when the program executed an ecall, the demo never does */
    val halted = Output(Bool())

    /** the LED pins */
    val led = Output(UInt(ledCount.W))

    /** UART pins */
    val uartTx = Output(Bool())
    val uartRx = Input(Bool())
  })

  // Adresses for peripherals
  val ledAddr  = "hF0001000".U(32.W)
  val uartAddr = "hF0002000".U(32.W)

  // preload = false: on the FPGA there is no elf file, the RAM simply starts empty
  val cpu = Module(new Cpu(program, preload = false))
  val leds = Module(new MemoryMappedLeds(ledCount))
	val uart = MemoryMappedUart(freq, baud, txBufferDepth = 8, rxBufferDepth = 8)

  // Addres decode: Only selected peripheral sees request
  val toLeds = cpu.io.bus.addr === ledAddr
  val toUart = (cpu.io.bus.addr >= uartAddr) && (cpu.io.bus.addr < (uartAddr + 8.U))

  // Peripherals IO drive
  // leds
  leds.io.port.read := false.B 
  leds.io.port.write := cpu.io.bus.write && toLeds
  leds.io.port.addr := cpu.io.bus.addr
  leds.io.port.wrData := cpu.io.bus.wrData
  // uart
  uart.io.port.read   := cpu.io.bus.read && toUart
  uart.io.port.write  := cpu.io.bus.write && toUart
  uart.io.port.addr   := cpu.io.bus.addr - uartAddr
  uart.io.port.wrData := cpu.io.bus.wrData

  // 1-cycle delayed rdData  
  val wasUart = RegNext(toUart && cpu.io.bus.read, false.B)
  cpu.io.bus.rdData := Mux(wasUart, uart.io.port.rdData, 0.U)

  io.halted := cpu.io.halted
  io.led := leds.io.pins
  io.uartTx := uart.io.pins.tx
  // io.uartRx := uart.io.pins.rx // or is it the other way around?
  uart.io.pins.rx := io.uartRx

}
