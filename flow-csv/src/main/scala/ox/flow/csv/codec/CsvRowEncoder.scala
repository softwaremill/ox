package ox.flow.csv.codec

/** Encodes one `T` into the cells of a CSV record.
  *
  * `S` is the settings the encoder is written for, as it is for [[CsvRowDecoder]]: an instance declaring
  * [[ox.flow.csv.format.HasNullString]] may answer with a `null` cell, and one that does not must not, since a format with no null
  * string has no way to write one back. Nothing checks that an instance honours what it declares.
  *
  * Contravariant in `T`, so an encoder for a wider type prints a narrower one.
  */
trait CsvRowEncoder[S, -T]:
  def encodeRow(value: T): IArray[String | Null]

object CsvRowEncoder:
  /** The encoder derived from `T`'s product shape, as [[CsvRowDecoder.derived]] is for decoding. */
  inline given derived: [S, T] => (mir: scala.deriving.Mirror.ProductOf[T]) => CsvRowEncoder[S, T] =
    internal.DerivedRowEncoder[S, T](
      ox.flow.csv.format.internal.macros.isSubtypeOf[S, ox.flow.csv.format.HasNullString]
    )
