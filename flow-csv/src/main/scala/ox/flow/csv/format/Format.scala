package ox.flow.csv.format

import org.apache.commons.csv.CSVFormat.Builder as ApacheCSVBuilder
import org.apache.commons.csv.{DuplicateHeaderMode, CSVException as ApacheCSVException, CSVFormat as ApacheCSVFormat, CSVRecord as ApacheCSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.csv.{CsvFlow, FullCsvFlow, Comment, CommentedHeader, Header, HeaderLike, HeadedFullCsvFlow, HeadedOptCsvFlow, HeadedCsvFlow}
import ox.flow.csv.codec.{CsvRowDecoder, CsvRowEncoder, NullT, RaggedArray}
import ox.flow.csv.codec.internal.{DerivedRowDecoder, DerivedRowEncoder}
import ox.flow.csv.format.internal.macros
import ox.flow.csv.internal.ChannelReader
import ox.flow.csv.CsvException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.{Flow, FlowEmit}
import ox.unsupervised
import ox.{Ox, releaseAfterScope}
import ox.flow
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
    trait Impl[D](headed: HeadedPrinter[D], headless: HeadlessPrinter[D]) extends PrinterFormat[[d] =>> HeadedCsvFlow[d, d] | DataOnlyCsvFlow[d], D]:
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
    extends PrinterFormat[HeadlessCsvFlow, D]:
  def writeCsv(x: HeadlessCsvFlow[D]): Flow[String] = Format.printRows(format, x)
end HeadlessCsvPrinter

/** Writes the column names, then the records.
  *
  * The names are written as a record like any other, which is what the backend does with a header: it has no header concept,
  * so a first `printRecord` and a header are the same bytes. Nothing here configures one.
  */
final class HeadedCsvPrinter[D <: IArray[String | NullT]](format: Format.RawCsvFormat)
    extends PrinterFormat[[d] =>> HeadedCsvFlow[d, d], D]:
  def writeCsv(x: HeadedCsvFlow[D, D]): Flow[String] =
    Format.printRows(format, x.data.prepend(Flow.fromValues(x.header)))
end HeadedCsvPrinter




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


  /** Same as [[parseCsv]] but line separators are filled by format at end of each element of input flow
   *
   * When run, any failure fails stream with one of following exceptions:
   *
   * @throws CsvException.ParserException.DecodingException.RowDecodeException
   *   if a raw row wasn't possible to represent as `T`
   * @throws CsvException.ParserException.MalformedCsvException
   *   if the text is not well-formed CSV
   * @throws CsvException.ParserException.DecodingException.HeaderDecodeException
   *   if the header cannot be read
   * @throws java.io.IOException
   *   if reading the text fails
   * */
  def parseCsvLines(data: Flow[String]): Repr

end ParserFormat

sealed trait PrinterFormat[-Repr]:
  /**Writes data as raw CSV string, line separators are included in result
   * */
  def writeCsv(data: Repr): Flow[String]


object Format:

  /** Standard CSV format (RFC 4180 + ignoreEmptyLines).
    *   - Optional header, data is prioritized
    *   - Empty lines ignored silently
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Default]], the seed carrying these settings, to start a custom dialect from
    */
  object Default:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, RaggedArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, RaggedArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](DefaultApache, Builder.Default)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](DefaultApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](DefaultApache, Builder.Default)
  end Default



  /** Standard CSV format with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Data exceeding [[T]] length is ignored
    *   - Ragged rows fail at runtime
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.DefaultStrict]], the seed carrying these settings, to start a custom dialect from
    */
  object DefaultStrict:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](DefaultApache, Builder.DefaultStrict)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](DefaultApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](DefaultApache, Builder.DefaultStrict)
  end DefaultStrict



  /** RFC 4180 compliant CSV format.
    *   - Optional header
    *   - Ragged rows allowed - requires capability to handle missing data for all [[T]] fields except first one (enforced at compiletime)
    *   - Empty lines are interpreted as legitimate ragged row with value of first column being empty string
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180]], the seed carrying these settings, to start a custom dialect from
    */
  object Rfc4180:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, RaggedArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, RaggedArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](Rfc4180Apache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180)
  end Rfc4180



  /** RFC 4180 with strict parsing - no empty column fallback for non-string columns, throws on ragged rows.
    *   - Optional header
    *   - Ragged rows fail at runtime (missing column on any field type, including String)
    *   - Empty cells on non-String fields fail at runtime
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180Strict]], the seed carrying these settings, to start a custom dialect from
    */
  object Rfc4180Strict:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180Strict)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](Rfc4180Apache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, IArray[String], IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, IArray[String], IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180Strict)
  end Rfc4180Strict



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
  object Excel:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, RaggedArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, RaggedArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]](ExcelApache, Builder.Excel)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](ExcelApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]](ExcelApache, Builder.Excel)
  end Excel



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
  object ExcelStrict:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]](ExcelApache, Builder.ExcelStrict)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](ExcelApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, IArray[String], IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, IArray[String], IArray[String], HeaderModeSetting[HeaderMode.DataOrElseHeader]](ExcelApache, Builder.ExcelStrict)
  end ExcelStrict



  /** Tab-delimited format (TDF).
    *   - Optional header
    *   - Empty lines ignored
    *   - Ignores surrounding spaces
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Tdf]], the seed carrying these settings, to start a custom dialect from
    */
  object Tdf:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, RaggedArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, RaggedArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](TdfApache, Builder.Tdf)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](TdfApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, RaggedArray[String], IArray[String], HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](TdfApache, Builder.Tdf)
  end Tdf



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
  object TdfStrict:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: ParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new ParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](TdfApache, Builder.TdfStrict)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
      new OptionalHeaderPrinter[Enc, IArray[String | NullT]](TdfApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: BothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] =
      new BothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](TdfApache, Builder.TdfStrict)
  end TdfStrict



  /** Informix UNLOAD format used by `UNLOAD TO file_name`.
    *   - No header assumed
    *   - Empty lines ignored
    *   - Delimiter: pipe (`|`), Escape: `\`, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnload]], the seed carrying these settings, to start a custom dialect from
    */
  object InformixUnload:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadApache, Builder.InformixUnload)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](InformixUnloadApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadApache, Builder.InformixUnload)
  end InformixUnload



  /** Informix CSV UNLOAD format (escaping disabled).
    *   - No header
    *   - Empty lines ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnloadCsv]], the seed carrying these settings, to start a custom dialect from
    */
  object InformixUnloadCsv:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadCsvApache, Builder.InformixUnloadCsv)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](InformixUnloadCsvApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String], IArray[String], IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](InformixUnloadCsvApache, Builder.InformixUnloadCsv)
  end InformixUnloadCsv



  /** MongoDB CSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: comma, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbCsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MongoDbCsv[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
    new OptionalHeaderPrinter[Enc, IArray[String | NullT]](MongoDbCsvApache, rowEncoder)

  /** MongoDB TSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: tab, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbTsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MongoDbTsv[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[HeadedOptCsvFlow[Enc]] =
    new OptionalHeaderPrinter[Enc, IArray[String | NullT]](MongoDbTsvApache, rowEncoder)

  /** MySQL format used by `SELECT INTO OUTFILE` and `LOAD DATA INFILE`.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.MySql]], the seed carrying these settings, to start a custom dialect from
    */
  object MySql:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](MySqlApache, Builder.MySql)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](MySqlApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](MySqlApache, Builder.MySql)
  end MySql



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
  object Oracle:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](OracleApache, Builder.Oracle)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](OracleApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](OracleApache, Builder.Oracle)
  end Oracle



  /** Default PostgreSQL CSV format used by the COPY operation.
    *   - No header
    *   - Null String: "" - [[T]] codecs need to be able to handle nulls
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlCsv]], the seed carrying these settings, to start a custom dialect from
    */
  object PostgreSqlCsv:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlCsvApache, Builder.PostgreSqlCsv)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](PostgreSqlCsvApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlCsvApache, Builder.PostgreSqlCsv)
  end PostgreSqlCsv



  /** PostgreSQL text format used by the COPY operation.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlText]], the seed carrying these settings, to start a custom dialect from
    */
  object PostgreSqlText:
    /** Parses only: asks for a decoder and no encoder, so a dialect can be read without a way to write it. */
    def parser[Dec]: NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderParserOf[Dec, IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlTextApache, Builder.PostgreSqlText)

    /** Prints only: asks for an encoder and no decoder. */
    inline def printer[Enc](using rowEncoder: CsvRowEncoder[Enc, IArray[String | NullT]]): PrinterFormat[CsvFlow[Enc]] =
      new NoHeaderPrinter[Enc, IArray[String | NullT]](PostgreSqlTextApache, rowEncoder)

    /** Both halves over one type, so the printer is handed the same `T` the parse yields. */
    def both[Dec]: NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]] =
      new NoHeaderBothOf[Dec, IArray[String | NullT], IArray[String | NullT], HasNullString & HeaderModeSetting[HeaderMode.ForceData]](PostgreSqlTextApache, Builder.PostgreSqlText)
  end PostgreSqlText




  /** The parse half of a dialect, waiting for the decoder to say what it answers with.
    *
    * Two stages, because a type parameter list is all or nothing: a caller names `Dec` and `E` is read from whichever decoder is
    * found, which one list could not do - naming `Dec` there would force `E` to be written too. The dialect's own facts are the
    * class's parameters, so the second stage adds nothing but the summon.
    */
  final class ParserOf[Dec, DecIn, S](format: RawCsvFormat, builder: Builder[S]):
    inline def apply[E]()(using rowDecoder: CsvRowDecoder[DecIn, E, Dec]): ParserFormat[HeadedOptCsvFlow[Either[E, Dec]]] =
      Format.optionalHeaderParser[E, Dec, DecIn, S](format, builder, rowDecoder)

  final class NoHeaderParserOf[Dec, DecIn, S](format: RawCsvFormat, builder: Builder[S]):
    inline def apply[E]()(using rowDecoder: CsvRowDecoder[DecIn, E, Dec]): ParserFormat[CsvFlow[Either[E, Dec]]] =
      Format.noHeaderParser[E, Dec, DecIn, S](format, builder, rowDecoder)

  /** Both halves, `E` read from the decoder as for [[ParserOf]] while the printer takes the plain `Dec`. */
  final class BothOf[Dec, DecIn, EncOut <: IArray[String | NullT], S](format: RawCsvFormat, builder: Builder[S]):
    inline def apply[E]()(using
        rowDecoder: CsvRowDecoder[DecIn, E, Dec],
        rowEncoder: CsvRowEncoder[Dec, EncOut]
    ): CsvFormatOf[HeadedOptCsvFlow, Either[E, Dec], Dec] =
      Format.optionalHeader[E, Dec, Dec, DecIn, EncOut, S](format, builder, rowDecoder, rowEncoder)

  final class NoHeaderBothOf[Dec, DecIn, EncOut <: IArray[String | NullT], S](format: RawCsvFormat, builder: Builder[S]):
    inline def apply[E]()(using
        rowDecoder: CsvRowDecoder[DecIn, E, Dec],
        rowEncoder: CsvRowEncoder[Dec, EncOut]
    ): CsvFormatOf[CsvFlow, Either[E, Dec], Dec] =
      Format.noHeader[E, Dec, Dec, DecIn, EncOut, S](format, builder, rowDecoder, rowEncoder)

  sealed trait Builder[S]:

    /** The dialect accumulated so far, as plain data. A DSL step copies this and widens `S`; the Apache format is materialised once, by
      * [[build]], since constructing it is what validates the settings.
      */
    @publicInBinary
    private[csv] def settings: Builder.Settings

  object Builder:

    /* The shapes parsing can yield. Each is lazy: nothing is read until the outer flow is run.
     *
     * The outer flow holds at most one element - the header, and the rows drawing from the same parse. It is empty when the source held no
     * record at all, so an empty file is the empty outer flow rather than a header-less element: absence of content and absence of a header
     * are different things and are told apart here. The rows are only valid while that element is being handled, see
     * [[ParserFormat.parseData]].
     *
     * Two axes. Comments widen: a [[Header]] is one member of the union a comment-reading shape holds, so a shape that never reads
     * comments is accepted wherever one that may is expected. Presence does not: `Header` is not an `Option`, so pushing a certain
     * header into a shape that allows none is a `map` to `Some` on the caller's side.
     */
    extension [S](self: Builder[S])
      /** Builds the format for `T` from the settings `S` carries.
        *
        * `S` decides both the stream shape and which typeclasses each field must provide:
        *   - [[NullString]] present: cells can arrive as `null`, so a [[ox.flow.csv.codec.NullFallback]] is required
        *   - [[HasMissingData]] present: trailing cells can be missing, so a [[ox.flow.csv.codec.MissingDataFallback]] is required
        *   - [[HeaderModeSetting]] present: the stream may carry a [[ox.flow.csv.Header]]
        *
        * `transparent` so the caller gets the precise format type back. The reduction needs `T` to be concrete, which it is at a call site;
        * the predefined formats instead call the shape-specific builders in [[Format]] directly, since they know their shape statically.
        *
        * The header mode decides which of these it is, and nothing else does - the aliases are in the body:
        *   - [[HeaderMode.ForceHeaderSized]] - `CsvFormat[HeadedCsvFlow, T]`, a header either side of the parse
        *   - [[HeaderMode.ForceData]] - [[Headerless]] both ways, no header to carry
        *   - [[HeaderMode.DataOrElseHeader]] - `CsvFormat[HeadedOptCsvFlow, T]`, the header is whatever the first record
        *     turned out to be
        *
        * A [[CommentMarker]] gives each its commented counterpart, where the header may carry the comments that preceded it and a
        * [[Comment]] may appear among the rows.
        *
        * A mode of one's own lands on whichever of the three its `Out` fits, so the list is the shapes rather than the modes.
        *
        * The two parameters differ for the header shapes: a parse that reads a header has started one, so it yields its result under
        * `(ox: Ox) ?=>` and the rows are a [[CFlow]] of that scope, while a print is handed data and takes the bare tuple. See
        * [[ParserFormat.parseCsv]] for what that means for the rows' lifetime.
        */
      transparent inline def build[E, Dec, Enc, DecIn, EncOut <: IArray[String | NullT]](using rowDecoder: CsvRowDecoder[DecIn, E, Dec], rowEncoder: CsvRowEncoder[Enc, EncOut]): Any = // builds a PrinterFormat, a ParserFormat, or both
        // the shapes `build` can reduce to: one per header mode, and a commented counterpart of each for a format that reads comments


        // building the Apache format is what validates the settings
        val format = RawCsvFormat.fromSettingsValidated(self.settings)
        // Classified by what the mode returns, not by which class it is, so a mode of one's own picks the shape too.
        //
        // Narrowest `Out` first, the order covariance would have resolved: `Header` and `T` are each below their union, so a mode
        // that commits to one shape is tried before one that leaves the choice open. `Out` is in fact invariant - see [[HeaderMode]] - so
        // the three are mutually exclusive, and `S` carrying no mode or several is rejected while the first of them is read.
        inline if macros.isNothing[S] then
          compiletime.error("Cannot build a format: the settings type is Nothing, so no header mode can be read from it.")
        else inline if macros.headerModeIsForcedHeader[S, Dec] then forcedHeader[E, Dec, Enc, DecIn, EncOut, S](format, self, rowDecoder, rowEncoder): CsvFormatOf[HeadedCsvFlow, Either[E, Dec], Enc]
        else inline if macros.headerModeIsForcedData[S, Dec] then noHeader[E, Dec, Enc, DecIn, EncOut, S](format, self, rowDecoder, rowEncoder): CsvFormatOf[CsvFlow, Either[E, Dec], Enc]
        else inline if macros.headerModeIsOptionalHeader[S, Dec] then optionalHeader[E, Dec, Enc, DecIn, EncOut, S](format, self, rowDecoder, rowEncoder): CsvFormatOf[HeadedOptCsvFlow, Either[E, Dec], Enc]
        else
          compiletime.error(
            "Cannot build a format: the header mode returns neither a Header, nor the row type, nor their union, so no stream shape fits it."
          )
    end extension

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
      def withRaggedRows: Builder[S & HasMissingData] = unsafeFromSettings[S & HasMissingData](self.settings)


      /** Chooses how the first record is read. The mode is a type - see [[HeaderMode]] - and carries no runtime setting of its own.
        *
        * Replaces rather than accumulates, as [[withSurplusMode]] does: every seed already names a mode, so the one `S` carries is
        * dropped and `H` put in its place, and the last call wins.
        */
      transparent inline def withHeaderMode[H[t] <: HeaderMode[t, ?]] =
        macros.withHeaderModeOf[S, H](self.settings)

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
    lazy val Default: Builder[HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val DefaultStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val Rfc4180: Builder[HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    lazy val Rfc4180Strict: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    /** Excel pads a row out to the sheet's width, so a surplus of empty cells is padding and is dropped, while one that holds a
      * value is data the target type has no room for and refuses the row. */
    lazy val Excel: Builder[HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val ExcelStrict: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val Tdf: Builder[HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val TdfStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val InformixUnload: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD))
    lazy val InformixUnloadCsv: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbCsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbCsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeaderSized]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbTsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbTsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeaderSized]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))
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

  /** Runs a [[HeaderMode]], keeping what it throws inside [[CsvException]].
    *
    * The mode is user-written, so what it throws is not this module's vocabulary. A [[CsvException]] it raises itself passes
    * through - it already says what went wrong in the terms the rest of the parse uses.
    */
  private def decodingHeader[T, Out <: T | Header](
      firstRowOf: HeaderMode[T, Out],
      cells: IArray[String | NullT],
      decodeRow: IArray[String | NullT] => T
  ): Out =
    try firstRowOf.decode(cells, decodeRow)
    catch
      case e: CsvException => throw e
      case NonFatal(e)     => throw CsvException.ParserException.DecodingException.HeaderDecodeException(e)

  private def adaptAndRethrow(e: Throwable): Nothing =
    e match
      case ChannelClosedException.Error(reason)                  => throw reason // unwrapping same as flow-json
      case u: java.io.UncheckedIOException if u.getCause != null =>
        adaptAndRethrow(u.getCause.nn) // because apache uses this to hide checked semantics of IOException
      case csv: ApacheCSVException => throw CsvException.ParserException.MalformedCsvException(csv.getMessage) // not to leak apache-specific types
      case other                   => throw other

  /** Runs the text through Apache's parser.
    *
    * The iterator is driven by hand rather than with `forEach`, so that `emit` runs outside the engine's frames: each engine call is then
    * the only thing a [[adaptExceptions]] catch can see, and a downstream failure propagates on its own without being mistaken for a
    * backend one.
    */
  /** Ends each element with `separator`, so that a flow of lines reads as a flow of records.
    *
    * A line that carries one already would otherwise gain a second, and so an empty record between every pair of rows, which the
    * formats that ignore empty lines would hide and the rest would fail on.
    */
  private def terminateLines(data: Flow[String], separator: String): Flow[String] =
    data.map(line => if line.endsWith(separator) then line else line + separator)

  private def parseRows(format: RawCsvFormat, data: Flow[String])(using BufferCapacity): Flow[ApacheCSVRecord] =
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

  /** `decoder`, reading records rather than cells, so that a row which cannot be read says which line it was.
    *
    * The decoder is handed cells and knows neither the line nor that it should report one; this is where both are known, so this
    * is where a failure is given its position. A decoder that answers with the failure rather than throwing it - see
    * [[ox.flow.csv.codec.CsvRowDecoder.attempting]] - has already made it a value by the time it arrives, so the value is filled
    * in too: otherwise a carried failure would report no line at all, which is the one thing it most needs to say.
    */
  private def perRecord[S >: IArray[String | NullT], R](decoder: CsvRowDecoder[S, R]): ApacheCSVRecord => R =
    perRecordOf(decoder.decodeRow)

  private def perRecordOf[R](decodeRow: IArray[String | NullT] => R): ApacheCSVRecord => R = record =>
    val cells = cellsOf(record)
    try
      decodeRow(cells) match
        // `at` answers a RowDecodeException, which is one of `R`'s own cases here: this branch is only reached where the decoder
        // answered with one, so the result it produces fits where the original did
        case e: RowDecodeException =>
          e.at(record.getRecordNumber, cells) match
            case placed: R @unchecked => placed
        case other => other
    catch case e: RowDecodeException => throw e.at(record.getRecordNumber, cells)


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

  private def printRows(format: RawCsvFormat, data: Flow[IArray[String | NullT]]): Flow[String] =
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

  private final class OptionalHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut],
      firstRowOf: HeaderMode[Out, Header | Out]
  ) extends ParserFormat[HeadedOptCsvFlow[Out]] with PrinterFormat[HeadedOptCsvFlow[In]]:

    /** No comment marker is wired into parsing yet, so the stream carries none and the rows are `T` alone.
      *
      * What the first record is comes from [[FirstRow]], which for this shape may answer either way. An empty source has no first record
      * and so no header: that is [[NoHeader]] with no rows, not a failure - a header is optional here.
      */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))


    def parseCsv(data: Flow[String]): HeadedOptCsvFlow[Out] = parseWith(data, perRecord(rowDecoder))


    /** The parse both forms share.
      *
      * The header is read through `rowDecoder` itself whichever form this is, since deciding whether the first record is data
      * means asking whether it decodes; only the rows after it go through `decoder`, so a header that fits nothing is a
      * [[Header]] rather than an element reporting a failure.
      */
    private def parseWith[R](data: Flow[String], decode: ApacheCSVRecord => R): HeadedOptCsvFlow[R] =
      ox.flow.csv.HeadedOptCsvFlow.wrap:
        splitFirstRecord(format, data) { firstRow =>
          decodingHeader(firstRowOf, firstRow, rowDecoder.decodeRow) match
            case h: Header => Some(h)
            case _         => None
        }.map: (header, rows) =>
          (header, rows.map(decode))

    /** Prints each element where its rows are live: the pair is only valid while the element carrying it is being handled, so the
      * records are pulled inside that element rather than the pair being taken out of it.
      */
    def writeCsv(data: HeadedOptCsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.HeadedOptCsvFlow.unsafeValue(data).runForeach: (header, rows) =>
            val headerRow =
              header.fold(Flow.empty[IArray[String | NullT]])(h => Flow.fromValues(IArray.from[String | NullT](h.names)))
            headerRow.concat(rows.map(rowEncoder.encodeRow)).runToEmit(emit)
      )
  end OptionalHeaderFormat

  /** A format that only prints: no decoder, and so no parse to ask for one. */
  private final class OptionalHeaderPrinter[In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      rowEncoder: CsvRowEncoder[In, EncOut]
  ) extends PrinterFormat[HeadedOptCsvFlow[In]]:
    def writeCsv(data: HeadedOptCsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.HeadedOptCsvFlow.unsafeValue(data).runForeach: (header, rows) =>
            val headerRow =
              header.fold(Flow.empty[IArray[String | NullT]])(h => Flow.fromValues(IArray.from[String | NullT](h.names)))
            headerRow.concat(rows.map(rowEncoder.encodeRow)).runToEmit(emit)
      )
  end OptionalHeaderPrinter

  /** Parses only: no encoder, and so no print to ask for one. */
  private final class OptionalHeaderParser[Out](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: IArray[String | NullT] => Out,
      firstRowOf: HeaderMode[Out, Header | Out]
  ) extends ParserFormat[HeadedOptCsvFlow[Out]]:
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))
    def parseCsv(data: Flow[String]): HeadedOptCsvFlow[Out] =
      ox.flow.csv.HeadedOptCsvFlow.wrap:
        splitFirstRecord(format, data) { firstRow =>
          decodingHeader(firstRowOf, firstRow, rowDecoder) match
            case h: Header => Some(h)
            case _         => None
        }.map: (header, rows) =>
          (header, rows.map(perRecordOf(rowDecoder)))
  end OptionalHeaderParser

  /** Parses only, for a format with no header. */
  private final class NoHeaderParser[Out](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: IArray[String | NullT] => Out
  ) extends ParserFormat[CsvFlow[Out]]:
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))
    def parseCsv(data: Flow[String]): CsvFlow[Out] =
      ox.flow.csv.CsvFlow(parseRows(format, data).map(perRecordOf(rowDecoder)))
  end NoHeaderParser

  /** Prints only, for a format with no header. */
  private final class NoHeaderPrinter[In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      rowEncoder: CsvRowEncoder[In, EncOut]
  ) extends PrinterFormat[CsvFlow[In]]:
    def writeCsv(data: CsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.CsvFlow.unsafeValue(data).runForeach((_, rows) => rows.map(rowEncoder.encodeRow).runToEmit(emit))
      )
  end NoHeaderPrinter

  /** Splits the first record off, so the header can be a value while the rows stay a description.
    *
    * One parse, one scope, one iterator: the parser is opened here, the first record pulled from it by hand, and the remaining ones handed
    * on as a flow that pulls from the same iterator. Nothing crosses a second channel - `parseRows` is not involved, since re-pulling what
    * the iterator already yields would mean another fork and another scope.
    *
    * The parse belongs to the caller's scope, not one opened and closed around an emit: the fork producing the text is the caller's, and
    * the parser is closed when that scope ends. The rows are therefore valid for as long as that scope lives. They cannot outlive it -
    * running them afterwards finds the parser closed and the fork joined.
    *
    * `headerOf` decides what the first record is: `Some` consumes it as the header, `None` leaves it as the first data row. On an empty
    * source there is no first record, and the result is `None` with no rows.
    */
  private def splitFirstRecord(format: RawCsvFormat, data: Flow[String])(
      headerOf: IArray[String | NullT] => Option[Header]
  )(using BufferCapacity): Flow[(Option[Header], Flow[ApacheCSVRecord])] =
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
            // the rest of the records come off the same iterator, pulled as the consumer asks for them. They stay records rather
            // than cells so that a row which cannot be read can say which line it was.
            val rest = Flow.usingEmit[ApacheCSVRecord]: emitRow =>
              while adaptExceptions(records.hasNext) do emitRow(adaptExceptions(records.next()))
            headerOf(cellsOf(firstRecord)) match
              case header @ Some(_) => emit((header, rest))
              case None             => emit((None, rest.prepend(Flow.fromValues(firstRecord))))
        catch
          case e: Throwable =>
            failure = e
            throw e
        finally closeSuppressing(parser, failure)
        end try
  end splitFirstRecord

  private final class NoHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut]
  ) extends ParserFormat[CsvFlow[Out]]
      with PrinterFormat[CsvFlow[In]]:

    /** No header, so nothing has to be read before the rows: this is a description, needing no scope of its own. */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))


    def parseCsv(data: Flow[String]): CsvFlow[Out] = parseWith(data, perRecord(rowDecoder))


    private def parseWith[R](data: Flow[String], decode: ApacheCSVRecord => R): CsvFlow[R] =
      ox.flow.csv.CsvFlow(parseRows(format, data).map(decode))

    def writeCsv(data: CsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.CsvFlow.unsafeValue(data).runForeach((_, rows) => rows.map(rowEncoder.encodeRow).runToEmit(emit))
      )
  end NoHeaderFormat

  /** The first record is always the header, never data - unlike [[OptionalHeaderFormat]], which tries to parse it first. */
  private final class ForcedHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut],
      firstRowOf: HeaderMode[Out, Header]
  ) extends ParserFormat[HeadedCsvFlow[Out]] with PrinterFormat[HeadedCsvFlow[In]]:

    /** The first record is the header, always - it is never tried as data first. A header is in the result type, so there is no shape
      * this can return without one.
      *
      * An empty source is an empty flow, not a failure: with no record there is nothing to carry a header beside, which is the same
      * answer every other shape gives. A record that is present but cannot be read as a header is a different thing, and surfaces
      * as a [[CsvException.ParserException.DecodingException.HeaderDecodeException]] from the mode that refused it.
      */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))


    def parseCsv(data: Flow[String]): HeadedCsvFlow[Out] = parseWith(data, perRecord(rowDecoder))

    /** The first record is read as a header whatever it holds, so nothing about it is carried among the rows: only the rows after
      * it can be a [[RowDecodeException]].
      */

    private def parseWith[R](data: Flow[String], decode: ApacheCSVRecord => R): HeadedCsvFlow[R] =
      ox.flow.csv.HeadedCsvFlow.wrap:
        splitFirstRecord(format, data) { firstRow =>
          Some(decodingHeader(firstRowOf, firstRow, rowDecoder.decodeRow))
        }.map: (header, rows) =>
          val present = header match
            case s: Some[Header] => s
            case None            => throw IllegalStateException("the first-record callback of a forced-header format answered None")
          (present, rows.map(decode))

    /** The header is in the type, so there is none to fall back on: a stream without one cannot be handed here at all. As for the
      * optional-header shape, each element's rows are pulled where they are live.
      */
    def writeCsv(data: HeadedCsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.HeadedCsvFlow.unsafeValue(data).runForeach: (header, rows) =>
            Flow
              .fromValues(IArray.from[String | NullT](header.value.names))
              .concat(rows.map(rowEncoder.encodeRow))
              .runToEmit(emit)
      )
  end ForcedHeaderFormat

  @publicInBinary
  private[csv] def optionalHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut],
      firstRowOf: HeaderMode[Out, Header | Out]
  ): CsvFormatOf[HeadedOptCsvFlow, Out, In] =
    new OptionalHeaderFormat[Out, In, EncOut](format, settings, rowDecoder, rowEncoder, firstRowOf)

  @publicInBinary
  private[csv] def noHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut]
  ): CsvFormatOf[CsvFlow, Out, In] =
    new NoHeaderFormat[Out, In, EncOut](format, settings, rowDecoder, rowEncoder)

  @publicInBinary
  private[csv] def forcedHeaderFormat[Out, In, EncOut <: IArray[String | NullT]](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[IArray[String | NullT], Out],
      rowEncoder: CsvRowEncoder[In, EncOut],
      firstRowOf: HeaderMode[Out, Header]
  ): CsvFormatOf[HeadedCsvFlow, Out, In] =
    new ForcedHeaderFormat[Out, In, EncOut](format, settings, rowDecoder, rowEncoder, firstRowOf)

  @publicInBinary
  private[csv] def optionalHeaderParserFormat[Out](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: IArray[String | NullT] => Out,
      firstRowOf: HeaderMode[Out, Header | Out]
  ): ParserFormat[HeadedOptCsvFlow[Out]] =
    new OptionalHeaderParser[Out](format, settings, rowDecoder, firstRowOf)

  @publicInBinary
  private[csv] def noHeaderParserFormat[Out](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: IArray[String | NullT] => Out
  ): ParserFormat[CsvFlow[Out]] =
    new NoHeaderParser[Out](format, settings, rowDecoder)















  /** Parses only, reading the header mode from `S` as the full shapes do. */
  private[csv] inline def optionalHeaderParser[E, Dec, DecIn, S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[DecIn, E, Dec]
  ): ParserFormat[HeadedOptCsvFlow[Either[E, Dec]]] =
    optionalHeaderParserFormat[Either[E, Dec]](
      format,
      builder.settings,
      rowDecoder.asInstanceOf[CsvRowDecoder[IArray[String | NullT], E, Dec]].decodeRow,
      macros.summonHeaderMode[S, Either[E, Dec], Header | Either[E, Dec]]
    )

  private[csv] inline def noHeaderParser[E, Dec, DecIn, S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[DecIn, E, Dec]
  ): ParserFormat[CsvFlow[Either[E, Dec]]] =
    noHeaderParserFormat[Either[E, Dec]](
      format,
      builder.settings,
      rowDecoder.asInstanceOf[CsvRowDecoder[IArray[String | NullT], E, Dec]].decodeRow
    )

  private[csv] inline def optionalHeader[E, Dec, In, DecIn, EncOut <: IArray[String | NullT], S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[DecIn, E, Dec],
      rowEncoder: CsvRowEncoder[In, EncOut]
  ): CsvFormatOf[HeadedOptCsvFlow, Either[E, Dec], In] =
    optionalHeaderFormat[Either[E, Dec], In, EncOut](
      format,
      builder.settings,
      rowDecoder.asInstanceOf[CsvRowDecoder[IArray[String | NullT], E, Dec]],
      rowEncoder,
      macros.summonHeaderMode[S, Either[E, Dec], Header | Either[E, Dec]]
    )
  end optionalHeader

  private[csv] inline def noHeader[E, Dec, In, DecIn, EncOut <: IArray[String | NullT], S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[DecIn, E, Dec],
      rowEncoder: CsvRowEncoder[In, EncOut]
  ): CsvFormatOf[CsvFlow, Either[E, Dec], In] =
    noHeaderFormat[Either[E, Dec], In, EncOut](format, builder.settings, rowDecoder.asInstanceOf[CsvRowDecoder[IArray[String | NullT], E, Dec]], rowEncoder)
  end noHeader

  private[csv] inline def forcedHeader[E, Dec, In, DecIn, EncOut <: IArray[String | NullT], S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[DecIn, E, Dec],
      rowEncoder: CsvRowEncoder[In, EncOut]
  ): CsvFormatOf[HeadedCsvFlow, Either[E, Dec], In] =
    forcedHeaderFormat[Either[E, Dec], In, EncOut](
      format,
      builder.settings,
      rowDecoder.asInstanceOf[CsvRowDecoder[IArray[String | NullT], E, Dec]],
      rowEncoder,
      macros.summonHeaderMode[S, Either[E, Dec], Header]
    )
  end forcedHeader

  /** [[ApacheCSVFormat]] wrapper not to expose it to user code (even inlined)
    */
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
        .setHeader(null.asInstanceOf[Array[String]]*) // ok - header is represented as CSVHeader
        .setSkipHeaderRecord(false) // ok - we use our HeaderMode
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
