import chisel3._
import chisel3.util._
import lib.Executable
import lib.peripherals.{MemoryMappedUart, StringStreamer}

class PLLE2_BASE(
    clkInPeriodNs: Double = 10.0,
    clkFbMult: Int = 8,
    clkOut0Divide: Int = 16 // CLKOUT0 = 800 MHz / 16 = 50 MHz
) extends BlackBox(
      Map(
        "BANDWIDTH"          -> "OPTIMIZED",
        "CLKFBOUT_MULT"      -> clkFbMult,
        "CLKFBOUT_PHASE"     -> 0.0,
        "CLKIN1_PERIOD"      -> clkInPeriodNs,
        "CLKOUT0_DIVIDE"     -> clkOut0Divide,
        "CLKOUT0_DUTY_CYCLE" -> 0.5,
        "CLKOUT0_PHASE"      -> 0.0,
        "DIVCLK_DIVIDE"      -> 1,
        "REF_JITTER1"        -> 0.01,
        "STARTUP_WAIT"       -> "FALSE"
      )
    ) {
  val io = IO(new Bundle {
    val CLKIN1   = Input(Clock())
    val CLKFBIN  = Input(Clock())
    val RST      = Input(Bool())
    val PWRDWN   = Input(Bool())
    val CLKOUT0  = Output(Clock())
    val CLKFBOUT = Output(Clock())
    val LOCKED   = Output(Bool())
  })
}

class BUFG extends BlackBox {
  val io = IO(new Bundle {
    val I = Input(Clock())
    val O = Output(Clock())
  })
}

object Basys3Top extends App {
  val progName = sys.env.getOrElse("PROG", "blink")
  val program = Executable.from(s"build/$progName.out").getSegment(".text").getWords

  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new Basys3Top(program = program, useCpu = true),
    Array("--target-dir", "generated/basys3"),
    Array(
      "-disable-all-randomization",
      "-strip-debug-info",
      "-o=generated/basys3/Basys3Top.v"
    )
  )
}

class Basys3Top(
    freq: Int = SoC.CpuFrequency,
    baud: Int = 9600,
    porCycles: Int = 1 << 16,
    blinkBits: Int = 24,
    program: Seq[Long] = Seq(0x13L),
    useCpu: Boolean = false
) extends Module {
  require(porCycles > 0, "porCycles must be positive")
  require(blinkBits >= 1 && blinkBits <= 31, "blinkBits must be in 1 to 31")

  val vcoFreq = 800000000
  require(vcoFreq % freq == 0, s"PLL VCO ($vcoFreq Hz) must be divisible by freq ($freq Hz)")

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
    val an = Output(UInt(4.W))

    /** UART pins */
    val uartTx = Output(Bool())
    val uartRx = Input(Bool())
  })

    val pll = Module(new PLLE2_BASE(clkOut0Divide = vcoFreq / freq))
    pll.io.CLKIN1  := clock
    pll.io.CLKFBIN := pll.io.CLKFBOUT
    pll.io.RST     := false.B // Never drop PLL lock on BTNC press
    pll.io.PWRDWN  := false.B

    val bufg = Module(new BUFG)
    bufg.io.I := pll.io.CLKOUT0

    withClockAndReset(bufg.io.O, reset.asBool || !pll.io.LOCKED) {
      val porCounter = RegInit(0.U(32.W))
      val porDone = porCounter >= porCycles.U
      when(!porDone) {
        porCounter := porCounter + 1.U
      }

      val sysReset = reset.asBool || !pll.io.LOCKED || !porDone

    withReset(sysReset) {
      if (useCpu) {
        // the processor drives the LEDs and the UART through the bus
        val soc = Module(new SoC(program, freq, baud))
        io.led := soc.io.led
        io.uartTx := soc.io.uartTx
        soc.io.uartRx := io.uartRx
      } else {
        val stringStreamer = StringStreamer(s"Hello from the Basys3 at $freq Hz\n")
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
}