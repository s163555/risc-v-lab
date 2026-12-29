package lib.fpga

import chisel3._

class PLLE2_BASE(clkInPeriodNs: Double = 10.0, clkFbMult: Int = 8, clkOut0Divide: Int = 16)
    extends BlackBox(
      Map(
        "BANDWIDTH" -> "OPTIMIZED", "CLKFBOUT_MULT" -> clkFbMult, "CLKFBOUT_PHASE" -> 0.0,
        "CLKIN1_PERIOD" -> clkInPeriodNs, "CLKOUT0_DIVIDE" -> clkOut0Divide,
        "CLKOUT0_DUTY_CYCLE" -> 0.5, "CLKOUT0_PHASE" -> 0.0, "DIVCLK_DIVIDE" -> 1,
        "REF_JITTER1" -> 0.01, "STARTUP_WAIT" -> "FALSE"
      )
    ) {
  val io = IO(new Bundle {
    val CLKIN1 = Input(Clock()); val CLKFBIN = Input(Clock())
    val RST = Input(Bool()); val PWRDWN = Input(Bool())
    val CLKOUT0 = Output(Clock()); val CLKFBOUT = Output(Clock()); val LOCKED = Output(Bool())
  })
}

class BUFG extends BlackBox {
  val io = IO(new Bundle { val I = Input(Clock()); val O = Output(Clock()) })
}

trait ClockSource {
  def connect(boardClk: Clock): (Clock, Bool)
}

case class PllClockSource(outFreqHz: Int, boardFreqHz: Int = 100000000) extends ClockSource {
  val vcoFreq = boardFreqHz * 8
  require(vcoFreq % outFreqHz == 0, s"PLL VCO ($vcoFreq Hz) must be divisible by $outFreqHz Hz")

  def connect(boardClk: Clock): (Clock, Bool) = {
    val pll = Module(new PLLE2_BASE(1e9 / boardFreqHz.toDouble, 8, vcoFreq / outFreqHz))
    pll.io.CLKIN1 := boardClk; pll.io.CLKFBIN := pll.io.CLKFBOUT
    pll.io.RST := false.B; pll.io.PWRDWN := false.B
    val bufg = Module(new BUFG)
    bufg.io.I := pll.io.CLKOUT0
    (bufg.io.O, pll.io.LOCKED)
  }
}

case object DirectClockSource extends ClockSource {
  def connect(boardClk: Clock): (Clock, Bool) = (boardClk, true.B)
}
