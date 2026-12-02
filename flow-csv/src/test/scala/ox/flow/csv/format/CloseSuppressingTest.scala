package ox.flow.csv.format

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.CsvException

class CloseSuppressingTest extends AnyFlatSpec with Matchers:

  private class FailingCloseable(ex: Throwable) extends java.io.Closeable:
    def close(): Unit = throw ex

  private val ok = new java.io.Closeable:
    def close(): Unit = ()

  "closeSuppressing" should "keep the failure in flight and suppress the close failure" in:
    val inFlight = RuntimeException("original")
    val onClose = java.io.IOException("on close")
    Format.closeSuppressing(FailingCloseable(onClose), inFlight)
    inFlight.getSuppressed.toList shouldBe List(onClose)

  it should "adapt and throw the close failure when nothing is in flight" in:
    val onClose = org.apache.commons.csv.CSVException("broken")
    val e = intercept[CsvException.ParserException.MalformedCsvException]:
      Format.closeSuppressing(FailingCloseable(onClose), null)
    e.detail shouldBe "broken"

  it should "do nothing when the close succeeds" in:
    val inFlight = RuntimeException("original")
    Format.closeSuppressing(ok, inFlight)
    inFlight.getSuppressed shouldBe empty

end CloseSuppressingTest
