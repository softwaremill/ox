package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.SurplusDataHandler
import ox.flow.csv.codec.default.all.given
import ox.flow.csv.format.{Format, HasMissingData, HeaderMode, HeaderModeSetting, IgnoreEmptyLines, SurplusModeSetting}

/** A row wider than the target's fields is data it has no room for, and [[SurplusDataHandler]] says what becomes of it.
  *
  * Which one answers is a property of the dialect, named in the format's settings type, so each case here builds a format around the
  * mode it is about rather than putting a `given` in scope. Every predefined format names [[SurplusDataHandler.Ignore]], so a
  * surplus is dropped unless a format says otherwise.
  *
  * The row type carries an `Int` on purpose. With an all-`String` target a wide record decodes into the first fields and the
  * surplus is reached only past them; under [[HeaderMode.DataOrElseHeader]] a wide *first* record that fails to decode is read as
  * the header instead, so the cases below put the wide row second.
  */
class SurplusDataHandlerTest extends AnyFlatSpec with Matchers:
  import SurplusDataHandlerTest.*

  "the default of every format" should "drop whatever the surplus holds" in:
    Format.Default[Row].attemptParseCsv(Flow.fromValues("x1,1\r\nx2,2,extra\r\n")).toFlow.runToList() shouldBe
      List(Row("x1", 1), Row("x2", 2))

  "Throw" should "refuse a row that has any surplus at all" in:
    throwing.rowsOf("x1,1\r\nx2,2,extra\r\n").collect {
      case e: RowDecodeException => e.getCause.getCause.getClass
    } shouldBe List(classOf[CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns])

  it should "report the target's width, not the decoded value's arity" in:
    throwing.rowsOf("x1,1\r\nx2,2,extra\r\n").collect {
      case e: RowDecodeException =>
        e.getCause.getCause match
          case t: CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns =>
            (t.expected, t.actual)
          case other => fail(s"unexpected cause $other")
    } shouldBe List((2, 3))

  it should "leave a row of exactly the right width alone" in:
    throwing.rowsOf("x1,1\r\n") shouldBe List(Row("x1", 1))

  "IgnoreEmpty" should "drop the empties a writer padding to the sheet's width leaves behind" in:
    ignoringEmpty.rowsOf("x1,1\r\nx2,2,,\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))

  it should "refuse a surplus that holds a value" in:
    ignoringEmpty.rowsOf("x1,1\r\nx2,2,,something\r\n").collect {
      case e: RowDecodeException => e.getCause.getCause.getClass
    } shouldBe List(classOf[CsvException.ParserException.DecodingException.RowDecodeException.SurplusDecodeException.TooManyColumns])

  "Ignore" should "drop whatever the surplus holds" in:
    ignoring.rowsOf("x1,1\r\nx2,2,extra\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))

  "a handler of one's own" should "receive the surplus cells and the target's field names" in:
    given Recording[Row] = Recording[Row]()
    Format.Builder.Default
      .withSurplusMode[Recording]
      .build[Row]
      .rowsOf("x1,1\r\nx2,2,x,y\r\n") shouldBe List(Row("x1", 1), Row("x2", 2))
    Recording.seen shouldBe List("x", "y")
    Recording.names shouldBe Seq("a", "b")

  it should "be able to fold the surplus back into the value" in:
    // the handler returns a value of its own making, which is what lets a surplus be kept rather than dropped
    given Folding = Folding()
    // the mode is the bare trait, so the instance above is what answers
    Format.Builder.Default
      .withSurplusMode[SurplusDataHandler]
      .build[Row]
      .rowsOf("x1,1\r\nx2,2,x,y\r\n") shouldBe List(Row("x1", 1), Row("x2|x|y", 2))

object SurplusDataHandlerTest:
  case class Row(a: String, b: Int)

  type RowDecodeException = CsvException.ParserException.DecodingException.RowDecodeException

  /** [[Format.Default]] with the surplus mode named, one per mode these cases are about.
    *
    * `withSurplusMode` is `transparent inline`, so the type it computes is only concrete where `M` is - which rules out a single
    * helper taking `M` as a parameter, since `M` is abstract inside one.
    */
  val throwing = Format.Builder.Default.withSurplusMode[SurplusDataHandler.Throw].build[Row]
  val ignoringEmpty = Format.Builder.Default.withSurplusMode[SurplusDataHandler.IgnoreEmpty].build[Row]
  val ignoring = Format.Builder.Default.withSurplusMode[SurplusDataHandler.Ignore].build[Row]

  extension (fmt: ox.flow.csv.format.ParserFormat[HeadedOptCsvFlow, Row])
    def rowsOf(text: String) = fmt.attemptParseCsv(Flow.fromValues(text)).toFlow.runToList()

  /** Records what it was handed, to show what a handler of one's own receives. */
  final class Recording[T] extends SurplusDataHandler[T]:
    def withSurplus(decoded: T, surplus: IArray[String | Null], fieldNames: Seq[String]): T =
      Recording.seen = surplus.toList.map(c => Option(c).getOrElse("<null>"))
      Recording.names = fieldNames
      decoded

  object Recording:
    var seen: List[String] = Nil
    var names: Seq[String] = Nil

  /** Folds the surplus back into the value's first field. Written for [[Row]] alone, since only it has a field to fold into. */
  final class Folding extends SurplusDataHandler[Row]:
    def withSurplus(decoded: Row, surplus: IArray[String | Null], fieldNames: Seq[String]): Row =
      decoded.copy(a = (decoded.a +: surplus.toList.map(c => Option(c).getOrElse(""))).mkString("|"))

  /** For a handler written for [[Row]] rather than for any `T`: the mode is the bare trait, so whichever instance is in scope
    * answers.
    */
