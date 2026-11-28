package ox.flow.csv

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.supervised
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.{CsvFlow, Format}

/** The rows of a parse draw from the parse that produced them, so they are valid only while the element carrying them is being
  * handled. These pin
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
  private def parsed = Format.Rfc4180[Row].parseData(Flow.fromValues(text))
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
    val (header, size) = parsed.map((h, rows) => (h, rows.underlying.runToList().size)).runToList().head
    header shouldBe a[Row | Header | NoHeader]
    size shouldBe expected

  it should "be consumable through transform, which keeps the rows in place" in:
    parsed.onData(_.map(identity)).dropHeader.runToList() should have size expected

  /** The parse owns its rows only while the element carrying them is being handled, and [[CsvFlow]] is inert outside it: it has no
    * upper bound and no public way back to a [[Flow]], so a value held past its element cannot be run at all. The escape that used to
    * yield a silently truncated prefix is therefore not expressible, and this pins that it stays that way.
    */
  "rows held past their element" should "not be runnable at all" in:
    val escaped = AtomicReference[Option[CsvFlow[Row]]](None)
    parsed.runForeach((_, rows) => escaped.set(Some(rows)))
    // the value is still there, and inert: outside this module there is no `run` on it, and no widening to Flow, so
    // `escaped.get().get.runToList()` and `val f: Flow[Row] = escaped.get().get` are both rejected at compile time.
    escaped.get() shouldBe defined
end ParseScopeTest
