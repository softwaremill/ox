package ox.flow.csv

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.supervised
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

/** The rows of a parse draw from the parse that produced them, so they are valid for as long as the scope that parsed them. These pin
  * both sides of that: the ways of consuming them that are fine, concurrent ones included, and what running them afterwards gives.
  *
  * The working cases matter as much as the failing one. Each runs the parse through a combinator that moves consumption onto another
  * fork, which looks like it ought to outlive the parse and does not, because the fork is joined before the scope ends. Without these a
  * later reader may "fix" what is not broken.
  */
class ParseScopeTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)

  private val rowCount = 2000
  private val text = (1 to rowCount).map(i => s"x$i,y$i").mkString("a,b\n", "\n", "\n")

  // Rfc4180 over an all-String row reads the first record as data - see HeaderMode.DataOrElseHeader - so every row, header line
  // included, arrives as a Row. That is beside the point here; what matters is that all of them arrive.
  private def parsed(using ox.Ox) = Format.Rfc4180[Row].parseData(Flow.fromValues(text))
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
    supervised:
      val (header, rows) = parsed
      header shouldBe a[Row | Header | NoHeader]
      rows.runToList() should have size expected

  it should "still be consumable later in the same scope" in:
    supervised:
      val (_, rows) = parsed
      // the parse belongs to this scope, not to the call that produced the pair, so nothing has been torn down yet
      Flow.fromValues(1, 2, 3).runToList() // unrelated work in between
      rows.runToList() should have size expected

  /** Running the rows after the scope has ended does not throw: the parser is closed and the producing fork joined, so what is left is
    * whatever had already been buffered. The result is a silently truncated prefix, which is why the rows must be consumed inside.
    */
  "rows run after their scope has ended" should "yield a truncated prefix rather than the data" in:
    val escaped = AtomicReference[Flow[Row]](null)
    supervised:
      val (_, rows) = parsed
      escaped.set(rows)
    val after = escaped.get().runToList()
    after.size should be < expected
end ParseScopeTest
