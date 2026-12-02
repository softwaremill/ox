package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.codec.default.nullFallback.given
import ox.flow.csv.{CsvFlow, HeadedOptCsvFlow}
import ox.flow.csv.format.{Format, ParserFormat}

/** An empty source has no first record, so there is nothing to carry a header beside: the parse is an empty flow, whatever shape the
  * format has. That makes the answer the same across formats - a forced header does not turn an empty file into a failure - and it
  * makes `(NoHeader, Flow.empty)` unreachable, since [[NoHeader]] needs a first record that turned out to be data.
  */
class EmptySourceTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

  private case class Row(a: String, b: String)

  /** The two ways a source can be empty: no element at all, and one element of empty text. */
  private def noElements = Flow.fromValues[String]()
  private def emptyText = Flow.fromValues("")

  // Each of these reads the first record as a header where the format admits one, so the pair is what an empty source would have had
  // to produce if it produced anything.
  private def maybeHeaded: Seq[(String, ParserFormat[HeadedOptCsvFlow, Row])] =
    Seq("Default" -> Format.Default[Row], "Rfc4180" -> Format.Rfc4180[Row], "Excel" -> Format.Excel[Row], "Tdf" -> Format.Tdf[Row])

  // No header either side, so the parse is the rows alone rather than a pair - empty all the same.
  private def headerless: Seq[(String, ParserFormat[CsvFlow, Row])] =
    Seq(
      "MySql" -> Format.MySql[Row],
      "Oracle" -> Format.Oracle[Row],
      "PostgreSqlCsv" -> Format.PostgreSqlCsv[Row],
      "InformixUnload" -> Format.InformixUnload[Row]
    )

  for (name, fmt) <- maybeHeaded do
    s"$name, which may read a header" should "yield an empty flow for a source with no elements" in:
      noElements.parseCsv(fmt).takeHeader.runToList() shouldBe empty

    it should "yield an empty flow for a source of empty text" in:
      emptyText.parseCsv(fmt).takeHeader.runToList() shouldBe empty

    it should "give no rows either, for either kind of empty source" in:
      noElements.parseCsv(fmt).dropHeader.runToList() shouldBe empty
      emptyText.parseCsv(fmt).dropHeader.runToList() shouldBe empty

    it should "still yield a pair once there is a record" in:
      noElements.concat(Flow.fromValues("a,b\r\n")).parseCsv(fmt).takeHeader.runToList() should have size 1

  for (name, fmt) <- headerless do
    s"$name, which reads no header" should "yield an empty flow for either kind of empty source" in:
      noElements.parseCsv(fmt).toFlow.runToList() shouldBe empty
      emptyText.parseCsv(fmt).toFlow.runToList() shouldBe empty
