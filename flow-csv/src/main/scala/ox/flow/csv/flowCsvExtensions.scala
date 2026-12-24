package ox.flow.csv

import ox.channels.BufferCapacity
import ox.flow.Flow
import ox.flow.csv.codec.{RawRow, RowEncoder}
import ox.flow.csv.codec.internal.DerivedRowEncoder

import scala.deriving.Mirror

extension (flow: Flow[String])
  /** Decodes CSV text, split into arbitrary chunks, as described by `decoding`:
    * {{{
    * Flow.fromFile(path).decodeStringUtf8.decodeCsv(CsvFormat.Default.firstLineAsHeader.decodeHeaderAware[Person])
    * }}}
    */
  def decodeCsv[Out](decoding: CsvDecoding[Out])(using BufferCapacity): Out = decoding.run(flow)
end extension

extension [T](flow: Flow[T])
  /** Encodes the values as CSV text, one string per record, without a header. */
  def encodeCsv[Row <: RawRow.Nullable](format: CsvFormat[Row])(using encoder: RowEncoder[T, Row]): Flow[String] =
    format.writeCsv(flow.map(encoder.encodeRow))

  /** Precedes the values with the given header, e.g. to encode them using [[encodeCsv]]. */
  def withCsvHeader(name: String, names: String*): HeadedCsvFlow[RawRow.Plain, T] = HeadedCsvFlow(RawRow.NonEmpty.of(name, names*), flow)

  /** Precedes the values with a header consisting of the names of the fields of `T`. */
  inline def withCsvFieldHeader(using m: Mirror.ProductOf[T]): HeadedCsvFlow[RawRow.Plain, T] =
    val names = DerivedRowEncoder.fieldLabels[T]
    HeadedCsvFlow(if names.isEmpty then RawRow.Empty else RawRow.NonEmpty.unsafe(names), flow)
end extension

extension [H, T](flow: HeadedCsvFlow[H, T])
  /** Encodes the header followed by the values as CSV text, one string per record.
    *
    * The header is written as is: the cells of the values aren't reordered to match it. A derived [[RowEncoder]] writes them in the order
    * of the fields.
    */
  def encodeCsv[Row <: RawRow.Nullable](format: HeadedCsvFormat[Row])(using header: H <:< Row, encoder: RowEncoder[T, Row]): Flow[String] =
    format.writeCsv(flow.mapHeader(header).mapRows(encoder.encodeRow))
end extension
