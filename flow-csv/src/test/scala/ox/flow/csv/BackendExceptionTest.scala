package ox.flow.csv

import java.util.concurrent.atomic.AtomicReference

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.csvTestExtensions.*
import ox.flow.FlowEmit
import ox.supervised
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.codec.CsvRowDecoder
import ox.flow.csv.format.{Format, HasMissingData}

import scala.concurrent.duration.*

class BackendExceptionTest extends AnyFlatSpec with Matchers:
  /** These cases do not exercise the surplus; refusing a too-wide row makes an unexpected one fail loudly. */


  case class Person(name: String, age: Int)

  private case class Boom(msg: String) extends RuntimeException(msg)

  /** The failure at the end of the cause chain: an async boundary upstream of the parse wraps it in a `ChannelClosedException`, and which
    * boundaries do so is ox's business, not ours - what must hold is that the caller's own exception is what ends up there, never a
    * [[CsvException]] reporting it as a CSV fault.
    */
  private val manyRows = (1 to 200).map(i => s"n$i,$i\r\n").mkString

  import ox.flow.csv.*

  /** The data rows alone, dropping whatever the first record turned out to be. */
  extension [T](c: HeadedOptCsvFlow[T]) private def rows: Flow[T] = c.dropHeader

  private def rootCauseOf(e: Throwable): Throwable =
    e shouldBe a[ox.channels.ChannelClosedException.Error]
    var current = e
    while current.getCause != null do current = current.getCause.nn
    current

  "parse" should "convert malformed input to MalformedCsvException" in:
    // a character after a closing quote is rejected by the lexer, before any row is formed
    val e = intercept[CsvException.ParserException.MalformedCsvException]:
      supervised:
       Flow.fromValues("\"ann\"x,31\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    e.detail should include("Invalid character between encapsulated token and delimiter")

  it should "convert an unterminated quote to MalformedCsvException" in:
    val e = intercept[CsvException.ParserException.MalformedCsvException]:
      supervised:
       Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    e.detail should include("EOF reached before encapsulated token finished")

  it should "let no Apache type escape, not even as a cause" in:
    val e = intercept[CsvException]:
      supervised:
       Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    var current: Throwable | Null = e
    while current != null do
      current.nn.getClass.getName should not startWith "org.apache.commons.csv"
      current = current.nn.getCause

  it should "propagate a failure of the parsed flow unwrapped" in:
    val e = intercept[Boom]:
      supervised:
       Flow.fromValues("ann,31\r\n").concat(Flow.failed(Boom("upstream"))).parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    e.msg shouldBe "upstream"

  it should "propagate a failure of the parsed flow unwrapped when it is run in a fork" in:
    // `buffer` puts an async boundary before the parse, so the failure reaches `ChannelReader` through a channel rather than inline
    val e = intercept[Throwable]:
      supervised:
       Flow.fromValues("ann,31\r\n").concat(Flow.failed(Boom("upstream"))).buffer().parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "propagate a failure of a mapPar stage unwrapped" in:
    val e = intercept[Throwable]:
      supervised:
       Flow
        .fromValues("ann,31\r\n", "boom")
        .mapPar(2)(s => if s == "boom" then throw Boom("upstream") else s)
        .parseCsv(Format.Rfc4180[Person, Person]).rows
        .runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "propagate a failure of a merged flow unwrapped" in:
    val e = intercept[Throwable]:
      supervised:
       Flow.fromValues("ann,31\r\n").merge(Flow.failed(Boom("upstream"))).parseCsv(Format.Rfc4180[Person, Person]).rows.runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "leave a field decode failure as FieldDecodeException, not a backend failure" in:
    val parsed = supervised:
      type Bad = CsvException.ParserException.DecodingException.RowDecodeException
      given CsvRowDecoder[HasMissingData, Bad | Person] =
        CsvRowDecoder.derived[HasMissingData, Person].ignoreSurplus.attempting
      Flow.fromValues("ann,31\r\nbob,notanumber\r\n").parseCsv(Format.Rfc4180[Bad | Person, Person]).rows.runToList()
    parsed.collect { case e: CsvException.ParserException.DecodingException.RowDecodeException => e.fieldFailures.map(_.index) } shouldBe
      List(List(1))

  it should "propagate a downstream failure unwrapped" in:
    val e = intercept[Boom]:
      supervised:
       Flow.fromValues("ann,31\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows.map(_ => throw Boom("downstream")).runToList()
    e.msg shouldBe "downstream"

  it should "propagate a downstream failure unwrapped when downstream is asynchronous" in:
    // `mapPar` fails on its own fork, so the failure reaches the parse through a channel instead of out of `emit`
    val e = intercept[Throwable]:
      supervised:
       Flow
        .fromValues(manyRows)
        .parseCsv(Format.Rfc4180[Person, Person]).rows
        .mapPar(4)(_ => throw Boom("downstream"))
        .runToList()
    rootCauseOf(e) shouldBe Boom("downstream")

  it should "stop reading and unwind the parse when an asynchronous downstream fails" in:
    val upstreamCompletions = java.util.concurrent.atomic.AtomicInteger(0)
    val source = Flow.fromValues(manyRows).onComplete(upstreamCompletions.incrementAndGet())
    intercept[Throwable]:
      supervised:
        source.parseCsv(Format.Rfc4180[Person, Person]).rows.mapPar(4)(_ => throw Boom("downstream")).runToList()
    // the scope unwinds exactly once: the parse is not left running and the run does not hang
    upstreamCompletions.get() shouldBe 1

  it should "emit records before the source ends" in:
    val release = java.util.concurrent.CountDownLatch(1)
    val input = Flow.usingEmit[String]: emit =>
      emit("ann,31\r\nbob,32\r\ncat,33\r\n")
      release.await() // the source stays open; the records already read must still come through
    try ox.timeout(5.seconds)(supervised(input.parseCsv(Format.Rfc4180[Person, Person]).rows.take(2).runToList())) shouldBe
      List(Person("ann", 31), Person("bob", 32))
    finally release.countDown() // in case the source wasn't interrupted

  it should "re-parse on each run, within the scope that parsed it" in:
    supervised:
      val flow = Flow.fromValues("ann,31\r\nbob,32\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows
      flow.take(1).runToList() shouldBe List(Person("ann", 31))
      flow.runToList() shouldBe List(Person("ann", 31), Person("bob", 32))

  /** The rows draw from a parse the scope owns, so they are not a free-standing description: one parse is one pass over the source, and
    * the value handed back is the rows of that pass. Running it twice does not re-parse - the second run finds the iterator spent. What
    * is still free is anything built around consuming it, which is what the wrapper tests below pin.
    */
  it should "be a single pass within one element, not a re-runnable description" in:
    val sizes = AtomicReference[(Int, Int)]((-1, -1))
    Flow
      .fromValues(manyRows)
      .parseCsv(Format.Rfc4180[Person, Person])
      .onData: rows =>
        val first = rows.runToList().size
        // the same parse again: the records are gone, so this is not the data over
        sizes.set((first, rows.runToList().size))
        Flow.empty
      .dropHeader
      .runDrain()
    sizes.get()._1 shouldBe 200
    sizes.get()._2 should not be 200

  it should "feed a concurrent consumer within the element" in:
    val expected = (1 to 200).map(i => Person(s"n$i", i)).toList
    // one pass, consumed through a fork: mapPar moves the work off this thread but joins before the stage ends
    val got = supervised:
      ox.timeout(10.seconds):
        Flow.fromValues(manyRows).parseCsv(Format.Rfc4180[Person, Person]).rows.mapPar(4)(identity).runToList()
    got shouldBe expected

  it should "fail when the source is malformed, as the header is read" in:
    // the parse is a description: the first record is pulled when the flow is run, so a source that cannot yield one fails there
    // rather than at the call that built it
    val parsed = Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person, Person])
    intercept[CsvException.ParserException.MalformedCsvException] {
      parsed.rows.runToList()
    }.detail should include("EOF reached before encapsulated token finished")

  /** A parse is scope-bound, but consuming it inside a flow of one's own is not: the scope is opened and closed within the lambda, and
    * only the decoded rows cross out. What comes back is an ordinary description again - movable, re-runnable, and safe to run anywhere.
    */
  "a wrapper that consumes the parse inside" should "be a flow free of any scope" in:
    val rows: Flow[CsvException | Person] = Flow.usingEmit: emit =>
      supervised:
        Flow.fromValues("ann,31\r\nbob,32\r\n").parseCsv(Format.Rfc4180[Person, Person]).rows.runToEmit(emit)

    rows.runToList() shouldBe List(Person("ann", 31), Person("bob", 32))
    rows.runToList() shouldBe List(Person("ann", 31), Person("bob", 32)) // again, outside any scope

  it should "run on several threads at once, from one flow value" in:
    val rows: Flow[CsvException | Person] = Flow.usingEmit: emit =>
      supervised:
        Flow.fromValues(manyRows).parseCsv(Format.Rfc4180[Person, Person]).rows.runToEmit(emit)

    val expected = (1 to 200).map(i => Person(s"n$i", i)).toList
    val results = ox.timeout(10.seconds)(ox.par(List.fill(8)(() => rows.runToList())))
    results.size shouldBe 8
    all(results) shouldBe expected

  it should "carry the header out as an element, still free of any scope" in:
    // toFlow is exactly this: the header first, then the rows, in file order
    val all: Flow[Header | CsvException | Person] =
      Flow.fromValues("name,age\r\nann,31\r\n").parseCsv(Format.DefaultStrict[Person, Person]).toFlow

    all.runToList() shouldBe List(Header(Seq("name", "age")), Person("ann", 31))

  "print" should "propagate a failure of the printed flow unwrapped" in:
    val e = intercept[Boom]:
      val rows = Flow.fromValues(Person("ann", 31)).concat(Flow.failed(Boom("upstream")))
      rows.toCsvFlow.printCsv(Format.Rfc4180[Person, Person]).runToList()
    e.msg shouldBe "upstream"

end BackendExceptionTest
