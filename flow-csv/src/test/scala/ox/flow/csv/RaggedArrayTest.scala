package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.codec.{Ragged, RaggedArray}
import ox.flow.csv.codec.RaggedArray.unpack
import scala.compiletime.testing.typeCheckErrors

/** `RaggedArray` says what a decoder must be ready for, and the direction it may be substituted in is the whole point of it. */
class RaggedArrayTest extends AnyFlatSpec with Matchers:
  import RaggedArrayTest.*

  "a square row" should "widen to a ragged one" in:
    val square: IArray[String] = IArray("a")
    val widened: RaggedArray[String] = square
    widened.unpack shouldBe square

  "a decoder that reads a short row" should "be accepted where a square one arrives" in:
    val forRagged: Reads[RaggedArray[String]] = _ => ()
    val usedWhereSquare: Reads[IArray[String]] = forRagged
    usedWhereSquare.read(IArray("a"))
    succeed

  "a decoder that reads only a square row" should "be refused where a short one may arrive" in:
    typeCheckErrors(
      """
      val forSquare: ox.flow.csv.RaggedArrayTest.Reads[IArray[String]] = _ => ()
      val bad: ox.flow.csv.RaggedArrayTest.Reads[ox.flow.csv.codec.RaggedArray[String]] = forSquare
      """
    ) should not be empty

  "a decoder that handles nulls" should "be accepted where plain cells arrive" in:
    val forNullable: Reads[RaggedArray[String | Null]] = _ => ()
    val usedWherePlain: Reads[RaggedArray[String]] = forNullable
    usedWherePlain.read(IArray("a"))
    succeed

object RaggedArrayTest:
  trait Reads[-In]:
    def read(row: In): Unit
