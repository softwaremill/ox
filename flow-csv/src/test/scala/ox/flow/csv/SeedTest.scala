package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.SurplusDataHandler
import ox.flow.csv.format.{Format, HeaderMode}
import ox.supervised

class SeedTest extends AnyFlatSpec with Matchers:
  import SeedTest.*

  "Builder.Seed" should "build once both required modes are set" in:
    val fmt = Format.Builder.Seed
      .withHeaderMode[HeaderMode.ForceData]
      .withSurplusMode[SurplusDataHandler.Ignore]
      .build[Row]
    supervised:
      fmt.parseCsv(Flow.fromValues("x,y\n")).toFlow.runToList() shouldBe List(Row("x", "y"))

  it should "not ignore empty lines, the marker being absent from its type" in:
    val fmt = Format.Builder.Seed
      .withHeaderMode[HeaderMode.ForceData]
      .withSurplusMode[SurplusDataHandler.Ignore]
      .build[Single]
    supervised:
      fmt.parseCsv(Flow.fromValues("x\n\ny\n")).toFlow.runToList() shouldBe List(Single("x"), Single(""), Single("y"))

  it should "carry no setting that has a marker" in:
    val settings = Format.Builder.Seed.settings
    settings.ignoreEmptyLines shouldBe false
    settings.nullString shouldBe None
    settings.commentMarker shouldBe None

object SeedTest:
  case class Row(a: String, b: String)
  case class Single(only: String)
