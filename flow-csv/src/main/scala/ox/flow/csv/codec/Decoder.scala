package ox.flow.csv.codec

/** Decodes the text of a single cell. Any exception thrown is reported as a field failure of the record being decoded.
  *
  * Cells which matched the format's null string never reach a decoder: they are handled by a [[NullFallback]]. Missing cells are handled by
  * a [[MissingDataFallback]].
  */
trait Decoder[+T]:
  def decode(cell: String): T

  def map[U](f: T => U): Decoder[U] = cell => f(decode(cell))

object Decoder:
  given Decoder[String] = identity(_)
  given Decoder[Int] = _.toInt
  given Decoder[Long] = _.toLong
  given Decoder[Double] = _.toDouble
  given Decoder[Float] = _.toFloat
  given Decoder[Short] = _.toShort
  given Decoder[Byte] = _.toByte
  given Decoder[Boolean] = _.toBoolean
  given Decoder[BigDecimal] = BigDecimal(_)
  given Decoder[BigInt] = BigInt(_)
  given Decoder[java.util.UUID] = java.util.UUID.fromString(_)
  given Decoder[Char] = cell =>
    if cell.length == 1 then cell.charAt(0) else throw IllegalArgumentException(s"Expected a single character, got: '$cell'")

  given [T] => (d: Decoder[T]) => Decoder[Option[T]] = d.map(Some(_))
end Decoder
