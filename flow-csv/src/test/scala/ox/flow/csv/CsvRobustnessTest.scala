package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.channels.BufferCapacity
import ox.flow.Flow
import ox.flow.csv.codec.*

import java.util.concurrent.{CompletableFuture, CountDownLatch, ExecutionException, TimeUnit, TimeoutException}
import scala.compiletime.testing.typeCheckErrors
import scala.reflect.ClassTag

object CsvRobustnessTest:
  case class Opt(x: Option[String])
  case class Pair(x: String, n: Int)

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

  it should "stop early, even if the upstream flow fails when it's interrupted" in:
    for capacity <- List(0, 16) do
      val upstream = Flow.usingEmit[String]: emit =>
        try
          emit("a\n")
          CountDownLatch(1).await()
        finally throw IllegalStateException("cleanup")
      completesIn5s(CsvFormat.Default.parseCsv(upstream)(using BufferCapacity(capacity)).take(1).runToList()) shouldBe List(row("a"))

  it should "stop producing the text when parsing stops early" in:
    completesIn5s(CsvFormat.Default.parseCsv(Flow.repeat("1,2\n")).take(3).runToList()) shouldBe List.fill(3)(row("1", "2"))

  it should "propagate an exception thrown while consuming the records" in:
    val boom = RuntimeException("boom")
    (the[RuntimeException] thrownBy CsvFormat.Default.parseCsv(Flow.repeat("1\n")).runForeach(_ => throw boom)) shouldBe boom

  it should "read an empty unquoted cell as an empty string, in formats without a null string" in:
    val quotingStrings = CsvFormat.Default.builder.withQuoteMode(QuoteMode.AllNonNull).build
    for format <- List(quotingStrings, CsvFormat.PostgreSqlCsv.builder.withoutNullString.build) do
      format.parseCsv(Flow.fromValues("x,\n")).runToList() shouldBe List(row("x", ""))

  behavior of "headed flows"

  it should "complete when the rows are being read by another thread, as the function receiving the header returns" in:
    val firstRead = CountDownLatch(1)
    val otherThreadDone = CountDownLatch(1)
    val upstream = Flow.usingEmit[String]: emit =>
      emit("header\n1\n")
      CountDownLatch(1).await() // never releases; interrupted once parsing ends
    val completed = completesIn5s:
      CsvFormat.Default.firstLineAsHeader
        .parseCsv(upstream)
        .runWithHeader: (_, rows) =>
          val consumeInAnotherThread: Runnable = () =>
            try rows.runForeach(_ => firstRead.countDown())
            catch case _: Exception => ()
            finally otherThreadDone.countDown()
          Thread.ofVirtual().start(consumeInAnotherThread)
          firstRead.await()
    completed shouldBe Some(())
    otherThreadDone.await(5, TimeUnit.SECONDS) shouldBe true

  it should "propagate an exception thrown by the function receiving the header" in:
    val boom = RuntimeException("boom")
    val e =
      the[RuntimeException] thrownBy CsvFormat.Default.firstLineAsHeader.parseCsv(Flow.repeat("1\n")).runWithHeader((_, _) => throw boom)
    e shouldBe boom

  behavior of "derived decoders"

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

  it should "reject a cell equal to the null string, unless it's quoted and read back as a string" in:
    val custom = CsvFormat.Default.builder.withNullString("NULL").build
    for (format, nullString) <- List(
        CsvFormat.MySql -> "\\N",
        CsvFormat.Oracle -> "\\N",
        CsvFormat.PostgreSqlText -> "\\N",
        custom -> "NULL"
      )
    do
      withClue(format):
        val e = the[CsvEncodeException] thrownBy format.writeCsv(Flow.fromValues(row("a", nullString))).runToList()
        e.column shouldBe 1
    end for
    assertRoundTrips(CsvFormat.PostgreSqlCsv, List("", NullT))
    // trimmed when read back
    a[CsvEncodeException] should be thrownBy CsvFormat.Oracle.writeCsv(Flow.fromValues(row(" \\N "))).runToList()

  it should "reject a record which would be skipped when read back" in:
    def write[R <: RawRow.Nullable](format: CsvFormat[R], row: R) = format.writeCsv(Flow.fromValues(row)).runToList().mkString
    a[CsvEncodeException] should be thrownBy write(CsvFormat.Default.builder.withCommentMarker(';').build, row(";x", "y"))
    a[CsvEncodeException] should be thrownBy write(
      CsvFormat.Default.builder.withNullString("").build,
      RawRow.NonEmpty.of[String | NullT](NullT)
    )
    a[CsvEncodeException] should be thrownBy write(CsvFormat.Default, RawRow.Empty)
    // quoted, or empty lines are records
    write(CsvFormat.Default, row("")) shouldBe "\"\"\r\n"
    write(CsvFormat.PostgreSqlCsv, RawRow.NonEmpty.of[String | NullT](NullT)) shouldBe "\n"

  it should "write a null using the final quote, regardless of the order of the builder's calls" in:
    val row = RawRow.NonEmpty.of[String | NullT]("a", NullT)
    for format <- List(
        CsvFormat.Default.builder.withNullString("NULL").withQuote('\'').withQuoteMode(QuoteMode.All).build,
        CsvFormat.MySql.builder.withQuote('"').withQuoteMode(QuoteMode.All).build
      )
    do
      val text = format.writeCsv(Flow.fromValues(row)).runToList().mkString
      withClue(text)(format.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row))
    end for

  it should "reject settings which would corrupt the written text" in:
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withRecordSeparator("|").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.MySql.builder.withQuoteMode(QuoteMode.All).build
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withNullString("N,A").build
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withNullString("N\nA").build

  private val trickyValues =
    List("", "\\N", "NULL", "#x", "a,b", "a\tb", "a|b", "\"", "'", "\\", "\\n", "line\nbreak", "x\r\ny", "ąę")

  /** Writes and parses back all pairs of the given cells. */
  private def assertRoundTrips[Cell >: String <: String | NullT: ClassTag](format: CsvFormat[RawRow[Cell]], cells: List[Cell]): Unit =
    val rows: List[RawRow[Cell]] = for a <- cells; b <- cells yield RawRow.NonEmpty.of(a, b)
    val text = format.writeCsv(Flow.fromIterable(rows)).runToList().mkString
    withClue(format)(format.parseCsv(Flow.fromValues(text)).runToList() shouldBe rows): Unit

  it should "be reversed by parsing, in the predefined formats without a null string" in:
    import CsvFormat.*
    for format <- List(Default, Rfc4180, Excel, Tdf, InformixUnload, InformixUnloadCsv, MongoDbCsv, MongoDbTsv) do
      assertRoundTrips(format, trickyValues)

  it should "be reversed by parsing, in the predefined formats with a null string" in:
    import CsvFormat.*
    for format <- List(MySql, Oracle, PostgreSqlCsv, PostgreSqlText) do
      assertRoundTrips(format, NullT :: trickyValues.filterNot(_ == "\\N"))

  it should "be reversed by parsing, in customised formats" in:
    val builder = CsvFormat.Default.builder
    for format <- List(
        builder.withQuoteMode(QuoteMode.All).build,
        builder.withQuoteMode(QuoteMode.AllNonNull).build,
        builder.withDelimiter('|').withQuote('\'').build,
        builder.withEscape('\\').withRecordSeparator("\n").build,
        builder.withCommentMarker('#').build
      )
    do assertRoundTrips(format, trickyValues)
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
