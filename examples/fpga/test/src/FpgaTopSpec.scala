package examples.fpga

import java.nio.file.Paths
import org.scalatest.funspec.AnyFunSpec

class FpgaTopSpec extends AnyFunSpec {
  // examples/fpga, found the same way rocket-config's tests do.
  val fpgaDir = os.Path(
    Paths.get(sys.env("MILL_TEST_RESOURCE_DIR")).toAbsolutePath
  ) / os.up / os.up

  private def onPath(cmd: String): Boolean =
    os.proc("sh", "-c", s"command -v $cmd").call(check = false).exitCode == 0

  describe("FpgaTop") {
    it("should generate valid System Verilog") {
      val files = EmitFpgaTop.emit(fpgaDir / "build" / "rtl")
      assert(files.exists(_.last == "FpgaTop.sv"))
    }

    it("should run hello on the FPGA top in Verilator") {
      assume(onPath("verilator"), "verilator is not installed")
      assume(
        onPath("riscv64-unknown-elf-gcc") || onPath("riscv64-elf-gcc"),
        "no RISC-V GCC (riscv64-unknown-elf-gcc or riscv64-elf-gcc) on PATH"
      )
      val result = FpgaFlow.simulate(fpgaDir, "hello")
      info(result.output.linesIterator.filter(_.startsWith("[")).mkString("\n"))
      assert(result.passed, s"see ${result.runDir / "sim.log"}")
      assert(result.output.contains("[uart] Hello world chip 0"))
    }
  }
}
