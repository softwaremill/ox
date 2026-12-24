package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

import scala.compiletime.testing.typeCheckErrors

object CsvNullTest:
  case class Person(name: String, age: Option[Int])
  case class Strict(name: String, age: Int)

class CsvNullTest extends AnyFlatSpec with Matchers:
  import CsvNullTest.*

  given NullFallback[String] = NullFallback("")

  behavior of "formats with a null string"

  it should "parse cells matching the null string as NullT" in:
    CsvFormat.MySql.parseCsv(Flow.fromValues("a\t\\N\n")).runToList() shouldBe List(RawRow.NonEmpty.of[String | NullT]("a", NullT))

  it should "decode a null cell as None" in:
    Flow.fromValues("alice\t\\N\nbob\t3\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Person]).runToList() shouldBe
      List(Person("alice", None), Person("bob", Some(3)))

  it should "encode None as the null string" in:
    Flow.fromValues(Person("alice", None), Person("bob", Some(3))).encodeCsv(CsvFormat.MySql).runToList().mkString shouldBe
      "alice\t\\N\nbob\t3\n"

  it should "write NullT cells as the null string" in:
    CsvFormat.Oracle.writeCsv(Flow.fromValues(RawRow.NonEmpty.of[String | NullT]("a", NullT))).runToList().mkString shouldBe
      s"a,\\N${System.lineSeparator}"

  it should "use a custom null string" in:
    val format = CsvFormat.Default.builder.withNullString("NULL").build
    format.parseCsv(Flow.fromValues("NULL,x\n")).runToList() shouldBe List(RawRow.NonEmpty.of[String | NullT](NullT, "x"))
    Flow.fromValues(Person("a", None)).encodeCsv(format).runToList().mkString shouldBe "a,NULL\r\n"

  it should "read an empty unquoted cell as null in PostgreSqlCsv, but a quoted one as an empty string" in:
    CsvFormat.PostgreSqlCsv.parseCsv(Flow.fromValues("a,,\"\"\n")).runToList() shouldBe
      List(RawRow.NonEmpty.of[String | NullT]("a", NullT, ""))

  it should "require a NullFallback for each field, explaining how to provide one" in:
    val errors = typeCheckErrors("CsvFormat.MySql.decodeNoHeader[Strict]")
    errors.map(_.message).mkString should include("No NullFallback[Int] available")
    errors.map(_.message).mkString should include("default.nullFallback")

  it should "use imported NullFallbacks" in:
    import ox.flow.csv.codec.default.nullFallback.given
    Flow.fromValues("alice\t\\N\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Strict]).runToList() shouldBe List(Strict("alice", 0))

  it should "use a custom NullFallback" in:
    given NullFallback[Int] = NullFallback(-1)
    Flow.fromValues("alice\t\\N\n").decodeCsv(CsvFormat.MySql.decodeNoHeader[Strict]).runToList() shouldBe List(Strict("alice", -1))

  it should "remove the null string with the builder" in:
    val format: CsvFormat[RawRow.Plain] = CsvFormat.MySql.builder.withoutNullString.build
    Flow.fromValues("alice\t\\N\n").decodeCsv(format.decodeNoHeader[(String, String)]).runToList() shouldBe List(("alice", "\\N"))

  behavior of "formats without a null string"

  it should "not require a NullFallback" in:
    Flow.fromValues("alice,30\n").decodeCsv(CsvFormat.Default.decodeNoHeader[Strict]).runToList() shouldBe List(Strict("alice", 30))

  it should "not compile encoding an Option, explaining why" in:
    val errors = typeCheckErrors("Flow.fromValues(Person(\"a\", None)).encodeCsv(CsvFormat.Default)")
    errors.map(_.message).mkString should include("can only be written using a format with a null string")
end CsvNullTest
