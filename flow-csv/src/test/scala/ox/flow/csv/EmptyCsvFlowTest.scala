package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow

/** `Flow.empty` is a `Flow[Nothing]`, and each of the four types is bounded below by it, so it can stand wherever one of them is
  * wanted - the empty CSV stream, written without naming a header that is not there.
  *
  * It agrees with what a parse of an empty source gives: no element at all, rather than a pair carrying no rows. See
  * [[EmptySourceTest]], which pins that end.
  */
class EmptyCsvFlowTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)

  "Flow.empty" should "stand for an empty stream at every one of the four types" in:
    val ph: PlainHeadedCsvFlow[Row] = Flow.empty
    val p: PlainCsvFlow[Row] = Flow.empty
    val h: HeadedCsvFlow[Row] = Flow.empty
    val a: AnyCsvFlow[Row] = Flow.empty
    ph.toFlow.runToList() shouldBe empty
    p.toFlow.runToList() shouldBe empty
    h.toFlow.runToList() shouldBe empty
    a.toFlow.runToList() shouldBe empty

  it should "survive a transform, which has no pair to apply itself to" in:
    val p: PlainCsvFlow[Row] = Flow.empty
    p.transform((hd, rows) => (hd, rows.take(1))).toFlow.runToList() shouldBe empty

  it should "still widen, as an ordinary value of the narrower type" in:
    val ph: PlainHeadedCsvFlow[Row] = Flow.empty
    val widened: AnyCsvFlow[Row] = ph
    widened.toFlow.runToList() shouldBe empty
