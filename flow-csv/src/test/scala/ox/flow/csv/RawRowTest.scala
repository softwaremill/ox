package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.codec.{NullT, RawRow}

class RawRowTest extends AnyFlatSpec with Matchers:
  it should "compare by the cells" in:
    RawRow.NonEmpty.of("a", "b") shouldBe RawRow.NonEmpty.of("a", "b")
    RawRow.NonEmpty.of("a", "b").hashCode shouldBe RawRow.NonEmpty.of("a", "b").hashCode
    RawRow.NonEmpty.of("a", "b") should not be RawRow.NonEmpty.of("a")
    RawRow.NonEmpty.of[String | NullT]("a", NullT) shouldBe RawRow.NonEmpty.of[String | NullT]("a", NullT)

  it should "access cells" in:
    val row = RawRow.NonEmpty.of("a", "b")
    row.head shouldBe "a"
    row.size shouldBe 2
    row.at(1) shouldBe Some("b")
    row.at(2) shouldBe None
    RawRow.Empty.at(0) shouldBe None
    RawRow.Empty.size shouldBe 0

  it should "print the cells" in:
    RawRow.NonEmpty.of("a", "b").toString shouldBe "RawRow(a, b)"
end RawRowTest
