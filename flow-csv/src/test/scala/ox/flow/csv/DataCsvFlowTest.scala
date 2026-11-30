package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow

/** [[DataCsvFlow]] narrows [[PlainCsvFlow]] by fixing the header to [[None]], so it is a sibling of [[PlainHeadedCsvFlow]] - the two
  * are disjoint, one having a header always and the other never - and it is under neither of the headed types.
  */
class DataCsvFlowTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)
  private val rows = Flow.fromValues(Row("x1", "y1"), Row("x2", "y2"))

  "a data flow" should "be built from a plain flow of rows, and give them back" in:
    DataCsvFlow(rows).toFlow.runToList() shouldBe List(Row("x1", "y1"), Row("x2", "y2"))

  it should "widen to the two shapes that admit an absent header" in:
    val d: DataCsvFlow[Row] = DataCsvFlow(rows)
    val p: PlainCsvFlow[Row] = d
    val a: CsvFlow[Row] = d
    p.toFlow.runToList() should have size 2
    a.toFlow.runToList() should have size 2

  it should "not be a headed flow of either kind" in:
    assertDoesNotCompile("val h: HeadedCsvFlow[Row] = DataCsvFlow(rows)")
    assertDoesNotCompile("val ph: PlainHeadedCsvFlow[Row] = DataCsvFlow(rows)")

  it should "keep its narrowing through transform, which sees the rows alone" in:
    val transformed: DataCsvFlow[Row] = DataCsvFlow(rows).transform(_.take(1))
    transformed.toFlow.runToList() shouldBe List(Row("x1", "y1"))
