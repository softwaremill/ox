package ox.flow.csv.codec.internal

import ox.flow.csv.{CsvDecodeException, FieldFailure}
import ox.flow.csv.codec.*
import ox.flow.csv.internal.macros

import scala.annotation.publicInBinary
import scala.compiletime.{erasedValue, summonFrom, summonInline}
import scala.deriving.Mirror
import scala.util.control.NonFatal

@publicInBinary
private[csv] object DerivedRowDecoder:

  // the parameters are lists of options rather than nullable arrays, as they are created in the user's code, which might be compiled with
  // explicit nulls, while this library isn't (so `X | Null` in the signatures is just `X`)

  /** @param nullFallbacks
    *   `None` for each field if the record can't contain [[NullT]] cells
    * @param missingFallbacks
    *   `None` for fields which have neither a default value, nor a [[MissingDataFallback]]
    */
  final class Impl[T](
      names: IArray[String],
      decoders: List[Decoder[Any]],
      nullFallbacks: List[Option[NullFallback[Any]]],
      missingFallbacks: List[Option[MissingDataFallback[Any]]],
      mirror: Mirror.ProductOf[T]
  ):
    private val decoderOf = decoders.toArray
    private val nullFallbackOf = nullFallbacks.toArray
    private val missingFallbackOf = missingFallbacks.toArray

    private val positionalColumns = IArray.range(0, names.length)

    def positional[Row <: RawRow[String | NullT]]: RowDecoder[Row, T] = row => decode(row, positionalColumns)

    def forHeader[Row <: RawRow[String | NullT]](header: Row): RowDecoder[Row, T] =
      // if a name is repeated, the first column with that name is used
      val columnOf = header.cells.toSeq.zipWithIndex.collect { case (name: String, i) => name -> i }.distinctBy(_._1).toMap
      val columns = names.map(columnOf.getOrElse(_, -1))
      row => decode(row, columns)

    /** Decodes all fields, so that all failures are reported at once. */
    private def decode(row: RawRow[String | NullT], columns: IArray[Int]): T =
      val cells = row.cells
      val values = new Array[Any](names.length)
      var failures = List.empty[FieldFailure]
      var i = 0
      while i < names.length do
        val column = columns(i)
        val name = names(i)
        if column < 0 || column >= cells.length then
          missingFallbackOf(i) match
            case None           => failures = FieldFailure.MissingValue(i, name) :: failures
            case Some(fallback) =>
              try values(i) = fallback.missingFallback
              catch case NonFatal(e) => failures = FieldFailure.FallbackFailed(i, name, e) :: failures
        else
          cells(column) match
            case NullT =>
              nullFallbackOf(i) match
                // a fallback is summoned for every field, when the record type admits null cells
                case None           => throw IllegalStateException(s"Unexpected null cell for field $name")
                case Some(fallback) =>
                  try values(i) = fallback.nullFallback
                  catch case NonFatal(e) => failures = FieldFailure.FallbackFailed(i, name, e) :: failures
            case cell: String =>
              try values(i) = decoderOf(i).decode(cell)
              catch case NonFatal(e) => failures = FieldFailure.InvalidValue(i, name, cell, e) :: failures
        end if
        i += 1
      end while

      if failures.isEmpty then mirror.fromProduct(Tuple.fromArray(values))
      else
        val inOrder = failures.reverse
        val cause = inOrder.collectFirst {
          case f: FieldFailure.InvalidValue   => f.cause
          case f: FieldFailure.FallbackFailed => f.cause
        }
        throw CsvDecodeException(-1, cells, inOrder, cause.orNull)
      end if
    end decode
  end Impl

  inline def positional[Row <: RawRow[String | NullT], T](using m: Mirror.ProductOf[T]): RowDecoder[Row, T] =
    impl[Row, T].positional

  inline def byHeader[Row <: RawRow[String | NullT], T](using m: Mirror.ProductOf[T]): HeaderDecoder[Row, T] =
    val decoder = impl[Row, T]
    header => decoder.forHeader(header)

  private[csv] inline def impl[Row, T](using m: Mirror.ProductOf[T]): Impl[T] =
    new Impl[T](
      macros.fieldLabels[T],
      decoders[m.MirroredElemTypes],
      inline if admitsNull[Row] then nullFallbacks[m.MirroredElemTypes] else noNullFallbacks[m.MirroredElemTypes],
      missingFallbacks[m.MirroredElemTypes](macros.defaultValues[T], 0),
      m
    )

  private[csv] inline def admitsNull[Row]: Boolean = summonFrom:
    case _: (RawRow[NullT] <:< Row) => true
    case _                          => false

  private[csv] inline def decoders[Fields <: Tuple]: List[Decoder[Any]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   => summonInline[Decoder[h]] :: decoders[t]

  private[csv] inline def nullFallbacks[Fields <: Tuple]: List[Option[NullFallback[Any]]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   => Some(summonInline[NullFallback[h]]) :: nullFallbacks[t]

  private[csv] inline def noNullFallbacks[Fields <: Tuple]: List[Option[NullFallback[Any]]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   => None :: noNullFallbacks[t]

  private[csv] inline def missingFallbacks[Fields <: Tuple](defaults: Map[Int, () => Any], i: Int): List[Option[MissingDataFallback[Any]]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   =>
        val fallback = defaults.get(i) match
          case Some(default) => Some(MissingDataFallback(default()))
          case None          => optionalMissingFallback[h]
        fallback :: missingFallbacks[t](defaults, i + 1)

  private[csv] inline def optionalMissingFallback[H]: Option[MissingDataFallback[Any]] = summonFrom:
    case fallback: MissingDataFallback[H] => Some(fallback)
    case _                                => None
end DerivedRowDecoder
