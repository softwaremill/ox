package ox.flow.csv.internal

import org.apache.commons.csv.{CSVFormat, DuplicateHeaderMode}
import ox.flow.csv.QuoteMode

/** The dialect settings a [[ox.flow.csv.CsvFormat]] is built from. */
private[csv] final case class CsvSettings(
    delimiter: String,
    quote: Option[Char],
    quoteMode: Option[QuoteMode],
    escape: Option[Char],
    recordSeparator: String,
    nullString: Option[String],
    commentMarker: Option[Char],
    ignoreEmptyLines: Boolean,
    ignoreSurroundingSpaces: Boolean,
    trim: Boolean,
    trailingDelimiter: Boolean,
    trailingData: Boolean,
    lenientEof: Boolean
):
  /** @throws IllegalArgumentException if Apache Commons CSV rejects the combination of settings */
  def toApache: CSVFormat =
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
      .setTrailingDelimiter(trailingDelimiter)
      .setTrailingData(trailingData)
      .setLenientEof(lenientEof)
      // headers are handled by this module: Apache must hand over every record, the first one included, untouched
      .setHeader((null: Array[String])*)
      .setSkipHeaderRecord(false)
      .setAllowMissingColumnNames(true)
      .setDuplicateHeaderMode(DuplicateHeaderMode.ALLOW_ALL)
      .setAutoFlush(false)
      .get()
end CsvSettings

private[csv] object CsvSettings:
  def fromApache(format: CSVFormat): CsvSettings =
    CsvSettings(
      delimiter = format.getDelimiterString,
      quote = Option(format.getQuoteCharacter).map(_.charValue),
      quoteMode = Option(format.getQuoteMode).map(QuoteMode.fromApache),
      escape = Option(format.getEscapeCharacter).map(_.charValue),
      recordSeparator = format.getRecordSeparator,
      nullString = Option(format.getNullString),
      commentMarker = Option(format.getCommentMarker).map(_.charValue),
      ignoreEmptyLines = format.getIgnoreEmptyLines,
      ignoreSurroundingSpaces = format.getIgnoreSurroundingSpaces,
      trim = format.getTrim,
      trailingDelimiter = format.getTrailingDelimiter,
      trailingData = format.getTrailingData,
      lenientEof = format.getLenientEof
    )
end CsvSettings
