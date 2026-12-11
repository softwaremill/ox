package ox.scheduling

import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.concurrent.duration.*

class MaxCumulativeDelayTest extends AnyFlatSpec with Matchers:

  behavior of "Schedule.maxCumulativeDelay"

  it should "include an interval only while the total delay, including it, is at most the maximum" in:
    Schedule.fixedInterval(4.seconds).maxCumulativeDelay(5.seconds).intervals().toList shouldBe List(4.seconds)
    Schedule.fixedInterval(4.seconds).maxCumulativeDelay(8.seconds).intervals().toList shouldBe List(4.seconds, 4.seconds)
    Schedule.exponentialBackoff(1.second).maxCumulativeDelay(10.seconds).intervals().toList shouldBe List(1, 2, 4).map(_.seconds)

  it should "include an interval which makes the total delay exactly the maximum" in:
    Schedule.fixedInterval(5.seconds).maxCumulativeDelay(10.seconds).intervals().toList shouldBe List(5.seconds, 5.seconds)

  it should "be empty if the first interval is longer than the maximum" in:
    Schedule.fixedInterval(10.seconds).maxCumulativeDelay(5.seconds).intervals() shouldBe empty

  it should "include zero intervals, which do not add to the total delay" in:
    Schedule
      .intervals(0.seconds, 3.seconds, 0.seconds, 3.seconds)
      .maxCumulativeDelay(5.seconds)
      .intervals()
      .toList shouldBe List(0.seconds, 3.seconds, 0.seconds)

  it should "stay lazy on an infinite schedule of zero intervals" in:
    Schedule.immediate.maxCumulativeDelay(1.second).intervals().take(3).toList shouldBe List.fill(3)(0.seconds)
end MaxCumulativeDelayTest
