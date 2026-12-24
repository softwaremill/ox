package ox.flow.csv.internal

import org.apache.commons.csv.{CSVException, CSVFormat, CSVRecord, QuoteMode}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.Flow
import ox.flow.csv.{CsvEncodeException, MalformedCsvException}
import ox.flow.csv.codec.{NullT, RawRow}
import ox.{discard, unsupervised}

import java.io.UncheckedIOException
import java.util.concurrent.atomic.AtomicBoolean

/** Parsing and writing records using Apache Commons CSV. */
private[csv] object apache:

  /** In some quote modes, Apache reports an empty unquoted cell as `null` even without a null string; without one, it's an empty string. */
  def plainRowOf(record: CSVRecord): RawRow.Plain =
    RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(record.values().map(v => if v == null then "" else v)))

  /** Apache reports a cell matching the null string as `null`; such cells become [[NullT]]. */
  def nullableRowOf(record: CSVRecord): RawRow.Nullable =
    RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(record.values().map[String | NullT](v => if v == null then NullT else v)))

  /** Parses the text, emitting every record, the first one included. */
  def parseRecords(format: CSVFormat, data: Flow[String])(using BufferCapacity): Flow[CSVRecord] =
    Flow.usingEmit(emit => withRecords(format, data)(_.foreach(emit.apply)))

  /** Parses the text, emitting at most one element: the first record, along with a flow of the remaining ones. They are read from the same
    * parser, so that flow can be run only once, while the first record is being emitted.
    */
  def parseFirstAndRest(format: CSVFormat, data: Flow[String], skipFirst: Boolean)(using
      BufferCapacity
  ): Flow[(CSVRecord, Flow[CSVRecord])] =
    Flow.usingEmit: emit =>
      withRecords(format, data): records =>
        if skipFirst && records.hasNext then records.next().discard
        if records.hasNext then
          val first = records.next()
          val unavailable = AtomicBoolean(false)
          val rest = Flow.usingEmit[CSVRecord]: emitRecord =>
            if unavailable.getAndSet(true) then
              throw IllegalStateException(
                "The rows of a headed CSV flow can be run only once, and only within the function that receives the header"
              )
            records.foreach(emitRecord.apply)
          try emit((first, rest))
          finally unavailable.set(true)
        end if

  /** Writes a record, including the record separator. Fails if it would be read back as something else. */
  def write(format: CSVFormat, row: RawRow[String | NullT]): String =
    // in this mode, strings are quoted and nulls aren't, so they can be told apart
    val quotesStringsOnly = format.getQuoteCharacter != null && format.getQuoteMode == QuoteMode.ALL_NON_NULL
    def asRead(s: String) = if format.getTrim then s.trim else s
    val cells = Array.tabulate[AnyRef](row.size): i =>
      row.cells(i) match
        case NullT                                                                => null
        case s: String if asRead(s) == format.getNullString && !quotesStringsOnly =>
          throw CsvEncodeException(s"Cannot write column $i: the cell equals the null string, so it would be read back as null", i, None)
        case s: String => s
    val text = format.format(cells*)
    if format.isCommentMarkerSet && text.startsWith(format.getCommentMarker.toString) then
      throw CsvEncodeException("Cannot write the record: it would be skipped as a comment when read back", 0, None)
    if text.isEmpty && format.getIgnoreEmptyLines then
      throw CsvEncodeException("Cannot write the record: it would be skipped as an empty line when read back", 0, None)
    text + format.getRecordSeparator
  end write

  private def withRecords(format: CSVFormat, data: Flow[String])(body: Iterator[CSVRecord] => Unit)(using BufferCapacity): Unit =
    // the body of `unsupervised` runs on the calling thread, so `emit` is called from it as well (as required),
    // while the flow producing the text is run in a fork by `runToChannel`
    unsupervised:
      // the parser isn't closed, as it holds no resources: the text comes from a channel, owned by the scope
      val records = adaptExceptions(format.parse(ChannelReader(data.runToChannel())).iterator())
      body(
        new Iterator[CSVRecord]:
          def hasNext: Boolean = adaptExceptions(records.hasNext)
          def next(): CSVRecord = adaptExceptions(records.next())
      )

  private def adaptExceptions[T](body: => T): T =
    try body
    catch case e: Throwable => adaptAndRethrow(e)

  private def adaptAndRethrow(e: Throwable): Nothing =
    e match
      // a failure of the flow producing the text
      case ChannelClosedException.Error(reason)          => throw reason
      case u: UncheckedIOException if u.getCause != null => adaptAndRethrow(u.getCause)
      case c: CSVException                               => throw MalformedCsvException(c.getMessage, c)
      case other                                         => throw other
end apache
