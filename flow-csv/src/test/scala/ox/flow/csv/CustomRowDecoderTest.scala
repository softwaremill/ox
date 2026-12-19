package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.format.HasMissingData
import ox.flow.csv.codec.default.missingDataFallback.given

class CustomRowDecoderTest extends AnyFlatSpec with Matchers:
  import CustomRowDecoderTest.*

  // stands in for a format constructor: summons a decoder, names no ProductOf
  inline def viaSummon[T](using dec: CsvRowDecoder[HasMissingData, T]): CsvRowDecoder[HasMissingData, T] = dec

  "a derived decoder" should "be summoned for a product with no instance in scope" in:
    viaSummon[Row].decodeRow(IArray("x", "y")) shouldBe Row("x", "y")

  "a decoder of one's own" should "be summoned for a type that is not a product" in:
    viaSummon[Shape].decodeRow(IArray("c")) shouldBe Shape.Circle

  it should "win over the derived one for a product" in:
    viaSummon[Overridden].decodeRow(IArray("ignored")) shouldBe Overridden("custom")

object CustomRowDecoderTest:
  case class Row(a: String, b: String)
  case class Overridden(a: String)

  enum Shape:
    case Circle, Square

  given CsvRowDecoder[HasMissingData, Shape] with
    def decodeRow(row: IArray[String | Null]): Shape =
      if row(0) == "c" then Shape.Circle else Shape.Square

  given CsvRowDecoder[HasMissingData, Overridden] with
    def decodeRow(row: IArray[String | Null]): Overridden = Overridden("custom")
