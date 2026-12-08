package ox.flow.csv.format

import org.apache.commons.csv.CSVFormat.Builder as ApacheCSVBuilder
import org.apache.commons.csv.{DuplicateHeaderMode, CSVException as ApacheCSVException, CSVFormat as ApacheCSVFormat, CSVRecord as ApacheCSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.csv.{Comment, DataOnlyCsvFlow, HeadedCsvFlow, UndecidedCsvFlow}
import ox.flow.csv.codec.{NullT, Row}
import ox.flow.csv.codec.internal.{DerivedRowDecoder, DerivedRowEncoder}
import ox.flow.csv.format.internal.macros
import ox.flow.csv.internal.ChannelReader
import ox.flow.csv.CsvException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.{Flow, FlowEmit}
import ox.unsupervised
import ox.{Ox, releaseAfterScope}
import ox.flow
import ox.flow.csv.format.Format.RawCsvFormat
import ox.flow.csv.format.PrinterFormat.{HeadedPrinter, HeadlessPrinter, LenientPrinter}

import java.io.StringWriter
import scala.annotation.publicInBinary
import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Writes a representation as raw CSV text, line separators included.
  *
  * A format decides two things and they are the two parameters: `Shape` is what it accepts - the header beside the records,
  * the records alone, or either - and `D` is the cells it writes, `IArray[String]` or `IArray[String | NullT]` where the
  * dialect defines a null string. One cell type and not two, because the backend has no header concept: a header record is
  * written exactly as a first data record is.
  *
  * Both are contravariant, as a consumer's parameters are. `Shape` being so is what lets a lenient printer stand in for a
  * strict one. `D` being so lets a printer that can write a null cell stand in where one that cannot is demanded: the
  * capability is then unreachable, since the slot's own type admits no null cell to hand it, so what is accepted is a
  * printer able to write everything the slot can produce.
  */
trait PrinterFormat[-Shape[+_], -T]:
  /** Writes the representation as raw CSV text, line separators included. */
  def writeCsv(x: Shape[T]): Flow[String]

object PrinterFormat:
  /** Printer that requires shape of [[HeadedCsvFlow]]*/
  type HeadedPrinter[T] = PrinterFormat[[d] =>> HeadedCsvFlow[d, d], T]


  /** PrinterFormat that requires shape of [[DataOnlyCsvFlow]]*/
  type HeadlessPrinter[D] = PrinterFormat[DataOnlyCsvFlow, D]

  /** 
   * PrinterFormat that makes no requirement on shape, and can accept [[HeadedPrinter]], [[HeadlessPrinter]] and also [[UndecidedCsvFlow]] in particular.
    */
  type LenientPrinter[D] = PrinterFormat[[d] =>> HeadedCsvFlow[d, d] | DataOnlyCsvFlow[d], D]
  
  object LenientPrinter:
    /** Delegates to one printer per arm, the shape deciding which. */
    final class Impl[D](headed: HeadedPrinter[D], headless: HeadlessPrinter[D]) extends PrinterFormat[[d] =>> HeadedCsvFlow[d, d] | DataOnlyCsvFlow[d], D]:
      def writeCsv(x: HeadedCsvFlow[D, D] | DataOnlyCsvFlow[D]): Flow[String] =
        // HeadedCsvFlow.Impl is class fully owned by ox, and HeadedCsvFlow is encapsulated so that it has only this implementation
        x match
          case h: HeadedCsvFlow.Impl[D @unchecked, D @unchecked] => headed.writeCsv(HeadedCsvFlow.wrap(h))
          case hl: Flow[D @unchecked] => headless.writeCsv(hl)



/** Writes the records alone, as the dialect's own cells.
  *
  * The shape is already flat, so there is nothing to unwind: the records go to the backend as they stand.
  */
final class HeadlessCsvPrinter[D <: IArray[String | NullT]](format: Format.RawCsvFormat)
    extends PrinterFormat[DataOnlyCsvFlow, D]:
  def writeCsv(x: DataOnlyCsvFlow[D]): Flow[String] = Format.printRows(format, x)
end HeadlessCsvPrinter

/** Writes the column names, then the records.
  *
  * The names are written as a record like any other, which is what the backend does with a header: it has no header concept,
  * so a first `printRecord` and a header are the same bytes. Nothing here configures one.
  */
final class HeadedCsvPrinter[D <: IArray[String | NullT]](format: Format.RawCsvFormat)
    extends PrinterFormat[[d] =>> HeadedCsvFlow[d, d], D]:
  def writeCsv(x: HeadedCsvFlow[D, D]): Flow[String] = Format.printRows(format, x.toFlow)
end HeadedCsvPrinter




/** Reads every record as a row, the first one included.
  *
  * Nothing is split off, so this is a description throughout and opens no scope of its own.
  */
final class HeadlessCsvParser[D](format: Format.RawCsvFormat, rowOf: ApacheCSVRecord => D)
    extends HeadlessParserFormat[D]:
  def parseCsv(data: Flow[String]): DataOnlyCsvFlow[D] = Format.parseRows(format, data).map(rowOf)
  def parseCsvLines(data: Flow[String]): DataOnlyCsvFlow[D] = parseCsv(Format.terminateLines(data, format.underlying.getRecordSeparator))
end HeadlessCsvParser

/** Reads the first record as the column names, whatever it holds, and every record after it as a row.
  *
  * The names come back as a row like any other, since that is what the backend yields: what they mean - whether a target's
  * fields are matched against them, or they are ignored - is decided on the shape by whoever has a decoder, not here.
  */
final class HeadedCsvParser[D](format: Format.RawCsvFormat, rowOf: ApacheCSVRecord => D)
    extends HeadedParserFormat[D]:
  def parseCsv(data: Flow[String]): HeadedCsvFlow[D, D] = Format.splitFirstRecord(format, data, rowOf)
  def parseCsvLines(data: Flow[String]): HeadedCsvFlow[D, D] = parseCsv(Format.terminateLines(data, format.underlying.getRecordSeparator))
end HeadedCsvParser

/** Reads the first record without saying what it is, leaving that to whoever knows the file.
  *
  * The usual case: a dialect says how a tool writes cells, not whether whoever ran it asked for a header. The result has to be
  * resolved - [[ox.flow.csv.UndecidedCsvFlow.asHeaded]] or [[ox.flow.csv.UndecidedCsvFlow.asDataOnly]] - before it can be read,
  * so the decision is made once and in the open.
  */
final class UndecidedCsvParser[D](format: Format.RawCsvFormat, rowOf: ApacheCSVRecord => D)
    extends UndecidedParserFormat[D]:
  def parseCsv(data: Flow[String]): UndecidedCsvFlow[D] =
    UndecidedCsvFlow.fromSplit(Format.splitFirstRecord(format, data, rowOf))
  def parseCsvLines(data: Flow[String]): UndecidedCsvFlow[D] = parseCsv(Format.terminateLines(data, format.underlying.getRecordSeparator))
end UndecidedCsvParser

/** A dialect that can say what settings it carries, so a custom one can be started from it.
  *
  * `S` is the settings as a type, the same one the seed carries: a predefined dialect is a point in that lattice, and adjusting
  * it is adjusting the builder rather than reaching past the format for a seed kept somewhere else. Mixed in rather than a
  * parameter of the format traits, because parsing and printing do not read it - it is what a dialect is built *from*, offered
  * back for building another.
  */
trait HasBuilder[S]:
  /** The settings this dialect carries, to start a custom one from. */
  def builder: Format.Builder[S]

/** Both halves of a dialect that does not say what its first record is.
  *
  * One class rather than a pair, because a dialect is both: what it parses is what it prints, and keeping them together is what
  * lets a predefined format be a single value. The two halves still do not share a `Shape` - the parse yields the narrow
  * [[ox.flow.csv.UndecidedCsvFlow]], the print accepts the wide union - and the subtyping between them is what makes a parse of
  * this dialect printable by it.
  */
final class UndecidedCsvFormatImpl[D <: IArray[String | NullT], S](
    format: Format.RawCsvFormat,
    val builder: Format.Builder[S],
    rowOf: ApacheCSVRecord => D
)
    extends UndecidedParserFormat[D]
    with LenientPrinter[D]
    with HasBuilder[S]:
  private val parser = UndecidedCsvParser[D](format, rowOf)
  private val printer = LenientPrinter.Impl[D](HeadedCsvPrinter(format), HeadlessCsvPrinter(format))

  export parser.{parseCsv, parseCsvLines}
  export printer.writeCsv
end UndecidedCsvFormatImpl

/** Both halves of a dialect whose records are all data: nothing is split off going in, no header written going out. */
final class HeadlessCsvFormatImpl[D <: IArray[String | NullT], S](
    format: Format.RawCsvFormat,
    val builder: Format.Builder[S],
    rowOf: ApacheCSVRecord => D
)
    extends HeadlessParserFormat[D]
    with HeadlessPrinter[D]
    with HasBuilder[S]:
  private val parser = HeadlessCsvParser[D](format, rowOf)
  private val printer = HeadlessCsvPrinter[D](format)

  export parser.{parseCsv, parseCsvLines}
  export printer.writeCsv
end HeadlessCsvFormatImpl

/** Parses CSV text into a dialect's own representation.
  *
  * A parse is the first of two stages and knows no codecs: `D` is the dialect's raw row - `IArray[String]`, or
  * `IArray[String | NullT]` where it defines a null string - and turning that into a target type is the caller's own step,
  * with a decoder of their choosing. Nothing here is parameterised by what the rows become.
  *
  * `Shape` is what the parse yields: the names beside the records where the dialect always writes them, the records alone
  * where it never does, and [[ox.flow.csv.UndecidedCsvFlow]] where the dialect does not say - which is most of them, since
  * whether a file carries a header is a property of whoever wrote it.
  *
  * Both parameters are covariant, as a producer's are, which is the mirror of [[PrinterFormat]]: there a printer accepting
  * more is usable where one accepting less is wanted, here a parser yielding less is usable where more is accepted.
  *
  * A parse yields `D` and nothing else - there is no error channel. A record that cannot be read as a target type is the
  * decoder's business in the stage after this one; a quote that is never closed leaves the tokenizer with no next record to
  * find, so it ends the flow instead. The two are not the same kind of failure and do not travel the same way.
  */
trait ParserFormat[+Shape[+_], +D]:
  /** Parses `data`, which is expected to carry the line separators this dialect's settings name.
    *
    * An element is a piece of text, not a line: records are split on the record separator alone, so elements are
    * concatenated as they arrive and a record may span several of them, or several records share one.
    *
    * @throws ox.flow.csv.CsvException.ParserException.MalformedCsvException
    *   if the text is not well-formed CSV, which leaves no record to resume at
    * @throws java.io.IOException
    *   if reading the text fails
    */
  def parseCsv(data: Flow[String]): Shape[D]

  /** As [[parseCsv]], but each element of `data` is one line and the dialect's separator is appended to it. */
  def parseCsvLines(data: Flow[String]): Shape[D]
end ParserFormat

type HeadedParserFormat[D] = ParserFormat[[d] =>> HeadedCsvFlow[d, d], D]

type HeadlessParserFormat[D] = ParserFormat[DataOnlyCsvFlow, D]

type UndecidedParserFormat[D] = ParserFormat[UndecidedCsvFlow, D]


/** Parses and prints one dialect: both halves of it, under one name.
  *
  * An alias and not a type of its own, so that a dialect offering only one half is the half it offers rather than a pair with a
  * hole in it: the formats that cannot be parsed are a [[PrinterFormat]] and nothing else, and nothing has to stand in for the
  * parser they do not have.
  */
type CsvFormat[Shape[+_], D] = ParserFormat[Shape, D] & PrinterFormat[Shape, D]



object Format:

  /** Standard CSV format (RFC 4180 + ignoreEmptyLines).
    *   - Optional header, data is prioritized
    *   - Empty lines ignored silently
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Default]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Default: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]](DefaultApache, Builder.Default, plainRowOf)



  /** Standard CSV format with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Data exceeding [[T]] length is ignored
    *   - Ragged rows fail at runtime
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.DefaultStrict]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val DefaultStrict: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]](DefaultApache, Builder.DefaultStrict, plainRowOf)

  
  /** RFC 4180 compliant CSV format.
    *   - Optional header
    *   - Ragged rows allowed - requires capability to handle missing data for all [[T]] fields except first one (enforced at compiletime)
    *   - Empty lines are interpreted as legitimate ragged row with value of first column being empty string
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Rfc4180: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, HeaderModeSetting[HeaderMode.Undecided]](Rfc4180Apache, Builder.Rfc4180, plainRowOf)



  /** RFC 4180 with strict parsing - no empty column fallback for non-string columns, throws on ragged rows.
    *   - Optional header
    *   - Ragged rows fail at runtime (missing column on any field type, including String)
    *   - Empty cells on non-String fields fail at runtime
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180Strict]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Rfc4180Strict: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, HeaderModeSetting[HeaderMode.Undecided]](Rfc4180Apache, Builder.Rfc4180Strict, plainRowOf)



  /** Microsoft Excel CSV format.
    *   - Optional header
    *   - Allows missing column names, trailing data, lenient EOF
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    *
    * '''Empty trailing cells''': Excel pads inconsistently - it derives each row's column count from the used range, so one row may end
    * with a delimiter for an empty cell (`a,`) while the next simply stops short (`a`). The two reach a decoder differently: a short row
    * takes the [[ox.flow.csv.codec.MissingDataFallback]], while a padded one arrives as the cell `""` and goes to the
    * [[ox.flow.csv.codec.CsvDecoder]], which fails for a non-String field. On the first record that failure is indistinguishable from a
    * header, so the row is read as a [[Header]]; later it surfaces as a `FieldDecodeException`.
    *
    * Where that matters, `Builder.Excel.withNullString("").build[T]` sends an empty cell to the [[ox.flow.csv.codec.NullFallback]] instead,
    * at the cost of requiring one per field and of making a genuinely empty `String` cell indistinguishable from an absent one - a
    * distinction Excel's own output does not carry either.
    * @see
    *   [[Builder.Excel]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Excel: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, HeaderModeSetting[HeaderMode.Undecided]](ExcelApache, Builder.Excel, plainRowOf)



  /** Microsoft Excel CSV format with strict parsing - no empty column fallback for non-string columns, ParsingException is thrown when
    * empty string is encountered for non-string column.
    *   - Optional header
    *   - Empty cells on non-String fields will fail at runtime
    *   - Ragged rows fail at runtime rather than being filled, as for [[Rfc4180Strict]]. Excel's own export can be ragged - it drops a last
    *     column that is empty throughout a 16-row block - so this is the stricter reading of that output, not a property of it
    *   - Allows missing column names, trailing data, lenient EOF
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.ExcelStrict]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val ExcelStrict: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, HeaderModeSetting[HeaderMode.Undecided]](ExcelApache, Builder.ExcelStrict, plainRowOf)



  /** Tab-delimited format (TDF).
    *   - Optional header
    *   - Empty lines ignored
    *   - Ignores surrounding spaces
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Tdf]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Tdf: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]](TdfApache, Builder.Tdf, plainRowOf)



  /** Tab-delimited format (TDF) with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored
    *   - Ragged rows fail at runtime
    *   - Ignores surrounding spaces
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.TdfStrict]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val TdfStrict: UndecidedParserFormat[Row.Plain] & LenientPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] =
    UndecidedCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]](TdfApache, Builder.TdfStrict, plainRowOf)



  /** Informix UNLOAD format used by `UNLOAD TO file_name`.
    *   - No header assumed
    *   - Empty lines ignored
    *   - Delimiter: pipe (`|`), Escape: `\`, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnload]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val InformixUnload: HeadlessParserFormat[Row.Plain] & HeadlessPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadApache, Builder.InformixUnload, plainRowOf)



  /** Informix CSV UNLOAD format (escaping disabled).
    *   - No header
    *   - Empty lines ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnloadCsv]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val InformixUnloadCsv: HeadlessParserFormat[Row.Plain] & HeadlessPrinter[Row.Plain] & HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Plain, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadCsvApache, Builder.InformixUnloadCsv, plainRowOf)



  /** MongoDB CSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: comma, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbCsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val MongoDbCsv: LenientPrinter[Row.Plain] =
    LenientPrinter.Impl[Row.Plain](HeadedCsvPrinter(MongoDbCsvApache), HeadlessCsvPrinter(MongoDbCsvApache))

  /** MongoDB TSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: tab, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbTsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val MongoDbTsv: LenientPrinter[Row.Plain] =
    LenientPrinter.Impl[Row.Plain](HeadedCsvPrinter(MongoDbTsvApache), HeadlessCsvPrinter(MongoDbTsvApache))

  /** MySQL format used by `SELECT INTO OUTFILE` and `LOAD DATA INFILE`.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.MySql]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val MySql: HeadlessParserFormat[Row.Nullable] & HeadlessPrinter[Row.Nullable] & HasBuilder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Nullable, HasNullString & HeaderModeSetting[HeaderMode.ForceData]](MySqlApache, Builder.MySql, nullableRowOf)



  /** Oracle SQL*Loader format.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: comma, Escape: `\`, Quote: `"`, Trims values, Record separator: system line separator
    *   - Quote mode: minimal, values double quoted only where needed
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.Oracle]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val Oracle: HeadlessParserFormat[Row.Nullable] & HeadlessPrinter[Row.Nullable] & HasBuilder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Nullable, HasNullString & HeaderModeSetting[HeaderMode.ForceData]](OracleApache, Builder.Oracle, nullableRowOf)



  /** Default PostgreSQL CSV format used by the COPY operation.
    *   - No header
    *   - Null String: "" - [[T]] codecs need to be able to handle nulls
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlCsv]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val PostgreSqlCsv: HeadlessParserFormat[Row.Nullable] & HeadlessPrinter[Row.Nullable] & HasBuilder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Nullable, HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlCsvApache, Builder.PostgreSqlCsv, nullableRowOf)



  /** PostgreSQL text format used by the COPY operation.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlText]], the seed carrying these settings, to start a custom dialect from
    */
  lazy val PostgreSqlText: HeadlessParserFormat[Row.Nullable] & HeadlessPrinter[Row.Nullable] & HasBuilder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
    HeadlessCsvFormatImpl[Row.Nullable, HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlTextApache, Builder.PostgreSqlText, nullableRowOf)




  sealed trait Builder[S]:

    /** The dialect accumulated so far, as plain data. A DSL step copies this and widens `S`; the Apache format is materialised once, by
      * [[build]], since constructing it is what validates the settings.
      */
    @publicInBinary
    private[csv] def settings: Builder.Settings

  object Builder:

    /** The settings a dialect is adjusted through, starting from one of the seeds above.
      *
      * Nothing is derived or validated here: `S` accumulates and [[build]] resolves it all at once, so a dialect may pass through states
      * its own settings would reject on their own.
      */
    extension [S](self: Builder[S])
      private def copy(settings: Settings): Builder[S] = unsafeFromSettings[S](settings)

      def withDelimiter(delimiter: String): Builder[S] = copy(self.settings.copy(delimiter = delimiter))
      def withQuote(quote: Option[Char]): Builder[S] = copy(self.settings.copy(quote = quote))
      def withQuoteMode(quoteMode: Option[QuoteMode]): Builder[S] = copy(self.settings.copy(quoteMode = quoteMode))
      def withEscape(escape: Option[Char]): Builder[S] = copy(self.settings.copy(escape = escape))
      def withRecordSeparator(separator: String): Builder[S] = copy(self.settings.copy(recordSeparator = separator))
      def withTrim(trim: Boolean): Builder[S] = copy(self.settings.copy(trim = trim))
      def withIgnoreSurroundingSpaces(ignore: Boolean): Builder[S] = copy(self.settings.copy(ignoreSurroundingSpaces = ignore))
      def withLenientEof(lenient: Boolean): Builder[S] = copy(self.settings.copy(lenientEof = lenient))
      def withTrailingData(trailing: Boolean): Builder[S] = copy(self.settings.copy(trailingData = trailing))
      def withTrailingDelimiter(trailing: Boolean): Builder[S] = copy(self.settings.copy(trailingDelimiter = trailing))
      def withIgnoreEmptyLines(ignore: Boolean): Builder[S] = copy(self.settings.copy(ignoreEmptyLines = ignore))
      def withoutCommentMarker: Builder[S] = copy(self.settings.copy(commentMarker = None))
      def withoutNullString: Builder[S] = copy(self.settings.copy(nullString = None))

      def withCommentMarker(marker: Char): Builder[S & HasCommentMarker] =
        unsafeFromSettings[S & HasCommentMarker](self.settings.copy(commentMarker = Some(marker)))
      def withNullString(nullString: String): Builder[S & HasNullString] =
        unsafeFromSettings[S & HasNullString](self.settings.copy(nullString = Some(nullString)))


      /** Chooses how the first record is read - see [[HeaderMode]].
        *
        * The mode is passed as a value and its shape read off its type, so what a parse yields follows from the mode named
        * here rather than from a separate claim about it. It carries no runtime setting of its own: what it decides is which
        * shape is built, which is why only the type of it is kept.
        *
        * Replaces rather than accumulates: every seed already names a mode, so the one `S` carries is dropped and this one put
        * in its place, and the last call wins.
        */
      transparent inline def withHeaderMode[M <: HeaderMode[?]] =
        macros.withHeaderModeOf[S, M](self.settings)

    end extension

    /** A [[Builder]] per predefined dialect, to start a custom format from.
      *
      * Unlike [[Format]], these carry only settings: nothing is validated until [[build]] is called, so a dialect can be adjusted through
      * states its own settings would reject on their own.
      */
    //format: off
    /** Builder that contains no typed setting, its runtime settings are same as [[Default]] but without ignoreEmptyLines
      *  Since [[Builder]] don't allow removing typed settings, this can be a starting point to build any set of settings
      */
    lazy val Seed: Builder[Any] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT).copy(ignoreEmptyLines = false))
    lazy val Default: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val DefaultStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val Rfc4180: Builder[HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    lazy val Rfc4180Strict: Builder[HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    /** Excel pads a row out to the sheet's width, so a surplus of empty cells is padding and is dropped, while one that holds a
      * value is data the target type has no room for and refuses the row. */
    lazy val Excel: Builder[HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val ExcelStrict: Builder[HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val Tdf: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val TdfStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val InformixUnload: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD))
    lazy val InformixUnloadCsv: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbCsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbCsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbTsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Undecided]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbTsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))
    lazy val MySql: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MYSQL))
    lazy val Oracle: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.ORACLE))
    lazy val PostgreSqlCsv: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_CSV))
    lazy val PostgreSqlText: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_TEXT))
    //format: on
    private final class Instance[S](@publicInBinary val settings: Settings) extends Builder[S]

    private[csv] def unsafeFromSettings[S](settings: Settings): Builder[S] = new Instance(settings)

    /** The settings a [[CsvFormat]] is described by: plain, immutable, side effect free data that can be copied and passed around freely.
      *
      * Start from [[Settings.Default]] (or any format's own [[CsvFormat.settings]]) and `copy` the settings that differ:
      * {{{
      * CsvFormat(Settings.Default.copy(delimiter = ";", trim = true))
      * }}}
      * @note
      *   Serialization is not supported
      */
    private[csv] final case class Settings private[csv] (
        commentMarker: Option[Char],
        delimiter: String,
        escape: Option[Char],
        ignoreEmptyLines: Boolean,
        ignoreSurroundingSpaces: Boolean,
        lenientEof: Boolean,
        nullString: Option[String],
        quote: Option[Char],
        quoteMode: Option[QuoteMode],
        recordSeparator: String,
        trailingData: Boolean,
        trailingDelimiter: Boolean,
        trim: Boolean
    )
    private[csv] object Settings:
      /** Reads the settings out of a predefined Apache format.
        *
        * No compatibility override is applied first: the settings it pins (header handling, auto-flush, max rows) are not among the ones
        * read here, so relaxing them could not change the result.
        */
      def fromApache(format: ApacheCSVFormat): Settings =
        Settings(
          commentMarker = Option(format.getCommentMarker).map(_.charValue),
          delimiter = format.getDelimiterString,
          escape = Option(format.getEscapeCharacter).map(_.charValue),
          ignoreEmptyLines = format.getIgnoreEmptyLines,
          ignoreSurroundingSpaces = format.getIgnoreSurroundingSpaces,
          lenientEof = format.getLenientEof,
          nullString = Option(format.getNullString),
          quote = Option(format.getQuoteCharacter).map(_.charValue),
          quoteMode = Option(format.getQuoteMode).map(QuoteMode.fromApache),
          recordSeparator = format.getRecordSeparator,
          trailingData = format.getTrailingData,
          trailingDelimiter = format.getTrailingDelimiter,
          trim = format.getTrim
        )
    end Settings

  end Builder

  /** Cached [[RawCsvFormat]] for inline constructors */
  @publicInBinary private[csv] lazy val DefaultApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.Default.settings)
  @publicInBinary private[csv] lazy val Rfc4180Apache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.Rfc4180.settings)
  @publicInBinary private[csv] lazy val ExcelApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.Excel.settings)
  @publicInBinary private[csv] lazy val TdfApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.Tdf.settings)
  @publicInBinary private[csv] lazy val InformixUnloadApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.InformixUnload.settings)
  @publicInBinary private[csv] lazy val InformixUnloadCsvApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.InformixUnloadCsv.settings)
  @publicInBinary private[csv] lazy val MongoDbCsvApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.MongoDbCsvPrint.settings)
  @publicInBinary private[csv] lazy val MongoDbTsvApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.MongoDbTsvPrint.settings)
  @publicInBinary private[csv] lazy val MySqlApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.MySql.settings)
  @publicInBinary private[csv] lazy val OracleApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.Oracle.settings)
  @publicInBinary private[csv] lazy val PostgreSqlCsvApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.PostgreSqlCsv.settings)
  @publicInBinary private[csv] lazy val PostgreSqlTextApache: RawCsvFormat =
    RawCsvFormat.fromSettingsValidated(Builder.PostgreSqlText.settings)

  private def adaptAndRethrow(e: Throwable): Nothing =
    e match
      case ChannelClosedException.Error(reason)                  => throw reason //unwrapping same as flow-json
      case u: java.io.UncheckedIOException if u.getCause != null => adaptAndRethrow(u.getCause.nn) //because apache uses this to hide checked semantics of IOException
      case csv: ApacheCSVException                               => throw CsvException.ParserException.MalformedCsvException(csv.getMessage) //not to leak apache-specific types
      case other                                                 => throw other

  private def adaptExceptions[T](body: => T): T =
    try body
    catch case e: Throwable => adaptAndRethrow(e)

  /** Closes `closeable`, so that a failure of the close never replaces the one already propagating.
    *
    * Same shape as `ox.flow.FlowIOOps.close`: with a failure in flight the close failure is attached to it as suppressed, and only without
    * one does it propagate on its own. A `finally` that merely closes would drop the original.
    *
    * `Closeable.close` is declared to throw, which is the whole contract this has to hold up against - what the parser and printer happen
    * to close today does not come into it.
    */
  private[csv] def closeSuppressing(closeable: java.io.Closeable, cause: Throwable | Null): Unit =
    try closeable.close()
    catch
      case NonFatal(closeException) =>
        if cause == null then adaptAndRethrow(closeException) else cause.nn.addSuppressed(closeException)

  /** Ends each element with `separator`, so that a flow of lines reads as a flow of records.
    *
    * A line that carries one already would otherwise gain a second, and so an empty record between every pair of rows, which the
    * formats that ignore empty lines would hide and the rest would fail on.
    */
  private[csv] def terminateLines(data: Flow[String], separator: String): Flow[String] =
    data.map(line => if line.endsWith(separator) then line else line + separator)

  private[csv] def parseRows(format: RawCsvFormat, data: Flow[String])(using BufferCapacity): Flow[ApacheCSVRecord] =
    Flow.usingEmit: emit =>
      // the body of `unsupervised` runs on the calling thread, so `emit` is called from it as well (as required),
      // while the flow producing the text is run in a fork by `runToChannel`
      unsupervised:
        val parser = adaptExceptions(format.underlying.parse(ChannelReader(data.runToChannel())))
        var failure: Throwable | Null = null
        try
          val records = parser.iterator()
          while adaptExceptions(records.hasNext) do emit(adaptExceptions(records.next()))
        catch
          case e: Throwable =>
            failure = e
            throw e
        finally closeSuppressing(parser, failure)
        end try
  end parseRows


  /** The comment lines Apache collected before this record, one [[Comment]] each.
    *
    * Apache does not emit a comment as a record of its own: it strips the marker, joins the consecutive comment lines that preceded a
    * record with `\n`, and hands them back through `getComment`. Splitting that blob recovers the lines as they appeared in the source.
    * Empty when the record had no comment, which is also the case for every format that defines no comment marker.
    */
  private def extractCommentsAsRecords(record: ApacheCSVRecord): Seq[Comment] =
    record.getComment match
      case null    => Seq.empty
      case comment => comment.split('\n').toSeq.map(Comment.apply)

  /** The record's cells, as the row decoders expect them. */
  /** The record's cells, as the row decoders expect them. Apache already yields `null` for a cell matching the format's null string, and
    * builds the array afresh per record, so wrapping it is enough.
    */
  private def cellsOf(record: ApacheCSVRecord): IArray[String | NullT] = IArray.unsafeFromArray[String | NullT](record.values().asInstanceOf[Array[String | NullT]])

  /** The record's cells, where the dialect defines a null string and so a cell may have matched it. */
  private[csv] def nullableRowOf(record: ApacheCSVRecord): Row.Nullable = cellsOf(record)

  /** The record's cells, where the dialect defines no null string.
    *
    * The narrower type is a fact about the settings rather than a claim about the data: Apache yields `null` for a cell only
    * where a null string is configured, so a dialect without one cannot produce a cell that is not a `String`. Both the format
    * and this come from the same seed, which is what keeps the two in step.
    */
  private[csv] def plainRowOf(record: ApacheCSVRecord): Row.Plain =
    IArray.unsafeFromArray(record.values())

  private[csv] def printRows(format: RawCsvFormat, data: Flow[IArray[String | NullT]]): Flow[String] =
    val underlying = format.underlying
    Flow.usingEmit: emit =>
      val buffer = StringWriter()
      val printer = adaptExceptions(underlying.print(buffer))
      var failure: Throwable | Null = null
      try
        data.runToEmit: row =>
          adaptExceptions:
            printer.printRecord(row*)
            printer.flush()
          emit(buffer.toString)
          buffer.getBuffer.setLength(0)
      catch
        case e: Throwable =>
          failure = e
          throw e
      finally closeSuppressing(printer, failure)
      end try
  end printRows

  private[csv] def splitFirstRecord[D](format: RawCsvFormat, data: Flow[String], rowOf: ApacheCSVRecord => D)(using
      BufferCapacity
  ): HeadedCsvFlow[D, D] =
    HeadedCsvFlow.wrap:
      HeadedCsvFlow.Impl:
        Flow.usingEmit: emit =>
          // the body of `unsupervised` runs on the calling thread, so `emit` is called from it as well (as required),
          // while the flow producing the text is run in a fork by `runToChannel`
          unsupervised:
            val parser = adaptExceptions(format.underlying.parse(ChannelReader(data.runToChannel())))
            var failure: Throwable | Null = null
            try
              val records = parser.iterator()
              if adaptExceptions(records.hasNext) then
                val firstRecord = adaptExceptions(records.next())
                // the rest of the records come off the same iterator, pulled as the consumer asks for them
                val rest = Flow.usingEmit[ApacheCSVRecord]: emitRow =>
                  while adaptExceptions(records.hasNext) do emitRow(adaptExceptions(records.next()))
                emit((rowOf(firstRecord), rest.map(rowOf)))
            catch
              case e: Throwable =>
                failure = e
                throw e
            finally closeSuppressing(parser, failure)
            end try
  end splitFirstRecord

  private[csv] final class RawCsvFormat(private[csv] val underlying: ApacheCSVFormat)

  @publicInBinary
  private[csv] object RawCsvFormat:

    /** Applies the settings to a newly created [[ApacheCSVBuilder]], which validates them as the format is constructed. Adapts apache
      * settings to be compatible with ox
      * @throws scala.IllegalArgumentException
      *   if validation fails
      */
    def fromSettingsValidated(settings: Builder.Settings): RawCsvFormat =
      val b = ApacheCSVBuilder.create()
      b.setCommentMarker(settings.commentMarker.map(Character.valueOf).orNull)
      b.setDelimiter(settings.delimiter)
      b.setEscape(settings.escape.map(Character.valueOf).orNull)
      b.setIgnoreEmptyLines(settings.ignoreEmptyLines)
      b.setIgnoreSurroundingSpaces(settings.ignoreSurroundingSpaces)
      b.setLenientEof(settings.lenientEof)
      b.setNullString(settings.nullString.orNull)
      b.setQuote(settings.quote.map(Character.valueOf).orNull)
      b.setQuoteMode(settings.quoteMode.map(_.toApache).orNull)
      b.setRecordSeparator(settings.recordSeparator)
      b.setTrailingData(settings.trailingData)
      b.setTrailingDelimiter(settings.trailingDelimiter)
      b.setTrim(settings.trim)

      RawCsvFormat(overrideSettingsForCompatibility(b).get)
    end fromSettingsValidated

    /** Brings every Apache setting that is not part of our contract to a fixed value.
      *
      * Header handling is relaxed so that the parser never consumes, validates or rejects the first record: every record reaches us
      * untouched and [[HeaderMode]] alone decides what the first one is.
      *
      * The remaining settings are ones we do not expose at all pinning them keeps them in order to have consistent `equals`/`hashCode`.
      */
    private def overrideSettingsForCompatibility(apacheBuilder: ApacheCSVBuilder): ApacheCSVBuilder =
      apacheBuilder
        .setHeader((null: Array[String])*) // ok - header is represented as CSVHeader
        .setSkipHeaderRecord(false) // ok - we expose it always, user may decide to drop or not
        .setDuplicateHeaderMode(
          DuplicateHeaderMode.ALLOW_ALL
        ) // ok predefined formats always have allow all, and this only is taken into account when setHeader was called
        .setAllowMissingColumnNames(
          true
        ) // ok predefined formats always have allow all, and this only is taken into account when setHeader was called
        .setHeaderComments(null.asInstanceOf[Array[String]]*) // todo - ok, we can just add an CommentRecord before any row
        .setIgnoreHeaderCase(false) // access only //todo ok
        .setAutoFlush(false) // not needed
        .setMaxRows(0) // not needed - flows is lazy so user can take(maxRows)
  end RawCsvFormat

  // factors influencing output shape/type
  // HeaderMode.Force (introduced by us) - forces first line as header //todo influencing output shape, true = no header in output, only data
  // HeaderMode.TryParseAsData (introduced by us) - optional header //todo influencing output shape, true = no header in output, only data
  // HeaderMode.matching (introduced by us) - optional header //todo influencing output shape, true = no header in output, only data
end Format
