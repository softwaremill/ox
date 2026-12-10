package ox.flow

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.Ox
import ox.channels.BufferCapacity
import ox.supervised

/** A flow that reads the first element of a source eagerly and hands the rest back as a nested flow - the shape a parser takes when the
  * header has to be known before the rows, as in flow-csv.
  *
  * The nested flow draws from a channel fed by a fork of the enclosing scope, so the first element is only available once that fork is
  * running. With [[BufferCapacity]] 0 the channel is a rendezvous: every send waits for a receiver, so nothing is in flight ahead of the
  * read. That is the case worth pinning - a sequenced producer would deadlock here, and only a concurrent one does not.
  */
class FlowNestedRendezvousTest extends AnyFlatSpec with Matchers:

  private def splitFirst(data: Flow[String])(using Ox, BufferCapacity): Flow[(String, Flow[Int])] =
    Flow.usingEmit: emit =>
      val ch = data.runToChannel()
      val first = ch.receive()
      emit((first, Flow.fromSource(ch).map(_.toInt)))

  "a flow nesting a flow over the same parse" should "deliver every element with an unbuffered channel" in:
    given BufferCapacity = BufferCapacity(0)
    val result = supervised:
      splitFirst(Flow.fromValues("head", "1", "2", "3")).flatMap((_, rows) => rows).runToList()
    result shouldBe List(1, 2, 3)

  it should "deliver the first element as the head, unbuffered" in:
    given BufferCapacity = BufferCapacity(0)
    val heads = supervised:
      splitFirst(Flow.fromValues("head", "1")).map((h, _) => h).runToList()
    heads shouldBe List("head")

  it should "carry more elements than any buffer would hold, unbuffered" in:
    given BufferCapacity = BufferCapacity(0)
    val count = supervised:
      val src = Flow.fromIterable("head" +: (1 to 500).map(_.toString))
      splitFirst(src).flatMap((_, rows) => rows).runToList().size
    count shouldBe 500

  it should "stop early without hanging, unbuffered" in:
    given BufferCapacity = BufferCapacity(0)
    val taken = supervised:
      splitFirst(Flow.fromValues("head", "1", "2", "3")).flatMap((_, rows) => rows).take(1).runToList()
    taken shouldBe List(1)

  it should "behave the same with the default capacity" in:
    val result = supervised:
      splitFirst(Flow.fromValues("head", "1", "2", "3")).flatMap((_, rows) => rows).runToList()
    result shouldBe List(1, 2, 3)
end FlowNestedRendezvousTest
