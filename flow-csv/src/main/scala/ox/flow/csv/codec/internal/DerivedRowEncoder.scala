package ox.flow.csv.codec.internal

import ox.flow.csv.CsvEncodeException
import ox.flow.csv.codec.{Encoder, NullT, RawRow, RowEncoder}

import scala.annotation.publicInBinary
import scala.compiletime.{constValueTuple, erasedValue, summonInline}
import scala.deriving.Mirror
import scala.reflect.ClassTag
import scala.util.control.NonFatal

/** The inline methods are expanded in the user's code, which only calls [[create]]: it's part of the binary API. */
@publicInBinary
private[csv] object DerivedRowEncoder:
  def create[T, Cell >: String <: String | NullT: ClassTag](
      names: IArray[String],
      encoders: List[Encoder[Any, Cell]]
  ): RowEncoder[T, RawRow[Cell]] =
    Impl(names, encoders.toArray)

  private final class Impl[T, Cell >: String <: String | NullT: ClassTag](names: IArray[String], encoders: Array[Encoder[Any, Cell]])
      extends RowEncoder[T, RawRow[Cell]]:
    def encodeRow(value: T): RawRow[Cell] =
      val product = value.asInstanceOf[Product]
      val cells = new Array[Cell](encoders.length)
      var i = 0
      while i < cells.length do
        try cells(i) = encoders(i).encode(product.productElement(i))
        catch
          case NonFatal(e) =>
            throw CsvEncodeException(s"Cannot encode field ${names(i)} (column $i): ${e.getMessage}", i, Some(names(i)), e)
        i += 1
      if cells.isEmpty then RawRow.Empty else RawRow.NonEmpty.unsafe(IArray.unsafeFromArray(cells))
    end encodeRow
  end Impl

  inline def derive[T, Cell >: String <: String | NullT](using m: Mirror.ProductOf[T], ct: ClassTag[Cell]): RowEncoder[T, RawRow[Cell]] =
    create[T, Cell](fieldLabels[T], encoders[m.MirroredElemTypes, Cell])

  private[csv] inline def fieldLabels[T](using m: Mirror.ProductOf[T]): IArray[String] =
    IArray.from(constValueTuple[m.MirroredElemLabels].toList.asInstanceOf[List[String]])

  private[csv] inline def encoders[Fields <: Tuple, Cell]: List[Encoder[Any, Cell]] =
    inline erasedValue[Fields] match
      case _: EmptyTuple => Nil
      case _: (h *: t)   =>
        val encoder = summonInline[Encoder[h, Cell]]
        val widened: Encoder[Any, Cell] = value => encoder.encode(value.asInstanceOf[h])
        widened :: encoders[t, Cell]
end DerivedRowEncoder
