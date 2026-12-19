package ox.flow.csv.codec
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException.FieldFailure.FieldDecodeException
/** Typeclass used to decode field string parsed form csv into [[T]] for decoding nulls see [[NullFallback]] for decoding missing data in ragged rows see
  * [[MissingDataFallback]]
  *
  * Intended to be used through a [[ox.flow.csv.format.Format]] and [[ox.flow.csv.parseCsv]], which wrap and rethrow whatever a decoder throws
  * as a [[FieldDecodeException]] composed into [[RowDecodeException]].
 * @see [[MissingDataFallback]]
 * @see [[NullFallback]]
  */
trait Decoder[+T]:
  def decode(from: String): T

object Decoder:

  given Decoder[String] with
    def decode(from: String): String = from

  given [T] =>Decoder[T] => Decoder[Option[T]]:
    def decode(from: String): Option[T] = Option(summon[Decoder[T]].decode(from))

  //for compatibility under explicit nulls
  given [T] =>Decoder[T] => Decoder[T | Null]:
    def decode(from: String): T | Null = summon[Decoder[T]].decode(from)

  given Decoder[Int] with
    def decode(from: String): Int = from.toInt

  given Decoder[Long] with
    def decode(from: String): Long = from.toLong

  given Decoder[Double] with
    def decode(from: String): Double = from.toDouble

  given Decoder[Float] with
    def decode(from: String): Float = from.toFloat

  given Decoder[Short] with
    def decode(from: String): Short = from.toShort

  given Decoder[Byte] with
    def decode(from: String): Byte = from.toByte

  given Decoder[Boolean] with
    def decode(from: String): Boolean = from.toBoolean

  given Decoder[Char] with
    def decode(from: String): Char =
      if from.length == 1 then from.charAt(0)
      else throw IllegalArgumentException(s"Expected single character, got: '$from'")

  given Decoder[BigDecimal] with
    def decode(from: String): BigDecimal = BigDecimal(from)

  given Decoder[BigInt] with
    def decode(from: String): BigInt = BigInt(from)

  given Decoder[java.util.UUID] with
    def decode(from: String): java.util.UUID = java.util.UUID.fromString(from)
end Decoder
