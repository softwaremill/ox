package ox.channels

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.*

import scala.concurrent.duration.*
import java.util.concurrent.atomic.AtomicBoolean

class ActorTest extends AnyFlatSpec with Matchers:

  trait Test1:
    def f(x: Int): Long

  it should "invoke methods on the actor" in supervised {
    var state = 0L
    val logic = new Test1:
      override def f(x: Int): Long =
        state += x
        state

    val ref = Actor.create(logic)

    ref.ask(_.f(10)) shouldBe 10
    ref.ask(_.f(20)) shouldBe 30
  }

  it should "protect the internal state of the actor" in supervised {
    var state = 0L
    val logic = new Test1:
      override def f(x: Int): Long =
        state += x
        state

    val ref = Actor.create(logic)

    val outer = 1000
    val inner = 1000

    val forks = for i <- 1 to outer yield fork {
      for j <- 1 to inner do ref.ask(_.f(1))
    }
    forks.foreach(_.join())

    ref.ask(_.f(0)) shouldBe outer.toLong * inner
  }

  it should "run the close callback before re-throwing the exception" in {
    val isClosed = new AtomicBoolean(false)
    val thrown = the[RuntimeException] thrownBy {
      supervised {
        var state = 0L
        val logic = new Test1:
          override def f(x: Int): Long =
            state += x
            if state > 2 then throw new RuntimeException("too much")
            state

        val ref = Actor.create(logic, Some(_ => isClosed.set(true)))

        ref.ask(_.f(5))
      }
    }

    thrown.getMessage shouldBe "too much"
    isClosed.get() shouldBe true
  }

  it should "end the scope when an exception is thrown when handling .tell" in {
    val thrown = the[RuntimeException] thrownBy {
      supervised {
        val logic = new Test1:
          override def f(x: Int): Long = throw new RuntimeException("boom")

        val ref = Actor.create(logic)
        ref.tell(_.f(5).discard)
        sleep(1.second)
      }
    }

    thrown.getMessage shouldBe "boom"
  }

  it should "throw a channel closed exception when the actor's scope becomes closed" in {
    val actor = supervised:
      val logic = new Test1:
        override def f(x: Int): Long = 10

      Actor.create(logic)
      // when the scope ends, the actor's fork is interrupted

    an[ChannelClosedException] should be thrownBy actor.ask(_.f(5))
  }

  it should "process the invocations in the mailbox before close returns" in supervised {
    var state = 0L
    val logic = new Test1:
      override def f(x: Int): Long =
        sleep(10.millis)
        state += x
        state

    val ref = Actor.create(logic)
    for _ <- 1 to 10 do ref.tell(_.f(1).discard)
    ref.close()

    state shouldBe 10
  }

  it should "reject invocations after close" in supervised {
    val ref = Actor.create(1)
    ref.close()

    an[ChannelClosedException.Done] should be thrownBy ref.ask(identity)
  }

  it should "run the close callback before close returns, without ending the scope" in {
    val isClosed = new AtomicBoolean(false)
    val result = supervised:
      val ref = Actor.create(1, Some(_ => isClosed.set(true)))
      ref.close()
      isClosed.get()

    result shouldBe true
  }
end ActorTest
