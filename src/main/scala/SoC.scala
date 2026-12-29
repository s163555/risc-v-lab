package cpu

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

object SoC {
  val BoardClockFrequency: Int = 100000000
  val CpuFrequency: Int = 50000000
}

class SoC(
    program: Seq[Long],
    freq: Int = SoC.CpuFrequency,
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
  object BootState extends ChiselEnum {
    val sInit, sPollStatus, sWaitStatus, sWaitByte, sDone = Value
  }
  import BootState._

  val hasInitProg = program.nonEmpty
  val initRom     = VecInit(if (hasInitProg) program.map(_.U(32.W)) else Seq(0x13.U(32.W)))
  val bootState   = RegInit(if (hasInitProg) sInit else sPollStatus)
  val bootloading = RegInit(hasInitProg.B)
  val headerStep  = RegInit(0.U(3.W))
  val totalWords  = RegInit(0.U(16.W))
  val wordCount   = RegInit(0.U(16.W))
  val byteIdx     = RegInit(0.U(2.W))
  val wordShift   = RegInit(0.U(32.W))

  // preload = false: on the FPGA there is no elf file, the RAM simply starts empty
  val cpu = withReset(reset.asBool || bootloading) {
    Module(new Core(program, preload = false))
  }
  val leds = Module(new MemoryMappedLeds(ledCount))
	val uart = MemoryMappedUart(freq, baud, txBufferDepth = 8, rxBufferDepth = 8)
  cpu.io.memWrite.valid := false.B
  cpu.io.memWrite.bits.addr := wordCount(11, 0)
  cpu.io.memWrite.bits.data := DontCare

  val bootUartRead = WireDefault(false.B)
  val bootUartAddr = WireDefault(0.U(32.W))
  // Addres decode: Only selected peripheral sees request
  val toLeds = cpu.io.bus.addr === ledAddr
  val toUart = (cpu.io.bus.addr >= uartAddr) && (cpu.io.bus.addr < (uartAddr + 8.U))
  val cpuUsingUart = !bootloading && (cpu.io.bus.read || cpu.io.bus.write) && toUart
  val cpuReadsUart = RegInit(false.B)
  when(!bootloading && cpu.io.bus.read && toUart) {
    cpuReadsUart := true.B
  }

  switch(bootState) {
    is(sInit) {
      if (hasInitProg) {
        cpu.io.memWrite.valid     := true.B
        val romAddrWidth = log2Ceil(initRom.length.max(2))
        cpu.io.memWrite.bits.addr := wordCount(11, 0)
        cpu.io.memWrite.bits.data := initRom(wordCount(romAddrWidth - 1, 0))
        when(wordCount + 1.U === program.length.U) {
          wordCount   := 0.U
          bootloading := false.B
          bootState   := sPollStatus
        }.otherwise {
          wordCount := wordCount + 1.U
        }
      } else {
        bootloading := false.B
        bootState   := sPollStatus
      }
    }
    is(sPollStatus) {
      when(!cpuUsingUart && !cpuReadsUart) {
        bootUartRead := true.B
        bootUartAddr := 4.U
        bootState := sWaitStatus
      }
    }

    is(sWaitStatus) {
      when(uart.io.port.rdData(1)) {
        bootUartRead := true.B
        bootUartAddr := 0.U
        bootState := sWaitByte
      }.otherwise {
        bootState := sPollStatus
      }
    }
    is(sWaitByte) {
      val rxByte = uart.io.port.rdData(7, 0)
      bootState := sPollStatus

      switch(headerStep) {
        is(0.U) { when(rxByte === "hAA".U) { headerStep := 1.U } }
        is(1.U) {
          when(rxByte === "h55".U) {
            bootloading := true.B
            headerStep := 2.U
          }.elsewhen(rxByte === "hAA".U) {
            headerStep := 1.U
          }.otherwise {
            headerStep := 0.U
          }
        }
        is(2.U) {
          totalWords := Cat(0.U(8.W), rxByte)
          headerStep := 3.U
        }
        is(3.U) {
          val len = Cat(rxByte, totalWords(7, 0))
          totalWords := len
          wordCount  := 0.U
          byteIdx    := 0.U
          when(len === 0.U) { bootState := sDone }.otherwise { headerStep := 4.U }
        }
        is(4.U) {
          val nextWord = Cat(rxByte, wordShift(31, 8))
          wordShift := nextWord
          when(byteIdx === 3.U) {
            cpu.io.memWrite.valid := true.B
            cpu.io.memWrite.bits.addr := wordCount(11, 0)
            cpu.io.memWrite.bits.data := nextWord
            byteIdx := 0.U
            wordCount := wordCount + 1.U
            when(wordCount + 1.U === totalWords) { bootState := sDone }
          }.otherwise {
            byteIdx := byteIdx + 1.U
          }
        }
      }
    }
    is(sDone) {
      bootloading := false.B
      headerStep  := 0.U
      bootState   := sPollStatus
    }
  }
  // Peripherals IO drive
  // leds
  leds.io.port.read := false.B 
  leds.io.port.write := !bootloading && cpu.io.bus.write && toLeds
  leds.io.port.addr := cpu.io.bus.addr
  leds.io.port.wrData := cpu.io.bus.wrData
  // uart
  uart.io.port.read := Mux(bootloading || !cpuUsingUart, bootUartRead, cpu.io.bus.read && toUart)
  uart.io.port.write := !bootloading && cpu.io.bus.write && toUart
  uart.io.port.addr := Mux(bootloading || !cpuUsingUart, bootUartAddr, cpu.io.bus.addr - uartAddr)
  uart.io.port.wrData := cpu.io.bus.wrData

  // 1-cycle delayed rdData  
  val wasUart = RegNext(!bootloading && toUart && cpu.io.bus.read, false.B)
  cpu.io.bus.rdData := Mux(wasUart, uart.io.port.rdData, 0.U)

  io.halted := cpu.io.halted
  io.led := Mux(bootloading, wordCount(ledCount - 1, 0), leds.io.pins)
  io.uartTx := uart.io.pins.tx
  // io.uartRx := uart.io.pins.rx // or is it the other way around?
  uart.io.pins.rx := io.uartRx

}
