package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.RawRow

class CsvParseTest extends AnyFlatSpec with Matchers:
  private def row(cells: String*): RawRow.Plain = RawRow.NonEmpty.of(cells.head, cells.tail*)

  behavior of "parseCsv"

  it should "parse records split across arbitrary chunks" in:
    val chunks = Flow.fromValues("a,b", ",c\r\n1", ",2,3\r", "\n")
    CsvFormat.Default.parseCsv(chunks).runToList() shouldBe List(row("a", "b", "c"), row("1", "2", "3"))

  it should "parse a quoted cell with a delimiter, a quote and a line break" in:
    val text = "\"a,b\",\"say \"\"hi\"\"\",\"line1\nline2\"\n"
    CsvFormat.Default.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row("a,b", "say \"hi\"", "line1\nline2"))

  it should "parse lines without terminators" in:
    CsvFormat.Default.parseCsvLines(Flow.fromValues("a,b", "1,2")).runToList() shouldBe List(row("a", "b"), row("1", "2"))

  it should "parse a quoted cell spanning lines, when given lines" in:
    CsvFormat.Default.parseCsvLines(Flow.fromValues("\"x", "y\",z")).runToList() shouldBe List(row("x\ny", "z"))

  it should "return no records for empty input" in:
    CsvFormat.Default.parseCsv(Flow.empty[String]).runToList() shouldBe Nil
    CsvFormat.Default.parseCsv(Flow.fromValues("")).runToList() shouldBe Nil

  it should "skip the first record with dropFirstLine" in:
    CsvFormat.Default.dropFirstLine.parseCsv(Flow.fromValues("h1,h2\n1,2\n")).runToList() shouldBe List(row("1", "2"))

  it should "fail with MalformedCsvException on an unclosed quote, keeping the cause" in:
    val e = the[MalformedCsvException] thrownBy CsvFormat.Default.parseCsv(Flow.fromValues("a,\"b\n")).runToList()
    e.getCause should not be null

  it should "emit the records preceding a malformed one" in:
    val seen = List.newBuilder[RawRow.Plain]
    a[MalformedCsvException] should be thrownBy CsvFormat.Default.parseCsv(Flow.fromValues("1,2\n\"x")).runForeach(seen += _)
    seen.result() shouldBe List(row("1", "2"))

  it should "propagate a failure of the upstream flow as is" in:
    val boom = RuntimeException("boom")
    val upstream = Flow.fromValues("a,b\n").concat(Flow.failed[String](boom))
    val e = the[RuntimeException] thrownBy CsvFormat.Default.parseCsv(upstream).runToList()
    e shouldBe boom

  it should "parse lazily, producing records before the input ends" in:
    val upstream = Flow.fromValues("1\n", "2\n").concat(Flow.failed[String](RuntimeException("never reached")))
    CsvFormat.Default.parseCsv(upstream).take(1).runToList() shouldBe List(row("1"))

  behavior of "predefined formats"

  it should "skip empty lines in Default, but not in Rfc4180" in:
    val text = "a\n\nb\n"
    CsvFormat.Default.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row("a"), row("b"))
    CsvFormat.Rfc4180.parseCsv(Flow.fromValues(text)).runToList() shouldBe List(row("a"), row(""), row("b"))

  it should "parse tab-separated values" in:
    CsvFormat.Tdf.parseCsv(Flow.fromValues("a\tb\n")).runToList() shouldBe List(row("a", "b"))

  behavior of "builder"

  it should "use a custom delimiter and comment marker" in:
    val format = CsvFormat.Default.builder.withDelimiter(';').withCommentMarker('#').build
    format.parseCsv(Flow.fromValues("# comment\na;b\n")).runToList() shouldBe List(row("a", "b"))

  it should "trim cells" in:
    val format = CsvFormat.Default.builder.withTrim(true).build
    format.parseCsv(Flow.fromValues(" a , b \n")).runToList() shouldBe List(row("a", "b"))

  it should "ignore a trailing delimiter" in:
    val format = CsvFormat.Default.builder.withTrailingDelimiter(true).build
    format.parseCsv(Flow.fromValues("a,b,\n")).runToList() shouldBe List(row("a", "b"))

  it should "keep dropFirstLine" in:
    val format = CsvFormat.Default.dropFirstLine.builder.withDelimiter(';').build
    format.parseCsv(Flow.fromValues("x;y\na;b\n")).runToList() shouldBe List(row("a", "b"))

  it should "reject inconsistent settings when building" in:
    an[IllegalArgumentException] should be thrownBy CsvFormat.Default.builder.withDelimiter('"').build
end CsvParseTest
