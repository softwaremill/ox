package ox.flow.csv.format

import org.apache.commons.csv.CSVFormat.Builder as ApacheCSVBuilder
import org.apache.commons.csv.{DuplicateHeaderMode, CSVException as ApacheCSVException, CSVFormat as ApacheCSVFormat, CSVRecord as ApacheCSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.Flow
import ox.flow.csv.CsvException
import ox.flow.csv.CsvRecord.{Comment, HeaderRecord}
import ox.flow.csv.codec.internal.{CsvRowDecoder, CsvRowEncoder}
import ox.flow.csv.format.internal.macros
import ox.flow.csv.internal.ChannelReader
import ox.unsupervised

import java.io.StringWriter
import scala.annotation.publicInBinary
import scala.deriving.Mirror.ProductOf
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

type Format[Repr] = ParserFormat[Repr] & PrinterFormat[Repr]

sealed trait ParserFormat[+Repr]:
  /** Parses `data` into this format's representation.
    *
    * @throws FieldDecodeException if a [[CsvDecoder.decode]] throws
    * @throws FormatViolationException if data dont comply with [[ParserFormat]]
    * @throws MalformedCsvException if the text is not well-formed CSV
    * @throws java.io.IOException if reading the text fails
    */
  def parseData(data: Flow[String]): Repr

sealed trait PrinterFormat[-Repr]:
  def writeData(data: Repr): Flow[String]

object Format:

  type DefaultBuilder = HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Standard CSV format (RFC 4180 + ignoreEmptyLines).
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def Default[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & DefaultBuilder =
    Format.optionalHeader[T, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]](DefaultApache, Builder.Default)

  type DefaultStrictBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Standard CSV format with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Ragged rows fail at runtime, as for [[Rfc4180Strict]]
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def DefaultStrict[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & DefaultStrictBuilder =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]](
      DefaultApache,
      Builder.DefaultStrict
    )

  type Rfc4180Builder = HasBuilder[HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** RFC 4180 compliant CSV format.
    *   - Optional header
    *   - Ragged rows allowed - requires capability to handle missing data for all [[T]] fields except first one (enforced at compiletime)
    *   - Empty lines are interpreted as legitimate ragged row with value of first column being empty string
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def Rfc4180[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & Rfc4180Builder =
    Format.optionalHeader[T, HeaderModeSetting[HeaderMode.TryParseAsData]](Rfc4180Apache, Builder.Rfc4180)

  type Rfc4180StrictBuilder = HasBuilder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** RFC 4180 with strict parsing - no empty column fallback for non-string columns, throws on ragged rows.
    *   - Optional header
    *   - Ragged rows fail at runtime (missing column on any field type, including String)
    *   - Empty cells on non-String fields fail at runtime
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def Rfc4180Strict[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & Rfc4180StrictBuilder =
    Format.optionalHeader[T, DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]](Rfc4180Apache, Builder.Rfc4180Strict)

  type ExcelBuilder = HasBuilder[HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Microsoft Excel CSV format with null handling for empty cells.
    *   - Optional header
    *   - Allows missing column names, trailing data, lenient EOF
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def Excel[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & ExcelBuilder =
    Format.optionalHeader[T, HeaderModeSetting[HeaderMode.TryParseAsData]](ExcelApache, Builder.Excel)

  type ExcelStrictBuilder = HasBuilder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Microsoft Excel CSV format with strict parsing - no empty column fallback for non-string columns, ParsingException is thrown when
    * empty string is encountered for non-string column.
    *   - Optional header
    *   - Empty cells on non-String fields will fail at runtime
    *   - Ragged rows fail at runtime rather than being filled, as for [[Rfc4180Strict]]. Excel's own export can be ragged - it drops a
    *     last column that is empty throughout a 16-row block - so this is the stricter reading of that output, not a property of it
    *   - Allows missing column names, trailing data, lenient EOF
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    */
  inline def ExcelStrict[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & ExcelStrictBuilder =
    Format.optionalHeader[T, DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]](ExcelApache, Builder.ExcelStrict)

  type TdfBuilder = HasBuilder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Tab-delimited format (TDF).
    *   - Optional header
    *   - Empty lines ignored
    *   - Ignores surrounding spaces
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    */
  inline def Tdf[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & TdfBuilder =
    Format.optionalHeader[T, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]](TdfApache, Builder.Tdf)

  type TdfStrictBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]]

  /** Tab-delimited format (TDF) with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored
    *   - Ragged rows fail at runtime, as for [[Rfc4180Strict]]
    *   - Ignores surrounding spaces
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    */
  inline def TdfStrict[T](using mir: ProductOf[T]): Format[Flow[HeaderRecord | T]] & TdfStrictBuilder =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]](
      TdfApache,
      Builder.TdfStrict
    )

  type InformixUnloadBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines]

  /** Informix UNLOAD format used by `UNLOAD TO file_name`.
    *   - No header assumed
    *   - Empty lines ignored
    *   - Delimiter: pipe (`|`), Escape: `\`, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    */
  inline def InformixUnload[T](using mir: ProductOf[T]): Format[Flow[T]] & InformixUnloadBuilder =
    Format.noHeader[T, DisallowRaggedRows & IgnoreEmptyLines](InformixUnloadApache, Builder.InformixUnload)

  type InformixUnloadCsvBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines]

  /** Informix CSV UNLOAD format (escaping disabled).
    *   - No header
    *   - Empty lines ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    */
  inline def InformixUnloadCsv[T](using mir: ProductOf[T]): Format[Flow[T]] & InformixUnloadCsvBuilder =
    Format.noHeader[T, DisallowRaggedRows & IgnoreEmptyLines](InformixUnloadCsvApache, Builder.InformixUnloadCsv)

  type MongoDbCsvBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]]

  /** MongoDB CSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Header always expected/required
    *   - Empty lines ignored
    *   - Delimiter: comma, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    */
  inline def MongoDbCsv[T](using mir: ProductOf[T]): PrinterFormat[(HeaderRecord, Flow[T])] & MongoDbCsvBuilder =
    Format.forcedHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]](MongoDbCsvApache, Builder.MongoDbCsv)

  type MongoDbTsvBuilder = HasBuilder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]]

  /** MongoDB TSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Header always expected/required
    *   - Empty lines ignored
    *   - Delimiter: tab, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    */
  inline def MongoDbTsv[T](using mir: ProductOf[T]): PrinterFormat[(HeaderRecord, Flow[T])] & MongoDbTsvBuilder =
    Format.forcedHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]](MongoDbTsvApache, Builder.MongoDbTsv)

  type MySqlBuilder = HasBuilder[DisallowRaggedRows & NullString["\\N"]]

  /** MySQL format used by `SELECT INTO OUTFILE` and `LOAD DATA INFILE`.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    */
  inline def MySql[T](using mir: ProductOf[T]): Format[Flow[T]] & MySqlBuilder =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"]](MySqlApache, Builder.MySql)

  type OracleBuilder = HasBuilder[DisallowRaggedRows & NullString["\\N"]]

  /** Oracle SQL*Loader format.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: comma, Escape: `\`, Quote: `"`, Trims values, Record separator: system line separator
    *   - Quote mode: minimal, values double quoted only where needed
    *   - Ragged rows disallowed
    */
  inline def Oracle[T](using mir: ProductOf[T]): Format[Flow[T]] & OracleBuilder =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"]](OracleApache, Builder.Oracle)

  type PostgreSqlCsvBuilder = HasBuilder[DisallowRaggedRows & NullString[""]]

  /** Default PostgreSQL CSV format used by the COPY operation.
    *   - No header
    *   - Null String: "" - [[T]] codecs need to be able to handle nulls
    *   - Ragged rows disallowed
    */
  inline def PostgreSqlCsv[T](using mir: ProductOf[T]): Format[Flow[T]] & PostgreSqlCsvBuilder =
    Format.noHeader[T, DisallowRaggedRows & NullString[""]](PostgreSqlCsvApache, Builder.PostgreSqlCsv)

  type PostgreSqlTextBuilder = HasBuilder[DisallowRaggedRows & NullString["\\N"]]

  /** PostgreSQL text format used by the COPY operation.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    */
  inline def PostgreSqlText[T](using mir: ProductOf[T]): Format[Flow[T]] & PostgreSqlTextBuilder =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"]](PostgreSqlTextApache, Builder.PostgreSqlText)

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

    /** It can be [[Flow.empty]] or contain arbitrary number of [[T]]
     * @note This format forces parsing first row as [[T]]
     * */
    private type Headerless[T] = Flow[T]

    /** It can be [[Flow.empty]] or contain following elements in order:
     * - exactly one [[Header]]
     * - zero or more [[T]]
     * - 
     * @note This format forces parsing first row as [[Header]]
     * */
    private type Headed[T] = Flow[(Header, Flow[T])]

    /** It can be [[Flow.empty]] or contain following elements in order:
     * - exactly one [[Header]] or [[NoHeader]]
     * - zero or more [[T]]
     *
     * @note [[ParserFormat.parseData]] and [[parseCsv]] will never produce [[Flow[NoHeader,Flow.empty]]], [[Flow.empty]] will be produced instead
     * */
    private type MaybeHeaded[T] = Flow[(Header | NoHeader, Flow[T])]

    /** As [[Headerless]], where zero or more [[Comment]] can be placed before each [[T]] and at end of stream.
     * @note This format forces parsing first row (after comments) as [[T]]
     * */
    private type HeaderlessCommented[T] = Flow[T | Comment]

    /** It can be [[Flow.empty]] or contain following elements in order:
     * - exactly one [[Header]] or [[CommentedHeader]]
     * - zero or more [[T]] preceded by zero or more [[Comment]]
     * - zero or more [[Comment]] before end
     * 
     * note: This format forces interpreting first row as [[Header]] if no [[Comment]] encountered or [[CommentedHeader]] otherwise
     * */
    private type HeadedCommented[T] = Flow[(Header | CommentedHeader, Flow[T | Comment])]

    /** It can be [[Flow.empty]] or contain following elements in order:
     * - optionally a [[Header]] or [[CommentedHeader]], with [[NoHeader]] encoding absence
     * - zero or more comments for each [[T]]
     * - zero or more [[T]]
     * - zero or more trailing comments
     *   @note [[ParserFormat.parseData]] and [[parseCsv]] will never produce [[Flow[NoHeader,Flow.empty]]], [[Flow.empty]] will be produced instead
     */
    private type MaybeHeadedCommented[T] = Flow[(Header | CommentedHeader | NoHeader, Flow[T | Comment])]

    extension [S](self: Builder[S])
      /** Builds the format for `T` from the settings `S` carries.
        *
        * `S` decides both the stream shape and which typeclasses each field must provide:
        *   - [[NullString]] present: cells can arrive as `null`, so a [[ox.flow.csv.codec.NullFallback]] is required
        *   - [[DisallowRaggedRows]] absent: trailing cells can be missing, so a [[ox.flow.csv.codec.MissingDataFallback]] is required
        *   - [[HeaderModeSetting]] present: the stream may carry a [[ox.flow.csv.CsvRecord.HeaderRecord]]
        *
        * `transparent` so the caller gets the precise format type back. The reduction needs `T` to be concrete, which it is at a call site;
        * the predefined formats instead call the shape-specific builders in [[Format]] directly, since they know their shape statically.
        */
      transparent inline def build[T](using mir: ProductOf[T]): Any = // builds PrinterFormat or ParserFormat or Both with HasBuilder
        // building the Apache format is what validates the settings
        val format = RawCsvFormat.fromSettingsValidated(self.settings)
        inline if macros.isSubtypeOf[S, HeaderModeSetting[HeaderMode.Force]] then forcedHeader[T, S](format, self)
        else inline if macros.isSubtypeOf[S, HeaderModeSetting[?]] then optionalHeader[T, S](format, self)
        else noHeader[T, S](format, self)
    end extension

    /** A [[Builder]] per predefined dialect, to start a custom format from.
      *
      * Unlike [[Format]], these carry only settings: nothing is validated until [[build]] is called, so a dialect can be adjusted through
      * states its own settings would reject on their own.
      */
    //format: off
    lazy val Default: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT, HeaderMode.TryParseAsData))
    lazy val DefaultStrict: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT, HeaderMode.TryParseAsData))
    lazy val Rfc4180: Builder[HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180, HeaderMode.TryParseAsData))
    lazy val Rfc4180Strict: Builder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180, HeaderMode.TryParseAsData))
    lazy val Excel: Builder[HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL, HeaderMode.TryParseAsData))
    lazy val ExcelStrict: Builder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL, HeaderMode.TryParseAsData))
    lazy val Tdf: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF, HeaderMode.TryParseAsData))
    lazy val TdfStrict: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.TryParseAsData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF, HeaderMode.TryParseAsData))
    lazy val InformixUnload: Builder[DisallowRaggedRows & IgnoreEmptyLines] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD, HeaderMode.TryParseAsData))
    lazy val InformixUnloadCsv: Builder[DisallowRaggedRows & IgnoreEmptyLines] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD_CSV, HeaderMode.TryParseAsData))
    lazy val MongoDbCsv: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV, HeaderMode.TryParseAsData))
    lazy val MongoDbTsv: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.Force]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV, HeaderMode.TryParseAsData))
    lazy val MySql: Builder[DisallowRaggedRows & NullString["\\N"]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MYSQL, HeaderMode.TryParseAsData))
    lazy val Oracle: Builder[DisallowRaggedRows & NullString["\\N"]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.ORACLE, HeaderMode.TryParseAsData))
    lazy val PostgreSqlCsv: Builder[DisallowRaggedRows & NullString[""]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_CSV, HeaderMode.TryParseAsData))
    lazy val PostgreSqlText: Builder[DisallowRaggedRows & NullString["\\N"]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_TEXT, HeaderMode.TryParseAsData))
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
        headerMode: HeaderMode,
        commentMarker: Option[Char],
        delimiter: String,
        escape: Option[Char],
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
      def fromApache(format: ApacheCSVFormat, headerMode: HeaderMode): Settings =
        Settings(
          headerMode = headerMode,
          commentMarker = Option(format.getCommentMarker).map(_.charValue),
          delimiter = format.getDelimiterString,
          escape = Option(format.getEscapeCharacter).map(_.charValue),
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
  @publicInBinary private[csv] lazy val MongoDbCsvApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.MongoDbCsv.settings)
  @publicInBinary private[csv] lazy val MongoDbTsvApache: RawCsvFormat = RawCsvFormat.fromSettingsValidated(Builder.MongoDbTsv.settings)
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
      case csv: ApacheCSVException                               => throw CsvException.MalformedCsvException(csv.getMessage) //not to leak apache-specific types
      case other                                                 => throw other

  /** Runs the text through Apache's parser.
    *
    * The iterator is driven by hand rather than with `forEach`, so that `emit` runs outside the engine's frames: each engine call is then
    * the only thing a [[adaptExceptions]] catch can see, and a downstream failure propagates on its own without being mistaken for a backend one.
    */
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
  private def cellsOf(record: ApacheCSVRecord): IArray[String | Null] = IArray.unsafeFromArray[String | Null](record.values())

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

  private def printRows(format: RawCsvFormat, data: Flow[IArray[String | Null]]): Flow[String] =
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
  end printRows

  sealed trait HasBuilder[S]:
    def builder: Builder[S]

  private final class OptionalHeaderFormat[T, S](
      format: RawCsvFormat,
      val builder: Builder[S],
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ) extends ParserFormat[Flow[HeaderRecord | T]]
      with PrinterFormat[Flow[HeaderRecord | T]]
      with HasBuilder[S]:

    def parseData(data: Flow[String]): Flow[HeaderRecord | T] =
      parseRows(format, data).mapStateful(false): (firstRowDone, apacheRecord) =>
        val rawRecord = cellsOf(apacheRecord)
        if !firstRowDone then (true, parseRecordOrElseHeader(rowDecoder, rawRecord))
        else (true, rowDecoder.decodeRow(rawRecord))

    def writeData(data: Flow[HeaderRecord | T]): Flow[String] =
      printRows(
        format,
        data.map:
          case h: HeaderRecord => IArray.from[String | Null](h.names)
          case t               => rowEncoder.encodeRow(t.asInstanceOf[T])
      )
  end OptionalHeaderFormat

  private def parseRecordOrElseHeader[S, T](rowDecoder: CsvRowDecoder[T], firstRow: IArray[String | Null]) =
    try rowDecoder.decodeRow(firstRow)
    catch
      case NonFatal(_) =>
        HeaderRecord(normalizeHeader(firstRow, rowDecoder.size)*)

  private def normalizeHeader[S, T](firstRow: IArray[String | Null], size: Int) =
    firstRow
      .map:
        case null => ""
        case ok   => ok
      .padTo(size, "")
      .take(size)

  private final class NoHeaderFormat[T, S](
      format: RawCsvFormat,
      val builder: Builder[S],
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ) extends ParserFormat[Flow[T]]
      with PrinterFormat[Flow[T]]
      with HasBuilder[S]:

    def parseData(data: Flow[String]): Flow[T] =
      parseRows(format, data).map(cellsOf).map(rowDecoder.decodeRow)

    def writeData(data: Flow[T]): Flow[String] =
      printRows(format, data.map(rowEncoder.encodeRow))
  end NoHeaderFormat

  private final class ForcedHeaderFormat[T, S](
      format: RawCsvFormat,
      val builder: Builder[S],
      rowEncoder: CsvRowEncoder[T]
  ) extends PrinterFormat[(HeaderRecord, Flow[T])],
        HasBuilder[S]:

    def writeData(data: (HeaderRecord, Flow[T])): Flow[String] =
      val (header, rows) = data
      printRows(
        format,
        Flow.fromValues(IArray.from[String | Null](header.names)).concat(rows.map(rowEncoder.encodeRow))
      )
  end ForcedHeaderFormat

  @publicInBinary
  private[csv] def optionalHeaderFormat[T, S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ): ParserFormat[Flow[HeaderRecord | T]] & PrinterFormat[Flow[HeaderRecord | T]] & HasBuilder[S] =
    new OptionalHeaderFormat[T, S](format, builder, rowDecoder, rowEncoder)

  @publicInBinary
  private[csv] def noHeaderFormat[T, S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ): ParserFormat[Flow[T]] & PrinterFormat[Flow[T]] & HasBuilder[S] =
    new NoHeaderFormat[T, S](format, builder, rowDecoder, rowEncoder)

  @publicInBinary
  private[csv] def forcedHeaderFormat[T, S](
      format: RawCsvFormat,
      builder: Builder[S],
      rowEncoder: CsvRowEncoder[T]
  ): PrinterFormat[(HeaderRecord, Flow[T])] & HasBuilder[S] =
    new ForcedHeaderFormat[T, S](format, builder, rowEncoder)

  private[csv] inline def optionalHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): ParserFormat[Flow[HeaderRecord | T]] & PrinterFormat[Flow[HeaderRecord | T]] & HasBuilder[S] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    inline val allowRaggedRows = !macros.isSubtypeOf[S, DisallowRaggedRows]
    optionalHeaderFormat[T, S](format, builder, CsvRowDecoder[T](hasNullString, allowRaggedRows), CsvRowEncoder[T](hasNullString))

  private[csv] inline def noHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): ParserFormat[Flow[T]] & PrinterFormat[Flow[T]] & HasBuilder[S] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    inline val allowRaggedRows = !macros.isSubtypeOf[S, DisallowRaggedRows]
    noHeaderFormat[T, S](format, builder, CsvRowDecoder[T](hasNullString, allowRaggedRows), CsvRowEncoder[T](hasNullString))

  private[csv] inline def forcedHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): PrinterFormat[(HeaderRecord, Flow[T])] & HasBuilder[S] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    forcedHeaderFormat[T, S](format, builder, CsvRowEncoder[T](hasNullString))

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
      // empty lines must reach us as records, so that they can be represented on the data level
  end RawCsvFormat
  //      .setIgnoreEmptyLines(false) //todo - shouldnt be here, format define, we should allow users setting itpredefined formats should carry this unaffected because of compatibility with targets like excel

  // factors influencing output shape/type
  // HeaderMode.Force (introduced by us) - forces first line as header //todo influencing output shape, true = no header in output, only data
  // HeaderMode.TryParseAsData (introduced by us) - optional header //todo influencing output shape, true = no header in output, only data
  // HeaderMode.matching (introduced by us) - optional header //todo influencing output shape, true = no header in output, only data
end Format
