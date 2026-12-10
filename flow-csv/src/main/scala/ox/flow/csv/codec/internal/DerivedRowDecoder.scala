package ox.flow.csv.codec.internal

import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.FieldFailure.FieldDecodeException
import ox.flow.csv.codec.{Decoder, RowDecoder, MissingDataFallback, NullFallback, NullT, RawRow}

import scala.annotation.publicInBinary
import scala.compiletime.*
import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Builds the [[RowDecoder]] this library derives from a product's shape.
  *
  * A row is a [[ox.flow.csv.codec.RawRow]] of `String | NullT` cells: Apache yields `null` for cells matching the format's null string, and a row shorter than the field
  * count means the trailing fields are missing. Both are resolved per field: missing -> [[MissingDataFallback]], null -> [[NullFallback]],
  * otherwise [[Decoder]].
  */
@publicInBinary
private[csv] object DerivedRowDecoder:
  import ox.flow.csv.format.internal.macros.fieldLabels

  /** Per-field decoders, already specialised to what the format can produce. */
  private[csv] final class Impl[T](
                                    decoders: IArray[Decoder[Any]],
                                    missing: IArray[MissingDataFallback[Any] | Null],
                                    nulls: IArray[NullFallback[Any] | Null],
                                    mir: ProductOf[T]
  ):
    val size = decoders.length

    /** Reads the field at `field` from the cell at `at`.
      *
      * A [[ox.flow.csv.CsvException]] the component raised itself is kept as it is - it already says what went wrong in the terms
      * the rest of the parse uses - and anything else is wrapped, since what a user-written component throws is not this module's
      * vocabulary.
      *
      * The two are the same only where the row is in field order. Read against a header they are not: the cell is wherever
      * the file put that column, while the decoder, the null fallback and the missing fallback are all the field's own and
      * are keyed by `field`. Taking one index for both reads the right cell with the wrong field's decoder.
      */
    private def decodeFieldAt(row: IArray[String | NullT], field: Int, at: Int): Either[RowDecodeException.FieldFailure, Any] =
      val i = field
      if at < 0 || at >= row.length then
        // no cell at all - the row ran out, or the header names no column for this field. Distinct from a cell that
        // matched the null string, which is NullT and goes to the field's NullFallback below.
        val missingFallback = missing(i)
        if missingFallback == null then Left(RowDecodeException.FieldFailure.UnexpectedMissingColumn(i))
        else
          try Right(missingFallback.nn.missingFallback)
          catch case NonFatal(e) => Left(RowDecodeException.FieldFailure.MissingDecodeException(i, e))
      else
        val cell = row(at)
        if cell == NullT then
          val nullFallback = nulls(i)
          // a cell arrives as `null` only where the format defines a null string, and the fallbacks are summoned for exactly
          // those formats, so a null cell without one cannot come from a parse
          if nullFallback == null then
            throw IllegalStateException(s"null cell at column $i, but this format defines no null string")
          else
            try Right(nullFallback.nn.nullFallback)
            catch case NonFatal(e) => Left(RowDecodeException.FieldFailure.NullDecodeException(i, e))
        else
          try Right(decoders(i).decode(cell.asInstanceOf[String]))
          catch case NonFatal(e) => Left(FieldDecodeException(i, cell.asInstanceOf[String], e))


    /** Reads a row whose cells are not in field order, `columnOf` saying where each field's cell is.
      *
      * `columnOf(i)` is the index in `row` of the field at `i`, or negative where the file carries no column for it. Built
      * once against a header and used for every row of that file, so the names are matched once rather than per record.
      */
    private[csv] def decodeRowBy(row: IArray[String | NullT], columnOf: IArray[Int]): T =
      val result = new Array[Any](size)
      var failures: List[RowDecodeException.FieldFailure] = Nil
      var i = 0
      while i < size do
        val field = decodeFieldAt(row, i, columnOf(i))
        field match
          case Left(e) => failures = e :: failures
          case Right(value) => result(i) = value
        i += 1
      end while

      failures match
        case Nil => mir.fromProduct(Tuple.fromArray(result))
        case all =>
          val inOrder = all.reverse
          throw RowDecodeException(inOrder, -1, row, inOrder.head)
      end match
    end decodeRowBy

    def decodeRow(row: IArray[String | NullT]): T =
      // a local mutable buffer, handed straight to `fromProduct` and never seen again, so it stays an Array
      val result = new Array[Any](size)
      var failures: List[RowDecodeException.FieldFailure] = Nil
      var i = 0
      while i < size do
        decodeFieldAt(row, i, i) match
          case Left(e) => failures = e :: failures
          case Right(value) => result(i) = value
        i += 1
      end while

      failures match
        case Nil => mir.fromProduct(Tuple.fromArray(result))
        case all =>
          val inOrder = all.reverse
          throw RowDecodeException(inOrder, -1, row, inOrder.head)
      end match
    end decodeRow
  end Impl

  /** Builds a row decoder for `T`.
    *
    * A row wider than `T` is refused, unless a combinator on the result says otherwise - see
    * [[ox.flow.csv.codec.RowDecoder.Default.ignoreSurplus]]. Every field of a bad row is read, so the failures arrive together.
    *
    * Every field may be missing, the first included. A short row always has a first cell - an empty line either does not reach us at
    * all or arrives as a single empty cell - but a row read against a header has no cell for a field the header does not name, and
    * nothing stops that being the first one.
    *
    * @param formatHasNullString
    *   whether the format defines a null string. Only then can a cell arrive as `null`, so only then is a [[NullFallback]] required per
    *   field.
    */
  private [csv] inline def apply[In, T](
      inline formatHasNullString: Boolean,
      inline requireMissingFallback: Boolean,
      cells: In => RawRow[String | NullT]
  )(using
      mir: ProductOf[T]
  ): RowDecoder.Default[In, T] =
    type Fields = mir.MirroredElemTypes
    val missing: IArray[MissingDataFallback[Any] | Null] =
      inline if requireMissingFallback then summonMissing[Fields] else noMissing[Fields]
    val nulls: IArray[NullFallback[Any] | Null] =
      inline if formatHasNullString then summonNulls[Fields] else noNulls[Fields]
    val impl = new Impl[T](summonDecoders[Fields], missing, nulls, mir)
    // the cells past the target's last field are dropped, as they are when a header names a column no field wants: a
    // record wider than the target is a file holding more than this reading asks for, which is the same fact either way
    // round. A caller who wants it refused says so - see RowDecoder.Default.refusingSurplus.
    RowDecoder.defaultOf[In, T](impl.size, IArray.from(fieldLabels[T]), cells)(
      row => impl.decodeRow(row.cells),
      (row, columnOf) => impl.decodeRowBy(row.cells, columnOf),
      (decoded, _) => decoded
    )
  end apply

  /** Builds the row decoder for a product `T`.
    *
    * Both readings come from the row type a format hands over rather than from a settings marker: a cell can be `null` only where
    * the format defines a null string, and a row can be short only where the dialect allows it, so the
    * parameter the decoder accepts is what says which fallbacks it needs.
    */
  private[csv] inline def derive[T](using mir: ProductOf[T]): RowDecoder.Default[RawRow[String | NullT], T] =
    apply[RawRow[String | NullT], T](
      formatHasNullString = true,
      requireMissingFallback = true,
      cells = identity
    )

  /** As [[deriveFor]], but a field with no cell fails the row rather than being filled.
    *
    * Asks no [[MissingDataFallback]] of any field, at the cost of refusing what one would have answered: a row that ran out
    * of cells, and a field the file's header names no column for. For a dialect whose rows are always the target's width and
    * whose header always names every field, nothing is given up - and a field that silently became its fallback where that
    * was not expected is worth a failure.
    *
    * A cell that matched the null string is not this: it is `NullT` and goes to the field's [[NullFallback]], which is a
    * different question about a cell that is present.
    */
  private[csv] inline def deriveThrowOnMissingFor[In, T](using mir: ProductOf[T]): RowDecoder.Default[In, T] =
    apply[In, T](
      formatHasNullString = compiletime.summonFrom {
        case _: (RawRow[String | NullT] <:< In) => true
        case _                                  => false
      },
      requireMissingFallback = false,
      cells = cellsOfIn[In]
    )

  /** The decoder for a row of type `In`, with the fallbacks that row can actually require.
    *
    * Both readings come from `In` rather than from a setting: a cell arrives as `null` only where it is one of the row's cell
    * types, and a field is missing only where the row may be short, or where a header names no column for it.
    * A format that produces neither needs no fallback for either, so a strict dialect asks nothing of a field but its decoder.
    */
  private[csv] inline def deriveFor[In, T](using mir: ProductOf[T]): RowDecoder.Default[In, T] =
    apply[In, T](
      formatHasNullString = compiletime.summonFrom {
        case _: (RawRow[String | NullT] <:< In) => true
        case _                                  => false
      },
      requireMissingFallback = true,
      cells = cellsOfIn[In]
    )

  /** The cells of a record of `In`.
    *
    * A bare record is its own cells, and `<:<` is the proof - nothing is cast. A record carrying the comments that
    * preceded it is not this derivation's concern: it is unwrapped by the decoder that reads one, which is composed over
    * this one rather than built into it - see [[ox.flow.csv.codec.RowDecoder.commented]].
    */
  private[csv] inline def cellsOfIn[In]: In => RawRow[String | NullT] =
    compiletime.summonFrom {
      case ev: (In <:< RawRow[String | NullT]) => (record: In) => ev(record)
      case _ =>
        compiletime.error("Cannot derive a decoder for this row type: it is not a record of cells.")
    }

  /** Each typeclass is widened by subtyping while the field type is still known, so the tables need no cast. */
  private inline def summonDecoders[Fields <: Tuple]: IArray[Decoder[Any]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[Decoder[Any]]
      case _: (h *: t)   =>
        val head: Decoder[Any] = summonInline[Decoder[h]]
        IArray.concat[Decoder[Any]](IArray[Decoder[Any]](head), summonDecoders[t])

  /** No fallback per field, so a field with no cell fails instead of being filled. */
  private inline def noMissing[Fields <: Tuple]: IArray[MissingDataFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[MissingDataFallback[Any] | Null]
      case _: (_ *: t)   => IArray.concat[MissingDataFallback[Any] | Null](IArray[MissingDataFallback[Any] | Null](null), noMissing[t])

  private inline def summonNulls[Fields <: Tuple]: IArray[NullFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[NullFallback[Any] | Null]
      case _: (h *: t)   =>
        val head: NullFallback[Any] = summonInline[NullFallback[h]]
        IArray.concat[NullFallback[Any] | Null](IArray[NullFallback[Any] | Null](head), summonNulls[t])


  private inline def summonMissing[Fields <: Tuple]: IArray[MissingDataFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[MissingDataFallback[Any] | Null]
      case _: (h *: t)   =>
        val head: MissingDataFallback[Any] = summonInline[MissingDataFallback[h]]
        IArray.concat[MissingDataFallback[Any] | Null](IArray[MissingDataFallback[Any] | Null](head), summonMissing[t])

  private inline def noNulls[Fields <: Tuple]: IArray[NullFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[NullFallback[Any] | Null]
      case _: (_ *: t)   => IArray.concat[NullFallback[Any] | Null](IArray[NullFallback[Any] | Null](null), noNulls[t])
end DerivedRowDecoder
