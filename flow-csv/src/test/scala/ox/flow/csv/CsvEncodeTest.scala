package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.*

object CsvEncodeTest:
  case class Person(name: String, age: Int)
  case class Note(id: Int, text: Option[String])
  case class Nothing0()

  case class Secret(value: String)
  object Secret:
    given Encoder[Secret, String] = s => if s.value.isEmpty then throw IllegalArgumentException("empty") else "***"

  case class Account(login: String, password: Secret)
end CsvEncodeTest

class CsvEncodeTest extends AnyFlatSpec with Matchers:
  import CsvEncodeTest.*

  private val people = List(Person("alice", 30), Person("bob, jr", 40), Person("say \"hi\"", 50))

  behavior of "encodeCsv"

  it should "encode values, quoting when needed" in:
    Flow.fromIterable(people).encodeCsv(CsvFormat.Default).runToList() shouldBe
      List("alice,30\r\n", "\"bob, jr\",40\r\n", "\"say \"\"hi\"\"\",50\r\n")

  it should "encode with a header of field names" in:
    Flow.fromIterable(people.take(1)).withCsvFieldHeader.encodeCsv(CsvFormat.Default.firstLineAsHeader).runToList().mkString shouldBe
      "name,age\r\nalice,30\r\n"

  it should "encode with a custom header" in:
    Flow.fromIterable(people.take(1)).withCsvHeader("Name", "Age").encodeCsv(CsvFormat.Tdf.firstLineAsHeader).runToList().mkString shouldBe
      "Name\tAge\r\nalice\t30\r\n"

  it should "write the header for no values" in:
    Flow.empty[Person].withCsvFieldHeader.encodeCsv(CsvFormat.Default.firstLineAsHeader).runToList().mkString shouldBe "name,age\r\n"

  it should "encode a plain header in a format with a null string" in:
    Flow.fromValues(Note(1, None)).withCsvFieldHeader.encodeCsv(CsvFormat.MySql.firstLineAsHeader).runToList().mkString shouldBe
      "id\ttext\n1\t\\N\n"

  it should "reject a case class without fields, as it can't be read back" in:
    val e = the[CsvEncodeException] thrownBy Flow.fromValues(Nothing0()).encodeCsv(CsvFormat.Default).runToList()
    e.column shouldBe -1

  it should "use the builder's settings" in:
    val format = CsvFormat.Default.builder.withDelimiter(';').withRecordSeparator("\n").withQuoteMode(QuoteMode.All).build
    Flow.fromIterable(people.take(1)).encodeCsv(format).runToList() shouldBe List("\"alice\";\"30\"\n")

  it should "use a custom RowEncoder" in:
    given RowEncoder[Person, RawRow.Plain] = p => RawRow.NonEmpty.of(p.name.toUpperCase)
    Flow.fromIterable(people.take(1)).encodeCsv(CsvFormat.Default).runToList() shouldBe List("ALICE\r\n")

  it should "use Encoder.contramap" in:
    given Encoder[Secret, String] = summon[Encoder[Int, String]].contramap(_.value.length)
    Flow.fromValues(Account("a", Secret("xyz"))).encodeCsv(CsvFormat.Default).runToList() shouldBe List("a,3\r\n")

  it should "fail with CsvEncodeException, naming the field" in:
    val e = the[CsvEncodeException] thrownBy Flow.fromValues(Account("a", Secret(""))).encodeCsv(CsvFormat.Default).runToList()
    (e.column, e.field) shouldBe (1, Some("password"))
    e.getCause shouldBe an[IllegalArgumentException]

  it should "re-encode parsed headed rows" in:
    val headed = CsvFormat.Default.firstLineAsHeader
    headed.writeCsv(headed.parseCsv(Flow.fromValues("a,b\r\n1,2\r\n"))).runToList().mkString shouldBe "a,b\r\n1,2\r\n"

  behavior of "round trip"

  private val plainFormats = List(
    "Default" -> CsvFormat.Default,
    "Rfc4180" -> CsvFormat.Rfc4180,
    "Excel" -> CsvFormat.Excel,
    "Tdf" -> CsvFormat.Tdf,
    "InformixUnload" -> CsvFormat.InformixUnload,
    "InformixUnloadCsv" -> CsvFormat.InformixUnloadCsv,
    "MongoDbCsv" -> CsvFormat.MongoDbCsv,
    "MongoDbTsv" -> CsvFormat.MongoDbTsv
  )

  private val nullableFormats = List(
    "MySql" -> CsvFormat.MySql,
    "Oracle" -> CsvFormat.Oracle,
    "PostgreSqlCsv" -> CsvFormat.PostgreSqlCsv,
    "PostgreSqlText" -> CsvFormat.PostgreSqlText
  )

  private val tricky = List(Person("alice", 30), Person("with space", 1), Person("comma, inside", 2), Person("quote \" inside", 3))

  for (name, format) <- plainFormats do
    it should s"encode and decode values in $name" in:
      val text = Flow.fromIterable(tricky).withCsvFieldHeader.encodeCsv(format.firstLineAsHeader).runToList().mkString
      Flow.fromValues(text).decodeCsv(format.firstLineAsHeader.decodeHeaderAware[Person]).runToList() shouldBe tricky

  private val notes = List(Note(1, None), Note(2, Some("text")), Note(3, Some("a, b")))

  for (name, format) <- nullableFormats do
    it should s"encode and decode nulls in $name" in:
      import ox.flow.csv.codec.default.nullFallback.given
      val text = Flow.fromIterable(notes).encodeCsv(format).runToList().mkString
      Flow.fromValues(text).decodeCsv(format.decodeNoHeader[Note]).runToList() shouldBe notes

  it should "classify the predefined formats by their null string" in:
    plainFormats.foreach((name, format) => withClue(name)(format.settings.nullString shouldBe None))
    nullableFormats.foreach((name, format) => withClue(name)(format.settings.nullString shouldBe defined))
end CsvEncodeTest
