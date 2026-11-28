package ox.flow.csv.format

import org.apache.commons.csv.CSVFormat.Builder as ApacheCSVBuilder
import org.apache.commons.csv.{DuplicateHeaderMode, CSVException as ApacheCSVException, CSVFormat as ApacheCSVFormat, CSVRecord as ApacheCSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.csv.{AnyCsvFlow, Comment, CommentedHeader, Header, HeadedCsvFlow, NoHeader, PlainCsvFlow, PlainHeadedCsvFlow}
import ox.flow.csv.codec.internal.{CsvRowDecoder, CsvRowEncoder}
import ox.flow.csv.format.internal.macros
import ox.flow.csv.internal.ChannelReader
import ox.flow.csv.CsvException
import ox.flow.{Flow, FlowEmit}
import ox.unsupervised
import ox.{Ox, releaseAfterScope}
import ox.flow
import java.io.StringWriter
import scala.annotation.publicInBinary
import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** The rows of a parse, drawn from the parse that produced them and so valid only while the element carrying them is being handled.
  *
  * It is deliberately inert: it has no upper bound and no public way back to a [[Flow]], so a value held past its element can do
  * nothing rather than silently yield a truncated prefix. [[CsvFlow.transform]] is the way to work with the rows, and
  * [[CsvFlow.unfold]] the marked escape for everything it does not cover.
  */
opaque type CsvFlow[+T] = Flow[T]

object CsvFlow:
  private[csv] def apply[T](f: Flow[T]): CsvFlow[T] = f

  extension [T](c: CsvFlow[T])
    private[csv] def underlying: Flow[T] = c

    /** Works with the rows as an ordinary [[Flow]]. The callback runs where the rows are live, and what it returns is wrapped straight
      * back up, so nothing runnable leaves the chain.
      *
      * @note
      *   The flow handed to the callback is valid only for the duration of the call: do not let it outlive one, by stashing it or by
      *   handing it to a fork that is not joined before the callback returns.
      */
    def transform[U](f: Flow[T] => Flow[U]): CsvFlow[U] = f(c)

    /** The rows as a plain [[Flow]], valid only inside the scope that is handling the element carrying them.
      *
      * The `using Ox` is evidence that some scope is in context, not that it is the right one: running the result after the element
      * has been handled yields a silently truncated prefix. Prefer [[transform]], which cannot be got wrong this way.
      */
    def unfold(using Ox): Flow[T] = c
end CsvFlow

/** Zero or more [[T]], with no header either side of the parse.
 *
 * Nothing is read ahead of the rows, so a parse of this shape starts nothing that has to outlive it: it needs no scope, and parser and
 * printer agree.
 * @note This format forces parsing first row as [[T]]
 * */
type HeaderlessParser[T] = ParserFormat[Flow[T]]
type HeaderlessPrinter[T] = PrinterFormat[Flow[T]]

/** A [[Header]] or [[NoHeader]], then zero or more [[T]].
 *
 * @note
 *   An empty source has no first record and so nothing to carry a header beside: the parse is an empty flow, for this shape as for
 *   every other. [[NoHeader]] is therefore reachable only from a non-empty source whose first record is data, and `(NoHeader,
 *   Flow.empty)` never occurs.
 * */
type MaybeHeadedPrinter[T] = PrinterFormat[PlainCsvFlow[T]]
type MaybeHeadedParser[T] = ParserFormat[PlainCsvFlow[T]]

/** A [[Header]], then zero or more [[T]].
 *
 * @note
 *   The header is in the type, so there is no shape without one: this format reads the first row as the header. An empty source is an
 *   empty flow rather than a failure - there is no record to be missing a header from; [[CsvException.FormatViolationException.MissingHeader]]
 *   is for a non-empty source whose first record cannot be read as one.
 * */
type HeadedPrinter[T] = PrinterFormat[PlainHeadedCsvFlow[T]]

/** What [[ParserFormat.parseData]] yields for this shape: the pair arrives as the element of a flow, which owns the parse. */
type HeadedParser[T] = ParserFormat[PlainHeadedCsvFlow[T]]

/** As [[Headerless]], where zero or more [[Comment]] can be placed before each [[T]] and at end of stream.
 * @note This format forces parsing first row (after comments) as [[T]]
 * */
type HeaderlessCommented[T] = Flow[T | Comment]

/** A [[Header]] or [[CommentedHeader]], then zero or more [[T]], each preceded by zero or more [[Comment]], and trailing comments.
 *
 * @note
 *   As [[HeadedParser]], the header is in the type: the first row is read as one, [[CommentedHeader]] where comments preceded it,
 *   and an empty source is an empty flow.
 * */
type HeadedCommentedPrinter[T] = (Header | CommentedHeader, Flow[T | Comment])
type HeadedCommentedParser[T] = HeadedCsvFlow[T]

/** A [[Header]], [[CommentedHeader]] or [[NoHeader]], then zero or more [[T]], each preceded by zero or more [[Comment]], and
 * trailing comments.
 *
 * @note
 *   As [[MaybeHeadedParser]], an empty source yields an empty flow.
 * */
type MaybeHeadedCommentedPrinter[T] = (Header | CommentedHeader | NoHeader, Flow[T | Comment])
type MaybeHeadedCommentedParser[T] = AnyCsvFlow[T]

sealed trait ParserFormat[+Repr]:
  /** Parses `data` into this format's representation.
    *
    * @throws FieldDecodeException
    *   if a [[CsvDecoder.decode]] throws
    * @throws FormatViolationException
    *   if data dont comply with [[ParserFormat]]
    * @throws MalformedCsvException
    *   if the text is not well-formed CSV
    * @throws java.io.IOException
    *   if reading the text fails
    */
  def parseData(data: Flow[String]): Repr
end ParserFormat

sealed trait PrinterFormat[-Repr]:
  def writeData(data: Repr): Flow[String]

/** A format that both parses and prints the same representation.
  *
  * `Repr` is invariant here by construction: it stands in the covariant position of [[ParserFormat]] and the contravariant one of
  * [[PrinterFormat]] at once. A format that only prints - [[Format.MongoDbCsv]] and [[Format.MongoDbTsv]], which `mongoexport`
  * writes but nothing reads back - is a [[PrinterFormat]] alone and deliberately not one of these.
  */
type CsvFormat[Repr] = ParserFormat[Repr] & PrinterFormat[Repr]

object Format:

  /** Standard CSV format (RFC 4180 + ignoreEmptyLines).
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Default]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Default[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](DefaultApache, Builder.Default)

  /** Standard CSV format with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Ragged rows fail at runtime, as for [[Rfc4180Strict]]
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.DefaultStrict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def DefaultStrict[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](
      DefaultApache,
      Builder.DefaultStrict
    )

  /** RFC 4180 compliant CSV format.
    *   - Optional header
    *   - Ragged rows allowed - requires capability to handle missing data for all [[T]] fields except first one (enforced at compiletime)
    *   - Empty lines are interpreted as legitimate ragged row with value of first column being empty string
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Rfc4180[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180)

  /** RFC 4180 with strict parsing - no empty column fallback for non-string columns, throws on ragged rows.
    *   - Optional header
    *   - Ragged rows fail at runtime (missing column on any field type, including String)
    *   - Empty cells on non-String fields fail at runtime
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180Strict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Rfc4180Strict[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, DisallowRaggedRows & HeaderModeSetting[HeaderMode.DataOrElseHeader]](Rfc4180Apache, Builder.Rfc4180Strict)

  /** Microsoft Excel CSV format.
    *   - Optional header
    *   - Allows missing column names, trailing data, lenient EOF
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
  inline def Excel[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, HeaderModeSetting[HeaderMode.DataOrElseHeader]](ExcelApache, Builder.Excel)

  /** Microsoft Excel CSV format with strict parsing - no empty column fallback for non-string columns, ParsingException is thrown when
    * empty string is encountered for non-string column.
    *   - Optional header
    *   - Empty cells on non-String fields will fail at runtime
    *   - Ragged rows fail at runtime rather than being filled, as for [[Rfc4180Strict]]. Excel's own export can be ragged - it drops a last
    *     column that is empty throughout a 16-row block - so this is the stricter reading of that output, not a property of it
    *   - Allows missing column names, trailing data, lenient EOF
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.ExcelStrict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def ExcelStrict[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, DisallowRaggedRows & HeaderModeSetting[HeaderMode.DataOrElseHeader]](
      ExcelApache,
      Builder.ExcelStrict
    )

  /** Tab-delimited format (TDF).
    *   - Optional header
    *   - Empty lines ignored
    *   - Ignores surrounding spaces
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Tdf]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Tdf[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](TdfApache, Builder.Tdf)

  /** Tab-delimited format (TDF) with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored
    *   - Ragged rows fail at runtime, as for [[Rfc4180Strict]]
    *   - Ignores surrounding spaces
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.TdfStrict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def TdfStrict[T](using mir: ProductOf[T]): CsvFormat[PlainCsvFlow[T]] =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](
      TdfApache,
      Builder.TdfStrict
    )

  /** Informix UNLOAD format used by `UNLOAD TO file_name`.
    *   - No header assumed
    *   - Empty lines ignored
    *   - Delimiter: pipe (`|`), Escape: `\`, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.InformixUnload]], the seed carrying these settings, to start a custom dialect from
    */
  inline def InformixUnload[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](
      InformixUnloadApache,
      Builder.InformixUnload
    )

  /** Informix CSV UNLOAD format (escaping disabled).
    *   - No header
    *   - Empty lines ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.InformixUnloadCsv]], the seed carrying these settings, to start a custom dialect from
    */
  inline def InformixUnloadCsv[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]](
      InformixUnloadCsvApache,
      Builder.InformixUnloadCsv
    )

  /** MongoDB CSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: comma, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbCsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MongoDbCsv[T](using mir: ProductOf[T]): MaybeHeadedPrinter[T] =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](
      MongoDbCsvApache,
      Builder.MongoDbCsvPrint
    )

  /** MongoDB TSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: tab, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbTsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MongoDbTsv[T](using mir: ProductOf[T]): MaybeHeadedPrinter[T] =
    Format.optionalHeader[T, DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]](
      MongoDbTsvApache,
      Builder.MongoDbTsvPrint
    )

  /** MySQL format used by `SELECT INTO OUTFILE` and `LOAD DATA INFILE`.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.MySql]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MySql[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]](MySqlApache, Builder.MySql)

  /** Oracle SQL*Loader format.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: comma, Escape: `\`, Quote: `"`, Trims values, Record separator: system line separator
    *   - Quote mode: minimal, values double quoted only where needed
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.Oracle]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Oracle[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]](OracleApache, Builder.Oracle)

  /** Default PostgreSQL CSV format used by the COPY operation.
    *   - No header
    *   - Null String: "" - [[T]] codecs need to be able to handle nulls
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.PostgreSqlCsv]], the seed carrying these settings, to start a custom dialect from
    */
  inline def PostgreSqlCsv[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & NullString[""] & HeaderModeSetting[HeaderMode.ForceData]](
      PostgreSqlCsvApache,
      Builder.PostgreSqlCsv
    )

  /** PostgreSQL text format used by the COPY operation.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    * @see
    *   [[Builder.PostgreSqlText]], the seed carrying these settings, to start a custom dialect from
    */
  inline def PostgreSqlText[T](using mir: ProductOf[T]): CsvFormat[Flow[T]] =
    Format.noHeader[T, DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]](
      PostgreSqlTextApache,
      Builder.PostgreSqlText
    )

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
        *   - [[DisallowRaggedRows]] absent: trailing cells can be missing, so a [[ox.flow.csv.codec.MissingDataFallback]] is required
        *   - [[HeaderModeSetting]] present: the stream may carry a [[ox.flow.csv.Header]]
        *
        * `transparent` so the caller gets the precise format type back. The reduction needs `T` to be concrete, which it is at a call site;
        * the predefined formats instead call the shape-specific builders in [[Format]] directly, since they know their shape statically.
        *
        * The header mode decides which of these it is, and nothing else does - the aliases are in the body:
        *   - [[HeaderMode.ForceHeader]] - [[HeadedParser]] / [[HeadedPrinter]], a header either side of the parse
        *   - [[HeaderMode.ForceData]] - [[Headerless]] both ways, no header to carry
        *   - [[HeaderMode.DataOrElseHeader]] - [[MaybeHeadedParser]] / [[MaybeHeadedPrinter]], the header is whatever the first record
        *     turned out to be
        *
        * A [[CommentMarker]] gives each its commented counterpart, where the header may carry the comments that preceded it and a
        * [[Comment]] may appear among the rows.
        *
        * A mode of one's own lands on whichever of the three its `Out` fits, so the list is the shapes rather than the modes.
        *
        * The two parameters differ for the header shapes: a parse that reads a header has started one, so it yields its result under
        * `(ox: Ox) ?=>` and the rows are a [[CFlow]] of that scope, while a print is handed data and takes the bare tuple. See
        * [[ParserFormat.parseData]] for what that means for the rows' lifetime.
        */
      transparent inline def build[T](using mir: ProductOf[T]): Any = // builds a PrinterFormat, a ParserFormat, or both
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
        else inline if macros.headerModeIsForcedHeader[S, T] then forcedHeader[T, S](format, self): CsvFormat[PlainHeadedCsvFlow[T]]
        else inline if macros.headerModeIsForcedData[S, T] then noHeader[T, S](format, self): CsvFormat[Flow[T]]
        else inline if macros.headerModeIsOptionalHeader[S, T] then optionalHeader[T, S](format, self): CsvFormat[PlainCsvFlow[T]]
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

      def withCommentMarker[C <: Char & Singleton](marker: C): Builder[S & CommentMarker[C]] =
        unsafeFromSettings[S & CommentMarker[C]](self.settings.copy(commentMarker = Some(marker)))
      def withNullString[N <: String & Singleton](nullString: N): Builder[S & NullString[N]] =
        unsafeFromSettings[S & NullString[N]](self.settings.copy(nullString = Some(nullString)))
      def withDisallowRaggedRows: Builder[S & DisallowRaggedRows] = unsafeFromSettings[S & DisallowRaggedRows](self.settings)

      /** Chooses how the first record is read. The mode is a type - see [[HeaderMode]] - and carries no runtime setting of its own.
        *
        * TODO this accumulates where it should not: `S` is an intersection, so calling it over a seed that already carries a mode - every
        * seed does - leaves both in `S`, which is a contradiction `build` then rejects. Two ways out, both needing a macro, since `S` has
        * to be fully reduced to tell whether a `HeaderModeSetting` is already there:
        *   1. replace - strip any `HeaderModeSetting[?]` from `S` before intersecting the new one, so the last call wins
        *   1. forbid - fail at compile time when `S` already carries one, leaving the seeds to be adjusted some other way
        */
      def withHeaderMode[H[t] <: HeaderMode[t, ?]]: Builder[S & HeaderModeSetting[H]] =
        unsafeFromSettings[S & HeaderModeSetting[H]](self.settings)
    end extension

    /** A [[Builder]] per predefined dialect, to start a custom format from.
      *
      * Unlike [[Format]], these carry only settings: nothing is validated until [[build]] is called, so a dialect can be adjusted through
      * states its own settings would reject on their own.
      */
    //format: off
    lazy val Default: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val DefaultStrict: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val Rfc4180: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    lazy val Rfc4180Strict: Builder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    lazy val Excel: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val ExcelStrict: Builder[DisallowRaggedRows & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val Tdf: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val TdfStrict: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val InformixUnload: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD))
    lazy val InformixUnloadCsv: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbCsvPrint: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbCsvParse: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbTsvPrint: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbTsvParse: Builder[DisallowRaggedRows & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeader]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))
    lazy val MySql: Builder[DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MYSQL))
    lazy val Oracle: Builder[DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.ORACLE))
    lazy val PostgreSqlCsv: Builder[DisallowRaggedRows & NullString[""] & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_CSV))
    lazy val PostgreSqlText: Builder[DisallowRaggedRows & NullString["\\N"] & HeaderModeSetting[HeaderMode.ForceData]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_TEXT))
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
      case ChannelClosedException.Error(reason)                  => throw reason // unwrapping same as flow-json
      case u: java.io.UncheckedIOException if u.getCause != null =>
        adaptAndRethrow(u.getCause.nn) // because apache uses this to hide checked semantics of IOException
      case csv: ApacheCSVException => throw CsvException.MalformedCsvException(csv.getMessage) // not to leak apache-specific types
      case other                   => throw other

  /** Runs the text through Apache's parser.
    *
    * The iterator is driven by hand rather than with `forEach`, so that `emit` runs outside the engine's frames: each engine call is then
    * the only thing a [[adaptExceptions]] catch can see, and a downstream failure propagates on its own without being mistaken for a
    * backend one.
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
      end try
  end printRows

  private final class OptionalHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T],
      firstRowOf: HeaderMode[T, Header | T],
      fieldNames: Seq[String]
  ) extends MaybeHeadedParser[T] with MaybeHeadedPrinter[T]:

    /** No comment marker is wired into parsing yet, so the stream carries none and the rows are `T` alone.
      *
      * What the first record is comes from [[FirstRow]], which for this shape may answer either way. An empty source has no first record
      * and so no header: that is [[NoHeader]] with no rows, not a failure - a header is optional here.
      */
    def parseData(data: Flow[String]): PlainCsvFlow[T] =
      ox.flow.csv.plainOf:
        splitFirstRecord(format, data) { firstRow =>
          firstRowOf.decode(firstRow, rowDecoder.decodeRow, fieldNames) match
            case h: Header => Some(h)
            case _         => None
        }.map: (header, rows) =>
          (header.getOrElse(ox.flow.csv.NoHeader), CsvFlow(rows.map(rowDecoder.decodeRow)))

    /** Prints each element where its rows are live: the pair is only valid while the element carrying it is being handled, so the
      * records are pulled inside that element rather than the pair being taken out of it.
      */
    def writeData(data: PlainCsvFlow[T]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.plainBackingOf(data).runForeach: (header, rows) =>
            val headerRow = header match
              case h: Header => Flow.fromValues(IArray.from[String | Null](h.names))
              case _         => Flow.empty[IArray[String | Null]]
            headerRow.concat(rows.underlying.map(rowEncoder.encodeRow)).runToEmit(emit)
      )
  end OptionalHeaderFormat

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
      headerOf: IArray[String | Null] => Option[Header]
  )(using BufferCapacity): Flow[(Option[Header], Flow[IArray[String | Null]])] =
    Flow.usingEmit: emit =>
      // the body of `unsupervised` runs on the calling thread, so `emit` is called from it as well (as required),
      // while the flow producing the text is run in a fork by `runToChannel`
      unsupervised:
        val parser = adaptExceptions(format.underlying.parse(ChannelReader(data.runToChannel())))
        var failure: Throwable | Null = null
        try
          val records = parser.iterator()
          if adaptExceptions(records.hasNext) then
            val firstCells = cellsOf(adaptExceptions(records.next()))
            // the rest of the records come off the same iterator, pulled as the consumer asks for them
            val rest = Flow.usingEmit[IArray[String | Null]]: emitRow =>
              while adaptExceptions(records.hasNext) do emitRow(cellsOf(adaptExceptions(records.next())))
            headerOf(firstCells) match
              case header @ Some(_) => emit((header, rest))
              case None             => emit((None, rest.prepend(Flow.fromValues(firstCells))))
        catch
          case e: Throwable =>
            failure = e
            throw e
        finally closeSuppressing(parser, failure)
        end try
  end splitFirstRecord

  private final class NoHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ) extends ParserFormat[Flow[T]]
      with PrinterFormat[Flow[T]]:

    /** No header, so nothing has to be read before the rows: this is a description, needing no scope of its own. */
    def parseData(data: Flow[String]): Flow[T] =
      parseRows(format, data).map(cellsOf).map(rowDecoder.decodeRow)

    def writeData(data: Flow[T]): Flow[String] =
      printRows(format, data.map(rowEncoder.encodeRow))
  end NoHeaderFormat

  /** The first record is always the header, never data - unlike [[OptionalHeaderFormat]], which tries to parse it first. */
  private final class ForcedHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T],
      firstRowOf: HeaderMode[T, Header],
      fieldNames: Seq[String]
  ) extends HeadedParser[T] with HeadedPrinter[T]:

    /** The first record is the header, always - it is never tried as data first. A header is in the result type, so there is no shape
      * this can return without one.
      *
      * An empty source is an empty flow, not a failure: with no record there is nothing to carry a header beside, which is the same
      * answer every other shape gives. The `getOrElse` below is therefore unreachable - this shape's first-record callback always
      * answers `Some` - and stands only to keep the match total.
      */
    def parseData(data: Flow[String]): PlainHeadedCsvFlow[T] =
      ox.flow.csv.plainHeadedOf:
        splitFirstRecord(format, data) { firstRow =>
          Some(firstRowOf.decode(firstRow, rowDecoder.decodeRow, fieldNames))
        }.map: (header, rows) =>
          (
            header.getOrElse(throw CsvException.FormatViolationException.MissingHeader()),
            CsvFlow(rows.map(rowDecoder.decodeRow))
          )

    /** The header is in the type, so there is none to fall back on: a stream without one cannot be handed here at all. As for the
      * optional-header shape, each element's rows are pulled where they are live.
      */
    def writeData(data: PlainHeadedCsvFlow[T]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.plainHeadedBackingOf(data).runForeach: (header, rows) =>
            Flow
              .fromValues(IArray.from[String | Null](header.names))
              .concat(rows.underlying.map(rowEncoder.encodeRow))
              .runToEmit(emit)
      )
  end ForcedHeaderFormat

  @publicInBinary
  private[csv] def optionalHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T],
      firstRowOf: HeaderMode[T, Header | T],
      fieldNames: Seq[String]
  ): CsvFormat[PlainCsvFlow[T]] =
    new OptionalHeaderFormat[T, S](format, settings, rowDecoder, rowEncoder, firstRowOf, fieldNames)

  @publicInBinary
  private[csv] def noHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T]
  ): CsvFormat[Flow[T]] =
    new NoHeaderFormat[T, S](format, settings, rowDecoder, rowEncoder)

  @publicInBinary
  private[csv] def forcedHeaderFormat[T, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[T],
      rowEncoder: CsvRowEncoder[T],
      firstRowOf: HeaderMode[T, Header],
      fieldNames: Seq[String]
  ): CsvFormat[PlainHeadedCsvFlow[T]] =
    new ForcedHeaderFormat[T, S](format, settings, rowDecoder, rowEncoder, firstRowOf, fieldNames)

  private[csv] inline def optionalHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): CsvFormat[PlainCsvFlow[T]] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    inline val allowRaggedRows = !macros.isSubtypeOf[S, DisallowRaggedRows]
    optionalHeaderFormat[T, S](
      format,
      builder.settings,
      CsvRowDecoder[T](hasNullString, allowRaggedRows),
      CsvRowEncoder[T](hasNullString),
      macros.summonHeaderMode[S, T, Header | T],
      macros.fieldLabels[T](using mir).toSeq
    )
  end optionalHeader

  private[csv] inline def noHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): CsvFormat[Flow[T]] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    inline val allowRaggedRows = !macros.isSubtypeOf[S, DisallowRaggedRows]
    noHeaderFormat[T, S](
      format,
      builder.settings,
      CsvRowDecoder[T](hasNullString, allowRaggedRows),
      CsvRowEncoder[T](hasNullString)
    )
  end noHeader

  private[csv] inline def forcedHeader[T, S](format: RawCsvFormat, builder: Builder[S])(using
      mir: ProductOf[T]
  ): CsvFormat[PlainHeadedCsvFlow[T]] =
    inline val hasNullString = macros.isSubtypeOf[S, NullString[?]]
    inline val allowRaggedRows = !macros.isSubtypeOf[S, DisallowRaggedRows]
    forcedHeaderFormat[T, S](
      format,
      builder.settings,
      CsvRowDecoder[T](hasNullString, allowRaggedRows),
      CsvRowEncoder[T](hasNullString),
      macros.summonHeaderMode[S, T, Header],
      macros.fieldLabels[T](using mir).toSeq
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
