package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.codec.NullT
import scala.compiletime.testing.typeCheckErrors

/** `NullT` exists so a cell type can say whether a null may appear in it, which `Null` cannot: `String | Null` is `String`. */
class NullTTest extends AnyFlatSpec with Matchers:

  "String | Null" should "collapse to String, which is why NullT exists" in:
    summon[(String | Null) =:= String]
    succeed

  "String | NullT" should "be strictly wider than String" in:
    summon[String <:< (String | NullT)]
    typeCheckErrors("summon[(String | ox.flow.csv.codec.NullT) <:< String]") should not be empty

  "IArray[String]" should "not pass for IArray[String | NullT] where the position is invariant" in:
    typeCheckErrors(
      """
      trait Inv[T]
      val plain: Inv[IArray[String]] = ???
      val nullable: Inv[IArray[String | ox.flow.csv.codec.NullT]] = plain
      """
    ) should not be empty
