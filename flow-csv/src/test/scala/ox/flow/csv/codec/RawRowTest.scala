package ox.flow.csv.codec

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.codec.default.all.given
import ox.flow.csv.format.Format
import ox.supervised

/** [[RawRow]] is a record as the backend handed it over, before anything is decoded.
  *
  * A type of its own rather than the array it wraps, so a record is told apart from any other array and so that what can be
  * asked of a record - a cell, its width, the cells past a point - has somewhere to live.
  */
class RawRowTest extends AnyFlatSpec with Matchers:
  import RawRowTest.*

  "a RawRow" should "answer for the cells it carries" in:
    val row = RawRow.NonEmpty.of("ann", "30")
    row.size shouldBe 2
    row.at(0) shouldBe Some("ann")
    row.at(1) shouldBe Some("30")

  it should "answer with nothing for a cell it does not carry" in:
    // a record shorter than the target is a thing a dialect may legitimately produce, so asking past its end is a
    // question with an answer rather than a mistake
    val row = RawRow.NonEmpty.of("ann")
    row.at(1) shouldBe None
    row.at(-1) shouldBe None

  it should "be equal by its cells, being a case class" in:
    RawRow.NonEmpty.of("ann", "30") shouldBe RawRow.NonEmpty.of("ann", "30")
    RawRow.NonEmpty.of("ann", "30") should not be RawRow.NonEmpty.of("ann", "31")

  it should "drop the cells past a point" in:
    RawRow.NonEmpty.of("a", "b", "c").drop(1) shouldBe RawRow.NonEmpty.of("b", "c")

  it should "become Empty where every cell is dropped" in:
    // a record of no cells is a different case, not a NonEmpty of length zero
    RawRow.NonEmpty.of("a").drop(5) shouldBe RawRow.Empty
    RawRow.NonEmpty.of("a").drop(1) shouldBe RawRow.Empty

  "equality" should "hold both ways" in:
    val a = RawRow.NonEmpty.of("ann", "30")
    val b = RawRow.NonEmpty.of("ann", "30")
    (a == b) shouldBe true
    (b == a) shouldBe true
    a.hashCode shouldBe b.hashCode

  it should "accept the comparison from both sides" in:
    // scala.Equals' half of the contract: a == b must agree with b == a, which needs the other side to accept it too
    val a = RawRow.NonEmpty.of("ann")
    val b = RawRow.NonEmpty.of("ann")
    a.canEqual(b) shouldBe true
    b.canEqual(a) shouldBe true

  it should "tell a record from no record" in:
    val a: RawRow[String] = RawRow.NonEmpty.of("a")
    val e: RawRow[String] = RawRow.Empty
    (a == e) shouldBe false
    (e == a) shouldBe false

  it should "not equal a thing that is not a record" in:
    RawRow.NonEmpty.of("a").equals("a") shouldBe false
    RawRow.NonEmpty.of("a").canEqual("a") shouldBe false

  it should "compare records of different cell types" in:
    // a record of String and one of String | NullT hold the same cells where the second never met a null
    val plain: RawRow[String] = RawRow.NonEmpty.of("ann")
    val nullable: RawRow[String | NullT] = RawRow.NonEmpty.of[String | NullT]("ann")
    (plain == nullable) shouldBe true

  "decoding" should "read a record positionally" in:
    val decoder = RowDecoder.derived[RawRow[String | NullT], Person]
    decoder.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "30")) shouldBe Right(Person("ann", 30))

  it should "read a record against a header, by name" in:
    val decoder = RowDecoder.derived[RawRow[String | NullT], Person]
    // the header names the columns in reverse field order, so this only passes if the names are matched
    val reader = decoder.build(RawRow.NonEmpty.of[String | NullT]("age", "name"))
    reader.decodeRow(RawRow.NonEmpty.of[String | NullT]("30", "ann")) shouldBe Right(Person("ann", 30))

  it should "carry a row failure rather than the wrong value" in:
    val decoder = RowDecoder.derived[RawRow[String | NullT], Person]
    decoder.decodeRow(RawRow.NonEmpty.of[String | NullT]("ann", "not-an-int")).isLeft shouldBe true

  "a parse" should "yield records that are RawRows" in:
    val rows = supervised(Format.Rfc4180.parseCsv(Flow.fromValues("a,1\r\nb,2\r\n")).runToList())
    rows.map(_.size) shouldBe List(2, 2)
    rows.head.at(0) shouldBe Some("a")

object RawRowTest:
  case class Person(name: String, age: Int)
