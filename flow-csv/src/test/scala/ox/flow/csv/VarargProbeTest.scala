package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.format.Format
import scala.compiletime.testing.typeCheckErrors

class VarargProbeTest extends AnyFlatSpec with Matchers:
  case class Varargs(a: String, rest: String*)

  "a case class with a vararg field" should "report what the mirror says" in:
    val mir = summon[scala.deriving.Mirror.ProductOf[Varargs]]
    info(s"arity=${scala.compiletime.constValue[Tuple.Size[mir.MirroredElemTypes]]}")
    succeed

  it should "report whether a format derives for it" in:
    val errs = typeCheckErrors("Format.Rfc4180[ox.flow.csv.VarargProbeTest.this.Varargs, ox.flow.csv.VarargProbeTest.this.Varargs]")
    info(if errs.isEmpty then "DERIVES" else s"FAILS: ${errs.map(_.message).mkString(" | ").take(300)}")
    succeed
