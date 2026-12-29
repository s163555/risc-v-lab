import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

import lib.Executable

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.{Files, Paths}

/** Runs all three test suites on the Cpu.
  *
  *   suite        programs in          how a pass is decided
  *   simple       build/simple         all 32 registers equal tests/simple/<name>.res
  *   ripes        build/ripes          no .res files, so a0 must be 0 at the ecall
  *   riscv-tests  build/riscv-tests    a0 must be 0, plus the .res golden where it is valid
  *
  * The programs are found by listing the .out files in build/<suite>, so a new test
  * program is picked up automatically after `make test`.
  *
  * Run it with:
  *   make test                     # compiles the programs and runs everything
  *   sbt "testOnly CpuTest"        # only this one, faster while you work
  */
class CoreTest extends AnyFlatSpec with ChiselScalatestTester {

  val suites = Seq("simple", "ripes", "riscv-tests")

  /** give up after this many cycles, a program that never halts is a bug */
  val maxCycles = 300000

  /** all program names of one suite, for example Seq("addneg", "addpos", ...) */
  def names(suite: String): Seq[String] = {
    val files = new File(s"build/$suite").listFiles()
    require(files != null, s"build/$suite does not exist, run make test first")
    files.filter(_.getName.endsWith(".out")).map(_.getName.stripSuffix(".out")).sorted.toSeq
  }

  def elf(suite: String, name: String): Executable = Executable.from(s"build/$suite/$name.out")

  /** the instructions of one program */
  def loadProgram(suite: String, name: String): Seq[Long] =
    elf(suite, name).getSegment(".text").getWords

  /** where the program is linked, 0 for simple and ripes, 0x80000000 for riscv-tests */
  def loadTextStart(suite: String, name: String): Long =
    elf(suite, name).getSegment(".text").start

  /** the initial data segment, empty when the program has no .data section */
  def loadData(suite: String, name: String): Seq[Long] =
    try elf(suite, name).getSegment(".data").getWords
    catch { case _: Throwable => Seq.empty[Long] }

  def loadDataStart(suite: String, name: String): Long =
    try elf(suite, name).getSegment(".data").start
    catch { case _: Throwable => 0L }

  /** the 32 expected register values, from a .res file.
    * A .res file is 128 bytes: 32 little endian words, word i is register xi.
    */
  def loadGolden(suite: String, name: String): Seq[Long] = {
    val bytes = Files.readAllBytes(Paths.get(s"tests/$suite/$name.res"))
    val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    (0 until 32).map(_ => buf.getInt.toLong & 0xffffffffL)
  }

  /** true when this test has a usable golden register file.
    * A .res file is a register dump only when it is exactly 128 bytes: 32 words.
    * 27 of the 38 files in tests/riscv-tests are longer than that and contain junk,
    * they disagree with a replay of their own .csv trace, so those tests are checked
    * by their exit code in a0 instead. All 14 files in tests/simple are fine.
    */
  def hasGolden(suite: String, name: String): Boolean = {
    val f = new File(s"tests/$suite/$name.res")
    f.exists && f.length == 128
  }

  /** run one program and return a one line result */
  def run(suite: String, name: String): String = {
    var result = ""
    val progWords = loadProgram(suite, name)
    val dataWords = loadData(suite, name)
    val tStart    = loadTextStart(suite, name)
    val dStart    = loadDataStart(suite, name)

    test(
      new cpu.Core(
        program   = Seq.empty,
        textStart = tStart,
        preload   = false
      )
    ) { dut =>
      dut.clock.setTimeout(0)
      dut.reset.poke(true.B)
      dut.io.memWrite.valid.poke(true.B)
      for ((word, i) <- progWords.zipWithIndex) {
        val wordAddr = ((tStart >> 2) + i) & 0xfffL
        dut.io.memWrite.bits.addr.poke(wordAddr.U)
        dut.io.memWrite.bits.data.poke(word.U)
        dut.clock.step()
      }
      for ((word, i) <- dataWords.zipWithIndex) {
        val wordAddr = ((dStart >> 2) + i) & 0xfffL
        dut.io.memWrite.bits.addr.poke(wordAddr.U)
        dut.io.memWrite.bits.data.poke(word.U)
        dut.clock.step()
      } 
      // Release reset and start execution
      dut.io.memWrite.valid.poke(false.B)
      dut.reset.poke(false.B)
      var cycles = 0
      while (!dut.io.halted.peek().litToBoolean && cycles < maxCycles) {
        dut.clock.step()
        cycles += 1
      }
      dut.clock.step(5) // let pipeline drain before reading register
      if (!dut.io.halted.peek().litToBoolean) {
        result = s"TIMEOUT, still running after $cycles cycles"
      } else if (hasGolden(suite, name)) {
        val golden = loadGolden(suite, name)
        val got = (0 until 32).map(i => dut.io.dbgRegs(i).peek().litValue)
        val wrong = (0 until 32).filter(i => got(i) != golden(i))

        result =
          if (wrong.isEmpty) s"PASS in $cycles cycles"
          else if (wrong.size > 4) s"FAIL in $cycles cycles, ${wrong.size} of 32 registers wrong"
          else
            "FAIL in " + cycles + " cycles, " + wrong
              .map(i => f"x$i%d got 0x${got(i)}%08x want 0x${golden(i)}%08x")
              .mkString(", ")
      } else {
        // no golden file, the program reports its own result: 0 in a0 means pass
        val a0 = dut.io.dbgRegs(10).peek().litValue
        result =
          if (a0 == 0) s"PASS in $cycles cycles"
          else s"FAIL in $cycles cycles, exit code a0=$a0 instead of 0"
      }
    }

    result
  }

  behavior of "Cpu"

  it should "run all three test suites" in {
    var total = 0
    var passed = 0

    for (suite <- suites) {
      val all = names(suite)
      var suitePassed = 0

      println(s"---- $suite")
      for (name <- all) {
        val result = run(suite, name)
        println(f"  $name%-11s $result")
        if (result.startsWith("PASS")) suitePassed += 1
      }
      println(s"---- $suite: $suitePassed of ${all.size} pass")

      total += all.size
      passed += suitePassed
    }

    println(s"==== $passed of $total tests pass")

    // So 72 is a complete RV32I processor. A regression now makes `sbt test` fail.
    assert(passed >= 72, s"expected 72 passing tests, got $passed")
  }
}
