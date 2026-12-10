package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.{BuildHeaderBoundDecoder, MissingDataFallback, NullFallback, RawRow, RowDecoder}
import ox.flow.csv.format.Format
import ox.supervised

/** Reading records against the column names a file carries.
  *
  * What the names buy is that a file's own column order is followed rather than the target's, and that a column the
  * target has no field for is passed over. A field the names do not mention has no cell anywhere - which is not a row
  * running out of cells - and is answered by that field's fallback, or refused where the decoder asks for none.
  */
class HeaderMatchingTest extends AnyFlatSpec with Matchers:
  import HeaderMatchingTest.given
  import HeaderMatchingTest.*

  private def run(text: String) =
    supervised:
      Flow
        .fromValues(text)
        .decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Decoded[Person]])
        .runToList()

  "a header-aware reading" should "read each record by the names the file carries" in:
    run("name,age\r\nann,31\r\n") shouldBe List(Right(Person("ann", 31)))

  it should "follow the file's own column order, not the target's" in:
    run("age,name\r\n31,ann\r\n") shouldBe List(Right(Person("ann", 31)))

  it should "ignore a column no field names" in:
    run("name,city,age\r\nann,berlin,31\r\n") shouldBe List(Right(Person("ann", 31)))

  it should "answer a field the header does not name with its missing fallback" in:
    run("name\r\nann\r\n") shouldBe List(Right(Person("ann", -1)))

  it should "match the same names once for every record" in:
    run("name,age\r\nann,31\r\nbob,42\r\n") shouldBe List(Right(Person("ann", 31)), Right(Person("bob", 42)))

  "derivedThrowingOnMissing" should "refuse a field the header does not name, rather than filling it" in:
    given RowDecoder[RawRow.Plain, Decoded[Person]] & BuildHeaderBoundDecoder[RawRow.Plain, Decoded[Person]] =
      RowDecoder.derivedThrowingOnMissing[RawRow.Plain, Person]
    val out = supervised:
      Flow
        .fromValues("name\r\nann\r\n")
        .decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Decoded[Person]])
        .runToList()
    out.head.isLeft shouldBe true

  "keepInputHeader" should "keep the names beside the decoded records" in:
    val (header, rows) = supervised:
      Flow
        .fromValues("name,age\r\nann,31\r\n")
        .decodeCsv(Format.Rfc4180.firstLineAsHeader.decodeHeaderAware[Decoded[Person]].keepInputHeader)
        .unsafeValue
        .map((h, rs) => (h, rs.runToList()))
        .runToList()
        .head
    header shouldBe RawRow.NonEmpty.of("name", "age")
    rows shouldBe List(Right(Person("ann", 31)))

object HeaderMatchingTest:
  type Decoded[T] = Either[CsvException.ParserException.DecodingException.RowDecodeException, T]
  case class Person(name: String, age: Int)
  // a field the header does not name has no cell anywhere, so it reaches this
  given MissingDataFallback[Int] = new MissingDataFallback[Int]:
    def missingFallback: Int = -1
  given NullFallback[String] = new NullFallback[String]:
    def nullFallback: String = ""
  given NullFallback[Int] = new NullFallback[Int]:
    def nullFallback: Int = -1
  given MissingDataFallback[String] = new MissingDataFallback[String]:
    def missingFallback: String = ""
