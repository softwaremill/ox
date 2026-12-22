package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

object CsvHeaderTest:
  case class Person(name: String, age: Int)
  case class WithDefault(name: String, city: String = "unknown")

class CsvHeaderTest extends AnyFlatSpec with Matchers:
  import CsvHeaderTest.*

  private val headed = CsvFormat.Default.firstLineAsHeader
  private def row(cells: String*): RawRow.Plain = RawRow.NonEmpty.of(cells.head, cells.tail*)

  behavior of "decodeHeaderAware"

  it should "decode by column names, ignoring the order and unknown columns" in:
    val text = "extra,age,name\nx,30,alice\ny,40,bob\n"
    Flow.fromValues(text).decodeCsv(headed.decodeHeaderAware[Person]).runToList() shouldBe List(Person("alice", 30), Person("bob", 40))

  it should "use default values for columns missing from the header" in:
    Flow.fromValues("name\nalice\n").decodeCsv(headed.decodeHeaderAware[WithDefault]).runToList() shouldBe
      List(WithDefault("alice", "unknown"))

  it should "fail for a column missing from the header without a default" in:
    val e = the[CsvDecodeException] thrownBy Flow.fromValues("name\nalice\n").decodeCsv(headed.decodeHeaderAware[Person]).runToList()
    e.recordNumber shouldBe 2
    e.fieldFailures shouldBe List(FieldFailure.MissingValue("age", -1))
    e.getMessage should include("field age (no such column)")

  it should "use the first column if a name is repeated" in:
    Flow.fromValues("name,age,age\nalice,1,2\n").decodeCsv(headed.decodeHeaderAware[Person]).runToList() shouldBe List(Person("alice", 1))

  it should "return no values for empty input, or a header only" in:
    Flow.empty[String].decodeCsv(headed.decodeHeaderAware[Person]).runToList() shouldBe Nil
    Flow.fromValues("name,age\n").decodeCsv(headed.decodeHeaderAware[Person]).runToList() shouldBe Nil

  it should "skip a record before the header with dropFirstLine" in:
    val format = CsvFormat.Default.dropFirstLine.firstLineAsHeader
    Flow.fromValues("title\nname,age\nalice,30\n").decodeCsv(format.decodeHeaderAware[Person]).runToList() shouldBe
      List(Person("alice", 30))

  it should "return failures as values with attempt" in:
    val result = Flow.fromValues("name,age\nalice,x\nbob,40\n").decodeCsv(headed.decodeHeaderAware[Person].attempt).runToList()
    result.map(_.left.map(_.recordNumber)) shouldBe List(Left(2), Right(Person("bob", 40)))

  it should "decode by position with HeaderDecoder.positional" in:
    given HeaderDecoder[RawRow.Plain, Person] = HeaderDecoder.positional(summon[RowDecoder[RawRow.Plain, Person]])
    Flow.fromValues("whatever,columns\nalice,30\n").decodeCsv(headed.decodeHeaderAware[Person]).runToList() shouldBe
      List(Person("alice", 30))

  behavior of "keepInputHeader"

  it should "provide the parsed header along with the values" in:
    val flow = Flow.fromValues("name,age\nalice,30\n").decodeCsv(headed.decodeHeaderAware[Person].keepInputHeader)
    flow.runWithHeader((header, rows) => (header, rows.runToList())) shouldBe Some((row("name", "age"), List(Person("alice", 30))))

  it should "return None from runWithHeader for empty input" in:
    Flow.empty[String].decodeCsv(headed.decodeHeaderAware[Person].keepInputHeader).runWithHeader((_, rows) => rows.runToList()) shouldBe
      None

  it should "return failures as values with attempt" in:
    val flow = Flow.fromValues("name,age\nalice,x\n").decodeCsv(headed.decodeHeaderAware[Person].keepInputHeader.attempt)
    flow.runWithHeader((_, rows) => rows.runToList().map(_.isLeft)) shouldBe Some(List(true))

  behavior of "HeadedCsvFormat.parseCsv"

  it should "parse the header and the rows" in:
    headed.parseCsv(Flow.fromValues("a,b\n1,2\n3,4\n")).runWithHeader((header, rows) => (header, rows.runToList())) shouldBe
      Some((row("a", "b"), List(row("1", "2"), row("3", "4"))))

  it should "drop the header" in:
    headed.parseCsv(Flow.fromValues("a,b\n1,2\n")).dropHeader.runToList() shouldBe List(row("1", "2"))

  it should "map the rows" in:
    headed.parseCsv(Flow.fromValues("a\n1\n")).mapRows(_.cells(0).toInt).dropHeader.runToList() shouldBe List(1)

  it should "fail when the rows are run twice" in:
    val e = the[IllegalStateException] thrownBy headed.parseCsv(Flow.fromValues("a\n1\n")).runWithHeader { (_, rows) =>
      rows.runDrain()
      rows.runDrain()
    }
    e.getMessage should include("only once")

  it should "fail when the rows are run outside of runWithHeader" in:
    val leaked = headed.parseCsv(Flow.fromValues("a\n1\n")).runWithHeader((_, rows) => rows).get
    an[IllegalStateException] should be thrownBy leaked.runToList()

  it should "close the parser when the rows aren't run" in:
    headed.parseCsv(Flow.fromValues("a\n1\n")).runWithHeader((header, _) => header) shouldBe Some(row("a"))
end CsvHeaderTest
