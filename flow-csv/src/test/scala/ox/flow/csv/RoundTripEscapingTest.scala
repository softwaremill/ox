package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.codec.default.nullFallback.given
import ox.flow.csv.format.{CsvFormat, Format}

/** What a format writes, the same format reads back. These go the whole way round - print, then parse the text that came out - so a
  * cell that needs quoting, a delimiter or a newline inside a value, or a row count past what a buffer holds, all have to survive
  * both halves rather than only the one a prefix check would see.
  */
class RoundTripEscapingTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

  private case class Row(a: String, b: String)

  /** Values that have to be escaped on the way out and unescaped on the way back. */
  private val awkward = List(
    Row("plain", "ordinary"),
    Row("has,comma", "has\"quote"),
    Row("has\nnewline", "has\r\ncrlf"),
    Row("", "empty on the left"),
    Row("trailing space ", " leading space"),
    Row("\"", ",")
  )

  private val many = (1 to 2000).map(i => Row(s"x$i", s"y$i")).toList

  /** The optional-header formats, which print and parse the same shape. */
  private def headedFormats: Seq[(String, CsvFormat[HeadedOptCsvFlow, Row])] =
    Seq(
      "Default" -> Format.Default[Row],
      "Rfc4180" -> Format.Rfc4180[Row],
      "Excel" -> Format.Excel[Row],
      "Tdf" -> Format.Tdf[Row]
    )

  /** The headerless ones. */
  private def plainFormats: Seq[(String, CsvFormat[CsvFlow, Row])] =
    Seq(
      "MySql" -> Format.MySql[Row],
      "Oracle" -> Format.Oracle[Row],
      "PostgreSqlCsv" -> Format.PostgreSqlCsv[Row],
      "InformixUnload" -> Format.InformixUnload[Row]
    )

  private def roundTripHeaded(
      fmt: CsvFormat[HeadedOptCsvFlow, Row],
      rows: List[Row]
  ): List[Header | CsvException | Row] =
    val text = fmt.writeCsv(CsvFlow(Flow.fromIterable(rows))).runToList().mkString
    fmt.parseCsv(Flow.fromValues(text)).toFlow.runToList()

  private def roundTripPlain(
      fmt: CsvFormat[CsvFlow, Row],
      rows: List[Row]
  ): List[CsvException | Row] =
    val text = fmt.writeCsv(CsvFlow(Flow.fromIterable(rows))).runToList().mkString
    fmt.parseCsv(Flow.fromValues(text)).toFlow.runToList()

  for (name, fmt) <- headedFormats do
    s"$name, written without a header" should "read back the rows it was given" in:
      roundTripHeaded(fmt, awkward) shouldBe awkward

    it should "read back every row of a long stream" in:
      roundTripHeaded(fmt, many) shouldBe many

    it should "read back a header it was written with" in:
      val header = Header(Seq("a", "b"))
      val text = fmt.writeCsv(CsvFlow(Some(header), Flow.fromIterable(awkward))).runToList().mkString
      // the first record is tried as data first, and these rows are all-String, so it comes back as a Row of the header's names
      fmt.parseCsv(Flow.fromValues(text)).toFlow.runToList() shouldBe (Row("a", "b") :: awkward)

  for (name, fmt) <- plainFormats do
    s"$name, which reads no header" should "read back the rows it was given" in:
      // Oracle's Apache format trims, by its own definition, so a value's surrounding spaces are not its to keep; every other
      // escape still has to survive both halves.
      val expected = if name == "Oracle" then awkward.map(r => Row(r.a.trim, r.b.trim)) else awkward
      roundTripPlain(fmt, awkward) shouldBe expected

    it should "read back every row of a long stream" in:
      roundTripPlain(fmt, many) shouldBe many

  "a forced-header format" should "read back the header and the rows" in:
    val fmt = Format.Builder.MongoDbCsvParse.build[Row]
    val header = Header(Seq("a", "b"))
    val text = fmt.writeCsv(CsvFlow(header, Flow.fromIterable(awkward))).runToList().mkString
    val out = fmt.parseCsv(Flow.fromValues(text)).toFlow.runToList()
    out.head shouldBe header
    out.tail shouldBe awkward
