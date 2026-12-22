package ox.flow.csv.codec.internal

import ox.flow.csv.{CsvDecodeException, FieldFailure}
import ox.flow.csv.codec.*
import ox.flow.csv.internal.macros

import scala.annotation.publicInBinary
import scala.compiletime.{constValue, erasedValue, summonFrom, summonInline}
import scala.deriving.Mirror
import scala.util.control.NonFatal

/** The inline methods are expanded in the user's code, which only calls the constructor of [[Field]], [[create]], and [[Impl.positional]]
  * or [[Impl.byHeader]]: these are part of the binary API. The user's code might be compiled with explicit nulls, while this library isn't
  * (so `X | Null` in the signatures is just `X`), hence optional values are passed as `Option`s.
  */
@publicInBinary
private[csv] object DerivedRowDecoder:

  /** @param nullFallback
    *   `None` if the record can't contain [[NullT]] cells
    * @param missingFallback
    *   `None` if the field has neither a default value, nor a [[MissingDataFallback]]
    */
  final class Field(
      val name: String,
      val decoder: Decoder[Any],
      val nullFallback: Option[NullFallback[Any]],
      val missingFallback: Option[MissingDataFallback[Any]]
  )

  def create[T](fields: List[Field], mirror: Mirror.ProductOf[T]): Impl[T] = Impl(IArray.from(fields), mirror)

  final class Impl[T] private[DerivedRowDecoder] (fields: IArray[Field], mirror: Mirror.ProductOf[T]):
    private val positionalColumns = IArray.range(0, fields.length)

    def positional[Row <: RawRow.Nullable]: RowDecoder[Row, T] = row => decode(row, positionalColumns)

    def byHeader[Row <: RawRow.Nullable]: HeaderDecoder[Row, T] = header => forHeader(header)

    private def forHeader[Row <: RawRow.Nullable](header: Row): RowDecoder[Row, T] =
      val columnOf = header.cells.toSeq.zipWithIndex.collect { case (name: String, i) => name -> i }.distinctBy(_._1).toMap
      val columns = fields.map(f => columnOf.getOrElse(f.name, -1))
      row => decode(row, columns)

    /** Decodes all fields, so that all failures are reported at once. */
    private def decode(row: RawRow.Nullable, columns: IArray[Int]): T =
      val cells = row.cells
      val values = new Array[Any](fields.length)
      var failures = List.empty[FieldFailure]
      var i = 0
      while i < fields.length do
        val field = fields(i)
        val column = columns(i)
        def fallback(value: => Any): Unit =
          try values(i) = value
          catch case NonFatal(e) => failures = FieldFailure.FallbackFailed(field.name, column, e) :: failures

        if column < 0 || column >= cells.length then
          field.missingFallback match
            case Some(f) => fallback(f.missingFallback)
            case None    => failures = FieldFailure.MissingValue(field.name, column) :: failures
        else
          cells(column) match
            case NullT =>
              field.nullFallback match
                case Some(f) => fallback(f.nullFallback)
                // derived for RawRow.Plain records, but given a RawRow.Nullable one
                case None => throw IllegalStateException(s"Unexpected null cell for field ${field.name}")
            case cell: String =>
              try values(i) = field.decoder.decode(cell)
              catch case NonFatal(e) => failures = FieldFailure.InvalidValue(field.name, column, cell, e) :: failures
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

  inline def derive[T](inline nullable: Boolean)(using m: Mirror.ProductOf[T]): Impl[T] =
    create(fields[m.MirroredElemTypes, m.MirroredElemLabels](nullable, macros.defaultValues[T], 0), m)

  private[csv] inline def fields[Types <: Tuple, Labels <: Tuple](
      inline nullable: Boolean,
      defaults: Map[Int, () => Any],
      i: Int
  ): List[Field] =
    inline erasedValue[Types] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   =>
        inline erasedValue[Labels] match
          case _: (l *: lt) =>
            val nullFallback: Option[NullFallback[Any]] = inline if nullable then Some(summonInline[NullFallback[h]]) else None
            val missingFallback: Option[MissingDataFallback[Any]] = defaults.get(i) match
              case Some(default) => Some(MissingDataFallback(default()))
              case None          => optionalMissingFallback[h]
            Field(constValue[l].asInstanceOf[String], summonInline[Decoder[h]], nullFallback, missingFallback) ::
              fields[t, lt](nullable, defaults, i + 1)

  private[csv] inline def optionalMissingFallback[H]: Option[MissingDataFallback[Any]] = summonFrom:
    case fallback: MissingDataFallback[H] => Some(fallback)
    case _                                => None
end DerivedRowDecoder
