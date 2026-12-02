package ox.flow.csv

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.supervised
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

/** The rows of a parse draw from the parse that produced them, so they are valid only while the element carrying them is being
  * handled. These pin
  * both sides of that: the ways of consuming them that are fine, concurrent ones included, and what running them afterwards gives.
  *
  * The working cases matter as much as the failing one. Each runs the parse through a combinator that moves consumption onto another
  * fork, which looks like it ought to outlive the parse and does not, because the fork is joined before the scope ends. Without these a
  * later reader may "fix" what is not broken.
  */
class ParseScopeTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */
  private given [T] => ox.flow.csv.codec.SurplusDataHandler[T] = summon[ox.flow.csv.codec.SurplusDataHandler.Throw[T]]

  private case class Row(a: String, b: String)

  private val rowCount = 2000
  private val text = (1 to rowCount).map(i => s"x$i,y$i").mkString("a,b\n", "\n", "\n")

  // Rfc4180 over an all-String row reads the first record as data - see HeaderMode.DataOrElseHeader - so every row, header line
  // included, arrives as a Row. That is beside the point here; what matters is that all of them arrive.
  private def parsed = Format.Rfc4180[Row].parseCsv(Flow.fromValues(text))
  private val expected = rowCount + 1

  "the rows of a parse" should "survive a concurrent map" in:
    supervised:
      parsed.dropHeader.mapPar(4)(identity).runToList() should have size expected

  it should "survive a buffer" in:
    supervised:
      parsed.dropHeader.buffer().runToList() should have size expected

  it should "survive grouping and a concurrent map" in:
    supervised:
      parsed.dropHeader.grouped(100).mapPar(8)(_.size).runToList().sum shouldBe expected

  it should "survive being merged with another flow" in:
    supervised:
      parsed.dropHeader.merge(Flow.fromValues(Row("m", "m"))).runToList() should have size expected + 1

  it should "survive a buffer and a concurrent map together" in:
    supervised:
      parsed.dropHeader.buffer().mapPar(4)(identity).runToList() should have size expected

  it should "survive early termination under a concurrent map" in:
    supervised:
      parsed.dropHeader.mapPar(4)(identity).take(3).runToList() should have size 3

  it should "be consumable after the header has been read" in:
    // takeHeader drains each element's rows, so the header comes out while the parse still advances
    parsed.takeHeader.runToList().head shouldBe a[Option[Header]]

  it should "be consumable through onData, which keeps the rows in place" in:
    parsed.onData(_.map(identity)).dropHeader.runToList() should have size expected

  it should "carry the header and the rows out together, in file order" in:
    parsed.toFlow.runToList() should have size expected

  /** The parse owns its rows only while the element carrying them is being handled, and the type says so: [[HeadedOptCsvFlow]] is opaque,
    * so the pair cannot be taken out of it at all - there is no `runToList`, no `runForeach`, no `map` over the element. The escape
    * that used to yield a silently truncated prefix is not expressible, and the operations below are the whole of what can be done.
    */
  "the pair behind a parse" should "not be reachable outside the module" in:
    // `parsed.runToList()`, `parsed.runForeach(...)` and `parsed.map(...)` are all rejected at compile time: the only ways in are
    // onData, which hands the rows over where they are live, and dropHeader/takeHeader/toFlow, which consume them in place.
    parsed.onData(_.take(2)).dropHeader.runToList() should have size 2
end ParseScopeTest
