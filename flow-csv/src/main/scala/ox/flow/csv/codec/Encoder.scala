package ox.flow.csv.codec

import scala.annotation.implicitNotFound

/** Encodes a value into a single cell.
  *
  * `Cell` is `String` for formats without a null string, and `String | NullT` for formats which define one. Hence values which might be
  * absent, such as `Option`s, can only be written using the latter.
  */
@implicitNotFound(
  "No Encoder[${T}, ${Cell}] available. An Option needs an Encoder for its element, and can only be written using a format with a null " +
    "string, where Cell is String | NullT."
)
trait Encoder[-T, +Cell]:
  def encode(value: T): Cell

  def contramap[U](f: U => T): Encoder[U, Cell] = value => encode(f(value))
end Encoder

object Encoder:
  given Encoder[String, String] = identity(_)
  given Encoder[Int, String] = _.toString
  given Encoder[Long, String] = _.toString
  given Encoder[Double, String] = _.toString
  given Encoder[Float, String] = _.toString
  given Encoder[Short, String] = _.toString
  given Encoder[Byte, String] = _.toString
  given Encoder[Boolean, String] = _.toString
  given Encoder[Char, String] = _.toString
  given Encoder[BigDecimal, String] = _.toString
  given Encoder[BigInt, String] = _.toString
  given Encoder[java.util.UUID, String] = _.toString

  given [T] => (e: Encoder[T, String]) => Encoder[Option[T], String | NullT] = _.fold(NullT)(e.encode)
end Encoder
