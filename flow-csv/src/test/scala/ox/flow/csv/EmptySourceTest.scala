package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

/** An empty source has no first record, so there is nothing to carry a header beside: the parse is an empty flow, whatever shape the
  * format has. That makes the answer the same across formats - a forced header does not turn an empty file into a failure - and it
  * makes `(NoHeader, Flow.empty)` unreachable, since [[NoHeader]] needs a first record that turned out to be data.
  */
class EmptySourceTest extends AnyFlatSpec with Matchers:
  private case class Row(a: String, b: String)

  "an optional-header format" should "yield an empty flow for a source with no elements" in:
    Flow.fromValues[String]().parseCsv(Format.Default[Row]).runToList() shouldBe empty

  it should "yield an empty flow for a source of empty text" in:
    Flow.fromValues("").parseCsv(Format.Default[Row]).runToList() shouldBe empty

  it should "still yield a pair once there is a record" in:
    Flow.fromValues("a,b\r\n").parseCsv(Format.Default[Row]).runToList() should have size 1

  "an empty source" should "give no rows either" in:
    Flow.fromValues[String]().parseCsv(Format.Default[Row]).dropHeader.runToList() shouldBe empty
