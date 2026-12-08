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
  * `Out` is what a row decodes to. A decoder that carries its failures rather than throwing them says so in `Out` itself -
  * `Either[RowDecodeException, T]` is one such, and nothing here requires it: a decoder free to throw answers with `T`. The
  * failure is not an axis of the trait, because a format reads neither it nor the success, only passes on what arrived.
  */
trait CsvRowDecoder[-In, +Out]:
  self =>
  /** Decodes one record. */
  def decodeRow(row: In): Out

  /** The same decoder, reading a record of a different shape that `f` turns into the one this reads.
    *
    * Contravariance made usable: it adapts what arrives, and nothing else. `f` runs before [[decodeRow]] and sees only its
    * own argument - not what this decoder holds, nor what it does with a record - so a decoder handed a header beside its
    * record is one whose `f` read the header, not one that learned to.
    *
    * Matching a file's columns to a target's fields is therefore past what this reaches, from both sides: `f` cannot ask
    * what the fields are called, and a derived decoder could not answer, having read the names at derivation and kept only
    * what they positioned. A decoder that matches by name is one built against a header rather than adapted into it.
    */
  def contramap[In2](f: In2 => In): CsvRowDecoder[In2, Out] = row => self.decodeRow(f(row))

/** A decoder that is handed the file's header beside each record.
  *
  * Not a type of its own: `In` is the decoder's own parameter, so asking for the names is asking for a different `In`, and a
  * decoder that reads records alone is neither widened nor made to ignore something it was not written for.
  */
/** A record, and the header the file it came from carried.
  *
  * What a decoder is handed where it was written to read the column names: the header is the one the parse split off, shared by
  * every record of that file rather than copied into each, so this is two references and nothing more.
  *
  * Being handed the names is not the same as matching by them. A decoder taking this may read them, ignore them, or read the
  * cells positionally - what it does is its own business, which is why the method that asks for one promises only that the names
  * are there. Matching a file's columns to a target's fields is a promise only a derivation can keep, since only it knows what
  * the fields are called.
  */
final case class WithHeaderContext[+H, +D](header: H, dataRow: D)

type HeaderAwareDecoder[H, D, +Out] = CsvRowDecoder[WithHeaderContext[H, D], Out]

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
