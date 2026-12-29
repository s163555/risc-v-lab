package cpu

import chisel3._
import chisel3.util._
import lib.Executable
import lib.fpga._
import lib.peripherals.{MemoryMappedUart, StringStreamer}

object Nexys4Top extends App {
  val progName = sys.env.getOrElse("PROG", "blink")
  val program = Executable.from(s"build/$progName.out").getSegment(".text").getWords

  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new Nexys4Top(program = program, useCpu = true),
    Array("--target-dir", "generated/nexys4"),
    Array(
      "-disable-all-randomization",
      "-strip-debug-info",
      "-o=generated/nexys4/Nexys4Top.v"
    )
  )
}

class Nexys4Top(
    freq: Int = SoC.CpuFrequency,
    baud: Int = 9600,
    porCycles: Int = 1 << 16,
    blinkBits: Int = 24,
    program: Seq[Long] = Seq(0x13L),
    useCpu: Boolean = false,
    clockSource: Option[ClockSource] = None
) extends Module {
  require(porCycles > 0, "porCycles must be positive")
  require(blinkBits >= 1 && blinkBits <= 31, "blinkBits must be in 1 to 31")

  val io = IO(new Bundle {

    /** 16 user LEDs */
    val led = Output(UInt(16.W))

    /** 16 slide switches */
    val sw = Input(UInt(16.W))

    /** user buttons, BTNC is used as `reset` */
    val btnU = Input(Bool())
    val btnD = Input(Bool())
    val btnL = Input(Bool())
    val btnR = Input(Bool())

    /** seven segment display, segments CA to CG and DP, active low */
    val seg = Output(UInt(8.W))

    /** seven segment display anodes, active low */
    val an = Output(UInt(8.W))

    /** UART pins */
    val uartTx = Output(Bool())
    val uartRx = Input(Bool())
  })

  val (socClock, pllLocked) = clockSource.getOrElse(PllClockSource(freq, SoC.BoardClockFrequency)).connect(clock)

  val porCounter = RegInit(0.U(32.W))
  val porDone = porCounter >= porCycles.U
  when(!porDone && pllLocked) {
    porCounter := porCounter + 1.U
  }

  val sysReset = reset.asBool || !pllLocked || !porDone

  withClockAndReset(socClock, sysReset) {
    if (useCpu) {
      // the processor drives the LEDs and the UART through the bus
      val soc = Module(new SoC(program, freq, baud))
      io.led := soc.io.led
      io.uartTx := soc.io.uartTx
      soc.io.uartRx := io.uartRx
    } else {
      val stringStreamer = StringStreamer(s"Hello from the Nexys4DDR at $freq Hz\r\n")
      val mmUart = MemoryMappedUart(freq, baud, txBufferDepth = 8, rxBufferDepth = 8)
      stringStreamer.io.port <> mmUart.io.port
      io.uartTx := mmUart.io.pins.tx
      mmUart.io.pins.rx := io.uartRx

      // rotating heartbeat on the lower 8 LEDs
      val divider = Counter(1 << blinkBits)
      val heartbeat = RegInit(1.U(8.W))
      when(divider.inc()) { heartbeat := heartbeat.rotateLeft(1) }
      io.led := io.sw(15, 8) ## heartbeat
    }

    io.seg := "b1111_1111".U
    io.an := "b1111_1111".U
  }
}