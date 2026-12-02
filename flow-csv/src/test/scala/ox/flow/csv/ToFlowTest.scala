package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.codec.SurplusDataHandler
import ox.flow.csv.codec.internal.DerivedRowDecoder
import ox.flow.csv.codec.internal.CsvRowEncoder
import ox.flow.csv.format.{Format, HeaderMode}

/** A parse hands back a flow whose element carries a header already read and rows still to come, so those rows are valid only while
  * that element is being handled. `toFlow` is the way out, and it has to consume them there: anything that lets them past the
  * element finds the parser closed and the producing fork joined, and yields a silently truncated prefix rather than throwing.
  *
  * Each of the three shapes is built from one builder, so the header mode is the only thing that differs, and each is run over
  * enough rows that a truncated prefix could not pass for the data.
  */
class ToFlowTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

  private case class Row(a: String, b: String)

  private val rowCount = 2000
  private val expectedRows = (1 to rowCount).map(i => Row(s"x$i", s"y$i")).toList
  private val header = Header(Seq("a", "b"))

  /** A header line, then the rows. */
  private val headedText = (1 to rowCount).map(i => s"x$i,y$i").mkString("a,b\n", "\n", "\n")

  /** The rows alone. */
  private val plainText = (1 to rowCount).map(i => s"x$i,y$i").mkString("", "\n", "\n")

  // The three classes directly, from one set of settings: the header mode is the only thing that differs between them, and
  // nothing here goes through the inline builder, whose macro reads the mode out of the settings type instead.
  private val settings = Format.Builder.Rfc4180.settings
  private val raw = Format.RawCsvFormat.fromSettingsValidated(settings)
  private val decoder =
    DerivedRowDecoder[Any, Row](formatHasNullString = false, allowRaggedRows = false, validatedFields = false, summon[SurplusDataHandler.Ignore[Row]])
  private val encoder = CsvRowEncoder[Row](formatHasNullString = false)
  private def forced =
    Format.forcedHeaderFormat[Row, Row, Any](raw, settings, decoder, encoder, summon[HeaderMode.ForceHeaderSized[Row]])

  private def noHead = Format.noHeaderFormat[Row, Row, Any](raw, settings, decoder, encoder)

  private def optional =
    Format.optionalHeaderFormat[Row, Row, Any](raw, settings, decoder, encoder, summon[HeaderMode.DataOrElseHeader[Row]])

  "a forced-header parse" should "give the header, then every row" in:
    val out = forced.parseCsv(Flow.fromValues(headedText)).toFlow.runToList()
    out.head shouldBe header
    out.tail shouldBe expectedRows

  it should "survive an unrelated run in between, and a second run of its own" in:
    val parsed = forced.parseCsv(Flow.fromValues(headedText))
    parsed.toFlow.runToList() should have size rowCount + 1
    Flow.fromValues(1, 2, 3).runToList()
    parsed.toFlow.runToList() should have size rowCount + 1

  "a headerless parse" should "give every row through toFlow, and no header" in:
    noHead.parseCsv(Flow.fromValues(plainText)).toFlow.runToList() shouldBe expectedRows

  it should "be re-runnable" in:
    val parsed = noHead.parseCsv(Flow.fromValues(plainText))
    parsed.toFlow.runToList() should have size rowCount
    parsed.toFlow.runToList() should have size rowCount

  "an optional-header parse" should "give every record through toFlow" in:
    // Rfc4180 over an all-String row reads the first record as data, so the header line arrives as a Row rather than a Header -
    // which is beside the point here: what matters is that all of them arrive.
    val out = optional.parseCsv(Flow.fromValues(headedText)).toFlow.runToList()
    out should have size rowCount + 1
    out.drop(1) shouldBe expectedRows

  it should "be re-runnable" in:
    val parsed = optional.parseCsv(Flow.fromValues(headedText))
    parsed.toFlow.runToList() should have size rowCount + 1
    parsed.toFlow.runToList() should have size rowCount + 1

  it should "read a header where the first record cannot be data" in:
    // an Int second column, so "a,b" cannot parse as a row and is taken as the header instead
    val out = Flow
      .fromValues((1 to 10).map(i => s"x$i,$i").mkString("a,b\n", "\n", "\n"))
      .parseCsv(Format.Rfc4180[WithInt])
      .toFlow
      .runToList()
    out.head shouldBe header
    out.tail should have size 10

  private case class WithInt(a: String, b: Int)
end ToFlowTest
