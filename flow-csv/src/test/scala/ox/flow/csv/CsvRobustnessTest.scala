package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.{CompletableFuture, CountDownLatch}
import scala.compiletime.testing.typeCheckErrors
import scala.util.{Success, Try}

object CsvRobustnessTest:
  case class Box[A](name: String, value: A = "text")
  case class Opt(x: Option[String])
  case class Pair(x: String, n: Int)
  case class Note(id: Int, text: Option[String])

  class Origin(val text: String):
    case class Nested(a: String, b: String = text)
    def decodeInside(csv: String): List[Nested] = Flow.fromValues(csv).decodeCsv(CsvFormat.Default.decodeNoHeader[Nested]).runToList()
end CsvRobustnessTest

class CsvRobustnessTest extends AnyFlatSpec with Matchers:
  import CsvRobustnessTest.*

  private def row(cells: String*): RawRow.Plain = RawRow.NonEmpty.of(cells.head, cells.tail*)

  behavior of "parsing"

  it should "not depend on how the text is split into chunks" in:
    val text = "a,\"b,\"\"c\"\"\"\r\n\"multi\nline\",d\n,\n\"\",x\r\n"
    val expected = CsvFormat.Default.parseCsv(Flow.fromValues(text)).runToList()
    expected should have size 4
    CsvFormat.Default.parseCsv(Flow.fromIterable(text.map(_.toString))).runToList() shouldBe expected
    for i <- 0 to text.length; j <- i to text.length do
      val chunks = List(text.substring(0, i), text.substring(i, j), text.substring(j))
      withClue(chunks)(CsvFormat.Default.parseCsv(Flow.fromIterable(chunks)).runToList() shouldBe expected)

  it should "always emit the records preceding an upstream failure, before failing with it" in:
    val boom = RuntimeException("boom")
    for _ <- 1 to 500 do
      val upstream = Flow.fromValues("1\n", "2\n").concat(Flow.failed[String](boom))
      CsvFormat.Default.parseCsv(upstream).take(1).runToList() shouldBe List(row("1"))
      val seen = List.newBuilder[RawRow.Plain]
      (the[RuntimeException] thrownBy CsvFormat.Default.parseCsv(upstream).runForeach(seen += _)) shouldBe boom
      seen.result() shouldBe List(row("1"), row("2"))

  it should "stop producing the text when parsing stops early" in:
    CsvFormat.Default.parseCsv(Flow.repeat("1,2\n")).take(3).runToList() shouldBe List.fill(3)(row("1", "2"))

  it should "propagate an exception thrown while consuming the records" in:
    val boom = RuntimeException("boom")
    (the[RuntimeException] thrownBy CsvFormat.Default.parseCsv(Flow.repeat("1\n")).runForeach(_ => throw boom)) shouldBe boom

  it should "read an empty unquoted cell as an empty string, in formats without a null string" in:
    for mode <- List(QuoteMode.AllNonNull, QuoteMode.NonNumeric) do
      val format = CsvFormat.Default.builder.withQuoteMode(mode).build
      format.parseCsv(Flow.fromValues("x,\n")).runToList() shouldBe List(row("x", ""))
    CsvFormat.PostgreSqlCsv.builder.withoutNullString.build.parseCsv(Flow.fromValues("x,\n")).runToList() shouldBe List(row("x", ""))

  behavior of "headed flows"

  it should "fail reading the rows from another thread, once the function receiving the header returns" in:
    val firstRead = CountDownLatch(1)
    val release = CountDownLatch(1)
    val result = CompletableFuture[Try[List[RawRow.Plain]]]()
    val completed = CsvFormat.Default.firstLineAsHeader
      .parseCsv(Flow.fromValues("h\n1\n2\n3\n"))
      .runWithHeader: (_, rows) =>
        val consumeInAnotherThread: Runnable = () =>
          val consumed = Try(
            rows
              .tap { r =>
                if r == row("1") then
                  firstRead.countDown()
                  release.await()
              }
              .runToList()
          )
          result.complete(consumed): Unit
        Thread.ofVirtual().start(consumeInAnotherThread)
        firstRead.await()
    completed shouldBe Some(())
    release.countDown()
    result.get().failed.get shouldBe an[IllegalStateException]

  it should "propagate an exception thrown by the function receiving the header" in:
    val boom = RuntimeException("boom")
    val e =
      the[RuntimeException] thrownBy CsvFormat.Default.firstLineAsHeader.parseCsv(Flow.repeat("1\n")).runWithHeader((_, _) => throw boom)
    e shouldBe boom

  behavior of "derived decoders"

  it should "skip a default value whose type doesn't conform to the field's type" in:
    val e = the[CsvDecodeException] thrownBy Flow.fromValues("ok\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Box[Int]]).runToList()
    e.fieldFailures shouldBe List(FieldFailure.MissingValue("value", 1))
    Flow.fromValues("ok\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Box[String]]).runToList() shouldBe List(Box("ok", "text"))

  it should "take default values from the instance the class belongs to" in:
    val origin = Origin("B")
    Flow.fromValues("x\n").decodeCsv(CsvFormat.Default.decodeNoHeader[origin.Nested]).runToList() shouldBe List(origin.Nested("x", "B"))
    Origin("C").decodeInside("x\n").map(_.b) shouldBe List("C")

  it should "not derive a decoder for a record type which is a type parameter" in:
    val errors = typeCheckErrors("def generic[R <: RawRow.Nullable](f: CsvFormat[R]) = f.decodeNoHeader[Opt]")
    errors.map(_.message).mkString should include("No RowDecoder")
    typeCheckErrors("def generic[R <: RawRow.Nullable](f: CsvFormat[R]) = f.firstLineAsHeader.decodeHeaderAware[Opt]") should not be empty

  it should "accept a decoder for a record type which is a type parameter, when given" in:
    def generic[R <: RawRow.Nullable](f: CsvFormat[R])(using RowDecoder[R, Opt]) = Flow.fromValues("\\N\n").decodeCsv(f.decodeNoHeader[Opt])
    generic(CsvFormat.MySql).runToList() shouldBe List(Opt(None))

  it should "report the column of a failing field when decoding by the header" in:
    val format = CsvFormat.Default.dropFirstLine.firstLineAsHeader
    val e = the[CsvDecodeException] thrownBy Flow.fromValues("skip\nn,x\nbad,ok\n").decodeCsv(format.decodeHeaderAware[Pair]).runToList()
    e.recordNumber shouldBe 3
    e.fieldFailures.map { case f: FieldFailure.InvalidValue => (f.field, f.column, f.value); case f => f } shouldBe List(("n", 0, "bad"))

  behavior of "writing"

  it should "reject a cell equal to the null string, unless it would be quoted and read back as a string" in:
    for (format, nullString) <- List(CsvFormat.MySql -> "\\N", CsvFormat.Oracle -> "\\N", CsvFormat.PostgreSqlText -> "\\N") do
      withClue(format):
        an[CsvEncodeException] should be thrownBy Flow.fromValues(Note(1, Some(nullString))).encodeCsv(format).runToList()
    val text = Flow.fromValues(Note(1, Some(""))).encodeCsv(CsvFormat.PostgreSqlCsv).runToList().mkString
    import ox.flow.csv.codec.default.nullFallback.given
    Flow.fromValues(text).decodeCsv(CsvFormat.PostgreSqlCsv.decodeNoHeader[Note]).runToList() shouldBe List(Note(1, Some("")))

  it should "reject a custom null string equal to a cell" in:
    val format = CsvFormat.Default.builder.withNullString("NULL").build
    an[CsvEncodeException] should be thrownBy Flow.fromValues(Note(1, Some("NULL"))).encodeCsv(format).runToList()

  it should "reject a record which would be written as an ignored empty line" in:
    val format = CsvFormat.Default.builder.withNullString("").build
    val e = the[CsvEncodeException] thrownBy format.writeCsv(Flow.fromValues(RawRow.NonEmpty.of[String | NullT](NullT))).runToList()
    e.column shouldBe 0
    CsvFormat.Default.writeCsv(Flow.fromValues(row(""))).runToList() shouldBe List("\"\"\r\n")

  it should "reject a null string containing special characters" in:
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withNullString("a,b").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withNullString("\"").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withCommentMarker('#').withNullString("#").build

  it should "reject a cell with the delimiter when the format can't quote or escape it" in:
    val format = CsvFormat.Default.builder.withoutQuote.build
    an[CsvEncodeException] should be thrownBy format.writeCsv(Flow.fromValues(row("a,b"))).runToList()
    format.writeCsv(Flow.fromValues(row("a b"))).runToList() shouldBe List("a b\r\n")

  it should "reject a record starting with the comment marker, unless it's quoted" in:
    val x = CsvFormat.Default.builder.withCommentMarker('X').build
    an[CsvEncodeException] should be thrownBy x.writeCsv(Flow.fromValues(row("Xray"))).runToList()
    val hash = CsvFormat.Default.builder.withCommentMarker('#').build
    val text = hash.writeCsv(Flow.fromValues(row("#tag", "a"))).runToList().mkString
    hash.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row("#tag", "a"))

  it should "never silently change the values in a round trip through the predefined formats" in:
    val values = List("", " ", "\\N", "NULL", "#x", "a,b", "a\tb", "\"", "\\", "line\nbreak", "x\r\ny")
    val d = CsvFormat.Default.builder
    val formats = List(
      CsvFormat.Default,
      CsvFormat.Rfc4180,
      CsvFormat.Excel,
      CsvFormat.Tdf,
      CsvFormat.InformixUnload,
      CsvFormat.InformixUnloadCsv,
      CsvFormat.MongoDbCsv,
      CsvFormat.MongoDbTsv,
      d.withTrim(true).build,
      d.withIgnoreSurroundingSpaces(true).build,
      d.withIgnoreEmptyLines(false).build,
      d.withCommentMarker('#').build,
      d.withQuoteMode(QuoteMode.All).build,
      d.withQuoteMode(QuoteMode.AllNonNull).build,
      d.withQuoteMode(QuoteMode.NonNumeric).build,
      d.withQuoteMode(QuoteMode.Never).withEscape('\\').build,
      d.withoutQuote.withEscape('\\').build,
      d.withoutQuote.build
    )
    for format <- formats do
      var writtenCount = 0
      for cells <- values.map(List(_)) ++ (for a <- values; b <- values yield List(a, b)) do
        val r = row(cells*)
        val written = Try(format.writeCsv(Flow.fromValues(r)).runToList().mkString)
        written.foreach: text =>
          writtenCount += 1
          withClue((format, cells, text)):
            Try(format.parseCsv(Flow.fromValues(text)).runToList()) shouldBe Success(List(r))
      withClue(format)(writtenCount should be > values.size)
    end for

  it should "never silently change the values in a round trip through the predefined formats with a null string" in:
    val values: List[String | NullT] = List(NullT, "", " ", "\\N", "NULL", "a,b", "a\tb", "\"", "\\", "line\nbreak")
    val formats = List(
      CsvFormat.MySql,
      CsvFormat.Oracle,
      CsvFormat.PostgreSqlCsv,
      CsvFormat.PostgreSqlText,
      CsvFormat.Default.builder.withNullString("").build,
      CsvFormat.Default.builder.withNullString("NULL").withIgnoreSurroundingSpaces(true).build,
      CsvFormat.Default.builder.withNullString("").withQuoteMode(QuoteMode.AllNonNull).build
    )
    for format <- formats do
      var writtenCount = 0
      for cells <- values.map(List(_)) ++ (for a <- values; b <- values yield List(a, b)) do
        val r = RawRow.NonEmpty.of[String | NullT](cells.head, cells.tail*)
        val written = Try(format.writeCsv(Flow.fromValues(r)).runToList().mkString)
        written.foreach: text =>
          writtenCount += 1
          withClue((format, cells, text)):
            Try(format.parseCsv(Flow.fromValues(text)).runToList()) shouldBe Success(List(r))
      withClue(format)(writtenCount should be > values.size)
    end for

  behavior of "RawRow"

  it should "have a String[] array of cells when empty" in:
    def inspect(xs: IArray[String]) = xs.length
    val empty: RawRow.Plain = RawRow.Empty
    inspect(empty.cells) shouldBe 0
    val nullable: RawRow.Nullable = RawRow.Empty
    nullable.cells.length shouldBe 0

  it should "only hold strings and NullT" in:
    typeCheckErrors("RawRow.NonEmpty.of(1)") should not be empty
end CsvRobustnessTest
