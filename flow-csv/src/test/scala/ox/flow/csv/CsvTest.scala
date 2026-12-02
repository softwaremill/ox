package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.supervised
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format
import ox.flow.csv.*

class CsvTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]


  private def text(s: String) = Flow.fromValues(s)

  case class ThreeCols(a: String, b: String, c: String)

  "parse" should "parse with Default format" in:
    supervised:
      val result = text("a,b,c\nd,e,f").parseCsv(Format.Default[ThreeCols])
      result.dropHeader.runToList() shouldBe List(ThreeCols("a", "b", "c"), ThreeCols("d", "e", "f"))

  it should "parse with Rfc4180 format" in:
    supervised:
      val result = text("a,b,c\nd,e,f").parseCsv(Format.Rfc4180[ThreeCols])
      result.dropHeader.runToList() shouldBe List(ThreeCols("a", "b", "c"), ThreeCols("d", "e", "f"))

  it should "parse with Excel format" in:
    supervised:
      val result = text("a,b,c\nd,e,f").parseCsv(Format.Excel[ThreeCols])
      result.dropHeader.runToList() shouldBe List(ThreeCols("a", "b", "c"), ThreeCols("d", "e", "f"))

  it should "produce an empty flow for empty input" in:
    supervised:
      val result = text("").parseCsv(Format.Default[ThreeCols])
      result.dropHeader.runToList() shouldBe Nil

end CsvTest
