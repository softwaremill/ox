package ox.flow.csv.codec

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.codec.default.all.given

/** A record wider than the target is dropped to, not refused.
  *
  * The same fact reached either way round: read positionally, the cells past the last field are more than this reading
  * asks for; read against a header, a column no field names is the same. Both drop, so which method was called no longer
  * decides what a wide file means.
  */
class SurplusDefaultTest extends AnyFlatSpec with Matchers:
  import SurplusDefaultTest.*

  private val decoder = internal.DerivedRowDecoder.deriveFor[RawRow[String | NullT], Person]

  "a record wider than the target" should "be read, dropping the surplus" in:
    decoder.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "30", "extra")) shouldBe Right(Person("ann", 30))

  it should "be refused where the width is meant to be exact" in:
    val strict = internal.DerivedRowDecoder.deriveFor[RawRow[String | NullT], Person].refusingSurplus
    strict.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "30", "extra")).isLeft shouldBe true

  it should "still read a record of the target's own width" in:
    val strict = internal.DerivedRowDecoder.deriveFor[RawRow[String | NullT], Person].refusingSurplus
    strict.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "30")) shouldBe Right(Person("ann", 30))

  "a header naming a column no field wants" should "drop it, as the positional reading does" in:
    val reader = decoder.build(RawRow.NonEmpty.of[String | NullT]("name", "age", "address"))
    reader.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "30", "somewhere")) shouldBe Right(Person("ann", 30))

object SurplusDefaultTest:
  case class Person(name: String, age: Int)
