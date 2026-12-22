package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

import ox.channels.BufferCapacity

import java.util.concurrent.{CompletableFuture, CountDownLatch, ExecutionException, TimeUnit, TimeoutException}
import scala.compiletime.testing.typeCheckErrors
import scala.reflect.ClassTag
import scala.util.{Failure, Success, Try}

object CsvRobustnessTest:
  case class Box[A](name: String, value: A = "text")
  case class Opt(x: Option[String])
  case class Pair(x: String, n: Int)
  case class Note(id: Int, text: Option[String])

  class Origin(val text: String):
    case class Nested(a: String, b: String = text)
    case class NestedGeneric[A](a: A, b: String = text)
    def decodeInside(csv: String): List[Nested] = Flow.fromValues(csv).decodeCsv(CsvFormat.Default.decodeNoHeader[Nested]).runToList()
end CsvRobustnessTest

class CsvRobustnessTest extends AnyFlatSpec with Matchers:
  import CsvRobustnessTest.*

  private def row(cells: String*): RawRow.Plain = RawRow.NonEmpty.of(cells.head, cells.tail*)

  /** Fails the test, rather than hanging it. */
  private def completesIn5s[T](body: => T): T =
    val result = CompletableFuture[T]()
    val run: Runnable = () =>
      try result.complete(body): Unit
      catch case e: Throwable => result.completeExceptionally(e): Unit
    val thread = Thread.ofVirtual().start(run)
    try result.get(5, TimeUnit.SECONDS)
    catch
      case _: TimeoutException =>
        thread.interrupt()
        fail("Didn't complete in 5 seconds")
      case e: ExecutionException => throw e.getCause
  end completesIn5s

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

  it should "fail with an InterruptedException thrown by the upstream flow, instead of waiting for more text" in:
    val upstream = Flow.usingEmit[String]: emit =>
      emit("x\n")
      throw InterruptedException("upstream")
    an[InterruptedException] should be thrownBy completesIn5s(CsvFormat.Default.parseCsv(upstream).runDrain())

  it should "fail with the upstream failure, even if the upstream flow leaves its thread interrupted" in:
    for capacity <- List(0, 16) do
      val upstream = Flow.usingEmit[String]: emit =>
        emit("x\n")
        Thread.currentThread.interrupt()
        throw RuntimeException("upstream")
      val parsed = CsvFormat.Default.parseCsv(upstream)(using BufferCapacity(capacity))
      the[RuntimeException] thrownBy completesIn5s(parsed.runDrain()) should have message "upstream"

  it should "emit a record ending with a line break just before an upstream failure, whatever the line break" in:
    val boom = RuntimeException("boom")
    for separator <- List("\n", "\r\n", "\r"); quoted <- List(false, true) do
      val cell = if quoted then "\"2\"" else "2"
      val upstream = Flow.fromValues(s"1$separator", s"$cell$separator").concat(Flow.failed[String](boom))
      val seen = List.newBuilder[RawRow.Plain]
      withClue((separator, quoted)):
        (the[RuntimeException] thrownBy CsvFormat.Default.parseCsv(upstream).runForeach(seen += _)) shouldBe boom
        seen.result() shouldBe List(row("1"), row("2"))

  it should "not complete a record ending with an escaped line break before an upstream failure" in:
    val boom = RuntimeException("boom")
    val format = CsvFormat.Default.builder.withoutQuote.withEscape('\\').build
    val seen = List.newBuilder[RawRow.Plain]
    val upstream = Flow.fromValues("1\n", "2\\\r").concat(Flow.failed[String](boom))
    (the[RuntimeException] thrownBy format.parseCsv(upstream).runForeach(seen += _)) shouldBe boom
    seen.result() shouldBe List(row("1"))

  it should "stop early, even if the upstream flow fails when it's interrupted" in:
    for capacity <- List(0, 16) do
      val upstream = Flow.usingEmit[String]: emit =>
        try
          emit("a\n")
          CountDownLatch(1).await()
        finally throw IllegalStateException("cleanup")
      completesIn5s(CsvFormat.Default.parseCsv(upstream)(using BufferCapacity(capacity)).take(1).runToList()) shouldBe List(row("a"))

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

  it should "fail reading the rows from another thread, when it's waiting for more text as the function receiving the header returns" in:
    val firstRead = CountDownLatch(1)
    val result = CompletableFuture[Try[List[RawRow.Plain]]]()
    val upstream = Flow.usingEmit[String]: emit =>
      emit("header\n1\n")
      CountDownLatch(1).await() // never releases; interrupted once parsing ends
    val completed = completesIn5s:
      CsvFormat.Default.firstLineAsHeader
        .parseCsv(upstream)
        .runWithHeader: (_, rows) =>
          val consumeInAnotherThread: Runnable = () => result.complete(Try(rows.tap(_ => firstRead.countDown()).runToList())): Unit
          Thread.ofVirtual().start(consumeInAnotherThread)
          firstRead.await()
          Thread.sleep(100) // letting the consumer block, waiting for the next record
    completed shouldBe Some(())
    result.get(5, TimeUnit.SECONDS).failed.get shouldBe an[IllegalStateException]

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
    val generic = CsvFormat.Default.decodeNoHeader[origin.NestedGeneric[String]]
    Flow.fromValues("x\n").decodeCsv(generic).runToList() shouldBe List(origin.NestedGeneric("x", "B"))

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

  it should "reject unusual whitespace which the format ignores or trims" in:
    an[CsvEncodeException] should be thrownBy CsvFormat.Tdf.writeCsv(Flow.fromValues(row("\u2003foo"))).runToList()
    val format = CsvFormat.Default.builder.withoutQuote.withIgnoreSurroundingSpaces(true).build
    an[CsvEncodeException] should be thrownBy format.writeCsv(Flow.fromValues(row(" foo "))).runToList()

  it should "reject a null string which would be read back differently" in:
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withTrim(true).withNullString(" NULL ").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.MySql.builder.withNullString("\\").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withEscape('\\').withNullString("\\n").build
    CsvFormat.Default.builder.withEscape('\\').withNullString("\\N").build.settings.nullString shouldBe Some("\\N")

  it should "only accept record separators which are recognised when parsing" in:
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withRecordSeparator("|").build
    CsvFormat.Default.builder.withRecordSeparator("\n").build.writeCsv(Flow.fromValues(row("a"))).runToList() shouldBe List("a\n")

  it should "write a record starting with the comment marker when every cell is quoted" in:
    val format = CsvFormat.Default.builder.withCommentMarker('X').withQuoteMode(QuoteMode.All).build
    val text = format.writeCsv(Flow.fromValues(row("Xray"))).runToList().mkString
    format.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row("Xray"))

  it should "reject settings under which some values would be read back differently" in:
    val d = CsvFormat.Default.builder
    for escape <- List('r', 'n', 't', 'b', 'f') do an[IllegalArgumentException] should be thrownBy d.withEscape(escape).build
    an[IllegalArgumentException] should be thrownBy d.withQuote(' ').withIgnoreSurroundingSpaces(true).build
    an[IllegalArgumentException] should be thrownBy d.withQuote('\t').withTrim(true).build
    an[IllegalArgumentException] should be thrownBy CsvFormat.MongoDbCsv.builder.withQuoteMode(QuoteMode.Never).build

  it should "never silently change the values in a round trip through random formats" in:
    val random = scala.util.Random(570)
    def pick[T](options: T*): T = options(random.nextInt(options.size))
    val specials = List(',', ';', '|', '\t', ' ', '"', '\'', '\\', '#', 'X', 'n', 'a')
    val values = trickyValues ++ List("n", "na", "nn", "\\n", ",foo", "a;b", "a b", "#")
    def rowsOf[Cell >: String <: String | NullT: ClassTag](values: List[Cell]): List[RawRow[Cell]] =
      values.map(RawRow.NonEmpty.of(_)) ++ values.flatMap(v => List(RawRow.NonEmpty.of(v, "test"), RawRow.NonEmpty.of("test", v)))
    var built = 0
    def check[Row <: RawRow.Nullable](build: => CsvFormat[Row], rows: List[Row]): Unit =
      Try(build) match
        case Failure(_: IllegalArgumentException) => ()
        case Failure(e)                           => fail("Unexpected failure building a format", e)
        case Success(format)                      =>
          built += 1
          assertRoundTrips(format, rows, minWritten = 1)
    for _ <- 1 to 1500 do
      var b = CsvFormat.Default.builder
        .withDelimiter(pick(specials*))
        .withQuoteMode(pick(QuoteMode.values.toIndexedSeq*))
        .withIgnoreEmptyLines(pick(true, false))
        .withIgnoreSurroundingSpaces(pick(true, false))
        .withTrim(pick(true, false))
        .withRecordSeparator(pick("\n", "\r\n", "\r"))
      b = pick(b.withoutQuote, b.withQuote(pick(specials*)))
      b = pick(b.withoutEscape, b.withEscape(pick(specials*)))
      b = pick(b.withoutCommentMarker, b.withCommentMarker(pick(specials*)))
      pick(None, Some(""), Some("NULL"), Some("\\N"), Some("n")) match
        case None    => check(b.build, rowsOf(values))
        case Some(n) => check(b.withNullString(n).build, rowsOf[String | NullT](NullT :: values))
    end for
    built should be > 100

  /** Every record is either read back unchanged, or rejected with a [[CsvEncodeException]]; some records must be written. */
  private def assertRoundTrips[Row <: RawRow.Nullable](format: CsvFormat[Row], rows: List[Row], minWritten: Int = -1): Unit =
    var written = 0
    for r <- rows do
      Try(format.writeCsv(Flow.fromValues(r)).runToList().mkString) match
        case Failure(_: CsvEncodeException) => ()
        case Failure(e)                     => fail(s"Unexpected failure writing $r in $format", e)
        case Success(text)                  =>
          written += 1
          withClue((format, r, text)):
            Try(format.parseCsv(Flow.fromValues(text)).runToList()) shouldBe Success(List(r))
    end for
    withClue(format)(written should be >= (if minWritten >= 0 then minWritten else rows.size / 4)): Unit
  end assertRoundTrips

  private val trickyValues =
    List("", " ", " foo ", "\u2003x", "\t", "\\N", "NULL", "#x", "Xray", "a,b", "a\tb", "a|b", "\"", "'", "\\", "line\nbreak", "x\r\ny")

  private def rowsOf[Cell >: String <: String | NullT: ClassTag](values: List[Cell]): List[RawRow[Cell]] =
    values.map(RawRow.NonEmpty.of(_)) ++ (for a <- values; b <- values yield RawRow.NonEmpty.of(a, b))

  it should "never silently change the values in a round trip through formats without a null string" in:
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
      d.withoutQuote.withIgnoreSurroundingSpaces(true).build,
      d.withoutQuote.withEscape('\\').withTrim(true).build,
      d.withIgnoreEmptyLines(false).build,
      d.withCommentMarker('#').build,
      d.withCommentMarker('X').build,
      d.withCommentMarker('X').withQuoteMode(QuoteMode.All).build,
      d.withQuoteMode(QuoteMode.All).build,
      d.withQuoteMode(QuoteMode.AllNonNull).build,
      d.withQuoteMode(QuoteMode.NonNumeric).build,
      d.withQuoteMode(QuoteMode.Never).withEscape('\\').build,
      d.withoutQuote.withEscape('\\').build,
      d.withoutQuote.build,
      d.withDelimiter('|').withQuote('\'').build,
      CsvFormat.Tdf.builder.withTrim(true).withIgnoreEmptyLines(false).build
    )
    for format <- formats do assertRoundTrips(format, rowsOf(trickyValues))

  it should "never silently change the values in a round trip through formats with a null string" in:
    val values: List[String | NullT] = NullT :: trickyValues
    val d = CsvFormat.Default.builder
    val formats = List(
      CsvFormat.MySql,
      CsvFormat.Oracle,
      CsvFormat.PostgreSqlCsv,
      CsvFormat.PostgreSqlText,
      d.withNullString("").build,
      d.withNullString("NULL").withIgnoreSurroundingSpaces(true).build,
      d.withNullString("NULL").withTrim(true).build,
      d.withNullString("").withQuoteMode(QuoteMode.AllNonNull).build,
      d.withNullString("").withQuoteMode(QuoteMode.All).build,
      d.withNullString("\\N").withEscape('\\').build,
      d.withNullString("\\N").withoutQuote.withEscape('\\').build,
      d.withNullString("NULL").withIgnoreEmptyLines(false).build,
      CsvFormat.MySql.builder.withNullString("NULL").build
    )
    for format <- formats do assertRoundTrips(format, rowsOf(values))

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
