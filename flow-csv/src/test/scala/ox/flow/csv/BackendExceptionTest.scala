package ox.flow.csv

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.flow.Flow
import ox.flow.csv.codec.default.missingDataFallback.given
import ox.flow.csv.format.Format

import scala.concurrent.duration.*

class BackendExceptionTest extends AnyFlatSpec with Matchers:

  case class Person(name: String, age: Int)

  private case class Boom(msg: String) extends RuntimeException(msg)

  /** The failure at the end of the cause chain: an async boundary upstream of the parse wraps it in a `ChannelClosedException`, and which
    * boundaries do so is ox's business, not ours - what must hold is that the caller's own exception is what ends up there, never a
    * [[CsvException]] reporting it as a CSV fault.
    */
  private val manyRows = (1 to 200).map(i => s"n$i,$i\r\n").mkString

  import ox.flow.csv.*

  /** The data rows alone, dropping whatever the first record turned out to be. */
  extension [T](c: Flow[(Header | NoHeader, Flow[T])]) private def rows: Flow[T] = c.flatMap((_, rows) => rows)

  private def rootCauseOf(e: Throwable): Throwable =
    e shouldBe a[ox.channels.ChannelClosedException.Error]
    var current = e
    while current.getCause != null do current = current.getCause.nn
    current

  "parse" should "convert malformed input to MalformedCsvException" in:
    // a character after a closing quote is rejected by the lexer, before any row is formed
    val e = intercept[CsvException.MalformedCsvException]:
      Flow.fromValues("\"ann\"x,31\r\n").parseCsv(Format.Rfc4180[Person]).rows.runToList()
    e.detail should include("Invalid character between encapsulated token and delimiter")

  it should "convert an unterminated quote to MalformedCsvException" in:
    val e = intercept[CsvException.MalformedCsvException]:
      Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person]).rows.runToList()
    e.detail should include("EOF reached before encapsulated token finished")

  it should "let no Apache type escape, not even as a cause" in:
    val e = intercept[CsvException]:
      Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person]).rows.runToList()
    var current: Throwable | Null = e
    while current != null do
      current.nn.getClass.getName should not startWith "org.apache.commons.csv"
      current = current.nn.getCause

  it should "propagate a failure of the parsed flow unwrapped" in:
    val e = intercept[Boom]:
      Flow.fromValues("ann,31\r\n").concat(Flow.failed(Boom("upstream"))).parseCsv(Format.Rfc4180[Person]).rows.runToList()
    e.msg shouldBe "upstream"

  it should "propagate a failure of the parsed flow unwrapped when it is run in a fork" in:
    // `buffer` puts an async boundary before the parse, so the failure reaches `ChannelReader` through a channel rather than inline
    val e = intercept[Throwable]:
      Flow.fromValues("ann,31\r\n").concat(Flow.failed(Boom("upstream"))).buffer().parseCsv(Format.Rfc4180[Person]).rows.runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "propagate a failure of a mapPar stage unwrapped" in:
    val e = intercept[Throwable]:
      Flow
        .fromValues("ann,31\r\n", "boom")
        .mapPar(2)(s => if s == "boom" then throw Boom("upstream") else s)
        .parseCsv(Format.Rfc4180[Person]).rows
        .runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "propagate a failure of a merged flow unwrapped" in:
    val e = intercept[Throwable]:
      Flow.fromValues("ann,31\r\n").merge(Flow.failed(Boom("upstream"))).parseCsv(Format.Rfc4180[Person]).rows.runToList()
    rootCauseOf(e) shouldBe Boom("upstream")

  it should "leave a field decode failure as FieldDecodeException, not a backend failure" in:
    val e = intercept[CsvException.FormatViolationException.FieldDecodeException]:
      Flow.fromValues("ann,31\r\nbob,notanumber\r\n").parseCsv(Format.Rfc4180[Person]).rows.runToList()
    e.index shouldBe 1

  it should "propagate a downstream failure unwrapped" in:
    val e = intercept[Boom]:
      Flow.fromValues("ann,31\r\n").parseCsv(Format.Rfc4180[Person]).rows.map(_ => throw Boom("downstream")).runToList()
    e.msg shouldBe "downstream"

  it should "propagate a downstream failure unwrapped when downstream is asynchronous" in:
    // `mapPar` fails on its own fork, so the failure reaches the parse through a channel instead of out of `emit`
    val e = intercept[Throwable]:
      Flow
        .fromValues(manyRows)
        .parseCsv(Format.Rfc4180[Person]).rows
        .mapPar(4)(_ => throw Boom("downstream"))
        .runToList()
    rootCauseOf(e) shouldBe Boom("downstream")

  it should "stop reading and unwind the parse when an asynchronous downstream fails" in:
    val upstreamCompletions = java.util.concurrent.atomic.AtomicInteger(0)
    val source = Flow.fromValues(manyRows).onComplete(upstreamCompletions.incrementAndGet())
    intercept[Throwable]:
      source.parseCsv(Format.Rfc4180[Person]).rows.mapPar(4)(_ => throw Boom("downstream")).runToList()
    // the scope unwinds exactly once: the parse is not left running and the run does not hang
    upstreamCompletions.get() shouldBe 1

  it should "emit records before the source ends" in:
    val release = java.util.concurrent.CountDownLatch(1)
    val input = Flow.usingEmit[String]: emit =>
      emit("ann,31\r\nbob,32\r\ncat,33\r\n")
      release.await() // the source stays open; the records already read must still come through
    try ox.timeout(5.seconds)(input.parseCsv(Format.Rfc4180[Person]).rows.take(2).runToList()) shouldBe
      List(Person("ann", 31), Person("bob", 32))
    finally release.countDown() // in case the source wasn't interrupted

  it should "re-parse on each run" in:
    val flow = Flow.fromValues("ann,31\r\nbob,32\r\n").parseCsv(Format.Rfc4180[Person]).rows
    flow.take(1).runToList() shouldBe List(Person("ann", 31))
    flow.runToList() shouldBe List(Person("ann", 31), Person("bob", 32))

  /** The parsed flow is a description, not a running parse: each run opens its own scope, channel and parser, so the same value can be run
    * from several threads at once. What makes that safe is that nothing is kept on the flow between runs - the only shared thing is the
    * source, so this uses a replayable one.
    */
  it should "run concurrently on several threads, from one flow value" in:
    val flow = Flow.fromValues(manyRows).parseCsv(Format.Rfc4180[Person]).rows
    val expected = (1 to 200).map(i => Person(s"n$i", i)).toList
    val results = ox.timeout(10.seconds)(ox.par(List.fill(8)(() => flow.runToList())))
    results.size shouldBe 8
    all(results) shouldBe expected

  it should "run concurrently with an async boundary in each run" in:
    // `mapPar` puts a fork between the parse and the consumer, so each concurrent run has a scope nested in its own
    val flow = Flow.fromValues(manyRows).parseCsv(Format.Rfc4180[Person]).rows
    val expected = (1 to 200).map(i => Person(s"n$i", i)).toList
    val results = ox.timeout(10.seconds)(ox.par(List.fill(4)(() => flow.mapPar(4)(identity).runToList())))
    all(results) shouldBe expected

  it should "pass a parsed flow to another thread and run it there" in:
    val flow = Flow.fromValues("ann,31\r\nbob,32\r\n").parseCsv(Format.Rfc4180[Person]).rows
    // built here, run nowhere near: no scope was captured when it was built
    val onAnotherThread = ox.timeout(10.seconds)(ox.par(flow.runToList(), flow.runToList()))
    onAnotherThread shouldBe (List(Person("ann", 31), Person("bob", 32)), List(Person("ann", 31), Person("bob", 32)))

  it should "fail each concurrent run independently" in:
    // a malformed source fails every run the same way, rather than one run's scope tearing down another's
    val bad = Flow.fromValues("\"ann,31\r\n").parseCsv(Format.Rfc4180[Person]).rows
    val failures = ox.timeout(10.seconds):
      ox.par(List.fill(4)(() => intercept[CsvException.MalformedCsvException](bad.runToList()).detail))
    all(failures) should include("EOF reached before encapsulated token finished")

  "print" should "propagate a failure of the printed flow unwrapped" in:
    val e = intercept[Boom]:
      val rows = Flow.fromValues(Person("ann", 31)).concat(Flow.failed(Boom("upstream")))
      Flow.fromValues((NoHeader, rows)).printCsv(Format.Rfc4180[Person]).runToList()
    e.msg shouldBe "upstream"

end BackendExceptionTest
