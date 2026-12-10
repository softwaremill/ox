package ox.flow.csv.codec

/** Encodes one field into a cell.
  *
  * `Cell` is what the dialect writes, and so which values may reach it: `String` for a format with no null string, and
  * `String | NullT` for one that defines it. A field whose value may be absent - an `Option`, or a `T | NullT` - has an encoder
  * only at the second, so asking for one at `String` is refused where the format could not read the cell back.
  */
trait Encoder[-T, +Cell]:
  def encode(value: T): Cell

/** An encoder for a dialect that defines a null string, and so may write an absent cell. */
type WithNullEncoder[-T] = Encoder[T, String | NullT]

/** An encoder for a dialect with no null string: every cell is a string. */
type PureEncoder[-T] = Encoder[T, String]

object Encoder:

  given Encoder[String, String] with
    def encode(value: String): String = value

  given Encoder[Int, String] with
    def encode(value: Int): String = value.toString

  given Encoder[Long, String] with
    def encode(value: Long): String = value.toString

  given Encoder[Double, String] with
    def encode(value: Double): String = value.toString

  given Encoder[Float, String] with
    def encode(value: Float): String = value.toString

  given Encoder[Short, String] with
    def encode(value: Short): String = value.toString

  given Encoder[Byte, String] with
    def encode(value: Byte): String = value.toString

  given Encoder[Boolean, String] with
    def encode(value: Boolean): String = value.toString

  given Encoder[Char, String] with
    def encode(value: Char): String = value.toString

  given Encoder[BigDecimal, String] with
    def encode(value: BigDecimal): String = value.toString

  given Encoder[BigInt, String] with
    def encode(value: BigInt): String = value.toString

  given Encoder[java.util.UUID, String] with
    def encode(value: java.util.UUID): String = value.toString

  /** An absent value reaches a cell only where the dialect writes one.
    *
    * These two are the whole of it: a value that may be `null` and an `Option`. Both ask for the plain encoder of the value they
    * carry, so a type needs only its own [[Encoder]] to be written through either. `T | NullT` also covers a plain `T`, since
    * `T <: T | NullT` and the trait is contravariant - which is why there is no third given widening a plain encoder.
    */
  given orNull: [T] => (e: PureEncoder[T]) => WithNullEncoder[T | NullT] =
    value => if value == null then NullT else if value == NullT then NullT else e.encode(value.asInstanceOf[T])

  given opt: [T] => (e: PureEncoder[T]) => WithNullEncoder[Option[T]] =
    value => value.fold(NullT)(e.encode)

end Encoder