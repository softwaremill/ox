package ox.flow.csv.internal

import org.apache.commons.csv.{CSVFormat, DuplicateHeaderMode}
import ox.flow.csv.QuoteMode

/** The dialect settings a [[ox.flow.csv.CsvFormat]] is built from.
  *
  * Some settings of Apache Commons CSV are not supported, as they make the parsed records depend on how the text is split into chunks
  * (delimiters longer than one character), or silently drop records (a trailing delimiter).
  */
private[csv] final case class CsvSettings(
    delimiter: Char,
    quote: Option[Char],
    quoteMode: Option[QuoteMode],
    escape: Option[Char],
    recordSeparator: String,
    nullString: Option[String],
    commentMarker: Option[Char],
    ignoreEmptyLines: Boolean,
    ignoreSurroundingSpaces: Boolean,
    trim: Boolean,
    trailingData: Boolean,
    lenientEof: Boolean
):
  /** @throws IllegalArgumentException if the combination of settings is inconsistent */
  def toApache: CSVFormat =
    require(Set("\n", "\r\n", "\r").contains(recordSeparator), "The record separator must be one of \\n, \\r\\n or \\r")
    nullString.foreach: n =>
      val special = Set(delimiter, '\n', '\r') ++ quote
      require(!n.exists(special.contains), s"The null string must not contain the delimiter, the quote character, or a line break: '$n'")
      require(!commentMarker.exists(m => n.headOption.contains(m)), s"The null string must not start with the comment marker: '$n'")
      require(
        !((trim || ignoreSurroundingSpaces) && CsvSettings.hasSurroundingWhitespace(n)),
        s"The null string must not have leading or trailing whitespace, as the format trims it: '$n'"
      )
      escape.foreach: e =>
        // the null string is written as is, so it must be read back as is: each escape character must be followed by one which Apache
        // doesn't unescape (as in MySQL's \N)
        val unescaped = Set('r', 'n', 't', 'b', 'f', '\t', '\b', '\f', delimiter, e) ++ quote ++ commentMarker
        val escapes = n.indices.filter(n(_) == e)
        require(
          escapes.forall(i => i + 1 < n.length && !unescaped.contains(n(i + 1))),
          s"The null string would be read back differently, as it contains escape sequences: '$n'"
        )

    CSVFormat.Builder
      .create()
      .setDelimiter(delimiter)
      .setQuote(quote.map(Character.valueOf).orNull)
      .setQuoteMode(quoteMode.map(_.toApache).orNull)
      .setEscape(escape.map(Character.valueOf).orNull)
      .setRecordSeparator(recordSeparator)
      .setNullString(nullString.orNull)
      .setCommentMarker(commentMarker.map(Character.valueOf).orNull)
      .setIgnoreEmptyLines(ignoreEmptyLines)
      .setIgnoreSurroundingSpaces(ignoreSurroundingSpaces)
      .setTrim(trim)
      .setTrailingDelimiter(false)
      .setTrailingData(trailingData)
      .setLenientEof(lenientEof)
      // headers are handled by this module: Apache must hand over every record, the first one included, untouched
      .setHeader((null: Array[String])*)
      .setSkipHeaderRecord(false)
      .setAllowMissingColumnNames(true)
      .setDuplicateHeaderMode(DuplicateHeaderMode.ALLOW_ALL)
      .setAutoFlush(false)
      .get()
  end toApache
end CsvSettings

private[csv] object CsvSettings:
  /** Apache trims both characters up to a space, and Unicode whitespace. */
  def hasSurroundingWhitespace(s: String): Boolean =
    def isWhitespace(c: Char) = c <= ' ' || Character.isWhitespace(c) || Character.isSpaceChar(c)
    s.nonEmpty && (isWhitespace(s.head) || isWhitespace(s.last))

  def fromApache(format: CSVFormat): CsvSettings =
    require(format.getDelimiterString.length == 1, s"Unsupported delimiter: '${format.getDelimiterString}'")
    require(!format.getTrailingDelimiter, "Unsupported trailing delimiter")
    CsvSettings(
      delimiter = format.getDelimiterString.charAt(0),
      quote = Option(format.getQuoteCharacter).map(_.charValue),
      quoteMode = Option(format.getQuoteMode).map(QuoteMode.fromApache),
      escape = Option(format.getEscapeCharacter).map(_.charValue),
      recordSeparator = format.getRecordSeparator,
      nullString = Option(format.getNullString),
      commentMarker = Option(format.getCommentMarker).map(_.charValue),
      ignoreEmptyLines = format.getIgnoreEmptyLines,
      ignoreSurroundingSpaces = format.getIgnoreSurroundingSpaces,
      trim = format.getTrim,
      trailingData = format.getTrailingData,
      lenientEof = format.getLenientEof
    )
  end fromApache
end CsvSettings
