package ox.flow.csv.codec

import scala.deriving.Mirror

/** Decodes a record into a typed value, reading the cells by their position. Failures are reported by throwing an exception.
  *
  * Derived for case classes: the n-th cell is decoded into the n-th field, and surplus cells are ignored. Each field needs a [[Decoder]];
  * when the record admits [[NullT]] cells, also a [[NullFallback]]. A field without a cell gets its default value, or the value of a
  * [[MissingDataFallback]] if one is in scope; otherwise decoding fails.
  */
// Row is invariant, so that the derived given is instantiated with the exact record type, which determines whether null cells must be handled
trait RowDecoder[Row, +T]:
  def decodeRow(row: Row): T

  def map[U](f: T => U): RowDecoder[Row, U] = row => f(decodeRow(row))

object RowDecoder:
  inline given derived: [Row <: RawRow[String | NullT], T] => (m: Mirror.ProductOf[T]) => RowDecoder[Row, T] =
    internal.DerivedRowDecoder.positional[Row, T]

/** Creates a [[RowDecoder]] once the header of the CSV file is known, e.g. to read the cells by the column names.
  *
  * Derived for case classes: each field is read from the column with the same name. Columns which don't correspond to any field are
  * ignored. Fields without a column are handled as missing cells, see [[RowDecoder]].
  */
trait HeaderDecoder[Row, +T]:
  def forHeader(header: Row): RowDecoder[Row, T]

object HeaderDecoder:
  /** Ignores the header, decoding by position. */
  def positional[Row, T](decoder: RowDecoder[Row, T]): HeaderDecoder[Row, T] = _ => decoder

  inline given derived: [Row <: RawRow[String | NullT], T] => (m: Mirror.ProductOf[T]) => HeaderDecoder[Row, T] =
    internal.DerivedRowDecoder.byHeader[Row, T]
