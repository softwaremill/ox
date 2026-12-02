package ox.flow.csv.format

import ox.flow.csv.Header
import ox.flow.csv.format.internal.macros.fieldLabels

import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Decides how to treat a file's first record (after potential comments).
  *
  * Invariant in `Out` on purpose. `Out` is not only what [[decode]] returns, it is how a format picks the shape it parses to, so the
  * three cases have to be told apart exactly: covariance would make a mode with `Out = Header` match a query for the union too, and
  * one with `Out = Nothing` match every query, each classified by whichever test happened to run first.
  */
trait HeaderMode[T, Out <: T | Header]:
  /** @param cells
    *   the first record's raw cells, `null` where the format's null string matched if any.
    * @param decodeRow
    *   decodes a record as data, throwing if it does not fit `T`
    */
  def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Out
end HeaderMode

object HeaderMode:

  /** The first record is data, whatever it looks like - the shape `ForceData` parses to.
    *
    * Its own type, not just an instance, so a format that never has a header can ask for exactly this and no other.
    */
  final class ForceData[T] private () extends HeaderMode[T, T]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): T = decodeRow(cells)

  object ForceData:
    given [T] => ForceData[T] = ForceData[T]()

  /** The first record is the header, even where it would have parsed as data - the shape `ForceHeaderSized` parses to.
    *
    * A header is as wide as the record it came from. Where `size` says otherwise it is squared to that instead, which is what a
    * decoder that knows `T`'s arity asks for: a header then has a name per field whatever the file holds. `T` itself is not
    * consulted, so a parse into something with no arity - a union carrying failures, a sum type - has a header all the same.
    */
  final class ForceHeaderSized[T] @scala.annotation.publicInBinary private (size: Option[Int]) extends HeaderMode[T, Header]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Header =
      val names = cells.map(c => if c == null then "" else c.nn)
      Header(size.fold(names.toSeq)(n => names.padTo(n, "").take(n).toSeq))

  /** The fallback for a `T` with no product shape, below [[ForceHeaderSized.fromProduct]] in priority. */
  sealed trait LowPriorityForceHeaderSized:
    given ofAnyWidth: [T] => ForceHeaderSized[T] = ForceHeaderSized.ofRecordWidth[T]

  object ForceHeaderSized extends LowPriorityForceHeaderSized:
    /** Squared to `T`'s arity where it has one. */
    inline given fromProduct: [T] => (mir: ProductOf[T]) => ForceHeaderSized[T] =
      ForceHeaderSized[T](Some(fieldLabels[T](using mir).length))

    /** As wide as the record, for a `T` with no arity to square to. */
    def ofRecordWidth[T]: ForceHeaderSized[T] = ForceHeaderSized[T](None)

  /** Tries the first record as data and falls back to a header when it does not fit - the shape `DataOrElseHeader` parses to.
    *
    * A non-fatal failure is the signal, so a row that happens to parse as data is data: a header of all-`String` names over an
    * all-`String` `T` is indistinguishable from a data row and is read as one.
    *
    * `probe` is what decides, and it is not the decoder the rows go through. A decoder that answers with its failures rather than
    * throwing them - see [[ox.flow.csv.codec.CsvRowDecoder.attempting]] - would call every first record data, since it never fails;
    * the probe throws, so the question can still be asked. Where the rows' decoder throws anyway the two are the same.
    */
  final class DataOrElseHeader[T] private (asHeader: ForceHeaderSized[T], probe: Option[IArray[String | Null] => Any])
      extends HeaderMode[T, Header | T]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Header | T =
      try
        probe.foreach(_.apply(cells))
        decodeRow(cells)
      catch case NonFatal(_) => asHeader.decode(cells, decodeRow)

  object DataOrElseHeader:
    given [T] => (asHeader: ForceHeaderSized[T]) => DataOrElseHeader[T] = DataOrElseHeader[T](asHeader, None)

    /** Decides with `probe` rather than with the rows' own decoder. */
    def probingWith[T](asHeader: ForceHeaderSized[T], probe: IArray[String | Null] => Any): DataOrElseHeader[T] =
      DataOrElseHeader[T](asHeader, Some(probe))
end HeaderMode
