package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.nullFallback.given

import java.nio.file.{Files, Path}

object CsvFileTest:
  // the fields are in a different order than the columns: they are matched by name
  case class Order(id: Int, price: BigDecimal, quantity: Int, customer: String, comment: String, discount: Option[Int])

/** End-to-end: reading and writing CSV files, using only the public API. */
class CsvFileTest extends AnyFlatSpec with Matchers:
  import CsvFileTest.*

  private val csv =
    """id,customer,comment,quantity,price,discount
      |1,Zażółć Gęślą,plain text,2,19.99,5
      |2,"Kowalski, Jan","said ""hello"" twice",1,100.00,
      |3,Łukasz,"first line
      |second line",10,0.50,15
      |""".stripMargin

  private val orders = List(
    Order(1, BigDecimal("19.99"), 2, "Zażółć Gęślą", "plain text", Some(5)),
    Order(2, BigDecimal("100.00"), 1, "Kowalski, Jan", "said \"hello\" twice", None),
    Order(3, BigDecimal("0.50"), 10, "Łukasz", "first line\nsecond line", Some(15))
  )

  // an empty cell is a null: None for the discount
  private val format = CsvFormat.Default.builder.withNullString("").build.firstLineAsHeader

  private def withTempFile(test: Path => Unit): Unit =
    val file = Files.createTempFile("ox-orders", ".csv")
    try test(file)
    finally Files.delete(file)

  private def read(file: Path, chunkSize: Int = 8192): List[Order] =
    Flow.fromFile(file, chunkSize).decodeStringUtf8.decodeCsv(format.decodeHeaderAware[Order]).runToList()

  it should "read a CSV file into case classes" in withTempFile: file =>
    Files.writeString(file, csv)
    read(file) shouldBe orders

  it should "read a CSV file in small chunks, which split records and multi-byte characters" in withTempFile: file =>
    Files.writeString(file, csv)
    for chunkSize <- 1 to 10 do withClue(chunkSize)(read(file, chunkSize) shouldBe orders)

  it should "write case classes to a CSV file, which can be read back" in withTempFile: file =>
    Flow.fromIterable(orders).withCsvFieldHeader.encodeCsv(format).encodeUtf8.runToFile(file)
    read(file) shouldBe orders
end CsvFileTest
