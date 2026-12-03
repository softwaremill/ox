package ox.flow.csv.codec

/** Encodes one field into a cell.
  *
  * `Cell` is what the dialect writes, and so which values may reach it: `String` for a format with no null string, and
  * `String | NullT` for one that defines it. A field whose value may be absent - an `Option`, or a `T | NullT` - has an encoder
  * only at the second, so asking for one at `String` is refused where the format could not read the cell back.
  */
trait CsvEncoder[-T, Cell]:
  def encode(value: T): Cell

/** An encoder for a dialect that defines a null string, and so may write an absent cell. */
type WithNullEncoder[-T] = CsvEncoder[T, String | NullT]

/** An encoder for a dialect with no null string: every cell is a string. */
type PureEncoder[-T] = CsvEncoder[T, String]

object CsvEncoder:

  given CsvEncoder[String, String] with
    def encode(value: String): String = value

  given CsvEncoder[Int, String] with
    def encode(value: Int): String = value.toString

  given CsvEncoder[Long, String] with
    def encode(value: Long): String = value.toString

  given CsvEncoder[Double, String] with
    def encode(value: Double): String = value.toString

  given CsvEncoder[Float, String] with
    def encode(value: Float): String = value.toString

  given CsvEncoder[Short, String] with
    def encode(value: Short): String = value.toString

  given CsvEncoder[Byte, String] with
    def encode(value: Byte): String = value.toString

  given CsvEncoder[Boolean, String] with
    def encode(value: Boolean): String = value.toString

  given CsvEncoder[Char, String] with
    def encode(value: Char): String = value.toString

  given CsvEncoder[BigDecimal, String] with
    def encode(value: BigDecimal): String = value.toString

  given CsvEncoder[BigInt, String] with
    def encode(value: BigInt): String = value.toString

  given CsvEncoder[java.util.UUID, String] with
    def encode(value: java.util.UUID): String = value.toString

  /** An absent value reaches a cell only where the dialect writes one.
    *
    * These two are the whole of it: a value that may be `null` and an `Option`. Both ask for the plain encoder of the value they
    * carry, so a type needs only its own [[CsvEncoder]] to be written through either. `T | NullT` also covers a plain `T`, since
    * `T <: T | NullT` and the trait is contravariant - which is why there is no third given widening a plain encoder.
    */
  given orNull: [T] => (e: PureEncoder[T]) => WithNullEncoder[T | NullT] =
    value => if value == null then NullT.nullCell else e.encode(value.asInstanceOf[T])

  given opt: [T] => (e: PureEncoder[T]) => WithNullEncoder[Option[T]] =
    value => value.fold(NullT.nullCell)(e.encode)

end CsvEncoder