package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.codec.default.all.given
import ox.flow.csv.format.{Format, HasMissingData}

/** A row wider than the target's fields is data it has no room for, and what becomes of it is the decoder's answer.
  *
  * Only the derived decoder can be asked: it alone knows `T`'s arity, which is what makes a row "too wide". A decoder written for
  * an arbitrary `T` is handed the row as it came and decides for itself, so the combinators live on
  * [[CsvRowDecoder.Default]] rather than on the trait.
  *
  * The row type carries an `Int` on purpose. With an all-`String` target a wide record decodes into the first fields and the
  * surplus is reached only past them; under `DataOrElseHeader` a wide *first* record that fails to decode is read as the header
  * instead, so the cases below put the wide row second.
  */
class SurplusDataHandlerTest extends AnyFlatSpec with Matchers:
  import SurplusDataHandlerTest.*

  "ignoreSurplus" should "drop whatever the surplus holds" in:
    rowsOf(ignoring, "x1,1\r\nx2,2,extra\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))

  it should "leave a row of exactly the right width alone" in:
    rowsOf(ignoring, "x1,1\r\n") shouldBe List(Row("x1", 1))

  "a handler of one's own" should "receive the cells past the target's last field" in:
    rowsOf(recording, "x1,1\r\nx2,2,x,y\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))
    Recorded.seen shouldBe List("x", "y")

  it should "be able to fold the surplus back into the value" in:
    rowsOf(folding, "x1,1\r\nx2,2,x,y\r\n") shouldBe List(Row("x1", 1), Row("x2|x|y", 2))

  it should "be able to refuse the row" in:
    val thrown = intercept[RuntimeException](rowsOf(refusing, "x1,1\r\nx2,2,extra\r\n"))
    thrown shouldBe Boom

  "the last combinator" should "win, replacing the answer rather than wrapping it" in:
    val decoder = CsvRowDecoder.derived[HasMissingData, Row].handlingSurplus((_, _) => throw Boom).ignoreSurplus
    rowsOf(decoder, "x1,1\r\nx2,2,extra\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))

object SurplusDataHandlerTest:
  case class Row(a: String, b: Int)

  object Boom extends RuntimeException("a row the handler refuses")

  object Recorded:
    var seen: List[String] = Nil

  private def derived = CsvRowDecoder.derived[HasMissingData, Row]

  val ignoring = derived.ignoreSurplus

  val recording = derived.handlingSurplus: (decoded, surplus) =>
    Recorded.seen = surplus.toList.map(c => Option(c).getOrElse("<null>"))
    decoded

  val folding = derived.handlingSurplus: (decoded, surplus) =>
    decoded.copy(a = (decoded.a +: surplus.toList.map(c => Option(c).getOrElse(""))).mkString("|"))

  val refusing = derived.handlingSurplus((_, _) => throw Boom)

  def rowsOf(decoder: CsvRowDecoder[HasMissingData, Row], text: String) =
    given CsvRowDecoder[HasMissingData, Row] = decoder
    Format.Default[Row, Row].parseCsv(Flow.fromValues(text)).toFlow.runToList()
