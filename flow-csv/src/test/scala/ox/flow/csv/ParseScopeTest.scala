package ox.flow.csv

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

/** The rows a parsed flow carries are drawn from the parse that produced them, so they are only valid while the element carrying them is
  * being handled - see `CsvFlow.onData`. These pin both sides of that contract: the ways of consuming them that are fine, concurrent ones
  * included, and the one way out of it that is not.
  *
  * The working cases matter as much as the failing one. Each runs the parse through a combinator that moves consumption onto another fork,
  * which looks like it ought to outlive the parse and does not, because the fork is joined before the element's callback returns. Without
  * these a later reader may "fix" what is not broken.
  */
class ParseScopeTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)

  private val rowCount = 2000
  private val text = (1 to rowCount).map(i => s"x$i,y$i").mkString("a,b\n", "\n", "\n")

  // Rfc4180 over an all-String row reads the first record as data - see HeaderMode.DataOrElseHeader - so every row, header line
  // included, arrives as a Row. That is beside the point here; what matters is that all of them arrive.
  private def parsed = Format.Rfc4180[Row].parseData(Flow.fromValues(text))
  private val expected = rowCount + 1

  "the rows of a parsed flow" should "survive a concurrent map downstream of toFlow" in:
    parsed.toFlow.mapPar(4)(identity).runToList() should have size expected

  it should "survive a buffer downstream of toFlow" in:
    parsed.toFlow.buffer().runToList() should have size expected

  it should "survive grouping and a concurrent map" in:
    parsed.toFlow.grouped(100).mapPar(8)(_.size).runToList().sum shouldBe expected

  it should "survive being merged with another flow" in:
    parsed.toFlow.merge(Flow.fromValues(Row("m", "m"))).runToList() should have size expected + 1

  it should "survive a buffer and a concurrent map after dropHeader" in:
    parsed.dropHeader.buffer().mapPar(4)(identity).runToList() should have size expected

  it should "survive early termination under a concurrent map" in:
    parsed.toFlow.mapPar(4)(identity).take(3).runToList() should have size 3

  it should "survive a buffer inserted inside onData" in:
    parsed.onData(_.buffer()).dropHeader.runToList() should have size expected

  it should "survive a concurrent map inserted inside onData" in:
    parsed.onData(_.mapPar(4)(identity)).dropHeader.runToList() should have size expected

  "a rows flow captured out of the onData callback" should "fail rather than yield data" in:
    val escaped = AtomicReference[Flow[Row]](null)
    // `f` is a plain function, so the flow it is handed can be stored - and then the parse behind it is gone. The contract is the one
    // `FlowEmit` carries: do not let it outlive the call.
    parsed.onData { rows => escaped.set(rows); rows }.takeHeader.runToList()
    an[InterruptedException] should be thrownBy escaped.get().runToList()
