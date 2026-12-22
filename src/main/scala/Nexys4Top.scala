import chisel3._
import chisel3.util._
import lib.Executable
import lib.peripherals.{MemoryMappedUart, StringStreamer}

object Nexys4Top extends App {
  val progName = sys.env.getOrElse("PROG", "blink")
  val program = Executable.from(s"build/$progName.out").getSegment(".text").getWords

  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new Nexys4Top(100000000, 9600, program = program, useCpu = true),
    Array("--target-dir", "generated/nexys4"),
    Array(
      "-disable-all-randomization",
      "-strip-debug-info",
      "-o=generated/nexys4/Nexys4Top.v"
    )
  )
}

/** Board bring-up ("blinking LED") top level for the Digilent Nexys 4 DDR / Nexys A7-100T.
  *
  * Pin assignments live in `vivado/Nexys4DDR.xdc`, which uses the exact port names of this
  * module (`clock`, `reset`, `io_led`, `io_sw`, ...). Keep the two in sync.
  *
  * What it exercises:
  *  - `io_led(7, 0)`  rotating heartbeat, proves clock, reset and the power-on reset below
  *  - `io_led(15, 8)` mirrors `io_sw(15, 8)`, proves the board inputs
  *  - `io_uartTx`     streams a string once, proves the UART pins and the baud rate
  *
  * Chisel 3.5 initializes registers only while `reset` is asserted (see the generated Verilog:
  * `if (reset) q <= init`). On the FPGA nothing asserts reset after configuration, so a
  * power-on reset is generated here. `reset` itself is wired to the center button (BTNC),
  * which allows a manual reset at any time.
  *
  * @param freq       clock frequency in Hz (100 MHz on the Nexys 4 DDR)
  * @param baud       baud rate of the UART
  * @param porCycles  number of cycles the power-on reset is asserted
  * @param blinkBits  log2 of the heartbeat divider, 24 is about 6 Hz at 100 MHz
  */
class Nexys4Top(
    freq: Int,
    baud: Int,
    porCycles: Int = 1 << 16,
    blinkBits: Int = 24,
    program: Seq[Long] = Seq(0x13L),
    useCpu: Boolean = false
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

  // power-on reset generator, this counter starts at 0 after configuration
  val porCounter = RegInit(0.U(32.W))
  val porDone = porCounter >= porCycles.U
  when(!porDone) {
    porCounter := porCounter + 1.U
  }

  // everything below is held in reset until the power-on reset is done
  val sysReset = reset.asBool || !porDone

  withReset(sysReset) {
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
