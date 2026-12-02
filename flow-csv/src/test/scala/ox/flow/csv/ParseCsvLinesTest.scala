package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

/** `parseCsv` splits on the record separator and concatenates elements as they arrive, so a flow whose elements are lines without
  * their separators reads as a single record. `parseCsvLines` ends each element with the format's own separator first.
  */
class ParseCsvLinesTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

  private case class Row(a: String, b: String)

  private val lines = Flow.fromValues("x1,y1", "x2,y2", "x3,y3")

  "parseCsv over unterminated lines" should "run them together into one record" in:
    // the three lines concatenate to `x1,y1x2,y2x3,y3`, which is one record of two cells
    val out = lines.parseCsv(Format.Rfc4180[Row]).toFlow.runToList()
    out should have size 1

  "parseCsvLines" should "read each element as its own record" in:
    val out = lines.parseCsvLines(Format.Rfc4180[Row]).toFlow.runToList()
    out shouldBe List(Row("x1", "y1"), Row("x2", "y2"), Row("x3", "y3"))

  it should "not add a second separator to a line that has one" in:
    // a mix: some lines carry the separator, some do not, and neither gains an empty record
    val mixed = Flow.fromValues("x1,y1\r\n", "x2,y2", "x3,y3\r\n")
    mixed.parseCsvLines(Format.Rfc4180[Row]).toFlow.runToList() shouldBe
      List(Row("x1", "y1"), Row("x2", "y2"), Row("x3", "y3"))

  it should "use the format's own separator, not a hardcoded one" in:
    // Excel writes CRLF as well, but a format built with LF must terminate with LF: a CRLF would leave a stray CR in the last cell
    val fmt = Format.Builder.Rfc4180.withRecordSeparator("\n").build[Row]
    fmt.parseCsvLines(lines).toFlow.runToList() shouldBe List(Row("x1", "y1"), Row("x2", "y2"), Row("x3", "y3"))

  it should "give an empty flow for no lines at all" in:
    Flow.fromValues[String]().parseCsvLines(Format.Rfc4180[Row]).toFlow.runToList() shouldBe empty
