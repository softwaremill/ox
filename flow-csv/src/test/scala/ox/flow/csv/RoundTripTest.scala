package ox.flow.csv

import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.codec.default.missingDataFallback.given
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.format.Format
import ox.flow.csv.*

class RoundTripTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]


  case class Row(a: String, b: String)

  "a no-header format" should "write rows" in:
    val out = Format
      .InformixUnload[Row]
      .writeCsv(CsvFlow(Flow.fromValues(Row("a", "b"), Row("c", "d"))))
      .runToList()
    info(out.map(_.replace("\n", "\\n")).mkString(" | "))

  it should "read them back" in:
    val fmt = Format.InformixUnload[Row]
    val text = fmt.writeCsv(CsvFlow(Flow.fromValues(Row("a", "b"), Row("c", "d")))).runToList().mkString
    val back = ox.supervised(fmt.parseCsv(Flow.fromValues(text)).toFlow.runToList())
    info(s"parsed: $back")
    back shouldBe List(Row("a", "b"), Row("c", "d"))

  "a header format" should "round-trip data rows" in:
    val fmt = Format.Rfc4180[Row]
    val rows = Flow.fromValues(Row("a", "b"), Row("c", "d"))
    val text = fmt.writeCsv(rows.toCsvFlow).runToList().mkString
    info(s"""written: ${text.replace("\r", "\\r").replace("\n", "\\n")}""")
    val back = ox.supervised(fmt.parseCsv(Flow.fromValues(text)).dropHeader.runToList())
    info(s"parsed: $back")
    back shouldBe List(Row("a", "b"), Row("c", "d"))
  it should "build a headed stream from a flow of rows" in:
    val fmt = Format.Rfc4180[Row]
    val csv = CsvFlow(Header(Seq("x", "y")), Flow.fromValues(Row("a", "b"), Row("c", "d")))
    val text = fmt.writeCsv(csv).runToList().mkString
    info(s"written: ${text.replace("\r", "\\r").replace("\n", "\\n")}")
    text should startWith("x,y")

  it should "build a headerless stream from a flow of rows" in:
    val fmt = Format.Rfc4180[Row]
    val text = fmt.writeCsv(Flow.fromValues(Row("a", "b")).toCsvFlow).runToList().mkString
    text should startWith("a,b")

end RoundTripTest
