package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.format.Format
import ox.flow.csv.format.HasMissingData

/** [[ox.flow.csv.format.HasMissingData]] says a row may be short of the target's field count, and the missing trailing fields come
  * from a [[ox.flow.csv.codec.MissingDataFallback]] - which the decoder then demands at compile time. Without the marker such a row
  * fails at runtime instead, and no fallback is needed to build the format.
  *
  * The marker is the whole of the difference between a format and its `Strict` twin, so these pin both sides of it: nothing else
  * in the suite would notice if a lenient format quietly became strict, or the other way round.
  */
class RaggedRowsTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */

  import RaggedRowsTest.Row

  private val shortRow = Flow.fromValues("x1\r\n")

  "a lenient format" should "fill the missing trailing field from the fallback" in:
    import ox.flow.csv.codec.default.missingDataFallback.given
    Format.Rfc4180[Row, Row].parseCsv(shortRow).toFlow.runToList() shouldBe List(Row("x1", ""))

  it should "not build at all without a fallback in scope" in:
    assertDoesNotCompile("""ox.flow.csv.format.Format.Rfc4180[ox.flow.csv.RaggedRowsTest.Row, ox.flow.csv.RaggedRowsTest.Row]""")

  "a strict format" should "build with no fallback in scope, since no row may be short" in:
    assertCompiles("""ox.flow.csv.format.Format.Rfc4180Strict[ox.flow.csv.RaggedRowsTest.Row, ox.flow.csv.RaggedRowsTest.Row]""")

  it should "carry a short row as a failure rather than filling it" in:
    // the first record falls back to being read as the header when it cannot parse as data, so the short row has to come after one
    type Bad = CsvException.ParserException.DecodingException.RowDecodeException
    given CsvRowDecoder[Any, Bad | Row] = CsvRowDecoder.derived[Any, Row].ignoreSurplus.attempting
    Format
      .Rfc4180Strict[Bad | Row, Row]
      .parseCsv(Flow.fromValues("x1,y1\r\nx2\r\n"))
      .toFlow
      .runToList()
      .collect { case e: CsvException.ParserException.DecodingException.RowDecodeException => e.fieldFailures.map(_.getClass) } shouldBe
      List(List(classOf[CsvException.ParserException.DecodingException.RowDecodeException.FieldFailure.UnexpectedMissingColumn]))

  "withRaggedRows" should "turn a strict builder lenient" in:
    import ox.flow.csv.codec.default.missingDataFallback.given
    val fmt = Format.Builder.Rfc4180Strict.withRaggedRows.build[Row, Row, HasMissingData]
    fmt.parseCsv(shortRow).toFlow.runToList() shouldBe List(Row("x1", ""))

object RaggedRowsTest:
  case class Row(a: String, b: String)
