package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.supervised
import ox.flow.Flow
import ox.flow.csv.codec.SurplusDataHandler
import ox.flow.csv.codec.default.all.given
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.format.Format

/** A parse carries a row that does not fit `T` as a [[CsvException]] among the rows rather than throwing, so one bad row does not
  * end the parse and the verdict says which row it was.
  *
  * Only a failure of the row is reported this way. Malformed CSV ends the parse, and so does a header that cannot be read: those
  * are the frame being wrong rather than one record.
  */
class AttemptParseTest extends AnyFlatSpec with Matchers:
  import AttemptParseTest.*

  private type RowDecodeException = CsvException.ParserException.DecodingException.RowDecodeException

  private def parse(text: String) =
    supervised(Format.Default[Row].attemptParseCsv(Flow.fromValues(text)).dropHeader.runToList())

  /** A surplus mode other than the default is reachable only through the constructors: the seeds name [[SurplusDataHandler.Ignore]]
    * outright, and `withSurplusMode` does not exist yet.
    */
  private def surplusMode[M[t] <: SurplusDataHandler[t]](using M[Row]) =
    import ox.flow.csv.format.{HasMissingData, HeaderMode, HeaderModeSetting, IgnoreEmptyLines, SurplusModeSetting}
    Format.optionalHeader[
      Row,
      HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[M]
    ](Format.DefaultApache, Format.Builder.unsafeFromSettings(Format.Builder.Default.settings))

  private def refusingSurplus = surplusMode[SurplusDataHandler.Throw]

  private def boomingSurplus =
    given Booming[Row] = Booming[Row]()
    surplusMode[Booming]

  "a parse" should "keep going past a row that does not fit" in:
    val parsed = parse("a,1\r\nb,not-an-int\r\nc,3\r\n")
    parsed.collect { case r: Row => r } shouldBe List(Row("a", 1), Row("c", 3))
    parsed.count(_.isInstanceOf[CsvException]) shouldBe 1

  it should "carry the failure as a row failure, naming the field under it" in:
    parse("a,1\r\nb,not-an-int\r\n").collect { case e: RowDecodeException => e.fieldFailures.map(_.index) } shouldBe
      List(List(1))

  it should "carry a row the settings refuse for its width, where the format refuses one" in:
    val parsed = supervised(refusingSurplus.attemptParseCsv(Flow.fromValues("a,1\r\nb,2,surplus\r\n")).dropHeader.runToList())
    parsed.collect { case e: RowDecodeException => e.getCause.getCause.getClass } shouldBe
      List(classOf[CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns])

  it should "say which line the row came from, and what it held" in:
    parse("a,1\r\nb,not-an-int\r\nc,3\r\n").collect { case e: RowDecodeException => (e.lineNumber, e.rawCells.toList) } shouldBe
      List((2L, List("b", "not-an-int")))

  it should "count the header among the lines" in:
    val parsed = supervised(
      Format.Default[Row].attemptParseCsv(Flow.fromValues("name,age\r\na,1\r\nb,oops\r\n")).dropHeader.runToList()
    )
    parsed.collect { case e: RowDecodeException => e.lineNumber } shouldBe List(3L)

  it should "drop a surplus by default, since every format ignores one unless told otherwise" in:
    parse("a,1\r\nb,2,surplus\r\n") shouldBe List(Row("a", 1), Row("b", 2))

  it should "give every row plainly where none of them fails" in:
    parse("a,1\r\nb,2\r\n") shouldBe List(Row("a", 1), Row("b", 2))

  it should "read a first record that fits nothing as the header, not as a failure" in:
    supervised(Format.Default[Row].attemptParseCsv(Flow.fromValues("name,age\r\na,1\r\n")).toFlow.runToList()) shouldBe
      List(Header(Seq("name", "age")), Row("a", 1))

  it should "carry a handler that refuses the row in its own vocabulary, wrapped" in:
    val parsed = supervised(boomingSurplus.attemptParseCsv(Flow.fromValues("a,1\r\nb,2,surplus\r\n")).dropHeader.runToList())
    parsed.collect { case e: RowDecodeException => (e.getCause.getClass, e.getCause.getCause) } shouldBe
      List((classOf[CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException], Boom))

  it should "carry a fallback that throws, wrapped" in:
    given ox.flow.csv.codec.MissingDataFallback[Int] with
      def missingFallback: Int = throw Boom
    val parsed = supervised(Format.Default[Row].attemptParseCsv(Flow.fromValues("a,1\r\nb\r\n")).dropHeader.runToList())
    parsed.collect { case e: RowDecodeException => (e.fieldFailures.map(_.index), e.getCause.getCause) } shouldBe
      List((List(1), Boom))

  "parseCsvLines" should "terminate each element, and report the same way" in:
    supervised(Format.Default[Row].parseCsvLines(Flow.fromValues("a,1", "b,2")).dropHeader.runToList()) shouldBe
      List(Row("a", 1), Row("b", 2))

  "a headerless format" should "carry a bad row without a header to read first" in:
    val parsed = supervised(Format.InformixUnload[Row].attemptParseCsv(Flow.fromValues("a|1\nb|oops\n")).toFlow.runToList())
    parsed.head shouldBe Row("a", 1)
    parsed(1) shouldBe a[CsvException]

  "without ValidatedFields" should "report only the field that failed first" in:
    supervised(
      Format.DefaultStrict[TwoInts].attemptParseCsv(Flow.fromValues("1,2\r\nx,y\r\n")).dropHeader.runToList()
    ).collect { case e: RowDecodeException => e.fieldFailures.map(_.index) } shouldBe List(List(0))

  "withValidatedFields" should "report every field that failed" in:
    val fmt = Format.Builder.DefaultStrict.withValidatedFields.build[TwoInts]
    supervised(fmt.attemptParseCsv(Flow.fromValues("1,2\r\nx,y\r\n")).dropHeader.runToList()).collect {
      case e: RowDecodeException => e.fieldFailures.map(_.index)
    } shouldBe List(List(0, 1))

  "withHeaderMode" should "replace the seed's mode rather than add to it" in:
    import ox.flow.csv.format.HeaderMode
    // Default reads the first record as data where it can; forcing a header makes it a Header whatever it holds
    val fmt = Format.Builder.Default.withHeaderMode[HeaderMode.ForceHeaderSized].build[Row]
    supervised(fmt.parseCsv(Flow.fromValues("a,1\r\nb,2\r\n")).toFlow.runToList()) shouldBe
      List(Header(Seq("a", "1")), Row("b", 2))

  it should "let the last call win, where it is set twice" in:
    import ox.flow.csv.format.HeaderMode
    val fmt = Format.Builder.Default
      .withHeaderMode[HeaderMode.ForceHeaderSized]
      .withHeaderMode[HeaderMode.ForceData]
      .build[Row]
    supervised(fmt.parseCsv(Flow.fromValues("a,1\r\nb,2\r\n")).toFlow.runToList()) shouldBe
      List(Row("a", 1), Row("b", 2))

  "a header mode that throws" should "fail the flow, wrapped, rather than being carried among the rows" in:
    import ox.flow.csv.format.{HasMissingData, HeaderModeSetting, SurplusModeSetting}
    type S = HasMissingData & HeaderModeSetting[Boomy] & SurplusModeSetting[SurplusDataHandler.Throw]
    given Boomy[Row] = Boomy[Row]()
    val thrown = intercept[CsvException.ParserException.DecodingException.HeaderDecodeException]:
      supervised(
        Format
          .forcedHeader[Row, S](Format.DefaultApache, Format.Builder.unsafeFromSettings[S](Format.Builder.Default.settings))
          .attemptParseCsv(Flow.fromValues("a,1\r\n"))
          .toFlow
          .runToList()
      )
    thrown.getCause shouldBe Boom

  "recovering the throwing shape" should "be a map away" in:
    val thrown = intercept[CsvException]:
      supervised(
        Format
          .Default[Row]
          .attemptParseCsv(Flow.fromValues("a,1\r\nb,oops\r\n"))
          .transform((header, rows) => (header, rows.map { case e: CsvException => throw e; case r: Row => r }))
          .dropHeader
          .runToList()
      )
    thrown shouldBe a[CsvException.ParserException.DecodingException.RowDecodeException]

  it should "let the bad rows be dropped instead" in:
    supervised(
      Format
        .Default[Row]
        .attemptParseCsv(Flow.fromValues("a,1\r\nb,oops\r\nc,3\r\n"))
        .transform((header, rows) => (header, rows.collect { case r: Row => r }))
        .dropHeader
        .runToList()
    ) shouldBe List(Row("a", 1), Row("c", 3))

object AttemptParseTest:
  case class Row(a: String, b: Int)

  /** Two fields that can both fail at once, to tell apart reporting the first from reporting every one. */
  case class TwoInts(a: Int, b: Int)

  object Boom extends RuntimeException("not a verdict on the row")

  /** A surplus handler of one's own that refuses a row in its own vocabulary. */
  final class Booming[T] extends SurplusDataHandler[T]:
    def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T = throw Boom

  /** A header mode of one's own that cannot answer, to show what becomes of what it throws. */
  final class Boomy[T] extends ox.flow.csv.format.HeaderMode[T, Header]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Header =
      throw Boom
