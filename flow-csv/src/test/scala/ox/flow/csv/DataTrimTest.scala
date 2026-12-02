package ox.flow.csv

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import ox.supervised
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.format.Format
import ox.flow.csv.HeadedOptCsvFlow
import ox.flow.csv.format.ParserFormat

/** What the predefined formats do with a row wider than `Plain`.
  *
  * Every one of them names [[ox.flow.csv.codec.SurplusDataHandler.Ignore]], so the surplus is dropped whatever it holds - which is
  * what these pin. The three handlers themselves, and a format built around one of the others, are
  * [[ox.flow.csv.SurplusDataHandlerTest]]'s subject.
  *
  * A surplus on the *first* record is not reached at all under [[ox.flow.csv.format.HeaderMode.DataOrElseHeader]]: a row that fails
  * to decode is read as the header instead, so each case below puts the wide row second.
  */
class DataTrimTest extends AnyWordSpec with Matchers:
  import DataTrimTest.*
  import ox.flow.csv.codec.default.missingDataFallback.given

  import ox.flow.csv.*
  import ox.flow.csv.csvTestExtensions.*

  private def parse[T](format: ParserFormat[HeadedOptCsvFlow, T], text: String) =
    supervised(format.parseCsv(Flow.fromValues(text)).dropHeader.runToList())

  "a predefined format" should:

    "drop a surplus that holds a value" in:
      parse(Format.Rfc4180[Plain], "a,1\r\nb,2,surplus\r\n") shouldBe List(Plain("a", 1), Plain("b", 2))

    "drop a surplus of empty cells, as sheet-width padding leaves behind" in:
      parse(Format.Excel[Plain], "a,1\r\nb,2,,\r\n") shouldBe List(Plain("a", 1), Plain("b", 2))

    "drop several surplus cells" in:
      parse(Format.Rfc4180[Plain], "a,1\r\nb,2,x,y,z\r\n") shouldBe List(Plain("a", 1), Plain("b", 2))

    "still decode a row of the exact width" in:
      parse(Format.Excel[Plain], "a,1\r\n") shouldBe List(Plain("a", 1))

end DataTrimTest

object DataTrimTest:
  case class Plain(a: String, b: Int)
