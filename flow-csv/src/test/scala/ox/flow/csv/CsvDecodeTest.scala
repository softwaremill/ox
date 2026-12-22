package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

object CsvDecodeTest:
  case class Person(name: String, age: Int)
  case class WithDefault(name: String, age: Int = 18)
  case class WithOption(name: String, age: Option[Int])
  case class Generic[A](value: A, list: List[A] = Nil)
  case class Point(x: Int, y: Int)

  case class Email(value: String)
  object Email:
    given Decoder[Email] = summon[Decoder[String]].map { s =>
      if s.contains('@') then Email(s) else throw IllegalArgumentException(s"not an email: $s")
    }

  case class Contact(name: String, email: Email)

  given Decoder[List[Int]] = _.split('|').toList.map(_.toInt)
end CsvDecodeTest

class CsvDecodeTest extends AnyFlatSpec with Matchers:
  import CsvDecodeTest.{*, given}

  private def decode[T](text: String)(using RowDecoder[RawRow.Plain, T]): List[T] =
    Flow.fromValues(text).decodeCsv(CsvFormat.Default.decodeNoHeader[T]).runToList()

  private def attempt[T](text: String)(using RowDecoder[RawRow.Plain, T]): List[Either[CsvDecodeException, T]] =
    Flow.fromValues(text).decodeCsv(CsvFormat.Default.decodeNoHeader[T].attempt).runToList()

  behavior of "decodeNoHeader"

  it should "decode records by position" in:
    decode[Person]("alice,30\nbob,40\n") shouldBe List(Person("alice", 30), Person("bob", 40))

  it should "decode lines" in:
    Flow.fromValues("alice,30", "bob,40").decodeCsvLines(CsvFormat.Default.decodeNoHeader[Person]).runToList() shouldBe
      List(Person("alice", 30), Person("bob", 40))

  it should "ignore surplus cells" in:
    decode[Person]("alice,30,extra\n") shouldBe List(Person("alice", 30))

  it should "decode Options and custom types" in:
    decode[WithOption]("a,1\n") shouldBe List(WithOption("a", Some(1)))
    decode[Contact]("a,a@b.c\n") shouldBe List(Contact("a", Email("a@b.c")))

  it should "use default values for missing cells" in:
    decode[WithDefault]("alice\n") shouldBe List(WithDefault("alice", 18))
    decode[WithDefault]("alice,20\n") shouldBe List(WithDefault("alice", 20))

  it should "use default values of generic case classes" in:
    decode[Generic[Int]]("1\n") shouldBe List(Generic(1, Nil))
    decode[Generic[Int]]("1,2|3\n") shouldBe List(Generic(1, List(2, 3)))

  it should "use a MissingDataFallback for missing cells, when in scope" in:
    import ox.flow.csv.codec.default.missingDataFallback.given
    decode[Person]("alice\n") shouldBe List(Person("alice", 0))

  it should "prefer the default value over a MissingDataFallback" in:
    import ox.flow.csv.codec.default.missingDataFallback.given
    decode[WithDefault]("alice\n") shouldBe List(WithDefault("alice", 18))

  it should "use a None for a missing Option cell" in:
    decode[WithOption]("alice\n") shouldBe List(WithOption("alice", None))

  it should "use a custom RowDecoder" in:
    given RowDecoder[RawRow.Plain, Point] = row => Point(row.cells(1).toInt, row.cells(0).toInt)
    decode[Point]("1,2\n") shouldBe List(Point(2, 1))

  it should "use RowDecoder.map" in:
    given RowDecoder[RawRow.Plain, String] = summon[RowDecoder[RawRow.Plain, Person]].map(_.name)
    decode[String]("alice,30\n") shouldBe List("alice")

  behavior of "decoding failures"

  it should "fail the flow with the record number, the cells and the field failures" in:
    val e = the[CsvDecodeException] thrownBy decode[Person]("alice,30\nbob,x\n")
    e.recordNumber shouldBe 2
    e.cells.toList shouldBe List("bob", "x")
    e.fieldFailures should have size 1
    val failure = e.fieldFailures.head.asInstanceOf[FieldFailure.InvalidValue]
    (failure.field, failure.column, failure.value) shouldBe ("age", 1, "x")
    failure.cause shouldBe a[NumberFormatException]
    e.getCause shouldBe failure.cause
    e.getMessage should include("record 2")

  it should "report all failing fields of a record" in:
    val e = the[CsvDecodeException] thrownBy decode[Contact]("x")
    e.fieldFailures.map(_.field) shouldBe List("email")
    e.fieldFailures.head shouldBe a[FieldFailure.MissingValue]

    val e2 = the[CsvDecodeException] thrownBy decode[Generic[Int]]("x,y")
    e2.fieldFailures.map(_.field) shouldBe List("value", "list")

  it should "report failures of a custom RowDecoder as the cause" in:
    val boom = IllegalStateException("boom")
    given RowDecoder[RawRow.Plain, Point] = _ => throw boom
    val e = the[CsvDecodeException] thrownBy decode[Point]("1,2\n")
    e.recordNumber shouldBe 1
    e.fieldFailures shouldBe Nil
    e.getCause shouldBe boom

  it should "report a failing fallback" in:
    given MissingDataFallback[Int] = MissingDataFallback(throw IllegalStateException("no"))
    val e = the[CsvDecodeException] thrownBy decode[Person]("alice\n")
    e.fieldFailures.head shouldBe a[FieldFailure.FallbackFailed]

  it should "be returned as values with attempt, continuing with the next records" in:
    val result = attempt[Person]("alice,30\nbob,x\ncarol,50\n")
    result.head shouldBe Right(Person("alice", 30))
    result(1).left.map(_.recordNumber) shouldBe Left(2)
    result(2) shouldBe Right(Person("carol", 50))

  it should "not cover malformed text with attempt" in:
    a[MalformedCsvException] should be thrownBy attempt[Person]("alice,30\n\"bob")
end CsvDecodeTest
