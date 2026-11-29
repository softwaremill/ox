package ox.flow.csv.format

import ox.flow.csv.Header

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
    * @param fieldNames
    *   `T`'s field names, in order.
    */
  def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T, fieldNames: Seq[String]): Out
end HeaderMode

object HeaderMode:

  /** The first record is data, whatever it looks like - the shape `ForceData` parses to.
    *
    * Its own type, not just an instance, so a format that never has a header can ask for exactly this and no other.
    */
  final class ForceData[T] private () extends HeaderMode[T, T]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T, fieldNames: Seq[String]): T = decodeRow(cells)

  object ForceData:
    given [T] => ForceData[T] = ForceData[T]()

  /** The first record is the header, even where it would have parsed as data - the shape `ForceHeader` parses to. */
  final class ForceHeader[T] private () extends HeaderMode[T, Header]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T, fieldNames: Seq[String]): Header =
      Header(cells.map(c => if c == null then "" else c.nn).padTo(fieldNames.size, "").take(fieldNames.size).toSeq)

  object ForceHeader:
    given [T] => ForceHeader[T] = ForceHeader[T]()

  /** Tries the first record as data and falls back to a header when it does not fit - the shape `DataOrElseHeader` parses to.
    *
    * A non-fatal failure from `decodeRow` is the signal, so a row that happens to parse as data is data: a header of all-`String` names
    * over an all-`String` `T` is indistinguishable from a data row and is read as one.
    */
  final class DataOrElseHeader[T] private () extends HeaderMode[T, Header | T]:
    def decode(cells: IArray[String | Null], decodeRow: IArray[String | Null] => T, fieldNames: Seq[String]): Header | T =
      try summon[ForceData[T]].decode(cells, decodeRow, fieldNames)
      catch case NonFatal(_) => summon[ForceHeader[T]].decode(cells, decodeRow, fieldNames)

  object DataOrElseHeader:
    given [T] => DataOrElseHeader[T] = DataOrElseHeader[T]()
end HeaderMode
