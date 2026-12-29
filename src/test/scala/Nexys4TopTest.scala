import chisel3._
import chiseltest._
import lib.fpga._
import org.scalatest.flatspec.AnyFlatSpec

class Nexys4TopTest extends AnyFlatSpec with ChiselScalatestTester {

  behavior of "Nexys4Top"

  // short power-on reset and fast heartbeat to keep the simulation fast
  val porCycles = 8
  val blinkBits = 3

  it should "mirror the switches to the upper LEDs" in {
    test(new cpu.Nexys4Top(100000000, 115200, porCycles, blinkBits, clockSource = Some(DirectClockSource))) { dut =>
      dut.io.sw.poke(0xabcd.U)

      // the switch mirror is combinational, it works already during the power-on reset
      dut.io.led.expect(0xab01.U)
    }
  }

  it should "blink the heartbeat after the power-on reset" in {
    test(new cpu.Nexys4Top(100000000, 115200, porCycles, blinkBits, clockSource = Some(DirectClockSource))) { dut =>
      dut.io.sw.poke(0xabcd.U)

      // held at its init value of 1 while the power-on reset is asserted
      dut.io.led.expect(0xab01.U)

      dut.clock.step(porCycles + 3 * (1 << blinkBits))

      // rotated three times to the left: 1, 2, 4, 8
      dut.io.led.expect(0xab08.U)
    }
  }

  it should "blank the seven segment display" in {
    test(new cpu.Nexys4Top(100000000, 115200, porCycles, blinkBits, clockSource = Some(DirectClockSource))) { dut =>
      dut.io.seg.expect(0xff.U)
      dut.io.an.expect(0xff.U)
    }
  }

  it should "start sending on the UART after the power-on reset" in {
    test(new cpu.Nexys4Top(100000000, 115200, porCycles, blinkBits, clockSource = Some(DirectClockSource))) { dut =>
      dut.io.uartRx.poke(true.B)

      // idle line is high
      dut.io.uartTx.expect(true.B)

      dut.clock.step(porCycles + 2)

      // the string streamer sends its first character, watch for the start bit
      var cycles = 0
      while (dut.io.uartTx.peek().litToBoolean && cycles < 1000) {
        dut.clock.step()
        cycles += 1
      }
      assert(!dut.io.uartTx.peek().litToBoolean, "UART never left the idle state")
    }
  }

}
