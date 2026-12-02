package ox.flow.csv.format

import org.apache.commons.csv.CSVFormat.Builder as ApacheCSVBuilder
import org.apache.commons.csv.{DuplicateHeaderMode, CSVException as ApacheCSVException, CSVFormat as ApacheCSVFormat, CSVRecord as ApacheCSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.csv.{CsvFlow, FullCsvFlow, Comment, CommentedHeader, Header, HeaderLike, HeadedFullCsvFlow, HeadedOptCsvFlow, HeadedCsvFlow}
import ox.flow.csv.codec.SurplusDataHandler
import ox.flow.csv.codec.{CsvRowDecoder, CsvRowEncoder}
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

/** A format that both parses and prints.
  *
  * `Out` is what a parse yields and `In` what a print takes: they differ where a decoder carries its failures as elements, since a
  * printer is handed data and can be given no failure to write. Where they are the same type the two halves meet, which is the
  * common case - see the one-parameter [[CsvFormat]] below.
  */
type CsvFormatOf[Repr[_], Out, In] = ParserFormat[Repr, Out] & PrinterFormat[Repr[In]]

/** A format whose parse and print are over the same type. */
type CsvFormat[Repr[_], T] = CsvFormatOf[Repr, T, T]

sealed trait ParserFormat[Repr[_], T]:
  /** Parses `data` into this format's representation, [[data]] is expected to contain line separators coherent with format.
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
    */
  def parseCsv(data: Flow[String]): Repr[T]

  /** As [[parseCsv]], but failures to represent raw rows as typed `T` are encoded as [[RowDecodeException]] values
    *
    * Following exceptions are not represented as data and can fail the stream when its run
   * @throws CsvException.ParserException.MalformedCsvException
   *   if the text is not well-formed CSV
   * @throws CsvException.ParserException.DecodingException.HeaderDecodeException
   *   if the header cannot be read
   * @throws java.io.IOException
   *   if reading the text fails
    */
  def attemptParseCsv(data: Flow[String]): Repr[RowDecodeException | T]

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
  def parseCsvLines(data: Flow[String]): Repr[T]

  /** As [[attemptParseCsv]], but line separators are filled by format at end of each element of input flow
   *
   * Following exceptions are not represented as data and can fail the stream when its run
   *
   * @throws CsvException.ParserException.MalformedCsvException
   *   if the text is not well-formed CSV
   * @throws CsvException.ParserException.DecodingException.HeaderDecodeException
   *   if the header cannot be read
   * @throws java.io.IOException
   *   if reading the text fails
   * */
  def attemptParseCsvLines(data: Flow[String]): Repr[RowDecodeException | T]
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
  inline def Default[D, E](using rowDecoder: CsvRowDecoder[HasMissingData, D], rowEncoder: CsvRowEncoder[HasMissingData, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, HasMissingData, HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](DefaultApache, Builder.Default)

  /** Standard CSV format with strict parsing - a ragged row fails at runtime instead of being filled.
    *   - Optional header
    *   - Empty lines ignored silently
    *   - Data exceeding [[T]] length is ignored
    *   - Ragged rows fail at runtime
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.DefaultStrict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def DefaultStrict[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, Any, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](
      DefaultApache,
      Builder.DefaultStrict
    )

  /** RFC 4180 compliant CSV format.
    *   - Optional header
    *   - Ragged rows allowed - requires capability to handle missing data for all [[T]] fields except first one (enforced at compiletime)
    *   - Empty lines are interpreted as legitimate ragged row with value of first column being empty string
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Rfc4180[D, E](using rowDecoder: CsvRowDecoder[HasMissingData, D], rowEncoder: CsvRowEncoder[HasMissingData, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, HasMissingData, HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](Rfc4180Apache, Builder.Rfc4180)

  /** RFC 4180 with strict parsing - no empty column fallback for non-string columns, throws on ragged rows.
    *   - Optional header
    *   - Ragged rows fail at runtime (missing column on any field type, including String)
    *   - Empty cells on non-String fields fail at runtime
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Rfc4180Strict]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Rfc4180Strict[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, Any, HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](Rfc4180Apache, Builder.Rfc4180Strict)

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
  inline def Excel[D, E](using rowDecoder: CsvRowDecoder[HasMissingData, D], rowEncoder: CsvRowEncoder[HasMissingData, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, HasMissingData, HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](ExcelApache, Builder.Excel)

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
  inline def ExcelStrict[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, Any, HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](
      ExcelApache,
      Builder.ExcelStrict
    )

  /** Tab-delimited format (TDF).
    *   - Optional header
    *   - Empty lines ignored
    *   - Ignores surrounding spaces
    *   - Data exceeding [[T]] length is ignored
    *   - Delimiter: tab, Quote: `"`, Record separator: `\r\n`
    * @see
    *   [[Builder.Tdf]], the seed carrying these settings, to start a custom dialect from
    */
  inline def Tdf[D, E](using rowDecoder: CsvRowDecoder[HasMissingData, D], rowEncoder: CsvRowEncoder[HasMissingData, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, HasMissingData, HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](TdfApache, Builder.Tdf)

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
  inline def TdfStrict[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[HeadedOptCsvFlow, D, E] =
    Format.optionalHeader[D, E, Any, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]](
      TdfApache,
      Builder.TdfStrict
    )

  /** Informix UNLOAD format used by `UNLOAD TO file_name`.
    *   - No header assumed
    *   - Empty lines ignored
    *   - Delimiter: pipe (`|`), Escape: `\`, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnload]], the seed carrying these settings, to start a custom dialect from
    */
  inline def InformixUnload[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, Any, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](
      InformixUnloadApache,
      Builder.InformixUnload
    )

  /** Informix CSV UNLOAD format (escaping disabled).
    *   - No header
    *   - Empty lines ignored
    *   - Delimiter: comma, Quote: `"`, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.InformixUnloadCsv]], the seed carrying these settings, to start a custom dialect from
    */
  inline def InformixUnloadCsv[D, E](using rowDecoder: CsvRowDecoder[Any, D], rowEncoder: CsvRowEncoder[Any, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, Any, IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](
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
  inline def MongoDbCsv[E](using rowEncoder: CsvRowEncoder[Any, E]): PrinterFormat[HeadedOptCsvFlow[E]] =
    new OptionalHeaderPrinter[E](MongoDbCsvApache, rowEncoder)

  /** MongoDB TSV format used by `mongoexport` (printer only, parsing not supported).
    *   - Optional header - user should decide what fits better options he would be using mongo import with
    *   - Empty lines ignored
    *   - Delimiter: tab, Escape: `"`, Quote: `"`, QuoteMode: MINIMAL
    *
    * @see
    *   [[Builder.MongoDbTsvPrint]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MongoDbTsv[E](using rowEncoder: CsvRowEncoder[Any, E]): PrinterFormat[HeadedOptCsvFlow[E]] =
    new OptionalHeaderPrinter[E](MongoDbTsvApache, rowEncoder)

  /** MySQL format used by `SELECT INTO OUTFILE` and `LOAD DATA INFILE`.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.MySql]], the seed carrying these settings, to start a custom dialect from
    */
  inline def MySql[D, E](using rowDecoder: CsvRowDecoder[HasNullString, D], rowEncoder: CsvRowEncoder[HasNullString, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, HasNullString, HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](MySqlApache, Builder.MySql)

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
  inline def Oracle[D, E](using rowDecoder: CsvRowDecoder[HasNullString, D], rowEncoder: CsvRowEncoder[HasNullString, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, HasNullString, HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](OracleApache, Builder.Oracle)

  /** Default PostgreSQL CSV format used by the COPY operation.
    *   - No header
    *   - Null String: "" - [[T]] codecs need to be able to handle nulls
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlCsv]], the seed carrying these settings, to start a custom dialect from
    */
  inline def PostgreSqlCsv[D, E](using rowDecoder: CsvRowDecoder[HasNullString, D], rowEncoder: CsvRowEncoder[HasNullString, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, HasNullString, HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](
      PostgreSqlCsvApache,
      Builder.PostgreSqlCsv
    )

  /** PostgreSQL text format used by the COPY operation.
    *   - No header
    *   - Null String: `\N` - [[T]] codecs need to be able to handle nulls
    *   - Delimiter: tab, Escape: `\`, No quoting, Record separator: `\n`
    *   - Ragged rows disallowed
    *   - Data exceeding [[T]] length is ignored
    * @see
    *   [[Builder.PostgreSqlText]], the seed carrying these settings, to start a custom dialect from
    */
  inline def PostgreSqlText[D, E](using rowDecoder: CsvRowDecoder[HasNullString, D], rowEncoder: CsvRowEncoder[HasNullString, E]): CsvFormatOf[CsvFlow, D, E] =
    Format.noHeader[D, E, HasNullString, HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]](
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
      transparent inline def build[D, E, DS](using rowDecoder: CsvRowDecoder[DS, D], rowEncoder: CsvRowEncoder[DS, E]): Any = // builds a PrinterFormat, a ParserFormat, or both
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
        else inline if macros.headerModeIsForcedHeader[S, D] then forcedHeader[D, E, DS, S](format, self): CsvFormatOf[HeadedCsvFlow, D, E]
        else inline if macros.headerModeIsForcedData[S, D] then noHeader[D, E, DS, S](format, self): CsvFormatOf[CsvFlow, D, E]
        else inline if macros.headerModeIsOptionalHeader[S, D] then optionalHeader[D, E, DS, S](format, self): CsvFormatOf[HeadedOptCsvFlow, D, E]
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

      /** Reports every field of a bad row rather than the first - see [[ValidatedFields]]. */
      def withValidatedFields: Builder[S & ValidatedFields] = unsafeFromSettings[S & ValidatedFields](self.settings)

      /** Chooses how the first record is read. The mode is a type - see [[HeaderMode]] - and carries no runtime setting of its own.
        *
        * Replaces rather than accumulates, as [[withSurplusMode]] does: every seed already names a mode, so the one `S` carries is
        * dropped and `H` put in its place, and the last call wins.
        */
      transparent inline def withHeaderMode[H[t] <: HeaderMode[t, ?]] =
        macros.withHeaderModeOf[S, H](self.settings)

      /** Chooses what becomes of a row wider than the target type - see [[ox.flow.csv.codec.SurplusDataHandler]].
        *
        * Replaces rather than accumulates: every seed already names a mode, so the one `S` carries is dropped and `M` put in its
        * place. The last call therefore wins, as setting a dialect's property twice should.
        */
      transparent inline def withSurplusMode[M[t] <: SurplusDataHandler[t]] =
        macros.withSurplusModeOf[S, M](self.settings)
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
    lazy val Default: Builder[HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val DefaultStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.DEFAULT))
    lazy val Rfc4180: Builder[HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    lazy val Rfc4180Strict: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.RFC4180))
    /** Excel pads a row out to the sheet's width, so a surplus of empty cells is padding and is dropped, while one that holds a
      * value is data the target type has no room for and refuses the row. */
    lazy val Excel: Builder[HasMissingData & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val ExcelStrict: Builder[HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.EXCEL))
    lazy val Tdf: Builder[HasMissingData & IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val TdfStrict: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.TDF))
    lazy val InformixUnload: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD))
    lazy val InformixUnloadCsv: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.INFORMIX_UNLOAD_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbCsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbCsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeaderSized] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_CSV))
    /** For writing CSV that `mongoimport` will read. A header is optional: `--headerline` takes the names from the file, while
      * `--fields`/`--fieldFile` supplies them out of band and expects pure data - `None` targets the second.
      */
    lazy val MongoDbTsvPrint: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.DataOrElseHeader] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))

    /** For reading what `mongoexport` wrote. It always emits the `--fields` names as the first line, so that line is a header, never data. */
    lazy val MongoDbTsvParse: Builder[IgnoreEmptyLines & HeaderModeSetting[HeaderMode.ForceHeaderSized] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MONGODB_TSV))
    lazy val MySql: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.MYSQL))
    lazy val Oracle: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.ORACLE))
    lazy val PostgreSqlCsv: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_CSV))
    lazy val PostgreSqlText: Builder[HasNullString & HeaderModeSetting[HeaderMode.ForceData] & SurplusModeSetting[SurplusDataHandler.Ignore]] = unsafeFromSettings(Settings.fromApache(ApacheCSVFormat.POSTGRESQL_TEXT))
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
      cells: IArray[String | Null],
      decodeRow: IArray[String | Null] => T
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
  private def cellsOf(record: ApacheCSVRecord): IArray[String | Null] = IArray.unsafeFromArray[String | Null](record.values())

  /** `decoder`, reading records rather than cells, so that a row which cannot be read says which line it was.
    *
    * The decoder is handed cells and knows neither the line nor that it should report one; this is where both are known. It wraps
    * the plain decoder rather than a catching one, so that the failure is still a throw when it passes through here - a catching
    * decoder would already have turned it into a value.
    */
  private def perRecord[S, R](decoder: CsvRowDecoder[S, R]): ApacheCSVRecord => R = record =>
    val cells = cellsOf(record)
    try decoder.decodeRow(cells)
    catch case e: RowDecodeException => throw e.at(record.getRecordNumber, cells)

  /** As [[perRecord]], with the failure returned rather than thrown - what [[ParserFormat.attemptParseCsv]] carries.
    *
    * The catch is here rather than around a catching decoder so that [[perRecord]] has already said which line the row was: a
    * decoder that returns its failure never throws, and nothing downstream could fill the position in.
    */
  private def perRecordCatching[S, R](decoder: CsvRowDecoder[S, R]): ApacheCSVRecord => RowDecodeException | R =
    val decode = perRecord(decoder)
    record =>
      try decode(record)
      catch case e: RowDecodeException => e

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

  private final class OptionalHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In],
      firstRowOf: HeaderMode[Out, Header | Out]
  ) extends ParserFormat[HeadedOptCsvFlow, Out] with PrinterFormat[HeadedOptCsvFlow[In]]:

    /** No comment marker is wired into parsing yet, so the stream carries none and the rows are `T` alone.
      *
      * What the first record is comes from [[FirstRow]], which for this shape may answer either way. An empty source has no first record
      * and so no header: that is [[NoHeader]] with no rows, not a failure - a header is optional here.
      */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))

    def attemptParseCsvLines(data: Flow[String]) = attemptParseCsv(terminateLines(data, settings.recordSeparator))

    def parseCsv(data: Flow[String]): HeadedOptCsvFlow[Out] = parseWith(data, perRecord(rowDecoder))

    def attemptParseCsv(data: Flow[String]): HeadedOptCsvFlow[RowDecodeException | Out] =
      parseWith(data, perRecordCatching(rowDecoder))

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
              header.fold(Flow.empty[IArray[String | Null]])(h => Flow.fromValues(IArray.from[String | Null](h.names)))
            headerRow.concat(rows.map(rowEncoder.encodeRow)).runToEmit(emit)
      )
  end OptionalHeaderFormat

  /** A format that only prints: no decoder, and so no parse to ask for one. */
  private final class OptionalHeaderPrinter[In](
      format: RawCsvFormat,
      rowEncoder: CsvRowEncoder[?, In]
  ) extends PrinterFormat[HeadedOptCsvFlow[In]]:
    def writeCsv(data: HeadedOptCsvFlow[In]): Flow[String] =
      printRows(
        format,
        Flow.usingEmit: emit =>
          ox.flow.csv.HeadedOptCsvFlow.unsafeValue(data).runForeach: (header, rows) =>
            val headerRow =
              header.fold(Flow.empty[IArray[String | Null]])(h => Flow.fromValues(IArray.from[String | Null](h.names)))
            headerRow.concat(rows.map(rowEncoder.encodeRow)).runToEmit(emit)
      )
  end OptionalHeaderPrinter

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

  private final class NoHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In]
  ) extends ParserFormat[CsvFlow, Out]
      with PrinterFormat[CsvFlow[In]]:

    /** No header, so nothing has to be read before the rows: this is a description, needing no scope of its own. */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))

    def attemptParseCsvLines(data: Flow[String]) = attemptParseCsv(terminateLines(data, settings.recordSeparator))

    def parseCsv(data: Flow[String]): CsvFlow[Out] = parseWith(data, perRecord(rowDecoder))

    def attemptParseCsv(data: Flow[String]): CsvFlow[RowDecodeException | Out] =
      parseWith(data, perRecordCatching(rowDecoder))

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
  private final class ForcedHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In],
      firstRowOf: HeaderMode[Out, Header]
  ) extends ParserFormat[HeadedCsvFlow, Out] with PrinterFormat[HeadedCsvFlow[In]]:

    /** The first record is the header, always - it is never tried as data first. A header is in the result type, so there is no shape
      * this can return without one.
      *
      * An empty source is an empty flow, not a failure: with no record there is nothing to carry a header beside, which is the same
      * answer every other shape gives. A record that is present but cannot be read as a header is a different thing, and surfaces
      * as a [[CsvException.ParserException.DecodingException.HeaderDecodeException]] from the mode that refused it.
      */
    def parseCsvLines(data: Flow[String]) = parseCsv(terminateLines(data, settings.recordSeparator))

    def attemptParseCsvLines(data: Flow[String]) = attemptParseCsv(terminateLines(data, settings.recordSeparator))

    def parseCsv(data: Flow[String]): HeadedCsvFlow[Out] = parseWith(data, perRecord(rowDecoder))

    /** The first record is read as a header whatever it holds, so nothing about it is carried among the rows: only the rows after
      * it can be a [[RowDecodeException]].
      */
    def attemptParseCsv(data: Flow[String]): HeadedCsvFlow[RowDecodeException | Out] =
      parseWith(data, perRecordCatching(rowDecoder))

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
              .fromValues(IArray.from[String | Null](header.value.names))
              .concat(rows.map(rowEncoder.encodeRow))
              .runToEmit(emit)
      )
  end ForcedHeaderFormat

  @publicInBinary
  private[csv] def optionalHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In],
      firstRowOf: HeaderMode[Out, Header | Out]
  ): CsvFormatOf[HeadedOptCsvFlow, Out, In] =
    new OptionalHeaderFormat[Out, In, S](format, settings, rowDecoder, rowEncoder, firstRowOf)

  @publicInBinary
  private[csv] def noHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In]
  ): CsvFormatOf[CsvFlow, Out, In] =
    new NoHeaderFormat[Out, In, S](format, settings, rowDecoder, rowEncoder)

  @publicInBinary
  private[csv] def forcedHeaderFormat[Out, In, S](
      format: RawCsvFormat,
      settings: Builder.Settings,
      rowDecoder: CsvRowDecoder[S, Out],
      rowEncoder: CsvRowEncoder[S, In],
      firstRowOf: HeaderMode[Out, Header]
  ): CsvFormatOf[HeadedCsvFlow, Out, In] =
    new ForcedHeaderFormat[Out, In, S](format, settings, rowDecoder, rowEncoder, firstRowOf)

  private[csv] inline def optionalHeader[Out, In, DS, S](format: RawCsvFormat, builder: Builder[S])(using
      rowDecoder: CsvRowDecoder[DS, Out],
      rowEncoder: CsvRowEncoder[DS, In]
  ): CsvFormatOf[HeadedOptCsvFlow, Out, In] =
    optionalHeaderFormat[Out, In, DS](
      format,
      builder.settings,
      rowDecoder,
      rowEncoder,
      macros.summonHeaderMode[S, Out, Header | Out]
    )
  end optionalHeader

  private[csv] inline def noHeader[Out, In, DS, S](format: RawCsvFormat, builder: Builder[S])(using
      rowDecoder: CsvRowDecoder[DS, Out],
      rowEncoder: CsvRowEncoder[DS, In]
  ): CsvFormatOf[CsvFlow, Out, In] =
    noHeaderFormat[Out, In, DS](format, builder.settings, rowDecoder, rowEncoder)
  end noHeader

  private[csv] inline def forcedHeader[Out, In, DS, S](format: RawCsvFormat, builder: Builder[S])(using
      rowDecoder: CsvRowDecoder[DS, Out],
      rowEncoder: CsvRowEncoder[DS, In]
  ): CsvFormatOf[HeadedCsvFlow, Out, In] =
    forcedHeaderFormat[Out, In, DS](
      format,
      builder.settings,
      rowDecoder,
      rowEncoder,
      macros.summonHeaderMode[S, Out, Header]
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
