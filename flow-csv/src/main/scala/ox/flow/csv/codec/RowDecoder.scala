package ox.flow.csv.codec

import scala.annotation.implicitNotFound
import scala.deriving.Mirror

/** Decodes a record into a typed value, reading the cells by their position. Failures are reported by throwing an exception.
  *
  * Derived for case classes (with a single parameter list), for records of type [[RawRow.Plain]] and [[RawRow.Nullable]]: the n-th cell is
  * decoded into the n-th field, and surplus cells are ignored. Each field needs a [[Decoder]]; for [[RawRow.Nullable]] records, also a
  * [[NullFallback]]. A field without a cell gets its default value, or the value of a [[MissingDataFallback]] if one is in scope; otherwise
  * decoding fails.
  */
// Row is invariant, as it determines whether null cells must be handled
@implicitNotFound(
  "No RowDecoder[${Row}, ${T}] available. Decoders are derived for case classes, for records of type RawRow.Plain or RawRow.Nullable. " +
    "In code which is generic in the record type, require a RowDecoder[${Row}, ${T}] parameter."
)
trait RowDecoder[Row, +T]:
  def decodeRow(row: Row): T

  def map[U](f: T => U): RowDecoder[Row, U] = row => f(decodeRow(row))
end RowDecoder

object RowDecoder:
  inline given plain: [T] => (m: Mirror.ProductOf[T]) => RowDecoder[RawRow.Plain, T] =
    internal.DerivedRowDecoder.derive[T](nullable = false).positional

  inline given nullable: [T] => (m: Mirror.ProductOf[T]) => RowDecoder[RawRow.Nullable, T] =
    internal.DerivedRowDecoder.derive[T](nullable = true).positional

/** Creates a [[RowDecoder]] once the header of the CSV file is known, e.g. to read the cells by the column names.
  *
  * Derived for case classes: each field is read from the column with the same name (the first one, if the name is repeated). Columns which
  * don't correspond to any field are ignored. Fields without a column are handled as missing cells, see [[RowDecoder]].
  */
@implicitNotFound(
  "No HeaderDecoder[${Row}, ${T}] available. Decoders are derived for case classes, for records of type RawRow.Plain or RawRow.Nullable. " +
    "In code which is generic in the record type, require a HeaderDecoder[${Row}, ${T}] parameter."
)
trait HeaderDecoder[Row, +T]:
  def forHeader(header: Row): RowDecoder[Row, T]

object HeaderDecoder:
  /** Ignores the header, decoding by position. */
  def positional[Row, T](decoder: RowDecoder[Row, T]): HeaderDecoder[Row, T] = _ => decoder

  inline given plain: [T] => (m: Mirror.ProductOf[T]) => HeaderDecoder[RawRow.Plain, T] =
    internal.DerivedRowDecoder.derive[T](nullable = false).byHeader

  inline given nullable: [T] => (m: Mirror.ProductOf[T]) => HeaderDecoder[RawRow.Nullable, T] =
    internal.DerivedRowDecoder.derive[T](nullable = true).byHeader
end HeaderDecoder
