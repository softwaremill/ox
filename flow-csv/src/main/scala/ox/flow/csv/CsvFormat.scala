package ox.flow.csv

import org.apache.commons.csv.{CSVFormat, CSVRecord, QuoteMode as ApacheQuoteMode}
import ox.channels.BufferCapacity
import ox.flow.Flow
import ox.flow.csv.codec.{HeaderDecoder, RawRow, RowDecoder}
import ox.flow.csv.internal.apache

/** A CSV dialect: how records are parsed from text and written to text.
  *
  * `Row` is the type of parsed records: [[RawRow.Plain]] if the format has no null string, and [[RawRow.Nullable]] if cells which match the
  * null string are read as [[ox.flow.csv.codec.NullT]].
  *
  * Start with one of the predefined formats, e.g. [[CsvFormat.Default]], and customise it using [[builder]].
  */
final class CsvFormat[Row <: RawRow.Nullable] private[csv] (apacheFormat: CSVFormat, skipFirstRecord: Boolean = false):
  private[csv] def rowOf(record: CSVRecord): Row =
    (if apacheFormat.getNullString != null then apache.nullableRowOf(record) else apache.plainRowOf(record)).asInstanceOf[Row]

  /** Parses CSV text, split into arbitrary chunks (records might span chunks). */
  def parseCsv(data: Flow[String])(using BufferCapacity): Flow[Row] = records(data).map(rowOf)

  /** Writes the records as CSV text, one string per record (including the record separator).
    *
    * A record which would be read back as something else fails the flow with a [[CsvEncodeException]]: when a string equals the null
    * string, or when the whole record would be skipped, as an empty line or a comment.
    */
  def writeCsv(rows: Flow[Row]): Flow[String] = rows.map(apache.write(apacheFormat, _))

  /** Decodes records into values of type `T` by the position of the cells. Use with [[ox.flow.csv.decodeCsv]]. */
  def decodeNoHeader[T](using decoder: RowDecoder[Row, T]): NoHeaderDecoding[Row, T] = NoHeaderDecoding(this, decoder)

  /** A format where the first record is the header. */
  def firstLineAsHeader: HeadedCsvFormat[Row] = HeadedCsvFormat(this)

  /** Skips the first record when parsing, e.g. a header which isn't needed. Has no effect when writing. */
  def dropFirstLine: CsvFormat[Row] = CsvFormat(apacheFormat, skipFirstRecord = true)

  def builder: CsvFormat.Builder[Row] = CsvFormat.Builder(apacheFormat, skipFirstRecord, identity)

  private[csv] def records(data: Flow[String])(using BufferCapacity): Flow[CSVRecord] =
    val all = apache.parseRecords(apacheFormat, data)
    if skipFirstRecord then all.drop(1) else all

  private[csv] def headedRecords(data: Flow[String])(using BufferCapacity): Flow[(CSVRecord, Flow[CSVRecord])] =
    apache.parseFirstAndRest(apacheFormat, data, skipFirstRecord)

  override def toString: String = s"CsvFormat($apacheFormat${if skipFirstRecord then ", dropFirstLine" else ""})"
end CsvFormat

object CsvFormat:
  /** Comma-separated, quoted with `"`, empty lines ignored, records separated with `\r\n`. */
  val Default: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.DEFAULT)

  /** As described by [[https://datatracker.ietf.org/doc/html/rfc4180 RFC 4180]]: as [[Default]], but empty lines are records. */
  val Rfc4180: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.RFC4180)
  val Excel: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.EXCEL)

  /** Tab-separated. */
  val Tdf: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.TDF)
  val InformixUnload: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.INFORMIX_UNLOAD)
  val InformixUnloadCsv: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.INFORMIX_UNLOAD_CSV)
  val MongoDbCsv: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.MONGODB_CSV)
  val MongoDbTsv: CsvFormat[RawRow.Plain] = CsvFormat(CSVFormat.MONGODB_TSV)

  /** Tab-separated, `\N` is the null string. */
  val MySql: CsvFormat[RawRow.Nullable] = CsvFormat(CSVFormat.MYSQL)

  /** Comma-separated, `\N` is the null string. */
  val Oracle: CsvFormat[RawRow.Nullable] = CsvFormat(CSVFormat.ORACLE)

  /** Comma-separated, an empty unquoted cell is null. */
  val PostgreSqlCsv: CsvFormat[RawRow.Nullable] = CsvFormat(CSVFormat.POSTGRESQL_CSV)

  /** Tab-separated, `\N` is the null string. */
  val PostgreSqlText: CsvFormat[RawRow.Nullable] = CsvFormat(CSVFormat.POSTGRESQL_TEXT)

  /** Customises a format. Setting or removing the null string changes the type of records. */
  final class Builder[Row <: RawRow.Nullable] private[csv] (
      base: CSVFormat,
      skipFirstRecord: Boolean,
      customise: CSVFormat.Builder => CSVFormat.Builder
  ):
    private def and[R <: RawRow.Nullable](change: CSVFormat.Builder => CSVFormat.Builder): Builder[R] =
      Builder(base, skipFirstRecord, customise.andThen(change))

    def withDelimiter(delimiter: Char): Builder[Row] = and(_.setDelimiter(delimiter))
    def withQuote(quote: Char): Builder[Row] = and(_.setQuote(quote))
    def withQuoteMode(mode: QuoteMode): Builder[Row] = and(_.setQuoteMode(mode.toApache))
    def withEscape(escape: Char): Builder[Row] = and(_.setEscape(escape))

    /** The separator written after each record: `\n`, `\r\n` or `\r`. When parsing, all of them are recognised. */
    def withRecordSeparator(separator: String): Builder[Row] = and(_.setRecordSeparator(separator))

    /** Lines starting with the marker are skipped when parsing. Writing a record which would be such a line fails: whether its first cell
      * is quoted, which prevents this, depends on the marker and the quote mode.
      */
    def withCommentMarker(marker: Char): Builder[Row] = and(_.setCommentMarker(marker))
    def withIgnoreEmptyLines(ignore: Boolean): Builder[Row] = and(_.setIgnoreEmptyLines(ignore))

    /** Ignores whitespace around cells when parsing, except for whitespace within quotes. */
    def withIgnoreSurroundingSpaces(ignore: Boolean): Builder[Row] = and(_.setIgnoreSurroundingSpaces(ignore))

    /** Trims cells when parsing and writing, also if they are quoted. */
    def withTrim(trim: Boolean): Builder[Row] = and(_.setTrim(trim))

    /** Cells matching `nullString` are read as [[ox.flow.csv.codec.NullT]], which is written as `nullString`. */
    def withNullString(nullString: String): Builder[RawRow.Nullable] =
      require(nullString != null, "The null string can't be null; use withoutNullString to remove it")
      and(_.setNullString(nullString))
    def withoutNullString: Builder[RawRow.Plain] = and(_.setNullString(null))

    /** @throws IllegalArgumentException
      *   if the settings are inconsistent, e.g. the delimiter is the same as the quote
      */
    def build: CsvFormat[Row] =
      val customised = customise(base.builder()).get()
      val nullString = customised.getNullString
      // Apache quotes the null string when it's set, using the quote from that moment; hence setting it again, once the quote is final
      val format = if nullString == null then customised else customised.builder().setNullString(nullString).get()
      require(Set("\n", "\r\n", "\r").contains(format.getRecordSeparator), "The record separator must be one of \\n, \\r\\n or \\r")
      // Apache would write nulls as "null" + nullString + "null"
      require(
        format.getQuoteMode != ApacheQuoteMode.ALL || format.getQuoteCharacter != null,
        "Quoting all cells requires a quote character"
      )
      // nulls are written unquoted
      require(
        nullString == null || !List(format.getDelimiterString, "\n", "\r").exists(nullString.contains),
        "The null string can't contain the delimiter or a line break"
      )
      CsvFormat(format, skipFirstRecord)
    end build
  end Builder
end CsvFormat

/** A format where the first record is the header. */
final class HeadedCsvFormat[Row <: RawRow.Nullable] private[csv] (val format: CsvFormat[Row]):
  /** Parses CSV text, split into arbitrary chunks. */
  def parseCsv(data: Flow[String])(using BufferCapacity): HeadedCsvFlow[Row, Row] =
    HeadedCsvFlow.fromFlow(format.headedRecords(data).map((header, rows) => (format.rowOf(header), rows.map(format.rowOf))))

  /** Writes the header, followed by the records, as CSV text. */
  def writeCsv(flow: HeadedCsvFlow[Row, Row]): Flow[String] =
    flow.toFlow.flatMap((header, rows) => format.writeCsv(rows.prepend(Flow.fromValues(header))))

  /** Decodes records into values of type `T` once the header is known, e.g. by the column names. Use with [[ox.flow.csv.decodeCsv]]. */
  def decodeHeaderAware[T](using decoder: HeaderDecoder[Row, T]): HeaderAwareDecoding[Row, T] = HeaderAwareDecoding(format, decoder)

  override def toString: String = s"HeadedCsvFormat($format)"
end HeadedCsvFormat
