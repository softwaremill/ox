package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.supervised
import ox.flow.Flow
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.codec.default.all.given
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.format.{Format, HasMissingData, HeaderMode}

/** A decoder can answer with the failure rather than throwing it, so one bad row does not end the parse and the verdict says which
  * row it was. Which failures are carried is the decoder's choice, not the format's - [[CsvRowDecoder.attempting]] is what makes
  * them elements.
  *
  * Only a failure of the row can be answered this way. Malformed CSV ends the parse, and so does a header that cannot be read:
  * those are the frame being wrong rather than one record.
  */
class AttemptParseTest extends AnyFlatSpec with Matchers:
  import AttemptParseTest.*

  private type RowDecodeException = CsvException.ParserException.DecodingException.RowDecodeException

  /** The derived decoder, answering with a row failure instead of throwing it. */
  private given attemptingRow: CsvRowDecoder[HasMissingData, RowDecodeException | Row] =
    CsvRowDecoder.derived[HasMissingData, Row].ignoreSurplus.attempting

  /** Deciding whether the first record is data needs a decoder that throws - the one above never does. */
  private given probingMode: HeaderMode.DataOrElseHeader[RowDecodeException | Row] =
    HeaderMode.DataOrElseHeader.probingWith(
      summon[HeaderMode.ForceHeaderSized[RowDecodeException | Row]],
      CsvRowDecoder.derived[HasMissingData, Row].ignoreSurplus.decodeRow
    )

  private def parse(text: String) =
    supervised(Format.Default[RowDecodeException | Row, Row].parseCsv(Flow.fromValues(text)).dropHeader.runToList())

  "a parse" should "keep going past a row that does not fit" in:
    val parsed = parse("a,1\r\nb,not-an-int\r\nc,3\r\n")
    parsed.collect { case r: Row => r } shouldBe List(Row("a", 1), Row("c", 3))
    parsed.count(_.isInstanceOf[CsvException]) shouldBe 1

  it should "carry the failure as a row failure, naming the field under it" in:
    parse("a,1\r\nb,not-an-int\r\n").collect { case e: RowDecodeException => e.fieldFailures.map(_.index) } shouldBe
      List(List(1))

  it should "say which line the row came from, and what it held" in:
    parse("a,1\r\nb,not-an-int\r\nc,3\r\n").collect { case e: RowDecodeException => (e.lineNumber, e.rawCells.toList) } shouldBe
      List((2L, List("b", "not-an-int")))

  it should "count the header among the lines" in:
    parse("name,age\r\na,1\r\nb,oops\r\n").collect { case e: RowDecodeException => e.lineNumber } shouldBe List(3L)

  it should "give every row plainly where none of them fails" in:
    parse("a,1\r\nb,2\r\n") shouldBe List(Row("a", 1), Row("b", 2))

  it should "read a first record that fits nothing as the header, not as a failure" in:
    supervised(
      Format.Default[RowDecodeException | Row, Row].parseCsv(Flow.fromValues("name,age\r\na,1\r\n")).toFlow.runToList()
    ) shouldBe List(Header(Seq("name", "age")), Row("a", 1))

  it should "carry a fallback that throws, wrapped" in:
    given ox.flow.csv.codec.MissingDataFallback[Int] with
      def missingFallback: Int = throw Boom
    given attempting: CsvRowDecoder[HasMissingData, RowDecodeException | Row] =
      CsvRowDecoder.derived[HasMissingData, Row].ignoreSurplus.attempting
    val parsed = supervised(
      Format.Default[RowDecodeException | Row, Row].parseCsv(Flow.fromValues("a,1\r\nb\r\n")).dropHeader.runToList()
    )
    parsed.collect { case e: RowDecodeException => (e.fieldFailures.map(_.index), e.getCause.getCause) } shouldBe
      List((List(1), Boom))

  "surplus" should "be dropped where the decoder ignores it" in:
    parse("a,1\r\nb,2,surplus\r\n") shouldBe List(Row("a", 1), Row("b", 2))

  it should "be carried as a row failure where the decoder refuses it" in:
    import ox.flow.csv.codec.default.all.given
    given refusing: CsvRowDecoder[HasMissingData, RowDecodeException | Row] =
      CsvRowDecoder
        .derived[HasMissingData, Row]
        .handlingSurplus((_, surplus) => throw Boom)
        .attempting
    val parsed = supervised(
      Format.Default[RowDecodeException | Row, Row].parseCsv(Flow.fromValues("a,1\r\nb,2,surplus\r\n")).dropHeader.runToList()
    )
    parsed.collect { case r: Row => r } shouldBe List(Row("a", 1))

  "parseCsvLines" should "terminate each element, and report the same way" in:
    supervised(Format.Default[Row, Row].parseCsvLines(Flow.fromValues("a,1", "b,2")).dropHeader.runToList()) shouldBe
      List(Row("a", 1), Row("b", 2))

  "a headerless format" should "carry a bad row without a header to read first" in:
    given CsvRowDecoder[Any, RowDecodeException | Row] =
      CsvRowDecoder.derived[Any, Row].ignoreSurplus.attempting
    val parsed = supervised(
      Format.InformixUnload[RowDecodeException | Row, Row].parseCsv(Flow.fromValues("a|1\nb|oops\n")).toFlow.runToList()
    )
    parsed.head shouldBe Row("a", 1)
    parsed(1) shouldBe a[CsvException]

  "recovering the throwing shape" should "be a map away" in:
    val thrown = intercept[CsvException]:
      supervised(
        Format
          .Default[RowDecodeException | Row, Row]
          .parseCsv(Flow.fromValues("a,1\r\nb,oops\r\n"))
          .transform((header, rows) => (header, rows.map { case e: CsvException => throw e; case r: Row => r }))
          .dropHeader
          .runToList()
      )
    thrown shouldBe a[CsvException.ParserException.DecodingException.RowDecodeException]

  it should "let the bad rows be dropped instead" in:
    supervised(
      Format
        .Default[RowDecodeException | Row, Row]
        .parseCsv(Flow.fromValues("a,1\r\nb,oops\r\nc,3\r\n"))
        .transform((header, rows) => (header, rows.collect { case r: Row => r }))
        .dropHeader
        .runToList()
    ) shouldBe List(Row("a", 1), Row("c", 3))

object AttemptParseTest:
  case class Row(a: String, b: Int)

  object Boom extends RuntimeException("not a verdict on the row")
