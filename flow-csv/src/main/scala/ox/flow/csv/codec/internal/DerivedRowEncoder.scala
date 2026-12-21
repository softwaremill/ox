package ox.flow.csv.codec.internal

import ox.flow.csv.CsvEncodeException
import ox.flow.csv.codec.{Encoder, RawRow, RowEncoder}
import ox.flow.csv.internal.macros

import scala.annotation.publicInBinary
import scala.compiletime.erasedValue
import scala.deriving.Mirror
import scala.reflect.ClassTag
import scala.util.control.NonFatal

@publicInBinary
private[csv] object DerivedRowEncoder:
  final class Impl[T, Cell: ClassTag](names: IArray[String], encoders: List[Encoder[Any, Cell]]) extends RowEncoder[T, RawRow[Cell]]:
    private val encoderOf = encoders.toArray

    def encodeRow(value: T): RawRow[Cell] =
      val product = value.asInstanceOf[Product]
      val cells = new Array[Cell](encoderOf.length)
      var i = 0
      while i < cells.length do
        try cells(i) = encoderOf(i).encode(product.productElement(i))
        catch case NonFatal(e) => throw CsvEncodeException(i, names(i), e)
        i += 1
      if cells.isEmpty then RawRow.Empty else RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(cells))
    end encodeRow
  end Impl

  inline def apply[T, Cell](using m: Mirror.ProductOf[T], ct: ClassTag[Cell]): RowEncoder[T, RawRow[Cell]] =
    new Impl[T, Cell](macros.fieldLabels[T], encoders[m.MirroredElemTypes, Cell])

  private[csv] inline def encoders[Fields <: Tuple, Cell]: List[Encoder[Any, Cell]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   =>
        val encoder = macros.summonEncoder[h, Cell]
        val widened: Encoder[Any, Cell] = value => encoder.encode(value.asInstanceOf[h])
        widened :: encoders[t, Cell]
end DerivedRowEncoder
