package ox.flow.csv

import org.apache.commons.csv.CSVRecord
import ox.channels.BufferCapacity
import ox.flow.Flow
import ox.flow.csv.codec.{HeaderDecoder, RawRow, RowDecoder}

import scala.util.control.NonFatal

/** Describes how CSV text is decoded into an `Out`, e.g. a `Flow[T]`. Created using [[CsvFormat.decodeNoHeader]] or
  * [[HeadedCsvFormat.decodeHeaderAware]], and run using [[ox.flow.csv.decodeCsv]] or [[ox.flow.csv.decodeCsvLines]].
  *
  * By default, a record which can't be decoded fails the flow with a [[CsvDecodeException]]. Use `attempt` to receive such failures as
  * values instead. Malformed text always fails the flow with a [[MalformedCsvException]].
  */
sealed trait CsvDecoding[+Out]:
  private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): Out

final class NoHeaderDecoding[Row <: RawRow.Nullable, T] private[csv] (format: CsvFormat[Row], decoder: RowDecoder[Row, T])
    extends CsvDecoding[Flow[T]]:
  private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[T] =
    attempt.run(data, perLine).map(_.fold(throw _, identity))

  def attempt: CsvDecoding[Flow[Either[CsvDecodeException, T]]] = new CsvDecoding:
    private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[Either[CsvDecodeException, T]] =
      format.records(data, perLine).map(CsvDecoding.decodeRecord(format, decoder, _))
end NoHeaderDecoding

final class HeaderAwareDecoding[Row <: RawRow.Nullable, T] private[csv] (format: CsvFormat[Row], decoder: HeaderDecoder[Row, T])
    extends CsvDecoding[Flow[T]]:
  private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[T] =
    attempt.run(data, perLine).map(_.fold(throw _, identity))

  def attempt: CsvDecoding[Flow[Either[CsvDecodeException, T]]] = new CsvDecoding:
    private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): Flow[Either[CsvDecodeException, T]] =
      keepInputHeader.attempt.run(data, perLine).dropHeader

  /** Also provides the header, as parsed. */
  def keepInputHeader: KeepingHeaderDecoding[Row, T] = KeepingHeaderDecoding(format, decoder)
end HeaderAwareDecoding

final class KeepingHeaderDecoding[Row <: RawRow.Nullable, T] private[csv] (format: CsvFormat[Row], decoder: HeaderDecoder[Row, T])
    extends CsvDecoding[HeadedCsvFlow[Row, T]]:
  private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): HeadedCsvFlow[Row, T] =
    attempt.run(data, perLine).mapRows(_.fold(throw _, identity))

  def attempt: CsvDecoding[HeadedCsvFlow[Row, Either[CsvDecodeException, T]]] = new CsvDecoding:
    private[csv] def run(data: Flow[String], perLine: Boolean)(using BufferCapacity): HeadedCsvFlow[Row, Either[CsvDecodeException, T]] =
      HeadedCsvFlow.fromFlow(format.headedRecords(data, perLine).map { (headerRecord, records) =>
        val header = format.rowOf(headerRecord)
        val rowDecoder = decoder.forHeader(header)
        (header, records.map(CsvDecoding.decodeRecord(format, rowDecoder, _)))
      })
end KeepingHeaderDecoding

private[csv] object CsvDecoding:
  def decodeRecord[Row <: RawRow.Nullable, T](
      format: CsvFormat[Row],
      decoder: RowDecoder[Row, T],
      record: CSVRecord
  ): Either[CsvDecodeException, T] =
    val row = format.rowOf(record)
    try Right(decoder.decodeRow(row))
    catch
      case e: CsvDecodeException => Left(e.at(record.getRecordNumber))
      case NonFatal(e)           => Left(CsvDecodeException(record.getRecordNumber, row.cells, Nil, e))
  end decodeRecord
end CsvDecoding
