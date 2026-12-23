package ox.scheduling

import org.scalatest.Inspectors
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class JitterTest extends AnyFlatSpec with Matchers:

  behavior of "Jitter"

  private val baseSchedule = Schedule.exponentialBackoff(100.millis)

  it should "use no jitter" in:
    // given
    val schedule = baseSchedule

    // when
    val delays = schedule.intervals().take(6).toList

    // then
    delays should contain theSameElementsInOrderAs Seq(100, 200, 400, 800, 1600, 3200).map(_.millis)

  it should "use full jitter" in:
    // given
    val schedule = baseSchedule.jitter(Jitter.Full)

    // when
    val rawDelays = baseSchedule.intervals().take(5).toList
    val delays = schedule.intervals().take(5).toList

    // then
    delays
      .zip(rawDelays)
      .foreach: (delay, backoffDelay) =>
        delay should (be >= 0.millis and be <= backoffDelay)

  it should "use equal jitter" in:
    // given
    val schedule = baseSchedule.jitter(Jitter.Equal)

    // when
    val rawDelays = baseSchedule.intervals().take(5).toList
    val delays = schedule.intervals().take(5).toList

    // then
    delays
      .zip(rawDelays)
      .foreach: (delay, backoffDelay) =>
        delay should (be >= backoffDelay / 2 and be <= backoffDelay)

  it should "use decorrelated jitter" in:
    // given
    val min = 100.millis
    val schedule = Schedule.decorrelatedJitter(min)

    // when
    val delays = schedule.intervals().take(5).toList

    // then
    Inspectors.forEvery(delays.sliding(2).toList):
      case Seq(previousDelay, delay) => delay should (be >= min and be <= previousDelay * 3)
      case _                         => fail("should never happen") // so that the match is exhaustive

  it should "use full jitter on an interval shorter than a millisecond" in:
    // when
    val delays = Schedule.fixedInterval(500.micros).jitter(Jitter.Full).intervals().take(100).toList

    // then
    Inspectors.forEvery(delays)(_ should (be >= 0.millis and be < 500.micros))

  it should "use equal jitter on intervals of a millisecond" in:
    // given
    val rawDelays = Schedule.exponentialBackoff(1.millis).intervals().take(5).toList

    // when
    val fixedDelays = Schedule.fixedInterval(1.millis).jitter().intervals().take(100).toList
    val backoffDelays = Schedule.exponentialBackoff(1.millis).jitter().intervals().take(5).toList

    // then
    Inspectors.forEvery(fixedDelays)(_ should (be >= 500.micros and be < 1.millis))
    Inspectors.forEvery(backoffDelays.zip(rawDelays)):
      case (delay, backoffDelay) => delay should (be >= backoffDelay / 2 and be <= backoffDelay)

  it should "vary equal jitter on an interval of 2 milliseconds" in:
    // when
    val delays = Schedule.fixedInterval(2.millis).jitter().intervals().take(100).toList

    // then
    delays.distinct.size should be > 1
    Inspectors.forEvery(delays)(_ should (be >= 1.millis and be < 2.millis))

  it should "keep a zero interval at zero" in:
    // when
    val equal = Schedule.immediate.jitter().intervals().take(5).toList
    val full = Schedule.immediate.jitter(Jitter.Full).intervals().take(5).toList

    // then
    (equal ++ full).distinct shouldBe List(Duration.Zero)

  it should "use decorrelated jitter with a minimum shorter than a millisecond" in:
    // given
    val min = 500.micros

    // when
    val delays = Schedule.decorrelatedJitter(min).intervals().take(20).toList

    // then
    delays.head should (be >= min and be < min * 3)
    Inspectors.forEvery(delays.sliding(2).toList):
      case Seq(previousDelay, delay) => delay should (be >= min and be < previousDelay * 3)
      case _                         => fail("should never happen") // so that the match is exhaustive

  it should "cap decorrelated jitter with a minimum close to the longest duration" in:
    // when
    val delays = Schedule.decorrelatedJitter((200 * 365).days).intervals().take(3).toList

    // then
    Inspectors.forEvery(delays)(_ should be <= (365 * 10).days)
end JitterTest
