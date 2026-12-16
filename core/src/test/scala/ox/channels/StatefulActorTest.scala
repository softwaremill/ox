package ox.channels

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import ox.*

import java.util.concurrent.atomic.AtomicInteger

class StatefulActorTest extends AnyFlatSpec with Matchers:
  it should "thread the state through tell and ask invocations" in supervised {
    val ref = Actor.stateful(1)

    ref.tell(_ + 1)
    ref.ask(s => (s * 10, s)) shouldBe 2
    ref.ask(s => (s, s)) shouldBe 20
  }

  it should "leave the state unchanged when an ask throws" in supervised {
    val ref = Actor.stateful(1)

    the[RuntimeException] thrownBy ref.ask[Unit](_ => throw new RuntimeException("boom")) should have message "boom"
    ref.ask(s => (s, s)) shouldBe 1
  }

  it should "run each function exactly once" in supervised {
    val calls = AtomicInteger(0)
    val ref = Actor.stateful(0)

    ref.tell { s => calls.incrementAndGet().discard; s + 1 }
    ref.ask { s => calls.incrementAndGet().discard; (s, s) } shouldBe 1
    calls.get() shouldBe 2
  }
end StatefulActorTest
