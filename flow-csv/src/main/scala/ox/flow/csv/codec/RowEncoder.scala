package ox.flow.csv.codec

import scala.deriving.Mirror

/** Encodes a typed value into a record.
  *
  * `Row` is [[RawRow.Plain]] for formats without a null string, and [[RawRow.Nullable]] for formats which define one. Derived for case
  * classes, using an [[Encoder]] for each field.
  */
trait RowEncoder[-T, Row]:
  def encodeRow(value: T): Row

  def contramap[U](f: U => T): RowEncoder[U, Row] = value => encodeRow(f(value))

object RowEncoder:
  inline given plain: [T] => (m: Mirror.ProductOf[T]) => RowEncoder[T, RawRow.Plain] =
    internal.DerivedRowEncoder.derive[T, String]

  inline given nullable: [T] => (m: Mirror.ProductOf[T]) => RowEncoder[T, RawRow.Nullable] =
    internal.DerivedRowEncoder.derive[T, String | NullT]
