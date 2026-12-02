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
    * The record is squared to `T`'s arity: `size` is read off `T` rather than passed in, so a header is as wide as the type it
    * heads whatever the file holds.
    */
  final class ForceHeaderSized[T] @scala.annotation.publicInBinary private (size: Int) extends HeaderMode[T, Header]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Header =
      Header(cells.map(c => if c == null then "" else c.nn).padTo(size, "").take(size).toSeq)

  object ForceHeaderSized:
    inline given [T] => (mir: ProductOf[T]) => ForceHeaderSized[T] = ForceHeaderSized[T](fieldLabels[T](using mir).length)

  /** Tries the first record as data and falls back to a header when it does not fit - the shape `DataOrElseHeader` parses to.
    *
    * A non-fatal failure from `decodeRow` is the signal, so a row that happens to parse as data is data: a header of all-`String` names
    * over an all-`String` `T` is indistinguishable from a data row and is read as one.
    */
  final class DataOrElseHeader[T] private (asHeader: ForceHeaderSized[T]) extends HeaderMode[T, Header | T]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T): Header | T =
      try summon[ForceData[T]].decode(cells, decodeRow)
      catch case NonFatal(_) => asHeader.decode(cells, decodeRow)

  object DataOrElseHeader:
    given [T] => (asHeader: ForceHeaderSized[T]) => DataOrElseHeader[T] = DataOrElseHeader[T](asHeader)
end HeaderMode
