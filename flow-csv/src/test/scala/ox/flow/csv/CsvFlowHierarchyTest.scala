package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*

/** The four types are one backing narrowed along two axes; these pin that the narrowings really are subtypes, and that an operation
  * declared on a narrower one keeps that narrowing through a pipeline.
  */
class CsvFlowHierarchyTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)
  private val header = Header("a", "b")
  private val rows = Flow.fromValues(Row("x1", "y1"), Row("x2", "y2"))

  "a plain headed flow" should "widen to both of its supertypes, and to the top" in:
    val ph: PlainHeadedCsvFlow[Row] = PlainHeadedCsvFlow(header, rows)
    val p: PlainCsvFlow[Row] = ph
    val h: HeadedCsvFlow[Row] = ph
    val a: AnyCsvFlow[Row] = ph
    List(p, h, a) should have size 3

  // One transform per type, each returning the type it was called on - so a narrowing survives a pipeline rather than widening on
  // the first call. That is what the @targetName-ed overloads buy.
  it should "keep both narrowings through transform" in:
    val ph: PlainHeadedCsvFlow[Row] = PlainHeadedCsvFlow(header, rows)
    val transformed: PlainHeadedCsvFlow[Row] = ph.transform((h, rs) => (h, rs.map(r => Row(r.a.toUpperCase, r.b))))
    transformed.toFlow.runToList() shouldBe List(header, Row("X1", "y1"), Row("X2", "y2"))

  "a plain flow" should "keep its narrowing through transform, and carry no header when built without one" in:
    val p: PlainCsvFlow[Row] = PlainCsvFlow(rows)
    val transformed: PlainCsvFlow[Row] = p.transform((h, rs) => (h, rs.take(1)))
    transformed.toFlow.runToList() shouldBe List(Row("x1", "y1"))
    p.takeHeader.runToList() shouldBe List(NoHeader)

  "a headed flow" should "keep its narrowing and admit comments" in:
    val h: HeadedCsvFlow[Row] = HeadedCsvFlow(Seq(Comment("note")), header, rows)
    val transformed: HeadedCsvFlow[Row] = h.transform((hd, rs) => (hd, rs.take(1)))
    transformed.toFlow.runToList() shouldBe List(Comment("note"), header, Row("x1", "y1"))

  "fromFlowFiltered" should "read a leading header, and tolerate one that is absent" in:
    PlainCsvFlow.fromFlowFiltered(Flow.fromValues[Header | Row](header, Row("x", "y"))).takeHeader.runToList() shouldBe List(header)
    PlainCsvFlow.fromFlowFiltered(Flow.fromValues[Header | Row](Row("x", "y"))).takeHeader.runToList() shouldBe List(NoHeader)

  "unsafeFromFlow" should "reject a first element that is not a header" in:
    intercept[CsvException.FormatViolationException.MissingHeader]:
      PlainHeadedCsvFlow.unsafeFromFlow(Flow.fromValues[Header | Row](Row("x", "y"))).toFlow.runToList()
