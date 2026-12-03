package ox.flow.csv.codec

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.csv.CsvException
import ox.flow.csv.FormatViolationException
import ox.flow.csv.codec.internal.DerivedRowDecoder
import ox.EitherMode
import ox.flow.csv.CsvException.ParserException.DecodingException.RowDecodeException
import ox.flow.csv.codec.internal.DerivedRowEncoder

import scala.compiletime.testing.typeCheckErrors
import scala.deriving.Mirror.ProductOf

class CsvRowCodecsTest extends AnyFlatSpec with Matchers:

  case class Custom(v: String)
  case class WithCustom(a: String, b: Custom)
  case class Plain(a: String, b: Int)
  case class WithOpt(a: String, b: Option[Int])

  "decoder without nullString, without ragged" should "decode a full row" in:
    val d = DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], Plain](formatHasNullString = false, allowRaggedRows = false)(EitherMode[RowDecodeException]()).orThrow
    d.decodeRow(IArray("x", "7")) shouldBe Plain("x", 7)

  it should "fail on a short row" in:
    val d = DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], Plain](formatHasNullString = false, allowRaggedRows = false)(EitherMode[RowDecodeException]()).orThrow
    val thrown = intercept[CsvException.ParserException.DecodingException.RowDecodeException](d.decodeRow(IArray("x")))
    thrown.fieldFailures.map(_.getClass) shouldBe
      List(classOf[CsvException.ParserException.DecodingException.RowDecodeException.FieldFailure.UnexpectedMissingColumn])

  "first field" should "need no MissingDataFallback (it is never missing)" in:
    // String has no MissingDataFallback; only the trailing Option[Int] does
    val d = DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], WithOpt](formatHasNullString = false, allowRaggedRows = true)(EitherMode[RowDecodeException]()).orThrow
    d.decodeRow(IArray("x")) shouldBe WithOpt("x", None)

  it should "still require fallbacks for later fields" in:
    val errs = typeCheckErrors(
      """DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], Plain](formatHasNullString = false, allowRaggedRows = true)(EitherMode[RowDecodeException]()).orThrow"""
    )
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(140))
    errs should not be empty

  "decoder with ragged rows" should "use MissingDataFallback for absent trailing fields" in:
    val d = DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], WithOpt](formatHasNullString = false, allowRaggedRows = true)(EitherMode[RowDecodeException]()).orThrow
    d.decodeRow(IArray("x")) shouldBe WithOpt("x", None)
    d.decodeRow(IArray("x", "7")) shouldBe WithOpt("x", Some(7))

  "decoder with nullString" should "use NullFallback for null cells" in:
    // `a: String` needs a NullFallback too: a null cell can land on any field, and String has no automatic instance
    import ox.flow.csv.codec.default.nullFallback.given
    val d = DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], WithOpt](formatHasNullString = true, allowRaggedRows = false)(EitherMode[RowDecodeException]()).orThrow
    d.decodeRow(IArray("x", null)) shouldBe WithOpt("x", None)
    d.decodeRow(IArray("x", "7")) shouldBe WithOpt("x", Some(7))

  "encoder without nullString" should "use plain CsvEncoder" in:
    val e = DerivedRowEncoder[Plain, String, IArray[String]](cellAdmitsNull = false)
    e.encodeRow(Plain("x", 7)) shouldBe IArray("x", "7")

  "encoder with nullString" should "prefer CsvEncoderWithNull so None becomes null" in:
    val e = DerivedRowEncoder[WithOpt, String | NullT, IArray[String | NullT]](cellAdmitsNull = true)
    e.encodeRow(WithOpt("x", Some(7))) shouldBe IArray("x", "7")
    e.encodeRow(WithOpt("x", None)) shouldBe IArray("x", null)

  "compile-time requirement" should "reject missing MissingDataFallback for ragged rows" in:
    val errs = typeCheckErrors(
      """DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], Plain](formatHasNullString = false, allowRaggedRows = true)(EitherMode[RowDecodeException]()).orThrow"""
    )
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(200))
    errs should not be empty

  it should "reject missing NullFallback when format has a null string" in:
    val errs = typeCheckErrors(
      """DerivedRowDecoder[[T] =>> Either[RowDecodeException, T], Plain](formatHasNullString = true, allowRaggedRows = false)(EitherMode[RowDecodeException]()).orThrow"""
    )
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(200))
    errs should not be empty

  "encoder without a null string" should "reject a field that can only encode to null" in:
    // Option[Int] has a CsvEncoderWithNull but no plain CsvEncoder: it could emit a null the format
    // cannot represent, so it must not compile
    val errs = typeCheckErrors("""DerivedRowEncoder[WithOpt, String, IArray[String]](cellAdmitsNull = false)""")
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(140))
    errs should not be empty

  "encoder with a null string" should "accept types that cannot hold a null" in:
    // String and Int have their own CsvEncoderWithNull: they encode as themselves, never as null
    DerivedRowEncoder[Plain, String | NullT, IArray[String | NullT]](cellAdmitsNull = true).encodeRow(Plain("x", 7)) shouldBe IArray("x", "7")

  it should "accept a nullable field" in:
    DerivedRowEncoder[WithOpt, String | NullT, IArray[String | NullT]](cellAdmitsNull = true).encodeRow(WithOpt("x", None)) shouldBe IArray("x", null)

  it should "reject a field whose type says nothing about nulls" in:
    val errs = typeCheckErrors("""DerivedRowEncoder[WithCustom, String | NullT, IArray[String | NullT]](cellAdmitsNull = true)""")
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(140))
    errs should not be empty

  "a null from a format with no null string" should "be refused while the encoder is summoned" in:
    // the cell type is the requirement: a field that may be absent has an encoder only at String | NullT,
    // so a format with no null string refuses one here rather than when a row reaches it
    val errs = typeCheckErrors("""DerivedRowEncoder[WithOpt, String, IArray[String]](cellAdmitsNull = false)""")
    info(if errs.isEmpty then "NO ERROR (unexpected)" else errs.map(_.message).mkString(" | ").take(200))
    errs should not be empty

  it should "write it where the format has a null string" in:
    DerivedRowEncoder[WithOpt, String | NullT, IArray[String | NullT]](cellAdmitsNull = true).encodeRow(WithOpt("x", None)) shouldBe IArray("x", null)

  "an encoder that throws" should "fail the row, wrapped" in:
    object Boom extends RuntimeException("no")
    given CsvEncoder[Custom | Null, String] = _ => throw Boom
    val thrown = intercept[CsvException.PrinterException.FieldEncodeException]:
      DerivedRowEncoder[WithCustom, String, IArray[String]](cellAdmitsNull = false).encodeRow(WithCustom("x", Custom("y")))
    thrown.index shouldBe 1
    thrown.getCause shouldBe Boom

end CsvRowCodecsTest
