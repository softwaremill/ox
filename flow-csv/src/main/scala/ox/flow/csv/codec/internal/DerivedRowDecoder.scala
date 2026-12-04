package ox.flow.csv.codec.internal

import ox.flow.csv.CsvException.ParserException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.FieldFailure.FieldDecodeException
import ox.flow.csv.codec.{CsvDecoder, CsvRowDecoder, MissingDataFallback, NullFallback, NullT, RaggedArray}

import scala.annotation.publicInBinary
import scala.compiletime.*
import scala.deriving.Mirror.ProductOf
import scala.util.control.NonFatal

/** Builds the [[CsvRowDecoder]] this library derives from a product's shape.
  *
  * A row is `IArray[String | NullT]`: Apache yields `null` for cells matching the format's null string, and a row shorter than the field
  * count means the trailing fields are missing. Both are resolved per field: missing -> [[MissingDataFallback]], null -> [[NullFallback]],
  * otherwise [[CsvDecoder]].
  */
@publicInBinary
private[csv] object DerivedRowDecoder:

  /** Per-field decoders, already specialised to what the format can produce. */
  private[csv] final class Impl[T](
                                    decoders: IArray[CsvDecoder[Any]],
                                    missing: IArray[MissingDataFallback[Any] | Null],
                                    nulls: IArray[NullFallback[Any] | Null],
                                    mir: ProductOf[T]
  ) extends CsvRowDecoder[IArray[String | NullT], RowDecodeException, T]:
    val size = decoders.length

    /** Reads one field, or returns what went wrong with it.
      *
      * A [[ox.flow.csv.CsvException]] the component raised itself is kept as it is - it already says what went wrong in the terms
      * the rest of the parse uses - and anything else is wrapped, since what a user-written component throws is not this module's
      * vocabulary.
      */
    private def decodeField(row: IArray[String | NullT], i: Int): Either[RowDecodeException.FieldFailure, Any] =
      if i >= row.length then
        val missingFallback = missing(i)
        if missingFallback == null then Left(RowDecodeException.FieldFailure.UnexpectedMissingColumn(i))
        else
          try Right(missingFallback.nn.missingFallback)
          catch case NonFatal(e) => Left(RowDecodeException.FieldFailure.MissingDecodeException(i, e))
      else
        val cell = row(i)
        if cell.isNullCell then
          val nullFallback = nulls(i)
          // a cell arrives as `null` only where the format defines a null string, and the fallbacks are summoned for exactly
          // those formats, so a null cell without one cannot come from a parse
          if nullFallback == null then
            throw IllegalStateException(s"null cell at column $i, but this format defines no null string")
          else
            try Right(nullFallback.nn.nullFallback)
            catch case NonFatal(e) => Left(RowDecodeException.FieldFailure.NullDecodeException(i, e))
        else
          try Right(decoders(i).decode(cell.asString))
          catch case NonFatal(e) => Left(FieldDecodeException(i, cell.asString, e))

    def decodeRow(row: IArray[String | NullT]): T =
      // a local mutable buffer, handed straight to `fromProduct` and never seen again, so it stays an Array
      val result = new Array[Any](size)
      var failures: List[RowDecodeException.FieldFailure] = Nil
      var i = 0
      while i < size do
        decodeField(row, i) match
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
    * [[ox.flow.csv.codec.CsvRowDecoder.Default.ignoreSurplus]]. Every field of a bad row is read, so the failures arrive together.
    *
    * The first field is never missing. A record always has at least one cell: an empty line either does not reach us at all (the format
    * ignores empty lines) or arrives as a single empty cell, so only the fields after it can be absent.
    *
    * @param formatHasNullString
    *   whether the format defines a null string. Only then can a cell arrive as `null`, so only then is a [[NullFallback]] required per
    *   field.
    * @param allowRaggedRows
    *   whether rows shorter than the field count are tolerated. When true a [[MissingDataFallback]] is required for every field but the
    *   first; when false a short row fails at runtime.
    */
  private [csv] inline def apply[T](
      inline formatHasNullString: Boolean,
      inline allowRaggedRows: Boolean
  )(using
      mir: ProductOf[T]
  ): CsvRowDecoder.Default[T] =
    type Fields = mir.MirroredElemTypes
    val missing: IArray[MissingDataFallback[Any] | Null] =
      inline if allowRaggedRows then summonMissingForTail[Fields] else noMissing[Fields]
    val nulls: IArray[NullFallback[Any] | Null] =
      inline if formatHasNullString then summonNulls[Fields] else noNulls[Fields]
    val impl = new Impl[T](summonDecoders[Fields], missing, nulls, mir)
    // a wide row is refused unless a combinator says otherwise - see CsvRowDecoder.Default.ignoreSurplus
    CsvRowDecoder.defaultOf[T](impl.size)(
      impl.decodeRow,
      (_, surplusCells) =>
        throw RowDecodeException(
          Nil,
          -1,
          IArray.empty,
          RowDecodeException.SurplusDecodeException(
            RowDecodeException.SurplusDecodeException.TooManyColumns(impl.size, impl.size + surplusCells.length)
          )
        )
    )
  end apply

  /** Builds the row decoder for a product `T`.
    *
    * Both readings come from the row type a format hands over rather than from a settings marker: a cell can be `null` only where
    * the format defines a null string, and a row can be short only where it is [[ox.flow.csv.codec.RaggedArray]], so the
    * parameter the decoder accepts is what says which fallbacks it needs.
    */
  private[csv] inline def derive[T](using mir: ProductOf[T]): CsvRowDecoder.Default[T] =
    apply[T](formatHasNullString = true, allowRaggedRows = true)

  /** The decoder for a row of type `In`, with the fallbacks that row can actually require.
    *
    * Both readings come from `In` rather than from a setting: a cell arrives as `null` only where it is one of the row's cell
    * types, and a field is missing only where the row may be short - that is, where it is a [[ox.flow.csv.codec.RaggedArray]].
    * A format that produces neither needs no fallback for either, so a strict dialect asks nothing of a field but its decoder.
    */
  private[csv] inline def deriveFor[In, T](using mir: ProductOf[T]): CsvRowDecoder.Default[T] =
    apply[T](
      formatHasNullString = compiletime.summonFrom {
        case _: (IArray[String | NullT] <:< In) => true
        case _                                  => false
      },
      allowRaggedRows = compiletime.summonFrom {
        case _: (In <:< IArray[String | NullT]) => false
        case _                                  => true
      }
    )

  /** Each typeclass is widened by subtyping while the field type is still known, so the tables need no cast. */
  private inline def summonDecoders[Fields <: Tuple]: IArray[CsvDecoder[Any]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[CsvDecoder[Any]]
      case _: (h *: t)   =>
        val head: CsvDecoder[Any] = summonInline[CsvDecoder[h]]
        IArray.concat[CsvDecoder[Any]](IArray[CsvDecoder[Any]](head), summonDecoders[t])

  private inline def summonNulls[Fields <: Tuple]: IArray[NullFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[NullFallback[Any] | Null]
      case _: (h *: t)   =>
        val head: NullFallback[Any] = summonInline[NullFallback[h]]
        IArray.concat[NullFallback[Any] | Null](IArray[NullFallback[Any] | Null](head), summonNulls[t])

  /** A [[MissingDataFallback]] per field except the first, which is never missing. */
  private inline def summonMissingForTail[Fields <: Tuple]: IArray[MissingDataFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[MissingDataFallback[Any] | Null]
      case _: (_ *: t)   => IArray.concat[MissingDataFallback[Any] | Null](IArray[MissingDataFallback[Any] | Null](null), summonMissing[t])

  private inline def summonMissing[Fields <: Tuple]: IArray[MissingDataFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[MissingDataFallback[Any] | Null]
      case _: (h *: t)   =>
        val head: MissingDataFallback[Any] = summonInline[MissingDataFallback[h]]
        IArray.concat[MissingDataFallback[Any] | Null](IArray[MissingDataFallback[Any] | Null](head), summonMissing[t])

  /** One empty slot per field: the format cannot produce this case, so no typeclass is required.
    *
    * Two variants rather than one `IArray[Null]`: an array's component type is reified, so the slots have to be built at the element type
    * they will be read back at. A single `IArray[Null]` typechecks with `ClassTag.Null` but fails in the backend — `scala.runtime.Null$[]`
    * cannot be passed where `MissingDataFallback[]` is expected.
    */
  private inline def noMissing[Fields <: Tuple]: IArray[MissingDataFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[MissingDataFallback[Any] | Null]
      case _: (_ *: t)   => IArray.concat[MissingDataFallback[Any] | Null](IArray[MissingDataFallback[Any] | Null](null), noMissing[t])

  private inline def noNulls[Fields <: Tuple]: IArray[NullFallback[Any] | Null] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => IArray.empty[NullFallback[Any] | Null]
      case _: (_ *: t)   => IArray.concat[NullFallback[Any] | Null](IArray[NullFallback[Any] | Null](null), noNulls[t])
end DerivedRowDecoder
