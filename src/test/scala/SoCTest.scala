import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import lib.Executable

/** Checks the path from the cpu, over io.bus, into MemoryMappedLeds and out to the pins.
  *
  * It uses build/blinkfast.out, which is demo/blink.s with a delay of 8 instead of
  * 1000000, so the whole walk can be simulated in a few hundred cycles.
  */
class SoCTest extends AnyFlatSpec with ChiselScalatestTester {

  def words(name: String): Seq[Long] =
    Executable.from(s"build/$name.out").getSegment(".text").getWords

  behavior of "SoC"

  it should "write the LED register over the bus" in {
    test(new cpu.SoC(words("blinkfast"))) { dut =>
      dut.clock.setTimeout(0)
      dut.clock.step(words("blinkfast").length + 10)
      // the first sw in the program writes 1, so LED0 must be on
      dut.io.led.expect(1.U)
    }
  }

  it should "walk a one across the LEDs" in {
    test(new cpu.SoC(words("blinkfast"))) { dut =>
      dut.clock.setTimeout(0)

      val seen = scala.collection.mutable.Set[BigInt]()
      for (_ <- 0 until 800) {
        seen += dut.io.led.peek().litValue
        dut.clock.step()
      }

      val list = seen.toSeq.sorted
      //println("LED patterns seen: " + list.map("0x" + _.toString(16)).mkString(" "))
      assert(list.contains(BigInt(1)), "LED0 never lit")
      assert(list.contains(BigInt(2)), "the pattern did not move to LED1")
      assert(list.contains(BigInt(4)), "the pattern did not move to LED2")
      assert(list.contains(BigInt(8)), "the pattern did not move to LED3")
    }
  }
  it should "send the characters of hello over the UART" in {
    test(new cpu.SoC(words("hellofast"), baud = 115200)) { dut =>
      dut.clock.setTimeout(0)
      dut.io.uartRx.poke(true.B)

      // an idle line is high
      dut.io.uartTx.expect(true.B)

      // the first sw puts a character into the transmit buffer, watch for the start bit
      var cycles = 0
      while (dut.io.uartTx.peek().litToBoolean && cycles < 5000) {
        dut.clock.step()
        cycles += 1
      }
      assert(!dut.io.uartTx.peek().litToBoolean, "the UART never started a character")
      println("first UART start bit after " + cycles + " cycles")

      // hello only writes to 0xF0002000, so the LEDs must stay dark
      dut.io.led.expect(0.U)
    }
  }
  it should "print the full hello string over the UART" in {
  // 96 kHz / 9600 baud = 10 cycles per bit (fast simulation, exact integer ratio)
  test(new cpu.SoC(words("hello"), freq = 96000, baud = 9600)) { dut =>
    dut.clock.setTimeout(0)
    dut.io.uartRx.poke(true.B)

    val bitCycles = 10
    val received = new StringBuilder
    var idleCycles = 0

    // Keep listening until the line stays idle for 200 cycles after transmission
    while (idleCycles < 200 && received.length < 100) {
      if (!dut.io.uartTx.peek().litToBoolean) {
        // Start bit detected: advance 1.5 bit periods to sample the center of bit 0 (LSB)
        dut.clock.step(bitCycles + bitCycles / 2)
        var ch = 0
        for (i <- 0 until 8) {
          if (dut.io.uartTx.peek().litToBoolean) {
            ch |= (1 << i)
          }
          dut.clock.step(bitCycles)
        }
        received += ch.toChar
        idleCycles = 0
      } else {
        dut.clock.step()
        idleCycles += 1
      }
    }

    println(s"UART received: '${received.toString}'")
    assert(received.toString == "This is a longer message, and hopefully you receive it.\r\n")
  }
}

}
