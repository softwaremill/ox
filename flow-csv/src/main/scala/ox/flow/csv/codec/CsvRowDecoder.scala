package ox.flow.csv.codec

import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException

/** Decodes one CSV record.
  *
  * `In` is the record as the format hands it over, and so what the decoder must be ready for: `IArray[String]` for a square row of
  * plain cells, `IArray[String | NullT]` where the format defines a null string, [[RaggedArray]] where a row may be short, and
  * `Comment | IArray[String]` where comments reach the rows. Contravariant, so a decoder written for more than a format produces
  * is accepted where it is not needed, and one written for less is refused - which is what the settings used to declare, now
  * checked rather than asserted.
  *
  * `T` is the record a row decodes to, and `E` what it answers with where a row does not fit. The failure is carried rather
  * than thrown, so a reader can tell one from a record without decoding it twice or being handed an exception - which is what
  * lets a format ask whether the first record is data, a question only the answer's shape can settle.
  *
  * `E` is the decoder's own: this library's derivation answers with a [[RowDecodeException]], and a decoder of one's own says
  * what it likes. A format reads neither, so it carries whichever arrived - see the predefined formats, which name `Dec` and
  * take `E` from the decoder they find.
  */
trait CsvRowDecoder[-In, +E, +T]:
  /** Decodes one record, carrying a row that does not fit rather than throwing it. */
  def decodeRow(row: In): Either[E, T]

object CsvRowDecoder:
  /** The decoder this library derives from a product's shape.
    *
    * Its own type rather than a plain [[CsvRowDecoder]], because it knows `T`'s arity: a row wider than `T` is only a question
    * that can be asked where the width is known, so the surplus combinators live here and not on the trait. A decoder written for
    * an arbitrary `T` has no arity to exceed - it is handed the row as it came and decides for itself what to do with what is past
    * its last field.
    *
    * Sealed: only this library derives one, since only a derivation can say truthfully what `size` is.
    */
  sealed trait Default[T] extends CsvRowDecoder[IArray[String | NullT], RowDecodeException, T]:

    /** How many cells of a row this decoder reads. */
    def size: Int

    /** Reads the first [[size]] cells, throwing where they do not fit. */
    protected def decodeFields(row: IArray[String | NullT]): T

    /** What becomes of the cells past [[size]]. */
    protected def onSurplus: (T, IArray[String | NullT]) => T

    private[csv] final def decodeOrThrow(row: IArray[String | NullT]): T =
      val decoded = decodeFields(row)
      if row.length <= size then decoded else onSurplus(decoded, row.drop(size))

    final def decodeRow(row: IArray[String | NullT]): Either[RowDecodeException, T] =
      try Right(decodeOrThrow(row))
      catch case e: RowDecodeException => Left(e)

    /** The same decoder, ending the flow on a row that does not fit rather than carrying it. */
    def orThrow: IArray[String | NullT] => T = decodeOrThrow(_)

    /** Answers a row wider than `T` with `f`.
      *
      * Replaces the previous answer rather than wrapping it - the fields are read once, and the last call is what the surplus
      * meets - so setting the policy twice ends with the second, as setting any property twice should.
      */
    def handlingSurplus(f: (T, IArray[String | NullT]) => T): Default[T] =
      val outer = this
      new Default[T]:
        def size: Int = outer.size
        protected def decodeFields(row: IArray[String | NullT]): T = outer.decodeFields(row)
        protected def onSurplus: (T, IArray[String | NullT]) => T = f

    /** Drops the cells past `T`'s last field, whatever they hold. */
    def ignoreSurplus: Default[T] = handlingSurplus((decoded, _) => decoded)
  end Default

  /** Builds a [[Default]] from a decode function and the arity it reads, for this library's own derivation.
    *
    * In this file because [[Default]] is sealed: the derivation lives in `codec.internal` and reaches its instance through here
    * rather than by extending the trait from another file.
    */
  private[csv] def defaultOf[T](rowSize: Int)(
      decode: IArray[String | NullT] => T,
      surplus: (T, IArray[String | NullT]) => T
  ): Default[T] =
    new Default[T]:
      def size: Int = rowSize
      protected def decodeFields(row: IArray[String | NullT]): T = decode(row)
      protected def onSurplus: (T, IArray[String | NullT]) => T = surplus

  /** The decoder for a product, at whatever row type the dialect hands over.
    *
    * In implicit scope, so a predefined format finds it without an import. `In` is the dialect's row rather than one fixed type,
    * and the fallbacks each field needs follow from it - see [[internal.DerivedRowDecoder]].
    */
  inline given derived: [In, T] => (mir: scala.deriving.Mirror.ProductOf[T]) => CsvRowDecoder[In, RowDecodeException, T] =
    val d = internal.DerivedRowDecoder.deriveFor[In, T]
    row => d.decodeRow(row.asInstanceOf[IArray[String | NullT]])
