import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import lib.Executable

/** Checks the path from the Cpu, over io.bus, into MemoryMappedLeds and out to the pins.
  *
  * It uses build/blinkfast.out, which is demo/blink.s with a delay of 8 instead of
  * 1000000, so the whole walk can be simulated in a few hundred cycles.
  */
class SoCTest extends AnyFlatSpec with ChiselScalatestTester {

  def words(name: String): Seq[Long] =
    Executable.from(s"build/$name.out").getSegment(".text").getWords

  behavior of "SoC"

  it should "write the LED register over the bus" in {
    test(new SoC(words("blinkfast"))) { dut =>
      dut.clock.setTimeout(0)
      dut.clock.step(20)
      // the first sw in the program writes 1, so LED0 must be on
      dut.io.led.expect(1.U)
    }
  }

  it should "walk a one across the LEDs" in {
    test(new SoC(words("blinkfast"))) { dut =>
      dut.clock.setTimeout(0)

      val seen = scala.collection.mutable.Set[BigInt]()
      for (_ <- 0 until 800) {
        seen += dut.io.led.peek().litValue
        dut.clock.step()
      }

      val list = seen.toSeq.sorted
      println("LED patterns seen: " + list.map("0x" + _.toString(16)).mkString(" "))
      assert(list.contains(BigInt(1)), "LED0 never lit")
      assert(list.contains(BigInt(2)), "the pattern did not move to LED1")
      assert(list.contains(BigInt(4)), "the pattern did not move to LED2")
      assert(list.contains(BigInt(8)), "the pattern did not move to LED3")
    }
  }

}
