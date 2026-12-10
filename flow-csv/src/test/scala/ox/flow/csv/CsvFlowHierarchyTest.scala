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
  private val header = Header(Seq("a", "b"))
  private val rows = Flow.fromValues(Row("x1", "y1"), Row("x2", "y2"))

  "a plain headed flow" should "widen to both of its supertypes, and to the top" in:
    val ph: HeadedCsvFlow[Row] = CsvFlow(header, rows)
    val p: HeadedOptCsvFlow[Row] = ph
    val h: HeadedFullCsvFlow[Row] = ph
    val a: FullCsvFlow[Row] = ph
    List(p, h, a) should have size 3

  // One transform per type, each returning the type it was called on - so a narrowing survives a pipeline rather than widening on
  // the first call. That is what the @targetName-ed overloads buy.
  it should "keep both narrowings through transform" in:
    val ph: HeadedCsvFlow[Row] = CsvFlow(header, rows)
    val transformed: HeadedCsvFlow[Row] = ph.transform((h, rs) => (h, rs.map(r => Row(r.a.toUpperCase, r.b))))
    transformed.toFlow.runToList() shouldBe List(header, Row("X1", "y1"), Row("X2", "y2"))

  "a plain flow" should "keep its narrowing through transform, and carry no header when built without one" in:
    val p: HeadedOptCsvFlow[Row] = CsvFlow(rows)
    val transformed: HeadedOptCsvFlow[Row] = p.transform((h, rs) => (h, rs.take(1)))
    transformed.toFlow.runToList() shouldBe List(Row("x1", "y1"))
    p.takeHeader.runToList() shouldBe List(None)

  "a headed flow" should "keep its narrowing and admit comments" in:
    val h: HeadedFullCsvFlow[Row] = CsvFlow(Seq(Comment("note")), header, rows)
    val transformed: HeadedFullCsvFlow[Row] = h.transform((hd, rs) => (hd, rs.take(1)))
    transformed.toFlow.runToList() shouldBe List(Comment("note"), header, Row("x1", "y1"))

  "the header a flow was built with" should "come back out, present or absent" in:
    CsvFlow(Some(header), rows).takeHeader.runToList() shouldBe List(Some(header))
    CsvFlow(rows).takeHeader.runToList() shouldBe List(None)

