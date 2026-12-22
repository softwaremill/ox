package ox.flow.csv.internal

import org.apache.commons.csv.{CSVException, CSVFormat, CSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.Flow
import ox.flow.csv.{CsvEncodeException, MalformedCsvException, QuoteMode}
import ox.flow.csv.codec.{NullT, RawRow}
import ox.{discard, forkUnsupervised, unsupervised}

import java.io.{Closeable, StringWriter, UncheckedIOException}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import java.util.concurrent.locks.ReentrantLock
import scala.util.control.NonFatal

/** Everything that touches Apache Commons CSV. */
private[csv] object apache:

  /** In some quote modes, Apache reports an empty unquoted cell as `null` even without a null string; without one, it's an empty string. */
  def plainRowOf(record: CSVRecord): RawRow.Plain =
    val values = record.values()
    var i = 0
    while i < values.length do
      if values(i) == null then values(i) = ""
      i += 1
    RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(values))

  /** Apache reports a cell matching the null string as `null`; such cells become [[NullT]]. */
  def nullableRowOf(record: CSVRecord): RawRow.Nullable =
    val values = record.values()
    if !values.contains(null) then RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(values))
    else
      // a new array: the one Apache returns is a String[], which can't hold NullT
      val cells = new Array[String | NullT](values.length)
      var i = 0
      while i < values.length do
        val v = values(i)
        cells(i) = if v == null then NullT else v
        i += 1
      RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(cells))
    end if
  end nullableRowOf

  /** Parses the text, emitting every record, the first one included. */
  def parseRecords(format: CSVFormat, data: Flow[String])(using BufferCapacity): Flow[CSVRecord] =
    Flow.usingEmit: emit =>
      withRecords(format, data)((records, _) => records.foreach(emit.apply))

  /** Parses the text, emitting at most one element: the first record, along with a flow of the remaining ones.
    *
    * The remaining records are read from the same parser, which is closed once `emit` returns. Hence that flow can be run only once, while
    * the first record is being emitted. Running it again, or reading a record after `emit` returns (e.g. from another thread), throws an
    * `IllegalStateException`.
    */
  def parseFirstAndRest(format: CSVFormat, data: Flow[String], skipFirst: Boolean)(using
      BufferCapacity
  ): Flow[(CSVRecord, Flow[CSVRecord])] =
    Flow.usingEmit: emit =>
      withRecords(format, data): (records, abort) =>
        if skipFirst && records.hasNext then records.next().discard
        if records.hasNext then
          val first = records.next()
          val started = AtomicBoolean(false)
          // guards the parser: no record is read once it's closed, and it's not closed while a record is read
          val lock = ReentrantLock()
          var closed = false
          def guarded[T](read: => T): T =
            lock.lock()
            try
              if closed then throw rowsOutOfScope
              read
            finally lock.unlock()

          val rest = Flow.usingEmit[CSVRecord]: emitRecord =>
            if !started.compareAndSet(false, true) then throw rowsOutOfScope
            while guarded(records.hasNext) do emitRecord(guarded(records.next()))

          try emit((first, rest))
          finally
            // a read in progress (e.g. in another thread) holds the lock while waiting for more text: it must be failed first
            abort(rowsOutOfScope)
            lock.lock()
            try closed = true
            finally lock.unlock()
          end try
        end if

  private def rowsOutOfScope = IllegalStateException(
    "The rows of a headed CSV flow can be run only once, and only within the function that receives the header"
  )

  def printRows(format: CSVFormat, settings: CsvSettings, rows: Flow[RawRow[String | NullT]]): Flow[String] =
    Flow.usingEmit: emit =>
      val check = WriteCheck(settings)
      val buffer = StringWriter()
      val printer = adaptExceptions(format.print(buffer))
      var failure: Throwable = null
      try
        rows.runToEmit: row =>
          val cells = toApacheCells(row)
          check(cells)
          adaptExceptions(printer.printRecord(cells*))
          emit(buffer.toString)
          buffer.getBuffer.setLength(0)
      catch
        case e: Throwable =>
          failure = e
          throw e
      finally closeSuppressing(printer, failure)
      end try

  /** Apache writes the null string for a `null` cell. */
  private def toApacheCells(row: RawRow[String | NullT]): Array[AnyRef] =
    val cells = row.cells
    val result = new Array[AnyRef](cells.length)
    var i = 0
    while i < cells.length do
      result(i) = cells(i) match
        case NullT     => null
        case s: String => s
      i += 1
    result
  end toApacheCells

  /** Rejects records which would be read back differently, instead of writing them. */
  private class WriteCheck(settings: CsvSettings):
    import settings.*

    private val quoted = quote.isDefined
    // all cells are strings, so in these modes every non-null cell is quoted
    private val quotesEveryString =
      quoted && quoteMode.exists(m => m == QuoteMode.All || m == QuoteMode.AllNonNull || m == QuoteMode.NonNumeric)
    // in these modes, a quoted cell is never read as null
    private val quotedIsNeverNull = quoted && quoteMode.exists(m => m == QuoteMode.AllNonNull || m == QuoteMode.NonNumeric)
    // otherwise, Apache quotes a non-empty cell only if it contains special characters, or starts with a character up to '#'
    private val quotesCommentMarker =
      quotesEveryString || (quoted && !quoteMode.contains(QuoteMode.Never) && commentMarker.exists(_ <= '#'))
    private val quotesEmptyFirstCell = quoted && !quoteMode.contains(QuoteMode.Never)
    private val canWriteSpecial = quoted || escape.isDefined

    def apply(cells: Array[AnyRef]): Unit =
      if cells.isEmpty then fail(-1, "a record with no cells can't be written, as it would be read back as an empty line")
      if cells.length == 1 && ignoreEmptyLines && writtenAsEmpty(cells(0)) then
        fail(0, "the record would be written as an empty line, which is ignored when reading")
      var i = 0
      while i < cells.length do
        cells(i) match
          case s: String =>
            if !canWriteSpecial && s.exists(c => c == delimiter || c == '\n' || c == '\r') then
              fail(i, "the cell contains the delimiter or a line break, but the format has neither a quote nor an escape character")
            // when never quoting, Apache escapes the delimiter and line breaks, but not the quote character
            if quoteMode.contains(QuoteMode.Never) && quote.exists(q => s.contains(q)) then
              fail(i, "the cell contains the quote character, which is written as is, as the format never quotes")
            // Apache trims the cells when writing, too
            if trim && CsvSettings.hasSurroundingWhitespace(s) then
              fail(i, "the cell has leading or trailing whitespace, which the format trims")
            if ignoreSurroundingSpaces && !quotesEveryString && CsvSettings.hasSurroundingWhitespace(s) then
              fail(i, "the cell has leading or trailing whitespace, which the format ignores in unquoted cells")
            if !quotedIsNeverNull && nullString.contains(s) then
              fail(i, "the cell equals the null string, so it would be read back as null")
            if i == 0 && !quotesCommentMarker && commentMarker.exists(m => s.headOption.contains(m)) then
              fail(i, "the record starts with the comment marker, so it would be read back as a comment")
          case _ => ()
        end match
        i += 1
      end while
    end apply

    private def writtenAsEmpty(cell: AnyRef): Boolean = cell match
      case s: String => s.isEmpty && !quotesEmptyFirstCell
      case _         => nullString.contains("")

    private def fail(column: Int, reason: String): Nothing = throw CsvEncodeException(s"Cannot write column $column: $reason", column, None)
  end WriteCheck

  /** Runs `body` with the records parsed from `data`, and a function which aborts parsing: a read in progress, and any further ones, fail
    * with the given exception.
    */
  private def withRecords[U](format: CSVFormat, data: Flow[String])(body: (Iterator[CSVRecord], Throwable => Unit) => U)(using
      BufferCapacity
  ): U =
    // the parser runs on the calling thread, as `emit` must be called from it; the text is produced in a fork
    unsupervised:
      val text = BufferCapacity.newChannel[String]
      // unlike closing the channel with an error, this keeps the text sent before the failure readable
      val upstreamFailure = AtomicReference[Throwable]()
      forkUnsupervised {
        try data.runForeach(text.send)
        catch
          case e: Throwable =>
            upstreamFailure.set(e)
            if e.isInstanceOf[InterruptedException] then throw e
        // whatever the failure, the parser must learn that no more text will arrive; this never blocks, nor is interrupted
        finally text.doneOrClosed().discard
      }.discard
      // unlike `done`, closing with an error also unblocks the producer, if it's waiting to send
      val abort: Throwable => Unit = reason => text.errorOrClosed(reason).discard

      val escape = Option(format.getEscapeCharacter).map(_.charValue)
      val parser = adaptExceptions(format.parse(ChannelReader(text, upstreamFailure, escape)))
      var failure: Throwable = null
      try
        val records = parser.iterator()
        body(
          new Iterator[CSVRecord]:
            def hasNext: Boolean = adaptExceptions(records.hasNext)
            def next(): CSVRecord = adaptExceptions(records.next())
          ,
          abort
        )
      catch
        case e: Throwable =>
          failure = e
          throw e
      finally
        // before the scope ends, interrupting the producer and waiting for it
        abort(ParsingEnded)
        closeSuppressing(parser, failure)
      end try

  private object ParsingEnded extends RuntimeException("Parsing ended", null, false, false)

  /** Closes `closeable`, attaching a close failure to `cause` (if any) rather than replacing it. */
  def closeSuppressing(closeable: Closeable, cause: Throwable): Unit =
    try closeable.close()
    catch
      case NonFatal(closeException) =>
        if cause == null then adaptAndRethrow(closeException) else cause.addSuppressed(closeException)

  private def adaptExceptions[T](body: => T): T =
    try body
    catch case e: Throwable => adaptAndRethrow(e)

  private def adaptAndRethrow(e: Throwable): Nothing =
    e match
      // a failure of the flow producing the text
      case u: UpstreamException                          => throw u.getCause
      case ChannelClosedException.Error(reason)          => throw reason
      case u: UncheckedIOException if u.getCause != null => adaptAndRethrow(u.getCause)
      case c: CSVException                               => throw MalformedCsvException(c.getMessage, c)
      case other                                         => throw other
end apache
