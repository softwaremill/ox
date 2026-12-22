package ox.flow.csv

import org.apache.commons.csv.{CSVFormat, CSVRecord}
import ox.channels.BufferCapacity
import ox.flow.Flow
import ox.flow.csv.codec.{HeaderDecoder, RawRow, RowDecoder}
import ox.flow.csv.internal.{CsvSettings, apache}

/** A CSV dialect: how records are parsed from text and written to text.
  *
  * `Row` is the type of parsed records: [[RawRow.Plain]] if the format has no null string, and [[RawRow.Nullable]] if cells which match the
  * null string are read as [[ox.flow.csv.codec.NullT]].
  *
  * Start with one of the predefined formats, e.g. [[CsvFormat.Default]], and customise it using [[builder]]. Invalid combinations of
  * settings are rejected with an `IllegalArgumentException` when the format is built.
  */
final class CsvFormat[Row <: RawRow.Nullable] private[csv] (private[csv] val settings: CsvSettings, skipFirstRecord: Boolean):
  private[csv] val apacheFormat: CSVFormat = settings.toApache

  private[csv] def rowOf(record: CSVRecord): Row =
    (if settings.nullString.isDefined then apache.nullableRowOf(record) else apache.plainRowOf(record)).asInstanceOf[Row]

  /** Parses CSV text, split into arbitrary chunks (records might span chunks). */
  def parseCsv(data: Flow[String])(using BufferCapacity): Flow[Row] = records(data, perLine = false).map(rowOf)

  /** Parses CSV text, split into lines without the line terminators, e.g. by [[ox.flow.FlowOps.linesUtf8]]. */
  def parseCsvLines(lines: Flow[String])(using BufferCapacity): Flow[Row] = records(lines, perLine = true).map(rowOf)

  /** Writes the records as CSV text, one string per record (including the record separator).
    *
    * A record which would be read back differently fails the flow with a [[CsvEncodeException]], e.g. if a cell equals the null string, or
    * contains the delimiter while the format has neither a quote nor an escape character.
    */
  def writeCsv(rows: Flow[Row]): Flow[String] = apache.printRows(apacheFormat, settings, rows)

  /** Decodes records into values of type `T` by the position of the cells. Use with [[ox.flow.csv.decodeCsv]]. */
  def decodeNoHeader[T](using decoder: RowDecoder[Row, T]): NoHeaderDecoding[Row, T] = NoHeaderDecoding(this, decoder)

  /** A format where the first record is the header. */
  def firstLineAsHeader: HeadedCsvFormat[Row] = HeadedCsvFormat(this)

  /** Skips the first record when parsing, e.g. a header which isn't needed. Has no effect when writing. */
  def dropFirstLine: CsvFormat[Row] = CsvFormat(settings, skipFirstRecord = true)

  def builder: CsvFormat.Builder[Row] = CsvFormat.Builder(settings, skipFirstRecord)

  private[csv] def records(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[CSVRecord] =
    val all = apache.parseRecords(apacheFormat, text(data, perLine))
    if skipFirstRecord then all.drop(1) else all

  private[csv] def headedRecords(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[(CSVRecord, Flow[CSVRecord])] =
    apache.parseFirstAndRest(apacheFormat, text(data, perLine), skipFirstRecord)

  private def text(data: Flow[String], perLine: Boolean): Flow[String] = if perLine then data.map(_ + "\n") else data

  override def toString: String = s"CsvFormat($settings${if skipFirstRecord then ", dropFirstLine" else ""})"
end CsvFormat

object CsvFormat:
  private def predefined(format: CSVFormat): CsvSettings = CsvSettings.fromApache(format)

  /** Comma-separated, quoted with `"`, empty lines ignored, records separated with `\r\n`. */
  val Default: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.DEFAULT), false)

  /** As described by [[https://datatracker.ietf.org/doc/html/rfc4180 RFC 4180]]: as [[Default]], but empty lines are records. */
  val Rfc4180: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.RFC4180), false)
  val Excel: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.EXCEL), false)

  /** Tab-separated. */
  val Tdf: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.TDF), false)
  val InformixUnload: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.INFORMIX_UNLOAD), false)
  val InformixUnloadCsv: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.INFORMIX_UNLOAD_CSV), false)
  val MongoDbCsv: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.MONGODB_CSV), false)
  val MongoDbTsv: CsvFormat[RawRow.Plain] = CsvFormat(predefined(CSVFormat.MONGODB_TSV), false)

  /** Tab-separated, `\N` is the null string. */
  val MySql: CsvFormat[RawRow.Nullable] = CsvFormat(predefined(CSVFormat.MYSQL), false)

  /** Comma-separated, `\N` is the null string. */
  val Oracle: CsvFormat[RawRow.Nullable] = CsvFormat(predefined(CSVFormat.ORACLE), false)

  /** Comma-separated, an empty unquoted cell is null. */
  val PostgreSqlCsv: CsvFormat[RawRow.Nullable] = CsvFormat(predefined(CSVFormat.POSTGRESQL_CSV), false)

  /** Tab-separated, `\N` is the null string. */
  val PostgreSqlText: CsvFormat[RawRow.Nullable] = CsvFormat(predefined(CSVFormat.POSTGRESQL_TEXT), false)

  /** Customises a format. Setting or removing the null string changes the type of records. */
  final class Builder[Row <: RawRow.Nullable] private[csv] (settings: CsvSettings, skipFirstRecord: Boolean):
    private def copy[R <: RawRow.Nullable](s: CsvSettings): Builder[R] = Builder(s, skipFirstRecord)

    def withDelimiter(delimiter: Char): Builder[Row] = copy(settings.copy(delimiter = delimiter))
    def withQuote(quote: Char): Builder[Row] = copy(settings.copy(quote = Some(quote)))
    def withoutQuote: Builder[Row] = copy(settings.copy(quote = None))
    def withQuoteMode(mode: QuoteMode): Builder[Row] = copy(settings.copy(quoteMode = Some(mode)))
    def withEscape(escape: Char): Builder[Row] = copy(settings.copy(escape = Some(escape)))
    def withoutEscape: Builder[Row] = copy(settings.copy(escape = None))

    /** The separator written after each record. When parsing, records are always separated by `\n`, `\r\n` or `\r`. */
    def withRecordSeparator(separator: String): Builder[Row] = copy(settings.copy(recordSeparator = separator))

    /** Lines starting with the marker are skipped when parsing. */
    def withCommentMarker(marker: Char): Builder[Row] = copy(settings.copy(commentMarker = Some(marker)))
    def withoutCommentMarker: Builder[Row] = copy(settings.copy(commentMarker = None))
    def withIgnoreEmptyLines(ignore: Boolean): Builder[Row] = copy(settings.copy(ignoreEmptyLines = ignore))
    def withIgnoreSurroundingSpaces(ignore: Boolean): Builder[Row] = copy(settings.copy(ignoreSurroundingSpaces = ignore))
    def withTrim(trim: Boolean): Builder[Row] = copy(settings.copy(trim = trim))
    def withTrailingData(allow: Boolean): Builder[Row] = copy(settings.copy(trailingData = allow))
    def withLenientEof(lenient: Boolean): Builder[Row] = copy(settings.copy(lenientEof = lenient))

    /** Cells matching `nullString` are read as [[ox.flow.csv.codec.NullT]], which is written as `nullString`. It must not contain the
      * delimiter, the quote character, or line breaks.
      */
    def withNullString(nullString: String): Builder[RawRow.Nullable] = copy(settings.copy(nullString = Some(nullString)))
    def withoutNullString: Builder[RawRow.Plain] = copy(settings.copy(nullString = None))

    /** @throws IllegalArgumentException
      *   if the settings are inconsistent, e.g. the delimiter is the same as the quote
      */
    def build: CsvFormat[Row] = CsvFormat(settings, skipFirstRecord)
  end Builder
end CsvFormat

/** A format where the first record is the header. */
final class HeadedCsvFormat[Row <: RawRow.Nullable] private[csv] (val format: CsvFormat[Row]):
  /** Parses CSV text, split into arbitrary chunks. */
  def parseCsv(data: Flow[String])(using BufferCapacity): HeadedCsvFlow[Row, Row] = parse(data, perLine = false)

  /** Parses CSV text, split into lines without the line terminators. */
  def parseCsvLines(lines: Flow[String])(using BufferCapacity): HeadedCsvFlow[Row, Row] = parse(lines, perLine = true)

  /** Writes the header, followed by the records, as CSV text. */
  def writeCsv(flow: HeadedCsvFlow[Row, Row]): Flow[String] =
    Flow.usingEmit: emit =>
      flow.toFlow.runForeach: (header, rows) =>
        format.writeCsv(rows.prepend(Flow.fromValues(header))).runToEmit(emit)

  /** Decodes records into values of type `T` once the header is known, e.g. by the column names. Use with [[ox.flow.csv.decodeCsv]]. */
  def decodeHeaderAware[T](using decoder: HeaderDecoder[Row, T]): HeaderAwareDecoding[Row, T] = HeaderAwareDecoding(format, decoder)

  private def parse(data: Flow[String], perLine: Boolean)(using BufferCapacity): HeadedCsvFlow[Row, Row] =
    HeadedCsvFlow.fromFlow(format.headedRecords(data, perLine).map((header, rows) => (format.rowOf(header), rows.map(format.rowOf))))

  override def toString: String = s"HeadedCsvFormat($format)"
end HeadedCsvFormat
