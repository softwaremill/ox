package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow

/** [[CsvFlow]] narrows [[HeadedOptCsvFlow]] by fixing the header to [[None]], so it is a sibling of [[HeadedCsvFlow]] - the two
  * are disjoint, one having a header always and the other never - and it is under neither of the headed types.
  */
class DataCsvFlowTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)
  private val rows = Flow.fromValues(Row("x1", "y1"), Row("x2", "y2"))

  "a data flow" should "be built from a plain flow of rows, and give them back" in:
    CsvFlow(rows).toFlow.runToList() shouldBe List(Row("x1", "y1"), Row("x2", "y2"))

  it should "widen to the two shapes that admit an absent header" in:
    val d: CsvFlow[Row] = CsvFlow(rows)
    val p: HeadedOptCsvFlow[Row] = d
    val a: FullCsvFlow[Row] = d
    p.toFlow.runToList() should have size 2
    a.toFlow.runToList() should have size 2

  it should "not be a headed flow of either kind" in:
    assertDoesNotCompile("val h: HeadedCsvFlow[Row] = CsvFlow(rows)")
    assertDoesNotCompile("val ph: HeadedCsvFlow[Row] = CsvFlow(rows)")

  it should "keep its narrowing through transform, which sees the rows alone" in:
    val transformed: CsvFlow[Row] = CsvFlow(rows).transform(_.take(1))
    transformed.toFlow.runToList() shouldBe List(Row("x1", "y1"))

  it should "let transform change the row type" in:
    val transformed: CsvFlow[String] = CsvFlow(rows).transform(_.map(_.a))
    transformed.toFlow.runToList() shouldBe List("x1", "x2")

  "the CsvFlow overloads" should "each give the narrowest type its arguments describe" in:
    val h = Header(Seq("a", "b"))
    // rows alone, no header: the bottom of the plain branch
    val d: CsvFlow[Row] = CsvFlow(rows)
    // a header as a value: always there
    val ph: HeadedCsvFlow[Row] = CsvFlow(h, rows)
    // the same header in an Option: may be absent
    val p: HeadedOptCsvFlow[Row] = CsvFlow(Some(h), rows)
    // comments in play, so the commented branch
    val hc: HeadedFullCsvFlow[Row] = CsvFlow(Seq(Comment("c")), h, rows)
    d.toFlow.runToList() should have size 2
    ph.toFlow.runToList() should have size 3
    p.toFlow.runToList() should have size 3
    hc.toFlow.runToList() should have size 4
