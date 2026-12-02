package ox.flow.csv.codec

import ox.flow.csv.format.ParserFormat

/** Decodes one CSV record into `T`.
  *
  * A row is `IArray[String | Null]` of whatever width the record had: `null` where the format's null string matched, and fewer cells
  * than `T` has fields where the record was short. Neither is squared off before it arrives, so an instance of one's own takes the
  * row as it came.
  *
  * `S` is the settings the decoder is written for - the decoder-level part of a format's settings, which says what rows it must be
  * ready for. An instance declaring [[ox.flow.csv.format.HasNullString]] is stating that it handles a `null` cell, and one declaring
  * [[ox.flow.csv.format.HasMissingData]] that it handles a short row; a format hands its rows to a decoder declaring its own
  * settings, so the declaration is the agreement. Nothing checks that an instance honours what it declares - as with [[CsvDecoder]],
  * what a hand-written component does is its author's to get right.
  *
  * [[CsvRowDecoder.derive]] builds the one this library derives from a product's shape, which does check: a field type with no
  * [[NullFallback]] or [[MissingDataFallback]] where the settings call for one is a compile error.
  */
trait CsvRowDecoder[S, +T]:
  /** Decodes one record.
    *
    * @throws ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
    *   if the row does not fit `T`
    * @throws ox.flow.csv.FormatViolationException
    *   if the row does not adhere to [[ParserFormat]], for example a `null` where the format defines no null string
    */
  def decodeRow(row: IArray[String | Null]): T

object CsvRowDecoder:
  /** The decoder derived from `T`'s product shape, for a format that was handed none of its own.
    *
    * Lowest priority, being in the companion, so an instance of one's own wins without having to be passed explicitly. The mirror
    * is required here rather than by the format, so a format over a `T` that is not a product is still well typed - it just needs a
    * decoder written for it.
    */
  inline given derived: [S, T] => (mir: scala.deriving.Mirror.ProductOf[T]) => CsvRowDecoder[S, T] =
    ox.flow.csv.codec.internal.DerivedRowDecoder.derive[S, T]
