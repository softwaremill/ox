package csvusage

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.*
import ox.flow.csv.codec.*

case class Person(name: String, age: Int, city: String = "unknown")
case class Note(id: Option[Int], text: Option[String])
case class Box[A](value: A, label: String = "box")

/** Compiled with `-Yexplicit-nulls`, from outside of the `ox.flow.csv` package, as the derived codecs are expanded in the user's code. */
class ExplicitNullsUsageTest extends AnyFlatSpec with Matchers:
  it should "decode and encode without a header" in:
    val people = Flow.fromValues("alice,30\nbob,40,Paris\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Person]).runToList()
    people shouldBe List(Person("alice", 30), Person("bob", 40, "Paris"))
    Flow.fromIterable(people).encodeCsv(CsvFormat.Default).runToList().mkString shouldBe "alice,30,unknown\r\nbob,40,Paris\r\n"

  it should "decode and encode with a header" in:
    val format = CsvFormat.Default.firstLineAsHeader
    val people = Flow.fromValues("age,name\n30,alice\n").decodeCsv(format.decodeHeaderAware[Person]).runToList()
    people shouldBe List(Person("alice", 30))
    Flow.fromIterable(people).withCsvFieldHeader.encodeCsv(format).runToList().mkString shouldBe "name,age,city\r\nalice,30,unknown\r\n"

  it should "decode and encode nulls" in:
    val notes = Flow.fromValues("\\N\ta\n1\t\\N\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Note]).runToList()
    notes shouldBe List(Note(None, Some("a")), Note(Some(1), None))
    Flow.fromIterable(notes).encodeCsv(CsvFormat.MySql).runToList().mkString shouldBe "\\N\ta\n1\t\\N\n"

  it should "use fallbacks" in:
    import ox.flow.csv.codec.default.all.given
    Flow.fromValues("\\N\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Person]).runToList() shouldBe List(Person("", 0))

  it should "use default values of generic case classes" in:
    Flow.fromValues("1\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Box[Int]]).runToList() shouldBe List(Box(1))

  it should "report decoding failures" in:
    val result = Flow.fromValues("alice,x\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Person].attempt).runToList()
    result.head.left.map(_.fieldFailures.map(_.field)) shouldBe Left(List("age"))

  it should "use a decoder given to code generic in the record type" in:
    def decodeAll[R <: RawRow.Nullable](format: CsvFormat[R])(using RowDecoder[R, Note]) =
      Flow.fromValues("\\N\ta\n").decodeCsv(format.decodeNoHeader[Note]).runToList()
    decodeAll(CsvFormat.MySql) shouldBe List(Note(None, Some("a")))

  it should "reject values which can't be written" in:
    an[CsvEncodeException] should be thrownBy Flow.fromValues(Note(None, Some("\\N"))).encodeCsv(CsvFormat.MySql).runToList()

  it should "run with the header" in:
    CsvFormat.Default.firstLineAsHeader
      .parseCsv(Flow.fromValues("a\n1\n"))
      .runWithHeader((h, rows) => (h.cells.toList, rows.runToList().size)) shouldBe
      Some((List("a"), 1))
end ExplicitNullsUsageTest
