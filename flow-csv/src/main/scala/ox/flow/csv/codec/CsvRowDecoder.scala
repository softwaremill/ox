package ox.flow.csv.codec

import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException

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
    *   if the row does not adhere to [[ox.flow.csv.format.ParserFormat]], for example a `null` where the format defines no null string
    */
  def decodeRow(row: IArray[String | Null]): T

object CsvRowDecoder:
  /** The decoder this library derives from a product's shape.
    *
    * Its own type rather than a plain [[CsvRowDecoder]], because it knows `T`'s arity: a row wider than `T` is only a question that
    * can be asked where the width is known, so the surplus combinators live here and not on the trait. A decoder written for an
    * arbitrary `T` has no arity to exceed - it is handed the row as it came and decides for itself what to do with what is past its
    * last field.
    *
    * Sealed: only this library derives one, since only a derivation can say truthfully what `size` is.
    */
  sealed trait Default[S, T] extends CsvRowDecoder[S, T]:
    /** How many cells of a row this decoder reads. */
    def size: Int

    /** Answers a row wider than `T` with `f`, rather than refusing it.
      *
      * Still a [[Default]], so the arity stays known and a later call replaces this answer rather than wrapping it.
      */
    def handlingSurplus(f: (T, IArray[String | Null]) => T): Default[S, T] =
      val outer = this
      new Default[S, T]:
        def size: Int = outer.size
        def decodeRow(row: IArray[String | Null]): T =
          val decoded = outer.decodeRow(row)
          if row.length <= size then decoded else f(decoded, row.drop(size))

    /** Drops the cells past `T`'s last field, whatever they hold. */
    def ignoreSurplus: Default[S, T] = handlingSurplus((decoded, _) => decoded)

  /** Builds a [[Default]] from a decode function and the arity it reads, for this library's own derivation.
    *
    * In this file because [[Default]] is sealed: the derivation lives in `codec.internal` and reaches its instance through here
    * rather than by extending the trait from another file.
    */
  private[csv] def defaultOf[S, T](rowSize: Int)(decode: IArray[String | Null] => T): Default[S, T] =
    new Default[S, T]:
      def size: Int = rowSize
      def decodeRow(row: IArray[String | Null]): T = decode(row)

  extension [S, T](decoder: CsvRowDecoder[S, T])
    /** The same decoder, with a row that does not fit `T` answered rather than thrown.
      *
      * The failure becomes one of the decoder's own answers, so a format over it parses to `RowDecodeException | T` and a bad row
      * arrives among the good ones instead of ending the flow. Only a [[ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException]]
      * is caught: a malformed file or an unreadable header is not a verdict on one row, and still fails the parse.
      */
    def attempting: CsvRowDecoder[S, RowDecodeException | T] = row =>
      try decoder.decodeRow(row)
      catch case e: RowDecodeException => e

  /** The decoder derived from `T`'s product shape, for a format handed none of its own.
    *
    * In the companion, so it is lowest priority and an instance of one's own wins without being passed. The mirror is required here
    * rather than by the format, so a format over a `T` that is not a product is well typed as soon as a decoder exists for it.
    */
  inline given derived: [S, T] => (mir: scala.deriving.Mirror.ProductOf[T]) => Default[S, T] =
    internal.DerivedRowDecoder.derive[S, T]
