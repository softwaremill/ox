package ox.channels

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.*

import scala.concurrent.duration.*
import scala.util.Try
import java.util.concurrent.{CountDownLatch, TimeoutException}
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

  it should "add an exception thrown by the close callback as suppressed, when the actor fails" in {
    val thrown = the[RuntimeException] thrownBy supervised {
      val ref = Actor.create(1, Some(_ => throw new RuntimeException("callback")))
      ref.tell(_ => throw new RuntimeException("boom"))
      never
    }

    thrown.getMessage shouldBe "boom"
    thrown.getSuppressed.map(_.getMessage) should contain("callback")
  }

  it should "throw a channel closed exception when the actor's scope becomes closed" in {
    val actor = supervised:
      val logic = new Test1:
        override def f(x: Int): Long = 10

      Actor.create(logic)
      // when the scope ends, the actor's fork is interrupted

    an[ChannelClosedException.Error] should be thrownBy actor.ask(_.f(5))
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

  it should "wait for the actor to terminate when close is called again" in supervised {
    val started = CountDownLatch(1)
    val release = CountDownLatch(1)
    val ref = Actor.create(
      1,
      Some(_ =>
        started.countDown(); release.await()
      )
    )
    val firstClose = fork(ref.close())
    started.await()

    val secondClose = Try(timeout(100.millis)(ref.close()))
    release.countDown()
    firstClose.join()

    secondClose.failed.get shouldBe a[TimeoutException]
  }

  it should "run the close callback before close returns" in supervised {
    val isClosed = new AtomicBoolean(false)
    val ref = Actor.create(1, Some(_ => isClosed.set(true)))
    ref.close()

    isClosed.get() shouldBe true
  }

  it should "not end the scope when the actor is closed" in {
    val result = supervised:
      Actor.create(1).close()
      // giving a failing actor's fork time to end the scope
      sleep(100.millis)
      "done"

    result shouldBe "done"
  }

  it should "return from close when the actor's scope has ended" in {
    val actor = supervised(Actor.create(1))

    timeout(1.second)(actor.close())
  }

  it should "propagate an exception thrown by an ask while closing only to its caller" in supervised {
    given BufferCapacity = BufferCapacity(100)
    val ref = Actor.create(1)
    val release = CountDownLatch(1)
    ref.tell(_ => release.await())
    val asking = fork(Try(ref.ask[Unit](_ => throw new RuntimeException("boom"))))
    sleep(100.millis) // so that the ask is in the mailbox when closing
    val closing = fork(ref.close())
    awaitMailboxClosed(ref)
    release.countDown()

    asking.join().failed.get should have message "boom"
    closing.join()
  }

  it should "propagate an exception thrown by a tell while closing to the scope, and rethrow it from close" in supervised {
    given BufferCapacity = BufferCapacity(100)
    val (ref, scopeFailure) = actorInAnotherScope(1)
    val release = CountDownLatch(1)
    ref.tell(_ => release.await())
    ref.tell(_ => throw new RuntimeException("boom"))
    val closing = fork(Try(ref.close()))
    awaitMailboxClosed(ref)
    release.countDown()

    closing.join().failed.get should have message "boom"
    scopeFailure.join() should have message "boom"
  }

  it should "propagate an exception thrown by the close callback to the scope, and rethrow it from close" in supervised {
    val (ref, scopeFailure) = actorInAnotherScope(1, Some(_ => throw new RuntimeException("boom")))

    the[RuntimeException] thrownBy timeout(1.second)(ref.close()) should have message "boom"
    scopeFailure.join() should have message "boom"
  }

  it should "reject invocations with Done after the actor failed while closing" in supervised {
    val (ref, _) = actorInAnotherScope(1, Some(_ => throw new RuntimeException("boom")))
    a[RuntimeException] should be thrownBy ref.close()

    an[ChannelClosedException.Done] should be thrownBy ref.ask(identity)
  }

  /** Creates the actor in a scope which fails on its own, without ending the caller's scope. Also returns that scope's exception. */
  private def actorInAnotherScope[T](logic: T, close: Option[T => Unit] = None)(using
      Ox,
      BufferCapacity
  ): (ActorRef[T], Fork[RuntimeException]) =
    val refs = Channel.rendezvous[ActorRef[T]]
    val scopeFailure = fork:
      try
        supervised:
          refs.send(Actor.create(logic, close))
          never
      catch case e: RuntimeException => e
    (refs.receive(), scopeFailure)
  end actorInAnotherScope

  /** Returns once the actor's mailbox rejects invocations, that is once `close` was called. */
  private def awaitMailboxClosed[T](ref: ActorRef[T]): Unit =
    repeatWhile:
      try
        ref.tell(_ => ())
        sleep(10.millis)
        true
      catch case _: ChannelClosedException.Done => false
end ActorTest
