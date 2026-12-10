package ox.flow.csv.codec

import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException

/** Decodes one CSV record.
  *
  * `In` is the record as the format hands it over, and so what the decoder must be ready for: `IArray[String]` for a square row of
  * plain cells, `RawRow[String | NullT]` where the format defines a null string, and
  * `Comment | IArray[String]` where comments reach the rows. Contravariant, so a decoder written for more than a format produces
  * is accepted where it is not needed, and one written for less is refused - which is what the settings used to declare, now
  * checked rather than asserted.
  *
  * `Out` is what a row decodes to. A decoder that carries its failures rather than throwing them says so in `Out` itself -
  * `Either[RowDecodeException, T]` is one such, and nothing here requires it: a decoder free to throw answers with `T`. The
  * failure is not an axis of the trait, because a format reads neither it nor the success, only passes on what arrived.
  */
trait RowDecoder[-In, +Out]:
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
  def contramap[In2](f: In2 => In): RowDecoder[In2, Out] = row => self.decodeRow(f(row))

  
/** A decoder that knows what the fields it reads are called.
  *
  * Its own type because the knowledge cannot be added to a decoder afterwards: [[RowDecoder.contramap]] reshapes what
  * arrives and reaches neither what a decoder holds nor what it does, so a decoder that matches a file's columns to its
  * fields is one built knowing their names rather than one adapted into knowing them. Only a derivation has them to begin
  * with - a decoder written for an arbitrary type has no fields to name.
  *
  * What it buys is that matching by name can be asked for in a signature: a method that promises a file's columns reach the
  * right fields takes one of these, and a decoder that could not keep that promise does not fit.
  */
/** What the fields of `T` are called.
  *
  * Keyed on the type rather than on a decoder, because the names belong to `T` and not to any one thing done with it: a
  * printer writing a header row wants them as much as a decoder matching a file's columns does, and neither should have to
  * go through the other to ask. Only a derivation has them to begin with - a type with no fields has nothing to name - but
  * an instance written by hand is a type's owner saying what its columns are called, which is theirs to say.
  */
trait Labelled[T]:
  /** The same labels as [[fieldNames]], as a tuple of singleton string types.
    *
    * A member rather than a parameter: it is not what a caller chooses, and most uses never mention it. What it buys is
    * that a high-level API can check a column name against the target's fields while it is being written, rather than
    * failing on the file that turns out not to have it.
    */
  type Names <: Tuple

  /** What the fields are called, in the order they are read.
    *
    * Matching a file's columns against these is what turns a name into a position: `fieldNames(i)` names the field a
    * decoder reads at `i`, the same `i` its per-field tables are keyed by.
    */
  def fieldNames: IArray[String]

/** A decoder that also knows what the fields it reads are called.
  *
  * An intersection and not a type of its own: the two are separate capabilities, and a method needing both says so by
  * asking for both. [[RowDecoder.contramap]] reaches neither - it reshapes what arrives, so a decoder that matches a
  * file's columns to its fields is one built knowing their names rather than one adapted into knowing them.
  */
type LabelledDecoder[-In, +Out, L] = RowDecoder[In, Out] & Labelled[L]

object RowDecoder:
  /** The decoder this library derives from a product's shape.
    *
    * Its own type rather than a plain [[RowDecoder]], because it knows `T`'s arity: a row wider than `T` is only a question
    * that can be asked where the width is known, so the surplus combinators live here and not on the trait. A decoder written for
    * an arbitrary `T` has no arity to exceed - it is handed the row as it came and decides for itself what to do with what is past
    * its last field.
    *
    * Sealed: only this library derives one, since only a derivation can say truthfully what `size` is.
    */
  private[csv] sealed trait Default[In, T]
      extends RowDecoder[In, Either[RowDecodeException, T]]
      with BuildHeaderBoundDecoder[In, Either[RowDecodeException, T]]
      with Labelled[T]:

    /** The cells of a record of `In`.
      *
      * The one thing this needs of `In` that is not already a row: everything below works on cells, so a record that wraps
      * them - one carrying the comments that preceded it, say - is unwrapped here and nowhere else. Supplied by the
      * derivation, which is what read `In` in the first place.
      */
    protected def cellsOf(record: In): RawRow[String | NullT]

    /** A reader for a file with these column names, matching them against `T`'s field names.
      *
      * The derivation is what can keep that promise - it knows what the fields are called - and the matching is done here
      * rather than per record, so it is done once per file. Reading positionally is still [[decodeRow]]: which of the two a
      * caller gets is which method they call.
      */
    final def build(headers: In): StatefulDecoder[In, In, Either[RowDecodeException, T]] =
      new StatefulDecoder[In, In, Either[RowDecodeException, T]]:
        private val read = decodingBy(columnsFor(cellsOf(headers)))
        def state: In = headers
        def decodeRow(row: In): Either[RowDecodeException, T] = read(cellsOf(row))


    /** How many cells of a row this decoder reads. */
    def size: Int

    /** Reads the first [[size]] cells, throwing where they do not fit. */
    protected def decodeFields(row: RawRow[String | NullT]): T

    /** Reads the fields from wherever `columnOf` says their cells are, throwing where they do not fit.
      *
      * `columnOf(i)` is the index in `row` of the field at `i`, and negative where the file carries no column for it - a
      * fact about the field and not about any cell, since the row may be full width and simply not hold this field
      * anywhere. A field with no column is answered by its [[MissingDataFallback]], the same one a row running out of
      * cells would have reached.
      */
    protected def decodeFieldsBy(row: RawRow[String | NullT], columnOf: IArray[Int]): T


    /** Where each field's cell sits in a file with these column names, or negative where the header names no column for it.
      *
      * Separate from the decoding so that it can be computed once: a header read beside the records rather than with each of
      * them is read once, so this is too - see [[ox.flow.csv.Pipes.decodeHeaderAware]]. A cell that matched the null
      * string names nothing, so a field looking for a name finds no column, as it would for a name the header omits.
      */
    private[csv] final def columnsFor(header: RawRow[String | NullT]): IArray[Int] =
      val idx = header.cells.iterator.zipWithIndex.collect { case (name: String, i) => (name, i) }.toMap
      IArray.from(fieldNames.map(n => idx.getOrElse(n, -1)))

    /** Reads a record through a mapping [[columnsFor]] produced. */
    private[csv] final def decodingBy(columnOf: IArray[Int]): RawRow[String | NullT] => Either[RowDecodeException, T] =
      row =>
        try Right(decodeFieldsBy(row, columnOf))
        catch case e: RowDecodeException => Left(e)

    /** What becomes of the cells past [[size]]. */
    protected def onSurplus: (T, RawRow[String | NullT]) => T

    private[csv] final def decodeOrThrow(row: RawRow[String | NullT]): T =
      val decoded = decodeFields(row)
      if row.size <= size then decoded else onSurplus(decoded, row.drop(size))

    final def decodeRow(row: In): Either[RowDecodeException, T] =
      try Right(decodeOrThrow(cellsOf(row)))
      catch case e: RowDecodeException => Left(e)

    /** The same decoder, ending the flow on a row that does not fit rather than carrying it. */
    def orThrow: In => T = row => decodeOrThrow(cellsOf(row))

    /** Answers a row wider than `T` with `f`.
      *
      * Replaces the previous answer rather than wrapping it - the fields are read once, and the last call is what the surplus
      * meets - so setting the policy twice ends with the second, as setting any property twice should.
      */
    def handlingSurplus(f: (T, RawRow[String | NullT]) => T): Default[In, T] =
      val outer = this
      new Default[In, T]:
        protected def cellsOf(record: In): RawRow[String | NullT] = outer.cellsOf(record)
        def size: Int = outer.size
        def fieldNames: IArray[String] = outer.fieldNames
        protected def decodeFields(row: RawRow[String | NullT]): T = outer.decodeFields(row)
        protected def decodeFieldsBy(row: RawRow[String | NullT], columnOf: IArray[Int]): T =
          outer.decodeFieldsBy(row, columnOf)
        protected def onSurplus: (T, RawRow[String | NullT]) => T = f

    /** Drops the cells past `T`'s last field, whatever they hold. The default, so this only says it again. */
    def ignoreSurplus: Default[In, T] = handlingSurplus((decoded, _) => decoded)

    /** Fails a record that carries cells past `T`'s last field.
      *
      * The opt-out: a record wider than the target is dropped to, not refused, because a file holding more than this
      * reading asks for is the ordinary case - the same one a header naming a column no field wants produces. Where the
      * width is meant to be the target's exactly, this says so and a wider record fails instead.
      */
    def refusingSurplus: Default[In, T] = handlingSurplus: (_, surplusCells) =>
      throw RowDecodeException(
        Nil,
        -1,
        IArray.empty,
        RowDecodeException.SurplusDecodeException(
          RowDecodeException.SurplusDecodeException.TooManyColumns(size, size + surplusCells.size)
        )
      )
  end Default

  /** Builds a [[Default]] from a decode function and the arity it reads, for this library's own derivation.
    *
    * In this file because [[Default]] is sealed: the derivation lives in `codec.internal` and reaches its instance through here
    * rather than by extending the trait from another file.
    */
  @scala.annotation.publicInBinary private[csv] def defaultOf[In, T](rowSize: Int, names: IArray[String], cells: In => RawRow[String | NullT])(
      decode: RawRow[String | NullT] => T,
      decodeBy: (RawRow[String | NullT], IArray[Int]) => T,
      surplus: (T, RawRow[String | NullT]) => T
  ): Default[In, T] =
    new Default[In, T]:
      protected def cellsOf(record: In): RawRow[String | NullT] = cells(record)
      def size: Int = rowSize
      def fieldNames: IArray[String] = names
      protected def decodeFields(row: RawRow[String | NullT]): T = decode(row)
      protected def decodeFieldsBy(row: RawRow[String | NullT], columnOf: IArray[Int]): T = decodeBy(row, columnOf)
      protected def onSurplus: (T, RawRow[String | NullT]) => T = surplus

  /** The decoder for a product, at whatever row type the dialect hands over.
    *
    * In implicit scope, so a predefined format finds it without an import. `In` is the dialect's row rather than one fixed type,
    * and the fallbacks each field needs follow from it - see [[internal.DerivedRowDecoder]].
    */
  /** The decoder this library derives, refusing a field that has no cell rather than filling it.
    *
    * As [[derived]] but asking no [[MissingDataFallback]] of any field: a row shorter than the target, or a field the file's
    * header names no column for, fails the row. Summoned explicitly, since which of the two a dialect wants is not something
    * the row type says - both readings are legitimate for the same file.
    *
    * A cell that matched the null string is a different question and still goes to the field's [[NullFallback]].
    */
  inline def derivedThrowingOnMissing[In, T](using mir: scala.deriving.Mirror.ProductOf[T])
      : RowDecoder[In, Either[RowDecodeException, T]] & BuildHeaderBoundDecoder[In, Either[RowDecodeException, T]] =
    internal.DerivedRowDecoder.deriveThrowOnMissingFor[In, T]

  /** The decoder for a product, at whatever row type the dialect hands over.
    *
    * Both faces of the one derivation: read positionally it is a [[RowDecoder]], read against a header it is a builder,
    * and which a caller gets is which method they call. The intersection is also what pins `In` - `BuildHeaderBoundDecoder`
    * is `BuildStatefulDecoder[In, In, Out]`, whose `S` is invariant, so the row type is fixed exactly rather than left to
    * widen past what the derivation can read.
    *
    * Bounded to a bare record, because that is what it reads: a record carrying the comments that preceded it is read by
    * [[commented]], composed over this one, and the bound is what keeps the two from both matching. The bound is on the
    * record and not on what its cells hold - which cells a dialect produces is its own business, and `cellsOfIn` is what
    * refuses a row this derivation cannot read. The bound is on the
    * record and not on its cells - what a cell may hold is the dialect's business, and `cellsOfIn` is what refuses a row
    * this derivation cannot read.
    */
  /** Reads a record that may carry the comments that preceded it, by whatever reads the record alone.
    *
    * The comments are kept: `Out` carries them beside what the record decoded to, so a caller who asked for a dialect
    * that reads comments can see them. Dropping them instead would make a comment marker cost a type parameter and buy
    * nothing - the same `T` a dialect without one produces.
    *
    * Composed rather than derived: nothing about reading comments depends on what a record decodes to, so this wraps any
    * decoder of bare records, one written by hand as readily as one derived. A record that no comment preceded stays the
    * record, which is what the union carries.
    */
  given commented: [Cell, T] => (inner: RowDecoder[RawRow[Cell], T])
      => RowDecoder[RawRow.Commented[RawRow[Cell]], RawRow.Commented[T]] =
    record =>
      record match
        case RawRow.WithComments(comments, row) => RawRow.WithComments(comments, inner.decodeRow(row))
        case row: RawRow[Cell]                  => inner.decodeRow(row)

  inline given derived: [In <: RawRow[String | NullT], T] => (mir: scala.deriving.Mirror.ProductOf[T])
      => RowDecoder[In, Either[RowDecodeException, T]] & BuildHeaderBoundDecoder[In, Either[RowDecodeException, T]] =
    internal.DerivedRowDecoder.deriveFor[In, T]
