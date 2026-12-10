package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.codec.CsvRowEncoder
import ox.flow.csv.codec.internal.DerivedRowEncoder
import ox.flow.csv.format.{CsvFormatOf, Format}
import ox.supervised
import scala.compiletime.testing.typeCheckErrors

class InOutFormatTest extends AnyFlatSpec with Matchers:
  import InOutFormatTest.*

  "a format whose Out carries a failure" should "parse into the wider type" in:
    supervised:
      fmt.parseCsv(Flow.fromValues("x,y\n")).toFlow.runToList() shouldBe List(Bad("x"))

  it should "print the narrow type" in:
    supervised:
      fmt.writeCsv(CsvFlow(Flow.fromValues(Row("a", "b")))).runToList() shouldBe List("a,b\r\n")

  it should "refuse to print the failure, which In does not admit" in:
    val errs = typeCheckErrors(
      """ox.flow.csv.InOutFormatTest.fmt.writeCsv(ox.flow.csv.CsvFlow(ox.flow.Flow.fromValues(ox.flow.csv.InOutFormatTest.Bad("x"))))"""
    )
    errs should not be empty

object InOutFormatTest:
  case class Row(a: String, b: String)
  case class Bad(cell: String)

  private val settings = Format.Builder.Rfc4180Strict.settings
  private val raw = Format.RawCsvFormat.fromSettingsValidated(settings)

  /** Always answers with the failure branch, so `Out` has to be the wider type. */
  private val failingDecoder: CsvRowDecoder[Any, Row | Bad] =
    row => Bad(if row(0) == null then "" else row(0).nn)

  /** Decodes to `Row | Bad`, prints only `Row`. */
  val fmt: CsvFormatOf[CsvFlow, Row | Bad, Row] =
    Format.noHeaderFormat[Row | Bad, Row, Any](raw, settings, failingDecoder, DerivedRowEncoder[Any, Row](formatHasNullString = false))
