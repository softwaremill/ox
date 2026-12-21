package ox.flow.csv.internal

import org.apache.commons.csv.{CSVException, CSVFormat, CSVRecord}
import ox.channels.{BufferCapacity, ChannelClosedException}
import ox.flow.Flow
import ox.flow.csv.MalformedCsvException
import ox.flow.csv.codec.{NullT, RawRow}
import ox.unsupervised

import java.io.{Closeable, StringWriter, UncheckedIOException}
import java.util.concurrent.atomic.AtomicInteger
import scala.util.control.NonFatal

/** Everything that touches Apache Commons CSV. */
private[csv] object apache:

  def plainRowOf(record: CSVRecord): RawRow.Plain = RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(record.values()))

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
      withRecords(format, data)(_.foreach(emit.apply))

  /** Parses the text, emitting at most one element: the first record, along with a flow of the remaining ones.
    *
    * The remaining records are read from the same parser, which is closed once `emit` returns. Hence that flow can be run only once, while
    * the first record is being emitted; otherwise it throws an `IllegalStateException`.
    */
  def parseFirstAndRest(format: CSVFormat, data: Flow[String], skipFirst: Boolean)(using
      BufferCapacity
  ): Flow[(CSVRecord, Flow[CSVRecord])] =
    Flow.usingEmit: emit =>
      withRecords(format, data): records =>
        if skipFirst && records.hasNext then records.next(): Unit
        if records.hasNext then
          val first = records.next()
          val state = AtomicInteger(Fresh)
          val rest = Flow.usingEmit[CSVRecord]: emitRecord =>
            if !state.compareAndSet(Fresh, Running) then
              throw IllegalStateException(
                "The rows of a headed CSV flow can be run only once, and only within the function that receives the header"
              )
            records.foreach(emitRecord.apply)
          try emit((first, rest))
          finally state.set(Closed)
        end if

  private val Fresh = 0
  private val Running = 1
  private val Closed = 2

  def printRows(format: CSVFormat, rows: Flow[RawRow[String | NullT]]): Flow[String] =
    Flow.usingEmit: emit =>
      val buffer = StringWriter()
      val printer = adaptExceptions(format.print(buffer))
      var failure: Throwable = null
      try
        rows.runToEmit: row =>
          adaptExceptions(printer.printRecord(toApacheCells(row)*))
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

  private def withRecords[U](format: CSVFormat, data: Flow[String])(body: Iterator[CSVRecord] => U)(using BufferCapacity): U =
    // the parser runs on the calling thread, as `emit` must be called from it; the text is produced in a fork
    unsupervised:
      val parser = adaptExceptions(format.parse(ChannelReader(data.runToChannel())))
      var failure: Throwable = null
      try
        val records = parser.iterator()
        body(new Iterator[CSVRecord]:
          def hasNext: Boolean = adaptExceptions(records.hasNext)
          def next(): CSVRecord = adaptExceptions(records.next()))
      catch
        case e: Throwable =>
          failure = e
          throw e
      finally closeSuppressing(parser, failure)
      end try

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
      case ChannelClosedException.Error(reason)          => throw reason
      case u: UncheckedIOException if u.getCause != null => adaptAndRethrow(u.getCause)
      case c: CSVException                               => throw MalformedCsvException(c.getMessage, c)
      case other                                         => throw other
end apache
