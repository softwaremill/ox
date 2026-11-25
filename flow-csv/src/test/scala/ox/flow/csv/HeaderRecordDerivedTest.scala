package ox.flow.csv

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import ox.flow.csv.Header

/** [[Header.derived]] names a header after `T`'s own fields, so a printed header matches what a parser would decode back. */
class HeaderRecordDerivedTest extends AnyWordSpec with Matchers:
  import HeaderRecordDerivedTest.*

  "Header.derived" should:

    "take the field names, in declaration order" in:
      Header.derived[Person].names shouldBe Seq("name", "age")

    "keep a single field" in:
      Header.derived[One].names shouldBe Seq("only")

    "cover a wider type" in:
      Header.derived[Five].names shouldBe Seq("a", "b", "c", "d", "e")

    "not be confused by the field types" in:
      Header.derived[Mixed].names shouldBe Seq("s", "i", "o", "d")

    "round-trip as the header of a printed file" in:
      import ox.flow.csv.codec.default.missingDataFallback.given
      val fmt = ox.flow.csv.format.Format.Rfc4180[Person]
      val csv = ox.flow.Flow.fromValues(Person("ann", 31)).prependHeader(Header.derived[Person])
      val text = fmt.writeData(csv).runToList().mkString
      text should startWith("name,age")
end HeaderRecordDerivedTest

object HeaderRecordDerivedTest:
  case class Person(name: String, age: Int)
  case class One(only: String)
  case class Five(a: String, b: String, c: String, d: String, e: String)
  case class Mixed(s: String, i: Int, o: Option[String], d: Double)
