package ox.flow.csv

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import ox.Ox
import ox.supervised
import ox.flow.Flow
import ox.flow.csv.CsvException.FormatViolationException
import ox.flow.csv.format.Format
import ox.flow.csv.format.{CFlow, ParserFormat}

/** A row with more cells than `T` has fields: the [[ox.flow.csv.codec.SurplusDataHandler]] decides, dropping them by default. */
class DataTrimTest extends AnyWordSpec with Matchers:
  import DataTrimTest.*
  import ox.flow.csv.codec.default.missingDataFallback.given

  import ox.flow.csv.*

  // `scope` rather than `ox`, which would shadow the package and make `ox.flow...` resolve to the parameter
  private def parse[T](
      format: ParserFormat[(scope: Ox) ?=> (Header | NoHeader, CFlow[scope.type, T])],
      text: String
  ) =
    supervised(format.parseData(Flow.fromValues(text)).dropHeader.runToList())

  "Excel" should:

    "drop the surplus cells of a too-wide row" in:
      parse(Format.Excel[Plain], "a,1,surplus\r\n") shouldBe List(Plain("a", 1))

    "drop several surplus cells" in:
      parse(Format.Excel[Plain], "a,1,x,y,z\r\n") shouldBe List(Plain("a", 1))

    "still decode a row of the exact width" in:
      parse(Format.Excel[Plain], "a,1\r\n") shouldBe List(Plain("a", 1))

  "any format" should:

    "drop the surplus on a too-wide row, with no setting required" in:
      parse(Format.Rfc4180[Plain], "a,1\r\nb,2,surplus\r\n") shouldBe List(Plain("a", 1), Plain("b", 2))
  "a SurplusDataFallback" should:

    "drop the extra cells by default" in:
      parse(Format.Excel[Plain], "a,1,x,y\r\n") shouldBe List(Plain("a", 1))

    "receive the surplus cells when the user provides an instance" in:
      var seen = List.empty[String]
      given ox.flow.csv.codec.SurplusDataHandler[Plain] = (decoded, surplus) =>
        seen = surplus.toList.map(c => Option(c).getOrElse("<null>"))
        decoded
      parse(Format.Excel[Plain], "a,1,x,y\r\n") shouldBe List(Plain("a", 1))
      seen shouldBe List("x", "y")

    "let the instance fold the surplus back into the value" in:
      given ox.flow.csv.codec.SurplusDataHandler[Plain] = (decoded, surplus) =>
        decoded.copy(a = (decoded.a +: surplus.toList.map(c => Option(c).getOrElse(""))).mkString("|"))
      parse(Format.Excel[Plain], "a,1,x,y\r\n") shouldBe List(Plain("a|x|y", 1))

    "be able to reject the row by throwing" in:
      given ox.flow.csv.codec.SurplusDataHandler[Plain] = (_, surplus) =>
        throw FormatViolationException.TooManyColumns(2, 2 + surplus.length)
      val thrown = intercept[FormatViolationException.TooManyColumns]:
        parse(Format.Rfc4180[Plain], "a,1\r\nb,2,surplus\r\n")
      thrown.actual shouldBe 3

end DataTrimTest

object DataTrimTest:
  case class Plain(a: String, b: Int)
