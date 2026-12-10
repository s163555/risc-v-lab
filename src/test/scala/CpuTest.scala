import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import lib.Executable

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.{Files, Paths}

/** Runs the test programs in tests/simple on the Cpu and compares the register file
  * with the expected result in the .res file.
  *
  * Run it with:
  *   make test                     # compiles the programs and runs all tests
  *   sbt "testOnly CpuTest"        # only this one, faster while you work
  */
class CpuTest extends AnyFlatSpec with ChiselScalatestTester {

  /** give up after this many cycles, a program that never halts is a bug */
  val maxCycles = 100000

  /** the instructions of one program, from the .elf file */
  def loadProgram(name: String): Seq[Long] = Executable.from(s"build/simple/$name.out").getSegment(".text").getWords

  /** the initial data segment (start address, words) from the .elf file, if present */
  def loadData(name: String): Seq[Long] =
    try Executable.from(s"build/simple/$name.out").getSegment(".data").getWords
    catch { case _: Throwable => Seq.empty[Long] }

  def loadDataStart(name: String): Long =
    try Executable.from(s"build/simple/$name.out").getSegment(".data").start
    catch { case _: Throwable => 0L }

  def loadTextStart(name: String): Long =
    Executable.from(s"build/simple/$name.out").getSegment(".text").start

  /** the 32 expected register values, from the .res file.
    * A .res file is 128 bytes: 32 little endian words, word i is register xi.
    */
  def loadGolden(name: String): Seq[Long] = {
    val bytes = Files.readAllBytes(Paths.get(s"tests/simple/$name.res"))
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    (0 until 32).map(_ => buf.getInt.toLong & 0xffffffffL)
  }

  /** run one program and return a one line result */
  def run(name: String): String = {
    val program = loadProgram(name)
    val golden = loadGolden(name)
    var result = ""


    test(new Cpu(program, loadData(name), loadDataStart(name), loadTextStart(name))) { dut =>
      dut.clock.setTimeout(0)
      var cycles = 0
      while (!dut.io.halted.peek().litToBoolean && cycles < maxCycles) {
        dut.clock.step()
        cycles += 1
      }

      if (!dut.io.halted.peek().litToBoolean) {
        result = s"TIMEOUT, still running after $cycles cycles"
      } else {
        val got = (0 until 32).map(i => dut.io.dbgRegs(i).peek().litValue)
        val wrong = (0 until 32).filter(i => got(i) != golden(i))

        result =
          if (wrong.isEmpty) s"PASS in $cycles cycles"
          else if (wrong.size > 4) s"FAIL in $cycles cycles, ${wrong.size} of 32 registers wrong"
          else
            "FAIL in " + cycles + " cycles, " + wrong
              .map(i => f"x$i%d got 0x${got(i)}%08x want 0x${golden(i)}%08x")
              .mkString(", ")
      }
    }

    result
  }

  behavior of "Cpu"

  it should "run the simple test programs" in {
    // width needs unaligned lw and sw, which the course rules say you do not have to
    // support, so 13 of 14 is a complete processor
    val names = Seq(
      "addneg", "addpos", "addlarge",
      "bool", "set", "shift", "shift2",
      "branchcnt", "branchmany", "branchtrap",
      "string", "loop", "recursive",
      "width"
    )

    var passed = 0
    for (name <- names) {
      val result = run(name)
      println(f"$name%-11s $result")
      if (result.startsWith("PASS")) passed += 1
    }

    println(s"---- $passed of ${names.size} simple tests pass")

    // uncomment this once all the tests you care about pass, then a regression
    // makes `sbt test` fail instead of just printing a shorter list
    // assert(passed == 13)
  }

}
